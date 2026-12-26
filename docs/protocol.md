# OpenFYT extended host protocol reference

This specification defines the OpenFYT host-link extensions (`0xF0` through `0xF4`). All extensions use standard FYT serial framing and occupy opcodes unused by stock FYT Android services, so stock services ignore them safely.

Frames with opcodes `0xF0`–`0xF4` and `0xEB` are excluded from trial-mode link proof (`heard_in()`), so diagnostic tools cannot falsely confirm an image that Android cannot talk to.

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
| `0xF1` | Host -> MCU -> Host | Policy read/write (`00`/`01`), SoC temperature feed (`02`), custom RGB (`03`) |
| `0xF2` | Host -> MCU -> Host | Live 10-channel ADC, GPIO, backlight, SoC temp, and UART2 error snapshot |
| `0xF3` | Host -> MCU -> Host | Fault `PC`/`LR`, UART2 errors, and 16-entry event black-box log |
| `0xF4` | Host -> MCU -> Host | Maintenance: reset OpenFYT policy (`01`), query feature bitmask and version (`02`) |

---

## `0xF0`: Health and trial report

**Request:** `F0`

**Response (23 bytes):**

| Offset | Size | Field | Description |
|---|---|---|---|
| `0` | 1 | `0xF0` | Opcode |
| `1` | 1 | `0x01` | Report format version |
| `2` | 1 | `reset_cause` | `1` power, `2` watchdog, `3` software, `4` unknown |
| `3` | 1 | `storage` | `0` empty, `1` ok, `2` failed, `3` foreign version kept, `4` imported from stock |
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

**Request:** `F1 01 <offset> <value>` (`offset` in `0..20`; `21..23` are reserved)

**Response (4 bytes):** `F1 01 <offset> <value>` if valid; ignored without reply if validation fails or the offset is reserved. Valid changes mark settings dirty and save after 2 seconds.

### `F1 02`: Report SoC temperature for closed-loop fan

**Request:** `F1 02 <temp_c>` (`temp_c` in degrees Celsius, `0..255`)

**Response (4 bytes):** `F1 02 <temp_c> <fan_on>` (`fan_on`: `1` when `PC15` is driven high, `0` when low).

When `fan_on_c` (offset `4`) is non-zero and the controller is in `PWR_RUN`:
- Fan turns ON when `temp_c >= fan_on_c`.
- Fan turns OFF when `temp_c <= fan_off_c`.
- If no `F1 02` frame arrives for 60 seconds while the last reported temperature was within 5 °C of `fan_on_c`, the fan turns ON as a fail-safe.

### `F1 03`: Set custom button RGB lighting

**Request:** `F1 03 <r> <g> <b> <night_pct>` (`r`/`g`/`b` in `0..254`, or `0xFF` in `r` to restore stock cross-fade; `night_pct` in `0..100`).

**Response (6 bytes):** `F1 03 <r> <g> <b> <night_pct>`

### `Policy` byte map (24 bytes)

All fields default to `0` except `rgb[0..2]` (`0xFF`), preserving stock behavior until configured.

