# Agent 5 — Firmware, Protocol & Configuration Reverse Engineering (READ-ONLY audio audit)

**Workspace:** `/Users/nicolaskheirallah/Documents/GitHub/OpenFYT-MCU` (current working tree, 2026-12-28).
**Approval gate:** No production source, firmware, image, config, header, test or binary was modified; nothing was flashed. Only this note was written. Isolated analysis artifacts were kept under `/tmp/agent5_*`.
**Proposal namespace:** `RE-001`..`RE-010` (distinct from `DSP-`, `AMP-`, `AND-`, `AQ-`, `FEAT-`, `COMP-`, `SM-`, `MCU-`, `PERF-`, `REL-` in sibling notes).

**Evidence classes used below (never conflated):**
- **BINARY-OBSERVED** — direct `readelf`/`nm`/`objdump`/Capstone/byte scan of shipped images in this repo.
- **SOURCE-VERIFIED** — read from exact `file:line` in the current working tree.
- **EMITTED** — exact reply bytes produced by compiling `core.c` + `audio.c` + `power_mgr.c` + `crc.c` into a read-only host harness (`/tmp/agent5_emit.c`) and feeding well-formed `88 55` frames to `core_byte()`.
- **MODEL/DOCUMENTED** — claims taken from `docs/comparison.md`, `docs/protocol.md`, `specifications/head-unit.md`, `target/n32g031/tests/compare.py`; model behavior is not physical measurement.
- **UNKNOWN** — explicitly not observable in the repo.

---

## 1. Artifact inventory and identity (BINARY-OBSERVED)

| Artifact | Size (B) | SHA-256 (prefix/full) | Identity / role |
|---|---:|---|---|
| `build-m0/n32g031/openfyt.elf` | 65,928 | `90cdfc97a123b56d12cfb6f860bbe33ac461fe07d0660a224a0f43f063097927` | Primary ARMv6-M/Cortex-M0 ELF, clang build |
| `build-m0/n32g031/openfyt.bin` | 47,616 | `2096b9af7b1b5dea075a2f7dd0c8127fd777cbed681a8ab568c74776869b524c` | Sealed application image (0x08002000 + 0xBA00 = 0x0800DA00) |
| `build-m0/n32g031/Stm32ud.bin` | 47,617 | `cec68eef71f3a95ebe70704bf5d6ea77c7785761a621e48bb57b4a1331e06173` | `openfyt.bin` + 1-byte `~sum` for stock updater (`build.py:113-114`) |
| `build-incident/stock.bin` | 44,265 | `a578120483c74d61cefa24785a7a650dbfcdb098f0d5610c191ecb6bcccee375` | **Stock baseline 2026.07.21** MCU application image |
| `build-incident/stock.hex` | 147,569 | `c85e85aadb67283b10520433ceb5b300010c026d205974c05eaecc1e92916425` | Intel HEX of the same stock image |
| `build-incident/stock-recovery/Stm32ud.bin` | 44,265 | `a5781204...cee375` | Byte-identical to `stock.bin` (stock updater MCU payload) |
| `build-incident/stock-recovery/lsec6318update` | 2,600,244 | — | Stock Android recovery/updater binary containing MCU update strings (`SendCompleteUpdate mcu`, `STM32UD checksum Successful!`, `this was not a mcu for 7870!`) |
| `build-incident/manual.pdf` / `manual.txt` | 12,912,614 / 1,659,866 | — | **N32G031 series User Manual V2.5.0** (MCU register reference, not board schematic) |
| `android/OpenFYT-Companion.apk` | 210,522 | — | OpenFYT companion app; not a vendor FYT service or audio HAL |

`build-m0/n32g031/features/*/openfyt.{elf,bin}` and `build-m0/n32g031/preset/*/openfyt.{elf,bin}` are additional built variants (see §2.5 and §3.6). `build/*/source/...` contains CMake build intermediates, not independent stock firmware.

---

## 2. Binary / ELF verification against source claims

### 2.1 Layout, footprint and stack (BINARY-OBSERVED + SOURCE-VERIFIED)

`arm-none-eabi-readelf -h -S -l build-m0/n32g031/openfyt.elf`:

| Section | Address | Size (B) | Notes |
|---|---|---:|---|
| `.vectors` | 0x08002000 | 192 | 48 vectors; `ENTRY(reset_handler)` = `0x08002341` (Thumb) |
| `.gap` | 0x080020C0 | 319 | Constant tables placed before fixed `.info` fields (`memory.ld:12-22`) |
| `.info` | 0x08002200 | 320 | `image_family`, `image_product`, `image_version`, `image_mark`, `image_check` |
| `.text` | 0x08002340 | 46,768 | Code + rodata (AXMS) |
| `.ARM.exidx` | 0x0800D9F0 | 16 | End = 0x0800DA00 |
| `.data` | 0x20000000 | 0 | No initialized RAM data |
| `.bss` | 0x20000000 | 5,176 | `core` 4,008 B at 0x20000038; `image_scratch` 1,024 B at 0x20000FE0 |
| `.noinit` | 0x20001FE0 | 28 | `retained` crash evidence (`board.c:35`) |

- `sizeof(Core)` computed from the actual headers = **3,996 B** (`0xF9C`); the ELF `core` symbol has size **4,008 B** (`0xFA8`, 8-byte alignment). `sizeof(Settings)` = **412 B**, `sizeof(AudioLog)` = **288 B**, `sizeof(Policy)` = `sizeof(AudioOptions)` = **24 B**, `sizeof(PowerPolicy)` = 36 B, `sizeof(CanConfig)` = 88 B. `Core.set` = offset 908 (0x38C), `Core.audio` = 1,320 (0x528), `Core.out` = 128 (0x80), `Core.in` = 200 (0xC8).
- Stack: `_stack = 0x20001FE0` (`memory.ld:39`), `_ebss = 0x20001438` → **2,984 B** nominal headroom; linker assertion requires ≥1,536 B (`memory.ld:40`). Watermark `0x5AFE5AFE` is scanned by `stack_free()` (`board.c:655-659`), reported in `F0` bytes 9..10 and refreshed every 1,024 ticks (`board.c:824`). `build-incident/image.log` records "3960 bytes of stack never used" for that diagnostic build, not for the present image.
- Flash budget: `BASE=0x08002000`, `LIMIT=0x0800E000` (`build.py:21`, `integrity.c:6`), 48 KiB application area; current `openfyt.bin` 47,616 B leaves **1,536 B** to the settings seam (and 892 B under `build.py:24` default 47*1024 B budget). `docs/comparison.md:235` describes ~46 KiB of 47 KiB for an earlier build; the present binary is measured at 46,768 B `.text` / 47,616 B image.

### 2.2 Image identity fields and integrity (BINARY-OBSERVED)

`.info` at 0x08002200 (file offset 0x200), verified verbatim:
- 0x08002200: `"N32G031.Page0_5K.Flash64K.FYT.*.*"` (`image_family`, 64 B)
- 0x08002240: `"FYT-3000"` (`image_product`, 64 B)
- 0x08002280: `"2026.12.27 23:46:31 NOR_53_L7870_N32P48F64_3G_V:0.5_OpenFYT"` (`image_version`, 128 B)
- 0x08002300: `F1 F2 F3 F4` (`image_mark`)
- 0x08002304: `OFCK` + little-endian length 47,616; 0x0800230C: CRC-32 = `0xB02CBC4D`.
- Recomputed `zlib.crc32(image[:0x30C] + image[0x310:])` = `0xB02CBC4D` — **matches**; `image_valid()` (`integrity.c:16-27`) uses the same polynomial `0xEDB88320` over 32-bit words with `~crc` stored, and `image_id()` returns the stored CRC.

Stock baseline `.info` in `build-incident/stock.bin`:
- 0x08002200: `"N32G031.Page0_5K.Flash64K.FYT.*.*"`; 0x08002240: `"FYT-3000"`
- 0x08002280: `"2026.07.21 17:25:34 NOR_53_L7870_N32P48F64_3G_E60_V:1.0_FYT"`
- 0x080022C0: `"<Date>Jul 21 2026<Time>17:25:28"`; vector[1] (reset) = `0x0800CCB5`, vector[0] (SP) = `0x20001090`. **No `OFCK`/CRC fields** (stock has no start-up CRC check; `docs/comparison.md:161`).

### 2.3 Audio symbols and disassembly verification (BINARY-OBSERVED)

`arm-none-eabi-nm -n -S build-m0/n32g031/openfyt.elf` audio symbols:

| Address | Size (B) | Symbol | Source |
|---|---:|---|---|
| 0x0800A7DC | 0x58 | `audio_options_valid` | `audio.c:7-13` |
| 0x0800A834 | 0x3A | `audio_up` | `audio.c:14-16` |
| 0x0800A86E | 0x26 | `audio_reverse` | `audio.c:17-19` |
| 0x0800A894 | 0x60 | `audio_gain` | `audio.c:20-27` |
| 0x0800A8F4 | 0x2C | `audio_amp_delay` | `audio.c:28-32` |
| 0x0800A920 | 0x28 | `audio_amp_resting` | `audio.c:33-38` |
| 0x0800A948 | 0xBC | `audio_amp_state` | `audio.c:39-57` |
| 0x0800AA04 | 0x2A | `audio_quiet_cause` | `audio.c:58-62` |
| 0x0800AA30 | 0x50 | `audio_note` | `audio.c:65-72` |
| 0x0800AA80 | 0x218 | `audio_record` | `audio.c:79-122` |
| 0x0800AC98 | 0x28 | `audio_clear` | `audio.c:123-128` |
| 0x0800ACC0 | 0x134 | `audio_diag` | `audio.c:132-150` |
| 0x0800ADF4 | 0x90 | `audio_trace` | `audio.c:151-163` |
| 0x0800AE84 | 0xB8 | `audio_stats` | `audio.c:164-179` |

