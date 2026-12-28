# Agent 6 — Performance, Latency & Resource Specialist (READ-ONLY)

**Repository:** `/Users/nicolaskheirallah/Documents/GitHub/OpenFYT-MCU` (HEAD `4a42712`, working tree clean for tracked files).
**Approval gate:** no production source, firmware, config, header, test or binary was modified. The only file written in the repository is this note. All scratch builds, probes and measurements were placed in `/tmp/agent6-probe/`.

## 0. Evidence discipline and headline

**There is no audio sample path, PCM buffer, I2S/TDM interface, codec or DSP on the N32G031 in this repository.** The MCU is a control plane: host UART frames (`USART1`, 115200 8N1) and vehicle-adapter UART frames (`USART2`) change GPIO lines (`PB6` sound enable, `PA13` secondary mute/debug, `PF0/PF1` 2-bit gain, `PB13` amp enable, `PB7` antenna, `PA11` IR, `PA12` buzzer), 4 PWM channels, and millisecond timers. Every "audio" number below is **control-plane** timing. `prototype/runtime/*` and `prototype/virtual/*` model supervisor/policy state, not audio samples.

Evidence tiers used here:
- **MEASURED (artifact):** read from ELF/BIN/MAP with `arm-none-eabi-size`, `-nm`, `-readelf`, `-objdump`.
- **MEASURED (emulator):** executed in this session with `target/n32g031/machine.py` + `tests/rig.py` under Unicorn 2.1.4 and `UC_HOOK_CODE`; instruction counts are **not** silicon cycles or current.
- **MODELED:** derived from source constants or wire arithmetic (`115200 8N1` = 86.805 µs/byte); no physical timing.
- **NOT OBSERVABLE — requires X:** no measurement exists in the tree; name the instrument/discovery needed.

`board.c:1-3`, `machine.py:3-7`, `docs/power-bench-validation.md:3`, `docs/audio-board-validation.md:3`, `docs/single-unit-runbook.md:34,185,194` all state that **nothing has been checked on physical L7870 silicon**, interrupts do not preempt each other in the model, and flash timing is not reproduced.

**Critical artifact finding:** `build-m0/n32g031/*` (2026-12-28 00:46) is **stale relative to HEAD**. Its version text (`2026.12.27 23:46:31`) predates the size-reduction commit `f19354f`. Rebuilding HEAD with the *same* clang 23.1.0 / LLD 19.0.1 toolchain gives **44,652 B** (3,476 B margin), `.bss` 5,144 B, `Core` 3,956 B, versus `build-m0`'s **47,616 B** (512 B margin), `.bss` 5,176 B, `Core` 4,008 B. The prebuilt `build/openfyt-scenario` is also stale: `ctest -R n32g031-scenarios` fails on `scenarios/audio.txt` (`power run` unknown line), while a fresh `/tmp` cmake build passes all 9 scenario files. Prior notes `docs/audit/notes/agent5-perf.md` and `docs/audit/2026-12-28/07-baseline-performance.md` quote the stale `build-m0` numbers; see PERF-001.

---

## 1. Periodic and audio-related task inventory

SysTick is 1 kHz in both awake and sleep: `tick_setup(48000)` at 48 MHz PLL (`board.c:341-344,471,710`) and `tick_setup(8000)` at 8 MHz HSI asleep (`board.c:460`). `tick_handler()` is a single `++brd.ticks` (`board.c:95`). NVIC priority assignment is at `board.c:734-737`: SysTick priority 3 (lowest), TIM6 (IRQ20) priority 2, USART1/USART2/DMA/EXTI4_15 (IRQ8/10/16/17) priority 0 (highest). Interrupts do not preempt each other in the emulator (`machine.py:3-7`).

