# Agent 3 — Audio Routing & Android Integration Investigation (read-only)

**Date:** 2026-12-28 · **Scope:** `OpenFYT-MCU` working tree at `4a42712` (clean tracked tree; only untracked `docs/audit/**` present).
**Approval gate:** No production source, firmware, config, header, test or binary was modified. This file is the only artifact created.
**Proposal namespace:** `AND-001`..`AND-0xx` (this audio audit). Distinct from legacy `AND-01`..`AND-14` in `docs/audit/notes/agent4-android.md` and `IMP-xx` in `docs/audit/2026-12-28/05-improvement-backlog.md`; cross-references are explicit below.

**Evidence labels used throughout:**
- `[source-code]` — directly read from a file in this repository, with `file:line`.
- `[configuration]` — protocol/policy/storage layout in docs or struct definitions.
- `[hardware-level]` — pin/bus claims derived from firmware/board register writes and the emulator-derived head-unit specification, **not** board measurements.
- `[measurement]` — only where this repo contains an explicit measured/model-observed value; no physical bench measurement is claimed by this audit.
- `[unverified-hypothesis]` — inference about stock vendor Android or physical hardware that cannot be proven here.

**Critical source-vs-artifact staleness finding [source-code]:** `android/OpenFYT-Companion.apk` (210,522 B, mtime `Dec 28 08:21`) contains `Lorg/openfyt/companion/DrivingStateBridge;` and `"SOURCE_STALE_MS"`, while `android/src/org/openfyt/companion/` in HEAD has **no** `DrivingStateBridge.java` — it was deleted in commit `acf9f67 Remove the driving-state bridge and fix the stock MCU screen`. Consequently `docs/audit/notes/agent4-android.md` and the derived `docs/audit/2026-12-28/04-findings-register.md` / `05-improvement-backlog.md` describe a **stale auto-`F1 06` bridge** that does not exist in current source. All Android claims below are verified against current `android/src`, with APK differences called out explicitly.

---

## 1. Explicit absence determination: Android audio stack source

Question: do Audio HAL, AudioFlinger, `audio_policy_configuration.xml`, AudioPolicyService, audio focus internals, Bluetooth/USB audio stack, navigation/telephone/notification mixing, or microphone routing source exist **anywhere** in this repository or its bundled artifacts?

**Answer: No. None of those subsystems exist in this repository.** Evidence:

| Subsystem | Result | Evidence |
|---|---|---|
| Audio HAL / `audio.hal` / `libaudiohal` | Absent | Repo-wide ripgrep for `AudioFlinger\|audio_policy\|AudioPolicyService\|audio\.hal\|libaudiohal\|AUDIOFOCUS\|setStreamVolume\|MediaPlayer\|AudioRecord\|AudioTrack\|Microphone\|mic_routing` over all text files returned only 12 matches (§1.1). No `vendor/`, `frameworks/`, `hardware/`, `system/`, or AOSP tree exists. |
| `audio_policy_configuration.xml` / policy XML | Absent | Full inventory of `*.xml` shows only `android/AndroidManifest.xml`, `android/res/drawable/ic_*.xml`, `android/res/xml/device_filter.xml`, and copies under `build/*/source/...` and `.claude/worktrees/...`. No audio policy or mixer XML. |
| AudioFlinger / AudioPolicyService internals | Absent | Same repo-wide grep; only `android/src/org/openfyt/companion/ReverseDucking.java` imports any `android.media.*` class. |
| Audio focus internals | Absent (consumer only) | `ReverseDucking.java:4-6,53-71` calls the public `AudioManager.requestAudioFocus(AudioFocusRequest)` / `abandonAudioFocusRequest` APIs. No framework implementation or focus-policy source. |
| Bluetooth / USB audio stack | Absent | Only `"Bluetooth"` string is `docs/protocol.md:194` describing `F2.call` (`1` when Bluetooth/phone call active); `docs/single-unit-runbook.md:24` lists an OEM Bluetooth version string `BLINK_2161_V5.0_RELEASE`. No BT/USB audio source, no `BluetoothAdapter`, no `UsbAudio` class. `SerialLink.java:26-30` is a USB-UART CDC/ACM/CP210x/CH340/FTDI bulk-transfer link, not USB audio class. |
| Navigation / telephone / notification mixing | Absent | No `AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE`, `USAGE_VOICE_COMMUNICATION`, or notification policy code. Only `ReverseDucking` uses `USAGE_ASSISTANCE_SONIFICATION` / `CONTENT_TYPE_SONIFICATION` (`ReverseDucking.java:54-55`). Call state is a **reported** flag from stock Android (`docs/protocol.md:194`, `core.c:677-684`), not mixed by OpenFYT. |
| Microphone routing | Absent | Zero occurrences of `AudioRecord`, `Microphone`, `mic`, or `USAGE_VOICE_COMMUNICATION` in Java/C sources. |
| Codec / DSP / EQ / I2S / TDM / PCM routing | Absent | Repo-wide search for `equalizer\|DSP\|codec\|crossovers\|subwoofer\|fader\|balance\|i2s\|tdm\|spdif` over `*.c/*.h/*.java/*.py/*.md` found no audio-signal-processing implementation (only matched `BALANCED` power profile / `seq` identifiers). `docs/audio-checklist.md:67` explicitly records: "Identify the codec or DSP, owning service, routing and supported controls before implementing EQ, balance, fader, crossovers, subwoofer controls, timing, limiting or microphone processing. The existing source and GPIO interfaces do not provide those operations." |
| Bundled `android/OpenFYT-Companion.apk` | Contains only Dalvik bytecode + resources | `unzip -l android/OpenFYT-Companion.apk`: 22 entries, no `lib/*.so`, no assets, no XML policy; single `classes.dex` (420,588 B). `strings -a classes.dex` shows only `Landroid/media/AudioManager;`, `Landroid/media/AudioFocusRequest;`, `Landroid/media/AudioFocusRequest$Builder;`, `Landroid/media/AudioManager$OnAudioFocusChangeListener;`, `requestAudioFocus`, `abandonAudioFocusRequest`, `onAudioFocusChange`, `setOnAudioFocusChangeListener`, plus `DrivingStateBridge.java` and `ReverseDucking.java`. Zero `AudioFlinger` / `audio_policy` / `AudioRecord` / `AudioTrack` / `bluetooth` references. |

**Conclusion [source-code]:** OpenFYT does **not** own Android's audio signal path. It is a **GPIO + 2-bit gain + serial-control plane** layered on top of the stock FYT UIS7870/UIS7862 Android image. The stock vendor image (its `audio_policy_configuration.xml`, HAL, AudioFlinger, mixer routes, Bluetooth/phone/navigation policy) is **not in this repository**. Any statement about how Android actually ducks, mixes, or routes streams is `[unverified-hypothesis]` until that vendor image is investigated on-device.

### 1.1 Full result of the repo-wide grep (12 matches)

`android/src/org/openfyt/companion/ReverseDucking.java:5,6,13,18,23,49,53,62,69,71`; `docs/protocol.md:194`; `docs/single-unit-runbook.md:24`. That is the complete set.

---

## 2. Complete MCU↔Android host serial protocol relevant to audio

### 2.1 Framing and link parameters [source-code] [configuration]

- Physical link: `USART1`, `PA9` MCU TX / `PA10` MCU RX, `115200 8N1` (`docs/protocol.md:9`, `specifications/head-unit.md:26`, `android/src/org/openfyt/companion/SerialLink.java:27`). Companion configures USB-UART adapters to `115200 8N1` (`SerialLink.java:295-319`).
- Frame: `88 55 LEN_HI LEN_LO PAYLOAD[1..300] XOR`, `XOR = LEN_HI ^ LEN_LO ^ all PAYLOAD` (`docs/protocol.md:11-20`; builder `OpenFytProtocol.java:294-308`; parser `OpenFytProtocol.java:319-347`; MCU parser `core.c:1259-1288`, `FRAME_MAX=300` at `core.h:10`).
- `PAYLOAD[0]` is the command opcode. Every valid frame marks `alive(c)` in `PWR_RUN..PWR_SETTLE` (`core.c:1272`), but `heard_in()` explicitly **excludes** `0xF0..0xF6` and `0xEB` from trial-mode host-liveness proof (`core.c:997-1007`, `docs/protocol.md:5`); `01 AA 56/60` yields `HEARD_UP`, `01 00 00` yields `HEARD_INIT`, other `01 00 xx` yields `HEARD_STATE`.
- Fragment timeout: MCU discards a partial host frame after `T_FRAME=100 ms` (`core_internal.h:36`, `core.c:2328-2333`). Android reader polls bulk IN every 150 ms (`SerialLink.java:363`), writer bulk OUT timeout 300 ms (`:340`), single writer thread with 16-entry `ArrayBlockingQueue` (`:55-63`), `send()` returns queue admission only (`:322-351`).

### 2.2 Host (Android / stock FYT) → MCU commands touching audio

All rows are `[source-code]` unless marked. "Stock" commands are sent by the stock FYT Android services (`specifications/head-unit.md:76-120,124-177`); "OpenFYT" commands are extensions (`docs/protocol.md:22-32`). Companion builders are in `OpenFytProtocol.java`, `AudioData.java`, `StockMcu.java`, `AudioScreen.java`, `MainActivity.java`.

