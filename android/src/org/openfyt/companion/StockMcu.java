package org.openfyt.companion;

import java.util.Arrays;
import java.util.Locale;

/**
 * Pure-JVM codec and state model for stock FYT MCU commands (steering/panel key learning,
 * IR transmitter, clock sync, lighting schedule, and 0A/0C/7E/7F/42-43 stock options).
 */
public final class StockMcu {
    public static final int STEER_KEYS = 18;
    public static final int PANEL_ROWS = 2;
    public static final int PANEL_KEYS = 14;
    public static final int PANEL_TABLE_BYTES = PANEL_ROWS * PANEL_KEYS * 2;
    public static final long FULL_STATE_COOLDOWN_MS = 10_000L;
    public static final long FULL_STATE_TIMEOUT_MS = 1_500L;
    public static final long REPLY_TIMEOUT_MS = 1_500L;
    private static final long[] READY_GATE_RETRY_MS = {250L, 750L, 1_750L, 3_750L, 7_750L};

    /** Key mode reported by a full-state list only as "not listed": stock stores a mode >= 7, exact value unreported. */
    public static final int MODE_UNLISTED = -1;

    public static final String[] KEY_MODE_NAMES = {
        "0 · Short press",
        "1 · Repeat",
        "2 · Long (2 s)",
        "3 · Long (5 s)",
        "4 · Long (10 s)",
        "5 · Long (20 s)",
        "6 · Long (6 s)"
    };

    /** Full label for any mode byte 0..255 without indexing {@link #KEY_MODE_NAMES} out of range. */
    public static String keyModeName(int mode) {
        if (mode >= 0 && mode < KEY_MODE_NAMES.length) return KEY_MODE_NAMES[mode];
        if (mode == MODE_UNLISTED) return "Mode 7+ (unlisted)";
        return "Mode " + mode + " (unlisted)";
    }

    /** Short label for compact key-mode lists. */
    public static String keyModeShort(int mode) {
        if (mode == MODE_UNLISTED) return "7+ (unlisted)";
        if (mode >= 0 && mode < KEY_MODE_NAMES.length) return String.valueOf(mode);
        return mode + " (unlisted)";
    }

    private StockMcu() {}

    // --- Stock MCU encoders ---

    public static byte[] cmdFullState() {
        return OpenFytProtocol.frame(new byte[]{1, 0, 0});
    }

    public static byte[] cmdSteerOption(boolean on) {
        return OpenFytProtocol.frame(new byte[]{1, 0x10, (byte) (on ? 0x51 : 0x50)});
    }

    /** mode: 1 = start learning, 0 = stop learning, 2 = clear learned steering keys. */
    public static byte[] cmdSteerLearn(int mode) {
        if (mode < 0 || mode > 2) throw new IllegalArgumentException("Invalid steering learn mode");
        return OpenFytProtocol.frame(new byte[]{1, 0x10, (byte) mode});
    }

    public static byte[] cmdSteerStore(int key) {
        if (key < 0 || key >= STEER_KEYS) throw new IllegalArgumentException("Key out of range: " + key);
        return OpenFytProtocol.frame(new byte[]{0x35, (byte) key});
    }

    /**
     * Stock 0x32 accepts any mode byte 0..255 for keys 1..17. Key 0 is forced to mode 2 by the
     * MCU whatever byte is sent; {@link #effectiveSteerMode(int, int)} returns the stored value.
     */
    public static byte[] cmdSteerKeyMode(int key, int mode) {
        if (key < 0 || key >= STEER_KEYS) throw new IllegalArgumentException("Key out of range: " + key);
        if (mode < 0 || mode > 255) throw new IllegalArgumentException("Mode out of range: " + mode);
        return OpenFytProtocol.frame(new byte[]{0x32, (byte) key, (byte) mode});
    }

    /** The mode stock stores for a 0x32 key/mode request: key 0 is always mode 2. */
    public static int effectiveSteerMode(int key, int requested) {
        if (key < 0 || key >= STEER_KEYS) throw new IllegalArgumentException("Key out of range: " + key);
        if (requested < 0 || requested > 255) throw new IllegalArgumentException("Mode out of range: " + requested);
        return key == 0 ? 2 : requested;
    }

