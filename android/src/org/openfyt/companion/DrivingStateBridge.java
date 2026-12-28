package org.openfyt.companion;

import java.util.Locale;

/**
 * Pure-JVM automatic driving-state bridge for OpenFYT 0xF1 06.
 *
 * Combines FYT com.syu.ms CAN/main module signals with an opt-in Android GPS speed fallback
 * so non-AAOS FYT head units can keep the MCU's 5-second vehicle-state lease fresh.
 */
public final class DrivingStateBridge {
    public static final int FLAG_NIGHT = 1;
    public static final int FLAG_REVERSE = 2;
    public static final int FLAG_HANDBRAKE = 4;
    public static final int FLAG_DOOR_DRIVER = 8;
    public static final int FLAG_MOVING = 16;

    public static final long SOURCE_STALE_MS = 5000L;
    public static final long SEND_INTERVAL_MS = 2000L;

    public boolean enabled;
    public boolean gpsFallbackEnabled;
    public int movingThresholdKmh = 3;

    // FYT CAN / main module inputs
    private int fytSpeedKmh = -1;
    private long fytSpeedAt;
    private boolean fytReverse;
    private boolean fytNight;
    private boolean fytHandbrake;
    private boolean fytDoorDriver;
    private int fytIllumPct;
    private long fytFlagsAt;

    // Opt-in GPS fallback input
    private int gpsSpeedKmh = -1;
    private long gpsSpeedAt;

    // Last emitted F1 06 state
    private int lastFlags = -1;
    private int lastSpeed = -1;
    private int lastIllum = -1;
    private long lastSentAt;
    private String lastSource = "Off";
    /** The last known speed was a moving one. Only a fresh speed or turning the bridge off clears it. */
    private boolean heldMoving;

    public void setEnabled(boolean on) {
        if (enabled != on) {
            enabled = on;
            lastSentAt = 0;
            lastFlags = -1;
            if (!on) {
                lastSource = "Off";
                heldMoving = false;
                fytSpeedKmh = gpsSpeedKmh = -1;
            }
        }
    }

    public void setGpsFallbackEnabled(boolean on) {
        gpsFallbackEnabled = on;
        if (!on) {
            gpsSpeedKmh = -1;
            gpsSpeedAt = 0;
        }
    }

    public void setMovingThresholdKmh(int kmh) {
        movingThresholdKmh = Math.max(1, Math.min(30, kmh));
    }

    /** Record speed from FYT com.syu.ms CAN module (km/h). */
    public void onFytSpeed(int kmh, long nowMs) {
        fytSpeedKmh = Math.max(0, Math.min(255, kmh));
        fytSpeedAt = nowMs;
    }

    /** Record discrete vehicle flags from FYT com.syu.ms main/CAN modules. */
    public void onFytSignals(Boolean reverse, Boolean night, Boolean handbrake, Boolean doorDriver,
                             Integer illumPct, long nowMs) {
        if (reverse != null) fytReverse = reverse;
        if (night != null) fytNight = night;
        if (handbrake != null) fytHandbrake = handbrake;
        if (doorDriver != null) fytDoorDriver = doorDriver;
        if (illumPct != null) fytIllumPct = Math.max(0, Math.min(100, illumPct));
        fytFlagsAt = nowMs;
    }

    /**
     * Parse raw FYT CAN module (module 7) callback signals.
     * Standard FYT CAN update codes: 1000 = door/status bitmask, 1001 = speed (km/h),
     * 1002 = reverse/gear, 1003 = illumination/headlights.
     */
    public void onFytCanModule(int code, int[] ints, long nowMs) {
        if (ints == null || ints.length == 0) return;
        if (code == 1001) {
            onFytSpeed(ints[0], nowMs);
        } else if (code == 1000) {
            // Bit 0 is driver door on common Raise/Hiworld FYT CAN modules.
            onFytSignals(null, null, null, (ints[0] & 1) != 0, null, nowMs);
        } else if (code == 1002) {
            onFytSignals(ints[0] != 0, null, null, null, null, nowMs);
        } else if (code == 1003) {
            boolean night = ints[0] != 0;
            int illum = ints.length > 1 ? ints[1] : (night ? 50 : 0);
            onFytSignals(null, night, null, null, illum, nowMs);
        }
    }

