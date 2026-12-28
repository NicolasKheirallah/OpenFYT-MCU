# Agent 4 — Android & MCU Integration Audit (investigation note)

Scope: current working tree (uncommitted changes included), `android/src/org/openfyt/companion/*.java`,
`android/AndroidManifest.xml`, `android/build.sh`, `docs/protocol.md`, MCU contract checks in
`target/n32g031/app/core.c` (plus `core.h` / `power_mgr.c` / `power_mgr.h` only to verify F6 wire layout).
Read-only: no production files changed. `docs/audit/engineering-audit-2026-12-27.md` was treated as stale.

---

## 1. Android boot / shutdown / ACC / ignition notification flow and lifecycle

### 1.1 Boot and process lifecycle
- `android/AndroidManifest.xml:39-43`: `.BootReceiver` is `exported="false"` and registers only
  `android.intent.action.BOOT_COMPLETED` (`RECEIVE_BOOT_COMPLETED` at `:11`).
- `BootReceiver.java:9-22`: `enabled(ctx)` reads SharedPreferences `"boot"` key `tempFeed`; on boot it only
  calls `ThermalFeedService.start(ctx)` when that flag is true. There is **no** boot-time activity launch,
  USB-UART initialization, FYT service binding, F1 06 vehicle-state feed, or F6 discovery.
- `MainActivity.java:158-271` (`onCreate`): sets `alive`, `activeInstance`; constructs `FytServiceClient`,
  `SerialLink.shared(this)` (process singleton, registers USB receivers in constructor at
  `SerialLink.java:42-47,120-129,144-159`), `PowerSession(serial::send, elapsedRealtime)`; registers
  `SerialLink.Listener`; restores preferences `tab`, `autoPoll`, `gpsFallback`, `autoBridge`, `movingThresh`
  (`:254-263`) and `savedInstanceState` `powerBase`/`powerDraft`/`powerPage`/`powerExport`/`powerBusy`
  (`:195-207`), `keepAlive` (`:258`, **not persisted across process death**); restarts `ThermalFeedService`
  if `tempFeed` (`:267`); binds FYT service (`fyt.open()`, `:269`) and starts USB discovery
  (`serial.connectFirstUsb()`, `:270`).
- `MainActivity.java:282-289` (`onNewIntent`, `launchMode="singleTop"` at Manifest `:28`): retries
  `connectFirstUsb()` if disconnected.
- `MainActivity.java:1167-1177` (`onResume`): `foreground=true`, `syncGpsListener()`, restarts `livePoll`,
  refreshes thermal-feed switch.
- `MainActivity.java:1123-1135` (`onStop`): `foreground=false`, `powerScreen.chart.gap()`,
  `power.vehicleAt=0`, removes `livePoll`, `power.fail("Activity stopped")` if busy else `power.stop(...)`,
  stops ducking, `stopGpsListener()`, persists `tab`/`autoPoll`.
- `MainActivity.java:1179-1198` (`onDestroy`): `alive=false`, `audio.reset()`, clears `autoPoll`/
  `benchKeepAlive` and all callbacks, `finishWrite(null)`, `stopGpsListener()`, `updaterScreen.close()`,
  `serial.setListener(null)`, `serial.close()` only if `!ThermalFeedService.isRunning()`, `fyt.close()`.
- `ThermalFeedService.java:34-50,67-111`: foreground service (`specialUse`, Manifest `:52-59`), started
  via `startForegroundService` (`API>=26`), `PollLoop` at 5000 ms (`:25,53`), `START_STICKY` (`:100`),
  `ACTION_STOP` notification button (`:22,75-79`), `onDestroy` stops loop and closes `SerialLink` only if
  `!MainActivity.alive` (`:109`).

### 1.2 ACC / ignition / driving-state path (Android side)
There is **no direct Android-to-MCU ACC/ignition notification**. Android learns vehicle state from two sources:
1. **FYT `com.syu.ms` Binder** (`FytServiceClient.java:59-68,129-150,171-222,225-273`): binds
   `app.ToolkitService`, subscribes main-module codes `{0,1,2,12,34,41,46,51}` (`:34`, code 34 = MCU
   version string `:202-204`), and CAN module index 7 codes `{1000,1001,1002,1003}` (`:263`).
   All CAN int arrays arrive on UI thread via `MainActivity.onCanModuleSignal`
   (`MainActivity.java:1358-1364`) → `DrivingStateBridge.onFytCanModule`
   (`DrivingStateBridge.java:89-103`): 1001 speed km/h, 1000 bit0 driver door, 1002 reverse,
   1003 night/illumination. Main signals go to `AdbTelemetry` + `DashboardScreen`
   (`MainActivity.java:1317-1322`).
2. **Opt-in Android GPS** (`MainActivity.java:1324-1347`, `REQ_LOCATION`:816-823,1089-1101):
   `LocationManager.GPS_PROVIDER`, `minTime=1000 ms`, no minimum distance; feeds
   `DrivingStateBridge.onGpsSpeedMps` (`:106-111`) only when FYT speed is stale and GPS fallback enabled.

`DrivingStateBridge.tick(now)` (`DrivingStateBridge.java:129-167`) is called from `MainActivity.livePoll`
(`:137-138`) only when `power.connected && write == null`. It emits `F1 06 <flags><speed_kmh><illum_pct>`
on any value change or at `SEND_INTERVAL_MS=2000` (`:19,158-166`). Bit assignments:
`1` night, `2` reverse, `4` handbrake, `8` driver door, `16` moving (`speed >= movingThresholdKmh`,
default 3 km/h, `:12-16,23,142,152`). `SOURCE_STALE_MS=5000` (`:18`) gates all sources.

MCU side (`target/n32g031/app/core.c`):
- `core.c:791-797`: `F1 06` stores `veh_host_flags`, `veh_speed_kmh`, `veh_illum_pct`, sets
  `veh_host_valid=true`; rising `VEH_DOOR_DRIVER` calls `power_on_door(c)` (RAP acceleration); echoes
  `[F1,6,flags,speed,illum]` (5 payload bytes).
- `core.c:1855-1858`: host vehicle state expires after 5000 ms of silence (also on ignition off).
- `core.c:967-969,975-978`: `veh_moving()` = `VEH_MOVING || veh_speed_kmh`; reflected in `F5 00`
  statusFlags bit 4 (`vehMoving`) and bit 3 (`vehValid`); gates `EB 00 01` bootloader (`core.c:1201`),
  `F5 02` CAN injection (`core.c:1004`), and `F6 0A` calibration (`power_mgr.c:623`).
- `core.c:182-189`: `brake_state()` fails closed: physical handbrake wire AND (if `veh_host_valid`)
  `VEH_HANDBRAKE` AND (if `can_handbrake_valid`) CAN handbrake must all indicate parked for video.
- `core.c:791-797` / `power_mgr.c:640`: `F6 04` also reports `door = can_door_driver || veh_host_flags & VEH_DOOR_DRIVER`.
- `core.c:2194-2196`: `EVT_ACC_ON` / `EVT_ACC_OFF` are logged to the F3 black-box only; `announce()`
  (`core.c:472-512`, triggered by stock `01 00 00` at `:621`) emits `01 00 31`/`32` ACC state plus a
  large stock state dump. Companion never sends `01 00 00` on USB connect and never handles `31`/`32`.

### 1.3 Shutdown / suspend / restart notifications
- Android has no `ACTION_SHUTDOWN`, `ACTION_USER_PRESENT`, screen-on/off or ACC broadcast receivers;
  no `01 00 5D`/`70` (ask reboot), `7F 00` (soft suspend), or `01 AA 60` host heartbeat is sent on
  Android shutdown. `StockMcuScreen.java:414,425` exposes manual `7E` shutdown delay and one-shot `7F`
  suspend delay (`StockMcu.java:142-150`; MCU `core.c:1169-1180`).
