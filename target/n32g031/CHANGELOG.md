# OpenFYT MCU Firmware Changelog

All notable changes to the N32G031 MCU firmware (`target/n32g031/`), host protocol (`0xF0`–`0xF5`), flash storage, emulator, and bench tools.

## [Unreleased]

### Added
- **PVD flash-write voltage gate:** Enabled N32G031 PVD (~2.7 V) in `board.c` so `flash_erase()` and `flash_program()` refuse writes during brownout.
- **68-byte `0xF2` extended audio diagnostics:** Appended bytes `58..67` (`audio_flags`, `amp_state`, `source`, `call`, `amp_remaining`, `pa13_remaining`, `pa13_cause`, `settings_state`) in `send_diag()`.
- **Expanded `0xF4 02` capability mask:** Raised to `0x007FFFFF` (bits `0..22`) covering post-v0.4 audio/safety features plus `0xF5` CAN extensions, protocol profiles/auto-ACK, `F1 06` vehicle state bridge, and MCU CAN signal rules/traffic shaping.
- **Full CAN-bus (`USART2`) protocol & hardware overhaul (`0xF5`, `0xF1 06`):**
  - **100% FYT CAN-box wire protocol coverage:** Profiles `0..12` (`Auto`, `2E`, `5A A5`, `AA 55 [L,T]/[T,L]`, `55 AA [L,T]/[T,L]`, `FD/FC/FE`, `Raw`, `SLCAN`, `A5 5A`, `STX..ETX`, and OpenFYT compact binary CAN-FD `AA FD` with CRC-8 SMBus); smart `Auto` `[L,T]`/`[T,L]` disambiguation; `bus_sum` `0..4` (`sum-1`, unchecked, `sum`, `XOR`, `~sum`); `USART2` `1200..921600` bps and `8N1`/`8E1`/`8O1`/`8N2`; `BUS_RX_SIZE` expanded to `264 B`.
  - **Silicon & transport hardening:** `bus_handler()` `RXDNE`+error ISR-storm guard (`ERRIEN` mask/re-arm), DMA CH4 `HTXF4`+`TXCF4` IRQ (`dma_bus_handler`, IRQ 10) monotonic multi-wrap overflow tracking, `USART1` `IDLEIEN` (`host_handler`, IRQ 16) low-latency WFI wakeup, zero-copy single-ring `bus_tx` (reclaiming 64 B SRAM), atomic `UART1` status clear, 4-slot `0x67` baud queue, 15 ms tick-based `PA14` `TXC` wait, Hi-Z `PA14`/`PA15` dark-sleep hygiene (with `CAN_FLAG_PA14_LOW_SLEEP` opt-in), `PWR_ASK`..`PWR_SUSPEND` bidirectional ACK forwarding, DMA HWM tracking, early SWD-window TX discard accounting, and stack-local cold-start `Settings` load.
  - **MCU-side CAN intelligence:** Immediate & fallback `0xFF` Auto-ACK with host dedup, 8-slot traffic-shaping filters (`priority`/`dedup`/`drop`), 6-slot MCU CAN signal & SWC macro rules (cold-boot reverse, illum, handbrake, RAP door, SWC macros, boot-time PDC buzzer), liveness watchdog (`EVT_BUS_LOST`), stuck-key guard, `PA15` `EXTI15` wake-on-CAN (`CAN_FLAG_WAKE_EXTI`), passive auto-baud probe (`F5 08`, `EVT_BUS_BAUD`), hardware loopback self-test (`F5 09`), non-intrusive RX/TX tap (`F5 01`), bench injector (`F5 02`), 55-byte `F5 00` status, `EVT_BUS_ERR` 2-bit class encoding, and `F1 06` host vehicle state bridge with vehicle-in-motion bootloader interlock.
  - **Backwards-compatible flash storage:** Added 348 B `Settings` record (`CanConfig` appended after macros) alongside 228 B and 260 B formats in `store.c`.
  - **CLI, bench & emulator upgrades:** Added `can-*` commands (including `can-loopback`, `can-filter`, `can-rule`, `can-replay`) and full protocol decoders to `control.py`; added `0xE9` CAN analysis and timestamped `0xFF` ACK RTT latency stats (`min`/`median`/`max`/`p99`) to `bench.py`; modeled `RXDNE` hold, peer-baud `FE`, `HTXF4`/DMA IRQ 10, `USART1` IDLE IRQ 16, and `VirtualCanBox` (100 ms ACK timeout / 4× retries) in `machine.py`; added `scenarios/can.txt` and expanded `core_test.c`, `bus_test.py`, `control_test.py`, and `bench_test.py`.
