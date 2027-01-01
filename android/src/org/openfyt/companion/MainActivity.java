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
import android.os.SystemClock;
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
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.PrintWriter;
import java.util.Arrays;
import android.util.Log;

/**
 * OpenFYT Companion & Route B Updater — Material 3 Shell.
 *
 * Uses a left-hand Material 3 Navigation Rail for wide 1280x720 / 2000x1200 head units,
 * clean top app bar with contextual Refresh action and live FYT/MCU UART status chips,
 * edge-to-edge WindowInsets, Material Fade-Through transitions, and a floating Snackbar.
 */
public final class MainActivity extends Activity implements FytServiceClient.Listener, SerialLink.Listener {
    private static final int REQ_DECODER_ANALYSIS = 1478;
    private static final int REQ_DECODER_EXPORT = 1477;
    private String[] decoderExport;
    private static final int REQ_PICK_UPDATE = 1001;
    private static final int REQ_NOTIFY = 1002;
    private static final int REQ_GPS = 1003;
    private static final String GPS_KEY = "wk2.motion.2687350.gps.v1";
    private static final String GPS_HISTORY = "wk2.motion.2687350.history.v1";
    private static final String GPS_PAUSED = "wk2.motion.2687350.paused.v1";
    private GpsSession gps;

    private void checkGpsScales(GpsHistory history, android.content.SharedPreferences.Editor edit) {
        dashboardMotion.revalidate(history, dashboardMotion.pauseFlags());
        edit.putInt(GPS_PAUSED, dashboardMotion.pauseFlags()).apply();
        motionRefresh.run();
    }

    private void closeGps() {
        if (gps != null) gps.close();
        gps = null;
    }

    private void startGps() {
        if (!isActive() || !dashboardMotion.wk2()) {
            snackbar.show("GPS calibration requires WK2 profile 2687350", null, null);
            return;
        }
        closeGps();
        gps = new GpsSession(this, ui, fit -> {
            gps = null;
            if (!isActive()) return;
            if (dashboardMotion.wk2()) showGpsHistory(fit);
        });
    }

    private void showGpsHistory(GpsCalibration finished) {
        android.content.SharedPreferences prefs = getPreferences(MODE_PRIVATE);
        GpsHistory history = GpsHistory.restore(prefs.getString(GPS_HISTORY, ""));
        if (finished != null) {
            history.add(java.util.UUID.randomUUID(), System.currentTimeMillis(), finished);
            checkGpsScales(history, prefs.edit().putString(GPS_HISTORY, history.encode()));
        }
        DashboardMotion.Mapping mapping = dashboardMotion.mapping1031();
        double factor = history.dashboardScale(mapping);
        boolean verified = history.score(false).level == 3;
        boolean syuPaused = (dashboardMotion.pauseFlags() & 2) != 0;
        String intro = finished == null ? "" : "Latest session saved · " + finished.report() + "\n\n";
        intro = dashboardMotion.validation() + "\n" + intro;
        boolean available = dashboardMotion.wk2() && factor > 0;
        if (syuPaused) intro += "SYU 1031 checks are paused. Run GPS calibration until three qualifying "
                + "checks agree before saving the scale.\n\n";
        else if (available) intro += "Save the " + (verified ? "verified" : "provisional")
                + " median 2E 28 scale to the dashboard? SYU still requires a saved 3/3 mapping.\n\n";
        else if (factor > 0) intro += "Connect WK2 profile 2687350 to apply the scale.\n\n";
        android.app.AlertDialog.Builder result = new android.app.AlertDialog.Builder(this)
                .setTitle("GPS calibration history")
                .setMessage(intro + history.report(mapping))
                .setNegativeButton("Close", null)
                .setNeutralButton("Clear history", (d, w) -> new android.app.AlertDialog.Builder(this)
                        .setMessage("Delete all GPS session summaries? Saved scales and mappings will remain. Paused conversions still require three fresh checks.")
                        .setNegativeButton("Cancel", null)
                        .setPositiveButton("Delete", (confirm, which) -> checkGpsScales(new GpsHistory(), prefs.edit().remove(GPS_HISTORY))).show());
        if (available && !syuPaused) result.setPositiveButton("Save scale", (d, w) -> {
            if ((dashboardMotion.pauseFlags() & 2) != 0) {
                snackbar.show("SYU 1031 checks are paused. Run GPS calibration until three checks agree.", null, null);
                return;
            }
            if (!dashboardMotion.wk2() || history.dashboardScale(dashboardMotion.mapping1031()) != factor) {
                snackbar.show("WK2 profile or mapping changed. Reopen GPS history.", null, null);
                return;
            }
            dashboardMotion.calibrate(factor);
            checkGpsScales(history, prefs.edit().putLong(GPS_KEY, Double.doubleToLongBits(factor)));
            snackbar.show("Saved WK2 GPS scale · Tap dashboard speed to review", null, null);
        });
        result.show();
    }

