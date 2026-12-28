# Agent 2 — System State Machine & Lifecycle Specialist (READ-ONLY audit)

Scope: CURRENT WORKING TREE at `/Users/nicolaskheirallah/Documents/GitHub/OpenFYT-MCU` (uncommitted changes to `core.c/.h`, `power_mgr.c/.h`, `board.c`, `core_test.c`, plus untracked `DrivingStateBridge.java`, `StockMcu.java`, `StockMcuScreen.java`, `docs/audit/engineering-audit-2026-12-27.md`). No production file was modified. `docs/audit/engineering-audit-2026-12-27.md` was used only as historical context; all line numbers and claims below were verified against the current tree.

---

## 1. Complete state / enum / flag inventory (exact file:line)

### 1.1 Target N32G031 — `target/n32g031/app/core.h`

| Symbol / field | Line | Values / bits |
|---|---|---|
| Buffer/queue limits | 10 | `KEYS=18, CHANNELS=6, PANEL_ROWS=2, PANEL_KEYS=14, MACROS=8, CAN_RULES=6, CAN_FILTERS=8, BAUD_QUEUE=4, FRAME_MAX=300, TX_SIZE=1024, BUS_SIZE=512, BUS_RX_SIZE=264, EVENTS_MAX=24, SOURCE_NONE=0x0E` |
| Supply thresholds | 13 | `SUPPLY_LOW=64, SUPPLY_OK=70, SUPPLY_LOW_MAX=105, SUPPLY_OK_MAX=115` |
| `Policy` struct | 16-36 | 24 bytes; `flags` at 28 |
| `Policy.flags` bitmask (duplicated as `POLICY_*` at core.h:183) | 28 / 183 | bit0 `POLICY_GAMMA=1`, bit1 `POLICY_CRANK_MUTE=2`, bit2 `POLICY_HW_RECOVERY=4`, bit3 `POLICY_BUS_CHECK=8`, bit4 `POLICY_AMP_ALWAYS_ON=16`, bit5 `POLICY_REV_MUTE=32`, bit6 `POLICY_DBL_DELAY=64` |
| `Macro` trigger enum | 41 | `TRIGGER_SHORT=1, TRIGGER_LONG=2, TRIGGER_DOUBLE=3` |
| `Macro` action enum | 42 | `MACRO_NONE=0, MACRO_MUTE=1, MACRO_FAN=2, MACRO_BACKLIGHT=3, MACRO_INFRARED=4, MACRO_IGNORE=5, MACRO_REMAP=6` |
| `GAIN_SLOTS` | 45 | 7 |
| `AudioOptions.flags` | 59 | `AUDIO_KEEP_BEEP=1, AUDIO_BEEP_LONG=2, AUDIO_BEEP_WARN=4, AUDIO_BEEP_IS_OFF=8` (bit3 is remembered state, not an option) |
| CAN framing profiles | 62-66 | `CAN_PROF_AUTO=0, 2E=1, 5AA5=2, AA55_LT=3, AA55_TL=4, 55AA_LT=5, 55AA_TL=6, FD=7, RAW=8, SLCAN=9, A55A=10, STX_ETX=11, BIN_CAN=12, CAN_PROF_MAX=12` |
| CAN UART modes | 67 | `CAN_UART_8N1=0, 8E1=1, 8O1=2, 8N2=3` |
| `CanConfig.flags` bitmask | 68-71 | `PA14_LOW_SLEEP=1, AUTO_BAUD=2, LIVENESS_REINIT=4, PDC_BEEP=8, WAKE_EXTI=16, STUCK_KEY=32, CAN_FLAGS_ALL=63` |
| `CAN_SIG_*` rule targets | 72 | `NONE=0, REVERSE=1, ILLUM=2, HANDBRAKE=3, DOOR_DRIVER=4, SWC=5, PDC=6` |
| `CAN_FILT_*` shaping actions | 73 | `NONE=0, PRIORITY=1, DEDUP=2, DROP=3` |
| `VEH_*` host bridge flags (`F1 06`) | 74 | `VEH_NIGHT=1, VEH_REVERSE=2, VEH_HANDBRAKE=4, VEH_DOOR_DRIVER=8, VEH_MOVING=16, VEH_ACC=32` (32 reserved, never read) |
| `LINE_*` option bits (`0A`/`0C`) | 126, 128 | `LINE_AMP=1, LINE_ANTENNA=2, LINE_HANDBRAKE=0x10, LINES=0x13`; `LINE_STEER_OPT=0x40` |
| `Inputs` | 136-145 | `acc, reverse, handbrake, illumination, indicators (PF6/PF7 bits 0..1), host_wake, bus_wake, supply_sampled, supply_failed, supply, light, panel[2], knob, steering[6]` |
| `Pin` enum | 147 | `PIN_LOW=0, PIN_HIGH=1, PIN_RELEASED=2` |
| `Outputs` | 148-160 | Pins: `supply, host_power, power_key, camera, unmute, panel, acc_out, fan, gain0, gain1, antenna, amp, mute`; bools `beep, sleep, bootloader, save`; `backlight, color[3], baud, bus_uart_mode, bus_pa14_low_sleep, bus_wake_exti, sleep_adc_s, infrared` |
| `Health` | 163-174 | `reset_cause` (1 power,2 watchdog,3 software,4 unknown), `storage`, `boots`, `faults`, `stack_free`, `bus_errors`, `fault_pc/lr/sp`, `reset_flags`, `fault_ipsr`, `image_id`, UART error counters, `bus_dma_hwm`, `bus_hw_baud`, `bus_tx_on` |
| `EventLog` + `EVT_*` | 176-182 | `EVT_BOOT=1, ACC_ON=2, ACC_OFF=3, LOW_VOLT=4, SLEEP=5, WAKE=6, HOST_RESTART=7, FAN_ON=8, FAN_OFF=9, BOOTLOADER=10, BUS_ERR=11, CRANK_MUTE=12, AMP=13, MUTE=14, OVERTEMP=15, BUS_LOST=16, BUS_BAUD=17, BUS_DROP=18, BUS_BAD=19, DEEP=20, WAKE_REFUSED=21` |
| **`Power` enum (11 wire states)** | 185-187 | `PWR_OFF=0, PWR_SUPPLY=1, PWR_HOST=2, PWR_RUN=3, PWR_ASK=4, PWR_CONFIRM=5, PWR_SETTLE=6, PWR_SUSPEND=7, PWR_SLEEP=8, PWR_DEEP=9, PWR_WAKE=10` |
| `Debounce`, `Press` | 189-190 | `{raw,stable,age}`, `{key,sent,held,repeats}` |
| `TRACE_*` signals | 193-199 | `TRACE_MAX=40`; levels `0..19` (`POWER,ACC,LOW,CRANK,REVERSE,READY,SOURCE,CALL,USER_MUTE,CAUSES,MORE,PB6,PA13,PA13_CAUSE,AMP_STATE,PB13,GAIN,BUZZER,SIGNALS`); commands `TRACE_AMP_REQUEST=32, TRACE_AMP_BLOCKED=33` |
| `AudioLog` | 200-209 | `trace_at[40], trace_sig[40], trace_val[40], amp_ms, muted_at, longest_mute, traced, amp_starts/stops/blocked, crank_mutes, gain_changes, level[19], supply_min, supply_amp, primed, muted_up` |
| `QUIET_*` mute causes (10) | 211 | `QUIET_NONE=0, DEBUG=1, POWER=2, HOST=3, START=4, TEMP=5, SOURCE=6, PULSE=7, REVERSE=8, DIP=9` — **`QUIET_REVERSE=8` is never assigned in target code** |
| `AMP_*` derived amplifier states (6) | 212 | `AMP_IS_OFF=0, AMP_PENDING=1, AMP_WARMING=2, AMP_IS_ON=3, AMP_STOPPING=4, AMP_INHIBITED=5` |
| `MORE_*` mute details | 214 | `MORE_GAIN=1, MORE_SOURCE=2, MORE_REVERSE_LAG=4, MORE_BUZZER=8` |
| `IPM_STATES` | 216 | 11 |
| `PowerLimits` | 218-225 | `low_ms, ok_ms, rap_ms, door_ms, suspend_ms, low_off, low_on, sleep_low, sample_s, rap_on` |
| `PowerState` | 226-247 | `logical, prev_logical, last_wake_reason, last_shutdown_reason, shut_reason, sleep_end, adc_filt, adc_min, adc_max, crank_min_adc, trend_ref, adc_zero_streak, crank_win_cnt, wake_win_cnt, park_wakes, wake_locks, host_wakes, sleep_bad, trend, adc_primed, adc_fault, crank_active, low_batt_latched, cal_armed, rap_closing, bus_run, host_wake_hold, adc_fault_cnt, low_batt_events, ig_transitions, door_events, crank_count/last_ms/max_ms, suspend_ack_ms, suspend_failed_cnt, unexpected_wakes, wake_loop_trips, park_total_s, last_run_s, sleep_ms, ask_at, sec_at, run_start_at, trend_at, crank_start_at, crank_win_at, wake_win_at, wake_lock_until, cal_arm_at, state_sec[11]` |
| `Core` hot state bools | 249-256 | `acc, low, ready, soft, alive, reverse, muted, user_muted, silent, host_silent, sound_due, dipped, amp_due, amp_want, amp_explicit_off, amp_session, panel_on, panel_host, panel_keep, panel_ending, resuming, dirty, reboot, call, handbrake`; `source, mute_reason` |
| `Core` other state bools/flags | 289-306 | `reverse_shown, reverse_due, started, beep_off, rtc_set, rtc_due, crank_mute_logged, cam_host, camera, panel_low, greeted, host_back, crank_held, learning, panel_learning, baud_hold (volatile), bus_resync, bus_clear, steady, temp_seen, fan_auto, bus_fe_logged, bus_drop_logged, bus_bad_logged, bus_baud_mismatch, bus_lost, bus_ever_rx, bus_ack_due, bus_probe_queried, bus_has_filters, bus_has_rules, bus_lb_active, veh_host_valid, can_reverse, can_night, can_handbrake, can_handbrake_valid, can_door_driver, can_door_prev, can_swc_latched, resting, booted, saved, save_outstanding, click_pending, overtemp, started_long, amp_off_host, lagging, confirm_armed, confirm_request, mute_kept, warm, scheduled_light, camera_power_off, acc_hold_mute, acc_loss_ticks, acc_hold_ms, camera_ticks, illumination_filter, acc_filter, reverse_filter, brake_filter, steer_filter, panel_filter[2], light_filter, press` |
| `bus_probe_state` | 287 | uint8 `0=idle, 1=probing, 2=locked, 3=failed` (4 states encoded as scalar) |
| `HEARD_*` flags | 332 | `HEARD_UP=1, HEARD_INIT=2, HEARD_STATE=4, HEARD_SETTING=8, HEARD_OTHER=16` |

### 1.2 Target — `core_internal.h`, `power_mgr.h`, `power_mgr.c`, `audio.h`, `trial.h`

