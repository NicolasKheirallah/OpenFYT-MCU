# Deliverable 10 — Implementation Roadmap (PROPOSED, NOT AUTHORIZED)

**This roadmap is a plan only. No phase may begin without explicit approval of its
individual `AIP-xxx` IDs.** Approval of the investigation does not authorize implementation.

## 1. Phasing principle

Discovery and truth gates precede behavior changes; software-only correctness fixes
precede hardware-gated features; every new firmware feature is gated on flash headroom
(3,928 B at HEAD `72bb4d6`) and stock-equivalent defaults. No acoustic or hardware
capability claim is accepted without the physical measurements defined in Deliverable 6.

## 2. Phases, dependencies and approval boundaries

| Phase | Goal | Proposal IDs | Dependencies | Safe / risk class | Exit criteria |
|---|---|---|---|---|---|
| **0A — Baseline & evidence hygiene** (independent, safe) | Establish authoritative numbers and eliminate stale conclusions | `AIP-001`, `AIP-003`, `AIP-009`, `AIP-031`, `AIP-037` | None | **Safe** (build, test, docs only; no behavior change) | Fresh HEAD build published; stale artifacts labeled; golden vectors and CI flash/stack guard pass |
| **0B — Physical discovery gates** (read-only bench/device) | Identify codec/DSP/amplifier and measure electrical/acoustic baseline | `AIP-002`, `AIP-004`, `AIP-005`, `AIP-006`, `AIP-007`, `AIP-008` | 0A; runbook authorization + stock backup | **Read-only / bench** (no production change; follow `docs/single-unit-runbook.md` and `docs/audio-board-validation.md`) | Signed board identity, gain/polarity/pop truth table, M1-M10 stock-referenced measurements, verified capability record |
| **1A — Control-plane correctness** (software-verifiable) | Eliminate gating divergence, sequencing gaps and wrap/concurrency hazards | `AIP-010`, `AIP-011`, `AIP-012`, `AIP-013`, `AIP-014`, `AIP-015`, `AIP-016`, `AIP-017`, `AIP-018`, `AIP-019`, `AIP-020` | 0A; hardware thresholds in 0B for `AIP-016`/`AIP-011` | **Mostly safe** (default 0 preserves stock pin timing; `AIP-016`/`017` opt-in) | 114/114 scenarios, `audio_compare_test.py` 3/3, `audio_regressions`/`audio_boundaries`, `board_audio_test.py` on fresh image, zero stock diffs |
| **1B — Android companion correctness** (software-verifiable) | Stale-reply immunity, coalesced transactions, effective-reverse focus | `AIP-022`, `AIP-023`, `AIP-024`, `AIP-025` | 0A; `AIP-006`/`AIP-008` for live focus validation | **Safe** (companion only; no stream-volume writes) | `CompanionTests.java`, live focus matrix across players/calls/BT/disconnect |
| **2A — Safe optimizations** (no audible behavior change) | Reduce CPU, stack peaks and jitter | `AIP-026`, `AIP-027`, `AIP-028`, `AIP-029`, `AIP-030` | 0A, 1A; `AIP-028` bench-gated by 0B | **Low risk** (bit-exact pin decisions; `AIP-028`/`029` after 0B) | Unicorn instruction-count and stack high-water before/after, full `scenario_test.py`, torn-write tests |
| **3A — Capability and profile foundation** (architecture) | Versioned capability descriptor and `F7` extension seam | `AIP-032`, `AIP-033`, `AIP-034`, `AIP-035`, `AIP-036`, `AIP-044` | 0B for verified bits; `AIP-037` passed | **Medium** (new protocol must widen `heard_in()` to `0xF7` and `FEATURE_BITS`; trial-liveness test mandatory) | `--without audio-ext` build, prefix-preserved `F0`-`F4`, trial-mode liveness with `F7`, unknown = stock-equivalent |
| **3B — Hardware-gated amplifier/DSP extensions** | Real amplifier health and external amp/DSP control | `AIP-038`, `AIP-039`, `AIP-040`, `AIP-043` | 0B verified interface + datasheet; 3A; `AIP-037` | **High** (default disabled; mute-first armed writes; readback+rollback) | Bus captures, fault injection, stock-identical default with `ext_amp_enable=0`, external device bench |
| **4 — Vendor/external DSP acoustic realization** | EQ, FIR, crossovers, time alignment, phase, dynamics, calibration | `AIP-041`, `AIP-042` | 0B codec/DSP identity; 3A profiles; 3B where external | **Very high** (executes in vendor Android DSP or external hardware, never on N32G031) | M1-M11 stock-referenced acoustic deltas, level-matched ABX, ≥3 installations |
| **5 — Brand-specific certification** | Harman Kardon / B&W / OEM / aftermarket profiles | `AIP-045` | 0B per-brand evidence + 3A/3B | **BLOCKED** (no evidence in tree) | Per-brand stock baseline, CAN/gain/speaker map, physical vehicle sign-off |

