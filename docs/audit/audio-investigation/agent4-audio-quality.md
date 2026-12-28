# Agent 4 — Audio Quality & Acoustic Engineering Investigation (read-only)

**Scope:** `/Users/nicolaskheirallah/Documents/GitHub/OpenFYT-MCU` current working tree, read-only.
**Approval gate:** No production source, firmware, configuration, header, test or binary was modified by this agent. This note is the single permitted deliverable. Every proposal `AQ-001..AQ-012` is a proposal only, blocked behind explicit approval and its stated evidence/measurement gates.
**Evidence discipline:** This repository contains GPIO/serial control logic and an emulator of one stock image. It contains no audio samples, no codec/DSP driver, no acoustic measurement, and no electrical measurement. Passing a GPIO/wire comparison proves *pin and frame parity*, **not** sound quality. Nothing below claims a sound-quality improvement; acoustic claims require the baseline-first measurement plan in §5.

---

## 0. Executive summary

1. **No DSP or acoustic signal processing exists in this repository.** The N32G031 firmware exposes exactly two gain bits (`PF0`, `PF1`), two mute/enable lines (`PB6` sound enable, `PA13` secondary mute shared with SWDIO), one amplifier enable (`PB13`), one antenna supply (`PB7`), a 2 kHz buzzer (`PA12`) and IR output (`PA11`), plus source/call/reverse selection over the 115200 8N1 host link. There is no I2S/TDM/SPDIF path, no codec or DSP register access, no per-channel gain, no EQ, no filter/crossover/delay/phase/loudness/limiter/subwoofer/imaging/surround control.
2. **Every acoustic capability in the mission is therefore either configuration-only (gain codes and timing), absent from this repo, or present in stock FYT Android/DSP (unverified).** The physical unit reports `tda7708_7708L(0)` / `dsp41` (`docs/single-unit-runbook.md:23`) and stock "radio/DSP" was checked working at Stage 4 (`docs/single-unit-runbook.md:9`), but no source, HAL interface, control map or measurement for that DSP is in this repo.
3. **Gain direction, magnitude, dB step, analog-vs-digital gain stage and clipping headroom are explicitly unmeasured.** The repo states this in `docs/audio-checklist.md:65`, `docs/user-guide.md:208`, `android/src/org/openfyt/companion/AudioScreen.java:81` and `docs/audio-board-validation.md:19`. G0–G3 are labels for a 2-bit code, not verified volume steps.
4. **The presenter's strongest technical risks are electric/transient, not DSP:** gain-code transition skew on simultaneous `PF0/PF1` changes (especially `1↔2`), mute-before-amp-off ordering in fast shutdown paths, `PA13` debug-window pull bias, supply-dip latency, `PA13`/`PB13`/`PF0`/`PF1` input-mode release, alternator/ground-loop coupling, and shared `TIM6` buzzer/IR EMI. Each is classified by evidence tier in §3.
5. **Gate every acoustic claim on the §5 measurement plan**, which extends `docs/audio-board-validation.md` with THD+N, SNR, frequency response, channel separation, polarity/impulse capture and command-to-audio latency loopback, always against a stock baseline on the same fixture with level matching.

---

## 1. Acoustic capability inventory

Status legend:
- **Implemented (control only)** — the MCU drives a real electrical line that affects loudness/muting, but not an audio sample stream.
- **Configuration-only** — a persistent, writable parameter or profile selects among discrete GPIO/timing behaviours; no measured acoustic effect.
- **Absent from this repo** — no code, register, wire command or config field.
- **Stock FYT Android / DSP (unverified)** — may exist on the head unit's application processor / vendor DSP, but no evidence in this repo.

| Capability | Status | Exact code/config evidence | Technical limit |
|---|---|---|---|
| Common 4-step gain (`G0..G3`) | **Implemented (control only) + configuration-only** | `core.c:1199` (`0B 05 n`, `n<4`, ack `0B 06 n`); `core.c:2111-2114`; `core.h:116` (`Settings.gain`, offset 186); `board.c:81-90` (`gain_pins`); `board_l7870.h:34` (`PIN_GAIN0=0, PIN_GAIN1=1`); `OpenFytProtocol.java:396`; `AudioControl.java:81-83` | Two GPIO bits; direction/dB/analog-vs-digital unknown (`docs/audio-checklist.md:65`) |
| Per-source, call, reverse gain overrides | **Configuration-only** | `core.h:47-50` (`AudioOptions.source_gain[7][2]`, `call_gain`, `reverse_gain`); `audio.c:7-13,20-27`; `core.c:983-995` (`F4 12`); `docs/protocol.md:284-296`; `AudioData.java:52-75` | Selects the same 2-bit code (`audio_gain()` returns 0..3); 7 pairs max; first match wins; never measured for loudness order |
| Global sound enable / mute | **Implemented (control only) + configuration-only** | `core.c:2067-2068,2109-2110`; `core.h:151-152` (`Outputs.unmute`=PB6, `Outputs.mute`=PA13); `board.c:578-590`; `docs/protocol.md:190-191` | Hard gate only; PB6 high = sound enable, PA13 high = silence. No fade/ramp |
| Amplifier enable, warm-up and hold delays | **Implemented (control only) + configuration-only** | `audio.h:7` (`AMP_DELAY=6500`); `audio.c:28-56`; `core.c:1959-1972,2028-2043,2058,2102`; `core.h:23,30-32`; `docs/protocol.md:132,141-142` | Fixed 6.5 s default; `amp_on_ds`/`amp_off_ds` hold a mute, they do not ramp audio |
| Graphic EQ | **Absent from this repo; stock FYT Android/DSP (unverified)** | `AudioOptions` (`core.h:48-59`), `Policy` (`core.h:18-38`), `Outputs` (`core.h:150-162`) contain no EQ/band fields; `docs/audio-checklist.md:67` | No audio samples, no codec/DSP bus in `board.c` |
| Parametric EQ | **Absent; stock DSP (unverified)** | Same as above; `docs/single-unit-runbook.md:23` (`dsp41`, `tda7708_7708L(0)`) | Requires codec/DSP discovery (`AQ-009`, sibling `HW-06`) |
| High-pass / low-pass / band-pass filters | **Absent; stock DSP or active crossover (unverified)** | No frequency field in `core.h:18-59`; `docs/audio-checklist.md:67` | No controllable filter in MCU |
| Crossover | **Absent; external amp or stock DSP (unverified)** | `docs/audio-checklist.md:67`; `Outputs` has one `amp` pin (`core.h:151`) | No frequency, slope, or per-way outputs |
| Time alignment / channel delay | **Absent; stock DSP (unverified)** | No delay sample/ms field for audio channels in `core.h:18-59`; `AudioOptions` delays are mute/amp sequencing only | Cannot shift audio samples; ms timers gate GPIO |
| Phase / polarity inversion | **Absent; external wiring or stock DSP (unverified)** | No polarity field in `core.h:18-59,150-162`; `board.c:81-90` sets `PF0`/`PF1` logic levels only | Cannot invert channel polarity |
| Frequency response (measurement) | **Absent (neither control nor measurement)** | `F4 09` is a 40-entry **millisecond control-line timeline** (`core.h:194-211`, `audio.c:151-163`); `F4 0A` is 34 bytes of counters (`audio.c:164-179`); no audio ADC/DAC | Requires external analyzer/mic (`AQ-001`, `AQ-010`) |
| Loudness contour / dynamic loudness | **Absent; stock DSP (unverified)** | No loudness field or volume-dependent EQ; `audio_gain()` is a static code (`audio.c:20-27`) | Gain code is not an ISO loudness contour |
| Compressor / limiter | **Absent; stock DSP or external amp (unverified)** | No audio level detection; `power_mgr.c` ADC measures battery PA1, not program material | No protection against clipping from gain staging |
| Bass enhancement / psychoacoustic bass | **Absent; stock DSP (unverified)** | No such control or wire command | — |
| Subwoofer level / LFE / crossover management | **Absent; stock DSP or external amp (unverified)** | `docs/audio-checklist.md:67` | One common 2-bit gain bus only |
| Summing / multi-source mixing | **Absent; stock Android mixer (unverified)** | `c->source` one byte, `c->call` one bool (`core.h:258-259`); `source()` chooses one source (`core.c:615-627`) | No mixing matrix in MCU |
| Stereo imaging / balance / fader | **Absent; stock DSP or external amp (unverified)** | No per-channel field in `core.h:18-59,150-162`; `docs/audio-checklist.md:67` | — |
| Surround / upmix / downmix | **Absent; stock Android/DSP (unverified)** | No channel count or matrix; `F1 06` carries flags/speed/illum only (`core.c:831-837`) | — |
| Distortion / clipping / noise / SNR / headroom telemetry | **Absent (unmeasured)** | `AudioLog` records `supply_min`, `supply_amp`, `amp_starts/stops/blocked/crank_mutes/gain_changes`, `longest_mute` (`core.h:202-211`, `audio.c:103-116,164-179`); no audio amplitude measurement; `docs/audio-checklist.md:65` open | Requires external instruments (§5) |
| Android reverse ducking (gain reduction on reverse) | **Configuration-only (Android focus, not DSP)** | `android/src/org/openfyt/companion/ReverseDucking.java:37-66` requests `AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK` with `USAGE_ASSISTANCE_SONIFICATION`; `AudioData.java:220-223` (`canDuck`); never sets a stream volume; `docs/user-guide.md:187` | Depends on Android focus policy and player; 2 s `F2` polling can miss short reversals; foreground-only; live behaviour unverified (`docs/audio-checklist.md:63-64`) |
| Key/temperature beep (audible, not through speakers by design) | **Implemented (control only) + configuration-only** | `board.c:152-175,650-653` (`TIM6`, `PA12`, 2 kHz); `Policy.beep_ms_10` (offset 20), `AudioOptions.flags` bits 1/2; `core.c:271-295`; `docs/protocol.md:144` | A mute does not silence the buzzer (`01 00 53` does); possible EMI/coupling path to audio |

**Claims rule:** The only acoustic effect this MCU is proven to exert is discrete gain-code switching and hard mute/unmute/amp-enable gating. Any statement about "better", "cleaner", "punchier" or "more accurate" sound is unsupported by this repository until the §5 baseline is recorded and compared level-matched against stock.

---

## 2. Gain staging as actually implemented

### 2.1 Signal chain boundary
The N32G031 is a supervisor, not in the audio signal path. Its audio-facing outputs (`core.h:149-162`, `board_l7870.h:28-35`, `board.c:577-653`):

| Pin | `Outputs` field (`core.h` offset) | Function | Idle / released state |
|---|---|---|---|
| `PB6` | `unmute` (16) | Sound enable; `PIN_HIGH` = unmuted, `PIN_LOW` = muted | Driven low until host is up (`core.c:2067-2068`, `power_mgr.c:291`) |
| `PA13` | `mute` (48) | Secondary audio mute; `PIN_HIGH` = silent; shared with SWDIO | `PIN_RELEASED` (MODE_IN, AF0) for first `T_MUTE_PIN=10055` ms (`board.c:352-353,588-590`, `core.c:2106-2110`) |
| `PB13` | `amp` (44) | Amplifier enable; `PIN_HIGH` = on | `PIN_RELEASED` in sleep (`power_mgr.c:343`), `PIN_LOW` when off |
| `PB7` | `antenna` | Antenna supply | `PIN_RELEASED` in sleep (`power_mgr.c:343`) |
| `PF0`, `PF1` | `gain0` (32), `gain1` (36) | 2-bit gain code `G0..G3` | `PIN_RELEASED` in sleep (`power_mgr.c:342`) |
| `PA12`, `PA11` | `beep`, `infrared` | 2 kHz buzzer / NEC IR via `TIM6` | Released/stopped in sleep (`board.c:171-175,446,592-596`) |

