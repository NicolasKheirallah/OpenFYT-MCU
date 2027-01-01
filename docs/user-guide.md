# User and bench guide

This guide walks through supported hardware, building firmware images, verifying USB update sticks, configuring OpenFYT features, and checking live diagnostics.

> **Warning:** Flashing is at your own risk and can leave the unit unusable. OpenFYT is not certified and not affiliated with FYT. Use it only on the hardware listed below, keep a stock recovery USB stick for your exact unit, and read all the [warnings](../README.md#warnings-read-before-flashing) first.

> **Video while driving:** if the handbrake wire is not connected, or handbrake reporting is off, the unit reports the handbrake as on, and Android may allow video while the car is moving. Stock behaves the same way. The driver must never watch video while driving.

## Supported hardware

OpenFYT targets FYT `L7870` (`UIS7870SC`) head units using the 48-pin, 64 KiB flash Nations `N32G031` microcontroller on the generic `NOR` firmware branch. Being listed means the build targets this hardware, not that it has been validated on every board. Other branches can be stamped but have not been compared with their own stock firmware.

`L6315` (`FYT UIS7862`) can be built too, but is **experimental**: see [L6315 head units](#l6315-head-units-fyt-uis7862) for what does not work yet.

| Component | Target specification |
|---|---|
| Platform / SoC | FYT `(63)6318` / `UIS7870SC` |
| MCU | Nations `N32G031`, 48-pin, 64 KiB flash, 8 KiB SRAM (`N32P48F64`) |
| Firmware branch | `NOR` (generic `*`), `SHTU`, `YIN`, `AYI`, or any custom `L7870` branch via `--variant` / `stamp-variant` |
| Host UART | `USART1` (`PA9`/`PA10`), `115200 8N1` |
| CAN-box UART | `USART2`, configurable `1200`–`921600` bps (`8N1`/`8E1`/`8O1`/`8N2`, default `38400 8N1`) |

> **Display resolution warning:** Public FYT 7870 archives are commonly packaged for `2000x1200` MIPI screens. If your unit uses a `1280x720` LVDS panel, copy only `Stm32ud.bin` and `lsec6318update` to the root of a FAT32 USB stick. Never copy `AllAppUpdateA13.bin`, `config.txt`, or `rebootaftermcuupdate.txt` from a mismatched package.

## Building firmware images

Standard build (`<date> NOR_53_L7870_N32P48F64_3G_V:0.5_OpenFYT`):

```sh
python3 target/n32g031/build.py  # writes to build/firmware/
```

The same build with GNU `arm-none-eabi-gcc` `-Os` instead of Clang `-Oz` (tested in the emulator only):

```sh
python3 target/n32g031/build.py build/firmware-gcc --compiler gcc
```

360-camera variant (`<date> NOR_53_L7870_N32P48F64_3G_E60_V:0.5_OpenFYT`):

```sh
python3 target/n32g031/build.py build/firmware-e60 --e60
```

`SHTU` (or `YIN` / `AYI` / custom) variant:

```sh
python3 target/n32g031/build.py build/firmware-shtu --variant SHTU --e60
```

Retarget an existing built OpenFYT `Stm32ud.bin` to any variant without recompiling (or auto-match your unit's stock `Stm32ud.bin` header, product, and `E60` tag):

```sh
python3 target/n32g031/bench.py stamp-variant build/m0/n32g031/Stm32ud.bin --variant SHTU --e60 -o build/firmware-shtu/Stm32ud.bin
python3 target/n32g031/bench.py stamp-variant build/m0/n32g031/Stm32ud.bin --match-stock /path/to/stock/Stm32ud.bin -o build/firmware-matched/Stm32ud.bin
```

`L6315` head units, see [below](#l6315-head-units-fyt-uis7862):

```sh
python3 target/n32g031/build.py build/firmware-l6315 --platform L6315 --e60
```

Custom version string (must include `_L7870_` for `lsec6318update` to accept it):

```sh
python3 target/n32g031/build.py build/firmware-custom --version "2026.12.27 00:00:00 NOR_53_L7870_N32P48F64_3G_E60_V:0.5_OpenFYT"
```

Every build produces `openfyt.bin` (raw application image) and `Stm32ud.bin` (update image with a trailing additive checksum byte so the file byte sum ends in `0xFF`). Normal builds stop at 50,688 bytes so they preserve the surviving E600 settings page from the old 4+4 layout. Explicit optional builds may use `--max-size 51200`, the hard 50 KiB boundary, but Companion blocks them when upgrading an installed mcu-v0.6.0/0.6.1 image because that settings page is overwritten. `--without all` leaves all optional parts out. See [firmware profiles](firmware-profiles.md) for DSP and amp cycling builds. L7870 defaults to stock FYT audio sequencing and omits the TV tuner encoder. Use `--tv-ir` for a tuner and `--dsp-gate` only with a MainServer that sends the OpenFYT heartbeat. See [the firmware README](../target/n32g031/README.md#leave-parts-out).

The date and time in the version text are those of the last commit that changed the firmware, in UTC. With uncommitted changes they are those of the newest source file. Two builds of the same commit with different options have the same text; the image ID in `F4 05` tells them apart. Build releases from a full clone, because a shallow one can give a later date. `stamp-variant` keeps the date and version number of its input.

## L6315 head units (FYT UIS7862)

> **Experimental.** Emulator comparisons cover two NOR_53_L6315_N32P48F64_E60 images dated 2022-11-17 and 2025-03-28. Neither the wiring nor the Android learning screen has been verified on a physical unit.

**Check the full MCU version.** The [Topway TS10 specification](https://manuals.plus/m/d664dc6509e8038522d2f68047d378044ba56049ec6a11341366c689584dd985.pdf#page=4) also lists UIS7862. A TS10 label or a matching Android processor does not establish FYT firmware compatibility. Do not use this package on a Topway board.

For FYT `L6315`, check the controller as well:

| Text in the unit's MCU version | Controller | OpenFYT |
|---|---|---|
| `N32P48F64` | Nations `N32G031` | `--platform L6315` |
| `G23P48F64` | GigaDevice `GD32E230` | Not supported. Do not flash it |

The build writes two update files with the same firmware. Put **one** of them on the stick together with `lsec6315update` from a package for your unit:

- `mcuall6315.bin`: preferred. The updater compares the running controller with the file first, and refuses a `GD32E230`. Read from the updater's code, not tried.
- `Stm32ud.bin`: for `control.py` and `stamp-variant`. The updater ignores it if `mcuall6315.bin` is there too.

`bench.py inspect-update` reads both, and also an original `mcuall6315.bin`. Keep that original file for going back.

What differs from the `L7870` build:

- Sound and panel also go off at a **high** supply, as in the original: reading 168 or more for 0.5 s, back at 162 or less for 1.2 s.
- A blank OpenFYT settings log permits a [one-time import](storage.md#l6315-settings) of recognized stock settings. Existing OpenFYT records take precedence. Keep a backup before updating.

### Comparison with the two L6315 images

[OpenFYT vs. stock L6315](l6315-comparison.md) covers the upgrade trade-offs and measured hold times for each stock version.

| Function | Original L6315 | This build |
|---|---|---|
| PC14 camera power | Off about 600 ms after ignition loss | Uses a fixed 600 ms ignition loss filter. This also changes when the MCU reports ACC loss. A configured ignition delay, retained accessory power or a parked host wake can change the timing. |
| PC13 illumination | Dark after about 1.1 s even with `0C 0F 01` | 500 ms after confirmed loss under normal operating conditions. Supply faults keep their separate delay. |
| PC15 fan | Off at startup | Off at cold start. Host command `7C` and thermal control still apply. Sleep wake retains the existing fan-on behavior. |
| `32`, `06 23`–`06 26`, `C6` | No reply observed | Ignores these writes and leaves key modes, lighting window and panel mapping intact. Silence alone does not establish whether stock saves anything. |
| Steering keys | 24 fixed functions | Six ADC samples per function. Slots 1–13 use fixed actions, slots 14–24 report `01 10 70 01` through `01 10 70 0B`. |
| Ignition returns while awaiting suspend | PB14 off for 5 seconds | Cycles host power through the restart path. |
| Ignition returns after suspend | PB14 and PB15 drop together. PB15 rises after about 1 s and power returns about 200 ms later. | Reproduces the sequence at millisecond resolution. Serial wakes and deep-off starts retain their existing handling. |

With the host initialized, `01 10 01` starts learning. Hold the button and send `01 11 01` through `01 1D 01` or `01 80 01` through `01 8A 01` to assign a function. Release between assignments. `01 10 00` ends learning. `01 10 02` lists the levels without erasing keys. Level replies use IDs `01–0D` and `61–6B`. **`01 10 20` clears the assignments.** These commands differ from L7870.

Run `python3 target/n32g031/tests/l6315_parity_test.py OPENFYT.BIN STOCK_2022.BIN STOCK_2025.BIN` with local copies of the two stock containers. The test checks selected UART events and power edges. It does not certify third-party variants or every audio source.

With all 24 slots learned and the emulator at its default 6,000 instructions/ms, the E60 build completed the mute and `01 00 11 04` frames at 2,038 and 5,038 ms after press. Those times include input filtering and UART transmission. The controller still counts 2,000 and 5,000 ticks. A changed ADC sample triggers a new search. These measurements cover steady simulated keys, not electrical noise or hardware latency.

The companion app does not offer updates to these units and refuses their files.

## Verifying update files and USB sticks

`bench.py` uses only the Python 3 standard library and never opens serial ports or writes to hardware.

Check an update file and a mounted FAT32 USB root before inserting it into a head unit:

```sh
python3 target/n32g031/bench.py inspect-update /Volumes/FYTMCU/Stm32ud.bin --usb-dir /Volumes/FYTMCU
```

This verifies:
- Additive byte sum ends in `0xFF`.
- Controller family header at `0x200` (`N32G031.Page0_5K.Flash64K.FYT.`).
- Valid Cortex-M0 initial stack pointer and Thumb reset vector.
- Full-image CRC-32 (`OFCK` metadata) for OpenFYT builds.
- Presence of the `_L7870_` or `_L6315_` tag in the version string at `0x280`.
- Clean USB root containing `lsec6318update` and `Stm32ud.bin` (`L6315`: `lsec6315update` and `mcuall6315.bin`), with no `AllAppUpdateA13.bin`, `config.txt`, `rebootaftermcuupdate.txt`, or unexpected subfolders.

## Checking your unit over ADB (no UART adapter needed)

If your head unit is reachable over USB or Wi-Fi ADB (`adb connect <unit-ip>:5555`), run the read-only ADB check to collect Stage 1 properties, check `/dev/ttyS2`, and inspect your live `com.syu.ms` service for the `01 AA 60`/`56`, `EB 00 01`, and `E60` markers:

```sh
python3 target/n32g031/bench.py adb-check --pull-apk ./com.syu.ms.apk
```

You can also inspect any previously pulled `com.syu.ms` APK offline:

```sh
python3 target/n32g031/bench.py inspect-apk ./com.syu.ms.apk
```

## Analyzing passive UART captures and SWD dumps

Verify a passive receive-only `115200 8N1` capture from `PA10` (host to MCU) and `PA9` (MCU to host):

```sh
python3 target/n32g031/bench.py inspect-capture --host host_tx.bin --mcu mcu_tx.bin --frames
```

Add `--hex` if your capture files contain whitespace-separated hex bytes instead of raw binary. The summary reports whether Android sent both `01 AA 60`/`56` and `01 00 00` (required for trial mode to confirm), lists all `E0` MCU version replies, counts `EC` update blocks, flags `EA F0 05` update completion and `F0 01` trial confirmation, and decodes `0xE9` CAN-box traffic (CRC pass/fail, `0xFF` ACKs, stuck key repeats, `0x67` baud changes, and `0x61` protocol selections).

Verify two Stage 3 64 KiB SWD dumps taken with OpenOCD:

```sh
openocd -f target/n32g031/bench/n32g031-swd.cfg -f target/n32g031/bench/g1-backup.tcl
python3 target/n32g031/bench.py inspect-dump dump1.bin dump2.bin
```

For CMSIS-DAP or DAPLink probes instead of ST-Link, pass `-c "set INTERFACE cmsis-dap"` before `-f`.

## Controlling and configuring OpenFYT with `control.py`

`status`, `policy-export`, `policy-import` and `policy-reset` cover `F4 05` and whole-policy changes. Macros, image confirmation and the raw settings export have no command of their own; send them with `send` (for example `send f408`), with the formats in [the protocol](protocol.md).

`control.py` speaks to the controller over a 3.3 V USB-UART adapter in place of the SoC, or against a built image in the emulator using `sim:<path-to-openfyt.bin>`. Never connect a USB-UART transmitter in parallel with a running SoC.

### Diagnostics and health

```sh
# Health, uptime, stack headroom, storage status, and trial state (0xF0)
python3 target/n32g031/control.py sim:build/m0/n32g031/openfyt.bin report

# Live 10-channel ADC, GPIO, panel supply, SoC temp, and UART2 error snapshot (0xF2)
python3 target/n32g031/control.py sim:build/m0/n32g031/openfyt.bin diag

# Crash PC/LR and last 24 events, including amplifier and mute changes (0xF3)
python3 target/n32g031/control.py sim:build/m0/n32g031/openfyt.bin blackbox

# Supported feature bitmask and version string (0xF4 02)
python3 target/n32g031/control.py sim:build/m0/n32g031/openfyt.bin features
```

### Sound and amplifier

See the [implementation checklist](audio-checklist.md) and [board measurement plan](audio-board-validation.md). A high PB13 indicates a commanded output. To check for silence look at both PB6 and PA13, then check Android volume and the selected source. The MCU cannot sense sound from a speaker.

**Reverse options.** Hardware mute silences every speaker source, including alerts. It follows the wire and valid reverse inputs from CAN or the host. For a separate, temporary Android option, enable live polling and select **Audio → Lower Android media in reverse**. It follows the physical reverse input in the diagnostic frame and requests transient audio focus on this Android device. The player can lower volume, pause or ignore the request. This feature does not write a volume setting. It releases focus on reverse exit, a reported standby or mute, disconnect, or when the app stops. A 3.5 s gap between reports disables the switch. With two-second polling, a short reversal may not be observed.

**Profiles.** Choosing a profile reads the current policy and changes the amplifier delays and selected amplifier flag. It replaces the separate audio options. Back up first. Restoring an audio backup also restores the complete policy. Policy and audio options use separate verified writes. If the second fails, refresh both before retrying. A successful readback confirms MCU memory. Wait for save status to clear before restarting.

```sh
# Why there is no sound, in words
python3 target/n32g031/control.py PORT why

# The last 40 changes of the sound lines, by the millisecond, and the counters
python3 target/n32g031/control.py PORT audio-trace
python3 target/n32g031/control.py PORT audio-stats

# Save the options first, then change some. NAME=off goes back to the original behavior
python3 target/n32g031/control.py PORT audio-config --export audio-backup.json
python3 target/n32g031/control.py PORT audio-config amp_rest_ds=20 source_mute_10ms=5
python3 target/n32g031/control.py PORT audio-config --reset

# Bench only: switch each line in turn and wait for a measurement
python3 target/n32g031/control.py PORT audio-test --step
```

The options are listed in [the protocol](protocol.md#audio-options). They are off by default. Their effect has been checked in the model only, so try them at low volume. The app's Audio screen offers the same options, three starting points for common installations, a timeline and a backup of the sound settings.

### Common feature recipes (`0xF1`)

With the host ready, OpenFYT schedules a flash save 4–5 seconds after the last `config` or `rgb` edit. The command reply confirms the change in RAM. Cutting power before the save finishes can lose that edit. Power-down and bootloader hand-over paths request an earlier bounded flush. Failed writes use backoff and remain visible as a storage fault instead of repeatedly erasing the log. Every path still requires the supply/save gate to pass.

```sh
# Read all 24 policy bytes
python3 target/n32g031/control.py PORT config

# Crank-dip ride-through of 2.0 s (offset 2 = 20 tenths) + instant crank mute (offset 16 = 2)
python3 target/n32g031/control.py PORT config 2 20
python3 target/n32g031/control.py PORT config 16 2

# Sound: unmute 2.0 s later (offset 7), wait 0.5 s after the amplifier comes on (offset 17)
python3 target/n32g031/control.py PORT config 7 20
python3 target/n32g031/control.py PORT config 17 5

# Persistent 60-second ACC-off suspend grace (offset 3 = 60 s)
python3 target/n32g031/control.py PORT config 3 60

# Closed-loop SoC cooling fan: ON at 65 C (offset 4), OFF at 55 C (offset 5); control.py temp accepts 0-150 C
python3 target/n32g031/control.py PORT config 4 65
python3 target/n32g031/control.py PORT config 5 55
python3 target/n32g031/control.py PORT temp 68

# Custom amber button lighting dimmed to 40% when headlights are on
python3 target/n32g031/control.py PORT rgb 254 110 10 --night 40

# Return button lighting to stock cross-fade
python3 target/n32g031/control.py PORT rgb 255 255 255 --night 100

# Enable steering-key double-click within 500 ms (offset 11 = 5 tenths)
python3 target/n32g031/control.py PORT config 11 5

# Reset all OpenFYT policy fields to their defaults (0xF4 01). The audio options are separate, see above
python3 target/n32g031/control.py PORT send f401
```

### CAN-bus tools and `0xF5` commands

```sh
# Full CAN-box status, high-water marks, auto-ACK and protocol state (F5 00)
python3 target/n32g031/control.py PORT can-status

# Configure protocol profile (0=auto, 1=2E, 2=5AA5, 3..6=AA55/55AA, 7=FD, 8=raw, 9=SLCAN, 10=A55A, 11=STX..ETX), UART mode, auto-ACK, flags
python3 target/n32g031/control.py PORT can-profile 1 --uart 8N1 --auto-ack 1 --liveness 10

# Trigger passive auto-baud probe across common CAN-box rates (F5 08) or loopback test (F5 09)
python3 target/n32g031/control.py PORT can-autobaud
python3 target/n32g031/control.py PORT can-loopback

# Configure a traffic-shaping filter (F5 05) or MCU signal rule (F5 06), or replay a JSONL capture
python3 target/n32g031/control.py PORT can-filter 0 0x24 2 --interval 10
python3 target/n32g031/control.py PORT can-rule 0 1 0x24 0 0x01 0x01 1
python3 target/n32g031/control.py PORT can-replay capture.jsonl --inject

# Optional Night Panel from a passive CAN state frame, here in SLCAN profile.
# CAN ID 0x451 -> low ID byte type 0x51; fifth byte is zero-based offset 4.
# Recorded ON 0x6B / OFF 0x68: mask 0x03, match 0x03 tests the two bits that changed.
# Use mask 0xFF, match 0x6B to require the exact recorded ON value instead.
python3 target/n32g031/control.py PORT can-profile 9
python3 target/n32g031/control.py PORT can-rule 0 9 0x51 4 0x03 0x03 7
# Panel-on (C7) or black-screen-off (06) wakes a dark display; send it from Android on touch, never inject CAN.
python3 target/n32g031/control.py PORT send 01 00 c7

# Live non-intrusive decoded RX/TX CAN tap sniffer (F5 01)
python3 target/n32g031/control.py PORT can-tap --rx --tx --duration 10

# Send a framed CAN-box message (0xE9) or inject a synthetic RX frame on a bench (F5 02)
python3 target/n32g031/control.py PORT can-send 2e 20 01 01
python3 target/n32g031/control.py PORT can-inject 2e 20 01 01

# Report host vehicle state (F1 06): e.g. reverse + night + moving
python3 target/n32g031/control.py PORT can-vehicle --night 1 --reverse 1 --moving 0

# Reset CAN configuration to stock all-zero defaults (F5 07)
python3 target/n32g031/control.py PORT can-reset
```

See [docs/protocol.md](protocol.md) for the complete `Policy` offset table and wire formats.

## Android companion app and Route B updater

> **Before you download or flash:** flashing is at your own risk and can leave the unit unusable. Read the [warnings](../README.md#warnings-read-before-flashing) first.

The [android/](../android/README.md) directory holds `OpenFYT Companion` (`org.openfyt.companion`), an Android head-unit app with eight tabs:

- **Dashboard:** Shows FYT `com.syu.ms` connection status, MCU version string, `0xF0` health and trial state, `0xF2` live 10-channel ADC/GPIO/UART2 diagnostics, and an optional 5-second SoC temperature feed (`/sys/class/thermal`) for closed-loop fan control.
- **Policy (F1):** Read, edit, apply, and reset all 24 `Policy` bytes and custom RGB settings.
- **Audio & Amplifier (F4 09–0C):** Explains what currently keeps the sound off, edits audio options, profiles and backup, runs a gated per-line test, and shows a timeline with counters.
- **Black-Box (F3):** Displays the last fault `PC`/`LR`, `USART2` error count, 24-entry event log (including decoded `BUS_ERR` classes, `BUS_LOST`, and `BUS_BAUD`), and `0xF4 02` feature bitmask.
- **Route B Updater:** Picks or opens a `Stm32ud.bin` file, runs the same pre-flight checks as `bench.py` (`UpdateValidator`: additive `0xFF` byte sum, 50 KiB application-region/update limit (`0xC800`), `N32G031` family header, Cortex-M0 vectors, supported platform tag, SHA-256, and `OFCK` CRC-32), verifies a publisher signature when built with a release key, stages a fresh protected copy, locks the flash button when telemetry is stale or ACC/supply are unsafe, requires typed `FLASH MCU` confirmation, and invokes `com.syu.ms` main-module command `27` with fixed arguments `{3, 0, 0}`. The Binder call is one-way: a successful dispatch is not proof that the service completed the flash.
- **CAN Bus (F5):** Automated CAN root-cause diagnosis banner, `F5 00` counters & DMA/ring high-water marks, `F5 04` protocol profile/UART/auto-ACK/flags editor, `F5 08` passive auto-baud trigger, `F5 01` live decoded RX/TX tap sniffer, and `F5 02` bench frame injector.
- **Power (F6):** Profiles, sleep and wake settings, battery protection with a session chart, engine-start diagnostics, statistics, event-history export, and two-step bench calibration.
- **Stock MCU:** USB-UART steering-wheel and panel key learning, infrared output, clock sync, PC13 lighting schedule, and the stock camera/option commands.

Build and install (requires JDK 21 and Android SDK platform 35, no Gradle needed):

```sh
# Plain developer build: unsigned flashing is refused by default.
./android/build.sh
# Explicit development build that allows unsigned flashing:
./android/build.sh --allow-unsigned-flash
adb install -r android/OpenFYT-Companion.apk

# Signed flashing build (requires OPENFYT_RELEASE_KEY and APK signing credentials):
# Also set OPENFYT_APK_KEYSTORE, OPENFYT_APK_KEY_ALIAS and OPENFYT_APK_KEYSTORE_PASS.
OPENFYT_RELEASE_KEY=/path/to/public.pem bash android/build.sh --release
```

Plain builds without a release key skip publisher signature verification and fail closed at flash time; they refuse unsigned flashing unless built with the explicit `--allow-unsigned-flash` developer flag. Release builds require the trusted public key and APK signing credentials, verify update signatures, and reject Android debug signing keys. CI runs the companion tests, the build-mode-appropriate plain or release packaging step, and a local packaging rehearsal via `bash android/test/release.sh`. Companion release tags also require the production certificate fingerprint secret `OPENFYT_EXPECTED_APK_CERT_SHA256` and verify the signed APK and embedded update key before upload.

If a Route B update attempt is not verified by the next reported MCU version, reboot Android before retrying so `com.syu.ms` does not remain stuck in update mode.

## CANbus diagnostics troubleshooting (`0xF2`)

Query `0xF2` through `control.py PORT diag` or the Android companion app Dashboard to inspect live `USART2` CAN-box health. `control.py PORT can-clear` zeroes the counters before a test drive.

`tx` and `queued` count what Android asked the MCU to send. `sent` counts what the MCU handed to its transmitter. Neither proves that the CAN-box received it.

- **`rx` rises, `queued` stays `0`:** Android is not answering, so the wiring is not the first suspect. Check that the right CAN-box protocol is selected in FYT Factory Settings.
- **`queued` and `sent` rise, but keys still repeat (4 times with a 4-5 s pause):** The acknowledgements (`0xFF`) may not reach the CAN-box. Check that `tx_pin` is `on`, then the `PA14` wire. An image that trial mode has not confirmed yet leaves `PA14` to the debug probe for the first 10 seconds after a start. During that window the bounded transmit queue holds startup messages while ignition and host power remain on. Check for queue overflow if Android sends a burst.
- **`rx_dropped` rises:** The CAN-box sends more than the 115200 baud link to Android can carry.
- **`tx_dropped` rises:** Android sends faster than the CAN-box baud rate allows.
- **`damaged` rises:** The checksum filter (`config 16 8`, off by default) is dropping frames that arrived damaged. If nothing from the car works with it on, the CAN-box uses another format: turn it off.
- **`fe` (framing errors) rises quickly:** Baud-rate mismatch between the MCU (`baud` field in `0xF2`) and the CAN-box. Re-select the vehicle protocol in FYT Factory Settings so Android sends `0x67` with the expected baud rate.
- **`ne` (noise errors) rises while driving:** Electrical interference or loose ground on the CAN-box serial harness.
- **`ore` (overrun) or `ovf` (receive buffer overflow) rises:** Burst traffic exceeded interrupt service headroom; report the `rx`/`tx`/`ore`/`ovf` counts together with your CAN-box model.

## Safe bring-up and recovery

Before flashing any physical unit, follow [docs/single-unit-runbook.md](single-unit-runbook.md) in order:

1. Keep a verified stock USB stick (`Stm32ud.bin` + `lsec6318update`) labelled and untouched for recovery.
2. Confirm your unit's Android service sends the expected handshake frames on `PA10` before installing a build with trial mode.
3. Back up the full 64 KiB flash over SWD if readout protection is off. Never unlock or mass-erase a protected chip, because that erases the resident bootloader.
4. Never cut power while an MCU flash write is in progress.
