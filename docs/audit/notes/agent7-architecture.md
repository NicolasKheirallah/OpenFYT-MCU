# Agent 7 — Consolidated Architecture & Improvement Analysis (READ-ONLY)

Scope: current working tree of `/Users/nicolaskheirallah/Documents/GitHub/OpenFYT-MCU` on 2026-12-28 (uncommitted rework of `core.c/.h`, `power_mgr.c/.h`, `board.c`, `machine.py`, Android companion). **No production source, docs, config, or firmware was modified.** This file is the only permitted write.

Sources consolidated:
- Agent 1 (`pm-architect`, in-conversation): `PWR-01..PWR-12`, four cross-cutting architecture verdicts.
- Agent 2 (`state-machine`): `docs/audit/notes/agent2-state-machine.md` — `SM-01..SM-13`, `D-01..D-14`.
- Agent 3 (`mcu-hardware`, in-conversation): `MCU-01..MCU-10`, `D-01..D-10`, hardware/stock-fidelity constraints.
- Agent 4 (`android-integration`): `docs/audit/notes/agent4-android.md` — `AND-01..AND-14`, `D-01..D-18`.
- Agent 5 (`perf-resources`): `docs/audit/notes/agent5-perf.md` — `PERF-01..PERF-10`, `D-01..D-10`, MEASURED/ESTIMATED/DOCUMENTED labels.
- Agent 6 (`reliability`): `docs/audit/notes/agent6-reliability.md` — `REL-01..REL-09`, `REL-D1..REL-D9`.

Verification: every high-severity or disputed claim was re-read directly in the working tree (`core.c`, `power_mgr.c`, `board.c`, `audio.c`, `store.c`, `DrivingStateBridge.java`, `ThermalFeedService.java`, `MainActivity.java`, `PowerSession.java`, `docs/power-management.md`, `docs/flash-budget.md`, linker/binary artifacts). Host C tests (`./build/n32g031-core-tests`) and five scenario files were executed read-only and passed. `docs/audit/engineering-audit-2026-12-27.md` is a stale historical snapshot (predates the working-tree power rework) and is **not** used as evidence.

---

## 1. Systemic root-cause patterns

### P1 — Duplicated power/state ownership across `core.c`, `power_mgr.c`, `board.c`, Android
**Every occurrence (file:line)**
- Shutdown deadline `c->off_limit` written in ≥7 sites: `power_mgr.c:379` (`woken`), `:500` (`power_init`), `:524-525` (`power_on_door`), `core.c:782` (`F1 01/04`), `:1082` (`F6` any `dirty`), `:1177-1178` (`01 7F`), `:2194` (ACC-on settle).
- Host-readiness / sound lifecycle: `c->ready`, `c->alive`, `c->soft`/`soft_at`, `c->resuming`, `c->muted`, `pm.host_wake_hold` written by both `core.c:472-518,596-671,2194-2203,2232-2235` and `power_mgr.c:258-270,394-406,240`.
- Output pins `c->out.*` written by `core.c:outputs` (`:1969-2052`) and by `power_mgr.c:cut/fall_asleep/ask_suspend/woken/running/power_step` (`:272-279,313-325,375-390,394-406,463-483`); applied by `board.c:509-591`.
- Supply eligibility re-implemented three times: `power_mgr.c:223-249` (`c->low`, `power_dipped`), `core.c:2237` (`core_can_save` from raw `in.supply`), `board.c:808-816` (`store_save` gate, no `!brd.slow`).
- ACC authority split: `core.c:2182-2204` debounced `c->acc` + `7E` hold (`core.c:2270-2296`) vs `power_mgr.c:366` raw `c->in.acc`; wake authorization split between `woken()` (`power_mgr.c:361-393`) and `suspending()` (`:445-450`, bypasses `woken`).
- Board owns sample cadence and EXTI arming (`board.c:445-491`, `:381-389`) and static `asleep/quiet` output state (`board.c:516`), while `power_mgr.c:315-325` decides sleep.
- Android duplicates vehicle-state proof (`F1 06` lease, `core.c:791-797,1855-1858`) and F5/F6 stationary proof (`PowerSession.java:58-63,130`) without a coordinated shutdown/wake handshake (Agent 4 §1.3, §3).

**Common root cause:** no single authoritative lifecycle/power controller API; peer modules mutate a shared ~4,008 B `Core` struct directly (`agent5-perf.md:107`).

**Affected modules:** `power_mgr.c`, `core.c`, `board.c`, `audio.c`, Android `PowerSession.java`/`MainActivity.java`.

**Architectural consequences:** unrelated `F6` policy bytes silently cancel a `7F` or door-accelerated suspend (`PWR-04`, `SM-04`); `01 00 00`/`01 00 01` accepted during teardown (`SM-02`); flash save from stale voltage during sleep (`PWR-02`); wake reason not recorded on ACC-return-from-ASK (`PWR-08`); telemetry (`F2`, `F6 04/07/0C`) disagrees with pin reality.

**Systemic solution:** `power_mgr.c` becomes sole owner of power state, deadlines with reason, supply eligibility, and wake authorization via mutators (`power_set_rap_limit`, `power_authorize_wake`, `power_can_save`); `core.c` supplies debounced inputs and dispatches commands; `board.c` supplies raw samples/edge counters and applies `Outputs`; Android exposes vehicle state through one background owner. Consolidate `c->ready`/`alive`/`soft`/`resuming` into one `HostPhase` object (`SM-03`).

**Regression risks:** STOCK timing/pin equivalence (`power_mgr.h:8`, `docs/power-management.md:19`); PA10 two-stage `host_wake_hold` gating (`core_test.c:2401-2426`, `power_mgr.c:429-432`); 512 B flash margin (`agent5-perf.md:103`).

---

### P2 — Polling-centric 1 ms loop over event-driven latches, with exact-equality one-shots
**Every occurrence**
- Single 1 kHz SysTick (`board.c:72,280,394,403,651`), catch-up loop `done!=brd.ticks` (`board.c:771-776`), `WFI` only between burst boundaries (`board.c:839-845`); full `core_tick` every ms (`core.c:2263-2334`).
- `c->resting` skips `outputs/color`, `every_second`, `bus_report/bus_service`, `audio_record` for 1023/1024 ms asleep (`core.c:2311-2322`, `board.c:776`), but `input_changes` (4 `settle` filters, `core.c:2176-2230`), `power_step`, `power_supply→supply_asleep`, `power_account`, `beep_tick`, `clock_tick`, `headlight` still run every ms.
- Wake edges latched in ISR (`board.c:73-89`) and polled/consumed in `sample()`/`host_activity()` without interrupt mask (`board.c:465-467,476-477`); TX ring shared with `bus_handler` ISR relies on caller-side masking (`board.c:118,828-836`, `core.c:138-151`).
- Exact-equality one-shots: `power_mgr.c:441` (`age(off_since)==T_OFF_NOTICE`), `core.c:243` (`age(low_at)==T_OFF_NOTICE`), `power_mgr.c:480-482` (`age==wait`, `==wait+100`) (`PWR-10`, `SM-12`, `D-14`).
- PA3 arming poll 10/s for ≤4.8 s (`board.c:365,445-468`) using `sleep_adc_sample()` busy-wait (`:425-442`); sleep PA1 poll every 5–15 s (`:480-485`).
- Measured emulator cost: 3,595,034 instr/s awake idle vs 1,251,258 in `PWR_SLEEP`, 1,225,310 in `PWR_DEEP` (`agent5-perf.md:131-137`); unconditional 1 kHz `apply()` re-writes 10 pins + 4 PWM registers (`board.c:509-591`, `PERF-02`); free-running 10-channel DMA ADC scan consumed at 1 ms/5 ms (`board.c:299-318,469-491,409-423`, `PERF-06`).

**Common root cause:** no event/timer abstraction; every asynchronous signal is reduced to a polled counter or equality timestamp in one loop.

**Affected modules:** `board.c`, `core.c`, `power_mgr.c`.

**Architectural consequences:** narrow lost-edge window (hypothesis, `D-10` Agent 2); tick-jitter fragility; high idle instruction rate and analog/clock activity; 1000 IWDG feeds/s and ~5 s watchdog protection while asleep.

**Systemic solution:** keep WFI + ISR-latched edges for stock fidelity; add atomic `brd_take_*_edges()` and documented `core_bus_tx()` precondition (`SM-09`); convert one-shots to `>=` with fired markers (`SM-12`); skip dead `settle` filters in `resting` and shadow-cache `apply()` (`PERF-02`, Agent 1 §3). Defer LPTIM/STOP until bench validation (P1 of §4).

**Regression risks:** IR/buzzer pulse shaping in `wave_handler` (`board.c:124-139`); EXTI/DMA default priority 0 can preempt `wave_handler` (`board.c:674-677`); ADC `t_STAB` unknown (`docs/power-management.md:157`).

---

### P3 — Repeated initialization and unstable resource lifecycle ownership
**Every occurrence**
- Every MCU reset runs `core_init→power_init→cut(T_SUPPLY_COLD=200)` (`core.c:2238-2262`, `power_mgr.c:495-502`), removing host rails ≥200 + 1000 + 800 + 85 ms (`power_mgr.c:462-483`); boot logs spurious `EVT_AMP(2)` (`power_mgr.c:269`, `core.c:1927-1934`).
- `MainActivity.onCreate` always calls `connectFirstUsb()` (`MainActivity.java:270`), and `powerLink(true)` on every connect/restart (`:109-113,1367-1369,1465-1473`) resets `PowerSession`/`featureAttempts`/`discoveryAt`, reissuing `F4 02`×2 + `F6 00`.
- `ThermalFeedService.onStartCommand` can be called repeatedly (BootReceiver + onCreate + toggle, `ThermalFeedService.java:34-50,74-101`); `PollLoop.start()` is idempotent per instance (`PollLoop.java:32-36`).
- `SerialLink.close()` unregisters receivers but leaves `sharedInstance` set (`SerialLink.java:425-435`); `ThermalFeedService.feed()` reuses `shared()` without listener/receiver registration (`:57-60`) → lost hot-plug (`AND-09`, `D-08` Agent 4).
- `SerialLink.runOnWorker` clears the whole 16-deep writer queue on `RejectedExecutionException` (`SerialLink.java:111-118`), dropping control operations (`AND-06`).
- `FytServiceClient` single 5 s `reopen` on `onBindingDied`, no rebind on `onServiceDisconnected`/`onNullBinding` (`FytServiceClient.java:152-169`, `AND-08`).
- Scenario harness `reset` re-initializes `Core` via `core_init` and restores only clock/timestamp fields (`scenario.c:200-208`) — test-harness only.

**Common root cause:** no ref-counted owner for shared USB/service resources; initialization treated as cheap/idempotent without lifecycle state.

**Affected modules:** `board.c`, `core.c`, `power_mgr.c`, Android `MainActivity.java`, `SerialLink.java`, `ThermalFeedService.java`, `FytServiceClient.java`.

**Architectural consequences:** dropped frames and re-discovery bursts after update/restart; no hot-plug when Activity is gone; host reboot glitches on MCU reset; duplicated telemetry requests.

**Systemic solution:** ref-counted `SerialLink` handle with receiver re-registration and separate priority control queue; idempotent discovery gated by session state; bounded backoff rebind/reconnect; keep MCU cold-boot power sequence intact (stock invariant) and improve reset-cause logging instead.

**Regression risks:** USB permission prompts (`allowPrompt=false` in background), Android 14+ FGS start rules, stock comparison of startup frames.

---

