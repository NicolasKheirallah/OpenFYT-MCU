# Agent 6 — Reliability, Timing & Failure Analysis (READ-ONLY)

Scope: current working tree of `/Users/nicolaskheirallah/Documents/GitHub/OpenFYT-MCU`, audited on 2026-12-28.
No production source, docs, config or firmware was modified. `docs/audit/engineering-audit-2026-12-27.md` was used only as historical context; every finding below is verified against the current working tree.

## 0. Provenance and evidence limits

* **Source analysis** = static reading of `target/n32g031/app/*.c|*.h`, `board.c`, `store.c`, `audio.c`, `trial.c`, `integrity.c`, harnesses and docs with exact `file:line` citations.
* **Model / host test evidence** = existing C tests (`build/n32g031-core-tests`, `build/openfyt-scenario` executed read-only during this audit, plus Python/Unicorn harnesses in `target/n32g031/tests/`). These are execution results in the N32G031 machine model (`machine.py:1-8` explicitly says the model is behavioral, interrupts do not preempt each other, and no analog/electrical behavior is represented).
* **Measured hardware behavior: NONE.** `docs/power-bench-validation.md:3`: "None of the electrical measurements below have been performed on physical L7870 silicon yet"; all entries in the current-consumption matrix are `[pending]` (`docs/power-bench-validation.md:52-62`). `docs/single-unit-runbook.md:3-5, 34, 185, 194` labels recovery from a non-running image `[unknown]`/`[emulator]`, SWD restore "no tested procedure", and "The emulator has not been compared with the real chip". `board.c:1-3`: "Nothing here has been checked on a physical board." No measured current, voltage, temperature, wake latency or watchdog timeout on silicon is claimed here.
* Working-tree changes relevant to this scope (verified with `git diff`): `core.c` (209 lines), `power_mgr.c` (40), `board.c` (56), `core.h`, `power_mgr.h`, `core_test.c`, `machine.py`, `compare.py`, `image_test.py`. Notable reliability-relevant additions: PA10 host-serial wake (`board.c:364-368, 443-468`, `power_mgr.c:337-393`, `core.h:140`), `host_wake_hold` two-stage command gating (`power_mgr.c:382, 429-432`, `core.c:610, 647, 1097-1100`), `acc_hold_mute`/`7E` stock hold (`core.c:2270-2296`), camera power cutoff (`core.c:1978-1989`), RTC clock tick in all states and `0D` resend (`core.c:485, 2121-2127`), indicator bits and illumination-based panel request (`core.c:206, 2176-2181, 2156`). `docs/audit/engineering-audit-2026-12-27.md` predates these.
* Cross-reference: other agents' private notes exist at `docs/audit/notes/agent2-state-machine.md` and `docs/audit/notes/agent4-android.md`; this report deliberately focuses on failure sequences, timing, robustness and test evidence rather than domain inventories.

---

## 1. Failure-sequence catalogue

Verdicts: **Correct** = bounded, deterministic recovery with source/model evidence; **Partial** = recovery exists but has a defined gap or hardware dependency; **Broken** = recovery does not work as intended; **Unknown** = cannot be decided from source/model alone.

