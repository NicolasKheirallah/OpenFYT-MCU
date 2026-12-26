# OpenFYT Companion and Route B Updater

`OpenFYT Companion` (`org.openfyt.companion`) is a standalone, zero-Gradle Android head-unit application for FYT UIS7870 (`L7870`) devices. It pairs live `0xF0`–`0xF4` OpenFYT telemetry and policy control with a guarded Route B MCU updater that talks to FYT's `com.syu.ms` service.

## Features

- **Dashboard:** Connects to `com.syu.ms` (`app.ToolkitService`) for live MCU version strings and optionally to a bench USB-UART adapter (`115200 8N1`) for `0xF0` health/trial reports and `0xF2` 10-channel ADC/GPIO/UART2 diagnostics. Includes a 5-second `/sys/class/thermal` SoC temperature feeder (`0xF1 02`) for closed-loop fan control.
- **Policy (F1):** Reads, edits, saves, and resets (`0xF4 01`) all 24 OpenFYT policy fields (crank-dip ride-through, battery ADC thresholds, ACC-off grace delay, thermal fan hysteresis, unmute lag, gamma/fade/night-floor backlight, custom RGB lighting, steering double-click and tolerance, and hardware recovery chord).
- **Black-Box (F3):** Displays the retained fault `PC` and `LR`, `USART2` error counter, 8-entry lifecycle event log, and `0xF4 02` feature bitmask.
- **Route B Updater:** Stages and validates any `Stm32ud.bin` file before allowing a write.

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
| `src/org/openfyt/companion/OpenFytProtocol.java` | `88 55` framing and `0xF0`–`0xF4` encoder/decoder |
| `src/org/openfyt/companion/FytServiceClient.java` | `com.syu.ms` Binder client and locked Route B `cmd(27, {3, 0, 0}, path)` trigger |
| `src/org/openfyt/companion/SerialLink.java` | Optional USB-UART `115200 8N1` link for direct `0xF0`–`0xF4` bench access |
| `src/org/openfyt/companion/ThermalReader.java` | Reads `/sys/class/thermal/thermal_zone*/temp` in degrees Celsius |
| `src/org/openfyt/companion/M3Tokens.java` | Material 3 automotive dark color roles, type scale, spacing, shape, and motion tokens |
| `src/org/openfyt/companion/M3Components.java` | Reusable M3 views: Navigation Rail items, segmented toggles, filter chips, 52dp steppers, switches, and Snackbar |
| `src/org/openfyt/companion/DashboardScreen.java` | 2×2 telemetry cluster, stateful audio/AMP controls, thermal feeder, and collapsible raw diagnostics |
| `src/org/openfyt/companion/PolicyScreen.java` | 5-category tactile policy editor with live Day/Night RGB preview, presets, and dirty-state tracking |
| `src/org/openfyt/companion/BlackboxScreen.java` | Retained Cortex-M0 fault registers, decoded capability chips, and lifecycle event timeline |
| `src/org/openfyt/companion/UpdaterScreen.java` | Stepped Route B updater with live vehicle/service preconditions, variant acknowledgment, and confirmation gate |
| `src/org/openfyt/companion/MainActivity.java` | Material 3 Navigation Rail shell, edge-to-edge WindowInsets, fade-through transitions, and Snackbar host |
| `test/CompanionTests.java` | Pure-JVM unit tests for validation and protocol codecs |
