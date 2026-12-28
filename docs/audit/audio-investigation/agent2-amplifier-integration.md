# Agent 2 — Amplifier & Hardware Integration Investigation

**Read-only audit of `/Users/nicolaskheirallah/Documents/GitHub/OpenFYT-MCU`. No production source, firmware, config, header, test or binary was modified. This is the sole documentation artifact for this agent.**

Evidence labels used throughout:

| Label | Meaning |
|---|---|
| `[source-code]` | Read directly from C/Java source or emulator Python in this checkout. |
| `[configuration]` | Stored/protocol setting definition (`Policy`, `AudioOptions`, `Settings`, command map). |
| `[hardware-level]` | Register-level description derived from source and the public N32G031 header comments — **not** measured on silicon. |
| `[measurement]` | Value obtained by inspecting built binaries (strings/symbols/disassembly) or by running the machine-model tests; explicitly **not** a physical-board measurement. |
| `[unverified-hypothesis]` | Inferred function/polarity/wiring whose physical truth is unknown. |

> **Physical-evidence boundary:** `board.c:1-3` states pin functions and register values come from the public device header and from watching the original firmware's pins in the machine model, and that "Nothing here has been checked on a physical board." `specifications/head-unit.md:5`, `docs/audio-board-validation.md:3`, and `docs/audio-checklist.md:3,47,65-67` all repeat that no gain direction, loudness order, bias voltage, amp polarity, transient, current or amplifier IC identity has been measured. `docs/single-unit-runbook.md:3` says all checks were done on one unit with no spare. **No claim below asserts a physical measurement unless explicitly labelled `[measurement]` from the machine model or built image.**

---

## 1. Complete signal & control-line inventory (source → register → physical pin)

### 1.1 Register primitives `[source-code]` `[hardware-level]`

`target/n32g031/app/board_l7870.h:6-35` defines the register map:

- `GPIO(port, offset) = REG(0x40010800u + 0x400u*port + offset)` (`board_l7870.h:7`); `enum { A=0, B=1, C=2, F=5 }` (`:28`); `enum { MODE_IN, MODE_OUT, MODE_AF, MODE_ANALOG } = {0,1,2,3}` (`:29`).
- Pin identifiers are packed as `(port<<4)|number` (`board.c:24`), e.g. `P(B,13) = 0x1D`.
- `pin(uint8_t id, Pin level)` (`board.c:68-74`): for `level != PIN_RELEASED`, writes `g[6] = 1u<<(level==PIN_HIGH ? number : number+16)` — offset `0x18` (BSRR: low half = set, high half = reset, matching `machine.py:314-315`) — then sets 2-bit mode at `g[0]` offset `0x00` to `MODE_OUT` (1) for driven or `MODE_IN` (0) for released. **It never touches pull-up/pull-down (`g[3]`, offset `0x0C`)**, so a released pin keeps the `pins_setup()` pull configuration.
- `gain_pins(Pin lo, Pin hi)` (`board.c:81-90`) on port F: computes `gain = (lo==PIN_HIGH ? 1u : 0u) | (hi==PIN_HIGH ? 2u : 0u)`, writes `gf[6] = gain | ((gain^3u)<<16)` — both PF0 and PF1 set/reset in one 32-bit BSRR write so **no intermediate gain code is emitted** — and writes `gf[0]` (CRL) mode bits 0 and 2 to `MODE_OUT` only when both arguments are driven. If either is `PIN_RELEASED` both mode bits return to `MODE_IN`; BSRR is not written in that branch. Confirmed in disassembly of `apply()` at `0x08003a20..0x08003a5e` (`arm-none-eabi-objdump -d build-m0/n32g031/openfyt.elf`, `[measurement]`).
- `pins_setup()` (`board.c:345-362`) writes per-port initial ODR (`g[5]`, offset `0x14`), drive (`g[2]`), PUPDR (`g[3]`) and 32-bit mode (`g[0]`), plus `GPIO(A,0x24)=0x10000440u; GPIO(B,0x20)=0x00220000u; GPIO(B,0x24)=0x55u;` to keep PA13/PA14 on SWD AF0 during the debug window (`board.c:352-353`). Decoded initial modes for the audio/amp pins `[source-code]` `[hardware-level]`:

| Pin | Initial mode | PUPDR | ODR | Notes |
|---|---|---|---|---|
| PA13 | `MODE_AF` (SWD) | pull-up | 0 | `pins_setup` port A `mode=0xA969FFFFu`, `pupd=0x64140000u` (`board.c:347`) |
| PA14 | `MODE_AF` (SWCLK) | pull-down | 0 | same |
| PB6 | `MODE_OUT` | none | 0 | `board.c:348` `mode=0x540A5A4Fu`, `pupd=0x01550510u` |
| PB7 | `MODE_OUT` | none | 0 | same |
| PB13 | `MODE_OUT` | none | 0 | same |
| PF0, PF1 | `MODE_OUT` | none | 0 | `board.c:350` `mode=0xFFFF0FF5u`, `pupd=0x00005000u` |
| PA11, PA12 | `MODE_OUT` | none | 0 | IR / buzzer |
| PB14, PB3, PB15 | `MODE_OUT` | none | 0 / 1 | host supply / host power / power key |

- `apply(Outputs *out)` (`board.c:577-654`) is the **single per-tick sink** for all `core.out` pins, called from `service_tick()` (`board.c:816-821`: `sample(in); core_tick(&core,in); if(!brd.slow || !core.resting) apply(&core.out);`). Its `map[]` (`board.c:578-583`) applies ten pins in this fixed order, then `gain_pins()`, then PA13, then the sleep/spare/PA9/PA14 quiet handling, then PWM and IR/buzzer:

| Order | Pin | `Outputs` field | Port/pin constant |
|---|---|---|---|
| 0 | PB14 | `supply` | `P(B,14)` literal in `board.c:579` (no named constant; `PIN_ACC_OUT=14` at `board_l7870.h:33` belongs to C14) |
| 1 | PB3 | `host_power` | `board.c:579` |
| 2 | PB15 | `power_key` | `board.c:579` |
| 3 | PA8 | `camera` | `board_l7870.h:33` `PIN_CAMERA=8` |
| 4 | **PB6** | **`unmute`** | `board_l7870.h:33` `PIN_UNMUTE=6` |
| 5 | PC13 | `panel` | `board_l7870.h:33` `PIN_PANEL=13` |
| 6 | PC14 | `acc_out` | `board_l7870.h:33` `PIN_ACC_OUT=14` |
| 7 | PC15 | `fan` | `board_l7870.h:33` `PIN_FAN=15` |
| 8 | **PB13** | **`amp`** | `board_l7870.h:33` `PIN_PANEL=13` reused as B13 |
| 9 | **PB7** | **`antenna`** | `board.c:582` |
| after map | **PF0, PF1** | **`gain0, gain1`** | `board_l7870.h:34` `PIN_GAIN0=0, PIN_GAIN1=1`; `board.c:587` |
| after gain | **PA13** | **`mute`** | `board_l7870.h:34` `PIN_SPARE=13` (A13); `board.c:588-591` |

`board_l7870.h:30-35` reuses pin-number constants across ports; the authoritative physical mapping is `apply()`'s `map[]` (`board.c:578-583`) plus `pin(P(A,13), ...)` (`board.c:589`), `gain_pins()` (`board.c:81-90`), and `handover()` (`board.c:317-325`).

### 1.2 Every amplifier-related line: exact ownership, level, release behavior

