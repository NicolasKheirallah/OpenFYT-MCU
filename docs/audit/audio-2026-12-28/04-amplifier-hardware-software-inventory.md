# Deliverable 4 — Amplifier Hardware & Software Inventory

## 1. Hardware inventory (required per-amplifier table)

**Negative finding:** no amplifier model or chipset is identified anywhere in the working
tree. Binary scans of `build-m0/n32g031/openfyt.elf`, `openfyt.bin`,
`build/audio-reviewed/build-m0/n32g031/features/*/*.bin` and `build-incident/stock.bin`
for `tda`/`tas`/`lm`/`tpa`/`Harman`/`Bowers`/`i2s`/`tdm`/`class-D` returned **zero matches**
(`agent2-amplifier-integration.md §5`). The `tda7708_7708L(0)` / `dsp41` strings in
`docs/single-unit-runbook.md:23` are unverified Android "Radio / Audio" strings on one unit,
not amplifier identification.

| Property | Identified amplifier(s) — all hardware attributes UNKNOWN |
|---|---|
| Model | Unknown — requires board/IC identification on a specific L7870 revision |
| Chipset | Unknown (`tda7708`/`dsp41` is not a verified power-amp chipset) |
| Interface | MCU→amp control is 5 GPIO lines (`PB6`, `PA13`, `PB13`, `PB7`, `PF0`/`PF1`); audio-signal interface (analog / I2S / TDM) is **not on the MCU** and unknown |
| Channels | Unknown — MCU exposes only one global 2-bit gain pair; no per-channel control |
| Input | Unknown — no I2S/TDM/analog input specification in repo |
| Sample rate | Unknown / not observable in this repo |
| Bit depth | Unknown / not observable in this repo |
| Power | Unknown — no rated output or supply-current specification |
| Gain | MCU `PF0`/`PF1` 4 codes G0..G3 (`board.c:81-90`, `core.c:2111-2114`); plus `source_gain[7][2]`, `call_gain`, `reverse_gain`, `Settings.gain` (`audio.c:20-27`). **Direction, ΔdB, analog-vs-digital and clipping unmeasured** |
| Protection | Unknown on amplifier. MCU-side only: supply ADC low latch, crank hold, PVD ~2.7 V, host-reported SoC temp (`F1 02`). SoC temperature/supply ADC do **not** measure amplifier temperature or current |
| Diagnostics | Unknown on amplifier. No fault pin, current sense, thermal sense or diagnostic bus in repo |
| Firmware | Unknown (no amp firmware binary in repo; resident bootloader `0x08000000` is MCU-side only) |
| Configuration | `AudioOptions` 24 B (`core.h:46-61`), `Policy` 24 B (`core.h:17-38`), saved amp request `LINE_AMP` (`core.h:128`), `POLICY_AMP_ALWAYS_ON` |
| Integration | GPIO control plane only: `audio.c`, `core.c:1959-2137`, `board.c:68-90,577-591`; stock commands `01 00 56/57` (amp), `62/63` (antenna), `A0/A1/A2`, `AA 56/60/71`, `01 AA 71` (`specifications/head-unit.md:124-158`) |

## 2. GPIO line ownership and register primitives

| Line | Driver / anchor | Active level (model-inferred, **unmeasured**) | Sleep / handover |
|---|---|---|---|
| `PB6` `unmute` | `pin()` `board.c:68-74`, written `core.c:2067`, `apply()` `board.c:580`; BSRR `0x18`/mode `0x00`, PUPDR never touched | HIGH unmuted, LOW muted | Never released in sleep (`core.c:2109-2110`, `power_mgr.c:291,420,423`); `handover()` LOW first (`board.c:318`) |
| `PA13` mute / SWD | `board.c:346-353,588-591`, `core.c:2106-2110` | HIGH silent; AF + weak pullup for `T_MUTE_PIN=10055` ms (`core_internal.h:21`), then OUT LOW if owned | Driven LOW in sleep; `enter_bootloader()` restores SWD AF0 (`board.c:303-306`); `handover()` HIGH if owned (`board.c:319`) |
| `PB13` `amp` (`AMP_CON`) | `amp_drive()` `core.c:1959-1966`, `apply()` `board.c:582` | HIGH enable | `PIN_RELEASED` → MODE_IN Hi-Z no pull in sleep (`power_mgr.c:343`); LOW at `woken()` (`:412`) and `handover()` (`board.c:321`) |
| `PB7` `antenna` | `core.c:206`, `apply()` `board.c:582` | HIGH on | Released Hi-Z in sleep (`power_mgr.c:343`) |
| `PF0`/`PF1` `gain` | `gain_pins()` `board.c:81-90`, `core.c:2111-2114` | 2-bit G0..G3 in one atomic BSRR write `gain\|((gain^3)<<16)` + one CRL write | Released together in sleep (`power_mgr.c:342`); all 16 transitions checked by `board_audio_test.py:75-99` |