| Symbol | Line | Values |
|---|---|---|
| `NONE`, `IDLE` | core_internal.h:15 | both `0xFF` (different semantic domains share one constant) |
| Timing constants | core_internal.h:18-36 | `T_ACC=20, T_ACC_LOST=500, T_REVERSE=5, T_REVERSE_SHOWN=2500, T_BRAKE=50, T_MUTE_PIN=10055, T_SOUND=3000, T_AMP_FREE=4500, T_AMP_OFF=90, T_SOUND_BACK=3900, T_SOUND_REVERSE=900, T_SUPPLY_COLD=200, T_SUPPLY_CUT=5000, T_HOST=1000, T_KEY=800, T_ALIVE=7100, CYCLE_LIMIT=10, T_ACC_OFF=30000, T_OFF_SOON=1400, T_ASK_LIMIT=120000, T_REMIND=3000, T_CONFIRM_LIMIT=125000, T_SUSPEND=5100, T_SUSPEND_OFF=100, T_DEEP_OFF=11850, T_FIRST=85, T_OFF_NOTICE=3090, T_DEEP=120000, T_KEY_COLD=250, T_KEY_WARM=2250, T_KEY_LOW=300, T_UNMUTE=900, T_TEMP_MUTE=2900, T_TEMP_SOUND=2050, T_PANEL=880, T_PANEL_AGAIN=1230, T_PANEL_OFF=1100, T_SHUTDOWN=1000, T_BEEP=60, T_RADIO=112, T_RADIO_MUTE=1910, T_IDLE_FIRST=1314, T_IDLE_NEXT=1000, T_RADIO_NEXT=910, T_LOW_LEAST=1110, T_BEEP_AGAIN=100, T_GLITCH=5, T_CRANK_HOLD=300, T_BEAT=500, T_COLOR=100, T_STEER=30, T_PRESS=40, T_PANEL_KEY=25, T_LOW=500, T_OK=1200, T_SAVE=2000, T_BUS_FLUSH=6, T_SAVE_GAP=10000, SAVE_RETRIES=3, T_LIGHT=100, LIGHT_NIGHT=116, LIGHT_DAY=140, BUS_BATCH=21, BUS_BACKLOG=128, BUS_TX_LIMIT=896, T_FRAME=100` |
| `power_running()` | core_internal.h:44 | `c->power >= PWR_RUN && c->power <= PWR_SETTLE` — **excludes `PWR_SUSPEND`** |
| `AMP_HOST/ON/POWER` | core_internal.h:53 | `0,1,2` — `EVT_AMP` argument |
| `PWR_PROTO_VER/POLICY_VER/HIST_MAX/REPLY_MAX` | power_mgr.h:10 | `1,1,8,80` |
| **`IPM_*` logical states (11)** | power_mgr.h:13-25 | `IPM_OFF=0, IPM_STARTING=1, IPM_RUNNING=2, IPM_CRANKING=3, IPM_RETAINED_ACCESSORY=4, IPM_SUSPEND_PENDING=5, IPM_FAST_SLEEP=6, IPM_DEEP_SLEEP=7, IPM_LOW_BATTERY_SHUTDOWN=8, IPM_WAKE=9, IPM_FAULT_RECOVERY=10` |
| `PWR_PROF_*` | power_mgr.h:28-35 | `STOCK=0, ECONOMY=1, BALANCED=2, FAST_RESUME=3, CUSTOM=4, MAX=4` |
| `SLEEP_MODE_*` | power_mgr.h:38-45 | `STOCK=0, IMMEDIATE=1, FAST_RESUME=2, TIMED_DEEP=3 (alias of 2), ADAPTIVE=4, MAX=4` |
| `PWR_FLAG_*` | power_mgr.h:49-58 | `RAP_DOOR=1<<0, RAP_CAN_ACC=1<<1, ADAPTIVE_SLEEP=1<<2, SLEEP_ADC=1<<3, WAKE_LOOP_GUARD=1<<4, LOW_BATT_DEEP=1<<5, CRANK_PROTECT=1<<6, CAN_WAKE_VALID=1<<7 (invalid, tidied away at core.c:23)` |
| `PWR_CAL_VALID` | power_mgr.h:61 | `1<<0` |
| `WAKE_*` reasons | power_mgr.h:64-67 | `NONE=0, POWER_ON=1, IGNITION=2, CAN_VALID=3, WATCHDOG=4, HOST_SERIAL=5` |
| `SHUT_*` reasons | power_mgr.h:68-73 | `NONE=0, ACC_TIMEOUT=1, RAP_DOOR=2, IMMEDIATE=3, FAST_SLEEP_EXP=4, MAX_PARK=5, LOW_BATT=6, ANDROID_TIMEOUT=7, HOST_SOFT=8, WAKE_LOOP=9, FAULT=10` |
| `PWR_HIST_*` | power_mgr.h:74 | `WAKE=1, SHUT=2` |
| `F6_ERR_*` | power_mgr.h:77-80 | `LEN=1, RANGE=2, ARM=3, MOVING=4, UNCAL=5` |
| `PWR_CAP_*` | power_mgr.h:83-92 | `RAP=1<<0, PROFILES=1<<1, CALIBRATION=1<<2, SLEEP_ADC=1<<3, WAKE_GUARD=1<<4, CRANK_STATS=1<<5, ADAPTIVE=1<<6, HISTORY=1<<7` |
| `power_table_held()` | power_mgr.h:122 | `c->pm.host_wake_hold` (stock PA10 two-stage gate) |
| IPM constants | power_mgr.c:5-16 | `T_BUS_RUN=30000, T_ACC_KEPT=1000, T_SLEEP_RECHECK_S=1, SLEEP_BAD_MAX=3, T_TREND=5000, T_CRANK_WINDOW=60000, T_CAL_ARM=5000, ADC_STUCK=50, SLEEP_LOW=127, SLEEP_LOW_MV=11200, SLEEP_WEAK=5, SLEEP_DEFAULT_M=30, WAKE_LOCK_DOUBLINGS=6` |
| `F6 0A` sub-states | power_mgr.c:621 | `ARM=0, COMMIT=1, CLEAR=2` |
| `TrialState` | trial.h:36 | `TRIAL_NEW=0, TRIAL_PASSED=1, TRIAL_RETRY=2`; `TRIAL_HANDOVER=1, TRIAL_PROMPT=2` (trial.h:34) |

### 1.3 Prototype reference / specification models (divergences noted)

| Module | States / events / flags | Exact location |
|---|---|---|
| `prototype/include/model.h` | `Phase {OFF,ACTIVE,GRACE,SLEEPING}`, `Event {IGNITION_ON,IGNITION_OFF,ADVANCE}`, `ModelResult {OK,BAD_STATE,BAD_INPUT,TIME_OVERFLOW,COUNTER_FULL}` | model.h:6,7,29-31 |
| `prototype/src/model.c` | 4-phase deterministic state+remaining_ms, 64-bit ms, transaction-like `model_try` (validates before mutating, atomic on error) | model.c:19-82 |
| `prototype/runtime/supervisor.h` | `SupPhase {OFF,BOOT,ACTIVE,GRACE,PENDING,SLEEP,RESUME,DEGRADED}` (8), `SupInput {TICK,ON,OFF_INPUT,READY,HOST_RESTART,ACK}` (6), `SupResult {OK,IGNORED,STALE,BAD_INPUT,CLOCK_GAP}` (5), `SupCause {START,READY,HOST_LOST,ACC_LOST,CANCEL,REQUEST,ACK,WAKE,TIMEOUT,EXPIRED,EXHAUSTED}` (11), `SUP_HISTORY=16` | supervisor.h:6-20,30 |
| `prototype/runtime/supervisor.c` | Monotonic 32-bit tick with `delta>INT32_MAX → SUP_CLOCK_GAP`; token/session matching on READY/ACK; explicit `SUP_DEGRADED` | supervisor.c:49-57,65-80,82-120 |
| `prototype/runtime/policy.h/.c` | `PolicyStatus` 11 outcomes (`OK,EMPTY,RECOVERED,SUSPECT,UNCOMMITTED,DAMAGED,UNKNOWN,CONFLICT,IO,INVALID,EXHAUSTED`), 2 slots × 8 words, CRC-32, `POLICY_VERSION=2` | policy.h:9,17-29; policy.c:6-9 |
| `prototype/runtime/controller.h/.c` | `Retained` (boots/phase + inverted copies), `ResetEvidence`, `Controller` with filtered ignition + LNK-001 link parser | controller.h:9-25; controller.c:14-91 |
| Scenario harness | `phases[11]` = Power names, `ipm_names[11]` = IPM names, `names[15]` = output pin names; commands `send/expect/trace/acc/reverse/host/can/can_err/panel/light/knob/supply/bus_wake/reset` | scenario.c:8-12,120-223 |
| Spec documents | `specifications/head-unit.md:63-74` state/event table; `docs/power-management.md:25-68` IPM state diagram + priority list; `docs/protocol.md:48,190-198,225-247,304,325,333` wire state bitmaps | — |

### 1.4 Duplicated / conflicting state representations

1. `Policy.flags` bit positions (core.h:28) duplicated as `POLICY_*` bit values (core.h:183) and validated with the OR-mask at core.c:45. Two sources of truth for the same bit numbering.
2. `Power` (11 wire states, core.h:185) vs `IPM_*` (11 logical states, power_mgr.h:13). `logical_state()` (power_mgr.c:529-541) is a many-to-one projection: `PWR_SUPPLY`/`PWR_HOST`→`IPM_STARTING`; `PWR_ASK`/`CONFIRM`/`SETTLE`/`SUSPEND`→`IPM_SUSPEND_PENDING`; `PWR_SLEEP`→`IPM_FAST_SLEEP`; `PWR_DEEP`→`IPM_DEEP_SLEEP`; `PWR_WAKE`→`IPM_WAKE`. Overlays (`crank_active`, `low_batt_latched`, `rap`, `wake_lock_until`) preempt `names[c->power]`, so `IPM_*` is not a total order and cannot identify the wire phase.
3. `c->ready` (core.h:253), `pm->host_wake_hold` (core.h:239), `c->alive` (core.h:253), `c->resuming` (core.h:254), `c->muted` (core.h:253), `c->soft`/`c->soft_at` (core.h:253,265) are six overlapping "host up / sound may play" indicators with different set/clear sites across `core.c` and `power_mgr.c`.
4. `mute_reason` bitmask (`docs/protocol.md:190`, core.c:2022-2024), `quiet_why`/`QUIET_*` cause tag (`docs/protocol.md:197`), `mute_more`/`MORE_*` (core.c:2017), `host_silent`, `sound_due`, `silent`, `dipped`, `lagging` all encode why PA13/PB6 are silent. `QUIET_REVERSE` is dead.
5. Four separate reason fields in `PowerState`: `last_wake_reason`, `last_shutdown_reason`, `shut_reason`, `sleep_end` (core.h:229-231), updated at different sites (power_mgr.c:291-311, 313, 371, 476, 507-508, 525).
6. `c->panel_host` is both a *derived* value (`panel_request(c)` via `panel_refresh`, core.c:206-212) and a *direct host command* (`01 00 C6/C7`, core.c:663), plus `c->panel_keep` (mode) and `c->panel_on` (output state).
7. `c->out.baud` written by `outputs()` (core.c:2083-2085), `enqueue_baud()` (core.c:1051), `bus_probe_next()` (core.c:1834); `s->baud[3]` is the persisted copy.
8. `NONE=0xFF` and `IDLE=0xFF` (core_internal.h:15) share the same numeric sentinel for learned-key/steering-filter and panel-filter idle respectively.
9. `SLEEP_MODE_TIMED_DEEP=3` is an alias of `SLEEP_MODE_FAST_RESUME=2` (power_mgr.h:37-45); kept only for stored settings.
10. `Core` tracks derived amplifier state (`AMP_*`, audio.c:34-53) with different gates than `outputs()` uses to start the amp (core.c:1996-1999).

---

## 2. Complete transition matrix (target `Power` wire states)

