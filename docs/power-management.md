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
| Telemetry & history | Basic `F0` power enum and 24-entry `F3` black-box | Dedicated `0xF6` extension (`F6 00`–`F6 0C`), the last 8 wakes and shutdowns from the 24-entry `F3` log, per-state residence counters, active timers |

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
    CRANKING --> LOW_BATTERY_SHUTDOWN : Sustained dip
    RUNNING --> RETAINED_ACCESSORY : ACC off (first 1 s tick after 500 ms)
    RETAINED_ACCESSORY --> RUNNING : ACC returns
    RETAINED_ACCESSORY --> SUSPEND_PENDING : RAP timeout / driver door / low_batt
    RETAINED_ACCESSORY --> LOW_BATTERY_SHUTDOWN : Sustained undervoltage (LOW_BATT_DEEP) / too many starts
    SUSPEND_PENDING --> WAKE : ACC returns (PWR_ASK/CONFIRM/SETTLE; PWR_SUSPEND finishes first)
    SUSPEND_PENDING --> FAST_SLEEP : Android suspend complete
    SUSPEND_PENDING --> DEEP_SLEEP : Immediate mode / Android timeout / low_batt
    FAST_SLEEP --> WAKE : ACC, PA10 host activity or validated CAN wake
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
2. **Sustained Undervoltage (`IPM_LOW_BATTERY_SHUTDOWN`)**: When `PWR_FLAG_LOW_BATT_DEEP` (bit 5 of `PowerPolicy.flags`) is set, a sustained low supply latches `low_batt_latched` and overrides RAP, cranking, fast sleep, and Android suspend retention. In `PWR_PROF_STOCK` (`flags=0`) no latch is set: a sustained low supply raises `c->low` (muting audio, dropping the panel and sending `ev0`), increments `low_batt_events`, and can recover, but does **not** by itself force `IPM_LOW_BATTERY_SHUTDOWN` or end RAP (`low_ends_run()`, `power_supply()` in `power_mgr.c`).
3. **Engine Crank Ride-Through (`IPM_CRANKING`)**: Short dips within `crank_max_ds` mute audio without dropping host power; escalates to Priority 2 if sustained. After more than `crank_max_retries` dips within 60 s, turning the ignition off in that minute skips RAP and goes to deep sleep at once. With the ignition on nothing changes.
4. **Ignition Return (`ACC ON`)**: Cancels RAP and `SUSPEND_PENDING`, wakes from `FAST_SLEEP`/`DEEP_SLEEP`, resets cumulative parking and wake-loop lock. The low-battery latch goes only once the supply is no longer low. From sleep the ignition always wakes the unit.
5. **Driver Door Open during RAP**: Shortens remaining RAP countdown to `rap_door_grace_ds` (never extends an already shorter remaining time; repeated/stale door events are ignored). A door that stays open counts as one event in `F6 06`.
6. **RAP Timeout / Host `0x7F` / Immediate Mode**: Enters `SUSPEND_PENDING`. The ignition-off deadline has one owner (`power_set_off_limit()`): `c->off_limit` holds the policy/host-grace deadline and `pm.event_limit` holds any door-shortened event deadline, with the effective limit being `min(off_limit, event_limit)`. A `0x7F` host grace (`power_set_host_grace()`) is protected from unrelated `F1`/`F4`/`F6` policy edits; `pm.host_grace` is cleared by `power_set_off_limit()` (including `0x7F 0000`), an ignition return (`power_on_acc()`), or a serial wake (`woken()`). In non-stock IPM policies (or when `LOW_BATT_DEEP`/`SLEEP_ADC` is set), `0x7F` is capped at 30 minutes; stock settings keep the 1440-minute cap.
7. **Android Suspend Negotiation & Bounded Fallback**: `PWR_ASK` → `PWR_CONFIRM` → `PWR_SETTLE` → `PWR_SUSPEND`, bounded by `suspend_timeout_s` for the whole exchange. Without it the original's limits hold: 120 s to agree, then 125 s to finish.
8. **Adaptive / Timed Fast Sleep & Max Cumulative Parking**: Transitions `FAST_SLEEP` → `DEEP_SLEEP`.
9. **Validated CAN-Box Wake & Wake-Loop Guard**: Permits CAN wake only if `CAN_FLAG_WAKE_EXTI` is enabled, battery is not latched low, and unexpected wakes stay within `wake_limit_cnt` per `wake_window_m`. All wake sources (ignition, PA10, PA15, and ACC return during suspend negotiation) funnel through `wake_authorize(c, source)`, which applies the parked guard when `!c->acc` and sets `pm.last_wake_reason`; ignition priority is preserved, while an ignition line that is on but not yet debounced still waits. A refused burst is dropped: only new traffic asks again. The lock lasts `wake_cooldown_s`, twice as long each further time while parked (up to 64 times). `power_account()` clears `wake_lock_until` once `c->now` reaches it, while any new parked wake attempt during the lock window pushes `wake_lock_until` out by another `wake_cooldown_s` (`parked_wake_allowed()`); the lock therefore ends only after `wake_cooldown_s` of bus silence with **no new wake attempts** (PA10 or PA15). Ignition (`ACC ON`) clears the lock immediately (`power_on_acc()`).
10. **Run after a serial wake**: At most 30 s, with panel and sound off, so that the host is up when the ignition follows. Turning the ignition on makes it a normal run.

