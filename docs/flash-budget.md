# N32G031 flash budget

The [storage map](storage.md) gives the application 49,152 bytes. The release budget is 48,128 bytes, leaving 1,024 for urgent fixes. Measure `openfyt.bin` from the start of the vectors through the last loadable byte. The update file adds a checksum byte. ELF file size includes build metadata and summing sections misses holes.

## Authoritative baseline at branch HEAD 40034a8 (AIP-037)

Verified in an isolated build of commit `40034a8` (`cmake -S . -B /tmp/audio-impl-ci -G Ninja -DOPENFYT_EMULATE=ON`, Clang 23.1.0 and LLD 19.0.1):

| Measurement | Bytes |
|---|---:|
| `openfyt.bin` (sealed application) | 43,932 |
| `size` text (allocatable ROM sections) | 43,912 |
| `size` bss (`.bss` 5,128 + `.noinit` 28) | 5,156 |
| Flash margin vs 48,128 B release budget | 4,196 |
| Stack space | 3,016 |
| Minimum stack floor enforced by the linker | 1,536 |

The previous commit `72bb4d6` measured 44,200 B `openfyt.bin`, 44,180 B `size` text, 5,156 B `size` bss and 3,928 B flash margin; `40034a8` ("Tune inlining, drop `-fno-tree-forwprop` and check F1-F6 replies") saved 268 bytes. Later feature work must be measured against the current HEAD above, not against the historical `72bb4d6` numbers.

The 1,536 B stack floor is asserted in `target/n32g031/app/memory.ld:6-7,40` against `_stack = ORIGIN(RAM) + LENGTH(RAM)` (8 KiB SRAM minus the 32 B retained `KEEP` area). The build-time guard uses 5,156 + 1,536 = 6,692 B against a conservative 8,176 B RAM limit, leaving 1,484 B of margin.

Do not read the checked-in build directories as current measurements. `build-m0/` holds a stale 47,616 B image from before the size review; `build/` holds a stale 23,284 B image that also fails `board_audio_test.py`. Both predate `40034a8` and are not release candidates. Always build into a fresh directory before quoting a size.

## Full-feature measurements

Same application sources on both sides, Clang 23.1.0 or Arm GCC 16.2.0 with LLD 19.0.1. The comparison uses the working tree from December 27, 2026. Compiler versions, alignment and source changes affect the result. Negative margins indicate a build that would fail the default size check.

| Build | Before | After | Saved | Margin before | Margin after |
|---|---:|---:|---:|---:|---:|
| Clang | 47,880 | 47,488 | 392 | 248 | 640 |
| Clang with example settings | 48,248 | 47,860 | 388 | −120 | 268 |
| GCC | 47,324 | 47,132 | 192 | 804 | 996 |
| GCC with example settings | 47,676 | 47,488 | 188 | 452 | 640 |

The Clang example now fits with 1,292 physical bytes remaining. Only 268 of those are available for ordinary development. Include this build in size reviews. The full-feature default alone understates the pressure by 372 bytes.

After these measurements the power management was rewritten: Clang 47,236 bytes, 47,608 with the example settings; GCC 47,212 and 47,568. Its tables fill the space after the vectors to 319 of 320 bytes, so the pin table of `board.c` is back in the main region.

Four Clang options were then added in `toolchain()` of `build.py`, on that same source. GCC builds do not change.

| Build | Before | After | Saved | Margin before | Margin after |
|---|---:|---:|---:|---:|---:|
| Clang | 47,236 | 46,060 | 1,176 | 892 | 2,068 |
| Clang with example settings | 47,608 | 46,420 | 1,188 | 520 | 1,708 |

Closing the gaps to stock 2026.07.21 then added about 2 KB. More size options for both compilers, shared two- and three-byte replies and status replies built from field tables made room for it. Measured on December 28, 2026, with Clang 23.1.0, Arm GCC 16.2.0 and the GCC 13.2.1 of Ubuntu 24.04, which CI uses:

| Build | Before | After | Margin after |
|---|---:|---:|---:|
| Clang | 46,060 | 46,824 | 1,304 |
| Clang with example settings | 46,420 | 47,212 | 916 |
| GCC 16 | 47,212 | 47,000 | 1,128 |
| GCC 16 with example settings | 47,568 | 47,352 | 776 |
| GCC 13 | | 47,476 | 652 |
| GCC 13 with example settings | | 47,828 | 300 |

GCC 13 with the example settings is the tightest build. Its images are several hundred bytes larger than those of GCC 16, so a size measured with a newer GCC does not show that CI will pass.

A size review of every source file followed, on the source that also builds for L6315. Measured on December 28, 2026, with Clang 23.1.0 and Arm GCC 16.2.0:

| Build | Before | After | Saved | Margin after |
|---|---:|---:|---:|---:|
| Clang | 46,828 | 44,652 | 2,176 | 3,476 |
| Clang with example settings | 47,216 | 45,044 | 2,172 | 3,084 |
| Clang for L6315 | 45,752 | 43,740 | 2,012 | 4,388 |
| GCC 16 | 47,012 | 43,912 | 3,100 | 4,216 |
| GCC 16 with example settings | 47,364 | 44,268 | 3,096 | 3,860 |
| GCC 16 for L6315 | 45,956 | 43,024 | 2,932 | 5,104 |

Seven inlining changes then saved another 292 bytes with Clang 23.1.0 and 60 with GCC 16.2.0: `input_changes`, `heard_in`, `power_mgr_cmd`, `send_audio_trace` and `speed_up` are allowed to merge into their callers, while `distance` and `alive` stay separate. In the emulator a millisecond awake takes 4,027 instead of 4,066 instructions with Clang, and asleep 1,218 instead of 1,259; GCC is 4,003 / 1,134 against 4,003 / 1,136.

`-fno-tree-forwprop` is no longer in the GCC options. With it, removing `APART` from `cmd_hi` made GCC 16 produce a 37,752-byte image with the whole `F1`–`F6` dispatcher gone. Leaving the option out restores the dispatcher for 336 bytes with GCC 16: 44,188 bytes by default and 44,544 with the example settings, still well inside the 48,128 budget. `build.py` now runs `tests/commands_test.py` after every build. It sends one request for each of `F1` to `F6` in the machine model and requires the reply advertised by `F4 02`, so a missing dispatcher fails the build instead of shipping. The check fails on the 37,752-byte image.
Removing the options that moved the LCD panel's supplies saved another 452 bytes with Clang 23.1.0 and GCC 16.2.0. With both changes the four builds above are 43,932, 44,324, 43,724 and 44,080 bytes.

## Where the savings came from