Entry/exit helpers: `enter(c,p)` sets `c->power=p; c->since=c->now` (power_mgr.c:271); `rest(c)` (258-270) clears `alive,ready,soft,reboot,learning,panel_learning,host_wake_hold,camera_ticks,camera_power_off,panel_host,cam_host,camera,crank_mute_logged,host_back,soft_at,temp_mute_until,amp_on_at,amp_off_until,muted,user_muted,mute_kept,lagging,resuming,heartbeat,call,radio_at,idle_at,crank_at,crank_held,amp_warm,gain_from,gain_until,source_until,reverse_until,mute_more`; sets `mute_reason=0x41`, `out.unmute=PIN_LOW`, `silence(QUIET_POWER)`, `amp_off()`, `warm=false`, `source=SOURCE_NONE` if nonzero, and `amp_drive(false,AMP_POWER)` if `out.amp!=PIN_RELEASED`. `cut(wait)` = `rest` + `source=SOURCE_NONE` + `rtc_due` if `rtc_set` + `amp_explicit_off=false` + `power_key=PIN_HIGH`, `camera/supply/host_power=PIN_LOW`, `enter(PWR_OFF)`, `c->wait=wait`.

| From | Event / condition | To | Entry / exit actions | Timing & source |
|---|---|---|---|---|
| — (boot) | `core_init` → `power_init` | `PWR_OFF` | `cut(T_SUPPLY_COLD=200)`; `pm.shut_reason=SHUT_ACC_TIMEOUT`, `pm.adc_min=pm.crank_min_adc=NONE`, `power_refresh`, `off_limit=lim.rap_ms` | core.c:2238-2262; power_mgr.c:495-502 |
| `PWR_OFF` | `age(since)>=wait` | `PWR_SUPPLY` | `out.supply=PIN_HIGH; enter()` | 200 ms cold / 1000 ms soft / 5000 ms reboot; power_mgr.c:462-464 |
| `PWR_SUPPLY` | `age(since)>=T_HOST` | `PWR_HOST` | `out.host_power=PIN_HIGH; enter()` | 1000 ms; power_mgr.c:465-467 |
| `PWR_HOST` | `age(since)>=T_KEY` | `PWR_RUN` | `run()`: `panel_wait=(PWR_HOST&&started)?T_PANEL_AGAIN:T_PANEL`; `enter`; `alive_since=off_since=panel_at=now`; `alive=host_back=false`; `power_key=PIN_RELEASED`; `second_at=now`; at `age>=T_FIRST=85` (once): `started=true; power_key=PIN_HIGH; ev0(0x61)` | 800 ms + 85 ms; power_mgr.c:326-330,417-420,468 |
| `PWR_RUN` (ACC on) | `heartbeat!=NONE && age(heartbeat_at)>=heartbeat*1000+T_BEAT` | `PWR_RUN` (reboot armed) | `heartbeat=NONE; ask_reboot()` → `reboot=true; reboot_at=now; amp_off()` | n s + 500 ms; core.c:519-521, power_mgr.c:421 |
| `PWR_RUN` (reboot armed) | `reboot && age(reboot_at)>=amp_hold(c,T_SHUTDOWN)` | `PWR_OFF` | `panel_refresh; ev0(0); if(!panel_keep){panel_on=false; out.panel=PIN_LOW}; cut(5000)` | ≥1000 ms + 5000 ms; power_mgr.c:422-426 |
| `PWR_RUN` (ACC on) | `!alive && !low && age(alive_since)>=T_ALIVE && cycles<10 && !steady` | `PWR_OFF` | `++cycles; EVT_HOST_RESTART(cycles); cut(5000)` | 7100 ms, ≤10 cycles; power_mgr.c:436-438 |
| `PWR_RUN` (ACC off) | `age(off_since)==T_OFF_NOTICE && !power_rap_keep_on` | `PWR_RUN` | `antenna(false); ev0(0)` | 3090 ms; power_mgr.c:441 |
| `PWR_RUN` (ACC off / RAP expiry / `low_ends_run`) | `age(off_since)>=off_limit \|\| low_ends_run` | `PWR_RUN` (RAP closing) or `PWR_ASK` | `ask_suspend()`: if `power_rap_keep_on && out.amp==PIN_HIGH` → `pm.rap_closing=true; out.unmute=PIN_LOW; silence(QUIET_POWER)` (stay `PWR_RUN`, 1 tick retry); if `rap_closing && amp==HIGH` stay `PWR_RUN`; else mute, panel down, `ready=false`, `heartbeat=NONE`, `acc_out=PIN_LOW`, `ev0(0)`, `ev(0x89,0x53)`, `amp_off`, `amp_drive(false,AMP_POWER)`, `antenna(false)`, `enter(PWR_ASK)`, `ask_at=learn_at=now`, `learning=false`, `shut_reason=SHUT_LOW_BATT` if low/latched | RAP `lim.rap_ms` / 30 s / door grace / `7F` / low latch; power_mgr.c:394-406,442 |
| `PWR_ASK` | `01 AA 5F` | `PWR_CONFIRM` | `power_reply`: `suspend_ack_ms=age(since)`; `event(0xFC,0xCF,1); ev(0x89,0x54); enter(PWR_CONFIRM); learn_at=now` | power_mgr.c:486-491 |
| `PWR_CONFIRM` | `01 AA 61` | `PWR_SETTLE` | `c->power=PWR_SETTLE` **without `enter()`** (`c->since` stays at CONFIRM entry — see SM-01) | power_mgr.c:492 |
| `PWR_SETTLE` | `01 AA 62` | `PWR_SUSPEND` | `enter(PWR_SUSPEND)` | power_mgr.c:493 |
| `PWR_ASK`/`CONFIRM`/`SETTLE` | `c->acc && !(low && low_batt_latched)` | `PWR_WAKE` | `suspending`: if `asked` (`PWR_ASK`) `event(0xFC,0xCF,1); ev(0x89,0x54)`; `resume(T_KEY_WARM=2250)` → `started=true; power_key=PIN_HIGH; enter(PWR_WAKE); wait=2250` | power_mgr.c:445-450,332-335 |
| `PWR_ASK`/`CONFIRM`/`SETTLE` | `!suspend_left(c)` | `PWR_SLEEP` | `suspend_failed_cnt++`; if asked `event(0xFC,0xCF,0)`; `fall_asleep(SHUT_ANDROID_TIMEOUT, off=true)` → `rest`, `panel_on=panel_ending=false`, `bus_ack_due=false`, `enter(PWR_SLEEP)`, release panel/acc/fan/gain/antenna/amp, `host_power=PIN_LOW`, `out.sleep=true`, `plan_sleep()`, `power_off()`, `EVT_SLEEP(7)` | stock: 120 s ask + 125 s confirm/settle (see SM-01); configured: `suspend_timeout_s` for whole exchange; power_mgr.c:412-416,450-457,315-325 |
| `PWR_ASK`/`CONFIRM`/`SETTLE` | reminder `age(learn_at)>=(1000 if ASK else T_REMIND=3000)` | same | `learn_at=now; ev(0x89, asked?0x53:(SETTLE?0x55:0x54))` | power_mgr.c:455-457 |
| `PWR_SUSPEND` | `c->acc \|\| age(since)>=(suspends(c)?T_SUSPEND:T_SUSPEND_OFF)` | `PWR_SLEEP` | `fall_asleep(pm.shut_reason, off=!c->acc && (sleep_mode==IMMEDIATE \|\| low_batt_latched))` | 5100 ms suspend / 100 ms full-off; power_mgr.c:471-474 |
| `PWR_SLEEP` | `woken()` true: `c->acc` (settled), or `in.host_wake` (`suspends` + PA10), or `in.bus_wake && CAN_FLAG_WAKE_EXTI`; guarded by `parked_wake_allowed` | `PWR_WAKE` | `woken`: `cycles=0; out.sleep=false; camera=fan=PIN_HIGH; panel=acc_out=PIN_LOW; temp_seen=false; fan_auto=true; off_limit=lim.rap_ms; shut_reason=SHUT_ACC_TIMEOUT; bus_run=parked; host_wake_hold=host`; if parked `off_limit=min(off_limit,T_BUS_RUN)` or `RAP_CAN_ACC`, `park_wakes++`; `last_wake_reason=host?5:parked?3:2`; `bus_rearm`; `antenna=amp=PIN_LOW`; `resume(T_KEY_COLD=250)`; `EVT_WAKE` | 250 ms lead; power_mgr.c:361-393 |
| `PWR_SLEEP` | 11th PA10 wake while parked | `PWR_DEEP` | `power_off()` (`supply=power_key=PIN_LOW; power=PWR_DEEP`, no `enter`), `went_down(EVT_WAKE_REFUSED,SHUT_WAKE_LOOP)` | power_mgr.c:370-372 |
| `PWR_SLEEP` | `!woken && !left_of(since,sleep_ms)` | `PWR_DEEP` | `power_off(); went_down(EVT_DEEP,pm.sleep_end)` | `plan_sleep`: stock 120 s (`T_DEEP`), immediate 0, fixed/adaptive `fast_sleep_m`/`max_park_h`, or `T_DEEP_OFF=11850` when `!suspends`; power_mgr.c:291-307,475-477 |
| `PWR_DEEP` | `woken(c,100)` true (ACC settled, or bus_wake+WAKE_EXTI; low-batt latch blocks serial wake) | `PWR_WAKE` | same `woken` actions, lead=100 ms | power_mgr.c:478 |
| `PWR_WAKE` | `age(since)==wait && out.supply==PIN_HIGH` | same | `out.power_key=PIN_LOW` | lead +0; power_mgr.c:480 |
| `PWR_WAKE` | `age(since)==wait+100` | same | `out.host_power=out.supply=PIN_HIGH` | lead +100 ms; power_mgr.c:481 |
| `PWR_WAKE` | `age(since)>=wait+T_KEY_LOW(300)` | `PWR_RUN` | `run(); out.power_key=PIN_HIGH` | lead +300 ms (350/550/2350/2550 ms); power_mgr.c:482 |

**Logical `IPM_*` overlay mapping** (`logical_state`, power_mgr.c:529-541, evaluated every tick in `power_account` after `power_step`):
1. `c->low ? (flags & PWR_FLAG_LOW_BATT_DEEP) : (low_batt_latched && !(up && c->acc))` → `IPM_LOW_BATTERY_SHUTDOWN(8)`.
2. `wake_lock_until || (power==PWR_OFF && cycles)` → `IPM_FAULT_RECOVERY(10)`.
3. `up && crank_active` → `IPM_CRANKING(3)`.
4. `up && !c->acc` → `IPM_RETAINED_ACCESSORY(4)`.
5. Else `names[c->power]` (`PWR_OFF→0, SUPPLY/HOST→1, RUN→2, ASK/CONFIRM/SETTLE/SUSPEND→5, SLEEP→6, DEEP→7, WAKE→9`).

---

## 3. Mermaid diagrams (text)

### 3.1 Wire-level `Power` state machine

