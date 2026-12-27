# Engineering audit, 2026-12-27

Scope: N32G031 firmware, Android companion, host tools and build. The audit itself changed no production source; the fixes came later, see below. No hardware was used: every runtime result comes from a host build or the Cortex-M0 emulator.

## Status of the fixes

The High and all Medium findings were fixed later on 2026-12-27 and are in v0.5.0 (`eb083fd`). The Low findings were fixed in other sessions the same day. The findings below describe the code **before** the fixes and keep its line numbers.

### Tests after the fixes

Tested on 2026-12-27 on a copy of the working tree at 15:06: commit `02b5c2b` plus the uncommitted rework of the power code (`power_mgr.c`, `core_internal.h`). Emulator and host only, no hardware.

| Check | v0.5.0 (`eb083fd`) | With the power rework |
|---|---|---|
| Host tests, Debug | 16 of 16 passed | 17 of 17 passed |
| Host tests, ASan and UBSan | 16 of 16 passed | 17 of 17 passed |
| Emulator and stock comparison suites | 19 of 19 passed | 19 of 19 passed |
| Companion build and JVM tests | Passed | Passed |
| Firmware image, clang | 47,488 bytes | 47,236 bytes, 892 below the limit of 48,128 |
| Firmware image, GCC | 47,132 bytes | 47,212 bytes, 916 below the limit |

**Not covered:** the Clang size options added to `build.py` after that copy was made. They change the whole Clang image, so it needs its own emulator and stock comparison run.

### High and Medium findings

| ID | Fix | Test, seen to fail on the old code |
|---|---|---|
| PWR-001 | Limits are applied to the nearest converter step, or refused | `calibrated_limits` in `core_test.c` |
| PWR-002 | `F1 01` and `F1 04` also check the power policy. A bad part of a stored record resets only that part | `coupled_settings` in `core_test.c` |
| PWR-005 | Leaving sleep restores the normal time limit and forgets the door | `sleep_and_wake_state` in `core_test.c` |
| PWR-006 | Nothing is queued for the CAN port while it is off, and the queue no longer prevents halting | `sleep_and_wake_state`; `test_halts_asleep_after_late_frame` in `bus_test.py`: 0 halts before, at least 90 in 100 ms after |
| CAN-002 | Silence counts from the ignition. Any received byte ends the alarm | `sleep_and_wake_state` in `core_test.c` |
| CAN-004 | A burst asks once | `test_refused_wake_is_not_kept` in `bus_test.py`: one refused burst counted as 4 refusals before, 1 after. This uses real wakes, so the finding no longer rests on a forced state |
| PWR-003 | Deep sleep takes three fresh low samples in a row. After a low one the next follow every second. The power rework raised the limit asleep, see below | `low_samples_asleep` in `core_test.c` |
| PWR-004 | Retained power counts from the first sign of ignition-off | `retained_sound` in `core_test.c`, for all three profiles and stock |
| CAN-001 | The delay runs from the first unanswered frame | `fallback_ack` in `core_test.c`, for eight frame spacings |
| CAN-003 | The search only runs when the newest byte can end a frame. The worst audit input averaged 6,871 instructions a byte before and 418 with the power rework. Made in a separate session, measured here | `test_cost_of_bad_input` in `bus_test.py`: at most 800 on average |
| REL-001 | The version has the date of the last commit that changed the firmware. The companion compares the image ID after an update | `test_version` in `bench_test.py` |
| SEC-001 | `.sig` files are downloaded and can be picked. `build.sh --release` needs a public key. Without `--release`, unsigned files are still accepted | `signatures` in `CompanionTests.java` |
| AND-001 | Each service instance has its own loop and stop flag | `pollLoop` in `CompanionTests.java` |
| AND-002 | A file is offered only if branch and camera tag match. `E60` is compared both ways | `variants` in `CompanionTests.java` |
| AND-003 | Android is asked for the result, and the receiver needs a signature permission below Android 13 | None. Compiled only; needs the second-app check on API 30 |

The companion tests use functions that the old code lacks, so they were checked by breaking the new code on purpose in six ways. Each was caught.

### Low and Info findings

Fixed in other sessions. The code was checked here, but the tests were not run against the old code.

| ID | State | Test |
|---|---|---|
| PWR-007 | Fixed | `sleep_length` in `core_test.c` |
| PWR-008 | Fixed: the recovery limit is at most 115 | `wide_margin_recovers` |
| PWR-009 | Fixed: a failed measurement counts as a fault, and three in a row end in deep sleep | `phase3_hardening` |
| PWR-010 | Fixed: values without effect are refused | `phase3_hardening` |
| CAN-005 | Fixed | `phase3_hardening` |
| FW-001 | Fixed | `can_status_reserved` |
| FW-002 | Fixed | `save_needs_supply`, `wake_lock_expires_for_good` |
| AND-004 | Fixed | None. Compiled only |
| AND-005 | Fixed: times no longer wrap, and candump needs real CAN frames | `CompanionTests.java` |
| AND-006 | Fixed: the adapter is opened and closed on a worker thread | None. Compiled only |
| TOOL-001 | Fixed: replay follows direction and time | `control_test.py` |
| TOOL-002 | Fixed | `control_test.py`; `power-set` and `power-cal` also tried by hand |
| INF-001 | Fixed: the build fails above 47 KiB, and CI builds with both compilers | CI |
| INF-002 | Kept for stock compatibility: the interlock is advisory | `phase3_hardening` |
| INF-003 | Reduced: the file is checked again just before the command. Another app could still change it after that | None |
| INF-004 | Fixed for releases: `build.sh --release` needs a private keystore. Other builds use the debug key | None |
| INF-005 | **Partly open:** the interaction tests exist, but the stock comparison needs a private image and does not run in CI | |

### What to know before installing

- **Changed by the power rework:** with a power profile, the battery limit in sleep is about 11.2 V (reading 127, an estimate unless the supply is calibrated) and no longer the running cut-off of about 5.6 V. This also applies to a stored profile.
- **Also with `STOCK`:** a run after a wake by the CAN box lasts at most 30 s, with panel and sound off.
- **Effect of PWR-001 on existing units:** calibrated limits that were stored but ignored take effect after the update.
- **Release builds of the companion** refuse every unsigned file, stock images included. Restore stock with a USB stick.
- Nothing was tested on hardware. AND-003, AND-004 and AND-006 have not run on an Android device.

## 1. Executive summary

Sections 1 to 8 describe the code as audited, before the fixes.

