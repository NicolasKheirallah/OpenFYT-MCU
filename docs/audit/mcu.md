# OpenFYT MCU engineering audit

> Historical: this reviews f952298, before the N32G031 application existed. See [status](status.md) for the current state.
Reviewed reference commit f952298 and the local MCU Desk 0.3 integration. This is a review of the available source and synthetic tests. The project produces a host executable and native Android simulation library. It has no controller target. There is no basis yet for a firmware completion percentage, flash headroom claim or deployment date.

## What to preserve

- [Portable model](../../prototype/src/model.c) has no platform calls, dynamic allocation or hidden global clock. Explicit time makes a one-hour simulated wait as cheap as a short one.
- [CLI](../../prototype/src/main.c) checks decimal overflow and distinguishes rejected input. The [parking example](../../prototype/examples/parking.txt) is small enough to inspect by hand.
- [Transition tests](../../prototype/tests/model_test.c) cover exact expiry, zero intervals, repeated off and arithmetic rejection. [Replay tests](../../prototype/tests/replay.cmake) compare an entire trace against a fixture.
- MCU Desk compiles the same model. Desktop and JNI agreement checks serialization and adapter behavior. Both execute the same C logic, so a shared logic mistake can pass both.
- [Provenance](../provenance.md) already distinguishes the reference prototype from a future independent implementation. Keep this separation.

## P0 · Improve the host prototype first

| ID | Finding and source | Proposed improvement and completion test |
|---|---|---|
| M01 | model.c, advance consumes up to two deadlines without reporting intermediate states. A 6-second jump can conceal the whole sleeping phase. | Emit an ordered, bounded transition list alongside the existing snapshot. Test exact times, cause, zero-duration ties and equivalence of one wait versus split waits. |
| M02 | model.h exposes mutable phase, timers and counters. model_apply assumes internally consistent input. A caller can supply a sleeping state with zero remaining time. | Define state invariants or make the state private. Validate imported state and prove failure leaves the prior state unchanged. |
| M03 | Global time, policy, transition state and counters are combined. No reset/resume semantics beyond constructing a new model. | Separate policy from session history. Add explicit session reset with a documented retention matrix and identity change. |
| M04 | The model accepts only ignition on, off and advance. No causality, simultaneous input or scheduling contract. | Add a timestamped scenario runner with stable tie-breaking, explicit virtual clock and per-step expected assertions. Test two distinct inputs at one timestamp. |
| M05 | model_apply returns one Boolean failure. CLI and app diagnostics cannot reliably say why an input failed. | Add typed result codes with stable text and rejected-event tests. Keep current CLI behavior as a compatibility adapter. |
| M06 | main.c uses an 80-byte buffer, strips CR after reading, and accepts a final unterminated line. The precise grammar is implicit. | Implement S02 and test line-length boundaries and input/output failures. Preserve successful prefixes on a late invalid command. |
| M07 | CLI output, Java JSON and Java scenario arrays are maintained separately. Only the single parking fixture is compared end to end. | Version schema and scenario inputs. Consume shared fixtures from both runners. Check semantic fields and check byte stability separately where promised. |
| M08 | Current CTest has two entries. Missing long mixed sequences, time partition equivalence, counter saturation, malformed state, reset, interrupted playback and dropped-history cases. | Add independent-oracle regressions, deterministic seeds, failure minimization and explicit coverage of every accepted/rejected event class. The audit probe is a starting point. |
| M09 | GitHub workflow builds Linux Release with GCC and Clang. It does not execute the external Desk build or test runtime behavior on Android. | Add a host sanitizer job, debug/release runs, package contract tests, toolchain record and Android integration job in the app workspace. Publish logs keyed to both revisions. |
| M10 | The CMake production model and the CLI are desktop artifacts. Cross-target assumptions are undocumented. | Keep host tests self-contained with one command. Add a separate portability build later with size reporting. Never present a passing host build as a target binary. |

## P0 · MCU Desk integration boundary

Files below are in the companion project, outside this checkout.

| ID | Finding | Proposed improvement and completion test |
|---|---|---|
| M11 | native/bridge.c maps the seven fields of a Java long array by position. OpenFyt.java duplicates phase ordinals. The upper half of the C time range is unavailable. | Version the ABI, give field and event IDs stable definitions, check lengths and domain, and exercise each phase and limit. Reject invalid imports without partial state changes. |
| M12 | OpenFyt.java trims the oldest snapshot after 2,000 entries. The display retains 40. Export lacks a dropped count, policy, source or input events. | Carry a replayable checkpoint and session metadata. At 2,010 steps report 10 discarded records and prove replay from the first retained state. |
| M13 | Lab.java uses fixed 1 s and 5 s intervals. Playback ticks every 850 ms of wall time while virtual time changes by different amounts. It stops on backgrounding. | Show policy and virtual time explicitly. Label partial exports and allow reproducible restart. Test switching tabs and backgrounding at each of seven steps. |
| M14 | Desk.java separately maintains demo, live and simulation state. Recorder and FYT callbacks have asynchronous lifecycle boundaries. | Instrument switching between sources during binding, recording startup, export and callback delivery. Assert zero simulated entries in live logs and zero device-setting calls from the simulator. |
| M15 | native/build.sh uses a sibling path and Darwin toolchain. The APK embeds a model without a visible source revision. | Record the model revision, modified-tree status and build tool versions. Verify the same archive can be rebuilt in a clean environment. Add device smoke tests for loading and export. |
| M16 | The live journal estimates Android sleep from elapsed and uptime deltas. A virtual sleeping phase is a model decision. Neither establishes controller current draw. | Display separate timelines with provenance, time alignment error and no-data intervals. Validate against an external measurement before assigning a physical interpretation. |

