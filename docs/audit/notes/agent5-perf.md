# Agent 5 — Performance & Resource Optimization (READ-ONLY)

Scope: current working tree of `/Users/nicolaskheirallah/Documents/GitHub/OpenFYT-MCU`
(git status has uncommitted changes; `docs/audit/engineering-audit-2026-12-27.md` is stale).
No production source, docs, config, or firmware were modified. Evidence labels:
**MEASURED** = observed from build artifacts or executed read-only in the repository's
Unicorn emulator; **DOCUMENTED** = stated in repository docs; **ESTIMATED** = derived
analytically from code constants. Nothing below is a physical-silicon measurement.

---

## 1. Quantitative inventory of periodic tasks

### 1.1 MCU (`target/n32g031/app/*.c`)

SysTick is 1 kHz in both run and sleep: `tick_setup(48000)` at 48 MHz PLL
(board.c:280, 403, 651) and `tick_setup(8000)` at 8 MHz HSI asleep (board.c:394);
`tick_handler()` only increments `brd.ticks` (board.c:72). All rates below are
**ESTIMATED** from those constants (1,000 invocations/s unless noted).

| Task | Exact period | file:line | Invocations / s (awake) | Notes |
|---|---|---|---|---|
| `tick_handler` ISR | 1 ms | board.c:72, 280, 394, 403, 651 | 1,000 | Only `++brd.ticks` |
| `board_main` tick branch (`done!=brd.ticks`) | 1 ms | board.c:771–817 | 1,000 | Also WFI-gated main loop |
| `sample()` GPIO/ADC snapshot | 1 ms | board.c:469–491, 775 | 1,000 | 10-channel DMA ADC array read; `byte_of()` for panel/supply/light/knob |
| `steering_scan()` | 5 ms, 3 phases → 15 ms for 6 channels | board.c:409–423, 490 (`brd.scan_time<5`) | 200 (600 phase steps / 3) | Resistor networks measured in 3 phases |
| ADC DMA continuous scan | free-running while awake | board.c:299–318 (`adc_start`), 379 (off in slow_down) | continuous hardware conversions | 10 channels (`ADC(0x30)=(CHANNEL_COUNT-1)<<20`, `ADC(0x34)=0x4A0E6`, `ADC(0x38)=0xA418820`); software reads 1 ms / 5 ms |
| `host_activity()` PA3 single-shot ADC during sleep arming | 100 ms, up to `HOST_ARM_SAMPLES=48` (≈4.8 s) | board.c:365, 445–468, 451 | 10/s for ≤4.8 s per sleep entry | `sleep_adc_sample()` busy-polls up to 48,000×2 (board.c:425–442) |
| `sleep_adc_sample()` PA1 supply in sleep | `core.out.sleep_adc_s` (default 15 s Economy/Balanced, 10 s Fast-Resume; 1 s recheck on 3 bad samples) | board.c:480–485; power_mgr.c:132, 221; power_mgr.c:38–51 | 1/15 Hz or 1/10 Hz; 1 Hz on recheck | Disabled when `PWR_FLAG_SLEEP_ADC` off |
| `core_tick()` | 1 ms | core.c:2263–2334, board.c:775 | 1,000 | `++c->now`, `c->in=*in` |
| `clock_tick()` RTC | 1 ms counter, 1 s minute rollover | core.c:2121–2127, 2304 | 1,000 / 1 | |
| `headlight()`, `input_changes()`, `power_supply()` | 1 ms | core.c:2305–2306, 2231; power_mgr.c:223–249 | 1,000 | `monitor()` IIR + min/max every ms; `T_TREND=5000` ms (power_mgr.c:9, 158) |
| `power_step()` | 1 ms | power_mgr.c:459–485, core.c:2308 | 1,000 | State timeouts |
| `outputs()` + `color()` | 1 ms when awake; ≥1 Hz while `c->resting` | core.c:2311–2312, 1969–2093, 2096–2119 | 1,000 awake / 1 asleep | `c->resting = c->out.sleep && c->power==before && (c->now&1023)` |
| `every_second()` host reports | 1 s while `PWR_RUN` | core.c:2154–2166, 2316 | 1 | 2–4 frames/s: `0x17` indicators every 1 s, `0x31`/`0x20`+`0x22`+`0x32` every 1 s, brake every 3 s (`slot==0`), `0xF2`/`0xD1`/`0xD2` every 3 s (`slot==2`) |
| `hold_ages()` | every 1,048,576 ms (~17.5 min) | core.c:2134–2153, 2303 | ~0.00095 | Wraps 35 timestamps (`offsets[]`) |
| `bus_timeout()` | 1 ms | core.c:1763–1786, 2318 | 1,000 | `bus_flush_ms()` = 6 ms default, `24000/baud` at <4800 bps (core.c:1756–1760) |
| `bus_report()`, `bus_service()` | 1 ms when not `resting` | core.c:1789–1821, 1854–1924, 2319 | 1,000 awake / 1 asleep | 5 s vehicle/CAN signal expiry; auto-ACK fallback; 400 ms auto-baud probe steps; 50 ms loopback timeout |
| `beep_tick()` | 1 ms | core.c:249–255, 2320 | 1,000 | |
| `power_account()` / `logical_state()` | 1 ms; `state_sec[]` 1 s | power_mgr.c:529–552, core.c:2321 | 1,000 / 1 | |
| `audio_record()` | 1 ms when not `resting` | audio.c:75–110, core.c:2322 | 1,000 awake | 18 signals sampled; ring `audio_note()` only on change (audio.c:61–68) |
| `apply()` | 1 ms while awake | board.c:509–591, 776 | 1,000 | 10 `pin()` + `gain_pins()` + `mute`/`bus_tx_pin_enable()` + 4 PWM duty writes (`TIM3(0x34/0x38)`, `TIM8(0x34/0x38)`) every tick |
| `stack_free()` | 1,024 ms | board.c:592–596, 779 | ~0.98 | Scans `_ebss.._stack` for `0x5AFE5AFE` sentinel |
| `retained.streak=0` | `HEALTHY_MS=30000` | board.c:14, 780 | once at 30 s | |
| IWDG feed `IWDG(0)=0xAAAA` | 1 ms (watchdog ≈5 s, board.c:638–645) | board.c:777, 193, 236 | 1,000 | Also inside every `flash_unlock()` |
| `trial_tick()` + `trial_report()` | 1 ms | board.c:788–793; trial.c:89–106, 113–116 | 1,000 | `TRIAL_SLICE = 300000/20 = 15000 ms` → **1 flash word program every 15 s** while counting and unproven (max 20 TICK words / 300 s before `TRIAL_FELL`, or 8 per retry; trial.h:12–20, trial.c:100–104). `TRIAL_PROMPT_MS=5000` (trial.h:30) |
| `store_save()` | T_SAVE=2,000 ms after last edit; T_SAVE_GAP=10,000 ms between saves while driving; immediate when power down | core.c:2326–2333, core_internal.h:35; board.c:808–816 | ≤0.5/s (≤360/hour) | See §3 |
| `IMPORT_SAVE_MS` one-time save | 1,000 ms after boot if settings imported | board.c:18, 774 | once per import | |
| `wave_handler()` TIM6 beep | 250 µs reload (2 kHz toggle → 4,000 ISR/s) | board.c:124–139, 588–590 | 4,000 while beeping | IR: 67 steps at 9000/4500/1690/560 µs |
| `bus_handler()` USART2 TXE ISR | per TX byte | board.c:117–121 | baud/10 (3,840/s @38400; 92,160/s @921600) | Direct `core_bus_tx()` call from ISR |
| `bus_handler()` error/IDLE | per error or IDLE | board.c:102–122 | traffic-dependent | Masks ERRIEN on RXDNE+error to avoid ISR storm |
| `dma_bus_handler()` | per DMA CH4 HT/TC (512 B ring) | board.c:90–94, 328–334 | 2 per 512 RX B | Tracks `bus_dma_wraps` |
| `host_handler()` USART1 IDLE | per host burst boundary | board.c:95–101 | traffic-dependent | Fixed 115200 8N1 (board.c:356) |
| `core_bus()` → `bus_scan()` | per CAN UART RX byte, max 64 bytes/tick drained | board.c:758–762; core.c:1730–1754, 1693–1729 | ≤64,000 bytes/s; `BUS_BATCH=21` | See defect D-02 |