| # | Scenario | Current behavior (exact evidence) | Verdict |
|---|---|---|---|
| 1 | **Rapid ignition ON/OFF** | `Inputs.acc` debounced by `settle()` with `T_ACC=20 ms` on / `T_ACC_LOST=500 ms` off (`core_internal.h:19`, `core.c:2182-2185`, `core.c:368-374`); any raw edge resets debounce age. With `7E` hold (`threshold[0]*256+threshold[1]` seconds), `core.c:2270-2296` overrides `c->in.acc=true` for the hold, asserts `c->acc_hold_mute` in the final 4 seconds so PA13 mutes early (`core.c:2054`). On settled ACC change `core.c:2186-2204` resets `alive_since`, `off_since` (with `extra` for long losses), `cycles=0`, `panel_wait`; ACC return clears `soft`/`soft_at`, resets `off_limit=power_eff_rap_ms(c)`, and sets `muted=resuming=true; host_back=brief`; `power_on_acc()` (`power_mgr.c:505-517`) resets park counters, wake lock and (if supply healthy/not crank-weak) `low_batt_latched`. Repeated host restarts with ignition on capped by `CYCLE_LIMIT=10` within `T_ALIVE=7100 ms` → `cut(T_SUPPLY_CUT=5000)` + `EVT_HOST_RESTART` (`power_mgr.c:436-438`). `hold_ages()` (`core.c:2134-2153`) clamps 32-bit ms ages at `0x40000000` for 49.7-day wrap. | **Correct** (model: `core_test.c:104-105, 2475-2498`, `scenarios/reset.txt`, `scenarios/wake.txt`, `scenarios/audio.txt`) |
| 2 | **Repeated boot/shutdown** | Cold/restart sequence `cut(T_SUPPLY_COLD=200)` → `PWR_OFF` → `out.supply=HIGH` (`PWR_SUPPLY`, `T_HOST=1000`) → `out.host_power=HIGH` (`PWR_HOST`, `T_KEY=800`) → `run()` → `power_key=HIGH` after `T_FIRST=85` (`power_mgr.c:272-279, 326-330, 417-420, 462-468`). Host that sends nothing while ignition off: `ask_suspend()` → `PWR_ASK` → `suspend_left()` timeout (`T_ASK_LIMIT=120000`) → `fall_asleep(SHUT_ANDROID_TIMEOUT,true)` → `PWR_DEEP`; stays deep (`core_test.c:107-110`). Watchdog/crash streaks: `board.c:147-178, 597-613, 635, 780` retains fault PC/LR/SP/IPSR in `.noinit` with checksum, escalates to resident bootloader after `CRASH_LIMIT=8` non-power resets, clears streak after `HEALTHY_MS=30000` or clean POR. Trial mode counts only ignition-on good-supply time (`trial.c:89-106`, `trial.h:12-33`, `board.c:783-798`). | **Correct** in model (`scenarios/reset.txt`, `scenarios/silent-host.txt`, `core_test.c:102-117`, `integrity_test.py:273-285, 311-331`, `trial_test.py:139-385`). Hardware recovery via USB/SWD still `[unknown]` (`docs/single-unit-runbook.md:34, 185`). |
| 3 | **Interrupted shutdown** | ACC return in `PWR_ASK/CONFIRM/SETTLE`: `suspending()` sends `01 FC CF 01` + `01 00 89 54` on first ask and calls `resume(T_KEY_WARM=2250)` (`power_mgr.c:445-449`). ACC return in `PWR_SUSPEND` deliberately finishes (`power_mgr.c:471-474`) and wakes on the following tick. Partial handshake (e.g. `5F` then silence): `suspend_left()` bounds the whole exchange when `suspend_timeout_s` is set (`power_mgr.c:412-416`), else `T_ASK_LIMIT=120000` / `T_CONFIRM_LIMIT=125000`; timeout increments `suspend_failed_cnt`, sends `01 FC CF 00`, calls `fall_asleep(SHUT_ANDROID_TIMEOUT,true)` (`power_mgr.c:450-457`). `PWR_FLAG_LOW_BATT_DEEP` / `low_batt_latched` blocks ACC-return resume (`power_mgr.c:447`) and forces `off=true` in `PWR_SUSPEND` (`:473`). `power_reply()` state machine `5F→CONFIRM`, `61→SETTLE`, `62→SUSPEND` (`power_mgr.c:486-494`). | **Correct** (`core_test.c:1627-1630, 1718-1723, 2146-2152, 2379-2439`, `image_test.py:247-260, 373-391`, `scenarios/silent-host.txt:4-9`, `docs/comparison.md:93, 97`). |
| 4 | **Voltage drop / brownout** | 1 ms PA1 supply sample (`board.c:488-489`, `byte_of(1)`). `power_supply()` (`power_mgr.c:223-249`) uses `low_off` (default 64), `low_on` (default 70, widened by `low_hyst_adc` ≤115, or calibrated mV), low debounce `low_ms` (`T_LOW=500` or `crank_max_ds*100`), recovery `ok_ms` (`T_OK=1200` or `crank_recover_ds*100`), minimum low duration `T_LOW_LEAST=1110`. Immediate PA13 silence on `power_dipped()` (`v<=low_off && age(low_since)>=T_GLITCH=5`, `power_mgr.c:250`, `core.c:2054`); short dip heals after `T_SOUND_BACK=3900` (`core.c:2056`). `monitor()` EMA filter, trend over `T_TREND=5000`, stuck-zero fault after `ADC_STUCK=50` zeros (`power_mgr.c:148-163, 228-230`). `crank_watch()` (`power_mgr.c:185-205`) counts dips in `T_CRANK_WINDOW=60000`, latches low battery when `crank_win_cnt>crank_max_retries` with `PWR_FLAG_CRANK_PROTECT`; `crank_held` mutes PA13 up to `T_CRANK_HOLD=300` after recovery (`power_mgr.c:232-234`). `PVD` at ~2.7 V VDD gates flash erase/program (`board.c:198-220`) and is tested (`image_test.py:167-189`). No hardware B+ brownout interrupt or comparator; no detection of a **frozen non-zero** ADC value while awake. | **Partial** — robust in model (`core_test.c:315-332, 1648-1658, 1734-1772, 1842-1887, 2101-2116`, `image_test.py:167-189`, `scenarios/power.txt:12-17`, `scenarios/low-supply.txt`), but relies on ADC/DMA liveness and VDD PVD only; electrical response is unverified. |
| 5 | **Battery disconnect** | Awake: supply falls to 0 → `power_dipped` → silence; after `low_ms` `c->low=true`, `drop_user_mute()`, `EVT_LOW_VOLT`, optional `latch_low` (`power_mgr.c:238-242`). `core_can_save()` (`core.c:2237`) blocks flash writes whenever `c->low` or `in.supply<=low_off`. With ACC on, host remains powered until ignition off (deliberate: `power_mgr.c:427-442` returns on `c->acc`); with `PWR_FLAG_LOW_BATT_DEEP`, `low_ends_run` (`power_mgr.c:170-172`) triggers shutdown at ignition-off via `ask_suspend()` (`:405`). Asleep with `PWR_FLAG_SLEEP_ADC`: single-shot PA1 samples every `sleep_adc_s` (`board.c:479-486`, `power_mgr.c:207-222`); `v==0` or conversion failure sets `converter_fault` and after `SLEEP_BAD_MAX=3` in a row → `SHUT_FAULT` or `SHUT_LOW_BATT` with `sleep_ms=0` (next `power_step` PWR_SLEEP calls `power_off()`). After latch, CAN/PA10 wakes refused (`power_mgr.c:340, 367-369`), ignition still wakes (`:516`). Whether the board/SoC actually stays alive long enough for any of this after B+ loss is hardware-dependent. | **Partial** (model: `core_test.c:1632-1639, 1667-1669, 2252-2277`, `battery_protection()` `core_test.c:2069-2086`, `image_test.py:327-370`, `scenarios/power.txt:37-50`). |
| 6 | **Comms failure (host UART1 / CAN UART2)** | Host: `core_byte()` 305-byte RX, `parse()` tries every start offset, XOR check, increments `bad_frames` (`core.c:1213-1242`); partial frame abandoned after `T_FRAME=100 ms`, one byte dropped then reparsed (`core.c:2297-2302`). DMA CH5 circular 512 B RX with HT/TC overflow detection → `uart_ovf` + `core_host_reset()` (`board.c:718-732`); `USART1` IDLE ISR wakes WFI (`board.c:95-101, 359`). TX ring `TX_SIZE=1024` drops whole frames when full (`core.c:93-104`); `BUS_TX_LIMIT=896` (`core_internal.h:35`, `core.c:1258-1267`). Heartbeat `06 20 n` missing for `heartbeat*1000+T_BEAT(500)` → `ask_reboot()` → power-cycle (`power_mgr.c:421-426`). CAN: DMA CH4 circular 512 B with monotonic wrap/overflow (`board.c:90-94, 735-769`), ISR `RXDNE`+error storm guard and re-arm (`board.c:102-122, 700-708`), `core_bus_reset()`/damaged-frame resync (`core.c:1268-1275, 1629-1729`), `bus_timeout()` with `T_BUS_FLUSH=6 ms` scaled to `24000/b` and `check_flush>=60 ms` under `POLICY_BUS_CHECK` (`core.c:1755-1786`), liveness watchdog `silent_s` + optional `0x2E 81 01 01 7C` reinit rate-limited to 5000 ms (`core.c:1883-1894`), passive auto-baud 6 bauds × 400 ms (`core.c:1829, 1906-1923`), loopback self-test 50 ms timeout (`core.c:1901-1905`). During first `PROBE_MS=10000` PA14 is SWCLK; queued CAN TX bytes are discarded and counted as `bus_tx_swd_dropped` (`board.c:16, 823-828`, `core.c:148-151`). | **Correct / Partial** — strong framing recovery (`core_test.c:49-90`, `bus_test.py:474-514`, `image_test.py:121-136, 192-207`), but 10 s SWD drop of CAN TX and 100 ms/byte partial-frame drain are deliberate limitations; CAN auto-ACK/liveness depend on opt-in config. |
| 7 | **MCU reset (unexpected / watchdog / software)** | `reset_evidence()` (`board.c:597-613`) reads `RCC(0x24)`, maps POR/IWDG/SW/unknown → `reset_cause=1/2/3/4`, increments `retained.boots`, breaks crash streak only on POR; `core_tick` first boot sets `last_wake_reason=WAKE_WATCHDOG` if `reset_cause==2` and logs `EVT_BOOT` (`core.c:2264-2268`). `core_init→power_init→cut(T_SUPPLY_COLD=200)` removes `PB14`, `PB3` and drives `PB15` high, so any MCU reset cuts host power for ≥200 ms + 1 s supply + 800 ms key (`power_mgr.c:495-502, 272-279, 462-468`). Host must re-handshake `01 AA 60/56` and `01 00 00` for trial confirmation (`trial.c:72-88`, `docs/single-unit-runbook.md:81, 157`). Bootloader handover `handover()`/`enter_bootloader()` (`board.c:232-264`) saves pending settings if `core_can_save`, mutes PA13/PB6, sets `boot_flag=1`, restores SWD pins, keeps host powered. | **Correct in model, `[unknown]` on hardware** (`core_test.c:2166`, `image_test.py:42-59, 138-151`, `integrity_test.py:273-285, 407-478`, `trial_test.py`). |
| 8 | **Android crash / host restart** | Any valid framed command calls `alive(c)` (`core.c:1226`), resetting `cycles`; `01 AA 56` additionally clears user mute (`core.c:549-556`). `0x7F` / `01 AA 70` → `ask_reboot` → amp hold → `cut(5000)` (`core.c:519-521, 557, 1178`, `power_mgr.c:422-426`). `CYCLE_LIMIT=10` within `T_ALIVE=7100 ms` stops repeated cycling and forces `PWR_OFF` (`power_mgr.c:436-438`, `scenarios/silent-host.txt:12-15`). With ignition off, unresponsive host hits `suspend_left()` and is forced off (`power_mgr.c:450-454`). Gaps: `alive()` is called for **any** valid frame, so a crashed-but-chatty host is not detected; no timeout on missing `01 00 00` (`c->ready=false`) while ignition is on → amp never starts (`core.c:1999`, `audio.c:12-14`) and sound stays muted indefinitely (safe, but no recovery/telemetry). | **Partial** |
| 9 | **Watchdog activation** | IWDG configured `board.c:636-645`: LSI enabled, prescaler `IWDG(4)=4`, reload `IWDG(8)=2500`, feed start; comment "About 5 s"; model formula `machine.py:518-520` with LSI=30 kHz gives ~5.34 s. Fed once per elapsed SysTick in main loop (`board.c:777`), during flash unlock (`:193`), image check loop (`:657`), and bootloader handover (`:236`). `flash_idle()` 4,000,000 polls (`board.c:182-185`), `ready_bits()` 48,000 polls (`:226-229`), `bus_tx_pin_enable()` 15 ticks (`:500-503`) are bounded well under ~5 s. `startup_test.py:42` deliberately models that if IWDG status never reports ready, start-up proceeds anyway; `machine.py:265-266` returns 0 for `IWDG+0xC`, so normal image tests never exercise real IWDG status bits. | **Partial** — run-time hang recovery correct in model; startup IWDG readiness unchecked (REL-02), no silicon timing measurement. |
| 10 | **Peripheral init failure** | `clock_setup()` retries ready bits then `reboot()` on PLL/HSE failure (`board.c:268-279`); `slow_down()` similarly (`:390-391`); `adc_setup()` retries `adc_start()` once then `reboot()` (`:299-321`); `startup_test.py:37-55` injects `pll`, `watchdog`, `adc`, `dma`, `retry` faults and asserts no `B14`/`C13` drive on failure and software reboot. `uart_setup()` (`board.c:348-362`) has no post-config check. Runtime PA3 conversion failure permanently disarms PA10 wake arming for that sleep (`board.c:455`, REL-01). Awake ADC freeze at a non-zero reading is not detected (`power_mgr.c:228-230`, REL-03). | **Partial** |
| 11 | **Delayed / missing wake-up** | Wake sources: ACC settled 20 ms; PA10 host-serial wake (`board.c:445-468`: PA3 sampled every 100 ms until 48 consecutive <114 ≈4.8 s, then EXTI10 falling-edge enabled; 7 edges set `in.host_wake`; requires `mask&0x40` and `PWR_SLEEP`); PA15 CAN EXTI wake (`board.c:79-89, 476-477`: ≥3 falling edges within 50 ms, gated by `CAN_FLAG_WAKE_EXTI` at `power_mgr.c:368`); sleep/deep-off timer (`power_mgr.c:291-307, 475-478`). `parked_wake_allowed()` (`power_mgr.c:337-359`) enforces `low_batt_latched`, `wake_limit_cnt` per `wake_window_m`, doubling cooldown `lock<<wake_locks` up to `WAKE_LOCK_DOUBLINGS=6` (max ≈4.5 months); `host_wakes>10` cuts supply (`power_mgr.c:370-373`, deep sleep ignores PA10); ACC return resets all counters (`power_mgr.c:514-515`). `PWR_WAKE` pulses power key low at `wait`, restores supply/host power at `wait+100`, calls `run()` at `wait+T_KEY_LOW(300)` (`power_mgr.c:479-483`). | **Partial** — bounded and guarded in model (`core_test.c:2051-2067, 2140-2145`, `bus_test.py:430-471`, `image_test.py:247-324`, `scenarios/wake.txt`), but PA3 ADC failure can disable PA10 for a sleep. |
| 12 | **Race / deadlock** | Interrupt/shared-state critical sections at `board.c:690-694` (`bus_clear`), `700-708` (ERRIEN re-arm), `709-715` (UART1 status), `736-746` (DMA snapshot), `830-836` (TX start), `842-844` (WFI); `compiler_barrier()` before publishing `bus_head`/baud queue (`core.c:726, 1058, 1071`); baud switch drains ring, flushes frames, disables IRQs, resets core and reconfigures UART2 (`board.c:563-576`). ISR `core_bus_tx` (`board.c:118`) only runs when `pa14_tx=true`, while the only unlocked main-loop `core_bus_tx` (`board.c:828`) only runs when `!pa14_tx`; main-loop TX path is inside `cpsid i` → no tail corruption. `core.resting` (`core.c:2311`) intentionally skips `bus_service()` for 1023/1024 ms asleep; `bus_ack_due` is cleared on sleep (`core.c:1870`). No unbounded or deadlocking loop found. | **Correct** (minor `bus_clear` counter-loss window at `board.c:689-694` vs `core.c:900` is benign). |
| 13 | **Unresponsive state** | No bound on `c->ready==false` while ignition is on if host keeps sending valid frames but never `01 00 00`: `announce()` is the only place setting `ready=true` and `amp_session` (`core.c:472-518`); `outputs()` blocks amp start when `!c->ready` (`core.c:1999`) and `audio_up()` fails → mute stays asserted. Battery impact bounded at ignition-off via `running()` (`power_mgr.c:442`). Host may request up to 1440 min (24 h) ACC-off grace via `0x7F` (`core.c:1177`), exceeding the 1800 s `rap_s` policy cap (stock-compatible). Thermal fan failsafe ON after `fan_failsafe_s` default 60 s without temperature (`core.c:742-759`). | **Partial** (safe, unbounded audio-silent state while ignition on). |
| 14 | **Unexpected power loss** | `changed()` sets `dirty`; `core_tick` (`core.c:2323-2333`) starts save only with `core_can_save()` and after `T_SAVE=2000` (immediate when `power!=PWR_RUN`), with `T_SAVE_GAP=10000` throttle while driving or after `SAVE_RETRIES=3` failures; `core_saved(false)` re-marks dirty (`:860-869`). `board.c:808-816` defers save during IR waveform, truncates buzzer after `MAX_BEEP_WAIT_MS=500`, and `handover()` saves pending settings (`:262`). `store.c:91-122` writes header/sequence/data/CRC and magic last across 4 pages, keeping current and short downgrade page; `store_load()` validates CRC and falls back part-by-part (`store.c:74-89`). | **Correct** (`core_test.c:181-270` cuts power at every flash operation; `image_test.py:75-98` power cuts, `167-189` PVD gate, `192-207` 30 ms erase latency; `preset_test.py:360-373`, `import_test.py:142`, `trial_test.py:364-385`). |

