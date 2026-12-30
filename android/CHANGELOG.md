# OpenFYT Companion Changelog

All notable changes to the OpenFYT Companion Android app and Route B updater (`android/`).

## Unreleased

- SYU signal discovery now displays cached decoder version 7/1005 and optional updater ID 14/100. It identifies the expected handler for base 374 separately and clears stale values on disconnect or profile change. No update commands are sent.

- Added optional main-module 114/115 raw voltage and current readings to dashboard diagnostics. Clear readings on disconnect.
- Show vendor steering direction for 227 and race-cooldown temperature for 388. Export WK2 frame candidates separately from callbacks. Document the 369 km/h label without altering calibration. Decode 416 choices only on supported PA Ford profiles.

- Show 514–521 in discovery on panel-enabled base 374 profiles, including Grand Cherokee 786806 and 852342. Clear 524 when P3 is absent. Treat track FFFF in frame 43 as unavailable and hide both clocks.

- Reject the standard Android debug alias and certificate name in release builds. Pass signing passwords through environment variables. Added a disposable-key release test that verifies the APK signer and embedded update key.

### FYT decoder and WK2 diagnostics

- Subscribe to 369 and report received values separately from frame 28. Export the two unsigned little-endian words as 369/1031 and 1032 on WK2. Added tests for byte order, profile changes and callback limits.

- Added passive WK2 subscriptions, discovery counts and JSONL analysis for 195–197 and 524. Display unsigned frame 33 values and the 2026 steering-wheel ON icon highlight. The 12 guided targets are unchanged.
- Added base 373 STEER_MAIN and selected base 374 panel displays. Decode base 424 trip readings with frame 38 units and unavailable markers. Added tests for profile isolation, short frames, unsigned ranges and export.

- Added passive module 7 subscriptions for 353, 354, 397, 398 and 490. WK2 discovery and individual JSONL reports count 354 acting alone, same-frame 397/398 disagreements and 4C frames separately from callbacks. A local vendor UI path can publish 490.
- Show the vendor Car UI condition in 42 and flag conflicting hood indicator bits in 59. Keep the 12 guided targets unchanged. Added coverage for all four bit pairs, malformed frames, profile changes, baseline reset and callback-only evidence.

- Added profile-filtered SYU 490 frame labels for PA Ford keypad messages and 2026 RZC Golf attention warning sensitivity. WK2 still shows the raw byte.
- Added vendor tire pressures, unavailable readings, hybrid operating states, E-Save flags, drive settings, bounded RPM selections, rear media and display controls. Preserve distinct cooldown bits where the vendor reuses a single indicator.
- Added JVM checks for profile exclusions, invalid checksums, numeric fallbacks, pressure scaling, bit order and limits. Standalone 5C remains an observed packet with no assigned function.

- Added read-only WK2 handling for 10, 11, 19, 20, 41–44 and 4C. Retain all ten frequency slots, separate UTF-16 title, album and artist fields, and the most recent indexed CD list entry. Preserve raw payloads for unknown selectors and malformed metadata.
- Added SYU values for rear climate, hybrid flags, driving history, charging, drive configuration, shift and launch settings. Display the vendor target sentinels independently of the formatted temperature.
- Added profile-specific nested 5C values to SYU discovery for base 334 and base 139 except variant 7. These are frame interpretations. No new vendor commands or subscriptions were added.
- Tested short payloads, byte order, Unicode, independent slots, profile changes and nested versus outer 5C in the JVM companion suite.

- Single-capture reports count exact 5C sample matches and other payloads separately, with the first differing event and frame. Tests cover nested 5C bytes in types 20, 28 and 4E, invalid checksums, empty and extended payloads, and the separate amplified profile.

- Decoded SYU 370 (40 C0 P3) as a vendor brake-service message in frame details, with the direct callback shown separately. Values 1–8 have vendor labels, zero suppresses the vendor prompt and unknown values retain their number. No brake commands were added.
- Recognize the exact recurring WK2 packet `2E 5C 01 01 A1`. Its function remains unknown. Added regression tests for changed payloads, checksum rejection and brake message values.

