# Single-unit bring-up and recovery runbook (N32G031 head unit)

**This runbook approves nothing.** There is no spare board, so a failure happens to your only unit. Every step marked **WRITES** needs your own explicit go-ahead at that moment. Stage 4 has been carried out, and OpenFYT has since been installed over the same USB route and boots. Steps not listed as done under the baseline below have not been run.

Labels: **[static]** read from vendor files or source, **[emulator]** run in the machine model, **[inferred]**, **[needs the unit]**: no file contains the answer, so it has to be measured on the unit, and the text says how.

## Current unit baseline (Stage 4 complete)

The unit has been updated from its original `2023.10.19` build to the official **2026.07.21** MCU (`2026.07.21 17:25:34 NOR_53_L7870_N32P48F64_3G_E60_V:1.0_FYT`), and all core functions (power, sleep/wake, reverse, keys, brightness, sound/mute, amp, radio/DSP, handbrake, and fan) were verified working. That verified `FYTMCU` USB stick is kept untouched as the Stage 7 restore stick.

On 2026-12-26 OpenFYT was installed over USB and boots. A build from that day made CAN volume keys stick; the fix has not been confirmed on the unit. Restoring the stock build afterwards (Stage 7) has not been tried.

- The replacement firmware in `target/n32g031` was modeled and compared against this exact `2026.07.21` build.
- **Take only the MCU files from any `2000x1200` package** (`Stm32ud.bin` and `lsec6318update`). Never copy `AllAppUpdateA13.bin` or `config.txt` from a `2000x1200` package onto a `1280x720` LVDS unit (`L10P8-LVDS_1280x720`). [inferred]
- `E60` is present in the `2026.07.21` MCU string. The Android service looks for it when a 360-degree camera is set up. [static]
- `(63)6318` on the Platform line is the FYT 7870 platform designation, not the reseller `fytmanufacturer` ID.

| Part | Unit hardware / baseline |
|---|---|
| MCU (current, Stage 4 verified) | `2026.07.21 17:25:34 NOR_53_L7870_N32P48F64_3G_E60_V:1.0_FYT` |
| Platform / SoC | `(63)6318 F Full Band carplay3` / `UIS7870SC` (8 GB RAM / 256 GB storage) |
| Display / Touch | `1280x720` LVDS (`blen L10P8-LVDS_1280x720_JE_460_d_noint`) / Goodix `911_1060` |
| Radio / Audio | `tda7708_7708L(0)` / `dsp41` |
| Bluetooth | `BLINK_2161_V5.0_RELEASE` |

## What can and cannot be recovered

| Route | How it writes | Needs | Status |
|---|---|---|---|
| A. Vendor USB upgrade (primary) | Recovery-mode updater sends `Stm32ud.bin` over the internal serial line | The official MCU package, a USB stick, a SoC that boots recovery | Used on the unit for the 2026.07.21 update and for OpenFYT |
| B. Factory MCU service (second software route) | Running Android service, main-module command 27, sub-command 3, file path | `android/OpenFYT-Companion.apk` (`org.openfyt.companion`, built via `./android/build.sh`) | Protocol [emulator], app built and JVM-tested, IPC path [static] (untested on hardware) |
| C. Debug probe on SWD (only independent fallback) | Writes flash directly | Probe, board pads, read protection off, a dump from this unit | [needs the unit]. Writing by SWD has no tested procedure |

A and B share the serial line, the resident bootloader and the SoC. They are not independent of each other. If the resident bootloader is damaged, only C remains. **Recovery from an image that does not run is still unproven**: route A has only been used from a working one.

Without a spare board, no restore can be rehearsed first. Each new image is therefore also a test of the way back.

The stock update file holds the application only. It does not hold the resident bootloader (`0x08000000`–`0x08001FFF`), the original settings (from `0x0800F000`), option bytes or anything else specific to your unit. [static]

## Rules for every stage

