# Deliverable 3 — State Machine Documentation (2026-12-28)

Audit of the **current working tree** (uncommitted stock-fidelity / PA10-wake / ADB-telemetry rework included). No production files were modified. Primary evidence: `target/n32g031/app/core.h`, `core.c`, `power_mgr.h`, `power_mgr.c`, `core_internal.h`, `board.c`; detailed derivations in [agent2-state-machine.md](../notes/agent2-state-machine.md).

## 1. State inventory (two superimposed state machines)

### 1.1 Wire-level `Power` enum — `core.h:185-187` (canonical, drives output pins)

| ID | Symbol | Role | Owner |
|---:|---|---|---|
| 0 | `PWR_OFF` | Host supply removed; waiting for `c->wait` | `power_mgr.c:272-279,462-464` |
| 1 | `PWR_SUPPLY` | `out.supply=PIN_HIGH`, waiting `T_HOST=1000` | `power_mgr.c:465-467` |
| 2 | `PWR_HOST` | `out.host_power=PIN_HIGH`, waiting `T_KEY=800` | `power_mgr.c:468` |
| 3 | `PWR_RUN` | Host running; ACC/RAP/low-voltage monitors active | `power_mgr.c:417-443`, `core.c:outputs` |
| 4 | `PWR_ASK` | Suspend request sent (`01 00 89 53`) | `power_mgr.c:394-406,445-458` |
| 5 | `PWR_CONFIRM` | Host answered `01 AA 5F` | `power_mgr.c:487-491` |
| 6 | `PWR_SETTLE` | Host answered `01 AA 61` | `power_mgr.c:492` |
| 7 | `PWR_SUSPEND` | Host answered `01 AA 62`; final suspend window | `power_mgr.c:471-474,493` |
| 8 | `PWR_SLEEP` | `out.sleep=true`; 8 MHz HSI + WFI; fast sleep / RAM retained | `power_mgr.c:315-325,475-477`, `board.c:370-395` |
| 9 | `PWR_DEEP` | `out.supply=PIN_LOW`; deep sleep / host power removed | `power_mgr.c:313,478` |
| 10 | `PWR_WAKE` | Wake pin sequence (`PB15` pulse, supply restore) | `power_mgr.c:332-335,479-483` |

### 1.2 Logical `IPM_*` overlay — `power_mgr.h:13-25`, projected by `logical_state()` at `power_mgr.c:529-541`

`IPM_OFF=0, STARTING=1, RUNNING=2, CRANKING=3, RETAINED_ACCESSORY=4, SUSPEND_PENDING=5, FAST_SLEEP=6, DEEP_SLEEP=7, LOW_BATTERY_SHUTDOWN=8, WAKE=9, FAULT_RECOVERY=10`. These are **diagnostic overlays**, not separate controllers; priority order in `logical_state`: low-battery shutdown > fault recovery (wake-lock or silent-host cycles) > cranking > retained accessory > wire-state mapping (`PWR_OFF→0, SUPPLY/HOST→1, RUN→2, ASK..SUSPEND→5, SLEEP→6, DEEP→7, WAKE→9`). `IPM_LOW_BATTERY_SHUTDOWN` can therefore be reported while `c->power==PWR_RUN` with the host still powered.

### 1.3 Other state representations (duplication / inconsistency risks)

- `Policy.flags` (`core.h:28`) duplicated as `POLICY_*` (`core.h:183`); `VEH_ACC=32` reserved; `QUIET_REVERSE` unused; `SLEEP_MODE_TIMED_DEEP=3` alias of `FAST_RESUME=2`; `NONE=IDLE=0xFF` (`core_internal.h:15`).
- Six overlapping readiness/sound flags: `ready`, `pm.host_wake_hold`, `alive`, `resuming`, `muted`, `soft`/`soft_at`; four reason fields (`last_wake_reason`, `last_shutdown_reason`, `shut_reason`, `sleep_end`, `core.h:229-231`).
- `panel_host` derived in `panel_request()` (`core.c:206-212`) and assigned directly by `01 00 C6/C7` (`core.c:663`).
- `off_limit` is written by both `core.c` (`0x7F`, `F1`, `F6`) and `power_mgr.c` (`power_on_acc`, `power_on_door`, `woken`, `power_init`) with no single owner — see defect D-04 / SM-04 / PWR-04.
- Synthetic prototype models (`prototype/src/model.c`, `supervisor.c`, `policy.c`, `controller.c`) use different phase sets (`Phase`, `SupPhase`, `PolicyStatus`); `specifications/power.md:3` explicitly marks them legacy synthetic, not N32G031 firmware.

