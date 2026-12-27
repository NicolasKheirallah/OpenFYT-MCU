# POL-001 · Synthetic settings storage

> **Legacy prototype spec:** Applies only to the synthetic `prototype/` runtime. For the N32G031 head-unit firmware, see [head-unit.md](head-unit.md), [protocol.md](../docs/protocol.md), and [storage.md](../docs/storage.md).

Draft, synthetic, unreviewed. This covers M24 and the simulator part of S27. The record format is invented. It does not describe any vendor's storage and no physical driver exists.

Two independently erasable slots each hold eight 32-bit words: marker, version, sequence, boot, grace, response, retention and a zlib CRC-32 over the six middle words in little-endian order. Version 2 stores all durations in milliseconds. Version 1 stored retention in seconds and is still readable.

## Saving

1. Load both slots. Saving the current value again changes nothing.
2. Retire the older record by programming its marker to zero, then erase that slot and check it is blank.
3. Program the seven body words, reading each back. Program the marker last.
4. Load again and require the new record.

The newest valid record is never touched. Retiring first matters because an interrupted erase could otherwise leave a committed marker beside a half-erased version word, which would look like a record from unsupported software.

## Load results

| Result | Record returned | Next save |
|---|---|---|
| OK | Yes | Allowed |
| EMPTY, UNCOMMITTED | No | Allowed. Unfinished saves were never reported as successful. |
| RECOVERED | Yes, the other slot holds an unfinished save | Allowed |
| SUSPECT | Yes, the other slot is damaged and may have been newer | Refused until an explicit discard |
| DAMAGED | No | Refused until an explicit discard |
| UNKNOWN | No, a slot has an unsupported version | Refused. Discard is also refused. |
| CONFLICT | No, two valid records share a sequence | Refused. Discard is also refused. |
| IO | No | Refused. After a failed save either value may be stored, so load again. |

policy_discard erases one damaged slot and nothing else. Copy the slot first if its contents matter. A damaged version word cannot be told apart from a future version and is treated as UNKNOWN. The sequence never wraps. At its maximum, saving reports EXHAUSTED.

## Driver requirements

Erased words read as all ones. Programming only clears bits. Writing zero over a programmed word must be allowed. Both slots must be erasable without affecting each other. Verify these on the actual part before writing a driver. Some flash controllers restrict the zero overwrite.

If power fails while the marker itself is changing, it can hold a mixed value. That is reported as SUSPECT or DAMAGED and needs a discard, because it cannot be distinguished from later corruption.

## Evidence

The host test cuts power before, after and during every erase and program from nine starting states, including random partial erases. It also covers every single-bit error in the newest record, one failed or wrong read at every position, and versions, conflicts and exhaustion. The emulated image repeats word-level cuts with storage outside RAM. Endurance, retention and real programming behavior are untested.