Other lines in `apply()` order (`board.c:578-590`): `PB14`/`PB3`/`PB15` host supply/power/key,
`PA8` high running / low reverse, `PC13`/`PC14`/`PC15` panel/camera/fan, `PA11` IR, `PA12`
2 kHz buzzer (`TIM6` shared with IR, 500 ms save deferral), `PA1`/`PA3` ADC.

## 3. Amplifier state machine and timing

`AMP_*` diagnostic states (`core.h:214`, `audio.c:39-57`):

| State | Predicate (`audio_amp_state`) |
|---|---|
| `AMP_IS_OFF=0` | `PB13 != HIGH`, no `LINE_AMP`, `!POLICY_AMP_ALWAYS_ON` or `amp_explicit_off` |
| `AMP_INHIBITED=5` | `PB13 != HIGH`, line/policy requests on, but `!audio_up(c)` |
| `AMP_PENDING=1` | `PB13 != HIGH`, `audio_up`, waiting `audio_amp_delay()` and/or `amp_rest_left()` |
| `AMP_WARMING=2` | `PB13 == HIGH`, elapsed since `amp_on_at` < `policy.amp_on_ds*100` |
| `AMP_IS_ON=3` | `PB13 == HIGH`, no `amp_off_until`, warm period elapsed |
| `AMP_STOPPING=4` | `PB13 == HIGH`, `amp_off_until` active |

**Known divergence (`D-07`/`SM-08`):** `audio_amp_state()` omits the `PWR_RUN`, `alive`,
`ready` and `amp_off_at` gates used by the real drive in `outputs()` (`core.c:2008,2028-2032`),
so diagnostics may report `AMP_PENDING`/`AMP_WARMING` while `PB13` is blocked
(`AIP-010`). `AMP_ON=1`/`AMP_HOST=0`/`AMP_POWER=2` are `EVT_AMP=13` reasons, not states.

| Constant | Value | Anchor / meaning |
|---|---|---|
| `AMP_DELAY` | 6500 ms | `audio.h:7`, observed on original (`specifications/head-unit.md:138`) |
| `T_AMP_FREE` | 4500 ms | `core.c:263`, stock early explicit `57` exception |
| `amp_start_ds` / `amp_warm_ds` / `amp_rest_ds` | 0..150 / 0..150 / 0..100 (0.1 s) | `core.h:53-55`, `audio.c:28-37` |
| `policy.amp_on_ds` / `amp_off_ds` | 0..50 (0.1 s) | `core.h:31-32` |
| `mute_lead_ds` / `unmute_lag_ds` | 0..255 / 0..100 (0.1 s) | `core.h:23` |
| `amp_hold()` lead | max(`mute_lead_ds*100`, `amp_off_ds*100`, `T_AMP_OFF=90` ms) | `core.c:1968-1972,2035` |
| `T_SOUND` / `T_UNMUTE` / `T_TEMP_MUTE` / `T_TEMP_SOUND` / `T_MUTE_PIN` / `T_RADIO_MUTE` / `T_RADIO_NEXT` | 3000 / 900 / 2900 / 2050 / 10055 / 1910 / 910 ms | `core_internal.h:19-37`, `specifications/head-unit.md:135-142,157` |

Actual PB13 drive: `outputs()` `core.c:2002-2043` only in `PWR_RUN`;
`wish = amp_want || (POLICY_AMP_ALWAYS_ON && !amp_explicit_off && on && alive &&
amp_session && !amp_due)`; start gate `!on || !alive || !ready || amp_off_at` blocks.
**Divergent paths:** `ask_suspend()` (`power_mgr.c:417-429`) and `rest()`
(`power_mgr.c:282-294`) call `amp_drive(false)` directly, bypassing `amp_hold()`
(`AIP-011`). Emulator check: 10× `F2` polling during amp-off does **not** rearm `amp_at`
(checklist item 05 verified, `agent6-performance.md §3.1`).

## 4. Gain, mute and source/volume sequencing

- Gain priority (`audio_gain()`, `audio.c:20-27`): `reverse_gain` > `call_gain` >
  `source_gain[7][2]` (matched by reported `c->source`) > `Settings.gain` (`0B 05 n`, 0..3).
  Stored as gain+1; validation limits in `audio.c:7-13`.