| Command (exact bytes after framing) | Direction | Effect / audio semantics | Companion builder (file:line) | MCU entry (file:line) |
|---|---|---|---|---|
| `01 00 00` | host→MCU | Full state announce (`announce()`): sets `ready=true`, emits `01 00 00 10`/`11`, `01 00 04 <source>`, `01 00 00 02`/`03` mute state, `01 00 00 04`/`05` host silence (`01 00 00 04` = `host_silent`, `05` = not), `01 00 30 <beep>`, `01 00 56 <amp>`, `01 00 62 <antenna>`, `0B 04`/`0B 06` brightness/gain, `01 00 24 <handbrake>`, `01 00 23 02/03` reverse; schedules `T_SOUND=3000 ms` unmute and `amp_session` start. Companion does **not** send it on USB connect (stock Android does). | `StockMcu.cmdFullState()` (`StockMcu.java:30-32`) | `core.c:663`, `announce()` `core.c:513-560` |
| `01 01 11` | host→MCU | Alias of `01 00 10` → `source(c,0)` idle, only when `!power_table_held()` | `StockMcu.java` (raw path) | `core.c:1149` |
| `01 00 10`–`2C` (mapped subset) | host→MCU | Audio source selection; replies `01 00 04 <reported>` **only on change** (§3.1). Ignored while `c->reverse` (physical). | `StockMcu.java` raw / bench | `core.c:653-661` (`src_map`), `source()` `core.c:615-627` |
| `01 00 18`, `01 00 1B` | host→MCU | Special sources `8` / `0x0E`; accepted only when `!c->call` | — | `core.c:676` |
| `01 00 1C` | host→MCU | Call toggle: start emits `01 00 00 10` twice, sets `c->call=true`; end calls `call_ended()` → sets `source=0x0E`, emits `01 00 00 11` and `01 00 10 <previous>` (or `01 00 04 0x0E` if source was `0x0E`/`4`). Ignored while `c->reverse` (physical). | — | `core.c:677-684`, `call_ended()` `core.c:629-634` |
| `01 00 05` / `01 00 06` | host→MCU | Legacy relative mute toggle (`05`) / lift user mute (`06`). Replies `01 00 00 02` muted / `03` unmuted. In reverse, allowed only to drop `mute_kept` parking-tone restoration. `06` sets `host_back=true` if `resuming` else cancels `muted` with `lag()`. | `OpenFytProtocol.cmdMuteToggle:387`, `cmdUnmute:388` (unused by live UI) | `core.c:666-675`, `mute_toggle()` `core.c:585-588`, `user_mute()` `core.c:581-584` |
| `F1 05 <0\|1>` | host→MCU | Absolute user mute; identical setting is idempotent (unlike `01 00 05`). `1` also cancels `mute_kept`; `0` clears `mute_kept`. Echoes `F1 05 <0\|1>`. Gated on `FEATURE_POLICY`? Handler unconditional in `policy_command`, feature bit 11 (`F4 02`). | `OpenFytProtocol.cmdUserMute:384-386`, `AudioControl.mute:59-63` | `core.c:825-830`, `mute_toggle()` `core.c:585-588` |
| `01 AA 56` / `01 AA 60` | host→MCU | Host-up heartbeat / sign of life; `HEARD_UP` (`core.c:1005`). Ends `temp_mute_until` (`01 AA 71`) and `unmute()` unless `resuming && !settled`. `56` additionally clears user mute (with `unmute_lag_ds` → `lag()`, else immediate). Replies `01 00 89 56/60`. Optional `06 20 <n>` arms host heartbeat timeout; missed → power-cycle (`specifications/head-unit.md:38`). | `OpenFytProtocol.cmdKeepAlive:383` (`01 AA 60`, opt-in `MainActivity.java:139-148`) | `core.c:589-598`, `core.c:1191-1192` |
| `01 AA 71` | host→MCU | Temporary mute: PB6 for `temp_mute_ds` (0 → `T_TEMP_MUTE=2900 ms`), PA13 for `+T_TEMP_SOUND=2050 ms`; `quiet_for(QUIET_TEMP, ...)` | — (stock Android) | `core.c:601-606`, `core_internal.h:29` |
| `01 00 A0` / `A1` / `A2` | host→MCU | **Host silence (PA13) latch**: `A0` calls `host_silence(false)` → `sound(c,0)` and replies `01 00 00 05`; `A1` (stay silent after next interruption) and `A2` (silent now) call `host_silence(true)` and reply `01 00 00 04`. `A2` also calls `silence(QUIET_HOST)`. `host_silent` blocks `sound_due` release at `core.c:2101` and sets `F2.audio_flags` bit 3 and `pa13_cause=QUIET_HOST(3)`. | `AudioScreen.java:29-30` test steps (`01 00 A2`/`A0`); `AudioScreen.java:314` restore | `core.c:645-647`, `host_silence()` `core.c:203` |
| `01 E7 00 <sub>` | host→MCU | `p[1]==0 && p[0]` clears `host_silence` and replies `01 00 00 05` | — | `core.c:1172` |
| `01 00 30` / `30 <arg>` | host→MCU | `sound(c,0)` → immediate request to lift PA13 silence | — | `core.c:1212-1213` |
| `76 <n>` | host→MCU | Timed PA13 pulse `QUIET_PULSE` for `(n-1)*100+10 ms` (`n=0` → `sound(c,0)`) | — | `core.c:1231-1236` |
| `01 00 53` / `54` | host→MCU | Key-beep buzzer off / on (`beep_switch`), replies `01 00 30 <0\|1>`. Buzzer (`PA12`, 2 kHz via TIM6, `core.c:271-295`, `board.c:640-653`) is **independent of speaker mute** (`specifications/head-unit.md:56`, `docs/protocol.md:144`). | `OpenFytProtocol.cmdKeyBeep:391`, `AudioControl.beep:76-79` | `core.c:693`, `beep_switch()` `core.c:282-288` |
| `01 00 52` | host→MCU | One short beep (`01 00 31 00`); ignored without reply if within `T_BEEP_AGAIN=100 ms` of last. Ungated by `c->ready`. | `AudioScreen.java:37` test step | `core.c:641-644`, `beeps()` `core.c:275-279` |
| `01 00 56` / `57` | host→MCU | Saved AMP_CON (`PB13`) off / on; replies `01 00 56 <0\|1>`. `line_command(LINE_AMP)` sets `amp_explicit_off`, `amp_want`, records `TRACE_AMP_REQUEST`/`TRACE_AMP_BLOCKED`, enforces `audio_up(c) && amp_session`, start delay (`amp_start_ds`/`amp_warm_ds` or `T_AMP_FREE=4500 ms` for stock early `57`), `amp_rest_ds` minimum off time. | `OpenFytProtocol.cmdAmp:389`, `AudioControl.line:70-74` | `core.c:694`, `line_command()` `core.c:254-270`, `outputs()` `core.c:2027-2043` |
| `01 00 62` / `63` | host→MCU | Saved antenna (`PB7`) off / on; replies `01 00 62 <0\|1>` | `OpenFytProtocol.cmdAntenna:390`, `AudioControl.line:70-74` | `core.c:695`, `antenna()` `core.c:206` |
| `01 00 42` / `43` | host→MCU | Handbrake reporting off / on (`LINE_HANDBRAKE`), replies `01 00 06 <0\|1>` / `01 00 24 <0\|1>`; interacts with `brake_state()` fail-closed AND | `StockMcu.cmdHandbrakeReport:134-135` | `core.c:692`, `brake_state()` `core.c:208-214`, `core.c:269` |
| `0B 05 <gain:0..3>` | host→MCU | Sets stored common gain `c->set.gain` (`PF0`/`PF1` 2-bit output), replies `0B 06 <gain>`; `gain_now` may differ per source/call/reverse (§3.2). | `OpenFytProtocol.cmdGain:396`, `AudioControl.gain:81-83` | `core.c:1199`, `gain_pins()` `board.c:81-90`, `core.c:2112-2113` |
| `0C 00 <0\|1>` | host→MCU | Option bit 0: ignore physical reverse input (`c->in.reverse && !(c->set.bits[0]&1)`); companion `StockMcu.cmdOptionBit(0,true)` can set it | `StockMcu.cmdOptionBit:142-145` | `core.c:1201-1205`, `core.c:2245` |
| `0C 0B 01` | host→MCU | Start-stop: ACC-off reports `01 00 00 31` then `32` when PC13 dark | `StockMcu.cmdOptionBit` | `core.c:1201-1205`, `core.c:2203-2204` |
| `7E 00 <hi><lo>` | host→MCU | Shutdown delay seconds; last 4 s overlay PA13 mute via `acc_hold_mute` | `StockMcu.cmdShutdownDelay:147-149` | `core.c:1238-1241`, `ignition_line()` `core.c:2306-2319` |
| `7F <hi><lo>` / `01 00 01` | host→MCU | Suspend delay / soft off; soft off ignored in physical reverse, ends user mute, triggers `amp_off` + `T_SHUTDOWN` | `StockMcu.cmdSuspendDelay:150-152` | `core.c:1242-1249`, `core.c:664` |
| `F1 00` / `F1 01 <off><val>` / `F1 04 <24B>` | host→MCU | Read / set-one-byte / atomic-write 24-byte `Policy`. Audio-relevant bytes: `6 mute_lead_ds`, `7 unmute_lag_ds`, `16 flags` (`POLICY_AMP_ALWAYS_ON=0x10`, `POLICY_REV_MUTE=0x20`), `17 amp_on_ds`, `18 amp_off_ds`, `19 temp_mute_ds`, `20 beep_ms_10`. Reject → `F1 FF <sub> <off\|FF>`. | `OpenFytProtocol.cmdPolicyGet:369`, `cmdPolicySet:370-372`, `cmdApply:350-358`, `AudioData.profilePolicy:88-99` | `core.c:799-824`, `core.c:852`, `docs/protocol.md:120-149` |
| `F1 05` | host→MCU | (see above) | | |
| `F1 06 <flags><speed_kmh><illum_pct>` | host→MCU | **Host vehicle-state bridge** (5 s lease). `flags`: bit0 `VEH_NIGHT`, bit1 `VEH_REVERSE`, bit2 `VEH_HANDBRAKE`, bit3 `VEH_DOOR_DRIVER`, bit4 `VEH_MOVING`, bit5 reserved `VEH_ACC`. Echoes `F1 06 <flags><speed><illum>`. Only **manual bench** caller in current Android source (`MainActivity.java:791-794` via `CanBusScreen`); auto bridge removed in `acf9f67`. Expiry at `core.c:1891-1893`. | `OpenFytProtocol.cmdVehicleState:433-435`; caller `MainActivity.java:791-794` | `core.c:831-837`, `core.h:76`, `core.c:1891-1893` |
| `F2` | host→MCU | Read 70-byte live diagnostics snapshot incl. 12 audio bytes (§2.4). Polled by `livePoll` (`MainActivity.java:126`, 2000 ms when `autoPoll`), `liveRefresh` (`:843-846`, 350 ms), `AudioControl` ack (`:100-104`, `130`, 100 ms), `handleAdbRefresh` (`:1172-1187`), `AudioScreen.onAudioRefresh` (`:535-540`). | `OpenFytProtocol.cmdDiag:379` | `core.c:1177`, `send_diag()` `core.c:855-884`, `audio_diag()` `audio.c:132-150` |
| `F4 02` | host→MCU | Feature bitmask; bit 16 = 68-byte `F2` extended audio diag, bit 22 = `F4 09`–`0C` audio options/timeline/counters, bit 11 = `F1 05` explicit user mute, bit 5 = `F1 02` temp fan, bit 20 = `F1 06` vehicle bridge. | `OpenFytProtocol.cmdFeatures:397` | `core.c:930-934`, `docs/protocol.md:256` |
| `F4 09` | host→MCU | Read audio timeline (`F4 09 01 <now:u32><total:u16><count:u8>` + up to 40×`<ms:u32><signal><value>`, 18 signals). RAM only, gated by `FEATURE_AUDIO_LOG`. | `AudioData.cmdTrace:20` | `core.c:974-975`, `audio_trace()` `audio.c:151-163`, `docs/protocol.md:263,268-278` |
| `F4 0A [01]` | host→MCU | Read (or `01` clear+read) 35-byte audio counters: amp starts/stops/blocked, crank mutes, gain changes, amp-on seconds, present/longest mute ms, lowest supply, gain set/now, ms since amp ON, source, call. | `AudioData.cmdStats:21-23` | `core.c:976-980`, `audio_stats()` `audio.c:164-179`, `docs/protocol.md:264` |
| `F4 0B` / `F4 0C <24B>` | host→MCU | Read / write 24-byte `AudioOptions` atomically; ack `F4 0C 00` or `F4 0C 01` (rejected, no change). Gated `FEATURE_AUDIO_LOG` for `F4 09`/`0A` only; `0B`/`0C` unconditional (`docs/protocol.md:256`). | `AudioData.cmdOptions:24`, `cmdSetOptions:25-32` | `core.c:981-995`, `audio_options_valid()` `audio.c:7-13`, `docs/protocol.md:265-266,280-296` |
| `F5 00` | host→MCU | CAN status incl. `status_bits` bit5 `vehReverse` (`can_reverse \|\| VEH_REVERSE`), bit3 `vehValid`, bit4 `vehMoving`, bit6 `vehNight`, bit7 `vehDoor`. Used by `MainActivity.onFrame:1400-1409` for `power.vehicle`/`power.moving`, not for ducking. | `OpenFytProtocol.cmdCanStatus:398` | `core.c:1011-1035`, `core.c:1898` |
| `F5 06 <slot>...<target:1=reverse|3=handbrake>` | host→MCU | MCU-side CAN signal extraction rules; target `CAN_SIG_REVERSE=1` sets `c->can_reverse` (5 s expiry), target `CAN_SIG_HANDBRAKE=3` sets `c->can_handbrake_valid`/`c->can_handbrake`. This is the **only** automated path for CAN reverse into audio in current HEAD. | `OpenFytProtocol.cmdCanRuleSet:425-428`; UI `CanBusScreen` → `MainActivity.java:784-788` | `core.c:1080-1085`, `core.c:1607-1622`, `core.c:1898` |
| `F0` | host→MCU | Health report (boots, uptime, reset cause, storage) used by `AudioControl.health()` for restart invalidation. | `OpenFytProtocol.cmdHealth:368` | `core.c:770-780`, `core.c:1175` |
| `F6 00`–`0C` | host→MCU | Power management; no direct audio fields. `F6 0A` calibration and `F6 08`/`0B` non-stock profile reset are gated by `veh_moving(c)` (`core.c:1008-1010`, `power_mgr_cmd` `core.c:1133-1142`). | `Power.java` (`PowerSession`) | `core.c:1133-1142`, `power_mgr.c` |

