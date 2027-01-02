package org.openfyt.companion;

import android.app.AlertDialog;
import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.Locale;

/**
 * Material 3 Crash Black-Box & Firmware Capabilities screen.
 * Balances Retained Fault State, decoded Firmware Capability chips, and Bus Health on the left
 * against a clean M3 hairline-divided Lifecycle Event Timeline with humanized units on the right.
 */
public final class BlackboxScreen {
    public interface Actions {
        void onRefreshBlackbox();
        void onClearCanCounters();
        void onCopyBlackbox(String report);
        void onBenchConfirm(long imageId);
        void onDumpRawSettings();
    }

    public final LinearLayout root;
    private final Context ctx;
    private final Actions actions;

    private final M3Components.StatusChip faultChip;
    private final TextView faultRegistersView;
    private final TextView uartErrView;
    private final TextView hostStatusView;
    private final TextView featureMaskSub;
    private final LinearLayout capabilityChipsHost;
    private final TextView featureVersionView;
    private final LinearLayout benchConfirmBtn;
    private final LinearLayout timelineHost;
    private final TextView timelineCountLabel;

    public BlackboxScreen(Context ctx, Actions actions) {
        this.ctx = ctx;
        this.actions = actions;
        root = new LinearLayout(ctx);
        root.setOrientation(LinearLayout.VERTICAL);

        LinearLayout columns = new LinearLayout(ctx);
        columns.setOrientation(LinearLayout.HORIZONTAL);

        // --- Left Column (44%): Fault Summary + Decoded Capabilities + Actions ---
        LinearLayout left = new LinearLayout(ctx);
        left.setOrientation(LinearLayout.VERTICAL);
        left.setLayoutParams(M3Components.weightParams(0.44f, 0));

        LinearLayout faultCard = M3Components.tonalCard(ctx, M3Tokens.SURFACE_CONTAINER, M3Tokens.R_LG, 16);
        LinearLayout fHead = new LinearLayout(ctx);
        fHead.setOrientation(LinearLayout.HORIZONTAL);
        fHead.setGravity(Gravity.CENTER_VERTICAL);
        TextView ft = M3Components.text(ctx, "Retained Fault State", M3Tokens.TYPE_TITLE_MD, M3Tokens.ON_SURFACE, true);
        ft.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        fHead.addView(ft);
        faultChip = new M3Components.StatusChip(ctx, R.drawable.ic_check_circle, "Awaiting log",
                M3Tokens.SURFACE_CONTAINER_HIGH, M3Tokens.ON_SURFACE_VARIANT);
        fHead.addView(faultChip.root);
        faultCard.addView(fHead);

        M3Components.addGap(ctx, faultCard, 12);
        faultRegistersView = M3Components.monoBlock(ctx, "PC: 0x00000000\nLR: 0x00000000");
        faultCard.addView(faultRegistersView);

        M3Components.addGap(ctx, faultCard, 10);
        uartErrView = M3Components.tabularText(ctx, "UART2 bus errors (ORE/FE/NE): —", M3Tokens.TYPE_BODY_MD, M3Tokens.ON_SURFACE_VARIANT, false);
        faultCard.addView(uartErrView);
        hostStatusView = M3Components.tabularText(ctx, "Host UART1 (ORE/FE/OVF): — · Reset flags: — · Save failures: —", M3Tokens.TYPE_LABEL_MD, M3Tokens.ON_SURFACE_VARIANT, false);
        hostStatusView.setPadding(0, M3Tokens.dp(ctx, 4), 0, 0);
        faultCard.addView(hostStatusView);
        left.addView(faultCard);

        M3Components.addGap(ctx, left, 12);

        LinearLayout featCard = M3Components.tonalCard(ctx, M3Tokens.SURFACE_CONTAINER, M3Tokens.R_LG, 16);
        featCard.addView(M3Components.text(ctx, "Firmware & Capabilities", M3Tokens.TYPE_TITLE_MD, M3Tokens.ON_SURFACE, true));
        M3Components.addGap(ctx, featCard, 6);
        featureVersionView = M3Components.text(ctx, "Awaiting firmware report from MCU", M3Tokens.TYPE_BODY_MD, M3Tokens.ON_SURFACE, false);
        featCard.addView(featureVersionView);
        M3Components.addGap(ctx, featCard, 10);

        capabilityChipsHost = new LinearLayout(ctx);
        capabilityChipsHost.setOrientation(LinearLayout.VERTICAL);
        featCard.addView(capabilityChipsHost);

        M3Components.addGap(ctx, featCard, 8);
        featureMaskSub = M3Components.tabularText(ctx, "Capability mask: —", M3Tokens.TYPE_LABEL_MD, M3Tokens.ON_SURFACE_VARIANT, false);
        featCard.addView(featureMaskSub);
        left.addView(featCard);

        M3Components.addGap(ctx, left, 14);

        LinearLayout btnRow = new LinearLayout(ctx);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setGravity(Gravity.CENTER_VERTICAL);
        btnRow.addView(M3Components.filledButton(ctx, "Refresh Log", R.drawable.ic_refresh, v -> actions.onRefreshBlackbox()));
        M3Components.addGap(ctx, btnRow, 8);
        btnRow.addView(M3Components.outlinedButton(ctx, "Copy Log", 0, v -> actions.onCopyBlackbox(buildExportText())));
        View btnSpacer = new View(ctx);
        btnSpacer.setLayoutParams(new LinearLayout.LayoutParams(0, 1, 1f));
        btnRow.addView(btnSpacer);
        btnRow.addView(M3Components.outlinedDangerButton(ctx, "Reset Bus Counters", 0, v -> confirmClearCan()));
        left.addView(btnRow);

        M3Components.addGap(ctx, left, 8);
        LinearLayout maintRow = new LinearLayout(ctx);
        maintRow.setOrientation(LinearLayout.HORIZONTAL);
        maintRow.setGravity(Gravity.CENTER_VERTICAL);
        benchConfirmBtn = M3Components.tonalButton(ctx, "Confirm Trial (F4 04)", 0, v -> confirmBenchTrial());
        M3Components.setPillButtonEnabled(benchConfirmBtn, false);
        maintRow.addView(benchConfirmBtn);
        M3Components.addGap(ctx, maintRow, 8);
        maintRow.addView(M3Components.outlinedButton(ctx, "Dump Raw Settings (F4 08)", 0, v -> actions.onDumpRawSettings()));
        left.addView(maintRow);

        columns.addView(left);

        // --- Right Column (56%): M3 List Lifecycle Event Timeline (no card-in-card nesting) ---
        LinearLayout right = M3Components.tonalCard(ctx, M3Tokens.SURFACE_CONTAINER, M3Tokens.R_LG, 16);
        right.setLayoutParams(M3Components.weightParams(0.56f, M3Tokens.dp(ctx, 14)));

        LinearLayout tHead = new LinearLayout(ctx);
        tHead.setOrientation(LinearLayout.HORIZONTAL);
        tHead.setGravity(Gravity.CENTER_VERTICAL);
        TextView tt = M3Components.text(ctx, "Lifecycle Event Timeline", M3Tokens.TYPE_TITLE_MD, M3Tokens.ON_SURFACE, true);
        tt.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        tHead.addView(tt);
        timelineCountLabel = M3Components.tabularText(ctx, "0 events", M3Tokens.TYPE_LABEL_MD, M3Tokens.ON_SURFACE_VARIANT, true);
        tHead.addView(timelineCountLabel);
        right.addView(tHead);

        M3Components.addGap(ctx, right, 10);
        right.addView(M3Components.hairlineDivider(ctx));

        timelineHost = new LinearLayout(ctx);
        timelineHost.setOrientation(LinearLayout.VERTICAL);
        right.addView(timelineHost);
        showEmptyTimeline();

        columns.addView(right);
        root.addView(columns);
    }

