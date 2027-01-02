package org.openfyt.companion;

import android.app.AlertDialog;
import android.content.Context;
import android.os.Bundle;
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
        int serialEpoch();
        boolean onAudioTestStep(byte[] frame, int expectedEpoch);
        default boolean onAudioTestRestoreStep(byte[] frame, int expectedEpoch, Runnable failed) {
            return onAudioTestStep(frame, expectedEpoch);
        }
        default void onAudioTestNotice(String message) {}
    }

    private static final long TEST_TIMEOUT_MS = 18000;
    private static final long RESTORE_VERIFY_TIMEOUT_MS = 5000;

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
    private final LinearLayout clearCounters;
    private final TextView why, state, warnings, history, counters, testNotice;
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
    private boolean testRunning, testFrameSent, testRestorePending;
    private boolean restoreAwaitingVerification;
    private boolean restoreDeferredQueued;
    private int testEpoch;
    private int testTaskGeneration;
    private OpenFytProtocol.DiagSnapshot testBefore;
    private final java.util.List<Runnable> testTasks = new java.util.ArrayList<>();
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
            @Override public String liveGates() { return AudioScreen.this.liveGates(); }
        });

        LinearLayout card = card("Why is there no sound?");
        why = body(card);
        state = body(card);
        LinearLayout row = row(card);
        add(row, M3Components.filledButton(ctx, "Refresh", R.drawable.ic_refresh, v -> actions.onAudioRefresh()));
        add(row, M3Components.outlinedButton(ctx, "Test each line", 0, v -> confirmTest()));
        testNotice = body(card);
        testNotice.setTextColor(M3Tokens.WARNING);
        testNotice.setVisibility(android.view.View.GONE);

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
        sourceMute = slider(card, "Mute on a source change", "Starts when Android reports the new source", AudioData.limit(AudioData.SOURCE_MUTE), v -> v == 0 ? "Off" : v * 10 + " ms");
        start = slider(card, "Amplifier start delay", "After Android's request at a cold start", AudioData.limit(AudioData.AMP_START), v -> v == 0 ? "Stock (6.5 s)" : seconds(v));
        warm = slider(card, "Amplifier restart delay", "The same while Android kept its power, as after a short ignition off", AudioData.limit(AudioData.AMP_WARM), v -> v == 0 ? "As the start delay" : seconds(v));
        rest = slider(card, "Shortest amplifier off time", "Protects an amplifier from fast off and on", AudioData.limit(AudioData.AMP_REST), v -> v == 0 ? "Off" : seconds(v));
        reverseLag = slider(card, "Longer mute after reverse", "Only with mute in reverse on", AudioData.limit(AudioData.REVERSE_LAG), v -> v == 0 ? "Off" : seconds(v));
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
        clearCounters = M3Components.outlinedButton(ctx, "Clear counters", 0, v -> actions.onAudioClearStats());
        add(row, clearCounters);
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
        M3Components.setTextIfChanged(warnings, String.join("\n", w));
        warnings.setVisibility(w.isEmpty() ? android.view.View.GONE : android.view.View.VISIBLE);
    }

    /** The options as the controller holds them. */
    public void load(int[] values) {
        synced = Arrays.copyOf(values, values.length);
        show(values);
    }

    public int[] synced() { return synced; }

    /** Persists synced options, policy and the edited widget values/dirty state across recreation. */
    public void saveState(Bundle state) {
        if (state == null) return;
        state.putIntArray("audio.synced", synced);
        state.putIntArray("audio.policy", policy);
        int[] current = edited();
        state.putIntArray("audio.edited", current);
        state.putBoolean("audio.dirty", synced != null && !Arrays.equals(current, synced));
        state.putBoolean("audio.ducking", ducking.enabled());
        state.putString("audio.reverse", reverseSelection);
    }

    /** Restores the saved audio baseline, edits and reverse selection without dropping unsaved edits. */
    public void restoreState(Bundle state) {
        if (state == null) return;
        int[] savedSynced = state.getIntArray("audio.synced");
        int[] savedPolicy = state.getIntArray("audio.policy");
        int[] savedEdited = state.getIntArray("audio.edited");
        synced = savedSynced != null && savedSynced.length == AudioData.SIZE
                ? Arrays.copyOf(savedSynced, AudioData.SIZE) : null;
        policy = savedPolicy != null && savedPolicy.length == OpenFytProtocol.POLICY_SIZE
                ? Arrays.copyOf(savedPolicy, OpenFytProtocol.POLICY_SIZE) : null;
        if (savedEdited != null && savedEdited.length == AudioData.SIZE) show(savedEdited);
        else if (synced != null) show(synced);
        boolean savedDucking = state.getBoolean("audio.ducking", false);
        if (savedDucking != ducking.enabled()) ducking.setEnabled(savedDucking);
        String reverse = state.getString("audio.reverse");
        if (reverse != null) reverseSelection = reverse;
        syncReverseSelection();
        changed();
    }

    public void updatePolicy(int[] raw) {
        policy = raw;
        changed();
        syncReverseSelection();
    }

    public void disconnected() {
        boolean unsafe = testRunning || testDialog != null || testIndex >= 0 || testFrameSent || testRestorePending;
        cancelTest();
        clearTestTasks();
        testRunning = false;
        testFrameSent = false;
        testRestorePending = false;
        restoreAwaitingVerification = false;
        testBefore = null;
        if (unsafe)
            showTestNotice("MCU UART disconnected during the audio line test. Audio state unverified — refresh and check mutes and amplifier.");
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
        M3Components.setTextIfChanged(why, "• " + String.join("\n• ", AudioData.why(d)));
        M3Components.setTextIfChanged(state, d == null || !d.extendedAudio ? "" : d.gates() + "\n" + d.amplifier()
                + " · " + d.storageStatus());
        M3Components.setTextIfChanged(buzzerState, d == null || !d.extendedAudio ? "Buzzer state unknown until F2 extended audio arrives."
                : AudioData.beepOff(d) ? "Controller buzzer is off (F2 audio_flags bit 4 clear); patterns are suppressed."
                : "Controller buzzer is on (F2 audio_flags bit 4 set).");
        changed();
        refreshTestDialog();
        verifyPendingRestore();
    }

    String liveGates() {
        return diag == null || !diag.extendedAudio ? "No fresh F2 extended audio diagnostics. Refresh first."
                : diag.gates() + "\n" + diag.amplifier() + " · " + diag.storageStatus();
    }

    public OpenFytProtocol.DiagSnapshot diag() { return diag; }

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

    public void setAudioLogSupported(boolean countersEnabled, boolean traceEnabled) {
        clearCounters.setVisibility(countersEnabled ? android.view.View.VISIBLE : android.view.View.GONE);
        if (!countersEnabled) counters.setText("Audio counters disabled in this firmware build.");
        else if (counters.getText().toString().startsWith("Audio counters disabled")) counters.setText("Refresh to load counters");
        if (!traceEnabled) history.setText("Audio timeline disabled in this firmware build.");
        else if (history.getText().toString().startsWith("Audio timeline disabled")) history.setText("Refresh to load the latest changes");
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
        if (testRestorePending) {
            showTestNotice("Restoring the previous audio state. Wait before starting another test.");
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
                .setPositiveButton("Start", (d, w) -> {
                    if (!actions.onAudioTestAllowed()) {
                        new AlertDialog.Builder(ctx).setTitle("Audio line test blocked")
                                .setMessage("Stationary vehicle proof was lost before the test started.")
                                .setPositiveButton("OK", null).show();
                        return;
                    }
                    testEpoch = actions.serialEpoch();
                    testBefore = before;
                    testFrameSent = false;
                    testRestorePending = false;
                    restoreAwaitingVerification = false;
                    testRunning = true;
                    clearTestTasks();
                    showTestNotice("");
                    step(0, before, testEpoch);
                }).show();
    }

    private void step(int index, OpenFytProtocol.DiagSnapshot before, int epoch) {
        if (index == TEST.length) {
            putBack(before, epoch);
            return;
        }
        if (actions.serialEpoch() != epoch) {
            abortLinkChanged();
            return;
        }
        if (!actions.onAudioTestAllowed()) {
            abortProofLost(before, epoch);
            return;
        }
        if (!actions.onAudioTestStep((byte[]) TEST[index][1], epoch)) {
            boolean sameLink = actions.serialEpoch() == epoch;
            boolean hadSent = testFrameSent;
            cancelTest();
            clearTestTasks();
            testRunning = false;
            testFrameSent = false;
            if (hadSent && sameLink) {
                showTestNotice("Audio line test command could not be queued. Restoring the previous audio state.");
                putBack(before, epoch);
            } else if (hadSent) {
                testRestorePending = false;
                restoreAwaitingVerification = false;
                testBefore = null;
                showTestNotice("MCU link changed during the audio line test. Audio state unverified — refresh and check mutes and amplifier.");
            } else {
                showTestNotice("MCU UART unavailable. Audio line test not started.");
                actions.onAudioRefresh();
            }
            return;
        }
        testFrameSent = true;
        testRunning = true;
        testIndex = index;
        testDeadline = SystemClock.elapsedRealtime() + TEST_TIMEOUT_MS;
        AlertDialog.Builder b = new AlertDialog.Builder(ctx)
                .setTitle((index + 1) + " of " + TEST.length + " · " + TEST[index][0])
                .setMessage("Expected: " + TEST[index][2] + "\n\nWaiting for the observed F2 state...")
                .setCancelable(false)
                .setNegativeButton("Stop", (d, w) -> { cancelTest(); putBack(before, epoch); });
        b.setPositiveButton(index + 1 == TEST.length ? "Finish" : "Next", null);
        AlertDialog dialog = b.create();
        dialog.setOnShowListener(x -> {
            testDialog = dialog;
            android.widget.Button next = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
            next.setOnClickListener(v -> {
                if (!next.isEnabled()) return;
                if (actions.serialEpoch() != epoch) { abortLinkChanged(); return; }
                if (!actions.onAudioTestAllowed()) { abortProofLost(before, epoch); return; }
                int nextIndex = testIndex + 1;
                cancelTest();
                step(nextIndex, before, epoch);
            });
            refreshTestDialog();
            clearTestTimeout();
            testTimeout = this::refreshTestDialog;
            ui.postDelayed(testTimeout, TEST_TIMEOUT_MS + 50);
        });
        dialog.setOnDismissListener(x -> {
            if (testDialog != dialog) return;
            testDialog = null;
            clearTestTimeout();
            testIndex = -1;
        });
        dialog.show();
    }

    private void clearTestTimeout() {
        if (testTimeout != null) ui.removeCallbacks(testTimeout);
        testTimeout = null;
    }

    private void refreshTestDialog() {
        if (testDialog == null || testIndex < 0 || testIndex >= TEST.length) return;
        if (actions.serialEpoch() != testEpoch) {
            abortLinkChanged();
            return;
        }
        if (!actions.onAudioTestAllowed()) {
            abortProofLost(testBefore, testEpoch);
            return;
        }
        boolean matched = AudioData.audioTestMatched(testIndex, diag);
        boolean timedOut = SystemClock.elapsedRealtime() >= testDeadline;
        String observed = diag == null ? "No fresh F2 diagnostics yet." : diag.gates() + "\n" + diag.amplifier();
        String status = matched ? "Observed the expected state."
                : timedOut ? "Timed out waiting for the expected state. You can continue or Stop."
                : "Waiting for the observed F2 state...";
        testDialog.setMessage("Expected: " + TEST[testIndex][2] + "\n\n" + status + "\n" + observed);
        android.widget.Button next = testDialog.getButton(AlertDialog.BUTTON_POSITIVE);
        if (next != null) next.setEnabled(matched || timedOut);
    }

    private void cancelTest() {
        clearTestTimeout();
        testIndex = -1;
        testRunning = false;
        AlertDialog dialog = testDialog;
        testDialog = null;
        if (dialog != null) dialog.dismiss();
    }

    private void abortProofLost(OpenFytProtocol.DiagSnapshot before, int epoch) {
        boolean hadSent = testFrameSent;
        cancelTest();
        clearTestTasks();
        testRunning = false;
        testFrameSent = false;
        if (actions.serialEpoch() != epoch) {
            testRestorePending = false;
            restoreAwaitingVerification = false;
            testBefore = null;
            showTestNotice("Stationary vehicle proof lost and the MCU link changed during the audio line test. Audio state unverified — refresh and check mutes and amplifier.");
            return;
        }
        if (hadSent && before != null) {
            showTestNotice("Stationary vehicle proof lost. Audio line test stopped; restoring the previous audio state. Verify it afterwards.");
            putBack(before, epoch);
        } else {
            testRestorePending = false;
            restoreAwaitingVerification = false;
            testBefore = null;
            showTestNotice("Stationary vehicle proof lost. Audio line test stopped before changing audio state.");
            actions.onAudioRefresh();
        }
    }

    private void abortLinkChanged() {
        boolean unsafe = testFrameSent || testRestorePending;
        cancelTest();
        clearTestTasks();
        testRunning = false;
        testFrameSent = false;
        testRestorePending = false;
        restoreAwaitingVerification = false;
        testBefore = null;
        showTestNotice(unsafe
                ? "MCU link changed during the audio line test. Audio state unverified — refresh and check mutes and amplifier."
                : "MCU link changed. Audio line test stopped.");
    }

    /** Aborts an active test, cancels dialogs/callbacks and restores or reports unverified on stop/destroy. */
    void cleanup() {
        boolean active = testRunning || testDialog != null || testIndex >= 0;
        boolean needsRestore = testFrameSent || testRestorePending;
        OpenFytProtocol.DiagSnapshot before = testBefore;
        int epoch = testEpoch;
        cancelTest();
        timingWizard.cleanup();
        if (needsRestore) {
            if (before != null && actions.serialEpoch() == epoch) {
                showTestNotice("Audio line test stopped. Restore commands are being paced; state remains unverified until F2 confirms it.");
                putBack(before, epoch);
            } else {
                clearTestTasks();
                testRunning = false;
                testFrameSent = false;
                testRestorePending = false;
                restoreAwaitingVerification = false;
                testBefore = null;
                showTestNotice("Audio line test stopped. Audio state unverified — refresh and check mutes and amplifier.");
            }
        } else if (active) {
            clearTestTasks();
            showTestNotice("Audio line test stopped.");
        }
    }

    private void putBack(OpenFytProtocol.DiagSnapshot d, int epoch) {
        cancelTest();
        clearTestTasks();
        testRunning = false;
        testFrameSent = false;
        testRestorePending = true;
        restoreAwaitingVerification = false;
        restoreDeferredQueued = false;
        testBefore = d;
        testEpoch = epoch;
        final byte[][] frames = AudioData.restoreFrames(d, diag);
        final int generation = testTaskGeneration;
        showTestNotice("Restoring the pre-test audio state at 350 ms spacing; user mute is restored first and amplifier last. Waiting for F2 verification.");
        for (int i = 0; i < frames.length; i++) {
            final int index = i;
            postTestTask(i * 350L, () -> {
                if (!testRestorePending || generation != testTaskGeneration) return;
                if (actions.serialEpoch() != epoch) {
                    restoreFailed(generation, "MCU link changed during audio restore.");
                    return;
                }
                boolean ok = actions.onAudioTestRestoreStep(frames[index], epoch,
                        () -> restoreFailed(generation, "A restore command was queued but USB transport failed."));
                if (!ok) {
                    restoreFailed(generation, "A restore command could not be queued.");
                }
            });
        }
        postTestTask(frames.length * 350L, () -> {
            if (!testRestorePending || generation != testTaskGeneration) return;
            if (actions.serialEpoch() != epoch) {
                restoreFailed(generation, "MCU link changed during audio restore.");
                return;
            }
            restoreAwaitingVerification = true;
            showTestNotice("Audio restore commands queued; completion is unverified until matching F2 telemetry arrives.");
            actions.onAudioRefresh();
            for (long delay : new long[]{500L, 1000L, 2000L, 3500L}) {
                postTestTask(delay, () -> {
                    if (testRestorePending && generation == testTaskGeneration && restoreAwaitingVerification)
                        actions.onAudioRefresh();
                });
            }
            postTestTask(RESTORE_VERIFY_TIMEOUT_MS, () ->
                    restoreFailed(generation, "No matching F2 state arrived after the restore commands were queued."));
        });
    }

    private void verifyPendingRestore() {
        if (!testRestorePending || !restoreAwaitingVerification || testBefore == null) return;
        if (actions.serialEpoch() != testEpoch) {
            restoreFailed(testTaskGeneration, "MCU link changed while verifying the audio restore.");
            return;
        }
        if (!AudioData.restoreVerified(testBefore, diag)) {
            byte[] delayed = AudioData.restorePa13Frame(testBefore, diag);
            if (delayed != null && !restoreDeferredQueued) {
                final int generation = testTaskGeneration;
                restoreDeferredQueued = true;
                showTestNotice("The non-host PA13 timer finished. Queuing its final restore command; completion remains unverified.");
                if (!actions.onAudioTestRestoreStep(delayed, testEpoch,
                        () -> restoreFailed(generation, "The deferred PA13 restore command failed on USB"))) {
                    restoreFailed(generation, "The deferred PA13 restore command could not be queued.");
                }
            }
            return;
        }
        clearTestTasks();
        testRestorePending = false;
        restoreAwaitingVerification = false;
        restoreDeferredQueued = false;
        testBefore = null;
        showTestNotice("Previous audio state restored and verified by F2. Any source-change PA13 timer was left to finish.");
    }

    private void restoreFailed(int generation, String why) {
        if (!testRestorePending || generation != testTaskGeneration) return;
        clearTestTasks();
        testRestorePending = false;
        restoreAwaitingVerification = false;
        restoreDeferredQueued = false;
        testBefore = null;
        showTestNotice("Audio restore unverified: " + why + " Refresh and check user mute, PA13 and amplifier.");
    }

    private void postTestTask(long delayMs, Runnable action) {
        final Runnable[] holder = new Runnable[1];
        Runnable wrapped = () -> {
            if (holder[0] != null) testTasks.remove(holder[0]);
            action.run();
        };
        holder[0] = wrapped;
        testTasks.add(wrapped);
        ui.postDelayed(wrapped, delayMs);
    }

    private void clearTestTasks() {
        testTaskGeneration++;
        for (Runnable task : testTasks) ui.removeCallbacks(task);
        testTasks.clear();
    }

    private void showTestNotice(String message) {
        if (message == null || message.isEmpty()) {
            testNotice.setText("");
            testNotice.setVisibility(android.view.View.GONE);
            return;
        }
        testNotice.setText(message);
        testNotice.setVisibility(android.view.View.VISIBLE);
        actions.onAudioTestNotice(message);
    }
}
