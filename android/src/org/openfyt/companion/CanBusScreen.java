package org.openfyt.companion;

import android.app.AlertDialog;
import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.Locale;

/**
 * Material 3 CAN Bus Diagnostics, Configuration & Live Sniffer screen (0xF2 / 0xF5).
 * Displays automated root-cause bus diagnosis, active protocol/baud/HWM telemetry,
 * CAN profile/UART-mode/Auto-ACK configuration, passive auto-baud probe, live decoded
 * tap monitor (F5 01), and a bench frame injector (F5 02).
 */
public final class CanBusScreen {
    public interface Actions {
        void onRefreshCan();
        void onApplyCanConfig(int profile, int uartMode, int autoAckMs, int flags, int silentS, int stuckKeyDs);
        void onSetTapMask(int mask);
        void onInjectFrame(boolean tx, byte[] data);
        void onAutoBaud(boolean start);
        void onLoopbackTest();
        void onSetCanFilter(int slot, int type, int action, int intervalDs);
        void onSetCanRule(int slot, int profile, int type, int offset, int mask, int match, int target, int arg, int flags);
        void onSendVehicleState(int flags, int speedKmh, int illumPct);
        void onDrivingBridgeChanged(boolean enabled, boolean gpsFallback, int thresholdKmh);
        void onClearCanCounters();
        void onResetCanConfig();
        void onCopyCanLog(String text);
    }

    public final LinearLayout root;
    private final Context ctx;
    private final Actions actions;

    private final M3Components.StatusChip healthChip;
    private final TextView diagBanner, summaryView, statsView, autoBaudView, filtersView, rulesView, autoBridgeStatus;
    private final M3Components.SliderRow sProfile, sUartMode, sAutoAck, sSilentS, sStuckKeyDs;
    private final M3Components.SwitchRow swPa14Low, swAutoBaud, swLivenessReinit, swPdcBeep, swWakeExti, swStuckKey;
    private final M3Components.SwitchRow swAutoBridge, swGpsFallback;
    private final M3Components.SliderRow sMovingThresh;
    private final M3Components.SwitchRow swVehNight, swVehRev, swVehBrake, swVehDoor, swVehMoving;
    private final M3Components.SliderRow sVehSpeed, sVehIllum;
    private boolean bindingBridge;
    private final View applyBtn;
    private final M3Components.SegmentedToggle tapToggle;
    private final EditText injectInput, filterInput, ruleInput;
    private final TextView snifferView;
    private final Deque<String> tapLines = new ArrayDeque<>();
    private final Deque<OpenFytProtocol.CanTapFrame> tapFrames = new ArrayDeque<>();
    private int lastRxTsMs = -1;
    private boolean paused = false;

    private OpenFytProtocol.DiagSnapshot lastDiag;
    private OpenFytProtocol.CanStatus lastCan;
    private OpenFytProtocol.CanConfigHeader lastCanCfg;

