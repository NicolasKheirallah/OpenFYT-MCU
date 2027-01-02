# OpenFYT MCU vs. Stock FYT MCU

OpenFYT compared with the stock FYT `L7870` MCU firmware, build `2026.07.21` (`NOR_53_L7870_N32P48F64_3G_E60`), for the Nations `N32G031`.

> OpenFYT is not certified and not affiliated with FYT. Flashing is at your own risk and can leave the unit unusable. Read the [warnings](../README.md#warnings-read-before-flashing) first.

**OpenFYT matches the stock 2026.07.21 behavior compared below, with the deliberate differences and remaining edge cases listed on this page.** The stock-key translation details and settled questions are [first](#stock-host-key-translation-and-settled-questions).

Contents:

- [What the evidence covers](#what-the-evidence-covers)
- [Stock host-key translation and settled questions](#stock-host-key-translation-and-settled-questions)
- [Feature by feature](#feature-by-feature)
- [Where OpenFYT behaves differently on purpose](#where-openfyt-behaves-differently-on-purpose)
- [What OpenFYT adds](#what-openfyt-adds)
- [Trade-offs](#trade-offs)

## What the evidence covers

Run `python3 target/n32g031/tests/stock_parity_test.py <openfyt.bin> <stock-full.hex>` with the July 21, 2026 full flash dump. The test verifies its SHA-256 before running both images in the machine model.

**Incomplete commands.** Stock can reuse bytes from a previous payload, including one with a failed checksum. OpenFYT rejects incomplete window (`06`), bit (`0C`), clock (`0D`), key-mode (`32`), baud (`67`) and touch (`E6`) requests. This prevents a truncated command from changing settings or repeating an infrared action. The paired test checks each firmware's expected behavior separately for the short and touch cases. A passing result for those cases records a deliberate difference.


Both firmwares were run in a model of the chip, given the same input, and watched at the pins and serial ports. Nothing here was measured on a board.

- One stock build was used. Older builds [behave differently](#older-stock-builds), and your unit may run another.
- The gap list comes from a command sweep on 2026-12-26: subcommands `0`–`255` of command `01` in groups `00`–`11`, `37`, `55`, `56`, `7A` and `AA`, every other opcode with one argument pattern, and extra argument ranges for `06`, `0B`, `74`, `E4` and `E6`. The commands it found with a visible effect were added on 2026-12-27.
- The sweep started from one state: ignition on, host booted and initialized, DVD source. A command that only acts in another state would be missed. That is how the sweep overlooked `7E`, `06 23`–`26` and four bits of `0C`: they act only on a later ignition, reverse or clock event. They were found on 2026-12-27 by sending those events afterwards, together with the inputs PB11, PF6 and PF7.
- A second audit on 2026-12-31 compared the stock image against the working tree and closed the remaining confirmed gaps: the host-key lookup table, `0x30`, `AA 5x` and `01 56` handlers, `AA 63`/`AA 90`, key modes, unvalidated clock, RAM-only baud, PF6/PF7 timing, panel `97` persistence, host silence and retry timing, trial retry while unproven, sleep-loop counters, and the 50 KiB flash layout. Remaining unverified stock-side effects are noted below.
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

## Stock host-key translation and settled questions

### Keys for a DVD drive, a TV tuner and an MCU radio

Stock has a 142-record three-byte translation table at `0x0800C814`: 34 group-00 state records and 108 key-group records in the groups `01 01`–`01 04` and `01 0A`. Four special cases are handled separately (`01 01 11`, `01 01 20`, `01 02 A0`–`A4` and `01 0A 40`). What comes out depends on the current source. With every source selected in turn, stock answers:

| Source | Requests | Stock sends |
|---|---|---|
| DVD (`10`) | Groups `01`–`04` | `01 A1 02 nn`, keys for the DVD drive |
| Radio (`12`) | Groups `01`–`04` | `01 03 82 nn`, keys for a radio run by the MCU |
| Bluetooth phone (`17`) | `01 01 30`–`39`, `01 04 30`–`39` | `01 07 30 n`, digits |
| Bluetooth music (`19`) | Groups `01`–`04` | `01 07 20 n`, track keys |
| Audio player (`1A`) | Groups `01`–`04` | `01 38 20 n`, `01 38 30 n`, `01 38 40 n`, `01 01 20 n` |
| Any ready source (not standby or reverse) | `01 01 20`, `01 0A 40` | `01 A1 02 5B`, `01 00 11 2B` |
| DVD only | `01 01 25`, `01 01 27`, `01 01 28` | `01 A1 02 64`, `01 A1 02 65`, `01 A1 02 66` respectively |
Clean stock runs in true standby emitted nothing for `01 01 25`, `01 01 27` or `01 01 28`; standby remained active. The earlier standby response for `01 01 28` was a contaminated probe result. The verified ready-source outputs above are the only responses reproduced for those three requests.

In the vendor's service group `01` is sent only by the DVD drive code, `02` and `04` by the TV tuner code, `03` by the code for a radio run by the MCU, and `0A` by the sound code. The DVD code runs only if a DVD serial device is present. The radio code depends on the platform name the MCU reports (`EF "_ivd"`), and for this one the service uses a radio that the MCU does not run.

**OpenFYT implements the 142-record table for outputs carried over the host UART**: the 34 group-00 state records plus all 108 key-group records in groups `01 01`–`01 04` and `01 0A`, compacted per group, with the source-dependent outputs above and the four special cases (`01 01 11`, `01 01 20`, `01 02 A0`–`A4` and `01 0A 40`) handled separately. It also reproduces the Bluetooth-music play/pause toggle (`01 02`/`01 03`/`04 02`/`04 03` alternate `01 07 20 00` and `01 07 20 01`), the two-frame DVD sequence for code `0x54` (`01 01 20 25` then `01 A1 02 2C`), drops key-group output in reverse and ends standby with `01 01 11`. Stock source `0x11` routes 23 keys to a separate `0xEA01` PA11 infrared encoder. The migration-safe release includes that encoder. Steering and panel keys do not use this table.

### Settled questions

- **The "stored mode value" is the current source.** Stock keeps an internal number for it, for example `7` in reverse, `22` in standby and `23`–`27` for sources `28`–`2C`, and branches on that. Read from stock's memory in the model after each command. `61` never changes it. OpenFYT keeps the source too and uses the same source-dependent key translation above.
- **`61 a b`** is the CAN protocol and trim level the user picked in Android. Stock only stores and echoes it. OpenFYT does the same.

- **Option bits.** Stock acts on five: `0A` bit 6 (suspend or full power-off), and `0C` bits 0 (ignore reverse), 11 (start-stop), 13 (camera always powered) and 15 (PC13 not switched automatically). OpenFYT implements all five. The other 19 are kept for Android, which reads them back: in `0A` bit 3 a sound option, in `0C` radar (1, 4), illumination (2, 3), 360° view (5), camera type (6), screen off delay (8), panel keys (9) and reversing lines (12). No instruction in the stock image reads them apart from load, save and echo.
- **Player status and mute.** Source command `01 00 1A` normally resets the player and sends `01 00 FD 82`. A transition from source 7 (`01 00 17` or `01 00 1E`) preserves the status byte. `74 05` sets playback bits, `74 06` sets picture bits, and `0B 02` controls bit 7. A change to elapsed time (`74 01`) or track (`74 03`) clears bit 7. Stock compares hours, minutes and seconds. OpenFYT compares the equivalent 16-bit seconds. Total time, total tracks and other internal fields without known outputs are omitted.
- **DVD transitions.** A new DVD session clears the `E4 CC` playback latch. A quick return before the delayed exit preserves it and cancels the pending `01 A1 02 5A`. With active playback, switching to source 7 pauses with `01 A1 02 24` and returning resumes with `01 A1 02 60`. OpenFYT models the visible transitions and the PA13 timer. Stock also stores internal `E4 CD`–`CF` data with no verified output here.
- **`01 AA 63`, `01 AA 90` and the handshake/state commands.** Both `AA 63` and `AA 90` clear the stock host-ready gate (`0x20000C7E`), so gated `01 00`, steering and IR commands are ignored until `01 00 00` reopens the gate in a running state. `AA 90` also resets chunk-A/B settings in OpenFYT's live settings and drives PA13 with a 25 s timer; the next normal save persists that reset.
- **Host restart.** With ignition on, the ordered `01 AA 5A`, `01 AA 5B`, `01 AA 5C` sequence mutes PB6, then drops PB14 and PB3 about one second later. OpenFYT uses its existing amplifier shutdown sequence and ignores this restart request while the vehicle reports motion. Missing or out-of-order steps do not complete the request.
- **Host hold.** `01 56 AA`, `01 56 55`, then `01 56 11` or `01 56 12` inhibits automatic host restart. A subsequent group-`01` command releases the hold. A new valid sequence in the same power session resumes the remaining ticks. Expiry after 1,201 active ticks resets the counter. The two endings produce distinct internal stock values, with no known difference in output. The emulator test checks the final two ticks by seeding the counter near expiry.
  - In the 20260721 emulator trace with the handshake starting at 8,500 ms, stock sometimes loses the next second. At 9,009.5 ms the interrupt sets bit 5 of `0x20000C3C` at `0x0800651C`. The foreground loop has already sampled that bit at `0x0800AAFA` and clears it at `0x0800AB0E` without setting bit 2 of `0x20000C30`. The hold counter only advances on that second flag. Shifting the instruction budget by one instruction per slice around the interrupt restores the tick. OpenFYT counts elapsed seconds and intentionally keeps that tick. This trace establishes a scheduling race in emulation, not its frequency on hardware.

Opcodes `40`, `42` and `43` also appear in the stock command table, but their handlers (`0x08002180`, `0x08002182`, `0x08002184`) are empty `bx lr` stubs with no CAN or other side effects.

### Smaller differences

- A short fixed-width command cannot reuse an earlier payload in OpenFYT. In paired probes the stock device model reuses bytes for incomplete `06`, `0C`, `32`, `67` and `E6` requests. OpenFYT rejects the incomplete request, including an odd list of mode bytes. Complete commands keep their normal behavior.
- After retained suspend, the first state request starts a seven-report countdown for PB13. Delaying the request by 0, 250, 650 and 950 ms in the same stock wake trace gave waits of 6,194, 6,944, 6,544 and 6,244 ms. An explicit amplifier delay still takes precedence.
- The L7870 starts the fan as soon as the application verifies the image and configures PC15. L6315 keeps the fan low on cold start.
- The initial panel report includes camera status immediately. When wired reverse or the host camera turns off, the next ten 100 ms scans each send one clear. On a shared second boundary, the clear follows ACC and precedes the rotating reports. A new camera activation cancels pending clears. The state dump leaves ACC and camera reporting on their own schedules.
- The comparison records periodic frames separately and checks their order and count. Timing drift near a scenario boundary can produce a difference that needs trace review.

- The infrared words for `01 09 16`–`23` are copied from what stock emits. They have not been tried against a receiver.

## Feature by feature

**Same** means the model comparison showed the same behavior with default settings.

### Power and ignition

| Feature | Stock | OpenFYT |
|---|---|---|
| Ignition and reverse inputs, debounce | Yes | Same |
| Ignition loss | Counts at the first one-second tick, but not within 0.5 s | Same |
| Shutdown delay `7E 00 hi lo`, in seconds | Keeps PB6, PC13 and the ignition-on report. The loss and supply reports continue. PA13 mutes for the last 4 s of the hold | Same |
| Start-stop `0C 0B 01` | Delays only the ignition-off report `01 00 00 32` until PC13 goes dark | Same |
| Ignore the reverse input `0C 00 01` | Yes | Same |
| PF6/PF7 active-low indicator inputs (vendor service label), `01 00 17 n` | 10 ms scan; debounced about 400 ms on and 1.1 s off; both-low hazard check about 30 ms; reports on change and about once per second: `00` none, `01` left/PF6, `03` right/PF7, `05` both/hazard | Same debounce, hazard and change+1 s reports. Separate from CAN turn-signal data; harness wiring not measured |
| Host supply, power and power-key sequencing | Yes; a silent host with ignition on is power-cycled up to 10 times | Same, including the silent-host retry while trial is unproven |
| Suspend handshake after ignition off (30 s) | Yes | Same |
| Sleep, deep off, wake by ignition | Yes | Same |
| PA10 wake with host supply on | Seven falling edges after PA3 stays below 114 | Same threshold, with battery and wake-loop protection |
| `01 FC CF n` | `01` on suspend agreement or ACC return while waiting, `00` on request timeout | Same three outcomes |
| Host heartbeat `06 20 n` | Yes | Same, restart slightly sooner |
| One-shot suspend delay `7F` | Yes; with ignition off and `hi` zero it suspends in about 1.5 s without storing; with `hi` nonzero while off it still stores for the next ignition-off | Same off-state paths and 16-bit minutes |
| Full power-off instead of suspend (`0A` bit 6 clear) | Yes | Same |
| Soft off `01 00 01` | Yes | Same |
| Low-supply protection (threshold `64`, 0.5 s) | Fixed | Same, and configurable |
| Silent host with ignition off | Power-cycles for as long as ignition stays off | **Different:** switches fully off (battery protection; distinct from the ignition-on retry, which matches) |

#### Sleep checks against 2026.07.21

After `01 AA 62`, PB3 dropped while PB14 stayed high. In the model, with ignition off and PA3 at 113, six PA10 falling edges left PB3 low. Seven pulsed PB15 low and brought PB3 back up. At 114, seven edges did nothing. Moving PA3 from 114 to 113 after sleep began also enabled wake. Stock counts low-going edges in the interrupt at `0800CA8C` and checks for seven at `0800279E`. The test drove the pin directly, without sending UART bytes. OpenFYT masks EXTI10 on resume. Stock still had the interrupt enabled 1.1 s after the seventh edge. OpenFYT also implements stock's additional sleep-loop conditions: the 2501-tick (about 25 s) low-PA3 majority counter requests a host wake, and 4320 parked minutes (72 h) cut the remaining sleep short.

After PA10 wake with ACC off, stock answered `01 AA 60`, `01 00 52` (beep), `01 00 A0`–`A2`, `01 00 F5`/`F6` and settings commands, while ignoring other `01 00` commands. Resumption happens in two stages in stock: table-dispatched `01 00` commands (`00`–`2C`, including `00` and `1C`) stay gated by the power state (`20000AA5 == 0`) until about 1.25 s after ACC returns (500 ms ACC debounce + 500 ms power-on settle + 220 ms sequencing); `01 00` sub-handlers at `08004862`/`08004A34` (`32`, `42`/`43`, `53`/`54`, `56`/`57`, `62`/`63`, `76`/`77`, `96`/`97`, `A3`, `C4`–`C7`, `DB`/`DC`), `01 10` steering and `01 09` IR stay gated by `20000C7E` until `01 00 00` completes after that settle. OpenFYT matches both stages.

With the stock wake counter at `20000730` preset to 9, the next request woke the host. Preset to 10, it cut PB14 instead. This checks the branch, not eleven complete parking cycles. OpenFYT resets its count on ignition return and retains its existing sleep deadline and optional wake guard.

Both firmwares sent `01 FC CF 01` immediately before `01 00 89 54` on agreement or ignition return during the request. With no response, both sent `01 FC CF 00` about 120 s after the first `01 00 89 53`.

After an explicit host power cycle, OpenFYT allows 10 seconds for a response after the host enters its running state. Further unanswered attempts have a 6.9 second reply window and a 6.8 second power cycle. A valid reply clears the retry count. The retry limit, handshake hold and low-voltage guard remain in force.

With the default suspend policy and PA3 held high, the emulator measured 117.3 seconds from PB3 falling to PB14 falling. OpenFYT uses that interval for the default fast sleep deadline. With suspend disabled, PB14 drops after 11.92 seconds and the supply stays down for at least one second before a restart. Configured sleep profiles and low-voltage cutoffs can shorten these intervals.

### Audio, amplifier, antenna, handbrake

| Feature | Stock | OpenFYT |
|---|---|---|
| Sound enable (`PB6`) and audio mute (`PA13`) | Yes | Ordinary source changes can extend a pending mute. They leave a released PA13 low. DVD entry asserts its own mute. |
| Mute key, temporary mute `01 AA 71`, timed mute `76`, `30` | Yes | A valid `01 00 00` releases temporary PB6 mute even while the state reply is rate-limited. PA13 keeps its separate deadline. |
| Amplifier enable (`PB13`), saved | On 6–7 s after the state request | 6.5 s on cold start. On retained wake, the seventh ACC report after the request (6–7 s). |
| Antenna supply (`PB7`), saved | Yes | Same |
| Handbrake report (`PB10`) | Open wire reads as on | Same, including the risk |
| Sound source selection `01 00 10`–`2C`, standby start and end | Yes | Same |
| Buzzer and key beep, on/off | Yes | Same |

### Panel, camera, display, lights

| Feature | Stock | OpenFYT |
|---|---|---|
| Illumination output PC13 on/off, including on host request | Yes | Same |
| Parking-light input PB11: lights PC13 and the buttons, off 0.9 s after release | Yes | Same |
| PC13 by time of day, `97` with `06 23`–`26` | Yes; `97` is stored in stock settings key 0 bit 5 and restored after MCU reset, and only `96` (or a settings reset) ends it | Same, including persistence across MCU reset (internal clock starts at 00:00; the mode reloads via `01 00 00`) |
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
| Key modes: press, repeat, long press (2, 5, 10, 20, 6 s) | Yes; key 0 is forced to mode 2, keys 1–17 accept any mode byte 0–255, and the bulk `33` list omits stored modes of 7 or higher | Same: named modes 0–6, raw modes 0–255, key 0 forced 2, full-state omission treated as complete |
| Steering learn option `01 10 50`, `51`, saved and imported | Yes | Same |
| Panel keys: learn, read, write | Yes; a short `C6` write reuses whatever follows the frame in memory | Same for complete writes. In a short `C6` write OpenFYT fills the missing bytes with zero (deliberate) |
| Rotary knob | Yes | Same |
| Infrared codes `01 09 n` | Yes | Same, with a clean first code |
| Screen position sent as infrared, `E6` | Yes | Same words for complete coordinates. Incomplete requests are ignored. |
| Fixed infrared codes `01 00 76`, `77` | Yes | Same words |
| DVD source notice `01 A1 50 05` eleven times, `01 01 11`, `01 01 20`, `01 02 A0`–`A4`, `01 0A 40` | Yes | Same bounded burst and first-frame timing |
| Other host key requests, groups `01 01`–`01 04`, `01 0A` | Yes, 108 key-group records | Same host-UART translations; the separate `0x11` TV/tuner PA11 encoder needs `--tv-ir` |

### Vehicle adapter (CAN-box)

| Feature | Stock | OpenFYT |
|---|---|---|
| Baud rate `67`, host data `E9`, pass-through both ways | Yes; `67` accepts any 24-bit wire value, always echoes it and keeps it in RAM only | Same wire bytes, order and RAM-only stock field. OpenFYT uses 38400 as the hardware fallback for zero; values outside 1200–921600 may make the link unusable until reset |
| Receive buffering | 1000-byte overwrite ring, at most 100 bytes per `E9` frame, flushed when at least 6 ms passed since the last flush or 21 bytes are available; silently skips TX while USART2 is disabled | 512-byte DMA ring that keeps receiving during flash writes, whole-frame grouping, counters, silent drop of host TX while USART2 is disabled, and batches of up to 100 bytes |
| Frame grouping | None known | Keeps known frame formats whole, combines them when the host link is behind |
| Damaged frame filter | None | Optional |
| Error and drop counters | None found | Read with `F2` |
| Vehicle-protocol behavior inside the MCU | None. The protocol number is only stored | Optional (`F5` profiles/rules, off by default) |

### Settings, update and safety

| Feature | Stock | OpenFYT |
|---|---|---|
| Flash layout | Stock settings at `0x0800F000`–`0x0800FFFF`; stock image 44,264 bytes | Application region `0x08002000`–`0x0800E7FF` (50 KiB); settings log 2 pages at `0x0800E800`–`0x0800EBFF`; trial log 2 pages at `0x0800EC00`–`0x0800EFFF`; stock settings `0x0800F000`–`0x0800FFFF` never written |
| Settings save timing | About 4–5 s after the last change while the host is ready; immediate while the host is uninitialized or updating | OpenFYT log: 4 s after the last ready-host edit, with bounded urgent flushes for hand-over/power loss; repeated failures are rate-limited and remain visible as storage faults |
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
- Cold startup uses a fixed 6.5 s amplifier delay. Stock varies from 6 to 7 s.
- Just after a start, a short ignition loss returns the sound with the panel.
- The first infrared code after a start has its leading edge.
- A frame that does not fit the transmit buffer is dropped whole and counted.

## What OpenFYT adds

All optional behavior is off by default. Details and ranges are in the [protocol reference](protocol.md).

### Always on

| Addition | What it does |
|---|---|
| Image check | CRC-32 of the application before any pin is driven; three failures hand over to the bootloader |
| Trial mode | A new image has 5 minutes of ignition-on time on first start to prove the host link, or it hands over to the bootloader; each retry after a hand-over gets 2 minutes (8 × 15 s slices). Host retry still works while trial is unproven |
| Crash-streak fallback | 8 faults or watchdog resets in a row hand over to the bootloader |
| Watchdog and bounded waits | Stock already starts/configures the IWDG (`0x080066A6`) and feeds it in the main loop (`0x0800672C`) and delay loop (`0x08007044`); OpenFYT adds bounded waits and recovery, with hang resets in about 5 s |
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
| Command coverage | Complete | Same stock command coverage for confirmed commands; remaining unverified edge cases are listed above |
| Vendor support | Vendor updates | None |
| Source | Closed | Open |
| Application size | 44,264 bytes (about 43 KiB) | 50,684 bytes in the current migration-safe Clang release image, leaving 4 bytes before the surviving legacy settings page and 516 bytes in the 50 KiB region; see the [flash budget](flash-budget.md) |

The size is not a measure of quality or of how much each one does.
