# Agent 7 — Audio Reliability & Concurrency Audit (READ-ONLY)

**Date:** 2026-12-28 · **Repository:** `/Users/nicolaskheirallah/Documents/GitHub/OpenFYT-MCU`, working tree at commit `4a42712` (clean tracked tree).
**Approval gate:** no production source, firmware, config, header, test or binary was modified. This note is the only file written by Agent 7 in this investigation.

## 0. Provenance, baseline and evidence limits

* **Static evidence:** `target/n32g031/app/{audio.c,audio.h,core.c,core.h,core_internal.h,parts.h,board.c,board_l7870.h,power_mgr.c,power_mgr.h,store.c,trial.c,trial.h,integrity.c}`, `target/n32g031/{machine.py,scenario.c}`, `target/n32g031/scenarios/*.txt`, `target/n32g031/tests/{core_test.c,scenario_test.py,board_audio_test.py,audio_compare_test.py,compare.py,image_test.py,startup_test.py}`, `android/src/org/openfyt/companion/{AudioControl.java,SerialLink.java,MainActivity.java}`, `android/test/CompanionTests.java`, `prototype/runtime/*`, `docs/{audio-checklist.md,audio-board-validation.md,single-unit-runbook.md,protocol.md}`, `specifications/head-unit.md`, and prior notes `docs/audit/notes/agent{2,6,7}-*.md`.
* **Executed read-only during this audit:**
  * `./build/n32g031-core-tests` → `core and storage: ok` (includes 3 h parked runs: 5 wakes / 1.6 % host-on for profiles 1–3 at 1 s bus rate; 30 wakes / 9.8 % at 97 s bus rate).
  * `./build/openfyt-scenario` on all 9 fixtures → `audio.txt` 23 checks, `can.txt` 14, `drive.txt` 20, `low-supply.txt` 5, `power.txt` 22, `reset.txt` 7, `silent-host.txt` 9, `simultaneous.txt` 6, `wake.txt` 8 — **114/114 passed, repeatable**.
  * `python3 target/n32g031/tests/audio_compare_test.py` → `Ran 3 tests ... OK`.
  * `python3 target/n32g031/tests/board_audio_test.py build-m0/n32g031/openfyt.bin` → `ok handovers`, `ok gains`, `ok buzzer`.
  * **Stale-image caveat:** the same `board_audio_test.py` **fails** on `build/n32g031/openfyt.bin` (23,284 B, 2026-12-26) with `AssertionError: (13110.5, True, 1, 0, [1, 1, 0, 1, 1])` — `check_handoff` expects `[PB6, PB13, PA12, PB14, PB3] == [0,0,0,1,1]`. `build-m0/n32g031/openfyt.bin` (47,616 B, 2026-12-28 00:46) passes. Any bench work must build from the current tree, not `build/`.
* **Physical measurements: NONE.** `board.c:1-3` ("Nothing here has been checked on a physical board"), `specifications/head-unit.md:5`, `docs/audio-board-validation.md:3,26`, `docs/single-unit-runbook.md:3-5,34,185,194`. All pop/click/volume-judgement claims below are model/register evidence or explicitly marked hardware-dependent.
* **Model limits:** `target/n32g031/machine.py:1-8` is a behavioral model: interrupts do not preempt one another, PVD is boolean (`machine.py:267-268`), `machine.py:265-266` returns 0 for `IWDG+0xC`, and flash erase latency is not reproduced except in dedicated tests (`image_test.py:192-207`). Real NVIC preemption ordering (`board.c:734-737`: SysTick priority 3, TIM6 2, USART2 0) is **not** proven by the model.
* **Prototype scope:** `prototype/runtime/*` is a separate supervisor/policy simulator for host boot (`policy.c`, `supervisor.c`, `model.c`), not the N32G031 audio control loop; it is referenced only where it exposes a reliability concept absent from target (token/session matching, `SUP_CLOCK_GAP`, `SUP_DEGRADED`, 64-bit time).

---

## 1. Exact state, flag and constant definitions (audio lifecycle)

### 1.1 Power states (`Power` wire enum and `IPM_*` logical overlay)

| Name | Value | Definition / role | File:line |
|---|---|---|---|
| `PWR_OFF` | 0 | Supply/host/power-key low; wait `c->wait` (`T_SUPPLY_COLD=200` initially, `T_SUPPLY_CUT=5000` on reboot) | `core.h:187-189`, `power_mgr.c:296-302,489-491` |
| `PWR_SUPPLY` | 1 | `out.supply=PIN_HIGH` (PB14); after `T_HOST=1000` raises `out.host_power=PIN_HIGH` (PB3) | `power_mgr.c:492-494` |
| `PWR_HOST` | 2 | Host powered; after `T_KEY=800` calls `run()` | `power_mgr.c:495`, `:349-353` |
| `PWR_RUN` | 3 | Active control loop; `outputs()` authoritative for PB6/PB13/PA13/PB7/PF0/1 | `core.c:2002-2137`, `power_mgr.c:440-470` |
| `PWR_ASK` | 4 | Host asked to suspend (`01 00 89 53`, `01 FC CF 01`); `T_ASK_LIMIT=120000` / `suspend_timeout_s` | `power_mgr.c:417-429,435-439,472-485` |
| `PWR_CONFIRM` | 5 | Host sent `01 AA 5F`; waits for `01 AA 61` | `power_mgr.c:513-519` |
| `PWR_SETTLE` | 6 | Host sent `01 AA 61`; waits for `01 AA 62` | `power_mgr.c:519-520` |
| `PWR_SUSPEND` | 7 | Host sent `01 AA 62`; finishes after `T_SUSPEND=5100` / `T_SUSPEND_OFF=100` | `power_mgr.c:498-501` |
| `PWR_SLEEP` | 8 | `out.sleep=true`; amp/antenna/gain released; supply on unless `power_off()` | `power_mgr.c:338-348,502-504` |
| `PWR_DEEP` | 9 | `out.supply=PIN_LOW`, `out.power_key=PIN_LOW`; only ACC (or guarded wake) returns | `power_mgr.c:336,505` |
| `PWR_WAKE` | 10 | Power-key low pulse at `wait`; PB14/PB3 high at `wait+100`; `run()` at `wait+T_KEY_LOW(300)` | `power_mgr.c:506-510` |
| `power_running(c)` | helper | `c->power >= PWR_RUN && c->power <= PWR_SETTLE` | `core_internal.h:52` |
| `IPM_OFF..IPM_FAULT_RECOVERY` | 0..10 | Diagnostic overlay (`IPM_CRANKING=3`, `IPM_RETAINED_ACCESSORY=4`, `IPM_SUSPEND_PENDING=5`, `IPM_FAST_SLEEP=6`, `IPM_DEEP_SLEEP=7`, `IPM_LOW_BATTERY_SHUTDOWN=8`, `IPM_WAKE=9`, `IPM_FAULT_RECOVERY=10`); computed in `logical_state()` | `power_mgr.h:13-25`, `power_mgr.c:556-568` |

### 1.2 Audio gate flags, latches and output fields (`Core` / `Settings` / `Outputs`)

| Field | Type | Definition / writers / readers | File:line |
|---|---|---|---|
| `audio_up(c)` | predicate | `c->power==PWR_RUN && (c->acc \|\| power_rap_keep_on(c)) && !c->soft && !c->low && !c->reboot && !c->soft_at` | `audio.c:14-16` |
| `audio_reverse(c)` | predicate | `c->reverse \|\| c->can_reverse \|\| (c->veh_host_flags&VEH_REVERSE)` | `audio.c:17-19` |
| `power_rap_applies(c)` / `power_rap_keep_on(c)` | predicates | RAP active when `lim.rap_on && !bus_run && !rap_closing && PWR_RUN && !low && !low_batt_latched && !soft && !reboot && !soft_at`; `keep_on = !acc && applies` | `power_mgr.c:274-278` |
| `power_dipped(c)` | predicate | `in.supply<=lim.low_off \|\| too_high` **and** `age(low_since)>=T_GLITCH(5)` | `power_mgr.c:273`, `core_internal.h:32` |
| `c->acc` | bool | Debounced ignition (`settle(&acc_filter, in.acc, T_ACC/T_ACC_LOST)`); overridden true by `ignition_line()` during `7E` hold | `core.h:258`, `core.c:2223-2244,2306-2319` |
| `c->low` | bool | Sustained low (or L6315 high) supply; `c->ready=false`, `drop_user_mute()`, `EVT_LOW_VOLT` | `core.h:258`, `power_mgr.c:257-265` |
| `c->ready` | bool | Set by `announce()` (`01 00 00`); cleared by `input_changes` (ACC off), `power_supply` (low), `rest()`, `ask_suspend()`, `soft_at` expiry | `core.h:258`, `core.c:523,2237,2273`, `power_mgr.c:259,283,424` |
| `c->alive` | bool | Valid framed host command (`alive()`), reset by `run()`/`rest()`; gates PB13 rise in `outputs()` | `core.h:258`, `core.c:564,1272`, `power_mgr.c:351,283` |
| `c->silent`, `c->sound_due`, `c->sound_at`, `c->quiet_why` | bool/bool/ms/cause | PA13 mute state machine: `silence()`, `sound()` (latest deadline), `quiet_for()`; cleared at `core.c:2101`; PA13 driven at `:2106-2110` | `core.h:258,263,271`, `core.c:189-203,2098-2110` |
| `c->dipped` | bool | Set with `silence(QUIET_POWER)` on raw ignition/dip; enables `QUIET_DIP` recovery | `core.h:299`, `core.c:2098-2100` |
| `c->muted`, `c->user_muted`, `c->mute_kept` | bool | Startup/return host wait; explicit user mute (`01 00 05`/`F1 05`); reverse-temporary lift that returns after reverse | `core.h:258,262`, `core.c:575-588,2251-2256`, `power_mgr.c:288` |
| `c->resuming`, `c->host_back`, `c->paused` | bool | Ignition-return wait for host; brief-loss flag; call/idle paused for panel | `core.h:259-260,293,301`, `core.c:2232-2243,245-252,2092-2095` |
| `c->soft`, `c->soft_at`, `c->notice_at` | bool/ms/ms | Soft off (`01 00 01` + `T_SHUTDOWN=1000` → `soft=true`), shutdown completion notice | `core.h:258,268,270`, `core.c:664,2272-2277` |
| `c->reboot`, `c->reboot_at` | bool/ms | Host restart (`0xAA 5D/70`, heartbeat miss, 7.1 s silence) → `ask_reboot()` | `core.h:275,321`, `core.c:561-563`, `power_mgr.c:444-452,463-465` |
| `c->host_silent` | bool | Host silence latch (`01 A1`/`A2`), survives host power cycle and suspend; only `01 A0` / `E7 00 n` releases | `core.h:258`, `core.c:203,645-647,1172` |
| `c->sound_due` | bool | A timed PA13 sound restoration is scheduled | `core.h:258`, `core.c:190-193,2101` |
| `c->gain_now`, `c->gain_from`, `c->gain_until`, `c->source_until` | uint8/ms | Active gain code and pop-free blanking windows around gain/source changes | `core.h:263,326`, `core.c:1992-2001,2048,2065` |
| `c->mute_reason`, `c->mute_more` | uint8 | PB6 mute bitmask (bits 0..7 below) and extra causes `MORE_GAIN=1, MORE_SOURCE=2, MORE_REVERSE_LAG=4, MORE_BUZZER=8` | `core.h:216,276`, `core.c:2049-2067` |
| `c->amp_at`, `c->amp_due`, `c->amp_want`, `c->amp_session` | ms/bool | One amp-start wait per powered session; `amp_due` expires at `audio_amp_delay(c)`; `amp_want` is the command to `amp_drive()` | `core.h:271,275`, `core.c:205,254-270,556-559,2008-2032,2102` |
| `c->amp_on_at`, `c->amp_off_at`, `c->amp_off_until`, `c->amp_explicit_off`, `c->amp_off_host` | ms/bool | Amp transition timestamps, off hold, saved explicit-off latch, host-originated stop | `core.h:271,275,298`, `core.c:1959-1972,2007,2033-2043`, `power_mgr.c:298` |
| `c->warm` | bool | Host kept power since PB13 last rose; selects `AudioOptions.amp_warm_ds` | `core.h:278`, `core.c:1963`, `audio.c:30` |
| `c->crank_held`, `c->crank_mute_logged` | bool | `POLICY_CRANK_MUTE` mute held while `v<=low_off` plus `T_CRANK_HOLD=300`, `EVT_CRANK_MUTE` once per episode | `core.h:293,292`, `power_mgr.c:250-252`, `core.c:2023-2025,2056` |
| `c->mute_more`, `c->beep_more`, `c->beep_off`, `c->out.beep` | uint8/bool | Shared TIM6 buzzer (`PA12`) and IR (`PA11`) ownership; IR preempts buzzer | `core.h:276-277,153`, `core.c:275-295`, `board.c:638-653` |
| `c->out.{unmute,mute,amp,antenna,gain0,gain1}` | `Pin` | `PIN_LOW=0`, `PIN_HIGH=1`, `PIN_RELEASED=2` (input/Hi-Z). PB6, PA13, PB13, PB7, PF0, PF1 | `core.h:149-162`, `board.c:68-90,577-591` |
| `c->heartbeat`, `c->heartbeat_at` | uint8/ms | Heartbeat seconds (`0xFF`=off, `NONE`), armed by `06 20 n` | `core.h:286,321`, `core.c:1192,2295`, `power_mgr.c:444` |
| `c->dirty`, `c->dirty_at`, `c->save_outstanding`, `c->save_failures`, `c->saves` | bool/ms/uint8/uint16 | Settings save deferral, retry throttle and wear telemetry | `core.h:280,282,310`, `core.c:174,905-913,2355-2364` |
| `c->audio` | `AudioLog` | 40-entry ms timeline, counters, supply minima and mute-duration tracking | `core.h:194-211`, `audio.c:64-128` |
| `Settings.lines` | uint8 | `LINE_AMP=1`, `LINE_ANTENNA=2`, `LINE_HANDBRAKE=0x10`, `LINE_STEER_OPT=0x40`, `LINES=0x13` | `core.h:119,128-130` |
| `Policy` / `POLICY_*` | 24 B / bitmask | `flags` bit0 gamma=1, bit1 `CRANK_MUTE`=2, bit2 `HW_RECOVERY`=4, bit3 `BUS_CHECK`=8, bit4 `AMP_ALWAYS_ON`=16, bit5 `REV_MUTE`=32, bit6 `DBL_DELAY`=64; `mute_lead_ds` (offset 16), `amp_on_ds` (17), `amp_off_ds` (18), `temp_mute_ds` (19), `beep_ms_10` (21) | `core.h:18-38,185` |
| `AudioOptions` / `AUDIO_*` | 24 B / bitmask | `source_gain[7][2]` (0..13), `call_gain`(14), `reverse_gain`(15), `gain_mute_10ms`(16), `source_mute_10ms`(17), `amp_rest_ds`(18), `amp_start_ds`(19), `amp_warm_ds`(20), `reverse_lag_ds`(21), `flags`(22), `spare`(23); `AUDIO_KEEP_BEEP=1, AUDIO_BEEP_LONG=2, AUDIO_BEEP_WARN=4, AUDIO_BEEP_IS_OFF=8` | `core.h:46-61`, `audio.c:7-13` |
| `PowerPolicy` | 36 B | Versioned intelligent power management, all-zero = STOCK; `flags` `PWR_FLAG_*` (`RAP_DOOR=1`, `RAP_CAN_ACC=2`, `ADAPTIVE_SLEEP=4`, `SLEEP_ADC=8`, `WAKE_LOOP_GUARD=16`, `LOW_BATT_DEEP=32`, `CRANK_PROTECT=64`) | `core.h:96-109`, `power_mgr.h:49-58` |

### 1.3 Timestamps, timing constants and diagnostic codes