```mermaid
stateDiagram-v2
    [*] --> PWR_OFF : core_init / power_init / cut(wait)
    PWR_OFF --> PWR_SUPPLY : age>=wait (200 cold / 1000 soft / 5000 reboot); supply=HIGH
    PWR_SUPPLY --> PWR_HOST : age>=1000; host_power=HIGH
    PWR_HOST --> PWR_RUN : age>=800; run(); +85ms power_key=HIGH
    PWR_RUN --> PWR_OFF : reboot after amp_hold(1000) / silent host 7100ms x<=10 / soft off 1000ms; cut(5000)
    PWR_RUN --> PWR_RUN : RAP closing (wait amp off) / antenna off at 3090ms / heartbeat armed
    PWR_RUN --> PWR_ASK : age(off_since)>=off_limit or low_ends_run; ask_suspend()
    PWR_ASK --> PWR_CONFIRM : 01 AA 5F
    PWR_CONFIRM --> PWR_SETTLE : 01 AA 61 (since NOT updated)
    PWR_SETTLE --> PWR_SUSPEND : 01 AA 62
    PWR_ASK --> PWR_WAKE : ACC on; resume(2250)
    PWR_CONFIRM --> PWR_WAKE : ACC on; resume(2250)
    PWR_SETTLE --> PWR_WAKE : ACC on; resume(2250)
    PWR_ASK --> PWR_SLEEP : suspend_left()==0; EVT_WAKE_REFUSED(0); fall_asleep(SHUT_ANDROID_TIMEOUT,off)
    PWR_CONFIRM --> PWR_SLEEP : suspend_left()==0; fall_asleep(SHUT_ANDROID_TIMEOUT,off)
    PWR_SETTLE --> PWR_SLEEP : suspend_left()==0; fall_asleep(SHUT_ANDROID_TIMEOUT,off)
    PWR_SUSPEND --> PWR_SLEEP : ACC on or 5100ms / 100ms; fall_asleep(shut_reason)
    PWR_SLEEP --> PWR_WAKE : woken() (ACC / PA10 host / CAN EXTI); resume(250)
    PWR_SLEEP --> PWR_DEEP : sleep_ms elapsed or 11th PA10 wake; power_off()
    PWR_DEEP --> PWR_WAKE : woken() (ACC / CAN EXTI); resume(100)
    PWR_WAKE --> PWR_RUN : age>=wait+300; run(); power_key=HIGH
```

### 3.2 Logical `IPM_*` overlay

```mermaid
stateDiagram-v2
    [*] --> IPM_OFF
    IPM_OFF --> IPM_STARTING : supply timer elapsed
    IPM_STARTING --> IPM_RUNNING : host boot complete
    IPM_RUNNING --> IPM_CRANKING : crank_active (CRANK_PROTECT + dip)
    IPM_CRANKING --> IPM_RUNNING : supply >= low_on / crank_end
    IPM_RUNNING --> IPM_RETAINED_ACCESSORY : c->acc false in PWR_RUN
    IPM_RETAINED_ACCESSORY --> IPM_RUNNING : c->acc true
    IPM_RUNNING --> IPM_SUSPEND_PENDING : PWR_ASK..PWR_SUSPEND
    IPM_RETAINED_ACCESSORY --> IPM_SUSPEND_PENDING : RAP / door / 7F / low_ends_run
    IPM_SUSPEND_PENDING --> IPM_WAKE : ACC on in PWR_ASK/CONFIRM/SETTLE
    IPM_SUSPEND_PENDING --> IPM_FAST_SLEEP : fall_asleep(suspends)
    IPM_SUSPEND_PENDING --> IPM_DEEP_SLEEP : fall_asleep(off=true)
    IPM_FAST_SLEEP --> IPM_WAKE : woken()
    IPM_FAST_SLEEP --> IPM_DEEP_SLEEP : sleep_ms / max_park / 3 low or failed ADC samples
    IPM_DEEP_SLEEP --> IPM_WAKE : woken() (ACC / CAN EXTI)
    IPM_WAKE --> IPM_RUNNING : run()
    IPM_FAST_SLEEP --> IPM_FAULT_RECOVERY : parked_wake_allowed lock
    IPM_DEEP_SLEEP --> IPM_FAULT_RECOVERY : parked_wake_allowed lock
    IPM_OFF --> IPM_FAULT_RECOVERY : silent host cycles>0
    IPM_FAULT_RECOVERY --> IPM_DEEP_SLEEP : wake lock expires
    IPM_FAULT_RECOVERY --> IPM_STARTING : ACC clears lock / cut cycle
    IPM_RUNNING --> IPM_LOW_BATTERY_SHUTDOWN : c->low && LOW_BATT_DEEP
    IPM_RETAINED_ACCESSORY --> IPM_LOW_BATTERY_SHUTDOWN : low_batt_latched
    IPM_FAST_SLEEP --> IPM_LOW_BATTERY_SHUTDOWN : 3 low samples asleep
    IPM_LOW_BATTERY_SHUTDOWN --> IPM_DEEP_SLEEP : host power removed
```

### 3.3 Initialization dependency graph

```mermaid
flowchart TD
    A[start.S / reset_evidence] --> B[retained_valid / count_fault / streak>=8 -> enter_bootloader]
    B --> C[IWDG 5s + clock_setup + pvd_setup + tick_setup(48MHz) + cpsie i]
    C --> D[image_valid x CHECK_TRIES -> enter_bootloader]
    D --> E[pins_setup + pwm_setup + adc_setup]
    E --> F[init_core_settings: load_settings -> store_load / import_stock / settings_default]
    F --> G[preset_apply -> PRESET_REFUSED reload]
    G --> H[core_init: settings_valid -> zero Core preserving set -> defaults -> bus_update_flags -> power_init]
    H --> H1[power_init: pm defaults -> power_refresh(lim) -> off_limit=lim.rap_ms -> cut(200)]
    H1 --> H2[cut -> rest -> enter(PWR_OFF), wait=200, rtc_due]
    H --> I[uart_setup(init_baud) -> Health fill -> trial_init -> NVIC enable]
    I --> J[core.now=brd.ticks; main loop: sample -> core_tick]
    J --> K[first core_tick: EVT_BOOT + last_wake_reason = reset_cause==2 ? WAKE_WATCHDOG : WAKE_POWER_ON]
    J --> L[PWR_OFF -> PWR_SUPPLY -> PWR_HOST -> PWR_RUN -> started/T_FIRST power_key]
    I --> M[board apply(out) every tick]
```

### 3.4 Shutdown dependency graph

```mermaid
flowchart TD
    A[ACC raw low] --> B[core_tick acc_hold / 7E / 0C 0B]
    B --> C[input_changes settle acc_filter 500ms or 1ms/1.7s]
    C --> D[c->acc=false; EVT_ACC_OFF; can_edges_clear; panel_ending; ready=false; heartbeat=NONE; power_on_acc]
    D --> E{lim.rap_on && !low && !latched && !bus_run && !rap_closing?}
    E -- yes --> F[IPM_RETAINED_ACCESSORY; panel+audio stay up]
    F --> G[RAP timeout / door open / F1 06 / F6 / 7F / low]
    E -- no --> H[ask_suspend]
    G --> H
    H --> I{out.amp==HIGH?}
    I -- yes --> J[rap_closing=true; silence; wait amp off in outputs()]
    J --> I
    I -- no --> K[enter(PWR_ASK); ev0(0); ev(89,53); antenna off; mute]
    K --> L{01 AA 5F / timeout / ACC on}
    L -- 5F --> M[power_reply: FC CF 01; 89 54; enter(PWR_CONFIRM)]
    L -- ACC on --> W[resume(2250) -> PWR_WAKE]
    L -- timeout --> N[FC CF 00; suspend_failed_cnt++; fall_asleep(SHUT_ANDROID_TIMEOUT,off)]
    M --> O[01 AA 61 -> PWR_SETTLE -> 01 AA 62 -> PWR_SUSPEND]
    O --> P[PWR_SUSPEND: ACC on or 5100/100ms -> fall_asleep(shut_reason)]
    P --> Q[rest + plan_sleep(sleep_ms, sleep_end) + enter(PWR_SLEEP) + out.sleep=true + EVT_SLEEP]
    Q --> R{off? (sleep_mode==IMMEDIATE || low_batt_latched || !suspends)}
    R -- yes --> S[power_off: supply=power_key=PIN_LOW; PWR_DEEP]
    Q --> T[board.c:685 slow_down: core_bus_reset; PLL/UART/ADC/DMA/TIM off; HSI 8MHz; tick 8kHz; EXTI15]
    T --> U[sleep_ms elapsed / 3 bad PA1 samples -> power_off + EVT_DEEP(sleep_end)]
```

### 3.5 Wake-up dependency graph

```mermaid
flowchart TD
    A[ACC raw high] --> B[settle acc_filter 20ms -> c->acc=true]
    B --> C[input_changes: soft=false, off_limit=rap_ms, EVT_ACC_ON, power_on_acc, muted/resuming]
    D[board host_activity: PWR_SLEEP && mask&0x40 && PA3<114 for 48x100ms] --> E[EXTI10 armed]
    E --> F[7 falling edges -> brd.host_edges>=7 -> in.host_wake]
    G[EXTI15 falling burst >=3 + CAN_FLAG_WAKE_EXTI] --> H[in.bus_wake]
    B --> I[power_step PWR_SLEEP/PWR_DEEP -> woken()]
    F --> I
    H --> I
    I --> J{parked && c->in.acc?}
    J -- yes --> K[wait for debounced ACC]
    J -- no --> L{parked?}
    L -- no (ignition) --> M[WAKE_IGNITION; host_wake_hold=false; bus_run=false]
    L -- yes --> N[parked_wake_allowed: low_batt_latch + wake_loop_guard]
    N -- refused --> O[EVT_WAKE_REFUSED; power_off if 11th PA10 wake; stay asleep/deep]
    N -- allowed --> P{PA10 host wake?}
    P -- yes --> Q[host_wakes++; if>10 power_off; host_wake_hold=true; WAKE_HOST_SERIAL]
    P -- no --> R[CAN wake: WAKE_CAN_VALID; off_limit<=30s; bus_run=true]
    M --> S[woken common: cycles=0, sleep=false, camera/fan HIGH, panel/acc LOW, off_limit=rap_ms, shut_reason=ACC_TIMEOUT, bus_rearm, antenna/amp LOW, resume(250 or 100)]
    Q --> S
    R --> S
    S --> T[PWR_WAKE: wait power_key low -> +100 host_power/supply high -> +300 run(); power_key high]
    T --> U[PWR_RUN: running() clears host_wake_hold 1230ms after ACC settle (or low recovery), sound waits for host]
```

---

## 4. Exact call chains (initialization, shutdown, suspend/resume, reset/recovery)

### 4.1 Initialization
`start.S` → `board_main` (board.c:631) → `REMAP` → `reset_evidence()` (597; `retained_valid`, `boots++`, `count_fault` if non-power reset, `retained.running=1`) → if `retained.streak>=CRASH_LIMIT(8)` `enter_bootloader()` (635, 232) → LSI/IWDG ~5 s (636-645) → `clock_setup()` (646) → `pvd_setup()` (647) → NVIC disable/clear, `tick_setup(48000)` (650-651), `cpsie i` (652) → `image_valid()` retry loop (655-659) → `pins_setup` (660), timer resets + `pwm_setup`×2 (661-663), `adc_setup` (664) → `init_core_settings()` (622):
`load_settings()` (615) → `store_load(&core.set)` → optional `store_blank() && import_stock(...)` → `settings_default` if failed → `preset_apply(&core.set)` → `core_init(&core,&core.set,image_version)` (core.c:2238): `settings_valid` → zero `Core` except `set` → `build_version`, `source=SOURCE_NONE`, `beep_off`, `heartbeat=NONE`, `panel_pending/panel_down/press.key/last_key/can_swc_key=NONE`, `bl_shown=backlight`, `steer_filter`, `panel_filter[r]=IDLE`, `out.fan=PIN_HIGH`, `out.mute=PIN_RELEASED`, `fan_auto=true`, `out.panel=out.acc_out=PIN_LOW`, `bus_update_flags(c)` → `power_init(c)` (power_mgr.c:495): `pm.adc_min=pm.crank_min_adc=NONE`, `pm.shut_reason=SHUT_ACC_TIMEOUT`, `power_refresh(c)` (114), `c->off_limit=pm.lim.rap_ms`, `cut(c,T_SUPPLY_COLD)` (272) → `rest(c)` (258) → `amp_drive(false,AMP_POWER)` (logs `EVT_AMP(2)` at boot — see SM-11) → `enter(PWR_OFF)`, `wait=200`.
Back in `board_main`: `uart_setup(init_baud)` (667) → `core.health` fill (669) → `trial_init(&trial,image_id())` (673) → priority setup + NVIC enable (674-677) → `Inputs in={.supply=0xFF,.panel={0xFF,0xFF}}` (678), `core.now=done=brd.ticks` (680) → main loop (683): `sample(&in)` → `core_tick(&core,&in)` (775); first tick logs `EVT_BOOT` and sets `pm.last_wake_reason` (core.c:2264-2268).

