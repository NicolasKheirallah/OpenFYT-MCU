package org.openfyt.companion;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.os.Handler;
import android.os.Looper;
import android.widget.TextView;

/** Optional foreground-only focus request. Never set or restore a stream volume. */
final class ReverseDucking {
    private final AudioManager manager;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final M3Components.SwitchRow toggle;
    private final TextView status;
    private final Runnable expire = this::stop;
    private AudioFocusRequest held;
    private boolean attempted;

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
                });
        status.setText("Off");
    }

    android.view.View view() { return toggle.root; }

    void update(OpenFytProtocol.DiagSnapshot d) {
        if (!toggle.isChecked()) return;
        ui.removeCallbacks(expire);
        ui.postDelayed(expire, 3500);
        if (!AudioData.canDuck(d)) {
            release();
            attempted = false;
            status.setText("Waiting for reverse with audio enabled and no standby");
            return;
        }
        if (attempted) return;
        attempted = true;
        if (manager == null || manager.getMode() != AudioManager.MODE_NORMAL) {
            status.setText("Audio focus unavailable");
            return;
        }
        AudioFocusRequest request = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                .setOnAudioFocusChangeListener(change -> {
                    if (change < 0 && held != null) {
                        release();
                        status.setText("Another app took audio focus");
                    }
                }, ui).build();
        if (manager.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            held = request;
            status.setText("Focus granted. Playback depends on the player.");
        } else status.setText("Android declined the focus request");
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
        toggle.setCheckedQuiet(false);
        status.setText("Off");
    }
}
