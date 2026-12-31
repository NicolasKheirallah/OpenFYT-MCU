package org.openfyt.companion;

import android.app.AlertDialog;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/** Audio and amplifier: why there is no sound, options, profiles, timeline, test and backup. */
public final class AudioScreen {
    public interface Actions {
        void onAudioRefresh();
        void onAudioApply(int[] baseline, int[] edited);
        void onAudioProfile(String name);
        void onTimingPreset(String name);
        void onAmpTiming(int[] values);
        void onBuzzerPattern(String pattern);
        void onReverseProfile(String name);
        void onAudioClearStats();
        void onAudioCopy(String report);
        void onAudioBackup();
        void onAudioRestore();
        boolean onAudioTestAllowed();
        boolean onAudioTestStep(byte[] frame);
    }

    private static final long TEST_TIMEOUT_MS = 18000;

    /** Name, command and what to measure. The last steps put common states back. */
    private static final Object[][] TEST = {
        {"User mute on", OpenFytProtocol.cmdUserMute(true), "PB6 goes low"},
        {"User mute off", OpenFytProtocol.cmdUserMute(false), "PB6 goes high after the unmute delay"},
        {"PA13 mute on", OpenFytProtocol.frame(new byte[]{1, 0, (byte) 0xA2}), "PA13 goes high"},
        {"PA13 mute off", OpenFytProtocol.frame(new byte[]{1, 0, (byte) 0xA0}), "PA13 goes low"},
        {"Amplifier off", OpenFytProtocol.cmdAmp(false), "PB13 goes low"},
        {"Amplifier on", OpenFytProtocol.cmdAmp(true), "PB13 goes high"},
        {"Beep", OpenFytProtocol.frame(new byte[]{1, 0, 0x52}), "One short tone"},
    };

    public final LinearLayout root;
    private final Context ctx;
    private final Actions actions;
    private final ReverseDucking ducking;
    private final TextView why, state, warnings, history, counters;
    private final LinearLayout applyBtn;
    private final M3Components.SliderRow sourceMute, rest, start, warm, reverseLag;
    private final M3Components.SwitchRow keepBeep, longBeep, warnBeep;
    private final M3Components.FilterChip[] reverseChips;
    private final TextView buzzerState, buzzerStatus;
    private final AmpTimingWizard timingWizard;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private AlertDialog testDialog;
    private int testIndex = -1;
    private long testDeadline;
    private Runnable testTimeout;
    private OpenFytProtocol.DiagSnapshot diag;
    private int[] synced, policy;
    private String reverseSelection = AudioData.REVERSE_PROFILES[2];
    /** Bytes of the former gain options. They acted on the panel's AVDD supply, so they are only passed through. */
    private final int[] retired = new int[AudioData.SOURCE_MUTE];