| Constant / field | Value (ms unless noted) | Role and location |
|---|---|---|
| `T_ACC`, `T_ACC_LOST`, `T_REVERSE`, `T_BRAKE` | 20, 500, 5, 50 | Input debounce (`core_internal.h:19`, `core.c:2223-2224,2245,2267`) |
| `T_MUTE_PIN` | 10055 | PA13 debug-to-mute handover (`core_internal.h:20`, `core.c:2106`) |
| `T_SOUND`, `T_AMP_FREE`, `T_AMP_OFF`, `T_SOUND_BACK`, `T_SOUND_REVERSE` | 3000, 4500, 90, 3900, 900 | Startup sound, early explicit amp request, amp-off post-mute hold, dip recovery, reverse sound (`core_internal.h:21`, `core.c:2100`, `audio.c:31`, `core.c:263`) |
| `AMP_DELAY` | 6500 | Default delay from `01 00 00` to PB13 rise (`audio.h:7`, `audio.c:31`) |
| `T_SUPPLY_COLD`, `T_SUPPLY_CUT`, `T_HOST`, `T_KEY`, `T_FIRST` | 200, 5000, 1000, 800, 85 | Cold/restart power sequencing (`core_internal.h:22,26`, `power_mgr.c:441,462-468,489-495`) |
| `T_ALIVE`, `CYCLE_LIMIT`, `T_KEY_COLD`, `T_KEY_WARM`, `T_KEY_LOW` | 7100, 10, 250, 2250, 300 | Host silent restart cap; wake and resume key pulses (`core_internal.h:23,27-28`, `power_mgr.c:463-465,476,507-509`) |
| `T_ACC_OFF`, `T_OFF_SOON`, `T_ASK_LIMIT`, `T_REMIND`, `T_CONFIRM_LIMIT` | 30000, 1400, 120000, 3000, 125000 | RAP/suspend timers (`core_internal.h:24-25`, `power_mgr.c:435-439,482-483,469`, `core.c:1247`) |
| `T_SUSPEND`, `T_SUSPEND_OFF`, `T_DEEP_OFF`, `T_DEEP` | 5100, 100, 11850, 120000 | Sleep timing (`core_internal.h:25-27`, `power_mgr.c:319,321,498-503`) |
| `T_UNMUTE`, `T_TEMP_MUTE`, `T_TEMP_SOUND`, `T_SHUTDOWN`, `T_BEEP` | 900, 2900, 2050, 1000, 60 | Mute lag, temp silence, shutdown, beep (`core_internal.h:28`, `core.c:602-605,2062,2272`, `core.c:272`) |
| `T_LOW`, `T_OK`, `T_LOW_LEAST`, `T_GLITCH`, `T_CRANK_HOLD` | 500, 1200, 1110, 5, 300 | Supply debounce, minimum low duration, glitch detection, crank hold (`power_mgr.c:149-150`, `core_internal.h:31-33`, `core.c:267`, `power_mgr.c:250-252`) |
| `T_SAVE`, `T_BUS_FLUSH`, `T_SAVE_GAP`, `SAVE_RETRIES` | 2000, 6, 10000, 3 | Flash deferral/throttle (`core_internal.h:35-36`, `core.c:2360-2363`) |
| `core_age(c,since)` | `c->now - since` (uint32 wrap) | Monotonic ms age (`core.h:343`); `left()` in `audio.c:5` uses `(int32_t)(until-c->now)>0` |
| `hold_ages(c)` | clamp at `0x40000000` every `0x100000` ms | Long-idle timestamp wrap guard; 34 fields (`core.c:2176-2195`, `core.c:2334`) |
| `QUIET_NONE..QUIET_DIP` | 0..9 | `QUIET_NONE=0, DEBUG=1, POWER=2, HOST=3, START=4, TEMP=5, SOURCE=6, PULSE=7, REVERSE=8, DIP=9`; `QUIET_REVERSE` **never assigned** (`core.h:213`, `audio.c:58-62`, `docs/protocol.md:197`) |
| `AMP_IS_OFF..AMP_INHIBITED` | 0..5 | `0` off, `1` pending, `2` warming, `3` on, `4` stopping, `5` inhibited (`core.h:214`, `audio.c:39-57`) |
| `EVT_BOOT..EVT_WAKE_REFUSED` | 1..21 | Event log codes incl. `EVT_AMP=13` (`AMP_ON=1, AMP_POWER=2, AMP_HOST=0`), `EVT_MUTE=14` (`mute_reason`), `EVT_CRANK_MUTE=12`, `EVT_BOOTLOADER=10` (`core.h:179-184`, `core_internal.h:61`) |
| `TRACE_*`, `TRACE_MAX` | 0..18, 32, 33; 40 | Audio timeline signal IDs; `TRACE_AMP_REQUEST=32`, `TRACE_AMP_BLOCKED=33` (`core.h:195-201`) |

### 1.4 Abbreviated PB6 `mute_reason` bit layout (`core.c:2049-2066`)

| Bit | Condition | Line |
|---|---|---|
| 0 | `c->muted \|\| c->user_muted` | `core.c:2054` |
| 1 | `temp_mute_until` running | `:2055` |
| 2 | `crank_held` | `:2056` |
| 3 | `rev_mute \|\| rev_lag` | `:2057` |
| 4 | `POLICY_AMP_ALWAYS_ON`? No — `pol->amp_on_ds && out->amp==HIGH && age(amp_on_at)<amp_on_ds*100` (amp warm-up) | `:2058` |
| 5 | `c->amp_off_until` (amp stopping hold) | `:2059` |
| 6 | `!on \|\| !alive` | `:2060` |
| 7 | `c->lagging \|\| gain_mute \|\| source_mute` | `:2065` |

`PB6 (Outputs.unmute)` is **active high** (`PIN_HIGH` = sound enabled, `PIN_LOW` = silence); `PA13 (Outputs.mute)` is **active high silence** (`PIN_RELEASED` = SWD/AF0 debug while `c->now<T_MUTE_PIN` or at handover). `PB13 (amp)` and `PB7 (antenna)` are active high, `PIN_RELEASED` / `PIN_LOW` off (`specifications/head-unit.md:20,27-28`, `core.c:2067-2068,2109-2114`).

### 1.5 GPIO/register map (`board.c:68-90,303-306,345-362,577-621`)

| Signal | Board pin / register write | Initial mode (`pins_setup`) | Sleep state | Source |
|---|---|---|---|---|
| PB6 sound enable | `GPIO(B,0x18)` BSRR, mode `GPIO(B,0x00/0x04)` | `MODE_OUT`, low | `PIN_LOW` (driven) | `board.c:578-586`, `core.c:2109-2110` |
| PA13 second mute / SWD | `GPIO(A,0x18)`, AF `GPIO(A,0x24)=0x10000440u` + `GPIO(A,0x00)` bits 26..29 | `MODE_AF` (SWD) until `T_MUTE_PIN` | `PIN_LOW` if previously driven (never SWD during sleep) | `board.c:352-353,588-590`, `core.c:2103-2110` |
| PB13 amp enable | `GPIO(B,0x18)` BSRR | `MODE_OUT`, low | `PIN_RELEASED` (input) | `board.c:582-586`, `power_mgr.c:343` |
| PB7 antenna supply | `GPIO(B,0x18)` BSRR | `MODE_OUT`, low | `PIN_RELEASED` (input) | `board.c:582-586`, `power_mgr.c:343` |
| PF0/PF1 gain code | `GPIO(F,0x18)` BSRR + `GPIO(F,0x00)` bits 0..3 in **one** write | `MODE_OUT`, low (`G0`) | `PIN_RELEASED` (input) | `board.c:79-90,587`, `power_mgr.c:342` |
| PB14/PB3/PB15 host power/key | `GPIO(B,0x18)` BSRR | `MODE_OUT`, PB15 high (`odr15=1`) | PB14/PB3 low in `PWR_DEEP`, PB15 as driven by `cut()` | `board.c:346-361`, `power_mgr.c:300,336` |
| PA12 buzzer / PA11 IR | TIM6 `wave_handler()` `GPIO(A,0x18)` bits 28/27 | `MODE_OUT` | `stop_wave()` sets PA12 low | `board.c:153-175,638-653` |

`apply()` iterates `map[]` in a fixed order: **PB14, PB3, PB15, PA8, PB6, PC13, PC14, PC15, PB13, PB7**, then `gain_pins(PF0,PF1)`, then PA13 (`board.c:578-590`). Therefore within a single tick that asserts mute and changes amp, **PB6 is written before PB13 and PB7**, and **gain pair before PA13**.

---

## 2. Exact GPIO sequencing by lifecycle event

### 2.0 Rules that make sequencing deterministic

1. `core_tick()` advances `c->now` once per `service_tick` (1 ms SysTick, `board.c:816-822`, `core.c:2326`) and runs `input_changes → power_step → outputs → audio_record → save request`; `apply(&core.out)` runs immediately after (`board.c:820-821`). Exact-equality triggers (`power_mgr.c:266,468,507-508`) are therefore reliable on this architecture but fragile under any non-1 ms tick.
2. PB13 **never** rises unless `PWR_RUN`, `audio_up(c)`, `c->alive`, `c->ready`, `!c->amp_off_at`, `audio_amp_delay(c)` elapsed, and (`c->amp_want` or `POLICY_AMP_ALWAYS_ON` + `!amp_explicit_off + amp_session + !amp_due`) (`core.c:2005,2027-2032,2102`; `audio.c:14-16,28-32`).
3. PB6 falls **before** PB13 falls on power loss: `core.c:2098` asserts `silence(QUIET_POWER)` on the first raw ignition/dip tick, while `amp_drive(false)` waits `amp_hold(c, lost ? T_AMP_OFF : 0) = max(mute_lead_ds*100, amp_off_ds*100, 90 ms)` (`core.c:2035,1968-1972,2042`).
4. `announce()` (`01 00 00`) does not restart an active amp wait or push back an active PA13 deadline (`core.c:553,556,556-559`; `core_test.c:147-149`).

### 2.1 Cold boot (ignition on, Android starts)

| Step | Time / condition | First line(s) to change | Evidence |
|---|---|---|---|
| 1 | Reset / `board_boot()` | `pins_setup()`: PB6/PB7/PB13/PF0/PF1 `MODE_OUT` low; PB14/PB3 low, PB15 high; PA13 `MODE_AF` (SWD) | `board.c:345-362,719` |
| 2 | `core_init()` → `out.mute=PIN_RELEASED`; `power_init()` → `cut(200)` → `rest()` | PB6 low, PB13 low (spurious `EVT_AMP(2)` if already low), PB7 low, PF0/1 low; PA13 stays **released** | `core.c:2300`, `power_mgr.c:522-529,282-302`, `core.c:1959-1966`, `board_audio_test.py:37-41` |
| 3 | `t=200` / `1200` / `2000` / `2085` ms | PB14 (supply) high → PB3 (host power) high → `run()` PB15 released → PB15 high | `power_mgr.c:489-495,349-353,441-443`, `scenarios/drive.txt:4-5` |
| 4 | Host `01 AA 60` + `01 00 00` (`announce()`) | `ready=true`, `antenna(true)` → **PB7 high** (if `LINE_ANTENNA`), `amp_session=amp_due=true; amp_at=now`; PB6 rises at `+T_SOUND(3000)` unless PA13 takeover forces `QUIET_START` | `core.c:513-560,645-647,554`, `scenarios/audio.txt:4001,4100-4102`, `core_test.c:128-131` |
| 5 | `t=10055` ms | **PA13** `PIN_RELEASED → PIN_HIGH` (silent), `silent=true`, `quiet_why=QUIET_START`; next host `01 A0` or `sound_due` lowers PA13 | `core.c:2106-2110`, `scenarios/audio.txt:10055 expect mute on`, `:10301 expect mute off`, `core_test.c:155-156` |
| 6 | `amp_at + audio_amp_delay()` (default **6500 ms**; example `4101+6500=10601`) | **PB13 high**; if `policy.amp_on_ds>0`, PB6 falls in the **same tick before PB13** (apply order) for `amp_on_ds*100` ms (`mute_reason` bit 4) | `core.c:2032,2058,2067`, `audio.c:28-32`, `scenarios/audio.txt:10601`, `core_test.c:978-979`, `compare.py:490-500` |

### 2.2 Warm reboot / MCU restart while Android active

* `reset_evidence()` (`board.c:660-676`) reads `RCC(0x24)`, maps cause 1/2/3/4, increments `retained.boots`, breaks crash streak only on power reset; `core_tick` first boot logs `EVT_BOOT` and `WAKE_WATCHDOG` if cause 2 (`core.c:2321-2325`).
* **Firmware cannot keep Android powered across an MCU reset:** `power_init()` → `cut(T_SUPPLY_COLD=200)` drives `out.supply=PIN_LOW` (PB14) and `out.host_power=PIN_LOW` (PB3) (`power_mgr.c:528,296-302`). With external hold-up on PB14, host link still needs a fresh `01 AA 60/56` + `01 00 00` handshake after ~2.0 s + 85 ms. Trial mode (`trial.c:20-42,72-111`) may force handover to bootloader after `TRIAL_MS=300000` of ignition-on good-supply time (20 slices × 15 s) unless `TRIAL_ANSWERS>=2` within `TRIAL_ANSWER_MS=1500` or `TRIAL_KINDS=3` kinds over `TRIAL_TALK_MS=60000` (`trial.h:12-33`).
* GPIO order on restart repeats §2.1 steps 1–6; PB13 cannot rise before a fresh `amp_session` and `audio_amp_delay()`. `scenarios/reset.txt` restarts at 100/700/1500/6100/45000/230000 ms; `core_test.c:2166`, `integrity_test.py:261-331`, `trial_test.py:139-385`.

### 2.3 Ignition ON

* `ignition_line()` (`core.c:2306-2319`) uses active-low PB12 (`board.c:542`); `settle(&acc_filter, in.acc, T_ACC=20)` → `c->acc=true`, `soft/soft_at/notice_at=0`, `off_limit=power_eff_rap_ms(c)`, `EVT_ACC_ON`, `power_on_acc()`, and `muted=resuming=true; host_back=brief` if `c->alive` (`core.c:2224-2244`).
* From `PWR_SLEEP`/`PWR_DEEP`: `woken(c,T_KEY_COLD=250)` clears `out.sleep`, drives **PB7/PB13 low and PC13/PC14/PC15/PF0/1 high-Z→redriven** on next `outputs()`, then `PWR_WAKE`: PB15 low at `wait`, PB14/PB3 high at `wait+100`, `run()` + PB15 high at `wait+300` (`power_mgr.c:398,412,506-510`).
* Audio return: unmute at `settled(c)` (short loss <1.1 s without host) or `T_ALIVE=7100` (`power_mgr.c:460-462`; `core_test.c:667-669`); PB13 rises `amp_warm_ds*100` (if `c->warm`) or `audio_amp_delay()` after `announce()` sets `amp_session` (`core.c:556-559`, `audio.c:28-32`; `core_test.c:620-626`). `pm.host_wake_hold` gates stock table commands for `T_PANEL_AGAIN=1230` ms after ignition settle (`power_mgr.c:456-459`, `core.c:652,689`).

### 2.4 Ignition OFF (with / without retained accessory power)

| Order | Line | Timing / rule | Evidence |
|---|---|---|---|
| 1 | **PB6 low** (and PA13 silent) | On **first raw tick** `!c->in.acc && !power_rap_applies(c)` → `silence(QUIET_POWER); dipped=true` — before 500 ms debounce agrees | `core.c:2098`, `core_internal.h:19`, `core.c:2223` |
| 2 | `c->acc=false`, `ready=false`, `heartbeat=NONE`, `lost_at`, `drop_user_mute()` | After `T_ACC_LOST=500` (or 1 s tick), `EVT_ACC_OFF` | `core.c:2233-2243`, `scenarios/drive.txt:14-17` |
| 3 | **PB13 low** | Held `amp_hold(c, lost ? T_AMP_OFF(90) : 0)` = `max(mute_lead_ds*100, amp_off_ds*100, 90 ms)` from mute edge; `EVT_AMP(AMP_POWER=2)` | `core.c:2034-2043,1968-1972,2098`, `core_test.c:621-624,632-634`, `scenarios/audio.txt:13100→13401` |
| 4 | PB7 antenna low | 3.1 s after ignition loss (`T_...` tested `core_test.c:674-676`), or returns with panel | `core_test.c:674-676` |
| RAP path | PB6 low only when RAP ends | If `power_rap_keep_on(c)` true, PB6/PB13/PB7/PF0/1 stay live; `ask_suspend()` first sets `rap_closing=true`, PB6 low + `silence(QUIET_POWER)`, then next pass drives PB13 low and enters `PWR_ASK` | `power_mgr.c:274-278,417-429`, `scenarios/power.txt:19-24`, `core_test.c:632-634` |
| Sleep | PB7/PB13/PF0/1/PF? released, PB6 low, PA13 low | `fall_asleep()` → `out.amp=out.antenna=out.gain0=out.gain1=PIN_RELEASED`, `out.sleep=true` | `power_mgr.c:338-348`, `core.c:2111-2114`, `core_test.c:166-170` |