    /**
     * Stock sends several 0x32 pairs in one frame: 32 k m k m ... (each key 0..17, mode 0..255).
     * On stock an odd trailing key reads the following RX byte as its mode; this encoder rejects
     * an odd trailing pair so the client never relies on stale bytes.
     */
    public static byte[] cmdSteerKeyModePairs(int... keyModePairs) {
        if (keyModePairs == null || keyModePairs.length == 0 || (keyModePairs.length & 1) != 0) {
            throw new IllegalArgumentException("Expected key/mode pairs");
        }
        byte[] p = new byte[1 + keyModePairs.length];
        p[0] = 0x32;
        for (int i = 0; i < keyModePairs.length; i += 2) {
            int key = keyModePairs[i], mode = keyModePairs[i + 1];
            if (key < 0 || key >= STEER_KEYS) throw new IllegalArgumentException("Key out of range: " + key);
            if (mode < 0 || mode > 255) throw new IllegalArgumentException("Mode out of range: " + mode);
            p[1 + i] = (byte) key;
            p[2 + i] = (byte) mode;
        }
        return OpenFytProtocol.frame(p);
    }

    /** action: 1 = start learning, 2 = stop learning, 3 = clear all, 4 = query list. */
    public static byte[] cmdPanelLearn(int action) {
        if (action < 1 || action > 4) throw new IllegalArgumentException("Invalid panel action: " + action);
        return OpenFytProtocol.frame(new byte[]{(byte) 0xC1, (byte) action});
    }

    public static byte[] cmdPanelKeyId(int keyId) {
        return OpenFytProtocol.frame(new byte[]{(byte) 0xC2, (byte) (keyId & 0xFF)});
    }

    public static byte[] cmdPanelTableRead() {
        return OpenFytProtocol.frame(new byte[]{(byte) 0xC5});
    }

    public static byte[] cmdPanelTableWrite(byte[] table) {
        if (table == null || table.length == 0 || table.length > PANEL_TABLE_BYTES) {
            throw new IllegalArgumentException("Panel table length must be 1..56");
        }
        byte[] p = new byte[1 + table.length];
        p[0] = (byte) 0xC6;
        System.arraycopy(table, 0, p, 1, table.length);
        return OpenFytProtocol.frame(p);
    }

    /** The MCU ignores 11..15. */
    public static boolean irCodeUsed(int code) {
        return code >= 0 && code <= 10 || code >= 16 && code <= 23;
    }

    public static byte[] cmdIrCode(int code) {
        if (!irCodeUsed(code)) throw new IllegalArgumentException("The MCU has no IR code " + code);
        return OpenFytProtocol.frame(new byte[]{1, 9, (byte) code});
    }

    public static byte[] cmdIrFixed(boolean second) {
        return OpenFytProtocol.frame(new byte[]{1, 0, (byte) (second ? 0x77 : 0x76)});
    }

    public static byte[] cmdIrTouch(int x, int y) {
        if (x < 0 || x > 800 || y < 0 || y > 480 || (x <= 100 && y <= 100)) {
            throw new IllegalArgumentException("IR touch out of range (x:0..800, y:0..480, one >100)");
        }
        return OpenFytProtocol.frame(new byte[]{
                (byte) 0xE6,
                (byte) ((x >> 8) & 0xFF), (byte) (x & 0xFF),
                (byte) ((y >> 8) & 0xFF), (byte) (y & 0xFF)
        });
    }

    /**
     * Client-validated clock command. The checks are only for this UI: stock 0x0D accepts any six
     * bytes without range validation, ignores extra bytes and reuses stale RX bytes when short.
     * Use {@link #cmdClockRaw(byte[])} for a raw six-byte payload.
     */
    public static byte[] cmdClockSet(int year2d, int month, int day, int hour, int minute, int second) {
        if (year2d < 0 || year2d > 99 || month < 1 || month > 12 || day < 1 || day > 31
                || hour < 0 || hour > 23 || minute < 0 || minute > 59 || second < 0 || second > 59) {
            throw new IllegalArgumentException("Invalid clock fields");
        }
        return OpenFytProtocol.frame(new byte[]{
                0x0D, (byte) year2d, (byte) month, (byte) day, (byte) hour, (byte) minute, (byte) second
        });
    }

