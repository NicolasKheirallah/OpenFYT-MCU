# Agent 9 — System Integration & Compatibility Audit (Audio Emphasis)

**Read-only investigation note. No production source, firmware, configuration, header, test or binary was modified.** The sole artifact created is this documentation note. All proposals below are design guidance requiring explicit approval by ID; nothing here authorizes a flash or a code change.

Repository: `OpenFYT-MCU` (working tree audited 2026-12-28). All `file:line` anchors refer to this working tree unless prefixed with a doc name. Evidence labels used by the repository itself: **[static]**, **[emulator]**, **[inferred]**, **[unknown]** (`docs/single-unit-runbook.md:5`, `docs/audio-board-validation.md:3`).

---

## 1. Executive findings

1. **One hardware baseline, many accepted tags.** The firmware behavior is derived from a single private stock image (`2026.07.21 17:25:34 NOR_53_L7870_N32P48F64_3G_E60_V:1.0_FYT`) observed in a machine model; no original image, schematic, vendor datasheet, or board measurement is in the repository (`docs/comparison.md:3,18-25`, `docs/provenance.md:8-9`, `specifications/head-unit.md:5`, `docs/audio-board-validation.md:3`). The repository explicitly warns: "A matching platform tag does not prove that your board is wired the same way" (`README.md:13`) and "A variant tag only lets the update be accepted. It does not add behavior specific to that variant, and only the `NOR` build was compared" (`docs/comparison.md:223`).
2. **No factory premium audio system is identified or distinguished anywhere in this repository.** A targeted search for Harman Kardon, Bowers & Wilkins, premium/OEM amplifier brands, aftermarket amplifier makes, external DSP models, EQ/crossover/subwoofer/speaker-layout controls found **zero** brand- or system-specific identifiers in code or docs. The only factory audio chain string in the repo is `tda7708_7708L(0)` / `dsp41` recorded for **one** physical unit (`docs/single-unit-runbook.md:23`). The Android app has generic starting points named `No amplifier`, `Factory amplifier`, `External amplifier` (`android/src/org/openfyt/companion/AudioData.java:77-99`, `AudioScreen.java:73`), which are timing/gain starting points, **not** brand-certified profiles and not evidence of an identical signal path. `docs/audio-checklist.md:67` explicitly lists codec/DSP/routing identification as an open item before EQ, balance, fader, crossovers, subwoofer, timing, limiting or microphone processing.
3. **Audio behavior is mostly common, with a small set of genuinely variant-dependent axes:** `PLATFORM_L6315` high-supply sound cut and disabled stock-settings import (`power_mgr.c:184,239,255-261`, `import.c:116`, `docs/user-guide.md:92-95`); `FEATURE_*` build exclusions (`parts.h:13-36`, `build.py:25,158-166`); 24-byte `Policy` and 24-byte `AudioOptions` overrides (`core.h:17-38,46-61`, `docs/protocol.md:120-149,280-296`); CAN vehicle flags from `F1 06` and `F5 06` rules (`core.h:74-76`, `core.c:831-837,1607-1650`, `audio.c:17-19`); and host command timing differences on L6315 (`docs/user-guide.md:97-108`).
4. **Existing compatibility guardrails are sound but incomplete for premium audio:** STOCK all-zero policy (`core.c:11-13`, `power_mgr.h:8`, `docs/power-management.md:19`), trial/CRC fallback (`board.c:694-740`, `docs/single-unit-runbook.md:146`), `--without` feature exclusion (`parts.h:11-12`), and staged read-only bring-up (`docs/single-unit-runbook.md:48-109`) protect stock behavior on the modeled board. What is missing is a **hardware identity gate**, a **read-only stock audio baseline**, **board/variant audio profiles**, and **explicit refusal of unverified premium/DSP audio paths**.
5. **Flash headroom matters for any abstraction work:** image size measurements and the 48,128 B release budget are documented in `docs/flash-budget.md:3,40-49` and `build.py:21,24,196-199`; any new capability descriptor must remain small or live in host/Android tooling.

---

## 2. Complete inventory: head units, MCU branches, board revisions, variant stamps, CAN/vehicle, Android assumptions

### 2.1 Supported / listed head-unit variants and evidence strength

| # | Variant / listing | Exact anchor(s) | Mechanism / tag | Evidence-backed support vs hypothesis |
|---|---|---|---|---|
| V1 | FYT `L7870` (`UIS7870SC`, `(63)6318`) with Nations `N32G031` 48-pin, 64 KiB flash, 8 KiB SRAM (`N32P48F64`), generic `NOR` branch | `README.md:3,13`; `docs/user-guide.md:11-21`; `docs/single-unit-runbook.md:20-24`; `specifications/head-unit.md:5-30` | Version `<date> NOR_53_L7870_N32P48F64_3G[_E60]_V:0.5_OpenFYT`; family `N32G031.Page0_5K.Flash64K.FYT.*.*` | **Evidence-backed (limited):** modeled against one stock `2026.07.21` image and installed once on one `1280x720` LVDS unit (`docs/single-unit-runbook.md:9-11`). Explicitly "not been validated on a head unit" for the current version (`README.md:12`) and "nothing here was measured on a board" (`docs/comparison.md:20`). Pin polarity/loads remain hypotheses (`specifications/head-unit.md:147-152,231`). |
| V2 | `L7870` branch `SHTU` | `README.md:104-109`; `docs/user-guide.md:19,45-56`; `build.py:207-223`; `bench.py:150-201` | `--variant SHTU` or `stamp-variant --variant SHTU` / `--match-stock`; family `N32G031.Page0_5K.Flash64K.FYT.SHTU.*`; version `SHTU_53_L7870_N32P48F64_3G[_E60]_V:0.5_OpenFYT` | **Tag acceptance only (hypothesis for behavior).** `docs/comparison.md:223`: no behavior specific to variant and only `NOR` compared; `docs/user-guide.md:11`: "Other branches can be stamped but have not been compared with their own stock firmware." |
| V3 | `L7870` branch `YIN` | `README.md:104`; `docs/user-guide.md:19,45`; `build.py:207-223` | `--variant YIN`; family `...FYT.YIN.*` | **Tag acceptance only.** Same caveat as V2. |
| V4 | `L7870` branch `AYI` | `README.md:104`; `docs/user-guide.md:19,45`; `build.py:207-223` | `--variant AYI`; family `...FYT.AYI.*` | **Tag acceptance only.** Same caveat as V2. |
| V5 | Any custom `L7870` branch | `docs/user-guide.md:19,51-56`; `bench.py:150-201`; `build.py:212-213` | `--variant <1..16 alnum/_>` or `--match-stock` copies stock family/product/`E60` | **Tag acceptance only**; no stock comparison. |
| V6 | `E60` 360-camera tag (orthogonal to branch/platform) | `README.md:104-115`; `docs/user-guide.md:39-43,51-56`; `docs/single-unit-runbook.md:15`; `build.py:151-155,241`; `bench.py:167,223-224`; `android/src/org/openfyt/companion/UpdateValidator.java:166-169` | `_E60` in version string; Android `com.syu.ms` checks for it when a 360 camera is configured [static] | **Tag acceptance + single-unit static observation.** Does **not** imply audio/pin differences; only camera-related Android behavior is documented. Mismatch warning gaps exist in older app releases (`docs/audit/engineering-audit-2026-12-27.md:494-515`). |
| V7 | `L6315` (`UIS7862`, TS10) with `N32G031` (`N32P48F64`) | `README.md:5`; `docs/user-guide.md:13,74-108`; `build.py:28-29,117-128,151-155,202-203,229-230`; `parts.h:26-29`; `target/n32g031/CHANGELOG.md:8` | `--platform L6315` defines `PLATFORM_L6315=1`; writes `mcuall6315.bin` container (`NEW` header + `N32` name) plus `Stm32ud.bin`; version `_53_L6315_N32P48F64[_E60]_V:0.5_OpenFYT`; updater `lsec6315update` | **Experimental, emulator only.** Modeled against one original `2022.11.17 15:09:47 NOR_53_L6315_N32P48F64_E60_V:1.0_FYT`; "has never run on such a head unit" (`docs/user-guide.md:76`). Behavioral deltas are known (V7 below). |
| V8 | `L6315` with `GigaDevice GD32E230` (`G23P48F64`) | `docs/user-guide.md:80-88`; `build.py:117-128` | `mcuall6315.bin` container lists only `N32`; updater refuses GD32 by version text [read from updater code, not tried] | **Explicitly unsupported — do not flash.** Hard identity exclusion. |
| V9 | `2000x1200` MIPI vs `1280x720` LVDS (`blen L10P8-LVDS_1280x720_JE_460_d_noint`) panel family | `docs/user-guide.md:23`; `docs/single-unit-runbook.md:14,22`; `bench.py:33-37` | USB package hygiene: copy only `Stm32ud.bin` + `lsec6318update`; forbidden `AllAppUpdateA13.bin`, `config.txt`, `rebootaftermcuupdate.txt` | **Single-unit [inferred] + static.** Display variant affects package choice, not implemented MCU audio behavior; no evidence of audio wiring difference. |
| V10 | Board revisions in general | `target/n32g031/README.md:129`; `docs/audio-board-validation.md:3,13`; `docs/single-unit-runbook.md:69,94` | Stage 1 photograph both sides of board and controller marking; Stage 3 find SWD pads by continuity; record board revision per bench capture | **[unknown] — no board revision IDs, PCB rev codes, schematics or connector pinouts exist in the repo.** |

**Older stock builds are behaviorally different:** `2026.06.08` (1 differing scenario), `2026.01.22` (10), `2025.10.10` (12); older builds cut panel and sound on a high supply, unlike the `2026.07.21` baseline (`docs/comparison.md:27-41`). Therefore even two `L7870/NOR/E60` units on different stock versions cannot be assumed to share audio supply behavior.

### 2.2 Variant stamp mechanism (exact data flow)

