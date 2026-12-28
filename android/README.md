# OpenFYT Companion and Route B Updater

`OpenFYT Companion` (`org.openfyt.companion`) is a standalone, zero-Gradle Android head-unit application for FYT UIS7870 (`L7870`) devices with a dark interface based on **Material 3** (Google Blue tonal palette, driver-side Navigation Rail, Material Fade-Through transitions, tactile 52dp steppers, haptic feedback, and edge-to-edge `WindowInsets`). It pairs live `0xF0`–`0xF6` OpenFYT telemetry, policy, and CAN-bus control with a guarded Route B MCU updater that talks to FYT's `com.syu.ms` service.

> **Warning: this app can flash the MCU.** Flashing is at your own risk and can leave the head unit unusable. The app's checks lower the risk but do not prove that an image suits your board. Use it only on the [listed hardware](../docs/user-guide.md#supported-hardware), and keep a stock recovery USB stick for your exact unit. Read all the [warnings](../README.md#warnings-read-before-flashing), including the one about video while driving.
>
> OpenFYT Companion is an independent hobby project. It is not certified, and not affiliated with or approved by FYT or Google.

**Download:** Get the latest APK from [GitHub Releases (`companion-v0.2.0`)](https://github.com/NicolasKheirallah/OpenFYT-MCU/releases/tag/companion-v0.2.0).

## Screenshots

These images predate the Power destination and the removal of the estimated voltage.

| MCU Dashboard | Policy Tuning (Power & Sleep) |
|---|---|
| ![MCU Dashboard](screenshots/dashboard.png) | ![Policy Tuning — Power & Sleep](screenshots/policy-power.png) |

| Policy Tuning (Display & RGB) | Crash Black-Box |
|---|---|
| ![Policy Tuning — Display & RGB](screenshots/policy-rgb.png) | ![Crash Black-Box](screenshots/blackbox.png) |

| Route B Updater |
|---|
| ![Route B Updater](screenshots/updater.png) |

## Features

- **MCU Dashboard:** Glanceable 2×2 telemetry grid (Power & Uptime with reset cause and stack headroom, Thermal & Fan, Supply & Backlight with raw ADC counts and a separate calibrated F6 reading when available, and CAN/UART2 bus stats), stateful Material 3 controls for Speaker Output (with decoded `mute_reason`), External Amplifier, Antenna Power (`ANT`), Manual Fan (`0x7C`), Key-Beep buzzer, Hardware Audio Gain (`0x0B 05`), and Display Backlight (`0x0B 03`), a 2-second live auto-poll toggle, a bench keep-alive (`01 AA 60`) toggle, a background foreground-service SoC thermal feeder (`0xF1 02`), and a collapsible raw ADC/GPIO/Health/FYT diagnostics drawer with one-tap report copy.
- **Policy Tuning (`0xF1`):** Reads, edits, validates, reverts, applies (with safe coupled-threshold write ordering), and resets (`0xF4 01`) all 24 OpenFYT policy fields (including `mute_lead_ds` at offset `6`) organized into 5 Material 3 FilterChip categories (`Power & Sleep`, `Thermal & Fan`, `Audio & Amp`, `Display & RGB`, `Steering & Bus`) with 52dp automotive sliders/steppers, live labeled Day/Night button RGB preview swatches, OEM presets, dirty-state tracking, and a confirmed reset to defaults.
- **CAN Bus (`0xF5`):** Automated CAN-box root-cause diagnosis banner, `F5 00` live counters and DMA/ring high-water marks, `F5 04` protocol profile (13 profiles incl. `A5 5A`, `STX..ETX`, `SLCAN`, `BinCAN-FD`) / UART mode / auto-ACK / flags editor, `F5 05`/`F5 06` traffic filter & MCU signal rule editors, `F5 08` passive auto-baud probe & `F5 09` loopback self-test, `F5 01` live decoded RX/TX frame sniffer with `0xFF` ACK latency badges and one-tap JSONL/CSV/candump export, `F5 02` bench frame injector, **Auto Driving-State Bridge (`0xF1 06`)** feeding `com.syu.ms` CAN signals with opt-in Android GPS speed fallback, optional `com.syu.ms` CAN module binding, and `UsbCanBridge` SLCAN/ELM327 codec.
- **Stock MCU Controls:** Steering-wheel key learning & modes (`01 10 00`–`02`, `50`/`51`, `35`, `32`), panel key learning & 2×14 table read (`C1`/`C2`/`C5`), IR transmitter (`01 09`, `76`/`77`, `E6`), 1-tap clock sync (`0D`), time-of-day panel lighting schedule (`06 23`–`26`, `96`/`97`, `C4`–`C7`), and stock options/delays (`0A`, `0C`, `42`/`43`, `7E`, `7F`).
- **Audio & Amplifier (`0xF4 09`–`0C`):** Says in words what keeps the sound off, edits the audio options (gain per source, call and reverse, short mutes around changes, amplifier delays, beeps), offers three starting points for common installations, tests each line in turn, shows the last 40 changes by the millisecond with counters, and copies or restores a backup. Only edited values are written, and each write is read back.
- **Crash Black-Box (`0xF3` / `0xF4`):** Displays retained Cortex-M0 fault `PC` and `LR`, `USART2` bus error count (`ORE`/`FE`/`NE`), host `USART1` error/reset/save-failure status, all 24 decoded firmware capability chips (`0xF4 02`), two-step bench trial confirmation (`0xF4 04`), raw settings hex dump (`0xF4 08`), a hairline-divided 16-entry lifecycle event timeline (including `AMP`, `MUTE`, decoded `BUS_ERR` classes, `BUS_LOST`, `BUS_BAUD`, `BUS_DROP`, and `BUS_BAD` events) with humanized units, and one-tap log copy.
- **Route B Updater:** Stepped two-column safety workflow with live vehicle/service readiness checks (`com.syu.ms`, ACC, and supply voltage gating), 5-point `Stm32ud.bin` pre-flight verification, `SHA-256` fingerprint, mandatory variant-warning acknowledgment, and a locked `FLASH MCU` confirmation dialog.
- **USB-UART Host Support:** Automatic Android USB permission prompt, hot-plug attach/detach handling, and `115200 8N1` initialization for CP210x, CH340/CH341, FTDI, and CDC-ACM adapters.

## Intelligent Power Management

Select **Power** on the rail or tap the power reading on Dashboard. Black-Box links to Event History. Overview shows F6 and policy versions, supported features, the last confirmed sample time and MCU timers. Older firmware can still use **Policy → F1 Power & Sleep**. No profile is selected automatically.

- **Power Profiles** previews changes before sending a preset request. Stock is the all-zero default. **Both selecting Stock and Restore Stock erase calibration and voltage limits.** Economy uses immediate deep sleep. Balanced uses adaptive sleep. Fast Resume extends standby. Measure actual standby current first. Custom keeps the existing settings.
- **Sleep & Wake** controls accessory retention, suspend timeout, sleep mode, parking limit, sampling and wake protection. Nonzero accessory seconds enable retained display and audio. Zero uses F1 grace without retained audio. If the Raise box already holds ACC, select Vehicle retains ACC. Recheck this after switching presets. Driver door status can come from the F1 bridge or a configured CAN rule. A clear bit cannot prove a door signal exists. No Saab mapping is assumed.
- **Battery Protection** shows ADC diagnostics and an Android session chart with up to 7,200 readings. Gaps include missed samples, suspension and disconnects. Short crank events may only appear in MCU statistics. The firmware trend is a direction derived from filtered ADC counts. It does not measure charge or current. Tap a threshold title for exact mV entry. Set both limits together, or zero both for F1 cutoffs. For hysteresis above 35 counts, read F1 policy first so the app can validate the combined cutoff.
- **Engine Starting** shows crank measurements and F6 timing. Ride-through uses F6 crank duration, then F6 low debounce, then F1 crank duration, then 500 ms. F1 owns instant mute. Firmware cannot sustain a physical brownout.
- **Diagnostics** and **Event History** export MCU counters or up to eight uptime-based events via the document picker in CSV or JSON. MCU counters can reset. The parked counter advances in sleep and deep sleep. These exports do not include the local chart.

### Editing and calibration

Use a parked vehicle with a verified stationary bridge signal. A fresh F5 status reporting motion blocks changes. When F5 is present but no valid speed feed exists, confirmation is restricted to an isolated bench by operator declaration. The app cannot detect physical isolation. With no fresh F5 response, F6 changes are disabled. The app never generates a vehicle state to unlock controls.

Edits stay in a separate draft. Review the changes, then Apply or Discard. If another writer changes the policy, discard to load the latest version. Before a change, the app rereads the policy and compares the baseline. After acknowledgement, it compares all 36 returned bytes. Verification confirms MCU memory. Confirm persistence separately after a normal restart. F6 has no request ID or compare-and-swap operation. Avoid concurrent configuration tools. If a change is unverified, refresh before deciding whether to repeat it.

For **Advanced & Calibration**, measure at the supply with an external multimeter at two distinct, stable bench levels. Enter each result in mV and capture while the displayed raw ADC agrees with F6 09. The preview fits the firmware formula `mV = clamp((adc * scale >> 8) + offset, 0, 30000)`. Confirming sends arm once, then commit or clear only after the armed reply. The MCU window is five seconds. The client times out individual requests after 1.4 seconds. It checks both policy and F6 09 read-back. Clearing also disables mV thresholds. Verify the result against the meter at an independent point before enabling protection.

### Protocol audit and verification

The shared SerialLink accepts payloads up to 300 bytes. F6 statistics use 69 bytes including the opcode, 74 with framing. The policy is little-endian and telemetry is big-endian. F6 00 has 11 bytes, although the control script tolerates 10. Its profile field is the highest ID (4), not the count. The firmware may accept individual threshold bytes via F6 02, so the editor always writes them together via F6 03. Zero fast-sleep minutes means two minutes in stock mode and a 30-minute base in other non-immediate modes. Suspend time is a current-stage budget, not an exact time until shutdown. CAN wake enable is reserved.

The Activity schedules reads on the existing polling callback. Live status and relevant timers target one second on Power. Dashboard auto-poll uses two seconds. Live readings expire after 3.5 seconds. Three failed reads suspend a command until rediscovery. No background collection or wake lock is added.

Run `bash android/build.sh` from the repository root. PowerTests exercises the codec and session. With a host C compiler it also passes Android frames through the N32 core and parses the real replies. No test code enters the APK.

Before deployment, follow [the bench checklist](../docs/power-bench-validation.md). Verify both target layouts and font scaling, legacy firmware fallback, interrupted writes, ACC and door behaviour, meter agreement, crank and suspend timing, wake history, cold restart persistence and measured standby current. Confirm that actual Raise behaviour matches the configured ACC source before enabling retention.

## Route B safety gates

Before `FytServiceClient.flashMcuRouteB()` sends anything over Binder:

1. `UpdateValidator` verifies the file's `0xFF` additive checksum, 56 KiB bootloader size limit, `N32G031.Page0_5K.Flash64K.FYT.` family header, Cortex-M0 stack pointer and Thumb reset vector, `_L7870_` platform tag, and embedded `OFCK` CRC-32 (for OpenFYT builds).
2. The UI keeps the flash button disabled until validation passes, then requires typing `FLASH MCU` in a confirmation dialog.
3. The Binder call locks main-module command `27` to fixed arguments `{3, 0, 0}` and the validated file path. Unsafe sub-commands (`0`, `1`, `2`, `4`, `5`) are never exposed or sent.
4. Keep stable power and ACC on during a write. If an attempt fails, reboot Android before retrying so the factory service clears its update state.

## ADB Telemetry & LLM Inspection

OpenFYT Companion exposes a read-only, JSON/JSONL ADB interface (over USB ADB or Wi-Fi ADB `adb connect <ip>:5555`) so scripts or LLMs can inspect live MCU telemetry, analog panel/steering ADC readings, `com.syu.ms` signals, and `0xF5 01` CAN-box frames:

```sh
# 1. One-shot full JSON snapshot (links, F0 health, F2 ADC/GPIO, F3 blackbox, F5 CAN + 256 tap frames, F6 power, FYT signals)
adb shell dumpsys activity org.openfyt.companion/.MainActivity -- --json

# 2. Buffered CAN tap frames only (JSONL)
adb shell dumpsys activity org.openfyt.companion/.MainActivity -- --can

# 3. Live JSONL streams in logcat
adb logcat -s OpenFYT.CAN:I -v raw          # 0xF5 01 CAN-box RX/TX frames
adb logcat -s OpenFYT.DIAG:I -v raw         # 0xF2 ADC/GPIO/panel/steering snapshots
adb logcat -s OpenFYT.FYT:I -v raw          # com.syu.ms main & CAN module signals
adb logcat -s OpenFYT.CAN:I OpenFYT.FYT:I -v raw

# 4. Read-only ADB control (guarded by android.permission.DUMP; never exposes flashing or injection)
adb shell am broadcast -n org.openfyt.companion/.AdbBridgeReceiver -a org.openfyt.companion.ADB_CMD --es cmd tap --ei mask 3
adb shell am broadcast -n org.openfyt.companion/.AdbBridgeReceiver -a org.openfyt.companion.ADB_CMD --es cmd refresh
adb shell am broadcast -n org.openfyt.companion/.AdbBridgeReceiver -a org.openfyt.companion.ADB_CMD --es cmd clear_tap
adb shell am broadcast -n org.openfyt.companion/.AdbBridgeReceiver -a org.openfyt.companion.ADB_CMD --es cmd export

# Pull exported snapshot.json and can_tap.jsonl
adb exec-out cat /sdcard/Android/data/org.openfyt.companion/files/can_tap.jsonl
adb exec-out cat /sdcard/Android/data/org.openfyt.companion/files/snapshot.json
```

## Build and test

Requires JDK 21 (`JAVA_HOME`) and Android SDK platform 35 (`ANDROID_HOME`, `build-tools/35.0.1`).

```sh
./android/build.sh
```

`build.sh` runs `CompanionTests` (`java -ea`, validating `UpdateValidator`, `OpenFytProtocol`, and `build-m0/n32g031/Stm32ud.bin` if present), compiles and dexes the Android sources, signs `android/OpenFYT-Companion.apk`, and verifies it with `apksigner`.

Install over ADB:

```sh
adb install -r android/OpenFYT-Companion.apk
```

## Source layout

| File | Role |
|---|---|
| `src/org/openfyt/companion/UpdateValidator.java` | Pre-flight `Stm32ud.bin` checksum, header, vector, tag, and CRC-32 validator |
| `src/org/openfyt/companion/OpenFytProtocol.java` | `88 55` framing and `0xF0`–`0xF5` encoder/decoder |
| `src/org/openfyt/companion/UsbCanBridge.java` | Direct SLCAN/ELM327 CAN frame parser/encoder and JSONL/CSV/candump tap exporter |
| `src/org/openfyt/companion/FytServiceClient.java` | `com.syu.ms` Binder client and locked Route B `cmd(27, {3, 0, 0}, path)` trigger |
| `src/org/openfyt/companion/Power.java`, `PowerSession.java` | F6 codec, policy validation and transactions |
| `src/org/openfyt/companion/PowerScreen.java`, `PowerChart.java` | Power settings, diagnostics, exports and calibrated session chart |
| `src/org/openfyt/companion/SerialLink.java` | Shared USB-UART `115200 8N1` link (CP210x/CH340/FTDI/CDC-ACM) with permission prompt and hot-plug |
| `src/org/openfyt/companion/ThermalFeedService.java` | Foreground service feeding SoC temperature (`0xF1 02`) every 5s while running in the background |
| `src/org/openfyt/companion/ThermalReader.java` | Reads `/sys/class/thermal/thermal_zone*/temp` in degrees Celsius |
| `src/org/openfyt/companion/M3Tokens.java` | Material 3 automotive dark color roles, type scale, spacing, shape, and motion tokens |
| `src/org/openfyt/companion/M3Components.java` | Reusable M3 views: Navigation Rail items, segmented toggles, filter chips, 52dp steppers, switches, and Snackbar |
| `src/org/openfyt/companion/DashboardScreen.java` | 2×2 telemetry cluster, stateful audio/AMP controls, thermal feeder, and collapsible raw diagnostics |
| `src/org/openfyt/companion/PolicyScreen.java` | 5-category tactile policy editor with live Day/Night RGB preview, presets, and dirty-state tracking |
| `src/org/openfyt/companion/CanBusScreen.java` | CAN-bus root-cause diagnostics, `0xF5` config/profile/auto-ACK editor, auto-baud, live tap sniffer, and bench injector |
| `src/org/openfyt/companion/AudioScreen.java` | Sound explanations, options, profiles, line test, timeline and backup |
| `src/org/openfyt/companion/AudioData.java` | Audio options, timeline and counters without Android classes |
| `src/org/openfyt/companion/BlackboxScreen.java` | Retained Cortex-M0 fault registers, decoded capability chips, and lifecycle event timeline |
| `src/org/openfyt/companion/UpdaterScreen.java` | Stepped Route B updater with live vehicle/service preconditions, variant acknowledgment, and confirmation gate |
| `src/org/openfyt/companion/MainActivity.java` | Material 3 Navigation Rail shell, edge-to-edge WindowInsets, fade-through transitions, and Snackbar host |
| `src/org/openfyt/companion/PollLoop.java` | The read-and-send loop of the thermal feed, without Android classes |
| `src/org/openfyt/companion/AdbTelemetry.java` | Pure-JVM telemetry store, JSON/JSONL serializer, and file exporter for ADB inspection |
| `src/org/openfyt/companion/AdbBridgeReceiver.java` | `DUMP`-permissioned ADB broadcast bridge (`status`, `refresh`, `tap`, `clear_tap`, `export`) |
| `test/CompanionTests.java` | Pure-JVM unit tests for validation and protocol codecs |

## Signed updates

Without a key the app checks an update for damage, not for its origin, and says `Publisher unverified`. A release build has the public key and refuses every file without a valid signature. That includes stock images: restore those with a USB stick.

```sh
OPENFYT_RELEASE_KEY=/path/to/public.pem bash android/build.sh --release
openssl dgst -sha256 -sign /path/to/private.pem -out Stm32ud.bin.sig Stm32ud.bin
```

Publish the `.sig` file beside its update file, with the same name plus `.sig`. The key must be RSA. Keep the private key out of the repository. `--release` fails without a public key; plain `build.sh` makes a developer build that accepts unsigned files.

## Behavior worth knowing

- USB adapters: CP210x, CH340/CH341, FTDI and CDC-ACM. PL2303 is not supported.
- A picked update file is copied to the shared Download folder (Android 10 and later), because `com.syu.ms` cannot read this app's private files. To check a signature, select the update file and its `.sig` file together. For a file you give by path, the `.sig` must be beside it.
- A flash needs ACC on and a supply reading of at least 125 (about 11 V) no older than 5 s. After one is sent the button stays locked until the app restarts, and polling and the thermal feed stop.
- `com.syu.ms` reports no result. After an OpenFYT update the app compares the image ID that the MCU reports (`F4 05`) with the ID in the file, also after a restart. This needs the USB-UART link. Without it, read the version after the unit restarts.
- GitHub updates are only offered if the release has a file for the installed branch and camera tag: `Stm32ud.bin` (NOR), `Stm32ud_E60.bin`, `Stm32ud_SHTU.bin`, `Stm32ud_SHTU_E60.bin` and so on. If the installed version is unknown, nothing is offered.
- Automatic driving-state detection (`0xF1 06`) is opt-in and off by default: enable **Auto Driving-State Bridge** on the CAN Bus screen to forward `com.syu.ms` CAN speed/flags (with an optional Android GPS speed fallback that requests location permission only when toggled on). It sends nothing until a speed is known. If the speed is lost while moving, it keeps reporting "moving" until a new speed arrives or the bridge is turned off. What the `com.syu.ms` CAN codes `1000`–`1003` mean is not confirmed for any CAN box.
