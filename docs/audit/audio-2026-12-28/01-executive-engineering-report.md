# Deliverable 1 — Executive Engineering Report

## 1. Scope and authority boundary

Nine specialist agents independently audited `/Users/nicolaskheirallah/Documents/GitHub/OpenFYT-MCU`
at HEAD `72bb4d6` (parent `4a42712`), read-only, producing 4,111 lines of evidence notes in
`docs/audit/audio-investigation/`. This report consolidates, deduplicates and validates those
findings. **Nothing in production source, firmware, DSP configuration, EQ, gain defaults,
AudioPolicy, MCU commands or CAN behavior was changed.**

## 2. What the audio system actually is

OpenFYT-MCU replaces the MCU on FYT `UIS7870` (`L7870`) head units, with an experimental
`UIS7862` (`L6315`, TS10) build. It cooperates with the resident stock bootloader and stock
FYT Android services (`README.md:3-7`). The N32G031 runs a 1 kHz control state machine
(`target/n32g031/app/core.c`, `power_mgr.c`) that evaluates ignition, supply ADC, CAN/vehicle
flags, host serial frames (`88 55` framing, 115200 8N1) and stored policy, then drives GPIO
lines via `apply()` (`board.c:577-654`) and `outputs()` (`core.c:2002-2137`):

- `PB6` sound enable (HIGH = unmuted), `PA13` secondary mute (HIGH = silent; SWD pin for the
  first ~10 s), `PB13` AMP_CON (HIGH = amplifier enable), `PB7` antenna supply, `PF0`/`PF1`
  2-bit global gain (G0..G3), `PA12` 2 kHz buzzer / `PA11` IR, `PA1`/`PA3` supply/light ADC.
- Audio options (`AudioOptions`, 24 B at `Settings+348`) and `Policy` (24 B at
  `Settings+204`) are persisted in a CRC-protected log (`store.c`, 4 × 512 B at
  `0x0800E000`), imported from stock settings at `0x0800F000` only for lines/gain/steering
  options (`import.c:80-131`), and edited through the `0xF0`-`0xF4` extension protocol and
  Android companion app.
- There is **no PCM path through the MCU**: no I2S/TDM/SPI/I2C/DAC MMIO base is used
  (`board_l7870.h:6-35`, `board.c:329-431`), no audio sample buffer exists in `Core`
  (`core.h:138-147` holds only ADC booleans/8-bit readings), and disassembly of
  `build-m0/n32g031/openfyt.bin` and `build-incident/stock.bin` confirms no DSP/sample
  symbols. The on-chip N32G031 SPI1_I2S/I2C are unused (manual present at
  `build-incident/manual.pdf`/`manual.txt`).

**Consequence:** the mission's DSP, codec, Audio HAL, amplifier IC, speaker-layout and
acoustic-quality questions cannot be answered from this repository alone. The honest answer
is an explicit hardware/device discovery gate (`AIP-002`), not guessed register maps or
invented DSP capabilities.

## 3. Systemic root causes (evidence-weighted)