- `quietForUpdate()` (`MainActivity.java:1073-1085`) stops `livePoll`, `keepAliveTask`, `liveRefresh`,
  `ThermalFeedService` and calls `powerLink(false)` so F6/F1 06 traffic ceases during Route B flashing.
- Unexpected MCU restart detection: `AudioControl.health()` (`AudioControl.java:44-50`) compares
  `F0` `boots` and monotonic `uptime`; `MainActivity.onFrame:1464-1476` additionally triggers
  `powerLink(true)` on a >6500 ms health gap with `power.failures[4] >= 3`, or on restart detected by
  `AudioControl` (then invalidates audio/policy and aborts any legacy write).

---

## 2. Complete MCU↔Android power/state message catalog

Framing: `88 55 LEN_HI LEN_LO PAYLOAD... XOR` (XOR over `LEN_HI`, `LEN_LO`, all payload);
`1 <= LEN <= 300` (`docs/protocol.md:9-20`; `OpenFytProtocol.frame/parseFrames:294-308,319-347`;
MCU `core.c:93-105,1213-1242`, `FRAME_MAX=300` in `core.h:10`). Companion never sends `0xEB` or `F6 FF`.

### 2.1 Android → MCU (requests)

| Cmd | Direction / purpose | Frequency / trigger | Payload fields | Android builder (file:line) | MCU entry (file:line) |
|---|---|---|---|---|---|
| `F6 00` | caps & proto version | `PowerSession.tick` every 1800 ms until `caps` (`PowerSession.java:162-165`) | none | `Power.Read.CAPS` (`Power.java:138-153`) | `core.c:1208` → `power_mgr.c:570-576,726` |
| `F6 01` | read 36-byte policy | Power tab / dashboard, every 6000 ms (`PowerSession.java:170-171`) | none | `Power.Read.POLICY` | `power_mgr.c:577-581,727` |
| `F6 02 <off><val>` | update one policy byte | confirm dialog only | offset `0..35` excl. `26..30` | `Power.update:155-158` | `power_mgr.c:582-596,728` |
| `F6 03 <36B>` | write full policy | confirm dialog only | full `PowerPolicy` | `Power.write:159-162` | `power_mgr.c:597-611,729` |
| `F6 04` | live power status | every 1000 ms on Power tab, 2000 ms on dashboard (`:168-170`) | none | `Power.Read.LIVE` | `power_mgr.c:637-649,730` |
| `F6 05` | supply diagnostics | sections 3/4/7 every 2000 ms (`:174-175`) | none | `Power.Read.SUPPLY` | `power_mgr.c:650-662,731` |
| `F6 06` | statistics | sections 4/5 every 3000 ms (`:176-177`) | none | `Power.Read.STATS` | `power_mgr.c:663-672,732` |
| `F6 07` | wake/shutdown history | section 6 every 5000 ms, `caps.has(128)` (`:178-179`) | none | `Power.Read.HISTORY` | `power_mgr.c:673-693,733` |
| `F6 08 <profile>` | select profile | confirm dialog | `0..4` | `Power.select:163-166` | `power_mgr.c:613-619,734` |
| `F6 09` | read calibration | section 7 every 2000 ms (`:180-181`) | none | `Power.Read.CAL` | `power_mgr.c:694-702,735` |
| `F6 0A 00/01/02` | arm/commit/clear calibration | two-step maintenance | `00` arm; `01 <scale:u16BE><off:i16BE>` commit; `02` clear | `Power.arm/commit/clear:167-177`; `PowerScreen.java:519-531` | `power_mgr.c:620-636,736` |
| `F6 0B` | reset policy to stock | confirm dialog | none | `Power.reset:178-180` | `power_mgr.c:613-619,737` |
| `F6 0C` | active timers | sections 0/2 every 1000 ms (`:172-173`) | none | `Power.Read.TIMERS` | `power_mgr.c:703-717,738` |
| `F0` | health / uptime / boots / trial | livePoll 2000 ms (`MainActivity.java:126-134`); manual refresh/ADB | none | `OpenFytProtocol.cmdHealth:368` | `core.c:1202` → `send_health:731-741` |
| `F1 00` | read 24-byte policy | `beginWrite`/`readAudio`/`pollTelemetry`/ADB | none | `cmdPolicyGet:369` | `core.c:1203` → `policy_command:760-764` |
| `F1 01 <off><val>` | set one policy byte | defined, **not used by Companion** | offset, value | `cmdPolicySet:370-372` | `core.c:765-784` |
| `F1 02 <temp_c>` | SoC temperature → closed-loop fan | `ThermalFeedService` 5000 ms | `0..150 °C` | `cmdSocTemp:373-375` (`ThermalFeedService.java:60`) | `core.c:798-807` → `update_thermal_fan:742-759` |
| `F1 03 <r><g><b><night%>` | custom RGB | UI action | 4 bytes | `cmdRgb:376-378` | `core.c:808-812` |
| `F1 04 <24B>` | write whole policy | after `F1 00` read-back in `handleWrite` | 24 policy bytes | `cmdApply:350-358` | `core.c:765-784` |
| `F1 05 <0\|1>` | explicit user mute | `AudioControl.mute:59-63` | 0/1 | `cmdUserMute:384-386` | `core.c:785-790` |
| `F1 06 <flags><speed><illum>` | host vehicle state lease (5 s) | `DrivingStateBridge` ≤2000 ms / on change; manual bench | 3 bytes (bit0 night, 1 reverse, 2 handbrake, 3 door, 4 moving) | `cmdVehicleState:433-435` (`DrivingStateBridge.java:166`; `MainActivity.java:805`) | `core.c:791-797`, expire `:1856-1858` |
| `F1 FF` NACK | error reply from MCU | on invalid policy write | `<sub><offset\|FF>` | decoded in `MainActivity.handleWrite:950-959`, `AudioControl.frame:119-120` | `core.c:775,812` |
| `F2` | live 70-byte diag snapshot | livePoll 2000 ms (autoPoll), `liveRefresh` 350 ms, audio ack 100 ms, manual | none | `cmdDiag:379` | `core.c:1204` → `send_diag:814-840` |
| `F3 02` | black-box (wide) | manual / ADB refresh | none | `cmdBlackbox:380` | `core.c:1205` → `send_blackbox:841-858` |
| `F4 01` | reset legacy policy | `Write.RESET` | none | `cmdPolicyReset:381` | `core.c:877-884` |
| `F4 02` | capabilities & version | 2×1500 ms on `powerLink`, manual refresh, ADB | none | `cmdFeatures:397` | `core.c:885-888` |
| `F4 03` | clear CAN counters | `Write.CLEAR` | none | `cmdCanClear:382` | `core.c:889-901` |
| `F4 04 <4B imageId>` | two-step bench confirm | manual, then auto-commit on `F4 04 02` | 4-byte image ID | `cmdBenchConfirm:402-406` | `core.c:902-910`, commit `core_confirmed:870` |
| `F4 05` | status / flash wear / fan mode | livePoll 2000 ms (autoPoll), `liveRefresh` | none | `cmdStatus:367` | `core.c:911-922` |
| `F4 06` / `F4 07` | read/write 8 steering macros | manual / after `F4 07` ack | `F4 07 <slot><key><trig><act><arg>` | `cmdMacrosGet:436`, `cmdMacroSet:437-439` | `core.c:926-932` |
| `F4 08` | raw stored settings | manual | none | `cmdRawSettings:407` | `core.c:923-925` |
| `F4 09`/`0A`/`0B`/`0C` | audio trace / counters / options / write options | `AudioData.java` (user actions) | 24-byte audio options for `0C` | `AudioData.cmdStats/cmdTrace/cmdOptions/cmdSetOptions` (called `MainActivity.java:886-890,1039,1063`) | `core.c:933-954` |
| `F5 00` | CAN status snapshot | livePoll 2000 ms + ack-driven refreshes + manual | none | `cmdCanStatus:398` | `core.c:999-1001` → `send_can_status:970-996` |
| `F5 01 <mask>` | CAN tap enable | manual / ADB | bit0 RX, bit1 TX | `cmdCanTap:408` | `core.c:1002` |
| `F5 02 <dir><bytes>` | bench CAN inject | manual | blocked while moving | `cmdCanInject:409-414` | `core.c:1003-1007` |
| `F5 03 <0\|1\|2>` | read header/rules/filters | manual / ack-driven | none | `cmdCanConfigGet/RulesGet/FiltersGet:399-401` | `core.c:1008-1012` |
| `F5 04 <8B>` | write CAN config header | manual | profile, uartMode, autoAckMs, flags, silentS, stuckKeyDs, 2 reserved | `cmdCanConfigSet:415-418` | `core.c:1013-1018` |
| `F5 05 <slot><type><act><iv_ds><0>` | traffic-shaping filter | manual | 4 bytes | `cmdCanFilterSet:422-424` | `core.c:1019-1026` |
| `F5 06 <9B>` | MCU CAN signal/SWC rule | manual | slot, profile, type, offset, mask, match, target, arg, flags | `cmdCanRuleSet:425-428` | `core.c:1027-1031` |
| `F5 07` / `F5 08 <0\|1>` / `F5 09` | CAN reset / auto-baud / loopback | manual | `F5 08` start queries status 1800 ms later (`MainActivity.java:778-782`) | `cmdCanReset:419`, `cmdCanAutoBaud:420`, `cmdCanLoopback:421` | `core.c:1032-1049` |
| `01 AA 60` | bench host heartbeat / unmute | opt-in 2000 ms (`MainActivity.java:146-155`) | `AA 60` | `cmdKeepAlive:383` | `core.c:1091-1093` → `power_command:547-556`, `heard_in:957-965` (`HEARD_UP`) |
| `01 00 <code>` | stock state / mute / amp / antenna / beep | UI (`AudioControl.java:65-83`, `DashboardScreen` listeners) | `05` toggle, `06` unmute, `53/54` beep, `56/57` amp, `62/63` antenna | `cmdMuteToggle:387`, `cmdUnmute:388`, `cmdAmp:389`, `cmdAntenna:390`, `cmdKeyBeep:391` | `core.c:1091-1094` → `state_command:596-671` |
| `0B 03 <pct>` / `0B 05 <gain>` | backlight / gain | UI | 1 byte | `cmdBrightness:393-395`, `cmdGain:396` | `core.c:1108-1112` |
| `7C <0\|1>` | manual fan | UI | 1 byte | `cmdFan:392` | `core.c:1168` |
| `7E 00 <hi><lo>` / `7F <hi><lo>` | shutdown delay / one-shot suspend | Stock MCU screen | 2-byte seconds / minutes | `StockMcu.cmdShutdownDelay:142-145`, `cmdSuspendDelay:147-150` | `core.c:1169-1180` |
| `0D`, `0A`, `0C`, `06`, `32`, `35`, `C1..C6`, `E6`, `61`, `67`, `B5` | stock clock/options/window/learning/IR/CAN legacy | Stock MCU screen | see `StockMcu.java:30-150` | `StockMcu.java` | `core.c:1103-1123,1126-1129,1130-1142,1181-1191` |

