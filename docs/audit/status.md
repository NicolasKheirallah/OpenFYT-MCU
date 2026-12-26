# Audit status

Checked against the working tree on top of f952298, 2026-12-26. "Simulated" means the synthetic acceptance case is covered by an automated test. It is never evidence about a physical board. The [MCU](mcu.md) and [specification](specification.md) reviews describe the earlier baseline.

| Items | Status | Where |
|---|---|---|
| S02, S04, S05, M01, M02, M06 | Done for the parking model | Trace profile 1, model_try, trace and model tests |
| S07, M05 | Done. Typed results in C, on the CLI and through JNI. | model.h, diff test, ModelChecks |
| M12 | Done. A shortened export carries a checkpoint and replays from it. Damaged ones are refused. | OpenFyt.java, ModelChecks |
| M04, M07, S17 | Done for the replacement controller: timestamped scenarios with ordering rules, run by the desktop and through JNI with identical output. The parking model keeps its single fixture. | [Scenarios](../../target/n32g031/scenarios/README.md) |
| S01, S03, S06, M11 | Done for traces: published schema, exact 64-bit strings, source and gaps checked, bad examples refused, typed JNI errors. Legacy snapshots keep their unversioned form. | [Schema](../../specifications/trace-1.schema.json), trace_check.py |
| M03 | Done. A trace is one session. What a controller restart keeps is listed. | [HU specification](../../specifications/head-unit.md#restart) |
| M08, M09 | Partial. Sanitizer, debug, release and emulator jobs are defined. The workflow has not run yet, and GCC was unavailable locally. | .github/workflows/test.yml |
| M10, M28 | Emulator only. Startup, linker layout and size reporting for a virtual Cortex-M0. | prototype/virtual |
| M15 | Model revision and source digests are inside the APK. Clean rebuild and device tests are open. | McuDesk/native/build.sh |
| M17, M18, M20, M22, M23, M25 | Simulated | supervisor, input, link, controller |
| M19, M21 | Partial. Wakes are counted, but there is one wake source. The replacement reports a reset cause and is restarted in every phase. | controller |
| M24, S27 | Simulated. Physical wear, retention and driver are open. | [POL-001](../../specifications/policy.md) |
| M26 | Done for parking traces | prototype/tools/trace_diff.py |
| M31, M33, M37, M38, M40 | Portable logic only. No watchdog, interrupts, UART, storage driver or measured limits. | prototype/runtime |
| M13, M14, M16 | Open. Need Android device tests. | |
| M27, M29, M30, M32, M34–36, M39, M41, M42 | Blocked on an identified board, measurements and a proven recovery route | [Observation plan](../legacy-observation-plan.md) |
| S08–S26, S28–S34 | Open. Need observations and review. | |

## Replacement application

The [N32G031 application](../../target/n32g031/README.md) covers more of these items in a machine model: startup and linker layout (M10, M28), watchdog, interrupts, UART, flash driver and measured stack (M31, M33, M37, M38, M40), and reset cause and fault counts (M21). It exists in addition to the synthetic runtime and does not use its supervisor or controller. It has never run on a board, so every item marked blocked stays blocked.

| Check | Result on 2026-12-26 |
|---|---|
| Compared with one original image | All scenarios in compare.py. All the same except the accepted differences in the [specification](../../specifications/head-unit.md) |
| Install, use, go back, interrupted installation, failing image | Passed in the model |
| Start-up CRC-32 integrity check, one-time stock settings import, trial mode | Passed in host C tests (with ASan/UBSan) and machine model |
| Damaged and random input with sanitizers, power loss while saving | Passed |
| Android screen, CI workflow, GCC | Not run |
| Physical board | Not run |

No spare board will be used, so every physical step concerns the only unit and follows the [single-unit runbook](../single-unit-runbook.md). The next steps are its read-only stages: collect the matching original files, identify the board and record the serial link.

**Baseline.** The available unit reports an older original build than the one used for comparison. The owner decided on 2026-12-26 to use the newest original build as the baseline, as an update of the older one. That the newer build suits this unit is assumed, not verified: its version text carries a tag that the unit's does not. The plan is therefore to bring the unit to that original build through the normal update route first, check every function, and only then consider the replacement. There is no image of the older build to go back to.

**Older original builds, compared in the model on 2026-12-26.** Each older build was run against the baseline build in the 86 scenarios. No build as old as the unit's was available.

| Older build | Scenarios that differ | Supply reading in the model |
|---|---|---|
| 2026.06.08 | 1 (timing) | full scale |
| 2026.01.22 | 10 | 110 of 255 |
| 2025.10.10 | 12 | 110 of 255 |

- After a suspend, both 2025.10.10 and 2026.01.22 switch PC14 off about 10 s earlier than the baseline (20.5 s, not 30.5 s, in the plain case).
- Both treat a high supply reading as bad and turn the panel and sound lines off. 2025.10.10 still accepts 166 of 255, and both reject 170. The baseline accepts every reading tested up to 250. At full scale 32 scenarios differed for 2025.10.10, mostly for this reason. The voltage behind these readings has not been measured.
- The remaining differences concern low supply, the fan output, knob frames (2025.10.10 only) and ignition returning during shutdown.

So the baseline is not behaviorally identical to older builds. Check sleep, wake and supply behavior after an official update.

**Android.** The unit's Android system and app package are from October 2024, for a 1280x720 display. The Android service studied for this project comes from a 2026 package for 2000x1200. What the unit's own service sends, including the frames that would confirm a trial, is unverified.