    private void offerGps() {
        if (!dashboardMotion.wk2()) {
            snackbar.show("Waiting for WK2 profile 2687350", null, null);
            return;
        }
        new android.app.AlertDialog.Builder(this).setTitle("Compare speed with GPS")
                .setMessage("Start and finish while parked. Leave this screen open and let the companion collect automatically. "
                        + "Each source needs 20 moving fixes with a 20 km/h range in both sample groups. "
                        + "Precise GPS is used only during this session. Coordinates are never saved. "
                        + "Finish saves a summary in GPS history. Leaving the app cancels calibration.")
                .setNegativeButton("Cancel", null).setPositiveButton("Start", (d, w) -> {
                    if (checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION)
                            == android.content.pm.PackageManager.PERMISSION_GRANTED) startGps();
                    else requestPermissions(new String[]{android.Manifest.permission.ACCESS_FINE_LOCATION,
                            android.Manifest.permission.ACCESS_COARSE_LOCATION}, REQ_GPS);
                }).show();
    }
    private volatile boolean alive;
    private static volatile MainActivity activeInstance;

    private boolean isActive() { return alive && !isDestroyed(); }

    private static final String[] DEST_TITLES = {
        "MCU Dashboard", "Policy Tuning", "Audio & Amplifier", "Crash Black-Box", "Route B Updater", "CAN Bus", "Power", "Stock MCU"
    };
    private static final String[] RAIL_LABELS = {
        "Dashboard", "Policy", "Audio", "Black-Box", "Updater", "CAN Bus", "Power", "Stock MCU"
    };
    private static final int[] RAIL_ICONS = {
        R.drawable.ic_nav_dashboard,
        R.drawable.ic_nav_tune,
        R.drawable.ic_nav_audio,
        R.drawable.ic_nav_blackbox,
        R.drawable.ic_nav_update,
        R.drawable.ic_nav_dashboard, R.drawable.ic_nav_power,
        R.drawable.ic_nav_tune
    };

    private FytServiceClient fyt;
    private SerialLink serial;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private boolean autoPoll;
    private boolean benchKeepAlive;
    private boolean logcatTap;
    private int activeTab = 0;
    private volatile String currentMcuVersion;
    private long pendingBenchConfirmId = -1;
    private OpenFytProtocol.FeatureInfo firmwareFeatures;
    private int policyBusSum;
    private boolean policyReadRequested;
    private android.app.AlertDialog decoderBusy;

    private TextView screenTitle;
    private M3Components.StatusChip fytChip, serialChip;
    private LinearLayout topRefreshBtn;
    private final M3Components.RailItem[] railItems = new M3Components.RailItem[DEST_TITLES.length];
    private final View[] panels = new View[DEST_TITLES.length];
    private ScrollView contentScroll;
    private M3Components.Snackbar snackbar;

    private DashboardScreen dashboardScreen;
    private static final String MOTION_KEY = "wk2.motion.";
    private final DashboardMotion dashboardMotion = new DashboardMotion();
    private final Runnable motionRefresh = new Runnable() {
        @Override public void run() {
            ui.removeCallbacks(this);
            if (!foreground || !isActive()) return;
            String text = dashboardMotion.display(android.os.SystemClock.elapsedRealtime());
            android.widget.TextView view = dashboardScreen.motionReadout;
            view.setVisibility(text.isEmpty() ? View.GONE : View.VISIBLE);
            if (!text.contentEquals(view.getText())) view.setText(text);
            if (dashboardMotion.configured()) ui.postDelayed(this, 250);
        }
    };

    private void saveMotion(DashboardMotion.Mapping[] mappings) {
        android.content.SharedPreferences.Editor edit = getPreferences(MODE_PRIVATE).edit();
        for (DashboardMotion.Mapping m : mappings) {
            if (m == null) continue;
            edit.putString(MOTION_KEY + m.code, m.encode());
            dashboardMotion.install(m);
        }
        checkGpsScales(GpsHistory.restore(getPreferences(MODE_PRIVATE).getString(GPS_HISTORY, "")), edit);
        snackbar.show("WK2 mappings saved · Tap the dashboard reading to review", null, null);
    }

    private void reviewMotion() {
        new android.app.AlertDialog.Builder(this).setTitle("Saved motion mappings")
                .setMessage(dashboardMotion.settings() + "\n\nReadings expire after two seconds. Forgetting mappings also removes the GPS scale.")
                .setPositiveButton("Close", null)
                .setNegativeButton("Forget mappings", (dialog, which) -> {
                    getPreferences(MODE_PRIVATE).edit().remove(MOTION_KEY + 1031).remove(MOTION_KEY + 1032).remove(GPS_KEY).remove(GPS_PAUSED).apply();
                    dashboardMotion.clear();
                    motionRefresh.run();
                }).show();
    }
    private PolicyScreen policyScreen;
    private AudioScreen audioScreen;
    private BuzzerPatternScheduler buzzer;
    private AudioControl audio;
    private BlackboxScreen blackboxScreen;
    private UpdaterScreen updaterScreen;
    private CanBusScreen canBusScreen;
    private StockMcuScreen stockMcuScreen;

    private PowerSession power;
    private PowerScreen powerScreen;
    private boolean updating, foreground;
    private long nextHealth, discoveryAt, lastHealth;
    private int featureAttempts;
    private static final long POLL_MIN_INTERVAL_MS = 750L;
    private final android.util.SparseLongArray lastPolled = new android.util.SparseLongArray();
    /** One F2 snapshot cadence shared by the dashboard, audio UI and reverse focus (AIP-022/024). */
    private final PollLoop.SnapshotSchedule diagSchedule =
            new PollLoop.SnapshotSchedule(2000, 500, AudioControl.FRESHNESS_MS);
    private OpenFytProtocol.DiagSnapshot lastDiag;

    void powerTop() { contentScroll.scrollTo(0, 0); }
    void legacyPower() { policyScreen.selectCategory(0); selectDestination(1, true); }
    void powerDashboard(String label, boolean fresh) {
        dashboardScreen.intelligent.setText(label);
        dashboardScreen.intelligent.setTextColor(fresh ? M3Tokens.PRIMARY : M3Tokens.ON_SURFACE_VARIANT);
    }
    boolean powerWritable() { return foreground && !updating && write == null; }
    void retryPower() {
        if (updating || power.busy()) return;
        if (!serial.isConnected()) serial.connectPreferred();
        else powerLink(true);
    }
    private void powerLink(boolean connected) {
        if (!connected) lastHealth = 0;
        power.link(connected && !updating && serial.isConnected());
        featureAttempts = 0;
        discoveryAt = nextHealth = 0;
    }

    /** Three-byte single-flight poll key, kept here for callers and mirrored in pure-JVM tests. */
    static int pollKey(byte[] frame) { return CompanionHelpers.pollKey(frame); }

    /** Single-flight coalescing for overlapping poll sources; safety writes call serial.send directly. */
    private boolean supported(byte[] frame) {
        return firmwareFeatures == null || firmwareFeatures.allows(frame);
    }

    private boolean sendOption(byte[] frame) {
        return supported(frame) && serial.send(frame);
    }

    private boolean sendPolled(byte[] frame, long now) {
        if (!supported(frame)) return false;
        int key = pollKey(frame);
        long prev = key >= 0 ? lastPolled.get(key, Long.MIN_VALUE) : Long.MIN_VALUE;
        if (prev != Long.MIN_VALUE && now - prev < POLL_MIN_INTERVAL_MS) return true;
        if (!serial.send(frame)) return false;
        if (key >= 0) lastPolled.put(key, now);
        return true;
    }

    /** Single F2 scheduler; fast cadence is used while transient reverse focus is armed. */
    private void pollDiagnostics(boolean fast) {
        long now = android.os.SystemClock.elapsedRealtime();
        if (!diagSchedule.due(now, fast)) return;
        sendDiag(fast);
    }

    private boolean sendDiag() { return sendDiag(audioScreen != null && audioScreen.isDuckingActive()); }

    private boolean sendDiag(boolean withCanStatus) {
        long now = android.os.SystemClock.elapsedRealtime();
        diagSchedule.mark(now);
        boolean ok = sendPolled(OpenFytProtocol.cmdDiag(), now);
        if (ok && withCanStatus) sendPolled(OpenFytProtocol.cmdCanStatus(), now);
        return ok;
    }

    private void invalidateLinkWrites() {
        serial.invalidateWrites();
        lastPolled.clear();
        diagSchedule.invalidate();
        if (buzzer != null) buzzer.cancel();
        if (audioScreen != null) audioScreen.cancelBuzzer();
    }

    private final Runnable livePoll = new Runnable() {
        @Override public void run() {
            if (!isActive() || updating || !foreground) return;
            long now = android.os.SystemClock.elapsedRealtime();
            boolean visible = activeTab == 6;
            if (power.connected && write == null) {
                if (featureAttempts < 2 && now >= discoveryAt) {
                    serial.send(OpenFytProtocol.cmdFeatures());
                    featureAttempts++;
                    discoveryAt = now + 1500;
                }
                if (!power.busy() && now >= nextHealth && (autoPoll || visible)) {
                    sendPolled(OpenFytProtocol.cmdHealth(), now);
                    sendPolled(OpenFytProtocol.cmdCanStatus(), now);
                    if (autoPoll) sendPolled(OpenFytProtocol.cmdStatus(), now);
                    nextHealth = now + 2000;
                }
                // Keep pre-flight readings fresh even with dashboard auto-poll paused.
                if (autoPoll || activeTab == 4) pollDiagnostics(autoPoll && audioScreen.isDuckingActive());
                if (featureAttempts > 2 || now >= discoveryAt && featureAttempts == 2)
                    power.tick(now, visible ? powerScreen.page : -1, activeTab == 0 && (autoPoll || power.at[4] == 0 || power.at[1] == 0));
            }
            if (visible || activeTab == 0) powerScreen.refresh(now, visible);
            ui.postDelayed(this, visible || power.busy() ? 250 : 1000);
        }
    };

    private final Runnable keepAliveTask = new Runnable() {
        @Override
        public void run() {
            if (!isActive()) { benchKeepAlive = false; return; }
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
        activeInstance = this;
        configureEdgeToEdge();

        fyt = new FytServiceClient(this, this);
        serial = SerialLink.retain(this);
        power = new PowerSession((frame, valid, failed) ->
                serial.send(frame, valid, () -> { if (isActive()) failed.run(); }),
                android.os.SystemClock::elapsedRealtime);
        serial.setListener(this);

        FrameLayout windowRoot = new FrameLayout(this);
        windowRoot.setBackgroundColor(M3Tokens.SURFACE);

        LinearLayout shell = new LinearLayout(this);
        shell.setOrientation(LinearLayout.HORIZONTAL);
        shell.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        ScrollView railScroll = new ScrollView(this);
        railScroll.setFillViewport(true);
        railScroll.addView(buildNavigationRail());
        shell.addView(railScroll, new LinearLayout.LayoutParams(M3Tokens.dp(this, 88), -1));

        LinearLayout mainCol = new LinearLayout(this);
        mainCol.setOrientation(LinearLayout.VERTICAL);
        mainCol.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        mainCol.setBackgroundColor(M3Tokens.SURFACE);

        mainCol.addView(buildTopAppBar());
        mainCol.addView(M3Components.hairlineDivider(this));

        buildScreens();
        if (savedInstanceState != null) {
            powerScreen.export = savedInstanceState.getString("powerExport");
            powerScreen.page = Math.max(0, Math.min(PowerScreen.PAGES.length - 1, savedInstanceState.getInt("powerPage")));
            int[] baseArr = savedInstanceState.getIntArray("powerBase");
            int[] draftArr = savedInstanceState.getIntArray("powerDraft");
            if (baseArr != null && draftArr != null && baseArr.length == 36 && draftArr.length == 36) {
                power.base = new Power.Policy();
                power.draft = new Power.Policy();
                System.arraycopy(baseArr, 0, power.base.b, 0, 36);
                System.arraycopy(draftArr, 0, power.draft.b, 0, 36);
            }
            if (savedInstanceState.getBoolean("powerBusy")) power.notice = "Change interrupted. Read back before retrying.";
        }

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
        final int snackBaseRight = M3Tokens.dp(this, 24);
        final int snackBaseBottom = M3Tokens.dp(this, 20);
        final int snackMaxWidth = M3Tokens.dp(this, 420);
        FrameLayout.LayoutParams slp = new FrameLayout.LayoutParams(
                snackMaxWidth, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.END);
        slp.rightMargin = snackBaseRight;
        slp.bottomMargin = snackBaseBottom;
        snackbar.root.setLayoutParams(slp);
        windowRoot.addView(snackbar.root);

        windowRoot.setOnApplyWindowInsetsListener((v, insets) -> {
            int l, t, r, b;
            if (Build.VERSION.SDK_INT >= 30) {
                Insets s = insets.getInsets(
                        WindowInsets.Type.systemBars()
                        | WindowInsets.Type.displayCutout()
                        | WindowInsets.Type.ime());
                l = s.left;
                t = s.top;
                r = s.right;
                b = s.bottom;
            } else {
                @SuppressWarnings("deprecation")
                int pl = insets.getSystemWindowInsetLeft();
                @SuppressWarnings("deprecation")
                int pt = insets.getSystemWindowInsetTop();
                @SuppressWarnings("deprecation")
                int pr = insets.getSystemWindowInsetRight();
                @SuppressWarnings("deprecation")
                int pb = insets.getSystemWindowInsetBottom();
                l = pl;
                t = pt;
                r = pr;
                b = pb;
            }
            shell.setPadding(l, t, r, b);
            int windowWidth = v.getWidth();
            if (windowWidth <= 0) windowWidth = getResources().getDisplayMetrics().widthPixels;
            slp.width = Math.min(snackMaxWidth, Math.max(0, windowWidth - l - r - snackBaseRight));
            slp.rightMargin = snackBaseRight + r;
            slp.bottomMargin = snackBaseBottom + b;
            snackbar.root.setLayoutParams(slp);
            return insets;
        });

        setContentView(windowRoot);
        android.content.SharedPreferences saved = getPreferences(MODE_PRIVATE);
        for (int code = 1031; code <= 1032; code++) {
            DashboardMotion.Mapping m = DashboardMotion.Mapping.decode(saved.getString(MOTION_KEY + code, null));
            if (m != null && m.code == code) dashboardMotion.install(m);
        }
        dashboardMotion.calibrate(Double.longBitsToDouble(saved.getLong(GPS_KEY, 0)));
        int previousFlags = saved.getInt(GPS_PAUSED, 0);
        dashboardMotion.revalidate(GpsHistory.restore(saved.getString(GPS_HISTORY, "")), previousFlags);
        if (previousFlags != dashboardMotion.pauseFlags())
            saved.edit().putInt(GPS_PAUSED, dashboardMotion.pauseFlags()).apply();
        dashboardScreen.motionReadout.setOnClickListener(v -> reviewMotion());
        selectDestination(Math.max(0, Math.min(panels.length - 1, saved.getInt("tab", 0))), false);
        if (savedInstanceState != null) powerScreen.open(powerScreen.page);
        boolean restoring = savedInstanceState != null;
        boolean restoredUpdating = restoring && savedInstanceState.getBoolean("updating", false);
        autoPoll = !restoredUpdating && saved.getBoolean("autoPoll", false);
        benchKeepAlive = !restoredUpdating && restoring && savedInstanceState.getBoolean("keepAlive");
        logcatTap = saved.getBoolean("logcatTap", false);
        dashboardScreen.restoreSwitches(autoPoll, benchKeepAlive, logcatTap);

        if (restoring) {
            policyScreen.restoreState(savedInstanceState);
            audioScreen.restoreState(savedInstanceState);
            updaterScreen.restoreState(savedInstanceState);
        }
        int[] restoredPolicy = policyScreen.baseline();
        if (restoredPolicy != null && restoredPolicy.length >= 22) {
            policyBusSum = Math.max(0, Math.min(4, restoredPolicy[21]));
            AdbTelemetry.SHARED.setCanBusSumMode(policyBusSum);
            canBusScreen.setBusSumMode(policyBusSum);
        }
        if (restoredUpdating) {
            updating = true;
            getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            serial.suspendForUpdate();
            powerLink(false);
            audioScreen.stopDucking();
            dashboardScreen.stopSwitches();
            autoPoll = benchKeepAlive = false;
            getPreferences(MODE_PRIVATE).edit().putBoolean("tempFeed", false).apply();
            BootReceiver.setEnabled(this, false);
            ThermalFeedService.stop(this);
        } else if (benchKeepAlive) {
            ui.post(keepAliveTask);
        }
        if (!restoredUpdating && saved.getBoolean("tempFeed", false) && BootReceiver.enabled(this))
            ThermalFeedService.start(this);

        fyt.open();
        if (!restoredUpdating) serial.connectPreferred();
    }

    @SuppressWarnings("deprecation")
    private void configureEdgeToEdge() {
        Window w = getWindow();
        if (w != null && Build.VERSION.SDK_INT < 35) {
            w.setStatusBarColor(M3Tokens.SURFACE_CONTAINER_LOW);
            w.setNavigationBarColor(M3Tokens.SURFACE_CONTAINER_LOW);
        }
        if (w != null) w.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (!updating && serial != null && !serial.isConnected()) {
            serial.connectPreferred();
        }
    }

    private LinearLayout buildNavigationRail() {
        LinearLayout rail = new LinearLayout(this);
        rail.setOrientation(LinearLayout.VERTICAL);
        rail.setGravity(Gravity.CENTER_HORIZONTAL);
        rail.setBackgroundColor(M3Tokens.SURFACE_CONTAINER_LOW);
        rail.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        rail.setPadding(0, M3Tokens.dp(this, 16), 0, M3Tokens.dp(this, 16));

        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.ic_openfyt);
        logo.setContentDescription("OpenFYT Companion");
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(M3Tokens.dp(this, 40), M3Tokens.dp(this, 40));
        llp.bottomMargin = M3Tokens.dp(this, 20);
        logo.setLayoutParams(llp);
        rail.addView(logo);

        for (int i = 0; i < panels.length; i++) {
            final int idx = i;
            railItems[i] = new M3Components.RailItem(this, RAIL_LABELS[i], RAIL_ICONS[i], v -> selectDestination(idx, true));
            rail.addView(railItems[i].root);
            if (i < panels.length - 1) M3Components.addGap(this, rail, 4);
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

        serialChip = new M3Components.StatusChip(this, 0, "MCU UART: Idle",
                M3Tokens.SURFACE_CONTAINER_HIGH, M3Tokens.ON_SURFACE_VARIANT);
        serialChip.root.setClickable(true);
        serialChip.root.setMinimumHeight(M3Tokens.dp(this, 56));
        serialChip.root.setFocusable(true);
        serialChip.root.setOnClickListener(v -> {
            if (updating || write != null || power.busy()) {
                snackbar.show("Wait for the current MCU operation", null, null);
                return;
            }
            new android.app.AlertDialog.Builder(this)
                    .setTitle("MCU connection")
                    .setMessage(serial.status())
                    .setPositiveButton("Internal FYT UART", (dialog, which) -> {
                        if (!updating && write == null && !power.busy()) serial.selectUsb(false);
                    })
                    .setNeutralButton("USB bench adapter", (dialog, which) -> {
                        if (!updating && write == null && !power.busy()) serial.selectUsb(true);
                    })
                    .setNegativeButton("Cancel", null).show();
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
        power.at[4] = power.due[4] = power.due[1] = 0;
        if (!serial.isConnected()) serial.connectPreferred();
        long now = android.os.SystemClock.elapsedRealtime();
        boolean ok = sendPolled(OpenFytProtocol.cmdHealth(), now);
        sendDiag(false);
        sendPolled(OpenFytProtocol.cmdFeatures(), now);
        sendPolled(OpenFytProtocol.cmdStatus(), now);
        sendPolled(OpenFytProtocol.cmdCanStatus(), now);
        snackbar.show(ok ? "Refreshed MCU health, diagnostics, and firmware info"
                : serial.status(), null, null);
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
                    if (!serial.isConnected()) serial.connectPreferred();

                }
                ui.post(livePoll);
                snackbar.show("Live telemetry auto-poll " + (autoPoll ? "enabled (2s)" : "paused"), null, null);
            }

            @Override
            public void onToggleBenchKeepAlive(boolean enabled) {
                if (enabled && !serial.isUsbSelected()) {
                    dashboardScreen.restoreSwitches(autoPoll, false);
                    snackbar.show("Select USB bench adapter under UART options first", null, null);
                    return;
                }
                benchKeepAlive = enabled;
                ui.removeCallbacks(keepAliveTask);
                if (benchKeepAlive) {
                    if (!serial.isConnected()) serial.connectPreferred();
                    ui.post(keepAliveTask);
                }
                snackbar.show("Bench keep-alive (session only) " + (benchKeepAlive ? "enabled (2s)" : "disabled"), null, null);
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
                    ThermalFeedService.start(MainActivity.this, started -> {
                        if (!isActive()) return;
                        if (!started) {
                            dashboardScreen.setTempFeedChecked(false);
                            getPreferences(MODE_PRIVATE).edit().putBoolean("tempFeed", false).apply();
                            BootReceiver.setEnabled(MainActivity.this, false);
                        }
                        snackbar.show(started ? "Background SoC thermal feed started (5s interval)"
                                : "Android blocked starting background thermal feed", null, null);
                    });
                } else {
                    BootReceiver.setEnabled(MainActivity.this, false);
                    ThermalFeedService.stop(MainActivity.this);
                    snackbar.show("Background SoC thermal feed stopped", null, null);
                }
            }

            @Override
            public void onToggleLogcatTap(boolean enabled) {
                logcatTap = enabled;
                getPreferences(MODE_PRIVATE).edit().putBoolean("logcatTap", enabled).apply();
                snackbar.show("Logcat diag & CAN tap lines " + (enabled ? "enabled" : "disabled"), null, null);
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
            public void onCopyDiagnostics(String report) {
                copyToClipboard("OpenFYT Diagnostics", report);
            }
        });

        policyScreen = new PolicyScreen(this, new PolicyScreen.Actions() {
            @Override
            public void onReadPolicy() {
                if (write != null) return;
                boolean ok = serial.send(OpenFytProtocol.cmdPolicyGet());
                policyReadRequested = ok;
                snackbar.show(ok ? "Reading live policy from MCU" : "Connect MCU UART to read live policy", null, null);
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

            @Override
            public void onReadMacros() {
                boolean ok = serial.send(OpenFytProtocol.cmdMacrosGet());
                snackbar.show(ok ? "Reading steering macros (F4 06)" : "MCU UART not connected", null, null);
            }

            @Override
            public void onSetMacro(int slot, int key, int trigger, int action, int arg) {
                boolean ok = serial.send(OpenFytProtocol.cmdMacroSet(slot, key, trigger, action, arg));
                snackbar.show(ok ? "Sending macro slot " + slot + " (F4 07)" : "MCU UART not connected", null, null);
            }
        });

        audio = new AudioControl(new AudioControl.Port() {
            @Override public boolean send(byte[] frame) {
                if (Arrays.equals(frame, OpenFytProtocol.cmdDiag())) return sendDiag();
                return serial.send(frame);
            }
            @Override public boolean sendCommand(byte[] frame, java.util.function.BooleanSupplier valid, Runnable failed) {
                return serial.send(frame, serial.epoch(), valid, () -> { if (isActive()) failed.run(); });
            }
            @Override public void later(Runnable task, int ms) { ui.postDelayed(() -> { if (isActive()) task.run(); }, ms); }
            @Override public void beep(Boolean enabled) { dashboardScreen.setBeep(enabled); }

            @Override
            public void status(String message, boolean busy) {
                dashboardScreen.audioBusy(busy);
                if (message != null) snackbar.show(message, null, null);
            }

            @Override
            public void invalidate() {
                dashboardScreen.clearAudio();
                dashboardScreen.clearTelemetry();
                audioScreen.updateDiag(null);
            }

            @Override
            public void invalidateWrites() { invalidateLinkWrites(); }
        });
        audioScreen = new AudioScreen(this, new AudioScreen.Actions() {
            @Override
            public void onAudioRefresh() {
                if (!serial.isConnected()) serial.connectPreferred();
                boolean ok = sendDiag(true);
                if (ok) readAudio();
                snackbar.show(ok ? "Reading audio state" : "Connect MCU UART to read the audio state", null, null);
            }

            @Override
            public void onAudioApply(int[] baseline, int[] edited) {
                if (baseline == null || write != null) return;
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
                if (write != null || power.busy()) {
                    snackbar.show("Wait for the current operation", null, null);
                    return;
                }
                // Calculate the profile from the fresh policy reply, never the displayed snapshot.
                writeBoth(null, AudioData.profileOptions(name), name);
            }

            @Override
            public void onTimingPreset(String name) {
                int[][] patch = AudioData.timingPatch(name);
                if (patch == null) return;
                writeCoalescedPatch(patch[0], patch[1], 0, 0, null);
            }

            @Override
            public void onAmpTiming(int[] values) {
                String error = AudioData.validateAmpTiming(values);
                if (error != null) {
                    snackbar.show("Not applied. " + error, null, null);
                    return;
                }
                int[][] patch = AudioData.ampTimingPatch(values);
                writeCoalescedPatch(patch[0], patch[1], 0, 0, null);
            }

            @Override
            public void onBuzzerPattern(String pattern) {
                if (write != null || power.busy()) {
                    snackbar.show("Wait for the current operation", null, null);
                    return;
                }
                buzzer.play(pattern, audioScreen.diag(), audioScreen.buzzerFlags());
            }

            @Override
            public void onReverseProfile(String name) {
                AudioData.ReverseProfile profile = AudioData.reverseProfile(name);
                if (profile == null) return;
                int set = profile.revMute ? OpenFytProtocol.POLICY_REV_MUTE : 0;
                writeCoalescedPatch(AudioData.patch(OpenFytProtocol.POLICY_SIZE), null,
                        set, OpenFytProtocol.POLICY_REV_MUTE, () -> audioScreen.setReverseProfile(name));
            }

            @Override
            public void onAudioClearStats() { sendOption(AudioData.cmdStats(true)); }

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
            public boolean onAudioTestAllowed() {
                return power != null && power.vehicleStationary(SystemClock.elapsedRealtime());
            }

            @Override
            public int serialEpoch() {
                return serial != null ? serial.epoch() : 0;
            }

            @Override
            public boolean onAudioTestStep(byte[] frame, int expectedEpoch) {
                boolean ok = serial != null && serial.send(frame, expectedEpoch, null, null);
                if (ok) ui.postDelayed(liveRefresh, 350);
                return ok;
            }

            @Override
            public boolean onAudioTestRestoreStep(byte[] frame, int expectedEpoch, Runnable failed) {
                boolean ok = serial != null && serial.send(frame, expectedEpoch, null, failed);
                if (ok) ui.postDelayed(liveRefresh, 350);
                return ok;
            }

            @Override
            public void onAudioTestNotice(String message) {
                if (isActive() && snackbar != null && message != null) snackbar.show(message, null, null);
            }
        });
        buzzer = new BuzzerPatternScheduler(new BuzzerPatternScheduler.Sender() {
            @Override public int epoch() { return serial.epoch(); }
            @Override public boolean send(byte[] framed, int expectedEpoch) {
                return serial.send(framed, expectedEpoch, () -> serial.epoch() == expectedEpoch, () -> {
                    if (isActive()) ui.post(buzzer::cancel);
                });
            }
            @Override public void status(String message) {
                audioScreen.setBuzzerStatus(message);
                snackbar.show(message, null, null);
            }
        });

        blackboxScreen = new BlackboxScreen(this, new BlackboxScreen.Actions() {
            @Override
            public void onRefreshBlackbox() {
                serial.send(OpenFytProtocol.cmdFeatures());
                boolean ok = serial.send(OpenFytProtocol.cmdBlackbox());
                snackbar.show(ok ? "Requested latest Black-Box log" : "Connect MCU UART to fetch Black-Box log", null, null);
            }

            @Override
            public void onClearCanCounters() {
                beginWrite(Write.CLEAR, null);
            }

            @Override
            public void onCopyBlackbox(String report) {
                copyToClipboard("OpenFYT Black-Box", report);
            }

            @Override
            public void onBenchConfirm(long imageId) {
                if (serial.isNative()) {
                    snackbar.show("Bench confirmation requires the USB bench adapter", null, null);
                    return;
                }
                pendingBenchConfirmId = imageId;
                boolean ok = serial.send(OpenFytProtocol.cmdBenchConfirm(imageId));
                if (!ok) pendingBenchConfirmId = -1;
                snackbar.show(ok ? "Arming bench confirmation (F4 04)…" : "MCU UART not connected", null, null);
            }

            @Override
            public void onDumpRawSettings() {
                boolean ok = serial.send(OpenFytProtocol.cmdRawSettings());
                snackbar.show(ok ? "Reading raw MCU settings (F4 08)" : "MCU UART not connected", null, null);
            }
        });

        updaterScreen = new UpdaterScreen(this, new UpdaterScreen.Actions() {
            @Override
            public void onPickFile() {
                Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("*/*");
                i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);      // The update file and its .sig.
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
                            if (!isActive()) return;
                            updaterScreen.setReleaseResult(res, appVer);
                            snackbar.show(res.firmwareAsset != null
                                    ? "Found " + res.firmwareAsset.name + " in " + res.latestFirmware.tagName
                                    : (res.companionUpdateAvailable ? "Newer Companion release available on GitHub" : "Checked GitHub Releases"),
                                    null, null);
                        });
                    } catch (Exception e) {
                        ui.post(() -> {
                            if (!isActive()) return;
                            String msg = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
                            updaterScreen.setReleaseError(msg);
                            snackbar.show("GitHub check failed: " + msg, null, null);
                        });
                    }
                }, "OpenFYT-GitHubCheck").start();
            }

            @Override
            public void onDownloadGitHubFirmware(GitHubReleaseChecker.Asset asset, GitHubReleaseChecker.Asset signature) {
                updaterScreen.setDownloadingFirmware(true);
                snackbar.show("Downloading " + asset.name + "…", null, null);
                new Thread(() -> {
                    try {
                        byte[] bytes = GitHubReleaseChecker.downloadFirmware(asset);
                        byte[] sig = GitHubReleaseChecker.downloadSignature(signature);
                        File staged = Staging.writeBytes(MainActivity.this, bytes, sig);
                        ui.post(() -> {
                            if (!isActive()) return;
                            updaterScreen.setDownloadingFirmware(false);
                            updaterScreen.setStagedAndValidate(staged);
                        });
                    } catch (Exception e) {
                        ui.post(() -> {
                            if (!isActive()) return;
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
                if (power.busy() || write != null) return "Wait for the current MCU operation";
                if (serial.isConnected()) {
                    pendingFile = validatedFile;
                    beginWrite(Write.FLASH, null);
                    return write == null ? "Backup failed" : "Saving policy before update…";
                }
                String result = updaterScreen.stillReady(validatedFile)
                        ? fyt.flashMcuRouteB(validatedFile, updaterScreen.signatureFor(validatedFile),
                                updaterScreen.validatedHash())
                        : "Update cancelled. Recheck vehicle readiness and image.";
                if (result.startsWith("QUEUED:")) {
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
            @Override public void onGpsCalibration() { offerGps(); }
            @Override public void onGpsHistory() { showGpsHistory(null); }
            @Override
            public void onRefreshCan() {
                if (!serial.isConnected()) serial.connectPreferred();
                long now = android.os.SystemClock.elapsedRealtime();
                boolean ok = sendPolled(OpenFytProtocol.cmdDiag(), now);
                sendPolled(OpenFytProtocol.cmdCanStatus(), now);
                sendPolled(OpenFytProtocol.cmdCanConfigGet(), now);
                sendPolled(OpenFytProtocol.cmdCanRulesGet(), now);
                sendPolled(OpenFytProtocol.cmdCanFiltersGet(), now);
                snackbar.show(ok ? "Refreshed CAN-box telemetry (F2 + F5 00/03)" : "Connect MCU UART for live CAN telemetry", null, null);
            }

            @Override
            public void onApplyCanConfig(int profile, int uartMode, int autoAckMs, int flags, int silentS, int stuckKeyDs) {
                boolean ok = sendOption(OpenFytProtocol.cmdCanConfigSet(profile, uartMode, autoAckMs, flags, silentS, stuckKeyDs));
                if (!ok) snackbar.show("MCU UART not connected", null, null);
            }

            @Override
            public void onSetTapMask(int mask) {
                boolean ok = requestTap(mask);
                snackbar.show(ok ? "CAN tap change queued" : "Cannot queue CAN tap change", null, null);
            }

            @Override
            public void onInjectFrame(boolean tx, byte[] data) {
                boolean ok = sendOption(OpenFytProtocol.cmdCanInject(tx, data));
                if (!ok) snackbar.show("MCU UART not connected", null, null);
            }

            @Override
            public void onAutoBaud(boolean start) {
                boolean ok = sendOption(OpenFytProtocol.cmdCanAutoBaud(start));
                if (ok && start) ui.postDelayed(() -> {
                    if (isActive()) sendOption(OpenFytProtocol.cmdCanStatus());
                }, 1800);
                snackbar.show(ok ? (start ? "Started passive CAN auto-baud scan (F5 08)" : "Stopped CAN auto-baud scan (F5 08)") : "MCU UART not connected", null, null);
            }

            @Override
            public void onLoopbackTest() {
                boolean ok = sendOption(OpenFytProtocol.cmdCanLoopback());
                snackbar.show(ok ? "Sent USART2 loopback self-test (F5 09)" : "MCU UART not connected", null, null);
            }

            @Override
            public void onSetCanFilter(int slot, int type, int action, int intervalDs) {
                boolean ok = sendOption(OpenFytProtocol.cmdCanFilterSet(slot, type, action, intervalDs));
                if (!ok) snackbar.show("MCU UART not connected", null, null);
            }

            @Override
            public void onSetCanRule(int slot, int profile, int type, int offset, int mask, int match, int target, int arg, int flags) {
                boolean ok = sendOption(OpenFytProtocol.cmdCanRuleSet(slot, profile, type, offset, mask, match, target, arg, flags));
                if (!ok) snackbar.show("MCU UART not connected", null, null);
            }

            @Override
            public void onSendVehicleState(int flags, int speedKmh, int illumPct) {
                // Manual F1 06 ownership (AIP-024): only this handler drives the 5 s vehicle-state
                // lease; AudioData.MANUAL_F1_06_ONLY records that no automatic bridge exists.
                if (updating || write != null) {
                    snackbar.show("Wait for the current operation", null, null);
                    return;
                }
                boolean ok = serial.send(OpenFytProtocol.cmdVehicleState(flags, speedKmh, illumPct));
                if (!ok) snackbar.show("MCU UART not connected", null, null);
            }

            @Override
            public void onClearCanCounters() {
                beginWrite(Write.CLEAR, null);
            }

            @Override
            public void onResetCanConfig() {
                boolean ok = sendOption(OpenFytProtocol.cmdCanReset());
                if (!ok) snackbar.show("MCU UART not connected", null, null);
            }

            @Override
            public void onAnalyzeDecoder(String[] rows) {
                if (rows != null) {
                    analyzeDecoder(rows, new Uri[0]);
                    return;
                }
                try {
                    startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
                            .addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
                            .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true), REQ_DECODER_ANALYSIS);
                } catch (android.content.ActivityNotFoundException e) {
                    snackbar.show("No document picker installed", null, null);
                }
            }

            @Override
            public void onCompareTrials(java.io.File[] files) {
                Uri[] saved = new Uri[files.length];
                for (int i = 0; i < files.length; i++) saved[i] = Uri.fromFile(files[i]);
                analyzeDecoder(null, saved, true);
            }

            @Override
            public void onExportDecoder(String[] rows) {
                exportDecoderFile(rows, false);
            }

            @Override
            public void onExportConfidence(String report) {
                exportDecoderFile(new String[]{report}, true);
            }

            @Override
            public void onCopyCanLog(String text) {
                copyToClipboard("OpenFYT CAN Log", text);
            }
        });

        powerScreen = new PowerScreen(this, power);
        panels[6] = powerScreen.root;
        stockMcuScreen = new StockMcuScreen(this, new StockMcuScreen.Actions() {
            @Override
            public boolean onSendRaw(byte[] frame, String feedback) {
                return onSendRawBatch(new byte[][]{frame}, feedback);
            }

            @Override
            public boolean onSendRawBatch(byte[][] frames, String feedback) {
                if (serial.isNative()) {
                    snackbar.show("Stock MCU replies require the USB bench adapter", null, null);
                    return false;
                }
                int epoch = serial.epoch();
                for (byte[] frame : frames) if (!supported(frame)) {
                    snackbar.show("This command is disabled in the connected MCU firmware", null, null);
                    return false;
                }
                int failed = StockMcu.queueBatch(frames, frame -> serial.send(frame, epoch, null,
                        () -> snackbar.show("Stock write failed. Check MCU state before retrying.", null, null)));
                boolean ok = failed < 0;
                String failure = !serial.isConnected()
                        ? "MCU UART not connected"
                        : failed == 0
                            ? "Could not queue the first stock frame; the USB writer is busy"
                            : "Batch stopped at frame " + (failed + 1)
                                + "; earlier frames were queued and may already execute";
                snackbar.show(ok ? "Queued for USB: " + feedback : failure, null, null);
                return ok;
            }

            @Override
            public boolean allowPowerDelay(int opcode, int value) {
                long now = android.os.SystemClock.elapsedRealtime();
                boolean legacyUnsupported = power.missing || (power.caps != null && !power.caps.supported());
                if (legacyUnsupported)
                    return StockMcu.powerDelayAllowed(opcode, value, 0, 0);
                boolean timersOk = power.fresh(12, now) && power.timers != null;
                boolean profileOk = opcode != 0x7F || (power.fresh(1, now) && power.current != null);
                if (!timersOk || !profileOk) {
                    snackbar.show(opcode == 0x7F
                            ? "Waiting for fresh F6 power status and profile before sending 7F"
                            : "Waiting for fresh F6 power timers before sending 7E", null, null);
                    if (serial.isConnected() && !updating && !power.busy()) {
                        if (power.caps == null) serial.send(OpenFytProtocol.cmdFeatures());
                        else {
                            if (!profileOk) power.refresh(Power.Read.POLICY, now);
                            if (!timersOk) power.refresh(Power.Read.TIMERS, now);
                        }
                    }
                    return false;
                }
                int profile = power.current != null ? power.current.b[1] : 0;
                return StockMcu.powerDelayAllowed(opcode, value, profile, power.timers.flags);
            }

            @Override
            public boolean stockPowerRun() {
                long now = SystemClock.elapsedRealtime();
                if (power.timers != null && power.fresh(12, now)) return power.timers.state == 3;
                // Stock firmware may not expose F6. ACC plus host power is only a proxy; a
                // complete 01 00 00 reply remains the proof that the ready gate reopened.
                return lastDiag != null && lastDiag.acc() && lastDiag.hostPowered();
            }

            @Override
            public int serialEpoch() { return serial.epoch(); }
        });
        panels[7] = stockMcuScreen.root;
        dashboardScreen.intelligent.setOnClickListener(v -> selectDestination(6, true));
        blackboxScreen.root.addView(M3Components.tonalButton(this, "Power event history", R.drawable.ic_nav_power, v -> {
            selectDestination(6, true);
            powerScreen.open(6);
        }), 0);
        panels[0] = dashboardScreen.root;
        panels[1] = policyScreen.root;
        panels[2] = audioScreen.root;
        panels[3] = blackboxScreen.root;
        panels[4] = updaterScreen.root;
        panels[5] = canBusScreen.root;
    }

    private final Runnable liveRefresh = () -> {
        if (!isActive()) return;
        long now = android.os.SystemClock.elapsedRealtime();
        sendDiag();
        sendPolled(OpenFytProtocol.cmdStatus(), now);
    };

    private void readAudio() {
        serial.send(AudioData.cmdOptions());
        sendOption(AudioData.cmdStats(false));
        sendOption(AudioData.cmdTrace());
        if (write == null) serial.send(OpenFytProtocol.cmdPolicyGet());
    }

    /**
     * Coalesced profile/restore transaction (AIP-023): read baseline policy and options, merge
     * by field/flag, write only what changed, then read back BOTH and verify RAM separately
     * from the asynchronous flash save.
     */
    private void writeBoth(int[] policy, int[] options) {
        writeBoth(policy, options, null);
    }

    private void writeBoth(int[] policy, int[] options, String profile) {
        pendingProfile = null;
        if (policyScreen != null && policyScreen.isDirty()) {
            snackbar.show("Apply or discard policy edits first", null, null);
            return;
        }
        if (power.busy() || write != null) {
            snackbar.show("Wait for the current operation", null, null);
            return;
        }
        pendingProfile = profile;
        coalescePolicy = policy;
        coalesceOptions = options;
        sparseCoalesce = false;
        coalescePolicy16Set = coalescePolicy16Clear = 0;
        coalesceDone = null;
        baselinePolicy = baselineOptions = null;
        stage = Stage.READ_POLICY;
        write = Write.COALESCE;
        desired = null;
        awaitingAck = checking = false;
        request(OpenFytProtocol.cmdPolicyGet());
    }

    /**
     * Applies sparse field patches (and an optional POLICY_REV_MUTE bit delta) on top of the
     * freshly read policy and options through the verified coalesced transaction (AIP-023).
     * Only changed bytes are written, and both RAM read-backs are verified.
     */
    private void writeCoalescedPatch(int[] policyPatch, int[] optionsPatch,
                                     int policy16Set, int policy16Clear, Runnable onVerified) {
        pendingProfile = null;
        if (policyScreen != null && policyScreen.isDirty()) {
            snackbar.show("Apply or discard policy edits first", null, null);
            return;
        }
        if (power.busy() || write != null) {
            snackbar.show("Wait for the current operation", null, null);
            return;
        }
        coalescePolicy = policyPatch;
        coalesceOptions = optionsPatch;
        sparseCoalesce = true;
        coalescePolicy16Set = policy16Set;
        coalescePolicy16Clear = policy16Clear;
        coalesceDone = onVerified;
        baselinePolicy = baselineOptions = null;
        stage = Stage.READ_POLICY;
        write = Write.COALESCE;
        desired = null;
        awaitingAck = checking = false;
        request(OpenFytProtocol.cmdPolicyGet());
    }

    private enum Write { APPLY, REPLACE, AUDIO, RESET, CLEAR, PREVIEW, FLASH, COALESCE }
    private enum Stage { READ_POLICY, READ_OPTIONS, WRITE_POLICY, WRITE_OPTIONS, VERIFY_POLICY, VERIFY_OPTIONS }
    private int[] audioBaseline, nextAudio;
    private int[] coalescePolicy, coalesceOptions, baselinePolicy, baselineOptions;
    private boolean sparseCoalesce;
    private int coalescePolicy16Set, coalescePolicy16Clear;
    private Runnable coalesceDone;
    private Stage stage;
    private boolean readbackPolicyOk, readbackOptionsOk;
    private String pendingProfile;
    private Write write;
    private int[] desired;
    private boolean awaitingAck, checking;
    private File pendingFile;
    private final Runnable timeout = () -> {
        finishWrite("Timed out. Read the MCU before retrying.");
        invalidateLinkWrites();
    };

    private volatile int writeGeneration;

    private void finishWrite(String message) {
        writeGeneration++;
        ui.removeCallbacks(timeout);
        write = null;
        pendingFile = null;
        awaitingAck = checking = false;
        nextAudio = null;
        pendingProfile = null;
        coalescePolicy = coalesceOptions = baselinePolicy = baselineOptions = null;
        sparseCoalesce = false;
        coalescePolicy16Set = coalescePolicy16Clear = 0;
        coalesceDone = null;
        stage = null;
        if (message != null) snackbar.show(message, null, null);
    }

    private void request(byte[] frame) {
        ui.removeCallbacks(timeout);
        int id = ++writeGeneration;
        int epoch = serial.epoch();
        if (!serial.send(frame, epoch, () -> writeGeneration == id && serial.epoch() == epoch, () -> {
            if (isActive() && writeGeneration == id) {
                finishWrite("MCU transfer incomplete. Read the MCU before retrying.");
                invalidateLinkWrites();
            }
        })) {
            finishWrite("MCU UART unavailable. Operation stopped.");
            invalidateLinkWrites();
        }
        else ui.postDelayed(timeout, 2500);
    }

    private void beginWrite(Write operation, int[] values) {
        pendingProfile = null;
        if (power.busy() || write != null) {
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
        if (write == Write.COALESCE) return handleCoalesce(p);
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
            finishWrite(same ? AudioData.verification("Policy verified in MCU RAM", flashState())
                    : "Policy RAM read-back mismatch. Read MCU to review.");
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
                File flashFile = pendingFile;
                String result = updaterScreen.stillReady(flashFile)
                        ? fyt.flashMcuRouteB(flashFile, updaterScreen.signatureFor(flashFile),
                                updaterScreen.validatedHash())
                        : "Update cancelled. Recheck telemetry and image.";
                if (result.startsWith("QUEUED:")) {
                    quietForUpdate();
                    result += "\nWait for the unit to restart, then read health and version on the Dashboard.";
                }
                updaterScreen.showResult(result);
                finishWrite(result);
            } else {
                // Only what the user edited replaces what the controller holds now.
                int[] baseline = policyScreen.baseline();
                if (pendingProfile != null) desired = AudioData.profilePolicy(pendingProfile, current.raw);
                if (write == Write.APPLY) {
                    if (baseline == null) {
                        finishWrite("Refresh the policy before applying changes.");
                        return true;
                    }
                    desired = AudioData.mergePolicy(baseline, desired, current.raw);
                }
                int powerHyst = power.current != null ? power.current.b[20] : 0;
                String error = write == Write.RESET ? null : OpenFytProtocol.validatePolicyValues(desired, powerHyst);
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
            finishWrite(same ? AudioData.verification("Audio options verified in MCU RAM", flashState())
                    : "Audio options RAM read-back mismatch. Refresh to review.");
            return true;
        }
        if (audioBaseline != null) {
            desired = AudioData.mergeOptions(audioBaseline, desired, current);
            if (desired == null) {
                finishWrite("Audio options changed on the MCU. Refresh and review before applying.");
                return true;
            }
        }
        if (AudioData.check(desired) != null) {
            finishWrite("Not applied. " + AudioData.check(desired));
            return true;
        }
        awaitingAck = true;
        request(AudioData.cmdSetOptions(desired));
        return true;
    }

    private int flashState() { return lastDiag != null ? lastDiag.settingsState : -1; }

    /** Coalesced profile/restore state machine: baseline reads, conditional writes, dual read-back. */
    private boolean handleCoalesce(byte[] p) {
        if (p.length < 2) return false;
        if (stage == Stage.WRITE_POLICY || stage == Stage.WRITE_OPTIONS) {
            boolean whole = stage == Stage.WRITE_POLICY;
            int op = whole ? 241 : 244;
            int sub = whole ? 4 : 12;
            if ((p[0] & 255) != op) return false;
            if (p[1] == -1 && p.length >= 3 && p[2] == sub) {
                finishWrite("MCU rejected the " + (whole ? "policy" : "audio options"));
                invalidateLinkWrites();
                return true;
            }
            if (p[1] != sub) return p[1] == 0;
            if (p.length != 3 || p[2] != 0) {
                finishWrite("Unexpected MCU acknowledgement");
                invalidateLinkWrites();
                return true;
            }
            if (stage == Stage.WRITE_POLICY && coalesceOptions != null) {
                stage = Stage.WRITE_OPTIONS;
                request(AudioData.cmdSetOptions(coalesceOptions));
            } else startCoalesceVerify();
            return true;
        }
        if (stage == Stage.READ_POLICY) {
            OpenFytProtocol.Policy current = OpenFytProtocol.Policy.decode(p);
            if (current == null) return false;
            baselinePolicy = current.raw;
            showPolicy(current);
            stage = Stage.READ_OPTIONS;
            request(AudioData.cmdOptions());
            return true;
        }
        int[] currentOptions = AudioData.options(p);
        if (currentOptions == null) return false;
        if (stage == Stage.READ_OPTIONS) {
            baselineOptions = currentOptions;
            int[] targetPolicy = coalescePolicy;
            int[] targetOptions = coalesceOptions;
            if (pendingProfile != null) {
                targetPolicy = AudioData.profilePolicy(pendingProfile, baselinePolicy);
                targetOptions = AudioData.profileOptions(pendingProfile);
            } else if (sparseCoalesce) {
                targetPolicy = AudioData.mergePatch(baselinePolicy, coalescePolicy);
                targetOptions = AudioData.mergePatch(baselineOptions, coalesceOptions);
                if (targetPolicy != null && (coalescePolicy16Set != 0 || coalescePolicy16Clear != 0)) {
                    int mask = coalescePolicy16Set | coalescePolicy16Clear;
                    targetPolicy[16] = (targetPolicy[16] & ~mask) | coalescePolicy16Set;
                }
            }
            int powerHyst = power.current != null ? power.current.b[20] : 0;
            if (targetPolicy != null) {
                String error = OpenFytProtocol.validatePolicyValues(targetPolicy, powerHyst);
                if (error != null) { finishWrite("Not applied. " + error); return true; }
            }
            if (targetOptions != null) {
                String error = AudioData.check(targetOptions);
                if (error != null) { finishWrite("Not applied. " + error); return true; }
            }
            boolean policyDiff = targetPolicy != null && !Arrays.equals(baselinePolicy, targetPolicy);
            boolean optionsDiff = targetOptions != null && !Arrays.equals(baselineOptions, targetOptions);
            coalescePolicy = targetPolicy;
            coalesceOptions = targetOptions;
            if (!policyDiff && !optionsDiff) {
                audioScreen.load(baselineOptions);
                finishWrite("Backup already matches MCU");
                return true;
            }
            if (policyDiff) {
                stage = Stage.WRITE_POLICY;
                request(OpenFytProtocol.cmdApply(coalescePolicy));
            } else {
                stage = Stage.WRITE_OPTIONS;
                request(AudioData.cmdSetOptions(coalesceOptions));
            }
            return true;
        }
        if (stage == Stage.VERIFY_POLICY) {
            OpenFytProtocol.Policy readback = OpenFytProtocol.Policy.decode(p);
            if (readback == null) return false;
            readbackPolicyOk = coalescePolicy == null || Arrays.equals(readback.raw, coalescePolicy);
            if (readbackPolicyOk) showPolicy(readback);
            stage = Stage.VERIFY_OPTIONS;
            request(AudioData.cmdOptions());
            return true;
        }
        if (stage == Stage.VERIFY_OPTIONS) {
            readbackOptionsOk = coalesceOptions == null || Arrays.equals(currentOptions, coalesceOptions);
            if (readbackOptionsOk) audioScreen.load(currentOptions);
            // Only a fully verified RAM read-back of both policy and options may commit UI-side intent.
            if (readbackPolicyOk && readbackOptionsOk && coalesceDone != null) coalesceDone.run();
            finishWrite(AudioData.verification(readbackPolicyOk, readbackOptionsOk, flashState()));
            return true;
        }
        return false;
    }

    private void startCoalesceVerify() {
        readbackPolicyOk = coalescePolicy == null;
        readbackOptionsOk = coalesceOptions == null;
        stage = Stage.VERIFY_POLICY;
        request(OpenFytProtocol.cmdPolicyGet());
    }

    private void showPolicy(OpenFytProtocol.Policy policy) {
        if (policy != null && policy.raw.length >= 22) {
            policyBusSum = Math.max(0, Math.min(4, policy.raw[21]));
            AdbTelemetry.SHARED.setCanBusSumMode(policyBusSum);
            canBusScreen.setBusSumMode(policyBusSum);
        }
        policyScreen.loadPolicy(policy);
        audioScreen.updatePolicy(policy.raw);
    }

    /** Nothing else should talk to the MCU, and the screen should stay on, while it is being written. */
    private void quietForUpdate() {
        updating = true;
        serial.suspendForUpdate();
        powerLink(false);
        audioScreen.stopDucking();
        getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        autoPoll = benchKeepAlive = false;
        ui.removeCallbacks(livePoll);
        ui.removeCallbacks(keepAliveTask);
        ui.removeCallbacks(liveRefresh);
        getPreferences(MODE_PRIVATE).edit().putBoolean("tempFeed", false).apply();
        BootReceiver.setEnabled(this, false);
        ThermalFeedService.stop(this);
        dashboardScreen.stopSwitches();
        updaterScreen.lockAfterDispatch();
    }

    @Override
    public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        if (!isActive()) return;
        if (request == REQ_GPS) {
            if (checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION)
                    == android.content.pm.PackageManager.PERMISSION_GRANTED) startGps();
            else snackbar.show("Precise location is required for GPS speed calibration", null, null);
            return;
        }
        if (request != REQ_NOTIFY) return;
        boolean granted = results.length > 0 && results[0] == android.content.pm.PackageManager.PERMISSION_GRANTED;
        ThermalFeedService.start(this, started -> {
            if (!isActive()) return;
            if (!started) {
                if (dashboardScreen != null) dashboardScreen.setTempFeedChecked(false);
                getPreferences(MODE_PRIVATE).edit().putBoolean("tempFeed", false).apply();
                BootReceiver.setEnabled(MainActivity.this, false);
            }
            snackbar.show(!started ? "Android blocked starting background thermal feed"
                    : granted ? "Background SoC thermal feed started"
                    : "Thermal feed started without a visible notification", null, null);
        });
    }

    @Override
    protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putBoolean("updating", updating);
        state.putBoolean("keepAlive", benchKeepAlive);
        state.putString("powerExport", powerScreen.export);
        state.putInt("powerPage", powerScreen.page);
        state.putBoolean("powerBusy", power.busy());
        if (power.dirty()) {
            state.putIntArray("powerBase", power.base.b);
            state.putIntArray("powerDraft", power.draft.b);
        }
        if (policyScreen != null) policyScreen.saveState(state);
        if (audioScreen != null) audioScreen.saveState(state);
        if (updaterScreen != null) updaterScreen.saveState(state);
    }

    @Override
    protected void onStop() {
        closeGps();
        if (audioScreen != null) audioScreen.cleanup();
        if (canBusScreen != null) canBusScreen.cleanup();
        foreground = false;
        ui.removeCallbacks(motionRefresh);
        ui.removeCallbacks(liveRefresh);
        ui.removeCallbacks(keepAliveTask);
        powerScreen.chart.gap();
        power.vehicleAt = 0;
        ui.removeCallbacks(livePoll);
        if (power.busy()) power.fail("Activity stopped");
        else power.stop(power.notice);
        if (audioScreen != null) audioScreen.stopDucking();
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
        snackbar.show(ok ? "Request sent · Awaiting telemetry" : "MCU UART not connected", null, null);
    }

    private void selectDestination(int index, boolean animate) {
        activeTab = index;
        if (index == 6) nextHealth = 0;
        if (index == 6) powerScreen.refresh(android.os.SystemClock.elapsedRealtime(), true);
        screenTitle.setText(DEST_TITLES[index]);
        topRefreshBtn.setVisibility(index == 0 ? View.VISIBLE : View.GONE);
        for (int i = 0; i < panels.length; i++) {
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
        foreground = true;
        motionRefresh.run();
        ui.removeCallbacks(livePoll);
        ui.removeCallbacks(keepAliveTask);
        if (!updating) {
            ui.post(livePoll);
            if (benchKeepAlive) ui.post(keepAliveTask);
            if (serial != null && !serial.isConnected()) {
                serial.connectPreferred();
            }
        }
        if (dashboardScreen != null) {
            dashboardScreen.setTempFeedChecked(ThermalFeedService.isRunning());
        }
    }

    @Override
    protected void onDestroy() {
        alive = false;
        closeGps();
        if (decoderBusy != null) {
            try { decoderBusy.dismiss(); } catch (RuntimeException ignored) {}
            decoderBusy = null;
        }
        if (audioScreen != null) audioScreen.cleanup();
        if (canBusScreen != null) canBusScreen.cleanup();
        if (audioScreen != null) audioScreen.stopDucking();
        ui.removeCallbacks(motionRefresh);
        ui.removeCallbacks(liveRefresh);
        if (buzzer != null) buzzer.cancel();
        if (audio != null) audio.reset();
        autoPoll = false;
        benchKeepAlive = false;
        ui.removeCallbacks(livePoll);
        ui.removeCallbacks(keepAliveTask);
        finishWrite(null);
        ui.removeCallbacks(liveRefresh);
        ui.removeCallbacksAndMessages(null);
        updaterScreen.close();
        serial.clearListener(this);
        // Release this Activity's reference. The shared link stays open only while the
        // thermal feed service (or another owner) still retains its own reference.
        serial.close();
        fyt.close();
        if (activeInstance == this) activeInstance = null;
        super.onDestroy();
    }

    @Override
    public void dump(String prefix, FileDescriptor fd, PrintWriter writer, String[] args) {
        boolean pureJson = false;
        boolean pureCan = false;
        if (args != null) {
            for (String a : args) {
                if ("--json".equals(a) || "json".equals(a)) pureJson = true;
                else if ("--can".equals(a) || "can".equals(a)) pureCan = true;
            }
        }
        if (pureJson) {
            writer.println(AdbTelemetry.SHARED.snapshotJson(System.currentTimeMillis()));
            return;
        }
        if (pureCan) {
            writer.print(AdbTelemetry.SHARED.canTapJsonLines());
            return;
        }
        super.dump(prefix, fd, writer, args);
        writer.print(prefix);
        writer.println("OpenFYT Companion ADB Snapshot (pass -- --json or -- --can for raw output):");
        writer.print(prefix);
        writer.println(AdbTelemetry.SHARED.snapshotJson(System.currentTimeMillis()));
    }

    private WriteReceipt tapReceipt;
    private int requestedTap;

    private boolean requestTap(int mask) {
        if (!supported(OpenFytProtocol.cmdCanTap(mask))) return false;
        int epoch = serial.epoch();
        long now = android.os.SystemClock.elapsedRealtime();
        if (tapReceipt != null) {
            WriteReceipt.State state = tapReceipt.status(epoch, now);
            if (state == WriteReceipt.State.QUEUED || state == WriteReceipt.State.USB_TRANSFERRED
                    || state == WriteReceipt.State.BINDER_SUBMITTED) return false;
        }
        requestedTap = mask & 3;
        WriteReceipt request = new WriteReceipt(epoch, now);
        tapReceipt = request;
        if (!serial.sendTracked(OpenFytProtocol.cmdCanTap(requestedTap), epoch, request)) return false;
        ui.postDelayed(() -> {
            if (isActive() && tapReceipt == request && request.status(serial.epoch(),
                    android.os.SystemClock.elapsedRealtime()) != WriteReceipt.State.ACKNOWLEDGED) {
                snackbar.show("CAN tap change unconfirmed. Check the current mask.", null, null);
                if (serial.isConnected() && !updating) sendOption(OpenFytProtocol.cmdCanStatus());
            }
        }, 5000);
        return true;
    }

    static String handleTapResult() {
        MainActivity a = activeInstance;
        if (a == null || !a.isActive() || a.tapReceipt == null || a.serial == null)
            return "{\"ok\":false,\"error\":\"no_tap_request\"}";
        WriteReceipt.State state = a.tapReceipt.status(a.serial.epoch(), android.os.SystemClock.elapsedRealtime());
        return "{\"ok\":true,\"mask\":" + a.requestedTap + ",\"state\":\"" + state + "\"}";
    }

    static String handleAdbRefresh() {
        MainActivity a = activeInstance;
        if (a == null || !a.isActive()) return "{\"ok\":false,\"cmd\":\"refresh\",\"error\":\"activity_not_running\"}";
        if (a.updating) return "{\"ok\":false,\"cmd\":\"refresh\",\"error\":\"update_in_progress\"}";
        if (a.serial == null || !a.serial.isConnected()) return "{\"ok\":false,\"cmd\":\"refresh\",\"error\":\"serial_disconnected\"}";
        int epoch = a.serial.epoch();
        byte[][] requests = {OpenFytProtocol.cmdHealth(), OpenFytProtocol.cmdDiag(),
                OpenFytProtocol.cmdBlackbox(), OpenFytProtocol.cmdFeatures(), OpenFytProtocol.cmdStatus(),
                OpenFytProtocol.cmdCanStatus(), OpenFytProtocol.cmdCanConfigGet(),
                OpenFytProtocol.cmdCanRulesGet(), OpenFytProtocol.cmdCanFiltersGet()};
        int queued = 0, requested = 0;
        for (byte[] request : requests) if (a.supported(request)) requested++;
        for (byte[] request : requests) {
            if (!a.supported(request)) continue;
            if (!a.serial.send(request, epoch, null, null)) break;
            queued++;
        }
        return "{\"ok\":" + (queued == requested) + ",\"cmd\":\"refresh\",\"queued\":" + queued
                + ",\"requested\":" + requested + ",\"acknowledged\":false}";
    }

    static String handleAdbTap(int mask) {
        MainActivity a = activeInstance;
        if (a == null || !a.isActive()) return "{\"ok\":false,\"cmd\":\"tap\",\"error\":\"activity_not_running\"}";
        if (a.updating) return "{\"ok\":false,\"cmd\":\"tap\",\"error\":\"update_in_progress\"}";
        if (a.serial == null || !a.serial.isConnected()) return "{\"ok\":false,\"cmd\":\"tap\",\"error\":\"serial_disconnected\"}";
        int clean = mask & 3;
        boolean ok = a.requestTap(clean);
        return "{\"ok\":" + ok + ",\"cmd\":\"tap\",\"mask\":" + clean + ",\"queued\":" + ok + ",\"acknowledged\":false}";
    }

    private void exportDecoderFile(String[] rows, boolean confidence) {
        decoderExport = rows;
        String name = (confidence ? "OpenFYT-WK2-confidence-" : "OpenFYT-2E-")
                + System.currentTimeMillis() + (confidence ? ".txt" : ".jsonl");
        Intent save = new Intent(Intent.ACTION_CREATE_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE).setType(confidence ? "text/plain" : "application/octet-stream")
                .putExtra(Intent.EXTRA_TITLE, name);
        try {
            startActivityForResult(save, REQ_DECODER_EXPORT);
        } catch (android.content.ActivityNotFoundException e) {
            decoderExport = null;
            snackbar.show("No document picker installed", null, null);
        }
    }

    private void analyzeDecoder(String[] rows, Uri[] files) {
        analyzeDecoder(rows, files, false);
    }

    private void analyzeDecoder(String[] rows, Uri[] files, boolean savedTrials) {
        android.app.AlertDialog busy = new android.app.AlertDialog.Builder(this)
                .setMessage(savedTrials ? "Comparing saved trials and updating queue…" : "Analyzing capture…")
                .setCancelable(false).show();
        decoderBusy = busy;
        new Thread(() -> {
            try {
                String report;
                DecoderComparison comparison = new DecoderComparison();
                if (rows != null) {
                    report = DecoderJsonl.analyze(new java.io.StringReader(String.join("", rows)), comparison);
                } else {
                    String single = "";
                    for (int i = 0; i < files.length; i++) {
                        try (java.io.Reader reader = new java.io.InputStreamReader(
                                getContentResolver().openInputStream(files[i]), java.nio.charset.StandardCharsets.UTF_8)) {
                            single = DecoderJsonl.analyze(reader, comparison);
                        } catch (Exception e) {
                            throw new java.io.IOException("File " + (i + 1) + " · " + e.getMessage(), e);
                        }
                    }
                    report = files.length == 1 ? single : comparison.report();
                }
                if (!comparison.hasWk2()) {
                    ui.post(() -> {
                        if (!isActive()) return;
                        new android.app.AlertDialog.Builder(this)
                                .setTitle(files.length > 1 ? "Compare captures" : "Capture analysis")
                                .setMessage(report)
                                .setNeutralButton("Copy report", (dialog, button) ->
                                        copyToClipboard("OpenFYT capture analysis", report))
                                .setPositiveButton("Close", null).show();
                    });
                    return;
                }
                DashboardMotion.Mapping[] verified = comparison.verifiedMotion();
                java.util.List<TrialPlan.Step> steps = comparison.followUps();
                String confidence = comparison.confidenceReport(savedTrials ? "Rolling saved trials"
                        : rows != null ? "Current recording" : "Selected JSONL files");
                ui.post(() -> {
                    if (!isActive()) return;
                    String display = (savedTrials || rows != null
                            ? canBusScreen.refreshAnalysisQueue(comparison, steps, savedTrials) : "") + report;
                    android.app.AlertDialog.Builder result = new android.app.AlertDialog.Builder(this).setTitle(files.length > 1 ? "Compare WK2 captures" : "WK2 capture analysis")
                            .setPositiveButton("Close", null);
                    if (verified[0] != null || verified[1] != null) {
                        StringBuilder intro = new StringBuilder("Save the following 3/3 mappings for this WK2 dashboard?");
                        for (DashboardMotion.Mapping m : verified) if (m != null) intro.append('\n').append(m.description());
                        display = intro + "\nOnly listed codes will be replaced.\n\n" + display;
                        result.setNegativeButton("Close", null).setMessage(display)
                                .setPositiveButton("Save mappings", (d, w) -> saveMotion(verified));
                    }
                    if (!steps.isEmpty()) result.setNegativeButton("Follow-ups", (d, w) -> canBusScreen.chooseFollowUp(steps));
                    String body = display;
                    java.util.function.Consumer<String> show = header -> result.setMessage(header + body)
                            .setNeutralButton("Report", (dialog, button) -> new android.app.AlertDialog.Builder(this)
                                    .setTitle("WK2 report")
                                    .setItems(new String[]{"Copy report", "Export confidence TXT"}, (d, choice) -> {
                                        if (choice == 0) copyToClipboard("OpenFYT WK2 analysis", header + report);
                                        else exportDecoderFile(new String[]{header + confidence}, true);
                                    }).show()).show();
                    String header = savedTrials || rows != null
                            ? canBusScreen.continueQueue(comparison.snapshot(), confidence, show) : "";
                    if (header != null) show.accept(header);
                });
            } catch (Exception e) {
                ui.post(() -> {
                    if (!isActive()) return;
                    if (savedTrials || rows != null) canBusScreen.interruptGuide();
                    snackbar.show("Capture analysis failed · " + e.getMessage(), null, null);
                });
            } finally {
                ui.post(() -> {
                    try {
                        if (busy.isShowing()) busy.dismiss();
                    } catch (RuntimeException ignored) {}
                    if (decoderBusy == busy) decoderBusy = null;
                });
            }
        }, "Decoder analysis").start();
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (!isActive()) return;
        if (req == REQ_DECODER_ANALYSIS) {
            if (res != RESULT_OK || data == null) return;
            ClipData items = data.getClipData();
            int count = items == null ? 1 : items.getItemCount();
            if (count < 1 || count > 12) {
                snackbar.show("Select 1–12 JSONL captures", null, null);
                return;
            }
            Uri[] files = new Uri[count];
            for (int i = 0; i < count; i++) {
                files[i] = items == null ? data.getData() : items.getItemAt(i).getUri();
                if (files[i] == null) return;
            }
            analyzeDecoder(null, files);
            return;
        }
        if (req == REQ_DECODER_EXPORT) {
            String[] rows = decoderExport;
            decoderExport = null;
            if (res != RESULT_OK) return;
            Uri uri = data == null ? null : data.getData();
            if (uri == null || rows == null) {
                snackbar.show("Export unavailable. Try again.", null, null);
                return;
            }
            new Thread(() -> {
                try (java.io.BufferedWriter writer = new java.io.BufferedWriter(new java.io.OutputStreamWriter(
                        getContentResolver().openOutputStream(uri, "wt"), java.nio.charset.StandardCharsets.UTF_8))) {
                    for (String row : rows) writer.write(row);
                } catch (Exception e) {
                    ui.post(() -> { if (isActive()) snackbar.show("Export failed", null, null); });
                    return;
                }
                ui.post(() -> { if (isActive()) snackbar.show("Export saved", null, null); });
            }, "Decoder export").start();
            return;
        }
        if (req == PowerScreen.EXPORT) {
            String content = powerScreen.export;
            if (res == RESULT_OK && data != null && data.getData() != null && content != null) {
                new Thread(() -> {
                    try (java.io.OutputStream stream = getContentResolver().openOutputStream(data.getData(), "wt")) {
                        stream.write(content.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                    } catch (Exception e) {
                        ui.post(() -> { if (isActive()) power.notice = "Export failed"; });
                        return;
                    }
                    ui.post(() -> { if (isActive()) power.notice = "Export saved"; });
                }, "Power export").start();
            }
            return;
        }
        if (req == REQ_PICK_UPDATE && res == RESULT_OK && data != null) {
            java.util.List<Uri> picked = new java.util.ArrayList<>();
            ClipData several = data.getClipData();
            for (int i = 0; several != null && i < several.getItemCount(); i++) picked.add(several.getItemAt(i).getUri());
            if (picked.isEmpty() && data.getData() != null) picked.add(data.getData());
            if (picked.isEmpty()) return;
            snackbar.show("Copying file…", null, null);
            new Thread(() -> {
                try {
                    File staged = Staging.copy(this, picked);
                    ui.post(() -> { if (isActive()) updaterScreen.setStagedAndValidate(staged); });
                } catch (Exception e) {
                    ui.post(() -> { if (isActive()) snackbar.show("Failed to stage file: " + e.getMessage(), null, null); });
                }
            }, "OpenFYT-Stage").start();
        }
    }

    @Override
    public void onFytStatus(String status, boolean connected) {
        if (!isActive()) return;
        if (!connected) {
            dashboardScreen.clearMainSignals();
            closeGps();
            dashboardMotion.disconnect();
            motionRefresh.run();
            canBusScreen.resetDecoder();
            AdbTelemetry.SHARED.resetOnDisconnect();
        }
        AdbTelemetry.SHARED.setFytStatus(status, connected);
        fytChip.update(this,
                connected ? R.drawable.ic_check_circle : R.drawable.ic_warning,
                connected ? "FYT: Ready" : "FYT: Offline",
                connected ? M3Tokens.SUCCESS_CONTAINER : M3Tokens.WARNING_CONTAINER,
                connected ? M3Tokens.ON_SUCCESS_CONTAINER : M3Tokens.ON_WARNING_CONTAINER);
        fytChip.root.setContentDescription(status);
        dashboardScreen.updateLinkStatus(status, serial != null ? serial.status() : null);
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
        if (!isActive()) return;
        currentMcuVersion = version;
        AdbTelemetry.SHARED.setMcuVersion(version);
        dashboardScreen.updateMcuVersion(version);
        updaterScreen.setMcuVersion(version);
    }

    @Override
    public void onMainSignal(int code, String value) {
        if (!isActive()) return;
        String line = AdbTelemetry.SHARED.recordFytSignal("main", code, value, System.currentTimeMillis());
        Log.i("OpenFYT.FYT", line);
        dashboardScreen.updateMainSignal(code, value);
    }

    @Override public void onDecoderVersion(String version) { if (isActive()) canBusScreen.decoderVersion(version); }
    @Override public void onDecoderUpdater(int code, int value) { if (isActive()) canBusScreen.decoderUpdater(code, value); }

    @Override
    public void onDecoderChunk(int[] ints) {
        if (!isActive()) return;
        canBusScreen.captureCallback(DecoderStream.CODE, ints);
    }

    @Override
    public void onDecoderFrame(byte[] frame) {
        if (!isActive()) return;
        String decoded = OpenFytProtocol.decodeCanFrame(frame, policyBusSum);
        AdbTelemetry.SHARED.recordFytSignal("can", DecoderStream.CODE, decoded, System.currentTimeMillis());
        long now = android.os.SystemClock.elapsedRealtime();
        dashboardMotion.frame(now, frame);
        if (gps != null) gps.frame(now, frame);
        canBusScreen.showDecoderFrame(frame, decoded);
    }

    @Override
    public void onCanModuleSignal(int code, int[] ints) {
        if (!isActive()) return;
        long now = android.os.SystemClock.elapsedRealtime();
        dashboardMotion.callback(now, code, ints);
        if (!dashboardMotion.wk2()) closeGps();
        if (gps != null && code == 1031) gps.callback(now, ints);
        if (code == 1000) motionRefresh.run();
        if (ints != null) canBusScreen.captureCallback(code, ints);
        if (ints != null && ints.length == 1) canBusScreen.onSyuReport(code, ints[0]);
        String line = AdbTelemetry.SHARED.recordFytSignal("can", code,
                ints == null ? "[]" : Arrays.toString(ints), System.currentTimeMillis());
        Log.i("OpenFYT.FYT", line);
    }

    @Override
    public void onSerialStatus(String status, boolean connected) {
        if (!isActive()) return;
        AdbTelemetry.SHARED.setSerialStatus(status, connected);
        updaterScreen.updateSerialStatus(status, connected);
        if (connected != power.connected) {
            lastPolled.clear();
            policyReadRequested = false;
            powerLink(connected);
        }
        if (!connected) {
            firmwareFeatures = null;
            canBusScreen.updateOptions(null);
            stockMcuScreen.updateOptions(null);
            audioScreen.setAudioLogSupported(true, true);
            invalidateLinkWrites();
            lastDiag = null;
            pendingBenchConfirmId = -1;
            AdbTelemetry.SHARED.resetOnDisconnect();
            updaterScreen.updateDiag(null);
            audio.reset();
            dashboardScreen.clearTelemetry();
            audioScreen.disconnected();
            audioScreen.updateCanStatus(null);
            policyScreen.disconnected();
            stockMcuScreen.disconnected();
            canBusScreen.disconnected();
            if (write != null) finishWrite("MCU UART disconnected. Check MCU state.");
        } else {
            diagSchedule.invalidate();
        }
        if (benchKeepAlive && !serial.isUsbSelected()) {
            benchKeepAlive = false;
            ui.removeCallbacks(keepAliveTask);
            dashboardScreen.restoreSwitches(autoPoll, false);
        }
        serialChip.update(this,
                connected ? R.drawable.ic_check_circle : 0,
                connected ? (serial.isNative() ? "FYT UART" : "USB · 115200") : "UART options",
                connected ? M3Tokens.TERTIARY_CONTAINER : M3Tokens.SURFACE_CONTAINER_HIGH,
                connected ? M3Tokens.ON_TERTIARY_CONTAINER : M3Tokens.ON_SURFACE_VARIANT);
        serialChip.root.setContentDescription(status);
        dashboardScreen.updateLinkStatus(null, status);
    }

    @Override
    public void onFrame(byte[] payload) {
        if (!isActive()) return;
        if (payload.length > 0 && payload[0] == (byte) 0xF6) {
            long wall = System.currentTimeMillis();
            long now = android.os.SystemClock.elapsedRealtime();
            power.receive(payload, now, wall);
            power.refreshVehicle(now);
            if (power.live != null) AdbTelemetry.SHARED.recordPowerLive(power.live, wall);
            policyScreen.setPowerLowHystAdc(power.current != null ? power.current.b[20] : 0);
            return;
        }
        OpenFytProtocol.Policy legacy = OpenFytProtocol.Policy.decode(payload);
        if (legacy != null) power.legacyLow = legacy.raw[0] == 0 ? 64 : legacy.raw[0];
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
        if (payload.length == 5 && (payload[0] & 0xFF) == 0xF1 && (payload[1] & 0xFF) == 6) {
            power.vehicleState((payload[2] & 16) != 0 || (payload[3] & 0xFF) != 0,
                    android.os.SystemClock.elapsedRealtime());
            snackbar.show(String.format(java.util.Locale.US,
                    "MCU accepted vehicle state: flags=0x%02X speed=%d km/h illum=%d%%",
                    payload[2] & 0xFF, payload[3] & 0xFF, payload[4] & 0xFF), null, null);
            sendOption(OpenFytProtocol.cmdCanStatus());
            return;
        }
        if (payload.length == 3 && (payload[0] & 0xFF) == 0xF4 && (payload[1] & 0xFF) == 4) {
            int st4 = payload[2] & 0xFF;
            if (st4 == 2 && pendingBenchConfirmId >= 0) {
                long id = pendingBenchConfirmId;
                serial.send(OpenFytProtocol.cmdBenchConfirm(id));
                snackbar.show("Committing bench confirmation (F4 04)…", null, null);
            } else {
                pendingBenchConfirmId = -1;
                snackbar.show(st4 == 0 ? "Trial image confirmed in MCU flash (F4 04)"
                        : "MCU refused trial confirmation (F4 04)", null, null);
                if (st4 == 0) serial.send(OpenFytProtocol.cmdHealth());
            }
            return;
        }
        java.util.List<OpenFytProtocol.MacroEntry> macros = OpenFytProtocol.decodeMacros(payload);
        if (macros != null) {
            policyScreen.updateMacros(macros);
            return;
        }
        if (payload.length == 4 && (payload[0] & 0xFF) == 0xF4 && (payload[1] & 0xFF) == 7) {
            int slot = payload[2] & 0xFF;
            boolean ok = payload[3] == 0;
            snackbar.show(ok ? "Saved macro slot " + slot + " (F4 07)" : "MCU refused macro slot " + slot, null, null);
            if (ok) serial.send(OpenFytProtocol.cmdMacrosGet());
            return;
        }
        if (payload.length > 2 && (payload[0] & 0xFF) == 0xF4 && (payload[1] & 0xFF) == 8) {
            blackboxScreen.showRawSettings(payload);
            return;
        }
        OpenFytProtocol.StatusReport st = OpenFytProtocol.decodeStatus(payload);
        if (st != null) {
            AdbTelemetry.SHARED.recordStatus(st, System.currentTimeMillis());
            dashboardScreen.updateFanMode(st.fanMode, st.overtemp);
            blackboxScreen.updateStatus(st);
            updaterScreen.setImageId(st.imageId);
            return;
        }
        OpenFytProtocol.HealthReport h = OpenFytProtocol.decodeHealth(payload);
        if (h != null) {
            AdbTelemetry.SHARED.recordHealth(h, System.currentTimeMillis());
            long now = android.os.SystemClock.elapsedRealtime();
            if (power.connected && lastHealth != 0 && now - lastHealth > 6500 && power.failures[4] >= 3)
                powerLink(true);
            lastHealth = now;
            if (audio.health(h)) {
                invalidateLinkWrites();
                powerLink(true);
                serial.send(OpenFytProtocol.cmdBlackbox());
                power.due[7] = 0;
                lastDiag = null;
                AdbTelemetry.SHARED.resetOnDisconnect();
                policyReadRequested = false;
                if (write != null) finishWrite("MCU restarted. Refresh before retrying.");
                audioScreen.disconnected();
                audioScreen.updateCanStatus(null);
                policyScreen.disconnected();
                stockMcuScreen.disconnected();
                canBusScreen.disconnected();
                dashboardScreen.clearTelemetry();
                updaterScreen.updateDiag(null);
                sendDiag(true);
            }
            dashboardScreen.updateHealth(h);
            blackboxScreen.updateHealth(h);
            return;
        }
        OpenFytProtocol.DiagSnapshot d = OpenFytProtocol.decodeDiag(payload);
        if (d != null) {
            dispatchDiag(d);
            return;
        }
        OpenFytProtocol.CanStatus cs = OpenFytProtocol.decodeCanStatus(payload);
        if (cs != null) {
            AdbTelemetry.SHARED.recordCanStatus(cs, System.currentTimeMillis());
            power.canStatus(cs.vehValid(), cs.vehMoving(), android.os.SystemClock.elapsedRealtime());
            dashboardScreen.updateCanStatus(cs);
            canBusScreen.updateCanStatus(cs);
            audioScreen.updateCanStatus(cs);
            return;
        }
        OpenFytProtocol.CanConfigHeader ccfg = OpenFytProtocol.decodeCanConfigHeader(payload);
        if (ccfg != null) {
            AdbTelemetry.SHARED.recordCanConfig(ccfg);
            canBusScreen.updateCanConfig(ccfg);
            return;
        }
        java.util.List<OpenFytProtocol.CanRuleEntry> rules = OpenFytProtocol.decodeCanRules(payload);
        if (rules != null) {
            AdbTelemetry.SHARED.recordCanRules(rules);
            canBusScreen.updateCanRules(rules);
            return;
        }
        java.util.List<OpenFytProtocol.CanFilterEntry> filters = OpenFytProtocol.decodeCanFilters(payload);
        if (filters != null) {
            AdbTelemetry.SHARED.recordCanFilters(filters);
            canBusScreen.updateCanFilters(filters);
            return;
        }
        OpenFytProtocol.CanTapFrame tap = OpenFytProtocol.decodeCanTap(payload);
        if (tap != null) {
            String tapLine = AdbTelemetry.SHARED.recordCanTap(tap, System.currentTimeMillis(), logcatTap);
            if (tapLine != null) Log.i("OpenFYT.CAN", tapLine);
            canBusScreen.appendTapFrame(tap);
            return;
        }
        OpenFytProtocol.CanAutoBaudStatus ab = OpenFytProtocol.decodeCanAutoBaud(payload);
        if (ab != null) {
            canBusScreen.updateAutoBaud(ab);
            snackbar.show("CAN Auto-Baud: " + ab.stateName() + " (" + ab.baud + " bps)", null, null);
            return;
        }
        if (payload.length >= 3 && (payload[0] & 0xFF) == 0xF5) {
            int sub = payload[1] & 0xFF;
            if (sub == 1 && payload.length == 3 && tapReceipt != null && payload[2] == requestedTap
                    && tapReceipt.acknowledge(serial.epoch(), android.os.SystemClock.elapsedRealtime())) {
                snackbar.show("MCU confirmed CAN tap mask " + requestedTap, null, null);
                sendOption(OpenFytProtocol.cmdCanStatus());
                return;
            }
            if (sub == 2 && payload.length >= 4) {
                boolean ok = payload[3] == 0;
                snackbar.show(ok ? ("CAN frame injected (" + (payload[2] != 0 ? "TX" : "RX") + ")")
                        : "MCU refused CAN inject (vehicle moving or invalid)", null, null);
                return;
            }
            if (sub == 4) {
                boolean ok = payload[2] == 0;
                snackbar.show(ok ? "Applied CAN configuration (F5 04)" : "MCU rejected CAN configuration (F5 04)", null, null);
                if (ok) {
                    sendOption(OpenFytProtocol.cmdCanStatus());
                    sendOption(OpenFytProtocol.cmdCanConfigGet());
                }
                return;
            }
            if (sub == 5 && payload.length >= 4) {
                boolean ok = payload[3] == 0;
                snackbar.show(ok ? ("Applied CAN filter slot " + (payload[2] & 0xFF) + " (F5 05)")
                        : ("MCU rejected CAN filter slot " + (payload[2] & 0xFF)), null, null);
                if (ok) sendOption(OpenFytProtocol.cmdCanFiltersGet());
                return;
            }
            if (sub == 6 && payload.length >= 4) {
                boolean ok = payload[3] == 0;
                snackbar.show(ok ? ("Applied CAN signal rule slot " + (payload[2] & 0xFF) + " (F5 06)")
                        : ("MCU rejected CAN signal rule slot " + (payload[2] & 0xFF)), null, null);
                if (ok) sendOption(OpenFytProtocol.cmdCanRulesGet());
                return;
            }
            if (sub == 7) {
                snackbar.show("Reset CAN configuration to stock defaults (F5 07)", null, null);
                sendOption(OpenFytProtocol.cmdCanStatus());
                sendOption(OpenFytProtocol.cmdCanConfigGet());
                sendOption(OpenFytProtocol.cmdCanRulesGet());
                sendOption(OpenFytProtocol.cmdCanFiltersGet());
                return;
            }
            if (sub == 9) {
                int lbSt = payload[2] & 0xFF;
                snackbar.show(lbSt == 0 ? "USART2 loopback PASSED (F5 09)"
                        : lbSt == 1 ? "USART2 loopback TIMEOUT (no jumper on PA14/PA15)"
                        : "USART2 loopback MISMATCH", null, null);
                return;
            }
        }
        OpenFytProtocol.Policy pol = OpenFytProtocol.Policy.decode(payload);
        if (pol != null) {
            if (policyScreen.isDirty() && !policyReadRequested
                    && (write == null || write == Write.AUDIO || write == Write.CLEAR || write == Write.FLASH))
                return;
            policyReadRequested = false;
            showPolicy(pol);
            return;
        }
        OpenFytProtocol.BlackboxLog bb = OpenFytProtocol.decodeBlackbox(payload);
        if (bb != null) {
            AdbTelemetry.SHARED.recordBlackbox(bb, System.currentTimeMillis());
            blackboxScreen.updateBlackbox(bb);
            return;
        }
        OpenFytProtocol.FeatureInfo fi = OpenFytProtocol.decodeFeatures(payload);
        if (fi != null) {
            if (serial.isNative() && (currentMcuVersion == null || currentMcuVersion.isEmpty())
                    && CompanionHelpers.looksLikeMcuVersion(fi.version)) onMcuVersion(fi.version);
            AdbTelemetry.SHARED.recordFeatures(fi);
            firmwareFeatures = fi;
            canBusScreen.updateOptions(fi);
            stockMcuScreen.updateOptions(fi);
            featureAttempts = 3;
            power.missing = (fi.mask & 0x800000L) == 0;
            if (power.missing && power.busy()) power.fail("F6 no longer available");
            canBusScreen.setCanSupported((fi.mask & (1L << 18)) != 0);
            policyScreen.setMacrosSupported((fi.mask & (1L << 14)) != 0);
            audioScreen.setAudioLogSupported((fi.mask & (1L << 22)) != 0, fi.supports(OpenFytProtocol.Option.AUDIO_TRACE));
            blackboxScreen.updateFeatures(fi);
            return;
        }
        stockMcuScreen.acceptFrame(payload);
    }

    /** Single F2/UI freshness path shared by every caller (AIP-022). */
    private void dispatchDiag(OpenFytProtocol.DiagSnapshot d) {
        lastDiag = d;
        String diagLine = AdbTelemetry.SHARED.recordDiag(d, System.currentTimeMillis(), logcatTap);
        if (diagLine != null) Log.i("OpenFYT.DIAG", diagLine);
        audio.snapshot(d);
        dashboardScreen.updateDiag(d);
        audioScreen.updateDiag(d);
        updaterScreen.updateDiag(d);
        canBusScreen.updateDiag(d);
    }
}