During fast sleep with suspend enabled, the MCU samples PA3 every 100 ms until it stays below 114 for about 4.8 s (48 consecutive samples), then sets `PA10` to input mode and enables falling-edge EXTI10. Seven PA10 edges request a host wake (reason 5), independently of CAN configuration. Three consecutive failed PA3 conversions reset the arm streak, increment the internal `pm.host_arm_faults` counter and pause re-arming for 50 ticks (5 s at 100 ms) instead of permanently disarming PA10; a good sample clears the failure count. ISR edge counters (`brd.host_edges`, `brd.bus_wake_edges`) are taken-or-zeroed under `cpsid i` in `board.c:sample()` so a burst asks once and a refused burst needs new traffic. Both serial inputs respect the low-battery latch and configured wake-loop guard. After ten PA10 wakes without ignition, another qualifying request cuts the supply immediately, sets `sleep_end = SHUT_WAKE_LOOP`, and logs `EVT_DEEP` plus `EVT_WAKE_REFUSED` (reason `9`). Deep sleep ignores PA10.

After a PA10 wake, `host_wake_hold` (`power_table_held()`) keeps the `0x0800C814` table commands — including `01 00 00` `announce()` — held until `ACC` is active and the panel has been up for `T_PANEL_AGAIN` (1230 ms, cleared in `running()`); `01 AA 60`, silence and audio commands remain answered during the hold (`state_command()`, `cmd_01()` in `core.c`). The `0x00` and `0x01` state requests also require `c->power == PWR_RUN`, and `core_amp_start_allowed()` is the single gate for raising `PB13` in `outputs()` and `F4 0A`.

### Deadline and one-shot ownership

All deadline changes go through `power_set_off_limit()`, `power_set_host_grace()` or `power_set_event_limit()` (`power_mgr.h`, `power_mgr.c`): `core.c` no longer writes `c->off_limit` directly, and `pm.shut_reason` is updated only when the new limit is at or below `pm.event_limit`. One-shot notices use `>=` comparisons with fired markers (`pm.off_noticed`, `pm.low_noticed`, `pm.wake_key_low`, `pm.wake_host_on`) rather than exact-equality timer matches, including `PWR_WAKE` power-key and host-power pulses. `power_reply(0x61)` enters `PWR_SETTLE` via `enter()` so `c->since` starts at that state; `plan_sleep()` sets `sleep_end = SHUT_IMMEDIATE` when suspend is disabled; and `EVT_WAKE_REFUSED` stays in the `F3` log only, not in `F6 07` shutdown history. When the host loses its supply (`cut()` / `power_off()`), `c->clock_due` makes the next `announce()` send the `0D` clock frame.

### Host lifecycle phase and bounded host prompt