### P4 — Missing peripheral shutdown and unverified electrical/hardware hygiene
**Every occurrence**
- `slow_down()` disables PLL/ADC/DMA/USART1/2/TIM3/8 and switches to HSI 8 MHz, but leaves AFIO/AHB/APB bits and TIM6 clock enabled (`board.c:390-394`, `MCU-03`).
- `pin()` sets MODER/BSRR only, never PUPDR (`board.c:52-57`); PA10 retains internal pull-up in dark sleep (`board.c:290,458,529-549`, `MCU-01`/`D-01`), while PA9 is explicitly driven low and PA14/PA15 pulls cleared — showing awareness of back-power but not covering PA10.
- PA14 SWCLK taken over by USART2_TX at ~10.055 s even with no CAN traffic (`board.c:520-523`, `T_MUTE_PIN=10055` in `core_internal.h:20`, `MCU-10`/`D-10`).
- TIM3/8 `UIE` set with no NVIC enable (`board.c:297,674-677`, `D-06`); EXTI/DMA IRQ8/IRQ10 left at priority 0 (`board.c:674`, `D-04`).
- `sleep_adc_sample()` PA3 single-shot failure latches `host_low_samples=HOST_ADC_FAILED=255`, permanently disarming PA10 for that sleep (`board.c:365,455`, `REL-D1`).
- No STOP mode; 1 kHz SysTick + IWDG in 8 MHz HSI WFI (`board.c:370-395,636-645,843`, `PWR-12`/`MCU-02`).
- Boot-time PB15/PC15 high glitch ~1 ms before first `apply()` (`board.c:283,290,775-776`, `D-09` MCU).
- Flash save allowed while asleep from stale ADC (`board.c:808-816` + `core.c:2237`, `PWR-02`); full 512 B page erase for 4-byte `boot_flag` (`board.c:175,235`, `PERF-09`).
- No vendor datasheet/header/schematic in repo; magic register offsets and inferred polarities (`board_l7870.h:6-26`, `board.c:1-3`, `machine.py:3-7`, `MCU-05`/`D-07`); undocumented writes `RCC(8)=0x00BF0000`, `RCC(0x2C)=0x3805`, `GPIO(*,0x2C)=0` (`board.c:272,277,285`).

**Common root cause:** hardware power domains/pin electrical behavior are behavioral inferences from one original firmware image, with no single sleep-entry peripheral shutdown checklist or canonical register definitions.

**Affected modules:** `board.c`, `board_l7870.h`, `machine.py`, `power_mgr.c`, `core.c`.

**Architectural consequences:** unverified sleep current and wake latency; plausible back-power/battery drain and flash-write risk; high change risk for any low-power optimization.

**Systemic solution:** commit canonical vendor register definitions (`MCU-05`); define one `board_sleep_enter`/`board_sleep_exit` peripheral + pull-up checklist (`MCU-01/03/04/10`); execute bench validation (`MCU-09`/`REL-08`) before STOP or ADC duty-cycling.

**Regression risks:** high — pin modes/pulls and clock gating directly affect stock electrical equivalence, SWD access, CAN-box power, and IR/buzzer timing.

---

### P5 — Inconsistent state synchronization and duplicated state encodings
**Every occurrence**
- `Power` (11 wire states, `core.h:185-187`) vs `IPM_*` (11 logical states, `power_mgr.h:13-25`) many-to-one projection plus overlays (`power_mgr.c:529-541`); `IPM_LOW_BATTERY_SHUTDOWN` can be reported while `PWR_RUN`, `IPM_FAULT_RECOVERY` overrides `IPM_WAKE` (`Agent2 §5.3`).
- Six overlapping host-up flags (`c->ready`, `pm.host_wake_hold`, `c->alive`, `c->resuming`, `c->muted`, `c->soft`/`soft_at`, `core.h:239,253-254`) with 10+ scattered write sites.
- Four reason fields (`last_wake_reason`, `last_shutdown_reason`, `shut_reason`, `sleep_end`, `core.h:229-231`), updated at `power_mgr.c:291-311,313,357,371,447-449,476,505-517`; `went_down()` records shutdown reason even on `EVT_WAKE_REFUSED` (`power_mgr.c:308-311,357`); `plan_sleep()` leaves `SHUT_FAST_SLEEP_EXP` when `!suspends` (`:295-296`).
- `PWR_CONFIRM→PWR_SETTLE` bypasses `enter()` (`power_mgr.c:492`), `power_off()` bypasses `enter()`/`rest()` (`:313`) → shared 125 s stock timeout and stale `c->since`.
- `audio_amp_state()` (`audio.c:34-53`) omits `!c->alive || !c->ready || c->amp_off_at` start gate used in `outputs()` (`core.c:1999`).
- Six wake counters (`pm.host_wakes`, `park_wakes`, `wake_win_cnt`, `unexpected_wakes`, `wake_loop_trips`, `brd.host_edges`; `Agent2 §5.3`).
- `panel_host` dual role (derived `panel_refresh` at `core.c:206-212` vs `C6/C7` direct at `:663`).
- `pm->trend` signed cast bug: rising change 3..127 stored as positive magnitude and ≥128 wraps negative, while `adapted_minutes` treats `<0` as falling (`power_mgr.c:158-162,286`, `PWR-03`).
- Android: `manualVehPending` cannot arbitrate auto/manual `F1 06` echoes (`MainActivity.java:803-810,1413-1422`, `DrivingStateBridge.java:158-166`); `DrivingStateBridge` 3 km/h threshold vs MCU `veh_speed_kmh>0` (`DrivingStateBridge.java:23,142` vs `core.c:967-969`); `EVENT_NAMES` omits `EVT_DEEP`/`EVT_WAKE_REFUSED` (`OpenFytProtocol.java:32-36`); `quietForUpdate()` stops `ThermalFeedService` without clearing `tempFeed` (`MainActivity.java:1082,267`, `AND-10`).
- Dead/duplicated definitions: `QUIET_REVERSE` never assigned (`core.h:211`), `Policy.flags`/`POLICY_*` duplicated (`core.h:28,183`), `NONE`/`IDLE` both `0xFF` (`core_internal.h:15`), `SLEEP_MODE_TIMED_DEEP` alias (`power_mgr.h:42`).

**Common root cause:** multiple partial representations of one lifecycle/physical fact, each with independent writers and freshness rules.

**Affected modules:** `core.c`, `power_mgr.c`, `audio.c`, Android UI/service classes, protocol docs.

**Architectural consequences:** false shutdown history, incorrect active-timer reports, misleading amp/black-box diagnostics, parking-video fail-closed block, UI/interlock contradiction.

**Systemic solution:** one canonical `HostPhase` + single `record_shutdown(c, code, reason)` + single `wake_authorize()` + shared `audio_amp_start_allowed()` + per-source freshness metadata; derived `IPM_*`/`F6` projections from canonical state; clean dead enums and refresh docs.

**Regression risks:** `F2`/`F3`/`F6` wire layout and `tests/compare.py` stock-equivalence comparisons; Android history parsers (`Power.java:388-403`).

---

### P6 — Hardcoded delays and stock-fidelity timing assumptions
**Every occurrence**
- ~60 observed stock timing constants in `core_internal.h:18-36` and `power_mgr.c:5-16` (`T_ACC=20`, `T_ACC_LOST=500`, `T_SUPPLY_COLD=200`, `T_HOST=1000`, `T_KEY=800`, `T_FIRST=85`, `T_ALIVE=7100`, `CYCLE_LIMIT=10`, `T_ASK_LIMIT=120000`, `T_CONFIRM_LIMIT=125000`, `T_SUSPEND=5100`, `T_DEEP_OFF=11850`, `T_DEEP=120000`, `T_FRAME=100`, `T_SAVE=2000`, `T_SAVE_GAP=10000`).
- Board/boot constants: `PROBE_MS=10000`, `HOST_ARM_SAMPLES=48`×100 ms, `IWDG(4)=4`/`IWDG(8)=2500` ≈5 s (`board.c:16,365,638-645`); `CRASH_LIMIT=8`/`HEALTHY_MS=30000` (`board.c:14,780`); `TRIAL_MS=300000` in 15 s slices (`trial.h:12-20`).
- Android timeouts: USB bulk 300/150 ms (`SerialLink.java:340,363`), `PowerSession` 1400 ms and 3-failure permanent latch (`:98-103,113`), `AudioControl` 1600 ms (`AudioControl.java:100-104`), legacy write 2500 ms (`MainActivity.java:932`), `ThermalFeedService` 5000 ms (`:25`), `DrivingStateBridge` 2000/5000 ms (`:18-19`).
- Exact-equality one-shots (`power_mgr.c:441,480-482`, `core.c:243`); `T_FRAME` 1-byte/100 ms drain up to ~30 s for a 305-byte stalled frame (`core.c:2297-2302`, `REL-D8`); `0x7F` allows 1440 min vs `rap_s` cap 1800 s (`core.c:1177`, `power_mgr.c:100`, `REL-D5`); `low_sleep_adc` range 40..115 allows ~4 V sleep floor (`power_mgr.c:89,131`, `PWR-01`).

**Common root cause:** timings empirically copied from one original firmware image with no symbolic timing contract separating frozen STOCK constants from configurable policies.

**Affected modules:** all.

**Architectural consequences:** fragile to tick jitter and real silicon tolerances; slow damaged-frame recovery; host-requested grace can defeat battery policy; calibration policy can undercut sleep protection.

**Systemic solution:** freeze STOCK constants; convert deadline triggers to `>=` + fired markers (`SM-12`); clamp/policy-validate `0x7F` and `low_sleep_adc` in non-STOCK modes; name and document all constants with stock-vs-configurable columns; scan to next `88 55` header on `T_FRAME` (`REL-07`).

**Regression risks:** any STOCK constant change breaks equivalence; `tests/compare.py` and `core_test.c` must gate.

---

### P7 — Unbounded retries, poisoned latches, and missing fault-state exits
**Every occurrence**
- `host_low_samples=HOST_ADC_FAILED(255)` on one failed PA3 conversion: `<48` never true again for that sleep; no fault counter (`board.c:365,455`, `REL-D1`).
- `c->ready==false` unbounded while ignition is on if host sends valid frames (`alive()` fires on any valid frame, `core.c:1226`) but never `01 00 00` → amp off, audio muted indefinitely (`core.c:472-518,1999`, `REL-D4`).
- `0x7F` 24 h ACC-off grace (`core.c:1177`, `REL-D5`); wake-loop lock doubling to 64×60 s ≈4.5 months (`power_mgr.c:342-355`, `WAKE_LOCK_DOUBLINGS=6`).
- Awake ADC stuck detection only counts zeros (`pm->adc_zero_streak==50`, `power_mgr.c:228-230`); frozen non-zero DMA/ADC defeats battery protection and flash gating (`REL-D3`).
- IWDG PVU/RVU/OVU `ready_bits()` return ignored (`board.c:638-645`, `REL-D2`).
- `PowerSession.due[id]=Long.MAX_VALUE` after 3 timeouts; `F6 04` failure disables all F6 writes (`PowerSession.java:98-103,130`, `AND-06`); `PowerSession.poll()` advances `due` even when `send()` fails (`PowerSession.java:183-189`, `PERF-10`).
- `FytServiceClient` single 5 s rebind on `onBindingDied`, none on `onServiceDisconnected`/`onNullBinding` (`FytServiceClient.java:152-169`, `AND-08`); `SerialLink` no periodic reconnect when thermal feed off (`SerialLink.java:93-109`, `AND-06`).
- `low_sleep_adc=40` with calibrated `low_shut_mv=12000` permits sleeping to ~4 V (`power_mgr.c:89,131`, `PWR-01`).

**Common root cause:** local bounds added without a system-level fault/confidence state or recovery path for "measurement or peer untrustworthy".

**Affected modules:** `board.c`, `power_mgr.c`, `core.c`, Android `PowerSession.java`, `SerialLink.java`, `FytServiceClient.java`.

**Architectural consequences:** silent loss of a wake source or telemetry page; unbounded battery load or audio silence; no operator-visible fault.

