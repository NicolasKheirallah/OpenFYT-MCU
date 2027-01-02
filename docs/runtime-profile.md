# N32G031 runtime measurements

These results describe a dirty snapshot at 39326fef1d7b8df0d13115b3202ded30aca15afb.
The comparison uses the same source on each side except for app/lib.c:7.
It includes the shared tree's build and linker revisions and the PA14 repair
below on both sides. Earlier overflowing builds are excluded. This experiment
made no linker, settings, trial format, CRC or release format edits.

## Erase recovery

At configured USART2 rates above 115200 baud the firmware treats each flash page erase as a possible receive gap. At the next poll it discards the uncertain ring contents, clears partial framing and increments the receive overflow counter even when the DMA cursor has returned to its starting position. A quiet erase can therefore count as a gap. This protects framing at the cost of dropping traffic during the erase.

`tests/erase_rx_test.py` injects one, two, three and ten full rings at a settings erase, checks the counter and verifies the next intact frame. This tests recovery under a modeled CPU stall. Real DMA continuity, interrupt preemption, line contention and power behavior still require measurements on a board.

## Baseline repairs

* scenarios/audio.txt samples PA13 before and after the 10 s takeover and
  requires a later host release. A high level at takeover means mute asserted.
* scenarios/drive.txt holds PA3 low to test long parking. park-wake.txt
  separately checks the high-input wake boundary at 143679 and 143680 ms.
  core_test.c, image_test.py and trial_test.py isolate long sleep from this
  independent wake source. Bounded waits fail on missing ADC samples.
* app/core.c near 857 used the PA14 mux status as a USART enable flag,
  silently dropping host setup. board.c near 1022 now owns the pre-switch
  decision. Discard and account for an unready, unconfirmed session. Queue
  ready setup until release and allow a confirmed session to transmit early.
  A blocked queue permits WFI until a tick or input. bus_test.py checks
  physical TX, sent counts, no replay, and separate F5 RX and SWD loss fields
  at offsets 30 and 32. This functional repair is excluded from speed gains.

## Reproduction

Use an empty output directory per compiler and revision. Keep SOURCE_DATE_EPOCH
the same across each pair (1798767051 here). The profiler compares a freshly
sealed ELF with the binary before boot. It cannot detect a stale matching pair.

```sh
export SOURCE_DATE_EPOCH=1798767051
out=$(mktemp -d)
for cc in clang gcc; do
    python3 target/n32g031/build.py "$out/$cc" --compiler "$cc" || exit 1
    python3 target/n32g031/tests/run_profile.py "$out/$cc" --trace "$out/$cc.trace" || exit 1
    python3 target/n32g031/tests/stall_rx.py "$out/$cc/openfyt.bin" || exit 1
done
python3 target/n32g031/tests/run_profile_test.py
```

Add `--save 30 0.05` to run_profile.py to exercise successive edits and
a duplicate with assumed page and word latencies in ms. These are stress
inputs. Measure both values on silicon before using them to predict timing.
The optional model advances peripheral time, ADC DMA and watchdog, coalesces
pending IRQs and pauses CPU progress. The separate stall_rx probe feeds UART
DMA every millisecond during a controlled stall, independent of save scheduling.
The save experiment itself has no background UART producer.

## Idle RUN experiment

The optimization replaced the forward loop in app/lib.c:7 with
`while(n) { --n; d[n]=s[n]; }`. Both default ELFs use indexed LDRB and STRB,
one decrement and no saved registers in memcpy. Previously each byte advanced
two pointers and decremented a count, with a PUSH and POP per call. The
non-overlap contract is essential. Clang 23.1.0 calls memcpy from both
core_tick and apply through the ABI wrapper. GCC 16.2.0 calls it once per
tick. Clang therefore gained the most in this workload.

Each cell shows baseline → optimized. Counts are executed Thumb instructions,
including exception code, over 100 ms after rig.ready at 12,000 instructions/ms
and two slices/ms. The 199 poll-to-poll intervals include interrupt work
between loop iterations. The model does not measure time halted in WFI.

| Metric | Clang | GCC |
|---|---:|---:|
| Instructions/ms | 4925.35 → 4809.35 | 4352.82 → 4310.82 |
| Loop mean | 2451.35 → 2393.64 | 2166.68 → 2145.79 |
| Loop p99 | 4845 → 4729 | 4245 → 4203 |
| Loop maximum | 4847 → 4731 | 4248 → 4206 |
| service_tick mean | 4432.35 → 4316.35 | 3846.82 → 3804.82 |
| service_tick maximum | 4602 → 4486 | 3996 → 3954 |
| core_tick mean | 3409.86 → 3367.86 | 3190.74 → 3148.74 |
| core_tick return to apply entry | 5 → 5 | 5 → 5 |
| apply mean | 652 → 578 | 312 → 312 |
| memcpy mean | 229 → 171 | 146 → 104 |
| uidivmod mean | 535 → 535 | 304.2 → 304.2 |
| Longest masked sequence | 17 → 17 | 15 → 15 |
| WFI entries | 200 → 200 | 200 → 200 |
| Observed peak stack B | 392 → 392 | 228 → 228 |
| Data + BSS B | 5600 → 5600 | 5592 → 5592 |
| Default flash B | 50660 → 50652 | 50556 → 50548 |