## 2. Complete transition matrix (wire-level `Power`)

Entry/exit helpers: `enter(c,p)` sets `power=p; since=now` (`power_mgr.c:271`); `rest(c)` (`258-270`) clears host/panel/sound/amp state; `cut(wait)` (`272-279`) calls `rest`, forces `source=SOURCE_NONE`, sets `rtc_due` if `rtc_set`, drives `power_key=PIN_HIGH`, `camera/supply/host_power=PIN_LOW`, `enter(PWR_OFF)`, `wait`.

| From | Event / condition | To | Entry / exit actions | Timing & source |
|---|---|---|---|---|
| boot | `core_init` → `power_init` | `PWR_OFF` | `cut(T_SUPPLY_COLD=200)`, `shut_reason=SHUT_ACC_TIMEOUT`, `adc_min=crank_min_adc=NONE`, `power_refresh`, `off_limit=lim.rap_ms` | `core.c:2238-2262`; `power_mgr.c:495-502` |
| `PWR_OFF` | `age(since)>=wait` | `PWR_SUPPLY` | `out.supply=PIN_HIGH; enter()` | 200 cold / 1000 soft / 5000 reboot; `power_mgr.c:462-464` |
| `PWR_SUPPLY` | `age>=T_HOST` | `PWR_HOST` | `out.host_power=PIN_HIGH; enter()` | 1000 ms; `power_mgr.c:465-467` |
| `PWR_HOST` | `age>=T_KEY` | `PWR_RUN` | `run()`: `alive_since=off_since=panel_at=now`, `alive=host_back=false`, `power_key=PIN_RELEASED`, `second_at=now`; at `age>=T_FIRST=85`: `started=true; power_key=PIN_HIGH; ev0(0x61)` | 800 + 85 ms; `power_mgr.c:326-330,417-420,468` |
| `PWR_RUN` (ACC on) | heartbeat expiry | `PWR_RUN` (reboot armed) | `heartbeat=NONE; ask_reboot()` | `heartbeat*1000+T_BEAT(500)`; `core.c:519-521`, `power_mgr.c:421` |
| `PWR_RUN` (reboot) | `reboot && age(reboot_at)>=amp_hold(c,1000)` | `PWR_OFF` | `panel_refresh; ev0(0); if(!panel_keep){panel_on=false; out.panel=PIN_LOW}; cut(5000)` | ≥1000 + 5000 ms; `power_mgr.c:422-426` |
| `PWR_RUN` (ACC on) | `!alive && !low && age(alive_since)>=7100 && cycles<10 && !steady` | `PWR_OFF` | `++cycles; EVT_HOST_RESTART; cut(5000)` | `core.c:519`, `power_mgr.c:436-438` |
| `PWR_RUN` (ACC off) | `age(off_since)==T_OFF_NOTICE && !power_rap_keep_on` | `PWR_RUN` | `antenna(false); ev0(0)` | 3090 ms; `power_mgr.c:441` |
| `PWR_RUN` (ACC off / timeout / low) | `age(off_since)>=off_limit \|\| low_ends_run` | `PWR_RUN` (RAP closing) or `PWR_ASK` | `ask_suspend()`: if RAP & amp HIGH → `rap_closing=true; silence(QUIET_POWER)` (stay RUN); else mute, panel down, `ready=false`, `heartbeat=NONE`, `acc_out=PIN_LOW`, `ev0(0)`, `ev(0x89,0x53)`, `amp_off`, `antenna(false)`, `enter(PWR_ASK)`, `ask_at=learn_at=now` | RAP / 30 s / door / `7F` / low; `power_mgr.c:394-406,442` |
| `PWR_ASK` | `01 AA 5F` | `PWR_CONFIRM` | `suspend_ack_ms=age(since); event(0xFC,0xCF,1); ev(0x89,0x54); enter(PWR_CONFIRM); learn_at=now` | `power_mgr.c:486-491` |
| `PWR_CONFIRM` | `01 AA 61` | `PWR_SETTLE` | `c->power=PWR_SETTLE` **without `enter()`** (defect SM-01) | `power_mgr.c:492` |
| `PWR_SETTLE` | `01 AA 62` | `PWR_SUSPEND` | `enter(PWR_SUSPEND)` | `power_mgr.c:493` |
| `PWR_ASK/CONFIRM/SETTLE` | `c->acc && !(low && low_batt_latched)` | `PWR_WAKE` | `resume(T_KEY_WARM=2250)`; ACC-cancel path does **not** set `last_wake_reason=WAKE_IGNITION` (PWR-08) | `power_mgr.c:445-450` |
| `PWR_ASK/CONFIRM/SETTLE` | `!suspend_left()` | `PWR_SLEEP` | `suspend_failed_cnt++`; `fall_asleep(SHUT_ANDROID_TIMEOUT,off=true)` (`rest`, release pins, `host_power=PIN_LOW`, `out.sleep=true`, `plan_sleep`, `power_off()`, `EVT_SLEEP`) | Stock 120 s ASK + 125 s CONFIRM (shared window due SM-01); configured `suspend_timeout_s`; `power_mgr.c:412-416,450-457,315-325` |
| `PWR_ASK/CONFIRM/SETTLE` | reminder `age(learn_at)>=(1000 ASK / 3000)` | same | `ev(0x89, 0x53/0x54/0x55)` | `power_mgr.c:455-457` |
| `PWR_SUSPEND` | `c->acc \|\| age(since)>=(suspends?5100:100)` | `PWR_SLEEP` | `fall_asleep(pm.shut_reason, off=!acc && (IMMEDIATE \|\| low_batt_latched))` | `power_mgr.c:471-474` |
| `PWR_SLEEP` | `woken()` true (settled ACC / PA10 `host_wake` / PA15 `bus_wake`), guarded by `parked_wake_allowed` | `PWR_WAKE` | `cycles=0; out.sleep=false; camera=fan=PIN_HIGH; panel=acc_out=PIN_LOW; off_limit=lim.rap_ms; shut_reason=SHUT_ACC_TIMEOUT; bus_run=parked; host_wake_hold=host; last_wake_reason=host?5:parked?3:2; bus_rearm(); antenna=amp=PIN_LOW; resume(250); EVT_WAKE` | `power_mgr.c:361-393` |
| `PWR_SLEEP` | 11th PA10 wake while parked | `PWR_DEEP` | `power_off(); went_down(EVT_WAKE_REFUSED,SHUT_WAKE_LOOP)` — no `enter()`, `sleep_end` stale, no `EVT_DEEP` (SM-03/D-03) | `power_mgr.c:370-372` |
| `PWR_SLEEP` | `!woken && !left_of(since,sleep_ms)` | `PWR_DEEP` | `power_off(); went_down(EVT_DEEP,pm.sleep_end)` | `plan_sleep`: stock 120 s, immediate 0, configured `fast_sleep_m`/`max_park_h`, or `T_DEEP_OFF=11850` when `!suspends`; `power_mgr.c:291-307,475-477` |
| `PWR_DEEP` | `woken(c,100)` (ACC / CAN EXTI; low-batt latch blocks serial wake) | `PWR_WAKE` | same `woken` common actions, lead=100 ms | `power_mgr.c:478` |
| `PWR_WAKE` | `age==wait && out.supply==PIN_HIGH` | same | `out.power_key=PIN_LOW` — **skipped on deep-sleep wake** because supply is still LOW until `wait+100` (PWR-06) | `power_mgr.c:480` |
| `PWR_WAKE` | `age==wait+100` | same | `out.host_power=out.supply=PIN_HIGH` | `power_mgr.c:481` |
| `PWR_WAKE` | `age>=wait+T_KEY_LOW(300)` | `PWR_RUN` | `run(); out.power_key=PIN_HIGH` | lead +300 ms; `power_mgr.c:482` |

