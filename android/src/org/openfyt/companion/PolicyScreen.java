package org.openfyt.companion;

import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Color;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Arrays;
import java.util.Locale;

/**
 * Material 3 Policy Tuning screen (0xF1).
 * Covers all 24 OpenFYT policy fields (offsets 0..23) with cross-field validation
 * and safe write ordering so coupled thresholds (low_off/low_on, fan_on/fan_off) never
 * get silently rejected by the MCU.
 */
public final class PolicyScreen {
    public interface Actions {
        void onReadPolicy();
        void onApplyPolicy(int[] values);
        void onRestoreBackup();
        void onResetStock();
        void onPolicyValidationError(String error);
        void onReadMacros();
        void onSetMacro(int slot, int key, int trigger, int action, int arg);
    }

    public final LinearLayout root;
    private final Context ctx;
    private final Actions actions;

    private final M3Components.FilterChip[] catChips = new M3Components.FilterChip[5];
    private final LinearLayout[] catPanels = new LinearLayout[5];
    private int activeCat = 0;

    private final M3Components.StatusChip dirtyChip;
    private final LinearLayout readRevertBtn;
    private final LinearLayout applyBtn;

    private final M3Components.SliderRow sLowOff, sLowOn, sCrankDs, sAccGrace;
    private final M3Components.SliderRow sFanOn, sFanOff;
    private final M3Components.SliderRow sMuteLead, sUnmuteLag, sAmpOnDs, sAmpOffDs, sTempMuteDs, sBeepMs;
    private final M3Components.SliderRow sRgbR, sRgbG, sRgbB, sRgbNight;
    private final M3Components.SliderRow sKeyTol, sDblClick;

    private final M3Components.SwitchRow swCrankMute, swHwRecovery, swBusCheck, swAmpAlwaysOn, swRevMute;

    private final TextView hysteresisLabel;
    private final View daySwatch, nightSwatch;
    private final TextView nightSwatchLabel, rgbSummary;

    private final M3Components.SliderRow failSafe, overtemp, busSum;
    private final M3Components.SwitchRow delaySingle;
    private final TextView macroListView;
    private final android.widget.EditText macroInput;
    private final View macroSaveBtn, macroReadBtn;
    private int powerLowHystAdc = 0;
    private boolean dirty = false;

    public PolicyScreen(Context ctx, Actions actions) {
        this.ctx = ctx;
        this.actions = actions;
        root = new LinearLayout(ctx);
        root.setOrientation(LinearLayout.VERTICAL);

        // --- Top Action Bar (Reset safely separated on left; Read & Apply on right) ---
        LinearLayout topBar = new LinearLayout(ctx);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);

        topBar.addView(M3Components.outlinedDangerButton(ctx, "Reset to Defaults", 0, v -> confirmReset()));
        M3Components.addGap(ctx, topBar, 12);

        dirtyChip = new M3Components.StatusChip(ctx, R.drawable.ic_check_circle, "Read MCU to sync",
                M3Tokens.SURFACE_CONTAINER_HIGH, M3Tokens.ON_SURFACE_VARIANT);
        LinearLayout chipWrap = new LinearLayout(ctx);
        chipWrap.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        chipWrap.addView(dirtyChip.root);
        topBar.addView(chipWrap);
        M3Components.addGap(ctx, topBar, 8);

        readRevertBtn = M3Components.outlinedButton(ctx, "Read", R.drawable.ic_refresh, v -> {
            // With unsent edits this undoes them, connected or not.
            if (dirty && synced != null) loadPolicy(synced);
            else actions.onReadPolicy();
        });
        topBar.addView(readRevertBtn);
        M3Components.addGap(ctx, topBar, 8);
        applyBtn = M3Components.filledButton(ctx, "Apply Policy", R.drawable.ic_check_circle, v -> { if (synced != null) emitApply(); });
        M3Components.setPillButtonEnabled(applyBtn, false);
        topBar.addView(applyBtn);
        HorizontalScrollView topScroll = new HorizontalScrollView(ctx);
        topScroll.setHorizontalScrollBarEnabled(false);
        topScroll.addView(topBar);
        root.addView(topScroll);

        M3Components.addGap(ctx, root, 12);