`core_tick` ordering (core.c:2263-2334): boot log → `++now; in=*in` → ACC-hold overlay (`acc_loss_ticks`, `acc_hold_ms`, `acc_hold_mute`) → unfinished host frame timeout `T_FRAME` → `hold_ages` every 0x100000 ms → `clock_tick` → `headlight` → `input_changes` (`chord`, `illumination_filter`, ACC settle/debounce, reverse, brake, `power_supply`, `soft_at`) → `power_step` → `resting` compute → `outputs` + `color` (if `!resting`) → PWR_RUN-only `flush_click`, `steering`, `panel_keys`, `knob`, `every_second` → `bus_timeout` → `bus_report` + `bus_service` (if `!resting`) → `beep_tick` → `power_account` → `audio_record` (if `!resting`) → `out.save` flash-save decision.

### 4.2 Shutdown / suspend
`core_byte` → `parse` → `command` (core.c:1087) calls `power_command` / `state_command` / `policy_command` / `command 0x7F`; `core_tick` calls `input_changes` → `settle(&acc_filter,...)` → `c->acc=false` → `EVT_ACC_OFF`, `can_edges_clear` (core.c:2196), `panel_ending` (2197), `ready=false; heartbeat=NONE` (2198), `power_on_acc(c)` (2200), `lost_at`, `drop_user_mute` (2202) → `power_supply(c)` (2231) → `power_step(c)` (2308) → `running(c)` (417): `T_OFF_NOTICE` antenna off (441) → `age(off_since)>=off_limit || low_ends_run(c)` → `ask_suspend(c)` (394): `rap_closing` sequence → `enter(PWR_ASK)` → `suspending(c)` (445) with `01 00 89 53` reminders and `suspend_left()` → timeout → `fall_asleep(SHUT_ANDROID_TIMEOUT,true)` (315) → `rest`, `enter(PWR_SLEEP)`, pins released, `out.sleep=true`, `plan_sleep(c)` (291), `power_off(c)` (313), `went_down(EVT_SLEEP,7)` (308) → `power_step` PWR_SUSPEND also calls `fall_asleep(pm.shut_reason,...)` (471-474) → `board_main` sees `core.out.sleep!=brd.slow` → `slow_down()` (board.c:370): `stop_wave`, analog pins, `core_bus_reset`, disable ADC/DMA/UART1/2/TIM3/8, HSI 8 MHz, `tick_setup(8000)`, configure EXTI15 if `bus_wake_exti` → `power_step` PWR_SLEEP → `left_of(since,sleep_ms)` → `power_off(c)` + `went_down(EVT_DEEP,pm.sleep_end)` (476).

### 4.3 Suspend / resume handling
`01 AA 5F` → `command` (1091-1093) → `power_command` (558) → `power_reply(0x5F)` (487) → `event(0xFC,0xCF,1)`, `ev(0x89,0x54)`, `enter(PWR_CONFIRM)`, `learn_at=now`. `01 AA 61` → `power_reply(0x61)` (492) → `c->power=PWR_SETTLE`. `01 AA 62` → `power_reply(0x62)` (493) → `enter(PWR_SUSPEND)`. ACC return in `PWR_ASK/CONFIRM/SETTLE` → `suspending(c)` (447-449) → `resume(T_KEY_WARM=2250)`. ACC return in `PWR_SUSPEND` → finishes into `PWR_SLEEP` (471-474), then next tick `woken()` wakes with `T_KEY_COLD=250` (476). `PWR_WAKE` pin sequence at 480-482 → `run()` → `running()`; `host_wake_hold` cleared at 429-432 after `T_PANEL_AGAIN` from `pm.run_start_at` (postponed while `c->low`). `power_table_held(c)` (power_mgr.h:122) gates `state_command` table + `ready` commands (core.c:610, 622) and `command` 0x01 sub 9/10/01 11/01 20/0A 40 (1095-1100) while `!ready`.

### 4.4 Reset / recovery
- Hardware reset: `reset_evidence()` (board.c:597) → `retained_valid` uses inverted-checksum `.noinit` record; `retained.boots++`; `count_fault()` on watchdog/software reset while `retained.running`; `streak>=8` → `enter_bootloader()` (635); `HEALTHY_MS` clears streak (780).
- Trial-mode handover: `trial_tick(&trial, acc&&!low&&!slow, power==PWR_RUN, drained, core.heard)` (788) → `TRIAL_PROMPT` → `core_prompt(&core)` (791); `TRIAL_HANDOVER` → `handover(save_pending,true)` (796, board.c:232). `core.steady=trial.state==TRIAL_RETRY` (792) disables silent-host power cycles (`running`, power_mgr.c:436). `F4 04` two-step confirmation (core.c:902-910, board.c:799-803) → `core_confirmed` → `trial_confirm`.
- Explicit bootloader: `EB 00 01` (core.c:1201, `!veh_moving`), recovery chord `POLICY_HW_RECOVERY` (core.c:2170-2175) → `out.bootloader=true` → `handover(save_pending,false)` (board.c:770).
- Silent host: ≤10 `cut(5000)` power cycles (`EVT_HOST_RESTART`, power_mgr.c:436-438), then `ask_suspend` with ACC off → deep sleep. With ACC off host never answers: `fall_asleep(SHUT_ANDROID_TIMEOUT,off=true)` → `PWR_DEEP`.
- Wake-loop guard: `parked_wake_allowed` (337-359) → `wake_lock_until=(now+(lock<<wake_locks))|1`, doubling up to 64× (`WAKE_LOCK_DOUBLINGS=6`); cleared by `power_account` (545) on expiry or `power_on_acc` (515) on ignition return; `logical_state` surfaces `IPM_FAULT_RECOVERY` while active.
- Settings/save recovery: `core_saved` (860-869) retries failed flash write (`save_failures`, `SAVE_RETRIES=3`, `T_SAVE_GAP=10000`), `core_can_save` (2237) gates on `!low && in.supply>power_eff_low_off`.

---

## 5. Invalid / missing transitions, races, non-atomic transitions, inconsistent representation

### 5.1 Invalid or weakly guarded transitions (confirmed)
- **SM-01**: `power_reply(0x61)` assigns `c->power=PWR_SETTLE` directly (power_mgr.c:492) instead of `enter(c,PWR_SETTLE)`. `c->since` stays at PWR_CONFIRM entry, so stock `suspend_left()` (`T_CONFIRM_LIMIT=125000` from `c->since`, power_mgr.c:412-416) gives confirm+settle one shared 125 s window instead of 125 s each, and `F6 0C susp_rem_ms` is understated for PWR_SETTLE.
- **SM-02**: `power_off()` (power_mgr.c:313) sets `c->power=PWR_DEEP` without `enter()` or `rest()`. Called from PWR_SLEEP timeout (476) and PA10 11th-wake cut (371). `c->since` is stale, and on the PA10 cut `pm.sleep_end` is not updated to `SHUT_WAKE_LOOP` (only `last_shutdown_reason` via `went_down`), so `F6 04`/`F6 07` and `pm.sleep_end` disagree; no `EVT_DEEP` is logged on that path.
- **SM-03**: `state_command` (core.c:596-671) gates only `power_table_held` and `c->ready`, never `c->power==PWR_RUN`. `case 0x00: announce(c)` (621) and `case 0x01` soft off (622) are therefore executable in `PWR_OFF`, `PWR_SUPPLY`, `PWR_HOST`, `PWR_ASK`, `PWR_CONFIRM`, `PWR_SETTLE`, `PWR_SUSPEND` (whenever `host_wake_hold` is false and `ready` happens to be true). `announce` sets `ready=true`, `antenna(true)`, `amp_session/amp_due` and unlocks `ready`-gated settings commands (0x56/57, 0x96/97, 0xDB/DC, 0x10, 0x09) while power is starting or going down; `0x01` sets `soft_at`, whose expiry (`core.c:2232-2235`) calls `panel_refresh` and `ev(0x88,0)` during suspend.
- **SM-04**: `power_command` 0xAA 5D/70 → `ask_reboot(c)` (core.c:557, 519) is ungated by power state, so a stale reboot request arriving in `PWR_OFF`/`PWR_SUPPLY`/`PWR_HOST` arms `c->reboot`, causing one extra `cut(5000)` cycle immediately on entering `PWR_RUN` (power_mgr.c:422).
- **SM-05**: `announce()` sets `c->ready=true` (core.c:482) without checking `c->power`, while `power_supply()` low (power_mgr.c:240) and `input_changes()` ACC-off (core.c:2198) clear `ready` — possible to set `ready` during low supply or ACC-off if `power_table_held` is false.

### 5.2 Race conditions / non-atomic transitions
- **Wake-edge consumption (hypothesis, timing-dependent)**: `exti_handler` (board.c:73-89) increments volatile `brd.host_edges`/`brd.bus_wake_edges` in ISR; `host_activity()` (465-467) and `sample()` (476-477) read-then-zero them in the main loop without `cpsid i`. An edge arriving in the window between the `>=7`/`>=3` check and the `=0` reset is lost, requiring another edge/burst. Consistent with "a burst asks once", but not atomic.
- **TX ring shared between ISR and main loop (currently serialized by external guards, fragile)**: `bus_handler()` ISR calls `core_bus_tx(&core)` (board.c:118) gated by `brd.pa14_tx`; main loop calls `core_bus_tx()` (828, 832) either while `!brd.pa14_tx` or under `cpsid i` (830-836). `core_bus_tx` (core.c:138-147) does a non-atomic read-modify-write of `volatile bus_tail`/`bus_sent`; `core_bus_swd_dropped` (148-151) decrements `bus_sent`. No atomic guard inside the function itself — correctness depends on call-site discipline.
- **State transition vs output application not atomic within a tick**: `core_tick` runs `input_changes` → `power_step` → `outputs` sequentially; `board apply(&core.out)` is called after `core_tick` (board.c:776). Between a `PWR_SLEEP→PWR_WAKE` change and `outputs()`, `out.sleep` was already cleared in `woken()`, so `apply()` uses the new pin set; consistent, but `pm.host_wake_hold`, `c->ready`, and `c->out` cross module boundaries and no single `enter()` function validates invariants.
- **`PWR_WAKE` exact-equality timers (power_mgr.c:480-482)**: `age==wait` and `age==wait+100` will silently skip a pin transition if `core_tick` ever sees `age` jump by >1 (currently robust because `core_tick` is driven once per `brd.ticks` increment).
- **`T_OFF_NOTICE` exact equality (power_mgr.c:441, core.c:243)**: `age(...)==T_OFF_NOTICE` similarly assumes 1 ms tick cadence.