    /** Record opt-in Android GPS speed in meters per second. */
    public void onGpsSpeedMps(float speedMps, long nowMs) {
        if (!gpsFallbackEnabled || Float.isNaN(speedMps) || speedMps < 0f) return;
        int kmh = Math.round(speedMps * 3.6f);
        gpsSpeedKmh = Math.max(0, Math.min(255, kmh));
        gpsSpeedAt = nowMs;
    }

    public boolean hasFreshFytSpeed(long nowMs) {
        return fytSpeedKmh >= 0 && fytSpeedAt > 0 && nowMs - fytSpeedAt <= SOURCE_STALE_MS;
    }

    public boolean hasFreshGpsSpeed(long nowMs) {
        return gpsFallbackEnabled && gpsSpeedKmh >= 0 && gpsSpeedAt > 0 && nowMs - gpsSpeedAt <= SOURCE_STALE_MS;
    }

    public boolean hasFreshFytFlags(long nowMs) {
        return fytFlagsAt > 0 && nowMs - fytFlagsAt <= SOURCE_STALE_MS;
    }

    /**
     * Evaluate current inputs and return an encoded 0xF1 06 frame if an update should be sent,
     * or null if disabled, the speed is unknown, or the keepalive interval has not elapsed.
     *
     * The MCU takes speed 0 without the moving flag as "stopped", and so it does after 5 s without a report.
     * So "stopped" is only sent with a fresh speed, and a car last seen moving stays moving until then.
     */
    public byte[] tick(long nowMs) {
        if (!enabled) {
            lastSource = "Off";
            return null;
        }
        boolean fytSpd = hasFreshFytSpeed(nowMs);
        boolean gpsSpd = !fytSpd && hasFreshGpsSpeed(nowMs);
        boolean fytFlg = hasFreshFytFlags(nowMs);
        boolean known = fytSpd || gpsSpd;
        if (!known && !heldMoving) {
            lastSource = "Waiting for speed from FYT CAN" + (gpsFallbackEnabled ? " or GPS" : "");
            return null;
        }
        int speed = fytSpd ? fytSpeedKmh : (gpsSpd ? gpsSpeedKmh : 0);
        boolean moving = known ? speed >= movingThresholdKmh : heldMoving;
        heldMoving = moving;
        int flags = 0;
        int illum = 0;
        if (fytFlg) {
            if (fytNight) flags |= FLAG_NIGHT;
            if (fytReverse) flags |= FLAG_REVERSE;
            if (fytHandbrake) flags |= FLAG_HANDBRAKE;
            if (fytDoorDriver) flags |= FLAG_DOOR_DRIVER;
            illum = fytIllumPct;
        }
        if (moving) flags |= FLAG_MOVING;

        if (fytSpd) lastSource = "FYT CAN";
        else if (gpsSpd) lastSource = "GPS fallback";
        else lastSource = "Speed lost";

        boolean changed = (flags != lastFlags || speed != lastSpeed || illum != lastIllum);
        if (!changed && lastSentAt > 0 && nowMs - lastSentAt < SEND_INTERVAL_MS) {
            return null;
        }
        lastFlags = flags;
        lastSpeed = speed;
        lastIllum = illum;
        lastSentAt = nowMs;
        return OpenFytProtocol.cmdVehicleState(flags, speed, illum);
    }

    public String statusSummary(long nowMs) {
        if (!enabled) return "Auto bridge: OFF (manual/bench only)";
        boolean fytSpd = hasFreshFytSpeed(nowMs);
        boolean gpsSpd = !fytSpd && hasFreshGpsSpeed(nowMs);
        if (!fytSpd && !gpsSpd) {
            return heldMoving ? "Auto bridge: speed lost, still reported as MOVING until a new speed arrives. Turn the bridge off to clear it."
                    : "Auto bridge: ON · " + lastSource;
        }
        int speed = fytSpd ? fytSpeedKmh : gpsSpeedKmh;
        boolean moving = speed >= movingThresholdKmh;
        return String.format(Locale.US, "Auto bridge: %s · %d km/h (%s, thresh %d)",
                lastSource, speed, moving ? "MOVING" : "PARKED", movingThresholdKmh);
    }
}