### 2.5 Rapid ignition cycling / `7E` ACC hold / simultaneous inputs

* Raw edges reset `Debounce.age` (`core.c:409-415`), so <20 ms ON or <500 ms OFF glitches are ignored (`scenarios/simultaneous.txt:14-16`, `core_test.c:...`).
* `ignition_line()` (`core.c:2306-2319`) implements the stock `7E` delay: after `loss_ticks > delay`, `acc_held` is true and `c->in.acc` is overridden true; `acc_hold_mute` asserts in the final 4 s → **PB6 muted early** (`core.c:2098`) while RAP still holds PB13 high. `core_test.c:634` (`F1 01 18 20`, `acc_lost`, 3200 ms → `PWR_ASK`, amp low).
* If PB13 stopped, `audio_amp_resting()` (`audio.c:33-38`, `AudioOptions.amp_rest_ds*100`) and `c->amp_off_at` (`core.c:2007,2031`) prevent a rise until the rest expires; `audio_amp_state()` reports `AMP_PENDING` with remaining time (`audio.c:39-57`; `core_test.c:1104-1107`).
* Soak: `core_test.c:1147-1182` (400,000 ms command/fault fuzz + 300 ignition cycles) asserts amp never rises while down, never outlives 5100 ms hold, `PB6 == (mute_reason==0)`, `settings_valid()`, `amp_starts>=300`.

### 2.6 Suspend / resume (Android suspend, PA10 host-serial wake, PA15 CAN wake)

* `ask_suspend()` (`power_mgr.c:417-429`): **PB6 low + `silence(QUIET_POWER)` first**, `out.panel=PIN_LOW`, `ready=false`, `heartbeat=NONE`, `out.acc_out=PIN_LOW`, `ev0(0)`, `ev(0x89,0x53)`, `amp_off()`, `amp_drive(false,AMP_POWER)` (**PB13 low**), `antenna(false)` (**PB7 low**), `enter(PWR_ASK)`. PF0/1 stay driven until `fall_asleep()` releases them.
* `power_reply()` strictly sequences `5F → PWR_CONFIRM`, `61 → PWR_SETTLE`, `62 → PWR_SUSPEND` (`power_mgr.c:513-521`); `suspending()` handles ACC-return cancellation (`resume(T_KEY_WARM=2250)`), reminders and `suspend_left()` timeout → `fall_asleep(SHUT_ANDROID_TIMEOUT,true)` (`power_mgr.c:435-439,472-485`). `PWR_SUSPEND` finishes at `T_SUSPEND=5100` or `T_SUSPEND_OFF=100` even if ACC returns (`power_mgr.c:498-501`).
* Sleep current/low checks: `sleep_adc_sample(1,...)` every `out.sleep_adc_s` (`board.c:548-555`), `SLEEP_BAD_MAX=3` → `SHUT_LOW_BATT`/`SHUT_FAULT` + `power_off()` (`power_mgr.c:223-238,336`). PA10 host wake requires 48 PA3 samples <114 at 100 ms (4.8 s) then 7 falling edges (`board.c:514-534`, REL-D1 `HOST_ADC_FAILED=255`); PA15 CAN wake requires 3 edges in 50 ms + `CAN_FLAG_WAKE_EXTI` (`board.c:104-114,455`, `power_mgr.c:391`). Both are rate-limited by `parked_wake_allowed()` (`power_mgr.c:360-382`).
* Evidence: `scenarios/power.txt:26-50`, `scenarios/silent-host.txt:1-11`, `scenarios/wake.txt`, `scenarios/drive.txt:18-31`, `core_test.c:639-643,1627-1630,1718-1723,2146-2152,2379-2439`, `board_audio_test.py:75-99`.

### 2.7 Android restart while MCU active

* Triggers: `01 AA 5D/70` (`power_command`, `core.c:599`), `06 20 n` heartbeat timeout `heartbeat*1000+T_BEAT(500)` (`power_mgr.c:444`), or `!alive` for `T_ALIVE=7100` with `cycles<CYCLE_LIMIT=10` (`power_mgr.c:463-465`).
* **First line:** `ask_reboot(c)` calls `amp_off(c)` (`core.c:561-563`), clearing `amp_session/amp_due/amp_want`; PB6 drops as `mute_reason` gains bits (`:2054,2060`), PB13 falls after `amp_hold(c,T_SHUTDOWN=1000)` (`power_mgr.c:445-452`). `ev0(0)`, `cut(T_SUPPLY_CUT=5000)` → PB14/PB3 low for 5 s, then PB14 high (`T_HOST=1000`), PB3 high (`T_KEY=800`), `run()`.
* `EVT_HOST_RESTART` counted per cycle; cap stops repeated cycling (`power_mgr.c:436-438`). `scenarios/silent-host.txt:12-15` (heartbeat `06 20 03` at 903000 → supply off 907700, back 913000), `core_test.c:630`, `core_test.c:2146-2152`. Host-silent latch `host_silent` survives this whole cycle until `01 A0` (`core_test.c:1032-1046`).

### 2.8 Updater / SWD handover (bootloader), trial rollback and crash streak

* Triggers: `0xEB 00 01` with `!veh_moving` (`core.c:1174` → `EVT_BOOTLOADER(0)`, `out.bootloader=true` → `board.c:885`), hardware recovery chord (`POLICY_HW_RECOVERY` + both panel ladders `<0x40` for 1500 ms, `core.c:2213-2218` → `EVT_BOOTLOADER(1)`), `TRIAL_HANDOVER` (`board.c:838-841`), or `retained.streak>=CRASH_LIMIT=8` in `board_boot()` (`board.c:698` → `enter_bootloader()`).
* `handover(save_pending, restore_host)` exact order (`board.c:317-325`):
  1. `pin(P(B,6),PIN_LOW)` — **PB6 first** (`:318`)
  2. `if(core.out.mute!=PIN_RELEASED) pin(P(A,13),PIN_HIGH)` — PA13 silent (`:319`)
  3. `stop_wave()` — PA12 low, TIM6 off (`:320`, `:171-175`)
  4. `pin(P(B,13),PIN_LOW)` — **PB13 low** (`:321`)
  5. if `restore_host` (trial/handover): `PB14=PB3=PIN_HIGH` (`:322`)
  6. if `(core.dirty||save_pending)&&core_can_save(&core)` → `store_save(&core.set)` (`:323`)
  7. `enter_bootloader()` (`:324`): `retained.running=0`, `set_boot_flag()` (`0x08001E00`), `IWDG(0)=0xAAAA`, `IRQ_DISABLE()`, `SYSTICK(0)=0`, `NVIC_DISABLE=~0`, `EXTI(0)=0`, `peripherals_off()`, **PA13/PA14 restored to AF0/SWD** via `ga[9]=0x10000440u; ga[0]=(ga[0]&~0x3C000000u)|0x28000000u` (`board.c:295-313`), `clock_to_hsi()`, remap to `0x08000000`.
* `trial.c` rollback: `TRIAL_PAGES=4 × 512 B` at `0x0800E800`, header words `[id, ~id, sequence, TRIAL_MAGIC]` with magic written last (`trial.c:59-61`), `TRIAL_TICK` appended before each 15 s slice (`TRIAL_MARKS=20`, `TRIAL_RETRY_MARKS=8`, `trial.h:12-25`), `TRIAL_FELL` on handover, `TRIAL_CONFIRMED` via `F4 04` two-step (5 s arm, `core.c:946-954`, `board.c:843-848`) or proven link (`trial.c:76-111`).
* Evidence: `board_audio_test.py:37-72` `check_handoff` samples the exact boot-flag write and asserts `[PB6,PB13,PA12,PB14,PB3]==[0,0,0,1,1]` and `TIM6` stopped; `docs/audio-board-validation.md:20`; `integrity_test.py:261-331,407-478`; `trial_test.py:139-385`.

### 2.9 Supply dip / crank

| Stage | Trigger | First line / timing | Evidence |
|---|---|---|---|
| Glitch | `power_dipped()` `v<=low_off(64)` for `>=T_GLITCH=5 ms` | **PA13 silent + PB6 low** immediately (`core.c:2098`), `c->dipped=true`; PB13 held per `amp_hold` | `power_mgr.c:273`, `core_internal.h:32`, `scenarios/audio.txt:12600→12605,13100→13401` |
| Low latch | `age(low_since)>=lim.low_ms` (`T_LOW=500` or `crank_max_ds*100`) | `c->low=true`, `ready=false`, `lost_at`, `drop_user_mute()`, `EVT_LOW_VOLT`; PB13 low after lead | `power_mgr.c:257-265`, `scenarios/low-supply.txt:4-7`, `core_test.c:889-893` (499..610 ms sweep) |
| Crank mute | `POLICY_CRANK_MUTE` + `v<=low_off`, released 300 ms after `v>=low_on` | PB6 bit2 `mute_reason`, `EVT_CRANK_MUTE` once per episode | `power_mgr.c:250-252`, `core.c:2023-2025,2056`, `core_test.c:670-673` |
| Recovery | `age(ok_since)>=lim.ok_ms` (`T_OK=1200`) **and** `age(low_at)>=T_LOW_LEAST(1110)+ok_ms` | `c->low=false`, `lag()` (`T_UNMUTE=900` or `unmute_lag_ds*100`); short dip uses `QUIET_DIP` + `T_SOUND_BACK(3900)-acc_back_ms` | `power_mgr.c:267-269`, `core.c:2100`, `core_test.c:673,849`, `scenarios/low-supply.txt:8-9` |
| Crank weak | `crank_win_cnt>crank_max_retries` in `T_CRANK_WINDOW=60000` | `latch_low(pm)` → battery protection | `power_mgr.c:190-221`, `core_test.c:2137-2152` |

### 2.10 Sustained low-voltage / battery disconnect

`core_can_save()` (`core.c:2279`) blocks flash whenever `c->low || in.supply<=power_eff_low_off(c)`. With `PWR_FLAG_LOW_BATT_DEEP`, `low_ends_run()` (`power_mgr.c:186-188`) forces `ask_suspend()` at ignition-off (`power_mgr.c:469`), blocks ACC-return resume (`power_mgr.c:447,474`), and latch clears only once healthy for `ok_ms` and `!crank_weak()` (`power_mgr.c:271`). `ADC_STUCK=50` zeros → `adc_fault` (`power_mgr.c:246-247`), but a **frozen non-zero** reading is undetected (§4.2 / REL-002). Asleep: 3 bad samples in a row → `SHUT_LOW_BATT`/`SHUT_FAULT` and `power_off()` (`power_mgr.c:223-238`, `scenarios/power.txt:37-50`). Whether B+ loss leaves enough energy for the final PB6→PB13 sequence is **unmeasured hardware behavior**.

### 2.11 DSP / amplifier init failure (not modeled)

**Not modeled in firmware.** There is no amp fault/protect pin, no current or temperature telemetry, no I2C/SPI/UART DSP control bus from the MCU, and no DSP readiness handshake. `PB13` is a one-way enable; `audio_amp_state()` (`audio.c:39-57`) derives `AMP_IS_ON` purely from `out.amp==PIN_HIGH` after `amp_on_ds*100` elapsed — it **cannot** observe whether an external amplifier actually started. `F1 02` SoC temperature (`core.c:838-847`) and `PC15` fan are Android/SoC thermal, not amplifier thermal. `fault_capture()` (`board.c:202-215`) handles only CPU exceptions, retaining `fault_pc/lr/sp/ipsr` and escalating to bootloader after 8 faults. See REL-009 and `docs/audio-checklist.md:66-67`.

### 2.12 Host heartbeat loss

`06 20 n` sets `c->heartbeat=n`, `c->heartbeat_at=c->now` (`core.c:1192`; `NONE=0xFF` disables, `core.c:2295`). `running()` (`power_mgr.c:444`) triggers `ask_reboot()` when `age(heartbeat_at)>=heartbeat*1000+T_BEAT(500)` → **PB6 low first**, PB13 low after `amp_hold`, PB14/PB3 low after `amp_hold(c,1000)` + notice. `scenarios/silent-host.txt:12-15` and `trial_test.py` silent-host cases verify. A chatty host that keeps sending valid frames but stops heartbeats is detected; a chatty host that never sends `01 00 00` is **not** (§3.7 / REL-003).

### 2.13 Exact edge-timing evidence from `scenarios/audio.txt` trace

`./build/openfyt-scenario target/n32g031/scenarios/audio.txt` (23 checks) produced these exact edges:

| ms | Edge / `mute_reason` | Cause |
|---|---|---|
| 0 | `sound off`, `mute released`, `amp off`, `gain0/1 off`, `mute_mask 65` (0x41) | Cold start: PB6 low, PA13 SWD, PB13 low, `!on/!alive` |
| 4000 / 4001 | `01 AA 60` → `sound on`, `mute_mask 0` | `power_command` → `unmute()` |
| 4100 / 4101 | `01 00 00` / `01 00 57`, `F1 01 11 04` (`gain_mute_10ms=4`), `F1 01 12 03` (`mute_lead_ds=3`), `F1 01 10 20` (`unmute_lag_ds=32`) | Configures amp and mute windows |
| 10055 | `mute on` (PA13 asserted) | `T_MUTE_PIN`, `QUIET_START` |
| 10300 / 10301 | `01 00 A0` → `mute off` | `host_silence(false)` → `sound(c,0)` |
| 10601 | `amp on` (**4101+6500**), `sound off`, `mute_mask 16` | PB13 rise + `amp_on_ds=4` → 400 ms PB6 blanking |
| 11001 | `sound on`, `mute_mask 0` | 400 ms warm-up elapsed |
| 11101 | `sound off`, `mute_mask 1` | `F1 05 01` user mute |
| 11200 / 11206 | `reverse on` → `mute_mask 9` (bit0+rev_mute) | `T_REVERSE=5`; `POLICY_REV_MUTE` |
| 11301 | `F1 05 00` → `mute_mask 136` (0x88: rev_mute + unmute lag 3200 ms) | Explicit unmute while reversing |
| 12200 / 12307 | `reverse off` → `mute_mask 8` then `sound on`, `mute_mask 0` | Reverse lag expiry |
| 12401 | `gain0 on`, `gain1 on` | `0B 05 03` → PF0/PF1 pair |
| 12500 / 12511 | `beep on` / `beep off` | `01 00 52` → `T_BEEP=60`; `01 00 53` disables |
| 12600 / 12605 | `supply 40` → `mute on`, `mute_mask 96` (0x60: amp stopping + `!on`) | `T_GLITCH=5` dip detection |
| 13100 | `sound off`, `mute_mask 96` | `T_LOW=500` → `c->low` |
| 13401 | `amp off`, `mute_mask 64` | 300 ms `mute_lead_ds` hold from PB6 fall |

---

## 3. Concurrency hazards audit

### 3.1 Interrupt vs main-loop shared state