- Bench only, never in the car. Current-limited supply. Connect both battery and ignition (ACC) as the harness expects. Keep ACC on unless a step says otherwise.
- Set the current limit from what the stock unit draws on that supply. Do not guess it. No file gives a safe figure. [needs the unit]
- Never change option bytes, "unlock" or mass-erase. Removing read protection erases the whole flash, including the bootloader you cannot get from the update file.
- Never put `rebootaftermcuupdate.txt` on the stick. After a successful write the updater then loops and does not return. [static]
- Do not remove power while the MCU is being written.

## Stage 0. Collect files (read-only)

1. The official 2026.07.21 MCU package. If a 2023.10.19 `N32P48F64_E60` package ever turns up, stop and reconsider: it would be the closer match. Known builds all say `V:1.0`, so go by the date and time. [static]
2. From it: `Stm32ud.bin` and the updater `lsec6318update`. One known package ships without the updater and nests its files in a folder. It will not trigger as it is. [static]
3. Record SHA-256 of each file. Check that the byte sum of `Stm32ud.bin` ends in `0xFF`, and check your FAT32 USB root before inserting it:

   ```sh
   python3 target/n32g031/bench.py inspect-update /path/to/Stm32ud.bin --usb-dir /Volumes/USB
   ```

**Go:** you hold the updater and the 2026.07.21 `Stm32ud.bin`, and the text at offset `0x280` of that file starts with `2026.07.21`. **No-go:** otherwise stop.

## Stage 1. Identify the unit (read-only)

1. In Android's information screen, write down the full MCU version text.
2. With ADB, if it is already enabled (USB or Wi-Fi `adb connect <ip>:5555`), run the read-only helper to collect all Stage 1 properties and inspect your unit's live `com.syu.ms` APK for the `01 AA 60`/`56` and `EB 00 01` handshake markers without needing a UART adapter:

   ```sh
   python3 target/n32g031/bench.py adb-check --pull-apk ./com.syu.ms.apk
   ```

3. Open the unit with power removed. Photograph both sides of the board and the controller marking.

**Go:** the controller is an N32G031 with 64 KB, the version text contains `_L7870_`, and it shows the build named in the baseline above (originally `2023.10.19`). **No-go:** a different controller or platform tag. If the unit shows another build, stop and update this runbook first. A dump from stage 3 would hold your exact application, but making an update file from a dump is untested.

## Stage 2. Record the serial traffic (read-only)

Use a receive-only 3.3 V adapter or logic analyser on both directions, 115200 8N1, common ground. **Leave the adapter's transmit and power wires disconnected.** MCU pins are PA9 and PA10. Find the board's test points by continuity from those pins with power off. [needs the unit]

Record a cold start, a normal restart of Android, ACC off and ACC on. Frames are `88 55`, two length bytes, payload, XOR.

Check in the capture:

- Android sends `01 AA 60` (or `01 AA 56`) **and** `01 00 00` after each cold start. The replacement's trial mode needs both to confirm itself. The factory service does: it answers the MCU's `01 00 21` with both, and repeats `01 00 00` every second until it has the MCU's version text. [static] The capture shows that yours does too.
- The MCU version reply (`E0` plus text) matches stage 1.

You can check a recorded capture offline with:

```sh
python3 target/n32g031/bench.py inspect-capture --host host_tx.bin --mcu mcu_tx.bin --frames
```

**Go:** clean frames in both directions. **No-go:** nothing readable. Without this you cannot tell whether a later update really ran. If Android does not send both messages, do not install a build with trial mode.

## Stage 3. Back up over SWD (read-only, but it stops the MCU)

Pins: SWDIO PA13, SWCLK PA14, NRST, GND, 3.3 V as voltage sense only. Pad positions: [needs the unit]. Find them by continuity with power off. Never power the board from the probe.

Both the stock application and the replacement reuse PA13 shortly after start (the replacement after 10 s). Attach while holding the MCU in reset. [emulator]

Halting or resetting the MCU can cut Android's power or trip the watchdog. Shut Android down first and expect a restart.