**Systemic solution:** explicit `fault_latched`/degraded state and clock-gap detection (`SM-10`), bounded cooldowns with automatic retry and freshness budgets, fail-safe on failed/stale samples, fault counters surfaced via `F6 05`/`F6 04` and Android diagnostics.

**Regression risks:** false triggers on real ADC/Doze timing; wake-lock behavior affects parked battery life; opt-in policy flag to preserve STOCK.

---

### P8 — Uncoordinated Android↔MCU shutdown, wake, and background lifecycle
**Every occurrence**
- Android has no `ACTION_SHUTDOWN`/`ACTION_USER_PRESENT`/screen receivers; sends no `01 AA 5D/70`, `7F 00`, or `01 AA 60` on shutdown; no `01 00 00` announce on USB connect (Agent 4 §1.3, §3).
- `DrivingStateBridge.tick()` runs only inside foreground `MainActivity.livePoll` with `power.connected && write==null` (`MainActivity.java:117,120,137-138,1128`); `onStop` removes `livePoll` → `F1 06` 5 s lease expires (`core.c:1855-1858`), defeating RAP door detection, moving interlock, night/reverse OR-ing, F6 write gating (`AND-02`, `D-02`).
- `ThermalFeedService` has no `WakeLock`; `Handler.postDelayed` on main Looper can stall in Doze → `F1 02` gap → `fan_failsafe_s` default 60 s forces fan ON (`ThermalFeedService.java:25,52-53`, `core.c:742-759`, `AND-01`, `D-03`).
- `F1 06` never sets `VEH_HANDBRAKE` (`DrivingStateBridge.java:30,74-103,148`); with fresh `F1 06` and `LINE_HANDBRAKE`, fail-closed `core.c:182-189` forces `brake_state()=0` (parking video blocked, `AND-03`, `D-01`).
- MCU suspend handshake `01 AA 5F/61/62` has no token or clock-gap detection (`power_mgr.c:486-494`, `core.c:2134-2153`, `SM-10`/`D-11`); `PWR_SUSPEND` deliberately ignores ACC return (`power_mgr.c:471-474`); `suspending()` calls `resume()` directly on ACC return in ASK/CONFIRM/SETTLE (`:447-449`).

**Common root cause:** Android is implemented as a foreground UI app rather than a lifecycle peer; the MCU's suspend protocol is stock-constrained and one-way.

**Affected modules:** Android `MainActivity.java`, `DrivingStateBridge.java`, `ThermalFeedService.java`, `SerialLink.java`, `FytServiceClient.java`; MCU `core.c`, `power_mgr.c`.

**Architectural consequences:** lost vehicle proof on backgrounding, fan fail-safe on Doze, parking interlock failure, stale suspend replies across host sessions.

**Systemic solution:** one background/foreground service owning `F1 06` + `F1 02` with partial wake lock around polls, bounded FYT/USB reconnection, and persisted opt-in state; phase-strict handling of `5F/61/62` without wire tokens; optional opt-in shutdown notice without altering STOCK frames.

**Regression risks:** Android 14+ background FGS restrictions and `specialUse` declaration (`AndroidManifest.xml:8-9,52-59`), ~50 B/s extra UART traffic, USB permission prompts.

---

### P9 — Wake-source proliferation with scattered guards
**Every occurrence**
- Ignition PB12 (`board.c:473` → `core.c:2185` → `power_mgr.c:366`); PA10 host serial (`board.c:73-78,445-468` → `power_mgr.c:364,370,387` `WAKE_HOST_SERIAL=5`, 10-wake hard supply cut); PA15 CAN EXTI (`board.c:79-88,381-389,476` → `power_mgr.c:368` gated by `CAN_FLAG_WAKE_EXTI`); ACC return during `PWR_ASK/CONFIRM/SETTLE` bypassing `woken()` (`power_mgr.c:447-449`); reset causes `WAKE_WATCHDOG=4`/`WAKE_POWER_ON=1` (`core.c:2266`); `01 7F` soft-off (`core.c:1173-1180`); `5F/61/62` replies (`core.c:547-558`).
- Guards scattered: `parked_wake_allowed` (`power_mgr.c:337-359`), `host_wakes>10` (`:370`), `low_batt_latched` (`:340`), `suspends()`/`mask&0x40` (`board.c:446`, `power_mgr.c:364`), `CAN_FLAG_WAKE_EXTI` (`:368`), six wake counters (Agent 2 §5.3).

**Common root cause:** each wake source added with its own enable/deny predicate and counter, not one authorization pipeline.

**Affected modules:** `board.c`, `power_mgr.c`, `core.c`.

**Architectural consequences:** inconsistent `last_wake_reason`, uneven battery-loop enforcement, duplicated counters, hard-to-audit wake matrix.

**Systemic solution:** single `wake_authorize(c, source)` funnel setting `last_wake_reason` and applying battery/loop guards uniformly; ignition retains unconditional priority; keep watchdog/power-on as reset-origin metadata, not runtime wakes; document the PA10 10-wake hard cut and `PWR_SUSPEND` finish rule (`Agent1 §4`, `PWR-08`, `SM-06`).

**Regression risks:** PA10 two-stage stock gate, opt-in CAN wake, 10-wake hard cut, `core_test.c:2051-2099,2379-2439`.

---

### P10 — Excessive/duplicate serial traffic and UI-thread churn
**Every occurrence**
- Android overlapping polls: `livePoll` 250/1000 ms (`MainActivity.java:115-144`), `pollTelemetry` (`:363-373`), `handleAdbRefresh` 9-frame burst (`:1225-1240`), `AudioControl.request` fallback `F2` at 100 ms (`AudioControl.java:100-104,130`), `liveRefresh` 350 ms (`MainActivity.java:880-883`), ack follow-ups (`:1413-1422,1577`), `PowerSession` per-page F6 cadence (`PowerSession.java:154-182`, `AND-11`/`D-16`).
- `DrivingStateBridge.tick()` emits on every integer speed/illum change (`DrivingStateBridge.java:158-166`, up to 1 Hz).
- MCU-originated periodic frames: `every_second()` 2–4 frames/s regardless of change (`core.c:2154-2166`), repeated `send_reverse` every 100 ms + 10× (`core.c:2217-2221`), `0x89 0x53` ASK reminder once per second (`power_mgr.c:455-457`), `idle_at` notices (`core.c:2029-2031`).
- Android per-frame telemetry amplification: `AdbTelemetry.recordCanTap/recordDiag/recordFytSignal` build JSON + `String.format` hex + decode per frame and `Log.i` (`AdbTelemetry.java:33-41,118-123,155-162,178-183,502-510`; `MainActivity.java:1320,1362,1481,1519-1520`); `CanBusScreen.appendTapFrame` decodes again and rebuilds 40-line `TextView` (`CanBusScreen.java:530-552`); `BlackboxScreen.updateStatus` rebuilds up to 24 rows on every `F4 05` (`BlackboxScreen.java:202-209,244-274`, `PERF-04/08`).
- Measured emulator: 0/20/100 valid 6 B `0x2E` frames/s → 0/20/100 `0xE9` frames and 16/156/716 host payload bytes/s (`agent5-perf.md:62-64`); Android total ~35 B/s minimum to ~250–350 B/s peak (~2–3% of 115200 8N1, `agent4-android.md:291-294`).
- Persistence amplification: 61–107 word programs + 1 erase/4 saves (measured, `store.c:91-122`, `agent5-perf.md:148-160`); `TRIAL_TICK` 1 flash program/15 s (`trial.c:100-104`).

**Common root cause:** multiple independent polling/ack/UI schedulers with no single-flight or change-detection layer.

**Affected modules:** Android `MainActivity.java`, `PowerSession.java`, `DrivingStateBridge.java`, `AdbTelemetry.java`, `CanBusScreen.java`, `BlackboxScreen.java`; MCU `core.c`, `power_mgr.c`, `store.c`, `trial.c`.

**Architectural consequences:** duplicate parses and cache churn, `TX_SIZE=1024` queue pressure (`core.h:10`, `core.c:93-104`), flash wear and ~20–40 ms erase stalls; not raw link saturation.

**Systemic solution:** per-opcode minimum-interval / single-flight coalescing scheduler on Android UI thread (safety-critical writes bypass), `F1 06` debounce, lazy JSON serialization + ≤10 Hz `TextView` throttling, cached `Pages` survey (`PERF-03`), output shadow cache (`PERF-02`). Do not remove MCU periodic frames that serve host-liveness/trial evidence without equivalence checks (`agent5-perf.md:210`).

**Regression risks:** manual-refresh latency; `CompanionTests.java:799-853` JSON/output parity; `tests/compare.py` stock host frames; 512 B flash margin for MCU-side caching (`PERF-02`).

---

### P11 — Persistent background activity and resource-lifetime leaks
**Every occurrence**
- `ThermalFeedService` `START_STICKY` with 5 s `Handler.postDelayed` forever and no wake lock (`ThermalFeedService.java:25,53,100`, `PollLoop.java:20,43-53`); `ThermalReader` opens all thermal zones + `type` files every 5 s (`ThermalReader.java:11-42`).
- `quietForUpdate()` stops feed without clearing `tempFeed` preference → restarts next `onCreate`; `DashboardScreen.stopSwitches()` clears switch only (`MainActivity.java:1082,267,408-409`, `DashboardScreen.java:47-49`, `AND-10`).
- `benchKeepAlive` saved only in `savedInstanceState` (`MainActivity.java:258,1113`, `AND-14`).
- `SerialLink.close()` leaves singleton with receivers unregistered while service keeps using it (`SerialLink.java:425-435`, `ThermalFeedService.java:57-60`, `AND-09`); reader thread allocates `acc.toByteArray()` on every bulk read (`SerialLink.java:377`).
- Always-on 1 kHz SysTick + IWDG + continuous ADC DMA + 10-channel scan while awake (`board.c:72,777,299-318`, `PERF-02/06`).

**Common root cause:** no single reference-counted background owner; periodic work scheduled by Handler timers without wake-lock or lifetime accounting.

**Affected modules:** Android `ThermalFeedService.java`, `ThermalReader.java`, `MainActivity.java`, `SerialLink.java`; MCU `board.c`.

**Architectural consequences:** Doze stalls and fan fail-safe, silent feed restart after update, hot-plug loss, continuous CPU/analog current.

**Systemic solution:** one background service owning both feeds with partial wake lock around each transfer, ref-counted USB handle, aligned persisted state, trimmed sysfs reads (`PERF-07`), and MCU duty-cycling only after hardware validation.

**Regression risks:** FGS restrictions, permission prompts, ADC `t_STAB` on silicon.

---

## 2. Deduplicated, conflict-resolved improvement backlog (IMP-01..IMP-19)

Priority labels: **C** = correctness/safety-critical, **H** = high, **M** = medium, **L** = low, **G** = hardware-gated/conditional. Each of the 68 source proposals maps to exactly one canonical IMP (PWR-12 has an evidence half and a decision half).

### IMP-01 [C] — Single authoritative power/state controller
**Maps:** `PWR-04`, `SM-03`, `SM-04`, Agent 1 §2 (duplicated ownership), Agent 2 §6 (ownership table).
**Consolidated problem/evidence:** `off_limit` has ≥7 writers (`power_mgr.c:379,500,524-525`, `core.c:782,1082,1177-1178,2194`); unrelated `F6` edits reset `7F`/door deadlines. `c->ready`/`alive`/`soft`/`resuming` and `out.*` are co-written by `core.c` and `power_mgr.c` (`core.c:472-518,596-671,2194-2235`; `power_mgr.c:258-270,394-406`).
**Change:** `power_mgr` owns state, `off_limit`/`shut_at` with reason, supply eligibility, and wake authorization via `power_*` mutators; `core.c` calls mutators instead of writing `off_limit`/`ready`/`out.*`; introduce `HostPhase` (`HOST_OFF/BOOTING/PARKED_PA10/READY/SUSPENDING`) with `c->ready` as read-only mirror (`SM-03`). Keep `rap_limit` policy-derived and `event_limit` (`7F`, door, low) event-derived with `effective_deadline=min(...)` (`SM-04`).
**Conflicts resolved:** Stock fidelity preserved (no timing constants changed); PA10 two-stage `host_wake_hold` must remain identical (`core_test.c:2401-2426`).
**Verification:** `core_test` `suspend_frames`, `sound_and_lines`, `retained_sound`, `tests/compare.py`, new `7F`+door+`F6 02` test.
**Risks:** medium cross-module interface change; 512 B flash margin.

