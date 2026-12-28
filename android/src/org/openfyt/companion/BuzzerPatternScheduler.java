package org.openfyt.companion;

import android.os.Handler;
import android.os.Looper;

/**
 * Android Handler adapter for AudioData.BuzzerSchedule.
 * Uses only existing 01 00 52 beep commands, spaced >= T_BEEP_AGAIN (100 ms),
 * and binds each pulse to the current USB write epoch (AIP-022). Never sends 53/54
 * while playing a pattern, so AUDIO_KEEP_BEEP's remembered state is preserved.
 */
final class BuzzerPatternScheduler {
    interface Sender {
        int epoch();
        boolean send(byte[] framed, int expectedEpoch);
        void status(String message);
    }

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final AudioData.BuzzerSchedule schedule;

    BuzzerPatternScheduler(Sender sender) {
        schedule = new AudioData.BuzzerSchedule(new AudioData.BuzzerSchedule.Port() {
            @Override public int epoch() { return sender.epoch(); }
            @Override public boolean send(byte[] framed, int expectedEpoch) {
                return sender.send(framed, expectedEpoch);
            }
            @Override public void later(Runnable task, int ms) { ui.postDelayed(task, ms); }
            @Override public void status(String message) { sender.status(message); }
        });
    }

    boolean play(String pattern, OpenFytProtocol.DiagSnapshot d, int audioFlags) {
        return schedule.start(pattern, d, audioFlags);
    }

    void cancel() { schedule.cancel(); }
}
