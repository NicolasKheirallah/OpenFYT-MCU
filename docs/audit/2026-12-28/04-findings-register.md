# Deliverable 4 — Findings Register (2026-12-28)

Consolidated, deduplicated register of confirmed defects and potential risks on the **current working tree**, with exact source evidence and severity. Source-ID prefixes identify the originating specialist: `PWR-` Agent 1, `SM-` Agent 2, `MCU-` Agent 3, `AND-` Agent 4, `PERF-` Agent 5, `REL-` Agent 6. Full per-agent rows with complete fields are in `docs/audit/notes/agent{2,4,5,6}-*.md`. **No P0 code defect was found in the host/emulator model; P0 below denotes correctness/safety-critical issues and the bench-evidence gap.**

## P0 — Critical (correctness, safety, evidence gate)

| ID | Finding | Evidence (file:line) | IMP |
|---|---|---|---|
| F-01 | `low_sleep_adc` (validated 40..115) overrides `sleep_low` without invariant `sleep_low > low_off` → calibrated `low_shut_mv=12000` + `low_sleep_adc=40` gives ~4 V sleep floor | `power_mgr.c:89,105-109,129-131` | IMP-04 |
| F-02 | Flash save can execute while asleep with stale `in.supply` (ADC/DMA off) and no `!brd.slow` guard; `core_can_save()` uses instantaneous raw supply | `core.c:2237,2328-2333`; `board.c:379,478-486,808-816`; `docs/user-guide.md:284` | IMP-05 |
| F-03 | `off_limit` co-written by ≥7 call sites; unrelated `F1`/`F6` edits reset door-shortened RAP and `0x7F` deadlines | `power_mgr.c:379,500,524-525`; `core.c:782,1082,1177` | IMP-01 |
| F-04 | All electrical behaviour is unverified on physical silicon; no datasheet/header/schematic; current matrix entirely `[pending]` | `board.c:1-3`; `machine.py:3-7`; `docs/power-bench-validation.md:3,52-62`; `docs/single-unit-runbook.md:34,185,194` | IMP-09 |
| F-05 | Android `F1 06` 5 s lease exists only while Activity foreground → RAP door, moving interlock, night/reverse OR-ing and F6 write gating expire in background; no wakelock → Doze stalls `F1 02` → fan fail-safe ON at 60 s | `MainActivity.java:117,137-138,1128`; `core.c:1855-1858,742-759`; `ThermalFeedService.java:25,52-53` | IMP-11 |
| F-06 | `VEH_HANDBRAKE` never set by `DrivingStateBridge` → with fresh `F1 06` and `LINE_HANDBRAKE`, MCU fail-closed AND blocks parking video | `DrivingStateBridge.java:30,74-103,148`; `core.c:182-189`; `docs/protocol.md:95` | IMP-13 |

## P1 — High