Stack sampling covers this window only. Both images reserve 1536 B and use
28 B of retained RAM. Baseline .text is 49876 / 49772 B, the pre-info gap
uses 320 / 313 B with 0 / 7 B unused. The largest code symbols are Clang core_tick
(5504 B) and GCC outputs (1976 B). Function counts are
inclusive and should not be summed. The code hook flushes translated blocks
before measuring. Slice boundaries quantize timestamps and IRQs cannot preempt
each other. No cycle, physical pin latency or current claim follows.

## Acceptance evidence

For each compiler the trace bytes matched after F4 02, heartbeat, F2 01,
a USART2 burst and a reverse input change. The trace includes UART buffers,
the machine event log, erase counters and reset history. Direct ARM calls
passed 1152 size/alignment cases per ELF and a host ASan/UBSan comparison
passed 16400 cases. These checks do not establish exhaustive equivalence.

An earlier screen targeted the 10 ms scheduler in core_tick. Three bounded arithmetic alternatives increased Clang core.o
by 28, 24 and 60 B respectively (GCC +0, +0, +4). They failed the size
screen before runtime testing. To roll back the copy alone, restore the forward byte loop in memcpy.

The UART probe confirmed USART2 baud registers, DMA cursor and retained
suffix. Continuous 8N1 input over 30 ms produced the following results on
all four ELFs. Overwrites count incoming bytes beyond ring capacity. They
exclude any unread preexisting bytes and subsequent parser losses.

| Baud | Incoming bytes | Overwritten |
|---:|---:|---:|
| 1200 | 3 | 0 |
| 38400 | 115 | 0 |
| 115200 | 345 | 0 |
| 921600 | 2764 | 2252 |

The 100 ms run recorded 200 / 100 memcpy calls, 100 division calls per
compiler and 8200 / 7400 masked instructions before and after. No separate
memset or memmove call was recorded in this window. Inline work is included
in its caller. The five instructions to apply entry exclude the GPIO writes.

For F0, F1 00, F2 01, F3 01, F4 05, F5 00 and F6 00 spaced 400 ms
apart, 18 frames per run passed checksum and payload comparison after
validating the F4 05 image ID against each sealed CRC. The ID and its frame
checksum necessarily vary. All 1495 pin events matched in order and value.
Clang timestamps matched. GCC A6/B1/A7/B0 changed at 8502.0 instead of
8502.5 ms. Preliminary slice sweeps on earlier builds also moved PA13
timestamps. Check wall timing with a logic analyzer before release.

## Flash margins in bytes

The last five rows omit the indicated features. All 20 RAM budgets passed.
Each optimized .text shrank by 8 B in the default pair.

| Configuration | Clang baseline → optimized | GCC baseline → optimized |
|---|---:|---:|
| full | 540 → 548 | 644 → 652 |
| settings | 332 → 340 | 464 → 472 |
| dsp | 4 → 12 | 40 → 48 |
| cycle | 248 → 256 | 256 → 264 |
| l6315 | 1528 → 1536 | 1636 → 1644 |
| power | 4628 → 4636 | 4628 → 4636 |
| can | 4900 → 4908 | 4912 → 4920 |
| macros | 860 → 868 | 952 → 960 |
| audio-log | 1684 → 1692 | 1824 → 1832 |
| all | 10456 → 10464 | 10404 → 10412 |

## Engineering priorities in execution order

1. Establish reproducible builds and per-variant budgets.
2. Separate PA13 takeover from host release in the audio trace.
3. Separate parked wake and deep sleep fixtures.
4. Restore early CAN forwarding and loss accounting.
5. Reduce byte-copy instructions in core_tick and apply.
6. Measure interrupt response and GPIO latency during flash programming.
7. Measure maximum UART queue depth and frame latency at each baud.
8. Trace amplifier, DSP and shutdown pins through power and source changes.
9. Evaluate division replacements only within the DSP flash budget.
10. Measure WFI residency, sleep current, PLL restart and wake latency.

Only the copy has a measured CPU gain. The executable model cannot establish
physical latency, current or worst-case stack use. No throughput, wear,
interrupt response or audio latency gain is claimed.

## Repeated saves