### IMP-02 [H] — Atomic state entry and coherent shutdown/wake telemetry
**Maps:** `SM-01`, `SM-06`, `SM-11`, `REL-06`.
**Consolidated problem/evidence:** `power_reply(0x61)` (`power_mgr.c:492`) and `power_off()` (`:313`) bypass `enter()`, sharing one 125 s confirm+settle timeout and leaving `c->since` stale; `plan_sleep()` leaves `sleep_end=SHUT_FAST_SLEEP_EXP` for `!suspends` (`:295-296`); `went_down()` records `last_shutdown_reason` for `EVT_WAKE_REFUSED` (`:308-311,357`), and PA10 11th-wake cut omits `EVT_DEEP`/`sleep_end` (`:370-372`); boot logs spurious `EVT_AMP(2)` (`power_mgr.c:269`, `core.c:1927-1934`).
**Change:** `power_enter(c,p,reason)` sets `power`, `since`, and reason atomically; `record_shutdown(c,code,reason)` only on real supply/host removal; `EVT_WAKE_REFUSED` distinct history kind; `sleep_end=SHUT_IMMEDIATE` when `!suspends`; `EVT_DEEP` on 11th PA10 wake; guard `amp_drive(false,AMP_POWER)` in `rest()` with `c->booted`; include `PWR_SUSPEND` in `F6 0C asked` or add separate field.
**Conflicts resolved:** `F6 04/07/0C` wire semantics tighten; coordinate with Android `Power.java` parser before changing history kind. Stock timing changes only in the previously broken direction (confirm+settle get documented 125 s each).
**Verification:** `core_test.c:2136,1802,2379`, `timers_and_history`, scenario `reset.txt`.

### IMP-03 [H] — Gate host commands on settled power session; bound `c->ready`
**Maps:** `SM-02`, `SM-05`, `REL-04`.
**Consolidated problem/evidence:** `state_command` (`core.c:596-671`) gates `announce()` (`01 00 00`, `:621`) and soft-off (`01 00 01`, `:622`) only on `!power_table_held`, not `PWR_RUN`; `ask_reboot()` via `01 AA 5D/70` (`core.c:557,519`) is ungated; `c->ready==false` is unbounded while ignition is on if a chatty host never sends `01 00 00` (`core.c:1226,1999`, `REL-D4`).
**Change:** require `c->power==PWR_RUN` (or `audio_up(c)` for RAP) for `announce`/soft-off; re-clear `ready=false` in `ask_suspend`; gate `5D/70` on powered session or clear `reboot` in `run()`; opt-in bounded prompt/retry (`core_prompt()`) after `T_ALIVE`+grace without `01 00 00`, with distinct event and no extra frames in STOCK.
**Conflicts resolved:** REL-04 extra frames would break `tests/compare.py` stock equivalence → opt-in policy flag only; RAP must still accept host commands with ACC off.
**Verification:** new unit tests injecting `01 00 00/01 00 01` in `PWR_OFF/SUPPLY/HOST/ASK/SUSPEND` and `01 AA 70` at t=100 ms; `tests/compare.py` unchanged for STOCK.

### IMP-04 [C] — Battery-protection invariants and supply-signal integrity
**Maps:** `PWR-01`, `PWR-03`, `PWR-09`, `PWR-11`, `REL-03`, `REL-05`.
**Consolidated problem/evidence:** `low_sleep_adc` validated 40..115 but overrides `sleep_low` unconditionally (`power_mgr.c:89,131`) → ~4 V sleep floor with calibrated `low_shut_mv=12000`; `01 7F` allows 1440 min (`core.c:1177`) vs `rap_s` max 1800 s (`power_mgr.c:100`); `pm->trend=(int8_t)(change)` turns rises ≥3 into positive magnitudes and ≥128 into negative (`power_mgr.c:158-162,286`); calibrated policies still checked against legacy `low_hyst_adc` (`:111`); F6 reports EMA `adc_filt` while decisions use raw `in.supply` (`:153,646-647,223-249`, `core.c:2237`); awake ADC only detects 50 consecutive zeros, not frozen non-zero (`:228-230`).
**Change:** enforce `sleep_low > low_off` (calibration-aware reject/clamp); clamp `0x7F` under non-STOCK low-battery/sleep-ADC protection; normalize trend to `-1/0/+1`; skip legacy hysteresis check when mV limits active; add awake ADC freshness/DMA scan-completion counter treating no fresh conversion as `adc_fault` and gating flash saves; document raw-vs-filtered decision semantics (keep raw trips for STOCK fidelity).
**Conflicts resolved:** Do not change raw trip behavior in STOCK; frozen-ADC false-trigger threshold must be characterized on silicon (dependent on IMP-09).
**Verification:** `power_policy_valid`+`power_refresh` unit tests, `adc_fault` injection with frozen non-zero `m.analog[1]`, `0x7F 05 00` clamp, `low_hyst_adc=40` calibrated policy.

### IMP-05 [C] — Flash-save electrical safety and persistence efficiency
**Maps:** `PWR-02`, `MCU-08`, `PERF-03`, `PERF-09`.
**Consolidated problem/evidence:** `core_can_save()` uses instantaneous raw supply (`core.c:2237`), `board.c:808-816` performs `store_save()` whenever `save_pending` with **no `!brd.slow` guard**, and `core_tick` sets `out.save` when `power!=PWR_RUN` (`core.c:2328-2333`); in sleep ADC/DMA are off (`board.c:379`) so `in->supply` is stale (last sample or initial `0xFF`, `board.c:678,478-486`), risking a ~20–40 ms page erase at 8 MHz HSI (`board.c:392`). `flash_idle()` 4 M polls with one IWDG feed approaches ~5 s WDT; `PGERR` bit never checked (`board.c:182-220`). Measured 61–107 word programs + 1 erase/4 saves; `survey()` scans 4 pages (~424 reads) every save (`store.c:20-36,91-122`). `boot_flag` erases a 512 B page for 1 word (`board.c:175,235`).
**Change:** require `!brd.slow`, `!c->low`, hysteresis-checked `adc_filt`, and fresh sample for saves; flush dirty settings before sleep entry; feed IWDG inside bounded `flash_idle` and clear/check all W1C error bits incl. `PGERR`; cache `Pages` survey within boot (`PERF-03` option a); consider `T_SAVE_GAP` increase only after power-loss-window review; skip `boot_flag` erase when page is blank (bench-gated for resident bootloader expectations).
**Conflicts resolved:** `T_SAVE_GAP` extension trades persistence window for wear — do not enable by default without product decision; survey cache is single-boot with zero format change (low risk).
**Verification:** emulator injection of `out.save` during sleep/crank asserting no `store_save`; `core_test.c:181-270`, `preset_test.py`, `import_test.py`, `update_test.py`, power-cut injection.

### IMP-06 [H] — Unified wake authorization, atomic ISR handoffs, recoverable PA10 arming
**Maps:** `PWR-06`, `PWR-08`, `SM-09`, `SM-10`, `REL-01`, Agent 1 §4.
**Consolidated problem/evidence:** `suspending()` (`power_mgr.c:447-449`) calls `resume()` directly, bypassing `woken()` and leaving `last_wake_reason` stale; `PWR_WAKE` `:480` drives `power_key=PIN_LOW` only if `out.supply==PIN_HIGH`, so deep-sleep wake (`power_off` sets supply low, `:313`) has no power-key low pulse (verify vs stock before changing, `PWR-06`); `exti_handler` increments volatile edge counters (`board.c:73-89`) read-then-zero without `cpsid i` (`:465-467,476-477`); TX ring serialization depends on call-site guards (`:118,828-836`, `core.c:138-151`); one PA3 ADC failure sets `host_low_samples=255` permanently disarming PA10 (`board.c:365,455`); no token/clock-gap on `5F/61/62` (`power_mgr.c:486-494`).
**Change:** single `wake_authorize(c, source)` setting `last_wake_reason` and applying `parked_wake_allowed` uniformly, ignition priority preserved; `brd_take_host_edges()`/`brd_take_bus_wake_edges()` with `cpsid i`; document/assert `core_bus_tx()` guard; cap PA3 consecutive failures (e.g. 3) with periodic retry and add `host_arm_fault` counter to `F6 05`; phase-strict `5F/61/62` rejection and `EVT_CLOCK_GAP`/`fault_latched` with internal `host_session_id` for F6 diagnostics only. Verify deep-wake PB15 waveform against original firmware trace before touching `PWR_WAKE`.
**Conflicts resolved:** **No required token on `01 AA 5F/61/62`** (would break stock hosts); prototype `supervisor.c` timings are synthetic and must not be imported.
**Verification:** PA3 `adc_dead` injection in `image_test.py`, `core_test.c:2051-2099,2379-2439`, `scenarios/wake.txt`, `bus_test.py`, delayed/duplicate `5F/61/62` soak, `tests/compare.py` PB15 waveform.

### IMP-07 [H] — Boot, reset, watchdog-readiness, and bootloader exception safety
**Maps:** `REL-02`, `MCU-07`, MCU `D-09` (boot output glitch).
**Consolidated problem/evidence:** IWDG PVU/RVU/OVU `ready_bits()` return ignored (`board.c:638-645`), and `machine.py:265-266` always returns 0 for `IWDG+0xC`, so normal tests cannot catch a non-ready watchdog; `enter_bootloader()` sets `REG(0xE000ED04u)=1u<<27|1u<<25` (PendSV+SysTick pends) then `cpsie i; bx` into an unvalidated resident bootloader (`board.c:246,251`) with PendSV priority 0 (`board.c:674`); `GPIO(B,0x14)`/`GPIO(C,0x14)` preload PB15/PC15 high ~1 ms before first `apply()` (`board.c:283,290,775-776`).
**Change:** require IWDG PVU/RVU within a bounded deadline with retained fault + bounded handover/retry; model IWDG status bits faithfully in `machine.py`; remove ICSR pends on handover (or justify from bootloader disassembly + bench); drive PB15/PC15 safe in `pins_setup`.
**Conflicts resolved:** IWDG readiness reboot risk on slow LSI → gate on bench LSI characterization (IMP-09); do not introduce unbounded boot-loop.
**Verification:** `startup_test.py` persistent-IWDG-not-ready case, `integrity_test.py:317-331`, `board_audio_test.py::handovers`, bench `EB 00 01`/trial expiry/recovery chord with logic analyzer.