| # | Task / function | Exact anchor | Rate | Worst-case work | Context |
|---|---|---|---|---|---|
| 1 | `tick_handler` | `board.c:95`; vector `start.S:9` | 1,000 Hz | `++brd.ticks` (1 word) | SysTick ISR, PRI 3 |
| 2 | `host_handler` | `board.c:122-129`; `start.S:19` | per host IDLE burst; ≤~1,440/s @115200 back-to-back 8 B frames | read USART1 SR, set `brd.host_idle`, drain DR if RXDNE | USART1 ISR, PRI 0; triggers main-loop WFI wake |
| 3 | `bus_handler` | `board.c:130-151`; `start.S:20` | per CAN UART event; TXE = baud/10 (3,840/s @38400; 92,160/s @921600) | error counters, `core_bus_tx(&core)` per TX byte, ERRIEN masking on RXDNE+error | USART2 ISR, PRI 0 |
| 4 | `dma_bus_handler` | `board.c:116-121`; `start.S:15` | 2 per 512 B CAN RX (HT/TC) | clear DMA flags, `++brd.bus_dma_wraps` | DMA CH3_4 ISR, PRI 0 |
| 5 | `exti_handler` | `board.c:96-115`; `start.S:13` | per PA10/PA15 falling edge | 7-edge host-wake counter, 50 ms CAN-wake burst counter | EXTI4_15 ISR, PRI 0 |
| 6 | `wave_handler` | `board.c:153-169`; `start.S:23` | **4,000 Hz** while buzzer or IR active (`TIM6` reload 250 µs = 2 kHz toggle) | IR: 67 timed steps (9000/4500/1690/560 µs); beep: toggle PA12; else disable TIM6 | TIM6 ISR, PRI 2; owns PA11/PA12; IR has priority over buzzer (`board.c:640-653`) |
| 7 | `board_main` | `board.c:866-916` | event-driven + 1 kHz tick; WFI between | `poll_rx` (884), speed transition (874-877), `service_tick` (886), host TX drain (887-891), bus TX (892-906), WFI (910-914) | Main loop |
| 8 | `poll_rx` | `board.c:741-815` | every awake main-loop pass | **unbounded** host RX drain of 512 B DMA CH5 ring → `core_byte` → `parse` → `command` (776-780); **≤64 B/tick** CAN RX drain (804); error rearm and atomic DMA snapshot (748-792) | Main loop; uses `IRQ_DISABLE/ENABLE` around USART/DMA reads |
| 9 | `service_tick` | `board.c:816-862` | 1,000 Hz | `sample` + `core_tick` + `apply` + IWDG feed + `stack_free` (every 1024 ms, 824) + `trial_tick`/`trial_report` + `store_save` gate | Main loop |
| 10 | `sample` | `board.c:537-559` | 1,000 Hz awake; asleep 1/`sleep_adc_s` (15 s Economy/Balanced, 10 s Fast-Resume, 1 s on 3 bad samples; `power_mgr.c:237`) | 5 `byte_of()` from DMA `adc[]`, GPIO reads, `steering_scan`, sleep PA1 single-shot ADC | Main loop |
| 11 | `steering_scan` | `board.c:477-490` | 200 Hz (every 5 ms × 3 phases = 15 ms/6-channel cycle) | 2 `pin()` drives per 5 ms, ADC array reads | Main loop |
| 12 | `apply` | `board.c:577-654` | 1,000 Hz awake; ≥1 Hz asleep when `!core.resting` | 10 `pin()` + `gain_pins` + `pin(PA13)` + `bus_tx_pin_enable()` + 4 `duty_of()` + 4 PWM compares (`TIM3/TIM8` 0x34/0x38) + baud drain + IR/beep start. **674 instr/tick measured (HEAD)** | Main loop |
| 13 | `core_tick` | `core.c:2320-2365` | 1,000 Hz | `++c->now`, `c->in=*in`, `ignition_line`, `T_FRAME=100 ms` partial-frame shift+parse (2328-2333), `hold_ages` every 0x100000 ms (2334), `clock_tick`, `headlight`, `input_changes`, `power_step`, `outputs`+`color` (when `!resting`), steering/panel/knob (`PWR_RUN`), `every_second` (1 Hz in `PWR_RUN`), `bus_timeout`, `bus_report`/`bus_service`, `beep_tick`, `power_account`, `audio_record`, save decision. **609 instr/tick measured (HEAD)** | Main loop |
| 14 | `outputs` | `core.c:2002-2137` | 1,000 Hz when `!resting` | `gain_step`, amp start/hold/stop, `mute_reason` 8-bit arbitration, panel/backlight/gamma, baud queue, IR dequeue. **405 instr/tick measured (HEAD)** | Main loop |
| 15 | `color` | `core.c:2140-2161` | 1,000 Hz when `!resting`, step every `T_COLOR=100 ms` | 3 channel levels | Main loop |
| 16 | `input_changes` | `core.c:2210-2278` | 1,000 Hz | `settle()` filters: illumination 5/900 ms, ACC 20/500 ms, reverse 5 ms (`T_REVERSE`), brake 50 ms, light 100 ms; `power_supply` | Main loop |
| 17 | `power_supply` / `monitor` | `power_mgr.c:168-185,223-274` | 1,000 Hz (`T_TREND=5000 ms`) | IIR + min/max; crank dip hold | Main loop |
| 18 | `power_step` / `power_account` | `power_mgr.c:459-485,529-552`; `core.c:2339,2352` | 1,000 Hz; `state_sec[]` 1 Hz | state timeouts, accounting | Main loop |
| 19 | `every_second` | `core.c:2196-2209` | 1 Hz while `PWR_RUN` | 2–4 host frames/s (`0x17`, `0x31` or `0x20/0x22/0x32`, brake every 3 s, `0xF2`/`0xD1`/`0xD2` every 3 s) | Main loop |
| 20 | `hold_ages` | `core.c:2176-2195` | 1 / 1,048,576 ms (~17.5 min) | clamps 35 timestamp fields when `age>0x40000000` | Main loop |
| 21 | `bus_timeout` | `core.c:1799-1824` | 1,000 Hz | 6 ms flush (`24000/baud` < 4800), auto-ACK fallback | Main loop |
| 22 | `bus_report` / `bus_service` | `core.c:1825-1857,1889-1956` | 1,000 Hz when `!resting` | 5 s vehicle-signal expiry, 400 ms auto-baud steps, 50 ms loopback | Main loop |
| 23 | `beep_tick` | `core.c:289-295` | 1,000 Hz | tone/deadline countdown | Main loop |
| 24 | `audio_record` | `audio.c:79-122`; `core.c:2353` | 1,000 Hz when `!resting` and `FEATURE_AUDIO_LOG` | `audio_resting` check, `PACK` 18 signals, `audio_reverse`, `audio_quiet_cause`, `audio_amp_state`, `audio_up`, 4 saturating counters, up to 18 `audio_note` writes on change. **345 instr/tick measured (HEAD)** | Main loop |
| 25 | `audio_note` | `audio.c:65-72` | **only on signal change** or first prime | 1 timestamp + sig + val write; `traced` wrap at 60000→20000 | Main loop, called from `audio_record` and `line_command` (`core.c:264`) |
| 26 | `audio_diag` | `audio.c:132-150`; `core.c:882` | on F2 request; 0.5 Hz under Android `autoPoll` + 100 ms delayed post-ACK (`AudioControl.java:126`) | 12 B appended to 70 B `F2` frame; calls `audio_amp_state`, `audio_quiet_cause`. **5,649 instr marginal / 76 B wire measured** | Main loop (`poll_rx`→`command`→`send_diag`) |
| 27 | `audio_trace` | `audio.c:151-163`; `core.c:916-919` | on-demand `F4 09` (`MainActivity.java:842`) | up to 40 × 6 B + 9 B header = **249 B body / 255 B wire**; 249 B stack buffer `data[AUDIO_TRACE]`. **6,002 instr marginal measured** | Main loop |
| 28 | `audio_stats` | `audio.c:164-179`; `core.c:976-980` | on-demand `F4 0A` (`MainActivity.java:841`) | 34 B body / 40 B wire; `PACK` 5×16 + 4×8 counters. **3,455 instr marginal measured** | Main loop |
| 29 | `trial_tick` / `trial_report` | `board.c:828-842`; `trial.c:95-111`; `trial.h:13-20` | called 1 kHz; **1 flash word every `TRIAL_SLICE=15000 ms`** while counting and unproven (max 20 ticks / 300 s) | `claim()` scans 4 pages and optionally erases 1; `flash_program` with `flash_idle()` busy-wait | Main loop, gated on `!brd.wave_active` |
| 30 | `store_save` | `board.c:853-861`; `store.c:91-122`; `core.c:2355-2364` | `T_SAVE=2000 ms` after last edit; `T_SAVE_GAP=10000 ms` while driving; immediate when power down | `survey()` ≈424 flash word reads; 61 word programs (228 B `SHORT` record) up to 107 (412 B full); 1 × 512 B erase per ~4 saves; **20–40 ms CPU stall estimated (`core.c:907`, `board.c:218`)**, not reproduced by emulator | Main loop, gated on `!brd.wave_active`, no trial flash same tick, `core_can_save`, buzzer truncated after `MAX_BEEP_WAIT_MS=500` |
| 31 | `sleep_adc_sample` / `host_activity` | `board.c:492-534` | PA3 host arming 10 Hz for ≤4.8 s (48 samples); PA1 supply 1/15 Hz or 1/10 Hz | up to 2 × 48,000-iteration `ready_bits()` busy-waits (`board.c:267-270`) per conversion | Main loop, sleep only (audio inactive) |
| 32 | `stack_free` | `board.c:655-659,824` | 1 / 1,024 ms ≈ 0.98 Hz | scan `_ebss.._stack` for `0x5AFE5AFE` (≤754 words HEAD) | Main loop |
| 33 | IWDG feed | `board.c:822`, `232`, `299,703` | 1,000 Hz + every `flash_unlock()` | write `0xAAAA` to `IWDG(0)`; ~5 s timeout model | Main loop; also in `ready_bits` spin paths |
| 34 | Android `livePoll` | `MainActivity.java:112-136` | 250 ms (Power tab or `power.busy()`), else 1000 ms | `F0` + `F5 00`, plus `F2` + `F4 05` every 2 s when `autoPoll`; `power.tick()` may issue F6 polls | Android UI thread |
| 35 | Android `AudioControl` timers | `AudioControl.java:96-100,126` | 1600 ms request timeout; +100 ms delayed `F2` after ACK | one `F2` per acknowledged mute/amp/beep command | Android UI thread |
| 36 | Android `SerialLink` I/O | `SerialLink.java:334-340,357-393` | reader `bulkTransfer(in,512,150)` (~6.7 wakeups/s idle); writer 300 ms timeout, single-thread executor | `acc.toByteArray()` copy on every non-empty read (`:377`) | Android reader / `OpenFYT-Write` thread |

---

## 2. Resource usage from built artifacts

### 2.1 Flash / RAM measured now (HEAD rebuild) vs stale `build-m0`

`python3 target/n32g031/build.py /tmp/agent6-probe/build` (clang 23.1.0 `--target=arm-none-eabi -Oz` with `build.py:55-62` flags, LLD 19.0.1, `memory.ld`):

| Item | **HEAD rebuild (current)** | Stale `build-m0` (prior notes) | Source |
|---|---:|---:|---|
| `openfyt.bin` | **44,652 B** | 47,616 B | `/tmp/agent6-probe/build/openfyt.bin`, `build-m0/n32g031/openfyt.bin` |
| Release budget / margin | 48,128 B / **3,476 B** | 48,128 B / 512 B | `build.py:24` (`47*1024`) |
| `Stm32ud.bin` | 44,653 B | 47,617 B | `build.py:113-114` |
| `--without audio-log` | **43,176 B** (−1,476 B) | 46,540 B (−1,076 B) | `/tmp/agent6-probe/features-nolog/openfyt.bin`, agent5 §2.1 |
| ELF sections | `.vectors` 192, `.gap` 302, `.info` 320, `.text` 43,804, `.ARM.exidx` 16 | `.vectors` 192, `.gap` 319, `.info` 320, `.text` 46,768, `.ARM.exidx` 16 | `arm-none-eabi-size -A` |
| `.data` / `.bss` / `.noinit` | 0 / **5,144 B** / 28 B | 0 / 5,176 B / 28 B | `memory.ld:35-38` |
| `_ebss` / `_stack` | `0x20001418` / `0x20001FE0` | `0x20001438` / `0x20001FE0` | `arm-none-eabi-nm` |
| Stack space | **3,016 B** (assert ≥1,536 B) | 2,984 B | `memory.ld:6-7,39-40` |
| `Core` object (`.bss`) | **3,956 B** (`0xF74`) | 4,008 B (`0xFA8`) | `arm-none-eabi-nm -S` |
| `build-m0` largest symbols | `core_tick` 3,984 B, `board_main` 3,096 B, `command` 3,064 B, `outputs` 2,196 B, `power_command_f6` 1,760 B, `bus_process_frame` 1,496 B, `audio_record` 536 B, `audio_diag` 308 B, `audio_amp_state` 188 B, `audio_stats` 184 B, `audio_trace` 144 B, `audio_note` 128 B | — | `arm-none-eabi-nm -S --size-sort -t d build-m0/n32g031/openfyt.elf` |

