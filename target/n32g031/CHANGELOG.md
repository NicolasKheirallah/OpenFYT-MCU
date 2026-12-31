# OpenFYT MCU Firmware Changelog

All notable changes to the N32G031 MCU firmware (`target/n32g031/`), host protocol (`0xF0`–`0xF6`), flash storage, emulator, and bench tools.

## [mcu-v0.6.1] - 2026-12-30

### Fixed
- Restore stock display voltage duty scaling. Apply driver-door shutdown when the door opens during ignition debounce and clear host shutdown grace on the next ignition cycle.
- Verify every release ZIP against the platform, branch, camera setting, full patch version and image integrity fields before signing.
- Keep the host powered during an unconfirmed trial so a slow Android start can answer the MCU. Preserve the trial deadline, explicit host restart and bootloader recovery.
- Queue early CAN-box setup bytes while PA14 is reserved for debugging. Drop pending startup bytes on ignition loss, low supply or host shutdown.
- The bench installer reads back the OpenFYT image ID and trial status after transfer. Stock transfers still require independent version verification.

### Added
- Support wrapped maintenance requests over the FYT native UART bridge. Trial confirmation remains unavailable through this bridge.
- **Night Panel display dark state from a listen-only CAN rule (`F5 06` target `7`, `night_panel`):** A configured CAN state frame now latches the panel dark (`PC13` low) on an ON edge and restores it on an OFF frame. Repeated ON frames do not toggle it; the host's existing panel-on (`01 00 C7`) or black-screen-off (`01 00 06`) command wakes the display and keeps the physical latch set, so touch wake works without re-darkening until the next OFF→ON cycle. Reverse camera temporarily takes precedence; audio is unaffected; ignition loss, bus reset and `F5 07` clear the state. The MCU transmits no CAN frame. `presets.py` accepts `night_panel` as a CAN-rule target and `control.py can-rule` accepts target `7`. Tested in the host core suite (including an SLCAN `0x451` ON/OFF/ON cycle); not yet run on a unit.

## [mcu-v0.6.0] - 2026-12-29

### Release, packaging and CI
- **Version bumped to `V:0.6`** (`build.py` `RELEASE`) and CI now packages all 16 MCU firmware variants (`L7870`/`L6315` × `NOR`/`SHTU`/`YIN`/`AYI` × `standard`/`E60`) via `.github/scripts/package-mcu.sh` and publishes signed component releases on tags.
- **Linux build and CI guards:** Renamed `app/features.h` to `parts.h` for Linux/glibc compatibility, pinned Clang 23 in CI, added `.github/workflows/check_flash_budget.py` for flash/RAM budget enforcement, and added `tests/audio_conformance_test.py` (with lazy emulator rig import so host-only CI runs without `unicorn`).

