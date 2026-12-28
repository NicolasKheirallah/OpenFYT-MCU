# Deliverable 13 — Independent Checkoff: Six New Feature Additions

**Scope:** branch `impl/audio-architecture-backlog` in isolated worktree
`/Users/nicolaskheirallah/Documents/GitHub/OpenFYT-MCU/.agents/worktrees/openfyt-audio-impl`,
reviewed against worktree `HEAD` `231af6b` (baseline `b2c5836` production tree; `231af6b` adds only docs).
**Reviewer role:** independent quality gate. No production source, firmware, config, test, CI or Java file was
edited by the reviewer; only this checkoff record is owned by the reviewer. All builds and harnesses ran in
fresh `/tmp/feat-review*` directories.

**Authorized working-tree change set:** `git status --short --untracked-files=no` lists exactly 9 modified files
(`android/src/org/openfyt/companion/{AudioData,AudioScreen,MainActivity,ReverseDucking}.java`,
`android/test/CompanionTests.java`, `target/n32g031/app/{audio.c,core.c,core.h,core_internal.h}`) plus 2 new
Java files (`AmpTimingWizard.java`, `BuzzerPatternScheduler.java`). No other files touched.

## Verification battery (frozen final tree, `/tmp/feat-review-final`)

| Check | Command | Result |
|---|---|---|
| Fresh CMake build (Clang, `OPENFYT_EMULATE=ON`, Python 3.13) | `cmake -S . -B /tmp/feat-review-final -DOPENFYT_EMULATE=ON -DCMAKE_C_COMPILER=clang -DPython3_EXECUTABLE=/Library/Frameworks/Python.framework/Versions/3.13/bin/python3 && cmake --build ... -j 4` | PASS, `44912 bytes of application, 3216 below the limit of 48128` |
| Full CTest suite | `ctest --test-dir /tmp/feat-review-final --output-on-failure -j 4` | **36/36 PASS** (439.45 s, including `n32g031-integrity`, `n32g031-image`, `n32g031-features-image`, `n32g031-budget`) |
| Audio compare vectors | `python3 target/n32g031/tests/audio_compare_test.py -v` | `Ran 12 tests ... OK` (12/12) |
| Audio conformance vectors | `python3 target/n32g031/tests/audio_conformance_test.py` | `Ran 9 tests ... OK` (9/9) |
| Board audio pins | `python3 target/n32g031/tests/board_audio_test.py /tmp/feat-review-final/n32g031/openfyt.bin` | `ok handovers`, `ok gains`, `ok buzzer` |
| Command / live conformance | `python3 target/n32g031/tests/commands_test.py /tmp/feat-review-final/n32g031/openfyt.bin` | `F1-F6 replies ok, features=0x00FFFFBF`; `audio conformance ok: F2=70 F3=25 mask=0x00FFFFBF audio-log=True` |
| Scenario suite | `python3 target/n32g031/tests/scenario_test.py /tmp/feat-review-final/openfyt-scenario` | `scenarios: ok, 9 files`; sum of runner's `passed, N checks` = **114/114** |
| Flash/RAM guard (default Clang) | `python3 .github/workflows/check_flash_budget.py /tmp/feat-review-final/n32g031/openfyt.bin ...elf` | `flash 44912 B (margin 3216 B of 48128 B; size text 44896 B); NOBITS 5180 B (.bss 5152 B + .noinit 28 B) + 1536 B stack = 6716 B (margin 1460 B of 8176 B)` |
| Pristine baseline (`git archive HEAD`) | `build.py /tmp/feat-review-head` + `check_flash_budget.py` | `44908 B flash (margin 3220 B; text 44892 B); NOBITS 5180 + 1536 = 6716 B` |
| Flash/RAM guard (Clang + `settings.example.json`) | `build.py /tmp/feat-review-settings --compiler clang --settings target/n32g031/settings.example.json` + guard | `45304 B flash (margin 2824 B); 6716 B RAM+stack`; conformance `F2=70 F3=25 mask=0x00FFFFBF` |
| Opt-in MCU macros build + guard | `build.build(...)` with `OPENFYT_AMP_CYCLE_MAX=3`, `WINDOW_MS=60000u`, `BACKOFF_MS=30000u`, `OPENFYT_SOURCE_MUTE_TABLE={0x01,30},{0x04,15},` + guard + `commands_test.py` | `45264 B flash (margin 2864 B); 6732 B RAM+stack`; `F1-F6 replies ok, features=0x00FFFFBF`; conformance OK |
| Opt-in functional host harness | `/tmp/feat-optin-test.c` compiled with the opt-in macros against `core.c`/`audio.c`/`power_mgr.c` | `OPT-IN OK`: source codes 1/4 → 300/150 ms, unmatched code 2 → global 200 ms; 3 edges/60 s → inhibit + `amp_blocked` + 30 s backoff, restart allowed after window slides |
| Companion JVM suite (per `android/build.sh`) | `javac --release 8` + `PowerTests` + `CompanionTests /tmp/feat-review-final/n32g031/Stm32ud.bin` | `PowerTests passed with N32 core`; `Validated real OpenFYT image: ... (176 blocks)`; `CompanionTests: all assertions passed` |
| Full Android compile (per `android/build.sh`, output in `/tmp/feat-android-review`) | `aapt2 compile/link` + `javac --release 8 -cp android.jar ... src/org/openfyt/companion/*.java` | `ANDROID COMPILE OK` |

