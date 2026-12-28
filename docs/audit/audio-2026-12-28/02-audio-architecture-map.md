# Deliverable 2 — Audio Architecture Map

## 1. Complete signal-flow diagram (verified control plane + unknown audio plane)

The solid path is **evidenced in this repository**. The dashed region is the **physical
audio path outside this repository**; its internals are explicitly unknown.

```mermaid
flowchart TD
    subgraph ANDROID["Stock FYT Android (vendor image — NOT in repo)"]
        APP["Media / Nav / Phone / BT / USB apps"]
        AF["Android Audio Framework / AudioFlinger / AudioPolicy<br/>UNVERIFIED — no HAL/XML/library in repo"]
        SRV["Stock FYT host services<br/>serialise 01 xx commands"]
        COMP["OpenFYT Companion APK<br/>F0-F4 config, F1 05 user mute,<br/>ReverseDucking focus request"]
        APP --> AF
        COMP --> SRV
        SRV <-->|"01 xx / AA xx / F0-F6"| LINK
        AF -.->|"unknown codec / DSP / mixer<br/>tda7708_7708L(0), dsp41<br/>= unverified strings only"| CODEC
    end

    subgraph MCU["N32G031 Cortex-M0 @48MHz — OpenFYT-MCU (THIS REPO)"]
        LINK["USART1 PA9/PA10 115200 8N1<br/>88 55 LEN PAYLOAD XOR<br/>core.c:99-111,1258-1288"]
        PARSE["parse() / heard_in()<br/>core.c:1255-1288,998-1007"]
        CORE["Core state machine 1 kHz<br/>core_tick() core.c<br/>inputs: PB12/PB2/PA1/PA3/PA10/CAN"]
        POLICY["Settings 412 B @0x0800E000<br/>Policy 24 B @+204<br/>AudioOptions 24 B @+348<br/>store.c, core.h:111-126"]
        AUDIO["audio.c<br/>audio_options_valid, audio_up,<br/>audio_reverse, audio_gain,<br/>audio_amp_state, audio_record/diag/stats"]
        PWR["power_mgr.c<br/>dip latch, crank hold,<br/>sleep/wake/suspend, IPM"]
        OUT["outputs() core.c:2002-2137<br/>amp_drive/amp_hold core.c:1959-1972"]
        APPLY["apply() board.c:577-654<br/>pin()/gain_pins() board.c:68-90"]
        PINS["GPIO BSRR/CRL<br/>PB6 PB13 PA13 PB7 PF0/PF1<br/>PA11/PA12 PA14"]
        DIAG["F2 70B / F4 09 / F4 0A / F3<br/>audio.c:132-179, core.c:885-903"]
        LINK --> PARSE --> CORE
        POLICY <--> CORE
        CORE <--> AUDIO
        CORE <--> PWR
        CORE --> OUT --> APPLY --> PINS
        AUDIO --> OUT
        AUDIO --> DIAG --> LINK
    end

    subgraph HW["Physical audio hardware — UNIDENTIFIED"]
        MUTE["PB6 sound enable / PA13 second mute<br/>polarity & load UNMEASURED"]
        AMP_EN["PB13 AMP_CON / PB7 antenna<br/>IC, power, protection UNKNOWN"]
        GAIN["PF0/PF1 2-bit global gain G0..G3<br/>direction & dB UNMEASURED"]
        CODEC["Codec / DSP / amplifier<br/>NO I2S/TDM/I2C/SPI/DAC on MCU"]
        SPK["Vehicle speakers<br/>layout & Ohms UNKNOWN"]
        MUTE --> CODEC
        AMP_EN --> CODEC
        GAIN --> CODEC
        CODEC --> SPK
    end

    PINS --> MUTE & AMP_EN & GAIN
    AF -.->|"analog / digital audio bus<br/>not observable here"| CODEC
```

### Parallel alternative paths (documented, same control plane)

1. **Application → stock Android audio framework → stock vendor codec/DSP → amplifier →
   speakers**: the actual audio-signal path; not present in this repo (unknown codec,
   sample rate, bit depth, buffer size, routing).
2. **Application / FYT host service → USART1 → MCU → PB6/PA13 mute + PB13 amp + PF0/PF1
   gain → external amplifier**: the control path actually implemented here.
3. **Companion app → USB → `F1 05` / `F4 0B-0C` / `F1 00-04` → MCU policy/options →
   next `outputs()` tick → GPIO**: configuration path.
4. **CAN-box (`USART2`) → `F5 06` / `VEH_REVERSE` → `audio_reverse()` → gain/mute
   arbitration** (`core.c:1607-1622`, `audio.c:17-19`, `core.c:2009,2044-2047`).
