# Intelligent Power Management (IPM) — OpenFYT-MCU (N32G031 / L7870)

## 1. Existing Implementation Audit

Before extending the N32G031 firmware (`target/n32g031/app/`), the stock-compatible power subsystem had the following capabilities and limitations:

| Area | Existing Behaviour | Gaps Addressed by IPM |
|---|---|---|
| State machine | 11 wire-level states (`PWR_OFF`..`PWR_WAKE`) in `core.c` | No explicit logical states for cranking, RAP, low-battery shutdown, or wake-loop fault recovery |
| Retained Accessory Power (RAP) | Fixed 30 s ACC-off grace (`F1` `acc_grace_s` up to 120 s); panel and audio muted immediately on ACC-off | Configurable RAP up to 30 min (`1800 s`) keeping Android, panel, and audio operational; driver-door acceleration via `F1 06` or CAN rule; CAN-box RAP compatibility flag; undervoltage override |
| Sleep management | Fixed 2-minute `PWR_SLEEP` before `PWR_DEEP` (or immediate via `0A` bit 6) | Configurable modes (`stock`, `immediate`, `fast_resume`, `timed_deep`, `adaptive`), max cumulative parking cap, bounded Android suspend timeout, wake-loop guard |
| Supply monitoring | Raw 8-bit `PA1` ADC with fixed 64/70 thresholds, no sleep sampling | Fixed-point mV calibration (opt-in via `F6 0A` maintenance mode), EMA filtering, min/max/trend, stuck-zero ADC fault detection, opt-in low-duty-cycle `PA1` sampling during `PWR_SLEEP` |
| Crank protection | Single debounce timer (`crank_ds`) + optional instant mute | Dedicated `IPM_CRANKING` state, crank min-voltage & duration stats, repeated-crank retry guard (`crank_max_retries`), configurable recovery delay |
| Telemetry & history | Basic `F0` power enum and 16-entry `F3` black-box | Dedicated `0xF6` extension (`F6 00`–`F6 0C`), 8-entry wake/shutdown history, per-state residence counters, active timers |

**Hardware assumptions preserved (not invented):**
- No ADC divider ratio, millivolt scale, battery state-of-charge curve, or electrical current limit is hardcoded.
- Calibrated mV thresholds remain disabled (`0`) until calibrated on bench hardware via `F6 0A`.
- All-zero `PowerPolicy` (`PWR_PROF_STOCK`) preserves 100% stock-identical timing and pin behaviour.

---

## 2. Intelligent Power State Machine

The IPM subsystem maps the wire-level `Power` enum (`PWR_OFF..PWR_WAKE`, preserved unchanged for `F0`/`F4 09` compatibility) plus electrical/fault overlays into 11 deterministic logical states (`IPM_OFF..IPM_FAULT_RECOVERY`).

```mermaid
stateDiagram-v2
    [*] --> OFF
    OFF --> STARTING : Supply timer elapsed
    STARTING --> RUNNING : Host boot sequence complete
    RUNNING --> CRANKING : Supply <= low_off (CRANK_PROTECT)
    CRANKING --> RUNNING : Supply >= low_on within crank_max_ds
    CRANKING --> LOW_BATTERY_SHUTDOWN : Sustained dip or retry limit
    RUNNING --> RETAINED_ACCESSORY : ACC off (debounced 500 ms)
    RETAINED_ACCESSORY --> RUNNING : ACC returns
    RETAINED_ACCESSORY --> SUSPEND_PENDING : RAP timeout / driver door / low_batt
    RETAINED_ACCESSORY --> LOW_BATTERY_SHUTDOWN : Sustained undervoltage
    SUSPEND_PENDING --> WAKE : ACC returns (PWR_ASK/CONFIRM/SETTLE; PWR_SUSPEND finishes first)
    SUSPEND_PENDING --> FAST_SLEEP : Android suspend complete
    SUSPEND_PENDING --> DEEP_SLEEP : Immediate mode / Android timeout / low_batt
    FAST_SLEEP --> WAKE : ACC on or validated CAN wake
    FAST_SLEEP --> DEEP_SLEEP : Fast-sleep expired / max_park / sleep ADC low_batt
    DEEP_SLEEP --> WAKE : ACC on or validated CAN wake
    WAKE --> RUNNING : Power-key pulse complete
    FAST_SLEEP --> FAULT_RECOVERY : Wake-loop limit exceeded
    DEEP_SLEEP --> FAULT_RECOVERY : Wake-loop limit exceeded
    OFF --> FAULT_RECOVERY : Silent-host restart cycle
    FAULT_RECOVERY --> DEEP_SLEEP : Cooldown expired
    FAULT_RECOVERY --> STARTING : Restart cycle / ACC clears lock
    LOW_BATTERY_SHUTDOWN --> DEEP_SLEEP : Host power removed
```

