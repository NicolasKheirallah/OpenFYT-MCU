package org.openfyt.companion;

import android.content.Context;
import android.graphics.Color;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * Material 3 Dashboard screen for OpenFYT Companion.
 * Displays a glanceable 2x2 automotive telemetry grid, stateful Material 3 Segmented
 * Audio/Amplifier controls, live auto-poll & background
 * SoC thermal feed switches, and an animated collapsible raw diagnostics panel.
 */
public final class DashboardScreen {
    public interface Actions {
        void onToggleAutoPoll(boolean enabled);
        void onToggleBenchKeepAlive(boolean enabled);
        void onToggleTempFeed(boolean enabled);
        void onToggleLogcatTap(boolean enabled);
        void onAudioMuteChanged(boolean muted);
        void onLegacyMuteToggle();
        void onAmpChanged(boolean on);
        void onAntennaChanged(boolean on);
        void onFanChanged(boolean on);
        void onKeyBeepChanged(boolean enabled);
        void onCopyDiagnostics(String report);
    }

    public final LinearLayout root;

    /** Shows switches as they were left; the caller restarts what they stand for. */
    public void restoreSwitches(boolean autoPoll, boolean keepAlive) {
        autoPollSwitch.setCheckedQuiet(autoPoll);
        benchKeepAliveSwitch.setCheckedQuiet(keepAlive);
    }

    public void restoreSwitches(boolean autoPoll, boolean keepAlive, boolean logcatTap) {
        restoreSwitches(autoPoll, keepAlive);
        logcatTapSwitch.setCheckedQuiet(logcatTap);
    }

    public void stopSwitches() {
        restoreSwitches(false, false);
        setTempFeedChecked(false);
    }
    private final Context ctx;

    final TextView intelligent, motionReadout;
    // Tile 1: Power & Uptime
    private final TextView powerValue, powerSub;
    private final M3Components.StatusChip powerChip;

    // Tile 2: Thermal & Fan
    private final TextView thermalValue, thermalSub;
    private final M3Components.StatusChip fanChip;
    private final M3Components.SwitchRow autoPollSwitch;
    private final M3Components.SwitchRow benchKeepAliveSwitch;
    private final M3Components.SegmentedToggle keyBeepSwitch;
    private final LinearLayout legacyMute;
    private final TextView ampStateView;
    private boolean audioBusy;
    private final M3Components.SwitchRow tempFeedSwitch;
    private final M3Components.SwitchRow logcatTapSwitch;

    // Tile 3: Supply & Display
    private final TextView supplyValue, supplySub;
    private final M3Components.StatusChip accChip;

    // Tile 4: CAN & UART2 Bus
    private final TextView canValue, canSub;
    private final M3Components.StatusChip canChip;

    // Stateful Audio & Display Controls
    private final M3Components.SegmentedToggle audioToggle;
    private final TextView muteReasonView;
    private final M3Components.SegmentedToggle ampToggle;
    private final M3Components.SegmentedToggle antToggle;
    private final M3Components.SegmentedToggle fanToggle;

    // Collapsible Raw Diagnostics with animated vector chevron
    private final ImageView rawChevron;
    private final TextView rawToggleLabel;
    private final TextView rawDiagView;
    private boolean rawExpanded = false;

    private String lastMcuVersion = "";
    private String lastFytStatus = "";
    private String lastSerialStatus = "";
    private final String platformSummary = FytServiceClient.readPlatformSummary();
    private final int localTempC;
    private String lastFanModeLabel = null;
    private OpenFytProtocol.HealthReport lastHealth;
    private OpenFytProtocol.DiagSnapshot lastDiag;
    private OpenFytProtocol.CanStatus lastCan;
    private final Map<Integer, String> mainSignals = new TreeMap<>();