5. **Buzzer bypass**: `PA12` 2 kHz buzzer / `PA11` IR (`board.c:152-175,650-653`) operate
   independently of PB6/PA13 mute (`specifications/head-unit.md:56,157`); shares `TIM6`
   with IR (`MAX_BEEP_WAIT_MS=500`, `board.c:849-861`).

## 2. Component inventory (responsibility, boundaries, ownership)

| # | Component | Exact anchors | Responsibilities | Dependencies / inputs → outputs | Config source | Init / shutdown | Error handling / ownership |
|---|---|---|---|---|---|---|---|
| 1 | Android audio apps & framework | Not in repo (Agent 3 §1) | Media, navigation, telephone, BT/USB audio, focus | → stock vendor audio stack; no source in repo | Stock vendor image | Unknown | Unknown — `AIP-002`, `AND-010` |
| 2 | Stock FYT host link service | `specifications/head-unit.md:76-123` | Sends `01 xx`, `AA xx`, F0-F6; expects state replies | USART1 115200 8N1 → MCU `parse()` | Stock Android; ~140 unreproduced codes (`README.md:45-56`) | Host up `01 AA 60`/`56` | Heartbeat `06 20 n` (`specifications/head-unit.md:38`); 7.1 s no-report power-cycle (`:35`) |
| 3 | Companion APK audio classes | `android/src/org/openfyt/companion/AudioControl.java:59-83`, `AudioData.java:11-15,43-50,77-99`, `AudioScreen.java:73-81`, `PolicyScreen.java:155-174`, `ReverseDucking.java:37-66`, `MainActivity.java:791-794,935-1028`, `OpenFytProtocol.java:44-69,294-347,367-396,433-434,619` | F1 05 user mute, F1/F4 policy/options editing, backup/restore, transient focus ducking, F2 timeline UI | USB link → F0-F4; reads F2/F4; never writes Android stream volume (`ReverseDucking.java:11`) | Android preferences + MCU readback | Connection epoch/queue invalidation (`SerialLink.java:329-351`) | Stale APK warning: bundled `OpenFYT-Companion.apk` still contains deleted `DrivingStateBridge` (`acf9f67`) |
| 4 | Host framing/parser | `core.c:99-111,997-1007,1255-1288` | `88 55 LEN_HI LEN_LO PAYLOAD[1..300] XOR`; `heard_in()` excludes F0-F6/EB from trial liveness | USART1 RX → Core commands, `heard_in()` | Compile-time | Reset on frame boundary | `T_FRAME` partial-frame recovery (`REL-014`); `parse()` RX-drain bound (`PERF-006`) |
| 5 | Core state machine | `core.h:187-189,258-299,343`, `core.c:2176-2195` (age clamp), `core_tick()` | Power/sound/amp/mute arbitration; `hold_ages()` wrap clamp every 1,048,576 ms | ADC/CAN/link/Settings → `Outputs`, `AudioLog`, events | `Policy` + `AudioOptions` | `PWR_OFF..PWR_WAKE` (`power_mgr.h:13-25`) | Event log `EVT_*=11..15`, fault address (`core.c:79-96`), CRC + trial rollback (`store.c`, `trial.c`, `integrity.c`) |
| 6 | Power management | `power_mgr.c:148-177,246-247,273,282-294,341-344,417-429`, `core_internal.h:19-37` | Supply sampling (PA1 1 kHz DMA+EMA), dip latch (`T_GLITCH=5`, `T_LOW=500`, `T_OK=1200`), crank hold (`T_CRANK_HOLD=300`), suspend/wake, released-pin sleep | PA1/PA3 ADC, PB14/PB3/PB15, PA10/PA15 wake → power state & audio gates | `Policy` thresholds, `7E`/`7F` host commands | `fall_asleep()` / `woken()` | `ask_suspend()`/`rest()` call `amp_drive(false)` bypassing `amp_hold()` (root cause RC-4) |
| 7 | Audio policy/options module | `audio.c:1-179`, `audio.h:5-26`, `core.h:17-61` | `audio_options_valid` limits `{4,4,50,100,100,150,150,50,15,0}`, `audio_up`, `audio_reverse`, `audio_gain`, `audio_amp_delay`, `audio_amp_state`, `audio_quiet_cause`, `audio_record`, `audio_diag/trace/stats` | `Core` → state/diagnostics only; explicitly changes no output | 24 B `AudioOptions` (+348), 24 B `Policy` (+204) | `audio_clear()` | `audio_note()` 40-entry ring wraps `60000→20000` (multiple of 40); `audio_amp_state` diverges from `outputs()` (RC-3) |
| 8 | Output decision | `core.c:1959-1972` (`amp_drive`, `amp_hold`), `core.c:1992-2001` (`gain_step`), `core.c:2002-2137` (`outputs`) | PB13 enable/stop with `amp_hold()` lead (`mute_lead_ds*100`, `amp_off_ds*100`, `T_AMP_OFF=90`), gain arbitration, `mute_reason` 8 bits + `mute_more` 4 bits, PA13 quiet causes | `Core` → `Outputs` | `Policy.amp_on_ds/amp_off_ds/mute_lead_ds/unmute_lag_ds`, `AudioOptions` | `AMP_DELAY=6500`, `T_AMP_FREE=4500` early-exception | `!on||!alive||!ready||amp_off_at` start gate (`core.c:2031`) |
| 9 | Board register primitives | `board_l7870.h:6-35`, `board.c:68-90,303-306,318-325,329-431,345-362,577-654,695-704,823,849-861` | BSRR/CRL pin writes, `gain_pins()` single BSRR + CRL pair write, PA13 AF+pullup, SWD handover, buzzer/IR TIM6, IWDG, save deferral | `Outputs` → GPIO/TIM registers | Compile-time pin map (single map for all builds) | `pins_setup()`, `handover()` silences PB6→PA13→PA12→PB13 then restores SWD AF0 | `pin()` never touches PUPDR `g[3]=0x0C`; released pins Hi-Z no pull (`power_mgr.c:341-344`) |
| 10 | Settings persistence & stock import | `store.c:18-31,102-133`, `preset.c:7`, `import.c:80-131`, `core.h:111-126`, `memory.ld` | 412 B CRC-32 (`FYS1` magic), 4 × 512 B log @`0x0800E000`, trial pages @`0x0800E800`, stock settings @`0x0800F000` (never written) | Settings ↔ Core; stock import lines(0)/gain(159)/steer_opt(6) only | Saved via `F4 02/08` | Torn-write recovery, CRC check on every start (`integrity.c:16-27`) | `save_failures`, `dirty`/`save_outstanding` reported in `audio_diag` (`audio.c:148`) |
| 11 | Diagnostics & reports | `audio.c:65-72,79-122,132-179`, `core.c:79-96,885-903,959` | `F0` health, `F2` 70 B snapshot (audio bytes +56..69, dig_in bit3/PA13 +14 bits5/6/7), `F3` 24-event black box, `F4 09` 40-entry ms trace, `F4 0A` counters, `F0-F4` policy stats | `Core`/`AudioLog` → host frames | `FEATURE_AUDIO_LOG` masks F4 09/0A only | `audio_record()` once/tick after outputs decided | `audio_resting()` freezes asleep level records |
| 12 | Host simulator & tests | `prototype/runtime/*.c`, `prototype/virtual/*`, `target/n32g031/tests/*`, `target/n32g031/scenarios/*.txt` | Execution-free emulator, stock-vs-OpenFYT comparison, board audio pin model, JVM companion tests | `openfyt.bin` → traces/assertions | Scenario fixtures | N/A | 114/114 scenario checks; `board_audio_test.py` fails on stale `build/n32g031/openfyt.bin` (23,284 B) |

