# OpenFYT Companion and Route B Updater

`OpenFYT Companion` (`org.openfyt.companion`) is a standalone, zero-Gradle Android head-unit application for FYT UIS7870 (`L7870`) devices with a dark interface based on **Material 3** (Google Blue tonal palette, driver-side Navigation Rail, Material Fade-Through transitions, tactile 52dp steppers, haptic feedback, and edge-to-edge `WindowInsets`). It pairs live `0xF0`–`0xF5` OpenFYT telemetry, policy, and CAN-bus control with a guarded Route B MCU updater that talks to FYT's `com.syu.ms` service.

> **Warning: this app can flash the MCU.** Flashing is at your own risk and can leave the head unit unusable. The app's checks lower the risk but do not prove that an image suits your board. Use it only on the [listed hardware](../docs/user-guide.md#supported-hardware), and keep a stock recovery USB stick for your exact unit. Read all the [warnings](../README.md#warnings-read-before-flashing), including the one about video while driving.
>
> OpenFYT Companion is an independent hobby project. It is not certified, and not affiliated with or approved by FYT or Google.

**Download:** Get the latest APK from [GitHub Releases (`companion-v0.2.0`)](https://github.com/NicolasKheirallah/OpenFYT-MCU/releases/tag/companion-v0.2.0).

## Screenshots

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

- **MCU Dashboard:** Glanceable 2×2 telemetry grid (Power & Uptime with reset cause and stack headroom, Thermal & Fan, Supply & Backlight with approximate voltage readout, and CAN/UART2 bus stats), stateful Material 3 controls for Speaker Output (with decoded `mute_reason`), External Amplifier, Antenna Power (`ANT`), Manual Fan (`0x7C`), Key-Beep buzzer, Hardware Audio Gain (`0x0B 05`), and Display Backlight (`0x0B 03`), a 2-second live auto-poll toggle, a bench keep-alive (`01 AA 60`) toggle, a background foreground-service SoC thermal feeder (`0xF1 02`), and a collapsible raw ADC/GPIO/Health/FYT diagnostics drawer with one-tap report copy.
- **Policy Tuning (`0xF1`):** Reads, edits, validates, reverts, applies (with safe coupled-threshold write ordering), and resets (`0xF4 01`) all 24 OpenFYT policy fields (including `mute_lead_ds` at offset `6`) organized into 5 Material 3 FilterChip categories (`Power & Sleep`, `Thermal & Fan`, `Audio & Amp`, `Display & RGB`, `Steering & Bus`) with 52dp automotive sliders/steppers, live labeled Day/Night button RGB preview swatches, OEM presets, dirty-state tracking, and a confirmed reset to defaults.
- **CAN Bus (`0xF5`):** Automated CAN-box root-cause diagnosis banner, `F5 00` live counters and DMA/ring high-water marks, `F5 04` protocol profile (13 profiles incl. `A5 5A`, `STX..ETX`, `SLCAN`, `BinCAN-FD`) / UART mode / auto-ACK / flags editor, `F5 05`/`F5 06` traffic filter & MCU signal rule editors, `F5 08` passive auto-baud probe & `F5 09` loopback self-test, `F5 01` live decoded RX/TX frame sniffer with `0xFF` ACK latency badges and one-tap JSONL/CSV/candump export, `F5 02` bench frame injector, optional `com.syu.ms` CAN module binding, and `UsbCanBridge` SLCAN/ELM327 codec.
- **Audio & Amplifier (`0xF4 09`–`0C`):** Says in words what keeps the sound off, edits the audio options (gain per source, call and reverse, short mutes around changes, amplifier delays, beeps), offers three starting points for common installations, tests each line in turn, shows the last 40 changes by the millisecond with counters, and copies or restores a backup. Only edited values are written, and each write is read back.
- **Crash Black-Box (`0xF3` / `0xF4`):** Displays retained Cortex-M0 fault `PC` and `LR`, `USART2` bus error count (`ORE`/`FE`/`NE`), all 23 decoded firmware capability chips (`0xF4 02`), a hairline-divided 16-entry lifecycle event timeline (including `AMP`, `MUTE`, decoded `BUS_ERR` classes, `BUS_LOST`, and `BUS_BAUD` events) with humanized units, and one-tap log copy.
- **Route B Updater:** Stepped two-column safety workflow with live vehicle/service readiness checks (`com.syu.ms`, ACC, and supply voltage gating), 5-point `Stm32ud.bin` pre-flight verification, `SHA-256` fingerprint, mandatory variant-warning acknowledgment, and a locked `FLASH MCU` confirmation dialog.
- **USB-UART Host Support:** Automatic Android USB permission prompt, hot-plug attach/detach handling, and `115200 8N1` initialization for CP210x, CH340/CH341, FTDI, and CDC-ACM adapters.

## Route B safety gates

Before `FytServiceClient.flashMcuRouteB()` sends anything over Binder:

1. `UpdateValidator` verifies the file's `0xFF` additive checksum, 56 KiB bootloader size limit, `N32G031.Page0_5K.Flash64K.FYT.` family header, Cortex-M0 stack pointer and Thumb reset vector, `_L7870_` platform tag, and embedded `OFCK` CRC-32 (for OpenFYT builds).
2. The UI keeps the flash button disabled until validation passes, then requires typing `FLASH MCU` in a confirmation dialog.
3. The Binder call locks main-module command `27` to fixed arguments `{3, 0, 0}` and the validated file path. Unsafe sub-commands (`0`, `1`, `2`, `4`, `5`) are never exposed or sent.
4. Keep stable power and ACC on during a write. If an attempt fails, reboot Android before retrying so the factory service clears its update state.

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
| `test/CompanionTests.java` | Pure-JVM unit tests for validation and protocol codecs |

## Behavior worth knowing

- USB adapters: CP210x, CH340/CH341, FTDI and CDC-ACM. PL2303 is not supported.
- A picked update file is copied to the shared Download folder (Android 10 and later), because `com.syu.ms` cannot read this app's private files. A `.sig` signature is only found beside a file you give by path.
- A flash needs ACC on and a supply reading of at least 125 (about 11 V) no older than 5 s. After one is sent the button stays locked until the app restarts, and polling and the thermal feed stop.
- `com.syu.ms` reports no result. Read health and version after the unit restarts.
- The app does not detect whether the car is moving; it is not an Android Automotive app and has no driving state to ask.