1. The first 512 bytes contain 192 bytes of vectors and previously held 129 bytes of power tables. The linker now places selected immutable baud, frame sync, timer offset, source, pin and color tables there too. The region after the vectors then used 317 of 320 bytes including alignment. Relinking the original Clang objects alone reduced the image to 47,692 bytes, saving 188. GCC saved 192. Keep the overflow assertion. Check the map after toolchain upgrades because compiler-generated names can change.
2. Compiling only Clang's `core.c` with `-fno-jump-tables` saved another 204 bytes. GCC already uses this option. Comparisons can change dispatch latency. Check busy UART traffic and control-loop timing on hardware before release.
3. `-fno-jump-tables` for every Clang file, `-inline-threshold=-10`, `-disable-lsr` and `-consthoist-gep` saved another 1,176 bytes. The last three follow `-mllvm`: they are internal to Clang, so measure again after an upgrade. Without one of them the image is 46,644, 46,672 or 46,188 bytes in that order, and inline thresholds of −20, −15, −5 and 0 were all larger than −10. In the emulator a control tick awake takes 2,362 instructions instead of 2,395, and a millisecond asleep 1,092 instead of 1,039. The effect on standby current was not measured.
4. `-split-spill-mode=size`, `-join-globalcopies`, `-disable-machine-licm` and `-sink-common-insts` for Clang save about 270 bytes. The GCC options in `toolchain()` were picked by measuring one at a time with GCC 13: `--param=max-crossjump-edges=1000` saves 168 with GCC 13. Measure again after an upgrade.
5. Several status replies copied their fields one by one. `core_pack()` now copies them from tables of offsets and types. This saved about 200 bytes with Clang and 300 with GCC 16. The old and the new code gave the same bytes for 4,000 random states.
6. The size review saved about 2,200 bytes with Clang and 3,100 with GCC 16:
   - The Cortex-M0 reaches only the first 32 bytes, halfwords or words behind a pointer with a short instruction. The fields of `Core` are now sorted by size, small and busy ones first. Add new fields to the group of their size.
   - Limits of settings are checked against tables of bytes. The power limits take two bytes for each field instead of four, which leaves 18 bytes free after the vectors.
   - `board.c` reads a peripheral's registers through one base pointer. Shared helpers start a DMA channel, wait for a clock and stop all peripherals. A pin is one byte.
   - The five `F6` requests that change settings share one trial copy and one check. The `F5` requests check their length in one table.
   - Remainders and one division by 10,000 no longer call the division routine.

The fixed header still begins at offset 0x200, the integrity fields at 0x304 and reset code at 0x340. Clang's BSS is 5,144 bytes and retained state 28 bytes. The settings journal, trial rollback log and stock settings occupy separate pages and remain intact.

## Next consolidation work

The Clang map attributes 24,914 bytes of linked code and constants to core, 7,030 to power management, 6,723 to board and 1,728 to audio. These figures exclude linker padding.

| Priority | Candidate | Experiment and acceptance criteria |
|---|---|---|
| 1 | Host command dispatch | Group cases that share length checks and response layouts. Compare every accepted and malformed packet, including silent rejection, side effects and byte order. Measure table bytes as well as code. |
| 2 | Core tick and outputs | Use the disassembly to identify repeated operations. Extract one repeated sequence at a time and check stack high-water usage, GPIO ordering, wake latency and CAN reception. Keep volatile accesses in order. |
| 3 | Toolchain | Recheck optimization choices on each supported compiler. An exploratory Clang build with inlining disabled grew by over 700 bytes. On the source before v0.5.0, compiling core, audio and power management as one file saved nothing on top of the options above. LTO could not be evaluated with LLVM 23 bitcode and LLD 19. Retest with matching versions and verify the early integrity code and fixed fields. |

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

## Budget enforcement

`.github/workflows/check_flash_budget.py` reads the built `openfyt.bin` and `openfyt.elf` with Python 3 stdlib only and fails if the sealed image exceeds 48,128 B or if allocatable NOBITS (`size` bss) plus the 1,536 B minimum stack exceeds 8,176 B. It prints the actual margins and points to this document on failure.

Exact enforcement command, from the repository root:

```sh
python3 .github/workflows/check_flash_budget.py <build>/n32g031/openfyt.bin <build>/n32g031/openfyt.elf
```

With `-DOPENFYT_EMULATE=ON`, `cmake --build` runs the check on the generated N32G031 image and `ctest -R n32g031-budget` reruns it:

```sh
cmake -S . -B /tmp/audio-impl-ci -G Ninja -DOPENFYT_EMULATE=ON -DPython3_EXECUTABLE="$(command -v python3)"
cmake --build /tmp/audio-impl-ci
ctest --test-dir /tmp/audio-impl-ci -R n32g031-budget --output-on-failure
```

CI also runs the helper on the Clang and GCC standalone images in the `Flash and RAM budget` step of `.github/workflows/test.yml`. No new packages are needed.
