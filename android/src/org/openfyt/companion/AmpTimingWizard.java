package org.openfyt.companion;

import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.text.InputType;
import android.widget.EditText;
import java.util.Arrays;

/**
 * Step-by-step wizard for the seven amplifier/mute timing fields.
 * Only writes through the caller's verified coalesced transaction path; never raw frames.
 */
final class AmpTimingWizard {
    interface Actions {
        void onApply(int[] values);
        String liveGates();
    }

    private final Context ctx;
    private final Actions actions;
    private AlertDialog dialog;

    AmpTimingWizard(Context ctx, Actions actions) {
        this.ctx = ctx;
        this.actions = actions;
    }

    void start(int[] initial) {
        int[] v = new int[AudioData.AMP_TIMING_MAX.length];
        if (initial != null) System.arraycopy(initial, 0, v, 0, Math.min(initial.length, v.length));
        step(v, 0);
    }

    private void step(int[] v, int index) {
        if (index == v.length) {
            String error = AudioData.validateAmpTiming(v);
            if (error != null) return;
            actions.onApply(Arrays.copyOf(v, v.length));
            return;
        }
        int max = AudioData.AMP_TIMING_MAX[index];
        String field = AudioData.AMP_TIMING_FIELDS[index];
        String hint = hint(index);
        String message = field + " · " + hint + "\nRange: 0.." + max + " in 0.1 s steps"
                + "\n\nLive F2 audio gating:\n" + actions.liveGates()
                + "\n\nStarting points only; these delays have not been measured on your vehicle.";
        EditText input = new EditText(ctx);
        input.setInputType(InputType.TYPE_CLASS_NUMBER);
        input.setText(String.valueOf(v[index]));
        input.setSelection(input.getText().length());
        AlertDialog.Builder b = new AlertDialog.Builder(ctx)
                .setTitle("Amplifier timing · " + (index + 1) + " of " + v.length + " · " + AudioData.AMP_TIMING_NAMES[index])
                .setMessage(message)
                .setView(input)
                .setNegativeButton("Cancel", null);
        if (index > 0) {
            b.setNeutralButton("Back", (d, w) -> step(v, index - 1));
        }
        b.setPositiveButton(index + 1 == v.length ? "Review & apply" : "Next", null);
        AlertDialog nextDialog = b.create();
        dialog = nextDialog;
        nextDialog.setOnShowListener(d -> nextDialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener(view -> {
            int parsed;
            try {
                parsed = Integer.parseInt(input.getText().toString().trim());
            } catch (NumberFormatException e) {
                input.setError("Enter a whole number 0.." + max);
                return;
            }
            if (parsed < 0 || parsed > max) {
                input.setError(field + " must be 0.." + max);
                return;
            }
            v[index] = parsed;
            nextDialog.dismiss();
            step(v, index + 1);
        }));
        nextDialog.setOnDismissListener(d -> { if (dialog == nextDialog) dialog = null; });
        nextDialog.show();
    }

    /** Dismisses an open wizard dialog on Activity stop/destroy. */
    void cleanup() {
        AlertDialog current = dialog;
        dialog = null;
        if (current != null) current.dismiss();
    }

    private static String hint(int index) {
        switch (index) {
            case 0: return "Wait after Android's full-state request at a cold start (0 = stock 6.5 s).";
            case 1: return "Same wait on a warm restart when Android kept its power (0 = cold start value).";
            case 2: return "Shortest time the amplifier stays off before it may start again.";
            case 3: return "PB13 hold after the sound is muted on ignition off, low supply or restart.";
            case 4: return "Delay before PB6 unmutes after the amplifier and sound come up.";
            case 5: return "Mute while the amplifier warms up before sound is unmuted.";
            default: return "Delay before PB13 drops after an amplifier off request.";
        }
    }
}