### 5.3 Inconsistent state representation
- `Power` vs `IPM_*` projection (see 1.4): `IPM_LOW_BATTERY_SHUTDOWN` can be reported while `c->power==PWR_RUN` and the host remains powered (ACC on, `PWR_FLAG_LOW_BATT_DEEP`, power_mgr.c:537); `IPM_SUSPEND_PENDING` hides which of four wire phases; `IPM_FAULT_RECOVERY` can override `IPM_WAKE` while `wake_lock_until` is set.
- Six overlapping host-readiness flags (`c->ready`, `pm.host_wake_hold`, `c->alive`, `c->resuming`, `c->muted`, `c->soft`/`soft_at`) with 10+ scattered write sites across core.c and power_mgr.c.
- `panel_host` dual role (derived from `panel_keep`/`illumination_filter`/`in_window` vs direct `C6/C7` override), with `0C 0F 01` suppressing `panel_refresh` (core.c:2179, 659, 1980).
- `audio_amp_state()` (audio.c:34-53) returns `AMP_PENDING` using `audio_up()`, `amp_due`, `amp_resting` but omits the `!c->alive || !c->ready || c->amp_off_at` start gate in `outputs()` (core.c:1999), so `F2`/`F4 09` can report `AMP_PENDING` while the amp is actually blocked.
- `QUIET_REVERSE` (core.h:211) is never assigned; `docs/protocol.md:197` maps reported cause 9 to `QUIET_DIP`.
- `pm.host_wakes`, `pm.park_wakes`, `pm.wake_win_cnt`, `pm.unexpected_wakes`, `pm.wake_loop_trips`, `brd.host_edges` are six counters for the same wake-loop phenomenon, reset at different places (`power_on_acc`, `woken`, `host_activity`, `slow_down`).
- Prototype divergence: `supervisor.c` enforces token/session matching and `SUP_CLOCK_GAP`, has explicit `SUP_DEGRADED`; target's `01 AA 5F/61/62` has no token, `age()` wraps 32-bit with only `hold_ages()` clamping (core.c:2134-2153), and degraded behavior is an overlay `IPM_FAULT_RECOVERY`. `model.c` uses 64-bit time and atomic validation; target uses 32-bit `now` and sequential mutations.

---

## 6. State ownership analysis

| State / variable | Owner (writer) | Readers / cross-writers | Split? |
|---|---|---|---|
| `c->power`, `c->since`, `c->wait` | `power_mgr.c` (`enter`, `cut`, `power_off`, `power_reply`) | core.c, board.c, audio.c | No (but `power_off`/`power_reply 61` bypass `enter`) |
| `c->acc`, `c->in.*` | `core.c:input_changes` (debounced `acc`), `board.c:sample` (raw) | power_mgr.c, core.c, audio.c | Split raw vs debounced (two-stage `c->in.acc` override during 7E hold, core.c:2282) |
| `c->low`, `c->low_since`, `c->ok_since`, `c->low_at`, `c->crank_held`, `crank_active`, `low_batt_latched`, `adc_*` | `power_mgr.c:power_supply`/`monitor`/`crank_watch`/`supply_asleep` | core.c (`outputs`, `core_can_save`), board.c, audio.c | No (single owner), but `crank_held` lives in `Core` not `PowerState` |
| `c->ready`, `c->alive` | `core.c:announce`/`alive`/`input_changes`/`state_command` **and** `power_mgr.c:rest`/`ask_suspend`/`power_supply` | core.c, power_mgr.c, board.c (`trial_tick` hears) | **Yes — split across core.c and power_mgr.c** |
| `c->soft`, `c->soft_at`, `c->reboot`, `c->muted`, `c->resuming`, `c->user_muted`, `c->mute_kept`, `c->silent`, `c->sound_due`, `c->quiet_why`, `c->lagging`, `c->host_back` | `core.c` (commands/announce/outputs/input_changes) **and** `power_mgr.c:rest`/`ask_suspend` | both modules | **Yes — split** |
| `c->out.unmute`, `out.panel`, `out.acc_out`, `out.antenna`, `out.amp`, `out.camera` | `core.c:outputs` (when PWR_RUN) **and** `power_mgr.c:cut`/`fall_asleep`/`ask_suspend`/`woken`/`running`/`power_step` | board.c (`apply`, `slow_down`) | **Yes — split across two state modules** |
| `c->out.power_key`, `out.supply`, `out.host_power`, `out.sleep`, `out.sleep_adc_s` | `power_mgr.c` (`cut`, `fall_asleep`, `woken`, `power_off`, `power_step`, `supply_asleep`) | board.c (clock switch, pins), core.c (`resting`) | `sleep_adc_s` written by `power_supply` (power_mgr.c) & `supply_asleep`; no other writer |
| `c->off_limit` | `core.c` (`input_changes`, `policy_command`, `command 7F`, `power_mgr_cmd`) **and** `power_mgr.c` (`power_init`, `woken`, `power_on_door`) | both | **Yes — cross-module with silent reset (SM-06)** |
| `pm.host_wake_hold` | `power_mgr.c:woken`/`running`/`rest` | core.c (`power_table_held` gate) | Clear single owner, cross-module read |
| `pm.shut_reason`, `sleep_end`, `last_wake_reason`, `last_shutdown_reason`, `state_sec`, `park_total_s` | `power_mgr.c` | `F6 04/06/07`, `F3` | Single owner, four reason slots (SM-07) |
| `c->confirm_armed`, `confirm_request` | `core.c:maint_command` (set), `board.c` (clear `confirm_request`), `core.c:core_confirmed` (send) | board.c → `trial_confirm` | Split across core.c/board.c/trial.c |
| `c->bus_head/tail/sent`, `baud_hold`, `baud_mark`, `baud_q_head/tail` | `core.c` (ring/baud logic), ISR `bus_handler` calls `core_bus_tx` | board.c ISR + main loop | Volatile shared, external serialization only |
| `c->heard`, `c->steady` | `board.c` (`core.heard=0`, `core.steady=trial.state==TRIAL_RETRY`), `core.c:command` ORs `heard_in` | `trial.c:trial_tick` | Split across board.c/core.c/trial.c |
| `trial.state`, `retained.streak/running` | `trial.c`, `board.c` | `power_mgr.c` indirectly via `c->steady`, `enter_bootloader` | Influence crosses into power state machine |
| Scenario harness state | `scenario.c:Run` (`Core`, `Inputs`, host simulator `answer`, `sent` buffer, `power` transition log) | `execute()` | Independent simulation; `reset` command calls `core_init` (zeroing `Core`, including `booted` and `pm.*`), then restores `now/since/pm.sec_at/pm.trend_at` to preserve the scenario clock (scenario.c:200-208); `EVT_BOOT` and `last_wake_reason` are re-established on the next `core_tick` |
| Prototype states | `model.c`, `supervisor.c`, `policy.c`, `controller.c` own disjoint `Model`, `Supervisor`, `PolicyRecord`, `Controller` | Tests only | Completely separate from target; no shared code |

---

## 7. Confirmed defects (exact file:line evidence and severity)

| ID | Severity | Title | Evidence | Effect |
|---|---|---|---|---|
| **D-01** | **Medium** | `PWR_CONFIRM → PWR_SETTLE` bypasses `enter()`, sharing one stock 125 s timeout | power_mgr.c:492 (`c->power=PWR_SETTLE;`), power_mgr.c:412-416 (`suspend_left` uses `c->since` for PWR_SETTLE), core_internal.h:25 (`T_CONFIRM_LIMIT=125000`), docs/power-management.md:62 ("120 s to agree and 125 s to finish") | If host sends `5F` then stalls before `62`, suspend fallback fires up to 125 s earlier than specified; `F6 0C susp_rem_ms` wrong for PWR_SETTLE. Only affects STOCK (`suspend_ms==0`); `pm.lim.suspend_ms` uses `ask_at` so configured profiles unaffected. |
| **D-02** | **Medium** | `announce()` and soft-off `0x01` are not gated on `PWR_RUN` | core.c:596-622 (`state_command` ungated group checks only `!power_table_held`; `case 0x00: announce(c)`, `case 0x01`), core.c:472-518 (`announce` sets `ready=true`, `amp_session`, `antenna`), power_mgr.c:401 (`ask_suspend` sets `ready=false`), core.c:2232-2235 (`soft_at` expiry calls `panel_refresh`) | `01 00 00` during startup (`PWR_OFF/SUPPLY/HOST`), RAP closing, or suspend negotiation (`PWR_ASK..SUSPEND`) can set `c->ready=true`, unlock `ready`-gated settings commands while power is going down, and cause `01 00 01` to trigger a panel refresh/beep during suspend. |
| **D-03** | **Low** | `power_off()` bypasses `enter()`/`rest()`; `sleep_end` stale on PA10 wake-limit cut; no `EVT_DEEP` | power_mgr.c:313, 370-372, 476; core.h:229-231; power_mgr.c:291-307, 642-645, 674 | `c->since` remains at PWR_SLEEP entry in PWR_DEEP; after the 11th PA10 wake cuts PB14, `EVT_WAKE_REFUSED` is logged but `EVT_DEEP` is not and `pm.sleep_end` retains the old planned reason, so `F6 04/07` and `shutdown_reason` disagree. |
| **D-04** | **Low** | `went_down(EVT_WAKE_REFUSED, SHUT_WAKE_LOOP)` overwrites `last_shutdown_reason` without a shutdown | power_mgr.c:357, 308-311, 642-645, 674; docs/protocol.md:328 | A refused CAN/wake-loop attempt while still asleep sets `F6 04 last_shut=9` and adds a `kind=2` (shut) entry to `F6 07`, even though the unit never shut down. |
| **D-05** | **Low** | Unrelated `F6` / `F1` policy writes reset a pending `off_limit` while ACC is on | core.c:1080-1084 (`power_mgr_cmd`: `if(c->acc) c->off_limit=power_eff_rap_ms(c)` on any `dirty`), core.c:778-782 (only `acc_grace_s` change updates `off_limit`), core.c:1178 (`7F`), power_mgr.c:518-526 (`power_on_door`) | A `7F` one-shot suspend delay or door-accelerated RAP deadline is silently reverted to full RAP when any F6 policy byte is written while ACC is on. |
| **D-06** | **Low** | `F4 04` ID mismatch re-arms instead of replying `F4 04 01` | core.c:902-910 (`else {confirm_armed=true; ...; send(F4,{4,2});}`), board.c:799-803, docs/protocol.md:258 ("or `F4 04 01` if the ID differs") | Bench confirmation tool sees "armed" on a wrong image ID rather than a definitive refusal; `confirm_id` silently changes target. |
| **D-07** | **Low** | `audio_amp_state()` omits start gates used by `outputs()` | audio.c:34-53 (`AMP_PENDING` checks `audio_up`, `amp_due`, `amp_resting`) vs core.c:1999 (`!c->alive \|\| !c->ready \|\| c->amp_off_at`) | `F2`/`F4 09` can report `AMP_PENDING` with a nonzero remaining delay when `outputs()` actually blocks the amplifier. |
| **D-08** | **Low** | Boot logs `EVT_AMP(2)` (amplifier off by power loss) although amp never turned on | core.c:2238-2261 (`core_init` zeroes `out.amp=PIN_LOW`) → power_mgr.c:501 `cut` → 272 `rest` → 269 `if(out.amp!=PIN_RELEASED) amp_drive(c,false,AMP_POWER)` → core.c:1927-1934 (`log_event(EVT_AMP,AMP_POWER)`) | Black-box `F3` log contains a spurious amplifier-off-by-power event at boot (uptime includes bootloader ticks because `core.now=brd.ticks`, board.c:680). |
| **D-09** | **Low** | Stale reboot command in startup arms a power cycle | core.c:557, 519-521; power_mgr.c:422-426; core.c:2264 | `01 AA 5D/70` accepted in `PWR_OFF/SUPPLY/HOST` sets `reboot=true`; `cut`/`rest` do not clear `reboot` before PWR_RUN, so one extra `cut(5000)` occurs on entering run. |
| **D-10** | **Low** | Non-atomic wake-edge counter read-and-clear across ISR/main loop | board.c:75-88 (`exti_handler` increments), board.c:465-467 (`host_activity` resets), board.c:476-477 (`sample` resets) | A narrow timing window drops one wake edge/burst; requires another edge to satisfy the 7-edge / 3-edge threshold. Hypothesized race (not reproduced). |
| **D-11** | **Low** | Target suspend handshake has no token/session and no clock-gap detection (spec divergence) | specifications/supervisor.md:7,21; prototype/runtime/supervisor.c:49-57,86-87; power_mgr.c:486-494; core.c:335,2134-2153 | A delayed `5F/61/62` from a previous host session can advance a new session's suspend phase; no `SUP_DEGRADED`/`SUP_CLOCK_GAP` equivalent. Limited by point-to-point serial link and finite 120 s window. |
| **D-12** | **Low** | `F6 0C` `asked` excludes `PWR_SUSPEND` and `off` ignores RAP semantics | power_mgr.c:705 (`bool off=c->power==PWR_RUN && !c->acc, asked=c->power>=PWR_ASK && c->power<=PWR_SETTLE`), power_mgr.c:709-715 | Active-timer report hides the 5.1 s `PWR_SUSPEND` timer; `off/rap_rem_ms` is true during RAP (which is intended as RAP countdown, but named "off"). |
| **D-13** | **Info** | Dead/conflicting enum values and duplicated flag definitions | core.h:211 (`QUIET_REVERSE` never assigned), core.h:28 & 183 (`Policy.flags` duplicated as `POLICY_*`), core.h:74 (`VEH_ACC=32` reserved), core_internal.h:15 (`NONE` and `IDLE` both `0xFF`), power_mgr.h:42 (`SLEEP_MODE_TIMED_DEEP` alias), core.h:185 vs power_mgr.h:13 (two 11-state enums) | Maintainability / risk of drift; no runtime failure observed. |
| **D-14** | **Info** | Exact-equality timers assume uninterrupted 1 ms `core_tick` cadence | power_mgr.c:441 (`age(off_since)==T_OFF_NOTICE`), core.c:243 (`age(low_at)==T_OFF_NOTICE`), power_mgr.c:480-482 (`age==wait`, `age==wait+100`) | Currently safe because `board_main` advances `done` one tick per `brd.ticks` (board.c:771-775); fragile if tick scheduling changes. |