Read-only OpenOCD scripts live in `target/n32g031/bench/` (`n32g031-swd.cfg` and `g1-backup.tcl`). They are untested on a physical board. Read them before use. They read CPUID (`0xE000ED00`), option bytes (`0x1FFFF600`, unverified on hardware), and dump 64 KiB twice:

```sh
openocd -f target/n32g031/bench/n32g031-swd.cfg -f target/n32g031/bench/g1-backup.tcl
python3 target/n32g031/bench.py inspect-dump dump1.bin dump2.bin
```

**Go:** read protection is off, two 64 KiB dumps are identical, the bootloader starts with a plausible stack and reset address, and the application carries the unit's `2026.07.21` version text. Store the dumps in two places, privately.

**No-go and stop:** the probe cannot attach, reads fail, the dumps differ, or protection is on. **Do not try to remove protection.** With protection on you have no independent fallback, no backup, and no way back to the 2023 build. Recommended decision then: keep the stock firmware.

## Stage 4. Official update from 2023.10.19 to 2026.07.21

**WRITES. Needs your go-ahead.** This is the first real risk. An interrupted or faulty write leaves the unit depending on the bootloader. A complete write also replaces the 2023 build for good unless you have a dump, with a build that is only assumed to suit this unit.

1. Keep the stage 2 capture running.
2. Format a FAT32 stick. Put exactly `lsec6318update` and the stock `Stm32ud.bin` in its root. No folders, no other update files, and never `AllAppUpdateA13.bin` or `config.txt`.
3. Start the vendor's normal USB upgrade. If the upgrade screen cannot start, the vendor's forced method is to cut power four times at the boot logo. It is untested here and is not for use during a write.
4. Do not touch power or the stick until the unit has finished and restarted.

The version text on the information screen must change to `2026.07.21`. That shows the write happened.

Then check every function before going further: power up, ACC off and sleep, wake, reverse camera, panel and steering keys, brightness, sound and mute, amplifier, radio reception, handbrake, fan, and several cold starts. Learned keys may need to be taught again: the 2023 build's settings layout is not in any file at hand, so only the update itself shows whether they survive. [needs the unit] Photograph the key assignments first.

**Go:** the capture shows the handover `EB 00 01`, `EC` data blocks (173 for the known stock file), and the MCU status `EA F0 05`. The updater's own text "STM32UD update Successful" agrees. The screen shows the new version, and every function above works after a power cycle.

**No-go:**

| What you see | Meaning and action |
|---|---|
| Upgrade finishes, no `EC` blocks in the capture | The updater skipped the MCU. It sets an "already updated" mark after every attempt, failed or not, and clears it when recovery ends normally [static]. Let recovery finish, restart, try once more. If it still skips, stop |
| `EA F0 01`, `F0 02` or `F0 04` | Image rejected (family), too large, or flash write failed. Do not retry with a different file. Check the file hash |
| No answer to `EB 00 01` | The old application keeps running. Stop and study the capture |
| Written completely, but a function is wrong | The build may not suit this board. Do not go on to stage 5: the replacement was modelled on the same build. Going back needs the 2023 package or a tested way to restore the dump |
| Stopped partway | Go to "If something fails" |

Do not go on until this stage has passed completely.

## Stage 5. Install the replacement

**WRITES. Needs a new go-ahead.**

Before asking:

- [ ] Stages 2, 3 and 4 passed.
- [ ] The build passes all tests from a fresh build directory, and its SHA-256 is recorded.
- [ ] Trial mode (`trial.c`: hands back to the bootloader if Android is not heard within about 5 minutes with ACC on), the start-up integrity check (`integrity.c`), and stock key import (`import.c`) are implemented in `target/n32g031` [emulator]. Confirm all three pass their tests in the exact build you plan to install. Without trial mode or an equivalent, an image that runs but cannot talk to Android may only be removable by SWD.
- [ ] The stock USB stick from stage 4 is within reach. If trial mode or the start-up check hands the unit to the bootloader, it stays there, across power cycles too, until something is installed. [emulator]
- [ ] The replacement's `Stm32ud.bin` carries the `_L7870_` tag, which the vendor updater requires. [static]

