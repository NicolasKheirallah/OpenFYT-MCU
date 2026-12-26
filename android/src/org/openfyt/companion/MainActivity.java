package org.openfyt.companion;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.graphics.Insets;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;

/**
 * OpenFYT Companion & Route B Updater — First-Party Material 3 Automotive Shell.
 *
 * Uses a left-hand Material 3 Navigation Rail for wide 1280x720 / 2000x1200 head units,
 * clean top app bar with contextual Refresh action and live FYT/USB-UART status chips,
 * edge-to-edge WindowInsets, Material Fade-Through transitions, and a floating Snackbar.
 */
public final class MainActivity extends Activity implements FytServiceClient.Listener, SerialLink.Listener {
    private static final int REQ_PICK_UPDATE = 1001;

    private static final String[] DEST_TITLES = {
        "MCU Dashboard", "Policy Tuning", "Crash Black-Box", "Route B Updater"
    };
    private static final String[] RAIL_LABELS = {
        "Dashboard", "Policy", "Black-Box", "Updater"
    };
    private static final int[] RAIL_ICONS = {
        R.drawable.ic_nav_dashboard,
        R.drawable.ic_nav_tune,
        R.drawable.ic_nav_blackbox,
        R.drawable.ic_nav_update
    };

    private FytServiceClient fyt;
    private SerialLink serial;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private boolean autoPoll;
    private boolean benchKeepAlive;
    private int activeTab = 0;

    private TextView screenTitle;
    private M3Components.StatusChip fytChip, serialChip;
    private LinearLayout topRefreshBtn;
    private final M3Components.RailItem[] railItems = new M3Components.RailItem[4];
    private final View[] panels = new View[4];
    private ScrollView contentScroll;
    private M3Components.Snackbar snackbar;

    private DashboardScreen dashboardScreen;
    private PolicyScreen policyScreen;
    private BlackboxScreen blackboxScreen;
    private UpdaterScreen updaterScreen;

    private final Runnable livePoll = new Runnable() {
        @Override
        public void run() {
            if (!autoPoll) return;
            if (serial.isConnected()) {
                serial.send(OpenFytProtocol.cmdHealth());
                serial.send(OpenFytProtocol.cmdDiag());
            }
            ui.postDelayed(this, 2000);
        }
    };

