# CTL-001 · Synthetic controller core

> **Legacy prototype spec:** Applies only to the synthetic `prototype/` runtime. For the N32G031 head-unit firmware, see [head-unit.md](head-unit.md), [protocol.md](../docs/protocol.md), and [storage.md](../docs/storage.md).

Draft, synthetic, unreviewed. This joins the [supervisor](supervisor.md) to filtered input, a bounded queue, a host link and reset evidence. It exercises M20–23, M25 and the portable part of M31 and M33. It drives no output. Every number and message here is invented.

## Input

- clock_read extends a 16-bit counter to a wrapping 32-bit total. Read it at least once per 65,535 counts. A missed lap cannot be detected here.
- The ignition level is accepted after it has been sampled unchanged for the stable interval. It starts as off after every reset. Rejected excursions are counted.
- The queue holds 32 events from one producer to one consumer on a single core. On overflow the new event is dropped and counted. Keep sampling the level periodically so a dropped sample is repaired.

## LNK-001 frames

Each 16-byte frame is a COBS-encoded body followed by a zero. The body is version 1, kind, session, token and a CRC-32. Integers are little endian. It is not a vendor protocol.

| Kind | Direction | Meaning |
|---|---|---|
| 65 NEED_READY | Controller to host | Answer with READY using the same session and token |
| 66 NEED_SLEEP | Controller to host | Answer with ACK using the same session and token |
| 1 READY, 2 ACK | Host to controller | Ignored unless session and token both match the open request |
| 3 RESTART | Host to controller | The host started. The token is nonzero and new for each start. Repeats count once. |

An open request is repeated at the configured interval until answered, canceled or timed out. Corrupt, unsupported and other-session frames are counted separately and change nothing else.

## Reset evidence

A small block in RAM that startup code does not clear holds a session number and the last phase, each with an inverted copy. After a reset it reports whether RAM survived and the last recorded phase if that is intact. It does not identify the reset cause. Lost evidence is reported as unknown, never as a normal exit.

The session changes on every reset with the block intact. After power loss, or a reset during the few instructions that update the block, it restarts at 1. A reply delayed across either event could match. A physical design needs a session source that also survives power loss.

## Open decisions

- Degraded with ignition off has no exit until ignition returns. On a vehicle that could drain the battery. The physical policy needs evidence from S17–20 before a fallback is chosen.
- After a reset in retained sleep, ignition counts as a cold start. The prior phase is reported but not resumed.
- Interval values are placeholders, not measured requirements.

## Evidence

The emulated image and a native build of the same code are compared at every step. A separately written Python host sends READY and ACK over a link that drops, duplicates, corrupts and delays frames and sometimes stops answering. The test requires that active and sleep are entered only after a matching reply, that sleep is never entered with ignition on, and that a clean link recovers afterwards. This shows logic and cross-compilation. It says nothing about interrupt latency, electrical behavior or a real host.