- `build.py:151-155,207-223`: `version_text()` and `variant_defines()` compose `IMAGE_FAMILY` (`0x200`, 64 B) and `VERSION_TEXT` (`0x280`, 128 B) in `app/image.c:3-11`; `version_text` pattern is `<UTC date> <BRANCH>_53_<PLATFORM>_N32P48F64[PLATFORMS[_3G]][_E60]_V:0.5_OpenFYT` with `PLATFORMS={'L7870':'_3G','L6315':''}` (`build.py:28`).
- `bench.py:150-201`: `stamp-variant` overwrites only `0x200..0x240` (family), `0x240..0x280` (product), `0x280..0x300` (version), refreshes `OFCK` length/CRC at `0x304..0x310` and trailing additive checksum; `--match-stock` copies family branch, product and `E60` from a stock `Stm32ud.bin`, refuses cross-platform matches (`bench.py:163-165`). **No code, constants, pin tables or policy are changed by stamping.**
- `bench.py:204-244`: `inspect-update` validates additive `0xFF` sum, family header, Cortex-M0 vectors, `OFCK`, `_L7870_`/`_L6315_` tag, `E60` warning, USB root files/forbidden files; warns on `_3G_` vs older 2023 stock (`bench.py:221-224`).
- `android/src/org/openfyt/companion/UpdateValidator.java:143,151-185`: advisory version/branch/E60 checks; `docs/audit/engineering-audit-2026-12-27.md:494-515` records a past gap where an E60 file could be offered to a non-E60 unit without warning.
- `build.py:158-166` / `parts.h:13-36`: `--without power,can,macros,audio-log` sets `FEATURE_*=0` (constant conditions, not `#if`), changes `F4 02` feature bits (`parts.h:31-36`) and behavior of `F5`/`F6`/`F4 06-0A`, but keeps `Settings` layout and core sound outputs (`parts.h:4-12`, `target/n32g031/README.md:52-59`).

### 2.3 CAN / vehicle protocol handling present in the repo

| Layer | Exact anchor | What it establishes |
|---|---|---|
| Physical link | `docs/user-guide.md:20-21`, `specifications/head-unit.md:30`, `board.c:402-431` | Host UART `USART1 PA9/PA10 115200 8N1`; CAN-box `USART2` (PA14 TX after SWC handover / PA15 RX) `1200`–`921600` bps, modes `8N1/8E1/8O1/8N2`, default `38400 8N1`; `0x67` baud, `E9` payload pass-through both ways. `board.c:565-576,597-611` manages PA14/PA15 Hi-Z/SWD/low-sleep policy. |
| Stock-equivalent framing | `core.c:1296-1317,1423-1483,1557-1655,1739-1799`, `docs/comparison.md:142-151` | 13 framing profiles (`core.h:63-68`, `docs/protocol.md:308`), auto-detect, CRC/damaged-frame checks, 6 ms batching default, optional `F5` filtering/rules, `0xFF` auto-ACK. No vehicle-protocol behavior inside the MCU was proven for stock (`docs/comparison.md:47-55,151`). |
| `F5` extension (opt-in, off by default) | `core.h:70-81`, `core.c:1042-1106,1607-1650,1889-1956`, `docs/protocol.md:300-313` | `CanConfig` header/profile/uart/auto-ack/flags (`CAN_FLAG_PA14_LOW_SLEEP=1`, `AUTO_BAUD=2`, `LIVENESS_REINIT=4`, `PDC_BEEP=8`, `WAKE_EXTI=16`, `STUCK_KEY=32`), 8 traffic filters, 6 signal/SWC rules (`CAN_SIG_REVERSE`, `ILLUM`, `HANDBRAKE`, `DOOR_DRIVER`, `SWC`, `PDC`), 5 s signal expiry, auto-baud probe, loopback test, bench injector/tap. |
| `F1 06` host vehicle bridge | `core.c:831-837,1890-1893,1008-1023`, `core.h:76`, `docs/protocol.md:86-98` | `F1 06 <flags> <speed_kmh> <illum_pct>`; `VEH_NIGHT=1`, `VEH_REVERSE=2`, `VEH_HANDBRAKE=4`, `VEH_DOOR_DRIVER=8`, `VEH_MOVING=16`, `VEH_ACC=32` (reserved); 5 s lease, echoed; drives RAP door event, moving interlocks, night lighting, reverse state. Stored `protocol`/`can_opt`/`61`/`7A` in stock have no confirmed behavior (`docs/comparison.md:50`, `specifications/head-unit.md:112`). |
| Named vehicle examples | `docs/power-management.md:71-82`, `docs/audit/2026-12-28/06-feature-preservation.md:39` | Raise CAN-box on 2011 Saab 9-5 NG CAN-managed RAP (`PWR_FLAG_RAP_CAN_ACC=0x02`), Toyota Raize CAN-box; **no undocumented Saab/Raize CAN IDs or payloads assumed**; door state only via `F1 06` or user-configured `F5 06` rules. |
| Unreproduced stock commands | `README.md:45-56`, `docs/comparison.md:45-62` | ~140 host key request `(group,code)` pairs in `01 01`–`01 04`, `01 0A`; stored-mode branches on `7/11/22/23-28` with unconfirmed meaning; `01 07 20/30`, `01 38 50/60`, `74`, `E4`; "It is not known which of these your Android system or car uses." |

### 2.4 Android version / firmware assumptions

| Assumption | Exact anchor | Status |
|---|---|---|
| Companion targets `minSdkVersion=26` (Android 8.0), `targetSdkVersion=35` (Android 15); built with JDK 21 + SDK platform 35 / build-tools 35.0.1 | `android/AndroidManifest.xml:1-5`, `android/README.md:105`; `android/build.sh:76` (`d8 --min-api 26`) | Static build contract; Android 12–15 compatibility noted as needing regression in `docs/audit/2026-12-28/06-feature-preservation.md:36`. |
| Android 10+ shared Download folder required because `com.syu.ms` cannot read app-private files; Android 13+ USB permission receiver flag; Android 14+ background `specialUse` FGS restrictions | `android/README.md:161`, `android/src/org/openfyt/companion/Staging.java:22-23`, `android/src/org/openfyt/companion/SerialLink.java:155`, `AndroidManifest.xml:8-9,42-57`; `docs/audit/notes/agent4-android.md:309,342` | Static/platform analysis; no full Android-version matrix tested on head units. |
| Stock FYT `com.syu.ms` service must exist, expose `app.ToolkitService`, `/dev/ttyS2`, handshake `01 AA 60`/`56` and `EB 00 01`, and optional `E60` marker; Route B uses main-module command `27` args `{3,0,0}` | `docs/storage.md:48-50`, `target/n32g031/bench.py:39-50,501-528,553-594`, `android/src/org/openfyt/companion/FytServiceClient.java:21,62,133,224`, `docs/single-unit-runbook.md:63-90,183` | One-unit baseline [static] + UART [emulator]; Route B IPC path never tried on hardware (`docs/single-unit-runbook.md:31`, `docs/storage.md:50`). |
| L6315 Android app cannot learn/use 18 free steering keys (24 fixed functions on `01 11`–`01 1D`, `01 80`–`01 8A`); companion refuses L6315 update files | `docs/user-guide.md:76,101,108` | Documented behavioral gap, emulator-derived. |
| Stock Android audio policy, codec/DSP driver, OEM amplifier control service, EQ/balance/fader/subwoofer controls | `docs/audio-checklist.md:67` | **Absent / unknown.** No package, service, audio-policy XML or vendor HAL inspected in this repo. |

---

## 3. What varies by board/variant in the audio path — and what is common

### 3.1 Single pin/register map used for every build (`board_l7870.h`, `board.c`, `parts.h`)

`board_l7870.h:6-26` defines raw MMIO bases (`GPIO`, `RCC`, `FLASHC`, `UART1/2`, `DMA`, `ADC`, `TIM3/6/8`, `PWR`, `IWDG`, `AFIO`, `EXTI`, `REMAP`, `NVIC`, `SCB`); `:28-35` defines ports `A/B/C/F` and pin numbers. There is **no alternate pin map, no `#ifdef PLATFORM_L6315` in `board.c`, and no board-revision table** — `board.c:4` always includes `board_l7870.h`. Every audio-relevant pin is inferred from one stock image (`specifications/head-unit.md:147-152`; `board.c:1-3`):

| Signal | Pin / register | Source anchor | Audio role |
|---|---|---|---|
| Sound enable | `PB6` (`PIN_UNMUTE=6`) held low until host up | `board_l7870.h:33`; `board.c:577-591`; `core.c:2067`; `specifications/head-unit.md:20,135` | PB6 gating; high = sound enabled |
| Audio mute / PA13 debug window | `PA13` (`PIN_SPARE=13`), high = silent, released/SWD for first 10 s | `board_l7870.h:34`; `board.c:30,304-306,319,352-353,588-589`; `core.c:2106-2110`; `specifications/head-unit.md:27,142` | Hardware mute; weak pull-up assumption unmeasured |
| Amplifier enable | `PB13`, active high, follows saved `LINE_AMP` | `board.c:577-583`; `core.c:1959-1972,2028-2043`; `specifications/head-unit.md:28,138` | External/OEM amp turn-on |
| Antenna supply | `PB7`, active high, saved `LINE_ANTENNA` | `board.c:582`; `core.c:206,139`; `specifications/head-unit.md:28` | Radio antenna / amp-related supply |
| Gain bits | `PF0`/`PF1` (`PIN_GAIN0=0`, `PIN_GAIN1=1`), written atomically as a pair | `board.c:79-90,587`; `core.c:2111-2114`; `specifications/head-unit.md:22` | G0–G3 hardware gain code; **direction and dB unverified** (`docs/audio-checklist.md:65`) |
| Buzzer / IR | `PA12` buzzer, `PA11` IR, shared `TIM6`; IR priority | `board_l7870.h:34`; `board.c:592-596,638-653`; `specifications/head-unit.md:25`; `docs/audio-checklist.md:30,46` | Beeps can sound while muted (`specifications/head-unit.md:56`) |
| Reverse / handbrake / illumination inputs | `PB2` reverse active low, `PB10` handbrake high=on (open reads on), `PB11` probably headlight active low | `board_l7870.h:31`; `board.c:537-543`; `specifications/head-unit.md:11-12,29` | Reverse mute, PDC, safety interlocks |
| Host / CAN UART | `PA9`/`PA10`, `PA14`/`PA15` | `board.c:402-431,565-576,597-611`; `specifications/head-unit.md:26` | All host commands, CAN vehicle flags |
| ADCs | `PA1` supply, `PA3` light/PA10 wake arm, `PA0/PA2` panel, `PA4` knob, `PA6/PA7/PB0/PB1` steering | `board.c:380-398,537-559`; `specifications/head-unit.md:14-17` | Low/high supply sound cutoff, crank mute |

