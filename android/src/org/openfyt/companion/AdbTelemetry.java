package org.openfyt.companion;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Pure-JVM telemetry store and JSON/JSONL serializer for ADB inspection and offline export.
 * Holds the latest decoded MCU frames and bounded rolling buffers of CAN tap frames and FYT signals.
 */
public final class AdbTelemetry {
    public static final String SCHEMA = "openfyt-adb-v1";
    public static final int MAX_TAP_FRAMES = 256;
    public static final int MAX_FYT_SIGNALS = 64;

    static final AdbTelemetry SHARED = new AdbTelemetry();
    private static final int DECODE_CACHE_MAX = 64;
    private static final class CacheEntry {
        final byte[] data;
        final String decoded;
        final int mode;
        CacheEntry(byte[] data, String decoded, int mode) {
            this.data = data;
            this.decoded = decoded;
            this.mode = mode;
        }
    }
    private static final Map<Integer, CacheEntry> DECODE_CACHE = new LinkedHashMap<Integer, CacheEntry>(DECODE_CACHE_MAX, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<Integer, CacheEntry> eldest) {
            return size() > DECODE_CACHE_MAX;
        }
    };

    /** Caches best-effort CAN payload decoding for repeated frames and ACKs. */
    public static synchronized String decodeCanFrameCached(byte[] data) {
        return decodeCanFrameCached(data, 0);
    }

    /** Cache includes the active policy bus_sum mode so labels cannot leak across configurations. */
    public static synchronized String decodeCanFrameCached(byte[] data, int busSumMode) {
        if (data == null || data.length == 0) return "";
        int mode = Math.max(0, Math.min(4, busSumMode));
        int key = Arrays.hashCode(data) * 31 + mode;
        CacheEntry hit = DECODE_CACHE.get(key);
        if (hit != null && hit.mode == mode && Arrays.equals(hit.data, data)) return hit.decoded;
        String decoded = OpenFytProtocol.decodeCanFrame(data, mode);
        DECODE_CACHE.put(key, new CacheEntry(Arrays.copyOf(data, data.length), decoded, mode));
        return decoded;
    }

    public static final class TapRecord {
        public final long wallMs;
        public final int mcuTsMs, flags, busSumMode;
        public final boolean tx;
        public final byte[] data;
        public String hex;
        public String decoded;

        TapRecord(long wallMs, OpenFytProtocol.CanTapFrame tap) { this(wallMs, tap, 0); }

        TapRecord(long wallMs, OpenFytProtocol.CanTapFrame tap, int busSumMode) {
            this.wallMs = wallMs;
            this.mcuTsMs = tap.tsMs;
            this.flags = tap.flags;
            this.tx = tap.tx;
            this.busSumMode = Math.max(0, Math.min(4, busSumMode));
            this.data = Arrays.copyOf(tap.data, tap.data.length);
        }

        /** Serializes on first use so live CAN taps avoid eager hex/decoded allocation. */
        public synchronized String hex() {
            if (hex == null) hex = toHex(data);
            return hex;
        }

        /** Decodes on first use with a bounded cache for repeated frames. */
        public synchronized String decoded() {
            if (decoded == null) decoded = decodeCanFrameCached(data, busSumMode);
            return decoded;
        }
    }

    public static final class FytRecord {
        public final long wallMs;
        public final String kind;
        public final int code;
        public final String value;

        FytRecord(long wallMs, String kind, int code, String value) {
            this.wallMs = wallMs;
            this.kind = kind;
            this.code = code;
            this.value = value == null ? "" : value;
        }
    }

    private boolean fytConnected;
    private String fytStatus = "offline";
    private boolean serialConnected;
    private String serialStatus = "offline";
    private String mcuVersion = "";
    private long featureMask = -1;
    private String featureVersion = "";
    private long featureAtMs;

    private OpenFytProtocol.HealthReport health;
    private long healthAtMs;
    private OpenFytProtocol.StatusReport status;
    private long statusAtMs;
    private OpenFytProtocol.DiagSnapshot diag;
    private long diagAtMs;
    private OpenFytProtocol.BlackboxLog blackbox;
    private long blackboxAtMs;
    private OpenFytProtocol.CanStatus canStatus;
    private long canStatusAtMs;
    private OpenFytProtocol.CanConfigHeader canConfig;
    private long canConfigAtMs;
    private List<OpenFytProtocol.CanRuleEntry> canRules;
    private long canRulesAtMs;
    private List<OpenFytProtocol.CanFilterEntry> canFilters;
    private long canFiltersAtMs;
    private Power.Live powerLive;
    private long powerLiveAtMs;

    private int canBusSumMode;
    private long tapTotal;
    private final Deque<TapRecord> tapRing = new ArrayDeque<>(MAX_TAP_FRAMES);

    public synchronized void setCanBusSumMode(int mode) {
        canBusSumMode = Math.max(0, Math.min(4, mode));
    }
    private final Deque<FytRecord> fytRing = new ArrayDeque<>(MAX_FYT_SIGNALS);

    public synchronized void setFytStatus(String status, boolean connected) {
        this.fytConnected = connected;
        this.fytStatus = status == null ? "" : status;
    }

    public synchronized void setSerialStatus(String status, boolean connected) {
        this.serialConnected = connected;
        this.serialStatus = status == null ? "" : status;
    }

    public synchronized void setMcuVersion(String version) {
        this.mcuVersion = version == null ? "" : version;
    }

    public synchronized void recordFeatures(OpenFytProtocol.FeatureInfo fi) {
        recordFeatures(fi, System.currentTimeMillis());
    }

    public synchronized void recordFeatures(OpenFytProtocol.FeatureInfo fi, long wallMs) {
        if (fi == null) return;
        this.featureMask = fi.mask;
        this.featureVersion = fi.version == null ? "" : fi.version;
        this.featureAtMs = wallMs;
    }

    public synchronized void recordHealth(OpenFytProtocol.HealthReport h, long wallMs) {
        if (h == null) return;
        this.health = h;
        this.healthAtMs = wallMs;
    }

    public synchronized void recordStatus(OpenFytProtocol.StatusReport s, long wallMs) {
        if (s == null) return;
        this.status = s;
        this.statusAtMs = wallMs;
    }

    public synchronized String recordDiag(OpenFytProtocol.DiagSnapshot d, long wallMs) {
        return recordDiag(d, wallMs, true);
    }

    synchronized String recordDiag(OpenFytProtocol.DiagSnapshot d, long wallMs, boolean serialize) {
        if (d == null) return null;
        this.diag = d;
        this.diagAtMs = wallMs;
        return serialize ? diagJsonLine(d, wallMs) : null;
    }

    public synchronized void recordBlackbox(OpenFytProtocol.BlackboxLog bb, long wallMs) {
        if (bb == null) return;
        this.blackbox = bb;
        this.blackboxAtMs = wallMs;
    }

    public synchronized void recordCanStatus(OpenFytProtocol.CanStatus cs, long wallMs) {
        if (cs == null) return;
        this.canStatus = cs;
        this.canStatusAtMs = wallMs;
    }

    public synchronized void recordCanConfig(OpenFytProtocol.CanConfigHeader cfg) {
        recordCanConfig(cfg, System.currentTimeMillis());
    }

    public synchronized void recordCanConfig(OpenFytProtocol.CanConfigHeader cfg, long wallMs) {
        if (cfg == null) return;
        this.canConfig = cfg;
        this.canConfigAtMs = wallMs;
    }

    public synchronized void recordCanRules(List<OpenFytProtocol.CanRuleEntry> rules) {
        recordCanRules(rules, System.currentTimeMillis());
    }

    public synchronized void recordCanRules(List<OpenFytProtocol.CanRuleEntry> rules, long wallMs) {
        if (rules == null) return;
        this.canRules = new ArrayList<>(rules);
        this.canRulesAtMs = wallMs;
    }

    public synchronized void recordCanFilters(List<OpenFytProtocol.CanFilterEntry> filters) {
        recordCanFilters(filters, System.currentTimeMillis());
    }

    public synchronized void recordCanFilters(List<OpenFytProtocol.CanFilterEntry> filters, long wallMs) {
        if (filters == null) return;
        this.canFilters = new ArrayList<>(filters);
        this.canFiltersAtMs = wallMs;
    }

    public synchronized void recordPowerLive(Power.Live live, long wallMs) {
        if (live == null) return;
        this.powerLive = live;
        this.powerLiveAtMs = wallMs;
    }

    /** Clears live MCU/vehicle data when a link drops; connection identity and the tap ring stay. */
    public synchronized void resetOnDisconnect() {
        health = null;
        healthAtMs = 0;
        status = null;
        statusAtMs = 0;
        diag = null;
        diagAtMs = 0;
        blackbox = null;
        blackboxAtMs = 0;
        canStatus = null;
        canStatusAtMs = 0;
        canConfig = null;
        canConfigAtMs = 0;
        canRules = null;
        canRulesAtMs = 0;
        canFilters = null;
        canFiltersAtMs = 0;
        powerLive = null;
        powerLiveAtMs = 0;
        fytRing.clear();
    }

    public synchronized String recordCanTap(OpenFytProtocol.CanTapFrame tap, long wallMs) {
        return recordCanTap(tap, wallMs, true);
    }

    synchronized String recordCanTap(OpenFytProtocol.CanTapFrame tap, long wallMs, boolean serialize) {
        if (tap == null) return null;
        TapRecord rec = new TapRecord(wallMs, tap, canBusSumMode);
        if (tapRing.size() >= MAX_TAP_FRAMES) tapRing.removeFirst();
        tapRing.addLast(rec);
        tapTotal++;
        return serialize ? canTapJsonLine(rec) : null;
    }

    public synchronized int clearTapFrames() {
        int n = tapRing.size();
        tapRing.clear();
        return n;
    }

    public synchronized int tapCount() {
        return tapRing.size();
    }

    public synchronized long tapTotal() {
        return tapTotal;
    }

    public synchronized String recordFytSignal(String kind, int code, String value, long wallMs) {
        return recordFytSignal(kind, code, value, wallMs, true);
    }

    synchronized String recordFytSignal(String kind, int code, String value, long wallMs, boolean serialize) {
        FytRecord rec = new FytRecord(wallMs, kind, code, value);
        if (fytRing.size() >= MAX_FYT_SIGNALS) fytRing.removeFirst();
        fytRing.addLast(rec);
        return serialize ? fytSignalJsonLine(rec) : null;
    }

    public synchronized String canTapJsonLines() {
        StringBuilder sb = new StringBuilder();
        for (TapRecord r : tapRing) {
            sb.append(canTapJsonLine(r)).append('\n');
        }
        return sb.toString();
    }

    public synchronized String exportToDir(File dir, long nowWallMs) throws IOException {
        if (dir == null) throw new IOException("Export directory unavailable");
        if (!dir.exists() && !dir.mkdirs()) throw new IOException("Could not create " + dir);
        File snapFile = new File(dir, "snapshot.json");
        File tapFile = new File(dir, "can_tap.jsonl");
        writeUtf8(snapFile, snapshotJson(nowWallMs) + "\n");
        writeUtf8(tapFile, canTapJsonLines());
        StringBuilder sb = new StringBuilder();
        sb.append("{\"ok\":true,\"snapshot\":");
        appendJsonString(sb, snapFile.getAbsolutePath());
        sb.append(",\"canTap\":");
        appendJsonString(sb, tapFile.getAbsolutePath());
        sb.append(",\"tapCount\":").append(tapRing.size());
        sb.append(",\"tapTotal\":").append(tapTotal);
        sb.append('}');
        return sb.toString();
    }

    private static void writeUtf8(File f, String content) throws IOException {
        try (FileOutputStream out = new FileOutputStream(f)) {
            out.write(content.getBytes(StandardCharsets.UTF_8));
        }
    }

    public static String canTapJsonLine(TapRecord r) {
        StringBuilder sb = new StringBuilder(160);
        sb.append("{\"wallMs\":").append(r.wallMs)
                .append(",\"mcuTsMs\":").append(r.mcuTsMs)
                .append(",\"dir\":\"").append(r.tx ? "TX" : "RX").append('"')
                .append(",\"flags\":").append(r.flags)
                .append(",\"len\":").append(r.data.length)
                .append(",\"hex\":");
        appendJsonString(sb, r.hex());
        sb.append(",\"decoded\":");
        appendJsonString(sb, r.decoded());
        sb.append('}');
        return sb.toString();
    }

    public static String diagJsonLine(OpenFytProtocol.DiagSnapshot d, long wallMs) {
        StringBuilder sb = new StringBuilder(256);
        sb.append("{\"wallMs\":").append(wallMs)
                .append(",\"supply\":").append(d.supply)
                .append(",\"light\":").append(d.light)
                .append(",\"panel\":[").append(d.panel0).append(',').append(d.panel1).append(']')
                .append(",\"knob\":").append(d.knob)
                .append(",\"steering\":[");
        for (int i = 0; i < d.steering.length; i++) {
            if (i > 0) sb.append(',');
            sb.append(d.steering[i]);
        }
        sb.append("],\"digIn\":").append(d.digIn)
                .append(",\"digOut\":").append(d.digOut)
                .append(",\"acc\":").append(d.acc())
                .append(",\"reverse\":").append(d.reverse())
                .append(",\"handbrake\":").append(d.handbrake())
                .append(",\"fanOn\":").append(d.fanOn())
                .append(",\"unmuted\":").append(d.unmuted())
                .append(",\"secondMute\":").append(d.secondMute())
                .append(",\"ampOn\":").append(d.ampOn())
                .append(",\"antOn\":").append(d.antOn())
                .append(",\"panel_vcom\":").append(d.panelVcom)
                .append(",\"socTemp\":").append(d.socTemp)
                .append(",\"busErrors\":").append(d.busErrors);
        if (d.hasCanStats) {
            sb.append(",\"baud\":").append(d.baud)
                    .append(",\"busOre\":").append(d.busOre)
                    .append(",\"busFe\":").append(d.busFe)
                    .append(",\"busNe\":").append(d.busNe)
                    .append(",\"busOvf\":").append(d.busOvf);
        }
        if (d.hasCanTotals) {
            sb.append(",\"canRx\":").append(d.canRx)
                    .append(",\"canQueued\":").append(d.canQueued)
                    .append(",\"canSent\":").append(d.canSent)
                    .append(",\"canRxDropped\":").append(d.canRxDropped)
                    .append(",\"canTxDropped\":").append(d.canTxDropped)
                    .append(",\"canDamaged\":").append(d.canDamaged)
                    .append(",\"canTxPin\":").append(d.canTxPin);
        }
        if (d.hasAudioDiag) {
            sb.append(",\"panel_avdd\":").append(d.panelAvdd)
                    .append(",\"muteReason\":").append(d.muteReason);
        }
        sb.append('}');
        return sb.toString();
    }

    public static String fytSignalJsonLine(FytRecord r) {
        StringBuilder sb = new StringBuilder(96);
        sb.append("{\"wallMs\":").append(r.wallMs)
                .append(",\"kind\":");
        appendJsonString(sb, r.kind);
        sb.append(",\"code\":").append(r.code)
                .append(",\"value\":");
        appendJsonString(sb, r.value);
        sb.append('}');
        return sb.toString();
    }

    public synchronized String snapshotJson(long nowWallMs) {
        StringBuilder sb = new StringBuilder(2048);
        sb.append("{\"schema\":\"").append(SCHEMA).append('"')
                .append(",\"timestampMs\":").append(nowWallMs)
                .append(",\"links\":{")
                .append("\"fytConnected\":").append(fytConnected)
                .append(",\"fytStatus\":");
        appendJsonString(sb, fytStatus);
        sb.append(",\"serialConnected\":").append(serialConnected)
                .append(",\"serialStatus\":");
        appendJsonString(sb, serialStatus);
        sb.append(",\"mcuVersion\":");
        appendJsonString(sb, mcuVersion);
        sb.append(",\"featureMask\":").append(featureMask)
                .append(",\"featureVersion\":");
        appendJsonString(sb, featureVersion);
        sb.append(",\"featureWallMs\":").append(featureAtMs);
        sb.append('}');

        sb.append(",\"health\":");
        if (health == null) {
            sb.append("null");
        } else {
            sb.append("{\"wallMs\":").append(healthAtMs)
                    .append(",\"resetCause\":").append(health.resetCause)
                    .append(",\"storage\":").append(health.storage)
                    .append(",\"power\":").append(health.power)
                    .append(",\"boots\":").append(health.boots)
                    .append(",\"faults\":").append(health.faults)
                    .append(",\"stackFree\":").append(health.stackFree)
                    .append(",\"uptimeSeconds\":").append(health.uptimeSeconds)
                    .append(",\"dropped\":").append(health.dropped)
                    .append(",\"badFrames\":").append(health.badFrames)
                    .append(",\"trial\":");
            appendJsonString(sb, health.trialSummary());
            sb.append('}');
        }

        sb.append(",\"status\":");
        if (status == null) {
            sb.append("null");
        } else {
            sb.append("{\"wallMs\":").append(statusAtMs)
                    .append(",\"imageId\":").append(status.imageId)
                    .append(",\"resetFlags\":").append(status.resetFlags)
                    .append(",\"fanMode\":").append(status.fanMode)
                    .append(",\"overtemp\":").append(status.overtemp)
                    .append(",\"uartOre\":").append(status.uartOre)
                    .append(",\"uartFe\":").append(status.uartFe)
                    .append(",\"uartOvf\":").append(status.uartOvf)
                    .append(",\"saveFailures\":").append(status.saveFailures)
                    .append(",\"saves\":").append(status.saves)
                    .append('}');
        }

        sb.append(",\"diag\":");
        if (diag == null) sb.append("null");
        else sb.append(diagJsonLine(diag, diagAtMs));

        sb.append(",\"can\":{");
        sb.append("\"status\":");
        if (canStatus == null) {
            sb.append("null");
        } else {
            sb.append("{\"wallMs\":").append(canStatusAtMs)
                    .append(",\"protoHi\":").append(canStatus.protoHi)
                    .append(",\"protoLo\":").append(canStatus.protoLo)
                    .append(",\"canOpt\":").append(canStatus.canOpt)
                    .append(",\"hwBaud\":").append(canStatus.hwBaud)
                    .append(",\"reqBaud\":").append(canStatus.reqBaud)
                    .append(",\"baudHold\":").append(canStatus.baudHold)
                    .append(",\"cfgProfile\":").append(canStatus.cfgProfile)
                    .append(",\"detProfile\":").append(canStatus.detProfile)
                    .append(",\"uartMode\":").append(canStatus.uartMode)
                    .append(",\"autoAckMs\":").append(canStatus.autoAckMs)
                    .append(",\"canFlags\":").append(canStatus.canFlags)
                    .append(",\"statusFlags\":").append(canStatus.statusFlags)
                    .append(",\"tapActive\":").append(canStatus.tapActive())
                    .append(",\"baudMismatch\":").append(canStatus.baudMismatch())
                    .append(",\"busLost\":").append(canStatus.busLost())
                    .append(",\"rxFrames\":").append(canStatus.rxFrames)
                    .append(",\"txFrames\":").append(canStatus.txFrames)
                    .append(",\"autoAcks\":").append(canStatus.autoAcks)
                    .append(",\"rxDroppedBytes\":").append(canStatus.rxDroppedBytes)
                    .append(",\"txSwdDropped\":").append(canStatus.txSwdDropped)
                    .append(",\"dedupDropped\":").append(canStatus.dedupDropped)
                    .append(",\"filteredDropped\":").append(canStatus.filteredDropped)
                    .append(",\"lastRxAgeMs\":").append(canStatus.lastRxAgeMs)
                    .append(",\"lastValidAgeMs\":").append(canStatus.lastValidAgeMs)
                    .append(",\"lastFrameHex\":");
            int len = Math.min(canStatus.lastFrameLen, canStatus.lastFrame.length);
            appendJsonString(sb, toHex(Arrays.copyOf(canStatus.lastFrame, len)));
            sb.append('}');
        }

        sb.append(",\"config\":");
        if (canConfig == null) {
            sb.append("null");
        } else {
            sb.append("{\"wallMs\":").append(canConfigAtMs)
                    .append(",\"profile\":").append(canConfig.profile)
                    .append(",\"uartMode\":").append(canConfig.uartMode)
                    .append(",\"autoAckMs\":").append(canConfig.autoAckMs)
                    .append(",\"flags\":").append(canConfig.flags)
                    .append(",\"silentS\":").append(canConfig.silentS)
                    .append(",\"stuckKeyDs\":").append(canConfig.stuckKeyDs)
                    .append('}');
        }

        sb.append(",\"rulesWallMs\":").append(canRulesAtMs);
        sb.append(",\"rules\":");
        if (canRules == null) {
            sb.append("null");
        } else {
            sb.append('[');
            for (int i = 0; i < canRules.size(); i++) {
                OpenFytProtocol.CanRuleEntry r = canRules.get(i);
                if (i > 0) sb.append(',');
                sb.append("{\"slot\":").append(r.slot)
                        .append(",\"profile\":").append(r.profile)
                        .append(",\"type\":").append(r.type)
                        .append(",\"offset\":").append(r.offset)
                        .append(",\"mask\":").append(r.mask)
                        .append(",\"match\":").append(r.match)
                        .append(",\"target\":").append(r.target)
                        .append(",\"arg\":").append(r.arg)
                        .append(",\"flags\":").append(r.flags)
                        .append('}');
            }
            sb.append(']');
        }

        sb.append(",\"filtersWallMs\":").append(canFiltersAtMs);
        sb.append(",\"filters\":");
        if (canFilters == null) {
            sb.append("null");
        } else {
            sb.append('[');
            for (int i = 0; i < canFilters.size(); i++) {
                OpenFytProtocol.CanFilterEntry f = canFilters.get(i);
                if (i > 0) sb.append(',');
                sb.append("{\"slot\":").append(f.slot)
                        .append(",\"type\":").append(f.type)
                        .append(",\"action\":").append(f.action)
                        .append(",\"intervalDs\":").append(f.intervalDs)
                        .append('}');
            }
            sb.append(']');
        }

        sb.append(",\"tapCount\":").append(tapRing.size())
                .append(",\"tapTotal\":").append(tapTotal)
                .append(",\"tapFrames\":[");
        boolean first = true;
        for (TapRecord r : tapRing) {
            if (!first) sb.append(',');
            first = false;
            sb.append(canTapJsonLine(r));
        }
        sb.append("]}");

        sb.append(",\"power\":");
        if (powerLive == null) {
            sb.append("null");
        } else {
            sb.append("{\"wallMs\":").append(powerLiveAtMs)
                    .append(",\"state\":").append(powerLive.state)
                    .append(",\"stateName\":");
            appendJsonString(sb, powerLive.state >= 0 && powerLive.state < Power.STATES.length
                    ? Power.STATES[powerLive.state] : String.valueOf(powerLive.state));
            sb.append(",\"wire\":").append(powerLive.wire)
                    .append(",\"profile\":").append(powerLive.profile)
                    .append(",\"acc\":").append(powerLive.acc)
                    .append(",\"door\":").append(powerLive.door)
                    .append(",\"adcRaw\":").append(powerLive.raw)
                    .append(",\"adcFilt\":").append(powerLive.filtered)
                    .append(",\"mv\":").append(powerLive.mv)
                    .append(",\"calValid\":").append(powerLive.cal)
                    .append('}');
        }

        sb.append(",\"blackbox\":");
        if (blackbox == null) {
            sb.append("null");
        } else {
            sb.append("{\"wallMs\":").append(blackboxAtMs)
                    .append(",\"faultPc\":").append(blackbox.faultPc)
                    .append(",\"faultLr\":").append(blackbox.faultLr)
                    .append(",\"busErrors\":").append(blackbox.busErrors)
                    .append(",\"events\":[");
            for (int i = 0; i < blackbox.events.size(); i++) {
                OpenFytProtocol.EventEntry ev = blackbox.events.get(i);
                if (i > 0) sb.append(',');
                sb.append("{\"upS\":").append(ev.uptimeS)
                        .append(",\"code\":").append(ev.code)
                        .append(",\"name\":");
                appendJsonString(sb, ev.name());
                sb.append(",\"arg\":").append(ev.arg).append('}');
            }
            sb.append("]}");
        }

        sb.append(",\"fytSignals\":[");
        first = true;
        for (FytRecord r : fytRing) {
            if (!first) sb.append(',');
            first = false;
            sb.append(fytSignalJsonLine(r));
        }
        sb.append("]}");
        return sb.toString();
    }

    public static String toHex(byte[] data) {
        return Hex.spacedUpper(data);
    }

    public static void appendJsonString(StringBuilder sb, String s) {
        sb.append('"');
        if (s != null) {
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                switch (c) {
                    case '"': sb.append("\\\""); break;
                    case '\\': sb.append("\\\\"); break;
                    case '\b': sb.append("\\b"); break;
                    case '\f': sb.append("\\f"); break;
                    case '\n': sb.append("\\n"); break;
                    case '\r': sb.append("\\r"); break;
                    case '\t': sb.append("\\t"); break;
                    default:
                        if (c < 0x20) sb.append(String.format(Locale.US, "\\u%04x", (int) c));
                        else sb.append(c);
                        break;
                }
            }
        }
        sb.append('"');
    }
}
