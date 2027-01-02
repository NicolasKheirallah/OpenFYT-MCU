# OpenFYT Companion Changelog

All notable changes to the OpenFYT Companion Android app and Route B updater (`android/`).

## Unreleased

### Fixed
- Opening the amplifier timing wizard no longer crashes the app.
- The ready-gate retry of `01 00 00` now runs while the unit is running and is refused while cranking. It tested the wrong state number before.
- Applying CAN settings no longer lowers a liveness timeout above 120 s or a stuck-key timeout above 10 s. The sliders now cover the full firmware range.
- Fault SP, IPSR and the save count appear even when the status arrives after the log.
- Names: CAN rule target 7 is `night_panel`, wake reason 5 is Android serial, and a host prompt in the event log is no longer shown as power-cycle #0.

### Changed
- Policy limits come from one table. Tests compare it, the name tables and the CAN flags with the firmware source.
- Polled screens skip text, chips and buttons that did not change. Raw diagnostics are built only while shown or copied, and repeated CAN decoder frames use the decode cache.
- Removed unused code. Apart from the ready-gate retry and the CAN timeouts, sent frames are unchanged, and so is the ADB output.

Checked with the JVM tests and a full compile, not on a head unit.

## [companion-v0.7.0] - 2027-01-01

### Performance and build
- Replaced per-byte `String.format` calls in protocol, telemetry, CAN and updater hex rendering with the shared `Hex` helper. Existing uppercase, lowercase and spaced outputs stay byte-identical.
- The release parser uses `MiniJson`, and Route B carries one verified in-memory update/signature snapshot into staging instead of reopening the mutable path during dispatch.
- `build.sh` compiles Android-independent sources once, reuses those classes for JVM tests and APK packaging, and compiles only the Android-dependent remainder. `OPENFYT_APK_OUTPUT` can place test APKs outside the source tree.
- Fresh pure-JVM, host-core and APK signing checks pass against a current MCU image.

### Deliberately deferred
- Polling cadence, capture limits and display throttling stay unchanged. No protocol buffering or updater validation was weakened. APK asset compression, DEX obfuscation and a Gradle/R8 dependency were not added.

### Stock MCU and audio compatibility

- Flash layout and updater policy: `UpdateValidator` enforces the 50 KiB limit (`0xC800`; 51,201 bytes including checksum), recognizes OpenFYT by `OFCK` or the bounded version marker, parses `_53_L…_`, and keeps structural validity separate from platform policy. A valid L6315 image is shown as unsupported and `UpdaterScreen` refuses Route B unless the platform is L7870. Header strings stop at NUL or 0xFF. The firmware layout remains 50 KiB at `0x08002000`–`0x0800E7FF`, two settings pages at `0x0800E800`–`0x0800EBFF`, two trial pages at `0x0800EC00`–`0x0800EFFF`, and untouched stock settings at `0x0800F000`–`0x0800FFFF`; older Companion builds that impose a 48 KiB limit must be replaced before flashing.
- Stock MCU: `StockMcu` accepts key modes 0–255, forces key 0 to mode 2, distinguishes authoritative full-state `0x33` announces from self-originated `0x32` echoes, and expires pending full reads/store/stop replies instead of accepting unrelated late frames. Repeated full reads retain the last-known snapshot and respect stock's about-10-second `b91` cooldown. AA63/AA90 now use bounded, paced `01 00 00` recovery while PWR_RUN and guard all gated controls until complete state is verified; ungated `0x32`, `0x35`, C1/C2/C5 and E6 are labeled accurately. Switches remain controlled by MCU echoes after ignored/failed writes, queue admission is shown as queued rather than sent, PF6/PF7 is not duplicated, C7/C6 panel state is displayed, and AA90/`7F 0` wording matches RAM reset and profile/off-state behavior.
- Protocol: raw `0x67` remains explicitly 24-bit for bench work, while `cmdCanBaudSafe` and UI diagnosis label the usable 1200–921600 range, OpenFYT's zero-to-38400 behavior and reset-needed unsafe values. F2 `baud100` remains the legacy 16-bit value and F5 `hwBaud` is preferred where exact. `StockMcu.cmdClockRaw` sends raw six-byte clock payloads; `State.decode` still rejects short replies and tolerates unvalidated fields.
- Audio: host-silence restore now uses the pre-test target, omits PA13 after a source change or while a non-host timer must finish, and paces user mute, optional PA13, then amplifier. `AudioScreen` treats queue admission as unverified, catches transport failure, and reports restored only after matching F2. Timing text states nominal 1.91 s DVD/0.91 s other-source timers with OpenFYT tick scheduling about 50–100 ms later, and distinguishes E7's about-1-second hold.
- Route B staging: one dispatch read produces a verified in-memory snapshot. Companion creates a unique read-only shared copy, syncs and re-hashes it, binds it to the original hash/signature, and passes only that path to one-way FYT IPC. The app never overwrites staged files. Explicit staging errors abort; successful Binder admission is displayed as queued with completion unverified. Full-region optional images warn that they overwrite the old E600 recovery page, and mcu-v0.6.0/0.6.1 upgrades are hard-blocked.
- Parser: `GitHubReleaseChecker` now uses `MiniJson` with the same 64-deep/512 KiB release bound instead of carrying a duplicate parser; Decoder JSONL keeps its depth-2 limit.
- Tests: added JVM regressions for source-changed restore, pre-existing host silence, stop-on-step-2 A0, A2/A0 order, no-op/timer-preserving PA13, suffix-marker corruption, L6315 valid-versus-policy handling, immutable prepared snapshots, parser bounds, batch short-circuit, and StockMcu recovery/read timeouts.