## 3. State-transition diagram

```mermaid
stateDiagram-v2
    [*] --> PWR_OFF : core_init / power_init / cut(wait)
    PWR_OFF --> PWR_SUPPLY : age>=wait; supply=HIGH
    PWR_SUPPLY --> PWR_HOST : 1000ms; host_power=HIGH
    PWR_HOST --> PWR_RUN : 800ms; run(); +85ms power_key=HIGH
    PWR_RUN --> PWR_OFF : reboot / silent host 7100ms x<=10 / soft off; cut(5000)
    PWR_RUN --> PWR_RUN : RAP closing / antenna off at 3090ms
    PWR_RUN --> PWR_ASK : age(off_since)>=off_limit or low_ends_run; ask_suspend()
    PWR_ASK --> PWR_CONFIRM : 01 AA 5F
    PWR_CONFIRM --> PWR_SETTLE : 01 AA 61 (since NOT updated — SM-01)
    PWR_SETTLE --> PWR_SUSPEND : 01 AA 62
    PWR_ASK --> PWR_WAKE : ACC on; resume(2250)
    PWR_CONFIRM --> PWR_WAKE : ACC on; resume(2250)
    PWR_SETTLE --> PWR_WAKE : ACC on; resume(2250)
    PWR_ASK --> PWR_SLEEP : suspend_left()==0; fall_asleep(SHUT_ANDROID_TIMEOUT,off)
    PWR_CONFIRM --> PWR_SLEEP : suspend_left()==0
    PWR_SETTLE --> PWR_SLEEP : suspend_left()==0
    PWR_SUSPEND --> PWR_SLEEP : ACC on or 5100/100ms; fall_asleep(shut_reason)
    PWR_SLEEP --> PWR_WAKE : woken() (ACC / PA10 host / CAN EXTI); resume(250)
    PWR_SLEEP --> PWR_DEEP : sleep_ms elapsed or 11th PA10 wake; power_off()
    PWR_DEEP --> PWR_WAKE : woken() (ACC / CAN EXTI); resume(100)
    PWR_WAKE --> PWR_RUN : age>=wait+300; run(); power_key=HIGH
```