**Board-revision risk:** `docs/audio-board-validation.md:3,11-26` states pin functions remain hypotheses until measured on the **specific board revision**; `board.c:345-361` writes four raw port setup arrays (`pupd`, `mode`, drive strength) with no vendor register header (`docs/audit/notes/agent7-architecture.md:94`, `docs/audit/2026-12-28/04-findings-register.md:32`).

### 3.2 Compile-time and settings-level axes

| Axis | Exact anchor | Variant-dependent audio effect |
|---|---|---|
| `PLATFORM_L6315` | `parts.h:26-29`; `build.py:223`; `power_mgr.c:184,239,255-261`; `core.h:14-15`; `import.c:116`; `docs/user-guide.md:92-95`; `target/n32g031/tests/platform_test.py:42-63` | **Real audio behavior difference:** `c->low` also set on **high** supply (`>=168` for 0.5 s, recovers `<=162` for 1.2 s), which cuts panel and sound (`PB6`) and blocks flash saves; stock settings **not imported**; `core_test.c:2415-2434` and `platform_test.py` assert this. L7870 has no high limit. |
| `FEATURE_POWER`, `FEATURE_CAN`, `FEATURE_MACROS`, `FEATURE_AUDIO_LOG` | `parts.h:13-36`; `build.py:25,158-166`; `target/n32g031/README.md:52-59`; `docs/audit/notes/agent5-perf.md:111` | `audio-log=0` removes `F4 09`/`0A` timeline/counters but **keeps sound options**; `can=0` disables `F5` profiles/rules/auto-ack and forces `uart_mode=0` (`board.c:430`), but ordinary `E9` pass-through remains; `power=0` disables `F6`; `macros=0` disables `F4 06/07`. All zero behaves as stock; `F4 02` bits change (`parts.h:31-36`). |
| `Settings.policy` (24 B) | `core.h:17-38`, `core.c:11-13,37-50`; `docs/protocol.md:120-149` | All-zero default = stock (`0xFF` RGB only). Audio-relevant: `mute_lead_ds` (6), `unmute_lag_ds` (7), `flags` bit 4 `POLICY_AMP_ALWAYS_ON` (drives PB13 without `01 00 57`), bit 5 `POLICY_REV_MUTE` (mutes PB6 in reverse, **also silences parking tones and navigation**), `amp_on_ds` (17), `amp_off_ds` (18), `temp_mute_ds` (19), `beep_ms_10` (20). |
| `Settings.audio` (`AudioOptions`, 24 B) | `core.h:46-61`; `audio.c:7-32`; `core.c:1992-2001,2044-2047`; `docs/protocol.md:280-296` | All-zero = original. 7 `(source,gain)` slots, `call_gain`, `reverse_gain` (reverse precedence), `gain_mute_10ms`, `source_mute_10ms`, `amp_rest_ds`, `amp_start_ds`, `amp_warm_ds`, `reverse_lag_ds`, `AUDIO_*` flags. Gains are stored `+1`, values 0–3 → G0–G3 only; no dB labels. |
| `Settings.lines`, `mask`, `bits` | `core.h:116,128-130`; `core.c:204,254-270,692,694`; `import.c:80-100` | Saved `LINE_AMP=1`, `LINE_ANTENNA=2`, `LINE_HANDBRAKE=0x10`; `0A` bit 6 (`mask&0x40`) selects suspend vs full off; `0C` option bits. **Only 5 of 24 stock option bits are ever read** (`docs/comparison.md:52`). |
| Stock settings import | `import.c:7-11,80-131`; `board.c:678-692`; `docs/comparison.md:158`; `specifications/head-unit.md:222` | One-time import from `0x0800F000` area when OpenFYT area is blank: `lines`, `mask`, `bits`, `protocol`, `can_opt`, `tuple`, `backlight`, `gain` (limit 3), `threshold`, steering/panel/window. **Disabled on L6315** (`import.c:116`). Stock area left untouched for rollback. |
| Image presets | `preset.c:4-23`; `presets.py`; `target/n32g031/README.md:65-88` | Optional one-time `--settings` JSON can set policy/audio/power/can/macros at first start; `PRESET_REFUSED` reloads default settings. Not a board/variant detector. |

### 3.3 CAN vehicle flags and host command differences on the audio path