### 2.3 MCU → host reports relevant to audio [source-code]

| Report | Exact audio fields | MCU producer | Companion decoder |
|---|---|---|---|
| `01 00 00 <d>` | `02` user mute on, `03` user mute off, `04` host wants silence (`host_silent` set), `05` host silence lifted; `10` call on (held), `11` call ended, `31` ACC on, `32` ACC off | `core.c:547,578,587,645-647,682,2241` | `AudioControl.frame:114-131` handles only `02`/`03` (and `30` beep, `56`/`62`); `StockMcu.State.accept:184-308` |
| `01 00 04 <source>` | Active reported source byte; emitted on change and 2.5 s after reverse ends (`core.c:2263-2266`) | `source()` `core.c:623`, `announce()` `core.c:537`, `core.c:2265` | `StockMcu.State.accept`; `F2.60` is the live field used by `AudioScreen` |
| `01 00 10 <prev>` | Asks host to resume the source that played before a call (`was==0x15 ? 0x0B : (was&0xF0)*2+(was&0x0F)`) | `call_ended()` `core.c:629-634` | `StockMcu.State.accept` |
| `01 A1 02 5A` / `01 A1 50 05` | Idle-source silence 0.1 s after leaving idle (except to `0x07`); idle notice each 1000 ms while idle | `core.c:2069-2073`, `core.c:620`, `core.c:617-618` | `StockMcu.State.accept` |
| `01 00 31 <0\|1>`, `01 00 30 <0\|1>` | Buzzer beep / buzzer switch report | `beeps()` `core.c:277`, `beep_switch()` `core.c:287` | `AudioControl.frame:117-118`, `DashboardScreen.setBeep` |
| `01 00 56 <0\|1>`, `01 00 62 <0\|1>`, `01 00 24 <0\|1>` | AMP / antenna / handbrake line setting echoes | `line_command()` `core.c:254-270`, `announce()` `core.c:538-539` | `AudioControl.frame:124`, `StockMcu.State.accept` |
| `01 00 23 03/02`, `01 00 89 56/60/54`, `01 00 88 00` | Camera (reverse) on/off, host-up ack, host-down | `send_reverse()` `core.c:512`, `power_command()` `core.c:589-598`, `core.c:2205` | `StockMcu.State.accept` |
| `F0` (23 B) | `boots`, `uptime`, `reset_cause`, `storage`; used for stale/restart handling | `core.c:770-780` | `OpenFytProtocol.decodeHealth:477-488`, `AudioControl.health:44-50` |
| `F2` (70 B) | 12 audio bytes at offsets 56..69 (§2.4) | `send_diag()` `core.c:855-884` + `audio_diag()` `audio.c:132-150` | `OpenFytProtocol.decodeDiag:628-633`, `DiagSnapshot:509-626` |
| `F3 01`/`F3 02` | `EVT_AMP=13` (`arg`: 1 on, 0 host off, 2 power off), `EVT_MUTE=14` (`arg`: `mute_reason` or 0), `EVT_CRANK_MUTE=12`, `EVT_OVERTEMP=15` (triggers 3 beeps if `AUDIO_BEEP_WARN`, `core.c:842`) | `core.c:885-903`, `core.c:2068`, `core.c:1965` | `OpenFytProtocol.decodeBlackbox:659-674`, `EVENT_NAMES:32-36`, `AudioData.SIGNALS:162-164` |
| `F4 02` | Feature bitmask + ASCII version | `core.c:930-934` | `OpenFytProtocol.decodeFeatures:685-690` |
| `F4 09` | Audio timeline (`TRACE_*` signals 0..17, 32..33) | `core.c:974-975`, `audio.c:151-163` | `AudioData.trace:154-160`, `AudioData.text:167-184`, `timeline:195-204` |
| `F4 0A 01` | 35-byte audio counters | `core.c:976-980`, `audio.c:164-179` | `AudioData.stats:206-215` |
| `F4 0B` | 24-byte `AudioOptions` | `core.c:981-982` | `AudioData.options:35-41` |
| `F4 0C <0\|1>` | options write ack | `core.c:994` | `MainActivity.handleAudioWrite:994-1004` |
| `F5 00` | `status_bits` incl. `vehReverse` (bit 5), `vehValid` (bit 3), `vehMoving` (bit 4) | `core.c:1011-1035` | `OpenFytProtocol.decodeCanStatus:724-727`, `CanStatus:692-722` |

### 2.4 Exact `F2` audio byte layout [source-code] [configuration]

From `core.c:855-884`, `audio.c:132-150`, `OpenFytProtocol.java:509-626`, `docs/protocol.md:155-204`:

| `F2` offset | Name | Bits / meaning |
|---|---|---|
| 13 | `dig_in` | bit0 `acc`; bit1 `reverse` (physical wire, `c->reverse`); bit2 `handbrake`; bit3 `PA13` mute asserted (`c->out.mute==PIN_HIGH`, stored in `dig_in` because `dig_out` is full) |
| 14 | `dig_out` | bit0 `supply`; bit1 `host_power`; bit2 `panel`; bit3 `acc_out`; bit4 `fan`; bit5 `unmute` (`c->out.unmute==PIN_HIGH` = PB6 unmuted); bit6 `amp` (PB13); bit7 `ant` (PB7) |
| 16 | `soc_temp` | Last `F1 02` temperature |
| 56 | `gain` | Stored common gain `c->set.gain` (0..3, PF0/PF1) |
| 57 | `mute_reason` | Bitmask of active PB6 mute causes: bit0 `muted by user OR waiting for host`; bit1 `temp_mute`; bit2 `crank_mute`; bit3 `rev_mute` (policy `REV_MUTE` + effective reverse) OR `rev_lag` (post-reverse lag); bit4 `amp_warming` (`amp_on_ds`); bit5 `amp_stopping` (`amp_off_until`); bit6 `!audio_up \|\| !alive`; bit7 `unmute_lag \|\| gain_mute \|\| source_mute`. `0` ⇒ `out.unmute=PIN_HIGH` (`core.c:2067`). |
| 58 | `audio_flags` | bit0 `user_muted`; bit1 `muted` (waiting for host); bit2 `pa13_released` (`out.mute==PIN_RELEASED`); bit3 `host_silent`; bit4 `beep_enabled` (`!beep_off`); bit5 `amp_saved` (`set.lines & LINE_AMP`); bit6 `explicit_off`; bit7 `amp_released` |
| 59 | `amp_state` | 0 off, 1 pending, 2 warming, 3 on, 4 stopping, 5 inhibited (`audio.c:39-57`, `core.h:214`) |
| 60 | `source` | Active reported source byte (`0x0E` = none/source idle, `core.h:10`) |
| 61 | `call` | `1` Bluetooth/phone call active, `0` otherwise |
| 62..63 | `amp_remaining` | Big-endian ms remaining on active amplifier transition timer |
| 64..65 | `pa13_remaining` | Big-endian ms remaining on PA13 mute or debug-release timer |
| 66 | `pa13_cause` | `QUIET_*` (`core.h:213`): 0 clear, 1 debug, 2 power/dip, 3 **host**, 4 startup, 5 temp, 6 source, 7 pulse, 8 reverse (unused `QUIET_REVERSE`), 9 dip recovery |
| 67 | `settings_state` | 0 clean, 1 dirty/awaiting board, 2 save failed |
| 68 | `gain_now` | Gain in use (`audio_gain(c)`, `audio.c:20-27`); 255 if `out.gain0==PIN_RELEASED` (`audio.c:94`) |
| 69 | `mute_more` | bit0 `gain change`; bit1 `source change`; bit2 `reverse lag`; bit3 buzzer sounding (`MORE_BUZZER`, not a mute) |

**Note on `mute_reason` bit3** [source-code]: `rev_mute` uses `audio_reverse(c)` = `c->reverse || c->can_reverse || (c->veh_host_flags & VEH_REVERSE)` (`audio.c:17-19`), so CAN-rule reverse and (if sent) `F1 06` reverse both trigger reverse gain and reverse mute; however `F2.dig_in` bit1 reports only **physical** `c->reverse` (`core.c:856`), and `AudioData.canDuck()` checks `d.reverse()` = `dig_in & 2` (`OpenFytProtocol.java:619`), so reverse ducking ignores CAN/host reverse.

**`F4 09` audio timeline signals** (`core.h:196-201`, `audio.c:84-93`, `AudioData.SIGNALS:162-164`, `docs/protocol.md:268-278`): `0` power state, `1` ACC, `2` low supply, `3` crank mute, `4` reverse, `5` ready, `6` source, `7` call, `8` user mute, `9` mute_reason, `10` mute_more, `11` PB6, `12` PA13, `13` PA13 cause, `14` amp state, `15` PB13, `16` gain in use, `17` buzzer, `32` AMP command from host, `33` AMP command refused while power going.

---

## 3. Complete MCU audio input source map and state intersections

### 3.1 Source command map [source-code] [configuration]

Authoritative table: `core.c:653-658` (`src_map`), plus special cases `core.c:617-627,676-684` and `core.c:1149`, documented in `specifications/head-unit.md:159-177`. Gain overrides use the **reported** value in column 2. No media application or physical input is inferred from a number alone (`specifications/head-unit.md:161`).

