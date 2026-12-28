# Agent 1 — DSP Architecture & Signal Processing Audit

**Repository:** `/Users/nicolaskheirallah/Documents/GitHub/OpenFYT-MCU` (working tree, 2026-12-28)
**Scope:** complete DSP / audio-processing architecture that actually exists in source and built artifacts; AudioOptions/Policy/command/register/GPIO enumeration; capability classification; computationally defensible improvements.
**Approval gate:** read-only audit. No production source, firmware, config, header, CMake, test data or binary was modified. This note is the only file written.

## Evidence labels used throughout

| Label | Meaning |
|---|---|
| **(1)** | Source-code evidence (C, Java, linker script, build script) |
| **(2)** | Configuration / protocol / specification evidence (docs, scenarios, settings schema) |
| **(3)** | Hardware-level evidence (register addresses, pin maps, bus/peripheral facts from source; *not* physical measurement) |
| **(4)** | Measurement evidence (emulator instruction/size counts, static binary inspection; *not* bench electrical/acoustic measurement) |
| **(5)** | Unverified hypothesis / requires device or bench confirmation |

All paths are relative to the repository root. `file:line` anchors refer to the current working tree.

---

## 1. Executive verdict

**There is no DSP, no audio signal-processing pipeline, and no audio sample path anywhere in this repository.** (1)(4)

The N32G031 firmware is a **control-plane MCU**: it parses framed serial commands from the FYT Android host and asserts/releases GPIO lines that gate an external amplifier, a second mute line, a 2-bit hardware gain code, an antenna relay, a fan, panel lighting and a buzzer. No PCM sample, audio buffer, filter, coefficient, EQ band, crossover, delay line, sample-rate converter, FIR/IIR kernel, codec initialization, I2S/TDM/I2C/SPI audio bus transaction, or codec register write exists in `target/n32g031/app/`, in `android/src/`, in `build-m0/n32g031/openfyt.{bin,elf}`, in any `build/audio-reviewed/build-m0/n32g031/features/*/openfyt.bin` variant, in `android/OpenFYT-Companion.apk`, or in the stock MCU image `build-incident/stock.bin`. (1)(4)

Positive anchors for the negative claim:

* `target/n32g031/app/audio.h:5-6`: "Sound options, the state shown to tools, and the record of what the sound lines did. The rules that switch the lines are in core.c. Nothing here changes an output." (1)
* `target/n32g031/app/audio.c` (179 lines): `audio_options_valid`, `audio_up`, `audio_reverse`, `audio_gain`, `audio_amp_delay`, `audio_amp_state`, `audio_quiet_cause`, `audio_note`, `audio_record`, `audio_diag`, `audio_trace`, `audio_stats`, `audio_clear`. Every function reads/writes `Core` integers, bitmasks and timestamps; none touches a sample array, multiplier-accumulator, coefficient table or audio peripheral. (1)
* `docs/audio-checklist.md:67` (unchecked): "Identify the codec or DSP, owning service, routing and supported controls before implementing EQ, balance, fader, crossovers, subwoofer controls, timing, limiting or microphone processing. The existing source and GPIO interfaces do not provide those operations." (2)
* `docs/audio-board-validation.md:3`: "The machine model checks commands and register writes. It cannot determine the load on a released pin, amplifier polarity, audibility, or current draw. The pin functions in the specification remain hypotheses until measured on the specific board revision." (2)
* `docs/user-guide.md:185`: "The MCU cannot sense sound from a speaker." (2)
* Repo-wide search of `target/n32g031/app`, `android/src`, `android/test`, `specifications`, `docs/protocol.md`, `docs/audio-checklist.md`, `docs/audio-board-validation.md`, `docs/user-guide.md`, `CMakeLists.txt` for `equalizer|eq|parametric|biquad|fir|iir|crossover|time alignment|phase|limiter|compressor|loudness|bass|subwoofer|convolution|upmix|sample rate|pcm|i2s|tdm|codec|dsp|coefficient|fft|AudioFlinger|OpenSLES|AAudio|AudioTrack` returns only: "Wire codec" (`OpenFytProtocol.java:10`, protocol framing), "Pure-JVM codec" (`StockMcu.java:7`, protocol framing), "Gain codes have no verified loudness order" (`AudioScreen.java:81`), and `docs/audio-checklist.md:67`. No DSP implementation appears. (1)(2)