---

## 2. Timing analysis

### 2.1 Hardcoded delays, timeouts, debounce and watchdog constants

| Value | Constant / location | Role |
|---|---|---|
| ~5 s (LSI 30 kHz → ~5.34 s in model) | `IWDG(4)=4, IWDG(8)=2500` `board.c:638-644`; `machine.py:518-520` | Hardware watchdog. Fed each elapsed tick `board.c:777`. |
| 10,000 ms | `PROBE_MS` `board.c:16, 823` | PA13/PA14 debug/SWD grace; CAN TX discarded until trial confirm or this deadline. |
| 3 × 48,000 polls | `CHECK_TRIES, CHECK_PAUSE` `board.c:14, 655-659` | Startup image CRC retries, IWDG fed between tries. |
| 1,000 ms / 500 ms | `IMPORT_SAVE_MS, MAX_BEEP_WAIT_MS` `board.c:18, 774, 808-810` | Deferred first save after import/preset; max beep deferral before flash save. |
| 30,000 ms / 8 resets | `HEALTHY_MS, CRASH_LIMIT` `board.c:14, 780`, `:173-176, 635` | Crash-streak clear; bootloader fallback after 8 faults. |
| 48 × 100 ms ≈ 4,800 ms | `HOST_ARM_SAMPLES` `board.c:365, 451-463` | PA3 low window before EXTI10 PA10 wake arming. |
| 15 ticks (ms) | `board.c:500-503` | Bounded wait for USART2 TXC before PA14 AF1 switch. |
| 48000 polls | `ready_bits()` `board.c:226-229`, `flash_idle()` 4,000,000 polls `board.c:182-185` | Bounded peripheral/flash ready waits. |
| 20 ms / 500 ms | `T_ACC, T_ACC_LOST` `core_internal.h:19`, `core.c:2182-2185` | Ignition debounce. |
| 5 ms / 2,500 ms / 50 ms | `T_REVERSE, T_REVERSE_SHOWN, T_BRAKE` `core_internal.h:19-20`, `core.c:2205-2229` | Reverse/brake debounce and delayed report. |
| 10,055 ms | `T_MUTE_PIN` `core_internal.h:20`, `core.c:2062` | PA13 debug handover to mute output. |
| 3,000 / 4,500 / 90 / 3,900 / 900 ms | `T_SOUND, T_AMP_FREE, T_AMP_OFF, T_SOUND_BACK, T_SOUND_REVERSE` `core_internal.h:21`, `core.c:223, 2056, 2110` | Sound, amp, dip-recovery and reverse timings. |
| 200 / 5,000 / 1,000 / 800 / 85 ms | `T_SUPPLY_COLD, T_SUPPLY_CUT, T_HOST, T_KEY, T_FIRST` `core_internal.h:22, 26`, `power_mgr.c:462-483` | Power-on / power-cycle / power-key sequencing. |
| 7,100 ms / 10 cycles | `T_ALIVE, CYCLE_LIMIT` `core_internal.h:23`, `power_mgr.c:436-438` | Silent-host restart cap. |
| 30,000 / 1,400 / 120,000 / 3,000 / 125,000 ms | `T_ACC_OFF, T_OFF_SOON, T_ASK_LIMIT, T_REMIND, T_CONFIRM_LIMIT` `core_internal.h:24-25`, `power_mgr.c:412-416, 455-457` | RAP grace, host-suspend ask/confirm timeouts and reminder cadence. |
| 5,100 / 100 / 11,850 / 120,000 / 250 / 2,250 / 300 ms | `T_SUSPEND, T_SUSPEND_OFF, T_DEEP_OFF, T_DEEP, T_KEY_COLD, T_KEY_WARM, T_KEY_LOW` `core_internal.h:25-27`, `power_mgr.c:296-307, 471-483` | Suspend completion, deep-off, stock sleep, wake-key pulse. |
| 900 / 2,900 / 2,050 / 880 / 1,230 / 1,100 / 1,000 / 60 ms | `T_UNMUTE, T_TEMP_MUTE, T_TEMP_SOUND, T_PANEL, T_PANEL_AGAIN, T_PANEL_OFF, T_SHUTDOWN, T_BEEP` `core_internal.h:28`, `core.c:235, 249-255, 560-562, 2232-2235, 2038-2040` | Unmute lag, temporary mute, panel waits, soft-off, key beep. |
| 112 / 1,910 / 1,314 / 1,000 / 910 / 1,110 / 100 / 5 / 300 ms | `T_RADIO, T_RADIO_MUTE, T_IDLE_FIRST, T_IDLE_NEXT, T_RADIO_NEXT, T_LOW_LEAST, T_BEEP_AGAIN, T_GLITCH, T_CRANK_HOLD` `core_internal.h:29-32` | Idle-source notice, radio-mute, low-supply minimum and glitch/dip hold. |
| 500 / 1,200 ms | `T_LOW, T_OK` `core_internal.h:34`, `power_mgr.c:135-136` | Default low/recovery debounce. |
| 30 / 40 / 25 / 100 ms | `T_STEER, T_PRESS, T_PANEL_KEY, T_LIGHT` `core_internal.h:35`, `core.c:350, 394, 433, 2176` | Key/illumination debounce (`illumination`: 5 ms on, 900 ms off). |
| 2,000 / 10,000 ms, 3 retries | `T_SAVE, T_SAVE_GAP, SAVE_RETRIES` `core_internal.h:35`, `core.c:2329-2333` | Flash-save debounce/throttle. |
| 6 ms scaled to `24000/b`, ≥60 ms w/ bus check | `T_BUS_FLUSH, bus_flush_ms(), check_flush` `core_internal.h:35`, `core.c:1755-1765` | CAN partial-frame flush timeout. |
| 100 ms | `T_FRAME` `core_internal.h:35`, `core.c:2297-2302` | Host partial-frame timeout. |
| 30,000 / 1,000 / 1 / 5,000 / 5,000 ms; 50 zeros; 3 samples | `T_BUS_RUN, T_ACC_KEPT, T_SLEEP_RECHECK_S, T_TREND, T_CRANK_WINDOW, T_CAL_ARM, ADC_STUCK, SLEEP_BAD_MAX` `power_mgr.c:5-16` | Serial wake run cap, trend, crank window, calibration arm, ADC fault, sleep recheck. |
| 5 s / 120 s / 60 s / 15 min / 30 min / 48 h / 72 h / 30 / 15 / 10 s | `power_policy_profile()` presets `power_mgr.c:37-52`, `SLEEP_DEFAULT_M` `:15` | Configurable suspend timeout, wake cooldown, fast sleep, max park, sleep ADC, crank debounce. |
| 300,000 ms / 15,000 ms slice / 5,000 ms prompt / 1,500 ms answer / 60,000 ms talk | `TRIAL_MS, TRIAL_MARKS, TRIAL_PROMPT_MS, TRIAL_ANSWER_MS, TRIAL_TALK_MS` `trial.h:12-33`, `trial.c:72-105` | Trial confirmation budget. |
| 5,000 ms | `core.c:905`, `power_mgr.c:627` | `F4 04` confirm arm, `F6 0A` calibration arm. |
| 5,000 / 150 / 50 / 400 × 6 / 150 ms | `core.c:1543, 1879, 1888, 1902, 1911-1921` | Auto-ACK dedup, stuck-key, CAN liveness reinit, loopback, auto-baud probe. |
| 1,500 ms | `core.c:2173` | Hardware bootloader key chord. |

