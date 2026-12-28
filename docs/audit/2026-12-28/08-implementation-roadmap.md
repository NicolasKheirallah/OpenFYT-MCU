# Deliverable 8 — Implementation Roadmap (2026-12-28)

**No implementation has started. Do not begin any phase without explicit user approval of the phase or individual `IMP-xx` IDs.** Approval of this audit does not authorize code changes. All IDs refer to [Deliverable 5](05-improvement-backlog.md).

## 1. Changes that must be implemented together (atomic sets)

| Set | IDs | Reason |
|---|---|---|
| A — Power ownership core | **IMP-01 + IMP-02 + IMP-03 + IMP-04** | All touch `Core`/`PowerState` fields, `off_limit`, `ready`, `enter()` and `core_tick` ordering; splitting invites half-migrated state and STOCK regressions. |
| B — Wake pipeline | **IMP-06 + PA10/PA15 bench checks from IMP-09** | `wake_authorize()`, atomic edge take, PA3 failure recovery and phase-strict `5F/61/62` share wake counters and `last_wake_reason`. |
| C — Flash save safety | **IMP-05** (as one unit) | `!brd.slow` + fresh/hysteresis supply + survey cache + `flash_idle`/error bits; relaxing any single gate reopens stale-voltage erase. |
| D — Hardware register authority | **IMP-08** starting with canonical vendor register header (`MCU-05`) | Without the vendor manual, register-bit edits remain unverifiable. |
| E — Android lifecycle peer | **IMP-11 + IMP-12 + IMP-13** | Background `F1 06`/`F1 02` service, handbrake fix and ref-counted `SerialLink` are mutually dependent; shipping background `F1 06` without the handbrake fix can re-enable the parking-video block in the field. |
| F — Android F6 resilience | **IMP-14 + IMP-15** | Bounded cooldown, write-proof decoupling, coalescing and restart/diagnostic naming share `PowerSession` and `MainActivity` frame dispatch. |
| G — Docs + size guard | **IMP-18 (`PERF-01`)** before any size-increasing IMP | Only 512 B (152 B with example settings) remain before the 48,128 B release budget. |

## 2. Changes that must stay separate

- **IMP-07** (boot/IWDG/bootloader exception safety) — rollback limited to startup/handover.
- **IMP-10** (framing recovery + `>=` fired guards) — standalone robustness hardening.
- **IMP-16** (telemetry/protocol consistency, dead-symbol cleanup) — wire-compatible, independently reviewable.
- **IMP-17** sub-items (`PERF-02` `apply()` cache, `PERF-05` CAN drain, `PERF-06` ADC duty-cycle) — separate commits with individual `rig.pins()`, CAN injection and ADC verification; `PERF-06` strictly after IMP-09.
- **IMP-19** (STOP mode) — separate opt-in, hardware-gated feature branch; never bundled with routine fixes.
- **IMP-09** (bench validation) — process track running in parallel, not a code change.

## 3. Phased roadmap with dependencies and exit gates

