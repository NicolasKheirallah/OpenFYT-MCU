# N32G031 unsigned division and DMA retention

Historical measurements from 2027-01-01, during 0.7.0 development. Sizes, margins, build flags and line numbers
describe those sources only. See the [current sizes](flash-budget.md#current-sizes).

The reference pair uses the dirty working tree at 39326fef1d7b8df0d13115b3202ded30aca15afb
captured for the final division-only rerun in build/division-check. Both sides include the indexed byte copy.
Only app/start.S and app/lib.c differ in the firmware pair. Other concurrent
edits to TV IR, the host parser, power handling, memory helpers and build flags
are outside this comparison. The table below describes the measured pair only.

## Why division dominated the scheduler

In app/core.c, core_tick increments tick_ms and tests its remainder modulo 10.
The 100 ms idle profile recorded one unsigned division per tick. The C helper
tested all 32 dividend bits even for 10 through 99. It formed separate masks
for dividend and quotient and saved registers on the stack.

In app/start.S at __aeabi_uidivmod, LSLS consumes the next dividend bit and
ADCS appends the carry to the running remainder. Subtracting the divisor
sets the next quotient bit through ADDS. After each step the high bits of r0
are the unread dividend and the low bits are the quotient so far. The partial
remainder before the final shift comes from at most 31 bits, so doubling it
and adding the next bit fits in 32 bits. Inputs up to 255 start after the
24 leading zero bits. Both ABI names share the same 46 bytes of Thumb code.
The routine uses r0 through r3, no stack, no memory accesses and no interrupt
masking. The C version remains available for other architectures.

## Executed Thumb instructions

Same fixed epoch 1798767051, Clang 23.1.8 and GCC 16.2.0, sealed default
images and a 100 ms idle window at 12000 instructions/ms, two slices/ms.
Poll intervals include intervening interrupt work. Counts are inclusive.

| Metric | Clang before → after | GCC before → after |
|---|---:|---:|
| Instructions/ms | 4917.90 → 4440.40 | 4433.11 → 4186.41 |
| Division mean | 535 → 57.5 | 304.2 → 57.5 |
| Division maximum in idle | 596 → 66 | 341 → 66 |
| core_tick mean | 3417.41 → 2939.91 | 3208.14 → 2961.44 |
| core_tick maximum | 3490 → 3000 | 3253 → 3011 |
| Poll interval mean | 2447.69 → 2210.40 | 2206.64 → 2084.05 |
| Poll interval p99 | 4825 → 4297 | 4322 → 4050 |
| Poll interval maximum | 4827 → 4337 | 4325 → 4083 |
| Longest masked sequence | 17 → 17 | 15 → 15 |
| WFI entries | 200 → 200 | 200 → 200 |
| Observed stack peak, bytes | 368 → 368 | 236 → 236 |
| Default flash, bytes | 50156 → 50120 | 50004 → 49984 |
| Default data + BSS, bytes | 5320 → 5320 | 5312 → 5312 |

The direct register test in tests/image_test.py covers 13761 cases per ELF,
including divisor zero, unsigned extremes, powers of two, byte phases and
seeded random pairs. In the initial Clang 23.1.0 / GCC 16.2.0 probe, for 0xffffffff divided by 1, the divmod entry executed
654 → 266 instructions on Clang and 428 → 266 on GCC. For 10 divided by
zero it returned zero in both registers as before. This exceptional path
took 8 → 6 instructions on Clang and 5 → 6 on GCC. The benchmark measures
instructions, not cycles or physical interrupt latency.

## Flash margins in bytes

Default and L6315 use the migration-safe 50688-byte limit. Explicit opt-in
builds and the profile matrix use the CI limit of 51200. Neither limit changed.
Each of the 26 profile and exclusion pairs saved 36 bytes on Clang and
20 on GCC. The associated CSV files contain all rows. Default .text fell
from 49372 to 49336 bytes on Clang and 49220 to 49200 on GCC. The pre-info
gap uses 320 / 313 bytes, with zero / seven unused.

| Configuration | Clang margin | GCC margin |
|---|---:|---:|
| Default | 532 → 568 | 684 → 704 |
| Full profile | 292 → 328 | 564 → 584 |
| Daily profile | 1344 → 1380 | 1576 → 1596 |
| DSP profile | 1136 → 1172 | 1296 → 1316 |
| Diagnostics profile | 740 → 776 | 844 → 864 |
| Minimal profile | 11452 → 11488 | 11484 → 11504 |
| Example settings, final | 872 | 1036 |
| L6315, final | 1692 | 2008 |
| DSP gate, final | 580 | 684 |
| Amp cycling, final | 1080 | 1216 |
| TV IR, final | 828 | 1112 |

## Traffic and persistence

The F0–F6 sample matched 18 frames after independently checking the F4 05
image identifier against the CRC and checking each frame checksum. The
1495 GPIO events matched in order and value. Two Clang and eight GCC scan edges shifted
by a half-ms slice. A separate reverse and bus trace
matched all 174 host bytes, with two Clang TX events one slice earlier.

Six save requests including a duplicate produced 309 programs and three
erases on each image. The complete event sequence, 8070 host bytes and
reset histories matched within each pair. Both compilers’ timestamps moved from 0.5 ms earlier to 1 ms later. Translated
blocks are flushed before instruction counting. IRQ coalescing, discrete
slices and assumed single-bank stall times limit timing claims.

Run tests/stall_rx.py with the built openfyt.bin and --sweep for the 921600
baud boundary. With an empty 512-byte ring and continuous 8N1 traffic the
four images all retained 511 bytes at 5555 us and 512 at 5556 us. At 5567 us
one byte was overwritten, at 6000 us 40 and at 30000 us 2252. The ordinary
four-rate run showed zero overwritten bytes at 1200, 38400 and 115200 baud.
The probe verifies DMA cursor and suffix, excluding any later parser loss.
During the simulated halt no CPU instruction can drain DMA. Delaying a save
would change persistence timing. Increasing retention by 2252 bytes exceeds
the available RAM margin. Neither change was made. Measure actual stall
duration, IRQ response, wake latency and pin edges on silicon.

## Alternatives and rollback

A portable shift-and-append C loop saved 34.8 / 32.1 instructions per ms
and 8 bytes per default image. The register-only version saved more on both
targets. A separate bounded multiply test removed the remaining 57.5
instructions per tick in one prototype but grew GCC default by 8 bytes and
two Clang feature variants by 12 bytes on a subsequent source snapshot.
It was excluded. To revert the accepted routine, remove the .text.uidiv
section in app/start.S and the matching architecture guard in app/lib.c
together. Keep the direct arithmetic regression test.


A reverse-indexed memset saved four bytes and 513 instructions on a
512-byte fill. It passed direct guard tests but reordered A8 against the
scan pins in the GCC reverse trace. The worktree retains the forward fill.
A DSP timestamp layout variant raised Clang observed stack from 392 to
400 bytes in a separate paired test and was also discarded.

## Rechecks during concurrent development

The archive separates three snapshots. The root holds the full-suite comparison
above. The current directory holds the second build matrix. The last directory
holds the paired default recheck after a concurrent change to the temporary
mute command. The shared core and power sources continued changing afterward.
Compare only within a snapshot. All three default pairs saved 477.5 and
246.7 instructions/ms, respectively. No scheduler deadlines changed.

| Last default pair | Clang before → after | GCC before → after |
|---|---:|---:|
| Instructions/ms | 4919.91 → 4442.41 | 4432.11 → 4185.41 |
| core_tick mean | 3419.42 → 2941.92 | 3207.14 → 2960.44 |
| core_tick maximum | 3492 → 3003 | 3252 → 3010 |
| Poll interval mean | 2448.69 → 2211.40 | 2206.15 → 2083.55 |
| Poll interval p99 | 4827 → 4299 | 4321 → 4049 |
| Poll interval maximum | 4829 → 4340 | 4324 → 4082 |
| Flash | 50372 → 50336 | 50212 → 50192 |
| Migration-safe margin | 316 → 352 | 476 → 496 |
| Stack peak | 376 → 376 | 236 → 236 |
| Longest masked sequence | 17 → 17 | 15 → 15 |

Both later pairs matched the 18 frames with the same CRC normalization and
all 1495 pin events in order. On Clang 1494 timestamps moved 1–1.5 ms earlier,
and on GCC four moved 0.5 ms earlier. The reverse trace retained byte and
event order. The Clang reverse trace moved 118 pin events 1 ms earlier and
two TX events 0.5 ms earlier. Hardware timing equivalence remains unverified.

| Second matrix margin in bytes | Clang | GCC |
|---|---:|---:|
| Default | 368 | 496 |
| Full | 120 | 368 |
| Daily | 1188 | 1396 |
| DSP | 976 | 1120 |
| Diagnostics | 584 | 668 |
| Minimal | 11352 | 11296 |
| Example settings | 676 | 828 |
| L6315 | 140 | 452 |
| DSP gate | 384 | 488 |
| Amp cycling | 880 | 1008 |
| TV IR | 620 | 908 |

## Validation and execution order

Paths below are relative to target/n32g031 except for the root CMake file.
Line numbers refer to the inspected working copies and may drift.

1. Serialize budget validation after image production in CMakeLists.txt:193 to avoid duplicate parallel generation.
2. Check interrupted save commits in tests/preset_test.py:363 against the emulator's rolled-back flash word.
3. Exercise interruption through the last trial confirmation write and successful reboot in tests/trial_test.py:379.
4. Match the Core probe to build.profile_defines in tests/image_test.py:128. The old probe used header defaults and failed the ELF size assertion. Keep the assertion and both injected faults.
5. Test the ABI registers in tests/image_test.py:40 and fill boundaries at line 68.
6. Replace the Cortex-M0 C division loop in app/lib.c:28 with the shared entry in app/start.S:84. This accelerates app/core.c core_tick near line 3054.
7. Measure the overwrite boundary in tests/stall_rx.py:35 before attempting any buffering change.
8. Next, measure actual busy times and DMA occupancy during writes and erases on a board.
9. Check mute, amplifier, wake and ISR edges against the same physical bus sequence.
10. Revisit DMA retention only with measured traffic gaps or a verified RAM-neutral design.

Steps 8–10 remain hardware work. The largest measured gain was the Clang
idle scheduler because its previous divide helper executed the most instructions.
No reduction in UART or CAN drops, interrupt masking, audio delay or flash wear
is claimed. No silicon cycle counts or stock-device comparison were available.

## Test disposition

Each initial CTest invocation passed 44 of 46 tests. Both trial suites passed,
including nine interrupted writes followed by committed confirmation. The
two failures per compiler were test fixtures. The archive retains the original
failures and the separate passing reruns.

- Image tests passed 31/31 per compiler after the layout correction.
- Import tests passed all other cases including 61 cuts per compiler. The
  legacy fixture read at a fixed 4500 ms before the record was complete.
  This reproduced on the baseline. tests/import_test.py:145 now uses the
  existing fifth-second boundary helper moved into tests/rig.py:55. It
  checks for early writes and retains the magic, PVD, migration and reboot
  assertions. The legacy case passed on both baseline and optimized images
  for both compilers. The settings survival test passed again on both.
- The reruns used byte-identical optimized binaries. These are combined
  results across runs, without a second uninterrupted CTest invocation.
- The host sanitizer run passed 28/28. Android JVM checks passed against
  each compiler's image. The last paired defaults also passed board audio
  handovers, gains, buzzer and sequencing. The six-request save trace
  matched all 42005 events in order and value, with shifts up to 1 ms.
  Data plus BSS remained 5320 and 5312 bytes on the last pair.

For reproduction, use the fixed epoch above and OPENFYT_COMPILER set to
clang or gcc. The archive's accept script configures the Release emulation
suite. The later replay scripts build the pairs and run the profile,
arithmetic, wire and stall probes. Run accepted.py with the tests directory
on PYTHONPATH to compare traces. Scripts assume the matching project
checkout and D set to the absolute snapshot directory.