| Shared object | ISR writer(s) | Main-loop reader/writer | Protection / verdict | Evidence |
|---|---|---|---|---|
| `brd.ticks` | `tick_handler` (`board.c:95`) | `brd.done!=brd.ticks` (`:886`), `service_tick` `++brd.done` (`:817`) | 1 ms monotonic; single-producer flag; **safe** | `board.c:95,817,886` |
| `brd.host_edges`, `brd.bus_wake_edges`, `brd.bus_wake_first` | `exti_handler` (`board.c:96-115`) | `host_activity()` read-then-zero (`:531-533`), `sample()` `bus_wake_edges>=3` then `=0` (`:545-546`), `slow_down()` zero (`:450`) | **No `cpsid i` around read-then-zero**: edge arriving between check and clear is lost (extra edge required); wake may be delayed, never stuck audio. Overlap `SM-09`. | `board.c:96-115,445-453,514-546` |
| `brd.host_idle`, `brd.bus_idle`, `brd.bus_err_rearm`, `brd.bus_dma_wraps` | `host_handler` (`:122-129`), `bus_handler` (`:130-151`), `dma_bus_handler` (`:116-121`) | `poll_rx()` (`:741-815`), `board_main` WFI guard (`:908-913`) | Flags volatile; `bus_err_rearm` cleared under `IRQ_DISABLE()` (`:748-756`); DMA wrap sampled with `IRQ_DISABLE()` atomic snapshot (`:783-792`); **safe with small counter-loss window** | `board.c:116-151,741-815,908-913` |
| `core.bus_head/bus_tail/bus_sent`, `baud_mark[]`, `baud_q_head/tail`, `baud_hold` | `bus_handler` calls `core_bus_tx(&core)` **only if `brd.pa14_tx`** (`:146-150`) | `core_bus_tx()` only if `!brd.pa14_tx` (`:897`), or under `cpsid i` when `pa14_tx` (`:898-906`), or in baud drain under `cpsid i` (`:622-637`) | **Externally serialized, not internally atomic** (`core.c:159-172`); correctness depends on call-site gating; `core_bus_swd_dropped()` only on `!pa14_tx` path | `board.c:146-150,622-637,892-906`, `core.c:146-172` |
| `adc[CHANNEL_COUNT]` | DMA CH1 circular scan (`board.c:380-398`) | `byte_of()` in `sample()` (`:475,557`) | Volatile 32-bit words; **no freshness counter / double buffer**; sentinel `adc[9]=UINT32_MAX` only rejects pre-start stale scan; frozen non-zero value undetectable (REL-002) | `board.c:59,380-398,475,537-559`, `power_mgr.c:246-247` |
| `core.out`, `core.now`, `c->audio` | Main loop only (`core_tick`, `apply`) | `audio_record`, `audio_diag`, `audio_stats`, `audio_trace` from main loop / `core_byte` → `command` in `poll_rx` | **No ISR writes audio state**; `core_byte` → `command()` executes inside `poll_rx()` main-loop context (`board.c:776-777`), so no true concurrency on `Core` audio fields | `board.c:741-781,820-821`, `core.c:2320-2364` |
| `core.heard`, `core.steady`, `core.out.save`, `core.confirm_request` | `command()` ORs `heard` (`core.c:1187`); `service_tick` clears (`:834`), sets `steady` (`:836`), sets `brd.save_pending` (`:823`) | `trial_tick()` (`:832`), `board_main` (`:885,843`) | All main-loop; safe | `core.c:1187`, `board.c:823,832-848,885` |
| NVIC priorities | `REG(0xE000ED20)=0xC0000000` (SysTick=3), `ipr[0]=0; ipr[2]=0; ipr[3]=0x80` (USART2=0, DMA=1?, TIM6=2) (`board.c:734-737`) | — | **Real preemption not modeled** (`machine.py:5-7`); the ISR/main gating above is only proven under modeled interrupt ordering | `board.c:734-737`, `machine.py:5-7` |

### 3.2 Timestamp wrap (modulo 2^32) and `core_age`

* `core_age(c,since) = c->now - since` (`core.h:343`) and `age()` (`core_internal.h:51`) are unsigned 32-bit differences; `left()` (`audio.c:5`) uses `(int32_t)(until-c->now)>0`, valid while interval < 2^31 ms (24.85 days). `c->now` wraps after 49.71 days.
* `hold_ages()` (`core.c:2176-2195`) clamps 34 timestamps to `c->now - 0x40000000` (12.4 days) whenever `age>0x40000000`, called every `0x100000` ms (`core.c:2334`). List includes `since`, `off_since`, `low_since`, `low_at`, `ok_since`, `alive_since`, `mute_at`, `amp_at`, `amp_on_at`, `crank_at`, `panel_at`, `heartbeat_at`, `color_at`, `temp_at`, `bl_at`, `last_key_at`, `saved_at`, `learn_at`, `bus_at`, `bus_last`, `bus_last_valid`, `bus_reinit_at`, `veh_host_at`, `can_*_at`, `reverse_at`, `reverse_since`, `pm.run_start_at`, `pm.trend_at`, `pm.wake_win_at`, `pm.crank_win_at`, `pm.cal_arm_at`.
* **Gap (REL-005):** `hold_ages()` omits `amp_off_at`, `amp_off_until`, `sound_at`, `soft_at`, `reboot_at`, `gain_from`, `gain_until`, `source_until`, `reverse_until`, `temp_mute_until`, `notice_at`, `idle_at`, `radio_at`, and `AudioLog.muted_at`. Nearly all are short-lived by construction (`amp_off_at` cleared once rest expires at `core.c:2007`; `soft_at` cleared after 1000 ms; `|1u` timers retired by `running_until()`), so the practical risk is `AudioLog.muted_at` (`core.h:204`, `audio.c:112-115`): if `muted_up` persists for >49.7 days, `core_age(c,a->muted_at)` wraps and `longest_mute`/current-mute reports become wrong. Android timeline code calculates differences modulo 2^32 (`audio-checklist.md:13,21`).
* `F4 09` trace timestamps are 32-bit ms (`audio.c:156,159`), `F4 0A` `amp_ms/1000u`, mute durations (`audio.c:174-175`) and `F3` `up_s` (`core.c:80`) wrap at 49.7 days (documented `docs/protocol.md:263`).

### 3.3 Saturating counters and `audio_note` ring wrap

* `core_sat_inc16()` (`core.c:114`) saturates at 65535. Audio counters `amp_starts`, `amp_stops`, `amp_blocked`, `crank_mutes`, `gain_changes` (`core.h:206`) use it (`audio.c:97-101`, `core.c:265`). `audio.amp_ms`, `audio.muted_at`, `audio.longest_mute` are uint32 (`core.h:204`; `audio.c:107,112-115`). `audio_diag()` saturates 16-bit remaining fields via `put_be16_sat()` (`audio.c:131,146`). `Health.uart_*`, `PowerState` counters use `core_sat_inc16` / `sat_inc_v16` (`board.c:92`).
* `audio_note()` (`audio.c:65-72`): `slot = a->traced % TRACE_MAX` (40); on `++a->traced >= 60000u`, reset to `a->traced - TRACE_MAX*1000u` = **20000**. Because 40000 is divisible by 40, the ring slot sequence is continuous across wrap. `audio_trace()` (`audio.c:151-163`) reports `count=min(traced,40)` and starts at `(traced-count)%40`, preserving oldest-first order. **Tested:** `core_test.c:1131-1143` (sets `traced=59995`, 60 notes, checks all 40 slots are the newest 40 values); `audio_history` also checks monotonic timestamps and ordering.
* `log_event()` (`core.c:79-96`) compresses runs of `EVT_AMP`/`EVT_MUTE` to first+latest entries so frequent mute toggling cannot evict faults in the 24-entry ring (`EVENTS_MAX=24`, `core.h:10`).

### 3.4 Settings save deferral, flash contention, CRC integrity and trial writes

* Request path: `changed(c)` sets `dirty`/`dirty_at` (`core.c:174`); `core_tick` (`core.c:2355-2364`) sets `out.save` only if `core_can_save()`, after `T_SAVE=2000` (immediate when `power!=PWR_RUN`), throttled by `T_SAVE_GAP=10000` while driving or after `SAVE_RETRIES=3` failures (`gap = ...` at `:2360-2362`). `core_saved(false)` re-marks dirty, increments `save_failures`, and refreshes `bus_last/bus_at` to avoid treating the 20–40 ms erase as truncated CAN bytes (`core.c:905-913`).
* Board execution: `service_tick` sets `brd.save_pending` (`board.c:823`) and calls `store_save()` at `:853-861` only when `!brd.wave_active` (IR owns TIM6), `writes==brd.flash_writes` (no trial write this tick), `core_can_save()`, and (`!brd.wave_beep || done-brd.save_since>=MAX_BEEP_WAIT_MS(500) || core.power!=PWR_RUN`). `cut_beep()` truncates the tone before flash (`board.c:178,855`). `flash_erase`/`flash_program` gate on `pvd_low()` (`PWR(4)&4`, ~2.7 V) and feed IWDG in `flash_unlock()` (`board.c:229-261`).
* `store_save()` (`store.c:102-133`) uses 4 pages, preserves current and short downgrade page, writes header/sequence/data/CRC then **magic last**; `inspect()` verifies magic, size tier, CRC-32 of words after magic, and signed sequence comparison (`store.c:18-31,22-47`); `store_load()` falls back part-by-part (`store.c:78-97`). Power-cut tests: `core_test.c:188-270` (cuts at every flash op, torn writes), `core_test.c:1794-1808`, `image_test.py:75-98,167-189`, `preset_test.py:360-373`, `import_test.py:142`, `trial_test.py:364-385`.
* Image integrity: `image_valid()` (`integrity.c:16-27`) builds a 256-word CRC-32 table in `image_scratch`, verifies payload CRC against `image_check[2]` before `pins_setup()` (`board.c:714-719`), with `CHECK_TRIES=3` separated by `CHECK_PAUSE=48000` polls and IWDG feeds before `enter_bootloader()`.
* Trial writes share flash with settings only via `writes==brd.flash_writes` exclusion in `service_tick`; `handover()` saves pending settings **after** `stop_wave()` and before `enter_bootloader()` (`board.c:320-324`, `core_can_save()` gate). Flash contention is therefore **bounded and serialized** in the model; real erase stalls (20–40 ms) are only partially modeled (`image_test.py:192-207`).

### 3.5 USB queue invalidation, stale host replies and duplicate/late commands

* **MCU side:** `parse()` (`core.c:1259-1283`) checks `88 55`, length ≤300, XOR, tries every start offset, calls `alive(c)` for any valid frame (`core.c:1272`). No sequence number or nonce on host commands: late `01 00 56/57`, `01 00 05`, `01 A1/A2`, `01 00 00` are interpreted as current commands. Mitigations are state/flag gates (`power_table_held`, `c->ready`, `audio_up`, `!c->amp_session`, `c->amp_off_at`, `c->host_silent` latch) and "latest deadline wins" timers. `power_reply()` (`power_mgr.c:513-521`) accepts `5F/61/62` only in exact sequential power states, so stale suspend replies are ignored.
* **Android side:** `AudioControl.java:21,85-105,114-131` uses `volatile int generation` to invalidate superseded sends, requires an exact expected ack (`F1 05 ...`) or `F1 FF 05 ...` rejection, times out after 1600 ms, **never repeats a control command**, expires stale snapshots after 15000 ms (`:52-57`), and resets on boot-count increase or uptime decrease (`:44-50`). `SerialLink.send()` (`SerialLink.java:329-351`) binds the `conn` reference and `valid.getAsBoolean()` on the writer thread; short/detached transfers call `failed` without replay. `MainActivity.onSerialStatus(false)` calls `audio.reset()` (`:1282-1289`), `onDestroy()` calls `audio.reset()` (`:1128-1130`). **Tested:** `CompanionTests.java:259-353` (repeated taps, foreign `F1 05 00` ack, timeout, rejection, superseded expiry, boot-count and uptime changes, short write generation invalidation); `docs/audio-checklist.md:24,27,41`.
* **Residual risk:** `AudioControl.request()` requires `latest != null` (a 70-byte F2 snapshot); if F2 is stale/unavailable, controls are silently ignored (fail-safe, no stale action). `SerialLink` writer thread queue can still contain a frame admitted before disconnect; the `c == conn` check at `:335` drops it after reconnect.

### 3.6 Timer retirement and exact-equality triggers

| Timer | Retirement / expiry | Hazard |
|---|---|---|
| `amp_due` / `amp_at` | `outputs()` `amp_due && age(amp_at)>=audio_amp_delay(c)` → `amp_due=false; amp_want=line(LINE_AMP)` (`core.c:2102`) | Single-shot; repeated `01 00 00` cannot rearm (`announce()` guards `!amp_session`, `:556`). `line_command()` early-exception uses `T_AMP_FREE=4500` only when `amp_start_ds==0 && !(warm && amp_warm_ds)` (`core.c:263`) |
| `gain_from`, `gain_until`, `source_until`, `reverse_until`, `temp_mute_until` | `running_until()` zeroes when `(int32_t)(now-*until)>=0` (`core.c:1987-1990`) | `\|1u` odd encoding means 0 = inactive; safe under 24.85-day window |
| `lagging` / `mute_at` | `lagging = age(mute_at) < t_unmute` (`core.c:2061-2064`) | Auto-retires; `lag()` resets `mute_at` and can extend mute if repeated |
| `amp_off_until` / `amp_off_host` | `amp_drive()` clears both (`:1959-1960`); host stop cannot shorten power-off lead (`:2037-2041`) | Bounded by `amp_hold()` ≤ `max(25500, 5100)`? `mute_lead_ds` ≤ 25.5 s / `amp_off_ds` ≤ 50 s (policy validity `core.c:37-50`) |
| `sound_due` / `sound_at` | Cleared at `core.c:2101`; `sound()`/`quiet_for()` keep **maximum** deadline (`:190-202`) | Short-over-long pulses cannot cut a long mute short (`core_test.c:1017-1020`) |
| `PWR_WAKE` pin edges, `T_OFF_NOTICE` | `age(c,c->since)==c->wait`, `==c->wait+100`, `age(c,c->off_since)==T_OFF_NOTICE(3090)`, `age(c,c->low_at)==T_OFF_NOTICE` (`power_mgr.c:266,468,507-508`) | Exact equality assumes 1 ms tick; if a tick is ever skipped, PB15 low/PB14+PB3 high or antenna off is missed permanently. Overlap `SM-12` / REL-006 |

### 3.7 Stuck mute / stuck amp states

| Condition | Can it stick? | Escape / evidence |
|---|---|---|
| `host_silent` latch (`01 A1/A2`) | **Yes, indefinitely by design** | `01 A0` or `E7 00 n` only (`core.c:645-647,1172`); survives host power cycle and suspend (`core_test.c:1032-1046`) |
| `c->ready==false` with chatty host | **Yes, indefinitely while ignition on** (safe: PB6 low, PB13 off) | No timeout; `announce()` (`01 00 00`) required. Agent 6 `REL-D4`; REL-003 |
| `user_muted` | Held until explicit lift | `01 00 06`, `AA 56`, `F1 05 0`, ACC-off, low, soft off (`core.c:2252-2256,575-588`, `power_mgr.c:259,288`) |
| `amp_explicit_off` | **Persists across suspend** (not `cut()`) | `01 00 57` clears; `cut()` clears (`:298`). Verified `core_test.c:639-643`: suspended host finds PB13 off after resume |
| `c->amp_off_at` rest window | Bounded by `amp_rest_ds*100` (≤10 s) | Cleared in `outputs()` when `!audio_amp_resting()` (`core.c:2007`); `audio.c:33-38` |
| `quiet_why=QUIET_POWER` with `sound_due=false` | Safe until next `sound()` | `announce()`, dip recovery (`core.c:2100`), reverse settle (`core.c:2250`), `30`/`76 00` (`core.c:1212-1213,1235`) |
| `POLICY_AMP_ALWAYS_ON` + `amp_session` | Bounded by `audio_up`, `alive`, `ready`, `amp_off_at` | `core.c:2028-2032` |

---

## 4. Diagnostics, error handling and gaps

### 4.1 What the firmware reports

