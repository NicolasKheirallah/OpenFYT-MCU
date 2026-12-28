# Deliverable 7 — Baseline Performance Report (2026-12-28)

## Provenance and evidence boundary

**No physical hardware measurements exist in this repository.** This is verified by explicit source/documentation statements:
- `target/n32g031/app/board.c:1-3`: "Nothing here has been checked on a physical board" (paraphrased header caveat); `board_l7870.h:5`.
- `target/n32g031/machine.py:3-7`: behavioral model from a public manual, interrupts do not preempt each other, no analog/electrical behavior represented.
- `docs/power-bench-validation.md:3`: "None of the electrical measurements below have been performed on physical L7870 silicon yet"; current matrix at `:52-62` is entirely `[pending]`.
- `docs/single-unit-runbook.md:34,185,194`: recovery from non-running image `[unknown]`, SWD restore "no tested procedure", "emulator has not been compared with the real chip".
- `specifications/head-unit.md:229`: real thresholds, load currents, sleep current and wake latency are open items; `docs/power-management.md:132,156-160`: the 11.2 V / reading-127 estimate "was not measured on a unit", `STOP` mode deliberately disabled, current not measured.

Everything quantitative below is either (a) executed on this working tree in host/emulator builds during this audit, (b) documented earlier measurements explicitly attributed, or (c) source-code constants/derived estimates clearly labelled.

## Executed during this audit (current working tree)

| Check | Result | Method |
|---|---|---|
| Host C unit test binaries (`model-tests`, `supervisor-tests`, `policy-tests`, `controller-tests`, `n32g031-core-tests`, `n32g031-import-tests`, `n32g031-trial-tests`, `n32g031-preset-tests`) | **8/8 PASS** | Pre-built binaries in `build-m0/` (2026-12-28 00:50–00:51), newer than all current sources; executed directly |
| Scenario harness (`reset`, `silent-host`, `power`, `wake`, `low-supply.txt`) | **all passed** (7/9/22/8/5 checks) | `./build/openfyt-scenario` (Agent 6) |
| Firmware image build (Clang, default flags) | **47,616 B** `openfyt.bin`; `Stm32ud.bin` 47,617 B; **512 B** below 48,128 B release budget (`build.py:23`). With example settings (`preset/first/openfyt.bin`): **47,976 B → 152 B margin** | `build.py` output in `build-m0/n32g031/` (2026-12-28 00:46), independent `/tmp` build by Agent 3, feature-size measurements by Agent 5 |
| ELF section sizes (`build-m0/n32g031/openfyt.elf`) | `.vectors` 192, `.gap` 319, `.info` 320 (0x200–0x31F), `.text` 46,768, `.ARM.exidx` 16, `.data` 0, `.bss` 5,176, `.noinit` 28; RAM 8 KiB, stack 2,984 B (linker asserts ≥1,536 B), emulator peak stack **568 B** | `arm-none-eabi-size -A`, `memory.ld`, `start.S`, Agent 5 |
| Feature size deltas (measured, `build-m0/n32g031/features/*`) | CAN **4,924 B**, IPM **4,152 B**, audio-log **1,076 B**, macros **364 B** | Agent 5 |
| Emulator instruction rates (Unicorn, `machine.py` + `rig.py`, default settings, **not** silicon CPI or current) | `PWR_RUN` idle **3,595,034 instr/s**; `PWR_SLEEP` **1,251,258 instr/s**; `PWR_DEEP` **1,225,310 instr/s**; +20 / +100 valid 6-byte CAN frames/s → **3,638,350 / 3,811,814 instr/s** (~2,168 instr/frame; 156 / 716 host bytes/s) | Agent 5 |
| Flash write amplification (emulator/count, **not** measured erase/program current or time) | `store_save()` **61 word programs** (228 B SHORT) up to **107** (412 B full) + **1 × 512 B erase per 4 saves**; `survey()` ≈424 word reads per save/load; ≤360 saves/h under `T_SAVE=2 s` / `T_SAVE_GAP=10 s`; `TRIAL_TICK` 1 word/15 s | `store.c:20-36,91-122`, `board.c:182-220`, `trial.c:100-104`, `docs/storage.md:42`; Agent 5 |

Full emulator/CTest suite was started but cancelled to free CPU for parallel investigation; it is therefore **not** a claimed pass/fail baseline for this audit.

## Documented earlier measurements (explicitly attributed, not re-measured here)

| Metric | Value | Source / caveat |
|---|---|---|
| Clang image with size options (pre-rework) | 46,060 B default; 46,420 B with example settings | `docs/flash-budget.md` (2026-12-27 source). Current rework is 47,616 B, i.e. +1,556 B relative to that measurement; Clang option set used by `build-m0` must be confirmed before comparing like-for-like |
| GCC image with size options (pre-rework) | 47,212 B default; 47,568 B with example settings | `docs/flash-budget.md` |
| Emulator control-tick / asleep-ms instruction counts (Clang `-fno-jump-tables` etc.) | 2,362 vs 2,395 awake control tick; 1,092 vs 1,039 asleep millisecond | `docs/flash-budget.md` ("effect on standby current was not measured") |
| Sleeping-tick CPU load (software model) | ~22% of 8 MHz clock, vs 39% in v0.5.0, or 92% there with calibrated limits | `docs/power-management.md:156`; "current was not measured" |
| CAN search cost (worst audit input) | ≤800 instructions/byte average (was 6,871) | `docs/audit/engineering-audit-2026-12-27.md` (historical) |
| 3 h parked scenario (host C tests) | 5 wakes / 1.6% or 30 wakes / 9.8% (3 profiles × 2 bus rates) | `build/n32g031-core-tests` via Agent 6 |
| Android↔MCU traffic estimate | ~35 B/s (autoPoll off, non-Power tab); ~250–350 B/s (2–3% of 115200 8N1 with autoPoll + Power tab + F1 06 + F1 02) | Derived from `MainActivity.livePoll`, `PowerSession.tick`, `ThermalFeedService`, `DrivingStateBridge` intervals (Agent 4) |