    public CanBusScreen(Context ctx, Actions actions) {
        this.ctx = ctx;
        this.actions = actions;
        root = new LinearLayout(ctx);
        root.setOrientation(LinearLayout.VERTICAL);

        // --- Card 1: Live CAN Health & Automated Root-Cause Diagnosis ---
        LinearLayout topCard = M3Components.tonalCard(ctx, M3Tokens.SURFACE_CONTAINER, M3Tokens.R_LG, 16);
        LinearLayout head = new LinearLayout(ctx);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = M3Components.text(ctx, "CAN-Box Health & Auto-Diagnosis", M3Tokens.TYPE_TITLE_MD, M3Tokens.ON_SURFACE, true);
        title.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        head.addView(title);
        healthChip = new M3Components.StatusChip(ctx, R.drawable.ic_check_circle, "Awaiting F5 00",
                M3Tokens.SURFACE_CONTAINER_HIGH, M3Tokens.ON_SURFACE_VARIANT);
        head.addView(healthChip.root);
        topCard.addView(head);
        M3Components.addGap(ctx, topCard, 10);

        diagBanner = M3Components.tabularText(ctx,
                "Connect USB-UART and tap Refresh CAN to inspect USART2 protocol, baud, HWM, and errors.",
                M3Tokens.TYPE_BODY_MD, M3Tokens.ON_SURFACE_VARIANT, false);
        diagBanner.setBackground(M3Components.roundedShape(ctx, M3Tokens.SURFACE_CONTAINER_HIGH, M3Tokens.R_MD, 0, 0));
        diagBanner.setPadding(M3Tokens.dp(ctx, 14), M3Tokens.dp(ctx, 10), M3Tokens.dp(ctx, 14), M3Tokens.dp(ctx, 10));
        topCard.addView(diagBanner);
        M3Components.addGap(ctx, topCard, 10);

        summaryView = M3Components.tabularText(ctx, "Protocol: — · HW Baud: — · Profile: — · TX Pin: —",
                M3Tokens.TYPE_BODY_MD, M3Tokens.ON_SURFACE, true);
        topCard.addView(summaryView);
        M3Components.addGap(ctx, topCard, 4);
        statsView = M3Components.monoBlock(ctx, "Frames: — | Auto-ACKs: — | Drops: — | HWM: —");
        topCard.addView(statsView);
        M3Components.addGap(ctx, topCard, 12);

        LinearLayout actionRow = new LinearLayout(ctx);
        actionRow.setOrientation(LinearLayout.HORIZONTAL);
        actionRow.addView(M3Components.filledButton(ctx, "Refresh CAN", R.drawable.ic_refresh, v -> actions.onRefreshCan()));
        M3Components.addGap(ctx, actionRow, 8);
        actionRow.addView(M3Components.tonalButton(ctx, "Auto-Baud Scan", 0, v -> actions.onAutoBaud(true)));
        M3Components.addGap(ctx, actionRow, 8);
        actionRow.addView(M3Components.outlinedButton(ctx, "Stop Scan", 0, v -> actions.onAutoBaud(false)));
        M3Components.addGap(ctx, actionRow, 8);
        actionRow.addView(M3Components.outlinedButton(ctx, "Loopback Test", 0, v -> actions.onLoopbackTest()));
        M3Components.addGap(ctx, actionRow, 8);
        actionRow.addView(M3Components.outlinedDangerButton(ctx, "Clear Counters", 0, v -> actions.onClearCanCounters()));
        android.widget.HorizontalScrollView actionScroll = new android.widget.HorizontalScrollView(ctx);
        actionScroll.setHorizontalScrollBarEnabled(false);
        actionScroll.addView(actionRow);
        topCard.addView(actionScroll);
        M3Components.addGap(ctx, topCard, 6);
        autoBaudView = M3Components.tabularText(ctx, "Auto-Baud: Idle", M3Tokens.TYPE_LABEL_MD, M3Tokens.ON_SURFACE_VARIANT, false);
        topCard.addView(autoBaudView);
        root.addView(topCard);

        M3Components.addGap(ctx, root, 12);

        // --- Card 2: CAN-Box Profile, UART Framing & Auto-ACK Configuration (F5 04) ---
        LinearLayout cfgCard = M3Components.tonalCard(ctx, M3Tokens.SURFACE_CONTAINER_LOW, M3Tokens.R_LG, 16);
        cfgCard.addView(M3Components.text(ctx, "CAN-Box Profile, Framing & Resilience (0xF5 04)", M3Tokens.TYPE_TITLE_MD, M3Tokens.ON_SURFACE, true));
        M3Components.addGap(ctx, cfgCard, 10);

        sProfile = new M3Components.SliderRow(ctx, "Framing Profile",
                "Select CAN-box wire format (0 = Auto/stock-compatible)",
                0, 12, 1, 0,
                v -> v < OpenFytProtocol.CAN_PROFILES.length ? OpenFytProtocol.CAN_PROFILES[v] : String.valueOf(v),
                v -> {});
        cfgCard.addView(sProfile.root);
        M3Components.addGap(ctx, cfgCard, 8);

        sUartMode = new M3Components.SliderRow(ctx, "USART2 Framing Mode",
                "Default 8N1; 8E1/8O1/8N2 for specialty vehicle adapters",
                0, 3, 1, 0,
                v -> v < OpenFytProtocol.CAN_UART_MODES.length ? OpenFytProtocol.CAN_UART_MODES[v] : String.valueOf(v),
                v -> {});
        cfgCard.addView(sUartMode.root);
        M3Components.addGap(ctx, cfgCard, 8);

        sAutoAck = new M3Components.SliderRow(ctx, "MCU Auto-ACK (0xFF)",
                "0 = Off (stock), 1 = Immediate + dedup host FF, 2..200 ms = Fallback ACK delay",
                0, 200, 1, 0,
                v -> v == 0 ? "Off" : v == 1 ? "Immediate (<1 ms)" : ("Fallback " + v + " ms"),
                v -> {});
        cfgCard.addView(sAutoAck.root);
        M3Components.addGap(ctx, cfgCard, 8);

        sSilentS = new M3Components.SliderRow(ctx, "Liveness Watchdog Timeout",
                "Log EVT_BUS_LOST if active CAN-box goes silent while ACC is on (0 = off)",
                0, 120, 5, 0,
                v -> v == 0 ? "Off" : (v + " s"),
                v -> {});
        cfgCard.addView(sSilentS.root);
        M3Components.addGap(ctx, cfgCard, 8);

        sStuckKeyDs = new M3Components.SliderRow(ctx, "Stuck CAN SWC Key Timeout",
                "Auto-release held CAN SWC key after this duration when guard is enabled (0 = 5.0 s default)",
                0, 100, 5, 0,
                v -> v == 0 ? "Default (5.0 s)" : String.format(Locale.US, "%.1f s", v / 10f),
                v -> {});
        cfgCard.addView(sStuckKeyDs.root);
        M3Components.addGap(ctx, cfgCard, 8);

        swAutoBaud = new M3Components.SwitchRow(ctx, "Auto-Baud on Framing Mismatch",
                "Automatically start passive auto-baud probe (F5 08) when framing errors occur with 0 valid frames", false, c -> {});
        cfgCard.addView(swAutoBaud.root);
        M3Components.addGap(ctx, cfgCard, 8);

        swLivenessReinit = new M3Components.SwitchRow(ctx, "Send Raise Re-Init on Silence",
                "Transmit 2E 81 01 01 7C once if liveness watchdog trips", false, c -> {});
        cfgCard.addView(swLivenessReinit.root);
        M3Components.addGap(ctx, cfgCard, 8);

        swStuckKey = new M3Components.SwitchRow(ctx, "Stuck CAN SWC Key Guard",
                "Auto-release held CAN SWC macro key if release frame is lost", false, c -> {});
        cfgCard.addView(swStuckKey.root);
        M3Components.addGap(ctx, cfgCard, 8);

        swPdcBeep = new M3Components.SwitchRow(ctx, "Cold-Boot Parking Sensor (PDC) Buzzer",
                "Pulse PA12 buzzer from CAN radar rule before Android boots", false, c -> {});
        cfgCard.addView(swPdcBeep.root);
        M3Components.addGap(ctx, cfgCard, 8);

        swWakeExti = new M3Components.SwitchRow(ctx, "Wake on CAN Activity (PA15 EXTI15)",
                "Allow valid CAN-box RX edge bursts to wake the MCU from sleep (pairs with F6 wake-loop guard)", false, c -> {});
        cfgCard.addView(swWakeExti.root);
        M3Components.addGap(ctx, cfgCard, 8);

        swPa14Low = new M3Components.SwitchRow(ctx, "Drive PA14 Low in Deep Sleep",
                "Off (default) floats PA14 Hi-Z to prevent UART BREAK on B+-powered CAN-boxes", false, c -> {});
        cfgCard.addView(swPa14Low.root);
        M3Components.addGap(ctx, cfgCard, 12);

        LinearLayout cfgBtns = new LinearLayout(ctx);
        cfgBtns.setOrientation(LinearLayout.HORIZONTAL);
        applyBtn = M3Components.filledButton(ctx, "Apply CAN Config", R.drawable.ic_check_circle, v -> applyConfig());
        applyBtn.setEnabled(false);
        applyBtn.setAlpha(0.45f);
        cfgBtns.addView(applyBtn);
        M3Components.addGap(ctx, cfgBtns, 8);
        cfgBtns.addView(M3Components.outlinedDangerButton(ctx, "Reset CAN Defaults", 0, v -> confirmReset()));
        cfgCard.addView(cfgBtns);
        root.addView(cfgCard);

        M3Components.addGap(ctx, root, 12);

        // --- Card 3: Live CAN Sniffer (F5 01) & Bench Injector (F5 02) ---
        LinearLayout sniffCard = M3Components.outlinedCard(ctx, M3Tokens.SURFACE_CONTAINER_LOW, M3Tokens.R_LG, 16);
        sniffCard.addView(M3Components.text(ctx, "Live CAN Tap Sniffer & Bench Injector (0xF5 01 / 02)", M3Tokens.TYPE_TITLE_MD, M3Tokens.ON_SURFACE, true));
        M3Components.addGap(ctx, sniffCard, 8);

        tapToggle = new M3Components.SegmentedToggle(ctx, "Tap OFF", "Tap RX+TX", false, on -> actions.onSetTapMask(on ? 3 : 0));
        sniffCard.addView(tapToggle.root);
        M3Components.addGap(ctx, sniffCard, 10);

        snifferView = M3Components.monoBlock(ctx, "Enable Tap RX+TX to stream decoded CAN-box frames (0xF5 01)...");
        sniffCard.addView(snifferView);
        M3Components.addGap(ctx, sniffCard, 10);

        LinearLayout sniffBtns = new LinearLayout(ctx);
        sniffBtns.setOrientation(LinearLayout.HORIZONTAL);
        sniffBtns.addView(M3Components.outlinedButton(ctx, "Pause / Resume", 0, v -> paused = !paused));
        M3Components.addGap(ctx, sniffBtns, 8);
        sniffBtns.addView(M3Components.outlinedButton(ctx, "Clear Log", 0, v -> {
            tapLines.clear();
            tapFrames.clear();
            lastRxTsMs = -1;
            snifferView.setText("Sniffer log cleared.");
        }));
        M3Components.addGap(ctx, sniffBtns, 8);
        sniffBtns.addView(M3Components.outlinedButton(ctx, "JSONL", 0, v -> actions.onCopyCanLog(UsbCanBridge.exportJsonl(new ArrayList<>(tapFrames)))));
        M3Components.addGap(ctx, sniffBtns, 6);
        sniffBtns.addView(M3Components.outlinedButton(ctx, "CSV", 0, v -> actions.onCopyCanLog(UsbCanBridge.exportCsv(new ArrayList<>(tapFrames)))));
        M3Components.addGap(ctx, sniffBtns, 6);
        sniffBtns.addView(M3Components.outlinedButton(ctx, "Candump", 0, v -> {
            try {
                actions.onCopyCanLog(UsbCanBridge.exportCandump(new ArrayList<>(tapFrames)));
            } catch (IllegalArgumentException e) {
                android.widget.Toast.makeText(ctx, e.getMessage(), android.widget.Toast.LENGTH_LONG).show();
            }
        }));
        sniffCard.addView(sniffBtns);
        M3Components.addGap(ctx, sniffCard, 12);

        injectInput = new EditText(ctx);
        injectInput.setHint("Hex frame (e.g. 2E 20 02 01 01 DB)");
        injectInput.setTextColor(M3Tokens.ON_SURFACE);
        injectInput.setHintTextColor(M3Tokens.ON_SURFACE_VARIANT);
        injectInput.setBackground(M3Components.roundedShape(ctx, M3Tokens.SURFACE_CONTAINER_HIGH, M3Tokens.R_MD, M3Tokens.OUTLINE_VARIANT, 1));
        injectInput.setPadding(M3Tokens.dp(ctx, 12), M3Tokens.dp(ctx, 10), M3Tokens.dp(ctx, 12), M3Tokens.dp(ctx, 10));
        sniffCard.addView(injectInput);
        M3Components.addGap(ctx, sniffCard, 8);

        LinearLayout injBtns = new LinearLayout(ctx);
        injBtns.setOrientation(LinearLayout.HORIZONTAL);
        injBtns.addView(M3Components.tonalButton(ctx, "Inject RX -> Android", 0, v -> emitInject(false)));
        M3Components.addGap(ctx, injBtns, 8);
        injBtns.addView(M3Components.outlinedButton(ctx, "Inject TX -> CAN-Box", 0, v -> emitInject(true)));
        sniffCard.addView(injBtns);
        root.addView(sniffCard);

        M3Components.addGap(ctx, root, 12);

        // --- Card 4: Traffic-Shaping Filters (F5 05) & MCU Signal Rules (F5 06) ---
        LinearLayout ruleCard = M3Components.outlinedCard(ctx, M3Tokens.SURFACE_CONTAINER_LOW, M3Tokens.R_LG, 16);
        ruleCard.addView(M3Components.text(ctx, "Traffic Filters & MCU Signal Rules (0xF5 03 / 05 / 06)", M3Tokens.TYPE_TITLE_MD, M3Tokens.ON_SURFACE, true));
        M3Components.addGap(ctx, ruleCard, 8);

        filtersView = M3Components.monoBlock(ctx, "Filters (F5 03 02): tap Refresh CAN to load 8 slots.");
        ruleCard.addView(filtersView);
        M3Components.addGap(ctx, ruleCard, 8);

        filterInput = new EditText(ctx);
        filterInput.setHint("Filter: slot,typeHex,action(0-3),ivDs  (e.g. 0,24,2,10)");
        filterInput.setTextColor(M3Tokens.ON_SURFACE);
        filterInput.setHintTextColor(M3Tokens.ON_SURFACE_VARIANT);
        filterInput.setBackground(M3Components.roundedShape(ctx, M3Tokens.SURFACE_CONTAINER_HIGH, M3Tokens.R_MD, M3Tokens.OUTLINE_VARIANT, 1));
        filterInput.setPadding(M3Tokens.dp(ctx, 12), M3Tokens.dp(ctx, 10), M3Tokens.dp(ctx, 12), M3Tokens.dp(ctx, 10));
        ruleCard.addView(filterInput);
        M3Components.addGap(ctx, ruleCard, 6);
        ruleCard.addView(M3Components.tonalButton(ctx, "Apply Filter Slot (F5 05)", 0, v -> emitFilter()));
        M3Components.addGap(ctx, ruleCard, 12);

        rulesView = M3Components.monoBlock(ctx, "Signal Rules (F5 03 01): tap Refresh CAN to load 6 slots.");
        ruleCard.addView(rulesView);
        M3Components.addGap(ctx, ruleCard, 8);

        ruleInput = new EditText(ctx);
        ruleInput.setHint("Rule: slot,prof,typeHex,off,maskHex,matchHex,target,arg,flags");
        ruleInput.setTextColor(M3Tokens.ON_SURFACE);
        ruleInput.setHintTextColor(M3Tokens.ON_SURFACE_VARIANT);
        ruleInput.setBackground(M3Components.roundedShape(ctx, M3Tokens.SURFACE_CONTAINER_HIGH, M3Tokens.R_MD, M3Tokens.OUTLINE_VARIANT, 1));
        ruleInput.setPadding(M3Tokens.dp(ctx, 12), M3Tokens.dp(ctx, 10), M3Tokens.dp(ctx, 12), M3Tokens.dp(ctx, 10));
        ruleCard.addView(ruleInput);
        M3Components.addGap(ctx, ruleCard, 6);
        ruleCard.addView(M3Components.tonalButton(ctx, "Apply Signal Rule (F5 06)", 0, v -> emitRule()));
        root.addView(ruleCard);

        M3Components.addGap(ctx, root, 12);

        // --- Card 5: Host Vehicle State Bridge (F1 06 · Auto + Manual / Bench) ---
        LinearLayout vehCard = M3Components.outlinedCard(ctx, M3Tokens.SURFACE_CONTAINER_LOW, M3Tokens.R_LG, 16);
        vehCard.addView(M3Components.text(ctx, "Host Vehicle State Bridge (0xF1 06)", M3Tokens.TYPE_TITLE_MD, M3Tokens.ON_SURFACE, true));
        M3Components.addGap(ctx, vehCard, 4);
        vehCard.addView(M3Components.text(ctx,
                "Auto mode feeds com.syu.ms CAN signals (with opt-in GPS speed fallback) every 2 s. Off by default for bench safety.",
                M3Tokens.TYPE_BODY_MD, M3Tokens.ON_SURFACE_VARIANT, false));
        M3Components.addGap(ctx, vehCard, 8);

        autoBridgeStatus = M3Components.monoBlock(ctx, "Auto bridge: OFF (manual/bench only)");
        vehCard.addView(autoBridgeStatus);
        M3Components.addGap(ctx, vehCard, 8);

        swAutoBridge = new M3Components.SwitchRow(ctx, "Auto Driving-State Bridge (FYT CAN)",
                "Automatically sends F1 06 when com.syu.ms CAN or GPS reports vehicle state", false, c -> emitBridgeConfig());
        vehCard.addView(swAutoBridge.root);
        M3Components.addGap(ctx, vehCard, 6);
        swGpsFallback = new M3Components.SwitchRow(ctx, "Opt-in Android GPS Speed Fallback",
                "Uses LocationManager speed if FYT CAN speed is absent (requests location permission)", false, c -> emitBridgeConfig());
        vehCard.addView(swGpsFallback.root);
        M3Components.addGap(ctx, vehCard, 6);
        sMovingThresh = new M3Components.SliderRow(ctx, "Moving Threshold",
                "Speed at or above which bit 4 (Vehicle Moving) is asserted", 1, 30, 1, 3,
                v -> v + " km/h", v -> emitBridgeConfig());
        vehCard.addView(sMovingThresh.root);
        M3Components.addGap(ctx, vehCard, 12);
        vehCard.addView(M3Components.hairlineDivider(ctx));
        M3Components.addGap(ctx, vehCard, 10);
        vehCard.addView(M3Components.text(ctx, "Manual / Bench Injection (single 5 s lease)", M3Tokens.TYPE_TITLE_SM, M3Tokens.ON_SURFACE, true));
        M3Components.addGap(ctx, vehCard, 6);

        swVehNight = new M3Components.SwitchRow(ctx, "Night / Illumination (bit 0)", "OR with physical illumination input", false, c -> {});
        vehCard.addView(swVehNight.root);
        M3Components.addGap(ctx, vehCard, 6);
        swVehRev = new M3Components.SwitchRow(ctx, "Reverse (bit 1)", "OR with physical reverse input", false, c -> {});
        vehCard.addView(swVehRev.root);
        M3Components.addGap(ctx, vehCard, 6);
        swVehBrake = new M3Components.SwitchRow(ctx, "Handbrake Parked (bit 2)", "Fail-closed AND with physical handbrake wire", false, c -> {});
        vehCard.addView(swVehBrake.root);
        M3Components.addGap(ctx, vehCard, 6);
        swVehDoor = new M3Components.SwitchRow(ctx, "Driver Door Open (bit 3)", "Accelerates RAP countdown after ignition off", false, c -> {});
        vehCard.addView(swVehDoor.root);
        M3Components.addGap(ctx, vehCard, 6);
        swVehMoving = new M3Components.SwitchRow(ctx, "Vehicle Moving (bit 4)", "Advisory interlock blocking bootloader, inject, and calibration", false, c -> {});
        vehCard.addView(swVehMoving.root);
        M3Components.addGap(ctx, vehCard, 8);
        sVehSpeed = new M3Components.SliderRow(ctx, "Speed (km/h)", "Non-zero speed also activates moving interlock",
                0, 250, 5, 0, v -> v + " km/h", v -> {});
        vehCard.addView(sVehSpeed.root);
        M3Components.addGap(ctx, vehCard, 8);
        sVehIllum = new M3Components.SliderRow(ctx, "Illumination Level", "Reported dashboard illumination percentage",
                0, 100, 5, 0, v -> v + "%", v -> {});
        vehCard.addView(sVehIllum.root);
        M3Components.addGap(ctx, vehCard, 10);
        vehCard.addView(M3Components.tonalButton(ctx, "Send Vehicle State (F1 06)", 0, v -> emitVehicleState()));
        root.addView(vehCard);
    }