| Line | Owner / producer | Direction | Active level & meaning | Release / sleep behavior | Evidence |
|---|---|---|---|---|---|
| **PB6** `unmute` | `core.c:2067` `Pin sound=c->mute_reason==0 ? PIN_HIGH : PIN_LOW;` → `Outputs.unmute` (`core.h:152`) → `apply()` `board.c:580,586` | MCU output (`MODE_OUT`, no pull) | **HIGH = sound enabled / unmuted; LOW = muted.** `specifications/head-unit.md:20` "Sound enable, held low until the host is up"; `docs/protocol.md:190` "`mute_reason` 0 = PB6 on" | Never released in normal sleep: `core.c:2109-2110` drives `PIN_LOW` when `silent && !sleep`, otherwise `PIN_HIGH`; `rest()` sets `out.unmute=PIN_LOW` (`power_mgr.c:291`); `ask_suspend()` sets `PIN_LOW` (`power_mgr.c:420,423`); `handover()` drives `PIN_LOW` first (`board.c:318`) | `[source-code]`; polarity `[unverified-hypothesis]` (model-only) |
| **PB13** `amp` / `AMP_CON` | `amp_drive()` `core.c:1959-1966` → `Outputs.amp` (`core.h:151`) → `apply()` `board.c:582,586`; shutdown override `power_mgr.c:293,343,412,426` | MCU output (`MODE_OUT`, no pull) | **HIGH = amplifier enabled (commanded), LOW = disabled.** `specifications/head-unit.md:28` "PB7, PB13: antenna supply, amplifier enable. Active high"; `docs/protocol.md:140` names `PB13 AMP_CON`; `docs/user-guide.md:185` "A high PB13 indicates a commanded output" | `fall_asleep()` sets `out.amp=PIN_RELEASED` (`power_mgr.c:343`) → `pin()` sets `MODE_IN` (Hi-Z, no internal pull); `woken()` resets `PIN_LOW` (`power_mgr.c:412`); `handover()` drives `PIN_LOW` (`board.c:321`); `docs/audio-board-validation.md:18` requires measuring released bias | `[source-code]`; active-high physical meaning `[unverified-hypothesis]` |
| **PA13** `mute` (2nd mute, shared SWD/SWDIO) | `core.c:2106-2110` → `Outputs.mute` (`core.h:152`) → `apply()` `board.c:588-591` (`bus_tx_pin_enable()` at `:590` claims PA14 as USART2_TX only when PA13 is owned) | MCU output after `T_MUTE_PIN=10055 ms` (`core_internal.h:21`, `core.c:2106`), otherwise `MODE_AF` SWD with pull-up (`board.c:347,353`) | **HIGH = silent; LOW = unmuted.** `specifications/head-unit.md:27`; `audio.c:58-62`, `:110`; `docs/protocol.md:169` `dig_in bit3` | `core_init()` sets `out.mute=PIN_RELEASED` (`core.c:2300`) so PA13 remains SWD AF/pull-up for first 10.055 s; `handover()` drives `PIN_HIGH` if mute not released (`board.c:319`) then `enter_bootloader()` restores SWD AF0 (`board.c:303-306`: `ga[9]=0x10000440u; ga[0]=(ga[0]&~0x3C000000u)|0x28000000u;`); in sleep `out.mute=PIN_LOW` if silent (`:2109-2110`), not Hi-Z; `docs/audio-board-validation.md:17` requires measuring actual bias and first driven edge (probe can change PA13 bias) | `[source-code]`; weak pull-up sufficiency `[unverified-hypothesis]`, `specifications/head-unit.md:142,149` |
| **PB7** `antenna` | `antenna()` `core.c:206` (`on && line(c,LINE_ANTENNA) ? PIN_HIGH : PIN_LOW`) → `Outputs.antenna` → `apply()` `board.c:582`; `power_mgr.c:266,343,412,426` | MCU output (`MODE_OUT`, no pull) | **HIGH = antenna supply on (inferred from host `62/63` name); LOW = off.** `specifications/head-unit.md:28,150` "Measured on a board: No" | `fall_asleep()` sets `PIN_RELEASED` (`power_mgr.c:343`) → `MODE_IN` Hi-Z no pull; `woken()` `PIN_LOW` (`:412`); ignored on `01 00 01`/power loss after `T_OFF_NOTICE=3090 ms` (`core_internal.h:27`, `power_mgr.c:468`, `specifications/head-unit.md:55`) | `[source-code]`; antenna identity `[unverified-hypothesis]` |
| **PF0 / PF1** `gain0/gain1` (G0/G1) | `core.c:2111-2114` from `gain_now & 1` / `gain_now & 2` → `gain_pins()` `board.c:81-90` | MCU outputs (`MODE_OUT`, no pull); paired write | Code `0..3 = (PF1<<1)|PF0`; **4 codes, loudness order/dB unknown** (`docs/audio-checklist.md:65`, `docs/user-guide.md:208`, `AudioScreen.java:81`) | `fall_asleep()` sets both `PIN_RELEASED` (`power_mgr.c:342`) → `gain_pins()` clears both CRL mode bits to `MODE_IN` Hi-Z no pull, leaves BSRR untouched; `board_audio_test.py:95,99` asserts mode `0` (input) in sleep and mode `5` (`0b0101`: both `MODE_OUT`) when awake | `[source-code]`; gain mapping `[unverified-hypothesis]` |
| **PB14 / PB3 / PB15** | `Outputs.supply` / `host_power` / `power_key` (`board.c:579`; `board_l7870.h:32` names `PIN_HOST_PWR=3`, `PIN_PWR_KEY=15`) | MCU outputs | Host power rail enable, host power, power-key pulse (`specifications/head-unit.md:18`) | `handover(restore_host)` drives PB14 and PB3 HIGH (`board.c:322`); `enter_bootloader()` comment `board.c:309`: "pins keep their levels, so the host stays powered to send the update" | `[source-code]` |
| **PA11 / PA12** | `wave_handler()` `board.c:153-169`, `stop_wave()` `:171-175` | MCU outputs via TIM6 | PA11 IR (NEC, low marks, no carrier); PA12 buzzer (~2 kHz, independent of speaker mute; `docs/protocol.md:144`) | `stop_wave()` sets `GPIO(A,0x18)=1u<<28` (PA12 low) (`board.c:174`); IR has priority over buzzer (`board.c:640-653`) | `[source-code]` |
| **PC13 / PC14 / PC15** | `apply()` `board.c:580-581,619-620,2091` | MCU outputs / PWM | panel or button lighting / ACC-out or camera power / fan (`specifications/head-unit.md:21`) | `fall_asleep()` releases all three (`power_mgr.c:341`); fan is closed-loop on `soc_temp` from `F1 02` (`core.c:773-798,838-847`) | `[source-code]`; fan identity of amp cooling unknown |
| **PA8** | `Outputs.camera` (`core.c:2022`) | MCU output | HIGH while running, LOW in reverse (probably reverse signal to host; `specifications/head-unit.md:19,231`) | `fall_asleep()` releases (`power_mgr.c:341`) | `[unverified-hypothesis]` |
| **PA9 / PA10** | USART1 host link, 115200 8N1 (`board.c:424-429`, `specifications/head-unit.md:26`) | UART | Host serial; PA10 also EXTI10 wake during suspend (`board.c:96-103,514-534`) | Dark sleep floats/pulls PA9 low (`board.c:600-610`) | `[source-code]` |
| **PA14 / PA15** | USART2 CAN-box (`board.c:402-418,565-576`), SWCLK on PA14 during debug window | UART / SWD | `bus_tx_pin_enable()` switches PA14 AF0→AF1 (`board.c:572-575`) | Float Hi-Z in dark sleep unless `CAN_FLAG_PA14_LOW_SLEEP` (`board.c:597-610`) | `[source-code]` |
| **PA1 / PA3** | ADC ch1/ch3 (`board.c:538,552,492-511`) | Analog input | PA1 = supply ADC (8-bit `>>4`); PA3 = illumination; `SUPPLY_LOW=64`, `SUPPLY_OK=70` (`core.h:13`) | `slow_down()` sets analog (`board.c:447`); periodic single-shot PA1 sample in sleep (`board.c:549-554`) | `[source-code]`; divider scaling `[unverified-hypothesis]` |

**No I2S, TDM, I2C, SPI, PDM, or audio sample-path peripheral is configured anywhere in `board.c`/`board_l7870.h`.** The N32G031 only drives discrete GPIOs and PWMs; all audio content is owned by the Android SoC/DSP. Agent 1 (DSP boundary) independently confirmed this (`agent1-dsp` message: "no audio sample path exists on the MCU; audio.c/core.c/board.c implement GPIO control only").

### 1.3 Init and shutdown ordering with exact anchors `[source-code]`

**Cold boot / startup**

1. `board_boot()` `board.c:694-740`: `reset_evidence()` (`:697`), IWDG ~5 s (`:699-704`), `clock_setup()` (`:705`), `pvd_setup()` ~2.7 V (`:706`, `:238-241`), `tick_setup(48000)` + IRQ enable (`:710-711`), `image_valid()` CRC guard (`:714-718`), **`pins_setup()` (`:719`)** — PA13/PA14 remain SWD AF, PB6/PB13/PB7/PF0/PF1 start driven LOW, no amp can turn on. Then PWM/ADC/`init_core_settings()`/`uart_setup()` (`:720-726`).
2. `core_init()` `core.c:2280-2303`: `c->gain_now=c->set.gain` (`:2292`), `c->audio.supply_min=c->audio.supply_amp=NONE` (`:2294`), **`c->out.fan=PIN_HIGH; c->out.mute=PIN_RELEASED;` (`:2300`)**, `power_init()` (`:2302`) → `cut(c,T_SUPPLY_COLD)` (`power_mgr.c:522-529`) → `rest()` (`power_mgr.c:282-294`) sets `out.unmute=PIN_LOW`, `silence(QUIET_POWER)`, `amp_off()`, `c->warm=false`, `amp_drive(false,AMP_POWER)` if `out.amp!=PIN_RELEASED`, then `enter(PWR_OFF)` (`:296-301`).
3. Power-up sequence `power_step()` (`power_mgr.c:486-512`): `PWR_OFF` → after `T_SUPPLY_COLD=200 ms` PB14 supply HIGH → `PWR_SUPPLY` → after `T_HOST=1000 ms` PB3 host power HIGH → `PWR_HOST` → after `T_KEY=800 ms` `run()` (`power_mgr.c:349-353`). `PWR_RUN` starts with `out.power_key=PIN_RELEASED`.
4. Host handshake: `01 AA 60/56` makes `c->alive=true` (`core.c:564,592`); `01 00 00` → `announce()` (`core.c:513-560`) sets `c->ready=true`, `sound(c,T_SOUND=3000)` (`:553`), `antenna(c,true)` (`:554`), and **if `audio_up(c) && !c->amp_session`: `amp_session=amp_due=true; amp_at=now` (`:556-559`)**. Saved `LINE_AMP` is restored when `age(amp_at)>=audio_amp_delay(c)` (default 6500 ms, `core.c:2102`). `01 AA 60` releases startup mute (`core.c:203,1005` test).
5. First PA13 ownership change: at `T_MUTE_PIN=10055 ms` with `power==PWR_RUN && !c->lost_at`, `first=true`, `silent` forced on (`:2106-2108`), `out.mute` driven (`:2109-2110`); `apply()` then calls `pin(P(A,13),out->mute)` and `bus_tx_pin_enable()` (`board.c:588-591`). `specifications/head-unit.md:142`: a state request in the last 7 s, or `A0`/`30`/`76`/`01 AA 71`/dip/end of wait lifts it.

**Normal running output order inside one tick** (`core.c:2002-2137` → `board.c:577-654`)
`power_step()` → `outputs()` decides `gain_now`, `out.amp` (`amp_drive`), `amp_off_until`, `mute_reason`/`out.unmute`, `out.gain0/gain1`, `out.mute` → `audio_record()` (`core.c:2353`, `audio.c:79-122`) → `apply()` writes map pins in order **PB6 before PB13 before PB7** (`board.c:578-583`), then **PF0/PF1 pair** (`:587`), then **PA13** (`:588-591`). Thus on amp turn-on PB6 mute state is settled before PB13 rises; on turn-off `amp_off_until` mutes PB6 before PB13 drops (or both together in stock).

**Shutdown / handover / sleep ordering**
- Ignition/low supply: `silence(c,QUIET_POWER)` (`core.c:2098`) → `audio_up` false → `amp_off(c)` (`:2027`) → `amp_hold()` (`core.c:1968-1972`, `2035`: `max(mute_lead_ds*100, amp_off_ds*100, T_AMP_OFF=90 ms)`) → PB13 drops via `amp_drive(false,AMP_POWER)` (`:2042`, `EVT_AMP` arg `2`).
- Soft off (`01 00 01`, `core.c:664`): sets `soft_at`; after `T_SHUTDOWN=1000 ms` `soft=true`, `amp_off()` already called at :664, PB13 low immediately (`core.c:2027,2032-2042`); `specifications/head-unit.md:51,138`.
- Host restart (`01 AA 5D/70`, `core.c:599,562`): `ask_reboot()` calls `amp_off()`; `running()` enforces `amp_hold(c,T_SHUTDOWN)` before `cut()` (`power_mgr.c:445-452`).
- Suspend: `ask_suspend()` (`power_mgr.c:417-429`) sets `out.unmute=PIN_LOW`, `silence(QUIET_POWER)`, `amp_off()`, `amp_drive(false,AMP_POWER)`, `antenna(false)`, `enter(PWR_ASK)`. RAP special case (`:420-421`): if `power_rap_keep_on(c)` and amp is HIGH, delay with `pm.rap_closing=true` and mute first.
- `rest()` (`power_mgr.c:282-294`, from `cut()` and `fall_asleep()`): `out.unmute=PIN_LOW`, `amp_off()`, `c->warm=false`, `amp_drive(false,AMP_POWER)`.
- `fall_asleep()` (`power_mgr.c:338-348`): `rest()` then **`c->out.gain0=c->out.gain1=PIN_RELEASED` (`:342`) and `c->out.antenna=c->out.amp=PIN_RELEASED` (`:343`)**, `out.sleep=true`, `enter(PWR_SLEEP)`, `plan_sleep()`, optional `power_off()`. `apply()` then puts PF0/PF1, PB7, PB13 into `MODE_IN` (Hi-Z, no pull).
- `woken()` (`power_mgr.c:384-416`): `c->out.antenna=c->out.amp=PIN_LOW` (`:412`) before `resume()`.
- Updater handover `handover()` (`board.c:317-325`): **PB6 LOW (`:318`) → PA13 HIGH if mute != RELEASED (`:319`) → `stop_wave()` (`:320`) → PB13 LOW (`:321`) → optionally PB14/PB3 HIGH (`:322`) → save settings (`:323`) → `enter_bootloader()` (`:324`)**. `enter_bootloader()` (`:295-314`) disables IRQ/SysTick/peripherals, restores PA13/PA14 to SWD AF0 (`:303-306`), switches to HSI, jumps to resident bootloader with pins kept at their levels (`:309-313`). `handover()` is invoked on `TRIAL_HANDOVER` (`board.c:838-841`), `core.out.bootloader` (`board.c:885`), or recovery chord (`core.c:2213-2217`). `board_audio_test.py:37-41,44-72` asserts PB6=0, PB13=0, PA12=0, PB14=1, PB3=1 and PA13 SWD state at handover `[measurement]`.

