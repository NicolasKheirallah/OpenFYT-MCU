# Deliverable 9 — Feature Preservation Matrix

Classification: **U** = Must remain unchanged; **O** = Can be internally optimized;
**E** = Can be extended; **T** = Requires regression testing; **A** = Potentially affected;
**I** = Requires further investigation (or absent from this repo — never assumed preserved).

Every proposal in Deliverable 8 must preserve `U` behavior under stock defaults. Premium
vehicle configurations (Harman Kardon, Bowers & Wilkins, aftermarket amplifiers) are **not
present in this repository** and are explicitly `I`, never silently modified.

| # | Existing capability | Classification | Evidence / current state | Affected by proposals | Required regression / preservation test |
|---|---|---|---|---|---|
| 1 | Existing EQ / sound processing | **I (absent here)** | No EQ/DSP on MCU; `docs/audio-checklist.md:67` open; may exist in stock Android/DSP unverified | AIP-002, AIP-041 | Stock-vs-OpenFYT baseline capture on a real unit; `AIP-003` |
| 2 | Existing audio presets (OpenFYT settings/policy) | **U / E / T** | 412 B CRC `Settings`, 24 B `Policy`, 24 B `AudioOptions`, 4 × 512 B log (`store.c`, `core.h:111-126`); brand presets absent | AIP-009, AIP-023, AIP-032, AIP-035, AIP-044 | `preset_test.c`, `preset_test.py`, torn-write/CRC tests, Android backup/restore, Confirmation of stock import non-modification |
| 3 | Volume / gain control (G0..G3, source/call/reverse overrides) | **U / E / T** | `PF0`/`PF1` atomic pair (`board.c:81-90`), `audio_gain()` precedence (`audio.c:20-27`); direction/dB **unmeasured** | AIP-005, AIP-021, AIP-035 | `board_audio_test.py` all 16 transitions, `audio_compare_test.py`, `F4 0B/0C` round-trip, bench M1/M2 |
| 4 | Amplifier control (`01 00 56/57`, `LINE_AMP`, `POLICY_AMP_ALWAYS_ON`, 6.5 s / 4.5 s timing) | **U / O / E / T** | `audio.c:28-57`, `core.c:1959-2043`, `board.c:582`; `AMP_DELAY=6500`, `T_AMP_FREE=4500` | AIP-010, AIP-011, AIP-012, AIP-013, AIP-033, AIP-038, AIP-039 | `amp_gate`, `audio_boundaries`, `audio_regressions`, `audio_state`, stock `compare.py`, bench M7 |
| 5 | Speaker configurations / layouts | **I (absent here)** | No speaker-layout data or per-channel routing in repo | AIP-002, AIP-040, AIP-044, AIP-045 | Identify stock DSP/amp speaker map before any per-channel feature |
| 6 | Audio routing (18 source codes, call, reverse, idle source, `A0/A1/A2`, `AA 71`) | **U / T** | `core.c:615-712,1143-1200`, `specifications/head-unit.md:159-177`, `agent3-android-integration.md §3` | AIP-011, AIP-018, AIP-021, AIP-024, AIP-036 | `source_map`, `audio_regressions`, stock source-command comparator, delayed radio notification checks |
| 7 | Bluetooth functionality | **I (not in this repo)** | Owned by stock Android; only source codes and `BLINK_2161_V5.0_RELEASE` string (`docs/single-unit-runbook.md:24`) | AIP-002, AIP-036 | Live BT music/call/focus test on stock and OpenFYT |
| 8 | Navigation audio / reverse ducking | **A / I / T** | `POLICY_REV_MUTE` silences tones/nav (`docs/protocol.md:140`); companion foreground focus uses physical `dig_in` only (`ReverseDucking.java:37-66`) | AIP-024, AIP-036 | Live navigation + reverse focus test with music, pausing player, CAN/host reverse, disconnect |
| 9 | Telephone audio | **U / T** | Call command `01 00 1C`, `call_gain`, `18`/`1B` ignored during call (`core.c:677-684`, `specifications/head-unit.md:177`) | AIP-021, AIP-036 | Call entry/exit, delayed radio notification, call gain override, live call focus |
| 10 | Microphone functionality | **I (not in this repo)** | No mic routing or processing in repo | AIP-002, AIP-042 | Identify stock mic path before any calibration feature |
| 11 | Steering wheel controls (18 keys, learning, macros) | **U / O / T** | `core.c`, `core_test.c`, `feature_test.c`/`.py`; L6315 known gaps (`docs/user-guide.md:97-108`) | AIP-014, AIP-019, AIP-027, AIP-030 | `core_test.c`, `feature_test.py`, L6315 platform tests |
| 12 | MCU integration / host link (`88 55` framing, `F0`-`F6`, heartbeat, suspend/wake) | **U / O / T** | `core.c:99-111,997-1007,1258-1288`, `docs/protocol.md`, `specifications/head-unit.md:76-123` | AIP-012, AIP-013, AIP-015, AIP-017, AIP-019, AIP-020, AIP-022, AIP-030, AIP-032 | 114/114 `scenario_test.py`, `bus_test.py`, `control_test.py`, `CompanionTests.java`, prefix-preserve `F2`/`F4` |
| 13 | Vehicle-specific configurations (CAN rules, `F5`, `VEH_REVERSE`, `F1 06`) | **A / E / T** | `core.h:63-81`, `core.c:1042-1106,1607-1650,1889-1956`; 5 s `F1 06` lease; manual-only at HEAD | AIP-004, AIP-024, AIP-044, AIP-045 | `can.txt`, `F5 06` rule tests, vehicle CAN capture; no shared signal-path assumption |
| 14 | OEM amplifier compatibility (generic) | **U / A / T** | Only one modeled stock `2026.07.21` E60 baseline; companion "Factory amplifier" starting point (`AudioData.java:77-99`) | AIP-003, AIP-005, AIP-011, AIP-044 | Stock-referenced `audio_compare_test.py` + bench M1-M10 |
| 15 | Harman Kardon / Bowers & Wilkins / aftermarket OEM configurations | **I (absent here)** | Zero identifiers/profiles/CAN decoders/gain tables in tree | AIP-002, AIP-045 | **BLOCKED** until per-brand evidence; never assume identical signal paths |
| 16 | Buzzer, IR, antenna and backup/reverse camera interlocks | **U / E / T** | `PA12`/`PA11` shared `TIM6` bypass mute (`board.c:152-178,650-653,849-861`); `PB7` antenna 3.1 s (`specifications/head-unit.md:55`) | AIP-005, AIP-006, AIP-011, AIP-027 | `board_audio_test.py`, `scenarios/audio.txt`, shared-timer bench, flash interference bench |

## Interactions requiring explicit regression caution

- **Poll-free amp timers vs repeated `F2` queries:** checklist item 05 explicitly requires
  polling while AMP is off not to rearm `amp_at` (verified by Agent 6); any `AIP-013`/
  `AIP-032` diagnostic change must preserve this.
- **PA13 debug window:** first 10 s PA13 is SWD AF + weak pull-up; `T_MUTE_PIN=10055`.
  Never drive PA13 earlier or remove the bootloader SWD restoration (`board.c:303-306`).
- **Default-zero policy:** all new timings and `ext_amp_enable` flags must default to 0
  (stock-equivalent); opt-in only after AIP-004/005 identity and bench validation.
- **L6315 divergence:** high-supply sound cut ≥168 / recover ≤162 and no stock import
  (`power_mgr.c:184,239,255-261`, `import.c:116`) — do not apply L7870 audio profiles to it.
