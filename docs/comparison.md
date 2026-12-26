# OpenFYT MCU vs. Stock FYT MCU

This document compares OpenFYT MCU against standard stock FYT `L7870` (`NOR`, `SHTU`, `YIN`, `AYI`) MCU firmware for Nations `N32G031` (64 KiB flash) head units.

> OpenFYT is not certified and not affiliated with FYT. Flashing is at your own risk and can leave the unit unusable. Read the [warnings](../README.md#warnings-read-before-flashing) first.

OpenFYT is designed to work with the existing FYT Android 13 services. When every OpenFYT policy field is left at its default value, power sequencing, key reporting, brightness, gain, mute, amplifier control, IR, buzzer, fan, and CAN-box pass-through follow the stock `2026.07.21` build in the emulator comparison, except for the [deliberate differences](../specifications/head-unit.md#deliberate-differences). This has not been measured on a board. Extended capabilities are opt-in through the `0xF0`–`0xF4` command range.

## Summary matrix

| Category | Capability | Stock FYT MCU | OpenFYT MCU |
|---|---|---|---|
| **Reliability and safety** | Start-up flash integrity check | None (checks 1-byte file sum during upload only) | Full-image CRC-32 verified on every boot before driving outputs |
| | Automatic trial rollback | None | 5-minute trial on new builds (2 minutes on retry); returns to bootloader if host link fails |
| | Crash-loop protection | None | Counts consecutive faults across resets; returns to bootloader after 8 crashes |
| | Hardware recovery chord | None | Optional (`POLICY_HW_RECOVERY`): hold both panel rows during first 3 s of boot to enter bootloader |
| | Fault forensics | None | Captures stacked Cortex-M0 `PC` and `LR` on fault plus a 16-entry event black-box (`0xF3`) |
| | Flash footprint | ~43.3 KiB (`173` update blocks) | ~22.0 KiB (`89` update blocks), leaving >25 KiB free below the 48 KiB limit |
| | Multi-variant support | Separate closed binary per branch (`NOR`, `SHTU`, `YIN`, `AYI`) | Build-time `--variant` and zero-compiler `bench.py stamp-variant --match-stock` for any `L7870` branch |
| **Settings and recovery** | Settings flash isolation | Writes `0x0800F000`–`0x0800FFFF` | Writes only `0x0800E000`–`0x0800E7FF`; stock region is never modified |
| | First-boot key migration | N/A | Imports learned steering and panel keys once from `0x0800F000` read-only |
| | Power-loss write safety | Unverified | Atomic two-phase CRC-32 log pages; tested against power cuts at every flash word |
| **Power and battery** | Silent host with ignition off | Keeps power-cycling the host | Switches fully off to protect the vehicle battery |
| | Crank-dip ride-through | Fixed 0.5 s low-supply cutoff | Configurable ride-through window (`0.1 s` to `25.5 s`) and configurable ADC thresholds |
| | ACC-off suspend delay | Fixed 30 s (or one-shot `0x7F`) | Persistent user-configurable grace delay (`1 s` to `255 s`), still overridable by `0x7F` |
| **Thermal and audio** | Cooling fan (`PC15`) | Manual `0x7C` on/off only | Manual `0x7C` plus closed-loop SoC temperature hysteresis and 60 s hot-silence fail-safe |
| | Amplifier pop prevention | Fixed: amplifier off 0.1 s after the mute | Same by default. Configurable unmute lag, amplifier on/off delays, and optional mute during starter crank dips or in reverse |
| **Lighting and display** | Backlight dimming (`PB4`) | Linear PWM, immediate jump | Optional perceptual gamma curve, smooth fade transitions, and headlight night floor |
| | Button illumination (`PB5`/`PA15`/`TIM8 CH2`) | Fixed cross-fade cycle | Stock cross-fade by default, or custom RGB color with headlight night dimming |
| **Inputs and vehicle bus** | Steering keys | Short and long press, fixed tolerance | Short, long, optional double-click (`34 k 3`), and tunable ADC tolerance |
| | Infrared transmitter (`PA11`) | First code after boot lacks leading edge | Drives clean leading edge on the very first code |
| | CAN-box UART (`USART2`) | Basic RX pass-through with 6 ms batch flush | 512 B DMA RX ring that keeps running during flash writes, interrupt-driven `TXDEIE` TX ring, frame-aware blocks (`0x2E`, `0xAA 0x55`, `0x5A 0xA5`, `0xFC`-`0xFE`) that are combined when the Android link is behind, link space kept free for keys and power messages, ordered baud switching, an optional checksum filter, and full error, drop and byte counts in `0xF2` |
| **Diagnostics and tooling** | Live telemetry | None | `0xF0` health report, `0xF2` live 10-channel ADC/GPIO snapshot, `0xF4` feature query |
| | Pre-flash USB and ADB verification | Manual | Automated read-only `bench.py` checks for checksums, USB roots, ADB properties, and live `com.syu.ms` APKs |

## Design differences

### 1. Boot integrity and trial-mode safety net

Stock firmware relies on a single-byte additive checksum during upload. A corrupted flash page or an incompatible image that boots cleanly but cannot speak to Android leaves the head unit stranded until a debug probe is soldered to SWD.

OpenFYT adds three protections in software. They lower the risk but cannot recover every failure, such as a damaged bootloader or power lost during a write:

1. **Start-up CRC-32 check (`integrity.c`):** Before driving any output pins, the firmware computes a CRC-32 across its entire flash image. Three consecutive mismatches hand the unit straight back to the resident bootloader.
2. **Trial mode (`trial.c`):** Every newly flashed image starts in trial state, tracked in dedicated flash pages (`0x0800E800`–`0x0800EFFF`). Each paid time slice is committed before it elapses, so rapid power cycling cannot reset the clock. If the host does not prove a working two-way link within 5 minutes of ignition-on time (2 minutes after a prior fallback), the MCU hands control back to the resident bootloader so a stock USB stick can be flashed.
3. **Crash-streak fallback (`board.c`):** Eight consecutive unhandled faults or watchdog resets set the bootloader update flag and hand over automatically.

### 2. Non-destructive settings storage

OpenFYT never writes to the stock settings region (`0x0800F000`–`0x0800FFFF`). On first boot with an empty OpenFYT log, `import.c` reads the stock pages once and copies valid learned steering keys, panel keys, brightness, and gain settings into OpenFYT's own CRC-protected log at `0x0800E000`–`0x0800E7FF`. If you later restore stock firmware, your original settings remain intact.

### 3. Opt-in car features

Every extended feature in `Policy` (crank-dip ride-through, thermal fan control, pop-free unmute delay, gamma backlight, custom RGB, steering double-click, and hardware recovery chord) defaults to zero or `0xFF`, which turns the override off. Behavior then follows stock except for the documented differences. You can enable individual features at runtime through `0xF1` and revert all of them back to their defaults at any time with `0xF4 01`.

### 4. Deliberate behavioral improvements over stock

A small set of fixes are always active because they prevent known failure modes:

- **Battery protection when the host is silent with ignition off:** Stock continues power-cycling an unresponsive host; OpenFYT transitions to full power-off.
- **Repeated state requests (`01 00 00`):** OpenFYT always answers, so a restarted Android process receives current state immediately.
- **Clean first IR transmission:** Raises the IR line before the first mark so receivers do not miss the initial command after boot.
- **Bounded transmit queue and finite waits:** Frames that do not fit the transmit buffer are dropped whole and counted (`dropped` in `0xF0`), and any hang ends in a watchdog reset within ~5 seconds.
- **Debug port grace window:** `PA13` remains an SWD pin for the first 10 seconds after boot before any GPIO reuse.
