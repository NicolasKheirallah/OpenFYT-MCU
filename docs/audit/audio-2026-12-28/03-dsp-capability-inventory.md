# Deliverable 3 — DSP Capability Inventory

## 1. Verified DSP architecture status

| Attribute | Verified finding | Evidence |
|---|---|---|
| DSP hardware on MCU | **None used.** On-chip N32G031 SPI1_I2S/I2C exist per manual but are not initialized; MMIO bases are GPIO/TIM3/6/8/UART1/2/ADC/DMA/RCC/PWR/IWDG/FLASH/AFIO/EXTI/REMAP only | `board_l7870.h:6-35`, `board.c:329-431`; `build-incident/manual.pdf`/`manual.txt`; `agent1-dsp-architecture.md §5.1,§7` |
| Audio samples / PCM buffers | **None.** `Core` inputs are ADC booleans and 8-bit readings; no audio sample array, ring buffer or DMA audio channel | `core.h:138-147`; ELF/binary symbol scan of `openfyt.bin` and `stock.bin` |
| DSP initialization / configuration | **None.** No DSP firmware blob, coefficient table, init table or clock config for audio | `agent1-dsp-architecture.md §1,§7`; `agent5-reverse-engineering.md §2.4` |
| Sample rate / bit depth / channel format | **Not present / unobservable in this repository.** Likely owned by stock UIS7870 Android + external codec/DSP, unverified | `docs/audio-checklist.md:67`; `docs/audio-board-validation.md:3` |
| Buffer sizes / processing blocks | **Not present / unobservable.** The only audio-named buffer is `AudioLog` 40-entry ms control-line change log (not PCM): `trace_at[40]`, `trace_sig[40]`, `trace_val[40]`, `AudioLog=288 B` | `core.h:194-211`, `audio.c:65-72,151-163`; `agent6-performance.md §3.4` |
| DSP latency / processing load | **Not measurable here.** Only control-to-GPIO latency is modeled: `AMP_DELAY=6500`, `T_AMP_FREE=4500`, `T_AMP_OFF=90`, `T_UNMUTE=900`, `T_MUTE_PIN=10055` ms | `audio.h:7`, `core_internal.h:19-37`, `agent6-performance.md §3` |
| MCU computational budget | 48 MHz Cortex-M0, no FPU/SIMD/DSP MAC; fresh HEAD `72bb4d6` `.text` 44,180 B / `.bss` 5,156 B; 3,928 B flash margin; ~3,016 B stack space (1,536 B floor); 3,992–6,062 instr/ms 1 kHz tick under CAN+F2 stress | fresh `/tmp/audio-audit-head` build; `memory.ld:6-7,40`; `agent6-performance.md §2` |

## 2. Complete DSP feature status matrix

Status legend: **Absent** = no implementation in source or built binaries; **Config-only** =
only a discrete GPIO/gain/mute control exists, no signal processing; **Vendor/external
unknown** = may exist in stock FYT Android/codec outside this repo (unverified);
**Rejected native** = quantitatively infeasible on this MCU.

