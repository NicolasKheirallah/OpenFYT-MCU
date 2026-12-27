# OpenFYT Specification gap audit

> Historical: this reviews f952298, before the N32G031 application existed. See [status](status.md) for the current state.
Baseline f952298. Scope is the reference project. This review is a planning document. It has no independent approval and must stay on the reference side under [the provenance policy](../provenance.md).

The sole tracked specification, [PWR-001](../../specifications/power.md), describes an ASCII host simulator and its four phases. No separate OpenFYT Specification checkout was found alongside the MCU project. There is no approved board, controller interoperability contract or release baseline. A passing simulator test establishes conformance only within this small synthetic domain.

## Three different questions to answer

1. **What does the synthetic model promise?** Specify it tightly enough that different clients can replay the same session.
2. **What does a named physical product do?** Record observed behavior per board, software version, accessory set and operating conditions. Keep ambiguous behavior explicitly unknown.
3. **What should a future implementation do?** Make intentional differences visible as proposed policy. A desirable behavior or a simulator default is not evidence that a shipped product behaves that way.

Use separate IDs, versions and approval status for these three kinds of statement. Every requirement should point to a check, an owner, evidence and a disposition. A single flat list cannot convey whether a requirement applies to a host build or physical hardware.

## Findings demonstrated now

| ID | Evidence and consequence | Closure test |
|---|---|---|
| S01 | The power draft mentions durations through 2⁶⁴−1. The desktop accepts 2⁶³ ms. MCU Desk uses signed Java longs. JSON tools using floating-point numbers can also lose integer precision. | Define a common exact domain, larger desktop-only profile and representation. Round-trip 2⁵³±1 and both signed and unsigned boundaries or reject explicitly. |
| S02 | A 79-byte command ending in LF succeeds. Adding CR before LF fails because the parser counts CR before stripping it. The draft gives no line limit, leading-zero rule or terminator grammar. | Specify byte length excluding the selected terminator. Test LF, CRLF, EOF, whitespace, blank lines, NUL, overlong input and invalid options. |
| S03 | The draft describes snapshots in prose. No versioned schema defines field types, enum stability, unknown fields, nullability or incompatible changes. | Freeze the five-field v1 example, publish valid and invalid examples, validate both producers and reject unknown major versions before replay. |
| S04 | Two commands, on then on, yield the same snapshots as on then wait 0. No command, sequence number or reset/session ID survives. | Reconstruct the exact input stream including duplicates and same-time events, then replay each prefix. |
| S05 | With 1,000 ms grace, sleep durations of 4,000 and 5,000 ms yield identical exports for on, off, wait 6000. One shuts down at 5,000 ms and the other at 6,000 ms. | Record the policy and each transition with effective virtual time and cause. Test one large wait against multiple smaller waits. Compare transitions independently of snapshots. |
| S06 | Desktop snapshots contain no producer identity. The app relies on UI labels and filenames. Its bounded export may omit the beginning silently. | Rename the file, mix synthetic and measured inputs, remove an event and exceed retention. Analysis must still identify source, gaps and partial sessions. |
| S07 | CLI exit 2, native false and a generic UI limit message lose the distinction between malformed input, illegal state and overflow. | Publish a shared error vocabulary and adapter mapping. Verify rejected operations never mutate time, counters, state or accepted history. |

[Executable evidence and limitations](README.md). These are gaps in the contract or diagnostics. The phase arithmetic passed the tested cases.

## Requirements inventory

P0 blocks a trustworthy diagnostic or compatibility claim. P1 is needed before claiming corresponding target behavior. P2 is optional product scope. Each row describes missing work and evidence required to close it. The table does not imply that every board supports every feature.

### P0 · Scope and evidence

| ID | Missing contract | Acceptance evidence |
|---|---|---|
| S08 | Product scope, supported variants, optional equipment, exclusions and definitions of compatible, observed and simulated | Versioned matrix with a baseline for each supported combination. Unknown variants cannot silently inherit a profile. |
| S09 | Boundary diagram and responsibility for power, vehicle data, Android policy, controller outputs and external accessories | One accountable producer and consumer per signal. Conflicting sources have a documented precedence rule. |
| S10 | Requirements register, normative language, review status, contradictions and change control | Each approved ID resolves to a revision, reviewer, evidence and conformance case. No approval inferred from a passing unit test. |
| S11 | Observation protocol and evidence quality | Session records identify fixture, initial conditions, stimulus, firmware identity, clock precision, expected variation, repeats, exceptions and permissions. |
| S12 | Independent handoff and provenance | A reviewer records origin, permissible use, redactions, version digest and decision. Only explicitly released artifacts enter an isolated implementation workspace. |
| S13 | Trace timebase | Separate virtual time, wall clock, Android elapsed time, uptime and external instrument clocks. Align with a shared observable marker and report uncertainty and gaps. |
| S14 | Signal dictionary | For each value define direction, units, range, encoding, freshness, unavailable state, initial report versus change, quality and owner. Missing data never becomes a measured zero. |
| S15 | Board and electrical interface record | For each physically verified revision document connector orientation, input/output ownership, standby state, voltage domains, polarity, pull behavior and reset defaults. Unverified outputs remain out of scope. |
| S16 | Observable boot, reset and recovery contract | Identify cold start, retained resume, controller reset and host restart separately, with evidence of a known-good recovery before a write trial. No spare board will be used, so this means a verified backup and the staged [runbook](../single-unit-runbook.md). |