Other audio-relevant symbols: `amp_drive` 0x08004DD8, `amp_hold` 0x08004E20, `amp_off` 0x080046DC, `beep` 0x08008D00, `beeps` 0x0800915C, `drop_user_mute` 0x080047B4, `mute_toggle` 0x08009024, `send_audio_trace` 0x0800953C, `unmute` 0x08004788, `user_mute` 0x08008CE0; `maint_command` 0x0800861C (0x374), `send_diag` 0x08008384 (0x1E8), `outputs` 0x080063EC (0x894), `command` 0x08006DD8 (0xBF8), `state_command` 0x080079D0 (0x394), `policy_command` 0x080080AC (0x2D8).

Disassembly of `audio_options_valid` (0x0800A7DC) confirms every limit in §3.1, including the final `ldrb [r1,#23]; negs/adcs` check that byte 23 must be zero. `audio_gain` (0x0800A894) confirms literal bases `0x44E` (`Core.set.gain`), `0x4FE` (`Core.set.audio`), `0x1E` (`Core.source`), `0x18` (`Core.call`), and the `source_gain` loop over 7 pairs. `maint_command` F4 02 reply contains the 4-byte big-endian mask `0x00FFFFFF` and `0x20001434` (`build_version`) as observed literals.

### 2.4 Absence of DSP / audio-sample / buffer code (BINARY-OBSERVED; cross-check DSP-001..004)

- Full ELF symbol table contains **no** DSP, EQ, filter, FFT, codec, I2S, SPI, I2C, PCM, DAC, sample-buffer or mixer symbols; audio functions are exclusively GPIO state/diagnostic helpers listed above.
- Printable string scan of `.text` and `.info` yields only the identity strings plus `"_ivd"` (0x0800D9B0) and `"FYS1"`/magic; no DSP preset/algorithm strings.
- Peripheral MMIO bases referenced by `openfyt.bin` and `stock.bin` are: GPIOA/B/C/F (`0x40010800`/`0x40010C00`/`0x40011000`/`0x40011C00`), TIM3/TIM6/TIM8 (`0x40000400`/`0x40001000`/`0x40013400`), USART1/USART2 (`0x40013800`/`0x40004400`), ADC (`0x40020800`), DMA (`0x40020000`), RCC (`0x40021000`), PWR (`0x40007000` OpenFYT only), IWDG (`0x40003000`), FLASH (`0x40022000`), AFIO (`0x40010000`), EXTI (`0x40010400`), REMAP (`0x40024C30`). Stock additionally uses LPTIM `0x40000C00` and TIM1 `0x40012C00`.
- `build-incident/manual.txt:1500-1560` shows N32G031 *does* implement SPI1_I2S (`0x40012000`), SPI2 (`0x40014400`), I2C1 (`0x40005400`), I2C2 (`0x40005800`), BEEPER (`0x40000000`), OPA (`0x40002000`), but **neither `stock.bin` nor `openfyt.bin` references any of those MMIO bases**. Caution against false positives: halfword-aligned scans find words like `0x40012102` in `openfyt.bin` that are Thumb instruction pairs (`0x2102; 0x4001`), and `0x40000001` at 0x08005FA0 is the age threshold `0x40000000 + 1` used by `hold_ages()` (`core.c:2176-2194`), not a BEEPER base.
- Conclusion: **both stock and OpenFYT MCUs only switch GPIO lines and a 2 kHz timer buzzer**; audio samples are never handled by this MCU. This matches `docs/audio-checklist.md:67` and Agent 1's boundary facts.

### 2.5 Feature macros and built variant matrix (BINARY-OBSERVED + SOURCE-VERIFIED)

`target/n32g031/app/parts.h:13-36` defines `FEATURE_POWER=1`, `FEATURE_CAN=1`, `FEATURE_MACROS=1`, `FEATURE_AUDIO_LOG=1` (all default on), `PLATFORM_L6315=0`, and `FEATURE_BITS = 0x00FFFFFF` with bits cleared for excluded parts. `CMakeLists.txt:59-74` builds `n32g031-without-{NONE,POWER,CAN,MACROS,AUDIO_LOG,ALL}`; `build.py:25,162-166` maps `--without` to `-DFEATURE_*=0`.

| Built variant | `.text` (B) | `maint_command` (B) | `F4 02` mask (EMITTED/host harness) | Audio effect |
|---|---:|---:|---|---|
| `build-m0/n32g031/openfyt.elf`, `features/full`, `features/limit`, `preset/*` | 46,768 | 0x374 | `0x00FFFFFF` | All firmware diagnostics on |
| `features/audio-log` | 45,692 | 0x334 | `0x00BFFFFF` (bit 22 clear) | `F4 09`, `F4 0A` silent; `audio_note`/`audio_record` become 2-byte no-op stubs; `audio_trace`/`audio_stats`/`audio_clear`/`send_audio_trace` removed by linker; **F2 70 B, F4 0B/0C unchanged** |
| `features/can` | 41,844 | 0x378 | `0x00D3FFFF` (bits 18,19,21 clear) | CAN-derived reverse/night signals (`F5 06`) off |
| `features/macros` | 46,404 | 0x308 | `0x00FFBFFF` (bit 14 clear) | `F4 06`/`F4 07` silent; `F4 08` still works |
| `features/power` | 42,616 | 0x378 | `0x007FFFFF` (bit 23 clear) | `F6` silent |
| `features/power-can-macros-audio-log` | 36,188 | 0x2C4 | `0x0013BFFF` | Only stock-compatible audio GPIO path |

**Exact gating** (SOURCE-VERIFIED + EMITTED): `FEATURE_AUDIO_LOG` gates only `F4 09` (`core.c:974`) and `F4 0A` (`core.c:976`), while `F4 0B`/`F4 0C` (`core.c:981-995`) and `audio_diag()` inside `F2` (`core.c:882`) are unconditional. This is consistent with `docs/protocol.md:256` note that bit 22 covers several requests and `F4 08`, `F4 0B`, `F4 0C` still work when clear. `FEATURE_CAN` gates `F5` (`core.c:1180`) and `can_cfg()` (`core_internal.h:47-50`); `FEATURE_POWER` gates `F6` (`core.c:1181`). There is **no** `CMakeLists.txt` macro that disables the core audio GPIO/gain/amplifier logic itself.

---

## 3. Byte-level audio configuration structures

All offsets verified by compiling the real headers (`/tmp/agent5_layout.c`, `/tmp/agent5_off.c`) and by the emitted payloads in §4.

### 3.1 `AudioOptions` — 24 bytes (`core.h:46-61`, `audio.c:7-13`, `core.c:983-995`, `docs/protocol.md:280-296`)

Stored at `Settings + 348` (`0x15C`), exposed by `F4 0B` (read, 24 bytes) and `F4 0C` (write, 24 bytes). All-zero = stock behavior.

| Byte | Field (`core.h`) | Unit / encoding | `audio_options_valid` max | Behavior |
|---:|---|---|---:|---|
| 0..13 | `source_gain[7][2]` | pairs `[source:u8, gain+1:u8]`; gain+1 `0` = free slot | gain+1 ≤ 4 (gain 0..3) | `audio_gain()` (`audio.c:24-25`) matches `o->source_gain[i][0] == c->source` (reported source from `01 00 04`), returns `gain+1 - 1`; first matching slot wins |
| 14 | `call_gain` | gain + 1; `0` = common gain | 4 | Applied when `c->call` (`audio.c:23`), below reverse gain |
| 15 | `reverse_gain` | gain + 1; `0` = common gain | 4 | Highest priority when `audio_reverse(c)` (`audio.c:22`) |
| 16 | `gain_mute_10ms` | 10 ms units | 50 (500 ms) | PB6 mute before and after a gain change (`core.c:1992-2001`), sets `MORE_GAIN` (bit 0 of `mute_more`) |
| 17 | `source_mute_10ms` | 10 ms units | 100 (1,000 ms) | PB6 mute on source change (`core.c:622`), sets `MORE_SOURCE` (bit 1 of `mute_more`) |
| 18 | `amp_rest_ds` | 0.1 s units | 100 (10 s) | Minimum PB13 off time after `amp_off_at` (`audio.c:33-37`, `core.c:2007`); `audio_amp_state()` reports `amp_rest_left` as `remaining` when larger than delay |
| 19 | `amp_start_ds` | 0.1 s units | 150 (15 s) | Delay after first valid state request with host just powered (`audio.c:28-32`, `core.c:263,2102`); nonzero applies in full, `0` = 6.5 s (`AMP_DELAY`, `audio.h:7`) or 4.5 s early `57` (`T_AMP_FREE`) |
| 20 | `amp_warm_ds` | 0.1 s units | 150 (15 s) | Same delay when `c->warm` (host kept power); `0` inherits `amp_start_ds` |
| 21 | `reverse_lag_ds` | 0.1 s units | 50 (5 s) | Mute in reverse outlasts reverse (`core.c:2044-2047`), sets `MORE_REVERSE_LAG` (bit 2 of `mute_more`); **requires `Policy.flags` bit 5 (`POLICY_REV_MUTE`)** |
| 22 | `flags` | bitmask | 15 | Bit 0 `AUDIO_KEEP_BEEP=1`: persist beep on/off (`core.c:282-287,2293`); bit 1 `AUDIO_BEEP_LONG=2`: two beeps on long steering press (`core.c:281`); bit 2 `AUDIO_BEEP_WARN=4`: three beeps on `EVT_OVERTEMP` (`core.c:842`); **bit 3 `AUDIO_BEEP_IS_OFF=8` is remembered state, not an option** — `F4 0C` clears it then restores from `c->beep_off` if bit 0 set (`core.c:990-991`), `control.py:198` masks `flags &= 7` |
| 23 | `spare` | must be 0 | 0 | Rejected if nonzero (`audio.c:10-11`, `lim[9]=0`) |

