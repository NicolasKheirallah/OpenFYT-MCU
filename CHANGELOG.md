# Changelog

OpenFYT-MCU versions the N32G031 firmware and the Android Companion app independently. Component changelogs live alongside their code:

- **N32G031 MCU Firmware, Protocol & Bench Tools:** [target/n32g031/CHANGELOG.md](target/n32g031/CHANGELOG.md)
- **Android Companion & Route B Updater:** [android/CHANGELOG.md](android/CHANGELOG.md)

## Repository & Documentation

### Unreleased

- Traced the [CAN decoder firmware selection path](docs/decoder-firmware.md). The companion now distinguishes the profile’s updater family from FYT’s reported ID and decoder version.

- Reviewed all 23 OTA partitions and nested LiJun resources. Added passive factory voltage and current readings, Jeep gauge labels and profile-specific A/C selector values. See the [firmware review](docs/chrisuthe-analysis.md#recursive-firmware-review) for coverage and unread resources.

- Show 514–521 in discovery on panel-enabled base 374 profiles, including Grand Cherokee 786806 and 852342. Clear 524 when P3 is absent. Treat track FFFF in frame 43 as unavailable and hide both clocks.

- Reject the standard Android debug alias and certificate name in release builds. Pass signing passwords through environment variables. Added a disposable-key release test that verifies the APK signer and embedded update key.

- Verified the FYT motion callback layout in two service releases. WK2 discovery and JSONL exports now include the duplicate raw speed channel 369 alongside 1031 and RPM 1032.

- Traced frame 33 and panel callback 524 across two FYT releases. The Android companion now separates WK2 frame candidates from direct callback observations and decodes trip readings on supported base 424 profiles. See the [vendor evidence](docs/chrisuthe-analysis.md#frame-33-and-steering-panel-524).

- Traced [WK2 media routing, cooldown indicators and local SYU 490 callbacks](docs/chrisuthe-analysis.md#wk2-callback-provenance-and-shared-indicators). The companion now reports decoder frames and these callbacks separately. Standalone 5C remains unidentified.

- Identified [two profile-specific uses of SYU 490](docs/chrisuthe-analysis.md#syu-490-and-vendor-display-evidence) and added tire, hybrid, drive, media and cooldown labels. Checked both stock MCU builds for standalone 5C. Its function remains unverified.

- Added the nine remaining receive types in [Chrisuthe’s 47-type base-374 table](docs/wk2-decoder.md), including radio, CD, inputs and indicator flags. Added separate nested 5C readouts for bases 334 and 139. Physical equipment support remains unverified.

- [Compared 5C across FYT decoder variants](docs/chrisuthe-analysis.md#cross-variant-5c-check). WK2 capture reports now flag payloads that differ from the documented sample.

- Identified SYU 370 as a Jeep brake-service message and added read-only decoding. The companion also recognizes [Chrisuthe’s recurring 5C packet](docs/chrisuthe-analysis.md#brake-service-and-periodic-5c-evidence) while retaining the raw payload.

- Integrated read-only FYT module 7 decoder telemetry, motion calibration and capture comparison into [Companion 0.7.0 development builds](android/CHANGELOG.md#fyt-decoder-and-wk2-diagnostics). The MCU protocol is unchanged.
- Compared [Chrisuthe’s saved projects and two LiJun builds](docs/chrisuthe-analysis.md). The [WK2 matrix](docs/wk2-decoder.md) lists provisional layouts, shared hybrid labels for 522 and 523, and outstanding vehicle checks.

### [0.6.0] - 2026-12-29
- **Release packaging and signed CI publishing (`.github/scripts/package-mcu.sh`, `.github/workflows/test.yml`, [CONTRIBUTING.md](CONTRIBUTING.md)):** CI now packages all 16 MCU firmware variants (`L7870` and `L6315` × `NOR`, `SHTU`, `YIN`, `AYI` × `standard` and `E60`) alongside the Android Companion APK and publishes signed component releases on tags.
- **CI and build hardening:** Renamed `target/n32g031/app/features.h` to `parts.h` to fix Linux builds against glibc, pinned Clang 23 in CI, added the flash/RAM budget guard (`.github/workflows/check_flash_budget.py`), and fixed host-only CI by importing the emulator rig lazily in `audio_conformance_test.py`.
- **Power management and audio audits (`docs/audit/2026-12-28/`, `docs/audit/audio-2026-12-28/`):** Added consolidated power-management and audio engineering audits (deliverables, vendor Android evidence, and implementation/feature checkoffs) and synced [docs/power-management.md](docs/power-management.md), [docs/power-bench-validation.md](docs/power-bench-validation.md), [docs/audio-checklist.md](docs/audio-checklist.md), [docs/flash-budget.md](docs/flash-budget.md), and [docs/protocol.md](docs/protocol.md).
- **Hardware pin roles settled and L6315 documented:** Updated [specifications/head-unit.md](specifications/head-unit.md), [docs/protocol.md](docs/protocol.md), and [docs/user-guide.md](docs/user-guide.md) to reflect vendor-verified pin roles (`0B 05` PF0/PF1 = LCD AVDD, `0B 03` PB4 = LCD VCOM, PB11 = parking light, PF6/PF7 = turn signals, PC13 = illumination, PC14 = camera power; `0xF4 02` mask `0x00FFFFBF`) and document the experimental `L6315` (`UIS7862`, `TS10`) build and ADB telemetry interface.

### [0.5.0] - 2026-12-27
- Completed an engineering audit of the firmware, companion, and tools (32 findings); all code, test, and CI findings are resolved in the source (hardware and device checks remain unverified on a vehicle).
- Added the **Intelligent Power Management (IPM)** subsystem (`target/n32g031/app/power_mgr.{h,c}`): 11 logical operating states, configurable Retained Accessory Power (RAP up to 30 min with driver-door acceleration and CAN-box RAP flag), adaptive/immediate/fast-resume sleep policies with max-park cap and wake-loop protection, fixed-point supply ADC calibration (`F6 0A` maintenance mode) with EMA filtering, trend, stuck-zero fault detection, opt-in low-duty-cycle `PA1` sleep ADC sampling, extended crank protection, 408-byte backward-compatible flash persistence, `0xF6` (`F6 00`–`F6 0C`) protocol extension, `control.py power-*` commands, `scenarios/power.txt`, [docs/power-management.md](docs/power-management.md), and [docs/power-bench-validation.md](docs/power-bench-validation.md).
- Synced [docs/protocol.md](docs/protocol.md) (70-byte `0xF2`, `0x00FFFFFF` 24-bit feature mask, `0xF1 06` host vehicle state bridge, full `0xF5` CAN-bus extension `F5 00`–`F5 09`, `bus_sum` `0..4`, `1200..921600` bps, two-step `0xF4 04`, 23-byte `0xF4 05`, and versioning/compatibility policy), [docs/user-guide.md](docs/user-guide.md), [docs/storage.md](docs/storage.md) (228/260/348/412 B records), [android/README.md](android/README.md) (7-tab Companion & USB-UART list), and [specifications/head-unit.md](specifications/head-unit.md).
- Removed the pre-firmware gap review and observation plan. The older-stock-build results moved to the [stock comparison](docs/comparison.md#older-stock-builds).
- CI builds the firmware with and without each optional part before the long tests, fails if an image is over the 47 KiB limit, and lists the sizes in the job summary. See the [firmware README](target/n32g031/README.md#leave-parts-out).
- Added the [audio checklist](docs/audio-checklist.md), which tracks the 42 audio and amplifier findings and what still needs measuring on hardware.
- Added flashing, handbrake and certification warnings to the README, guides and app, and softened claims that were not tested on hardware.
- Added legacy-prototype scope banners to `specifications/{power,policy,controller,supervisor}.md` to distinguish them from the N32G031 target specs.