### IMP-08 [H] — Canonical hardware register authority and dark-sleep/clock/NVIC hygiene
**Maps:** `MCU-01`, `MCU-03`, `MCU-04`, `MCU-05`, `MCU-06`, `MCU-10`, MCU `D-01`, `D-04`, `D-05`, `D-06`, `D-07`, `D-10`.
**Consolidated problem/evidence:** no vendor datasheet/header/schematic in repo; magic offsets in `board_l7870.h:6-26` and undocumented `RCC(8)=0x00BF0000`, `RCC(0x2C)=0x3805`, `GPIO(*,0x2C)=0` (`board.c:272,277,285`); PA10 internal pull-up retained in dark sleep (`board.c:290,52-57,458,529-549`) while PA9/PA14/PA15 are explicitly protected; `slow_down()` leaves AFIO/AHB/APB/TIM6 clocks (`board.c:390-394`); IRQ8/IRQ10 default priority 0 vs `wave_handler` TIM6 priority 2 (`board.c:674-677`); TIM3/8 `UIE` set without NVIC enable (`board.c:297`); backlight scale `(out->backlight*166112u)>>16` gives 98.75 % at 100 % despite "Exact for 0..100" (`board.c:557`); PA14 SWCLK taken over at ~10.055 s even with no CAN TX (`board.c:520-523`, `core_internal.h:20`).
**Change:** commit canonical vendor register/bit definitions with byte-identical binary refactor (`MCU-05`); clear PA10 PUPDR in dark sleep and restore on exit; gate unused clocks in `slow_down()`/`speed_up()`; set IRQ8/IRQ10 priority 1–2, PendSV/SysTick 3, clear dead `UIE`; fix backlight constant to `level*320/100`; optionally defer PA14 takeover until `bus_head!=bus_tail` after bench.
**Conflicts resolved:** PA10 pull-up and PA14 timing depend on external board wiring (unknown without schematic) → bench-gated; MCU-06 changes stock brightness by ≤1.25 % → verify glare/LED current and stock equivalence before enabling.
**Verification:** byte-identical build diff for register-header refactor, register diff, dark-sleep current + scope PA9/PA10/PA14/PA15/PB4, `board_audio_test.py`, `bus_test.py`.

### IMP-09 [C, process] — Physical bench validation of all electrical claims
**Maps:** `MCU-09`, `REL-08`, `PWR-12` (evidence gate), `PERF-05`/`PERF-06` (dependencies).
**Consolidated problem/evidence:** `docs/power-bench-validation.md:3` states none of the electrical measurements have been performed on physical L7870 silicon; table `:52-62` all `[pending]`; `docs/single-unit-runbook.md:3-5,34,185,194` marks recovery `[unknown]`/`[emulator]` and "The emulator has not been compared with the real chip"; `board.c:1-3` "Nothing here has been checked on a physical board"; `docs/power-management.md:132,157` says ADC 127≈11.2 V is unmeasured and PA10 wake path is emulated only.
**Change:** execute bench §§2-6 with current-limited supply, DMM, scope, 3.3 V UART adapter, SWD backup per runbook: PA1/PA3 divider calibration, `t_STAB`, crank dip, RUN/FAST_SLEEP/DEEP_SLEEP current matrix, 3-sample sleep battery protection, wake-loop lock, PA10/PA15 wake latency and false-wake rate, IWDG LSI tolerance, flash erase latency, USB/SWD trial rollback; add PA10 wake and `host_wake_hold` steps to the bench guide.
**Conflicts resolved:** highest external priority — every STOP/clock-gating/ADC/pin optimization depends on these measurements.
**Verification:** completed `docs/power-bench-validation.md` tables and updated `docs/single-unit-runbook.md` baseline.

### IMP-10 [M] — Comms framing recovery and tick-jitter robustness
**Maps:** `REL-07`, `PWR-10`, `SM-12`, Agent 2 `D-14`, `REL-D8`.
**Consolidated problem/evidence:** `T_FRAME=100 ms` drops 1 byte per timeout (`core.c:2297-2302`), up to ~30 s for a 305-byte stalled frame, and `core_byte()` zeroes `rx_length` on overflow (`:1239`); exact-equality triggers (`power_mgr.c:441,480-482`, `core.c:243`) assume uninterrupted 1 ms tick.
**Change:** on `T_FRAME` expiry, discard up to next `88 55` header bounded by `rx_length` and preserve valid newly completed frame; replace `==` with `>=` plus per-state fired markers/phase bits.
**Conflicts resolved:** identical on a 1 ms tick; no STOCK behavior change.
**Verification:** `core_test.c:49-90,2279-2298`, delayed-tick injection, scenario suite.

### IMP-11 [H] — Android background vehicle/thermal lifecycle service and wakelock
**Maps:** `AND-01`, `AND-02`, `AND-08`, `AND-10`, Agent 4 `D-02`, `D-03`, `D-09`, `D-11`, `D-12`.
**Consolidated problem/evidence:** `livePoll` foreground-only (`MainActivity.java:117,1128`), `F1 06` 5 s lease expires on backgrounding (`core.c:1855-1858`); no `WakeLock` anywhere in `android/src`, `ThermalFeedService` uses `Handler.postDelayed` at 5 s (`ThermalFeedService.java:25,52-53`) → Doze stalls → fan fail-safe after 60 s (`core.c:742-759`); `FytServiceClient` no rebind on `onServiceDisconnected`/`onNullBinding` and one 5 s retry on `onBindingDied` (`FytServiceClient.java:152-169`); `start()` returns true before `startForeground` succeeds (`ThermalFeedService.java:34-46,74-101`); `quietForUpdate()` stops feed without clearing `tempFeed` (`MainActivity.java:1082,267`).
**Change:** move `DrivingStateBridge.tick()` and `F1 06` keepalive into the existing `specialUse` foreground service (`AndroidManifest.xml:52-59`) alongside `F1 02`, holding a `PARTIAL_WAKE_LOCK` only around each poll/transfer (released in `finally`); bounded exponential FYT Binder rebind guarded by generation; report actual `startForeground` outcome to UI; align persisted `tempFeed` flags in `quietForUpdate()`.
**Conflicts resolved:** Android 14+ background FGS start restrictions → only start when persisted opt-in flags require it; surface refusal instead of silent success; ~50 B/s additional UART traffic acceptable.
**Verification:** background >10 s asserting `F5 00` `vehValid` bit 3 and `F4 05` `fanMode` stays 1; Doze screen-off >2× `fan_failsafe_s`; `am force-stop com.syu.ms` restart; update→relaunch feed stays off.

### IMP-12 [M] — Android USB link resilience and truthful connection state
**Maps:** `AND-06`, `AND-09`, `AND-13`, Agent 4 `D-05`, `D-08`, `D-13`.
**Consolidated problem/evidence:** no periodic reconnect without `ThermalFeedService`; repeated `connectFirstUsb` without backoff; `runOnWorker` clears entire 16-deep writer queue on rejection (`SerialLink.java:111-118`); `send()` returns queue admission only (`:322-351`); `close()` leaves `sharedInstance` with receivers unregistered (`:425-435`), and `ThermalFeedService.feed()` reuses it without re-registering (`:57-60`); `powerLink(true)` called on F0 health gap without `serial.isConnected()` (`MainActivity.java:109-113,1464-1473`).
**Change:** cancellable exponential-backoff reconnect (1→15 s) respecting `allowPrompt=false`; separate control queue for `closeConnection`/`openDevice` and per-frame delivery callback; ref-counted `SerialLink` handle with `shared()` re-registering receivers and clearing `sharedInstance` on last close; require `serial.isConnected() && !updating` in `powerLink` and clear `lastHealth` on disconnect.
**Conflicts resolved:** background permission prompt must not be forced; avoid reconnect tight loops on permission denial.
**Verification:** detach/re-attach, revoke/re-grant permission, fill 16-deep queue and assert detach handling executes, BootReceiver-started service hot-plug.

### IMP-13 [H] — Vehicle-state signal correctness and rate control
**Maps:** `AND-03`, `AND-04`, `AND-05`, Agent 4 `D-01`, `D-04`, `D-10`.
**Consolidated problem/evidence:** `fytHandbrake` never assigned (`DrivingStateBridge.java:30,74-103,148`) and `onFytCanModule` always passes `null` handbrake (`:95,97,101`); with fresh `F1 06` and `LINE_HANDBRAKE`, `core.c:182-189` fail-closed AND blocks parking video; `movingThresholdKmh=3` vs MCU `veh_speed_kmh>0` (`core.c:967-969`); `manualVehPending` boolean cannot correlate echoes (`MainActivity.java:803-810,1413-1422`); change frames unthrottled up to 1 Hz (`DrivingStateBridge.java:158-166`); `SOURCE_STALE_MS=5000` equals MCU lease (`:18`, `core.c:1856-1858`).
**Change:** source handbrake from a verified FYT code or `01 00 42/43` / `F2 digIn bit2` while preserving fail-closed when unknown; derive `FLAG_MOVING` from `speed>0` or make 3 km/h display-only; pause auto bridge during manual injection and match echo by `(flags,speed,illum)` + timeout; 500 ms change-debounce, ≤2000 ms cadence, per-source staleness strictly <5 s, `fytFlagsAt` updated only on non-null fields.
**Conflicts resolved:** safety-critical parking interlock — never fabricate `handbrake=true`; preserve MCU-side moving guard.
**Verification:** bench inject F1 06 handbrake set/clear with `LINE_HANDBRAKE`, 1–2 km/h interlock with `F5 02`/`EB 00 01`, 100 ms speed jitter + 4.9 s source silence unit test.

### IMP-14 [M] — Android F6 scheduling recovery, write-proof decoupling, request coalescing
**Maps:** `AND-07`, `AND-11`, `PERF-10`, Agent 4 `D-06`, `D-07`, `D-16`.
**Consolidated problem/evidence:** 3 timeouts on any F6 read ID set `due[id]=Long.MAX_VALUE` permanently and `F6 04` failure disables all F6 writes (`PowerSession.java:98-103,130`); `due` advanced before `port.send()` suppresses a failed poll for up to 6 s (`:183-189`); `canConfirm()`/`stationary()` rely solely on `F5 00` (`MainActivity.java:1492-1494`, `PowerScreen.java:602`) so `--without can` builds cannot confirm F6 writes (`core.c:1207-1208`); overlapping `livePoll`/`pollTelemetry`/`handleAdbRefresh`/`audio` follow-ups duplicate `F0`/`F2`/`F4 02`/`F4 05`/`F5 00` (`MainActivity.java:363-373,880-883,1225-1240`, `AudioControl.java:100-104,130`).
**Change:** replace `Long.MAX_VALUE` with bounded cooldown (30–60 s) + auto-retry on reconnect; set `due[id]` only on successful send; accept stationary proof from any fresh source (`F6 04` `acc`/`door` + `F1 06` `!moving && speed==0` + `F6 0C`, or `F5 00` when available) without weakening `core.c:967-969`; per-opcode minimum interval / single-flight scheduler (e.g. `F2`≥300 ms, `F4 02`≥1500 ms, `F5 00`≥500 ms), safety-critical writes bypass.
**Conflicts resolved:** F6 write decoupling must not weaken the moving interlock or `power_mgr.c:623` calibration guard; preserve isolated-bench declaration.
**Verification:** 3 consecutive `F6 05` timeouts then cooldown recovery, failing `Port` unit test, F6 write on `--without can` image, wire frame count with simultaneous manual+ADB refresh.

### IMP-15 [L] — Android restart detection and diagnostic naming
**Maps:** `AND-12`, `AND-14`, Agent 4 `D-14`, `D-15`, `D-17`, `D-18`.
**Consolidated problem/evidence:** `AudioControl.health()` compares `boots` (since power loss, `docs/protocol.md:49`) and `uptime > h.uptimeSeconds`, missing a power-cycled reboot that repeats `boots=1` with longer uptime (`AudioControl.java:44-50`); `EVENT_NAMES` omits `EVT_DEEP`/`EVT_WAKE_REFUSED` (`OpenFytProtocol.java:32-36`, `core.h:178-181`); `benchKeepAlive` lost on process death (`MainActivity.java:258,1113`); no automatic `F3`/`F6 07` wake reason fetch (`:616-620,1232`).
**Change:** detect any uptime decrease, `resetCause` change, or monotonic session token; add `DEEP`/`WAKE_REFUSED` names and details; persist or explicitly label `benchKeepAlive` as session-only and clear on `quietForUpdate()`; surface wake/shutdown reasons automatically on unexpected restart.
**Verification:** power-cycle after 120 s uptime and wait 200 s; fetch `F3` with events 20/21 and check labels; force-stop/relaunch keep-alive behavior.

