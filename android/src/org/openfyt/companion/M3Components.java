package org.openfyt.companion;

import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;

/**
 * Material 3 UI building blocks implemented directly on Android SDK 35 views
 * (zero external Gradle dependencies). Every interactive element enforces >= 48dp touch targets,
 * RippleDrawable feedback, haptic confirmation, tabular numerals, and sp text scaling.
 */
public final class M3Components {
    private M3Components() {}

    public interface IntFormatter {
        String format(int value);
    }

    public interface IntListener {
        void onValueChanged(int value);
    }

    public interface BoolListener {
        void onCheckedChanged(boolean checked);
    }

    public static Typeface sansMedium() {
        return Typeface.create("sans-serif-medium", Typeface.NORMAL);
    }

    public static Typeface sansRegular() {
        return Typeface.create("sans-serif", Typeface.NORMAL);
    }

    public static GradientDrawable roundedShape(Context ctx, int fill, int radiusDp, int strokeColor, int strokeDp) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.RECTANGLE);
        d.setColor(fill);
        d.setCornerRadius(M3Tokens.dp(ctx, radiusDp));
        if (strokeDp > 0 && strokeColor != 0) {
            d.setStroke(M3Tokens.dp(ctx, strokeDp), strokeColor);
        }
        return d;
    }

    public static RippleDrawable rippleSurface(Context ctx, int fill, int ripple, int radiusDp, int strokeColor, int strokeDp) {
        GradientDrawable content = roundedShape(ctx, fill, radiusDp, strokeColor, strokeDp);
        GradientDrawable mask = roundedShape(ctx, Color.WHITE, radiusDp, 0, 0);
        return new RippleDrawable(ColorStateList.valueOf(ripple), content, mask);
    }

    public static TextView text(Context ctx, String value, float sp, int color, boolean medium) {
        TextView tv = new TextView(ctx);
        tv.setText(value);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        tv.setTextColor(color);
        tv.setTypeface(medium ? sansMedium() : sansRegular());
        return tv;
    }

    /** TextView lays out and redraws even when it is given the text it already shows. */
    static void setTextIfChanged(TextView view, CharSequence text) {
        if (!android.text.TextUtils.equals(text, view.getText())) view.setText(text);
    }

    public static TextView tabularText(Context ctx, String value, float sp, int color, boolean medium) {
        TextView tv = text(ctx, value, sp, color, medium);
        tv.setFontFeatureSettings("tnum");
        return tv;
    }

    public static TextView monoBlock(Context ctx, String value) {
        TextView tv = new TextView(ctx);
        tv.setText(value);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, M3Tokens.TYPE_LABEL_MD);
        tv.setTextColor(M3Tokens.ON_SURFACE);
        tv.setTypeface(Typeface.MONOSPACE);
        tv.setLineSpacing(M3Tokens.dp(ctx, 3), 1f);
        tv.setBackground(roundedShape(ctx, M3Tokens.SURFACE_CONTAINER_LOWEST, M3Tokens.R_MD, M3Tokens.OUTLINE_VARIANT, 1));
        int px = M3Tokens.dp(ctx, M3Tokens.SP_12);
        int py = M3Tokens.dp(ctx, M3Tokens.SP_12);
        tv.setPadding(px, py, px, py);
        return tv;
    }

    /** Input for values that a slider cannot hold, such as hex bytes. */
    static android.widget.EditText valueInput(Context ctx, String hint) {
        android.widget.EditText input = new android.widget.EditText(ctx);
        input.setHint(hint);
        input.setTextColor(M3Tokens.ON_SURFACE);
        input.setHintTextColor(M3Tokens.ON_SURFACE_VARIANT);
        input.setBackground(roundedShape(ctx, M3Tokens.SURFACE_CONTAINER_HIGH, M3Tokens.R_MD, M3Tokens.OUTLINE_VARIANT, 1));
        input.setPadding(M3Tokens.dp(ctx, 12), M3Tokens.dp(ctx, 10), M3Tokens.dp(ctx, 12), M3Tokens.dp(ctx, 10));
        return input;
    }

    public static LinearLayout tonalCard(Context ctx, int surfaceColor, int radiusDp, int padDp) {
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(roundedShape(ctx, surfaceColor, radiusDp, 0, 0));
        int p = M3Tokens.dp(ctx, padDp);
        box.setPadding(p, p, p, p);
        return box;
    }

    public static LinearLayout outlinedCard(Context ctx, int surfaceColor, int radiusDp, int padDp) {
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(roundedShape(ctx, surfaceColor, radiusDp, M3Tokens.OUTLINE_VARIANT, 1));
        int p = M3Tokens.dp(ctx, padDp);
        box.setPadding(p, p, p, p);
        return box;
    }

    public static ImageView iconView(Context ctx, int resId, int sizeDp, int tint) {
        ImageView iv = new ImageView(ctx);
        if (resId != 0) iv.setImageResource(resId);
        iv.setImageTintList(ColorStateList.valueOf(tint));
        int s = M3Tokens.dp(ctx, sizeDp);
        iv.setLayoutParams(new LinearLayout.LayoutParams(s, s));
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        return iv;
    }

    /** Pill button with Material 3 ripple, optional leading icon, >= 48dp touch height, haptic tap. */
    public static LinearLayout pillButton(
            Context ctx, String label, int iconRes, int bg, int fg, int strokeColor, View.OnClickListener onClick) {
        LinearLayout btn = new LinearLayout(ctx);
        btn.setOrientation(LinearLayout.HORIZONTAL);
        btn.setGravity(Gravity.CENTER);
        btn.setClickable(true);
        btn.setFocusable(true);
        btn.setMinimumHeight(M3Tokens.dp(ctx, 48));
        int px = M3Tokens.dp(ctx, 18);
        int py = M3Tokens.dp(ctx, 10);
        btn.setPadding(px, py, px, py);
        int ripple = (bg == M3Tokens.PRIMARY) ? M3Tokens.RIPPLE_ON_PRIMARY : M3Tokens.RIPPLE_ON_DARK;
        btn.setBackground(rippleSurface(ctx, bg, ripple, M3Tokens.R_PILL, strokeColor, strokeColor != 0 ? 1 : 0));

        if (iconRes != 0) {
            ImageView iv = iconView(ctx, iconRes, 18, fg);
            LinearLayout.LayoutParams ilp = (LinearLayout.LayoutParams) iv.getLayoutParams();
            ilp.rightMargin = M3Tokens.dp(ctx, 8);
            iv.setTag("btn_icon");
            btn.addView(iv);
        }
        TextView tv = text(ctx, label, M3Tokens.TYPE_LABEL_LG, fg, true);
        tv.setMaxLines(3);
        tv.setTag("btn_label");
        btn.addView(tv);
        btn.setContentDescription(label);
        btn.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            if (onClick != null) onClick.onClick(v);
        });
        return btn;
    }

    public static void setPillButtonLabel(LinearLayout btn, String label) {
        TextView tv = btn.findViewWithTag("btn_label");
        if (tv != null) setTextIfChanged(tv, label);
        btn.setContentDescription(label);
    }

    public static void setPillButtonEnabled(LinearLayout btn, boolean enabled) {
        if (btn.getTag(R.id.tag_orig_bg) != null && btn.isEnabled() == enabled) return;
        btn.setEnabled(enabled);
        btn.setAlpha(1f);
        TextView tv = btn.findViewWithTag("btn_label");
        ImageView iv = btn.findViewWithTag("btn_icon");
        Object origBg = btn.getTag(R.id.tag_orig_bg);
        Object origFg = btn.getTag(R.id.tag_orig_fg);
        if (origBg == null && btn.getBackground() != null) {
            btn.setTag(R.id.tag_orig_bg, btn.getBackground());
        }
        if (origFg == null && tv != null) {
            btn.setTag(R.id.tag_orig_fg, tv.getCurrentTextColor());
        }
        if (enabled) {
            if (btn.getTag(R.id.tag_orig_bg) instanceof Drawable) {
                btn.setBackground((Drawable) btn.getTag(R.id.tag_orig_bg));
            }
            if (btn.getTag(R.id.tag_orig_fg) instanceof Integer) {
                int fg = (Integer) btn.getTag(R.id.tag_orig_fg);
                if (tv != null) tv.setTextColor(fg);
                if (iv != null) iv.setImageTintList(ColorStateList.valueOf(fg));
            }
        } else {
            btn.setBackground(roundedShape(btn.getContext(), M3Tokens.DISABLED_CONTAINER, M3Tokens.R_PILL, 0, 0));
            if (tv != null) tv.setTextColor(M3Tokens.DISABLED_CONTENT);
            if (iv != null) iv.setImageTintList(ColorStateList.valueOf(M3Tokens.DISABLED_CONTENT));
        }
    }

    public static LinearLayout filledButton(Context ctx, String label, int iconRes, View.OnClickListener onClick) {
        return pillButton(ctx, label, iconRes, M3Tokens.PRIMARY, M3Tokens.ON_PRIMARY, 0, onClick);
    }

    public static LinearLayout tonalButton(Context ctx, String label, int iconRes, View.OnClickListener onClick) {
        return pillButton(ctx, label, iconRes, M3Tokens.SECONDARY_CONTAINER, M3Tokens.ON_SECONDARY_CONTAINER, 0, onClick);
    }

    public static LinearLayout outlinedButton(Context ctx, String label, int iconRes, View.OnClickListener onClick) {
        return pillButton(ctx, label, iconRes, Color.TRANSPARENT, M3Tokens.ON_SURFACE, M3Tokens.OUTLINE_VARIANT, onClick);
    }

    public static LinearLayout outlinedDangerButton(Context ctx, String label, int iconRes, View.OnClickListener onClick) {
        return pillButton(ctx, label, iconRes, Color.TRANSPARENT, M3Tokens.ERROR, M3Tokens.OUTLINE_VARIANT, onClick);
    }

    public static LinearLayout dangerButton(Context ctx, String label, int iconRes, View.OnClickListener onClick) {
        return pillButton(ctx, label, iconRes, M3Tokens.ERROR_CONTAINER, M3Tokens.ON_ERROR_CONTAINER, 0, onClick);
    }

    public static String formatSupplyVolts(int adc) {
        return adc + " ADC";
    }

    /** Status pill with icon + text so color is never the sole indicator. */
    public static final class StatusChip {
        public final LinearLayout root;
        public final ImageView icon;
        public final TextView label;
        private int iconRes, bg, fg;

        public StatusChip(Context ctx, int iconRes, String text, int bg, int fg) {
            this.iconRes = iconRes;
            this.bg = bg;
            this.fg = fg;
            root = new LinearLayout(ctx);
            root.setOrientation(LinearLayout.HORIZONTAL);
            root.setGravity(Gravity.CENTER_VERTICAL);
            int px = M3Tokens.dp(ctx, 10);
            int py = M3Tokens.dp(ctx, 5);
            root.setPadding(px, py, px, py);
            root.setBackground(roundedShape(ctx, bg, M3Tokens.R_PILL, 0, 0));

            icon = iconView(ctx, iconRes, 14, fg);
            LinearLayout.LayoutParams ilp = (LinearLayout.LayoutParams) icon.getLayoutParams();
            ilp.rightMargin = M3Tokens.dp(ctx, 6);
            if (iconRes == 0) icon.setVisibility(View.GONE);
            root.addView(icon);

            label = M3Components.tabularText(ctx, text, M3Tokens.TYPE_LABEL_MD, fg, true);
            label.setMaxLines(2);
            root.addView(label);
        }

        public void update(Context ctx, int iconRes, String text, int bg, int fg) {
            setTextIfChanged(label, text);
            if (this.iconRes == iconRes && this.bg == bg && this.fg == fg) return;
            this.iconRes = iconRes;
            this.bg = bg;
            this.fg = fg;
            root.setBackground(roundedShape(ctx, bg, M3Tokens.R_PILL, 0, 0));
            if (iconRes != 0) {
                icon.setVisibility(View.VISIBLE);
                icon.setImageResource(iconRes);
                icon.setImageTintList(ColorStateList.valueOf(fg));
            } else {
                icon.setVisibility(View.GONE);
            }
            label.setTextColor(fg);
        }
    }

    /** Material 3 Filter Chip (8dp corners + leading checkmark when selected, distinct from pill buttons). */
    public static final class FilterChip {
        public final LinearLayout root;
        public final ImageView checkIcon;
        public final TextView label;

        public FilterChip(Context ctx, String text, boolean initialSelected, View.OnClickListener onClick) {
            root = new LinearLayout(ctx);
            root.setOrientation(LinearLayout.HORIZONTAL);
            root.setGravity(Gravity.CENTER_VERTICAL);
            root.setClickable(true);
            root.setFocusable(true);
            root.setMinimumHeight(M3Tokens.dp(ctx, 56));
            int px = M3Tokens.dp(ctx, 14);
            int py = M3Tokens.dp(ctx, 8);
            root.setPadding(px, py, px, py);

            checkIcon = iconView(ctx, R.drawable.ic_check_circle, 16, M3Tokens.ON_SECONDARY_CONTAINER);
            LinearLayout.LayoutParams clp = (LinearLayout.LayoutParams) checkIcon.getLayoutParams();
            clp.rightMargin = M3Tokens.dp(ctx, 6);
            root.addView(checkIcon);

            label = M3Components.text(ctx, text, M3Tokens.TYPE_LABEL_LG, M3Tokens.ON_SURFACE_VARIANT, true);
            label.setMaxLines(2);
            root.addView(label);
            setSelected(ctx, initialSelected);

            root.setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                if (onClick != null) onClick.onClick(v);
            });
        }

        public void setSelected(Context ctx, boolean sel) {
            checkIcon.setVisibility(sel ? View.VISIBLE : View.GONE);
            if (sel) {
                root.setBackground(rippleSurface(ctx, M3Tokens.SECONDARY_CONTAINER, M3Tokens.RIPPLE_ON_DARK, M3Tokens.R_SM, 0, 0));
                label.setTextColor(M3Tokens.ON_SECONDARY_CONTAINER);
            } else {
                root.setBackground(rippleSurface(ctx, Color.TRANSPARENT, M3Tokens.RIPPLE_ON_DARK, M3Tokens.R_SM, M3Tokens.OUTLINE_VARIANT, 1));
                label.setTextColor(M3Tokens.ON_SURFACE_VARIANT);
            }
            root.setSelected(sel);
        }
    }

    /** Material 3 Two-Option Segmented Button with selected checkmark and center divider. */
    public static final class SegmentedToggle {
        public final LinearLayout root;
        private final LinearLayout leftBtn, rightBtn;
        private final ImageView leftCheck, rightCheck;
        private final TextView leftLabel, rightLabel;
        private final Context ctx;
        private Boolean rightSelected;

        public SegmentedToggle(Context ctx, String leftText, String rightText, boolean initialRight, BoolListener onChanged) {
            this.ctx = ctx;
            this.rightSelected = initialRight;
            root = new LinearLayout(ctx);
            root.setOrientation(LinearLayout.HORIZONTAL);
            root.setGravity(Gravity.CENTER_VERTICAL);
            root.setBackground(roundedShape(ctx, M3Tokens.SURFACE_CONTAINER_HIGH, M3Tokens.R_PILL, M3Tokens.OUTLINE_VARIANT, 1));
            int p = M3Tokens.dp(ctx, 3);
            root.setPadding(p, p, p, p);

            leftBtn = makeSeg(leftText);
            leftCheck = leftBtn.findViewWithTag("seg_chk");
            leftLabel = leftBtn.findViewWithTag("seg_lbl");

            View centerDiv = new View(ctx);
            centerDiv.setBackgroundColor(M3Tokens.OUTLINE_VARIANT);
            centerDiv.setAlpha(0.6f);
            centerDiv.setLayoutParams(new LinearLayout.LayoutParams(M3Tokens.dp(ctx, 1), M3Tokens.dp(ctx, 24)));

            rightBtn = makeSeg(rightText);
            rightCheck = rightBtn.findViewWithTag("seg_chk");
            rightLabel = rightBtn.findViewWithTag("seg_lbl");

            root.addView(leftBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            root.addView(centerDiv);
            root.addView(rightBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            leftBtn.setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                if (onChanged != null) onChanged.onCheckedChanged(false);
            });
            rightBtn.setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                if (onChanged != null) onChanged.onCheckedChanged(true);
            });
            applyState();
        }

        private LinearLayout makeSeg(String txt) {
            LinearLayout b = new LinearLayout(ctx);
            b.setOrientation(LinearLayout.HORIZONTAL);
            b.setGravity(Gravity.CENTER);
            b.setClickable(true);
            b.setFocusable(true);
            b.setMinimumHeight(M3Tokens.dp(ctx, 56));
            b.setPadding(M3Tokens.dp(ctx, 14), M3Tokens.dp(ctx, 8), M3Tokens.dp(ctx, 14), M3Tokens.dp(ctx, 8));

            ImageView chk = iconView(ctx, R.drawable.ic_check_circle, 16, M3Tokens.ON_PRIMARY_CONTAINER);
            LinearLayout.LayoutParams clp = (LinearLayout.LayoutParams) chk.getLayoutParams();
            clp.rightMargin = M3Tokens.dp(ctx, 6);
            chk.setTag("seg_chk");
            b.addView(chk);

            TextView tv = M3Components.text(ctx, txt, M3Tokens.TYPE_LABEL_LG, M3Tokens.ON_SURFACE_VARIANT, true);
            tv.setMaxLines(2);
            tv.setTag("seg_lbl");
            b.addView(tv);
            return b;
        }

        public void setRightSelected(Boolean right) {
            if (java.util.Objects.equals(rightSelected, right)) return;
            this.rightSelected = right;
            applyState();
        }

        public void enable(boolean enabled) {
            leftBtn.setEnabled(enabled);
            rightBtn.setEnabled(enabled);
            root.setAlpha(enabled ? 1f : .55f);
        }

        private void applyState() {
            boolean left = Boolean.FALSE.equals(rightSelected);
            boolean right = Boolean.TRUE.equals(rightSelected);
            leftBtn.setSelected(left);
            rightBtn.setSelected(right);
            leftCheck.setVisibility(left ? View.VISIBLE : View.GONE);
            leftBtn.setBackground(rippleSurface(ctx, left ? M3Tokens.PRIMARY_CONTAINER : Color.TRANSPARENT,
                    M3Tokens.RIPPLE_ON_DARK, M3Tokens.R_PILL, 0, 0));
            leftLabel.setTextColor(left ? M3Tokens.ON_PRIMARY_CONTAINER : M3Tokens.ON_SURFACE_VARIANT);

            rightCheck.setVisibility(right ? View.VISIBLE : View.GONE);
            rightCheck.setImageTintList(ColorStateList.valueOf(M3Tokens.ON_SECONDARY_CONTAINER));
            rightBtn.setBackground(rippleSurface(ctx, right ? M3Tokens.SECONDARY_CONTAINER : Color.TRANSPARENT,
                    M3Tokens.RIPPLE_ON_DARK, M3Tokens.R_PILL, 0, 0));
            rightLabel.setTextColor(right ? M3Tokens.ON_SECONDARY_CONTAINER : M3Tokens.ON_SURFACE_VARIANT);
        }
    }

    public static View hairlineDivider(Context ctx) {
        View v = new View(ctx);
        v.setBackgroundColor(M3Tokens.OUTLINE_VARIANT);
        v.setAlpha(0.45f);
        v.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, M3Tokens.dp(ctx, 1)));
        return v;
    }

    /** Material 3 Navigation Rail item with animated pill indicator. */
    public static final class RailItem {
        public final LinearLayout root;
        public final FrameLayout pill;
        public final ImageView icon;
        public final TextView label;
        private final Context ctx;
        private boolean active;

        public RailItem(Context ctx, String title, int iconRes, View.OnClickListener onClick) {
            this.ctx = ctx;
            root = new LinearLayout(ctx);
            root.setOrientation(LinearLayout.VERTICAL);
            root.setGravity(Gravity.CENTER_HORIZONTAL);
            root.setClickable(true);
            root.setFocusable(true);
            root.setMinimumHeight(M3Tokens.dp(ctx, 64));
            int py = M3Tokens.dp(ctx, 8);
            root.setPadding(M3Tokens.dp(ctx, 6), py, M3Tokens.dp(ctx, 6), py);
            root.setContentDescription(title);

            pill = new FrameLayout(ctx);
            int pw = M3Tokens.dp(ctx, 56);
            int ph = M3Tokens.dp(ctx, 32);
            LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(pw, ph);
            pill.setLayoutParams(plp);
            pill.setBackground(rippleSurface(ctx, Color.TRANSPARENT, M3Tokens.RIPPLE_ON_DARK, M3Tokens.R_PILL, 0, 0));

            icon = iconView(ctx, iconRes, 22, M3Tokens.ON_SURFACE_VARIANT);
            FrameLayout.LayoutParams ilp = new FrameLayout.LayoutParams(M3Tokens.dp(ctx, 22), M3Tokens.dp(ctx, 22), Gravity.CENTER);
            icon.setLayoutParams(ilp);
            pill.addView(icon);
            root.addView(pill);

            label = M3Components.text(ctx, title, M3Tokens.TYPE_LABEL_SM, M3Tokens.ON_SURFACE_VARIANT, true);
            label.setGravity(Gravity.CENTER);
            label.setMaxLines(3);
            LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            llp.topMargin = M3Tokens.dp(ctx, 4);
            label.setLayoutParams(llp);
            root.addView(label);

            root.setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                if (onClick != null) onClick.onClick(v);
            });
        }

        public void setActive(boolean isActive, boolean animate) {
            if (active == isActive && animate) return;
            active = isActive;
            int bg = isActive ? M3Tokens.PRIMARY_CONTAINER : Color.TRANSPARENT;
            int ic = isActive ? M3Tokens.ON_PRIMARY_CONTAINER : M3Tokens.ON_SURFACE_VARIANT;
            int tc = isActive ? M3Tokens.ON_SURFACE : M3Tokens.ON_SURFACE_VARIANT;
            pill.setBackground(rippleSurface(ctx, bg, M3Tokens.RIPPLE_ON_DARK, M3Tokens.R_PILL, 0, 0));
            icon.setImageTintList(ColorStateList.valueOf(ic));
            label.setTextColor(tc);
            root.setSelected(isActive);

            if (isActive && animate && M3Tokens.animationsEnabled(ctx)) {
                pill.setScaleX(0.65f);
                pill.animate()
                        .scaleX(1f)
                        .setDuration(M3Tokens.DUR_MEDIUM)
                        .setInterpolator(M3Tokens.emphasizedDecelerate())
                        .start();
            } else {
                pill.setScaleX(1f);
            }
        }
    }

    /** Material 3 Switch row with full-row tap target (>= 60dp) and helper text. */
    public static final class SwitchRow {
        public final LinearLayout root;
        public final Switch toggle;
        private boolean suppress;

        public SwitchRow(Context ctx, String title, String subtitle, boolean initial, BoolListener listener) {
            root = new LinearLayout(ctx);
            root.setOrientation(LinearLayout.HORIZONTAL);
            root.setGravity(Gravity.CENTER_VERTICAL);
            root.setClickable(true);
            root.setFocusable(false);
            root.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            root.setMinimumHeight(M3Tokens.dp(ctx, 60));
            int px = M3Tokens.dp(ctx, 14);
            int py = M3Tokens.dp(ctx, 10);
            root.setPadding(px, py, px, py);
            root.setBackground(rippleSurface(ctx, M3Tokens.SURFACE_CONTAINER, M3Tokens.RIPPLE_ON_DARK, M3Tokens.R_LG, 0, 0));

            LinearLayout texts = new LinearLayout(ctx);
            texts.setOrientation(LinearLayout.VERTICAL);
            texts.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            tlp.rightMargin = M3Tokens.dp(ctx, 12);
            texts.setLayoutParams(tlp);

            texts.addView(M3Components.text(ctx, title, M3Tokens.TYPE_BODY_LG, M3Tokens.ON_SURFACE, true));
            if (subtitle != null && !subtitle.isEmpty()) {
                TextView sub = M3Components.text(ctx, subtitle, M3Tokens.TYPE_BODY_MD, M3Tokens.ON_SURFACE_VARIANT, false);
                sub.setPadding(0, M3Tokens.dp(ctx, 2), 0, 0);
                texts.addView(sub);
            }
            root.addView(texts);

            final String description = title
                    + (subtitle != null && !subtitle.isEmpty() ? ". " + subtitle : "");
            toggle = new Switch(ctx);
            toggle.setContentDescription(description);
            toggle.setChecked(initial);
            styleSwitch(toggle);
            applyStateDescription(toggle);
            toggle.setOnCheckedChangeListener((btn, isChecked) -> {
                if (suppress) return;
                applyStateDescription(btn);
                btn.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                if (listener != null) listener.onCheckedChanged(isChecked);
            });
            root.addView(toggle);
            root.setOnClickListener(v -> toggle.toggle());
        }

        public boolean isChecked() { return toggle.isChecked(); }

        public void setCheckedQuiet(boolean checked) {
            suppress = true;
            toggle.setChecked(checked);
            suppress = false;
            applyStateDescription(toggle);
        }
    }

    private static void applyStateDescription(android.widget.CompoundButton sw) {
        if (Build.VERSION.SDK_INT >= 30) sw.setStateDescription(sw.isChecked() ? "On" : "Off");
    }

    public static void styleSwitch(Switch sw) {
        int[][] states = new int[][]{
            new int[]{android.R.attr.state_checked},
            new int[]{}
        };
        sw.setThumbTintList(new ColorStateList(states, new int[]{M3Tokens.ON_PRIMARY, M3Tokens.OUTLINE}));
        sw.setTrackTintList(new ColorStateList(states, new int[]{M3Tokens.PRIMARY, M3Tokens.SURFACE_CONTAINER_HIGHEST}));
    }

    /**
     * Tactile automotive Slider + Stepper (- / +) setting row.
     * Eliminates on-screen keyboard entry for numeric MCU parameters.
     */
    public static final class SliderRow {
        public final LinearLayout root;
        public final SeekBar seekBar;
        public final TextView valueBadge;
        private final int min, max, step;
        private final IntFormatter formatter;
        private final IntListener listener;
        private int value;
        private boolean suppress;

        public SliderRow(
                Context ctx, String title, String subtitle,
                int min, int max, int step, int initial,
                IntFormatter formatter, IntListener listener) {
            this.min = min;
            this.max = max;
            this.step = Math.max(1, step);
            this.formatter = formatter;
            this.listener = listener;
            this.value = clamp(initial);

            root = M3Components.tonalCard(ctx, M3Tokens.SURFACE_CONTAINER, M3Tokens.R_LG, 14);

            LinearLayout top = new LinearLayout(ctx);
            top.setOrientation(LinearLayout.HORIZONTAL);
            top.setGravity(Gravity.CENTER_VERTICAL);

            LinearLayout texts = new LinearLayout(ctx);
            texts.setOrientation(LinearLayout.VERTICAL);
            texts.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            texts.addView(M3Components.text(ctx, title, M3Tokens.TYPE_BODY_LG, M3Tokens.ON_SURFACE, true));
            if (subtitle != null && !subtitle.isEmpty()) {
                TextView sub = M3Components.text(ctx, subtitle, M3Tokens.TYPE_BODY_MD, M3Tokens.ON_SURFACE_VARIANT, false);
                sub.setPadding(0, M3Tokens.dp(ctx, 2), 0, 0);
                texts.addView(sub);
            }
            top.addView(texts);

            valueBadge = M3Components.tabularText(ctx, formatter.format(this.value), M3Tokens.TYPE_LABEL_LG, M3Tokens.ON_SURFACE, true);
            valueBadge.setBackground(roundedShape(ctx, M3Tokens.SURFACE_CONTAINER_HIGHEST, M3Tokens.R_SM, 0, 0));
            valueBadge.setPadding(M3Tokens.dp(ctx, 12), M3Tokens.dp(ctx, 6), M3Tokens.dp(ctx, 12), M3Tokens.dp(ctx, 6));
            top.addView(valueBadge);
            root.addView(top);

            LinearLayout controls = new LinearLayout(ctx);
            controls.setOrientation(LinearLayout.HORIZONTAL);
            controls.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            clp.topMargin = M3Tokens.dp(ctx, 10);
            controls.setLayoutParams(clp);

            TextView minusBtn = stepperBtn(ctx, "−", "Decrease " + title, v -> nudge(-this.step));
            controls.addView(minusBtn);

            seekBar = new SeekBar(ctx);
            seekBar.setContentDescription(title);
            int stepsCount = Math.max(1, (max - min) / this.step);
            seekBar.setMax(stepsCount);
            seekBar.setProgress((this.value - min) / this.step);
            seekBar.setProgressTintList(ColorStateList.valueOf(M3Tokens.PRIMARY));
            seekBar.setThumbTintList(ColorStateList.valueOf(M3Tokens.PRIMARY));
            seekBar.setProgressBackgroundTintList(ColorStateList.valueOf(M3Tokens.SURFACE_CONTAINER_HIGHEST));
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            slp.leftMargin = M3Tokens.dp(ctx, 10);
            slp.rightMargin = M3Tokens.dp(ctx, 10);
            seekBar.setLayoutParams(slp);
            seekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override
                public void onProgressChanged(SeekBar sb, int progress, boolean fromUser) {
                    if (suppress) return;
                    int next = clamp(min + progress * SliderRow.this.step);
                    if (next != value) {
                        value = next;
                        valueBadge.setText(formatter.format(value));
                        if (fromUser && listener != null) listener.onValueChanged(value);
                    }
                }
                @Override public void onStartTrackingTouch(SeekBar sb) {}
                @Override public void onStopTrackingTouch(SeekBar sb) {
                    sb.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                }
            });
            controls.addView(seekBar);

            TextView plusBtn = stepperBtn(ctx, "+", "Increase " + title, v -> nudge(this.step));
            controls.addView(plusBtn);

            root.addView(controls);
        }

        public void setAccentColor(int color) {
            seekBar.setProgressTintList(ColorStateList.valueOf(color));
            seekBar.setThumbTintList(ColorStateList.valueOf(color));
        }

        private TextView stepperBtn(Context ctx, String sym, String desc, View.OnClickListener onClick) {
            TextView b = M3Components.text(ctx, sym, 20f, M3Tokens.ON_SURFACE, true);
            b.setGravity(Gravity.CENTER);
            b.setClickable(true);
            b.setFocusable(true);
            b.setContentDescription(desc);
            int size = M3Tokens.dp(ctx, 52);
            b.setLayoutParams(new LinearLayout.LayoutParams(size, size));
            b.setBackground(rippleSurface(ctx, M3Tokens.SURFACE_CONTAINER_HIGHEST, M3Tokens.RIPPLE_ON_DARK, M3Tokens.R_PILL, M3Tokens.OUTLINE_VARIANT, 1));
            b.setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                onClick.onClick(v);
            });
            return b;
        }

        private void nudge(int delta) {
            int next = clamp(value + delta);
            if (next != value) {
                setValue(next, true);
            }
        }

        private int clamp(int v) {
            return Math.max(min, Math.min(max, v));
        }

        public int getValue() { return value; }

        public void setValue(int v, boolean notify) {
            if (!notify && seekBar.isPressed()) return;   // Do not pull the thumb from under a finger.
            value = clamp(v);
            suppress = true;
            seekBar.setProgress((value - min) / step);
            suppress = false;
            valueBadge.setText(formatter.format(value));
            if (notify && listener != null) listener.onValueChanged(value);
        }
    }

    /** Floating Material 3 Snackbar with smooth slide+fade animation. */
    public static final class Snackbar {
        public final LinearLayout root;
        private final TextView msgView;
        private final TextView actionView;
        private final Context ctx;
        private final Handler handler = new Handler(Looper.getMainLooper());
        private final Runnable hideTask = this::hide;

        public Snackbar(Context ctx) {
            this.ctx = ctx;
            root = new LinearLayout(ctx);
            root.setOrientation(LinearLayout.HORIZONTAL);
            root.setGravity(Gravity.CENTER_VERTICAL);
            root.setBackground(roundedShape(ctx, M3Tokens.INVERSE_SURFACE, M3Tokens.R_MD, 0, 0));
            root.setElevation(M3Tokens.dp(ctx, 6));
            int px = M3Tokens.dp(ctx, 16);
            int py = M3Tokens.dp(ctx, 12);
            root.setPadding(px, py, px, py);
            root.setVisibility(View.GONE);

            msgView = M3Components.text(ctx, "", M3Tokens.TYPE_BODY_MD, M3Tokens.INVERSE_ON_SURFACE, false);
            msgView.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
            LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            mlp.rightMargin = M3Tokens.dp(ctx, 12);
            msgView.setLayoutParams(mlp);
            root.addView(msgView);

            actionView = M3Components.text(ctx, "", M3Tokens.TYPE_LABEL_LG, M3Tokens.INVERSE_PRIMARY, true);
            actionView.setClickable(true);
            actionView.setFocusable(true);
            actionView.setPadding(M3Tokens.dp(ctx, 8), M3Tokens.dp(ctx, 4), M3Tokens.dp(ctx, 8), M3Tokens.dp(ctx, 4));
            actionView.setVisibility(View.GONE);
            root.addView(actionView);
        }

        public void show(String message, String actionLabel, View.OnClickListener onAction) {
            handler.removeCallbacks(hideTask);
            msgView.setText(message);
            if (actionLabel != null && onAction != null) {
                actionView.setText(actionLabel);
                actionView.setVisibility(View.VISIBLE);
                actionView.setOnClickListener(v -> {
                    hide();
                    onAction.onClick(v);
                });
            } else {
                actionView.setVisibility(View.GONE);
            }
            root.setVisibility(View.VISIBLE);
            if (message != null && !message.isEmpty()) msgView.announceForAccessibility(message);
            if (M3Tokens.animationsEnabled(ctx)) {
                root.setAlpha(0f);
                root.setTranslationY(M3Tokens.dp(ctx, 16));
                root.animate()
                        .alpha(1f)
                        .translationY(0f)
                        .setDuration(M3Tokens.DUR_MEDIUM)
                        .setInterpolator(M3Tokens.emphasizedDecelerate())
                        .start();
            } else {
                root.setAlpha(1f);
                root.setTranslationY(0f);
            }
            boolean a11y = false;
            AccessibilityManager manager = (AccessibilityManager) ctx.getSystemService(Context.ACCESSIBILITY_SERVICE);
            if (manager != null) a11y = manager.isEnabled();
            handler.postDelayed(hideTask, a11y ? 8000 : 3800);
        }

        public void hide() {
            handler.removeCallbacks(hideTask);
            if (root.getVisibility() != View.VISIBLE) return;
            if (M3Tokens.animationsEnabled(ctx)) {
                root.animate()
                        .alpha(0f)
                        .translationY(M3Tokens.dp(ctx, 12))
                        .setDuration(M3Tokens.DUR_SHORT)
                        .withEndAction(() -> root.setVisibility(View.GONE))
                        .start();
            } else {
                root.setVisibility(View.GONE);
            }
        }
    }

    /** Smoothly cross-fades + shifts a newly shown destination panel (Material Fade-Through). */
    public static void animateFadeThrough(Context ctx, View target) {
        if (!M3Tokens.animationsEnabled(ctx)) {
            target.setAlpha(1f);
            target.setTranslationY(0f);
            return;
        }
        target.animate().cancel();
        target.setAlpha(0f);
        target.setTranslationY(M3Tokens.dp(ctx, 10));
        target.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(M3Tokens.DUR_MEDIUM)
                .setInterpolator(M3Tokens.emphasizedDecelerate())
                .start();
    }

    public static void addGap(Context ctx, LinearLayout parent, int dpSize) {
        View v = new View(ctx);
        int s = M3Tokens.dp(ctx, dpSize);
        if (parent.getOrientation() == LinearLayout.HORIZONTAL) {
            v.setLayoutParams(new LinearLayout.LayoutParams(s, 1));
        } else {
            v.setLayoutParams(new LinearLayout.LayoutParams(1, s));
        }
        parent.addView(v);
    }

    public static LinearLayout.LayoutParams weightParams(float weight, int marginStartDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, weight);
        lp.leftMargin = marginStartDp;
        return lp;
    }
}