`power_mgr.c` is the single authority for `c->host_phase` (`HOST_OFF=0`, `HOST_BOOTING=1`, `HOST_PARKED_PA10=2`, `HOST_READY=3`, `HOST_SUSPENDING=4` in `core.h`). `power_host_phase()` derives it from the `Power` state, `pm.rap_closing`, `pm.host_wake_hold` and the one-shot `ready_intent` set by `power_set_ready()` (`announce()`); `c->ready` is only a read-only mirror, true when `phase == HOST_READY`, and is cleared by `power_clear_ready()` on ACC-off, low supply, soft off, `rest()` and `ask_suspend()`. `enter()` and `power_account()` refresh the phase so transitions cannot leave a stale readiness flag.

Out-of-phase `5F`/`61`/`62` host replies have no effect on the power state; they increment the internal `pm.clock_gaps` counter and log `EVT_CLOCK_GAP` (`22`) with the reply byte as `arg` (`core.h`, `power_reply()`). No token is added to the stock wire handshake.

`POLICY_HOST_PROMPT` (`0x80`, bit 7 of the legacy 24-byte `Policy.flags`, opt-in via `F1 01 10 80` or `F1 04`) enables a bounded host-not-ready retry: while `c->acc`, `PWR_RUN` and `!c->ready`, `core_prompt()` (`ev0(c,0x21)`) is sent at most 3 times, never before `T_ALIVE + 2000 ms` and at least 5 s apart, each logged as `EVT_HOST_RESTART` with `arg 0` (prompt, not a restart). The counter resets when the run starts or `power_set_ready()` is called; with bit 7 clear (`PWR_PROF_STOCK` default) nothing is sent.

---

## 3. Retained Accessory Power (RAP) & 2011 Saab 9-5 NG Notes

- When `PowerPolicy` configures `rap_s > 0` (up to `1800 s` = 30 min) and `PWR_FLAG_RAP_CAN_ACC` is clear:
  - After ignition (`PB12`) goes inactive (counted at the first one-second tick after at least 500 ms), the controller enters `IPM_RETAINED_ACCESSORY` while keeping Android (`PB3`/`PB14`), display panel (`PC13`), and audio (`PB6`/`PA13`/`PB13`) operational.
  - Opening the driver door (reported via `F1 06` bit 3 `VEH_DOOR_DRIVER` or a configured `F5 06` CAN rule targeting `CAN_SIG_DOOR_DRIVER`) triggers suspend after `rap_door_grace_ds` (default 0.2 s in profiles).
  - A door already reported open when ACC drops, or reported while the ACC-loss debounce is still running, also ends RAP after `rap_door_grace_ds`; it is not ignored for lacking a second rising edge.
  - Repeated door open/close events cannot extend the shortened deadline.
  - Stale `F1 06` / CAN vehicle states automatically expire after 5 s of silence.
  - Sustained undervoltage overrides RAP and forces `IPM_LOW_BATTERY_SHUTDOWN` **only when `PWR_FLAG_LOW_BATT_DEEP` (bit 5) is set** (`low_ends_run()`, `power_supply()`). With `PWR_PROF_STOCK` (`flags=0`), `c->low` is raised and `low_batt_events` counts the event, but RAP is not overridden and no low-battery latch is set.
- **Vehicles with CAN-box-managed RAP (e.g. Raise CAN-box on 2011 Saab 9-5 NG)**:
  - Some Raise CAN-boxes already hold the physical ACC output wire high after key-off until the driver door opens. Set `PWR_FLAG_RAP_CAN_ACC` (`0x02`) so the MCU does not stack a second RAP delay on top of the CAN-box's retained ACC signal: `rap_s` is then ignored (`power_refresh()`), and `rap_ms` is `F1 acc_grace_s × 1000` when that setting is non-zero, otherwise `T_ACC_KEPT = 1000` ms (**1 s**, not the stock 30 s `T_ACC_OFF`). A parked serial wake is additionally capped at `T_BUS_RUN` (30 s) while this flag is set (`woken()`).
  - No undocumented Saab CAN IDs or payloads are assumed; door state is consumed exclusively from the documented `F1 06` bridge or user-configured `F5 06` rules.

