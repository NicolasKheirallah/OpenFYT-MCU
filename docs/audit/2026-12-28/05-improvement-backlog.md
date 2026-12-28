# Deliverable 5 — Prioritized Improvement Backlog (2026-12-28)

**Investigation and proposal phase only. Nothing here has been implemented.** Every proposal below requires explicit approval by ID or by approved implementation phase before work starts. All 68 source proposals from Agents 1–6 are deduplicated and conflict-resolved into 19 canonical `IMP-xx` items; full crosswalk in [agent7-architecture.md §2.2](../notes/agent7-architecture.md).

**Priority:** **P0** = correctness/safety-critical defect or unsafe power transition; **P1** = high value (major power/reliability/boot/wake-up gain); **P2** = medium value; **P3** = low value / hardening; **G** = hardware-gated conditional. Category values: State Machine, MCU, Android, CAN, Hardware, Timing, Persistence, Performance, Diagnostics, Process.

---

## IMP-01 — Single authoritative power/state controller
| Field | Detail |
|---|---|
| Priority / Category | **P0 (C)** / State Machine |
| Maps from | `PWR-04`, `SM-03`, `SM-04`, Agent 1 §2, Agent 2 §6 |
| Current implementation | `power_mgr.c` owns `power`/`since`/`wait`, supply/latch and `pm.*`; `core.c` owns debounced `acc`, command parsing and `outputs()` while `PWR_RUN`; `off_limit` is co-written in ≥7 places (`power_mgr.c:379,500,524-525`; `core.c:782,1082,1177-1178,2194`); `ready`, `alive`, `soft`, `resuming`, `out.*` co-written by both (`core.c:472-518,596-671,2194-2235`; `power_mgr.c:258-270,394-406`). |
| Problem | Unrelated `F1`/`F6` settings edits while ACC is off silently reset door-shortened RAP and `0x7F` one-shot deadlines, extending parked current draw; no single authority for lifecycle state. |
| Evidence | `power_mgr.c:518-526` (`power_on_door`) vs `core.c:782,1082,1177`; `core.h:239,253-254`; `power_mgr.c:417-443`. |
| Proposed improvement | Make `power_mgr` the sole owner of state, `off_limit`/`shut_at` + reason, supply eligibility and wake authorization via `power_*` mutators; `core.c` calls mutators instead of direct writes. Introduce `HostPhase` (`HOST_OFF/BOOTING/PARKED_PA10/READY/SUSPENDING`) with `c->ready` as read-only mirror. Split `off_limit` into `rap_limit` (policy) and `event_limit` (door/`7F`/low) with `effective_deadline=min(...)`. |
| Expected benefit | Eliminates deadline-clobbering class of defects, reduces parked battery drain, simplifies state reasoning. |
| Performance impact | Neutral CPU/RAM; possible small flash delta (512 B / 152 B margin). |
| Compatibility risk | Medium cross-module interface change; `PWR_PROF_STOCK` timing/pins must remain identical, PA10 `host_wake_hold` two-stage behaviour preserved (`core_test.c:2401-2426`). |
| Complexity / Risk | High / Medium |
| Dependencies | IMP-02, IMP-03, IMP-04 (implement together as atomic change set); IMP-18 size guard first. |
| Verification | `core_test` `suspend_frames`, `sound_and_lines`, `retained_sound`; new `7F`+door+`F6 02` test; `tests/compare.py` stock equivalence. |

## IMP-02 — Atomic state entry and coherent shutdown/wake telemetry
| Field | Detail |
|---|---|
| Priority / Category | **P0 (H)** / State Machine |
| Maps from | `SM-01`, `SM-06`, `SM-11`, `REL-06` |
| Current implementation | `power_reply(0x61)` assigns `c->power=PWR_SETTLE` directly (`power_mgr.c:492`); `power_off()` sets `PWR_DEEP` without `enter()`/`rest()` (`:313`); `plan_sleep()` leaves `sleep_end=SHUT_FAST_SLEEP_EXP` when `!suspends` (`:295-296`); `went_down()` adds shutdown history for `EVT_WAKE_REFUSED` (`:308-311,357`); boot logs `EVT_AMP(2)`. |
| Problem | Confirm+settle share one 125 s window instead of 125 s each; `c->since` stale in `PWR_DEEP`; 11th PA10 wake cut has stale `sleep_end` and no `EVT_DEEP`; F6/F3 history disagrees with actual shutdowns. |
| Evidence | `power_mgr.c:313,295-296,308-311,357,370-372,412-416,492,705`; `core.c:1927-1934`. |
| Proposed improvement | `power_enter(c,p,reason)` atomically sets `power`, `since`, reason; `record_shutdown()` only on real supply/host removal; `EVT_WAKE_REFUSED` distinct history kind; `sleep_end=SHUT_IMMEDIATE` when `!suspends`; `EVT_DEEP` on 11th PA10 cut; suppress boot `EVT_AMP(2)` when `!c->booted`; include `PWR_SUSPEND` in `F6 0C asked` (or add separate field). |
| Expected benefit | Deterministic transitions, truthful diagnostics, documented stock suspend timeout. |
| Performance impact | Negligible (a few instructions per transition). |
| Compatibility risk | Medium — F6 wire meaning tightened; coordinate with Android `Power.java`; no layout change. Stock timing changes only in the broken direction (confirm/settle each get 125 s). |
| Complexity / Risk | Medium / Low |
| Dependencies | IMP-01; Android `Power.java` parser check for IMP-15/16. |
| Verification | `core_test.c:2136,1802,2379`, `timers_and_history`, scenario `reset.txt`. |

