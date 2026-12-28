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
  - Oscilloscope or logic analyzer on `PA3` (arming ADC), `PA9`, `PA10` (host serial RX / EXTI10), `PA14`/`PA15` (CAN TX/RX / EXTI15), `PB14` (host supply), `PB3` (host power), and the SoC 3.3 V rail for dark-sleep back-power and wake-latency checks.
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
| `DEEP_SLEEP` dark-sleep back-power check (`PA9`/`PA10`/`PA14`/`PA15`) | `PB14=L`, SoC 3.3 V rail off; `PA9` driven `LOW`, `PA14`/`PA15` Hi-Z (or `PA14` `LOW` only when `CAN_FLAG_PA14_LOW_SLEEP` is set); `PA10` pull-up cleared | Scope each pin referenced to the unpowered SoC 3.3 V rail: no sustained current into the SoC, no UART BREAK held on `PA14`/`PA15`, no PA10 back-power path | `[pending]` (mA) / `[pending]` (pin voltage & leakage) |

---

## 5. Functional Bench Tests

1. **Ignition & RAP (`BALANCED`)**:
   - Switch `ACC` off: verify `power-status` reports `state=retained_accessory`, display and audio stay active.
   - Inject driver door open (`control.py <PORT> can-vehicle 0x08 0 0`): verify transition to `suspend_pending` within ~0.2 s.
   - Repeat with `ACC` returning during `suspend_pending`: verify clean cancel and return to `running`.
2. **Controlled Voltage Dip & Crank Protection** *(after calibrating and configuring safe `low_shut_mv`/`low_rec_mv` via `F6 03`, e.g., `10800 mV` / `11800 mV`; never set `low_shut_mv` above nominal bench voltage)*:
   - Drop PSU briefly to **8.0 V for 1.5 s**, then return to **12.6 V**: verify `power-voltage` records `crank`, `power-stats` increments `cranks`, audio mutes cleanly without speaker pop, Android does **not** reboot.
   - Drop PSU to **9.5 V for > 5 s** during RAP **with `PWR_FLAG_LOW_BATT_DEEP` enabled** (e.g. `BALANCED`, not `STOCK` where `flags=0`): verify the low-battery latch overrides RAP and the unit enters `low_battery_shutdown` → `deep_sleep`. In `STOCK`, verify `c->low` and `low_batt_events` are raised without forcing `low_battery_shutdown`; recheck this against `power_mgr.c:187,263` after the backlog implementation.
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

---

## 6. PA10 Host-Serial Wake & `host_wake_hold` Two-Stage Gate

*Baseline on main `40034a8`: `board.c:101-102,440,512-533`, `power_mgr.c:382-407,454-459`, `power_mgr.h:121-122`, `core.c:589-596,639-652,1149-1152`, `target/n32g031/tests/image_test.py:245-315`. Recheck against the implementation branch before running, since PA10 arming and gating are being modified.*

Setup: suspend enabled (bit 6 of the option mask), `FAST_SLEEP` with `ACC` off (`PB12` inactive), `PA3` divider and `PA10` from a 3.3 V UART tap on the scope. `USART1` is off during sleep, so `control.py` can only be polled after waking. Leave `CAN_FLAG_WAKE_EXTI` clear while validating PA10 alone (PA10 arming is independent of CAN configuration).

1. **PA3 arming — 48 consecutive samples < `114` at `100 ms`**: hold `PA3 >= 114` and confirm EXTI10 is disabled. Step `PA3 < 114`; verify EXTI10 arms only after `48` consecutive 100 ms samples (~4.8 s), at the point where `pin(P(A,10),PIN_RELEASED)` and `exti_fall(10)` execute (`board.c:520-529`). A single sample `>= 114` resets the streak. Record measured arming latency: `[pending]` ms.
2. **Seven PA10 falling edges**: with EXTI10 armed, generate **6** low-going edges on `PA10` (about 3 ms low, 15 ms high divider, matching `image_test.py:258-265`); verify no wake (`PB14`/`PB3` unchanged). Generate the **7th** edge; verify `EVT_WAKE` reason `5` (`WAKE_HOST_SERIAL`), `PB14=H`, `PB3=L` (dark run, panel and audio off), and a run capped at `T_BUS_RUN` (30 s) or configured `rap_ms` (`power_mgr.c:402-407`). Record measured wake latency: `[pending]` ms.
3. **`host_wake_hold` two-stage gate before ACC settle**: while the PA10 wake is still held (ACC off), send `01 AA 60` and verify `01 00 89 60` is answered (`alive`, `core.c:589-596`). Send `01 00 00` (`announce`) and `0x0800C814` table commands (e.g. `01 01 C7`, `01 01 97`, `01 01 21`, `01 01 1C`): verify `power_table_held()` suppresses them (`core.c:652,1149-1152`) with no `ready`, no `amp_session`, and no panel/source frames. Assert `ACC`, send `01 00 00` during the first ~1.25 s (`T_PANEL_AGAIN = 1230 ms`) and verify it is still held; after power-on settle, verify `01 00 00` is accepted (`01 00 00 10`) while `ready`-gated commands still wait for it (`image_test.py:290-315`). Record measured hold duration: `[pending]` ms.
4. **PA3 `adc_dead` fault injection and recovery**: in the emulator set `m.adc_dead = True` (`machine.py:78,246`, single conversions never complete); on hardware force a PA3 conversion failure during the arming window (open/short divider or stalled conversion). On main `40034a8` one failed `sleep_adc_sample(3,...)` sets `host_low_samples = HOST_ADC_FAILED (255)` and permanently disarms EXTI10 until a sleep/wake cycle re-runs `slow_down()` (`board.c:440,452,524`). Verify 7 PA10 edges produce no wake while the fault persists, check fault telemetry `[pending]`, then restore PA3 and complete a sleep/wake cycle; verify re-arming after 48 good samples and wake on 7 edges. Recheck against the implementation branch: expect a bounded consecutive-failure retry plus `host_arm_fault` telemetry, not a permanent single-failure disarm.
5. **`host_wakes>10` supply cut**: with ACC kept off, repeat 10 PA10 wakes (each dark run ends after ~30 s; allow ~5–6 min). On the 11th qualifying PA10 burst, verify `power_off()` cuts `PB14` immediately without entering `PWR_WAKE`, logs `EVT_WAKE_REFUSED(9)` / `SHUT_WAKE_LOOP`, and `power-history` records `shut(wake_loop)` (`power_mgr.c:393-396,704`). Confirm ACC ON clears `host_wakes` and the wake lock (`power_mgr.c:542`). Record measured cut latency: `[pending]` ms.