### 2.2 G0..G3 encoding and atomic pair write
- Encoding: `core.c:2111-2114` sets `out->gain0 = (gain_now&1)?PIN_HIGH:PIN_LOW`, `out->gain1 = (gain_now&2)?PIN_HIGH:PIN_LOW`. Range 0..3 enforced by `settings_valid` (`core.c:67`), `0B 05` (`core.c:1199`, `p[1]<4`) and `OpenFytProtocol.cmdGain` (`OpenFytProtocol.java:396`). Ack is `0B 06 <gain>` (`core.c:1199`); `AudioControl.gain` expects that exact ack (`AudioControl.java:81-83`).
- Pair update: `gain_pins()` (`board.c:79-90`) computes `gain=(lo==HIGH?1:0)|(hi==HIGH?2:0)`, writes **one** `GPIOF->BSRR` (`gf[6]=gain|((gain^3u)<<16)`) then **one** `GPIOF->CRL` (`gf[0]=mode`) covering bits 0..1 together. There is no software intermediate code. `board_audio_test.py:75-99` verifies all 16 ordered transitions emit only `(mode,value)` pairs with mode 5 and never an intermediate value; it is a register-trace test, **not** a pin-skew measurement.
- **Critical transition `1↔2`**: G1 (`PF0=1,PF1=0`) and G2 (`PF0=0,PF1=1`) flip *both* bits. Any differential output-buffer delay, trace skew or load-dependent RC settling can briefly present G0 (`00`) or G3 (`11`) to the gain ladder. `docs/audio-board-validation.md:19` explicitly requires scope measurement of physical skew and output transients, "especially `1↔2`". Software atomicity cannot guarantee electrical simultaneity.

### 2.3 Gain selection precedence and overrides
`audio_gain()` (`audio.c:20-27`) resolves in strict priority order:
1. `audio_reverse(c) && o->reverse_gain` → `o->reverse_gain - 1` (`audio_reverse` = wire reverse OR `can_reverse` OR `veh_host_flags&VEH_REVERSE`, `audio.c:17-19`);
2. `c->call && o->call_gain` → `o->call_gain - 1`;
3. first `o->source_gain[i][1] != 0` whose `o->source_gain[i][0] == c->source` → value - 1 (up to 7 slots, `GAIN_SLOTS=7`, `core.h:47`);
4. otherwise `c->set.gain`.

Stored gain fields use `value + 1`, with `0` meaning unused (`core.h:46`, `docs/protocol.md:286-288`). `audio_options_valid()` (`audio.c:7-13`) enforces `source_gain[i][1] <= 4` and byte limits `{4,4,50,100,100,150,150,50,15,0}` on offsets 14..23 of `AudioOptions`; `AudioData.check` (`AudioData.java:43-50`) uses `{4,4,50,100,100,150,150,50,7,0}` with `FLAGS &= 7` on read (`AudioData.java:39`), consistent with firmware masking out `AUDIO_BEEP_IS_OFF` (bit 3) before saving (`core.c:990`). Source codes are the **reported** codes in `src_map` (`core.c:653-661`, `specifications/head-unit.md:159-177`), not media-app names. `F4 0C` writes the whole 24-byte block (`core.c:983-995`); `F4 0B` reads it (`core.c:981-982`); `F2` byte 56 reports `set.gain`, byte 68 reports `gain_now` (`core.c:875,882`, `audio.c:145,169`, `docs/protocol.md:189,199`).

### 2.4 Analog-vs-digital gain uncertainty and headroom
- `PF0`/`PF1` are plain GPIO bits. `board.c`, `core.c` and `audio.c` contain **no** I2C/SPI/I2S writes to a codec or DSP and no audio-level feedback. `specifications/head-unit.md:22` calls them only "Gain bits" with no electrical meaning; `specifications/head-unit.md:5` states physical meaning, voltages, loads and polarity are unknown.
- Therefore it is unknown whether G0..G3 select an analog input attenuator/gain ladder (before the amplifier), a digital attenuation code inside the SoC/DSP, or a hybrid; whether higher code means louder or quieter; whether the step is linear in dB; and whether any code introduces clipping or noise. `docs/audio-checklist.md:65` ("Measure gain direction, output voltage, clipping, noise and transitions with an appropriate load. Until then retain G0–G3 labels. No automatic increase in volume is implied by a code."), `docs/user-guide.md:208` and `AudioScreen.java:81` are explicit.
- There is no limiter/compressor anywhere in the MCU to catch a gain increase into clipping. `AudioData.profileOptions("External amplifier")` (`AudioData.java:78-85`) sets `gain_mute=5` (50 ms) and `amp_rest=20` (2 s) as **unmeasured starting points**; `AudioData.profilePolicy()` (`AudioData.java:88-99`) sets `amp_on_ds=5` (0.5 s), `amp_off_ds=1` (0.1 s) and `POLICY_AMP_ALWAYS_ON`, and `AudioScreen.java:71` states these have not been measured on a vehicle.

### 2.5 `gain_mute` / `source_mute`, PB6 vs PA13
- `gain_step()` (`core.c:1992-2001`): with `gain_mute_10ms = w` (0..50, i.e. 0..500 ms; `core.h:51`), if `want != gain_now` and `power == PWR_RUN` and PB6 is currently unmuted (`out.unmute==PIN_HIGH`), it starts `gain_from = now + w*10` before changing `gain_now`; once that expires it applies `gain_now = want` and starts `gain_until = now + w*10`. If PB6 is already muted or `w==0`, the gain changes immediately. Both states set `MORE_GAIN` (`core.c:2050`) → `mute_reason` bit 7 (`core.c:2065`) → `out.unmute=PIN_LOW` (PB6 only).
- `source_mute_10ms` (`core.h:52`, 0..100 = 0..1000 ms): `source()` sets `source_until = now + source_mute*10` only when `code != c->source` and the command is not ignored by reverse (`core.c:615-623`); `outputs()` reads it at `core.c:2048,2051,2065`. `MORE_SOURCE` is reported in `mute_more` bit 1 (`core.c:2051`, `core.h:216`, `docs/protocol.md:200`).
- **PB6-only blanking**: neither `gain_mute` nor `source_mute` asserts `PA13` (`out.mute`), which is driven solely by `c->silent` (`core.c:2109-2110`). If the downstream hardware requires the secondary mute `PA13` to hide a gain-step DC transient, the current design does not provide it for these two options. Conversely `silence()`/`quiet_for()` (`core.c:189-202`) drive `PA13` high via `c->silent` without necessarily pulling PB6 low; `audio.c:110` counts either condition as muted. This split is intentional (stock parity) but must be measured on the board (`docs/audio-board-validation.md:22`).
- Idle-source special case: `01 00 10` → `00` calls `quiet_for(QUIET_SOURCE, T_RADIO_MUTE=1910)` (`core.c:621`, `core_internal.h:30`), and leaving idle for any source except `07` adds `T_RADIO_NEXT=910` ms of `PA13` silence (`core.c:612`, `core_internal.h:32`).

---

## 3. Symptom → technical cause classification

Evidence tiers: **(1) source-code evidence**, **(2) configuration evidence**, **(3) hardware-level evidence/hypothesis**, **(4) measurement evidence** (what has actually been measured in this repo), **(5) unverified hypothesis**. Every cause is tagged with its tier and exact `file:line`.

### 3.1 Static noise (hiss / buzz / hum)
| Tier | Cause and evidence |
|---|---|
| (1) | `apply()` rewrites TIM3/TIM8 PWM duty registers every millisecond (`board.c:613-621`) and `wave_handler` toggles `PA11`/`PA12` on `TIM6` (`board.c:152-175,650-653`). Shared VDD/VSS/ground coupling into analog audio is plausible but unproven. The 2 kHz buzzer is **not** muted by PB6/PA13 (`docs/protocol.md:144`, `AudioData.java:135`) and can sound during apparent silence. |
| (2) | `POLICY_AMP_ALWAYS_ON` (`core.h:30,185`, `core.c:2028-2029`) keeps `PB13` energized; `amp_on_ds=0` stock (`core.c:2058`) unmutes without amplifier settle delay; `gain_mute_10ms=0` default (`core.h:51`) leaves gain transitions unblanked. |
| (3) | Ground loop between head-unit audio ground, external amplifier chassis/remote, antenna supply (`PB7`) and bench USB-UART earth; released pins in input mode can float/back-power (`power_mgr.c:342-343`, `board.c:81-90`, `docs/audio-board-validation.md:18`, `docs/audio-checklist.md:47`). PA13 retains a configured internal pull-up (`board.c:346-353` `pupd A=0x64140000` → PA13 PUPDR=1; `pin()` at `board.c:68-74` changes MODER only, never PUPDR). |
| (4) | **No noise-floor, SNR, THD+N or spectrum measurement exists.** `audio.c` only logs digital edges and battery ADC minima; `docs/audio-checklist.md:65` is unchecked. |
| (5) | Ambient RF/EMI pickup, poor cable shielding, amplifier input-stage self-noise, DSP noise floor (`dsp41`/`tda7708`, `docs/single-unit-runbook.md:23`), PA13 pull interacting with an attached SWD probe (`docs/audio-board-validation.md:11,17`). |

### 3.2 Alternator whine (engine-RPM pitched)
| Tier | Cause and evidence |
|---|---|
| (1) | `power_supply()` (`power_mgr.c:240-272`) samples PA1 through a 10-channel 1 kHz DMA scan (`board.c:380-398,537-558`) and EMA-filters it (`power_mgr.c:148-177`). This detects DC-ish sags, **not audio-band ripple**; `power_dipped()` needs `v<=low_off` and `age(low_since)>=T_GLITCH=5` ms (`power_mgr.c:273`, `core.c:2098`). `POLICY_CRANK_MUTE` (`core.h:30,185`, `power_mgr.c:250-252`, `core.c:2023,2056`) mutes only when raw `v<=low_off`, held `T_CRANK_HOLD=300` ms (`core_internal.h:33`) after recovery. No alternator-rate notch/filter exists. |
| (2) | `Policy.low_off/low_on/crank_ds` (`core.h:19-21`) and `PowerPolicy.low_debounce_ds/adc_filter_shift` (`core.h:103-105`) change dip detection, not ripple rejection. |
| (3) | Single-point ground violation, B+ ripple coupling through amp remote/supply or unbalanced RCA/speaker lines; bench supply ripple rejection of the amp unknown. |
| (4) | No ripple-injection or RPM-correlated audio spectrum measurement in repo; `docs/power-bench-validation.md` covers DC thresholds, not PSRR. |
| (5) | Input leakage of alternator ripple into the codec's analog supply or the amplifier's power stage; magnitude cannot be inferred from PA1 ADC counts (divider ratio and `t_STAB` unmeasured, `docs/power-bench-validation.md`). |