## IMP-03 — Gate host commands on settled power session; bound `c->ready`
| Field | Detail |
|---|---|
| Priority / Category | **P0 (H)** / State Machine |
| Maps from | `SM-02`, `SM-05`, `REL-04` |
| Current implementation | `state_command` checks only `power_table_held`/`ready`, not `PWR_RUN`: `01 00 00` `announce()` sets `ready=true`, `amp_session`, `antenna`; `01 00 01` sets `soft_at`; `01 AA 5D/70` calls `ask_reboot()` ungated. `c->ready==false` has no timeout while ACC is on. |
| Problem | Host state commands can re-enable `ready`-gated settings during startup/RAP closing/suspend negotiation; stale reboot frame during startup triggers an extra 5 s cut; a chatty but never-ready Android host leaves amp off/audio silently muted indefinitely. |
| Evidence | `core.c:472-518,557,596-671,519-521,1226,1999`; `power_mgr.c:422-426`; `audio.c:12-14`. |
| Proposed improvement | Require `c->power==PWR_RUN` (or `audio_up(c)` during RAP) for `announce`/soft-off; re-clear `ready=false` in `ask_suspend`; gate `5D/70` on powered session or clear `reboot` in `run()`; add opt-in bounded host-not-ready prompt/retry (`core_prompt()`) with distinct event and **no extra frames in STOCK**. |
| Expected benefit | Prevents invalid transitions and unbounded muted state. |
| Performance impact | Negligible. |
| Compatibility risk | Low–medium; extra prompt frames must be opt-in to preserve `tests/compare.py`. |
| Complexity / Risk | Medium / Low |
| Dependencies | IMP-01, IMP-02. |
| Verification | Inject `01 00 00/01 00 01` in every phase and `01 AA 70` at t=100 ms; `tests/compare.py`. |

## IMP-04 — Battery-protection invariants and supply-signal integrity
| Field | Detail |
|---|---|
| Priority / Category | **P0 (C)** / MCU + Power |
| Maps from | `PWR-01`, `PWR-03`, `PWR-09`, `PWR-11`, `REL-03`, `REL-05` |
| Current implementation | `low_sleep_adc` (40..115) overrides `sleep_low` unconditionally; `0x7F` allows 1440 min ACC-off grace; `pm->trend=(int8_t)(change)` overflows for rises ≥128; calibrated policies still checked against legacy `low_hyst_adc`; F6 reports EMA `adc_filt` while trips use raw `in.supply`; awake ADC detects only 50 consecutive zeros. |
| Problem | A calibrated `low_shut_mv=12000` with `low_sleep_adc=40` yields a ~4 V sleep floor (battery damage risk); rising voltage ≥128 can be read as negative trend; frozen non-zero ADC disables low-voltage protection and permits flash saves; dashboard mV can look healthy during a raw trip. |
| Evidence | `power_mgr.c:89,105-109,111,118-131,148-163,223-250,286,646-647`; `core.c:1177,2237`. |
| Proposed improvement | Enforce `sleep_low > low_off` (calibration-aware reject/clamp); clamp `0x7F` under non-STOCK battery-protected profiles; normalize `trend` to `-1/0/+1`; skip legacy hysteresis check when mV limits active; add awake ADC freshness/DMA-completion counter feeding `adc_fault` and gating saves; document raw-vs-filtered decision semantics (keep raw trips in STOCK). |
| Expected benefit | Removes battery deep-discharge and sensor-fault blind spots; truthful telemetry. |
| Performance impact | One extra counter per tick/ADC cycle; negligible. |
| Compatibility risk | Low–medium; STOCK raw trip behaviour unchanged; frozen-ADC threshold needs silicon characterization (IMP-09). |
| Complexity / Risk | Medium / Low |
| Dependencies | IMP-01, IMP-09 (for false-trigger threshold). |
| Verification | `power_policy_valid`/`power_refresh` unit tests; frozen non-zero `m.analog[1]` injection; `0x7F 05 00` clamp; calibrated policy with `low_hyst_adc=40`. |