**Verdict: usable as a stock-like replacement for continued testing. Not ready for the optional power and CAN features to be relied on in a car.**

The base is solid. Host tests pass in Debug and under ASan and UBSan. Bounds checks on the host protocol, CAN buffers and flash log held up under review. No memory-safety error, deadlock or unbounded leak was found.

The defects cluster in the newer opt-in features: `PowerPolicy` profiles, supply calibration, the CAN extensions and the companion's update flow. With default settings, all power and CAN options are zero and most firmware findings cannot occur. Those that apply to a default build are CAN-003, FW-001, REL-001 and the companion and tool findings.

| Severity | Count |
|---|---|
| Critical | 0 |
| High | 1 |
| Medium | 14 |
| Low | 12 |
| Info | 5 |

| Category | Count |
|---|---|
| Functional | 17 |
| Security | 5 |
| Performance | 3 |
| Concurrency | 1 |
| Memory safety | 1 |
| Error handling | 2 |
| Maintainability and tests | 3 |

**Highest risks**

1. **PWR-001.** A calibrated low-voltage cut-off is accepted, then ignored. An 11.5 V setting protects the battery at about 5.6 V.
2. **PWR-006.** One CAN acknowledgement queued at the edge of sleep keeps the controller running at full rate for the whole parking period.
3. **PWR-002.** An accepted policy write can make the stored settings invalid. The next start drops the policy, macros, CAN, audio and power settings.
4. **SEC-001 and AND-002.** Update images are not authenticated in the default build, and an E60 (360° camera) image can be offered to a unit without E60 with no warning.
5. **CAN-001.** The fallback acknowledgement never fires when frames arrive faster than its delay.

## 2. Scope, method and coverage

### Version

Commit `08f28e1` plus the 57 uncommitted changes present at 09:18 on 2026-12-27, copied to a scratch folder. **Line numbers refer to that copy.** While the audit ran, five files changed in the repository: `app/board.c`, `app/image.h`, `app/integrity.c`, `app/memory.ld` and `build.py`. They move the start-up CRC table from flash to RAM and change GCC flags. I read that difference and saw no defect in it, but did not build or test it. Lines in `board.c` after 42 are now 3 further down.

### Reviewed

- All of `target/n32g031/app/`, `build.py`, `machine.py`, `update.py`, `bench.py`, `control.py`, `CMakeLists.txt`, CI workflow, `android/build.sh` and the manifest.
- Companion: `MainActivity`, `OpenFytProtocol`, `SerialLink`, `FytServiceClient`, `UpdateValidator`, `Staging`, `GitHubReleaseChecker`, `UsbCanBridge`, `BootReceiver`, `ThermalFeedService`, `ThermalReader`, `ReverseDucking`, `AudioControl`, `UpdaterScreen`, `CanBusScreen`, and most of `AudioData` and `PolicyScreen`.

### Checks run

| Check | Result |
|---|---|
| Host tests, Debug | 14 of 14 passed |
| Host tests, `-fsanitize=address,undefined -fno-sanitize-recover=all` | 14 of 14 passed |
| `-Wall -Wextra -Wpedantic -Wconversion -Wshadow -Werror` | Clean |
| Emulator and stock comparison suites | 25 of 25 passed |
| Firmware image, clang `-Oz` | 47,672 bytes, 1,480 free |
| Firmware image, GCC `-Os` | 47,676 bytes, 1,476 free |
| clang-tidy and Clang Static Analyzer | No confirmed defect. `core.c:1227` and `prototype/src/main.c:27` were flagged and judged false positives |
| Companion JVM tests, `javac -Xlint:all` | Passed. Only the source-level 8 notice |
| ShellCheck on `android/build.sh` | Clean |
| Random settings commands, 3.7 million | No break found. It also **missed PWR-002**, so this result has no weight |
| Written reproductions, host and emulator | Cited in each finding |

### Not covered

- Any real controller, vehicle, CAN box, standby current, voltage or Android device.
- `AudioScreen`, `BlackboxScreen`, `DashboardScreen`, `M3Components`, `M3Tokens`, `scenario.c` and most of `prototype/` were not reviewed line by line.
- The APK was not built, and the USB and service findings were not run on Android.
- Worst-case stack depth was not measured. About 3 KB is available and the linker script reserves at least 1.5 KB.
- Cppcheck, Semgrep, SpotBugs, Ruff and mypy were not installed.
- Emulator instruction counts are a lower bound for cycles, not timing measurements.

## 3. Findings index

Paths are shortened: `app/` is `target/n32g031/app/`, `companion/` is `android/src/org/openfyt/companion/`.