| Diagnostic | Layout / fields | Source |
|---|---|---|
| `audio_diag()` → `F2` bytes 58..69 | `[0]` flags: bit0 `user_muted`, 1 `c->muted`, 2 `out.mute==PIN_RELEASED`, 3 `host_silent`, 4 `!beep_off`, 5 `set.lines&LINE_AMP`, 6 `amp_explicit_off`, 7 `out.amp==PIN_RELEASED`; `[1]` `AMP_*` state; `[2]` `source`; `[3]` `call`; `[4..5]` `amp_remaining` ms (sat 65535); `[6..7]` `quiet` ms (sat 65535, set only when PA13 high, `sound_due`, `ready`, `!host_silent`); `[8]` `audio_quiet_cause()`; `[9]` `save_failures?2:(dirty\|\|save_outstanding)?1:0`; `[10]` `gain_now`; `[11]` `mute_more \| (beep\|\|beep_more ? MORE_BUZZER : 0)` | `audio.c:132-150`, `core.c:855-884`, `docs/protocol.md:191-200`; `core_test.c:970-989,1059-1060` |
| `audio_quiet_cause()` | `QUIET_DEBUG` when PA13 released; `QUIET_NONE` when PA13 low; else `host_silent ? QUIET_HOST : quiet_why` — **note:** if PA13 is silent because of PA13-independent conditions while `quiet_why` is stale, cause is whatever last set `quiet_why` | `audio.c:58-62`, `core.h:213` |
| `audio_amp_state()` | `AMP_STOPPING` (amp high + `amp_off_until`), `AMP_WARMING` (`age(amp_on_at)<amp_on_ds*100`), `AMP_IS_ON`, `AMP_IS_OFF` (no `LINE_AMP` and not always-on), `AMP_INHIBITED` (`!audio_up`), `AMP_PENDING` (with `remaining=max(amp_delay-gone, amp_rest_left)`). **Gap:** omits `!alive \|\| !ready \|\| amp_off_at` start gate → can report `AMP_PENDING` while PB13 is blocked (`AMP-001`, `SM-08`) | `audio.c:39-57`, `core.c:2028-2032` |
| `audio_stats()` → `F4 0A` | 35 B: `amp_starts`, `amp_stops`, `amp_blocked`, `crank_mutes`, `gain_changes` (uint16 each), `amp_ms/1000`, current mute ms, `longest_mute` (uint32), `supply_min`, `supply_amp`, `set.gain`, `gain_now`, ms since `amp_on_at`, `source`, `call`; `F4 0A 01` clears counters | `audio.c:164-179`, `core.c:976-980`, `docs/protocol.md:264` |
| `audio_trace()` → `F4 09` | 9+240 B: `09 01`, `now`(4), `traced`(2), `count`(1), 40 × [`time`(4),`signal`(1),`value`(1)] ordered oldest-first; `audio_record()` captures 18 levels + `TRACE_AMP_REQUEST(32)`/`TRACE_AMP_BLOCKED(33)` | `audio.c:65-72,79-122,151-163`, `core.h:195-201`, `docs/protocol.md:263,268-278` |
| `audio_record()` counters | `amp_starts`/`amp_stops` on PB13 edges, `crank_mutes`, `gain_changes` (excluding `0xFF` released), `supply_min` since ACC on, `supply_amp` within 2 s of amp start, `muted_up`/`muted_at`/`longest_mute`, `amp_ms`; `audio_resting()` skips recording when asleep and unchanged | `audio.c:74-122`, `core.h:202-211` |
| `F3` / `F3 02` black-box | `fault_pc`, `fault_lr`, `bus_errors`, `event_count` (≤24), `events[up_s,code,arg]`; `F3 02` uses 4-byte `up_s`; `F6 07` reports power history with `IPM` state and ADC reading | `core.c:885-903`, `power_mgr.c:707-724`, `docs/protocol.md:208-250` |
| `F4 05` / `F0` health | `image_id`, `reset_flags`, `fault_ipsr`, `fault_sp`, host UART errors, fan mode, `overtemp`, `save_failures`, `saves`; `F0` includes `boots`, `faults`, `stack_free`, `trial[]`, `uptime_s` | `core.c:770-780,955-964`, `core.h:164-176` |
| Trial rollback | `F0` `trial[]` = `trial_report()` `[state(+0x80 NO_STORAGE), spent, marks, fallbacks]`; `TRIAL_FELL`/`TRIAL_CONFIRMED` in 4 × 512 B flash pages | `trial.c:118-122`, `trial.h:36-48` |
| Flash integrity | `F4 02` capability bit0 (integrity), bit1 (trial), bit2 (stock import), bit3 (black-box), bit22 (audio log), bit23 (F6 power); `store.c` CRC-32 per page; `image_valid()` CRC-32 over whole app | `core.c:930-934`, `parts.h:31-36`, `store.c:18-31`, `integrity.c:16-27` |
| Watchdog | IWDG `IWDG(4)=4` prescaler, `IWDG(8)=2500` reload ≈5.34 s at LSI 30 kHz; fed each tick (`board.c:822`), during flash unlock (`:232`), image check (`:716`) and handover (`:299`); `CRASH_LIMIT=8` non-power resets → bootloader | `board.c:14,28,195-215,695-704,777`, `machine.py:518-520`; `startup_test.py:42-53` (`REL-D2`) |

### 4.2 Confirmed diagnostic and hardware-validation gaps

1. **No amplifier fault feedback** — no fault/protect pin, current sense, temperature sense, or DSP/amp health bus; `AMP_IS_ON` means "PB13 driven high and warm-up expired", not "amplifier healthy" (`audio.c:39-57`, `docs/audio-checklist.md:66-67`, `AMP-007`).
2. **No hardware pop/click or gain-direction measurement** — `docs/audio-board-validation.md:3,15-26` all `[pending]`; `docs/audio-checklist.md:47,64-67`; `docs/single-unit-runbook.md:194`.
3. **`audio_amp_state()` / `outputs()` predicate divergence** — `AMP_PENDING` can be reported while PB13 is blocked (`audio.c:39-57` vs `core.c:2031`).
4. **`QUIET_REVERSE=8` is defined but never assigned** (`core.h:213`, `audio.c:58-62`); `docs/protocol.md:197` maps reported cause 9 to `QUIET_DIP`.
5. **Spurious boot `EVT_AMP(AMP_POWER)`** — `core_init` zeroes `out.amp=PIN_LOW`, then `cut()` → `rest()` → `amp_drive(false,AMP_POWER)` logs an amp-off-by-power event before any amp start (`core.c:2300`, `power_mgr.c:282-302`, `AMP-002`).
6. **Unchecked IWDG startup readiness** — `board.c:702` ignores `ready_bits(&wd[3],...)`; `machine.py:265-266` always returns 0 (`REL-D2`).
7. **Awake ADC freeze at non-zero value** — only `ADC_STUCK=50` zeros detected (`power_mgr.c:246-247`; `REL-D3`).
8. **`c->ready==false` unbounded while host is chatty** (`REL-D4`).
9. **PA10 wake arming single-point ADC failure** (`HOST_ADC_FAILED=255`, `board.c:365,524`; `REL-D1`).
10. **Exact-equality pin trigger fragility** (`power_mgr.c:266,468,507-508`; `SM-12`).
11. **`hold_ages()` omits `AudioLog.muted_at`** (`core.c:2176-2195`, `audio.c:112-115`).
12. **No token/session on `5F/61/62` or on host audio commands** (unlike prototype `supervisor.c` token matching and `SUP_CLOCK_GAP`).

---

## 5. 18-scenario reliability matrix

Legend — **SW verdict:** `Correct` (bounded/deterministic in source + model), `Partial` (works with a known gap), `Not modeled` (feature absent). **Physical:** `None` = no silicon measurement; `Gate` = requires `docs/audio-board-validation.md` / `docs/power-bench-validation.md`. **Risk:** P = audible pop/click, V = volume jump/unexpected gain, L = lost audio/mute stuck, A = amplifier stuck on/off. All risks are **unmeasured on hardware**; they describe the electrical consequence if the modeled GPIO timing meets an unverified amplifier/DSP.

| # | Scenario | Current code behavior (first line / exact timing) | Evidence anchors | Known test coverage | Physical-test status | Risk (P/V/L/A) |
|---|---|---|---|---|---|---|
| 1 | **Cold boot, ACC on, host starts** | PB6/PB7/PB13/PF0/1 driven low, PA13 AF0/SWD (`pins_setup`); PB14 +200 ms → PB3 +1000 ms → `run()` +800 ms → PB15 high +85 ms; `01 AA 60` → PB6 up; `01 00 00` → PB7 up, `amp_at`; PA13 `PIN_RELEASED→PIN_HIGH` at 10055 ms; PB13 up at `amp_at+6500 ms` with same-tick PB6 low if `amp_on_ds>0` | `board.c:345-362`, `power_mgr.c:489-495,441-443`, `core.c:513-560,2106-2110,2032,2058`, `audio.c:28-32`, `board.c:578-590` | `scenarios/audio.txt` (23 checks), `drive.txt`, `core_test.c:125-171,970-1012`, `board_audio_test.py:44-72` | `None` — `docs/audio-board-validation.md:17` | **P** at PA13 takeover and PB13 rise; **V** PF0/1 initial gain; **L** until `01 00 00`; **A** 6.5 s delay |
| 2 | **Warm reboot / MCU reset while Android powered** | `RCC(0x24)` cause logged; `cut(200)` unconditionally drops PB14/PB3 for ≥200+1000+800 ms, resets all audio latches (`rest()`), PB6/PB13/PB7 low, PA13 AF0; host must re-handshake `01 AA 60`+`01 00 00`; trial handover after 300 s of good ignition-on time | `board.c:660-676,719-740`, `power_mgr.c:282-302,522-529`, `trial.c:20-111`, `trial.h:12-33` | `scenarios/reset.txt` (7), `core_test.c:2166`, `image_test.py:42-59,138-151`, `trial_test.py:139-385`, `integrity_test.py:261-331` | `None` — SWD/USB recovery `[unknown]` (`single-unit-runbook.md:34,185`) | **P** host power cut; **L** during re-handshake; **A** unconfirmed trial handover |
| 3 | **Ignition ON from sleep / deep** | `settle(T_ACC=20)` → `woken(T_KEY_COLD=250)`: `out.sleep=false`, PB7/PB13 low, gain pins re-driven, PB15 low at `wait`, PB14/PB3 high at `wait+100`, `run()` at `wait+300`; PB6 unmutes at `settled()` (short loss) or `T_ALIVE=7100`; PB13 rises `amp_warm_ds`/`amp_start_ds` after `announce()` | `core.c:2223-2244,2306-2319`, `power_mgr.c:384-416,460-462,506-510`, `core.c:556-559`, `audio.c:28-32` | `scenarios/wake.txt` (8), `drive.txt` (20), `power.txt` (22), `core_test.c:620-626,667-669,2379-2439`, `board_audio_test.py:75-99` | `None` — `audio-board-validation.md:18` | **P** gain re-drive and PB13 rise; **V** gain pins released→driven; **L** awaiting `01 00 00` |
| 4 | **Ignition OFF with RAP (retained accessory)** | PB6 low on first raw `!in.acc` tick unless `power_rap_applies`; with RAP, PB6/PB13/PB7/PF0/1 stay live; at `off_limit` `ask_suspend()` sets `rap_closing`, **PB6 low first**, then PB13/PB7 low, `PWR_ASK` | `core.c:2098`, `power_mgr.c:274-278,417-429,469`, `audio.c:14-16` | `scenarios/power.txt:19-24`, `core_test.c:632-634,1962-2003` | `None` | **P** RAP closing; **A** late amp off if `mute_lead_ds` long; **L** RAP not configured |
| 5 | **Ignition OFF → suspend → deep sleep** | PB6 low → PB13 low after `amp_hold` (90 ms / `mute_lead_ds` / `amp_off_ds`), PB7 low 3.1 s after loss; `5F→61→62` → `fall_asleep()` releases PB7/PB13/PF0/1, PB6 low, PA13 low (not SWD), `out.sleep=true`; `PWR_SLEEP` timeout → `power_off()` drops PB14 | `core.c:2042,2098`, `power_mgr.c:338-348,417-429,498-504,513-521`, `core_test.c:674-676` | `scenarios/drive.txt:14-31`, `power.txt:26-50`, `silent-host.txt:1-11`, `core_test.c:166-170,639-643`, `board_audio_test.py:75-99` | `None` — released-pin bias/current unmeasured (`audio-board-validation.md:18`) | **P** on sleep entry; **V/A** floating released gain/amp bias; **L** on wake |
| 6 | **Rapid ignition cycling / 7E hold** | `T_ACC=20` on / `T_ACC_LOST=500` off, raw edges reset debounce; `7E` hold overrides `in.acc=true` and asserts `acc_hold_mute` in last 4 s → PB6 early mute while RAP holds PB13; `amp_rest_ds` and `amp_off_at` block immediate re-rise | `core.c:409-415,2223,2306-2319,2098,2007,2031`, `audio.c:33-38` | `scenarios/simultaneous.txt` (6), `core_test.c:634,636-638,1147-1182` (300 cycles, `amp_starts>=300`) | `None` | **P** repeated amp cycles; **A** rest-window chatter; **L** if `amp_off_at` latched |
| 7 | **Suspend negotiation / interrupted shutdown** | `5F`→`PWR_CONFIRM`→`61`→`PWR_SETTLE`→`62`→`PWR_SUSPEND`; ACC return in ASK/CONFIRM/SETTLE cancels with `resume(T_KEY_WARM=2250)`, in SUSPEND finishes then wakes; `suspend_left()` bounds partial handshake (`T_ASK_LIMIT=120000`/`T_CONFIRM_LIMIT=125000`/`suspend_timeout_s`) | `power_mgr.c:435-439,445-457,472-485,498-501,513-521` | `scenarios/silent-host.txt`, `power.txt`, `core_test.c:1627-1630,1718-1723,2146-2152,2379-2439`, `image_test.py:247-260` | `None` | **P** if ACC returns during amp-off hold; **L** timeout deep sleep |
| 8 | **Resume via PA10 host-serial / PA15 CAN wake** | 48 PA3 samples <114 at 100 ms (4.8 s) arm EXTI10; 7 falling edges → `in.host_wake`; PA15 3 edges/50 ms + `CAN_FLAG_WAKE_EXTI`; `parked_wake_allowed()` rate-limits; `pm.host_wake_hold` gates stock commands 1230 ms after ACC settle | `board.c:96-115,445-468,514-546`, `power_mgr.c:360-416,456-459`, `core.c:652,689` | `scenarios/wake.txt`, `core_test.c:2051-2099,2245-2277`, `bus_test.py:430-471`, `image_test.py:247-324,327-370` | `None` — PA3 threshold/timing unmeasured | **P** wake amp/gain re-drive; **L** PA3 ADC failure disables PA10 (`REL-D1`) |
| 9 | **Android restart while MCU active** | `AA 5D/70` or `0x7F 00 00` or heartbeat miss → `ask_reboot()` (`amp_off` → PB6 low), PB13 low after `amp_hold(c,T_SHUTDOWN=1000)`, `ev0(0)`, `cut(5000)` → PB14/PB3 low 5 s; `CYCLE_LIMIT=10` in `T_ALIVE=7100` caps loops | `core.c:561-563,599,1192`, `power_mgr.c:444-452,463-465`, `core.c:1247` | `scenarios/silent-host.txt:12-15`, `core_test.c:630,2146-2152`, `trial_test.py:139-203`, `CompanionTests.java:259-353` | `None` | **P** PB6→PB13→host-power sequence; **L** 5 s + 1.8 s restart |
| 10 | **MCU watchdog / crash streak while Android active** | IWDG ≈5.34 s fed per tick; `fault_capture()` retains `fault_pc/lr/sp/ipsr` in `.noinit`; `CRASH_LIMIT=8` non-power resets → `enter_bootloader()`; each reset cuts PB14/PB3 for ≥2 s | `board.c:195-215,695-704,780,822`, `core.c:2321-2325`, `power_mgr.c:296-302` | `core_test.c:2166`, `integrity_test.py:273-331,407-478`, `startup_test.py:18-19,42-53` | `None` — LSI tolerance unmeasured (`REL-D2`) | **P** hard reset; **L** bootloader escalation; **A** PA13/PA14 SWD restore |
| 11 | **Updater / SWD handover (bootloader)** | `0xEB 00 01`, `POLICY_HW_RECOVERY` chord (1500 ms), or `TRIAL_HANDOVER`: **PB6 low → PA13 high → `stop_wave()` PA12 low → PB13 low → [PB14/PB3 high] → pending `store_save()` → PA13/PA14 AF0 SWD**, host rails kept powered | `board.c:295-325,838-841,885`, `core.c:1174,2213-2218`, `trial.c:95-111` | `board_audio_test.py:37-72` (`check_handoff` asserts `[0,0,0,1,1]`, TIM6 off), `integrity_test.py:261-542`, `trial_test.py:364-385`, `docs/audio-board-validation.md:20` | `None` — actual bootloader USB/SWD restore unproven | **P** if PB6 lead too short; **A** if PB13 stuck high; **L** intended mute |
| 12 | **Supply dip / engine crank** | `power_dipped()` after `T_GLITCH=5` → PA13 silent + PB6 low; `c->low` after `T_LOW=500` (or `crank_max_ds*100`), PB13 low after `amp_hold`; `POLICY_CRANK_MUTE` holds 300 ms; short dip heals via `QUIET_DIP` + `T_SOUND_BACK(3900)`; recovery `T_OK=1200` + `T_LOW_LEAST=1110` + `lag()` | `power_mgr.c:240-272,273`, `core.c:2098-2101,2023-2025,2056`, `core_internal.h:31-33` | `scenarios/audio.txt:12600-13410`, `low-supply.txt`, `power.txt:12-17`, `core_test.c:315-332,670-673,889-893` (499–610 ms sweep), `image_test.py:167-189` | `None` — analog dip waveform unmeasured (`power-bench-validation.md:72-74`) | **P** dip edge and recovery; **V** none (gain unchanged); **L/A** deep crank |
| 13 | **Sustained low-voltage / battery disconnect** | `c->low` latches, `ready=false`, `drop_user_mute()`, `EVT_LOW_VOLT`, `core_can_save()` blocks flash; `PWR_FLAG_LOW_BATT_DEEP` → `ask_suspend()` at ignition off, blocks ACC wake; asleep `SLEEP_BAD_MAX=3` → `SHUT_LOW_BATT`/`SHUT_FAULT` + `power_off()`; zero-streak `ADC_STUCK=50` only | `power_mgr.c:186-188,223-238,246-269`, `core.c:2279`, `scenarios/power.txt:37-50`, `REL-D3` | `core_test.c:1632-1639,1667-1669,2069-2086,2320-2333`, `image_test.py:327-370`, `scenarios/power.txt:37-50` | `None` — B+ loss energy budget unmeasured | **L/A** supply collapse during final mute→amp-off; **P** if cutoff too late |
| 14 | **DSP/amp init failure or amp fault feedback** | **Not modeled.** PB13 is a one-way output; `audio_amp_state()` reports `AMP_IS_ON` after `amp_on_ds*100` regardless of amp health; no fault/current/temperature pin or DSP bus. Fault capture covers MCU exceptions only | `audio.c:39-57`, `core.h:150-162`, `board.c:202-215`, `core.c:838-847` (SoC temp only), `docs/audio-checklist.md:66-67` | No test possible (hardware absent); `AMP-007`, `AQ-009` | `None` — amplifier identity/fault pins unknown | **A** amp failed/protected while PB13 high; **L** no fail-safe mute |
| 15 | **Host heartbeat loss / chatty non-ready host** | `06 20 n` missing for `n*1000+T_BEAT(500)` → `ask_reboot()` (PB6 low, PB13 after 1000 ms hold, PB14/PB3 low after 5 s); chatty host with valid frames but no `01 00 00` keeps `c->ready=false` indefinitely → PB6 low, PB13 never rises (safe but unbounded) | `core.c:1192,1272,523`, `power_mgr.c:444-452`, `audio.c:14-16`, `core.c:2031`, `REL-D4` | `scenarios/silent-host.txt:12-15`, `core_test.c:2146-2152`, `trial_test.py:139-203`; **gap:** no test for chatty non-ready host | `None` | **L** indefinite silence; no **P/V** (amp stays off) |
| 16 | **PA13 debug handover & host silence latch** | PA13 `PIN_RELEASED` (AF0/SWD) until `now>=T_MUTE_PIN(10055)`, then `PIN_HIGH` + `QUIET_START`; `01 A1/A2` sets `host_silent`, `01 A0`/`E7 00` releases; latch survives power cycle and suspend | `core.c:2106-2110,203,645-647,1172`, `audio.c:58-62` | `scenarios/audio.txt:10055,10300-10301`, `core_test.c:129-141,1032-1046`, `docs/audio-checklist.md:06,14` | `None` — PA13 released bias/SWD probe load unmeasured (`AQ-004`) | **P** takeover transient; **L** if host forgets `A0` |
| 17 | **Gain / source / call / reverse transitions** | `gain_step()` sets `gain_from` only while PB6 high, applies `gain_now` after `gain_mute_10ms*10` with PB6 blanked before and after (`reason` bit7, `MORE_GAIN`); `source_mute_10ms` blanks on source; `POLICY_REV_MUTE` blanks reverse with `reverse_lag_ds`; `gain_pins()` writes PF0/PF1 pair atomically | `core.c:1992-2001,2044-2053,2065`, `board.c:79-90,587`, `core.c:615-627,2252-2256` | `core_test.c:1084-1107,909-914,1014-1016,1017-1020`, `board_audio_test.py:75-86` (all 16 PF0/PF1 transitions), `scenarios/audio.txt:11200-12401` | `None` — gain direction, dB order, 1↔2 skew unmeasured (`AQ-001`, `AMP-006`) | **P/V** gain-code transition without blanking; **V** unverified gain direction |
| 18 | **Long-running soak (wrap, ring, flash contention, IR/buzzer)** | `core_age` uint32 wrap + `hold_ages()` clamp every `0x100000` ms (gaps at `AudioLog.muted_at`); `audio_note` ring wraps 60000→20000 (multiple of 40); `core_sat_inc16` counters; save deferred for IR/no buzzer ≤500 ms, `T_SAVE_GAP=10000` throttle; IWDG 5 s bounds hangs | `core.h:343`, `core.c:2176-2195,2334,2355-2364`, `audio.c:65-72`, `core.c:114`, `board.c:823,849-861`, `trial.c:65-71` | `core_test.c:861-872,1124-1143,1147-1182`, `board_audio_test.py:102-140`, `docs/audit/check.py` (prototype oracle only, not MCU firmware) | `None` — 49.7-day wrap and real flash latency not tested on silicon | **L** post-wrap mute metrics/wake timers; **P** flash/blocking interrupts on buzzer; **A** no observed long-run amp drift |