### 3.3 Ground loops
| Tier | Cause and evidence |
|---|---|
| (1) | `fall_asleep()` releases `gain0`, `gain1`, `antenna`, `amp` to `PIN_RELEASED` (MODE_IN) (`power_mgr.c:341-344`); `gain_pins()` releases `PF0/PF1` (`board.c:81-90`); `pin()` sets MODE_IN without clearing PUPDR (`board.c:68-74`). `GPIOA` PUPDR is configured once in `pins_setup()` (`board.c:346-353`) and never refreshed by `pin()`. |
| (2) | `POLICY_AMP_ALWAYS_ON` keeps amp remote energized while the host sleeps, creating a second chassis/reference path across ignition cycles. |
| (3) | Multi-point chassis grounds through head unit, amplifier, CAN-box (`USART2`) and bench USB-UART; `docs/audio-board-validation.md:11-13,18` requires isolated fixture, probe-point identification and flagging floating/back-powered lines. |
| (4) | **Unmeasured.** `docs/audio-board-validation.md:18` explicitly lists released-pin voltages (PB13, PB7, PF0/1) and sleep current as open checks; finding 31 in `docs/audio-checklist.md:47` is unchecked. |
| (5) | Ground-lift improvement magnitude, back-power current through released pins, board-revision-specific ground topology. |

### 3.4 Pops / clicks
| Tier | Cause and evidence |
|---|---|
| (1) | **Sequencing:** `apply()` map order is `PB6` (index 4) → `PB13` (index 8) → `gain_pins` → `PA13` (`board.c:578-590`), so PB6 is written before PB13 within one tick, but with no intentional delay. `outputs()` applies `amp_on_ds` as a mute bit while warming (`core.c:2058`, `reason|=16`) and `amp_off_ds` / `mute_lead_ds` / `T_AMP_OFF=90` as `amp_off_until` (`core.c:1968-1972,2035-2042`) **only while `power==PWR_RUN`**. `ask_suspend()` unmutes off (`out.unmute=PIN_LOW; silence(QUIET_POWER)`) and calls `amp_drive(false,AMP_POWER)` directly with **no** `amp_hold()` (`power_mgr.c:417-427`); `rest()` sets PB6 low and amp off in the same call (`power_mgr.c:282-294`, ordering only via `apply()`). In normal ignition loss `outputs()` normally drops the amp earlier via `amp_hold`, but these direct paths bypass the configured delay if reached before `amp_off_until` expires. `handover()` sequences PB6 low → PA13 high → `stop_wave()` → PB13 low → host rails (`board.c:317-325`) — correct mute-before-amp-off order. `gain_pins()` prevents software intermediate code (`board.c:79-90`), not electrical skew on `1↔2`. `cut_beep()` stops a buzzer half-cycle abruptly (`board.c:171-178`). |
| (2) | `Policy.amp_on_ds` (offset 17, 0..50 ×100 ms), `amp_off_ds` (18, 0..50 ×100 ms), `mute_lead_ds` (6, 0..50 ×100 ms), `unmute_lag_ds` (7, 0..50 ×100 ms); `AudioOptions.gain_mute_10ms` (16, 0..50 ×10 ms), `source_mute_10ms` (17, 0..100 ×10 ms), `amp_start_ds` (19), `amp_warm_ds` (20), `amp_rest_ds` (18). All default to `0` (stock). `AudioData.warnings()` warns at `amp_on_ds<3` ds, `amp_start_ds<30` ds, `source_mute>50` (`AudioData.java:138,141-143`). |
| (3) | Amplifier relay/DC-offset turn-on transient, capacitive coupling of PB13 step into amp input, capacitive loading on PF0/PF1, board ground bounce. |
| (4) | Digital-only: `audio_compare_test.py:22-29` rejects extra 1/10/700 ms PB13 pulses and reordered PB6/PB13 edges; `compare.py:440-513` checks edge sequence/timing; `scenarios/audio.txt:15-19` checks `mute_mask 16` (amp warming) with 403 ms between amp on (10602) and sound on (11005) for `amp_on_ds=4` ds. **No analog transient capture exists**; `docs/audio-board-validation.md:21-22` lists it as open. |
| (5) | That any configured delay fully hides the amplifier's physical turn-on/off transient; that `gain_mute_10ms` hides `1↔2` skew; that `F4 09` ms timeline reflects sub-ms transients (it cannot). |

### 3.5 Dropouts (brief silence)
| Tier | Cause and evidence |
|---|---|
| (1) | Immediate `silence(QUIET_POWER)` on `power_dipped()` or raw ACC loss (`core.c:2098`, `power_mgr.c:273`), healing `T_SOUND_BACK - acc_back_ms` = 3900 ms for short dips (`core.c:2100`, `core_internal.h:22`). `c->low` after `low_ms` (`T_LOW=500` / `crank_max_ds*100`, `power_mgr.c:148-150,257-265`), recovery after `ok_ms` (`T_OK=1200` / `crank_recover_ds*100`) and `T_LOW_LEAST=1110` (`power_mgr.c:267-269`, `core_internal.h:35-36`). `quiet_for()` overlapping short mutes keeps the **latest** release deadline (`core.c:194-202`). Timed mutes: `01 AA 71` → `T_TEMP_MUTE=2900` ms PB6 + `T_TEMP_SOUND=2050` ms extra PA13 (`core.c:601-605`, `core_internal.h:29`); `76 n` → `10+(n-1)*100` ms (`core.c:1231-1236`); reverse → `T_SOUND_REVERSE=900` ms (`core.c:2250`); idle source → 1910/910 ms (`core.c:612,621`). Host life: `T_ALIVE=7100` ms → `ask_reboot()` (`power_mgr.c:444`), host restart cut `T_SUPPLY_CUT=5000` ms (`power_mgr.c:464`), `T_FRAME=100` ms partial-frame recovery (`core.c:2328-2333`), heartbeat `06 20 n` (`core.c:1192`). |
| (2) | `Policy.low_off/low_on/crank_ds`, `flags` bit 1 `POLICY_CRANK_MUTE` (`core.h:19-21,30`), `PowerPolicy.crank_max_ds/crank_recover_ds/low_debounce_ds/adc_filter_shift` (`core.h:99-105`), `unmute_lag_ds`, `source_mute_10ms`, `temp_mute_ds`. |
| (3) | Battery voltage sag during cranking or amplifier current peaks; PA1 divider drift / ADC conversion stall (`adc_fault` after 50 zero samples, `power_mgr.c:246-247`, but a frozen non-zero ADC is not detected — prior finding IMP-04). |
| (4) | `F4 09` 40-entry ms trace and `F4 0A` counters (`audio.c:151-179`, `AudioData.java:154-215`) can attribute a dropout to a firmware mute cause (`mute_reason`, `quiet_why`, `supply_min`, `supply_amp`, `longest_mute`, `crank_mutes`); they cannot capture sub-ms audio amplitude. `scenarios/audio.txt:37-43` and `tests/compare.py:267` exercise the 530 ms dip. |
| (5) | Android media-pipeline stall, DSP dropout, Bluetooth call handover, player focus interruption — no evidence in this repo. |

### 3.6 Distortion / clipping
| Tier | Cause and evidence |
|---|---|
| (1) | `gain_step()` changes PF0/PF1 immediately when `gain_mute_10ms==0` (`core.c:1996`, `board.c:81-90`) → abrupt level/DC step to the downstream amp. No software gain ramp, limiter or clip detection. |
| (2) | G0–G3 direction, ΔdB and clip threshold unknown (`docs/audio-checklist.md:65`, `docs/user-guide.md:208`); per-source/call/reverse overrides (`audio.c:20-27`) and installation profiles (`AudioData.java:78-99`) can apply an unmeasured gain step to a hot source. |
| (3) | Amplifier input overdrive, speaker impedance mismatch, external DSP clipping, DC offset from amplifier turn-on. |
| (4) | **None** — THD+N, clip point and headroom are unmeasured; `docs/audio-checklist.md:65` open. |
| (5) | Which gain code is loudest, whether any code is digital (cannot clip upstream) vs analog (can clip), and whether OEM DSP already applies limiting. |

### 3.7 Uneven channel levels
| Tier | Cause and evidence |
|---|---|
| (1) | `PF0`/`PF1` is a **single common 2-bit gain bus** (`core.c:2111-2114`, `board.c:81-90`); `Outputs` (`core.h:150-162`) has no per-channel gain, balance or fader. Firmware cannot create or correct channel imbalance. |
| (2) | No balance/fader field in `AudioOptions` (`core.h:48-59`) or `Policy` (`core.h:18-38`); `docs/audio-checklist.md:67` requires codec/DSP identification before such controls. |
| (3) | Speaker wiring/ impedance, amplifier channel gain trim, external crossover, or stock DSP balance setting (`dsp41`, `docs/single-unit-runbook.md:23`) — unverified. |
| (4) | No per-channel electrical or acoustic level measurement in repo. |
| (5) | Stock Android/DSP per-channel calibration differences between vehicles/variants. |

### 3.8 Bass cancellation
| Tier | Cause and evidence |
|---|---|
| (1) | No delay, phase, polarity, subwoofer or bass-management output in MCU (`core.h:18-59,150-162`). |
| (2) | No configuration field for phase, distance or crossover. |
| (3) | Acoustic comb filtering between drivers/cabin reflections, reversed speaker polarity, subwoofer out-of-phase with front speakers, external active crossover misalignment. |
| (4) | No swept-sine or impulse measurement in repo. |
| (5) | Stock DSP time-alignment state on the specific unit (unverified, `docs/audio-checklist.md:67`). |

### 3.9 Incorrect crossover
| Tier | Cause and evidence |
|---|---|
| (1) | No frequency-domain control of any kind in `core.c`, `audio.c`, `board.c`; `PB13` is a single enable, `PB7` an antenna supply. |
| (2) | `docs/audio-checklist.md:67` explicitly defers crossovers until codec/DSP/routing identification. |
| (3) | External amplifier active crossover/dip-switch or speaker wiring; stock DSP crossover (unverified). |
| (4) | No per-driver frequency-response sweep in repo. |
| (5) | Crossover frequency/slope actually deployed on the unit's `dsp41` chain. |

### 3.10 Audio cutting out after extended operation
| Tier | Cause and evidence |
|---|---|
| (1) | `low_batt_latched` (`power_mgr.c:179-182,186-188,271`), repeated-crank guard `crank_weak()` (`power_mgr.c:190-220`), ADC fault (`power_mgr.c:246-247`), 3-sample sleep low (`power_mgr.c:226-237`), wake-loop cooldown `parked_wake_allowed()` and `host_wakes>10` cut (`power_mgr.c:360-396`), `T_DEEP=120000` ms stock sleep limit → `power_off()` + `EVT_DEEP` (`power_mgr.c:314-330,336,502-504`), heartbeat/`T_ALIVE` reboot (`power_mgr.c:444-452,463-465`), **trial-mode handover** after `TRIAL_MS=300000` ms ignition-on time (2 min on retry: `TRIAL_MARKS=20`, `TRIAL_RETRY_MARKS=8`, `trial.h:12-20`, `board.c:828-842`, `docs/comparison.md:187`) — an **unconfirmed new image hands over to the bootloader and cuts audio after 5 minutes (2 min on retry)**. `handover()` mutes PB6/PA13 and drops PB13 before jumping (`board.c:317-325`). |
| (2) | `PowerPolicy` (`core.h:96-108`, `F6 02`) `max_park_h`, `sleep_mode`, `wake_limit_cnt/window/cooldown`, `crank_max_retries`; `F1 02` SoC temperature feed / `fan_failsafe_s` / `overtemp_c` (affects fan and warning beep, not audio mute directly). |
| (3) | External amplifier thermal or overcurrent shutdown, battery aging/voltage sag under load, connector oxidation, host SoC thermal throttling. |
| (4) | `F3` 24-entry event log (`core.h:178-184,334`, `core.c:79-96,885-899`), `F4 09/0A` audio timeline and counters, `F6 0B/0C` power history (`power_mgr.c:674-750`) can identify *which* firmware latch fired; no long-duration audio/supply/temperature soak log exists. |
| (5) | Thermal drift of PA13 pull or amplifier bias; Android process death leaving `c->ready==false` indefinitely while ACC is on (prior finding F-28 / IMP-03, `core.c:472-518,1226,1999`). |