### 2.2 MCU → Android (responses / unsolicited)

| Resp | Payload fields | Android decoder (file:line) | MCU producer (file:line) |
|---|---|---|---|
| `F6 00` (11B) | `<ver=1><polver=1><size=36><capmask:u32BE><max_profile=4><hist_max=8>` | `Power.parse/case0` (`Power.java:290-315`) | `power_mgr.c:570-576` |
| `F6 01` (38B) | `01` + 36 policy bytes (LE 16-bit at 4,8,22,24,26,28) | `Power.java:316-320,38-48` | `power_mgr.c:577-581` |
| `F6 02/03/08/0B` (3B) | `<sub><value\|0>` or NACK `FF <sub><err>` | `Power.java:321-329`, `Failure:187-193` | `power_mgr.c:556-558,594-595,610,618` |
| `F6 04` (18B) | `<ver=1><logical><prev><raw_power><profile><live_flags><last_wake><last_shut><acc><door><adc_raw><adc_filt><mv:u16BE><trend:i8><cal_valid>` | `Power.java:334-352,214-220` | `power_mgr.c:637-649` |
| `F6 05` (23B) | `<ver=1><adc_raw><filt><min><max><crank><mv_now><mv_min><mv_max><mv_crank><trend><cal><adc_fault><fault_cnt:u16><low_events:u16>` | `Power.java:353-373,221-227` | `power_mgr.c:650-662` |
| `F6 06` (69B) | `<ver=1>` + 9×u16 counters + `park_total_s:u32` + `state_sec[11]:u32` | `Power.java:374-387,228-235` | `power_mgr.c:663-672` |
| `F6 07` (4+8n) | `<ver=1><count>` + `count`×`<up_s:u32BE><kind:1\|2><reason><state><adc>` | `Power.java:388-403,236-246` | `power_mgr.c:673-693` |
| `F6 09` (15B) | `<ver=1><cal_valid><scale:u16BE><off:i16BE><low_shut_mv><low_rec_mv><adc_raw><mv_now:u16BE>` | `Power.java:404-417,247-253` | `power_mgr.c:694-702` |
| `F6 0A` (3B) | `<sub=10><2=armed\|0=ok>` or `FF 0A <err>` | `Power.java:330-333` | `power_mgr.c:620-636` |
| `F6 0C` (27B) | `<ver=1><logical><rap_rem:u32><susp_rem:u32><sleep_rem:u32><park_rem:u32><crank_elap:u16><wake_lock_rem:u32><pending_flags>` | `Power.java:418-428,254-260` | `power_mgr.c:703-717` |
| `F0` (23B) | `01<reset_cause><storage><power><boots:u16><faults:u16><stack_free:u16><uptime:u32><dropped:u16><bad_frames:u16><trial_state><trial_spent><trial_limit><trial_fallbacks>` | `OpenFytProtocol.decodeHealth:477-488`, `HealthReport:442-475` | `core.c:731-741` |
| `F1 00` (26B) | `F1 00` + 24 policy bytes | `Policy.decode:501-506` | `core.c:763-764` |
| `F1 01/04/05/03/06` echoes | `F1 01 <off><val>`, `F1 04 00`, `F1 05 <0\|1>`, `F1 03 <r><g><b><night%>`, `F1 06 <flags><speed><illum>`; NACK `F1 FF <sub><off\|FF>` | `MainActivity.handleWrite:947-971`, `AudioControl.frame:119-125`, `MainActivity.onFrame:1413-1422`, `OpenFytProtocol.Policy.decode:501-506` | `core.c:783-790,797,807,811,784,775,812` |
| `F1 02` (4B) | `<temp_c><fan_on>` | `audio` path ignore / `DashboardScreen.updateFanMode` uses `F4 05` fanMode | `core.c:807` |
| `F2` (70B) | `01<supply><light><panel[2]><knob><steering[6]><dig_in><dig_out><backlight><soc_temp><bus_errors:u16><bus_rx_bytes:u16><bus_tx_bytes:u16>...` incl. CAN totals, gain, mute flags, amp state, `settings_state`, `gain_now`, `mute_more` | `decodeDiag:628-633`, `DiagSnapshot:509-626` | `core.c:814-840`, `audio_diag()` |
| `F3 01/02` | `<ver><fault_pc:u32><fault_lr:u32><bus_errors:u16><count><events[]:4B or 6B>` | `decodeBlackbox:659-674`, `EventEntry.name:642-644` | `core.c:841-858` |
| `F4 02` | `<2><feature_mask:u32BE><version ASCII>` | `decodeFeatures:685-690` | `core.c:885-888` |
| `F4 01/03/07/0C` ack | `F4 01 00`, `F4 03 00`, `F4 07 <slot><ok>`, `F4 0C <ok>` | `MainActivity.handleWrite:947-971,1442-1448`, `handleAudioWrite:1031-1041` | `core.c:884,901,932,953` |
| `F4 04` | `F4 04 02` arm; `F4 04 00/01` confirmed/refused | `MainActivity.onFrame:1423-1436` | `core.c:902-910,870` |
| `F4 05` (23B) | `05<imageId:u32><reset_flags><fault_ipsr><fault_sp:u32><uart_ore:u16><uart_fe:u16><uart_ovf:u16><fan_mode><overtemp><save_failures><saves:u16>` | `decodeStatus:938-941`, `StatusReport:918-936` | `core.c:911-922` |
| `F4 06/08/09/0A/0B` | macros / raw settings / audio trace / counters / options | `decodeMacros:964-972`, `AudioData.*`, `MainActivity.onFrame:1449-1452` | `core.c:923-941`, `send_audio_trace:871` |
| `F5 00` (56B) | `00<proto[2]><can_opt><hw_baud:u32><req_baud:u32><baud_hold><cfg_profile><det_profile><uart_mode><auto_ack_ms><flags><status_bits><rx_frames:u32><tx_frames:u32>...` | `decodeCanStatus:724-727`, `CanStatus:692-722`; `MainActivity.onFrame:1492-1494` copies `vehValid`/`vehMoving` into `PowerSession` | `core.c:970-996` |
| `F5 01/02/03/04/05/06/07/08/09` | tap frames, inject ack, config/rules/filters, status, autobaud, loopback | `decodeCanTap:913-916`, `decodeCanConfigHeader:826-829`, `decodeCanRules:873-882`, `decodeCanFilters:847-855`, `decodeCanAutoBaud:899-902`, `MainActivity.onFrame:1524-1576` | `core.c:999-1049` |
| `01 00 <sub>` stock events | `01 00 56/62/30/12/13/...`, `01 00 31/32` ACC, `01 89 60` heartbeat | `AudioControl.frame:114-131`, `StockMcu.State.accept:184-308` | `core.c:113-115,214-248,472-512,550` |

