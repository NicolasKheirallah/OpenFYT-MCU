# Head-unit controller for the N32G031

Behavior of the replacement application in [target/n32g031](../target/n32g031/README.md).

**Evidence.** Everything here was observed by running one private original image in a machine model and watching its pins and serial output. It is reference-side material. Nothing has been measured on a board, and the model itself was written from the public device header. Names of lines are inferred from behavior, not from a schematic. Physical meaning, voltages, loads and polarity at the connector are unknown.

## Lines

| Pin | Use | Idle or notes |
|---|---|---|
| PB12, PB2 | Ignition and reverse inputs | Active low. Ignition: 20 ms on, 500 ms off. Reverse: 5 ms |
| PA1, PA3 | Supply and light level | Low below 64 of 255 for 0.5 s. Normal again from 70 for 1.2 s |
| PA0, PA2 | Panel key ladders | A few counts of noise are ignored |
| PA4 | Rotary knob level | Four levels |
| PA6, PA7, PB0, PB1 | Steering-key ladders | Scanned in three phases of 5 ms, giving six channels |
| PB14, PB3, PB15 | Host supply, host power, host power key | Host resumes on a low pulse of the key |
| PA8 | High while running, low in reverse | Function unknown |
| PB6 | Sound enable | Held low until the host is up |
| PC13, PC14, PC15 | Panel, accessory output, fan | |
| PF0, PF1 | Gain bits | |
| PB4 | Brightness PWM, TIM3 channel 1 | Percent of 320 counts, never below 2 |
| PB5, PA15, TIM8 channel 2 | Three lights that cross-fade | Until the host takes over |
| PA11, PA12 | Infrared output, buzzer | NEC without carrier. 2 kHz for 60 ms |
| PA9, PA10 | Host serial, 115200 8N1 | |
| PA13 | Unknown. Shared with the debug port | Stays a debug pin for the first 10 s |
| USART2 | Vehicle adapter | 1200 to 230400 (default 38400), set by the host |

## Power

1. Supply on, 1 s later host power, 0.8 s later running.
2. A host that never reports within 7.1 s is power-cycled, at most 10 times.
3. Ignition off for 30 s: ask the host to suspend, then two confirmations, then sleep. After 2 minutes the supply goes off too.
4. Ignition on: power key pulse and back to running.
5. `06 20 n` arms a heartbeat. If the host does not repeat it within n seconds it is power-cycled. `FF` leaves the timer alone. Ignition off disarms it.
6. `7F hi lo` with the ignition on sets the delay of step 3 in minutes, for the next ignition-off only. Received with the ignition already off and `hi` zero, it means suspend in about 1.5 s.
7. Low supply turns off panel and sound and holds back flash writes.
8. The panel line goes off 1.1 s after ignition loss is recognized, even if the ignition returns in between.
9. Asleep, the controller runs from its internal 8 MHz clock with the PLL, converter and serial ports off, as the original does. In addition the core halts between ticks. It does not use a stop mode. Sleep current is unmeasured.

### States and events

Each state is reset in [reset.txt](../target/n32g031/scenarios/reset.txt). The other cells are covered by the scenario named, or by the comparison with the original.

| State | Ignition on | Ignition off | Host silent | Time limit |
|---|---|---|---|---|
| Supply, host starting | No change | Applies once running | No change | Running after 1.8 s |
| Running | Cancels the suspend delay | Starts it (drive) | Restarted after 7.1 s, only if it never reported or misses its heartbeat (silent-host) | Ask after 30 s |
| Ask | Wake pulse, running | No change | Fully off after 2 min (silent-host) | |
| Confirm, settle | Wake pulse, running | No change | Fully off after 2 min | |
| Suspend | Finishes, then wakes | No change | Finishes | Asleep after 5.1 s |
| Asleep, supply on | Wake (wake) | No change | No change | Fully off after 2 min (drive) |
| Fully off | Wake, supply on (drive) | No change | No change | |
| Waking | No change | Applies once running (wake) | No change | Running after 0.4 to 2.6 s |

Only the ignition wakes it. Reverse, supply changes and serial traffic do not. Ignition pulses under 20 ms on or 500 ms off are ignored.

## Host link

`88 55`, length (2, high first), payload, XOR of length and payload. The first payload byte is the command.