    private void showEmptyTimeline() {
        timelineHost.removeAllViews();
        LinearLayout empty = new LinearLayout(ctx);
        empty.setOrientation(LinearLayout.VERTICAL);
        empty.setGravity(Gravity.CENTER_HORIZONTAL);
        int p = M3Tokens.dp(ctx, 24);
        empty.setPadding(p, p, p, p);
        empty.addView(M3Components.text(ctx, "No black-box log loaded yet", M3Tokens.TYPE_TITLE_SM, M3Tokens.ON_SURFACE, true));
        M3Components.addGap(ctx, empty, 4);
        TextView sub = M3Components.text(ctx,
                "Tap Refresh Log over the MCU link to fetch the 24-entry retained lifecycle log.",
                M3Tokens.TYPE_BODY_MD, M3Tokens.ON_SURFACE_VARIANT, false);
        sub.setGravity(Gravity.CENTER);
        empty.addView(sub);
        timelineHost.addView(empty);
    }

    private OpenFytProtocol.BlackboxLog lastBlackbox;
    private OpenFytProtocol.FeatureInfo lastFeatures;

    public void updateFeatures(OpenFytProtocol.FeatureInfo fi) {
        lastFeatures = fi;
        featureVersionView.setText(fi.version.isEmpty() ? "No version string reported" : fi.version);
        featureMaskSub.setText(String.format(Locale.US, "Capability mask: 0x%08X", fi.mask) + fi.optionSummary());

        capabilityChipsHost.removeAllViews();
        String[] caps = OpenFytProtocol.FEATURE_NAMES;
        LinearLayout row = null;
        for (int i = 0; i < caps.length; i++) {
            if ((fi.mask & (1L << i)) == 0) continue;
            if (i == 21 && (!fi.supports(OpenFytProtocol.Option.CAN_RULES)
                    || !fi.supports(OpenFytProtocol.Option.CAN_FILTERS))) continue;
            if (row == null || row.getChildCount() >= 2) {
                if (row != null) M3Components.addGap(ctx, capabilityChipsHost, 6);
                row = new LinearLayout(ctx);
                row.setOrientation(LinearLayout.HORIZONTAL);
                capabilityChipsHost.addView(row);
            } else {
                M3Components.addGap(ctx, row, 6);
            }
            M3Components.StatusChip c = new M3Components.StatusChip(ctx, R.drawable.ic_check_circle, caps[i],
                    M3Tokens.SURFACE_CONTAINER_HIGH, M3Tokens.ON_SURFACE);
            row.addView(c.root);
        }
    }