| Phase | Contents | Depends on | Exit gate |
|---|---|---|---|
| **Phase 0 — Evidence & baseline** (no behavioral change) | `IMP-09` bench plan/execution start; `IMP-18/PERF-01` refresh flash-budget/power docs + CI size guard for full and example-settings builds; `IMP-08/MCU-05` obtain vendor N32G031 manual/header; run complete host + scenario + Python + Android test suites as baseline; `IMP-15` additive diagnostic naming | none | Accurate measured baseline (`47,616 / 47,976 B` vs `48,128 B`), CI size guard green, canonical register source acquired, bench procedure scheduled |
| **Phase 1 — Correctness & safety** (host/emulator-verifiable) | Set A: `IMP-01 + IMP-02 + IMP-03 + IMP-04`; `IMP-10`; `IMP-05a` (`!brd.slow` + fresh/hysteresis save gate); `IMP-16` | Phase 0 size guard | `core_test`, all 19 scenarios, `tests/compare.py` STOCK equivalence unchanged; new regression tests for `7F`+door+`F6`, `PWR_SETTLE` timeout, `low_sleep_adc`, `trend`, stale-ADC sleep save |
| **Phase 2 — Wake & hardware integration** | `IMP-06` (wake funnel, atomic edges, PA10 recovery, phase-strict `5F/61/62`); `IMP-07` (IWDG readiness, PendSV removal, boot glitch) gated on bench LSI/bootloader results; `IMP-08` PA10 PUPDR + NVIC priorities + clock gating gated on `MCU-05` + bench | Phase 1; IMP-09 PA10/IWDG/bootloader measurements | PA3 failure injection wakes, 100 sleep/wake cycles, `startup_test.py` IWDG not-ready, bench dark-sleep current and PA9/PA10/PA14/PA15 scope |
| **Phase 3 — Android lifecycle peer** | Set E: `IMP-11 + IMP-12 + IMP-13`; Set F: `IMP-14 + IMP-15`; `IMP-18` (`PERF-04/07/08`) UI/telemetry efficiency | Phase 2 wire-invariant confirmation (no required token); FYT handbrake code identification | >10 s background `vehValid`=1, Doze >2× `fan_failsafe_s` → `fanMode`=1, handbrake parking video, `SerialLink` hot-plug with no Activity, `CompanionTests.java` parity |
| **Phase 4 — Resource optimization & conditional low-power** | `IMP-05b` (`Pages` survey cache, `flash_idle`/PGERR, optional `T_SAVE_GAP`); `IMP-17` (`PERF-02`, `PERF-05`, `PERF-06` hardware-gated); `IMP-19` STOP mode opt-in after full bench | Phases 1–3 and IMP-09 complete current matrix | ≤48,128 B full & preset builds, `rig.pins()` trace equality, 100 kB/s CAN injection `bus_ovf==0`, measured current improvement, 100 STOP sleep/wake cycles |

## 4. Hardware testing requirements

**Hard gates before code changes:** `IMP-08` (PA10 pull-up/back-power, PA14 takeover, clock gating, backlight, undocumented registers), `IMP-17/PERF-06` (ADC duty-cycle/`t_STAB`), `IMP-19` (STOP mode), `IMP-05/PERF-09` (`boot_flag` blank-page behaviour), `IMP-07` (IWDG LSI tolerance, bootloader exception behaviour after REMAP).

**Hard gates for converting model evidence to measured evidence:** `IMP-09` (all currents, wake latency, calibration, IWDG/flash timing), `IMP-04/REL-03` (awake ADC freshness false-trigger threshold), `IMP-06/REL-01` (PA3/PA10 wake latency and false-wake rate), `IMP-13/AND-03` (FYT handbrake source and parking-video interlock), `IMP-11/AND-01` (Doze/FGS on real FYT head unit).

**Fully verifiable on host/emulator/unit tests:** `IMP-02`, `IMP-03`, `IMP-10`, `IMP-16`, `IMP-18`, `IMP-14`, `IMP-15`, and the logical halves of `IMP-01`, `IMP-05`, `IMP-06`, `IMP-12`, `IMP-17/PERF-02,05`.

## 5. Feature-preservation and rollback gates

Every phase must pass:
1. `tests/compare.py` STOCK pin-trace equivalence (except explicitly approved telemetry-only fixes).
2. `arm-none-eabi-size` ≤48,128 B for both default and example-settings builds (512 B and 152 B margins respectively).
3. `core_test.c`, Python emulator suites (`bus_test.py`, `image_test.py`, `integrity_test.py`, `import_test.py`, `trial_test.py`, `preset_test.py`, `bench_test.py`), Android `CompanionTests.java`.
4. [Feature Preservation Matrix](06-feature-preservation.md) review; no capability moved from "Must remain unchanged" without explicit approval.
5. Full SWD/flash backup before any on-vehicle bench test (`docs/single-unit-runbook.md`); `F6 0B` / `power-reset` stock rollback available for `PowerPolicy` changes.

---

## Re-baseline 2026-12-28 (main `40034a8`, implementation on `openfyt-power-impl`)