### Explicit Transition Priorities (Highest to Lowest)

1. **Bootloader / Hardware Recovery**: `EB 00 01` (when stationary), hardware chord, or trial-mode handover.
2. **Sustained Undervoltage (`IPM_LOW_BATTERY_SHUTDOWN`)**: Overrides RAP, cranking, fast sleep, and Android suspend retention.
3. **Engine Crank Ride-Through (`IPM_CRANKING`)**: Short dips within `crank_max_ds` mute audio without dropping host power; escalates to Priority 2 if sustained or `crank_max_retries` is exceeded.
4. **Ignition Return (`ACC ON`)**: Cancels RAP and `SUSPEND_PENDING`, wakes from `FAST_SLEEP`/`DEEP_SLEEP`, resets cumulative parking and wake-loop lock.
5. **Driver Door Open during RAP**: Shortens remaining RAP countdown to `rap_door_grace_ds` (never extends an already shorter remaining time; repeated/stale door events are ignored). A door that stays open counts as one event in `F6 06`.
6. **RAP Timeout / Host `0x7F` / Immediate Mode**: Enters `SUSPEND_PENDING`.
7. **Android Suspend Negotiation & Bounded Fallback**: `PWR_ASK` → `PWR_CONFIRM` → `PWR_SETTLE` → `PWR_SUSPEND`, bounded by `suspend_timeout_s` (default 120 s).
8. **Adaptive / Timed Fast Sleep & Max Cumulative Parking**: Transitions `FAST_SLEEP` → `DEEP_SLEEP`.
9. **Validated CAN-Box Wake & Wake-Loop Guard**: Permits CAN wake only if `CAN_FLAG_WAKE_EXTI` is enabled, battery is not latched low, and unexpected wakes stay within `wake_limit_cnt` per `wake_window_m`. A refused burst is dropped: only new traffic asks again.

---

## 3. Retained Accessory Power (RAP) & 2011 Saab 9-5 NG Notes

- When `PowerPolicy` configures `rap_s > 0` (up to `1800 s` = 30 min) and `PWR_FLAG_RAP_CAN_ACC` is clear:
  - After ignition (`PB12`) goes inactive (500 ms debounce), the controller enters `IPM_RETAINED_ACCESSORY` while keeping Android (`PB3`/`PB14`), display panel (`PC13`), and audio (`PB6`/`PA13`/`PB13`) operational.
  - Opening the driver door (reported via `F1 06` bit 3 `VEH_DOOR_DRIVER` or a configured `F5 06` CAN rule targeting `CAN_SIG_DOOR_DRIVER`) triggers suspend after `rap_door_grace_ds` (default 0.2 s in profiles).
  - Repeated door open/close events cannot extend the shortened deadline.
  - Stale `F1 06` / CAN vehicle states automatically expire after 5 s of silence.
  - Sustained undervoltage immediately overrides RAP and forces `IPM_LOW_BATTERY_SHUTDOWN`.
- **Vehicles with CAN-box-managed RAP (e.g. Raise CAN-box on 2011 Saab 9-5 NG)**:
  - Some Raise CAN-boxes already hold the physical ACC output wire high after key-off until the driver door opens. Set `PWR_FLAG_RAP_CAN_ACC` (`0x02`) so the MCU does not stack a second RAP delay on top of the CAN-box's retained ACC signal.
  - No undocumented Saab CAN IDs or payloads are assumed; door state is consumed exclusively from the documented `F1 06` bridge or user-configured `F5 06` rules.

---

## 4. Versioned `PowerPolicy` (36 Bytes, Offset 372 in `Settings`)

All-zero = `PWR_PROF_STOCK` (100% stock-identical). Multi-byte fields are little-endian in `PowerPolicy` and big-endian in `0xF6` status/diagnostics replies.