| ID | Finding | Evidence (file:line) | IMP |
|---|---|---|---|
| F-07 | `power_reply(0x61)` bypasses `enter()`: confirm+settle share one 125 s window instead of 125 s each; `F6 0C` understates `susp_rem_ms` | `power_mgr.c:412-416,492` | IMP-02 |
| F-08 | `power_off()` bypasses `enter()`/`rest()`: stale `c->since` in `PWR_DEEP`; 11th PA10 cut leaves `sleep_end` stale and omits `EVT_DEEP`; `plan_sleep()` mislabels `sleep_end` when `!suspends` | `power_mgr.c:295-296,308-313,370-372` | IMP-02 |
| F-09 | `announce` (`01 00 00`) and `01 00 01` not gated on `PWR_RUN`; `ask_reboot()` (`01 AA 5D/70`) ungated → invalid state commands during startup/suspend | `core.c:472-518,519-521,557,596-671` | IMP-03 |
| F-10 | `pm->trend` signed cast wraps rises ≥128 to negative → `adapted_minutes` treats rising supply as falling | `power_mgr.c:158-162,286` | IMP-04 |
| F-11 | `0x7F` allows 1440 min ACC-off grace > 1800 s `rap_s` cap | `core.c:1177`; `power_mgr.c:100` | IMP-04 |
| F-12 | Awake ADC detects only 50 consecutive zeros; frozen non-zero ADC disables low-voltage protection and permits flash saves | `board.c:488-489`; `power_mgr.c:228-230`; `core.c:2237` | IMP-04 |
| F-13 | IWDG PVU/RVU/OVU readiness ignored at startup; `machine.py` stubs `IWDG+0xC=0` so normal tests cannot catch non-ready watchdog | `board.c:638-645`; `startup_test.py:42`; `machine.py:265-266` | IMP-07 |
| F-14 | `enter_bootloader()` pends PendSV+SysTick via ICSR then jumps with `cpsie i` to unknown resident bootloader; PendSV priority 0 | `board.c:246,251,674` | IMP-07 |
| F-15 | PA10 internal pull-up retained in dark sleep (`PIN_RELEASED` never clears PUPDR) while PA9/PA14/PA15 are protected → plausible SoC back-power path | `board.c:52-57,290,458,529-549` | IMP-08 |
| F-16 | `slow_down()` leaves AFIO/AHB/APB/TIM3/6/8 clocks enabled; 1,000 SysTick+IWDG feeds/s in sleep; no STOP mode | `board.c:370-395,777,839-845` | IMP-08 / IMP-19 |
| F-17 | One PA3 ADC failure sets `host_low_samples=255`, permanently disarming PA10 host wake for the sleep; no fault telemetry | `board.c:365,451-467`; `docs/power-management.md:157` | IMP-06 |
| F-18 | Non-atomic wake-edge read-then-zero between ISR and main loop; `core_bus_tx()` serialization relies on call-site `cpsid i` | `board.c:73-89,465-467,476-477,118,828-836`; `core.c:138-151` | IMP-06 |
| F-19 | Deep-sleep wake skips PB15 power-key low pulse (`PWR_WAKE` checks `out.supply==PIN_HIGH` at `age==wait`, but supply is restored only at `wait+100`); hardware requirement unverified | `power_mgr.c:313,332-335,478-482`; `specifications/head-unit.md:18,67-71` | IMP-06 |
| F-20 | `woken()` bypassed on ACC return from `PWR_ASK/CONFIRM/SETTLE` → `last_wake_reason` stale; `EVT_WAKE_REFUSED` records shutdown history while unit stays asleep | `power_mgr.c:308-311,357,445-450,714` | IMP-02 / IMP-06 |
| F-21 | Flash budget nearly exhausted: 47,616 B full / 47,976 B with example settings vs 48,128 B budget (512/152 B margin); `docs/flash-budget.md:24` stale by 1,556 B | `build.py:23`; `docs/flash-budget.md:24`; measured `build-m0/n32g031/openfyt.bin` | IMP-18 |
| F-22 | CAN RX drain capped at 64 bytes/tick = 64 kB/s vs `baud_ok()` up to 921,600 bps = 92 kB/s → 512 B DMA ring overflow at high baud | `board.c:749-754,758`; `core.c:36` | IMP-17 |
| F-23 | 61–107 word programs + 1 × 512 B erase per 4 saves; `survey()` scans 4 pages (~424 reads) per save; `TRIAL_TICK` 1 word/15 s; `flash_idle()` 4 M polls with one IWDG feed and unchecked PGERR | `store.c:20-36,91-122`; `board.c:182-220`; `trial.c:100-104`; `core.c:2326-2333` | IMP-05 |
| F-24 | Android `SerialLink.close()` leaves `sharedInstance` with receivers unregistered; `ThermalFeedService` reuses it without `setListener()`; `runOnWorker` clears whole writer queue; `powerLink(true)` not guarded by `serial.isConnected()` | `SerialLink.java:42-47,111-118,425-435`; `ThermalFeedService.java:57-60`; `MainActivity.java:109-113,1464-1473` | IMP-12 |
| F-25 | Three F6 timeouts set `due[id]=Long.MAX_VALUE` permanently; `F6 04` failure disables all F6 writes; `due` set before `send()` succeeds; F6 write proof depends solely on `F5 00` (breaks `--without can`) | `PowerSession.java:58-63,98-103,130,183-189`; `MainActivity.java:1492-1494`; `PowerScreen.java:602` | IMP-14 |

