# PWR-001 · Simulated ignition behavior

> **Legacy prototype spec:** Applies only to the synthetic `prototype/` runtime. For the N32G031 head-unit firmware, see [head-unit.md](head-unit.md), [protocol.md](../docs/protocol.md), and [storage.md](../docs/storage.md).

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

## Trace profile 1

[Schema](trace-1.schema.json). `python3 prototype/tools/trace_check.py FILE` reports the source and any gap whatever the file is called.

MCU Desk retains 2,000 records. When older ones were dropped, its export has a second line, `{"checkpoint":N,...}`, with the state after record N. Replay starts from that state. The desktop verifier accepts complete traces only.

One CLI invocation defines one synthetic session, starting off at time zero. Commands are at most 79 ASCII bytes excluding LF or CRLF. A final unterminated command is accepted. Leading decimal zeros count toward the command limit. Do not normalize whitespace. The legacy snapshot output remains unchanged.

Use `--trace` before the optional duration pair for canonical JSON Lines. The first object identifies openfyt.trace/1, synthetic source and the two policies. Each accepted command has its original input, a one-based sequence, ordered phase edges with effective times and the resulting snapshot. Durations, virtual time and counters are unsigned decimal strings. The input causes any immediate on/off change. Grace to sleeping means grace elapsed and sleeping to off means retention elapsed, including zero-length ties. At most three edges occur per command. The final complete record counts accepted inputs. An absent trailer means incomplete. A successful replay checks exact output, not authenticity. Use a separate artifact identity when comparing sessions.

The C model rejects unknown phases, invalid remaining time or arithmetic overflow without changing state or supplied transition data. Ordered edges are returned through model_step. The original model_apply API remains available.
