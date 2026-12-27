# L7870 audio board validation

The machine model checks commands and register writes. It cannot determine the load on a released pin, amplifier polarity, audibility, or current draw. The pin functions in [the specification](../specifications/head-unit.md) remain hypotheses until measured on the specific board revision.

## Reproducible software checks

From `target/n32g031`, run `python3 build.py out` then `python3 tests/board_audio_test.py out/openfyt.bin`. The test inspects writes to the whole GPIO port, checks mute, amplifier, buzzer and power at SWD handover, and exercises shared timer behavior. Its stand-in bootloader cannot verify behavior after handover. Flash operations in the model do not reproduce physical erase latency.

## Bench record

Follow the [single-unit runbook](single-unit-runbook.md) for authorization, backup, board identification and recovery before any firmware change. Use an isolated bench fixture with appropriate loads and instrumentation. Do not test in a moving vehicle. Establish rated limits, probe points, signal ownership and the stock baseline first. Never drive an unknown or shared pin. Keep SWD available and record whether a probe was attached because it can change the bias on PA13.

For every capture record board revision, amplifier and harness, firmware build, policy bytes, supply and load, probe type and sampling interval. Save the raw analog and digital traces with a common time reference. Repeat cold start, sleep and wake at least three times per configuration. Report outliers as well as typical values. Compare with the same fixture running stock. Treat unknown limits or measurements as open checks.

| Check | Signals and stimulus | Acceptance evidence |
|---|---|---|
| Reset and startup | Capture PB6, PB13, PA13, PB7, PF0/1, host power and amplifier output from reset through host initialization. Compare host requests before and after the 10 s debug window. | Record actual PA13 bias and first driven edge, amp enable relative to full state, and any output transient. No assumption that the stock pull is sufficient. |
| Sleep and wake | With amp and antenna requested, capture ignition loss, suspend, deep sleep, reset and wake. Measure supply current after each state settles. | Record PB13, PB7 and PF0/1 voltages during input mode separately from driven-low levels. Confirm the attached loads stay inactive while released and compare idle draw against the approved board budget and stock. Flag floating or back-powered lines. |
| Gain | Exercise every ordered pair of gain values 0–3 with a stable source. Repeat after wake and inspect both PF pins simultaneously. | No intermediate code in port writes. Measure physical skew and output transients, especially 1↔2. Confirm actual gain direction and magnitude per code before assigning dB labels. |
| Updater | Capture host request, recovery chord and trial expiry separately with PB6, PB13, PA12, PA13, PB14 and PB3. Observe through bootloader entry. | PB6 goes low before an enabled amp is disabled. PA12 stops low and PB13 is low before SWD restoration. PA13 remains available to a probe during early recovery. Host rails stay powered if already on. Record any later bootloader changes separately. |
| Amplifier sequence | `audio-test --step` in `control.py` switches PB6, PA13, PB13 and the gain in turn. Then vary `amp_start`, `amp_warm`, `amp_rest` and the policy's warm-up and mute lead. | The amplifier's own turn-on and turn-off noise, and the shortest delays that hide it. Compare `audio-trace` with the scope to confirm the firmware's record. |
| Gain and source mutes | `gain_mute` and `source_mute` at 0, 50 and 200 ms with music playing. | Whether changing gain or source is audible without them. Leave them off if it is not. |
| Shared timer | Compare 10, 60 and 500 ms beeps alone, retriggered, disabled in flight, and overlapping an IR frame. Observe PA11 and PA12. | IR has priority. PA12 stays low during IR and resumes only to the original beep deadline. A beep entirely inside an IR frame is dropped. A new beep restarts its deadline. Disable stops an active beep. Check actual periods and durations with a scope. |
| Flash interference | Align an ordinary settings save with the start, middle and end of tones. Repeat with rapid retriggers (at least 0.1 s apart, sooner ones are ignored), shutdown and trial writes. | An ordinary save waits for IR completion and for a quiet buzzer, with at most 500 ms of additional waiting attributable to beeps. Shutdown or that limit truncates a continuing tone before the save. Trial writes and updater entry take precedence. Check for stretched pulses, missed edges and delayed persistence after a power cycle. |

Stop if the hardware identity, electrical limits, audible transient limits, idle-current budget or recovery route cannot be established. A clean register trace alone does not close the electrical checks.
