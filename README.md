# OpenFYT MCU

OpenFYT MCU is an open-source replacement microcontroller firmware and host simulation suite for FYT UIS7870 (`L7870`) automotive head units built around the Nations `N32G031` (ARM Cortex-M0, 64 KiB flash, 8 KiB SRAM).

There is also an experimental build for FYT UIS7862 (`L6315`) units with the same controller, with [known gaps](docs/user-guide.md#l6315-head-units-fyt-uis7862). See [OpenFYT vs. stock L6315](docs/l6315-comparison.md) for benefits and test results.

It is designed to work with the stock FYT Android services and the resident bootloader, and adds a start-up integrity check, automatic trial-mode rollback, crank-dip ride-through, closed-loop fan control, live hardware diagnostics, and a documented host extension protocol.

## Warnings: read before flashing

- **Flash at your own risk.** A failed or unsuitable flash can leave the head unit unusable. The recovery features cannot rescue every failure, and there is [no warranty](LICENSE).
- **Tested mainly in an emulator.** The current version has not been validated on a head unit. Results from one unit would not prove that it works on yours.
- **Use only on the [listed hardware](docs/user-guide.md#supported-hardware).** A matching platform tag does not prove that your board is wired the same way.
- **Keep a stock recovery USB stick** made for your exact unit, and complete the read-only checks in the [runbook](docs/single-unit-runbook.md) before you flash.
- **Video while driving:** if the handbrake wire is not connected, or handbrake reporting is off, the unit reports the handbrake as on. Android may then allow video while the car is moving. The driver must never watch video while driving. Check the wire and your local law.
- **Check the reversing camera and any parking tones** after flashing, while parked. Do not rely on them until you have.
- **Not certified, not affiliated.** OpenFYT has no automotive, safety, EMC or radio certification. It is an independent hobby project, not made, approved or supported by FYT or any vehicle or head-unit maker.

## Documentation

| Guide | Audience | Contents |
|---|---|---|
| [OpenFYT vs. Stock MCU](docs/comparison.md) | Owners, integrators | Side-by-side feature, safety, and behavior comparison against stock FYT MCU firmware |
| [User and bench guide](docs/user-guide.md) | Owners, testers | Supported hardware, building images, USB verification, `control.py` recipes, and feature configuration |
| [Extended protocol reference](docs/protocol.md) | App and tool developers | Byte-level framing and opcode reference for `0xF0` through `0xF6`, policy offsets, and event codes |
| [Single-unit bring-up runbook](docs/single-unit-runbook.md) | Bench engineers | Staged read-only checks, UART capture, SWD backup, and recovery procedure for single-unit testing |
| [Head-unit contract](specifications/head-unit.md) | Firmware contributors | Pin map, power state machine, host link commands, and restart semantics |
| [N32G031 target guide](target/n32g031/README.md) | Firmware contributors | Target build layout, emulator comparison commands, and source map |
| [Android companion and Route B updater](android/README.md) | Owners, Android developers | Building and installing `OpenFYT-Companion.apk`, live `0xF0`-`0xF6` UI, and Route B flashing |

## Compared with the stock MCU

The comparison is with stock build `2026.07.21`, run side by side with OpenFYT in a model of the chip. The full tables are in [docs/comparison.md](docs/comparison.md).

### The same with default settings

- Ignition, host power, suspend, sleep and wake, host heartbeat, soft off
- Sound enable, mute, amplifier, antenna, handbrake report, audio source and standby
- Illumination, reverse camera, LCD panel supply, button lights, fan, buzzer
- Steering keys (18 keys, learning, press, repeat and long press; key 0 always mode 2, keys 1–17 accept any mode byte 0–255, named modes 0–6), panel keys, rotary knob, infrared codes, screen position sent as infrared
- Host-key translation for the host-UART 142-record stock table (34 group-00 + 108 key-group records), PF6/PF7 indicator debounce and hazard reports, `0x0D` clock, `0x67` RAM-only baud, persistent panel schedule `97`; the TV/tuner PA11 encoder is included by default
- CAN-box data both ways, and updates through the resident bootloader

Small [deliberate differences](specifications/head-unit.md#deliberate-differences) apply. For example, a host that never answers with the ignition off is switched off.

### Remaining differences

The implemented stock behavior includes the 142-record host-key table, its verified source-dependent outputs, key modes, clock, RAM-only `0x67` writes, PF6/PF7 indicator inputs, panel `97`, stock reset/state handlers, trial retry and the 50 KiB layout. The model checks distinguish verified behavior from stock state that is only shadowed internally.

Remaining differences are documented in [docs/comparison.md](docs/comparison.md). They include the stock sleep branches not measured on hardware, touch-infrared edge cases, amplifier timing spread, the first IR leading edge, short `C6` zero-fill and the OpenFYT extensions. The migration-safe image includes the TV/tuner PA11 encoder. The stock command coverage is not a hardware compatibility guarantee.

### Added by OpenFYT

| Area | Additions |
|---|---|
| Recovery | CRC-32 check at every start, trial mode with hand-over to the bootloader (5 min first start, 2 min in 8 × 15 s slices per retry; silent-host retry works while trial is unproven), crash-streak fallback, optional key chord |
| Settings | Power-loss-safe log, one-time import of stock settings, stock settings area left untouched |
| Car behavior (off by default) | Supply thresholds, crank-dip ride-through, suspend delay, automatic fan, amplifier and unmute delays, mute in reverse |
| Lights and keys (off by default) | Button color, double click, tolerance, 8 steering-key macros |
| Diagnostics | Health report, live inputs, CAN-box counters, fault address and event log (`0xF0`–`0xF6`) |
| Tools | `control.py`, `bench.py`, Android companion app, variant tags, MIT-licensed source with tests |

See the [WK2 decoder matrix](docs/wk2-decoder.md) for Companion 0.7.0 development features and outstanding hardware checks.

## Quick start

### Prerequisites

- Host simulator and C tests: CMake 3.20+, a C17 compiler (Clang or GCC), Ninja, and Python 3.9+.
- N32G031 firmware build and emulator tests: Clang with `arm-none-eabi` target support, `ld.lld` (or Android NDK), and `prototype/virtual/requirements.txt`.
- Bench verification (`target/n32g031/bench.py`): Python 3 standard library only, no extra packages required.

### 1. Build and run the host test suite

Keep local builds under `build/`. Use `build/<name>` for each additional CMake configuration, such as `build/asan` or `build/m0`.

```sh
cmake -S . -B build -G Ninja
cmake --build build
ctest --test-dir build --output-on-failure -j 4
```

Run the synthetic power simulator with the included parking fixture:

```sh
./build/openfyt-sim < prototype/examples/parking.txt
```

### 2. Build the N32G031 firmware and verify the update image

> **Before you download or flash:** flashing is at your own risk and can leave the unit unusable. Read the [warnings](#warnings-read-before-flashing) first.

```sh
python3 -m pip install -r prototype/virtual/requirements.txt
cmake -S . -B build/m0 -G Ninja -DOPENFYT_EMULATE=ON -DPython3_EXECUTABLE="$(command -v python3)"
cmake --build build/m0
python3 target/n32g031/bench.py inspect-update build/m0/n32g031/Stm32ud.bin
```

To build for another FYT MCU branch (`SHTU`, `YIN`, `AYI`) or include the `E60` 360-camera tag:

```sh
python3 target/n32g031/build.py build/firmware-shtu --variant SHTU --e60
python3 target/n32g031/bench.py inspect-update build/firmware-shtu/Stm32ud.bin
```

You can also retarget a prebuilt OpenFYT `Stm32ud.bin` to match any unit's stock `Stm32ud.bin` without a compiler:

```sh
python3 target/n32g031/bench.py stamp-variant build/m0/n32g031/Stm32ud.bin --match-stock /path/to/stock/Stm32ud.bin -o build/firmware-matched/Stm32ud.bin
```

### 3. Inspect the running firmware in the emulator

```sh
python3 target/n32g031/control.py sim:build/m0/n32g031/openfyt.bin report
python3 target/n32g031/control.py sim:build/m0/n32g031/openfyt.bin diag
python3 target/n32g031/control.py sim:build/m0/n32g031/openfyt.bin blackbox
python3 target/n32g031/control.py sim:build/m0/n32g031/openfyt.bin features
```

### 4. Android companion app and Route B updater

> **The app can flash the MCU.** Flashing is at your own risk and can leave the unit unusable. Read the [warnings](#warnings-read-before-flashing) first.

Download the latest prebuilt APK from [GitHub Releases](https://github.com/NicolasKheirallah/OpenFYT-MCU/releases), or build it locally (requires JDK 21 and Android SDK platform 35 `build-tools/35.0.1`, no Gradle needed):

```sh
# Plain developer build: update signatures are not checked, and flashing unsigned
# files is refused unless you explicitly opt in with --allow-unsigned-flash.
./android/build.sh
./android/build.sh --allow-unsigned-flash   # explicit development flag for unsigned flashing
adb install -r android/OpenFYT-Companion.apk

# Signed flashing build: requires the OpenFYT release public key and APK signing credentials.
# Also set OPENFYT_APK_KEYSTORE, OPENFYT_APK_KEY_ALIAS and OPENFYT_APK_KEYSTORE_PASS.
OPENFYT_RELEASE_KEY=/path/to/public.pem bash android/build.sh --release
```

Plain builds without a release key fail closed at flash time: use `--release` with keys for signed flashing, or `--allow-unsigned-flash` only for explicit development use. The updater only offers stable (non-prerelease) GitHub releases for firmware and the APK. The companion app uses a dark interface based on Material 3, designed for 1280×720 and 2000×1200 landscape head units with a driver-side Navigation Rail, live `0xF0`–`0xF6` telemetry, categorized tactile policy tuning with Day/Night RGB preview, crash black-box timeline, and a stepped Route B MCU updater. See [android/README.md](android/README.md) for full details.

## Repository layout

| Path | Role |
|---|---|
| `android/` | OpenFYT Companion and Route B in-Android MCU updater (`org.openfyt.companion`, JVM tests, and `build.sh`) |
| `target/n32g031/app/` | Freestanding C17 firmware for the N32G031 (`board.c`, `core.c`, `audio.c`, `store.c`, `import.c`, `integrity.c`, `trial.c`, `image.c`, `start.S`) |
| `target/n32g031/bench.py` | Read-only verifier for `Stm32ud.bin`, USB roots, UART captures, SWD dumps, ADB/APK checks, and `stamp-variant` retargeting |
| `target/n32g031/control.py` | Host CLI for watching, querying, configuring, and updating the controller over serial or the emulator |
| `target/n32g031/bench/` | Read-only OpenOCD SWD backup scripts (`n32g031-swd.cfg`, `g1-backup.tcl`) |
| `target/n32g031/tests/` | Host C unit tests, scenario tests, and Cortex-M0 emulator tests |
| `prototype/` | Host power simulator (`openfyt-sim`), trace diffing tools, portable runtime, and virtual Cortex-M0 harness |
| `specifications/` | Formal contracts for power lifecycle, host link, settings storage, and JSONL trace schema |
| `docs/` | User guide, stock comparison, extended protocol reference, bring-up runbook, bench plans, and engineering audit |

## Verification and CI

GitHub Actions ([.github/workflows/test.yml](.github/workflows/test.yml)) runs four regular jobs plus a tag-gated release job:

- `test`: Debug and Release host builds with both GCC and Clang (`-Wall -Wextra -Wpedantic -Wconversion -Wshadow -Werror`) across four configurations.
- `sanitize`: AddressSanitizer and UndefinedBehaviorSanitizer (`-fsanitize=address,undefined -fno-sanitize-recover=all`) across all host C tests, including settings storage, stock import, and trial mode power-cut suites.
- `virtual`: Clang 23 and GNU Arm GCC Cortex-M0 firmware builds (enforcing the 50 KiB application-region/update limit, with size and stack reports), emulator suites, and packaging of all 16 MCU release archives as the `OpenFYT-MCU` artifact. The LLVM snapshot repository key fingerprint is verified; package versions from the rolling snapshot are not pinned by hash.
- `companion`: requires `virtual`, downloads the `OpenFYT-MCU` artifact, verifies the non-empty `dist/mcu/Stm32ud.bin` and passes it through `OPENFYT_TEST_IMAGE` to the applicable plain (non-tag) or signed release (`companion-v*` tag) build, runs the JVM tests, and executes `android/test/release.sh` as a packaging rehearsal. Companion tags verify the production APK certificate SHA-256 (`OPENFYT_EXPECTED_APK_CERT_SHA256`) and embedded update key before upload.
- `release` (tag-gated for `mcu-v*` and `companion-v*` only): runs in the GitHub `release` environment (configure required reviewers), verifies the component version and publishes the component; its `contents: write` permission is scoped to this job. The updater's GitHub release check skips prerelease entries for firmware and APK.

## Contributing and license

See [CONTRIBUTING.md](CONTRIBUTING.md) for contribution guidelines and testing requirements. OpenFYT MCU is released under the [MIT License](LICENSE).
