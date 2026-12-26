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
| `0xF3` | Host -> MCU -> Host | Fault `PC`/`LR`, UART2 errors, and 8-entry event black-box log |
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

**Request:** `F1 01 <offset> <value>` (`offset` in `0..23`)

**Response (4 bytes):** `F1 01 <offset> <value>` if valid; ignored without reply if validation fails. Valid changes mark settings dirty and save after 2 seconds.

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
| `6` | `mute_lead_ds` | `0.1 s` | `0` | Mutes `PB6` early before ACC-off suspend transition |
| `7` | `unmute_lag_ds` | `0.1 s` | `0` (stock `0.9 s`) | Delay before unmuting `PB6` after host ready |
| `8` | `night_floor` | Percent (`0..100`) | `0` (off) | Minimum backlight % when headlights are on (`in.light < 128`) |
| `9` | `fade_ms_10` | `10 ms` per 1% step | `0` (instant) | Smooth backlight fade interval |
| `10` | `key_tol` | ADC count (`1..255`) | `0` (stock `25`) | Steering-wheel ladder match tolerance |
| `11` | `dblclick_ds` | `0.1 s` | `0` (off) | Double-click window for steering keys; second press emits `34 k 3` |
| `12..14` | `rgb[0..2]` | `0..254` or `0xFF` | `0xFF, 0xFF, 0xFF` | Fixed RGB button levels (`rgb[0] == 0xFF` runs stock cross-fade) |
| `15` | `rgb_night_pct` | Percent (`0..100`) | `0` (no dim) | Scales custom RGB when `in.light < 128` |
| `16` | `flags` | Bitmask | `0x00` | Bit `0`: gamma backlight (`0x01`); Bit `1`: instant crank mute (`0x02`); Bit `2`: hardware recovery chord (`0x04`) |
| `17..23` | `reserved` | `0` | `0` | Reserved for future policy fields |

---

## `0xF2`: Live diagnostics snapshot

**Request:** `F2`

**Response (29 bytes):**

| Offset | Size | Field | Description |
|---|---|---|---|
| `0..1` | 2 | `F2 01` | Opcode and format version |
| `2` | 1 | `supply` | Raw 8-bit `PA1` supply ADC reading |
| `3` | 1 | `light` | Raw 8-bit `PA3` illumination ADC reading |
| `4..5` | 2 | `panel[0..1]` | Raw `PA0` and `PA2` panel ladder readings |
| `6` | 1 | `knob` | Raw `PA4` rotary knob reading |
| `7..12` | 6 | `steering[0..5]` | Raw 6-channel steering-wheel ladder readings |
| `13` | 1 | `dig_in` | Bit `0`: `acc`; Bit `1`: `reverse` |
| `14` | 1 | `dig_out` | Bit `0`: `supply`; `1`: `host_power`; `2`: `panel`; `3`: `acc_out`; `4`: `fan`; `5`: `unmute` |
| `15` | 1 | `backlight` | Active backlight output percent (after fade and gamma) |
| `16` | 1 | `soc_temp` | Last SoC temperature received via `F1 02` (°C) |
| `17..18` | 2 | `bus_errors` | Big-endian total `USART2` `ORE`/`FE`/`NE` error counter |
| `19..20` | 2 | `bus_rx_bytes` | Big-endian total CAN-box bytes received on `USART2` (wraps at 65535) |
| `21..22` | 2 | `bus_tx_bytes` | Big-endian total CAN-box bytes queued for `USART2` (wraps at 65535) |
| `23` | 1 | `bus_ore` | Saturated `USART2` overrun error count (`0..255`) |
| `24` | 1 | `bus_fe` | Saturated `USART2` framing error count (`0..255`) |
| `25` | 1 | `bus_ne` | Saturated `USART2` noise error count (`0..255`) |
| `26` | 1 | `bus_ovf` | Saturated `USART2` RX ring overflow count (`0..255`) |
| `27..28` | 2 | `baud100` | Big-endian active `USART2` baud rate divided by `100` (for example `384` = `38400`) |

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
| `12` | 1 | `count` | Number of event entries (`0..8`, oldest first) |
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
| `11` | `EVT_BUS_ERR` | `USART2` framing-error count (logged once when `bus_fe >= 16`) |

---

## `0xF4`: Safe maintenance

- `F4 01`: resets the 24-byte OpenFYT `Policy` struct to stock-identical defaults and schedules a save to OpenFYT's log (`0x0800E000`). Stock settings at `0x0800F000` are never touched. Replies `F4 01 00`.
- `F4 02`: queries firmware capabilities. Replies `F4 02` + 4-byte big-endian feature bitmask (`0x000001FF`) + ASCII version string. Bitmask bits: `0` integrity check, `1` trial mode, `2` stock import, `3` crash/event black-box, `4` policy config (`F1`), `5` closed-loop thermal fan, `6` gamma/fade backlight, `7` steering double-click and tolerance, `8` live diagnostics (`F2`).
