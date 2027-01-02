# Head-unit controller for the N32G031

Behavior of the replacement application in [target/n32g031](../target/n32g031/README.md).

**Evidence.** Behavior was observed by running one private original image in a machine model and watching its pins, memory and serial output. The purpose of a line comes from FYT software on the Android side: the names its service gives the commands and reports, and the kernel driver and device tree that read the reverse line. Nothing has been measured on a board, and the model itself was written from the public device header. Voltages, loads and the wiring behind a pin [need a unit](#only-a-unit-can-tell). Where this page calls a pin a turn-signal or panel-supply pin, that is the vendor software's label, not a continuity measurement.

Related public **FYT 6315 (UIS7862)** material, used only as cross-platform context because FYT 6315 uses different hardware and MCU protocol: [Joying JY-TQ160N4G-1 MCU frame notes](https://github.com/open-fyt7862/joying-jy-tq160n4g-1/blob/main/mcu-and-can/frames-inbound.md#L63) (logs `0B 06` as `MCU Vavdd` and matches it with outbound `0B 05`) and [FYT vendor DSP findings](https://github.com/chrisuthe/fyt-vendor-dsp/blob/main/hudsp/docs/audio-platform-findings.md) (audio EQ/balance/volume offsets belong to the Android/DSP path). A separate community project for a **different platform**, Jancar/Autochips AC8257 (UJC201), not FYT 6315: [LibreHU-service TurnSignalFilter.kt](https://github.com/open-fyt7862/LibreHU-service/blob/main/core/src/main/kotlin/org/librehu/core/unit/TurnSignalFilter.kt#L4) and [ivi hardware notes](https://github.com/open-fyt7862/LibreHU-service/blob/main/docs/ivi-services/02-hardware.md#L58) read dedicated active-low turn-signal GPIOs (SoC GPIO 7/6) only when 360-camera is enabled and note most installs leave them unwired. None of these prove N32G031 board wiring.

## Lines

| Pin | Use | Idle or notes |
|---|---|---|
| PB12, PB2 | Ignition and reverse inputs | Active low. The ignition counts as on after 20 ms, and as off at the first one-second tick that is at least 0.5 s after the loss. Reverse: 5 ms |
| PB11 | Parking-light (illumination) input | Active low. Lights PC13 and the buttons, off 0.9 s after release. Reports `01 00 13 00` on and `01 00 12 00` off |
| PF6, PF7 | Left/right indicator inputs (vendor service label) | Active low, input-only with internal pull-up (LQFP48 pins 35/36). Scanned every 10 ms and debounced about 400 ms on and 1.1 s off; both-low is rechecked for ~30 ms as hazard. Emits `01 00 17 n` immediately on a debounced change and then about once per second: `00` none, `01` left (PF6), `03` right (PF7), `05` both (the service shows hazard lights). OpenFYT implements the same scan, debounce, hazard check and report timing. The vendor service consumes this report only when platform/camera conditions are active and uses it for turn-camera views, not audio. Separate from CAN data: CAN decoders can set the same camera state directly via IPC `1049[11]` (for example Raise GM61 uses CAN `2E 7D 01` -> `1049[11]`/`0x4F13`), and a harness may leave PF6/PF7 unwired; wiring is not measured on a board |
| PA1, PA3 | Supply and light level | Low below 64 of 255 for 0.5 s. Normal again from 70 for 1.2 s |
| PA0, PA2 | Panel key ladders | A few counts of noise are ignored |
| PA4 | Rotary knob level | Four levels |
| PA6, PA7, PB0, PB1 | Steering-key ladders | Scanned in three phases of 5 ms, giving six channels |
| PB14, PB3, PB15 | Host supply, host power, host power key | Host resumes on a low pulse of the key |
| PA8 | Reverse signal to the host, low in reverse | High while running. The host's kernel driver reads its reverse input as active low, which matches |
| PB6 | Sound enable | Held low until the host is up |
| PC13, PC14, PC15 | Illumination, camera power, fan | "Panel" below means PC13. The service calls it the small-light ("lamplet") output. `0C 0D` is its setting "camera always powered" |
| PF0, PF1 | LCD panel supply AVDD, 4 steps | Set only by `0B 05` (vendor service/factory-menu label; not board-measured). **Not an audio gain**: per-source volume balancing and EQ are in the Android/DSP path, not MCU GPIO, as earlier versions of this document wrongly assumed |
| PB4 | LCD panel supply VCOM, PWM on TIM3 channel 1 | Set only by `0B 03` (vendor service/factory-menu label; not board-measured). **Not the brightness**; backlight brightness is handled on the SoC side. Percent of 320 counts, never below 2 |
| PB5, PA15, TIM8 channel 2 | Three lights that cross-fade | Until the host takes over |
| PA11, PA12 | Infrared output, buzzer | NEC without carrier. 2 kHz for 60 ms |
| PA9, PA10 | Host serial, 115200 8N1 | PA10 also detects activity during suspend |
| PA13 | Audio mute, high is silent. Shared with the debug port | Stays a debug pin for the first 10 s |
| PB7, PB13 | Antenna supply, amplifier enable | Active high. Follow saved settings |
| PB10 | Handbrake input | High is on, 50 ms. Pulled up, so an open line reads as on |
| USART2 | Vehicle adapter | Stock `67 a b c` accepts and echoes any 24-bit field 0..0xFFFFFF and keeps it in RAM only. OpenFYT substitutes 38400 when the hardware value is zero and supports reliable `F5` configuration only from 1200..921600; auto-baud is separate |

## Pin-role evidence chain

Checked on 2026-12-31 against the stock `Stm32ud.bin` (2026.07.21, application linked at `0x08002000`), the vendor `com.syu.ms` decompile, the N32G031 datasheet/SDK, and the earlier stock-vs-OpenFYT machine comparison:

| Pin(s) | Stock firmware evidence | Vendor software evidence | Board-level status |
|---|---|---|---|
| PF0, PF1 | `0B 05` handler `0x080055CC` stores `0..3` and calls `0x08006DC4`, which sets/clears **GPIOF** base `0x40011C00` bit masks `0x1` and `0x2` through helper `0x0800425A` (`PBSC` +0x18 sets, `PBC` +0x28 clears). Boot restores the saved byte from `0x20000C71`. | `C_VAVDD=79` reaches `u0.i` case 79, which calls `u0.d.f()` -> `0B 05`; the `0B 06` reply is logged as `MCU Vavdd` and stored for `U_AVDD=116`. The factory setting key is `vcom_avdd`. | Register path and vendor label verified; the physical rail is not measured. |
| PB4 | `0B 03` (`0..100`) stores the value at `0x20000C70`; `0x08006CFE` writes TIM3 (`0x40000400`) CCR1 (`+0x34`) with duty `p1*256/101`, minimum 2. Stock pin init configures PB4/PB5 as AF2; the N32G031 datasheet lists **TIM3_CH1 on PB4** (TIM3_CH2 on PB5). | `C_VCOM_VOTAGE=73` reaches `u0.i` case 73, which calls `u0.d.g()` -> `0B 03`; `U_VCOM_VATAGE=109` carries the VCOM value. The factory setting key is `vcom_avdd`. | Register/TIM3 path and datasheet pin function verified; the physical VCOM net is not measured. |
| PF6, PF7 | Function `0x08003F2C` reads GPIOF input register `PID` (`+0x10`) masks `0x40` (PF6) and `0x80` (PF7). PF6 active gives event `0x17` value `1`, PF7 active gives `3`, both give `5`, none gives `0`, sent through `0x080047FA(0, 0x17, value)`. | `z/i.java` handles MCU subcommand `0x17`: `1` -> `g4(4096, ...)`, `3` -> `g4(8192, ...)`, `5` -> update 139; `l0/c0.N1` names 4096 left and 8192 right. It feeds the turn-camera options when the platform/camera path is active. | Pin reads and event values verified; whether the harness wires PF6/PF7 or delivers turn signals only over CAN is board/vehicle-specific. |
| Address correction | Earlier vendor audit prose labels `0x40011C00` as GPIOD. On N32G031 only GPIOA/B/C/F exist; SDK `GPIOF_BASE = APB2PERIPH_BASE + 0x1C00 = 0x40011C00`, and the 48-pin part carries PF0/PF1/PF6/PF7. The stock `0B 05` handler therefore writes PF0/PF1, not PD pins. | | |
| PF6/PF7 configuration | Stock main pin init `0x080042FC` configures masks `0x40`/`0x80` as input with pull-up (`GPIOF` registers `PMODE=0x00000005`, `PUPD=0x00005000`); the sleep helper `0x080046B8` clears them to floating. OpenFYT `board.c` uses the same input mode and `PUPD=0x5000`. The vendor `GPIO-PIN-STATE.md` omitted PF6/PF7 because its decoder skips mode-0 pins. Datasheet: LQFP48 pins 35/36, input absolute maximum VDD+0.3 V (not 5 V tolerant in the current datasheet), alternate functions only I2C2_SCL/SDA, no audio/PWM/CAN function. | | |

## Power

1. Supply on, 1 s later host power, 0.8 s later running.
2. A host that never reports within 7.1 s is power-cycled, at most 10 times while ignition is on (including while a new image's trial link is not yet proven). With ignition off, a silent host is switched fully off instead (see [deliberate differences](#deliberate-differences)).
3. Ignition off for 30 s: ask the host to suspend, then two confirmations, then sleep. After 2 minutes the supply goes off too.
4. Ignition on: power key pulse and back to running.
5. `06 20 n` arms a heartbeat. If the host does not repeat it within n seconds it is power-cycled. `FF` leaves the timer alone. Ignition off disarms it.
6. `7F hi lo` with the ignition on sets the delay of step 3 in minutes, for the next ignition-off only; stock stores it as 16-bit minutes and multiplies into a 16-bit second counter, so values above 1092 minutes wrap. Received with the ignition already off and `hi` zero, it means suspend in about 1.5 s without changing the stored delay (the shutdown sequence repeats `01 00 00 00`). Received with the ignition already off and `hi` nonzero, it still stores the value for the next ignition-off.
7. Low supply turns off panel and sound and holds back flash writes.
8. The panel line goes off 1.1 s after ignition loss is recognized, even if the ignition returns in between.
9. Asleep, OpenFYT runs from the internal 8 MHz clock with the PLL and UARTs off. It halts between ticks, waking the ADC briefly for PA3 and any configured PA1 checks. Sleep current is unmeasured.
10. During suspend with PB14 high, 48 consecutive PA3 samples below 114 at 100 ms intervals arm PA10. Seven falling edges request a wake without ACC. A failed PA3 conversion disables this path for that sleep. The eleventh host wake request while parked cuts PB14. Ignition return resets the count. Stock's extra sleep-loop counters are also implemented: a 2501-tick (about 25 s) low-PA3 majority counter requests a host wake, and 4320 parked minutes (72 h) end the scheduled sleep early.
11. After a PA10 wake, PC14 rises and the host link accepts `01 AA 60` and settings. OpenFYT ignores `01 00 00`, `01 00 1C`, `01 00 97` and `01 00 C7` until about 1.25 s after ignition returns, and starts that wait again if the supply is low. [Stock does the same in two stages](../docs/comparison.md#sleep-checks-against-20260721).

### Sound and amplifier timing

Observed on the original in the emulator, and followed here unless [listed below](#deliberate-differences).

1. The original restores a saved request after 6 to 7 s. A fresh explicit ON command late in that interval can start it earlier. After an ignition return the original restores it by itself, again 6 to 7 s after the state request.
2. Ignition off and low supply mute the sound, then turn the amplifier off 0.1 s later. Soft off and a host restart turn both off together. Mutes do not affect the amplifier. PA13 mutes separately, see [below](#sound-antenna-amplifier-and-handbrake).
3. Ignition off, low supply and soft off end a mute by the user, with `01 00 00 03`.
4. `01 AA 60` and `56` end the mute of `71`. Only `56` also ends one by the user.
5. After an ignition return the sound comes back 0.9 s after the panel once the host has reported in. If the ignition was away for less than 1.1 s it does not wait for the host. Otherwise it returns after 7.1 s.
6. The antenna supply stays on for 3.1 s after ignition off or low supply, then returns with the panel.
7. The buzzer works while muted. With `01 00 53` there is neither a beep nor a reply.
8. `01 A1 02 5A` follows 0.1 s after the source leaves `10`, except to source `07` (`01 00 17` or `1E`).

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

Only the ignition wakes it. Reverse, supply changes and serial traffic do not. Ignition pulses under 20 ms on or 500 ms off are ignored. A loss of 0.5 to 1 s may be, depending on the one-second tick.

## Host link

`88 55`, length (2, high first), payload, XOR of length and payload. The first payload byte is the command.

| Host sends | Meaning | Reply |
|---|---|---|
| `01 AA 60` | Host is up | `01 00 89 60` |
| `01 AA 5F`, `61`, `62` | Suspend agreed, confirmed, finished | Agreement or ignition return while awaiting agreement sends `01 FC CF 01` then `01 00 89 54`. Request timeout sends `01 FC CF 00` |
| `01 AA 5D`, `70` | Power-cycle the host | |
| `01 AA 63` | Clears the host-ready gate (`0x20000C7E`) and handshake state | No immediate reply. Gated `01 00`, steering, IR and similar commands are ignored until `01 00 00` reopens the gate |
| `01 AA 90` | Clears the ready gate, resets chunk-A/B settings to defaults and drives PA13 high with a 25 s (`0xFA` × 100 ms) timer | No immediate reply. Follow with `01 00 00` while running and re-read the full state before gated commands; the reset is persisted by the normal save path |
| `01 00 00` | Send full state | All settings and inputs |
| `01 00 01` | Soft off | |
| `01 AA 56` | Host is up, and ends a mute by the user | `01 00 89 56` |
| `01 AA 71` | Mute for 2.9 s | |
| `01 00 05`, `06`, `52` | Black screen on or off, black screen off, beep. The service's name for `05`. The MCU mutes PB6 with it | `01 00 00 02` on, `03` off, `01 00 31 00` beep |
| `01 00 53`, `54` | Key beep off, on | `01 00 30 n` |
| `01 00 56`, `57`, `62`, `63` | Amplifier off, on, antenna off, on | `01 00 56 n`, `01 00 62 n` |
| `01 00 10`–`2C` | Audio source | `01 00 04 n`, only when it changes. While the source is DVD (`00`), eleven `01 A1 50 05` notices: the first after about 1.3 s, then one per second |
| `01 09 n` | Send infrared code n | |
| `01 00 76`, `77` | Send a fixed infrared code | `01 00 79 00`, `01` |
| `E6 x x y y` | Send a screen position (x to 800, y to 480, one above 100) as infrared. Not during soft off | |
| `01 01 11` | Same as audio source `01 00 10`, DVD | |
| `01 01 20` | | `01 A1 02 5B` |
| `01 02 A0`–`A4` | | `01 02 A0 n`, n = 0, 0, 2, 3, 4 |
| `01 0A 40` | | `01 00 11 2B` |
| `01 10 50`, `51` | Steering option off, on. Saved. A learned key turns it off | `01 10 50 n` and the key list |
| `01 10 01`, `00`, `02` | Learn steering keys, stop, clear | Levels every 100 ms |
| `35 k` | Store the held key as k (0 to 17) | `36 k level` |
| `32 k m ...` | Key mode: 0 press, 1 repeat, 2 to 6 long press. Key 0 is forced to mode 2 whatever byte is sent; keys 1 to 17 accept any mode byte 0 to 255 (names exist only for 0–6). Multiple pairs are accepted in one frame; on stock an odd trailing key reads the following RX byte as its mode | `33 k m` immediately for each valid key 0 to 17. The bulk `33` list reports only modes below 7 |
| `C1`, `C2`, `C5`, `C6` | Panel key learning, key id, read and write table | `C3`, `C5` |
| `0B 03 n`, `0B 05 n` | LCD panel VCOM 0 to 100, AVDD 0 to 3. The two sliders of the vendor's factory menu. A wrong value can spoil the picture | `0B 04 n`, `0B 06 n` |
| `7E 00 hi lo` | Shutdown delay in seconds, big-endian. An ignition loss counts at the first one-second tick after this time. PB6 and PC13 stay on and ignition on is reported meanwhile. PA13 mutes for the last 4 s, so at once with a delay of 4 s or less, and returns 3.9 s after the line does. Low-supply protection stays active | `7E 02 hi lo` |
| `0C 00 01` | Ignore the physical reverse input | Echo |
| `0C 0B 01` | Start-stop: `01 00 00 31` is reported until PC13 is dark, 1.1 s after the ignition loss counts, then `01 00 00 32`. Nothing else changes | Echo |
| `0C 0D 00` | PC14 goes low on the third one-second tick after camera exit (about 2–3 s). `0C 0D 01`, the default, keeps it on while running | Echo |
| `0C 0F 01`, or `01 00 DC` (`DB` clears it) | PB11, `97`, reverse, the camera and soft off no longer switch PC13. It is on after power-up and wake, `C7` and `C6` switch it, and losing the ignition or supply still turns it off | Echo |
| `06 23`–`26` | Start hour, start minute, end hour, end minute for `97`. Default 19:00 through 06:59 | Echo |
| `0A`, `61`, `B6` | Stored for the host and echoed. `0A` bit 3 is a sound option, bit 6 selects suspend, see below. `61 a b` is the CAN protocol and its trim level. `B6` is the ambient light. Only bit 6 changes what the MCU does | Echo |
| `67 a b c`, `E9 …` | Stock-compatible 24-bit adapter baud field, always echoed and RAM only. Zero selects OpenFYT's 38400 hardware fallback; other values outside 1200..921600 can disrupt the adapter link until reset. `E9` is data to the adapter | `67 a b c` echo, received data as `E9` |
| `7C n`, `7F hi lo` | Fan, suspend delay, see Power | |
| `EB 00 01` | Hand over to the resident bootloader | |
| `F0` | Health report. **Not an original command** | `F0 01` cause, storage, power, starts (2), faults (2), free stack (2), uptime (4), dropped (2), damaged (2), trial (4) |
| `F1` | OpenFYT policy and control, see [the protocol](../docs/protocol.md). **Not original** | Echo, new state, or `F1 FF sub offset` when refused |
| `F2` | Live ADC, GPIO, panel supply, SoC temp, UART2 and audio snapshot. **Not original** | `F2 01` + 68 bytes |
| `F3` | Crash (`PC`, `LR`) and 24-entry event black-box log. **Not original** | `F3 01` + `PC` (4), `LR` (4), `bus_err` (2), count, events |
| `F4` | Maintenance `01`–`0C`, see [the protocol](../docs/protocol.md). **Not original** | `F4` + sub-command + result |

Bit 6 of `0A` selects suspend. Clear, it selects full power-off. Keys are reported as `34 k 1` (short), `34 k 2` (long), or `34 k 3` (double-click when enabled via `F1`). `0D` (year, month, day, hour, minute, second) sets a clock. Stock accepts any six bytes with no field validation (short frames reuse RX-buffer bytes) and normalizes fields only through its rollover tick; it sends `0D` once after a host power-cycle, just before `01 00 96 n`, and the date does not advance at midnight. OpenFYT accepts the same unvalidated six bytes, counts the time of day from it in every power state and uses it for the night settings and for the time window of `97`.

OpenFYT also implements the stock internal state and flag commands that have no immediate host reply: `01 00 5A`/`5B` update the stock flag bytes, `01 37 n` stores the stock `B86` value, the `01 56 AA`/`55`/`11`/`12` handshake state advances the ready handshake, `AA 5A`/`5B`/`5C` steps its state, non-telemetry `AA 55` resets the telemetry handshake counters, `AA 72` drives a 4 s PA13 pulse, `AA 91`/`92` update stock flags and the 1 s PA13 timer when ready, `0B 00`/`01`/`02` update the stock audio/amplifier flags, and `30` acts only when its argument changes. `74` and `E4` implement the stock player/timer state handlers (including the PA13 timer arm paths); their downstream host-visible effects beyond that state remain unverified.

## Sound, antenna, amplifier and handbrake

| Host sends | Meaning | Reply |
|---|---|---|
| `01 00 A0` | Lift the audio mute (PA13) | `01 00 00 05` |
| `01 00 A1` | Stay silent after the next interruption | `01 00 00 04` |
| `01 00 A2` | Silent now | `01 00 00 04` |
| `01 00 62`, `63` | Antenna off, on. Saved | `01 00 62 n` |
| `01 00 56`, `57` | Amplifier off, on. Saved | `01 00 56 n` |
| `01 00 42`, `43` | Handbrake reporting off, on. Saved | `01 00 24 n` |

- The mute line goes high at once when the ignition or supply drops, on soft off and when the host's power is cut. It goes low 3 s after the host asks for the full state, unless the host wants silence. A dip too short to count heals after 3.9 s. One under 5 ms is ignored (original: under 4 ms).
- A supply that counted as low, even briefly, stays low for at least 1.1 s and then needs 1.2 s to recover.
- `01 AA 71` silences both mute lines at once. They lift by themselves, PB6 after 2.9 s, on `01 AA 60` or on a state request, PA13 after 5 s.
- The default saved amplifier delay is 6.5 s from the first full-state query on cold start. On L7870 after retained suspend, PB13 rises on the seventh one-second report tick after that query. Under stock timing a new `57` at or after 4.5 s can start it immediately. With an explicit start or warm delay, even a configured 6.5 s, the entire delay applies. Repeated state queries do not restart the wait. It goes off about 0.1 s after the ignition is lost, and at once on soft off or before a power cycle. A command that arrives while power is going is saved but does not start it.
- Optional `--dsp-gate` firmware adds a volatile MainServer interlock: PB6 stays muted and PB13 stays low until a matching `F1 7D` release heartbeat exists. Status-only polls do not renew the heartbeat; a source change has a 1.5 s route grace. F2 `mute_more` bits 4..5 expose the gate state and F4 02 bit 24 advertises the build. See [the protocol](../docs/protocol.md#f1-7d-optional-mainserver-dsp-readiness-gate).
- The board writes mute assertions before PB13 and mute releases after PB13: PB6 low and PA13 high precede amplifier changes; PB6 high and PA13 low follow them. A supply/ADC fault uses the configured mute lead and keeps PB6 muted until the host re-arms the session.
- The antenna comes on once the host has asked for the full state, returns with the panel and goes off 3 s after the ignition or supply is lost.
- `01 00 06 n` reports the handbrake: 1 on, 0 off. The host allows video on 1. With reporting off it is always 1.
- **An unconnected handbrake line reads as on, as in the original.** The input cannot tell the two apart. Until the line has been steady for 50 ms after a start it counts as off.
- For the first 10 s PA13 is a debug pin with only a weak pull-up, in the original too. If high is silent, sound stays off in that time. At 10 s it goes high. A state request made in the last 7 s, or the next `A0`, `30`, `76`, `01 AA 71`, dip or end of a wait lifts it. A board without its own pull could let start-up noise through. Not measured.
- The three settings are ignored until the host has asked for the full state. All are off by default. An import takes them over from the original.

Observed with the original 2026.07.21 build. The names are those of the vendor's service for the same commands.

| Pin | Observed in the machine model | Name in the vendor's service | Measured on a board |
|---|---|---|---|
| PA13 | Level follows `A0`, `A2`, ignition and supply | Sound mute off and on. High is silent, since `A2` is on | No |
| PB7 | Level follows `62`, `63` and the saved setting | Radio antenna | No |
| PB13 | Level follows `56`, `57` and the saved setting | Amplifier | No |
| PB10 | Input level changes `01 00 06` | Handbrake, 1 for on. The service sets the same value to 1 when the car stands still | No |

- `01 00 05` (black screen) toggles the mute on PB6 and `01 00 06` lifts it. A sign of life from the host (`01 AA 60`) does not lift it. Neither command moves PA13.
- A mute by the user is lifted for reverse, reported with `01 00 00 03`, and returns after it with `02`. In reverse `05` and `06` only drop a mute that would return. With OpenFYT's mute in reverse switched on, the mute stays.
- A beep (`01 00 52`) within 0.1 s of the last one is ignored without an answer. Unlike the original, `53` also stops a beep that is sounding.
- `76 n` drives PA13 high and holds it for `max(existing, n)` 100 ms ticks; `76 0` still asserts it for one tick when no timer is running. Neither ends a silence set with `A2`. `30` acts only when its argument changes and does not release a `76` hold in the stock-compatible path.

### Sound source

Source codes are hexadecimal. The names are those in the vendor service's own table. "Not sent" marks codes the MCU accepts and that service has no source for.

| Command after `01 00` | Report after `01 00 04` | Source |
|---|---|---|
| `10` | `00` | DVD. Also the state after a start |
| `11` | `02` | TV |
| `12` | `01` | Radio |
| `14` | `04` | Not sent |
| `15` | `05` | AUX |
| `17` | `07` | Bluetooth phone |
| `1E` | `07` | Not sent |
| `18` | `08` | iPod |
| `19` | `09` | Bluetooth music |
| `1F` | `09` | Not sent |
| `1A` | `15` | Audio player |
| `1B` | `0E` | None |
| `23`, `24`, `25` | `20`, `21`, `22` | The car's own radio, phone and USB |
| `26` | `23` | Not sent |
| `28` | `41` | Video player |
| `29` | `42` | Other player apps |
| `2A` | `43` | Mobile phone (3G) |
| `2B` | `44` | Special |
| `2C` | `45` | Source 17 of the service, without a name there |

`1C` is standby (`C_STANDBY`) and toggles. It is not a phone call: that is source `17`. `27` (DVR) and the other gaps in this range have no source mapping in the controller.

`01 00 10` to `2C` choose the source, answered with `01 00 04 n` only when it changes. `1C` starts standby (`01 00 00 10`) or ends it (`01 00 00 11`, then `01 00 10 n` for the source to resume). Choosing a source also ends it. Choosing DVD (`10`) silences PA13 for 1.9 s, and until 0.9 s after a change that comes in that time. Leaving it for any source but `07` (`01 00 17` or `1E`) sends `01 A1 02 5A` 0.1 s later. In standby `18` and `1B` are ignored. In reverse every source, standby and the soft off (`01 00 01`) are ignored.

## Panel and camera on request

| Host sends | Meaning | Reply |
|---|---|---|
| `01 00 97`, `96` | PC13 by time of day, on and off | `01 00 96 n`, then `01 00 13 00` lit or `01 00 12 00` dark |
| `01 00 C7`, `C6` | Panel on, off for now | `01 00 13 00`, `01 00 12 00` |
| `01 00 C5`, `C4` | Camera on, off | `01 00 23 03`, `01 00 23 02` |

- Unless `0C 0F 01` is set, camera changes reapply and report the lighting request from PB11 or the schedule.
- With `97`, PC13 follows the window and ignores PB11. The clock starts at 00:00 until the host sends `0D`. Stock stores the mode in settings key 0 bit 5, so it survives soft off, host power cycles, sleep and MCU resets and is restored as `01 00 96 n` in the full state. Only `96` or a settings reset ends it.
- Without `97` the panel goes dark 1 s after a soft off or power-cycle request, together with the shutdown.
- With the ignition or supply lost, a panel the host lit goes dark 1.1 s after the loss counts and returns with the power.
- The source and standby are kept over ignition off, suspend, soft off and a host power cycle. Standby is reported as held (`01 00 00 11`) when the panel goes dark and resumed (`01 00 00 10`) when it returns. In the state report `01 00 00 10` then stands in for `01 00 04 n`.
- With the DVD source, `01 A1 02 5A` follows 0.1 s after the panel goes dark, the notice `01 A1 50 05` restarts 1.3 s after the state report, and soft off and a host power cycle take 2 s longer.
- The first state report after the host was without power includes the clock, `0D` and six bytes, just before `01 00 96 n`. The date does not advance at midnight.
- 2.5 s after reverse ends the source is reported again (`01 00 04 n`), or `01 00 00 10` in standby. A reverse shorter than 2.5 s is followed by the same report, 2.5 s after its last change. `01 00 23 03` repeats every 0.1 s while reverse lasts. After release, the next ten 100 ms scans send `01 00 23 02` unless the camera activates again.
- A short press on a steering key is reported 40 ms after it is recognized.
- A CAN rule with target `7` (`night_panel`, `F5 06`) follows a level: a matching frame drives `PC13` dark, a non-matching frame of that type restores it. Repeated ON frames do not toggle the panel. The host's `01 00 C7` (panel on) or `01 00 06` (black-screen off) wakes it and leaves the latch set, so it stays lit until an OFF frame and the next ON edge. The reverse camera takes the panel while active. The MCU has no touch input and transmits nothing for this rule; the Android host must send `C7` or `06` on a touch wake. Clear happens on ignition loss, bus reset or `F5 07`.

Observed in the machine model with the original 2026.07.21 build. Not measured on a board.

## Restart

| Kept | Until |
|---|---|
| Stock settings: saved 4–5 s after the last change while the host is ready, immediately while the host is uninitialized or updating (`0x080036A4`–`0x080036EA`, `0x0800372A`–`0x08003750`). OpenFYT's own log uses a 4 s ready-host debounce, bounded urgent hand-over/power-down flushes and backoff after flash failures, all behind the supply/PVD gates | Overwritten. Survives power loss |
| Start and fault counts, failure streak | Power loss of the controller. The streak ends after 30 s of running |

Everything else starts new: power state, learning, queues, uptime, damaged and dropped counts. The host is power-cycled.

## Deliberate differences

| Original | Replacement | Reason |
|---|---|---|
| Keeps power-cycling a host that never answers with the ignition off | Switches fully off | Battery drain |
| A short `C6` write stores whatever follows the frame in memory | Missing bytes read as zero | The leftover is not defined |
| Source `0x11` routes 23 TV/tuner keys through a dedicated `0xEA01` PA11 infrared encoder | Included in the migration-safe default | Numeric keys wait 200 ms |
| Amplifier on 6 to 7 s after the state request | 6.5 s on cold start, 6–7 s after retained wake | The report clock determines the retained-wake delay |
| Just after a start, a short ignition loss keeps the sound off for up to 7.1 s | Sound returns with the panel, as it does later on | No benefit in copying |
| First infrared code after a start has no leading edge | Has one | The receiver would miss it |
| Settings in its own area | `0x08002000`–`0x0800E7FF` application (50 KiB), settings log 2 pages at `0x0800E800`–`0x0800EBFF`, trial log 2 pages at `0x0800EC00`–`0x0800EFFF`; never touches the original's `0x0800F000`–`0x0800FFFF`; imports original settings once from `0x0800F000` when blank | Going back keeps the original settings. A new install preserves learned keys by import. An upgrade from the earlier 4+4 layout recovers the one old page that survives the update, which may lag the newest settings by one to three saves |
| No start-up image check | Verifies CRC-32 (`image_check`) on every boot and hands over to the bootloader if damaged | Catches truncated or corrupted flashes before driving outputs |
| No trial mode | New image must prove a working host link within 5 min on first start; each retry after a hand-over gets 2 min (8 × 15 s slices), logged in the 2 trial pages at `0x0800EC00`–`0x0800EFFF`, or it hands over to the bootloader | Prevents a silent or incompatible image from stranding the unit without SWD |
| No recovery from an image that keeps failing | Eight failures in a row start the bootloader | Recovery without a debug probe |

A frame that does not fit the transmit buffer is dropped whole and counted. Stock already starts and feeds the IWDG; OpenFYT adds bounded waits and recovery, so fault, hang and unexpected interrupt all end in a reset within about 5 s, which power-cycles the host.

## Only a unit can tell

These are properties of the board or of the silicon. No firmware, driver or app contains them, so they stay open until someone measures.

- **Wiring:** that PA8 reaches the host's reverse input, how PA13, PB6, PB7, PB10 and PB13 are connected and whether switching them is audible, which lamps PC13 and the three PWM outputs feed. Follow each line with a continuity meter, then a scope while the command is sent.
- **Supply:** the voltage behind an ADC reading (two bench voltages and `F6 0A` settle it), load currents, sleep current and wake latency. The controller itself does not enter a deep sleep mode. It waits for interrupts.
- **Silicon:** clock accuracy, flash timing, brown-out behavior and electrical noise.
- **Other boards and original versions:** only the builds [compared](../docs/comparison.md#older-stock-builds) are known.
