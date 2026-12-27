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
 * OpenFYT Companion & Route B Updater — Material 3 Shell.
 *
 * Uses a left-hand Material 3 Navigation Rail for wide 1280x720 / 2000x1200 head units,
 * clean top app bar with contextual Refresh action and live FYT/USB-UART status chips,
 * edge-to-edge WindowInsets, Material Fade-Through transitions, and a floating Snackbar.
 */
public final class MainActivity extends Activity implements FytServiceClient.Listener, SerialLink.Listener {
    private static final int REQ_PICK_UPDATE = 1001;
    private static final int REQ_NOTIFY = 1002;
    static volatile boolean alive;

    private static final String[] DEST_TITLES = {
        "MCU Dashboard", "Policy Tuning", "Audio & Amplifier", "Crash Black-Box", "Route B Updater", "CAN Bus"
    };
    private static final String[] RAIL_LABELS = {
        "Dashboard", "Policy", "Audio", "Black-Box", "Updater", "CAN Bus"
    };
    private static final int[] RAIL_ICONS = {
        R.drawable.ic_nav_dashboard,
        R.drawable.ic_nav_tune,
        R.drawable.ic_nav_audio,
        R.drawable.ic_nav_blackbox,
        R.drawable.ic_nav_update,
        R.drawable.ic_nav_dashboard
    };

    private FytServiceClient fyt;
    private SerialLink serial;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private boolean autoPoll;
    private boolean benchKeepAlive;
    private int activeTab = 0;
    private volatile String currentMcuVersion;

    private TextView screenTitle;
    private M3Components.StatusChip fytChip, serialChip;
    private LinearLayout topRefreshBtn;
    private final M3Components.RailItem[] railItems = new M3Components.RailItem[6];
    private final View[] panels = new View[6];
    private ScrollView contentScroll;
    private M3Components.Snackbar snackbar;

    private DashboardScreen dashboardScreen;
    private PolicyScreen policyScreen;
    private AudioScreen audioScreen;
    private AudioControl audio;
    private BlackboxScreen blackboxScreen;
    private UpdaterScreen updaterScreen;
    private CanBusScreen canBusScreen;

