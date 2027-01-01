package org.openfyt.companion;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Native FYT Binder transport with opt-in USB-Serial (115200 8N1) for bench use.
 * Requests Android USB host permission when needed, listens for attach/detach events, and
 * configures CDC-ACM, CP210x, CH340/CH341, and FTDI adapters.
 */
public final class SerialLink {
    public static final String ACTION_USB_PERMISSION = "org.openfyt.companion.USB_PERMISSION";
    private static final String PERMISSION_INTERNAL = "org.openfyt.companion.permission.INTERNAL";

    public interface Listener {
        void onSerialStatus(String status, boolean connected);
        void onFrame(byte[] payload);
    }

    private static SerialLink sharedInstance;
    private static int sharedRefs;

    public static synchronized SerialLink shared(Context context) {
        if (sharedInstance == null || sharedInstance.closed) {
            sharedRefs = 0;
            sharedInstance = new SerialLink(context.getApplicationContext());
        }
        sharedInstance.registerReceiver();
        return sharedInstance;
    }

    /** Retain the process-wide link for one owner; every owner must close() once. */
    public static synchronized SerialLink retain(Context context) {
        SerialLink link = shared(context);
        sharedRefs = CompanionHelpers.nextRefs(sharedRefs, true);
        return link;
    }

    private final Context context;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private volatile Listener listener;
    private volatile boolean running;
    private boolean receiverRegistered;
    private volatile UsbDeviceConnection conn;
    private final ExecutorService control = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "OpenFYT-Control");
        t.setDaemon(true);
        return t;
    });
    private final ThreadPoolExecutor writer = new ThreadPoolExecutor(1, 1, 30, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(16), r -> {
                Thread t = new Thread(r, "OpenFYT-Write");
                t.setDaemon(true);
                return t;
            });
    private final AudioData.WriteEpoch epoch = new AudioData.WriteEpoch();
    {
        writer.allowCoreThreadTimeOut(true);
    }
    private UsbInterface iface, ctrlIface;
    private UsbEndpoint epIn, epOut;
    private UsbDevice activeDevice;
    private Thread reader;
    private volatile String lastStatus = "UART idle";
    private volatile boolean lastConnected = false;
    private final boolean sharedHandle;
    private volatile boolean closed;
    private boolean autoReconnect;
    private Runnable reconnectTask;
    private int reconnectAttempts;

    @SuppressWarnings("deprecation")
    private static UsbDevice usbDeviceExtra(Intent intent) {
        if (intent == null) return null;
        if (Build.VERSION.SDK_INT >= 33) {
            return intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice.class);
        }
        return intent.getParcelableExtra(UsbManager.EXTRA_DEVICE);
    }

    /** The answer to our permission request. Asks Android for the result and does not trust the intent. */
    private final BroadcastReceiver permissionReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context ctx, Intent intent) {
            // Re-enumerate supported adapters and check permission with UsbManager.
            connectFirstUsb(false);
        }
    };

    /** Only the system can send these two actions. */
    private final BroadcastReceiver usbReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context ctx, Intent intent) {
            String action = intent != null ? intent.getAction() : null;
            if (UsbManager.ACTION_USB_DEVICE_ATTACHED.equals(action)) {
                if (!isConnected()) connectFirstUsb();
            } else if (UsbManager.ACTION_USB_DEVICE_DETACHED.equals(action)) {
                UsbDevice dev = usbDeviceExtra(intent);
                if (dev != null && activeDevice != null && dev.getDeviceId() == activeDevice.getDeviceId()) {
                    runOnControl(() -> {
                        closeConnection();
                        postStatus("USB-UART disconnected", false);
                        scheduleReconnect();
                    });
                }
            }
        }
    };

    private void runOnControl(Runnable task) {
        try {
            control.execute(task);
        } catch (RejectedExecutionException ignored) {
        }
    }

    private SerialLink(Context appContext) {
        this.context = appContext;
        this.sharedHandle = true;
        registerReceiver();
    }

    public SerialLink(Context context, Listener listener) {
        this.context = context.getApplicationContext();
        this.listener = listener;
        this.sharedHandle = false;
        registerReceiver();
    }

    public void clearListener(Listener owner) {
        if (listener == owner) listener = null;
    }

    public void setListener(Listener l) {
        this.listener = l;
        if (l != null) {
            autoReconnect = true;
            registerReceiver();
            final String st = lastStatus;
            final boolean ok = lastConnected;
            ui.post(() -> {
                Listener cur = this.listener;
                if (cur == l) cur.onSerialStatus(st, ok);
            });
        }
    }

    private synchronized void registerReceiver() {
        if (receiverRegistered) return;
        IntentFilter answer = new IntentFilter(ACTION_USB_PERMISSION);
        IntentFilter f = new IntentFilter();
        f.addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED);
        f.addAction(UsbManager.ACTION_USB_DEVICE_DETACHED);
        if (Build.VERSION.SDK_INT >= 33) {
            context.registerReceiver(usbReceiver, f, Context.RECEIVER_EXPORTED);
            context.registerReceiver(permissionReceiver, answer, Context.RECEIVER_NOT_EXPORTED);
        } else {
            context.registerReceiver(usbReceiver, f);
            context.registerReceiver(permissionReceiver, answer, PERMISSION_INTERNAL, null);
        }
        receiverRegistered = true;
    }

    // All route changes and Binder lifecycle events run on the control executor.
    private volatile FytServiceClient.Port port;
    private volatile boolean nativeReady, usbSelected, suspended;
    private android.content.ServiceConnection binding;
    private int probes;
    private Runnable replyDeadline;

    // Arm only on a requested F2. An idle dashboard must not keep the MCU awake.
    private void expectDiag(FytServiceClient.Port source) {
        if (port != source || suspended || closed || replyDeadline != null) return;
        replyDeadline = new Runnable() {
            @Override public void run() {
                runOnControl(() -> {
                    if (replyDeadline == this && source == port && !suspended)
                        nativeOffline("FYT UART diagnostic timeout");
                });
            }
        };
        ui.postDelayed(replyDeadline, 5000);
    }

    private void cancelDeadline() {
        if (replyDeadline != null) ui.removeCallbacks(replyDeadline);
        replyDeadline = null;
    }

    private final Runnable probeTimer = () -> runOnControl(this::probe);

    public boolean isUsbSelected() { return usbSelected; }
    public boolean isNative() { return nativeReady; }
    public boolean isConnected() { return nativeReady || (running && conn != null && epOut != null); }

    public void connectPreferred() {
        if (closed || suspended || isConnected()) return;
        if (usbSelected) { connectFirstUsb(false); return; }
        runOnControl(() -> {
            if (binding == null && !usbSelected && !closed && !suspended) bindNative();
        });
    }

    public void selectUsb(boolean usb) {
        runOnControl(() -> {
            if (closed || suspended) return;
            cancelReconnect();
            stopNative();
            closeConnection();
            usbSelected = usb;
            postStatus(usb ? "Scanning USB-UART…" : "Checking FYT UART…", false);
            if (usb) connectFirstUsbBlocking(true, false);
            else bindNative();
        });
    }

    public void suspendForUpdate() {
        suspended = true;
        invalidateWrites();
        ui.removeCallbacks(probeTimer);
        runOnControl(this::stopNative);
    }

    private void bindNative() {
        postStatus("Checking FYT internal UART…", false);
        binding = new android.content.ServiceConnection() {
            public void onServiceConnected(android.content.ComponentName name, android.os.IBinder kit) {
                runOnControl(() -> {
                    if (binding != this || closed || suspended) return;
                    try {
                        port = new FytServiceClient.Port(kit, (source, payload) ->
                                runOnControl(() -> received(source, payload)));
                        probes = 0;
                        probe();
                    } catch (Exception unavailable) {
                        nativeOffline("FYT module 8 unavailable");
                    }
                });
            }
            public void onServiceDisconnected(android.content.ComponentName name) {
                runOnControl(() -> {
                    if (binding == this) nativeOffline("FYT UART disconnected");
                });
            }
            public void onBindingDied(android.content.ComponentName name) { onServiceDisconnected(name); }
            public void onNullBinding(android.content.ComponentName name) { onServiceDisconnected(name); }
        };
        try {
            Intent intent = new Intent().setClassName("com.syu.ms", "app.ToolkitService");
            if (context.bindService(intent, binding, Context.BIND_AUTO_CREATE)) {
                ui.postDelayed(probeTimer, 4000);
                return;
            }
        } catch (RuntimeException ignored) {}
        binding = null;
        nativeOffline("FYT service unavailable");
    }

    private void stopNative() {
        cancelDeadline();
        ui.removeCallbacks(probeTimer);
        nativeReady = false;
        invalidateWrites();
        if (port != null) port.close();
        port = null;
        if (binding != null) {
            try { context.unbindService(binding); } catch (IllegalArgumentException ignored) {}
            binding = null;
        }
    }

    private void nativeOffline(String reason) {
        stopNative();
        postStatus(reason + " · Tap UART to retry or choose USB", false);
    }

    private void probe() {
        ui.removeCallbacks(probeTimer);
        if (closed || suspended || usbSelected || binding == null) return;
        if (port == null || probes >= 3 || !port.write(NativeUart.request(OpenFytProtocol.cmdDiag()))) {
            nativeOffline("No native F2 reply · Requires OpenFYT bridge firmware");
            return;
        }
        probes++;
        ui.postDelayed(probeTimer, 1500);
    }

    private void received(FytServiceClient.Port source, byte[] payload) {
        if (source != port || suspended || closed) return;
        boolean diag = OpenFytProtocol.decodeDiag(payload) != null;
        if (diag) cancelDeadline();
        if (!nativeReady) {
            if (!diag) return;
            nativeReady = true;
            postStatus("FYT internal UART · OpenFYT bridge verified", true);
        }
        probes = 0;
        ui.removeCallbacks(probeTimer);
        int observed = epoch.current();
        ui.post(() -> {
            Listener l = listener;
            if (l != null && source == port && !suspended && epoch.valid(observed)) l.onFrame(payload);
        });
    }

    private boolean sendNative(FytServiceClient.Port source, byte[] frame, int observed,
                               java.util.function.BooleanSupplier valid, Runnable failed, WriteReceipt receipt) {
        int[] data = NativeUart.request(frame);
        if (data == null) return false;
        try {
            writer.execute(() -> {
                if (!epoch.valid(observed) || source != port || !nativeReady || suspended) return;
                if (valid != null && !valid.getAsBoolean()) {
                    if (failed != null) ui.post(failed);
                    return;
                }
                if (data.length == 5 && data[0] == 0xF7 && data[4] == 0xF2)
                    runOnControl(() -> expectDiag(source));
                boolean submitted = source.write(data);
                if (receipt != null) receipt.complete(submitted ? WriteReceipt.State.BINDER_SUBMITTED : WriteReceipt.State.FAILED);
                if (!submitted) {
                    if (failed != null) ui.post(failed);
                    runOnControl(() -> { if (port == source) nativeOffline("FYT UART write failed"); });
                }
            });
            return true;
        } catch (RejectedExecutionException full) {
            return false;
        }
    }
    public String status() { return lastStatus; }

    public void connectFirstUsb() {
        connectFirstUsb(true);
    }

    public void connectFirstUsb(boolean allowPrompt) {
        connectFirstUsb(allowPrompt, false);
    }

    private void connectFirstUsb(boolean allowPrompt, boolean retry) {
        if (closed || suspended || !usbSelected || isConnected()) return;
        autoReconnect = true;
        runOnControl(() -> connectFirstUsbBlocking(allowPrompt, retry));
    }

    private synchronized void connectFirstUsbBlocking(boolean allowPrompt, boolean retry) {
        if (closed || suspended || !usbSelected || isConnected()) return;
        if (retry) {
            // Keep the attempt counter so a failing retry backs off instead of looping at 1 s.
            ui.removeCallbacks(reconnectTask);
            reconnectTask = null;
        } else {
            cancelReconnect();
        }
        closeConnection();
        UsbManager mgr = (UsbManager) context.getSystemService(Context.USB_SERVICE);
        if (mgr == null) {
            postStatus("USB host unavailable", false);
            scheduleReconnect();
            return;
        }
        Map<String, UsbDevice> devices = mgr.getDeviceList();
        if (devices == null) {
            postStatus("No USB-UART adapter detected", false);
            scheduleReconnect();
            return;
        }
        UsbDevice needsPerm = null;
        boolean openFailed = false;
        StringBuilder otherUsb = new StringBuilder();
        for (UsbDevice dev : devices.values()) {
            if (!isSerial(dev)) {
                if (otherUsb.length() < 48) {
                    if (otherUsb.length() > 0) otherUsb.append(", ");
                    otherUsb.append(String.format(java.util.Locale.US, "%04X:%04X",
                            dev.getVendorId(), dev.getProductId()));
                }
                continue;
            }
            if (mgr.hasPermission(dev)) {
                if (openDevice(mgr, dev)) return;
                openFailed = true;
            } else if (needsPerm == null) {
                needsPerm = dev;
            }
        }
        if (needsPerm != null) {
            if (!allowPrompt) {
                postStatus("USB permission required · Tap Retry USB-UART", false);
                scheduleReconnect();
                return;
            }
            postStatus("Requesting USB-UART permission…", false);
            Intent permIntent = new Intent(ACTION_USB_PERMISSION);
            permIntent.setPackage(context.getPackageName());
            int flags = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
            try {
                PendingIntent pi = PendingIntent.getBroadcast(context, 0, permIntent, flags);
                mgr.requestPermission(needsPerm, pi);
            } catch (RuntimeException e) {
                postStatus("USB permission request failed", false);
                scheduleReconnect();
            }
            return;
        }
        if (openFailed) {
            scheduleReconnect();
            return;
        }
        postStatus(otherUsb.length() > 0
                ? "No USB-UART adapter found (USB seen: " + otherUsb + ")"
                : "No USB-UART adapter detected", false);
        scheduleReconnect();
    }

    /** Cancellable 1→15 s backoff; retries never prompt for USB permission. */
    private void cancelReconnect() {
        ui.removeCallbacks(reconnectTask);
        reconnectTask = null;
        reconnectAttempts = 0;
    }

    private void scheduleReconnect() {
        if (!autoReconnect || closed || reconnectTask != null || isConnected()) return;
        long delay = CompanionHelpers.backoffDelayMs(reconnectAttempts);
        reconnectAttempts++;
        reconnectTask = () -> {
            reconnectTask = null;
            if (!autoReconnect || closed || isConnected()) return;
            connectFirstUsb(false, true);
        };
        ui.postDelayed(reconnectTask, delay);
    }

    /** Known bridge chips and CDC-ACM only: a USB stick or phone also has a bulk pair. */
    private static boolean isSerial(UsbDevice dev) {
        return CompanionHelpers.serialBridgeKind(dev.getVendorId(), cdcControl(dev) >= 0) != null;
    }

    private static UsbInterface cdcControlInterface(UsbDevice dev) {
        for (int i = 0; i < dev.getInterfaceCount(); i++) {
            UsbInterface uif = dev.getInterface(i);
            if (uif.getInterfaceClass() == UsbConstants.USB_CLASS_COMM && uif.getInterfaceSubclass() == 2) return uif;
        }
        return null;
    }

    /** Number of the CDC-ACM control interface, or -1. */
    private static int cdcControl(UsbDevice dev) {
        UsbInterface uif = cdcControlInterface(dev);
        return uif != null ? uif.getId() : -1;
    }

    private synchronized boolean openDevice(UsbManager mgr, UsbDevice dev) {
        closeConnection();
        UsbInterface cdcCtrl = cdcControlInterface(dev);
        for (int i = 0; i < dev.getInterfaceCount(); i++) {
            UsbInterface uif = dev.getInterface(i);
            UsbEndpoint inEp = null, outEp = null;
            for (int e = 0; e < uif.getEndpointCount(); e++) {
                UsbEndpoint ep = uif.getEndpoint(e);
                if (ep.getType() == UsbConstants.USB_ENDPOINT_XFER_BULK) {
                    if (ep.getDirection() == UsbConstants.USB_DIR_IN) inEp = ep;
                    else outEp = ep;
                }
            }
            int vid = dev.getVendorId();
            boolean data = cdcCtrl == null
                    ? CompanionHelpers.serialBridgeKind(vid, false) != null
                    : uif.getInterfaceClass() == UsbConstants.USB_CLASS_CDC_DATA;
            if (data && inEp != null && outEp != null) {
                UsbDeviceConnection c;
                try {
                    c = mgr.openDevice(dev);
                } catch (SecurityException refused) {      // Permission withdrawn or adapter unplugged.
                    postStatus("USB permission denied", false);
                    return false;
                }
                if (c == null) {
                    postStatus("USB-UART open failed (device busy or revoked)", false);
                    return false;
                }
                if (c.claimInterface(uif, true)) {
                    UsbInterface claimedCtrl = null;
                    if (cdcCtrl != null && cdcCtrl != uif && c.claimInterface(cdcCtrl, true)) {
                        claimedCtrl = cdcCtrl;
                    }
                    if ((cdcCtrl != null && claimedCtrl == null) || !configure115200(c, dev, uif)) {
                        c.close();
                        postStatus(chipLabel(dev) + " setup failed", false);
                        return false;
                    }
                    this.conn = c;
                    this.iface = uif;
                    this.ctrlIface = claimedCtrl;
                    this.epIn = inEp;
                    this.epOut = outEp;
                    this.activeDevice = dev;
                    this.running = true;
                    cancelReconnect();
                    postStatus("USB-UART connected: " + chipLabel(dev), true);
                    startReader();
                    return true;
                }
                c.close();
                postStatus("USB-UART claimInterface failed", false);
                return false;
            }
        }
        postStatus("USB-UART missing bulk endpoints", false);
        return false;
    }

    private static String chipLabel(UsbDevice dev) {
        String kind = CompanionHelpers.serialBridgeKind(dev.getVendorId(), cdcControl(dev) >= 0);
        return (kind != null ? kind : "Serial") + " 115200";
    }

    /** Configures 115200 8N1 for CP210x, CH340/CH341, FTDI, PL2303, and CDC-ACM (incl. CH9102/CH343) bridges. */
    private static boolean configure115200(UsbDeviceConnection c, UsbDevice dev, UsbInterface uif) {
        String kind = CompanionHelpers.serialBridgeKind(dev.getVendorId(), cdcControl(dev) >= 0);
        int ifId = uif.getId();
        if ("CP210x".equals(kind)) {
            // Silicon Labs CP210x
            if (c.controlTransfer(0x41, 0x00, 0x0001, ifId, null, 0, 200) != 0) return false;
            byte[] baud = new byte[]{0x00, (byte) 0xC2, 0x01, 0x00};
            if (c.controlTransfer(0x41, 0x1E, 0, ifId, baud, baud.length, 200) != baud.length) return false;
            if (c.controlTransfer(0x41, 0x03, 0x0800, ifId, null, 0, 200) != 0) return false;
            if (c.controlTransfer(0x41, 0x07, 0x0303, ifId, null, 0, 200) != 0) return false;
        } else if ("FTDI".equals(kind)) {
            // FTDI FT232R / FT2232 / FT231X
            if (c.controlTransfer(0x40, 0x00, 0x0000, ifId + 1, null, 0, 200) != 0) return false;
            if (c.controlTransfer(0x40, 0x04, 0x0008, ifId + 1, null, 0, 200) != 0) return false;
            if (c.controlTransfer(0x40, 0x03, 0x001A, ifId + 1, null, 0, 200) != 0) return false;
            if (c.controlTransfer(0x40, 0x01, 0x0303, ifId + 1, null, 0, 200) != 0) return false;
        } else if ("CH340".equals(kind)) {
            // WCH CH340 / CH341 (legacy vendor protocol)
            if (c.controlTransfer(0x40, 0xA1, 0, 0, null, 0, 200) != 0) return false;
            if (c.controlTransfer(0x40, 0x9A, 0x1312, 0xCC03, null, 0, 200) != 0) return false;
            if (c.controlTransfer(0x40, 0x9A, 0x0F2C, 0x0008, null, 0, 200) != 0) return false;
            if (c.controlTransfer(0x40, 0x9A, 0x2518, 0x00C3, null, 0, 200) != 0) return false;
            if (c.controlTransfer(0x40, 0xA4, 0x9F, 0, null, 0, 200) != 0) return false;
        } else if ("PL2303".equals(kind)) {
            // Prolific PL2303 / PL2303HX
            byte[] lineCoding = new byte[]{0x00, (byte) 0xC2, 0x01, 0x00, 0x00, 0x00, 0x08};
            if (c.controlTransfer(0x40, 0x01, 0x0000, 0x0001, null, 0, 200) != 0) return false;
            if (c.controlTransfer(0x40, 0x01, 0x0001, 0x0000, null, 0, 200) != 0) return false;
            if (c.controlTransfer(0x40, 0x01, 0x0002, 0x0044, null, 0, 200) != 0) return false;
            if (c.controlTransfer(0x21, 0x20, 0, 0, lineCoding, lineCoding.length, 200) != lineCoding.length) return false;
            if (c.controlTransfer(0x21, 0x22, 0x03, 0, null, 0, 200) != 0) return false;
        } else {
            // CDC-ACM line coding 115200 8N1 (incl. CH9102/CH343/RP2040/STM32), addressed to the control interface
            ifId = Math.max(0, cdcControl(dev));
            byte[] lineCoding = new byte[]{0x00, (byte) 0xC2, 0x01, 0x00, 0x00, 0x00, 0x08};
            if (c.controlTransfer(0x21, 0x20, 0, ifId, lineCoding, lineCoding.length, 200) != lineCoding.length) return false;
            if (c.controlTransfer(0x21, 0x22, 0x03, ifId, null, 0, 200) != 0) return false;
        }
        return true;
    }

    /** Returns queue admission only. A matching MCU response is required for confirmation. */
    public boolean send(byte[] framed) { return send(framed, null); }

    public boolean send(byte[] framed, java.util.function.BooleanSupplier valid) {
        return send(framed, valid, null);
    }

    /** Current link/write epoch; callers may bind queued writes explicitly (AIP-022). */
    public int epoch() { return epoch.current(); }

    /** Invalidates every queued write without dropping the physical USB connection. */
    public void invalidateWrites() {
        epoch.invalidate();
        writer.getQueue().clear();
    }

    public boolean send(byte[] framed, int expectedEpoch, java.util.function.BooleanSupplier valid, Runnable failed) {
        return enqueue(framed, expectedEpoch, valid, failed, null);
    }

    boolean send(byte[] framed, java.util.function.BooleanSupplier valid, Runnable failed) {
        return enqueue(framed, epoch.current(), valid, failed, null);
    }

    boolean sendTracked(byte[] frame, int observed, WriteReceipt receipt) {
        boolean queued = enqueue(frame, observed, () -> receipt.status(epoch.current(),
                android.os.SystemClock.elapsedRealtime()) == WriteReceipt.State.QUEUED, null, receipt);
        if (!queued) receipt.complete(WriteReceipt.State.REJECTED);
        return queued;
    }

    private boolean enqueue(byte[] framed, int observed, java.util.function.BooleanSupplier valid,
                            Runnable failed, WriteReceipt receipt) {
        if (suspended || closed || !epoch.valid(observed)) return false;
        FytServiceClient.Port source = port;
        if (source != null && nativeReady) return sendNative(source, framed, observed, valid, failed, receipt);
        UsbDeviceConnection c = conn;
        UsbEndpoint out = epOut;
        if (!running || c == null || out == null || !epoch.valid(observed)) return false;
        try {
            writer.execute(() -> {
                if (epoch.valid(observed) && running && c == conn && (valid == null || valid.getAsBoolean())) {
                    // A detached device or a short transfer leaves the command unconfirmed.
                    // Never automatically replay writes against a replacement connection.
                    int written;
                    try {
                        written = c.bulkTransfer(out, framed, framed.length, 300);
                    } catch (RuntimeException detached) {
                        written = -1;
                    }
                    if (receipt != null) receipt.complete(written == framed.length
                            ? WriteReceipt.State.USB_TRANSFERRED : WriteReceipt.State.FAILED);
                    if (written != framed.length) {
                        if (failed != null) ui.post(failed);
                        recoverConnection(c, "USB-UART write failed");
                    }
                } else if (epoch.valid(observed) && failed != null) {
                    ui.post(failed);
                }
            });
            return true;
        } catch (RejectedExecutionException full) {
            return false;
        }
    }

    private void recoverConnection(UsbDeviceConnection failed, String reason) {
        runOnControl(() -> {
            if (closed || conn != failed) return;
            closeConnection();
            postStatus(reason, false);
            scheduleReconnect();
        });
    }

    private void startReader() {
        UsbDeviceConnection c = conn;
        UsbEndpoint in = epIn;
        UsbDevice dev = activeDevice;
        reader = new Thread(() -> {
            byte[] buf = new byte[512];
            ByteArrayOutputStream acc = new ByteArrayOutputStream();
            while (running && c == conn) {
                // Bind each read to the epoch it started in. An invalidation drops this batch,
                // but the next read picks up the new epoch and keeps receiving on the open link.
                int readEpoch = epoch.current();
                int n;
                try {
                    n = c.bulkTransfer(in, buf, buf.length, 150);
                } catch (RuntimeException detached) {
                    recoverConnection(c, "USB-UART read failed");
                    break;
                }
                if (n < 0) {
                    // Some Android bulkTransfer builds return negative for both timeout and
                    // a detached/revoked device. Only tear down when the device is really gone.
                    if (!usbDeviceActive(dev)) {
                        recoverConnection(c, "USB-UART read failed");
                        break;
                    }
                    try {
                        Thread.sleep(150);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                    continue;
                }
                if (n > 0) {
                    if (dev != null && dev.getVendorId() == 0x0403) {
                        int pkt = Math.max(64, in.getMaxPacketSize());
                        for (int off = 0; off < n; off += pkt) {
                            int chunk = Math.min(pkt, n - off);
                            if (chunk > 2) acc.write(buf, off + 2, chunk - 2);
                        }
                    } else {
                        acc.write(buf, 0, n);
                    }
                    OpenFytProtocol.ParseResult res = OpenFytProtocol.parseFrames(acc.toByteArray());
                    acc.reset();
                    byte[] tail = res.leftover;
                    if (tail.length > 400) tail = Arrays.copyOfRange(tail, tail.length - 400, tail.length);
                    try { acc.write(tail); } catch (IOException ignored) {}
                    for (byte[] p : res.payloads) {
                        ui.post(() -> {
                            Listener l = listener;
                            if (l != null && running && c == conn && epoch.valid(readEpoch)) l.onFrame(p);
                        });
                    }
                }
            }
        }, "OpenFYT-Serial");
        reader.setDaemon(true);
        reader.start();
    }

    /** True only while the active adapter is still attached and permission remains granted. */
    private boolean usbDeviceActive(UsbDevice dev) {
        if (dev == null) return false;
        try {
            UsbManager mgr = (UsbManager) context.getSystemService(Context.USB_SERVICE);
            if (mgr == null || !mgr.hasPermission(dev)) return false;
            Map<String, UsbDevice> devices = mgr.getDeviceList();
            if (devices == null) return false;
            for (UsbDevice d : devices.values()) {
                if (d != null && d.getDeviceId() == dev.getDeviceId()) return true;
            }
        } catch (RuntimeException ignored) {
        }
        return false;
    }

    private synchronized void closeConnection() {
        epoch.invalidate();
        running = false;
        writer.getQueue().clear();
        lastConnected = false;
        lastStatus = "UART idle";
        Thread r = reader;
        reader = null;
        if (r != null) {
            r.interrupt();
            if (r != Thread.currentThread()) {
                try { r.join(250); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            }
        }
        if (conn != null) {
            if (ctrlIface != null) {
                try { conn.releaseInterface(ctrlIface); } catch (Exception ignored) {}
            }
            if (iface != null) {
                try { conn.releaseInterface(iface); } catch (Exception ignored) {}
            }
            try { conn.close(); } catch (Exception ignored) {}
            conn = null;
        }
        iface = null;
        ctrlIface = null;
        epIn = null;
        epOut = null;
        activeDevice = null;
    }

    public void close() {
        synchronized (SerialLink.class) {
            if (closed) return;
            if (sharedHandle) {
                if (sharedInstance == this) {
                    sharedRefs = CompanionHelpers.nextRefs(sharedRefs, false);
                    // Another owner still holds the link: release this reference only.
                    if (sharedRefs > 0) return;
                    sharedRefs = 0;
                    sharedInstance = null;
                }
            }
            closed = true;
            autoReconnect = false;
            cancelReconnect();
            if (receiverRegistered) {
                try { context.unregisterReceiver(usbReceiver); } catch (Exception ignored) {}
                try { context.unregisterReceiver(permissionReceiver); } catch (Exception ignored) {}
                receiverRegistered = false;
            }
        }
        writer.getQueue().clear();
        runOnControl(() -> { stopNative(); closeConnection(); });
        control.shutdown();
        writer.shutdown();
    }

    private void postStatus(String msg, boolean ok) {
        lastStatus = msg;
        lastConnected = ok;
        ui.post(() -> {
            Listener l = listener;
            if (l != null) l.onSerialStatus(msg, ok);
        });
    }
}