## 3. Safe optimizations vs higher-risk changes

| Class | Proposals | Why |
|---|---|---|
| **Safe, independently implementable after 0A** | `AIP-001`, `AIP-003`, `AIP-009`, `AIP-010`, `AIP-012`, `AIP-013`, `AIP-014`, `AIP-018`, `AIP-020`, `AIP-022`, `AIP-023`, `AIP-025`, `AIP-026`, `AIP-029`, `AIP-030`, `AIP-031`, `AIP-037` | Software-verifiable in host simulator / JVM tests; stock defaults unchanged; no new hardware assumptions |
| **Safe only with bench/gated thresholds** | `AIP-005`, `AIP-006`, `AIP-011`, `AIP-015`, `AIP-016`, `AIP-017`, `AIP-019`, `AIP-021`, `AIP-027`, `AIP-028` | Pin timing, ADC stall threshold, gain blanking or cached GPIO writes require physical confirmation |
| **Foundational / protocol-risk** | `AIP-032`, `AIP-033`, `AIP-034`, `AIP-035`, `AIP-036`, `AIP-044` | Wire-format and profile-schema changes; must preserve `F0`-`F4` prefix readers and trial liveness |
| **Hardware-dependent / high risk** | `AIP-002`, `AIP-004`, `AIP-007`, `AIP-008`, `AIP-038`, `AIP-039`, `AIP-040`, `AIP-041`, `AIP-042`, `AIP-043`, `AIP-045` | Require physical board, amplifier, codec/DSP or vendor-image evidence; **default off / BLOCKED** until verified |

## 4. Physical audio testing required before approval of acoustic claims

1. **Stock baseline first** on the same fixture as OpenFYT (`docs/single-unit-runbook.md`
   Stages 0-7, `docs/audio-board-validation.md`).
2. **Electrical:** PB6/PA13/PB13/PB7/PF0/PF1 polarity, released-pin bias, PA13 weak-pull
   sufficiency, sleep current, gain-code direction/ΔdB and 1↔2 skew, amp turn-on/off
   transients, supply ripple/PSRR and ground topology (`AIP-005`).
3. **Acoustic (M1-M11):** gain/clipping, THD+N, SNR, frequency response, channel
   separation, polarity, impulse/pop, command-to-audio latency loopback, supply ripple,
   ≥60 min soak, level-matched ABX last (`AIP-006`).
4. **Amplifier protection:** verified fault/temperature/current interface before any
   protection or diagnostic feature (`AIP-007`, `AIP-038`).
5. **Lifecycle:** all 18 scenarios physically exercised, cold/warm/rapid ignition,
   Android/MCU restarts, updater handover, low voltage, thermal, suspend/resume
   (`AIP-008`).
6. **Android:** live audio focus with music, navigation, calls, players that pause,
   manual volume changes, focus denial, USB detach during writes (`AIP-024`, `AIP-036`).

## 5. Dependency graph (critical paths)

```mermaid
flowchart LR
    A0["0A: AIP-001/003/009/031/037"] --> A1["1A: AIP-010..020"]
    A0 --> B1["1B: AIP-022..025"]
    A1 --> A2["2A: AIP-026..030"]
    A0 --> B0["0B: AIP-002/004/005/006/007/008"]
    B0 --> A1
    B0 --> A3["3A: AIP-032..036,044"]
    A0 --> A3
    B0 --> A3B["3B: AIP-038..040,043"]
    A3 --> A3B
    A3B --> P4["4: AIP-041/042"]
    B0 --> P5["5: AIP-045 BLOCKED"]
    A3 --> P5
```

**Hard gate:** `AIP-037` (flash budget) is prerequisite to every firmware feature in 3A/3B.
**Hard gate:** `AIP-002` (codec/DSP/amp identity) is prerequisite to every DSP, amplifier
health, external control and brand-profile proposal.

## 6. STOP — approval gate

This investigation is complete. **No proposal has been implemented.** All 45 canonical
proposals in `08-improvement-backlog.md` await explicit approval of individual `AIP-xxx`
IDs or a roadmap phase before any source, firmware, configuration or hardware change.