    public AudioScreen(Context ctx, Actions actions) {
        this.ctx = ctx;
        this.actions = actions;
        root = column();
        timingWizard = new AmpTimingWizard(ctx, new AmpTimingWizard.Actions() {
            @Override public void onApply(int[] values) { actions.onAmpTiming(values); }
            @Override public String liveGates() { return liveGates(); }
        });

        LinearLayout card = card("Why is there no sound?");
        why = body(card);
        state = body(card);
        LinearLayout row = row(card);
        add(row, M3Components.filledButton(ctx, "Refresh", R.drawable.ic_refresh, v -> actions.onAudioRefresh()));
        add(row, M3Components.outlinedButton(ctx, "Test each line", 0, v -> confirmTest()));

        card = card("Android media");
        TextView focusStatus = body(card);
        ducking = new ReverseDucking(ctx, focusStatus);
        card.addView(ducking.view(), 1);

        card = card("Starting point for your installation");
        M3Components.addGap(ctx, card, 4);
        body(card).setText("These set the sound options and delays in one step. The values are starting points that have not been measured on a vehicle.");
        row = row(card);
        for (String name : new String[]{"No amplifier", "Factory amplifier", "External amplifier"})
            add(row, M3Components.outlinedButton(ctx, name, 0, v -> confirmProfile(name)));

        card = card("Mute and amplifier timing presets");
        TextView popWarning = body(card);
        popWarning.setTextColor(M3Tokens.WARNING);
        popWarning.setText("Named presets fill eight existing mute and amplifier delay fields only. "
                + "They are unmeasured starting points, not a diagnosed fix for speaker pops: check the amplifier's turn-on and turn-off transients with a scope before relying on them.");
        row = row(card);
        for (String name : AudioData.TIMING_PROFILES)
            add(row, M3Components.outlinedButton(ctx, name, 0, v -> confirmTimingPreset(name)));
        row = row(card);
        add(row, M3Components.tonalButton(ctx, "Amplifier timing wizard", 0, v -> timingWizard.start(wizardValues())));

        card = card("Sound options");
        warnings = body(card);
        warnings.setTextColor(M3Tokens.WARNING);
        sourceMute = slider(card, "Mute on a source change", "Starts when Android reports the new source", 100, v -> v == 0 ? "Off" : v * 10 + " ms");
        start = slider(card, "Amplifier start delay", "After Android's request at a cold start", 150, v -> v == 0 ? "Stock (6.5 s)" : seconds(v));
        warm = slider(card, "Amplifier restart delay", "The same while Android kept its power, as after a short ignition off", 150, v -> v == 0 ? "As the start delay" : seconds(v));
        rest = slider(card, "Shortest amplifier off time", "Protects an amplifier from fast off and on", 100, v -> v == 0 ? "Off" : seconds(v));
        reverseLag = slider(card, "Longer mute after reverse", "Only with mute in reverse on", 50, v -> v == 0 ? "Off" : seconds(v));
        keepBeep = toggle(card, "Remember the buzzer setting", "Stock turns the buzzer on again after a restart");
        longBeep = toggle(card, "Two beeps for a long press", "On steering keys set to long press");
        warnBeep = toggle(card, "Three beeps for high temperature", "Uses the high temperature limit on the Policy screen");
        row = row(card);
        applyBtn = M3Components.filledButton(ctx, "Apply options", R.drawable.ic_check_circle, v -> actions.onAudioApply(synced, edited()));
        add(row, applyBtn);
        add(row, M3Components.outlinedButton(ctx, "Undo edits", 0, v -> { if (synced != null) load(synced); }));
        add(row, M3Components.outlinedButton(ctx, "Defaults", 0, v -> { if (synced != null) show(new int[AudioData.SIZE]); }));

        card = card("Buzzer patterns");
        body(card).setText("Plays the controller's existing short tone one, two or three times, at least 100 ms apart. "
                + "Double needs 'Two beeps for a long press' and Warning needs 'Three beeps for high temperature' in Sound options; "
                + "when the buzzer is off on the controller no tones are sent.");
        buzzerState = body(card);
        buzzerStatus = body(card);
        row = row(card);
        for (String name : AudioData.BUZZER_PATTERNS)
            add(row, M3Components.outlinedButton(ctx, name, 0, v -> actions.onBuzzerPattern(name)));

        card = card("Reverse audio");
        body(card).setText("These three choices are mutually exclusive. Mute in reverse uses the MCU flag (also silences parking tones and navigation); "
                + "Focus ducking asks Android players to duck in effective reverse (F2 reverse wire or F5 00 CAN reverse); "
                + "Unchanged playback leaves both off.");
        row = row(card);
        reverseChips = new M3Components.FilterChip[AudioData.REVERSE_PROFILES.length];
        for (int i = 0; i < reverseChips.length; i++) {
            final String name = AudioData.REVERSE_PROFILES[i];
            reverseChips[i] = new M3Components.FilterChip(ctx, name, i == 2, v -> confirmReverse(name));
            add(row, reverseChips[i].root);
        }

        card = card("Backup");
        body(card).setText("Copies the audio options and all policy values as text. Restore reads that text from the clipboard and asks first.");
        row = row(card);
        add(row, M3Components.outlinedButton(ctx, "Copy backup", 0, v -> actions.onAudioBackup()));
        add(row, M3Components.outlinedButton(ctx, "Restore from clipboard", 0, v -> actions.onAudioRestore()));

        card = card("Timeline and counters");
        counters = body(card);
        history = M3Components.monoBlock(ctx, "Refresh to load the latest changes");
        card.addView(history);
        row = row(card);
        add(row, M3Components.outlinedButton(ctx, "Copy report", 0, v -> actions.onAudioCopy(report())));
        add(row, M3Components.outlinedButton(ctx, "Clear counters", 0, v -> actions.onAudioClearStats()));
        updateDiag(null);
        disconnected();
        ducking.onChange(this::syncReverseSelection);
        syncReverseSelection();
    }

