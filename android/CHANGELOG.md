# OpenFYT Companion Changelog

All notable changes to the OpenFYT Companion Android app and Route B updater (`android/`).

## [Unreleased]

### Added
- **Audio & Amplifier screen:** sound explanations, audio options, profiles, line test, timeline, counters and backup.
- **Protocol parity (`OpenFytProtocol` & `UsbCanBridge`):** Added 23-bit `0xF4 02` capability names, 21/23-byte `0xF4 05` `StatusReport` decoding (`saves`, `SP`, `IPSR`, UART1 errors), 68-byte `0xF2` extended audio diagnostics, `0xF4 06`/`07` steering-key macro codec (`MacroEntry`), `0xF1 06` host vehicle state bridge, full `0xF5` (`F5 00`–`F5 09`) CAN-bus status/tap/config/filter/rule/auto-baud/loopback/frame decoders covering all 13 profiles (including `A5 5A`, `STX..ETX`, `SLCAN`, and `BinCAN-FD`; `bus_sum` `0..4`), and `UsbCanBridge` for direct SLCAN/ELM327 parsing and JSONL/CSV/candump export.
- **CAN Bus Screen (`CanBusScreen`) & FYT CAN Module (`FytServiceClient`):** Added 5th Navigation Rail tab with automated CAN-box root-cause diagnosis banner, `F5 00` live counters & DMA/TX ring high-water marks, `F5 04` protocol profile/UART/auto-ACK/flags editor, `F5 05`/`F5 06` traffic-filter & MCU signal-rule editors, `F5 08` passive auto-baud probe & `F5 09` loopback self-test, `F5 01` live decoded RX/TX tap sniffer with `0xFF` ACK latency badges and one-tap JSONL/CSV/candump export, `F5 02` bench frame injector, and optional `com.syu.ms` CAN module (`getRemoteModule(7)`) binding.
- **Route B version & variant guard (`UpdateValidator`):** Added `compareVersions()` to warn on identical-version reflashes, variant/branch mismatches, `E60` tag loss, and date downgrades.
- **Post-flash verification (`UpdaterScreen`):** Automatically verifies and reports when `com.syu.ms` announces a changed MCU version after Route B dispatch.
- **Structured Black-Box export (`BlackboxScreen`):** Displays `SP`/`IPSR`/`saves` alongside `PC`/`LR`, formats `OVERTEMP` events, and exports structured `openfyt.blackbox/1` JSON reports.
- **Background & USB reliability:** Added dedicated `SerialLink` writer thread, USB `device_filter.xml`, `BootReceiver` auto-start support, signed-update verification hook (`ReleaseKey`), and GitHub Releases checker.
- **Unit tests (`CompanionTests`):** Added assertions for 68-byte `F2`, 23-byte `F4 05`, 22-bit `F4 02`, `compareVersions()`, `F4 06`/`07` macros, `0xF5` (`F5 00`–`F5 09`) CAN status/tap/frame/error-class decoders, and `UsbCanBridge` SLCAN/ELM327/JSONL/CSV/candump codecs.

### Changed
- **NACK feedback (`MainActivity`):** Reports the exact rejected policy byte offset on `F1 FF` NACK replies.
- **Explicit mute & ergonomics:** Switched speaker mute to idempotent `0xF1 05`, wrapped RGB presets in a horizontal scroll container, and raised touch targets.
- **CAN UI accuracy:** Fixed Dashboard amber warning chip showing `"0 err"` when `canDamaged > 0` (now `"N bad"`), updated Black-Box `USART2` error label and `BUS_ERR`/`BUS_LOST`/`BUS_BAUD` decoding, expanded Policy `bus_sum` slider to `0..4`, and removed the stale PL2303 reference from `android/README.md`.

### Known issues
Found by reading the code in a CAN-box review on 2026-12-27.
- CAN screen: "Apply CAN Config" before the configuration has been read writes the screen's defaults over the stored one. Apply also forces the stuck-key time to 5 s and clears flags the screen does not show.
- CAN screen: reports "Healthy" when nothing has been received from the CAN-box.
- Dashboard: the CAN chip shows "0 errors" after a receive-ring overflow.
- Nothing in the app sends the host vehicle state (`F1 06`).

## [companion-v0.2.0] - 2026-12-26

### Added & Changed
- Redesigned OpenFYT Companion with Google Material 3 Automotive UI (Dashboard, Policy, Black-Box, and Route B Updater screens).
- Added USB-UART bridge support (CP210x, CH340/CH341, FTDI, CDC-ACM) and background `ThermalFeedService` (`0xF1 02`).
- Completed initial `0xF0`–`0xF4` protocol parity and Route B pre-flight `UpdateValidator`.
