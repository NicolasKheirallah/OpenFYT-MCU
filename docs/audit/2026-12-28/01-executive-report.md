# Deliverable 1 — Executive Engineering Report (2026-12-28)

**Scope:** Exhaustive read-only audit of power management, system states, lifecycle, wake/sleep behaviour, resource utilization, Android↔MCU coordination, reliability and architecture in `<repo>`. Seven parallel specialist investigations plus consolidation; no production source, configuration, firmware or behaviour was modified. The audit covers the **current working tree**, which contains substantial uncommitted power/PA10-wake/ADB-telemetry rework beyond HEAD `789d31b`; `docs/audit/engineering-audit-2026-12-27.md` describes an older revision and was used only as historical context.

## 1. Executive summary

The firmware is a mature, surprisingly disciplined N32G031 replacement controller. It implements a deterministic 11-state wire power machine (`PWR_OFF..PWR_WAKE`, `core.h:185-187`, `power_mgr.c:459-494`) with an 11-state diagnostic `IPM_*` overlay (`power_mgr.h:13-25`, `power_mgr.c:529-541`), four adaptive profiles, 36-byte versioned `PowerPolicy` with calibrated mV limits, configurable RAP/driver-door acceleration, bounded Android suspend negotiation, crank ride-through, low-duty sleep ADC sampling, wake-loop protection, ~5 s IWDG with 8-fault bootloader escalation, and a 4-page CRC-32 settings journal. A 100% stock-identical `PWR_PROF_STOCK` (all-zero policy) is preserved as a hard compatibility invariant (`power_mgr.h:8`, `docs/power-management.md:19`). Host C tests (8/8 binaries), five scenario suites, and emulator comparisons pass on the current tree.

**The central weakness is not a missing feature — it is fragmented authority and an unverified electrical evidence base.** Power and lifecycle state is co-owned by `core.c`, `power_mgr.c`, `board.c` and the Android companion: `off_limit` has seven writers, six overlapping host-readiness flags exist, and two state transitions bypass the common `enter()` helper. The Android companion's 5 s `F1 06` vehicle-state lease and 5 s `F1 02` thermal feed exist only in the foreground with no wakelock, so backgrounding/Doze defeats RAP door acceleration, moving interlocks and fan failover. PA10 host-serial wake (uncommitted new code) can be permanently disarmed by one failed ADC conversion. Flash saves can run while asleep from a stale supply reading. The PA10 pin retains its internal pull-up in dark sleep. The image is 47,616 B (47,976 B with example settings) against a 48,128 B release budget — only 512 B / 152 B of headroom.

**Crucially, no electrical measurement has ever been made on physical L7870 silicon** (`board.c:1-3`, `machine.py:3-7`, `docs/power-bench-validation.md:3,52-62`, `docs/single-unit-runbook.md:34,185,194`). There is no vendor datasheet, device header or schematic in the repository. Every sleep-current, wake-latency, ADC-divider, `t_STAB`, IWDG-LSI, PVD/BOR and flash-timing number is a source constant or behavioural model estimate. Therefore **no reduction in current or boot/wake time may be claimed**, and aggressive power modes (notably STOP) must not be enabled until bench validation.

Sixty-eight specialist proposals were deduplicated into **19 canonical `IMP-xx` items** (6 P0, 5 P1, 4 P2, 3 P3, 1 hardware-gated), organized into a five-phase roadmap in [Deliverable 8](08-implementation-roadmap.md). No P0 *code defect* was found in the host/emulator model; P0 denotes correctness/safety-critical issues and the bench-evidence prerequisite.

## 2. Key quantitative baseline (measured vs modelled)