`F4 0C` length must be exactly 25 bytes (`F4 0C` + 24); reply `F4 0C 00` (accepted) or `F4 0C 01` (refused, no changes). `F4 0B` reply is `F4 0B` + 24 bytes (26 B total). `F4 01` policy reset **does not** reset `AudioOptions`; write 24 zeros (`docs/protocol.md:266`).

### 3.2 `Policy` — 24 bytes (`core.h:17-38`, `core.c:37-50`, `docs/protocol.md:120-149`)

Stored at `Settings + 204` (`0xCC`), exposed by `F1 00` (read, 24 B), `F1 01 <offset> <value>` (single-byte), `F1 04` + 24 B (atomic whole-policy write). Audio-relevant fields:

| Byte | Field | Max (`core.c:38-43`) | Audio effect |
|---:|---|---:|---|
| 6 | `mute_lead_ds` | 255 | PB13 outlives mute on power-down (`amp_hold()`, `core.c:1968-1972`) |
| 7 | `unmute_lag_ds` | 255 | PB6 unmute lag (`core.c:2061-2065`, `core.c:572`); 0 = stock 900 ms (`T_UNMUTE`) |
| 16 | `flags` | `0x7F` | Bit 1 `POLICY_CRANK_MUTE=2` instant crank mute (`core.c:2023-2025`, trace signal 3); bit 4 `POLICY_AMP_ALWAYS_ON=0x10` start PB13 without `01 00 57` (`core.c:2028-2029`, `audio.c:49`); bit 5 `POLICY_REV_MUTE=0x20` mute PB6 in reverse (`core.c:2044`); bit 7 forbidden. Other bits: 0 gamma, 2 recovery chord, 3 CAN checksum, 6 delayed single click |
| 17 | `amp_on_ds` | 50 (5 s) | Pop-free unmute delay after PB13 high (`core.c:2058`, `audio.c:41`), sets `mute_reason` bit 4 |
| 18 | `amp_off_ds` | 50 (5 s) | Mute-first then PB13 off (`core.c:2035,2041`), sets `mute_reason` bit 5 |
| 19 | `temp_mute_ds` | 100 (10 s) | `01 AA 71` PB6 duration (`core.c:602`), `0` = stock `T_TEMP_MUTE=2900` ms; PA13 lasts `+T_TEMP_SOUND=2050` ms |
| 20 | `beep_ms_10` | 50 (500 ms) | PA12 buzzer pulse (`core.c:271-273`), `0` = stock `T_BEEP=60` ms |
| 23 | `overtemp_c` | 150 | Logs `EVT_OVERTEMP(15)` when `F1 02` temp ≥ threshold (`core.c:839-844`), triggering `AUDIO_BEEP_WARN` if set |

`F1 01` refusal replies `F1 FF <sub=01> <offset>`; other refused `F1` requests reply `F1 FF <sub> FF` (`core.c:815,852`). `F1 01`/`F1 04` are also validated against `power_policy_valid()` (`core.c:814`).

### 3.3 `Settings` record layout — 412 bytes (`core.h:111-126`, `preset.c:7`, `presets.py:13`)

| Offset | Size | Field |
|---:|---:|---|
| 0..107 | 108 | `steering[18][6]` |
| 108..125 | 18 | `mode[18]` |
| 126..181 | 56 | `panel[2][14][2]` |
| 182 | 1 | `mask` |
| 183..184 | 2 | `bits` (option bits `<0..15>` via `0C`) |
| 185 | 1 | `backlight` |
| **186** | 1 | **`gain` (0..3, PF0/PF1)** |
| 187..190 | 4 | `window[4]` |
| 191..194 | 4 | `tuple[4]` |
| 195..196 | 2 | `threshold[2]` |
| 197..198 | 2 | `protocol[2]` |
| 199..201 | 3 | `baud[3]` |
| 202 | 1 | `can_opt` |
| **203** | 1 | **`lines` (`LINE_AMP=1`, `LINE_ANTENNA=2`, `LINE_HANDBRAKE=0x10`, `LINE_STEER_OPT=0x40`)** |
| **204..227** | 24 | **`policy` (§3.2)** |
| 228..259 | 32 | `macros[8]` |
| 260..347 | 88 | `can_cfg` |
| **348..371** | 24 | **`audio` (§3.1)** |
| 372..407 | 36 | `power_cfg` |
| 408..411 | 4 | `preset[4]` (`PRESET_ID` mark) |

`F4 08` returns `F4 08` + the first `offsetof(Settings,macros)=228` bytes (230 B total; EMITTED length 230 confirmed), i.e. **does not include** macros, CAN, audio options, PowerPolicy or preset mark (`core.c:967`, `docs/protocol.md:262`).

### 3.4 Persistence: `store.c` / flash layout (SOURCE-VERIFIED)

```
0x08000000..0x08001FFF  resident stock bootloader (boot_flag=0x08001E00, board.c:33)
0x08002000..0x0800DFFF  application region (48 KiB; current image ends 0x0800DA00)
0x0800E000..0x0800E7FF  OpenFYT settings log: 4 x 512 B (STORE_BASE, STORE_PAGES=4, store.h:8-11)
0x0800E800..0x0800EFFF  trial log: 4 x 512 B (TRIAL_BASE, trial.h:16-25)
0x0800F000..0x0800FFFF  stock settings: 8 x 512 B (STOCK_BASE, import.h:13-16) — read once, never written
```

Settings page word layout (`store.c:7-31,98-133`):

| Word | Value | Details |
|---:|---|---|
| 0 | `MAGIC = 0x31535946` (`"FYS1"` LE) | Written **last** so an interrupted save leaves the previous record in force |
| 1 | `HEAD_OF(size) = (STORE_VERSION=1)<<16 \| size` | Allowed `size` tiers (bytes): **228** (SHORT/older), **260**, **348**, **372** (AUDIO_END), **408** (POWER_END), **412** (WORDS=103×4, full) |
| 2 | `sequence` | Newest valid record chosen by signed 32-bit distance (`store.c:41-47`) |
| 3 .. 3+size/4−1 | `Settings` data | Little-endian 32-bit words; trailing zero words omitted |
| 3+size/4 | `~crc` | CRC-32/ISO-HDLC (`crc_byte`, `prototype/runtime/crc.c:3-9`, poly `0xEDB88320`, init `0xFFFFFFFF`) over words `1..3+size/4−1`, fed byte-wise LSB first (`store.c:18-20`), stored complemented; verified against `zlib.crc32` |
| rest | `0xFFFFFFFF` | Erased |

- `store_load()` (`store.c:78-97`) tries `PART_NONE..PART_ALL`, resetting only the offending part (power limits, power policy, policy, macros, CAN options, **audio options** via `zero_parts[4] = {348/4, 24/4}` at `store.c:70`) before falling back to an older page. `settings_valid()` (`core.c:66-78`) calls `audio_options_valid()` at line 70.
- `store_save()` (`store.c:102-133`) picks a free page, else the oldest page that is neither current nor the kept newest SHORT page (kept for older-build downgrade), else reclaims `keep`. Never erases `PAGE_OTHER` (foreign version) unless no other page exists (`STORE_FOREIGN`). Triggered by `changed()` / `out.save` at least 2 s after edit (`T_SAVE=2000`), ≥10 s apart while driving (`T_SAVE_GAP=10000`), blocked when `!core_can_save()` (`core.c:2279`, `core.c:2359-2364`, `board.c:853-861`).
- `preset.c:5-23` applies `PRESET` runs (16-bit offset LE, count, bytes) when `preset[4] != PRESET_ID`; `_Static_assert`s pin `policy=204(24)`, `macros=228(32)`, `can_cfg=260(88)`, `audio=348(24)`, `power_cfg=372(36)`. `settings.example.json:12-17` is the canonical audio section schema.

### 3.5 Stock settings import (`import.c` / `import.h`) — audio consequences

Stock pages at `0x0800F000`, 8 × 512 B; page in force has word0 `0x0000EEEE` or `0xFFFFFFFF`, word1 `0`; words 2..127 are `(key<<16)|value` records (`key = byte_offset/2`, `SLOTS=126`), forming a `VALUES=124` / `TABLE=248` byte table; marker at `AT_MARKER=244` (key 122) = `0x56 0x56` (`MARKER=0x56`) or `0xA9 0x56` (`UPDATING=0xA9`, pending update; `import.c:8-11,21-45,114-131`, `import.h:8-12`).

