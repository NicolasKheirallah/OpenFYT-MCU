# Deliverable 5 — Android Audio Integration Report

## 1. Explicit absence determination (Audio HAL / AudioFlinger / AudioPolicy)

**No Android audio stack source exists in this repository or its bundled artifacts.**
Repo-wide search for `Audio HAL`, `AudioFlinger`, `audio_policy_configuration.xml`,
`AudioPolicyService`, audio focus internals, Bluetooth/USB audio stack, navigation/telephone/
notification mixing, microphone routing, codec/DSP/EQ/I2S produced only 12 matches (10 in
`android/src/org/openfyt/companion/ReverseDucking.java`, plus `docs/protocol.md:194` and
`docs/single-unit-runbook.md:24` — the latter two documentation notes).

- `android/OpenFYT-Companion.apk`: 22 entries, a single `classes.dex` (420,588 B), **no
  `lib/*.so`**, no policy XML. DEX strings contain only `android.media.AudioManager`,
  `AudioFocusRequest`, `OnAudioFocusChangeListener`.
- REA `inspect_android_package` returned `capability_unavailable` because
  `REA_JADX_MCP_JAR` is unset; DEX strings were read with `unzip`/`strings` (read-only).
- **The companion never writes Android stream volume** (`ReverseDucking.java:11`);
  `docs/protocol.md:140` states lowering volume is up to Android.
- Conclusion: OpenFYT sits as a **GPIO + 2-bit gain + serial control plane layered on the
  stock FYT vendor Android image**, which is not in this repo. HAL/AudioFlinger/routing
  findings are therefore `Unverified` and gated on `AIP-002` / `AND-010`.

### Stale APK / prior-audit correction

`android/OpenFYT-Companion.apk` (Dec 28 08:21) still contains
`Lorg/openfyt/companion/DrivingStateBridge` and `SOURCE_STALE_MS`, but
`DrivingStateBridge.java` was deleted in commit `acf9f67` and is absent from current HEAD
`android/src`. Prior conclusions in `docs/audit/notes/agent4-android.md` and derived
`docs/audit/2026-12-28/04-findings-register.md` (F-05, F-26) and
`05-improvement-backlog.md` (IMP-11, IMP-13) describing an automatic F1 06 bridge are
**stale**. Current HEAD: manual `F1 06` only (`MainActivity.java:791-794`); CAN reverse via
`F5 06` rules (`core.c:1607-1622`); `F1 02` thermal feed from `ThermalFeedService` with no
wakelock.

## 2. Complete MCU↔Android audio protocol catalog

Wire framing: `88 55`, `LEN_HI LEN_LO`, `PAYLOAD[1..300]`, XOR of length and payload
(`core.c:99-111,1258-1288`, `OpenFytProtocol.java:294-347`). `heard_in()` excludes
`F0`-`F6` and `EB` from trial liveness (`core.c:997-1007`).

### 2.1 Host (Android / stock FYT) → MCU