        // --- M3 Filter Chips (8dp radius with checkmark) ---
        HorizontalScrollView chipScroll = new HorizontalScrollView(ctx);
        chipScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout chipRow = new LinearLayout(ctx);
        chipRow.setOrientation(LinearLayout.HORIZONTAL);
        String[] catNames = {"F1 Power & Sleep", "Thermal & Fan", "Audio & Amp", "Display & RGB", "Steering & Bus"};
        for (int i = 0; i < catNames.length; i++) {
            final int idx = i;
            catChips[i] = new M3Components.FilterChip(ctx, catNames[i], i == 0, v -> selectCategory(idx));
            chipRow.addView(catChips[i].root);
            if (i < catNames.length - 1) M3Components.addGap(ctx, chipRow, 8);
        }
        chipScroll.addView(chipRow);
        root.addView(chipScroll);

        M3Components.addGap(ctx, root, 14);

        // --- Category 0: Power & Sleep ---
        LinearLayout pPower = new LinearLayout(ctx);
        pPower.setOrientation(LinearLayout.VERTICAL);
        sCrankDs = addSlider(pPower, "Crank-dip ride-through", "Fallback when F6 ride-through and low debounce are zero",
                0, 100, 1, 0, v -> v == 0 ? "Stock (0.5 s)" : String.format(Locale.US, "%.1f s", v / 10f));
        sAccGrace = addSlider(pPower, "ACC-off grace delay", "Wait time before entering sleep after ignition off",
                0, 120, 1, 0, v -> v == 0 ? "Stock (30 s)" : (v + " s"));
        sLowOff = addSlider(pPower, "Low-voltage shutoff threshold", "Supply ADC cutoff (0 uses stock 64)",
                0, 105, 1, 0, v -> v == 0 ? "Stock (64)" : ("ADC " + v));
        sLowOn = addSlider(pPower, "Low-voltage recovery threshold", "Supply ADC level to resume power (0 uses stock 70)",
                0, 115, 1, 0, v -> v == 0 ? "Stock (70)" : ("ADC " + v));
        swCrankMute = addSwitch(pPower, "Instant mute during crank dip",
                "Mute at once if the supply dips during cranking, until it has been normal for 0.3 s", false);
        swHwRecovery = addSwitch(pPower, "Hardware bootloader chord on boot",
                "Allow physical panel key chord at cold power-on to enter N32G031 recovery", false);
        pPower.addView(M3Components.outlinedButton(ctx, "Review last policy backup", R.drawable.ic_refresh,
                v -> actions.onRestoreBackup()));
        catPanels[0] = pPower;

        // --- Category 1: Thermal & Fan ---
        LinearLayout pThermal = new LinearLayout(ctx);
        pThermal.setOrientation(LinearLayout.VERTICAL);
        hysteresisLabel = M3Components.tabularText(ctx, "Closed-loop hysteresis: 10 °C (ON at 65 °C, OFF at 55 °C)",
                M3Tokens.TYPE_BODY_MD, M3Tokens.ON_TERTIARY_CONTAINER, true);
        hysteresisLabel.setBackground(M3Components.roundedShape(ctx, M3Tokens.TERTIARY_CONTAINER, M3Tokens.R_MD, 0, 0));
        hysteresisLabel.setPadding(M3Tokens.dp(ctx, 14), M3Tokens.dp(ctx, 10), M3Tokens.dp(ctx, 14), M3Tokens.dp(ctx, 10));
        pThermal.addView(hysteresisLabel);
        M3Components.addGap(ctx, pThermal, 10);

        sFanOn = addSlider(pThermal, "Closed-loop fan ON temperature", "Turn cooling fan on when SoC reaches this temperature (0 disables)",
                0, 120, 1, 0, v -> v == 0 ? "Disabled" : (v + " °C"));
        sFanOff = addSlider(pThermal, "Closed-loop fan OFF temperature", "Turn cooling fan off once SoC cools below this threshold",
                0, 120, 1, 0, v -> v + " °C");
        failSafe = addSlider(pThermal, "Fan fail-safe", "Force cooling when temperature reports stop",
                0, 255, 1, 0, v -> v == 0 ? "Default (60 s)" : v + " s");
        overtemp = addSlider(pThermal, "High temperature event", "Record a threshold crossing in the event log",
                0, 150, 1, 0, v -> v == 0 ? "Disabled" : v + " °C");
        catPanels[1] = pThermal;