| Item | Value | Status |
|---|---|---|
| Firmware image (default / example settings) | 47,616 / 47,976 B vs 48,128 B budget | **Measured** on current tree |
| RAM `.bss` / `.noinit` / stack / emulator peak | 5,176 / 28 / 2,984 B (≥1,536 B asserted) / 568 B | **Measured** |
| Boot to `PWR_RUN` (cold) | 200 + 1000 + 800 = 2,000 ms (+85 ms to key release) | Model constant |
| Wake from `PWR_SLEEP` / `PWR_DEEP` | 550 / 400 ms + 20 ms ACC debounce | Model constant |
| Emulator instruction rates | 3,595,034 instr/s awake idle; 1,251,258 `PWR_SLEEP`; 1,225,310 `PWR_DEEP` | **Measured in Unicorn** (not silicon) |
| Flash writes | 61–107 word programs + 1 × 512 B erase per 4 saves; ≤360 saves/h | **Measured/counted** |
| Android↔MCU traffic | ~35 B/s idle to ~250–350 B/s with autoPoll + Power tab | Derived from intervals |
| Sleep / standby current, wake latency, ADC `t_STAB`, IWDG LSI | **not measured** | `[pending]` everywhere |

Full details: [Deliverable 7](07-baseline-performance.md).

## 3. Major architectural problems (systemic root causes)

Eleven recurring patterns account for most findings. Each lists every occurrence, common root cause, affected modules, consequence, systemic solution and regression risk (full evidence in [agent7-architecture.md §1](../notes/agent7-architecture.md)).

1. **P1 — Duplicated power/state ownership.** `off_limit` written ≥7 times (`power_mgr.c:379,500,524-525`; `core.c:782,1082,1177-1178,2194`); `ready`/`alive`/`soft`/`resuming`/`out.*` co-written; supply eligibility re-implemented in `power_mgr.c:223-249`, `core.c:2237`, `board.c:808-816`; Android vehicle state duplicated between `MainActivity` and `DrivingStateBridge`. *Root cause:* no single authoritative controller API. *Solution:* `power_mgr` sole owner + `HostPhase` object; Android single background owner. *Regression risk:* STOCK equivalence, PA10 `host_wake_hold`, 512 B flash margin. → **IMP-01**
2. **P2 — Polling-centric 1 ms loop over event latches + exact-equality one-shots.** 1 kHz SysTick/WFI, `apply()` 1 kHz, continuous 10-ch ADC DMA, `age==T_OFF_NOTICE`/`age==wait`, non-atomic wake-edge clear. *Solution:* keep latched edges, atomic `brd_take_*_edges()`, `>=` + fired markers, skip dead filters when `resting`, shadow-cache `apply()`. → **IMP-02, IMP-06, IMP-10, IMP-17**
3. **P3 — Repeated initialization / unstable resource lifecycle.** `core_init→power_init→cut(200)` every reset; Android `onCreate` USB connect + `powerLink()` discovery resets; `SerialLink.close()` singleton leak; queue-clearing on rejection; `FytServiceClient` single 5 s retry. → **IMP-11, IMP-12**
4. **P4 — Missing peripheral shutdown & unverified hardware hygiene.** `slow_down()` leaves clocks on; PA10 PUPDR in dark sleep; PA14 SWCLK taken at 10.055 s; TIM3/8 dead UIE; PA3 single-failure latch; no STOP; PB15/PC15 boot glitch; flash save asleep; no vendor register header. → **IMP-07, IMP-08, IMP-19**
5. **P5 — Inconsistent state synchronization / duplicated encodings.** 11 wire + 11 IPM states; six host-readiness flags; four reason fields; `enter()` bypasses; `audio_amp_state` gate mismatch; trend sign bug; manual vs auto `F1 06`; 3 km/h vs >0; `EVENT_NAMES` missing 20/21. → **IMP-02, IMP-04, IMP-15, IMP-16**
6. **P6 — Hardcoded delays / stock-timing assumptions.** ~60 `T_*` constants plus IPM constants; `T_FRAME` 1 byte/100 ms (~30 s drain); `0x7F` 1440 min; `low_sleep_adc` 40..115. → **IMP-04, IMP-10**
7. **P7 — Unbounded retries / poisoned latches / missing fault exits.** `host_low_samples=255`; unbounded `!ready`; 24 h `0x7F`; wake-lock doubling ~4.5 months; awake ADC zero-only fault; unchecked IWDG readiness; `PowerSession.due=Long.MAX_VALUE`. → **IMP-03, IMP-04, IMP-06, IMP-07, IMP-14**
8. **P8 — Uncoordinated Android↔MCU shutdown/background lifecycle.** No shutdown/ACC broadcasts or `01 00 00` on connect; foreground-only `F1 06` lease; no wakelock → Doze; handbrake never set → parking-video block; no token/clock-gap on `5F/61/62`. → **IMP-11, IMP-13, IMP-06**
9. **P9 — Wake-source proliferation with scattered guards.** Ignition, PA10, PA15, ACC-return in ASK bypassing `woken()`, reset causes, `01 7F`, `5F/61/62`; guards scattered. *Solution:* single `wake_authorize()` funnel. → **IMP-06**
10. **P10 — Excessive/duplicate traffic and UI churn.** Android overlapping polls, unthrottled `F1 06`; MCU `every_second()` 2–4 frames/s; 61–107 flash programs/save; Android JSON+logcat+`TextView` per CAN frame. → **IMP-14, IMP-17, IMP-18**
11. **P11 — Persistent background activity and lifetime leaks.** `START_STICKY` 5 s `postDelayed` without wakelock; `quietForUpdate()` preference divergence; `SerialLink` singleton; always-on 1 kHz SysTick+IWDG+ADC DMA. → **IMP-05, IMP-11, IMP-12**