---

## 2. Amplifier state machine — complete state names, predicates, transitions, timing

### 2.1 Naming clarification `[source-code]`

Two distinct enums share "AMP" terminology:

- **Derived diagnostic state** `AMP_*` (`core.h:214`): `AMP_IS_OFF=0`, `AMP_PENDING=1`, `AMP_WARMING=2`, `AMP_IS_ON=3`, `AMP_STOPPING=4`, `AMP_INHIBITED=5`. Reported in `F2` byte 59 (`docs/protocol.md:192`, `audio.c:134,145`) and `F4 09` signal 14 (`docs/protocol.md:276`, `audio.c:93`). Android labels `{"off","pending","warming","on","stopping","inhibited"}` (`OpenFytProtocol.java:523`).
- **Event reason** `EVT_AMP=13` (`core.h:182`) argument (`core_internal.h:61`): `AMP_ON=1` (PB13 rose), `AMP_HOST=0` (host asked off), `AMP_POWER=2` (power is going). `AMP_ON` / `AMP_OFF` are **not** `AMP_*` state enum members; host "AMP OFF/ON" is `01 00 56/57` (`core.c:694`). `docs/protocol.md:239` and `OpenFytProtocol.java:35` decode these.

### 2.2 Exact conditions for every `AMP_*` state (`audio_amp_state()`, `audio.c:39-57`) `[source-code]`

```
warm = c->set.policy.amp_on_ds * 100u; *remaining = 0;                  // audio.c:40-42
if (c->out.amp == PIN_HIGH) {
  if (c->amp_off_until)        { *remaining = left(c,c->amp_off_until); return AMP_STOPPING; }  // :43-44
  gone = core_age(c, c->amp_on_at);
  if (gone < warm)             { *remaining = warm-gone;               return AMP_WARMING; }    // :45-46
  return AMP_IS_ON;                                                                            // :47
}
always = (POLICY_AMP_ALWAYS_ON & !c->amp_explicit_off);                                         // :49
if (!(c->set.lines & LINE_AMP) && !always) return AMP_IS_OFF;                                   // :50
if (!audio_up(c))                          return AMP_INHIBITED;                                // :51
delay = audio_amp_delay(c); gone = core_age(c,c->amp_at);
if (c->amp_due && gone<delay) *remaining = delay-gone;                                          // :52-53
rest = amp_rest_left(c); if (rest>*remaining) *remaining = rest;                                // :54-55
return AMP_PENDING;                                                                            // :56
```

| State | Exact condition | `remaining` (ms) | Related PB6/PB13 behavior |
|---|---|---|---|
| `AMP_IS_OFF` (0) | `out.amp != PIN_HIGH`, `!(set.lines & LINE_AMP)`, and not `(POLICY_AMP_ALWAYS_ON && !amp_explicit_off)` (`audio.c:49-50`) | 0 | PB13 low (or released in sleep); no start wish from saved line/always-on |
| `AMP_INHIBITED` (5) | `out.amp != PIN_HIGH`, a saved `LINE_AMP` or always-on wish exists, but `!audio_up(c)` (`audio.c:51`, `audio.c:14-16`: `!(power==PWR_RUN && (acc || power_rap_keep_on(c)) && !soft && !low && !reboot && !soft_at)`) | 0 | `amp_off()` clears `amp_session/amp_due/amp_want` (`core.c:2027`); PB6 muted |
| `AMP_PENDING` (1) | `out.amp != PIN_HIGH`, wish exists, `audio_up(c)` true; includes both start-delay and rest-lockout sub-phases (`audio.c:52-56`) | max of `delay-gone` (only if `amp_due`) and `amp_rest_left(c)` | PB13 low; `amp_want` not yet granted or blocked by rest; `audio_up` alone is **not** sufficient — `outputs()` additionally requires `alive`, `ready`, `!amp_off_at`, `power==PWR_RUN` (`core.c:2008,2028-2032`) |
| `AMP_WARMING` (2) | `out.amp==PIN_HIGH`, `!amp_off_until`, `core_age(c,amp_on_at) < policy.amp_on_ds*100` (`audio.c:45-46`) | `warm - gone` | PB13 high; `mute_reason` bit 4 (`amp_warming`, `core.c:2058`) holds PB6 muted; with `amp_on_ds==0` (stock) this state never appears |
| `AMP_IS_ON` (3) | `out.amp==PIN_HIGH`, `!amp_off_until`, `gone >= warm` (`audio.c:47`) | 0 | PB13 high; PB6 governed by remaining `mute_reason` bits |
| `AMP_STOPPING` (4) | `out.amp==PIN_HIGH` and `amp_off_until != 0` (`audio.c:43-44`) | `left(c,amp_off_until)` | PB13 still high; `mute_reason` bit 5 (`amp_stopping`, `core.c:2059`) holds PB6 muted |

**Derived predicates & timers** `[source-code]`:
- `audio_up(c)` (`audio.c:14-16`), `audio_reverse(c)` (`audio.c:17-19`), `audio_amp_delay(c)` (`audio.c:28-32`): `wait = (c->warm && amp_warm_ds) ? amp_warm_ds : amp_start_ds; return wait ? wait*100u : AMP_DELAY;` with `AMP_DELAY=6500 ms` (`audio.h:7`, "Observed on the original").
- `amp_rest_left(c)` (`audio.c:33-37`): `rest = amp_rest_ds*100u; gone = core_age(c,amp_off_at); return gone<rest ? rest-gone : 0;`; `audio_amp_resting()` (`audio.c:38`). `amp_off_at` is cleared once rest expires (`core.c:2007`).
- `amp_on_at` set on rise, `amp_off_at` set on fall (`core.c:1963-1964`); `c->warm=true` on rise (`:1963`), `false` in `rest()` (`power_mgr.c:292`).

**Actual PB13 drive (authoritative for hardware), `outputs()` `core.c:2002-2043`** `[source-code]`:
- Only inside `if(c->power==PWR_RUN)` (`core.c:2008`); `on=audio_up(c)` (`:2005`).
- If `!on` → `amp_off(c)` clears `amp_session`, `amp_due`, `amp_want` (`:2027`; `core.c:205`).
- `wish = c->amp_want || ((pol->flags & POLICY_AMP_ALWAYS_ON) && !c->amp_explicit_off && on && c->alive && c->amp_session && !c->amp_due)` (`:2028-2029`).
- Start gate: `if(out->amp!=PIN_HIGH && (!on || !c->alive || !c->ready || c->amp_off_at)) wish=false;` (`:2031`), then `amp_drive(c,true,0)` (`:2032`).
- Stop branch (`else if(out->amp==PIN_HIGH)`, `:2033-2043`): `lost = (!c->acc || c->low) && !c->reboot && !c->soft && !c->soft_at`; `hold = on ? pol->amp_off_ds*100u : amp_hold(c, lost ? T_AMP_OFF : 0);` (`:2034-2035`). `amp_hold()` = `max(mute_lead_ds*100u, amp_off_ds*100u, least)` (`core.c:1968-1972`). Host-requested stop during power loss cannot shorten the lead (`:2037-2040`). If no `amp_off_until` and `hold`, arm `amp_off_until=(now+hold)|1`, `amp_off_host=on` (`:2041`); when expired call `amp_drive(c,false, on ? AMP_HOST : AMP_POWER)` (`:2042`).
- `amp_die` behaviour: `amp_drive()` (`:1959-1966`) clears `amp_off_until` and `amp_off_host`, returns if no edge, sets `out.amp`, timestamps `amp_on_at`/`amp_off_at`, sets `warm`, logs `EVT_AMP`.
- `amp_due` expiry (`:2102`): `if(c->amp_due && age(c,c->amp_at)>=audio_amp_delay(c)) { c->amp_due=false; c->amp_want=line(c,LINE_AMP); }`.
- `line_command(LINE_AMP, ...)` (`:254-270`, from `01 00 56/57` at `:694`): `blocked = on && (!audio_up(c) || !c->amp_session)`; `free = (amp_start_ds || (c->warm && amp_warm_ds)) ? audio_amp_delay(c) : T_AMP_FREE(4500 ms)`; logs `TRACE_AMP_BLOCKED=33` and increments `audio.amp_blocked` on block; sets `amp_want=on` if `!on` or `(!blocked && !(amp_due && age(amp_at)<free))`; `amp_explicit_off=!on`. `announce()` sets `amp_session=amp_due=true; amp_at=now` (`:556-559`).

**Timing constants** `[source-code]` `[configuration]`:

| Constant / field | Value | Unit / range | Anchor |
|---|---|---|---|
| `AMP_DELAY` | `6500` ms | fixed | `audio.h:7`, `audio.c:31` |
| `T_AMP_FREE` | `4500` ms | fixed; stock early-explicit-ON exception | `core_internal.h:22`, `core.c:263`, `docs/audio-checklist.md:12` |
| `T_AMP_OFF` | `90` ms | fixed; ignition/low-supply hold | `core_internal.h:22`, `core.c:2035` |
| `T_MUTE_PIN` | `10055` ms | PA13 debug window | `core_internal.h:21`, `core.c:2106` |
| `T_SOUND` / `T_SOUND_BACK` / `T_SOUND_REVERSE` | `3000` / `3900` / `900` ms | PA13 lift / dip recovery / reverse | `core_internal.h:22,29,30`, `core.c:553,2100,2250` |
| `T_UNMUTE` / `T_TEMP_MUTE` / `T_TEMP_SOUND` | `900` / `2900` / `2050` ms | PB6 lag / `01 AA 71` / extra PA13 | `core_internal.h:29`, `core.c:602-605,2062` |
| `T_CRANK_HOLD` / `T_LOW` / `T_OK` / `T_LOW_LEAST` / `T_GLITCH` | `300` / `500` / `1200` / `1110` / `5` ms | supply debounce | `core_internal.h:35,32`, `power_mgr.c:249-273` |
| `T_SHUTDOWN` / `T_OFF_NOTICE` / `T_PANEL_OFF` | `1000` / `3090` / `1100` ms | shutdown / antenna / panel | `core_internal.h:27,29`, `power_mgr.c:445,468`, `core.c:2080` |
| `Policy.mute_lead_ds` (off 6) | 0; 0.1 s steps | `0..255` (limit `policy_valid` `lim[6]`, `core.c:39`); >18 overrides `T_AMP_OFF` | `core.h:23`, `docs/protocol.md:132` |
| `Policy.unmute_lag_ds` (off 7) | 0 (=stock 900 ms) | `0..100` | `core.h:23`, `core.c:40`, `docs/protocol.md:133` |
| `Policy.flags` bit 4 `POLICY_AMP_ALWAYS_ON` | `0x10` | bitmask | `core.h:30,185`, `core.c:41`, `docs/protocol.md:140` |
| `Policy.amp_on_ds` (off 17) | 0 | `0..50` (0..5.0 s) | `core.h:31`, `core.c:42`, `docs/protocol.md:141` |
| `Policy.amp_off_ds` (off 18) | 0 | `0..50` (0..5.0 s) | `core.h:32`, `core.c:42`, `docs/protocol.md:142` |
| `Policy.temp_mute_ds` (off 19) | 0 (=stock 2900 ms) | `0..100` | `core.h:33`, `core.c:42`, `docs/protocol.md:143` |
| `AudioOptions.amp_rest_ds` (off 18) | 0 | `0..100` (0..10 s) | `core.h:53`, `audio.c:8`, `docs/protocol.md:291` |
| `AudioOptions.amp_start_ds` (off 19) | 0 (=6500 ms) | `0..150` (0..15 s) | `core.h:54`, `docs/protocol.md:292` |
| `AudioOptions.amp_warm_ds` (off 20) | 0 (=inherits `amp_start_ds`) | `0..150` | `core.h:55`, `audio.c:30`, `docs/protocol.md:293` |

**State-transition sketch** (source-code derived; diagnostic state vs. actual pin gates):

```mermaid
stateDiagram-v2
  [*] --> AMP_IS_OFF : core_init / sleep release (PIN_RELEASED)
  AMP_IS_OFF --> AMP_INHIBITED : LINE_AMP or POLICY_AMP_ALWAYS_ON set, !audio_up
  AMP_INHIBITED --> AMP_PENDING : audio_up true; announce() starts amp_due
  AMP_PENDING --> AMP_IS_OFF : 01 00 56 / explicit off + !always-on
  AMP_PENDING --> AMP_INHIBITED : !audio_up / amp_off()
  AMP_PENDING --> AMP_IS_ON : PB13 HIGH (amp_drive) + amp_on_ds==0
  AMP_PENDING --> AMP_WARMING : PB13 HIGH + amp_on_ds>0
  AMP_WARMING --> AMP_IS_ON : age(amp_on_at) >= amp_on_ds*100
  AMP_IS_ON --> AMP_STOPPING : amp_off_until armed (mute first)
  AMP_WARMING --> AMP_STOPPING : amp_off_until armed
  AMP_STOPPING --> AMP_IS_OFF : amp_off_until expired, PB13 LOW, no wish
  AMP_STOPPING --> AMP_PENDING : new amp_drive ON / wish returns after rest
```

**Known divergence** `[source-code]`: `audio_amp_state()` checks `audio_up()`, `amp_due`, `amp_rest_left` but **omits** `c->alive`, `c->ready`, `c->amp_off_at` and `power==PWR_RUN` used by `outputs()` (`audio.c:39-57` vs `core.c:2008,2028-2032`). `F2 amp_state`/`F4 09` can therefore report `AMP_PENDING` with a nonzero remaining delay while PB13 is actually blocked. Previously logged as `D-07`/`SM-08` (`docs/audit/notes/agent2-state-machine.md:363,467-478`) and `IMP-16` (`docs/audit/2026-12-28/05-improvement-backlog.md:254-257`).

---

## 3. Gain control, volume/mute sequencing, stock-host commands

### 3.1 Gain encoding and precedence `[source-code]` `[configuration]`

- 2-bit gain code `G0..G3` on PF0 (`bit0`) / PF1 (`bit1`) (`core.c:2111-2114`, `board.c:81-90`). Loudness/dB order **unknown** (`docs/audio-checklist.md:65`, `docs/user-guide.md:208`, `AudioScreen.java:81`).
- Common gain `Settings.gain` (`core.h:116`) is `0..3`, set by host `0B 05 n` with reply `0B 06 n` (`core.c:1199`, `docs/protocol.md:105`), announced at `0B 06` (`core.c:543`).
- `AudioOptions` (`core.h:46-61`, 24 bytes at `Settings` offset 348 `core.h:123`): `source_gain[7][2]` = (source byte, gain+1 1..4; 0 = free slot); `call_gain`, `reverse_gain` (gain+1, 0 = not used); `gain_mute_10ms` (0..50), `source_mute_10ms` (0..100), `amp_rest_ds`, `amp_start_ds`, `amp_warm_ds`, `reverse_lag_ds` (0..50), `flags`, `spare=0`. Validated by `audio_options_valid()` (`audio.c:7-13`, `lim[10]={4,4,50,100,100,150,150,50,15,0}`) and mirrored by `AudioData.check()` (`AudioData.java:43-50`). Read/written via `F4 0B`/`F4 0C` (`core.c:981-995`, `docs/protocol.md:265-296`).
- `audio_gain()` precedence (`audio.c:20-27`): **reverse** (`audio_reverse && reverse_gain`) → **call** (`c->call && call_gain`) → first matching `source_gain[i]` → `c->set.gain`. `audio_reverse(c) = c->reverse || c->can_reverse || (c->veh_host_flags & VEH_REVERSE)` (`audio.c:17-19`); `c->reverse` comes from PB2 active-low wire debounced 5 ms (`board.c:539,542`, `core.c:2245-2266`) or `F5 06` CAN rule / `F1 06` host bridge. `core_init()` sets `gain_now=c->set.gain` (`core.c:2292`).
- `gain_step()` (`core.c:1992-2001`): if `want != gain_now`, `gain_mute_10ms>0`, `power==PWR_RUN`: waits `gain_mute_10ms*10 ms` with PB6 muted (`gain_from`), then changes `gain_now` and holds mute another `gain_mute_10ms*10 ms` (`gain_until`); returns true while muting, setting `mute_reason` bit 7 + `mute_more|=MORE_GAIN(1)` (`core.c:2050,2065`, `core.h:216`). When sound is already muted or power != PWR_RUN the gain changes immediately (`:1996`).
- `source_mute` (`core.c:622`): `source_until=(now+source_mute_10ms*10)|1` on source change; `mute_more|=MORE_SOURCE(2)` (`:2051,2065`).

### 3.2 Mute sequencing `[source-code]` `[configuration]`

`PB6` mute reason bitmask `c->mute_reason` (`core.c:2044-2068`, `docs/protocol.md:190`, `audio.c:149`):

| Bit | Condition | Anchor |
|---|---|---|
| 0 (`1`) | `c->muted || c->user_muted` | `core.c:2054` |
| 1 (`2`) | `running_until(c,&temp_mute_until)` (`01 AA 71`, `temp_mute_ds` default 2900 ms) | `core.c:2055`, `:601-605` |
| 2 (`4`) | `crank_mute = c->crank_held` (`POLICY_CRANK_MUTE`, `v<=low_off`, held `T_CRANK_HOLD=300 ms`) | `core.c:2023-2025,2056`, `power_mgr.c:250-252` |
| 3 (`8`) | `rev_mute || rev_lag` (`POLICY_REV_MUTE`, optional `reverse_lag_ds`) | `core.c:2044-2047,2057` |
| 4 (`16`) | `amp_on_ds && out.amp==PIN_HIGH && age(amp_on_at)<amp_on_ds*100` (warm-up) | `core.c:2058` |
| 5 (`32`) | `c->amp_off_until` (stopping) | `core.c:2059` |
| 6 (`64`) | `!on || !c->alive` (power/host down) | `core.c:2060` |
| 7 (`128`) | `c->lagging || gain_mute || source_mute` (`unmute_lag_ds` default `T_UNMUTE=900 ms`) | `core.c:2061-2065` |

`out.unmute = c->mute_reason==0 ? PIN_HIGH : PIN_LOW`; `EVT_MUTE=14` logged on change (`core.c:2067-2068`). `mute_more` bits `MORE_GAIN=1, MORE_SOURCE=2, MORE_REVERSE_LAG=4, MORE_BUZZER=8` (`core.h:216`, `core.c:2049-2053,149` in audio.c).

`PA13` second mute is independent: `out.mute = c->silent && !out->sleep ? PIN_HIGH : PIN_LOW` once `first` (`core.c:2106-2110`), with `audio_quiet_cause()` (`audio.c:58-62`) returning `QUIET_DEBUG(1)` when released, `QUIET_NONE(0)` when low, or `host_silent ? QUIET_HOST(3) : quiet_why` when high. `quiet_why` values `QUIET_NONE..QUIET_DIP` (`core.h:213`), set by `silence()`, `quiet_for()`, `host_silence()` (`core.c:189-203`), `specifications/head-unit.md:135-137,142,154-157`. `audio_diag()` (`audio.c:132-150`) exposes `quiet=left(c,sound_at)` when `out.mute==PIN_HIGH && sound_due && ready && !host_silent` (`:135`).

### 3.3 Stock-host serial commands affecting audio `[source-code]` `[configuration]`

Frame format `88 55 <len_hi> <len_lo> <op> <payload> <xor>` (`core.c:99-110,1259-1279`; `specifications/head-unit.md:78`). `cmd_01()` (`core.c:1143-1154`) dispatches `01 AA xx` to `power_command()` (`:589-610`), `01 00 xx` to `state_command()` (`:638-712`), `01 01 11` to idle source, `01 02 A0..A4` etc.