### 2.2 Races and unbounded waits

* **No unbounded loop in production firmware**: all polls/bus drains are bounded (`board.c:182-185, 226-229, 500-503, 566-569`, `core.c:1213-1237, 1693-1728`), and the main loop sleeps via WFI with 1 ms SysTick (`board.c:839-845`). Watchdog bounds total hangs to ~5 s.
* **Time-as-state races avoided by exact-equality checks**: `age(c,c->since)==c->wait`, `==c->wait+100` (`power_mgr.c:480-481`), `age(c,c->off_since)==T_OFF_NOTICE` (`power_mgr.c:441`, `core.c:243`), `age(c,c->low_at)==T_OFF_NOTICE` (`power_mgr.c:243`) rely on `c->now` incrementing by exactly 1 per `core_tick` (`core.c:2269`) — valid for this architecture, fragile if tick stepping ever changes.
* **32-bit wrap mitigation**: `hold_ages()` clamps long-lived timestamps when age > `0x40000000` (`core.c:2134-2153`), `age()` uses unsigned subtraction (`core.h:335`, `core_internal.h:43`), `core_sat_inc16`/`sat16` saturate counters (`core.c:108, 730`), `adapter` sequence uses signed wrap comparisons (`core.c:42`, `power_mgr.c:104, 286`). Tested at `core_test.c:98-100, 1679-1683, 304-305`.
* **Bounded but slow**: stalled host frame clears at 1 byte / 100 ms (`core.c:2297-2302`), up to ~30 s for a full 305-byte buffer; if new bytes arrive while full, `core_byte()` resets `rx_length=0` (`:1239`), losing the partial frame.
* **Intentional long waits**: trial 300 s counted only when ignition on and supply good (`trial.c:89-105`); `wake_cooldown_s<<wake_locks` up to 64×60 s ≈4.5 months while bus never rests (`power_mgr.c:342-355`); `0x7F` host ACC-off grace up to 24 h (`core.c:1177`); `c->ready` unbounded while ignition on (REL-04).
* **CAN baud-switch drain race** (`board.c:565-575`): bytes arriving after `bus_end` snapshot and before `cpsid i` are discarded by `core_bus_reset`; bounded, low impact.
* **ISR/main shared tail**: verified **not** a race (see §1 row 12).