---

## 3. Timeouts, reconnection/retry, handshake, wake-up sync, unexpected restart

- **Timeouts**:
  - USB bulk write/read: `bulkTransfer(out, framed, len, 300)` ms (`SerialLink.java:340`),
    `bulkTransfer(in, buf, 512, 150)` ms (`:363`), control transfers 200 ms (`:295-318`).
  - Legacy policy write: `request()` 2500 ms (`MainActivity.java:932`); `AudioControl.request()` 1600 ms
    (`AudioControl.java:100-104`) then sends `F2`; `PowerSession.send()` 1400 ms (`PowerSession.java:113`)
    and 3 failures permanently set `due[id] = Long.MAX_VALUE` (`:99-103`); calibration arm 5000 ms
    (`PowerSession.java:295-298`); F1 06 MCU lease 5000 ms (`core.c:1856-1858`).
  - `F4 04` bench confirm arm 5000 ms (`core.c:905`); `F6 0A` calibration arm `T_CAL_ARM`
    (`power_mgr.c:627`); `F4 02` feature retry spacing 1500 ms, 2 tries (`MainActivity.java:121-125`).
  - `F2` stale expiry 15 s (`AudioControl.java:52-57`), updater `F2` readiness expiry 5 s
    (`UpdaterScreen.java:431`), `canFlash` requires `ageMs < 5000`, `acc`, `supply >= 125`
    (`OpenFytProtocol.java:360-365`, `UpdaterScreen.java:102-105`).
  - `GitHubReleaseChecker`: connect 8000 ms / read 12000 ms (`GitHubReleaseChecker.java:26-27,240-241`).
- **Reconnection**: `SerialLink.usbReceiver` (`SerialLink.java:93-109`) auto-connects on
  `ACTION_USB_DEVICE_ATTACHED` and closes on matching detach; `permissionReceiver` (`:81-90`) opens on
  permission grant. No backoff, no periodic reconnect when `ThermalFeedService` is off.
  `ThermalFeedService.feed` calls `connectFirstUsb(false)` every 5 s (`:58`).
  `MainActivity.retryPower()` (`:104-108`) and `pollTelemetry()` (`:363-373`) can trigger reconnect on
  user action. `FytServiceClient.onBindingDied` retries once after 5000 ms (`:159-163`);
  `onServiceDisconnected` and `onNullBinding` do not rebind (`:152-169`).
- **Handshake / init**: No `01 00 00` announce on USB connect. On `onSerialStatus(connected=true)`
  `MainActivity.powerLink(true)` (`:109-113,1367-1369`) resets `PowerSession`, `featureAttempts`,
  `discoveryAt`, `nextHealth`; next `livePoll` sends `F4 02` ×2, `F0`, `F5 00` (+`F2`,`F4 05` if
  autoPoll), and `PowerSession.tick` sends `F6 00` CAPS every 1800 ms until caps arrive. There is no
  request/response sequence number; correlation is by opcode/sub and `PowerSession.token`/
  `MainActivity.writeGeneration`/`AudioControl.generation`.
- **Wake-up sync**: Android does not coordinate MCU wake or suspend; wake loop guard, PA10 wake,
  `EVT_WAKE`, `EVT_WAKE_REFUSED`, `F6 04 last_wake`/`last_shutdown`, `F6 07` history are MCU-only
  (`power_mgr.c`, Agent 1). Companion's only wake-adjacent roles are `01 AA 60` bench heartbeat,
  `F1 02` thermal keepalive, and `F1 06` vehicle-state lease.
- **Unexpected restart**: `AudioControl.health()` (`AudioControl.java:44-50`) + `F0` health gap check
  (`MainActivity.java:1464-1473`) reset caches/restart discovery; `AudioData`/`F0` `resetCause`
  displayed in `DashboardScreen`/`BlackboxScreen`.

---

## 4. Background services, polling loops, intervals, wakelocks, threads, repeated init

| Component | Thread / scheduling | Interval | Notes |
|---|---|---|---|
| `MainActivity.livePoll` | UI `Handler.postDelayed` (`MainActivity.java:115-144`) | 250 ms if Power tab visible or `power.busy()`, else 1000 ms | stops on `onStop` (`:1128`), gated by `foreground` (`:117`); sends `F4 02`/`F0`/`F5 00`/`F2`/`F4 05`, drives `power.tick`, `drivingBridge.tick`, `powerScreen.refresh` |
| `MainActivity.keepAliveTask` | UI Handler (`:146-155`) | 2000 ms | `01 AA 60`, opt-in, only from `savedInstanceState` |
| `MainActivity.liveRefresh` | UI Handler (`:880-883`) | 350 ms after plain/audio test step (`:609,1147`) | `F2` + `F4 05` |
| `MainActivity.request` timeout | UI Handler (`:926-933`) | 2500 ms | legacy write transaction |
| `ThermalFeedService.loop` | `PollLoop` single-thread executor (`PollLoop.java:20,43-53`) + main Handler | 5000 ms (`ThermalFeedService.java:25,53`) | `ThermalReader.readSocTempC()` on reader thread, `feed()` on main; `F1 02`; `START_STICKY`; runs even if Activity stopped |
| `PowerSession.tick` | called from `livePoll` on UI thread (`PowerSession.java:154-182`) | `F6 04`: 1000/2000 ms; `F6 01`: 6000 ms; `F6 0C`: 1000 ms; `F6 05`/`09`: 2000 ms; `F6 06`: 3000 ms; `F6 07`: 5000 ms; `F6 00`: 1800 ms until caps | single pending request (`:157-161`), 1400 ms deadline |
| `SerialLink.writer` | `ThreadPoolExecutor(1,1,30s,ArrayBlockingQueue(16))` daemon (`SerialLink.java:55-63`) | event-driven | `connectFirstUsbBlocking`, `openDevice`, `closeConnection`, all writes |
| `SerialLink.reader` | daemon thread `"OpenFYT-Serial"` (`SerialLink.java:353-393`) | 150 ms `bulkTransfer` poll | parses frames, posts callbacks to UI Handler |
| `FytServiceClient.IO` | static single-thread executor (`FytServiceClient.java:35`) | event-driven | Binder subscription / cleanup; `reopen` 5000 ms one-shot on `onBindingDied` |
| GPS `LocationListener` | main Looper (`MainActivity.java:1324-1347`) | `minTimeMs=1000`, `minDistance=0` | only when foreground + auto bridge + GPS fallback + permission |
| Ad-hoc threads | `new Thread` in `MainActivity.java:662,688,1258,1277` | user-triggered | GitHub check/download, export staging |

