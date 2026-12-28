# Deliverable 6 — Audio Quality & Signal Integrity Report

## 1. Disciplined verdict

No sound-quality improvement is claimed in this audit. There are **no acoustic
measurements** in the repository, no audio-band telemetry, and no DSP processing on the
MCU. All 12 symptom classes have an **empty measurement-evidence class**; physical signal
integrity, gain direction/ΔdB, THD+N, SNR, frequency response, channel separation,
pop amplitude and end-to-end latency remain `Unverified`.

## 2. Gain staging as actually implemented

- **Controls:** `PF0`/`PF1` 2-bit global gain G0..G3 written atomically in one `BSRR`
  (`gain|((gain^3)<<16)`) plus one `CRL` write (`board.c:79-90`), `Settings.gain` @186
  (`core.h:116`), `0B 05 n` host command, `source_gain[7][2]`/`call_gain`/`reverse_gain`
  with `audio_gain()` precedence reverse > call > source > common (`audio.c:20-27`).
  All 16 gain transitions are checked by `target/n32g031/tests/board_audio_test.py:75-99`.
- **Uncertainty:** gain direction, ΔdB per code, analog-vs-digital nature, headroom and
  clipping are explicitly unmeasured (`docs/audio-checklist.md:65`, `docs/user-guide.md:208`,
  `AudioScreen.java:81`, `docs/comparison.md:20`). No dB label is assigned.
- **Transition blanking:** `gain_step()` (`core.c:1992-2001`) blanks PB6 for
  `gain_mute_10ms` (0..50 × 10 ms); `source()` (`core.c:622`) blanks PB6 for
  `source_mute_10ms` (0..100 × 10 ms). **PA13 is not blanked**; physical skew of `1↔2`
  (both PF bits flip, transient G0/G3) is unmeasured (`docs/audio-board-validation.md:19`).
  No amplitude ramp or limiter exists (`AIP-021`).

## 3. Symptom → technical cause classification (5 evidence tiers)

Evidence tiers: **(1) source-code**, **(2) configuration**, **(3) hardware-level**,
**(4) measurement**, **(5) unverified hypothesis**.

| Symptom | (1) Source-code evidence | (2) Config evidence | (3) Hardware-level | (4) Measurement | (5) Unverified hypotheses |
|---|---|---|---|---|---|
| Static noise (hiss/buzz/hum) | PA13 AF+weak pullup 10 s (`board.c:346-353`), released-pin Hi-Z no pull (`power_mgr.c:341-344`), muted PB6 bypassed by buzzer (`board.c:650-653`) | `FEATURE_*`, `AudioOptions` mute flags | PA13 pull may be insufficient; released-pin bias unknown (`specifications/head-unit.md:142`) | **None** | Ground topology, PSRR, board layout |
| Alternator whine | PA1 supply ADC 1 kHz DMA + EMA only (`power_mgr.c:148-177`), no audio-band ripple measurement | `Policy` supply thresholds | No audio-band supply telemetry | **None** | Supply ripple coupling into analog audio path |
| Ground loops | PB6/PB13/PB7/PF0-PF1 single-ended GPIO references | None | Connector pinout/ground return unknown | **None** | Chassis ground offsets, amplifier input topology |
| Pops / clicks | PB6→PB13 ordering only by `apply()` map order (`board.c:578-583`); `ask_suspend()`/`rest()` call `amp_drive(false)` bypassing `amp_hold()` (`power_mgr.c:282-294,417-427` vs `core.c:1968-1972,2035-2042`); `T_MUTE_PIN=10055` PA13 SWD handover with PUPDR=1 | `mute_lead_ds`, `unmute_lag_ds`, `amp_on_ds`, `amp_off_ds`, `gain_mute_10ms`, `source_mute_10ms` | Released PB13/PB7/PF0/1 Hi-Z; amp turn-on/off transient unknown | **None** (F4 09 has 1 ms resolution, cannot certify sub-ms transients) | Whether configured delays hide actual amp transients |
| Dropouts (brief silence) | `power_dipped()` 5 ms (`power_mgr.c:273`), `T_SOUND_BACK=3900` (`core.c:2100`), `host_silent`, `sound_due`/`sound_at`, `quiet_why` | `POLICY_CRANK_MUTE`, `7E`, `7F` | Supply dip / crank behavior | **None** | Host link stalls, source switching gaps |
| Distortion / clipping | 4 discrete gain codes, no limiter, no audio level detector | `source_gain`/`call_gain`/`reverse_gain` | Analog/digital gain stage unknown | **None** | Gain code causing input clipping |
| Uneven channel levels | Only one global 2-bit gain pair; no per-channel control | "Factory/External amplifier" starting points (`AudioData.java:77-99`) | Speaker/amp channel gains unknown | **None** | OEM balance/fader held in stock DSP |
| Bass cancellation | No subwoofer/crossover/phase controls | None | Speaker phase/layout unknown | **None** | Polarity inversion in harness or stock DSP |
| Incorrect crossover | No crossover implementation anywhere in repo | None | Crossover possibly in stock DSP/amp | **None** | Stock crossover settings |
| Audio cutting out after extended operation | Trial handover after 5 min / 2 min (`trial.h:12-20`, `board.c:828-842`), crash-streak fallback (`trial.c:59-71`), 49.7-day `core_age` wrap handled by `hold_ages()` (`core.c:2176-2195`) | Trial/policy flags | Silicon thermal / brownout unmeasured | **None** | Thermal shutdown, flash wear, amp protection |
| Unexpected mute | Full `mute_reason` 8 bits + `mute_more` 4 bits (`core.c:2049-2068`), 10 `QUIET_*` causes (`core.h:213`, `audio.c:58-62`, `core.c:2101-2110`), `01 AA 71` temp mute, idle source PA13 1.9 s (`specifications/head-unit.md:177`) | `POLICY_REV_MUTE`, `POLICY_AMP_ALWAYS_ON`, `AUDIO_BEEP_IS_OFF` | PA13 weak pull-up on SWD pin | **None** | Host/Android focus muting |
| Source-dependent differences | 18 source codes (`core.c:653-661`), call ignores `18`/`1B`, reverse ignores all sources (`specifications/head-unit.md:175-177`), gain overrides (`audio.c:20-27`) | `source_gain[7][2]` | Analog source gain staging unknown | **None** | Stock Android per-source mixer/EQ |