| Input | Exact anchor | Audio consequence |
|---|---|---|
| `audio_reverse(c)` = `c->reverse \|\| c->can_reverse \|\| (c->veh_host_flags & VEH_REVERSE)` | `audio.c:17-19`; `core.c:2009,2022,2044-2047`; `core.h:76` | Physical `PB2`, `F5 06` `CAN_SIG_REVERSE` rule (5 s TTL, `core.c:1898`), or `F1 06` bit 1 (5 s lease, `core.c:1890-1893`). Drives camera PC14/PA8, source/call suppression (`core.c:615-616,677-684`), and (if `POLICY_REV_MUTE`) PB6 reverse mute + `reverse_gain` + `reverse_lag` (`audio.c:22`, `core.c:2044-2047`). **Host or CAN reverse flags can therefore mute audio on a vehicle whose reverse wire is not connected.** |
| `F1 06` other flags | `core.c:831-837,1975-1977,1008-1009`; `core.h:76` | `VEH_NIGHT` affects lighting/night floor; `VEH_HANDBRAKE` affects RAP/vehicle interlocks (`core.c:211`, `power_mgr.c`); `VEH_MOVING`/speed blocks `EB 00 01` bootloader handover (`core.c:1174`) and `F6 0A` calibration / `F5 02` injection (`core.c:1054`, `core_test.c:2406`). |
| `F5 06` `CAN_SIG_PDC` / `CAN_FLAG_PDC_BEEP` | `core.c:1644-1646,1929-1933`; `core.h:71-74` | Boot-time parking-tone beeps on PA12 before Android is ready, gated by `(c->reverse || c->can_reverse)`; **hardware `POLICY_REV_MUTE` silences them** (`docs/protocol.md:140`). |
| Stock host audio commands | `specifications/head-unit.md:80-134,159-177`; `core.c:589-712,1143-1154,1185-1257` | `01 AA 60/56` host up & unmute, `01 AA 71` timed mute, `01 00 05/06` user mute, `01 00 30/52/53/54` silence/buzzer, `01 00 56/57` amp, `01 00 62/63` antenna, `01 00 10`–`2C` + `1C` source/call, `01 00 A0/A1/A2` mute lines, `0B 05 n` gain, `0C 00 01` ignore physical reverse, `7E 00 hi lo` shutdown hold, `0x76 n` short PA13 pulse. Two-stage gating: `power_table_held()` then `c->ready` (`core.c:651-690`). |
| OpenFYT host commands | `docs/protocol.md:36-339`; `core.c:799-853,920-996,1011-1106,1133` | `F0` health, `F1 00..06` policy/mute/vehicle bridge/temp/RGB, `F2` 70 B diag incl. 12 B `audio_diag` (`audio.c:132-150`), `F3` black-box incl. `EVT_AMP`/`EVT_MUTE`, `F4 01..0C` incl. `09` audio trace, `0A` audio counters, `0B` audio options read, `0C` audio options write, `F5 00..09` CAN, `F6 00..0C` power. Protocol versioning policy: trailing-append only on `F0`/`F2`/`F4 05`, semantic changes bump version byte (`docs/protocol.md:335-339`). |
| L6315 host-command / host-service gaps | `docs/user-guide.md:97-108` | 24 fixed steering functions via `01 11`–`01 1D` and `01 80`–`01 8A` vs OpenFYT 18 free keys `35/36/34` (incompatible with that unit's Android app); PC14 off 30 s vs 0.6 s; PC13 light at ignition off with `0C 0F 01` differs; ignition-back-during-suspend behavior differs; fan PC15 at start ON vs OFF; extra replies to `32`, `06 23`–`26`, `C6`. **No audio-specific command gap is documented, but no L6315 hardware capture exists.** |

### 3.4 Common vs variant-dependent summary

| Audio behavior | Classification | Anchor |
|---|---|---|
| PB6/PA13 mute, PB13 amp, PB7 antenna, PF0/PF1 gain, PA11/PA12 buzzer pin assignment | **Common across all current builds** (single `board_l7870.h`; board wiring still unverified) | `board_l7870.h:28-35`, `board.c:577-654` |
| Stock timing constants (`AMP_DELAY=6500`, `T_UNMUTE=900`, `T_AMP_FREE=4500`, `T_AMP_OFF=90`, `T_SOUND=3000`, etc.) | **Common** | `audio.h:7`, `core_internal.h:19-36`, `specifications/head-unit.md:46-58,135-143` |
| Source map, call/idle/reverse notices, two-stage command gating | **Common** (unless L6315 host app uses older steering protocol) | `core.c:638-712,1143-1154`, `specifications/head-unit.md:159-177` |
| High-supply sound cut and no stock-settings import | **L6315 only** (`PLATFORM_L6315`) | `power_mgr.c:239-261`, `import.c:116`, `docs/user-guide.md:92-95` |
| `FEATURE_*` extended diagnostics, CAN rules, power profiles, macros | **Build-time variant** (excluded parts behave as zero settings) | `parts.h:13-36`, `target/n32g031/README.md:52-59` |
| `policy`/`audio` options, `lines`/`gain` saved or imported, `F1 06`/`F5 06` vehicle flags | **Per-unit configuration**, not per-branch behavior | `core.c:799-853`, `audio.c:7-32`, `import.c:80-113` |
| Variant stamp (`NOR`/`SHTU`/`YIN`/`AYI`/custom, `E60`, `_3G_`) | **Updater/Android acceptance tag only; zero audio behavior** | `build.py:151-155,207-223`, `bench.py:150-201`, `docs/comparison.md:223` |

---

## 4. Factory audio systems named in the mission — explicit negative finding

**Statement of fact:** A search across the working tree (`README.md`, `docs/`, `specifications/`, `target/`, `android/src/`, `android/test/`, `android/README.md`, `CHANGELOG.md`) found **no identifier, string, constant, profile, CAN decoder, service binding, gain table, or documentation** for **Harman Kardon**, **Bowers & Wilkins**, brand-specific "standard OEM" audio, aftermarket amplifier brands, or external DSP models. No code distinguishes them. **Do not assume identical signal paths or claim support for any of them.**

What *does* exist, and its limits:

| Mission category | What the repo contains | What it does **not** establish |
|---|---|---|
| Standard OEM (factory amp through head unit) | Generic `Factory amplifier` starting point in `AudioData.java:78-99` (zero audio options; preserves `POLICY_AMP_ALWAYS_ON` if already set); PB13 `AMP_CON` inferred from host `01 00 56/57` (`specifications/head-unit.md:28,138,151`); saved `LINE_AMP` imported from stock (`import.c:82,99`); one unit's `tda7708_7708L(0)` / `dsp41` string (`docs/single-unit-runbook.md:23`) | Which pins feed the amp, whether PB13 enables it, whether the amp uses a separate bus/I2S/serial control, polarity, turn-on pop timing, gain mapping, speaker layout, or OEM EQ curve |
| Harman Kardon | **Nothing.** No string, no profile, no CAN ID, no service name | Any compatibility, wiring, amp control, or signal path |
| Bowers & Wilkins | **Nothing.** No string, no profile, no CAN ID, no service name | Any compatibility, wiring, amp control, or signal path |
| Aftermarket amplifiers | Generic `External amplifier` starting point (`AudioData.java:80-82,90-96`, `AudioScreen.java:73`): `gain_mute=5` (50 ms), `amp_rest=20` (2 s), `mute_lead_ds=5`, `amp_on_ds=10`, `amp_off_ds=5`, sets `POLICY_AMP_ALWAYS_ON`; warnings in `AudioData.java:129-145` | No aftermarket brand/interface support; "starting points, not measured values" (`AudioData.java:77`); amp-remote polarity and current draw unmeasured (`docs/audio-board-validation.md:15-21`) |
| External DSPs | **No DSP control protocol in this repo.** `dsp41` is only an Android-reported audio chip string on one unit (`docs/single-unit-runbook.md:23`); `docs/audio-checklist.md:67` explicitly defers codec/DSP/routing identification | EQ, balance, fader, crossovers, subwoofer, time alignment, limiting, mic processing, or DSP control buses |

### Evidence required to characterize each system

| System | Required evidence before any profile or claim |
|---|---|
| Standard OEM / factory amp | Physical board revision + amp IC/silkscreen and connector pinout; measured PB13→amp-enable relationship and polarity; measured PF0/PF1 gain order/dB on a known load (`docs/audio-board-validation.md:17-22`); stock UART capture of `01 00 56/57`, `0B 05`, `01 00 10`–`2C`, `01 AA 60/56` on cold start/ignition off/wake; stock Android `com.syu.ms` audio policy and volume curves; speaker layout (channel count, front/rear/sub, impedances); any OEM amp CAN messages / fault or mute lines; stock baseline EQ/DSP settings (if any). |
| Harman Kardon | All of the above **plus** HK-specific amplifier/DSP module identification, its control bus (CAN LIN/I2C/UART/other) and message IDs from a **captured** vehicle or authorized documentation, HK gain/volume-code semantics, speaker/tone-generator layout, and confirmation that PB6/PA13/PB13/PF0/PF1 actually connect to the HK chain on that board revision. |
| Bowers & Wilkins | Same as Harman Kardon, with B&W-specific amp/DSP identification, control messages, gain codes, host audio policy (e.g. separate EQ/sound-mode service), and speaker layout. |
| Aftermarket amp | Amp model, remote-turn-on input type/voltage/current, PB13 polarity and signal polarity, gain-code ordering/dB, pop-free start/stop delays measured on the actual amp (`docs/audio-board-validation.md:20-22`), head-unit preamp output voltage/clipping/noise, and whether a high-to-low converter or DSP sits between. |
| External DSP | DSP model and control interface, whether it consumes speaker-level or line-level/preamp outputs, whether its own turn-on/mute/eq state is controlled by Android or CAN, input gain/sensitivity, speaker layout/crossover/time-alignment, and stock audio policy ownership. **Do not implement EQ/crossover/subwoofer controls until this is known** (`docs/audio-checklist.md:67`). |

---

## 5. Proposed common audio abstraction layer & capability-detection strategy

Design goal: preserve stock behavior across all variants and **fail closed** rather than silently alter premium or unknown audio systems. All elements below are **proposals**, not implementations.

### 5.1 Hardware identity gate (before any audio-affecting profile)

Collect and bind identity using **existing read-only tooling** (`docs/single-unit-runbook.md:48-109`, `target/n32g031/README.md:125-133`):

1. **Stage 0/1 identity record:** full MCU version text (`E0` reply + Android info screen), family string at `0x200`/`0x2200`, product at `0x240`/`0x2240`, version at `0x280`/`0x2280`, SHA-256 of stock `Stm32ud.bin` and two SWD 64 KiB dumps, ADB props (`ro.fyt.platform`, `ro.fyt.mcu_type`, `ro.build.fingerprint`, `ro.build.display.id`, `ro.product.model`), `/dev/ttyS2`, `com.syu.ms` APK SHA-256 and markers (`01 AA 60`/`56`, `EB 00 01`, `E60`) via `bench.py adb-check --pull-apk` (`bench.py:553-594`, `docs/user-guide.md:128-140`), board photos + controller marking + panel ID.
2. **Hard identity excludes:** anything other than `N32G031` `N32P48F64` (`docs/user-guide.md:17-18,80-84`); `GD32E230`/`G23P48F64` must be refused, as `mcuall6315.bin` already attempts by version text (`build.py:117-128`). Platform tag `_L7870_` vs `_L6315_` must match stock (`bench.py:163-165`). Version/branch/E60 must match both directions (`UpdateValidator.java:151-185`).
3. **Board-profile key (host-side, not flashed blindly):** `(platform, branch, E60, controller marking, display panel ID, board-revision/silkscreen, stock version + SHA-256, audio chain string, amp/harness ID)`. **A matching platform/branch/E60 tag alone is never sufficient to unlock audio behavior** (`README.md:13`, `docs/comparison.md:223`).
4. **Unknown identity = deny:** if the key is not in a bench-verified profile registry, permit only read-only diagnostics and stock-equivalent zero policy/audio options; never auto-enable `POLICY_AMP_ALWAYS_ON`, `POLICY_REV_MUTE`, per-source gains, or any premium/DSP profile.

### 5.2 Read-only stock baseline capture

Before any replacement flash, on the exact unit and stock firmware (`docs/single-unit-runbook.md:111-136`, `docs/audio-board-validation.md:9-26`):

- **Digital:** passive UART capture (Stage 2, `bench.py inspect-capture --frames`, `docs/single-unit-runbook.md:73-90`); stock full-state `01 00 00` replies, `E0` version, gain `0B 05/06`, mute `01 00 05/06/A0/A1/A2`, amp/antenna `01 00 56/57/62/63`, source `01 00 04`, call `01 00 00 10/11`, buzzer `01 00 52/53/54`; stock Android volume/source/settings snapshot; passive `F5 01`-equivalent CAN tap on an OpenFYT bench build if needed (note `F5 01` is non-intrusive but requires a running OpenFYT image, so capture stock CAN traffic with an external passive CAN analyzer before flashing).
- **Analog/electrical:** the eight checks in `docs/audio-board-validation.md:15-24` (reset/startup; sleep/wake; all 16 ordered gain pairs 0–3; updater handover; amplifier sequence via `audio-test --step`; gain/source mutes at 0/50/200 ms; shared TIM6 beep/IR timer; flash interference). Record board revision, amplifier/harness, policy bytes, supply/load, probe type and sampling interval; ≥3 cold starts; compare against stock (`docs/audio-board-validation.md:13`).
- **Stock model comparator:** `python3 target/n32g031/tests/compare.py <openfyt.bin> "$STOCK_HEX" --only 'sound:'` plus the C/scenario/Python/Android suites (`docs/audio-checklist.md:91-101`, `CMakeLists.txt:83-168`).
- **Explicitly resolve open checks:** PB13/PA13/PB7/gain-line released-pin bias, amplifier polarity and turn-on/off noise, PA13 SWD-probe bias, gain direction/dB, idle current, and amp fault/current/temperature feedback (`docs/audio-checklist.md:47,65-66`, `docs/audio-board-validation.md:17-26`, `specifications/head-unit.md:231`).

### 5.3 Capability descriptor and per-variant profiles

Proposed `AudioCapabilities` descriptor (host-side registry plus minimal MCU-readable policy/options; **no new mandatory wire tokens** — see `docs/protocol.md:335-339`):

| Field | Source | Purpose / fail-safe |
|---|---|---|
| `identity_key`, `stock_version_sha256` | Stage 0/1/3 | Bind profile to one bench-verified board; unknown ⇒ read-only stock-equivalent only |
| `platform`, `branch`, `e60`, `controller` | `image.c:3-11`, `bench.py:150-244` | Updater acceptance + coarse gating; **not** proof of wiring |
| `audio_chain`, `amp_type`, `dsp_type`, `speaker_layout` | Board inspection / bench | `unknown` until measured; premium brands are never inferred from tags |
| `pin_verified` bitmask (PB6, PA13, PB13, PB7, PF0/1, PA11/12) | `docs/audio-board-validation.md:15-24` | Unverified pins are not driven in non-stock profiles |
| `gain_direction_verified`, `gain_db[4]` | Gain ordered-pair measurement | Keep G0–G3 labels until measured (`docs/audio-checklist.md:65`) |
| `stock_policy`, `stock_audio_options`, `stock_lines`, `stock_gain` | `F1 00`, `F4 0B`, `F4 08`, `import.c` | Baseline for diffing and rollback; preserve `LINE_AMP`/`LINE_ANTENNA`/`LINE_HANDBRAKE` |
| `vehicle_flags_supported`, `can_reverse_source` | `F1 06`, `F5 00/03`, CAN tap | Explicitly choose physical PB2 vs CAN `F1 06`/`F5 06` reverse before `POLICY_REV_MUTE` |
| `feature_bits` | `F4 02` (`parts.h:31-36`) | Detect whether `audio-log`, `can`, `power`, `macros` exist in image |

Profiles (each gated by identity + stock baseline):

- `STOCK_EQUIVALENT` (default for every unit): all-zero `Policy` and `AudioOptions`, stock line settings preserved/imported where supported; no new behavior.
- `L7870_NOR_BASELINE`: the single compared configuration; still requires per-board electrical checks.
- `L7870_TAG_STAMPED` (`SHTU`/`YIN`/`AYI`/custom/`E60`): same code as baseline; **no audio profile change from the tag**; must capture own stock baseline before any opt-in.
- `L6315_N32_EXPERIMENTAL`: high-supply sound cut (`PLATFORM_L6315`), no stock import, L6315 host/service gap acknowledgment; bench-only.
- `L6315_GD32`: **refuse**.
- `OEM_GENERIC`, `AFTERMARKET_AMP_GENERIC`, `EXTERNAL_DSP_GENERIC`, `HARMAN_KARDON`, `BOWERS_WILKINS`: **blocked placeholders**; no shipped parameters until §4 evidence is supplied and reviewed. Generic `Factory amplifier`/`External amplifier` in `AudioData.java:77-99` remain advisory starting points with warnings, not capability claims.

### 5.4 Fail-safe defaults

1. All-zero `Policy` (`core.c:11-13`) and all-zero `AudioOptions` (`core.h:46-61`, `audio.c:7-32`); `settings_default()` keeps backup values (`core.c:26-34`).
2. Keep PA13 10 s SWD window (`board.c:30,352`), startup CRC (`board.c:714-718`), trial rollback (`board.c:733,832-848`), crash-streak bootloader handover (`board.c:698`), and stock settings area untouched (`docs/comparison.md:157`, `specifications/head-unit.md:222`).
3. `POLICY_REV_MUTE` (bit 5) **off** by default because it silences parking tones and navigation (`docs/protocol.md:140`, `docs/user-guide.md:187`); do not infer gain ordering or apply "louder" gain codes (`docs/user-guide.md:187,208`, `docs/audio-checklist.md:65`).
4. Unrecognized board/profile ⇒ no flash beyond stock-equivalent images, no automatic `F1`/`F4 0C` writes, no amp-always-on (battery-drain warning `AudioData.java:132-133`).
5. Reverse Android ducking (`ReverseDucking.java:11-71`) stays optional/foreground-only, transient focus, never writes system volume (`docs/user-guide.md:187`), and is not used as a substitute for vehicle-specific DSP integration.

### 5.5 Staged validation (mapping to repository runbooks)

| Gate | Repository procedure | Audio exit criterion |
|---|---|---|
| G0 Identity & files | `docs/single-unit-runbook.md` Stage 0–1; `bench.py inspect-update`, `adb-check` | Exact controller/platform/branch/E60, stock SHA-256, `com.syu.ms` handshake markers; no GD32 |
| G1 Read-only baseline | Stage 2 passive UART; Stage 3 dual SWD dumps; `docs/audio-board-validation.md` bench plan; `docs/single-unit-runbook.md` Stage 4 stock update + full functional check (`:122`) | Stock audio baseline captured incl. gain direction, PA13/PB13/PB7 bias, amp sequence, reverse/call/source behavior, CAN reverse source |
| G2 Emulator equivalence | `docs/audio-checklist.md:91-101`, `CMakeLists.txt:83-168`; `compare.py --only 'sound:'`; `core_test` (`audio_regressions`, `audio_boundaries`, `amp_gate`, `audio_state`, `audio_history`, `sound_options`, `source_map`, `sound_and_lines`, `amplifier`, `muting`, `retained_sound`, `platform_supply`); `audio_compare_test.py`, `scenario_test.py`, `board_audio_test.py`, `feature_test.py`, `platform_test.py`, `build.py --without` matrix | Zero unintended stock diffs; pass all `FEATURE_*` and both platform builds; flash budget respected (`docs/flash-budget.md:3`) |
| G3 Profile approval | Explicit per-ID approval + `docs/single-unit-runbook.md` Stage 5 checklist (`:142-152`) | Only identity-bound profile enabled; no premium/DSP brand profile without §4 evidence |
| G4 Single-unit confirmation | Stage 6 (`:154-162`) + `docs/audio-board-validation.md` repeated ≥3 cold/sleep/wake cycles, `audio-test --step`, gain/source mute, shared timer, flash interference | Stock-equivalent audible behavior; no pops, no floating/back-powered lines, no amp-on battery drain; trial confirmed |
| G5 Restore & cross-variant | Stage 7 (`:164-168`) + failure table (`:170-185`) | Restore to exact stock version and re-run audio checks; record any variant-specific delta before generalizing |

---

## 6. Feature Preservation Matrix (audio-centric)

Classification legend (aligned with `docs/audit/2026-12-28/06-feature-preservation.md:3-8`, expanded for this mission):
**U** = Must remain unchanged; **O** = Can be internally optimized (same observable contract); **E** = Can be extended (opt-in only); **T** = Requires regression testing; **A** = Potentially affected; **I** = Requires further investigation; **ABSENT** = capability not present in this repository (cannot be "preserved" — either explicitly out of scope or blocked pending identification).

| # | Capability | Classification | Evidence (file:line / doc anchor) | Affected by / overlap | Specific regression test(s) from repo |
|---|---|---|---|---|---|
| 1 | **EQ** (graph/parametric, OEM tone shaping) | **ABSENT → I** | `docs/audio-checklist.md:67` open item: identify codec/DSP before implementing EQ; no EQ code in `core.c`/`audio.c`/`android/src` | COMP-003, COMP-005 | None exists; add only after codec/DSP identification and stock EQ baseline (`docs/audio-checklist.md:67`); **guard: no silent EQ change** |
| 2 | **Presets** — (a) image `--settings` / `preset.c` and (b) Android `No amplifier`/`Factory amplifier`/`External amplifier` + Policy OEM presets | **U / T** (OpenFYT-only; preserve exact semantics; no stock equivalent) | `preset.c:4-23`; `presets.py`; `target/n32g031/README.md:65-88`; `AudioData.java:77-99`; `AudioScreen.java:73`; `android/README.md:30` | COMP-004, COMP-009 | `n32g031-preset`, `n32g031-preset-image`, `CompanionTests.java` profile/merge cases (`docs/audio-checklist.md:41,58`); `F4 0B`/`F1 00` read-back after reset (`docs/audio-checklist.md:23,36`) |
| 3 | **Volume** — stock hardware gain G0–G3 (`0B 05 n`) + Android software volume | **U / E / T** | `core.c:1198-1199`; `core.h:46-61`; `audio.c:20-27`; `docs/protocol.md:286-288`; `docs/audio-checklist.md:65` | COMP-003, COMP-009 | `n32g031-core` (`sound_options`, `audio_regressions`, `sound_and_lines`); `docs/audio-board-validation.md:19` all 16 ordered gain pairs; `compare.py --only 'sound:'`; **gain direction/dB unverified** |
| 4 | **Amplifier control** — `01 00 56/57`, PB13, 6.5 s, mute lead/lag, amp always on, rest delay | **U / O / E / T** | `core.c:1959-1972,2028-2043,2102`; `audio.c:28-57`; `audio.h:7`; `docs/protocol.md:140-142,291-293`; `docs/comparison.md:107,172` | COMP-004, COMP-006, COMP-007; `agent7` IMP-01/03, `agent2` SM-02/05 | `audio_boundaries`, `amp_gate`, `audio_regressions`, `audio_state`, `audio_history`, `retained_sound`, `board_audio_test.py`, `audio_compare_test.py`, `docs/audio-board-validation.md:20-22` |
| 5 | **Speaker configs** (layout, balance, fader, crossovers, subwoofer, channel count) | **ABSENT → I** | `docs/audio-checklist.md:67`; `specifications/head-unit.md:22,231` (only PF0/PF1 2-bit gain) | COMP-005 | None exists; requires speaker-layout + DSP/codec evidence before any spec |
| 6 | **Routing / source selection** (`01 00 10`–`2C`, `1C`, idle notice `01 A1 50 05`, `01 A1 02 5A`) | **U / T** | `specifications/head-unit.md:159-177,191-194`; `core.c:615-634,653-660,676-684`; `docs/comparison.md:54,110,139` | COMP-006, COMP-007 | `source_map`, `playing`, `audio_boundaries`, `audio_regressions`, `scenario_test.py`, `compare.py --only 'sound:'` |
| 7 | **Bluetooth** (dedicated BT media/service control) | **ABSENT → I** | `specifications/head-unit.md:161` "No media application or physical input is inferred from a number alone"; source codes only; `docs/single-unit-runbook.md:24` records `BLINK_2161_V5.0_RELEASE` for one unit | COMP-005, COMP-006 | No BT-specific test; requires Android/BT stack + source-code mapping capture |
| 8 | **Navigation audio** (MCU has no nav command; Android focus + reverse-mute interaction) | **A / I / T** | `docs/protocol.md:140` (`POLICY_REV_MUTE` silences navigation through speakers); `ReverseDucking.java:11-71`; `docs/user-guide.md:187`; `docs/audio-checklist.md:64` | COMP-006, COMP-007; `agent4` AND-03/04 | Live Android focus tests with music, spoken nav, calls, pausing player, manual volume, focus denial, disconnect, foreground loss (`docs/audio-checklist.md:64`) |
| 9 | **Telephone / call** (`01 00 1C`, ignore `18`/`1B` in call, call held/resumed across panel) | **U / T** | `core.c:629-634,676-684`; `specifications/head-unit.md:177,191`; `docs/comparison.md:110` | COMP-006, COMP-007 | `source_map`, `audio_boundaries`, `audio_regressions`, `playing`, `scenario_test.py` |
| 10 | **Microphone** (mic routing, gain, echo/noise processing) | **ABSENT → I** | `docs/audio-checklist.md:67` explicitly defers microphone processing | COMP-005 | None exists; requires codec/DSP + mic hardware identification |
| 11 | **Steering wheel** (18 keys, 6 channels, learning, press/repeat/long, 8 macros; L6315 gap) | **U / O / T** | `specifications/head-unit.md:17,100-104`; `core.c:298-439,713-723`; `docs/comparison.md:131-140`; `docs/user-guide.md:76,101` | COMP-004, COMP-007; `agent7` IMP-15 | `n32g031-core` (`sound_and_lines`, `host_outputs`, `limits`), `n32g031-features`, `CompanionTests.java`, L6315 `platform_test.py` / `n32g031-supply-l6315` |
| 12 | **MCU integration** (`88 55` framing, `F0`–`F6`, CRC/trial/bootloader, `01 AA 60/56` handshake, stock settings import) | **U / O / T** | `docs/protocol.md:7-339`; `board.c:678-740,816-861`; `core.c:99-142,920-996`; `import.c:80-131`; `docs/comparison.md:153-165` | COMP-001, COMP-003, COMP-008, COMP-009; `agent7` IMP-08/09 | `n32g031-core`, `n32g031-import`, `n32g031-trial`, `n32g031-image`, `n32g031-integrity`, `n32g031-features`, `n32g031-bench`, `compare.py` (200 scenarios), `docs/single-unit-runbook.md` Stage 2/3/5/6 |
| 13 | **Vehicle configs** (`F1 06` 5 s lease, `F5 00..09`, `VEH_REVERSE`, CAN profiles 0–12, RAP CAN-ACC flag) | **A / E / T** | `core.h:63-81`; `core.c:799-853,1042-1106,1607-1650,1889-1956`; `docs/protocol.md:86-98,300-313`; `docs/power-management.md:71-82`; `docs/comparison.md:151` | COMP-006, COMP-007; `agent4` AND-01/03/04; `agent2` SM-04 | `n32g031-core` (`adapter_framing`, `adapter_load`, `adapter_filter`, `adapter_commands`, `adapter_extended`, `fallback_ack`, `door_counts_once`, `set_limits`, `can_status_reserved`), `n32g031-bus`, `n32g031-control`, `CompanionTests.java` CAN cases; bench CAN tap |
| 14 | **OEM amp compatibility** (generic factory amp signal path) | **A / I** (brand-specific: **ABSENT**) | `AudioData.java:78-99`; `docs/single-unit-runbook.md:23` (one unit's `tda7708_7708L(0)`/`dsp41`); `docs/audio-board-validation.md:3,15-24`; `specifications/head-unit.md:147-152` | COMP-001, COMP-002, COMP-005 | `docs/audio-board-validation.md:17-22` on the actual amp/harness vs stock; `board_audio_test.py`, `audio_compare_test.py`; **no Harman Kardon/B&W test exists or is claimable** |
| 15 | Buzzer / key beep (`PA12`, `01 00 52/53/54`, `76`, `AUDIO_*` flags, IR priority) | **U / E / T** | `board.c:638-653`; `core.c:271-298`; `docs/audio-checklist.md:30,46`; `specifications/head-unit.md:56,156` | COMP-004, COMP-007 | `docs/audio-board-validation.md:23-24`; `board_audio_test.py`; `core_test` (`sound_and_lines`, `audio_regressions`) |
| 16 | Antenna supply (`PB7`, `01 00 62/63`, 3 s hold) | **U / T** | `core.c:206,266,695`; `core_internal.h:29`; `specifications/head-unit.md:28,139` | COMP-002, COMP-007 | `core_test` (`sound_and_lines`, `amplifier`, `power_rules`), `docs/audio-board-validation.md:17-18` |

**Cross-cutting preservation guardrails:** (a) STOCK all-zero policy/pin timing is the hard invariant (`power_mgr.h:8`, `docs/power-management.md:19`, `docs/audit/2026-12-28/06-feature-preservation.md:44`); (b) no new mandatory handshake token (`docs/protocol.md:337-339`, `docs/audit/2026-12-28/06-feature-preservation.md:46`); (c) respect the 48,128 B image budget (`docs/flash-budget.md:3`, `build.py:24`); (d) no hardware-affecting change without `docs/power-bench-validation.md` / `docs/audio-board-validation.md` (`docs/audit/2026-12-28/06-feature-preservation.md:47`).

---

## 7. Proposals COMP-001 … COMP-010 (proposal register)

Every row below is a **design-only** register entry. Required register fields used consistently: `ID`, `Title`, `Priority / Category`, `Status / Gate`, `Overlaps / Maps from`, `Evidence anchors`, `Current state`, `Problem`, `Proposed change`, `Compatibility / safety guard`, `Verification / acceptance`, `Dependencies`, `Residual unknowns`.

### COMP-001 — Hardware identity and board-profile gate
| Field | Detail |
|---|---|
| Priority / Category | **P0 (C)** / Hardware Compatibility |
| Status / Gate | Proposal only; requires explicit approval; read-only collection first |
| Overlaps / Maps from | `agent7` IMP-08 / hardware compatibility 4/10 (`docs/audit/notes/agent7-architecture.md:443`); `agent6` REL-08 bench evidence; `AND-002` (`docs/audit/engineering-audit-2026-12-27.md:494-515`) |
| Evidence anchors | `README.md:12-17`; `docs/user-guide.md:11,74-84`; `docs/comparison.md:20-25,223`; `docs/single-unit-runbook.md:5,9-24,60-109`; `target/n32g031/README.md:125-133`; `build.py:151-155,207-223`; `bench.py:150-244,501-594`; `android/src/org/openfyt/companion/UpdateValidator.java:151-185` |
| Current state | Variant/branch/E60 tags accepted by `build.py`/`bench.py`/companion; no board-revision or audio-chain identity registry. |
| Problem | A matching tag does not prove wiring; `SHTU`/`YIN`/`AYI` and custom branches never compared against their own stock; L6315 `GD32E230` must never be flashed. |
| Proposed change | Define a host-side identity record and board-profile key (§5.1) populated from read-only Stage 0–3 data; require exact key match before any non-stock audio profile; hard-refuse GD32 and unknown identity. |
| Compatibility / safety guard | Tag match alone never unlocks audio behavior; unknown ⇒ stock-equivalent read-only; no production code or flash changes in this proposal. |
| Verification / acceptance | `bench.py inspect-update`, `inspect-apk`, `adb-check`, dual `inspect-dump`; `docs/single-unit-runbook.md` Stage 1/3 Go-No-Go; matrix test of all listed branches/E60/platforms incl. GD32 refusal. |
| Dependencies | COMP-002; `docs/single-unit-runbook.md` Stage 0–3 execution |
| Residual unknowns | All board revisions, connector pinouts, PCB silkscreen IDs, audio chain on every variant |

### COMP-002 — Read-only stock audio baseline capture
| Field | Detail |
|---|---|
| Priority / Category | **P0 (C)** / Hardware Validation |
| Status / Gate | Proposal only; bench authorization required per runbook step |
| Overlaps / Maps from | `docs/audio-checklist.md:31,64-67`; `agent7` IMP-09 bench plan; `agent6` REL-08 |
| Evidence anchors | `docs/single-unit-runbook.md:73-90,111-136`; `docs/audio-board-validation.md:9-26`; `docs/audio-checklist.md:91-101`; `docs/comparison.md:18-41`; `specifications/head-unit.md:147-152,229-234` |
| Current state | Only one stock build (`2026.07.21`) modeled; finding 31 (measure released PB13/PA13/PB7/gain bias, sleep current, wake transients) unchecked; gain direction/dB unknown. |
| Problem | Machine model cannot determine load, polarity, audibility or gain ordering; older stock builds differ on high supply; stock baseline per board is absent. |
| Proposed change | Capture §5.2 digital + analog baseline per identity key before replacement; store raw traces, stock SHA-256, policy bytes and measured gain/amp/PA13 values in a versioned bench record. |
| Compatibility / safety guard | Bench only, current-limited supply, isolated fixture; never drive an unknown/shared pin; compare with stock on same fixture; ≥3 cold/sleep/wake cycles; stop on unknown electrical limits. |
| Verification / acceptance | All 8 rows of `docs/audio-board-validation.md:15-24` with acceptance evidence; `bench.py inspect-capture`; `compare.py --only 'sound:'`. |
| Dependencies | COMP-001; Stage 2/3/4 pass |
| Residual unknowns | Amplifier polarity/fault feedback, gain dB/order, PA13 bias with probe attached, sleep/wake current, OEM EQ baseline |

### COMP-003 — Common audio capability abstraction and fail-safe defaults
| Field | Detail |
|---|---|
| Priority / Category | **P1 (H)** / Architecture + Compatibility |
| Status / Gate | Design proposal only; no MCU implementation authorized |
| Overlaps / Maps from | `agent7` IMP-08 (canonical register authority); `IMP-18` flash guard; `docs/audit/2026-12-28/06-feature-preservation.md` rows 15, 20–21, 25 |
| Evidence anchors | `core.h:17-38,46-61,63-76`; `core.c:11-13,26-50`; `audio.c:7-57`; `parts.h:11-36`; `docs/protocol.md:120-149,280-296,335-339`; `docs/audio-checklist.md:65-67`; `docs/flash-budget.md:3` |
| Current state | Audio decisions live in `core.c`/`audio.c` with global `Policy`/`AudioOptions`/`AudioLog`; zero defaults preserve stock; no capability descriptor. |
| Problem | Adding variant/premium profiles directly to GPIO/timing code risks silent changes to gain, mute, amp or DSP assumptions; flash budget and wire stability constrain MCU-side additions. |
| Proposed change | Introduce a read-only capability descriptor (§5.3) that gates policy/audio options; keep it host-side or minimal and additive; make unknown capability resolve to all-zero `Policy`/`AudioOptions` and no non-stock pin behavior. |
| Compatibility / safety guard | Preserve `Settings` layout, `F0`–`F6` wire payloads, `F4 02` bit meanings, trail-only telemetry additions (`docs/protocol.md:337`), PA13 10 s SWD window, trial/CRC; no EQ/speaker/DSP processing without §4 evidence. |
| Verification / acceptance | `n32g031-core`, `n32g031-features`, `feature_test.py`, `n32g031-image`, `build.py` both compilers + `--without` matrix, `compare.py --only 'sound:'`, flash-budget check. |
| Dependencies | COMP-001, COMP-002, COMP-004; `IMP-18` size guard |
| Residual unknowns | Whether any MCU-side descriptor is needed at all vs host-side profile registry; actual codec/DSP identity |

### COMP-004 — Per-variant audio profiles and build/platform boundary
| Field | Detail |
|---|---|
| Priority / Category | **P1 (H)** / Variant Compatibility |
| Status / Gate | Design proposal only |
| Overlaps / Maps from | `IMP-08`; `docs/audit/2026-12-28/06-feature-preservation.md` row 27; `agent5` `--without` variants |
| Evidence anchors | `parts.h:13-36`; `build.py:25,158-166,207-223`; `power_mgr.c:184,239,255-261`; `import.c:116`; `docs/user-guide.md:74-108`; `docs/comparison.md:223`; `target/n32g031/tests/platform_test.py:28-63`; `core_test.c:2415-2434` |
| Current state | Real behavioral platform divergence only on `PLATFORM_L6315` (high-supply sound cut, no stock import); `FEATURE_*` exclusions affect `F5`/`F6`/`F4 06-0A`; variant stamps are strings. |
| Problem | Operators can conflate tag acceptance with board compatibility, or apply `SHTU`/`E60` tags expecting audio differences. |
| Proposed change | Formalize the §5.3 profile list, explicitly mark tag-stamped branches as behaviorally identical to their compiled platform until a per-board baseline exists; keep L6315 experimental and GD32 refused; document `FEATURE_*` audio impact per build. |
| Compatibility / safety guard | Never change audio behavior from a version string stamp; zero-policy remains stock across all profiles; preserve `platform_test.py` assertions. |
| Verification / acceptance | `n32g031-supply-l7870` and `n32g031-supply-l6315`; `platform_test.py` (files/supply/other_platform); `feature_test.py` per `--without` config; `bench_test.py` stamping tests. |
| Dependencies | COMP-001, COMP-002 |
| Residual unknowns | Any hidden branch-specific stock differences in `SHTU`/`YIN`/`AYI` firmware |

### COMP-005 — Factory/premium audio system evidence gate
| Field | Detail |
|---|---|
| Priority / Category | **P0 (C)** / Feature Safety |
| Status / Gate | **No implementation permitted** until §4 evidence reviewed and approved by ID |
| Overlaps / Maps from | `docs/audio-checklist.md:67`; `docs/audit/2026-12-28/06-feature-preservation.md` row 14 (OEM amp) |
| Evidence anchors | `docs/single-unit-runbook.md:23`; `AudioData.java:77-99`; `AudioScreen.java:73`; `docs/audio-checklist.md:65-67`; `specifications/head-unit.md:22,231`; full-repo negative search for Harman/Bowers/DSP/EQ |
| Current state | No brand- or system-specific audio identification anywhere; only generic `Factory amplifier` / `External amplifier` starting points and one unit's `tda7708_7708L(0)` / `dsp41` string. |
| Problem | Silent assumption of identical signal path could break premium amps/DSPs, alarm tones, or speaker protection; no EQ/crossover/mic processing can be safely specified. |
| Proposed change | Establish §4 evidence checklist as a mandatory gate for any Harman Kardon, Bowers & Wilkins, standard-OEM, aftermarket-amp or external-DSP profile; keep brand profiles as blocked placeholders; require explicit board/wire/amp IC/CAN/gain-code/host-policy/speaker-layout documentation before design. |
| Compatibility / safety guard | No claim of support, no default profile change, no gain/EQ/DSP writes for unverified systems; retain G0–G3 labels until gain direction measured. |
| Verification / acceptance | Completed evidence package per system + bench comparison against stock on that exact system (`docs/audio-board-validation.md:13-24`); review sign-off. |
| Dependencies | COMP-001, COMP-002, COMP-003 |
| Residual unknowns | Everything about Harman Kardon, Bowers & Wilkins, brand-specific OEM amps, aftermarket amps, external DSPs on these head units |

### COMP-006 — CAN/vehicle flag and host-command audio contract
| Field | Detail |
|---|---|
| Priority / Category | **P1 (H)** / CAN + Host Integration |
| Status / Gate | Design proposal only |
| Overlaps / Maps from | `agent4` AND-01/03/04/F1 06 bridge; `agent2` SM-04, SM-06; `docs/audit/2026-12-28/06-feature-preservation.md` rows 13–14, 26 |
| Evidence anchors | `core.h:70-81`; `core.c:615-637,831-837,1008-1023,1607-1650,1889-1956,1975-1977`; `audio.c:17-19`; `docs/protocol.md:86-98,140,300-313`; `docs/power-management.md:71-82`; `docs/user-guide.md:187,276-277`; `docs/comparison.md:47-55,151` |
| Current state | `audio_reverse()` accepts physical PB2, `F5 06` CAN rule, or `F1 06 VEH_REVERSE`; 5 s expiry; `POLICY_REV_MUTE` silences parking tones/navigation; stock MCU vehicle-protocol logic unconfirmed. |
| Problem | Vehicle flag sources can silently change reverse mute/gain and silence alerts; stale or wrong CAN rules can leave audio muted; stock command coverage is incomplete (~140 codes, `74`/`E4`). |
| Proposed change | Document and gate reverse-source selection per board profile; require explicit opt-in for `POLICY_REV_MUTE` and `F5 06` `CAN_SIG_REVERSE`; preserve 5 s lease/TTL and moving interlocks; keep `F1 06`/`F5` wire layouts unchanged; record unreproduced stock commands as open. |
| Compatibility / safety guard | Fail closed to physical reverse if CAN source unverified; never enable mute-in-reverse by default; keep 5 s expiry so stale flags cannot permanently mute audio. |
| Verification / acceptance | `core_test` (`adapter_framing/filter/extended`, `fallback_ack`, `door_counts_once`, `can_status_reserved`, `audio_regressions`, `audio_boundaries`), `n32g031-bus`, `n32g031-control`, live Android focus test (`docs/audio-checklist.md:64`), CAN tap on target vehicle. |
| Dependencies | COMP-001, COMP-002, COMP-003 |
| Residual unknowns | Actual vehicle CAN IDs for reverse/PDC/amp; which of the ~140 unreproduced stock commands a given Android build sends |

### COMP-007 — Staged audio validation and Feature Preservation Matrix enforcement
| Field | Detail |
|---|---|
| Priority / Category | **P0 (C)** / Process + Regression |
| Status / Gate | Proposal only; each WRITES step needs its own explicit go-ahead (`docs/single-unit-runbook.md:3`) |
| Overlaps / Maps from | `docs/audit/2026-12-28/06-feature-preservation.md`; `docs/audio-checklist.md`; `docs/single-unit-runbook.md`; `agent7` Phase 0–3 roadmap |
| Evidence anchors | `docs/single-unit-runbook.md:3,40-47,142-168`; `docs/audio-board-validation.md:5-26`; `docs/audio-checklist.md:69-101`; `CMakeLists.txt:83-168`; `docs/comparison.md:18-25` |
| Current state | Strong C/Python/JVM/emulator suites and staged runbook exist; board audio checks (finding 31) and live Android focus checks remain unchecked. |
| Problem | Passing the model does not prove board audio, gain direction, amp polarity, or premium-system compatibility; a variant matrix is not explicitly enforced. |
| Proposed change | Adopt §5.5 gates G0–G5 and the §6 matrix as the release checklist: require exact anchors/tests per capability and per variant before any profile activation; record outliers and restore path after each unit. |
| Compatibility / safety guard | No feature removal/degradation without explicit ID approval (`docs/audit/2026-12-28/06-feature-preservation.md:3`); bench only; keep stock recovery stick; Stage 7 restore rehearsed on each unit type. |
| Verification / acceptance | Full `ctest` suite, `compare.py --only 'sound:'`, `docs/audio-checklist.md:96-101` commands, all 8 `docs/audio-board-validation.md` checks, runbook Stage 6 audio checklist and Stage 7 restore comparison. |
| Dependencies | COMP-001, COMP-002; all other COMP proposals |
| Residual unknowns | Real vehicle behavior, long-term flash wear, thermal/EMC |

### COMP-008 — Align companion variant/E60 checks with hardware identity gate
| Field | Detail |
|---|---|
| Priority / Category | **P1 (H)** / Android Compatibility |
| Status / Gate | Design proposal only (no Android code change authorized) |
| Overlaps / Maps from | `AND-002` (`docs/audit/engineering-audit-2026-12-27.md:169,494-515`); `agent4` AND-07; `agent7` IMP-12/IMP-15 |
| Evidence anchors | `android/src/org/openfyt/companion/UpdateValidator.java:143,151-185`; `android/test/CompanionTests.java:493-558,648-666`; `android/README.md:35,66-72,149`; `docs/storage.md:48-50`; `docs/user-guide.md:108` |
| Current state | Companion performs version/branch/E60 advisory checks and refuses L6315 files; past bug allowed an E60/branch-mismatched file to be offered; Route B IPC untried on hardware. |
| Problem | Variant warnings are advisory and based on version strings only; no audio-chain or board-revision identity check; signature is optional in default builds (`android/README.md:149`). |
| Proposed change | Surface the COMP-001 identity record and board-profile binding in the updater pre-flight; require exact branch+E60+platform match and explicit acknowledgment for any audio-affecting profile; warn when stock audio baseline is missing. |
| Compatibility / safety guard | Never weaken existing Route B locks (`cmd(27,{3,0,0})`), signature checks, or L6315 refusal; keep UI behavior backward-compatible with `companion-v0.2.0`. |
| Verification / acceptance | `android/build.sh` JVM tests (`CompanionTests.java` variant table `:517-558`), `docs/audit/engineering-audit-2026-12-27.md:517` table test of all installed/offered variants, Route B dry-run on bench. |
| Dependencies | COMP-001, COMP-002 |
| Residual unknowns | Real `com.syu.ms` Route B behavior on hardware |

### COMP-009 — Stock settings import and configuration migration safety
| Field | Detail |
|---|---|
| Priority / Category | **P1 (H)** / Persistence + Compatibility |
| Status / Gate | Design proposal only |
| Overlaps / Maps from | `agent7` IMP-05; `docs/audit/2026-12-28/06-feature-preservation.md` rows 20–21; `docs/audio-checklist.md:36,42,58` |
| Evidence anchors | `import.c:7-11,80-131`; `board.c:678-692`; `core.c:26-34,799-853,920-996`; `audio.c:7-32`; `core.h:112-126`; `docs/comparison.md:157-158`; `specifications/head-unit.md:222`; `AudioData.java:101-127` |
| Current state | One-time import of stock `lines`/`gain`/steering/etc. from `0x0800F000`; disabled on L6315; stock area never written; Android merges edited fields against fresh baseline and rejects conflicting source/gain slot edits. |
| Problem | Restoring stock or applying a profile could silently overwrite saved `LINE_AMP`/`LINE_ANTENNA`/gain that an OEM amp depends on; foreign-record layout differences and torn writes must stay safe. |
| Proposed change | Define migration rules that always read fresh `F1 00`/`F4 0B`/`F4 08` before profile application, preserve `LINE_AMP`/`LINE_ANTENNA`/`LINE_HANDBRAKE` unless explicitly approved, back up full policy + audio options, and refuse conflicting source/gain slots. |
| Compatibility / safety guard | Keep `Settings` offsets/record versions and stock area untouched; preserve `PRESET_REFUSED`/`STORE_FAILED` handling and torn-write recovery; do not import L6315 stock layout. |
| Verification / acceptance | `n32g031-import`, `n32g031-import-image`, `import_test.c`, `n32g031-preset`, `extensions`, `storage`, `import_test.py`, `CompanionTests.java` (`:41,58`), `docs/audio-checklist.md:36,42,58`. |
| Dependencies | COMP-001, COMP-003, COMP-004 |
| Residual unknowns | Stock settings layout on non-NOR branches and older stock builds |

### COMP-010 — Audio capability telemetry and unknown-profile diagnostics
| Field | Detail |
|---|---|
| Priority / Category | **P2 (M)** / Diagnostics |
| Status / Gate | Design proposal only; must follow trailing-append wire policy |
| Overlaps / Maps from | `agent7` IMP-15/16; `docs/audit/2026-12-28/06-feature-preservation.md` row 25; `docs/audio-checklist.md:32-34` |
| Evidence anchors | `audio.c:64-179`; `core.c:799-853,855-884,920-996`; `core.h:194-216`; `docs/protocol.md:155-207,253-279,335-339`; `docs/audio-checklist.md:32-34`; `AudioData.java:163-246` |
| Current state | `F2` carries 12 B `audio_diag`, `F4 09` 40-entry ms trace, `F4 0A` counters, `F4 0B` audio options, `F3` 24-entry event log; no identity/profile or unknown-capability status. |
| Problem | When a board/premium-audio profile is absent or ambiguous, logs and UI cannot say why a behavior was withheld; operators may misread "amplified" as "audible" (`AudioData.java:243-246`). |
| Proposed change | Without changing existing offsets, expose read-only profile/identity status and "capability unknown/stock-equivalent" reason in host tooling; consider trailing-append telemetry only after wire compatibility review. |
| Compatibility / safety guard | Keep all prefix readers valid (`docs/protocol.md:337`, `docs/audio-checklist.md:32`), preserve `F4 02` feature bits, no new mandatory handshake; no gain/volume inference from pin state (`docs/user-guide.md:185`). |
| Verification / acceptance | `audio_state`, `audio_history`, `control_test.py`, `bench_test.py`, `CompanionTests.java` F2 prefix-length tests through 70 B / incomplete 69-byte frames (`docs/audio-checklist.md:41`), `docs/audio-checklist.md:34` mute-cleared vs audible checks. |
| Dependencies | COMP-001, COMP-003, COMP-007 |
| Residual unknowns | Whether extra MCU telemetry is worth the flash cost on GCC 13 example-settings builds (`docs/flash-budget.md:35-36`) |

---

## 8. Overlaps with other agents and prior audits

| Overlap | Source | Relationship to Agent 9 |
|---|---|---|
| Hardware compatibility 4/10; no vendor header/schematic; undocumented register writes | `docs/audit/notes/agent7-architecture.md:94,443`; `docs/audit/2026-12-28/04-findings-register.md:32`; `IMP-08` | COMP-001/003 extend this into an audio-specific identity/capability gate; do not duplicate register-header work |
| STOCK fidelity invariant; `--without` constant-condition exclusion; protocol stability; flash budget | `docs/audit/2026-12-28/06-feature-preservation.md:42-47`; `docs/audit/notes/agent7-architecture.md:393` | Adopted as §5.4/§6 guardrails; no conflict |
| `AND-002` variant/E60 mismatch warning gap; `F1 06` vehicle bridge; Android 12–15 compatibility | `docs/audit/engineering-audit-2026-12-27.md:169,494-515`; `docs/audit/notes/agent4-android.md:172-173,309`; `docs/audit/2026-12-28/06-feature-preservation.md:27,36` | COMP-006/008 align with Android-side fixes; no Android code proposed here |
| `SM-02/05/08/11` audio/power gating, `SM-04` RAP/door | `docs/audit/notes/agent2-state-machine.md:374-413`; `docs/audit/2026-12-28/06-feature-preservation.md:18,28` | COMP-006/007 rely on these invariants; no state-machine change proposed |
| `PERF-*` `--without` build variants and flash pressure | `docs/audit/notes/agent5-perf.md:111-112,273-311`; `docs/flash-budget.md:35-49` | COMP-003/010 must fit flash budget; no optimization proposed |
| `REL-08` bench evidence gap | `docs/audit/notes/agent6-reliability.md`; `docs/audit/notes/agent7-architecture.md:475` | COMP-002 is the audio-specific bench evidence plan |
| Prior Feature Preservation Matrix rows 15, 20–21, 25–27 | `docs/audit/2026-12-28/06-feature-preservation.md:28-29,33-34,38-40` | §6 refines row 15 and row 26/27 for audio and adds explicit EQ/speaker/Bluetooth/mic/premium-amp classification |
| Audio checklist open items | `docs/audio-checklist.md:47,64-67` | Directly carried into COMP-002 and COMP-005 |

---

## 9. Residual unknowns and required evidence

1. **Board hardware:** every board revision, PCB silkscreen, connector pinout, amplifier IC and harness; released-pin bias on PB13/PA13/PB7/PF0/PF1; amplifier polarity and turn-on/off noise; sleep current and wake transients (`specifications/head-unit.md:231`, `docs/audio-board-validation.md:3,15-26`, `docs/audio-checklist.md:47`).
2. **Gain semantics:** actual direction and dB of G0–G3; no assumption that a higher code is louder (`docs/user-guide.md:187,208`, `docs/audio-checklist.md:65`).
3. **Premium systems:** whether Harman Kardon, Bowers & Wilkins, any brand-specific OEM amp, aftermarket amplifier or external DSP is present on any supported board, and their wires/amp IC, CAN messages, gain codes, Android audio policy and speaker layout. **Nothing in this repo identifies them.**
4. **Codec/DSP and Android audio stack:** codec/DSP identity (`dsp41` on one unit only), owning service, routing and supported controls before EQ/balance/fader/crossover/subwoofer/timing/limiting/microphone work (`docs/audio-checklist.md:67`).
5. **CAN/vehicle:** actual vehicle CAN traffic and reverse/PDC/amp messages; which of the ~140 unreproduced stock commands, `01 07 …`, `01 38 …`, `74`, `E4` and stored-mode branches each Android build uses (`README.md:45-56`, `docs/comparison.md:45-62`).
6. **Stock versions and branches:** stock firmware comparison for `SHTU`, `YIN`, `AYI`, custom branches, older `L7870` builds and `2022.11.17` L6315 hardware; L6315 hardware never tested (`docs/user-guide.md:11,76`).
7. **Android integration:** live focus/ducking behavior with music, navigation, calls, pausing players, manual volume, focus denial, disconnect and foreground loss (`docs/audio-checklist.md:64`); Route B IPC on hardware (`docs/storage.md:50`).
8. **Provenance:** entire repository is reference-side material (`docs/provenance.md:8-18`); independence claims require the separation plan there.

---

## 10. Primary evidence index

| Area | Anchors |
|---|---|
| Variants, warnings, build/stamp | `README.md:3-17,104-115`; `docs/user-guide.md:9-23,25-68,74-108,128-140`; `docs/comparison.md:3,18-41,223`; `docs/provenance.md:8-18`; `target/n32g031/build.py:21-30,117-128,151-166,202-223,229-265`; `target/n32g031/bench.py:25-50,150-244,501-594,610-611`; `target/n32g031/app/image.c:3-11`; `android/src/org/openfyt/companion/UpdateValidator.java:143,151-185` |
| Pins, registers, audio output | `target/n32g031/app/board_l7870.h:6-35`; `target/n32g031/app/board.c:1-3,30,68-90,304-306,317-325,345-361,402-431,537-654,678-740,816-861`; `specifications/head-unit.md:5-30,46-58,124-177,229-234`; `docs/audio-board-validation.md:3-26` |
| Policy/options/CAN/audio logic | `target/n32g031/app/parts.h:4-36`; `target/n32g031/app/core.h:11-38,46-81,112-130,194-216`; `target/n32g031/app/audio.c:7-179`; `target/n32g031/app/audio.h:7`; `target/n32g031/app/core_internal.h:19-36,47-50`; `target/n32g031/app/core.c:11-78,199-270,589-712,799-853,920-996,1008-1106,1143-1257,1557-1655,1889-1972,1992-2159,2210-2306`; `target/n32g031/app/power_mgr.c:184,239-269`; `target/n32g031/app/import.c:80-131`; `target/n32g031/app/preset.c:4-23`; `docs/protocol.md:62-149,155-207,253-339` |
| Vehicle/RAP examples | `docs/power-management.md:71-82`; `docs/user-guide.md:251-281`; `docs/audit/2026-12-28/06-feature-preservation.md:18-19,26,39` |
| Android companion/audio | `android/AndroidManifest.xml:1-59`; `android/README.md:3,29-35,105,161-163`; `android/src/org/openfyt/companion/AudioData.java:12-14,70-146,163-246`; `android/src/org/openfyt/companion/AudioScreen.java:31-32,73-99`; `android/src/org/openfyt/companion/AudioControl.java:55-121`; `android/src/org/openfyt/companion/ReverseDucking.java:11-71`; `android/src/org/openfyt/companion/FytServiceClient.java:21,62,133,224`; `android/src/org/openfyt/companion/Staging.java:22-23` |
| Runbooks, checklists, tests | `docs/single-unit-runbook.md:3-194`; `docs/audio-checklist.md:3-103`; `docs/flash-budget.md:3,35-49`; `docs/storage.md:48-50`; `CMakeLists.txt:83-168`; `target/n32g031/README.md:43-59,65-88,125-133`; `target/n32g031/tests/core_test.c:880-1222,2336-2434`; `target/n32g031/tests/audio_compare_test.py:12-31`; `target/n32g031/tests/platform_test.py:28-63`; `target/n32g031/tests/compare.py`; `android/test/CompanionTests.java:493-558` |
