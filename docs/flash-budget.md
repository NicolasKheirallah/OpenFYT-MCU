# N32G031 flash budget

The [storage map](storage.md) gives the application 51,200 bytes (50 KiB) at `0x08002000`–`0x0800E7FF`. Normal release builds use a stricter default of 50,688 bytes (`0xC600`) so the one settings page that survives a 4+4-layout upgrade at `0x0800E600` is not overwritten. `APP_LIMIT` is 51,200 and `FLASH_LIMIT` enforces the physical region. `build.py --max-size 51200` opts an optional image into the rest of the region. `--dsp-gate` and `--tv-ir` do so by themselves, with a warning. Such an image cannot migrate the old E600 settings page, so Companion blocks such images for installed mcu-v0.6.0/0.6.1 releases and requires acknowledgement elsewhere. OpenFYT's settings log occupies the next two pages (`0x0800E800`–`0x0800EBFF`), its trial log the following two (`0x0800EC00`–`0x0800EFFF`), and stock settings at `0x0800F000`–`0x0800FFFF` are never written. Measure `openfyt.bin` from the start of the vectors through the last loadable byte. The update file adds a checksum byte (maximum 51,201 bytes).

## Default L7870 build

CI caps the default application at 50,688 bytes on both Clang and Arm GCC, the same as the build default. This leaves the 512 bytes reserved for settings migration. During 0.7.0 development the cap was 50,176 bytes. The default allows three amplifier starts per minute with 30 seconds of additional backoff. The MainServer DSP heartbeat and TV tuner encoder require explicit `--dsp-gate` and `--tv-ir` flags respectively, on every platform.

Builds with either flag are optional. `build.py` warns when one is over 50,688 bytes, because it then overwrites the old settings page. When one does not fit the 51,200-byte slot, `build.py` writes no image, prints a warning and exits with status 3. CI shows both warnings and carries on. Any other build still fails at its limit.

### Current sizes

Sizes of 0.7.1, measured on 2027-01-02 with Clang 23.1.8 and GCC 16.2.0, the versions that CI uses. Every other size table in this file is a dated measurement of older sources. The named profiles are in [firmware profiles](firmware-profiles.md).

| Application | Clang | Arm GCC | Limit | 0.7.0, Clang / GCC |
|---|---:|---:|---:|---:|
| Default | 49,472 B | 49,320 B | 50,688 B | 50,432 / 50,336 |
| Example settings | 49,680 B | 49,500 B | 51,200 B | 50,640 / 50,512 |
| DSP gate | 49,996 B | 50,056 B | 51,200 B | 50,984 / 51,004 |
| No amplifier cycle limit | 49,148 B | 49,104 B | 50,688 B | 50,140 / 50,092 |
| L6315 | 49,212 B | 49,032 B | 50,688 B | 50,172 / 50,068 |
| TV infrared | 49,776 B | 49,644 B | 51,200 B | 50,732 / 50,656 |
| DSP gate and TV infrared | 50,244 B | 50,164 B | 51,200 B | 51,212* / 51,112 |
| L6315, DSP gate, TV infrared and three amplifier starts per minute | 50,348 B | 50,244 B | 51,200 B | 51,304* / 51,264* |

The default leaves 1,216 B with Clang and 1,368 B with GCC below the cap. Every build in this table now links and stays under 50,688 B, so none of them overwrites the old settings page. An asterisk marks a 0.7.0 image that did not link: the figure adds the overflow reported by the linker to 51,200 B.

### Stock FYT MainServer toolchain comparison

Use `python3 target/n32g031/build.py build/l7870-stock/default --platform L7870 --compiler gcc` for the smallest tested build. Add `--tv-ir` for the tuner and write it into a separate directory. Both use the hardware DSP without the OpenFYT heartbeat. Both keep all other Full options and three-start amplifier protection.

The measurements below were made on 2027-01-01, during 0.7.0 development, when the CI cap was 50,176 bytes. They are raw application bytes for NOR with the standard camera. Both compilers used LLD 23.1.8 except in the first row. The original size flags were the starting point for each independent experiment.

| Experiment | Clang | Clang + TV | Arm GCC | Arm GCC + TV |
|---|---:|---:|---:|---:|
| Clang 23.1.0 or GCC 16.2, LLD 22.1.8 | 49,916 | 50,144 | 49,772 | 49,904 |
| Clang 23.1.8 or GCC 16.2 | 49,916 | 50,144 | 49,772 | 49,904 |
| Safe identical code folding | 49,916 | 50,144 | 49,772 | 49,904 |
| Application LTO | 51,820* | 52,016* | 49,944 | 50,088 |
| LTO on core, power and audio only | 51,188 | 51,504* | 49,980 | 50,124 |
| Clang machine outliner or GCC -Oz | 49,916 | 50,144 | 49,772 | 49,904 |
| Selected GCC per-file flags | | | **49,732** | **49,860** |