**Wakelocks: none.** Grep for `WakeLock`/`PowerManager`/`AlarmManager`/`JobScheduler` across
`android/src` and `AndroidManifest.xml` found nothing; only `FLAG_KEEP_SCREEN_ON` during update
(`MainActivity.java:1077`). `ThermalFeedService` is a foreground service but uses plain
`Handler.postDelayed` on `Looper.getMainLooper()` without a partial wake lock.

**Repeated initialization**: `SerialLink.shared()` keeps a singleton with registered USB receivers;
`MainActivity.onCreate` calls `connectFirstUsb()` on every activity recreation. `powerLink()` resets
`PowerSession` on every connect status transition including restart detection (`MainActivity.java:109-113,
1369,1466,1469`), re-issuing `F4 02` ×2 + `F6 00`. `ThermalFeedService.onStartCommand` may be called
multiple times (BootReceiver + onCreate + toggle) but `PollLoop.start()` is idempotent per instance
(`PollLoop.java:32-36`) while `stop()` shuts down its own executor (`:38-41`). `runOnWorker` clears the
entire writer queue on `RejectedExecutionException` (`SerialLink.java:111-118`), causing repeated
`closeConnection()`/`openDevice()` sequences to cancel queued frames.

---

## 5. Unnecessary communication, duplicate messages, synchronization defects, races

1. **Foreground-only F1 06 lease** (`MainActivity.java:117,1128,120,137-138` vs `core.c:1856-1858`):
   auto bridge stops on `onStop`, so 5 s lease expires.
2. **Manual vs auto F1 06 collision + unkeyed echo** (`MainActivity.java:803-810,1413-1422`,
   `DrivingStateBridge.java:129-167`): single `manualVehPending` boolean cannot distinguish auto vs manual
   echo; auto bridge overwrites manual bench state within ≤2 s; echoes trigger spurious snackbar + `F5 00`.
3. **Handbrake bit never set** (`DrivingStateBridge.java:30,74-82,89-103,148`): no caller passes non-null
   `handbrake`; with fresh F1 06 and `LINE_HANDBRAKE`, `core.c:186` fail-closed AND blocks parking video.
4. **Moving threshold mismatch** (`DrivingStateBridge.java:23,142,152,176-179` vs `core.c:967-969`):
   UI shows "PARKED" at 1–2 km/h while MCU `veh_speed_kmh` still blocks bootloader/inject/calibration.
5. **Unthrottled auto-bridge change sends** (`DrivingStateBridge.java:158-166`): every integer speed/illum
   change emits a frame on each 1000 ms livePoll tick; no debounce/rate limiting.
6. **Duplicate polling bursts**: `pollTelemetry()` (`MainActivity.java:363-373`) and `handleAdbRefresh()`
   (`:1225-1240`) send `F4 02`, `F0`, `F2`, `F4 05`, `F5 00` concurrently with due `livePoll`; ack-driven
   follow-ups (`F1 06→F5 00`, `F5 04→F5 00+F5 03 00`, `F5 07→4 frames`, `F4 07→F4 06`,
   `AudioControl.frame→F2` at 100 ms, `liveRefresh→F2+F4 05` at 350 ms) produce multiple identical
   snapshots within 1 s. Bandwidth is still small (~100–300 B/s at 115200 8N1), so impact is queue/parse/
   race overhead rather than link saturation.
7. **Single-pending-request races**: `PowerSession.receive` (`PowerSession.java:190-201`) ignores any
   F6 reply whose `sub != pending.sub`; a late reply from a timed-out request can never be matched to a
   later request of the same sub because `token` changes. Three timeouts on any read ID permanently set
   `due[id] = Long.MAX_VALUE` (`:99-103`), with no automatic recovery except link reset or manual refresh.
8. **Clear-on-full writer queue** (`SerialLink.java:111-118`) can drop detach/close/permission tasks;
   `send()` returns queue admission only (`:322-351`), never delivery or MCU acknowledgement.
9. **Restart detection blind spot** (`AudioControl.java:44-50`): `boots` is since power loss (`F0` doc
   `docs/protocol.md:49`), so power-cycled reboots repeat `boots=1`; if new uptime exceeds old uptime
   (long disconnect), `boots != h.boots || uptime > h.uptimeSeconds` is false and restart goes unnoticed.
10. **Stale preference after update** (`MainActivity.java:1082`, `ThermalFeedService.java:104-111`,
    `DashboardScreen.java:47-49`, `MainActivity.java:267,408-409`): `quietForUpdate()` stops thermal feed
    without clearing `tempFeed`; UI switch is cleared but preference remains, so next `onCreate` restarts
    the feed; `DashboardScreen.stopSwitches()` and persisted state diverge.
11. **`SerialLink.close()` vs `ThermalFeedService` singleton** (`MainActivity.java:1192-1194`,
    `SerialLink.java:425-435`, `ThermalFeedService.java:57-60`): `close()` does not null `sharedInstance`
    nor unregister on later `shared()` calls; ThermalFeedService never calls `setListener()`/`registerReceiver`,
    so a service started after `close()` has no USB attach/detach receivers.
12. **`powerLink(true)` without checking `serial.isConnected()`** (`MainActivity.java:109-113,1465-1473`):
    marks `power.connected=true` on a stale health frame even if USB detached, causing poll failures.
13. **F6 write gating coupled to F5 CAN status** (`MainActivity.java:1492-1494`, `PowerSession.java:58-63`,
    `PowerScreen.java:602`): `canConfirm()`/`stationary()` rely exclusively on `cs.vehValid()`/`vehMoving()`
    from `F5 00`; on builds where `F5` is absent (`FEATURE_CAN=0`, `core.c:1207`), `F6` writes can never be
    confirmed even when `F6` is compiled in.

Estimated traffic: with `autoPoll=false` on a non-Power tab, livePoll sends `F0` (8 B) + `F5 00` (61 B)
every 2 s ≈ 35 B/s (0.3% of 115200 8N1); with autoPoll + Power tab + F1 06 bridge + F1 02 thermal feed,
~250–350 B/s (2–3%). The cost is mostly duplicate request/reply processing and MCU TX queue pressure
(`TX_SIZE=1024`, `core.c/core.h:10,93-95`), not raw link saturation.

---

## 6. Confirmed defects / risks (severity + evidence)

