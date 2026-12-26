package org.openfyt.companion;

import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.Locale;

/**
 * First-party Material 3 Dashboard screen for OpenFYT Companion.
 * Displays a glanceable 2x2 automotive telemetry grid, stateful Material 3 Segmented
 * Audio/Amplifier controls, automatic SoC thermal feed, and an animated collapsible
 * raw ADC/GPIO/UART2 diagnostics panel.
 */
public final class DashboardScreen {
    public interface Actions {
        void onPollNow();
        void onToggleTempFeed(boolean enabled);
        void onAudioMuteChanged(boolean muted);
        void onAmpChanged(boolean on);
    }

    public final LinearLayout root;
    private final Context ctx;

    // Tile 1: Power & Uptime
    private final TextView powerValue, powerSub;
    private final M3Components.StatusChip powerChip;

    // Tile 2: Thermal & Fan
    private final TextView thermalValue, thermalSub;
    private final M3Components.StatusChip fanChip;
    private final M3Components.SwitchRow tempFeedSwitch;

    // Tile 3: Supply & Display
    private final TextView supplyValue, supplySub;
    private final M3Components.StatusChip accChip;

    // Tile 4: CAN & UART2 Bus
    private final TextView canValue, canSub;
    private final M3Components.StatusChip canChip;

    // Stateful Segmented Controls
    private final M3Components.SegmentedToggle audioToggle;
    private final M3Components.SegmentedToggle ampToggle;

    // Collapsible Raw Diagnostics with animated vector chevron
    private final ImageView rawChevron;
    private final TextView rawToggleLabel;
    private final TextView rawDiagView;
    private boolean rawExpanded = false;

    private String lastMcuVersion = "";

