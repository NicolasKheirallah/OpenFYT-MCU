# Changelog

OpenFYT-MCU versions the N32G031 firmware and the Android Companion app independently. Component changelogs live alongside their code:

- **N32G031 MCU Firmware, Protocol & Bench Tools:** [target/n32g031/CHANGELOG.md](target/n32g031/CHANGELOG.md)
- **Android Companion & Route B Updater:** [android/CHANGELOG.md](android/CHANGELOG.md)

## Repository & Documentation

### [Unreleased]
- Synced [docs/protocol.md](docs/protocol.md) (68-byte `0xF2`, `0x003FFFFF` 22-bit feature mask, `0xF1 06` host vehicle state bridge, full `0xF5` CAN-bus extension `F5 00`–`F5 09`, `bus_sum` `0..4`, `1200..921600` bps, two-step `0xF4 04`, 23-byte `0xF4 05`, and versioning/compatibility policy), [docs/user-guide.md](docs/user-guide.md), [docs/storage.md](docs/storage.md) (228/260/348 B records), [android/README.md](android/README.md) (5-tab Companion & USB-UART list), [specifications/head-unit.md](specifications/head-unit.md), and [docs/audit/status.md](docs/audit/status.md).
- Added legacy-prototype scope banners to `specifications/{power,policy,controller,supervisor}.md` to distinguish them from the N32G031 target specs.