Audio-relevant imported offsets into the 248-byte stock table (`import.c:9,81-100`):

| Stock table offset | Imported into | Rule |
|---:|---|---|
| `AT_LINES=0` | `Settings.lines` | masked with `LINES=0x13` (erased byte switches nothing on), `0xFE` limit |
| `AT_GAIN=159` | `Settings.gain` | ≤3 |
| `AT_STEER_OPT=6` | `lines |= LINE_STEER_OPT (0x40)` | only if value == 1 |
| `AT_BITS=4,5` | `Settings.bits[0..1]` | pair, affects `0C 00 01` ignore reverse wire (bit 0) |
| `AT_BACKLIGHT=158`, `AT_WINDOW=220`, `AT_MODE=224`, `AT_PANEL=160` | non-audio / reverse-facing panel | — |

**All 24 `AudioOptions` bytes and the 24 `Policy` bytes remain all-zero on import** (`settings_default()` sets them zero; `convert()` at `import.c:80-113` never writes them). Stock has no source/call/reverse gain overrides, amp delays or mute-span options. `import_stock()` returns `false` on `PLATFORM_L6315` (`import.c:116`).

### 3.6 Audio timing constants (SOURCE-VERIFIED, `core_internal.h:19-37`, `audio.h:7`)

| Constant | Value | Role |
|---|---:|---|
| `AMP_DELAY` | 6,500 ms | Default PB13 start after state request (`audio.c:28-32`) |
| `T_AMP_FREE` | 4,500 ms | Early explicit `01 00 57` allowed at/after this time with stock delay (`core.c:263`) |
| `T_AMP_OFF` | 90 ms | Minimum amp-off hold on power loss (`core.c:2035`) |
| `T_MUTE_PIN` | 10,055 ms | PA13 debug/SWD window before driven as mute (`core.c:2106`, `board.c:352`) |
| `T_SOUND`, `T_SOUND_BACK`, `T_SOUND_REVERSE` | 3,000 / 3,900 / 900 ms | PA13 silence after state request, dip recovery, reverse |
| `T_UNMUTE` | 900 ms | Default PB6 unmute lag (`core.c:2062`) |
| `T_TEMP_MUTE`, `T_TEMP_SOUND` | 2,900 / 2,050 ms | `01 AA 71` PB6 duration and extra PA13 duration (`core.c:602-605`) |
| `T_BEEP`, `T_BEEP_AGAIN` | 60 / 100 ms | Buzzer pulse and minimum retrigger gap (`core.c:272,642`) |
| `T_CRANK_HOLD` | 300 ms | Crank mute held after supply recovers (`power_mgr.c:250-252`, `core.c:2023-2025`) |
| `T_RADIO`, `T_RADIO_MUTE` | 112 / 1,910 ms | `01 A1 02 5A` and idle-source PA13 silence |
| `T_ACC`, `T_ACC_LOST`, `T_REVERSE`, `T_REVERSE_SHOWN` | 20 / 500 / 5 / 2,500 ms | Input debounce and reverse report |
| `T_LOW`, `T_OK` | 500 / 1,200 ms | Low-supply detection / recovery (`SUPPLY_LOW=64`, `SUPPLY_OK=70`) |
| `T_SAVE`, `T_SAVE_GAP` | 2,000 / 10,000 ms | Settings persistence throttle |

---

## 4. Host link command / opcode map (audio-relevant)

### 4.1 Wire framing and trial-proof exclusion (SOURCE-VERIFIED `core.c:99-111,1258-1288,998-1007`, `docs/protocol.md:7-20`)

`115200 8N1` on USART1 (PA9 TX, PA10 RX). Frame: `88 55 LEN_HI LEN_LO PAYLOAD[0..LEN-1] XOR`, `1 ≤ LEN ≤ 300` (`FRAME_MAX=300`, `TX_SIZE=1024`), `XOR = LEN_HI ^ LEN_LO ^ all PAYLOAD bytes`. Parser tries every start position and accepts only frames with matching XOR (`core.c:1259-1282`); partial frame timeout `T_FRAME=100` ms (`core.c:2328-2333`). Replies are built by `send_prefixed()`.

`heard_in()` (`core.c:998-1007`) **excludes** `0xF0`–`0xF6` and `0xEB` from trial-mode link proof (`HEARD_*`), although `parse()` still calls `alive(c)` on any valid frame (`core.c:1272`). `01 AA 56`/`60` = `HEARD_UP`; `01 00 00` = `HEARD_INIT`; other `01` = `HEARD_STATE`; `0x06,0x0A,0x0B,0x0C,0x32,0x61,0x67,0x7E,0x7F,0xB6` = `HEARD_SETTING`; other opcodes = `HEARD_OTHER`.

### 4.2 Stock host commands (audio-relevant) and OpenFYT behavior

Columns: **Cmd** = opcode/subcode; **Args/Reply** = payload bytes; **Gate** = when acted on; **Evidence** = `file:line` + docs/spec. All-zero policy/options = stock-identical unless noted.

| Cmd | Meaning / Args | Reply | Gate / notes | Evidence |
|---|---|---|---|---|
| `01 AA 56` | Host up, also lifts user mute | `01 00 89 56` | Ungated; `user_mute(false)` only if `unmute_lag_ds`, else direct clear; ends temp mute | `core.c:589-598`; head-unit.md:82,87 |
| `01 AA 60` | Host up | `01 00 89 60` | Ungated; ends temp mute; lifts `resuming` via `unmute()` but **does not** clear user mute | `core.c:589-598`; head-unit.md:154 |
| `01 AA 71` | Temp mute | none | PB6 mute `temp_mute_ds` (default 2,900 ms), PA13 `+2,050 ms`, `QUIET_TEMP` | `core.c:601-606`; head-unit.md:88,137 |
| `01 AA 5D`, `01 AA 70` | Power-cycle host | none | `ask_reboot()` sets `reboot` and `amp_off()` | `core.c:561-563,599` |
| `01 00 00` | Full state request | Full state burst (`announce`) | Requires settled ACC (`!power_table_held`); sets `ready`, `amp_session=amp_due=true`, `amp_at=now`; **repeated request is answered in OpenFYT, ignored by stock** | `core.c:513-560,663`; comparison.md:60 |
| `01 00 01` | Soft off | none | Ignored in reverse; `soft_at=now`, `amp_off()` | `core.c:664`; head-unit.md:86 |
| `01 00 05` | Mute toggle | `01 00 00 02` (muted) / `03` | Requires settled ACC; ignored except clearing `mute_kept` in reverse | `core.c:667-671,585-588` |
| `01 00 06` | Lift user mute | `01 00 00 03` | Sets `lag()` / `host_back`; in reverse only drops pending `mute_kept` | `core.c:672-675` |
| `01 00 52` | Key beep | `01 00 31 00` | Ignored if `beep_off` or within `T_BEEP_AGAIN=100` ms of last beep | `core.c:275-280,641-644` |
| `01 00 53`, `54` | Beep off / on | `01 00 30 n` | Requires `ready`; `53` also stops active tone (OpenFYT); updates `AUDIO_BEEP_IS_OFF` when `AUDIO_KEEP_BEEP` | `core.c:282-288,693` |
| `01 00 56`, `57` | Amplifier off / on (saved) | `01 00 56 n` | Requires `ready`; `line_command(LINE_AMP)` sets `lines` bit0, `amp_explicit_off`, `amp_want`, `TRACE_AMP_REQUEST`/`BLOCKED` (32/33) | `core.c:254-270,694` |
| `01 00 62`, `63` | Antenna off / on (saved) | `01 00 62 n` | Requires `ready`; `line_command(LINE_ANTENNA)` → PB7 | `core.c:206,257,695` |
| `01 00 42`, `43` | Handbrake report off / on (saved) | `01 00 24 n` | Requires `ready`; `line_command(LINE_HANDBRAKE)` → `01 00 06` report via `brake_state()` | `core.c:208-214,269,692` |
| `01 00 A0` | Lift PA13 mute | `01 00 00 05` | Ungated; `host_silence(false)` → `sound(c,0)` | `core.c:203,645` |
| `01 00 A1` | Hold silent after next interruption | `01 00 00 04` | Ungated; `host_silence(true)` | `core.c:203,647` |
| `01 00 A2` | Silence now | `01 00 00 04` | `silence(QUIET_HOST)` then `host_silence(true)` | `core.c:646-647` |
| `01 00 10`..`2C` | Audio source selection (19 mapped codes) | `01 00 04 n` only on change | Requires settled ACC; ignored when `reverse`; `01 00 1C` toggles call instead. Map: `10→00`, `11→02`, `12→01`, `14→04`, `15→05`, `17→07`, `19→09`, `1A→15`, `1E→07`, `1F→09`, `23..26→20..23`, `28..2C→41..45`, `18→08`, `1B→0E` | `core.c:615-627,653-661`; head-unit.md:163-177 |
| `01 00 1C` | Call start / end | `01 00 00 10` on start; `01 00 00 11`, `01 00 10 n` on end | Requires settled ACC; ignored in reverse; selects `c->call` | `core.c:629-634,677-684` |
| `01 09 n` | Send IR word n | none | Requires `ready` | `core.c:496-506,1147` |
| `01 00 76`, `77` | Fixed IR words | `01 00 79 n` | Requires `ready` | `core.c:696-698` |
| `0x30 [args]` | Lift PA13 timed mute | none | `sound(c,0)` | `core.c:1212-1213`; head-unit.md:157 |
| `0x76 <n>` | PA13 timed silence | none | `quiet_for(QUIET_PULSE, (n−1)*100+10 ms)`; `n=0` → `sound(c,0)` | `core.c:1231-1236`; head-unit.md:157 |
| `0x0B 05 <n>` | Gain 0..3 | `0B 06 n` | `s->gain`; PF0/PF1 atomic pair write (`gain_pins`); `gain_now` may differ via `audio_gain()` | `core.c:1199`; `board.c:81-90,587` |
| `0x0C <bit> <v>` | Option bits 0..15 | `0C <bit> 1/0` | Audio-relevant: bit 0 ignore reverse wire; bit 13 (`bits[1]&0x20`) camera power cutoff; bit 15 (`bits[1]&0x80`) manual panel | `core.c:1201-1205,2018,2245,235` |
| `0x06 20 <n>`, `0x06 23..26` | Heartbeat / panel window | `06 23..26` echo | Heartbeat `0xFF` disarms | `core.c:1191-1194` |
| `0x7C <n>`, `0x7E 00 hi lo`, `0x7F hi lo` | Fan, shutdown hold (s), suspend delay (min) | `7E 02 hi lo` | `7E` PA13 mutes for last 4 s of hold (`acc_hold_mute`) | `core.c:1237-1249,2304-2319`; head-unit.md:106 |
| `0x67 a b c`, `0xE9 ...` | CAN-box baud / pass-through | `67 a b c`, `E9 <rx>` | Shared USART2; CAN signal rules (`F5 06`) can feed `audio_reverse()` | `core.c:1224-1230,1173` |
| `0x74`, `0xE4` | Stock-only RAM housekeeping | none (echo only where stock answered) | **Accepted and ignored by OpenFYT** (`default: break`); stock `74` at `0x0800AFCC` splits 16-bit value into h/m/s by /60 into `0x20000BE0`; stock `E4` at `0x080098F2` handles CC–CF into RAM bitfield `0x20000B9C`; neither touches USART2 or audio pins | `core.c:1255`; comparison.md:53; CAPSTONE disassembly of `stock.bin` |
| `0xEB 00 01` | Hand over to resident bootloader | none | Blocked while `veh_moving(c)` (`F1 06`); logs `EVT_BOOTLOADER(10)`, `handover()` | `core.c:1174,885`; `board.c:317-325` |
| `0xF0`–`0xF6` | OpenFYT extensions (§4.3) | varies | Stock Android services ignore these opcodes | `docs/protocol.md:3`; `core.c:1175-1181` |