### IMP-16 [L] — MCU telemetry/protocol consistency and dead-symbol cleanup
**Maps:** `PWR-05`, `PWR-07`, `SM-07`, `SM-08`, `SM-13`, Agent 2 `D-06`, `D-07`, `D-08`, `D-12`, `D-13`.
**Consolidated problem/evidence:** `F4 04` ID mismatch re-arms with `F4 04 02` instead of `F4 04 01` (`core.c:902-910`, `docs/protocol.md:258`); `audio_amp_state()` omits `outputs()` gates (`audio.c:34-53` vs `core.c:1999`); `F6 02 00 01` replies success for a no-op version write (`power_mgr.c:60-68,591-595`); `F6 0C asked` excludes `PWR_SUSPEND` (`:705`); docs `power-management.md:78,80` contradict `PWR_FLAG_RAP_CAN_ACC` (`T_ACC_KEPT=1000`, `:7,141`) and `PWR_FLAG_LOW_BATT_DEEP` absent in STOCK (`:33,170-172`); dead/duplicated enums (`core.h:28,74,183,211`, `core_internal.h:15`, `power_mgr.h:42`).
**Change:** `F4 04 01` on mismatched ID; factor `audio_amp_start_allowed()` shared by `outputs()`/`audio_amp_state()`; reject or report committed value for `F6 02 00 01`; fix `F6 0C` PWR_SUSPEND representation; derive `POLICY_*` from `Policy.flags` with static asserts, remove dead `QUIET_REVERSE`/`VEH_ACC`, add `Power`→`IPM_*` mapping table; correct power-management docs.
**Conflicts resolved:** no wire format layout change; telemetry-only semantics, verify Android `Power.java` and `BlackboxScreen.java` consumers.
**Verification:** `core_test.c:930,1023,596,2136`, two-ID `F4 04` test, strict `-Wall -Wextra -Wpedantic -Wconversion -Werror` build.

### IMP-17 [M] — MCU/USB runtime CPU and CAN bandwidth optimizations
**Maps:** `PERF-02`, `PERF-05`, `PERF-06`, Agent 1 §3 (resting filter skip).
**Consolidated problem/evidence:** measured 3,595,034 instr/s awake idle; `apply()` unconditionally calls 10 `pin()` + `gain_pins()` + 4 PWM writes every ms (`board.c:509-591,776`); CAN RX drain capped at 64 bytes/tick = 64 kB/s (`board.c:758`) vs `baud_ok()` up to 921,600 bps = 92 kB/s (`core.c:36`) → `bus_ovf`/`core_bus_reset()` (`board.c:749-754`); free-running 10-channel DMA ADC scan (`board.c:299-318`) consumed at 1 ms/5 ms; `input_changes` runs four `settle` filters even in `resting`.
**Change:** shadow-cache `Outputs` in `apply()` and invalidate on `speed_up()`/`slow_down()`; make CAN drain cap baud-aware (`min(256, baud/800)`) with bounded tick budget; evaluate ADC trigger/duty-cycling only after IMP-09; skip irrelevant `settle` filters in `resting` while keeping ACC/EXTI latches.
**Conflicts resolved:** `PERF-02` adds ~40–80 B against 512 B margin → must prototype and measure net size, defer if margin insufficient; `PERF-06` is high-risk (ADC `t_STAB`/steering/crank) and hardware-gated; do not remove `every_second()` host-liveness/trial frames (`agent5-perf.md:210`).
**Verification:** `rig.pins()` trace equality across scenarios, `arm-none-eabi-size` ≤48,128 B for full and example-settings builds, `machine.bus()` 100 kB/s injection with `bus_ovf==0`, `bus_test.py`, bench steering/crank scope.

### IMP-18 [L] — Documentation accuracy, flash-budget guard, Android UI/telemetry efficiency
**Maps:** `PERF-01`, `PERF-04`, `PERF-07`, `PERF-08`, `REL-09`, Agent 4 `D-14` (event naming naming half handled in IMP-15).
**Consolidated problem/evidence:** `docs/flash-budget.md:24` claims 46,060/46,420 B while current measured builds are 47,616/47,976 B vs 48,128 B budget (512/152 B margin, `build.py:23`); `docs/comparison.md:174` says "No clock frame is sent" though `announce()` sends `0D` (`core.c:485`, `core_test.c:2501-2508`); `docs/power-bench-validation.md` omits PA10 wake/`host_wake_hold`; Android `AdbTelemetry` JSON+hex+logcat per CAN tap frame and `CanBusScreen` full 40-line `TextView` rebuild (`AdbTelemetry.java:33-41,118-123,155-162,178-183,502-510`; `MainActivity.java:1519-1520`; `CanBusScreen.java:530-552`); `BlackboxScreen` rebuilds up to 24 rows on every `F4 05` (`BlackboxScreen.java:202-209,244-274`); `ThermalReader` opens all thermal zones every 5 s (`ThermalReader.java:11-42`); `PowerScreen.refresh()` calls `DateFormat.format()` every cycle (`PowerScreen.java:184`).
**Change:** refresh flash-budget/power-doc tables and add CI size check for full + example-settings builds; lazy JSON serialization, opt-in logcat tap/log, cached `decodeCanFrame`, ≤10 Hz `CanBusScreen.setText()`; track `lastRenderedBlackbox` identity; read thermal `type` before `temp` and cache zone list; cache formatted timestamp per `s.wall`.
**Conflicts resolved:** preserve `AdbTelemetry` public API and JSONL/snapshot/export content asserted by `CompanionTests.java:799-853`.
**Verification:** CI size check, `CompanionTests.java`, ADB `status`/`export`/`dump -- --json/--can` parity, UI smoke test.

### IMP-19 [G] — Optional STOP mode behind a new policy flag
**Maps:** `MCU-02`, `PWR-12` (decision half).
**Consolidated problem/evidence:** MCU never enters STOP (`board.c:370-395,839-845`); 1000 SysTick wakes/s with IWDG fed each tick; ~22 % active 8 MHz clock asleep is a model estimate with current unmeasured (`docs/power-management.md:156`); `STOP` deliberately disabled because IWDG continues running (~5 s) and needs bench-verified LPTIM wake + clock recovery (`docs/power-management.md:160`); LPTIM exists only in `machine.py:28,370-371,587-596`, never configured by `board.c`.
**Change:** **do not enable now.** After IMP-09 and IMP-08 succeed, implement STOP as an opt-in flag/profile only, with SLEEPDEEP, LPTIM/RTC/EXTI wake, measured PLL relock, first-UART-byte latency, 20 ms/500 ms ignition debounce revalidation, IWDG-in-STOP policy, and 100 sleep/wake cycles.
**Conflicts resolved:** aggressive sleep vs stock fidelity → STOCK remains 8 MHz HSI WFI; STOP is additive and opt-in.
**Verification:** bench current matrix, 100-cycle ACC/PA10/PA15/CAN wake stress, scope PLL relock and first UART byte.

### 2.1 Explicit contradiction resolutions
| Contradiction | Resolution |
|---|---|
| Aggressive sleep vs stock fidelity (`MCU-02/03/10`, `PERF-02/06`, `SM-10` vs `power_mgr.h:8`, `docs/power-management.md:19`) | STOCK (all-zero `PowerPolicy`) is a hard invariant: timing/pin behavior unchanged; all optimizations opt-in via policy/feature flags, and gated on `tests/compare.py` + `core_test` + bench. Telemetry-only fixes (`SM-08`, `SM-11`, `SM-13`) are allowed in STOCK if wire layout is unchanged. |
| STOP mode vs unverified silicon (`MCU-02` vs `PWR-12`, `docs/power-management.md:160`) | No STOP in this cycle. IMP-09 bench first; IMP-19 remains conditional with explicit IWDG-in-STOP, LPTIM wake latency, PLL recovery, EXTI edge capture gates. |
| F6 protocol changes vs compatibility (`SM-06`, `SM-10`, `PWR-07` vs stock hosts) | **No required token** on `01 AA 5F/61/62`; use phase-strict acceptance + internal session ID for diagnostics only. `F6 04/07/0C` refinements are additive/clarifying, coordinated with Android `Power.java`; no field repurposing without a protocol version bump. `F6 02 00 01` must report committed value or refuse. |
| Deep-wake PB15 pulse (`PWR-06`) vs stock trace | Do not change `PWR_WAKE` pin sequence speculatively; compare with original firmware waveform first. If stock confirms supply-only boot, document it. |
| PA14 SWCLK deferral (`MCU-10`) vs stock PA14 timing | Bench-gated (IMP-08) and lowest priority; drop if stock-equivalence or bench SWD/CAN TX shows regression. |
| Android F6 write-proof decoupling (`AND-07`) vs safety interlock | Keep `veh_moving()` and MCU hard gates (`core.c:967-969,1004,1201`, `power_mgr.c:623`) intact; only allow alternative *stationary proof* on F6-only builds where `F5` is absent. |
| Background FGS (`AND-01`) vs Android 14+ restrictions | Reuse existing `specialUse` FGS and persisted opt-in flags; surface start refusal in UI; never start silently from `BOOT_COMPLETED` when flag is off. |
| PendSV/SysTick pends removal (`MCU-07`) vs unknown resident bootloader | Source-level hazard with no evidence of bootloader reliance; remove only after bench handover/trial/update verification; if bootloader disassembly shows reliance, keep with justification. |
| `0x7F` cap / host-not-ready retry (`REL-05`, `REL-04`) vs STOCK | Cap and extra retry frames only in non-STOCK profiles behind opt-in flags; STOCK remains 1440 min grace and zero extra frames. |
| `T_SAVE_GAP` increase / `apply()` cache (`PERF-03`, `PERF-02`) vs persistence/flash margin | Survey cache (PERF-03a) is default-safe; gap increase requires product decision on power-loss window; `PERF-02` only if net binary fits 48,128 B (512 B margin). |

### 2.2 Complete source-ID → canonical IMP crosswalk (68 proposals)
| Source ID | IMP | Source ID | IMP | Source ID | IMP | Source ID | IMP |
|---|---|---|---|---|---|---|---|
| PWR-01 | IMP-04 | SM-01 | IMP-02 | MCU-01 | IMP-08 | AND-01 | IMP-11 |
| PWR-02 | IMP-05 | SM-02 | IMP-03 | MCU-02 | IMP-19 | AND-02 | IMP-11 |
| PWR-03 | IMP-04 | SM-03 | IMP-01 | MCU-03 | IMP-08 | AND-03 | IMP-13 |
| PWR-04 | IMP-01 | SM-04 | IMP-01 | MCU-04 | IMP-08 | AND-04 | IMP-13 |
| PWR-05 | IMP-16 | SM-05 | IMP-03 | MCU-05 | IMP-08 | AND-05 | IMP-13 |
| PWR-06 | IMP-06 | SM-06 | IMP-02 | MCU-06 | IMP-08 | AND-06 | IMP-12 |
| PWR-07 | IMP-16 | SM-07 | IMP-16 | MCU-07 | IMP-07 | AND-07 | IMP-14 |
| PWR-08 | IMP-06 | SM-08 | IMP-16 | MCU-08 | IMP-05 | AND-08 | IMP-11 |
| PWR-09 | IMP-04 | SM-09 | IMP-06 | MCU-09 | IMP-09 | AND-09 | IMP-12 |
| PWR-10 | IMP-10 | SM-10 | IMP-06 | MCU-10 | IMP-08 | AND-10 | IMP-11 |
| PWR-11 | IMP-04 | SM-11 | IMP-02 | PERF-01 | IMP-18 | AND-11 | IMP-14 |
| PWR-12 | IMP-09 + IMP-19 | SM-12 | IMP-10 | PERF-02 | IMP-17 | AND-12 | IMP-15 |
| REL-01 | IMP-06 | SM-13 | IMP-16 | PERF-03 | IMP-05 | AND-13 | IMP-12 |
| REL-02 | IMP-07 | REL-03 | IMP-04 | PERF-04 | IMP-18 | AND-14 | IMP-15 |
| REL-04 | IMP-03 | REL-05 | IMP-04 | PERF-05 | IMP-17 | REL-06 | IMP-02 |
| REL-07 | IMP-10 | REL-08 | IMP-09 | PERF-06 | IMP-17 | REL-09 | IMP-18 |
| PERF-07 | IMP-18 | PERF-08 | IMP-18 | PERF-09 | IMP-05 | PERF-10 | IMP-14 |