    /** Raw 0x0D clock payload: six bytes sent unchecked (year2d, month, day, hour, minute, second). */
    public static byte[] cmdClockRaw(byte[] six) {
        if (six == null || six.length != 6) throw new IllegalArgumentException("Clock payload must be 6 bytes");
        byte[] p = new byte[7];
        p[0] = 0x0D;
        System.arraycopy(six, 0, p, 1, 6);
        return OpenFytProtocol.frame(p);
    }

    /** index: 0=startH (06 23), 1=startM (06 24), 2=endH (06 25), 3=endM (06 26). */
    public static byte[] cmdNightWindowPart(int index, int value) {
        if (index < 0 || index > 3) throw new IllegalArgumentException("Invalid window index");
        int max = (index == 0 || index == 2) ? 23 : 59;
        if (value < 0 || value > max) throw new IllegalArgumentException("Window value out of range");
        return OpenFytProtocol.frame(new byte[]{0x06, (byte) (0x23 + index), (byte) value});
    }

    /**
     * 0x97 turns the time-of-day panel schedule on; 0x96 turns it off. Stock persists the mode
     * in settings key 0 bit 5, so 97 survives an MCU reset and only 96 (or a settings reset) ends it.
     */
    public static byte[] cmdPanelSchedule(boolean on) {
        return OpenFytProtocol.frame(new byte[]{1, 0, (byte) (on ? 0x97 : 0x96)});
    }

    public static byte[] cmdPanelLight(boolean on) {
        return OpenFytProtocol.frame(new byte[]{1, 0, (byte) (on ? 0xC7 : 0xC6)});
    }

    public static byte[] cmdCamera(boolean on) {
        return OpenFytProtocol.frame(new byte[]{1, 0, (byte) (on ? 0xC5 : 0xC4)});
    }

    public static byte[] cmdHandbrakeReport(boolean on) {
        return OpenFytProtocol.frame(new byte[]{1, 0, (byte) (on ? 0x43 : 0x42)});
    }

    /**
     * Bench-only stock command 01 AA 63: clears the ready gate (0x20000C7E), so gated 01 00,
     * 01 10 and 01 09 commands are ignored until 01 00 00 reopens it. Ungated 0x32/C1 paths
     * are still active in stock and are therefore labeled separately in the UI.
     */
    public static byte[] cmdReadyGateClear() {
        return OpenFytProtocol.frame(new byte[]{1, (byte) 0xAA, 0x63});
    }

    /**
     * Bench-only stock command 01 AA 90: clears the ready gate, resets chunk-A/B settings to
     * defaults in working RAM, marks them for save and drives PA13 with a long mute timer.
     * It does not reload settings from flash or EEPROM. Follow with 01 00 00 and re-read the
     * full state before sending gated commands.
     */
    public static byte[] cmdStateReset() {
        return OpenFytProtocol.frame(new byte[]{1, (byte) 0xAA, (byte) 0x90});
    }

    public static byte[] cmdOptionMask(int mask) {
        return OpenFytProtocol.frame(new byte[]{0x0A, (byte) (mask & 0xFF), 0, 0});
    }

    public static byte[] cmdOptionBit(int bit, boolean on) {
        if (bit < 0 || bit > 15) throw new IllegalArgumentException("Option bit out of range: " + bit);
        return OpenFytProtocol.frame(new byte[]{0x0C, (byte) bit, (byte) (on ? 1 : 0)});
    }

    public static byte[] cmdShutdownDelay(int seconds) {
        if (seconds < 0 || seconds > 65535) throw new IllegalArgumentException("Shutdown delay out of range");
        return OpenFytProtocol.frame(new byte[]{0x7E, 0, (byte) ((seconds >> 8) & 0xFF), (byte) (seconds & 0xFF)});
    }

    public static byte[] cmdSuspendDelay(int minutes) {
        if (minutes < 0 || minutes > 65535) throw new IllegalArgumentException("Suspend delay out of range");
        return OpenFytProtocol.frame(new byte[]{0x7F, (byte) ((minutes >> 8) & 0xFF), (byte) (minutes & 0xFF)});
    }