**Exact flash/RAM delta vs baseline (`b2c5836`, 44,908 B / 6,716 B):**
- **Default stock build: +4 B flash, +0 B RAM+stack** (44,912 B / 6,716 B). Clang + example settings:
  45,300 → 45,304 B (**+4 B / +0 B**). The +4 B is the constant `source_mute_tenths()` sentinel table
  compiled even when `OPENFYT_SOURCE_MUTE_TABLE` is empty; it changes no runtime behavior.
- **Opt-in `OPENFYT_AMP_CYCLE_MAX=3` + source mute table:** 45,264 B / 6,732 B =
  **+356 B flash / +16 B RAM+stack** vs baseline (**+352 B / +16 B** vs default). All well inside
  48,128 B flash / 8,176 B RAM limits (2,864 B flash / 1,444 B RAM margin even with opt-in enabled).
- Companion-only features: **0 B MCU flash / 0 B MCU RAM**.

## Reviewer findings raised and fixed before sign-off

1. **Reverse-profile verification gating (`feat-companion`, fixed):** `MainActivity.java:1257-1263` originally
   called `coalesceDone.run()` whenever `readbackOptionsOk` was true; for `onReverseProfile`
   (`coalesceOptions == null`) a failed policy RAM readback would still mark the reverse profile/focus
   preference as verified in the UI. Fixed at `MainActivity.java:1261` to
   `if (readbackPolicyOk && readbackOptionsOk && coalesceDone != null) coalesceDone.run();`. Re-verified by
   JVM suite and Android compile.
2. **Source-mute table example used command bytes instead of source codes (`feat-mcu`, fixed):**
   `core_internal.h:28` originally gave `-DOPENFYT_SOURCE_MUTE_TABLE="{0x12,30},{0x14,15},"`, but
   `source_mute_tenths()` (`core.c:630-635`) receives the reported source code from `source()`
   (`core.c:643`), not the `01 00 <cmd>` byte; `core.c:683-684` maps command `0x12` → source `0x01` and
   `0x14` → source `0x04`. Copying the old example silently fell through to the global duration. Fixed at
   `core_internal.h:31-38`: example now `{0x01,30},{0x04,15},` with explicit command-vs-reported-source
   distinction and no guessed radio/BT/media names. Independently reproduced with `/tmp/feat-optin-test.c`.

**Non-regression note:** `board_audio_test.py` fails its buzzer-save assertion (`AssertionError: []` at
`board_audio_test.py:139`) when run against `--settings target/n32g031/settings.example.json`. Reproduced
identically on pristine `HEAD` `231af6b` example-settings image (`45300 B`); pre-existing, not caused by
these six features. Default images and all CTest targets pass `board_audio_test.py`.

## Feature checkoff

Status key: **PASS** = software implementation and verification complete; **PARTIAL** = software complete and
verified, explicit live/bench remainder gated; **FAIL** = missing or broken.