- `gain_step()` (`core.c:1992-2001`) blanks PB6 for `gain_mute_10ms` (0..50 × 10 ms);
  `source()` (`core.c:622`) blanks PB6 for `source_mute_10ms` (0..100 × 10 ms). **Neither
  blanks PA13**; physical audibility unmeasured (`AIP-021`).
- `mute_reason` 8 bits + `mute_more` 4 bits (`core.c:2049-2068`, `core.h:216`);
  `audio_quiet_cause()` (`audio.c:58-62`) maps `QUIET_NONE/DEBUG/POWER/HOST/START/TEMP/
  SOURCE/PULSE/REVERSE/DIP` (`core.h:213`).
- Stock amp/audio commands: `01 00 56/57` (amp off/on, saved), `62/63` (antenna),
  `00` (full state / starts amp wait), `01` (soft off), `05/06` (user mute/unmute),
  `52/53/54` (beep), `A0/A1/A2` (PA13 lift/keep silent/silent now),
  `AA 56/60/71` (host up / temp mute), `0B 05 n` (gain), `10..2C` + `1C` (source/call)
  (`core.c:254-270,513-560,589-712,1143-1200`, `specifications/head-unit.md:124-177`).

## 5. Protection, thermal, fault and clipping reality

| Monitored (source-code evidence) | Not monitored (gap) |
|---|---|
| PA1 supply ADC (`SUPPLY_LOW=64`, `OK=70`; L6315 `168`/`162`, `power_mgr.c:148-177,184,239,255-261`), 5 ms glitch filter (`T_GLITCH=5`, `power_mgr.c:273`), 1.1 s low latch + 1.2 s recovery | Amplifier fault / protect pin |
| Crank dip ride-through (`T_CRANK_HOLD=300`, `POLICY_CRANK_MUTE`) | Amplifier die temperature |
| PVD ~2.7 V brownout | Amplifier current / overcurrent / short-circuit |
| Host-reported `F1 02` SoC temperature + PC15 fan (`core.c:839-844`, `EVT_OVERTEMP=15`) | Speaker impedance / clipping / THD |
| `AudioLog`: `supply_min`, `supply_amp`, `amp_ms`, `amp_starts/stops/blocked`, `crank_mutes`, `gain_changes`, `longest_mute`, 40-entry ms timeline (`audio.c:79-122,132-179`) | Audio presence / level measurement |

**Explicit boundary:** SoC supply ADC and SoC temperature do **not** measure amplifier
thermal or current (`docs/audio-checklist.md:65-67`). No protection logic based on
amplifier fault/current/temperature may be added before `AIP-007` discovery.

## 6. Compatibility across amplifier and vehicle configurations

| Configuration | Evidence in this repo | Status |
|---|---|---|
| Generic amplifier (`LINE_AMP`, saved `01 00 57`) | Modeled on one stock `2026.07.21` NOR_53_L7870_N32P48F64_3G_E60 image | Only evidence-backed baseline |
| Companion "No amplifier" / "Factory amplifier" / "External amplifier" profiles | `AudioData.java:77-99`, `AudioScreen.java:73`; external sets `gain_mute=5`, `amp_rest=20`, `mute_lead=5`, `amp_on=10`, `amp_off=5`, `POLICY_AMP_ALWAYS_ON`; explicitly "starting points, not measured values" | Configuration-only, not board-verified |
| Harman Kardon / Bowers & Wilkins / brand OEM amps | **Zero identifiers, profiles, CAN decoders, gain tables or service bindings** | `AIP-045` BLOCKED; do not assume identical signal paths |
| Aftermarket amplifiers / external DSPs | No integration code; only conceptual `FEAT-012/013` seams | `AIP-039/040` HW-gated |
| L6315 (UIS7862 / TS10) | Experimental emulator-only; high-supply sound cut ≥168 / recover ≤162, no stock import (`power_mgr.c:184,239,255-261`, `import.c:116`, `docs/user-guide.md:92-95`) | Different behavior; requires separate validation |

## 7. Amplifier-specific proposals

Safe/verifiable: `AIP-010` (`AMP-001`), `AIP-011` (`AMP-003`, `AQ-003`, `REL-008`),
`AIP-012` (`AMP-002`, `REL-012`), `AIP-013` (`AMP-004`, `AQ-006`).
Hardware-gated: `AIP-005` (`AMP-005/006`, `DSP-002`, `AQ-001`, `RE-006`),
`AIP-007` (`AMP-007`, `REL-009`), `AIP-002` (`AMP-008`), `AIP-045` (`AMP-009`, `COMP-005`),
`AIP-038` (`FEAT-010`), `AIP-039` (`FEAT-012`).