    /**
     * Guards stock 7E/7F writes against active F6 RAP/suspend deadlines and the non-STOCK
     * 0x7F cap of 30 minutes. Stock accepts a 16-bit minute value: with ignition on it stores
     * the delay for the next ignition-off; with ignition off and high byte zero it suspends in
     * about 1.5 s without storing; with ignition off and high byte nonzero it still stores the
     * delay for the next ignition-off.
     */
    public static boolean powerDelayAllowed(int opcode, int value, int profile, int timerFlags) {
        if (value < 0 || value > 65535) return false;
        if ((timerFlags & 7) != 0) return false;      // F6 0C: bit 0 RAP, bit 1 asked (incl. PWR_SUSPEND), bit 2 asleep
        return opcode != 0x7F || value <= 30 || profile == 0;
    }

    public interface Sender {
        boolean send(byte[] frame);
    }

    /** Queue frames in order and stop on the first admission failure. Returns the failed index, or -1. */
    public static int queueBatch(byte[][] frames, Sender sender) {
        if (frames == null || sender == null) return 0;
        for (int i = 0; i < frames.length; i++) {
            if (!sender.send(frames[i])) return i;
        }
        return -1;
    }

    public static int readyGateRetryCount() { return READY_GATE_RETRY_MS.length; }

    public static long readyGateRetryDelayMs(int index) {
        if (index < 0 || index >= READY_GATE_RETRY_MS.length) {
            throw new IndexOutOfBoundsException("Ready-gate retry index: " + index);
        }
        return READY_GATE_RETRY_MS[index];
    }

    // --- Decoded state from stock MCU replies ---

    /** What the MCU reported. Values that it has not reported yet hold a default and do not count as known. */
    public static final class State {
        private static final int ALL_BITS = 0xFFFF, ALL_KEYS = (1 << STEER_KEYS) - 1;

        public enum GateState { UNKNOWN, OPEN, RECOVERY }

        public int optionMask;
        public int optionBits;        // 16 bits from 0x0C
        public int shutdownDelaySec;  // from 7E 02 hi lo
        public boolean handbrakeReport;
        public boolean panelSchedule;
        public boolean panelLit;
        public boolean panelLitKnown;
        public boolean steerOption;
        public boolean steerOptionKnown;             // A full read does not report it
        public final int[] window = new int[4];
        public final int[] keyModes = new int[STEER_KEYS];
        public final int[] panelTable = new int[PANEL_TABLE_BYTES];
        public boolean hasPanelTable;
        public int lastStoredKey;
        public int lastStoredLevel;
        public int indicator;                       // Last 01 00 17 n: 0 none, 1 PF6/left, 3 PF7/right, 5 both/hazard
        public boolean indicatorKnown;
        public String lastClock;
        public String lastEvent;

        private boolean maskKnown, delayKnown, handbrakeKnown, scheduleKnown;
        private int bitsKnown, windowKnown, modesKnown;
        private boolean fullModesPending;
        private boolean fullReadAnnounceSeen, deferredModeList, deferredModeEmpty;
        private int deferredModeKey, deferredModeValue;
        private long fullReadRequestedAt = -1, lastFullReadAt = -1;
        private int keyModeEchoKey = -1, keyModeEchoValue = -1;
        private long keyModeEchoUntil = -1;
        private int storing = -1;                    // Key of a store request without an answer
        private long storingUntil = -1;
        private boolean stopping;                    // Panel learning was asked to stop
        private long stoppingUntil = -1;
        private GateState gateState = GateState.UNKNOWN;

        public State() { reset(); }

        /** Forgets everything when the link or MCU restarted, or an AA reset starts. */
        public void reset() {
            maskKnown = delayKnown = handbrakeKnown = scheduleKnown = false;
            bitsKnown = windowKnown = modesKnown = 0;
            clearFullRead();
            lastFullReadAt = -1;
            optionMask = 0x40;
            optionBits = shutdownDelaySec = 0;
            handbrakeReport = panelSchedule = panelLit = panelLitKnown = steerOption = steerOptionKnown = false;
            int[] night = {19, 0, 7, 0};             // Firmware default
            System.arraycopy(night, 0, window, 0, night.length);
            Arrays.fill(keyModes, 0);
            Arrays.fill(panelTable, 0xFF);
            hasPanelTable = false;
            lastStoredKey = lastStoredLevel = storing = -1;
            storingUntil = -1;
            stopping = false;
            stoppingUntil = -1;
            keyModeEchoKey = keyModeEchoValue = -1;
            keyModeEchoUntil = -1;
            gateState = GateState.UNKNOWN;
            indicator = 0;
            indicatorKnown = false;
            lastClock = lastEvent = "";
        }

