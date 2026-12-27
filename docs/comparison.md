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
- The sweep started from one state: ignition on, host booted and initialized. A command that only acts in another state would be missed.
- Command meanings are not stored in the firmware. Where a purpose is given below it is inferred.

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

### Found in the code, effect not reproduced

These are in the stock disassembly, but no test made them do anything visible. They may depend on a state, a vehicle setting or hardware that the model does not set up.

- **Host key requests in groups `01`–`04` and `0A`.** Stock maps about 140 `(group, code)` pairs to internal action codes. The code is used on a path that depends on a stored mode value (`7` or `22`). OpenFYT has none of this mapping. The requests in these groups that had a visible effect (`01 01 11`, `01 01 20`, `01 02 A0`–`A4`, `01 0A 40`) are handled.
- **Behavior that depends on an unconfirmed stored mode value.** The stock disassembly branches on the values `7`, `11`, `22` and `23`–`28`. Setting `61 a b` to these values changed nothing in the tests, and there is no evidence that stock runs vehicle-protocol logic inside the MCU or that `61` sets this value. OpenFYT stores and echoes `61` like stock (and offers optional user-configured CAN profiles and signal rules via `F5`, off by default).
- **Messages to the host that OpenFYT never sends:** `01 07 20 n`, `01 07 30 n`, `01 38 50 n` and `01 38 60 40`.
- **Opcodes `74` and `E4`.** Not implemented; OpenFYT ignores both. Disassembly of the stock binary shows neither touches `USART2`, so they are not CAN-box commands. `74` (`0x0800AFCC`) takes three argument bytes, branches on the first (8 cases) and splits a 16-bit value into hours, minutes and seconds by repeated division by 60, storing the result in RAM at `0x20000BE0`. `E4` (`0x080098F2`) handles sub-codes `CC`–`CF` and updates a RAM structure at `0x20000B9C`. Their purpose is inferred only (they look like time and display state for the host), and no test or capture has shown an effect at a pin or on the host link.

Opcodes `40`, `42` and `43` also appear in the stock command table, but their handlers (`0x08002180`, `0x08002182`, `0x08002184`) are empty `bx lr` stubs with no CAN or other side effects.

### Smaller differences

- Stock remembers over an ignition cycle that the host chose the idle source, and resumes the notice `01 A1 50 05` once the host is up. OpenFYT resumes it when the host selects the idle source again.
- With the idle source selected, stock sends one `01 A1 02 5A` at soft off and at ignition off, and mutes again for 1.9 s on a second `01 00 00`. OpenFYT does neither.
- Stock sends the reply `01 01 10 00` to the idle source twice. OpenFYT sends it once.
- Stock sends its clock (`0D` + 6 bytes) once after a full power cycle of the host. OpenFYT sends none.
- After a silent host, stock spaces its retries further apart. OpenFYT makes the same number of retries, sooner.
- The infrared words for `01 09 16`–`23` are copied from what stock emits. They have not been tried against a receiver.

## Feature by feature

**Same** means the model comparison showed the same behavior with default settings.

### Power and ignition

| Feature | Stock | OpenFYT |
|---|---|---|
| Ignition and reverse inputs, debounce | Yes | Same |
| Host supply, power and power-key sequencing | Yes | Same |
| Suspend handshake after ignition off (30 s) | Yes | Same |
| Sleep, deep off, wake by ignition | Yes | Same |
| Host heartbeat `06 20 n` | Yes | Same, restart slightly sooner |
| One-shot suspend delay `7F` | Yes | Same |
| Full power-off instead of suspend (`0A` bit 6 clear) | Yes | Same |
| Soft off `01 00 01` | Yes | Same |
| Low-supply protection (threshold `64`, 0.5 s) | Fixed | Same, and configurable |
| Silent host with ignition off | Power-cycles for as long as ignition stays off | **Different:** switches fully off |

### Audio, amplifier, antenna, handbrake

| Feature | Stock | OpenFYT |
|---|---|---|
| Sound enable (`PB6`) and audio mute (`PA13`) | Yes | Same |
| Mute key, temporary mute `01 AA 71`, timed mute `76`, `30` | Yes | Same |
| Gain bits (`0B 05 n`) | Yes | Same |
| Amplifier enable (`PB13`), saved | On 6–7 s after the state request | Same, always 6.5 s |
| Antenna supply (`PB7`), saved | Yes | Same |
| Handbrake report (`PB10`) | Open wire reads as on | Same, including the risk |
| Sound source selection `01 00 10`–`2C`, call start and end | Yes | Same |
| Buzzer and key beep, on/off | Yes | Same |

### Panel, camera, display, lights

| Feature | Stock | OpenFYT |
|---|---|---|
| Panel on/off, including on host request | Yes | Same |
| Camera output, reverse reports, camera on request | Yes | Same |
| Backlight (`0B 03 n`) | Linear, immediate | Same, optional gamma, fade, night floor |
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
| Idle-source notice `01 A1 50 05` each second, `01 01 11`, `01 01 20`, `01 02 A0`–`A4`, `01 0A 40` | Yes | Same, see [smaller differences](#smaller-differences) |
| Other host key requests, groups `01 01`–`01 04`, `01 0A` | Effect not reproduced | **Missing** |

### Vehicle adapter (CAN-box)

| Feature | Stock | OpenFYT |
|---|---|---|
| Baud rate `67`, host data `E9`, pass-through both ways | Yes | Same bytes and order |
| Receive buffering | 6 ms batches | 512-byte DMA ring that keeps receiving during flash writes |
| Frame grouping | None known | Keeps known frame formats whole, combines them when the host link is behind |
| Damaged frame filter | None | Optional |
| Error and drop counters | None found | Read with `F2` |
| Vehicle-protocol behavior inside the MCU | No evidence found (stored-mode branches unconfirmed) | Optional (`F5` profiles/rules, off by default) |

### Settings, update and safety

| Feature | Stock | OpenFYT |
|---|---|---|
| Settings area | `0x0800F000`–`0x0800FFFF` | `0x0800E000`–`0x0800E7FF`; stock area never written |
| First start on a unit with stock settings | n/a | Imports learned keys, brightness, gain and line settings once |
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
- No clock frame is sent.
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
| Display and lights | Gamma curve, fade speed, headlight night floor, fixed button color and night dimming |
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
| Steering-key macros | 8 slots: mute, fan, backlight, infrared, ignore or remap on a short, long or double press |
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
| Command coverage | Complete | Misses the code whose effect was not reproduced |
| Vendor support | Vendor updates | None |
| Source | Closed | Open |
| Application size | About 43 KiB | About 42 KiB of the 48 KiB limit |

OpenFYT is smaller partly because it does less; the size is not a measure of quality.
