package org.openfyt.companion;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Binder;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.os.RemoteException;
import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Binder client for FYT's com.syu.ms / app.ToolkitService.
 * Subscribes to main-module MCU telemetry and exposes safe Route B MCU flashing:
 * main-module command 27, sub-command 3 with args {3, 0, 0} and Stm32ud.bin path.
 */
public final class FytServiceClient implements ServiceConnection {
    private static final String KIT = "com.syu.ipc.IRemoteToolkit";
    private static final String MOD = "com.syu.ipc.IRemoteModule";
    private static final String CB = "com.syu.ipc.IModuleCallback";

    /** Main-module command 27, sub-command 3 is the ONLY safe Route B Stm32ud.bin path. */
    public static final int CMD_MCU_UPDATE = 27;
    public static final int[] ROUTE_B_ARGS = new int[]{3, 0, 0};

    private static final int[] MAIN_CODES = new int[]{0, 1, 2, 12, 34, 41, 46, 51};
    private static final ExecutorService IO = Executors.newSingleThreadExecutor();

    public interface Listener {
        void onFytStatus(String status, boolean connected);
        void onMcuVersion(String version);
        void onMainSignal(int code, String value);
        default void onCanModuleSignal(int code, int[] ints) {}
    }

    private final Context context;
    private final Listener listener;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final List<Runnable> cleanup = new ArrayList<>();
    private boolean bound;
    private volatile int generation;
    private volatile IBinder mainModule;
    private boolean rebindActive;
    private int rebindAttempts;
    private int rebindGeneration;
    private static final int MAX_REBIND_ATTEMPTS = 6;

    /** Bounded 1..15 s rebind backoff, kept here for callers and mirrored in pure-JVM tests. */
    static long rebindDelayMs(int attempt) { return CompanionHelpers.backoffDelayMs(attempt); }

    public FytServiceClient(Context context, Listener listener) {
        this.context = context.getApplicationContext();
        this.listener = listener;
    }

    private final Runnable reopen = () -> open();

    public void open() {
        rebindActive = true;
        if (bound) return;
        try {
            Intent intent = new Intent().setClassName("com.syu.ms", "app.ToolkitService");
            bound = context.bindService(intent, this, Context.BIND_AUTO_CREATE);
            if (!bound) {
                postStatus("FYT service unavailable (com.syu.ms not found)", false);
                scheduleRebind();
            }
        } catch (SecurityException | IllegalArgumentException e) {
            postStatus("FYT service permission denied", false);
            scheduleRebind();
        }
    }

    public void close() {
        ui.removeCallbacks(reopen);
        invalidate();
        rebindActive = false;
        rebindAttempts = 0;
        rebindGeneration++;
        if (bound) {
            try {
                context.unbindService(this);
            } catch (IllegalArgumentException ignored) {
            }
            bound = false;
        }
    }

    /** Bounded exponential backoff with a generation guard so a stale retry never rebinds a closed client. */
    private void scheduleRebind() {
        if (!rebindActive) return;
        if (rebindAttempts >= MAX_REBIND_ATTEMPTS) {
            rebindActive = false;
            postStatus("FYT service unavailable · relaunch Companion to retry", false);
            return;
        }
        long delay = rebindDelayMs(rebindAttempts);
        rebindAttempts++;
        int g = rebindGeneration;
        ui.removeCallbacks(reopen);
        ui.postDelayed(() -> {
            if (g == rebindGeneration && rebindActive) open();
        }, delay);
    }

    public boolean isConnected() {
        IBinder m = mainModule;
        return m != null && m.isBinderAlive();
    }

    /**
     * Route B safe flash trigger. Re-validates the Stm32ud.bin file before sending
     * main-module command 27 with fixed args {3, 0, 0} and the canonical file path.
     * Never sends unsafe sub-commands 0, 1, 2, 4, or 5.
     */
    public String flashMcuRouteB(File stm32udFile) {
        UpdateValidator.Result check = UpdateValidator.validateFile(stm32udFile);
        if (!check.valid) {
            return "Refused: " + check.error;
        }
        IBinder m = mainModule;
        if (m == null || !m.isBinderAlive()) {
            return "Refused: FYT main module is not connected";
        }
        Parcel p = Parcel.obtain();
        try {
            p.writeInterfaceToken(MOD);
            p.writeInt(CMD_MCU_UPDATE);
            p.writeIntArray(ROUTE_B_ARGS);
            p.writeFloatArray(null);
            p.writeStringArray(new String[]{stm32udFile.getAbsolutePath()});
            if (!m.transact(1, p, null, IBinder.FLAG_ONEWAY)) {
                return "Failed: Binder transact returned false. Reboot Android before retrying.";
            }
            return "OK: Sent Route B update (cmd 27, sub 3) for " + check.version;
        } catch (RemoteException e) {
            return "Failed: " + e.getMessage() + ". Reboot Android before retrying.";
        } finally {
            p.recycle();
        }
    }

    private void invalidate() {
        generation++;
        mainModule = null;
        IO.execute(() -> {
            for (Runnable r : cleanup) r.run();
            cleanup.clear();
        });
    }