| Offset | Field | Unit / Range | Default | Behavior when non-zero |
|---|---|---|---|---|
| `0` | `low_off` | ADC count (`0..255`) | `0` (stock `64`) | Supply threshold at or below which low-voltage timer starts |
| `1` | `low_on` | ADC count (`0..255`, `>= low_off`) | `0` (stock `70`) | Supply threshold required to recover from low voltage |
| `2` | `crank_ds` | `0.1 s` (`1..255` -> `0.1..25.5 s`) | `0` (stock `0.5 s`) | Low-supply debounce window for starter crank-dip ride-through |
| `3` | `acc_grace_s` | Seconds (`1..255`) | `0` (stock `30 s`) | Persistent ACC-off suspend delay (still overridable by `0x7F`) |
| `4` | `fan_on_c` | °C (`1..255`) | `0` (manual `0x7C`) | Enables closed-loop fan ON threshold |
| `5` | `fan_off_c` | °C (`<= fan_on_c`) | `0` | Closed-loop fan OFF hysteresis threshold |
| `6` | `mute_lead_ds` | `0.1 s` | `0` | Keeps the amplifier output (`PB13`) on this long after the sound is muted for ignition-off, low supply, soft off or a host restart. The mute itself does not come earlier. Stock turns the amplifier off `0.1 s` after the mute, or together with it on soft off and restart. A longer value than `18` wins. The next power state ends it in any case |
| `7` | `unmute_lag_ds` | `0.1 s` | `0` (stock `0.9 s`) | Delay before `PB6` is unmuted. Applied once, not at every `01 AA 60`. With `0`, a sign of life from the host unmutes at once |
| `8` | `night_floor` | Percent (`0..100`) | `0` (off) | Minimum backlight % when headlights are on (`in.light < 128`) |
| `9` | `fade_ms_10` | `10 ms` per 1% step | `0` (instant) | Smooth backlight fade interval |
| `10` | `key_tol` | ADC count (`1..255`) | `0` (stock `25`) | Steering-wheel ladder match tolerance |
| `11` | `dblclick_ds` | `0.1 s` | `0` (off) | Double-click window for steering keys; second press emits `34 k 3` |
| `12..14` | `rgb[0..2]` | `0..254` or `0xFF` | `0xFF, 0xFF, 0xFF` | Fixed RGB button levels (`rgb[0] == 0xFF` runs stock cross-fade) |
| `15` | `rgb_night_pct` | Percent (`0..100`) | `0` (no dim) | Scales custom RGB when `in.light < 128` |
| `16` | `flags` | Bitmask | `0x00` | Bit `0`: gamma backlight (`0x01`); Bit `1`: instant crank mute (`0x02`), held until the supply has been above the threshold for 0.3 s; Bit `2`: hardware recovery chord (`0x04`); Bit `3`: drop damaged CAN-box frames (`0x08`), see below; Bit `4`: turn on `PB13` AMP_CON without `01 00 57` (`0x10`), 6.5 s after the host asked for the state, until the host sends `01 00 56`. The host's own setting is saved, this bit works in addition; Bit `5`: mute `PB6` in reverse (`0x20`). This also silences parking tones and navigation that play through the speakers. Lowering the volume instead is up to Android |
| `17` | `amp_on_ds` | `0.1 s` (`0..50`) | `0` (off) | Pop-free unmute delay after `PB13` AMP_CON turns ON |
| `18` | `amp_off_ds` | `0.1 s` (`0..50`) | `0` (off) | Mutes first, then turns `PB13` AMP_CON OFF after this delay. Also applies when power goes, see `6` |
| `19` | `temp_mute_ds` | `0.1 s` (`0..100`) | `0` (stock `2.9 s`) | `01 AA 71` pop-suppression mute duration |
| `20` | `beep_ms_10` | `10 ms` (`0..50`) | `0` (stock `60 ms`) | Key-beep buzzer (`PA12`) pulse duration. A mute does not silence the buzzer, `01 00 53` does |
| `21..23` | `reserved` | `0` | `0` | Reserved for future policy fields |

With flag bit `3` set, `2E` and `AA 55`/`5A A5` frames from the CAN-box are only passed on if their checksum is right. After a damaged one, bytes are dropped until the next intact frame or a 6 ms pause. This stops one damaged length byte from holding back later frames in Android's parser. `2E` frames with more than 96 data bytes count as damaged. Every other format passes unchecked. Leave the bit off for a CAN-box that uses another format, and clear it before going back to a build older than this feature, which would otherwise reject the stored settings.

---

## `0xF2`: Live diagnostics snapshot

**Request:** `F2`

**Response (58 bytes; older builds send the first 29 or 56):**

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
| `15` | 1 | `backlight` | Active backlight output percent (after fade and gamma) |
| `16` | 1 | `soc_temp` | Last SoC temperature received via `F1 02` (°C) |
| `17..18` | 2 | `bus_errors` | Big-endian total `USART2` `ORE`/`FE`/`NE` error counter |
| `19..20` | 2 | `bus_rx_bytes` | Big-endian total CAN-box bytes received on `USART2` (wraps after 65535) |
| `21..22` | 2 | `bus_tx_bytes` | Big-endian total CAN-box bytes queued for `USART2` (wraps at 65535) |
| `23` | 1 | `bus_ore` | Saturated `USART2` overrun error count (`0..255`) |
| `24` | 1 | `bus_fe` | Saturated `USART2` framing error count (`0..255`) |
| `25` | 1 | `bus_ne` | Saturated `USART2` noise error count (`0..255`) |
| `26` | 1 | `bus_ovf` | Saturated `USART2` RX ring overflow count (`0..255`) |
| `27..28` | 2 | `baud100` | Big-endian active `USART2` baud rate divided by `100` (for example `384` = `38400`) |
| `29..36` | 4 x 2 | `ore`, `fe`, `ne`, `ovf` | The four error counts above, big-endian, up to 65535 |
| `37..40` | 4 | `can_rx` | Bytes received from the CAN-box |
| `41..44` | 4 | `can_queued` | Bytes that Android queued for the CAN-box |
| `45..48` | 4 | `can_sent` | Bytes handed to the `USART2` transmitter |
| `49..50` | 2 | `can_rx_dropped` | `E9` blocks not sent to Android because its link was too far behind |
| `51..52` | 2 | `can_tx_dropped` | `E9` commands from Android that did not fit the transmit queue |
| `53..54` | 2 | `can_damaged` | Frames dropped by the checksum filter |
| `55` | 1 | `can_tx_pin` | `1` once `PA14` carries `USART2_TX` |
| `56` | 1 | `gain` | Active audio gain setting (`0..3`, mirrored on `PF0`/`PF1`) |
| `57` | 1 | `mute_reason` | Bitmask of active `PB6` mute causes (`0` = `PB6` on. `PA13` can still mute, see `dig_in` bit `3`; bit `0`: muted by the user, or waiting for the host, `1`: `temp_mute`, `2`: `crank_mute`, `3`: `rev_mute`, `4`: `amp_warming`, `5`: `amp_stopping`, `6`: `!on`/`!alive`, `7`: `unmute_lag`) |