**Stock-vs-OpenFYT audio differences observed/documented** (MODEL/DOCUMENTED + BINARY-OBSERVED):
1. Amplifier rise: stock 6–7 s after state request (early `57` from 4.5 s), OpenFYT fixed 6.5 s unless `amp_start_ds`/`amp_warm_ds` configured (`docs/comparison.md:107,172`; `core.c:263`).
2. Repeated `01 00 00`: stock silent, OpenFYT full state again (`core.c:663`, `docs/comparison.md:60`).
3. Silent host with ignition off: stock power-cycles indefinitely, OpenFYT switches fully off (`docs/comparison.md:88`).
4. Beep `01 00 53` stops an in-flight tone in OpenFYT (`core.c:284`, `specifications/head-unit.md:156`).
5. PA13 line release at `T_MUTE_PIN=10055` ms is reproduced, but boot host timing can shift the first edge (`compare.py:355`).
6. Stock ~140 `(01 group, code)` pairs in groups `01`–`04`, `0A` and ~140 host messages (`01 07 20`, `01 07 30`, `01 38 50`, `01 38 60 40`) have **no reproduced pin/audio effect**; OpenFYT does not implement them (`docs/comparison.md:49-51`). Only `01 01 11`, `01 01 20`, `01 02 A0`–`A4`, `01 0A 40` are handled (`core.c:1149-1152`).
7. Stock 5 active option bits (`0A` bit6, `0C` bit0, bits 11, 13, 15) are implemented; remaining 19 are stored/echoed only (`docs/comparison.md:52`; disassembly anchors `0x08002570`, `0x08002680`, `0x0800288E`, `0x08002366`, `0x0800902E`, `0x080074A6` verified in `stock.bin` by Capstone).

### 4.3 OpenFYT extensions `0xF0`–`0xF4`: exact audio byte maps

All payload lengths/offsets below verified by EMITTED harness (§1) plus `docs/protocol.md` and `core.c`.

**`F0` — Health (23 B payload)** `core.c:770-780`: `F0 01`, reset_cause, storage, power, boots(u16 BE), faults(u16 BE), stack_free(u16 BE), uptime_s(u32 BE), dropped(u16 BE), bad_frames(u16 BE), trial[4] (`trial_report`, `trial.c:118-122`, bit7 = unstorable `NO_STORAGE=0x80`). Audio relevance: stack headroom, save failures/health, trial state.

**`F1` — Policy / control** `core.c:799-853`:
- `F1 00` → `F1 00` + 24 B `Policy` (26 B total; EMITTED 26).
- `F1 01 <offset:0..23> <value>` → `F1 01 <offset> <value>`; invalid → `F1 FF 01 <offset>`.
- `F1 04` + 24 B → `F1 04 00` or `F1 FF 04 FF`.
- `F1 02 <temp_c:0..150>` → `F1 02 <temp_c> <fan_on>` (thermal fan + `AUDIO_BEEP_WARN` threshold).
- `F1 03 <r> <g> <b> <night_pct>` → `F1 03` + 4 B.
- `F1 05 <0|1>` → `F1 05 <0|1>` absolute user mute (PB6); repeated write changes nothing.
- `F1 06 <flags> <speed_kmh> <illum_pct>` → echo 5 B; `flags` bits: 0 night, **1 reverse (OR with physical reverse wire → `audio_reverse()`)**, 2 handbrake (AND fail-closed), 3 driver door, 4 moving/vehicle-speed interlock; expire after 5 s (`core.c:831-837,1891-1892`, `docs/protocol.md:86-98`).

**`F2` — Live diagnostics (70 B payload, EMITTED 70)** `core.c:855-884`, `docs/protocol.md:155-202`. Audio-relevant bytes (payload offsets, `F2` = +0, version = +1):
- `+13 dig_in` bit3 = PA13 mute high (`c->out.mute == PIN_HIGH`, kept here because `dig_out` full).
- `+14 dig_out` bit5 = PB6 unmute high, bit6 = PB13 amp high, bit7 = PB7 antenna high.
- `+56 gain` = `set.gain` (0..3), `+57 mute_reason` = 8-bit PB6 mute mask.
- `+58 audio_flags` = `audio_diag` byte 0 (`audio.c:136-144`): bit0 `user_muted`, bit1 `waiting_host` (`c->muted`), bit2 `pa13_released` (`out.mute==PIN_RELEASED`), bit3 `host_silent`, bit4 `beep_enabled` (`!c->beep_off`), bit5 `amp_saved` (`set.lines & LINE_AMP`), bit6 `amp_explicit_off`, bit7 `amp_released` (`out.amp==PIN_RELEASED`).
- `+59 amp_state` = `audio_amp_state()` (`0` off, `1` pending, `2` warming, `3` on, `4` stopping, `5` inhibited; `core.h:214`).
- `+60 source`, `+61 call`.
- `+62..63 amp_remaining` (u16 BE ms), `+64..65 pa13_remaining` (u16 BE ms, quiet or debug-release timer; `audio.c:135`).
- `+66 pa13_cause` (`QUIET_NONE=0`, `DEBUG=1`, `POWER=2`, `HOST=3`, `START=4`, `TEMP=5`, `SOURCE=6`, `PULSE=7`, `REVERSE=8`, `DIP=9`; `core.h:213`).
- `+67 settings_state` = `0` clean, `1` dirty/outstanding, `2` save failed (`audio.c:148`).
- `+68 gain_now` = `audio_gain()` output (differs from `+56` when source/call/reverse override active).
- `+69 mute_more` = `c->mute_more | (out.beep||beep_more ? 8 : 0)`: bit0 `MORE_GAIN`, bit1 `MORE_SOURCE`, bit2 `MORE_REVERSE_LAG`, bit3 `MORE_BUZZER` (`core.h:216`, `audio.c:149`).

EMITTED F2 payload (test pattern) confirms offsets: `... +56=01, +57=55, +58=5B, +59=04, +60=0E, +61=01, +62..63=0309, +64..65=0000, +66=03, +67=02, +68=02, +69=0A`.