## P2 — Medium

| ID | Finding | Evidence (file:line) | IMP |
|---|---|---|---|
| F-26 | `F1 06` / CAN vehicle state mismatch: `movingThresholdKmh=3` vs MCU `veh_speed_kmh>0`; `manualVehPending` cannot correlate echoes; unthrottled change frames; `SOURCE_STALE_MS=5000` equals MCU lease | `DrivingStateBridge.java:18-19,23,142,152,158-166`; `MainActivity.java:803-810,1413-1422`; `core.c:967-969` | IMP-13 |
| F-27 | `FytServiceClient` has no rebind on `onServiceDisconnected`/`onNullBinding`, only one 5 s retry on `onBindingDied`; `ThermalFeedService.start()` returns true before `startForeground` completes; `quietForUpdate()` leaves `tempFeed` set | `FytServiceClient.java:152-169`; `ThermalFeedService.java:34-46,74-101`; `MainActivity.java:1082,267` | IMP-11 |
| F-28 | No timeout on `c->ready==false` while ACC on → chatty-but-never-ready host leaves amp off/audio muted indefinitely | `core.c:472-518,1226,1999`; `audio.c:12-14`; `power_mgr.c:421` | IMP-03 |
| F-29 | IRQ8 EXTI4_15 and IRQ10 DMA_CH3_4 left at priority 0, can preempt `wave_handler` (TIM6 priority 2); TIM3/8 UIE enabled without NVIC enable | `board.c:297,674-677` | IMP-08 |
| F-30 | Backlight PWM scale `(backlight*166112u)>>16` gives 98.75 % at 100 % despite "Exact for 0..100" | `board.c:493-496,557` | IMP-08 |
| F-31 | `enter_bootloader()` sets PendSV/SysTick pending (same as F-14) and `GPIO(B,0x14)`/`GPIO(C,0x14)` preload PB15/PC15 high ~1 ms before first `apply()` | `board.c:283,290,775-776` | IMP-07 |
| F-32 | No canonical vendor N32G031 register definitions/header; undocumented writes `RCC(8)=0x00BF0000`, `RCC(0x2C)=0x3805`, `GPIO(*,0x2C)=0`, `AFIO/REMAP`, ADC sequence registers | `board_l7870.h:6-26`; `board.c:272,277,278,285` | IMP-08 |
| F-33 | `T_FRAME=100 ms` drains 1 byte/timeout (~30 s for full stalled frame); exact-equality one-shots assume uninterrupted 1 ms tick | `core.c:2297-2302,243`; `power_mgr.c:441,480-482` | IMP-10 |
| F-34 | F6 reports EMA `adc_filt` while all trips use raw `in.supply`; `power_policy_valid` still checks legacy `low_hyst_adc` when mV limits active | `power_mgr.c:111,148-163,223-250,646-647`; `core.c:2237` | IMP-04 |
| F-35 | `AudioControl.health()` misses power-cycled reboot repeating `boots=1` with higher uptime; `EVENT_NAMES` omits `EVT_DEEP`/`EVT_WAKE_REFUSED`; `benchKeepAlive` lost on process death; no auto `F3`/`F6 07` fetch | `AudioControl.java:44-50`; `OpenFytProtocol.java:32-36`; `MainActivity.java:258,1113,616-620` | IMP-15 |
| F-36 | Android tap/FYT JSON serialization + `Log.i` per CAN frame + 40-line `TextView` rebuild; `BlackboxScreen` rebuilds up to 24 rows on every 2 Hz `F4 05`; `ThermalReader` opens all zones every 5 s; `DateFormat.format()` every `PowerScreen.refresh()` | `AdbTelemetry.java:33-41,118-123,155-162,178-183,502-510`; `MainActivity.java:1519-1520`; `CanBusScreen.java:530-552`; `BlackboxScreen.java:202-209,244-274`; `ThermalReader.java:11-42`; `PowerScreen.java:184` | IMP-18 |
| F-37 | `apply()` re-reads ~13 GPIO registers + writes 4 PWM registers every ms; free-running 10-ch DMA ADC consumed at 1/5 ms; `input_changes` runs 4 `settle` filters even when `resting` | `board.c:299-318,509-591,776`; `core.c:2263-2322`; emulator 3,595,034 instr/s awake vs 1,251,258 asleep | IMP-17 |