## IMP-05 — Flash-save electrical safety and persistence efficiency
| Field | Detail |
|---|---|
| Priority / Category | **P0 (C)** / Persistence + MCU |
| Maps from | `PWR-02`, `MCU-08`, `PERF-03`, `PERF-09` |
| Current implementation | `core_can_save()` checks instantaneous raw `in.supply>low_off`; `board.c:808-816` calls `store_save()` with **no `!brd.slow` guard**, using stale `in.supply` in sleep (ADC/DMA off); `flash_idle()` spins 4,000,000 polls with one IWDG feed; `PGERR` never checked/cleared; `survey()` scans 4 pages (~424 words) on every save; `boot_flag` erases 512 B to write 1 word. Measured 61–107 word programs + 1 erase/4 saves. |
| Problem | A dirty flag before sleep can trigger a 512 B erase/program at 8 MHz HSI with stale supply reading; slow flash BUSY approaches ~5 s IWDG; unnecessary read/write amplification and flash wear. |
| Evidence | `core.c:2237,2328-2333`; `board.c:182-220,379,392,478-486,808-816`; `store.c:20-36,91-122`; `docs/user-guide.md:284`; Agent 5 measured counts. |
| Proposed improvement | Require `!brd.slow`, `!c->low`, hysteresis-checked `adc_filt` and fresh sample before saves; flush dirty settings before sleep entry; feed IWDG periodically inside bounded `flash_idle`; clear/check all W1C error bits incl. `PGERR`; cache `Pages` survey within boot; optionally skip `boot_flag` erase when page is blank (bench-gated); `T_SAVE_GAP` increase only after product decision. |
| Expected benefit | Prevents write during undervoltage/sleep, avoids false watchdog resets, reduces flash CPU stalls and wear. |
| Performance impact | Slightly more checks per second; removes ~424 flash-word reads per save with survey cache. |
| Compatibility risk | Low–medium; power-cut persistence window unchanged unless `T_SAVE_GAP` is altered; bootloader flag behaviour needs bench check. |
| Complexity / Risk | Medium / Low |
| Dependencies | IMP-04 (freshness), IMP-09 (bench flash timing/blank-page behaviour). |
| Verification | Emulator injection of `out.save` during sleep/crank asserting no `store_save`; `core_test.c:181-270`; `preset_test.py`, `import_test.py`, `update_test.py`; power-cut injection at every flash op. |

## IMP-06 — Unified wake authorization, atomic ISR handoffs, recoverable PA10 arming
| Field | Detail |
|---|---|
| Priority / Category | **P1 (H)** / Wake + Timing |
| Maps from | `PWR-06`, `PWR-08`, `SM-09`, `SM-10`, `REL-01`, Agent 1 §4 |
| Current implementation | Wake decisions split across `woken()`, `suspending()` (ACC return calls `resume()` directly, leaving `last_wake_reason` stale), `parked_wake_allowed()`, `host_activity()`, `exti_handler()`; edge counters read-then-zero without `cpsid i`; one PA3 ADC failure sets `host_low_samples=255` permanently; `PWR_WAKE` drives `power_key=PIN_LOW` only if `out.supply==PIN_HIGH`; `5F/61/62` phase-only with no clock-gap/fault detection. |
| Problem | Lost wake edges in a narrow ISR/main window; single PA3 glitch permanently disables PA10 host wake; inconsistent wake reasons; deep-sleep wake power-key pulse absent (hardware requirement unverified); no clock-gap diagnostics. |
| Evidence | `power_mgr.c:337-393,445-450,479-483`; `board.c:73-89,365,445-468,465-467,476-477`; `core.c:138-151`; `core_test.c:2401-2426`. |
| Proposed improvement | Single `wake_authorize(c, source)` funnel setting `last_wake_reason` and applying `parked_wake_allowed` uniformly (ignition priority preserved); `brd_take_host_edges()`/`brd_take_bus_wake_edges()` under `cpsid i`; documented `core_bus_tx()` guard; cap PA3 consecutive failures (e.g. 3) with retry + `host_arm_fault` telemetry; phase-strict `5F/61/62` rejection and `EVT_CLOCK_GAP`/internal `host_session_id` for diagnostics only (**no required token on the wire**); compare deep-wake PB15 waveform with original firmware before changing `PWR_WAKE`. |
| Expected benefit | Higher wake reliability, recoverable PA10 arming, consistent telemetry. |
| Performance impact | Negligible; eliminates one permanent-disarm failure mode. |
| Compatibility risk | Medium — PA3/PA10 silicon timing unvalidated; no change to stock handshake tokens. |
| Complexity / Risk | Medium–High / Medium |
| Dependencies | IMP-02, IMP-09 (PA10/PA15 bench checks). |
| Verification | PA3 `adc_dead` injection in `image_test.py`; `core_test.c:2051-2099,2379-2439`; `scenarios/wake.txt`; `bus_test.py`; delayed/duplicate `5F/61/62` soak; `tests/compare.py` PB15 waveform. |

## IMP-07 — Boot, reset, watchdog-readiness, and bootloader exception safety
| Field | Detail |
|---|---|
| Priority / Category | **P1 (H)** / MCU + Reliability |
| Maps from | `REL-02`, `MCU-07`, MCU D-09 |
| Current implementation | IWDG `ready_bits()` return values ignored (`board.c:638-645`) and `machine.py:265-266` always returns 0 for `IWDG+0xC`; `enter_bootloader()` pends PendSV+SysTick via ICSR (`board.c:246,251`) then jumps with `cpsie i` to the unknown resident bootloader while PendSV priority is 0 (`board.c:674`); `GPIO(B,0x14)`/`GPIO(C,0x14)` preload PB15/PC15 high ~1 ms before first `apply()`. |
| Problem | Watchdog may not be ready yet boot proceeds; pended PendSV can preempt bootloader code using a different vector table; ~1 ms fan/power-key glitch at boot. |
| Evidence | `board.c:246,251,283,290,638-645,674,775-776`; `startup_test.py:42`; `machine.py:265-266`. |
| Proposed improvement | Require IWDG PVU/RVU within a bounded deadline with retained fault + bounded handover/retry; model IWDG status faithfully in `machine.py`; remove ICSR pends on handover (or justify from bootloader disassembly + bench); drive PB15/PC15 safe in `pins_setup`. |
| Expected benefit | Safer update/recovery path and startup output state. |
| Performance impact | Adds a bounded startup wait only if watchdog is slow. |
| Compatibility risk | Medium — LSI tolerance and bootloader reliance on pended SysTick are unverified. |
| Complexity / Risk | Medium / Medium |
| Dependencies | IMP-09 (LSI/bootloader bench characterization). |
| Verification | `startup_test.py` persistent-IWDG-not-ready case; `integrity_test.py:317-331`; `board_audio_test.py::handovers`; bench `EB 00 01`/trial expiry/recovery chord with logic analyzer. |