---

## 4. Versioned `PowerPolicy` (36 Bytes, Offset 372 in `Settings`)

All-zero = `PWR_PROF_STOCK` (100% stock-identical). Multi-byte fields are little-endian in `PowerPolicy` and big-endian in `0xF6` status/diagnostics replies.

| Offset | Field | Type / Unit | Range | Default (`0`) |
|---|---|---|---|---|
| `0` | `version` | `u8` | `0` (stock) or `1` | `0` |
| `1` | `profile` | `u8` | `0` STOCK, `1` ECONOMY, `2` BALANCED, `3` FAST_RESUME, `4` CUSTOM | `0` |
| `2` | `flags` | `u8` bitmask | Bit `0` RAP_DOOR, `1` RAP_CAN_ACC, `2` ADAPTIVE_SLEEP (older way to choose sleep mode `4`), `3` SLEEP_ADC, `4` WAKE_LOOP_GUARD, `5` LOW_BATT_DEEP, `6` CRANK_PROTECT, bit `7` reserved (must be `0`) | `0x00` |
| `3` | `sleep_mode` | `u8` | `0` stock (120 s), `1` immediate, `2` fixed time, `3` same as `2`, `4` adaptive | `0` |
| `4..5` | `rap_s` | `u16 LE` (s) | `0..1800` (30 min) | `0` (stock 30 s / `F1` grace) |
| `6` | `rap_door_grace_ds` | `u8` (`0.1 s`) | `0..100` | `0` (`0.1 s`) |
| `7` | `suspend_timeout_s` | `u8` (s) | `0` or `5..180` | `0` (stock `120 s`) |
| `8..9` | `fast_sleep_m` | `u16 LE` (min) | `0..1440` (24 h) | `0` (stock `2 min`) |
| `10` | `max_park_h` | `u8` (hours) | `0..168` (7 days) | `0` (disabled) |
| `11` | `sleep_adc_s` | `u8` (s) | `0` or `5..255` | `0` (15 s if flag set). After a low or failed sample: 1 s |
| `12` | `crank_max_ds` | `u8` (`0.1 s`) | `0` or `5..150`: how long a low supply is ridden out | `0` (`low_debounce_ds`, else `F1` `crank_ds`, else 0.5 s) |
| `13` | `crank_recover_ds` | `u8` (`0.1 s`) | `0` or `2..100` | `0` (stock `1.2 s`) |
| `14` | `crank_max_retries` | `u8` | `0..10` | `0` (disabled) |
| `15` | `wake_limit_cnt` | `u8` | `0` or `2..20` | `0` (5 if flag set) |
| `16` | `wake_window_m` | `u8` (min) | `0..120` | `0` (15 min) |
| `17` | `wake_cooldown_s` | `u8` (s) | `0` or `5..255` | `0` (60 s) |
| `18` | `adc_filter_shift` | `u8` | `0..4` (EMA shift) | `0` (raw) |
| `19` | `low_debounce_ds` | `u8` (`0.1 s`) | `0` or `2..200`. Older name for `crank_max_ds`, used only without it | `0` |
| `20` | `low_hyst_adc` | `u8` (ADC) | `0` or `2..40`, with `low_off` + it <= 140. The recovery threshold is at most `115`, so that a healthy battery (about 136) can end a low supply; not used while the mV limits are set | `0` (stock) |
| `21` | `low_sleep_adc` | `u8` (ADC) | `0` or `40..115`. Three samples in a row at or below it end fast sleep; one healthy sample starts the count again | `0` (about 11.2 V, or the running cut-off if that is higher) |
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

Values that builds before v0.5.0 stored in bytes `31..33` or flag bit `7` had no effect. They are cleared when the settings are loaded, and the rest of the policy stays.

### Battery protection in sleep