---

## 6. Proposals REL-001.. with required register/field contracts

Tier legend: **SW-verified** = implementable and fully testable in `core_test.c` / Python model / JVM tests with byte-identical stock pin behavior where required; **HW-gated** = requires `docs/audio-board-validation.md` / `docs/power-bench-validation.md` measurements before any firmware constant or protection policy is enabled. All proposals are **proposals only**, not implemented here.

### REL-001 — Atomic wake-edge handoff and fault counters
| Field | Detail |
|---|---|
| Tier / Priority / Category | **SW-verified** / P2 / Concurrency |
| Maps from | `SM-09`; `board.c:96-115,450,514-546`; `agent6-reliability.md` REL-D1 boundary |
| Current implementation | `exti_handler()` increments volatile `brd.host_edges` / `brd.bus_wake_edges`; `host_activity()` and `sample()` read-then-zero without interrupt masking. Single PA3 conversion failure sets `host_low_samples=HOST_ADC_FAILED(255)` (`board.c:365,524`) and disarms PA10 for the rest of sleep. |
| Problem | Edges arriving between check and clear are lost (wake delayed); one transient PA3 failure permanently disables PA10 wake with no telemetry. |
| Evidence | `board.c:96-115,365,445-453,514-546`; `docs/audit/notes/agent2-state-machine.md:313`; `docs/audit/notes/agent6-reliability.md:127`. |
| Register / config fields | **No MMIO layout change.** Reads `EXTI(0x14)` PR pending bits 10 (PA10) and 15 (PA15), `GPIO(A,0x08)` IDR bit 10, `RCC(0x14)` ADC clock enable, `ADC(0x40020800+...)` single-shot CR/DR (`sleep_adc_sample()`, `board.c:492-511`); writes `brd.host_edges`, `brd.bus_wake_edges`, `brd.bus_wake_first`, `host_low_samples`, `host_sample_at`, `core.in.host_wake`, `core.in.bus_wake`, `core.set.mask&0x40` (`board.c:48-50,439-441`), `can_cfg.flags&CAN_FLAG_WAKE_EXTI` (`core.h:71`), `PowerState.host_arm_fault` (new uint8), `F6 05 adc_fault` (`power_mgr.c:691`) or `F4 05` trailing byte. |
| Proposed improvement | (a) `IRQ_DISABLE(); e=brd.host_edges; brd.host_edges=0; IRQ_ENABLE();` (same for `bus_wake_edges` and `bus_wake_first`), and cap ISR counters at 7/255 instead of unbounded saturation; (b) cap consecutive PA3 failures (e.g. 3) and retry arming at `sleep_adc_s` or 1 s, with a saturating `host_arm_fault` counter reported in `F6 05`. |
| Expected benefit | No lost wake edges; PA10 recovery after transient ADC glitch; observable arming failures. |
| Performance impact | Two `cpsid/cpsie` pairs per 100 ms sleep sample; negligible. |
| Compatibility risk | Low — healthy-edged wake timing unchanged; no audio pin change. |
| Complexity / Risk | Low / Low. |
| Dependencies | Coordinate `PowerState` layout with `F6 00..0C` trailing-append rules (`docs/protocol.md:337`). |
| Verification | New `image_test.py` injecting one `adc_dead` sample during PA3 arming and asserting 7 PA10 edges still wake; `board_audio_test.py` unchanged; `scenarios/wake.txt` and `core_test.c:2051-2099` pass. |

### REL-002 — Awake ADC freshness / DMA stall detection for audio and flash safety
| Field | Detail |
|---|---|
| Tier / Priority / Category | **HW-gated thresholds, SW-verifiable logic** / P2 / Supply safety |
| Maps from | `agent6-reliability.md` REL-03 / REL-D3; `power_mgr.c:246-247`; `core.c:2279` |
| Current implementation | `sample()` reads `byte_of(adc[1])` unconditionally (`board.c:475,557`); `power_supply()` clears `adc_fault` on any nonzero `v` and only sets `adc_fault` after `ADC_STUCK=50` consecutive zeros (`power_mgr.c:246-247`). `adc_start()` only rejects the initial stale scan via sentinel `adc[9]=UINT32_MAX` (`board.c:385,397`). |
| Problem | A frozen non-zero ADC/DMA result while awake suppresses `power_dipped`, keeps `c->low=false`, permits flash writes, and disables low-voltage audio cutoff. |
| Evidence | `board.c:59,380-398,475,537-559`, `power_mgr.c:228-230,246-247`, `core.c:2279`, `REL-D3`. |
| Register / config fields | `ADC(0x40020800)` CR2 `a[2]` DMA enable bit, `a[12]` sequence length, `a[21]` status ready bit `0x20`, `a[20]` data; `DMA(0x40020000)` CH1 `ISR(0x00)` TCIF1 bit 1 and `IFCR(0x04)` clear, CH1 `CNDTR(0x04)`; `adc[CHANNEL_COUNT=10]` volatile array (`board.c:59`), `Inputs.supply_sampled`/`supply_failed` (`core.h:144-145`), `PowerState.adc_fault`, `adc_fault_cnt`, `adc_zero_streak`, `pm.lim.low_off`, `Core.low`, `Core.out.unmute`, `Core.out.amp`. |
| Proposed improvement | Add a DMA CH1 scan-complete counter in `brd` (incremented on TCIF1) and `supply_fresh_ms = brd.ticks - last_scan_ms`; if `> ADC_FRESH_LIMIT_MS` (bench-calibrated) set `in.supply_failed=true` and `pm.adc_fault=true`, gate `core_can_save()`, apply fail-safe `silence(QUIET_POWER)` and amp-off hold. Keep exact stock behavior when scan is fresh. |
| Expected benefit | Awake battery/audio protection survives ADC or DMA stall. |
| Performance impact | One ISR/flag check per tick. |
| Compatibility risk | **Medium** — false trigger if real chip ADC scan interval differs from model; threshold must be measured first. |
| Complexity / Risk | Medium / Medium (false-positive audio mute). |
| Dependencies | `docs/power-bench-validation.md` ADC `t_STAB`, DMA scan period; `REL-008` fail-safe mute lead. |
| Verification | `image_test.py` new test freezing `m.analog[1]` DMA writes at non-zero; assert `adc_fault`, `!core_can_save`, PB6 low and PB13 off within lead. Re-run `scenarios/low-supply.txt`, `core_test.c:1648-1658`. |

### REL-003 — Bounded host-not-ready recovery and diagnostics
| Field | Detail |
|---|---|
| Tier / Priority / Category | **SW-verified** / P2 / Host readiness |
| Maps from | `agent6-reliability.md` REL-04 / REL-D4; `AMP-004`; `SM-03` |
| Current implementation | `c->ready` set only in `announce()` (`core.c:523`); `alive()` fires on any valid frame (`core.c:1272`); `outputs()` blocks PB13 when `!ready` (`core.c:2031`); no timeout while ignition on. |
| Problem | A chatty but broken Android that never sends `01 00 00` leaves PB6 muted and PB13 off indefinitely with no fault log. |
| Evidence | `core.c:472-518,564,1272,2031`, `audio.c:14-16`, `power_mgr.c:421`, `REL-D4`. |
| Register / config fields | **No MMIO change.** `Core.ready`, `Core.alive`, `Core.cycles`, `Core.since`, `Core.off_since`, `Core.amp_session`, `Core.amp_due`, `Core.amp_at`, `Core.out.amp`, `Core.out.unmute`, `Policy.flags&POLICY_AMP_ALWAYS_ON`, `AudioOptions.amp_start_ds/amp_warm_ds`, `core_internal.h:23` `T_ALIVE=7100`, new `EVT_HOST_NOT_READY` or `EVT_HOST_RESTART` (`core.h:181`), `F2` byte 58 `audio_flags` bit1 and byte 59 `AMP_INHIBITED`, `F4 02` feature bit (opt-in). |
| Proposed improvement | Opt-in policy flag: after `T_ALIVE + grace` of `c->alive && !c->ready` with ignition on, send `core_prompt()` (`01 00 21`) or re-request `01 00 00` at a bounded cadence and log a distinct `EVT_HOST_NOT_READY`; keep PB13 off (fail-safe) until `announce()`. Do **not** add extra frames in STOCK profile. |
| Expected benefit | Observable and faster recovery from lost `01 00 00` without stock pin regressions. |
| Performance impact | One per-second check. |
| Compatibility risk | Medium if frames added — must be opt-in and `tests/compare.py` STOCK equivalence unchanged. |
| Complexity / Risk | Medium / Low. |
| Dependencies | `tests/compare.py` acceptance; Android `AudioControl` snapshot handling (`REL-011`). |
| Verification | `core_test.c` new test sending `01 AA 60` for `>T_ALIVE` without `01 00 00`, asserting prompt/fault and PB13 stays low until `01 00 00`; `audio_regressions`, `amp_gate`, `scenario_test.py` unchanged. |