    public DashboardScreen(Context ctx, Actions actions) {
        this.ctx = ctx;
        root = new LinearLayout(ctx);
        root.setOrientation(LinearLayout.VERTICAL);

        motionReadout = M3Components.tabularText(ctx, "", M3Tokens.TYPE_BODY_MD, M3Tokens.PRIMARY, true);
        motionReadout.setMinimumHeight(M3Tokens.dp(ctx, 48));
        motionReadout.setGravity(Gravity.CENTER_VERTICAL);
        motionReadout.setVisibility(View.GONE);
        root.addView(motionReadout);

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
        powerSub = M3Components.tabularText(ctx, "Tap Refresh for live MCU health", M3Tokens.TYPE_BODY_MD, M3Tokens.ON_SURFACE_VARIANT, false);
        powerCard.addView(powerSub);
        intelligent = M3Components.text(ctx, "Power  ›", 16, M3Tokens.PRIMARY, true);
        intelligent.setMinimumHeight(M3Tokens.dp(ctx, 52));
        intelligent.setGravity(Gravity.CENTER_VERTICAL);
        powerCard.addView(intelligent);
        row1.addView(powerCard);

        // Tile 2: Thermal & Fan
        LinearLayout thermalCard = M3Components.tonalCard(ctx, M3Tokens.SURFACE_CONTAINER, M3Tokens.R_LG, 16);
        thermalCard.setLayoutParams(M3Components.weightParams(1f, M3Tokens.dp(ctx, 12)));
        LinearLayout tHead = rowBetween();
        tHead.addView(M3Components.text(ctx, "Thermal & Fan", M3Tokens.TYPE_TITLE_SM, M3Tokens.ON_SURFACE_VARIANT, true));
        fanChip = new M3Components.StatusChip(ctx, 0, "Fan —", M3Tokens.SURFACE_CONTAINER_HIGH, M3Tokens.ON_SURFACE_VARIANT);
        tHead.addView(fanChip.root);
        thermalCard.addView(tHead);
        localTempC = ThermalReader.readSocTempC();
        int localTemp = localTempC;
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
        sHead.addView(M3Components.text(ctx, "Supply & Inputs", M3Tokens.TYPE_TITLE_SM, M3Tokens.ON_SURFACE_VARIANT, true));
        accChip = new M3Components.StatusChip(ctx, 0, "ACC —", M3Tokens.SURFACE_CONTAINER_HIGH, M3Tokens.ON_SURFACE_VARIANT);
        sHead.addView(accChip.root);
        supplyCard.addView(sHead);
        supplyValue = M3Components.tabularText(ctx, "—", M3Tokens.TYPE_DISPLAY_SM, M3Tokens.ON_SURFACE, true);
        supplyValue.setPadding(0, M3Tokens.dp(ctx, 8), 0, M3Tokens.dp(ctx, 4));
        supplyCard.addView(supplyValue);
        supplySub = M3Components.tabularText(ctx, "Light sensor · Reverse & Antenna", M3Tokens.TYPE_BODY_MD, M3Tokens.ON_SURFACE_VARIANT, false);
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
        canSub = M3Components.tabularText(ctx, "Baud rate · RX/TX totals · serial error & drop counters", M3Tokens.TYPE_BODY_MD, M3Tokens.ON_SURFACE_VARIANT, false);
        canCard.addView(canSub);
        row2.addView(canCard);
        root.addView(row2);

        M3Components.addGap(ctx, root, 14);

        // --- Row 3: Stateful Audio, Display & Thermal Controls ---
        LinearLayout controlCard = M3Components.tonalCard(ctx, M3Tokens.SURFACE_CONTAINER_LOW, M3Tokens.R_LG, 16);
        controlCard.addView(M3Components.text(ctx, "Cabin Audio, Display & Thermal Controls", M3Tokens.TYPE_TITLE_MD, M3Tokens.ON_SURFACE, true));
        M3Components.addGap(ctx, controlCard, 12);

        LinearLayout toggleRow = new LinearLayout(ctx);
        toggleRow.setOrientation(LinearLayout.HORIZONTAL);

        // Speaker Audio Segmented Toggle + Live Mute Reason
        LinearLayout audioCol = new LinearLayout(ctx);
        audioCol.setOrientation(LinearLayout.VERTICAL);
        audioCol.setLayoutParams(M3Components.weightParams(1f, 0));
        audioCol.addView(M3Components.text(ctx, "User mute request", M3Tokens.TYPE_LABEL_MD, M3Tokens.ON_SURFACE_VARIANT, true));
        M3Components.addGap(ctx, audioCol, 6);
        audioToggle = new M3Components.SegmentedToggle(ctx, "Off", "On", false, actions::onAudioMuteChanged);
        audioCol.addView(audioToggle.root);
        legacyMute = M3Components.outlinedButton(ctx, "Toggle user mute", 0, v -> actions.onLegacyMuteToggle());
        audioCol.addView(legacyMute);
        muteReasonView = M3Components.tabularText(ctx, "Mute state: awaiting diagnostics", M3Tokens.TYPE_LABEL_SM, M3Tokens.ON_SURFACE_VARIANT, false);
        muteReasonView.setPadding(M3Tokens.dp(ctx, 4), M3Tokens.dp(ctx, 6), 0, 0);
        audioCol.addView(muteReasonView);
        toggleRow.addView(audioCol);

        // External Amplifier Segmented Toggle
        LinearLayout ampCol = new LinearLayout(ctx);
        ampCol.setOrientation(LinearLayout.VERTICAL);
        ampCol.setLayoutParams(M3Components.weightParams(1f, M3Tokens.dp(ctx, 14)));
        ampCol.addView(M3Components.text(ctx, "External amplifier request", M3Tokens.TYPE_LABEL_MD, M3Tokens.ON_SURFACE_VARIANT, true));
        M3Components.addGap(ctx, ampCol, 6);
        ampToggle = new M3Components.SegmentedToggle(ctx, "AMP ON", "AMP OFF", false, off -> actions.onAmpChanged(!off));
        ampCol.addView(ampToggle.root);
        ampStateView = M3Components.tabularText(ctx, "", M3Tokens.TYPE_LABEL_SM, M3Tokens.ON_SURFACE_VARIANT, false);
        ampStateView.setPadding(M3Tokens.dp(ctx, 4), M3Tokens.dp(ctx, 6), 0, 0);
        ampCol.addView(ampStateView);
        toggleRow.addView(ampCol);

        controlCard.addView(toggleRow);
        M3Components.addGap(ctx, controlCard, 12);

        // Antenna & Manual Fan Segmented Toggles
        LinearLayout auxRow = new LinearLayout(ctx);
        auxRow.setOrientation(LinearLayout.HORIZONTAL);

        LinearLayout antCol = new LinearLayout(ctx);
        antCol.setOrientation(LinearLayout.VERTICAL);
        antCol.setLayoutParams(M3Components.weightParams(1f, 0));
        antCol.addView(M3Components.text(ctx, "Antenna Power (ANT)", M3Tokens.TYPE_LABEL_MD, M3Tokens.ON_SURFACE_VARIANT, true));
        M3Components.addGap(ctx, antCol, 6);
        antToggle = new M3Components.SegmentedToggle(ctx, "ANT ON", "ANT OFF", true, off -> actions.onAntennaChanged(!off));
        antCol.addView(antToggle.root);
        auxRow.addView(antCol);

        LinearLayout fanCol = new LinearLayout(ctx);
        fanCol.setOrientation(LinearLayout.VERTICAL);
        fanCol.setLayoutParams(M3Components.weightParams(1f, M3Tokens.dp(ctx, 14)));
        fanCol.addView(M3Components.text(ctx, "Manual Cooling Fan (0x7C)", M3Tokens.TYPE_LABEL_MD, M3Tokens.ON_SURFACE_VARIANT, true));
        M3Components.addGap(ctx, fanCol, 6);
        fanToggle = new M3Components.SegmentedToggle(ctx, "Fan ON", "Fan OFF", true, off -> actions.onFanChanged(!off));
        fanCol.addView(fanToggle.root);
        auxRow.addView(fanCol);

        controlCard.addView(auxRow);
        M3Components.addGap(ctx, controlCard, 12);

        autoPollSwitch = new M3Components.SwitchRow(
                ctx,
                "Live Telemetry Auto-Poll",
                "Refreshes MCU health and live diagnostics every 2 seconds while open",
                false,
                actions::onToggleAutoPoll);
        controlCard.addView(autoPollSwitch.root);
        M3Components.addGap(ctx, controlCard, 10);

        benchKeepAliveSwitch = new M3Components.SwitchRow(
                ctx,
                "Bench Keep-Alive Heartbeat (01 AA 60)",
                "Session only: sends host heartbeat every 2s over a USB bench adapter to prevent MCU host-timeout restarts on a bench",
                false,
                actions::onToggleBenchKeepAlive);
        controlCard.addView(benchKeepAliveSwitch.root);
        M3Components.addGap(ctx, controlCard, 10);

        controlCard.addView(M3Components.text(ctx, "Panel buzzer · Independent of speaker mute",
                M3Tokens.TYPE_LABEL_MD, M3Tokens.ON_SURFACE_VARIANT, true));
        keyBeepSwitch = new M3Components.SegmentedToggle(ctx, "Buzzer off", "Buzzer on", false, actions::onKeyBeepChanged);
        controlCard.addView(keyBeepSwitch.root);
        M3Components.addGap(ctx, controlCard, 10);

        tempFeedSwitch = new M3Components.SwitchRow(
                ctx,
                "Automatic SoC Thermal Feed",
                "Runs a background service sending SoC temperature every 5s for closed-loop fan control",
                ThermalFeedService.isRunning(),
                actions::onToggleTempFeed);
        controlCard.addView(tempFeedSwitch.root);
        M3Components.addGap(ctx, controlCard, 10);

        logcatTapSwitch = new M3Components.SwitchRow(
                ctx,
                "Logcat Diag & CAN Tap Lines",
                "Opt-in: mirror decoded F2 diagnostics and F5 01 CAN taps to logcat (extra CPU when enabled)",
                false,
                actions::onToggleLogcatTap);
        controlCard.addView(logcatTapSwitch.root);
        root.addView(controlCard);

        M3Components.addGap(ctx, root, 12);

        // --- Row 4: Collapsible Raw Bench Diagnostics ---
        LinearLayout rawCard = M3Components.outlinedCard(ctx, M3Tokens.SURFACE_CONTAINER_LOW, M3Tokens.R_LG, 14);
        LinearLayout rawHeader = rowBetween();
        rawHeader.setClickable(true);
        rawHeader.setFocusable(true);
        rawHeader.setMinimumHeight(M3Tokens.dp(ctx, 56));
        rawHeader.addView(M3Components.text(ctx, "Raw ADC, GPIO, Health & FYT Diagnostics", M3Tokens.TYPE_TITLE_SM, M3Tokens.ON_SURFACE, true));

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

        LinearLayout copyBtn = M3Components.outlinedButton(ctx, "Copy Diagnostics Report", 0,
                v -> actions.onCopyDiagnostics(rawDiag()));
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.topMargin = M3Tokens.dp(ctx, 10);
        copyBtn.setLayoutParams(clp);
        rawCard.addView(copyBtn);

        rawHeader.setOnClickListener(v -> toggleRawDrawer());
        root.addView(rawCard);
        clearAudio();
    }