- `PWR_FLAG_SLEEP_ADC` is on in every preset except `STOCK`. The unit goes to deep sleep after three low samples in a row. The second and third follow 1 s after the one before.
- Asleep the limit is separate from the running one, which must let the starter pass. `low_sleep_adc` sets it. Without that it is 11.2 V if the supply is calibrated, else reading 127, which is above what `low_sleep_adc` accepts. **127 is about 11.2 V only by the estimate that 12 V reads 136. It was not measured on a unit.**
- Three failed measurements in a row also end sleep (reason `10`), because nothing would protect the battery then. A failed one is never taken for a voltage.
- After a low-battery shutdown the CAN box cannot wake the unit. The ignition can.

What this does not mean:

- The sleep cutoff is read only while the controller is asleep (`supply_asleep()`). During cranking the unit is awake, so the running low-supply threshold (`low_off`, default ADC 64, about 5.6 V by the same estimate, or configured/calibrated limits) and crank ride-through timing (`crank_max_ds`, 3-4 s in the presets) apply instead. An 11.2 V dip while cranking is not treated as the sleep cutoff.
- Three low samples are required, and the second and third follow 1 s after the first; one low or failed sample does not end sleep.
- The running low-supply state (`c->low`) is evaluated from raw PA1 samples against `low_off`/`low_on` with the configured debounce. The EMA-filtered reading (`pm.adc_filt`) is used for the flash-save gate below, trend/adaptive sleep and diagnostics; it is not what starts or ends `c->low`.
- The sleep cutoff is forced to stay at least one ADC step above the running cutoff; `low_sleep_adc` values at or below the running cutoff are ignored.

### Adaptive sleep

Each of these halves `fast_sleep_m`, down to 2 minutes: a supply within 5 readings of the sleep limit or falling when sleep begins; a last drive shorter than 3 minutes; two or more CAN wakes since the ignition was last on. A hot SoC limits it to 10 minutes.

### Adaptive Profiles

| Profile | RAP | Sleep Mode | Fast Sleep | Max Park | Sleep ADC | Crank Window |
|---|---|---|---|---|---|---|
| `0` `STOCK` | 30 s (stock) | Stock (2 min) | 2 min | Off | Off | 0.5 s |
| `1` `ECONOMY` | 60 s (door ends) | Immediate deep | 0 min | Off | N/A (immediate deep) | 3.0 s (4 retries) |
| `2` `BALANCED` | 300 s (5 min, door ends) | Adaptive | 30 min base | 48 h | 15 s | 4.0 s (5 retries) |
| `3` `FAST_RESUME` | 600 s (10 min, door ends) | Fast resume | 120 min | 72 h | 10 s | 4.0 s (5 retries) |
| `4` `CUSTOM` | User-defined | User-defined | User-defined | User-defined | User-defined | User-defined |

---

## 5. Low-Power MCU Operation & N32G031 Hardware Evaluation

