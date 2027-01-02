# OpenFYT extended host protocol reference

This specification defines the OpenFYT host-link extensions (`0xF0` through `0xF6`). All extensions use standard FYT serial framing and occupy opcodes unused by stock FYT Android services, so stock services ignore them safely.

Frames with opcodes `0xF0`–`0xF6` and `0xEB` are excluded from trial-mode link proof (`heard_in()`), so diagnostic tools cannot falsely confirm an image that Android cannot talk to.

## Native FYT UART

The exported `com.syu.ms` 25.1125 (2125112510) binds `app.ToolkitService`. Toolkit module 8 (`a.j` → `a1.c`) accepts command 503 as an unsigned integer array. The service (`y.k.t`) adds the normal 88 55 header, payload length and XOR. The app never opens a competing tty. The receive dispatcher (`y.i.f`) forwards opcode 1F to callback 503. It includes the XOR and one trailing buffer byte. The companion validates the XOR and ignores that last byte. Other service builds may differ.

- Request payload `F7 4F 46 01 <OpenFYT payload>`. Only F0–F6 are accepted, excluding bench confirmation F4 04. Total payload limit is 300 bytes.
- Reply payload `1F 4F 46 01 <OpenFYT payload>`. The envelope applies to replies for that request and to CAN tap frames enabled through this route. Ordinary USB requests and unsolicited stock events keep their original format.
- The companion registers callback 503 before sending `F7 4F 46 01 F2`. Only a valid F2 diagnostic response enables normal commands. A failed probe leaves Main callbacks and Route B independent. Bench heartbeat and bootloader entry stay outside this channel.

This path was checked against the exported service code and emulated firmware. Physical head-unit verification remains pending.

## Wire framing

Host link parameters: `115200 8N1` on `USART1` (`PA9` MCU TX, `PA10` MCU RX).

```text
+------+------+--------+--------+---------+-------+
| 0x88 | 0x55 | LEN_HI | LEN_LO | PAYLOAD |  XOR  |
+------+------+--------+--------+---------+-------+
   1B     1B       1B       1B     1..300B    1B
```

- `LEN`: 16-bit big-endian byte count of `PAYLOAD` (`1 <= LEN <= 300`).
- `PAYLOAD[0]`: opcode byte.
- `XOR`: bitwise XOR of `LEN_HI`, `LEN_LO`, and every byte of `PAYLOAD`.

## Opcode summary

| Opcode | Direction | Purpose |
|---|---|---|
| `0xF0` | Host -> MCU -> Host | Health, uptime, stack headroom, storage state, and trial status |
| `0xF1` | Host -> MCU -> Host | Policy read (`00`), one byte (`01`), all bytes (`04`), SoC temperature (`02`), RGB (`03`), user mute (`05`), host vehicle state (`06`) |
| `0xF2` | Host -> MCU -> Host | Live 10-channel ADC, GPIO, panel supply, SoC temp, and UART2 error snapshot |
| `0xF3` | Host -> MCU -> Host | Fault `PC`/`LR`, UART2 errors, and 24-entry event black-box log |
| `0xF4` | Host -> MCU -> Host | Maintenance: policy reset (`01`), features (`02`), clear CAN counts (`03`), confirm image (`04`), status (`05`), macros (`06`/`07`), raw settings (`08`), audio trace (`09`), audio counters (`0A`), audio options (`0B`/`0C`) |
| `0xF5` | Host -> MCU -> Host | CAN-bus extension: status (`00`), live tap (`01`), bench inject (`02`), config read/write (`03`/`04`), filter/rule CRUD (`05`/`06`), reset (`07`), auto-baud (`08`), loopback self-test (`09`) |
| `0xF6` | Host -> MCU -> Host | Intelligent Power Management: capabilities (`00`), policy (`01`–`03`, `0B`), live status (`04`), voltage diagnostics (`05`), statistics (`06`), history (`07`), profiles (`08`), calibration (`09`–`0A`), active timers (`0C`) |

---

## `0xF0`: Health and trial report

**Request:** `F0`

For GM61/158, direct serial hosts can opt into volatile telemetry on the existing `01 AA 55` heartbeat. Both requests return a health report immediately. Heartbeats count from 1 while the MCU is running with protocol 0/61 and option 158.

| Request | Health F0 | Diagnostics F2 and CAN status F5 00 |
|---|---|---|
| `F0 3D 9E` | Every heartbeat | 1, 5, 9 and every fourth thereafter |
| `F0 3D 9E 02` | 1, 3, 5 and every second thereafter | 1, 5, 9 and every fourth thereafter |

A plain F0, reset, or a heartbeat outside the required power/profile combination clears the subscription. Other hosts retain the silent heartbeat by default.

MainServer requests the second mode by default. Received health reports defer probes for 2.5 seconds and both diagnostics and CAN status must be fresh to defer their polls. The 6.5-second health timeout and CAN profile expiry remain in force. The returned telemetry is an OpenFYT extension.

### Optional GM61 stock wire mode

A system build with `GM61_STOCK_WIRE=1` requests `F0 3D 9E 03` after activation. OpenFYT-MCU acknowledges with the same four-byte payload and the standard health response only when ready in RUN, trial-confirmed, on family 61 option 158 with a valid baud and no baud mismatch or lost CAN link. Existing telemetry modes remain available.

In mode 03 each `01 AA 55` heartbeat arms one actual `01 00 17 <indicator>` event at the next native one-second tick, immediately before the ACC status. Multiple heartbeats during one tick coalesce. Mode 00 retains the older immediate response for existing clients. Neither mode emits additional periodic telemetry during normal operation. The MCU checks readiness and the original CAN acknowledgment setting at each heartbeat and on its one-second tick. A failed check or a heartbeat age over 1800 ms at that tick ends the mode and emits `F0 3D 9E 01`, health, diagnostics and CAN status.

Native PF6/PF7 indicator reports are separate from this heartbeat subscription: the MCU scans the pins every 10 ms, debounces about 400 ms on and 1.1 s off, checks both-low for about 30 ms as hazard, emits `01 00 17 n` immediately on a debounced change and then about once per second on its own tick. Mode 03 adds only the single heartbeat-armed event at the next native tick; a heartbeat does not replace the debounced change reports or the once-per-second report.

The opted-in host accepts a mode 03 acknowledgment within 500 ms. A valid indicator within 1350 ms of the first unanswered keepalive renews an existing profile only. Sending another heartbeat cannot extend that deadline. A missed reply clears the profile and restarts probing. Without agreement the host continues explicit checks. This mode sacrifices continuous diagnostics and has no per-reply sequence number. It does not provide strict equivalence at startup, during faults, or across independently scheduled inputs.

**Response (23 bytes):**