| Command | Meaning / audio effect | Anchor |
|---|---|---|
| `01 00 00` | Full state request; starts amp wait (`amp_due`/`amp_at`), lifts PA13 after 3 s unless silence wanted | `core.c:513-560`, `specifications/head-unit.md:85,135,138` |
| `01 00 01` | Soft off; mute + amp off together; ignored in reverse | `core.c:664`, `core.c:561-563` |
| `01 00 05` / `06` | Toggle user mute PB6 / lift mute (does not move PA13) | `core.c:589-712`, `specifications/head-unit.md:154` |
| `01 00 10`..`2C`, `01 01 11` | Audio source selection; reply `01 00 04 n` on change | `core.c:653-661,1143-1200` |
| `01 00 1C` | Call toggle (`01 00 00 10`/`11`, then source resume) | `core.c:677-684,629-634` |
| `01 00 30` / `76 n` / `A0` / `A1` / `A2` | PA13 lift / timed PA13 silence (10+100·(n-1) ms) / lift / stay silent after next interruption / silent now | `specifications/head-unit.md:128-130,157`, `core.c:194-201` |
| `01 00 52` / `53` / `54` | Key beep (0.1 s debounce) / beep off / on | `core.c:589-712`, `specifications/head-unit.md:90,156` |
| `01 00 56` / `57` | Amplifier off / on (saved) | `core.c:254-270`, `specifications/head-unit.md:132` |
| `01 00 62` / `63` | Antenna off / on (saved) | `core.c:206`, `specifications/head-unit.md:131` |
| `01 00 42` / `43` | Handbrake reporting off/on | `specifications/head-unit.md:133` |
| `01 AA 56` / `60` / `71` | Host up / host up + lift user mute / 2.9 s temp mute (PB6+PA13) | `specifications/head-unit.md:82,87,88,137`, `core.c:513-560` |
| `01 E7`, `0B 05 n`, `0C 00 01`, `7E`, `7F`, `06 20 n`, `06 23..26` | Status/gain 0..3/ignore physical reverse/shutdown delay/suspend delay/heartbeat/night window | `specifications/head-unit.md:99-122`, `core.c` |
| `0xF0` | Health/trial report (OpenFYT-only) | `docs/protocol.md:36` |
| `F1 00/01/04` | Policy read / set one byte / write all 24 B | `docs/protocol.md:62-81` |
| `F1 05` | Set or clear user mute (absolute command on extended firmware; legacy labeled toggle) | `docs/protocol.md:82`, `AudioControl.java:59-83` |
| `F1 06` | Host vehicle-state bridge (manual only at HEAD; 5 s lease `core.c:831-837,1890-1893`) | `MainActivity.java:790-794`, `OpenFytProtocol.java:433-434` |
| `F1 02` / `F1 03` | SoC temperature for fan / custom RGB | `docs/protocol.md:103-114` |
| `F2` | Live diagnostics snapshot, 70 B (`F2 01` + 68 B; +12 audio bytes at +56..69; `dig_in` bit3/PA13 +14 bits5/6/7) | `docs/protocol.md:155`, `audio.c:132-150`, `agent3-android-integration.md §2.4` |
| `F3` | Crash (`PC`/`LR`) and 24-entry event log | `docs/protocol.md:208`, `core.c:885-903` |
| `F4 02/08/09/0A/0B/0C`, `F4 12` | Settings save/read, audio trace/counters (`F4 09` up to 249 B, `F4 0A` 35 B), options set/get | `docs/protocol.md:253-299`, `audio.c:151-179` |
| `F5 00/06` | CAN status (5 s lease, `status_bits` bit5 = effective reverse) / CAN reverse rules | `core.c:831-837,1607-1622,1889-1956`, `docs/protocol.md:300` |
| `F6` | Intelligent Power Management (IPM) | `docs/protocol.md:317`, `power_mgr.h:13-25` |
| `EB 00 01` / `74` / `E4` | Bootloader handover / stock commands accepted-and-ignored (`core.c:1255`) | `agent5-reverse-engineering.md §4.2` |

### 2.2 Exact source command map (`core.c:653-661`)

| `01 00 xx` | Reported `01 00 04 n` | `01 00 xx` | Reported `n` |
|---|---|---|---|
| `10` | `00` (idle, `SOURCE_NONE=0x0E` internal) | `19` / `1F` | `09` |
| `11` / `12` | `02` / `01` | `1A` / `1B` | `15` / `0E` (**ignored during call**) |
| `14` / `15` | `04` / `05` | `23`..`26` | `20`..`23` |
| `17` / `1E` | `07` | `28`..`2C` | `41`..`45` |
| `18` | `08` (**ignored during call**) | `1C` | call toggle (not a source) |

No media application or physical input is inferred from a source number alone
(`specifications/head-unit.md:161`). Leaving idle for any source except `07` sends
`01 A1 02 5A` 0.1 s later; idle silences PA13 for 1.9 s (`:177`).

## 3. Gain selection and mute/quiet intersection