- **Implemented**:
  - `slow_down()` switches to 8 MHz HSI, disables PLL, ADC, DMA, USART1/2, TIM3/8, and executes `WFI` between 1 ms SysTick wakes while keeping IWDG (~5 s) fed.
  - In a sleeping tick only the inputs, the state machine and the clock run. Everything else runs about once a second. By the model this takes about 22% of the 8 MHz clock, against 39% in v0.5.0, or 92% there with calibrated limits. The current was not measured.
  - `apply()` caches the last written GPIO/PWM state in `apply_shadow` and only rewrites changed pins and duties; `speed_up()`/`slow_down()` invalidate the cache. `service_tick()` skips `apply()` entirely on quiet slow ticks (`!brd.slow || !core.resting`), `core_tick()` skips the headlight and the non-critical illumination, reverse and handbrake filters while `core.resting` (ACC and supply stay live), and `board_main()` enters `WFI` only when both UARTs, both TX queues and the tick are quiet.
  - Optional low-duty-cycle sleep ADC (`PWR_FLAG_SLEEP_ADC`): enables ADC clock, performs one single-shot `PA1` conversion using `SWSTRRCH` (`EXTRSEL=111`), and immediately disables ADC + gates ADC clock back off—no PLL, no DMA, no Android wake. *(Emulated only; actual N32G031 ADC stabilization time `t_STAB` and divider settling must be verified on physical silicon.)*
  - `PA9` rests low when host supply is off, and PA10's internal pull-up is cleared in dark sleep (restored on exit); `PA14`/`PA15` float Hi-Z by default in `PWR_DEEP` (or `PA14` low if `CAN_FLAG_PA14_LOW_SLEEP` is set).
  - Flash saves are gated by `core_can_save()` — `!c->low`, `!pm.adc_fault`, `!c->in.supply_failed`, the EMA-filtered `pm.adc_filt >= power_eff_low_on(c)` and a fresh sample (`c->now - c->supply_at <= 10 ms`, stamped by `board.c:sample()` and cleared on `slow_down()`) — plus `!brd.slow`, no active infrared/buzzer waveform, and no concurrent trial flash write. In plain terms: the MCU will not start a flash save while the supply is in its low state, the ADC is faulted, the filtered reading is below the recovery threshold `low_on` (default ADC 70; or calibrated `low_rec_mv`), or the sample is older than 10 ms. This protects flash writes from brownout; it does not measure battery current and is not a 12 V / 2 A rule. Before `slow_down()` is entered, `board_main()` promotes `core.dirty` to `brd.save_pending` and calls `flush_settings()` while the fast clock and supply reading are still live; bootloader handover (`handover()`) refuses to save while `brd.slow`. `flash_idle()` feeds IWDG during a slow erase and `flash_wait()` checks `PGERR`/`WRPRTERR`.
  - **All electrical values remain `[pending]`** (IMP-09 bench): RUN/FAST_SLEEP/DEEP_SLEEP current, PA1/PA3 ADC pulse current, PA9/PA10/PA14/PA15 dark-sleep leakage, wake latency, `t_STAB`, IWDG LSI tolerance and flash erase time. No current or silicon timing is claimed.
- **Not enabled by default (requires physical current & wake-latency validation)**:
  - N32G031 `STOP` mode (HSI stopped, LPTIM/RTC/EXTI wake) is **not** enabled by default because IWDG continues running in STOP on N32G031 (~5 s period) and requires bench-verified LPTIM wake + clock recovery without missing ignition edges or triggering watchdog resets.

---

## 6. Persistent Settings Migration

`store.c` uses a 2-page wear-leveled flash log (`0x0800E800`–`0x0800EBFF`, 512 B/page, 496 B max payload); the 2-page trial log is at `0x0800EC00`–`0x0800EFFF` and the stock settings area at `0x0800F000`–`0x0800FFFF` is never written:
- Record size tiers: `228 B` (core+policy), `260 B` (+macros), `348 B` (+CAN), `372 B` (+audio), **`408 B` (+PowerPolicy)**, `412 B` once settings built into an image were applied.
- **Upgrade**: Older 228/260/348/372 B records load cleanly; `power_cfg` is zero-filled (`PWR_PROF_STOCK`).
- **Downgrade**: When `power_cfg` is all-zero (`STOCK`), `store_save()` truncates it and writes a 228–372 B record readable by older builds. The newest short record is also retained on the other page before a long record overwrites it, unless both pages already hold records.
- **Corruption**: Invalid CRC records are ignored. If a stored value is not allowed, only the part it is in returns to its defaults: first the limits that must agree with other settings (`low_hyst_adc` and the mV limits), then the power policy, policy, macros, CAN options or sound options. Two bad parts reset all of these. Learned steering and panel keys are always kept.
- **Page survey cache**: `store.c` keeps a module-level `Pages` cache (`state[]`, `sequence[]`) filled once by `pages_get()`/`survey()` and reused by `store_blank()`, `store_load()` and `store_save()`, instead of re-checking magic, size and CRC-32 of every page on each call. `store_load()` works on a copy so rejected records are marked `PAGE_OTHER` only there; `store_save()` skips the current best record and any kept short record (falling back to the kept short page only when two pages leave no free target), updates the target's state/sequence on success, and invalidates the cache if a flash erase or program fails. `store_invalidate()` lets test harnesses that write settings flash directly force a fresh survey.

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