---

## 8. Prioritized improvement proposals

### SM-01 — Make every power-state entry atomic and use `enter()` everywhere
- **Current implementation**: `power_reply(0x61)` does `c->power=PWR_SETTLE` (power_mgr.c:492); `power_off` does `c->power=PWR_DEEP` (313); all other transitions use `enter(c,p)` (271).
- **Problem**: stale `c->since`, broken stock confirm/settle timeout split, incomplete deep-off logging, `sleep_end` not aligned with actual reason.
- **Evidence**: D-01, D-03; power_mgr.c:412-416, 486-494, 313, 371, 476; docs/power-management.md:62; docs/protocol.md:246-247.
- **Proposed improvement**: Replace both direct assignments with `enter(c, PWR_SETTLE)` / `enter(c, PWR_DEEP)`; in the PA10 11th-wake path set `pm.sleep_end=SHUT_WAKE_LOOP` and log `EVT_DEEP(SHUT_WAKE_LOOP)` in addition to `EVT_WAKE_REFUSED`; add a single `power_enter(c,p,reason)` that sets `power`, `since`, and reason fields together.
- **Expected benefit**: deterministic timeouts and coherent `F6 04`/`F6 07`/`F3` telemetry.
- **Performance impact**: negligible (a few stores per transition, <10 cycles).
- **Compatibility risk**: low — stock timing changes only in the previously broken direction (confirm+settle get the documented 125 s each); `PWR_DEEP` `since` is not currently read by any code.
- **Complexity**: low (≈10 lines).
- **Risk**: low; verify no code relies on PWR_SETTLE inheriting CONFIRM's `since` (`suspend_left` is the only reader).
- **Dependencies**: none; coordinate with Agent 1 (`power_mgr.c` architecture).
- **Verification**: extend `suspend_frames` in `core_test.c:2379` to send `5F`, wait 124 s, send `61`, wait 124 s without `62`, assert still `PWR_CONFIRM`/`PWR_SETTLE` and then `EVT_SLEEP(7)`; assert `pm.sleep_end==SHUT_WAKE_LOOP` after 11th PA10 wake.

### SM-02 — Gate host state commands on `c->power==PWR_RUN` (and RAP)
- **Current implementation**: `state_command` (core.c:596-671) checks only `power_table_held(c)` and `c->ready`; `announce()` (472) and soft off (622) have no power-state guard.
- **Problem**: full-state announcement and soft-off can be processed during startup, RAP closing, and suspend negotiation, re-enabling `ready` and unlocking settings commands after `ask_suspend()` has begun tearing down power.
- **Evidence**: D-02, D-05; core.c:472-518, 596-671, 2232-2235; power_mgr.c:394-406.
- **Proposed improvement**: require `c->power==PWR_RUN` for `announce()` and `case 0x01` (or `audio_up(c)` for RAP), and re-clear `c->ready=false` on every `ask_suspend()` entry. Introduce `host_table_allowed(c)` = `c->power==PWR_RUN && !power_table_held(c)` for the two-stage stock gate, and `host_ready_allowed(c)` = `host_table_allowed(c) && c->ready`.
- **Expected benefit**: single coherent "power session" invariant; eliminates phantom settings saves during shutdown.
- **Performance impact**: one extra comparison per `01 00` command; negligible.
- **Compatibility risk**: low — stock comparison shows `01 00 00` only in settled ACC; PA10 parked wake explicitly wants `01 00 00` gated until settle (core_test.c:2401-2426), so tightening cannot regress known behavior.
- **Complexity**: low (≈15 lines + helper).
- **Risk**: low; ensure RAP (`power_rap_keep_on`) still permits host commands while ACC is off.
- **Dependencies**: none; verify with stock emulator comparison suite.
- **Verification**: new unit test sending `01 00 00` and `01 00 01` in `PWR_OFF`, `PWR_SUPPLY`, `PWR_HOST`, `PWR_ASK`, `PWR_SUSPEND`; assert `!ready`, `!soft_at`, no `0x0B`/`0x0A` replies.

### SM-03 — Consolidate host-readiness / sound-state flags into one explicit lifecycle object
- **Current implementation**: `c->ready`, `pm.host_wake_hold`, `c->alive`, `c->resuming`, `c->muted`, `c->soft`/`soft_at`, `c->user_muted`, `c->silent`/`sound_due`/`quiet_why` are written by both `core.c` and `power_mgr.c` at 10+ sites.
- **Problem**: ownership split causes ad-hoc ordering bugs (D-02, D-05) and a three-stage gate (`power_table_held`, `ready`, `audio_up`) that is hard to reason about.
- **Evidence**: core.h:239,253-254; core.c:472-518, 596-671, 2194-2203, 2232-2235; power_mgr.c:258-270, 394-406, 429-432; core_test.c:2392-2426.
- **Proposed improvement**: introduce `HostPhase` (`HOST_OFF, HOST_BOOTING, HOST_PARKED_PA10, HOST_READY, HOST_SUSPENDING`) owned by `power_mgr.c` and derive `ready`/`power_table_held`/`sound_allowed` from it; keep `c->ready` as a read-only mirror for `F2`/`announce` compatibility. Provide `core_host_ready(c)` / `core_sound_allowed(c)` helpers used by `core.c` and `audio.c`.
- **Expected benefit**: one owner for lifecycle transitions; explicit, testable state invariants; eliminates cross-module writes to `ready`/`soft`.
- **Performance impact**: neutral or slightly better (fewer bools touched).
- **Compatibility risk**: medium — touches core/power_mgr interface and wire-visible `F2` flags; must preserve exact PA10 two-stage behavior.
- **Complexity**: high (≈150-250 lines across core.h/core.c/power_mgr.c/audio.c).
- **Risk**: medium; requires full regression suite (`core_test`, scenario suite, stock emulator comparison).
- **Dependencies**: SM-02, SM-04, Agent 1's power architecture review.
- **Verification**: existing `suspend_frames`, `sound_and_lines`, `amplifier`, `retained_sound`, and all 19 emulator/comparison tests plus new invariant assertions after each `core_tick`.