---

## 3. Engineering scorecard (12 mission dimensions)

Scores are evidence-weighted, not arbitrary: each cites confirmed strengths and concrete `file:line` deficits. Electric current and silicon timing are unmeasured across all dimensions, capping hardware-dependent scores.

| # | Dimension | Score | Concrete file:line evidence |
|---|---|---|---|
| 1 | Power management architecture | **6/10** | +: 11-state `power_mgr.c:459-494`, four profiles `:32-58`, calibrated F6 policy `:82-144`, all-zero STOCK invariant `power_mgr.h:8`/`docs/power-management.md:19`. −: `off_limit` split 7 writers (`power_mgr.c:379,500,524-525`; `core.c:782,1082,1177`); `low_sleep_adc=40` override (`power_mgr.c:89,131`) permits ~4 V sleep floor; `core_can_save` stale in sleep (`core.c:2237`, `board.c:808-816`); trend sign bug (`power_mgr.c:160`); no STOP (`board.c:370-395`). |
| 2 | State machine correctness | **6/10** | +: bounded transitions, `suspend_left` (`power_mgr.c:412-416`), wake-loop guard (`:337-359`), strong model tests (`core_test.c:2379-2439`, `scenarios/silent-host.txt`). −: `power_reply(0x61)` and `power_off()` bypass `enter()` (`:492,313`); `announce`/soft-off ungated (`core.c:596-622`); stale reboot (`:557`); 6 overlapping host-up flags (`core.h:239,253-254`); `IPM_*` many-to-one overlay (`power_mgr.c:529-541`). |
| 3 | MCU lifecycle management | **6/10** | +: IWDG ~5 s + 8-fault bootloader escalation (`board.c:638-645,635,780`), `.noinit` retained evidence (`:597-613`), trial handover (`:783-798`), `slow_down`/`speed_up` (`:370-404`), 4-page CRC store (`store.c:91-122`). −: IWDG readiness unchecked (`board.c:638-645`), PendSV/SysTick pends into unknown bootloader (`:246`), PA10 dark-sleep pull-up (`:290,529-549`), incomplete clock gating (`:390-394`), no vendor header (`board_l7870.h:6-26`). |
| 4 | Android/MCU coordination | **4/10** | +: F6/F1 catalog (`docs/protocol.md:92-97,317-333`), `F0` restart detection (`AudioControl.java:44-50`), opt-in thermal feed (`ThermalFeedService.java:16-20`). −: no shutdown/ACC broadcasts or `01 00 00` on connect (Agent 4 §1.3, §3); foreground-only F1 06 lease (`MainActivity.java:117,137-138,1128`; `core.c:1855-1858`); `VEH_HANDBRAKE` never set (`DrivingStateBridge.java:30,74-103`) → parking-video fail-closed (`core.c:182-189`); no `WakeLock` (`ThermalFeedService.java:25,52-53` → `core.c:742-759`); `3 km/h` vs `>0` mismatch (`DrivingStateBridge.java:23,142` vs `core.c:967-969`); F6 writes gated only by F5 (`PowerSession.java:58-63,130`). |
| 5 | Wake-up reliability | **6/10** | +: ignition priority + `parked_wake_allowed` + 10-wake PA10 hard cut (`power_mgr.c:337-373`), opt-in CAN EXTI (`:368`), model tests (`core_test.c:2051-2099`, `scenarios/wake.txt`). −: single PA3 failure latches PA10 off for whole sleep (`board.c:365,455`), non-atomic edge clear (`:465-467,476-477`), deep wake lacks PB15 low pulse (`power_mgr.c:480`), ACC return in ASK bypasses `woken()` leaving stale reason (`:447-449`), PA3/PA10 silicon-unvalidated (`docs/power-management.md:157`). |
| 6 | Sleep efficiency | **5/10** | +: 8 MHz HSI WFI + PLL/ADC/DMA/UART/TIM off (`board.c:370-395,839-845`), `resting` skips most work 1023/1024 ms (`core.c:2311-2322`), single-shot sleep ADC (`:425-442`), modeled 22 % active clock vs 39 % v0.5.0 (`docs/power-management.md:156`). −: 1000 SysTick/IWDG feeds/s (`board.c:72,777`), AFIO/AHB/APB/TIM6 clocks left on (`:390-394`), PA10 pull-up back-power risk (`:290`), flash save allowed asleep (`board.c:808-816`), PA3 arming 48 busy-waited conversions (`board.c:425-468`), all current matrix `[pending]` (`docs/power-bench-validation.md:52-62`). |
| 7 | Boot performance | **6/10** | +: deterministic 200+1000+800+85 ms sequence (`power_mgr.c:462-483`), 3 image CRC retries with IWDG feed (`board.c:655-659`), bootloader handover without reset keeping host rails (`:247`), trial/prompt/handover (`:783-798`). −: `core.now=brd.ticks` includes bootloader uptime (`board.c:680`), spurious boot `EVT_AMP(2)` (`power_mgr.c:269`, `core.c:1927-1934`), PB15/PC15 ~1 ms glitch (`board.c:283,290`), unchecked IWDG readiness & ICSR pends (`:246,639-643`), 10 s SWD/CAN TX discard (`:16,823-828`, `core.c:148-151`). |
| 8 | Resource utilization | **6/10** | +: 47,616 B full / 47,976 B preset build within 48,128 B budget (`build-m0/n32g031/openfyt.bin`, `build.py:23`); `.bss` 5,176 B, stack 2,984 B with 568 B emulator peak (`agent5-perf.md:103-109`); no heap, bounded rings (`board.c:46-49`), saturating counters. −: only 512 B / 152 B margin; 3.595M instr/s awake idle vs 1.251M asleep (`:131-137`); 61–107 word programs + 1 erase/4 saves (`store.c:91-122`); `TRIAL_TICK` every 15 s (`trial.c:100-104`); Android duplicate polling and per-frame UI/JSON churn (`agent5-perf.md:191-249`). |
| 9 | Timing and synchronization | **6/10** | +: 1 ms catch-up loop (`board.c:771-776`), unsigned `age()` + `hold_ages()` clamp (`core.c:2134-2153`), `cpsid i` around UART/DMA/TX (`:689-746,829-845`), `compiler_barrier()` before ring publish (`core.c:726,1058,1071`), ISR TX race ruled out (`agent6-reliability.md:140`). −: exact-equality one-shots (`power_mgr.c:441,480-482`, `core.c:243`), non-atomic wake-edge clear (`board.c:465-477`), IRQ8/IRQ10 priority 0 preempting `wave_handler` (`:674-677`), 100 ms/byte stalled-frame drain up to ~30 s (`core.c:2297-2302`), machine model does not preempt interrupts (`machine.py:5-7`). |
| 10 | Fault recovery | **7/10** | +: strong model coverage of brownout, battery disconnect, silent host, crashes, power-cuts during flash (`agent6-reliability.md:93-107`; `core_test.c`, `image_test.py`, `integrity_test.py`, `trial_test.py`); IWDG bounds hangs; 8-fault bootloader fallback (`board.c:635`); CRC/magic 4-page store (`store.c:91-122`); CAN framing/overflow/liveness (`core.c:1213-1242,1629-1729`). −: PA10 permanent disarm (`REL-D1`), unchecked IWDG startup (`REL-D2`), frozen non-zero ADC undetected (`REL-D3`), unbounded `!ready` (`REL-D4`), 24 h `0x7F` (`REL-D5`), permanent `PowerSession` timeout latch (`PowerSession.java:98-103`), no physical validation. |
| 11 | Hardware compatibility | **4/10** | +: stock-fidelity invariant and constant-condition feature exclusion (`parts.h:11-12`), opt-in flags for CAN wake/PA14 low-sleep/calibration (`core.h:68-71`), model derived from one original image. −: no datasheet/header/schematic (`board_l7870.h:6-26`, `board.c:1-3`, `machine.py:3-7`), magic register offsets and undocumented writes (`board.c:272,277,285`), inferred pin polarity and ADC divider (`docs/power-management.md:132`), unmeasured `t_STAB`/LSI/sleep current, PA10 pull-up risk (`:290`), permissive `low_sleep_adc` (`power_mgr.c:89,131`). |
| 12 | Observability and diagnostics | **6/10** | +: F0/F2/F3/F4/F5/F6 telemetry, 24-event black-box, F6 history/counters/calibration/timers (`power_mgr.c:570-740`), ADB telemetry, `EVT_WAKE_REFUSED`. −: reason/telemetry disagreements (`power_mgr.c:292,308-313,357,370-372,492,705`), `audio_amp_state` gate mismatch (`audio.c:34-53` vs `core.c:1999`), no PA3 fault counter (`board.c:455`), no host-not-ready fault (`core.c:472-518`), `EVENT_NAMES` missing 20/21 (`OpenFytProtocol.java:32-36`), no automatic `F3`/`F6 07` reason fetch (Agent 4 `D-18`), doc drift (`docs/comparison.md:174`, `docs/power-management.md:78,80`, `docs/flash-budget.md:24`). |

---

## 4. Grouping, dependencies, and phased roadmap

### 4.1 Must be implemented together (atomic change sets)
1. **Power ownership core:** `IMP-01 + IMP-02 + IMP-03 + IMP-04` — changing `off_limit`/`ready`/`enter()`/protection invariants touches the same `Core`/`PowerState` fields and `core_tick` ordering; splitting invites half-migrated state and stock regressions.
2. **Wake pipeline:** `IMP-06 + IMP-09's PA10/PA15 bench checks` — `wake_authorize()`, atomic edge take, PA3 failure recovery, and phase-strict `5F/61/62` share wake counters and `last_wake_reason`.
3. **Flash save safety:** `IMP-05` as one unit (`!brd.slow` + hysteresis + fresh sample + `Pages` cache + `flash_idle`/error bits), because relaxing any single gate reopens stale-voltage erase.
4. **Hardware register authority + electrical hygiene:** `IMP-08` must start with `MCU-05` canonical register header before `MCU-01/03/04/06/10`, otherwise register-bit edits remain unverifiable.
5. **Android lifecycle peer:** `IMP-11 + IMP-13 + IMP-12` — background F1 06/F1 02 service, handbrake/moving fix, and ref-counted `SerialLink` are mutually dependent; shipping F1 06 in background without handbrake fix can re-enable parking-video block in the field.
6. **Android F6 resilience:** `IMP-14 + IMP-15` — bounded cooldown, write-proof decoupling, coalescing, and restart/diagnostic naming share `PowerSession` and `MainActivity` frame dispatch.
7. **Documentation + size guard:** `IMP-18 (PERF-01)` before any code-size-increasing IMP (`IMP-08`, `IMP-17`, `IMP-02`) because only 512 B (152 B with example settings) remain.