    public DashboardScreen(Context ctx, Actions actions) {
        this.ctx = ctx;
        root = new LinearLayout(ctx);
        root.setOrientation(LinearLayout.VERTICAL);

        // --- Row 1: Power & Thermal ---
        LinearLayout row1 = new LinearLayout(ctx);
        row1.setOrientation(LinearLayout.HORIZONTAL);

        // Tile 1: Power & Uptime
        LinearLayout powerCard = M3Components.tonalCard(ctx, M3Tokens.SURFACE_CONTAINER, M3Tokens.R_LG, 16);
        powerCard.setLayoutParams(M3Components.weightParams(1f, 0));
        LinearLayout pHead = rowBetween();
        pHead.addView(M3Components.text(ctx, "Power & Uptime", M3Tokens.TYPE_TITLE_SM, M3Tokens.ON_SURFACE_VARIANT, true));
        powerChip = new M3Components.StatusChip(ctx, R.drawable.ic_check_circle, "Awaiting link", M3Tokens.SURFACE_CONTAINER_HIGH, M3Tokens.ON_SURFACE_VARIANT);
        pHead.addView(powerChip.root);
        powerCard.addView(pHead);
        powerValue = M3Components.tabularText(ctx, "—", M3Tokens.TYPE_DISPLAY_SM, M3Tokens.ON_SURFACE, true);
        powerValue.setPadding(0, M3Tokens.dp(ctx, 8), 0, M3Tokens.dp(ctx, 4));
        powerCard.addView(powerValue);
        powerSub = M3Components.tabularText(ctx, "Connect USB-UART or tap Refresh for live MCU health", M3Tokens.TYPE_BODY_MD, M3Tokens.ON_SURFACE_VARIANT, false);
        powerCard.addView(powerSub);
        row1.addView(powerCard);

        // Tile 2: Thermal & Fan
        LinearLayout thermalCard = M3Components.tonalCard(ctx, M3Tokens.SURFACE_CONTAINER, M3Tokens.R_LG, 16);
        thermalCard.setLayoutParams(M3Components.weightParams(1f, M3Tokens.dp(ctx, 12)));
        LinearLayout tHead = rowBetween();
        tHead.addView(M3Components.text(ctx, "Thermal & Fan", M3Tokens.TYPE_TITLE_SM, M3Tokens.ON_SURFACE_VARIANT, true));
        fanChip = new M3Components.StatusChip(ctx, 0, "Fan —", M3Tokens.SURFACE_CONTAINER_HIGH, M3Tokens.ON_SURFACE_VARIANT);
        tHead.addView(fanChip.root);
        thermalCard.addView(tHead);
        int localTemp = ThermalReader.readSocTempC();
        thermalValue = M3Components.tabularText(ctx, localTemp >= 0 ? (localTemp + " °C") : "—", M3Tokens.TYPE_DISPLAY_SM, M3Tokens.ON_SURFACE, true);
        thermalValue.setPadding(0, M3Tokens.dp(ctx, 8), 0, M3Tokens.dp(ctx, 4));
        thermalCard.addView(thermalValue);
        thermalSub = M3Components.tabularText(ctx,
                localTemp >= 0 ? "Local SoC thermal zone · Closed-loop ready" : "Thermal zone unavailable on this host",
                M3Tokens.TYPE_BODY_MD, M3Tokens.ON_SURFACE_VARIANT, false);
        thermalCard.addView(thermalSub);
        row1.addView(thermalCard);
        root.addView(row1);

        M3Components.addGap(ctx, root, 12);

        // --- Row 2: Supply/Display & CAN/UART2 ---
        LinearLayout row2 = new LinearLayout(ctx);
        row2.setOrientation(LinearLayout.HORIZONTAL);

        // Tile 3: Supply & Display
        LinearLayout supplyCard = M3Components.tonalCard(ctx, M3Tokens.SURFACE_CONTAINER, M3Tokens.R_LG, 16);
        supplyCard.setLayoutParams(M3Components.weightParams(1f, 0));
        LinearLayout sHead = rowBetween();
        sHead.addView(M3Components.text(ctx, "Supply & Backlight", M3Tokens.TYPE_TITLE_SM, M3Tokens.ON_SURFACE_VARIANT, true));
        accChip = new M3Components.StatusChip(ctx, 0, "ACC —", M3Tokens.SURFACE_CONTAINER_HIGH, M3Tokens.ON_SURFACE_VARIANT);
        sHead.addView(accChip.root);
        supplyCard.addView(sHead);
        supplyValue = M3Components.tabularText(ctx, "—", M3Tokens.TYPE_DISPLAY_SM, M3Tokens.ON_SURFACE, true);
        supplyValue.setPadding(0, M3Tokens.dp(ctx, 8), 0, M3Tokens.dp(ctx, 4));
        supplyCard.addView(supplyValue);
        supplySub = M3Components.tabularText(ctx, "Supply voltage ADC · Light sensor · Reverse & Antenna", M3Tokens.TYPE_BODY_MD, M3Tokens.ON_SURFACE_VARIANT, false);
        supplyCard.addView(supplySub);
        row2.addView(supplyCard);

        // Tile 4: CAN & UART2 Bus
        LinearLayout canCard = M3Components.tonalCard(ctx, M3Tokens.SURFACE_CONTAINER, M3Tokens.R_LG, 16);
        canCard.setLayoutParams(M3Components.weightParams(1f, M3Tokens.dp(ctx, 12)));
        LinearLayout cHead = rowBetween();
        cHead.addView(M3Components.text(ctx, "CAN & UART2 Bus", M3Tokens.TYPE_TITLE_SM, M3Tokens.ON_SURFACE_VARIANT, true));
        canChip = new M3Components.StatusChip(ctx, 0, "Idle", M3Tokens.SURFACE_CONTAINER_HIGH, M3Tokens.ON_SURFACE_VARIANT);
        cHead.addView(canChip.root);
        canCard.addView(cHead);
        canValue = M3Components.tabularText(ctx, "—", M3Tokens.TYPE_DISPLAY_SM, M3Tokens.ON_SURFACE, true);
        canValue.setPadding(0, M3Tokens.dp(ctx, 8), 0, M3Tokens.dp(ctx, 4));
        canCard.addView(canValue);
        canSub = M3Components.tabularText(ctx, "Baud rate · RX/TX totals · framing error counters", M3Tokens.TYPE_BODY_MD, M3Tokens.ON_SURFACE_VARIANT, false);
        canCard.addView(canSub);
        row2.addView(canCard);
        root.addView(row2);

        M3Components.addGap(ctx, root, 14);

        // --- Row 3: Stateful Audio & Thermal Controls ---
        LinearLayout controlCard = M3Components.tonalCard(ctx, M3Tokens.SURFACE_CONTAINER_LOW, M3Tokens.R_LG, 16);
        controlCard.addView(M3Components.text(ctx, "Cabin Audio & Thermal Controls", M3Tokens.TYPE_TITLE_MD, M3Tokens.ON_SURFACE, true));
        M3Components.addGap(ctx, controlCard, 12);

        LinearLayout toggleRow = new LinearLayout(ctx);
        toggleRow.setOrientation(LinearLayout.HORIZONTAL);

        // Speaker Audio Segmented Toggle
        LinearLayout audioCol = new LinearLayout(ctx);
        audioCol.setOrientation(LinearLayout.VERTICAL);
        audioCol.setLayoutParams(M3Components.weightParams(1f, 0));
        audioCol.addView(M3Components.text(ctx, "Speaker Output", M3Tokens.TYPE_LABEL_MD, M3Tokens.ON_SURFACE_VARIANT, true));
        M3Components.addGap(ctx, audioCol, 6);
        audioToggle = new M3Components.SegmentedToggle(ctx, "Unmuted", "Muted", false, actions::onAudioMuteChanged);
        audioCol.addView(audioToggle.root);
        toggleRow.addView(audioCol);

        // External Amplifier Segmented Toggle
        LinearLayout ampCol = new LinearLayout(ctx);
        ampCol.setOrientation(LinearLayout.VERTICAL);
        ampCol.setLayoutParams(M3Components.weightParams(1f, M3Tokens.dp(ctx, 14)));
        ampCol.addView(M3Components.text(ctx, "External Amplifier", M3Tokens.TYPE_LABEL_MD, M3Tokens.ON_SURFACE_VARIANT, true));
        M3Components.addGap(ctx, ampCol, 6);
        ampToggle = new M3Components.SegmentedToggle(ctx, "AMP ON", "AMP OFF", false, off -> actions.onAmpChanged(!off));
        ampCol.addView(ampToggle.root);
        toggleRow.addView(ampCol);

        controlCard.addView(toggleRow);
        M3Components.addGap(ctx, controlCard, 12);

        tempFeedSwitch = new M3Components.SwitchRow(
                ctx,
                "Automatic SoC Thermal Feed",
                "Sends head-unit SoC temperature to the MCU every 5 seconds for closed-loop fan control",
                false,
                actions::onToggleTempFeed);
        controlCard.addView(tempFeedSwitch.root);
        root.addView(controlCard);

        M3Components.addGap(ctx, root, 12);

        // --- Row 4: Collapsible Raw Bench Diagnostics ---
        LinearLayout rawCard = M3Components.outlinedCard(ctx, M3Tokens.SURFACE_CONTAINER_LOW, M3Tokens.R_LG, 14);
        LinearLayout rawHeader = rowBetween();
        rawHeader.setClickable(true);
        rawHeader.setFocusable(true);
        rawHeader.setMinimumHeight(M3Tokens.dp(ctx, 44));
        rawHeader.addView(M3Components.text(ctx, "Raw ADC, GPIO & UART2 Diagnostics", M3Tokens.TYPE_TITLE_SM, M3Tokens.ON_SURFACE, true));

        LinearLayout rawRight = new LinearLayout(ctx);
        rawRight.setOrientation(LinearLayout.HORIZONTAL);
        rawRight.setGravity(Gravity.CENTER_VERTICAL);
        rawToggleLabel = M3Components.text(ctx, "Show details", M3Tokens.TYPE_LABEL_LG, M3Tokens.PRIMARY, true);
        rawRight.addView(rawToggleLabel);
        M3Components.addGap(ctx, rawRight, 4);
        rawChevron = M3Components.iconView(ctx, R.drawable.ic_chevron_down, 20, M3Tokens.PRIMARY);
        rawRight.addView(rawChevron);
        rawHeader.addView(rawRight);
        rawCard.addView(rawHeader);

        rawDiagView = M3Components.monoBlock(ctx,
                "Awaiting serial telemetry frames.\nLocal SoC thermal zone: " + (localTemp >= 0 ? (localTemp + " °C") : "unavailable"));
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.topMargin = M3Tokens.dp(ctx, 10);
        rawDiagView.setLayoutParams(rlp);
        rawDiagView.setVisibility(View.GONE);
        rawCard.addView(rawDiagView);

        rawHeader.setOnClickListener(v -> toggleRawDrawer());
        root.addView(rawCard);
    }