| ID | Root cause | Evidence | Consequence |
|---|---|---|---|
| RC-1 | **Control-plane vs audio-plane confusion** | `audio.h:5-6` explicitly says "Nothing here changes an output"; `audio.c:1-179` only derives gain/amp/mute state and diagnostics; `docs/audio-checklist.md:67` unchecked | Any request for EQ/crossover/time-alignment on this MCU is physically impossible; must target stock Android/vendor DSP or external hardware |
| RC-2 | **Single behavioral baseline, no board measurement** | `specifications/head-unit.md:5,147-152,229-231`; `docs/audio-board-validation.md:3`; `README.md:12-14` | All pin polarity, released-pin bias, gain dB order, amp identity, pop amplitude and sleep current remain hypotheses; no sound-quality claim is defensible yet |
| RC-3 | **Duplicated gating predicates** | `audio_amp_state()` `audio.c:39-57` omits `alive`/`ready`/`amp_off_at`/`PWR_RUN` gates used by `outputs()` `core.c:2008,2028-2032`; prior `D-07`/`SM-08` | Diagnostics can report `AMP_PENDING`/`AMP_WARMING` while PB13 is actually blocked → misleading fault triage |
| RC-4 | **Divergent shutdown/mute paths** | `ask_suspend()` `power_mgr.c:417-429` and `rest()` `power_mgr.c:282-294` call `amp_drive(false)` without `amp_hold()` (`core.c:1968-1972,2035-2042`); `board.c:578-583` relies on map order for PB6-before-PB13 | Pop/click risk and inconsistent mute lead across lifecycle paths; hardware amplitude unmeasured |
| RC-5 | **Tight flash/resource headroom** | Fresh HEAD `72bb4d6` build: `openfyt.bin` 44,200 B, `.text` 44,180 B, `.bss` 5,156 B vs 48,128 B app slot → **3,928 B margin**; stack space 3,016 B with 1,536 B linker floor (`memory.ld:6-7,40`) | No room for native DSP code/coefficients; any new firmware feature requires flash consolidation first |
| RC-6 | **Stale scratch artifacts poisoning conclusions** | `build-m0/n32g031/openfyt.bin` 47,616 B (Dec 28 00:46) predates `f19354f`; `build/n32g031/openfyt.bin` 23,284 B fails `board_audio_test.py` (Agent 7); `docs/audit/notes/agent5-perf.md` and `docs/audit/2026-12-28/07-baseline-performance.md` cite 47,616 B / 5,176 B / 3.595M instr/s | Incorrect baseline for CPU/flash/feature decisions; `AIP-001` re-baselines from HEAD |
| RC-7 | **Stale bundled APK vs HEAD** | `android/OpenFYT-Companion.apk` (Dec 28 08:21) still contains `DrivingStateBridge`; `DrivingStateBridge.java` was deleted in `acf9f67` and is absent from current `android/src`. Prior findings `F-05`, `F-26`, `IMP-11`, `IMP-13` describe a removed automatic F1 06 bridge | Earlier audit conclusions are stale; current HEAD has manual F1 06 only (`MainActivity.java:791-794`) |
| RC-8 | **Amplifier protection telemetry absent** | Monitored: PA1 supply ADC (`SUPPLY_LOW=64`/`OK=70`; L6315 `168`/`162`), PVD ~2.7 V, host-reported `F1 02` SoC temp (`core.c:839-844`), `AudioLog` counters (`audio.c:132-179`). Not monitored: amp fault pin, amp thermal/current, speaker short, clipping, audio presence | No fail-safe reaction to amplifier thermal/current fault; SoC temperature is not amplifier temperature (`docs/audio-checklist.md:65-67`) |
| RC-9 | **Variant stamps ≠ wiring identity** | `build.py:151-155,207-223`, `bench.py:150-244`, `UpdateValidator.java:143,151-185`; `docs/comparison.md:223`: "A variant tag only lets the update be accepted" | `SHTU`/`YIN`/`AYI`/`E60` cannot authorize a gain or amp profile; zero Harman Kardon / Bowers & Wilkins / aftermarket support exists in the tree |
| RC-10 | **No acoustic measurement evidence** | `docs/audio-checklist.md:63-67`; all 12 symptom classes in Deliverable 6 have empty measurement class; F4 09 timeline is 1 ms control-line change log, not audio spectrum | Baseline THD+N, SNR, frequency response, gain ΔdB, pop amplitude, latency loopback must be measured before any quality claim |

## 4. Conflict resolution between agents and prior audits

1. **Flash/RAM/CPU baseline (Agents 1, 2, 5, 7 vs Agent 6).** Adopt Agent 6's HEAD rebuild
   methodology, corrected to current HEAD `72bb4d6`: **44,200 B `openfyt.bin`, 44,180 B
   `.text`, 5,156 B `.bss`, 3,928 B flash margin** (isolated `/tmp/audio-audit-head` cmake
   build, `size`). The frequently cited 47,616 B / 5,176 B / 3.595M instr/s numbers are
   from stale `build-m0` and are marked superseded. Agent 7's finding that
   `board_audio_test.py` passes on `build-m0` but fails on stale `build/` is consistent:
   functional pass on one stale tree does not make its resource numbers current.
2. **`tda7708_7708L(0)` / `dsp41` (`docs/single-unit-runbook.md:23`).** Agent 2 identifies
   these as Android radio/tuner strings on one unit; Agents 4 and 9 treat them as an
   unverified DSP hint. **Resolution:** they are unverified single-unit Android-side strings
   under "Radio / Audio", not evidence of the power-amplifier IC, codec, sample format,
   control protocol or available DSP features. No hardware attribute is inferred from them.
3. **Automatic F1 06 reverse bridge (Agent 3 vs prior `docs/audit/notes/agent4-android.md`).**
   Current HEAD has no `DrivingStateBridge.java`; manual F1 06 only. Prior findings F-05,
   F-26, IMP-11, IMP-13 are stale on this point and are superseded by `AND-006`/`AIP-024`.
4. **New protocol opcode (Agent 8).** Adding `0xF7` requires widening `heard_in()`
   exclusion (`core.c:998-999` currently `op<=0xF6`) and `FEATURE_BITS`
   (`parts.h:32`, `0x00FFFFFF`) plus `FEATURE_NAMES[24]` in `OpenFytProtocol.java:44-69`.
   This is a hard dependency of `AIP-032`, not an optional cleanup.
