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
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Direct USB-Serial link (115200 8N1) for talking OpenFYT 0xF0-0xF4 over a USB-UART adapter.
 * Requests Android USB host permission when needed, listens for attach/detach events, and
 * configures CDC-ACM, CP210x, CH340/CH341, and FTDI adapters.
 */
public final class SerialLink {
    public static final String ACTION_USB_PERMISSION = "org.openfyt.companion.USB_PERMISSION";

    public interface Listener {
        void onSerialStatus(String status, boolean connected);
        void onFrame(byte[] payload);
    }

    private static SerialLink sharedInstance;

    public static synchronized SerialLink shared(Context context) {
        if (sharedInstance == null) {
            sharedInstance = new SerialLink(context.getApplicationContext());
        }
        return sharedInstance;
    }

    private final Context context;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private volatile Listener listener;
    private volatile boolean running;
    private boolean receiverRegistered;
    private volatile UsbDeviceConnection conn;
    private final ThreadPoolExecutor writer = new ThreadPoolExecutor(1, 1, 30, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(16), r -> new Thread(r, "OpenFYT-Write"));
    private UsbInterface iface;
    private UsbEndpoint epIn, epOut;
    private UsbDevice activeDevice;
    private Thread reader;
    private String lastStatus = "USB-UART: Idle";
    private boolean lastConnected = false;