## IMP-08 — Canonical hardware register authority and dark-sleep/clock/NVIC hygiene
| Field | Detail |
|---|---|
| Priority / Category | **P1 (H)** / Hardware + MCU |
| Maps from | `MCU-01`, `03`, `04`, `05`, `06`, `10`, MCU D-01, D-04..D-07, D-10 |
| Current implementation | No vendor datasheet/header/schematic in repo; magic offsets (`board_l7870.h:6-26`) and undocumented writes `RCC(8)=0x00BF0000`, `RCC(0x2C)=0x3805`, `GPIO(*,0x2C)=0`; `pin()` never clears PUPDR so PA10 pull-up stays enabled in dark sleep while PA9/PA14/PA15 are protected; `slow_down()` leaves AFIO/AHB/APB/TIM6 clocks; IRQ8/IRQ10 priority 0 can preempt `wave_handler` (TIM6 priority 2); TIM3/8 UIE set without NVIC enable; backlight constant yields 98.75 % at 100 %; PA14 SWCLK taken over at ~10.055 s even with no CAN TX. |
| Problem | Unverifiable register semantics, plausible PA10 back-power current into an unpowered SoC, unnecessary sleep clocks, IR/buzzer jitter under CAN traffic, inaccurate brightness, loss of SWD earlier than needed. |
| Evidence | `board.c:272,277,285,290,297,390-394,458,493-496,509-591,674-677`; `board_l7870.h:6-26`; `core_internal.h:20`; `machine.py:3-7`. |
| Proposed improvement | Commit canonical vendor register/bit definitions (byte-identical binary refactor first); clear PA10 PUPDR in dark sleep and restore on exit; gate unused clocks in `slow_down()`/`speed_up()`; set IRQ8/IRQ10 priority 1–2, PendSV/SysTick 3, clear dead UIE; fix backlight constant to `level*320/100`; optionally defer PA14 takeover until `bus_head!=bus_tail` (bench-gated/droppable). |
| Expected benefit | Lower dark-sleep current, deterministic interrupt timing, maintainable register authority. |
| Performance impact | Few register writes on mode transitions; no steady-state cost. |
| Compatibility risk | Medium–High without vendor manual and bench current/scope; backlight change alters stock brightness ≤1.25 %. |
| Complexity / Risk | Medium / Medium–High |
| Dependencies | Canonical vendor header (`MCU-05`) and IMP-09 bench measurements first. |
| Verification | Byte-identical binary diff for header refactor; register diff; dark-sleep current matrix + PA9/PA10/PA14/PA15/PB4 scope; `board_audio_test.py`, `bus_test.py`. |

## IMP-09 — Physical bench validation of all electrical claims (process)
| Field | Detail |
|---|---|
| Priority / Category | **P0 (C, process)** / Hardware |
| Maps from | `MCU-09`, `REL-08`, `PWR-12` (evidence gate), dependencies of `PERF-05/06` |
| Current implementation | All electrical behaviour is derived from source constants, a behavioural emulator and one original firmware image; no physical L7870 measurement exists. |
| Problem | Sleep current, wake latency, ADC divider/`t_STAB`, IWDG LSI tolerance, PVD/BOR thresholds, flash erase timing, PA10 back-power and bootloader recovery are unverified; long-duration sleep profiles cannot be safely certified. |
| Evidence | `docs/power-bench-validation.md:3,52-62` (all `[pending]`); `docs/single-unit-runbook.md:34,185,194`; `board.c:1-3`; `machine.py:3-7`; `docs/power-management.md:132,157-160`. |
| Proposed improvement | Execute bench §§2–6 with current-limited supply, DMM, scope, 3.3 V UART tap and full SWD backup: PA1/PA3 divider calibration, `t_STAB`, crank dip, RUN/FAST_SLEEP/DEEP_SLEEP current matrix, 3-sample sleep battery protection, wake-loop lock, PA10/PA15 wake latency/false-wake rate, IWDG LSI tolerance, flash erase latency, USB/SWD trial rollback; extend bench guide with PA10 wake and `host_wake_hold` procedures. |
| Expected benefit | Converts the entire electrical evidence base from inference to measurement; prerequisite for IMP-19 and hardware-gated items. |
| Performance impact | None on firmware (measurement only). |
| Compatibility risk | None; bench safety requires current limit and full flash backup. |
| Complexity / Risk | Medium / Low |
| Dependencies | Bench hardware; gates IMP-07, IMP-08, IMP-17/PERF-06, IMP-19. |
| Verification | Completed `docs/power-bench-validation.md` tables + updated `docs/single-unit-runbook.md` baseline. |

