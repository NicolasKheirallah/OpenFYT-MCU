# OpenFYT MCU

OpenFYT MCU is an open-source replacement microcontroller firmware and host simulation suite for FYT UIS7870 (`L7870`) automotive head units built around the Nations `N32G031` (ARM Cortex-M0, 64 KiB flash, 8 KiB SRAM).

There is also an experimental build for UIS7862 (`L6315`, TS10) units with the same controller, with [known gaps](docs/user-guide.md#l6315-head-units-uis7862-ts10).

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
| [Extended protocol reference](docs/protocol.md) | App and tool developers | Byte-level framing and opcode reference for `0xF0` through `0xF4`, policy offsets, and event codes |
| [Single-unit bring-up runbook](docs/single-unit-runbook.md) | Bench engineers | Staged read-only checks, UART capture, SWD backup, and recovery procedure for single-unit testing |
| [Head-unit contract](specifications/head-unit.md) | Firmware contributors | Pin map, power state machine, host link commands, and restart semantics |
| [N32G031 target guide](target/n32g031/README.md) | Firmware contributors | Target build layout, emulator comparison commands, and source map |
| [Android companion and Route B updater](android/README.md) | Owners, Android developers | Building and installing `OpenFYT-Companion.apk`, live `0xF0`-`0xF4` UI, and Route B flashing |

## Compared with the stock MCU

The comparison is with stock build `2026.07.21`, run side by side with OpenFYT in a model of the chip. The full tables are in [docs/comparison.md](docs/comparison.md).

### The same with default settings

- Ignition, host power, suspend, sleep and wake, host heartbeat, soft off
- Sound enable, mute, amplifier, antenna, handbrake report, audio source and standby
- Illumination, reverse camera, LCD panel supply, button lights, fan, buzzer
- Steering keys (18 keys, learning, press, repeat and long press), panel keys, rotary knob, infrared codes, screen position sent as infrared
- CAN-box data both ways, and updates through the resident bootloader

Small [deliberate differences](specifications/head-unit.md#deliberate-differences) apply. For example, a host that never answers with the ignition off is switched off.

### Missing from OpenFYT

Three things in the stock firmware are not in OpenFYT:

| Missing | Stock command |
|---|---|
| Keys for a DVD drive, a TV tuner and a radio run by the MCU (about 140 requests) | `01 01`–`01 04`, `01 0A` |
| Messages with which stock answers those keys | `01 07 …`, `01 38 …`, `01 A1 02 …`, `01 03 82 …` |
| A few replies around the DVD source | [Smaller differences](docs/comparison.md#smaller-differences) |

The vendor's service uses these keys only for a DVD drive, a TV tuner or a radio that the MCU controls. A unit without them loses nothing. [Details](docs/comparison.md#what-stock-does-that-openfyt-does-not).

### Added by OpenFYT

| Area | Additions |
|---|---|
| Recovery | CRC-32 check at every start, trial mode with hand-over to the bootloader, crash-streak fallback, optional key chord |
| Settings | Power-loss-safe log, one-time import of stock settings, stock settings area left untouched |
| Car behavior (off by default) | Supply thresholds, crank-dip ride-through, suspend delay, automatic fan, amplifier and unmute delays, mute in reverse |
| Lights and keys (off by default) | Button color, double click, tolerance, 8 steering-key macros |
| Diagnostics | Health report, live inputs, CAN-box counters, fault address and event log (`0xF0`–`0xF4`) |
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
./android/build.sh
adb install -r android/OpenFYT-Companion.apk
```

The companion app uses a dark interface based on Material 3, designed for 1280×720 and 2000×1200 landscape head units with a driver-side Navigation Rail, live `0xF0`–`0xF4` telemetry, categorized tactile policy tuning with Day/Night RGB preview, crash black-box timeline, and a stepped Route B MCU updater. See [android/README.md](android/README.md) for full details and all screen previews.

| MCU Dashboard | Policy Tuning (Display & RGB) |
|---|---|
| ![OpenFYT Companion Dashboard](android/screenshots/dashboard.png) | ![OpenFYT Companion Policy RGB](android/screenshots/policy-rgb.png) |

| Crash Black-Box | Route B Updater |
|---|---|
| ![OpenFYT Companion Black-Box](android/screenshots/blackbox.png) | ![OpenFYT Companion Route B Updater](android/screenshots/updater.png) |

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

GitHub Actions ([.github/workflows/test.yml](.github/workflows/test.yml)) runs three CI jobs across six build configurations:

- Debug and Release host builds with both GCC and Clang (`-Wall -Wextra -Wpedantic -Wconversion -Wshadow -Werror`).
- AddressSanitizer and UndefinedBehaviorSanitizer (`-fsanitize=address,undefined -fno-sanitize-recover=all`) across all host C tests, including settings storage, stock import, and trial mode power-cut suites.
- Freestanding Cortex-M0 firmware build (enforcing the 47 KiB image limit) and emulator suites (`n32g031-image`, `n32g031-integrity`, `n32g031-import-image`, `n32g031-trial-image`).

## Contributing and license

See [CONTRIBUTING.md](CONTRIBUTING.md) for contribution guidelines and testing requirements. OpenFYT MCU is released under the [MIT License](LICENSE).
