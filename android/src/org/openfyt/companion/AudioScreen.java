package org.openfyt.companion;

import android.app.AlertDialog;
import android.content.Context;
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
        void onAudioClearStats();
        void onAudioCopy(String report);
        void onAudioBackup();
        void onAudioRestore();
        boolean onAudioTestStep(byte[] frame);
    }

    /** Name, command and what to measure. The last steps put common states back. */
    private static final Object[][] TEST = {
        {"User mute on", OpenFytProtocol.cmdUserMute(true), "PB6 goes low"},
        {"User mute off", OpenFytProtocol.cmdUserMute(false), "PB6 goes high after the unmute delay"},
        {"PA13 mute on", OpenFytProtocol.frame(new byte[]{1, 0, (byte) 0xA2}), "PA13 goes high"},
        {"PA13 mute off", OpenFytProtocol.frame(new byte[]{1, 0, (byte) 0xA0}), "PA13 goes low"},
        {"Amplifier off", OpenFytProtocol.cmdAmp(false), "PB13 goes low"},
        {"Amplifier on", OpenFytProtocol.cmdAmp(true), "PB13 goes high"},
        {"Gain 0", OpenFytProtocol.cmdGain(0), "PF0 low, PF1 low"},
        {"Gain 1", OpenFytProtocol.cmdGain(1), "PF0 high, PF1 low"},
        {"Gain 2", OpenFytProtocol.cmdGain(2), "PF0 low, PF1 high"},
        {"Gain 3", OpenFytProtocol.cmdGain(3), "PF0 high, PF1 high"},
        {"Beep", OpenFytProtocol.frame(new byte[]{1, 0, 0x52}), "One short tone"},
    };

    public final LinearLayout root;
    private final Context ctx;
    private final Actions actions;
    private final ReverseDucking ducking;
    private final TextView why, state, sources, warnings, history, counters;
    private final LinearLayout applyBtn;
    private final M3Components.SliderRow callGain, reverseGain, gainMute, sourceMute, rest, start, warm, reverseLag;
    private final M3Components.SwitchRow keepBeep, longBeep, warnBeep;
    private OpenFytProtocol.DiagSnapshot diag;
    private int[] synced, policy;
    private final int[] slots = new int[2 * AudioData.SLOTS];

    public AudioScreen(Context ctx, Actions actions) {
        this.ctx = ctx;
        this.actions = actions;
        root = column();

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

        card = card("Sound options");
        warnings = body(card);
        warnings.setTextColor(M3Tokens.WARNING);
        M3Components.IntFormatter gain = v -> v == 0 ? "Common gain" : "G" + (v - 1);
        callGain = slider(card, "Gain during a call", "Goes back when the call ends", 4, gain);
        reverseGain = slider(card, "Gain in reverse", "Applies to wire, CAN and host reverse. Gain codes have no verified loudness order.", 4, gain);
        gainMute = slider(card, "Mute around a gain change", "Silent before and after the change", 50, v -> v == 0 ? "Off" : v * 10 + " ms");
        sourceMute = slider(card, "Mute on a source change", "Starts when Android reports the new source", 100, v -> v == 0 ? "Off" : v * 10 + " ms");
        start = slider(card, "Amplifier start delay", "After Android's request at a cold start", 150, v -> v == 0 ? "Stock (6.5 s)" : seconds(v));
        warm = slider(card, "Amplifier restart delay", "The same while Android kept its power, as after a short ignition off", 150, v -> v == 0 ? "As the start delay" : seconds(v));
        rest = slider(card, "Shortest amplifier off time", "Protects an amplifier from fast off and on", 100, v -> v == 0 ? "Off" : seconds(v));
        reverseLag = slider(card, "Longer mute after reverse", "Only with mute in reverse on", 50, v -> v == 0 ? "Off" : seconds(v));
        keepBeep = toggle(card, "Remember the buzzer setting", "Stock turns the buzzer on again after a restart");
        longBeep = toggle(card, "Two beeps for a long press", "On steering keys set to long press");
        warnBeep = toggle(card, "Three beeps for high temperature", "Uses the high temperature limit on the Policy screen");
        M3Components.addGap(ctx, card, 6);
        card.addView(M3Components.text(ctx, "Gain per source", M3Tokens.TYPE_LABEL_MD, M3Tokens.ON_SURFACE_VARIANT, true));
        sources = body(card);
        row = row(card);
        for (int g = 0; g < 4; g++) {
            final int level = g;
            add(row, M3Components.outlinedButton(ctx, "This source: G" + g, 0, v -> sourceGain(level)));
        }
        add(row, M3Components.outlinedButton(ctx, "Common gain", 0, v -> sourceGain(-1)));
        row = row(card);
        applyBtn = M3Components.filledButton(ctx, "Apply options", R.drawable.ic_check_circle, v -> actions.onAudioApply(synced, edited()));
        add(row, applyBtn);
        add(row, M3Components.outlinedButton(ctx, "Undo edits", 0, v -> { if (synced != null) load(synced); }));
        add(row, M3Components.outlinedButton(ctx, "Defaults", 0, v -> { if (synced != null) show(new int[AudioData.SIZE]); }));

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
        int[] v = Arrays.copyOf(slots, AudioData.SIZE);
        v[AudioData.CALL_GAIN] = callGain.getValue();
        v[AudioData.REVERSE_GAIN] = reverseGain.getValue();
        v[AudioData.GAIN_MUTE] = gainMute.getValue();
        v[AudioData.SOURCE_MUTE] = sourceMute.getValue();
        v[AudioData.AMP_REST] = rest.getValue();
        v[AudioData.AMP_START] = start.getValue();
        v[AudioData.AMP_WARM] = warm.getValue();
        v[AudioData.REVERSE_LAG] = reverseLag.getValue();
        v[AudioData.FLAGS] = (keepBeep.isChecked() ? 1 : 0) | (longBeep.isChecked() ? 2 : 0) | (warnBeep.isChecked() ? 4 : 0);
        return v;
    }

    private void show(int[] v) {
        System.arraycopy(v, 0, slots, 0, slots.length);
        callGain.setValue(v[AudioData.CALL_GAIN], false);
        reverseGain.setValue(v[AudioData.REVERSE_GAIN], false);
        gainMute.setValue(v[AudioData.GAIN_MUTE], false);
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
        sources.setText(AudioData.sourceGains(v) + (diag != null && diag.extendedAudio
                ? String.format(Locale.US, "\nPlaying now: source 0x%02X", diag.source) : ""));
        List<String> w = AudioData.warnings(policy, v);
        if (synced == null) w.add(0, "Refresh to read the options from the controller before you change them.");
        warnings.setText(String.join("\n", w));
        warnings.setVisibility(w.isEmpty() ? android.view.View.GONE : android.view.View.VISIBLE);
    }

    private void sourceGain(int gain) {
        if (diag == null || !diag.extendedAudio || synced == null) return;
        int[] v = edited();
        if (!AudioData.setSourceGain(v, diag.source, gain)) {
            new AlertDialog.Builder(ctx).setTitle("All 7 places are in use")
                    .setMessage("Play a source that has its own gain and choose Common gain to free a place.")
                    .setPositiveButton("Close", null).show();
            return;
        }
        show(v);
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
    }

    public void disconnected() {
        synced = null;
        policy = null;
        updateDiag(null);
        changed();
    }

    void stopDucking() { ducking.stop(); }

    public void updateDiag(OpenFytProtocol.DiagSnapshot d) {
        if (d == null) ducking.stop();
        else ducking.update(d);
        diag = d;
        why.setText("• " + String.join("\n• ", AudioData.why(d)));
        state.setText(d == null || !d.extendedAudio ? "" : d.gates() + "\n" + d.amplifier()
                + (d.gainNow >= 0 ? "\nGain in use G" + d.gainNow : "") + " · " + d.storageStatus());
        changed();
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

    private void confirmTest() {
        if (diag == null || !diag.extendedAudio) {
            actions.onAudioRefresh();
            return;
        }
        OpenFytProtocol.DiagSnapshot before = diag;
        new AlertDialog.Builder(ctx).setTitle("Test each line")
                .setMessage("Switches the mutes, the amplifier and the gain in turn so you can measure or listen. Only while parked, "
                        + "at low volume. Gain changes can be loud. At the end the app requests the previous settings. Verify them after the test. An AMP OFF request can override automatic startup until the next host restart.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Start", (d, w) -> step(0, before)).show();
    }

    private void step(int index, OpenFytProtocol.DiagSnapshot before) {
        if (index == TEST.length || !actions.onAudioTestStep((byte[]) TEST[index][1])) {
            putBack(before);
            return;
        }
        new AlertDialog.Builder(ctx).setTitle((index + 1) + " of " + TEST.length + " · " + TEST[index][0])
                .setMessage("Expected: " + TEST[index][2]).setCancelable(false)
                .setNegativeButton("Stop", (d, w) -> putBack(before))
                .setPositiveButton(index + 1 == TEST.length ? "Finish" : "Next", (d, w) -> step(index + 1, before)).show();
    }

    private void putBack(OpenFytProtocol.DiagSnapshot d) {
        actions.onAudioTestStep(OpenFytProtocol.cmdGain(d.gain));
        actions.onAudioTestStep(OpenFytProtocol.cmdAmp(d.ampRequested()));
        actions.onAudioTestStep(OpenFytProtocol.frame(new byte[]{1, 0, (byte) ((d.audioFlags & 8) != 0 ? 0xA2 : 0xA0)}));
        actions.onAudioTestStep(OpenFytProtocol.cmdUserMute(d.userMuted()));
        actions.onAudioRefresh();
    }
}
