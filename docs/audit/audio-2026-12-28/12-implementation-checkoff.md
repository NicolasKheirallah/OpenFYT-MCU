# Deliverable 12 — Independent Implementation Checkoff

**Scope:** branch `impl/audio-architecture-backlog` at `40034a8` in isolated worktree
`/Users/nicolaskheirallah/Documents/GitHub/OpenFYT-MCU/.agents/worktrees/openfyt-audio-impl`.
**Reviewer role:** independent quality gate; no production source, firmware, config, test or CI files edited
by the reviewer. Only this checkoff record is owned by the reviewer.

**Acceptance basis:** `08-improvement-backlog.md` (AIP-001..045), `10-implementation-roadmap.md`,
`09-feature-preservation-matrix.md`, and the lead's implementation assignments.

**Authorized change set confirmed:** `git status --short --untracked-files=no` lists exactly 21 modified
files: `.github/workflows/test.yml`, `CMakeLists.txt`, `android/src/org/openfyt/companion/{AudioControl,AudioData,AudioScreen,DashboardScreen,MainActivity,PollLoop,ReverseDucking,SerialLink}.java`, `android/test/CompanionTests.java`, `docs/audio-board-validation.md`,
`docs/flash-budget.md`, `target/n32g031/app/{audio.c,audio.h,board.c,core.c,power_mgr.c}`,
`target/n32g031/tests/{audio_compare_test.py,commands_test.py,core_test.c}`.
New files: `.github/workflows/check_flash_budget.py`, `target/n32g031/tests/audio_conformance_test.py`,
`docs/audit/audio-2026-12-28/11-vendor-android-evidence.md`, `docs/audit/audio-2026-12-28/README.md`,
`docs/audit/audio-investigation/`. The pre-existing `.gitignore` user edit
(`+docs/audit/*`) in the shared checkout was not reverted or touched by this branch.

## Verification battery (frozen integrated tree, isolated `/tmp/audio-review-final2`)

| Check | Command | Result |
|---|---|---|
| Fresh CMake build (Clang, OPENFYT_EMULATE=ON) | `cmake -S . -B /tmp/audio-review-final2 -DOPENFYT_EMULATE=ON -DPython3_EXECUTABLE=/Library/Frameworks/Python.framework/Versions/3.13/bin/python3 && cmake --build /tmp/audio-review-final2 -j 4` | PASS, `44908 bytes of application, 3220 below the limit of 48128` |
| Full CTest suite | `ctest --test-dir /tmp/audio-review-final2 --output-on-failure -j 4` | **36/36 PASS** (after rebuilding `n32g031-image` once following the final `board.c` AIP-027 edit; see note below) |
| Audio compare + conformance | `python3 target/n32g031/tests/audio_compare_test.py -v` | `Ran 12 tests ... OK` |
| Board audio pin test | `python3 target/n32g031/tests/board_audio_test.py /tmp/audio-review-final2/n32g031/openfyt.bin` | `ok handovers`, `ok gains`, `ok buzzer` |
| Scenario suite | `python3 target/n32g031/tests/scenario_test.py /tmp/audio-review-final2/openfyt-scenario` | `scenarios: ok, 9 files` |
| Command/F1-F6 + live conformance | `python3 target/n32g031/tests/commands_test.py /tmp/audio-review-final2/n32g031/openfyt.bin` | `F1-F6 replies ok, features=0x00FFFFBF`; `audio conformance ok: F2=70 F3=25 mask=0x00FFFFBF audio-log=True` |
| Control tool simulated report | `python3 target/n32g031/control.py sim:/tmp/audio-review-final2/n32g031/openfyt.bin report` | `OpenFYT up 8 s, 1 starts, 0 faults ... 2520 bytes of stack free` (stack high-water 3,016 B; floor 1,536 B) |
| Companion JVM suite (per `android/build.sh`) | `javac --release 8 ... && java -ea ... PowerTests && java -ea ... CompanionTests /tmp/audio-review-final2/n32g031/Stm32ud.bin` | `PowerTests passed`; `Validated real OpenFYT image: 2026.12.28 12:48:46 ... (176 blocks)`; `CompanionTests: all assertions passed` |
| Full Android APK source compile | `aapt2 compile/link` + `javac --release 8 -cp android.jar ... src/org/openfyt/companion/*.java` | `ANDROID COMPILE OK` |
| Flash/RAM budget guard (Clang) | `python3 .github/workflows/check_flash_budget.py /tmp/audio-review-final2/n32g031/openfyt.bin ...elf` | `flash 44908 B (margin 3220 B of 48128 B; size text 44892 B); NOBITS 5180 B (.bss 5152 B + .noinit 28 B) + 1536 B stack = 6716 B (margin 1460 B of 8176 B)` |
| Flash/RAM budget guard (GCC) | `python3 target/n32g031/build.py /tmp/audio-review-final2-gcc --compiler gcc && python3 .github/workflows/check_flash_budget.py ...` | `44672 B (margin 3456 B); NOBITS 5180 + 1536 = 6716 B (margin 1460 B)` |
| Flash/RAM budget guard (Clang + example settings) | `python3 target/n32g031/build.py /tmp/audio-review-final2-clang-settings --settings target/n32g031/settings.example.json && python3 ...` | `45300 B (margin 2828 B); NOBITS 5180 + 1536 = 6716 B (margin 1460 B)` |
| Guard negative test | synthetic 48,129 B `openfyt.bin` | exit 1 with `1 B over the 48128 B release budget` and `See docs/flash-budget.md` |
| Pristine HEAD `40034a8` baseline | `git archive HEAD` → `/tmp/audio-review-head-build` | `openfyt.bin` 43,932 B, text 43,912 B, bss 5,156 B, flash margin 4,196 B, stack 3,016 B / floor 1,536 B |