| ID | Severity | Defect / risk | Exact evidence |
|---|---|---|---|
| D-01 | **High** | Auto Driving-State Bridge never sets `FLAG_HANDBRAKE`; with fresh `F1 06` and `LINE_HANDBRAKE` enabled, MCU's fail-closed AND forces `brake_state()=0` (parking video blocked) | `DrivingStateBridge.java:30,74-82,89-103,148`; `FytServiceClient.java:263`; `core.c:182-189,791-797`; `docs/protocol.md:95` |
| D-02 | **High** | Auto `F1 06` 5 s lease and F6/vehicle polling exist only while `MainActivity` is foreground; backgrounding expires `veh_host_valid`, defeating RAP door acceleration, moving interlock, night/reverse OR-ing and F6 write gating | `MainActivity.java:117,120,137-138,1128`; `DrivingStateBridge.java:8-9,129-140`; `core.c:1855-1858,791-797,967-969`; `docs/protocol.md:92-97` |
| D-03 | **High** | No wakelock or alarm for `ThermalFeedService`; `Handler.postDelayed` on main Looper may stall in Doze/screen-off, causing MCU fan fail-safe ON after `fan_failsafe_s` (default 60 s) | `ThermalFeedService.java:25,52-53,56-65,99-100`; `PollLoop.java:20,43-53`; no `WakeLock` in `android/src`; `core.c:742-759`; `docs/protocol.md:112,146` |
| D-04 | **Medium** | `manualVehPending` boolean cannot correlate `F1 06` echo with manual send; auto bridge echoes consume/override manual bench injection (≤2 s) | `MainActivity.java:803-810,1413-1422`; `DrivingStateBridge.java:158-166`; `core.c:797` |
| D-05 | **Medium** | No periodic USB reconnect without `ThermalFeedService`; repeated `connectFirstUsb` calls lack backoff; `runOnWorker` clears writer queue on rejection | `SerialLink.java:93-109,111-118,167-213,329-351`; `ThermalFeedService.java:58`; `MainActivity.java:270,286-288,350` |
| D-06 | **Medium** | Three timeouts on any F6 read ID set `due[id]=Long.MAX_VALUE` permanently (until link reset/manual refresh); `F6 04` failure disables all F6 writes | `PowerSession.java:98-110,154-161`; `PowerScreen.java:602`; `MainActivity.java:364,1465-1466` |
| D-07 | **Medium** | F6 writes depend solely on `F5 00` (`vehValid`/`vehMoving`); firmware with `F6` but without `F5` cannot pass `canConfirm()` | `MainActivity.java:1492-1494`; `PowerSession.java:58-63,130`; `PowerScreen.java:602`; `core.c:1207-1208` |
| D-08 | **Medium** | `SerialLink.close()` leaves `sharedInstance` with receivers unregistered; `ThermalFeedService` reuses it without re-registering listeners, losing hot-plug auto-connect | `SerialLink.java:42-47,131-142,425-435`; `MainActivity.java:1191-1194`; `ThermalFeedService.java:57-60,109` |
| D-09 | **Medium** | `quietForUpdate()` stops thermal feed without clearing `tempFeed` preferences, causing unintended restart on next `onCreate` and UI/preference divergence | `MainActivity.java:1082,267,408-409,420-421`; `DashboardScreen.java:47-49`; `ThermalFeedService.java:104-111` |
| D-10 | **Medium** | `DrivingStateBridge` moving threshold (3 km/h) disagrees with MCU `veh_speed_kmh > 0` interlock; UI shows "PARKED" while bootloader/inject/calibration remain blocked | `DrivingStateBridge.java:23,142,152,176-179`; `core.c:967-969,1004,1201`; `power_mgr.c:623` |
| D-11 | **Medium** | `FytServiceClient` has no reconnect on `onServiceDisconnected`/`onNullBinding` and only one 5 s retry on `onBindingDied` → FYT CAN source for auto bridge can be lost until Activity recreation | `FytServiceClient.java:152-169`; `MainActivity.java:1358-1364`; `DrivingStateBridge.java:134-140` |
| D-12 | **Medium** | `ThermalFeedService.start()` reports success before `onStartCommand`'s `startForeground` succeeds; FGS start from `BOOT_COMPLETED` on API 34+ with `specialUse` can be blocked | `ThermalFeedService.java:34-46,74-101`; `BootReceiver.java:17-22`; `AndroidManifest.xml:8-9,52-59`; `MainActivity.java:415-418,1103-1107` |
| D-13 | **Medium** | `powerLink(true)` called on F0 health gap without checking `serial.isConnected()`, marking link connected while detached | `MainActivity.java:109-113,1464-1473`; `SerialLink.java:161` |
| D-14 | **Low** | `EVENT_NAMES` omits `EVT_DEEP` (20) and `EVT_WAKE_REFUSED` (21); black-box exports show `EVT_20`/`EVT_21` with generic detail | `OpenFytProtocol.java:32-36,642-644`; `BlackboxScreen.java:329-353`; `core.h:178-181`; `docs/protocol.md:246-247` |
| D-15 | **Low** | Restart detection fails if power-cycled `boots` repeats `1` and new uptime exceeds old uptime | `AudioControl.java:44-50`; `docs/protocol.md:49` |
| D-16 | **Low** | Duplicate/uncoalesced telemetry requests and unthrottled auto-bridge change frames; `Policy.decode` called twice per `F1 00` | `MainActivity.java:363-373,880-883,1225-1240,1394,1577`; `DrivingStateBridge.java:158-166`; `AudioControl.java:100-104,130` |
| D-17 | **Low** | `benchKeepAlive` stored only in `savedInstanceState`, not preferences; lost on process death | `MainActivity.java:258,395-403,1113` |
| D-18 | **Low** | No automatic F3/F6 07 wake/shutdown reason fetch; root cause of unexpected restarts only visible on manual refresh or Power History tab | `MainActivity.java:616-620,1232`; `PowerSession.java:178-179` |

---

## 7. Prioritized improvement proposals

Each proposal is **design guidance only** — no production files were modified.

### AND-01 — Make the vehicle-state bridge truly background-capable and add a wake lock to the thermal feed
- **Current**: `DrivingStateBridge.tick` is called from `MainActivity.livePoll` (`MainActivity.java:137-138`)
  inside `power.connected && write == null`; `livePoll` is removed in `onStop` (`:1128`) and gated by
  `foreground` (`:117`). `ThermalFeedService` uses `Handler.postDelayed` with no wake lock
  (`ThermalFeedService.java:52-53`; `PollLoop.java:20,43-53`).
- **Problem**: the 5 s `F1 06` lease expires on backgrounding; `F1 02` feed may stall in Doze.
- **Evidence**: `core.c:1855-1858,742-759,791-797`, `docs/protocol.md:92-97,112`, `DrivingStateBridge.java:8-9`.
- **Proposed**: move FYT CAN/GPS input listeners and F1 06 keepalive into a dedicated foreground service
  (can be the existing `ThermalFeedService` renamed/generalized or a second `specialUse`/`connectedDevice`
  FGS) with a partial wake lock held around each poll cycle; keep the Activity as UI/controller only.
  Register `BOOT_COMPLETED` + user-unlock-aware restart only when persisted opt-in flags require it.
- **Benefit**: continuous vehicle-state lease and SoC temperature feed regardless of Activity state;
  reliable RAP door detection, moving interlock, and closed-loop fan.
- **Performance impact**: +1 FGS process priority, one extra 1000–2000 ms timer + ~50 B/s on UART.
- **Compatibility risk**: requires `FOREGROUND_SERVICE_SPECIAL_USE` (or `connectedDevice` with USB
  attachment) and notification permission; Android 14+ background FGS start restrictions must be handled.
- **Complexity**: High. **Risk**: Medium (service lifecycle, dual-instance races).
- **Dependencies**: AND-03 (handbrake bit), AND-02 (wake lock), AND-08 (FYT client reconnection).
- **Verification**: background the app for >10 s and assert `F5 00 statusBits` bit 3 (`vehValid`) stays 1
  and `F4 05 fanMode` stays 1 (not 2 fail-safe); Doze test with screen off.

### AND-02 — Acquire a partial wake lock around periodic serial writes
- **Current**: no `WakeLock` anywhere in `android/src`.
- **Problem**: `F1 02` (5 s) and `F1 06` (5 s MCU leases) can be delayed by Doze.
- **Evidence**: `ThermalFeedService.java:25,53,56-65`; `core.c:742-759,1855-1858`.
- **Proposed**: `PowerManager.newWakeLock(PARTIAL_WAKE_LOCK, ...)` acquired only for the duration of each
  poll/transfer (or a timed 10 s lock per tick) in the background service, released in `finally`.