    @Override
    public void onServiceConnected(ComponentName name, IBinder kit) {
        if (!bound) return;
        invalidate();
        rebindAttempts = 0;
        int g = generation;
        postStatus("Connected to com.syu.ms · subscribing", true);
        IO.execute(() -> {
            try {
                IBinder m = subscribeMain(kit, g);
                boolean canOk = subscribeCan(kit, g);
                ui.post(() -> {
                    if (g == generation) {
                        mainModule = m;
                        listener.onFytStatus(canOk
                                ? "Connected to FYT main + CAN module (Route B ready)"
                                : "Connected to FYT main module (Route B ready)", true);
                    }
                });
            } catch (Exception e) {
                postStatus("FYT service bind error: " + e.getMessage(), false);
            }
        });
    }

    private void closeAndRebind(String status) {
        close();
        rebindActive = true;
        postStatus(status, false);
        scheduleRebind();
    }

    @Override
    public void onServiceDisconnected(ComponentName name) {
        closeAndRebind("Disconnected · waiting for com.syu.ms");
    }

    @Override
    public void onBindingDied(ComponentName name) {
        closeAndRebind("FYT service stopped · retrying");
    }

    @Override
    public void onNullBinding(ComponentName name) {
        closeAndRebind("FYT service rejected binding");
    }

    private IBinder subscribeMain(IBinder kit, int g) throws RemoteException {
        if (!KIT.equals(kit.getInterfaceDescriptor())) throw new RemoteException("Unexpected toolkit descriptor");
        Parcel p = Parcel.obtain();
        Parcel r = Parcel.obtain();
        IBinder service;
        try {
            p.writeInterfaceToken(KIT);
            p.writeInt(0); // Main module
            if (!kit.transact(1, p, r, 0)) throw new RemoteException("getRemoteModule(0) failed");
            r.readException();
            service = r.readStrongBinder();
        } finally {
            p.recycle();
            r.recycle();
        }
        if (service == null || !MOD.equals(service.getInterfaceDescriptor())) {
            throw new RemoteException("Main module unavailable");
        }
        Binder cb = new Binder() {
            @Override
            protected boolean onTransact(int what, Parcel in, Parcel reply, int flags) throws RemoteException {
                if (what == INTERFACE_TRANSACTION) {
                    if (reply != null) reply.writeString(CB);
                    return true;
                }
                if (what != 1) return super.onTransact(what, in, reply, flags);
                in.enforceInterface(CB);
                int code = in.readInt();
                int[] ints = in.createIntArray();
                float[] floats = in.createFloatArray();
                String[] strs = in.createStringArray();
                if (code == 34 && strs != null && strs.length > 0 && strs[0] != null) {
                    String ver = strs[0];
                    ui.post(() -> { if (generation == g) listener.onMcuVersion(ver); });
                } else {
                    String val = ints != null && ints.length > 0 ? Arrays.toString(ints)
                            : strs != null && strs.length > 0 ? Arrays.toString(strs)
                            : floats != null && floats.length > 0 ? Arrays.toString(floats) : null;
                    if (val != null) {
                        ui.post(() -> { if (generation == g) listener.onMainSignal(code, val); });
                    }
                }
                return true;
            }
        };
        for (int code : MAIN_CODES) {
            if (generation != g) break;
            register(service, cb, code, true);
            cleanup.add(() -> { try { register(service, cb, code, false); } catch (Exception ignored) {} });
        }
        return service;
    }

    /** Optional binding to FYT's CAN-bus module (module index 7 on standard FYT com.syu.ms). */
    private boolean subscribeCan(IBinder kit, int g) {
        Parcel p = Parcel.obtain();
        Parcel r = Parcel.obtain();
        IBinder service;
        try {
            p.writeInterfaceToken(KIT);
            p.writeInt(7);
            if (!kit.transact(1, p, r, 0)) return false;
            r.readException();
            service = r.readStrongBinder();
        } catch (Exception ignored) {
            return false;
        } finally {
            p.recycle();
            r.recycle();
        }
        if (service == null) return false;
        try {
            if (!MOD.equals(service.getInterfaceDescriptor())) return false;
            Binder cb = new Binder() {
                @Override
                protected boolean onTransact(int what, Parcel in, Parcel reply, int flags) throws RemoteException {
                    if (what == INTERFACE_TRANSACTION) {
                        if (reply != null) reply.writeString(CB);
                        return true;
                    }
                    if (what != 1) return super.onTransact(what, in, reply, flags);
                    in.enforceInterface(CB);
                    int code = in.readInt();
                    int[] ints = in.createIntArray();
                    in.createFloatArray();
                    in.createStringArray();
                    if (ints != null && ints.length > 0) {
                        ui.post(() -> { if (generation == g) listener.onCanModuleSignal(code, ints); });
                    }
                    return true;
                }
            };
            int[] canCodes = { 1000, 1001, 1002, 1003 };
            for (int code : canCodes) {
                if (generation != g) break;
                register(service, cb, code, true);
                cleanup.add(() -> { try { register(service, cb, code, false); } catch (Exception ignored) {} });
            }
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }

    private static void register(IBinder s, Binder cb, int code, boolean add) throws RemoteException {
        Parcel p = Parcel.obtain();
        try {
            p.writeInterfaceToken(MOD);
            p.writeStrongBinder(cb);
            p.writeInt(code);
            if (add) p.writeInt(1);
            if (!s.transact(add ? 3 : 4, p, null, IBinder.FLAG_ONEWAY)) throw new RemoteException();
        } finally {
            p.recycle();
        }
    }

    private void postStatus(String msg, boolean ok) {
        ui.post(() -> listener.onFytStatus(msg, ok));
    }
}