| Host command (`01 00 xx`, unless noted) | Reported `c->source` (`01 00 04 xx` / `F2[60]`) | Notes |
|---|---|---|
| `10` | `0x00` | Idle / none; triggers `quiet_for(QUIET_SOURCE, T_RADIO_MUTE=1910 ms)` and periodic `01 A1 50 05` idle notices (`core.c:617,621,625,2071-2073`) |
| `11` | `0x02` | |
| `12` | `0x01` | |
| `14` | `0x04` | |
| `15` | `0x05` | Also emits `01 00 FD 82` on change (`core.c:618`) |
| `17` or `1E` | `0x07` | Leaving idle to `0x07` does **not** emit `01 A1 02 5A` (`core.c:620`) |
| `18` | `0x08` | Only while `!c->call` (`core.c:676`) |
| `19` or `1F` | `0x09` | |
| `1A` | `0x15` | |
| `1B` | `0x0E` | Only while `!c->call` (`core.c:676`); `0x0E` = `SOURCE_NONE` (`core.h:10`) |
| `23`, `24`, `25`, `26` | `0x20`, `0x21`, `0x22`, `0x23` | In order |
| `28`, `29`, `2A`, `2B`, `2C` | `0x41`, `0x42`, `0x43`, `0x44`, `0x45` | In order |
| `01 01 11` | `0x00` | Alias of `01 00 10` (`core.c:1149`) |
| `01 00 1C` | call toggle | Start: `c->call=true`, `ev0(0x10)` ×2; end: `call_ended()` sets `source=0x0E`, `ev0(0x11)` and `ev(0x10, previous)` (`core.c:629-634,677-684`) |
| Gaps (`13`, `16`, `1D`, `27`, ...) | — | No source mapping in the controller (`specifications/head-unit.md:175`) |

**Source selection side effects** [source-code]:
- `source()` returns early if physical `c->reverse` is active or `c->source==code && !c->call` (`core.c:616`). Choosing a source ends an active call (`core.c:626`) and emits `ev(4,code)` only on change.
- `source_mute_10ms` (`F4 0C` option offset `17`) sets `c->source_until = now + source_mute_10ms*10 ms`, adding `mute_reason` bit 7 and `mute_more` bit 1 (`core.c:622,2048,2051,2065`).
- Leaving idle (`c->source==0`) for a non-`0x07` source schedules `event(0xA1,2,0x5A)` at `T_RADIO=112 ms` (`core.c:620,2069`); `idle_left()` shortens an active `QUIET_SOURCE` silence to `T_RADIO_NEXT=910 ms` (`core.c:612,621`).
- During a call, source `18`/`1B` are ignored (`core.c:676`); `1C` is ignored in physical reverse (`core.c:678`).
- Source and call are kept over ignition-off, suspend, soft off, and host power cycle (`specifications/head-unit.md:191`); `play_pause()` emits `01 00 00 11` for an active call when panel goes dark and `01 00 00 10` when it returns (`core.c:245-252,2092-2095`).

### 3.2 Gain selection and GPIO vs Android volume [source-code] [hardware-level]

`audio_gain(c)` (`audio.c:20-27`) has strict priority:
1. `audio_reverse(c) && o->reverse_gain` → `reverse_gain - 1` (`F4 0C` offset `15`, `0..4`).
2. `c->call && o->call_gain` → `call_gain - 1` (offset `14`, `0..4`).
3. First matching `source_gain[7][2]` pair (offsets `0..13`: source byte, gain+1; gain byte `0` = free slot) where `source_gain[i][0]==c->source` → `source_gain[i][1]-1`.
4. Otherwise `c->set.gain` (common gain `0..3` via `0B 05`).

`gain_step()` (`core.c:1992-2001`) inserts a PB6 mute of `gain_mute_10ms*10 ms` before and after a gain change when the sound is already up; `outputs()` then drives `out.gain0`/`out.gain1` (`PF0`/`PF1`) as a pair (`core.c:2112-2113`, `board.c:79-90`), released on sleep. **Gain codes G0–G3 have no verified loudness order** (`docs/audio-checklist.md:65`, `AudioScreen.java:81`, `docs/audio-checklist.md:65`).

**Exact distinction between mute control and Android volume control [source-code] [hardware-level]:**
- **GPIO control plane owned by OpenFYT MCU:** `PB6` sound enable (`c->out.unmute`; high = unmuted, low = muted; driven from `mute_reason==0`, `core.c:2067,2110`, `board.c:580`), `PA13` second audio mute (`c->out.mute`; high = silent; driven by `c->silent && !out->sleep`, `core.c:2109-2110`, `board.c:588-590`, debug/SWD pin for first `T_MUTE_PIN=10055 ms`), `PB13` AMP_CON (`core.c:2027-2043`, `board.c:582`), `PF0`/`PF1` 2-bit analog gain (`board.c:81-90`), `PA12` buzzer (`board.c:640-653`). Pin polarity/electrical meaning are emulator-derived, **not board-measured** (`specifications/head-unit.md:5,147-152,229-231`; `docs/audio-checklist.md:47`).
- **Android volume / stream control: NOT PRESENT HERE.** There is no `setStreamVolume`, `adjustStreamVolume`, `AudioManager.STREAM_MUSIC`, audio HAL, or mixer control in `android/src` or `target/n32g031/app`. `ReverseDucking.java:11` explicitly states "Never set or restore a stream volume"; `docs/protocol.md:140` states for `POLICY_REV_MUTE`: "Lowering the volume instead is up to Android"; `docs/user-guide.md:185` says "To check for silence look at both PB6 and PA13, then check Android volume and the selected source. The MCU cannot sense sound from a speaker."
- The sole Android-side audio API is **transient focus ducking** in `ReverseDucking.java:53-65`: `AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK`, `USAGE_ASSISTANCE_SONIFICATION`, `CONTENT_TYPE_SONIFICATION`, granted/denied/abandoned via `AudioManager`. Whether the stock player lowers volume, pauses, or ignores it is `[unverified-hypothesis]` pending on-device testing (`docs/audio-checklist.md:63-64`, `docs/user-guide.md:187`).

### 3.3 Intersection matrix (source × call × reverse × host-silent × mute)

| Condition | Where evaluated | Intersection with sources / mute |
|---|---|---|
| **Call** (`c->call`, `F2[61]`) | `core.c:677-684`, `629-634`; `audio.c:23` | `01 00 1C` toggles; start emits `01 00 00 10` ×2; end sets `source=0x0E` and asks host to restore previous source (`01 00 10 <prev>`). `18`/`1B` ignored during call. `call_gain` overrides source gain unless reverse_gain wins. `AudioData.canDuck` requires `d.call==0` and `ReverseDucking.java:49` requires `AudioManager.MODE_NORMAL`. Call state is **observed** from stock Android, not produced by OpenFYT (`docs/protocol.md:194`). |
| **Reverse** (`c->reverse` physical; `c->can_reverse` CAN rule; `VEH_REVERSE` via `F1 06`) | `core.c:616,678,664,667-670,2245-2266`; `audio.c:17-19,22`; `core.c:2009-2014,2044-2047` | Physical reverse blocks `source()`, `1C`, and soft off (`01 00 01`); `05`/`06` only drop `mute_kept`. User mute is temporarily lifted for parking tones (`ev0(3)`) and restored on exit (`ev0(2)`) unless `POLICY_REV_MUTE`. Effective reverse (`audio_reverse`) drives `reverse_gain`, `rev_mute` (PB6 bit3), `reverse_lag_ds` (post-reverse mute), and camera/PC14. `0C 00 01` ignores physical reverse input. 2.5 s after reverse ends, source (or call-held `01 00 00 10`) is re-reported (`core.c:2263-2266`). |
| **Host silence** (`c->host_silent`, `F2.audio_flags` bit3, `pa13_cause=3`) | `core.c:645-647,1172,2101,2109-2110`; `audio.c:61,140` | Latched by `01 00 A1`/`A2` (PA13 high), cleared by `A0`/`E7 00 <nonzero>`/state request. Blocks PB6 unmute in `outputs()`; independent of `PB6` `mute_reason` and `user_muted`. `AudioData.why()` explains it via `d.audioFlags & 8` (`AudioData.java:229-242`). |
| **User mute** (`c->user_muted`, `F2.audio_flags` bit0) | `core.c:581-588,825-830`, `core.c:2054`, `audio.c:137` | Set via `F1 05 1` (absolute) or `01 00 05` (toggle); cleared via `F1 05 0`, `01 00 06`, `01 AA 56` (with `unmute_lag_ds` → `lag()`), or ignition-off/low-supply/soft-off (`drop_user_mute`, `core.c:575-579`, `2242`). Adds `mute_reason` bit0. |
| **Waiting for host / startup / temporary / crank / amp transitions** | `core.c:189,196-203,2054-2066`; `core_internal.h:20-36` | `c->muted` (bit1 audio_flags, `mute_reason` bit0) until `01 00 00` + `T_SOUND`; `01 AA 71` → `temp_mute` bit1; `crank_held` → bit2; `amp_on_ds` warming → bit4; `amp_off_until` → bit5; `!audio_up \|\| !alive` → bit6; `lagging`/`gain_mute`/`source_mute` → bit7. `PB13` AMP_CON is gated by `audio_up(c) && c->alive && c->ready && !c->amp_off_at` (`core.c:2028-2032`) and is **not** affected by PA13 host silence directly. |
| **Buzzer** (`PA12`, `F2.mute_more` bit3) | `core.c:271-295,641-644,693,842`; `board.c:640-653` | Works while PB6/PA13 are muted; only `01 00 53` / `F1` policy `beep_ms_10` disables/times it; IR output preempts TIM6 (`board.c:640-653`). `AUDIO_KEEP_BEEP`/`AUDIO_BEEP_IS_OFF` are stored in `F4 0B` option `flags` bits 0/3 (`core.h:61`, `core.c:2293,285-287,989-992`). |

---

## 4. Android companion app: audio classes and behavior

### 4.1 `AudioControl.java` (UI-thread command/ack state machine) [source-code]

- Fields: `latest` (`DiagSnapshot`), `boots`, `uptime`, `generation`, `expected`, `pending`, `legacyToggle`, `freshness` (`AudioControl.java:17-25`).
- `extended()` returns `latest != null && latest.extendedAudio` (`:29`), i.e. F2 length ≥68 (`OpenFytProtocol.java:558`). `mute(boolean)` sends absolute `F1 05 <0|1>` **only** when `extended()` (`:59-63`); `toggle()` sends legacy relative `01 00 05` **only** when `latest != null && !extended()` (`:65-68`); no automatic replay of toggles.
- `line(amp,on)` expects echo `01 00 56/62 <on>` (`:70-74`); `beep(on)` expects `01 00 30 <on>` (`:76-79`); `gain(gain)` expects `0B 06 <gain>` (`:81-83`).
- `request()` (`:85-105`): single pending command; `port.sendCommand(..., valid, failed)` binds transfer to connection/generation (`:92-96`); calls `port.later(..., 1600)` timeout → status + `cmdDiag()`. On short transfer: `finish(...)`, `expire()`, no replay (`:94-95`).
- `frame(byte[] p)` (`:114-131`): recognizes `01 00 00 02/03` mute events (legacy toggle ack), `01 00 30 0/1` beep events → `port.beep()`, `F1 FF 05` NACK (`reject`), exact expected echo match, or `01 00 56/62`/`0B 06`/`F1 05` echoes → schedules one `cmdDiag()` 100 ms later (`:128-130`). Note: `01 00 00 04/05` (host silence) and `01 AA 71` are **not** handled here; they surface through `F2`.
- `snapshot(DiagSnapshot d)` (`:52-57`): caches `latest`, refreshes beep switch, sets 15 s freshness expiry → `expire()` clears `latest`, `port.beep(null)`, `port.invalidate()`.
- `health(HealthReport h)` (`:44-50`): detects restart via `boots >= 0 && (boots != h.boots || uptime > h.uptimeSeconds)`, calls `reset()`. Blind spot: `boots` is since power loss (`docs/protocol.md:49`), so a power-cycled reboot repeating `boots=1` with higher uptime is missed if disconnect exceeded old uptime.
- `reset()` (`:31-35`) clears boots and expires stale state; called from `MainActivity.onDestroy:1130` and `onSerialStatus(false):1284`.