---

## 3. Test coverage assessment

Executed read-only during this audit (host C binaries built from the current working tree):
* `./build/n32g031-core-tests` → `core and storage: ok`, including 3 h parked 3-profile × 2-bus-rate runs (`5 wakes, host on 1.6%` / `30 wakes, host on 9.8%`).
* `./build/openfyt-scenario` on `reset.txt`, `silent-host.txt`, `power.txt`, `wake.txt`, `low-supply.txt` → all passed (7/9/22/8/5 checks).

| Failure scenario | Exercised by | Strength / gap |
|---|---|---|
| Rapid ignition ON/OFF & `7E` hold | `core_test.c:104-105, 2232-2235, 2475-2498`, `scenarios/audio.txt`, `scenarios/wake.txt:1-14`, `scenarios/simultaneous.txt`, `tests/compare.py:81-98, 145-157, 195-197` | Strong C/model; no physical timing capture. |
| Repeated boot/shutdown | `scenarios/reset.txt:1-23`, `core_test.c:102-117`, `core_test.c:2166`, `image_test.py:42-59`, `integrity_test.py:261-331`, `trial_test.py:139-385` | Strong. `reset` in `scenario.c:200-208` keeps settings and inputs but **does not** emulate `.noinit` retained streak, IWDG or pin power-drop transients. |
| Interrupted shutdown | `core_test.c:1627-1630, 1718-1723, 2146-2152, 2379-2439`, `image_test.py:247-260, 373-391`, `scenarios/silent-host.txt`, `tests/compare.py:152-156` | Strong. |
| Voltage drop / crank / brownout | `core_test.c:315-332, 1648-1658, 1734-1772, 1842-1887, 2051-2115`, `battery_protection()`, `scenarios/power.txt:12-17`, `scenarios/low-supply.txt`, `image_test.py:167-189` (`pvd_blocks_flash`), `192-207` (`erase_latency_rx`), `327-370` | Strong in model; **PVD is modeled as a boolean** (`machine.py:267-268`), no analog brownout ramp or divider settling test. `docs/power-bench-validation.md:72-74` bench procedure unexecuted. |
| Battery disconnect / sleep ADC | `core_test.c:1632-1639, 1667-1669, 2245-2277`, `phase3_hardening()` `2320-2333`, `image_test.py:327-370` (`adc_dead`), `scenarios/power.txt:37-50` | Strong in model; no real current measurement (`docs/power-bench-validation.md:52-62`). |
| Comms failure | `core_test.c:49-90, 2279-2298`, `bus_test.py:474-514`, `image_test.py:121-136, 192-207`, `control_test.py`, `CompanionTests.java:259-353, 413-437`, `PowerTests.java:36-109, 115-219` | Strong; `start_up` UART rate limits and IWDG interplay modeled only. |
| MCU reset / bootloader / trial | `integrity_test.py:261-542` (bit flips, 3-failure handover, 8-fault fallback, original bootloader), `trial_test.py:139-385` (silent host, dead TX/RX, chatty deaf host, power cycles, low supply, cut every flash write), `image_test.py:138-151` | Strong in model; hardware USB/SWD restore unproven (`docs/single-unit-runbook.md:34, 185`). |
| Android crash / unresponsive host | `scenarios/silent-host.txt:12-15` (heartbeat miss → power cycle), `core_test.c:2146-2152`, `trial_test.py:139-203`, `CompanionTests.java:259-353` (command timeout 15 s in `AudioControl.java:56`, service reopen 5 s in `FytServiceClient.java:162`) | Partial — heartbeat-absent-but-chatty host and missing `01 00 00` not directly tested. |
| Watchdog activation | `core_test.c:2166` (reset_cause=2 → `WAKE_WATCHDOG`), `integrity_test.py:317-331` (LSI 30k/60k, no spurious reset in 3 s), `startup_test.py:18-19, 42-53` | Weak on **IWDG readiness failure**: `machine.py:265-266` returns 0 for `IWDG+0xC`, so only the subclassed `Startup` test injects it. No test of a real >5 s main-loop hang. |
| Peripheral init failure | `startup_test.py:37-55` (`pll`, `watchdog`, `adc`, `dma`, `retry`), `integrity_test.py:334-352` (bad length/truncation), `core_test.c:1656-1658` (ADC stuck-0) | Covers cold boot only; **runtime ADC freeze at non-zero** and **PA3 single-shot failure** untested. |
| Delayed / missing wake-up | `core_test.c:1962-2003, 2051-2099, 2117-2135, 2245-2277, 2379-2436`, `bus_test.py:430-471`, `image_test.py:247-324, 327-370`, `scenarios/wake.txt`, `scenarios/power.txt` | Strong in model; PA10 wake arming ADC-failure injection untested. |
| Race / deadlock | `bus_test.py:412-427` (late ACK must not prevent WFI), `image_test.py:192-207` (30 ms erase), `core_test.c:181-208` | Strong for modeled interrupt ordering; machine model **does not preempt interrupts** (`machine.py:5-7`), so real NVIC preemption races are not proven. |
| Unexpected power loss | `core_test.c:190-208` (power cut at every flash op), `image_test.py:75-98`, `preset_test.py:360-373`, `import_test.py:142`, `trial_test.py:364-385` | Strong. |