Logical `IPM_*` overlay diagram: [agent2-state-machine.md §3.2](../notes/agent2-state-machine.md).

## 4. Initialization, shutdown and wake-up dependency graphs

Full Mermaid graphs (initialization, shutdown, wake-up) and exact call chains are in [agent2-state-machine.md §3.3–3.5, §4](../notes/agent2-state-machine.md). Summary of key sequences:

- **Initialization**: `start.S` → `board_main` (`board.c:631`) → `reset_evidence` (597, `.noinit` streak ≥8 → `enter_bootloader`) → IWDG/PVD/clock/SysTick → `image_valid` → `pins_setup`/`pwm_setup`/`adc_setup` → `init_core_settings` (`store_load`/`import_stock`/`preset_apply`) → `core_init` (`core.c:2238`) → `power_init` (`power_mgr.c:495` → `power_refresh` → `cut(200)`) → `uart_setup`/`trial_init`/NVIC → main loop `sample`→`core_tick` (`PWR_OFF→SUPPLY→HOST→RUN`, 1885 ms + 85 ms to first key pulse).
- **Shutdown**: raw `PB12` → `core_tick` 7E ACC-hold overlay (`core.c:2270-2296`) → `settle(&acc_filter, 500 ms)` → `EVT_ACC_OFF`, `power_on_acc` → `running` → `ask_suspend` (`rap_closing` if amp HIGH) → `PWR_ASK` (`5F/61/62` or ACC cancel or timeout) → `fall_asleep` → `plan_sleep` → `power_off` → `board.c:slow_down` (8 MHz HSI, WFI) → `PWR_SLEEP` → `PWR_DEEP` + `EVT_DEEP`.
- **Wake-up**: ignition (`PB12` 20 ms ON debounce) or PA3<114×48@100 ms → EXTI10 armed → 7 PA10 falling edges, or PA15 ≥3 edges/50 ms + `CAN_FLAG_WAKE_EXTI` → `woken()` → `parked_wake_allowed()` → `resume(250/100)` → `PWR_WAKE` pin sequence → `run()` → `running()` clears `host_wake_hold` 1230 ms after ACC settle (postponed while `c->low`).

