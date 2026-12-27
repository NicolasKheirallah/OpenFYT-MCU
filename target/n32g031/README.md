# Replacement application for the N32G031 head-unit controller

A complete application for the 64 KB / 8 KB N32G031 controller. It replaces the original application, keeps the resident bootloader, and uses the original serial protocol. See the [specification](../../specifications/head-unit.md).

> **Flash at your own risk: it can leave the unit unusable.** An earlier build has started on one unit. The current version has been tested only in a machine model and compared with one original build. Your unit may run another. It is not certified and not affiliated with FYT. Read the [warnings](../../README.md#warnings-read-before-flashing) first.

It was written with knowledge of the original firmware, so it is reference-side work and not an independent implementation. See [provenance](../../docs/provenance.md). No original code or image is included.

## Build and test

Needs Clang, ld.lld, Python 3.9+ and `prototype/virtual/requirements.txt`.

```sh
python3 build.py out
python3 build.py out-shtu --variant SHTU --e60
python3 tests/image_test.py out/openfyt.bin
python3 tests/control_test.py out/openfyt.bin out/Stm32ud.bin
python3 bench.py inspect-update out/Stm32ud.bin
```

You can also retarget a prebuilt `Stm32ud.bin` to another FYT branch (`SHTU`, `YIN`, `AYI`, or any stock image) without recompiling:

```sh
python3 bench.py stamp-variant out/Stm32ud.bin --match-stock /path/to/stock/Stm32ud.bin -o out-matched/Stm32ud.bin
```

`out/Stm32ud.bin` is the update file. With `-DOPENFYT_EMULATE=ON`, CTest runs everything. If you have an original image, pass it to compare both firmwares in about 200 scenarios and to test installing and going back:

```sh
cmake -S ../.. -B ../../build-m0 -DOPENFYT_EMULATE=ON \
  -DOPENFYT_ORIGINAL_HEX=/path/to/original.hex -DOPENFYT_ORIGINAL_UPDATE=/path/to/original/Stm32ud.bin
```

## Use it from a computer

`control.py` talks to the controller over a 3.3 V serial adapter that takes the place of the head unit's processor. Never connect it in parallel with a processor that is driving the same line. `sim:` runs the built image in the model instead.

```sh
python3 control.py sim:out/openfyt.bin report
python3 control.py sim:out/openfyt.bin set brightness 40
python3 control.py sim:out/openfyt.bin watch --seconds 10
python3 control.py /dev/cu.usbserial-1 install out/Stm32ud.bin --original /path/to/original/Stm32ud.bin
```

`install` checks both files and asks for a typed confirmation. An interrupted installation leaves the bootloader in control, so run it again. To go back, install the original file the same way.

## Files

| File | Content |
|---|---|
| app/core.c | All behavior, without hardware access. Also runs inside MCU Desk (companion Android simulator app) |
| app/board.c | Registers, interrupts, watchdog, recovery |
| app/audio.c | Audio options, gain, amplifier state, timeline and counters |
| app/store.c | Settings log in four flash pages (`0x0800E000`–`0x0800E7FF`) |
| app/import.c | One-time, read-only import of original settings from `0x0800F000` |
| app/integrity.c | Start-up CRC-32 image check; hands over to the bootloader on mismatch |
| app/trial.c | Trial mode in `0x0800E800`–`0x0800EFFF`; hands over to the bootloader if the host is not proven |
| app/image.c | Bootloader header fields, version tag and CRC-32 metadata |
| scenario.c, scenarios/ | Timestamped [scenarios](scenarios/README.md) with expectations, shared with MCU Desk |
| machine.py | Chip model used by the tests |
| update.py, control.py | Update protocol, and the computer tool |
| bench.py | Read-only verifier for update files, UART captures, SWD dumps, ADB/APK checks, and variant stamping |
| bench/ | Read-only OpenOCD SWD backup scripts (`n32g031-swd.cfg`, `g1-backup.tcl`) |

## Before a first installation

The [single-unit runbook](../../docs/single-unit-runbook.md) is the procedure. No spare board is assumed, so a failure happens to your only unit. In short:

1. Identify the controller marking and board revision. The family check in the bootloader is not enough.
2. Read out the complete flash and option bytes if protection allows. Do not change protection.
3. Bring the unit to the original build that this application was compared with, through the normal update route. If you have no image of the build it runs now, that step cannot be undone.
4. Confirm that every function works on that build.
5. Only then consider the replacement. Every write needs its own decision.