    private void toggleRawDrawer() {
        rawExpanded = !rawExpanded;
        rawToggleLabel.setText(rawExpanded ? "Hide details" : "Show details");
        float rot = rawExpanded ? 180f : 0f;
        if (M3Tokens.animationsEnabled(ctx)) {
            rawChevron.animate().rotation(rot).setDuration(M3Tokens.DUR_SHORT).start();
        } else {
            rawChevron.setRotation(rot);
        }
        if (rawExpanded) {
            rawDiagView.setVisibility(View.VISIBLE);
            M3Components.animateFadeThrough(ctx, rawDiagView);
        } else {
            rawDiagView.setVisibility(View.GONE);
        }
    }

    public void updateMcuVersion(String version) {
        lastMcuVersion = version != null ? version : "";
    }

    public void updateHealth(OpenFytProtocol.HealthReport h) {
        String pw = h.power < OpenFytProtocol.POWER_STATES.length
                ? OpenFytProtocol.POWER_STATES[h.power] : String.valueOf(h.power);
        String st = h.storage < OpenFytProtocol.STORAGE_NAMES.length
                ? OpenFytProtocol.STORAGE_NAMES[h.storage] : String.valueOf(h.storage);

        powerValue.setText(formatUptime(h.uptimeSeconds));
        boolean healthy = h.faults == 0 && h.badFrames == 0;
        powerChip.update(ctx,
                healthy ? R.drawable.ic_check_circle : R.drawable.ic_warning,
                pw,
                healthy ? M3Tokens.SUCCESS_CONTAINER : M3Tokens.WARNING_CONTAINER,
                healthy ? M3Tokens.ON_SUCCESS_CONTAINER : M3Tokens.ON_WARNING_CONTAINER);
        powerSub.setText(String.format(Locale.US,
                "%d boots · %d faults · Storage %s · Trial %s",
                h.boots, h.faults, st, h.trialSummary()));
    }