## 5. Error / recovery paths

- Silent host: ≤10 `cut(5000)` cycles (`EVT_HOST_RESTART`, `power_mgr.c:436-438`), disabled in trial `TRIAL_RETRY` (`core.steady`).
- Suspend negotiation timeout: `fall_asleep(SHUT_ANDROID_TIMEOUT, true)` → deep sleep; ACC return in `PWR_ASK..SETTLE` → `resume(2250)`; ACC return in `PWR_SUSPEND` deliberately finishes suspend first.
- Low voltage / crank: `power_supply` (`223-249`) with `T_LOW=500`, `T_OK=1200`, `T_LOW_LEAST=1110`, EMA, stuck-zero fault, 60 s crank retry window, `low_batt_latched`; three consecutive low/failed sleep ADC samples → `SHUT_LOW_BATT`/`SHUT_FAULT`.
- Wake-loop guard: `parked_wake_allowed` (`337-359`), ≤5 wakes/15 min, `wake_lock_until` doubling up to 64×, cleared on expiry or ACC return.
- Reset/fault: `.noinit` 32 B retained block (`board.c:21-29,147-178`), 8-fault streak → bootloader; trial handover/prompt/`F4 04` confirm; `EVT_BOOT` + `WAKE_WATCHDOG` on reset cause 2.
- Flash persistence: 4-page CRC-32 log with magic-last and part-wise fallback (`store.c:74-122`), save retries (`SAVE_RETRIES=3`), PVD gate + `core_can_save`.

## 6. Invalid / missing transitions, races and duplicated state

Confirmed issues (details in [agent2-state-machine.md §5-7](../notes/agent2-state-machine.md)):
1. **SM-01** `power_reply(0x61)` bypasses `enter()` → shared confirm/settle timeout (`power_mgr.c:492`).
2. **SM-02 / PWR-06** `PWR_WAKE` power-key pulse skipped on `PWR_DEEP` wake (`power_mgr.c:480-481`); hardware requirement unverified.
3. **SM-03 / D-03** `power_off()` bypasses `enter()`/`rest()`; 11th PA10 cut leaves `sleep_end` stale, no `EVT_DEEP` (`power_mgr.c:313,370-372`).
4. **SM-04 / PWR-04** `off_limit` silently reset by `F1`, `F6`, `7F` edits, reverting door-shortened RAP (`core.c:782,1082,1177`).
5. **SM-05** `ask_reboot()` from `01 AA 5D/70` ungated by `PWR_RUN` (`core.c:557,519`).
6. **SM-06 / PWR-08** wake reason not updated on ACC-cancel in `PWR_ASK..SETTLE`; `EVT_WAKE_REFUSED` records a "shut" history entry while unit stays asleep.
7. **SM-09 / SM-10 (D-10)** non-atomic ISR/main wake-edge read-then-zero (`board.c:75-88` vs `board.c:465-467,476-477`); `core_bus_tx()` serialization depends on external `cpsid i`.
8. **D-02 (`core.c`)** `announce` / `01 00 01` not gated on `PWR_RUN`, allowing `ready`-gated commands during startup/suspend negotiation.
9. **Exact-equality one-shots** (`age==T_OFF_NOTICE`, `age==wait`, `age==wait+100`) assume uninterrupted 1 ms tick cadence.

Transitions are **not atomic** across `core.c`/`power_mgr.c`/`board.c`; there is no single state owner or transaction journal. Synchronization relies on the cooperative 1 ms `core_tick` and `cpsid i` around UART/DMA ring access.