| ID | Severity | Category | Confidence | Location | Title |
|---|---|---|---|---|---|
| PWR-001 | High | Functional | High | `app/power_mgr.c:124-143` | Calibrated low-voltage cut-off is accepted but ignored |
| PWR-002 | Medium | Functional | High | `app/core.c:762-779` | Policy write can invalidate the stored settings |
| PWR-003 | Medium | Functional | High | `app/core.c:2303-2309` | One low sample in sleep forces deep sleep |
| PWR-004 | Medium | Functional | High | `app/core.c:2135` | Sound drops for 4.4 s at the start of retained power |
| PWR-005 | Medium | Functional | High | `app/power_mgr.c:290-304` | Old door deadline cuts short the next CAN wake |
| PWR-006 | Medium | Performance | High | `app/core.c:1812-1817`, `app/board.c:778` | Queued acknowledgement stops the controller from idling in sleep |
| CAN-001 | Medium | Functional | High | `app/core.c:1523-1526` | Fallback acknowledgement is postponed forever |
| CAN-002 | Medium | Functional | High | `app/core.c:1824-1833` | Bus-lost alarm is false after sleep and sticks in some profiles |
| CAN-003 | Medium | Performance | Medium | `app/core.c:1626-1643` | Malformed CAN input costs about 35 times a normal byte |
| CAN-004 | Medium | Functional | Medium | `app/board.c:68-80, 426` | A refused CAN wake stays pending and wakes the unit later |
| REL-001 | Medium | Maintainability | High | `build.py:135` | Every build reports the same version |
| SEC-001 | Medium | Security | High | `android/build.sh:34-40` | Update signature is off by default and unusable when on |
| AND-001 | Medium | Concurrency | High | `companion/ThermalFeedService.java:49-73` | Stopping and restarting the thermal feed can crash the app |
| AND-002 | Medium | Functional | High | `companion/GitHubReleaseChecker.java:70-85` | E60 image offered to a unit without E60, no warning |
| AND-003 | Medium | Security | Medium | `companion/SerialLink.java:125-129` | USB permission receiver open to other apps below Android 13 |
| PWR-007 | Low | Functional | High | `app/power_mgr.c:206-213` | One dip halves the adaptive sleep time until restart |
| PWR-008 | Low | Functional | High | `app/power_mgr.c:109, 154-157` | Recovery threshold can exceed a healthy battery |
| PWR-009 | Low | Error handling | High | `app/board.c:414-421` | Failed sleep measurement reads as a full battery |
| PWR-010 | Low | Functional | High | `app/power_mgr.c:80-82` | Settings that do nothing are accepted |
| CAN-005 | Low | Functional | High | `app/core.c:1571, 1819-1822` | A lost key release blocks every other CAN key |
| FW-001 | Low | Memory safety | High | `app/core.c:974-987` | CAN status sends one uninitialized stack byte |
| FW-002 | Low | Functional | Medium | `app/board.c:253, 747` | Flash-save guard uses the wrong supply threshold |
| AND-004 | Low | Functional | High | `companion/ThermalFeedService.java:82-86` | Stop in the notification does not last |
| AND-005 | Low | Functional | High | `companion/UsbCanBridge.java:88-123` | Capture export has wrapping times and invented CAN IDs |
| AND-006 | Low | Performance | Medium | `companion/SerialLink.java:195-232` | USB setup blocks the main thread |
| TOOL-001 | Low | Functional | High | `control.py:954-976` | Replay ignores direction and timing |
| TOOL-002 | Low | Error handling | High | `control.py:951, 1008, 1030` | Out-of-range arguments are truncated or crash |
| INF-001 | Info | Maintainability | High | `app/memory.ld` | About 1.4 KB of flash left |
| INF-002 | Info | Security | High | `app/core.c:960-962, 1179` | Moving interlock allows everything when speed is unknown |
| INF-003 | Info | Security | Low | `companion/Staging.java` | Staged update can change after the last check |
| INF-004 | Info | Security | High | `android/build.sh:46-53` | APK is signed with a local debug key |
| INF-005 | Info | Maintainability | High | `.github/workflows/test.yml` | Interaction tests are missing |

## 4. Detailed findings

### PWR-001: Calibrated low-voltage cut-off is accepted but ignored

**High | Functional | Confidence: High | Verified (Runtime/Tool Confirmed)**

**Location:** `app/power_mgr.c:124-143`, `mv_to_adc` and `power_eff_low_off`. Sibling: `power_eff_low_on`, 145-159.

```c
if (adc > 115u) adc = 115u;                    /* mv_to_adc */
...
if (a >= 40u && a <= 105u) return a;           /* power_eff_low_off */
...
return c->set.policy.low_off ? c->set.policy.low_off : 64u;
```

**Root cause and trigger.** Validation allows 9,000 to 13,000 mV (line 104). The conversion allows only readings up to 105. A 12 V battery reads about 136, so 105 is roughly 9.3 V. Anything higher falls back to the uncalibrated default of 64 without an error.

With a scale where 12 V reads 136:

| Requested | Threshold used |
|---|---|
| 9,000 mV | 8,999 mV |
| 9,500 to 13,000 mV, every step | **5,647 mV** |

The recovery voltage is likewise capped at about 10.1 V.

**Impact.** The owner sets battery protection, receives a success reply, and has almost none. The staged deployment guide in `docs/power-management.md` leads users to calibration before turning on longer sleep, when protection matters most.

**Fix.** Convert without the 115 cap. Validate by converting both thresholds with the calibration, and reject the write if either cannot be represented or recovery is not above cut-off. For calibrated units, raise the permitted range to cover 13,000 mV. Never fall back silently.

**Verification.** For each 100 mV step from 9,000 to 13,000 and several scales, assert that the effective threshold converts back to within one ADC step, or that the write is refused. The current test (`core_test.c:1582-1583`) sets 11,500 mV and checks only the reply.

### PWR-002: Policy write can invalidate the stored settings

**Medium | Functional | Confidence: High | Verified (Runtime/Tool Confirmed)**

**Location:** `app/core.c:762-779`, `policy_command`, both `F1 01` and `F1 04`. Consequence in `app/store.c:62-69`. Sibling: `validatePolicyValues` in `companion/OpenFytProtocol.java` does not know the rule either.

```c
if(!valid || !policy_valid(&trial)) { ... return; }
```

**Root cause and trigger.** `settings_valid` also requires `low_off + low_hyst_adc <= 140` (`power_mgr.c:107-110`). The `F6` path checks that rule, the `F1` paths do not. Set `low_hyst_adc` to 40, then `low_on` 115 and `low_off` 105. Both writers accept it and `settings_valid` becomes false.

At the next start the loader finds an invalid record and resets policy, macros, CAN options, audio options and power policy. Learned keys survive. This was reproduced through a save and load.

**Impact.** Loss of most configuration at the next start, after a success reply. The range is narrow: `low_off` must be 101 to 105 with a hysteresis of 36 to 40, which is why this is not High. No built-in profile uses it.

**Fix.** In every writer, build a complete candidate `Settings`, run `settings_valid`, then commit. In `store_load`, reset only the part that is invalid.

**Verification.** Assert `settings_valid(&c.set)` after every accepted command in the tests, with boundary values chosen deliberately. `F4 01` was tested and is not affected.

### PWR-003: One low sample in sleep forces deep sleep

**Medium | Functional | Confidence: High | Verified (Runtime/Tool Confirmed)**

**Location:** `app/core.c:2303-2309`; latch in `app/power_mgr.c:447-452`; sampling in `app/board.c:428-434`.

```c
if(c->in.supply>s_low && !c->low) c->low_since=c->now;
if(c->in.supply<s_ok || c->out.sleep) c->ok_since=c->now;   /* guarded */
if(!c->low && age(c,c->low_since)>=t_low) { ... c->low=true; ... }
```

**Root cause and trigger.** Asleep, the supply is sampled every 10 to 15 s and the old value is kept between samples. `ok_since` allows for that, `low_since` does not. One low reading therefore ages into a "sustained" low after 4 s in the BALANCED profile, well before the next sample.

Reproduced: one sample of 50 moved the unit from `SLEEP` to `DEEP` with one low count. A healthy sample 15 s later did not undo it.

**Impact.** A single noisy reading or short load dip ends fast resume, and the next start is a cold boot. The documentation requires a *sustained* low supply.

**Fix.** While asleep, judge only on fresh samples and require at least three consecutive low ones. `sleep_low_cnt` already exists. After the first low sample, shorten the interval to 1 s.