## P3 — Low / inconsistency / documentation

| ID | Finding | Evidence (file:line) | IMP |
|---|---|---|---|
| F-38 | `F4 04` ID mismatch re-arms with `F4 04 02` instead of documented `F4 04 01` | `core.c:902-910`; `docs/protocol.md:258` | IMP-16 |
| F-39 | `audio_amp_state()` omits `outputs()` gates | `audio.c:34-53` vs `core.c:1999` | IMP-16 |
| F-40 | `F6 02 00 01` replies success for a no-op version write (`relabel` resets `version=0` for STOCK) | `power_mgr.c:60-68,591-595` | IMP-16 |
| F-41 | `F6 0C asked` excludes `PWR_SUSPEND`; `wake_lock_rem_ms` can underflow at expiry | `power_mgr.c:545,705,714` | IMP-16 / IMP-02 |
| F-42 | Docs contradictions: `docs/power-management.md:80` says 30 s with `RAP_CAN_ACC` (code 1 s at `:7,141`); line 78 implies STOCK forces low-battery shutdown (requires `LOW_BATT_DEEP`, `:33,170-172`); `docs/comparison.md:174` says "No clock frame is sent" vs `core.c:485`; bench guide omits PA10 wake | `docs/power-management.md:78,80`; `docs/comparison.md:174`; `core.c:485`; `docs/power-bench-validation.md` | IMP-16 / IMP-18 |
| F-43 | Boot logs spurious `EVT_AMP(2)`; `core.now` includes bootloader ticks | `power_mgr.c:269`; `core.c:1927-1934`; `board.c:680` | IMP-02 |
| F-44 | PA14 SWCLK taken over at ~10.055 s even with no CAN TX; PA9 forced low in dark sleep but PA10 not | `board.c:520-523,529-549`; `core_internal.h:20` | IMP-08 |
| F-45 | Duplicate/dead symbols: `Policy.flags`/`POLICY_*`, `QUIET_REVERSE` unused, `VEH_ACC` reserved, `NONE=IDLE=0xFF`, `SLEEP_MODE_TIMED_DEEP` alias | `core.h:28,74,183,211`; `core_internal.h:15`; `power_mgr.h:42` | IMP-16 |
| F-46 | `parked_wake_allowed` lock semantics differ from docs ("quiet bus" vs "no new wake attempts") and can double up to 64× (~4.5 months) | `power_mgr.c:342-355`; `docs/power-management.md:64` | IMP-06 |
| F-47 | `0x7F` 4 s mute overlay and camera-power cutoff are new uncommitted behaviour requiring hardware validation | `core.c:1974-1995,2270-2296` | IMP-09 / IMP-13 |

## Explicitly ruled out (not defects)

- ISR/main TX tail race on `core_bus_tx()` — guarded by `brd.pa14_tx` and `cpsid i` (`board.c:118,828-836`).
- `host_wakes` uint8 wrap — deep sleep blocks PA10 and ACC-on resets count (`power_mgr.c:364,514`).
- Stale `run_start_at`, `rest()` supply handling — `power_on_acc` sets it before `power_step` (`power_mgr.c:511`).
- Historical PWR-003 / PWR-006 / PWR-009 from the 2026-12-27 audit — fixed in current tree (`power_mgr.c:206-222`, `core.c:718-719`, `board.c:838`).