        /** Every setting on the screen has been reported, so it can be shown and changed safely. */
        public boolean loaded() {
            return maskKnown && delayKnown && handbrakeKnown && scheduleKnown
                    && bitsKnown == ALL_BITS && windowKnown == 0xF && modesKnown == ALL_KEYS;
        }

        public boolean allKeyModesKnown() { return modesKnown == ALL_KEYS; }

        public GateState gateState() { return gateState; }

        public boolean gateRecovering() { return gateState == GateState.RECOVERY; }

        /** All 01 00 / 01 10 / 01 09 controls require a loaded snapshot and an open ready gate. */
        public boolean gatedControlsReady() {
            return gateState != GateState.RECOVERY && loaded();
        }

        /** Mark AA63/AA90 as admitted, after the previous snapshot has been reset by the screen. */
        public void readyGateCleared() {
            gateState = GateState.RECOVERY;
            clearFullRead();
        }

        public long fullReadCooldownRemaining(long nowMs) {
            if (lastFullReadAt < 0) return 0;
            long elapsed = nowMs - lastFullReadAt;
            return elapsed >= FULL_STATE_COOLDOWN_MS ? 0 : FULL_STATE_COOLDOWN_MS - elapsed;
        }

        public boolean fullReadPending() { return fullModesPending; }

        /**
         * The stock b91 cooldown permits a new full announce only about once per ten seconds.
         * A closed ready gate bypasses b91, so AA63/AA90 recovery may request again once the
         * previous attempt times out.
         */
        public boolean canRequestFullRead(long nowMs, boolean recoveringGate) {
            expire(nowMs);
            return !fullModesPending && (recoveringGate || fullReadCooldownRemaining(nowMs) == 0);
        }

        /** Call only after queue admission for 01 00 00 succeeded. */
        public boolean fullReadRequested() {
            return fullReadRequested(System.currentTimeMillis(), gateRecovering());
        }

        /** Deterministic overload for host tests and the UI's monotonic clock. */
        public boolean fullReadRequested(long nowMs, boolean recoveringGate) {
            if (!canRequestFullRead(nowMs, recoveringGate)) return false;
            fullModesPending = true;
            fullReadRequestedAt = lastFullReadAt = nowMs;
            fullReadAnnounceSeen = deferredModeList = deferredModeEmpty = false;
            deferredModeKey = deferredModeValue = -1;
            return true;
        }

        /** Expire pending requests without treating arbitrary later replies as confirmations. */
        public boolean expire(long nowMs) {
            boolean changed = false;
            if (fullModesPending && elapsed(nowMs, fullReadRequestedAt, FULL_STATE_TIMEOUT_MS)) {
                clearFullRead();
                lastEvent = "Full-state read timed out; showing the last known state.";
                changed = true;
            }
            if (storing >= 0 && elapsed(nowMs, storingUntil, REPLY_TIMEOUT_MS)) {
                storing = -1;
                storingUntil = -1;
                changed = true;
            }
            if (stopping && elapsed(nowMs, stoppingUntil, REPLY_TIMEOUT_MS)) {
                stopping = false;
                stoppingUntil = -1;
                changed = true;
            }
            if (keyModeEchoKey >= 0 && nowMs >= keyModeEchoUntil) {
                keyModeEchoKey = keyModeEchoValue = -1;
                keyModeEchoUntil = -1;
                changed = true;
            }
            return changed;
        }

        private static boolean elapsed(long nowMs, long sinceMs, long durationMs) {
            return sinceMs >= 0 && nowMs - sinceMs >= durationMs;
        }

