package org.openfyt.companion;

import android.app.AlertDialog;
import android.content.Context;
import android.view.View;
import android.view.ViewGroup;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Locale;

/**
 * Material 3 screen for stock FYT MCU controls not exposed by OpenFYT 0xF0-0xF6 extensions:
 * steering/panel key learning, IR transmitter, clock sync, lighting schedule, and 0A/0C/7E/7F options.
 */
public final class StockMcuScreen {
    public interface Actions {
        /** False if the frame could not be sent. */
        boolean onSendRaw(byte[] frame, String feedback);
        boolean onSendRawBatch(byte[][] frames, String feedback);
        /** False while an F6 RAP/suspend deadline or the non-STOCK 7F cap forbids the write. */
        default boolean allowPowerDelay(int opcode, int value) { return true; }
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

    // Steering keys
    private M3Components.SliderRow sSteerKey;
    private M3Components.SliderRow sSteerMode;
    private TextView steerModeView;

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
                v -> {
            disconnected();
            actions.onSendRaw(StockMcu.cmdFullState(), "Requested full MCU state (01 00 00)");
        }));
        M3Components.addGap(ctx, topBtns, 8);
        topBtns.addView(M3Components.tonalButton(ctx, "Sync Clock Now (0D)", 0, v -> syncClockNow()));
        topCard.addView(topBtns);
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

    /** The settings are unknown again: the link or the MCU restarted, or a full read is about to start. */
    public void disconnected() {
        state.reset();
        Arrays.fill(shown, -1);
        refreshUi();
    }

    private void setSteerOption(boolean on) {
        state.storeRequested(-1);                    // The answer lists every key, which is not a stored key
        actions.onSendRaw(StockMcu.cmdSteerOption(on), "Asked for steering option " + (on ? "ON" : "OFF"));
    }

    private boolean unread() {
        if (state.loaded()) return false;
        statusBanner.setText(READ_FIRST);
        return true;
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

    private LinearLayout buildSteeringSection(Context ctx) {
        LinearLayout card = M3Components.outlinedCard(ctx, M3Tokens.SURFACE_CONTAINER_LOW, M3Tokens.R_LG, 16);
        card.addView(M3Components.text(ctx, "Steering-Wheel Key Learning & Modes", M3Tokens.TYPE_TITLE_MD, M3Tokens.ON_SURFACE, true));
        M3Components.addGap(ctx, card, 4);
        card.addView(M3Components.text(ctx,
                "Start learning, hold a physical steering button, then tap Store Held Key for slot 0..17.",
                M3Tokens.TYPE_BODY_MD, M3Tokens.ON_SURFACE_VARIANT, false));
        M3Components.addGap(ctx, card, 10);

        LinearLayout learnRow = new LinearLayout(ctx);
        learnRow.setOrientation(LinearLayout.HORIZONTAL);
        learnRow.addView(M3Components.filledButton(ctx, "Start Learn", 0,
                v -> actions.onSendRaw(StockMcu.cmdSteerLearn(1), "Started steering key learning (01 10 01)")));
        M3Components.addGap(ctx, learnRow, 8);
        learnRow.addView(M3Components.tonalButton(ctx, "Stop Learn", 0,
                v -> actions.onSendRaw(StockMcu.cmdSteerLearn(0), "Stopped steering key learning (01 10 00)")));
        M3Components.addGap(ctx, learnRow, 8);
        learnRow.addView(M3Components.outlinedDangerButton(ctx, "Clear Keys", 0,
                v -> confirm("Clear all steering keys?",
                        "Erases all 18 learned steering-wheel keys. They must be learned again.", "Clear keys",
                        () -> actions.onSendRaw(StockMcu.cmdSteerLearn(2), "Asked the MCU to clear the steering keys (01 10 02)"))));
        card.addView(learnRow);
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
        card.addView(optRow);
        M3Components.addGap(ctx, card, 10);

        sSteerKey = new M3Components.SliderRow(ctx, "Target Key Slot (0..17)",
                "Select slot to store held key or configure key mode", 0, 17, 1, 0,
                v -> "Key #" + v, v -> showKeyMode());
        card.addView(sSteerKey.root);
        M3Components.addGap(ctx, card, 8);

        sSteerMode = new M3Components.SliderRow(ctx, "Key Press Mode (32 k m)",
                "0=Short, 1=Repeat, 2..6=Long (2/5/10/20/6 s)", 0, 6, 1, 0,
                v -> StockMcu.KEY_MODE_NAMES[v], v -> {});
        card.addView(sSteerMode.root);
        M3Components.addGap(ctx, card, 10);

        LinearLayout actRow = new LinearLayout(ctx);
        actRow.setOrientation(LinearLayout.HORIZONTAL);
        actRow.addView(M3Components.filledButton(ctx, "Store Held Key (35 k)", 0, v -> {
            int k = sSteerKey.getValue();
            if (actions.onSendRaw(StockMcu.cmdSteerStore(k),
                    "Asked to store key #" + k + ". It only works while learning, with the button held."))
                state.storeRequested(k);
        }));
        M3Components.addGap(ctx, actRow, 8);
        actRow.addView(M3Components.tonalButton(ctx, "Set Key Mode (32 k m)", 0, v -> {
            int k = sSteerKey.getValue();
            int m = sSteerMode.getValue();
            actions.onSendRaw(StockMcu.cmdSteerKeyMode(k, m),
                    "Set key #" + k + " mode to " + StockMcu.KEY_MODE_NAMES[m]);
        }));
        card.addView(actRow);
        M3Components.addGap(ctx, card, 10);

        steerModeView = M3Components.monoBlock(ctx, "Key modes load after Read Full State (01 00 00).");
        card.addView(steerModeView);
        return card;
    }

    private LinearLayout buildPanelSection(Context ctx) {
        LinearLayout card = M3Components.outlinedCard(ctx, M3Tokens.SURFACE_CONTAINER_LOW, M3Tokens.R_LG, 16);
        card.addView(M3Components.text(ctx, "Panel Key Learning & Table (C1–C5)", M3Tokens.TYPE_TITLE_MD, M3Tokens.ON_SURFACE, true));
        M3Components.addGap(ctx, card, 4);
        card.addView(M3Components.text(ctx,
                "Start panel learning, choose a key ID (C2), then press the physical front-panel key on the unit.",
                M3Tokens.TYPE_BODY_MD, M3Tokens.ON_SURFACE_VARIANT, false));
        M3Components.addGap(ctx, card, 10);

        LinearLayout btnRow = new LinearLayout(ctx);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.addView(M3Components.filledButton(ctx, "Start Learn (C1 01)", 0,
                v -> actions.onSendRaw(StockMcu.cmdPanelLearn(1), "Started panel key learning (C1 01)")));
        M3Components.addGap(ctx, btnRow, 8);
        btnRow.addView(M3Components.tonalButton(ctx, "Stop (C1 02)", 0,
                v -> {
            if (actions.onSendRaw(StockMcu.cmdPanelLearn(2), "Asked to stop panel key learning (C1 02)"))
                state.panelStopRequested();
        }));
        M3Components.addGap(ctx, btnRow, 8);
        btnRow.addView(M3Components.outlinedDangerButton(ctx, "Clear (C1 03)", 0,
                v -> confirm("Clear all panel keys?",
                        "Erases every learned front-panel key. They must be learned again. The MCU only does this while panel learning is on.",
                        "Clear keys",
                        () -> actions.onSendRaw(StockMcu.cmdPanelLearn(3), "Asked the MCU to clear the panel keys (C1 03)"))));
        card.addView(btnRow);
        M3Components.addGap(ctx, card, 10);

        sPanelKeyId = new M3Components.SliderRow(ctx, "Panel Key ID (C2)",
                "Key ID assigned to the next pressed front-panel button", 0, 63, 1, 1,
                v -> "ID " + v, v -> {});
        card.addView(sPanelKeyId.root);
        M3Components.addGap(ctx, card, 10);

        LinearLayout tblRow = new LinearLayout(ctx);
        tblRow.setOrientation(LinearLayout.HORIZONTAL);
        tblRow.addView(M3Components.tonalButton(ctx, "Arm Key ID (C2)", 0, v -> {
            int id = sPanelKeyId.getValue();
            actions.onSendRaw(StockMcu.cmdPanelKeyId(id), "Armed panel key ID " + id + " (C2)");
        }));
        M3Components.addGap(ctx, tblRow, 8);
        tblRow.addView(M3Components.tonalButton(ctx, "Read Table (C5)", 0,
                v -> actions.onSendRaw(StockMcu.cmdPanelTableRead(), "Requested panel key table (C5)")));
        card.addView(tblRow);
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
                "Emits NEC-without-carrier words on PA11 for external receivers (DVRs, TV tuners, rear monitors).",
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
            actions.onSendRaw(StockMcu.cmdIrCode(code), "Sent IR code " + code + " (01 09)");
        }));
        M3Components.addGap(ctx, irRow, 8);
        irRow.addView(M3Components.tonalButton(ctx, "Fixed IR 0x76", 0,
                v -> actions.onSendRaw(StockMcu.cmdIrFixed(false), "Sent fixed IR 0x76")));
        M3Components.addGap(ctx, irRow, 8);
        irRow.addView(M3Components.tonalButton(ctx, "Fixed IR 0x77", 0,
                v -> actions.onSendRaw(StockMcu.cmdIrFixed(true), "Sent fixed IR 0x77")));
        card.addView(irRow);
        M3Components.addGap(ctx, card, 14);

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
            actions.onSendRaw(StockMcu.cmdIrTouch(x, y), "Sent IR touch (" + x + ", " + y + ")");
        }));
        return card;
    }

    private LinearLayout buildClockSection(Context ctx) {
        LinearLayout card = M3Components.outlinedCard(ctx, M3Tokens.SURFACE_CONTAINER_LOW, M3Tokens.R_LG, 16);
        card.addView(M3Components.text(ctx, "Clock Sync & Panel Lighting Schedule", M3Tokens.TYPE_TITLE_MD, M3Tokens.ON_SURFACE, true));
        M3Components.addGap(ctx, card, 4);
        clockView = M3Components.text(ctx, "MCU clock: not synced yet (used for night window & OpenFYT night settings).",
                M3Tokens.TYPE_BODY_MD, M3Tokens.ON_SURFACE_VARIANT, false);
        card.addView(clockView);
        M3Components.addGap(ctx, card, 10);

        swSchedule = new M3Components.SwitchRow(ctx, "Time-of-Day Panel Schedule (01 00 96/97)",
                "Automatically lights PC13 inside the night window below", false, checked -> {
            actions.onSendRaw(StockMcu.cmdPanelSchedule(checked),
                    "Panel schedule " + (checked ? "enabled (97)" : "disabled (96)"));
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
            actions.onSendRawBatch(batch, String.format(Locale.US, "Updated night window %02d:%02d–%02d:%02d",
                    sWinStartH.getValue(), sWinStartM.getValue(), sWinEndH.getValue(), sWinEndM.getValue()));
        }));
        M3Components.addGap(ctx, card, 12);

        LinearLayout manualRow = new LinearLayout(ctx);
        manualRow.setOrientation(LinearLayout.HORIZONTAL);
        manualRow.addView(M3Components.tonalButton(ctx, "Panel ON (C7)", 0,
                v -> actions.onSendRaw(StockMcu.cmdPanelLight(true), "Panel light ON (C7)")));
        M3Components.addGap(ctx, manualRow, 6);
        manualRow.addView(M3Components.tonalButton(ctx, "Panel OFF (C6)", 0,
                v -> actions.onSendRaw(StockMcu.cmdPanelLight(false), "Panel light OFF (C6)")));
        M3Components.addGap(ctx, manualRow, 6);
        manualRow.addView(M3Components.tonalButton(ctx, "Cam ON (C5)", 0,
                v -> actions.onSendRaw(StockMcu.cmdCamera(true), "Camera ON (C5)")));
        M3Components.addGap(ctx, manualRow, 6);
        manualRow.addView(M3Components.tonalButton(ctx, "Cam OFF (C4)", 0,
                v -> actions.onSendRaw(StockMcu.cmdCamera(false), "Camera OFF (C4)")));
        card.addView(manualRow);
        return card;
    }

    private LinearLayout buildOptionsSection(Context ctx) {
        LinearLayout card = M3Components.outlinedCard(ctx, M3Tokens.SURFACE_CONTAINER_LOW, M3Tokens.R_LG, 16);
        card.addView(M3Components.text(ctx, "Stock Options & Delays (0A / 0C / 7E / 7F)", M3Tokens.TYPE_TITLE_MD, M3Tokens.ON_SURFACE, true));
        M3Components.addGap(ctx, card, 8);

        swSuspend = new M3Components.SwitchRow(ctx, "Suspend on ACC Off (0A bit 6)",
                "ON = suspend to RAM, OFF = full host power-off", true, checked -> {
            actions.onSendRaw(StockMcu.cmdOptionMask(state.maskWithSuspend(checked)),
                    checked ? "Set suspend mode (0A bit 6)" : "Set full power-off mode (0A)");
        });
        card.addView(swSuspend.root);
        M3Components.addGap(ctx, card, 6);

        swIgnoreRev = new M3Components.SwitchRow(ctx, "Ignore Physical Reverse Input (0C bit 0)",
                "Ignores PB2 reverse trigger wire", false, checked -> {
            actions.onSendRaw(StockMcu.cmdOptionBit(0, checked),
                    "0C bit 0 (ignore reverse): " + (checked ? "ON" : "OFF"));
        });
        card.addView(swIgnoreRev.root);
        M3Components.addGap(ctx, card, 6);

        swStartStop = new M3Components.SwitchRow(ctx, "Start-Stop Mode (0C bit 11)",
                "Reports ignition-off only once PC13 goes dark, about 2 s after the ignition", false, checked -> {
            actions.onSendRaw(StockMcu.cmdOptionBit(11, checked),
                    "0C bit 11 (start-stop): " + (checked ? "ON" : "OFF"));
        });
        card.addView(swStartStop.root);
        M3Components.addGap(ctx, card, 6);

        swKeepCamPwr = new M3Components.SwitchRow(ctx, "Keep PC14 Camera Power On (0C bit 13)",
                "OFF drops PC14 ~3 s after reverse exit; ON keeps it powered while running", true, checked -> {
            actions.onSendRaw(StockMcu.cmdOptionBit(13, checked),
                    "0C bit 13 (keep PC14): " + (checked ? "ON" : "OFF"));
        });
        card.addView(swKeepCamPwr.root);
        M3Components.addGap(ctx, card, 6);

        swManualPanel = new M3Components.SwitchRow(ctx, "Disable Auto PC13 Switching (0C bit 15)",
                "Only explicit C6/C7 switch PC13 (ignores reverse, PB11, and schedule)", false, checked -> {
            actions.onSendRaw(StockMcu.cmdOptionBit(15, checked),
                    "0C bit 15 (manual PC13): " + (checked ? "ON" : "OFF"));
        });
        card.addView(swManualPanel.root);
        M3Components.addGap(ctx, card, 6);

        swHandbrake = new M3Components.SwitchRow(ctx, "Handbrake Reporting (01 00 42/43)",
                "OFF always reports handbrake ON (check local driving laws)", false, checked -> {
            actions.onSendRaw(StockMcu.cmdHandbrakeReport(checked),
                    "Handbrake reporting " + (checked ? "ON (43)" : "OFF (42)"));
        });
        card.addView(swHandbrake.root);
        M3Components.addGap(ctx, card, 10);

        sShutDelay = new M3Components.SliderRow(ctx, "Shutdown Delay (7E 00)",
                "Seconds before ignition loss is recognized (0 = normal, 0.5 to 1 s)", 0, 600, 10, 0,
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
                statusBanner.setText("Power transition active — retry after the current RAP/suspend window.");
                return;
            }
            actions.onSendRaw(StockMcu.cmdShutdownDelay(sec), "Set shutdown delay to " + sec + " s (7E)");
        }));
        M3Components.addGap(ctx, card, 10);

        sSuspDelay = new M3Components.SliderRow(ctx, "One-Shot Suspend Delay (7F)",
                "Minutes for the next ignition-off only (0 = default 30 s)", 0, 120, 5, 0,
                v -> v == 0 ? "0 min (default)" : v + " min", v -> {});
        card.addView(sSuspDelay.root);
        M3Components.addGap(ctx, card, 6);
        card.addView(M3Components.tonalButton(ctx, "Send One-Shot Suspend Delay (7F)", 0, v -> {
            int min = sSuspDelay.getValue();
            if (!actions.allowPowerDelay(0x7F, min)) {
                statusBanner.setText("Blocked: active suspend deadline or non-STOCK profile caps 7F at 30 min.");
                return;
            }
            actions.onSendRaw(StockMcu.cmdSuspendDelay(min), "Sent one-shot suspend delay " + min + " min (7F)");
        }));
        return card;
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
        clockView.setText("Last synced clock: " + ts);
        actions.onSendRaw(StockMcu.cmdClockSet(yy, mm, dd, hh, mi, ss), "Synced MCU clock to " + ts);
    }

    public boolean acceptFrame(byte[] payload) {
        if (!state.accept(payload)) return false;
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
        if (changed(sSteerMode, 5, key * 8 + state.keyModes[key])) sSteerMode.setValue(state.keyModes[key], false);
    }

    private static void show(M3Components.SwitchRow row, boolean known, boolean on) {
        row.root.setEnabled(known);
        row.toggle.setEnabled(known);
        row.root.setAlpha(known ? 1f : 0.5f);
        row.setCheckedQuiet(known && on);
    }

    private void refreshUi() {
        boolean known = state.loaded();
        statusBanner.setText(!state.lastEvent.isEmpty() ? state.lastEvent : READ_FIRST);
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
            showKeyMode();
        }
        if (!state.lastClock.isEmpty()) clockView.setText("MCU clock: " + state.lastClock);
        panelTableView.setText(state.formatPanelTable());

        StringBuilder sb = new StringBuilder("Steering option: ")
                .append(!state.steerOptionKnown ? "not reported yet" : state.steerOption ? "ON" : "OFF")
                .append("\nKey modes (0..17): ");
        if (!known) sb.append("not read yet");
        else for (int i = 0; i < StockMcu.STEER_KEYS; i++) sb.append(i > 0 ? " " : "").append(i).append(':').append(state.keyModes[i]);
        if (state.lastStoredKey >= 0) {
            sb.append(String.format(Locale.US, "\nLast stored: key #%d (level %d)",
                    state.lastStoredKey, state.lastStoredLevel));
        }
        steerModeView.setText(sb.toString());
    }
}