- **Flash wear telemetry:** Added `saves` counter in `Core`, appended to `0xF4 05` status replies (23 bytes total).
- **Extended protocol & features:** Atomic whole-policy write (`0xF1 04`), explicit idempotent user mute (`0xF1 05`), explicit `F1 FF` NACK replies, steering-wheel key macros (`0xF4 06`/`07`), raw settings readout (`0xF4 08`), wide 32-bit uptime black-box (`0xF3 02`), `EVT_OVERTEMP`, host UART1 error counters, fault `IPSR`/`SP` capture, and `ILL` Schmitt hysteresis.
- **Bench tooling & emulator fidelity:** Modeled `PWR` PVD and configurable flash-erase latency (`erase_ms`) in `machine.py`; added `--jsonl <file>` structured capture logging to `control.py`; added `size_budget` (40 KiB soft / 48 KiB hard), `pvd_blocks_flash`, `erase_latency_rx`, `TIM3`/`TIM8` sleep checks, 228 B ↔ 260 B settings downgrade matrix, malformed-frame fuzzing, and 49.7-day tick-wrap tests.

- **Audio options, timeline and counters:** `0xF4 09`–`0C`, `F2` bytes `68..69`, feature bit `22`, `audio.c`. Gain per source, call and reverse, mutes around gain and source changes, amplifier start, rest and restart delays. All off by default. Checked in the model only.
- **`control.py` sound commands:** `why`, `audio-trace`, `audio-stats`, `audio-config`, `audio-test`.

### Fixed
- The backlight stayed nearly off after a suspend and wake, because the duty was not written again.
- After reverse the real source or call is reported instead of "none".
- As in the original: sources, calls and soft off are ignored in reverse, a user mute is lifted for reverse, a supply dip counts for at least 1.1 s, and a beep within 0.1 s of the last is ignored.
- The amplifier no longer starts on a command that arrives while power is going.

### Changed
- **Sleep power management:** Quiesced `TIM3` and `TIM8` PWM timers and gated their RCC clocks in `slow_down()`, restoring them in `speed_up()`.
- **Two-step `0xF4 04` bench confirmation:** First call arms and replies `F4 04 02`; a matching second call within 5 s commits confirmation.
- **Settings persistence:** Added flash save throttling/retry and older-page fallback while keeping learned steering keys intact.
- **`control_test.py`:** Handled sandboxed PTY `os.ttyname()` errors cleanly.

### Known issues
Found in a CAN-box review on 2026-12-27. Reproduced with a C harness on `core.c`; not tested on hardware. The first four need a CAN signal rule or auto-ACK to be configured.
- A handbrake state taken from a CAN signal rule never expires and overrides the wire: after the wire is released and the CAN-box goes silent, the host is still told the car is parked.
- A reverse state taken from a CAN signal rule latches: the camera stays in reverse if the CAN-box goes silent, even after an ignition cycle.
- An SWC rule misses a release sent as key code `0`, so the next press of that key is ignored.
- With the stuck-key guard on, a key held for 15 s is reported 3 times.
- Immediate auto-ACK suppresses only one host `0xFF` per window: 2 frames and 2 host ACKs put 3 ACKs on the wire.
- `F5 08` auto-baud can lock after one frame with a bad checksum, and fails on a CAN-box that is quiet.
- With `POLICY_BUS_CHECK` on, frames are dropped at 1200 baud, and a frame split by a 40 ms stall is dropped.

## [mcu-v0.4.0] - 2026-12-26

### Added & Fixed
- Completed USART2/CAN-box circular DMA RX + interrupt-driven TX (`TXDEIE`), IDLE-line flush, and frame-aware `0x2E`/`0x5AA5` coalescing.
- Switched `PA14` from SWCLK (`AF0`) to `USART2_TX` (`AF1`) after the 10 s debug grace window (or on trial confirmation).
- Fixed no-audio bug by making `01 AA 71` a temporary 2.9 s pop-suppression mute matching stock, and completed full audio/amplifier sequencing.
- Added extended `0xF2` CAN-box telemetry, named `0xF3` events, and `0xF4 03` counter reset.