    public void audioBusy(boolean busy) {
        audioBusy = busy;
        boolean enabled = !busy && lastDiag != null;
        audioToggle.enable(enabled && lastDiag.extendedAudio);
        legacyMute.setEnabled(enabled);
        ampToggle.enable(enabled);
        antToggle.enable(enabled);
        fanToggle.enable(enabled);
        keyBeepSwitch.enable(enabled);
    }

    public void setBeep(Boolean enabled) {
        keyBeepSwitch.setRightSelected(enabled);
    }

    public void clearAudio() {
        lastDiag = null;
        audioToggle.root.setVisibility(View.VISIBLE);
        legacyMute.setVisibility(View.GONE);
        audioToggle.setRightSelected(null);
        ampToggle.setRightSelected(null);
        antToggle.setRightSelected(null);
        fanToggle.setRightSelected(null);
        setBeep(null);
        muteReasonView.setText("Unknown · Refresh diagnostics");
        ampStateView.setText("PB13 unknown");
        audioBusy(audioBusy);
        rebuildRawDiag();
    }

    /** Resets every F2/F5/health tile to unknown when telemetry is stale, disconnected or the MCU restarted. */
    public void clearTelemetry() {
        lastDiag = null;
        lastCan = null;
        lastHealth = null;
        lastFanModeLabel = null;
        clearAudio();
        powerValue.setText("—");
        powerSub.setText("Tap Refresh for live MCU health");
        powerChip.update(ctx, R.drawable.ic_check_circle, "Awaiting link",
                M3Tokens.SURFACE_CONTAINER_HIGH, M3Tokens.ON_SURFACE_VARIANT);
        thermalValue.setText(localTempC >= 0 ? (localTempC + " °C") : "—");
        thermalSub.setText(localTempC >= 0
                ? "Local SoC thermal zone · Closed-loop ready"
                : "Thermal zone unavailable on this host");
        fanChip.update(ctx, 0, "Fan —", M3Tokens.SURFACE_CONTAINER_HIGH, M3Tokens.ON_SURFACE_VARIANT);
        supplyValue.setText("—");
        supplySub.setText("Light sensor · Reverse & Antenna");
        accChip.update(ctx, 0, "ACC —", M3Tokens.SURFACE_CONTAINER_HIGH, M3Tokens.ON_SURFACE_VARIANT);
        canValue.setText("—");
        canSub.setText("Baud rate · RX/TX totals · serial error & drop counters");
        canChip.update(ctx, 0, "Idle", M3Tokens.SURFACE_CONTAINER_HIGH, M3Tokens.ON_SURFACE_VARIANT);
        rebuildRawDiag();
    }