- `audio_gain()` priority (`audio.c:20-27`): `reverse_gain` > `call_gain` >
  `source_gain[7][2]` > common `0B 05` `Settings.gain`. Only the reported `01 00 04` value
  is matched; gain+1 encoding, 4 codes G0..G3 via `PF0`/`PF1`.
- **No Android stream-volume writes exist.** Muting is GPIO (`PB6` + `PA13`); Android
  volume/ducking is owned by the stock system. `ReverseDucking.java:37-66` requests
  `AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK` only in the foreground and only from the physical
  `dig_in` reverse bit (`AudioData.java:220-223`, `OpenFytProtocol.java:619`), so CAN/host
  reverse (`F5 00` status bit5) never triggers focus, and 2 s `F2` polling misses short
  reversals (`AIP-024`).
- Intersection matrix: `PB6` `mute_reason` 8 bits + `mute_more` 4 bits
  (`core.c:2049-2068`), `PA13` 10 `QUIET_*` causes (`core.h:213`, `audio.c:58-62`,
  `core.c:2101-2110`), `PB13` `AMP_*` gating (`core.c:2027-2043`). Reverse and call
  override source selection (`core.c:653-684`); `POLICY_REV_MUTE` silences parking tones
  and navigation in reverse (`docs/protocol.md:140`).

## 4. Android companion app audio behavior

| Class | Audio responsibility | Anchors |
|---|---|---|
| `AudioControl.java` | UI-thread command/ack state machine, `F1 05` absolute mute, generation/timeout checks | `:21,59-83,85-105` |
| `AudioData.java` | Options/profile merge, explanation strings, F2 timeline, "No/Factory/External amplifier" starting points (not measured), reverse bit | `:11-15,43-50,77-99,220-223` |
| `AudioScreen.java` | Gain/source/amp/mute UI; G0-G3 labels with no dB claim | `:73-81` |
| `DashboardScreen.java` | Live audio status display | `android/src/org/openfyt/companion/DashboardScreen.java` |
| `MainActivity.java` | Config transactions, readback/verification, backup/restore, manual `F1 06` | `:790-794,935-1028` |
| `OpenFytProtocol.java` | Framing/decoder, `FEATURE_NAMES[24]`, F1 06 encoding, reverse bit | `:44-69,294-347,367-396,433-434,619` |
| `PolicyScreen.java` | Policy byte editing/validation | `:155-174` |
| `ReverseDucking.java` | Foreground transient audio-focus request; no volume writes | `:11,37-66` |
| `SerialLink.java` / `FytServiceClient.java` | USB link, write queue, connection epoch invalidation | `SerialLink.java:329-351`, `FytServiceClient.java:21,62` |

## 5. Intermediate processing, duplication and efficiency opportunities

1. `F2` 70 B snapshot is polled on a cadence while `AudioScreen` also derives state from
   commands; unify snapshot scheduling and UI freshness (`AND-001`/`AIP-022`).
2. `AudioControl.health()` restart detection and USB write-queue generation/epoch
   invalidation can accept stale replies across connection changes (`AND-002`, `AND-007`,
   `REL-011` → `AIP-022`).
3. Profile save/restore performs multiple round trips; coalesce and read back policy +
   options (`AND-004` → `AIP-023`).
4. `F1 05` user mute and `AA 56`/`56` host-up semantics can conflict; guard (`AND-005` →
   `AIP-023`).
5. Reverse ducking uses physical `dig_in` only, not effective reverse; honor `F5 00`
   `status_bits` bit5 and faster `F2` state changes (`AND-003` → `AIP-024`).
6. Duplicated `QUIET_*`/`mute_reason` explanation strings vs live `F2` state (`AND-009` →
   `AIP-013`).
7. Android stream volume, focus policy, BT/USB/nav/phone mixing and microphone routing
   cannot be optimized here without the stock vendor image (`AND-010`/`AIP-002`).

## 6. Android integration proposals

`AND-001`..`AND-010` map to canonical `AIP-013`, `AIP-022`..`AIP-025`, `AIP-024`,
`AIP-002`, `AIP-036`; full registers in Deliverable 8.