    private OpenFytProtocol.StatusReport lastStatus;
    private OpenFytProtocol.HealthReport lastHealth;
    private OpenFytProtocol.BlackboxLog lastRenderedBlackbox;

    public void updateHealth(OpenFytProtocol.HealthReport h) {
        lastHealth = h;
        refreshBenchConfirm();
    }

    public void updateStatus(OpenFytProtocol.StatusReport st) {
        lastStatus = st;
        String hostText = String.format(Locale.US,
                "Host UART1 ORE %d · FE %d · OVF %d · Reset 0x%02X · Save fails %d · ID %08X",
                st.uartOre, st.uartFe, st.uartOvf, st.resetFlags, st.saveFailures, st.imageId);
        if (!hostText.contentEquals(hostStatusView.getText())) hostStatusView.setText(hostText);
        refreshBenchConfirm();
        if (lastBlackbox != null) showFaultRegisters(lastBlackbox);
    }

    private void refreshBenchConfirm() {
        boolean onTrial = lastHealth != null && lastHealth.hasTrial && (lastHealth.trialState & 0x7F) != 1;
        M3Components.setPillButtonEnabled(benchConfirmBtn, onTrial && lastStatus != null);
    }

    private void confirmBenchTrial() {
        if (lastStatus == null) return;
        final long id = lastStatus.imageId;
        new AlertDialog.Builder(ctx)
                .setTitle("Bench-Confirm Trial Image?")
                .setMessage(String.format(Locale.US,
                        "Ends trial mode for image ID %08X using two-step F4 04 confirmation. "
                        + "Use only on a bench: this vouches for a host link that has not proven itself.", id))
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Confirm Image", (d, w) -> actions.onBenchConfirm(id))
                .show();
    }

    public void showRawSettings(byte[] payload) {
        StringBuilder sb = new StringBuilder();
        for (int i = 2; i < payload.length; i++) {
            if (i > 2) sb.append((i - 2) % 16 == 0 ? '\n' : ' ');
            Hex.appendUpper(sb, payload, i, i + 1);
        }
        String hex = sb.toString();
        new AlertDialog.Builder(ctx)
                .setTitle("Raw MCU Settings (F4 08, " + (payload.length - 2) + " B)")
                .setMessage(hex)
                .setPositiveButton("Copy Hex", (d, w) -> actions.onCopyBlackbox(hex))
                .setNegativeButton("Close", null)
                .show();
    }

    public void updateBlackbox(OpenFytProtocol.BlackboxLog bb) {
        lastBlackbox = bb;
        if (bb == null || bb == lastRenderedBlackbox) return;
        lastRenderedBlackbox = bb;
        boolean clean = bb.faultPc == 0 && bb.faultLr == 0;
        faultChip.update(ctx,
                clean ? R.drawable.ic_check_circle : R.drawable.ic_warning,
                clean ? "No Faults" : "Fault Captured",
                clean ? M3Tokens.SUCCESS_CONTAINER : M3Tokens.ERROR_CONTAINER,
                clean ? M3Tokens.ON_SUCCESS_CONTAINER : M3Tokens.ON_ERROR_CONTAINER);
        showFaultRegisters(bb);
        uartErrView.setText(String.format(Locale.US, "UART2 bus errors (ORE/FE/NE): %d", bb.busErrors));

        timelineHost.removeAllViews();
        timelineCountLabel.setText(String.format(Locale.US, "%d events", bb.events.size()));
        if (bb.events.isEmpty()) {
            showEmptyTimeline();
            return;
        }
        for (int i = 0; i < bb.events.size(); i++) {
            OpenFytProtocol.EventEntry e = bb.events.get(i);
            timelineHost.addView(buildEventRow(e));
            if (i < bb.events.size() - 1) timelineHost.addView(M3Components.hairlineDivider(ctx));
        }
        M3Components.animateFadeThrough(ctx, timelineHost);
    }