    private final BroadcastReceiver usbReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context ctx, Intent intent) {
            String action = intent != null ? intent.getAction() : null;
            if (ACTION_USB_PERMISSION.equals(action)) {
                UsbDevice dev = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE);
                boolean granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false);
                if (granted && dev != null) {
                    UsbManager mgr = (UsbManager) context.getSystemService(Context.USB_SERVICE);
                    if (mgr != null) openDevice(mgr, dev);
                } else {
                    postStatus("USB permission denied", false);
                }
            } else if (UsbManager.ACTION_USB_DEVICE_ATTACHED.equals(action)) {
                if (!isConnected()) connectFirstUsb();
            } else if (UsbManager.ACTION_USB_DEVICE_DETACHED.equals(action)) {
                UsbDevice dev = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE);
                if (dev != null && activeDevice != null && dev.getDeviceId() == activeDevice.getDeviceId()) {
                    closeConnection();
                    postStatus("USB-UART disconnected", false);
                }
            }
        }
    };

    private SerialLink(Context appContext) {
        this.context = appContext;
        registerReceiver();
    }

    public SerialLink(Context context, Listener listener) {
        this.context = context.getApplicationContext();
        this.listener = listener;
        registerReceiver();
    }

    public void setListener(Listener l) {
        this.listener = l;
        if (l != null) {
            registerReceiver();
            final String st = lastStatus;
            final boolean ok = lastConnected;
            ui.post(() -> {
                Listener cur = this.listener;
                if (cur == l) cur.onSerialStatus(st, ok);
            });
        }
    }

    private void registerReceiver() {
        if (receiverRegistered) return;
        IntentFilter f = new IntentFilter();
        f.addAction(ACTION_USB_PERMISSION);
        f.addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED);
        f.addAction(UsbManager.ACTION_USB_DEVICE_DETACHED);
        if (Build.VERSION.SDK_INT >= 33) {
            context.registerReceiver(usbReceiver, f, Context.RECEIVER_NOT_EXPORTED);
        } else {
            context.registerReceiver(usbReceiver, f);
        }
        receiverRegistered = true;
    }

    public boolean isConnected() { return running && conn != null && epOut != null; }

    public synchronized void connectFirstUsb() {
        if (isConnected()) return;
        closeConnection();
        UsbManager mgr = (UsbManager) context.getSystemService(Context.USB_SERVICE);
        if (mgr == null) {
            postStatus("USB host unavailable", false);
            return;
        }
        Map<String, UsbDevice> devices = mgr.getDeviceList();
        UsbDevice needsPerm = null;
        for (UsbDevice dev : devices.values()) {
            if (!isSerial(dev)) continue;
            if (mgr.hasPermission(dev)) {
                if (openDevice(mgr, dev)) return;
            } else if (needsPerm == null) {
                needsPerm = dev;
            }
        }
        if (needsPerm != null) {
            postStatus("Requesting USB-UART permission…", false);
            Intent permIntent = new Intent(ACTION_USB_PERMISSION);
            permIntent.setPackage(context.getPackageName());
            int flags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= 31) flags |= PendingIntent.FLAG_MUTABLE;
            PendingIntent pi = PendingIntent.getBroadcast(context, 0, permIntent, flags);
            mgr.requestPermission(needsPerm, pi);
            return;
        }
        postStatus("No USB-UART adapter found (FYT service mode active)", false);
    }

    /** Known bridge chips and CDC-ACM only: a USB stick or phone also has a bulk pair. */
    private static boolean isSerial(UsbDevice dev) {
        int vid = dev.getVendorId();
        if (vid == 0x10C4 || vid == 0x1A86 || vid == 0x0403) return true;
        return cdcControl(dev) >= 0;
    }

    /** Number of the CDC-ACM control interface, or -1. */
    private static int cdcControl(UsbDevice dev) {
        for (int i = 0; i < dev.getInterfaceCount(); i++) {
            UsbInterface uif = dev.getInterface(i);
            if (uif.getInterfaceClass() == UsbConstants.USB_CLASS_COMM && uif.getInterfaceSubclass() == 2) return uif.getId();
        }
        return -1;
    }

    private synchronized boolean openDevice(UsbManager mgr, UsbDevice dev) {
        closeConnection();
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
            boolean data = dev.getVendorId() == 0x10C4 || dev.getVendorId() == 0x1A86 || dev.getVendorId() == 0x0403
                    || uif.getInterfaceClass() == UsbConstants.USB_CLASS_CDC_DATA;
            if (data && inEp != null && outEp != null) {
                UsbDeviceConnection c = mgr.openDevice(dev);
                if (c != null && c.claimInterface(uif, true)) {
                    configure115200(c, dev, uif);
                    this.conn = c;
                    this.iface = uif;
                    this.epIn = inEp;
                    this.epOut = outEp;
                    this.activeDevice = dev;
                    this.running = true;
                    postStatus("USB-UART connected: " + chipLabel(dev.getVendorId()), true);
                    startReader();
                    return true;
                }
                if (c != null) c.close();
            }
        }
        return false;
    }

    private static String chipLabel(int vid) {
        if (vid == 0x10C4) return "CP210x 115200";
        if (vid == 0x1A86) return "CH340 115200";
        if (vid == 0x0403) return "FTDI 115200";
        return "CDC-ACM 115200";
    }

    /** Configures 115200 8N1 for CP210x, CH340/CH341, FTDI, and CDC-ACM bridges. */
    private static void configure115200(UsbDeviceConnection c, UsbDevice dev, UsbInterface uif) {
        int vid = dev.getVendorId();
        int ifId = uif.getId();
        if (vid == 0x10C4) {
            // Silicon Labs CP210x
            c.controlTransfer(0x41, 0x00, 0x0001, ifId, null, 0, 200);
            byte[] baud = new byte[]{0x00, (byte) 0xC2, 0x01, 0x00};
            c.controlTransfer(0x41, 0x1E, 0, ifId, baud, baud.length, 200);
            c.controlTransfer(0x41, 0x03, 0x0800, ifId, null, 0, 200);
            c.controlTransfer(0x41, 0x07, 0x0303, ifId, null, 0, 200);
        } else if (vid == 0x1A86) {
            // WCH CH340 / CH341
            c.controlTransfer(0x40, 0xA1, 0, 0, null, 0, 200);
            c.controlTransfer(0x40, 0x9A, 0x1312, 0xCC03, null, 0, 200);
            c.controlTransfer(0x40, 0x9A, 0x0F2C, 0x0008, null, 0, 200);
            c.controlTransfer(0x40, 0x9A, 0x2518, 0x00C3, null, 0, 200);
            c.controlTransfer(0x40, 0xA4, 0x9F, 0, null, 0, 200);
        } else if (vid == 0x0403) {
            // FTDI FT232R / FT2232 / FT231X
            c.controlTransfer(0x40, 0x00, 0x0000, ifId + 1, null, 0, 200);
            c.controlTransfer(0x40, 0x04, 0x0008, ifId + 1, null, 0, 200);
            c.controlTransfer(0x40, 0x03, 0x001A, ifId + 1, null, 0, 200);
            c.controlTransfer(0x40, 0x01, 0x0303, ifId + 1, null, 0, 200);
        } else {
            // CDC-ACM line coding 115200 8N1, addressed to the control interface
            ifId = Math.max(0, cdcControl(dev));
            byte[] lineCoding = new byte[]{0x00, (byte) 0xC2, 0x01, 0x00, 0x00, 0x00, 0x08};
            c.controlTransfer(0x21, 0x20, 0, ifId, lineCoding, lineCoding.length, 200);
            c.controlTransfer(0x21, 0x22, 0x03, ifId, null, 0, 200);
        }
    }

    /** Returns queue admission only. A matching MCU response is required for confirmation. */
    public boolean send(byte[] framed) { return send(framed, null); }

    public boolean send(byte[] framed, java.util.function.BooleanSupplier valid) {
        UsbDeviceConnection c = conn;
        UsbEndpoint out = epOut;
        if (!running || c == null || out == null) return false;
        try {
            writer.execute(() -> {
                if (running && c == conn && (valid == null || valid.getAsBoolean())) {
                    // A detached device or a short transfer leaves the command unconfirmed.
                    // Never automatically replay writes against a replacement connection.
                    c.bulkTransfer(out, framed, framed.length, 300);
                }
            });
            return true;
        } catch (RejectedExecutionException full) {
            return false;
        }
    }

    private void startReader() {
        UsbDeviceConnection c = conn;
        UsbEndpoint in = epIn;
        UsbDevice dev = activeDevice;
        reader = new Thread(() -> {
            byte[] buf = new byte[512];
            ByteArrayOutputStream acc = new ByteArrayOutputStream();
            while (running && c == conn) {
                int n = c.bulkTransfer(in, buf, buf.length, 150);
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
                            if (l != null && running && c == conn) l.onFrame(p);
                        });
                    }
                }
            }
        }, "OpenFYT-Serial");
        reader.setDaemon(true);
        reader.start();
    }

    private synchronized void closeConnection() {
        running = false;
        writer.getQueue().clear();
        lastConnected = false;
        lastStatus = "USB-UART: Idle";
        if (reader != null) {
            reader.interrupt();
            reader = null;
        }
        if (conn != null) {
            if (iface != null) {
                try { conn.releaseInterface(iface); } catch (Exception ignored) {}
            }
            conn.close();
            conn = null;
        }
        iface = null;
        epIn = null;
        epOut = null;
        activeDevice = null;
    }

    public synchronized void close() {
        closeConnection();
        if (receiverRegistered) {
            try { context.unregisterReceiver(usbReceiver); } catch (Exception ignored) {}
            receiverRegistered = false;
        }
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