## 4. Timing constants relevant to audible transients

| Constant | Value | Anchor |
|---|---|---|
| `AMP_DELAY` / `T_AMP_FREE` | 6500 / 4500 ms | `audio.h:7`, `core.c:263` |
| `amp_start_ds` / `amp_warm_ds` / `amp_rest_ds` | 0..150 / 0..150 / 0..100 (0.1 s) | `core.h:53-55`, `audio.c:28-37` |
| `mute_lead_ds` / `unmute_lag_ds` / `amp_on_ds` / `amp_off_ds` | 0..255 / 0..100 / 0..50 / 0..50 (0.1 s) | `core.h:23,31-32` |
| `T_MUTE_PIN` / `PROBE_MS` | 10055 / 10000 ms | `core_internal.h:21`, `board.c:347` |
| `T_SOUND` / `T_UNMUTE` / `T_TEMP_MUTE` / `T_TEMP_SOUND` | 3000 / 900 / 2900 / 2050 ms | `specifications/head-unit.md:135-142,157` |
| `T_RADIO_MUTE` / `T_RADIO_NEXT` / `T_AMP_OFF` / `T_SHUTDOWN` | 1910 / 910 / 90 / 1000 ms | `core.c:2100`, `core.c:1968-1972`, `core_internal.h` |
| `MAX_BEEP_WAIT_MS` | 500 ms (flash save deferral under `TIM6` buzzer/IR) | `board.c:849-861` |

Digital verification exists for pin/frame parity (`audio_compare_test.py` 3/3 OK,
`compare.py:440-513`, `scenarios/audio.txt:1-43`, `board_audio_test.py`); **these prove
timing of control lines only, not acoustic absence of pops.**

## 5. Measurement plan (baseline before any acoustic claim)

Prerequisites: follow `docs/single-unit-runbook.md` Stages 0-7 (authorization, stock backup,
board ID, SWD recovery) and `docs/audio-board-validation.md`; capture the **stock** baseline
on the same fixture first; never drive an unknown or shared pin; no testing in a moving
vehicle. Record board revision, amp/harness, firmware build, policy bytes, supply and load,
probe type and sampling interval, with a common time reference; repeat cold start/sleep/wake
≥3× per configuration and report outliers.

| ID | Check | Instruments / stimulus | Acceptance evidence |
|---|---|---|---|
| M1 | Gain direction/ΔdB & PF0/PF1 skew | Stable sine, audio analyzer/scope, all 16 ordered G0..G3 pairs | Monotonic gain order and ΔdB; no intermediate code or audible transient, especially 1↔2 |
| M2 | Clipping & headroom | Swept level at max gain, THD+N vs level | Numeric clip point; compare stock |
| M3 | THD+N | 1 kHz reference, audio analyzer | Stock-referenced threshold |
| M4 | SNR / noise floor | Input terminated, A-weighting | Stock-referenced threshold; check mute/PA13 bias |
| M5 | Frequency response & channel separation | Swept sine, per-channel capture | ±dB limits and crosstalk from stock |
| M6 | Polarity / phase | Impulse / polarity test per channel | Channel polarity truth table |
| M7 | Impulse / pop and mute-before-amp-off | Scope on PB6, PA13, PB13, PF0/1 + audio output across boot, ignition off, gain/source change, updater handover | Peak transient amplitude vs stock; PB6 low before PB13 off |
| M8 | Command-to-audio latency loopback | Trigger on serial command, record audio output onset | End-to-end ms including amp turn-on |
| M9 | Supply ripple, crank/ground loops, released-pin bias | Scope/PSRR sweep, released pin voltages, sleep current | Alternator ripple rejection; no floating/back-powered lines |
| M10 | ≥60 min soak + thermal/stress | Long playback, thermal chamber if available | No dropouts, stuck mute or volume jumps |
| M11 | Level-matched ABX (last) | Only after M1-M10 | No subjective claim without matched levels and M1-M10 deltas |

## 6. Proposals

`AQ-001`..`AQ-012` map to canonical `AIP-005`, `AIP-006`, `AIP-007`, `AIP-008`,
`AIP-010`, `AIP-011`, `AIP-013`, `AIP-021`, `AIP-035`, `AIP-036` (Deliverable 8).