## 4. Engineering scorecard (/10)

Every score is evidence-weighted; electric current and silicon timing are unmeasured across all dimensions, capping hardware-dependent scores.

| Dimension | Score /10 | Evidence |
|---|---:|---|
| Power management architecture | **6** | + `power_mgr.c:459-494`, 4 profiles `:32-58`, calibrated F6 `:82-144`, STOCK invariant `power_mgr.h:8`. − `off_limit` 7 writers, `low_sleep_adc=40` override `:89,131`, stale flash save `core.c:2237`/`board.c:808-816`, trend bug `:160`, no STOP. |
| State machine correctness | **6** | + bounded transitions, `suspend_left` `:412-416`, wake guard `:337-359`, model tests `core_test.c:2379-2439`. − `enter()` bypasses `:492,313`, ungated `announce`/`soft-off` `core.c:596-622`, stale reboot `:557`, 6 host-up flags. |
| MCU lifecycle management | **6** | + IWDG + 8-fault escalation `board.c:638-645,635,780`, `.noinit` `:597-613`, trial handover `:783-798`, `slow_down`/`speed_up` `:370-404`, CRC store. − IWDG readiness unchecked, PendSV pends `:246`, PA10 pull-up, incomplete clock gating, no vendor header. |
| Android/MCU coordination | **4** | + F6/F1 catalog, `F0` restart detection, opt-in thermal feed. − foreground-only `F1 06` lease (`MainActivity.java:117,1128` vs `core.c:1855-1858`), `VEH_HANDBRAKE` never set, no wakelock, 3 km/h vs >0 mismatch, F6 writes gated only by F5. |
| Wake-up reliability | **6** | + ignition priority + guard + 10-wake PA10 cut `power_mgr.c:337-373`, model tests. − PA3 single failure disarms PA10 `board.c:365,455`, non-atomic edge clear, deep wake PB15 pulse `:480`, stale reason on ACC cancel `:447-449`, unvalidated silicon. |
| Sleep efficiency | **5** | + 8 MHz HSI WFI + PLL/ADC/DMA/UART/TIM off, `resting` skips 1023/1024 ms, single-shot sleep ADC, model 22% active clock. − 1,000 SysTick+IWDG feeds/s, clocks left on, PA10 pull-up risk, flash save allowed asleep, 48 busy-waited PA3 conversions, all currents `[pending]`. |
| Boot performance | **6** | + deterministic 2,000+85 ms sequence, 3 CRC retries with IWDG feed, handover without reset keeping rails, trial/prompt. − `core.now` includes bootloader uptime, spurious boot `EVT_AMP(2)`, PB15/PC15 ~1 ms glitch, unchecked IWDG readiness & ICSR pends, 10 s SWD/CAN TX discard. |
| Resource utilization | **6** | + 47,616/47,976 B within budget, `.bss` 5,176 B, 568 B emulator stack peak, no heap, bounded rings. − 512/152 B margin, 3.595M instr/s awake vs 1.251M asleep, 61–107 programs/save, `TRIAL_TICK`/15 s, duplicate Android polling/UI churn. |
| Timing and synchronization | **6** | + 1 ms catch-up loop, unsigned `age()` + `hold_ages()`, `cpsid i` around UART/DMA/TX, compiler barrier, ISR TX race ruled out. − exact-equality one-shots, non-atomic wake-edge clear, IRQ8/10 priority 0, ~30 s stalled-frame drain, emulator does not preempt interrupts. |
| Fault recovery | **7** | + strong model coverage of brownout/battery disconnect/silent host/power-cuts during flash, IWDG bounds hangs, 8-fault bootloader fallback, CRC 4-page store, CAN liveness. − PA10 permanent disarm, unchecked IWDG startup, frozen non-zero ADC, unbounded `!ready`, 24 h `0x7F`, permanent `PowerSession` timeout latch, no physical validation. |
| Hardware compatibility | **4** | + STOCK fidelity invariant, feature exclusion (`parts.h:11-12`), opt-in flags, model derived from one original image. − no datasheet/header/schematic, magic register offsets and undocumented writes, inferred pin polarity/divider, unmeasured `t_STAB`/LSI/current, PA10 pull-up risk, permissive `low_sleep_adc`. |
| Observability and diagnostics | **6** | + F0/F2/F3/F4/F5/F6 telemetry, 24-event black-box, F6 history/counters/calibration/timers, ADB telemetry. − reason/telemetry disagreements, amp gate mismatch, no PA3 fault counter, no host-not-ready fault, `EVENT_NAMES` missing 20/21, no auto `F3`/`F6 07`, doc drift. |