- **Benefit**: stable keepalive intervals; no fan fail-safe or vehicle-state expiry on screen-off.
- **Performance impact**: negligible CPU, a few extra wakeups per minute.
- **Compatibility risk**: none on API 26+ (no permission needed for PARTIAL_WAKE_LOCK).
- **Complexity**: Low. **Risk**: Low (must guarantee release on all exits).
- **Dependencies**: AND-01.
- **Verification**: screen-off/Doze soak for >2× `fan_failsafe_s`; check `F4 05` fanMode and log timestamps.

### AND-03 — Populate `VEH_HANDBRAKE` and align moving threshold with the MCU
- **Current**: `fytHandbrake` never assigned; `movingThresholdKmh=3`, `FLAG_MOVING` only when `speed>=3`.
- **Problem**: parking video blocked by `core.c:186` when F1 06 is fresh; "PARKED" UI while MCU interlock active.
- **Evidence**: `DrivingStateBridge.java:30,74-82,89-103,142,152,176-179`; `core.c:182-189,967-969`; `FytServiceClient.java:263`.
- **Proposed**: subscribe an additional FYT CAN/main code that carries handbrake (or wire the existing
  handbrake report `01 00 42/43` state from `StockMcu.State.handbrakeReport` / `F2 digIn bit2` into
  `onFytSignals(..., handbrake, ...)`); derive `moving` from `speed > 0` or make the threshold a
  display-only hint while always asserting `VEH_MOVING` for `speed >= 1`.
- **Benefit**: restores parking video with `LINE_HANDBRAKE` and removes UI/interlock contradiction.
- **Performance impact**: none (same frame size).
- **Compatibility risk**: FYT CAN code for handbrake varies by head-unit/vehicle; fail-closed behavior must
  be preserved when unknown (do not fabricate a handbrake=true signal).
- **Complexity**: Medium. **Risk**: Medium (safety-critical parking interlock).
- **Dependencies**: AND-01.
- **Verification**: bench inject F1 06 with handbrake bit set/clear and `LINE_HANDBRAKE` enabled; check
  `01 00 24` video-allow event from MCU; check 1–2 km/h interlock with `F5 02`/`EB 00 01`.

### AND-04 — Correlate F1 06 requests with echoes and arbitrate auto/manual injection
- **Current**: `manualVehPending` boolean (`MainActivity.java:803-810,1413-1422`).
- **Problem**: auto-bridge echoes consume manual pending flag; manual bench state overwritten within 2 s.
- **Evidence**: `MainActivity.java:137-138,803-810,1413-1422`; `DrivingStateBridge.java:158-166`; `core.c:797`.
- **Proposed**: gate auto bridge off (or pause for a configurable lease duration) while manual injection is
  active; match echo by exact `(flags, speed, illum)` triple + a short pending timeout rather than a
  global boolean; do not send extra `F5 00` on auto echoes.
- **Benefit**: deterministic manual bench diagnostics, no spurious toasts/frames.
- **Performance impact**: slightly fewer `F5 00` frames.
- **Compatibility risk**: none (Android-only).
- **Complexity**: Low. **Risk**: Low.
- **Dependencies**: AND-01.
- **Verification**: enable auto bridge, inject a manual F1 06 with distinct speed, confirm exactly one toast
  and one `F5 00`, and confirm no auto frame overwrites it for the lease window.

### AND-05 — Debounce and rate-limit F1 06 emissions; unify freshness rules
- **Current**: `DrivingStateBridge.tick` sends on any change (`DrivingStateBridge.java:158-166`),
  `SOURCE_STALE_MS=5000` equals the MCU lease (`:18`), `fytFlagsAt` refreshed by all-null signal updates
  (`:74-82`), `SEND_INTERVAL_MS=2000` (`:19`).
- **Problem**: up to 1 frame/s on speed jitter; source staleness can drop the lease before renewal;
  handbrake source not modeled.
- **Evidence**: same as above; `core.c:1855-1858`.
- **Proposed**: refresh lease at ≤`SEND_INTERVAL_MS` with a change-debounce (e.g., 500 ms) and separate
  staleness budgets per source (`speed`, `flags`, `handbrake`), all strictly shorter than 5 s; treat
  `fytFlagsAt` as updated only when at least one non-null field was supplied.
- **Benefit**: fewer redundant frames, stable 5 s lease.
- **Performance impact**: reduces F1 06 traffic on noisy CAN.
- **Compatibility risk**: low; ensure `F1 06` still gets refreshed before the 5 s MCU expiry.
- **Complexity**: Low. **Risk**: Low.
- **Dependencies**: AND-01.
- **Verification**: unit-test `DrivingStateBridge` with 100 ms speed jitter and 4.9 s source silence.

### AND-06 — SerialLink reconnection policy with bounded backoff and non-destructive queue handling
- **Current**: attach/detach + onCreate/onNewIntent/manual triggers (`SerialLink.java:93-109,167-213`,
  `MainActivity.java:270,286-288,350`), no backoff when thermal feed off; `runOnWorker` clears whole
  writer queue on rejection (`:111-118`); `send()` returns admission only (`:322-351`).
- **Problem**: no automatic recovery after permission revoke or bridge reset without attach event; queue
  clearing can drop `closeConnection`/`openDevice`; no delivery confirmation.
- **Evidence**: `SerialLink.java:55-63,93-118,167-213,329-351`; `ThermalFeedService.java:58`.
- **Proposed**: add a cancellable exponential-backoff reconnect task (1 s → 15 s) started when
  `!isConnected()` and stopped on success/close; keep control tasks (`closeConnection`/`openDevice`) in a
  separate priority queue/executor from bulk writes; return a per-frame completion callback with matching
  response timeout instead of queue admission.
- **Benefit**: resilient hot-plug/re-enumeration, no lost lifecycle operations.
- **Performance impact**: minimal (idle timer only while disconnected).
- **Compatibility risk**: USB permission prompt must still respect `allowPrompt=false` in background.
- **Complexity**: Medium. **Risk**: Medium (avoid reconnect loops during permission denial).
- **Dependencies**: none.
- **Verification**: detach/re-attach USB-UART, revoke/re-grant permission, fill 16-deep write queue and
  assert detach handling still executes.

### AND-07 — Recoverable F6 read scheduling and decouple F6 writes from F5-only vehicle proof
- **Current**: 3 timeouts permanently set `due[id]=Long.MAX_VALUE` (`PowerSession.java:98-103`);
  `canConfirm()`/`stationary()` depend exclusively on `F5 00` (`MainActivity.java:1492-1494`,
  `PowerSession.java:58-63`, `PowerScreen.java:602`).
- **Problem**: a transient USB hiccup permanently disables a telemetry page/F6 writes; F6-only firmware
  cannot confirm writes.
- **Evidence**: `PowerSession.java:98-110,154-161`; `MainActivity.java:1492-1494`; `core.c:1207-1208`.
- **Proposed**: replace `Long.MAX_VALUE` with a bounded cooldown (e.g., 30–60 s) plus automatic retry on
  reconnect/health recovery; accept a stationary proof from any fresh source (`F6 04` `acc`/`door` +
  `F1 06` `!moving && speed==0` + `F6 0C`, or `F5 00` when available), keeping the same fail-closed
  moving interlock and isolated-bench declaration.
- **Benefit**: no permanent silent loss of F6 telemetry/writes; works on `--without can` builds.
- **Performance impact**: bounded retry traffic after errors.
- **Compatibility risk**: must not weaken the moving guard (`core.c:967-969`); preserve `power_mgr.c` error 4.
- **Complexity**: Medium. **Risk**: Medium (safety of write gating).
- **Dependencies**: AND-01 (fresh background F1 06 proof).
- **Verification**: inject 3 consecutive `F6 05` timeouts and assert recovery after cooldown; test F6 write
  on a `--without can` firmware image.

### AND-08 — Harden FytServiceClient reconnection
- **Current**: `onServiceDisconnected` only invalidates; `onNullBinding` only closes; `onBindingDied`
  one 5 s `reopen` (`FytServiceClient.java:152-169`).