**`F3` — Black-box (`13+4*count` or `13+6*count` with `F3 02`)** `core.c:885-903`: `F3 <1|2> fault_pc(u32 BE) fault_lr(u32 BE) bus_errors(u16 BE) count(u8) events[]`; each event `up_s` (u16/u32 BE), `code`, `arg`. Audio-relevant event codes (`core.h:179-184`, `docs/protocol.md:225-249`): `12 EVT_CRANK_MUTE` (raw supply ADC), `13 EVT_AMP` (1 on / 0 host off / 2 power going), `14 EVT_MUTE` (`mute_reason` or 0), `15 EVT_OVERTEMP` (°C), `1 EVT_BOOT` (reset_cause). Consecutive `13`/`14` entries collapse to first+latest (`core.c:79-96`).

**`F4` — Maintenance** `core.c:920-996`, `docs/protocol.md:253-296`:

| Sub | Request payload (after `F4`) | Reply payload | Audio relevance / gating |
|---:|---|---|---|
| `01` | — | `F4 01 00` | Resets 24 B `Policy` only; **does not reset AudioOptions** (`core.c:922-929`) |
| `02` | — | `F4 02 <b3 b2 b1 b0:u32 BE> <version ASCII>` | Bit 16 = 68-byte F2 extended audio diagnostics; bit 22 = audio options/timeline/counters. Mask `0x00FFFFFF` full; EMITTED masks per §2.5 |
| `03` | — | `F4 03 00` | Clears CAN counters, not audio counters (`core.c:934-945`) |
| `04` | `<id:u32 BE>` | `F4 04 02` arm, `00` commit, `01` fail | Two-step 5 s bench confirmation of trial image; `core_confirmed()` reply via `board.c:843-848` |
| `05` | — | 23 B (`F4 05` + 22) | `image_id` u32, `reset_flags`, `fault_ipsr`, `fault_sp` u32, `uart_ore/fe/ovf` u16 each, fan mode, overtemp flag, save_failures, saves u16 (`core.c:955-964`) |
| `06` | — | `F4 06` + 32 B | Steering macros (`FEATURE_MACROS`) |
| `07` | `<slot> <key> <trigger> <action> <arg>` | `F4 07 <slot> <0 ok\|1 refused>` | Macro write (`FEATURE_MACROS`); action `1` = mute |
| `08` | — | `F4 08` + 228 B | Raw `Settings` bytes `0..227` (excludes audio options) |
| `09` | — | `F4 09` + 249 B (`AUDIO_TRACE`) | Audio timeline; gated by `FEATURE_AUDIO_LOG` (`core.c:974`) |
| `0A` | — or `<01>` to clear | `F4 0A` + 34 B (35 B total) | Audio counters; gated by `FEATURE_AUDIO_LOG` (`core.c:976-980`) |
| `0B` | — | `F4 0B` + 24 B (26 B total) | Read `AudioOptions` (`core.c:981-982`), **unconditional** |
| `0C` | `<24 B AudioOptions>` | `F4 0C 00` or `F4 0C 01` | Write `AudioOptions` (`core.c:983-995`), **unconditional** |

`F4 09` exact layout (`audio.c:151-163`, `control.py:168-172`): `+0 F4, +1 09, +2 01, +3..6 c->now (u32 BE ms), +7..8 a->traced (u16 BE), +9 count (u8, ≤40)`, then `count × 6 B`: `trace_at (u32 BE ms), trace_sig (u8), trace_val (u8)` oldest first. Ring `TRACE_MAX=40`; `audio_note()` wraps `traced` back by `TRACE_MAX*1000=40000` once it reaches 60,000 (`audio.c:65-72`). Command-only signals 32/33 (`TRACE_AMP_REQUEST`, `TRACE_AMP_BLOCKED`) are written via `audio_note()` in `line_command()` (`core.c:264`), not in the level array.

`F4 0A` exact layout (`audio.c:164-179`, `control.py:184-190`, EMITTED 35 B):
`+0 F4, +1 0A, +2 01`, `+3..4 amp_starts (u16 BE)`, `+5..6 amp_stops`, `+7..8 amp_blocked`, `+9..10 crank_mutes`, `+11..12 gain_changes`, `+13..16 amp_ms/1000 (u32 BE)`, `+17..18 muted_now_ms`, `+21..24 longest_mute_ms`, `+25 supply_min`, `+26 supply_amp`, `+27 set.gain`, `+28 gain_now`, `+29..32 ms since amp_on_at (u32 BE, 0 if PB13 not high)`, `+33 source`, `+34 call`.

**`F5`/`F6` audio-adjacent** (`core.c:1011-1106`, `power_mgr.c`): `F5 06` CAN rules may set `CAN_SIG_REVERSE=1` → `c->can_reverse` → `audio_reverse()`; `F5 00` status bit 5 reports reverse. `F6` supply/low thresholds and profiles gate `audio_up()` indirectly via `c->low`/`PWR_RUN`. Neither opcode carries audio-sample data.

### 4.4 Feature exposure matrix (implemented vs UI/config-gated)

| Capability | Firmware | Exposed in companion / CLI | Gate / limitation |
|---|---|---|---|
| All 24 `AudioOptions` bytes (7 gain slots, call/reverse gain, 4 mute/delay bytes, amp start/warm/rest, reverse lag, 3 beep flags) | `F4 0B/0C` | `AudioScreen.java:79-104` (all sliders/toggles + per-source gain), `control.py:651-689` (`audio-config`, `openfyt.audio/1`), `settings.example.json:12-17` | `AUDIO_BEEP_IS_OFF` hidden from option editors (`control.py:198`, `AudioData.java:36`); `reverse_lag_ds` requires `POLICY_REV_MUTE`; all zero = stock |
| Audio-relevant `Policy` bytes (6,7,16 bit1/4/5,17..20,23) | `F1 00/01/04` | `PolicyScreen.java:127,160-173` + `AudioData.java:80-105` profiles | `POLICY_AMP_ALWAYS_ON` overridden by `01 00 56`; `POLICY_REV_MUTE` gates reverse mute & `reverse_lag_ds`; `overtemp_c` gates `AUDIO_BEEP_WARN` |
| `F2` 70-byte audio diagnostics | `core.c:855-884` | `control.py:152-165`, `AudioData.java` `DiagSnapshot`, `DashboardScreen`/`AudioScreen` | Prefix readers 29/56/58/68/70 B supported (`docs/protocol.md:337`) |
| `F4 09` 40-entry timeline, `F4 0A` 35-byte counters | `audio.c:151-179` | `AudioScreen.java:112-114,257-268`, `control.py:828,929` | **Disabled by `FEATURE_AUDIO_LOG=0`**; RAM-only (lost on reboot); 32-bit ms wraps after 49.7 days |
| `F1 06` host vehicle state bridge | `core.c:831-837` | `OpenFytProtocol.java:434` (`cmdVehicleState`), `DrivingStateBridge.java` | bit 5 (`CAN ACC`) reserved; 5 s expiry; bit1 reverse ORs wire, bit2 handbrake ANDs wire |
| `F5` CAN signal rules (`target=1` reverse) | `core.c:1041-1085` | `CanBusScreen.java` | Off by default (`CanConfig` all zero); `FEATURE_CAN=0` disables |
| `F4 02` bit 16 / bit 22 / `F4 05` | `parts.h:32-36`, `core.c:933,955` | `OpenFytProtocol.java:397`, `control.py:747` | Feature bits are build-time only; no runtime DSP capability bit exists |
| Stock-only `0x74`, `0xE4`, ~140 unconfirmed `01 xx yy` pairs | Not implemented | Neither UI nor CLI | Model showed no pin/audio effect (`docs/comparison.md:49-55`); no protocol evidence to implement |

**No DSP/EQ/fader/crossover/limiter capability exists in firmware or protocol**, and no feature macro enables one. See `agent8-advanced-features.md` (`FEAT-001..016`) for future gated proposals; do not treat those as present.

---

## 5. Stock MCU / bootloader relationship and available RE artifacts

### 5.1 Resident bootloader and stock image facts (SOURCE-VERIFIED + BINARY-OBSERVED)

- `board.c:33` fixes `bootloader=0x08000000`, `application=0x08002000`, `boot_flag=0x08001E00`. `remap_to()` writes `REMAP=0x40024C30` (`board_l7870.h:21`, `board.c:288-292`).
- `enter_bootloader()` (`board.c:295-314`) disables all interrupts/peripherals, restores PA13/PA14 to SWD AF0 (`ga[9]=0x10000440`, `ga[0]` mode bits `0x28000000`), switches to HSI, sets boot flag, remaps to 0x08000000, then loads initial MSP and reset vector from `REG(bootloader)`/`REG(bootloader+4)` and branches — **no reset**, so host rails stay powered.
- `handover()` (`board.c:317-325`) first silences audio: PB6 low, PA13 high (if not released), `stop_wave()` (PA12 low), PB13 low; optionally restores PB14/PB3 host power; saves pending `Settings` if supply is good; then `enter_bootloader()`.
- Handover triggers: `EB 00 01` while stationary (`core.c:1174`), crash streak ≥8 (`board.c:698`), 3 consecutive `image_valid()` failures (`board.c:714-718`), trial expiry (`board.c:838-841`, `trial.h`), or hardware recovery chord (both panel ladder rows `<0x40` for 1,500 ms when `POLICY_HW_RECOVERY` set and uptime ≥3,000 ms; `core.c:2213-2218`).
- Stock settings at `0x0800F000`–`0x0800FFFF` are **never written** by OpenFYT; one-time import occurs only when `store_load()` returns `STORE_EMPTY` and `store_blank()` is true (`board.c:678-683`).
- `build-incident/stock.bin` (2026.07.21 17:25:34 `NOR_53_L7870_N32P48F64_3G_E60_V:1.0_FYT`, 44,265 B at 0x08002000..0x0800CCE9) **is the exact baseline** named in `docs/comparison.md:3`, and is byte-identical to `build-incident/stock-recovery/Stm32ud.bin`. Its `stock.hex` is the Intel HEX form. This is the only stock MCU binary in the repo; no symbols or source exist for it. Reverse-engineering anchors verified by Capstone Thumb disassembly: `0x0800AFCC` (`74` handler), `0x080098F2` (`E4` handler), `0x08002570`/`0x08002680`/`0x0800288E` (0A bit6 reads), `0x08002366`/`0x0800902E`/`0x080074A6` (0C option bit reads), `0x0800CA8C` (PA10 falling-edge counter) and `0x0800279E` (7-edge check, cited in `docs/comparison.md:92`).

