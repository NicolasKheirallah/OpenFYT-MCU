package org.openfyt.companion;

import android.content.Context;
import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;
import android.os.Handler;
import android.os.Looper;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.Map;

/**
 * Optional direct USB-Serial link (115200 8N1) for talking OpenFYT 0xF0-0xF4 directly
 * over a USB-UART adapter on a bench setup.
 */
public final class SerialLink {
    public interface Listener {
        void onSerialStatus(String status, boolean connected);
        void onFrame(byte[] payload);
    }

    private final Context context;
    private final Listener listener;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private volatile boolean running;
    private UsbDeviceConnection conn;
    private UsbInterface iface;
    private UsbEndpoint epIn, epOut;
    private Thread reader;

    public SerialLink(Context context, Listener listener) {
        this.context = context.getApplicationContext();
        this.listener = listener;
    }

    public boolean isConnected() { return running && conn != null && epOut != null; }

    public void connectFirstUsb() {
        close();
        UsbManager mgr = (UsbManager) context.getSystemService(Context.USB_SERVICE);
        if (mgr == null) {
            postStatus("USB host unavailable", false);
            return;
        }
        Map<String, UsbDevice> devices = mgr.getDeviceList();
        for (UsbDevice dev : devices.values()) {
            if (!mgr.hasPermission(dev)) continue;
            if (openDevice(mgr, dev)) return;
        }
        postStatus("No permitted USB-UART adapter found (FYT service mode active)", false);
    }

    private boolean openDevice(UsbManager mgr, UsbDevice dev) {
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
            if (inEp != null && outEp != null) {
                UsbDeviceConnection c = mgr.openDevice(dev);
                if (c != null && c.claimInterface(uif, true)) {
                    // CDC-ACM SET_LINE_CODING 115200 8N1 (best-effort; ignored by non-CDC chips)
                    byte[] lineCoding = new byte[]{0x00, (byte) 0xC2, 0x01, 0x00, 0x00, 0x00, 0x08};
                    c.controlTransfer(0x21, 0x20, 0, uif.getId(), lineCoding, lineCoding.length, 200);
                    c.controlTransfer(0x21, 0x22, 0x03, uif.getId(), null, 0, 200);
                    this.conn = c;
                    this.iface = uif;
                    this.epIn = inEp;
                    this.epOut = outEp;
                    this.running = true;
                    postStatus("USB-UART connected: " + dev.getDeviceName(), true);
                    startReader();
                    return true;
                }
                if (c != null) c.close();
            }
        }
        return false;
    }

    public boolean send(byte[] framed) {
        UsbDeviceConnection c = conn;
        UsbEndpoint out = epOut;
        if (!running || c == null || out == null) return false;
        return c.bulkTransfer(out, framed, framed.length, 300) == framed.length;
    }

    private void startReader() {
        reader = new Thread(() -> {
            byte[] buf = new byte[512];
            ByteArrayOutputStream acc = new ByteArrayOutputStream();
            while (running) {
                UsbDeviceConnection c = conn;
                UsbEndpoint in = epIn;
                if (c == null || in == null) break;
                int n = c.bulkTransfer(in, buf, buf.length, 150);
                if (n > 0) {
                    acc.write(buf, 0, n);
                    OpenFytProtocol.ParseResult res = OpenFytProtocol.parseFrames(acc.toByteArray());
                    acc.reset();
                    byte[] tail = res.leftover;
                    if (tail.length > 400) tail = Arrays.copyOfRange(tail, tail.length - 400, tail.length);
                    try { acc.write(tail); } catch (IOException ignored) {}
                    for (byte[] p : res.payloads) {
                        ui.post(() -> listener.onFrame(p));
                    }
                }
            }
        }, "OpenFYT-Serial");
        reader.setDaemon(true);
        reader.start();
    }

    public void close() {
        running = false;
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
    }

    private void postStatus(String msg, boolean ok) {
        ui.post(() -> listener.onSerialStatus(msg, ok));
    }
}