        // --- Category 2: Audio & Amp ---
        LinearLayout pAudio = new LinearLayout(ctx);
        pAudio.setOrientation(LinearLayout.VERTICAL);
        sMuteLead = addSlider(pAudio, "Amplifier hold at power-off", "After ignition loss, low supply, soft off or restart, the longer of this hold and the AMP OFF delay applies",
                0, 255, 1, 0, v -> v == 0 ? "Stock (0.1 s on power loss, immediate on soft off or restart)" : String.format(Locale.US, "%.1f s", v / 10f));
        sUnmuteLag = addSlider(pAudio, "Unmute delay", "Any set value also applies when Android comes up. Stock then unmutes at once",
                0, 255, 1, 0, v -> v == 0 ? "Stock (0.9 s, none at Android start)" : String.format(Locale.US, "%.1f s", v / 10f));
        sAmpOnDs = addSlider(pAudio, "AMP ON → unmute delay", "Settle time after enabling external amplifier before unmuting",
                0, 50, 1, 0, v -> v == 0 ? "Off" : String.format(Locale.US, "%.1f s", v / 10f));
        sAmpOffDs = addSlider(pAudio, "Mute → AMP OFF delay", "Hold mute before cutting external amplifier power",
                0, 50, 1, 0, v -> v == 0 ? "Off" : String.format(Locale.US, "%.1f s", v / 10f));
        sTempMuteDs = addSlider(pAudio, "Temporary mute duration", "01 AA 71 mutes PB6 for this duration. PA13 stays muted 2.05 s longer.",
                0, 100, 1, 0, v -> v == 0 ? "Stock (2.9 s)" : String.format(Locale.US, "%.1f s", v / 10f));
        sBeepMs = addSlider(pAudio, "Key-beep pulse duration", "Length of tactile panel beep tone",
                0, 50, 1, 0, v -> v == 0 ? "Stock (60 ms)" : ((v * 10) + " ms"));
        swAmpAlwaysOn = addSwitch(pAudio, "Auto-enable external amplifier trigger",
                "Start the amplifier after the host requests state. The default delay is 6.5 s. An explicit AMP OFF overrides this setting.", false);
        swRevMute = addSwitch(pAudio, "Mute speakers in reverse gear",
                "Mutes all sound in reverse, including parking tones and navigation that play through the speakers", false);
        catPanels[2] = pAudio;

        // --- Category 3: Display & RGB ---
        LinearLayout pDisplay = new LinearLayout(ctx);
        pDisplay.setOrientation(LinearLayout.VERTICAL);

        // Live Labeled Day / Night RGB Preview Card
        LinearLayout rgbCard = M3Components.tonalCard(ctx, M3Tokens.SURFACE_CONTAINER_HIGH, M3Tokens.R_LG, 14);
        LinearLayout rgbTop = new LinearLayout(ctx);
        rgbTop.setOrientation(LinearLayout.HORIZONTAL);
        rgbTop.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout dayBox = new LinearLayout(ctx);
        dayBox.setOrientation(LinearLayout.VERTICAL);
        dayBox.setGravity(Gravity.CENTER_HORIZONTAL);
        daySwatch = new View(ctx);
        daySwatch.setLayoutParams(new LinearLayout.LayoutParams(M3Tokens.dp(ctx, 48), M3Tokens.dp(ctx, 48)));
        dayBox.addView(daySwatch);
        TextView dayCap = M3Components.text(ctx, "Day", M3Tokens.TYPE_LABEL_SM, M3Tokens.ON_SURFACE_VARIANT, true);
        dayCap.setPadding(0, M3Tokens.dp(ctx, 4), 0, 0);
        dayBox.addView(dayCap);
        rgbTop.addView(dayBox);
        M3Components.addGap(ctx, rgbTop, 10);

        LinearLayout nightBox = new LinearLayout(ctx);
        nightBox.setOrientation(LinearLayout.VERTICAL);
        nightBox.setGravity(Gravity.CENTER_HORIZONTAL);
        nightSwatch = new View(ctx);
        nightSwatch.setLayoutParams(new LinearLayout.LayoutParams(M3Tokens.dp(ctx, 48), M3Tokens.dp(ctx, 48)));
        nightBox.addView(nightSwatch);
        nightSwatchLabel = M3Components.tabularText(ctx, "Night 100%", M3Tokens.TYPE_LABEL_SM, M3Tokens.ON_SURFACE_VARIANT, true);
        nightSwatchLabel.setPadding(0, M3Tokens.dp(ctx, 4), 0, 0);
        nightBox.addView(nightSwatchLabel);
        rgbTop.addView(nightBox);
        M3Components.addGap(ctx, rgbTop, 16);