### SM-04 — Make shutdown timer authoritative (single owner, no silent resets)
- **Current implementation**: `c->off_limit` written by `core.c` (ACC-on, `7F`, `F1` grace, `F6` dirty) and `power_mgr.c` (`power_init`, `woken`, `power_on_door`).
- **Problem**: an unrelated `F6` write while ACC is on resets a `7F` one-shot delay or a door-accelerated deadline (D-05).
- **Evidence**: core.c:1080-1084, 778-782, 1178; power_mgr.c:518-526.
- **Proposed improvement**: split `off_limit` into `rap_limit` (policy-derived) and `shut_at`/`shut_limit` (event-derived: `7F`, door, low). Compute `effective_deadline = min(rap_limit, event_limit)` in `running()`; only policy changes to RAP-related fields recompute `rap_limit`. Keep `F6 0C rap_rem_ms` reporting the effective remaining time.
- **Expected benefit**: `(7F)` and door events are never silently undone by telemetry or profile polling.
- **Performance impact**: one `min()` per tick in PWR_RUN; negligible.
- **Compatibility risk**: low for STOCK; changes only the non-stock F6 policy-during-RAP interaction.
- **Complexity**: low-medium (≈30 lines).
- **Risk**: low; careful with `off_since` backdating in `input_changes` (core.c:2189-2190).
- **Dependencies**: none (touches Agent 1's `PowerLimits`/`off_limit`).
- **Verification**: test with `BALANCED` profile: `acc off` → `F1 06 08` door → `F6 02` unrelated byte → assert `off_limit` unchanged; `7F 00 02` + `F6 02` → assert suspend still at ~1.4 s.

### SM-05 — Gate `ask_reboot()` on powered/session state
- **Current implementation**: `power_command` 0x5D/70 calls `ask_reboot(c)` unconditionally (core.c:557, 519).
- **Problem**: a stale reboot request during startup causes an extra host power cycle on entering PWR_RUN (D-09).
- **Evidence**: core.c:519-521, 557; power_mgr.c:422-426.
- **Proposed improvement**: only accept `5D/70` when `c->power==PWR_RUN` (or `PWR_ASK..PWR_SUSPEND` if an explicit restart is desired); alternatively clear `c->reboot` in `run()` when `!c->started`.
- **Expected benefit**: startup cannot be derailed by an old frame; `reboot` flag always refers to a live session.
- **Performance impact**: negligible.
- **Compatibility risk**: low — host sends `5D/70` only while running (specifications/head-unit.md:84).
- **Complexity**: trivial (1-2 lines).
- **Risk**: low.
- **Dependencies**: none.
- **Verification**: send `01 AA 70` at t=100 ms (PWR_SUPPLY), assert single boot to PWR_RUN without `EVT_HOST_RESTART` or `cut(5000)`.

### SM-06 — Align wake/shutdown reason accounting and refuse-without-shutdown semantics
- **Current implementation**: `went_down()` (power_mgr.c:308) updates `last_shutdown_reason` even for `EVT_WAKE_REFUSED` (357) and for `EVT_DEEP` (476) where `sleep_end` is the authoritative reason; `power_off()` (313) does not update `sleep_end`.
- **Problem**: `F6 04 last_shut` and `F6 07` history can report a shutdown that never happened, or a stale reason (D-03, D-04, D-12).
- **Evidence**: power_mgr.c:308-311, 313, 357, 371, 476, 642-648, 673-675; docs/protocol.md:325-328.
- **Proposed improvement**: add `record_shutdown(c, code, reason)` that sets `sleep_end` and `last_shutdown_reason` only on actual supply/host removal; make `EVT_WAKE_REFUSED` a distinct history kind or keep it out of `last_shutdown_reason`; include `PWR_SUSPEND` in `F6 0C asked` or document the 5.1 s as a separate `suspend_finish_rem_ms`.
- **Expected benefit**: consistent diagnostics; no false shutdown history.
- **Performance impact**: negligible.
- **Compatibility risk**: medium — `F6 04`/`F6 07`/`F6 0C` wire semantics change; requires protocol doc update and companion dashboard check.
- **Complexity**: low (≈25 lines + doc).
- **Risk**: low-medium (host tooling parsing history count).
- **Dependencies**: SM-01; coordinate with Agent 4 (Android protocol consumer).
- **Verification**: `timers_and_history` (core_test.c:2136), `wake_lock_expires_for_good` (1802), `suspend_frames` (2379).

### SM-07 — Harden `F4 04` two-step confirmation responses
- **Current implementation**: mismatched ID re-arms silently with `F4 04 02` (core.c:902-910); `core_confirmed()` only sends `F4 04 01` when board-level checks fail (board.c:799-803).
- **Problem**: documentation promises `F4 04 01` on ID mismatch (D-06).
- **Evidence**: core.c:902-910, 870; board.c:799-803; docs/protocol.md:258.
- **Proposed improvement**: on a second call within 5 s with a different ID, clear `confirm_armed` and send `F4 04 01` (reject), requiring a fresh arm step; keep `F4 04 02` only for the initial arm.
- **Expected benefit**: unambiguous bench confirmation protocol.
- **Performance impact**: none.
- **Compatibility risk**: low (bench-only maintenance command; no production host sends it).
- **Complexity**: trivial.
- **Risk**: low.
- **Dependencies**: none.
- **Verification**: unit test with two IDs around `F4 04`.

### SM-08 — Unify amplifier availability predicate between `outputs()` and `audio_amp_state()`
- **Current implementation**: `outputs()` (core.c:1999) blocks amp start on `!on || !c->alive || !c->ready || c->amp_off_at`; `audio_amp_state()` (audio.c:34-53) checks only `audio_up()` and timers.
- **Problem**: telemetry can report `AMP_PENDING` when start is blocked (D-07).
- **Evidence**: core.c:1996-2000; audio.c:34-53; docs/protocol.md:192.
- **Proposed improvement**: factor `bool audio_amp_start_allowed(const Core *c)` into `audio.c`/`audio.h` and call from both `outputs()` and `audio_amp_state()`; return `AMP_INHIBITED` (or `AMP_IS_OFF`) when blocked and no transition timer is active.
- **Expected benefit**: `F2 amp_state` and `F4 09 TRACE_AMP_STATE` match actual pin behavior.
- **Performance impact**: negligible (inlined helper).
- **Compatibility risk**: low — only telemetry state changes; pin behavior unchanged.
- **Complexity**: low (≈15 lines).
- **Risk**: low.
- **Dependencies**: none; coordinate with audio subsystem review.
- **Verification**: `audio_state` (core_test.c:930), `amp_gate` (1023), `amplifier` (596).

### SM-09 — Make ISR/main-loop wake-edge and TX-ring handoffs explicitly atomic
- **Current implementation**: `exti_handler` increments `brd.host_edges`/`bus_wake_edges`; `host_activity`/`sample` read-then-zero without interrupt mask (board.c:465-467, 476-477). `core_bus_tx` relies on caller masking (board.c:118, 828-836).
- **Problem**: narrow lost-edge window and implicit serialization contract (D-10).
- **Evidence**: board.c:73-89, 465-477, 828-836; core.c:138-151.
- **Proposed improvement**: provide `uint8_t brd_take_host_edges(void)` / `brd_take_bus_wake_edges(void)` that do `cpsid i; v=...; ...=0; cpsie i;`, and document/assert `core_bus_tx()` ISR-only-or-masked precondition (or move TX consumption wholly to ISR).
- **Expected benefit**: no lost wake edges; robust ISR boundary.
- **Performance impact**: a few instructions per tick and per TX byte; negligible.
- **Compatibility risk**: low, strictly timing-level; must be checked on target interrupt latency.
- **Complexity**: low.
- **Risk**: low — masking too long around flash writes must be avoided.
- **Dependencies**: Agent 3 (board.c hardware/register scope).
- **Verification**: stress test with injected EXTI10/15 edges at tick boundary; scenario `wake.txt`, `bus_test.py`.

### SM-10 — Add explicit degraded/fault state and clock-gap detection (prototype alignment)
- **Current implementation**: `IPM_FAULT_RECOVERY` is an overlay on `wake_lock_until`/`PWR_OFF&&cycles`; 32-bit `now` wraps with `hold_ages()` clamping (core.c:2134-2153); suspend handshake has no token (power_mgr.c:486-494).
- **Problem**: no explicit degraded state or clock-gap detection as specified in `SUP-001`; stale suspend replies cannot be distinguished (D-11).
- **Evidence**: specifications/supervisor.md:7,17,21; prototype/runtime/supervisor.c:49-57,86-87; core.c:335,2134-2153; power_mgr.c:486-494.
- **Proposed improvement**: add a `fault_latched` state with explicit exit condition (ACC return or watchdog/power reset), log `EVT_CLOCK_GAP` if `core_tick` ever sees `delta>0x40000000`, and add a monotonic `host_session_id` for F6 diagnostic replies (wire `5F/61/62` cannot carry a token without breaking stock hosts, so guard by accepting them only in the exact expected phase and rejecting out-of-phase frames explicitly).
- **Expected benefit**: clearer fault handling and parity with specification model where the wire protocol permits.
- **Performance impact**: negligible.
- **Compatibility risk**: medium — new wire semantics must remain optional/stock-compatible; do not add required tokens to `01 AA 5F/61/62`.
- **Complexity**: medium-high.
- **Risk**: medium (prototype is explicitly synthetic/unreviewed — do not import its invented timings).
- **Dependencies**: SM-03; Agent 1 (IPM policy).
- **Verification**: prototype `supervisor_test.c` parity where applicable; target soak with delayed/duplicate `5F/61/62` frames.

### SM-11 — Remove spurious boot `EVT_AMP(2)` and make `core.now` start at 0 for logs
- **Current implementation**: `core_init` leaves `out.amp=PIN_LOW`, `power_init→cut→rest→amp_drive(false,AMP_POWER)` logs `EVT_AMP(2)` at boot; `board_main` sets `core.now=brd.ticks` (board.c:680), so `EventLog.up_s` includes bootloader uptime.
- **Problem**: black-box log has a false amplifier-off-by-power-loss event, and uptime timestamps are offset by bootloader duration.
- **Evidence**: core.c:1933, 2248-2261; power_mgr.c:269, 501, 272; board.c:680; core.c:77 (`up=c->now/1000`).
- **Proposed improvement**: in `rest()`, only call `amp_drive(false,AMP_POWER)` if `c->booted` (or if `out.amp==PIN_HIGH`); alternatively initialize `out.amp=PIN_RELEASED` until first `apply()`. Optionally subtract bootloader start from `EventLog.up_s`.
- **Expected benefit**: clean boot black-box log and consistent uptime.
- **Performance impact**: none.
- **Compatibility risk**: low — `F3` format unchanged; only first entry content changes.
- **Complexity**: trivial.
- **Risk**: low (check `core_test` expectations of `EVT_AMP` count).
- **Dependencies**: none.
- **Verification**: `audio_history` (core_test.c:1084), `regressions`, scenario `reset.txt`.

### SM-12 — Replace exact-equality deadline triggers with `>=` plus "fired" guards
- **Current implementation**: `age(off_since)==T_OFF_NOTICE` (power_mgr.c:441, core.c:243), `age(since)==wait` and `==wait+100` (power_mgr.c:480-482).
- **Problem**: any future change to tick cadence or state entry can silently skip a one-shot output transition (D-14).
- **Evidence**: power_mgr.c:441, 480-482; core.c:243; board.c:771-775.
- **Proposed improvement**: use `(int32_t)(age - target)>=0` with a per-state bit/marker ensuring the action runs exactly once (e.g., `wait_phase` 0/1/2 in PWR_WAKE, `notice_sent` bool for `T_OFF_NOTICE`).
- **Expected benefit**: tick-jitter tolerance without behavior change on a 1 ms tick.
- **Performance impact**: negligible.
- **Compatibility risk**: negligible (identical on 1 ms tick).
- **Complexity**: low.
- **Risk**: low.
- **Dependencies**: none.
- **Verification**: scenario suite + a test injecting a delayed tick (host build only).

### SM-13 — Document and simplify duplicate state/flag definitions
- **Current implementation**: `Power` (11) + `IPM_*` (11) + `Policy.flags`/`POLICY_*` duplicated + dead `QUIET_REVERSE` + `VEH_ACC` reserved + `SLEEP_MODE_TIMED_DEEP` alias + `NONE`/`IDLE` both `0xFF` (D-13).
- **Problem**: two sources of truth for bit positions and state names increase drift risk; stale audit doc compounds confusion.
- **Evidence**: core.h:28,183,185-187,211,74; core_internal.h:15; power_mgr.h:13-25,42; docs/protocol.md:190-198,325.
- **Proposed improvement**: generate/derive `POLICY_*` from `Policy.flags` bit definitions via macros (or static asserts on bit equality), remove dead `QUIET_REVERSE` and `VEH_ACC`, add a comment table mapping `Power` → `IPM_*`, and refresh `docs/power-management.md` mermaid to match actual code (`PWR_CONFIRM/PWR_SETTLE` timeout split, `PWR_SUSPEND` ACC-return finishes first, PA10 wake gate).
- **Expected benefit**: maintainability, lower chance of future state-machine regressions.
- **Performance impact**: none.
- **Compatibility risk**: none for wire protocol (internal typedefs only).
- **Complexity**: low.
- **Risk**: low.
- **Dependencies**: none.
- **Verification**: `-Wall -Wextra -Wpedantic -Wconversion -Werror` build + host test suite.

---

## 9. Confirmed facts vs hypotheses

**Confirmed from current working tree**: all 11 `Power` states and 11 `IPM_*` states; every transition in section 2; exact timing constants; ownership split of `ready`/`soft`/`out.*`/`off_limit`; D-01..D-09, D-11..D-14; prototype divergence; scenario harness `reset` re-initializes `Core` via `core_init` and restores only clock/timestamp fields (scenario.c:200-208).

**Hypotheses / not reproduced on hardware**: D-10 (lost wake edge in ISR/main-loop window); practical impact of stale-token suspend frames on a real Android host (D-11); on-board electrical behavior of PA10/PA15 wake latency, sleep current, and supply ADC calibration (unmeasured by project).
