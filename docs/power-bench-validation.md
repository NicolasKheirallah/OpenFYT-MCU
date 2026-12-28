# Hardware Bench Validation Guide — Intelligent Power Management

> **Scope**: All firmware behaviour in this repository has been validated in host unit tests, ASan/UBSan builds, and the N32G031 Cortex-M0 software emulator (`machine.py`). **None of the electrical measurements below have been performed on physical L7870 silicon yet.** Complete every section on a current-limited bench supply before installing in a vehicle.

---

## 1. Test Bench Setup

- **Power supply**: Regulated DC bench supply set to **12.6 V**, current limit **3.0 A** (or 5.0 A during full Android boot with backlight).
- **Instrumentation**:
  - Calibrated DMM for exact B+ voltage at the head-unit harness connector.
  - Inline ammeter (mA range for sleep/standby, A range for running) or shunt + oscilloscope for crank-dip / pop-free mute timing.
  - 3.3 V USB-UART adapter connected to `PA9`/`PA10` (only when SoC is disconnected or via bench tap) for `target/n32g031/control.py`.
  - Optional SWD probe (`ST-Link` / `DAP-Link`) on `PA13`/`PA14` with `target/n32g031/bench/g1-backup.tcl` full flash backup completed **before** flashing.
- **Switches**: Toggle switch for `ACC` (`PB12`), momentary switch for `REV` (`PB2`).

---

## 2. Board Identification & Pin Verification

1. Verify MCU marking is `N32G031` (48-pin, 64 KiB flash) and capture full flash + option bytes backup.
2. Confirm polarity and idle levels of:
   - `PB12` (ACC in, active low), `PB2` (REV in, active low), `PA1` (B+ ADC divider).
   - `PB14` (host supply), `PB3` (host power), `PB15` (power key), `PC13` (panel), `PC14` (ACC out), `PC15` (fan).
   - `PB6` (audio unmute), `PA13` (secondary mute / SWDIO), `PB13` (amp enable), `PB7` (antenna).
3. Flash OpenFYT and confirm `STOCK` profile boots cleanly:
   ```sh
   python3 target/n32g031/control.py <PORT> report
   python3 target/n32g031/control.py <PORT> power-caps
   python3 target/n32g031/control.py <PORT> power-status
   ```
   Verify `prof=stock`, `cal=0`, `mv=0` (uncalibrated mV features disabled by default).

---

## 3. Supply ADC Calibration (`PA1`)

1. Set bench PSU to **11.00 V** (`V1`, measured at harness with DMM). Record `adc_filt` (`A1`) from `control.py <PORT> power-voltage`.
2. Set bench PSU to **14.00 V** (`V2`, measured at harness with DMM). Record `adc_filt` (`A2`) from `control.py <PORT> power-voltage`.
3. Compute fixed-point parameters:
   - `scale = round((V2_mV - V1_mV) * 256 / (A2 - A1))` (must be in `10000..65535`)
   - `offset = round(V1_mV - (A1 * scale) / 256)` (must be in `-5000..+5000`)
4. Apply via maintenance mode (vehicle stationary):
   ```sh
   python3 target/n32g031/control.py <PORT> power-cal --scale <SCALE> --offset <OFFSET>
   python3 target/n32g031/control.py <PORT> power-voltage
   ```
5. Verify reported `mv` matches DMM within **±50 mV** across **9.5 V, 11.0 V, 12.6 V, and 14.4 V**.

---

## 4. Current Consumption Matrix (Physical Measurement Required)

Record measured bench current in every state before enabling long-duration sleep profiles:

| State | Expected Rail State | Target / Pass Criterion | Measured (mA) |
|---|---|---|---|
| `RUNNING` (screen brightness 50%, no playback) | `PB14=H, PB3=H, PC13=H` | Baseline reference | `[pending]` |
| `RETAINED_ACCESSORY` (`BALANCED`) | `PB14=H, PB3=H, PC13=H` | Similar to `RUNNING` | `[pending]` |
| `FAST_SLEEP` (Android RAM retained) | `PB14=H, PB3=L, PC13=Hi-Z` | Record exact mA to size `fast_sleep_m` safely | `[pending]` |
| `DEEP_SLEEP` (host supply removed) | `PB14=L, PB3=L, PC13=Hi-Z` | Must be low enough for multi-day parking (<15 mA target) | `[pending]` |
| `FAST_SLEEP` during `PA1` ADC pulse | 50 µs pulse every `sleep_adc_s` | No host wake, no visible current spike on average meter | `[pending]` |

---

## 5. Functional Bench Tests

1. **Ignition & RAP (`BALANCED`)**:
   - Switch `ACC` off: verify `power-status` reports `state=retained_accessory`, display and audio stay active.
   - Inject driver door open (`control.py <PORT> can-vehicle 0x08 0 0`): verify transition to `suspend_pending` within ~0.2 s.
   - Repeat with `ACC` returning during `suspend_pending`: verify clean cancel and return to `running`.
2. **Controlled Voltage Dip & Crank Protection** *(after calibrating and configuring safe `low_shut_mv`/`low_rec_mv` via `F6 03`, e.g., `10800 mV` / `11800 mV`; never set `low_shut_mv` above nominal bench voltage)*:
   - Drop PSU briefly to **8.0 V for 1.5 s**, then return to **12.6 V**: verify `power-voltage` records `crank`, `power-stats` increments `cranks`, audio mutes cleanly without speaker pop, Android does **not** reboot.
   - Drop PSU to **9.5 V for > 5 s** during RAP: verify RAP is overridden and unit enters `low_battery_shutdown` → `deep_sleep`.
3. **Sleep-Mode Battery Protection**:
   - Enter `FAST_SLEEP` with `sleep_adc_s=10`. Lower PSU below `low_sleep_adc` (or `low_shut_mv`).
   - Verify after 3 consecutive low samples (~12 s: initial 10 s interval + 2×1 s confirmation samples) that `PB14` drops to `LOW` (`DEEP_SLEEP`) **without** waking Android.
4. **Wake-Source & Wake-Loop Protection**:
   - Confirm ignition wakes cleanly from both `FAST_SLEEP` and `DEEP_SLEEP`.
   - With `CAN_FLAG_WAKE_EXTI` enabled, inject >5 rapid CAN wake bursts without `ACC`: verify wake-loop guard locks out further CAN wakes (after waking via `ACC`, `power-stats` reports `wake_loops >= 1` and `power-history` records `shut(wake_loop)`). Note that `USART1` is off during sleep, so `control.py` can only be polled after waking. Each run after a CAN wake must stay dark and silent and end after about 30 s.
5. **Amplifier Sequencing & Reverse Camera**:
   - Scope `PB6`, `PA13`, `PB13` during RAP → suspend and during crank dip to confirm pop-free mute-before-amp-off ordering.
   - Assert `REV` (`PB2`) during startup and RAP to confirm `PA8` camera signal responds promptly.
6. **Recovery & Rollback**:
   - Run `control.py <PORT> power-reset` (`F6 0B`), power-cycle, verify `STOCK` profile restored.
   - Verify trial-mode rollback and stock `Stm32ud.bin` restore work end-to-end on the bench unit.