### 4.2 Must stay separate (independent, isolatable)
- `IMP-07` (boot/IWDG/bootloader exception safety) — separable from runtime power ownership; rollback limited to startup/handover.
- `IMP-10` (framing recovery + `>=` fired guards) — independent of ownership refactor; can ship early as robustness hardening.
- `IMP-16` (telemetry/protocol consistency, dead-symbol cleanup) — wire-compatible, low-risk, reviewable independently.
- `IMP-17` sub-items (`PERF-02` apply cache, `PERF-05` CAN drain, `PERF-06` ADC duty-cycle) — must be separate commits with individual `rig.pins()`/bus/ADC verification; `PERF-06` strictly after IMP-09.
- `IMP-19` (STOP mode) — must remain a separate, opt-in, hardware-gated feature branch; never bundled with routine fixes.
- `IMP-09` (physical bench validation) — process track, not a code change; runs in parallel and gates other items.

### 4.3 Require physical hardware testing
**Hard gates before code changes:** `IMP-08` (PA10 pull-up/back-power, PA14 takeover, clock gating, backlight brightness, undocumented registers), `IMP-17/PERF-06` (ADC duty-cycle/`t_STAB`), `IMP-19` (STOP mode), `IMP-05/PERF-09` (`boot_flag` page blank behavior), `IMP-07` (IWDG LSI tolerance and bootloader exception behavior after REMAP).
**Hard gates for evidence conversion:** `IMP-09` / `REL-08` / `MCU-09` (all current/wake/calibration/IWDG/flash-latency numbers), `IMP-04/REL-03` (awake ADC freshness false-trigger threshold), `IMP-06/REL-01` (PA3/PA10 wake latency and false-wake rate), `IMP-13/AND-03` (FYT handbrake source and parking-video interlock), `IMP-11/AND-01` (Doze/FGS behavior on real FYT head unit).
**Can be fully validated on host/emulator/unit tests:** `IMP-02`, `IMP-03`, `IMP-10`, `IMP-16`, `IMP-18`, `IMP-14`, `IMP-15`, and the logical halves of `IMP-01`, `IMP-05`, `IMP-06`, `IMP-12`, `IMP-17/PERF-02,05`.

### 4.4 Phased roadmap (dependencies and exit gates)
| Phase | Contents | Depends on | Exit gate |
|---|---|---|---|
| **Phase 0 — Evidence & baseline (parallel, no behavioral change)** | `IMP-09` bench plan/execution start; `IMP-18 (PERF-01)` refresh flash-budget doc + CI size guard; `IMP-08/MCU-05` obtain vendor manual/header; run full C/scenario/Python/Android test suites as baseline; `IMP-15` diagnostics naming (safe, additive) | none | Accurate measured baseline (47,616/47,976 B vs 48,128 B), CI size guard green, canonical register source acquired, bench procedure scheduled |
| **Phase 1 — Correctness & safety (host/emulator-verifiable)** | `IMP-01 + IMP-02 + IMP-03 + IMP-04` (ownership, atomic entry, command gating, battery invariants); `IMP-10` (framing/tick robustness); `IMP-05a` (`!brd.slow` + fresh/hysteresis save gate); `IMP-16` (telemetry consistency) | Phase 0 size guard | `core_test`, all 19 scenarios, `tests/compare.py` STOCK equivalence unchanged; new regression tests for `7F`+door+`F6`, `PWR_SETTLE` timeout, `low_sleep_adc`, `trend`, stale-ADC sleep save |
| **Phase 2 — Wake & hardware evidence integration** | `IMP-06` (wake funnel, atomic edges, PA10 recovery, phase-strict `5F/61/62`); `IMP-07` (IWDG readiness, PendSV removal, boot glitch) gated by bench LSI/bootloader results; `IMP-08` dark-sleep PA10 PUPDR + NVIC priorities + clock gating gated by `MCU-05`+bench | Phase 1; `IMP-09` PA10/IWDG/bootloader measurements | PA3 failure injection wakes, 100 sleep/wake cycles, `startup_test.py` IWDG not-ready, bench dark-sleep current and PA9/PA10/PA14/PA15 scope |
| **Phase 3 — Android lifecycle peer** | `IMP-11 + IMP-12 + IMP-13 + IMP-14 + IMP-15 + IMP-18 (PERF-04/07/08)` | Phase 2 wire-invariant confirmation (no required token); bench/FYT handbrake code identification | >10 s background `vehValid`=1, Doze >2× `fan_failsafe_s` fanMode=1, handbrake parking video, SerialLink hot-plug with no Activity, `CompanionTests.java` parity |
| **Phase 4 — Resource optimization & conditional low-power** | `IMP-05b` (`Pages` survey cache, `flash_idle`/PGERR, optional `T_SAVE_GAP`); `IMP-17` (`PERF-02` apply cache, `PERF-05` baud-aware CAN drain, `PERF-06` ADC duty-cycle hardware-gated); `IMP-19` STOP mode opt-in after full bench | Phases 1–3 and `IMP-09` complete current matrix | ≤48,128 B full & preset builds, `rig.pins()` trace equality, 100 kB/s CAN injection `bus_ovf==0`, measured current improvement, 100 STOP sleep/wake cycles |

---

## 5. Evidence-quality assessment

### 5.1 Confirmed from current working-tree source (static, exact file:line)
All 11 `Power` states (`core.h:185-187`) and 11 `IPM_*` states (`power_mgr.h:13-25`); complete transition matrix (`power_mgr.c:258-502`); split ownership of `off_limit`/`ready`/`out.*`/`supply` (§1 P1); `PWR-01..PWR-11` defects (`power_mgr.c:89,131,160,492,313,295-296,357,370-372,705`; `core.c:2237,1082,1177`; `board.c:808-816`); `SM-01..SM-13` defects (`core.c:472-518,596-671,902-910,1927-1934,2238-2262`; `audio.c:34-53`; `board.c:73-89,465-477,828-836`); `MCU-01..MCU-10` defects (`board.c:52-57,246,283,290,297,390-394,520-549,557,638-645,674-677`; `board_l7870.h:6-26`); `AND-01..AND-14` defects (`DrivingStateBridge.java:23,30,74-103,142,158-166`; `ThermalFeedService.java:25,34-46,52-53,74-101,109`; `MainActivity.java:109-113,117,137-138,258,270,803-810,1082,1128,1413-1422,1464-1473`; `SerialLink.java:93-118,322-351,377,425-435`; `PowerSession.java:58-63,98-103,130,183-189`; `FytServiceClient.java:152-169`; `OpenFytProtocol.java:32-36`); `REL-D1..REL-D9` (`board.c:365,455,638-645,488-489`; `power_mgr.c:228-230`; `core.c:1226,1999,1177,485`; `core.c:2297-2302`; `docs/comparison.md:174`); `PERF-D1..PERF-D10` (`build.py:23`, `docs/flash-budget.md:24`, `board.c:299-318,509-591,758,175,235`, `store.c:20-36,91-122`, `trial.c:100-104`, `AdbTelemetry.java`, `CanBusScreen.java`, `BlackboxScreen.java`, `PowerSession.java:183-189`).

### 5.2 Emulator / host-test-confirmed behavior (behavioral model, not silicon)
- Executed read-only in this audit: `./build/n32g031-core-tests` → `core and storage: ok`, including 3 h parked 3-profile × 2-bus-rate runs (`5 wakes, host on 1.6%` / `30 wakes, host on 9.8%`); `./build/openfyt-scenario` on `reset.txt` (7/7), `silent-host.txt` (9/9), `power.txt` (22/22), `wake.txt` (8/8), `low-supply.txt` (5/5).
- Agent 6 additionally executed `board_audio_test.py`, `startup_test.py`, `bus_test.py`, `image_test.py`, `integrity_test.py`, `trial_test.py`, `CompanionTests.java`/`PowerTests.java` review; Agent 3 built current tree to `/tmp/openfyt-audit3` and ran `board_audio_test.py` + `startup_test.py` (pass).
- Agent 5 MEASURED in Unicorn/host artifacts: 47,616 B full / 47,976 B preset binary, 48,128 B budget, `.bss` 5,176 B, stack 2,984 B budget / 568 B idle peak; 3,595,034 instr/s awake idle, 3,638,350 / 3,811,814 with 20 / 100 CAN frames/s, 1,251,258 `PWR_SLEEP`, 1,225,310 `PWR_DEEP`; 61 programs + 0 erases on first 4 saves, 1 erase on 5th/6th; 107 programs for 412 B record; `TRIAL_TICK` every 15 s; 0/20/100 `0xE9` frames for 0/20/100 CAN frames/s.
- **Model limits:** `machine.py:1-8` explicitly states the model is behavioral, interrupts do not preempt each other, and no analog/electrical behavior is represented; PVD is modeled as a boolean (`machine.py:267-268`); `machine.py:265-266` always returns 0 for `IWDG+0xC`; LPTIM exists only in `machine.py` (`Agent 5`/`Agent 3`); `scenario.c:200-208` `reset` does not emulate `.noinit` retained streak, IWDG, or pin power-drop transients; `docs/audit/check.py:1-69` is an oracle for the synthetic `openfyt-sim`, not the MCU firmware (`Agent 6 §3.8`).

### 5.3 Unverified physical hardware assumptions (no silicon measurements exist)
- All electrical currents, sleep/standby current, wake latency, and Android battery impact: `docs/power-bench-validation.md:3,52-62` all `[pending]`; `docs/single-unit-runbook.md:3-5,34,185,194`; `board.c:1-3`.
- ADC divider ratios, `t_STAB`, PA1 `SLEEP_LOW=127`≈11.2 V, PA3<114 threshold, PA10 wake arming latency/false-wake rate, and PA3 EXTI/AF sharing: `power_mgr.c:11-13`, `board.c:425-468`, `docs/power-management.md:132,157`.
- IWDG LSI tolerance (~5.34 s is a model formula), PVU/RVU startup timing, PVD/BOR thresholds and option bytes, flash erase/program duration and endurance, 8 MHz HSI zero-wait-state flash timing: `board.c:182-220,392,638-645`, `docs/storage.md:42`, `startup_test.py:42`.
- All register bit meanings, pin wiring/polarity/loads, PA10 internal pull-up back-power current, PA14/CAN-box electrical interaction, and undocumented registers (`RCC(8)`, `RCC(0x2C)`, `GPIO(0x2C)`): `board_l7870.h:6-26`, `board.c:1-3,272,277,285,290,529-549`, `machine.py:3-7`.
- Resident bootloader behavior after `REMAP` with pended PendSV/SysTick, USB/SWD restore procedures, and worst-case stack during `import_stock()+agrees()`: `docs/single-unit-runbook.md:34,185`, `board.c:246`, `import.c:10,51-53`.
- Real vehicle CAN traffic rate, FYT `com.syu.ms` handbrake code, and target head-unit thermal zone list: only inferred in source (`agent5-perf.md:395-397`, `agent4-android.md:302,366`).

### 5.4 Claims explicitly ruled out (do not spend effort re-litigating)
- ISR vs main-loop `core_bus_tx` tail race: serialized by `brd.pa14_tx` / `cpsid i` (`board.c:118,828-836`; `agent6-reliability.md:140`, `agent2-state-machine.md:314`).
- `host_wakes` uint8 wrap: PA10 wake requires `PWR_SLEEP` (`power_mgr.c:364`), ACC return resets counter (`:514`).
- Stale `run_start_at` on ACC return: `power_on_acc` runs before `power_step` and sets `run_start_at` (`core.c:2200`, `power_mgr.c:511`).
- `rest()` not clearing `out.supply`: handled by `cut()`/`fall_asleep()`/`power_off()` (`power_mgr.c:277,313,321`).
- Stale historical findings `PWR-003`/`PWR-006`/`PWR-009` in `docs/audit/engineering-audit-2026-12-27.md`: fixed in current tree (`power_mgr.c:206-222`, `core.c:718-719`, `board.c:483-486,838`, `Agent 3`).
- No P0 defect found: no path bricks the bootloader or leaves the vehicle battery unprotectable in the modeled default configuration (`agent6-reliability.md:123`).