Use the same stick layout as stage 4, with the replacement's `Stm32ud.bin`. Keep the stock set on a second, labelled stick.

The `control.py install` command is **not** a route for an assembled unit. It needs the adapter to replace the SoC on the line.

## Stage 6. Confirm (read-only except normal use)

A USB success screen alone cannot establish that the MCU application started. Check the running image ID (`F4 05`) against the four little-endian bytes at file offset `0x30C` in the OpenFYT application, then read the trial state (`F0`, byte 19). Only state `01` establishes persistent confirmation. The bench installer reports both when available. Never force confirmation to work around missing host traffic.

During an unconfirmed trial, this build keeps host power steady through a slow Android start. Explicit restarts still work. If the trial expires, the bootloader can power Android without running the application that handles display, CAN and restart commands. Check the capture against the recovery table below before changing CAN settings.

1. Restart Android fully once. A warning about the MCU not being a 360-camera version is expected if your unit is set up for 360. [static]
2. In the capture, see `01 AA 60` or `56`, `01 00 00`, and the MCU's version text for the replacement.
3. Check that trial mode reports confirmed before the trial window expires.
4. Check: power up, ACC off and sleep, wake, reverse, panel and steering keys, brightness, sound mute and unmute, fan, several cold starts.
5. Watch supply current and temperature. Stop and remove power on anything unexpected.

**Go:** everything works across several power cycles. **No-go:** restore.

## Stage 7. Restore stock

**WRITES. Needs a new go-ahead.** Use the stock stick exactly as in stage 4, with the same checks. The vendor updater asks the running application to hand over with the same `EB 00 01` that the replacement accepts. [static] The model has shown install and restore with the project's own tool, not with the vendor updater. [emulator]

The original settings area is not written by either update. [emulator]

## If something fails

First do nothing for a minute and keep the capture running. Do not pull power repeatedly.

| Capture shows | State | What to do |
|---|---|---|
| `EA F0 03` about once a second | Bootloader waiting after an interrupted write. It powers Android itself and survives a power cycle [emulator] | Run route A again with the stock stick. Route B also works here if the app exists [emulator] |
| `EA 00 02` | Handed over, nothing written yet [emulator] | Run the update, or power cycle to return to the old application |
| Normal frames, wrong behaviour | Application runs but is faulty | Restore (stage 7) |
| Silence, Android still on | Hung application, or a bootloader that is not talking | Power cycle once. If still silent, only SWD is left. A bootloader with an erased application and a cleared flag did not answer at all in the model [emulator] |
| Silence, Android off, no restart | MCU is not powering the SoC | Check supply and ACC. Then SWD |
| Android restarts every few seconds | The MCU does not hear Android and cycles its power (up to 10 times) [emulator] | Wait for the cycling to stop, then restore |

**Route B notes.** Sub-command 3 with arguments `3, 0, 0` and the file path is the only one that matches this image format. Sub-commands 0, 1, 2 send other formats or raw reset pulses. 4 and 5 start with `EB 00 20`/`21`, which the stock MCU ignores [emulator]. Never use them. If an attempt fails, restart Android before trying again, because the service may stay in update mode. [static]

**SWD restore (route C)** would write your own 64 KiB dump from stage 3 back. No tested flash procedure or driver exists for this project. Do not improvise it. Stop and get it reviewed, and give a separate go-ahead for that write.

## Risks software cannot remove

- Wrong wiring, a probe or adapter at the wrong voltage, a slipped test hook, or static can damage the MCU or SoC.
- The replacement drives power, fan, amplifier and light outputs from observed behaviour. No schematic or board measurement confirms them.
- A damaged or erased resident bootloader cannot be repaired by any update file. Without a dump from this unit it may be unrecoverable.
- Power loss during a flash write, flash wear and marginal supply.
- The update check is one checksum byte and a text tag. A wrong but well-formed image is accepted.
- The emulator has not been compared with the real chip. "Passed in the model" is not evidence about your board.
