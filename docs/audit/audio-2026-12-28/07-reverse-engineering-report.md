# Deliverable 7 — Reverse Engineering Report

## 1. Artifact identity and binary verification

| Artifact | Identity / digest anchor | Findings |
|---|---|---|
| Fresh HEAD `72bb4d6` build (`/tmp/audio-audit-head/n32g031/openfyt.bin`) | 44,200 B; ELF `.text` 44,180 B, `.bss` 5,156 B, `.data` 0; 3,928 B margin to 48,128 B app slot | **Authoritative baseline** for this audit (`AIP-001`) |
| `build-m0/n32g031/openfyt.bin` | 47,616 B, `2026.12.27 23:46:31 ... _V:0.5_OpenFYT`, SHA `90cdfc97...` for ELF; `OFCK` sealed len+CRC `0xB02CBC4D` verified vs `zlib.crc32` | **STALE** (predates `f19354f`); `.bss` 5,176 B, Core 4,008 B, stack 0x20001FE0 (2,984 B nominal); 14 `audio_*` symbols `0x0800A7DC..0x0800AE84`; disassembly confirms `audio_options_valid` 10 limits and `audio_gain` offsets Core.set.gain=`0x44E`, Core.set.audio=`0x4FE` |
| `build/n32g031/openfyt.bin` | 23,284 B (Dec 26) | **STALE/BROKEN**: fails `board_audio_test.py` with `AssertionError (13110.5, True, 1, 0, [1,1,0,1,1])` (Agent 7) |
| `build-incident/stock.bin` | 44,265 B, SHA `a5781204...cee375`, `2026.07.21 17:25:34 NOR_53_L7870_N32P48F64_3G_E60_V:1.0_FYT`; byte-identical to `stock-recovery/Stm32ud.bin`; `stock.hex` same image | Stock MCU baseline; `74` @`0x0800AFCC` (h/m/s RAM), `E4` @`0x080098F2` (CC-CF RAM bitfield), 0A/0C bit reads verified by Capstone; both accepted-and-ignored by OpenFYT (`core.c:1255`) |
| `android/OpenFYT-Companion.apk` | 22 entries, one `classes.dex` 420,588 B, no `lib/*.so`, no policy XML | **STALE vs HEAD**: contains deleted `DrivingStateBridge` and `SOURCE_STALE_MS` |
| `build-incident/manual.pdf` / `manual.txt` | N32G031 User Manual V2.5.0 | Confirms SPI1_I2S and I2C exist on-chip but are unused by audio code |

**Absence verification:** halfword-aligned 32-bit constant scans of `openfyt.bin`,
`features/full/openfyt.bin` and `stock.bin`, plus ELF symbol/section inspection, show no
DSP/codec/I2S/SPI/I2C/audio-sample-buffer symbols or MMIO bases. `0x40000001` in
`openfyt.bin` is `hold_ages` age threshold, not a BEEPER base. Naming caveat: `audio.h:5-6`
and `audio.c` are state/diagnostics, not signal processing.

## 2. Byte-level audio configuration schemas

### 2.1 `AudioOptions` — 24 bytes at `Settings+348` (`core.h:46-61`, `audio.c:7-13`, `core.c:983-995`, `docs/protocol.md:280-296`)

| Offset | Field | Limit / encoding |
|---|---|---|
| 0..13 | `source_gain[7][2]` | gain+1, each ≤4 (0 = slot unused) |
| 14 | `call_gain` | ≤4 (gain+1) |
| 15 | `reverse_gain` | ≤4 (gain+1) |
| 16 | `gain_mute_10ms` | ≤50 (×10 ms) |
| 17 | `source_mute_10ms` | ≤100 (×10 ms) |
| 18 | `amp_rest_ds` | ≤100 (×100 ms) |
| 19 | `amp_start_ds` | ≤150 (×100 ms) |
| 20 | `amp_warm_ds` | ≤150 (×100 ms) |
| 21 | `reverse_lag_ds` | ≤50; requires `POLICY_REV_MUTE` |
| 22 | `flags` | ≤15 in MCU vs `AudioData.java:15` ≤7; bit3 `AUDIO_BEEP_IS_OFF` is state, masked on `F4 0C` |
| 23 | spare | must be 0 |

`audio_options_valid()` uses limits `{4,4,50,100,100,150,150,50,15,0}` over raw bytes +14
(`audio.c:8-11`); disassembled binary confirms all 10.

### 2.2 `Policy` — 24 bytes at `Settings+204` (`core.h:17-38`, `core.c:37-50`, `docs/protocol.md:120-155`)

Audio-relevant bytes: flags (bit1 `POLICY_CRANK_MUTE`, bit4 `POLICY_AMP_ALWAYS_ON`,
bit5 `POLICY_REV_MUTE`), 6 `mute_lead_ds`, 7 `unmute_lag_ds`, 16 `0x7F` marker,
17 `amp_on_ds`, 18 `amp_off_ds`, 19 `temp_mute_ds`, 20 `overtemp_c`, 23 `0x7F` marker.

### 2.3 `Settings` — 412 bytes and flash layout

`Settings` 412 B (`core.h:111-126`, `preset.c:7`, `presets.py:13`), `gain` @186,
`audio` @348, `policy` @204, `lines` (`LINE_AMP=1`, `LINE_ANTENNA=2`,
`LINE_HANDBRAKE=0x10`, `core.h:128`). `store.c:18-31,102-133` writes a CRC-32 (`FYS1`
magic `0x31535946`, version<<16|size, sequence, CRC-32/~crc of words 1..end) into a 4 ×
512 B log at `0x0800E000` with tiers 228/260/348/372/408/412. Flash map: resident
bootloader `0x08000000`, boot_flag `0x08001E00`, app `0x08002000`, settings
`0x0800E000`, trial `0x0800E800`, stock settings `0x0800F000` (8 × 512 B, **never
written**). `import.c:80-131` reads a 248 B stock table at `0x0800F000`, marker at 244 =
`0x5656`/`0xA956`, and imports only lines(0), gain(159), steer_opt(6) — **no
AudioOptions or Policy**.