**Verification.** One or two low samples followed by a healthy one must stay in `SLEEP`. Three must reach `DEEP`.

### PWR-004: Sound drops for 4.4 s at the start of retained power

**Medium | Functional | Confidence: High | Verified (Runtime/Tool Confirmed)**

**Location:** `app/core.c:2135`; `app/power_mgr.c:192-198`, `power_rap_keep_on`.

```c
if((!c->in.acc && !power_rap_keep_on(c)) || ...) { silence(c,QUIET_POWER); c->dipped=true; }
```

**Root cause and trigger.** `c->in.acc` is the raw input. `power_rap_keep_on` requires the debounced `!c->acc`, which follows 500 ms later. During that time retained power counts as inactive and the sound is muted. Recovery then runs the normal unmute delay.

Measured with BALANCED: muted at 1 ms after ignition-off, unmuted at 4,401 ms.

**Impact.** An audible gap on every ignition-off in all three profiles. `docs/power-management.md` section 3 says audio stays operational.

**Fix.** Use a separate check, "retained power will apply", that ignores the debounced ignition state. Keep immediate muting for the stock policy and for low supply.

**Verification.** Sample the mute outputs every millisecond for 5 s after ignition-off in each profile. The stock policy must still mute at 1 ms.

### PWR-005: Old door deadline cuts short the next CAN wake

**Medium | Functional | Confidence: High | Verified (Runtime/Tool Confirmed)**

**Location:** `app/power_mgr.c:290-304`; reset only in `power_mgr_on_acc_change`, 270-288, and other ignition paths.

```c
uint32_t soon = age_ms(c, c->off_since) + power_eff_door_grace_ms(c);
if (soon < c->off_limit) c->off_limit = soon;
```

**Root cause and trigger.** Opening the door shortens `off_limit` and sets `rap_door_triggered`. Neither is reset when CAN activity wakes the unit without ignition. `run()` restarts `off_since` but reuses the old limit.

Reproduced with BALANCED and CAN wake on:

| Before sleep | Time running after the CAN wake |
|---|---|
| No door event | 300,000 ms |
| Door opened | **2,699 ms** |

**Impact.** Android is started and then asked to suspend within 3 s. Repeated wakes repeat the start-up load.

**Fix.** In `run()`, set `off_limit=default_off_limit(c)` and clear `rap_door_triggered`.

**Verification.** Add the two rows above as a test.

### PWR-006: Queued acknowledgement stops the controller from idling in sleep

**Medium | Performance | Confidence: High | Verified (Runtime/Tool Confirmed)**

**Location:** `app/core.c:1812-1817`; `app/board.c:358-381` (`slow_down`), `778-785`; `core_bus_reset`, `app/core.c:1244-1252`.

```c
bool bus_idle_tx=!(UART2(0xC)&0x80u) && (core.bus_head==core.bus_tail || ...);
bool can_sleep=host<0 && bus_idle_tx && ...;
```

**Root cause and trigger.** With a fallback acknowledgement of 2 to 200 ms, a frame that arrives just before sleep leaves `bus_ack_due` set. `slow_down` turns off the CAN port, but `core_bus_reset` does not clear the pending acknowledgement. The timer then queues a byte that can never be sent. The queue is never empty, so `WFI` is never reached.

- Host build: with a 100 ms delay, a byte was stuck 2 s into sleep in 10 of 13 frame timings.
- Emulator, 200 ms asleep:

| Case | Bytes queued | Instructions | `WFI` |
|---|---|---|---|
| Control | 0 | 539,219 | 400 |
| Late CAN frame | 1 | 1,201,000, the emulator's limit | **0** |

**Impact.** The controller runs continuously for the whole parking time instead of halting between ticks. The extra battery current was not measured. The fallback delay is off by default.

**Fix.** Clear `bus_ack_due` and both CAN transmit indices when entering sleep. Refuse to queue CAN bytes while `out.sleep` is set. Add `brd.slow ||` to `bus_idle_tx` as a second barrier.

**Verification.** Run the 13 frame timings and require an empty queue. In the emulator, require the same `WFI` count as the control.

### CAN-001: Fallback acknowledgement is postponed forever

**Medium | Functional | Confidence: High | Verified (Runtime/Tool Confirmed)**

**Location:** `app/core.c:1523-1526`, `bus_process_frame`.

```c
c->bus_ack_at=c->now+c->set.can_cfg.auto_ack_ms;
c->bus_ack_due=true;
```

**Root cause and trigger.** Each valid frame moves the single deadline forward, even if an acknowledgement is already due. With a 100 ms delay and 50 frames:

| Frame spacing | Acknowledged |
|---|---|
| 40 ms | **0** |
| 80 ms | **0** |
| 120 ms | 50 |
| 160 ms | 50 |

**Impact.** The function exists for when Android is not answering. On a busy bus it does nothing, so a CAN box that needs acknowledgements may retry or stop.

**Fix.** Do not move a deadline that is already set. If the box needs one acknowledgement per frame, keep a small count of pending ones.

**Verification.** Repeat the table with spacing below, equal to and above the delay. Include a host acknowledgement in between.

### CAN-002: Bus-lost alarm is false after sleep and sticks in some profiles

**Medium | Functional | Confidence: High | Verified (Runtime/Tool Confirmed)**

**Location:** `app/core.c:1824-1833`; cleared only at `1502` and by `F4 03` at `893`.

```c
if(!c->bus_lost && age(c,c->bus_last)>=(uint32_t)c->set.can_cfg.silent_s*1000u) {
```

**Root cause and trigger.** Two faults:

1. `bus_last` still holds the time before sleep. If the box sends nothing before `RUN`, the alarm fires at 0 ms. This was reproduced with a 10 s limit.
2. `bus_lost` is cleared only when a frame is recognized. In the RAW profile bytes are forwarded without recognition, so the alarm stays set after traffic returns and a second loss is never reported.

**Impact.** A false event in the retained log, and with `LIVENESS_REINIT` an unneeded `2E 81` start message sent to the box. In RAW the watchdog works once. It is off by default.

**Fix.** Set `bus_last=c->now` on entry to `RUN`. Clear `bus_lost` when bytes are received, not when a frame is recognized.

**Verification.** Sleep longer than the limit, wake, and expect no alarm until the full limit has passed. In RAW, expect loss, recovery and a second loss.

### CAN-003: Malformed CAN input costs about 35 times a normal byte

**Medium | Performance | Confidence: Medium | Verified (Runtime/Tool Confirmed) for instruction count**