**Mid-run race notes (resolved, not product defects):** an earlier provisional ctest run overlapped live
implementer edits and reported `n32g031-core`, `n32g031-image`, `n32g031-features-image`,
`n32g031-bus`, `n32g031-integrity` failures; `impl-core` fixed the underlying AIP-015/AIP-018/AIP-011
regressions and the `core_test.c:2621/2625` `uint8_t` overflow, after which the frozen-tree run passed
all 36 tests. A single later `n32g031-integrity builds_and_ids` failure was caused by `version_text()`
embedding the newest source mtime: the final `board.c` AIP-027 patch landed after that image was built,
so `builds_and_ids` compared a 12:56:12 build against a 12:48:46 image. Rebuilding `n32g031-image`
and rerunning `n32g031-integrity`, `n32g031-board-audio`, `n32g031-image` gave 3/3 PASS.

## Checkoff per approved proposal

Status key: **PASS** = acceptance criteria met and independently verified; **PARTIAL** = software portion
verified, explicit hardware/live/optional portion remains gated; **FAIL** = missing or broken;
**BLOCKED-HW** = requires physical bench/device evidence.

| ID | Status | Exact evidence (file:line, test output) | Stock-default compatibility | Preservation-matrix impact |
|---|---|---|---|---|
| **AIP-001** | **PASS** | `docs/audit/audio-2026-12-28/11-vendor-android-evidence.md:10-28` and `docs/flash-budget.md:5-20` now cite authoritative branch HEAD `40034a8` (43,932 B / text 43,912 / bss 5,156 / margin 4,196 / stack 3,016, floor 1,536) and label `72bb4d6` (44,200 / 44,180 / 3,928) historical; `build-m0`/`build` labeled stale. Independently reproduced via `git archive HEAD` isolated build. Baseline discrepancy was caught by reviewer and corrected by `impl-tests-docs` and `impl-ci`. | No production change (docs only) | None; establishes trustworthy baseline for rows 2, 4, 12, 14 |
| **AIP-003** | **PARTIAL** (host vectors PASS; live stock capture **BLOCKED-HW**) | `target/n32g031/tests/audio_compare_test.py:43-48` loads `audio_conformance_test.py`; `audio_conformance_test.py:238-275` adds golden stock-vs-OpenFYT zero-diff vectors (`amp after start`, `mute and beep`, `amp and ignition off`, `gain 0B 05`) and perturbed-diff negative controls. `audio_compare_test.py -v`: 12 tests OK. Passive live stock USART1 capture across all 18 lifecycle scenarios not performed (no stock unit/bench). | No production change (host test only) | Rows 3 (gain), 4 (amp), 6 (routing), 12 (host link), 14 (OEM amp): digital vectors preserved; physical stock traces still required |
| **AIP-009** | **PARTIAL** (conformance PASS; SWD stock decode **BLOCKED-HW**) | `audio_conformance_test.py:64-93` golden Policy/AudioOptions limits and 16-combination `FEATURE_*` mask matrix; `:141-236` golden `F2` (70 B), `F3` v1/v2, `F4 09` (249 B, 60000→20000 ring wrap), `F4 0A` (35 B) frames; `:278-311` `conformance(image_bytes)` invoked via `commands_test.py:49-51` and `target/n32g031/build.py:268` on every build (including all 16 `--without` variants in `n32g031-features-image`). `import.c` 248 B @ `0x0800F000` read-only SWD stock settings decode not added. | No production change (test only) | Rows 2 (presets/schema), 4, 12; `F2`/`F4` prefix readers preserved |
| **AIP-010** | **PASS** | `audio.c:33-35` `audio_amp_start_allowed()` = `PWR_RUN && alive && ready && !amp_off_at && audio_up()`; `audio.c:49-52` `audio_amp_state()` and `core.c:2067` `outputs()` both use it. `core_test.c:1102-1104` expects `AMP_INHIBITED && be(d+62)>0`; `core_test.c:2572-2582` `check_amp_diag()` asserts predicate/diag agreement across tests. `ctest n32g031-core` PASS. | Identical PB13 edges; only `F2[59]` truthfulness under rest/gating | Row 4 (`U/O/E/T`): preserved; diagnostics no longer contradict PB13 |
| **AIP-011** | **PASS** (software; pop transient bench **BLOCKED-HW**) | `core.c:2015-2021` `core_amp_off_hold()` sets `c->out.unmute=PIN_LOW` before `amp_drive(c,false,AMP_POWER)` and cancels pending `amp_off_until`; `power_mgr.c:314` `rest()`, `:455` `ask_suspend()`, `:259` `supply_failed` all funnel through it. `board.c:610-618` `_Static_assert(MAP_UNMUTE<MAP_AMP,"PB6-before-PB13 ordering")`. `outputs()` mute-lead `amp_hold()` preserved. `ctest n32g031-core`, `n32g031-power`, `n32g031-board-audio` PASS. | Stock default `mute_lead_ds=0`, `amp_off_ds=0` → unchanged timing; bench-gated configured lead remains unmeasured | Rows 4, 6, 16: PB6-before-PB13 ordering asserted; physical pop claim deferred to AIP-005/006 |
| **AIP-012** | **PASS** | `core.c:2001-2006` boot `EVT_AMP(AMP_POWER)` suppressed by `if(!on && !c->booted && !c->audio.amp_starts) return;` (owned by `impl-core` per lead clarification); `audio.c:61-63` stale `QUIET_REVERSE`→`QUIET_NONE` in `audio_quiet_cause()`, `audio.c:85` cleanup in `audio_record()` (owned by `impl-audio`). `core_test.c:2585-2599` asserts no `EVT_AMP` on boot and real `AMP_ON`/`AMP_HOST` events after start/stop. | Diagnostics only; no pin or timing change | Row 4, 12: `F3` event log cleaner; `F2` `QUIET_*` cause accurate |
| **AIP-013** | **PASS** | `audio.c:49-52` `AMP_INHIBITED` + `*remaining=amp_rest_left(c)` surfaced in `F2[62..63]`; `core.c:2213` `AUDIO_AGE_OFFSETS`; `audio.c:61-63` quiet-cause cleanup; `AudioData.java:254-270` companion explanations; `audio_conformance_test.py:142-170,278-311` verifies `F2` 70 B layout. | `F2`/`F4 09` prefix/wire format unchanged; only inhibited/resting values improved | Rows 4, 12: poll-free amp timers vs repeated `F2` preserved (no rearm of `amp_at`) |
| **AIP-014** | **PASS** | `audio.h:18` `AUDIO_AGE_OFFSETS` includes `Core.audio.muted_at` and `Core.amp_off_at`; `core.c:2213` adds them to `hold_ages()`; `audio.c:25-30` `amp_rest_left()` clamps `gone>0x40000000u`; `audio.c:43` clamps `gone>warm`; `audio.c:117` clamps `a->muted_at`. `core_test.c:2604-2612` 2^32 wrap test checks `longest_mute == 0x40000000u`. `ctest n32g031-core` PASS. | No change before 2^31 ms age; 49.7-day wrap safety only | Row 11 (SWC/keys), 12 (host link), 4 (amp rest): long-uptime diagnostics safe |
| **AIP-015** | **PASS** | `board.c:452-458` `take_edges(volatile uint8_t*, uint8_t need)` with `IRQ_DISABLE`/read/conditional clear/`IRQ_ENABLE`; `:560` `host_edges>=7`, `:571` `bus_wake_edges>=3`, `:467,:484` atomic clears on sleep/wake transitions; `:38,:540-551` `wake_arm_faults`, 3-strike `HOST_ARM_FAIL_MAX`, 1 s `HOST_ARM_RETRY_MS`, `EVT_WAKE_REFUSED(SHUT_FAULT)`. `ctest n32g031-bus`, `n32g031-image`, `n32g031-scenarios` PASS. | Wake thresholds 7/3 unchanged; no lost edges on partial bursts | Row 12 (suspend/wake) preserved; arming fault diagnostics added |
| **AIP-016** | **PARTIAL** (code gated off pending bench; **BLOCKED-HW** threshold) | `board.c:35-36` `OPENFYT_ADC_FRESH_MS` default `0`, `:585-588` DMA CH1 TCIF1 scan timestamp → `in->supply_failed`; `power_mgr.c:254-261` `converter_fault`, `silence(QUIET_POWER)`, `out.unmute=PIN_LOW`, `core_amp_off_hold()`; `core.c:2070-2071,2096,2306-2307` safe mute/amp hold and flash inhibit. `core.h:144` `supply_failed` field. Default off; no emulator test with `OPENFYT_ADC_FRESH_MS > 0`. | Default 0 = stock-identical; opt-in only after AIP-005 bench threshold | Rows 3, 4, 16: safety inhibit designed, physical false-positive threshold unverified |
| **AIP-017** | **PARTIAL** (opt-in default off; no enabled-macro test) | `core.c:13-15` `OPENFYT_HOST_READY_LIMIT_MS` default `0`; `:2309-2328` `not_ready_watch()` with `core_prompt()` + `log_event(EVT_HOST_RESTART,3)` and `OPENFYT_HOST_READY_PROMPT_MS=3000`; `:2402-2403` tick call. | Default 0 = stock host power-cycle policy unchanged | Row 12 (host link): recovery available opt-in, not active by default |
| **AIP-018** | **PASS** | `power_mgr.c:20-24` `FIRED_*` + `edge_fired`; `:283-286` low notice, `:470-473` off notice, `:540-545` wake key/supply use `>=` with fired guards; resets in `power_init():564`, `enter():319`, `resume():386`. `core_test.c:2613-2619` skipped-tick `c.now=c.off_since+T_OFF_NOTICE+1` test + `zero_notices()==1`. `ctest n32g031-core`, `n32g031-power` PASS. | Identical edges at normal 1 kHz cadence; resilient to skipped ticks | Rows 4, 12, 16: deterministic antenna/zero-notice/wake edges under jitter |
| **AIP-019** | **PASS** | `power_mgr.c:316-320` `enter()` sets `power`/`since`, `compiler_barrier()`, resets `edge_fired`/`suspend_reply_phase`; `:361` `power_off()` uses `enter()`; `:551-560` strict `0x5F`(phase 0)→`0x61`(phase 1)→`0x62`(phase 2) gating. `ctest n32g031-core` (`suspend_frames` and `audio_hardening`), `n32g031-scenarios` PASS. | Stock `AA 5F/61/62` handshake order preserved; duplicate/out-of-order replies ignored | Row 12 (suspend/wake), 11 (SWC) preserved |
| **AIP-020** | **PASS** | `core.c:10-11` `OPENFYT_7F_GRACE_CAP_MS=3600000u`; `:1259-1270` `0x7F` grace capped to 24 h only with battery-protection `PowerPolicy` (`PWR_FLAG_SLEEP_ADC|PWR_FLAG_LOW_BATT_DEEP`), `max(rap,3600000)`; `:2370-2388` `T_FRAME` resync at next `0x88 0x55` candidate; `:1286-1310` bounded parse. `core_test.c:2621-2629` verifies uncapped stock-policy grace and capped battery-protection grace. `ctest n32g031-core`, `n32g031-image` (`busy_link`, `erase_latency_rx`) PASS. | Stock default policy uncapped (no behavior change); cap applies only to explicit battery-protection policy | Row 12 (host link), 4 (amp): faster recovery from malformed frames |
| **AIP-022** | **PASS** | `PollLoop.java:61-85` `SnapshotSchedule` (2000/500/15000 ms); `AudioControl.java:52-65` `isRestart` + `invalidateWrites`, `:105-118` short-write/timeout invalidation; `AudioData.java:26-37` `WriteEpoch`; `SerialLink.java:378-399` `epoch()`, `invalidateWrites()`, epoch-bound `send()`, `:423,:463,:470` reader/close checks; `MainActivity.java:115-134` unified F2 scheduler, `:531` epoch-bound `sendCommand`, `:935-944` epoch-bound `request()`, `:1434/1443/1534` invalidation; `CompanionTests.java:352-425`. JVM suite PASS. | Companion only; no MCU wire change | Row 12 (host link): stale replies/queued writes across USB disconnect/restart eliminated |
| **AIP-023** | **PASS** | `AudioData.java:124-126` `mergePolicy`, `:129-143` RAM-vs-async-flash `verification()`, `:145-165` `isUserMuteCommand`/`isHostUp`/`isHostAmpOff`/`hostUpClearsUserMute`; `AudioControl.java:133-141`; `MainActivity.java:881-899` `writeBoth → Write.COALESCE`, `:1085-1179` `handleCoalesce`/`startCoalesceVerify` read-conditional-write-readback; `CompanionTests.java:427-467`. JVM suite PASS. | `F1`/`F4` wire format unchanged; RAM readback separated from async flash `settings_state` | Row 2 (presets) and row 6 (routing): transactional profile/restore, no F1 05 replay after `01 AA 56` |
| **AIP-024** | **PARTIAL** (software PASS; live focus matrix **BLOCKED-HW**) | `AudioData.java:23-24` `MANUAL_F1_06_ONLY`, `:257-270` `effectiveReverse`/`canDuck(d,CanStatus)` using `F5 00` `status_bits` bit5 via `OpenFytProtocol.CanStatus.vehReverse()`:714; `ReverseDucking.java:44,51-62,88-104`; `AudioScreen.java:216-219`; `MainActivity.java:116-128` 500 ms F2+F5 00 while armed, `:1560` `audioScreen.updateCanStatus(cs)`, `:810-816` manual `F1 06` guard; `CompanionTests.java:469-491`. JVM suite PASS. Live music/nav/call/BT focus matrix not run. | No MCU volume writes; foreground `AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK` only, no stream-volume calls | Rows 8 (reverse ducking), 13 (vehicle CAN `F1 06`): effective reverse now includes CAN/host bit5; live player cooperation unverified |
| **AIP-025** | **PASS** | Contract comments in `AudioData.java:9-15`, `AudioControl.java:6-10`, `ReverseDucking.java:11-16`; `CompanionTests.java:493-515` negative source scan forbids `.setStreamVolume(`, `.adjustStreamVolume(`, `.setStreamMute(`, `.setStreamSolo(` and asserts `AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK` + exactly one manual `F1 06` call site. JVM suite + full Android compile PASS. | Pure documentation + negative test; no behavior change | Rows 8, 9, 12: MCU GPIO/2-bit gain vs Android stream-volume/focus boundary enforced |
| **AIP-027** | **PASS** | `board.c:39` `SAVE_COOLDOWN_MS=20`, `MAX_SAVE_DEFER_MS=500`; `:890-897` `service_tick()` computes `audio_edge = core.amp_off_until || core.sound_due || core.lagging || core.amp_due`, defers save while active with immediate override at `core.power!=PWR_RUN` or 500 ms deadline, and enforces 20 ms cooldown; `handover()` still saves immediately. `ctest n32g031-image` (`settings_survive`, `power_cuts`, `handover`), `n32g031-preset-image`, `n32g031-control` PASS. | No stock-default change; only schedules ordinary saves during active audio edges within existing 500 ms limit | Rows 2 (presets/settings), 4, 16: torn-write/flash-interference guarantees preserved; silicon erase timing still unmeasured (AIP-005) |
| **AIP-030** | **PASS** | `core.c:8` `PARSE_CANDIDATES=8`, `PARSE_WORK=2048` per `parse()` call with `exhausted` deferral at `:1283-1310`; `:2370-2388` `T_FRAME` resync; `board.c:38,811` `RX_DRAIN_LIMIT=128` in `poll_rx()`. `ctest n32g031-core`, `n32g031-image` (`busy_link`), `n32g031-bus` PASS. | Normal traffic unaffected; bounded worst-case parse/RX-drain work | Row 12 (host link), row 11 (SWC): tick deadline protection under malformed `88 55` floods |
| **AIP-031** | **PASS** | `audio_conformance_test.py:76-93` 16-variant `FEATURE_*` mask matrix; `:95-139` policy/option golden limits; `:141-236` `F2`/`F3`/`F4 09`/`F4 0A` golden frames; `:278-311` live `conformance(image_bytes)`; wired into `commands_test.py:49-51` and `build.py:268` so every build (including all 16 variants of `n32g031-features-image`, GCC, example settings) runs conformance. `F2=70 F3=25 mask=0x00FFFFBF audio-log=True`. | Test-only; no production change | Rows 2, 4, 12: decoder/mask regressions caught across all built variants |
| **AIP-037** | **PASS** | `.github/workflows/check_flash_budget.py:12-15,59-92` (stdlib ELF32/ELF64 section reader, 48,128 B flash limit, 8,176 B RAM limit incl. 1,536 B stack floor); `CMakeLists.txt:126-141` `openfyt.elf` output, `n32g031-budget` ALL target + CTest; `.github/workflows/test.yml:64-69` CI step; `docs/flash-budget.md:5-20,114-133`. Verified: Clang 44,908 B (3,220 B margin), GCC 44,672 B (3,456 B), Clang+example settings 45,300 B (2,828 B), RAM+stack 6,716 B (1,460 B margin) on all three; synthetic 48,129 B fails with docs pointer. | No compiler flags, macros, linker script or firmware behavior changed | Enables safe future changes to rows 1-16 without unflashable images |