### 2.4 Timing constants (`core_internal.h:19-37`, `audio.h:7`)

`AMP_DELAY=6500`, `T_AMP_FREE=4500`, `T_MUTE_PIN=10055`, `T_SOUND=3000`,
`T_UNMUTE=900`, `T_TEMP_MUTE=2900`, `T_TEMP_SOUND=2050`, `T_AMP_OFF=90`,
`T_GLITCH=5`, `T_LOW=500`, `T_OK=1200`, `T_CRANK_HOLD=300`, `PROBE_MS=10000`.

## 3. Host-link protocol and diagnostic byte maps

Exact stock/OpenFYT command tables are in Deliverable 5 §2 and
`agent5-reverse-engineering.md §4.2-4.3`. Diagnostic payloads generated from a real
`core.c` harness:

- `F2`: 70 B (`F2 01` + 68 B); audio bytes +56..69; `dig_in` bit3/PA13 +14 bits5/6/7.
- `F4 09`: `audio_trace()` = `9 1` + `now` (4) + `traced` (2) + `count` (1) + `count × 6`
  (timestamp 4, sig 1, val 1) → 249 B at 40 entries (`audio.c:151-163`).
- `F4 0A`: 35 B `audio_stats()` (5 × 16-bit counts, `amp_ms`, `muted_up` age,
  `longest_mute`, 4 × 8-bit levels, amp-on age, source, call; `audio.c:164-179`).
- `F4 0B` 26 B / `F4 0C` 25→3 B (options set/get), `F4 02` masks.
- `FEATURE_AUDIO_LOG=0` silences only `F4 09`/`F4 0A`; `F2` and `F4 0B/0C` unchanged.
  Built variant masks: full `0x00FFFFFF`, audio-log `0x00BFFFFF`, can `0x00D3FFFF`,
  macros `0x00FFBFFF`, power `0x007FFFFF`, min `0x0013BFFF`; `parts.h:13-36`.

## 4. Features implemented / partially implemented / disabled / limited

| Category | Examples | Status / evidence |
|---|---|---|
| Implemented but not obvious in UI | 18 `QUIET_*` causes, `audio_amp_state()` 6 states, 40-entry ms timeline, `F4 09`/`0A` counters, `trace_at` ring wrap `60000→20000`, all 24 AudioOptions exposed in `AudioScreen`/`control.py` | `audio.c`, `docs/protocol.md`, `agent5-reverse-engineering.md §4.4` |
| Exposed but partially implemented | Companion "Factory amplifier"/"External amplifier" installation profiles (timing starting points only, no hardware identification); `F1 06` manual only (no automatic bridge at HEAD); Android reverse ducking physical `dig_in` only | `AudioData.java:77-99`, `MainActivity.java:791-794`, `ReverseDucking.java:37-66` |
| Disabled by configuration / build mask | `FEATURE_AUDIO_LOG=0` (F4 09/0A), `FEATURE_CAN`, `FEATURE_MACROS`, `FEATURE_POWER`; `reverse_lag_ds` gated by `POLICY_REV_MUTE` | `parts.h:13-36`, `core.c:983-995` |
| Limited by firmware | Stock commands `74`, `E4` and ~140 host key requests accepted-and-ignored (`core.c:1255`, `README.md:45-56`); stock settings import carries no audio/policy options | `import.c:80-131`, `docs/comparison.md` |
| Limited by hardware (absent) | All DSP/EQ/crossover/time-alignment/compression; amp fault/thermal/current; codec/amplifier identity | `docs/audio-checklist.md:65-67` |

## 5. Bootloader, recovery and handover

`enter_bootloader()` / `handover()` silences PB6, PA13, PB13 and PA12 and restores SWD
AF0 before handing to the resident bootloader (`board.c:295-325`). `integrity.c:16-27`
verifies CRC-32 at every start; `trial.c:59-71` implements trial mode with crash-streak
fallback; `store.c` protects settings against torn writes. Bootloader handover audio-quiet
verification is `RE-010`/`AIP-008`.

## 6. Explicit unknowns and required physical analysis

**Not available in this repo:** vendor DSP firmware, amplifier firmware, Android vendor
audio HAL / codec / mixer libraries, head-unit schematic, amplifier datasheet, real stock
host-link captures, real stock settings flash dump, older `2023.10.19` stock build,
silicon flash/brown-out/sleep current, physical pin net/polarity/bias/loads, gain direction
and ΔdB, amplifier fault/current/temperature feedback, real vehicle CAN traffic.

**Required next physical steps (procedures, not results):** board identification + read-only
SWD flash dump; passive USART1/PA13-14 + scope capture on stock; CAN/host traffic log;
`adb` vendor HAL/DSP inventory; bench gain/polarity/transient measurements per
`docs/audio-board-validation.md`. No register address, undocumented command or hardware
capability is guessed here.

## 7. Reverse-engineering proposals

`RE-001`..`RE-010` map to canonical `AIP-001`, `AIP-002`, `AIP-003`, `AIP-005`, `AIP-008`,
`AIP-009`, `AIP-031`, `AIP-032` (Deliverable 8).