**Explicitly untested / gaps**
1. Physical electrical measurements of all kinds (current, B+ divider accuracy, crank dip waveform, ADC stabilization `t_STAB`, IWDG LSI tolerance, wake latency on silicon) — `docs/power-bench-validation.md:3, 52-86`, `docs/single-unit-runbook.md:194`.
2. PA10 host-serial wake ADC failure (`HOST_ADC_FAILED=255`) during arming.
3. Frozen non-zero ADC/DMA value while awake.
4. Non-power-cycle watchdog hang in the full application (only startup subclass injects IWDG status failure).
5. Host that sends valid frames but never `01 00 00` for extended ignition-on periods.
6. Real preemption ordering between `bus_handler` (IRQ 17), `wave_handler` (IRQ 36), `dma_bus_handler` (IRQ 10), `host_handler` (IRQ 16), SysTick (priority 3 set at `board.c:674`).
7. `docs/audit/check.py:1-69` is an **oracle for the prototype `openfyt-sim`** (`CMakeLists.txt:15-27`), not the N32G031 firmware; its 100,000 synthetic snapshots do not test MCU failure recovery.
8. `docs/single-unit-runbook.md:11` ("a build from 2026-12-26 made CAN volume keys stick; the fix has not been confirmed on the unit") and `:170-185` failure table are operational runbook procedures, not automated tests.

---

## 4. Confirmed defects and potential risks

No **P0** confirmed: no path found that bricks the bootloader or leaves the vehicle battery unprotectable in the modeled default configuration; all persistent writes are CRC/magic protected and bounded by IWDG.

| ID | Severity | Classification | Exact evidence | Description |
|---|---|---|---|---|
| REL-D1 | **P2** | Confirmed (source) | `board.c:451-467` (`HOST_ADC_FAILED=255` at `:365`) | A single failed PA3 single-shot ADC conversion sets `host_low_samples=255`. The arming condition `host_low_samples<48` can never be true again for that sleep; PA10 host wake is permanently disarmed until sleep ends or ACC/CAN wakes the unit. No fault counter or telemetry reports the PA3 failure. Intentional retry-bounding comment at `:454`, but no recovery or diagnostic. |
| REL-D2 | **P2** | Confirmed (source + test gap) | `board.c:638-645`; `startup_test.py:18-19, 42-53`; `machine.py:265-266` | IWDG PVU/RVU readiness from `ready_bits()` is ignored. If LSI/IWDG status never reports ready, startup proceeds anyway (explicitly modeled by `startup_test.py:42` "Like the original, start-up goes on without a watchdog that never reports ready"), leaving either no hang protection or an unconfigured default reload (~0.55 s at 30 kHz) without any health indication. Normal tests cannot catch this because `machine.py` always returns 0 for `IWDG+0xC`. |
| REL-D3 | **P2** | Potential risk (hardware-dependent) | `board.c:488-489`; `power_mgr.c:228-230`; `core.c:2237` | Awake supply monitoring only detects stuck **zero** (`adc_zero_streak==50`); there is no DMA/ADC conversion-freshness check. A frozen non-zero ADC result (DMA stall, stuck divider) would keep `c->low=false`, suppress `power_dipped`, permit flash writes and defeat awake battery protection. Sleep single-shot sampling is independent and can still protect asleep (`power_mgr.c:207-222`). |
| REL-D4 | **P2** | Confirmed design gap | `core.c:1226, 472-518, 1999`; `audio.c:12-14`; `power_mgr.c:421` | No timeout on `c->ready==false` while ignition is on. A host that sends valid framed traffic (so `alive()` fires) but never `01 00 00` leaves audio muted and amplifier permanently off. Fail-safe (silent/amp off), but unbounded and not surfaced as a fault. `CYCLE_LIMIT` and `suspend_timeout_s` only bound full silence or ignition-off. |
| REL-D5 | **P2/P3** | Potential risk (stock-compatible) | `core.c:1177`; `core_internal.h:24` | Host `0x7F hi lo` can request up to 1440 min (24 h) ACC-off grace (`off_limit=minutes*60000-2000`), far exceeding the `rap_s` policy maximum of 1800 s (`power_policy_valid` `power_mgr.c:100` / `docs/power-management.md:95`). A misbehaving host can keep the vehicle loaded for a day after ignition-off unless low-voltage protection intervenes (which is checked at `power_mgr.c:442`). |
| REL-D6 | **P3** | Confirmed minor | `power_mgr.c:295-307` | `plan_sleep()` sets `sleep_end=SHUT_FAST_SLEEP_EXP` before checking `!suspends(c)`; when `0A` bit 6 is clear (full power-off) it sets `sleep_ms=T_DEEP_OFF` but leaves `sleep_end=SHUT_FAST_SLEEP_EXP`, so `F6 07`/`F3` history mislabels the shutdown reason. |
| REL-D7 | **P3** | Confirmed minor | `power_mgr.c:313, 370-373` | `power_off()` called from `woken()` on `host_wakes>10` sets `c->power=PWR_DEEP` directly instead of `enter(c,PWR_DEEP)`; `c->since` is not updated. `rest()` was already called on entering sleep so outputs are safe. `EVT_WAKE_REFUSED` is logged (`went_down`), but no `EVT_DEEP`, causing a shutdown record without a state-transition event. |
| REL-D8 | **P3** | Confirmed minor | `core.c:2297-2302, 1238-1242`; `core_internal.h:35` | Incomplete host frame drains one byte per `T_FRAME=100 ms`; a stalled full 305-byte buffer needs up to ~30 s to clear, and if new bytes arrive while full `rx_length` is zeroed, dropping in-flight data. |
| REL-D9 | **P3** | Documentation drift | `docs/comparison.md:174`; `core.c:485`; `docs/power-bench-validation.md` (absent PA10 wake section) | `docs/comparison.md:174` still says "No clock frame is sent", while current `announce()` sends `0D` + 6 bytes once after a full host power cycle (verified by `core_test.c:2501-2508`). `docs/power-bench-validation.md` does not cover the newly added PA10 host-serial wake (`board.c:443-468`) or `host_wake_hold` gating (`core.c:610, 647`), so bench validation of those paths has no procedure. |

