package org.openfyt.companion;

import android.app.AlertDialog;
import org.openfyt.companion.OpenFytProtocol.Option;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.InputType;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.List;
import java.util.Locale;

/**
 * Material 3 screen for stock FYT MCU controls not exposed by OpenFYT 0xF0-0xF6 extensions:
 * steering/panel key learning, IR transmitter, clock sync, lighting schedule, and 0A/0C/7E/7F options.
 */
public final class StockMcuScreen {
    private final FeatureViews optional = new FeatureViews();

    void updateOptions(OpenFytProtocol.FeatureInfo info) {
        optional.update(info);
    }

    public interface Actions {
        /** False if the frame could not be sent. */
        boolean onSendRaw(byte[] frame, String feedback);
        boolean onSendRawBatch(byte[][] frames, String feedback);
        /** False while an F6 RAP/suspend deadline or the non-STOCK 7F cap forbids the write. */
        default boolean allowPowerDelay(int opcode, int value) { return true; }
        /** True when fresh F6 reports PWR_RUN. The stock-only fallback may be unobservable. */
        default boolean stockPowerRun() { return true; }
        default int serialEpoch() { return 0; }
    }

    private static final String[] CAT_LABELS = {
        "Steering Keys", "Panel Keys", "IR Remote", "Clock & Lighting", "Stock Options"
    };

    public final LinearLayout root;
    private final Context ctx;
    private final Actions actions;
    private final StockMcu.State state = new StockMcu.State();
    private final M3Components.FilterChip[] chips = new M3Components.FilterChip[CAT_LABELS.length];
    private final LinearLayout[] sections = new LinearLayout[CAT_LABELS.length];
    private int activeCat;

    private TextView statusBanner;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final List<Runnable> timedTasks = new ArrayList<>();
    private int taskGeneration, recoveryEpoch = -1;
    private boolean gateRecoveryActive;

    // Steering keys
    private M3Components.SliderRow sSteerKey;
    private M3Components.SliderRow sSteerMode;
    private TextView steerModeView;
    private TextView steerModeDetail;

    // Panel keys
    private M3Components.SliderRow sPanelKeyId;
    private TextView panelTableView;

    // IR remote
    private M3Components.SliderRow sIrCode;
    private M3Components.SliderRow sIrX;
    private M3Components.SliderRow sIrY;

    // Clock & lighting
    private TextView clockView;
    private M3Components.SwitchRow swSchedule;
    private M3Components.SliderRow sWinStartH, sWinStartM, sWinEndH, sWinEndM;

    // Stock options
    private M3Components.SwitchRow swSuspend;
    private M3Components.SwitchRow swIgnoreRev;
    private M3Components.SwitchRow swStartStop;
    private M3Components.SwitchRow swKeepCamPwr;
    private M3Components.SwitchRow swManualPanel;
    private M3Components.SwitchRow swHandbrake;
    private M3Components.SliderRow sShutDelay;
    private M3Components.SliderRow sSuspDelay;

    private TextView delayView;
    private boolean delayEdited;

    private static final String READ_FIRST = "Tap Read Full State first: the current settings are not known yet.";
    /** What each slider last took from the MCU. An unrelated reply must not undo a change that was not sent yet. */
    private final int[] shown = new int[6];

    public StockMcuScreen(Context ctx, Actions actions) {
        this.ctx = ctx;
        this.actions = actions;
        root = new LinearLayout(ctx);
        root.setOrientation(LinearLayout.VERTICAL);

        // Top status & Read Full State bar
        LinearLayout topCard = M3Components.outlinedCard(ctx, M3Tokens.SURFACE_CONTAINER_LOW, M3Tokens.R_LG, 16);
        topCard.addView(M3Components.text(ctx, "Stock FYT MCU Controls", M3Tokens.TYPE_TITLE_MD, M3Tokens.ON_SURFACE, true));
        M3Components.addGap(ctx, topCard, 4);
        statusBanner = M3Components.text(ctx,
                READ_FIRST,
                M3Tokens.TYPE_BODY_MD, M3Tokens.ON_SURFACE_VARIANT, false);
        topCard.addView(statusBanner);
        M3Components.addGap(ctx, topCard, 10);
        LinearLayout topBtns = new LinearLayout(ctx);
        topBtns.setOrientation(LinearLayout.HORIZONTAL);
        topBtns.addView(M3Components.filledButton(ctx, "Read Full State (01 00 00)", 0,
                v -> requestFullState(false)));
        M3Components.addGap(ctx, topBtns, 8);
        topBtns.addView(M3Components.tonalButton(ctx, "Sync Clock Now (0D)", 0, v -> syncClockNow()));
        topCard.addView(scrollRow(topBtns));
        root.addView(topCard);
        M3Components.addGap(ctx, root, 12);

        // Filter chips
        HorizontalScrollView chipScroll = new HorizontalScrollView(ctx);
        chipScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout chipRow = new LinearLayout(ctx);
        chipRow.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < CAT_LABELS.length; i++) {
            final int idx = i;
            chips[i] = new M3Components.FilterChip(ctx, CAT_LABELS[i], i == 0, v -> selectCategory(idx));
            chipRow.addView(chips[i].root);
            if (i < CAT_LABELS.length - 1) M3Components.addGap(ctx, chipRow, 8);
        }
        chipScroll.addView(chipRow);
        root.addView(chipScroll);
        M3Components.addGap(ctx, root, 12);