### P1 · Product behavior

| ID | Missing contract | Acceptance evidence |
|---|---|---|
| S17 | Power transition matrix | Every state and event pair defines effect, ignored input or error. Specify simultaneous deadline and input ordering, cancellation and repeated signals. |
| S18 | Host readiness, suspend request, acknowledgement, cancellation, timeout and restart semantics | Traces for timely, late, duplicate, stale and missing responses and a returning ignition signal at each boundary. |
| S19 | Wake eligibility, source, inhibition, unstable inputs, repeated wake and shutdown fallback | Report observed trigger separately from inferred cause. Test bounce, competing triggers, rapid cycling and persistent wake requests. |
| S20 | Timing and energy targets | Measure time to usable display, camera and audio, time to stable parked current, integrated energy and variation under matched conditions. Derive acceptance limits from reviewed baselines. |
| S21 | Host link lifecycle | Document observed endpoints, connection ownership, startup exchange, idle, resynchronization, ordering and reconnect behavior. Demonstrate passive trace agreement in both directions. |
| S22 | Message catalog and compatibility | Per supported message define direction, framing, units, payload shape, version, response correlation, side effects, repeatability, timeouts and unsupported behavior. Require reviewed examples and independent tests. |
| S23 | Physical controls | Distinguish direct keys, analog ladders, encoders, learned keys and adapter-originated actions. Test press, hold, release, simultaneous keys and lost release without double action. |
| S24 | Display, illumination and camera | Specify source precedence, brightness ownership, day/night restore and reverse input during startup, suspend and host failure. Compare measured output and user-visible result. |
| S25 | Audio and peripheral sequencing | Define mute, amplifier enable, peripheral readiness and reset ordering per supported wiring. Verify actual transitions during boot, resume, shutdown and aborted sleep. |
| S26 | Vehicle integration boundary | Declare features supplied by external adapters and software, direction and unavailable behavior. Compare existing working functions before and after each change. |
| S27 | Configuration and persistence | Define defaults, ownership, validation, readback, commit timing, migration, interrupted writes, wear budget, reset scope and retention across updates. |
| S28 | Health and failure behavior | Define reset reason, watchdog policy, malformed or missing data, unsupported accessories, communication loss and observable degraded behavior. No invented cause when unknown. |
| S29 | Authorization and privacy | Separate read-only telemetry, user settings and maintenance capabilities. Define retention, consent, redaction and how denied operations are reported. |
| S30 | Release and maintenance | Version compatibility rules, permitted update states, interrupted update behavior, recovery proof, compatibility matrix and release evidence bundle. |
| S31 | Environmental and lifecycle limits | Obtain rated ranges from approved board data. Review timing drift, power interruption, storage endurance and repeated cycles against a controlled test plan. |

### P2 · Only after scope is established

| ID | Optional extension | Entry condition |
|---|---|---|
| S32 | User profiles, configurable delays and richer key actions | A setting has a confirmed owner, supported bounds, readback and a defined reset path. |
| S33 | Voltage or current telemetry | A calibrated measurement path exists. Voltage, current, estimated sleep and actual energy are four different quantities. |
| S34 | Additional boards or vehicle adapters | Each has its own interface record and conformance suite. Share only explicitly demonstrated common behavior. |

## Recommended first specification release

Keep the existing JSONL fixture readable. Add a companion session record containing schema version, producer, model revision, synthetic flag, clock, duration policy, initial state and first/last retained sequence. Record accepted inputs and effective transitions separately, both keyed to session and sequence. Include checkpoint state at the beginning of a truncated export or mark it non-replayable. Put timestamps and large counters in a representation validated by all readers.

A useful milestone is **lossless replay of a synthetic session**. Exit when a second reader reconstructs the inputs, policy and transitions without guessing, detects truncation, rejects unsupported revisions and cannot mistake a simulated trace for live evidence. Defer a hardware compatibility release until its own observation and review records exist.