## IMP-10 — Comms framing recovery and tick-jitter robustness
| Field | Detail |
|---|---|
| Priority / Category | **P2 (M)** / Timing + CAN |
| Maps from | `REL-07`, `PWR-10`, `SM-12`, Agent 2 D-14, REL-D8 |
| Current implementation | `T_FRAME=100 ms` drains one byte per timeout (`core.c:2297-2302`), up to ~30 s for a 305-byte stalled frame; `core_byte()` zeroes `rx_length` on overflow (`:1239`); exact-equality one-shots (`power_mgr.c:441,480-482`, `core.c:243`) assume uninterrupted 1 ms ticks. |
| Problem | Slow recovery from a stalled host frame; potential dropped one-shot actions if tick cadence changes. |
| Evidence | `core.c:2297-2302,1238-1242,243`; `power_mgr.c:441,480-482`. |
| Proposed improvement | On `T_FRAME` expiry, scan to next `88 55` header bounded by `rx_length` and preserve any newly completed valid frame; replace `==` with `>=` plus per-state fired markers/phase bits. |
| Expected benefit | Faster resync, tick-jitter tolerance. |
| Performance impact | Slightly higher cost only on malformed/stalled frames. |
| Compatibility risk | Low; identical on a 1 ms tick. |
| Complexity / Risk | Low / Low |
| Dependencies | None (can ship early). |
| Verification | `core_test.c:49-90,2279-2298`; delayed-tick injection; scenario suite. |

## IMP-11 — Android background vehicle/thermal lifecycle service and wakelock
| Field | Detail |
|---|---|
| Priority / Category | **P1 (H)** / Android |
| Maps from | `AND-01`, `02`, `08`, `10`, Agent 4 D-02, D-03, D-09, D-11, D-12 |
| Current implementation | `livePoll` is foreground-only (`MainActivity.java:117,1128`), so the MCU's 5 s `F1 06` lease (`core.c:1855-1858`) expires when the Companion is backgrounded; no `WakeLock` anywhere; `ThermalFeedService` uses `Handler.postDelayed` at 5 s; `FytServiceClient` has no rebind on `onServiceDisconnected`/`onNullBinding` and one 5 s retry on `onBindingDied`; `start()` reports success before `startForeground`; `quietForUpdate()` stops the feed without clearing `tempFeed`. |
| Problem | RAP door acceleration, moving interlock, night/reverse OR-ing and F6 write gating degrade in background; Doze stalls `F1 02` → fan fail-safe ON after `fan_failsafe_s` (default 60 s); vehicle signal source dies after Binder death. |
| Evidence | `MainActivity.java:117,137-138,1082,1128,267`; `ThermalFeedService.java:25,34-46,52-65,74-111`; `FytServiceClient.java:152-169`; `core.c:742-759,1855-1858`; `AndroidManifest.xml:52-59`. |
| Proposed improvement | Move `DrivingStateBridge.tick()` and `F1 06` keepalive into the existing `specialUse` foreground service alongside `F1 02`, holding `PARTIAL_WAKE_LOCK` only around each poll/transfer (released in `finally`); bounded exponential FYT Binder rebind guarded by generation; report actual `startForeground` outcome; align persisted `tempFeed` flags in `quietForUpdate()`. |
| Expected benefit | Continuous vehicle-state lease and thermal feed across background/Doze; reliable fan control. |
| Performance impact | ~50 B/s extra UART traffic; negligible CPU/battery with short wakelocks. |
| Compatibility risk | Medium — Android 14+ background FGS restrictions; only start on persisted opt-in flags and surface refusal. |
| Complexity / Risk | High / Medium |
| Dependencies | IMP-13 (handbrake fix must ship with background F1 06), IMP-12. |
| Verification | Background >10 s (`F5 00` `vehValid` bit 3 = 1, `F4 05 fanMode` = 1); Doze screen-off >2× `fan_failsafe_s`; `am force-stop com.syu.ms` restart; update→relaunch feed stays off. |

## IMP-12 — Android USB link resilience and truthful connection state
| Field | Detail |
|---|---|
| Priority / Category | **P2 (M)** / Android |
| Maps from | `AND-06`, `09`, `13`, Agent 4 D-05, D-08, D-13 |
| Current implementation | No periodic reconnect without `ThermalFeedService`; `connectFirstUsb()` retried without backoff; `runOnWorker` clears entire 16-deep writer queue on rejection; `send()` reports queue admission only; `close()` leaves `sharedInstance` with receivers unregistered while `ThermalFeedService.feed()` reuses it without `setListener()`; `powerLink(true)` on F0 health gap does not check `serial.isConnected()`. |
| Problem | USB detaches can leave the Companion permanently disconnected or falsely "connected", causing repeated F6 timeouts and missed hot-plug. |
| Evidence | `SerialLink.java:42-47,93-118,161-213,322-351,425-435`; `ThermalFeedService.java:57-60`; `MainActivity.java:109-113,1464-1473`. |
| Proposed improvement | Cancellable 1→15 s backoff reconnect respecting `allowPrompt=false`; separate control queue for `closeConnection`/`openDevice` plus per-frame delivery callback; ref-counted `SerialLink` handle with `shared()` re-registering receivers and clearing `sharedInstance` on last close; require `serial.isConnected() && !updating` in `powerLink`, clearing `lastHealth` on disconnect. |
| Expected benefit | Deterministic hot-plug and truthful link state. |
| Performance impact | Negligible. |
| Compatibility risk | Low–medium; avoid permission-denial tight loops. |
| Complexity / Risk | Medium / Low |
| Dependencies | IMP-11. |
| Verification | Detach/re-attach, revoke/re-grant permission, fill 16-deep queue and assert detach handling, BootReceiver-only service hot-plug. |

