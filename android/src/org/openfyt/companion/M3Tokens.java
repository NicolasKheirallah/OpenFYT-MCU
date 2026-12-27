package org.openfyt.companion;

import android.content.Context;
import android.graphics.Color;
import android.provider.Settings;
import android.view.animation.Interpolator;
import android.view.animation.PathInterpolator;

/**
 * Material 3 Dark Color System, Type Scale, Spacing, Shape, and Motion tokens.
 * Uses Google Blue (#1A73E8 -> #A8C7FA dark role) with cool neutral slate tonal surfaces
 * and semantic Google Emerald / Amber / Red for hardware status chips.
 */
public final class M3Tokens {
    private M3Tokens() {}

    // --- Google Material 3 Dark Neutral Slate Surface Hierarchy ---
    public static int SURFACE                  = 0xFF111318;
    public static int SURFACE_CONTAINER_LOWEST = 0xFF0C0E13;
    public static int SURFACE_CONTAINER_LOW    = 0xFF191C22;
    public static int SURFACE_CONTAINER        = 0xFF1E2229;
    public static int SURFACE_CONTAINER_HIGH   = 0xFF282C34;
    public static int SURFACE_CONTAINER_HIGHEST= 0xFF333842;

    // --- Google Blue Primary Tonal Roles ---
    public static int PRIMARY                  = 0xFFA8C7FA;
    public static int ON_PRIMARY               = 0xFF062E6F;
    public static int PRIMARY_CONTAINER        = 0xFF0842A0;
    public static int ON_PRIMARY_CONTAINER     = 0xFFD3E3FD;

    // --- Secondary (Google Cool Slate Blue tonal roles) ---
    public static int SECONDARY                = 0xFFC2C7D6;
    public static int ON_SECONDARY             = 0xFF283141;
    public static int SECONDARY_CONTAINER      = 0xFF3A4458;
    public static int ON_SECONDARY_CONTAINER   = 0xFFDEE3F4;

    // --- Tertiary (Google Teal / Cyan for active cooling & USB-UART telemetry) ---
    public static int TERTIARY                 = 0xFF7FCFFF;
    public static int ON_TERTIARY              = 0xFF003355;
    public static int TERTIARY_CONTAINER       = 0xFF004A77;
    public static int ON_TERTIARY_CONTAINER    = 0xFFC2E7FF;

    // --- Semantic Success (Google Green for Ready / Pass / RUN chips) ---
    public static int SUCCESS                  = 0xFF81C995;
    public static int SUCCESS_CONTAINER        = 0xFF0F3D22;
    public static int ON_SUCCESS_CONTAINER     = 0xFFC4EED0;

    // --- Semantic Warning (Google Yellow / Amber for daylight legibility) ---
    public static int WARNING                  = 0xFFFDD663;
    public static int WARNING_CONTAINER        = 0xFF423108;
    public static int ON_WARNING_CONTAINER     = 0xFFFFEBA8;

    // --- Semantic Error / Destructive (Google Red) ---
    public static int ERROR                    = 0xFFF2B8B5;
    public static int ON_ERROR                 = 0xFF601410;
    public static int ERROR_CONTAINER          = 0xFF8C1D18;
    public static int ON_ERROR_CONTAINER       = 0xFFF9DEDC;

    // --- On-surface & Outline ---
    public static int ON_SURFACE               = 0xFFE3E5EC;
    public static int ON_SURFACE_VARIANT       = 0xFFC4C7D0;
    public static int OUTLINE                  = 0xFF8E9199;
    public static int OUTLINE_VARIANT          = 0xFF44474F;

    // --- Channel accent tints for RGB hardware controls ---
    public static int CHANNEL_RED              = 0xFFF28B82;
    public static int CHANNEL_GREEN            = 0xFF81C995;
    public static int CHANNEL_BLUE             = 0xFF8AB4F8;

    // --- Inverse (Snackbar) ---
    public static int INVERSE_SURFACE          = 0xFFE3E5EC;
    public static int INVERSE_ON_SURFACE       = 0xFF2E3138;
    public static int INVERSE_PRIMARY          = 0xFF1A73E8;

    // --- State overlays & M3 Disabled roles (onSurface 12% / 38%) ---
    public static int DISABLED_CONTAINER       = 0x1FE3E5EC;
    public static int DISABLED_CONTENT         = 0x61E3E5EC;
    public static int RIPPLE_ON_DARK           = 0x26E3E5EC;
    public static int RIPPLE_ON_PRIMARY        = 0x28062E6F;
    public static int SCRIM                    = 0x99000000;