**Ruled out during analysis (not defects)**
* `host_wakes` uint8 wrap: after `power_off()` sets `PWR_DEEP`, `woken()` requires `c->power==PWR_SLEEP` for `host=true` (`power_mgr.c:364`), so PA10 cannot increment the counter in deep sleep; ACC returns reset it (`power_mgr.c:514`).
* `host_wake_hold` stale `run_start_at` on ACC return: `input_changes()` calls `power_on_acc()` at `core.c:2200` before `power_step()`, and `power_on_acc()` sets `run_start_at=c->now` (`power_mgr.c:511`), so the 1230 ms settle window holds (`core_test.c:2403-2416`).
* ISR vs main `core_bus_tx` tail race: ISR path gated by `brd.pa14_tx` (`board.c:118`), unlocked main path gated by `!brd.pa14_tx` (`:828`), locked main path inside `cpsid i` (`:830-836`).
* `rest()` not clearing `out.supply`: `cut()`/`fall_asleep()` handle supply explicitly (`power_mgr.c:277, 313, 321`).

---

## 5. Prioritized improvement proposals

### REL-01 — Recoverable PA10 wake arming
* **Current implementation**: `host_activity()` samples PA3 every 100 ms; `sleep_adc_sample()` failure sets `host_low_samples=HOST_ADC_FAILED(255)` (`board.c:365, 451-467`).
* **Problem**: one transient conversion failure permanently disables PA10 wake for the rest of sleep without logging.
* **Evidence**: `board.c:455-457`, `defects REL-D1`; no test injects PA3 failure.
* **Proposed improvement**: cap consecutive PA3 failures (e.g. 3), then re-attempt armed sampling every `sleep_adc_s` or 1 s, and add a `host_arm_fault` bit/counter to `PowerState`/`F6 05`.
* **Expected benefit**: PA10 host wake survives a transient ADC glitch; fault becomes observable.
* **Performance impact**: at most one extra 100 ms sample per retry period asleep (few hundred instructions in model).
* **Compatibility risk**: low; wake threshold/timing unchanged for healthy ADC.
* **Complexity**: low; **Risk**: low; **Dependencies**: `PowerState` layout/`F6` reply stability, `docs/power-management.md:67`.
* **Verification**: new `image_test.py` test injecting one `adc_dead` sample during PA3 arming and asserting 7 PA10 edges still wake; `core_test.c` check of fault counter.

### REL-02 — Verify IWDG startup readiness
* **Current implementation**: `board.c:638-645` ignores `ready_bits()` return for PVU/RVU/OVU.
* **Problem**: watchdog may be absent or misconfigured without any indication (`REL-D2`).
* **Evidence**: `board.c:638-645`, `startup_test.py:42-53`, `machine.py:265-266`.
* **Proposed improvement**: require PVU/RVU ready within a bounded deadline; if not, record a retained fault and take a controlled software reboot / bootloader handover (after bounded retries); model IWDG status bits faithfully in `machine.py`.
* **Expected benefit**: no silent loss of hang protection.
* **Performance impact**: negligible at boot.
* **Compatibility risk**: medium — a chip with slow LSI startup may reboot more than the original; needs bench LSI characterization.
* **Complexity**: medium; **Risk**: medium (boot-loop possibility if retries unbounded); **Dependencies**: `docs/power-bench-validation.md` LSI/IWDG measurement.
* **Verification**: `startup_test.py` extended case with persistent IWDG-not-ready asserting bounded handover without driving B14; `integrity_test.py:317-331` re-run.

### REL-03 — Awake ADC freshness / frozen-value detection
* **Current implementation**: `sleep_adc_sample()` reports `supply_failed` asleep; awake `in->supply=byte_of(1)` unconditionally and only zero-streak faults (`board.c:488-489`, `power_mgr.c:228-230`).
* **Problem**: frozen non-zero DMA/ADC value disables low-voltage protection while awake (`REL-D3`).
* **Evidence**: `board.c:300-318, 488-489`, `power_mgr.c:228-230`, `core.c:2237`.
* **Proposed improvement**: have `board.c` set `supply_sampled`/`supply_failed` or expose a DMA scan-completion counter; treat no fresh conversion for N ms as `adc_fault`, gate flash saves and apply fail-safe low-supply policy.
* **Expected benefit**: awake battery protection survives ADC/DMA stall.
* **Performance impact**: one counter/tick; negligible.
* **Compatibility risk**: medium — must not false-trigger on the real chip's ADC timing (unmeasured `t_STAB`).
* **Complexity**: medium; **Risk**: medium; **Dependencies**: physical ADC/DMA validation (`docs/power-bench-validation.md` §3-4).
* **Verification**: `image_test.py` new test freezing `m.analog[1]` DMA writes non-zero; assert `adc_fault` and `!core_can_save`.

### REL-04 — Bounded host-not-ready handling and diagnostics
* **Current implementation**: `c->ready` set only by `announce()` (`core.c:472-518`); `alive()` fires on any valid frame (`core.c:1226`); `outputs()` blocks amp until ready (`core.c:1999`).
* **Problem**: chatty-but-broken Android leaves audio silently disabled indefinitely with ignition on (`REL-D4`).
* **Evidence**: `core.c:472-518, 1226, 1999`, `audio.c:12-14`, `power_mgr.c:421`.
* **Proposed improvement**: after `T_ALIVE` + configurable grace of no `01 00 00` while `01 AA 60/56` keeps arriving, re-send `core_prompt()`/`01 00 00` request and log a distinct `EVT_`; optionally allow `host_wake_hold`-style retry of `announce()` on heartbeat. Keep hard power-cycle behavior opt-in to avoid stock regressions.
* **Expected benefit**: faster recovery from Android crash where state request is lost; observability.
* **Performance impact**: one periodic check per second.
* **Compatibility risk**: medium — extra frames on the host link can break stock-equivalence comparisons (`tests/compare.py`); should be opt-in policy flag.
* **Complexity**: medium; **Risk**: low; **Dependencies**: `tests/compare.py` acceptance review.
* **Verification**: `core_test.c` new test sending `01 AA 60` for > T_ALIVE without `01 00 00`, asserting prompt/fault; `scenario_test.py` replay unaffected.