With --ms 5 --save 30 0.05, successive values 10, 20, 30, 40, 55, 55
produced 62, 61, 63, 63, 62, 1 flash operations, including 0, 0, 1, 1,
1, 0 erases respectively. These include background writes. All four runs
had 309 program events and three erases. Each pair matched all 8054 host
bytes, reset history and the complete event order including write addresses.
Two Clang pin events, 167 TX bytes and 18 program events moved 0.5 ms
earlier. Four GCC pin events and 17 program events moved 0.5 ms earlier.
No event moved later. Simulator timestamps alone cannot verify hardware
timing. The assumed flash latencies are stress inputs.

## Regression scope

Release CTest passed 39 of 40 on the combined firmware, then the complete
trial-image rerun passed all 27 scenarios after test-only corrections.
The settings marker uses the slice extent. The simulated service drops
historical prompts at wake or process startup. Before this correction it
answered at 48000 ms with PB3 low. The test now observes power going off
and returning, requires the second service to answer, and still requires
NEW before a second answer in one session. No trial deadline changed.
The default trial handed over at 300085 ms. The optional round trip through
a supplied stock bootloader was outside this run.

All 23 ASan/UBSan tests, both stall model tests and Android JVM tests
passed. The Clang board suite observed 61 import cuts, 107 preset cuts,
nine trial cuts, 5/5 replies across the erase test, no bus overflow in the
10 kB injection, and at most 1.4 / 1.9 ms lateness on single / busy key
traffic. Supply went off after 159 s parked, 6.0 s low or 6.3 s with no
measurement. These are regression results, not measured speedups.
GCC coverage included the build matrix, copy probes, queued setup, wire,
stall and save comparisons. The full board suite used Clang.

## Pins before the audio log

Measured on 2027-01-02 in emulation, on the uncommitted tree above 3567b75.
That tree's default image is over the flash region with either compiler: by
1656 B with Clang and 1520 B with GCC before these changes, by 1592 B and
1464 B after. The report rules were cut
afterwards and the default image fits again, see
[flash budget](flash-budget.md#report-timing-trim-2027-01-02). The timings below come from the default feature set
linked with a larger region and the stores moved up, in scratch only. Builds
that fit unmodified were used for flash stall and board tests.

* board.c samples into core.in directly. Each tick used to copy Inputs.
* core_tick_sampled is the tick without audio_record. apply drives the pins,
  then records them. core_tick keeps the old contract for host code.
* core_pack tests for AS_8 first, and audio_record writes a level only when it
  changed.
* poll_rx keeps the ring cursor in a register while it drains.
* bus_expected tests for 2E before the ACK and sync lookups.

Conditions: 12,000 instructions/ms, two slices/ms. Before → after.

| Metric | Clang | GCC |
|---|---:|---:|
| Idle instructions/ms | 4654.8 → 4446.8 | 4467.4 → 4220.5 |
| Idle worst ms | 7494 → 7109 | 8994 → 8564 |
| Outputs decided to apply entry, mean | 1561 → 737 | 1665 → 799 |
| Host frames back to back at 115200 | 6636 → 6428 | 6456 → 6209 |
| CAN-box frames at 115200 | 7702 → 7154 | 7504 → 7029 |
| Asleep | 1298.6 → 1198.6 | 1296.0 → 1198.1 |
| Longest masked sequence | 16 → 16 | 15 → 15 |
| Observed peak stack B, idle | 404 → 380 | 312 → 288 |

The ring cursor change alone costs 12 instructions/ms at idle with Clang and 2
with GCC, and saves 82 and 103 at 115200. At 921600 baud and 12,000
instructions/ms the CPU is saturated: more bytes get through (5282 → 7357 of
18432 with Clang, 5930 → 7792 with GCC), but the longest tick delay rose from
117 to 122 ms and from 111 to 126 ms. At 24,000 instructions/ms every byte gets
through on both sides, and the longest delay fell from 114 to 32 ms and from
106 to 44 ms.

board_audio_test.py checks the pin, then record order on every tick. It fails on
the previous order with both compilers. Applied to 3567b75 alone, these changes
take the Clang default image from 50176 to 50220 B, over the CI limit.

All 282 warm scenarios of compare.py were run on the images before and after,
at 24,000 instructions/ms. Frames, pin order, PWM, flash writes and resets were
the same with both compilers, and no event moved by more than one 0.5 ms slice.

The emulator delivers interrupts only between slices. When a busy loop divides
evenly into the slice budget, every slice can end inside the same masked
section, and ticks are lost that hardware would take at the next CPSIE. The
patched GCC image did this at 24,000 instructions/ms and appeared to differ in
276 scenarios. Comparisons at a new speed must not end a slice with PRIMASK set.