| Feature | Status | What actually exists | Technical limitation | Realistic extension path |
|---|---|---|---|---|
| Graphic EQ | Absent | None | No PCM path, no coefficient store | Android/vendor DSP or external DSP (`AIP-041`) |
| Parametric EQ (bands, freq, gain, Q, filter order) | Absent | None | No biquad/IIR implementation; no sample stream | Android/vendor DSP or external DSP; requires `AIP-002` discovery first |
| High-pass / low-pass / band-pass filters | Absent | None | No filter state or coefficients | External DSP or stock Android EQ |
| Butterworth / Linkwitz-Riley / Bessel crossover | Absent | None | No multi-way channel split in MCU | Active crossover in external DSP or stock DSP (`AIP-040/041`) |
| FIR / IIR implementation | Absent / **Rejected native** | None | Stereo 64-tap FIR @48 kHz ≈ 6.14M MAC/s (>100 % of 48 MHz) and ≥1.5 KiB RAM; 5-band stereo biquad ≈ 19–38M cycles/s (40–80 % CPU) | External DSP hardware with known sample rate; F4 09 timeline is not a spectrum |
| Per-channel delay / time alignment / fractional delay | Absent | None | No per-channel buffers or delay lines | External DSP or stock Android (`AIP-041`) |
| Distance-based delay calculation | Absent | None | No speaker-distance or channel-layout data in repo | Requires vehicle acoustic profile (`AIP-042`, `COMP-005`) |
| Phase correction / polarity inversion | Absent | None | No phase rotation or per-channel inversion | External DSP; bench polarity check first (`AIP-005`) |
| Frequency response / automatic cabin correction | Absent | None | No measurement microphone input or FFT | External measurement rig + external DSP (`AIP-042`) |
| Loudness compensation | Absent | `G0..G3` 2-bit global gain + source/call/reverse gain overrides (`audio.c:20-27`, `core.c:2111-2114`) | 4 discrete states, direction/ΔdB unmeasured; no level-dependent contour | Stock Android or external DSP; optional per-source profiles in MCU (`AIP-035`) |
| Dynamic range compression / expander / noise gate | Absent | None | No envelope follower or gain-riding on audio samples | External DSP or stock Android (`AIP-041`) |
| Peak limiter / clipping prevention | Absent | Mute-before-gain/source blanking (`gain_mute_10ms`, `source_mute_10ms`, `core.c:1992-2001,622`) | Blanking is not limiting; no audio amplitude measurement | External DSP/limiter; bench clipping check (`AIP-005`, `AIP-021`) |
| Automatic gain control (AGC) | Absent | None | No level detector | Stock/vendor DSP |
| Bass enhancement / subwoofer integration / bass management | Absent | None | No low-frequency processing or LFE routing | External DSP; `POLICY_REV_MUTE` only silences tones/nav in reverse (`docs/protocol.md:140`) |
| Channel summing / stereo imaging / widening | Absent | None | No mixing engine | External DSP / stock Android |
| Surround / upmix / downmix | Absent | None | No multi-channel matrix | External DSP / stock Android |
| Per-source sound profiles | Config-only (gain only) | `source_gain[7][2]`, `call_gain`, `reverse_gain` (`core.h:46-61`, `audio.c:20-27`) | Only discrete 4-code gain, not EQ/processing | Extend to capability-scoped profiles (`AIP-035`, `FEAT-006`) |
| Independent front/rear & per-channel gain | Absent (global only) | `PF0`/`PF1` sets one 2-bit global gain | No per-channel GPIO/DAC | External I2C/UART amplifier or DSP (`AIP-039/040`) |
| Active crossover management / custom chains | Absent | None | No filter graph | External DSP (`AIP-040/041`) |
| Preset import/export | Config-only (settings) | 412 B `Settings` CRC log, `F4 02/08`, Android backup/restore (`MainActivity.java:935-1028`), stock import no audio options (`import.c:80-131`) | 2 KiB settings log; large IR/preset blobs infeasible (~90 erases/page/hour worst case) | Versioned Android-side profile envelope (`AIP-032`) |
| Real-time parameter adjustment | Config-only | `F1 00/01/04`, `F4 0B/0C`, `F2` 70 B / `F4 09` diagnostics | Control-plane parameters only, 300 B max payload | `F7` extension seam with <=290 B chunking (`AIP-032`, `FEAT-001`) |

## 3. Where the real DSP must be investigated

The gating open item `docs/audio-checklist.md:67` requires identifying the codec/DSP, owning
service, routing and supported controls before any EQ/crossover/timing/mic work. Required
evidence (`AIP-002`, `DSP-001`, `RE-008`, `AND-010`):

1. On a specific L7870 board: read radio/DSP silkscreen and IC markings; capture I2C/I2S/TDM
   lines between UIS7870 and the codec/DSP/amplifier; record `tda7708_7708L(0)` / `dsp41`
   context (`docs/single-unit-runbook.md:23`) — **these are unverified Android strings, not
   an amplifier or codec identity**.
2. On a stock-firmware device: `adb shell` inventory of `/vendor/lib*/hw/audio*`,
   `audio_policy_configuration.xml`, `dumpsys media.audio_flinger`, `dumpsys audio`,
   `lshal`, `ps -A | grep audio`, and vendor EQ/DSP service binaries.
3. Passive capture of stock FYT host-link audio commands across all 18 lifecycle scenarios.
4. Only after (1)-(3): define a vendor-DSP or external-DSP control surface. **No register
   address, command ID or coefficient format is guessed in this audit.**

## 4. Proposals mapped to this inventory

| Proposal | Purpose |
|---|---|
| `AIP-002` (`DSP-001`, `AMP-008`, `AQ-009`, `RE-008`, `AND-010`, `COMP-005`) | Codec/DSP/amp identity & vendor audio-stack discovery gate (P0, BLOCKED on hardware) |
| `AIP-005` (`DSP-002`, `AMP-006`, `AQ-001`, `RE-006`) | Calibrate 4-code PF0/PF1 gain direction, ΔdB, clipping, transients |
| `AIP-006` (`DSP-003`, `PERF-007`, `AQ-010`) | Characterize end-to-end control-to-sound path & acoustic baseline |
| `AIP-032`/`AIP-040`/`AIP-041`/`AIP-042` (`FEAT-001`, `013`, `016`-`020`) | Extension seams, external DSP control plane, Android/vendor DSP feature realization, measurement calibration |

**Explicitly rejected natively on the N32G031** (`agent8-advanced-features.md §5` R-01..R-05):
on-MCU FIR, on-MCU EQ/biquads, on-MCU spectrum analysis via F4 09, and large preset/IR blobs
in the settings log. Rationale: no PCM input, 3,928 B flash margin, ~3 KB static RAM
headroom, no FPU/DSP MAC.