## 5. Conflict resolutions (already reconciled in the backlog)

1. **STOCK fidelity is a hard invariant** — all optimizations are opt-in behind non-zero `PowerPolicy` or feature flags; telemetry-only fixes allowed in STOCK if wire layout is unchanged.
2. **STOP mode is not enabled now** — IMP-09 bench first; IMP-19 remains conditional with IWDG-in-STOP, LPTIM wake latency and PLL recovery gates.
3. **No required token on `01 AA 5F/61/62`** — phase-strict acceptance + internal session ID for diagnostics only; prototype `supervisor.c` timings are synthetic and must not be imported.
4. **Deep-wake PB15 pulse** — compare with original firmware waveform before changing `PWR_WAKE`; if stock confirms supply-only boot, document it.
5. **Android F6 proof decoupling** — never weaken `veh_moving()` or MCU hard gates; only allow alternative stationary proof on F6-only builds.
6. **Background FGS** — reuse existing `specialUse` FGS with persisted opt-in flags; surface Android 14+ refusal in UI.
7. **Extra prompt frames / `0x7F` caps** — opt-in and non-STOCK only, preserving `tests/compare.py`.
8. **Flash-budget-sensitive optimizations** — `PERF-02` `apply()` cache and `PERF-03` `T_SAVE_GAP` only if net binary fits and persistence window is approved.

## 6. Deliverables index and approval gate

| Deliverable | File |
|---|---|
| 1 · Executive Engineering Report | [01-executive-report.md](01-executive-report.md) |
| 2 · Complete Power Management Map | [02-power-map.md](02-power-map.md) |
| 3 · State Machine Documentation | [03-state-machine.md](03-state-machine.md) |
| 4 · Findings Register | [04-findings-register.md](04-findings-register.md) |
| 5 · Improvement Backlog (IMP-01..19) | [05-improvement-backlog.md](05-improvement-backlog.md) |
| 6 · Feature Preservation Matrix | [06-feature-preservation.md](06-feature-preservation.md) |
| 7 · Baseline Performance Report | [07-baseline-performance.md](07-baseline-performance.md) |
| 8 · Implementation Roadmap | [08-implementation-roadmap.md](08-implementation-roadmap.md) |
| Detailed specialist notes | `docs/audit/notes/agent{2,4,5,6,7}-*.md` (read-only investigation artifacts) |

### Strict approval gate