| Host frame | MCU action & reply | Anchor |
|---|---|---|
| `01 00 00` | `announce()`: full state, `ready=true`, `sound(3000)`, `antenna(true)`, starts `amp_session`/`amp_due` | `core.c:513-560,663` |
| `01 00 01` | soft off: `drop_user_mute`, `muted=true`, `soft_at=now`, `amp_off()` | `core.c:664` |
| `01 00 56` / `57` | **AMP OFF / ON** → `line_command(LINE_AMP,0x56,code&1)`, reply `01 00 56 n` | `core.c:694,254-270` |
| `01 00 62` / `63` | **Antenna OFF / ON** → `line_command(LINE_ANTENNA,0x62,...)`, reply `01 00 62 n` | `core.c:695,206,254-257` |
| `01 00 42` / `43` | handbrake report OFF/ON → `LINE_HANDBRAKE`, reply `01 00 24 n` | `core.c:692,208-214` |
| `01 AA 56` / `60` | `alive()`, `ev(0x89,code)`, clear temp mute; `56` also clears user mute, `60` lifts PA13 startup mute | `core.c:589-598,203` |
| `01 AA 71` | temp mute both lines: PB6 `temp_mute_ds` (2900 ms), PA13 +`T_TEMP_SOUND=2050 ms`, `QUIET_TEMP` | `core.c:601-605` |
| `01 00 A0` / `A1` / `A2` | lift PA13 / stay silent after next interruption / PA13 silent now, reply `01 00 00 05` or `04` | `core.c:645-647` |
| `01 00 05` / `06` / `52` | user mute toggle / lift / key beep | `core.c:666-675,641-644` |
| `01 00 10`–`2C`, `01 01 11` | audio source map (`src_map` 19 entries); idle `10` → `QUIET_SOURCE` 1910 ms; reply `01 00 04 n` on change | `core.c:653-661,615-627,1149`, `specifications/head-unit.md:163-177` |
| `01 00 1C`, `18`, `1B` | call toggle, source 8 / idle during call | `core.c:676-684` |
| `01 00 76` / `77` | fixed IR codes; `76 n` (`op 0x76`) PA13 timed pulse `(n-1)*100+10 ms` | `core.c:696-698,1231-1236` |
| `30` / `76` (top-level) | immediate PA13 lift / timed pulse | `core.c:1212-1213,1231-1236` |
| `0B 03 n` / `0B 05 n` | backlight / **gain 0..3**, replies `0B 04 n` / `0B 06 n` | `core.c:1196-1200` |
| `0A`, `0C`, `7E`, `7F` | suspend bit6, option bits, shutdown delay, one-shot suspend delay | `core.c:1195,1201-1205,1238-1249` |
| `F1` (ext) | policy read/write (`00/01/04`), `F1 02` SoC temp, `F1 05` absolute user mute, `F1 06` host vehicle state | `core.c:799-853,1176` |
| `F2`, `F3`, `F4 09/0A/0B/0C` | live diag (70 B), black-box (`EVT_AMP`, `EVT_MUTE`), 40-entry ms timeline, audio counters, audio options | `core.c:855-903,916-995,1177-1179` |

`heard_in()` (`core.c:998-1007`) uses `01 AA 56`/`60` as `HEARD_UP` proof for the trial handshake (`board.c:832-837`), so AMP-related host traffic participates in image confirmation.

---

## 4. Amplifier hardware inventory (per mission / configuration)

**All rows: exact amplifier IC, chipset, digital audio interface, channels, input format, sample rate, bit depth, power rating, protection and diagnostics are `unknown — requires physical board identification / measurement`. Do not invent a chipset model, register map or protocol command.** Evidence that would settle each unknown is listed in §4.2 and §4.3.

### 4.1 Inventory table

| Attribute | FYT L7870 / UIS7870SC (production unit, `NOR_53_L7870_N32P48F64_3G_E60_V:1.0_FYT`) | FYT L6315 / UIS7862 / TS10 (experimental, `2022.11.17 ... NOR_53_L6315_N32P48F64_E60_V:1.0_FYT`) | Aftermarket / external amplifier profile (`AudioData.java` "External amplifier") | Harman Kardon / Bowers & Wilkins OEM variants |
|---|---|---|---|---|
| **Model** | FYT L7870 head unit, 1280x720 LVDS (`docs/single-unit-runbook.md:9,20-23`); Android-reported `tda7708_7708L(0)` / `dsp41` (`:23`) | L6315 / UIS7862 / TS10; experimental support only, `N32P48F64` vs unsupported `GD32E230` (`docs/user-guide.md:74-83`) | Companion starting-point profile, **starting points, not measured values** (`AudioData.java:77-99`) | **unknown — no mention anywhere in this repo** |
| **Chipset** | **unknown — requires physical board identification / measurement.** `tda7708_7708L` is a radio tuner string and `dsp41` a DSP/Android module name from the unit baseline (`docs/single-unit-runbook.md:23`); neither identifies the power amplifier IC. No amp chipset string in any built image (§5) | **unknown — requires physical board identification / measurement.** Only MCU part `N32P48F64` known (`docs/user-guide.md:82`) | **unknown — requires physical board identification / measurement** | **unknown — requires physical board identification / measurement** |
| **Interface** | MCU→amp: 5 discrete GPIO lines PB6, PA13, PB13, PF0/PF1 (`board.c:578-591`); **no I2S/TDM/I2C/SPI to amp on MCU.** Amp input feed from Android SoC/DSP is **unknown — requires physical board identification / measurement** | Same MCU GPIO set implied by shared `core.c`/`board.c`; no board measurement | Same discrete MCU GPIO control; external amp audio feed **unknown — requires physical board identification / measurement** | **unknown — requires physical board identification / measurement** |
| **Channels** | **unknown — requires physical board identification / measurement** (no channel count in repo) | **unknown — requires physical board identification / measurement** | **unknown — requires physical board identification / measurement** | **unknown — requires physical board identification / measurement** |
| **Input** | **unknown — requires physical board identification / measurement.** 2-bit PF0/PF1 gain select (`board.c:81-90`, `docs/protocol.md:189`); whether these select amp gain, DSP attenuation, or both is **unverified-hypothesis** | Same; high-supply cutoff at ADC≥168/162 additionally mutes sound (`core.h:15`, `docs/user-guide.md:94`) | Same GPIO; profile sets `gain_mute=5` (50 ms), `amp_rest=20` (2.0 s) (`AudioData.java:80-84`) | **unknown — requires physical board identification / measurement** |
| **Sample rate** | **unknown — requires physical board identification / measurement** (no audio clock/config on MCU) | **unknown — requires physical board identification / measurement** | **unknown — requires physical board identification / measurement** | **unknown — requires physical board identification / measurement** |
| **Bit depth** | **unknown — requires physical board identification / measurement** | **unknown — requires physical board identification / measurement** | **unknown — requires physical board identification / measurement** | **unknown — requires physical board identification / measurement** |
| **Power** | **unknown — requires physical board identification / measurement.** Only SoC-side supply ADC (PA1, `board.c:538,552`) and PVD ~2.7 V (`board.c:238-241`) are known; PB13/PB7 load current unmeasured (`docs/audio-board-validation.md:18`, `docs/audio-checklist.md:47`) | **unknown — requires physical board identification / measurement** | 12 V-class automotive assumed by domain, **not verified**; bench current limit "No safe figure is known" (`docs/single-unit-runbook.md:43`) | **unknown — requires physical board identification / measurement** |
| **Gain** | 4 codes G0..G3 via PF0/PF1; **dB order and magnitude unknown — requires measurement** (`docs/audio-checklist.md:65`, `docs/user-guide.md:208`); common/source/call/reverse overrides (`audio.c:20-27`) | Same | Same; profile uses default gain overrides (all zero) | **unknown — requires physical board identification / measurement** |
| **Protection** | **unknown — requires physical board identification / measurement.** MCU implements supply low-dip/low-battery protection and crank mute on PA1 ADC, **not** amp thermal/current/fault protection (§6) | Same plus L6315 high-supply protection (`core.h:15`) | External amp may have its own protection; **unknown — requires physical board identification / measurement** | **unknown — requires physical board identification / measurement** |
| **Diagnostics** | **unknown — requires physical board identification / measurement.** No amp fault pin, I2C/SPI diagnostics bus, thermal or current sense read by MCU. Only logically derived `F2`/`F4 09`/`F4 0A` pin/timer telemetry (§6.2) | Same | Same | **unknown — requires physical board identification / measurement** |
| **Firmware** | OpenFYT `2026.12.27 23:46:31 NOR_53_L7870_N32P48F64_3G_V:0.5_OpenFYT` in `build-m0/n32g031/openfyt.bin` `[measurement]`; stock `2026.07.21 17:25:34 NOR_53_L7870_N32P48F64_3G_E60_V:1.0_FYT` in `build-incident/stock.bin` `[measurement]` | Emulator-tested only; never on physical L6315 (`docs/user-guide.md:76`) | Companion profile only; MCU firmware unchanged | **unknown — no OEM variant firmware evidence in repo** |
| **Configuration** | `Settings.lines` bit `LINE_AMP=1`, `LINE_ANTENNA=2` (`core.h:128`); `Policy.flags` bit4 `0x10`, `amp_on_ds`, `amp_off_ds`, `mute_lead_ds`, `unmute_lag_ds` (`core.h:23,30-32`); `AudioOptions` 24 B (`core.h:48-59`) | Same configuration layout; saved settings **not imported** from L6315 stock (`docs/user-guide.md:95`) | `AudioData.profileOptions`: `gain_mute=5`, `amp_rest=20`; `profilePolicy`: `mute_lead_ds=5`, `amp_on_ds=10`, `amp_off_ds=5`, sets `POLICY_AMP_ALWAYS_ON` (`AudioData.java:78-99`) | **unknown — no variant-specific config evidence in repo** |
| **Integration** | `01 00 56/57` requested by stock Android; saved `LINE_AMP` restored 6.5 s after first `01 00 00`; PB6 mute before PB13 (`core.c:2067,2028-2042`, `board.c:578-591`); stock parity table `docs/comparison.md:100-111` | Same plus high-supply cutoff; no companion update support (`docs/user-guide.md:108`) | Companion applies profile transaction with readback & merge (`AudioData.java:101-127`, `docs/user-guide.md:189`) | **unknown — requires physical board identification / measurement** |

### 4.2 Configuration compatibility (evidence-only) `[configuration]`

The **only** amplifier configurations the repository actually models are:
1. Companion profile **"No amplifier"** (`AudioData.java:83,97`): clears `POLICY_AMP_ALWAYS_ON`; audio options all zero.
2. Companion profile **"Factory amplifier"** (`AudioData.java:83,95`): audio options all zero; **keeps** the existing `POLICY_AMP_ALWAYS_ON` bit ("An installed factory amplifier may depend on this, so its present setting is kept").
3. Companion profile **"External amplifier"** (`AudioData.java:80-82,90-97`): `gain_mute=5` (50 ms), `amp_rest=20` (2.0 s), `mute_lead_ds=5` (0.5 s), `amp_on_ds=10` (1.0 s), `amp_off_ds=5` (0.5 s), `POLICY_AMP_ALWAYS_ON` set; `unmute_lag_ds=0`.

Stock Android service compatibility: `docs/single-unit-runbook.md:14` explicitly warns that firmware/audio files from `2000x1200` packages must not be used on `1280x720` LVDS units — evidence of variant-dependent hardware, **but no amplifier identity or pin-polarity difference is documented**. `docs/comparison.md:100-111` compares only against the 2026.07.21 L7870 stock build, with the explicit caveat `docs/comparison.md:29` that no older stock build was available.

**Harman Kardon, Bowers & Wilkins, and generic aftermarket amplifiers:** no source, config, doc, test or binary in this checkout identifies them, their enable polarity, gain-code mapping, fault/thermal pins, or DSP control protocol. **Nothing may be assumed identical** to the single L7870 baseline; all hardware attributes are `unknown — requires physical board identification / measurement`.

### 4.3 Evidence that would settle the unknowns `[unverified-hypothesis]`

