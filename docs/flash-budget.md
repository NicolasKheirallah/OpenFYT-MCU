# N32G031 flash budget

The [storage map](storage.md) gives the application 49,152 bytes. The release budget is 48,128 bytes, leaving 1,024 for urgent fixes. Measure `openfyt.bin` from the start of the vectors through the last loadable byte. The update file adds a checksum byte. ELF file size includes build metadata and summing sections misses holes.

## Full-feature measurements

Same application sources on both sides, Clang 23.1.0 or Arm GCC 16.2.0 with LLD 19.0.1. The comparison uses the working tree from December 27, 2026. Compiler versions, alignment and source changes affect the result. Negative margins indicate a build that would fail the default size check.

| Build | Before | After | Saved | Margin before | Margin after |
|---|---:|---:|---:|---:|---:|
| Clang | 47,880 | 47,488 | 392 | 248 | 640 |
| Clang with example settings | 48,248 | 47,860 | 388 | −120 | 268 |
| GCC | 47,324 | 47,132 | 192 | 804 | 996 |
| GCC with example settings | 47,676 | 47,488 | 188 | 452 | 640 |

The Clang example now fits with 1,292 physical bytes remaining. Only 268 of those are available for ordinary development. Include this build in size reviews. The full-feature default alone understates the pressure by 372 bytes.

## Where the savings came from

1. The first 512 bytes contain 192 bytes of vectors and previously held 129 bytes of power tables. The linker now places selected immutable baud, frame sync, timer offset, source, pin and color tables there too. The region after the vectors now uses 317 of 320 bytes including alignment. Relinking the original Clang objects alone reduced the image to 47,692 bytes, saving 188. GCC saved 192. Keep the overflow assertion. Check the map after toolchain upgrades because compiler-generated names can change.
2. Compiling only Clang's `core.c` with `-fno-jump-tables` saved another 204 bytes. GCC already uses this option. Comparisons can change dispatch latency. Check busy UART traffic and control-loop timing on hardware before release.

The fixed header still begins at offset 0x200, the integrity fields at 0x304 and reset code at 0x340. Clang's BSS remained 5,128 bytes and retained state 28 bytes. The settings journal, trial rollback log and stock settings occupy separate pages and remain intact.

## Next consolidation work

The optimized Clang map attributes 28,332 bytes of linked code and constants to core, 7,155 to board, 5,435 to power management and 1,946 to audio. These figures exclude linker padding. Function sizes include inlined callees.

| Priority | Candidate | Experiment and acceptance criteria |
|---|---|---|
| 1 | Host command dispatch (3,348 bytes) and power commands (1,984) | Group cases that share length checks and response layouts. Compare every accepted and malformed packet, including silent rejection, side effects and byte order. Measure table bytes as well as code. |
| 2 | Core tick (3,656), board main (3,052) and outputs (2,216) | Use the disassembly to identify repeated operations. Extract one repeated sequence at a time and check stack high-water usage, GPIO ordering, wake latency and CAN reception. Keep volatile accesses in order. |
| 3 | CAN service | The watchdog and baud probe have identical five-byte initialization frames. Share the constant while keeping independent timers. The two one-byte ACK constants offer little space. Check the final image because alignment can absorb small savings. |
| 4 | Toolchain | Recheck optimization choices on each supported compiler. An exploratory Clang build with inlining disabled grew by over 700 bytes. LTO could not be evaluated with LLVM 23 bitcode and LLD 19. Retest with matching versions and verify the early integrity code and fixed fields. |

Removing host tests, Android code or documentation cannot shrink this image. The build already garbage-collects unused sections. Larger buffers in BSS cost RAM, and reducing them could lose frames. Avoid reclaiming log pages or raising the release budget to meet a size target.

## Reproduce from the repository root

```sh
for compiler in clang gcc; do
    python3 target/n32g031/build.py "build/size-$compiler" --compiler "$compiler"
    python3 target/n32g031/build.py "build/size-$compiler-settings" --compiler "$compiler" \
        --settings target/n32g031/settings.example.json
    arm-none-eabi-size -A "build/size-$compiler/openfyt.elf"
    arm-none-eabi-nm -S --size-sort -t d "build/size-$compiler/openfyt.elf" | tail -25
done
```

Inspect each `openfyt.map` for table placement. For a historical comparison only, use `--max-size 49152` in a scratch directory to measure an over-budget baseline. Keep the normal budget for release builds.