| Offset | Field | Type / Unit | Range | Default (`0`) |
|---|---|---|---|---|
| `0` | `version` | `u8` | `0` (stock) or `1` | `0` |
| `1` | `profile` | `u8` | `0` STOCK, `1` ECONOMY, `2` BALANCED, `3` FAST_RESUME, `4` CUSTOM | `0` |
| `2` | `flags` | `u8` bitmask | Bit `0` RAP_DOOR, `1` RAP_CAN_ACC, `2` ADAPTIVE_SLEEP, `3` SLEEP_ADC, `4` WAKE_LOOP_GUARD, `5` LOW_BATT_DEEP, `6` CRANK_PROTECT; bit `7` reserved (must be `0`) | `0x00` |
| `3` | `sleep_mode` | `u8` | `0` stock (120 s), `1` immediate, `2` fast_resume, `3` timed_deep, `4` adaptive | `0` |
| `4..5` | `rap_s` | `u16 LE` (s) | `0..1800` (30 min) | `0` (stock 30 s / `F1` grace) |
| `6` | `rap_door_grace_ds` | `u8` (`0.1 s`) | `0..100` | `0` (`0.1 s`) |
| `7` | `suspend_timeout_s` | `u8` (s) | `0` or `5..180` | `0` (stock `120 s`) |
| `8..9` | `fast_sleep_m` | `u16 LE` (min) | `0..1440` (24 h) | `0` (stock `2 min`) |
| `10` | `max_park_h` | `u8` (hours) | `0..168` (7 days) | `0` (disabled) |
| `11` | `sleep_adc_s` | `u8` (s) | `0` or `5..255`. After a low sample the next ones follow every second | `0` (disabled / 15 s if flag set) |
| `12` | `crank_max_ds` | `u8` (`0.1 s`) | `0` or `5..150` | `0` (stock / `F1` `crank_ds`) |
| `13` | `crank_recover_ds` | `u8` (`0.1 s`) | `0` or `2..100` | `0` (stock `1.2 s`) |
| `14` | `crank_max_retries` | `u8` | `0..10` | `0` (disabled) |
| `15` | `wake_limit_cnt` | `u8` | `0` or `2..20` | `0` (5 if flag set) |
| `16` | `wake_window_m` | `u8` (min) | `0..120` | `0` (15 min) |
| `17` | `wake_cooldown_s` | `u8` (s) | `0` or `5..255` | `0` (60 s) |
| `18` | `adc_filter_shift` | `u8` | `0..4` (EMA shift) | `0` (raw) |
| `19` | `low_debounce_ds` | `u8` (`0.1 s`) | `0` or `2..200` | `0` (stock) |
| `20` | `low_hyst_adc` | `u8` (ADC) | `0` or `2..40`, with `low_off` + it <= 140. The recovery threshold is at most `115`; not used while the mV limits are set | `0` (stock) |
| `21` | `low_sleep_adc` | `u8` (ADC) | `0` or `40..115`. Three samples in a row at or below it end fast sleep; one healthy sample starts the count again | `0` (use `low_off`) |
| `22..23` | `low_shut_mv` | `u16 LE` (mV) | `0` or `9000..13000` (requires `cal_valid`) | `0` (disabled) |
| `24..25` | `low_rec_mv` | `u16 LE` (mV) | `0` or `> low_shut_mv .. 14500` | `0` (disabled) |
| `26..27` | `cal_scale` | `u16 LE` | `0` or `10000..65535` (`mV = adc*scale/256 + off`) | `0` (uncalibrated) |
| `28..29` | `cal_off` | `i16 LE` (mV) | `-5000..+5000` | `0` |
| `30` | `cal_flags` | `u8` | Bit `0`: `PWR_CAL_VALID` (`F6 0A` only) | `0` |
| `31` | `seq_panel_ds` | `u8` | Reserved (must be `0`) | `0` |
| `32` | `seq_ant_ds` | `u8` | Reserved (must be `0`) | `0` |
| `33` | `seq_fan_off_s` | `u8` | Reserved (must be `0`) | `0` |
| `34..35` | `reserved[2]` | `u8[2]` | Must be `0` | `0` |

### Calibrated voltage limits

- `low_shut_mv` and `low_rec_mv` are applied as set, to the nearest converter step. A pair is refused (`F6 FF <sub> 02`) if the calibration cannot represent it: cut-off below reading 40, recovery above 250, or both on the same step. A new calibration is refused for the same reason while limits are set.
- Builds before 2026-12-27 accepted limits above about 9.3 V but used the uncalibrated default (reading 64, about 5.6 V). **After updating, limits that are already stored take effect.** Check them first.
- Choose a cut-off below the voltage of the resting battery. With a higher one the panel stays off until the engine charges the battery to `low_rec_mv`. `F6 0B` restores the stock limits at once.

### Adaptive Profiles

| Profile | RAP | Sleep Mode | Fast Sleep | Max Park | Sleep ADC | Crank Window |
|---|---|---|---|---|---|---|
| `0` `STOCK` | 30 s (stock) | Stock (2 min) | 2 min | Off | Off | 0.5 s |
| `1` `ECONOMY` | 60 s (door ends) | Immediate deep | 0 min | Off | N/A (immediate deep) | 3.0 s (4 retries) |
| `2` `BALANCED` | 300 s (5 min) | Adaptive | 30 min base | 48 h | 15 s | 4.0 s (5 retries) |
| `3` `FAST_RESUME` | 600 s (10 min) | Fast resume | 120 min | 72 h | 10 s | 4.0 s (5 retries) |
| `4` `CUSTOM` | User-defined | User-defined | User-defined | User-defined | User-defined | User-defined |

---