### 3.11 Unexpected mute
**(1) Source-code evidence — complete mute map.** PB6 (`out.unmute`) is low when `mute_reason != 0` (`core.c:2067-2068`, `docs/protocol.md:190`): bit 0 `c->muted || c->user_muted`, bit 1 `temp_mute_until` (`01 AA 71`), bit 2 `crank_held`, bit 3 `rev_mute || rev_lag`, bit 4 `amp_on_ds` warming, bit 5 `amp_off_until`, bit 6 `!on || !alive`, bit 7 `lagging || gain_mute || source_mute` (`core.c:2054-2066`; `MORE_*` in `core.h:216`, `core.c:2049-2053`). `lagging` uses `unmute_lag_ds*100` or `T_UNMUTE=900` ms (`core.c:2061-2064`). PA13 (`out.mute`) is high whenever `c->silent && !out->sleep` (`core.c:2109-2110`), set by: `silence()` on power/ACC loss (`core.c:2098`), `sound()`/`quiet_for()` (`core.c:189-203`), `A2` host silence and `A1` end (`core.c:645-647`), `01 00 05/06` user mute (`core.c:671-675`), `F1 05` explicit user mute (`core.c:825-830`), `76 n`/`30` timed pulse (`core.c:1231-1236`), `01 AA 71` (`core.c:601-605`), `7E` final 4 s `acc_hold_mute` (`core.c:2317`, `core.c:2098`), idle source `QUIET_SOURCE` (`core.c:621`), reverse `T_SOUND_REVERSE` (`core.c:2250`), dip recovery `QUIET_DIP` (`core.c:2100`), startup `T_MUTE_PIN=10055` (`core.c:2106-2108`), `rest()`/`ask_suspend()` (`power_mgr.c:291,423`). `audio_quiet_cause()` (`audio.c:58-62`) reports `QUIET_DEBUG` when PA13 is released, otherwise `QUIET_HOST` or `quiet_why` (`core.h:213`, `docs/protocol.md:197`).

| Tier | Cause and evidence |
|---|---|
| (2) | `Policy.flags` bit 5 `POLICY_REV_MUTE` silences parking tones and navigation through speakers (`core.h:30,185`, `core.c:2044`, `AudioData.java:134-135`); `AudioOptions.reverse_lag_ds` requires it (`core.c:2046`, `AudioData.java:136-137`); `POLICY_AMP_ALWAYS_ON` (bit 4) changes amp availability; all mute delays listed in §4. |
| (3) | PA13 is `PIN_RELEASED` (SWD/AF0 with internal pull-up) for the first 10.055 s (`board.c:352-353,588-590`, `core.c:2106`, `core_internal.h:21`), so its level depends on the board pull and on whether a debug probe is attached (`docs/audio-board-validation.md:11,17`, `AudioData.java:242`); SWD handover at `board.c:303-306` restores PA13/PA14 to AF0. |
| (4) | `F2` bytes 57/58/59/66/69 (`docs/protocol.md:190-200`), `audio_diag()` (`audio.c:132-150`), `F4 09` timeline (`audio.c:151-163`), `AudioData.why()` (`AudioData.java:225-248`), `scenarios/audio.txt`. Known telemetry defect: `audio_amp_state()` omits `outputs()` gates (`audio.c:39-56` vs `core.c:2031`) — prior finding D-07 / SM-08 / IMP-16. |
| (5) | Host-sent `01 00 A2`/`01 00 05` from a stale Android process or another serial client; PA13 floating low/high during the debug window. |

### 3.12 Source-dependent differences
| Tier | Cause and evidence |
|---|---|
| (1) | `src_map` maps `01 00 10..2C` to reported source codes (`core.c:653-661`); `source()` returns immediately if `c->reverse` or same source without call (`core.c:616`), issues `idle_reply` twice for source 0 (`core.c:617`), sends `01 A1 02 5A` 112 ms after leaving idle for a non-`07` source (`core.c:620,2069`, `T_RADIO=112`, `core_internal.h:30`), ignores source and call commands during reverse (`core.c:616,678`), and ends a call on source selection (`core.c:626`). `call_ended()` restores the previous source (`core.c:629-634`). `audio_gain()` resolves `reverse_gain` > `call_gain` > `source_gain` > common gain (`audio.c:20-27`). |
| (2) | `AudioOptions.source_gain[7][2]`, `call_gain`, `reverse_gain`, `source_mute_10ms`, `reverse_lag_ds`; `Policy.flags` bit 5 `rev_mute`; Android `ReverseDucking` switch (`ReverseDucking.java:24-31`, 3.5 s staleness expire, foreground-only); `AudioData.canDuck()` requires fresh `extendedAudio`, `acc`, `reverse`, `call==0`, `unmuted`, `!secondMute`, `(audioFlags&7)==0`, `muteReason==0` (`AudioData.java:220-223`). |
| (3) | Different sources have different upstream analog/digital gain and noise floors in the SoC/DSP; amplifier input sensitivity differs per path. |
| (4) | `audio_compare_test.py` / `compare.py` cover command order and pin timing for source sweeps (`tests/compare.py:273-275`); `F2` byte 60 `source`, 61 `call`, 68 `gain_now` allow correlating gain code with reported source. No per-source audio level/noise measurement exists. |
| (5) | Whether Android's `AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK` actually lowers music during reverse/calls for a given player, and whether `dsp41` applies per-source EQ/gain; `docs/audio-checklist.md:63-64` open. |

---

## 4. Timing constants relevant to audible transients

Units: `ds` = 0.1 s, `10ms` = 10 ms, `ms` = 1 ms. All constants below are from current tree; "observed" means measured from the stock `2026.07.21` image **in the emulator**, not on a board (`core_internal.h:17-18`, `docs/comparison.md:20`).

| Constant / field | Value, range, unit | Source anchor | Role and acoustic relevance |
|---|---|---|---|
| `AMP_DELAY` | `6500` ms fixed | `audio.h:7`, `audio.c:28-32` | Default PB13 rise after state request; hides host boot and PA13 debug handover. `compare.py:498` requires stock 6000–7000 ms and ours 6500±60 ms, within 500 ms of stock |
| `T_AMP_FREE` | `4500` ms (observed) | `core_internal.h:22`, `core.c:263` | With all-zero audio options, a new `01 00 57` at/after 4.5 s may start the amp early (stock exception); explicit non-zero `amp_start_ds` disables it |
| `amp_start_ds`, `amp_warm_ds` | `0..150` ds (0 = 6.5 s / inherit), `AudioOptions` offsets 19, 20 | `core.h:54-55`, `audio.c:28-32`, `docs/protocol.md:292-293` | Cold/warm amp start delay after full-state request; `audio_amp_delay()` scales ×100 ms |
| `amp_rest_ds` | `0..100` ds, `AudioOptions` offset 18 | `core.h:53`, `audio.c:33-38`, `core.c:2007,2031` | Minimum amp-off time after last PB13 fall (`c->amp_off_at`); protects amp from fast cycling |
| `T_MUTE_PIN` / `PROBE_MS` | `10055` ms / `10000` ms | `core_internal.h:21`, `core.c:2106`, `board.c:30,352-353` | PA13 taken from SWD debug to mute output at 10.055 s; unknown board pull before then drives mute state |
| `T_UNMUTE` / `unmute_lag_ds` | `900` ms (observed) / `0..50` ds, `Policy` offset 7 | `core_internal.h:29`, `core.c:572,594,2061-2064`, `docs/protocol.md:133` | PB6 unmute lag; configured value also applies at `AA 56` and Android startup (`docs/audio-checklist.md:17,22,35`) |
| `mute_lead_ds` | `0..50` ds, `Policy` offset 6 | `core.h:23`, `core.c:1968-1972,2035-2042`, `docs/protocol.md:132` | Keeps PB13 high after mute on ignition/low/soft/reboot so amp can discharge before power cut; `amp_hold()` takes max with `amp_off_ds` and `T_AMP_OFF` |
| `amp_on_ds` | `0..50` ds, `Policy` offset 17 | `core.h:31`, `core.c:2058`, `docs/protocol.md:141` | `reason|=16` holds PB6 low for this long after PB13 rises (pop-free turn-on). Warning if <0.3 s (`AudioData.java:138`) |
| `amp_off_ds` | `0..50` ds, `Policy` offset 18 | `core.h:32`, `core.c:2035,2041`, `docs/protocol.md:142` | Holds PB13 high after PB6 mute; also extends shutdown hold via `amp_hold()` |
| `T_AMP_OFF` | `90` ms (observed) | `core_internal.h:22`, `core.c:2035` | Minimum amp-off hold on power loss (`lost=true`) when both `amp_off_ds` and `mute_lead_ds` are zero |
| `T_SHUTDOWN` | `1000` ms (observed) | `core_internal.h:29`, `power_mgr.c:445` | Hold before host power cut on `ask_reboot()` through `amp_hold()` |
| `T_TEMP_MUTE` / `T_TEMP_SOUND` | `2900` / `2050` ms (observed), `temp_mute_ds` 0..100 ds | `core_internal.h:29`, `core.c:601-605`, `docs/protocol.md:143` | `AA 71`: PB6 muted by `temp_mute_until`; PA13 (`c->silent`) stays high an additional 2050 ms (`quiet_for()` latest-deadline rule, `core.c:194-202`). `docs/audio-checklist.md:14,22` |
| `T_RADIO_MUTE` / `T_RADIO_NEXT` | `1910` / `910` ms (observed) | `core_internal.h:30,32`, `core.c:612,621` | Idle-source PA13 silence and tail after leaving idle (except source `07`) |
| `T_SOUND` / `T_SOUND_BACK` / `T_SOUND_REVERSE` | `3000` / `3900` / `900` ms (observed) | `core_internal.h:22`, `core.c:553,2100,2250` | Startup silence, recovery after short dip (`3900 - acc_back_ms`), reverse silence |
| `T_GLITCH` / `T_LOW` / `T_OK` / `T_LOW_LEAST` | `5` / `500` / `1200` / `1110` ms (observed) | `core_internal.h:32,35`, `power_mgr.c:148-150,257-269,273` | Immediate dip mute after 5 ms below `low_off`; 500 ms to declare `c->low`; 1200 ms recovery plus 1110 ms minimum low time; `docs/audio-checklist.md:10,11` dip sweep 499–610 ms |
| `T_CRANK_HOLD` | `300` ms | `core_internal.h:33`, `power_mgr.c:250-252`, `core.c:2023,2056` | `POLICY_CRANK_MUTE` hold after supply rises above `low_off` |
| `T_IDLE_FIRST` / `T_IDLE_NEXT` / `T_IDLE_HOLD` | `1314` / `1000` / `2000` ms (observed) | `core_internal.h:31`, `core.c:245-252,550,2071-2073` | Idle-source notices and shutdown extension |
| `T_BEEP` / `T_BEEP_AGAIN` / `beep_ms_10` | `60` / `100` ms / `0..50` ×10 ms | `core_internal.h:29,32`, `core.c:271-295,641-644`, `docs/protocol.md:144` | 2 kHz buzzer on `PA12`, `TIM6`; not muted by PB6/PA13; retrigger inside 100 ms ignored |
| `MAX_BEEP_WAIT_MS` | `500` ms | `board.c:32,849-861`, `docs/audio-board-validation.md:24` | Ordinary settings save waits ≤500 ms for a quiet buzzer (IR completes first), then truncates tone; prevents page-erase stretching a 250 µs buzzer half-cycle |
| `T_MUTE_PIN` vs `gain_pins()` | 1 `BSRR` + 1 `CRL` write | `board.c:79-90` | Sub-tick atomic pair update; physical skew unmeasured |

