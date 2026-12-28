# DSP, Amplifier & Audio Systems Engineering Audit — 2026-12-28

**Investigation and proposal phase only. No production source file, firmware image, DSP
configuration, EQ setting, gain default, AudioPolicy, MCU command or CAN behavior was modified.**
All artifacts below are documentation; specialist notes live in `../audio-investigation/`.

## Central finding

OpenFYT-MCU is an **audio control plane**, not an audio signal processor. The N32G031
(Cortex-M0, 48 MHz, no FPU, 64 KiB flash / 8 KiB SRAM) carries no PCM samples, has no
I2S/TDM/SPI/I2C/DAC audio peripheral enabled, and contains no EQ, crossover, filter,
delay, compressor, limiter or FIR code in source or built binaries. It controls an
external, currently unidentified amplifier through GPIO lines (`PB6`, `PA13`, `PB13`,
`PB7`, `PF0`/`PF1`) and a 115200 8N1 serial link to the stock FYT Android host.
The codec/DSP, amplifier IC, Android Audio HAL and vendor audio policy are **outside
this repository** and remain unidentified pending physical/device discovery
(the unchecked `docs/audio-checklist.md:67` open item).

## Consolidated deliverables

1. [Executive Engineering Report](01-executive-engineering-report.md) — architecture verdict, systemic root causes, conflict resolution, engineering health scorecard, approval gate
2. [Audio Architecture Map](02-audio-architecture-map.md) — complete signal-flow diagram and every control/configuration/software component with file:line
3. [DSP Capability Inventory](03-dsp-capability-inventory.md) — every requested DSP feature, status, computational reality check, extension path
4. [Amplifier Hardware & Software Inventory](04-amplifier-hardware-software-inventory.md) — GPIO/state/gain/protection inventory and per-model unknown register
5. [Android Audio Integration Report](05-android-audio-integration-report.md) — protocol catalog, source map, companion app, absence determination
6. [Audio Quality & Signal Integrity Report](06-audio-quality-signal-integrity-report.md) — gain staging, 12 symptom classes × 5 evidence tiers, measurement plan
7. [Reverse Engineering Report](07-reverse-engineering-report.md) — binary/ELF/CRC findings, byte-level schemas, stock baseline, protocol maps, unknowns
8. [Improvement Backlog](08-improvement-backlog.md) — 45 canonical proposals `AIP-001`..`AIP-045` with full register, plus 96-ID specialist crosswalk
9. [Feature Preservation Matrix](09-feature-preservation-matrix.md) — 16 existing capabilities and regression obligations
10. [Implementation Roadmap](10-implementation-roadmap.md) — phases, dependencies, safe vs hardware-gated work, physical test gates
11. [Vendor Android Evidence & AIP-001 Baseline](11-vendor-android-evidence.md) — Step 2A read-only vendor corpus anchors, HAL/DSP/app-layer findings, explicit caveats, and authoritative HEAD `72bb4d6` baseline

## Specialist investigation notes (independent evidence)

| Agent | Scope | Note |
|---|---|---|
| 1 | DSP architecture & signal processing | [agent1-dsp-architecture.md](../audio-investigation/agent1-dsp-architecture.md) (456 lines) |
| 2 | Amplifier & hardware integration | [agent2-amplifier-integration.md](../audio-investigation/agent2-amplifier-integration.md) (531 lines) |
| 3 | Audio routing & Android integration | [agent3-android-integration.md](../audio-investigation/agent3-android-integration.md) (419 lines) |
| 4 | Audio quality & acoustic engineering | [agent4-audio-quality.md](../audio-investigation/agent4-audio-quality.md) (464 lines) |
| 5 | Audio firmware & reverse engineering | [agent5-reverse-engineering.md](../audio-investigation/agent5-reverse-engineering.md) (506 lines) |
| 6 | Performance, latency & resources | [agent6-performance.md](../audio-investigation/agent6-performance.md) (380 lines) |
| 7 | Reliability & concurrency | [agent7-reliability.md](../audio-investigation/agent7-reliability.md) (671 lines) |
| 8 | Advanced features & architecture | [agent8-advanced-features.md](../audio-investigation/agent8-advanced-features.md) (244 lines) |
| 9 | System integration & compatibility | [agent9-compatibility.md](../audio-investigation/agent9-compatibility.md) (440 lines) |

## Status

**STOP — awaiting explicit approval of individual `AIP-xxx` proposal IDs or implementation
phases.** Approval of this investigation does not authorize implementation.