**Step 2A vendor Android evidence doc:** `docs/audit/audio-2026-12-28/11-vendor-android-evidence.md:1-167`
**PASS as read-only evidence.** Exact anchors for `ro.hardware.audio.primary=whale` (`:44`),
`audio.primary.whale.so` filename-only inventory (`:47-59`), devicetree `sound@0`/`sound@1`/I2S/PMIC
codec/Audio DSP nodes (`:60-76`), LSEC `FinalSound.java` 36-band EQ + module IDs (`:82-93`),
`Ipc786_FinalSound`/`Amp`/`FinalAmp` constants (`:95-103`), `customer_config.properties` `audio_module=AUTO`
(`:111`), and explicit caveats (`:113-167`: no HAL ELF bytes, no `dumpsys media.audio_flinger`/`lshal`,
2000×1200 vs 1280×720 package mismatch, missing LSEC signing key). Correctly concludes **AIP-002 remains
BLOCKED on physical discovery**, AIP-041/043 remain BLOCKED. No vendor settings or firmware were changed.

### Status totals (approved set + Step 2A doc)
- **PASS: 18** (AIP-001, 010, 011, 012, 013, 014, 015, 018, 019, 020, 022, 023, 025, 027, 030, 031, 037 + Step 2A doc)
- **PARTIAL: 5** (AIP-003, 009, 016, 017, 024) — each has a clearly gated hardware/live/opt-in remainder
- **FAIL: 0**
- **BLOCKED-HW: 0** among the approved implementation items themselves (their bench-gated sub-parts are itemized above)