    /** Picks the night or day palette. Call before any view is built. */
    static void apply(boolean night) {
        SURFACE = night ? 0xFF111318 : 0xFFF9F9FF;
        SURFACE_CONTAINER_LOWEST = night ? 0xFF0C0E13 : 0xFFFFFFFF;
        SURFACE_CONTAINER_LOW = night ? 0xFF191C22 : 0xFFF3F3FA;
        SURFACE_CONTAINER = night ? 0xFF1E2229 : 0xFFEDEDF4;
        SURFACE_CONTAINER_HIGH = night ? 0xFF282C34 : 0xFFE7E8EE;
        SURFACE_CONTAINER_HIGHEST = night ? 0xFF333842 : 0xFFE2E2E9;
        PRIMARY = night ? 0xFFA8C7FA : 0xFF0B57D0;
        ON_PRIMARY = night ? 0xFF062E6F : 0xFFFFFFFF;
        PRIMARY_CONTAINER = night ? 0xFF0842A0 : 0xFFD3E3FD;
        ON_PRIMARY_CONTAINER = night ? 0xFFD3E3FD : 0xFF041E49;
        SECONDARY = night ? 0xFFC2C7D6 : 0xFF545F70;
        ON_SECONDARY = night ? 0xFF283141 : 0xFFFFFFFF;
        SECONDARY_CONTAINER = night ? 0xFF3A4458 : 0xFFD8E3F8;
        ON_SECONDARY_CONTAINER = night ? 0xFFDEE3F4 : 0xFF111C2B;
        TERTIARY = night ? 0xFF7FCFFF : 0xFF00639B;
        ON_TERTIARY = night ? 0xFF003355 : 0xFFFFFFFF;
        TERTIARY_CONTAINER = night ? 0xFF004A77 : 0xFFCEE5FF;
        ON_TERTIARY_CONTAINER = night ? 0xFFC2E7FF : 0xFF001D33;
        SUCCESS = night ? 0xFF81C995 : 0xFF146C2E;
        SUCCESS_CONTAINER = night ? 0xFF0F3D22 : 0xFFC4EED0;
        ON_SUCCESS_CONTAINER = night ? 0xFFC4EED0 : 0xFF072711;
        WARNING = night ? 0xFFFDD663 : 0xFF7A5900;
        WARNING_CONTAINER = night ? 0xFF423108 : 0xFFFFDF99;
        ON_WARNING_CONTAINER = night ? 0xFFFFEBA8 : 0xFF261900;
        ERROR = night ? 0xFFF2B8B5 : 0xFFB3261E;
        ON_ERROR = night ? 0xFF601410 : 0xFFFFFFFF;
        ERROR_CONTAINER = night ? 0xFF8C1D18 : 0xFFF9DEDC;
        ON_ERROR_CONTAINER = night ? 0xFFF9DEDC : 0xFF410E0B;
        ON_SURFACE = night ? 0xFFE3E5EC : 0xFF191C20;
        ON_SURFACE_VARIANT = night ? 0xFFC4C7D0 : 0xFF44474F;
        OUTLINE = night ? 0xFF8E9199 : 0xFF74777F;
        OUTLINE_VARIANT = night ? 0xFF44474F : 0xFFC4C7D0;
        CHANNEL_RED = night ? 0xFFF28B82 : 0xFFC5221F;
        CHANNEL_GREEN = night ? 0xFF81C995 : 0xFF137333;
        CHANNEL_BLUE = night ? 0xFF8AB4F8 : 0xFF1967D2;
        INVERSE_SURFACE = night ? 0xFFE3E5EC : 0xFF2E3138;
        INVERSE_ON_SURFACE = night ? 0xFF2E3138 : 0xFFF0F0F7;
        INVERSE_PRIMARY = night ? 0xFF1A73E8 : 0xFFA8C7FA;
        DISABLED_CONTAINER = night ? 0x1FE3E5EC : 0x1F191C20;
        DISABLED_CONTENT = night ? 0x61E3E5EC : 0x61191C20;
        RIPPLE_ON_DARK = night ? 0x26E3E5EC : 0x26191C20;
        RIPPLE_ON_PRIMARY = night ? 0x28062E6F : 0x28FFFFFF;
        SCRIM = night ? 0x99000000 : 0x99000000;
    }

    // --- Spacing scale (dp) ---
    public static final int SP_4  = 4;
    public static final int SP_8  = 8;
    public static final int SP_12 = 12;
    public static final int SP_16 = 16;
    public static final int SP_20 = 20;
    public static final int SP_24 = 24;
    public static final int SP_32 = 32;

    // --- Shape radii (dp) ---
    public static final int R_SM   = 8;
    public static final int R_MD   = 12;
    public static final int R_LG   = 16;
    public static final int R_XL   = 24;
    public static final int R_PILL = 999;

    // --- Typography sizes (sp, tuned for arm's-length AAOS legibility) ---
    public static final float TYPE_DISPLAY_SM  = 28f;
    public static final float TYPE_HEADLINE_MD = 22f;
    public static final float TYPE_TITLE_LG    = 18f;
    public static final float TYPE_TITLE_MD    = 15.5f;
    public static final float TYPE_TITLE_SM    = 14f;
    public static final float TYPE_BODY_LG     = 15f;
    public static final float TYPE_BODY_MD     = 13.5f;
    public static final float TYPE_LABEL_LG    = 13.5f;
    public static final float TYPE_LABEL_MD    = 12.5f;
    public static final float TYPE_LABEL_SM    = 11.5f;

    // --- Motion tokens (Material 3 Emphasized easing) ---
    public static final int DUR_SHORT  = 160;
    public static final int DUR_MEDIUM = 260;
    public static final int DUR_LONG   = 360;

    public static Interpolator emphasizedDecelerate() {
        return new PathInterpolator(0.05f, 0.7f, 0.1f, 1.0f);
    }

    public static Interpolator standardEasing() {
        return new PathInterpolator(0.2f, 0.0f, 0.0f, 1.0f);
    }

    public static boolean animationsEnabled(Context ctx) {
        try {
            float scale = Settings.Global.getFloat(
                    ctx.getContentResolver(), Settings.Global.ANIMATOR_DURATION_SCALE, 1f);
            return scale > 0f;
        } catch (Exception ignored) {
            return true;
        }
    }

    public static int dp(Context ctx, int value) {
        return Math.round(value * ctx.getResources().getDisplayMetrics().density);
    }

    public static int withAlpha(int color, int alpha) {
        return Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color));
    }
}