**Location:** `app/core.c:1626-1643`, `bus_corrupt_len_pos`, called from `bus_scan`.

```c
for(unsigned i=1;i+4<=have;++i) {
    if(!bus_start_byte(p[i])) continue;
    ... bus_expected(...) ... bus_intact(...)
```

**Root cause and trigger.** While a long frame is incomplete, each new byte searches the whole buffer for another valid frame, and each candidate may be checksummed. The work is quadratic per frame. Measured on the real image:

| Input | Average instructions per byte | Highest |
|---|---|---|
| Valid `2E` frames | 181 to 200 | 638 |
| Zeros | 335 to 346 | 3,076 |
| Crafted `2E`/`7E` length | 2,259 to 2,270 | 13,617 |
| `AA 55` repeated | 6,407 to 6,433 | 16,381 |
| `55 AA` repeated | 6,860 to 6,871 | 13,931 |

**Impact.** At 48 MHz and at least one cycle per instruction, 6,433 is at least 134 µs. A byte lasts 260 µs at 38,400 baud and 87 µs at 115,200. A noisy line or wrong baud rate can use over half the processor at 38,400. At 115,200 it cannot keep up and must lose data. Loss on a real unit was not measured.

**Fix.** Search only when new bytes could complete a candidate, and remember the position already rejected. Alternatively limit the search to a fixed number of candidates per pass.

**Verification.** Keep the five inputs as an emulator test with a limit, for example 1,500 instructions per byte on average.

### CAN-004: A refused CAN wake stays pending and wakes the unit later

**Medium | Functional | Confidence: Medium | Verified (Runtime/Tool Confirmed) with a forced starting state**

**Location:** `app/board.c:68-80, 426`; `app/core.c:2004, 2016`; `app/power_mgr.c:336-359`.

```c
in->bus_wake=brd.slow && brd.bus_wake_edges>=3;
```

**Root cause and trigger.** `bus_wake_edges` is cleared only on clock changes. When the wake-loop guard refuses a wake, the count stays at 3 or more and the request is repeated every tick. Each time the cooldown ends, the same old burst is counted again. When the window ends, it wakes the unit.

With the window already at its limit, one burst was counted as 15 trips and woke the host after 900 s on a silent bus.

**Impact.** The guard delays an unwanted wake rather than preventing it. Its counters are also wrong. The unit must be asleep with CAN wake enabled and at its wake limit.

**Fix.** Treat the edge count as an event: read and clear it with interrupts off, once per tick.

**Verification.** After a refused burst, simulate an hour of silence and expect no wake and one trip. Also reach the limit through real wakes instead of a forced state.

### REL-001: Every build reports the same version

**Medium | Maintainability | Confidence: High | Verified (Runtime/Tool Confirmed)**

**Location:** `target/n32g031/build.py:135`, `target/n32g031/bench.py:144`, `app/image.c:7`; effect in `companion/UpdateValidator.java:151` and `companion/UpdaterScreen.java:61-68`.

```python
version = '2026.12.26 00:00:00 %s_53_L7870_N32P48F64_3G%s_V:0.4_OpenFYT' % (branch, suffix)
```

**Root cause and trigger.** Date and version are constants. Comparing two different OpenFYT builds returned `This version is already installed`.

**Impact.** An owner cannot tell from the version whether a fix is installed. The companion cannot detect a newer or older OpenFYT build, and its "Verified post-flash" banner cannot appear when replacing one OpenFYT build with another. `F4 05` does report a distinct image ID, but the updater does not use it.

**Fix.** Generate the date and version from the commit in one place, keeping the length and tags the bootloader and Android expect. Compare the image ID in the companion after an update.

**Verification.** Build two commits. The texts must differ, and the companion must report newer, older and same correctly.

### SEC-001: Update signature is off by default and unusable when on

**Medium | Security | Confidence: High | Static Proof (Code-Path Confirmed)**

**Location:** `android/build.sh:34-40`; `companion/UpdaterScreen.java:94, 476`; `companion/Staging.java`; the download path in `companion/MainActivity.java`.

```java
if (!ReleaseKey.RSA.isEmpty() && !UpdateValidator.signed(f, ReleaseKey.RSA)) {
```

**Root cause and trigger.** Without `OPENFYT_RELEASE_KEY` the key is empty and the check is skipped. With a key, neither the file picker nor the downloader fetches or copies the `.sig` file, so those images always fail. Only a typed path with a `.sig` beside it works, as `android/README.md` says.

**Impact.** The other checks (header, CRC, tags) detect damage, not forgery. Anyone able to replace a release file, or the local file before selection, can supply firmware that passes. HTTPS, the host allow-list and the visible "Publisher unverified" label reduce the risk, so this is Medium.

**Fix.** Publish `Stm32ud.bin.sig` with each release, download and stage both files, and embed the public key in release builds. Make a release build fail without a key. Keep an explicit developer option for unsigned images.

**Verification.** Test a valid signature, a missing one, a wrong key and a changed byte, each by download, picker and path.

### AND-001: Stopping and restarting the thermal feed can crash the app

**Medium | Concurrency | Confidence: High | Static Proof (Code-Path Confirmed)**

**Location:** `companion/ThermalFeedService.java:27, 49-73, 112-119`.

```java
private static volatile boolean active = false;      // shared by all instances
reader.execute(() -> { ...; handler.post(() -> feed(temp)); });
```

**Root cause and trigger.**

1. The old service is reading the temperature when it is destroyed.
2. `onDestroy` empties the handler and shuts the executor down. The running read still finishes and posts `feed`.
3. A new service has already set the shared `active` to true, so the old `feed` continues and schedules `pollTask`.
4. Five seconds later `reader.execute` on the closed executor throws `RejectedExecutionException` on the main thread.

A small Java model of this order threw that exception. It was not run on Android.

**Impact.** The app crashes and the feed stops until Android restarts it. The controller's fan fail-safe covers the missing temperature.

**Fix.** Add an instance field `destroyed`, set first in `onDestroy`, and check it in `pollTask` and `feed`. Keep the static field for display only.

**Verification.** A test with a delayed temperature reader that stops and starts the service during the read, then waits 6 s.

### AND-002: E60 image offered to a unit without E60, no warning

**Medium | Functional | Confidence: High | Verified (Runtime/Tool Confirmed)**

**Location:** `companion/GitHubReleaseChecker.java:70-85`; `companion/UpdateValidator.java:148-160`.

```java
return exact != null ? exact : (fallback != null ? fallback : e60);
...
if (installed.contains("E60") && !candidate.contains("E60")) {
```