    private void emitBridgeConfig() {
        if (bindingBridge) return;
        actions.onDrivingBridgeChanged(swAutoBridge.isChecked(), swGpsFallback.isChecked(), sMovingThresh.getValue());
    }

    public void restoreDrivingBridge(boolean enabled, boolean gpsFallback, int thresholdKmh) {
        bindingBridge = true;
        try {
            swAutoBridge.setCheckedQuiet(enabled);
            swGpsFallback.setCheckedQuiet(gpsFallback);
            sMovingThresh.setValue(Math.max(1, Math.min(30, thresholdKmh)), false);
        } finally {
            bindingBridge = false;
        }
    }

    public void updateDrivingBridgeStatus(String status) {
        autoBridgeStatus.setText(status);
    }

    private void emitVehicleState() {
        int flags = (swVehNight.isChecked() ? 1 : 0)
                | (swVehRev.isChecked() ? 2 : 0)
                | (swVehBrake.isChecked() ? 4 : 0)
                | (swVehDoor.isChecked() ? 8 : 0)
                | (swVehMoving.isChecked() ? 16 : 0);
        actions.onSendVehicleState(flags, sVehSpeed.getValue(), sVehIllum.getValue());
    }

    private void emitFilter() {
        String[] p = filterInput.getText().toString().trim().split("[,\\s]+");
        if (p.length < 3) return;
        try {
            int slot = Integer.parseInt(p[0]);
            int type = Integer.parseInt(p[1], 16);
            int action = Integer.parseInt(p[2]);
            int iv = p.length >= 4 ? Integer.parseInt(p[3]) : 10;
            actions.onSetCanFilter(slot, type, action, iv);
        } catch (NumberFormatException ignored) {}
    }