        sections[0] = buildSteeringSection(ctx);
        sections[1] = buildPanelSection(ctx);
        sections[2] = buildIrSection(ctx);
        sections[3] = buildClockSection(ctx);
        sections[4] = buildOptionsSection(ctx);
        for (int i = 0; i < sections.length; i++) {
            sections[i].setVisibility(i == 0 ? View.VISIBLE : View.GONE);
            root.addView(sections[i]);
        }
        disconnected();
    }

    /** The settings are unknown again because the link or the MCU restarted. */
    public void disconnected() {
        cancelTimedTasks();
        gateRecoveryActive = false;
        recoveryEpoch = -1;
        state.reset();
        Arrays.fill(shown, -1);
        refreshUi();
    }

    private void setSteerOption(boolean on) {
        sendGated(StockMcu.cmdSteerOption(on), "Steering option " + (on ? "ON" : "OFF") + " (01 10)");
    }

    private boolean unread() {
        if (state.loaded()) return false;
        statusBanner.setText(READ_FIRST);
        return true;
    }

    private boolean sendUngated(byte[] frame, String feedback) {
        if (state.gateRecovering()) {
            statusBanner.setText("Ready-gate recovery is in progress. Gated controls and writes are paused until full state returns.");
            return false;
        }
        return actions.onSendRaw(frame, feedback);
    }

    private boolean sendGated(byte[] frame, String feedback) {
        if (state.gateRecovering()) {
            statusBanner.setText("Ready gate is closed. Waiting for PWR_RUN and a complete 01 00 00 reply.");
            return false;
        }
        if (!state.gatedControlsReady()) {
            statusBanner.setText(READ_FIRST);
            return false;
        }
        return actions.onSendRaw(frame, feedback);
    }

    private boolean sendKnown(byte[] frame, String feedback) {
        return !unread() && sendUngated(frame, feedback);
    }

    private void controlledSwitch(M3Components.SwitchRow row, boolean requested, boolean confirmed,
                                  byte[] frame, String feedback, boolean gated) {
        row.setCheckedQuiet(confirmed);
        boolean sent = gated ? sendGated(frame, feedback) : sendKnown(frame, feedback);
        if (!sent) row.setCheckedQuiet(confirmed);
    }

    private void requestFullState(boolean recoveringGate) {
        recoveringGate = recoveringGate || state.gateRecovering();
        long now = SystemClock.elapsedRealtime();
        if (!state.canRequestFullRead(now, recoveringGate)) {
            long wait = state.fullReadCooldownRemaining(now);
            statusBanner.setText(wait > 0
                    ? String.format(Locale.US, "Stock firmware accepts 01 00 00 about once per 10 s; retry in %.1f s. Last-known values are retained.",
                            wait / 1000f)
                    : "A full-state request is already in flight. Waiting for the MCU reply.");
            return;
        }
        if (recoveringGate && !actions.stockPowerRun()) {
            statusBanner.setText("Ready gate is closed. Waiting for PWR_RUN before retrying 01 00 00.");
            return;
        }
        if (actions.onSendRaw(StockMcu.cmdFullState(),
                recoveringGate ? "01 00 00 to reopen the ready gate" : "01 00 00 full-state read")) {
            state.fullReadRequested(now, recoveringGate);
            scheduleReadTimeout();
            if (!recoveringGate && state.loaded()) {
                statusBanner.setText("Refreshing stock MCU state; last-known values remain visible.");
            }
        }
        refreshUi();
    }

    private void startGateRecovery(byte[] command, String feedback) {
        if (gateRecoveryActive) {
            statusBanner.setText("Ready-gate recovery is already running.");
            return;
        }
        cancelTimedTasks();
        if (!actions.onSendRaw(command, feedback)) {
            statusBanner.setText("Could not queue the ready-gate command. No controls were locked.");
            return;
        }
        state.reset();
        state.readyGateCleared();
        gateRecoveryActive = true;
        recoveryEpoch = actions.serialEpoch();
        refreshUi();
        for (int i = 0; i < StockMcu.readyGateRetryCount(); i++) {
            long delay = StockMcu.readyGateRetryDelayMs(i);
            final int generation = taskGeneration;
            postTimed(delay, () -> {
                if (generation != taskGeneration || !gateRecoveryActive || !state.gateRecovering()) return;
                if (actions.serialEpoch() != recoveryEpoch) {
                    state.lastEvent = "MCU link changed during ready-gate recovery.";
                    cancelTimedTasks();
                    gateRecoveryActive = false;
                    refreshUi();
                    return;
                }
                requestFullState(true);
            });
        }
        final int recoveryGeneration = taskGeneration;
        postTimed(StockMcu.readyGateRetryDelayMs(StockMcu.readyGateRetryCount() - 1) + 2_000L, () -> {
            if (generationMatches(recoveryGeneration) && state.gateRecovering()) {
                gateRecoveryActive = false;
                state.lastEvent = "Ready gate is still closed after bounded retries. Put the MCU in PWR_RUN, then tap Read Full State.";
                refreshUi();
            }
        });
    }

    private boolean generationMatches(int generation) { return generation == taskGeneration; }

    private void scheduleReadTimeout() {
        final int generation = taskGeneration;
        postTimed(StockMcu.FULL_STATE_TIMEOUT_MS + 50L, () -> {
            if (!generationMatches(generation)) return;
            if (state.expire(SystemClock.elapsedRealtime())) refreshUi();
        });
    }

    private void postTimed(long delayMs, Runnable action) {
        final Runnable[] holder = new Runnable[1];
        Runnable wrapped = () -> {
            if (holder[0] != null) timedTasks.remove(holder[0]);
            action.run();
        };
        holder[0] = wrapped;
        timedTasks.add(wrapped);
        ui.postDelayed(wrapped, delayMs);
    }

    private void cancelTimedTasks() {
        taskGeneration++;
        for (Runnable task : timedTasks) ui.removeCallbacks(task);
        timedTasks.clear();
    }

    private void confirm(String title, String message, String yes, Runnable run) {
        new AlertDialog.Builder(ctx).setTitle(title).setMessage(message)
                .setNegativeButton("Cancel", null)
                .setPositiveButton(yes, (d, w) -> run.run())
                .show();
    }

    private void selectCategory(int idx) {
        activeCat = idx;
        for (int i = 0; i < sections.length; i++) {
            chips[i].setSelected(ctx, i == idx);
            sections[i].setVisibility(i == idx ? View.VISIBLE : View.GONE);
        }
    }

    private View scrollRow(LinearLayout row) {
        HorizontalScrollView scroll = new HorizontalScrollView(ctx);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.addView(row);
        return scroll;
    }

    private LinearLayout buildSteeringSection(Context ctx) {
        LinearLayout card = M3Components.outlinedCard(ctx, M3Tokens.SURFACE_CONTAINER_LOW, M3Tokens.R_LG, 16);
        card.addView(M3Components.text(ctx, "Steering-Wheel Key Learning & Modes", M3Tokens.TYPE_TITLE_MD, M3Tokens.ON_SURFACE, true));
        M3Components.addGap(ctx, card, 4);
        card.addView(M3Components.text(ctx,
                "Start learning, hold a physical steering button, then tap Store Held Key for slot 0..17. "
                        + "Learning and option commands use gated 01 10. Store 35 and key-mode 32 are ungated. "
                        + "Keys 1..17 accept any mode byte 0..255; key 0 is always forced to mode 2 by the MCU.",
                M3Tokens.TYPE_BODY_MD, M3Tokens.ON_SURFACE_VARIANT, false));
        M3Components.addGap(ctx, card, 10);

        LinearLayout learnRow = new LinearLayout(ctx);
        learnRow.setOrientation(LinearLayout.HORIZONTAL);
        learnRow.addView(M3Components.filledButton(ctx, "Start Learn", 0,
                v -> sendGated(StockMcu.cmdSteerLearn(1), "Steering key learning start (01 10 01)")));
        M3Components.addGap(ctx, learnRow, 8);
        learnRow.addView(M3Components.tonalButton(ctx, "Stop Learn", 0,
                v -> sendGated(StockMcu.cmdSteerLearn(0), "Steering key learning stop (01 10 00)")));
        M3Components.addGap(ctx, learnRow, 8);
        learnRow.addView(M3Components.outlinedDangerButton(ctx, "Clear Keys", 0,
                v -> confirm("Clear all steering keys?",
                        "Erases all 18 learned steering-wheel keys. They must be learned again.", "Clear keys",
                        () -> sendGated(StockMcu.cmdSteerLearn(2), "Steering-key clear (01 10 02)"))));
        card.addView(scrollRow(learnRow));
        M3Components.addGap(ctx, card, 10);

        card.addView(M3Components.text(ctx, "Steering option: saved in the MCU. Learning a new key turns it off.",
                M3Tokens.TYPE_BODY_MD, M3Tokens.ON_SURFACE_VARIANT, false));
        M3Components.addGap(ctx, card, 6);
        LinearLayout optRow = new LinearLayout(ctx);
        optRow.setOrientation(LinearLayout.HORIZONTAL);
        optRow.addView(M3Components.tonalButton(ctx, "Option ON (01 10 51)", 0,
                v -> setSteerOption(true)));
        M3Components.addGap(ctx, optRow, 8);
        optRow.addView(M3Components.tonalButton(ctx, "Option OFF (01 10 50)", 0,
                v -> setSteerOption(false)));
        card.addView(scrollRow(optRow));
        M3Components.addGap(ctx, card, 10);

        sSteerKey = new M3Components.SliderRow(ctx, "Target Key Slot (0..17)",
                "Select slot to store held key or configure key mode", 0, 17, 1, 0,
                v -> "Key #" + v, v -> showKeyMode());
        card.addView(sSteerKey.root);
        M3Components.addGap(ctx, card, 8);

        sSteerMode = new M3Components.SliderRow(ctx, "Named Key Press Mode (0..6)",
                "0=Short, 1=Repeat, 2..6=Long (2/5/10/20/6 s). Use Raw Mode for 7..255.", 0, 6, 1, 0,
                v -> StockMcu.keyModeName(v), v -> {});
        card.addView(sSteerMode.root);
        M3Components.addGap(ctx, card, 6);
        steerModeDetail = M3Components.text(ctx,
                "Select a key slot to see its stored mode. Key #0 is always forced to mode 2 by the MCU.",
                M3Tokens.TYPE_BODY_MD, M3Tokens.ON_SURFACE_VARIANT, false);
        card.addView(steerModeDetail);
        M3Components.addGap(ctx, card, 10);

        LinearLayout actRow = new LinearLayout(ctx);
        actRow.setOrientation(LinearLayout.HORIZONTAL);
        actRow.addView(M3Components.filledButton(ctx, "Store Held Key (35 k)", 0, v -> {
            int k = sSteerKey.getValue();
            if (sendUngated(StockMcu.cmdSteerStore(k),
                    "Store key #" + k + " (35); it only works while learning with the button held"))
                state.storeRequested(k, SystemClock.elapsedRealtime());
        }));
        M3Components.addGap(ctx, actRow, 8);
        actRow.addView(M3Components.tonalButton(ctx, "Set Key Mode (32 k m)", 0, v -> {
            int k = sSteerKey.getValue();
            int m = sSteerMode.getValue();
            sendKeyMode(k, m);
        }));
        M3Components.addGap(ctx, actRow, 8);
        actRow.addView(M3Components.outlinedButton(ctx, "Raw Mode (0..255)", 0, v -> askRawKeyMode()));
        card.addView(scrollRow(actRow));
        M3Components.addGap(ctx, card, 10);

        steerModeView = M3Components.monoBlock(ctx, "Key modes load after Read Full State (01 00 00).");
        card.addView(steerModeView);
        return card;
    }

    private LinearLayout buildPanelSection(Context ctx) {
        LinearLayout card = M3Components.outlinedCard(ctx, M3Tokens.SURFACE_CONTAINER_LOW, M3Tokens.R_LG, 16);
        card.addView(M3Components.text(ctx, "Panel Key Learning & Table (C1–C5)", M3Tokens.TYPE_TITLE_MD, M3Tokens.ON_SURFACE, true));
        M3Components.addGap(ctx, card, 4);
        card.addView(optional.add(Option.PANEL_LEARNING, M3Components.text(ctx,
                "Start panel learning, choose a key ID (C2), then press the physical front-panel key on the unit. "
                        + "C1/C2/C5 are ungated by the stock ready gate.",
                M3Tokens.TYPE_BODY_MD, M3Tokens.ON_SURFACE_VARIANT, false)));
        M3Components.addGap(ctx, card, 10);

        LinearLayout btnRow = new LinearLayout(ctx);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.addView(M3Components.filledButton(ctx, "Start Learn (C1 01)", 0,
                v -> sendUngated(StockMcu.cmdPanelLearn(1), "Panel key learning start (C1 01)")));
        M3Components.addGap(ctx, btnRow, 8);
        btnRow.addView(M3Components.tonalButton(ctx, "Stop (C1 02)", 0,
                v -> {
            if (sendUngated(StockMcu.cmdPanelLearn(2), "Panel key learning stop (C1 02)"))
                state.panelStopRequested(SystemClock.elapsedRealtime());
        }));
        M3Components.addGap(ctx, btnRow, 8);
        btnRow.addView(M3Components.outlinedDangerButton(ctx, "Clear (C1 03)", 0,
                v -> confirm("Clear all panel keys?",
                        "Erases every learned front-panel key. They must be learned again. The MCU only does this while panel learning is on.",
                        "Clear keys",
                        () -> sendUngated(StockMcu.cmdPanelLearn(3), "Panel-key clear (C1 03)"))));
        card.addView(optional.add(Option.PANEL_LEARNING, scrollRow(btnRow)));
        M3Components.addGap(ctx, card, 10);

        sPanelKeyId = new M3Components.SliderRow(ctx, "Panel Key ID (C2)",
                "Key ID assigned to the next pressed front-panel button", 0, 63, 1, 1,
                v -> "ID " + v, v -> {});
        card.addView(optional.add(Option.PANEL_LEARNING, sPanelKeyId.root));
        M3Components.addGap(ctx, card, 10);

        LinearLayout tblRow = new LinearLayout(ctx);
        tblRow.setOrientation(LinearLayout.HORIZONTAL);
        tblRow.addView(optional.add(Option.PANEL_LEARNING, M3Components.tonalButton(ctx, "Arm Key ID (C2)", 0, v -> {
            int id = sPanelKeyId.getValue();
            sendUngated(StockMcu.cmdPanelKeyId(id), "Panel key ID " + id + " (C2)");
        })));
        M3Components.addGap(ctx, tblRow, 8);
        tblRow.addView(M3Components.tonalButton(ctx, "Read Table (C5)", 0,
                v -> sendUngated(StockMcu.cmdPanelTableRead(), "Panel key table read (C5)")));
        card.addView(scrollRow(tblRow));
        M3Components.addGap(ctx, card, 10);

        panelTableView = M3Components.monoBlock(ctx, state.formatPanelTable());
        card.addView(panelTableView);
        return card;
    }

    private LinearLayout buildIrSection(Context ctx) {
        LinearLayout card = M3Components.outlinedCard(ctx, M3Tokens.SURFACE_CONTAINER_LOW, M3Tokens.R_LG, 16);
        card.addView(M3Components.text(ctx, "Infrared Transmitter (PA11)", M3Tokens.TYPE_TITLE_MD, M3Tokens.ON_SURFACE, true));
        M3Components.addGap(ctx, card, 4);
        card.addView(M3Components.text(ctx,
                "Emits NEC-without-carrier words on PA11 for external receivers (DVRs, TV tuners, rear monitors). "
                        + "01 09 and 01 00 76/77 are gated; E6 is an ungated direct opcode.",
                M3Tokens.TYPE_BODY_MD, M3Tokens.ON_SURFACE_VARIANT, false));
        M3Components.addGap(ctx, card, 10);

        sIrCode = new M3Components.SliderRow(ctx, "IR Request Code (01 09 n)",
                "0..10 standard NEC, 16..23 extended stock codes", 0, 23, 1, 0,
                v -> StockMcu.irCodeUsed(v) ? String.format(Locale.US, "Code %d (0x%02X)", v, v) : "Code " + v + " (unused)", v -> {});
        card.addView(sIrCode.root);
        M3Components.addGap(ctx, card, 8);

        LinearLayout irRow = new LinearLayout(ctx);
        irRow.setOrientation(LinearLayout.HORIZONTAL);
        irRow.addView(M3Components.filledButton(ctx, "Send IR Code", 0, v -> {
            int code = sIrCode.getValue();
            if (!StockMcu.irCodeUsed(code)) {
                statusBanner.setText("The MCU has no IR code " + code + ". Use 0..10 or 16..23.");
                return;
            }
            sendGated(StockMcu.cmdIrCode(code), "IR code " + code + " (01 09)");
        }));
        M3Components.addGap(ctx, irRow, 8);
        irRow.addView(optional.add(Option.FIXED_IR, M3Components.tonalButton(ctx, "Fixed IR 0x76", 0,
                v -> sendGated(StockMcu.cmdIrFixed(false), "Fixed IR 0x76"))));
        M3Components.addGap(ctx, irRow, 8);
        irRow.addView(optional.add(Option.FIXED_IR, M3Components.tonalButton(ctx, "Fixed IR 0x77", 0,
                v -> sendGated(StockMcu.cmdIrFixed(true), "Fixed IR 0x77"))));
        card.addView(scrollRow(irRow));
        M3Components.addGap(ctx, card, 14);

        int touchStart = card.getChildCount();
        card.addView(M3Components.text(ctx, "Screen Coordinate as IR (E6)", M3Tokens.TYPE_TITLE_SM, M3Tokens.ON_SURFACE, true));
        M3Components.addGap(ctx, card, 6);
        sIrX = new M3Components.SliderRow(ctx, "X Coordinate (0..800)", "At least one of X or Y must be > 100",
                0, 800, 10, 400, v -> v + " px", v -> {});
        card.addView(sIrX.root);
        M3Components.addGap(ctx, card, 6);
        sIrY = new M3Components.SliderRow(ctx, "Y Coordinate (0..480)", "Ignored by MCU during soft off",
                0, 480, 10, 240, v -> v + " px", v -> {});
        card.addView(sIrY.root);
        M3Components.addGap(ctx, card, 8);
        card.addView(M3Components.tonalButton(ctx, "Send Coordinate (E6)", 0, v -> {
            int x = sIrX.getValue();
            int y = sIrY.getValue();
            if (x <= 100 && y <= 100) {
                statusBanner.setText("IR E6 requires X > 100 or Y > 100.");
                return;
            }
            sendUngated(StockMcu.cmdIrTouch(x, y), "IR touch (" + x + ", " + y + ") via E6");
        }));
        for (int i = touchStart; i < card.getChildCount(); i++) optional.add(Option.TOUCH_IR, card.getChildAt(i));
        return card;
    }

    private LinearLayout buildClockSection(Context ctx) {
        LinearLayout card = M3Components.outlinedCard(ctx, M3Tokens.SURFACE_CONTAINER_LOW, M3Tokens.R_LG, 16);
        card.addView(M3Components.text(ctx, "Clock Sync & Panel Lighting Schedule", M3Tokens.TYPE_TITLE_MD, M3Tokens.ON_SURFACE, true));
        M3Components.addGap(ctx, card, 4);
        clockView = M3Components.text(ctx,
                "MCU clock: not read yet. 0D sends any six bytes (this app validates fields client-side only); stock normalizes rollover itself and sends 0D once after a host power-cycle.",
                M3Tokens.TYPE_BODY_MD, M3Tokens.ON_SURFACE_VARIANT, false);
        card.addView(clockView);
        M3Components.addGap(ctx, card, 10);

        swSchedule = new M3Components.SwitchRow(ctx, "Time-of-Day Panel Schedule (01 00 96/97)",
                "Saved in MCU settings (key 0 bit 5); survives an MCU reset. 96 turns it off. Reload with Read Full State.", false, checked -> {
            controlledSwitch(swSchedule, checked, state.panelSchedule, StockMcu.cmdPanelSchedule(checked),
                    "Panel schedule " + (checked ? "enable (97)" : "disable (96)"), true);
        });
        card.addView(swSchedule.root);
        M3Components.addGap(ctx, card, 8);

        sWinStartH = new M3Components.SliderRow(ctx, "Night Start Hour (06 23)", "Default 19:00", 0, 23, 1, 19,
                v -> String.format(Locale.US, "%02d h", v), v -> {});
        card.addView(sWinStartH.root);
        sWinStartM = new M3Components.SliderRow(ctx, "Night Start Minute (06 24)", "", 0, 59, 5, 0,
                v -> String.format(Locale.US, "%02d m", v), v -> {});
        card.addView(sWinStartM.root);
        sWinEndH = new M3Components.SliderRow(ctx, "Night End Hour (06 25)", "Default 07:00", 0, 23, 1, 7,
                v -> String.format(Locale.US, "%02d h", v), v -> {});
        card.addView(sWinEndH.root);
        sWinEndM = new M3Components.SliderRow(ctx, "Night End Minute (06 26)", "", 0, 59, 5, 0,
                v -> String.format(Locale.US, "%02d m", v), v -> {});
        card.addView(sWinEndM.root);
        M3Components.addGap(ctx, card, 8);

        card.addView(M3Components.filledButton(ctx, "Apply Night Window (06 23–26)", 0, v -> {
            if (unread()) return;
            byte[][] batch = new byte[][]{
                    StockMcu.cmdNightWindowPart(0, sWinStartH.getValue()),
                    StockMcu.cmdNightWindowPart(1, sWinStartM.getValue()),
                    StockMcu.cmdNightWindowPart(2, sWinEndH.getValue()),
                    StockMcu.cmdNightWindowPart(3, sWinEndM.getValue())
            };
            if (state.gateRecovering()) {
                statusBanner.setText("Ready-gate recovery is in progress; night-window writes are paused.");
                return;
            }
            actions.onSendRawBatch(batch, String.format(Locale.US, "Night window %02d:%02d–%02d:%02d",
                    sWinStartH.getValue(), sWinStartM.getValue(), sWinEndH.getValue(), sWinEndM.getValue()));
        }));
        M3Components.addGap(ctx, card, 12);

        LinearLayout manualRow = new LinearLayout(ctx);
        manualRow.setOrientation(LinearLayout.HORIZONTAL);
        manualRow.addView(M3Components.tonalButton(ctx, "Panel ON (C7)", 0,
                v -> sendGated(StockMcu.cmdPanelLight(true), "Panel light ON (C7)")));
        M3Components.addGap(ctx, manualRow, 6);
        manualRow.addView(M3Components.tonalButton(ctx, "Panel OFF (C6)", 0,
                v -> sendGated(StockMcu.cmdPanelLight(false), "Panel light OFF (C6)")));
        M3Components.addGap(ctx, manualRow, 6);
        manualRow.addView(M3Components.tonalButton(ctx, "Cam ON (C5)", 0,
                v -> sendGated(StockMcu.cmdCamera(true), "Camera ON (C5)")));
        M3Components.addGap(ctx, manualRow, 6);
        manualRow.addView(M3Components.tonalButton(ctx, "Cam OFF (C4)", 0,
                v -> sendGated(StockMcu.cmdCamera(false), "Camera OFF (C4)")));
        card.addView(scrollRow(manualRow));
        return card;
    }

    private LinearLayout buildOptionsSection(Context ctx) {
        LinearLayout card = M3Components.outlinedCard(ctx, M3Tokens.SURFACE_CONTAINER_LOW, M3Tokens.R_LG, 16);
        card.addView(M3Components.text(ctx, "Stock Options & Delays (0A / 0C / 7E / 7F)", M3Tokens.TYPE_TITLE_MD, M3Tokens.ON_SURFACE, true));
        M3Components.addGap(ctx, card, 8);

        swSuspend = new M3Components.SwitchRow(ctx, "Suspend on ACC Off (0A bit 6)",
                "ON = suspend to RAM, OFF = full host power-off", true, checked -> {
            controlledSwitch(swSuspend, checked, state.suspendEnabled(),
                    StockMcu.cmdOptionMask(state.maskWithSuspend(checked)),
                    checked ? "Suspend mode (0A bit 6)" : "Full power-off mode (0A)", false);
        });
        card.addView(swSuspend.root);
        M3Components.addGap(ctx, card, 6);

        swIgnoreRev = new M3Components.SwitchRow(ctx, "Ignore Physical Reverse Input (0C bit 0)",
                "Ignores PB2 reverse trigger wire", false, checked -> {
            controlledSwitch(swIgnoreRev, checked, state.optionBit(0),
                    StockMcu.cmdOptionBit(0, checked),
                    "0C bit 0 (ignore reverse): " + (checked ? "ON" : "OFF"), false);
        });
        card.addView(swIgnoreRev.root);
        M3Components.addGap(ctx, card, 6);

        swStartStop = new M3Components.SwitchRow(ctx, "Start-Stop Mode (0C bit 11)",
                "Reports ignition-off only once PC13 goes dark, about 2 s after the ignition", false, checked -> {
            controlledSwitch(swStartStop, checked, state.optionBit(11),
                    StockMcu.cmdOptionBit(11, checked),
                    "0C bit 11 (start-stop): " + (checked ? "ON" : "OFF"), false);
        });
        card.addView(swStartStop.root);
        M3Components.addGap(ctx, card, 6);

        swKeepCamPwr = new M3Components.SwitchRow(ctx, "Keep PC14 Camera Power On (0C bit 13)",
                "OFF drops PC14 ~3 s after reverse exit; ON keeps it powered while running", true, checked -> {
            controlledSwitch(swKeepCamPwr, checked, state.optionBit(13),
                    StockMcu.cmdOptionBit(13, checked),
                    "0C bit 13 (keep PC14): " + (checked ? "ON" : "OFF"), false);
        });
        card.addView(swKeepCamPwr.root);
        M3Components.addGap(ctx, card, 6);

        swManualPanel = new M3Components.SwitchRow(ctx, "Disable Auto PC13 Switching (0C bit 15)",
                "Only explicit C6/C7 switch PC13 (ignores reverse, PB11, and schedule)", false, checked -> {
            controlledSwitch(swManualPanel, checked, state.optionBit(15),
                    StockMcu.cmdOptionBit(15, checked),
                    "0C bit 15 (manual PC13): " + (checked ? "ON" : "OFF"), false);
        });
        card.addView(swManualPanel.root);
        M3Components.addGap(ctx, card, 6);

        swHandbrake = new M3Components.SwitchRow(ctx, "Handbrake Reporting (01 00 42/43)",
                "OFF always reports handbrake ON (check local driving laws)", false, checked -> {
            controlledSwitch(swHandbrake, checked, state.handbrakeReport,
                    StockMcu.cmdHandbrakeReport(checked),
                    "Handbrake reporting " + (checked ? "ON (43)" : "OFF (42)"), true);
        });
        card.addView(swHandbrake.root);
        M3Components.addGap(ctx, card, 10);

        card.addView(M3Components.text(ctx,
                "Bench ready-gate commands (USB bench adapter only). Both clear the MCU's host-ready gate, so gated 01 00, 01 10 and 01 09 commands are guarded until 01 00 00 reopens it. "
                        + "0x32/0x35, C1/C2/C5 and E6 are ungated stock opcodes, but writes pause during this recovery. "
                        + "AA90 resets chunk-A/B working settings in RAM to defaults and schedules a save; it does not reload flash or EEPROM.",
                M3Tokens.TYPE_BODY_MD, M3Tokens.ON_SURFACE_VARIANT, false));
        M3Components.addGap(ctx, card, 6);
        LinearLayout gateRow = new LinearLayout(ctx);
        gateRow.setOrientation(LinearLayout.HORIZONTAL);
        gateRow.addView(M3Components.outlinedDangerButton(ctx, "AA63 Clear Ready Gate (01 AA 63)", 0, v -> confirm(
                "Send 01 AA 63?",
                "Clears the MCU host-ready gate (0x20000C7E). The app will retry 01 00 00 only while PWR_RUN is observable and guard gated controls until a complete reply proves recovery.",
                "Send", () -> startGateRecovery(StockMcu.cmdReadyGateClear(), "Ready-gate clear (01 AA 63)"))));
        M3Components.addGap(ctx, gateRow, 8);
        gateRow.addView(M3Components.outlinedDangerButton(ctx, "AA90 Reset State (01 AA 90)", 0, v -> confirm(
                "Send 01 AA 90?",
                "Resets chunk-A/B working settings in RAM to stock defaults, clears the host-ready gate and drives PA13 with a 25 s timer. It does not reload EEPROM. "
                        + "The app will retry 01 00 00 and guard controls until a complete reply proves recovery.",
                "Send", () -> startGateRecovery(StockMcu.cmdStateReset(), "State reset (01 AA 90)"))));
        card.addView(scrollRow(gateRow));
        M3Components.addGap(ctx, card, 10);

        sShutDelay = new M3Components.SliderRow(ctx, "Shutdown Delay (7E 00)",
                "Seconds of ignition-loss hold (0 = stock default)", 0, 600, 10, 0,
                v -> v == 0 ? "0 s (default)" : v + " s", v -> delayEdited = true);
        card.addView(sShutDelay.root);
        delayView = M3Components.text(ctx, "", M3Tokens.TYPE_BODY_MD, M3Tokens.ON_SURFACE_VARIANT, false);
        card.addView(delayView);
        M3Components.addGap(ctx, card, 6);
        card.addView(M3Components.tonalButton(ctx, "Apply Shutdown Delay (7E)", 0, v -> {
            if (unread()) return;
            if (!delayEdited) {                      // The slider cannot show a stored delay above 600 s
                statusBanner.setText("Move the shutdown delay slider first. Stored: " + state.shutdownDelaySec + " s.");
                return;
            }
            int sec = sShutDelay.getValue();
            if (!actions.allowPowerDelay(0x7E, sec)) {
                statusBanner.setText("Blocked: active power transition or stale F6 power status. Refresh F6 before retrying.");
                return;
            }
            sendKnown(StockMcu.cmdShutdownDelay(sec), "Shutdown delay " + sec + " s (7E)");
        }));
        M3Components.addGap(ctx, card, 10);

        sSuspDelay = new M3Components.SliderRow(ctx, "One-Shot Suspend Delay (7F)",
                "0 uses the active profile's RAP limit while ACC is on, or suspends in about 1.5 s if ACC is already off.",
                0, 120, 5, 0,
                v -> v == 0 ? "0 (profile / off-now)" : v + " min", v -> {});
        card.addView(sSuspDelay.root);
        M3Components.addGap(ctx, card, 6);
        card.addView(M3Components.tonalButton(ctx, "Send One-Shot Suspend Delay (7F)", 0, v -> {
            int min = sSuspDelay.getValue();
            if (!actions.allowPowerDelay(0x7F, min)) {
                statusBanner.setText("Blocked: active suspend deadline, non-STOCK profile cap, or stale F6 status/profile.");
                return;
            }
            sendUngated(StockMcu.cmdSuspendDelay(min), "One-shot suspend delay " + min + " min (7F)");
        }));
        M3Components.addGap(ctx, card, 6);
        card.addView(M3Components.text(ctx,
                "Stock 7F hi lo: with ACC on, zero uses the active OpenFYT profile RAP limit; Stock defaults to about 30 s. "
                        + "Nonzero values store the delay for the next ACC-off. With ACC already off and hi = 0, it suspends in about 1.5 s; "
                        + "with ACC off and hi != 0 it still stores the delay. Non-STOCK profiles cap 7F at 30 min; stock's 16-bit values above 1092 min wrap.",
                M3Tokens.TYPE_BODY_MD, M3Tokens.ON_SURFACE_VARIANT, false));
        return card;
    }

    private void sendKeyMode(int key, int requested) {
        int effective = StockMcu.effectiveSteerMode(key, requested);
        String feedback = "Key #" + key + " mode " + StockMcu.keyModeName(effective)
                + (key == 0 ? " (key 0 is always forced to mode 2)" : "");
        if (sendUngated(StockMcu.cmdSteerKeyMode(key, key == 0 ? effective : requested), feedback))
            state.keyModeRequested(key, requested, SystemClock.elapsedRealtime());
    }

    private void askRawKeyMode() {
        final int key = sSteerKey.getValue();
        EditText input = new EditText(ctx);
        input.setInputType(InputType.TYPE_CLASS_NUMBER);
        int initial = state.keyModeKnown(key) && state.keyModes[key] >= 0 && state.keyModes[key] <= 255
                ? state.keyModes[key] : sSteerMode.getValue();
        input.setText(String.valueOf(initial));
        input.setSelection(input.getText().length());
        AlertDialog dialog = new AlertDialog.Builder(ctx)
                .setTitle("Raw Key Mode 0..255")
                .setMessage("Key #" + key + (key == 0
                        ? " is always forced to mode 2 by the MCU, whatever byte is sent."
                        : " accepts any byte 0..255. 0..6 are the named modes; stock stores and echoes 7..255 but omits them from the full-state 0x33 list."))
                .setView(input)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Send", null)
                .create();
        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            int mode;
            try {
                mode = Integer.parseInt(input.getText().toString().trim());
            } catch (NumberFormatException e) {
                input.setError("Enter a whole number 0..255");
                return;
            }
            if (mode < 0 || mode > 255) {
                input.setError("Mode must be 0..255");
                return;
            }
            dialog.dismiss();
            sendKeyMode(key, mode);
        }));
        dialog.show();
    }

    private void syncClockNow() {
        Calendar cal = Calendar.getInstance();
        int yy = cal.get(Calendar.YEAR) % 100;
        int mm = cal.get(Calendar.MONTH) + 1;
        int dd = cal.get(Calendar.DAY_OF_MONTH);
        int hh = cal.get(Calendar.HOUR_OF_DAY);
        int mi = cal.get(Calendar.MINUTE);
        int ss = cal.get(Calendar.SECOND);
        String ts = String.format(Locale.US, "20%02d-%02d-%02d %02d:%02d:%02d", yy, mm, dd, hh, mi, ss);
        if (sendUngated(StockMcu.cmdClockSet(yy, mm, dd, hh, mi, ss), "MCU clock " + ts + " (0D)"))
            clockView.setText("Clock write queued: " + ts + ". Waiting for the 0D echo.");
    }

    public boolean acceptFrame(byte[] payload) {
        if (!state.accept(payload, SystemClock.elapsedRealtime())) return false;
        if (gateRecoveryActive && state.gatedControlsReady()) {
            cancelTimedTasks();
            gateRecoveryActive = false;
            state.lastEvent = "Ready gate reopened; complete stock state verified.";
        }
        refreshUi();
        return true;
    }

    private boolean changed(M3Components.SliderRow row, int slot, int value) {
        if (shown[slot] == value || row.seekBar.isPressed()) return false;
        shown[slot] = value;
        return true;
    }

    private void sync(M3Components.SliderRow row, int slot, int value) {
        if (changed(row, slot, value)) row.setValue(value, false);
    }

    private void showKeyMode() {
        int key = sSteerKey.getValue();
        int raw = state.keyModeKnown(key) ? state.keyModes[key] : -2;
        int display = raw == StockMcu.MODE_UNLISTED ? 256 : raw >= 0 ? raw : 257;
        if (changed(sSteerMode, 5, key * 512 + display)) {
            sSteerMode.setValue(raw >= 0 && raw <= 255 ? Math.min(raw, 6) : 0, false);
        }
        if (steerModeDetail == null) return;
        if (key == 0) {
            steerModeDetail.setText("Key #0 is always forced to mode 2 (Long (2 s)) by the MCU, whatever byte is sent."
                    + (state.keyModeKnown(0) ? " Reported: " + state.keyModeText(0) + "." : ""));
        } else if (!state.keyModeKnown(key)) {
            steerModeDetail.setText("Key #" + key + " mode: not read yet. Tap Read Full State.");
        } else if (state.keyModes[key] == StockMcu.MODE_UNLISTED) {
            steerModeDetail.setText("Key #" + key + " mode: not in the last full-state list. Stock omits keys stored with mode 7 or higher; send 32 " + key + " m to set it.");
        } else {
            steerModeDetail.setText("Key #" + key + " stored mode: " + state.keyModeText(key) + ".");
        }
    }

    private static void show(M3Components.SwitchRow row, boolean known, boolean on) {
        row.root.setEnabled(known);
        row.toggle.setEnabled(known);
        row.root.setAlpha(known ? 1f : 0.5f);
        row.setCheckedQuiet(known && on);
    }

    private void refreshUi() {
        boolean known = state.loaded();
        String banner = state.gateRecovering() && gateRecoveryActive
                ? "Ready gate is closed. Waiting for PWR_RUN and a complete 01 00 00 reply; gated controls are guarded."
                : state.fullReadPending()
                ? "Refreshing stock MCU state; last-known values remain visible."
                : !state.lastEvent.isEmpty() ? state.lastEvent : READ_FIRST;
        if (state.indicatorKnown) {
            banner += "\nPF6/PF7 indicators: " + StockMcu.State.indicatorName(state.indicator);
        }
        if (state.panelLitKnown) {
            banner += "\nPanel: " + (state.panelLit ? "ON (C7)" : "OFF (C6)");
        }
        statusBanner.setText(banner);
        show(swSchedule, known, state.panelSchedule);
        show(swSuspend, known, state.suspendEnabled());
        show(swIgnoreRev, known, state.optionBit(0));
        show(swStartStop, known, state.optionBit(11));
        show(swKeepCamPwr, known, state.optionBit(13));
        show(swManualPanel, known, state.optionBit(15));
        show(swHandbrake, known, state.handbrakeReport);
        delayView.setText(known ? "Stored in the MCU: " + state.shutdownDelaySec + " s" : "Stored in the MCU: not read yet");
        if (known) {
            sync(sWinStartH, 0, state.window[0]);
            sync(sWinStartM, 1, state.window[1]);
            sync(sWinEndH, 2, state.window[2]);
            sync(sWinEndM, 3, state.window[3]);
            if (changed(sShutDelay, 4, state.shutdownDelaySec)) {
                sShutDelay.setValue(state.shutdownDelaySec, false);
                delayEdited = false;
            }
        }
        showKeyMode();
        if (!state.lastClock.isEmpty()) clockView.setText("MCU clock: " + state.lastClock);
        panelTableView.setText(state.formatPanelTable());

        StringBuilder sb = new StringBuilder("Steering option: ")
                .append(!state.steerOptionKnown ? "not reported yet" : state.steerOption ? "ON" : "OFF")
                .append("\nKey modes (0..17): ");
        if (!known) sb.append("not read yet");
        else for (int i = 0; i < StockMcu.STEER_KEYS; i++) {
            sb.append(i > 0 ? " " : "").append(i).append(':')
                    .append(state.keyModeKnown(i) ? StockMcu.keyModeShort(state.keyModes[i]) : "?");
        }
        if (state.lastStoredKey >= 0) {
            sb.append(String.format(Locale.US, "\nLast stored: key #%d (level %d)",
                    state.lastStoredKey, state.lastStoredLevel));
        }
        steerModeView.setText(sb.toString());
    }
}