### Audio and amplifier

- Companion audio line tests now require a fresh stationary vehicle proof, unlock each step only when observable F2 state matches (with timeout fallback), and restore previous settings with 350 ms spacing and F2 verification. Queue admission alone remains unverified. Reverse focus ducking retries with bounded backoff after another app takes focus. DSP gate diagnostics from F2 `mute_more` are explained in the audio UI.

- Single and multi-file capture reports now group raw frame types and callback counts by profile. Generic captures skip WK2 trial recommendations and confidence scoring.

- Decoder identification displays the reported version and profile without guessing vehicle fitment. Profile changes clear stale frame displays. Only a confirmed WK2 profile enables WK2 field annotations in JSONL and its guided capture button.

- Live and imported WK2 reports flag short 40 70 frames where the 2026 vendor parser can read a checksum bit as SYU 524. Only frames containing P3 contribute to decoded 524 readings.

- SYU signal discovery shows XP transfer results and available byte counts from module 14 codes 2, 0 and 1 when FYT reports updater ID 3. The companion only listens.

- SYU signal discovery now displays cached decoder version 7/1005 and optional updater ID 14/100. It identifies the expected handler for base 374 separately and clears stale values on disconnect or profile change. No update commands are sent.

### FYT decoder and WK2 diagnostics

- Compare eleven WK2 frame fields against LiJun and alternate FYT callback IDs in live discovery and individual capture reports. Keep the 12 guided targets and existing calibration unchanged.

