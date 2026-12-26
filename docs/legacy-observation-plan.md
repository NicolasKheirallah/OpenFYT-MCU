# What we need to learn from the original controller

Reference research plan for the OpenFYT team. This is a list of questions, not an approved hardware specification. The [provenance policy](provenance.md) applies. Keep raw captures, disassembly, private observations and vendor identifiers in the research workspace. The research register uses the same RE identifiers.

## First compatibility target

For one documented board, host build and accessory set, identify the minimum external behavior needed for normal startup, controls, shutdown and resume. Distinguish the controller from the host, external adapter and attached peripherals. A replaceable behavior needs a documented stimulus, preconditions, visible result, timing bounds and failure behavior. We do not need a reconstruction of private implementation details.

| Order | Work package | Question to settle | Deliverable | Audit links |
|---|---|---|---|---|
| 1 | RE01 Identity | Which hardware and software combination is being observed? | Revision and capability manifest, unknown variants excluded | S08, M27 |
| 1 | RE02 Recovery | What state must survive a replacement and how is recovery independently demonstrated? | Preservation inventory and verified backup and documented restore result on the one available unit, following the [runbook](single-unit-runbook.md) | S16, M39 |
| 1 | RE03 Signal ownership | Which component drives each signal at reset, in operation and while parked? | Annotated interface matrix with measured defaults and unresolved pins | S09, S15, M30 |
| 1 | RE04 Measurement | Can the host, controller, physical outputs and power measurements be aligned? | Clock alignment, uncertainty, gap log and observer-effect comparison | S11–14, M16 |
| 2 | RE05 Startup | What happens from power-on to usable display, camera, audio and controls? | Cold-start versus retained-resume timeline | S16–18, M17 |
| 2 | RE06 Link | Who talks first, when, in which direction, and how is a session recovered? | Directional session trace and reconnect contract | S21, M33 |
| 2 | RE07 Behavior catalog | Which reports are spontaneous, cached, requested, acknowledged or repeated? | Message-to-observable-effect matrix with confidence per field | S14, S22, M23 |
| 2 | RE08 Shutdown | How are ignition loss, cancellation, sleep entry and eventual power-off distinguished? | State and deadline table with measured output changes | S17–20, M18 |
| 2 | RE09 Wake | Which triggers actually wake the controller, host or accessories? | Trigger, inhibition and repeated-wake evidence | S19, M19 |
| 3 | RE10 Controls | Where are physical, learned and adapter-originated actions generated? | Input owner, press, hold, repeat, release and retention table | S23, M34 |
| 3 | RE11 Visual outputs | Who arbitrates illumination, display and reverse camera? | Visible-output sequence for startup, wake and cancellation | S24, M35 |
| 3 | RE12 Audio | Which device owns mute, readiness and amplifier timing? | Measured ordering and delay envelopes across power transitions | S25, M36 |
| 3 | RE13 External adapter | Which vehicle functions bypass the controller? | Feature path per adapter profile and host callback | S26, M27 |
| 3 | RE14 Settings | Which settings survive each reset, where are they owned and when do they take effect? | Settings lifecycle and readback matrix | S27, M37 |
| 3 | RE15 Time and peripherals | Which clocks, optional sensors and peripheral links are actually exposed? | Timebase measurements, supported ranges, explicitly absent or unknown features | S31–34, M29 |
| 4 | RE16 Failure handling | What can observers distinguish about reset, missing data and degraded operation? | Failure traces and observable recovery criteria | S28, M38 |
| 4 | RE17 Maintenance | What version, authorization, compatibility and restoration behavior must be preserved? | Maintenance boundary and evidence of recovery capability | S29–30, M39 |
| 4 | RE18 Regression | What is the smallest repeatable demonstration that the original functions still work? | Comparison matrix by revision, scenario and supported feature | S10–11, M41–42 |

## Evidence decision

1. Record the observed inputs, exact starting state, output path, timing reference, repeat count, tolerance and at least one alternative explanation.
2. Test the alternative. For example, a screen going dark can be a display-only change. Compare independent supply current and host activity before labeling it sleep.
3. Distinguish observed, inferred, unknown, contradicted and out of scope. An event absent in one capture window remains unobserved. Reopen findings when the variant changes.
4. Obtain review of observable claims, permissible sources and redactions. Track reviewer, digest and decision separately. A measured finding has no automatic handoff approval.

## What can proceed without hardware

Exercise synthetic host delays, competing deadlines, interruptions, dropped observations and trace truncation. Keep expected behavior labeled proposed until matched to evidence. Never promote simulator defaults to board limits.

## First review packet

Request RE01 and RE04 plus one RE05 cold start, RE08 cancellation and RE09 wake on the same baseline. Include one table of observed event order, a list of unmeasured intervals and a decision on which actions belong outside the controller. An incomplete packet can inform the next observation. It cannot certify replacement compatibility.
