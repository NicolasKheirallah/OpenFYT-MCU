# OpenFYT gap review

Reference baseline **f952298**. The project has a working virtual power model, a single synthetic specification and a separately built Android integration. It has no reviewed hardware specification or deployable MCU target.

- [Specification review, S01–S34](specification.md) covers missing requirements and acceptance evidence.
- [MCU review, M01–M42](mcu.md) covers prototype gaps, companion integration, target components and tests.

The 76 IDs mix defects, missing evidence, design decisions and future capabilities. They are not 76 confirmed bugs. These documents remain in the reference workspace.

## Prioritized work

| Order | Work and accountable role | Exit condition |
|---|---|---|
| 1 | Contract maintainer and Desk developer · S01–07, M01–07, M11–12 | A named session can be replayed from its inputs and policy. Distinguish hidden deadlines, missing history and source without relying on filenames. Preserve the existing five-field snapshot for older readers. |
| 2 | Test maintainer · M08–10, M13–16 | Shared scenarios pass on host and JNI. Android device checks verify source isolation, partial sessions, counters and export. |
| 3 | Simulation developer · S17–19, M17–26 | One deterministic suite covers late acknowledgement, canceled sleep, wake bursts, resets and observation loss. Every failure reports the first divergent event. |
| Parallel | Observation team and reviewer · S08–16, S20–31 | Scope one board, document responsibilities and collect permissioned time-aligned baselines. Resolve contradictions. Record approval or rejection per artifact. |
| Later | Independent implementation and validation teams · M27–42 | Only reviewed contracts enter separate development. Confirm recovery, resource margins and bench conformance per variant before any compatibility claim. |

## Reproduce the host review

From the repository root with CMake, Ninja, a C17 compiler and Python 3 installed, run

```sh
cmake -S . -B build-audit -G Ninja -DCMAKE_BUILD_TYPE=Release
cmake --build build-audit
ctest --test-dir build-audit --output-on-failure
python3 docs/audit/check.py build-audit/openfyt-sim
```

At the reviewed revision both CTest entries passed. The [audit probe](check.py) compared 25 duration pairs × 4,000 commands against a separately written Python calculation using absolute deadlines. All 100,000 snapshots matched. Seed 7870 exercises mixed input sequences. It is neither exhaustive nor an independent clean-room review.

The remaining probes intentionally reproduce the diagnostic ambiguities and parser boundary behavior in S01–05. Update those characterization checks when the contract changes. The run did not test a controller, Android UI, physical power state, electrical signal, actual release process or vendor compatibility.

## Follow-up

See the [current status of each item](status.md).

The optional trace profile now captures inputs and intermediate transitions. The probe checks LF/CRLF parity after the parser correction. Legacy output still demonstrates the original ambiguities. The updated suite adds trace replay and the Python oracle when Python is available. Android 0.4 JNI parity is host-tested only. See the [observation plan](../legacy-observation-plan.md).