## Baseline metric table (mission-required)

| Metric | Baseline | Target | Measurement Method |
|---|---|---|---|
| Boot time (`PWR_OFF→PWR_RUN`, cold) | 200 + 1000 + 800 = **2,000 ms** to `PWR_RUN`; +85 ms to first power-key release (`core_internal.h:19-23`, `power_mgr.c:462-468,417-420`); **model constant, not wall-clock measured** | TBD (benchmark required before setting; preserve stock timing unless separately approved) | Timestamped `PB14`/`PB3`/`PB15` scope capture |
| Wake-up time (ACC settle→`PWR_RUN`) | `T_KEY_COLD=250` + `T_KEY_LOW=300` = **550 ms** from sleep, **400 ms** from deep (lead 100 ms) + 20 ms ACC debounce (`core_internal.h:20,35`, `power_mgr.c:476,478-482`); model constant | TBD | GPIO/logic analyzer on `PB12`, `PB14`, `PB15` |
| Shutdown time (ACC-off→deep) | 500 ms ACC debounce + `off_limit` (30 s stock / RAP up to 1800 s / `7F` up to 24 h) + `T_OFF_NOTICE=3090` + `PWR_ASK..SUSPEND` (up to 120 s + 125 s stock, or `suspend_timeout_s`) + `T_SUSPEND=5100` + `sleep_ms` (120 s stock) + `T_DEEP_OFF=11850` when full-off; model constants | TBD | Power-state trace (`F6 0C` + scope) |
| Sleep current (`PWR_SLEEP`, PB14 high) | **[pending] — unmeasured** | Documented pass target: record exact mA to size `fast_sleep_m` safely (`docs/power-bench-validation.md:56`) | Inline ammeter/shunt + scope, current-limited bench supply |
| Standby / deep-sleep current (`PWR_DEEP`, PB14 low) | **[pending] — unmeasured** | Documented criterion: **<15 mA** for multi-day parking (`docs/power-bench-validation.md:59`) | Inline ammeter (mA range) |
| MCU CPU utilization | Emulator: 3,595,034 instr/s awake idle, 1,251,258 instr/s `PWR_SLEEP`, 1,225,310 instr/s `PWR_DEEP` (Agent 5); model estimate ~22% of 8 MHz clock in a sleeping tick (`docs/power-management.md:156`); **no runtime profiling or current on silicon** | TBD | Hardware cycle counter / GPIO toggle + scope |
| CAN/traffic | Android↔MCU estimated 250–350 B/s in heaviest UI polling; CAN bus frame rate **not measured**; MCU RX drain cap 64 B/tick = 64 kB/s vs `baud_ok()` up to 921,600 bps = 92 kB/s (`board.c:758`, `core.c:36`) | TBD; verify no ring overflow at max supported baud | USB-UART sniff + CAN capture |
| RAM utilization | `.bss` **5,176 B** + `.noinit` **28 B** + stack 2,984 B (assert ≥1,536 B headroom), emulator peak stack **568 B**; runtime high-water on silicon **not measured** | TBD (keep ≥1,536 B stack headroom) | `F0.stack_free`, `start.S` `0x5AFE5AFE` watermark |
| Flash image / writes | **47,616 B** of 48,128 B (512 B margin; 152 B with example settings); 61–107 word programs + 1 erase/4 saves; 4×512 B settings log, 4×512 B trial log; **erase/program current and timing not instrumented** | TBD; preserve ≥1,024 B urgent-fix headroom unless explicitly approved | `arm-none-eabi-size`, `F4 05 saves`, `store_save` instrumentation |

## Explicitly missing measurements (must be collected on bench before enabling aggressive profiles)

1. Supply-divider ratio and ADC calibration (`F6 0A`), PA1/PA3 `t_STAB`, true battery voltage per count (`docs/power-bench-validation.md:§3`).
2. Current in `RUNNING`, `RETAINED_ACCESSORY`, `FAST_SLEEP`, `DEEP_SLEEP`, and during sleep ADC pulses (`docs/power-bench-validation.md:§4`).
3. PA10 host-wake arming latency, false-wake rate, and PA3 ADC failure behavior (new uncommitted path, `board.c:445-468`).
4. IWDG LSI tolerance (~5 s model), PVD threshold tolerance (~2.7 V), BOR threshold, flash erase/program current and duration.
5. Wake latency and first-UART-byte integrity on real silicon; NVIC preemption ordering (emulator does not preempt interrupts).
6. Physical pin functions, loads, back-power paths (`PA8`, `PA9`, `PA10`, `PA13`, `PA14`, `PA15`, `PB7`, `PB13`, `PC13/14/15`, `PF0/1`).
7. Android Doze behavior for `ThermalFeedService` / `F1 06` lease.