    private void emitRule() {
        String[] p = ruleInput.getText().toString().trim().split("[,\\s]+");
        if (p.length < 7) return;
        try {
            int slot = Integer.parseInt(p[0]);
            int prof = Integer.parseInt(p[1]);
            int type = Integer.parseInt(p[2], 16);
            int off = Integer.parseInt(p[3]);
            int mask = Integer.parseInt(p[4], 16);
            int match = Integer.parseInt(p[5], 16);
            int target = Integer.parseInt(p[6]);
            int arg = p.length >= 8 ? Integer.parseInt(p[7]) : 0;
            int flags = p.length >= 9 ? Integer.parseInt(p[8]) : 0;
            actions.onSetCanRule(slot, prof, type, off, mask, match, target, arg, flags);
        } catch (NumberFormatException ignored) {}
    }

    private void applyConfig() {
        if (lastCanCfg == null) return;
        int preserved = lastCanCfg.flags & ~63;
        int flags = preserved
                | (swPa14Low.isChecked() ? 1 : 0)
                | (swAutoBaud.isChecked() ? 2 : 0)
                | (swLivenessReinit.isChecked() ? 4 : 0)
                | (swPdcBeep.isChecked() ? 8 : 0)
                | (swWakeExti.isChecked() ? 16 : 0)
                | (swStuckKey.isChecked() ? 32 : 0);
        actions.onApplyCanConfig(sProfile.getValue(), sUartMode.getValue(), sAutoAck.getValue(),
                flags, sSilentS.getValue(), sStuckKeyDs.getValue());
    }