| Offset | Size | Field | Description |
|---|---|---|---|
| `0` | 1 | `0xF0` | Opcode |
| `1` | 1 | `0x01` | Report format version |
| `2` | 1 | `reset_cause` | `1` power, `2` watchdog, `3` software, `4` unknown |
| `3` | 1 | `storage` | `0` empty, `1` ok, `2` failed, `3` foreign version kept, `4` imported from stock, `5` set by the image (`build.py --settings`). `4` and `5` are reported until the next start |
| `4` | 1 | `power` | Current `Power` enum state (`0` off .. `10` wake) |
| `5..6` | 2 | `boots` | Big-endian boot count since power loss |
| `7..8` | 2 | `faults` | Big-endian fault count since power loss |
| `9..10` | 2 | `stack_free` | Big-endian unused stack bytes (watermark `0x5AFE5AFE`) |
| `11..14` | 4 | `uptime` | Big-endian uptime in seconds |
| `15..16` | 2 | `dropped` | Big-endian frames dropped due to full TX queue |
| `17..18` | 2 | `bad_frames` | Big-endian framing or checksum errors received |
| `19` | 1 | `trial_state` | Bits `0..6`: `0` new, `1` confirmed, `2` retry; bit `7` (`0x80`): not stored in flash |
| `20` | 1 | `trial_spent` | Trial slices elapsed |
| `21` | 1 | `trial_limit` | Total trial slices allowed (`20` initial, `8` retry) |
| `22` | 1 | `trial_fallbacks` | Number of trial hand-overs recorded for this image |

---

## `0xF1`: Policy, thermal fan, and RGB control

### `F1 00`: Read full policy

**Request:** `F1 00`

**Response (26 bytes):** `F1 00` followed by the 24-byte `Policy` struct below.

### `F1 01`: Set one policy byte

**Request:** `F1 01 <offset> <value>` (`offset` in `0..23`)

**Response (4 bytes):** `F1 01 <offset> <value>` if valid. A rejected write changes nothing and answers `F1 FF <sub> <offset>`; every other refused or malformed `F1` request answers `F1 FF <sub> FF`.

With the host ready, a valid change requests a save on the fifth one-second tick after the last edit (4–5 seconds). Power-down and hand-over paths can flush sooner if the supply is stable. A failed save is retried with bounded backoff rather than repeatedly erasing flash. A permanent foreign-format or no-target result remains a visible storage error until a genuine new edit or compatible page changes the condition. Writing a value that is already stored does not cause a save. This preserves the stock 4–5 second ready-host cadence while bounding wear and control-loop stalls.

### `F1 04`: Write the whole policy

**Request:** `F1 04` + 24 policy bytes. **Response:** `F1 04 00`, or `F1 FF 04 FF` with nothing changed. All fields are checked together, so coupled thresholds need no particular order.

### `F1 05`: Set or clear the user mute

**Request:** `F1 05 <0|1>`. **Response:** `F1 05 <0|1>`. Unlike `01 00 05`, which toggles, repeating it changes nothing.

### `F1 06`: Report host vehicle state bridge

**Request:** `F1 06 <flags> <speed_kmh> <illum_pct>` (`flags` bitmask: bit `0` night/illumination, bit `1` reverse, bit `2` handbrake, bit `3` driver door open, bit `4` vehicle moving; bit `5` reserved for CAN ACC).

**Response (5 bytes):** `F1 06 <flags> <speed_kmh> <illum_pct>`.

Values reported via `F1 06` expire after 5 s without refresh:
- Bit `0` (`VEH_NIGHT`): OR with physical illumination to activate RGB night dimming.
- Bit `1` (`VEH_REVERSE`): OR with physical reverse wire to activate reverse camera/mute logic.
- Bit `2` (`VEH_HANDBRAKE`): fail-closed AND with the physical handbrake wire (both must indicate parked for video to be allowed; clears automatically after 5 s of silence).
- Bit `3` (`VEH_DOOR_DRIVER`): opening the driver door after ACC-off accelerates the suspend grace countdown (Retained Accessory Power).
- Bit `4` (`VEH_MOVING`) or `speed_kmh > 0`: advisory moving interlock that blocks bootloader handover (`EB 00 01`), CAN injection (`F5 02`), and calibration (`F6 0A`) while a recent (`< 5 s`) report indicates motion. When no report has been received for 5 s, vehicle speed is unknown and the interlock treats the unit as stationary for stock compatibility.

### `F1 7D`: Optional MainServer DSP readiness gate

Firmware with the DSP gate enabled (`--dsp-gate`) handles this request. Every other build, also one from a named profile, answers with the normal `F1` refusal. It advertises feature bit `24` in `F4 02` and never changes persistent policy, user mute, reverse state or host silence.

**Request:** `F1 7D <op> <source>` (`3` argument bytes).

| `op` | Meaning |
|---|---|
| `0` | Hold the gate and stop the amplifier. Clears the route heartbeat. |
| `1` | Release the gate for an exact current-source match. A matching release is the only request that renews the route heartbeat. |
| `2` | Read-only status. Does not renew the heartbeat or change the route. |

**Response (5 bytes):** `F1 7D <op> <current_source> <flags>`. `flags`: bit `0` PB6 is low (muted), bit `1` PB13 is high, bit `2` route accepted for the current source, bit `3` standby. A release with another source or while the unit is not ready is not accepted.

The gate starts closed and holds PB6 muted and PB13 low without a release heartbeat. A release accepted for the current source starts the ordered sequence: 100 ms preamp mute, amplifier enable, 300 ms stabilization, 100 ms route settling and at least 150 ms mute lead before shutdown. The heartbeat expires after 2 s without an accepted op `1`; status-only op `2` polling cannot keep the gate open. If the source changes while the route is committed, the amplifier stays warm for at most `1500 ms` (`OPENFYT_DSP_ROUTE_GRACE_MS`) while waiting for a matching release; the grace expiry clears readiness and runs the normal mute/shutdown sequence. A supply/ADC fault uses the same ordered mute/amp hold path and keeps PB6 muted until the host re-arms the amplifier session.

### Validation rules

A write is refused if any of these is broken: `low_off` <= 105 and `low_on` <= 115, with the effective recovery threshold strictly greater than the effective shutoff (a zero stands for 64 and 70); `crank_ds` <= 100; `acc_grace_s` <= 120; `fan_on_c` and `fan_off_c` <= 120, with `fan_off_c` <= `fan_on_c` when `fan_on_c` is set; `night_floor` and `rgb_night_pct` <= 100; `fade_ms_10` and `dblclick_ds` <= 50; `key_tol` <= 100; `bus_sum` <= 4; `overtemp_c` <= 150; the effective `low_off` plus `low_hyst_adc` of the power policy (`F6`) <= 140; `amp_on_ds`, `amp_off_ds` and `beep_ms_10` <= 50; `temp_mute_ds` <= 100. All eight bits of `Policy.flags` (offset `16`) are valid, including bit `7` (`POLICY_HOST_PROMPT`).