## IMP-13 — Vehicle-state signal correctness and rate control
| Field | Detail |
|---|---|
| Priority / Category | **P1 (H)** / Android + CAN |
| Maps from | `AND-03`, `04`, `05`, Agent 4 D-01, D-04, D-10 |
| Current implementation | `fytHandbrake` is never assigned and `onFytCanModule` always passes `null` handbrake; MCU `core.c:182-189` fail-closed AND with `LINE_HANDBRAKE` then blocks parking video; UI `movingThresholdKmh=3` disagrees with MCU `veh_speed_kmh>0`; `manualVehPending` boolean cannot correlate `F1 06` echoes; change frames unthrottled up to 1 Hz; `SOURCE_STALE_MS=5000` equals MCU lease. |
| Problem | Parking video blocked on vehicles with a valid handbrake; moving-interlock contradiction; manual bench injection overwritten by auto bridge; unnecessary `F1 06` churn. |
| Evidence | `DrivingStateBridge.java:18-19,23,30,74-103,142,148,152,158-166`; `MainActivity.java:803-810,1413-1422`; `core.c:182-189,791-797,967-969`; `power_mgr.c:623`. |
| Proposed improvement | Source handbrake from a verified FYT code or `01 00 42/43`/`F2 digIn bit2`, preserving fail-closed when unknown; derive `FLAG_MOVING` from `speed>0` or make 3 km/h display-only; pause auto bridge during manual injection and match echo by `(flags,speed,illum)` + timeout; 500 ms change-debounce, ≤2000 ms cadence, per-source staleness strictly <5 s, `fytFlagsAt` updated only on non-null fields. |
| Expected benefit | Restores parking video where handbrake is known, deterministic bench diagnostics, fewer frames. |
| Performance impact | Slight reduction in `F1 06` and `F5 00` frames. |
| Compatibility risk | Medium (safety-critical): never fabricate `handbrake=true`; preserve MCU moving guard. |
| Complexity / Risk | Medium / Medium |
| Dependencies | IMP-11; FYT handbrake code identification on real head unit (IMP-09/vehicle bench). |
| Verification | Bench F1 06 handbrake set/clear with `LINE_HANDBRAKE` → `01 00 24`; 1–2 km/h interlock with `F5 02`/`EB 00 01`; 100 ms jitter + 4.9 s silence unit test. |

## IMP-14 — Android F6 scheduling recovery, write-proof decoupling, request coalescing
| Field | Detail |
|---|---|
| Priority / Category | **P2 (M)** / Android |
| Maps from | `AND-07`, `11`, `PERF-10`, Agent 4 D-06, D-07, D-16 |
| Current implementation | Three timeouts on any F6 read ID set `due[id]=Long.MAX_VALUE` permanently; `F6 04` failure disables all F6 writes; `due` advanced before `port.send()` succeeds; `canConfirm()`/`stationary()` rely solely on `F5 00`, so `--without can` builds cannot confirm F6 writes; overlapping `livePoll`/`pollTelemetry`/`handleAdbRefresh`/audio follow-ups duplicate `F0`/`F2`/`F4 02`/`F4 05`/`F5 00`. |
| Problem | Permanent loss of telemetry after transient USB errors; F6 unusable on CAN-less builds; duplicate UI-thread work. |
| Evidence | `PowerSession.java:58-63,98-103,130,154-189`; `MainActivity.java:363-373,880-883,1225-1240,1492-1494`; `PowerScreen.java:602`; `AudioControl.java:100-104,130`. |
| Proposed improvement | Bounded 30–60 s cooldown + auto-retry on reconnect; set `due[id]` only on successful send; accept stationary proof from fresh `F6 04` (`acc`/`door`) + `F1 06` (`!moving && speed==0`) + `F6 0C` when `F5` is absent; per-opcode minimum interval / single-flight scheduler with safety writes bypassing. |
| Expected benefit | Recoverable diagnostics, F6 support on all builds, reduced duplicate traffic. |
| Performance impact | Fewer redundant USB frames and allocations. |
| Compatibility risk | Medium — never weaken `veh_moving()` / `core.c:967-969` or calibration interlock (`power_mgr.c:623`). |
| Complexity / Risk | Medium / Low |
| Dependencies | IMP-11, IMP-15. |
| Verification | 3 `F6 05` timeouts then cooldown recovery; failing `Port` unit test; F6 write on `--without can` image; frame count with simultaneous manual+ADB refresh. |