    public void updateDiag(OpenFytProtocol.DiagSnapshot d) {
        thermalValue.setText(String.format(Locale.US, "%d °C", d.socTemp));
        fanChip.update(ctx,
                0,
                d.fanOn() ? "Fan ON" : "Fan OFF",
                d.fanOn() ? M3Tokens.TERTIARY_CONTAINER : M3Tokens.SURFACE_CONTAINER_HIGH,
                d.fanOn() ? M3Tokens.ON_TERTIARY_CONTAINER : M3Tokens.ON_SURFACE_VARIANT);
        thermalSub.setText(d.fanOn()
                ? "Active cooling engaged · Closed-loop MCU control"
                : "Passive cooling · Below fan activation threshold");

        supplyValue.setText(String.format(Locale.US, "%d%% Backlight", d.backlight));
        accChip.update(ctx,
                d.acc() ? R.drawable.ic_check_circle : 0,
                d.acc() ? "ACC ON" : "ACC OFF",
                d.acc() ? M3Tokens.SUCCESS_CONTAINER : M3Tokens.SURFACE_CONTAINER_HIGH,
                d.acc() ? M3Tokens.ON_SUCCESS_CONTAINER : M3Tokens.ON_SURFACE_VARIANT);
        supplySub.setText(String.format(Locale.US,
                "Supply %s · Light %d ADC · Reverse %s · ANT %s",
                M3Components.formatSupplyVolts(d.supply), d.light, d.reverse() ? "ON" : "OFF", d.antOn() ? "ON" : "OFF"));

        audioToggle.setRightSelected(!d.unmuted());
        ampToggle.setRightSelected(!d.ampOn());

        if (d.hasCanStats) {
            canValue.setText(String.format(Locale.US, "%d bps", d.baud));
            boolean ok = d.busErrors == 0 && d.canDamaged == 0;
            canChip.update(ctx,
                    ok ? R.drawable.ic_check_circle : R.drawable.ic_warning,
                    ok ? "0 errors" : (d.busErrors + " err"),
                    ok ? M3Tokens.SUCCESS_CONTAINER : M3Tokens.WARNING_CONTAINER,
                    ok ? M3Tokens.ON_SUCCESS_CONTAINER : M3Tokens.ON_WARNING_CONTAINER);
            if (d.hasCanTotals) {
                canSub.setText(String.format(Locale.US,
                        "RX %.1f KB · TX %.1f KB · TX pin %s",
                        d.canRx / 1024f, d.canSent / 1024f, d.canTxPin ? "ON" : "OFF"));
            } else {
                canSub.setText(String.format(Locale.US,
                        "RX %d B · TX %d B · UART2 errors %d",
                        d.busRxBytes, d.busTxBytes, d.busErrors));
            }
        } else {
            canValue.setText(String.format(Locale.US, "%d err", d.busErrors));
            canSub.setText("UART2 bus counters active");
        }

        StringBuilder raw = new StringBuilder();
        if (!lastMcuVersion.isEmpty()) {
            raw.append("MCU Version: ").append(lastMcuVersion).append('\n');
        }
        raw.append(String.format(Locale.US,
                "Supply ADC: %d | Light ADC: %d | Panel: %d, %d | Knob: %d\n"
                + "Steering ADC: %d, %d, %d, %d, %d, %d\n"
                + "GPIO: ACC=%s REV=%s FAN=%s UNMUTE=%s AMP=%s ANT=%s BL=%d%%\n"
                + "SoC Temp: %d C | UART2 Errors: %d",
                d.supply, d.light, d.panel0, d.panel1, d.knob,
                d.steering[0], d.steering[1], d.steering[2], d.steering[3], d.steering[4], d.steering[5],
                d.acc() ? "ON" : "OFF", d.reverse() ? "ON" : "OFF", d.fanOn() ? "ON" : "OFF",
                d.unmuted() ? "ON" : "MUTE", d.ampOn() ? "ON" : "OFF", d.antOn() ? "ON" : "OFF",
                d.backlight, d.socTemp, d.busErrors));
        if (d.hasCanStats) {
            raw.append(String.format(Locale.US,
                    "\nCAN UART2: %d bps | RX %d B | TX %d B | ORE %d FE %d NE %d OVF %d",
                    d.baud, d.busRxBytes, d.busTxBytes, d.busOre, d.busFe, d.busNe, d.busOvf));
        }
        if (d.hasCanTotals) {
            raw.append(String.format(Locale.US,
                    "\nCAN Totals: RX %d B | queued %d B | sent %d B | drop RX %d TX %d | damaged %d | TX pin %s",
                    d.canRx, d.canQueued, d.canSent, d.canRxDropped, d.canTxDropped, d.canDamaged,
                    d.canTxPin ? "ON" : "OFF"));
        }
        rawDiagView.setText(raw.toString());
    }

    private LinearLayout rowBetween() {
        LinearLayout row = new LinearLayout(ctx) {
            @Override
            public void addView(View child) {
                if (getChildCount() == 0) {
                    child.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                }
                super.addView(child);
            }
        };
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        return row;
    }

    private static String formatUptime(long seconds) {
        long h = seconds / 3600;
        long m = (seconds % 3600) / 60;
        long s = seconds % 60;
        if (h > 0) return String.format(Locale.US, "%dh %02dm", h, m);
        if (m > 0) return String.format(Locale.US, "%dm %02ds", m, s);
        return String.format(Locale.US, "%ds", s);
    }
}