    private final Runnable livePoll = new Runnable() {
        @Override
        public void run() {
            if (!autoPoll) return;
            if (serial.isConnected()) {
                serial.send(OpenFytProtocol.cmdHealth());
                serial.send(OpenFytProtocol.cmdDiag());
                serial.send(OpenFytProtocol.cmdStatus());
                serial.send(OpenFytProtocol.cmdCanStatus());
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
        boolean night = (getResources().getConfiguration().uiMode
                & android.content.res.Configuration.UI_MODE_NIGHT_MASK) != android.content.res.Configuration.UI_MODE_NIGHT_NO;
        setTheme(night ? android.R.style.Theme_Material_NoActionBar : android.R.style.Theme_Material_Light_NoActionBar);
        M3Tokens.apply(night);
        super.onCreate(savedInstanceState);
        alive = true;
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
        android.content.SharedPreferences saved = getPreferences(MODE_PRIVATE);
        selectDestination(Math.max(0, Math.min(4, saved.getInt("tab", 0))), false);
        autoPoll = saved.getBoolean("autoPoll", false);
        benchKeepAlive = savedInstanceState != null && savedInstanceState.getBoolean("keepAlive");
        dashboardScreen.restoreSwitches(autoPoll, benchKeepAlive);
        if (autoPoll) ui.post(livePoll);
        if (benchKeepAlive) ui.post(keepAliveTask);
        if (saved.getBoolean("tempFeed", false) && BootReceiver.enabled(this)) ThermalFeedService.start(this);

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

        for (int i = 0; i < 6; i++) {
            final int idx = i;
            railItems[i] = new M3Components.RailItem(this, RAIL_LABELS[i], RAIL_ICONS[i], v -> selectDestination(idx, true));
            rail.addView(railItems[i].root);
            if (i < 5) M3Components.addGap(this, rail, 4);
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
        serialChip.root.setMinimumHeight(M3Tokens.dp(this, 56));
        serialChip.root.setFocusable(true);
        serialChip.root.setOnClickListener(v -> {
            serial.connectFirstUsb();
            snackbar.show(serial.isConnected() ? "USB-UART link active" : "Scanning for USB-UART adapter…", null, null);
        });
        bar.addView(serialChip.root);
        M3Components.addGap(this, bar, 10);

        topRefreshBtn = M3Components.tonalButton(this, "Refresh", R.drawable.ic_refresh, v -> pollTelemetry());
        topRefreshBtn.setMinimumHeight(M3Tokens.dp(this, 56));
        topRefreshBtn.setPadding(M3Tokens.dp(this, 14), M3Tokens.dp(this, 6), M3Tokens.dp(this, 14), M3Tokens.dp(this, 6));
        bar.addView(topRefreshBtn);
        return bar;
    }

    private void pollTelemetry() {
        if (!serial.isConnected()) serial.connectFirstUsb();
        boolean ok = serial.send(OpenFytProtocol.cmdHealth());
        serial.send(OpenFytProtocol.cmdDiag());
        serial.send(OpenFytProtocol.cmdFeatures());
        serial.send(OpenFytProtocol.cmdStatus());
        serial.send(OpenFytProtocol.cmdCanStatus());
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
                    getPreferences(MODE_PRIVATE).edit().putBoolean("tempFeed", true).apply();
                    BootReceiver.setEnabled(MainActivity.this, true);
                    if (Build.VERSION.SDK_INT >= 33
                            && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                        requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, REQ_NOTIFY);
                        return;   // Started from onRequestPermissionsResult.
                    }
                    ThermalFeedService.start(MainActivity.this);
                    snackbar.show("Background SoC thermal feed started (5s interval)", null, null);
                } else {
                    BootReceiver.setEnabled(MainActivity.this, false);
                    ThermalFeedService.stop(MainActivity.this);
                    snackbar.show("Background SoC thermal feed stopped", null, null);
                }
            }

            @Override
            public void onAudioMuteChanged(boolean muted) {
                audio.mute(muted);
            }

            @Override
            public void onLegacyMuteToggle() {
                audio.toggle();
            }

            @Override
            public void onAmpChanged(boolean on) {
                audio.line(true, on);
            }

            @Override
            public void onAntennaChanged(boolean on) {
                audio.line(false, on);
            }

            @Override
            public void onFanChanged(boolean on) {
                sendPlain(OpenFytProtocol.cmdFan(on));
            }

            @Override
            public void onKeyBeepChanged(boolean enabled) {
                audio.beep(enabled);
            }

            @Override
            public void onGainChanged(int gain) {
                audio.gain(gain);
            }

            @Override
            public void onBrightnessChanged(int percent) {
                sendPlain(OpenFytProtocol.cmdBrightness(percent));
            }

            @Override
            public void onCopyDiagnostics(String report) {
                copyToClipboard("OpenFYT Diagnostics", report);
            }
        });

        policyScreen = new PolicyScreen(this, new PolicyScreen.Actions() {
            @Override
            public void onReadPolicy() {
                if (write != null) return;
                boolean ok = serial.send(OpenFytProtocol.cmdPolicyGet());
                snackbar.show(ok ? "Reading live policy from MCU" : "Connect USB-UART to read live policy", null, null);
            }

            @Override
            public void onApplyPolicy(int[] values) {
                beginWrite(Write.APPLY, values);
            }

            @Override
            public void onResetStock() {
                beginWrite(Write.RESET, OpenFytProtocol.Policy.defaults().raw);
            }

            @Override
            public void onRestoreBackup() {
                String saved = getPreferences(MODE_PRIVATE).getString("policy", null);
                if (saved == null) {
                    snackbar.show("No local backup yet", null, null);
                    return;
                }
                try {
                    org.json.JSONArray bytes = new org.json.JSONObject(saved).getJSONArray("bytes");
                    int[] values = new int[24];
                    for (int i = 0; i < values.length; i++) values[i] = bytes.getInt(i);
                    beginWrite(Write.PREVIEW, values);
                } catch (org.json.JSONException e) {
                    snackbar.show("Invalid backup", null, null);
                }
            }

            @Override
            public void onPolicyValidationError(String error) {
                snackbar.show("Invalid policy: " + error, null, null);
            }
        });

        audio = new AudioControl(new AudioControl.Port() {
            @Override public boolean send(byte[] frame) { return serial.send(frame); }
            @Override public void later(Runnable task, int ms) { ui.postDelayed(() -> { if (alive) task.run(); }, ms); }
            @Override public void beep(Boolean enabled) { dashboardScreen.setBeep(enabled); }

            @Override
            public void status(String message, boolean busy) {
                dashboardScreen.audioBusy(busy);
                if (message != null) snackbar.show(message, null, null);
            }

            @Override
            public void invalidate() {
                dashboardScreen.clearAudio();
                audioScreen.updateDiag(null);
            }
        });
        audioScreen = new AudioScreen(this, new AudioScreen.Actions() {
            @Override
            public void onAudioRefresh() {
                if (!serial.isConnected()) serial.connectFirstUsb();
                boolean ok = serial.send(OpenFytProtocol.cmdDiag());
                if (ok) readAudio();
                snackbar.show(ok ? "Reading audio state" : "Connect USB-UART to read the audio state", null, null);
            }

            @Override
            public void onAudioApply(int[] baseline, int[] edited) {
                if (baseline == null) return;
                audioBaseline = baseline;
                beginWrite(Write.AUDIO, edited);
            }

            @Override
            public void onAudioProfile(String name) {
                int[] policy = policyScreen.baseline();
                if (policy == null || audioScreen.synced() == null) {
                    snackbar.show("Refresh first", null, null);
                    return;
                }
                writeBoth(AudioData.profilePolicy(name, policy), AudioData.profileOptions(name));
            }

            @Override
            public void onAudioClearStats() { serial.send(AudioData.cmdStats(true)); }

            @Override
            public void onAudioCopy(String report) { copyToClipboard("OpenFYT audio report", report); }

            @Override
            public void onAudioBackup() {
                int[] policy = policyScreen.baseline(), options = audioScreen.synced();
                if (policy == null || options == null) snackbar.show("Refresh first", null, null);
                else copyToClipboard("OpenFYT audio backup", AudioData.backup(policy, options));
            }

            @Override
            public void onAudioRestore() {
                ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                ClipData clip = cm == null ? null : cm.getPrimaryClip();
                CharSequence text = clip == null || clip.getItemCount() == 0 ? null : clip.getItemAt(0).getText();
                int[][] saved = AudioData.restore(text == null ? null : text.toString());
                if (saved == null) {
                    snackbar.show("The clipboard holds no valid audio backup", null, null);
                    return;
                }
                new android.app.AlertDialog.Builder(MainActivity.this).setTitle("Restore this backup?")
                        .setMessage("Replaces all policy values and audio options on the controller.")
                        .setNegativeButton("Cancel", null)
                        .setPositiveButton("Restore", (d, w) -> writeBoth(saved[0], saved[1])).show();
            }

            @Override
            public boolean onAudioTestStep(byte[] frame) {
                boolean ok = serial.send(frame);
                if (ok) ui.postDelayed(liveRefresh, 350);
                return ok;
            }
        });

        blackboxScreen = new BlackboxScreen(this, new BlackboxScreen.Actions() {
            @Override
            public void onRefreshBlackbox() {
                serial.send(OpenFytProtocol.cmdFeatures());
                boolean ok = serial.send(OpenFytProtocol.cmdBlackbox());
                snackbar.show(ok ? "Requested latest Black-Box log" : "Connect USB-UART to fetch Black-Box log", null, null);
            }

            @Override
            public void onClearCanCounters() {
                beginWrite(Write.CLEAR, null);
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
            public void onCheckGitHubReleases() {
                updaterScreen.setReleaseChecking(true);
                final String appVer = appVersionName();
                final String mcuVer = currentMcuVersion;
                new Thread(() -> {
                    try {
                        GitHubReleaseChecker.CheckResult res = GitHubReleaseChecker.checkLatest(appVer, mcuVer);
                        ui.post(() -> {
                            if (!alive) return;
                            updaterScreen.setReleaseResult(res, appVer);
                            snackbar.show(res.firmwareAsset != null
                                    ? "Found " + res.firmwareAsset.name + " in " + res.latestFirmware.tagName
                                    : (res.companionUpdateAvailable ? "Newer Companion release available on GitHub" : "Checked GitHub Releases"),
                                    null, null);
                        });
                    } catch (Exception e) {
                        ui.post(() -> {
                            if (!alive) return;
                            String msg = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
                            updaterScreen.setReleaseError(msg);
                            snackbar.show("GitHub check failed: " + msg, null, null);
                        });
                    }
                }, "OpenFYT-GitHubCheck").start();
            }

            @Override
            public void onDownloadGitHubFirmware(GitHubReleaseChecker.Asset asset) {
                updaterScreen.setDownloadingFirmware(true);
                snackbar.show("Downloading " + asset.name + "…", null, null);
                new Thread(() -> {
                    try {
                        byte[] bytes = GitHubReleaseChecker.downloadFirmware(asset);
                        File staged = Staging.writeBytes(MainActivity.this, bytes);
                        ui.post(() -> {
                            if (!alive) return;
                            updaterScreen.setDownloadingFirmware(false);
                            updaterScreen.setPathAndValidate(staged.getAbsolutePath());
                        });
                    } catch (Exception e) {
                        ui.post(() -> {
                            if (!alive) return;
                            updaterScreen.setDownloadingFirmware(false);
                            String msg = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
                            snackbar.show("Download failed: " + msg, null, null);
                        });
                    }
                }, "OpenFYT-GitHubDownload").start();
            }

            @Override
            public void onOpenUrl(String url) {
                if (!GitHubReleaseChecker.isAllowedUrl(url)) {
                    snackbar.show("Blocked untrusted URL", null, null);
                    return;
                }
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
                } catch (Exception e) {
                    snackbar.show("No browser available to open " + url, null, null);
                }
            }

            @Override
            public String onExecuteRouteBFlash(File validatedFile) {
                if (write != null) return "Wait for the current MCU operation";
                if (serial.isConnected()) {
                    pendingFile = validatedFile;
                    beginWrite(Write.FLASH, null);
                    return write == null ? "Backup failed" : "Saving policy before update…";
                }
                String result = updaterScreen.stillReady(validatedFile)
                        ? fyt.flashMcuRouteB(validatedFile)
                        : "Update cancelled. Recheck vehicle readiness and image.";
                if (result.startsWith("OK:")) {
                    quietForUpdate();
                    result += "\nWait for the unit to restart, then check the version on the Dashboard.";
                }
                snackbar.show(result, null, null);
                return result;
            }

            @Override
            public void onNotify(String message) {
                snackbar.show(message, null, null);
            }
        });

        canBusScreen = new CanBusScreen(this, new CanBusScreen.Actions() {
            @Override
            public void onRefreshCan() {
                if (!serial.isConnected()) serial.connectFirstUsb();
                boolean ok = serial.send(OpenFytProtocol.cmdDiag());
                serial.send(OpenFytProtocol.cmdCanStatus());
                snackbar.show(ok ? "Refreshed CAN-box telemetry (F2 + F5 00)" : "Connect USB-UART for live CAN telemetry", null, null);
            }

            @Override
            public void onApplyCanConfig(int profile, int uartMode, int autoAckMs, int flags, int silentS, int stuckKeyDs) {
                boolean ok = serial.send(OpenFytProtocol.cmdCanConfigSet(profile, uartMode, autoAckMs, flags, silentS, stuckKeyDs));
                if (ok) ui.postDelayed(() -> serial.send(OpenFytProtocol.cmdCanStatus()), 250);
                snackbar.show(ok ? "Applied CAN configuration (F5 04)" : "USB-UART not connected", null, null);
            }

            @Override
            public void onSetTapMask(int mask) {
                boolean ok = serial.send(OpenFytProtocol.cmdCanTap(mask));
                snackbar.show(ok ? (mask != 0 ? "Live CAN tap enabled (F5 01)" : "Live CAN tap disabled") : "USB-UART not connected", null, null);
            }

            @Override
            public void onInjectFrame(boolean tx, byte[] data) {
                boolean ok = serial.send(OpenFytProtocol.cmdCanInject(tx, data));
                snackbar.show(ok ? ("Injected " + data.length + " B " + (tx ? "TX -> CAN-box" : "RX -> Android")) : "USB-UART not connected", null, null);
            }

            @Override
            public void onAutoBaud(boolean start) {
                boolean ok = serial.send(OpenFytProtocol.cmdCanAutoBaud(start));
                if (ok && start) ui.postDelayed(() -> serial.send(OpenFytProtocol.cmdCanStatus()), 1800);
                snackbar.show(ok ? "Started passive CAN auto-baud scan (F5 08)" : "USB-UART not connected", null, null);
            }

            @Override
            public void onLoopbackTest() {
                boolean ok = serial.send(OpenFytProtocol.cmdCanLoopback());
                snackbar.show(ok ? "Sent USART2 loopback self-test (F5 09)" : "USB-UART not connected", null, null);
            }

            @Override
            public void onSetCanFilter(int slot, int type, int action, int intervalDs) {
                boolean ok = serial.send(OpenFytProtocol.cmdCanFilterSet(slot, type, action, intervalDs));
                snackbar.show(ok ? ("Applied CAN filter slot " + slot + " (F5 05)") : "USB-UART not connected", null, null);
            }

            @Override
            public void onSetCanRule(int slot, int profile, int type, int offset, int mask, int match, int target, int arg, int flags) {
                boolean ok = serial.send(OpenFytProtocol.cmdCanRuleSet(slot, profile, type, offset, mask, match, target, arg, flags));
                snackbar.show(ok ? ("Applied CAN signal rule slot " + slot + " (F5 06)") : "USB-UART not connected", null, null);
            }

            @Override
            public void onClearCanCounters() {
                beginWrite(Write.CLEAR, null);
            }

            @Override
            public void onResetCanConfig() {
                boolean ok = serial.send(OpenFytProtocol.cmdCanReset());
                if (ok) ui.postDelayed(() -> serial.send(OpenFytProtocol.cmdCanStatus()), 250);
                snackbar.show(ok ? "Reset CAN configuration to stock defaults (F5 07)" : "USB-UART not connected", null, null);
            }

            @Override
            public void onCopyCanLog(String text) {
                copyToClipboard("OpenFYT CAN Log", text);
            }
        });

        panels[0] = dashboardScreen.root;
        panels[1] = policyScreen.root;
        panels[2] = audioScreen.root;
        panels[3] = blackboxScreen.root;
        panels[4] = updaterScreen.root;
        panels[5] = canBusScreen.root;
    }

    private final Runnable liveRefresh = () -> {
        serial.send(OpenFytProtocol.cmdDiag());
        serial.send(OpenFytProtocol.cmdStatus());
    };

    private void readAudio() {
        serial.send(AudioData.cmdOptions());
        serial.send(AudioData.cmdStats(false));
        serial.send(AudioData.cmdTrace());
        if (write == null) serial.send(OpenFytProtocol.cmdPolicyGet());
    }

    /** First the policy, then the audio options once the policy has been read back. */
    private void writeBoth(int[] policy, int[] options) {
        if (write != null) {
            snackbar.show("Wait for the current operation", null, null);
            return;
        }
        nextAudio = options;
        beginWrite(Write.REPLACE, policy);
    }

    private enum Write { APPLY, REPLACE, AUDIO, RESET, CLEAR, PREVIEW, FLASH }
    private int[] audioBaseline, nextAudio;
    private Write write;
    private int[] desired;
    private boolean awaitingAck, checking;
    private File pendingFile;
    private final Runnable timeout = () -> finishWrite("Timed out. Read the MCU before retrying.");

    private void finishWrite(String message) {
        ui.removeCallbacks(timeout);
        write = null;
        pendingFile = null;
        awaitingAck = checking = false;
        nextAudio = null;
        if (message != null) snackbar.show(message, null, null);
    }

    private void request(byte[] frame) {
        ui.removeCallbacks(timeout);
        if (!serial.send(frame)) finishWrite("USB-UART unavailable. Operation stopped.");
        else ui.postDelayed(timeout, 2500);
    }

    private void beginWrite(Write operation, int[] values) {
        if (write != null) {
            snackbar.show("Wait for the current operation", null, null);
            return;
        }
        write = operation;
        desired = values;
        awaitingAck = operation == Write.CLEAR;
        request(awaitingAck ? OpenFytProtocol.cmdCanClear()
                : operation == Write.AUDIO ? AudioData.cmdOptions() : OpenFytProtocol.cmdPolicyGet());
    }

    private boolean handleWrite(byte[] p) {
        if (write == null || p.length < 2) return false;
        if (write == Write.AUDIO) return handleAudioWrite(p);
        if (awaitingAck) {
            boolean whole = write == Write.APPLY || write == Write.REPLACE;
            int op = whole ? 241 : 244;
            int sub = whole ? 4 : write == Write.RESET ? 1 : 3;
            if ((p[0] & 255) != op) return false;
            if (p[1] == -1 && p.length >= 3 && p[2] == sub) {
                int off = p.length >= 4 ? (p[3] & 0xFF) : 255;
                finishWrite(off < 24 ? "MCU rejected policy byte " + off : "MCU rejected the policy");
                return true;
            }
            if (p[1] != sub) return p[1] == 0;
            if (p.length != 3 || p[2] != 0) finishWrite("Unexpected MCU acknowledgement");
            else if (write == Write.CLEAR) {
                finishWrite("MCU acknowledged counter reset");
                liveRefresh.run();
            } else {
                awaitingAck = false;
                checking = true;
                request(OpenFytProtocol.cmdPolicyGet());
            }
            return true;
        }
        OpenFytProtocol.Policy current = OpenFytProtocol.Policy.decode(p);
        if (current == null) return false;
        if (checking) {
            boolean same = java.util.Arrays.equals(current.raw, desired);
            if (same) showPolicy(current);
            int[] options = same ? nextAudio : null;
            if (options != null) {
                finishWrite(null);
                audioBaseline = null;
                beginWrite(Write.AUDIO, options);
                return true;
            }
            finishWrite(same ? "Policy verified in MCU memory" : "Read-back mismatch. Read MCU to review.");
        } else if (write == Write.PREVIEW) {
            StringBuilder diff = new StringBuilder();
            int[] restore = desired;
            for (int i = 0; i < 24; i++) if (current.raw[i] != restore[i])
                diff.append("Byte ").append(i).append("   ").append(current.raw[i]).append(" → ").append(restore[i]).append("\n");
            finishWrite(diff.length() == 0 ? "Backup already matches MCU" : null);
            if (diff.length() > 0) new android.app.AlertDialog.Builder(this).setTitle("Restore policy?")
                    .setMessage(diff.toString()).setNegativeButton("Cancel", null)
                    .setPositiveButton("Restore", (d,w) -> beginWrite(Write.REPLACE, restore)).show();
        } else {
            String backup = "{\"schema\":\"openfyt.policy/1\",\"bytes\":" + java.util.Arrays.toString(current.raw) + "}";
            if (!getPreferences(MODE_PRIVATE).edit().putString("policy", backup).commit()) {
                finishWrite("Cannot save backup. Operation cancelled.");
            } else if (write == Write.FLASH) {
                String result = updaterScreen.stillReady(pendingFile) ? fyt.flashMcuRouteB(pendingFile) : "Update cancelled. Recheck telemetry and image.";
                if (result.startsWith("OK:")) {
                    quietForUpdate();
                    result += "\nWait for the unit to restart, then read health and version on the Dashboard.";
                }
                updaterScreen.showResult(result);
                finishWrite(result);
            } else {
                // Only what the user edited replaces what the controller holds now.
                int[] baseline = policyScreen.baseline();
                if (write == Write.APPLY && baseline != null) desired = AudioData.merge(baseline, desired, current.raw);
                String error = write == Write.RESET ? null : OpenFytProtocol.validatePolicyValues(desired);
                if (error != null) {
                    finishWrite("Not applied. " + error);
                    return true;
                }
                awaitingAck = true;
                request(write == Write.RESET ? OpenFytProtocol.cmdPolicyReset() : OpenFytProtocol.cmdApply(desired));
            }
        }
        return true;
    }

    /** Reads the options, writes the edited ones on top, then reads them back. */
    private boolean handleAudioWrite(byte[] p) {
        if ((p[0] & 255) != 0xF4) return false;
        if (awaitingAck) {
            if (p[1] != 12 || p.length != 3) return false;
            if (p[2] != 0) finishWrite("MCU rejected the audio options");
            else {
                awaitingAck = false;
                checking = true;
                request(AudioData.cmdOptions());
            }
            return true;
        }
        int[] current = AudioData.options(p);
        if (current == null) return false;
        if (checking) {
            boolean same = java.util.Arrays.equals(current, desired);
            audioScreen.load(current);
            finishWrite(same ? "Audio options verified in MCU memory" : "Read-back mismatch. Refresh to review.");
            return true;
        }
        if (audioBaseline != null) desired = AudioData.merge(audioBaseline, desired, current);
        if (AudioData.check(desired) != null) {
            finishWrite("Not applied. " + AudioData.check(desired));
            return true;
        }
        awaitingAck = true;
        request(AudioData.cmdSetOptions(desired));
        return true;
    }

    private void showPolicy(OpenFytProtocol.Policy policy) {
        policyScreen.loadPolicy(policy);
        audioScreen.updatePolicy(policy.raw);
    }

    /** Nothing else should talk to the MCU, and the screen should stay on, while it is being written. */
    private void quietForUpdate() {
        getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        autoPoll = benchKeepAlive = false;
        ui.removeCallbacks(livePoll);
        ui.removeCallbacks(keepAliveTask);
        ui.removeCallbacks(liveRefresh);
        ThermalFeedService.stop(this);
        dashboardScreen.stopSwitches();
        updaterScreen.lockAfterDispatch();
    }

    @Override
    public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        if (request != REQ_NOTIFY) return;
        ThermalFeedService.start(this);
        snackbar.show(results.length > 0 && results[0] == android.content.pm.PackageManager.PERMISSION_GRANTED
                ? "Background SoC thermal feed started" : "Thermal feed started without a visible notification", null, null);
    }

    @Override
    protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putBoolean("keepAlive", benchKeepAlive);
    }

    @Override
    protected void onStop() {
        getPreferences(MODE_PRIVATE).edit().putInt("tab", activeTab).putBoolean("autoPoll", autoPoll).apply();
        super.onStop();
    }

    private void copyToClipboard(String label, String text) {
        ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText(label, text));
            snackbar.show(label + " copied to clipboard", null, null);
        }
    }

    private void sendPlain(byte[] frame) {
        boolean ok = serial.send(frame);
        if (ok) ui.postDelayed(liveRefresh, 350);
        snackbar.show(ok ? "Request sent · Awaiting telemetry" : "USB-UART not connected", null, null);
    }

    private void selectDestination(int index, boolean animate) {
        activeTab = index;
        screenTitle.setText(DEST_TITLES[index]);
        topRefreshBtn.setVisibility(index == 0 ? View.VISIBLE : View.GONE);
        for (int i = 0; i < 6; i++) {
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
        alive = false;
        autoPoll = false;
        benchKeepAlive = false;
        ui.removeCallbacks(livePoll);
        ui.removeCallbacks(keepAliveTask);
        finishWrite(null);
        ui.removeCallbacks(liveRefresh);
        updaterScreen.close();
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
            snackbar.show("Copying file…", null, null);
            new Thread(() -> {
                try {
                    File staged = Staging.copy(this, uri);
                    ui.post(() -> { if (alive) updaterScreen.setPathAndValidate(staged.getAbsolutePath()); });
                } catch (Exception e) {
                    ui.post(() -> { if (alive) snackbar.show("Failed to stage file: " + e.getMessage(), null, null); });
                }
            }, "OpenFYT-Stage").start();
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

    private String appVersionName() {
        try {
            String v = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
            return v != null && !v.isEmpty() ? v : "0.2.0";
        } catch (Exception e) {
            return "0.2.0";
        }
    }

    @Override
    public void onMcuVersion(String version) {
        currentMcuVersion = version;
        dashboardScreen.updateMcuVersion(version);
        updaterScreen.setMcuVersion(version);
    }

    @Override
    public void onMainSignal(int code, String value) {
        dashboardScreen.updateMainSignal(code, value);
    }

    @Override
    public void onSerialStatus(String status, boolean connected) {
        if (!connected) {
            updaterScreen.updateDiag(null);
            audio.reset();
            audioScreen.disconnected();
            policyScreen.disconnected();
            if (write != null) finishWrite("USB-UART disconnected. Check MCU state.");
        }
        serialChip.update(this,
                connected ? R.drawable.ic_check_circle : 0,
                connected ? "Bench UART · 115200" : "Tuning offline",
                connected ? M3Tokens.TERTIARY_CONTAINER : M3Tokens.SURFACE_CONTAINER_HIGH,
                connected ? M3Tokens.ON_TERTIARY_CONTAINER : M3Tokens.ON_SURFACE_VARIANT);
        serialChip.root.setContentDescription(status);
    }

    @Override
    public void onFrame(byte[] payload) {
        audio.frame(payload);
        if (handleWrite(payload)) return;
        java.util.List<AudioData.Entry> trace = AudioData.trace(payload);
        if (trace != null) {
            audioScreen.updateTrace(trace);
            return;
        }
        String stats = AudioData.stats(payload);
        if (stats != null) {
            audioScreen.updateStats(stats);
            return;
        }
        int[] options = AudioData.options(payload);
        if (options != null) {
            audioScreen.load(options);
            return;
        }
        OpenFytProtocol.StatusReport st = OpenFytProtocol.decodeStatus(payload);
        if (st != null) {
            dashboardScreen.updateFanMode(st.fanMode, st.overtemp);
            blackboxScreen.updateStatus(st);
            return;
        }
        OpenFytProtocol.HealthReport h = OpenFytProtocol.decodeHealth(payload);
        if (h != null) {
            if (audio.health(h)) {
                audioScreen.disconnected();
                policyScreen.disconnected();
            }
            dashboardScreen.updateHealth(h);
            return;
        }
        OpenFytProtocol.DiagSnapshot d = OpenFytProtocol.decodeDiag(payload);
        if (d != null) {
            audio.snapshot(d);
            dashboardScreen.updateDiag(d);
            audioScreen.updateDiag(d);
            updaterScreen.updateDiag(d);
            canBusScreen.updateDiag(d);
            return;
        }
        OpenFytProtocol.CanStatus cs = OpenFytProtocol.decodeCanStatus(payload);
        if (cs != null) {
            canBusScreen.updateCanStatus(cs);
            return;
        }
        OpenFytProtocol.CanTapFrame tap = OpenFytProtocol.decodeCanTap(payload);
        if (tap != null) {
            canBusScreen.appendTapFrame(tap);
            return;
        }
        if (payload.length >= 3 && (payload[0] & 0xFF) == 0xF5 && (payload[1] & 0xFF) == 9) {
            int lbSt = payload[2] & 0xFF;
            snackbar.show(lbSt == 0 ? "USART2 loopback PASSED (F5 09)"
                    : lbSt == 1 ? "USART2 loopback TIMEOUT (no jumper on PA14/PA15)"
                    : "USART2 loopback MISMATCH", null, null);
            return;
        }
        OpenFytProtocol.Policy pol = OpenFytProtocol.Policy.decode(payload);
        if (pol != null) {
            showPolicy(pol);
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