### 4.2 `AudioData.java` (options, merge, timeline, explanations — no Android imports) [source-code]

- Constants (`:11-16`): `SLOTS=7`, `SIZE=24`; option offsets `CALL_GAIN=14`, `REVERSE_GAIN=15`, `GAIN_MUTE=16`, `SOURCE_MUTE=17`, `AMP_REST=18`, `AMP_START=19`, `AMP_WARM=20`, `REVERSE_LAG=21`, `FLAGS=22`, `SPARE=23`; `LIMITS = {4,4,50,100,100,150,150,50,7,0}` matching `audio.c:8` except `LIMITS[8]=7` vs MCU `15` for `FLAGS` (Android masks `FLAGS &= 7` at `:39`, so bits 3..4 never written; `AUDIO_BEEP_IS_OFF=8` is preserved by `core.c:989-992`).
- Builders: `cmdTrace` (`F4 09`), `cmdStats(clear)` (`F4 0A` / `F4 0A 01`), `cmdOptions` (`F4 0B`), `cmdSetOptions` (`F4 0C` + 24 B) (`:20-32`).
- `options(byte[])` (`:35-41`) validates exact length `26` (`F4 0B` + 24 B), masks `FLAGS & 7`. `check()` (`:43-50`) enforces pair/source ranges.
- `setSourceGain(v,source,gain)` (`:53-68`): finds existing `(source,gain+1)` pair or first free slot; `gain<0` clears the source's slot; `sourceGains()` (`:70-75`) formats pairs.
- `profileOptions(name)` (`:78-85`): "External amplifier" → `GAIN_MUTE=5`, `AMP_REST=20`; "No amplifier"/"Factory amplifier" → zeros. Starting points **not measured on a vehicle** (`AudioScreen.java:71`).
- `profilePolicy(name,policy)` (`:88-99`): copies 24 policy bytes; sets `p[6]=external?5:0`, `p[7]=0`, `p[17]=external?10:0`, `p[18]=external?5:0`; sets/clears `POLICY_AMP_ALWAYS_ON` for external/no amp, **preserves** it for factory amp.
- `merge(baseline,edited,current)` (`:102-106`): applies only indices where `edited[i] != baseline[i]` on top of `current`. `mergeFlags(...,index)` (`:109-114`): changes only bits in `baseline[index] ^ edited[index]` of the target index (used for policy byte 16) so another client's flag bits are not reverted. `mergeOptions` (`:116-127`): calls `mergeFlags(...,FLAGS)` then, per `(source,gain)` pair, rejects with `null` if both this client and the MCU changed the same pair to different values, or if two active slots in the output carry the same source (prevents mixing bytes from different slots).
- `warnings(policy,v)` (`:129-146`): warns on `max(policy[6],policy[18])>30` (battery drain), `POLICY_REV_MUTE` (silences parking tones/navigation), `reverse_lag` without `REV_MUTE`, `policy[17]` nonzero `<3`, `v[AMP_START]` nonzero `<30`, `v[SOURCE_MUTE]>50`.
- `trace(byte[])` (`:154-160`): parses `F4 09 01 <now:u32><total:u16><count:u8>` + `count*6` bytes; `SIGNALS` (`:162-164`) and `text(Entry)` (`:167-184`) decode all 18 + 2 command signals; `timeline()` (`:195-204`) uses modulo 2³² delta.
- `stats(byte[])` (`:206-215`): decodes 35-byte `F4 0A 01` counters.
- `canDuck(DiagSnapshot d)` (`:220-223`): `d != null && d.extendedAudio && d.acc() && d.reverse() && d.call == 0 && d.unmuted() && !d.secondMute() && (d.audioFlags & 7) == 0 && d.muteReason == 0`. `why(DiagSnapshot)` (`:225-248`) explains every active mute bit and PA13/AMP state. `backup`/`restore` (`:250-276`) JSON round-trip of policy + options.

### 4.3 `AudioScreen.java` [source-code]

- "Why is there no sound?" card shows `AudioData.why(d)` and `d.gates()`/`d.amplifier()`/`gainNow`/`storageStatus` (`:57-59,252-260`).
- "Android media" card contains `ReverseDucking` (`:64-67`).
- "Starting point" profiles (`:69-75`), "Sound options" sliders/toggles for offsets 14..22 and 7 `(source,gain)` slots (`:76-104`), "Apply options" → `onAudioApply(synced, edited())`, "Undo edits"/"Defaults". `sourceGain(g)` (`:218-228`) requires `diag.extendedAudio` and `synced != null`, uses live `diag.source`.
- Backup/restore via clipboard (`:106-110`), timeline/counters (`:112-118`).
- `TEST` (`:26-38`): 11 manual steps — `F1 05 1`, `F1 05 0`, `01 00 A2`, `01 00 A0`, `cmdAmp(false/true)`, `cmdGain(0..3)`, `01 00 52`. `confirmTest()` requires `extendedAudio` and warns about loud gain changes and that AMP OFF can override automatic startup until next host restart (`:287-298`). `step()`/`putBack()` (`:300-317`) restores previous gain, AMP request, PA13 state (`A2`/`A0` based on `audioFlags & 8`), and user mute, then refreshes.
- `disconnected()` (`:243-248`) clears `synced`/`policy`/`diag` and stops ducking; `stopDucking()` (`:250`).

### 4.4 `DashboardScreen.java` [source-code]

- Stateful toggles: `audioToggle` ("User mute request" → `onAudioMuteChanged`, absolute `F1 05`), `legacyMute` button ("Toggle user mute" → `onLegacyMuteToggle`, `01 00 05`) shown only when `!d.extendedAudio` (`:194-206,493-494`); `ampToggle` ("External amplifier request", `:209-219`); `antToggle` (`:225-234`); 4 gain buttons `0..3` (`:250-281`); `keyBeepSwitch` ("Panel buzzer · Independent of speaker mute", `:313-316`).
- `audioBusy(boolean)` (`:371-380`) gates toggles while a command is pending or diagnostics stale; `clearAudio()` (`:387-400`) resets all selections to "unknown" and `muteReasonView` to "Unknown · Refresh diagnostics"; `updateDiag(DiagSnapshot)` (`:493-507,557-567`) sets selections from `d.userMuted()`, `!d.ampRequested()`, `d.gain`, `d.gates()`, `d.amplifier()`, plus raw report lines.

### 4.5 `MainActivity.java` [source-code]

- Builds `FytServiceClient`, `SerialLink.shared`, `PowerSession`, `AudioControl` (`:161-164,513-532`), `AudioScreen` (`:533-600`), `DashboardScreen` (`:414-458`), `PolicyScreen` (`:460-511`).
- `livePoll` (`:111-137`): foreground-only (`!foreground` → return), 250 ms on Power tab or when `power.busy()`, else 1000 ms; when `power.connected && write==null` sends `F4 02` ×2 (1500 ms apart), then at 2000 ms `F0` + `F5 00` and, if `autoPoll`, `F2` + `F4 05`; calls `power.tick`. **No F1 06 auto bridge and no F1 02 thermal feed from `livePoll`** — `F1 02` comes from `ThermalFeedService` 5000 ms (`ThermalFeedService.java:25,53,60`), `F1 06` only from manual `onSendVehicleState` (`:791-794`).
- `keepAliveTask` (`:139-148`): opt-in 2000 ms `01 AA 60`, `savedInstanceState`-only (`benchKeepAlive` at `:258,1063,1113,1132`), cleared by `quietForUpdate()` (`:1041`).
- `readAudio()` (`:848-855`): `F4 0B`, plus `F4 0A`/`F4 09` if feature bit 22 set, plus `F1 00` when `write==null`.
- **Configuration transactions** (`Write` enum `:867`, `audioBaseline`/`nextAudio`/`pendingProfile` `:868-869`, `writeGeneration` `:876`): `beginWrite` (`:898-908`) issues a baseline read (`F1 00` for policy/preset/backup, `F4 0B` for `Write.AUDIO`, `F4 03` for `Write.CLEAR`) with a 2500 ms `timeout` (`:874,889-896`). `handleWrite` (`:910-991`) validates `F1 FF` NACK, saves local policy backup, computes desired from `AudioData.profilePolicy` or `mergeFlags(baseline,desired,current,16)`, sends `F1 04`/`F4 01`, then re-reads `F1 00` and compares to `desired`; if a profile or restore also has `nextAudio`, chains `beginWrite(Write.AUDIO, options)`. `handleAudioWrite` (`:994-1028`) handles `F4 0C` ack `0/1`, `F4 0B` read-back, and `AudioData.mergeOptions(audioBaseline, desired, current)`; aborts on conflicting source-gain slots or failed `AudioData.check`, then sends `F4 0C` and verifies read-back.
- `onFrame` (`:1299-1513`) dispatch order: `F6` → `power.receive`; `F1 00` → `power.legacyLow` + `audio.frame` + `handleWrite`; `audio.frame(payload)` (`:1309`) then `handleWrite` (`:1310`); `F4 09`/`0A`/`0B` → `AudioScreen`; `F1 06` echo → toast + `F5 00` (`:1326-1332`); `F0` health → `audio.health(h)` triggers `powerLink(true)`, aborts `write`, and calls `audioScreen.disconnected()` / `policyScreen.disconnected()` / `stockMcuScreen.disconnected()` (`:1371-1388`); `F2` → `AdbTelemetry`, `audio.snapshot(d)`, `dashboardScreen.updateDiag(d)`, `audioScreen.updateDiag(d)`, etc. (`:1389-1399`); `F4 02` feature mask gates `audioScreen.setAudioLogSupported((mask & (1L<<22)) != 0)` (`:1499-1510`).
- `onSerialStatus(false)` (`:1279-1296`): `audio.reset()`, `audioScreen.disconnected()`, `policyScreen.disconnected()`, `stockMcuScreen.disconnected()`, aborts pending `write`. `onStop()` (`:1074-1084`): stops `livePoll` and `audioScreen.stopDucking()`. `quietForUpdate()` (`:1036-1048`): `updating=true`, `powerLink(false)`, `audioScreen.stopDucking()`, removes all poll callbacks, stops `ThermalFeedService`, `dashboardScreen.stopSwitches()`. `onDestroy()` (`:1128-1145`): `audio.reset()`, `finishWrite(null)`, clears callbacks.

### 4.6 `OpenFytProtocol.java`, `PolicyScreen.java`, `ReverseDucking.java`, `SerialLink.java`, `FytServiceClient.java` [source-code]

