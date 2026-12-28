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

    public static final String[] KEY_MODE_NAMES = {
        "0 · Short press",
        "1 · Repeat",
        "2 · Long (2 s)",
        "3 · Long (5 s)",
        "4 · Long (10 s)",
        "5 · Long (20 s)",
        "6 · Long (6 s)"
    };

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

    public static byte[] cmdSteerKeyMode(int key, int mode) {
        if (key < 0 || key >= STEER_KEYS) throw new IllegalArgumentException("Key out of range: " + key);
        if (mode < 0 || mode > 6) throw new IllegalArgumentException("Mode out of range: " + mode);
        return OpenFytProtocol.frame(new byte[]{0x32, (byte) key, (byte) mode});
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

    public static byte[] cmdClockSet(int year2d, int month, int day, int hour, int minute, int second) {
        if (year2d < 0 || year2d > 99 || month < 1 || month > 12 || day < 1 || day > 31
                || hour < 0 || hour > 23 || minute < 0 || minute > 59 || second < 0 || second > 59) {
            throw new IllegalArgumentException("Invalid clock fields");
        }
        return OpenFytProtocol.frame(new byte[]{
                0x0D, (byte) year2d, (byte) month, (byte) day, (byte) hour, (byte) minute, (byte) second
        });
    }

    /** index: 0=startH (06 23), 1=startM (06 24), 2=endH (06 25), 3=endM (06 26). */
    public static byte[] cmdNightWindowPart(int index, int value) {
        if (index < 0 || index > 3) throw new IllegalArgumentException("Invalid window index");
        int max = (index == 0 || index == 2) ? 23 : 59;
        if (value < 0 || value > max) throw new IllegalArgumentException("Window value out of range");
        return OpenFytProtocol.frame(new byte[]{0x06, (byte) (0x23 + index), (byte) value});
    }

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
     * Guards stock 7E/7F writes against active F6 RAP/suspend deadlines and the MCU's
     * non-STOCK 0x7F cap of 30 minutes (core.c:1254).
     */
    public static boolean powerDelayAllowed(int opcode, int value, int profile, int timerFlags) {
        if (value < 0 || value > 65535) return false;
        if ((timerFlags & 7) != 0) return false;      // F6 0C: bit 0 RAP, bit 1 asked (incl. PWR_SUSPEND), bit 2 asleep
        return opcode != 0x7F || value <= 30 || profile == 0;
    }

    // --- Decoded state from stock MCU replies ---

    /** What the MCU reported. Values that it has not reported yet hold a default and do not count as known. */
    public static final class State {
        private static final int ALL_BITS = 0xFFFF, ALL_KEYS = (1 << STEER_KEYS) - 1;

        public int optionMask;
        public int optionBits;        // 16 bits from 0x0C
        public int shutdownDelaySec;  // from 7E 02 hi lo
        public boolean handbrakeReport;
        public boolean panelSchedule;
        public boolean panelLit;
        public boolean steerOption;
        public boolean steerOptionKnown;             // A full read does not report it
        public final int[] window = new int[4];
        public final int[] keyModes = new int[STEER_KEYS];
        public final int[] panelTable = new int[PANEL_TABLE_BYTES];
        public boolean hasPanelTable;
        public int lastStoredKey;
        public int lastStoredLevel;
        public String lastClock;
        public String lastEvent;

        private boolean maskKnown, delayKnown, handbrakeKnown, scheduleKnown;
        private int bitsKnown, windowKnown, modesKnown;
        private int storing;                         // Key of a store request without an answer
        private boolean stopping;                    // Panel learning was asked to stop

        public State() { reset(); }

        /** Forgets everything: before a full read, and when the link or the MCU restarted. */
        public void reset() {
            maskKnown = delayKnown = handbrakeKnown = scheduleKnown = false;
            bitsKnown = windowKnown = modesKnown = 0;
            optionMask = 0x40;
            optionBits = shutdownDelaySec = 0;
            handbrakeReport = panelSchedule = panelLit = steerOption = steerOptionKnown = false;
            int[] night = {19, 0, 7, 0};             // Firmware default
            System.arraycopy(night, 0, window, 0, night.length);
            Arrays.fill(keyModes, 0);
            Arrays.fill(panelTable, 0xFF);
            hasPanelTable = false;
            lastStoredKey = lastStoredLevel = storing = -1;
            stopping = false;
            lastClock = lastEvent = "";
        }

        /** Every setting on the screen has been reported, so it can be shown and changed safely. */
        public boolean loaded() {
            return maskKnown && delayKnown && handbrakeKnown && scheduleKnown
                    && bitsKnown == ALL_BITS && windowKnown == 0xF && modesKnown == ALL_KEYS;
        }

        /** The MCU answers with 36 only if it stored the key, but also sends 36 for every key after other changes. */
        public void storeRequested(int key) { storing = key; }

        public void panelStopRequested() { stopping = true; }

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
            boolean before = loaded();
            if (!decode(p)) return false;
            if (!before && loaded()) lastEvent = "Settings read from the MCU.";
            return true;
        }

        private boolean decode(byte[] p) {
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
                    if (p.length >= 7) {
                        lastClock = String.format(Locale.US, "20%02d-%02d-%02d %02d:%02d:%02d",
                                p[1] & 0xFF, p[2] & 0xFF, p[3] & 0xFF,
                                p[4] & 0xFF, p[5] & 0xFF, p[6] & 0xFF);
                        lastEvent = "MCU clock: " + lastClock;
                        return true;
                    }
                    return false;
                case 0x33:
                    if (p.length >= 3 && (p.length - 1) % 2 == 0) {
                        for (int i = 1; i + 1 < p.length; i += 2) {
                            int k = p[i] & 0xFF;
                            int m = p[i + 1] & 0xFF;
                            if (k < STEER_KEYS && m <= 6) {
                                keyModes[k] = m;
                                modesKnown |= 1 << k;
                            }
                        }
                        return true;
                    }
                    return false;
                case 0x36:
                    if (p.length >= 3) {
                        if ((p[1] & 0xFF) != storing) return false;
                        storing = -1;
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
                        if (!stopping) return false;
                        stopping = false;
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
                        if (sub == 0x96) {
                            panelSchedule = val != 0;
                            scheduleKnown = true;
                            return true;
                        }
                        if (sub == 0x13) {
                            panelLit = true;
                            return true;
                        }
                        if (sub == 0x12) {
                            panelLit = false;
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
                            lastEvent = "Steering keys cleared";
                            return true;
                        }
                        if (p[2] == (byte) 0x80) {
                            if (p[3] == 0) storing = -1;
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