## IMP-15 — Android restart detection and diagnostic naming
| Field | Detail |
|---|---|
| Priority / Category | **P3 (L)** / Diagnostics |
| Maps from | `AND-12`, `14`, Agent 4 D-14, D-15, D-17, D-18 |
| Current implementation | `AudioControl.health()` compares `boots` (since power loss) and `uptime > h.uptimeSeconds`; `EVENT_NAMES` omits `EVT_DEEP` (20) and `EVT_WAKE_REFUSED` (21); `benchKeepAlive` only in `savedInstanceState`; no automatic `F3`/`F6 07` reason fetch. |
| Problem | Power-cycled reboot repeating `boots=1` with higher uptime is missed; black-box events shown as `EVT_20`/`EVT_21`; keep-alive lost on process death; wake/shutdown reasons invisible unless manually fetched. |
| Evidence | `AudioControl.java:44-50`; `OpenFytProtocol.java:32-36`; `MainActivity.java:258,395-403,616-620,1113,1184,1232`; `core.h:178-181`. |
| Proposed improvement | Detect uptime decrease, `resetCause` change, or monotonic session token; add `DEEP`/`WAKE_REFUSED` names and details; persist or explicitly label `benchKeepAlive` as session-only and clear on `quietForUpdate()`; surface wake/shutdown reasons automatically after unexpected restart. |
| Expected benefit | Reliable restart handling and readable diagnostics. |
| Performance impact | Negligible. |
| Compatibility risk | Low (additive). |
| Complexity / Risk | Low / Low |
| Dependencies | None. |
| Verification | Power-cycle after 120 s uptime then wait 200 s; `F3` events 20/21 labels; force-stop/relaunch keep-alive behavior. |

## IMP-16 — MCU telemetry/protocol consistency and dead-symbol cleanup
| Field | Detail |
|---|---|
| Priority / Category | **P3 (L)** / Diagnostics |
| Maps from | `PWR-05`, `PWR-07`, `SM-07`, `08`, `13`, Agent 2 D-06, D-07, D-08, D-12, D-13 |
| Current implementation | `F4 04` mismatch re-arms with `F4 04 02` instead of documented `F4 04 01`; `audio_amp_state()` omits `outputs()` gates; `F6 02 00 01` replies success for a no-op version write; `F6 0C asked` excludes `PWR_SUSPEND`; docs `power-management.md:78,80` contradict `PWR_FLAG_RAP_CAN_ACC` (1 s, not 30 s) and imply STOCK forces low-battery shutdown; dead/duplicated enums (`QUIET_REVERSE`, `VEH_ACC`, `Policy.flags`/`POLICY_*`). |
| Problem | False protocol confirmations, diagnostics mismatch, misleading bench/in-vehicle expectations, maintenance debt. |
| Evidence | `core.c:902-910`; `audio.c:34-53` vs `core.c:1999`; `power_mgr.c:60-68,591-595,705,7,33,141,170-172`; `docs/protocol.md:258`; `docs/power-management.md:78,80`; `core.h:28,74,183,211`. |
| Proposed improvement | `F4 04 01` on mismatched ID; shared `audio_amp_start_allowed()`; reject or report committed value for `F6 02 00 01`; fix `F6 0C` `PWR_SUSPEND` representation; derive `POLICY_*` from `Policy.flags` with static asserts; remove dead enums; correct power-management docs. |
| Expected benefit | Truthful wire protocol and documentation. |
| Performance impact | Neutral. |
| Compatibility risk | Low — no wire layout change; verify Android `Power.java` and `BlackboxScreen.java` consumers. |
| Complexity / Risk | Low / Low |
| Dependencies | None. |
| Verification | `core_test.c:930,1023,596,2136`; two-ID `F4 04` test; strict `-Wall -Wextra -Wpedantic -Wconversion -Werror` build. |

## IMP-17 — MCU/USB runtime CPU and CAN bandwidth optimizations
| Field | Detail |
|---|---|
| Priority / Category | **P2 (M)** / Performance + CAN |
| Maps from | `PERF-02`, `05`, `06`, Agent 1 §3 |
| Current implementation | Measured emulator awake idle 3,595,034 instr/s vs 1,251,258 asleep; `apply()` calls 10 `pin()` + `gain_pins()` + 4 PWM writes every ms; CAN RX drain capped at 64 bytes/tick = 64 kB/s while `baud_ok()` allows up to 921,600 bps = 92 kB/s; free-running 10-channel DMA ADC; `input_changes` runs 4 `settle` filters even in `resting`. |
| Problem | Unnecessary per-ms register traffic; 512 B RX ring can overflow at supported high CAN baud rates; continuous ADC scan despite 1/5 ms consumption. |
| Evidence | `board.c:299-318,509-591,758,749-754,776`; `core.c:2263-2322`; `core_internal.h:35`; `core.c:36`; Agent 5 emulator measurements. |
| Proposed improvement | Shadow-cache `Outputs` in `apply()` and invalidate on `speed_up()`/`slow_down()`; baud-aware CAN drain cap `min(256, baud/800)` with bounded tick budget; hardware-gated ADC duty-cycling; skip irrelevant `settle` filters in `resting` while keeping ACC/EXTI latches. Do **not** remove `every_second()` host-liveness/trial frames. |
| Expected benefit | Lower CPU and CAN frame loss at high baud; potential awake-current reduction. |
| Performance impact | `PERF-02` adds ~40–80 B flash against 512 B margin; CAN drain improves throughput; ADC duty-cycle reduces conversion energy. |
| Compatibility risk | Medium–High: `PERF-06` requires ADC `t_STAB`/steering/crank bench validation; `PERF-02` must fit 48,128 B for both full and example-settings builds. |
| Complexity / Risk | Medium / Medium |
| Dependencies | IMP-09 for `PERF-06`; net size check for `PERF-02`; separate commits per sub-item. |
| Verification | `rig.pins()` trace equality; `arm-none-eabi-size` ≤48,128 B; 100 kB/s CAN injection with `bus_ovf==0`; `bus_test.py`; bench steering/crank scope. |