## 3. Exact audio/control line inventory

| Pin | Direction / drive | Active meaning (inferred from model; polarity **unmeasured**) | Release/sleep | Anchors |
|---|---|---|---|---|
| `PB6` | OUT push-pull, no pull | HIGH unmuted / LOW muted ("sound enable") | Stays driven LOW in sleep; `handover()` drives LOW first | `board.c:68-74,318,580`, `core.c:2067,2109-2110`, `power_mgr.c:291,420,423` |
| `PA13` | AF (SWD) + weak pullup for ~10 s, then OUT | HIGH silent (secondary mute); shared SWD | Driven LOW in sleep; `enter_bootloader()` restores SWD AF0; `handover()` drives HIGH if owned | `board.c:303-306,319,346-353,588-591`, `core.c:2106-2110`, `core_internal.h:21` (`T_MUTE_PIN=10055`), `specifications/head-unit.md:142` |
| `PB13` | OUT push-pull | HIGH amplifier enable (`AMP_CON`) | `PIN_RELEASED` → MODE_IN Hi-Z no pull in sleep; LOW at `woken()`/`handover()` | `board.c:321,582`, `core.c:1959-1966`, `power_mgr.c:343,412` |
| `PB7` | OUT push-pull | HIGH antenna supply | Released Hi-Z in sleep | `board.c:206,582`, `power_mgr.c:343` |
| `PF0`/`PF1` | OUT pair, single BSRR+CRL write | 2-bit global gain G0..G3 (**order/dB unmeasured**) | Released together in sleep | `board.c:81-90,580-583`, `core.c:2111-2114`, `power_mgr.c:342`, `board_audio_test.py:75-99` |
| `PA12` / `PA11` | OUT TIM8_CH2 / OUT TIM3_CH1 | 2 kHz buzzer / NEC IR (bypasses mute) | Buzzer/IR contention, `MAX_BEEP_WAIT_MS=500` | `board.c:32,152-178,650-653,849-861` |
| `PA14` | AF + pulldown | SWD clock / `bus_tx_pin_enable()` claim | Restored at bootloader handover | `board.c:347,353,588-591` |
| `PA1` / `PA3` | ADC | Supply (`SUPPLY_LOW=64`, `OK=70`; L6315 `168`/`162`) / light | Sleep periodic sampling | `power_mgr.c:148-177`, `board.c:380-398,475,557` |