**CAN/host message rates (ESTIMATED / measured):** `every_second()` generates ~2–4
host frames/s (~20–35 B/s) continuously in `PWR_RUN`; with `autoPoll` on, Android
requests F0/F5 00/F2/F4 05 every 2 s and F6 04 every 2 s. CAN RX forwarding to
host is 1 `0xE9` frame per valid CAN frame plus `0xF5` tap frame (n+12 B) when
`bus_tap_mask != 0` (core.c:699–704, 1258–1267, 1619–1622). Auto-ACK can emit
1 `0xFF` byte per valid frame (`auto_ack_ms==1`, core.c:1537–1550) or 1 per
`auto_ack_ms` interval (core.c:1871–1876). Measured in emulator (§7): 0 / 20 /
100 valid 6-byte 0x2E frames per second produce exactly 0 / 20 / 100 `0xE9`
frames and 16 / 156 / 716 host payload bytes per second.

### 1.2 Android (`android/src/org/openfyt/companion/*.java`)

| Task | Exact period | file:line | Invocations / s (foreground) | Notes |
|---|---|---|---|---|
| `MainActivity.livePoll` | `250 ms` when Power tab visible (`activeTab==6`) or `power.busy()`; else `1000 ms` | MainActivity.java:115–144, 142 | 4 or 1 | Early-returns unless `foreground` (117). Sends F0+F5 00 and, if `autoPoll`, F2+F4 05 every 2,000 ms (`nextHealth=now+2000`, 126–134); calls `power.tick()`, `drivingBridge.tick()`, `powerScreen.refresh()`, `canBusScreen.updateDrivingBridgeStatus()` every cycle |
| `MainActivity.keepAliveTask` | `2000 ms` only when bench keep-alive enabled | MainActivity.java:146–155, 153 | 0.5 when enabled | Sends `01 AA 60` |
| `PowerSession.tick()` polls | called by `livePoll`; F6 04 LIVE 2000 ms dashboard / 1000 ms Power tab; F6 01 POLICY 6000 ms; F6 12 TIMERS 1000 ms (pages 0/2); F6 05 SUPPLY 2000 ms (3/4/7); F6 06 STATS 3000 ms (4/5); F6 07 HISTORY 5000 ms (6); F6 09 CAL 2000 ms (7); F6 00 CAPS 1800 ms until known | PowerSession.java:154–189; Power.java:138–153 | ≤1 poll/tick (returns after first `poll()`) | `due[r.id]` set before `send()`, so failed sends still suppress for the whole period (183–188) |
| `ThermalFeedService` / `PollLoop` | `INTERVAL_MS=5000` | ThermalFeedService.java:25, 53; PollLoop.java:43–53 | 0.2 (12/min, 720/h, 17,280/day) | Dedicated single-thread executor + main-thread post per iteration; `ThermalReader.readSocTempC()` opens `/sys/class/thermal/thermal_zone*/temp` and `type` for every zone; sends `0xF1 02` |
| `DrivingStateBridge.tick()` | called every `livePoll`; emits `0xF1 06` at most every `SEND_INTERVAL_MS=2000`, or immediately on change | DrivingStateBridge.java:19, 129–167; MainActivity.java:137–138 | ≤0.5 (or on change) | MCU side expires vehicle state after 5,000 ms (core.c:1856–1858) |
| GPS fallback listener | `requestLocationUpdates(GPS_PROVIDER, 1000L, 0f, ...)` | MainActivity.java:1344 | 1.0 when enabled | Only if `foreground && drivingBridge.enabled && gpsFallbackEnabled` and permission granted |
| `SerialLink` reader thread | `bulkTransfer(in, buf, 512, 150)` | SerialLink.java:357–393, 363 | ~6.7 wakeups/s idle | Allocates `acc.toByteArray()` per non-empty read (377) |
| `PowerScreen.refresh()` | every `livePoll` (250/1000 ms); chart redraw ≥1000 ms on page 3 | MainActivity.java:141; PowerScreen.java:169–247, 191–194 | 4 or 1; `DateFormat.format()` every refresh (184) | `PowerChart` ring holds 7,200 samples (PowerChart.java:12–14) |
| `UpdaterScreen.expire` | 5000 ms after last diag | UpdaterScreen.java:431 | event-driven one-shot | Re-armed on each diag frame |
| `FytServiceClient.reopen` | 5000 ms after `onBindingDied` | FytServiceClient.java:162 | event-driven | |
| `M3Components.Snackbar.hideTask` | 3800 ms | M3Components.java:754 | event-driven | |
| `ReverseDucking.expire` | 3500 ms | ReverseDucking.java:29, 40 | event-driven | |
| `control.py` `Client.poll()` keep-alive | injects `01 AA 60` when idle >2 s | control.py:28, 568–574 | 0.5 | `watch` busy-polls 50 ms and flushes JSONL per frame (control.py:942–955) |