5. **`PB6` polarity.** `board.c:580` + `core.c:2067` drive `PB6` HIGH to unmute, LOW to
   mute, consistent with `specifications/head-unit.md:20` ("sound enable, held low until
   host up"). Physical voltage/load at the connector remains unmeasured (`AIP-005`).

## 5. What is genuinely achievable

- **Near-term, software only, no acoustic behavior change:** unify amplifier start-allow
  predicate, uniform pop-free sequencing, diagnostics truthfulness, wrap-safe timestamps,
  atomic shared-state handoffs, single per-tick predicate evaluation, bounded flash stalls,
  Android link-state gating, golden protocol conformance tests. All verifiable in the host
  simulator, C tests and `audio_compare_test.py` / `board_audio_test.py` on a fresh HEAD build.
- **Medium-term, hardware-gated:** bench-verified pin polarity/bias/gain dB/transients,
  amplifier fault/thermal/current discovery, capability detection with versioned profiles,
  intelligent mute, per-source gain profiles, SoC thermal monitoring, Android focus ducking,
  external I2C/UART amplifier and external DSP control planes.
- **Out of scope for this MCU (must target vendor Android DSP or external hardware):**
  graphic/parametric EQ, FIR correction, active crossovers, time alignment, phase, dynamic
  compression/limiting, loudness, bass management, up/downmix, mic-based room calibration.
  Quantitative rejection: 48 MHz Cortex-M0 without FPU/DSP MAC, 3,928 B flash margin,
  ~3 KB static RAM headroom, 44,180 B `.text` already, and zero PCM input; e.g. stereo
  64-tap FIR @48 kHz ≈ 6.14M MAC/s (>100 % of one core) and ≥1.5 KiB RAM, 5-band stereo
  biquad ≈ 19–38M cycles/s (40–80 % CPU).

## 6. Engineering Health Scorecard

Scores are evidence-weighted; **Unverified** is used where physical or vendor-side evidence is
required and no defensible score can be assigned. Scores describe the *audio subsystem as
audited in this repository*, not the whole head unit.

| Dimension | Score /10 | Evidence |
|---|---:|---|
| DSP architecture | 1 | No DSP/PCM path on MCU (`audio.h:5-6`, `board_l7870.h:6-35`, ELF/binary scan); coherent control-plane architecture but no signal-processing architecture in repo |
| DSP processing capabilities | 0 | All EQ/filter/crossover/delay/dynamic/FIR features absent in source and binaries; `docs/audio-checklist.md:67` open |
| Amplifier integration | 3 | Complete GPIO/state/gain/sequencing control (`audio.c`, `core.c:1959-2137`, `board.c:577-591`) but amplifier IC, power, protection, diagnostics all unknown |
| Audio HAL implementation | Unverified | No Audio HAL, AudioFlinger, AudioPolicy XML or vendor audio library in repo (Agent 3 §1; APK 22 entries, no `lib/*.so`); requires stock Android image |
| Audio routing | 2 | 18 host→MCU source commands and gain arbitration (`core.c:653-661`, `audio.c:20-27`), GPIO-only mute/amp; no Android stream routing in repo |
| Audio signal integrity | Unverified | No analog/audio-band measurement; PA1 ADC is supply only (`power_mgr.c:148-177`), F4 09 is control-line timeline (`audio.c:151-163`) |
| Sound processing quality | Unverified | No EQ/DSP processing here; G0..G3 direction/dB/headroom unmeasured (`docs/audio-checklist.md:65`) |
| Audio latency | 5 | Deterministic control-to-GPIO timings measured in emulator (`AMP_DELAY=6500`, `T_AMP_FREE=4500`, `T_AMP_OFF=90`); end-to-end acoustic latency unmeasured |
| Real-time performance | 7 | 1 kHz tick measured 3,992–6,062 instr/ms under CAN+F2 stress (Agent 6 §2.2); bounded control loop, no PCM deadlines on MCU |
| Memory utilization | 7 | Fresh HEAD `.bss` 5,156 B of 8,176 B RAM, ~3,016 B stack space with 1,536 B floor; 3,928 B flash margin; 249 B stack buffer in F4 09 is the largest audio-path allocation |
| Audio reliability | 6 | 114/114 scenario checks, `core and storage: ok`, `audio_compare_test.py` 3/3, `board_audio_test.py` on fresh image ok; duplicated gating predicates and divergent shutdown paths remain |
| Initialization and lifecycle | 6 | Documented 12 event sequences and 18-scenario matrix (Agent 7 §2, §5); PA13 10 s SWD window and released-pin bias unverified on hardware |
| Hardware compatibility | 3 | One modeled stock baseline (`2026.07.21` NOR_53_L7870_E60), experimental L6315; variant tags are stamp-only; zero evidence for HK/B&W/aftermarket |
| Extensibility | 4 | `0xF0`-`0xF4` protocol and 24 B Policy/AudioOptions are clean seams, but 3,928 B flash margin and absent hardware-identity abstraction limit growth |
| Diagnostics and observability | 7 | `F2` 70 B snapshot, `F4 09` 40-entry ms timeline, `F4 0A` counters, `F3` event log, Android explanations; amp fault/thermal/clipping telemetry missing |
| Test coverage | 7 | Strong digital parity/unit/scenario coverage (`core_test.c`, `audio_compare_test.py`, `board_audio_test.py`, `scenario_test.py`, `CompanionTests.java`); zero physical/electrical/acoustic coverage |

## 7. Approval gate

This investigation ends at the backlog (`08-improvement-backlog.md`) and roadmap
(`10-implementation-roadmap.md`). **No implementation is authorized.** Explicit approval of
individual `AIP-xxx` IDs or a roadmap phase is required before any code, configuration,
firmware or hardware behavior changes. Physical bench work must follow
`docs/single-unit-runbook.md` and `docs/audio-board-validation.md` with stock baseline first.