        private void clearFullRead() {
            fullModesPending = false;
            fullReadRequestedAt = -1;
            fullReadAnnounceSeen = deferredModeList = deferredModeEmpty = false;
            deferredModeKey = deferredModeValue = -1;
        }

        public boolean keyModeKnown(int key) {
            return key >= 0 && key < STEER_KEYS && (modesKnown & (1 << key)) != 0;
        }

        /** Human-readable stored mode for a key, including the unlisted high-mode sentinel. */
        public String keyModeText(int key) {
            if (!keyModeKnown(key)) return "not read yet";
            return keyModeName(keyModes[key]);
        }

        /** Full label for a stock 01 00 17 indicator report. */
        public static String indicatorName(int code) {
            switch (code) {
                case 0: return "none";
                case 1: return "left (PF6)";
                case 3: return "right (PF7)";
                case 5: return "both (hazard)";
                default: return String.format(Locale.US, "unknown 0x%02X", code);
            }
        }

        /** The MCU answers with 36 only if it stored the key, but also sends 36 for every key after other changes. */
        public void storeRequested(int key) { storeRequested(key, System.currentTimeMillis()); }

        public void storeRequested(int key, long nowMs) {
            if (key < 0 || key >= STEER_KEYS) throw new IllegalArgumentException("Key out of range: " + key);
            storing = key;
            storingUntil = nowMs;
        }

        /** Track a self-originated 0x32 so its single 0x33 echo cannot complete a full-read window. */
        public void keyModeRequested(int key, int mode) {
            keyModeRequested(key, mode, System.currentTimeMillis());
        }

        public void keyModeRequested(int key, int mode, long nowMs) {
            if (key < 0 || key >= STEER_KEYS || mode < 0 || mode > 255) {
                throw new IllegalArgumentException("Invalid key/mode request");
            }
            keyModeEchoKey = key;
            keyModeEchoValue = effectiveSteerMode(key, mode);
            keyModeEchoUntil = nowMs + REPLY_TIMEOUT_MS;
        }

        public void panelStopRequested() { panelStopRequested(System.currentTimeMillis()); }

        public void panelStopRequested(long nowMs) {
            stopping = true;
            stoppingUntil = nowMs;
        }

        public boolean suspendEnabled() {
            return (optionMask & 0x40) != 0;
        }

        /** The option byte with only the suspend bit changed. */
        public int maskWithSuspend(boolean on) {
            return on ? optionMask | 0x40 : optionMask & ~0x40;
        }

        public boolean optionBit(int bit) {
            return bit >= 0 && bit <= 15 && ((optionBits >> bit) & 1) != 0;
        }

        public boolean accept(byte[] p) {
            return accept(p, System.currentTimeMillis());
        }

        public boolean accept(byte[] p, long nowMs) {
            expire(nowMs);
            boolean before = loaded();
            boolean pendingBefore = fullModesPending;
            if (!decode(p, nowMs)) return false;
            if (p != null && p.length > 0 && fullModesPending) noteFullStateFrame(p);
            boolean completedFull = pendingBefore && !fullModesPending;
            completedFull |= promoteDeferredModeList();
            if (!before && loaded()) lastEvent = "Settings read from the MCU.";
            else if (completedFull && loaded()) lastEvent = "Settings refreshed from the MCU.";
            return true;
        }

        private void noteFullStateFrame(byte[] p) {
            int op = p[0] & 0xFF;
            if (op == 0x0A || op == 0x0C || op == 0x06 || op == 0x7E) {
                fullReadAnnounceSeen = true;
                return;
            }
            if (op == 0x01 && p.length >= 4 && (p[1] & 0xFF) == 0) {
                int sub = p[2] & 0xFF;
                if (sub == 0x24 || sub == 0x96) fullReadAnnounceSeen = true;
            }
        }

        private boolean promoteDeferredModeList() {
            if (!fullModesPending || !fullReadAnnounceSeen || (!deferredModeList && !deferredModeEmpty)) return false;
            int seen = 0;
            if (!deferredModeEmpty && deferredModeKey >= 0) {
                keyModes[deferredModeKey] = deferredModeValue;
                seen = 1 << deferredModeKey;
            }
            completeModeList(seen);
            return true;
        }