**Test verification anchors (digital only):**
- `target/n32g031/tests/audio_compare_test.py:12-20` — rejects a 60 s or 5.5 s amp rise, missing request, missing edge; requires ours 6500±60 ms and within 500 ms of stock `(6000..7000)`; run result on current tree: `3 tests OK`.
- `audio_compare_test.py:22-29` — injects 1, 10, 700 ms PB13 pulses and reordered PB6/PB13 edges; all must fail `audio_differences()`.
- `audio_compare_test.py:31-38` — reordered/duplicated mute replies and duplicate comparison keys.
- `compare.py:440-513` — `audio_differences()` checks audio frame sequence, edge sequence, rise timing, per-edge timing tolerance `max(100, x*0.01)` ms and pulse-width tolerance `max(60 if A13 else 15, dx*0.03)` ms.
- `target/n32g031/scenarios/audio.txt:1-43` — PA13 debug handover (10000/10200), `amp_on_ds=4` ds (`10602` amp on, `mute_mask 16`, `11005` sound on), `amp_off_ds=3` ds (`13131` mute, `13410` amp off, `mute_mask 64`), reverse lag + `POLICY_REV_MUTE`, gain commands, beep and supply dip.
- `tests/board_audio_test.py:37-145` — SWD handover pin levels, all 16 gain transitions as single port writes, PA11/PA12 IR vs buzzer priority, flash-save alignment. `boards` + emulator cannot determine load, polarity, audibility or current draw (`docs/audio-board-validation.md:3`).

---

## 5. Concrete measurement plan (baseline before any DSP/quality claim)

This extends `docs/audio-board-validation.md` (which already defines reset/startup, sleep/wake, gain, updater, amplifier sequence, gain/source mutes, shared timer and flash interference electrical checks) and closes the open items in `docs/audio-checklist.md:47,63-67`.

### 5.1 Provenance and safety prerequisites
Follow `docs/single-unit-runbook.md` (authorization, backup, board identification, recovery) and `docs/audio-board-validation.md:11-13` before any firmware change. Use an isolated bench fixture with appropriate loads and a current-limited supply; **never test in a moving vehicle; never drive an unknown or shared pin; keep SWD available and record whether a probe was attached because it changes PA13 bias.** Record for every capture: board revision, amplifier and harness, firmware build/SHA-256, `F4 08` raw settings plus `F1 00` policy and `F4 0B` audio options, supply voltage and load, probe type and ground reference, sampling interval and common digital/analog time reference. Repeat cold start, sleep and wake ≥3 times per configuration; report outliers as well as typical values. **Establish the same-fixture stock baseline first** (`docs/audio-board-validation.md:13`, `docs/audio-checklist.md:93`) and compare OpenFYT against it; treat unknown limits as open checks.

### 5.2 Instruments
| Instrument | Minimum requirement | Use |
|---|---|---|
| Audio analyzer (APx/QA401 class or equivalent) | ≥100 kHz bandwidth, THD+N floor ≤ −100 dB, balanced/unbalanced I/O, swept-sine and FFT | THD+N, SNR, frequency response, crosstalk, clip onset |
| Oscilloscope | ≥4 channels, ≥100 MS/s, differential probes for floating amp/speaker outputs, AC/DC coupling | PF0/PF1 skew, PB6/PA13/PB13 ordering, transient/pop peaks, B+ ripple, TIM6 PA11/PA12 |
| True-RMS DMM | ≥3-digit RMS at 1 kHz, high input Z | Gain-code output voltage and released-pin bias |
| Calibrated measurement microphone + preamp | Calibrated 20 Hz–20 kHz (only for stationary acoustic/vehicle checks, after electrical gates) | In-cabin response, bass cancellation, polarity impulse |
| Programmable bench supply + electronic load + ripple injector | Current limit, 9–16 V, superimposable 50–400 Hz + 1 kHz ripple | Crank dips, alternator-whine PSRR, extended soak |
| 3.3 V USB-UART adapter + timestamped UART tap | No parallel connection with a running SoC (`docs/user-guide.md:165`) | Command-to-edge and command-to-audio latency, `F2`/`F4 09`/`F4 0A` capture |
| Thermocouple / thermal camera | Amp heatsink and MCU ambient | Extended-operation dropout correlation |

### 5.3 Stimulus, procedure, acceptance criteria
Numeric thresholds marked **(set from stock)** must be fixed from the stock baseline on the same fixture *before* evaluating OpenFYT; any absolute figure below is an engineering starting gate, not a claimed measured result.

| # | Measurement | Stimulus / procedure | Acceptance evidence / gate |
|---|---|---|---|
| M1 | **Gain-code direction & magnitude** (`HW-02`) | All 16 ordered `G0..G3` transitions (`0B 05 n`), stable 1 kHz sine at −20 dBFS (below clip) at line input, output measured at amp/speaker terminals with real/dummy load; repeat after sleep/wake; audio analyzer + RMS DMM | Monotonic order and ΔdB per code tabulated; **no dB labels assigned until measured**; G1↔G2 transient measured with 2-ch scope (100 repetitions) and compared to `gain_mute_10ms` (`docs/audio-board-validation.md:19`) |
| M2 | **Clip onset & headroom** | 1 kHz level sweep −60..0 dBFS for each gain code and each source/call/reverse override; THD+N = 0.1% and 1% clip points | No clipping at nominal listening level; clip margin vs stock ≥ **(set from stock)**; identify whether gain is pre- or post-DSP by level/DC-step behaviour |
| M3 | **THD+N** | 1 kHz, 100 Hz, 10 kHz at −20, −10, −3 dB relative to clip; 20 Hz–20 kHz bandwidth | THD+N ≤ **(set from stock)** + margin at nominal level; no code-dependent distortion jump > **(set from stock)**; no clipping during gain/source transitions |
| M4 | **SNR / noise floor** | Input terminated and each source selected; A-weighted noise with signal at reference level; FFT for hum spurs (50/100/150/400 Hz, alternator rate) and 2 kHz buzzer spur | SNR ≥ **(set from stock)** − margin; no RPM-correlated spur above **(set from stock)**; stable across G0..G3; buzzer off/on separation documented |
| M5 | **Frequency response & crosstalk** | Swept sine 20 Hz–20 kHz at −20 dBFS, 1/6-octave smoothing, both channels; L-driven crosstalk into R and vice versa | Passband within ±**(set from stock)** dB of stock; no uncommanded notch/resonance; channel separation ≥ **(set from stock, starting target 60 dB)** 100 Hz–10 kHz; detects channel imbalance/wiring faults |
| M6 | **Polarity & phase** | Simultaneous 4-ch impulse / chirp capture on all outputs plus reference; polarity inversion test vs stock | All channels same polarity and delay within **(set from stock)**; documents external DSP/amp latency separately from MCU |
| M7 | **Impulse/transient capture** | AC-coupled speaker-output capture triggered on `PB6`, `PA13`, `PB13`, `PF0/PF1`, ignition crank, `01 AA 71`, `76 n`, source/call/reverse, `01 00 52` beep and settings flash save; sweep `amp_on_ds`, `amp_off_ds`, `mute_lead_ds`, `gain_mute_10ms`, `source_mute_10ms` | Peak transient and duration ≤ **(set from stock)**; mute-before-amp-off ordering verified on scope; no audible tone during flash save; `F4 09` trace agrees with scope edge times within 1 ms |
| M8 | **Command-to-audio latency loopback** | Timestamped UART tap + scope: `0B 05`, `01 00 56/57`, `F1 05`, `01 00 A0/A2`, `01 00 10..2C` → first GPIO edge (`PB6/PA13/PB13/PF0/PF1`) and first audio output change | GPIO edge timing matches `F4 09`/`compare.py` windows; acoustic latency decomposed as `MCU + DSP + amp` and reported separately — **never attributed to the MCU alone** |
| M9 | **Supply ripple / ground-loop / alternator whine** | Inject 50–400 Hz + 1 kHz ripple on B+ at increasing amplitude; capture B+, audio ground and audio output FFT; single-point vs multi-point ground and ground-lift test; compare with stock | No RPM-correlated audio spur above **(set from stock)**; ripple rejection in dB documented; released-pin bias (`PA13`, `PB13`, `PB7`, `PF0/PF1`, `PB6`) and sleep current within approved budget (`docs/audio-board-validation.md:17-18`, HW-01) |
| M10 | **Extended-operation soak** | ≥60 min ignition-on (exceeds 5 min trial / 2 min retry, `T_ALIVE`, typical crank/reverse), logging `F2`, `F3`, `F4 09/0A`, `F6 0B/0C`, supply, SoC/amp temp, ambient; inject crank dips, source switches, reverse, beeps, saves; confirm trial with `F4 04` first | Zero uncommanded mutes, amp drops or audio dropouts; no drift in THD+N/SNR beyond **(set from stock)**; all latches/exit reasons identified from `F3`/`F6` |
| M11 | **Level-matched listening (last gate only)** | ABX OpenFYT vs stock, same fixture/source/content, level matched within ±0.1 dB using M1/M2 results, blind | No regression; subjective preference is **not** evidence of objective improvement and cannot be used to justify an acoustic claim without M1–M10 deltas |

**Digital parity is necessary but not sufficient:** `audio_compare_test.py` (3/3 OK on current tree), `tests/board_audio_test.py`, `tests/compare.py --only 'sound:'` and `scenarios/audio.txt` check wire frames, pin direction/mode, timing and ordering only. `docs/comparison.md:20` and `docs/audio-checklist.md:3` state explicitly that nothing here was measured on a board and checked items make no claim about measured sound quality.

---

## 6. Register & configuration field reference

Offsets verified from current headers with `offsetof` (`sizeof(Settings)=412`, `sizeof(Policy)=24`, `sizeof(AudioOptions)=24`, `sizeof(Outputs)=72`). All fields are `uint8_t` unless noted. Wire access: `0B 05`/`0B 06` gain; `01 00` stock state; `01 AA` host; `F1 00/01/04/05` policy; `F2` diag; `F4 08` raw settings (412 B, macros excluded); `F4 09/0A/0B/0C` audio trace/stats/options; `F6 02` power policy.