### Power management and audio
- **DSP readiness gate and amplifier sequencing hardening:** `--dsp-gate` builds now advertise feature bit `24`, report held/settling/ready/route-lost state in F2 `mute_more` bits `4..5`, treat `F1 7D` op `02` as read-only, reconcile same-tick source changes before acknowledging release, expire uncommitted routes after 1.5 s, and pass the normal mute/amp hold path to the host re-arm after a supply/ADC fault. Board pin writes assert PB6/PA13 mutes before PB13 and release them after; the optional amplifier cycling protection is exposed through `build.py` flags; `--dsp-gate` and cycling builds are checked in CI.
- Centralized host lifecycle in `HostPhase` (`HOST_OFF`..`HOST_SUSPENDING`), unified wake authorization (`wake_authorize`), added `EVT_CLOCK_GAP` (22) and `clock_gaps`/`host_arm_faults` telemetry, enforced the shutdown deadline across power events (including `01 7F` host-grace protection), and ignored suspend replies outside the expected phase. Power diagnostics now report the reason for each transition consistently and emit `EVT_DEEP` once per actual deep cut.
- **Settings-save supply gate:** Before requesting a flash save, `core_can_save()` now requires the running supply not to be in the low state, no ADC fault or failed fresh scan, the EMA-filtered supply reading (`adc_filt`) at or above the recovery threshold `low_on` (default ADC 70, about 6.2 V by the 136-counts-at-12 V estimate; or the calibrated `low_rec_mv` limit), and a supply sample no older than 10 ms. This is a software guard on flash writes, not a measurement of power or current; it is not a 12 V / 2 A threshold.
- **Settings storage and idle filters:** Cached the 4-page settings survey in `store.c` (reducing flash reads per save from >400 to ~189), flushed dirty settings before sleep transitions, skipped non-critical `settle()` filters while resting, and added opt-in `POLICY_HOST_PROMPT` (`0x80`).
- **Outputs cache:** `apply()` now remembers the last `Outputs` it wrote and skips unchanged GPIO pins and PWM duties; sleep/wake invalidates the cache so the full state is written after the clock and timers are restored. This reduces per-tick register writes; it is not audio timing.
- **CAN RX drain rate:** `poll_rx()` now drains up to `baud/800` bytes per 1 ms tick (clamped to 8..256) instead of a fixed 64 bytes, so the 921600 baud wire rate no longer overflows the 512-byte ring; covered by the `high_baud_can_rx` emulator test.
- **Wake and dark-sleep pins:** Fixed PA10/PA3 handling during wake and dark sleep: the PA10 pull-up is removed only while the host is unpowered, and PA14/PA15 are left high-impedance (or PA14 low when opted in) in dark sleep.
- Added optional compile-time amplifier cycling protection (`OPENFYT_AMP_CYCLE_*`) and per-source mute timing (`OPENFYT_SOURCE_MUTE_TABLE`). Both are disabled by default.
- Fixed amplifier uptime reporting in `F4 0A` and the remaining time reported when startup and amplifier rest overlap.

### Size build and command check (host tests and emulator only, never run on a unit)
- **Seven inlining changes** save 292 bytes with Clang 23.1.0 and 60 with GCC 16.2.0, with slightly less work per tick in the emulator. Stored settings and replies are unchanged.
- **Removed `-fno-tree-forwprop` from GCC.** With it, letting `cmd_hi` inline made GCC 16 emit an image with no `F1`–`F6` handling. Removing the option restores it for 336 bytes.
- **`build.py` now checks `F1`–`F6` replies in the emulator after every build,** for both compilers and all `--without` builds. It sends one command from each opcode and requires a reply for the features advertised by `F4 02`, and fails on the broken image above.
### Corrected from the vendor software (host tests and emulator only, never run on a unit)
- **Panel-supply pins, not audio gain or backlight:** `0B 05` drives `PF0`/`PF1` as the LCD panel's 4-step `AVDD` supply and `0B 03` drives `PB4` PWM as its `VCOM` supply; vendor service labels and matching FYT board documentation identify these as panel rails, not sound controls. The earlier OpenFYT "gain per source/standby/reverse" and gamma/fade/night-floor/backlight-macro options that moved these pins were therefore removed from firmware behavior: their stored fields remain for layout compatibility but do nothing, and `control.py audio-test` and Companion no longer step them. Per-source volume balancing and EQ belong to the Android/DSP audio path (`com.syu.ms` and the audio processor), not MCU GPIO; `0xF4 02` bit `6` is now always `0` (`0x00FFFFBF` instead of `0x00FFFFFF`). Pin roles come from vendor software and stock emulator behavior; they have not been measured on a board.
- **Vendor service names:** The vendor Android service labels the pins as follows (software evidence; board wiring not measured): PB11 parking-light/illumination input, PF6/PF7 active-low left/right indicator inputs reported as `01 00 17 n`, PC13 illumination output, PC14 camera power, PB4 VCOM, PF0/PF1 AVDD. What was called a call is the standby source (`01 00 1C`). See [the head-unit specification](../../specifications/head-unit.md). Turn-signal state may also be carried by a vehicle CAN box over `E9`; whether a given harness wires PF6/PF7 is separate.
- **Size:** 43,932 bytes with Clang and 43,724 with GCC 16 (44,652 and 43,912 before these changes), against a limit of 48,128.