**Root cause and trigger.** If a release has no file named exactly `Stm32ud.bin`, the first `stm32ud*.bin` is used whatever its variant. For a NOR unit without E60, the code picked `Stm32ud_SHTU_E60.bin` although a NOR file was listed too. The version check then warns about a different branch, but only in one direction for E60:

| Installed | Candidate | Warnings |
|---|---|---|
| NOR | SHTU E60 | Variant mismatch |
| NOR | NOR E60 | **None** |

**Impact.** The wrong camera variant can be flashed with no warning. The effect on the unit was not tested.

**Fix.** Select by branch and E60 together, and offer nothing if there is no exact match. Warn for E60 differences in both directions.

**Verification.** A table test of all installed and offered variants, including an unknown installed version.

### AND-003: USB permission receiver open to other apps below Android 13

**Medium | Security | Confidence: Medium | Static Proof (Code-Path Confirmed)**

**Location:** `companion/SerialLink.java:74-79, 125-129, 211`.

```java
context.registerReceiver(usbReceiver, f);          // API 26 to 32
...
if (granted && dev != null) { ... openDevice(mgr, dev); }
```

**Root cause and trigger.** Below API 33 the receiver accepts broadcasts from any app. `granted` comes from the sender and is not checked with `hasPermission`. `UsbManager.openDevice` throws `SecurityException` without permission, and nothing here catches it.

**Impact.** Another installed app can crash the companion or force it to drop its connection, because `openDevice` closes the current link first. It gains no USB access.

**Fix.** Ignore the extra and call `mgr.hasPermission(dev)`. Restrict the permission intent to the app's own package, use a separate non-exported receiver for it, and catch `SecurityException`.

**Verification.** On API 30, send the broadcast from a second app with an unapproved adapter. Expect no crash and no disconnect.

### PWR-007: One dip halves the adaptive sleep time until restart

**Low | Functional | Confidence: High | Verified (Runtime/Tool Confirmed)**

**Location:** `app/power_mgr.c:206-213, 263, 389`.

```c
if (c->pm.adc_min != 0xFFu && (c->pm.adc_min <= (unsigned)lo + 15u || c->pm.trend < 0))
```

**Root cause and trigger.** `adc_min` is the lowest reading since the controller started and is reset only in `power_mgr_init`. `unexpected_wakes` also only grows. One 0.2 s dip to 60 lowered fast sleep from 30 to 15 minutes, and it stayed there after three 200 s drives.

**Impact.** Engine starting commonly causes such dips, so BALANCED probably settles at half its documented time.

**Fix.** Use the resting voltage before sleep. Reset the minimum and the wake count at each ignition-on.

**Verification.** One dip, then a normal drive, must return to 30 minutes.

### PWR-008: Recovery threshold can exceed a healthy battery

**Low | Functional | Confidence: High | Verified (Runtime/Tool Confirmed)**

**Location:** `app/power_mgr.c:109, 154-157`.

**Code evidence:** `if ((unsigned)lo + p->low_hyst_adc > 140u) return false;`

**Root cause and trigger.** A comment in `core.c:36` says 12 V reads about 136, yet a recovery threshold up to 140 is allowed. With `low_off` 100 and hysteresis 40, 60 s at 136 left the unit in the low state with the panel off.

**Impact.** After a dip the panel stays off until the alternator charges. It needs unusual values.

**Fix.** Limit the sum to 115, like `low_on`, or to a calibrated resting voltage.

**Verification.** For every accepted pair, a steady 136 must end the low state.

### PWR-009: Failed sleep measurement reads as a full battery

**Low | Error handling | Confidence: High | Static Proof (Code-Path Confirmed)**

**Location:** `app/board.c:414-421, 432-433`.

**Code evidence:** `uint8_t val=0xFFu; if(ready_bits(...)) { ... } return val;`

**Root cause and trigger.** If the converter does not become ready, 255 is returned and marked as a valid sample.

**Impact.** A converter fault turns off battery protection during sleep and leaves no trace.

**Fix.** Return success separately. On failure leave `supply_sampled` false and count it. After several failures go to deep sleep.

**Verification.** Hold the ready bit low in the emulator and expect a fault count and no healthy sample.

### PWR-010: Settings that do nothing are accepted

**Low | Functional | Confidence: High | Static Proof (Code-Path Confirmed)**

**Location:** `app/power_mgr.c:80-82`, `app/power_mgr.h:69`, `app/core.h:70, 101, 216`.

**Code evidence:** a search finds `seq_panel_ds`, `seq_ant_ds` and `seq_fan_off_s` only in the range table and structure. `PWR_FLAG_CAN_WAKE_VALID` and `VEH_ACC` have no reader. `rap_start_at` is written and never read.

**Impact.** The values are documented, stored and confirmed without effect. The name `CAN_WAKE_VALID` suggests a check of wake frames that does not exist.

**Fix.** Implement them, or refuse nonzero values and mark them reserved in the documentation.

**Verification.** One behavior test per accepted field, or a rejection test.

### CAN-005: A lost key release blocks every other CAN key

**Low | Functional | Confidence: High | Verified (Runtime/Tool Confirmed)**

**Location:** `app/core.c:1571-1581, 1819-1822`.

**Code evidence:** `if(c->can_swc_key!=r->arg && !c->can_swc_latched) {`

**Root cause and trigger.** With the stuck-key option on, a held key is latched after the time limit. Only a release of that same key clears it. Losing the release of key 3 meant that a press of key 4 was not reported.

**Impact.** One lost frame disables the steering-wheel keys until the first key is pressed and released again, or the ignition is switched off.

**Fix.** Let the latch block only the key that caused it. A press of a different key should release the old one.

**Verification.** Press 3, lose the release, wait past the limit, press 4, and expect key 4.

### FW-001: CAN status sends one uninitialized stack byte

**Low | Memory safety | Confidence: High | Verified (Runtime/Tool Confirmed)**

**Location:** `app/core.c:974-987`, `send_can_status`.

```c
uint8_t d[55], *to=d;     /* 54 bytes are written */
send(c,0xF5,d,sizeof d);
```

**Root cause and trigger.** Every `F5 00` reply. The last byte was `AA` when the compiler filled locals with a pattern and `00` when it filled them with zero.

**Impact.** One byte of old stack content goes to the host and the reply is not repeatable. There is no memory corruption.

**Fix.** `uint8_t d[55]={0}` and document the byte as reserved. Keep the length: the companion (`OpenFytProtocol.java:677`) and `control.py:388` require 56 bytes.