| Host sends | Meaning | Reply |
|---|---|---|
| `01 AA 60` | Host is up | `01 00 89 60` |
| `01 AA 5F`, `61`, `62` | Suspend agreed, confirmed, finished | |
| `01 AA 5D`, `70` | Power-cycle the host | |
| `01 00 00` | Send full state | All settings and inputs |
| `01 00 01` | Soft off | |
| `01 00 05`, `06`, `52` | Mute, sound on, beep | |
| `01 09 n` | Send infrared code n | |
| `01 10 01`, `00`, `02` | Learn steering keys, stop, clear | Levels every 100 ms |
| `35 k` | Store the held key as k (0 to 17) | `36 k level` |
| `32 k m` | Key mode: 0 press, 1 repeat, 2 to 6 long press | `33 k m` |
| `C1`, `C2`, `C5`, `C6` | Panel key learning, key id, read and write table | `C3`, `C5` |
| `0B 03 n`, `0B 05 n` | Brightness 0 to 100, gain 0 to 3 | `0B 04 n`, `0B 06 n` |
| `0A`, `0C`, `06 23`–`26`, `61`, `7E`, `B6` | Stored options without a known effect, except bit 6 of `0A` | Echo |
| `67 a b c`, `E9 …` | Adapter baud rate, data to the adapter | `67`, received data as `E9` |
| `7C n`, `7F hi lo` | Fan, suspend delay, see Power | |
| `EB 00 01` | Hand over to the resident bootloader | |
| `F0` | Health report. **Not an original command** | `F0 01` cause, storage, power, starts (2), faults (2), free stack (2), uptime (4), dropped (2), damaged (2), trial (4) |
| `F1` | OpenFYT policy (`00` get, `01 off val` set, `02 temp` SoC °C fan, `03 r g b night` RGB). **Not original** | Echo / updated state |
| `F2` | Live ADC, GPIO, backlight, SoC temp and UART2 error snapshot. **Not original** | `F2 01` + 54 bytes |
| `F3` | Crash (`PC`, `LR`) and 8-entry event black-box log. **Not original** | `F3 01` + `PC` (4), `LR` (4), `bus_err` (2), count, events |
| `F4` | Safe maintenance (`01` reset OpenFYT policy, `02` feature mask & version, `03` clear CAN-box counters). **Not original** | `F4 01 00` / `F4 02` mask (4) + version / `F4 03 00` |

Bit 6 of `0A` selects suspend. Clear, it selects full power-off. Keys are reported as `34 k 1` (short), `34 k 2` (long), or `34 k 3` (double-click when enabled via `F1`). `0D` sets a clock in the original with no visible effect and is ignored.

## Restart

| Kept | Until |
|---|---|
| Settings, which are saved about 2 s after the last change | Overwritten. Survives power loss |
| Start and fault counts, failure streak | Power loss of the controller. The streak ends after 30 s of running |

Everything else starts new: power state, learning, queues, uptime, damaged and dropped counts. The host is power-cycled.

## Deliberate differences

| Original | Replacement | Reason |
|---|---|---|
| Keeps power-cycling a host that never answers with the ignition off | Switches fully off | Battery drain |
| Ignores a repeated state request | Answers it | A restarted host needs the state |
| Drives PA13 about 1.3 s later after a host power cycle | Earlier | Function unknown, no benefit in copying |
| Retries a silent host up to 3 s later each time | Same number of retries, sooner | Not worth copying |
| First infrared code after a start has no leading edge | Has one | The receiver would miss it |
| Settings in its own area | `0x0800E000`–`0x0800E7FF`, never touches the original's; imports original settings once from `0x0800F000` when blank | Going back keeps the original settings, and first boot preserves learned keys |
| No start-up image check | Verifies CRC-32 (`image_check`) on every boot and hands over to the bootloader if damaged | Catches truncated or corrupted flashes before driving outputs |
| No trial mode | New image must prove a working host link within 5 min (2 min on retry), logged in `0x0800E800`–`0x0800EFFF`, or it hands over to the bootloader | Prevents a silent or incompatible image from stranding the unit without SWD |
| No recovery from an image that keeps failing | Eight failures in a row start the bootloader | Recovery without a debug probe |

A frame that does not fit the transmit buffer is dropped whole and counted. Waits are finite. Fault, hang and unexpected interrupt all end in a reset within about 5 s, which power-cycles the host.

## Unknown

- The function of PA8, PA13, PB7, PB10 and PB13, and which lights the three PWM outputs drive.
- Real supply thresholds, load currents, sleep current and wake latency. The controller itself does not enter a deep sleep mode. It waits for interrupts.
- Clock accuracy, flash timing, brown-out behavior and electrical noise on a board.
- Whether other boards or original versions behave the same.