### REL-004 — Unify amplifier start-allow predicate between `outputs()` and `audio_amp_state()`
| Field | Detail |
|---|---|
| Tier / Priority / Category | **SW-verified** / P2 / Diagnostics truthfulness |
| Maps from | `AMP-001`, `SM-08`, `IMP-16`, `docs/audio-checklist.md:32` |
| Current implementation | `outputs()` gates PB13 on `PWR_RUN && !on→amp_off && !(!on\|\|!alive\|\|!ready\|\|amp_off_at)` (`core.c:2005,2027-2032`); `audio_amp_state()` (`audio.c:39-57`) checks only `audio_up()`, `amp_due`, `amp_resting`, `LINE_AMP`/`POLICY_AMP_ALWAYS_ON`. |
| Problem | `F2 byte 59` and `F4 09 signal 14` can report `AMP_PENDING` with nonzero `amp_remaining` while PB13 cannot rise. |
| Evidence | `audio.c:39-57`, `core.c:2008,2028-2032`, `docs/protocol.md:192,195`, `core_test.c:970-989`, `agent2-state-machine.md:323`. |
| Register / config fields | **No MMIO change.** Reads `Policy.flags` bit4 (`POLICY_AMP_ALWAYS_ON`, offset 16) and `amp_on_ds` (17); `AudioOptions.amp_rest_ds`(18), `amp_start_ds`(19), `amp_warm_ds`(20) at `Settings+348`; `Core.power`, `.acc`, `.low`, `.soft`, `.soft_at`, `.reboot`, `.alive`, `.ready`, `.amp_session`, `.amp_due`, `.amp_explicit_off`, `.amp_off_at`, `.amp_on_at`, `.amp_off_until`, `.amp_at`, `.warm`, `Outputs.amp`; `F2` bytes 59, 62..63; `F4 09` signal 14/15. |
| Proposed improvement | Factor `bool audio_amp_start_allowed(const Core *c)` in `audio.c`/`audio.h`, call from both `outputs()` and `audio_amp_state()`; when blocked without an active hold report `AMP_INHIBITED` (or `AMP_IS_OFF` when no wish), leaving pin behavior byte-identical. |
| Expected benefit | Truthful amp diagnostics; prevents misdiagnosing host-not-ready as a timing problem. |
| Performance impact | Negligible (inlined helper). |
| Compatibility risk | Low — only previously inconsistent telemetry changes. |
| Complexity / Risk | Low / Low (~15 lines). |
| Dependencies | Coordinate with `AMP-001` to avoid duplicate implementation. |
| Verification | `core_test.c:970-989` (`audio_state`), `:1063-1078` (`amp_gate`), `:603-645` (`amplifier`); `tests/compare.py` stock equivalence. |

### REL-005 — Wrap-safe audio timestamp ledger
| Field | Detail |
|---|---|
| Tier / Priority / Category | **SW-verified** / P3 / Timestamp wrap |
| Maps from | `core.c:2176-2195,2334`; `audio.c:112-115,174-175`; `docs/protocol.md:263` |
| Current implementation | `core_age()` is modulo 2^32; `hold_ages()` clamps 34 fields at `0x40000000` every `0x100000` ms, omitting `AudioLog.muted_at` and several short-lived timers. |
| Problem | After 49.7 days of uptime, `a->muted_at` age wraps and `F4 0A` current-mute / `longest_mute` becomes incorrect; long-lived audio-related timestamps are not covered by the clamp ledger. |
| Evidence | `core.h:204,271,319-326,343`, `core.c:2176-2195`, `audio.c:110-116,174-175`. |
| Register / config fields | **No MMIO change.** `Core.now`, `Core.mute_at`, `Core.amp_at`, `Core.amp_on_at`, `Core.amp_off_at`, `Core.amp_off_until`, `Core.sound_at`, `Core.soft_at`, `Core.reboot_at`, `Core.gain_from`, `Core.gain_until`, `Core.source_until`, `Core.reverse_until`, `Core.temp_mute_until`, `Core.notice_at`, `Core.idle_at`, `Core.radio_at`; `AudioLog.muted_at`, `AudioLog.longest_mute`, `AudioLog.amp_ms`; `F4 09` trace_at[] (4 B each), `F4 0A` durations (4 B each). |
| Proposed improvement | Add the omitted audio/state fields to `hold_ages()` offsets (only those whose age can exceed `0x40000000u`), or clamp `AudioLog.muted_at` in `audio_record()` whenever `core_age(c,a->muted_at)>0x40000000u` while preserving `longest_mute` ceiling semantics; document 49.7-day wrap in `docs/protocol.md:263`. |
| Expected benefit | Correct mute-duration telemetry across multi-month uptime. |
| Performance impact | +2–4 pointer checks every `0x100000` ms (~17.9 min). |
| Compatibility risk | Very low — telemetry only, no pin behavior. |
| Complexity / Risk | Low / Low. |
| Dependencies | None. |
| Verification | `core_test.c` injecting `c.now=0xFFFFF000u` with `a.muted_at=1`, stepping 4000 ms and asserting `F4 0A` mute ms bounded; existing `core_test.c:98-100,1131-1143` and `timers_and_history()` pass. |

### REL-006 — Replace exact-equality pin triggers with `>=` plus fired guards
| Field | Detail |
|---|---|
| Tier / Priority / Category | **SW-verified** / P2 / Timing robustness |
| Maps from | `SM-12`; `agent6-reliability.md` §2.2 |
| Current implementation | `age(c,c->since)==c->wait`, `==c->wait+100` (`power_mgr.c:507-508`), `age(c,c->off_since)==T_OFF_NOTICE` (`:468`), `age(c,c->low_at)==T_OFF_NOTICE` (`:266`) rely on exactly 1 ms tick steps. |
| Problem | Any skipped tick (e.g. future tick coalescing or heavy ISR) permanently skips PB15 low, PB14/PB3 high, or antenna-off/notice events. |
| Evidence | `core_internal.h:27`, `power_mgr.c:266,468,506-510`, `core.c:2326`, `board.c:816-822`. |
| Register / config fields | **No MMIO layout change.** `Core.now`, `Core.since`, `Core.wait`, `Core.off_since`, `Core.low_at`, `Core.out.power_key` (PB15), `Core.out.supply` (PB14), `Core.out.host_power` (PB3), `Core.out.antenna` (PB7), `T_OFF_NOTICE=3090`, `T_KEY_LOW=300`; new `PowerState.wake_phase` or `Core.wake_edge_mask` uint8 guard. |
| Proposed improvement | Use `>=` with a small monotonic phase flag (`wake_key_low_done`, `wake_supply_on_done`, `off_notice_done`, `low_notice_done`) reset on `enter()` / `cut()`; preserves exact 1 ms timing under normal ticks while never skipping an edge. |
| Expected benefit | Robust power-key and host-supply transitions under tick jitter; no audio-pin regression. |
| Performance impact | Negligible. |
| Compatibility risk | Very low — identical at 1 ms cadence. |
| Complexity / Risk | Low / Low. |
| Dependencies | `SM-01` atomic `enter()` (REL-007). |
| Verification | `core_test.c:2172-2204` (`timers_and_history`), `scenarios/wake.txt`, `scenarios/drive.txt`, `scenarios/power.txt`, and a new test stepping `core.now` by 2 ms across a `PWR_WAKE` boundary. |

### REL-007 — Atomic power-state entry and strict suspend-reply state machine
| Field | Detail |
|---|---|
| Tier / Priority / Category | **SW-verified** / P2 / State machine |
| Maps from | `SM-01`, `SM-02`, `SM-04`, `agent6-reliability.md` REL-06 / REL-D6 / REL-D7 |
| Current implementation | `power_reply(0x61)` sets `c->power=PWR_SETTLE` directly (`power_mgr.c:519`); `power_off()` sets `PWR_DEEP` directly (`:336`) without `enter()` or `EVT_DEEP`; `plan_sleep()` leaves `sleep_end=SHUT_FAST_SLEEP_EXP` when `!suspends(c)` (`:318-319`). |
| Problem | Stale `c->since` corrupts `suspend_left()` / `F6 0C` and `sleep_ms`, mislabels shutdown reason and misses `EVT_DEEP`; late `AA 5D/70` can arm `c->reboot` during power-up (`SM-04`). |
| Evidence | `power_mgr.c:295-296,313,318-319,336,370-373,435-439,513-521,673-694`; `agent2-state-machine.md:306-310`. |
| Register / config fields | **No MMIO change.** `Core.power`, `Core.since`, `Core.wait`, `Core.reboot`, `Core.reboot_at`, `PowerState.suspend_ack_ms`, `PowerState.sleep_end`, `PowerState.last_shutdown_reason`, `PowerState.wake_lock_until`, `EVT_DEEP=20`, `EVT_WAKE_REFUSED=21`, `F6 07` history, `F6 0C` timers. |
| Proposed improvement | Always use `enter(c,new_power)` (including `PWR_SETTLE` and `PWR_DEEP`), set `sleep_end=SHUT_IMMEDIATE` when `!suspends(c)`, log `EVT_DEEP` on 11th PA10 wake cut, and gate `ask_reboot()` on `power_running(c)` (`PWR_RUN`). |
| Expected benefit | Correct timers, event log and history; no spurious reboot cycle on startup. |
| Performance impact | None. |
| Compatibility risk | Very low — only `c->since`, event log and telemetry reason change; verify stock comparison. |
| Complexity / Risk | Low / Low. |
| Dependencies | `REL-006`; `SM-06` reason accounting. |
| Verification | `core_test.c:2172-2204` (`timers_and_history`), `:2379-2439` (`phase3_hardening`), `:2146-2152`, `scenarios/silent-host.txt`, `scenarios/power.txt`; `tests/compare.py` unchanged. |

### REL-008 — Pop-free GPIO handover ordering and mute-lead contract
| Field | Detail |
|---|---|
| Tier / Priority / Category | **SW-verified assertions + HW-gated transient validation** / P1 / Audio sequencing |
| Maps from | `AQ-003`, `AMP-003`, `audio-checklist.md:03,10,11,29,31`, `board_audio_test.py` |
| Current implementation | `apply()` writes `map[]` with PB6 before PB13/PB7, then PF0/PF1 pair, then PA13 (`board.c:578-590`); `handover()` writes PB6→PA13→PA12→PB13 (`board.c:317-325`); `outputs()` mutes on first raw ignition/dip tick and holds amp for `amp_hold()` (`core.c:2035,2098`). |
| Problem | Pin ordering is a comment/literal-array convention with no compile-time invariant; pop-free lead times (`T_AMP_OFF=90`, `amp_on_ds`, `mute_lead_ds`, `amp_off_ds`) are **unmeasured on silicon**, so software-correct order may still produce an audible pop. |
| Evidence | `board.c:68-90,317-325,578-590`; `core.c:1968-1972,2033-2043,2098`; `board_audio_test.py:17-41,75-99`; `docs/audio-board-validation.md:17-21`; `scenarios/audio.txt:10601,13100,13401`. |
| Register / config fields | `GPIO(B,0x18)` BSRR bits 6 (PB6), 13 (PB13), 7 (PB7), 14 (PB14), 3 (PB3), 15 (PB15); `GPIO(A,0x18)` BSRR bits 13 (PA13), 12 (PA12 buzzer), 11 (PA11 IR); `GPIO(A,0x00/0x24)` PA13 mode/AF; `GPIO(F,0x18)` BSRR bits 0..1 and `GPIO(F,0x00)` bits 0..3; `Core.out.{unmute,mute,amp,antenna,gain0,gain1,beep}`, `Policy.mute_lead_ds`(16), `amp_on_ds`(17), `amp_off_ds`(18), `AudioOptions.gain_mute_10ms`(16), `source_mute_10ms`(17), `amp_rest_ds`(18), `amp_start_ds`(19), `amp_warm_ds`(20), `reverse_lag_ds`(21), `core_internal.h:21` `T_AMP_OFF=90`, `T_MUTE_PIN=10055`. |
| Proposed improvement | **SW:** add named pin constants and board-level assertions for every shutdown path (`ask_suspend`, `ask_reboot`, `handover`, `cut`, `fall_asleep`, dip): PB6 low strictly before PB13 low; PB6 low before/at PB13 rise when `amp_on_ds>0`; PF0/PF1 written once per transition; PA13 AF0/SWD at handover. **HW gate:** measure amplifier turn-on/off transients with `audio-test --step` and set minimum `amp_on_ds`/`amp_off_ds`/`mute_lead_ds` from measured settling time, not guesses. |
| Expected benefit | Prevents silent register-refactor regressions; converts pop-free timing from hypothesis to measurement. |
| Performance impact | Asserts/test-only for SW; longer mute leads add user-perceived silence if increased. |
| Compatibility risk | Very low for assertions; **medium** if default mute leads are changed (stock-equivalence). |
| Complexity / Risk | Low SW / High HW (bench). |
| Dependencies | `docs/audio-board-validation.md` bench execution; `AMP-003`, `AQ-003`. |
| Verification | `board_audio_test.py` (all 3 checks), `scenarios/audio.txt`, `core_test.c:603-645,880-927,991-1062`; bench scope trace per `docs/audio-board-validation.md:17-23`. |

### REL-009 — Amplifier fault / current / temperature feedback discovery and fail-safe mute
| Field | Detail |
|---|---|
| Tier / Priority / Category | **HW-gated** / P1 / Fault handling |
| Maps from | `AMP-007`, `AMP-008`, `AQ-009`, `docs/audio-checklist.md:66-67` |
| Current implementation | No amplifier fault input, current/temperature sense, or amp/DSP control bus; `PB13` is write-only output; `audio_amp_state()` derives state only from commanded level and timers. |
| Problem | An amplifier that fails to start, enters protection, overheats, or draws excess current is invisible; PB13 can remain high with lost audio or a fault condition. |
| Evidence | `audio.c:39-57`, `core.h:150-162`, `board.c:578-590`, `core.c:838-847` (SoC temp only), `docs/audio-checklist.md:66`. |
| Register / config fields | **To be discovered on physical board.** Candidate: unused GPIO input in `GPIO(A/B/C/F,0x08)` IDR + `GPIO(...,0x0C)` PUPDR + EXTI line in `EXTI(0x00/0x04/0x08/0x14)` if fault is edge-signalled, or I2C/UART peripheral registers (`RCC(0x10/0x14)` clock enable, `GPIO(A,0x00/0x04)` AF selection) for a digital amp. Firmware fields to add only after discovery: `Inputs.amp_fault`, `Core.amp_fault_latched`, `EVT_AMP_FAULT`, `F2` byte 58/69 or trailing-append byte 70, `F4 0A` fault counter. `F1 02` SoC temperature must **not** be used as amp temperature. |
| Proposed improvement | Phase 1 (bench): identify amplifier IC, fault/protect pin polarity, current and temperature telemetry, and DSP ownership. Phase 2 (only if a real fault signal exists): add debounced `amp_fault` input, fail-safe `PB6 low` immediately, `PB13 low` after `amp_hold()` minimal lead, latch with `EVT_AMP_FAULT`, and block PB13 re-rise until ignition cycle or bounded retry. |
| Expected benefit | Real amplifier protection instead of blind enable. |
| Performance impact | One input sample/tick. |
| Compatibility risk | Medium — new pin assignment must not conflict with existing L7870/E60/L6315 pinouts. |
| Complexity / Risk | High / High (wrong polarity or shared pin could mute or damage audio). |
| Dependencies | `AMP-008`, `AQ-009`, `docs/audio-board-validation.md`, `docs/single-unit-runbook.md`. |
| Verification | Bench fault injection on isolated fixture with load and current limit; host model test injecting `Inputs.amp_fault` asserting PB6→PB13 order. |

### REL-010 — 18-scenario physical bench validation of pops, clicks, gain and lost audio
| Field | Detail |
|---|---|
| Tier / Priority / Category | **HW-gated process** / P0 for deployment confidence / Acceptance |
| Maps from | `AQ-001`, `AQ-005`, `AQ-007`, `agent6-reliability.md` REL-08, `docs/audio-checklist.md:31,64-67` |
| Current implementation | All 18 matrix rows are verified only in the N32G031 behavioral model (`machine.py:1-8`); no electrical measurement of PB6/PA13/PB13/PB7/PF0/1, supply ripple, sleep current, or audio output exists. |
| Problem | Register traces cannot establish audibility, pin bias, amplifier settling, gain-code dB direction, or physical wake/browse transients. |
| Evidence | `board.c:1-3`, `specifications/head-unit.md:5`, `docs/audio-board-validation.md:3,15-26`, `docs/power-bench-validation.md:3,52-86`, `docs/single-unit-runbook.md:3-5,34,185,194`. |
| Register / config fields | **No firmware change.** Measurement points: `PB6`, `PA13` (with and without SWD probe), `PB13`, `PB7`, `PF0`, `PF1`, `PB14`, `PB3`, `PB15`, `PA1` supply divider, `PA12`/`PA11`, amplifier output/load; record `Policy` bytes 16–19, `AudioOptions` bytes 16–21, `PowerPolicy` 36 B, `F2` 70 B, `F4 09` 40-entry trace, `F4 0A` counters, `F3` fault log. |
| Proposed improvement | Execute `docs/audio-board-validation.md` §Bench record for all 18 matrix rows: 3 repetitions per configuration, stock baseline comparison, common time reference, scope audio output and control pins simultaneously, accept/reject thresholds for pop amplitude, gain-code monotonicity, and sleep bias. |
| Expected benefit | Converts `[unmeasured]`/`[unknown]` reliability claims into measured facts and permits closing checklist items 31, 64–67. |
| Performance impact | None on firmware. |
| Compatibility risk | None; hardware damage risk if current limits guessed — follow `docs/single-unit-runbook.md:40-46`. |
| Complexity / Risk | High (bench only, single unit). |
| Dependencies | Bench supply, DMM, scope with differential probe, audio load, 3.3 V UART adapter, SWD probe, stock USB stick; current-limited fixture. |
| Verification | Completed `docs/audio-board-validation.md` and `docs/power-bench-validation.md` tables; updated `docs/single-unit-runbook.md` baseline; explicit stock comparison for each scenario. |

