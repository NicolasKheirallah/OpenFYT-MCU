# N32G031 flash and adapter receive measurements

Historical measurements from 2027-01-01, during 0.7.0 development. Sizes, margins, build flags and line numbers
describe those sources only. See the [current sizes](flash-budget.md#current-sizes).

The evidence archive records the modified checkout at 39326fef1d7b8df0d13115b3202ded30aca15afb.
The initial pair uses the source captured at 11:53 CET, 1 January 2027, with
SOURCE_DATE_EPOCH=1798767051, Homebrew Clang 23.1.8 and Arm GCC 16.2.0.
The archive uses base for the starting tree, opt for the memory loops,
validation/evidence/b5 for the isolated Clang call-site changes, and
validation/evidence/direct for the combined result. Later snapshots also
include work by other sessions. Compare images only within a pair.

## Same-source results

Counts are executed Thumb instructions over a 100 ms idle window at 12000
instructions/ms and two slices/ms. The poll interval includes interrupt work.
The profiler flushes translated blocks before counting.

| Metric | Clang before → after | GCC before → after |
|---|---:|---:|
| Flash bytes | 50432 → 50116 | 50288 → 50276 |
| Default margin under 50688 | 256 → 572 | 400 → 412 |
| Full margin under 51200 | 4 → 312 | 280 → 292 |
| L6315 margin under 50688 | 80 → 292 | 324 → 336 |
| Idle instructions/ms | 4469.21 → 4329.21 | 4204.41 → 4203.41 |
| core_tick mean | 2962.72 → 2882.72 | 2975.44 → 2974.44 |
| core_tick maximum | 3065 → 2985 | 3069 → 3068 |
| Poll mean | 2224.24 → 2154.59 | 2092.56 → 2092.06 |
| Poll p99 | 4322 → 4182 | 4066 → 4065 |
| Poll maximum | 4324 → 4184 | 4068 → 4067 |
| Data + BSS bytes | 5320 → 5320 | 5312 → 5312 |
| Observed idle stack peak | 360 → 360 | 236 → 236 |
| Masked total / longest | 8400 / 17 unchanged | 7400 / 15 unchanged |
| WFI entries | 200 → 200 | 200 → 200 |

1. In target/n32g031/app/start.S near line 119, memcpy and memset use
   SUBS and BCC to check for borrow before each access. The old code
   compared separately, and Clang used push, BL and pop wrappers.
   The EABI copy entry shares the C address. The EABI clear entry moves
   the count, clears the fill register and tail-branches. The copy still
   runs backward and the fill forward. The C fallback is in app/lib.c.
   This stage saved 16–20 bytes on Clang and four on GCC across 32 builds
   apiece. Idle cost dropped by 63 and one instructions/ms respectively.
2. app/call_policy.h records the Cortex-M0 Clang choices in board.c, core.c,
   power_mgr.c and audio.c. Small functions such as duty_of and running_until
   previously needed calls and extra register saves. The new boundaries saved
   a further 296 default bytes and 77 instructions/ms. The L6315 settings in
   build.py use the common inline thresholds for core and power management
   and adjust constant and expression hoisting. Clang L6315 fell from
   4268.17 to 4103.20 instructions/ms, maximum poll interval from 4124 to
   3959, and observed idle stack from 352 to 320 bytes in the combined pair.
3. In app/core.c near line 2023, bus_expected, bus_checked_start and
   bus_decode share bus_find_sync. Bits 4 and 3 of the first byte select a
   candidate in the four-entry table. The code still checks the entire
   first byte, profile and second byte when present. CAN_PROF_AUTO is zero,
   so an unused zero TL entry only matches the automatic mode. The static
   assertion guards that invariant. This saved another four default bytes
   on Clang and eight on GCC. The exhaustive host comparison in all-sync.c
   checked 16842752 combinations against the old search. The emulator
   suite includes A5 5A along with the other three sync pairs.

## CAN and stall behavior

The same eight streams from tests/bus_test.py ran through the linked
core_bus with instruction hooks. The ordinary stream is 20 eight-byte frames.

| Workload | Clang before → after | GCC before → after |
|---|---:|---:|
| Ordinary stream, total | 40947 → 35347 | 32748 → 32728 |
| Ordinary maximum per byte | 987 → 933 | 916 → 915 |
| 300 zero bytes, total | 61567 → 51667 | 57743 → 48443 |
| Maximum per byte over all eight streams | 4234 → 4135 | 4241 → 4145 |

The largest relative parser improvement on GCC was the zero stream.
For Clang the zero stream also gained more than ordinary traffic.
Faster recognition leaves more service time while the CPU is running.
There was no measured increase in sustained wire throughput or improvement
in stalled reception.

The original 1, 2, 3 and 10 wrap tests remain. tests/erase_rx_test.py also
injects alternating valid press and release frames during a real emulated
settings erase. It checks the DMA cursor, retained suffix, overrun report,
absence of uncertain forwarding and successful reception of a new press.

| Halt at 921600 baud, 8N1 | Arrived | Overwritten | Remaining bytes discarded by firmware |
|---|---:|---:|---:|
| 5 ms | 460 | 0 | 460 |
| 5.567 ms | 513 | 1 | 512 |
| 30 ms | 2764 | 2252 | 512 |

The DMA completion flag is sticky. A single observed wrap cannot rule out
multiple wraps. Forwarding the suffix could replay a partial or stale key
event. The high-speed erase guard stays enabled. The CPU cannot drain DMA
while stalled. The extra 2252 bytes of retention at 30 ms exceed available
RAM, and delaying erases would change persistence timing. The ordinary
retention probe still reports zero overwrites at 1200, 38400 and 115200 baud.

## Preservation checks and rollback

Both compiler pairs matched 18 F0–F6 frames after checking the F4 identifier
against each sealed image's CRC and checking individual frame checksums.
All 1495 pin transitions matched in value and order. The Clang sample moved
1494 events 0.5–1 ms earlier. GCC timestamps matched. A second reverse and
bus trace retained all 174 host bytes and event order. Six save requests
including a duplicate retained all 8070 host bytes, 309 programs, three
erases, reset histories and the order of 42005 events. Simulated save
timestamps shifted by up to 1 ms. No gain in wear, audio delays, wake time,
or physical interrupt latency is claimed.

The scenario runner lacked the board input that qualifies PA3, so its
park-wake scenario failed before optimization. scenario.c now accepts
host_armed, and the fixture supplies it at 118671 ms. The unmodified
143679/143680 sleep and wake boundary passes. A negative run verifies
that an unqualified high PA3 cannot wake the host at the same time.

Rejected prototypes include changing board constant hoisting, which
changed the F0 free-stack reading and raised the maximum poll count by
three, and outlining both CAN recovery helpers, which increased the
worst malformed-byte count by two. Moving the policy handler into cmd_hi
raised the stack high-water mark by eight bytes after F2 and F3.

To roll back, first restore the search and original table together,
then the call attributes and L6315 compiler settings, then the Thumb
loops and C definitions together. Retain the tests. Recheck all budgets
because later concurrent additions may no longer fit without the savings.

Hardware checks still needed include erase and program busy time, actual
DMA occupancy and interrupt coalescing, UART error flags, mute and amplifier
edges, clock transition time, sleep current and watchdog margin. The model
quantizes peripheral time and coalesces pending interrupts. Executed
instruction counts do not measure silicon cycles.

## Integration snapshots

At 12:18 CET the checkout included additional panel and shutdown work.
The table shows remaining bytes with that source (third/base), and after
applying the changes above (ship/opt). A negative value means the original
build failed. No oversized Clang image was profiled. The two ship/opt-*.csv
files give all 26 profile margins per compiler against the physical slot.
The CLI checks in ship/optvariants.log also enforce the smaller migration
limit where required.

| Configuration | Clang margin | GCC margin |
|---|---:|---:|
| Default | −20 → 260 | 128 → 140 |
| Full | −300 → 8 | 8 → 20 |
| L6315 | −280 → 8 | 48 → 60 |
| Settings preset, after | 564 | 472 |
| DSP gate, after | 252 | 132 |
| Amplifier cycling, after | 772 | 652 |
| TV IR, after | 492 | 540 |

The second GCC pair reduced idle instructions/ms from 4218.41 to 4217.41.
Maximum poll interval fell from 4082 to 4081. Stack remained 236 bytes.
The wire comparison matched, with two pin events 0.5 ms later in the model.
Division helper cost remained 57.5 instructions on average and 66 maximum.

## Execution order

1. Freeze the dirty source, compiler versions and image timestamp.
2. Check both image limits and inspect the map and linked code.
3. Restore the missing PA3 qualification input and check the negative case.
4. Replace byte loops and share the EABI entry points.
5. Apply the Clang call boundaries and recheck F0 stack telemetry.
6. Recheck L6315 separately with the adjusted compiler settings.
7. Replace sync scanning and exhaustively compare its acceptance set.
8. Test the actual erase path across the 512-byte retention boundary.
9. Replay diagnostics, pins, saves and recovery on both toolchains.
10. Repeat the profile matrix on the final merged tree before deployment.

Both ship/opt release suites passed 46/46, including import and trial.
The sanitizer run passed 28/28 and the Android JVM tests passed.
The original base and memory-only suites each failed only the scenario
test on both compilers. All four corrected reruns passed (scenario2.log).
The integrated release binaries matched the standalone measurements
byte for byte. Original stock handover files and a physical board were
unavailable.

## Changes after integration

Other edits changed GPIO ordering, ACC recovery, shutdown and wake behavior.
The 13:41 CET snapshot in last/ exceeded the full limit by 220 bytes with
Clang and 228 with GCC. The experimental builds under now/ are excluded
from the patch. One changed Clang F0 stack telemetry from 0x090c to 0x091c.
A GCC experiment increased the malformed-byte maximum from 4145 to 4148.
The limits, image layout, persistence schedule and receive guard remain
unchanged.

The closeout pair below uses a separate copy with retained.patch reversed
without fuzz as its baseline. Both copies contain the later concurrent
changes. These are build checks only. Negative margins indicate failures.
The full release test results above apply only to ship/opt.

| 14:09 CET configuration | Clang margin | GCC margin |
|---|---:|---:|
| Default | −380 → −104 | −104 → −92 |
| Full | −572 → −280 | −404 → −392 |
| L6315 | −528 → −196 | −256 → −244 |
| Settings preset, after | 200 | 244 |
| DSP gate, after | −108 | −108 |
| Amplifier cycling, after | 408 | 420 |
| TV IR, after | 220 | 116 |

The original paired measurements show faster processing with unchanged
observed behavior apart from the image CRC and simulated timing shifts.
The zero-byte stream benefited most proportionally because each invalid
candidate now needs only one table probe. The latest shared source fails
the release budgets. It cannot be certified or deployed from these results.
