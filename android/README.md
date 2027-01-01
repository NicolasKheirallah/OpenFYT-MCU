# OpenFYT Companion and Route B Updater

`OpenFYT Companion` (`org.openfyt.companion`) is a standalone, zero-Gradle Android head-unit application for FYT UIS7870 (`L7870`) devices with a dark interface based on **Material 3** (Google Blue tonal palette, driver-side Navigation Rail, Material Fade-Through transitions, tactile 52dp steppers, haptic feedback, and edge-to-edge `WindowInsets`). It pairs live `0xF0`–`0xF6` OpenFYT telemetry, policy, and CAN-bus control with a guarded Route B MCU updater that talks to FYT's `com.syu.ms` service.

> **Warning: this app can flash the MCU.** Flashing is at your own risk and can leave the head unit unusable. The app's checks lower the risk but do not prove that an image suits your board. Use it only on the [listed hardware](../docs/user-guide.md#supported-hardware), and keep a stock recovery USB stick for your exact unit. Read all the [warnings](../README.md#warnings-read-before-flashing), including the one about video while driving.
>
> OpenFYT Companion is an independent hobby project. It is not certified, and not affiliated with or approved by FYT or Google.

**Download:** Get the latest APK from [GitHub Releases](https://github.com/NicolasKheirallah/OpenFYT-MCU/releases).

## Screenshots

These images predate the Power, Audio and Stock MCU screens and the removal of the estimated voltage.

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

- **MCU Dashboard:** Glanceable 2×2 telemetry grid (Power & Uptime with reset cause and stack headroom, Thermal & Fan, Supply & Inputs with raw ADC counts and a separate calibrated F6 reading when available, and CAN/UART2 bus stats), stateful Material 3 controls for Speaker Output (with decoded `mute_reason`), External Amplifier, Antenna Power (`ANT`), Manual Fan (`0x7C`), and Key-Beep buzzer, a 2-second live auto-poll toggle, a bench keep-alive (`01 AA 60`) toggle, a background foreground-service SoC thermal feeder (`0xF1 02`), and a collapsible raw ADC/GPIO/Health/FYT diagnostics drawer with one-tap report copy.
- **Policy Tuning (`0xF1`):** Reads, edits, validates, reverts, applies (with safe coupled-threshold write ordering), and resets (`0xF4 01`) all 24 OpenFYT policy fields (including `mute_lead_ds` at offset `6`) organized into 5 Material 3 FilterChip categories (`Power & Sleep`, `Thermal & Fan`, `Audio & Amp`, `Display & RGB`, `Steering & Bus`) with 52dp automotive sliders/steppers, live labeled Day/Night button RGB preview swatches, OEM presets, dirty-state tracking, and a confirmed reset to defaults.
- **CAN Bus (`0xF5`):** Automated CAN-box root-cause diagnosis banner, `F5 00` live counters and DMA/ring high-water marks, `F5 04` protocol profile (13 profiles incl. `A5 5A`, `STX..ETX`, `SLCAN`, `BinCAN-FD`) / UART mode / auto-ACK / flags editor, `F5 05`/`F5 06` traffic filter & MCU signal rule editors, `F5 08` passive auto-baud probe & `F5 09` loopback self-test, `F5 01` live decoded RX/TX frame sniffer with `0xFF` ACK latency badges and one-tap JSONL/CSV/candump export, `F5 02` bench frame injector, optional `com.syu.ms` CAN module binding, and `UsbCanBridge` SLCAN/ELM327 codec. Safe 0x67 configuration is 1200–921600. The raw stock 0x67 helper deliberately accepts 0–0xFFFFFF for bench work: on OpenFYT zero is echoed but programs 38400, while implausible values can break CAN-box RX until reset.
- **Stock MCU:** Needs the USB-UART link. Steering-wheel key learning and modes (`01 10 00`–`02`, `50`/`51`, `35`, `32`), panel key learning and table read (`C1`–`C5`), infrared (`01 09`, `76`/`77`, `E6`), clock sync (`0D`), the PC13 schedule (`96`/`97`, `06 23`–`26`), camera and PC13 on request (`C4`–`C7`), and the options in `0A`, `0C`, `42`/`43`, `7E` and `7F`. Key modes accept raw bytes 0–255 for keys 1–17; key 0 is always forced to mode 2. A real full-state `0x33` announce treats omitted modes ≥ 7 as known-high, while self-generated `0x32` echoes and timed-out reads cannot mark the other 17 keys known. Repeated **Read Full State** requests retain the last snapshot, follow stock's about-10-second `b91` cooldown and report queue admission only as queued. `0D` validates fields client-side only. The status banner shows PF6/PF7 reports and the last C7/C6 panel-light state without duplicating indicator text. AA63/AA90 first queue their bench opcode, then perform bounded, paced `01 00 00` retries only in PWR_RUN and keep every gated `01 00`/`01 10`/`01 09` control guarded until a complete state is verified. `0x32`, `0x35`, C1/C2/C5 and E6 are labeled as ungated. AA90 resets working RAM settings to defaults and schedules a save; it does not reload flash or EEPROM. `7F 0` means the active profile's RAP limit while ACC is on, or about 1.5 seconds if ACC is already off.
- **Audio & Amplifier (`0xF4 09`–`0C`):** Says in words what keeps the sound off (including host silence `audio_flags` bit 3 and the source-change PA13 timer), edits the audio options (short mute on a source change, amplifier delays, mute after reverse, beeps), offers three starting points for common installations, tests each line in turn, shows the last 40 changes by the millisecond with counters, and copies or restores a backup. Only edited values are written, and each write is read back. Line-test restore derives host silence from the pre-test snapshot, restores user mute first and amplifier last, omits PA13 writes after a source change or while a non-host timer must finish, and verifies the result with fresh F2. Queue admission alone is reported as unverified.
- **Crash Black-Box (`0xF3` / `0xF4`):** Displays retained Cortex-M0 fault `PC` and `LR`, `USART2` bus error count (`ORE`/`FE`/`NE`), host `USART1` error/reset/save-failure status, all 25 decoded firmware capability chips (`0xF4 02`), including the DSP readiness gate bit 24, two-step bench trial confirmation (`0xF4 04`), raw settings hex dump (`0xF4 08`), a hairline-divided 24-entry lifecycle event timeline (including `AMP`, `MUTE`, decoded `BUS_ERR` classes, `BUS_LOST`, `BUS_BAUD`, `BUS_DROP`, and `BUS_BAD` events) with humanized units, and one-tap log copy.
- **Route B Updater:** Stepped two-column safety workflow with live vehicle/service readiness checks (`com.syu.ms`, ACC, and supply voltage gating, with stale telemetry locking the flash button), 5-point `Stm32ud.bin` pre-flight verification, publisher signature verification when a release key is embedded, `SHA-256` fingerprint, mandatory variant-warning acknowledgment, and a locked `FLASH MCU` confirmation dialog. Structural validity is separate from the platform policy: a valid L6315 image is shown as unsupported and cannot enter Route B, which remains L7870-only.
- **Optional USB-UART bench mode:** Android USB permission prompt, hot-plug attach/detach handling, and `115200 8N1` initialization for CP210x, CH340/CH341, FTDI, and CDC-ACM adapters.

## Intelligent Power Management

Select **Power** on the rail or tap the power reading on Dashboard. Black-Box links to Event History. Overview shows F6 and policy versions, supported features, the last confirmed sample time and MCU timers. Older firmware can still use **Policy → F1 Power & Sleep**. No profile is selected automatically.

- **Power Profiles** previews changes before sending a preset request. Stock is the all-zero default. **Both selecting Stock and Restore Stock erase calibration and voltage limits.** Economy uses immediate deep sleep. Balanced uses adaptive sleep. Fast Resume extends standby. Measure actual standby current first. Custom keeps the existing settings.
- **Sleep & Wake** controls accessory retention, suspend timeout, sleep mode, parking limit, sampling and wake protection. Nonzero accessory seconds enable retained display and audio. Zero uses F1 grace without retained audio. If the Raise box already holds ACC, select Vehicle retains ACC. Recheck this after switching presets. Driver door status can come from the F1 bridge or a configured CAN rule. A clear bit cannot prove a door signal exists. No Saab mapping is assumed.
- **Battery Protection** shows ADC diagnostics and an Android session chart with up to 7,200 readings. Gaps include missed samples, suspension and disconnects. Short crank events may only appear in MCU statistics. The firmware trend is a direction derived from filtered ADC counts. It does not measure charge or current. Tap a threshold title for exact mV entry. Set both limits together, or zero both for F1 cutoffs. For hysteresis above 35 counts, read F1 policy first so the app can validate the combined cutoff.
- **Engine Starting** shows crank measurements and F6 timing. Ride-through uses F6 crank duration, then F6 low debounce, then F1 crank duration, then 500 ms. F1 owns instant mute. Firmware cannot sustain a physical brownout.
- **Diagnostics** and **Event History** export MCU counters or up to eight uptime-based events via the document picker in CSV or JSON. MCU counters can reset. The parked counter advances in sleep and deep sleep. These exports do not include the local chart.

### Editing and calibration

Use a parked vehicle with a verified stationary bridge signal. A fresh F5 00 status reporting motion blocks changes. On CAN-less builds, a stationary F1 06 host bridge plus fresh F6 04 (ACC on, door closed) and F6 0C also proves the vehicle stationary. When a fresh F5 status exists without a valid speed feed, confirmation is restricted to an isolated bench by operator declaration; the app cannot detect physical isolation. With no fresh F5 or F1 06 proof, or after the proof expires or reports motion, F6 changes are disabled; proof loss clears the stationary timestamp. The app never generates a vehicle state to unlock controls.

Edits stay in a separate draft. Review the changes, then Apply or Discard. If another writer changes the policy, discard to load the latest version. Before a change, the app rereads the policy and compares the baseline. After acknowledgement, it compares all 36 returned bytes. Verification confirms MCU memory. Confirm persistence separately after a normal restart. F6 has no request ID or compare-and-swap operation. Avoid concurrent configuration tools. If a change is unverified, refresh before deciding whether to repeat it.

For **Advanced & Calibration**, measure at the supply with an external multimeter at two distinct, stable bench levels. Enter each result in mV and capture while the displayed raw ADC agrees with F6 09. The preview fits the firmware formula `mV = clamp((adc * scale >> 8) + offset, 0, 30000)`. Confirming sends arm once, then commit or clear only after the armed reply. The MCU window is five seconds. The client times out individual requests after 1.4 seconds. It checks both policy and F6 09 read-back. Clearing also disables mV thresholds. Verify the result against the meter at an independent point before enabling protection.

### Protocol audit and verification

The shared SerialLink accepts payloads up to 300 bytes. F6 statistics use 69 bytes including the opcode, 74 with framing. The policy is little-endian and telemetry is big-endian. F6 00 has 11 bytes, although the control script tolerates 10. Its profile field is the highest ID (4), not the count. The firmware may accept individual threshold bytes via F6 02, so the editor always writes them together via F6 03. Zero fast-sleep minutes means two minutes in stock mode and a 30-minute base in other non-immediate modes. Suspend time is a current-stage budget, not an exact time until shutdown. CAN wake enable is reserved.

The Activity schedules reads on the existing polling callback. Live status and relevant timers target one second on Power. Dashboard auto-poll uses two seconds. Live readings expire after 3.5 seconds. Three failed reads suspend a command until rediscovery. No background collection or wake lock is added.

Run `bash android/build.sh` from the repository root. PowerTests exercises the codec, session and stationary proof. With a host C compiler it also passes Android frames through the N32 core and parses the real replies. No test code enters the APK.

Before deployment, follow [the bench checklist](../docs/power-bench-validation.md). Verify both target layouts and font scaling, legacy firmware fallback, interrupted writes, ACC and door behaviour, meter agreement, crank and suspend timing, wake history, cold restart persistence and measured standby current. Confirm that actual Raise behaviour matches the configured ACC source before enabling retention.

## Route B safety gates

Before `FytServiceClient.flashMcuRouteB()` sends anything over Binder:

1. `UpdateValidator` verifies the file's `0xFF` additive checksum, 50 KiB application-region/update limit (`0xC800`; 51,200 application bytes plus the trailing checksum byte), `N32G031.Page0_5K.Flash64K.FYT.` family header, Cortex-M0 stack pointer and Thumb reset vector, parsed `_53_L…_` platform, and embedded `OFCK` CRC-32 (for OpenFYT builds, identified by `OFCK` or the bounded `OpenFYT` version marker). A valid L6315 image passes structural checks but fails the separate L7870 Route B policy.
2. The UI keeps the flash button disabled until validation passes, then requires typing `FLASH MCU` in a confirmation dialog.
3. The Binder call locks main-module command `27` to fixed arguments `{3, 0, 0}` and the validated file path. Unsafe sub-commands (`0`, `1`, `2`, `4`, `5`) are never exposed or sent.
4. Keep stable power and ACC on during a write. If an attempt fails, reboot Android before retrying so the factory service clears its update state.

## ADB Telemetry & LLM Inspection

OpenFYT Companion exposes a read-only JSON/JSONL ADB interface (over USB ADB or Wi-Fi ADB `adb connect <ip>:5555`) so scripts or LLMs can inspect live MCU telemetry, analog panel/steering ADC readings, `com.syu.ms` signals, and `0xF5 01` CAN-box frames:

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

# 4. ADB control (guarded by android.permission.DUMP; never exposes flashing, injection, or MCU configuration writes)
adb shell am broadcast -n org.openfyt.companion/.AdbBridgeReceiver -a org.openfyt.companion.ADB_CMD --es cmd tap --ei mask 3
adb shell am broadcast -n org.openfyt.companion/.AdbBridgeReceiver -a org.openfyt.companion.ADB_CMD --es cmd tap_result
adb shell am broadcast -n org.openfyt.companion/.AdbBridgeReceiver -a org.openfyt.companion.ADB_CMD --es cmd refresh
adb shell am broadcast -n org.openfyt.companion/.AdbBridgeReceiver -a org.openfyt.companion.ADB_CMD --es cmd clear_tap
adb shell am broadcast -n org.openfyt.companion/.AdbBridgeReceiver -a org.openfyt.companion.ADB_CMD --es cmd export
```

The immediate `tap` and `refresh` responses describe queue admission. Refresh reports the number of admitted requests. `tap_result` returns the latest tap request on this activity, including its mask and state. USB transfer and Binder submission are intermediate states. Only a matching `F5 01` reply on the same connection confirms the mask. A missing reply times out after five seconds. The protocol has no per-request ID, so a delayed identical reply cannot be distinguished from a new reply.

`cmd export` writes `snapshot.json` and `can_tap.jsonl` into the app's private no-backup directory (`getNoBackupFilesDir()`, normally `/data/user/0/org.openfyt.companion/no_backup/`), not shared storage, and logs the absolute output paths on `OpenFYT.ADB` (`adb logcat -s OpenFYT.ADB:I`). On a non-debuggable build `adb shell` cannot read that directory directly; use the `dumpsys` snapshot/CAN modes or the `logcat` streams above for shell access. On a debuggable test build the copies can be read with:

```sh
adb shell run-as org.openfyt.companion cat no_backup/can_tap.jsonl
adb shell run-as org.openfyt.companion cat no_backup/snapshot.json
```

## Build and test

Requires JDK 21 (`JAVA_HOME`) and Android SDK platform 35 (`ANDROID_HOME`, `build-tools/35.0.1`).

```sh
./android/build.sh                              # plain developer build: refuses unsigned flashing at flash time
./android/build.sh --allow-unsigned-flash       # explicit dev flag allowing unsigned flashing
./android/build.sh --test-only                  # pure-JVM tests, no Android SDK or APK output
./android/build.sh --compile-only               # JVM tests plus Android javac, no APK output
OPENFYT_APK_OUTPUT=/tmp/OpenFYT-Companion.apk ./android/build.sh  # write the APK outside the source tree
OPENFYT_RELEASE_KEY=/path/to/public.pem bash android/build.sh --release   # signed flashing build
```

Plain builds embed no update public key: the app checks an update image for damage but does not verify its publisher signature, and it fails closed at flash time unless built with the explicit `--allow-unsigned-flash` developer flag. `--release` requires `OPENFYT_RELEASE_KEY` plus `OPENFYT_APK_KEYSTORE`, `OPENFYT_APK_KEY_ALIAS` and `OPENFYT_APK_KEYSTORE_PASS` (optionally `OPENFYT_APK_KEY_PASS`), embeds the RSA public key, verifies signatures at flash time, and rejects Android debug signing certificates; it cannot be combined with `--allow-unsigned-flash`.

`build.sh` compiles Android-independent production sources once, runs pure-JVM `PowerTests` (with the host N32 core on packaging builds when a C compiler and target sources are present) and `CompanionTests` (`java -ea`), then reuses those classes for APK packaging. The tests cover `UpdateValidator`, `OpenFytProtocol`, `UpdaterRules`, `MiniJson`, `DecoderJsonl`, `DecoderAnalysis`, `DecoderComparison`, `AdbTelemetry`, `PowerSession`, motion/GPS rules, StockMcu gate/read state, release selection and the other model helpers. `--test-only` skips the host C fixture and never writes an APK; `--compile-only` additionally compiles only the Android-dependent Java but stops before DEX packaging. When `OPENFYT_TEST_IMAGE` is set, that file must exist or the build fails; otherwise the script explicitly skips the real-image check to avoid testing a stale local build. Temporary classes stay under `android/.build` and are removed on exit. A normal script run then dexes the Android sources, signs `android/OpenFYT-Companion.apk` (or `OPENFYT_APK_OUTPUT` when set), and verifies it with `apksigner`. CI runs the plain or release signing build with the packaged `dist/mcu/Stm32ud.bin` passed through `OPENFYT_TEST_IMAGE`, and runs `android/test/release.sh` as a packaging rehearsal.

Install over ADB:

```sh
adb install -r android/OpenFYT-Companion.apk
```

## Source layout

| Files | Role |
|---|---|
| `UpdateValidator.java`, `UpdaterRules.java`, `GitHubReleaseChecker.java` | Pre-flight `Stm32ud.bin` checksum/header/vector/tag/CRC-32 validation; pure-JVM flash verification, readiness, version-warning and post-flash outcome rules; stable GitHub release checker and downloader |
| `OpenFytProtocol.java` | `88 55` framing and `0xF0`–`0xF6` command builders, decoders and policy validation |
| `MiniJson.java`, `DecoderJsonl.java` | Shared bounded pure-JVM JSON parser for OpenFYT-2E-v1 JSONL and GitHub Releases metadata (4 MiB UTF-8/30,000-line decoder bound; max nesting depth 2 for rows and 64 for the 512 KiB Releases response) |
| `DecoderStream.java`, `Decoder33.java`, `DecoderCapture.java`, `DecoderAnalysis.java`, `DecoderComparison.java` | 2E frame reassembly/validation, frame 33 decoding, recording buffer, nearest-unused pairing analysis and multi-recording confidence reports |
| `Wk2Telemetry.java`, `Wk2Vehicle.java`, `Wk2Climate.java`, `Wk2Motion.java`, `Wk2Layouts.java`, `Wk2Media.java`, `Wk2Observations.java`, `Wk2Reports.java`, `Wk2Settings.java`, `VendorFields.java` | WK2 profile 374/41 decoders, field extraction and vendor callback labels |
| `SyuDiscovery.java`, `MotionCorrelation.java`, `MotionConfidence.java`, `DashboardMotion.java`, `GpsCalibration.java`, `GpsHistory.java`, `GpsSession.java` | SYU discovery, speed/RPM correlation and confidence, saved dashboard mappings, GPS calibration/history/revalidation |
| `GuidedEvidence.java`, `TrialPlan.java`, `TrialQueue.java`, `TrialArchive.java`, `TrialSequence.java`, `TrialSummary.java`, `SessionHistory.java`, `ConfidenceTrends.java` | Guided trials, follow-up planner, persistent queue, saved-trials archive, session summaries/history and confidence trends |
| `UsbCanBridge.java` | Direct SLCAN/ELM327 CAN frame parser/encoder and JSONL/CSV/candump tap exporter |
| `FytServiceClient.java`, `SerialLink.java`, `NativeUart.java`, `PollLoop.java`, `CompanionHelpers.java` | `com.syu.ms` Binder client and signature/hash-gated Route B `cmd(27, {3, 0, 0}, path)` dispatch, shared UART/USB link, native FYT UART bridge, thermal feed loop and small shared helpers |
| `Power.java`, `PowerSession.java`, `PowerScreen.java`, `PowerChart.java` | F6 codec, policy validation and transactions, stationary-proof state machine, power settings/diagnostics/exports and accessible calibrated session chart |
| `StockMcu.java`, `StockMcuScreen.java` | Stock MCU command codec/state (raw 0–255 key modes with key 0 forced 2 and omitted-mode full-list handling, PF6/PF7 indicator decode, `0D`/`67` raw helpers, `96`/`97` persistence, AA63/AA90 bench helpers) and USB-UART steering/panel learning, IR, clock, schedule and indicator screen |
| `AudioData.java`, `AudioControl.java`, `AudioScreen.java`, `AmpTimingWizard.java`, `BuzzerPatternScheduler.java`, `ReverseDucking.java` | Audio options, timeline and counters without Android classes; audio diagnostics/options/presets/backup, line-test control, buzzer patterns and reverse focus ducking |
| `M3Tokens.java`, `M3Components.java`, `MainActivity.java` | Material 3 automotive tokens/components, navigation rail shell, lifecycle/state restoration, permission/inset handling and Snackbar host |
| `DashboardScreen.java`, `PolicyScreen.java`, `CanBusScreen.java`, `BlackboxScreen.java`, `UpdaterScreen.java`, `ThermalFeedService.java`, `ThermalReader.java`, `BootReceiver.java`, `Staging.java` | Dashboard, policy, CAN, black-box and updater screens; foreground thermal feed/reader; boot receiver; update-file staging |
| `AdbTelemetry.java`, `AdbBridgeReceiver.java` | Pure-JVM telemetry store, JSON/JSONL serializer and file exporter; `DUMP`-permissioned ADB broadcast bridge (`status`, `refresh`, `tap`, `clear_tap`, `export`) |
| `test/CompanionTests.java`, `test/PowerTests.java`, `test/power_host.c`, `test/release.sh`, `build.sh` | Pure-JVM unit/regression tests, host C cross-check fixture, packaging rehearsal script and no-Gradle build/test script |

All module files live under `src/org/openfyt/companion/`.

## Signed updates and release rehearsal

Plain developer builds without a release key skip publisher signature verification and fail closed at flash time: they refuse unsigned flashing unless built with `--allow-unsigned-flash` (explicit development flag; do not flash untrusted firmware). A `--release` build embeds the public key and refuses every unsigned or mismatched file, including stock images: restore those with a USB stick.

```sh
# Supply OPENFYT_APK_KEYSTORE_PASS through your secret manager.
# Also set OPENFYT_APK_KEY_PASS if the key password differs.
export OPENFYT_APK_KEYSTORE=/path/to/production.keystore
export OPENFYT_APK_KEY_ALIAS=production
OPENFYT_RELEASE_KEY=/path/to/public.pem bash android/build.sh --release
openssl dgst -sha256 -sign /path/to/private.pem -out Stm32ud.bin.sig Stm32ud.bin
```

Publish the `.sig` file beside its update file, with the same name plus `.sig`. The key must be RSA. Keep the private key out of the repository. `--release` fails without a public key and APK signing credentials, rejects the Android debug signing certificate, and refuses `--allow-unsigned-flash`. Immediately before the Binder transaction, `FytServiceClient.flashMcuRouteB()` re-validates the image and checks its SHA-256 and RSA signature against the embedded release key via `UpdaterRules.verifyForFlash()`.

Run `bash android/test/release.sh` from the repository root (also run in the CI companion job) to test packaging with temporary keys. The test checks debug certificate rejection, the APK signer certificate DN and the embedded update key, then removes the temporary build. The release guard recognizes the standard debug alias and certificate name. On a `companion-v*` tag the CI signing step additionally requires the `OPENFYT_EXPECTED_APK_CERT_SHA256` secret, compares the production APK certificate SHA-256 to it, and verifies the embedded release key against `OPENFYT_RELEASE_PUBLIC_KEY` before upload.

## Behavior worth knowing

- USB adapters: CP210x, CH340/CH341, FTDI and CDC-ACM. PL2303 support is experimental.

- **FYT Ready** means the Android service is available for Main callbacks and Route B. Code 34 may be empty. The app can also read a version from OpenFYT feature discovery.
- **FYT UART** appears after a verified F2 response through the internal UART. This requires OpenFYT firmware implementing the [native bridge](../docs/protocol.md#native-fyt-uart). Installing the APK alone cannot add this capability to older firmware. The updater polls F2 even when dashboard auto-poll is off.
- **UART options** lets you retry Internal FYT UART or choose USB bench adapter. USB permission prompts start only in USB mode. Use USB for the Stock MCU screen, bench heartbeat and bench confirmation. `NativeUart` rejects every `01 AA` frame (the system service owns AA56/AA60/AA55), so the Stock MCU screen's AA63/AA90 bench buttons need the USB bench adapter; the firmware implements the AA5A/5B/5C state handlers, but their host-visible effects remain unverified and they are not exposed as working Companion controls. Disconnect the SoC transmitter before driving the same UART on the bench.
- A picked file is first copied to shared storage because `com.syu.ms` cannot read Companion private files. At dispatch, `UpdaterRules.prepareForFlash()` reads that source image once, validates it and its signature, and retains the exact bytes. `Staging.stageDispatch()` writes those bytes to a fresh read-only `OpenFYT-route-b-<uuid>.bin`, syncs it to storage, re-reads/re-validates/re-hashes it, and binds that path to the retained signature/hash result. Companion never overwrites that dispatch file in place. The signature remains private (`update.sig`) for the original selected/staged image. A failed source read, stage, seal or re-validation refuses dispatch with an explicit error.
- A flash needs fresh telemetry no older than 5 s, ACC on and a supply reading of at least 125 (about 11 V). Stale telemetry, ACC off, low supply or a missing FYT service lock the flash button. Images larger than `0xC600` overwrite the one legacy settings page that survives the 4+4-to-2+2 migration; Companion blocks that file when the installed OpenFYT version is mcu-v0.6.0/0.6.1 and requires an acknowledgement for other versions. After one is sent the button stays locked until the app restarts (the dispatched lock also survives configuration changes), and polling and the thermal feed stop.
- `com.syu.ms` exposes one-way `cmd(27, {3, 0, 0})` by path and reports no completion result. The UI therefore says **queued; completion unverified**. The unique read-only path removes Companion-controlled in-place replacement between preflight and Binder admission, but a path-only consumer still opens it later. A hostile peer or storage provider that can replace shared Download contents could still create a TOCTOU race; eliminating that would require FYT IPC that accepts an FD/content handle. After an OpenFYT update the app compares the image ID and version when verified UART telemetry returns.
- GitHub updates are only offered if the release has a file for the installed branch and camera tag: `Stm32ud.bin` (NOR), `Stm32ud_E60.bin`, `Stm32ud_SHTU.bin`, `Stm32ud_SHTU_E60.bin` and so on. If the installed version is unknown, nothing is offered. Releases marked prerelease are skipped when selecting firmware and APK releases.
- The app does not detect vehicle motion on its own. F6 changes require fresh stationary proof: a fresh F5 00 status with a valid speed feed, or a stationary F1 06 host bridge report with fresh F6 04 (ACC on, door closed) and F6 0C; a fresh non-moving F5 status without a valid speed feed enables only the operator-declared isolated-bench path. Proof loss or expiry clears the stationary timestamp and disables changes. It is not an Android Automotive app and has no driving state of its own to ask.

### FYT decoder stream

On supported head units, the CAN-Box Health panel shows the number of valid
`2E` frames received from FYT module 7, update 1019, and the last decoded frame.
The companion subscribes automatically when it connects to `com.syu.ms`.
No tap or transmit command is required. An empty display can mean an idle
decoder, another framing protocol or a vendor service without this update.

Each subscription starts with an empty buffer. The companion joins split
frames, separates consecutive frames and checks the checksum before recording
each frame under code 1019 in FYT telemetry. These are decoder messages.
They stay separate from MCU tap exports and raw vehicle CAN identifiers.

#### WK2 climate and outside temperature

CAN-Box Health uses the [WK2 layout](../docs/wk2-decoder.md) once FYT
reports profile 2687350. Module 7 sends eight payload bytes for climate
(`2E 21`) and two for outside temperature (`2E 27`). Changing profiles
clears partial frames and the last readings.

Left and right temperatures are targets. LO is confirmed, while 254 and 255
display as a dash. The companion respects `persist.fyt.reversetemp=true`.
Outside temperature uses its own unit byte. Zero in the temperature byte clears
that reading. The Fahrenheit example was captured on a WK2, while Celsius
uses the vendor code formula. Values persist independently until updated or
the FYT service disconnects. The display sends no climate commands.

#### WK2 speed, RPM and steering

Frame `2E 28` carries speed and engine RPM as two unsigned little-endian
words. The Jeep G-force screen shows speed in km/h. CAN-Box Health keeps
the raw value. Check the scale against an independent speed measurement.

Frame `2E 29` carries a signed little-endian steering angle in tenths of a
degree. In the WK2 capture, left was negative and right was positive.
The display keeps the measured center offset. If traffic stops, the last
readings stay on screen until FYT disconnects.

Dashboard raw diagnostics show FYT main-module 114 and 115 as DeviceTest
voltage and current when available. Their units are unverified.

#### SYU signal discovery and motion correlation

On WK2, **Callback tables** compares [two vendor layouts](../docs/decoder-firmware.md#alternate-base-374-callback-table)
in discovery and individual capture reports. Each column gives the callback
ID and equal values / pairs. A dash means no pair. Each field retains the
latest unmatched sample and pairs it once with the opposite source within
250 ms, in either order. The same callback can test different fields under
the two layouts. Capture gaps and disconnects discard pending pairs.
Cached callbacks and constant readings can match by chance. Compare multiple
changing fields before interpreting a table. Existing trial scores and
vehicle labels still assume LiJun.

Open **SYU signal discovery** to see the last 512 readings per stream on
WK2 profile 2687350. Set baseline clears the live fit. Analyze capture
reads saved events and shows each recording separately.

The [Jeep gauges](../docs/fyt-decoder.md#factory-diagnostics-and-display-conventions)
use 227 for steering direction and 388 for ambient temperature during
race cooldown. The cooldown screen reads 0.5 °C lower than the main
climate screen because the two formulas use different offsets.

Discovery and recording reports count [frame `33` and panel `40 70`](../docs/fyt-decoder.md#frame-33-and-steering-panel-524)
separately from callbacks 195–197 and 524. WK2 units for 195–197 remain
unknown. Bit 524 highlights the steering-wheel ON icon. Base 373 uses
STEER_MAIN (172) for the same icon.

For [media and cooldown](../docs/fyt-decoder.md#wk2-callback-provenance-and-shared-indicators),
check how often 354 alone selects Car UI in frame `42` and how often the
two hood bits disagree in `59`. Compare `4C` frames with 490 callbacks
because the vendor UI can send 490 locally. Set baseline resets these
counts. They do not affect guided trial scores.

Other profiles use different labels. PA Ford variants 44–61 and 65–76
use 416 for the A/C selector. [Callback 490](../docs/fyt-decoder.md#syu-490-and-vendor-display-evidence)
reports Ford keypad status or 2026 RZC Golf warning sensitivity. WK2
keeps the raw byte. On supported base 424 profiles, frame `33` carries
average fuel consumption, average speed and total distance. Frame `38`
supplies the fuel and distance units.

The [FYT definitions](https://github.com/deviloufr-ai/Dashwheel/blob/main/unitproto/src/main/kotlin/com/openauto/unitproto/fyt/FytProtocol.kt)
associate 1031 with speed and 1032 with engine RPM. OpenFYT compares
the first integer in each callback with both words in frame `28`.

Each callback uses the nearest remaining chronological 2E 28 frame within
250 ms in either direction, independently per code. Pairing stops at gaps,
invalid rows, profile changes, disconnects and recording boundaries.
The multiplier estimates callback value divided by frame value using a
least-squares fit through zero. Error is RMS residual divided by the callback
standard deviation. A candidate needs at least six pairs, four distinct
values on each side, error at most 10% and alternative error at least 25%
or no positive alternative fit. These are exploratory thresholds. If speed
and RPM move together, compare another recording in which they vary
independently. A multiplier alone cannot establish road-speed units.

**Multi-capture confidence.** Use **Open / compare JSONL** to compare WK2
recordings. Clear the capture buffer between recordings after exporting.
A capture ID contributes at most one fit per callback. The comparison favors
the snapshot with the most pairs, then the lowest error. Files without an ID,
with gaps, invalid rows, truncation or dropped events are excluded. At least
80% of each callback's samples must pair. Ambiguous or sparse results add no
support. A well-paired, varied capture that fails both fits blocks verification.

| Score | Evidence for each callback |
| --- | --- |
| 0/3 | Insufficient evidence or conflicting mappings |
| 1/3 | One candidate, or repeat observations with inconsistent scaling |
| 2/3 | Two agreeing IDs pass the scale and prediction checks |
| 3/3 | Three or more agreeing IDs pass both checks |

The report estimates the median multiplier across IDs. The largest eligible
multiplier must be at most 1.02 times the smallest, including repeated
snapshots. Each selected fit must predict its callback within 10% normalized
error using the median of the *other* IDs. These scores describe repeatability
in the selected files. Different IDs alone cannot prove independent drives.

#### Saved motion mappings

Choose **Save mappings** in a comparison report to apply the listed 3/3
results. Use recordings from this head unit and decoder. Each saved callback
replaces its own previous mapping. Opening a report leaves existing choices
intact. Tap the motion row at the top of the dashboard to review the saved
divisors or **Forget mappings**. Clearing trial recordings does not clear
these app-private settings.

After profile 2687350 appears, the dashboard divides SYU slot 0 by the
saved multiplier and rounds to the nearest 2E 28 count. Speed stays in raw
units until a GPS scale is saved. The source appears beside each value. The newest valid callback or
direct frame wins. A callback within 250 ms after a frame is ignored if it
differs by more than both two counts and 10% of the frame value. Readings
expire after two seconds and clear on profile changes and FYT disconnects.
Only mappings and the optional GPS scale persist across restarts.

#### GPS speed calibration

On WK2 profile 2687350, open **GPS speed calibration** in CAN-Box Health.
Start while parked, grant precise location and leave the dialog open.
Collection is automatic. When parked again, select **Finish** to stop GPS
and review the two results. Leaving the app, changing profiles or losing
the FYT connection cancels the session. GPS is optional. The companion
stores no coordinates or GPS fixes in preferences or capture exports.

Each non-mock GPS fix needs speed of at least 3 m/s, reported speed
uncertainty at most 0.5 m/s and age at most two seconds. Devices without
speed accuracy reports cannot qualify. Each source independently pairs its
nearest unused reading within 400 ms. The two fits use 2E 28 speed counts
and unscaled SYU 1031 slot 0. Each needs 20 pairs and a 20 km/h span in
both alternating groups. The group scales must agree within 3% and predict
each other within 2 km/h RMS. A common unit label means the measured
multiplier is within 2% of that unit, including decimal subdivisions.

#### GPS history and multi-session confidence

**Finish** automatically saves a summary under **GPS history** in CAN-Box
Health. Review the latest 20 finished WK2 sessions without starting GPS or
granting location access. Each entry contains a session ID, completion time
and per-source pair counts and fit statistics. Canceled sessions, individual
fixes, coordinates and raw time series are excluded.

The companion scores 2E 28 and SYU 1031 independently. Each session ID
contributes at most one scale per source. Insufficient samples or a narrow
speed range add no evidence. A varied session that fails the fit blocks
verification for that source while it remains in history.

| Score | Evidence for that source |
| --- | --- |
| 0/3 | Missing, failed or conflicting evidence |
| 1/3 | One provisional fit |
| 2/3 | Two sessions pass the cross-checks |
| 3/3 | At least three sessions pass the cross-checks |

The highest multiplier must be within 3% of the lowest. For each session,
the median multiplier from all other qualifying sessions must predict GPS
speed with at most 2 km/h RMS error. Separate sessions can come from the
same drive. Check repeatability on different drives before relying on a fit.

**Save scale** applies the median 2E 28 multiplier to the WK2 dashboard.
One or two qualifying sessions allow an explicitly provisional scale.
The dashboard converts saved SYU speed mappings to frame counts first.
GPS alone cannot activate a SYU mapping. A qualifying 1031 fit that disagrees
with the saved mapping on meaning or by more than 5% on scale blocks saving.
Missing 1031 evidence still permits direct frame calibration.

**Clear history** deletes summaries and resets the scores. Saved settings
and drift pauses survive. **Forget mappings** removes the settings and
pauses while leaving session history intact.

#### GPS drift and revalidation

Finishing an opt-in GPS session automatically checks saved speed conversions.
The companion also checks retained summaries when settings are restored or
replaced. No background GPS access is needed. Open **GPS history** or tap
the dashboard motion row for the latest qualifying scale change, prediction
error and progress toward three matching sessions.

| Saved conversion | What pauses it | Dashboard fallback |
| --- | --- | --- |
| 2E 28 counts to km/h | Scale change above 3% or saved-scale RMS error above 2 km/h | Fresh raw 2E 28 counts |
| SYU 1031 speed | Scale or frame ratio change above 5%, or saved-scale RMS error above 2 km/h | Fresh 2E 28 reading |

For 1031, the expected km/h multiplier is the saved frame multiplier divided
by the SYU mapping factor. Without a saved km/h multiplier, the check needs
a qualifying frame fit from the same session. RPM mappings are unaffected.
Missing or narrow-range samples do not count. A varied session with no
reliable fit resets progress without declaring drift.

A pause keeps the original coefficients. Three subsequent qualifying
sessions matching the saved conversion restore it automatically. Reviewing
the same report adds no votes. This check tests an existing scale against
recent sessions. The separate history score evaluates a proposed replacement
across all retained sessions, so an older conflicting session can still
block a new scale after the saved one has recovered.

#### WK2 doors, parking sensors and decoder fields

CAN-Box Health shows the latest [WK2 reports](../docs/wk2-decoder.md) for variant 41.

| Frame | Display |
| --- | --- |
| `24` | Open doors, hood and tailgate. The property `persist.syu.reversefrontdoor=true` swaps the two front doors. |
| `22`, `23` | Rear and front parking sensor levels and raw bytes, left to right. |
| `30` | Decoder version text |
| `51` | Reported rear climate mode, target, fan, vents and lock. A decoder can send this even without a rear climate zone. |

For variant 41 the vendor service uses the same lookup on all four positions.
Raw values 1, 2, 3, 4, 5 and 6 map to FYT levels 0, 2, 4, 6, 8 and 9 respectively.
Every other byte, including 0 and 255, maps to the default 10. The service can
also suppress reports. These are diagnostic levels with no verified physical
distance calibration. A default reading does not establish a clear path.

Select **View 2E decoder fields** when additional frames arrive. Reopen the
snapshot to see newer values. Frame identifiers are hexadecimal. SYU update
codes, setting IDs and numeric values are decimal.

- `12` shows vendor tire pressure in front-left, front-right, rear-left, rear-right order when the unit is recognized. FFFF displays as a dash. `13` shows the vendor hybrid state.
- `49` shows drive and shift-light settings. `53` includes the Battery Charge and Battery Save flags. `57`–`59` include drive and cooldown indicators. The two hood bits share a vendor control and can disagree.
- `63` shows rear screen, remote lock and media source. These optional features may be absent.
- `10`, `11` and `20` show source requests, the audio source flag and key reports. The companion never replays these inputs.
- `14`, `15`, `16`, `18` and `1A` show radio frequency and RDS text. `19` keeps ten frequency slots separately.
- `41` shows the right and left indicator bits. `42`–`44` show CD state, track numbers, times, title, album, artist and the latest list item. `4C` shows raw SYU 490.
- `48` and `51` show rear climate fields. For callback 40, raw 0, 254 and 255 map to −2, −1 and −3 respectively.
- `17` shows amplifier and EQ settings. Fade and balance are centered at zero.
- `4D` shows signed pitch and roll. `4E` reports tire fill targets, distinct
  from measured tire pressure. `4F` shows the packed camera mode flags.
- `52` shows drivetrain and suspension settings, gauge temperatures, oil and
  boost pressures, battery voltage, air/fuel ratio and cooldown target.
- `53`–`56` cover hybrid power, engine/battery history pairs and charging.
  History units remain unknown. `57`–`59` cover drive setup, shift light
  thresholds, launch RPM, line lock and cooldown codes.
- `5A` shows gear, dyno speed, pressure, torque and power. Only this speed
  field has explicit unit bits. `60` shows current and peak G-force.
- `5D` shows built-in or OEM microphone, steering wheel A/C control and beeper.
  Code 416 shows the raw byte. The vendor identifies it as A/C mode only on other variants.
- `5F` shows the eight ambient light effects, color preset and individual
  red, green and blue intensities. The vendor sliders use 0–31.
- `40` stores the latest report for each settings sub-ID. The snapshot shows
  the decimal sub-ID, raw data bytes in hex, then SYU code=value and the
  setting name when known. Unknown sub-IDs retain raw bytes.

| Decimal setting IDs | WK2 variant 41 fields |
| --- | --- |
| 0, 1, 2, 3, 16 | Cluster theme, units, fuel saver, Trip B, hill start |
| 32, 33, 48 | Lighting, locks and entry |
| 64, 65, 80, 81 | Shutdown delays and trailer configuration |
| 96, 144, 160, 161 | Parking, comfort, assistance and camera options |
| 112 | Shared FYT panel selections 514–521 and 2026 steering-wheel ON icon highlight 524 (P3 bit 7). WK2 applicability is unverified. |
| 128 | P2 bits 7 and 6 carry 522 Max Regeneration and 523 E-Save Battery Save/Charge in the 2026 shared hybrid UI. WK2 publication is unverified. |
| 176, 192, 208, 224 | Compass, brakes, valet mode, suspension and AUX switches |

The compass point (142) is an index. The vendor calls 147 `WIN_LIST` and
also extracts side-step settings 218 and 223 from its two low bits.
Code 370 is the following byte, a [vendor brake-service message](../docs/fyt-decoder.md#brake-service-and-periodic-5c-evidence).
The last message can be stale. Use passive recordings only for 370.
Frame 5C with payload 01 matches a recurring WK2 sample. Its purpose is unknown.

Single-capture reports count exact matches and show the first different 5C frame with its event number. A [nested 5C byte](../docs/fyt-decoder.md#cross-variant-5c-check) in another frame does not count.

Panel checkboxes describe start/stop,
stability control, hill descent, parking assist, Eco, Sport, collision warning
and lane departure warning in that order. The shared vendor panel is hidden
for the Grand Cherokee profile in the inspected build.

These are last-reported preferences. A setting does not establish that the
corresponding equipment is installed or operating. Compare values with the
vehicle's own settings screen. No settings are written by this view.

The companion clears stored reports on disconnect. An open snapshot remains
a static record. This listener only reads FYT callbacks and sends no replies.

#### Compare WK2 service reports

Open **CAN-Box Health → View 2E decoder fields → Compare SYU**. The comparison
starts when module 7 code 1000 reports profile 2687350 (374/41). It compares
the latest decoded 1019 frame value with the latest direct callback for
370, 416 and 514–523. Reopen to refresh. Changing profile or disconnecting
clears the comparison. A dash means no valid sample since identification.
The service can replay cached values and suppress unchanged updates. The two
columns are asynchronous, so equality alone cannot verify a feature or a label.

#### Record and export FYT traffic

Under **CAN-Box Health → 2E + SYU**, select **Record**. Enter an optional label and press **Mark** immediately before the action.
The label stays in the field for reuse. Blank labels create numbered markers.
Record a baseline and repeat one observation at a time. Select **Stop** and
**Export JSONL**, then choose a local destination. The export snapshots
the buffer when you press Export. Recording again appends to the buffer.
**Clear** discards the in-memory history. Export before closing the activity.

The rolling buffer retains up to 2 MiB of ASCII event lines. The first JSON
object gives the format, recording state and number of evicted rows. Following
lines include sequence, wall time in milliseconds, monotonic nanoseconds,
module and profile from code 1000 (null until known). Times are companion
processing times. A disconnect resets the profile. Raw data may contain
vehicle identifiers and text. Review exports before sharing.

- `chunk` holds the original 1019 integer array, including noise and partial
  frames. A `frame` row records the complete checksum-valid hex, including
  header and checksum, after the chunk that completed it.
- Generic reports group validated frame types, marker counts and SYU callback counts by profile. They list up to 32 other profiles and 256 callback codes per profile. Unknown profiles keep their raw data.
- `wk2_layout` requires profile 2687350 and complete fields.
  Restrict WK2 analysis to profile 2687350. Compare 40 C0 P3 with 370,
  40 80 P2 bits 7 and 6 with 522 and 523, 40 70 P2 with 514–521, and
  5D P1 with 416. P0 is the first payload byte.
- `callback` holds the integer arrays for subscribed module 7 codes 1000–1003,
  370, 416 and 514–523. Check changes on both sides of a marker because
  callbacks may arrive before the corresponding frame. Missing updates do
  not rule out support. Repeated changes with a known action provide stronger
  evidence than matching initial values.

#### Analyze a WK2 capture

In CAN-Box Health choose **Analyze capture** for the current snapshot or
**Open / compare JSONL** for a saved OpenFYT-2E-v1 export. **Report → Copy report** copies the
results. Analysis runs locally and leaves the recording unchanged.

Only profile 2687350 contributes evidence. The analyzer checks complete
frame hex, length and checksum, then extracts the 12 candidate fields again.
It ignores precomputed mappings and avoids counting the 1019 chunks twice.
Each scalar callback is matched in order to the nearest unused frame value
for that code within 250 ms either side. Gaps, invalid rows, profile changes,
disconnects and recording boundaries end a matching segment.

Mark each observation and keep notes. A marker lists changes up to five
seconds later, until the next marker, when the same source has a baseline
within five seconds of the change. The summary highlights codes with two
or more changes between matching pairs and no mismatched pairs. These are
analysis heuristics. Neither agreement nor a silent callback proves what
equipment is installed. The marker timeline is capped at roughly 16,000
characters. Import limits are 4 MiB of UTF-8 JSONL, 30,000 non-empty lines
(including the header and an unterminated final line), 64 KiB of UTF-8 per line
and maximum nesting depth 2.

#### Compare labeled recordings

1. Under **CAN-Box Health**, record a baseline. Enter a short label such as
   “Door open” and press **Mark** just before the action. Use separate labels
   for opposite actions. Labels are saved in plain text, up to 64 characters.
2. Stop and export. After saving, clear the buffer before recording the next
   independent run. Stopping and restarting alone keeps the recording ID.
3. Repeat with the same spelling and case. Include an idle control if possible.
4. Choose **Open / compare JSONL** and select 2–12 files together in the
   document picker. Select one file for the single-capture report.

The report groups the same label, code and before/after frame values. Each
recording counts once per transition. The denominator counts recordings
with that label, including those without a recent baseline. SYU agreement
requires an equal callback paired to that frame in the same marker window.
Callbacks are paired separately within each file. A recording may contain
both equal and conflicting pairs. Compare control runs and other labels
before attributing a function to a field.

The optional v1 fields are `capture_id` on snapshots and `label` on markers.
Legacy exports use the first retained event time as a fallback ID, so avoid
comparing overlapping legacy files. Unlabeled observations contribute to
callback counts only. Each file retains up to 256 labels and 512 transition
patterns for comparison. Reports flag omitted patterns.

#### Guided capture

With the vehicle parked and profile 2687350 connected, open **CAN-Box Health →
Guided capture**. Export and clear earlier recordings first. Name one
reversible action in up to 40 characters. The guide sends no vehicle commands.

1. Leave controls unchanged for five seconds. Tap **Mark action** immediately
   before performing the named action.
2. Hold that state for five seconds. Tap **Mark restore** immediately before
   restoring the original state.
3. Wait five seconds for automatic analysis. Queued runs save and compare automatically.
   For manual trials, export the recording, clear it,
   then repeat with the same label. Capture a separate idle control and compare
   all three JSONL files together using **Open / compare JSONL**.

The four numbered markers use the reserved prefixes `Guide idle · `,
`Guide action · `, `Guide restore · ` and `Guide end · `. A guide measures
all 12 candidate fields. No observations means insufficient evidence.
The scores are heuristics, not probabilities.

- **SYU publication, 0–3 per code.** Zero means no direct callback. One
  means a callback was seen, two requires an equal frame/callback pair,
  and three requires matched value changes in two distinct clean recordings
  with explicit capture IDs. Legacy timestamps cannot earn the third point.
  A disagreeing pair caps the score at one. Replayed callbacks are possible.
- **Action association, 0–4 per label, code and transition.** One point
  for a change after a stable baseline, one for returning to baseline in
  every responding recording, one for matching SYU callbacks in every
  responding recording without disagreement, and one for repetition across
  recordings. Inconsistent responses across eligible trials cap the score
  at two. No qualifying changes earns zero.
- Baseline samples must span at least two seconds. Action and return windows
  last five seconds. A changing baseline or multiple action values prevent
  a positive result. Missing baseline coverage is excluded. Incomplete,
  disconnected, dropped, malformed or discontinuous trials do not earn action
  points. Earlier manual recordings still contribute to publication scores.
- If other codes always change with the candidate, vary one factor at a time
  before assigning a meaning. A high score alone cannot establish equipment support or the current physical state of the vehicle.


#### Idle controls and automatic signal isolation

In **Guided capture**, enter exactly the same action label and select
**Idle control**. Start in the same state as the action trials. Leave the
controls unchanged. Three five-second windows advance automatically, then
the recording stops and analysis opens. The control markers use the prefixes
`Control idle`, `Control hold`, `Control check` and `Control end`. Earlier
manual no-action recordings lack these markers and cannot serve as controls.

For off-queue trials, export and clear between runs. The comparison groups controls by label,
code and initial value. Each qualifying recording counts once. A code needs
baseline samples spanning at least two seconds and a frame observation in
each window. The idle line shows how many qualifying controls changed out
of the total. If any changed, the action score becomes zero for that starting
value. This flags a possible background change, without ruling out a real
response to the action.

- **Unresolved with** lists codes that changed during a responding trial
  and never stayed stable through another fully observed response. Repeat
  the action while keeping those other inputs fixed, if possible.
- **Separated from** lists codes observed to stay stable in at least one
  trial where the candidate changed. Missing frames cannot establish separation.
- **Isolated among observed codes** requires all four action points, a quiet
  matching idle control, at least one stable comparison signal and no unresolved
  peers. Otherwise the score is capped at three or lower. These checks do
  not affect the separate SYU publication score.

Only the 12 target codes are compared. Isolation within this set cannot
exclude unobserved inputs or establish what a vehicle feature does.

#### Recommended follow-up trials

**Analyze capture** and **Open / compare JSONL** show the first three suggestions
under **Recommended follow-ups**. Select **Follow-ups** to see all suggestions.
Select one or more suggestions and tap **Pin selected**. Pinned trials
stay ahead of automatic suggestions in selection-list order. Pinning an
automatic suggestion promotes the existing entry. Each entry keeps
its trial mode, action label, target codes and instructions. The queue holds
up to 64 trials. Each session starts with an explicit tap.

The planner groups identical steps across codes and checks for missing
profile data, interrupted trials, idle changes, absent controls, callback
disagreements, signals that moved together, incomplete reversals and missing
repeat observations. It uses only the files in the current analysis. Include
the previous controls and action recordings when comparing the next run.

For example, if 522 and 370 changed together, a follow-up can request a
repeat from the same raw value while 370 stays steady. Keep recording both
signals. A missing 370 frame cannot show that it stayed steady. If an idle
control also changed, investigate the background activity before collecting
a new matched set. The earlier noisy control remains evidence in any
comparison that includes it.

Use only reversible controls that are safe to operate while parked. No trial
sends vehicle commands. A recommendation describes an evidence gap and does
not establish a vehicle function or installed equipment.

#### WK2 session summaries and confidence exports

The guide summarizes each session automatically. **CAN-Box Health → Last
session** reopens the latest summary and its last available confidence report.
The summary lists completed actions, idle controls, interruptions, missing-frame
retries, individual observations, the stop reason and the queue at that time.
Changes in threshold status are relative to the session’s first comparison.
A checkpoint with an unfinished run can remain after an unexpected restart.
An interrupted run adds no completed trial. Its report may show the prior
successful comparison from that session.

Choose **Export TXT** in **Last session**, or **Report → Export confidence TXT**
in any analysis or comparison, then choose a destination. The UTF-8 report
names its source. A queued session compares up to 12 saved recordings, which
can include earlier sessions. A single off-queue guide uses its current
recording. Opening other JSONL files leaves the saved session unchanged.

For each of 370, 416 and 514–523, counts show how many distinct recording
IDs contained frames, callbacks, equal pairs, tracked changes or disagreements.
Review publication scores, labeled action responses, idle noise, unresolved
peers and recommended follow-ups alongside these counts. Shared vendor labels
are provisional. A threshold alone cannot verify equipment or name a signal.

Reports include action labels but omit raw JSONL event rows. Review labels
before sharing.

#### Guided WK2 retries

When a queued trial is interrupted, misses target frames or pauses for
review, the queue keeps the step and its recovery advice across restarts.
The next step in the session summary includes the advice. Check the listed
2E frame groups for missing targets, compare callback timing for disagreements,
or review prior baselines and idle noise for reopened thresholds.

Open **CAN-Box Health → Guided capture** with the paused step first.
Export and clear any partial recording first. **Retry baseline** starts one
fresh run with the original mode, targets and label. Supply a label if blank.
**Resume after recovery** is off by default. **Separate trial** leaves the retry
queued while you run a different action or an idle control.

For a retry with listed targets, the companion keeps the step pinned until
it analyzes the saved recording. **Last session** and the TXT report show
each target’s publication score and retry outcome. A prior high score alone
cannot clear a retry.

- Every target must meet its existing confidence thresholds in the rolling
  comparison. An action retry must also show a matched frame and callback
  change in the new recording. Codes 370, 522 and 523 require a paired,
  restored 4/4 response for the retry label.
- An idle retry needs quiet coverage in the new recording. For 370, 522 and
  523, the label and baseline must match a recorded action.
- A failed check keeps the retry paused. If another action or idle control
  is needed first, move it to the front in **Trial queue**. An interrupted
  comparison leaves the retry available after restart.

A successful retry clears the queued step. Enabling **Resume after recovery**
also allows the next eligible baseline to start after the five-second
countdown. The retry counts toward the six-run limit. Existing trend pauses
and manual action markers still apply. A general retry without target codes
uses frame coverage alone and cannot start automatic progression.

#### WK2 confidence trends

With **Auto-advance labeled trials** enabled, the guide checks trends after
each comparison. It keeps pinned work, retries and stream checks first.
Eligible labeled automatic trials can proceed ahead of targets needing
review. A group pauses if any target needs review. The queued trial remains
available for a manual restart. The guide still requires manual action and
restore markers and keeps the six-run limit.

Review is required for callback disagreements, a newly reopened threshold,
falling publication or action confidence, or a missing earlier action.
The guide also pauses when the latest session adds no new recording IDs.
Three consecutive scored sessions with fresh recording IDs and unchanged
publication, matched-change counts and selected action score trigger review
for unresolved targets with observations. Each session can include older
recordings. The trend report lists affected codes and reasons. A pause is
not a finding about installed equipment.

After two scored sessions with different recording sets, each successful
guided analysis automatically refreshes the **Auto** queue entries, including
after an off-queue guide. The report shows **trends applied**. **Compare all**
uses trends when the archive recording IDs match the latest scored session.
Otherwise it uses the archive recommendations alone. Manual imports and
opening the trend report leave the queue unchanged.

Pinned work and started retries stay first. The automatic list keeps frame
stream checks ahead of trend recommendations for disagreements, idle noise,
reopened targets and stalled responses. Those recommendations replace routine
steps for the same codes. Grouped recommendations keep the remaining codes
and their baseline instructions. Targets meeting the latest thresholds drop
out of automatic work. Trend analysis does not change confidence scores or
enable auto-advance.

Open **CAN-Box Health → Confidence trends** for a TXT export or choose
**Follow-ups → Pin selected** to queue a recommendation. Guided summaries
automatically include the trend summary and highest priority suggestion.
Pinning a trial leaves recording under your control.

The analyzer needs two scored sessions with different recording sets.
It keeps the newest occurrence of each identical set within the latest
20 sessions. Scores appear in session order. Rising and falling indicate
one direction of change, mixed indicates both, and unchanged indicates
no change. A dash means the labeled transition had no qualifying response.
The analyzer skips missing observations when calculating direction.

Overlapping sessions can reuse recordings. Switching between a single run
and the rolling archive or losing earlier recordings can change scores.
The analyzer never adds scores together. It prioritizes disagreements,
idle noise, missing responses and reopened thresholds. Codes meeting the
latest threshold receive no trend follow-up. Review the underlying reports
before interpreting a change as evidence of equipment or signal meaning.

#### Compare WK2 sessions

**CAN-Box Health → Session history** keeps the latest 20 guided sessions
in private app storage, newest first. Checkpoints update the same entry
throughout an auto-advance session. Starting session 21 replaces the oldest.
Tap an entry to review, copy or export the report. An older installation’s
last text report remains readable after upgrade.

Choose **Compare** to open the two latest sessions with scores, or select
any two scored entries. The comparison always runs from earlier to later
in session order. It uses each session’s last successful analysis. Sessions
without scores, including migrated text-only reports, stay out of the picker.
An interrupted session can retain scores from an earlier run in that session.
**Export TXT** saves the comparison. Comparing history leaves the queue,
progress and confidence scores unchanged.

- Check **shared**, **added** and **removed** recording counts before
  interpreting a change. A rolling comparison can include earlier sessions
  and lose recordings as the 12-file archive rotates. A single-run analysis
  covers only the current recording. Scores are compared side by side.
- **Newly met** and **Reopened** show changes in threshold status. Review
  publication scores, disagreements and counts of clean recordings with
  matched changes for 416 and 514–521. For 370, 522 and 523, also check
  guided scores by label and transition. A dash means no qualifying response.
  A threshold change alone cannot identify a function or verify equipment.
- **Clear history** deletes session summaries and scores while keeping raw
  recordings, progress and the queue. **Clear saved** also clears history
  when removing the recordings and automatic follow-ups.

#### Persistent WK2 trial queue and progress

In **CAN-Box Health**, open **Trial queue** to review pending work. Tap an
entry to move it to the front or remove it. **Guided capture** uses the
first entry. Supply a label if it is blank. Changing an existing label or
switching trial mode runs a separate trial and keeps the original queued.

**Auto-advance labeled trials** is optional and applies to one session of
up to six queued runs, including the first. After each save and comparison,
a five-second countdown shows the next labeled trial. Choose **Pause and
review** to open the report instead. Only the baseline starts automatically.
Action trials still wait for **Mark action** and **Mark restore**. Idle controls
run on their usual timer. The guide sends no vehicle commands.

The session stops for an empty queue, missing frames, an unlabeled or
untargeted next step, or an unchanged recommendation. A lost profile or
interrupted session cancels automatic progression. Re-enable it when ready.

**Automatic stopping thresholds** are recalculated from the saved comparison.
For 416 and 514–521, a publication score of 3/3 stops automatic repeats.
For 370, 522 and 523, the same publication evidence must accompany at least
one guided response and every observed response must score 4/4. The report
lists qualifying codes. A later disagreement or noisy control can reopen
a target. A grouped recommendation keeps its remaining targets. A pinned
trial stays queued and pauses progression if all its targets qualify.
These thresholds indicate callback agreement and reproducible associations.
They cannot establish a code’s meaning or confirm installed vehicle features.

The queue and counts are stored in private app preferences. They survive
activity recreation, restarts and clearing the capture buffer.

A finished queued trial with no dropped events saves automatically in private
storage excluded from Android backup. Saving clears the recording buffer.
The first recording opens its own report. Subsequent runs automatically
compare the latest 12 saved recordings, including idle controls and retries
with missing targets. **Follow-ups** uses that combined evidence. Each new
recording beyond 12 replaces the oldest. Export important trials first.

The first saved report and every successful saved comparison rebuild the
**Auto** entries in recommendation order. Obsolete suggestions drop out.
The report shows how many trials were kept, generated or skipped at the
64-entry limit. Pinned trials, pre-upgrade entries and started retries keep
their place. Use **Pin to front** to keep an automatic suggestion. Removing
an entry skips it until a later comparison recommends it again.

Open **Saved trials** and tap **Compare all** to refresh the queue again.
Manual analysis and imported files only offer suggestions for pinning.
Tap a saved recording to export its JSONL. **Clear saved** deletes the
archive, session history and automatic entries while preserving pinned work and progress.
Clear saved trials before switching vehicles to keep evidence separate.
If saving fails, the step stays queued and the buffer remains available for
manual export. Manual and off-queue runs still need export before clearing
or closing the activity.

- A finished trial advances the queue when every listed target appeared in
  a valid frame during the run. A general trial without listed targets needs
  at least one of the 12 monitored fields. A missing target leaves the step
  queued for retry. The timer can finish without collecting usable evidence.
- Ending early, leaving the foreground, losing the WK2 profile or dropping
  buffered events interrupts a trial. An interrupted entry stays queued and
  begins with a fresh baseline next time. The app never resumes automatically.
- **Progress** counts completed guided runs that saw each field, a change
  in that field, or a valid direct callback. Repeated samples within a run
  count once. Counts include idle controls and finished runs missing other
  targets. Interrupted runs do not increment signal counters. Imported files
  and manual recordings do not affect these totals.
- **Copy** copies counts and the 20 most recent trial summaries. **Reset
  progress** clears only the counters and history after confirmation.
  Removing a queued step leaves existing results intact.

For 370, 522 and 523, compare saved action and idle runs to isolate a
candidate function. For 416 and 514–521, check the timing and agreement of
frame changes and callbacks. Queue completion alone establishes neither the
meaning of a code nor support for the corresponding vehicle feature.

## Firmware options

Companion reads F4 02 on connection, reports omitted options and the amp start limit, and suppresses unavailable commands and controls. Power history and presets use F6 00. Older images retain the original feature-mask behavior. See [firmware profiles](../docs/firmware-profiles.md).
