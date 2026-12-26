package org.openfyt.companion;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.Locale;

/**
 * OpenFYT Companion & Route B MCU Updater.
 * Four-tab automotive UI designed for 1280x720 LVDS and 2000x1200 MIPI head units:
 * Dashboard (F0/F2 + FYT status), Policy (F1), Black-Box (F3/F4), Route B Updater (cmd 27 sub 3).
 */
public final class MainActivity extends Activity implements FytServiceClient.Listener, SerialLink.Listener {
    private static final int REQ_PICK_UPDATE = 1001;
    private static final int BG = 0xFF0E1116;
    private static final int CARD = 0xFF171C24;
    private static final int ACCENT = 0xFF2EA043;
    private static final int WARN = 0xFFD29922;
    private static final int DANGER = 0xFFF85149;
    private static final int TEXT = 0xFFE6EDF3;
    private static final int MUTED = 0xFF8B949E;

    private FytServiceClient fyt;
    private SerialLink serial;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private boolean autoTempFeed;

    private TextView headerStatus, dashSummary, dashDiag, blackboxView, featuresView;
    private EditText updatePathInput;
    private TextView updateReportView, updateResultView;
    private Button flashButton;
    private File validatedUpdateFile;

    // Policy inputs
    private EditText inLowOff, inLowOn, inCrankDs, inAccGrace, inFanOn, inFanOff, inUnmuteLag;
    private EditText inAmpOnDs, inAmpOffDs, inTempMuteDs, inBeepMs;
    private EditText inNightFloor, inFadeMs, inKeyTol, inDblClick, inRgbR, inRgbG, inRgbB, inRgbNight;
    private CheckBox cbGamma, cbCrankMute, cbHwRecovery, cbBusCheck, cbAmpAlwaysOn, cbRevMute;

    private final View[] tabPanels = new View[4];
    private final Button[] tabButtons = new Button[4];