    private static String seconds(int tenths) { return String.format(Locale.US, "%.1f s", tenths / 10f); }

    private LinearLayout column() {
        LinearLayout l = new LinearLayout(ctx);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    private LinearLayout card(String title) {
        LinearLayout c = M3Components.tonalCard(ctx, M3Tokens.SURFACE_CONTAINER_LOW, M3Tokens.R_LG, 16);
        c.addView(M3Components.text(ctx, title, M3Tokens.TYPE_TITLE_MD, M3Tokens.ON_SURFACE, true));
        root.addView(c);
        M3Components.addGap(ctx, root, 12);
        return c;
    }

    private TextView body(LinearLayout parent) {
        TextView t = M3Components.text(ctx, "", M3Tokens.TYPE_BODY_MD, M3Tokens.ON_SURFACE_VARIANT, false);
        t.setPadding(0, M3Tokens.dp(ctx, 6), 0, 0);
        parent.addView(t);
        return t;
    }

    private LinearLayout row(LinearLayout parent) {
        android.widget.HorizontalScrollView scroll = new android.widget.HorizontalScrollView(ctx);
        LinearLayout r = new LinearLayout(ctx);
        r.setOrientation(LinearLayout.HORIZONTAL);
        scroll.addView(r);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.topMargin = M3Tokens.dp(ctx, 10);
        parent.addView(scroll, p);
        return r;
    }

    private void add(LinearLayout row, LinearLayout button) {
        row.addView(button);
        M3Components.addGap(ctx, row, 8);
    }

    private M3Components.SliderRow slider(LinearLayout parent, String title, String subtitle, int max, M3Components.IntFormatter f) {
        M3Components.SliderRow s = new M3Components.SliderRow(ctx, title, subtitle, 0, max, 1, 0, f, v -> changed());
        parent.addView(s.root);
        M3Components.addGap(ctx, parent, 8);
        return s;
    }

    private M3Components.SwitchRow toggle(LinearLayout parent, String title, String subtitle) {
        M3Components.SwitchRow s = new M3Components.SwitchRow(ctx, title, subtitle, false, c -> changed());
        parent.addView(s.root);
        M3Components.addGap(ctx, parent, 8);
        return s;
    }

    private int[] edited() {
        int[] v = Arrays.copyOf(retired, AudioData.SIZE);
        v[AudioData.SOURCE_MUTE] = sourceMute.getValue();
        v[AudioData.AMP_REST] = rest.getValue();
        v[AudioData.AMP_START] = start.getValue();
        v[AudioData.AMP_WARM] = warm.getValue();
        v[AudioData.REVERSE_LAG] = reverseLag.getValue();
        v[AudioData.FLAGS] = (keepBeep.isChecked() ? 1 : 0) | (longBeep.isChecked() ? 2 : 0) | (warnBeep.isChecked() ? 4 : 0);
        return v;
    }

    private void show(int[] v) {
        System.arraycopy(v, 0, retired, 0, retired.length);
        sourceMute.setValue(v[AudioData.SOURCE_MUTE], false);
        rest.setValue(v[AudioData.AMP_REST], false);
        start.setValue(v[AudioData.AMP_START], false);
        warm.setValue(v[AudioData.AMP_WARM], false);
        reverseLag.setValue(v[AudioData.REVERSE_LAG], false);
        keepBeep.setCheckedQuiet((v[AudioData.FLAGS] & 1) != 0);
        longBeep.setCheckedQuiet((v[AudioData.FLAGS] & 2) != 0);
        warnBeep.setCheckedQuiet((v[AudioData.FLAGS] & 4) != 0);
        changed();
    }

    private void changed() {
        int[] v = edited();
        M3Components.setPillButtonEnabled(applyBtn, synced != null && !Arrays.equals(v, synced));
        List<String> w = AudioData.warnings(policy, v);
        if (synced == null) w.add(0, "Refresh to read the options from the controller before you change them.");
        warnings.setText(String.join("\n", w));
        warnings.setVisibility(w.isEmpty() ? android.view.View.GONE : android.view.View.VISIBLE);
    }

    /** The options as the controller holds them. */
    public void load(int[] values) {
        synced = Arrays.copyOf(values, values.length);
        show(values);
    }

    public int[] synced() { return synced; }

    public void updatePolicy(int[] raw) {
        policy = raw;
        changed();
        syncReverseSelection();
    }

    public void disconnected() {
        cancelTest();
        synced = null;
        policy = null;
        updateDiag(null);
        changed();
    }

    void stopDucking() { ducking.stop(); }

    /** Effective reverse from F5 00 can arm focus even when F2 polling has not changed yet. */
    public void updateCanStatus(OpenFytProtocol.CanStatus s) { ducking.updateCanStatus(s); }

    boolean isDuckingActive() { return ducking.active(); }

    public void updateDiag(OpenFytProtocol.DiagSnapshot d) {
        if (d == null) ducking.stop();
        else ducking.update(d);
        diag = d;
        why.setText("• " + String.join("\n• ", AudioData.why(d)));
        state.setText(d == null || !d.extendedAudio ? "" : d.gates() + "\n" + d.amplifier()
                + " · " + d.storageStatus());
        buzzerState.setText(d == null || !d.extendedAudio ? "Buzzer state unknown until F2 extended audio arrives."
                : AudioData.beepOff(d) ? "Controller buzzer is off (F2 audio_flags bit 4 clear); patterns are suppressed."
                : "Controller buzzer is on (F2 audio_flags bit 4 set).");
        changed();
        refreshTestDialog();
    }

    String liveGates() {
        return diag == null || !diag.extendedAudio ? "No fresh F2 extended audio diagnostics. Refresh first."
                : diag.gates() + "\n" + diag.amplifier() + " · " + diag.storageStatus();
    }

    public OpenFytProtocol.DiagSnapshot diag() { return diag; }

    public int[] policy() { return policy; }

    int buzzerFlags() { return synced == null ? 0 : synced[AudioData.FLAGS]; }

    void setBuzzerStatus(String message) { buzzerStatus.setText(message); }

    void cancelBuzzer() { buzzerStatus.setText("Buzzer pattern cancelled."); }

    /** Reflects a verified reverse profile in the existing focus preference and the 3-way selector. */
    public void setReverseProfile(String name) {
        AudioData.ReverseProfile profile = AudioData.reverseProfile(name);
        if (profile == null) return;
        ducking.setEnabled(profile.duck);
        reverseSelection = name;
        syncReverseSelection();
    }

    private void syncReverseSelection() {
        if (reverseChips == null) return;
        boolean revMute = policy != null && policy.length > 16
                && (policy[16] & OpenFytProtocol.POLICY_REV_MUTE) != 0;
        ducking.setAvailable(!revMute);
        int selected = revMute ? 0 : ducking.enabled() ? 1 : 2;
        reverseSelection = AudioData.REVERSE_PROFILES[selected];
        for (int i = 0; i < reverseChips.length; i++) reverseChips[i].setSelected(ctx, i == selected);
    }

    private int[] wizardValues() {
        int[] v = new int[AudioData.AMP_TIMING_MAX.length];
        for (int i = 0; i < v.length; i++) {
            int idx = AudioData.AMP_TIMING_POLICY[i];
            if (idx >= 0 && policy != null && policy.length > idx) v[i] = policy[idx];
            idx = AudioData.AMP_TIMING_OPTIONS[i];
            if (idx >= 0 && synced != null && synced.length > idx) v[i] = synced[idx];
        }
        return v;
    }

    public void updateTrace(List<AudioData.Entry> list) { history.setText(AudioData.timeline(list)); }
    public void updateStats(String text) { counters.setText(text); }

    public void setAudioLogSupported(boolean supported) {
        if (!supported) {
            counters.setText("Audio counters disabled in this firmware build (--without audio-log).");
            history.setText("Audio timeline disabled in this firmware build (--without audio-log).");
        }
    }

    private String report() {
        return "OpenFYT audio report\n\n" + why.getText() + "\n" + state.getText() + "\n\n" + counters.getText()
                + "\n\nOptions: " + (synced == null ? "not read" : Arrays.toString(synced))
                + "\nPolicy: " + (policy == null ? "not read" : Arrays.toString(policy)) + "\n\n" + history.getText();
    }

    private void confirmProfile(String name) {
        new AlertDialog.Builder(ctx).setTitle(name)
                .setMessage("Replaces the sound options and the amplifier delays on the controller. Other policy values stay. "
                        + (name.equals("External amplifier") ? "The amplifier output will also switch on by itself after a start. " : "")
                        + "Copy a backup first if you want to go back.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Use it", (d, w) -> actions.onAudioProfile(name)).show();
    }

    private void confirmTimingPreset(String name) {
        new AlertDialog.Builder(ctx).setTitle("Timing preset · " + name)
                .setMessage("Sets only the eight active mute and amplifier timing fields on the controller, "
                        + "keeping all other policy and audio values and leaving retired gain fields untouched. The timings are starting points, not measured on a vehicle; "
                        + "verify the amplifier's transients before relying on them. Copy a backup first if you want to go back.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Use it", (d, w) -> actions.onTimingPreset(name)).show();
    }

    private void confirmReverse(String name) {
        if (name.equals(reverseSelection)) return;
        new AlertDialog.Builder(ctx).setTitle("Reverse audio · " + name)
                .setMessage(name.equals(AudioData.REVERSE_PROFILES[0])
                        ? "Turns on the controller's mute in reverse (F1 policy bit 5) and turns off companion focus ducking. "
                            + "Parking tones and navigation through the speakers are muted too."
                        : name.equals(AudioData.REVERSE_PROFILES[1])
                        ? "Turns off the controller's mute in reverse and turns on companion transient focus ducking "
                            + "for effective reverse. Players may lower volume, pause or ignore the request."
                        : "Turns off both the controller's mute in reverse and companion focus ducking.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Use it", (d, w) -> actions.onReverseProfile(name)).show();
    }

    private void confirmTest() {
        if (!actions.onAudioTestAllowed()) {
            new AlertDialog.Builder(ctx).setTitle("Audio line test blocked")
                    .setMessage("Wait for a fresh stationary vehicle signal (CAN status or F1 06) before switching amplifier lines. "
                            + "The test is only for a parked vehicle or an isolated bench with a stationary vehicle proof.")
                    .setPositiveButton("OK", null).show();
            return;
        }
        if (diag == null || !diag.extendedAudio) {
            actions.onAudioRefresh();
            return;
        }
        OpenFytProtocol.DiagSnapshot before = diag;
        new AlertDialog.Builder(ctx).setTitle("Test each line")
                .setMessage("Switches the mutes and the amplifier in turn so you can measure or listen. Only while parked, "
                        + "at low volume. The Next button unlocks only after F2 shows the expected state. "
                        + "At the end the app restores the previous settings. Verify them after the test. An AMP OFF request can override automatic startup until the next host restart.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Start", (d, w) -> step(0, before, false)).show();
    }

    private void step(int index, OpenFytProtocol.DiagSnapshot before, boolean sent) {
        if (index == TEST.length) {
            putBack(before);
            return;
        }
        if (!actions.onAudioTestStep((byte[]) TEST[index][1])) {
            if (sent) putBack(before); else actions.onAudioRefresh();
            return;
        }
        testIndex = index;
        testDeadline = SystemClock.uptimeMillis() + TEST_TIMEOUT_MS;
        AlertDialog.Builder b = new AlertDialog.Builder(ctx)
                .setTitle((index + 1) + " of " + TEST.length + " · " + TEST[index][0])
                .setMessage("Expected: " + TEST[index][2] + "\n\nWaiting for the observed F2 state...")
                .setCancelable(false)
                .setNegativeButton("Stop", (d, w) -> { cancelTest(); putBack(before); });
        b.setPositiveButton(index + 1 == TEST.length ? "Finish" : "Next", null);
        AlertDialog dialog = b.create();
        dialog.setOnShowListener(x -> {
            testDialog = dialog;
            android.widget.Button next = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
            next.setOnClickListener(v -> {
                if (!next.isEnabled()) return;
                int nextIndex = testIndex + 1;
                cancelTest();
                step(nextIndex, before, true);
            });
            refreshTestDialog();
            testTimeout = this::refreshTestDialog;
            ui.postDelayed(testTimeout, TEST_TIMEOUT_MS + 50);
        });
        dialog.setOnDismissListener(x -> {
            if (testDialog != dialog) return;
            testDialog = null;
            if (testTimeout != null) ui.removeCallbacks(testTimeout);
            testTimeout = null;
            testIndex = -1;
        });
        dialog.show();
    }

    private void refreshTestDialog() {
        if (testDialog == null || testIndex < 0 || testIndex >= TEST.length) return;
        boolean matched = AudioData.audioTestMatched(testIndex, diag);
        boolean timedOut = SystemClock.uptimeMillis() >= testDeadline;
        String observed = diag == null ? "No fresh F2 diagnostics yet." : diag.gates() + "\n" + diag.amplifier();
        String status = matched ? "Observed the expected state."
                : timedOut ? "Timed out waiting for the expected state. You can continue or Stop."
                : "Waiting for the observed F2 state...";
        testDialog.setMessage("Expected: " + TEST[testIndex][2] + "\n\n" + status + "\n" + observed);
        android.widget.Button next = testDialog.getButton(AlertDialog.BUTTON_POSITIVE);
        if (next != null) next.setEnabled(matched || timedOut);
    }

    private void cancelTest() {
        if (testTimeout != null) ui.removeCallbacks(testTimeout);
        testTimeout = null;
        testIndex = -1;
        AlertDialog dialog = testDialog;
        testDialog = null;
        if (dialog != null) dialog.dismiss();
    }

    private void putBack(OpenFytProtocol.DiagSnapshot d) {
        cancelTest();
        byte[][] frames = {
                OpenFytProtocol.cmdAmp(d.ampRequested()),
                OpenFytProtocol.frame(new byte[]{1, 0, (byte) ((d.audioFlags & 8) != 0 ? 0xA2 : 0xA0)}),
                OpenFytProtocol.cmdUserMute(d.userMuted())
        };
        for (int i = 0; i < frames.length; i++) {
            final byte[] frame = frames[i];
            ui.postDelayed(() -> actions.onAudioTestStep(frame), i * 350L);
        }
        ui.postDelayed(actions::onAudioRefresh, frames.length * 350L);
    }
}