### Added
- **Experimental build for `L6315` (UIS7862, TS10) units with the `N32G031`:** `build.py --platform L6315`, emulator only. It adds that original's cut-off at a high supply, skips the settings import, and writes `mcuall6315.bin`. Steering keys do not work with that unit's Android app yet. See the [user guide](../../docs/user-guide.md#l6315-head-units-uis7862-ts10).
- `bench.py` reads `mcuall6315.bin`, checks sticks for `lsec6315update`, and refuses to stamp a build with an original of the other platform.

### Closer to the stock 2026.07.21 firmware (host tests and emulator only, never run on a unit)

**Check before flashing:** options that were only stored before now act. A saved `7E` delay, `0C` option or `97` changes how the unit behaves after the update. With `97`, PC13 is dark outside the time window, by default from 07:00 to 19:00.

- **Lighting:** PB11 (parking-light input) switches PC13. `01 00 97` follows the window in `06 23`–`26`. `0C 0F 01` leaves PC13 to `C7` and `C6`.
- **Ignition:** a loss counts at the first one-second tick, but not within 0.5 s, so up to 0.5 s later than before. The delay `7E` and start-stop (`0C 0B 01`) take effect.
- **Inputs:** The stock firmware reads active-low PF6/PF7 and reports them each second as `01 00 17 n` (`00` none, `01` PF6, `03` PF7, `05` both); the vendor service labels this report for left/right indicators and hazard. This is a physical input path separate from CAN turn-signal data; a given harness may leave these pins unwired. `0C 00 01` ignores reverse. `0C 0D 00` cuts PC14 about 3 s after reverse.
- **Sleep:** seven falling edges on PA10 wake the unit, behind the battery and wake-loop guards. `01 FC CF n` is sent as stock does.
- **Kept over a shutdown:** the source, a call and the idle source. `01 A1 02 5A` follows when the panel goes dark with the idle source, and the clock `0D` is sent once after a host power cycle.
- **Idle and call replies** go out twice, as in stock.
- **Opcodes `74` and `E4`** are still accepted without an effect. Their arguments are no longer stored, since nothing read them.
- **`compare.py`** has 53 more scenarios for all of this.
- **Size:** 46,824 bytes with Clang and 47,476 with the GCC 13 that CI uses, against a limit of 48,128. More size options for both compilers and status replies built from field tables make room for the additions. Leaving a part out frees 4,196 (`power`), 4,620 (`can`), 376 (`macros`) or 1,024 (`audio-log`) bytes with Clang, 10,248 in all.

### Smaller image, same behaviour (host tests and emulator only)
- **Size:** 44,652 bytes with Clang (46,828 before) and 43,912 with GCC 16 (47,012 before). [Where the savings came from](../../docs/flash-budget.md#where-the-savings-came-from). Leaving a part out frees 3,880 (`power`), 4,564 (`can`), 344 (`macros`) or 1,024 (`audio-log`) bytes with Clang, 9,888 in all.
- The old and the new control code gave the same pins, host bytes, CAN-box bytes and settings for 4,800 random runs, except for the report rotation below. Stored settings and every reply keep their layout.

### Fixed in the size review (host tests and emulator only)
- **An unexpected interrupt or fault** now turns interrupts off before it records the evidence and restarts. Before, another interrupt could run in the middle of that.
- **Going to sleep** stops the UARTs before their DMA channels. In the other order a byte that arrived in between could keep the UART interrupt firing.
- **Infrared frames and beeps** after the first one no longer start up to 250 µs early because of a leftover timer interrupt.
- **The bench confirmation `F4 04`** waits for a running infrared frame and cuts a beep before it may erase a flash page, as other flash writes already did.
- **Interrupt priorities** of the CAN wake line, the receive DMA and the host UART are set, not taken over from the bootloader. The CAN wake and host wake lines are masked before a hand-over to it.
- **The three groups of one-second reports** take turns without a break. Before, the first group came twice in a row every 256 seconds.

### Fixed
- **Battery protection with a power profile (host tests and emulator only). `STOCK` behaves as before, except as noted:**
  - With a power profile that enables `SLEEP_ADC` (all presets except `STOCK`), the asleep low-battery cutoff now defaults to about 11.2 V (ADC reading 127 using the uncalibrated estimate 12 V ≈ 136 counts; `SLEEP_LOW_MV` = 11200 when calibrated) unless `low_sleep_adc` is set. Before, sleep used the running low-supply threshold of about 5.6 V (ADC 64 by the same estimate), so a flat battery could stay connected while parked. This change applies to stored profiles too. The sleep cutoff is evaluated only while asleep (`supply_asleep()`), needs three low or failed samples in a row, and drives deep sleep; while awake, cranking uses the separate running threshold and crank ride-through and is not affected by the 11.2 V sleep cutoff.
  - A wake by the CAN box lasts at most 30 s, also with `STOCK`, and leaves panel and sound off. Before, it started the whole retained time of up to 10 minutes, so the wake-loop guard never counted enough wakes to act. Three hours parked with traffic every second: host on for 1.6% of the time instead of 37% to 100%.
  - The wake-loop lock doubles while parked and lasts until the bus is quiet.
  - A CAN wake with `RAP_CAN_ACC` set also lasts 30 s. In v0.5.0 the host was told to suspend after 1 s.
  - Too many starts within a minute now end in deep sleep at ignition-off. Before, they had no effect. Turning the ignition on no longer clears a low battery that is still low.
  - `suspend_timeout_s` covers the whole suspend exchange. It was applied twice.
  - One dip, or starts on a talking bus, no longer shorten adaptive sleep until the next restart.
  - An edited preset is reported as `CUSTOM` also after `F6 03`. A preset number written alone with `F6 02` is refused.
  - A policy with one of the bytes that v0.5.0 reserved (`31..33`, flag bit `7`) is kept without it. v0.5.0 discarded the whole policy at the first start.
  - Settings built into an image that choose the `stock` power profile are accepted on a calibrated unit. The calibration stays, so the profile reads `CUSTOM`. In v0.5.0 the unit refused the whole file.
  - The sleep cutoff is now always kept at least one ADC step above the running low-supply cutoff, and a configured `low_sleep_adc` is ignored unless it is above that running cutoff (`power_refresh()`), so the park-battery cutoff cannot be collapsed onto the level where the running unit already gives up.

### Changed
- **Power management in one place:** `power_mgr.c` now holds the state machine as well as the policy, with one supply monitor, one set of limits that is worked out when a setting changes, one function each for falling asleep, waking and starting a run, and one event log instead of two (24 entries, `F3` and `F6 07`). The `F6` replies keep their layout.
- **Less work asleep:** a sleeping tick takes about 22% of the 8 MHz clock in the model. In v0.5.0 it was 39%, or 92% with calibrated voltage limits. The current was not measured.
- **Size:** 46,060 bytes with Clang (v0.5.0: 47,488) and 47,212 with GCC (47,132). Four more Clang options in `build.py` account for 1,176 bytes of that; asleep they cost about 5% more instructions in the emulator. Leaving a part out frees 4,184 (`power`), 5,168 (`can`), 356 (`macros`) or 1,072 (`audio-log`) bytes, 10,600 in all. RAM use grows by 32 bytes.
- `F3` gives the reason of each sleep and wake, and has the new events `20` (deep sleep) and `21` (CAN wake refused).

## [mcu-v0.5.0] - 2026-12-27

### CAN review fixes
- **Firmware version is now `V:0.5`** (`build.py` `RELEASE`), so images read `..._V:0.5_OpenFYT`.
- **Corrupted length byte no longer stalls later frames:** when a long expected length is followed by checksum-valid frames, the parser resynchronises at once instead of waiting 29–47 ms.
- **`FD`/`FC`/`FE` frames with a 16-bit checksum** are kept whole (they were split one byte short and arrived about 2 ms late).
- **Black-box log gains `EVT_BUS_DROP` (18) and `EVT_BUS_BAD` (19)** for RX/TX queue drops and damaged frames, once per rearm. `EVT_BUS_ERR` is unchanged.
- **`F2` reports the real hardware baud** instead of the requested one while a baud change is pending.
- **`BUS_TX_LIMIT` raised from 640 to 896 bytes** to absorb bursts on a busy line. A box sending non-stop at 115200 can still exceed the host link; use the `F5 05` dedup/drop filters.
- **Under `POLICY_BUS_CHECK`, an incomplete frame is given up to 60 ms** before it is dropped, so a flash-write stall mid-frame no longer loses it.
- **`core_bus_reset` counts all discarded bytes**, not only complete frames.
- **Stock opcodes `74` and `E4`** are accepted and stored (`media_raw`, `media_time`, `e4_arg`), with no output and no pin change. The stock side effects were not reproduced because nothing shows what they do. Opcodes `40`, `42`, `43` are empty in stock and stay ignored.
- **`control.py`:** decodes 16-bit-checksum `FD` frames and the new events, shows `bus_sum` modes `xor` and `~sum`, and reports a CAN link state (`no_data`, `android_silent`, `tx_pin_off`, `fault`, `active`) in `diag`.
- **Tests:** FD frames of both checksum widths, corrupted length recovery, the new events, the reported baud, other frame formats, ignition return during the shutdown question, and discarded early TX bytes not counted as sent. `compare.py` now treats lines driven together on wake as unordered.

### Added
- **PVD flash-write voltage gate:** Enabled N32G031 PVD (~2.7 V) in `board.c` so `flash_erase()` and `flash_program()` refuse writes during brownout.
- **68-byte `0xF2` extended audio diagnostics:** Appended bytes `58..67` (`audio_flags`, `amp_state`, `source`, `call`, `amp_remaining`, `pa13_remaining`, `pa13_cause`, `settings_state`) in `send_diag()`.
- **Expanded `0xF4 02` capability mask:** Raised to `0x00FFFFFF` (bits `0..23`) covering post-v0.4 audio/safety features plus `0xF5` CAN extensions, protocol profiles/auto-ACK, `F1 06` vehicle state bridge, MCU CAN signal rules/traffic shaping, audio options and log, and `0xF6` power management. A build that leaves parts out clears their bits.
- **Full CAN-bus (`USART2`) protocol & hardware overhaul (`0xF5`, `0xF1 06`):**
  - **100% FYT CAN-box wire protocol coverage:** Profiles `0..12` (`Auto`, `2E`, `5A A5`, `AA 55 [L,T]/[T,L]`, `55 AA [L,T]/[T,L]`, `FD/FC/FE`, `Raw`, `SLCAN`, `A5 5A`, `STX..ETX`, and OpenFYT compact binary CAN-FD `AA FD` with CRC-8 SMBus); smart `Auto` `[L,T]`/`[T,L]` disambiguation; `bus_sum` `0..4` (`sum-1`, unchecked, `sum`, `XOR`, `~sum`); `USART2` `1200..921600` bps and `8N1`/`8E1`/`8O1`/`8N2`; `BUS_RX_SIZE` expanded to `264 B`.
  - **Silicon & transport hardening:** `bus_handler()` `RXDNE`+error ISR-storm guard (`ERRIEN` mask/re-arm), DMA CH4 `HTXF4`+`TXCF4` IRQ (`dma_bus_handler`, IRQ 10) monotonic multi-wrap overflow tracking, `USART1` `IDLEIEN` (`host_handler`, IRQ 16) low-latency WFI wakeup, zero-copy single-ring `bus_tx` (reclaiming 64 B SRAM), atomic `UART1` status clear, 4-slot `0x67` baud queue, 15 ms tick-based `PA14` `TXC` wait, Hi-Z `PA14`/`PA15` dark-sleep hygiene (with `CAN_FLAG_PA14_LOW_SLEEP` opt-in), `PWR_ASK`..`PWR_SUSPEND` bidirectional ACK forwarding, DMA HWM tracking, early SWD-window TX discard accounting, and stack-local cold-start `Settings` load.
  - **MCU-side CAN intelligence:** Immediate & fallback `0xFF` Auto-ACK with host dedup, 8-slot traffic-shaping filters (`priority`/`dedup`/`drop`), 6-slot MCU CAN signal & SWC macro rules (cold-boot reverse, illum, handbrake, RAP door, SWC macros, boot-time PDC buzzer), liveness watchdog (`EVT_BUS_LOST`), stuck-key guard, `PA15` `EXTI15` wake-on-CAN (`CAN_FLAG_WAKE_EXTI`), passive auto-baud probe (`F5 08`, `EVT_BUS_BAUD`), hardware loopback self-test (`F5 09`), non-intrusive RX/TX tap (`F5 01`), bench injector (`F5 02`), 55-byte `F5 00` status, `EVT_BUS_ERR` 2-bit class encoding, and `F1 06` host vehicle state bridge with vehicle-in-motion bootloader interlock.
  - **Backwards-compatible flash storage:** Added 348 B `Settings` record (`CanConfig` appended after macros) alongside 228 B and 260 B formats in `store.c`.
  - **CLI, bench & emulator upgrades:** Added `can-*` commands (including `can-loopback`, `can-filter`, `can-rule`, `can-replay`) and full protocol decoders to `control.py`; added `0xE9` CAN analysis and timestamped `0xFF` ACK RTT latency stats (`min`/`median`/`max`/`p99`) to `bench.py`; modeled `RXDNE` hold, peer-baud `FE`, `HTXF4`/DMA IRQ 10, `USART1` IDLE IRQ 16, and `VirtualCanBox` (100 ms ACK timeout / 4× retries) in `machine.py`; added `scenarios/can.txt` and expanded `core_test.c`, `bus_test.py`, `control_test.py`, and `bench_test.py`.
- **Flash wear telemetry:** Added `saves` counter in `Core`, appended to `0xF4 05` status replies (23 bytes total).
- **Extended protocol & features:** Atomic whole-policy write (`0xF1 04`), explicit idempotent user mute (`0xF1 05`), explicit `F1 FF` NACK replies, steering-wheel key macros (`0xF4 06`/`07`), raw settings readout (`0xF4 08`), wide 32-bit uptime black-box (`0xF3 02`), `EVT_OVERTEMP`, host UART1 error counters, fault `IPSR`/`SP` capture, and `ILL` Schmitt hysteresis.
- **Bench tooling & emulator fidelity:** Modeled `PWR` PVD and configurable flash-erase latency (`erase_ms`) in `machine.py`; added `--jsonl <file>` structured capture logging to `control.py`; added `size_budget`, `pvd_blocks_flash`, `erase_latency_rx`, `TIM3`/`TIM8` sleep checks, 228 B ↔ 260 B settings downgrade matrix, malformed-frame fuzzing, and 49.7-day tick-wrap tests.

- **Power management (`0xF6`, `power_mgr.c`, feature bit `23`):** Retained accessory power, sleep profiles, supply calibration, crank and wake-loop protection, statistics and history. Stock behavior until configured. See [docs/power-management.md](../../docs/power-management.md). Checked in the model only.
- **Audio options, timeline and counters:** `0xF4 09`–`0C`, `F2` bytes `68..69`, feature bit `22`, `audio.c`. Gain per source, call and reverse, mutes around gain and source changes, amplifier start, rest and restart delays. All off by default. Checked in the model only. (The gain fields and gain-change mute were later removed in v0.6.0 as panel-supply mislabeling; see v0.6.0 above.)
- **GCC build:** `build.py --compiler gcc` (or `OPENFYT_COMPILER=gcc`) builds with `arm-none-eabi-gcc -Os`, without LTO. Clang `-Oz` stays the default. Emulator only.
- **Smaller image:** About 1.4 KB less with Clang (47,672 to 46,236 bytes when it was made). The start-up CRC table is now made in the idle receive buffers instead of stored in flash (about 2.5 ms slower to start in the model), power-manager constants fill the space before the image fields, and both builds use `-fshort-enums`.
- **Settings built into the image:** `build.py --settings FILE` puts chosen `policy`, `audio`, `power`, `can` and `macros` settings into the image, so no link to the controller is needed to set them. See `settings.example.json` and "Build your settings into the image" in the README.
  - The unit applies them once, at the first start, and keeps what is changed later until an image with other settings comes. Learned keys, brightness and the voltage calibration are not touched.
  - The build refuses unknown names and values out of range. A power cut leaves the old settings or the new, never a mix.
  - They take up to about 370 bytes, and the code for them 52 bytes in an image without settings. The health report has a new storage state `5`, and a record with the mark is 412 bytes, which older builds do not read.
  - New tests `n32g031-preset` and `n32g031-preset-image`. Checked in host tests and the model only.
- **Optional parts and a size limit:** `build.py --without power,can,macros,audio-log` (or `all`) leaves parts out. With Clang the full image is 47,528 bytes, and leaving a part out frees 4,608 (`power`), 5,628 (`can`), 420 (`macros`) or 1,148 (`audio-log`) bytes, 11,596 in all. Everything is included by default.
  - Without a part the firmware behaves as with that part's settings at zero, its requests get no answer and its `F4 02` bits are clear. Settings stored for it stay in flash for a later build.
  - The build fails above 48,128 bytes (47 KiB of the 48 KiB region) and then leaves no image behind. `--max-size` sets another limit.
  - New tests `n32g031-features` and `n32g031-features-image` compare the trimmed builds with the full one. Checked in host tests and the model only.
- **`control.py` sound commands:** `why`, `audio-trace`, `audio-stats`, `audio-config`, `audio-test`.

### Fixed
- **Power and sleep state (audit PWR-001, 002, 005, 006, CAN-002, 004; host tests and emulator only):**
  - Calibrated voltage limits are now applied. Before, a cut-off above about 9.3 V was accepted but replaced by about 5.6 V. **Limits already stored take effect after the update.** A pair that the calibration cannot represent is refused.
  - `F1 01` and `F1 04` check the policy against the power policy, so an accepted write can no longer make the stored settings invalid. A stored record with one bad part loses only that part.
  - A CAN acknowledgement still due when the unit falls asleep no longer keeps the controller from halting.
  - A door opened before sleep no longer shortens the run after a wake by the CAN box.
  - The CAN silence watchdog counts from the ignition and not from before sleep, and any received byte ends the alarm, also in the raw profile.
  - A CAN burst that the wake-loop guard refuses is counted once and does not wake the unit later.
- **Second part of the audit (PWR-003, PWR-004, CAN-001, CAN-003, REL-001; host tests and emulator only):**
  - One low supply reading in sleep no longer forces deep sleep and so a cold start. It takes three samples in a row, and after a low one the next follow every second.
  - With retained power on, the sound no longer drops for 4.4 s after ignition-off. Without it the sound still stops at once.
  - The fallback CAN acknowledgement counts from the first unanswered frame. Before, it was never sent while frames kept arriving faster than the delay.
  - A test now limits the processor time for malformed CAN input.
  - The version text carries the date and time of the last commit that changed the firmware. Before, every build had the same one. `stamp-variant` keeps the date and number of its input and refuses an image with a custom text.
- The backlight stayed nearly off after a suspend and wake, because the duty was not written again.
- After reverse the real source or call is reported instead of "none".
- As in the original: sources, calls and soft off are ignored in reverse, a user mute is lifted for reverse, a supply dip counts for at least 1.1 s, and a beep within 0.1 s of the last is ignored.
- The amplifier no longer starts on a command that arrives while power is going.
- CAN-box fixes (verified in C unit tests and emulator; not tested on hardware):
  - CAN signal rules for handbrake and reverse now expire after 5 s of silence and clear on ignition off; handbrake reporting is fail-closed with the physical wire.
  - CAN SWC rules now recognize key-code `0` releases, and the stuck-key guard latches without re-reporting a held key.
  - Immediate auto-ACK now uses a counted dedup window so back-to-back host `0xFF` ACKs do not put extra ACKs on the wire.
  - `F5 08` auto-baud locks only on checksum-valid frames with zero new framing errors and queries a quiet box after 150 ms.
  - `POLICY_BUS_CHECK` scales flush timeouts at low baud rates (e.g. 1200 bps) and tolerates mid-frame stalls up to 60 ms without dropping frames.
  - `FD/FC/FE` frames with 16-bit checksums (`len+2`) are framed and validated whole without leaving a trailing checksum byte behind, and `core_bus_reset()` accounts for discarded raw/unframed bytes.

- Power, settings and CAN-box fixes (model and emulator only):
  - With a wide `low_hyst_adc` the supply had to reach 140 counts to end the low state, more than a 12 V battery gives. The limit is now 115.
  - Writing an unchanged value with `F4 01`, `F4 07`, `F5 04`-`07`, `F6 03`, `F6 08` or `F6 0B` no longer erases flash.
  - A save is no longer started below the supply threshold in force when calibration raises it above 64.
  - `F4 03` during `F5 08` no longer stalls the baud search.
  - A door that stays open after ignition off counts as one door event, not one for every CAN frame.
  - An expired wake lock no longer blocks CAN wake-ups again after about 25 days.
  - The last byte of `F5 00` is written explicitly as `0`.

### Changed
- **Less stack at start:** `core_init` clears the controller state in place. Building an empty copy on the stack first ran into other memory in a development build.
- **Stock comparison:** `compare.py` also compares CAN-box receive bytes, more frame types and baud rates. It accepts the known timing differences and ignores the order of lines released or restored together for sleep.
- **Less work per millisecond (cycle model, not measured on hardware):** asleep 4,777 to 3,149 cycles a millisecond of the 8,000 available. A damaged 300-byte host frame takes 1 ms instead of 12. A 252-byte CAN-box frame takes 4.5 ms of processing instead of 33, and one full of start bytes 54 ms instead of 826, because the search for a real frame behind a damaged length only runs when one can have ended. Costs about 460 bytes of flash and 32 of RAM.
- **Sleep power management:** Quiesced `TIM3` and `TIM8` PWM timers and gated their RCC clocks in `slow_down()`, restoring them in `speed_up()`.
- **Two-step `0xF4 04` bench confirmation:** First call arms and replies `F4 04 02`; a matching second call within 5 s commits confirmation.
- **Settings persistence:** Added flash save throttling/retry and older-page fallback while keeping learned steering keys intact.
- **`control_test.py`:** Handled sandboxed PTY `os.ttyname()` errors cleanly.

### Known issues
- CAN input full of frame-start bytes still costs about 12 times as much processor time as an ordinary frame in the cycle model (54 against 4.5 ms for 252 bytes). The audit inputs now stay below 500 instructions a byte on average.

Unconfirmed on a vehicle: the sticky CAN volume key fix on the Saab 9-5 Raise box, and electrical noise / clock accuracy at high baud rates.

## [mcu-v0.4.0] - 2026-12-26

### Added & Fixed
- Completed USART2/CAN-box circular DMA RX + interrupt-driven TX (`TXDEIE`), IDLE-line flush, and frame-aware `0x2E`/`0x5AA5` coalescing.
- Switched `PA14` from SWCLK (`AF0`) to `USART2_TX` (`AF1`) after the 10 s debug grace window (or on trial confirmation).
- Fixed no-audio bug by making `01 AA 71` a temporary 2.9 s pop-suppression mute matching stock, and completed full audio/amplifier sequencing.
- Added extended `0xF2` CAN-box telemetry, named `0xF3` events, and `0xF4 03` counter reset.