**Android persistence:** no SQLite/Room/DB. SharedPreferences are written only on
state changes (`BootReceiver.java:14`, `MainActivity.java:408, 824–828, 996, 1096,
1133`, `UpdaterScreen.java:77, 90–91`). `MainActivity.onStop()` writes `tab` and
`autoPoll` on every stop (1133). `AdbTelemetry.exportToDir()` writes files only on
ADB `export` / dump (AdbTelemetry.java:193–215; AdbBridgeReceiver.java:40–52).

---

## 2. Flash / RAM / CPU budget facts

### 2.1 MEASURED from current working-tree build artifacts (`build-m0/n32g031/`)

Artifacts rebuilt 2026-12-28 00:46 (`openfyt.bin`/`.map`) and 11:27
(`features/*`), after the latest source mtimes (core.c 00:46:31, power_mgr.c
00:46:31, board.c 2026-12-27 19:13).

| Item | Measured value | Source |
|---|---|---|
| Release application budget | 48,128 B (`47 * 1024` in build.py:23; application region 48 KiB, memory.ld:5) | build.py:23 |
| Full-feature `openfyt.bin` | **47,616 B** → **512 B headroom** | build-m0/n32g031/openfyt.bin |
| `Stm32ud.bin` (update file) | 47,617 B (adds 1 checksum byte) | build-m0/n32g031/Stm32ud.bin; build.py:101–102 |
| ELF sections | `.vectors` 192, `.gap` 319, `.info` 320, `.text` 46,768, `.ARM.exidx` 16; `.data` 0, `.bss` 5,176, `.noinit` 28 | `arm-none-eabi-size -A build-m0/n32g031/openfyt.elf` |
| `.gap` fill | 319 / 320 bytes used | openfyt.map: `80020c0..80021ff` |
| BSS composition | `brd` 56 B, `core` 4,008 B, `image_scratch` 1,024 B, `adc[10]` 40 B, `.L_MergedGlobals` 84 B, `build_version` 4 B = 5,176 B; `retained` 28 B in `.noinit` | openfyt.map tail |
| RAM layout | RAM 8,160 B (8K−32), KEEP 32 B at `0x20001FE0`; `_ebss=0x20001438`, `_stack=0x20001FE0` → **2,984 B stack space**; linker asserts ≥1,536 B | memory.ld:5–7, 36–37; openfyt.map |
| Peak stack (emulator, idle run + 1 s) | `stack_low=0x20001DA8` → **568 B** used; diagnostic `Health.stack_free` also reports this | `machine.py` `stack_low` read-only probe; board.c:592–596, 779 |
| Largest code functions (`nm -S`) | `core_tick` 3,984 B, `board_main` 3,096 B, `command` 3,064 B, `outputs` 2,196 B, `power_command_f6` 1,760 B, `bus_process_frame` 1,496 B, `power_step` 1,160 B, `input_changes` 1,096 B, `store_save` 1,060 B, `import_stock` 804 B, `can_command` 752 B, `policy_command` 728 B, `apply` 728 B, `bus_scan` 684 B | `arm-none-eabi-nm -S --size-sort -t d` |
| Feature variants (`--without`) | full 47,616 B; without `can` 42,692 B (−4,924); without `power` 43,464 B (−4,152); without `audio-log` 46,540 B (−1,076); without `macros` 47,252 B (−364); all four off 37,036 B (−10,580) | `build-m0/n32g031/features/*/openfyt.bin` |
| Built-in settings variants | `preset/none` 47,616 B; `preset/first` 47,976 B (+360 B); `preset/first-newer` 47,976 B; `preset/broken` 47,784 B | `build-m0/n32g031/preset/*/openfyt.bin` |
| MCU heap | **none** — all C state is static/global (`brd`, `core`, `image_scratch`, `adc`, `retained`, `static Trial trial`); no `malloc`/`free` in app/*.c | grep of target/n32g031/app/*.c |

### 2.2 DOCUMENTED (stale relative to current working tree)

- `docs/flash-budget.md:3`: 49,152 B application space, 48,128 B release budget, 1,024 B reserve.
- `docs/flash-budget.md:24–25`: Clang optimized **46,060 B** (2,068 B margin), with example settings **46,420 B** (1,708 B margin). **STALE**: current working tree measures 47,616 / 47,976 B (512 / 152 B margin). The doc's "next consolidation" per-module sizes (core 28,332, board 7,155, power 5,435, audio 1,946, line 37) also predate the current tree.
- `docs/flash-budget.md:31`: emulator control tick awake 2,362 instructions vs 2,395 before Clang flags; asleep 1,092 vs 1,039. Effect on standby current explicitly "not measured".
- `docs/power-management.md:156`: sleeping tick ≈22% of 8 MHz clock (39% in v0.5.0, 92% with calibrated limits); "The current was not measured." (DOCUMENTED/model)
- `docs/power-bench-validation.md:3`: **none of the electrical measurements have been performed on physical L7870 silicon yet**; table at lines 56–62 has `[pending]` for every current. Deep sleep target `<15 mA` (line 61); PA1 ADC pulse "50 µs every `sleep_adc_s`" (line 62, DOCUMENTED estimate).
- `docs/storage.md:26, 42`: record sizes 228/260/348/372/408/412 B; wear math "≤360 records/hour, 90 erases per page"; endurance/erase times "from N32G031 data sheet and have not been measured here"; erase stalls ~20–40 ms (core.c:862 comment).

### 2.3 MEASURED CPU / instruction rates (Unicorn emulator, read-only)

Using `target/n32g031/machine.py` `Machine` + `target/n32g031/tests/rig.py`
(default `instructions_per_ms=6000`, UC_HOOK_CODE installed before first
`emu_start`, or `ctl_flush_tb()` when installed after fast-forward), on
`build-m0/n32g031/openfyt.bin` with default/stock settings:

| Scenario | Instructions / s | Host payload bytes / s | Notes |
|---|---:|---:|---|
| `PWR_RUN` idle, no CAN, no Android polling (after `rig.ready`) | **3,595,034** | 16 | ~3,595 instr/ms; includes 1 kHz tick, `sample`, `core_tick`, `outputs`, `apply`, `audio_record`, `every_second` |
| `PWR_RUN` + 20 valid 6 B `0x2E` CAN frames/s | **3,638,350** (+43,316) | 156 (20 `0xE9` frames) | ~2,166 instr/CAN frame |
| `PWR_RUN` + 100 valid 6 B `0x2E` CAN frames/s | **3,811,814** (+216,780) | 716 (100 `0xE9` frames) | ~2,168 instr/CAN frame; ~6% above idle |
| `PWR_SLEEP` (power=8, suspend handshake `5F/61/62`, 8 MHz HSI, no PA10 arming) | **1,251,258** | 0 | ~1,251 instr/ms ≈ 15.6% of 8 MHz if 1 CPI |
| `PWR_DEEP` (power=9, ACC off >160 s, no host response, 8 MHz HSI) | **1,225,310** | 0 | ~1,225 instr/ms |

**Unknown / requires hardware:** actual current (mA/µA), Cortex-M0 CPI and
flash-wait-state stalls, real ADC conversion time/`t_STAB`, flash erase/program
times and endurance, RF/USB charging current, wake latency, and Android battery
impact. No physical bench or adb-connected head unit is present.

---

## 3. Flash write / persistence amplification

1. **`store_save()` (store.c:91–122)** — MEASURED in emulator after valid
   `0x0B 03 50` backlight edit: **61 `flash_program` calls (244 B)** for the
   default 228 B `SHORT` record (2 header words + 57 data words + CRC + magic),
   **0 erases** on the first 4 pages, then **1 page erase (512 B)** on the 5th
   and 6th saves when recycling (`store_save` picks oldest non-newest/non-kept
   page, store.c:101–106). With all features/options nonzero, `size=412 B`
   (store.c:8, 97–98) → **107 word programs (428 B)** per save (2 + 103 + 2)
   plus an erase every ~4 saves. Each `flash_program` calls `flash_unlock()`
   (board.c:191–197: IWDG kick + `flash_idle()` busy-wait up to 4,000,000 polls)
   and `flash_wait()` (board.c:186–190); an erase stalls the CPU ~20–40 ms
   (core.c:862). With `T_SAVE_GAP=10000 ms` while driving (core.c:2330),
   **ESTIMATED** max 360 saves/hour ≈ 21,960–38,520 word programs/hour and
   90 erases/page/hour (matches DOCUMENTED `docs/storage.md:42`).
   `survey()` reads 4 pages × (header + CRC over up to 106 words) ≈ 424 word
   reads on **every load and every save** (store.c:20–36, 76, 94).
   Boot can survey twice (`store_load` + `store_blank` on empty log,
   board.c:615–620; plus a second `load_settings()` if `preset_apply` returns
   `PRESET_REFUSED`, board.c:622–625), and `import_stock()` additionally reads
   up to 8 × 128 words + optional `agrees()` 128 words (import.c:19–27,
   29–41, 51–59, 109–125).
2. **`trial.c`** — `TRIAL_TICK` = 1 `flash_program` every 15 s while counting
   and unproven (trial.h:13–20, trial.c:100–104), at most 20 ticks / 300 s per
   trial (or 8 / 120 s per retry), plus 1 `TRIAL_FELL` on handover and 1
   `TRIAL_CONFIRMED` on confirmation. `claim()` scans 4 pages, optionally
   erases 1 page, then programs 4 header words (trial.c:42–59). No ongoing
   flash wear after `TRIAL_PASSED` (trial.c:90). MEASURED in emulator: program
   at `0xE814` at t=18,021 ms and `0xE818` at t=33,021 ms (15 s apart).
3. **Bootloader flag write** — `flash_erase(boot_flag)` erases a full 512 B page
   at `0x08001E00` to program 1 word (`1`) at board.c:175 and board.c:235.
4. **Built-in settings (`preset.c:11–23`)** — writes all preset runs + 4-byte
   mark on first boot if mark differs, then `store_save()` once (board.c:624–627,
   774). With storage `failed`, applies runs to defaults at every start without
   saving (docs/storage.md:30).
5. **Android** — no periodic persistence. `MainActivity.onStop()` always writes
   two SharedPreferences keys (`MainActivity.java:1133`); `commit()` used once
   for policy backup (`MainActivity.java:996`); all other edits are `apply()`
   on user/config changes. `AdbTelemetry.exportToDir()` writes `snapshot.json`
   + `can_tap.jsonl` only on explicit ADB export/dump (AdbTelemetry.java:193–215).

---

## 4. Repeated / redundant communication, reads, initialization, logging

1. **Unconditional 1 kHz GPIO/PWM re-application**: `apply()` (board.c:509–591)
   loops 10 `pin()` calls + `gain_pins()` + `pin(A,13)` + `bus_tx_pin_enable()`
   and writes 4 PWM compare registers (`TIM3(0x34/0x38)`, `TIM8(0x34/0x38)`,
   board.c:557–558) on every millisecond even when outputs are unchanged.
   `pin()` reads `GPIO(port,0)` before writing (board.c:55–56), so steady state
   avoids MODER writes but still performs ~13 register reads/s ×1000 and
   4 PWM writes/ms. `duty_of()` recomputes `level*320/256` 4×/ms.
2. **Continuous ADC DMA scan vs sparse consumption**: `adc_start()`
   (board.c:299–318) enables a free-running 10-channel DMA scan whenever awake;
   software consumes `adc[]` once per 1 ms (`sample()`, board.c:488–490) and
   steering values only every 5 ms per 3-phase cycle (board.c:409–423). No
   duty-cycling or trigger-based conversion; ADC clock stays enabled in
   `clock_setup()` (board.c:278). Disabled in `slow_down()` (board.c:379).
3. **Repeated identical host state frames**: `every_second()` (core.c:2154–2166)
   broadcasts `0x17` indicators and `0x31` (or `0x20/0x22/0x32`) every second
   regardless of change; `slot==0` brake and `slot==2` supply/light every 3 s.
   Plus `panel_refresh()` (core.c:209–212), `send_reverse()` on repeated reverse
   (core.c:2217–2221, every 100 ms during reverse + 10× after), and `0x89 0x53`
   reminders in `suspending()` every 1000 ms (power_mgr.c:455–457). Some of
   these act as host-liveness/trial evidence, so naive removal is unsafe (see §5).
4. **Android telemetry JSON + decode + logcat amplification per CAN tap frame**:
   - MCU `bus_tap_emit()` adds `n+12` bytes `0xF5` per CAN frame when tap enabled
     (core.c:699–704) and reserves `BUS_TX_LIMIT=896` B (core_internal.h:35),
     so tap traffic shares the 1024 B host TX ring with real `0xE9` frames.
   - Android `MainActivity.onFrame()` calls `AdbTelemetry.SHARED.recordCanTap()`
     (MainActivity.java:1519), which constructs a `TapRecord` (copies `data`,
     hex-formats via `String.format` per byte in `AdbTelemetry.toHex`
     [AdbTelemetry.java:502–510], calls `decodeCanFrame` [line 40]) and builds
     a JSON line [line 161]; `MainActivity` then calls `Log.i("OpenFYT.CAN",
     tapLine)` [line 1520].
   - `CanBusScreen.appendTapFrame()` calls `decodeCanFrame()` **again**
     (CanBusScreen.java:540–541), appends to 40-line/200-frame deques, then
     rebuilds the whole 40-line `StringBuilder` and calls `TextView.setText()`
     on the UI thread (lines 542–551).
   - `AdbTelemetry.recordDiag()` (line 118–123) and `recordFytSignal()`
     (line 178–183) also unconditionally build JSON strings on every `0xF2`
     diag frame and every `com.syu.ms` callback; latter are logged at
     `MainActivity.java:1320, 1362`; diag at `MainActivity.java:1481`.
5. **`BlackboxScreen.updateStatus()` rebuilds the timeline** whenever a `F4 05`
   status frame arrives and `lastBlackbox != null`: `updateBlackbox()` removes
   all views and creates up to 24 rows × (LinearLayout + 3 TextViews/StatusChips)
   + `animateFadeThrough` (BlackboxScreen.java:202–209, 244–274, 276–319).
   `F4 05` is sent every 2 s by `livePoll` with `autoPoll` on.
6. **Repeated boot-time flash surveys / stack-heavy import**: see §3.1.
   `import_stock()` keeps a 264 B `Table` on the stack and a second 264 B
   `Table other` inside `agrees()` (import.c:10, 51–53); `board.c:614` notes the
   import needs most of the stack. Other notable stack buffers: `send_blackbox`
   `buf[12+24*6]=156 B` (core.c:842), `send_diag` `d[70]` (core.c:824),
   `announce` `modes[36]` (core.c:474).
7. **Android serial reader allocation**: `OpenFytProtocol.parseFrames(acc.toByteArray())`
   copies the whole `ByteArrayOutputStream` on every USB bulk read
   (SerialLink.java:377), even for 1-byte frames; `acc.reset()` follows.
8. **Android notification rebuild**: `ThermalFeedService.updateNotificationIfChanged()`
   is already gated by string equality (ThermalFeedService.java:150–160) — good.
   `ThermalReader.readSocTempC()` opens and parses every thermal zone + its
   `type` file every 5 s (ThermalReader.java:11–42), including zones whose names
   are excluded by the regex; directory listing + 2 file opens per zone.
9. **Double feature discovery**: `MainActivity.livePoll` sends `F4 02` up to
   twice at 1500 ms spacing (MainActivity.java:121–125), `PowerSession` polls
   `F6 00` every 1800 ms until caps known (PowerSession.java:162–165), and
   `handleAdbRefresh()` sends 9 frames in a burst (MainActivity.java:1225–1240).
   Bounded to startup / explicit ADB refresh, not steady-state.

---

## 5. Confirmed defects / risks (severity + exact evidence)

| ID | Severity | Risk | Evidence |
|---|---|---|---|
| D-01 | **HIGH** | Flash release budget nearly exhausted in current working tree: 47,616 B vs 48,128 B budget (512 B margin); built-in settings variant 47,976 B (152 B margin). `docs/flash-budget.md:24` still claims 46,060/46,420 B, understating pressure by 1,556 B and misleading future size reviews. | build-m0/n32g031/openfyt.bin (47,616 B), preset/first/openfyt.bin (47,976 B), build.py:23, docs/flash-budget.md:24–25 |
| D-02 | **MEDIUM-HIGH** | CAN RX drain cap of 64 bytes per 1 ms tick = 64 kB/s, while `baud_ok()` permits up to 921,600 bps (92,160 B/s). Sustained RX above ~64 kB/s overflows the 512 B DMA ring (`brd.bus_ovf`, `core_bus_reset()`), dropping CAN frames and parser state. | board.c:758 (`n<64`), board.c:14 (`BUS_RING=512`), board.c:749–754, core.c:36 (`baud_ok`), board.c:344 |
| D-03 | **MEDIUM** | Flash write amplification and CPU stalls from full-record settings saves: 61–107 word programs + 1 erase per 4 saves, each `flash_program` running `flash_idle()` busy-wait and IWDG kick; at 10 s save gap up to ~360 saves/h. | store.c:91–122, board.c:182–220, core.c:2326–2333, core_internal.h:35, MEASURED §3.1 |
| D-04 | **MEDIUM** | CAN tap / FYT signal telemetry does redundant decode, hex formatting, JSON serialization and logcat output on Android main/UI thread for every frame (`AdbTelemetry.recordCanTap` + `MainActivity.Log.i` + `CanBusScreen.appendTapFrame` rebuild). At high CAN rates this can starve UI/poll callbacks; tap shares MCU's 896 B host TX budget. | AdbTelemetry.java:33–41, 118–123, 155–162, 178–183, 502–510; MainActivity.java:1320, 1362, 1481, 1519–1521; CanBusScreen.java:530–552; core.c:699–704 |
| D-05 | **LOW-MEDIUM** | `PowerSession.poll()` advances `due[id]` before `port.send()` succeeds; a transient USB write failure suppresses that F6 poll for up to 6 s (POLICY) or 5 s (HISTORY), leaving stale power telemetry. | PowerSession.java:183–189, 329–351 |
| D-06 | **LOW-MEDIUM** | `store.c` survey CRC-32 reads all 4 pages on every save (≈424 flash word reads) although only one target page is written; on every boot it can run twice plus stock import scan. Adds boot latency and read current. | store.c:20–36, 74–76, 91–94; board.c:615–625; import.c:19–27 |
| D-07 | **LOW** | Bootloader hand-over / crash-limit path erases an entire 512 B flash page (`0x08001E00`) to set one 4-byte flag (`1`). Rare but unnecessary page wear. | board.c:175, 235 |
| D-08 | **LOW** | `BlackboxScreen.updateStatus()` rebuilds up to 24 timeline rows on every `F4 05` status frame (2 Hz under autoPoll) even when blackbox log has not changed. | BlackboxScreen.java:202–209, 244–274; MainActivity.java:126–132 |
| D-09 | **LOW** | `docs/flash-budget.md` and `docs/power-bench-validation.md` contain stale/unvalidated resource numbers; no physical current measurements exist (`[pending]`), so power-saving changes cannot be verified against hardware. | docs/flash-budget.md:24–31; docs/power-bench-validation.md:3, 56–62 |
| D-10 | **INFORMATIONAL** | `host_activity()` PA3 arming spends up to 48 × 100 ms sampling with 2×48,000-iteration busy-waits per conversion while asleep, before listening for PA10 wake. Cold-start arming energy not measured. | board.c:365, 425–442, 445–468; docs/power-management.md:67 |

---

## 6. Prioritized improvement proposals (functionality-preserving)

### PERF-01 — Restore accurate flash budget documentation and guard the release margin
- **Current:** 47,616 B full build / 47,976 B preset build vs 48,128 B budget; `docs/flash-budget.md` claims 46,060 / 46,420 B.
- **Problem:** size reviews use stale baselines; only 512 B (152 B with example settings) headroom remains.
- **Evidence:** build-m0/n32g031/openfyt.bin, preset/first/openfyt.bin, build.py:23, docs/flash-budget.md:24–25, 37.
- **Proposed:** refresh the measured table from the current working tree (both Clang and GCC, with/without settings) and add an automated size check that also builds the example-settings variant. No code-size change.
- **Expected benefit:** prevents surprise build failures; honest margin tracking.
- **Performance impact:** none on target; +2 builds in CI tooling.
- **Compatibility risk:** none. **Complexity:** low. **Risk:** low.
- **Dependencies:** none. **Verification:** `python3 target/n32g031/build.py <scratch> [--settings target/n32g031/settings.example.json]`, compare byte counts to 48,128.

### PERF-02 — Cache output pin/PWM state in `apply()` instead of re-reading/re-writing every tick
- **Current:** `apply()` runs every 1 ms, calling `pin()` for 10 outputs + `gain_pins()` + `pin(A,13)` + 4 PWM duty writes unconditionally (board.c:509–591).
- **Problem:** ~13 GPIO MODER reads/ms and 4 PWM register writes/ms even when nothing changed; measured awake idle costs 3,595,034 instr/s.
- **Evidence:** board.c:517–519, 521–522, 551–560; MEASURED §2.3.
- **Proposed:** keep a shadow `Outputs` (or bitmask of changed fields) and only call `pin()`/`gain_pins()`/PWM writes when the desired level changed; keep `bus_tx_pin_enable()` and UART drain checks as-is for timing correctness (board.c:497–508, 561–576). Preserve GPIO ordering on wake/sleep transitions by invalidating shadow on `speed_up()`/`slow_down()`.
- **Expected benefit:** lower 1 kHz loop cost and GPIO/APB traffic; small flash cost (~40–80 B) which conflicts with PERF-01 margin — prototype and measure net size.
- **Performance impact:** lowers awake idle instructions (quantify with `machine.py` hook).
- **Compatibility risk:** medium — GPIO sequencing is timing-sensitive (pins_setup, PA13 debug window, PA14 TX enable, gain pair must never be partial); must verify pin traces on emulator + bench.
- **Complexity:** medium. **Risk:** medium.
- **Dependencies:** PERF-01 (size headroom). **Verification:** emulator `rig.pins()` trace equality before/after across `core_test.c`/`compare.py` scenarios; `arm-none-eabi-size` check.

### PERF-03 — Reduce `store_save()` word-program and survey overhead
- **Current:** writes full record (61–107 words) and surveys all 4 pages (≈424 reads) on every save; `T_SAVE_GAP=10 s` (store.c:91–122, 31–36).
- **Problem:** flash wear, ~20–40 ms erase stalls, repeated IWDG kicks and read current; measured 61 programs/save + 1 erase/4 saves.
- **Evidence:** store.c:20–36, 91–122; board.c:182–220; core.c:2326–2333; MEASURED §3.1; docs/storage.md:42.
- **Proposed (options, preserving CRCs/compatibility):** (a) cache `Pages` survey across consecutive saves within one boot and invalidate only the written page, avoiding 3 of 4 surveys per save; (b) lengthen `T_SAVE_GAP` for continuous editing (10 s → e.g. 30 s) if acceptable to persistence-loss window; (c) append-only delta records instead of whole-settings rewrite (larger format change, higher compatibility risk).
- **Expected benefit:** (a) ~75% fewer flash reads per save with zero format change; (b) up to 3× fewer erases/programs during heavy editing.
- **Performance impact:** lower save latency and current spikes; (a) modest RAM cost (≈20 B).
- **Compatibility risk:** low for (a) (single-boot cache, reload on boot); medium for (b) (power-loss window).
- **Complexity:** low (a) / low (b). **Risk:** low (a) / medium (b).
- **Dependencies:** none. **Verification:** `preset_test.py`, `import_test.py`, `core_test.c` store scenarios + emulator flash-op counter + power-cut injection (`machine.cut_after`).

### PERF-04 — Gate Android CAN-tap/FYT JSON serialization and logging behind an explicit telemetry mode
- **Current:** `AdbTelemetry.recordCanTap`, `recordDiag`, `recordFytSignal` always allocate/build JSON; `MainActivity` always calls `Log.i` for tap/diag/FYT; `CanBusScreen.appendTapFrame` re-decodes and rebuilds the 40-line TextView per frame.
- **Problem:** per-frame CPU/allocation/logcat amplification under tap or busy `com.syu.ms` callbacks on the UI thread.
- **Evidence:** AdbTelemetry.java:33–41, 118–123, 155–162, 178–183, 502–510; MainActivity.java:1320, 1362, 1481, 1520; CanBusScreen.java:530–552.
- **Proposed:** store raw `TapRecord`/`FytRecord` and serialize lazily in `snapshotJson`/`canTapJsonLines`/`exportToDir`; make logcat emission opt-in (ADB `tap`/`log` toggle); throttle `CanBusScreen.setText()` to ≤10 Hz from the bounded deque and cache `decodeCanFrame` result on `TapRecord`.
- **Expected benefit:** eliminates ~2 decodes + 2 `String.format` passes + logcat write + full TextView rebuild per CAN frame when not inspecting.
- **Performance impact:** large reduction in UI-thread work and GC under CAN floods; no change to ADB `status`/`export`/`--json`/`--can` outputs.
- **Compatibility risk:** low-medium — `CompanionTests.java:799–853` asserts current JSONL/snapshot/export behavior; preserve public `AdbTelemetry` API and serialization content.
- **Complexity:** medium. **Risk:** low.
- **Dependencies:** none. **Verification:** `android/test/CompanionTests.java`; ADB `status`, `clear_tap`, `export`, `dump -- --json/--can` parity.

### PERF-05 — Raise MCU CAN RX per-tick drain budget or make it baud-aware
- **Current:** max 64 bytes/tick (64 kB/s) vs `baud_ok()` up to 921,600 bps (92 kB/s).
- **Problem:** sustained high-baud CAN RX overflows 512 B DMA ring.
- **Evidence:** board.c:758, 14, 749–754, 344; core.c:36; core_internal.h:35 (`BUS_BATCH=21`).
- **Proposed:** scale the per-tick `n<64` cap with `brd.baud` (e.g. `min(256, baud/800)`), or drain until `produced` is caught up with a bounded instruction/time budget measured against SysTick; keep overflow counters and `core_bus_reset()` semantics.
- **Expected benefit:** supports the advertised baud range without dropping frames; no extra cost at default 38400 bps.
- **Performance impact:** higher peak tick time only at high baud; must check control-loop latency and watchdog.
- **Compatibility risk:** medium — changes interrupt/tick timing under burst traffic.
- **Complexity:** low-medium. **Risk:** medium.
- **Dependencies:** hardware bench with ≥921600 bps CAN-box (or emulator high-rate injection). **Verification:** emulator `machine.bus()` 100 kB/s injection checking `bus_ovf==0`; `bus_test.py`, `core_test.c`.

### PERF-06 — Duty-cycle the awake ADC DMA scan when 1 kHz samples suffice
- **Current:** free-running 10-channel continuous DMA ADC while awake (board.c:299–318), read at 1 ms / 5 ms.
- **Problem:** continuous converter/DMA activity and current even when all inputs are steady; ADC clock left on in `clock_setup()` (board.c:278).
- **Evidence:** board.c:299–318, 469–491, 409–423, 278, 379.
- **Proposed:** evaluate triggered/discontinuous scan or reduced sampling frequency that still satisfies 5 ms steering phases and 1 ms supply/ACC debounce (`T_ACC=20 ms`, `T_REVERSE=5 ms`); preserve `adc[CHANNEL_COUNT-1]=UINT32_MAX` staleness check.
- **Expected benefit:** lower awake analog current (magnitude requires hardware measurement).
- **Performance impact:** lower DMA bus traffic; risk of stale samples if timing wrong.
- **Compatibility risk:** medium-high — ADC sampling-time/`t_STAB` effects on resistor steering networks and crank-dip detection are unvalidated on silicon.
- **Complexity:** medium. **Risk:** high.
- **Dependencies:** physical bench validation (docs/power-bench-validation.md §4). **Verification:** emulator ADC model + bench scope of steering ADC levels and crank response.

### PERF-07 — Trim `ThermalReader` sysfs work and `PowerScreen` per-tick formatting
- **Current:** every 5 s `ThermalReader` lists `/sys/class/thermal` and opens `temp` + `type` for every `thermal_zone*`; `PowerScreen.refresh()` calls `DateFormat.format()` every 250 ms and `PowerChart.record()` calls `invalidate()` on every LIVE frame.
- **Problem:** unnecessary file opens/string formatting on Android main thread / reader thread (12/min and 4/s).
- **Evidence:** ThermalReader.java:11–42; ThermalFeedService.java:25, 53; PowerScreen.java:169–194; MainActivity.java:141.
- **Proposed:** read `type` first and skip `temp` on excluded zones (`batt|bms|pmic|modem|charg|usb|skin`), cache zone file list between polls, and cache formatted timestamp per `s.wall` value in `PowerScreen.refresh()`.
- **Expected benefit:** fewer sysfs opens and SimpleDateFormat allocations; same 5 s thermal data and UI updates.
- **Performance impact:** small but continuous reduction in Android CPU/wakelock time.
- **Compatibility risk:** low. **Complexity:** low. **Risk:** low.
- **Dependencies:** none. **Verification:** `android/test/CompanionTests.java` ThermalReader tests; UI smoke test.

### PERF-08 — Cache `BlackboxScreen` timeline between unchanged blackbox logs
- **Current:** `updateStatus()` calls `updateBlackbox(lastBlackbox)` on every `F4 05`; `updateBlackbox()` removes and recreates all rows.
- **Problem:** up to 24 rows × 4 views + fade animation every 2 s under `autoPoll`, with identical data.
- **Evidence:** BlackboxScreen.java:202–209, 244–274; MainActivity.java:126–132, 1457.
- **Proposed:** track `lastRenderedBlackbox` identity and skip `updateBlackbox()` when unchanged; still update `hostStatusView` from status.
- **Expected benefit:** removes redundant view allocation/animation on 2 Hz status traffic.
- **Performance impact:** lower UI jank on low-power SoC.
- **Compatibility risk:** low. **Complexity:** low. **Risk:** low.
- **Dependencies:** none. **Verification:** UI refresh after "Refresh Log" button; `CompanionTests.java`.

### PERF-09 — Avoid 512 B page erase for the 4-byte bootloader hand-over flag
- **Current:** `flash_erase(boot_flag)` + `flash_program(boot_flag,1)` at `0x08001E00`.
- **Problem:** full 512 B page erased to set one word (~20–40 ms stall + wear).
- **Evidence:** board.c:19, 175, 235, 203–220; docs/storage.md:10.
- **Proposed:** check if an erased-to-`1` word can be programmed without erase when the page is blank (`REG(boot_flag)==0xFFFFFFFFu` → `flash_program(boot_flag,1)` only), or reserve a dedicated small sector if the hardware allows; keep the erase fallback for a previously written flag.
- **Expected benefit:** eliminates 1 page erase per bootloader hand-over/fault-recovery when flag page is blank.
- **Performance impact:** shorter hand-over stall.
- **Compatibility risk:** medium — resident bootloader expects `0x08001E00 == 1`; must verify with actual bootloader.
- **Complexity:** low. **Risk:** medium.
- **Dependencies:** bench bootloader hand-over test. **Verification:** `update_test.py`, `trial_test.c`, bench power-cycle + update.

### PERF-10 — Guard `PowerSession.poll()` retry on failed USB send
- **Current:** `due[r.id] = now + period` before `port.send()`; failed transfer consumes the slot.
- **Problem:** stale F6 telemetry for up to 6 s after a transient USB error.
- **Evidence:** PowerSession.java:183–189, 111–124.
- **Proposed:** set `due[id]` only when `port.send()` returns true (or back off with a short retry e.g. 250 ms on failure).
- **Expected benefit:** faster recovery of power telemetry after USB glitches.
- **Performance impact:** a few extra frames only on failure.
- **Compatibility risk:** low. **Complexity:** low. **Risk:** low.
- **Dependencies:** none. **Verification:** unit test with failing `Port` in `android/test/CompanionTests.java`.

---

## 7. Baseline measurement table — what is measurable here vs requires hardware

| Metric | Available here (MEASURED / verifiable) | Tool / artifact | Requires physical hardware |
|---|---|---|---|
| Flash image size, section layout, symbol sizes, BSS/noinit/stack space | **YES — MEASURED** (47,616 B; `.bss` 5,176; `.noinit` 28; stack 2,984 B) | `arm-none-eabi-size`, `arm-none-eabi-nm`, `build-m0/n32g031/openfyt.map`, `.elf`, `.bin`; `target/n32g031/build.py` | No |
| Feature build size deltas | **YES — MEASURED** (CAN −4,924 B, IPM −4,152 B, audio-log −1,076 B, macros −364 B) | `build-m0/n32g031/features/*/openfyt.bin` | No |
| Instruction counts per second in awake/sleep/deep states and with CAN load | **YES — MEASURED in emulator** (3.595M / 1.251M / 1.225M instr/s; ~2,168 instr per 6 B CAN frame) | `target/n32g031/machine.py` (Unicorn), `tests/rig.py`, `UC_HOOK_CODE` read-only probe | No (emulator only, not CPI-accurate) |
| Flash erase/program counts and addresses for settings saves, trial ticks, import | **YES — MEASURED in emulator** (61 programs/save, 1 erase/4 saves, TRIAL_TICK every 15 s) | `machine.flash_ops`, `machine.erases`, `machine.log` | No |
| Peak stack high-water | **YES — MEASURED in emulator** (568 B in idle run; not worst-case paths like import) | `machine.stack_low`, `Health.stack_free` | No (worst-case needs bench/ASan) |
| Host/CAN frame rates, ACK RTT, trial prereq from captures | **YES — verifiable** on existing/passive UART captures or JSONL | `target/n32g031/bench.py` (`inspect-capture`, `_compute_ack_rtt`), `tests/bench_test.py`, `control.py watch` | Real vehicle traffic needs bench |
| Android telemetry JSON/logging behavior, SharedPreferences, UI flows | **YES — testable offline** (pure-JVM `android/test/CompanionTests.java`) | `javac` + `CompanionTests.java` | On-device UI/perf needs head unit |
| Electrical current (RUNNING / FAST_SLEEP / DEEP_SLEEP / PA1 ADC pulse) | **NO** | `docs/power-bench-validation.md:3, 56–62` all `[pending]` | **YES** — current-limited bench supply + DMM/ammeter/shunt |
| Actual Cortex-M0 CPU load %, wake latency, flash erase/program duration, ADC `t_STAB`, endurance | **NO** | docs explicitly states not measured | **YES** — scope/oscilloscope + silicon |
| Real CAN bus frame rate / Android `com.syu.ms` callback rate / logcat throughput | **NO** | no captured vehicle trace in working tree | **YES** — in-vehicle / bench CAN-box |
| ThermalFeedService thermal zone set on target head unit | **NO** | source only (`ThermalReader.java`) | **YES** — `adb shell` on FYT unit |

**Known unknowns / not verified:** exact current draw at every power state; whether
`-fno-jump-tables` affects busy-UART control-loop timing (flagged in
`docs/flash-budget.md:30`); `PWR_FLAG_SLEEP_ADC` ADC stabilization on physical
silicon (`docs/power-management.md:157`); brown-out behavior during flash writes
(`docs/storage.md:42`); actual erase/program times and wear; worst-case stack depth
during `import_stock()` + `agrees()` on hardware; Android UI frame drops under
CAN tap flood.

---

## 8. Cross-agent scope note

This report intentionally avoids re-deriving power-policy state semantics (Agent 1),
the full state graph (Agent 2), hardware register maps (Agent 3), and Android
lifecycle/message contract correctness (Agent 4), while citing the resource-relevant
parts of those files as evidence.