    private final Runnable keepAliveTask = new Runnable() {
        @Override
        public void run() {
            if (!benchKeepAlive) return;
            if (serial.isConnected()) {
                serial.send(OpenFytProtocol.cmdKeepAlive());
            }
            ui.postDelayed(this, 2000);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        configureEdgeToEdge();

        fyt = new FytServiceClient(this, this);
        serial = SerialLink.shared(this);
        serial.setListener(this);

        FrameLayout windowRoot = new FrameLayout(this);
        windowRoot.setBackgroundColor(M3Tokens.SURFACE);

        LinearLayout shell = new LinearLayout(this);
        shell.setOrientation(LinearLayout.HORIZONTAL);
        shell.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        shell.addView(buildNavigationRail());

        LinearLayout mainCol = new LinearLayout(this);
        mainCol.setOrientation(LinearLayout.VERTICAL);
        mainCol.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        mainCol.setBackgroundColor(M3Tokens.SURFACE);

        mainCol.addView(buildTopAppBar());
        mainCol.addView(M3Components.hairlineDivider(this));

        buildScreens();

        contentScroll = new ScrollView(this);
        contentScroll.setFillViewport(true);
        contentScroll.setClipToPadding(false);
        int pad = M3Tokens.dp(this, M3Tokens.SP_20);
        contentScroll.setPadding(pad, M3Tokens.dp(this, M3Tokens.SP_16), pad, M3Tokens.dp(this, M3Tokens.SP_24));
        LinearLayout host = new LinearLayout(this);
        host.setOrientation(LinearLayout.VERTICAL);
        for (View p : panels) host.addView(p);
        contentScroll.addView(host);
        mainCol.addView(contentScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        shell.addView(mainCol);
        windowRoot.addView(shell);

        snackbar = new M3Components.Snackbar(this);
        FrameLayout.LayoutParams slp = new FrameLayout.LayoutParams(
                M3Tokens.dp(this, 420), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.END);
        slp.rightMargin = M3Tokens.dp(this, 24);
        slp.bottomMargin = M3Tokens.dp(this, 20);
        snackbar.root.setLayoutParams(slp);
        windowRoot.addView(snackbar.root);

        windowRoot.setOnApplyWindowInsetsListener((v, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                Insets s = insets.getInsets(
                        WindowInsets.Type.systemBars()
                        | WindowInsets.Type.displayCutout()
                        | WindowInsets.Type.ime());
                shell.setPadding(s.left, s.top, s.right, s.bottom);
            } else {
                @SuppressWarnings("deprecation")
                int l = insets.getSystemWindowInsetLeft();
                @SuppressWarnings("deprecation")
                int t = insets.getSystemWindowInsetTop();
                @SuppressWarnings("deprecation")
                int r = insets.getSystemWindowInsetRight();
                @SuppressWarnings("deprecation")
                int b = insets.getSystemWindowInsetBottom();
                shell.setPadding(l, t, r, b);
            }
            return insets;
        });

        setContentView(windowRoot);
        selectDestination(0, false);

        fyt.open();
        serial.connectFirstUsb();
    }

    private void configureEdgeToEdge() {
        Window w = getWindow();
        if (w != null) {
            w.setStatusBarColor(M3Tokens.SURFACE_CONTAINER_LOW);
            w.setNavigationBarColor(M3Tokens.SURFACE_CONTAINER_LOW);
        }
    }

    private LinearLayout buildNavigationRail() {
        LinearLayout rail = new LinearLayout(this);
        rail.setOrientation(LinearLayout.VERTICAL);
        rail.setGravity(Gravity.CENTER_HORIZONTAL);
        rail.setBackgroundColor(M3Tokens.SURFACE_CONTAINER_LOW);
        rail.setLayoutParams(new LinearLayout.LayoutParams(M3Tokens.dp(this, 88), ViewGroup.LayoutParams.MATCH_PARENT));
        rail.setPadding(0, M3Tokens.dp(this, 16), 0, M3Tokens.dp(this, 16));

        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.ic_openfyt);
        logo.setContentDescription("OpenFYT Companion");
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(M3Tokens.dp(this, 40), M3Tokens.dp(this, 40));
        llp.bottomMargin = M3Tokens.dp(this, 20);
        logo.setLayoutParams(llp);
        rail.addView(logo);

        for (int i = 0; i < 4; i++) {
            final int idx = i;
            railItems[i] = new M3Components.RailItem(this, RAIL_LABELS[i], RAIL_ICONS[i], v -> selectDestination(idx, true));
            rail.addView(railItems[i].root);
            if (i < 3) M3Components.addGap(this, rail, 6);
        }

        View spacer = new View(this);
        spacer.setLayoutParams(new LinearLayout.LayoutParams(1, 0, 1f));
        rail.addView(spacer);

        TextView badge = M3Components.tabularText(this, "L7870", M3Tokens.TYPE_LABEL_SM, M3Tokens.ON_SURFACE_VARIANT, true);
        badge.setBackground(M3Components.roundedShape(this, M3Tokens.SURFACE_CONTAINER_HIGH, M3Tokens.R_PILL, 0, 0));
        badge.setPadding(M3Tokens.dp(this, 10), M3Tokens.dp(this, 4), M3Tokens.dp(this, 10), M3Tokens.dp(this, 4));
        rail.addView(badge);
        return rail;
    }

    private LinearLayout buildTopAppBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(M3Tokens.SURFACE);
        int px = M3Tokens.dp(this, M3Tokens.SP_20);
        int py = M3Tokens.dp(this, M3Tokens.SP_12);
        bar.setPadding(px, py, px, py);