        LinearLayout rgbInfo = new LinearLayout(ctx);
        rgbInfo.setOrientation(LinearLayout.VERTICAL);
        rgbInfo.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        rgbInfo.addView(M3Components.text(ctx, "Button RGB Backlight Preview", M3Tokens.TYPE_TITLE_SM, M3Tokens.ON_SURFACE, true));
        rgbSummary = M3Components.tabularText(ctx, "Stock FYT button lighting · 0–254 custom, 255 restores stock", M3Tokens.TYPE_BODY_MD, M3Tokens.ON_SURFACE_VARIANT, false);
        rgbInfo.addView(rgbSummary);
        rgbTop.addView(rgbInfo);
        rgbCard.addView(rgbTop);

        M3Components.addGap(ctx, rgbCard, 12);
        LinearLayout presetRow = new LinearLayout(ctx);
        presetRow.setOrientation(LinearLayout.HORIZONTAL);
        addPreset(presetRow, "Stock", 255, 255, 255, M3Tokens.OUTLINE);
        addPreset(presetRow, "OEM Amber", 254, 110, 0, Color.rgb(254, 110, 0));
        addPreset(presetRow, "Ice Blue", 72, 185, 254, Color.rgb(72, 185, 254));
        addPreset(presetRow, "Emerald", 46, 210, 112, Color.rgb(46, 210, 112));
        addPreset(presetRow, "Crimson", 240, 42, 42, Color.rgb(240, 42, 42));
        android.widget.HorizontalScrollView presetScroll = new android.widget.HorizontalScrollView(ctx);
        presetScroll.addView(presetRow);
        rgbCard.addView(presetScroll);
        pDisplay.addView(rgbCard);
        M3Components.addGap(ctx, pDisplay, 10);

        sRgbR = addSlider(pDisplay, "Button RGB Red", "Red channel intensity (255 = stock)",
                0, 255, 1, 255, v -> v == 255 ? "Stock" : String.valueOf(v));
        sRgbR.setAccentColor(M3Tokens.CHANNEL_RED);
        sRgbG = addSlider(pDisplay, "Button RGB Green", "Green channel intensity (255 = stock)",
                0, 255, 1, 255, v -> v == 255 ? "Stock" : String.valueOf(v));
        sRgbG.setAccentColor(M3Tokens.CHANNEL_GREEN);
        sRgbB = addSlider(pDisplay, "Button RGB Blue", "Blue channel intensity (255 = stock)",
                0, 255, 1, 255, v -> v == 255 ? "Stock" : String.valueOf(v));
        sRgbB.setAccentColor(M3Tokens.CHANNEL_BLUE);
        sRgbNight = addSlider(pDisplay, "Button RGB night dim level", "Percentage of button brightness when headlights are on",
                0, 100, 1, 0, v -> v == 0 ? "No dim" : v + "%");
        catPanels[3] = pDisplay;

        // --- Category 4: Steering & Bus ---
        LinearLayout pBus = new LinearLayout(ctx);
        pBus.setOrientation(LinearLayout.VERTICAL);
        sKeyTol = addSlider(pBus, "Steering wheel ADC tolerance", "Matching window for resistive SWC ladder keys (0 = stock 25)",
                0, 100, 1, 0, v -> v == 0 ? "Stock (25)" : ("±" + v));
        sDblClick = addSlider(pBus, "Steering double-click window", "Max interval between taps to register a double-click",
                0, 50, 1, 0, v -> v == 0 ? "Off" : String.format(Locale.US, "%.1f s", v / 10f));
        swBusCheck = addSwitch(pBus, "Drop damaged CAN-box frames",
                "Discard UART2 frames failing checksum validation instead of forwarding them to Android", false);
        delaySingle = addSwitch(pBus, "Delay single tap", "Wait for the double-click window to close", false);
        busSum = addSlider(pBus, "CAN-box checksum", "Checksum rule for framed CAN-box protocols when checking is enabled",
                0, 4, 1, 0, v -> new String[]{"Sum − 1", "Unchecked", "Sum", "XOR", "~Sum"}[v]);

