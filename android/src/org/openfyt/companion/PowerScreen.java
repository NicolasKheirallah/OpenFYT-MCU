package org.openfyt.companion;

import static org.openfyt.companion.M3Components.*;
import static org.openfyt.companion.M3Tokens.*;
import static org.openfyt.companion.Power.*;

import android.app.*;
import android.content.Intent;
import android.os.SystemClock;
import android.view.*;
import android.widget.*;
import java.util.*;

final class PowerScreen {
    static final String[] PAGES = {"Overview", "Power Profiles", "Sleep & Wake", "Battery Protection",
            "Engine Starting", "Diagnostics", "Event History", "Advanced & Calibration"};
    static final String[] LABEL = {"Version", "Profile", "Flags", "Sleep mode", "Accessory timeout · s", "",
            "Door grace · 0.1 s", "Suspend timeout · s", "Fast sleep · min", "", "Parking limit · h",
            "Sleep sample · s", "Ride-through · 0.1 s", "Recovery · 0.1 s", "Retry limit",
            "Unexpected wake limit", "Wake window · min", "Lockout · s", "ADC filter shift",
            "Low debounce · 0.1 s", "Hysteresis · ADC", "Sleep cutoff · ADC", "Shutdown · mV", "",
            "Recovery · mV", "", "Scale", "", "Offset · mV", "", "Calibration"};
    static final String[] FLAGS = {"Suspend on driver door", "Vehicle retains ACC", "Adaptive sleep",
            "Sample during sleep", "Wake-loop guard", "Deep sleep on low battery", "Crank protection"};
    static final String[] DESCRIPTION = {"Legacy grace and sleep. Erases calibration and all F6 settings.",
            "60 s accessory power, then immediate deep sleep.",
            "5 min accessory power and adaptive sleep up to a 30 min base.",
            "10 min accessory power and 120 min fast sleep. Higher standby draw.",
            "Keep all values and mark the configuration editable."};
    final MainActivity ctx;
    final PowerSession s;
    final LinearLayout root, body, commands, apply, discard;
    private LinearLayout fieldPair;
    final TextView banner, title, summary, detail, notice, changes;
    final FilterChip[] menu = new FilterChip[8];
    final PowerChart chart;
    int page, epoch = -1;
    Policy displayed;
    String export;
    private boolean available;
    private long lastSample, lastDraw;
    private long lastStampWall;
    private String lastStamp = "";
    private final int[] refs = new int[4];
    private int dp(int d) {
        return M3Tokens.dp(ctx, d);
    }
    private LinearLayout box(boolean vertical) {
        LinearLayout l = new LinearLayout(ctx);
        l.setOrientation(vertical ? 1 : 0);
        return l;
    }
    private TextView label(LinearLayout parent, String value, int size, int color) {
        TextView t = text(ctx, value, size, color, size >= 18);
        t.setPadding(0, dp(5), 0, dp(5));
        parent.addView(t);
        return t;
    }
    private void add(View v) {
        body.addView(v);
        addGap(ctx, body, 8);
    }
    private void note(String str) {
        fieldPair = null;
        label(body, str, 16, ON_SURFACE_VARIANT);
    }
    private void button(String name, Runnable task) {
        add(tonalButton(ctx, name, 0, v -> task.run()));
    }
    PowerScreen(MainActivity a, PowerSession session) {
        ctx = a;
        s = session;
        chart = new PowerChart(a);
        root = box(false);
        LinearLayout nav = box(true);
        root.addView(nav, new LinearLayout.LayoutParams(dp(202), -2));
        for (int i = 0; i < 8; i++) {
            int id = i;
            menu[i] = new FilterChip(ctx, PAGES[i], i == 0, v -> open(id));
            nav.addView(menu[i].root);
            addGap(ctx, nav, 4);
        }
        LinearLayout main = box(true);
        main.setPadding(dp(16), 0, 0, 0);
        root.addView(main, new LinearLayout.LayoutParams(0, -2, 1));
        banner = label(main, "", 15, ON_SURFACE_VARIANT);
        LinearLayout card = tonalCard(ctx, SURFACE_CONTAINER, R_LG, 16);
        main.addView(card);
        title = label(card, "", 24, PRIMARY);
        summary = label(card, "", 17, ON_SURFACE);
        detail = label(card, "", 16, ON_SURFACE_VARIANT);
        notice = label(main, "", 16, WARNING);
        changes = label(main, "", 15, PRIMARY);
        commands = box(false);
        main.addView(commands);
        apply = filledButton(
                ctx, "Apply", 0, v -> {
                    if (s.dirty() && !s.busy())
                        confirm("Apply draft", s.base, new Policy(s.draft), write(s.draft));
                });
        discard = outlinedButton(ctx, "Discard", 0, v -> {
            s.reload();
            s.notice = "";
            rebuild();
        });
        commands.addView(apply);
        commands.addView(discard);
        commands.setVisibility(View.GONE);
        body = box(true);
        main.addView(body);
        rebuild();
    }
    void open(int index) {
        page = index;
        for (int i = 0; i < 8; i++) menu[i].setSelected(ctx, i == page);
        ctx.powerTop();
        rebuild();
        refresh(SystemClock.elapsedRealtime(), true);
        animateFadeThrough(ctx, body);
    }
    static String duration(long sec) {
        return String.format(Locale.US, "%dh %02dm %02ds", sec / 3600, sec / 60 % 60, sec % 60);
    }
    static String volts(int mv) {
        return String.format(Locale.US, "%.3f V", mv / 1000.0);
    }
    static String sample(int raw, int mv, boolean cal) {
        return raw == 255 ? "—" : cal ? volts(mv) : raw + " ADC";
    }
    static String headline(Live l) {
        return STATES[l.state] + "  ·  " + PROFILES[l.profile] + "  ·  "
                + ((l.flags & 16) != 0  ? "ADC fault"
                                : l.cal ? volts(l.mv)
                                        : "Uncalibrated")
                + ((l.flags & 9) != 0 ? "  ·  Low supply" : "");
    }
    String limits() {
        Policy p = s.current;
        return p == null || !s.fresh(1, SystemClock.elapsedRealtime()) ? "Limits unknown"
                : p.get(22) == 0                                       ? "F1 ADC limits"
                                 : "Cutoff " + p.get(22) + " / recovery " + p.get(24) + " mV";
    }
    String time(long ms, long now) {
        return duration((s.remaining(ms, now) + 999) / 1000);
    }
    String timers(long now) {
        Timers t = s.timers;
        if (!s.fresh(4, now) || !s.fresh(12, now))
            return "Timers unavailable";
        return (t.flags == 0 ? "No pending transition" : "")
                + ((t.flags & 1) != 0 ? "Accessory " + time(t.rap, now) : "")
                + (t.suspendPending() ? "Suspend pending " + time(t.suspend, now) : "")
                + ((t.flags & 4) != 0 ? "Fast sleep " + time(t.sleep, now) : "")
                + ((t.flags & 8) != 0 ? "   Crank " + t.crankMs + " ms" : "")
                + ((t.flags & 16) != 0 ? "   Lockout " + time(t.lock, now) : "")
                + (s.current != null && s.current.b[10] > 0 ? "   Park budget "
                                        + ((t.state == 6 || t.state == 7) ? time(t.parkSeconds * 1000, now)
                                                                          : duration(t.parkSeconds))
                                                            : "");
    }
    String status() {
        if (!s.connected)
            return "Disconnected";
        if (s.missing || (s.failures[0] >= 3 && s.due[0] > SystemClock.elapsedRealtime()))
            return "F6 unavailable · Use Policy for legacy controls";
        if (s.caps == null)
            return "Checking MCU capabilities…";
        return (s.ready() ? "Connected" : "Unsupported") + " · F6 v" + s.caps.version + " · Policy v"
                + s.caps.policy + " · Features 0x" + Long.toHexString(s.caps.mask);
    }
    void refresh(long now, boolean visible) {
        if (epoch != s.epoch) {
            epoch = s.epoch;
            Arrays.fill(refs, 0);
            lastSample = 0;
            displayed = null;
            available = false;
            rebuild();
        }
        if (s.at[4] != 0 && lastSample != s.at[4]) {
            lastSample = s.at[4];
            chart.record(s.live, lastSample, epoch);
        }
        boolean live = s.fresh(4, now);
        if (s.wall != 0 && s.wall != lastStampWall) {
            lastStampWall = s.wall;
            lastStamp = android.text.format.DateFormat.format("MMM d HH:mm:ss", s.wall).toString();
        }
        String stamp = s.wall == 0 ? "" : lastStamp;
        String line = s.live == null
                ? "Power  ›  " + status()
                : (live ? "" : "Last seen " + stamp + " · ") + headline(s.live) + " · " + limits();
        ctx.powerDashboard(line, live);
        if (!visible)
            return;
        if (page == 3 && now - lastDraw >= 1000) {
            chart.invalidate();
            lastDraw = now;
        }
        if (displayed != s.base || available != s.ready())
            rebuild();
        setTextIfChanged(banner, status() + (s.wall == 0 ? "" : (live ? "  ·  Updated " : "  ·  Stale · ") + stamp));
        Live l = s.live;
        setTextIfChanged(title, l == null ? "Awaiting power telemetry" : headline(l));
        title.setTextColor(!live              ? ON_SURFACE_VARIANT
                        : (l.flags & 25) != 0 ? ERROR
                        : !l.cal              ? WARNING
                                              : PRIMARY);
        setTextIfChanged(summary, l == null ? ""
                                  : "Ignition " + (l.acc ? "on" : "off") + "   ·   Door "
                                + (l.door ? "open" : "closed or unavailable") + "   ·   " + l.raw + " raw / "
                                + l.filtered + " filtered ADC   ·   "
                                + (l.trend < 0 ? "Falling"
                                                : l.trend > 0 ? "Rising"
                                                              : "Steady"));
        String info = "";
        if (page == 0 || page == 2) {
            if (l != null)
                info = "Previous " + STATES[l.previous] + "   ·   Wake " + reason(true, l.wake)
                        + "   ·   Shutdown " + reason(false, l.shutdown) + "\n";
            info += timers(now);
        }
        if (page == 3 || page == 4 || page == 7) {
            Supply v = s.supply;
            info = !s.fresh(5, now) ? "Supply diagnostics unavailable"
                                    : "Min " + sample(v.min, v.minMv, v.cal) + "   ·   Max "
                            + (v.cal ? volts(v.maxMv) : v.max + " ADC") + "   ·   Crank min "
                            + sample(v.crank, v.crankMv, v.cal) + "\nADC " + (v.fault ? "fault" : "OK")
                            + "  ·  " + v.faults + " faults   ·   " + v.lows + " low events   ·   "
                            + limits();
        }
        if (page == 4 && l != null)
            info += ((l.flags & 2) != 0 ? "  ·  Crank active" : "  ·  No active crank");
        if (page == 4 || page == 5)
            info += "\n" + statistics(now);
        if (page == 6)
            info = history(now);
        if (page == 7 && s.fresh(9, now))
            info += "\nScale " + s.calibration.data.get(26) + "   ·   Offset " + s.calibration.data.get(28)
                    + " mV   ·   Raw " + s.calibration.raw + " ADC";
        setTextIfChanged(detail, info);
        detail.setVisibility(info.isEmpty() ? 8 : 0);
        String proofNote = "";
        if (s.ready() && !s.stationary(now))
            proofNote = "  ·  " + (s.moving ? "Moving" : "Waiting for vehicle status");
        else if (s.ready() && s.canConfirm(now) && !s.vehicle)
            proofNote = "  ·  Speed unknown · Isolated bench only";
        setTextIfChanged(notice, s.notice + proofNote);
        notice.setTextColor(s.notice.startsWith("Verified") ? CHANNEL_GREEN : WARNING);
        updateActions(now);
    }
    String statistics(long now) {
        if (!s.fresh(6, now))
            return "Statistics unavailable";
        Stats t = s.stats;
        String str = t.cranks + " cranks   ·   Last " + t.lastMs + " ms   ·   Longest " + t.maxMs + " ms";
        if (page == 4)
            return str;
        StringBuilder b = new StringBuilder(str).append("\nIgnition changes " + t.ignition
                + "   ·   Door events " + t.doors + "   ·   Parked " + duration(t.parked) + "\nSuspend ACK "
                + t.ackMs + " ms   ·   Failures " + t.failures + "   ·   Unexpected wakes " + t.unexpected
                + "   ·   Loops " + t.loops + "\nMCU counters · May reset on power loss\n");
        long max = 1;
        for (long n : t.seconds) max = Math.max(max, n);
        for (int i = 0; i < 11; i++)
            b.append("\n")
                    .append(STATES[i])
                    .append("    ")
                    .append(duration(t.seconds[i]))
                    .append("   ")
                    .append("━━━━━━━━━━━━".substring(0, (int) (12 * t.seconds[i] / max)));
        return b.toString();
    }
    String history(long now) {
        if (!s.fresh(7, now))
            return "History unavailable";
        StringBuilder b = new StringBuilder("MCU uptime  ·  Oldest first");
        for (Event e : s.history.events)
            b.append("\n\n" + duration(e.uptime) + "    " + (e.wake ? "Wake" : "Shutdown") + "  ·  "
                    + reason(e.wake, e.reason) + "\n" + STATES[e.state] + "   ·   " + e.adc + " ADC");
        return s.history.events.length == 0 ? "No events recorded" : b.toString();
    }
    String diff(Policy p, Policy q) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < LABEL.length; i++)
            if (!LABEL[i].isEmpty() && p.get(i) != q.get(i)) {
                if (i == 1)
                    b.append("Profile   " + PROFILES[p.get(i)] + " → " + PROFILES[q.get(i)] + "\n");
                else if (i == 3)
                    b.append("Sleep   " + MODES[p.get(i)] + " → " + MODES[q.get(i)] + "\n");
                else if (i == 2) {
                    for (int j = 0; j < 7; j++)
                        if (((p.b[2] ^ q.b[2]) & (1 << j)) != 0)
                            b.append(FLAGS[j] + ((q.b[2] & (1 << j)) != 0 ? " on" : " off") + "\n");
                } else
                    b.append(LABEL[i] + "   " + p.get(i) + " → " + q.get(i) + "\n");
            }
        return b.toString();
    }
    void updateActions(long now) {
        boolean dirty = s.dirty();
        commands.setVisibility(dirty ? 0 : 8);
        changes.setVisibility(dirty ? 0 : 8);
        if (!dirty)
            return;
        String err = s.conflict() ? "MCU policy changed · Discard to reload" : "";
        try {
            if (s.legacyLow < 0 && s.draft.b[20] > 35)
                err = "Read F1 policy first to check hysteresis";
            else
                s.draft.validate(s.legacyLow < 0 ? 105 : s.legacyLow);
        } catch (IllegalArgumentException ex) {
            err = ex.getMessage();
        }
        setTextIfChanged(changes, err + "\n" + diff(s.base, s.draft));
        boolean enabled =
                err.isEmpty() && !s.busy() && s.canConfirm(now) && s.fresh(1, now) && s.fresh(4, now);
        if (enabled != apply.isEnabled())
            setPillButtonEnabled(apply, enabled);
        setPillButtonEnabled(discard, !s.busy());
    }
    void change(int i, int v) {
        if (s.busy() || s.draft == null || s.base == null) {
            rebuild();
            return;
        }
        s.draft.set(i, v);
        s.draft.b[0] = s.base.b[0];
        s.draft.b[1] = s.base.b[1];
        if (!s.draft.same(s.base))
            s.draft = s.draft.profile(4);
        updateActions(SystemClock.elapsedRealtime());
    }
    void setting(View v) {
        if (ctx.getResources().getConfiguration().screenWidthDp < 1080) {
            add(v);
            return;
        }
        boolean first = fieldPair == null;
        if (first) {
            fieldPair = box(false);
            add(fieldPair);
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1);
        if (!first)
            lp.leftMargin = dp(12);
        fieldPair.addView(v, lp);
        if (!first)
            fieldPair = null;
    }
    void flag(int bit) {
        setting(new SwitchRow(ctx, FLAGS[bit], null, (s.draft.b[2] & (1 << bit)) != 0,
                on -> {
                    if (s.draft != null)
                        change(2, on ? s.draft.b[2] | (1 << bit) : s.draft.b[2] & ~(1 << bit));
                })
                        .root);
    }
    void field(int i) {
        int max = i == 3 && !s.caps.has(64) ? 3 : Policy.MAX[i];
        if (s.draft.get(i) > max)
            return;
        SliderRow row = new SliderRow(ctx, LABEL[i],
                "0 = default or disabled  ·  " + Math.max(1, Policy.MIN[i]) + "–" + max, 0, max, 1,
                s.draft.get(i), v -> i == 3 ? MODES[v] : String.valueOf(v), v -> change(i, v));
        if (max > 255) {
            View exact = row.root.getChildAt(0);
            exact.setMinimumHeight(dp(48));
            exact.setFocusable(true);
            exact.setClickable(true);
            final String prefix = "Enter " + LABEL[i] + " exactly. Current value ";
            exact.setContentDescription(prefix + row.valueBadge.getText());
            row.valueBadge.addTextChangedListener(new android.text.TextWatcher() {
                @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
                @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                    exact.setContentDescription(prefix + row.valueBadge.getText());
                }
                @Override public void afterTextChanged(android.text.Editable s) {}
            });
            exact.setOnClickListener(v -> {
                if (s.draft == null) return;
                Policy original = s.base;
                EditText input = meter("Enter value");
                input.setText("" + s.draft.get(i));
                input.selectAll();
                new AlertDialog.Builder(ctx)
                        .setTitle(LABEL[i])
                        .setView(input)
                        .setPositiveButton("Set draft",
                                (d, k) -> {
                                    try {
                                        int n = Integer.parseInt(input.getText().toString().trim());
                                        check(n >= 0 && n <= max, "Range");
                                        if (s.base == original) row.setValue(n, true);
                                        else s.notice = "Policy changed. Review before editing.";
                                    } catch (IllegalArgumentException e) {
                                        s.notice = "Enter 0–" + max;
                                    }
                                })
                        .setNegativeButton("Cancel", null)
                        .show();
            });
        }
        setting(row.root);
    }
    void rebuild() {
        fieldPair = null;
        displayed = s.base;
        available = s.ready();
        body.removeAllViews();
        if (page == 3)
            chart();
        if (available && (page == 5 || page == 6 && s.caps.has(128))) {
            button("Export CSV", () -> save(false));
            button("Export JSON", () -> save(true));
        }
        if (page == 4 || page == 2 || page == 3 || !available)
            button("F1 power settings", ctx::legacyPower);
        if (!available) {
            note("Profiles, calibrated voltage, diagnostics and timers require F6 v1. Legacy F1 controls "
                 + "remain in Policy.");
            button("Retry discovery", ctx::retryPower);
            return;
        }
        if (page == 6 && !s.caps.has(128)) note("This firmware does not provide power history.");
        if (page == 5 || page == 6) return;
        if (page == 0) {
            note("ACC is the ignition input seen by the MCU. A CAN box may hold it high after key-off. Door "
                 + "detection requires the vehicle bridge or a configured CAN rule.");
            String[] caps = {"Retained accessory", "Profiles", "Calibration", "Sleep ADC", "Wake guard",
                    "Crank statistics", "Adaptive sleep", "History"};
            StringJoiner names = new StringJoiner(" · ");
            for (int i = 0; i < 8; i++)
                if (s.caps.has(1 << i))
                    names.add(caps[i]);
            note("Supported features · " + names);
            button("Refresh power data", ctx::retryPower);
            return;
        }
        if (displayed == null) {
            note("Reading MCU policy…");
            button("Refresh power data", ctx::retryPower);
            return;
        }
        switch (page) {
            case 1:
                note("Check measured standby current before extending sleep. Presets replace custom timing "
                     + "and flags, including vehicle-retained ACC. Tap a profile to review differences.");
                if (s.caps.has(2))
                    for (int i = 0; i <= s.caps.max; i++) {
                        if (i > 0 && i < 4 && (s.caps.mask & 0x7f) != 0x7f)
                            continue;
                        int id = i;
                        button(PROFILES[i] + (i == displayed.b[1] ? "  ·  Active" : ""),
                                ()
                                        -> confirm(PROFILES[id] + " · " + DESCRIPTION[id], displayed,
                                                displayed.profile(id), select(id)));
                        note(DESCRIPTION[i]);
                    }
                else
                    note("Full presets unavailable on this firmware.");
                button("Restore Stock", () -> confirm("Restore Stock", displayed, new Policy(), reset()));
                break;
            case 2:
                note("Keep display and audio on after ACC drops by setting a nonzero timeout. Zero restores "
                     + "F1 grace without retained audio. If the vehicle already holds ACC, enable Vehicle "
                     + "retains ACC to suppress a second hold.");
                if (s.caps.has(1)) {
                    flag(1);
                    flag(0);
                    field(4);
                    field(6);
                }
                note("Fast sleep keeps memory powered for quicker resume. Deep sleep saves power and needs a "
                     + "cold start. Immediate skips fast sleep. Adaptive can shorten the timer on falling "
                     + "supply. Ignition wakes the unit. CAN wake is reserved.");
                field(3);
                field(7);
                field(8);
                field(10);
                if (s.caps.has(64))
                    flag(2);
                if (s.caps.has(8)) {
                    flag(3);
                    field(11);
                }
                if (s.caps.has(16)) {
                    note("The guard counts unexpected wake attempts within a rolling sequence of windows. It "
                         + "does not block ignition.");
                    flag(4);
                    field(15);
                    field(16);
                    field(17);
                }
                break;
            case 3:
                note("Set both mV thresholds together or clear both to use F1 ADC limits. Tap a threshold "
                     + "title for exact entry.");
                if (s.caps.has(4) && displayed.b[30] == 1) {
                    field(22);
                    field(24);
                } else
                    note("Millivolt limits require calibration.");
                flag(5);
                field(18);
                field(19);
                field(20);
                if (s.caps.has(8))
                    field(21);
                break;
            case 4:
                note("F6 ride-through overrides low debounce, then F1 crank timing. F1 owns instant mute. "
                     + "Firmware cannot prevent a physical brownout.");
                if (s.caps.has(32)) {
                    flag(6);
                    field(12);
                    field(13);
                    field(14);
                }
                break;
            case 7:
                if (!s.caps.has(4)) {
                    note("Calibration not supported");
                    break;
                }
                note("Stationary maintenance only. Measure MCU supply with an external multimeter at two "
                     + "distinct stable levels. Enter each reading in millivolts while the ADC is stable. "
                     + "Preview before writing.");
                for (int i = 0; i < 4; i += 2) {
                    int j = i;
                    button("Reference " + (i / 2 + 1)
                                    + (refs[i] == 0 ? ""
                                                    : "  ·  " + refs[i] + " ADC / " + refs[i + 1] + " mV"),
                            () -> capture(j));
                }
                button("Preview calibration", () -> {
                    try {
                        Policy p = displayed.fit(refs[0], refs[1], refs[2], refs[3]);
                        confirm("Calibrate · " + p.mv(refs[0]) + " / " + p.mv(refs[2]) + " mV", displayed, p,
                                commit(p));
                    } catch (IllegalArgumentException ex) {
                        s.notice = ex.getMessage();
                    }
                });
                button("Clear calibration",
                        ()
                                -> confirm("Clear calibration and disable mV thresholds", displayed,
                                        displayed.clear(), clear()));
                break;
        }
    }
    void chart() {
        HorizontalScrollView bar = new HorizontalScrollView(ctx);
        LinearLayout row = box(false);
        bar.addView(row);
        add(bar);
        int[] minutes = {1, 5, 15, 60, 0};
        FilterChip[] windows = new FilterChip[minutes.length];
        for (int i = 0; i < minutes.length; i++) {
            int m = minutes[i], id = i;
            windows[i] = new FilterChip(ctx,
                    m == 0 ? "Session"
                            : m == 60 ? "1 h"
                                      : m + " min",
                    chart.window == m * 60000L, v -> {
                        chart.window = m * 60000L;
                        chart.invalidate();
                        for (int j = 0; j < windows.length; j++) windows[j].setSelected(ctx, id == j);
                    });
            row.addView(windows[i].root);
        }
        if (chart.getParent() instanceof ViewGroup) ((ViewGroup) chart.getParent()).removeView(chart);
        chart.setLayoutParams(new LinearLayout.LayoutParams(-1, dp(156)));
        add(chart);
        note("Android session · Latest 7,200 readings. Gaps mean no samples. Amber diamond ignition "
             + "change, dark blue square crank, red triangle low supply.");
    }
    EditText meter(String hint) {
        EditText e = new EditText(ctx);
        e.setHint(hint);
        e.setInputType(2);
        return e;
    }
    void capture(int j) {
        EditText e = meter("Multimeter reading · mV");
        int generation = s.epoch;
        new AlertDialog.Builder(ctx)
                .setTitle("Capture current raw ADC")
                .setView(e)
                .setPositiveButton("Capture",
                        (d, k) -> {
                            try {
                                long now = SystemClock.elapsedRealtime();
                                check(generation == s.epoch && s.fresh(4, now) && s.fresh(9, now)
                                                && now - s.at[9] < 3000 && (s.live.flags & 16) == 0
                                                && s.live.raw == s.calibration.raw,
                                        "Wait for stable live ADC readings");
                                int mv = Integer.parseInt(e.getText().toString());
                                check(mv > 0 && mv <= 30000, "Invalid meter value");
                                refs[j] = s.live.raw;
                                refs[j + 1] = mv;
                                s.notice = "";
                                rebuild();
                            } catch (IllegalArgumentException ex) {
                                s.notice = "Check reference · " + ex.getMessage();
                            }
                        })
                .setNegativeButton("Cancel", null)
                .show();
    }
    void confirm(String name, Policy source, Policy target, Request q) {
        if (source == null || s.busy())
            return;
        if (s.dirty() && q.sub != 3) {
            s.notice = "Apply or discard edits first";
            return;
        }
        long now = SystemClock.elapsedRealtime();
        if (!s.canConfirm(now) || !s.fresh(1, now) || !s.fresh(4, now) || s.busy()) {
            s.notice = "Check vehicle status and refresh policy first";
            return;
        }
        boolean bench = !s.vehicle;
        int generation = s.epoch;
        String warning = q.sub != 10 && target.b[0] == 0
                ? "Stock erases the entire F6 policy, calibration and mV thresholds.\n"
                : "";
        if (q.sub == 10 && q.frame[6] == 1 && (!s.fresh(9, now) || (s.live.flags & 16) != 0)) {
            s.notice = "Wait for valid ADC and calibration telemetry";
            return;
        }
        if (q.sub == 10 && q.frame[6] == 1)
            warning += "Scale " + target.get(26) + " · Offset " + target.get(28) + " mV\n";
        if (q.sub == 10)
            warning += "Confirmation sends maintenance arm and " + (q.frame[6] == 2 ? "clear" : "commit")
                    + " once.\n";
        new AlertDialog.Builder(ctx)
                .setTitle(name)
                .setMessage(warning
                        + (bench ? "No valid speed report. Confirm only on an isolated bench disconnected "
                                   + "from the vehicle."
                                 : "Only proceed while parked.")
                        + "\n\n" + diff(source, target))
                .setNegativeButton("Cancel", null)
                .setPositiveButton(bench ? "Confirm isolated bench" : "Confirm change",
                        (d, k) -> {
                            if (generation == s.epoch && ctx.powerWritable())
                                s.start(q, source, target, SystemClock.elapsedRealtime(), bench);
                            else
                                s.notice = "Session changed or another operation is active";
                        })
                .show();
    }
    static final int EXPORT = 1476;
    void save(boolean json) {
        long now = SystemClock.elapsedRealtime();
        if (!s.fresh(page == 6 ? 7 : 6, now)) {
            s.notice = "Refresh diagnostics before exporting";
            return;
        }
        StringJoiner rows = new StringJoiner(json ? ",\n" : "\n",
                json ? "[\n"
                        : page == 6 ? "uptime_s,event,reason,state,adc\n"
                                    : "metric,value\n",
                json ? "\n]" : "\n");
        if (page == 6)
            for (Event e : s.history.events) {
                String type = e.wake ? "Wake" : "Shutdown", why = reason(e.wake, e.reason),
                       state = STATES[e.state];
                rows.add(json ? String.format(Locale.US,
                                        "{\"uptime_s\":%d,\"event\":\"%s\",\"reason\":\"%s\",\"state\":\"%"
                                        + "s\",\"adc\":%d}",
                                        e.uptime, type, why, state, e.adc)
                              : e.uptime + "," + type + "," + why + "," + state + "," + e.adc);
            }
        else {
            Stats t = s.stats;
            String[] names = {"ignition", "doors", "cranks", "last_ms", "max_ms", "ack_ms", "failures",
                    "unexpected", "loops", "parked_s"};
            long[] vals = {t.ignition, t.doors, t.cranks, t.lastMs, t.maxMs, t.ackMs, t.failures,
                    t.unexpected, t.loops, t.parked};
            for (int i = 0; i < 21; i++) {
                String key = i < 10 ? names[i] : STATES[i - 10] + " seconds";
                long value = i < 10 ? vals[i] : t.seconds[i - 10];
                rows.add(json ? "{\"metric\":\"" + key + "\",\"value\":" + value + "}" : key + "," + value);
            }
        }
        export = rows.toString();
        try {
            ctx.startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT)
                                               .addCategory(Intent.CATEGORY_OPENABLE)
                                               .setType(json ? "application/json" : "text/csv")
                                               .putExtra(Intent.EXTRA_TITLE,
                                                       "OpenFYT-" + PAGES[page] + (json ? ".json" : ".csv")),
                    EXPORT);
        } catch (android.content.ActivityNotFoundException e) {
            s.notice = "No document picker installed";
        }
    }
}
