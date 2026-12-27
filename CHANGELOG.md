# Changelog

OpenFYT-MCU versions the N32G031 firmware and the Android Companion app independently. Component changelogs live alongside their code:

- **N32G031 MCU Firmware, Protocol & Bench Tools:** [target/n32g031/CHANGELOG.md](target/n32g031/CHANGELOG.md)
- **Android Companion & Route B Updater:** [android/CHANGELOG.md](android/CHANGELOG.md)

## Repository & Documentation

### [0.5.0] - 2026-12-27
- Completed an [engineering audit](docs/audit/engineering-audit-2026-12-27.md) of the firmware, companion, and tools (32 findings); all code, test, and CI findings are resolved in the source (hardware and device checks remain unverified on a vehicle).
- Added the **Intelligent Power Management (IPM)** subsystem (`target/n32g031/app/power_mgr.{h,c}`): 11 logical operating states, configurable Retained Accessory Power (RAP up to 30 min with driver-door acceleration and CAN-box RAP flag), adaptive/immediate/fast-resume sleep policies with max-park cap and wake-loop protection, fixed-point supply ADC calibration (`F6 0A` maintenance mode) with EMA filtering, trend, stuck-zero fault detection, opt-in low-duty-cycle `PA1` sleep ADC sampling, extended crank protection, 408-byte backward-compatible flash persistence, `0xF6` (`F6 00`–`F6 0C`) protocol extension, `control.py power-*` commands, `scenarios/power.txt`, [docs/power-management.md](docs/power-management.md), and [docs/power-bench-validation.md](docs/power-bench-validation.md).
- Synced [docs/protocol.md](docs/protocol.md) (70-byte `0xF2`, `0x00FFFFFF` 24-bit feature mask, `0xF1 06` host vehicle state bridge, full `0xF5` CAN-bus extension `F5 00`–`F5 09`, `bus_sum` `0..4`, `1200..921600` bps, two-step `0xF4 04`, 23-byte `0xF4 05`, and versioning/compatibility policy), [docs/user-guide.md](docs/user-guide.md), [docs/storage.md](docs/storage.md) (228/260/348/412 B records), [android/README.md](android/README.md) (7-tab Companion & USB-UART list), and [specifications/head-unit.md](specifications/head-unit.md).
- Removed the pre-firmware gap review and observation plan. The older-stock-build results moved to the [stock comparison](docs/comparison.md#older-stock-builds).
- CI builds the firmware with and without each optional part before the long tests, fails if an image is over the 47 KiB limit, and lists the sizes in the job summary. See the [firmware README](target/n32g031/README.md#leave-parts-out).
- Added the [audio checklist](docs/audio-checklist.md), which tracks the 42 audio and amplifier findings and what still needs measuring on hardware.
- Added flashing, handbrake and certification warnings to the README, guides and app, and softened claims that were not tested on hardware.
- Added legacy-prototype scope banners to `specifications/{power,policy,controller,supervisor}.md` to distinguish them from the N32G031 target specs.
