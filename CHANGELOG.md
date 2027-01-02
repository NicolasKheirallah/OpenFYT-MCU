# Changelog

OpenFYT-MCU versions the N32G031 firmware and the Android Companion app independently. Component changelogs live alongside their code:

- **N32G031 MCU Firmware, Protocol & Bench Tools:** [target/n32g031/CHANGELOG.md](target/n32g031/CHANGELOG.md)
- **Android Companion & Route B Updater:** [android/CHANGELOG.md](android/CHANGELOG.md)

## Repository & Documentation

### [0.7.1] - 2027-01-02

- **MCU firmware 0.7.1** is about 1,000 bytes smaller and about 2% faster at idle, with the same features. The DSP gate and TV infrared now fit together with both compilers. See the [firmware changelog](target/n32g031/CHANGELOG.md#mcu-v071---2027-01-02).
- CI runs image builds and emulator tests in four parallel jobs, longest tests first. No check was removed. The job `virtual` is now `virtual (images)` and `virtual (1)` to `virtual (3)`.
- Measured the current sizes and option savings again, and dated the older tables. Corrected the `--without` savings, the audio packaging limit and the DSP gate note in the protocol.

### [0.7.0] - 2027-01-02

- Aligned L7870 camera reports and timed mute with the host scan. Both default builds now match stock on amplifier wake and all three cold starts. CI now caps the default image at 50,688 bytes instead of 50,176, and it fits. The DSP gate and TV infrared are off by default on every platform. Builds with either one give a size warning instead of a CI failure. See the [firmware results](target/n32g031/CHANGELOG.md#l7870-report-and-wake-timing).
- CI now measures Arm GCC builds with GCC 16.2.0 instead of Ubuntu's 13.2, whose default image was 356 bytes over the limit. Release files are still built with Clang.
- Fixed trial-mode host confirmation: the firmware sends the `01 00 00 21` prompt on each 5 s trial tick again, so a host that answers prompts can confirm a new image and the CI trial-image suite passes. See the [firmware changelog](target/n32g031/CHANGELOG.md#trial-host-confirmation).
- Improved L7870 ignition reports, audio mute sequencing, host restart, silent-host recovery and deep sleep. The [firmware changelog](target/n32g031/CHANGELOG.md#mcu-v070---2027-01-02) records the remaining stock differences and flash limits.
- Reduced flash use in the default L7870 firmware without disabling features. The final default image is 50,432 bytes with Clang and 50,336 with GCC, under the 50,688-byte limit.

**MCU firmware 0.7.0** adds experimental support for FYT L6315 on the Nations N32G031. See [OpenFYT vs. stock L6315](docs/l6315-comparison.md) for the benefits, measured behavior and remaining hardware checks.

- Fixed missed long presses on FYT L6315 with all 24 steering keys assigned at the default emulator budget. The fix and related trims took the full NOR E60 application from 50,576 to 50,548 bytes. Leaving TV infrared out by default and later trims bring the L6315 image to 50,172 bytes with Clang. See the [firmware test results](target/n32g031/CHANGELOG.md#mcu-v070---2027-01-02).

- Added 24-function steering-key learning, one-time stock settings import and ignition restart handling for experimental FYT L6315 N32G031 builds. The [compatibility guide](docs/user-guide.md#l6315-head-units-fyt-uis7862) now distinguishes FYT from Topway TS10 and documents ignition timing, fan behavior and remaining gaps. See the [firmware changelog](target/n32g031/CHANGELOG.md#mcu-v070---2027-01-02) for test coverage.

- **Performance and build work:** Companion hex rendering now uses one allocation-light formatter; update staging and release parsing keep one verified byte snapshot; Python capture/update tools stream JSONL, avoid a second update-file read and calculate CRC-32 without a joined copy. `source_time()` is cached per process. Release packaging reuses content-addressed firmware objects, Android packaging reuses pure-Java classes, and CI checks the flash-budget success marker instead of parsing the same ELF twice. The cache-using and uncached default images compare byte-for-byte, and all 24 release assets pass the existing verifier.

- L7870 now defaults to stock FYT MainServer with hardware DSP audio and amplifier cycling protection. TV infrared is opt-in with `--tv-ir`. The default image keeps the 512 bytes needed for settings migration free. The TV infrared image built with Clang does not. See the [firmware changelog](target/n32g031/CHANGELOG.md#mcu-v070---2027-01-02) and [compiler benchmarks](docs/flash-budget.md#stock-fyt-mainserver-toolchain-comparison).

- The MCU shares reply serialization, preserves mute ordering through a pin table and skips identical settings records. Physical UART, erase, PA14 and infrared timing still require board measurements.

- **Flash layout change:** application region is now `0x08002000`–`0x0800E7FF` (50 KiB; app/update limit `0xC800` = 51,200 bytes); OpenFYT settings log is 2 pages at `0x0800E800`–`0x0800EBFF`; trial log is 2 pages at `0x0800EC00`–`0x0800EFFF`; stock settings remain at `0x0800F000`–`0x0800FFFF` and are never written. Firmware, Python and Android validators reject every application larger than `0xC800`, including non-OpenFYT images. Normal release builds stay within `0xC600` (50,688 bytes) so the surviving legacy settings page at `0x0800E600` can be recovered; larger explicit settings/DSP/cycling builds are labeled and blocked for known 4+4-layout installed versions. Trial pages and legacy markers are migrated one-shot with bounded retry.

- Expanded stock 2026.07.21 compatibility with focused regressions across MCU and Companion: source-dependent host key translation (142-record table), `01 AA 63`/`01 AA 90` ready-gate recovery, stock state handlers, raw key modes, `0x67`, the unvalidated six-byte clock, PF6/PF7 state reports, persistent panel `97`, host-silence/source transitions, silent-host retry and the sleep counters. Documentation now separates verified wire behavior from internal stock-state shadowing and leaves hardware-only timing explicitly unverified.

- Traced the [0x3FC prefix word](docs/decoder-firmware.md#prefix-tail-counter) to a 24-bit byte countdown in three paired releases. The generic inspector checks both 64-byte step calls and the conditional fallback for an all-ones word. It leaves the actual length unset.

- Resolved [RP5CH004 full-port masks](docs/decoder-firmware.md#full-port-masks) in the generic inspector. The two-sample path tests GPIOB collectively, clears GPIOC and controls PA15. Three matched pairs also expose a separate [final UPDE prefix word comparison](docs/decoder-firmware.md#upde-prefix-read-boundaries) at 0x3FC.

- Added [table-driven transceiver startup](docs/decoder-firmware.md#table-driven-transceiver-startup) to generic BIN inspection. RP5CH001 and CHSS07 use PB0 status with PC13 and PA15 control on the two-sample path. The inspector rejects ambiguous multi-bit pin masks.

- Added [UPDE prefix read boundaries](docs/decoder-firmware.md#upde-prefix-read-boundaries) to paired BIN inspection. Three matched pairs show 64-byte reads at offsets 0x000 and 0x240. The inspector withholds this evidence for unmatched or standalone images.

- Added [BIN header read evidence](docs/decoder-firmware.md#bin-header-read-evidence) to the generic inspector. Four reference images confirm 20-byte build slots. Three also copy 12-byte AIAP slots, while FDSSD3 copies a 20-byte startup slot.

- Added [paired GPIO output analysis](docs/decoder-firmware.md#paired-gpio-outputs) to generic BIN reports. FDSSD3 drives the PA2/PB0 output and PB5 from one selector. Documented the software version difference between the vendor photo and the reference BIN.

- Added [PA5 output routing](docs/decoder-firmware.md#pa5-and-the-shared-output) to generic BIN inspection. The inspector expands the FDSSD3 startup record to verify the default PA2 output and traces the PA5-low override to PB0 before LIN setup.

- Added [LIN board selection](docs/decoder-firmware.md#lin-board-selection) to generic BIN reports. FDSSD3 samples PA5 low to enter USART2 LIN setup, then configures PA5 as an output and writes it high.

- Resolved [GPIO state 2](docs/decoder-firmware.md#startup-reset-classification) as the second startup check in FDSSD3. The generic BIN inspector links both PA7 samples to the diagnostic status byte and reports the power-on, wake and normal branches.

- Added [sleep and wake GPIO analysis](docs/decoder-firmware.md#sleep-and-wake-gpio-evidence) to the generic BIN inspector. The FDSSD3 sample exposes four PA15/PB4 output combinations and a PA7 low wake check in driver state 1. Reports distinguish these writes from physical PCB routing and reset status codes.

- Added [transceiver diagnostics](docs/decoder-firmware.md#transceiver-diagnostics) to generic BIN reports. Four reference applications expose reset status labels. RP5CH004 also links High, Fault-tolerant and Det... to individual CAN1 timing calls. The exact V2.00.127BYPS archive still contains only an UPDE.

- Added [nominal CAN1 timing analysis](docs/decoder-firmware.md#nominal-can1-bit-rates) to the generic BIN inspector. Four public images show 125, 83⅓ and 500 kbit/s paths. The scanner reports rates only when it recognizes both clock setup and CAN timing writes.

- Added [CAN1 and USART2 LIN evidence](docs/decoder-firmware.md#can-and-lin-peripheral-evidence) to generic decoder inspection and BIN comparison. Four public BINs show two different CAN pin pairs. One also configures 9,600 baud LIN with 11-bit break detection. Physical board compatibility remains unverified.

- Added [decoder startup labels and build-date checks](docs/decoder-firmware.md#startup-label-and-independent-build-date) to the generic BIN inspector. Candidate comparisons now report missing or ambiguous dates separately from version mismatches. Rechecked four vendor pairs and the standalone distribution ZIP.

- Added [standalone BIN comparison](docs/decoder-firmware.md#matching-a-standalone-update-to-a-bin) with separate build label, size and prefix checks. Recorded the original ZIP boundaries and the differences from four published releases. No compatible board was confirmed.

- Identified [Artery MCU comparisons and the serial setting](docs/decoder-firmware.md#artery-target-checks-and-serial-settings) in four decoder BINs. The generic scanner reports candidate AT32F413/F415 parts, flash and SRAM options, and the 38,400 baud field when referenced. Hardware compatibility stays unverified.

- Compared [four vendor BIN/UPDE pairs](docs/decoder-firmware.md#comparing-vendor-packages). The generic scanner accepts paired ZIPs and `--compare`, identifies duplicate payloads, and distinguishes matching prefixes from size estimates. Added detection of shared-handler Cortex-M vectors and readable build labels.

- Added [generic executable layout checks](docs/decoder-firmware.md#executable-and-memory-layout-checks) for ELF load segments, PE signatures and Cortex-M vector candidates. Documented the UPDE sample results and the limits of the two FYT XP handlers for hardware identification.

- Generalized [decoder image inspection](docs/decoder-firmware.md#model-evidence-and-file-layout) for single-UPDE ZIPs and raw images. The scanner derives sample offsets and uniform spans from the input without assuming a vehicle model.

- Traced a [possible false SYU 524 reading](docs/fyt-decoder.md#frame-33-and-steering-panel-524) to the checksum on short 40 70 frames. Android reports now flag the condition.

- Added a [decoder image comparison tool](prototype/tools/decoder_image.py) and documented the [XP transfer counters and file checks](docs/decoder-firmware.md#xp-transfer-observations).

- Located an unconfirmed XP-only WK2 update and documented its hashes. Added [two base 374 callback tables](docs/decoder-firmware.md#alternate-base-374-callback-table) to Android diagnostics.

- Traced the [CAN decoder firmware selection path](docs/decoder-firmware.md). The companion now distinguishes the profile’s updater family from FYT’s reported ID and decoder version.

- Added the [WK2 decoder matrix](docs/wk2-decoder.md) and [FYT protocol notes](docs/fyt-decoder.md). They list the frame layouts, differences between LiJun builds and checks that still need a vehicle.
- Added read-only module 7 diagnostics, capture comparison and motion calibration to [Companion 0.7.0](android/CHANGELOG.md#fyt-decoder-and-wk2-diagnostics). The MCU protocol is unchanged.
- Updated the [Android release checks](android/README.md#signed-updates) to reject standard debug keys and verify the APK signer and embedded update key in a test build.

### [0.6.2] - 2026-12-31
- **MCU firmware 0.6.2:** Added the optional MainServer DSP readiness gate (`--dsp-gate`), F2 DSP state diagnostics and feature bit `24`, GM61/158 heartbeat telemetry modes, and FYT temperature/fan commands. Hardened amplifier sequencing, DSP route reconciliation and expiry, supply/ADC fault shutdown and host re-arm, and optional amplifier cycling build flags. Full firmware details are in the [N32G031 changelog](target/n32g031/CHANGELOG.md#mcu-v062---2026-12-31).
- **Audio tooling and documentation:** `control.py audio-test` checks for a moving vehicle from `F5 00` unless `--bench` is used, retired gain fields are backup-only in `audio-config`, and pin-role wording now distinguishes vendor-software labels from board measurements.

### [0.6.0] - 2026-12-29
- **Release packaging and signed CI publishing (`.github/scripts/package-mcu.sh`, `.github/workflows/test.yml`, [CONTRIBUTING.md](CONTRIBUTING.md)):** CI now packages all 16 MCU firmware variants (`L7870` and `L6315` × `NOR`, `SHTU`, `YIN`, `AYI` × `standard` and `E60`) alongside the Android Companion APK and publishes signed component releases on tags.
- **CI and build hardening:** Renamed `target/n32g031/app/features.h` to `parts.h` to fix Linux builds against glibc, pinned Clang 23 in CI, added the flash/RAM budget guard (`.github/workflows/check_flash_budget.py`), and fixed host-only CI by importing the emulator rig lazily in `audio_conformance_test.py`.
- **Power management and audio audits (`docs/audit/2026-12-28/`, `docs/audit/audio-2026-12-28/`):** Added consolidated power-management and audio engineering audits (deliverables, vendor Android evidence, and implementation/feature checkoffs) and synced [docs/power-management.md](docs/power-management.md), [docs/power-bench-validation.md](docs/power-bench-validation.md), [docs/audio-checklist.md](docs/audio-checklist.md), [docs/flash-budget.md](docs/flash-budget.md), and [docs/protocol.md](docs/protocol.md).
- **Vendor-software pin labels and L6315 documented:** Updated [specifications/head-unit.md](specifications/head-unit.md), [docs/protocol.md](docs/protocol.md), and [docs/user-guide.md](docs/user-guide.md) with pin roles named from vendor software and stock emulator behavior, not board-measured wiring (`0B 05` PF0/PF1 = LCD AVDD, `0B 03` PB4 = LCD VCOM, PB11 = parking light, PF6/PF7 = active-low left/right indicator inputs reported as `01 00 17 n`, PC13 = illumination, PC14 = camera power; `0xF4 02` mask `0x00FFFFBF`), and documented the experimental `L6315` (`UIS7862`, `TS10`) build and ADB telemetry interface.

### [0.5.0] - 2026-12-27
- Completed an engineering audit of the firmware, companion, and tools (32 findings); all code, test, and CI findings are resolved in the source (hardware and device checks remain unverified on a vehicle).
- Added the **Intelligent Power Management (IPM)** subsystem (`target/n32g031/app/power_mgr.{h,c}`): 11 logical operating states, configurable Retained Accessory Power (RAP up to 30 min with driver-door acceleration and CAN-box RAP flag), adaptive/immediate/fast-resume sleep policies with max-park cap and wake-loop protection, fixed-point supply ADC calibration (`F6 0A` maintenance mode) with EMA filtering, trend, stuck-zero fault detection, opt-in low-duty-cycle `PA1` sleep ADC sampling, extended crank protection, 408-byte backward-compatible flash persistence, `0xF6` (`F6 00`–`F6 0C`) protocol extension, `control.py power-*` commands, `scenarios/power.txt`, [docs/power-management.md](docs/power-management.md), and [docs/power-bench-validation.md](docs/power-bench-validation.md).
- Synced [docs/protocol.md](docs/protocol.md) (70-byte `0xF2`, `0x00FFFFFF` 24-bit feature mask, `0xF1 06` host vehicle state bridge, full `0xF5` CAN-bus extension `F5 00`–`F5 09`, `bus_sum` `0..4`, `1200..921600` bps, two-step `0xF4 04`, 23-byte `0xF4 05`, and versioning/compatibility policy), [docs/user-guide.md](docs/user-guide.md), [docs/storage.md](docs/storage.md) (228/260/348/412 B records), [android/README.md](android/README.md) (7-tab Companion & USB-UART list), and [specifications/head-unit.md](specifications/head-unit.md).
- Removed the pre-firmware gap review and observation plan. The older-stock-build results moved to the [stock comparison](docs/comparison.md#older-stock-builds).
- CI builds the firmware with and without each optional part before the long tests, fails if an image is over the 47 KiB limit, and lists the sizes in the job summary. See the [firmware README](target/n32g031/README.md#leave-parts-out).
- Added the [audio checklist](docs/audio-checklist.md), which tracks the 42 audio and amplifier findings and what still needs measuring on hardware.
- Added flashing, handbrake and certification warnings to the README, guides and app, and softened claims that were not tested on hardware.
- Added legacy-prototype scope banners to `specifications/{power,policy,controller,supervisor}.md` to distinguish them from the N32G031 target specs.