| Struct field (offset) | Range / unit / default | Wire / pin | Audio role |
|---|---|---|---|
| `Settings.gain` (186) | `0..3`, default `0` | `0B 05 n`→`0B 06 n`; `F2[56]`; `F4 08` | Common gain code → `PF0`/`PF1` |
| `Settings.policy` (204) → `Policy[24]` | all-zero = stock | `F1 00/01/04`, `F4 08` | Timing and mute/amp flags |
| `Policy.low_off` (0), `low_on` (1), `crank_ds` (2) | ADC 0..105 / 0..115 / 0..100 ds | `F1 01`, `F6 02` | Supply-dip mute thresholds |
| `Policy.mute_lead_ds` (6), `unmute_lag_ds` (7) | `0..50` ds (0 = stock) | `F1 01` | Amp hold after mute; PB6 unmute lag |
| `Policy.flags` (16) | bits 0..6 (`POLICY_GAMMA..POLICY_DBL_DELAY`, `core.h:185`) | `F1 01` | bit1 crank mute; bit4 `AMP_ALWAYS_ON`; bit5 `REV_MUTE` |
| `Policy.amp_on_ds` (17), `amp_off_ds` (18) | `0..50` ds (0 = off) | `F1 01` | Warm-up mute / mute-before-amp-off |
| `Policy.temp_mute_ds` (19), `beep_ms_10` (20) | `0..100` ds / `0..50` ×10 ms | `F1 01` | `AA 71` mute / buzzer pulse |
| `Settings.audio` (348) → `AudioOptions[24]` | all-zero = stock | `F4 0B`/`F4 0C`, `F4 08` | Sound options |
| `AudioOptions.source_gain[7][2]` (0..13) | 7 pairs `(source code, gain+1)`, gain byte `0` = free; `<=4` | `F4 0C`; `F2[60],[68]` | Per-source gain override |
| `AudioOptions.call_gain` (14), `reverse_gain` (15) | `0..4` (gain+1, `0` = unused) | `F4 0C` | Call / reverse gain override |
| `AudioOptions.gain_mute_10ms` (16), `source_mute_10ms` (17) | `0..50`, `0..100` ×10 ms | `F4 0C` | PB6 blanking around gain/source change |
| `AudioOptions.amp_rest_ds` (18), `amp_start_ds` (19), `amp_warm_ds` (20) | `0..100`, `0..150`, `0..150` ds | `F4 0C` | Amp-off rest; cold/warm start delay |
| `AudioOptions.reverse_lag_ds` (21) | `0..50` ds | `F4 0C` | Extra mute after reverse (needs `POLICY_REV_MUTE`) |
| `AudioOptions.flags` (22), `spare` (23) | bits 0..3 (`AUDIO_*`, `core.h:61`), `0` | `F4 0C` | Beep options; bit3 remembered only |
| `Outputs.unmute` (16) / `mute` (48) / `gain0` (32) / `gain1` (36) / `amp` (44) / `beep` (52) | `PIN_LOW`, `PIN_HIGH`, `PIN_RELEASED` | `PB6`, `PA13`, `PF0`, `PF1`, `PB13`, `PA12` | Physical lines from `board.c:577-653` |
| `AudioLog` (`core.h:202-211`) | `trace_at[40]`, `trace_sig[40]`, `trace_val[40]`; counters `amp_starts/stops/blocked/crank_mutes/gain_changes`; `supply_min`, `supply_amp` | `F4 09` (9+40×6 B), `F4 0A` (34 B), `F4 09 01`/`0A 01 01` clear | ms control-line timeline and counters; **not audio samples** |
| `F2` audio bytes 56..69 | `gain`, `mute_reason`, `audio_flags`, `amp_state`, `source`, `call`, `amp_remaining:u16`, `pa13_remaining:u16`, `pa13_cause`, `settings_state`, `gain_now`, `mute_more` | `F2` (70 B); `audio_diag()` `audio.c:132-150` | Commanded/observed GPIO diagnostics |
| `PowerState.low_batt_latched`, `pm.adc_fault`, `pm.crank_active`, `pm.sleep_bad`, `pm.wake_lock_until` | `core.h:238-250`, `power_mgr.c:179-247,360-382` | `F6 04..0C`, `F3` | Extended-operation dropout attribution |

---

## 7. Proposals `AQ-001..AQ-012`

All proposals are **blocked pending explicit approval by ID** and their listed gates. Priority: **P0** = measurement/safety gate or pop/clipping risk; **P1** = high-value acoustic integrity; **P2** = hardening/diagnostics; **G** = hardware-gated. Every `Register / config fields` line names the exact fields touched (read-only or written) and their wire mapping.

### AQ-001 — Acoustic baseline and gain-code characterization gate (P0, process/hardware)
- **Evidence:** `docs/audio-checklist.md:47,65`, `docs/audio-board-validation.md:3,13,19`, `docs/user-guide.md:208`, `AudioScreen.java:71,81`, `docs/comparison.md:20`; sibling `HW-01`, `HW-02`, `HW-07`.
- **Register / config fields (read-only snapshot):** `Settings.gain` (186), `Settings.audio` (348..371, all 24 B via `F4 0B`), `Settings.policy` (204..227 via `F1 00`), `Settings.power_cfg` (372..407 via `F6 02`), `F2[56],[68]`, firmware SHA-256. No fields written.
- **Problem:** G0–G3 order, ΔdB, clip point, analog/digital stage, noise and transient behaviour are unmeasured; no acoustic baseline exists.
- **Proposal:** Execute §5 M1–M5 and M9 on stock and OpenFYT on the same isolated fixture; record a signed gain-order/ΔdB/headroom table and stock baseline before accepting any acoustic or gain-related change.
- **Expected benefit:** Converts all loudness/gain claims from inference to measurement; removes the risk of an unmeasured loudness increase. Quantified benefit: none claimed before measurement.
- **Evidence gate:** Completed bench log with provenance per `docs/audio-board-validation.md:13`. **Measurement gate:** M1, M2, M3, M4, M5, M9 pass with thresholds fixed from stock; 3 repeats cold/sleep/wake.
- **Compatibility risk / dependencies:** None (measurement only). Gates AQ-002, AQ-006, AQ-012 and any DSP/quality work.

### AQ-002 — Gain-transition blanking and override safety (P1, MCU + config)
- **Evidence:** `board.c:79-90` (single `BSRR`+`CRL`), `core.c:1992-2001` (`gain_step`), `core.c:2067-2068` (PB6-only mute), `core.c:20-27` (`audio_gain`), `board_audio_test.py:75-99` (register-only check), `docs/audio-board-validation.md:19,22`; sibling `HW-02`, `HW-03`, `FEAT-003`.
- **Register / config fields:** `AudioOptions.gain_mute_10ms` (16, 0..50 ×10 ms, default 0), `AudioOptions.source_mute_10ms` (17, 0..100 ×10 ms, default 0), `source_gain[7][2]` (0..13), `call_gain` (14), `reverse_gain` (15), `Settings.gain` (186); `Outputs.gain0`/`gain1`/`unmute`; commands `0B 05`/`0B 06`, `F4 0C`, `F2[56],[68],[69]`. Stock all-zero path must remain byte-identical.
- **Problem:** `1↔2` changes both PF0/PF1; physical skew can emit a transient G0 or G3 code; default `gain_mute_10ms=0` leaves gain changes unblanked; overrides can step gain without a measured safe level.
- **Proposal:** Once AQ-001 characterizes skew and transients, (a) set the `External amplifier` profile default `gain_mute_10ms` from the measured skew + amp settle, not the unmeasured `5` in `AudioData.java:81`; (b) gate any per-source/call/reverse gain override on the measured gain-order/headroom table; (c) evaluate extending blanking to `PA13` only if M7 shows PB6-only blanking is insufficient (trailing `MORE_*` bit, no stock wire change). No change to `gain_pins()` atomic pair write.
- **Expected benefit:** Bounded reduction of gain-change transients; no claimed tonal improvement.
- **Evidence gate:** AQ-001 complete. **Measurement gate:** M1 (100× `1↔2` skew) and M7 (gain-change transient ≤ stock / defined limit); `board_audio_test.py::gains` and `compare.py 'sound: every gain change'` must pass.
- **Compatibility risk:** Medium if changing profile defaults (user-visible); low if only tightening gates. Overlaps `FEAT-003`, `IMP-16` (prefix readers).

### AQ-003 — Uniform pop-free mute/amp sequencing across all shutdown paths (P1, MCU)
- **Evidence:** `core.c:1959-1972,2028-2043,2058,2102`; `power_mgr.c:282-294,417-427,445`; `board.c:317-325,578-590`; `audio.h:7`, `audio.c:28-56`; `scenarios/audio.txt:15-19,37-43`; `docs/audio-board-validation.md:17,20-22`; sibling `HW-03`, `SM-08`, `IMP-03`, `FEAT-003`.
- **Register / config fields:** `Policy.mute_lead_ds` (6), `unmute_lag_ds` (7), `amp_on_ds` (17), `amp_off_ds` (18), `flags` (16) bits 4/5; `AudioOptions.amp_start_ds` (19), `amp_warm_ds` (20), `amp_rest_ds` (18), `reverse_lag_ds` (21); `AMP_DELAY=6500`, `T_AMP_OFF=90`, `T_AMP_FREE=4500`; `F2[59],[62..65]`, `F4 09` `TRACE_PB6/PA13/PB13/AMP_STATE`.
- **Problem:** `outputs()` honours `amp_off_ds`/`mute_lead_ds` only in `PWR_RUN`; `ask_suspend()` (`power_mgr.c:423-426`) and `rest()` (`power_mgr.c:291-293`) call `amp_drive(false)` directly with no `amp_hold()`; `apply()` map order gives only CPU-cycle separation between PB6 mute and PB13 off when the hold is zero. `audio_amp_state()` also omits `outputs()` start gates (`audio.c:39-56` vs `core.c:2031`).
- **Proposal:** Factor a single `audio_amp_start_allowed()` and `audio_amp_off_delay()` used by `outputs()`, `ask_suspend()`, `rest()` and `handover()`, keeping all-zero policy byte-identical to stock; enforce explicit mute-before-amp-off edge ordering in `apply()`; unify `audio_amp_state()` with the same gates (shared with `SM-08`/`FEAT-004`).
- **Expected benefit:** Eliminates configuration-dependent amp-off pop paths; truthful `F2` amp state. No acoustic improvement claimed until measured.
- **Evidence gate:** AQ-001, M7 stock baseline captured. **Measurement gate:** M7 across `amp_on_ds`/`amp_off_ds`/`mute_lead_ds` matrix, `scenarios/audio.txt`, `audio_compare_test.py`, `compare.py --only 'sound:'` stock equivalence.
- **Compatibility risk:** Medium — touches shutdown timing; must preserve `PWR_PROF_STOCK` and default policy parity. Overlaps `SM-08`, `IMP-03`, `IMP-16`, `FEAT-003`, `FEAT-004`.