    private void emitInject(boolean tx) {
        String raw = injectInput.getText().toString().replaceAll("[^0-9A-Fa-f]", "");
        if (raw.isEmpty() || (raw.length() & 1) != 0 || raw.length() > 580) return;
        byte[] data = new byte[raw.length() / 2];
        for (int i = 0; i < data.length; i++) {
            data[i] = (byte) Integer.parseInt(raw.substring(2 * i, 2 * i + 2), 16);
        }
        actions.onInjectFrame(tx, data);
    }

    private void confirmReset() {
        new AlertDialog.Builder(ctx)
                .setTitle("Reset CAN Configuration?")
                .setMessage("Restores CAN profile, UART mode, Auto-ACK, rules, and filters to stock defaults.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Reset", (d, w) -> actions.onResetCanConfig())
                .show();
    }

    public void updateDiag(OpenFytProtocol.DiagSnapshot d) {
        lastDiag = d;
        refreshSummary();
    }

    public void setCanSupported(boolean supported) {
        if (!supported) {
            applyBtn.setEnabled(false);
            applyBtn.setAlpha(0.45f);
            diagBanner.setText("0xF5 CAN extensions are disabled in this firmware build (--without can).");
            healthChip.update(ctx, 0, "Disabled", M3Tokens.SURFACE_CONTAINER_HIGH, M3Tokens.ON_SURFACE_VARIANT);
        }
    }

