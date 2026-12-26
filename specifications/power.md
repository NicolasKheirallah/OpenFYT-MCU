# PWR-001 · Simulated ignition behavior

Draft, synthetic, unreviewed. No vehicle observations or vendor specifications support these timings.

The model starts off at time zero. Commands are ASCII lines. Durations are unsigned decimal milliseconds up to 2^64−1. Default grace is 1,000 ms and sleep is 5,000 ms for quick demonstrations.

| Input | Prior phase | Observable result |
|---|---|---|
| on | off | Active, starts increases by one |
| on | sleeping | Active, wakes increases by one |
| on | grace | Active, cancel pending timeout |
| off | active | Grace begins |
| wait N | any | Advance by N ms and report final phase |

Other repeated on/off requests have no effect. Grace expiry starts sleeping. Sleep expiry enters off. Expiry occurs at equality, including zero duration, before processing another line. A single wait can cross both boundaries. Invalid input or arithmetic overflow returns exit code 2 with no snapshot for the rejected line.

Each snapshot has virtual time ms, phase, remaining_ms in the current timed phase (zero otherwise), starts and wakes. There is no physical I/O. Any future hardware contract must be specified separately.