### FYT temperature and fan commands

`01 7D <temp_c>` accepts exactly one unsigned Celsius sample from 0 through 150. It updates the same temperature, freshness, overtemperature and automatic fan state as `F1 02` below, silently. Invalid or missing samples do not renew the timeout. The numeric `0x7D` is shared with the optional `F1 7D` DSP gate above, addressed by a different opcode (`F1`).

`7C <level>` requests a binary fan output when automatic thermal control is disabled. Zero requests low and nonzero requests high. A configured MCU fan policy takes precedence. Manual mode has no automatic stale-temperature fallback.

### `F1 02`: Report SoC temperature for closed-loop fan

**Request:** `F1 02 <temp_c>` (`temp_c` in degrees Celsius, `0..150`)

**Response (4 bytes):** `F1 02 <temp_c> <fan_on>` (`fan_on`: `1` when `PC15` is driven high, `0` when low).

When `fan_on_c` (offset `4`) is non-zero and the controller is in `PWR_RUN`:
- Fan turns ON when `temp_c >= fan_on_c`.
- Fan turns OFF when `temp_c <= fan_off_c`.
- If no `F1 02` frame arrives for `fan_failsafe_s` seconds (`0` = 60) the fan may be turned on as a fail-safe; `F4 05` reports whether that has happened.

### `F1 03`: Set custom button RGB lighting

**Request:** `F1 03 <r> <g> <b> <night_pct>` (`r`/`g`/`b` in `0..254`, or `0xFF` in `r` to restore stock cross-fade; `night_pct` in `0..100`).

**Response (6 bytes):** `F1 03 <r> <g> <b> <night_pct>`

### `Policy` byte map (24 bytes)

All fields default to `0` except `rgb[0..2]` (`0xFF`), preserving stock behavior until configured. Ranges are those of the validation rules above.

| Offset | Field | Unit / Range | Default | Behavior when non-zero |
|---|---|---|---|---|
| `0` | `low_off` | ADC count (`0..105`) | `0` (stock `64`) | Supply threshold at or below which low-voltage timer starts |
| `1` | `low_on` | ADC count (`0..115`, `> low_off`) | `0` (stock `70`) | Supply threshold required to recover from low voltage |
| `2` | `crank_ds` | `0.1 s` (`0..100` -> `0.1..10.0 s`) | `0` (stock `0.5 s`) | Low-supply debounce window for starter crank-dip ride-through |
| `3` | `acc_grace_s` | Seconds (`0..120`) | `0` (stock `30 s`) | Persistent ACC-off suspend delay (still overridable by `0x7F`) |
| `4` | `fan_on_c` | °C (`0..120`) | `0` (manual `0x7C`) | Enables closed-loop fan ON threshold |
| `5` | `fan_off_c` | °C (`0..120`, `<= fan_on_c`) | `0` | Closed-loop fan OFF hysteresis threshold |
| `6` | `mute_lead_ds` | `0.1 s` | `0` | Keeps the amplifier output (`PB13`) on this long after the sound is muted for ignition-off, low supply, soft off or a host restart. The mute itself does not come earlier. Stock turns the amplifier off `0.1 s` after the mute, or together with it on soft off and restart. A longer value than `18` wins. The next power state ends it in any case |
| `7` | `unmute_lag_ds` | `0.1 s` | `0` (stock `0.9 s`) | Delay before `PB6` is unmuted. Applied once, not at every `01 AA 60`. With `0`, a sign of life from the host unmutes at once |
| `8` | `night_floor` | `0..100` | `0` | **No effect.** Stored so that older policies stay valid. It raised `0B 03` at night, which is the LCD panel's VCOM voltage and not its brightness |
| `9` | `fade_ms_10` | `0..50` | `0` | **No effect**, as `8`. It moved VCOM in steps |
| `10` | `key_tol` | ADC count (`0..100`) | `0` (stock `25`) | Steering-wheel ladder match tolerance |
| `11` | `dblclick_ds` | `0.1 s` (`0..50`) | `0` (off) | Double-click window for steering keys; second press emits `34 k 3` |
| `12..14` | `rgb[0..2]` | `0..254` or `0xFF` | `0xFF, 0xFF, 0xFF` | Fixed RGB button levels (`rgb[0] == 0xFF` runs stock cross-fade) |
| `15` | `rgb_night_pct` | Percent (`0..100`) | `0` (no dim) | Scales custom RGB at night: parking lights on, or a light reading below 116 until it is above 140 |
| `16` | `flags` | Bitmask | `0x00` | Bit `0`: no effect (`0x01`), was gamma on VCOM; Bit `1`: instant crank mute (`0x02`), held until the supply has been above the threshold for 0.3 s; Bit `2`: hardware recovery chord (`0x04`); Bit `3`: drop damaged CAN-box frames (`0x08`), see below; Bit `4`: turn on `PB13` AMP_CON without `01 00 57` (`0x10`), 6.5 s after the host asked for the state, until the host sends `01 00 56`. The host's own setting is saved, this bit works in addition; Bit `5`: mute `PB6` in reverse (`0x20`). This also silences parking tones and navigation that play through the speakers. Lowering the volume instead is up to Android; Bit `6`: delayed single click (`0x40`), see below; Bit `7`: `POLICY_HOST_PROMPT` (`0x80`), bounded host-not-ready retry, see below |
| `17` | `amp_on_ds` | `0.1 s` (`0..50`) | `0` (off) | Pop-free unmute delay after `PB13` AMP_CON turns ON |
| `18` | `amp_off_ds` | `0.1 s` (`0..50`) | `0` (off) | Mutes first, then turns `PB13` AMP_CON OFF after this delay. Also applies when power goes, see `6` |
| `19` | `temp_mute_ds` | `0.1 s` (`0..100`) | `0` (stock `2.9 s`) | `01 AA 71` PB6 duration. PA13 waits another 2.05 s. Overlapping timed PA13 mutes keep the latest deadline |
| `20` | `beep_ms_10` | `10 ms` (`0..50`) | `0` (stock `60 ms`) | Key-beep buzzer (`PA12`) pulse duration. A mute does not silence the buzzer, `01 00 53` does |
| `21` | `bus_sum` | `0..4` | `0` | Checksum rule when flag bit `3` is set: `0` sum minus 1 (or `~sum`/`sum` on `[T,L]`), `1` not checked, `2` plain sum, `3` XOR, `4` bitwise `~sum` |
| `22` | `fan_failsafe_s` | Seconds | `0` (60 s) | Time without `F1 02` before the fan fail-safe |
| `23` | `overtemp_c` | °C (`0..150`) | `0` (off) | Logs `EVT_OVERTEMP` when the reported temperature reaches it |