**Verification.** Compare pattern-filled and zero-filled builds. Add `_Static_assert` or a runtime check that `to==d+sizeof d` for fixed replies.

### FW-002: Flash-save guard uses the wrong supply threshold

**Low | Functional | Confidence: Medium | Static Proof (Code-Path Confirmed)**

**Location:** `app/board.c:253, 747`; sibling `app/core.c:2381`. Related timer: `app/power_mgr.c:340`.

**Code evidence:** `uint8_t s_low=core.set.policy.low_off ? core.set.policy.low_off : 64u;`

**Root cause and trigger.** The guards read the older policy value, not `power_eff_low_off`. Between the two thresholds, before the low state is confirmed, a save can start on a supply that the active policy calls low. Separately, `wake_lock_until` is never cleared after it passes, so its signed comparison becomes true again about 24.8 days later and refuses CAN wakes.

**Impact.** A slightly larger window for a power cut during a write. The log's write order keeps the previous record, so settings should survive.

**Fix.** Use `power_eff_low_off` in all three places. Set `wake_lock_until=0` once it has passed.

**Verification.** Set the calibrated threshold above the old one and hold the supply between them. Expect no save. Advance the clock by 25 days and expect a CAN wake to work.

### AND-004: Stop in the notification does not last

**Low | Functional | Confidence: High | Static Proof (Code-Path Confirmed)**

**Location:** `companion/ThermalFeedService.java:82-86`; `companion/BootReceiver.java`; `companion/MainActivity.java:189`.

**Code evidence:** `if (intent != null && ACTION_STOP.equals(intent.getAction())) { stopSelf(); return START_NOT_STICKY; }`

**Root cause and impact.** The saved start preference is not cleared, so the feed returns the next time the app opens or the unit starts.

**Fix.** Call `BootReceiver.setEnabled(this, false)` before `stopSelf()`.

**Verification.** Stop from the notification, reopen the app and restart the unit. The feed must stay off.

### AND-005: Capture export has wrapping times and invented CAN IDs

**Low | Functional | Confidence: High | Verified (Runtime/Tool Confirmed)**

**Location:** `companion/UsbCanBridge.java:88-123`.

**Code evidence:** `int pseudoId = f.data.length >= 2 ? ((f.data[0] & 0x07) << 8) | (f.data[1] & 0xFF) : 0x0FF;`

**Root cause and trigger.** The controller sends a 16-bit millisecond time, which wraps every 65.5 s and is not extended. Two frames in order exported as `65.500` and `0.040`. The candump export builds an ID from the first two bytes of the box protocol and can write more than 8 data bytes.

**Impact.** Longer captures have wrong timing. The candump file looks like vehicle CAN data but is not, which can mislead anyone decoding signals.

**Fix.** Extend the time on receipt. Offer candump only for profiles that carry real CAN frames.

**Verification.** Export frames across two wraps and expect rising times. Export a `2E` capture and expect candump to be refused.

### AND-006: USB setup blocks the main thread

**Low | Performance | Confidence: Medium | Static Proof (Code-Path Confirmed)**

**Location:** `companion/SerialLink.java:74-79, 195-232`, `configure115200`, `closeConnection`.

**Code evidence:** the broadcast receiver and `feed()` both call `openDevice` on the main thread. It performs up to five control transfers of up to 200 ms, and closing can wait 250 ms for the reader thread.

**Impact.** Up to about 1.25 s without response when an adapter is faulty. The thermal service retries every 5 s.

**Fix.** Open and close on the existing `writer` executor.

**Verification.** Enable `StrictMode` and connect an adapter that does not answer.

### TOOL-001: Replay ignores direction and timing

**Low | Functional | Confidence: High | Static Proof (Code-Path Confirmed)**

**Location:** `target/n32g031/control.py:954-976`.

**Code evidence:** the loop reads `hex` or `payload` and never `dir` or `time`.

**Root cause and impact.** Without `--inject`, frames that came *from* the vehicle are sent *to* the CAN box, along with the host's own. All are sent without the original pauses. This can cause unexpected behavior on a real vehicle.

**Fix.** Send only frames whose direction matches the replay, refuse records with no direction unless a flag allows them, and honor `time` with an optional speed.

**Verification.** Replay a mixed capture against the simulator and check which frames appear and when.

### TOOL-002: Out-of-range arguments are truncated or crash

**Low | Error handling | Confidence: High | Verified (Runtime/Tool Confirmed)**

**Location:** `target/n32g031/control.py:951-953, 1008, 1030`; the same mask appears on 21 lines.

**Code evidence:** `client.ask(bytes([0xF6, 2, args.offset & 0xFF, args.value & 0xFF]), b'\xf6')`

**Root cause and trigger.** `power-set 256 2` was sent as offset 0; the firmware happened to refuse it. By the same mask an acknowledgement delay of 300 becomes 44. `power-cal --scale 70000` ended in an `OverflowError` traceback after calibration had been armed.

**Impact.** A mistyped number can change a different setting than intended.

**Fix.** Use an `argparse` type with a range for every numeric argument and remove the masks. Check all values before arming.

**Verification.** One value below and one above each range must exit with a clear message and send nothing.

### INF-001: About 1.4 KB of flash left

**Info | Maintainability | Confidence: High | Verified (Runtime/Tool Confirmed)**

**Location:** `app/memory.ld`, `build.py`.
**Evidence:** 1,480 bytes free with clang, 1,476 with GCC, of 49,152.
**Trigger and impact:** the fixes here need space, and the two compilers must both fit. The uncommitted change that moves the CRC table to RAM should free about 1 KB.
**Fix:** finish that change first and set a minimum of 1 KB free in CI.
**Verification:** build with both compilers in CI and fail below the limit.

### INF-002: Moving interlock allows everything when speed is unknown

**Info | Security | Confidence: High | Static Proof (Code-Path Confirmed)**

**Location:** `app/core.c:960-962, 996, 1179`.
**Evidence:** `return c->veh_host_valid && (...)`.
**Trigger and impact:** no vehicle report for 5 s means "not moving", so calibration, CAN injection and bootloader entry are allowed. `EB 00 01` needs no authentication, as in the stock protocol. Anyone on the host serial link can use it.
**Fix:** keep this for stock compatibility and document the interlock as advisory. For the extension commands, consider requiring a recent "stationary" report or an explicit bench mode.
**Verification:** test all three commands with vehicle state unknown, stationary and moving.

### INF-003: Staged update can change after the last check

**Info | Security | Confidence: Low | Hypothesis (Unverified)**