- `OpenFytProtocol.java`: framing (`:294-347`), builders (`:350-439`), `validatePolicyValues` mirroring `core.c:settings_valid` (`:218-250`), `orderPolicyWrites` (`:256-279`), `DiagSnapshot` (`:509-633`), decoders for all `F0..F6` replies.
- `PolicyScreen.java`: "Audio & Amp" category (`:155-174`) for `mute_lead_ds` (6), `unmute_lag_ds` (7), `amp_on_ds` (17), `amp_off_ds` (18), `temp_mute_ds` (19), `beep_ms_10` (20), `POLICY_AMP_ALWAYS_ON` (16 bit4), `POLICY_REV_MUTE` (16 bit5); plus `POLICY_CRANK_MUTE` (16 bit1) under Power (`:127`). `loadPolicy` (`:428-448`), `values()` (`:503-527`).
- `ReverseDucking.java` (`:11-81`): foreground-only optional switch "Lower Android media in reverse"; `update(DiagSnapshot)` called from `AudioScreen.updateDiag` (`:252-255`); removes/reschedules 3500 ms `expire` → `stop()`; requires `AudioData.canDuck(d)`, `manager != null`, `manager.getMode() == MODE_NORMAL`; requests `AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK` with `USAGE_ASSISTANCE_SONIFICATION` / `CONTENT_TYPE_SONIFICATION`; listener releases focus on `change < 0`; `stop()` releases, resets `attempted`, unchecks switch, sets status "Off". **Never sets/restores stream volume.**
- `SerialLink.java`: 16-entry writer queue, single writer, 300 ms bulk OUT (`:55-63,322-351`), 150 ms bulk IN reader (`:353-393`), `runOnWorker` clears entire queue on `RejectedExecutionException` (`:111-118`), `close()` leaves `sharedInstance` set (`:40-47,425-435`).
- `FytServiceClient.java`: binds `com.syu.ms`/`app.ToolkitService` (`:34,59-68`), subscribes main codes `{0,1,2,12,34,41,46,51}` and CAN module 7 codes `{1000,1001,1002,1003}` (`:34,216-220,263-268`), but `MainActivity.onMainSignal`/`onCanModuleSignal` (`:1265-1276`) only log/display them — **no audio routing decision is made from FYT Binder data in current HEAD**.

---

## 5. Unnecessary intermediate processing, routing limitations, duplicated controls, efficiency opportunities

All items below are within the **actual control plane** unless explicitly marked as requiring the stock vendor Android image.

1. **Round-trip MCU polling to decide Android focus [source-code]** — `ReverseDucking.update()` depends on `F2` polled at 2000 ms (`MainActivity.java:122-129`) and `AudioData.canDuck()` uses `d.reverse()` = physical `dig_in` bit1 only (`OpenFytProtocol.java:619`, `AudioData.java:220-223`). A short reverse can be missed (`docs/user-guide.md:187`) and CAN/host reverse (`audio_reverse`) never triggers Android ducking. Two conversions are involved: physical wire → MCU GPIO → `F2` → Android UI → `AudioManager.requestAudioFocus`. Eliminating the intermediate `F2` hop requires a source of reverse state on Android itself (stock vendor image; `[unverified-hypothesis]`).
2. **Duplicate `F2` snapshot production and caching [source-code]** — `livePoll` (2000 ms when `autoPoll`), `liveRefresh` (350 ms after any `sendPlain`/audio test step), `AudioControl.frame` (100 ms after ack/echo), `handleAdbRefresh`, and `AudioScreen.onAudioRefresh` all send bare `F2`. Three UI objects keep separate copies of the same snapshot (`AudioControl.latest`, `AudioScreen.diag`, `DashboardScreen.lastDiag`, plus `AdbTelemetry`). A single-flight/coalesced `F2` scheduler would reduce MCU TX queue pressure (`TX_SIZE=1024`, `core.h:10`) and eliminate contradictory freshness windows (15 s in `AudioControl`, 3.5 s in `ReverseDucking`).
3. **Three overlapping mute mechanisms and two user-mute commands [source-code]** — PB6 (`mute_reason`, 8 bits + `mute_more`, 4 bits), PA13 (`silent`/`host_silent`/`quiet_why` 10 causes), and PB13 AMP_CON (`amp_want`/`lines`/`amp_explicit_off`) are independent; `F1 05 0/1` (absolute) coexists with `01 00 05/06` (relative toggle) and `01 AA 56` (host-up that also clears user mute). Legacy toggle is kept for old firmware (`AudioControl.java:65-68`, `docs/audio-checklist.md:31`), so the duplication is an intentional compatibility cost, not removable without a firmware capability gate (`F4 02` bit 11).
4. **Intermediate PB6 muting around gain/source changes [source-code]** — `gain_mute_10ms` (offset 16) and `source_mute_10ms` (offset 17) insert a forced `mute_reason` bit7 gap around `gain_step()` and source changes (`core.c:1992-2001,2048,2065`). This is click-avoidance in the absence of a codec/DSP; it adds latency (up to `2*500 ms` gain mute + `1000 ms` source mute) and couples source switching to the mute state machine. Cannot be removed without bench measurement of pops (`docs/audio-checklist.md:47,65`).
5. **MCU gain multiplexer vs Android stream volume [source-code]** — `audio_gain()` (`audio.c:20-27`) implements a 4-level priority mux (reverse > call > 7 source slots > common) on 2 GPIO pins. Because G0–G3 loudness order is unverified, per-source/call/reverse gain cannot be calibrated or coordinated with Android volume; `AudioScreen.java:81` explicitly warns "Gain codes have no verified loudness order."
6. **Profile application requires two serialized transactions [source-code]** — `AudioData.profilePolicy` touches policy bytes 6,7,16,17,18 and `AudioData.profileOptions` touches options 16,18; `MainActivity.writeBoth` (`:858-865`) chains `Write.REPLACE`/`APPLY` → `Write.AUDIO` with a full `F1 00` read-back, `F1 04`, second `F1 00`, `F4 0B` read-back, `F4 0C`, third `F4 0B` (6+ round trips). Could be reduced with a combined atomic write only if firmware adds a new command (wire change), or by pipelining read-backs safely.
7. **Stale-state handling spread across multiple timers and guards [source-code]** — 15 s F2 expiry (`AudioControl.java:52-57`), 3.5 s ducking expiry (`ReverseDucking.java:29,40`), 5 s `F1 06` lease (`core.c:1891-1893`), 5 s `can_reverse` expiry (`core.c:1898`), 2500 ms config timeout (`MainActivity.java:895`), 1600 ms control timeout (`AudioControl.java:100-104`), 1.4 s `PowerSession` timeout, and `writeGeneration`/`generation` counters. These are not unified; e.g. `ReverseDucking` keeps its toggle checked for up to 3.5 s after `livePoll` stops, then silently unchecks it.
8. **Manual 11-step line test [source-code]** — `AudioScreen.TEST` (`:26-38`) sends one frame per user dialog and calls `putBack()` (`:311-317`) with 5 unacknowledged frames + `onAudioRefresh()`. No atomic sequence or telemetry capture, so operator timing dominates.
9. **Restart detection blind spot [source-code]** — `AudioControl.health()` (`:44-50`) uses `boots` (since power loss) and `uptime > h.uptimeSeconds`; a power-cycled MCU reboot repeating `boots=1` with higher uptime after a long disconnect is missed, leaving stale mute/gain/buzzer UI.
10. **Android-side opportunities — REQUIRES INVESTIGATION OF STOCK VENDOR ANDROID IMAGE (not in repo) `[unverified-hypothesis]`**: native audio focus ducking driven directly by reverse/call state from `com.syu.ms`; volume sync between Android `STREAM_MUSIC` and MCU `gain`/`gain_now`; separating navigation/telephone/notification routing so `POLICY_REV_MUTE` can be replaced by stream-level ducking; verifying microphone routing during calls. None of these can be specified further without the vendor HAL/policy XML and on-device tests.

---

## 6. Proposals `AND-001`..`AND-010`

Every proposal lists **required register / wire fields** and **explicit hardware/firmware dependencies**. These are design proposals only; no production files were modified. Compatibility with stock FYT Android remains mandatory for all MCU-side fields.

### AND-001 — Unify F2 snapshot scheduling and audio UI freshness
- **Objective:** One single-flight `F2` source and one freshness contract for `AudioControl`, `AudioScreen`, `DashboardScreen`, `AdbTelemetry`, and `ReverseDucking`.
- **Current evidence [source-code]:** `MainActivity.java:122-129,843-846,1172-1187`, `AudioControl.java:52-57,100-104,130`, `AudioScreen.java:252-260`, `ReverseDucking.java:29,40`, `SerialLink.java:55-63`.
- **Problem:** Duplicate `F2` frames within 1 s; inconsistent 15 s vs 3.5 s stale rules; avoidable MCU TX queue pressure.
- **Proposed:** Add a per-opcode minimum interval and single-flight scheduler on the UI thread (`F2` ≥300 ms, `F4 02` ≥1500 ms, `F5 00` ≥500 ms), with coalesced wake-up when a request arrives inside the window; share one `lastF2At`/`fresh` object across audio UI consumers; keep safety-critical writes immediate.
- **Required register / wire fields:** `F2` offsets `13` (`dig_in`), `14` (`dig_out`), `56` (`gain`), `57` (`mute_reason`), `58` (`audio_flags`), `59` (`amp_state`), `60` (`source`), `61` (`call`), `66` (`pa13_cause`), `68` (`gain_now`), `69` (`mute_more`); `F4 02` feature bit 16.
- **Hardware/firmware dependencies:** None on firmware wire layout; MCP/board not needed; verify on USB-UART link with `TX_SIZE=1024` (`core.h:10`). Overlap: `IMP-14`/legacy `AND-11`.
- **Compatibility risk:** Low — no wire change. **Complexity:** Low. **Risk:** Low.
- **Verification:** Trigger manual Refresh + ADB refresh + audio test step simultaneously; count `F2` frames on wire via `SerialLink`/USB sniffer and assert single snapshot per 300 ms window.

### AND-002 — Fix `AudioControl.health()` restart detection
- **Objective:** Detect every MCU restart, including power-cycled reboots that repeat `boots=1`.
- **Current evidence [source-code]:** `AudioControl.java:44-50`; `docs/protocol.md:49`; `MainActivity.java:1371-1388`.
- **Problem:** `boots` resets on power loss, so a reboot after a long Android disconnect can satisfy `boots == h.boots && uptime <= h.uptimeSeconds` and leave stale `user_muted`/buzzer/options caches.
- **Proposed:** Track `resetCause` + `storage` + monotonic `F4 05 imageId`/`F3 EVT_BOOT` and detect any `uptime` decrease, `resetCause` change, or `F3 EVT_BOOT` sequence increment; on detection, invalidate `AudioControl`, `AudioScreen`, `PolicyScreen` and abort in-flight `write`.
- **Required register / wire fields:** `F0` `reset_cause` (offset 2), `storage` (3), `boots` (5..6), `uptime` (11..14); `F3 01`/`02` event `EVT_BOOT=1`; `F4 05` `imageId` (2..5).
- **Hardware/firmware dependencies:** Requires `F3` black-box feature and `F4 05` extended status feature bit 13; no hardware changes. Overlap: `IMP-15`/legacy `AND-12`.
- **Compatibility risk:** Low. **Complexity:** Low. **Risk:** Low.
- **Verification:** Power-cycle MCU after 120 s uptime, wait 200 s, assert `audio.health()` returns true and audio UI resets to "unknown".