    public void updateCanStatus(OpenFytProtocol.CanStatus s) {
        lastCan = s;
        if (lastCanCfg == null) {
            sProfile.setValue(Math.min(12, s.cfgProfile), false);
            sUartMode.setValue(Math.min(3, s.uartMode), false);
            sAutoAck.setValue(Math.min(200, s.autoAckMs), false);
            swPa14Low.setCheckedQuiet((s.canFlags & 1) != 0);
            swAutoBaud.setCheckedQuiet((s.canFlags & 2) != 0);
            swLivenessReinit.setCheckedQuiet((s.canFlags & 4) != 0);
            swPdcBeep.setCheckedQuiet((s.canFlags & 8) != 0);
            swWakeExti.setCheckedQuiet((s.canFlags & 16) != 0);
            swStuckKey.setCheckedQuiet((s.canFlags & 32) != 0);
        }
        tapToggle.setRightSelected(s.tapActive());
        refreshSummary();
    }

    public void updateCanConfig(OpenFytProtocol.CanConfigHeader h) {
        lastCanCfg = h;
        applyBtn.setEnabled(true);
        applyBtn.setAlpha(1f);
        sProfile.setValue(Math.min(12, h.profile), false);
        sUartMode.setValue(Math.min(3, h.uartMode), false);
        sAutoAck.setValue(Math.min(200, h.autoAckMs), false);
        sSilentS.setValue(Math.min(120, h.silentS), false);
        sStuckKeyDs.setValue(Math.min(100, h.stuckKeyDs), false);
        swPa14Low.setCheckedQuiet((h.flags & 1) != 0);
        swAutoBaud.setCheckedQuiet((h.flags & 2) != 0);
        swLivenessReinit.setCheckedQuiet((h.flags & 4) != 0);
        swPdcBeep.setCheckedQuiet((h.flags & 8) != 0);
        swWakeExti.setCheckedQuiet((h.flags & 16) != 0);
        swStuckKey.setCheckedQuiet((h.flags & 32) != 0);
    }