    public void setTempFeedChecked(boolean checked) {
        tempFeedSwitch.setCheckedQuiet(checked);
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
            rebuildRawDiag();
            rawDiagView.setVisibility(View.VISIBLE);
            M3Components.animateFadeThrough(ctx, rawDiagView);
        } else {
            rawDiagView.setVisibility(View.GONE);
        }
    }

    public void updateMcuVersion(String version) {
        lastMcuVersion = version != null ? version : "";
        rebuildRawDiag();
    }

    public void updateLinkStatus(String fytStatus, String serialStatus) {
        if (fytStatus != null) lastFytStatus = fytStatus;
        if (serialStatus != null) lastSerialStatus = serialStatus;
        rebuildRawDiag();
    }

    void clearMainSignals() {
        mainSignals.clear();
    }

    public void updateMainSignal(int code, String value) {
        mainSignals.put(code, value);
        rebuildRawDiag();
    }

    public void updateHealth(OpenFytProtocol.HealthReport h) {
        lastHealth = h;
        String pw = OpenFytProtocol.name(OpenFytProtocol.POWER_STATES, h.power);
        String st = OpenFytProtocol.name(OpenFytProtocol.STORAGE_NAMES, h.storage);
        String cause = OpenFytProtocol.name(OpenFytProtocol.RESET_CAUSES, h.resetCause);

        M3Components.setTextIfChanged(powerValue, formatUptime(h.uptimeSeconds));
        boolean healthy = h.faults == 0 && h.badFrames == 0;
        powerChip.update(ctx,
                healthy ? R.drawable.ic_check_circle : R.drawable.ic_warning,
                pw,
                healthy ? M3Tokens.SUCCESS_CONTAINER : M3Tokens.WARNING_CONTAINER,
                healthy ? M3Tokens.ON_SUCCESS_CONTAINER : M3Tokens.ON_WARNING_CONTAINER);
        M3Components.setTextIfChanged(powerSub, String.format(Locale.US,
                "%d boots (%s) · %d faults · %d B stack · %s · %s",
                h.boots, cause, h.faults, h.stackFree, st, h.trialSummary()));
        rebuildRawDiag();
    }

    public void updateFanMode(int mode, boolean hot) {
        String label = mode == 2 ? "Fail-safe · No fresh temperature" : mode == 1 ? "Automatic · Feed active" : "Manual";
        lastFanModeLabel = label + (hot ? " · High temperature" : "");
        M3Components.setTextIfChanged(thermalSub, lastFanModeLabel);
    }

    /** F2 snapshots arrive from one dispatcher; AudioControl expires both audio UIs together. */
    public void updateDiag(OpenFytProtocol.DiagSnapshot d) {
        lastDiag = d;
        M3Components.setTextIfChanged(thermalValue, String.format(Locale.US, "%d °C", d.socTemp));
        fanChip.update(ctx,
                0,
                d.fanOn() ? "Fan ON" : "Fan OFF",
                d.fanOn() ? M3Tokens.TERTIARY_CONTAINER : M3Tokens.SURFACE_CONTAINER_HIGH,
                d.fanOn() ? M3Tokens.ON_TERTIARY_CONTAINER : M3Tokens.ON_SURFACE_VARIANT);
        if (lastFanModeLabel == null) M3Components.setTextIfChanged(thermalSub, "Waiting for fan mode");

        M3Components.setTextIfChanged(supplyValue, M3Components.formatSupplyVolts(d.supply));
        accChip.update(ctx,
                d.acc() ? R.drawable.ic_check_circle : 0,
                d.acc() ? "ACC ON" : "ACC OFF",
                d.acc() ? M3Tokens.SUCCESS_CONTAINER : M3Tokens.SURFACE_CONTAINER_HIGH,
                d.acc() ? M3Tokens.ON_SUCCESS_CONTAINER : M3Tokens.ON_SURFACE_VARIANT);
        M3Components.setTextIfChanged(supplySub, String.format(Locale.US,
                "Light %d ADC · Reverse %s · ANT %s",
                d.light, d.reverse() ? "ON" : "OFF", d.antOn() ? "ON" : "OFF"));

        audioToggle.root.setVisibility(d.extendedAudio ? View.VISIBLE : View.GONE);
        legacyMute.setVisibility(d.extendedAudio ? View.GONE : View.VISIBLE);
        audioToggle.setRightSelected(d.extendedAudio ? d.userMuted() : null);
        ampToggle.setRightSelected(d.extendedAudio ? !d.ampRequested() : null);
        antToggle.setRightSelected(!d.antOn());
        fanToggle.setRightSelected(!d.fanOn());
        M3Components.setTextIfChanged(muteReasonView, d.gates());
        muteReasonView.setTextColor(!d.unmuted() || d.secondMute() ? M3Tokens.WARNING : M3Tokens.ON_SURFACE_VARIANT);
        M3Components.setTextIfChanged(ampStateView, d.amplifier());
        audioBusy(audioBusy);

        updateCanTile();
        rebuildRawDiag();
    }

    public void updateCanStatus(OpenFytProtocol.CanStatus s) {
        lastCan = s;
        if (lastDiag != null) updateCanTile();
    }

    private void updateCanTile() {
        OpenFytProtocol.CanTileState tile = OpenFytProtocol.canTileState(lastDiag, lastCan);
        M3Components.setTextIfChanged(canValue, tile.value);
        M3Components.setTextIfChanged(canSub, tile.subtitle);
        int icon = tile.severity == OpenFytProtocol.CanTileState.SEVERITY_OK ? R.drawable.ic_check_circle
                : tile.severity == OpenFytProtocol.CanTileState.SEVERITY_WARN ? R.drawable.ic_warning : 0;
        int bg = tile.severity == OpenFytProtocol.CanTileState.SEVERITY_OK ? M3Tokens.SUCCESS_CONTAINER
                : tile.severity == OpenFytProtocol.CanTileState.SEVERITY_WARN ? M3Tokens.WARNING_CONTAINER
                : M3Tokens.SURFACE_CONTAINER_HIGH;
        int fg = tile.severity == OpenFytProtocol.CanTileState.SEVERITY_OK ? M3Tokens.ON_SUCCESS_CONTAINER
                : tile.severity == OpenFytProtocol.CanTileState.SEVERITY_WARN ? M3Tokens.ON_WARNING_CONTAINER
                : M3Tokens.ON_SURFACE_VARIANT;
        canChip.update(ctx, icon, tile.chipLabel, bg, fg);
    }

    /** Every poll ends up here. The text is long, so it is built only while the panel shows it. */
    private void rebuildRawDiag() {
        if (rawExpanded) M3Components.setTextIfChanged(rawDiagView, rawDiag());
    }

    private String rawDiag() {
        StringBuilder raw = new StringBuilder();
        if (!lastMcuVersion.isEmpty()) {
            raw.append("MCU Version: ").append(lastMcuVersion).append('\n');
        }
        if (!platformSummary.isEmpty()) {
            raw.append("FYT Platform: ").append(platformSummary).append('\n');
        }
        if (lastMcuVersion.isEmpty() && !mainSignals.isEmpty()) {
            raw.append("MCU Version: unavailable (FYT 34)\n");
        }
        if (!lastFytStatus.isEmpty()) {
            raw.append("FYT Service: ").append(lastFytStatus).append('\n');
        }
        if (!lastSerialStatus.isEmpty()) {
            raw.append("MCU UART: ").append(lastSerialStatus).append('\n');
        }
        if (lastHealth != null) {
            String cause = OpenFytProtocol.name(OpenFytProtocol.RESET_CAUSES, lastHealth.resetCause);
            String st = OpenFytProtocol.name(OpenFytProtocol.STORAGE_NAMES, lastHealth.storage);
            raw.append(String.format(Locale.US,
                    "Health: reset=%s | stack_free=%d B | dropped=%d | bad_frames=%d | storage=%s | trial=%s\n",
                    cause, lastHealth.stackFree, lastHealth.dropped, lastHealth.badFrames, st, lastHealth.trialSummary()));
        }
        if (lastDiag != null) {
            OpenFytProtocol.DiagSnapshot d = lastDiag;
            raw.append(String.format(Locale.US,
                    "Supply ADC: %d | Light ADC: %d | Panel: %d, %d | Knob: %d\n"
                    + "Steering ADC: %d, %d, %d, %d, %d, %d\n"
                    + "GPIO: ACC=%s REV=%s FAN=%s UNMUTE=%s AMP=%s ANT=%s\nPanel supply: VCOM=%d%%\n"
                    + "SoC Temp: %d C | UART2 Errors: %d",
                    d.supply, d.light, d.panel0, d.panel1, d.knob,
                    d.steering[0], d.steering[1], d.steering[2], d.steering[3], d.steering[4], d.steering[5],
                    d.acc() ? "ON" : "OFF", d.reverse() ? "ON" : "OFF", d.fanOn() ? "ON" : "OFF",
                    d.unmuted() ? "ON" : "MUTE", d.ampOn() ? "HIGH" : "NOT HIGH", d.antOn() ? "ON" : "OFF",
                    d.panelVcom, d.socTemp, d.busErrors));
            raw.append(String.format(Locale.US, "\nHandbrake=%s | SUPPLY=%s HOST=%s PANEL=%s ACC_OUT=%s",
                    d.handbrake() ? "ON" : "OFF", d.supplyHeld() ? "ON" : "OFF", d.hostPowered() ? "ON" : "OFF",
                    d.panelOn() ? "ON" : "OFF", d.accOut() ? "ON" : "OFF"));
            raw.append("\nAudio: ").append(d.gates()).append(" | ").append(d.amplifier());
            if (d.hasAudioDiag) raw.append(String.format(Locale.US, " | panel AVDD=%d | mute_reason=0x%02X", d.panelAvdd, d.muteReason));
            raw.append(String.format(Locale.US, " | mute_more=0x%02X", d.muteMore));
            if (d.extendedAudio) raw.append(String.format(Locale.US,
                    "\nUser mute=%s | Buzzer=%s | AMP request=%s | Source=0x%02X | Standby=%d | %s",
                    d.userMuted(), d.beepEnabled(), d.ampRequested(), d.source, d.standby, d.storageStatus()));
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
        }
        if (!mainSignals.isEmpty()) {
            if (raw.length() > 0 && raw.charAt(raw.length() - 1) != '\n') raw.append('\n');
            raw.append("FYT Main Signals:");
            for (Map.Entry<Integer, String> e : mainSignals.entrySet()) {
                if (e.getKey() == 114) raw.append("\nDeviceTest voltage (raw)");
                if (e.getKey() == 115) raw.append("\nDeviceTest current (raw)");
                raw.append(' ').append(e.getKey()).append('=').append(e.getValue());
            }
        }
        return raw.length() > 0 ? raw.toString()
                : "Awaiting serial telemetry frames.\nLocal SoC thermal zone: "
                + (localTempC >= 0 ? (localTempC + " °C") : "unavailable");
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
