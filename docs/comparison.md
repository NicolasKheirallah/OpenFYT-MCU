# OpenFYT MCU vs. Stock FYT MCU

OpenFYT compared with the stock FYT `L7870` MCU firmware, build `2026.07.21` (`NOR_53_L7870_N32P48F64_3G_E60`), for the Nations `N32G031`.

> OpenFYT is not certified and not affiliated with FYT. Flashing is at your own risk and can leave the unit unusable. Read the [warnings](../README.md#warnings-read-before-flashing) first.

**OpenFYT is not yet a complete replacement.** The stock firmware has code that OpenFYT does not have, and some small behaviors differ. They are listed [first](#what-stock-does-that-openfyt-does-not).

Contents:

- [What the evidence covers](#what-the-evidence-covers)
- [What stock does that OpenFYT does not](#what-stock-does-that-openfyt-does-not)
- [Feature by feature](#feature-by-feature)
- [Where OpenFYT behaves differently on purpose](#where-openfyt-behaves-differently-on-purpose)
- [What OpenFYT adds](#what-openfyt-adds)
- [Trade-offs](#trade-offs)

## What the evidence covers

Both firmwares were run in a model of the chip, given the same input, and watched at the pins and serial ports. Nothing here was measured on a board.

- One stock build was used. Older builds [behave differently](#older-stock-builds), and your unit may run another.
- The gap list comes from a command sweep on 2026-12-26: subcommands `0`–`255` of command `01` in groups `00`–`11`, `37`, `55`, `56`, `7A` and `AA`, every other opcode with one argument pattern, and extra argument ranges for `06`, `0B`, `74`, `E4` and `E6`. The commands it found with a visible effect were added on 2026-12-27.
- The sweep started from one state: ignition on, host booted and initialized, DVD source. A command that only acts in another state would be missed. That is how the sweep overlooked `7E`, `06 23`–`26` and four bits of `0C`: they act only on a later ignition, reverse or clock event. They were found on 2026-12-27 by sending those events afterwards, together with the inputs PB11, PF6 and PF7.
- The stock firmware does not name its commands. Names come from the vendor's Android service, which sends them and labels the reports, and for the reverse line from the host's kernel driver. They were checked on 2026-12-28 against the service, the device tree and stock running in the model. What a unit still has to settle is [listed in the specification](../specifications/head-unit.md#only-a-unit-can-tell).

### Older stock builds

Compared in the model on 2026-12-26. Each older stock build was run against the baseline build (2026.07.21) in the 86 scenarios. No build as old as the unit's was available.

| Older build | Scenarios that differ | Supply reading in the model |
|---|---|---|
| 2026.06.08 | 1 (timing) | full scale |
| 2026.01.22 | 10 | 110 of 255 |
| 2025.10.10 | 12 | 110 of 255 |

- After a suspend, both 2025.10.10 and 2026.01.22 switch PC14 off about 10 s earlier than the baseline (20.5 s, not 30.5 s, in the plain case).
- Both treat a high supply reading as bad and turn the panel and sound lines off. 2025.10.10 still accepts 166 of 255, and both reject 170. The baseline accepts every reading tested up to 250. At full scale 32 scenarios differed for 2025.10.10, mostly for this reason. The voltage behind these readings has not been measured.
- The remaining differences concern low supply, the fan output, knob frames (2025.10.10 only) and ignition returning during shutdown.

So the baseline is not behaviorally identical to older builds. Check sleep, wake and supply behavior after an official update.

## What stock does that OpenFYT does not

### Keys for a DVD drive, a TV tuner and an MCU radio

Stock translates about 140 host requests in the groups `01 01`–`01 04` and `01 0A` into internal key codes. What comes out depends on the current source. An earlier version of this page called the effect "not reproduced", because the sweep ran with one source only. With every source selected in turn, stock answers:

| Source | Requests | Stock sends |
|---|---|---|
| DVD (`10`) | Groups `01`–`04` | `01 A1 02 nn`, keys for the DVD drive |
| Radio (`12`) | Groups `01`–`04` | `01 03 82 nn`, keys for a radio run by the MCU |
| Bluetooth phone (`17`) | `01 01 30`–`39`, `01 04 30`–`39` | `01 07 30 n`, digits |
| Bluetooth music (`19`) | Groups `01`–`04` | `01 07 20 n`, track keys |
| Audio player (`1A`) | Groups `01`–`04` | `01 38 20 n`, `01 38 30 n`, `01 38 40 n`, `01 01 20 n` |
| Any | `01 01 20`, `01 0A 40` | `01 A1 02 5B`, `01 00 11 2B`. OpenFYT sends both |
| Most | `01 01 25` | `01 A1 02 5A` |

In the vendor's service group `01` is sent only by the DVD drive code, `02` and `04` by the TV tuner code, `03` by the code for a radio run by the MCU, and `0A` by the sound code. The DVD code runs only if a DVD serial device is present. The radio code depends on the platform name the MCU reports (`EF "_ivd"`), and for this one the service uses a radio that the MCU does not run.

**OpenFYT has none of this translation, apart from `01 01 11`, `01 01 20`, `01 02 A0`–`A4` and `01 0A 40`.** A unit with a DVD drive or an MCU-run TV tuner would miss those keys. Steering and panel keys do not use it.

### Settled questions

- **The "stored mode value" is the current source.** Stock keeps an internal number for it, for example `7` in reverse, `22` in standby and `23`–`27` for sources `28`–`2C`, and branches on that. Read from stock's memory in the model after each command. `61` never changes it. OpenFYT keeps the source too, so nothing is missing apart from the keys above.
- **`61 a b`** is the CAN protocol and trim level the user picked in Android. Stock only stores and echoes it. OpenFYT does the same.

- **Option bits.** Stock acts on five: `0A` bit 6 (suspend or full power-off), and `0C` bits 0 (ignore reverse), 11 (start-stop), 13 (camera always powered) and 15 (PC13 not switched automatically). OpenFYT implements all five. The other 19 are kept for Android, which reads them back: in `0A` bit 3 a sound option, in `0C` radar (1, 4), illumination (2, 3), 360° view (5), camera type (6), screen off delay (8), panel keys (9) and reversing lines (12). No instruction in the stock image reads them apart from load, save and echo.
- **Opcode `74`** carries what the audio or video player shows: playing time, total time, track numbers and picture state. Stock splits the times into hours, minutes and seconds in memory and does nothing with them on this board. The vendor's service has no sender for **`E4`**. OpenFYT accepts and ignores both.

Opcodes `40`, `42` and `43` also appear in the stock command table, but their handlers (`0x08002180`, `0x08002182`, `0x08002184`) are empty `bx lr` stubs with no CAN or other side effects.

### Smaller differences

- When `7F` arrives within the first 3 s after ignition off, stock asks the host to suspend about 3 s after it recognized the ignition loss. OpenFYT asks 1.4 s after `7F`, 0.2 to 0.8 s sooner in the model.
- A second `01 00 00` gets the full state again. Stock stays silent.
- After a silent host, stock spaces its retries further apart. OpenFYT makes the same number of retries, sooner.
- The infrared words for `01 09 16`–`23` are copied from what stock emits. They have not been tried against a receiver.

## Feature by feature

**Same** means the model comparison showed the same behavior with default settings.

### Power and ignition

| Feature | Stock | OpenFYT |
|---|---|---|
| Ignition and reverse inputs, debounce | Yes | Same |
| Ignition loss | Counts at the first one-second tick, but not within 0.5 s | Same |
| Shutdown delay `7E 00 hi lo`, in seconds | Holds PB6, PC13 and the ignition-off reports. PA13 mutes for the last 4 s of the hold | Same |
| Start-stop `0C 0B 01` | Delays only the ignition-off report `01 00 00 32` until PC13 goes dark | Same |
| Ignore the reverse input `0C 00 01` | Yes | Same |
| PF6/PF7 active-low indicator inputs (vendor service label), reported each second as `01 00 17 n` | Yes | Same. Separate from CAN turn-signal data; harness wiring not measured |
| Host supply, power and power-key sequencing | Yes | Same |
| Suspend handshake after ignition off (30 s) | Yes | Same |
| Sleep, deep off, wake by ignition | Yes | Same |
| PA10 wake with host supply on | Seven falling edges after PA3 stays below 114 | Same threshold, with battery and wake-loop protection |
| `01 FC CF n` | `01` on suspend agreement or ACC return while waiting, `00` on request timeout | Same three outcomes |
| Host heartbeat `06 20 n` | Yes | Same, restart slightly sooner |
| One-shot suspend delay `7F` | Yes | Same |
| Full power-off instead of suspend (`0A` bit 6 clear) | Yes | Same |
| Soft off `01 00 01` | Yes | Same |
| Low-supply protection (threshold `64`, 0.5 s) | Fixed | Same, and configurable |
| Silent host with ignition off | Power-cycles for as long as ignition stays off | **Different:** switches fully off |

#### Sleep checks against 2026.07.21

After `01 AA 62`, PB3 dropped while PB14 stayed high. In the model, with ignition off and PA3 at 113, six PA10 falling edges left PB3 low. Seven pulsed PB15 low and brought PB3 back up. At 114, seven edges did nothing. Moving PA3 from 114 to 113 after sleep began also enabled wake. Stock counts low-going edges in the interrupt at `0800CA8C` and checks for seven at `0800279E`. The test drove the pin directly, without sending UART bytes. OpenFYT masks EXTI10 on resume. Stock still had the interrupt enabled 1.1 s after the seventh edge.

After PA10 wake with ACC off, stock answered `01 AA 60`, `01 00 52` (beep), `01 00 A0`–`A2`, `01 00 F5`/`F6` and settings commands, while ignoring other `01 00` commands. Resumption happens in two stages in stock: table-dispatched `01 00` commands (`00`–`2C`, including `00` and `1C`) stay gated by the power state (`20000AA5 == 0`) until about 1.25 s after ACC returns (500 ms ACC debounce + 500 ms power-on settle + 220 ms sequencing); `01 00` sub-handlers at `08004862`/`08004A34` (`32`, `42`/`43`, `53`/`54`, `56`/`57`, `62`/`63`, `76`/`77`, `96`/`97`, `A3`, `C4`–`C7`, `DB`/`DC`), `01 10` steering and `01 09` IR stay gated by `20000C7E` until `01 00 00` completes after that settle. OpenFYT matches both stages.

With the stock wake counter at `20000730` preset to 9, the next request woke the host. Preset to 10, it cut PB14 instead. This checks the branch, not eleven complete parking cycles. OpenFYT resets its count on ignition return and retains its existing sleep deadline and optional wake guard.

Both firmwares sent `01 FC CF 01` immediately before `01 00 89 54` on agreement or ignition return during the request. With no response, both sent `01 FC CF 00` about 120 s after the first `01 00 89 53`.

### Audio, amplifier, antenna, handbrake

| Feature | Stock | OpenFYT |
|---|---|---|
| Sound enable (`PB6`) and audio mute (`PA13`) | Yes | Same |
| Mute key, temporary mute `01 AA 71`, timed mute `76`, `30` | Yes | Same |
| Amplifier enable (`PB13`), saved | On 6–7 s after the state request | Same, always 6.5 s |
| Antenna supply (`PB7`), saved | Yes | Same |
| Handbrake report (`PB10`) | Open wire reads as on | Same, including the risk |
| Sound source selection `01 00 10`–`2C`, standby start and end | Yes | Same |
| Buzzer and key beep, on/off | Yes | Same |

### Panel, camera, display, lights

| Feature | Stock | OpenFYT |
|---|---|---|
| Illumination output PC13 on/off, including on host request | Yes | Same |
| Parking-light input PB11: lights PC13 and the buttons, off 0.9 s after release | Yes | Same |
| PC13 by time of day, `97` with `06 23`–`26` | Yes | Same (internal clock starts at 00:00) |
| Turn off automatic PC13 switching, `0C 0F 01` | Yes | Same (ignores PB11, `97` and reverse; only `C7`/`C6` switch PC13) |
| Camera power PC14 off about 3 s after reverse, `0C 0D 00` | Yes | Same |
| Camera output, reverse reports, camera on request | Yes | Same |
| LCD panel supplies VCOM (`0B 03 n`, PB4) and AVDD (`0B 05 n`, PF0 and PF1) | Follow the host at once | Same |
| Button lights | Color cross-fade | Same, optional fixed color with night dimming |
| Accessory output, fan `7C` | Yes | Same |

### Keys and remote

| Feature | Stock | OpenFYT |
|---|---|---|
| Steering keys: 18 keys, 6 channels, learn and clear | Yes | Same |
| Key modes: press, repeat, long press (2, 5, 10, 20, 6 s) | Yes | Same |
| Steering learn option `01 10 50`, `51`, saved and imported | Yes | Same |
| Panel keys: learn, read, write | Yes | Same. In a short `C6` write the missing bytes read as zero |
| Rotary knob | Yes | Same |
| Infrared codes `01 09 n` | Yes | Same, with a clean first code |
| Screen position sent as infrared, `E6` | Yes | Same words |
| Fixed infrared codes `01 00 76`, `77` | Yes | Same words |
| DVD source notice `01 A1 50 05` each second, `01 01 11`, `01 01 20`, `01 02 A0`–`A4`, `01 0A 40` | Yes | Same, see [smaller differences](#smaller-differences) |
| Other host key requests, groups `01 01`–`01 04`, `01 0A`: keys for a DVD drive, a TV tuner and an MCU radio | Yes | **[Missing](#keys-for-a-dvd-drive-a-tv-tuner-and-an-mcu-radio)** |

### Vehicle adapter (CAN-box)

| Feature | Stock | OpenFYT |
|---|---|---|
| Baud rate `67`, host data `E9`, pass-through both ways | Yes | Same bytes and order |
| Receive buffering | 6 ms batches | 512-byte DMA ring that keeps receiving during flash writes |
| Frame grouping | None known | Keeps known frame formats whole, combines them when the host link is behind |
| Damaged frame filter | None | Optional |
| Error and drop counters | None found | Read with `F2` |
| Vehicle-protocol behavior inside the MCU | None. The protocol number is only stored | Optional (`F5` profiles/rules, off by default) |

### Settings, update and safety

| Feature | Stock | OpenFYT |
|---|---|---|
| Settings area | `0x0800F000`–`0x0800FFFF` | `0x0800E000`–`0x0800E7FF`; stock area never written |
| First start on a unit with stock settings | n/a | Imports learned keys, panel supplies and line settings once |
| Update through the resident bootloader (`EB 00 01`) | Yes | Same |
| Version string `E0` | Yes | Yes, its own version |
| Check of the installed image at start | None found | CRC-32 on every start |
| Check during upload | Single-byte sum | Same bootloader, same sum |
| Recovery from a bad or unusable image | None found | Trial mode, crash counter, optional key chord |
| Fault record | None found | Fault address and event log |

## Where OpenFYT behaves differently on purpose

The full list with reasons is in the [specification](../specifications/head-unit.md#deliberate-differences).

- A host that never answers with the ignition off is switched fully off, to protect the battery.
- A repeated state request `01 00 00` is answered, so a restarted Android process gets the state.
- The amplifier comes on 6.5 s after the state request; stock varies from 6 to 7 s.
- Just after a start, a short ignition loss returns the sound with the panel.
- The first infrared code after a start has its leading edge.
- The clock frame `0D` is sent once after a host power cycle, as stock does.
- A frame that does not fit the transmit buffer is dropped whole and counted.

## What OpenFYT adds

All optional behavior is off by default. Details and ranges are in the [protocol reference](protocol.md).

### Always on

| Addition | What it does |
|---|---|
| Image check | CRC-32 of the application before any pin is driven; three failures hand over to the bootloader |
| Trial mode | A new image has 5 minutes of ignition-on time (2 on retry) to prove the host link, or it hands over to the bootloader |
| Crash-streak fallback | 8 faults or watchdog resets in a row hand over to the bootloader |
| Watchdog and bounded waits | A hang ends in a reset in about 5 s |
| Power-loss-safe settings | Append-only log with CRC, tested against a power cut at every flash word |
| Debug window | `PA13` stays a debug pin for the first 10 s, as in stock |

These lower the risk but cannot recover every failure, such as a damaged bootloader or power lost while the bootloader writes.

### Optional settings (`F1`)

| Area | Settings |
|---|---|
| Supply | Low and recovery thresholds, crank-dip ride-through time, instant mute on a crank dip |
| Ignition | Suspend delay (up to 120 s) |
| Fan | Automatic on/off temperatures from Android's reported SoC temperature, fail-safe time, over-temperature log entry |
| Sound | Unmute delay, amplifier on and off delays, amplifier always on, temporary mute length, mute in reverse, beep length |
| Lights | Fixed button color and night dimming |
| Keys | Match tolerance, double click, holding back the single click until the double-click window ends |
| CAN-box | Damaged-frame filter and its checksum variant |
| Recovery | Both panel key rows held at start enters the bootloader |

### Tools and diagnostics

| Addition | What it does |
|---|---|
| `F0` | Health: reset cause, storage, uptime, fault counts, free stack, trial state |
| `F2` | Live analog inputs, pins, supply, temperature, CAN-box counters and mute reason |
| `F3` | Last fault address and a 24-entry event log |
| `F4` | Reset settings, feature query, clear counters, confirm a trial image, status, steering-key macros, raw settings export |
| Steering-key macros | 8 slots: mute, fan, infrared, ignore or remap on a short, long or double press |
| `control.py` | Watch, configure and install from a computer |
| `bench.py` | Read-only checks of update files, USB sticks, captures, flash dumps and the Android service |
| Companion app | On-unit dashboard, settings, event log and updater ([android/](../android/README.md)) |
| Variants | `--variant` at build time, or `stamp-variant` on a built image, for `NOR`, `SHTU`, `YIN`, `AYI` tags |
| Source | MIT-licensed C with host, sanitizer and emulator tests |

A variant tag only lets the update be accepted. It does not add behavior specific to that variant, and only the `NOR` build was compared.

Macros, image confirmation, `F4 05`–`08`, whole-policy writes and the settings from offset `21` are newer than the `companion-v0.2.0` release.

## Trade-offs

| | Stock | OpenFYT |
|---|---|---|
| Field use | Ships in the head units | Not validated on a head unit for the current version |
| Command coverage | Complete | Misses the keys for a DVD drive, a TV tuner and an MCU radio |
| Vendor support | Vendor updates | None |
| Source | Closed | Open |
| Application size | About 43 KiB | About 43 KiB of the 47 KiB limit |

The size is not a measure of quality or of how much each one does.
