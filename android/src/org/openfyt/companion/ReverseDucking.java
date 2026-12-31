package org.openfyt.companion;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.widget.TextView;

/**
 * Optional foreground-only focus request (AIP-024, AIP-025).
 * GPIO-only boundary: the MCU controls PB6/PA13 mutes and PB13 amplifier enable; Android owns stream
 * volume, focus and the mixer. Never call setStreamVolume/adjustStreamVolume/setStreamMute.
 * Effective reverse combines physical dig_in from F2 with F5 00 status_bits bit5.
 */
final class ReverseDucking {
    private final AudioManager manager;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final M3Components.SwitchRow toggle;
    private final TextView status;
    private final Runnable expire = this::stop;
    private AudioFocusRequest held;
    private boolean attempted;
    private OpenFytProtocol.DiagSnapshot diag;
    private OpenFytProtocol.CanStatus can;
    private Runnable onChange;
    private long retryAt;
    private int failures;

    ReverseDucking(Context context, TextView status) {
        this.status = status;
        manager = context.getSystemService(AudioManager.class);
        toggle = new M3Components.SwitchRow(context, "Lower Android media in reverse",
                "Requires live polling and the reverse wire. Players may lower volume, pause or ignore the request. Stops when you leave the app.",
                false, enabled -> {
                    if (enabled) {
                        status.setText("Waiting for fresh diagnostics");
                        ui.postDelayed(expire, 3500);
                    } else stop();
                    if (onChange != null) onChange.run();
                });
        status.setText("Off");
    }

    android.view.View view() { return toggle.root; }

    /** Lets the reverse profile selector drive the existing focus preference, and vice versa. */
    void onChange(Runnable callback) { onChange = callback; }

    boolean enabled() { return toggle.isChecked(); }

    /** Disables the focus preference while MCU mute-in-reverse is active, keeping the choices exclusive. */
    void setAvailable(boolean available) {
        toggle.root.setEnabled(available);
        toggle.toggle.setEnabled(available);
        if (!available) stop();
    }

    void setEnabled(boolean enabled) {
        if (enabled == toggle.isChecked()) return;
        toggle.setCheckedQuiet(enabled);
        if (enabled) {
            status.setText("Waiting for fresh diagnostics");
            retryAt = 0;
            failures = 0;
            ui.postDelayed(expire, 3500);
            if (diag != null || can != null) evaluate();
        } else stop();
    }

    boolean active() { return held != null; }

    void update(OpenFytProtocol.DiagSnapshot d) {
        diag = d;
        evaluate();
    }

    /** F5 00 status_bits bit5 supplies CAN/host reverse; either direction can arm the focus. */
    void updateCanStatus(OpenFytProtocol.CanStatus s) {
        can = s;
        evaluate();
    }

    private void evaluate() {
        if (!toggle.isChecked()) return;
        ui.removeCallbacks(expire);
        ui.postDelayed(expire, 3500);
        if (!AudioData.canDuck(diag, can)) {
            release();
            attempted = false;
            failures = 0;
            retryAt = 0;
            status.setText("Waiting for reverse with audio enabled and no standby");
            return;
        }
        if (attempted || SystemClock.uptimeMillis() < retryAt) return;
        attempted = true;
        if (manager == null || manager.getMode() != AudioManager.MODE_NORMAL) {
            status.setText("Audio focus unavailable");
            scheduleRetry();
            return;
        }
        AudioFocusRequest request = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                .setOnAudioFocusChangeListener(change -> {
                    if (change < 0 && held != null) {
                        release();
                        scheduleRetry();
                        status.setText("Another app took audio focus; retrying in a moment");
                    }
                }, ui).build();
        if (manager.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            held = request;
            failures = 0;
            retryAt = 0;
            status.setText("Focus granted. Playback depends on the player.");
        } else {
            scheduleRetry();
            status.setText("Android declined the focus request; retrying in a moment");
        }
    }

    private void scheduleRetry() {
        attempted = false;
        if (failures < 4) ++failures;
        retryAt = SystemClock.uptimeMillis() + Math.min(5000L, 500L << failures);
    }

    private void release() {
        AudioFocusRequest request = held;
        held = null;
        if (request != null) manager.abandonAudioFocusRequest(request);
    }

    void stop() {
        ui.removeCallbacks(expire);
        release();
        attempted = false;
        failures = 0;
        retryAt = 0;
        diag = null;
        can = null;
        toggle.setCheckedQuiet(false);
        status.setText("Off");
    }
}