## P1 · Missing behavior in the next simulator

Develop these as optional scenarios in the reference project. Do not silently change the current four-phase fixture.

| ID | Capability | First acceptance case |
|---|---|---|
| M17 | Host lifecycle independent of ignition | Host starts late, restarts while active and never becomes ready. Distinguish each from a controller cold start. |
| M18 | Suspend request, acknowledgement, cancellation and timeout | Restore ignition while suspend is pending, then deliver a stale acknowledgement. Verify the earlier transaction cannot decide the new session. |
| M19 | Wake attribution and repeated wake requests | Record multiple candidates, rejected events and unknown cause. Count a resolved wake once. |
| M20 | Input filtering and competing deadlines | Replay a burst of repeated and alternating inputs on both sides of a deadline. Use a documented ordering rule. |
| M21 | Reset, unexpected power loss and fault history | Restart during each phase. Record the last confirmed state and distinguish missing evidence from a normal exit. |
| M22 | Diagnostic counters and bounded event queue | Fill the queue, record loss, preserve a useful last-known state and show the overflow in the export. |
| M23 | Simulated communication faults | Delay, duplicate, omit and reorder synthetic reports. Verify freshness, timeout, reconnection and no unintended repeated action. |
| M24 | Configuration simulator | Test invalid value, incompatible schema, interrupted commit and rollback to the last valid settings. |
| M25 | Time-source abstraction | Cross a narrow counter boundary, pause one clock, restart another and simulate long idle intervals. Compare a wide reference clock with target-style deltas. |
| M26 | Diagnostic comparison tooling | Compare two traces by input sequence, phase transitions, effective times and tolerances. Identify first divergence with context instead of only a file diff. |

## Target implementation inventory

These components are absent from this repository. A future independent team needs approved behavioral requirements before claiming compatibility. Prototype design ideas are not a handoff package.

| ID | Missing capability | Required evidence before claiming it works |
|---|---|---|
| M27 | Verified board support and revision selection | Named board inventory, supported peripherals, unknown-board behavior and controlled fixture. |
| M28 | Target compiler, startup, interrupt vectors, linker layout and runtime initialization | Reviewed build identity, map and reserved-region checks. Document alignment, stack, startup defaults and reset behavior. |
| M29 | Clocks, tick source, low-power timekeeping and wake sources | Measured timing, drift, overflow and resumed time across each supported mode. |
| M30 | Hardware abstraction for pins, inputs, outputs, analog samples and timers | Ownership, polarity, initialization and unsupported-feature behavior verified per board. |
| M31 | Event scheduling, interrupt boundaries and watchdog | Worst-case latency, queue capacity, stack high-water measurements, no stalled task hidden by unconditional watchdog servicing. |
| M32 | Power supervisor and retained state | Measured rails, timing, current and wake behavior on the one available unit, on a bench, under normal and interrupted sequences. |
| M33 | Host transport and versioned protocol adapter | Independent bidirectional captures, bounded parser and buffering, reconnect and gap tests, operation-by-operation evidence. |
| M34 | Keys, encoders, learning and calibration | Verify press/release, repeat and hold without duplicating vehicle-adapter actions. Preserve learned settings across resets. |
| M35 | Display, illumination and camera coordination | Compare physical and host-visible behavior during cold boot, rapid direction changes, sleep cancellation and resume. |
| M36 | Audio and peripheral power coordination | Establish output ownership first. Compare mute, readiness and amplifier timing on supported hardware. |
| M37 | Persistent settings and diagnostics | Document storage limits, defaults, interrupted-write recovery, migration, reset scope and measured write rate. |
| M38 | Health, reset reasons and degraded operation | Distinguish observed causes, inferred causes and unknowns. Test lost input, host outage and repeated restart without treating unknown as healthy. |
| M39 | Maintenance, release identity and recovery | Establish image compatibility, independent restoration and retained device settings on the one available unit, in the stages of the [runbook](../single-unit-runbook.md). Distribution files alone do not prove recovery. |
| M40 | Resource budget and engineering limits | Compiler map, worst-case RAM, stack margin, event latency, buffer loss, energy and endurance measurements. Estimate tables cannot substitute. |
| M41 | Hardware-in-the-loop acceptance and regression | Controlled baseline, fixture version, repeated identical scenarios, capture artifacts, tolerances and explicit pass/fail for supported functions. |
| M42 | Independent release governance | Reviewed input register, reproducible artifact inventory, dependency licenses, documented unsupported variants and recovery evidence. |

## Keep scope narrow

Keep visualization, historical analytics, vehicle naming and user preferences on the host. A vehicle adapter may own the original signal. Verify that path before assigning the controller responsibility. A controller needs an actual sensor to measure a physical quantity. Avoid making a new controller, extra interfaces or a full vehicle decoder prerequisites for proving the simulator.

The next useful deliverable is a reproducible answer to **what happened between two snapshots?** The next hardware milestone is a repeatable, time-aligned stock observation. Treat them as separate deliverables.