- Board schematic / BOM / PCB silk-screen photos of the amplifier IC and surrounding power stage; part marking readback.
- Scoped digital captures of PB6, PA13, PB13, PB7, PF0/PF1 against speaker output and supply current on the exact board revision, following `docs/audio-board-validation.md:11-25` (common time reference, ≥3 cold starts, sleep/wake, stock baseline, isolated current-limited bench fixture; **stop if limits cannot be established**).
- Gain-code calibration with an appropriate dummy load and audio analyzer: measure voltage, dB, skew (especially 1↔2), noise, clipping (`docs/audio-checklist.md:65`, `docs/audio-board-validation.md:19`).
- Android-side HAL/service dumps (`dumpsys media.audio_policy`, `lshal`, `/vendor/etc/audio_policy_configuration.xml`, `tda7708_7708L`/`dsp41` module dumps) plus I2C/SPI bus scan on the **SoC** side to identify codec/DSP/amp control registers and channel routing (`docs/audio-checklist.md:67`).
- Discovery of any amplifier `FAULT`/`THERM`/`SD`/`CLK`/`SDA` pins by continuity/schematic tracing, then measure die temperature, output current and fault behaviour before enabling protection (`docs/audio-checklist.md:66`).

---

## 5. Built firmware image & binary evidence `[measurement]`

Read-only binutils inspection (no image modified):

| Artifact | Evidence |
|---|---|
| `build-m0/n32g031/openfyt.bin` (47 KiB), `build-m0/n32g031/Stm32ud.bin` | `strings -a -n 4`: only `N32G031.Page0_5K.Flash64K.FYT.*.*`, `FYT-3000`, `2026.12.27 23:46:31 NOR_53_L7870_N32P48F64_3G_V:0.5_OpenFYT`. **No amplifier IC or audio protocol string.** |
| `build-m0/n32g031/openfyt.elf` | `arm-none-eabi-nm -a`: `amp_drive` (`08004dd8`), `amp_hold` (`08004e20`), `amp_off` (`080046dc`), `audio_amp_delay` (`0800a8f4`), `audio_amp_resting` (`0800a920`), `audio_amp_state` (`0800a948`), `audio_gain` (`0800a894`), `audio_up` (`0800a834`), `audio_diag`, `audio_stats`, `audio_trace`, `audio_record`, `apply` (`080039f8`), `pin` (`08003fd0`), `pins_setup` (`08003690`), `bus_tx_pin_enable`, `mute_toggle`, `user_mute`, `unmute`, `drop_user_mute`. Only control/telemetry symbols; no codec/DSP driver. |
| `build-incident/stock.bin` (43 KiB) / `stock.hex` | Stock original `2026.07.21 17:25:34 NOR_53_L7870_N32P48F64_3G_E60_V:1.0_FYT`, `<Date>Jul 21 2026<Time>17:25:28`. **No amplifier IC string.** |
| All `build*/**/*.bin` and `*.elf` regex scan | Zero matches for `tda####`, `tas####`, `lm####`, `tpa####`, `max####`, `cs####`, `ssm####`, `harman`, `bowers`, `wilkins`, `i2s`, `tdm`, `class-d`, `dsp##`, `7708`, `7808`. |
| `arm-none-eabi-objdump -d --disassemble=apply` | Confirms `pin()` calls for map pins, single port-F BSRR/CRL write for PF0/PF1 pair (`0x08003a20..0x08003a5e`), PA13 `pin()` + `bus_tx_pin_enable()` (`0x08003a5e..0x08003a6c`). |
| REA `binary_session` | No target open; Ghidra provider unconfigured (`GHIDRA_INSTALL_DIR` unset), Hopper available; binutils used instead. |

**Conclusion:** firmware images contain no amplifier identification, register map, or audio transport command. Any amp model claim must come from physical hardware or Android-side documentation, not these binaries.

---

## 6. Protection, thermal, fault and clipping handling

### 6.1 What is actually monitored `[source-code]`

| Mechanism | Signal / storage | Threshold & action | Anchor |
|---|---|---|---|
| Supply ADC | PA1 ch1 → `Inputs.supply` (8-bit `adc>>4`) | `SUPPLY_LOW=64`, `SUPPLY_OK=70`; `low_ms=T_LOW=500`, `ok_ms=T_OK=1200`, `T_LOW_LEAST=1110`; low sets `c->low`, `ready=false`, `lost_at`, drops user mute, logs `EVT_LOW_VOLT`; mute PB6 immediately and PB13 after `amp_hold()` | `board.c:538,552,557`; `core.h:12-13`; `power_mgr.c:240-272`; `core.c:2098,2027-2042` |
| L6315 high supply | same PA1 ADC | `SUPPLY_HIGH=168`, `SUPPLY_HIGH_OK=162` (0.5 s / 1.2 s), `Core.low` stands for high supply; mutes/powers off sound | `core.h:14-15`, `power_mgr.c:184,243,256,261`, `docs/user-guide.md:94` |
| Crank dip | `c->crank_held` + `POLICY_CRANK_MUTE` | `v<=low_off` sets `crank_held`, held `T_CRANK_HOLD=300 ms`; `mute_reason` bit 2; `EVT_CRANK_MUTE` logs raw supply | `power_mgr.c:249-252`, `core.c:2023-2025,2056`, `audio.c:99` |
| Low-battery latch / power policy | `pm.low_batt_latched`, `pm.adc_fault`, `pm.crank_active`, `pm.crank_min_adc`, `pm.adc_filt_q8`, calibrated mV limits | `low_off/low_on`, `crank_max_ds`, `low_debounce_ds`, `low_shut_mv`/`low_rec_mv`; latches deep sleep on repeated cranks; blocks wakes and saves | `power_mgr.c:148-163,180-181,187-222,246-247,271`, `core.h:238-250` |
| PVD flash gate | `PWR(4)&4` | ~2.7 V (`PWR(0)` `PLS=101,PVDEN=1`); refuses flash erase/program when low | `board.c:237-241,242-261` |
| SoC temperature | `soc_temp` from `F1 02` (host-reported °C), `temp_seen`, `overtemp` | `Policy.overtemp_c` (0..150, `core.h:37`): logs `EVT_OVERTEMP=15`, optional 3 beeps (`AUDIO_BEEP_WARN`), closed-loop PC15 fan `fan_on_c`/`fan_off_c`, `fan_failsafe_s` | `core.c:773-798,838-847`, `core.h:22,36-37`, `docs/protocol.md:130-131,146-147` |
| Audio counters & supply stats | `AudioLog` `amp_ms`, `amp_starts`, `amp_stops`, `amp_blocked`, `crank_mutes`, `gain_changes`, `muted_at`, `longest_mute`, `supply_min`, `supply_amp`, 40-entry ms trace | `supply_min` reset on ACC rise; `supply_amp` reset on PB13 rise, tracks minimum `in.supply` within 2 s of `amp_on_at` (`audio.c:103-109`); `amp_ms` counts ms PB13 high, reported as seconds (`audio.c:174`); `F4 0A` / `F2` | `audio.c:79-128,164-179`, `core.h:202-211`, `docs/protocol.md:264,268-278` |

### 6.2 What is NOT monitored `[source-code]` `[unverified-hypothesis]`

- **Amplifier fault / protect pin:** no GPIO input is assigned or read for amplifier fault. All GPIO inputs in `sample()` (`board.c:537-559`) are PB11/PF6/PF7/PB12/PB2/PB10/PA0/PA2/PA4/PA6/PA7/PB0/PB1 and ADC channels 0..4/6..9 (`board.c:392,538`).
- **Amplifier thermal / die temperature / overcurrent / speaker short / impedance / output DC offset:** none. `soc_temp` is a **host-reported SoC temperature** via `F1 02` (`core.c:838-847`), not an amplifier sensor; PC15 `fan` cools the SoC board, not proven to cool the amp.
- **Clipping / THD / output level / audio presence:** none. The MCU has no audio sample path (`agent1-dsp` finding; §1.1). `docs/user-guide.md:185`: "The MCU cannot sense sound from a speaker."
- **Amplifier diagnostics bus (I2C/SPI/UART):** none; no I2C/SPI peripheral initialised in `board.c`.
- **Released-pin electrical state:** `machine.py:1-8` is a behavioural model with no analog/electrical behaviour (`docs/audit/notes/agent7-architecture.md:492`); `docs/audio-checklist.md:47` explicitly leaves PB13/PA13/PB7/gain-line bias, sleep current and wake transients unmeasured.

**Explicit distinction (as required by `docs/audio-checklist.md:65-67`):** `PA1` supply ADC and `F1 02` SoC temperature are **SoC/supply-domain** measurements. They do **not** measure amplifier thermal, current, load, fault, or clipping. Enabling amp protection from `supply_min`/`supply_amp`/`soc_temp` would be an **unverified-hypothesis** until amp-side sensors are identified.

---

## 7. Overlaps with other agents / prior audits

| Item | Owner / prior ID | Relationship |
|---|---|---|
| DSP/audio sample-path boundary | `agent1-dsp` (DSP-002 gain calibration, DSP-003 end-to-end path) | Confirmed: MCU is GPIO control only; Agent 1 owns sample-path/gain-calibration proposals, this note owns amp sequencing/state predicates. |
| `audio_amp_state()` vs `outputs()` gate mismatch | `D-07`/`SM-08` (`docs/audit/notes/agent2-state-machine.md:363,467-478`), `IMP-16` (`docs/audit/2026-12-28/05-improvement-backlog.md:249-257`) | Same root cause; AMP-001 is the audio-side unification with register/telemetry detail. |
| Spurious boot `EVT_AMP(AMP_POWER)` | `D-08` (`agent2-state-machine.md:364`), `IMP-02` (`05-improvement-backlog.md:25-39`) | AMP-002 covers the amp-specific event suppression. |
| Host-not-ready leaves amp off indefinitely | `REL-D4` (`docs/audit/notes/agent6-reliability.md:130`), `IMP-03` (`05-improvement-backlog.md:41-55`) | AMP-001 makes the inhibited/pending telemetry truthful; AMP-004 covers explicit diagnostics of the condition. |
| Canonical GPIO register authority & dark-sleep hygiene | `IMP-08` (`05-improvement-backlog.md:121-135`) | AMP-003 adds the amp-line ownership/ordering assertions on top of canonical register definitions. |
| Physical bench validation (process) | `IMP-09` (`05-improvement-backlog.md:137-151`), `docs/audio-board-validation.md`, `docs/audio-checklist.md:47,65-67` | AMP-005..AMP-009 are the amplifier-specific bench gates; do not duplicate broader power bench. |
| 42 audio findings | `docs/audio-checklist.md:9-67` | Findings 01–30, 32–42 implemented in software/model; **31**, gain calibration, amp protection identification, codec/DSP identification remain unchecked (`:47,65-67`). |
| Android profiles / companion | `AudioData.java:77-145`, `AudioScreen.java:73-88`, `docs/user-guide.md:183-208`, `agent4-android` | Compatibility matrix §4.2 uses these; no Android change proposed. |