**Consequence:** every requested signal-processing feature (graphic/parametric EQ, filters/crossovers, time alignment/phase, compression/limiting/loudness/bass management, FIR/convolution/upmix) is **absent from this repo** and **requires external hardware** (the L7870/L6315 board's codec/DSP or the Android native audio stack). DSP-001 (codec/DSP discovery) is the hard prerequisite for all of them. (1)(2)(4)

---

## 2. Verified platform and packaging facts

| Fact | Value | Evidence |
|---|---|---|
| Target MCU | Nations N32G031, 48-pin, 64 KiB flash, 8 KiB SRAM, Cortex-M0 (ARMv6-M, no FPU, no SIMD/DSP extensions) | `board_l7870.h:5`, `build.py:23`, `CMakeLists.txt`, `llvm-readelf -A build-m0/n32g031/openfyt.elf` → `CPU_name cortex-m0`, `CPU_arch ARM v6S-M` (1)(4) |
| Target head units | FYT UIS7870 (L7870); experimental UIS7862 (L6315) | `build.py:5,28`, `docs/user-guide.md:76` (1)(2) |
| Core clock | 8 MHz HSE/PLL ×6 → 48 MHz; 2 flash wait states, prefetch; 1 ms SysTick = 48,000 cycles | `board.c:329-340`, `board.c:341-344`, `board.c:710`, `board.c:471` (1)(3) |
| Sleep clock | internal 8 MHz HSI, PLL/UARTs/peripherals off, 1 ms SysTick = 8,000 cycles | `board.c:443-461` (1)(3) |
| Application region | `0x08002000..0x0800E000` (48 KiB); build default budget 48,128 B (`BUDGET=47*1024`), last 1 KiB reserved | `build.py:21,24`, `memory.ld:5`, `docs/flash-budget.md:3` (1)(2) |
| Built application | `build-m0/n32g031/openfyt.bin` = **47,616 B** (512 B under budget); ELF `.text` 46,768 B, `.bss` 5,176 B, `.noinit` 28 B, `.data` 0 B | `stat -f%z`, `arm-none-eabi-size -A build-m0/n32g031/openfyt.elf` (4) |
| RAM budget | `RAM ORIGIN 0x20000000 LENGTH 8K-32` = 8,128 B; `KEEP` 32 B at `0x20001FE0`; assert `_ebss + 1536 <= _stack` → ≥1,536 B stack reserved, **≤1,448 B** static RAM headroom beyond current `.bss` if stack minimum is honored | `memory.ld:6-7,39-40`, `arm-none-eabi-size` (1)(4) |
| `Core` object size | 0x0FA8 = **4,008 B** (single static instance at `0x20000038`) | `nm -S build-m0/n32g031/openfyt.elf` → `20000038 00000fa8 b core` (4) |
| Feature variants | `build/audio-reviewed/build-m0/n32g031/features/{audio-log,can,full,macros,power,power-can-macros-audio-log}/openfyt.bin` sizes 46,360 / 42,236 / 47,488 / 47,072 / 42,548 / 35,928 B | filesystem listing (4) |
| Stock MCU image in tree | `build-incident/stock.bin` (44,265 B) / `stock.hex`, version text `2026.07.21 17:25:34 NOR_53_L7870_N32P48F64_3G_E60_V:1.0_FYT`; also `N32G031.Page0_5K.Flash64K.FYT.*.*`, `FYT-3000` | `strings build-incident/stock.bin` (4) |
| Android companion | `android/OpenFYT-Companion.apk` (210,522 B), 22 entries, single `classes.dex`, UI/resource APK; no native `.so` libraries. **Stale vs HEAD:** DEX still contains the removed `DrivingStateBridge.java`; current HEAD has manual `F1 06` only (`MainActivity.java:791-794`) and CAN reverse via `F5 06` MCU rules (`core.c:1607-1622`). DSP conclusions are unaffected either way. | `zipinfo -1 android/OpenFYT-Companion.apk`, `unzip -p ... | strings`, `docs/audit/audio-investigation/agent3-android-integration.md` (4)(1) |
| Host link | USART1 (`0x40013800`) PA9 TX / PA10 RX, 115200 8N1; `88 55` length-prefixed XOR-checked frames, max payload `FRAME_MAX=300`, TX ring `TX_SIZE=1024`, RX circular DMA 512 B | `board.c:419-431`, `core.c:99-110`, `core.c:1259-1288`, `core.h:10`, `board.c:28,62-65`, `SerialLink.java:27,289-314` (1)(3) |
| Vehicle adapter link | USART2 (`0x40004400`), 1200–921600 baud (default 38400), circular DMA CH4 512 B; bus can be tapped as `0xE9` frames | `board.c:402-418`, `core.c:36,1304-1313`, `specifications/head-unit.md:30` (1)(3) |
| Physical vendor binaries | **Not present.** Stock `com.syu.ms` APK, Android audio HAL/codec binaries, vendor DSP firmware are not distributed in this tree; the ADB helper can pull them from a live unit (`bench.py adb-check --pull-apk`) | `CMakeLists.txt:140-142`, `docs/single-unit-runbook.md:63-66`, `docs/user-guide.md:130-139` (2) |

---

## 3. Complete data-structure inventory

### 3.1 `AudioOptions` — 24 bytes at `Settings` offset 348 (1)(2)(4)

Source: `core.h:46-61`, `audio.c:7-13`, `core.h:123`; Android mirror: `AudioData.java:11-15,43-50,178-203`; wire read/write `F4 0B`/`F4 0C` (`core.c:981-995`, `docs/protocol.md:265-266,280-296`); stored record `docs/storage.md:26` (348, 24 bytes). All-zero is stock-identical. Limits below are from `audio_options_valid()` (`audio.c:8-11`) and `AudioData.LIMITS` (`AudioData.java:15`).

| Offset | Field (`core.h`) | Size | Allowed | Units / semantics | Code using it |
|---|---|---|---|---|---|
| 0..13 | `source_gain[7][2]` | 7 pairs | source byte 0..255; gain byte 0..4 (0 = empty slot, 1..4 = gain code + 1) | Per-source 2-bit hardware gain override; first matching `source` in slots 0..6 wins | `audio.c:9,20-27`; `AudioData.java:45-46,52-75,116-127`; `AudioScreen.java:98-99,218-226` |
| 14 | `call_gain` | 1 | 0..4 | Gain + 1 during a call; 0 = common gain | `audio.c:22-23`; `core.c:628-634`; `AudioData.java:179` |
| 15 | `reverse_gain` | 1 | 0..4 | Gain + 1 in reverse; **takes precedence** over call/source gains | `audio.c:22`; `core.c:2009`; `AudioData.java:180` |
| 16 | `gain_mute_10ms` | 1 | 0..50 | 10 ms steps (0..500 ms) PB6 silence before and after a gain change | `core.c:1992-2001,2050`; `AudioData.java:81,141-142,182` |
| 17 | `source_mute_10ms` | 1 | 0..100 | 10 ms steps (0..1,000 ms) PB6 silence on source change | `core.c:622,2048,2051`; `AudioData.java:143,183` |
| 18 | `amp_rest_ds` | 1 | 0..100 | 0.1 s steps (0..10 s) minimum time PB13 stays off after a stop | `audio.c:33-38,54-56`; `core.c:2007`; `AudioData.java:86,184` |
| 19 | `amp_start_ds` | 1 | 0..150 | 0.1 s steps (0..15 s) amplifier start wait after first full state with host power up; 0 = stock (6.5 s saved / 4.5 s early ON) | `audio.c:28-32`; `core.c:262-267,2102`; `AudioData.java:141-142,185` |
| 20 | `amp_warm_ds` | 1 | 0..150 | Same on a warm return after PB13 has run; 0 inherits `amp_start_ds` | `audio.c:30`; `core.c:263`; `AudioData.java:186` |
| 21 | `reverse_lag_ds` | 1 | 0..50 | 0.1 s steps (0..5 s) mute outlasting reverse; only active with `POLICY_REV_MUTE` | `core.c:2044-2047,2052`; `AudioData.java:87,136-137,187` |
| 22 | `flags` | 1 | 0..15 on MCU (`lim[8]=15`); Android clears bit 3 and checks 0..7 | bit 0 `AUDIO_KEEP_BEEP=1` remember beep state; bit 1 `AUDIO_BEEP_LONG=2` two beeps on long press; bit 2 `AUDIO_BEEP_WARN=4` three beeps on overtemp; bit 3 `AUDIO_BEEP_IS_OFF=8` remembered state (not an option) | `core.h:60-61`; `core.c:281-287,842,989-991,2293`; `audio.c:11`; `AudioData.java:14,15,39,201-203`; `AudioScreen.java:88-90,187` |
| 23 | `spare` | 1 | **0** | reserved, must be zero | `audio.c:8,11`; `docs/protocol.md:296` |

**Validation asymmetry (1):** `audio_options_valid()` enforces `flags <= 15` (`audio.c:8,11`, allowing bit 3 to be sent in `F4 0C`, though `maint_command()` strips `AUDIO_BEEP_IS_OFF` from the incoming value at `core.c:990`), while `AudioData.check()` enforces `flags <= 7` (`AudioData.java:15,48`) and `AudioData.options()` masks `v[FLAGS] &= 7` (`AudioData.java:39`). `F4 0C` writes all 24 bytes atomically and replies `F4 0C 00` / `F4 0C 01` (`core.c:983-994`). Source-gain slot ordering is checked in `AudioData.mergeOptions()` (`AudioData.java:116-127`).

**No audio gain value in dB:** PF0/PF1 encode 4 integer codes G0..G3 (`AudioScreen.java:33-36`, `core.c:2111-2114`, `board.c:81-90`, `docs/protocol.md:189`, `docs/user-guide.md:208`); neither gain direction nor magnitude nor dB spacing is verified (`docs/audio-checklist.md:65`, `AudioScreen.java:81`).

### 3.2 `Policy` — 24 bytes at `Settings` offset 204 (1)(2)

Source: `core.h:17-38`, `policy_valid()` `core.c:37-50`, `PolicyScreen.java:155-174,428-448,503-527`, `docs/protocol.md:101,120-146`, `OpenFytProtocol.java:15-21,350-358`. From offset 204 + 24 = 228, matching `core.h:121` macro offset.

| Offset | Field | Limit (`core.c:38-43`) | Audio/amp relevance |
|---|---|---|---|
| 0 | `low_off` | 105 | Supply converter shutoff ADC reading (0 = 64), gates `audio_up()` via `c->low` (`audio.c:14-16`) |
| 1 | `low_on` | 115 | Supply recovery reading (0 = 70) |
| 2 | `crank_ds` | 100 | Crank dip ride-through 0.1 s |
| 3 | `acc_grace_s` | 120 | ACC-off suspend grace |
| 4 | `fan_on_c` | 120 | Closed-loop fan ON °C |
| 5 | `fan_off_c` | 120 | Fan OFF °C (must be ≤ `fan_on_c`) |
| 6 | `mute_lead_ds` | 255 | Amplifier hold after mute on power loss (`core.c:1968-1972`) |
| 7 | `unmute_lag_ds` | 255 | PB6 unmute delay 0.1 s (`core.c:2061-2065`); also applied on `AA 56` (`core.c:594`) |
| 8 | `night_floor` | 100 | Backlight % |
| 9 | `fade_ms_10` | 50 | Backlight fade step |
| 10 | `key_tol` | 100 | Steering ADC tolerance |
| 11 | `dblclick_ds` | 50 | Steering double-click window |
| 12..14 | `rgb[3]` | 255 each | Button RGB |
| 15 | `rgb_night_pct` | 100 | RGB night dim % |
| 16 | `flags` | 127 (bit 7 clear) | `POLICY_GAMMA=1`, `POLICY_CRANK_MUTE=2`, `POLICY_HW_RECOVERY=4`, `POLICY_BUS_CHECK=8`, `POLICY_AMP_ALWAYS_ON=16`, `POLICY_REV_MUTE=32`, `POLICY_DBL_DELAY=64` (`core.h:185`, `OpenFytProtocol.java:15-21`) |
| 17 | `amp_on_ds` | 50 | Pop-free unmute delay 0.1 s after PB13 ON (`core.c:2058`) |
| 18 | `amp_off_ds` | 50 | Mute-before-PB13-OFF delay 0.1 s (`core.c:2035-2041`) |
| 19 | `temp_mute_ds` | 100 | `01 AA 71` PB6 mute duration 0.1 s (`core.c:601-605`) |
| 20 | `beep_ms_10` | 50 | PA12 key-beep duration in 10 ms (`core.c:271-273`) |
| 21 | `bus_sum` | 4 | CAN checksum rule |
| 22 | `fan_failsafe_s` | 255 | Fan-on timeout without temperature |
| 23 | `overtemp_c` | 150 | Overtemp event threshold; `AUDIO_BEEP_WARN` triggers 3 beeps (`core.c:839-843`) |

`PolicyScreen.java:158-173` exposes sliders for offsets 6, 7, 17, 18, 19, 20 and switches for flags bits 4 and 5. None of these is an audio signal-processing parameter; all are mute/amplifier timing, beep duration or power/display policy.

### 3.3 `Core` audio-related fields (1)

`Core` definition: `core.h:255-339` (4,008 B). `Settings` at `core.h:331`, `AudioLog` at `core.h:332`, `Health` at `:333`, `EventLog events[24]` at `:334`, `rx[305]`/frame `tx[1024]`/`bus_rx[264]`/`bus_tx[512]` at `:335-338`. `field:line` table of `Settings` serialization is in `docs/storage.md:26` (412-byte full record).

| Group | Fields | Use in audio/amp path |
|---|---|---|
| State bits | `ready`, `alive`, `muted`, `user_muted`, `silent`, `host_silent`, `sound_due`, `call`, `lagging`, `warm`, `amp_due`, `amp_want`, `amp_explicit_off`, `amp_session`, `amp_off_host`, `crank_held`, `beep_off` (`core.h:258-263,275,292-302`) | Gate `audio_up()` (`audio.c:14-16`), amplifier start/stop (`core.c:2027-2043`), mute mask (`core.c:2049-2068`) |
| Source / gain | `source`, `gain_now`, `set.gain`, `gain_from`, `gain_until`, `source_until`, `reverse_until` (`core.h:263,2292`, `core.c:1992-2001,2044-2048,2111-2114`) | 4-code hardware gain selection and mute-around-change |
| Timers | `sound_at`, `mute_at`, `amp_at`, `amp_on_at`, `amp_off_at`, `amp_off_until`, `temp_mute_until`, `beep_until`, `beep_next`, `beep_from` (`core.h:271-272,319-326`) | 1 ms tick deadlines, all integer millisecond timestamps |
| Mute reasons | `mute_reason`, `mute_more`, `quiet_why`, `beep_more` (`core.h:263,276`) | `F2` bytes 57/69, `audio_quiet_cause()` (`audio.c:58-62`) |
| Outputs | `Outputs out` (`core.h:149-162`): `unmute`→PB6, `mute`→PA13, `amp`→PB13, `antenna`→PB7, `gain0`→PF0, `gain1`→PF1, `beep`→PA12 (TIM6), `panel`→PC13, `acc_out`→PC14, `fan`→PC15, `camera`→PA8, `supply`→PB14, `host_power`→PB3, `power_key`→PB15, `backlight`/`color[3]`→PWM | `board.c:577-654` `apply()`, `core.c:2106-2114` |
| AudioLog | `trace_at[40]`, `trace_sig[40]`, `trace_val[40]`, `traced`, `amp_starts/stops/blocked/crank_mutes/gain_changes`, `amp_ms`, `muted_at`, `longest_mute`, `supply_min`, `supply_amp`, `level[18]`, `primed`, `muted_up` (`core.h:195-211`) | `audio.c:64-128,151-179`; `F4 09` timeline and `F4 0A` counters |
| Enums | `TRACE_*` 0..17, 32..33 (`core.h:196-201`), `QUIET_*` 0..10 (`core.h:213`), `AMP_*` 0..5 (`core.h:214`), `MORE_*` (`core.h:216`) | `docs/protocol.md:268-278`, `AudioData.java:162-193` |

`Inputs` (`core.h:138-147`) has only digital booleans (`acc`, `reverse`, `handbrake`, `illumination`, `indicators`, `host_wake`, `bus_wake`, `supply_sampled`, `supply_failed`) and 8-bit ADC readings (`supply`, `light`, `panel[2]`, `knob`, `steering[6]`). **No audio sample field exists in `Inputs`.** (1)

### 3.4 Android companion data structures (1)

| Class / symbol | Audio content |
|---|---|
| `OpenFytProtocol.java` | `POLICY_SIZE=24` (`:14`); `POLICY_*` flags (`:15-21`); `MUTE_REASON_NAMES` (`:70-73`); `FEATURE_NAMES` bit 16 "Extended Audio Diag", bit 22 "Audio Options & Trace" (`:61,67`); `DiagSnapshot` (`:509-626`) with `extendedAudio`, `gain`, `muteReason`, `audioFlags`, `ampState`, `source`, `call`, `ampRemainingMs`, `pa13RemainingMs`, `pa13Cause`, `settingsState`, `gainNow`, `muteMore`, helpers `userMuted()`, `beepEnabled()`, `ampRequested()`, `unmuted()`, `secondMute()`, `ampOn()`, `gates()`, `amplifier()`; command builders (`:367-396`); `decodeDiag` (`:628-633`) |
| `AudioData.java` | `SLOTS=7`, `SIZE=24`, offsets `CALL_GAIN..SPARE` (`:11-13`), `LIMITS` (`:15`), `cmdTrace/cmdStats/cmdOptions/cmdSetOptions` (`:20-32`), `options()/check()` (`:35-50`), `setSourceGain()` (`:53-68`), `profileOptions()`/`profilePolicy()` (`:78-99`), `mergeOptions()` (`:116-127`), `warnings()` (`:129-146`), `trace()`/`stats()`/`why()`/`backup()`/`restore()` (`:154-268`), `canDuck()` (`:220-223`) |
| `AudioControl.java` | UI-thread ack/freshness state machine: `mute()`→`F1 05`, `toggle()`→`01 00 05`, `line(amp)`→`01 00 56/57`, `line(antenna)`→`01 00 62/63`, `beep()`→`01 00 53/54`, `gain()`→`0B 05 n` (`:59-83`), 1,600 ms ack timeout + 100 ms follow-up `F2` (`:85-131`) |
| `PolicyScreen.java` | Audio & Amp sliders/switches (`:46,155-174`), mapping to policy bytes (`:428-448,503-527`) |
| `AudioScreen.java` | Step test command list (`:27-37`), 3 starting profiles (`:71-74`), sound-options sliders/toggles (`:78-90`), source-gain slots (`:98-99`), apply/backup/restore (`:101-107`), profile confirmation (`:280-296`), ducking hookup (`:43,66,250-258`) |
| `ReverseDucking.java` | `AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK` with `USAGE_ASSISTANCE_SONIFICATION` / `CONTENT_TYPE_SONIFICATION`, foreground-only, 3,500 ms freshness expiry, never writes stream volume (`:11-80`) |
| `FytServiceClient.java` | Binder to FYT `com.syu.ms` / `app.ToolkitService`; main-module cmd 27 sub 3 only for `Stm32ud.bin` flashing (`:21-30,62-64,88-111`); **no audio DSP control API** |

---

## 4. Complete command / opcode inventory (audio-relevant)

Framing: `88 55 <flen_hi> <flen_lo> <op> <payload> <xor>`, XOR from `flen_hi` through last payload byte (`core.c:99-110`, `core.c:1259-1288`, `OpenFytProtocol.java:10`). `core_byte()` → `parse()` → `command()` (`core.c:1284-1288,1259-1283,1185-1256`).

### 4.1 Stock FYT opcodes handled by `core.c` with audio/amp effect (1)(2)

| Opcode / arguments | Effect | Evidence |
|---|---|---|
| `01 00 00` | Full state request (`announce()`): sets `ready`, `amp_session`, starts 3 s sound wait and 6.5 s amp wait; sends full state snapshot including `0B 06 <gain>`, `56 <amp line>`, `30 <beep>` | `core.c:516-560,1143-1146`; `specifications/head-unit.md:87,105,138` |
| `01 AA 56`, `01 AA 60` | Host alive; `AA 56` also clears user mute; ends `71` temp mute; `unmute()` | `core.c:589-598,1005` |
| `01 AA 71` | Temporary mute: PB6 for `temp_mute_ds` (stock 2.9 s), PA13 +2.05 s | `core.c:601-605`, `core_internal.h:29`, `docs/protocol.md:143` |
| `01 00 A0` / `A2` / `A1` | Lift PA13 mute / silence PA13 (and host-silent) / host silent | `core.c:645-647`, `audio.c:203` |
| `01 00 30` | `sound(c,0)` lifts PA13 silence | `core.c:1212-1213` |
| `01 00 76 <n>` | PA13 timed pulse: 10 ms + `(n-1)*100 ms` | `core.c:1231-1236` |
| `01 00 52` | Key beep (PA12), ignored within `T_BEEP_AGAIN=100 ms` | `core.c:641-644`, `core_internal.h:32` |
| `01 00 53` / `54` | Beep switch off / on (also stops active beep) | `core.c:282-288,693` |
| `01 00 05` / `06` | User mute toggle / unmute (PB6 only; does not move PA13) | `core.c:666-675,581-588`, `specifications/head-unit.md:154` |
| `01 00 01` | Soft off (muted, amp off) | `core.c:664` |
| `01 00 10..2C`, `18`, `1B`, `01 01 11` | Source selection via `src_map[19]`; `18`→source 8, `1B`→idle `0x0E`; source change can trigger `source_mute_10ms` | `core.c:615-627,653-661,676,1149` |
| `01 00 1C` | Call start / end | `core.c:677-684` |
| `01 00 56` / `57` | `LINE_AMP` off / on (`AMP_CON` PB13) | `core.c:694,254-270` |
| `01 00 62` / `63` | `LINE_ANTENNA` off / on (PB7) | `core.c:695,206` |
| `01 00 42` / `43` | `LINE_HANDBRAKE` off / on (video gate, not audio gain) | `core.c:692,207-214` |
| `01 00 96` / `97`, `C4`/`C5`, `C6`/`C7`, `DB`/`DC`, `76`/`77` (state_command), `F5`/`F6` | Panel/camera/IR options and host-silence reports; no signal processing | `core.c:648,696-709` |
| `0B 05 n` (n=0..3) | Common hardware gain (`set.gain`), ack `0B 06 n` | `core.c:1196-1200`, `OpenFytProtocol.java:396` |
| `0B 03 n` | Backlight brightness (not audio) | `core.c:1197-1199` |
| `0C <bit> <val>` | Saved `Settings.bits[2]` option bits (bit 15 panel timing; no DSP) | `core.c:1201-1205` |
| `30` | `sound(c,0)` | `core.c:1212-1213` |
| `06 20 n`, `7E hi lo`, `7F hi lo` | Heartbeat, ignition-hold shutdown delay (PA13 mutes last 4 s), suspend delay | `core.c:1191-1194,1238-1249,2304-2319` |
| `E7 00 n` | Un-silence host | `core.c:1172` |
| `E9 <bytes>` | Tunnel vehicle-adapter CAN frames to host | `core.c:1173,1304-1313` |

### 4.2 OpenFYT extension opcodes `0xF0`–`0xF6` (1)(2)

| Opcode | Audio-relevant subcommands | Evidence |
|---|---|---|
| `F0` | Health report (boots, faults, stack free, power, trial); no DSP | `core.c:770-780`, `docs/protocol.md:25` |
| `F1 00/01/04/FF` | Policy read / single-byte set / 24-byte apply / NACK | `core.c:799-824,852`, `docs/protocol.md:27,101` |
| `F1 05 <0\|1>` | Explicit absolute user mute (replaces relative `01 00 05`) | `core.c:825-830`, `AudioControl.java:59-63`, `docs/protocol.md:82` |
| `F1 06 <flags> <speed> <illum>` | Host vehicle-state bridge (`VEH_REVERSE` bit 1 feeds `audio_reverse()`); manual only at HEAD (`MainActivity.java:791-794`) | `core.c:831-837`, `audio.c:17-19`, `docs/protocol.md:94`, `agent3-android-integration.md` |
| `F5 06 <slot> ...` | MCU-side CAN signal rule with `target=CAN_SIG_REVERSE=1` sets `c->can_reverse`, which feeds `audio_reverse()` | `core.c:1606-1618`, `core.h:74`, `audio.c:17-19`, `docs/protocol.md:31` |
| `F1 02`, `F1 03` | SoC temperature / RGB (temperature drives `AUDIO_BEEP_WARN` and fan) | `core.c:838-851` |
| `F2` | 70-byte live diagnostics: `dig_in` bit3 PA13, `dig_out` bits 5/6 PB6/PB13, byte 56 gain, 57 mute_reason, 58 audio_flags, 59 amp_state, 60..61 source/call, 62..63 amp_remaining, 64..65 pa13_remaining, 66 pa13_cause, 67 settings_state, 68 gain_now, 69 mute_more | `core.c:855-884`, `audio.c:132-150`, `docs/protocol.md:165-200`, `OpenFytProtocol.java:509-626` |
| `F3 01/02` | Event black-box (`EVT_CRANK_MUTE=12`, `EVT_AMP=13`, `EVT_MUTE=14`) | `core.c:885-903`, `core.h:179-184`, `docs/protocol.md:238-240` |
| `F4 01` | Reset policy to stock (does **not** reset `AudioOptions`) | `core.c:922-929`, `docs/protocol.md:266` |
| `F4 02` | Feature bitmask: bit 16 extended audio diag, bit 22 audio options/timeline/counters | `core.c:930-934`, `docs/protocol.md:256` |
| `F4 09` | 40-entry millisecond audio timeline (`9 01 <now:4> <traced:2> <count:1>` + 6 B/entry) | `core.c:916-919,974-975`, `audio.c:151-163`, `docs/protocol.md:263` |
| `F4 0A [01]` | 35-byte audio counters; `01` also clears them | `core.c:976-980`, `audio.c:164-179`, `docs/protocol.md:264` |
| `F4 0B` | Read 24 `AudioOptions` bytes | `core.c:981-982`, `docs/protocol.md:265` |
| `F4 0C` + 24 B | Write 24 `AudioOptions` bytes (all-or-nothing) | `core.c:983-994`, `docs/protocol.md:266` |
| `F4 08/06/07/11` | Raw settings dump, macros, `AudioOptions` read (independent of `FEATURE_AUDIO_LOG`) | `core.c:965-973,981-982`, `docs/protocol.md:256,262` |
| `F4 03/04/05`, `F5 00..09`, `F6 00..0C` | CAN/power maintenance and Intelligent Power Management; **no audio signal control** | `core.c:934-965,1045-1105,1133-1142`, `power_mgr.c`, `docs/protocol.md:256-259,317-333` |

`heard_in()` (`core.c:998-1007`) excludes `F0`–`F6` and `EB` from trial-mode host-link proof, so extension tooling cannot falsely prove stock Android compatibility. (1)(2)

**Explicitly absent opcodes:** none of the above writes an equalizer band, filter coefficient, crossover frequency, delay/time-alignment tap, compressor threshold, limiter ceiling, loudness curve, bass/treble shelf, surround/upmix mode or codec register. (1)(4)

---

## 5. Register-write and GPIO-pin inventory

### 5.1 Audio/control MMIO register writes (3)(1)

All peripheral base macros are in `board_l7870.h:6-26`. `GPIO(port, offset)` = `0x40010800 + 0x400*port + offset` (`:7`); ports `A=0, B=1, C=2, F=5` (`:28`). Register writes relevant to the audio/control path:

| Peripheral (base) | Writes | Evidence |
|---|---|---|
| GPIOA..F (`0x40010800 + 0x400*port`) | `pin()`: `g[6]=1u<<(high? n : n+16)` set/reset, `g[0]` mode bits `MODE_IN/MODE_OUT` at `2n`; `gain_pins()` preloads `gf[6]=gain\|((gain^3)<<16)` and `gf[0]` mode for PF0/PF1 together; `pins_setup()` writes `g[5]`, `g[1]`, `g[11]`, `g[2]`, `g[3]`, `g[0]`; `GPIO(A,0x24)=0x10000440u` (PA13/PA14 SWD), `GPIO(B,0x20)=0x00220000u`, `GPIO(B,0x24)=0x55u`; `GPIO(A,0x24)=0x11000440u` (PA14 → USART2_TX); `GPIO(A,0x18)` PA11/PA12 IR/buzzer bit-bang; `GPIO(A,0x18)=1u<<28` idle buzzer low | `board.c:68-90,345-362,303-306,565-576,640-654,171-178`, `board.c:594-595,604-610` |
| TIM6 (`0x40001000`) | Buzzer/IR square wave on PA12/PA11: `t[11]=length` (ARR; 250 for 2 kHz toggle comment, 9000/4500/1690/560 for NEC IR), `t[4]=0` (EGR), `t[10]=47`, `t[9]=0`, `t[5]=1`, `t[3]=1`, `t[0]=1` start; `t[0]=0; t[3]=0` stop; `t[11]=250` | `board.c:152-169,171-175,650-653` |
| TIM3 (`0x40000400`), TIM8 (`0x40013400`) | PWM backlight and 3 RGB lights: `t[10]=0; t[11]=319; t[6]=0x6868; t[13]=2; t[14]=2; t[8]=0x11; (advanced) t[17]=0x8000; t[5]=1; t[0]=0x81`; duty `t3[0]=duty_of(backlight*166112>>16)`, `t3[1]`, `t8[0]`, `t8[1]`; zeroes on sleep | `board.c:363-370,560-564,612-621` |
| ADC (`0x40020800`) + DMA CH1 (`0x40020000+8`) | 10-channel circular DMA scan (`INPUTS 0..9`, supply/light/panel/knob/steering), 8-bit projection `adc>>4`; single-shot `sleep_adc_sample()` for PA1 supply and PA3 host-arm monitor. **Supply only, never audio.** | `board.c:28,59,380-401,475,492-511,537-559` |
| USART1 (`0x40013800`) + DMA CH5 | Host link 115200: `u[2]=0x1A1`, `u[3]=0x201C`, `u[5]=0x40`; DMA CH5 circular RX 512 B; TX via `u[1]` | `board.c:419-431,424,887-891` |
| USART2 (`0x40004400`) + DMA CH4 | Vehicle-adapter UART: `u[2]=(48e6+b/2)/b`, `u[5]=0x41`, `u[3]=ctrl1[mode&3]`, `u[4]=0x2000` for 8N2; DMA CH4 circular RX 512 B; PA14 TX switch | `board.c:402-418,565-576,898-906` |
| RCC (`0x40021000`), PWR (`0x40007000`), FLASHC (`0x40022000`), IWDG (`0x40003000`), AFIO/EXTI/REMAP, SysTick/NVIC/SCB | Clock setup 48 MHz, ADC clocks 6/1 MHz, PVD ~2.7 V, flash program/erase, IWDG ~5 s, PA10/PA15 EXTI, 1 ms SysTick (48,000 / 8,000 cycles), NVIC enables (1,8,10,16,17,20), priority register | `board.c:238-241,274-292,329-344,694-740`, `board_l7870.h:8-26` |

**No register base for I2S, SPI, I2C, or an audio DAC/codec is declared in `board_l7870.h:6-26` or written in `board.c`.** A halfword-aligned 32-bit constant scan of `build-m0/n32g031/openfyt.bin`, `build/audio-reviewed/build-m0/n32g031/features/full/openfyt.bin` and `build-incident/stock.bin` finds only the peripheral bases above (GPIOA/B/C/F, TIM3/6/8, USART1/2, ADC, DMA, RCC, FLASH, PWR, IWDG, AFIO, EXTI, REMAP, SysTick/NVIC/SCB); no SPI/I2S/I2C/DAC base constant appears. (4) This is static evidence about the MCU image only — it says nothing about the separate Android SoC's audio peripherals. (5)

### 5.2 GPIO pin inventory (1)(3)(2)

Initial modes decoded from `pins_setup()` `init[4]` (`board.c:345-362`); dynamic assignment in `apply()` (`board.c:577-611`), `wave_handler()` (`:153-169`), `steering_scan()` (`:477-490`), `bus_tx_pin_enable()` (`:565-576`). Audio/amp pins are **bolded**.

| Pin | Direction / initial mode | Function | Evidence |
|---|---|---|---|
| **PB6** | OUT | `out.unmute`: sound enable, low silences; driven by `mute_reason` | `board_l7870.h:33`, `board.c:580`, `core.c:2067-2068`, `specifications/head-unit.md:20` |
| **PA13** | AF (SWD) → OUT after ~10 s | Second audio mute, high = silent; shared with SWDIO, released for debug first 10 s | `board.c:352-353,588-591,303-306`, `core.c:2106-2110`, `specifications/head-unit.md:27,142` |
| **PB13** | OUT | `out.amp`: amplifier enable (`AMP_CON`), active high; released on sleep | `board.c:582,318-321`, `core.c:1959-1966,2028-2043`, `power_mgr.c:342-343`, `specifications/head-unit.md:28` |
| **PB7** | OUT | `out.antenna`: antenna supply, active high; released on sleep | `board.c:582,206`, `power_mgr.c:342-343`, `specifications/head-unit.md:28` |
| **PF0, PF1** | OUT | `out.gain0`, `out.gain1`: 2-bit hardware gain code G0..G3; written as a pair, released on sleep | `board.c:81-90,587`, `core.c:2111-2114`, `power_mgr.c:342`, `docs/audio-checklist.md:45` |
| **PA12** | OUT | Buzzer square wave by TIM6 (`wave_handler`), high/low toggle; `01 00 52` | `board.c:152-169,644,649-653,174`, `specifications/head-unit.md:25` |
| **PA11** | OUT | Infrared NEC output by TIM6 (takes priority over buzzer); released on sleep | `board.c:152-164,594-596,640-646`, `specifications/head-unit.md:25` |
| PB14 / PB3 / PB15 | OUT | Host supply / host power / host power key | `board.c:579,322`, `specifications/head-unit.md:18` |
| PA8 | OUT | Camera reverse signal to host; low in reverse | `board.c:580`, `core.c:2022`, `specifications/head-unit.md:19` |
| PC13 / PC14 / PC15 | OUT | Panel/button lighting / accessory-camera power / fan | `board.c:580-581,619-620`, `core.c:2091,797`, `specifications/head-unit.md:21` |
| PB4 / PB5 | AF | TIM3 / TIM8 PWM outputs (brightness, RGB) | `board.c:363-370,613-621`, `specifications/head-unit.md:23-24` |
| PA9 / PA10 | AF | USART1 TX / RX host link; PA10 also EXTI10 wake | `board.c:419-431,527-529,464-466`, `board_l7870.h:34` |
| PA14 / PA15 | AF / IN+EXTI15 | PA14 SWCLK → USART2_TX; PA15 EXTI15 CAN wake burst | `board.c:565-576,455-456,104-114`, `specifications/head-unit.md:43` |
| PB12 / PB2 | IN | Ignition / reverse inputs, active low | `board.c:542`, `board_l7870.h:31`, `specifications/head-unit.md:11` |
| PB11 / PB10 | IN | Headlight wire / handbrake | `board.c:540,542`, `specifications/head-unit.md:12,29` |
| PF6 / PF7 | IN | Turn indicators, active low | `board.c:541`, `specifications/head-unit.md:13` |
| PA1 / PA3 | ANALOG | Supply ADC / light ADC (+PA3 host-arm monitor) | `board.c:447,492-511,524,538,557`, `specifications/head-unit.md:14` |
| PA0 / PA2 / PA4 | ANALOG | Panel key ladders / rotary knob | `board.c:447,538,557`, `specifications/head-unit.md:15-16` |
| PA6 / PA7 / PB0 / PB1 | ANALOG / OUT phased | Steering key ladders scanned in 3 phases ×5 ms | `board.c:447,477-490`, `specifications/head-unit.md:17` |

`specifications/head-unit.md:5` states plainly: "Names of lines are inferred from behavior, not from a schematic. Physical meaning, voltages, loads and polarity at the connector are unknown." (2) `docs/audio-board-validation.md:17-20` requires measuring PA13 bias, released-pin voltages, gain skew (especially 1↔2) and gain direction before assigning any dB labels. (2)

---

## 6. Actual pipeline and where "DSP" would sit physically

```
FYT Android SoC (UIS7870 / UIS7862)
 ├── Stock FYT services (com.syu.ms, media/nav/PDC/call sources)
 │    ├── [UNKNOWN / NOT IN REPO] Android AudioFlinger / audio HAL / vendor codec or DSP
 │    │      PCM samples, EQ, crossover, time alignment, limiting, volume, routing
 │    │      ↔ codec / external DSP over I2S/TDM/I2C/SPI on the L7870 board (5)
 │    └── 88 55 serial frames over USART1 (PA9/PA10, 115200 8N1)
 │         (or OpenFYT Companion over USB-UART adapter when FYT service mode inactive)
 ↓
N32G031 Cortex-M0 @ 48 MHz  [ONLY CONTROL PLANE — NO PCM]
 ├── board.c:poll_rx → core_byte → parse → command (core.c:1259-1288,1185-1256)
 ├── core_tick (1 ms) → outputs() (core.c:2002-2137) → audio.c helpers → audio_record()
 └── board.c:apply() (577-654) → GPIO / TIM6 / TIM3 / TIM8
      ├── PB6  ──► sound enable / mute bus
      ├── PA13 ──► second mute (SWD first 10 s)
      ├── PB13 ──► external amplifier enable (AMP_CON)
      ├── PB7  ──► antenna supply
      ├── PF0/PF1 ──► 2-bit (4-code) hardware gain select
      └── PA12 ──► 2 kHz buzzer (independent of speaker path)
 ↓
External amplifier / speaker load (off-board, uncharacterized)
```

Key boundary facts:

* Companion app is an **optional diagnostic/configuration client**, not the stock audio host. `SerialLink.java:27` "talking OpenFYT 0xF0-0xF4 over a USB-UART adapter"; `SerialLink.java:182` "No USB-UART adapter found (FYT service mode active)"; `docs/user-guide.md:165` "Never connect a USB-UART transmitter in parallel with a running SoC." (1)(2)
* MCU has **no analog audio input or output path**: its ADC inputs are supply/light/panel/knob/steering (`board.c:537-559`); TIM3/TIM8 drive backlight/RGB PWM (`board.c:613-621`); TIM6 drives IR/buzzer (`board.c:152-169`). (1)(3)
* Any real DSP must therefore live **upstream of PB6/PA13/PF0-PF1/PB13**: either in the Android SoC's native audio stack, in a dedicated codec/DSP chip on the L7870 board controlled by `com.syu.ms`, or in a discrete aftermarket DSP unit inserted ahead of the amplifier. None of these is in this repository. (5) This is exactly the open item at `docs/audio-checklist.md:67`. (2)

---

## 7. Static verification of built artifacts (4)

Tools used: `nm -a`, `nm -S`, `arm-none-eabi-size -A`, `llvm-readelf -A`, `strings`, `zipinfo`, `unzip -p ... | strings`, REA `inspect_binary_layout` (unavailable for ARMv6-M: `capability_unavailable`, "pwntools artifact profile supports Linux x64 only"), and a read-only Python halfword-aligned 32-bit MMIO-constant scan.

| Artifact | Result |
|---|---|
| `build-m0/n32g031/openfyt.elf` | ARM EABI5, statically linked, not stripped; `Tag_CPU_name cortex-m0`, `Tag_CPU_arch ARM v6S-M`. Audio-related symbols: `audio_amp_delay`, `audio_amp_resting`, `audio_amp_state`, `audio_clear`, `audio_diag`, `audio_gain`, `audio_note`, `audio_quiet_cause`, `audio_record`, `audio_reverse`, `audio_stats`, `audio_trace`, `audio_up`, `audio_options_valid`, `send_audio_trace`, `amp_drive`, `amp_hold`, `amp_off`, `beep`, `beeps`, `mute_toggle`, `user_mute`, `unmute`, `wave_handler`, `stop_wave`. **No** `eq`, `filter`, `fir`, `iir`, `biquad`, `pcm`, `dsp`, `i2s`, `tdm`, `codec`, `spi`, `i2c` symbol. |
| `build-m0/n32g031/openfyt.bin` (47,616 B) | Strings: `N32G031.Page0_5K.Flash64K.FYT.*.*`, `FYT-3000`, `2026.12.27 23:46:31 NOR_53_L7870_N32P48F64_3G_V:0.5_OpenFYT`. No DSP strings. |
| `build/audio-reviewed/build-m0/n32g031/features/*/openfyt.bin` | Feature-flag variants (`audio-log`, `can`, `full`, `macros`, `power`, `power-can-macros-audio-log`) differ in control/telemetry code size only (35,928–47,488 B); no DSP content. |
| `build-incident/stock.bin` / `stock.hex` | Stock L7870 MCU image `2026.07.21 ... E60_V:1.0_FYT`; only version/family strings; no DSP/codec strings; same peripheral-base set as OpenFYT. Demonstrates the stock N32G031 is likewise a control MCU, **not** the board's audio DSP. |
| `android/OpenFYT-Companion.apk` | `classes.dex` strings include only Java UI/control text (`AudioControl.java`, `AudioData.java`, `AudioScreen.java`, `ReverseDucking.java`, `Audio focus unavailable`, `Focus granted`, `Hardware Audio Gain (PF0/PF1)`, `Gain codes have no verified loudness order`); no native library, no audio processing code. Note: this bundled APK is stale relative to HEAD (still contains `DrivingStateBridge.java`), so it is evidence about a prior companion build, not exact HEAD Android source. |

---

## 8. Buffer sizes, sample rates, bit depths, latency, processing blocks

| Parameter | Status | Evidence / note |
|---|---|---|
| PCM buffer size / ring depth | **Not present / unobservable in this repository** | MCU RAM holds only serial frames (`rx[305]`, `tx[1024]`, `bus_rx[264]`, `bus_tx[512]`, `core.h:10,335-338`) and the 40-entry audio event timeline (`TRACE_MAX=40`, `core.h:195`). |
| Sample rate (fs) | **Not present / unobservable in this repository** | No sample-rate constant, audio oscillator/PLL divider or I2S clock configuration exists; the 48 MHz PLL is the CPU clock (`board.c:335-337`). |
| Bit depth / audio word length | **Not present / unobservable in this repository** | ADC is used for supply/keys and projected to 8 bits (`board.c:475,557`); not audio. |
| Filter order / coefficients / EQ bands / FIR taps | **Not present / unobservable in this repository** | No coefficient arrays in source or `.rodata`; `audio.c` has only limits/timing arrays (`audio.c:8,84-87,165-169`). |
| DSP processing block size / hop size | **Not present / unobservable in this repository** | 1 ms control tick (`board.c:341-344,710`, `core.c:2320-2365`) is a state-machine tick, not an audio block. |
| Audio latency / group delay | **Not present / unobservable in this repository**; audio path latency must be measured at the Android stack / codec / amplifier | Firmware *control* timings are documented and modeled (e.g., `AMP_DELAY=6500 ms` `audio.h:7`, `T_SOUND=3000 ms`, `T_UNMUTE=900 ms`, `T_TEMP_MUTE=2900 ms`, `T_TEMP_SOUND=2050 ms` `core_internal.h:20-35`; `Policy` delays `core.h:17-38`), but they are mute/amp sequencing, not sample latency. |
| Measured CPU cost of existing control loop | ~3,595,034 instructions/s awake (`PWR_RUN` idle), ~1,251,258 instructions/s asleep, Unicorn emulator, `build-m0/n32g031/openfyt.bin` | `docs/audit/notes/agent5-perf.md:124-137` (4). No physical-cycled or bench timing measurement exists (`:139-142`). |
| Where to investigate actual audio | Android native audio stack (`AudioFlinger`/HAL/`com.syu.ms` vendor services), L7870 board codec/DSP + I2S/TDM/I2C/SPI wiring, stock vendor binaries pulled from a live unit via `bench.py adb-check --pull-apk`, and bench measurement per `docs/audio-board-validation.md` | `docs/single-unit-runbook.md:63-66`, `docs/user-guide.md:130-139`, `docs/audio-checklist.md:67` (2) |

---

## 9. Requested DSP capability classification and Cortex-M0 reality check

Classification vocabulary: **implemented** / **partially implemented** / **config-only** / **absent from this repo** / **requires external hardware**.

| Mission capability | Classification | Evidence | What hardware discovery is required |
|---|---|---|---|
| Graphic EQ | **absent from this repo; requires external hardware** | No band/coefficient code (`audio.c`, ELF symbols); `docs/audio-checklist.md:67` | Codec/DSP identity, control bus, band count/frequency/Q/dB range |
| Parametric EQ | **absent from this repo; requires external hardware** | Same as above | Same + biquad coefficient format |
| Filters / crossovers (high-pass, low-pass, band-pass, multi-way) | **absent from this repo; requires external hardware** | No IIR/FIR code; no multi-channel output wiring | Speaker layout, amplifier channels, codec routing, DSP filter blocks |
| Time alignment / phase / delay | **absent from this repo; requires external hardware** | No delay line or sample clock; `core.c` millisecond timers are mute/amp sequencing (`core_internal.h:19-36`) | DSP delay memory, sample rate, channel mapping |
| Compression / limiting / loudness / bass management | **absent from this repo; requires external hardware** | No envelope follower, detector, gain computer or subwoofer channel | DSP dynamics blocks, subwoofer output, measurement of amplifier headroom/clipping (`docs/audio-checklist.md:65-66`) |
| FIR / convolution / upmix | **absent from this repo; requires external hardware** | No convolution kernel, FFT, matrix or multi-channel PCM | DSP compute capacity, impulse-response loading path |
| Hardware gain selection (4 codes) | **config-only** (MCU sets 2 GPIO bits; attenuation behavior unknown) | `core.c:2111-2114`, `board.c:81-90`, `core.h:48-59`, `AudioData.java:52-75`, `docs/audio-checklist.md:65`, `AudioScreen.java:81` | Bench dB/load/transient measurement for all G0–G3, pin bias on released PF0/PF1 (`docs/audio-board-validation.md:17-19`) |
| Mute / amplifier / pop-free sequencing | **implemented** (control plane, not signal processing) | `audio.c:14-62`, `core.c:1992-2068`, `board.c:577-654`, `docs/audio-checklist.md:9-25,45-49` | Physical pin bias, amplifier turn-on/off noise, PA13 pull (`docs/audio-board-validation.md:17-21`) |
| Key beeps / warning tones | **partially implemented** (2 kHz TIM6 GPIO square wave on PA12; independent of speaker path) | `board.c:152-169,640-653`, `core.c:271-295`, `specifications/head-unit.md:25`, `docs/audio-checklist.md:30,47` | Scope confirmation of toggle frequency and flash-interference behavior |
| Reverse ducking (Android focus) | **partially implemented** (opt-in, foreground-only `AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK`; player may ignore; live focus untested) | `ReverseDucking.java:11-80`, `AudioData.java:220-223`, `AudioScreen.java:64-66`, `docs/audio-checklist.md:63-64` | Live Android focus test with music/nav/calls (`docs/audio-checklist.md:64`) |
| Reverse / call / source gain overrides | **config-only** (selects 4-code GPIO gain, not dB-processing gain) | `audio.c:20-27`, `core.c:622,1992-2001,2044-2048`, `AudioData.java:129-146` | Same gain calibration as above |

### Computational budget reality check on Cortex-M0 (4)(5)

Ground facts: 48 MHz ARMv6-M, no FPU, no SIMD, no DSP MAC instruction (`llvm-readelf -A`, `build.py:23`, `board_l7870.h:5`); 47,616 / 48,128 B flash → **512 B** margin (4); `.bss` 5,176 B with ≥1,536 B stack reserved → **≤1,448 B** additional static RAM (4); existing control loop already consumes ~3.595 M instructions/s awake (4).

Order-of-magnitude estimates (5 — analytical, not measured on silicon; Cortex-M0 MUL is multi-cycle/sequential, so per-MAC cost is conservatively ≥4 cycles and can approach ~32 cycles depending on operands/implementation):

* **10-band stereo parametric EQ** at 48 kHz = 10 biquads × 5 multiplies × 2 channels × 48,000 samples/s = **4.8 M integer MACs/s** → ~19 M cycles/s at 4 cycles/MAC, ~154 M cycles/s at 32 cycles/MAC. Even the optimistic bound is ~40% of the entire 48 MHz clock before any serial/CAN/control work, and the pessimistic bound is >3× the clock. Coefficients/state ≈ 10 bands × (5 coeff + 4 state) × 2 ch × 4 B ≈ **720 B** plus an audio block buffer (e.g., 2 ch × 64 frames × 2 B = 256 B) — RAM might barely fit with careful fixed-point, but flash cannot: a fixed-point biquad/EQ implementation plus coefficient tables and control glue is on the order of **2–6 KiB**, versus 512 B headroom.
* **Stereo 64-tap FIR** at 48 kHz = 64 × 2 × 48,000 = **6.144 M MACs/s** → ~25 M to ~197 M cycles/s; cannot coexist with the existing control loop and 1 ms tick. (Agent 8's independent estimate for stereo 64-tap FIR ≈49 M cycles/s is consistent in order of magnitude.)
* **No input samples exist**: even hypothetically fitting a filter, there is no I2S/TDM/SPI bus, no DMA audio stream, no codec to configure, and no electrical connection bringing PCM into the N32G031 (`board_l7870.h:6-26`, `board.c:380-431`, `core.h:138-147`). (1)(3)(4)

**Conclusion:** implementing DSP on the Cortex-M0 is technically indefensible under both resource and interface constraints. All DSP work belongs in the Android native audio stack or an external codec/DSP on the L7870 board. (1)(2)(4)(5)

---

## 10. Hardware discovery required (gating open item)

Direct cross-reference: **`docs/audio-checklist.md:67`** — "Identify the codec or DSP, owning service, routing and supported controls before implementing EQ, balance, fader, crossovers, subwoofer controls, timing, limiting or microphone processing. The existing source and GPIO interfaces do not provide those operations." (2)

Discovery sequence (all require a physical unit or vendor files; none can be completed from this repository):

1. **Board/schematic identification:** exact L7870 (and L6315) board revision, amplifier part and its input/Gain/AMP_CON/SD pins, codec/DSP chip part number, I2S/TDM/I2C/SPI routing and whether PB13/PA13/PB6/PF0/PF1 feed the amplifier directly or a pre-amplifier/DSP. (`docs/audio-board-validation.md:11-13`, `specifications/head-unit.md:5,231`) (2)
2. **Android SoC side:** pull live `com.syu.ms` APK and system audio HAL/vendor binaries from a unit with `python3 target/n32g031/bench.py adb-check --pull-apk ./com.syu.ms.apk` (`docs/single-unit-runbook.md:63-66`, `docs/user-guide.md:130-139`); inspect `/dev/ttyS2`, `getprop`, sysfs codec nodes, AudioFlinger/HAL libraries, I2C device addresses and any vendor EQ/DSP service or persisted presets. (2)(5)
3. **Control-surface reverse engineering:** determine which service owns codec/DSP control, the exact command/register map (or vendor SDK), stock preset format, sample rate, channel count and routing. Never guess register addresses or undocumented commands. (5)
4. **Electrical and acoustic baseline:** execute `docs/audio-board-validation.md:15-25` (PA13 bias, released-pin voltages, all 16 gain transitions with stable sine source and load, amplifier sequence, shared timer, flash interference) and `docs/audio-checklist.md:65-66` (gain direction, output voltage, clipping, noise, amplifier fault/current/temperature feedback). (2)

---

## 11. Proposals DSP-001 .. DSP-004

Only technically defensible improvements are listed. Each uses the full required register fields. None modifies production code in this audit.

### DSP-001 — Codec/DSP identification and control-surface specification (gating prerequisite)

| Field | Content |
|---|---|
| Current implementation | No codec/DSP identity, bus, control owner or register/command map exists in the repo. `board_l7870.h:6-26` declares only MCU GPIO/TIM/UART/ADC/DMA/RCC/PWR/FLASH/AFIO/EXTI; stock `com.syu.ms` and vendor audio binaries are absent (`CMakeLists.txt:140-142`); `docs/audio-checklist.md:67` is unchecked. (1)(2)(4) |
| Problem | Every DSP feature request is blocked on unknown hardware and unknown vendor control ownership; guessing commands or registers risks damaging the vendor audio path or bricking the DSP. No defensible EQ/crossover/time-alignment/limiter design can be written yet. (2)(5) |
| Proposed improvement | Create a versioned hardware-discovery record (documentation + read-only device-inspection checklist, no MCU firmware change): board revision, amplifier/codec/DSP part numbers, I2S/TDM/I2C/SPI topology, Android owning service and binder/HAL interface, stock preset storage, measured sample rate/channel count, and a capability matrix (which of EQ/balance/fader/crossover/time-alignment/dynamics/subwoofer/mic exist in stock). Gate all later DSP proposals on this record. |
| Expected benefit | Converts `docs/audio-checklist.md:67` from an open unknown into an evidence-backed capability map; prevents invented DSP features and unsafe vendor-command guesses; identifies whether requested processing is achievable on-board or requires an external DSP. |
| Hardware/software requirements | Physical L7870 (and optionally L6315) head unit on bench; schematic or PCB trace; ADB access to pull `com.syu.ms` and audio HAL; logic analyzer/I2C probe; vendor documentation or captured stock traffic. No N32G031 firmware changes. |
| CPU/RAM/latency impact | **MCU: zero** (documentation/discovery only). Android: read-only inspection during bench session; no runtime overhead. Audio latency: unchanged. |
| Compatibility risk | **Low** (read-only discovery; ADB pull does not modify the unit). Risk of misidentifying a board revision is controlled by recording exact hardware/firmware identifiers (`docs/audio-board-validation.md:11-13`). |
| Complexity | Low–Medium (investigation/documentation, no production code). |
| Priority | **P0 — blocks DSP-002..004 and all EQ/crossover/time-alignment/limiter work.** |
| Dependencies | None. |
| Verification | Completed discovery record with exact part numbers, bus topology, owning service and captured control examples; signed off against `docs/audio-checklist.md:67`; cross-check that no assumed register address or undocumented command is used. |

### DSP-002 — Calibrate and document the 4-code PF0/PF1 hardware gain

| Field | Content |
|---|---|
| Current implementation | `Settings.gain` (0..3) and `AudioOptions` per-source/call/reverse gain overrides plus one (`core.h:48-59`, `audio.c:7-13,20-27`, `core.c:1196-1200,1992-2001,2111-2114`, `board.c:81-90,587`). Android exposes G0..G3 and warns "Gain codes have no verified loudness order" (`AudioScreen.java:33-36,81`; `docs/audio-checklist.md:65`; `docs/user-guide.md:208`). |
| Problem | No dB-per-code measurement, no verified monotonic ordering, and no transient/skew data for PF0/PF1 transitions; `docs/audio-checklist.md:65` and `docs/audio-board-validation.md:19` are open. Applying a gain override can unexpectedly raise volume (companion warns "Gain changes can be loud", `AudioScreen.java:294-295`). Any future loudness/bass-management feature needs a known gain scale. |
| Proposed improvement | Bench-measure all 16 ordered gain-code transitions with a stable sine source and rated load; record output voltage, dB change, THD/noise/clipping and physical skew on PF0/PF1, plus released-pin bias on sleep (`docs/audio-board-validation.md:17-19`). Populate a calibration table in documentation and correct the UI labels/ordering *only if* measurements justify it; keep MCU gain code values unchanged by default for stock compatibility. |
| Expected benefit | Truthful G0–G3 labels, verified monotonicity or explicit non-monotonic map, quantified click/transient risk, and a calibrated gain reference for any future external-DSP loudness feature. |
| Hardware/software requirements | Bench fixture, audio generator, oscilloscope/audio analyzer, rated speaker/load, `control.py audio-test --step` or `0B 05 n` commands (`docs/audio-board-validation.md:17-21`), stock board for comparison. No MCU firmware change. |
| CPU/RAM/latency impact | **MCU: zero** (measurement + documentation; optional Android label-only change). Audio latency unchanged. |
| Compatibility risk | **Low** if MCU gain codes and default stock behavior stay unchanged; **medium** if UI gain ordering is later changed (must preserve stock command values `0B 05 0..3`). |
| Complexity | Low (bench procedure + documentation), Medium if Android UI mapping changes. |
| Priority | **P1** (safety-relevant prerequisite for any volume/loudness feature). |
| Dependencies | DSP-001 for knowing what stage PF0/PF1 controls; bench fixture availability. |
| Verification | Completed 4×4 transition matrix in the bench record with dB/voltage/THD/transient values; `docs/audio-checklist.md:65` closed; optional JVM UI test if labels change. |

### DSP-003 — Characterize the end-to-end audio control-to-sound path (latency, noise, blocking points)

| Field | Content |
|---|---|
| Current implementation | Control timings are implemented and modeled (`AMP_DELAY=6500` `audio.h:7`; `T_SOUND=3000`, `T_UNMUTE=900`, `T_TEMP_MUTE=2900`, `T_TEMP_SOUND=2050`, `T_RADIO_MUTE=1910` `core_internal.h:20-35`; `Policy` delays `core.h:17-38`; `AudioLog` 40-entry ms timeline `audio.c:65-122,151-163`), but no physical audio measurement exists (`docs/audio-checklist.md:31,64-66`; `docs/audio-board-validation.md:3`). |
| Problem | "Not present / unobservable in this repository" applies to sample rate, bit depth, buffer depth and audio latency. Without a time-aligned capture of PB6/PA13/PB13/PF0-PF1 plus analog output, pop-free settings cannot be validated, and any future external-DSP integration cannot state an audio-latency budget. |
| Proposed improvement | Execute the bench plan in `docs/audio-board-validation.md:15-25` with a common time reference: capture cold start, sleep/wake, amplifier sequence, gain/source mutes, shared timer and flash interference alongside the analog audio output; correlate against `F4 09`/`F4 0A` timeline and counters; record audio-path latency, silence depth, noise floor, clipping and amplifier turn-on/off transients. Document explicitly which parameters belong to Android/codec (unobservable from MCU). |
| Expected benefit | Closes `docs/audio-checklist.md:31` and supplies the missing (4) measurement evidence for mute/amp sequencing and external-DSP interface timing; distinguishes electrical click from codec/Android behavior. |
| Hardware/software requirements | Isolated bench unit, scope/audio analyzer with analog probe on amp output and digital probes on PB6/PA13/PB13/PF0/PF1/PA12, `control.py audio-trace` / `audio-stats` / `audio-test --step`, stock comparison unit. No production code change. |
| CPU/RAM/latency impact | **MCU: zero** (measurement only). Existing control timings unchanged. |
| Compatibility risk | **Low** (bench only; follow `docs/single-unit-runbook.md` authorization/recovery). |
| Complexity | Medium (bench time and instrumentation). |
| Priority | **P1**. |
| Dependencies | DSP-001 (to know where to probe the audio output and which codec owns the analog path); shares bench fixture with DSP-002. |
| Verification | Raw traces with common time reference saved per `docs/audio-board-validation.md:13`; every row of the table at `:15-25` either passed with numbers or explicitly flagged open; `F4 09` timeline agrees with scope edges. |

### DSP-004 — Opt-in Android transient ducking across MCU gain/source transitions

| Field | Content |
|---|---|
| Current implementation | MCU silences PB6 around gain changes (`gain_mute_10ms`, `core.c:1992-2001`) and source changes (`source_mute_10ms`, `core.c:622,2048`); `ReverseDucking.java:11-80` already implements foreground-only `AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK` for reverse using `F2` diagnostics, with 3,500 ms freshness expiry and no stream-volume writes. Live focus behavior is untested (`docs/audio-checklist.md:63-64`). |
| Problem | When `gain_mute_10ms`/`source_mute_10ms` are zero (stock default), a gain or source change can produce an audible step/click; setting them mutes *all* speaker sources (including navigation and parking tones). Android has no complementary transient-ducking path for those transitions, and the existing reverse-ducking path itself has not been validated on live players. |
| Proposed improvement | First validate the existing `ReverseDucking` focus request on a real unit with music, spoken navigation, calls, a player that pauses, manual volume changes, focus denial, disconnect and foreground loss (`docs/audio-checklist.md:64`). Then, only if live focus ducking proves effective and non-disruptive, add an opt-in foreground-only companion mode that requests transient ducking around observed gain/source changes from `F2`/`F4 09`, with a short bounded window, cancellation on disconnect/stale state, and **no** `setStreamVolume` writes. Leave MCU firmware and stock behavior unchanged. |
| Expected benefit | Reduces audible gain/source transition steps without lengthening the MCU's global PB6 mute; reuses an existing Android focus precedent; stays reversible and compatible with stock services. |
| Hardware/software requirements | Extended audio diagnostics (`FEATURE_AUDIO_LOG` / bit 22, `docs/protocol.md:256`), live Android audio focus policy, companion app foreground. No codec register access, no MCU DSP. |
| CPU/RAM/latency impact | **MCU: zero.** Android: one `AudioFocusRequest` per transition (negligible); adds no PCM processing or sample latency. |
| Compatibility risk | **Medium**: a player may pause rather than duck, or another app may own focus; mitigated by foreground-only opt-in, `AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK` (not `GAIN`), bounded timeout, immediate release on loss/focus denial, and default-off. Does not alter stock FYT service frames. |
| Complexity | Medium (Android lifecycle/timer work + live device validation). |
| Priority | **P2** (after DSP-001/003 establish the real audio path and baseline). |
| Dependencies | Live focus validation from `docs/audio-checklist.md:64`;DSP-003 baseline to confirm whether the transient is electrical rather than source-switch behavior. |
| Verification | Live device matrix per `docs/audio-checklist.md:64`; confirm no stream-volume setting is written (`ReverseDucking.java:11`); confirm MCU frame traffic unchanged and focus released on disconnect/background; existing `CompanionTests.java` JVM tests still pass. |

### Rejected / non-proposals (explicit boundary)

| Candidate | Reason rejected | Evidence |
|---|---|---|
| MCU-side graphic/parametric EQ, biquads, crossovers, FIR/convolution, time alignment, compression/limiting/loudness, bass management, upmix | **Absent interface and infeasible budget**: no PCM enters the N32G031; no FPU/SIMD/DSP MAC; 512 B flash margin; ≤1,448 B static RAM headroom; 48 MHz already carrying a 3.6 M instr/s control loop; 10-band stereo EQ ≈4.8 M MACs/s (19–154 M cycles/s), stereo 64-tap FIR ≈6.1 M MACs/s (25–197 M cycles/s) | `board_l7870.h:6-26`, `core.h:138-147`, `audio.c`, `build.py:23-24`, `memory.ld:6-7,40`, `arm-none-eabi-size`, `docs/audit/notes/agent5-perf.md:124-137`, `docs/audio-checklist.md:67` (1)(2)(4)(5) |
| Guessing codec I2C/SPI register writes or undocumented vendor DSP commands | No codec identity, bus map or vendor documentation in repo; high risk of hardware misuse | `docs/audio-checklist.md:67`, `CMakeLists.txt:140-142` (2) |
| Adding a new MCU "DSP" opcode under `0xF0`–`0xF6` | Would be a non-stock command with no reachable signal-processing target; extension opcodes are already reserved for health/policy/diagnostics/CAN/power | `core.c:1155-1184,920-996`, `docs/protocol.md:25-32` (1)(2) |

---

## 12. Overlaps, coordination and open unknowns

**Cross-agent alignment:**

* Agent 8 (`docs/audit/audio-investigation/agent8-advanced-features.md`) independently rejects native-MCU DSP (R-01/R-02) and supplies a crosswalk: `DSP-001 = HW-06 + FEAT-016/017/018`; `DSP-002 = HW-02 + FEAT-011`; `DSP-003 = HW-01/03/07 + FEAT-019`; `DSP-004 = FEAT-007` (`ReverseDucking.java` precedent). No conflicting proposal IDs.
* Agent 2 (amplifier integration) owns PB13/PA13/PB6 sequencing, `audio_amp_state()` gate alignment and pop-free behavior; this note deliberately makes **no** proposal in that area.
* Agent 3 (Android audio integration, `docs/audit/audio-investigation/agent3-android-integration.md`) owns `AudioControl`/`MainActivity`/`SerialLink` transactions and `ReverseDucking` lifecycle; `AND-003` covers reverse-triggered focus from `F2.dig_in` bit 1 / `F5 00`, `AND-008` documents the existing GPIO-only boundary, and `AND-010` scopes vendor Android image investigation as blocked. DSP-001 (codec/DSP discovery) and DSP-004 (ducking on gain/source transitions) are distinct from those; DSP-004 is gated on their live-focus validation.
* Agent 5 (firmware reverse engineering) owns deeper disassembly; this note reports only boundary-level static artifacts (symbols, sections, MMIO base scan, stock-version strings).
* Agent 7/architecture notes (`docs/audit/notes/agent7-architecture.md:114,364`) and Agent 2 (`docs/audit/notes/agent2-state-machine.md:323,467-478`) already cover the `audio_amp_state()` gate mismatch (`SM-08`/`IMP-16`); not duplicated here.

**Open unknowns (all require device/bench evidence; none resolvable from this repo):**

1. Codec/DSP chip identity, Android owning service, routing and supported controls (`docs/audio-checklist.md:67`) — **hard gate** for every DSP feature. (5)
2. Amplifier/codec pin functions, PA13 bias, released-pin voltages and sleep current (`docs/audio-board-validation.md:3,17-18`; `specifications/head-unit.md:231`). (5)
3. Gain code direction, dB spacing, monotonicity, clipping, noise and transition transients (`docs/audio-checklist.md:65`). (5)
4. Amplifier fault/current/temperature feedback (`docs/audio-checklist.md:66`): supply ADC (`PA1`) and SoC temperature are **not** amplifier measurements. (2)(3)
5. Live Android audio focus behavior with music, navigation, calls, focus denial and foreground loss (`docs/audio-checklist.md:64`). (5)
6. Sample rate, bit depth, buffer depth and end-to-end audio latency of the real audio path (Android native stack + codec/DSP + amplifier): **not present / unobservable in this repository**. (2)(5)
7. Physical Cortex-M0 CPI, flash-wait stalls and ADC/flash timing; emulator instruction counts are not silicon measurements (`docs/audit/notes/agent5-perf.md:139-142`). (4)(5)