## IMP-18 — Documentation accuracy, flash-budget guard, Android UI/telemetry efficiency
| Field | Detail |
|---|---|
| Priority / Category | **P3 (L)** / Diagnostics + Performance |
| Maps from | `PERF-01`, `04`, `07`, `08`, `REL-09`, Agent 4 D-14 |
| Current implementation | `docs/flash-budget.md:24` claims 46,060/46,420 B while current builds measure 47,616/47,976 B (512/152 B margin); `docs/comparison.md:174` says "No clock frame is sent" though `announce()` sends `0D`; bench guide omits PA10 wake; Android `AdbTelemetry` builds JSON+hex+logcat per CAN tap frame and `CanBusScreen` rebuilds a 40-line `TextView`; `BlackboxScreen` rebuilds up to 24 rows on every 2 Hz `F4 05`; `ThermalReader` opens all thermal zones every 5 s; `PowerScreen.refresh()` calls `DateFormat.format()` every cycle. |
| Problem | Stale size documentation hides a near-exhausted flash budget; UI/JSON churn on every CAN tap frame wastes CPU/battery. |
| Evidence | `build.py:23`; `docs/flash-budget.md:24`; `docs/comparison.md:174`; `core.c:485`; `AdbTelemetry.java:33-41,118-123,155-162,178-183,502-510`; `MainActivity.java:1519-1520`; `CanBusScreen.java:530-552`; `BlackboxScreen.java:202-209,244-274`; `ThermalReader.java:11-42`; `PowerScreen.java:184`. |
| Proposed improvement | Refresh flash-budget/power docs and add CI size guard for full + example-settings builds; lazy JSON serialization, opt-in logcat tap logging, cached `decodeCanFrame`, ≤10 Hz `CanBusScreen.setText()`; track `lastRenderedBlackbox`; read thermal `type` before `temp` and cache zone list; cache formatted timestamp per `s.wall`. |
| Expected benefit | Prevents silent over-budget builds, lower Android CPU/UI churn. |
| Performance impact | Reduces per-frame allocations and log spam. |
| Compatibility risk | Low; preserve `AdbTelemetry` public API and JSONL/export parity asserted by `CompanionTests.java:799-853`. |
| Complexity / Risk | Low / Low |
| Dependencies | None; `PERF-01` size guard should precede any size-growing IMP. |
| Verification | CI size check; `CompanionTests.java`; ADB `status`/`export`/`dump -- --json/--can` parity; UI smoke test. |

## IMP-19 — Optional STOP mode behind a new policy flag (hardware-gated)
| Field | Detail |
|---|---|
| Priority / Category | **G (conditional)** / Hardware + MCU |
| Maps from | `MCU-02`, `PWR-12` (decision half) |
| Current implementation | MCU never enters STOP (`board.c:370-395,839-845`); 1,000 SysTick wakes/s with IWDG fed every tick; ~22 % active 8 MHz clock asleep is a model estimate with current unmeasured; STOP deliberately disabled because IWDG continues running (~5 s) and LPTIM/RTC wake is unimplemented (`machine.py` models LPTIM but `board.c` never configures it). |
| Problem | Potential significant parking-current reduction remains unrealized; enabling it speculatively risks missed ignition edges, IWDG resets and clock-recovery failures on unverified silicon. |
| Evidence | `board.c:370-395,636-645,839-845`; `machine.py:28,370-371,587-596`; `docs/power-management.md:156-160`; `docs/power-bench-validation.md:3,52-62`. |
| Proposed improvement | **Do not implement now.** After IMP-09 and IMP-08 succeed, implement STOP as an opt-in policy flag/profile only, with `SLEEPDEEP`, LPTIM/RTC/EXTI wake, measured PLL relock, first-UART-byte latency, 20 ms/500 ms ignition debounce revalidation, IWDG-in-STOP policy and 100 sleep/wake cycles. |
| Expected benefit | Potentially large multi-day parking current reduction (unquantified until measured). |
| Performance impact | Higher wake latency; 1 ms control-loop granularity lost unless LPTIM/EXTI handles ignition. |
| Compatibility risk | High — silicon-dependent; must remain additive/opt-in with `PWR_PROF_STOCK` unchanged. |
| Complexity / Risk | Very High / High |
| Dependencies | IMP-09, IMP-08, and canonical vendor register header. |
| Verification | Bench current matrix; 100-cycle ACC/PA10/PA15/CAN wake stress; scope PLL relock and first UART byte. |

---

## Summary by priority

| Priority | IDs | Count |
|---|---|---:|
| **P0** (correctness/safety/bench gate) | IMP-01, IMP-02, IMP-03, IMP-04, IMP-05, IMP-09 | 6 |
| **P1** (high value) | IMP-06, IMP-07, IMP-08, IMP-11, IMP-13 | 5 |
| **P2** (medium) | IMP-10, IMP-12, IMP-14, IMP-17 | 4 |
| **P3** (low/hardening) | IMP-15, IMP-16, IMP-18 | 3 |
| **G** (hardware-gated conditional) | IMP-19 | 1 |

**Explicitly ruled out as defects** (no work needed): ISR/main TX tail race (`board.c:118,828-836`), `host_wakes` uint8 wrap, stale `run_start_at`, `rest()` supply handling, and historical PWR-003/006/009 (fixed in current tree). See [agent6-reliability.md](../notes/agent6-reliability.md) and [agent7-architecture.md §5.4](../notes/agent7-architecture.md).