### AND-003 — Make `ReverseDucking` honor effective reverse and faster state changes (control-plane only)
- **Objective:** Trigger Android transient focus from the same effective reverse signal the MCU uses, and reduce polling latency where possible.
- **Current evidence [source-code]:** `AudioData.java:220-223`; `ReverseDucking.java:37-66`; `OpenFytProtocol.java:619`; `audio.c:17-19`; `core.c:1020-1023`; `docs/user-guide.md:187`.
- **Problem:** `AudioData.canDuck()` uses `d.reverse()` = physical `dig_in` bit1 only, ignoring `c->can_reverse` (CAN rule `F5 06` target 1) and `VEH_REVERSE` (`F1 06` bit1) that drive `audio_reverse()` and `F5 00 status_bits` bit5; 2 s `F2` polling misses short reversals.
- **Proposed:** Compute effective reverse in `DiagSnapshot`/`AudioData.canDuck()` from `F5 00 status_bits` bit5 OR `F2.dig_in` bit1 (require fresh `F5 00`), and request/reschedule ducking immediately on `F5 00`/`F2` changes; keep the `AudioManager.MODE_NORMAL`, `call==0`, PB6/PA13 unmuted, `muteReason==0` safety gates. **Any direct Android-side reverse/call source remains `[unverified-hypothesis]` requiring the stock vendor image.**
- **Required register / wire fields:** `F2` offsets `13` bit1 (`reverse`), `14` bit5 (`unmute`), `13` bit3 (`PA13 mute`), `57` (`mute_reason`), `58` (`audio_flags` bits 0..3), `61` (`call`); `F5 00` `status_bits` bit5 (`vehReverse`), bit3 (`vehValid`); `F4 02` feature bit 18 (`F5`).
- **Hardware/firmware dependencies:** No firmware change; depends on `F5` feature compiled (`FEATURE_CAN`) or a configured `F5 06` reverse rule for CAN-derived reverse; physical reverse wire assumed per head-unit spec. Player response to `AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK` is vendor-dependent (`docs/audio-checklist.md:64`).
- **Compatibility risk:** Medium — must not duck during calls or when PA13/PB6 muted; keep `abandonAudioFocusRequest` on every exit. **Complexity:** Low–Medium. **Risk:** Medium (player-dependent audio behavior).
- **Verification:** Bench inject `F5 06` reverse rule with no physical reverse wire; assert focus request; then assert release on reverse expiry, reported call, user mute, disconnect, and `onStop`.

### AND-004 — Coalesce audio profile / restore transactions
- **Objective:** Reduce `F1`+`F4` read-modify-readback round trips when applying a profile or clipboard backup.
- **Current evidence [source-code]:** `MainActivity.java:550-563,579-592,858-865,910-1028`; `AudioData.java:88-99,102-127,250-268`.
- **Problem:** `writeBoth` performs 6+ serial transactions with a 2500 ms timeout each; `mergeFlags`/`mergeOptions` rely on three separate snapshots (`baseline`, `edited`, `current`), creating race windows where another client can edit between reads.
- **Proposed:** Keep the read-merge-readback safety model but coalesce the final policy verification and initial options baseline read into one `F1 00`+`F4 0B` pair sent back-to-back, shorten the verification window with a per-transaction token, and surface explicit conflict remediation (already done in `AudioData.mergeOptions` returning `null`). Do **not** add a new MCU command unless wire compatibility is reviewed.
- **Required register / wire fields:** `F1 00` (24 policy bytes; audio-relevant offsets `6,7,16,17,18,19,20`), `F1 04` + 24 B, `F1 04 00` / `F1 FF 04 FF`; `F4 0B` (24 options; offsets `14..22`), `F4 0C` + 24 B, `F4 0C 00/01`.
- **Hardware/firmware dependencies:** Requires `FEATURE_POLICY` batch (`F1 04`, bit 10) and `F4 0B`/`0C` (bit 22 for `F4 09`/`0A`, `0B`/`0C` unconditional per `docs/protocol.md:256`); flash save deferral `T_SAVE`/`T_SAVE_GAP` (`core.c:2357-2364`) means "verified in MCU memory" is not flash persistence — UI wording already reflects this (`MainActivity.java:1011`, `docs/audio-checklist.md:20`).
- **Compatibility risk:** Low — Android-only transaction scheduling. **Complexity:** Medium. **Risk:** Low.
- **Verification:** USB disconnect during each of the 6 steps; assert `writeGeneration` invalidation, no replay, and truthful status.

### AND-005 — Guard against conflicting F1 user-mute / host-up semantics
- **Objective:** Make the companion's Absolute/legacy mute handling and expected echo explicit for all firmware capability levels and host-up frames.
- **Current evidence [source-code]:** `AudioControl.java:59-68,85-131`; `core.c:581-598,825-830,666-675`; `docs/protocol.md:84`; `AudioScreen.java:26-38,311-317`.
- **Problem:** `01 AA 56` clears user mute independently of `F1 05`/`01 00 05`; `AudioControl.frame()` does not consume `01 00 00 04/05` or `01 AA 89 56`; `F1 05 1` sets `user_muted` without cancelling `c->muted` (waiting-for-host), so the UI can show "User mute on" while PB6 is also muted for another reason.
- **Proposed:** Extend `AudioControl.frame()` to observe `01 00 89 56/60` and `01 00 00 04/05` for cache refresh (without treating them as command acks), add a `AudioData.why()`-derived single-line "user intent vs observed PB6/PA13" summary, and require `F4 02` bit 11 before choosing `F1 05` over legacy `01 00 05` (currently `extendedAudio` = F2 ≥68, a different capability bit).
- **Required register / wire fields:** `F4 02` feature bit 11 (`F1 05` explicit user mute), bit 16 (`F2` extended audio); `F2` `audio_flags` bit0 (`user_muted`), bit1 (`muted`), bit3 (`host_silent`), `mute_reason` (57), `pa13_cause` (66); `01 00 00 02/03/04/05`, `01 00 89 56/60`; `F1 05 <0|1>` echo and `F1 FF 05` NACK.
- **Hardware/firmware dependencies:** No firmware change; legacy firmware fallback required. **Compatibility risk:** Low — additive observation only. **Complexity:** Low. **Risk:** Low.
- **Verification:** JVM `CompanionTests.audioControl` with injected `01 00 89 56`, `01 00 00 04/05`, and `F1 FF 05`.

### AND-006 — Fix F1 06 host vehicle-state ownership if the bridge is reintroduced
- **Objective:** If `F1 06` host bridge is restored, avoid the stale defects documented in `agent4-android.md` (which references removed `DrivingStateBridge.java`).
- **Current evidence [source-code]:** Current HEAD has only manual `MainActivity.java:791-794` (`OpenFytProtocol.cmdVehicleState:433-435`); `core.c:831-837`, `core.c:1891-1893` (5 s lease), `core.c:211` (`brake_state` fail-closed AND), `core.c:1008-1010` (`veh_moving`), `core.c:1020-1023` (`F5 00 status_bits`); stale `docs/audit/notes/agent4-android.md:250-259,302-311` describes the removed auto bridge.
- **Problem:** Any reintroduced auto bridge must maintain a <5 s lease while foreground/background, must never set `VEH_HANDBRAKE` from unknown sources (fails closed against parking video), must align `moving` with `veh_speed_kmh > 0`, and must correlate `F1 06` echoes with the sending client so manual bench injection is not overwritten.
- **Proposed:** Keep `F1 06` manual-only unless a dedicated background service with partial wake lock, per-source staleness budgets (<5 s), debounce, handbrake truth proof, and echo correlation are implemented; otherwise rely on `F5 06` MCU-side CAN rules (`core.c:1607-1622`) for reverse/handbrake/door/night.
- **Required register / wire fields:** `F1 06 <flags><speed_kmh><illum_pct>` with `VEH_NIGHT=1`, `VEH_REVERSE=2`, `VEH_HANDBRAKE=4`, `VEH_DOOR_DRIVER=8`, `VEH_MOVING=16` (`core.h:76`); `F5 00 status_bits` bits 3..7; `F5 06` `target` 1=reverse, 2=illum, 3=handbrake, 4=door_driver (`core.h:74`); `F2` `dig_in` bit2 handbrake.
- **Hardware/firmware dependencies:** Requires `FEATURE_CAN`/`F5` for CAN rules, `F4 02` bit 20 for `F1 06`; handbrake wire polarity and vehicle CAN mapping are hardware-dependent and unmeasured (`specifications/head-unit.md:141,229-231`).
- **Compatibility risk:** High if auto bridge is re-enabled without handbrake truth (parking video blocked). **Complexity:** High. **Risk:** Medium–High.
- **Verification:** Bench: inject `F1 06` with handbrake bit clear + `LINE_HANDBRAKE` enabled and confirm `01 00 06 0`; confirm lease expiry at 5 s; confirm manual bench injection is not overwritten.

### AND-007 — True link-state gating for audio commands and stale invalidation
- **Objective:** Ensure no audio command can be queued against a detached/stale `SerialLink` connection or survive a restart.
- **Current evidence [source-code]:** `SerialLink.java:322-351` (admission only), `:111-118` (clears whole queue on rejection), `:395-435`; `AudioControl.java:92-96`; `MainActivity.java:1279-1296,1371-1388`; `AudioControl.java:44-50`.
- **Problem:** `send()` returns true on queue admission only; `runOnWorker` clears queued frames on `RejectedExecutionException`, which can drop detach/close tasks; `MainActivity.powerLink(true)` on F0 health gap does not check `serial.isConnected()` (`:1375-1376`, mirroring legacy D-13 at old `:1464-1473`).
- **Proposed:** Separate control/lifecycle tasks from bulk frame writes in `SerialLink`, add per-frame completion callback with matching response timeout, gate `powerLink(true)` on `serial.isConnected() && !updating`, and clear `lastHealth` on `onSerialStatus(false)`.
- **Required register / wire fields:** No wire change; audio ack anchors are `F1 05 <0|1>`, `F1 FF 05`, `01 00 02/03`, `01 00 30 <0|1>`, `01 00 56/62 <0|1>`, `0B 06 <gain>`, `F4 0C 00/01`, `F2` (70 B).
- **Hardware/firmware dependencies:** USB-UART adapter (CDC-ACM/CP210x/CH340/FTDI) and `ThermalFeedService` singleton lifecycle (`SerialLink.java:40-47,425-435`, `ThermalFeedService.java:57-60`). Overlap: `IMP-12`/legacy `AND-06`, `AND-09`, `AND-13`.
- **Compatibility risk:** Low. **Complexity:** Medium. **Risk:** Low.
- **Verification:** Detach/re-attach USB-UART during `F1 05`, `F4 0C`, and `F2` reads; assert no replay on replacement connection and prompt cache invalidation.