        // Steering-Wheel Key Macros (F4 06 / 07)
        LinearLayout macroCard = M3Components.outlinedCard(ctx, M3Tokens.SURFACE_CONTAINER_LOW, M3Tokens.R_LG, 14);
        macroCard.addView(M3Components.text(ctx, "Steering-Wheel Key Macros (0xF4 06 / 07)", M3Tokens.TYPE_TITLE_SM, M3Tokens.ON_SURFACE, true));
        M3Components.addGap(ctx, macroCard, 6);
        macroListView = M3Components.monoBlock(ctx, "Tap Read Macros to fetch the 8 steering-key macro slots.");
        macroCard.addView(macroListView);
        M3Components.addGap(ctx, macroCard, 8);
        macroCard.addView(M3Components.text(ctx,
                "Format: slot(0-7),key(0-17),trigger(1=short 2=long 3=dbl),action(0=free 1=mute 2=fan 3=bl 4=ir 5=ignore 6=remap),arg",
                M3Tokens.TYPE_LABEL_SM, M3Tokens.ON_SURFACE_VARIANT, false));
        M3Components.addGap(ctx, macroCard, 6);
        macroInput = new android.widget.EditText(ctx);
        macroInput.setHint("e.g. 0,3,2,1,0 (slot 0: key 3 long -> toggle mute)");
        macroInput.setTextColor(M3Tokens.ON_SURFACE);
        macroInput.setHintTextColor(M3Tokens.ON_SURFACE_VARIANT);
        macroInput.setBackground(M3Components.roundedShape(ctx, M3Tokens.SURFACE_CONTAINER_HIGH, M3Tokens.R_MD, M3Tokens.OUTLINE_VARIANT, 1));
        macroInput.setPadding(M3Tokens.dp(ctx, 12), M3Tokens.dp(ctx, 10), M3Tokens.dp(ctx, 12), M3Tokens.dp(ctx, 10));
        macroCard.addView(macroInput);
        M3Components.addGap(ctx, macroCard, 8);
        LinearLayout macroBtns = new LinearLayout(ctx);
        macroBtns.setOrientation(LinearLayout.HORIZONTAL);
        macroReadBtn = M3Components.outlinedButton(ctx, "Read Macros", R.drawable.ic_refresh, v -> actions.onReadMacros());
        macroBtns.addView(macroReadBtn);
        M3Components.addGap(ctx, macroBtns, 8);
        macroSaveBtn = M3Components.tonalButton(ctx, "Save Macro Slot", 0, v -> emitMacro());
        macroBtns.addView(macroSaveBtn);
        HorizontalScrollView macroScroll = new HorizontalScrollView(ctx);
        macroScroll.setHorizontalScrollBarEnabled(false);
        macroScroll.addView(macroBtns);
        macroCard.addView(macroScroll);
        pBus.addView(macroCard);
        catPanels[4] = pBus;

