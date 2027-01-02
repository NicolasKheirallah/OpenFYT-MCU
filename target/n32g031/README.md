# Replacement application for the N32G031 head-unit controller

A complete application for the 64 KB / 8 KB N32G031 controller. It replaces the original application, keeps the resident bootloader, and uses the original serial protocol. See the [specification](../../specifications/head-unit.md).

> **Flash at your own risk: it can leave the unit unusable.** An earlier build has started on one unit. The current version has been tested only in a machine model and compared with one original build. Your unit may run another. It is not certified and not affiliated with FYT. Read the [warnings](../../README.md#warnings-read-before-flashing) first.

It was written with knowledge of the original firmware, so it is reference-side work and not an independent implementation. See [provenance](../../docs/provenance.md). No original code or image is included.

## Build and test

Needs Clang 23 (the version from Ubuntu 24.04 makes an image over the size limit), ld.lld, Python 3.9+ and `prototype/virtual/requirements.txt`.

```sh
python3 build.py ../../build/firmware
python3 build.py ../../build/firmware-shtu --variant SHTU --e60
python3 build.py ../../build/firmware-l6315 --platform L6315       # FYT UIS7862, experimental
python3 tests/image_test.py ../../build/firmware/openfyt.bin
python3 tests/control_test.py ../../build/firmware/openfyt.bin ../../build/firmware/Stm32ud.bin
python3 bench.py inspect-update ../../build/firmware/Stm32ud.bin
```

For stock L7870 with the three-start amplifier limit, the builder selects Arm GCC 16.2.0 (`-Os`) when available. It gave the smallest [measured images](../../docs/flash-budget.md#stock-fyt-mainserver-toolchain-comparison) with and without `--tv-ir`. Other configurations and compiler versions default to Clang (`-Oz`). Both link with `ld.lld`. Choose explicitly with `--compiler gcc` or `--compiler clang`, or set `OPENFYT_COMPILER` for builds and tests. `OPENFYT_GCC` names another GCC binary. Always build through `build.py`: it writes the length and CRC that the application checks at start-up, and without them it goes to the bootloader.

```sh
python3 build.py ../../build/firmware-gcc --compiler gcc
```

Repeated CI/package builds may set `OPENFYT_OBJECT_CACHE` to a temporary directory. The cache keys include the compiler, flags, defines, source bytes and firmware headers; cached and uncached images must be byte-identical. `.github/scripts/package-mcu.sh` creates and removes its own cache automatically.

You can also retarget a prebuilt `Stm32ud.bin` to another FYT branch (`SHTU`, `YIN`, `AYI`, or any stock image) without recompiling:

```sh
python3 bench.py stamp-variant ../../build/firmware/Stm32ud.bin --match-stock /path/to/stock/Stm32ud.bin -o ../../build/firmware-matched/Stm32ud.bin
```

`../../build/firmware/Stm32ud.bin` is the update file. With `-DOPENFYT_EMULATE=ON`, CTest runs everything. If you have an original image, pass it to compare both firmwares in about 279 scenarios and to test installing and going back:

```sh
cmake -S ../.. -B ../../build/m0 -DOPENFYT_EMULATE=ON \
  -DOPENFYT_ORIGINAL_HEX=/path/to/original.hex -DOPENFYT_ORIGINAL_UPDATE=/path/to/original/Stm32ud.bin
```

`--platform L6315` defines `PLATFORM_L6315` and also writes `mcuall6315.bin`. Read [what does not work there](../../docs/user-guide.md#l6315-head-units-fyt-uis7862) first.

The 50 KiB layout is not an in-place downgrade target for earlier 48 KiB OpenFYT builds. Upgrading from the older 4+4 layout recovers the one old settings page that survives at `0x0800E600`; it can lag the most recent settings by one to three saves. Back up settings and inspect the exact image before updating.

## Leave parts out

`--without` leaves optional parts out of the image to free flash. L7870 includes every feature in this table by default except `tv-ir`.

```sh
python3 build.py ../../build/firmware-small --without power,macros
python3 build.py ../../build/firmware-smallest --without all
```

| Part | What goes | Frees, [measured](../../docs/firmware-profiles.md#individual-savings) |
|---|---|---|
| `power` | Power management: `F6`, profiles, retained power, calibration, wake guard, history | About 3.7 KB |
| `can` | CAN extension: `F5`, adapter profiles, rules, filters, automatic ACK, tap, speed search | About 3.9 KB |
| `macros` | Key macros: `F4 06` and `07` | About 0.3 KB |
| `audio-log` | Sound timeline and counters: `F4 09` and `0A`. The sound options stay | About 1.0 KB |
| `tv-ir` | TV/tuner key encoder only. Touch and fixed IR commands stay | 0.1 to 0.3 KB |

Without a part, the firmware behaves as if that part's settings were all zero, which is how the original behaves. The ordinary CAN-box link, power sequence and sound do not depend on any of them. For the four native feature groups, requests for a missing part get no answer and its bit in `F4 02` is clear. TV IR has no feature bit. Its mode acknowledgement stays available in both builds. Settings stored for it stay in flash, so a later build that has the part uses them again.

Normal builds fail above 50,688 bytes (`0xC600`), leaving both the application and the last legacy settings page at `0x0800E600` intact. `--max-size 51200` explicitly permits the rest of the 50 KiB application region. Builds with `--dsp-gate` or `--tv-ir` may use it without that flag and print a warning. Such images cannot recover the old 4+4-layout settings page. The parser never accepts a limit above 51,200. Failed builds leave no image behind. The exit status is 3 when a build with one of those two options does not fit. The switches are in `app/parts.h`.

See the [flash budget](../../docs/flash-budget.md) for measured savings, linker layout and how to compare full builds with and without built-in settings.

## Build your settings into the image

`--settings` puts a file with your choices into the image, so nothing has to be sent to the controller afterwards.

```sh
cp settings.example.json my-settings.json      # Then edit it.
python3 build.py ../../build/firmware --max-size 51200 --settings my-settings.json
```

```json
{
  "schema": "openfyt.settings/1",
  "policy": {"fan_on_c": 65, "fan_off_c": 55, "flags": ["crank_mute"]},
  "power": {"profile": "balanced", "rap_s": 600}
}
```

- **Sections:** `policy`, `audio`, `power`, `can` and `macros`. A section replaces that whole group on the unit: a name you leave out of it gets the original's value. A group without a section keeps what is stored.
- **Applied once:** the unit applies the file at the first start and remembers that it did. What you change later stays, also after an update with the same settings. An image with other settings applies those.
- **Not touched:** learned keys, the LCD panel's supply and the other stock settings, and the voltage calibration. The voltage limits in millivolts need that calibration, so they cannot be in the file.
- **Clash:** if a new `policy` does not fit supply limits set earlier under power management, those limits are cleared.
- **Mistakes:** the build stops at an unknown name or a value out of range, and leaves no image.

A power profile brings its values, and names beside it change single ones. Flags are lists of names: see the tuples at the top of `presets.py`, which also has all names and limits. What they do is in [the protocol](../../docs/protocol.md) and [power management](../../docs/power-management.md). The settings take up to about 370 bytes of flash. The first start reports the storage state `set by the image`. Checked in the model only.

## Use it from a computer

`control.py` talks to the controller over a 3.3 V serial adapter that takes the place of the head unit's processor. Never connect it in parallel with a processor that is driving the same line. `sim:` runs the built image in the model instead.

```sh
python3 control.py sim:../../build/firmware/openfyt.bin report
python3 control.py sim:../../build/firmware/openfyt.bin set panel-vcom 50
python3 control.py sim:../../build/firmware/openfyt.bin watch --seconds 10
python3 control.py /dev/cu.usbserial-1 install ../../build/firmware/Stm32ud.bin --original /path/to/original/Stm32ud.bin
```

`install` checks both files and asks for a typed confirmation. An interrupted installation leaves the bootloader in control, so run it again. To go back, install the original file the same way.

## Files

| File | Content |
|---|---|
| app/core.c | All behavior, without hardware access. Also runs inside MCU Desk (companion Android simulator app) |
| app/board.c | Registers, interrupts, watchdog, recovery |
| app/audio.c | Audio options, amplifier state, timeline and counters |
| app/power_mgr.c | All power decisions: the state machine, the supply monitor, retained power, profiles, sleep policy, calibration, `0xF6` protocol |
| app/core_internal.h | What core.c and power_mgr.c share |
| app/parts.h | The platform, which optional parts are included, and the `F4 02` bits |
| app/store.c | Settings log in two flash pages (`0x0800E800`–`0x0800EBFF`) |
| app/preset.c, presets.py, settings.example.json | Settings built into the image |
| app/import.c | One-time, read-only import of original settings from `0x0800F000` |
| app/integrity.c | Start-up CRC-32 image check; hands over to the bootloader on mismatch |
| app/trial.c | Trial mode in two flash pages at `0x0800EC00`–`0x0800EFFF`; hands over to the bootloader if the host is not proven |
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

## Optional MainServer DSP gate

The default L7870 build works with **stock FYT MainServer** without a readiness heartbeat. It keeps hardware DSP audio, touch and fixed infrared, audio history and three-start amplifier protection. Named profiles also leave the heartbeat off. Use `--no-dsp-gate` to make that choice explicit. Changing it requires a new MCU image.

Build with `python3 build.py ../../build/firmware-gated --dsp-gate` only for a matching OpenFYT MainServer 0.22 product configured for DSP cold boot. Without the host handshake, this build holds PB6 low and blocks amplifier startup. Default builds do not enable this protocol.

The existing framed host UART accepts payload `F1 7D op source` with hexadecimal op 00 for hold and amplifier stop, 01 for release on an exact source match, and 02 for read-only status. Send FF for the unused source on hold and status. Replies contain `F1 7D op current flags`. Flag bits 0 through 3 indicate PB6 low, PB13 high, route accepted and standby. Repeat a matching op 01 release every 100–400 ms as the heartbeat; op 02 status polling does not renew it. Missing release heartbeats expire after 2 s. The gate never changes persistent policy or user mute. Normal transitions include 100 ms preamp mute, 300 ms amplifier stabilization, 100 ms route settling and at least 150 ms mute lead on shutdown; a source change has a 1.5 s route-commit grace before the amplifier stops. F4 02 feature bit 24 advertises the build and F2 `mute_more` bits 4..5 report held, settling/preamp, ready or route lost. Confirm timings with a scope on the intended board before connecting speakers.

## Optional stock TV/tuner infrared

Add `--tv-ir` to include the stock source-`0x11` PA11 TV/tuner encoder. It is off by default on both platforms. Use `--without all` to omit every optional part. See [profiles and measured savings](../../docs/firmware-profiles.md) for all 21 exclusions and the five profiles. The flag `--tv-ir` conflicts with either exclusion. Numeric words use stock's 200 ms pre-delay; the seven extended words are emitted without that delay. The normal command queue remains nonblocking.

### L7870 DSP and amplifier cycling pair

From the repository root, build both USB ZIPs for the NOR branch and standard camera with either compiler.

```sh
bash .github/scripts/package-l7870-audio.sh build/l7870-audio clang
bash .github/scripts/package-l7870-audio.sh build/l7870-audio gcc
```

Both ZIPs keep audio logging, power management, CAN and macros. Both require the DSP readiness heartbeat and limit amplifier starts to three per 60 seconds with 30 seconds of additional backoff. Choose `tv-ir` for a tuner or `no-tv-ir` to omit only that encoder. The USB filename inside each ZIP is `Stm32ud.bin`. Both are over the 50,688-byte migration budget at present, so the builder prints a warning. An image that does not fit the slot is skipped: with Clang that is the `tv-ir` one. See [storage migration](../../docs/storage.md).

## Optional amplifier cycling protection

`python3 build.py OUT --amp-cycle-max 3 [--amp-cycle-window-ms 60000] [--amp-cycle-backoff-ms 30000]` limits recent amplifier ON rising edges and extends the off/rest period after the limit. L7870 uses these values by default. Use `--amp-cycle-max 0` without a named profile to disable protection. L6315 enables it by default only with a named profile. The ring holds at most 4 edges; test the chosen window and backoff on the intended amplifier before relying on it.