### 5.2 What exists for reverse engineering stock audio behavior

| Artifact | Use | Limitation |
|---|---|---|
| `build-incident/stock.bin`, `stock.hex`, `stock-recovery/Stm32ud.bin` | Primary stock MCU binary; disassembly of command dispatch, option bits, pin writes, timing loops | Stripped, no symbols/source; no runtime measurements |
| `build-incident/stock-recovery/lsec6318update` | Stock Android recovery updater: confirms MCU update flow, version checks, STM32UD checksum, `VaudioShow` copy | Contains no Android vendor audio HAL/DSP firmware; only update logic + strings |
| `build-incident/manual.pdf` / `manual.txt` | Official N32G031 user manual V2.5.0: register map (§2.1 Table 2-1), GPIO/TIM/USART/ADC/DMA/I2S/I2C definitions | MCU datasheet only; **not** a head-unit schematic or amplifier datasheet |
| `target/n32g031/machine.py`, `rig.py`, `tests/compare.py`, `tests/audio_compare_test.py`, `tests/scenario_test.py` | Behavioral machine model of stock + OpenFYT, ~200+ audio scenarios and accepted differences | Model is behavioral; interrupts do not preempt; no analog/electrical/audible behavior (`machine.py:1-8`, `docs/audio-board-validation.md:3`) |
| `target/n32g031/scenarios/*.txt` (esp. `audio.txt`) | Replayable host-command/pin expectations | Synthetic, not captured from hardware |
| `docs/comparison.md`, `specifications/head-unit.md`, `docs/audio-checklist.md`, `docs/audio-board-validation.md` | Documented model-derived stock behavior and bench plan | Explicitly state nothing was measured on a board |

### 5.3 Explicitly NOT available in this repo (UNKNOWN)

- **Vendor DSP firmware / audio-codec firmware** for the UIS7870 SoC or external DSP.
- **Amplifier firmware, amplifier register map, fault/current/temperature telemetry or amplifier control bus** (no amp status pins identified).
- **Android vendor audio HAL / library binaries / stock FYT service APKs** (`libaudio*.so`, `com.syu.ms`, vendor `audio_policy_configuration.xml`, etc.). `android/OpenFYT-Companion.apk` is OpenFYT's own companion only.
- **Head-unit board schematic, PCB netlist, connector pinout, gain-resistor network, amplifier/codec datasheets, or measured voltages/currents/dB.**
- **Physical stock host-link captures** (raw `88 55` logs from a real unit), **real stock settings-page flash dump** (the `0x0800F000` table decoded in `import.c` is derived from the stock binary, not a dumped unit), and **the older 2023.10.19 stock build** mentioned in `specifications/head-unit.md:145`.
- **Any stock binary for GD32E230/other controller variants** in this checkout (`build.py:118-129` only packages a `N32` name).

### 5.4 Physical hardware analysis required to go further (procedures, not results)

1. **Board identification & preservation:** record board revision, silkscreen, amplifier/codec part numbers, harness, firmware version (`E0` string), `F0`/`F4 02`/`F4 05`, and a read-only SWD flash dump of `0x08000000..0x0800FFFF` before any change (`docs/single-unit-runbook.md`, `docs/audio-board-validation.md:9-13`).
2. **SWD + UART host-link capture:** tap USART1 PA9/PA10 (at stock, before replacement) and PA13/PA14 SWD with a probe whose PA13 bias effect is documented; capture cold start through `01 00 00`, `01 00 57`, ignition-off, sleep/wake, reverse and `EB 00 01` with a common time base. Note PA13 is shared with SWDIO for the first 10 s (`board.c:352`) and PA14 with SWCLK/USART2_TX (`board.c:572`), so probe attachment can change PA13 bias.
3. **GPIO / analog scope capture:** PB6, PA13, PB13, PB7, PF0/PF1, PA12 (2 kHz buzzer), PA11 IR, PB14/PB3 host power, supply ADC PA1, with rated loads and probe points established first; exercise all 16 gain codes and the amp sequence on stock vs OpenFYT (`docs/audio-board-validation.md:15-25`).
4. **Vehicle CAN/host traffic capture:** log `E9`/USART2 CAN-box frames and `F1 06`/vehicle-reported reverse/illumination/speed to establish whether stock Android or CAN drives reverse ducking and gain (MCU has no such authority by itself).
5. **Android device inventory:** `pm list packages`, `lshal`, `dumpsys media.audio_policy`, `/dev` bus scan, vendor partition inventory to identify codec/DSP/HAL ownership; do not assume any DSP capability before this.

---

## 6. Proposals `RE-001`..`RE-010`

Each proposal is **proposal-only** and gated behind a read-only or explicitly authorized discovery procedure. "Required register fields" lists the exact observed/needed fields; no undocumented register address, command or hardware capability is asserted.

### RE-001 — Bind and publish the stock baseline binary identity (P0, READ-ONLY)
- **Required register fields:** application base `0x08002000`, `stock.bin` size `44,265 B`, end `0x0800CCE9`, version string @`0x08002280`, family @`0x08002200`, product @`0x08002240`, vector reset `0x0800CCB5`, SHA-256 `a5781204...cee375`, stock settings `0x0800F000` (8×512 B), `OFCK` absent.
- **Discovery procedure:** re-hash `stock.bin`, `stock.hex`, `stock-recovery/Stm32ud.bin`; extract `.info` and vector table; produce a symbol-less function/command-table map with Capstone Thumb around the verified anchors in §5.1.
- **Acceptance:** all three stock MCU artifacts decode to one identical image; every cited anchor resolves to a plausible Thumb function; no new hardware claim made.
- **Overlap:** Agent 1 `DSP-001`; `docs/comparison.md:3`.

### RE-002 — Extend the stock-vs-OpenFYT audio command sweep to all power states (P0, MODEL + LIVE CAPTURE)
- **Required register fields:** all `01 xx yy` / `0x0B` / `0x0C` / `0x30` / `0x76` / `0x7E` / `0xF1` / `0xF2` / `0xF4` commands in §4.2–4.3, reply payloads, gating flags (`c->ready`, `power_table_held()`, `c->reverse`, `c->call`, `c->soft`, `PWR_*`), `mute_reason`, `mute_more`, `audio_flags`, `amp_state` (F2 +56..69).
- **Discovery procedure:** run `compare.py` sweeps from cold, settled, reverse, call, soft-off, suspended and PA10-wake states with `--audio-trace`; compare against a real stock UART capture (§5.4.2) before closing differences.
- **Acceptance:** zero unexplained pin/frame differences under the accepted list in `compare.py:345-375`; every accepted difference has a documented cause and file:line.
- **Overlap:** `agent9-compatibility.md` `COMP-*`; `agent2-amplifier-integration.md`.

### RE-003 — AudioOptions / Policy register-contract confrontation test (P0, HOST)
- **Required register fields:** `AudioOptions` bytes 0..23 with limits `[4,4,50,100,100,150,150,50,15,0]` for bytes 14..23 + 7×(gain≤4); `Policy` bytes 6,7,16 (`0x7F`),17..20,23; `STORE_VERSION=1`; `F4 0B` 26 B, `F4 0C` 25→3 B, `F1 00` 26 B, `F1 01` 4 B, `F1 04` 25→3 B.
- **Discovery procedure:** generate boundary and out-of-range vectors from `presets.py:18-27` and `core.c:37-50`; run against `/tmp/agent5_emit` and `build/n32g031-core-tests`; assert NACK replies and unchanged stored bytes.
- **Acceptance:** emitted limits match `audio_options_valid` disassembly 0x0800A7DC and `policy_valid` 0x08004300 for every offset; bit 3 state masking verified.
- **Overlap:** `agent4-audio-quality.md` `AQ-*`; `docs/audio-checklist.md:35`.

### RE-004 — Diagnostic decoder conformance for `F2`, `F4 09`, `F4 0A`, `F3` (P1, HOST)
- **Required register fields:** F2 +13 bit3, +14 bits5/6/7, +56..69 as §4.3; F4 09 10+6×count (0..40); F4 0A 35 B (`+3..34`); F3 `13+4*n`/`13+6*n` with event codes 12..15.
- **Discovery procedure:** use `/tmp/agent5_emit` golden vectors at 29/56/58/68/70-byte F2 prefixes and `control.py:152-190` + `AudioData.java` decoders; add negative tests for short/incomplete frames (`docs/audio-checklist.md:57`).
- **Acceptance:** exact integer/bit agreement on all golden vectors; no `0` substituted for unknown fields.
- **Overlap:** `AND-` / `AQ-` decoder notes; `docs/audit/notes/agent5-perf.md`.