    private final Runnable tempPoll = new Runnable() {
        @Override
        public void run() {
            if (!autoTempFeed) return;
            int temp = ThermalReader.readSocTempC();
            if (temp >= 0 && serial.isConnected()) {
                serial.send(OpenFytProtocol.cmdSocTemp(temp));
            }
            ui.postDelayed(this, 5000);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        fyt = new FytServiceClient(this, this);
        serial = new SerialLink(this, this);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        root.setPadding(dp(16), dp(12), dp(16), dp(12));

        TextView title = label("OpenFYT Companion & Route B Updater", 20, TEXT, true);
        headerStatus = label("Connecting to FYT service...", 13, MUTED, false);
        root.addView(title);
        root.addView(headerStatus);

        LinearLayout tabBar = new LinearLayout(this);
        tabBar.setOrientation(LinearLayout.HORIZONTAL);
        tabBar.setPadding(0, dp(10), 0, dp(10));
        String[] names = {"Dashboard", "Policy (F1)", "Black-Box (F3)", "Route B Updater"};
        for (int i = 0; i < 4; i++) {
            final int idx = i;
            Button b = actionBtn(names[i], CARD, v -> showTab(idx));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            lp.setMargins(i == 0 ? 0 : dp(6), 0, 0, 0);
            b.setLayoutParams(lp);
            tabButtons[i] = b;
            tabBar.addView(b);
        }
        root.addView(tabBar);

        tabPanels[0] = buildDashboardTab();
        tabPanels[1] = buildPolicyTab();
        tabPanels[2] = buildBlackboxTab();
        tabPanels[3] = buildUpdaterTab();

        ScrollView scroll = new ScrollView(this);
        LinearLayout contentHost = new LinearLayout(this);
        contentHost.setOrientation(LinearLayout.VERTICAL);
        for (View panel : tabPanels) contentHost.addView(panel);
        scroll.addView(contentHost);
        root.addView(scroll, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        setContentView(root);
        showTab(0);
        fyt.open();
        serial.connectFirstUsb();
    }

    @Override
    protected void onDestroy() {
        autoTempFeed = false;
        ui.removeCallbacks(tempPoll);
        serial.close();
        fyt.close();
        super.onDestroy();
    }

    private void showTab(int index) {
        for (int i = 0; i < 4; i++) {
            tabPanels[i].setVisibility(i == index ? View.VISIBLE : View.GONE);
            tabButtons[i].setBackgroundColor(i == index ? ACCENT : CARD);
        }
    }

    private View buildDashboardTab() {
        LinearLayout box = card();
        dashSummary = mono("MCU version: awaiting com.syu.ms\nHealth (F0): awaiting OpenFYT serial link");
        dashDiag = mono("Diagnostics (F2): awaiting OpenFYT serial link\nSoC thermal zone: " + ThermalReader.readSocTempC() + " C");
        box.addView(label("Live Controller Status", 16, TEXT, true));
        box.addView(dashSummary);
        box.addView(label("Live ADC / GPIO / UART2 Snapshot", 15, TEXT, true));
        box.addView(dashDiag);

        LinearLayout row = hrow();
        row.addView(actionBtn("Poll F0/F2", ACCENT, v -> {
            if (!serial.isConnected()) serial.connectFirstUsb();
            serial.send(OpenFytProtocol.cmdHealth());
            serial.send(OpenFytProtocol.cmdDiag());
            serial.send(OpenFytProtocol.cmdFeatures());
        }));
        row.addView(actionBtn("Toggle 5s SoC Temp Feed", CARD, v -> {
            autoTempFeed = !autoTempFeed;
            ui.removeCallbacks(tempPoll);
            if (autoTempFeed) ui.post(tempPoll);
            headerStatus.setText("SoC thermal feed: " + (autoTempFeed ? "ON (every 5s)" : "OFF"));
        }));
        box.addView(row);

        LinearLayout audioRow = hrow();
        audioRow.addView(actionBtn("Unmute", ACCENT, v -> serial.send(OpenFytProtocol.cmdUnmute())));
        audioRow.addView(actionBtn("Mute Toggle", CARD, v -> serial.send(OpenFytProtocol.cmdMuteToggle())));
        audioRow.addView(actionBtn("AMP ON", ACCENT, v -> serial.send(OpenFytProtocol.cmdAmp(true))));
        audioRow.addView(actionBtn("AMP OFF", DANGER, v -> serial.send(OpenFytProtocol.cmdAmp(false))));
        box.addView(audioRow);

        LinearLayout gainRow = hrow();
        for (int g = 0; g < 4; g++) {
            final int level = g;
            gainRow.addView(actionBtn("Gain " + g, CARD, v -> serial.send(OpenFytProtocol.cmdGain(level))));
        }
        box.addView(gainRow);
        return box;
    }

    private View buildPolicyTab() {
        LinearLayout box = card();
        box.addView(label("OpenFYT Policy Configuration (0xF1)", 16, TEXT, true));
        box.addView(label("All fields default to stock-identical behavior (0 / 255). Changes save to OpenFYT flash log (0x0800E000) after 2s.", 12, MUTED, false));

        inLowOff = fieldRow(box, "Low supply ADC off (0=64)", "0");
        inLowOn = fieldRow(box, "Low supply ADC recover (0=70)", "0");
        inCrankDs = fieldRow(box, "Crank-dip ride-through (0.1s, 0=5)", "20");
        inAccGrace = fieldRow(box, "ACC-off grace delay (s, 0=30)", "30");
        inFanOn = fieldRow(box, "Closed-loop fan ON temp (C, 0=off)", "65");
        inFanOff = fieldRow(box, "Closed-loop fan OFF temp (C)", "55");
        inUnmuteLag = fieldRow(box, "Pop-free unmute lag (0.1s, 0=9)", "9");
        inAmpOnDs = fieldRow(box, "AMP ON -> unmute delay (0.1s, 0=off)", "0");
        inAmpOffDs = fieldRow(box, "Mute -> AMP OFF delay (0.1s, 0=off)", "0");
        inTempMuteDs = fieldRow(box, "01 AA 71 temp-mute (0.1s, 0=29)", "0");
        inBeepMs = fieldRow(box, "Key-beep duration (10ms, 0=60ms)", "0");
        inNightFloor = fieldRow(box, "Headlight night backlight floor (%)", "15");
        inFadeMs = fieldRow(box, "Backlight fade step (10ms, 0=instant)", "2");
        inKeyTol = fieldRow(box, "Steering ADC tolerance (0=25)", "0");
        inDblClick = fieldRow(box, "Steering double-click (0.1s, 0=off)", "5");
        inRgbR = fieldRow(box, "Button RGB Red (0-254, 255=stock)", "255");
        inRgbG = fieldRow(box, "Button RGB Green (0-254)", "255");
        inRgbB = fieldRow(box, "Button RGB Blue (0-254)", "255");
        inRgbNight = fieldRow(box, "Button RGB night dim (%)", "100");

        cbGamma = check("Gamma-corrected backlight (bit 0)");
        cbCrankMute = check("Instant mute during crank dip (bit 1)");
        cbHwRecovery = check("Hardware bootloader chord on boot (bit 2)");
        box.addView(cbGamma);
        box.addView(cbCrankMute);
        box.addView(cbHwRecovery);
        cbBusCheck = check("Drop damaged CAN-box frames (bit 3)");
        box.addView(cbBusCheck);
        cbAmpAlwaysOn = check("Auto-enable external AMP_CON PB13 (bit 4)");
        cbRevMute = check("Hardware mute PB6 in reverse (bit 5)");
        box.addView(cbAmpAlwaysOn);
        box.addView(cbRevMute);

        LinearLayout row = hrow();
        row.addView(actionBtn("Read Policy (F1 00)", CARD, v -> serial.send(OpenFytProtocol.cmdPolicyGet())));
        row.addView(actionBtn("Apply Policy (F1 01)", ACCENT, v -> applyPolicy()));
        row.addView(actionBtn("Reset Stock (F4 01)", DANGER, v -> serial.send(OpenFytProtocol.cmdPolicyReset())));
        box.addView(row);

        LinearLayout audioRow = hrow();
        audioRow.addView(actionBtn("Unmute", ACCENT, v -> serial.send(OpenFytProtocol.cmdUnmute())));
        audioRow.addView(actionBtn("Mute Toggle", CARD, v -> serial.send(OpenFytProtocol.cmdMuteToggle())));
        audioRow.addView(actionBtn("AMP ON", ACCENT, v -> serial.send(OpenFytProtocol.cmdAmp(true))));
        audioRow.addView(actionBtn("AMP OFF", DANGER, v -> serial.send(OpenFytProtocol.cmdAmp(false))));
        box.addView(audioRow);

        LinearLayout gainRow = hrow();
        for (int g = 0; g < 4; g++) {
            final int level = g;
            gainRow.addView(actionBtn("Gain " + g, CARD, v -> serial.send(OpenFytProtocol.cmdGain(level))));
        }
        box.addView(gainRow);
        return box;
    }

    private View buildBlackboxTab() {
        LinearLayout box = card();
        box.addView(label("Crash & Event Black-Box (0xF3 / 0xF4)", 16, TEXT, true));
        featuresView = mono("Features (F4 02): awaiting response");
        blackboxView = mono("Black-Box (F3): awaiting response");
        box.addView(featuresView);
        box.addView(blackboxView);
        box.addView(actionBtn("Clear CAN counters (F4 03)", CARD, v -> serial.send(OpenFytProtocol.cmdCanClear())));
        box.addView(actionBtn("Refresh Black-Box (F3)", ACCENT, v -> {
            serial.send(OpenFytProtocol.cmdFeatures());
            serial.send(OpenFytProtocol.cmdBlackbox());
        }));
        return box;
    }

    private View buildUpdaterTab() {
        LinearLayout box = card();
        box.addView(label("Route B In-Android MCU Updater (cmd 27, sub 3)", 16, TEXT, true));
        box.addView(label(
                "Sends Stm32ud.bin through com.syu.ms main-module command 27 with fixed args {3, 0, 0}. "
                + "Every image is verified (byte sum 0xFF, N32G031 family, vectors, _L7870_, OpenFYT CRC-32) before flashing. "
                + "Never remove power during a write. If an attempt fails, reboot Android before retrying.",
                12, WARN, false));

        updatePathInput = new EditText(this);
        updatePathInput.setText("/sdcard/Stm32ud.bin");
        updatePathInput.setTextColor(TEXT);
        updatePathInput.setHintTextColor(MUTED);
        updatePathInput.setBackgroundColor(BG);
        updatePathInput.setPadding(dp(10), dp(8), dp(10), dp(8));
        box.addView(updatePathInput);

        LinearLayout row = hrow();
        row.addView(actionBtn("Pick Stm32ud.bin", CARD, v -> {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("*/*");
            startActivityForResult(i, REQ_PICK_UPDATE);
        }));
        row.addView(actionBtn("Validate File", ACCENT, v -> validateSelectedPath()));
        box.addView(row);

        updateReportView = mono("No file validated yet.");
        box.addView(updateReportView);

        flashButton = actionBtn("Flash via Route B (Locked until validated)", DANGER, v -> confirmRouteBFlash());
        flashButton.setEnabled(false);
        box.addView(flashButton);

        updateResultView = mono("");
        box.addView(updateResultView);
        return box;
    }

    private void validateSelectedPath() {
        validatedUpdateFile = null;
        flashButton.setEnabled(false);
        flashButton.setText("Flash via Route B (Locked until validated)");
        File f = new File(updatePathInput.getText().toString().trim());
        UpdateValidator.Result res = UpdateValidator.validateFile(f);
        if (!res.valid) {
            updateReportView.setTextColor(DANGER);
            updateReportView.setText("VALIDATION FAILED\n" + res.error);
            return;
        }
        validatedUpdateFile = f;
        StringBuilder sb = new StringBuilder();
        sb.append("VALID N32G031 UPDATE IMAGE\n");
        sb.append("File:    ").append(f.getAbsolutePath()).append('\n');
        sb.append("Size:    ").append(res.totalSize).append(" B (").append(res.blocks).append(" blocks)\n");
        sb.append("Type:    ").append(res.isOpenFyt ? "OpenFYT (CRC-32 verified)" : "Stock FYT").append('\n');
        sb.append("Family:  ").append(res.family).append('\n');
        sb.append("Version: ").append(res.version).append('\n');
        sb.append("SHA-256: ").append(res.sha256);
        for (String w : res.warnings) sb.append("\nWARNING: ").append(w);
        updateReportView.setTextColor(ACCENT);
        updateReportView.setText(sb.toString());
        flashButton.setEnabled(true);
        flashButton.setText("Flash via Route B (cmd 27, sub 3)");
    }

    private void confirmRouteBFlash() {
        if (validatedUpdateFile == null) return;
        EditText confirm = new EditText(this);
        confirm.setHint("Type FLASH MCU");
        confirm.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS);
        new AlertDialog.Builder(this)
                .setTitle("Confirm Route B MCU Write")
                .setMessage("This will write " + validatedUpdateFile.getName()
                        + " to the N32G031 over com.syu.ms (cmd 27, sub 3).\n\n"
                        + "Keep stable power and ACC ON. Type FLASH MCU to proceed:")
                .setView(confirm)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Flash", (d, w) -> {
                    if (!"FLASH MCU".equals(confirm.getText().toString().trim())) {
                        updateResultView.setTextColor(WARN);
                        updateResultView.setText("Cancelled: confirmation text did not match FLASH MCU.");
                        return;
                    }
                    String status = fyt.flashMcuRouteB(validatedUpdateFile);
                    updateResultView.setTextColor(status.startsWith("OK:") ? ACCENT : DANGER);
                    updateResultView.setText(status);
                })
                .show();
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_PICK_UPDATE && res == RESULT_OK && data != null && data.getData() != null) {
            Uri uri = data.getData();
            File staged = new File(getCacheDir(), "Stm32ud.bin");
            try (InputStream in = getContentResolver().openInputStream(uri);
                 FileOutputStream out = new FileOutputStream(staged)) {
                byte[] buf = new byte[4096];
                int n;
                while (in != null && (n = in.read(buf)) > 0) out.write(buf, 0, n);
                updatePathInput.setText(staged.getAbsolutePath());
                validateSelectedPath();
            } catch (Exception e) {
                updateReportView.setTextColor(DANGER);
                updateReportView.setText("Failed to stage selected file: " + e.getMessage());
            }
        }
    }

    private void applyPolicy() {
        int flags = (cbGamma.isChecked() ? OpenFytProtocol.POLICY_GAMMA : 0)
                | (cbCrankMute.isChecked() ? OpenFytProtocol.POLICY_CRANK_MUTE : 0)
                | (cbHwRecovery.isChecked() ? OpenFytProtocol.POLICY_HW_RECOVERY : 0)
                | (cbBusCheck.isChecked() ? OpenFytProtocol.POLICY_BUS_CHECK : 0)
                | (cbAmpAlwaysOn.isChecked() ? OpenFytProtocol.POLICY_AMP_ALWAYS_ON : 0)
                | (cbRevMute.isChecked() ? OpenFytProtocol.POLICY_REV_MUTE : 0);
        int[][] pairs = {
            {0, parseInt(inLowOff, 0)}, {1, parseInt(inLowOn, 0)}, {2, parseInt(inCrankDs, 0)},
            {3, parseInt(inAccGrace, 0)}, {4, parseInt(inFanOn, 0)}, {5, parseInt(inFanOff, 0)},
            {7, parseInt(inUnmuteLag, 0)}, {8, parseInt(inNightFloor, 0)}, {9, parseInt(inFadeMs, 0)},
            {10, parseInt(inKeyTol, 0)}, {11, parseInt(inDblClick, 0)}, {16, flags},
            {17, parseInt(inAmpOnDs, 0)}, {18, parseInt(inAmpOffDs, 0)},
            {19, parseInt(inTempMuteDs, 0)}, {20, parseInt(inBeepMs, 0)}
        };
        for (int[] kv : pairs) serial.send(OpenFytProtocol.cmdPolicySet(kv[0], kv[1]));
        serial.send(OpenFytProtocol.cmdRgb(
                parseInt(inRgbR, 255), parseInt(inRgbG, 255), parseInt(inRgbB, 255), parseInt(inRgbNight, 100)));
        headerStatus.setText("Policy frames sent (saved automatically after 2s)");
    }

    @Override
    public void onFytStatus(String status, boolean connected) {
        headerStatus.setText("FYT: " + status);
        headerStatus.setTextColor(connected ? ACCENT : WARN);
    }

    @Override
    public void onMcuVersion(String version) {
        dashSummary.setText("MCU version (FYT): " + version + "\n" + dashSummary.getText());
    }

    @Override
    public void onMainSignal(int code, String value) {
        // Reflected in header or telemetry as needed
    }

    @Override
    public void onSerialStatus(String status, boolean connected) {
        if (connected) headerStatus.setText(headerStatus.getText() + " | " + status);
    }

    @Override
    public void onFrame(byte[] payload) {
        OpenFytProtocol.HealthReport h = OpenFytProtocol.decodeHealth(payload);
        if (h != null) {
            String st = h.storage < OpenFytProtocol.STORAGE_NAMES.length ? OpenFytProtocol.STORAGE_NAMES[h.storage] : String.valueOf(h.storage);
            String pw = h.power < OpenFytProtocol.POWER_STATES.length ? OpenFytProtocol.POWER_STATES[h.power] : String.valueOf(h.power);
            dashSummary.setText(String.format(Locale.US,
                    "OpenFYT Health (F0): up %ds | power %s | starts %d | faults %d\n"
                    + "Storage: %s | Free stack: %d B | Dropped: %d | Bad RX: %d\n"
                    + "Trial: %s",
                    h.uptimeSeconds, pw, h.boots, h.faults, st, h.stackFree, h.dropped, h.badFrames, h.trialSummary()));
            return;
        }
        OpenFytProtocol.DiagSnapshot d = OpenFytProtocol.decodeDiag(payload);
        if (d != null) {
            String canLine = d.hasCanStats
                    ? String.format(Locale.US, "\nCAN UART2: %d bps | RX %d B | TX %d B | ORE %d FE %d NE %d OVF %d",
                            d.baud, d.busRxBytes, d.busTxBytes, d.busOre, d.busFe, d.busNe, d.busOvf)
                    : "";
            if (d.hasCanTotals) canLine += String.format(Locale.US,
                    "\nCAN totals: RX %d B | queued %d B | sent %d B | dropped RX %d TX %d | damaged %d | TX pin %s",
                    d.canRx, d.canQueued, d.canSent, d.canRxDropped, d.canTxDropped, d.canDamaged, d.canTxPin ? "ON" : "OFF");
            if (d.hasAudioDiag) canLine += String.format(Locale.US,
                    "\nAudio: Gain %d | Mute mask 0x%02X", d.gain, d.muteReason);
            dashDiag.setText(String.format(Locale.US,
                    "Supply ADC: %d | Light ADC: %d | Panel: %d, %d | Knob: %d\n"
                    + "Steering: %d, %d, %d, %d, %d, %d\n"
                    + "ACC: %s | Reverse: %s | Fan: %s | Unmute: %s | AMP: %s | ANT: %s | Backlight: %d%%\n"
                    + "SoC Temp: %d C | UART2 Errors: %d%s",
                    d.supply, d.light, d.panel0, d.panel1, d.knob,
                    d.steering[0], d.steering[1], d.steering[2], d.steering[3], d.steering[4], d.steering[5],
                    d.acc() ? "ON" : "OFF", d.reverse() ? "ON" : "OFF", d.fanOn() ? "ON" : "OFF",
                    d.unmuted() ? "ON" : "MUTE", d.ampOn() ? "ON" : "OFF", d.antOn() ? "ON" : "OFF",
                    d.backlight, d.socTemp, d.busErrors, canLine));
            return;
        }
        OpenFytProtocol.Policy pol = OpenFytProtocol.Policy.decode(payload);
        if (pol != null) {
            inLowOff.setText(String.valueOf(pol.raw[0]));
            inLowOn.setText(String.valueOf(pol.raw[1]));
            inCrankDs.setText(String.valueOf(pol.raw[2]));
            inAccGrace.setText(String.valueOf(pol.raw[3]));
            inFanOn.setText(String.valueOf(pol.raw[4]));
            inFanOff.setText(String.valueOf(pol.raw[5]));
            inUnmuteLag.setText(String.valueOf(pol.raw[7]));
            inAmpOnDs.setText(String.valueOf(pol.raw[17]));
            inAmpOffDs.setText(String.valueOf(pol.raw[18]));
            inTempMuteDs.setText(String.valueOf(pol.raw[19]));
            inBeepMs.setText(String.valueOf(pol.raw[20]));
            inNightFloor.setText(String.valueOf(pol.raw[8]));
            inFadeMs.setText(String.valueOf(pol.raw[9]));
            inKeyTol.setText(String.valueOf(pol.raw[10]));
            inDblClick.setText(String.valueOf(pol.raw[11]));
            inRgbR.setText(String.valueOf(pol.raw[12]));
            inRgbG.setText(String.valueOf(pol.raw[13]));
            inRgbB.setText(String.valueOf(pol.raw[14]));
            inRgbNight.setText(String.valueOf(pol.raw[15]));
            cbGamma.setChecked((pol.raw[16] & OpenFytProtocol.POLICY_GAMMA) != 0);
            cbCrankMute.setChecked((pol.raw[16] & OpenFytProtocol.POLICY_CRANK_MUTE) != 0);
            cbHwRecovery.setChecked((pol.raw[16] & OpenFytProtocol.POLICY_HW_RECOVERY) != 0);
            cbBusCheck.setChecked((pol.raw[16] & OpenFytProtocol.POLICY_BUS_CHECK) != 0);
            cbAmpAlwaysOn.setChecked((pol.raw[16] & OpenFytProtocol.POLICY_AMP_ALWAYS_ON) != 0);
            cbRevMute.setChecked((pol.raw[16] & OpenFytProtocol.POLICY_REV_MUTE) != 0);
            return;
        }
        OpenFytProtocol.BlackboxLog bb = OpenFytProtocol.decodeBlackbox(payload);
        if (bb != null) {
            StringBuilder sb = new StringBuilder();
            sb.append(String.format(Locale.US, "Last Fault PC: 0x%08X | LR: 0x%08X | UART2 Errors: %d\nEvents (%d):\n",
                    bb.faultPc, bb.faultLr, bb.busErrors, bb.events.size()));
            for (OpenFytProtocol.EventEntry e : bb.events) {
                sb.append(String.format(Locale.US, "  [%5ds] %-14s arg=%d\n", e.uptimeS, e.name(), e.arg));
            }
            blackboxView.setText(sb.toString());
            return;
        }
        OpenFytProtocol.FeatureInfo fi = OpenFytProtocol.decodeFeatures(payload);
        if (fi != null) {
            featuresView.setText(String.format(Locale.US, "Feature Mask: 0x%08X | Version: %s", fi.mask, fi.version));
        }
    }

    // --- UI helpers ---
    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }
    private LinearLayout card() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setBackgroundColor(CARD);
        l.setPadding(dp(14), dp(12), dp(14), dp(12));
        return l;
    }
    private LinearLayout hrow() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setPadding(0, dp(8), 0, dp(4));
        return l;
    }
    private TextView label(String text, int sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(null, Typeface.BOLD);
        t.setPadding(0, dp(4), 0, dp(4));
        return t;
    }
    private TextView mono(String text) {
        TextView t = label(text, 12, TEXT, false);
        t.setTypeface(Typeface.MONOSPACE);
        t.setBackgroundColor(BG);
        t.setPadding(dp(10), dp(8), dp(10), dp(8));
        return t;
    }
    private Button actionBtn(String text, int bg, View.OnClickListener onClick) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextColor(Color.WHITE);
        b.setBackgroundColor(bg);
        b.setAllCaps(false);
        b.setPadding(dp(12), dp(8), dp(12), dp(8));
        b.setOnClickListener(onClick);
        return b;
    }
    private EditText fieldRow(LinearLayout parent, String caption, String def) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView l = label(caption, 13, TEXT, false);
        l.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        EditText e = new EditText(this);
        e.setText(def);
        e.setTextColor(TEXT);
        e.setBackgroundColor(BG);
        e.setInputType(InputType.TYPE_CLASS_NUMBER);
        e.setPadding(dp(8), dp(4), dp(8), dp(4));
        e.setLayoutParams(new LinearLayout.LayoutParams(dp(90), LinearLayout.LayoutParams.WRAP_CONTENT));
        row.addView(l);
        row.addView(e);
        parent.addView(row);
        return e;
    }
    private CheckBox check(String caption) {
        CheckBox cb = new CheckBox(this);
        cb.setText(caption);
        cb.setTextColor(TEXT);
        return cb;
    }
    private static int parseInt(EditText e, int fallback) {
        try { return Integer.parseInt(e.getText().toString().trim()); }
        catch (Exception ignored) { return fallback; }
    }
}