    public void updateCanFilters(java.util.List<OpenFytProtocol.CanFilterEntry> list) {
        if (list == null || list.isEmpty()) return;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) sb.append('\n');
            sb.append(list.get(i).describe());
        }
        filtersView.setText(sb.toString());
    }

    public void updateCanRules(java.util.List<OpenFytProtocol.CanRuleEntry> list) {
        if (list == null || list.isEmpty()) return;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) sb.append('\n');
            sb.append(list.get(i).describe());
        }
        rulesView.setText(sb.toString());
    }

    public void updateAutoBaud(OpenFytProtocol.CanAutoBaudStatus st) {
        if (st == null) return;
        String prof = st.detProfile < OpenFytProtocol.CAN_PROFILES.length
                ? OpenFytProtocol.CAN_PROFILES[st.detProfile] : String.valueOf(st.detProfile);
        autoBaudView.setText(String.format(Locale.US, "Auto-Baud: %s · %d bps · Profile %s",
                st.stateName(), st.baud, prof));
    }

    public void appendTapFrame(OpenFytProtocol.CanTapFrame f) {
        if (paused) return;
        String ackBadge = "";
        if (!f.tx && f.data.length >= 4) {
            lastRxTsMs = f.tsMs;
        } else if (f.tx && f.data.length == 1 && (f.data[0] & 0xFF) == 0xFF && lastRxTsMs >= 0) {
            int dt = (f.tsMs - lastRxTsMs) & 0xFFFF;
            ackBadge = " [ACK +" + dt + "ms]";
            lastRxTsMs = -1;
        }
        String line = String.format(Locale.US, "%5dms  %s  %s%s",
                f.tsMs, f.tx ? "TX" : "RX", OpenFytProtocol.decodeCanFrame(f.data), ackBadge);
        tapFrames.addLast(f);
        tapLines.addLast(line);
        while (tapLines.size() > 40) tapLines.removeFirst();
        while (tapFrames.size() > 200) tapFrames.removeFirst();
        StringBuilder sb = new StringBuilder();
        for (String s : tapLines) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(s);
        }
        snifferView.setText(sb.toString());
    }

    private void refreshSummary() {
        OpenFytProtocol.DiagSnapshot d = lastDiag;
        OpenFytProtocol.CanStatus s = lastCan;
        if (s != null) {
            String cfgP = s.cfgProfile < OpenFytProtocol.CAN_PROFILES.length ? OpenFytProtocol.CAN_PROFILES[s.cfgProfile] : String.valueOf(s.cfgProfile);
            String detP = s.detProfile < OpenFytProtocol.CAN_PROFILES.length ? OpenFytProtocol.CAN_PROFILES[s.detProfile] : String.valueOf(s.detProfile);
            String um = s.uartMode < OpenFytProtocol.CAN_UART_MODES.length ? OpenFytProtocol.CAN_UART_MODES[s.uartMode] : String.valueOf(s.uartMode);
            String baudExtra = (s.reqBaud > 0 && s.reqBaud != s.hwBaud)
                    ? String.format(Locale.US, " (req %d%s)", s.reqBaud, s.baudHold ? ", hold" : "")
                    : (s.baudHold ? " (hold)" : "");
            summaryView.setText(String.format(Locale.US,
                    "Protocol 0x%02X%02X (opt %d) · HW %d bps%s (%s) · Profile %s (detected: %s)",
                    s.protoHi, s.protoLo, s.canOpt, s.hwBaud, baudExtra, um, cfgP, detP));
            String vehSummary = String.format(Locale.US, "Veh: %s%s%s%s%s",
                    s.vehValid() ? (s.vehMoving() ? "MOVING" : "STATIONARY") : "no-bridge",
                    s.vehReverse() ? " · REV" : "",
                    s.vehNight() ? " · NIGHT" : "",
                    s.vehDoor() ? " · DOOR" : "",
                    s.baudHold ? " · BAUD-HOLD" : "");
            statsView.setText(String.format(Locale.US,
                    "Frames RX %d · TX %d · Auto-ACKs %d | Dedup %d · Filtered %d\n"
                    + "Drops: RX %d B · SWD-window TX %d B | HWM: DMA %d/512 B · TX %d/512 B\n"
                    + "Last RX age: %d ms · Last valid: %d ms · Last frame (%d B): %s\n%s",
                    s.rxFrames, s.txFrames, s.autoAcks, s.dedupDropped, s.filteredDropped,
                    s.rxDroppedBytes, s.txSwdDropped, s.dmaHwm, s.txHwm,
                    s.lastRxAgeMs, s.lastValidAgeMs, s.lastFrameLen,
                    OpenFytProtocol.decodeCanFrame(s.lastFrame), vehSummary));
        }
        // Automated root-cause diagnosis
        boolean noData = (s == null) || (s.rxFrames == 0 && (d == null || d.canRx == 0));
        String diagnosis = noData
                ? "No data received from CAN-box yet. Check ignition/CAN-box power and tap Refresh CAN."
                : "Healthy: no USART2 errors, drops, or baud mismatches detected.";
        boolean warn = false;
        if (s != null && s.baudMismatch()) {
            diagnosis = "BAUD MISMATCH: Framing errors with 0 valid frames. Tap Auto-Baud Scan or re-select CAN-box in Factory Settings.";
            warn = true;
        } else if (d != null && d.busFe > 10) {
            diagnosis = "HIGH FRAMING ERRORS (FE=" + d.busFe + "): Check USART2 baud rate (" + d.baud + " bps) and framing mode.";
            warn = true;
        } else if (d != null && d.busNe > 10) {
            diagnosis = "ELECTRICAL NOISE (NE=" + d.busNe + "): Check CAN-box UART harness shielding and common ground.";
            warn = true;
        } else if (d != null && (d.busOre > 0 || d.busOvf > 0)) {
            diagnosis = "BUFFER OVERRUN (ORE=" + d.busOre + ", OVF=" + d.busOvf + "): Burst traffic exceeded service headroom.";
            warn = true;
        } else if (d != null && d.canRx > 0 && d.canQueued == 0) {
            diagnosis = "ANDROID NOT ANSWERING: RX rising (" + d.canRx + " B) while queued TX is 0. Verify CAN protocol in FYT Factory Settings.";
            warn = true;
        } else if (d != null && !d.canTxPin && d.canQueued > 0) {
            diagnosis = "PA14 TX PIN OFF: Unconfirmed trial image holds PA14 on SWCLK for first 10 s after boot.";
            warn = true;
        } else if (s != null && s.busLost()) {
            diagnosis = "CAN-BOX SILENT: Liveness watchdog tripped while ACC ON. Check CAN-box power/connector.";
            warn = true;
        } else if (d != null && d.canDamaged > 0) {
            diagnosis = "CHECKSUM FILTER DROPPED " + d.canDamaged + " FRAME(S): Verify CAN profile & checksum rule match your CAN-box.";
            warn = true;
        }
        diagBanner.setText(diagnosis);
        if (warn) {
            healthChip.update(ctx, R.drawable.ic_warning, "Attention",
                    M3Tokens.WARNING_CONTAINER, M3Tokens.ON_WARNING_CONTAINER);
        } else if (noData) {
            healthChip.update(ctx, R.drawable.ic_check_circle, "No Data",
                    M3Tokens.SURFACE_CONTAINER_HIGH, M3Tokens.ON_SURFACE_VARIANT);
        } else {
            healthChip.update(ctx, R.drawable.ic_check_circle, "Healthy",
                    M3Tokens.SUCCESS_CONTAINER, M3Tokens.ON_SUCCESS_CONTAINER);
        }
    }
}