An asterisk marks a rejected link. The figure adds the reported overflow to 51,200 bytes. Clang application LTO kept the runtime helpers native because including them lost Arm ABI symbols. GCC used a relocatable LTO link before LLD. Both kept the image fields and integrity checks outside LTO. Safe folding saved no space. The selected GCC flags tuned power, board and audio code only for stock L7870 with cycle limit three. They saved 40 bytes by default and 44 bytes with TV IR. Every build uses per-file flags now.

## Report timing trim (2027-01-02)

The stock-compatible report timing first overflowed the slot. Rules that served one or two comparison scenarios each were removed, and every build now uses the size flags measured on the default profile. Sizes come from Clang 23.1.8 and GCC 16.2. They predate the trial prompt fix of the same day, which saved another 44 to 56 B in the builds CI measures: the 0.7.0 default is 50,432 B with Clang and 50,336 B with GCC.

| Application | Clang | Arm GCC | Limit |
|---|---:|---:|---:|
| Default | 50,488 B | 50,380 B | 50,688 B |
| Example settings | 50,696 B | 50,556 B | 51,200 B |
| DSP gate | 51,040 B | 51,048 B | 51,200 B |
| No amplifier cycle limit | 50,196 B | 50,136 B | 50,688 B |
| L6315 | 50,228 B | 50,112 B | 50,688 B |
| TV infrared | 50,788 B | 50,700 B | 51,200 B |
| DSP gate and TV infrared | 51,268 B, does not link | 51,156 B | 51,200 B |
| L6315, DSP gate and TV infrared | 51,360 B, does not link | 51,308 B, does not link | 51,200 B |

The default left 200 B with Clang and 308 B with GCC. TV infrared was 100 B and 12 B over the cap, and the DSP gate 352 B and 360 B. L6315 no longer includes TV infrared by default, which saves 252 B and 280 B. Sizes of images that do not link add the overflow reported by the linker to 51,200 B. The L6315 combination did not link in 0.7.0 either: it was 248 B over with Clang and 80 B with GCC.

These figures include two later savings. A shorter frame header routine saves 20 to 24 B with Clang and 12 B with GCC. Reordering same-size fields of `Core` puts the most used ones within reach of short Thumb-1 loads and saves about 40 to 120 B more, depending on the build. RAM use is unchanged. Moving the two TV infrared state bytes into an alignment gap was rejected: it saved 28 B with Clang but added 60 B with GCC in the TV infrared build.

## Earlier TV-enabled baseline (2027-01-01)

The measured L7870 snapshot includes TV infrared and rejects incomplete fixed-width commands. It includes the two-page settings log and the bounded audio delay before an erase. Use the CI budget output for the tag being released.

| Application | Clang 23.1 | Arm GCC 16.2 | Limit |
|---|---:|---:|---:|
| Default | 49,856 B | 49,544 B | 50,688 B |
| Remaining default space | 832 B | 1,144 B | |
| DSP gate | 50,336 B | 50,048 B | 50,688 B |
| DSP gate and amplifier cycle limit 3 | 50,644 B | 50,404 B | 50,688 B |
| RAM including 1,536 B stack (default) | 6,832 B | 6,824 B | 8,160 B |
| RAM including 1,536 B stack (combined) | 6,872 B | 6,864 B | 8,160 B |

The combined image keeps TV infrared, CAN, power management, macros and audio history. It leaves 556 B with Clang and 796 B with GCC in physical flash, including the 512 B reserved for migration. That leaves 44 B and 284 B respectively for growth within the release budget. The local linker was LLD 22.1.8. Both builds reserve 28 B of retained state in the separate 32 B KEEP area. Use a matching DSP host and check the legacy migration restriction above before installing.

From the repository root, build this combination with either compiler by setting `--compiler` to `clang` or `gcc`.

```sh
python3 target/n32g031/build.py build/l7870-full/clang --platform L7870 --compiler clang --profile full --dsp-gate --tv-ir
```

Snapshot fingerprint on top of `39326fef` is `349717964422f17e65b5ab9493cd35c69a51ea75b6f5ff088f954732d3986dca`. To reproduce the fingerprint, sort the repository-relative paths of the files directly under `target/n32g031/app`, plus `target/n32g031/{build,presets}.py` and `prototype/runtime/crc.{c,h}`. For each path concatenate its UTF-8 bytes, a zero byte and the binary SHA-256 digest of the contents. Hash the resulting stream with SHA-256.

The 1,536 B stack floor is asserted in `target/n32g031/app/memory.ld` against `_stack = ORIGIN(RAM) + LENGTH(RAM)` (8 KiB SRAM minus the 32 B retained `KEEP` area). The CI guard computes the allocatable `.data` + `.bss` span below `_stack`, excludes `.noinit` in `KEEP`, checks the 1,536 B stack reservation against 8,160 B, and verifies the vector stack word against `_stack`.