### RE-005 — Stock settings page forensic decode (P1, GATED READ-ONLY SWD)
- **Required register fields:** `0x0800F000` word0 `0x0000EEEE`/erased, word1 `0`, words 2..127 `(key<<16)|value`, `VALUES=124`, `TABLE=248`, `AT_LINES=0`, `AT_GAIN=159`, `AT_STEER_OPT=6`, `AT_BITS=4`, `AT_MARKER=244` = `0x56 0x56` or `0xA9 0x56`; OpenFYT tiers 228/260/348/372/408/412 with `0x31535946` magic and `~crc`.
- **Discovery procedure:** with written owner authorization, read-only SWD dump of `0x0800E000..0x0800FFFF` from an unmodified unit; decode with `import.c` offsets; compare with the unit's observed gain and AMP/ANT setting before replacement.
- **Acceptance:** recovered values satisfy `settings_valid()` and match observed stock audio state; record digest of the dump outside production source.
- **Gate:** no erase/program; no flash dump committed into the repo if it contains sensitive/variant data.
- **Overlap:** `docs/storage.md:26-34`, `COMP-*` compatibility notes.

### RE-006 — Physical pin/gain truth table and electrical limits (P0, BENCH-GATED)
- **Required register fields:** `board_l7870.h:30-35` pin IDs `PB6` unmute, `PA13` mute, `PB13` amp, `PB7` antenna, `PF0` gain0, `PF1` gain1, `PA12` buzzer; `Pin` enum `{LOW=0,HIGH=1,RELEASED=2}`; gain code 0..3 as `(PF0,PF1)` = `(0,0),(1,0),(0,1),(1,1)`; released-pin bias; amp polarity; output transients.
- **Discovery procedure:** execute `docs/audio-board-validation.md:15-25` on an isolated fixture with rated loads, scope, and explicit SWD-probe-on/off comparison; level-match stock vs OpenFYT.
- **Acceptance:** signed gain-order/ΔdB/headroom table, measured PA13 bias during the 10 s debug window, sleep/wake current, and amp settle time recorded; every acceptance cell has instrument evidence.
- **Gate:** do not drive unknown/shared pins, do not assign dB labels or enable `POLICY_AMP_ALWAYS_ON` defaults before measurement.
- **Overlap:** `AQ-001`, `AQ-003`, `docs/audio-checklist.md:31,65`.

### RE-007 — Live stock host-link timing capture (P0, BENCH-GATED)
- **Required register fields:** `01 AA 56/60/71`, `01 00 00/05/06/52/53/54/56/57/62/63/A0/A1/A2/10..2C/1C`, `0x30`, `0x76`, `0x0B 05`, `0x74`, `0xE4`; timing constants in §3.6; PA13 debug window `T_MUTE_PIN=10055`; amp rise 6–7 s stock vs 6.5 s OpenFYT.
- **Discovery procedure:** passive UART tap on PA9/PA10 + scope on PB6/PA13/PB13/PF0/PF1 during stock cold start, ignition-off, reverse, call, suspend/wake; timestamp frames and pin edges on one clock.
- **Acceptance:** stock frame sequence and edge timings reproduced as a JSONL fixture; every deviation from `compare.py` ACCEPTED list classified (stock version difference vs model artifact).
- **Gate:** passive capture only; no flashing or injection during stock baseline.
- **Overlap:** `RE-001`, `RE-002`, `COMP-*`.

### RE-008 — External audio path / DSP / amplifier capability discovery (P1, DEVICE-GATED)
- **Required register fields (required before any DSP proposal):** codec/DSP vendor+device ID, control bus (I2C/SPI/UART address and pins), amplifier model/fault/temp/current registers, Android audio HAL library path and vendor service identity, board-map ID. **Current value for all: UNKNOWN.** No addresses may be invented.
- **Discovery procedure:** read-only ADB inventory (`pm list packages`, `lshal`, `dumpsys media.audio_policy`, `/dev` nodes), vendor partition inspection, PCB/silkscreen/trace inspection, and stock Android audio HAL disassembly on the device.
- **Acceptance:** explicit capability table with source evidence per row; all unsupported capabilities remain `UNKNOWN` rather than `0`.
- **Gate:** no external I2C/SPI/I2S register read/write proposal until bus and device identity are verified; never share USART1 (host) or USART2 (CAN-box).
- **Overlap:** `DSP-001..004`, `FEAT-001`, `HW-06` in `agent8-advanced-features.md`.

### RE-009 — Build-variant feature-mask and response matrix (P1, HOST + BINARY)
- **Required register fields:** `FEATURE_BITS` 24-bit mask (`parts.h:32-36`), `F4 02` 4-byte BE reply, `F4 09`/`0A`/`0B`/`0C`, `F2` 70 B, `--without` set `{power,can,macros,audio-log,all}`.
- **Discovery procedure:** rebuild or inspect every `build-m0/n32g031/features/*/openfyt.elf`, emit `F4 02`, `F4 09`, `F4 0A`, `F4 0B`, `F2`, and compare masks against §2.5 table.
- **Acceptance:** every built variant's `F4 02` mask and request silence matches `F4 02` bit definitions and `docs/protocol.md:256`; binary `maint_command` size and symbol set match the `--without` defines.
- **Overlap:** `docs/protocol.md:335-339`, `agent3-android-integration.md` `AND-*`.

### RE-010 — Bootloader handover audio-quiet verification (P1, MODEL + BENCH-GATED)
- **Required register fields:** `bootloader=0x08000000`, `application=0x08002000`, `boot_flag=0x08001E00`, `REMAP=0x40024C30`, PA13/PA14 AF0 restore (`GPIOA` `ga[9]=0x10000440`, `ga[0]` mode bits `0x28000000`), `PB6=PIN_LOW`, `PB13=PIN_LOW`, `PA12` stopped, `PB14`/`PB3` host-power policy; `OFCK`/CRC `image_valid()`; trial log `0x0800E800` 4×512.
- **Discovery procedure:** verify `handover()` ordering in `board.c:295-325` and `board_audio_test.py`; then capture stock vs OpenFYT `EB 00 01`, recovery chord and trial expiry on the bench fixture (`docs/audio-board-validation.md:20`).
- **Acceptance:** PB6 falls before PB13 is disabled; PA12 stops low; PA13 available to a probe during early recovery; host rails stay powered if already on; no uncharacterized transient.
- **Overlap:** `REL-*` reliability notes; `docs/single-unit-runbook.md`.

---

## 7. Overlaps and residual unknowns register

### 7.1 Overlaps with sibling agents (for lead de-duplication)
- **Agent 1 (DSP architecture):** confirmed independently its boundary facts — no DSP/codec/I2S/SPI/I2C MMIO in `stock.bin` or `openfyt.bin`; N32G031 manual confirms those peripherals exist on the chip but are unused. `RE-001`, `RE-008` complement `DSP-001..004`.
- **Agent 2 (amplifier integration):** pin timing and `F2` audio flags in §3.6/§4.3 are shared evidence; `RE-006`, `RE-010` require its bench gates.
- **Agent 3 (Android integration):** `AudioScreen.java`, `AudioData.java`, `OpenFytProtocol.java`, `PolicyScreen.java` UI exposure facts in §4.4 overlap `AND-001..010`; our contribution is the firmware-side exact byte contract.
- **Agent 4 (audio quality):** `docs/audio-checklist.md` and `docs/audio-board-validation.md` gates are reused, not duplicated; `RE-006`/`RE-008` are the RE prerequisites for `AQ-001`/`HW-06`.
- **Agent 8 (advanced features):** our §4.4 explicitly marks all DSP/EQ features absent; `FEAT-001..016` proposals remain theirs, gated by `RE-008`.
- **Agent 9 (compatibility):** `RE-002` and `RE-007` supply the binary/protocol evidence for `COMP-*`; `RE-001` binds the exact stock baseline digest.
- **Prior `agent5-perf.md`:** separate namespace (`PERF-`), distinct scope; no ID collision.

### 7.2 Unknowns (explicit, not inferred)
1. Physical meaning, load, polarity, bias and audible effect of PB6, PA13, PB13, PB7, PF0/PF1, PA12 on a real L7870 board (all pin names are inferred from host commands).
2. Gain code direction and ΔdB per code; whether `AudioOptions.source_gain` slots refer to specific media sources beyond the reported `01 00 04` byte.
3. Amplifier identity, enable polarity, turn-on/turn-off noise, protection/fault feedback and current draw.
4. Stock Android audio HAL, DSP control API, codec configuration and whether stock EQ/volume/ducking exist outside the MCU.
5. Real stock host-link traffic timing outside the machine model; older 2023.10.19 stock build behavior.
6. Real stock settings page contents at `0x0800F000` and how often stock writes it.
7. Flash erase/program latency, brown-out behavior during a settings write, sleep current, clock accuracy on silicon.
8. Whether other board revisions/variant tags (`SHTU`, `YIN`, `AYI`, `E60`) have different audio wiring — variant strings are update-acceptance tokens only (`docs/comparison.md:223`).