### AQ-004 — PA13 / SWD debug-window bias and released-pin electrical characterization (P0, hardware gate)
- **Evidence:** `board.c:30,68-74,303-306,346-353,588-590`; `core.c:2106-2110`; `core_internal.h:21` (`T_MUTE_PIN=10055`); `power_mgr.c:341-344` (released pins in sleep); `docs/audio-checklist.md:47`, `docs/audio-board-validation.md:11,17-18`; sibling `HW-01`, `IMP-08`, `IMP-09`.
- **Register / config fields (read-only):** `Outputs.mute` (PA13), `Outputs.amp` (PB13), `Outputs.antenna` (PB7), `Outputs.gain0`/`gain1` (PF0/PF1), `Outputs.unmute` (PB6); GPIO `MODER`/`PUPDR`/`AFR` initial values `board.c:346-353`; `PROBE_MS=10000`, `T_MUTE_PIN=10055`. No fields changed by this gate.
- **Problem:** PA13 is AF0 SWD with PUPDR=1 until 10.055 s, `pin()` never clears PUPDR, and `docs/audio-board-validation.md:3,17` states the stock pull and released-pin loads are unknown; a debug probe changes bias. Unmeasured floating/back-powered lines can cause noise or unexpected mute/amp behaviour.
- **Proposal:** Measure PA13/PB13/PB7/PF0/PF1/PB6 bias in driven and released modes, with and without SWD probe, and sleep/wake current on each board revision; record continuity/net identity. Only after this gate consider any PUPDR/SWD handover change.
- **Expected benefit:** Closes finding 31 and removes a hardware unknown; no firmware change authorized yet.
- **Evidence gate:** Bench log with probe-attached states. **Measurement gate:** M9 released-pin bias and sleep-current checks; `board_audio_test.py::handovers` still passes for any later edit.
- **Compatibility risk:** None for measurement; high for speculative PUPDR changes. Overlaps `IMP-08`, `IMP-09`, `HW-01`.

### AQ-005 — Supply ripple, crank dip and ground-loop integrity (P1, hardware + config)
- **Evidence:** `board.c:380-398,537-558` (1 kHz DMA ADC), `power_mgr.c:148-177,201-221,240-273` (EMA, crank watch, `power_dipped`), `core.c:2023,2056,2098-2100`, `core.h:19-21,30`; `docs/power-bench-validation.md`, `docs/audio-checklist.md:10,11,66`; sibling `HW-01`, `IMP-04`, `IMP-09`.
- **Register / config fields:** `Policy.low_off` (0), `low_on` (1), `crank_ds` (2), `flags` (16) bit 1 `POLICY_CRANK_MUTE`; `PowerPolicy.crank_max_ds`, `crank_recover_ds`, `crank_max_retries`, `low_debounce_ds`, `low_hyst_adc`, `adc_filter_shift`, `low_shut_mv_*`, `low_rec_mv_*` (`core.h:99-105`, `F6 02`); `T_GLITCH=5`, `T_LOW=500`, `T_OK=1200`, `T_CRANK_HOLD=300`.
- **Problem:** Battery-ADC sampling cannot see audio-band alternator ripple; ground loops and amp supply ripple are outside MCU visibility; `POLICY_CRANK_MUTE` only reacts to raw `v<=low_off`.
- **Proposal:** Characterize ripple coupling and ground topology with M9; only then adjust threshold/filter profiles or document a hardware filter/grounding requirement (single-point ground, supply decoupling). Do **not** represent firmware dip muting as alternator-whine suppression.
- **Expected benefit:** Evidence-based mitigation of whine/ground-loop noise; prevents false DSP claims.
- **Evidence gate:** AQ-004 complete. **Measurement gate:** M9 ripple injection and ground-lift test vs stock; `compare.py 'sound: amp and a 530 ms supply dip'` and `docs/audio-checklist.md:10` 499–610 ms dip sweep still pass.
- **Compatibility risk:** Medium if changing `PowerPolicy` thresholds (battery safety). Overlaps `IMP-04`, `IMP-09`, `AB-04`.

### AQ-006 — Audio diagnostics truthfulness and transient evidence capture (P2, MCU + Android)
- **Evidence:** `audio.c:39-56,132-179`, `core.c:855-884`, `core.h:194-216`, `docs/protocol.md:189-200`, `AudioData.java:154-248`; prior finding D-07 / `SM-08` / `IMP-16`; sibling `FEAT-004`.
- **Register / config fields:** `F2` bytes 57 (`mute_reason`), 58 (`audio_flags`), 59 (`amp_state`), 62..65 (`amp_remaining:u16`, `pa13_remaining:u16`), 66 (`pa13_cause`), 68 (`gain_now`), 69 (`mute_more`); `F4 09` `AudioLog.trace_at[40]/trace_sig[40]/trace_val[40]` (signals `TRACE_*`, commands 32/33); `F4 0A` `AudioLog` counters and `supply_min`/`supply_amp`; `F3` `EVT_AMP`/`EVT_MUTE`/`EVT_CRANK_MUTE`. Any extension must be trailing-only with unchanged prefix lengths (`docs/audio-checklist.md:57`, `docs/protocol.md:159`).
- **Problem:** `audio_amp_state()` can report `AMP_PENDING` when `outputs()` blocks the amp; no analog amplitude or transient metric exists in firmware; diagnostics must not be mistaken for audio measurement.
- **Proposal:** Unify `audio_amp_start_allowed()` with `SM-08`/`FEAT-004`; add no audio-spectrum or amplitude claims to wire protocol; rely on M7 scope capture for transient evidence and correlate timestamps with `F4 09`.
- **Expected benefit:** Truthful `F2`/`F4 09`/`F4 0A` attribution of dropouts and unexpected mutes.
- **Evidence gate:** None beyond approval. **Measurement gate:** `audio_state`, `amp_gate`, `audio_regressions`, `audio_boundaries`, `audio_compare_test.py`, `AudioData` 29..70 B prefix decoder tests, and M7 scope-to-trace timestamp agreement within 1 ms.
- **Compatibility risk:** Low (additive/trailing only). Overlaps `SM-08`, `IMP-16`, `AND-12`, `FEAT-004`.

### AQ-007 — Extended-operation dropout and latch soak (P1, process + config)
- **Evidence:** `power_mgr.c:179-247,360-396,440-478`, `core.c:444-452,463-465`, `trial.h:12-20`, `trial.c:20-42`, `board.c:828-842`, `docs/comparison.md:187`, `docs/audio-checklist.md:66`; sibling `IMP-04`, `IMP-09`, `IMP-11`.
- **Register / config fields:** `PowerState.low_batt_latched`, `adc_fault`, `crank_active/win_cnt`, `sleep_bad`, `wake_lock_until`, `host_wakes` (`core.h:238-250`); `PowerPolicy` `max_park_h`, `sleep_mode`, `wake_limit_cnt/window/cooldown`, `crank_max_retries` (`core.h:96-108`, `F6 02`); `Policy.fan_on_c/fan_off_c`, `fan_failsafe_s`, `overtemp_c` (`core.h:22,36-37`, `F1 01`); `F1 02` SoC temp; `F4 04` trial confirm; `TRIAL_MS=300000`, `TRIAL_RETRY_MARKS=8`.
- **Problem:** Audio can cut out after extended operation from battery latch, crank retry guard, ADC fault, wake-loop cut, sleep/deep off, host reboot, or an unconfirmed trial handover at 5 min / 2 min retry. No long soak log exists.
- **Proposal:** Run §5 M10 soak with `F3`/`F4 09/0A`/`F6 0B/0C` and supply/temperature logging; fix only the specific latch or feed defect revealed (e.g. frozen non-zero ADC detection in `IMP-04`, background `F1 02` in `IMP-11`, host-not-ready bound in `IMP-03`). Never disable battery protection to hide a dropout.
- **Expected benefit:** Distinguishes firmware protection from hardware/thermal faults; prevents misdiagnosing trial handover as a defect.
- **Evidence gate:** Bench authorization and `F4 04` trial confirmation. **Measurement gate:** M10 ≥60 min with zero uncommanded mutes, amp cuts or audio dropouts; all injected dips/reverses/source changes logged and attributed.
- **Compatibility risk:** Low for measurement; medium for latch changes (battery safety). Overlaps `IMP-03`, `IMP-04`, `IMP-09`, `IMP-11`, `FEAT-005`.

### AQ-008 — Source / call / reverse consistency and Android focus validation (P2, MCU + Android)
- **Evidence:** `core.c:615-634,653-661,676-684,2069-2073`; `audio.c:17-27`; `core.h:47-50`; `ReverseDucking.java:37-66`; `AudioData.java:220-223`; `docs/audio-checklist.md:63-64`; `docs/user-guide.md:187`; sibling `IMP-11`, `FEAT-007`.
- **Register / config fields:** `src_map` (`core.c:653-661`), `AudioOptions.source_gain[7][2]` (0..13), `call_gain` (14), `reverse_gain` (15), `source_mute_10ms` (17), `reverse_lag_ds` (21), `Policy.flags` bit 5 `POLICY_REV_MUTE` (16); `F2[57],[60],[61],[68],[69]`; Android `AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK` with `USAGE_ASSISTANCE_SONIFICATION`; `F1 06 <flags><speed_kmh><illum_pct>` 5 s lease. No stream volume written.
- **Problem:** Source-dependent level differences may come from unmeasured gain overrides, `POLICY_REV_MUTE` killing parking tones, or Android focus policy silently pausing/ducking a player; live focus behaviour is unverified.
- **Proposal:** Execute the live focus matrix from `docs/audio-checklist.md:64` (music, spoken navigation, calls, a player that pauses, manual volume changes, focus denial, disconnect, foreground loss); correlate `F2` source/call/mute state with audio level via M1/M7. Do not add an Android stream-volume write to achieve ducking.
- **Expected benefit:** Deterministic attribution of source-dependent differences; no claimed DSP ducking precision.
- **Evidence gate:** Live Android device + bench audio tap. **Measurement gate:** Focus matrix completed; USB detach during configuration writes compared with next live read; M1 per-source output levels recorded.
- **Compatibility risk:** Low. Overlaps `IMP-11`, `IMP-12`, `IMP-13`, `FEAT-007`, `FEAT-008`.

### AQ-009 — Codec/DSP discovery and acoustic feature boundary (P0, hardware + Stock Android)
- **Evidence:** `docs/audio-checklist.md:67` ("Identify the codec or DSP, owning service, routing and supported controls before implementing EQ, balance, fader, crossovers, subwoofer controls, timing, limiting or microphone processing. The existing source and GPIO interfaces do not provide those operations."); `docs/single-unit-runbook.md:9,23` (`tda7708_7708L(0)` / `dsp41`, stock "radio/DSP" working); `docs/comparison.md:20`; `specifications/head-unit.md:5`; sibling `HW-06`, `R-01..R-03`, `FEAT-001`, `FEAT-012/013`.
- **Register / config fields:** **None in N32G031** (`core.h:18-59,150-162` has no EQ/filter/crossover/delay/phase/loudness/limiter/bass/subwoofer/imaging/surround fields). Fields to discover: codec/DSP identity, I2C/SPI/Android HAL control bus, owning service (`com.syu.ms` or vendor HAL), channel routing, register/API map, stock preset storage.
- **Problem:** Mission DSP capabilities cannot be attributed to this repo; speculative MCU-side DSP work is infeasible (no audio path, 48 MHz Cortex-M0 without FPU, 8,176 B RAM, ~512 B flash margin, 1 ms safety tick).
- **Proposal:** Complete `HW-06` discovery on the physical unit (firmware/service inventory, audio HAL/bus probe, stock DSP control capture) and produce an explicit capability table before any EQ/crossover/time-alignment/delay/phase/loudness/limiter/bass/subwoofer/imaging/surround proposal. Treat stock FYT Android DSP capabilities as **unverified** until then.
- **Expected benefit:** Prevents misplaced DSP work and unsupported sound-quality claims.
- **Evidence gate:** `docs/audio-checklist.md:67` closed with measured/discovered evidence. **Measurement gate:** M5/M6 baseline on stock and (if a DSP control path is found) level-matched M3/M4/M5 before/after any DSP change.
- **Compatibility risk:** None (discovery). Overlaps `HW-06`, `FEAT-001`, `FEAT-010..015`, `IMP-18` (flash guard).