**Struct sizes** (compiled `--target=arm-none-eabi -fshort-enums`, verified with `_Static_assert`, and by ELF `core` size):

| Struct | Size | Notes |
|---|---:|---|
| `AudioLog` | **288 B** | `trace_at[40]` 160 B + 12 B counters + `traced` 2 B + 5×16-bit counters 10 B + `trace_sig[40]` 40 B + `trace_val[40]` 40 B + `level[18]` 18 B + 2 B supply mins + 2 B flags |
| `Core` | **3,956 B** | contains `Settings set` 412 B at offset 868, `PowerState pm` 172 B at 696, `AudioLog audio` 288 B at 1280, `EventLog events[24]` 192 B at 1624, `rx[305]` at 1816, `tx[1024]` at 2121, `bus_rx[264]` at 3145, `bus_tx[512]` at 3409, `bus_end_bits[34]` at 3921 |
| `Settings`, `Policy`, `AudioOptions`, `PowerState`, `Outputs`, `Inputs`, `Health`, `EventLog` | 412 / 24 / 24 / 172 / 36 / 20 / 56 / 8 B | `core.h:18-38,48-59,96-126,138-176,191,220-250` |

**Stack headroom:** no heap (`malloc`/`free` absent from `target/n32g031/app/*.c`); all state static. Emulator stack high-water in this session:
- Idle after `rig.ready`: `stack_low=0x20001E00` → **480 B used** (`F0.stack_free` = 2520 B).
- Mixed host/CAN/audio-command/buzzer/save stress: `stack_low=0x20001D60` → **640 B used**.
- Full 40-entry `F4 09` trace reply: `stack_low=0x20001D50` → **656 B used**, dominated by `uint8_t data[AUDIO_TRACE]` = 249 B on the stack of `send_audio_trace` (`core.c:916-919`).
- Worst-case ≥ 2,360 B stack headroom remains vs 3,016 B space. **Unknown:** boot-time `import_stock()`/`agrees()` stack peak (`board.c:677` notes import needs most of the stack), and physical-silicon exception nesting.

`FEATURE_AUDIO_LOG=0` still reserves all 288 B of `AudioLog` inside `Core` (`core.h:332`, `parts.h:8-9` guarantees identical layout across feature builds); the 16 B `.bss` delta is static tables.

### 2.2 Measured CPU / instruction profile (Unicorn, read-only)

200 ms `PWR_RUN` idle window after `rig.ready`, `UC_HOOK_CODE` installed after fast-forward + `ctl_flush_tb()`, mapped to ELF symbols:

| Build | Instructions / 200 ms | Extrapolated instr/s | Ratio to 48 MHz clock (lower bound, 1 CPI) |
|---|---:|---:|---:|
| HEAD rebuild (44,652 B) | 807,161 | **4,035,805** | 0.084 instr/clock |
| Stale `build-m0` (47,616 B) | 719,451 | **3,597,255** (matches agent5's 3,595,034) | 0.075 instr/clock |

Per-function breakdown (HEAD, 200 ms idle; divide by 200 for instr/tick):

| Function | Instructions / 200 ms | instr/tick | Share |
|---|---:|---:|---:|
| `core_tick` | 121,800 | 609 | 15.1% |
| `outputs` | 81,000 | 405 | 10.0% |
| `core_pack` | 73,800 | 369 | 9.1% |
| `audio_record` | 69,000 | **345** | 8.5% |
| `pin` | 60,220 | 301 | 7.5% |
| `apply` | 46,000 | 230 | 5.7% (674 instr/tick by symbol-range probe over 1000 ticks) |
| `memcpy` | 33,000 | 165 | 4.1% (`c->in=*in` etc.) |
| `board_main`/`service_tick`/`poll_rx` | 27,800+23,200+19,000 | ~350 combined | 8.7% |
| `input_changes` | 27,400 | 137 | 3.4% |
| `sample` | 25,941 | 130 | 3.2% |
| `power_supply` | 24,200 | 121 | 3.0% |
| `audio_gain` | 17,200 | 86 | 2.1% |
| `settle` | 16,000 | 80 | 2.0% |
| `power_step` | 15,000 | 75 | 1.9% |
| `panel_keys` | 15,000 | 75 | 1.9% |
| `audio_up` | 14,400 | 72 | 1.8% |
| `idle` | 12,800 | 64 | 1.6% |
| `trial_tick` | 12,600 | 63 | 1.6% |
| `audio_reverse` | 9,000 | 45 | 1.1% |
| `power_account` | 8,800 | 44 | 1.1% |
| `audio_amp_state` | ~4,600 | 23 | 0.6% |

**Redundant audio computation per 1 ms tick:** `audio_up()` is evaluated 4–5×/tick (`core.c:2005,2057,2079`, `audio.c:43` via `audio_amp_state`, `audio.c:102`); `audio_reverse()` 3×/tick (`core.c:1997`, `audio.c:69,93`); `audio_amp_delay()` 2×/tick (`core.c:2089`, `audio.c:44`); `audio_gain()` once in `gain_step` (`core.c:1993`) plus repeated source-gain slot scan (`audio.c:24-25`); `PACK()` scans static `FIELD()` descriptor arrays twice per tick (`core.c:2002`→`outputs` indirectly? `audio.c:92` in `audio_record` = 18 fields) and 13–18 fields on each `F2`/`F4 0A` report. `outputs()` + `audio_record()` together account for ~750 instr/tick (~18.6% of idle). These are control-plane costs, not DSP load.

**Tick-to-tick jitter** (HEAD, 1,000 ms with 100 6-byte CAN frames/s + `F2` every 10 ms): min 3,992, median 4,032, p95 6,048, max 6,062, mean 4,808 instr/ms. No tick exceeded 6,062 instructions in this run; physical flash erase (20–40 ms) is the dominant unmodelled outlier.

**Diagnostic command marginal cost** (one command over 100 ms idle baseline, 4 repeated runs, identical results):

| Command | Marginal instr | Reply body / wire bytes @115200 | Emulator stack used |
|---|---:|---:|---:|
| `F0` health | 2,726 | 22 / 28 B (2.43 ms) | 480 B |
| `F4 0A` stats | 3,455 | 34 / 40 B (3.47 ms) | 480 B |
| `F2` diag (incl. `audio_diag`) | 5,649 | 70 / 76 B (6.60 ms) | 480 B |
| `F4 09` full 40-entry trace | 6,002 | 249 / 255 B (**22.13 ms**) | **656 B** |
| `F4 08` settings | 10,609 | 229 / 235 B (20.39 ms) | 480 B |

Read-only checks executed: `ctest -R 'n32g031-(core$|audio-compare|scenarios|board-audio|bench|features$|startup|power$)'` on `build-m0` → 7/8 pass, `n32g031-scenarios` fails on stale `build/openfyt-scenario`; fresh `/tmp` cmake `openfyt-scenario` + `scenario_test.py` → 9/9 pass. `audio_compare_test.py` 3/3 pass; `bench_test.py` ok.

---

## 3. Audio-path latency: deterministic vs accidental

### 3.1 Host state request → serial frame → MCU decision → GPIO edge

Measured in emulator with `machine.send(1, 0, 0x57)` (AMP ON, `01 00 57`), `rig.ready()` completes at t=8,499 ms:

| Stage | Anchor | Measured / modelled latency |
|---|---|---|
| Android USB bulk write to MCU | `SerialLink.java:334-340` (300 ms timeout, single writer) | **NOT OBSERVABLE — requires USB capture / Android device** |
| Host frame on wire (`88 55 00 03 01 00 57 <xor>`, 8 B) | `uart_setup` `u[2]=0x1A1` → 115,107 bps (`board.c:426`); `machine.frame` (`machine.py:43-48`) | **0.694 ms** modelled (8 × 10 / 115200); emulator injects bytes instantaneously |
| USART1 IDLE → `host_handler` → WFI wake | `board.c:122-129,908-914` | ≤1 main-loop pass; modelled <0.1 ms (ISR PRI 0) |
| DMA drain → `core_byte` → `parse` → `command` → `state_command` → `line_command` | `board.c:776-780`, `core.c:1284-1288,1259-1283,1185-1190,638-712,254-270` | ~1 ms main-loop pass for small valid frame (exact instruction count not isolated; see PERF-006 for pathological case) |
| 1 kHz tick quantization + `outputs` + `apply` GPIO write | `core.c:2326,2343`, `board.c:820-821,585-590` | ≤1 ms |
| **Deterministic pop-suppression wait** | `audio.c:28-32`, `core.c:2102`, `core_internal.h:21-22` | **MEASURED: PB13 high at t=12,500 ms = 6,501 ms from state announce `amp_at=6000` (`AMP_DELAY=6500`, `audio.h:7`); 4,001 ms from explicit `01 00 57` at t=8,499 due to `T_AMP_FREE=4500` early-host exception (`core.c:263`)** |
| Configured `amp_start_ds=150` (15,000 ms, max allowed by `audio.c:8-12`) | `F4 12`, `audio.c:28-32` | **MEASURED: PB13 high at t=21,000 ms = 6,000 + 15,000; ≈12,491 ms after `01 00 57`** |
| Configured `amp_start_ds=10` (1,000 ms) | same | **MEASURED: PB13 high 1 ms after `F4 12`** when `age(c,amp_at)=2500 ≥ 1000`; configured delay takes precedence over `T_AMP_FREE` |
| Host `F2` polling while amp off | `core.c:556-559`, `audio.c:52-56` | **MEASURED: 10 × `F2` over 1 s produced no PB13 edge and did not rearm `amp_at`** (confirms checklist item 05) |

`F4 09` 40-entry timeline cross-check: amp request `TRACE_AMP_REQUEST=32` at 8,499 ms; `TRACE_PB13=15` value `PIN_HIGH=1` at 12,500 ms — exact agreement with pin log.

### 3.2 Deterministic intentional delays (pop suppression — DO NOT "optimize" away)

| Constant / field | Value | Anchor | Purpose |
|---|---|---|---|
| `AMP_DELAY` | 6,500 ms | `audio.h:7`, `audio.c:31`, `core.c:2102` | stock amp wait from `amp_at` (state request) to PB13 |
| `T_AMP_FREE` | 4,500 ms | `core_internal.h:22`, `core.c:263` | early explicit ON exception when host boots early |
| `T_MUTE_PIN` | 10,055 ms | `core_internal.h:21`, `core.c:2106-2110` | PA13 leaves SWD/debug window then asserts startup mute (`QUIET_START`) |
| `T_SOUND` / `T_SOUND_BACK` / `T_SOUND_REVERSE` | 3,000 / 3,900 / 900 ms | `core_internal.h:21-22`, `core.c:553,2100,2250` | startup/dip/reverse sound release |
| `T_UNMUTE` / `policy.unmute_lag_ds*100` | 900 ms default / 0..1500 ms | `core_internal.h:29`, `core.c:2062-2064,572` | unmute lag from `c->mute_at` |
| `T_TEMP_MUTE` / `T_TEMP_SOUND` | 2,900 / 2,050 ms | `core_internal.h:29`, `core.c:601-605` | `01 AA 71` temporary silence |
| `T_AMP_OFF` / `amp_hold` | 90 ms / ≥max(`mute_lead_ds*100`, `amp_off_ds*100`, least) | `core_internal.h:22`, `core.c:1968-1972,2035-2042` | mute-before-amp-off hold |
| `audio_amp_rest` / `amp_rest_ds*100` | 0..15,000 ms | `audio.c:33-38`, `core.h:53` | minimum amp-off rest |
| `policy.amp_on_ds*100` / `amp_off_ds*100` | 0..1,500 ms | `core.h:31-32`, `core.c:2035,2058` | warm-up unmute delay / pop-free amp-off delay |
| `gain_mute_10ms*10` / `source_mute_10ms*10` | 0..500 / 0..1,000 ms | `core.h:51-52`, `core.c:1992-2001,622` | PB6 mute around gain/source change |
| `reverse_lag_ds*100` | 0..15,000 ms | `core.h:56`, `core.c:2046-2047` | extended reverse mute |
| `T_RADIO` / `T_RADIO_MUTE` / `T_RADIO_NEXT` | 112 / 1,910 / 910 ms | `core_internal.h:30-31`, `core.c:612,621,2069` | idle-source transitions |
| `T_LOW` / `T_OK` / `T_CRANK_HOLD` / `T_GLITCH` | 500 / 1,200 / 300 / 5 ms | `core_internal.h:32-33`, `power_mgr.c:249-252` | supply dip ride-through |

### 3.3 Accidental overhead / jitter sources (candidates for optimization)

1. **Flash write stalls (largest):** `store_save()` and `trial_tick()` execute synchronously in `service_tick` (`board.c:828-861`); `flash_idle()` up to 4,000,000 polls (`board.c:219-222`), estimated 20–40 ms per page erase (`core.c:907`, `board.c:218`, `image_test.py:192-207` models 30 ms). Every `flash_program` kicks IWDG (`board.c:232`). During this stall `core_tick`/`apply`/`poll_rx` do not run → up to 40 ms added latency to a host→GPIO edge, plus CAN RX DMA ring risk (512 B = 133 ms at 38400 bps but only 5.6 ms at 921600 bps, whereas drain cap is 64 B/tick = 64 kB/s, `board.c:804`). Gating already avoids IR (`!brd.wave_active`), trial same-tick writes, low supply, and truncates the buzzer after 500 ms (`board.c:853-855`).
2. **PA14 SWCLK→USART2_TX switch:** `bus_tx_pin_enable()` busy-waits up to 15 ms ticks for USART2 TC (`board.c:565-576`); normally one-time at boot (`brd.pa14_tx` cached).
3. **Unbounded host RX parse worst case:** `poll_rx` drains the entire 512 B host DMA ring in one pass (`board.c:776-780`), and `core_byte` calls `parse()` per byte (`core.c:1284-1288`), which tries every start offset in `c->rx[0..305)` and XOR-checks up to `FRAME_MAX=300` bytes per candidate (`core.c:1259-1283`). A hostile/corrupted stream of `88 55` prefixes can push per-byte work toward O(300²) ≈ 90,000 byte ops → multi-ms control-loop stalls. `core_tick` also shifts `c->rx` on `T_FRAME=100 ms` timeout (`core.c:2328-2333`). No such malformed-stream timing benchmark exists.
4. **1 kHz unconditional GPIO/PWM rewrite:** `apply()` executes 12 `pin()` calls + 4 PWM compares each millisecond even when outputs are unchanged (§2.2: `pin` 301 instr/tick, `apply` 230–674 instr/tick).
5. **Report generation link occupancy:** `F4 09` full trace occupies the 115200 link for **22.13 ms** (255 B); `c->tx[1024]` drops a whole frame if insufficient room (`core.c:100-101`), so 4 full trace frames can be queued before the 5th is dropped. `F2` at 0.5 Hz under `autoPoll` + 100 ms delayed post-ACK adds 76 B (6.60 ms) each.
6. **Android transaction latency:** `AudioControl` 1600 ms timeout, 100 ms post-ACK `F2`, `MainActivity` 2500 ms write timeout, `SerialLink` reader 150 ms / writer 300 ms bulkTransfer; USB transfer time itself is **not observable** without a live device.
7. **Shared TIM6 timer:** 4 kHz ISR while buzzer/IR active (`board.c:153-169`), PRI 2; `docs/audio-board-validation.md:24` requires bench proof that saves do not stretch buzzer high half-cycles. IR has priority and resumes only the outstanding beep interval.

### 3.4 The 40-entry ms audio timeline, buffer copies, wrap arithmetic

- **Structure:** `AudioLog` (`core.h:202-211`), `TRACE_MAX=40` (`core.h:195`), `TRACE_SIGNALS=18` (`core.h:196-201`). `audio_note(c, sig, val)` writes `{trace_at[slot]=c->now, trace_sig[slot], trace_val[slot]}` where `slot=a->traced % TRACE_MAX` (`audio.c:65-72`).
- **It is a change log, not a 40 ms PCM/waveform window.** `audio_record()` calls `PACK(c,now,signals)` over 18 `Core` fields plus `audio_reverse`, `audio_quiet_cause`, `audio_amp_state`, and only calls `audio_note()` when `!primed || now[i]!=a->level[i]` (`audio.c:117-120`). In steady state 40 entries can span seconds/minutes; under 1 kHz toggles they span ≥40 ms.
- **Wrap:** `if(++a->traced>=60000u) a->traced=(uint16_t)(a->traced-TRACE_MAX*1000u)` (`audio.c:71`) → 60000 wraps to 20000; because `TRACE_MAX*1000 = 40000` is a multiple of 40, slot phase is preserved. `audio_trace()` uses `count=min(traced,40)`, `slot=(traced-count)%TRACE_MAX` (`audio.c:153-161`). `core_test.c:1139-1142` tests the 59995→60000 wrap explicitly.
- **Timestamp modular arithmetic:** `core_age(c,since) = c->now-since` (`core.h:343`, unsigned 32-bit), `left()` in `audio.c:5` uses `(int32_t)(until-c->now)>0` — both tolerate the 2³² ms (49.71-day) rollover for ages < 2³¹ ms (24.85 days). `hold_ages()` (`core.c:2176-2195`) clamps 35 long-lived timestamps, including `muted_at`, `amp_at`, `amp_on_at`, whenever `age>0x40000000` (every 1,048,576 ms ≈17.5 min). `audio_stats()` reports `a->amp_ms/1000`, `core_age(c,a->muted_at)`, `a->longest_mute`, and `core_age(c,c->amp_on_at)` (`audio.c:174-177`); saturating 16-bit counters use `core_sat_inc16` (`core.c:114`).
- **Buffer allocation/copies:** **zero dynamic allocation** on MCU; no `malloc`/`free`. Static buffers: `c->rx[305]` (host parser), `c->tx[1024]` (host TX ring), `c->bus_rx[264]`, `c->bus_tx[512]`, `c->bus_end_bits[34]`, `image_scratch[1024]` split into `rx[512]` (USART1 DMA CH5) + `bus[512]` (USART2 DMA CH4), `adc[10]` (40 B), `AudioLog` 288 B inside `Core`. `send_diag` uses a 69 B stack buffer `d[58+AUDIO_DIAG-1]` (`core.c:876`); `send_audio_trace` uses 249 B `data[AUDIO_TRACE]` (`core.c:917`); `send_blackbox` uses 156 B `buf[12+EVENTS_MAX*6]` (`core.c:886`); `announce` uses 36 B `modes[36]` (`core.c:515`). Android `SerialLink.java:377` copies the whole `ByteArrayOutputStream` on each USB bulk read.
- **Underruns/overruns:** **no PCM audio buffers exist**, so audio-sample underrun/overrun is inapplicable. Control-path overruns are instrumented: `brd.bus_ovf`, `h->uart_ovf`, `h->bus_ore/fe/ne`, `bus_rx_dropped`, `bus_tx_dropped`, `c->dropped`, `brd.bus_dma_hwm`, `F0.stack_free` (`core.h:164-176`, `core.c:770-780`, `board.c:741-746`).
- **Lock contention:** `core.out` (audio GPIO decisions) is written only in main-loop context; TIM6 ISR reads only `brd.wave_*`. Volatile ISR/shared fields (`brd.ticks`, `brd.host_idle`, `brd.bus_idle`, `brd.bus_dma_wraps`, `brd.wave_active/beep`, `core.bus_head/tail`, `core.baud_hold`, `core.baud_mark/next`) are protected by brief `IRQ_DISABLE()/IRQ_ENABLE()` critical sections in `board.c:631-634,748-756,757-763,783-792,878-883,899-906,910-914` and single-byte/halfword atomic reads. `apply()` writes `brd.wave_beep`/`brd.wave_active` without a critical section (`board.c:640-653`), relying on byte-atomicity and explicit high-half-cycle handling (`board.c:641`, `docs/audio-board-validation.md:23`); no PCM data can be lost from this.
- **Scheduling jitter / redundant stages:** see §3.3 items 1–5. `core_saved()` resets `bus_last` and `bus_at` to `c->now` to avoid treating in-flight CAN bytes as truncated across a flash stall (`core.c:905-909`).

---

## 4. Mission metric table

No numbers are fabricated. "Baseline" states what this working tree actually shows; "Potential Target" is a defensible engineering target or "TBD"; "Measurement status" is `measured`, `modelled`, or `not observable — requires X`.

| Metric | Baseline | Potential Target | Measurement status |
|---|---|---|---|
| **Audio pipeline latency** (host request → audible output) | Control-plane only: 0.694 ms 8-frame wire + ≤~2 ms MCU parse/tick/GPIO (modelled); deterministic 6,500 ms `AMP_DELAY` or configured `amp_start_ds` (100..15,000 ms). End-to-end acoustic latency unknown. | Preserve exact pop-free control sequencing; set numeric acoustic target only after DSP-003 bench | **modelled** for MCU control path; **not observable — requires time-aligned scope + analog output loopback per `docs/audio-board-validation.md`** for acoustic latency |
| **DSP processing load** | **0 instructions** on N32G031 (no PCM/DSP code, no I2S/TDM/codec bus; `audio.c` control logic only) | **0** (native MCU DSP infeasible; see `agent1-dsp-architecture.md`) | **measured** (source + ELF symbol/string inventory) |
| **CPU** | HEAD emulator idle **4,035,805 instr/s** (0.084 instr/clock @48 MHz, 1-CPI lower bound); stale `build-m0` 3,597,255 instr/s; `PWR_SLEEP` 1,251,258 instr/s @8 MHz (agent5). `audio_record` 345, `outputs` 405, `apply` 230–674 instr/tick. | Reduce steady-state idle by ~600–900 instr/ms via PERF-002/003 (est. 15–22% of idle); no real-time deadline change | **measured** in emulator (instruction counts only); **not observable — requires GPIO toggle + cycle counter / bench current** for silicon CPI and load % |
| **RAM** | `.bss` **5,144 B** + `.noinit` 28 B; `Core` 3,956 B; `AudioLog` **288 B**; stack space 3,016 B (assert ≥1,536 B); emulator high-water **656 B** on full `F4 09` trace | Keep ≥1,536 B stack headroom; cut `F4 09` stack by ~200 B (PERF-004) | **measured** (ELF/map/struct `_Static_assert`/emulator SP); boot `import_stock()` peak and silicon stack not measured |
| **Buffer size** | No PCM buffers. Control: `c->rx[305]`, `c->tx[1024]`, `c->bus_rx[264]`, `c->bus_tx[512]`, `c->bus_end_bits[34]`, `rx[512]`+`bus[512]` in `image_scratch[1024]`, `AudioLog` 288 B holding 40 × (4+1+1) B entries | Unchanged (no PCM path) | **measured** (`core.h:10,195,202-211`, `board.c:28,62-65`) |
| **SRC overhead** | **None on MCU** — no sample-rate conversion, no audio samples, no codec interface. Upstream Android/codec SRC unknown. | 0 on MCU | **not observable — requires DSP-001 codec/DSP discovery + Android audio HAL / `com.syu.ms` inspection** for any upstream SRC |
| **Underruns** | **Inapplicable** (no PCM buffers/DMA). Control-path ring overflows are modeled risks: CAN RX drain cap 64 B/tick = 64 kB/s vs `baud_ok()` up to 921,600 bps (92.16 kB/s), `board.c:804`; `brd.bus_ovf`/`uart_ovf` counters exist. | 0 control-path buffer losses across all supported bauds | **not observable — requires X** for PCM underruns (no PCM path exists); **measured/modelled** for UART/CAN ring counters |
| **Startup time** (`PWR_OFF→PWR_RUN`, cold) | 200 + 1,000 + 800 = **2,000 ms** model constant + boot flash surveys (`core_internal.h:19-23`, `power_mgr.c:462-468`); +85 ms to first power-key release | TBD (preserve stock timing) | **modelled** — **requires timestamped `PB14`/`PB3`/`PB15` scope capture** |
| **Amp startup time** | **Measured in emulator:** 6,500 ms from state announce (`amp_at`) to PB13; 4,001 ms from explicit `01 00 57` under early-host exception; `amp_start_ds=150` → 12,501 ms from request; `amp_start_ds=10` → 1 ms when `amp_at` age ≥ delay. Add 0.694 ms wire + ≤2 ms MCU on real link. | Preserve deterministic stock `AMP_DELAY=6500` and configured delays; no reduction without pop bench | **measured (emulator GPIO/timeline)** for MCU decision; **not observable — requires scope on amplifier output** for physical amp turn-on/transient |
| **DSP init time** | **No DSP init on MCU**; external codec/DSP identity and init sequence unknown (`docs/audio-checklist.md:67`) | N/A on MCU; TBD after discovery | **not observable — requires DSP-001 codec/DSP identification and vendor control map** |
| **Dropout frequency** | **No acoustic measurement.** Emulator stress runs had 0 watchdog resets and 0 failures; physical pops/dropouts unmeasured. | 0 audible drops/pops across `docs/audio-board-validation.md` §15–25 and `core_test.c audio_soak` | **not observable — requires bench audio loopback + long soak with stock baseline** (`docs/audio-board-validation.md`, `REL-010`) |

---

## 5. Proposals PERF-001 .. PERF-007

All proposals are **read-only recommendations**. None modifies production files in this audit. Each preserves the 1 kHz control tick, IWDG feed, pop-suppression timing, and stock wire/GPIO contracts. Fields follow the full register-field contract (`Tier/Priority/Category`, `Maps from`, `Current implementation`, `Problem`, `Evidence`, `Register / config fields`, `Proposed improvement`, `Expected benefit`, `Performance impact`, `Compatibility risk`, `Complexity / Risk`, `Dependencies`, `Verification`).

### PERF-001 — Re-baseline flash/RAM/CPU metrics from HEAD and retire stale scratch artifacts
| Field | Detail |
|---|---|
| Tier / Priority / Category | **A — safe, verifiable** / P1 / Measurement integrity |
| Maps from | Mission metric table; `docs/audit/notes/agent5-perf.md` §2; `docs/audit/2026-12-28/07-baseline-performance.md` lines 20–23 |
| Current implementation | Prior notes and `build-m0/n32g031/*` (47,616 B, `.bss` 5,176, `Core` 4,008, 3.595 M instr/s) predate commit `f19354f`. HEAD rebuild: **44,652 B, `.bss` 5,144, `Core` 3,956, 4.036 M instr/s**. `build/openfyt-scenario` fails `scenarios/audio.txt`. |
| Problem | Size headroom is understated by ~2,964 B and CPU budget by ~0.44 M instr/s; stale scenario binary produces false failures; decisions on adding audio features would be based on wrong margins. |
| Evidence | `/tmp/agent6-probe/build/openfyt.bin` + `arm-none-eabi-size -A`; `build-m0/n32g031/openfyt.map`; `ctest -R n32g031-scenarios` (fail) vs fresh cmake `scenario_test.py` (9/9 pass); `build.py:24` |
| Register / config fields | **No MMIO register change.** Build constants: `BASE/LIMIT=0x08002000/0x0800E000`, `BUDGET=47*1024` (`build.py:21-24`), `ROM LENGTH=48K`, `RAM LENGTH=8K-32`, `KEEP 32 B`, stack assert ≥1,536 B (`memory.ld:5-7,40`), `FEATURE_AUDIO_LOG` (`parts.h:22-24`) |
| Proposed improvement | Rebuild all baseline numbers from HEAD (Clang and GCC, default, `--settings`, `--without audio-log`); record ELF section/symbol sizes and emulator instruction rates; rebuild or delete stale `build-m0`/`build` scratch dirs; add a CI size check on HEAD default + example-settings variants. Documentation/CI only. |
| Expected benefit | Truthful 3,476 B flash margin and CPU baseline; eliminates false scenario failures; safe headroom gate for any later audio work. |
| Performance impact | None on MCU; +2 build variants in CI. |
| Compatibility risk | **Low** (documentation/CI only; `BUDGET` unchanged). |
| Complexity / Risk | Low / Low. |
| Dependencies | None. |
| Verification | `python3 target/n32g031/build.py <scratch>` → 44,652 B; `arm-none-eabi-size -A`; fresh `ctest` all audio-related tests pass; `scenario_test.py` 9 files. |

### PERF-002 — Shadow cached GPIO/PWM state in `apply()` with audio-pin ordering invariants
| Field | Detail |
|---|---|
| Tier / Priority / Category | **B — needs bench validation** / P2 / 1 kHz loop efficiency |
| Maps from | `agent5-perf.md` PERF-02; mission CPU/tick jitter |
| Current implementation | `apply()` (`board.c:577-654`) runs 1 kHz: 10 `pin()` + `gain_pins()` + `pin(PA13)` + `bus_tx_pin_enable()` + 4 `duty_of()` + 4 PWM compares (`TIM3(0x34/0x38)`, `TIM8(0x34/0x38)`). Measured `pin` 301 instr/tick, `apply` 230–674 instr/tick. |
| Problem | ~12 `pin()` reads of `GPIOx.MODER` and 4 PWM writes every ms when outputs are unchanged, adding ~600–900 instr/ms of avoidable work. |
| Evidence | `board.c:68-90,577-654`; `arm-none-eabi-nm`/`UC_HOOK_CODE` profile §2.2; `board_audio_test.py:75-99` (gain pair ordering) |
| Register / config fields | **No new MMIO registers; no change to written values or ordering.** Shadow covers `Outputs` fields in `apply.map` (`board.c:578-583`), `gain0/gain1` → `GPIOF.MODER/BSRR` (`board.c:81-90`), `mute` → `PA13`, `sleep/supply` dark state → `GPIOA.BSRR/MODER` (`board.c:600-611`), `backlight`/`color[0..2]` → `TIM3(0x34/0x38)`, `TIM8(0x34/0x38)` (`board.c:619-620`). Keep `bus_tx_pin_enable()` PA14 AFIO (`board.c:565-576`), `IWDG(0)`, and 1 kHz `core_tick` unchanged. Invalidate shadow on `speed_up()`/`slow_down()` (`board.c:445-472`) and `pins_setup()` (`board.c:345`). |
| Proposed improvement | Keep a per-output shadow of desired `Pin` and PWM compare values; call `pin()`/`gain_pins()` and PWM register writes only on change; keep audio sequencing ordering intact (`PA13` mute before `PB6` unmute, `PF0/PF1` preloaded in BSRR then mode-switched together). Never skip PA13 first-drive at `T_MUTE_PIN=10055` or sleep-release transitions. |
| Expected benefit | ~600–900 fewer instructions/ms in steady state; lower APB traffic; no change to pop-suppression delays. |
| Performance impact | Modelled −15–22% of idle instruction rate (verify by emulator hook); estimated +40–150 B flash, well inside HEAD's 3,476 B margin (measure before/after). |
| Compatibility risk | **Medium** — GPIO sequencing is pop-sensitive (`1↔2` gain skew, PA13 debug window, PA14 SWCLK window); any shadow mismatch can leave a pin in the wrong mode. |
| Complexity / Risk | Medium / Medium. |
| Dependencies | PERF-001 (accurate size baseline). |
| Verification | `board_audio_test.py` all 3 checks (gains 16 transitions, handovers, buzzer); `scenario_test.py` 9 files; `compare.py` stock pin parity; emulator `UC_HOOK_CODE` idle delta; `F0.stack_free`; `arm-none-eabi-size` delta. |

### PERF-003 — Compute shared audio predicates once per tick instead of 4–5 times
| Field | Detail |
|---|---|
| Tier / Priority / Category | **A — safe, verifiable** / P2 / Redundant processing |
| Maps from | Mission redundant-processing scope; `audio.c:14-57,79-122`; `core.c:2002-2137` |
| Current implementation | Per 1 ms tick: `audio_up()` 4–5× (72 instr/tick for the helper alone), `audio_reverse()` 3× (45 instr/tick), `audio_amp_delay()` 2×, `audio_gain()` via `gain_step` (86 instr/tick), `audio_amp_state()` 1×; `audio_record()` 345 instr/tick + `outputs()` 405 instr/tick. |
| Problem | Repeated evaluation of identical predicates from the same `Core` snapshot increases 1 kHz control-loop cost with no behavioral benefit. |
| Evidence | `core.c:1994,1997,2057,2079,2089,2353`; `audio.c:43,44,69,77,93,102,126`; `UC_HOOK_CODE` profile §2.2 |
| Register / config fields | **No MMIO register change.** Reads `Core.power`, `.acc`, `.low`, `.soft`, `.soft_at`, `.reboot`, `pm.rap_keep_on` inputs, `c->reverse`, `c->can_reverse`, `veh_host_flags&VEH_REVERSE`, `Policy.flags`, `Policy.amp_on_ds/amp_off_ds`, `AudioOptions.amp_start_ds/amp_warm_ds/amp_rest_ds`, `c->amp_at/on_at/off_at/due`. Outputs: `c->out.unmute`, `c->out.amp`, `c->mute_reason`, `c->mute_more`, `c->gain_now`, `AudioLog` unchanged; `F2` bytes 58..69 and `F4 09/0A` layouts unchanged. |
| Proposed improvement | Pass per-tick `bool up`, `bool rev`, and computed `uint8_t amp_state`/`uint32_t amp_remaining` from `core_tick` into `outputs()` and `audio_record()` (keep `APART` on both so their stack frames do not merge — `core_internal.h:6-14`), or cache the 2–3 scalars in `Core` if register pressure grows. Keep `audio_amp_state()` and `audio_amp_delay()` APIs for `audio_diag()`/`line_command()` where the tick snapshot is unavailable. |
| Expected benefit | Removes ~150–250 instr/tick of redundant helper calls (modelled ~4–6% of idle) with zero wire/pin behavior change. |
| Performance impact | Modelled −150–250 instr/tick; ≤8 B RAM if cached in `Core`; flash change expected near zero or negative (measure). |
| Compatibility risk | **Low** — pure refactoring if predicates are strictly derived from `Core` at the same tick; must not alter evaluation order relative to `amp_drive()`/`outputs()` side effects. |
| Complexity / Risk | Low–Medium / Low. |
| Dependencies | None; coordinate with `agent2` AMP-001 / `agent7` REL-004 if `audio_amp_state()` is also unified. |
| Verification | `n32g031-core-tests` (`audio_state`, `audio_boundaries`, `audio_history`, `audio_regressions`, `audio_soak`), `audio_compare_test.py`, `scenario_test.py`, `board_audio_test.py`, emulator instruction profile before/after. |

### PERF-004 — Stream `F4 09` audio trace into the TX ring without a 249 B stack buffer and rate-limit bursts
| Field | Detail |
|---|---|
| Tier / Priority / Category | **A — safe, verifiable** / P3 / Stack + link occupancy |
| Maps from | Mission buffer/copy/jitter scope; `core.c:916-919,99-110`; `audio.c:151-163` |
| Current implementation | `send_audio_trace()` declares `uint8_t data[AUDIO_TRACE]` (249 B) on stack and copies all 40 × 6 B entries into it before `send()`; full 255 B frame takes **22.13 ms** on 115200 8N1; `F2` diag (76 B, 6.60 ms) is sent 0.5 Hz under `autoPoll` plus 100 ms after each `AudioControl` ACK. Emulator stack high-water **656 B** on full trace. |
| Problem | 249 B stack peak in an 8 KiB SRAM MCU, ~6,002 instr marginal, and 22 ms link occupancy per manual trace; back-to-back `F4 09` requests can fill `c->tx[1024]` (4 full frames) and trigger whole-frame drops in `send_prefixed()`. |
| Evidence | `audio.h:22`, `core.h:10,195`, `core.c:99-110,916-919,974-980`, `AudioControl.java:96-100,126`, `MainActivity.java:838-845`, emulator stack/cost measurements §2.2 |
| Register / config fields | **No MMIO register change.** `TX_SIZE=1024`, `AUDIO_TRACE=249`, `TRACE_MAX=40`, `AUDIO_DIAG=12`, `core.tx_head/tx_tail`, `core.audio.traced/trace_at[40]/trace_sig[40]/trace_val[40]`, `send_prefixed()` check `TX_SIZE-used < total`. Wire layout of `F4 09` (9+6×count body) and `F2` (70 B) **unchanged**. |
| Proposed improvement | Build `F4 09` directly into `c->tx` through a bounded `send_prefixed` streaming helper (≤32 B stack scratch), keeping the identical bytes/XOR check and atomic whole-frame admission; optionally rate-limit `F4 09` to ≥30 ms between admissions (Android only sends it on manual refresh/audio read, so already low rate). Do **not** change `TRACE_MAX`, wrap logic, or frame layout. |
| Expected benefit | ~200 B lower worst-case stack high-water (656 B → ~456 B modelled), no change to amp/mute deadlines or `F4 09` decoder compatibility. |
| Performance impact | Neutral/slightly lower instruction count (one copy pass removed); link occupancy unchanged per request, burst drops reduced. |
| Compatibility risk | **Low** — preserves exact wire bytes; risk is TX-ring cursor/XOR handling, covered by existing tests. |
| Complexity / Risk | Low–Medium / Low. |
| Dependencies | None. |
| Verification | `core_test.c audio_history` (incl. 59995 wrap), `CompanionTests.java:226` decoded `F4 09` prefix lengths, emulator `stack_low` comparison before/after, `F4 09` byte-for-byte capture parity. |

### PERF-005 — Bound main-loop flash stalls around audio transitions
| Field | Detail |
|---|---|
| Tier / Priority / Category | **C — hardware-gated** / P1 for latency bound / Real-time isolation |
| Maps from | `agent5-perf.md` PERF-03; `agent7` REL-002/REL-010; `docs/audio-board-validation.md:24` |
| Current implementation | `store_save()` (`board.c:853-861`) and `trial_tick()` (`:828-842`) run synchronously in `service_tick`; `flash_program`/`flash_erase` (`:242-261`) busy-wait `flash_idle()` up to 4,000,000 polls, estimated 20–40 ms per erase (`core.c:907`, `board.c:218`). Gated on `!brd.wave_active`, no same-tick trial write, `core_can_save()`, buzzer truncated after `MAX_BEEP_WAIT_MS=500`. |
| Problem | Single flash erase can block `core_tick`/`apply`/`poll_rx` for ~20–40 ms on silicon (unmodelled in `machine.py`), adding up to 40 ms to a host→GPIO audio edge and risking CAN DMA overflow at high baud. |
| Evidence | `board.c:219-261,828-861`, `store.c:91-122`, `core.c:905-914,2355-2364`, `trial.c:95-111`, `docs/audio-board-validation.md:24`, `board_audio_test.py:102-140` |
| Register / config fields | `FLASHC(0xC)` busy/result bits, `FLASHC(0x4)` CTRL, `PWR(4)&4` PVD (`board.c:237-261`), `IWDG(0)=0xAAAA` (`board.c:232,822`), `brd.save_pending`, `brd.save_since`, `brd.flash_writes`, `brd.wave_active/wave_beep`, `MAX_BEEP_WAIT_MS=500`, `T_SAVE=2000`, `T_SAVE_GAP=10000`, `core.out.save`, `core.dirty`, `core.saved_at`; no changes to `store.c` record/CRC/magic layout (`store.h`, `docs/storage.md`). |
| Proposed improvement | **Step 1 (bench, no firmware change):** measure actual erase/program duration and current on the target board (`docs/audio-board-validation.md:24`) and verify the ≤500 ms beep deferral. **Step 2 (only if measured stall threatens control deadlines):** slice `store_save()` word programs across 1 kHz ticks with a `save_in_progress` state, IWDG kick per tick, `!brd.wave_active`/audio-transition quiescence, and a strict completion deadline; keep `handover()` immediate save and all-or-nothing CRC/magic commit order. Never move flash programming into an ISR. |
| Expected benefit | Worst-case audio-control latency from a settings save bounded to ≤1 ms tick (if sliced) without altering pop-suppression timing; reduced CAN overflow window. |
| Performance impact | No steady-state cost; +small state machine in `board.c`/`store.c` (size headroom 3,476 B HEAD); IWDG safety preserved. |
| Compatibility risk | **Medium–High** — power-fail atomicity, trial writes, IR/buzzer contention; `core_saved()` CAN timestamp masking must be retained. |
| Complexity / Risk | High / Medium–High. |
| Dependencies | Bench flash timing measurement; `agent5` PERF-03 evaluation; `agent7` REL-002. |
| Verification | Power-cut injection at every flash op (`core_test.c:181-270`, `image_test.py:75-98,167-189,192-207`), `board_audio_test.py buzzer()`, `docs/audio-board-validation.md:24` flash-alignment bench, `trial_test.py`. |

### PERF-006 — Hard upper bound on host `parse()` and RX-drain work per tick
| Field | Detail |
|---|---|
| Tier / Priority / Category | **B — needs validation** / P2 / Jitter bound |
| Maps from | `agent7` REL-014; mission scheduling jitter |
| Current implementation | `poll_rx()` drains the whole 512 B host DMA ring in one pass (`board.c:776-780`); `core_byte()` calls `parse(c)` on every byte (`core.c:1284-1288`), which scans every start offset in `c->rx[0..305)` and XOR-checks up to `FRAME_MAX=300` bytes per candidate (`core.c:1259-1283`); `core_tick()` shifts `c->rx` on `T_FRAME=100 ms` timeout (`core.c:2328-2333`). |
| Problem | Malformed `88 55`-heavy host traffic can drive per-byte parse toward O(300²) ≈ 90,000 byte operations, stalling the 1 kHz control tick and delaying audio GPIO edges; no per-tick execution budget exists. |
| Evidence | `board.c:776-780`, `core.c:1259-1288,2328-2333`, `core.h:10` (`FRAME_MAX=300`, `TX_SIZE=1024`), `board.c:28` (`RX_SIZE=512`) |
| Register / config fields | **No MMIO register change.** `USART1(0x0)` SR/DR, `DMA(0x58/0x48/0x4)` CH5 config/TXNUM/IFCR, `brd.rx_at`, `core.rx[305]`, `core.rx_length`, `core.rx_at`, `T_FRAME=100`, `parse()` `r[0]==0x88 && r[1]==0x55` framing and XOR checksum. Stock frame format and `command()` dispatch unchanged. |
| Proposed improvement | Cap cumulative parse candidate checks per arriving byte (e.g. stop scanning after a bounded number of candidates or keep a small bitset of `0x88` start positions), and cap host DMA drain per tick with carry-over to the next tick; preserve recovery of a valid frame embedded after corruption (`core_test.c` negative tests, `tests/compare.py`). |
| Expected benefit | Deterministic upper bound on 1 kHz tick jitter under malformed host traffic; no effect on valid stock frames or pop-suppression timing. |
| Performance impact | Small code/state increase (verify against 3,476 B HEAD margin); worst-case tick time reduced from unbounded to a declared constant. |
| Compatibility risk | **Medium** — frame resynchronization after corruption is timing-sensitive; must not drop or reorder valid frames. |
| Complexity / Risk | Medium / Medium. |
| Dependencies | Fuzz harness for `0x88 0x55` floods; coordinate with `agent7` REL-014. |
| Verification | Emulator worst-case bytes/tick and max instr/ms before/after; `core_test.c` all host-frame negative tests; `tests/compare.py` stock traffic parity; `tests/bus_test.py`. |

### PERF-007 — Execute audio control-to-GPIO and acoustic latency bench (gating measurement proposal)
| Field | Detail |
|---|---|
| Tier / Priority / Category | **A — measurement only** / P0 for closing the metric table / Bench validation |
| Maps from | Mission metric table; `agent1` DSP-003; `agent7` REL-010; `docs/audio-board-validation.md` |
| Current implementation | No physical measurement exists: `board.c:1-3`, `machine.py:3-7`, `docs/power-bench-validation.md:3`, `docs/audio-board-validation.md:3`, `docs/single-unit-runbook.md:34,185,194`. Emulator injects host bytes instantaneously and models no USB, analog, codec, amplifier or physical erase latency. |
| Problem | Cannot separate deterministic pop-suppression delays from accidental overhead, nor fill "Audio pipeline latency", "amp startup time", "DSP init time", "dropout frequency", "SRC overhead" with measured values. |
| Evidence | `docs/audio-board-validation.md:15-25`, `docs/single-unit-runbook.md`, `docs/audio-checklist.md:31,64-67`, `agent1-dsp-architecture.md` §8–11 |
| Register / config fields | Capture channels: `USART1` TX/RX @115200 8N1, `PB6` (unmute), `PA13` (mute/SWDIO), `PB13` (amp enable), `PF0/PF1` (gain), `PA12` (buzzer), `PA11` (IR), `PB14/B3/B15` (host power), supply ADC PA1, analog speaker output. Correlate with `F4 09` 40-entry timeline, `F4 0A` counters, `F2` bytes 58..69, `F0.stack_free`/`saves`. Config fields recorded: `Policy` (24 B), `AudioOptions` (24 B), `PowerPolicy` (36 B), `Settings` (412 B), image version `image_version`/`image_id`. |
| Proposed improvement | Run `docs/audio-board-validation.md` §15–25 with a common time reference and stock baseline (cold start, sleep/wake, amp sequence, gain/source mutes, shared timer, flash interference), plus a USB-UART capture of `01 00 57`→`01 00 56 01` ACK→PB13 and analog output; repeat ≥3× per configuration and record outliers. Combine with `DSP-001` codec/DSP discovery. No firmware change. |
| Expected benefit | Converts modelled latency rows in §4 into measured numbers; validates that pop-free GPIO timing matches the analog output; gates PERF-002/005 and any future DSP proposal. |
| Performance impact | Zero on target. |
| Compatibility risk | **Low** (bench only; follow single-unit runbook and never drive unknown/shared pins). |
| Complexity / Risk | Medium / Low. |
| Dependencies | Physical L7870 unit, isolated bench fixture, scope/logic analyzer, SWD backup, stock baseline. |
| Verification | Signed bench record with raw traces, firmware/policy identifiers, and completed metric table; `docs/audio-checklist.md:31` closed. |

---

## 6. Overlaps with sibling agents and prior work

| Area | Overlap | Relationship |
|---|---|---|
| Flash/RAM/CPU baseline | `agent5-perf.md` PERF-01..10; `docs/audit/2026-12-28/07-baseline-performance.md` | We **correct** their stale `build-m0` numbers with HEAD rebuild (44,652 B / 5,144 B / 4.036 M instr/s) and add audio-specific per-function profile; PERF-001 supersedes the baseline portion of PERF-01. PERF-002 refines agent5 PERF-02 with audio-pin ordering invariants. PERF-005 refines agent5 PERF-03. |
| CAN/HART drain cap and Android telemetry | `agent5-perf.md` PERF-04, PERF-05, PERF-06 | Not duplicated here; cited as jitter contributors (§3.3). |
| Amplifier start predicate / telemetry | `agent2` AMP-001, `agent7` REL-004 | PERF-003 keeps `audio_amp_state()` semantics unchanged; coordinate if predicates are unified. |
| Wrap / timestamp ledger | `agent7` REL-005 | §3.4 documents current `core_age`, `left()`, `hold_ages()`, `audio_note` 60000→20000 wrap; REL-005 owns robustness changes. |
| Host partial-frame recovery | `agent7` REL-014 | PERF-006 adds a parse-work ceiling; REL-014 owns partial-frame correctness. |
| Bench measurement | `agent1` DSP-003, `agent7` REL-010, `agent4` AQ-* | PERF-007 is the performance/latency slice of the shared physical bench; DSP-001 gates all codec/SRC/DSP-init rows. |
| Pop-free GPIO handover / flash interference | `agent7` REL-008, REL-002 | PERF-002/005 preserve the mute/amp/gain ordering and ≤500 ms beep deferral contract. |

## 7. Explicit unknowns (no fabricated numbers)

1. USB bulk transfer latency and Android AudioFlinger/HAL/codec/amplifier acoustic latency — requires USB capture + analog loopback (`PERF-007`, `DSP-001`).
2. Physical Cortex-M0 CPI, flash-wait stalls, current draw, and actual erase/program duration — no physical bench (`docs/power-bench-validation.md:3`, `docs/audio-board-validation.md:3`).
3. Audio sample rate, bit depth, buffer depth, SRC, DSP init time, dropout/pop frequency — not in this repository (`docs/audio-checklist.md:67`, `agent1-dsp-architecture.md` §8).
4. Boot-time `import_stock()` stack peak and physical-silicon stack high-water under nested interrupts — emulator only.
5. Effect of `-fno-jump-tables` on busy-UART control-loop timing (`docs/flash-budget.md:56`), and parse worst-case under adversarial `88 55` floods — requires targeted benchmark/PERF-006.
6. Stage 4 stock "radio/DSP" working (`docs/single-unit-runbook.md:9`, `tda7708_7708L(0)`/`dsp41` at `:23`) is an unrecorded human observation, not a control register map; no DSP claim can be made from it.