| PA10 / `host_wake_hold` check | Expected criterion | Measured |
|---|---|---|
| PA3 arming | 48 consecutive samples <114 at 100 ms (~4.8 s); one ≥114 resets | `[pending]` ms |
| 7-edge wake (reason 5) | 6 edges ignored; 7th wakes dark; run ≤30 s | `[pending]` ms |
| `01 AA 60` / `01 00 00` gate | `01 AA 60` answered; `01 00 00` held until ACC + ~1.25 s settle | `[pending]` ms |
| PA3 `adc_dead` recovery | bounded retries + fault telemetry; recovers after restore and sleep/wake | `[pending]` |
| 11th PA10 wake supply cut | `PB14` cut, `EVT_WAKE_REFUSED(9)`, no `PWR_WAKE` | `[pending]` ms |

---

## 7. PA15 CAN EXTI Wake Loop & Electrical Timing Prerequisites

**PA15 CAN EXTI wake loop** *(baseline `board.c:107-113,455,545`, `power_mgr.c:366-380,388-407`, `core.c:2109`)*:

1. Enable `CAN_FLAG_WAKE_EXTI` (`0x10` in `CANOptions.flags`, via F5) and `PWR_FLAG_WAKE_LOOP_GUARD` (bit 4 of `PowerPolicy.flags`, default in non-STOCK presets); note `wake_limit_cnt` (default 5), `wake_window_m` (default 15 min) and `wake_cooldown_s` (default 60 s). In `FAST_SLEEP` verify `slow_down()` arms EXTI15 only when `core.out.bus_wake_exti` is set.
2. Scope `PA15` and inject **≥3 falling edges** within a burst (a >50 ms gap starts a new burst): verify wake reason `3` (`WAKE_CAN_VALID`), `PB14=H`, panel/audio dark and silent, and run capped at `T_BUS_RUN` (30 s). Record PA15 wake latency `[pending]` ms and false-wake count `[pending]`.
3. Inject more than `wake_limit_cnt` bursts without `ACC`: verify `EVT_WAKE_REFUSED(9)` / `SHUT_WAKE_LOOP`, `wake_loops` increments in `F6 06`, `power-history` records `shut(wake_loop)`, and `wake_lock_until` blocks both PA15 and PA10 wakes until `wake_cooldown_s` of bus silence with **no new wake attempts** (`power_mgr.c:366-369,572`). Verify `ACC ON` clears the lock immediately (`power_mgr.c:542`). Record lockout duration `[pending]` ms.

**Dark-sleep back-power scope check** *(§4 measurement row; baseline `board.c:598-612,455`)*: in `DEEP_SLEEP` with `PB14=L` and the SoC 3.3 V rail unpowered, scope `PA9` (must rest `LOW`), `PA10` (internal pull-up cleared in dark sleep), and `PA14`/`PA15` (Hi-Z by default, or `PA14` `LOW` only when `CAN_FLAG_PA14_LOW_SLEEP` is set). Measure pin voltage and leakage into the unpowered SoC: `[pending]` V / `[pending]` mA.

**Electrical timing prerequisites — no silicon measurement exists yet:**

| Prerequisite | Why it gates implementation | Measured |
|---|---|---|
| IWDG LSI period/tolerance over supply and temperature; PVU/RVU ready time | ~5 s period is a model constant; gates bounded startup readiness wait (`IMP-07`) and `flash_idle` feeding | `[pending]` ms / % |
| Flash 512 B page erase + word-program BUSY time at 8 MHz HSI; `PGERR` / W1C error behaviour | Model counts 61–107 word programs + 1 erase per 4 saves; gates sleep/undervoltage save safety (`IMP-05`) and IWDG reset avoidance | `[pending]` ms |
| `PA1`/`PA3` ADC `t_STAB` and divider settling | Gates sleep ADC duty-cycling (`IMP-17/PERF-06`) and confidence in the PA3 arming threshold | `[pending]` µs |
| STOP-mode prerequisites (**not enabled by design**, `IMP-19`) | IWDG continues running in STOP on N32G031 (~5 s); requires LPTIM/RTC/EXTI wake, measured PLL/HSI relock, first-UART-byte latency, 20 ms/500 ms ignition debounce revalidation, IWDG-in-STOP policy, and 100 sleep/wake cycles with no missed ignition edges | `[pending]` all |