### AQ-010 — Acoustic measurement rig and claims standard (P0, process)
- **Evidence:** `docs/audio-board-validation.md:1-26` (electrical-only checks), `docs/audio-checklist.md:3,65-67`, `docs/comparison.md:20`, `docs/audio-checklist.md:91-103` (repeatable digital checks).
- **Register / config fields (read-only provenance):** firmware build + SHA-256, `F4 08` raw settings, `F1 00` policy, `F4 0B` audio options, `F4 02` capability bitmask, board revision/harness/amplifier ID, supply/load, probe type and sampling interval. No fields written.
- **Problem:** No standardized acoustic acceptance criteria or level-matching rule exists; digital parity tests are repeatedly mistaken for audio-quality evidence.
- **Proposal:** Adopt §5 as the formal extension of `docs/audio-board-validation.md`, with stock-baseline-first, level-matched comparison, outlier reporting, and an explicit prohibition on sound-quality claims without M1–M10 deltas.
- **Expected benefit:** Reproducible, falsifiable acoustic evidence base.
- **Evidence gate:** Rig calibration certificates and stock baseline log. **Measurement gate:** M1–M10 executable with documented uncertainty; M11 only after objective gates.
- **Compatibility risk:** None. Overlaps `HW-07`, `IMP-09` (power bench), `docs/audio-board-validation.md`.

### AQ-011 — Shared `TIM6` buzzer/IR EMI and flash-save interference check (P2, MCU + bench)
- **Evidence:** `board.c:32,152-178,640-653,849-861`; `core.c:271-295,641-644`; `core.h:34,61`; `Policy.beep_ms_10` (20); `docs/protocol.md:144`; `docs/audio-board-validation.md:23-24`; `tests/board_audio_test.py:102-140`.
- **Register / config fields:** `Policy.beep_ms_10` (20, 0..50 ×10 ms, default 60 ms), `AudioOptions.flags` (22) bits 1 (`AUDIO_BEEP_LONG`) and 2 (`AUDIO_BEEP_WARN`); `TIM6` ARR/CCR (`board.c:650-653`), `PA11` IR / `PA12` buzzer; `MAX_BEEP_WAIT_MS=500`, `T_BEEP_AGAIN=100`; `F2[11]` (`mute_more` bit 3 `MORE_BUZZER`).
- **Problem:** `TIM6` is shared by IR and a 2 kHz buzzer; a flash page erase would stretch a buzzer half-cycle; the buzzer is intentionally not muted by PB6/PA13 and can couple into the audio path or be misinterpreted as speaker noise.
- **Proposal:** Run the IR/buzzer/flash-save alignment matrix in `docs/audio-board-validation.md:23-24` with simultaneous audio-output scope capture (M4/M7). Only if measurable coupling is found, consider PWM/clock or layout mitigation; do not silently change the shared-timer priority without `board_audio_test.py::buzzer` revalidation.
- **Expected benefit:** Separates buzzer artifacts from speaker-path noise; confirms save deferral does not produce audible artifacts.
- **Evidence gate:** AQ-001 baseline. **Measurement gate:** M4 (2 kHz spur) and M7 (flash save/beep transient) + `board_audio_test.py::buzzer` pass.
- **Compatibility risk:** Medium for timer priority changes (IR timing); none for measurement. Overlaps `IMP-08`, `IMP-17`, `FEAT-005`.

### AQ-012 — Installation-profile and gain-override activation gate (P1, Android + config)
- **Evidence:** `AudioData.java:77-99` (starting points explicitly "not measured on a vehicle"), `AudioScreen.java:69-74,79-99`, `AudioData.java:129-146` (warnings), `docs/user-guide.md:187-189,208`, `docs/audio-checklist.md:65`.
- **Register / config fields:** `AudioData.profileOptions`: `gain_mute_10ms` (16) = 5, `amp_rest_ds` (18) = 20; `AudioData.profilePolicy`: `mute_lead_ds` (6) = 5, `unmute_lag_ds` (7) = 0, `amp_on_ds` (17) = 10, `amp_off_ds` (18) = 5, `Policy.flags` (16) `POLICY_AMP_ALWAYS_ON` = 0x10 for "External amplifier" / cleared for "No amplifier"; `call_gain` (14), `reverse_gain` (15), `source_gain[7][2]` (0..13); `F4 0C` and `F1 01/04` writes with readback (`AudioControl.java`, `MainActivity.handleWrite`).
- **Problem:** Three installation profiles and source/call/reverse gain overrides are available in the Android UI before any measurement verifies gain order, headroom or amplifier turn-on noise. Applying an override can unintentionally raise loudness or clip.
- **Proposal:** Keep profiles labeled as starting points; gate any change to their numeric defaults on AQ-001/AQ-003 measurements; require a warning when a source/call/reverse override is set while `gain_mute_10ms==0` or `amp_on_ds<3` ds; retain the existing backup/restore and readback checks.
- **Expected benefit:** Prevents unmeasured loudness increases and clipping from configuration presets.
- **Evidence gate:** AQ-001 and AQ-003 measurement gates. **Measurement gate:** M1/M2/M7 for each profile with a representative load; `CompanionTests.java` profile/backup/merge regressions pass.
- **Compatibility risk:** Low–medium (UI defaults); preserves wire layouts and all-zero stock behaviour. Overlaps `FEAT-003`, `AND-xx` (Android configuration transactions).

---

## 8. Overlaps and boundaries with sibling agents and prior audits

| Area | Overlap | Boundary for this note |
|---|---|---|
| State ownership and `audio_amp_state()` mismatch | `SM-08`, `IMP-16` (`agent2-state-machine.md:363,467-477`, `05-improvement-backlog.md:254-262`); sibling `FEAT-003`, `FEAT-004` | AQ-003/AQ-006 adopt the shared `audio_amp_start_allowed()` fix; this note adds the *acoustic* pop/telemetry gate, not a second state-machine design |
| Host readiness, battery latch, supply freshness, wake loop | `IMP-03`, `IMP-04`, `IMP-06`, `IMP-09` (`05-improvement-backlog.md:42-72,89-104,137-151`) | AQ-005/AQ-007 consume these as evidence prerequisites; do not duplicate their proposed mutators |
| Register authority / PUPDR / dark sleep / timer priority | `IMP-08`, `IMP-17` (`05-improvement-backlog.md:121-135,265-279`) | AQ-004 gates any PA13/PUPDR change on M9; AQ-011 gates TIM6 changes on M4/M7 |
| Physical board evidence gates | Sibling `HW-01..HW-07` (`agent8-advanced-features.md:163-177`) | AQ-001..AQ-012 map to `HW-01/02/03/06/07` and add acoustic acceptance criteria (THD+N, SNR, FR, separation, impulse, latency) |
| Advanced feature roadmap | Sibling `FEAT-001..` (`agent8-advanced-features.md:194-244`) and its `R-01..R-05` quantitative MCU rejections | AQ-009 is the discovery/claims gate before any DSP feature; this note does not propose new MCU DSP interfaces |
| Android lifecycle / focus / USB | `IMP-11`, `IMP-12`, `IMP-13`, `IMP-15`, sibling `FEAT-005/007/008`, `agent4-android.md` | AQ-007/AQ-008/AQ-012 add audio-specific validation only |
| Prior checklist and bench plan | `docs/audio-checklist.md` findings 31, 63–67; `docs/audio-board-validation.md:1-26`; `docs/power-bench-validation.md` | §5 extends them; checklist items remain unchecked until measurements are recorded |
| Flash budget | `IMP-18`/`PERF-01`, `docs/flash-budget.md:24` (47,616/47,976 B vs 48,128 B budget; 512/152 B margin), sibling `agent8-advanced-features.md:30` | Every proposed MCU change (AQ-002/003/006/011) must fit the remaining margin and preserve `PWR_PROF_STOCK` + all-zero `Policy`/`AudioOptions` equivalence |

---

## 9. Explicit unknowns and open evidence

1. **Gain order, ΔdB, clipping point, headroom, analog-vs-digital stage, and noise vs G0..G3** — unmeasured (`docs/audio-checklist.md:65`, `docs/user-guide.md:208`); blocked on AQ-001/M1–M4.
2. **Physical `PF0`/`PF1` skew on `1↔2`** — software writes are atomic (`board.c:79-90`), electrical simultaneity unknown; blocked on M1/M7.
3. **PA13/PA14 board pull, released-pin bias (`PB13`, `PB7`, `PF0/PF1`, `PB6`) and sleep/wake current/transients** — unmeasured (`docs/audio-checklist.md:47`, `docs/audio-board-validation.md:17-18`); blocked on AQ-004/M9.
4. **Amplifier turn-on/off transient amplitude and shortest pop-free delays** — unmeasured (`docs/audio-board-validation.md:21-22`); blocked on M7.
5. **Whether `gain_mute`/`source_mute` are audible, and whether PB6-only blanking suffices** — unmeasured (`docs/audio-board-validation.md:22`, `core.c:2067-2068`); blocked on M7.
6. **Alternator-whine PSRR, ground-loop topology, audio-band supply ripple** — unmeasured; PA1 ADC cannot resolve them (`power_mgr.c:148-177`); blocked on M9.
7. **Codec/DSP identity, owner service, routing, EQ/crossover/time-alignment/phase/loudness/limiter/subwoofer/imaging/surround capabilities in stock FYT Android** — absent from this repo, unverified (`docs/audio-checklist.md:67`, `docs/single-unit-runbook.md:23`); blocked on AQ-009 / `HW-06`.
8. **Live Android audio focus behaviour (ducking, pause, denial, disconnect, foreground loss)** — untested (`docs/audio-checklist.md:63-64`); blocked on AQ-008.
9. **Amplifier fault/current/temperature feedback** — not identified (`docs/audio-checklist.md:66`); `F1 02` SoC temperature and PA1 supply are not amplifier measurements.
10. **Acoustic measurement baseline (THD+N, SNR, frequency response, channel separation, polarity/impulse, latency loopback, extended soak)** — none exists; blocked on AQ-010 §5.
11. **Board variants** — stock comparison covers one `NOR` `E60` L7870 build (`docs/comparison.md:223`); `SHTU`/`YIN`/`AYI` and `L6315` gain/amp hardware may differ (`HW-08`).
12. **Sub-ms transient visibility** — `F4 09` has 1 ms resolution (`audio.c:65-72,151-163`), so it cannot by itself certify pop-free behaviour.

---

## 10. Read-only verification performed

- `cd target/n32g031/tests && python3 audio_compare_test.py -v` → **3 tests OK** (`test_start_relative_to_request`, `test_extra_pulses_and_order`, `test_replies_and_duplicate_names`). This verifies negative controls on the *digital* stock comparator only.
- `offsetof` check compiled from `core.h` with `cc -x c -I target/n32g031/app` → exact field offsets in §6; no repository files written.
- All file:line anchors verified against the current working tree; `git status --short` at start showed only previously untracked audit directories/files and no agent4 modifications to production files.