### REL-011 — Android companion generation / USB queue invalidation hardening
| Field | Detail |
|---|---|
| Tier / Priority / Category | **SW-verified (JVM)** / P2 / Concurrency |
| Maps from | `docs/audio-checklist.md:24,27,41`; `AND-11`, `AND-12`; `AudioControl.java`, `SerialLink.java` |
| Current implementation | `AudioControl` uses `volatile int generation`, 1600 ms ack timeout, 15 s snapshot expiry, boot/uptime reset; `SerialLink.send()` checks `running && c == conn && valid.getAsBoolean()` on writer thread; `MainActivity` calls `audio.reset()` on disconnect and `onDestroy()`. |
| Problem | Residual risk: writer-thread queue admitted before a disconnect may still execute on the old `conn` until observed; stale F2 snapshots can remain briefly usable after USB detach until `onSerialStatus(false)` fires; config transactions (`MainActivity.handleWrite`) have their own lifecycle separate from `AudioControl`. |
| Evidence | `AudioControl.java:21,44-57,85-105,114-131`, `SerialLink.java:329-351,383-386`, `MainActivity.java:1128-1130,1278-1289`, `CompanionTests.java:259-353`. |
| Register / config fields | **No MCU MMIO change.** Android fields: `AudioControl.generation`, `.expected`, `.pending`, `.latest`, `.freshness`, `.boots`, `.uptime`; `SerialLink.running`, `.conn`, `.epOut`, `.writer` executor, `.reader`; `MainActivity.audio`, `.write`, `.power.connected`; wire protocol `F2` 70 B, `F0` 19 B (`boots`, `uptimeSeconds`), `F1 05`, `F1 FF 05`. |
| Proposed improvement | Add an explicit connection-epoch token shared by `AudioControl` and config transactions, invalidate all queued writer tasks on `serial.close()`/disconnect by epoch increment (not only `c == conn` comparison), and unify `handleWrite` cancellation with `AudioControl.reset()`. Keep "never replay writes" invariant. |
| Expected benefit | Stronger guarantee that no stale audio or configuration write survives reconnect/restart. |
| Performance impact | None. |
| Compatibility risk | Low — Android-side only, wire unchanged. |
| Complexity / Risk | Medium / Low. |
| Dependencies | `AND-11/12`; `CompanionTests.java` fake-port harness. |
| Verification | Extend `CompanionTests.audioControl` with disconnect-between-admission-and-write and reconnect-before-ack cases; run `android/build.sh` and existing JVM suite. |

### REL-012 — Diagnostic truthfulness: boot `EVT_AMP`, `QUIET_REVERSE`, trailing counters
| Field | Detail |
|---|---|
| Tier / Priority / Category | **SW-verified** / P3 / Diagnostics |
| Maps from | `AMP-002`, `IMP-16`, `docs/protocol.md:197`, `audio-checklist.md:32-34` |
| Current implementation | `core_init()` zeroes `out.amp=PIN_LOW`, then `power_init()` → `cut()` → `rest()` → `amp_drive(false,AMP_POWER)` logs `EVT_AMP(2)` at boot (`core.c:2300`, `power_mgr.c:282-302`, `core.c:1965`); `QUIET_REVERSE=8` is defined but never assigned (`core.h:213`). |
| Problem | Black-box log shows a phantom amp-off-by-power event on every boot; cause enum has an unreachable value and `docs/protocol.md:197` maps 9 to `QUIET_DIP`. |
| Evidence | `core.c:1959-1966,2300`, `power_mgr.c:282-302`, `audio.c:58-62`, `core.h:213`, `agent2-state-machine.md:364`. |
| Register / config fields | **No MMIO change.** `Core.booted`, `Core.out.amp`, `AudioLog.amp_starts`, `EVT_AMP=13`, `AMP_POWER=2` (`core_internal.h:61`), `Core.quiet_why`, `QUIET_*` (`core.h:213`), `F3`/`F3 02` event format, `F2` byte 66, `F4 09` signal 13. |
| Proposed improvement | Suppress `log_event(EVT_AMP,...)` in `amp_drive(false,AMP_POWER)` when `!c->booted && c->out.amp==PIN_LOW && !c->audio.amp_starts`; either remove `QUIET_REVERSE` or assign it when `POLICY_REV_MUTE` is the dominant PA13 cause and update `docs/protocol.md:197` consistently; add trailing-append `wake_arm_fault`/amp-fault counters only after REL-001/009. |
| Expected benefit | Truthful boot diagnostics and cause decoding. |
| Performance impact | Negligible. |
| Compatibility risk | Low — log/cause content only; `F2` 70 B layout unchanged for existing readers. |
| Complexity / Risk | Low / Low. |
| Dependencies | `AMP-002`, `REL-007`. |
| Verification | `core_test.c:1124-1143` (`audio_history`), `:970-989` (`audio_state`), new boot test asserting zero `EVT_AMP` before first amp start; `tests/compare.py` pin equivalence. |

### REL-013 — Cap host-requested 24 h ACC-off grace under battery protection
| Field | Detail |
|---|---|
| Tier / Priority / Category | **SW-verified** / P2/P3 / Battery/audio lifetime |
| Maps from | `agent6-reliability.md` REL-05 / REL-D5; `SM-06` |
| Current implementation | `0x7F hi lo` with ignition on sets `off_limit = min(minutes,1440)*60000 - 2000` (`core.c:1242-1249`), far above `rap_s` cap 1800 s (`power_mgr.c:115`). |
| Problem | A misbehaving host can hold PB6/PB13/PB7 and the Android SoC loaded for up to 24 h after ignition-off (unless low-voltage protection intervenes), risking battery drain. |
| Evidence | `core.c:1242-1249`, `power_mgr.c:115,469`, `core_internal.h:24`, `REL-D5`. |
| Register / config fields | **No MMIO change.** `Core.off_since`, `Core.off_limit`, `Core.acc`, `Core.out.{unmute,amp,antenna,supply}`, `PowerPolicy.flags & (PWR_FLAG_SLEEP_ADC\|PWR_FLAG_LOW_BATT_DEEP)`, `PowerLimits.rap_ms`, `PowerState.low_batt_latched`, `pm.lim.sleep_low`, `F6 0C` timers. |
| Proposed improvement | When `PWR_FLAG_SLEEP_ADC` or low-battery protection is active, clamp `0x7F` grace to `max(rap_ms, configurable_cap)` and force a bounded sleep-ADC check; keep exact 1440 min stock capability when `PowerPolicy` is all-zero. |
| Expected benefit | Bounded parked load without breaking stock compatibility. |
| Performance impact | None. |
| Compatibility risk | Medium if default profile is changed; zero for STOCK profile. |
| Complexity / Risk | Low / Low. |
| Dependencies | Product decision on maximum grace; `SM-06` single-owner `off_limit`. |
| Verification | `core_test.c` new test `0x7F 05 00` (20 h) under BALANCED asserting clamp; existing `tests/compare.py` stock "suspend delay applies once" unchanged. |

### REL-014 — Faster host partial-frame recovery
| Field | Detail |
|---|---|
| Tier / Priority / Category | **SW-verified** / P3 / Stale command exposure |
| Maps from | `agent6-reliability.md` REL-07 / REL-D8; `core.c:1259-1288,2328-2333` |
| Current implementation | `T_FRAME=100 ms` expiry drops **one** byte per timeout and reparses (`core.c:2328-2333`); `core_byte()` resets `rx_length=0` when 305-byte buffer is full (`:1285`), discarding in-flight valid traffic. |
| Problem | A stalled damaged frame can linger up to ~30 s and delay late-but-valid audio commands; buffer overflow can discard a freshly completed frame. |
| Evidence | `core_internal.h:35` (`T_FRAME=100`), `core.c:1213-1242,1259-1288,2328-2333`, `REL-D8`. |
| Register / config fields | **No MMIO change.** `Core.rx[FRAME_MAX+5=305]`, `Core.rx_length`, `Core.rx_at`, `Core.bad_frames`, `USART1(0x40013800)` SR/DR (`board.c:758-780`), `brd.rx_at`, `RX_SIZE=512` DMA CH5 ring (`board.c:64,765-780`), `core_host_reset()` (`core.c:904`). |
| Proposed improvement | On `T_FRAME` expiry, scan forward to the next `88 55` header (bounded by `rx_length`) instead of shifting one byte, and when the buffer is full preserve a valid newly completed frame before reset. |
| Expected benefit | Host audio commands recover in ≤100 ms rather than tens of seconds; less stale-command queueing. |
| Performance impact | O(305) once per stalled frame. |
| Compatibility risk | Low — damaged frames are already counted/dropped. |
| Complexity / Risk | Low / Low. |
| Dependencies | None. |
| Verification | New `core_test.c` test feeding 300 bytes starting `88 55 01 00` then a valid frame after 100 ms, asserting valid frame answered before 300 ms; re-run `core_test.c:56-97` (`link_rules`, `hostile_input`), `bus_test.py`. |

---

## 7. Overlaps, unknowns and proposal index

### 7.1 Overlaps with sibling agents and prior notes

| Other work | Relationship to this note |
|---|---|
| `docs/audit/notes/agent6-reliability.md` (REL-01..09, REL-D1..D9) | Agent 6 covers the whole-power reliability envelope (16 failure scenarios). This note specializes in the audio lifecycle, GPIO pin order, audio diagnostics and concurrency, and cross-maps: `REL-D1→REL-001`, `REL-D2→` (watchdog, no duplicate), `REL-D3→REL-002`, `REL-D4→REL-003`, `REL-D5→REL-013`, `REL-D6/D7→REL-007`, `REL-D8→REL-014`. Agent 6 `REL-08` (physical power bench) is subsumed by `REL-010` for audio-specific evidence. |
| `docs/audit/notes/agent2-state-machine.md` (SM-01..13) | `SM-08→REL-004`, `SM-09→REL-001`, `SM-12→REL-006`, `SM-01/02/04→REL-007`; state/flag ownership tables used directly. No duplicate SM proposal numbers. |
| `docs/audit/audio-investigation/agent2-amplifier-integration.md` (`AMP-001..009`) | `AMP-001→REL-004`, `AMP-002→REL-012`, `AMP-003→REL-008`, `AMP-007/008→REL-009`. Amp pin/policy schema kept consistent; this note adds lifecycle timing and concurrency. |
| `docs/audit/audio-investigation/agent4-audio-quality.md` (`AQ-001..009`) | `AQ-001/005/007/009→REL-010`, `AQ-003→REL-008`, `AQ-004→REL-008` bench, `AQ-006→REL-012`. |
| `docs/audit/audio-investigation/agent8-advanced-features.md` (`FEAT-*`, `HW-01..07`) | Confirms the MCU is a control-plane GPIO/serial supervisor with no audio samples; `FEAT-005` (amp sensor) depends on `REL-009`; all `HW-*` bench gates align with `REL-010`. Flash margin 512 B / 152 B (`47,616`/`47,976` vs `48,128` B) limits any additional audio firmware state. |
| `docs/audio-checklist.md`, `docs/audio-board-validation.md`, `docs/single-unit-runbook.md` | Checklist items 01–30, 32–42 are software-implemented; unchecked 31, 64–67 are hardware/device gates mapped to `REL-010`/`REL-009`. |

### 7.2 Explicit unknowns (cannot be settled from source or model)

1. **Physical pin functions, polarity, released-pin bias and amplifier settling time** — PB6/PB13/PA13/PB7/PF0/1 names are inferred from black-box original behavior (`specifications/head-unit.md:5`, `board.c:1-3`).
2. **Audible pop/click amplitude and gain-code dB direction/order** — no audio measurement; G0–G3 labels only (`docs/audio-checklist.md:65`).
3. **Amplifier/DSP identity, fault output, current and temperature feedback** — unknown; no firmware protection may be enabled before discovery (`REL-009`).
4. **Real NVIC preemption races** — `machine.py:5-7` does not preempt interrupts; ISR/main gating in §3.1 is proven only for modeled ordering.
5. **IWDG LSI startup/timeout tolerance and awake ADC `t_STAB`** — unmeasured; gates `REL-002` threshold and IWDG readiness.
6. **Physical recovery from a non-running image via USB/SWD** — `[unknown]` / "no tested procedure" (`docs/single-unit-runbook.md:34,185`).
7. **Live Android audio focus, USB detach during configuration writes, and real USB transport** — not covered by JVM fake-port tests (`docs/audio-checklist.md:64`).
8. **49.7-day timestamp wrap and cumulative `amp_ms` behavior on silicon** — extrapolated from source only.
9. **Whether a frozen non-zero PA1 ADC value can occur on real hardware** — `REL-002` is preventive; no fault injection exists on silicon.

### 7.3 Proposal index (SW-verified vs HW-gated)

| ID | Title | Tier | Priority |
|---|---|---|---|
| REL-001 | Atomic wake-edge handoff and fault counters | SW-verified | P2 |
| REL-002 | Awake ADC freshness / DMA stall detection | HW-gated threshold + SW logic | P2 |
| REL-003 | Bounded host-not-ready recovery and diagnostics | SW-verified (opt-in) | P2 |
| REL-004 | Unified amplifier start-allow predicate | SW-verified | P2 |
| REL-005 | Wrap-safe audio timestamp ledger | SW-verified | P3 |
| REL-006 | `>=` + fired guards for exact-equality pin triggers | SW-verified | P2 |
| REL-007 | Atomic power-state entry and suspend-reply guards | SW-verified | P2 |
| REL-008 | Pop-free GPIO handover ordering and mute-lead contract | SW assertions + HW-gated timing | P1 |
| REL-009 | Amplifier fault/current/temperature feedback | HW-gated | P1 |
| REL-010 | 18-scenario physical bench validation | HW-gated process | P0 |
| REL-011 | Android companion generation / USB queue invalidation | SW-verified (JVM) | P2 |
| REL-012 | Diagnostic truthfulness (`EVT_AMP`, `QUIET_REVERSE`) | SW-verified | P3 |
| REL-013 | Cap host 24 h ACC-off grace under battery protection | SW-verified (non-STOCK) | P2/P3 |
| REL-014 | Faster host partial-frame recovery | SW-verified | P3 |

**Bottom line:** the audio reliability core is deterministic and well guarded in the model — PB6 is muted before PB13 on every power-down and handover path, PF0/PF1 change as one atomic pair, amp starts are gated by a single per-session timer and power/host predicates, and all 114 scenario checks plus the host C/board-audio/audio-comparison suites pass on the current build. The remaining reliability risks are (a) **unmeasured electrical/pop behavior** on real L7870 silicon (`REL-010`, `REL-008`, `REL-009`), (b) **unbounded `!ready` silence and awake ADC/DMA stall detection** (`REL-003`, `REL-002`), (c) **small concurrency/wrap fragilities** (`REL-001`, `REL-005`, `REL-006`, `REL-014`), and (d) **diagnostic/state-predicate divergence** (`REL-004`, `REL-012`).