## Explicitly NOT implemented (hardware / bench / later-phase gated)

| ID(s) | Reason / gate |
|---|---|
| **AIP-002** (bench/device identity) | **BLOCKED-HW.** Step 2A vendor evidence narrows search to `whale` HAL, `MODULE_BD3702/C32107/C7602/SPHE8288/SPHE8700`, `MODULE_AD83586B`, `audio_module=AUTO`, but no HAL binary, `dumpsys media.audio_flinger`, `lshal`, I2C/I2S capture, IC marking or analog GPIO measurement. No register map authorized. |
| **AIP-004** | **BLOCKED-HW.** Bench-measured board-map ID / capability mask requires AIP-002 + AIP-005; variant stamps remain acceptance-only. |
| **AIP-005** | **BLOCKED-HW.** `docs/audio-board-validation.md` gained the M1-M11 acoustic plan (`:26-43`), but no physical bench measurements, gain ΔdB / polarity / released-bias / pop table exist. |
| **AIP-006** | **BLOCKED-HW.** Same M1-M11 plan added as documentation only; no audio analyzer, scope traces, latency, THD+N, SNR, FR or soak data. |
| **AIP-007** | **BLOCKED-HW.** No amp fault/protect pin or bus identified; no protection logic enabled. |
| **AIP-008** | **BLOCKED-HW.** 18-scenario physical bench matrix not executed; digital tests only. |
| **AIP-021, 026, 028, 029** | Not in the approved implementation set (Phase 1/2 optimizations). `AIP-021`/`028` additionally bench-gated by AIP-005/006. |
| **AIP-032, 033, 034, 035, 036, 038, 039, 040, 043, 044** | Phase 3A/3B not implemented; gated on AIP-002/004/005 + AIP-037 + wire-format/profile work. No `F7` protocol, no unverified capability bits, no external amp/DSP control plane. |
| **AIP-041, 042** | Phase 4 acoustic realization on vendor/external DSP not implemented; **BLOCKED** on AIP-002/006 + LSEC signing key absence. |
| **AIP-045** | Phase 5 brand certification remains **BLOCKED** (no Harman Kardon / B&W / aftermarket hardware, CAN, gain or speaker-layout evidence in tree). |