> **The audit is complete. No implementation has been performed.** Approval of this audit does **not** authorize modifying production source files, firmware behaviour, timing, CAN messages, communication protocols, power profiles or MCU configuration. Implementation may begin only after explicit, traceable approval of individual `IMP-xx` proposal IDs or a named implementation phase from the roadmap. Physical bench validation (IMP-09) is recommended as the first approved activity because multiple hardware-gated proposals depend on its measurements.

---

## Re-baseline 2026-12-28 (main `40034a8`)

The body above describes the uncommitted working tree at `789d31b`. The integration base is now main `40034a8` (`Tune inlining, drop -fno-tree-forwprop and check F1-F6 replies (#7)`), and approved backlog implementation is in progress on isolated branch `openfyt-power-impl`. Nothing above is rewritten; this addendum records the `IMP-xx` status at re-baseline with exact main evidence.

### Already resolved on main `40034a8`

| IMP | Main evidence | What was resolved |
|---|---|---|
| IMP-01 (ACC-off guards) | `target/n32g031/app/core.c:822,927,1138,2209` (`if(c->acc)` on F1/F6/`7F`/RAP deadline writes); `core.c:652,1149-1152` (`!power_table_held(c)` on `state_command`, `01 01 11`, `01 01 20`, `01 0A 40`, added in `8408386`); `power_mgr.h:121-122` | ACC-off `F1`/`F6` edits no longer clobber door-shortened RAP or `7F` deadlines; PA10 `host_wake_hold` two-stage behaviour preserved. Full `HostPhase`/single-authority refactor remains open. |
| IMP-02 (atomic entry & telemetry) | `power_mgr.c:514-521` (`enter(c,PWR_CONFIRM)` on `5F`, `enter(c,PWR_SUSPEND)` on `62`); `:435-439` (`suspend_left` honours configured `suspend_timeout_s`); `:503,704` (`EVT_DEEP` on sleep expiry and shutdown history); `core.c:2297-2300` (boot `EVT_BOOT` before `c->booted=true`) | `5F`/`62` enter via `enter()`, configured suspend budget, `EVT_DEEP` history and boot event ordering fixed. `power_mgr.c:520` (`0x61` still assigns `c->power=PWR_SETTLE` directly) remains. |
| IMP-04 (trend & sleep floor) | `power_mgr.c:163` (`trend` normalized to `-1/0/+1`); `:145` (`rest_low>l->low_off` clamps default sleep floor above the running cut-off) | Trend overflow and permissive default sleep floor fixed; freshness/fault telemetry and raw-vs-filtered documentation remain open. |
| IMP-18 (docs, CI guard, clock frame) | `docs/flash-budget.md:24-53` (Dec 28 size tables and `40034a8` `commands_test.py` F1–F6 dispatcher guard); `.github/workflows/test.yml:53-62` (CI size check for full, feature-exclusion and example-settings builds); `docs/comparison.md:190` (`0D` clock frame documented) | Flash-budget docs, CI size guard and clock-frame doc fixed. Android UI/telemetry churn (`AdbTelemetry.java:40`, `CanBusScreen.java:495,534`) remains open. |
| IMP-13 (auto-bridge) | `DrivingStateBridge.java` absent on main; `android/src/org/openfyt/companion/CanBusScreen.java:303-333` (manual/bench `F1 06`, "never auto-sent"); `MainActivity.java:1393` (`power.vehicle = cs.vehValid()`) | Auto-bridge deprecated/obsolete on main; foreground-only lease defect no longer applies. FYT handbrake source remains hardware-dependent. |
| IMP-17 (PA14 deferral & apply skip) | `board.c:892-895` (PA14 takeover only when `core.bus_head!=core.bus_tail` and trial passed / `PROBE_MS`); `:821` (`if(!brd.slow || !core.resting) apply(&core.out)`) | Early PA14 SWCLK takeover and sleep-time `apply()` traffic removed; CAN drain cap and ADC duty-cycling remain open. |
| IMP-16 (partial) | `core.c:915` (`F4 04` mismatch replies `01`); `audio.c:34-53` (`audio_amp_state()` uses `audio_up(c)`); `docs/protocol.md:232,247` (PA10 wake reason `5`, refusal `9`) | Wire/telemetry sub-items fixed. **Not fixed on main:** `docs/power-management.md:78,80` still contradict `PWR_FLAG_RAP_CAN_ACC` (`power_mgr.c:7,155` uses `T_ACC_KEPT=1000` ms when `F1 acc_grace_s==0`) and imply unconditional low-battery override in STOCK (`flags=0`, see `power_mgr.c:187,263`); `power_mgr.c:624` (`F6 02 00 01` no-op version write) and `:737` (`F6 0C asked` excluding `PWR_SUSPEND`) remain open. |