`F4 03` clears all CAN-box counts. The two byte counts at `19..22` are the low halves of the totals.

---

## `0xF3`: Crash and event black-box log

**Request:** `F3`

**Response (`13 + 4 * count` bytes):**

| Offset | Size | Field | Description |
|---|---|---|---|
| `0..1` | 2 | `F3 01` | Opcode and format version |
| `2..5` | 4 | `fault_pc` | Big-endian stacked `PC` from last unhandled fault (retained in `.noinit`) |
| `6..9` | 4 | `fault_lr` | Big-endian stacked `LR` from last unhandled fault (retained in `.noinit`) |
| `10..11` | 2 | `bus_errors` | Big-endian `USART2` hardware error counter |
| `12` | 1 | `count` | Number of event entries (`0..16`, oldest first) |
| `13..` | `4 * count` | `events[]` | Each entry: `up_s` (2 B big-endian), `code` (1 B), `arg` (1 B) |

### Event codes

| Code | Name | `arg` |
|---|---|---|
| `1` | `EVT_BOOT` | `0` |
| `2` | `EVT_ACC_ON` | `0` |
| `3` | `EVT_ACC_OFF` | `0` |
| `4` | `EVT_LOW_VOLT` | Raw `supply` ADC reading |
| `5` | `EVT_SLEEP` | `0` |
| `6` | `EVT_WAKE` | `0` |
| `7` | `EVT_HOST_RESTART` | Power-cycle attempt count |
| `8` | `EVT_FAN_ON` | SoC temperature (°C) |
| `9` | `EVT_FAN_OFF` | SoC temperature (°C) |
| `10` | `EVT_BOOTLOADER` | `0` host `EB 00 01`, `1` hardware recovery chord |
| `11` | `EVT_BUS_ERR` | New `ovf`, `ore` or `fe` count. Logged at most once per wake-up, at the first overflow or 16 overrun or framing errors |
| `12` | `EVT_CRANK_MUTE` | Raw `supply` ADC reading when instant crank mute trips |
| `13` | `EVT_AMP` | `PB13`: `1` on, `0` off by the host, `2` off because power is going |
| `14` | `EVT_MUTE` | `PB6` changed: the `mute_reason` bits of `F2`, `0` for sound on |

A run of the same sound event (`13` or `14`) keeps only its first and its latest entry, so frequent muting does not push other entries out.

---

## `0xF4`: Safe maintenance

- `F4 01`: resets the 24-byte OpenFYT `Policy` struct to its defaults and schedules a save to OpenFYT's log (`0x0800E000`). Stock settings at `0x0800F000` are never touched. Replies `F4 01 00`.
- `F4 02`: queries firmware capabilities. Replies `F4 02` + 4-byte big-endian feature bitmask (`0x000003FF`) + ASCII version string. Bitmask bits: `0` integrity check, `1` trial mode, `2` stock import, `3` crash/event black-box, `4` policy config (`F1`), `5` closed-loop thermal fan, `6` gamma/fade backlight, `7` steering double-click and tolerance, `8` live diagnostics (`F2`), `9` CAN-box totals, `F4 03` and checksum filter.
- `F4 03`: clears the CAN-box counters in `F2` and lets the next bus error be logged again. Replies `F4 03 00`.