## Production behavior regression verdict

**Zero production behavior regressions under stock defaults.** Verified by:
- 36/36 CTest suites (including `n32g031-core`, `n32g031-power`, `n32g031-import`, `n32g031-trial`,
  `n32g031-image`, `n32g031-features-image` across all 16 feature combinations, `n32g031-preset-image`,
  `n32g031-bus`, `n32g031-board-audio`, `n32g031-control`, `n32g031-integrity`, `n32g031-import-image`,
  `n32g031-trial-image`, `n32g031-budget`);
- `audio_compare_test.py -v` 12/12, `board_audio_test.py` (handovers/gains/buzzer),
  `scenario_test.py` 9/9, `commands_test.py` (`F1-F6` replies + `F2=70 F3=25 mask=0x00FFFFBF`),
  `control.py sim:... report` (2,520 B stack free = 3,016 B high-water, unchanged from baseline);
- no changes to default policy/AudioOptions values, `AMP_DELAY=6500`, `T_AMP_FREE=4500`, `T_MUTE_PIN=10055`,
  PF0/PF1 atomic pair, PB6-before-PB13 pin order, `F0`-`F4` wire format, or `FEATURE_BITS=0x00FFFFBF`;
- all new runtime gates (`OPENFYT_ADC_FRESH_MS`, `OPENFYT_HOST_READY_LIMIT_MS`) default to 0,
  and `0x7F` grace cap activates only under explicit battery-protection `PowerPolicy`;
- stack high-water 3,016 B > 1,536 B floor; flash 44,908 B < 48,128 B release budget (3,220 B margin).

**Remaining blockers to full acoustic/hardware sign-off:** AIP-002/004/005/006/007/008 physical discovery
and bench measurements, live companion focus matrix for AIP-024, and bench threshold validation for
opt-in AIP-016. None block the software-only deliverables or stock-default safety.
