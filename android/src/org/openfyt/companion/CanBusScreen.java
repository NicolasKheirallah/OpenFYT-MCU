package org.openfyt.companion;

import android.app.AlertDialog;
import org.openfyt.companion.OpenFytProtocol.Option;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.io.File;
import java.io.IOException;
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
    private final FeatureViews optional = new FeatureViews();

    private final LinearLayout sniffCard, ruleCard;

    void updateOptions(OpenFytProtocol.FeatureInfo info) {
        optional.update(info);
        sniffCard.setVisibility(info == null || info.supports(Option.CAN_TAP) || info.supports(Option.CAN_INJECT)
                ? View.VISIBLE : View.GONE);
        ruleCard.setVisibility(info == null || info.supports(Option.CAN_RULES) || info.supports(Option.CAN_FILTERS)
                ? View.VISIBLE : View.GONE);
    }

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
        void onClearCanCounters();
        void onResetCanConfig();
        void onAnalyzeDecoder(String[] rows);
        void onGpsCalibration();
        void onGpsHistory();
        void onCompareTrials(File[] files);
        void onExportDecoder(String[] rows);
        void onExportConfidence(String report);
        void onCopyCanLog(String text);
    }

    public final LinearLayout root;
    private final Context ctx;
    private final TrialArchive archive;
    private final Actions actions;

    private final M3Components.StatusChip healthChip;
    private final TextView diagBanner, summaryView, statsView, autoBaudView, filtersView, rulesView;
    private final M3Components.SliderRow sProfile, sUartMode, sAutoAck, sSilentS, sStuckKeyDs;
    private final M3Components.SwitchRow swPa14Low, swAutoBaud, swLivenessReinit, swPdcBeep, swWakeExti, swStuckKey;
    private final M3Components.SwitchRow swVehNight, swVehRev, swVehBrake, swVehDoor, swVehMoving;
    private final M3Components.SliderRow sVehSpeed, sVehIllum;
    private final View applyBtn;
    private final M3Components.SegmentedToggle tapToggle;
    private final EditText injectInput, filterInput, ruleInput;
    private final TextView snifferView;
    private final View guidedCapture;
    private final TextView decoderView, climateView, motionView, vehicleView;
    private final SyuDiscovery discovery = new SyuDiscovery();
    final DecoderCapture capture = new DecoderCapture();
    private final TextView captureStatus;
    private long nextCaptureRefresh;
    private final Wk2Reports reports = new Wk2Reports();
    private final Wk2Vehicle vehicle = new Wk2Vehicle(FytServiceClient.reverseFrontDoors());
    private final LinearLayout detailsButton;
    private boolean vehicleChanged;
    private final Wk2Motion motion = new Wk2Motion();
    private boolean motionChanged;
    private final Wk2Climate climate = new Wk2Climate(FytServiceClient.reverseTemperatureZones());
    private String latestDecoder;
    private boolean decoderPending;
    private long decoderCount;
    private static final class TapLine {
        final String text;
        TapLine(String text) { this.text = text; }
    }
    private final Deque<TapLine> recentLines = new ArrayDeque<>();
    private final Deque<OpenFytProtocol.CanTapFrame> tapFrames = new ArrayDeque<>();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private Runnable snifferRender;
    private long lastSnifferRender;
    private String lastSnifferText = "";
    private static final long SNIFFER_MIN_INTERVAL_MS = 100L;
    private int lastRxTsMs = -1;
    private boolean paused = false;
    private boolean canSupported = true;
    private int busSumMode;
    private AlertDialog discoveryDialog, setupDialog;

    private OpenFytProtocol.DiagSnapshot lastDiag;
    private OpenFytProtocol.CanStatus lastCan;
    private OpenFytProtocol.CanConfigHeader lastCanCfg;

    public CanBusScreen(Context ctx, Actions actions) {
        this.ctx = ctx;
        archive = new TrialArchive(ctx.getNoBackupFilesDir());
        trialPrefs = ctx.getSharedPreferences("wk2_trials", Context.MODE_PRIVATE);
        sessionPrefs = ctx.getSharedPreferences("wk2_session_history", Context.MODE_PRIVATE);
        String previous = trialPrefs.getString("last_session", null);
        if (previous != null) {
            if (!sessionPrefs.contains("head")) sessionPrefs.edit().putLong("head", 1)
                    .putString(SessionHistory.slot(1), previous)
                    .putString(SessionHistory.slot(1) + "_title", "Previous version · report only").apply();
            trialPrefs.edit().remove("last_session").apply();
        }
        String saved = trialPrefs.getString("queue", null);
        try {
            trials = TrialQueue.restore(saved);
            if (saved != null && !saved.equals(trials.encode())) saveTrials();
        } catch (java.io.IOException e) {
            trials = new TrialQueue();
            trialPrefs.edit().putString("unreadable_queue", saved).remove("queue").apply();
            android.widget.Toast.makeText(ctx, "Could not load saved trials. A backup was kept.", android.widget.Toast.LENGTH_LONG).show();
        }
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
        decoderView = M3Components.monoBlock(ctx, "");
        topCard.addView(decoderView);
        motionView = M3Components.tabularText(ctx, "", M3Tokens.TYPE_BODY_MD, M3Tokens.ON_SURFACE, false);
        topCard.addView(motionView);
        climateView = M3Components.tabularText(ctx, "", M3Tokens.TYPE_BODY_MD, M3Tokens.ON_SURFACE, false);
        topCard.addView(climateView);
        vehicleView = M3Components.tabularText(ctx, "", M3Tokens.TYPE_BODY_MD, M3Tokens.ON_SURFACE, false);
        topCard.addView(vehicleView);
        detailsButton = M3Components.outlinedButton(ctx, "View 2E decoder fields", 0, v ->
                new AlertDialog.Builder(ctx).setTitle("WK2 decoder snapshot")
                        .setMessage("Variant 41 · Last reports, including optional equipment. Verify against the vehicle.\n\n" + vehicle.details())
                        .setNeutralButton("Compare SYU", (dialog, which) ->
                                new AlertDialog.Builder(ctx).setTitle("Module 7 reports")
                                        .setMessage(reports.summary()).setPositiveButton("Close", null).show())
                        .setPositiveButton("Close", null).show());
        topCard.addView(detailsButton);
        M3Components.addGap(ctx, topCard, 10);
        LinearLayout diagnostics = new LinearLayout(ctx);
        diagnostics.setOrientation(LinearLayout.VERTICAL);
        diagnostics.setVisibility(View.GONE);
        topCard.addView(M3Components.outlinedButton(ctx, "Recording, calibration and trials", 0, v ->
                diagnostics.setVisibility(diagnostics.isShown() ? View.GONE : View.VISIBLE)));
        topCard.addView(diagnostics);
        captureStatus = M3Components.tabularText(ctx, "", M3Tokens.TYPE_BODY_MD, M3Tokens.ON_SURFACE, false);
        diagnostics.addView(captureStatus);
        EditText eventLabel = new EditText(ctx);
        eventLabel.setHint("Marker label (optional) · e.g. Door open");
        eventLabel.setSingleLine(true);
        eventLabel.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(64)});
        eventLabel.setVisibility(View.GONE);
        diagnostics.addView(eventLabel);
        LinearLayout controls = new LinearLayout(ctx);
        LinearLayout start = M3Components.outlinedButton(ctx, "Record", 0, null);
        LinearLayout stop = M3Components.outlinedButton(ctx, "Stop", 0, null);
        LinearLayout mark = M3Components.outlinedButton(ctx, "Mark", 0, v -> {
            capture.mark(eventLabel.getText().toString());
            refreshCapture();
        });
        recordButton = start;
        stopButton = stop;
        stop.setVisibility(View.GONE);
        mark.setVisibility(View.GONE);
        View.OnClickListener toggle = v -> {
            capture.toggle();
            eventLabel.setVisibility(capture.running() ? View.VISIBLE : View.GONE);
            start.setVisibility(capture.running() ? View.GONE : View.VISIBLE);
            stop.setVisibility(capture.running() ? View.VISIBLE : View.GONE);
            mark.setVisibility(capture.running() ? View.VISIBLE : View.GONE);
            refreshCapture();
        };
        start.setOnClickListener(toggle);
        stop.setOnClickListener(toggle);
        controls.addView(start);
        controls.addView(stop);
        controls.addView(mark);
        controls.addView(M3Components.outlinedButton(ctx, "Export JSONL", 0, v -> {
            if (capture.empty()) {
                android.widget.Toast.makeText(ctx, "Record a capture first", android.widget.Toast.LENGTH_SHORT).show();
            } else actions.onExportDecoder(capture.snapshot());
        }));
        controls.addView(M3Components.outlinedButton(ctx, "Clear", 0, v -> {
            if (capture.empty()) return;
            new AlertDialog.Builder(ctx).setMessage("Clear the in-memory 2E capture?")
                    .setNegativeButton("Cancel", null).setPositiveButton("Clear", (d, which) -> {
                        if (capture.running()) stop.performClick();
                        capture.clear();
                        refreshCapture();
                    }).show();
        }));
        android.widget.HorizontalScrollView scroll = new android.widget.HorizontalScrollView(ctx);
        scroll.addView(controls);
        diagnostics.addView(scroll);
        LinearLayout analysis = new LinearLayout(ctx);
        analysis.addView(M3Components.outlinedButton(ctx, "Analyze capture", 0, v -> {
            if (capture.empty()) {
                android.widget.Toast.makeText(ctx, "Record a capture first", android.widget.Toast.LENGTH_SHORT).show();
            } else actions.onAnalyzeDecoder(capture.snapshot());
        }));
        analysis.addView(M3Components.outlinedButton(ctx, "Open / compare JSONL", 0, v -> actions.onAnalyzeDecoder(null)));
        diagnostics.addView(analysis);
        diagnostics.addView(M3Components.outlinedButton(ctx, "SYU signal discovery", 0, v -> showDiscovery()));
        LinearLayout gpsActions = new LinearLayout(ctx);
        gpsActions.addView(M3Components.outlinedButton(ctx, "GPS speed calibration", 0, v -> actions.onGpsCalibration()));
        gpsActions.addView(M3Components.outlinedButton(ctx, "GPS history", 0, v -> actions.onGpsHistory()));
        diagnostics.addView(gpsActions);
        guidedCapture = M3Components.outlinedButton(ctx, "Guided capture", 0, v -> startGuide(false));
        diagnostics.addView(guidedCapture);
        LinearLayout queueControls = new LinearLayout(ctx);
        queueControls.addView(M3Components.outlinedButton(ctx, "Trial queue", 0, v -> showQueue()));
        queueControls.addView(M3Components.outlinedButton(ctx, "Progress", 0, v -> showProgress()));
        diagnostics.addView(queueControls);
        LinearLayout savedControls = new LinearLayout(ctx);
        savedControls.addView(M3Components.outlinedButton(ctx, "Saved trials", 0, v -> savedTrials(false)));
        savedControls.addView(M3Components.outlinedButton(ctx, "Last session", 0, v -> showLastSession()));
        diagnostics.addView(savedControls);
        LinearLayout historyControls = new LinearLayout(ctx);
        historyControls.addView(M3Components.outlinedButton(ctx, "Session history", 0, v -> showHistory()));
        historyControls.addView(M3Components.outlinedButton(ctx, "Confidence trends", 0, v -> showTrends()));
        diagnostics.addView(historyControls);
        refreshCapture();
        resetDecoder();
        M3Components.addGap(ctx, topCard, 10);

        diagBanner = M3Components.tabularText(ctx,
                "Tap Refresh CAN to inspect USART2 protocol, baud, HWM, and errors.",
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
        actionRow.addView(optional.add(Option.CAN_AUTOBAUD, M3Components.tonalButton(ctx, "Auto-Baud Scan", 0, v -> actions.onAutoBaud(true))));
        M3Components.addGap(ctx, actionRow, 8);
        actionRow.addView(optional.add(Option.CAN_AUTOBAUD, M3Components.outlinedButton(ctx, "Stop Scan", 0, v -> actions.onAutoBaud(false))));
        M3Components.addGap(ctx, actionRow, 8);
        actionRow.addView(optional.add(Option.CAN_LOOPBACK, M3Components.outlinedButton(ctx, "Loopback Test", 0, v -> actions.onLoopbackTest())));
        M3Components.addGap(ctx, actionRow, 8);
        actionRow.addView(M3Components.outlinedDangerButton(ctx, "Clear Counters", 0, v -> actions.onClearCanCounters()));
        android.widget.HorizontalScrollView actionScroll = new android.widget.HorizontalScrollView(ctx);
        actionScroll.setHorizontalScrollBarEnabled(false);
        actionScroll.addView(actionRow);
        topCard.addView(actionScroll);
        M3Components.addGap(ctx, topCard, 6);
        autoBaudView = M3Components.tabularText(ctx, "Auto-Baud: Idle", M3Tokens.TYPE_LABEL_MD, M3Tokens.ON_SURFACE_VARIANT, false);
        topCard.addView(optional.add(Option.CAN_AUTOBAUD, autoBaudView));
        root.addView(topCard);

        M3Components.addGap(ctx, root, 12);

        // --- Card 2: CAN-Box Profile, UART Framing & Auto-ACK Configuration (F5 04) ---
        LinearLayout cfgCard = M3Components.tonalCard(ctx, M3Tokens.SURFACE_CONTAINER_LOW, M3Tokens.R_LG, 16);
        cfgCard.addView(M3Components.text(ctx, "CAN-Box Profile, Framing & Resilience (0xF5 04)", M3Tokens.TYPE_TITLE_MD, M3Tokens.ON_SURFACE, true));
        cfgCard.addView(M3Components.text(ctx,
                "Safe 0x67 baud range: 1200–921600. Raw 0x67 is a separate 24-bit bench value: zero echoes zero while OpenFYT programs 38400, and unsafe values can break CAN-box RX until reset.",
                M3Tokens.TYPE_BODY_MD, M3Tokens.ON_SURFACE_VARIANT, false));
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
        cfgCard.addView(optional.add(Option.CAN_AUTOBAUD, swAutoBaud.root));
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
        cfgCard.addView(optional.add(Option.CAN_PDC, swPdcBeep.root));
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
        sniffCard = M3Components.outlinedCard(ctx, M3Tokens.SURFACE_CONTAINER_LOW, M3Tokens.R_LG, 16);
        sniffCard.addView(M3Components.text(ctx, "CAN bench tools", M3Tokens.TYPE_TITLE_MD, M3Tokens.ON_SURFACE, true));
        M3Components.addGap(ctx, sniffCard, 8);

        tapToggle = new M3Components.SegmentedToggle(ctx, "Tap OFF", "Tap RX+TX", false, on -> actions.onSetTapMask(on ? 3 : 0));
        sniffCard.addView(optional.add(Option.CAN_TAP, tapToggle.root));
        M3Components.addGap(ctx, sniffCard, 10);

        snifferView = M3Components.monoBlock(ctx, "Enable Tap RX+TX to stream decoded CAN-box frames (0xF5 01)...");
        sniffCard.addView(optional.add(Option.CAN_TAP, snifferView));
        M3Components.addGap(ctx, sniffCard, 10);

        LinearLayout sniffBtns = new LinearLayout(ctx);
        sniffBtns.setOrientation(LinearLayout.HORIZONTAL);
        sniffBtns.addView(M3Components.outlinedButton(ctx, "Pause / Resume", 0, v -> paused = !paused));
        M3Components.addGap(ctx, sniffBtns, 8);
        sniffBtns.addView(M3Components.outlinedButton(ctx, "Clear Log", 0, v -> {
            recentLines.clear();
            tapFrames.clear();
            lastRxTsMs = -1;
            clearSnifferMessage("Sniffer log cleared.");
        }));
        M3Components.addGap(ctx, sniffBtns, 8);
        sniffBtns.addView(M3Components.outlinedButton(ctx, "JSONL", 0, v -> actions.onCopyCanLog(UsbCanBridge.exportJsonl(new ArrayList<>(tapFrames)))));
        M3Components.addGap(ctx, sniffBtns, 6);
        sniffBtns.addView(M3Components.outlinedButton(ctx, "CSV", 0, v -> actions.onCopyCanLog(UsbCanBridge.exportCsv(new ArrayList<>(tapFrames), busSumMode))));
        M3Components.addGap(ctx, sniffBtns, 6);
        sniffBtns.addView(M3Components.outlinedButton(ctx, "Candump", 0, v -> {
            try {
                actions.onCopyCanLog(UsbCanBridge.exportCandump(new ArrayList<>(tapFrames)));
            } catch (IllegalArgumentException e) {
                android.widget.Toast.makeText(ctx, e.getMessage(), android.widget.Toast.LENGTH_LONG).show();
            }
        }));
        sniffCard.addView(optional.add(Option.CAN_TAP, sniffBtns));
        M3Components.addGap(ctx, sniffCard, 12);

        injectInput = new EditText(ctx);
        injectInput.setHint("Hex frame (e.g. 2E 20 02 01 01 DB)");
        injectInput.setTextColor(M3Tokens.ON_SURFACE);
        injectInput.setHintTextColor(M3Tokens.ON_SURFACE_VARIANT);
        injectInput.setBackground(M3Components.roundedShape(ctx, M3Tokens.SURFACE_CONTAINER_HIGH, M3Tokens.R_MD, M3Tokens.OUTLINE_VARIANT, 1));
        injectInput.setPadding(M3Tokens.dp(ctx, 12), M3Tokens.dp(ctx, 10), M3Tokens.dp(ctx, 12), M3Tokens.dp(ctx, 10));
        sniffCard.addView(optional.add(Option.CAN_INJECT, injectInput));
        M3Components.addGap(ctx, sniffCard, 8);

        LinearLayout injBtns = new LinearLayout(ctx);
        injBtns.setOrientation(LinearLayout.HORIZONTAL);
        injBtns.addView(M3Components.tonalButton(ctx, "Inject RX -> Android", 0, v -> emitInject(false)));
        M3Components.addGap(ctx, injBtns, 8);
        injBtns.addView(M3Components.outlinedButton(ctx, "Inject TX -> CAN-Box", 0, v -> emitInject(true)));
        sniffCard.addView(optional.add(Option.CAN_INJECT, injBtns));
        root.addView(sniffCard);

        M3Components.addGap(ctx, root, 12);

        // --- Card 4: Traffic-Shaping Filters (F5 05) & MCU Signal Rules (F5 06) ---
        ruleCard = M3Components.outlinedCard(ctx, M3Tokens.SURFACE_CONTAINER_LOW, M3Tokens.R_LG, 16);
        ruleCard.addView(M3Components.text(ctx, "CAN traffic settings", M3Tokens.TYPE_TITLE_MD, M3Tokens.ON_SURFACE, true));
        M3Components.addGap(ctx, ruleCard, 8);

        filtersView = M3Components.monoBlock(ctx, "Filters (F5 03 02): tap Refresh CAN to load 8 slots.");
        ruleCard.addView(optional.add(Option.CAN_FILTERS, filtersView));
        M3Components.addGap(ctx, ruleCard, 8);

        filterInput = new EditText(ctx);
        filterInput.setHint("Filter: slot,typeHex,action(0-3),ivDs  (e.g. 0,24,2,10)");
        filterInput.setTextColor(M3Tokens.ON_SURFACE);
        filterInput.setHintTextColor(M3Tokens.ON_SURFACE_VARIANT);
        filterInput.setBackground(M3Components.roundedShape(ctx, M3Tokens.SURFACE_CONTAINER_HIGH, M3Tokens.R_MD, M3Tokens.OUTLINE_VARIANT, 1));
        filterInput.setPadding(M3Tokens.dp(ctx, 12), M3Tokens.dp(ctx, 10), M3Tokens.dp(ctx, 12), M3Tokens.dp(ctx, 10));
        ruleCard.addView(optional.add(Option.CAN_FILTERS, filterInput));
        M3Components.addGap(ctx, ruleCard, 6);
        ruleCard.addView(optional.add(Option.CAN_FILTERS, M3Components.tonalButton(ctx, "Apply Filter Slot (F5 05)", 0, v -> emitFilter())));
        M3Components.addGap(ctx, ruleCard, 12);

        rulesView = M3Components.monoBlock(ctx, "Signal Rules (F5 03 01): tap Refresh CAN to load 6 slots.");
        ruleCard.addView(optional.add(Option.CAN_RULES, rulesView));
        M3Components.addGap(ctx, ruleCard, 8);

        ruleInput = new EditText(ctx);
        ruleInput.setHint("Rule: slot,prof,typeHex,off,maskHex,matchHex,target,arg,flags");
        ruleInput.setTextColor(M3Tokens.ON_SURFACE);
        ruleInput.setHintTextColor(M3Tokens.ON_SURFACE_VARIANT);
        ruleInput.setBackground(M3Components.roundedShape(ctx, M3Tokens.SURFACE_CONTAINER_HIGH, M3Tokens.R_MD, M3Tokens.OUTLINE_VARIANT, 1));
        ruleInput.setPadding(M3Tokens.dp(ctx, 12), M3Tokens.dp(ctx, 10), M3Tokens.dp(ctx, 12), M3Tokens.dp(ctx, 10));
        ruleCard.addView(optional.add(Option.CAN_RULES, ruleInput));
        M3Components.addGap(ctx, ruleCard, 6);
        ruleCard.addView(optional.add(Option.CAN_RULES, M3Components.tonalButton(ctx, "Apply Signal Rule (F5 06)", 0, v -> emitRule())));
        root.addView(ruleCard);

        M3Components.addGap(ctx, root, 12);

        // --- Card 5: Manual / Bench Host Vehicle State Bridge (F1 06) ---
        LinearLayout vehCard = M3Components.outlinedCard(ctx, M3Tokens.SURFACE_CONTAINER_LOW, M3Tokens.R_LG, 16);
        vehCard.addView(M3Components.text(ctx, "Host Vehicle State Bridge (0xF1 06 · Manual / Bench)", M3Tokens.TYPE_TITLE_MD, M3Tokens.ON_SURFACE, true));
        M3Components.addGap(ctx, vehCard, 4);
        vehCard.addView(M3Components.text(ctx,
                "Sends one explicit F1 06 report (expires after 5 s on MCU). For bench testing only; never auto-sent.",
                M3Tokens.TYPE_BODY_MD, M3Tokens.ON_SURFACE_VARIANT, false));
        M3Components.addGap(ctx, vehCard, 8);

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
        if (swAutoBaud.root.getVisibility() == View.GONE) flags = (flags & ~2) | (lastCanCfg.flags & 2);
        if (swPdcBeep.root.getVisibility() == View.GONE) flags = (flags & ~8) | (lastCanCfg.flags & 8);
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

    private final android.content.SharedPreferences trialPrefs;
    private TrialQueue trials;
    private AlertDialog activeGuide;
    private TrialSequence sequence;
    private TrialSummary summary;
    private TrialPlan.Step queuedStep;
    private TrialPlan.Step retryStep;
    private String retryId;

    private final android.content.SharedPreferences sessionPrefs;
    private long sessionNumber;
    private String snapshotData;

    private void showLastSession() {
        showSessionReport("Last WK2 session", sessionPrefs.getString(
                SessionHistory.slot(sessionPrefs.getLong("head", 0)), null));
    }

    private void showSessionReport(String title, String report) {
        if (report == null) { archiveMessage("No guided session recorded"); return; }
        new AlertDialog.Builder(ctx).setTitle(title).setMessage(report)
                .setPositiveButton("Export TXT", (d, w) -> actions.onExportConfidence(report))
                .setNeutralButton("Copy", (d, w) -> actions.onCopyCanLog(report))
                .setNegativeButton("Close", null).show();
    }

    private ConfidenceTrends confidenceTrends(long head, SessionHistory.Snapshot current) {
        java.util.Map<Long, SessionHistory.Snapshot> sessions = new java.util.TreeMap<>();
        for (long i = Math.max(1, head - SessionHistory.LIMIT + 1); i <= head; i++) {
            SessionHistory.Snapshot score = i == head && current != null ? current
                    : SessionHistory.Snapshot.decode(sessionPrefs.getString(SessionHistory.slot(i) + "_scores", null));
            if (score != null) sessions.put(i, score);
        }
        return new ConfidenceTrends(sessions);
    }

    private void showTrends() {
        ConfidenceTrends trends = confidenceTrends(sessionPrefs.getLong("head", 0), null);
        String report = trends.report();
        java.util.List<TrialPlan.Step> steps = trends.followUps();
        AlertDialog.Builder dialog = new AlertDialog.Builder(ctx).setTitle("WK2 confidence trends")
                .setMessage(report).setPositiveButton("Close", null)
                .setNeutralButton("Export TXT", (d, w) -> actions.onExportConfidence(report));
        if (!steps.isEmpty()) dialog.setNegativeButton("Follow-ups", (d, w) -> chooseFollowUp(steps));
        dialog.show();
    }

    private void showHistory() {
        long head = sessionPrefs.getLong("head", 0);
        if (head == 0) { archiveMessage("No guided session recorded"); return; }
        int count = (int) Math.min(head, SessionHistory.LIMIT);
        String[] titles = new String[count];
        for (int i = 0; i < count; i++) {
            String key = SessionHistory.slot(head - i);
            titles[i] = "#" + (head - i) + " · " + sessionPrefs.getString(key + "_title", "Unavailable")
                    + (sessionPrefs.contains(key + "_scores") ? "" : " · no scores");
        }
        new AlertDialog.Builder(ctx).setTitle("WK2 sessions · newest first")
                .setItems(titles, (d, i) -> showSessionReport("WK2 session #" + (head - i),
                        sessionPrefs.getString(SessionHistory.slot(head - i), null)))
                .setPositiveButton("Compare", (d, w) -> compareHistory(head, titles))
                .setNeutralButton("Clear history", (d, w) -> new AlertDialog.Builder(ctx)
                        .setMessage("Delete all session reports? Recordings, progress and the queue will stay intact.")
                        .setNegativeButton("Cancel", null)
                        .setPositiveButton("Delete", (dialog, button) -> sessionPrefs.edit().clear().apply()).show())
                .setNegativeButton("Close", null).show();
    }

    private void compareHistory(long head, String[] titles) {
        ArrayList<String> names = new ArrayList<>();
        ArrayList<SessionHistory.Snapshot> scores = new ArrayList<>();
        for (int i = 0; i < titles.length; i++) {
            String key = SessionHistory.slot(head - i);
            SessionHistory.Snapshot data = SessionHistory.Snapshot.decode(sessionPrefs.getString(key + "_scores", null));
            if (data == null) continue;
            names.add(titles[i]);
            scores.add(data);
        }
        if (scores.size() < 2) { archiveMessage("Two sessions with confidence scores are needed"); return; }
        boolean[] selected = new boolean[names.size()];
        selected[0] = selected[1] = true;
        AlertDialog picker = new AlertDialog.Builder(ctx).setTitle("Compare two sessions")
                .setMultiChoiceItems(names.toArray(new String[0]), selected, (d, i, checked) -> selected[i] = checked)
                .setNegativeButton("Cancel", null).setPositiveButton("Compare", null).show();
        picker.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            int earlier = -1, later = -1, count = 0;
            for (int i = 0; i < selected.length; i++) if (selected[i]) {
                if (count++ == 0) later = i;
                else earlier = i;
            }
            if (count != 2) { archiveMessage("Select exactly two sessions"); return; }
            picker.dismiss();
            showSessionReport("WK2 confidence changes", SessionHistory.compare(names.get(earlier), scores.get(earlier),
                    names.get(later), scores.get(later)));
        });
    }

    private void checkpoint(String reason) {
        if (summary == null) return;
        String key = SessionHistory.slot(sessionNumber);
        sessionPrefs.edit().putLong("head", sessionNumber)
                .putString(key, summary.report(reason, trials))
                .putString(key + "_title", summary.title(reason))
                .putString(key + "_scores", snapshotData).apply();
    }

    private String endSession(String reason) {
        sequence = null;
        if (summary == null) return "";
        TrialPlan.Step pending = trials.next();
        boolean paused = reason.equals("Paused for review") || reason.equals("Countdown canceled")
                || (reason.startsWith("Stopped · ") && !reason.contains("thresholds reached")
                && !reason.contains("targets reached threshold"));
        if (pending != null && (reason.startsWith("Archive error") || (pending.pause.isEmpty() && paused))) {
            trials.pauseNext(reason);
            updateTrials();
        }
        String header = summary.summary(reason, trials);
        checkpoint(reason);
        summary = null;
        retryStep = null;
        return header + "\n\n";
    }

    private void finishTrial(boolean complete) {
        String observation = trials.finish(complete, retryStep != null);
        if (retryStep != null && !complete && summary != null)
            summary.retryOutcome("Retry interrupted · fresh baseline required");
        if (summary != null) {
            summary.finish(complete, complete && queuedStep != null && queuedStep == trials.next()
                    && retryStep == null, observation.replace("retry analysis pending", "retry recorded"));
            checkpoint("Session checkpoint · analysis pending");
        }
        queuedStep = null;
        updateTrials();
    }
    private View recordButton, stopButton;

    private void saveTrials() {
        trialPrefs.edit().putString("queue", trials.encode()).apply();
    }

    private void updateTrials() {
        saveTrials();
        refreshCapture();
    }

    String refreshAnalysisQueue(DecoderComparison comparison, java.util.List<TrialPlan.Step> steps, boolean saved) {
        if (summary == null && !saved) return "";
        SessionHistory.Snapshot snapshot = comparison.snapshot();
        if (saved && retryStep != null && summary != null) {
            DecoderComparison.RetryOutcome result = comparison.retryOutcome(retryStep, retryId);
            boolean recovered = trials.resolveRetry(retryStep, result);
            summary.retryOutcome(result.report, !recovered);
            if (!recovered) sequence = null;
            retryStep = null;
        }
        ConfidenceTrends trends = summary == null
                ? confidenceTrends(sessionPrefs.getLong("head", 0), null)
                : confidenceTrends(sessionNumber, snapshot);
        if (summary != null) summary.setTrend(trends.summary());
        boolean apply = trends.appliesTo(snapshot);
        if (!saved && !apply) return "";
        java.util.List<TrialPlan.Step> ranked = trends.queueSteps(snapshot, steps);
        if (sequence != null) ranked = sequence.prioritize(trends, ranked);
        String status = refreshFollowUps(ranked);
        return status + (apply ? " · trends applied" : "") + "\n\n";
    }

    private String refreshFollowUps(java.util.List<TrialPlan.Step> steps) {
        String summary = trials.refresh(steps);
        updateTrials();
        return summary;
    }

    void chooseFollowUp(java.util.List<TrialPlan.Step> steps) {
        String[] options = new String[steps.size()];
        boolean[] selected = new boolean[steps.size()];
        for (int i = 0; i < options.length; i++) options[i] = steps.get(i).toString();
        new AlertDialog.Builder(ctx).setTitle("Queue follow-ups")
                .setMultiChoiceItems(options, selected, (d, index, checked) -> selected[index] = checked)
                .setPositiveButton("Pin selected", (d, w) -> {
                    int added = 0, picked = 0;
                    for (int i = 0; i < steps.size(); i++) {
                        if (!selected[i]) continue;
                        picked++;
                        if (trials.add(steps.get(i))) added++;
                    }
                    updateTrials();
                    String message = added + " pinned · " + trials.size() + " queued";
                    if (picked > added) message += " · Duplicates or full queue skipped";
                    android.widget.Toast.makeText(ctx, message, android.widget.Toast.LENGTH_LONG).show();
                }).setNegativeButton("Cancel", null).show();
    }

    private void showQueue() {
        if (trials.size() == 0) {
            new AlertDialog.Builder(ctx).setTitle("Trial queue").setMessage("Open Follow-ups in a capture report to add trials.")
                    .setPositiveButton("Close", null).show();
            return;
        }
        String[] titles = new String[trials.size()];
        for (int i = 0; i < titles.length; i++) titles[i] = (i == 0 ? "Next · " : (i + 1) + " · ") + (trials.automatic(i) ? "Auto · " : "") + trials.get(i);
        new AlertDialog.Builder(ctx).setTitle("Trial queue · " + titles.length)
                .setItems(titles, (d, i) -> new AlertDialog.Builder(ctx).setTitle("Trial " + (i + 1))
                        .setMessage(trials.get(i).toString())
                        .setPositiveButton(trials.automatic(i) ? "Pin to front" : "Move to front", (dialog, w) -> {
                            trials.moveFirst(i);
                            updateTrials();
                        }).setNeutralButton("Remove", (dialog, w) -> {
                            trials.remove(i);
                            updateTrials();
                        }).setNegativeButton("Cancel", null).show())
                .setNegativeButton("Close", null).show();
    }

    private void showProgress() {
        String text = trials.progress();
        new AlertDialog.Builder(ctx).setTitle("WK2 trial progress").setMessage(text)
                .setNeutralButton("Copy", (d, w) -> actions.onCopyCanLog(text))
                .setNegativeButton("Reset progress", (d, w) -> new AlertDialog.Builder(ctx)
                        .setMessage("Reset trial counts and recent history? The queue and captures will stay intact.")
                        .setPositiveButton("Reset", (dialog, button) -> {
                            trials.resetProgress();
                            updateTrials();
                        }).setNegativeButton("Cancel", null).show())
                .setPositiveButton("Close", null).show();
    }

    void interruptGuide() {
        sequence = null;
        if (trials.running()) {
            finishTrial(false);
        }
        endSession("Session interrupted");
        if (activeGuide != null) activeGuide.dismiss();
    }

    private void archiveMessage(String message) {
        android.widget.Toast.makeText(ctx, message, android.widget.Toast.LENGTH_LONG).show();
    }

    private void savedTrials(boolean automatic) {
        if (!automatic) sequence = null;
        new Thread(() -> {
            try {
                File[] files = archive.recent();
                ui.post(() -> {
                    if (!root.isAttachedToWindow() || files.length == 0) {
                        endSession("Saved comparison unavailable");
                        if (files.length == 0) archiveMessage("No saved trials");
                        return;
                    }
                    if (automatic) { actions.onCompareTrials(files); return; }
                    String[] entries = new String[files.length];
                    for (int i = 0; i < files.length; i++) {
                        entries[i] = "Export #" + (i + 1) + " · "
                                + java.text.DateFormat.getDateTimeInstance().format(new java.util.Date(files[i].lastModified()));
                    }
                    new AlertDialog.Builder(ctx).setTitle("Saved trials · newest first")
                            .setItems(entries, (dialog, i) -> exportTrial(files[i]))
                            .setPositiveButton("Compare all", (dialog, w) -> actions.onCompareTrials(files))
                            .setNegativeButton("Close", null)
                            .setNeutralButton("Clear saved", (dialog, w) -> confirmClearArchive()).show();
                });
            } catch (IOException e) {
                ui.post(() -> {
                    endSession("Cannot list saved trials");
                    archiveMessage("Cannot list saved trials");
                });
            }
        }, "List WK2 trials").start();
    }

    private void exportTrial(File file) {
        new Thread(() -> {
            try {
                String[] rows = {new String(java.nio.file.Files.readAllBytes(file.toPath()),
                        java.nio.charset.StandardCharsets.UTF_8)};
                ui.post(() -> { if (root.isAttachedToWindow()) actions.onExportDecoder(rows); });
            } catch (IOException e) {
                ui.post(() -> archiveMessage("Cannot read saved trial"));
            }
        }, "Export WK2 trial").start();
    }

    private void confirmClearArchive() {
        new AlertDialog.Builder(ctx).setMessage("Delete saved recordings, all session history and automatic follow-ups? Pinned trials and progress will stay intact.")
                .setNegativeButton("Cancel", null).setPositiveButton("Delete", (dialog, w) -> new Thread(() -> {
                    try {
                        archive.clear();
                        ui.post(() -> {
                            sessionPrefs.edit().clear().apply();
                            refreshFollowUps(java.util.Collections.emptyList());
                            archiveMessage("Saved trials and automatic follow-ups deleted");
                        });
                    } catch (IOException e) {
                        ui.post(() -> archiveMessage("Could not delete all saved trials"));
                    }
                }, "Clear WK2 trials").start()).show();
    }

    private void saveQueuedTrial(AlertDialog dialog) {
        String[] rows = capture.snapshot();
        dialog.setCancelable(false);
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(false);
        dialog.setMessage("Saving trial…");
        new Thread(() -> {
            try {
                archive.save(rows);
                ui.post(() -> {
                    if (!dialog.isShowing()) return;
                    capture.clear();
                    finishTrial(true);
                    dialog.dismiss();
                    savedTrials(true);
                });
            } catch (IOException e) {
                ui.post(() -> {
                    if (!dialog.isShowing()) return;
                    finishTrial(false);
                    endSession("Archive error · retry kept");
                    dialog.dismiss();
                    archiveMessage("Archive error. Trial still queued. Export the recording before clearing.");
                });
            }
        }, "Save WK2 trial").start();
    }

    private void startGuide(boolean independent) {
        if (!capture.wk2() || !capture.empty() || capture.running()) {
            String message = !capture.wk2() ? "Waiting for FYT profile 2687350. Check the module 7 connection."
                    : "Stop, export and clear the current recording before starting an independent trial.";
            new AlertDialog.Builder(ctx).setMessage(message).setPositiveButton("Close", null).show();
            return;
        }
        EditText input = new EditText(ctx);
        input.setSingleLine(true);
        input.setHint("Action label, e.g. Cabin light on");
        input.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(40)});
        android.widget.CheckBox control = new android.widget.CheckBox(ctx);
        control.setText("Idle control · keep all settings unchanged for 15 s");
        LinearLayout form = new LinearLayout(ctx);
        form.setOrientation(LinearLayout.VERTICAL);
        android.widget.CheckBox advance = new android.widget.CheckBox(ctx);
        advance.setText("Auto-advance labeled trials after 5 s · up to " + TrialSequence.LIMIT + " runs");
        TrialPlan.Step pendingTrial = independent ? null : trials.next();
        boolean retry = pendingTrial != null && !pendingTrial.pause.isEmpty();
        if (pendingTrial != null) {
            input.setText(pendingTrial.label);
            input.setEnabled(!retry || pendingTrial.label.isEmpty());
            control.setEnabled(!retry);
            control.setChecked(pendingTrial.control);
            form.addView(M3Components.tabularText(ctx, pendingTrial.toString(), M3Tokens.TYPE_BODY_MD, M3Tokens.ON_SURFACE, false));
        }
        form.addView(input);
        form.addView(control);
        if (retry) advance.setText("Resume after recovery · all targets must meet thresholds · up to " + TrialSequence.LIMIT + " runs");
        if (pendingTrial != null && (!retry || !pendingTrial.codes.isEmpty())) form.addView(advance);
        android.widget.ScrollView setupScroll = new android.widget.ScrollView(ctx);
        setupScroll.addView(form);
        AlertDialog.Builder setupBuilder = new AlertDialog.Builder(ctx).setTitle(retry ? "Guided retry" : "Guided WK2 capture")
                .setMessage("Park first. Choose one reversible action. Keep everything else unchanged. "
                        + "The guide monitors all 12 codes and sends no vehicle commands. Matching queued runs save privately and compare automatically. The latest 12 update automatic follow-ups.")
                .setView(setupScroll).setNegativeButton("Cancel", null).setPositiveButton(retry ? "Retry baseline" : "Start baseline", null);
        if (retry) setupBuilder.setNeutralButton("Separate trial", (d, w) -> startGuide(true));
        AlertDialog setup = setupBuilder.show();
        setupDialog = setup;
        setup.setOnDismissListener(d -> { if (setupDialog == setup) setupDialog = null; });
        setup.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String label = DecoderCapture.cleanLabel(input.getText().toString());
            if (label.isEmpty()) { input.setError("Enter an action"); return; }
            setup.dismiss();
            if (!capture.wk2() || capture.running() || !capture.empty() || (!independent && pendingTrial != trials.next())) return;
            boolean useQueue = pendingTrial != null && pendingTrial.control == control.isChecked()
                    && (pendingTrial.label.isEmpty() || pendingTrial.label.equals(label));
            sessionNumber = sessionPrefs.getLong("head", 0) + 1;
            snapshotData = null;
            summary = new TrialSummary();
            sequence = useQueue && advance.isChecked() ? new TrialSequence() : null;
            beginTrial(label, control.isChecked(), useQueue);
            if (retry && useQueue && !queuedStep.codes.isEmpty()) {
                retryStep = queuedStep;
                retryId = capture.recordingId();
            }
        });
    }

    private void beginTrial(String label, boolean control, boolean queued) {
        trials.begin(label, control, queued);
        queuedStep = queued ? trials.next() : null;
        summary.begin(label, control, queuedStep);
        checkpoint("Session checkpoint · trial in progress");
        if (sequence != null) sequence.started(trials.next());
        saveTrials();
        recordButton.performClick();
        runGuide(label, stopButton, control, queued);
    }

    String continueQueue(SessionHistory.Snapshot snapshot, String confidence, java.util.function.Consumer<String> showReport) {
        if (summary == null) return "";
        snapshotData = snapshot.encode();
        java.util.Set<Integer> satisfied = snapshot.met;
        summary.compare(satisfied, confidence);
        checkpoint("Session checkpoint · comparison complete");
        TrialSequence session = sequence;
        sequence = null;
        if (session == null) return endSession("Single trial ended");
        TrialPlan.Step step = trials.next();
        String reason = session.pauseReason(step, satisfied);
        if (reason != null) return endSession("Stopped · " + reason);
        if (!capture.wk2() || !root.isAttachedToWindow() || !capture.empty() || capture.running())
            return endSession("Stopped · check connection and capture buffer");

        sequence = session;
        AlertDialog countdown = new AlertDialog.Builder(ctx).setTitle("Next trial")
                .setMessage(step.toString()).setNegativeButton("Pause and review", (d, w) -> {
                    showReport.accept(endSession("Paused for review"));
                }).show();
        activeGuide = countdown;
        countdown.setCanceledOnTouchOutside(false);
        Runnable tick = new Runnable() {
            int left = 5;
            public void run() {
                if (!countdown.isShowing() || sequence != session) return;
                if (!capture.wk2() || !root.isShown() || !capture.empty() || capture.running()
                        || trials.next() != step || trials.running()) {
                    interruptGuide();
                    return;
                }
                if (left > 0) {
                    countdown.setTitle("Next baseline in " + left-- + " s");
                    ui.postDelayed(this, 1000);
                    return;
                }
                if (!countdown.getWindow().getDecorView().hasWindowFocus()) {
                    interruptGuide();
                    return;
                }
                activeGuide = null;
                countdown.dismiss();
                beginTrial(step.label, step.control, true);
            }
        };
        countdown.setOnDismissListener(d -> {
            ui.removeCallbacks(tick);
            if (activeGuide == countdown) {
                activeGuide = null;
                endSession("Countdown canceled");
            }
        });
        ui.post(tick);
        return null;
    }

    private void runGuide(String label, View stop, boolean control, boolean queued) {
        AlertDialog dialog = new AlertDialog.Builder(ctx).setTitle(control ? "Idle control · " + label : label)
                .setMessage("Recording baseline").setPositiveButton("Mark action", null)
                .setNegativeButton("End early", null).show();
        activeGuide = dialog;
        dialog.setCanceledOnTouchOutside(false);
        android.widget.Button next = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        if (control) next.setVisibility(View.GONE);
        String[] prompts = {"1/3 · Leave controls unchanged.", "2/3 · Perform the labeled action now.",
                "3/3 · Restore the original state now."};
        class Guide implements Runnable {
            int step;
            long since;
            void begin(int phase) {
                step = phase;
                capture.mark(GuidedEvidence.prefix(control, step) + label);
                since = System.nanoTime();
                next.setEnabled(false);
                next.setText(step == 0 ? "Mark action" : step == 1 ? "Mark restore" : "Finish");
                run();
            }
            public void run() {
                if (!dialog.isShowing()) return;
                if (!capture.wk2() || !capture.running()) { dialog.dismiss(); return; }
                long left = GuidedEvidence.WAIT - (System.nanoTime() - since);
                if (left > 0) {
                    dialog.setMessage((control ? (step + 1) + "/3 · Leave controls unchanged." : prompts[step]) + "\nRecording · " + (1 + (left - 1) / 1000000000L) + " s");
                    next.postDelayed(this, 200);
                } else if (control && step < 2) {
                    begin(step + 1);
                } else if (step < 2) {
                    dialog.setMessage(step == 0 ? "Tap Mark action immediately before performing the action."
                            : "Tap Mark restore immediately before returning to the original state.");
                    next.setEnabled(true);
                } else {
                    capture.mark(GuidedEvidence.prefix(control, 3) + label);
                    stop.performClick();
                    if (queued && capture.dropped() == 0) {
                        saveQueuedTrial(dialog);
                        return;
                    }
                    sequence = null;
                    finishTrial(capture.dropped() == 0);
                    dialog.dismiss();
                    actions.onAnalyzeDecoder(capture.snapshot());
                }
            }
        }
        Guide guide = new Guide();
        dialog.setOnDismissListener(d -> {
            next.removeCallbacks(guide);
            if (activeGuide == dialog) activeGuide = null;
            if (trials.running()) {
                sequence = null;
                finishTrial(false);
                endSession("Trial ended early");
            }
            if (capture.running()) stop.performClick();
        });
        next.setOnClickListener(v -> guide.begin(guide.step + 1));
        guide.begin(0);
    }

    private void refreshCapture() {
        nextCaptureRefresh = android.os.SystemClock.elapsedRealtime() + 500;
        captureStatus.setText("2E + SYU · " + (capture.running() ? "Recording" : "Stopped")
                + " · " + capture.size() + " events · " + capture.markers() + " markers · "
                + capture.dropped() + " dropped"
                + "\n" + trials.status()
                + (trials.next() == null ? "" : "\nNext · " + trials.next()));
    }

    private void showDiscovery() {
        AlertDialog dialog = new AlertDialog.Builder(ctx).setTitle("SYU signal discovery")
                .setMessage(discovery.summary()).setPositiveButton("Close", null)
                .setNeutralButton("Set baseline", null).show();
        discoveryDialog = dialog;
        View button = dialog.getButton(AlertDialog.BUTTON_NEUTRAL);
        button.setOnClickListener(v -> {
            discovery.baseline();
            dialog.setMessage(discovery.summary());
        });
        Runnable refresh = new Runnable() {
            @Override public void run() {
                if (!dialog.isShowing()) return;
                dialog.setMessage(discovery.summary());
                button.postDelayed(this, 500);
            }
        };
        dialog.setOnDismissListener(ignored -> {
            if (discoveryDialog == dialog) discoveryDialog = null;
            button.removeCallbacks(refresh);
        });
        button.postDelayed(refresh, 500);
    }

    void decoderVersion(String version) { discovery.decoderVersion(version); }
    void decoderUpdater(int code, int value) { discovery.decoderUpdater(code, value); }

    void captureCallback(int code, int[] values) {
        discovery.accept(android.os.SystemClock.elapsedRealtimeNanos(), code, values);
        int previous = capture.profile();
        capture.callback(code, values);
        if (previous != capture.profile()) clearVehicleReports();
        if ((trials.running() || sequence != null) && !capture.wk2()) interruptGuide();
        if (capture.running() && values.length == 1) trials.signal(code, values[0]);
        if (capture.running() && android.os.SystemClock.elapsedRealtime() >= nextCaptureRefresh) refreshCapture();
    }

    void onSyuReport(int code, int value) {
        if (reports.signal(code, value)) detailsButton.setVisibility(View.VISIBLE);
    }

    void resetDecoder() {
        interruptGuide();
        capture.disconnect();
        discovery.reset();
        refreshCapture();
        clearVehicleReports();
    }

    private void clearVehicleReports() {
        guidedCapture.setVisibility(capture.wk2() ? View.VISIBLE : View.GONE);
        reports.reset();
        vehicle.reset();
        vehicleChanged = false;
        vehicleView.setVisibility(View.GONE);
        detailsButton.setVisibility(View.GONE);
        motion.reset();
        motionChanged = false;
        motionView.setVisibility(View.GONE);
        climate.reset();
        climateView.setVisibility(View.GONE);
        latestDecoder = null;
        decoderCount = 0;
        decoderView.setText("FYT 7/1019 · No valid 2E frames observed");
    }

    void showDecoderFrame(byte[] frame, String decoded) {
        if (capture.running()) trials.frame(frame);
        capture.frame(frame);
        discovery.frame(android.os.SystemClock.elapsedRealtimeNanos(), frame);
        reports.frame(frame);
        if (capture.wk2()) updateVehicleReports(frame);
        latestDecoder = decoded;
        decoderCount++;
        scheduleDecoderDisplay();
    }

    private void updateVehicleReports(byte[] frame) {
        if (climate.accept(frame)) {
            climateView.setText(climate.summary());
            climateView.setVisibility(View.VISIBLE);
        }
        if (vehicle.accept(frame)) {
            if (frame[1] == 0x22 || frame[1] == 0x23 || frame[1] == 0x24 || frame[1] == 0x30 || frame[1] == 0x51) {
                vehicleChanged = true;
                if (frame[1] == 0x51) detailsButton.setVisibility(View.VISIBLE);
            } else {
                detailsButton.setVisibility(View.VISIBLE);
            }
        }
        if (motion.accept(frame)) motionChanged = true;
    }

    private void scheduleDecoderDisplay() {
        if (decoderPending) return;
        decoderPending = true;
        decoderView.postDelayed(decoderDisplay, 200);
    }

    private final Runnable decoderDisplay = this::renderDecoder;

    private void renderDecoder() {
        decoderPending = false;
        if (vehicleChanged) {
            vehicleView.setText("WK2 variant 41 · Last reports\n" + vehicle.summary());
            vehicleView.setVisibility(View.VISIBLE);
            vehicleChanged = false;
        }
        if (motionChanged) {
            motionView.setText(motion.summary());
            motionView.setVisibility(View.VISIBLE);
            motionChanged = false;
        }
        if (latestDecoder != null) {
            decoderView.setText("FYT 7/1019 · " + decoderCount + " frames · Last received"
                    + (capture.profile() == 0 ? " · Profile unknown" : " · Profile " + capture.profile()) + "\n" + latestDecoder);
        }
    }

    public void setBusSumMode(int mode) { busSumMode = Math.max(0, Math.min(4, mode)); }

    public void disconnected() { resetLinkState(); }

    /** Drops every F5/link-derived value so stale telemetry cannot survive a disconnect or MCU restart. */
    public void resetLinkState() {
        lastDiag = null;
        lastCan = null;
        lastCanCfg = null;
        summaryView.setText("Protocol: — · HW Baud: — · Profile: — · TX Pin: —");
        statsView.setText("Frames: — | Auto-ACKs: — | Drops: — | HWM: —");
        autoBaudView.setText("Auto-Baud: Idle");
        filtersView.setText("Filters (F5 03 02): tap Refresh CAN to load 8 slots.");
        rulesView.setText("Signal Rules (F5 03 01): tap Refresh CAN to load 6 slots.");
        synchronized (this) {
            recentLines.clear();
            tapFrames.clear();
            lastRxTsMs = -1;
            paused = false;
            if (snifferRender != null) ui.removeCallbacks(snifferRender);
            snifferRender = null;
            lastSnifferText = "";
        }
        snifferView.setText("Enable Tap RX+TX to stream decoded CAN-box frames (0xF5 01)...");
        tapToggle.setRightSelected(false);
        applyBtn.setEnabled(false);
        applyBtn.setAlpha(0.45f);
        if (!canSupported) {
            diagBanner.setText("0xF5 CAN extensions are disabled in this firmware build (--without can).");
            healthChip.update(ctx, 0, "Disabled", M3Tokens.SURFACE_CONTAINER_HIGH, M3Tokens.ON_SURFACE_VARIANT);
        } else {
            diagBanner.setText("Tap Refresh CAN to inspect USART2 protocol, baud, HWM, and errors.");
            healthChip.update(ctx, R.drawable.ic_check_circle, "Awaiting F5 00",
                    M3Tokens.SURFACE_CONTAINER_HIGH, M3Tokens.ON_SURFACE_VARIANT);
        }
    }

    /** Cancels dialogs and delayed UI callbacks when the Activity stops or is destroyed. */
    void cleanup() {
        interruptGuide();
        if (setupDialog != null) {
            AlertDialog dialog = setupDialog;
            setupDialog = null;
            dialog.dismiss();
        }
        if (discoveryDialog != null) {
            AlertDialog dialog = discoveryDialog;
            discoveryDialog = null;
            dialog.dismiss();
        }
        ui.removeCallbacksAndMessages(null);
        decoderView.removeCallbacks(decoderDisplay);
        decoderPending = false;
        synchronized (this) {
            if (snifferRender != null) ui.removeCallbacks(snifferRender);
            snifferRender = null;
        }
    }

    public void setCanSupported(boolean supported) {
        canSupported = supported;
        if (!supported) {
            applyBtn.setEnabled(false);
            applyBtn.setAlpha(0.45f);
            diagBanner.setText("0xF5 CAN extensions are disabled in this firmware build (--without can).");
            healthChip.update(ctx, 0, "Disabled", M3Tokens.SURFACE_CONTAINER_HIGH, M3Tokens.ON_SURFACE_VARIANT);
        } else {
            if (lastDiag == null && lastCan == null) {
                diagBanner.setText("Tap Refresh CAN to inspect USART2 protocol, baud, HWM, and errors.");
                healthChip.update(ctx, R.drawable.ic_check_circle, "Awaiting F5 00",
                        M3Tokens.SURFACE_CONTAINER_HIGH, M3Tokens.ON_SURFACE_VARIANT);
            } else {
                refreshSummary();
            }
            boolean canApply = lastCanCfg != null;
            applyBtn.setEnabled(canApply);
            applyBtn.setAlpha(canApply ? 1f : 0.45f);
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
        boolean canApply = canSupported && h != null;
        applyBtn.setEnabled(canApply);
        applyBtn.setAlpha(canApply ? 1f : 0.45f);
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

    public synchronized void appendTapFrame(OpenFytProtocol.CanTapFrame f) {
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
                f.tsMs, f.tx ? "TX" : "RX", AdbTelemetry.decodeCanFrameCached(f.data, busSumMode), ackBadge);
        tapFrames.addLast(f);
        recentLines.addLast(new TapLine(line));
        while (recentLines.size() > 40) recentLines.removeFirst();
        while (tapFrames.size() > 200) tapFrames.removeFirst();
        scheduleSnifferRender();
    }

    /** Coalesces tap arrivals into at most one TextView update per 100 ms (<=10 Hz). */
    private synchronized void scheduleSnifferRender() {
        if (snifferRender != null) return;
        long wait = Math.max(0L, SNIFFER_MIN_INTERVAL_MS - (System.currentTimeMillis() - lastSnifferRender));
        snifferRender = () -> {
            StringBuilder sb = new StringBuilder();
            synchronized (CanBusScreen.this) {
                snifferRender = null;
                lastSnifferRender = System.currentTimeMillis();
                for (TapLine l : recentLines) {
                    if (sb.length() > 0) sb.append('\n');
                    sb.append(l.text);
                }
            }
            String text = sb.toString();
            if (!text.equals(lastSnifferText)) {
                lastSnifferText = text;
                snifferView.setText(text);
            }
        };
        ui.postDelayed(snifferRender, wait);
    }

    private synchronized void clearSnifferMessage(String message) {
        ui.removeCallbacks(snifferRender);
        snifferRender = null;
        lastSnifferText = message;
        snifferView.setText(message);
    }

    private static void setTextIfChanged(TextView view, String text) {
        if (!text.contentEquals(view.getText())) view.setText(text);
    }

    private String decodeCached(byte[] data) {
        return AdbTelemetry.decodeCanFrameCached(data, busSumMode);
    }

    private void refreshSummary() {
        if (!canSupported) return;
        OpenFytProtocol.DiagSnapshot d = lastDiag;
        OpenFytProtocol.CanStatus s = lastCan;
        if (s != null) {
            String cfgP = s.cfgProfile < OpenFytProtocol.CAN_PROFILES.length ? OpenFytProtocol.CAN_PROFILES[s.cfgProfile] : String.valueOf(s.cfgProfile);
            String detP = s.detProfile < OpenFytProtocol.CAN_PROFILES.length ? OpenFytProtocol.CAN_PROFILES[s.detProfile] : String.valueOf(s.detProfile);
            String um = s.uartMode < OpenFytProtocol.CAN_UART_MODES.length ? OpenFytProtocol.CAN_UART_MODES[s.uartMode] : String.valueOf(s.uartMode);
            String baudExtra = (s.reqBaud > 0 && s.reqBaud != s.hwBaud)
                    ? String.format(Locale.US, " (req %d%s)", s.reqBaud, s.baudHold ? ", hold" : "")
                    : (s.baudHold ? " (hold)" : "");
            setTextIfChanged(summaryView, String.format(Locale.US,
                    "Protocol 0x%02X%02X (opt %d) · HW %d bps%s (%s) · Profile %s (detected: %s)",
                    s.protoHi, s.protoLo, s.canOpt, s.hwBaud, baudExtra, um, cfgP, detP));
            String vehSummary = String.format(Locale.US, "Veh: %s%s%s%s%s",
                    s.vehValid() ? (s.vehMoving() ? "MOVING" : "STATIONARY") : "no-bridge",
                    s.vehReverse() ? " · REV" : "",
                    s.vehNight() ? " · NIGHT" : "",
                    s.vehDoor() ? " · DOOR" : "",
                    s.baudHold ? " · BAUD-HOLD" : "");
            setTextIfChanged(statsView, String.format(Locale.US,
                    "Frames RX %d · TX %d · Auto-ACKs %d | Dedup %d · Filtered %d\n"
                    + "Drops: RX %d B · SWD-window TX %d B | HWM: DMA %d/512 B · TX %d/512 B\n"
                    + "Last RX age: %d ms · Last valid: %d ms · Last frame (%d B): %s\n%s",
                    s.rxFrames, s.txFrames, s.autoAcks, s.dedupDropped, s.filteredDropped,
                    s.rxDroppedBytes, s.txSwdDropped, s.dmaHwm, s.txHwm,
                    s.lastRxAgeMs, s.lastValidAgeMs, s.lastFrameLen,
                    decodeCached(s.lastFrame), vehSummary));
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
            long activeBaud = (s != null && s.hwBaud > 0) ? s.hwBaud : d.baud;
            diagnosis = "HIGH FRAMING ERRORS (FE=" + d.busFe + "): Check USART2 baud rate (" + activeBaud
                    + " bps) and framing mode. 0x67 raw wire values are 24-bit and RAM-only: use 1200-921600 for safe configuration. "
                    + "On OpenFYT raw zero echoes 0 but programs 38400; unsafe values can disable CAN-box RX until reset.";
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
        setTextIfChanged(diagBanner, diagnosis);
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