---

## 8. Amplifier proposals `AMP-001` .. `AMP-009`

**Every proposal is read-only here; none is implemented.** "Register / config fields" enumerates the exact register offsets, GPIO bits and stored configuration bytes involved — **no register is changed without verified documentation or a safe validation procedure.**

**Tier A — safe, model/test-verifiable (no physical-board assumption).**  
**Tier B — gated on physical measurement per `docs/audio-board-validation.md`.**

### AMP-001 — Unify amplifier start-allow predicate between `outputs()` and `audio_amp_state()`
| Field | Detail |
|---|---|
| Tier / Priority / Category | **A — safe, verifiable** / P2 / Diagnostics + State Machine |
| Maps from | `D-07`, `SM-08`, `IMP-16`, §2 divergence |
| Current implementation | `outputs()` (`core.c:2008,2028-2032`) gates PB13 on `power==PWR_RUN`, `audio_up()`, `c->alive`, `c->ready`, `!c->amp_off_at`; `audio_amp_state()` (`audio.c:39-57`) checks only `audio_up()` plus timers. |
| Problem | `F2 byte 59` and `F4 09 signal 14` can report `AMP_PENDING` with nonzero `amp_remaining` while PB13 never rises. |
| Evidence | `audio.c:39-57`; `core.c:2008,2028-2032`; `docs/protocol.md:192,195`; `core_test.c:970-989` |
| Register / config fields | **No MMIO register change.** Reads `Policy.flags` bit4 (offset 16), `Policy.amp_on_ds` (17), `AudioOptions.amp_rest_ds/amp_start_ds/amp_warm_ds` (18/19/20, `Settings` +348), `Core.power`, `.acc`, `.low`, `.soft`, `.soft_at`, `.reboot`, `.alive`, `.ready`, `.amp_session`, `.amp_due`, `.amp_explicit_off`, `.amp_off_at`, `.amp_on_at`, `.amp_off_until`, `.amp_at`, `.warm`, `Outputs.amp`. `F2` bytes 59 and 62..63 unchanged layout. |
| Proposed improvement | Factor `bool audio_amp_start_allowed(const Core *c)` into `audio.c`/`audio.h`; call from `outputs()` and `audio_amp_state()`; return `AMP_INHIBITED` (or `AMP_IS_OFF` when no wish) when blocked and no active transition timer; keep pin behaviour byte-identical. |
| Expected benefit | Telemetry matches actual PB13 behaviour; no masked host-not-ready failure. |
| Performance impact | Negligible (inlined helper). |
| Compatibility risk | Low — telemetry state mapping changes only in the previously inconsistent case; wire layout unchanged. |
| Complexity / Risk | Low / Low (≈15 lines). |
| Dependencies | None; coordinate with `IMP-16` and Android `OpenFytProtocol.DiagSnapshot` consumers. |
| Verification | `core_test.c` `audio_state` (970), `amp_gate` (1063), `amplifier` (603); `tests/compare.py` stock pin equivalence. |

### AMP-002 — Suppress spurious boot `EVT_AMP(AMP_POWER)`
| Field | Detail |
|---|---|
| Tier / Priority / Category | **A — safe, verifiable** / P3 / Diagnostics |
| Maps from | `D-08`, `IMP-02` |
| Current implementation | `core_init()` zeroes `out.amp=PIN_LOW`; `power_init()` → `cut()` → `rest()` calls `amp_drive(c,false,AMP_POWER)` even though PB13 never rose, logging `EVT_AMP` argument 2 at boot. |
| Problem | `F3` black-box log shows an amplifier-off-by-power-loss event before any amp start, misleading diagnostics. |
| Evidence | `core.c:2280-2303`, `core.c:1959-1966`; `power_mgr.c:282-302,522-529`; `docs/protocol.md:239`; `agent2-state-machine.md:364` |
| Register / config fields | **No MMIO register change.** Reads `c->booted`, `Core.out.amp`, `EVT_AMP=13` (`core.h:182`), `AMP_POWER=2` (`core_internal.h:61`); `F3 01/02` event log layout unchanged. |
| Proposed improvement | Suppress `log_event(EVT_AMP,...)` in `amp_drive(false, AMP_POWER)` when `!c->booted && c->out.amp==PIN_LOW && !c->audio.amp_starts`; otherwise unchanged. |
| Expected benefit | Truthful boot event log. |
| Performance impact | Negligible. |
| Compatibility risk | Low — event log content only; no pin or timing change. |
| Complexity / Risk | Low / Low. |
| Dependencies | `IMP-02` (atomic state entry). |
| Verification | `core_test.c` event-log assertions; `F3` capture at boot has zero `EVT_AMP`; `tests/compare.py` pin/timing equivalence. |

### AMP-003 — Explicit amplifier GPIO ownership & ordering contract (register-level tests)
| Field | Detail |
|---|---|
| Tier / Priority / Category | **A — safe, verifiable** / P2 / Hardware abstraction + Process |
| Maps from | `IMP-08`, `audio-checklist.md:29`, `board_audio_test.py` |
| Current implementation | `apply()` (`board.c:577-654`) writes 10 pins via `map[]`, then paired `gain_pins()`, then PA13; `pin()` writes BSRR `g[6]` (`0x18`) and mode `g[0]` (`0x00`); `gain_pins()` writes port-F BSRR + CRL once; `handover()` orders PB6→PA13→PB13. |
| Problem | Pin meanings and order live in literal offsets/comments with no compile-time or test assertion tying `Outputs` fields to board pins; a future register-header refactor could silently invert an amp line. |
| Evidence | `board.c:68-90,317-325,345-362,577-591`; `board_l7870.h:6-35`; `machine.py:308-319`; `board_audio_test.py:17-41,75-99` |
| Register / config fields | `GPIO(A/B/F, 0x00)` mode (2 bits/pin), `0x14` ODR, `0x18` BSRR (`pin` set bit `n`, reset bit `n+16`), `0x24` AF select for PA13/PA14 (`board.c:303-306,353`), `g[3]`/`0x0C` PUPDR (PB6/PB13/PB7/PF0/PF1 = none; PA13 = pull-up). Pins: PB6, PB13, PA13, PB7, PF0, PF1. |
| Proposed improvement | Add named constants/asserts for the amp GPIO map and a board-level test asserting: (a) PB6 driven before PB13 rise; (b) no intermediate PF0/PF1 code on any of the 16 transitions; (c) PF0/PF1/PB7/PB13 `MODE_IN` on sleep; (d) PA13 AF/pull-up until `T_MUTE_PIN` and SWD restoration at handover. **Documentation/test only; no pin or register value change.** |
| Expected benefit | Prevents silent register/pin-order regressions during any future header refactor. |
| Performance impact | None at runtime. |
| Compatibility risk | None if byte-identical binary is verified. |
| Complexity / Risk | Low / Low. |
| Dependencies | `IMP-08`. |
| Verification | `board_audio_test.py`, `board_audio_test.py::handovers`, `::gains`; byte-identical binary diff vs baseline. |

### AMP-004 — Diagnose and surface audio/amp gating state (no pin change)
| Field | Detail |
|---|---|
| Tier / Priority / Category | **A — safe, verifiable** / P3 / Diagnostics |
| Maps from | `REL-D4`, `IMP-03`, `docs/audio-checklist.md:25,32,34` |
| Current implementation | `F2` exposes `mute_reason`, `audio_flags`, `amp_state`, `amp_remaining`, `pa13_cause`, `gain`, `gain_now`, `mute_more`; `F4 09` logs 18 signals plus `TRACE_AMP_REQUEST=32`/`TRACE_AMP_BLOCKED=33`; `AudioData.explain()` decodes causes. |
| Problem | A host that is `alive` but never sends `01 00 00` leaves amp off and PB6 muted with no bounded timeout or dedicated reason (`REL-D4`); operators must infer from multiple bits. |
| Evidence | `core.c:189-203,264-267,998-1007,2054-2068`; `audio.c:58-62,132-150`; `docs/protocol.md:189-200`; `AudioData.java:222-246`; `docs/audit/notes/agent6-reliability.md:130` |
| Register / config fields | **No MMIO register change.** `F2` bytes 57 (`mute_reason`), 58 (`audio_flags`), 59 (`amp_state`), 62..63 (`amp_remaining`), 66 (`pa13_cause`), 68 (`gain_now`), 69 (`mute_more`) — trailing-append only per `docs/protocol.md:337`; `F4 09` signal IDs 9..16, 32..33; `Core.audio.amp_blocked`. |
| Proposed improvement | Add explicit, opt-in diagnostic latch/flag for "host alive but no state query" and clarify `QUIET_*`/`mute_reason` decoding in companion; **no automatic amp enable, no stock extra frames.** |
| Expected benefit | Faster bench/field triage of silent audio without altering stock behavior. |
| Performance impact | Negligible. |
| Compatibility risk | Low if appended/trailing-only and gated on capability bit; preserve prefix readers. |
| Complexity / Risk | Medium / Low. |
| Dependencies | `AMP-001`, `IMP-03`. |
| Verification | `core_test.c audio_state`, `CompanionTests.java` F2 prefix-length checks (`docs/audio-checklist.md:57`), `tests/compare.py`. |

### AMP-005 — Measure actual amplifier control-line polarity, released bias and turn-on/off transients
| Field | Detail |
|---|---|
| Tier / Priority / Category | **B — GATED ON PHYSICAL MEASUREMENT** / P0 / Hardware validation |
| Maps from | `audio-checklist.md:31`, `docs/audio-board-validation.md:13-21`, `IMP-09` |
| Current implementation | PB6 HIGH is assumed unmuted; PB13/PB7 HIGH assumed enable/antenna; released PB13/PB7/PF0/PF1 assumed inactive Hi-Z (no internal pull). All from machine-model observation (`board.c:1-3`, `specifications/head-unit.md:5,147-152`). |
| Problem | Machine model only checks register writes; cannot determine electrical load on a released pin, amplifier polarity, audibility, startup pop, or current draw. PA13 probe attachment can change bias. |
| Evidence | `board.c:1-3,68-90,342-343,578-591`; `docs/audio-board-validation.md:3,11-21`; `docs/audio-checklist.md:47`; `specifications/head-unit.md:142,149-151` |
| Register / config fields | **No register change permitted before measurement.** Lines to probe: PB6, PA13, PB13, PB7, PF0, PF1, PB14, PB3, PA11/PA12, PA1 supply; `Policy.mute_lead_ds` (6), `Policy.amp_on_ds` (17), `Policy.amp_off_ds` (18), `AudioOptions.amp_start_ds` (19), `amp_warm_ds` (20), `amp_rest_ds` (18); `control.py audio-test --step` stimulus (`docs/audio-board-validation.md:21`). |
| Proposed improvement | Execute `docs/audio-board-validation.md` bench record on the exact board revision with current-limited supply, DMM and scope; record actual PA13 bias/first driven edge, PB13/PB7/PF0/PF1 released voltages, sleep current, amp turn-on/off noise, and shortest pop-free delays; compare with stock baseline; record outliers. |
| Expected benefit | Converts `[unverified-hypothesis]` polarity/bias claims into `[measurement]`; establishes safe electrical limits. |
| Performance impact | None (bench procedure). |
| Compatibility risk | Unknown until measured; **stop if hardware identity, limits, audible transient limits, idle-current budget or recovery route cannot be established** (`docs/audio-board-validation.md:26`). |
| Complexity / Risk | Bench / Medium (single-unit risk; follow `docs/single-unit-runbook.md`). |
| Dependencies | `docs/single-unit-runbook.md` authorization, stock backup, `IMP-09`. |
| Verification | Signed bench record with raw analog/digital traces, board revision, firmware build, policy bytes, probe type, ≥3 cold starts per configuration. |

