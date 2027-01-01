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

    private static final int[] MAIN_CODES = new int[]{0, 1, 2, 12, 34, 41, 46, 51, 114, 115};
    private static final ExecutorService IO = Executors.newSingleThreadExecutor();

    public interface Listener {
        void onFytStatus(String status, boolean connected);
        void onMcuVersion(String version);
        void onMainSignal(int code, String value);
        default void onDecoderVersion(String version) {}
        default void onDecoderUpdater(int code, int value) {}
        default void onDecoderChunk(int[] ints) {}
        default void onDecoderFrame(byte[] frame) {}
        default void onCanModuleSignal(int code, int[] ints) {}
    }

    private final Context context;
    private final Listener listener;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final List<Runnable> cleanup = new ArrayList<>();
    private volatile boolean bound;
    private volatile int generation;
    private volatile IBinder mainModule;
    private volatile boolean receivedMcuVersion;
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
     * Route B safe flash trigger. Revalidates a single source snapshot, stages a unique read-only
     * copy, and sends main-module command 27 with fixed args {3, 0, 0} and that copy's path.
     * Never sends unsafe sub-commands 0, 1, 2, 4, or 5.
     */
    public String flashMcuRouteB(File stm32udFile) {
        return flashMcuRouteB(stm32udFile, null, null);
    }

    /**
     * Verify again just before dispatch. The vendor accepts a path only and may open it later.
     */
    public String flashMcuRouteB(File stm32udFile, File signatureFile, String expectedSha256) {
        IBinder m = mainModule;
        if (m == null || !m.isBinderAlive()) {
            return "Refused: FYT main module is not connected";
        }
        UpdaterRules.PreparedFlash prepared = UpdaterRules.prepareForFlash(stm32udFile, signatureFile, expectedSha256,
                ReleaseKey.RSA, ReleaseKey.ALLOW_UNSIGNED_FLASH);
        if (!prepared.ready()) {
            return prepared.error;
        }
        Staging.SealedCopy sealed;
        try {
            sealed = Staging.stageDispatch(context, prepared);
        } catch (java.io.IOException e) {
            return "Failed: Route B staging failed: " + e.getMessage();
        }
        String version = sealed.prepared.validation.version;
        Parcel p = Parcel.obtain();
        try {
            p.writeInterfaceToken(MOD);
            p.writeInt(CMD_MCU_UPDATE);
            p.writeIntArray(ROUTE_B_ARGS);
            p.writeFloatArray(null);
            p.writeStringArray(new String[]{sealed.file.getAbsolutePath()});
            if (m != mainModule || !m.isBinderAlive()) return "Refused: FYT service changed during staging";
            try {
                String error = UpdaterRules.verifyStagedBytes(prepared,
                        UpdaterRules.readExact(sealed.file, UpdateValidator.LIMIT + 1));
                if (error != null) return "Refused: " + error;
            } catch (java.io.IOException | RuntimeException e) {
                return "Refused: cannot recheck Route B file: " + e.getMessage();
            }
            if (!m.transact(1, p, null, IBinder.FLAG_ONEWAY)) {
                return "Failed: Binder transact returned false. Reboot Android before retrying.";
            }
            return "QUEUED: Route B update; completion unverified (cmd 27, sub 3) for " + version
                    + " [" + sealed.sha256.substring(0, 12) + "]";
        } catch (RemoteException e) {
            return "Failed: " + e.getMessage() + ". Reboot Android before retrying.";
        } finally {
            p.recycle();
        }
    }

    private void invalidate() {
        generation++;
        mainModule = null;
        receivedMcuVersion = false;
        IO.execute(() -> {
            for (Runnable r : cleanup) r.run();
            cleanup.clear();
        });
    }

    @Override
    public void onServiceConnected(ComponentName name, IBinder kit) {
        if (!bound) return;
        invalidate();
        int g = generation;
        postStatus("Connected to com.syu.ms · subscribing", true);
        IO.execute(() -> {
            try {
                IBinder m = subscribeMain(kit, g);
                boolean canOk = subscribeCan(kit, g, 7);
                if (canOk && generation == g) subscribeCan(kit, g, 14);
                ui.post(() -> {
                    if (g == generation) {
                        mainModule = m;
                        // A stable subscription resets the bounded rebind budget.
                        rebindAttempts = 0;
                        listener.onFytStatus(canOk
                                ? "Connected to FYT main + CAN module (Route B ready)"
                                : "Connected to FYT main module (Route B ready)", true);
                    }
                });
            } catch (Exception e) {
                String detail = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
                ui.post(() -> {
                    if (g != generation) return;
                    closeAndRebind("FYT service bind error: " + detail);
                });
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
                if (code == 114 || code == 115) {
                    // DeviceTest reads only the first integer. No physical scale is specified.
                    if (ints != null && ints.length > 0) {
                        String value = Integer.toString(ints[0]);
                        ui.post(() -> { if (generation == g) listener.onMainSignal(code, value); });
                    }
                    return true;
                }
                if (code == 34) {
                    String ver = CompanionHelpers.extractMcuVersion(strs);
                    if (ver != null) {
                        receivedMcuVersion = true;
                        ui.post(() -> { if (generation == g) listener.onMcuVersion(ver); });
                    }
                } else {
                    String maybeVer = CompanionHelpers.extractMcuVersion(strs);
                    if (maybeVer != null && !receivedMcuVersion && CompanionHelpers.looksLikeMcuVersion(maybeVer)) {
                        receivedMcuVersion = true;
                        ui.post(() -> { if (generation == g) listener.onMcuVersion(maybeVer); });
                    }
                    String val = CompanionHelpers.formatFytSignal(ints, floats, strs);
                    if (val != null) {
                        ui.post(() -> { if (generation == g) listener.onMainSignal(code, val); });
                    }
                }
                return true;
            }
        };
        for (int code : MAIN_CODES) {
            if (generation != g) break;
            try {
                register(service, cb, code, true);
            } catch (RemoteException | RuntimeException unavailable) {
                if (code == 114 || code == 115) continue;
                throw unavailable;
            }
            cleanup.add(() -> { try { register(service, cb, code, false); } catch (Exception ignored) {} });
        }
        if (generation == g && !receivedMcuVersion) {
            // Exported Main.get only implements query 0. Version 34 is callback-only.
            String probed = readMcuVersionProp();
            if (probed != null) {
                final String ver = probed;
                receivedMcuVersion = true;
                ui.post(() -> { if (generation == g) listener.onMcuVersion(ver); });
            }
        }
        return service;
    }

    /** One independent subscription for the process-wide link, including the thermal service. */
    static final class Port extends Binder {
        final IBinder module;
        final java.util.function.BiConsumer<Port, byte[]> receive;

        Port(IBinder kit, java.util.function.BiConsumer<Port, byte[]> receive) throws RemoteException {
            this.receive = receive;
            if (!KIT.equals(kit.getInterfaceDescriptor())) throw new RemoteException("Unknown toolkit");
            Parcel p = Parcel.obtain(), r = Parcel.obtain();
            try {
                p.writeInterfaceToken(KIT);
                p.writeInt(NativeUart.MODULE);
                if (!kit.transact(1, p, r, 0)) throw new RemoteException("No module 8");
                r.readException();
                module = r.readStrongBinder();
            } finally {
                p.recycle();
                r.recycle();
            }
            if (module == null || !MOD.equals(module.getInterfaceDescriptor())) throw new RemoteException("No UART module");
            register(module, this, NativeUart.CHANNEL, true);
        }

        void close() {
            try { register(module, this, NativeUart.CHANNEL, false); } catch (Exception ignored) {}
        }

        boolean write(int[] data) {
            Parcel p = Parcel.obtain();
            try {
                p.writeInterfaceToken(MOD);
                p.writeInt(NativeUart.CHANNEL);
                p.writeIntArray(data);
                p.writeFloatArray(null);
                p.writeStringArray(null);
                return module.transact(1, p, null, IBinder.FLAG_ONEWAY);
            } catch (RemoteException | RuntimeException e) {
                return false;
            } finally {
                p.recycle();
            }
        }

        @Override protected boolean onTransact(int what, Parcel in, Parcel reply, int flags) throws RemoteException {
            if (what == INTERFACE_TRANSACTION) {
                if (reply != null) reply.writeString(CB);
                return true;
            }
            if (what != 1) return super.onTransact(what, in, reply, flags);
            in.enforceInterface(CB);
            if (in.readInt() == NativeUart.CHANNEL) {
                byte[] payload = NativeUart.reply(in.createIntArray());
                if (payload != null) receive.accept(this, payload);
            }
            return true;
        }
    }

    private static String getSystemProperty(String key) {
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            Object val = sp.getMethod("get", String.class, String.class).invoke(null, key, "");
            if (val instanceof String) {
                String s = ((String) val).trim();
                if (!s.isEmpty() && !"null".equalsIgnoreCase(s)) return s;
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    static boolean reverseFrontDoors() {
        return Boolean.parseBoolean(getSystemProperty("persist.syu.reversefrontdoor"));
    }

    static boolean reverseTemperatureZones() {
        return Boolean.parseBoolean(getSystemProperty("persist.fyt.reversetemp"));
    }

    static String readMcuVersionProp() {
        String[] keys = {
            "sys.fyt.mcu_version",
            "ro.fyt.mcu_version",
            "persist.fyt.mcu_version",
            "sys.syu.mcu_version",
            "persist.syu.mcu_ver"
        };
        for (String k : keys) {
            String v = getSystemProperty(k);
            if (v != null) return v;
        }
        return null;
    }

    /** Compact read-only FYT platform summary for diagnostics. */
    static String readPlatformSummary() {
        String platform = getSystemProperty("ro.fyt.platform");
        String mcuType = getSystemProperty("ro.fyt.mcu_type");
        String mfr = getSystemProperty("ro.build.fytmanufacturer");
        StringBuilder sb = new StringBuilder();
        if (platform != null) sb.append("platform=").append(platform);
        if (mcuType != null) {
            if (sb.length() > 0) sb.append(" | ");
            sb.append("mcu_type=").append(mcuType);
        }
        if (mfr != null) {
            if (sb.length() > 0) sb.append(" | ");
            sb.append("fyt_mfr=").append(mfr);
        }
        return sb.toString();
    }

    /** Read-only CAN data (7) and optional decoder updater diagnostics (14). */
    private boolean subscribeCan(IBinder kit, int g, int module) {
        Parcel p = Parcel.obtain();
        Parcel r = Parcel.obtain();
        IBinder service;
        try {
            p.writeInterfaceToken(KIT);
            p.writeInt(module);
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
            // A new subscription always starts with an empty stream.
            DecoderStream stream = new DecoderStream();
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
                    String[] strings = in.createStringArray();
                    if (module == 14) {
                        if ((code == 100 || (code >= 0 && code <= 2)) && ints != null && ints.length == 1)
                            ui.post(() -> { if (generation == g) listener.onDecoderUpdater(code, ints[0]); });
                        return true;
                    }
                    if (code == 1005 && strings != null && strings.length > 0)
                        ui.post(() -> { if (generation == g) listener.onDecoderVersion(strings[0]); });
                    if (ints != null && ints.length > 0) {
                        ui.post(() -> {
                            if (generation != g) return;
                            if (code == DecoderStream.CODE) {
                                listener.onDecoderChunk(ints);
                                stream.accept(ints, listener::onDecoderFrame);
                            }
                            else {
                                if (code == 1000) stream.profile(ints.length == 1 ? ints[0] : 0);
                                listener.onCanModuleSignal(code, ints);
                            }
                        });
                    }
                    return true;
                }
            };
            boolean subscribed = false;
            for (int code : module == 14 ? new int[]{100, 2, 0, 1} : SyuDiscovery.subscriptions()) {
                if (generation != g) break;
                try {
                    register(service, cb, code, true);
                } catch (RemoteException | RuntimeException unavailable) {
                    continue;
                }
                subscribed = true;
                cleanup.add(() -> { try { register(service, cb, code, false); } catch (Exception ignored) {} });
            }
            return subscribed;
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