        for (int i = 0; i < catPanels.length; i++) {
            catPanels[i].setVisibility(i == 0 ? View.VISIBLE : View.GONE);
            root.addView(catPanels[i]);
        }
        updateDerivedVisuals();
    }

    private void addPreset(LinearLayout row, String name, int r, int g, int b, int dotColor) {
        LinearLayout btn = M3Components.outlinedButton(ctx, name, 0, v -> {
            sRgbR.setValue(r, false);
            sRgbG.setValue(g, false);
            sRgbB.setValue(b, false);
            markDirty();
            updateDerivedVisuals();
        });
        View dot = new View(ctx);
        int ds = M3Tokens.dp(ctx, 10);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(ds, ds);
        dlp.rightMargin = M3Tokens.dp(ctx, 8);
        dot.setLayoutParams(dlp);
        dot.setBackground(M3Components.roundedShape(ctx, dotColor, M3Tokens.R_PILL, 0, 0));
        btn.addView(dot, 0);
        row.addView(btn);
        M3Components.addGap(ctx, row, 8);
    }

    private M3Components.SliderRow addSlider(
            LinearLayout parent, String title, String subtitle,
            int min, int max, int step, int initial, M3Components.IntFormatter fmt) {
        M3Components.SliderRow row = new M3Components.SliderRow(ctx, title, subtitle, min, max, step, initial, fmt, v -> {
            markDirty();
            updateDerivedVisuals();
        });
        parent.addView(row.root);
        M3Components.addGap(ctx, parent, 10);
        return row;
    }

    private M3Components.SwitchRow addSwitch(LinearLayout parent, String title, String subtitle, boolean initial) {
        M3Components.SwitchRow row = new M3Components.SwitchRow(ctx, title, subtitle, initial, c -> markDirty());
        parent.addView(row.root);
        M3Components.addGap(ctx, parent, 10);
        return row;
    }

    void selectCategory(int idx) {
        if (idx == activeCat) return;
        activeCat = idx;
        for (int i = 0; i < catChips.length; i++) {
            catChips[i].setSelected(ctx, i == idx);
            catPanels[i].setVisibility(i == idx ? View.VISIBLE : View.GONE);
        }
        M3Components.animateFadeThrough(ctx, catPanels[idx]);
    }

    private void markDirty() {
        if (!dirty) {
            dirty = true;
            M3Components.setPillButtonEnabled(applyBtn, synced != null);
            M3Components.setPillButtonLabel(readRevertBtn, synced != null ? "Revert" : "Read");
            dirtyChip.update(ctx, R.drawable.ic_warning, synced != null ? "Unsaved changes" : "Read the MCU before editing",
                    M3Tokens.WARNING_CONTAINER, M3Tokens.ON_WARNING_CONTAINER);
        }
    }

    public void markSynced(String label) {
        dirty = false;
        M3Components.setPillButtonEnabled(applyBtn, false);
        M3Components.setPillButtonLabel(readRevertBtn, "Read");
        dirtyChip.update(ctx, R.drawable.ic_check_circle, label,
                M3Tokens.SURFACE_CONTAINER_HIGH, M3Tokens.ON_SURFACE_VARIANT);
    }

    private void updateDerivedVisuals() {
        int onT = sFanOn.getValue();
        int offT = sFanOff.getValue();
        if (onT == 0) {
            hysteresisLabel.setText("Closed-loop fan control disabled (MCU uses stock fan behavior)");
            hysteresisLabel.setBackground(M3Components.roundedShape(ctx, M3Tokens.SURFACE_CONTAINER_HIGH, M3Tokens.R_MD, 0, 0));
            hysteresisLabel.setTextColor(M3Tokens.ON_SURFACE_VARIANT);
        } else if (offT > onT) {
            hysteresisLabel.setText(String.format(Locale.US,
                    "Invalid: Fan OFF (%d °C) must be <= Fan ON (%d °C)", offT, onT));
            hysteresisLabel.setBackground(M3Components.roundedShape(ctx, M3Tokens.ERROR_CONTAINER, M3Tokens.R_MD, 0, 0));
            hysteresisLabel.setTextColor(M3Tokens.ON_ERROR_CONTAINER);
        } else {
            int diff = onT - offT;
            hysteresisLabel.setText(String.format(Locale.US,
                    "Closed-loop hysteresis: %d °C (ON at %d °C · OFF at %d °C)%s",
                    diff, onT, offT, diff <= 2 ? " — widen gap to prevent fan hunting" : ""));
            hysteresisLabel.setBackground(M3Components.roundedShape(ctx, M3Tokens.TERTIARY_CONTAINER, M3Tokens.R_MD, 0, 0));
            hysteresisLabel.setTextColor(M3Tokens.ON_TERTIARY_CONTAINER);
        }

        int r = sRgbR.getValue(), g = sRgbG.getValue(), b = sRgbB.getValue(), night = sRgbNight.getValue();
        boolean stock = (r == 255 && g == 255 && b == 255);
        int dr = stock ? 46 : r;
        int dg = stock ? 210 : g;
        int db = stock ? 112 : b;
        int dim = night == 0 ? 100 : night;   // 0 means no dimming.
        int nr = Math.round(dr * dim / 100f);
        int ng = Math.round(dg * dim / 100f);
        int nb = Math.round(db * dim / 100f);

        daySwatch.setBackground(M3Components.roundedShape(ctx, Color.rgb(dr, dg, db), M3Tokens.R_MD, M3Tokens.OUTLINE_VARIANT, 1));
        nightSwatch.setBackground(M3Components.roundedShape(ctx, Color.rgb(nr, ng, nb), M3Tokens.R_MD, M3Tokens.OUTLINE_VARIANT, 1));
        nightSwatchLabel.setText(String.format(Locale.US, "Night %d%%", night));
        rgbSummary.setText(stock
                ? String.format(Locale.US, "Stock FYT lighting · Night dim %d%%", night)
                : String.format(Locale.US, "Custom RGB (%d, %d, %d) · Night dim %d%%", r, g, b, night));
    }

    private OpenFytProtocol.Policy synced;

    /** What the edits started from, or null before the first read. */
    public int[] baseline() { return synced == null ? null : synced.raw; }

    /** True while the screen holds edits that have not been verified on the MCU. */
    public boolean isDirty() { return dirty; }

    /** Persists the synced baseline, dirty flag and every edited widget value across recreation. */
    public void saveState(Bundle state) {
        if (state == null) return;
        state.putIntArray("policy.synced", synced == null ? null : synced.raw);
        state.putIntArray("policy.edited", currentValues());
        state.putBoolean("policy.dirty", dirty);
        state.putInt("policy.category", activeCat);
        state.putInt("policy.hyst", powerLowHystAdc);
        state.putString("policy.macroText", macroInput.getText().toString());
    }

    /** Restores saved state without marking the restored edits as synced. */
    public void restoreState(Bundle state) {
        if (state == null) return;
        int[] raw = state.getIntArray("policy.synced");
        if (raw != null && raw.length == OpenFytProtocol.POLICY_SIZE) {
            OpenFytProtocol.Policy p = new OpenFytProtocol.Policy();
            System.arraycopy(raw, 0, p.raw, 0, raw.length);
            synced = p;
        } else {
            synced = null;
        }
        int[] edited = state.getIntArray("policy.edited");
        if (edited != null && edited.length == OpenFytProtocol.POLICY_SIZE) applyWidgets(edited);
        else if (synced != null) applyWidgets(synced.raw);
        powerLowHystAdc = Math.max(0, state.getInt("policy.hyst", powerLowHystAdc));
        String macro = state.getString("policy.macroText");
        if (macro != null) macroInput.setText(macro);
        activeCat = Math.max(0, Math.min(catChips.length - 1, state.getInt("policy.category", activeCat)));
        for (int i = 0; i < catChips.length; i++) {
            catChips[i].setSelected(ctx, i == activeCat);
            catPanels[i].setVisibility(i == activeCat ? View.VISIBLE : View.GONE);
        }
        updateDerivedVisuals();
        if (state.getBoolean("policy.dirty", false)) {
            dirty = false;
            markDirty();
        } else if (synced != null) {
            markSynced("Read from MCU");
        } else {
            markSynced("Read MCU to sync");
        }
    }

    /** Another controller may answer next, so nothing read before counts any more. */
    public void disconnected() {
        synced = null;
        markSynced("Read MCU to sync");
    }

    public void loadPolicy(OpenFytProtocol.Policy pol) {
        synced = pol;
        applyWidgets(pol.raw);
        updateDerivedVisuals();
        markSynced("Read from MCU");
    }

    private void applyWidgets(int[] raw) {
        sLowOff.setValue(raw[0], false);
        sLowOn.setValue(raw[1], false);
        sCrankDs.setValue(raw[2], false);
        sAccGrace.setValue(raw[3], false);
        sFanOn.setValue(raw[4], false);
        sFanOff.setValue(raw[5], false);
        sMuteLead.setValue(raw[6], false);
        sUnmuteLag.setValue(raw[7], false);
        sKeyTol.setValue(raw[10], false);
        sDblClick.setValue(raw[11], false);
        sRgbR.setValue(raw[12], false);
        sRgbG.setValue(raw[13], false);
        sRgbB.setValue(raw[14], false);
        sRgbNight.setValue(raw[15], false);
        swCrankMute.setCheckedQuiet((raw[16] & OpenFytProtocol.POLICY_CRANK_MUTE) != 0);
        swHwRecovery.setCheckedQuiet((raw[16] & OpenFytProtocol.POLICY_HW_RECOVERY) != 0);
        swBusCheck.setCheckedQuiet((raw[16] & OpenFytProtocol.POLICY_BUS_CHECK) != 0);
        swAmpAlwaysOn.setCheckedQuiet((raw[16] & OpenFytProtocol.POLICY_AMP_ALWAYS_ON) != 0);
        swRevMute.setCheckedQuiet((raw[16] & OpenFytProtocol.POLICY_REV_MUTE) != 0);
        delaySingle.setCheckedQuiet((raw[16] & OpenFytProtocol.POLICY_DBL_DELAY) != 0);
        sAmpOnDs.setValue(raw[17], false);
        sAmpOffDs.setValue(raw[18], false);
        sTempMuteDs.setValue(raw[19], false);
        sBeepMs.setValue(raw[20], false);
        busSum.setValue(raw[21], false);
        failSafe.setValue(raw[22], false);
        overtemp.setValue(raw[23], false);
    }

    public void setPowerLowHystAdc(int hyst) {
        powerLowHystAdc = Math.max(0, hyst);
    }

    public void setMacrosSupported(boolean supported) {
        macroReadBtn.setEnabled(supported);
        macroSaveBtn.setEnabled(supported);
        macroReadBtn.setAlpha(supported ? 1f : 0.45f);
        macroSaveBtn.setAlpha(supported ? 1f : 0.45f);
        if (!supported) macroListView.setText("Steering macros disabled in this firmware build (--without macros).");
    }

    public void updateMacros(java.util.List<OpenFytProtocol.MacroEntry> list) {
        if (list == null || list.isEmpty()) {
            macroListView.setText("No macro slots returned.");
            return;
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) sb.append('\n');
            sb.append(list.get(i).describe());
        }
        macroListView.setText(sb.toString());
    }

    private void emitMacro() {
        String[] p = macroInput.getText().toString().trim().split("[,\\s]+");
        if (p.length < 4) {
            actions.onPolicyValidationError("Macro needs slot,key,trigger,action[,arg]");
            return;
        }
        try {
            int slot = Integer.parseInt(p[0]);
            int key = Integer.parseInt(p[1]);
            int trig = Integer.parseInt(p[2]);
            int act = Integer.parseInt(p[3]);
            int arg = p.length >= 5 ? Integer.parseInt(p[4]) : 0;
            if (slot < 0 || slot > 7 || key < 0 || key > 17 || trig < 0 || trig > 3 || act < 0 || act > 6 || arg < 0 || arg > 255) {
                actions.onPolicyValidationError("Macro value out of range");
                return;
            }
            actions.onSetMacro(slot, key, trig, act, arg);
        } catch (NumberFormatException e) {
            actions.onPolicyValidationError("Invalid number in macro");
        }
    }

    /** Current widget values over the synced baseline; unedited bytes come from the baseline. */
    private int[] currentValues() {
        int[] base = synced != null ? synced.raw : new int[OpenFytProtocol.POLICY_SIZE];
        int[] candidate = Arrays.copyOf(base, OpenFytProtocol.POLICY_SIZE);
        // Preserve bits without a dedicated control: gamma and POLICY_HOST_PROMPT.
        int flags = (base[16] & (OpenFytProtocol.POLICY_GAMMA | OpenFytProtocol.POLICY_HOST_PROMPT))
                | (swCrankMute.isChecked() ? OpenFytProtocol.POLICY_CRANK_MUTE : 0)
                | (swHwRecovery.isChecked() ? OpenFytProtocol.POLICY_HW_RECOVERY : 0)
                | (swBusCheck.isChecked() ? OpenFytProtocol.POLICY_BUS_CHECK : 0)
                | (swAmpAlwaysOn.isChecked() ? OpenFytProtocol.POLICY_AMP_ALWAYS_ON : 0)
                | (swRevMute.isChecked() ? OpenFytProtocol.POLICY_REV_MUTE : 0);
        candidate[0] = sLowOff.getValue();
        candidate[1] = sLowOn.getValue();
        candidate[2] = sCrankDs.getValue();
        candidate[3] = sAccGrace.getValue();
        candidate[4] = sFanOn.getValue();
        candidate[5] = sFanOff.getValue();
        candidate[6] = sMuteLead.getValue();
        candidate[7] = sUnmuteLag.getValue();
        candidate[8] = base[8];
        candidate[9] = base[9];
        candidate[10] = sKeyTol.getValue();
        candidate[11] = sDblClick.getValue();
        candidate[12] = sRgbR.getValue();
        candidate[13] = sRgbG.getValue();
        candidate[14] = sRgbB.getValue();
        candidate[15] = sRgbNight.getValue();
        candidate[16] = flags | (delaySingle.isChecked() ? OpenFytProtocol.POLICY_DBL_DELAY : 0);
        candidate[21] = busSum.getValue();
        candidate[22] = failSafe.getValue();
        candidate[23] = overtemp.getValue();
        candidate[17] = sAmpOnDs.getValue();
        candidate[18] = sAmpOffDs.getValue();
        candidate[19] = sTempMuteDs.getValue();
        candidate[20] = sBeepMs.getValue();
        return candidate;
    }

    private void emitApply() {
        // Gamma, night floor and fade moved the panel's VCOM voltage, not its brightness. Kept as they are.
        int[] candidate = currentValues();

        String err = OpenFytProtocol.validatePolicyValues(candidate, powerLowHystAdc);
        if (err != null) {
            dirtyChip.update(ctx, R.drawable.ic_warning, err,
                    M3Tokens.ERROR_CONTAINER, M3Tokens.ON_ERROR_CONTAINER);
            actions.onPolicyValidationError(err);
            return;
        }

        actions.onApplyPolicy(candidate);
    }

    private void confirmReset() {
        new AlertDialog.Builder(ctx)
                .setTitle("Reset Policy to Defaults?")
                .setMessage("Restores all 24 OpenFYT policy fields on the MCU to their defaults. These follow stock FYT behavior, apart from the documented differences.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Reset to Defaults", (d, w) -> actions.onResetStock())
                .show();
    }
}