    /** SP, IPSR and the save count come from F4 05, which may arrive after the log. */
    private void showFaultRegisters(OpenFytProtocol.BlackboxLog bb) {
        String registers = lastStatus != null
                ? String.format(Locale.US, "PC: 0x%08X · LR: 0x%08X\nSP: 0x%08X · IPSR: %d · Saves: %d",
                        bb.faultPc, bb.faultLr, lastStatus.faultSp, lastStatus.faultIpsr, lastStatus.saves)
                : String.format(Locale.US, "PC: 0x%08X\nLR: 0x%08X", bb.faultPc, bb.faultLr);
        if (!registers.contentEquals(faultRegistersView.getText())) faultRegistersView.setText(registers);
    }

    private View buildEventRow(OpenFytProtocol.EventEntry e) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        int py = M3Tokens.dp(ctx, 11);
        row.setPadding(M3Tokens.dp(ctx, 4), py, M3Tokens.dp(ctx, 4), py);

        TextView ts = M3Components.tabularText(ctx, formatSeconds(e.uptimeS), M3Tokens.TYPE_LABEL_MD, M3Tokens.ON_SURFACE_VARIANT, true);
        ts.setMinWidth(M3Tokens.dp(ctx, 72));
        row.addView(ts);

        String name = e.name();
        int badgeBg = M3Tokens.SURFACE_CONTAINER_HIGH;
        int badgeFg = M3Tokens.ON_SURFACE;
        if ("BOOT".equals(name) || "ACC_ON".equals(name) || "WAKE".equals(name)) {
            badgeBg = M3Tokens.SUCCESS_CONTAINER;
            badgeFg = M3Tokens.ON_SUCCESS_CONTAINER;
        } else if ("FAN_ON".equals(name) || "FAN_OFF".equals(name) || "AMP".equals(name)) {
            badgeBg = M3Tokens.TERTIARY_CONTAINER;
            badgeFg = M3Tokens.ON_TERTIARY_CONTAINER;
        } else if ("MUTE".equals(name)) {
            badgeBg = e.arg == 0 ? M3Tokens.SUCCESS_CONTAINER : M3Tokens.SECONDARY_CONTAINER;
            badgeFg = e.arg == 0 ? M3Tokens.ON_SUCCESS_CONTAINER : M3Tokens.ON_SECONDARY_CONTAINER;
        } else if ("LOW_VOLT".equals(name) || "BUS_ERR".equals(name) || "BUS_LOST".equals(name) || "BUS_BAUD".equals(name) || "BUS_DROP".equals(name) || "BUS_BAD".equals(name) || "CRANK_MUTE".equals(name) || "HOST_RESTART".equals(name) || "DEEP".equals(name) || "WAKE_REFUSED".equals(name)) {
            badgeBg = M3Tokens.WARNING_CONTAINER;
            badgeFg = M3Tokens.ON_WARNING_CONTAINER;
        } else if ("BOOTLOADER".equals(name) || "OVERTEMP".equals(name)) {
            badgeBg = M3Tokens.ERROR_CONTAINER;
            badgeFg = M3Tokens.ON_ERROR_CONTAINER;
        }

        M3Components.StatusChip chip = new M3Components.StatusChip(ctx, 0, name, badgeBg, badgeFg);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.rightMargin = M3Tokens.dp(ctx, 12);
        chip.root.setLayoutParams(clp);
        row.addView(chip.root);