        private void completeModeList(int seen) {
            for (int k = 0; k < STEER_KEYS; k++) {
                if ((seen & (1 << k)) == 0) keyModes[k] = MODE_UNLISTED;
            }
            modesKnown = ALL_KEYS;
            clearFullRead();
            gateState = GateState.OPEN;
        }

        private boolean decode(byte[] p, long nowMs) {
            if (p == null || p.length == 0) return false;
            int op = p[0] & 0xFF;
            switch (op) {
                case 0x0A:
                    if (p.length >= 2) {
                        optionMask = p[1] & 0xFF;
                        maskKnown = true;
                        return true;
                    }
                    return false;
                case 0x0C:
                    if (p.length >= 3) {
                        int bit = p[1] & 0xFF;
                        if (bit <= 15) {
                            if (p[2] != 0) optionBits |= (1 << bit);
                            else optionBits &= ~(1 << bit);
                            bitsKnown |= 1 << bit;
                            return true;
                        }
                    }
                    return false;
                case 0x06:
                    if (p.length >= 3) {
                        int sub = p[1] & 0xFF;
                        if (sub >= 0x23 && sub <= 0x26) {
                            window[sub - 0x23] = p[2] & 0xFF;
                            windowKnown |= 1 << (sub - 0x23);
                            return true;
                        }
                    }
                    return false;
                case 0x0D:
                    // Reply formatting only: stock 0x0D accepts any six bytes without validation.
                    if (p.length >= 7) {
                        lastClock = String.format(Locale.US, "20%02d-%02d-%02d %02d:%02d:%02d",
                                p[1] & 0xFF, p[2] & 0xFF, p[3] & 0xFF,
                                p[4] & 0xFF, p[5] & 0xFF, p[6] & 0xFF);
                        lastEvent = "MCU clock: " + lastClock;
                        return true;
                    }
                    return false;
                case 0x33:
                    if ((p.length - 1) % 2 == 0) {
                        int pairCount = (p.length - 1) / 2;
                        for (int i = 1; i + 1 < p.length; i += 2) {
                            if ((p[i] & 0xFF) >= STEER_KEYS) return false;
                        }
                        boolean selfEcho = pairCount == 1
                                && keyModeEchoKey >= 0 && nowMs < keyModeEchoUntil
                                && (p[1] & 0xFF) == keyModeEchoKey
                                && (p[2] & 0xFF) == keyModeEchoValue;
                        if (selfEcho) {
                            keyModeEchoKey = keyModeEchoValue = -1;
                            keyModeEchoUntil = -1;
                        }
                        int seen = 0;
                        for (int i = 1; i + 1 < p.length; i += 2) {
                            int k = p[i] & 0xFF;
                            int m = p[i + 1] & 0xFF;
                            if (k < STEER_KEYS) {
                                keyModes[k] = m;
                                seen |= 1 << k;
                                modesKnown |= 1 << k;
                            }
                        }
                        if (fullModesPending && !selfEcho) {
                            if (pairCount > 1) {
                                completeModeList(seen);
                            } else if (pairCount == 0) {
                                deferredModeEmpty = true;
                            } else {
                                deferredModeList = true;
                                deferredModeKey = p[1] & 0xFF;
                                deferredModeValue = p[2] & 0xFF;
                            }
                        }
                        return pairCount > 0 || fullModesPending || fullReadAnnounceSeen;
                    }
                    return false;
                case 0x36:
                    if (p.length >= 3) {
                        if (storing < 0 || nowMs >= storingUntil + REPLY_TIMEOUT_MS
                                || (p[1] & 0xFF) != storing) return false;
                        storing = -1;
                        storingUntil = -1;
                        lastStoredKey = p[1] & 0xFF;
                        lastStoredLevel = p[2] & 0xFF;
                        lastEvent = String.format(Locale.US, "Stored steering key #%d (level %d)",
                                lastStoredKey, lastStoredLevel);
                        return true;
                    }
                    return false;
                case 0x7E:
                    if (p.length >= 4 && (p[1] & 0xFF) == 2) {
                        shutdownDelaySec = ((p[2] & 0xFF) << 8) | (p[3] & 0xFF);
                        delayKnown = true;
                        return true;
                    }
                    return false;
                case 0xC5:
                    if (p.length >= 1 + PANEL_TABLE_BYTES) {
                        for (int i = 0; i < PANEL_TABLE_BYTES; i++) {
                            panelTable[i] = p[1 + i] & 0xFF;
                        }
                        hasPanelTable = true;
                        lastEvent = "Loaded 2x14 panel key table (C5)";
                        return true;
                    }
                    return false;
                case 0xC3: {                         // Key IDs in use, after learning or clearing
                    StringBuilder ids = new StringBuilder();
                    for (int i = 1; i < p.length; i++) {
                        if (p[i] != (byte) 0xFF) ids.append(ids.length() > 0 ? ", " : "").append(p[i] & 0xFF);
                    }
                    lastEvent = ids.length() == 0 ? "No panel keys assigned" : "Panel key IDs in use: " + ids;
                    hasPanelTable = false;           // It may have changed: read it again
                    return true;
                }
                case 0xC4:                           // FF 00: learning stopped, and also before each press
                    if (p.length < 3) return false;
                    if (p[1] == (byte) 0xFF) {
                        if (!stopping || nowMs >= stoppingUntil + REPLY_TIMEOUT_MS) return false;
                        stopping = false;
                        stoppingUntil = -1;
                        lastEvent = "Panel learning stopped";
                        return true;
                    }
                    if (p[2] == 0) return false;
                    lastEvent = "Panel key pressed: ID " + (p[1] & 0xFF);
                    return true;
                case 0x01:
                    if (p.length >= 4 && (p[1] & 0xFF) == 0) {
                        int sub = p[2] & 0xFF;
                        int val = p[3] & 0xFF;
                        if (sub == 0x24) {
                            handbrakeReport = val != 0;
                            handbrakeKnown = true;
                            return true;
                        }
                        if (sub == 0x17) {
                            indicator = val;
                            indicatorKnown = true;
                            return true;
                        }
                        if (sub == 0x96) {
                            panelSchedule = val != 0;
                            scheduleKnown = true;
                            return true;
                        }
                        if (sub == 0x13) {
                            panelLit = true;
                            panelLitKnown = true;
                            return true;
                        }
                        if (sub == 0x12) {
                            panelLit = false;
                            panelLitKnown = true;
                            return true;
                        }
                        if (sub == 0x79) {
                            lastEvent = "Fixed IR " + (val == 0 ? "0x76" : "0x77") + " sent";
                            return true;
                        }
                    }
                    if (p.length >= 4 && p[1] == 0x10) {
                        if (p[2] == 0x50) {
                            steerOption = p[3] != 0;
                            steerOptionKnown = true;
                            return true;
                        }
                        if (p[2] == 0x10) {
                            storing = lastStoredKey = -1;
                            storingUntil = -1;
                            lastEvent = "Steering keys cleared";
                            return true;
                        }
                        if (p[2] == (byte) 0x80) {
                            if (p[3] == 0) {
                                storing = -1;
                                storingUntil = -1;
                            }
                            lastEvent = "Steering key learning " + (p[3] != 0 ? "started" : "stopped");
                            return true;
                        }
                    }
                    return false;
                default:
                    return false;
            }
        }

        public String formatPanelTable() {
            if (!hasPanelTable) return "Tap Read Table (C5) to inspect the 2x14 panel key slots.";
            StringBuilder sb = new StringBuilder();
            int count = 0;
            for (int r = 0; r < PANEL_ROWS; r++) {
                sb.append("Row ").append(r).append(": ");
                boolean any = false;
                for (int k = 0; k < PANEL_KEYS; k++) {
                    int idx = (r * PANEL_KEYS + k) * 2;
                    int lvl = panelTable[idx];
                    int id = panelTable[idx + 1];
                    if (id != 0xFF) {
                        if (any) sb.append(", ");
                        sb.append(String.format(Locale.US, "[%d] id=%d@%d", k, id, lvl));
                        any = true;
                        count++;
                    }
                }
                if (!any) sb.append("(empty)");
                if (r == 0) sb.append('\n');
            }
            sb.append(String.format(Locale.US, "\n%d / %d slots assigned", count, PANEL_ROWS * PANEL_KEYS));
            return sb.toString();
        }
    }
}