Flag bit `6` (`0x40`) holds a single click back until the double-click window has passed, so a double click is not preceded by a short one. It needs `dblclick_ds`.

Flag bit `7` (`POLICY_HOST_PROMPT`, `0x80`) is off by default. While the ignition is on and no `01 00 00` has announced the host, it sends up to three `ev0(c,0x21)` prompts after `T_ALIVE + 2000 ms`, at least 5 s apart. Each prompt logs `EVT_HOST_RESTART` with `arg 0` (prompt, not a restart); the count resets on a new run or a successful `01 00 00`. It changes neither the stock handshake tokens nor any wire record layout.

With flag bit `3` set, `2E`, `5A A5`, `A5 5A`, `AA 55`, `55 AA`, and configured profile frames from the CAN-box are only passed on if their checksum is right. After a damaged one, bytes are dropped until the next intact frame or an idle pause. This stops one damaged length byte from holding back later frames in Android's parser. FYT frames longer than 68 bytes total (`2E` with more than 64 data bytes) count as damaged. Leave the bit off for a CAN-box that uses another format, and clear it before going back to a build older than this feature, which would otherwise reject the stored settings.

---

## `0xF2`: Live diagnostics snapshot

**Request:** `F2`

**Response (70 bytes; older builds send the first 29, 56, 58 or 68):**