        TextView detail = M3Components.tabularText(ctx, formatEventDetail(name, e.arg), M3Tokens.TYPE_BODY_MD, M3Tokens.ON_SURFACE, false);
        detail.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        detail.setGravity(Gravity.END);
        row.addView(detail);
        return row;
    }

    private static String formatSeconds(int s) {
        int h = s / 3600;
        int m = (s % 3600) / 60;
        int rem = s % 60;
        if (h > 0) return String.format(Locale.US, "%d:%02d:%02d", h, m, rem);
        return String.format(Locale.US, "%02d:%02d", m, rem);
    }

    private static String formatEventDetail(String name, int arg) {
        if ("BOOT".equals(name)) return "Power-on";
        if ("ACC_ON".equals(name)) return "Ignition on";
        if ("ACC_OFF".equals(name)) return "Ignition off";
        if ("LOW_VOLT".equals(name)) return M3Components.formatSupplyVolts(arg) + " cutoff";
        if ("SLEEP".equals(name)) return "Entered sleep";
        if ("WAKE".equals(name)) return "Woke from sleep";
        if ("HOST_RESTART".equals(name)) return "Power-cycle #" + arg;
        if ("FAN_ON".equals(name) || "FAN_OFF".equals(name)) return arg + " °C SoC";
        if ("BOOTLOADER".equals(name)) {
            if (arg == 0) return "Host request (EB 00 01)";
            if (arg == 1) return "Hardware key chord";
            return "Source " + arg;
        }
        if ("BUS_ERR".equals(name)) return OpenFytProtocol.decodeBusErrArg(arg);
        if ("BUS_LOST".equals(name)) return "Silent for " + arg + " s";
        if ("BUS_BAUD".equals(name)) return (arg * 1200) + " bps";
        if ("BUS_DROP".equals(name)) return OpenFytProtocol.decodeBusDropArg(arg);
        if ("BUS_BAD".equals(name)) return "Damaged frames ×" + arg;
        if ("CRANK_MUTE".equals(name)) return M3Components.formatSupplyVolts(arg) + " dip";
        if ("AMP".equals(name)) return OpenFytProtocol.decodeAmpReason(arg);
        if ("MUTE".equals(name)) return OpenFytProtocol.decodeMuteReason(arg);
        if ("OVERTEMP".equals(name)) return arg + " °C SoC (overtemp)";
        if ("DEEP".equals(name)) return "Supply off · " + Power.reason(false, arg);
        if ("WAKE_REFUSED".equals(name)) return "Wake blocked · " + Power.reason(false, arg);
        return "Value " + arg;
    }

    private String buildExportText() {
        StringBuilder sb = new StringBuilder();
        sb.append("{\n  \"schema\": \"openfyt.blackbox/1\",\n");
        if (lastFeatures != null) {
            sb.append(String.format(Locale.US, "  \"firmware\": \"%s\",\n  \"feature_mask\": \"0x%08X\",\n",
                    lastFeatures.version.replace("\"", "\\\""), lastFeatures.mask));
        }
        if (lastStatus != null) {
            sb.append(String.format(Locale.US,
                    "  \"image_id\": \"0x%08X\",\n  \"reset_flags\": \"0x%02X\",\n  \"fault_ipsr\": %d,\n  \"fault_sp\": \"0x%08X\",\n  \"uart1_errors\": {\"ore\": %d, \"fe\": %d, \"ovf\": %d},\n  \"flash_saves\": %d,\n  \"save_failures\": %d,\n",
                    lastStatus.imageId, lastStatus.resetFlags, lastStatus.faultIpsr, lastStatus.faultSp,
                    lastStatus.uartOre, lastStatus.uartFe, lastStatus.uartOvf, lastStatus.saves, lastStatus.saveFailures));
        }
        if (lastBlackbox != null) {
            sb.append(String.format(Locale.US, "  \"fault_pc\": \"0x%08X\",\n  \"fault_lr\": \"0x%08X\",\n  \"uart2_errors\": %d,\n  \"events\": [\n",
                    lastBlackbox.faultPc, lastBlackbox.faultLr, lastBlackbox.busErrors));
            for (int i = 0; i < lastBlackbox.events.size(); i++) {
                OpenFytProtocol.EventEntry e = lastBlackbox.events.get(i);
                sb.append(String.format(Locale.US, "    {\"uptime_s\": %d, \"code\": %d, \"name\": \"%s\", \"arg\": %d, \"detail\": \"%s\"}%s\n",
                        e.uptimeS, e.code, e.name(), e.arg, formatEventDetail(e.name(), e.arg).replace("\"", "\\\""),
                        i + 1 < lastBlackbox.events.size() ? "," : ""));
            }
            sb.append("  ]\n}");
        } else {
            sb.append("  \"events\": []\n}");
        }
        return sb.toString();
    }

    private void confirmClearCan() {
        new AlertDialog.Builder(ctx)
                .setTitle("Reset Bus Counters?")
                .setMessage("Resets UART2 and CAN RX/TX/error statistics on the MCU.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Reset Counters", (d, w) -> actions.onClearCanCounters())
                .show();
    }
}