### AND-008 — Document and enforce the GPIO-only boundary (no Android volume control)
- **Objective:** Prevent future proposals from assuming a codec/DSP or Android stream-volume control exists in this repo.
- **Current evidence [source-code]:** `ReverseDucking.java:11` ("Never set or restore a stream volume"); `docs/protocol.md:140`; `docs/user-guide.md:185,187`; `docs/audio-checklist.md:63-67`; §1 absence table.
- **Problem:** "Mute", "gain", "reverse ducking" are easily misread as Android audio routing; they are GPIO edges (PB6/PA13/PB13/PF0/PF1/PA12) plus a public `AudioManager` focus request.
- **Proposed:** Add an explicit boundary diagram and field-to-pin table to audio documentation; classify any volume-sync, EQ, microphone, navigation/phone mixing, or native ducking work as **blocked on stock vendor Android image investigation** `[unverified-hypothesis]`; require bench measurement before interpreting G0–G3 or biasing released PB13/PA13/PB7 (`docs/audio-checklist.md:47,65`, `specifications/head-unit.md:229-231`).
- **Required register / wire fields:** `F2` `dig_out` bits 5 (`unmute`), 6 (`amp`), 7 (`ant`), `dig_in` bit3 (`PA13 mute`), `gain` (56), `gain_now` (68), `mute_reason` (57), `audio_flags` (58), `pa13_cause` (66); board pins `PB6`, `PA13`, `PB13`, `PB7`, `PF0`, `PF1`, `PA12` (`board.c:81-90,577-596,640-653`).
- **Hardware/firmware dependencies:** **Hardware measurement gate:** pin polarity, voltage, load and acoustic effect unmeasured; emulator-derived only (`specifications/head-unit.md:5,147-152,229-231`). No firmware code change.
- **Compatibility risk:** None (documentation). **Complexity:** Low. **Risk:** Low.
- **Verification:** Cross-check every audio claim in new docs against §2 field table and `board.c` pin map; no claim of Android stream control without vendor-image evidence.

### AND-009 — Coalesce audio diagnostic explanations with the live F2 state
- **Objective:** Give one authoritative, non-contradictory "why is there no sound" state across Dashboard and Audio screens.
- **Current evidence [source-code]:** `AudioData.why(DiagSnapshot)` (`:225-248`) vs `DiagSnapshot.gates()`/`amplifier()` (`OpenFytProtocol.java:575-606`) vs `AudioControl.frame()` (`AudioControl.java:114-131`); `AudioScreen.java:256-258`; `DashboardScreen.java:504-506,562-567`.
- **Problem:** Two different prose explanations of the same `F2`; `AudioData.why()` bit `m & 128` only reports "unmute delay" if `(d.muteMore & 3)==0`, hiding gain/source mute details; `gates()` labels PA13 "unknown" when `pa13_released` bit is clear and `secondMute()` false, even though `audio_flags & 4` clarifies released state.
- **Proposed:** Derive both UI strings from one `AudioStateSummary` builder in `AudioData` consuming `F2` + optional `F5 00` + `F4 0B` options so command intent, PB6 cause, PA13 cause and AMP phase are consistently labeled; keep `CompanionTests.audioData` assertions as regression baseline.
- **Required register / wire fields:** `F2` offsets `13,14,56..69` (all audio bytes), `F4 0B` offsets `14..22` (option context), `F5 00 status_bits` bit5 for effective reverse.
- **Hardware/firmware dependencies:** None; pure Android-side logic; no new wire fields. **Compatibility risk:** Low. **Complexity:** Low. **Risk:** Low.
- **Verification:** Extend `CompanionTests.audioData()` with all 8 `mute_reason` bits × 4 `mute_more` bits and compare `why()` vs `gates()`.

### AND-010 — Investigate stock vendor Android audio routing (blocked, not implementable here)
- **Objective:** Establish whether native Android focus ducking, volume sync, navigation/telephone/notification mixing, Bluetooth/USB audio routing, and microphone routing can be improved safely on the UIS7870/UIS7862 vendor image.
- **Current evidence [source-code]:** §1 absence table; `ReverseDucking.java:11,53-65`; `docs/audio-checklist.md:63-67`; `docs/single-unit-runbook.md:24` (OEM Bluetooth version string); `docs/protocol.md:194` (call reported as `F2[61]`).
- **Problem:** Current reverse ducking is a best-effort foreground `AudioManager` focus request whose effect depends entirely on stock vendor policy; the `POLICY_REV_MUTE` GPIO mute silences navigation/parking tones indiscriminately (`docs/protocol.md:140`, `AudioData.java:134-135`).
- **Proposed:** **Do not implement in this repo.** First obtain the stock vendor Android image/firmware for L7870 and L6315 and identify the audio HAL, `audio_policy_configuration.xml`, AudioFlinger strategy/volume curves, `com.syu.ms` reverse/call signals, and media-player focus behavior; then design native-focus or stream-volume improvements with rollback.
- **Required register / wire fields:** Not determinable from this repo; candidate anchors are `F2[57]` `mute_reason`, `F2[58]` `audio_flags`, `F2[61]` `call`, `F5 00 status_bits` bit5 `vehReverse`, `F1` policy byte `16` bit5 `POLICY_REV_MUTE`, and `F4 0B` options `14,15,17,21`.
- **Hardware/firmware dependencies:** **BLOCKING:** stock vendor Android image (not in repo), physical head-unit (L7870 / L6315) with factory wiring, and on-device focus/volume measurements. `[unverified-hypothesis]` throughout.
- **Compatibility risk:** Unknown/high until vendor image is audited. **Complexity:** High. **Risk:** High.
- **Verification:** On-device matrix: music + spoken navigation + calls + parking tones + player that pauses + focus denial + manual volume change + disconnect + foreground loss (`docs/audio-checklist.md:64`).

---

## 7. Overlaps and unknowns

### 7.1 Overlaps with existing audit artifacts

| This note | Existing artifact | Relationship / correction |
|---|---|---|
| AND-001 | `IMP-14`, legacy `AND-11` | Same duplicate-`F2`/coalescing theme; current evidence updated to HEAD line numbers and includes `ReverseDucking` 3.5 s timer. |
| AND-002 | `IMP-15`, legacy `AND-12` | Same `AudioControl.health()` blind spot; verified current `AudioControl.java:44-50`. |
| AND-007 | `IMP-12`, legacy `AND-06`/`09`/`13` | Same `SerialLink` admission/queue/`powerLink` issues; audio-command-specific ack anchors added. |
| AND-006 | `IMP-13`, legacy `AND-01`/`03`/`04`/`05`, `F-05`, `F-26` | **Correction:** `DrivingStateBridge.java` and auto `F1 06` do **not** exist in HEAD (removed in `acf9f67`). Current HEAD has manual `F1 06` only (`MainActivity.java:791-794`); `ThermalFeedService` still has no wakelock and `F1 02` is still 5 s. Prior `D-01..D-05`, `F-05`, `F-26`, `IMP-11`, `IMP-13` must be re-scoped against current source before implementation. |
| AND-008 | `docs/audio-checklist.md:63-67`, `docs/user-guide.md:185-187` | Consistent; adds absence evidence across bundled APK and build artifacts. |
| AND-010 | `docs/audio-checklist.md:64,67` | Elevates the open checklist items to an explicitly blocked, vendor-image-gated proposal. |
| (F-28, F-39, F-45) | `docs/audit/2026-12-28/04-findings-register.md` | Audio-state-machine findings already covered by Agent 2 / IMP-03 / IMP-16; not duplicated here except where they affect Android mute UI. |
| AND-008 / AND-010 | Agent 1 DSP `DSP-001` (codec/DSP discovery) | Complementary, not duplicated: DSP-001 owns the codec/DSP/bus discovery and hardware interface investigation; AND-008 documents the GPIO-only control-plane boundary already proven here, AND-010 scopes vendor Android image investigation. No Android `AudioManager` stream-volume or HAL proposal is made here. |
| AND-003 | Agent 1 DSP `DSP-004` (Android transient ducking on gain/source transitions) | Distinct triggers: AND-003 covers **reverse** focus (`F2.dig_in` bit1 / `F5 00 status_bits` bit5 → existing `ReverseDucking.java`), whereas DSP-004 addresses focus around **gain/source changes** (`F4 0B` offsets `16`/`17`). Keep separate; both require vendor-image verification of player focus behavior. |

### 7.2 Unknowns and explicit non-claims

- **No physical measurement** was performed. PB6/PA13/PB13/PF0/PF1/PA12 polarity, voltage, load, acoustic effect, released-pin bias, sleep current and wake transients are `[hardware-level]` inferences from `specifications/head-unit.md:5,147-152,229-231` and `docs/audio-checklist.md:47`; see `docs/audio-board-validation.md`.
- **Gain codes G0–G3** have no verified loudness order (`docs/audio-checklist.md:65`, `AudioScreen.java:81`).
- **Stock Android audio path is unknown** — HAL, AudioFlinger, `audio_policy_configuration.xml`, Bluetooth/USB audio stack, navigation/call/notification mixing and microphone routing are absent from this repo; no stock Android signal path is asserted.
- **Focus ducking behavior is unverified** — whether the stock player lowers volume, pauses or ignores `AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK` (`docs/audio-checklist.md:63-64`, `docs/user-guide.md:187`).
- **Bundled APK is stale** relative to HEAD (`DrivingStateBridge` present in DEX, absent in `android/src`); `android/build.sh:111` rebuilds/signs the APK as part of verification.
- **`F1 06` auto bridge** no longer exists in HEAD; CAN reverse is available only via configured `F5 06` rules (`core.c:1607-1622`), and host reverse/night/handbrake/door via `F1 06` require manual or newly implemented injection.
- **Codec/DSP ownership** unknown; EQ/balance/fader/crossover/subwoofer/timing/limiting/microphone processing are explicitly out of scope of the existing GPIO + 2-bit gain interface (`docs/audio-checklist.md:67`).

---

## 8. Method / reproduction (read-only)

- `git status --short`, `git log --oneline --all -- android/src/org/openfyt/companion/DrivingStateBridge.java` (commit `acf9f67` removed it).
- Repo-wide `grep` for `AudioFlinger|audio_policy|AudioPolicyService|AudioManager|AudioFocusRequest|requestAudioFocus|setStreamVolume|AUDIOFOCUS|audio\.hal|libaudiohal|bluetooth|Bluetooth|MediaPlayer|AudioRecord|AudioTrack|Microphone|mic_routing` → 12 matches, listed in §1.1.
- `find . -path ./.git -prune -o \( -iname '*audio*policy*' -o -iname '*hal*' -o -iname '*.xml' -o -iname '*.apk' -o -iname '*.dex' -o -iname '*.so' \) -print` → no HAL/policy/`.so` outside normal Android resource XML and APK copies.
- `unzip -l android/OpenFYT-Companion.apk` → 22 entries, single `classes.dex`, no `lib/*.so`; `unzip -p ... classes.dex | strings -a` → only `android.media.AudioManager` / `AudioFocusRequest` audio framework types.
- REA `inspect_android_package` attempted read-only; returned `capability_unavailable` because `REA_JADX_MCP_JAR` is not configured. DEX string inspection via `unzip`/`strings` was used instead; no JADX installation or modification performed.
