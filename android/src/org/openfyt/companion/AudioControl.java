package org.openfyt.companion;

import java.util.Arrays;
import org.openfyt.companion.OpenFytProtocol.DiagSnapshot;

/** UI-thread controller. Keep user intent, acknowledgements and observed GPIO distinct. */
final class AudioControl {
    interface Port {
        boolean send(byte[] frame);
        boolean sendCommand(byte[] frame, java.util.function.BooleanSupplier valid, Runnable failed);
        void later(Runnable task, int milliseconds);
        void status(String message, boolean busy);
        void beep(Boolean enabled);
        void invalidate();
    }

    private final Port port;
    private DiagSnapshot latest;
    private int boots = -1;
    private long uptime;
    private int resetCause = -1;
    private volatile int generation;
    private byte[] expected;
    private String pending;
    private boolean legacyToggle;
    private int freshness;

    AudioControl(Port port) { this.port = port; }
    boolean busy() { return pending != null; }
    boolean extended() { return latest != null && latest.extendedAudio; }

    void reset() {
        boots = -1;
        resetCause = -1;
        finish(null);
        expire();
    }

    private void expire() {
        freshness++;
        latest = null;
        port.beep(null);
        port.invalidate();
    }

    boolean health(OpenFytProtocol.HealthReport h) {
        boolean restarted = boots >= 0 && (boots != h.boots || uptime > h.uptimeSeconds
                || (resetCause >= 0 && resetCause != h.resetCause));
        if (restarted) reset();
        boots = h.boots;
        uptime = h.uptimeSeconds;
        resetCause = h.resetCause;
        return restarted;
    }

    void snapshot(DiagSnapshot d) {
        latest = d;
        if (d.extendedAudio) port.beep(d.beepEnabled());
        int stamp = ++freshness;
        port.later(() -> { if (freshness == stamp) expire(); }, 15000);
    }

    void mute(boolean muted) {
        if (!extended()) return;
        request(muted ? "User mute on" : "User mute off", OpenFytProtocol.cmdUserMute(muted),
                new byte[]{(byte) 0xF1, 5, (byte) (muted ? 1 : 0)});
    }

    void toggle() {
        if (latest == null || extended()) return;
        request("Toggle user mute", OpenFytProtocol.cmdMuteToggle(), null);
    }

    void line(boolean amp, boolean on) {
        request((amp ? "AMP" : "Antenna") + (on ? " on" : " off"),
                amp ? OpenFytProtocol.cmdAmp(on) : OpenFytProtocol.cmdAntenna(on),
                new byte[]{1, 0, (byte) (amp ? 0x56 : 0x62), (byte) (on ? 1 : 0)});
    }

    void beep(boolean on) {
        request(on ? "Buzzer on" : "Buzzer off", OpenFytProtocol.cmdKeyBeep(on),
                new byte[]{1, 0, 0x30, (byte) (on ? 1 : 0)});
    }

    private void request(String label, byte[] command, byte[] ack) {
        if (busy() || latest == null) return;
        pending = label;
        expected = ack;
        legacyToggle = ack == null;
        int id = ++generation;
        port.status(label + " · pending", true);
        if (!port.sendCommand(command, () -> generation == id, () -> {
            if (generation != id) return;
            finish(label + " · USB transfer incomplete. Refresh to check MCU state.");
            expire();
        })) {
            finish(label + " · USB unavailable");
            return;
        }
        port.later(() -> {
            if (id != generation) return;
            finish(label + " · timeout, no acknowledgement");
            port.send(OpenFytProtocol.cmdDiag());
        }, 1600);
    }

    private void finish(String message) {
        generation++;
        pending = null;
        expected = null;
        port.status(message, false);
    }

    void frame(byte[] p) {
        boolean event = p.length == 4 && p[0] == 1 && p[1] == 0;
        boolean muteEvent = event && p[2] == 0 && (p[3] == 2 || p[3] == 3);
        boolean beepEvent = event && p[2] == 0x30 && (p[3] == 0 || p[3] == 1);
        if (beepEvent) port.beep(p[3] == 1);
        boolean reject = busy() && !legacyToggle && expected[0] == (byte) 0xF1
                && p.length >= 3 && p[0] == (byte) 0xF1 && p[1] == -1 && p[2] == 5;
        if (busy() && (reject || (legacyToggle ? muteEvent : Arrays.equals(p, expected)))) {
            if (legacyToggle) pending = p[3] == 2 ? "User mute on" : "User mute off";
            finish(pending + (reject ? " · rejected" : " · acknowledged, checking outputs"));
        } else if (!(muteEvent || beepEvent || event && (p[2] == 0x56 || p[2] == 0x62)
                || p.length == 3 && (p[0] == 11 && p[1] == 6 || p[0] == (byte) 0xF1 && p[1] == 5))) {
            return;
        }
        // Never repeat a control command. A delayed F2 observes the next output tick.
        int id = generation;
        port.later(() -> { if (id == generation) port.send(OpenFytProtocol.cmdDiag()); }, 100);
    }
}