- Companion 0.7.0 (version code 7) reassembles module 7 update 1019 across callback boundaries, checks 2E checksums and recovers after corruption. WK2 display requires profile 2687350. Profile changes clear stale readings and partial frames.
- Added climate, outside temperature, doors, parking levels, speed, RPM, steering, text, settings and optional vehicle gauges. The [decoder matrix](../docs/wk2-decoder.md) covers the 22 settings groups and provisional 07, 12, 13, 33, 48, 49 and 63 layouts.
- Added [2026 LiJun hybrid labels](../docs/chrisuthe-analysis.md#2026-lijun-cross-check) for 522 Max Regeneration and 523 E-Save. Retained raw bits and exposed 524 separately. WK2 publication of 370, 416 and 514–524 needs vehicle evidence.
- Added live SYU change tracking, motion correlation, opt-in GPS calibration, session history and drift checks. Road speed scaling and metric parking distances remain unverified.
- Grouped advanced controls under **Recording, calibration and trials**. Record bounded JSONL with labeled markers, import up to 12 exports and compare validated frames with callbacks. Duplicate recording IDs count once.
- Added guided baseline, action, restore and idle trials with separate publication and action scores. Saved comparisons flag noise and correlated signals. A persistent queue tracks progress, recommends follow-ups and supports optional progression, pauses and guided retries. Session history and exportable reports show confidence trends and recovery outcomes.
- Verified JVM tests and an API 33 emulator upgrade from a same-key 0.6.0 debug build, JSONL export, three-file synthetic import and text report export. Physical FYT testing remains open.

### Installation and release status

Use `adb install -r OpenFYT-0.7.0-debug.apk` only on a compatible test installation with the same signer. Back up captures before switching keys or clearing app data. Debug builds without an update public key skip firmware signature verification. Do not flash with this build. Release packaging requires the trusted public key and APK signing credentials.

### Connectivity

- Prefer the internal UART through FYT module 8 and verify an OpenFYT F2 reply. USB bench mode is selectable from the connection chip.
- Ignore empty FYT version callbacks and try system properties and native F4 02 discovery.
- Show USB permission, adapter setup and live diagnostic status separately. Refresh F2 during pre-flight and reconnect after USB I/O failures.
- Share the adapter between the activity and thermal service. Add CDC control interface handling and experimental PL2303 setup.

## [companion-v0.6.0] - 2026-12-29

### Added
- **Stock MCU screen (`StockMcu`, `StockMcuScreen`):** Added UI for steering and panel key learning, infrared, clock sync, the PC13 lighting schedule, and `0A`, `0C`, `7E`, and `7F` options. Saved options stay locked until a full read completes, shutdown delays above 600 s are preserved unless changed, clearing keys asks for confirmation, the steering option uses two buttons, and `7E`/`7F` settings coordinate with `F6 0C`.
- **ADB telemetry (`AdbTelemetry`, `AdbBridgeReceiver`):** Added a read-only ADB telemetry interface with JSON snapshots through `dumpsys`, live `logcat` lines, and a broadcast receiver gated by `android.permission.DUMP` (cannot flash or send CAN frames), with gated serialization and UI throttling.
- **Audio UX and control features (`AmpTimingWizard`, `BuzzerPatternScheduler`, `AudioData`, `AudioScreen`, `ReverseDucking`):** Added anti-pop sequencing profiles (`Stock`, `Gentle`, `Fast`), an amplifier timing wizard with live `F2` gating feedback, configurable buzzer patterns using existing `01 00 52` pulses, and reverse audio profiles (mute, focus ducking, or unchanged).
- **L6315 (`UIS7862`, `TS10`) platform safety:** Refuses to offer `L7870` firmware to other units and warns when staging an image built for another platform.
- **Expanded JVM test coverage (`CompanionTests`, `PowerTests`, `CompanionHelpers`):** Added unit tests for `StockMcu`, `AdbTelemetry`, `AudioControl` restart/conflict/write-invalidation, `PollLoop`, `ReverseDucking`, `AmpTimingWizard`, `BuzzerPatternScheduler`, `pollKey`, reconnect backoff, refcounting, and lazy telemetry.

### Changed
- **Version bumped to `0.6.0`** (`AndroidManifest.xml`, `OpenFYT-Companion.apk.idsig`).
- **Removed panel-supply controls from Audio & Display UI:** `0B 05` (AVDD) and `0B 03` (VCOM) are no longer exposed as audio gain or display backlight controls, and the "call" source label was updated to standby source (`01 00 1C`).

### Fixed
- **Startup crash and Android 12–15 (`targetSdk 35`) stability:** Replaced framework `android.R.id.*` `View.setTag()` keys in `M3Components.setPillButtonEnabled()` with app-scoped `R.id.tag_orig_bg` / `tag_orig_fg` (plus a build guard in `build.sh`), switched `ThermalFeedService` to `specialUse` foreground service type, guarded `startForegroundService()` and `notify()`, added `singleTop` + `onNewIntent()` for USB attach, used typed API 33+ `Parcelable` extras, synchronized receiver registration, and added defensive guards across `FytServiceClient`, `SerialLink`, `MainActivity`, `PowerScreen`, `Staging`, and `CanBusScreen`.
- **Service, USB link, and power-polling reliability:** Added short-scope partial wakelock and truthful FGS start reporting with FYT Binder rebind (`rebindActive` restored after `closeAndRebind`); split `SerialLink.shared()` from `retain()` so refcounting reaches zero and auto-reconnect with backoff and a dedicated control queue works cleanly; keyed `MainActivity.sendPolled()` on 3 payload bytes so `F5 03 00/01/02` sub-opcodes do not collide; added bounded `F6` cooldown, `F5`-independent stationary proof, coalesced polling, `EVENT_NAMES` 20/21/22 (`EVT_CLOCK_GAP`), `Power.Timers.suspendPending()` label fix, and restart/reason diagnostics.
- **Audio control-plane reliability (`AudioControl`, `SerialLink`, `PollLoop`):** Invalidates queued USB writes on disconnect, timeout, or MCU restart (`AudioControl.isRestart`), detects host-up events clearing user mute, and enforces the GPIO-only boundary.

## [companion-v0.5.0] - 2026-12-27

### Fixed
- **Dashboard CAN tile:** it no longer shows green for a silent box or "0 err" while frames were dropped. The chip shows `No data`, `Android silent`, `TX pin off`, `Baud mismatch`, `Box silent`, `Active`, or the combined error, overflow, drop and damaged counts. It shows the real hardware baud.
- **Black box:** decodes the new `BUS_DROP` and `BUS_BAD` events; the stale "framing error counters" label on the dashboard is corrected.
- **CAN frame decode:** 16-bit-checksum `FD` frames are recognised.
- **Tests:** `CompanionTests` covers each CAN tile state and the new decoders.

### Added
- **Intelligent Power Management (`0xF6`) screen & tests (`Power`, `PowerSession`, `PowerChart`, `PowerScreen`, `PowerTests`, `power_host.c`):** Added 7th Navigation Rail tab covering `F6 00`–`F6 0C` (profiles, sleep & wake, battery protection with calibrated session chart, crank diagnostics, statistics, event history CSV/JSON export, two-step multimeter calibration, Dashboard power banner, Black-Box Event History link, and host-C + JVM tests against the real N32 core).
- **Steering-wheel macros (`0xF4 06`/`07`) & maintenance UI (`0xF4 04`/`08`):** Added macro list & slot editor on `PolicyScreen`, two-step bench trial confirmation (`F4 04`), raw settings hex dump (`F4 08`), and host `USART1`/reset/save-failure status display on `BlackboxScreen`.
- **Complete CAN Bus (`0xF5`) & Host Vehicle State (`0xF1 06`) UI parity:** Added `F5 03 01`/`02` rule & filter read-back lists, `CAN_FLAG_AUTO_BAUD` / `CAN_FLAG_WAKE_EXTI` / `stuck_key_ds` controls, Stop Auto-Baud (`F5 08 00`), full `F5 02`/`04`/`05`/`06`/`07`/`08` MCU reply feedback, `BinCAN-FD` (`AA FD` up to 64 B + CRC-8 SMBus) frame decoding & CAN-FD candump export, `F5 00` vehicle/baud-hold telemetry, and a manual/bench `F1 06` sender card on `CanBusScreen`.
- **Feature-gated trimmed builds & Dashboard polish:** `MainActivity` gates CAN, macros, audio-log, and power UI on `F4 02` feature bits (all 24 bits decoded, including bit 23 for `0xF6`), pre-validates coupled `F1` + `F6` low-voltage hysteresis, and surfaces `gainNow`/`muteMore` on `DashboardScreen`.
- **Storage state:** shows "set by the image" after the first start of firmware built with `build.py --settings`.
- **Audio & Amplifier screen:** sound explanations, audio options, profiles, line test, timeline, counters and backup.
- **Lower Android media in reverse:** Optional and off by default. While live polling is on, the app asks Android for audio focus in reverse, and the player decides whether to lower its volume, pause or do nothing. It stops when you leave the app. Not tested on a head unit.
- **Protocol parity (`OpenFytProtocol` & `UsbCanBridge`):** Added 24-bit `0xF4 02` capability names, 21/23-byte `0xF4 05` `StatusReport` decoding (`saves`, `SP`, `IPSR`, UART1 errors), 70-byte `0xF2` extended audio diagnostics, `0xF4 06`/`07` steering-key macro codec (`MacroEntry`), `0xF4 04`/`08` maintenance commands, `0xF1 06` host vehicle state bridge, full `0xF5` (`F5 00`–`F5 09`) CAN-bus status/tap/config/filter/rule/auto-baud/loopback/frame decoders covering all 13 profiles (including `A5 5A`, `STX..ETX`, `SLCAN`, and `BinCAN-FD`; `bus_sum` `0..4`), and `UsbCanBridge` for direct SLCAN/ELM327 parsing and JSONL/CSV/candump export.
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

### Fixed
Checked in the app's unit tests or by reading the code, not on a head unit.
- **CAN screen:**
  - Apply stays off until the stored configuration has been read, so the screen's defaults no longer overwrite it. The stuck-key time and the flags the screen does not show are kept.
  - Shows "No Data" instead of "Healthy" when nothing has come from the CAN-box.
- **Dashboard CAN chip:** Shows errors, overflows, drops and damaged frames together. It also reports a baud mismatch, a silent CAN-box, Android not sending, and a TX pin that is off.
- **Audio and policy writes:**
  - A switch or source gain changed elsewhere in the meantime is no longer overwritten. If the same source gain changed in both places, the app asks for a refresh.
  - A profile is built from the policy just read, not from the one on screen.
  - An incomplete USB transfer or a controller restart stops the write and is reported.
- **USB:** Unplugging the adapter during a transfer no longer raises an unhandled error. The control interface of CDC-ACM adapters is claimed and released. The background thermal service no longer opens the USB permission prompt.
- **Update file copy:** A copy that fails part-way is deleted, and stays hidden from other apps until it is complete.
- **Release checker:** Malformed or deeply nested replies and very large version numbers are handled.
- **Decoding:** Added the `BUS_DROP` and `BUS_BAD` events and `FD`/`FC` frames with a 16-bit checksum.

### Fixed
The logic has JVM tests. The Android parts were compiled but not run on a device.
- **Thermal feed (AND-001):** stopping and restarting the feed while it reads the temperature no longer crashes the app.
- **Update choice (AND-002):** a GitHub file is only offered if its branch and camera tag match the unit. An `E60` difference is reported in both directions, and two builds of one day are compared by time.
- **USB permission (AND-003):** the answer to a permission request is checked with Android, and other apps can no longer send it on Android 12 and older.
- **Signatures (SEC-001):** the downloader fetches the `.sig` file and the file picker accepts it. `build.sh --release` refuses to build without a public key. Such a build refuses unsigned files, stock images included.
- **After an update (REL-001):** the image ID from the MCU is compared with the update file, also after a restart.

### Known issues
- Automatic driving-state detection is not available on non-AAOS FYT units; `F1 06` is only sent manually from the bench card on the CAN Bus screen.

## [companion-v0.2.0] - 2026-12-26

### Added & Changed
- Redesigned OpenFYT Companion with Google Material 3 Automotive UI (Dashboard, Policy, Black-Box, and Route B Updater screens).
- Added USB-UART bridge support (CP210x, CH340/CH341, FTDI, CDC-ACM) and background `ThermalFeedService` (`0xF1 02`).
- Completed initial `0xF0`–`0xF4` protocol parity and Route B pre-flight `UpdateValidator`.