## 5. Low-Power MCU Operation & N32G031 Hardware Evaluation

- **Implemented**:
  - `slow_down()` switches to 8 MHz HSI, disables PLL, ADC, DMA, USART1/2, TIM3/8, and executes `WFI` between 1 ms SysTick wakes while keeping IWDG (~5 s) fed.
  - Optional low-duty-cycle sleep ADC (`PWR_FLAG_SLEEP_ADC`): enables ADC clock, performs one single-shot `PA1` conversion using `SWSTRRCH` (`EXTRSEL=111`), and immediately disables ADC + gates ADC clock back off—no PLL, no DMA, no Android wake. *(Emulated only; actual N32G031 ADC stabilization time `t_STAB` and divider settling must be verified on physical silicon.)*
  - `PA9` rests low when host supply is off; `PA14`/`PA15` float Hi-Z by default in `PWR_DEEP` (or `PA14` low if `CAN_FLAG_PA14_LOW_SLEEP` is set).
- **Not enabled by default (requires physical current & wake-latency validation)**:
  - N32G031 `STOP` mode (HSI stopped, LPTIM/RTC/EXTI wake) is **not** enabled by default because IWDG continues running in STOP on N32G031 (~5 s period) and requires bench-verified LPTIM wake + clock recovery without missing ignition edges or triggering watchdog resets.

---

## 6. Persistent Settings Migration

`store.c` uses a 4-page wear-leveled flash log (`0x0800E000`–`0x0800E7FF`, 512 B/page, 496 B max payload):
- Record size tiers: `228 B` (core+policy), `260 B` (+macros), `348 B` (+CAN), `372 B` (+audio), **`408 B` (+PowerPolicy)**, `412 B` once settings built into an image were applied.
- **Upgrade**: Older 228/260/348/372 B records load cleanly; `power_cfg` is zero-filled (`PWR_PROF_STOCK`).
- **Downgrade**: When `power_cfg` is all-zero (`STOCK`), `store_save()` truncates it and writes a 228–372 B record readable by older builds. The newest short record is also retained on a separate page before long records overwrite it.
- **Corruption**: Invalid CRC records are ignored. If a stored value is not allowed, only the part it is in returns to its defaults: first the limits that must agree with other settings (`low_hyst_adc` and the mV limits), then the power policy, policy, macros, CAN options or sound options. Two bad parts reset all of these. Learned steering and panel keys are always kept.

---

## 7. Android Integration Specification (Future Companion Work)

The Android companion app (separate task) should integrate `0xF6` as follows:
1. **Discovery**: Check `F4 02` feature bit 23 (`0x00800000`), then send `F6 00` to verify `proto_ver == 1` and `policy_size == 36`.
2. **Read-only dashboard**: Poll `F6 04` (live state), `F6 05` (voltage/trend/fault), `F6 0C` (active timers), and on demand `F6 06` (stats) and `F6 07` (history). Display `"Uncalibrated"` whenever `cal_valid == 0` (never synthesize voltages from raw ADC counts).
3. **Profile selector**: Send `F6 08 <0..4>` with clear warnings before enabling `FAST_RESUME` (long-duration RAM retention increases vehicle standby draw).
4. **Calibration wizard (bench/parked only)**: Require user confirmation and stationary vehicle (`speed == 0`); send `F6 0A 00` (arm) followed within 5 s by `F6 0A 01 <scale:u16 BE> <offset:i16 BE>`.
5. **Vehicle state bridge**: Continue sending `F1 06` at ≤1 Hz with `VEH_DOOR_DRIVER` (bit 3) and `VEH_MOVING` (bit 4) so RAP door-open acceleration and stationary safety interlocks remain active.

---

## 8. Staged Deployment & Rollback Procedure

1. **Stage 0 (Bench)**: Build with `python3 target/n32g031/build.py out`, inspect with `bench.py inspect-update`, complete all checks in [power-bench-validation.md](power-bench-validation.md) in `STOCK` profile first.
2. **Stage 1 (Calibration)**: Measure supply voltage with a calibrated DMM at 11.0 V and 14.0 V, compute fixed-point `(scale, offset)`, apply via `control.py <port> power-cal --scale ... --offset ...`, verify `power-voltage` matches DMM within ±50 mV.
3. **Stage 2 (In-vehicle opt-in)**: Start with `ECONOMY` (immediate deep shutdown, 60 s RAP) for 48 hours of normal driving, verify `power-stats` and `power-history`, then optionally move to `BALANCED` once standby current is measured.
4. **Rollback**: Send `F6 0B` (`control.py <port> power-reset`) to immediately revert to 100% `STOCK` behaviour without reflashing. To revert firmware completely, flash the backed-up stock `Stm32ud.bin` via `control.py <port> install` (or SWD recovery).