### Still open at re-baseline

- **IMP-15 — not fixed on main**: `android/src/org/openfyt/companion/AudioControl.java:45` still detects restarts with `uptime > h.uptimeSeconds` (misses power-cycle with repeating `boots=1` and lower uptime); `OpenFytProtocol.java:32-36` `EVENT_NAMES` still omits `EVT_DEEP(20)` and `EVT_WAKE_REFUSED(21)`.
- **IMP-09 — physical bench still unexecuted**: `docs/power-bench-validation.md:3,52-62` all `[pending]`. On `openfyt-power-impl` the guide is extended with PA10/`host_wake_hold` two-stage gate, PA3 `adc_dead` injection/recovery, `01 AA 60`/`01 00 00` gating, `host_wakes>10` supply cut, PA15 CAN EXTI wake loop, PA9/PA10/PA14/PA15 dark-sleep back-power scope, IWDG LSI tolerance, flash erase timing and STOP prerequisites; every electrical value remains `[pending]`.
- **IMP-19 — STOP mode still deferred by design**: `board.c:370-395,839-845` and `docs/power-management.md:159-160`; gated on IMP-09, IMP-08 and a canonical register header.
- **Other open items**: IMP-03, IMP-05, IMP-06, IMP-07, IMP-08, IMP-10, IMP-11, IMP-12, IMP-14, plus the remaining sub-items noted above. Wake-lock expiry on main (`power_mgr.c:366-369,572`, cleared by ACC at `:542`) is one-second expiry with `wake_cooldown_s` extension on any new parked wake attempt; now documented in `docs/power-management.md` and bench §7.

## Follow-up implementation (section 2)

On `openfyt-power-impl` (`14b8e70` plus the follow-up MCU lane) the approved section-2 backlog work has landed with no wire-layout changes: `HostPhase` (`HOST_OFF..HOST_SUSPENDING`) makes `power_mgr` the single authority for host lifecycle with `c->ready` as a read-only mirror, and `wake_authorize()` funnels ignition, PA10, PA15 and suspend-return wakes through one battery/loop guard; `power_set_off_limit()`/`power_set_host_grace()`/`power_set_event_limit()` give `c->off_limit`, `pm.event_limit` and `pm.shut_reason` one owner and protect a `0x7F` host grace (30-minute cap for non-stock IPM) from policy edits; `F6 0C` `asked` covers `PWR_ASK..PWR_SUSPEND`, `0x61` enters `PWR_SETTLE` via `enter()`, `F6 02 00 <nonzero>` is refused, `EVT_CLOCK_GAP=22` logs out-of-phase `5F`/`61`/`62`, opt-in `POLICY_HOST_PROMPT=128` (`Policy.flags` bit 7) adds a bounded 3-prompt host-not-ready retry, `EVT_WAKE_REFUSED` is `F3`-only, one-shot timers use `>=` with fired markers, and the 11th PA10 wake logs `EVT_DEEP`; `core_can_save()` uses a fresh (`<=10 ms`) EMA-filtered supply with no ADC fault, `!brd.slow` dirty flush precedes `slow_down()`, `resting` skips the headlight and non-critical input filters, `store.c` caches the `Pages` survey across calls, PA10 arming uses 48 PA3 samples with a bounded 3-failure/5 s retry and `pm.host_arm_faults` telemetry plus atomic ISR edge take, and `apply()` shadows unchanged pin/PWM writes. `docs/power-management.md` and `docs/protocol.md` were re-baselined to this branch and all stale `40034a8` qualifiers were removed. Still hardware-gated: IMP-09 bench measurements (every electrical value remains `[pending]`), IMP-08 canonical vendor register header, and IMP-19 STOP mode.