        screenTitle = M3Components.text(this, DEST_TITLES[0], M3Tokens.TYPE_HEADLINE_MD, M3Tokens.ON_SURFACE, true);
        screenTitle.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        bar.addView(screenTitle);

        fytChip = new M3Components.StatusChip(this, R.drawable.ic_warning, "FYT: Connecting",
                M3Tokens.WARNING_CONTAINER, M3Tokens.ON_WARNING_CONTAINER);
        bar.addView(fytChip.root);
        M3Components.addGap(this, bar, 8);

        serialChip = new M3Components.StatusChip(this, 0, "USB-UART: Idle",
                M3Tokens.SURFACE_CONTAINER_HIGH, M3Tokens.ON_SURFACE_VARIANT);
        serialChip.root.setClickable(true);
        serialChip.root.setFocusable(true);
        serialChip.root.setOnClickListener(v -> {
            serial.connectFirstUsb();
            snackbar.show(serial.isConnected() ? "USB-UART link active" : "Scanning for USB-UART adapter…", null, null);
        });
        bar.addView(serialChip.root);
        M3Components.addGap(this, bar, 10);

        topRefreshBtn = M3Components.tonalButton(this, "Refresh", R.drawable.ic_refresh, v -> pollTelemetry());
        topRefreshBtn.setMinimumHeight(M3Tokens.dp(this, 40));
        topRefreshBtn.setPadding(M3Tokens.dp(this, 14), M3Tokens.dp(this, 6), M3Tokens.dp(this, 14), M3Tokens.dp(this, 6));
        bar.addView(topRefreshBtn);
        return bar;
    }

    private void pollTelemetry() {
        if (!serial.isConnected()) serial.connectFirstUsb();
        boolean ok = serial.send(OpenFytProtocol.cmdHealth());
        serial.send(OpenFytProtocol.cmdDiag());
        serial.send(OpenFytProtocol.cmdFeatures());
        snackbar.show(ok ? "Refreshed MCU health, diagnostics, and firmware info"
                : "No USB-UART adapter connected — operating in FYT service mode", null, null);
    }

    private void buildScreens() {
        dashboardScreen = new DashboardScreen(this, new DashboardScreen.Actions() {
            @Override
            public void onPollNow() {
                pollTelemetry();
            }

            @Override
            public void onToggleAutoPoll(boolean enabled) {
                autoPoll = enabled;
                ui.removeCallbacks(livePoll);
                if (autoPoll) {
                    if (!serial.isConnected()) serial.connectFirstUsb();
                    ui.post(livePoll);
                }
                snackbar.show("Live telemetry auto-poll " + (autoPoll ? "enabled (2s)" : "paused"), null, null);
            }

            @Override
            public void onToggleBenchKeepAlive(boolean enabled) {
                benchKeepAlive = enabled;
                ui.removeCallbacks(keepAliveTask);
                if (benchKeepAlive) {
                    if (!serial.isConnected()) serial.connectFirstUsb();
                    ui.post(keepAliveTask);
                }
                snackbar.show("Bench keep-alive " + (benchKeepAlive ? "enabled (2s)" : "disabled"), null, null);
            }

            @Override
            public void onToggleTempFeed(boolean enabled) {
                if (enabled) {
                    if (Build.VERSION.SDK_INT >= 33
                            && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                        requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 1002);
                    }
                    ThermalFeedService.start(MainActivity.this);
                    snackbar.show("Background SoC thermal feed started (5s interval)", null, null);
                } else {
                    ThermalFeedService.stop(MainActivity.this);
                    snackbar.show("Background SoC thermal feed stopped", null, null);
                }
            }

            @Override
            public void onAudioMuteChanged(boolean muted) {
                byte[] cmd = muted ? OpenFytProtocol.cmdMuteToggle() : OpenFytProtocol.cmdUnmute();
                sendAudioCmd(cmd, muted ? "Speaker output muted" : "Speaker output unmuted");
            }

            @Override
            public void onAmpChanged(boolean on) {
                sendAudioCmd(OpenFytProtocol.cmdAmp(on), on ? "External amplifier enabled" : "External amplifier turned off");
            }

            @Override
            public void onAntennaChanged(boolean on) {
                sendAudioCmd(OpenFytProtocol.cmdAntenna(on), on ? "Antenna power enabled" : "Antenna power turned off");
            }

            @Override
            public void onFanChanged(boolean on) {
                sendAudioCmd(OpenFytProtocol.cmdFan(on), on ? "Manual cooling fan ON" : "Manual cooling fan OFF");
            }

            @Override
            public void onKeyBeepChanged(boolean enabled) {
                sendAudioCmd(OpenFytProtocol.cmdKeyBeep(enabled), enabled ? "Key-beep buzzer enabled" : "Key-beep buzzer muted");
            }

            @Override
            public void onGainChanged(int gain) {
                sendAudioCmd(OpenFytProtocol.cmdGain(gain), "Hardware audio gain set to G" + gain);
            }

            @Override
            public void onBrightnessChanged(int percent) {
                sendAudioCmd(OpenFytProtocol.cmdBrightness(percent), "Display backlight set to " + percent + "%");
            }

            @Override
            public void onCopyDiagnostics(String report) {
                copyToClipboard("OpenFYT Diagnostics", report);
            }
        });

        policyScreen = new PolicyScreen(this, new PolicyScreen.Actions() {
            @Override
            public void onReadPolicy() {
                boolean ok = serial.send(OpenFytProtocol.cmdPolicyGet());
                snackbar.show(ok ? "Reading live policy from MCU" : "Connect USB-UART to read live policy", null, null);
            }

            @Override
            public void onApplyPolicy(int[][] kvPairs, int r, int g, int b, int nightPct) {
                boolean any = false;
                for (int[] kv : kvPairs) any |= serial.send(OpenFytProtocol.cmdPolicySet(kv[0], kv[1]));
                any |= serial.send(OpenFytProtocol.cmdRgb(r, g, b, nightPct));
                snackbar.show(any ? "Policy applied — MCU saves to flash in 2s"
                        : "No USB-UART link — connect adapter to write policy", null, null);
            }

            @Override
            public void onResetStock() {
                boolean ok = serial.send(OpenFytProtocol.cmdPolicyReset());
                snackbar.show(ok ? "Stock policy restored on MCU" : "No USB-UART link — cannot reset policy", null, null);
            }

            @Override
            public void onPolicyValidationError(String error) {
                snackbar.show("Invalid policy: " + error, null, null);
            }
        });

        blackboxScreen = new BlackboxScreen(this, new BlackboxScreen.Actions() {
            @Override
            public void onRefreshBlackbox() {
                serial.send(OpenFytProtocol.cmdFeatures());
                boolean ok = serial.send(OpenFytProtocol.cmdBlackbox());
                snackbar.show(ok ? "Fetched latest Black-Box log" : "Connect USB-UART to fetch Black-Box log", null, null);
            }

            @Override
            public void onClearCanCounters() {
                boolean ok = serial.send(OpenFytProtocol.cmdCanClear());
                snackbar.show(ok ? "CAN & UART2 bus counters reset" : "Connect USB-UART to reset bus counters", null, null);
            }

            @Override
            public void onCopyBlackbox(String report) {
                copyToClipboard("OpenFYT Black-Box", report);
            }
        });

        updaterScreen = new UpdaterScreen(this, new UpdaterScreen.Actions() {
            @Override
            public void onPickFile() {
                Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("*/*");
                startActivityForResult(i, REQ_PICK_UPDATE);
            }

            @Override
            public String onExecuteRouteBFlash(File validatedFile) {
                return fyt.flashMcuRouteB(validatedFile);
            }

            @Override
            public void onNotify(String message) {
                snackbar.show(message, null, null);
            }
        });

        panels[0] = dashboardScreen.root;
        panels[1] = policyScreen.root;
        panels[2] = blackboxScreen.root;
        panels[3] = updaterScreen.root;
    }

    private void copyToClipboard(String label, String text) {
        ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText(label, text));
            snackbar.show(label + " copied to clipboard", null, null);
        }
    }

    private void sendAudioCmd(byte[] frame, String okMsg) {
        boolean ok = serial.send(frame);
        snackbar.show(ok ? okMsg : "USB-UART not connected", null, null);
    }

    private void selectDestination(int index, boolean animate) {
        activeTab = index;
        screenTitle.setText(DEST_TITLES[index]);
        topRefreshBtn.setVisibility(index == 0 ? View.VISIBLE : View.GONE);
        for (int i = 0; i < 4; i++) {
            railItems[i].setActive(i == index, animate);
            panels[i].setVisibility(i == index ? View.VISIBLE : View.GONE);
        }
        contentScroll.scrollTo(0, 0);
        if (animate) {
            M3Components.animateFadeThrough(this, panels[index]);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (dashboardScreen != null) {
            dashboardScreen.setTempFeedChecked(ThermalFeedService.isRunning());
        }
    }

    @Override
    protected void onDestroy() {
        autoPoll = false;
        benchKeepAlive = false;
        ui.removeCallbacks(livePoll);
        ui.removeCallbacks(keepAliveTask);
        serial.setListener(null);
        if (!ThermalFeedService.isRunning()) {
            serial.close();
        }
        fyt.close();
        super.onDestroy();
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
                updaterScreen.setPathAndValidate(staged.getAbsolutePath());
            } catch (Exception e) {
                snackbar.show("Failed to stage file: " + e.getMessage(), null, null);
            }
        }
    }

    @Override
    public void onFytStatus(String status, boolean connected) {
        fytChip.update(this,
                connected ? R.drawable.ic_check_circle : R.drawable.ic_warning,
                connected ? "FYT: Ready" : "FYT: Offline",
                connected ? M3Tokens.SUCCESS_CONTAINER : M3Tokens.WARNING_CONTAINER,
                connected ? M3Tokens.ON_SUCCESS_CONTAINER : M3Tokens.ON_WARNING_CONTAINER);
        fytChip.root.setContentDescription(status);
        updaterScreen.updateFytReady(connected);
    }

    @Override
    public void onMcuVersion(String version) {
        dashboardScreen.updateMcuVersion(version);
    }

    @Override
    public void onMainSignal(int code, String value) {
        dashboardScreen.updateMainSignal(code, value);
    }

    @Override
    public void onSerialStatus(String status, boolean connected) {
        serialChip.update(this,
                connected ? R.drawable.ic_check_circle : 0,
                connected ? "USB-UART: 115200" : "USB-UART: Idle",
                connected ? M3Tokens.TERTIARY_CONTAINER : M3Tokens.SURFACE_CONTAINER_HIGH,
                connected ? M3Tokens.ON_TERTIARY_CONTAINER : M3Tokens.ON_SURFACE_VARIANT);
        serialChip.root.setContentDescription(status);
    }

    @Override
    public void onFrame(byte[] payload) {
        OpenFytProtocol.HealthReport h = OpenFytProtocol.decodeHealth(payload);
        if (h != null) {
            dashboardScreen.updateHealth(h);
            return;
        }
        OpenFytProtocol.DiagSnapshot d = OpenFytProtocol.decodeDiag(payload);
        if (d != null) {
            dashboardScreen.updateDiag(d);
            updaterScreen.updateDiag(d);
            return;
        }
        OpenFytProtocol.Policy pol = OpenFytProtocol.Policy.decode(payload);
        if (pol != null) {
            policyScreen.loadPolicy(pol);
            return;
        }
        OpenFytProtocol.BlackboxLog bb = OpenFytProtocol.decodeBlackbox(payload);
        if (bb != null) {
            blackboxScreen.updateBlackbox(bb);
            return;
        }
        OpenFytProtocol.FeatureInfo fi = OpenFytProtocol.decodeFeatures(payload);
        if (fi != null) {
            blackboxScreen.updateFeatures(fi);
        }
    }
}