| # | Feature | Status | Exact file:line evidence | Default-off / stock-equivalence verdict | Flash/RAM cost | Test output | Required hardware / bench gate |
|---|---|---|---|---|---|---|---|
| 1 | **Amplifier cycling protection** (MCU opt-in) | **PASS** | `core_internal.h:17-28,100-102` (`OPENFYT_AMP_CYCLE_MAX=0`, `WINDOW_MS=60000u`, `BACKOFF_MS=30000u`, `#if`-guarded prototypes); `core.h:9-16,222-227` (ring `cycle_at[4]`, `cycle_count`, `cycle_hold` only when enabled); `audio.c:30-35,37-82,84-89` (`amp_cycle_recent`, `amp_cycle_prune`, `audio_amp_cycle_edge`, `audio_amp_cycle_gate`, `audio_amp_start_allowed`); `core.c:2013-2016` (AMP ON rising edge), `core.c:2082-2084` (`outputs()` gate) | Default `0` = compiled out; `AudioLog` unchanged, no pin/gain/wire/event changes; verified via 36/36 CTest, 114/114 scenarios, `commands_test.py`, `audio_compare_test.py`, `audio_conformance_test.py` | Default **+0 B**; opt-in **+352 B flash / +16 B RAM+stack** vs default (+356 B / +16 B vs baseline) | 36/36 CTest; 12/12 audio compare; 9/9 conformance; `F2=70 F3=25 mask=0x00FFFFBF`; opt-in host harness `OPT-IN OK`; opt-in image 45,264 B / 6,732 B | AIP-005/006 bench: confirm amp turn-on/off cycle count, backoff and protection response on real amplifier before enabling `OPENFYT_AMP_CYCLE_MAX > 0` in a release |
| 2 | **Source-specific mute timing** (MCU opt-in table) | **PASS** | `core_internal.h:29-41` (empty default, explicit reported-source-code documentation, no radio/BT/media name guesses); `core.c:628-635` (`source_mute_tenths()` with `{NONE,0}` sentinel, 0xFF = no match); `core.c:643-645` (matched code overrides `source_mute_10ms`, unmatched keeps global) | Empty table by default; every source falls through to `c->set.audio.source_mute_10ms`, identical to stock; no configuration schema or `F0`-`F4` wire change | **+4 B flash / +0 B RAM** default (sentinel table); opt-in table included in the 45,264 B / 6,732 B opt-in image | 36/36 CTest; 114/114 scenarios; default `commands_test.py` conformance OK; opt-in harness measured 300/150/200 ms for codes 1/4/2 | AIP-002/bench: identify actual vehicle reported source codes (`01 00 04`, `specifications/head-unit.md:159-177`) and scope the per-source mute transient before populating the table |
| 3 | **Anti-pop sequencing profiles** (Stock/Gentle/Fast) | **PARTIAL** (software PASS; pop benchmark gated) | `AudioData.java:27-36,168-188` (`ANTIPOP_PROFILES`, `ANTIPOP_LIMITS`, `antiPopValues`, `antiPopPatch`, `antiPopProfile`, nine fields only: Policy 6,7,17,18 + Options 16,17,18,19,20 clamped to `core.c:50-55` and `audio.c:8-11`); `AudioScreen.java:85-92,350-358` (UI + explicit "starting points, not measured" warning); `MainActivity.java:587-591,960-972,1213-1220` (`writeCoalescedPatch`); `AmpTimingWizard.java:44-46` | Stock profile = all nine fields `0`; no default value changed on MCU or Android; sparse patch writes only changed bytes via verified `Write.COALESCE` dual RAM readback | **0 B** MCU (Android host only) | `CompanionTests.java:498-544` `antiPopProfiles()` PASS; `CompanionTests: all assertions passed`; Android compile OK | AIP-005/006 M1-M11 scope/audio-analyzer capture of PB6/PB13 turn-on/off transients; Gentle/Fast values are explicitly unmeasured starting points |
| 4 | **Amplifier timing wizard** (7 steps) | **PASS** | `AmpTimingWizard.java:28-91` (7-step dialog, back/cancel, per-step range check, live F2 gates, unmeasured warning); `AudioData.java:40-47,201-218` (`AMP_TIMING_MAX={150,150,100,255,100,50,50}`, `validateAmpTiming`, `ampTimingPatch`); `AudioScreen.java:50,61-64,94,282-284,295,317-331` (launch with live values, live gates, existing sliders untouched); `MainActivity.java:594-602` | No default change; applies only user-entered values through `writeCoalescedPatch` → `Write.COALESCE`; existing `AudioScreen` sliders and installation-profile/backup formats unchanged | **0 B** MCU (Android host only) | `CompanionTests.java:546-574` `ampTimingWizard()` PASS; `CompanionTests: all assertions passed`; Android compile OK | AIP-005/006 bench validation of any non-zero timing values chosen by an installer |
| 5 | **Configurable buzzer patterns** (Confirm/Double/Warning) | **PASS** | `AudioData.java:23,220-292` (`beepOff()` from F2 `audio_diag f` bit 4 / `beepEnabled()`, `buzzerPulses()` honoring `LONG_BEEP`/`WARN_BEEP`, `buzzerPatternFrames()` only `01 00 52`, `BuzzerSchedule` with `BEEP_PATTERN_GAP_MS=120 >= T_BEEP_AGAIN=100`, epoch-bound `send()`); `BuzzerPatternScheduler.java:1-38` (Handler adapter); `AudioScreen.java:113-120,277-281`; `MainActivity.java:135-137,605-612,658-667,1376` (cancel on invalidate/destroy) | No stock audible change unless a pattern button is pressed; never sends `01 00 53`/`54`, preserving `AUDIO_KEEP_BEEP` state; no Android stream-volume writes (AIP-025 negative scan in `CompanionTests.java:675-693`) | **0 B** MCU (Android host only) | `CompanionTests.java:576-643` `buzzerPatterns()` PASS (spacing, beep-off guard, 3 pulses, epoch cancellation); `CompanionTests: all assertions passed`; Android compile OK | Physical buzzer confirmation (2×/3× audibility, `>=100 ms` gap) on vehicle hardware; no stock behavior change |
| 6 | **Reverse audio profiles** (Mute / Focus ducking / Unchanged) | **PARTIAL** (software PASS; live focus matrix gated) | `AudioData.java:49,294-313` (`REVERSE_PROFILES`, `reverseProfile()`, `reversePolicyFlags()` bit-delta on `POLICY_REV_MUTE`); `ReverseDucking.java:27,39-42,47-67` (`onChange`, `setAvailable`, `setEnabled`); `AudioScreen.java:49,123-133,150-151,252,298-312,362-375`; `MainActivity.java:614-620,960-972,1213-1220,1261` (sparse policy bit-delta via coalesced write; `coalesceDone` gated on `readbackPolicyOk && readbackOptionsOk`); effective reverse from `F2` dig_in + `F5 00` bit5 (pre-existing AIP-024) | Default selector "Unchanged playback" = `POLICY_REV_MUTE` clear and companion focus ducking off, identical to stock; no MCU volume writes; no `F1 06` automation added; backup/restore and `F1 05` guards unchanged | **0 B** MCU (Android host only) | `CompanionTests.java:645-676` `reverseProfiles()` PASS; `CompanionTests: all assertions passed`; Android compile OK | AIP-024 live Android player focus matrix (music/nav/call/BT) and vehicle reverse CAN/F2 evidence; players may ignore `AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK` |