## 4. Initialization and shutdown sequences (condensed)

Full 12-event edge-by-edge traces and an 18-row scenario matrix are in
`agent7-reliability.md §2` and `§5`. Canonical startup edge trace from
`target/n32g031/scenarios/audio.txt`: PB6 rises at 4001 ms → PA13 asserts at 10055 ms →
PA13 releases at 10301 ms → PB13 rises at 10601 ms (= 4101 + 6500 `AMP_DELAY`) with
PB6 blanked 400 ms (`mute_mask=16`) → supply dip at 12600 ms → PA13 asserts at 12605 ms,
PB6 at 13100 ms, PB13 at 13401 ms (300 ms lead).

- **Boot:** `pins_setup()` → power-up sequence (supply on, +1 s host power, +0.8 s running;
  `specifications/head-unit.md:34`) → PA13 SWD window 10 s → `01 00 00` full state →
  `amp_due`/`amp_at` → `AMP_DELAY=6500` (or `T_AMP_FREE=4500` early `57` exception) → PB13.
- **Ignition off / low supply:** PB6 and PA13 mute → `amp_hold()` lead (`T_AMP_OFF=90` ms
  minimum) → PB13 off 0.1 s later; antenna 3.1 s; suspend ask after 30 s; full off 2 min
  (`specifications/head-unit.md:36,51,55`).
- **Soft off / host restart / bootloader handover:** PB6 low → PA13 (if owned) → PA12 →
  PB13 low → settings save → SWD AF0 restore (`board.c:295-325`); `trial.c:59-71` and
  `integrity.c:16-27` handle rollback and CRC failures.

## 5. Configuration and persistent parameters

| Structure | Size / location | Audio fields | Anchors |
|---|---|---|---|
| `Policy` | 24 B, `Settings+204` | flags bit4 `POLICY_AMP_ALWAYS_ON`, bit5 `POLICY_REV_MUTE`, bit1 `POLICY_CRANK_MUTE`; `mute_lead_ds`, `unmute_lag_ds`, `amp_on_ds`, `amp_off_ds`, `temp_mute_ds`, `overtemp_c`; byte 16 `0x7F` marker | `core.h:17-38`, `core.c:37-50`, `docs/protocol.md:120-155` |
| `AudioOptions` | 24 B, `Settings+348` | `source_gain[7][2]`, `call_gain`, `reverse_gain`, `gain_mute_10ms`, `source_mute_10ms`, `amp_rest_ds`, `amp_start_ds`, `amp_warm_ds`, `reverse_lag_ds`, `flags`, spare=0; limits `{4,4,50,100,100,150,150,50,15,0}` | `core.h:46-61`, `audio.c:7-13`, `core.c:983-995`, `docs/protocol.md:280-296` |
| `Settings` | 412 B, log @`0x0800E000` 4 × 512 B | `gain` @186, `lines` @? (`LINE_AMP/LINE_ANTENNA/LINE_HANDBRAKE`), full Policy/AudioOptions | `core.h:111-126`, `store.c:18-31,102-133`, `agent5-reverse-engineering.md §3.3` |
| Stock settings import | 248 B @`0x0800F000`, read-only | lines(0), gain(159), steer_opt(6); **no audio/policy options** | `import.c:80-131`, `docs/protocol.md`, `agent5-reverse-engineering.md §3.5` |

## 6. Bypasses, intermediate interfaces and unknowns

- **Bypasses:** buzzer/IR bypass PB6/PA13 mute; `POLICY_AMP_ALWAYS_ON` bypasses the saved
  amp request gate; `01 AA 71` temp mute and `7E` shutdown-delay PA13 behavior bypass normal
  unmute (`specifications/head-unit.md:106,137`); `ask_suspend()`/`rest()` bypass `amp_hold()`.
- **No intermediate audio processing exists on the MCU** — no SRC, no mixer, no buffer copy
  of PCM data, no DSP initialization.
- **Unknowns requiring physical/device evidence:** codec/DSP identity and owning service;
  amplifier IC, channels, input format, sample rate/bit depth, power, protection, diagnostics;
  PF0/PF1 gain direction and ΔdB; released-pin bias and PA13 pull sufficiency; pop amplitude;
  speaker layout across vehicle brands; live Android focus behavior. See Deliverable 7 §6.