### REL-05 — Cap host-requested ACC-off grace under battery protection
* **Current implementation**: `0x7F hi lo` allows up to 1440 min off_limit (`core.c:1177`).
* **Problem**: 24 h grace exceeds `rap_s` max 1800 s (`REL-D5`).
* **Evidence**: `core.c:1177`, `power_mgr.c:100`, `docs/power-management.md:95`.
* **Proposed improvement**: clamp to a safe configurable maximum when `PWR_FLAG_SLEEP_ADC`/low-battery protection is active, or enforce a hard capped wake-up check via sleep ADC; keep stock limit when `PowerPolicy` is all-zero.
* **Expected benefit**: prevents a misbehaving host from defeating battery protection after ignition-off.
* **Performance impact**: none.
* **Compatibility risk**: medium — stock behavior preserved only in STOCK profile; document deviation.
* **Complexity**: low; **Risk**: low; **Dependencies**: product decision on maximum grace.
* **Verification**: `core_test.c` `0x7F 05 00` (20 h) with BALANCED profile asserting clamp; `tests/compare.py` stock case `suspend delay applies once` unchanged.

### REL-06 — Correct `power_off()` bookkeeping and `plan_sleep()` reason
* **Current implementation**: `power_off()` sets `c->power=PWR_DEEP` without `enter()` (`power_mgr.c:313`); `plan_sleep()` leaves `sleep_end=SHUT_FAST_SLEEP_EXP` for `!suspends(c)` (`:295-296`).
* **Problem**: stale `c->since` and mislabeled `F6 07` shutdown reason (`REL-D6`, `REL-D7`).
* **Evidence**: `power_mgr.c:291-307, 313, 370-373`, `power_mgr.c:673-674, 677-693`.
* **Proposed improvement**: call `enter(c,PWR_DEEP)` in `power_off()`, set `pm->sleep_end=SHUT_IMMEDIATE` when `!suspends(c)`, and log `EVT_DEEP` on the `host_wakes>10` shutdown.
* **Expected benefit**: accurate timers and diagnostics; zero behavioral change.
* **Performance impact**: none.
* **Compatibility risk**: very low (only `c->since` and telemetry reason change).
* **Complexity**: low; **Risk**: low; **Dependencies**: verify `core_test.c:2432-2435` and `timers_and_history()` still pass.
* **Verification**: `core_test.c` `F6 0C` timer and `F6 07` history assertions for full power-off and 11th PA10 wake.

### REL-07 — Faster host partial-frame recovery
* **Current implementation**: T_FRAME=100 ms drops one byte per timeout (`core.c:2297-2302`), `core_byte()` resets `rx_length=0` when full (`:1239`).
* **Problem**: stalled damaged frame lingers up to ~30 s and can discard fresh traffic (`REL-D8`).
* **Evidence**: `core_internal.h:35`, `core.c:1213-1242, 2297-2302`.
* **Proposed improvement**: on T_FRAME expiry, discard up to the next `0x88 0x55` header (bounded by `rx_length`) instead of only one byte, and protect a valid newly completed frame when resetting an overflowed buffer.
* **Expected benefit**: recovery in ≤100 ms rather than tens of seconds.
* **Performance impact**: O(305) once per stalled frame; `core_test.c:69-90` fuzz budget unaffected.
* **Compatibility risk**: low; damaged frames are already counted/dropped.
* **Complexity**: low; **Risk**: low; **Dependencies**: `link_rules()`/`hostile_input()` tests.
* **Verification**: new `core_test.c` test feeding 300 bytes starting `88 55 01 00` then a valid frame after 100 ms; assert valid frame answered before 300 ms.

### REL-08 — Physical bench validation of power-failure paths (process, highest external priority)
* **Current implementation**: all electrical/crank/wake/watchdog claims come from the emulator and C tests.
* **Problem**: `docs/power-bench-validation.md:3, 52-86` explicitly unexecuted; `docs/single-unit-runbook.md:194` "emulator has not been compared with the real chip".
* **Evidence**: `board.c:1-3`, `docs/power-bench-validation.md:3, 52-62`, `docs/single-unit-runbook.md:11, 34, 185, 194`.
* **Proposed improvement**: execute §3-6 on a current-limited bench supply: calibrate PA1, fill the current matrix, scope crank dip/pop-free sequencing, test 3-sample sleep battery protection, wake-loop lock, CAN/PA10 wake, IWDG LSI tolerance, and USB trial rollback; add PA10 wake steps to the guide.
* **Expected benefit**: converts `[emulator]`/`[unknown]` reliability claims into measured facts.
* **Performance impact**: none on firmware.
* **Compatibility risk**: none; **Complexity**: high (bench only, single unit); **Risk**: hardware damage if current limit guessed — follow `docs/single-unit-runbook.md:42-46`.
* **Dependencies**: bench supply, DMM, scope, 3.3 V UART adapter, stock USB stick.
* **Verification**: completed `docs/power-bench-validation.md` tables and updated `docs/single-unit-runbook.md` baseline.

### REL-09 — Update stale reliability documentation
* **Current implementation**: `docs/comparison.md:174` says "No clock frame is sent"; `docs/power-bench-validation.md` omits PA10 wake.
* **Problem**: descriptions disagree with working tree and omit newly added wake path.
* **Evidence**: `core.c:485`, `core_test.c:2501-2508`, `board.c:443-468`, `power_mgr.c:337-393`.
* **Proposed improvement**: correct `docs/comparison.md:174`, document PA10 wake arming/failure modes and `host_wake_hold` gating in `docs/power-management.md` and `docs/power-bench-validation.md`.
* **Expected benefit**: accurate operational expectations and test procedures.
* **Performance impact**: none; **Compatibility risk**: none; **Complexity**: low; **Risk**: none; **Dependencies**: REL-01 and REL-08 outcomes.
* **Verification**: doc cross-check against current `core.c`/`board.c` and `scenario_test.py`.

---

## 6. Summary of verdicts

* Strongest recovery paths (source + model): ignition debounce/rapid cycles, repeated boot/shutdown, interrupted shutdown, sleep ADC battery protection, wake-loop guard, crash-streak/trial bootloader handover, power-cut-safe settings, CAN framing/overflow/liveness.
* Main weaknesses: PA10 wake arming single-point ADC failure (P2), unchecked IWDG startup readiness (P2), no awake ADC freshness check (P2), no host-not-ready timeout while ignition on (P2), 24 h `0x7F` grace vs battery policy (P2/P3), minor telemetry/bookkeeping issues (P3), and **complete absence of physical measurements** (process P1 for deployment confidence).