## Stock-default and preservation verdict

**Zero production behavior regressions under stock defaults.** Confirmed by:
- All six new features are opt-in or companion-initiated: MCU macros `OPENFYT_AMP_CYCLE_MAX=0` and empty
  `OPENFYT_SOURCE_MUTE_TABLE`; companion profiles/wizard/buzzer/reverse actions run only on explicit user input.
- No new `F0`-`F4` command bytes, no new event codes, no `FEATURE_BITS` change (`0x00FFFFBF`), no
  Policy/AudioOptions schema or default change, no gain/volume default change, no Android stream-volume writes.
- `source_mute_tenths()` contains no guessed radio/BT/media source-code meanings (`core_internal.h:31-38`
  explicitly requires hardware identification per AIP-002/bench gate).
- 36/36 CTest, 12/12 `audio_compare_test.py -v`, 9/9 `audio_conformance_test.py`, 9 scenario files /
  114/114 assertions, `board_audio_test.py` (handovers/gains/buzzer), `commands_test.py`
  (`F2=70`, `F3=25`, `F4 09 <= 249 B`, `F4 0A=35 B`, mask `0x00FFFFBF` unchanged), JVM power/companion
  suites against a real 176-block `Stm32ud.bin`, and full Android `javac` compile all PASS.
- `git status --short --untracked-files=no` shows only the 9 authorized modified files (plus 2 authorized
  new Java files); no firmware, config, test, CI or production file was edited by this reviewer.

**Remaining blockers to field/hardware sign-off (not software blockers):** AIP-002/004/005/006 physical
identity and bench acoustics, amp cycling/backoff and per-source mute hardware thresholds, audible buzzer
pattern check, and the live Android reverse focus matrix. **Software gate verdict: 4 PASS, 2 PARTIAL, 0 FAIL.**