| Offset | Size | Field | Description |
|---|---|---|---|
| `0..1` | 2 | `F2 01` | Opcode and format version |
| `2` | 1 | `supply` | Raw 8-bit `PA1` supply ADC reading |
| `3` | 1 | `light` | Raw 8-bit `PA3` illumination ADC reading |
| `4..5` | 2 | `panel[0..1]` | Raw `PA0` and `PA2` panel ladder readings |
| `6` | 1 | `knob` | Raw `PA4` rotary knob reading |
| `7..12` | 6 | `steering[0..5]` | Raw 6-channel steering-wheel ladder readings |
| `13` | 1 | `dig_in` | Bit `0`: `acc`; `1`: `reverse`; `2`: `handbrake` (an unconnected wire reads as on); `3`: `PA13` audio mute is on (an output, kept here because `dig_out` is full) |
| `14` | 1 | `dig_out` | Bit `0`: `supply`; `1`: `host_power`; `2`: `panel`; `3`: `acc_out`; `4`: `fan`; `5`: `unmute`; `6`: `amp`; `7`: `ant` |
| `15` | 1 | `panel_vcom` | LCD panel VCOM percent, as set by `0B 03`. Called `backlight` before |
| `16` | 1 | `soc_temp` | Last SoC temperature received via `F1 02` (°C) |
| `17..18` | 2 | `bus_errors` | Big-endian total `USART2` `ORE`/`FE`/`NE` error counter |
| `19..20` | 2 | `bus_rx_bytes` | Big-endian total CAN-box bytes received on `USART2` (wraps after 65535) |
| `21..22` | 2 | `bus_tx_bytes` | Big-endian total CAN-box bytes queued for `USART2` (wraps at 65535) |
| `23` | 1 | `bus_ore` | Saturated `USART2` overrun error count (`0..255`) |
| `24` | 1 | `bus_fe` | Saturated `USART2` framing error count (`0..255`) |
| `25` | 1 | `bus_ne` | Saturated `USART2` noise error count (`0..255`) |
| `26` | 1 | `bus_ovf` | Saturated `USART2` RX ring overflow count (`0..255`) |
| `27..28` | 2 | `baud100` | Big-endian active `USART2` baud rate divided by `100` (for example `384` = `38400`), limited to 16 bits. A stock `67 a b c` value may exceed 6,553,500 or not be a multiple of 100; use `F5 00` `hw_baud` (u32) when an exact value is needed |
| `29..36` | 4 x 2 | `ore`, `fe`, `ne`, `ovf` | The four error counts above, big-endian, up to 65535 |
| `37..40` | 4 | `can_rx` | Bytes received from the CAN-box |
| `41..44` | 4 | `can_queued` | Bytes that Android queued for the CAN-box |
| `45..48` | 4 | `can_sent` | Bytes handed to the `USART2` transmitter |
| `49..50` | 2 | `can_rx_dropped` | `E9` blocks not sent to Android because its link was too far behind |
| `51..52` | 2 | `can_tx_dropped` | `E9` commands from Android that did not fit the transmit queue |
| `53..54` | 2 | `can_damaged` | Frames dropped by the checksum filter |
| `55` | 1 | `can_tx_pin` | `1` once `PA14` carries `USART2_TX` |
| `56` | 1 | `panel_avdd` | LCD panel AVDD step (`0..3`, on `PF0`/`PF1`), as set by `0B 05`. Called `gain` before |
| `57` | 1 | `mute_reason` | Bitmask of active `PB6` mute causes (`0` = `PB6` on. `PA13` can still mute, see `dig_in` bit `3`; bit `0`: muted by the user, or waiting for the host, `1`: `temp_mute`, `2`: `crank_mute`, `3`: `rev_mute`, `4`: `amp_warming`, `5`: `amp_stopping`, `6`: `!on`/`!alive`/amplifier fault hold, `7`: `unmute_lag`) |
| `58` | 1 | `audio_flags` | Bit `0`: `user_muted`; `1`: `waiting_host`; `2`: `pa13_released`; `3`: `host_silent`; `4`: `beep_enabled`; `5`: `amp_saved`; `6`: `explicit_off`; `7`: `amp_released` |
| `59` | 1 | `amp_state` | `0` off, `1` pending, `2` warming, `3` on, `4` stopping, `5` inhibited |
| `60` | 1 | `source` | Active [source](../specifications/head-unit.md#sound-source) byte (`0x0E` = none) |
| `61` | 1 | `standby` | `1` in standby (`01 00 1C`), `0` otherwise. Called `call` before. A phone call is source `07` |
| `62..63` | 2 | `amp_remaining` | Big-endian milliseconds remaining on active amplifier transition timer |
| `64..65` | 2 | `pa13_remaining` | Big-endian milliseconds remaining on `PA13` mute or debug-release timer |
| `66` | 1 | `pa13_cause` | `0` clear, `1` debug, `2` power/dip, `3` host, `4` startup, `5` temporary, `6` source, `7` pulse, `8` reverse, `9` dip recovery |
| `67` | 1 | `settings_state` | `0` clean, `1` dirty or awaiting board completion, `2` save failed. This reports global state and does not identify a particular transaction |
| `68` | 1 | `panel_avdd` | The same as `56`. Up to v0.5.0 it was `gain_now` and could differ |
| `69` | 1 | `mute_more` | Details of `mute_reason`. Bit `0`: DSP gate/warm-up path (only when the optional DSP gate is built), `1`: source change (also sets bit `7` there), `2`: the mute after reverse still runs, `3`: the buzzer sounds (not a mute). In `--dsp-gate` builds bits `4..5` carry the DSP gate state: `0` held/off, `1` settling or preamp wait, `2` ready, `3` route lost in grace; otherwise those bits are zero |

`F4 03` clears all CAN-box counts. The two byte counts at `19..22` are the low halves of the totals.

The host link's own overrun, framing and ring-overflow counts are in `F4 05`.

---

## `0xF3`: Crash and event black-box log

**Request:** `F3` (times as 2 bytes, capped at 65535) or `F3 02` (format `2`: times as 4 bytes, entries of 6 bytes)

**Response (`13 + 4 * count` bytes):**

| Offset | Size | Field | Description |
|---|---|---|---|
| `0..1` | 2 | `F3 01` | Opcode and format version |
| `2..5` | 4 | `fault_pc` | Big-endian stacked `PC` from last unhandled fault (retained in `.noinit`) |
| `6..9` | 4 | `fault_lr` | Big-endian stacked `LR` from last unhandled fault (retained in `.noinit`) |
| `10..11` | 2 | `bus_errors` | Big-endian `USART2` hardware error counter |
| `12` | 1 | `count` | Number of event entries (`0..24`, oldest first) |
| `13..` | `4 * count` | `events[]` | Each entry: `up_s` (2 B big-endian), `code` (1 B), `arg` (1 B) |

### Event codes

| Code | Name | `arg` |
|---|---|---|
| `1` | `EVT_BOOT` | `reset_cause` (`1` power, `2` watchdog, `3` software, `4` unknown) |
| `2` | `EVT_ACC_ON` | `0` |
| `3` | `EVT_ACC_OFF` | `0` |
| `4` | `EVT_LOW_VOLT` | Raw `supply` ADC reading |
| `5` | `EVT_SLEEP` | The host is suspended or off. Why: `1` ignition off, `2` driver door, `6` low battery, `7` host did not answer, `8` host asked (`7F 00`) |
| `6` | `EVT_WAKE` | `2` ignition, `3` CAN box, `5` PA10 host activity |
| `7` | `EVT_HOST_RESTART` | Power-cycle attempt count; `0` is a prompt without a restart |
| `8` | `EVT_FAN_ON` | SoC temperature (°C) |
| `9` | `EVT_FAN_OFF` | SoC temperature (°C) |
| `10` | `EVT_BOOTLOADER` | `0` host `EB 00 01`, `1` hardware recovery chord |
| `11` | `EVT_BUS_ERR` | Bits `7..6`: error class (`0` `OVF`, `1` `ORE`, `2` `FE`, `3` `NE`); bits `5..0`: count (`0..63`, saturated). Logged at most once per wake-up, at the first overflow or 16 overrun, framing, or noise errors |
| `12` | `EVT_CRANK_MUTE` | Raw `supply` ADC reading when instant crank mute trips |
| `13` | `EVT_AMP` | `PB13`: `1` on, `0` off by the host, `2` off because power is going |
| `14` | `EVT_MUTE` | `PB6` changed: the `mute_reason` bits of `F2`, `0` for sound on |
| `15` | `EVT_OVERTEMP` | SoC temperature (°C) |
| `16` | `EVT_BUS_LOST` | Configured liveness timeout in seconds (`silent_s`) |
| `17` | `EVT_BUS_BAUD` | Auto-baud lock result (`baud / 1200`, saturated at `255`) |
| `18` | `EVT_BUS_DROP` | CAN queue drops since last rearm: bit `7` clear for RX drops, set for TX drops; bits `6..0` count (`1..127`, saturated) |
| `19` | `EVT_BUS_BAD` | Damaged CAN frames dropped by checksum filter since last rearm (`1..255`, saturated) |
| `20` | `EVT_DEEP` | Supply off after sleep. Why: `4` time is up, `5` parking limit, `6` low battery, `9` wake-loop/PA10 limit cut, `10` supply cannot be measured |
| `21` | `EVT_WAKE_REFUSED` | `9` for a serial wake blocked by the wake-loop guard or the PA10 limit |
| `22` | `EVT_CLOCK_GAP` | Out-of-phase `5F`/`61`/`62` host reply byte (`0x5F`, `0x61` or `0x62`), logged without changing power state |

A run of the same sound event (`13` or `14`) keeps only its first and its latest entry, so frequent muting does not push other entries out.

---

## `0xF4`: Safe maintenance

- `F4 01`: resets the 24-byte OpenFYT `Policy` struct to its defaults and schedules a save to OpenFYT's log (`0x0800E800`–`0x0800EBFF`, 2 pages). OpenFYT's trial log is `0x0800EC00`–`0x0800EFFF`; stock settings at `0x0800F000` are never touched. Replies `F4 01 00`.
- `F4 02`: queries firmware capabilities. Replies `F4 02` + 4-byte big-endian feature bitmask (`0x00FFFFBF`; `0x01FFFFBF` with `--dsp-gate`) + ASCII version string. Bitmask bits: `0` integrity check, `1` trial mode, `2` stock import, `3` crash/event black-box, `4` policy config (`F1`), `5` closed-loop thermal fan, `6` always `0` (was gamma and fade), `7` steering double-click and tolerance, `8` live diagnostics (`F2`), `9` CAN-box totals, `F4 03` and checksum filter, `10` batch policy (`F1 04`) and `F1 FF` NACK, `11` explicit user mute (`F1 05`), `12` wide black-box (`F3 02`) and `EVT_OVERTEMP`, `13` two-step bench confirm (`F4 04`) and extended status (`F4 05`), `14` steering macros (`F4 06`/`07`), raw settings (`F4 08`) and delayed single click, `15` policy bytes `21..23` (`bus_sum`, `fan_failsafe_s`, `overtemp_c`), `16` 68-byte `F2` extended audio diagnostics, `17` PVD flash-write voltage gate and `saves` wear counter, `18` `0xF5` CAN status/tap/inject/auto-baud, `19` CAN protocol profiles & auto-ACK, `20` host vehicle state bridge (`F1 06`) & driving bootloader interlock, `21` CAN MCU signal rules & traffic shaping, `22` audio options, timeline and counters (`F4 09`–`0C`, `F2` bytes `68..69`), `23` `0xF6` Intelligent Power Management (`F6 00`–`0C`), `24` optional MainServer DSP readiness gate (`F1 7D` and `F2` DSP state). The mask above is that of a full build. `build.py --without` clears bit `23` for `power`, bits `18`, `19` and `21` for `can`, bit `14` for `macros` and bit `22` for `audio-log`, and the requests of that part then get no answer. `--without tv-ir` has no assigned bit in this legacy mask and leaves the tuner mode acknowledgement intact. Bits `14` and `22` cover several requests, so `F4 08`, `F4 0B` and `F4 0C` still work when they are clear.
- `F4 03`: clears the CAN-box counters in `F2` and lets the next bus error be logged again. Replies `F4 03 00`.
- `F4 04` + image ID (4 bytes, from `F4 05`): two-step bench confirmation that ends trial mode for the running image. First call arms and replies `F4 04 02`; a matching second call within 5 s commits confirmation and replies `F4 04 00`, or `F4 04 01` if the ID differs, the supply is low, flash was not usable, or the record could not be written. Use only on a bench: it vouches for a host link that has not proven itself.
- `F4 05`: status (23 bytes; older builds send 21). `F4 05` + image ID (4), reset flags (1), fault exception number (1), fault stack pointer (4), host UART overrun, framing and ring-overflow counts (2 each), fan mode (`0` manual, `1` automatic, `2` fail-safe), over-temperature flag (1), consecutive failed saves (1), successful flash saves since boot (2).
- `F4 06`: the 8 steering-key macros, 4 bytes each.
- `F4 07 <slot> <key> <trigger> <action> <arg>`: writes one macro. Replies `F4 07 <slot> <0 ok|1 refused>`. Triggers: `1` short, `2` long, `3` double. Actions: `0` free slot, `1` toggle mute, `2` fan (`arg` `0`/`1`, only without the automatic fan), `3` no effect (moved the panel's VCOM voltage before), `4` infrared code `arg`, `5` ignore, `6` report as key `arg`. Records with macros are stored in the long form described in [storage](storage.md).
- `F4 08`: the stored settings as raw bytes, without the macros, CAN and audio options. The stock settings area itself cannot be read back over the link.
- `F4 09`: the audio timeline. Replies `F4 09 01`, the time now in ms (4), the number of entries ever written (2), the count (1), then up to 40 entries, oldest first: time in ms (4), signal (1), new value (1). Kept in RAM only. The clock wraps after 49.7 days.
- `F4 0A`: audio counters, 35 bytes: `F4 0A 01`, amplifier starts, stops, refused requests, crank mutes, panel AVDD changes (2 each), seconds with the amplifier on (4), present mute in ms (4), longest mute in ms (4), lowest supply reading while running (1) and at the last amplifier start (1), panel AVDD step (1), the same again (1), ms since the amplifier came on (4), source (1), standby (1). `F4 0A 01` as the request also clears them.
- `F4 0B`: the 24 audio options below. Replies `F4 0B` + 24 bytes.
- `F4 0C` + 24 bytes: writes all audio options at once. Replies `F4 0C 00`, or `F4 0C 01` and changes nothing if a value is out of range. `F4 01` does not reset them: write 24 zeros.

### Signals of `F4 09`

| Signal | Value |
|---|---|
| `0`–`5` | Power state as in `F0`, ignition, low supply, crank mute, reverse, host ready |
| `6`–`8` | Source, standby, user mute |
| `9`, `10` | `mute_reason`, `mute_more` |
| `11`, `12`, `15` | `PB6`, `PA13`, `PB13`: `0` low, `1` high, `2` released |
| `13`, `14` | `pa13_cause`, `amp_state` |
| `16`, `17` | Panel AVDD step, buzzer |
| `32`, `33` | Amplifier command from the host, amplifier command refused because power is going |

### Audio options

All zero is the default and behaves like the original.

| Offset | Field | Range | Meaning |
|---|---|---|---|
| `0..13` | `source_gain` | 7 pairs | **No effect**, as are the next three. Stored so that older options stay valid. They used to switch `PF0` and `PF1`, which are the LCD panel's AVDD supply pins, not audio gain |
| `14` | `call_gain` | `0..4` | No effect |
| `15` | `reverse_gain` | `0..4` | No effect |
| `16` | `gain_mute` | `0..50` | No effect |
| `17` | `source_mute` | `0..100` | Silence on a source change, in 10 ms |
| `18` | `amp_rest` | `0..100` | Shortest time the amplifier stays off, in 0.1 s |
| `19` | `amp_start` | `0..150` | Start delay after the first valid state request, in 0.1 s. At `0` saved requests wait 6.5 s on cold start or seven report ticks (6–7 s) after retained L7870 wake. A new `57` is honored from 4.5 s. A nonzero delay applies in full |
| `20` | `amp_warm` | `0..150` | Same delay on a warm return after the amplifier has run. `0` inherits `amp_start` |
| `21` | `reverse_lag` | `0..50` | How long the mute in reverse outlasts it, in 0.1 s. Needs policy flag `rev_mute` |
| `22` | `flags` | | Bit `0`: remember the beep setting over a restart, `1`: two beeps for a long press, `2`: three beeps for high temperature. Bit `3` is the remembered setting and is not an option |
| `23` | | `0` | Must be zero |

The four gain fields (`source_gain`, `call_gain`, `reverse_gain`, `gain_mute`) were a speculative OpenFYT extension and never controlled audio volume: audio volume, per-source level balancing, EQ and balance/fade are handled in Android/DSP (`com.syu.ms` and the audio processor), not by MCU GPIO. The fields stay in the 24-byte options block only so saved settings and older hosts remain compatible; changing them has no audible or pin effect.

---

## `0xF5`: CAN-bus extension (`USART2` / CAN-box)

All `0xF5` frames are excluded from `heard_in()` trial-mode link proof. When `CanConfig` is all-zero (default), CAN forwarding follows stock behavior. `USART2` supports baud rates from `1200` to `921600` bps in OpenFYT's `F5` CanConfig and auto-baud, and UART modes `8N1` (`0`), `8E1` (`1`), `8O1` (`2`), and `8N2` (`3`). Stock `67 a b c` is separate: it accepts and echoes the full 24-bit field but the OpenFYT hardware path applies 38400 when the value is zero and cannot communicate reliably outside the supported baud range. The request is RAM-only and the live stock baud returns to the F5/default reset rate after restart.

- `F5 00`: **CAN status snapshot (56 bytes)**. Replies `F5 00` + `protocol[2]`, `can_opt`, `hw_baud` (`u32` BE), `req_baud` (`u32` BE), `baud_hold`, `cfg_profile` (`0..12`), `det_profile` (`0..12`), `uart_mode` (`0..3`), `auto_ack_ms` (`0..200`), `flags` (`u8`), `status_bits` (`u8`: `0` baud mismatch, `1` bus lost, `2` tap active, `3` host vehicle valid, `4` moving, `5` reverse, `6` night, `7` driver door), `rx_frames` (`u32` BE), `tx_frames` (`u32` BE), `auto_acks` (`u16` BE), `rx_dropped_bytes` (`u16` BE), `tx_swd_dropped` (`u16` BE), `dedup_dropped` (`u16` BE), `filtered_dropped` (`u16` BE), `dma_hwm` (`u16` BE), `tx_hwm` (`u16` BE), `rx_age_ms` (`u16` BE), `valid_age_ms` (`u16` BE), `last_len` (`u8`), `last_frame[8]`, `reserved` (`u8`, always `0`).
- `F5 01 <flags>`: **Non-intrusive CAN tap**. Bit `0` enables RX tap (CAN-box -> MCU), bit `1` enables TX tap (MCU -> CAN-box). Replies `F5 01 <flags>`. While active, intercepted frames are mirrored to the host as `F5 01 <dir:0=RX|1=TX> <ts_ms:u16 BE> <flags> <raw_bytes...>` without altering normal `0xE9` forwarding.
- `F5 02 <dir:0=RX|1=TX> <raw_bytes...>`: **Bench frame injector**. Injects raw bytes into the MCU's CAN RX parser (`dir=0`) or TX queue (`dir=1`). Replies `F5 02 <dir> <0=ok|1=err>`.
- `F5 03 <0=header|1=rules|2=filters>`: **Read `CanConfig`**. `F5 03 00` returns the 8-byte header (`profile`, `uart_mode`, `auto_ack_ms`, `flags`, `silent_s`, `stuck_key_ds`, `reserved[2]`); `F5 03 01` returns all 6 `CanRule` entries (48 bytes); `F5 03 02` returns all 8 `CanFilter` entries (32 bytes).
- `F5 04 <profile> <uart_mode> <auto_ack_ms> <flags> <silent_s> <stuck_key_ds> <r0> <r1>`: **Write `CanConfig` header** (8 bytes, persisted in OpenFYT flash log). Profiles: `0` Auto (disambiguates `2E`, `5A A5`, `A5 5A`, `AA 55` `[L,T]`/`[T,L]`, `55 AA` `[L,T]`/`[T,L]`), `1` `2E` (SimpleSoft/Raise), `2` `5A A5` (Hiworld), `3` `AA 55 [L,T]`, `4` `AA 55 [T,L]`, `5` `55 AA [L,T]`, `6` `55 AA [T,L]`, `7` `FD/FC/FE`, `8` Raw pass-through, `9` SLCAN (validated & decoded into MCU rules), `10` `A5 5A` (Reversed Hiworld), `11` `STX..ETX` (`0x02..0x03`), `12` OpenFYT compact binary CAN 2.0B/FD (`AA FD <flags> <id:4> <dlc:0..64> <data> <crc8-SMBus>`). Flags: bit `0` `CAN_FLAG_PA14_LOW_SLEEP`, bit `1` `CAN_FLAG_AUTO_BAUD` (auto-starts `F5 08` probe on framing-error baud mismatch), bit `2` `CAN_FLAG_LIVENESS_REINIT`, bit `3` `CAN_FLAG_PDC_BEEP`, bit `4` `CAN_FLAG_WAKE_EXTI` (`PA15` EXTI15 wake-on-CAN), bit `5` `CAN_FLAG_STUCK_KEY`. `auto_ack_ms`: `0` off, `1` immediate MCU `0xFF` ACK (with 150 ms counted host `0xFF` dedup), `2..200` fallback delay before MCU sends `0xFF` if Android hasn't ACKed.
  - `F5 04` persistence and an F5 auto-baud result belong to OpenFYT's own `CanConfig` in OpenFYT flash and are restored separately. A stock `0x67` write changes only the live stock field, is reported by `F5 00` `hw_baud` and does not replace the persisted F5 configuration.
- `F5 05 <slot:0..7> <type> <action:0=off|1=priority|2=dedup|3=drop> <interval_ds> <reserved>`: **Write one traffic-shaping filter slot** (read all via `F5 03 02`).
- `F5 06 <slot:0..5> <profile> <type> <offset> <mask> <match> <target:0=off|1=reverse|2=illum|3=handbrake|4=door_driver|5=swc_macro|6=pdc_boot|7=night_panel> <arg> <flags>`: **Write one MCU-side CAN signal or SWC rule slot** (read all via `F5 03 01`). `offset` is zero-based. Extracted signals expire after 5 s of silence and clear on ignition-off or bus reset.
  - `7` (`night_panel`) is a listen-only, level-latched display-dark state. A matching frame of that type sets the latch and drives `PC13` dark; a non-matching frame of the same type clears it. Repeated ON frames do not toggle the screen. Host `01 00 C7` (panel on) or `01 00 06` (black-screen off) wakes the display and leaves the latch set, so later ON frames do not re-darken it until an OFF frame and the next ON edge. Reverse camera temporarily takes precedence. Ignition loss, bus reset and `F5 07` clear the latch. The MCU never transmits a CAN frame for this rule.
  - Example for the observed Saab 9-5 NG state frame: CAN ID `0x451`, fifth byte (`offset 4`) `0x6B` when Night Panel is active and `0x68` when inactive. With SLCAN (`profile 9`) the low ID byte is `type 0x51`; `mask 0x03, match 0x03` tests the two bits that differed in the recording. Use `mask 0xFF, match 0x6B` if only the exact observed value is wanted. This is a candidate state input, not a verified command; a stock Raise CAN-box profile may filter this Saab-specific frame out, so a translator/raw profile is required to deliver it. Touch itself is not wired to the MCU: Android must send `01 00 C7` (or black-screen off, `01 00 06`) on a touch wake.
- `F5 07`: **Reset `CanConfig`** (header, filters, and rules) to all-zero stock defaults. Replies `F5 07 00`.
- `F5 08 <0=stop|1=start>`: **Auto-baud probe**. Steps `USART2` across common CAN-box rates (`38400`, `19200`, `57600`, `115200`, `230400`, `9600`), listening for valid framed traffic with zero `FE` (sending a Raise init query `2E 81 01 01 7C` after 150 ms of silence at each rate), and locks onto the first valid rate (logging `EVT_BUS_BAUD`). Replies `F5 08 <state> <baud:4> <det_profile>`.
- `F5 09`: **Hardware loopback self-test**. Transmits probe pattern `AA 55 F5 09` on `USART2` (`PA14`) and verifies reception on `PA15` within 50 ms. Replies `F5 09 <0=ok|1=timeout|2=mismatch>`.

---

## `0xF6`: Intelligent Power Management (IPM)

All `0xF6` frames are excluded from `heard_in()` trial-mode link proof. When `PowerPolicy` is all-zero (`PWR_PROF_STOCK`), power management follows stock timing and decisions, including the up-to-10 silent-host retries while ignition is on and trial is unproven; the documented ignition-off battery-protection difference and other deliberate differences in the specification still apply. Malformed or rejected requests change nothing and reply `F6 FF <sub> <err>` (`1` bad length, `2` out of range, `3` maintenance arm required, `4` blocked while moving, `5` uncalibrated). See [power-management.md](power-management.md) for the full state machine and `PowerPolicy` byte map.

- `F6 00`: **Capabilities & protocol version**. Replies `F6 00 <proto_ver=1> <policy_ver=1> <policy_size=36> <cap_mask:u32 BE> <max_profile=4> <hist_max=8>`.
- `F6 01`: **Read complete `PowerPolicy`**. Replies `F6 01` + 36 policy bytes.
- `F6 02 <offset:0..35> <value>`: **Update one policy byte** atomically (rejects calibration offsets `26..30`). Replies `F6 02 <offset> <value>`. Changing a preset makes its profile `4` CUSTOM. Refused as out of range: a non-zero version at offset `0` (the version follows the policy), another preset's number at offset `1` (use `F6 08`), anything but `0` at offsets `31..35`, and flag bit `7`. The mV limits at `22..25` get error `5` without a calibration.
- `F6 03 <36 bytes>`: **Write complete validated `PowerPolicy`** atomically (coupled 16-bit mV limits `low_shut_mv`/`low_rec_mv` must be written here; cannot alter calibration bytes except via `F6 0A` or stationary full stock reset). Replies `F6 03 00`. If the bytes are not those of the profile they name, the profile becomes `4` CUSTOM. The voltage limits and the calibration do not count for this.
- `F6 04`: **Live power status (18 bytes)**. `F6 04 <ver=1> <logical:0..10> <prev_logical> <raw_power> <profile> <live_flags> <last_wake> <last_shut> <acc> <door> <adc_raw> <adc_filt> <mv:u16 BE> <trend:i8> <cal_valid>`.
- `F6 05`: **Supply voltage diagnostics (23 bytes)**. `F6 05 <ver=1> <adc_raw> <adc_filt> <adc_min> <adc_max> <crank_min> <mv_now:u16> <mv_min:u16> <mv_max:u16> <mv_crank:u16> <trend:i8> <cal_valid> <adc_fault> <adc_fault_cnt:u16> <low_batt_events:u16>`.
- `F6 06`: **Power statistics (69 bytes)**. `F6 06 <ver=1> <ig_transitions:u16> <door_events:u16> <crank_cnt:u16> <crank_last_ms:u16> <crank_max_ms:u16> <susp_ack_ms:u16> <susp_fail:u16> <unexp_wakes:u16> <wake_loops:u16> <park_total_s:u32> <state_sec[11]:11*u32 BE>`.
- `F6 07`: **Wake and shutdown history**. `F6 07 <ver=1> <count:0..8>` + `count` entries of 8 bytes (`up_s:u32 BE`, `kind:1=wake|2=shut`, `reason`, `state`, `adc`). Taken from the event log (`F3`), so many other events in between leave fewer entries. `state` is the one that was left. Only `EVT_WAKE`, `EVT_SLEEP` and `EVT_DEEP` contribute: `EVT_WAKE_REFUSED` stays in the `F3` log only.
- `F6 08 <profile:0..4>`: **Select power profile** (`0` STOCK, `1` ECONOMY, `2` BALANCED, `3` FAST_RESUME, `4` CUSTOM). Non-stock profiles preserve validated calibration; selecting `0` (`STOCK`) resets all fields to zero (blocked with `F6_ERR_MOVING` while driving if calibrated). Replies `F6 08 <profile>`. Choosing the profile in force writes nothing.
- `F6 09`: **Read supply calibration (15 bytes)**. `F6 09 <ver=1> <cal_valid> <scale:u16 BE> <offset:i16 BE> <low_shut_mv:u16 BE> <low_rec_mv:u16 BE> <adc_raw> <mv_now:u16 BE>`.
- `F6 0A <0=arm|1=commit|2=clear> [<scale:u16 BE> <offset:i16 BE>]`: **Two-step maintenance calibration** (blocked while `veh_moving`). First `F6 0A 00` arms for 5 s (`F6 0A 02`); `F6 0A 01 <scale> <offset>` commits (`F6 0A 00`); `F6 0A 02` clears calibration and disables mV thresholds.
- `F6 0B`: **Reset `PowerPolicy` to stock defaults** (all-zero `PWR_PROF_STOCK`). Replies `F6 0B 00`. The calibration goes too, so this is refused with error `4` while driving if there is one.
- `F6 0C`: **Active timers & pending transitions (27 bytes)**. `F6 0C <ver=1> <logical> <rap_rem_ms:u32> <susp_rem_ms:u32> <sleep_rem_ms:u32> <park_rem_s:u32> <crank_elap_ms:u16> <wake_lock_rem_ms:u32> <pending_flags>`. `susp_rem_ms` counts to the limit in force: `suspend_timeout_s` for the whole exchange, or the original's 120 s to agree and 125 s to finish. `pending_flags` bit `1` (`asked`) is set for `PWR_ASK`, `PWR_CONFIRM`, `PWR_SETTLE` and `PWR_SUSPEND` (logical state `5`, `IPM_SUSPEND_PENDING`), including the final `PWR_SUSPEND` finish window; there is no `F6 0C` field that distinguishes `PWR_SUSPEND` from `PWR_ASK`. `logical` is `5` for all four, and `susp_rem_ms` is non-zero throughout that range. To tell the four wire states apart, read `raw_power` from `F6 04`. `pending_flags` bit `4` marks an active wake-loop lock.

## Versioning and compatibility policy

- New fields on `0xF0`, `0xF2`, and `0xF4 05` are **trailing-append only**; host readers must accept any payload length `>=` their known minimum and gate optional fields on length or `F4 02` feature bits.
- Any semantic or structural layout change bumps the format version byte (e.g., `F3 01` -> `F3 02`) while keeping the older request form working.
- Malformed or out-of-range `0xF1` writes change nothing and reply `F1 FF <sub> <offset|FF>`.

## F4 02 build options

The last seven ASCII characters of the version may be `+Fxxxxx`, with five hexadecimal digits. This appears in the image header and the F4 02 reply (up to 127 version bytes). Use F4 02 for discovery because stock E0 text may be truncated. Bits 17–19 encode the amp start limit (0 disables cycling, 1–4 enable it). DSP readiness uses bit 24 of the original mask.

Each set bit from 0 through 16 means the corresponding option is absent, in this order.

```
tv-ir can-autobaud can-tap can-inject can-loopback can-rules can-filters can-pdc
touch-ir fixed-ir dvd-keys audio-trace power-history power-profiles rgb-effects
gm-telemetry panel-learning
```

For example, `+F60001` means three starts and no TV IR. With no suffix, use the original feature mask and F6 00 for power capabilities. The cycling limit is unknown on legacy images. See [profile dependencies](firmware-profiles.md).