- **Problem**: FYT CAN signal source for auto bridge can vanish until Activity recreation.
- **Evidence**: same; `MainActivity.java:269,1195`; `DrivingStateBridge.java:134-140`.
- **Proposed**: bounded exponential rebind on all three callbacks while the owner is alive; guard callback
  re-registration with `generation` and use a thread-safe cleanup list.
- **Benefit**: continuous FYT speed/flags feed across `com.syu.ms` restarts.
- **Performance impact**: occasional Binder bind attempts while service absent.
- **Compatibility risk**: do not rebind after `close()`; avoid tight bind loops on `onNullBinding`.
- **Complexity**: Low–Medium. **Risk**: Low.
- **Dependencies**: AND-01.
- **Verification**: `am force-stop com.syu.ms` then restart; assert `F1 06` resumes within a few seconds.

### AND-09 — Fix SerialLink singleton lifecycle with ThermalFeedService
- **Current**: `SerialLink.close()` unregisters receivers but leaves `sharedInstance` set
  (`SerialLink.java:425-435`); `ThermalFeedService` calls `SerialLink.shared(this)` without re-registering
  (`:57-60`); `MainActivity.onDestroy` conditionally calls `close()` (`:1191-1194`).
- **Problem**: service started after `close()` has no USB attach/detach receivers.
- **Evidence**: same.
- **Proposed**: make `shared()` re-register receivers if needed, clear `sharedInstance` on `close()` when no
  owner remains, or have `ThermalFeedService` acquire a reference-counted handle with its own listener.
  Ensure `onDestroy` of the last owner closes only after in-flight transfers settle.
- **Benefit**: reliable hot-plug when thermal/vehicle service runs without Activity.
- **Performance impact**: none.
- **Compatibility risk**: low.
- **Complexity**: Low. **Risk**: Low.
- **Dependencies**: AND-01.
- **Verification**: start service via BootReceiver with no Activity, then attach/detach USB-UART.

### AND-10 — Align thermal-feed persisted state with `quietForUpdate()` and FGS start reporting
- **Current**: `quietForUpdate()` calls `ThermalFeedService.stop(this)` without clearing `tempFeed`
  (`MainActivity.java:1082`); `DashboardScreen.stopSwitches()` clears the switch (`:47-49`); `onCreate`
  restarts feed from `tempFeed` (`:267`); `start()` returns true before `startForeground` completed
  (`ThermalFeedService.java:34-46,74-101`).
- **Problem**: update silently re-enables thermal feed on next launch; UI can claim feed active when
  `startForeground` failed.
- **Evidence**: same; `MainActivity.java:408-423,1103-1107`.
- **Proposed**: clear both `MainActivity` and `BootReceiver` `tempFeed` flags in `quietForUpdate()` (or
  introduce a separate `suppressedDuringUpdate` state with explicit user re-enable); report actual service
  state via a binder/callback or `startForeground` result.
- **Benefit**: consistent persisted state and truthful UI.
- **Performance impact**: none.
- **Compatibility risk**: low (and avoids background FGS start failure on API 34+).
- **Complexity**: Low. **Risk**: Low.
- **Dependencies**: none.
- **Verification**: start thermal feed, perform Route B flash, restart app and assert feed stays off until
  user toggles it on.

### AND-11 — Coalesce repeated telemetry requests
- **Current**: `livePoll`, `pollTelemetry`, `handleAdbRefresh`, ack follow-ups and `liveRefresh` send
  overlapping `F0`/`F2`/`F4 02`/`F4 05`/`F5 00` (`MainActivity.java:115-144,363-373,880-883,1225-1240`,
  `AudioControl.java:100-104,130`).
- **Problem**: duplicate frames in <1 s, redundant parsing and MCU TX queue pressure (`TX_SIZE=1024`,
  `core.h:10`, `core.c:93-95`); potential misattribution in UI caches.
- **Evidence**: same.
- **Proposed**: a small per-opcode minimum interval / single-flight scheduler on the UI thread (e.g.,
  `F2` >=300 ms, `F4 02` >=1500 ms, `F5 00` >=500 ms) with one pending coalesced request; keep immediate
  dispatch for safety-critical commands.
- **Benefit**: cleaner bus, lower CPU/allocation churn.
- **Performance impact**: reduces request/reply count; latency for manual refresh bounded by window.
- **Compatibility risk**: none if safety-critical writes bypass coalescing.
- **Complexity**: Low–Medium. **Risk**: Low.
- **Dependencies**: none.
- **Verification**: trigger manual Refresh and ADB refresh simultaneously; count `F0`/`F2`/`F4 02`/`F5 00`
  on wire with a USB sniffer.

### AND-12 — Improve restart detection and black-box event naming
- **Current**: `AudioControl.health()` uses `boots != h.boots || uptime > h.uptimeSeconds`
  (`AudioControl.java:44-50`); `EVENT_NAMES` has 20 entries (`OpenFytProtocol.java:32-36`).
- **Problem**: power-cycled reboot can be missed when `boots` repeats 1 and new uptime exceeds old;
  `EVT_DEEP`/`EVT_WAKE_REFUSED` display as `EVT_20`/`EVT_21`.
- **Evidence**: `docs/protocol.md:49,246-247`; `core.h:178-181`; `BlackboxScreen.java:329-353`.
- **Proposed**: track `resetCause` + monotonic session token from `F4 05 imageId`/`F0 storage`/`F3 EVT_BOOT`
  and detect any uptime decrease OR resetCause change; append `"DEEP"`, `"WAKE_REFUSED"` (and details) to
  `EVENT_NAMES`/`formatEventDetail`.
- **Benefit**: reliable restart handling and readable deep-sleep/refused-wake diagnostics.
- **Performance impact**: none.
- **Compatibility risk**: none (additive naming).
- **Complexity**: Low. **Risk**: Low.
- **Dependencies**: none.
- **Verification**: power-cycle MCU after 120 s uptime and wait 200 s; assert restart detected; fetch F3
  with events 20 and 21 and check labels/details.

### AND-13 — Guard `powerLink(true)` and avoid stale connected state
- **Current**: `MainActivity.powerLink(true)` unconditionally sets `power.connected=true`
  (`MainActivity.java:109-113`), called from restart detection (`:1465-1473`) without `serial.isConnected()`.
- **Problem**: F6 polling continues against a detached link until repeated failures accumulate.
- **Evidence**: `MainActivity.java:109-113,1369,1466,1469`; `SerialLink.java:161`.
- **Proposed**: in `powerLink`, require `serial.isConnected() && !updating` (or trigger reconnect first);
  on `onSerialStatus(false)` clear `lastHealth` so the health-gap trigger cannot fire while detached.
- **Benefit**: truthful connection state, fewer spurious F6 timeouts.
- **Performance impact**: none.
- **Compatibility risk**: none.
- **Complexity**: Low. **Risk**: Low.
- **Dependencies**: AND-06.
- **Verification**: detach USB-UART while F0 health frames are in flight; assert `power.connected=false`
  and no F6 timeout burst.

### AND-14 — Persist bench keep-alive or document it as session-only
- **Current**: `benchKeepAlive` saved only in `savedInstanceState` (`MainActivity.java:258,1113`).
- **Problem**: opt-in bench heartbeat silently lost after process death.
- **Evidence**: `MainActivity.java:146-155,258,395-403,1113,1184`.
- **Proposed**: persist in preferences like `autoPoll`, or clearly label the switch as "until Activity
  restarts"; ensure `quietForUpdate()` clears it.
- **Benefit**: predictable bench behavior.
- **Performance impact**: none.
- **Compatibility risk**: none.
- **Complexity**: Low. **Risk**: Low.
- **Dependencies**: none.
- **Verification**: enable keep-alive, force-stop and relaunch app; check `01 AA 60` cadence.
