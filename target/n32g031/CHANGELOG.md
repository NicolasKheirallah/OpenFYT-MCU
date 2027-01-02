# OpenFYT MCU Firmware Changelog

All notable changes to the N32G031 MCU firmware (`target/n32g031/`), host protocol (`0xF0`–`0xF6`), flash storage, emulator, and bench tools.

## [mcu-v0.7.1] - 2027-01-02

Smaller and slightly faster than 0.7.0, with the same commands, settings format and features. Comparisons are with 0.7.0 including its trial prompt fix (commit 8fd44f7).

### Size and speed

- The default image is 49,472 bytes with Clang and 49,320 with GCC, 960 and 1,016 bytes less. Every build in the [size table](../../docs/flash-budget.md#current-sizes) is now under 50,688 bytes. That includes the DSP gate and TV infrared together, which did not fit with Clang before.
- Idle work is about 2% lower with both compilers, and CAN, host and input traffic also cost less. Idle stack is 8 bytes lower with Clang and unchanged with GCC. RAM use did not grow. The longest single tick with GCC is 23 instructions longer, under 1%.
- The savings come from shared code for flash erase and write, settings and trial records, CAN rules, key tables, limit checks and startup values. The supply check before every flash operation, the order of writes within a record and the order of pin changes are the same.
- Each flash operation feeds the watchdog one time fewer. The removed feed came directly before another one.

### Trial period

The trial itself is unchanged from 8fd44f7. These are new tests and measurements, all in emulation.

- Added trial tests for a host that a tool polls every 2 or 5 seconds, and for a host that needs 100 seconds on the second try after a hand-over. All three fail on the firmware before 8fd44f7.
- On the second try Android has 120 seconds. It was accepted when it came up within 112 seconds, and not at 114. The first try still allows 300 seconds.
- Until an image is confirmed it sends `01 00 00 21` every 5 seconds of trial time while the host is powered and running. After a host restart the first prompt leaves about 0.8 s after host power returns, about 1.2 s before stock sends anything. The answer to a prompt can also end an `AA 71` mute on PB6 early, while PA13 stays muted. A confirmed image sends no trial prompts.
- The stock comparison and the paired stock probes now start from a confirmed image. Before its confirmation an image also sends trial prompts, which failed the host restart probe since 8fd44f7.

### Build and tools

- Compiler options for each source file are in one table in `build.py`. The change gives byte-identical images.
- `bench.py`, `update.py` and the tests share one frame parser and one symbol reader. Some error messages have new wording.

### Checks

- In emulation 263 of 285 scenarios match 2026.07.21 stock once the image is confirmed, 21 differ only in periodic reports and one keeps the protective shutdown, as in 0.7.0. Clang and GCC give the same counts. During the trial period more scenarios differ in periodic reports because of the trial prompts: with 8fd44f7, 157 match and 127 differ only in periodic reports.
- The host, emulator, update, recovery and trial tests pass with both compilers. Tested in emulation only.

## [mcu-v0.7.0] - 2027-01-02

Comparisons with "the first 0.7.0 build" refer to commit 3567b75 of 2027-01-01, which was tagged but never published as a release.

### Optional DSP gate and TV infrared

- L6315 builds no longer include the TV/tuner infrared encoder by default, and named L6315 profiles no longer turn on the DSP gate. Use `--tv-ir` and `--dsp-gate` to include them, as on L7870. The L6315 version text now ends in `+F00001`.
- Builds with either option warn when they are over 50,688 bytes, because they then overwrite the old settings page that an upgrade from mcu-v0.6.0 or 0.6.1 needs. `--max-size` is no longer needed for them.
- When such a build does not fit the 51,200-byte slot, no image is written and `build.py` exits with status 3. CI reports it as a warning and carries on. Every other build still fails at its limit.

### Main loop speed

- The amplifier and mute pins are now driven before the audio log is written, not after. In emulation the mean time from deciding the outputs to driving them fell from 1,561 to 737 instructions with Clang and from 1,665 to 799 with GCC. The log entries and their times are unchanged.
- Each tick reads the inputs in place, packs log bytes on a shorter path and drains the CAN ring with fewer memory accesses. Compared with the first 0.7.0 build, idle work is about 3% lower with Clang and 5% lower with GCC. With CAN at 115,200 baud it is about 6% and 5% lower. The longest loop after ignition-off is 8% longer with Clang. Peak stack is at most 8 bytes higher in the profiled cases.
- Added a board check that the pins move before the record on every tick, and a check of every packed field kind at its limits. Measurements and limits are in the [runtime profile](../../docs/runtime-profile.md#pins-before-the-audio-log). Tested in emulation only.

### L7870 report and wake timing

- Kept the immediate panel snapshot and moved camera release reports to the next ten 100 ms scans. Camera activation repeats and timed PA13 mute now follow the same scan. Allowed one additional 10 ms scan before cold supply startup.
- Verified all 228 periodic frames on retained amplifier wake. PB13 rose after 6,222 ms with both compilers, compared with 6,194 ms on stock. All three cold starts match stock.
- Report timing follows stock more closely. In emulation, 263 of 285 scenarios match 2026.07.21 stock with either compiler. The report code of the first 0.7.0 build matched 222. Another 21 differ only in the count or order of periodic reports. The last one keeps the protective shutdown when the host never answers.
- Two scenarios that the first 0.7.0 build matched now differ in periodic reports: waking from deep off, and a 530 ms supply dip with the amplifier on. Reports also still differ after a missed heartbeat, and after some host restarts and ignition changes during mute or wake.
- The 7E ignition-off delay keeps its full length when the ignition drops during a host restart. Added a test for it.
- Shortened the routine that builds the header of each host frame. Its output is identical to the old routine in 1,568,712 host test cases, and its stack use is unchanged.
- Reordered same-size fields of `Core` so that the most used ones need shorter instructions. Nothing was added or removed, and RAM use is unchanged.
- Fixed a host build error in `trial.c` with the Clang version used by CI.
- The default image is 50,432 bytes with Clang and 50,336 with GCC, under the 50,688-byte build limit, which is now also the CI cap. The combined `--dsp-gate --tv-ir` image fits with GCC but not with Clang. Sizes before the trial fix below, which saved 44 to 56 bytes, are in the [flash budget](../../docs/flash-budget.md#report-timing-trim-2027-01-02).
- L6315 keeps the report schedule of the first 0.7.0 build after an ignition or supply loss.
- The host, emulator, update and recovery tests pass with both compilers. Tested in emulation only.

### Trial host confirmation

- A trial prompt (`01 00 00 21`) is sent on every trial tick that requests one while the image is unproven. The first 0.7.0 build skipped prompts while the host was ready or had been heard recently, including after the host answered a prompt, so one session could not collect the two answers the trial needs. All 28 trial-image scenarios pass again in emulation with Clang. Measured again after this change, a confirmed image still matches stock in 263 of 285 scenarios. An unconfirmed one matches in 157, because it also sends the prompts.
- Do not install an image built from 3567b75 up to and including d6ab4b3. In emulation such an image went to the bootloader after 300 seconds when Companion polled it during the trial, although Android answered every prompt it got. The unit then stays there until it is updated again over USB.

### FYT L7870 stock compatibility

- Aligned ignition reports with the host report clock and corrected status ordering during panel shutdown, soft off, restart and suspend. Both unanswered suspend paths now match all 161 periodic frames from stock.
- Corrected PA13 and PB6 mute ordering before amplifier switching, restored the 1.91-second DVD hold and removed a duplicate acknowledgment for blocked amplifier requests.
- Separated manual restart timing from cold startup and later silent-host retries. Retained the handshake hold, retry limit, low-voltage protection and motion interlock.
- Corrected deep-sleep timing to 117.3 seconds with the host monitor unarmed. With suspend disabled, power cuts after 11.92 seconds and stays off for at least one second. Deep wake no longer pulses PB15.

### L7870 regression results

These results are for the first 0.7.0 build. [L7870 report and wake timing](#l7870-report-and-wake-timing) has the final ones.

- Added [controller regressions](tests/core_test.c) and [paired stock probes](tests/stock_parity_test.py). All 11 native suites passed. Each build passed 36 paired checks, 22 recovery checks covering 62 interrupted settings writes, and 12 bootloader recovery cases. Testing used emulation only.
- Compared 285 scenarios per build against saved 2026.07.21 stock traces. Audio frame sequences matched in every run. All 139 previous matches held. Clang matched 163 scenarios and GCC matched 164 under the existing tolerances.
- Periodic report counts or ordering alone differed in 117 Clang and 119 GCC scenarios. Amplifier wake timing differed on both builds. Three Clang cold starts also exceeded the fan timing tolerance. Each build retained one accepted protective shutdown difference.

### Default L7870 flash usage

These sizes are for the first 0.7.0 build, when CI capped the image at 50,176 bytes. The final default image is 50,432 bytes with Clang and 50,336 with GCC, under a 50,688-byte cap.

- Tuned compiler options and inlining, moved the active bus baud rate closer to the start of `Core`, simplified event transmission and shortened the byte-copy loop. The feature set and static RAM usage are unchanged.
- Clang 23.1.8 reduced the image from 50,652 to 50,176 bytes, saving 476 bytes. GCC 16.2.0 reduced it from 50,596 to 49,996 bytes, saving 600 bytes. That leaves 0 and 180 bytes respectively under the CI limit at the time, or 512 and 692 bytes under the 50,688-byte migration limit.
- Both compilers passed the command and audio checks and all seven focused image tests. Each compiler's emulator trace matched its pre-change trace byte for byte, including serial traffic, pin transitions, flash erases and resets.

### L7870 emulator validation of proposed fixes

These results cover a separate scratch build. The proposed changes remain unmerged.

- Reproduced the loss of all six CAN-box setup bytes after `01 AA 60` alone. The proposed PA14 guard passed nine startup cases. It held the queue while ignition loss was unsettled, discarded it on confirmed loss and delivered all six bytes after a 10 ms ACC dip across the debug-window boundary.
- Received all five host replies with requests injected halfway through a 30 ms settings-page erase. The revised test rejected a run with no new erase. Save and low-voltage recovery checks passed with edits just before and after a one-second boundary.
- Interrupted legacy settings and trial-marker migration at each of 64 flash operations. Two boots after every cut preserved brightness and the original settings pages without accepting stale trial confirmation.
- On the final scratch snapshot, the fixes increased Clang from 50,612 to 50,624 bytes and GCC from 50,728 to 50,732 bytes. Only Clang completed emulator validation on that snapshot. GCC exceeded the 50,688-byte migration limit by 40 bytes before the changes and 44 bytes afterward.

See [OpenFYT vs. stock L6315](../../docs/l6315-comparison.md) for the two NOR E60 baselines, migration rules and emulator results.

### Experimental FYT L6315 support

- Fixed long holds registering as short presses on release with all 24 slots populated. The controller reuses the previous match only for identical six-channel readings and invalidates it on settings writes. Debounce, repeat and hold timers still run every tick.
- The [stock comparison test](tests/l6315_parity_test.py) now uses the default 6,000 instructions/ms and checks timestamps, duplicate events and release behavior. OpenFYT emitted the two hold events at 2,038 and 5,038 ms. The November 2022 stock image took 2,064 and 5,074 ms. The March 2025 image took 2,064 and 5,064 ms. All three passed the 24-key, pending-suspend and completed-suspend checks. Migration passed from both stock versions. Native coverage includes moving between keys, a near tie and clearing a held key.
- Shared the fixed action and mode table, simplified settings import and tuned Clang inlining for L6315. This took the full NOR E60 image from 50,576 to 50,548 bytes without disabling features. With TV infrared now off by default and later trims, the L6315 image is 50,172 bytes with Clang, 516 bytes below the 50,688-byte migration-safe limit. The match cache uses six bytes in RAM.

- Passed the L6315 build flag to the controller core. Under normal conditions the MCU now confirms ignition loss and drops PC14 after about 600 ms. PC13 goes dark about 500 ms later, including with `0C 0F 01` enabled. PC15 starts low on cold boot. Wake retains the existing fan-on behavior.
- L6315 ignores `32`, `06 23` through `06 26` and `C6` without changing settings. The 2022 stock image gave no reply to these commands. Its internal writes remain unconfirmed.
- Guarded steering-key hold timing against unsupported mode values on both platforms.
- Added host and emulator regression checks for the platform differences. The L6315 image passed packaging, supply and ignition checks, and the L7870 supply regression passed. No physical unit was tested.
- Implemented L6315 learning, listing and clearing for 24 fixed steering functions, including 11 Android actions. The last six keys occupy a new 36-byte settings tail. Older OpenFYT records retain their field offsets.
- Added read-only migration from the 112-value NOR E60 stock layout. Emulator checks used the November 2022 and March 2025 stock images to save a learned key before handing flash to OpenFYT.
- Ignition return now cycles host power for five seconds during suspend negotiation. After completed suspend it restores the power key after about one second and the host supply about 200 ms later. Parked serial wake and deep-off behavior are unchanged. See [the emulator comparison](tests/l6315_parity_test.py).

### Performance and build
- Added an optional `OPENFYT_OBJECT_CACHE` object cache for repeated firmware builds. The key includes compiler identity, flags, defines, source bytes and every firmware/runtime header; variant-specific version fields go only to `image.c`, and the platform definition is shared by all translation units because it affects the settings layout. Cached and uncached feature builds are byte-identical. `.github/scripts/package-mcu.sh` now uses the cache for all 16 platform/branch/camera archives.
- `source_time()` no longer repeats Git/source-stat work inside one process, and CRC-32 checks no longer join two image slices. `bench.py inspect-update` reads the input once. CAN JSONL inspection and replay iterate lines instead of copying the full file into memory.
- Stock L7870 builds with a three-start limit now prefer Arm GCC 16.2.0 when available. Clang remains the fallback. Use `--compiler` or `OPENFYT_COMPILER` to override the selection.
- Shared CAN validation and decoding, sorted linker sections by alignment to reduce padding, and tuned GCC flags for power, board and audio code. With LLD 23.1.8, this step brought the NOR standard-camera GCC image to 49,732 bytes by default and 49,860 bytes with TV IR. Both have grown since.
- CI caps the default image at 50,688 bytes with GCC and Clang, which keeps the 512-byte legacy settings page intact. An earlier cap of 50,176 bytes was dropped before release. See the [compiler benchmarks](../../docs/flash-budget.md#stock-fyt-mainserver-toolchain-comparison).
- All 28 host tests passed. Both GCC images passed seven board simulations each, including sleep and wake, UART and high-speed CAN reception. The command tests check the feature mask, TV IR setting and absence of the optional DSP heartbeat on stock builds.
- Shared the frame checksum loop, compacted source-key translation and PWM updates, and kept mute assertions before amplifier transitions and releases after them. Timestamp offsets now follow the compiled layout.
- Skip programming identical current settings after an exact word comparison. Foreign and fallback records still follow migration and recovery rules.
- The flash-budget CTest now checks the success marker left by the ALL-target checker, so CI does not parse the same ELF twice.

### Deliberately deferred
- Safe identical code folding saved no flash in either stock configuration. Link-time optimization increased image size. Both remain disabled.
- Physical 921600-baud TX, erase-stall, PA14 and IR timing remain hardware-dependent.

### Added
- Stock 2026.07.21 compatibility: `01 AA 63` and `01 AA 90` ready-gate handling (`AA90` resets state and drives PA13 with a 25 s timer); source-dependent translation for the full 142-record `0x0800C814` host-key table (34 group-00 + all 108 key-group records in groups `01 01`–`01 04` and `01 0A`), including the Bluetooth-music play/pause toggle, the two-frame DVD sequence for code `0x54` (`01 01 20 25` then `01 A1 02 2C`) and reverse drop; 10 ms PF6/PF7 scan with about 400 ms on / 1.1 s off debounce and immediate state-change reports; source change clears A1/A2 host silence, sends `01 00 00 05`, and applies the stock source-change mute without truncating a stronger timer. DVD sends exactly eleven periodic `01 A1 50 05` notices.
- Stock internal state handlers implemented: `0x30` (only on argument change), `74` subcommands 1–8, `E4 CC`/`CD`/`CE`/`CF`, `0B 00`–`02`, `AA 5A`/`5B`/`5C`, `AA 72`/`91`/`92`, non-telemetry `AA 55`, the `01 56 AA`/`55`/`11`/`12` handshake state, and `01 00 5A`/`5B`; `AA 63`/`AA 90` ready-gate handling and the documented PA13/timer side effects are reproduced, while host-visible effects beyond that state remain unverified.
- Raw `0x67` accepts and echoes the full 24-bit stock field and remains RAM-only; zero uses the 38400 hardware fallback and unsupported values can disrupt USART2 until reset. OpenFYT's persisted F5 auto-baud setting is restored separately. `0x0D` accepts any six bytes and normalizes only at rollover; panel schedule `97` persists in settings key 0 bit 5 across reset; the post-update reset after `F4 = 0xA9` restores the chunk-A stock fields (key 0 bit 2, second flags byte `0x20`, tuple `02 00 00 FF`, threshold zero) before import; a `7F` off-state delay is consumed by the next ignition-off; the stock sleep-loop low-PA3 majority wake and boot-wide 4320-minute parked checks are implemented.

### Changed
- L7870 now defaults to stock FYT MainServer with hardware DSP audio, three amplifier starts per 60 seconds and 30 seconds of additional backoff. Enable the TV tuner encoder with `--tv-ir`. Use `--dsp-gate` only with a compatible OpenFYT MainServer that sends readiness messages. Without those messages, a gated build keeps the amplifier muted.
- **Flash layout changed:** the application region is now `0x08002000`–`0x0800E7FF` (50 KiB; app/update limit `0xC800` = 51,200 bytes). Normal `build.py` releases use `BUDGET = 0xC600` (50,688 bytes) so the surviving old settings page at `0x0800E600` remains intact. Images that exceed 50,688 bytes with an explicit larger limit cannot recover that page. The OpenFYT settings log moved from 4 to 2 pages at `0x0800E800`–`0x0800EBFF`; the trial log moved from 4 to 2 pages at `0x0800EC00`–`0x0800EFFF`; stock settings at `0x0800F000`–`0x0800FFFF` are never written. First boot recovers E600 when present, which can lag the newest pre-update settings by one to three saves. Overlapping old trial pages are erased and their markers retired before a matching image ID can be adopted. Companion hard-blocks a full-region optional image on installed mcu-v0.6.0/0.6.1.
- Silent-host retry while ignition is on now works while the trial link is unproven, up to 10 cycles with stock spacing; the ignition-off battery-protection difference is kept.
- OpenFYT preserves the normal 4 s ready-host save cadence, with bounded earlier flushes for urgent power-down and bootloader hand-over. Transient failures use backoff and persistent incompatible-page failures do not repeatedly erase flash. `0x32` accepts multi-pair modes, forces key 0 to mode 2, accepts any mode byte for keys 1–17, and keeps the bulk `0x33` list to modes below 7.
- Trial retry timing is 2 minutes (8 × 15 s slices) on each later hand-over. The host key-table count is corrected to 142 records (34 group-00 + 108 key-group), with documentation fixes for PF6/PF7, `0x0D`, `97`, save timing, baud range and watchdog wording (stock already has the IWDG; OpenFYT adds bounded waits and recovery).

### Fixed
- Host keys now translate for DVD, radio, Bluetooth phone, Bluetooth music and audio-player host-UART sources. The 23-code stock TV/tuner PA11 alternate-infrared encoder is available in the explicit full-region `--tv-ir` build. The earlier `01 01 28` standby `5A` response was removed after a clean stock probe showed no response. The ready gate clears after AA63/AA90 and reopens on a valid running-state `01 00 00`; host silence is reset across source and power transitions with its stronger causes preserved; panel `97` survives reset; `0x0D` keeps stock's unvalidated fields; and the `0x67`, PF6/PF7, `7F`, `74`/`E4`/`0B`/`AA5x`/`01 56`/`5A`/`5B` paths have focused regressions.

## [mcu-v0.6.2] - 2026-12-31

### Added
- **Optional MainServer DSP readiness gate (`--dsp-gate`):** Adds the volatile `F1 7D` hold/release/status protocol, feature bit `24` in `F4 02`, and DSP state in F2 `mute_more` bits `4..5` (held/off, settling or preamp wait, ready, route lost). Only a matching `op 1` release renews the heartbeat; `op 2` status is read-only. Rejected routes expire after 1.5 s, and the ordered sequence includes 100 ms preamp mute, 300 ms amplifier stabilization, 100 ms route settling and at least 150 ms mute lead before shutdown. See [the protocol](../../docs/protocol.md#f1-7d-optional-mainserver-dsp-readiness-gate).
- **FYT thermal and heartbeat telemetry:** `01 7D <temp_c>` reports SoC temperature silently into the existing freshness/overtemp/fan logic, `7C <level>` requests the manual fan output, and the explicit GM61/158 heartbeat telemetry modes extend `F0` with standard and reduced-rate diagnostics. See [the protocol](../../docs/protocol.md).
- **Amplifier cycling protection build options:** `build.py` accepts `--amp-cycle-max`, `--amp-cycle-window-ms` and `--amp-cycle-backoff-ms`. CI now builds and budget-checks both `--dsp-gate` and cycling-protection variants, with dedicated DSP-gate tests and real amplifier-cycle tests.

### Fixed
- **Amplifier sequencing and DSP gate hardening:** Board pin writes assert PB6/PA13 mutes before changing PB13 and release them afterward. Supply/ADC faults use the configured mute-and-hold path, keep PB6 muted, and require the host to re-arm the amplifier session. Same-tick source changes are reconciled before a DSP release acknowledgement, and status-only polling can no longer mask a missing route heartbeat.
- **Bench and CLI audio safety:** `control.py audio-test` refuses a moving vehicle reported by `F5 00` unless `--bench` is given; `audio-config` preserves retired gain fields in backups but rejects editing them because they no longer affect audio.
- **Pin-role documentation:** Clarifies that PF0/PF1 are the LCD panel AVDD supply, PB4 is VCOM, and PF6/PF7 are active-low indicator inputs as labeled by vendor software, not board-measured audio controls.

### Changed
- Firmware release version bumped to `0.6.2`. Clang builds measure 47,604 B default, 47,964 B with amplifier cycling protection, and 48,120 B with the DSP gate.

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
- **Experimental build for `L6315` (UIS7862, TS10) units with the `N32G031`:** `build.py --platform L6315`, emulator only. It adds that original's cut-off at a high supply, skips the settings import, and writes `mcuall6315.bin`. Steering keys do not work with that unit's Android app yet. See the [user guide](../../docs/user-guide.md#l6315-head-units-fyt-uis7862).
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