Build into a fresh directory under `build/` before quoting a size. Local images may predate the latest source changes. `--without` leaves optional parts out ([measured savings](firmware-profiles.md#individual-savings)). The L7870 audio packaging script builds with the DSP gate, so both TV IR variants may use the full physical region with a warning, and one that does not fit is skipped. The CI measurements of example settings, of builds without cycling protection and of each exclusion with the DSP gate also allow the full region.

## What changed with the 50 KiB layout

The previous layout gave the application at most 48 KiB (`0x08002000`–`0x0800DFFF`) with a 48,128-byte release budget and four pages each for the settings log (`0x0800E000`–`0x0800E7FF`) and trial log (`0x0800E800`–`0x0800EFFF`). The stock 2026.07.21 compatibility work needed the extra space, so the layout moved to:

| Range | Content |
|---|---|
| `0x08002000`–`0x0800E7FF` | Application, 50 KiB (51,200 bytes) |
| `0x0800E800`–`0x0800EBFF` | Settings log, 2 pages of 512 |
| `0x0800EC00`–`0x0800EFFF` | Trial log, 2 pages of 512 |
| `0x0800F000`–`0x0800FFFF` | Stock settings, never written |

The 2+2 page logs reduce wear headroom compared with the old 4+4-page layout, and the larger application region overwrites the old OpenFYT logs at `0x0800E000`–`0x0800EFFF` on the first update. See the migration note in [the firmware changelog](../target/n32g031/CHANGELOG.md) and [storage.md](storage.md).

## Historical measurements (earlier 48 KiB layout)

These numbers were measured against the earlier 48,128 B budget and are kept as engineering history only; their margins are not comparable with the current 50 KiB budget.

- Authoritative baseline at branch HEAD `40034a8` (AIP-037): 43,932 B `openfyt.bin`, 43,912 B `size` text, 5,156 B bss, 1,484 B RAM margin. Later 0.6.2 builds measured 47,604 B default, 47,964 B with amplifier cycling protection and 48,120 B with the DSP gate.
- The early power-management and stock-gap closure passes, the four Clang size options in `toolchain()`, the two/three-byte reply sharing, and the status-table refactor reduced the image from the high 47 KB range to the mid-43 KB range; the stock 2026.07.21 compatibility work then added roughly 2 KB. The tactics remain valid: keep hot immutable tables in the 320-byte gap after the vectors and check the `.gap` assertion, use `-fno-jump-tables` for Clang's `core.c` (GCC already does), keep the Clang size options in `toolchain()`, and prefer shared reply helpers and table-driven packing.

## Reproduce from the repository root

```sh
for compiler in clang gcc; do
    python3 target/n32g031/build.py "build/size-$compiler" --compiler "$compiler"
    python3 target/n32g031/build.py "build/size-$compiler-settings" --compiler "$compiler" \
        --max-size 51200 --settings target/n32g031/settings.example.json
    arm-none-eabi-size -A "build/size-$compiler/openfyt.elf"
    arm-none-eabi-nm -S --size-sort -t d "build/size-$compiler/openfyt.elf" | tail -25
done
```

Inspect each `openfyt.map` for table placement. Keep the normal budget for release builds. The former `--max-size 49152` historical comparison flag is below the current default and will usually fail the build now; use it only for a deliberately limited measurement.

## Budget enforcement

`.github/workflows/check_flash_budget.py` reads the built `openfyt.bin` and `openfyt.elf` with Python 3 stdlib only and fails if the sealed image exceeds 51,200 B (50 KiB app region `0x08002000`–`0x0800E7FF`), if the `.data`/`.bss` span plus the 1,536 B minimum stack exceeds the 8,160 B stack window, or if the vector stack pointer differs from `_stack`. It prints actual flash and RAM margins and points to this document on failure.

Exact enforcement command, from the repository root:

```sh
python3 .github/workflows/check_flash_budget.py <build>/n32g031/openfyt.bin <build>/n32g031/openfyt.elf
```

With `-DOPENFYT_EMULATE=ON`, `cmake --build` runs the check on the generated N32G031 image. `ctest -R n32g031-budget` only confirms that it passed:

```sh
cmake -S . -B /tmp/audio-impl-ci -G Ninja -DOPENFYT_EMULATE=ON -DPython3_EXECUTABLE="$(command -v python3)"
cmake --build /tmp/audio-impl-ci
ctest --test-dir /tmp/audio-impl-ci -R n32g031-budget --output-on-failure
```

CI also runs the helper on the Clang and GCC standalone images in the `Flash and RAM budget` step of `.github/workflows/test.yml`. No new packages are needed.
