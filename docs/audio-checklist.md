# Audio and amplifier implementation checklist

This tracks the 42 findings from the audio review against the combined working tree, including the subsystem merged in `a71f799`. Checked items have a software implementation, test or documented compatibility decision. They make no claim about measured sound quality. The unchecked items need physical evidence or a device session.

## Amplifier and mute firmware

The [controller](../target/n32g031/app/core.c) owns the GPIO decisions. The [audio module](../target/n32g031/app/audio.c) derives amplifier state, diagnostics and the timeline; the old per-source gain fields are stored but inert (panel AVDD mislabeling). The test names below refer to [core_test.c](../target/n32g031/tests/core_test.c).

- [x] **01** Block amplifier activation during soft off and restart. `audio_regressions` sends a late ON, and `amp_gate` tries requests during shutdown.
- [x] **02** Latch low supply independently of raw recovery. The dip sweep covers every duration from 499 through 610 ms.
- [x] **03** Quiet the active application before updater handover. [Board tests](../target/n32g031/tests/board_audio_test.py) check GPIO, timer, SWD and host power. Early recovery retains its separate startup path.
- [x] **04** Distinguish automatic restoration from an explicit late ON. The supplied NOR image raised PB13 at about 6012 ms for an early request and 4602 ms for a new request at 4600 ms in the model. `audio_boundaries` checks both sides of OpenFYT’s 4500 ms threshold. An explicit 65 ds setting waits the whole 6500 ms.
- [x] **05** Start one amplifier wait per powered session, including after a query during a supply or ignition loss. Polling while AMP is off cannot rearm the elapsed timer.
- [x] **06** Preserve the stock PA13 debug window. [audio.txt](../target/n32g031/scenarios/audio.txt) checks released, asserted and host-released levels. An early host may still need A0 after handover.
- [x] **07** Repeated state queries leave an active PA13 deadline intact. F2 reads state without reinitializing the controller.
- [x] **08** A timed pulse, temporary silence and idle-source silence keep the latest PA13 deadline. Test both short-over-long and long-over-short. Power and forced silence have separate priority.
- [x] **09** Apply configured lag on AA 56. Explicit unmute also clears a pending restore after reversing, including duplicate commands.
- [x] **10** Measure the shutdown hold once from the mute edge for both saved and automatic requests. `audio_boundaries` checks the same 500 ms interval.
- [x] **11** Extend a host stop if power loss requires a longer lead. The power-state boundary still wins.
- [x] **12** Require a powered session, live host and state query for a rising edge. The parser counts a valid host frame as life. AA 60 releases startup mute independently.
- [x] **13** Retire elapsed lag and rest timers, bound ages of long-lived timestamps and calculate Android timeline differences modulo 2³².
- [x] **14** Document PB6 temporary duration and the additional 2050 ms on PA13. F2 shows the outstanding delay.
- [x] **15** Exercise A1 and A2 across both AA 70 host power cycling and suspend. Wait for A0 to release the host latch.
- [x] **16** Publish the [source command map](../specifications/head-unit.md#sound-source), aliases and ignored commands. `source_map` covers mapped commands in and out of calls.
- [x] **17** Check a quick return to idle, repeated selection and short call against the delayed radio notification. The comparator separately checks response order.

## Android companion

[AudioControl](../android/src/org/openfyt/companion/AudioControl.java) handles dashboard intent and acknowledgements. [MainActivity](../android/src/org/openfyt/companion/MainActivity.java) owns configuration transactions. [AudioData](../android/src/org/openfyt/companion/AudioData.java) handles profiles, merging and reports.

- [x] **18** Send absolute F1 05 commands on extended firmware. Legacy devices get a labeled relative toggle. Do not retry toggles.
- [x] **19** Require a baseline, read current policy again and merge edits by field and flag. Calculate installation profiles against fresh data. Reject conflicting source and gain slot edits.
- [x] **20** Check acknowledgements and read back policy and audio options. Report memory verification separately from flash. Save pending stays visible while the board defers a write.
- [x] **21** Preserve the full 0–255 range for lead and lag, including unrelated changes to another field.
- [x] **22** Use zero for stock lag. Explicit 9 ds has different behavior at host startup.
- [x] **23** Reload and verify policy after reset. Independent audio options retain their own reset path.
- [x] **24** Separate USB queue admission, acknowledgement, timeout, rejection and observed output. Cancel outstanding configuration work on disconnect or detected restart.
- [x] **25** Display PB6 and PA13 separately. Export gate details, panel AVDD step, mute mask, preference and commanded amplifier state.
- [x] **26** Show unknown before synchronization. Expire stale state and read the buzzer setting from the MCU.
- [x] **27** Queue USB writes away from the UI thread and bind them to the intended connection. Invalidate queued audio and configuration requests on timeout, disconnect or restart. Report a short transfer without replaying it.
- [x] **28** Explain stock startup, holds, temporary mute, independent beep and the reverse warning in controls and [user guide](user-guide.md#sound-and-amplifier).

## Board, diagnostics and tests

- [x] **29** Update PF0 and PF1 as a pair. The board test checks all 16 transitions and release on sleep.
- [x] **30** Prioritize IR over the buzzer, resume only the outstanding interval and bound flash deferral. Disable cancels remaining tones.
- [ ] **31** Measure actual bias on released PB13, PA13, PB7 and PF0/PF1 (AVDD) lines, sleep current and wake transients. The [bench plan](audio-board-validation.md) lists the instruments and acceptance evidence. The emulator verifies the change to input mode only.
- [x] **32** Extend F2 with user preference, host wait, PA13 ownership and cause, amplifier phase, remaining times, source, standby, save status, panel AVDD step and extra reasons. Preserve prefix readers.
- [x] **33** Keep a 40-entry millisecond audio timeline and separate counters. The ordinary event log remains available for faults.
- [x] **34** Label user mute cleared separately from audible sound. Decode defaults, timing, masks and event arguments in the CLI. The capture test pairs ignition off with mute cleared. The control test checks the event and the absolute reply.
- [x] **35** Replace the obsolete reserved test. Assert upper limits and rejection for fields 17–20 and reject offset 24.
- [x] **36** Compute the foreign-record CRC from the encoded size. Test both the short and full layouts without allowing a save to erase foreign records.
- [x] **37** Check amplifier rise numerically relative to the request. [Synthetic tests](../target/n32g031/tests/audio_compare_test.py) reject a 60-second rise and missing requests or edges.
- [x] **38** Include the preparation phase in comparison keys and reject duplicate insertion.
- [x] **39** Compare the audio sequence before general debounce. Negative tests inject extra 1, 10 and 700 ms pulses, reversed edges and reordered or repeated replies.
- [x] **40** Add replayable pin and mute-mask assertions. [Scenario tests](../target/n32g031/tests/scenario_test.py) replay the generated edges and prove that an inverted amplifier edge fails.
- [x] **41** [JVM tests](../android/test/CompanionTests.java) exercise repeated taps, external mute, stale replies, stale snapshots, short writes, boot count and uptime changes, reset readback, flag conflicts and profile backups. The decoder test checks every F2 prefix length through 70 bytes, including incomplete 69-byte frames. Android UI and USB hardware checks are listed below.
- [x] **42** Round-trip the saved (now inert) gain fields and amplifier through the four settings layouts, imported settings, damaged records and policy fallback. Vary both fields between successive records. Simulated clean and torn writes must return the entire old or new record. Corrupting the newest page must restore the matching stored values.

## Additional features and open verification

- [x] Silence diagnostics, millisecond timeline, replay, counters, installation profiles, audio backup and restore. The retired per-source/call/reverse gain and gain-mute fields round-trip as inert bytes; real per-source volume balancing, EQ and balance/fade are handled by Android/DSP, not MCU GPIO.
- [x] Foreground Android reverse ducking requests transient audio focus. It leaves the system volume setting untouched. Device behavior depends on focus policy and the media player.
- [ ] Test live Android focus with music, spoken navigation, calls, a player that pauses, manual volume changes, focus denial, disconnect and foreground loss. Verify USB detach during both configuration writes and compare the next live read with the intended edits.
- [x] Find out what `0B 05` does. It is the LCD panel's AVDD supply, not a gain, so the gain options no longer act.
- [ ] Measure output voltage, clipping, noise and transitions with an appropriate load. No automatic increase in volume is implied by a code.
- [ ] Identify actual amplifier fault, current and temperature feedback before enabling protection based on those readings. Supply ADC and SoC temperature do not measure those quantities.
- [ ] Identify the codec or DSP, owning service, routing and supported controls before implementing EQ, balance, fader, crossovers, subwoofer controls, timing, limiting or microphone processing. The existing source and GPIO interfaces do not provide those operations.

## Verification by finding

Each row above uses the original audit number. The table identifies where to repeat the checks. UI review means reading the Android code and exercising the underlying JVM logic. Touch input, real USB transport and analog outputs require a device.

| Findings | Evidence |
| --- | --- |
| 01, 02, 07, 09, 11 | `audio_regressions` exercises late ON, the supply sweep, overlapping mute deadlines, lag and extended shutdown. |
| 03, 29, 30 | `board_audio_test.py` runs the built image through handovers, gain changes and buzzer contention. |
| 04, 05, 08, 10, 15, 17 | `audio_boundaries` checks startup, timer order, saved and automatic holds, host power cycles and delayed replies. |
| 06 | `scenarios/audio.txt` tracks PA13 through debug release and host control. |
| 12, 13, 14 | `amp_gate`, `audio_regressions`, `audio_state` and the companion timeline test cover eligibility, expiry, wrap and temporary mute. |
| 16 | `source_map` and the stock source-command comparison cover codes and aliases. |
| 18, 24, 26, 27, 41 | `CompanionTests.audioControl` uses a fake port and manually fired timers. Review the writer in `SerialLink` and the activity lifecycle separately. |
| 19, 20, 21, 22, 23 | Review `MainActivity.handleWrite` and `handleAudioWrite` alongside the JVM merge, bounds and policy tests. `extensions` checks reset independence and `audio_boundaries` checks deferred saving. |
| 25, 28 | Review the dashboard, policy screen, exported GPIO values, guide and protocol against F2 decoding. |
| 31 | Only the pin direction is emulated. Record measured values in the bench plan before closing. |
| 32, 33 | `audio_state`, `audio_history` and the CLI trace and statistics commands cover diagnostics and history. |
| 34 | `bench_test.py` and `control_test.py` check capture and live command labels. |
| 35, 36, 42 | `extensions`, `storage` and `import_test.c` check bounds, record versions, fallback, imported values and interrupted saves. |
| 37, 38, 39 | `audio_compare_test.py` injects erroneous timing, duplicate keys, extra pulses and reordered replies. Run the stock comparisons separately. |
| 40 | `scenario_test.py` checks replay and a deliberately inverted expectation. The `playing` fixture asserts PB6, PA13 and PB13 together. |

## Repeatable checks

From the repository root, use a Python interpreter with the project's emulator dependencies. The stock comparison additionally needs a locally supplied original image.

```sh
cmake -S . -B build/audio -DOPENFYT_EMULATE=ON -DPython3_EXECUTABLE="$(command -v python3)"
cmake --build build/audio -j4
ctest --test-dir build/audio --output-on-failure -R 'n32g031-(core|import$|audio-compare|scenarios|board-audio|startup)'
python3 target/n32g031/tests/compare.py build/audio/n32g031/openfyt.bin "$STOCK_HEX" --only 'sound:'
bash android/build.sh
```

The Android build produces a debug-signed APK. Board testing, installation and firmware updates are separate from these checks.