### AMP-006 — Gain-code calibration (G0..G3) and mute-around-gain validation
| Field | Detail |
|---|---|
| Tier / Priority / Category | **B — GATED ON PHYSICAL MEASUREMENT** / P1 / Hardware calibration |
| Maps from | `audio-checklist.md:65` (unchecked), `docs/audio-board-validation.md:19,22`, `agent1-dsp` DSP-002 |
| Current implementation | `gain_pins()` emits code `(PF1<<1)|PF0` in one BSRR write; `audio_gain()` precedence reverse > call > source > common; `gain_mute_10ms` and `source_mute_10ms` mute PB6 around changes. |
| Problem | Nobody has measured which gain code is louder, its dB step, physical skew (especially 1↔2), output voltage, clipping or noise. |
| Evidence | `board.c:79-90`, `core.c:1992-2001,2111-2114`, `audio.c:7-27`, `docs/audio-checklist.md:65`, `docs/user-guide.md:208`, `docs/audio-board-validation.md:19,22` |
| Register / config fields | **No register change before measurement.** `GPIO(F,0x00)` mode bits 0/2, `GPIO(F,0x18)` BSRR bits 0/1/16/17; `AudioOptions` offsets 0..13 (`source_gain[7][2]`), 14 (`call_gain`), 15 (`reverse_gain`), 16 (`gain_mute`, 0..50 ×10 ms), 17 (`source_mute`, 0..100 ×10 ms); `Settings.gain` via `0B 05 n`. |
| Proposed improvement | Exercise all 16 ordered gain transitions with a stable source and appropriate load; measure output voltage/dB, skew, clipping, noise and audibility of `gain_mute`/`source_mute` at 0/50/200 ms; only then assign meaningful labels or change default mute timings. |
| Expected benefit | Eliminates guesswork in gain overrides; validates pop-free gain switching. |
| Performance impact | None. |
| Compatibility risk | **Do not change G0..G3 ordering or default mute timings before measurement**; retain G0..G3 labels (`docs/audio-checklist.md:65`). |
| Complexity / Risk | Bench / Medium. |
| Dependencies | `AMP-005`; coordinate with `agent1-dsp` DSP-002. |
| Verification | Scope/audio-analyzer capture of both PF pins simultaneously plus speaker/load output for all 16 pairs; `board_audio_test.py::gains` for register-level no-intermediate-code invariant. |

### AMP-007 — Identify amplifier fault, thermal, current and clipping feedback before any protection logic
| Field | Detail |
|---|---|
| Tier / Priority / Category | **B — GATED ON PHYSICAL MEASUREMENT** / P1 / Protection |
| Maps from | `audio-checklist.md:66`, §6 |
| Current implementation | Only PA1 SoC supply ADC (`SUPPLY_LOW=64`/`SUPPLY_OK=70`), `low_batt_latched`, `crank_held`, `PVD`, and host-reported `F1 02` `soc_temp` + PC15 fan are monitored. No amp fault/thermal/current/clipping input. |
| Problem | Supply ADC and SoC temperature do not measure amplifier junction temperature, output current, speaker faults or clipping; protection added from those would be unjustified. |
| Evidence | `board.c:392,447,538,552`; `power_mgr.c:240-272`; `core.c:773-798,838-847`; `audio.c:103-109`; `docs/audio-checklist.md:65-67`; `docs/protocol.md:172` |
| Register / config fields | **No register/proposal change permitted.** Reserved/free MCU inputs would first need schematic/continuity identification (candidate pins currently assigned: PB11 headlight, PF6/PF7 indicators, PB10 handbrake, PB2 reverse, PB12 ACC, PA1/PA3 ADC, PA0/PA2/PA4/PA6/PA7/PB0/PB1 ladders). `Core` has no amp-fault field; `F2`/`F4 0A` layouts must stay trailing-append only (`docs/protocol.md:337`). |
| Proposed improvement | Physically identify any amp `FAULT`/`THERM`/`SENSE`/diagnostics pins and measure behaviour under overtemperature/overcurrent/clipping across the exact amplifier variants; only after that specify new telemetry and protection policy. |
| Expected benefit | Real amplifier protection instead of an unvalidated SoC-supply proxy. |
| Performance impact | Unknown until design exists. |
| Compatibility risk | **High if guessed**; zero now because nothing is changed. |
| Complexity / Risk | Hardware discovery / High. |
| Dependencies | `AMP-005`, `AMP-008`. |
| Verification | Schematic/BOM + scoped fault-injection bench records on each supported board revision; no firmware register writes until accepted. |

### AMP-008 — Amplifier hardware identity and audio-path discovery (IC, interface, power, protection, diagnostics)
| Field | Detail |
|---|---|
| Tier / Priority / Category | **B — GATED ON PHYSICAL MEASUREMENT** / P0 / Hardware identification |
| Maps from | `audio-checklist.md:67`, §4 unknowns, §5 binary scan, `agent1-dsp` DSP-003 |
| Current implementation | Repository contains only discrete GPIO control (`board.c`), stock baseline strings (`docs/single-unit-runbook.md:20-23`), and firmware images with zero amp IC strings. |
| Problem | Model, chipset, interface, channels, input format, sample rate, bit depth, rated power and protection/diagnostics are all unknown; inventing them would invalidate the audit. |
| Evidence | `board.c:1-3,578-591`; `docs/single-unit-runbook.md:20-23`; `docs/audio-checklist.md:67`; `specifications/head-unit.md:5,229-234`; §5 `[measurement]` |
| Register / config fields | **No MCU register change.** Inspection targets: amplifier IC silkscreen/BOM; SoC-side audio I2S/TDM/I2C/SPI pins (not present on the N32G031); Android `dumpsys media.audio_policy`/HAL modules `tda7708_7708L(0)`/`dsp41`; PB13/PB7 supply and current; DC-DC/amp rails. |
| Proposed improvement | Perform read-only board identification and Android audio-routing dump, then populate §4 inventory with measured facts. Gate EQ, balance, fader, crossovers, subwoofer, timing, limiting, microphone processing on that result (`docs/audio-checklist.md:67`). |
| Expected benefit | Resolves every `unknown — requires physical board identification / measurement` cell with real evidence. |
| Performance impact | None (inspection). |
| Compatibility risk | None. |
| Complexity / Risk | Bench/tooling / Low–Medium. |
| Dependencies | `docs/single-unit-runbook.md` bench rules. |
| Verification | Board photos + BOM excerpt + Android audio policy dump + scope/protocol-analyzer capture, cross-checked against stock baseline. |

### AMP-009 — Variant certification: standard OEM vs Harman Kardon vs Bowers & Wilkins vs aftermarket
| Field | Detail |
|---|---|
| Tier / Priority / Category | **B — GATED ON PHYSICAL MEASUREMENT** / P1 / Compatibility |
| Maps from | §4.2, `docs/single-unit-runbook.md:14`, `docs/comparison.md:29,100-111`, `AudioData.java:77-99` |
| Current implementation | Only three companion starting-point profiles ("No amplifier", "Factory amplifier", "External amplifier") exist; `AudioData.profilePolicy()` explicitly preserves `POLICY_AMP_ALWAYS_ON` for "Factory amplifier" but no per-brand hardware config exists. |
| Problem | HK, B&W, aftermarket and non-L7870 variants may differ in PB13 polarity, gain-code mapping, amp warm-up time, fault handling or DSP routing. Some variants need a different stock MCU package (`docs/single-unit-runbook.md:14`). |
| Evidence | `AudioData.java:77-99`; `docs/user-guide.md:76,92-95`; `docs/single-unit-runbook.md:14`; `docs/comparison.md:29` ("No build as old as the unit's was available"); `specifications/head-unit.md:234` |
| Register / config fields | **No register change.** Per-variant evidence to record: `Settings.lines` (`LINE_AMP=1`, `LINE_ANTENNA=2`, `core.h:128`), `Policy.flags` bit4, `Policy` offsets 6, 17, 18, `AudioOptions` offsets 16..21, plus the actual GPIO polarity/gain/delay measurements from `AMP-005`/`AMP-006`. |
| Proposed improvement | Define a per-variant hardware qualification checklist (bench measurement + stock baseline + companion profile selection) before claiming compatibility; keep "Factory amplifier" conservative and never auto-enable `POLICY_AMP_ALWAYS_ON` on an unidentified board. |
| Expected benefit | Prevents unsafe firmware or profile application to an unverified amplifier variant. |
| Performance impact | None (process/documentation). |
| Compatibility risk | Unquantified until qualified; treat all unmeasured variants as unsupported. |
| Complexity / Risk | Bench + process / Medium. |
| Dependencies | `AMP-005`, `AMP-006`, `AMP-008`, `docs/single-unit-runbook.md`. |
| Verification | Per-variant signed bench record with stock comparison; updated §4 inventory per variant. |

---

## 9. Explicit unknowns register (do not assume)

1. Amplifier IC model, chipset, channels, input interface, sample rate, bit depth, rated power, thermal/current/clipping protection and diagnostics bus — **unknown — requires physical board identification / measurement** for every variant.
2. Whether PB13 HIGH genuinely enables the power amplifier, PB7 HIGH powers an antenna, PA13 HIGH silences audio, and PF0/PF1 code order — **unverified-hypothesis** (emulator-observed pin behaviour, no board measurement). `specifications/head-unit.md:147-152` "Measured on a board: No".
3. Electrical state of released PB13, PB7, PF0, PF1 (Hi-Z with no internal pull) and PA13 (AF/pull-up during first 10.055 s) — **unknown**; `docs/audio-board-validation.md:17-18` requires DMM/scope.
4. Whether the stock weak pull-up on PA13 is sufficient during the debug window — **unknown**, `specifications/head-unit.md:142`.
5. Any Harman Kardon / Bowers & Wilkins / aftermarket hardware differences — **unknown — no evidence in this repo**.
6. Stock MCU behaviour on older 2023.10.19 build and on L6315 hardware — **unknown** (`specifications/head-unit.md:145`, `docs/user-guide.md:76`, `docs/comparison.md:29`).
7. Amplifier-side turn-on/turn-off pop thresholds and minimum safe `amp_rest_ds` — **unknown** until `AMP-005`/`AMP-006` bench records exist.