- Companion 0.7.0 (version code 7) reads module 7 update 1019. It reassembles split `2E` frames, checks each checksum and resumes at the next valid frame after corruption. Changing profiles clears partial frames and stale readings.
- Added [WK2 readings](../docs/wk2-decoder.md) for profile 2687350, including climate, outside temperature, doors, parking levels, motion, audio, vehicle gauges and 22 settings groups. Frame `43` clears the track and both clocks when the track number is `FFFF`.
- Added raw voltage and current to dashboard diagnostics when FYT main module 0 supplies callbacks 114 and 115. Disconnecting clears the readings.
- Added steering direction (227) and race cooldown temperature (388). The Jeep G-force screen labels 369 in km/h. The companion keeps raw speed for calibration and exports 369 and 1031 separately from engine RPM (1032).
- Added read-only brake-service messages (370), Max Regeneration (522) and E-Save (523). The app keeps unknown values numeric. [Vendor labels](../docs/fyt-decoder.md#2026-lijun-cross-check) alone cannot confirm equipment on a particular WK2.
- Added panel selections 514–521 for supported base 374 profiles, including Grand Cherokee 786806 and 852342. The steering-wheel ON icon (524) clears when the frame omits P3. Base 373 uses STEER_MAIN (172).
- Added [profile-specific readings](../docs/fyt-decoder.md#syu-490-and-vendor-display-evidence) for PA Ford A/C selection (416) and keypad status (490), and 2026 RZC Golf warning sensitivity (490). WK2 keeps the raw values. Supported base 424 profiles use frame `38` for trip units. WK2 reports frame `33` as three unsigned values (195–197).

### Recording and calibration

- Added labeled JSONL recordings and comparison of up to 12 exports. Duplicate recording IDs count once. Reports distinguish frame values from direct callbacks and flag changes to the recurring `2E 5C 01 01 A1` packet. Nested `5C` selectors have separate readouts on base 334 and on base 139 except variant 7.
- Added counts for media flag 354 acting alone, conflicting hood bits 397 and 398, and frame `4C`. The vendor UI can generate 490 locally.
- Added motion correlation, optional GPS calibration and drift checks. Road speed and parking distances still need independent measurements.
- Added guided trials with separate scores for callback publication and action. The saved queue tracks retries and follow-ups. Session reports show how confidence changed across recordings.
- Tested the decoder and capture tools on the JVM. An API 33 emulator test covered a same-signer upgrade from 0.6.0, JSONL export, comparison of three synthetic recordings and text report export. Physical FYT testing is still open.

### Security and updater

- Route B flashing now re-validates the image SHA-256 and publisher RSA signature immediately before the Binder transaction (`FytServiceClient.flashMcuRouteB()` / `UpdaterRules.verifyForFlash()`). Plain builds fail closed for unsigned flashing unless built with the explicit `--allow-unsigned-flash` developer flag; `--release` requires the release public key and APK signing credentials and rejects debug certificates. Updater readiness requires fresh ACC/supply telemetry, version warnings refresh with the MCU version, and post-flash outcomes distinguish verified, unchanged, changed and unknown versions.
- Policy byte 16 bit 7 (`POLICY_HOST_PROMPT`, 0x80) is accepted by validation and preserved by policy edits and `F1 04` apply.
- Policy, audio and updater screens preserve unsaved edits, dirty state and dispatch state across Activity recreation. Lifecycle callbacks, dialogs, audio line tests and CAN guides clean up or suspend safely on stop/destroy.
- ADB telemetry clears live records, CAN config/rules/filters and FYT signal buffers on disconnect while keeping link identity and tap frames, and timestamps feature/config/rules/filters snapshot fields. ADB export writes to app-private no-backup storage. Staged updates use a unique `Stm32ud-<uuid>.bin` name in Downloads, keep the signature private, and remove stale app-owned copies.

### Controls, UI and decoding

- Decoder frame/callback pairing uses the nearest unused frame within ±250 ms in `DecoderAnalysis` and `MotionCorrelation`, fixing skipped-frame pairing; 1032 is restricted to RPM mappings in saved mappings, motion confidence and GPS checks, while saved 1031 speed/GPS pause behavior is preserved.
- `Wk2Observations` accepts signed steering callback 227 values (-32768..32767). CAN frame decoding applies policy `bus_sum` modes 0–4 with TL AA55/55AA checksum handling while 2E and CRC16 stay fixed. F2 diagnostics decode every length 19–75 with threshold flags; the F4 02 feature list covers 25 bits including the DSP readiness gate (bit 24); GitHub release checks skip prereleases.
- `DecoderJsonl`/`MiniJson` enforce the 4 MiB UTF-8, 30,000-event, 64 KiB-row and nesting/type/value bounds; malformed callback lengths, code 1019 callbacks and bad layouts count as invalid rows, with clean/dirty comparison boundaries verified.
- UI fixes include Activity guards after destroy, restored update/keepalive state, horizontally scrollable control rows, multiline labels, switch state descriptions, snackbar live-region announcements, proof/epoch-checked audio line tests with restore-on-stop, CAN stale-telemetry reset on disconnect, Stock MCU power-delay freshness checks, accessible power-chart markers, and stale-telemetry locking on the updater.
- F6 stationarity requires fresh F5 proof, or a stationary F1 06 bridge plus fresh F6 04 (ACC on, door closed) and F6 0C, with an explicit isolated-bench path when fresh F5 has no valid speed feed. Proof loss or expiry clears the stationary timestamp; stale or absent proof disables changes; negative clock deltas are rejected.

### Tests and CI

- Expanded pure-JVM regression tests for updater flash verification/readiness/outcomes, policy host-prompt bit, feature bit 24, F2 lengths and CAN checksum modes, decoder pairing and JSONL bounds, prerelease selection, motion 1032 restrictions, ADB reset/timestamps and PowerSession bench/proof guards; restored the `profileMergeAndVerification()` test call.
- `build.sh` adds `MiniJson.java` and `DecoderJsonl.java` to the test compile list (with `UpdaterRules.java`) and fails when `OPENFYT_TEST_IMAGE` is set but missing.
- CI pins all GitHub Actions to commit SHAs, verifies the LLVM repository key fingerprint before installing, records clang/lld/GCC versions, downloads the packaged `OpenFYT-MCU` artifact into `dist/mcu`, passes `dist/mcu/Stm32ud.bin` via `OPENFYT_TEST_IMAGE` to the appropriate plain or release Companion build path, and runs `android/test/release.sh` as a packaging rehearsal while keeping release publishing tag-gated with scoped `contents: write`.

### Release builds

- Release builds reject the standard Android debug alias and certificate name. The signing tools read passwords from environment variables. The release test uses temporary keys to verify the APK signer and embedded update key.

### Installation and release status

Use `adb install -r OpenFYT-Companion.apk` only on a compatible test installation with the same signer. Back up captures before switching keys or clearing app data. Plain developer builds without an update public key skip publisher signature verification and fail closed at flash time: unsigned flashing is refused unless built with the explicit `--allow-unsigned-flash` developer flag. Do not flash untrusted firmware. Release packaging requires the trusted public key and APK signing credentials.

### Connectivity

- Prefer the internal UART through FYT module 8 and verify an OpenFYT F2 reply. USB bench mode is selectable from the connection chip.
- Ignore empty FYT version callbacks and try system properties and native F4 02 discovery.
- Show USB permission, adapter setup and live diagnostic status separately. Refresh F2 during pre-flight and reconnect after USB I/O failures.
- Share the adapter between the activity and thermal service. Add CDC control interface handling and experimental PL2303 setup.

## [companion-v0.6.0] - 2026-12-29

### Added
- **Stock MCU screen (`StockMcu`, `StockMcuScreen`):** Added UI for steering and panel key learning, infrared, clock sync, the PC13 lighting schedule, and `0A`, `0C`, `7E`, and `7F` options. Saved options stay locked until a full read completes, shutdown delays above 600 s are preserved unless changed, clearing keys asks for confirmation, the steering option uses two buttons, and `7E`/`7F` settings coordinate with `F6 0C`.
- **ADB telemetry (`AdbTelemetry`, `AdbBridgeReceiver`):** Added a read-only ADB telemetry interface with JSON snapshots through `dumpsys`, live `logcat` lines, and a broadcast receiver gated by `android.permission.DUMP` (cannot flash or send CAN frames), with gated serialization and UI throttling.
- **Audio UX and control features (`AmpTimingWizard`, `BuzzerPatternScheduler`, `AudioData`, `AudioScreen`, `ReverseDucking`):** Added named mute/amplifier timing presets (`Stock`, `Gentle`, `Fast`) that only fill eight existing delay fields (unmeasured starting points, not a diagnosed fix for speaker pops), an amplifier timing wizard with live `F2` gating feedback, configurable buzzer patterns using existing `01 00 52` pulses, and reverse audio profiles (mute, focus ducking, or unchanged).
- **L6315 (`UIS7862`, `TS10`) platform safety:** Refuses to offer `L7870` firmware to other units and warns when staging an image built for another platform.
- **Expanded JVM test coverage (`CompanionTests`, `PowerTests`, `CompanionHelpers`):** Added unit tests for `StockMcu`, `AdbTelemetry`, `AudioControl` restart/conflict/write-invalidation, `PollLoop`, `ReverseDucking`, `AmpTimingWizard`, `BuzzerPatternScheduler`, `pollKey`, reconnect backoff, refcounting, and lazy telemetry.

### Changed
- **Version bumped to `0.6.0`** (`AndroidManifest.xml`, `OpenFYT-Companion.apk.idsig`).
- **Removed speculative panel-supply controls from Audio & Display UI:** `0B 05` (`PF0`/`PF1`, LCD panel AVDD) and `0B 03` (`PB4` PWM, LCD panel VCOM) were mislabeled as audio gain and display backlight; vendor service labels and matching FYT board documentation identify them as panel supply rails, not sound or brightness controls (software evidence, not board-measured). Per-source volume/EQ/balance belongs to the Android/DSP audio path, not MCU GPIO. The UI no longer exposes them as gain or backlight, and the "call" source label was updated to standby source (`01 00 1C`).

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
- **Protocol parity (`OpenFytProtocol` & `UsbCanBridge`):** Added 24-bit `0xF4 02` capability names (expanded to 25 bits with DSP readiness bit 24 in 0.7.0), 21/23-byte `0xF4 05` `StatusReport` decoding (`saves`, `SP`, `IPSR`, UART1 errors), 70-byte `0xF2` extended audio diagnostics, `0xF4 06`/`07` steering-key macro codec (`MacroEntry`), `0xF4 04`/`08` maintenance commands, `0xF1 06` host vehicle state bridge, full `0xF5` (`F5 00`–`F5 09`) CAN-bus status/tap/config/filter/rule/auto-baud/loopback/frame decoders covering all 13 profiles (including `A5 5A`, `STX..ETX`, `SLCAN`, and `BinCAN-FD`; `bus_sum` `0..4`), and `UsbCanBridge` for direct SLCAN/ELM327 parsing and JSONL/CSV/candump export.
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