**Location:** `companion/Staging.java`, `companion/UpdaterScreen.java:89-95`.
**Evidence:** the image is copied to the shared Download folder, checked, and then read later by `com.syu.ms`.
**Trigger and impact:** an app with write access to that folder could replace the file in between. Whether that is possible depends on the Android version and on the FYT service.
**Fix:** check again directly before sending the command, and compare the image ID after the update.
**Verification:** on a bench unit, replace the file from a second app between check and dispatch.

### INF-004: APK is signed with a local debug key

**Info | Security | Confidence: High | Static Proof (Code-Path Confirmed)**

**Location:** `android/build.sh:46-53`.
**Evidence:** `--ks "$HOME/.android/debug.keystore" ... pass:android`.
**Trigger and impact:** builds from different machines have different signatures, so one cannot update the other. The password is public, so the key's protection is only that of the file.
**Fix:** use a private release key for published builds and keep the debug key for development.
**Verification:** `apksigner verify --print-certs` must show the release certificate for each published APK.

### INF-005: Interaction tests are missing

**Info | Maintainability | Confidence: High | Static Proof (Code-Path Confirmed)**

**Location:** `.github/workflows/test.yml`, `target/n32g031/tests/core_test.c`.
**Evidence:** existing tests pass with every defect above present. The stock comparison needs a private image and does not run in CI.
**Trigger and impact:** single features are tested, but combinations with sleep, ignition debounce, old state and other settings are not.
**Fix:** add the tests named above. Run the stock comparison on a private runner before release.
**Verification:** each test must fail on the audited commit and pass after its fix.

## 5. Systemic patterns

| Pattern | Findings | How to remove the class |
|---|---|---|
| **Accepted is not the same as effective.** A command confirms a value that is ignored, changed or later rejected | PWR-001, PWR-002, PWR-008, PWR-010, TOOL-002 | One validation function on the complete settings, called by every writer. Replies report the *effective* value |
| **State outlives sleep.** Deadlines, latches and queues from before sleep act after it | PWR-005, PWR-006, CAN-002, CAN-004, FW-002 | One function for entering sleep and one for entering `RUN`, each resetting a listed set of fields. Test asserts the list |
| **Samples treated as continuous.** Logic for a 1 ms input is used with one reading every 15 s or a debounced copy | PWR-003, PWR-004, PWR-009 | Carry a "fresh" mark with each sample and count samples, not elapsed time |
| **Lifetime minimum used as current state** | PWR-007 | Reset per drive, or let old values expire |
| **One pending item where several can occur** | CAN-001, CAN-005 | Keep the state per key or per frame |
| **Identity is not carried through.** Version, variant, direction and publisher are lost or guessed | REL-001, AND-002, AND-005, SEC-001, TOOL-001 | Generate identity once at build time and refuse when it is missing |

## 6. Performance and resources

| Area | Observation | Headroom |
|---|---|---|
| CAN parsing | About 190 instructions per byte normally. Quadratic with malformed input, up to 16,381 for one byte | Over 30 times on malformed input (CAN-003) |
| CAN buffer removal | `bus_remove` shifts the buffer for each frame, linear in its length | Small. Not worth changing at present baud rates |
| Host parsing | Linear per frame, frame length limited | None needed |
| Idle | Halts between 1 ms ticks awake and asleep, 400 `WFI` in 200 ms of emulated sleep | All idle time is lost in PWR-006 |
| Flash | 97 % of 48 KiB used | About 1 KB from the CRC table change |
| RAM | No heap. About 3 KB between static data and the top of the stack | Worst-case depth unknown |
| Flash wear | Saves are at least 10 s apart in normal use | Adequate by design, not measured |
| Companion | USB setup up to about 1.25 s on the main thread | Move to a worker (AND-006) |

## 7. Remediation roadmap

### Phase 1: before relying on power features

1. PWR-001: make calibrated thresholds effective or refuse them.
2. PWR-006 and PWR-005: common reset on entering sleep and `RUN`. Add CAN-002 and CAN-004 to the same change.
3. PWR-002: validate the complete settings in every writer.

**Until then:** keep the STOCK power profile, leave the CAN fallback acknowledgement at 0 or 1, and do not rely on calibrated voltage limits.

### Phase 2: next release

1. CAN-001, PWR-003 and PWR-004.
2. REL-001, then AND-002 and SEC-001, which depend on a trustworthy identity.
3. AND-001 and AND-003.
4. CAN-003 with an instruction limit in the emulator tests.
5. The interaction tests in INF-005, written with each fix.

### Phase 3: hardening

1. Remaining Low findings: PWR-007 to PWR-010, CAN-005, FW-001, FW-002, AND-004 to AND-006, TOOL-001 and TOOL-002.
2. CI: flash limit for both compilers, a pattern-filled build, a stack-depth report and Python linting.
3. Release signing for the APK and a private stock comparison run.
4. Bench measurement of standby current, supply calibration and CAN load. The software checks here cannot replace these.

## 8. Engineering health scorecard

| Dimension | Score | Evidence |
|---|---|---|
| Functional correctness | 6/10 | Stock behavior well tested; 10 confirmed firmware defects at High or Medium, 9 of them only in optional features |
| Memory safety and leak freedom | 9/10 | No heap; ASan and UBSan clean; one uninitialized byte (FW-001) |
| Resource lifecycle management | 6/10 | Sleep and wake leave queues, latches and deadlines behind (PWR-005, PWR-006, CAN-004) |
| Performance and algorithmic efficiency | 7/10 | Normal paths are cheap; quadratic CAN recovery (CAN-003); lost idle (PWR-006) |
| Concurrency and timing safety | 7/10 | No interrupt race found in the firmware; service race in the app (AND-001); sample timing errors (PWR-003) |
| Security and input hardening | 6/10 | Lengths and bounds checked throughout; firmware not authenticated (SEC-001); open receiver (AND-003) |
| Error handling and fault resilience | 7/10 | Good flash log, trial mode and crash recovery; failed measurement reads as healthy (PWR-009) |
| Architectural clarity and ownership | 7/10 | Clear core and board split; settings rules spread over several writers (PWR-002) |
| Observability and diagnosability | 7/10 | Rich counters, trace and fault record; builds cannot be told apart by version (REL-001) |
| Verification and test coverage | 7/10 | Strong unit, emulator and stock comparison suites; interactions untested (INF-005) |
| Overall production readiness | 5/10 | Reasonable with stock settings; optional power features need Phase 1. Behavior on hardware is `Unverified` |