The roadmap above was written against the uncommitted audit tree at `789d31b`. The integration base is now main `40034a8`, and approved backlog work is being implemented on isolated branch `openfyt-power-impl` (no concurrent editors in that worktree). The gates above still apply; this addendum only re-baselines which `IMP-xx` items main had already settled before that branch started.

### Already resolved on main `40034a8`

| IMP | Main evidence | Status |
|---|---|---|
| IMP-01 (ACC-off guards) | `core.c:822,927,1138,2209` (`if(c->acc)`), `core.c:652,1149-1152` (`!power_table_held(c)`, `8408386`), `power_mgr.h:121-122` | ACC-off `F1`/`F6` deadline clobbering fixed; PA10 `host_wake_hold` preserved; `HostPhase` authority refactor still open |
| IMP-02 (entry & telemetry) | `power_mgr.c:514-521` (`enter()` on `5F`/`62`), `:435-439` (`suspend_left`), `:503,704` (`EVT_DEEP`), `core.c:2297-2300` (boot log) | `5F` `enter()`, configured suspend budget, `EVT_DEEP` and boot `EVT_AMP` fixed; `0x61` at `power_mgr.c:520` still assigns `PWR_SETTLE` directly |
| IMP-04 (trend & sleep floor) | `power_mgr.c:163` (`-1/0/+1` trend), `:145` (`sleep_low > low_off`) | Fixed |
| IMP-18 (docs, size guard, clock frame) | `docs/flash-budget.md:24-53`, `.github/workflows/test.yml:53-62`, `docs/comparison.md:190` | Flash-budget docs, CI size guard and `0D` clock frame fixed; Android UI/telemetry efficiency still open |
| IMP-13 (auto-bridge) | `DrivingStateBridge.java` absent; `CanBusScreen.java:303-333` (manual/bench `F1 06`, "never auto-sent"); `MainActivity.java:1393` | Auto-bridge deprecated/obsolete — finding no longer applies; FYT handbrake code still hardware-dependent |
| IMP-17 (PA14 deferral & apply skip) | `board.c:892-895` (PA14 takeover deferred to pending CAN TX), `:821` (apply skipped when `slow && resting`) | Fixed; CAN drain cap and `PERF-06` ADC duty-cycle still open |
| IMP-16 (partial) | `core.c:915` (`F4 04 01`), `audio.c:34-53` (`audio_up` gate), `docs/protocol.md:232,247` | Wire sub-items fixed; **not fixed on main**: `docs/power-management.md:78,80` (`power_mgr.c:7,155` `T_ACC_KEPT=1000` ms with `PWR_FLAG_RAP_CAN_ACC`, low-battery override requires `PWR_FLAG_LOW_BATT_DEEP`, `power_mgr.c:187,263`), `power_mgr.c:624` (`F6 02 00 01`), `:737` (`F6 0C asked` excludes `PWR_SUSPEND`) |

### Still open at re-baseline

- **IMP-15 — not fixed on main**: `AudioControl.java:45` still `uptime > h.uptimeSeconds`; `OpenFytProtocol.java:32-36` `EVENT_NAMES` omits `20`/`21`.
- **IMP-09 — physical bench still unexecuted**: `docs/power-bench-validation.md` all electrical values `[pending]`. Extended on `openfyt-power-impl` with PA10/`host_wake_hold`, PA3 `adc_dead`, `01 AA 60`/`01 00 00` gating, `host_wakes>10` cut, PA15 CAN EXTI loop, PA9/PA10/PA14/PA15 dark-sleep back-power, IWDG LSI, flash erase and STOP prerequisites.
- **IMP-19 — STOP still deferred by design**: `board.c:370-395,839-845`, `docs/power-management.md:159-160`; gated on IMP-09/IMP-08 and canonical register source.
- Remaining open: IMP-03, IMP-05, IMP-06, IMP-07, IMP-08, IMP-10, IMP-11, IMP-12, IMP-14 and the unfinished sub-items above. Wake-lock expiry on main (`power_mgr.c:366-369,572`, ACC clear `:542`) is documented in `docs/power-management.md` and bench §7.
