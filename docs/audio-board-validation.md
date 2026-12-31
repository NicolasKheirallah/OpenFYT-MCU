# L7870 audio board validation

The machine model checks commands and register writes. It cannot determine the load on a released pin, amplifier polarity, audibility, or current draw. The [specification](../specifications/head-unit.md) names each pin's function from the vendor's software. How the pins are wired still has to be measured on the specific board revision.

## Reproducible software checks

From `target/n32g031`, run `python3 build.py out` then `python3 tests/board_audio_test.py out/openfyt.bin`. The test inspects writes to the whole GPIO port, checks mute, amplifier, buzzer and power at SWD handover, and exercises shared timer behavior. Its stand-in bootloader cannot verify behavior after handover. Flash operations in the model do not reproduce physical erase latency.

## Bench record

Follow the [single-unit runbook](single-unit-runbook.md) for authorization, backup, board identification and recovery before any firmware change. Use an isolated bench fixture with appropriate loads and instrumentation. Do not test in a moving vehicle. Establish rated limits, probe points, signal ownership and the stock baseline first. Never drive an unknown or shared pin. Keep SWD available and record whether a probe was attached because it can change the bias on PA13.

For every capture record board revision, amplifier and harness, firmware build, policy bytes, supply and load, probe type and sampling interval. Save the raw analog and digital traces with a common time reference. Repeat cold start, sleep and wake at least three times per configuration. Report outliers as well as typical values. Compare with the same fixture running stock. Treat unknown limits or measurements as open checks.

| Check | Signals and stimulus | Acceptance evidence |
|---|---|---|
| Reset and startup | Capture PB6, PB13, PA13, PB7, PF0/1, host power and amplifier output from reset through host initialization. Compare host requests before and after the 10 s debug window. | Record actual PA13 bias and first driven edge, amp enable relative to full state, and any output transient. No assumption that the stock pull is sufficient. |
| Sleep and wake | With amp and antenna requested, capture ignition loss, suspend, deep sleep, reset and wake. Measure supply current after each state settles. | Record PB13, PB7 and PF0/1 voltages during input mode separately from driven-low levels. Confirm the attached loads stay inactive while released and compare idle draw against the approved board budget and stock. Flag floating or back-powered lines. |
| Panel supply | Read PF0, PF1 and PB4 at the values the unit already uses, after a start and after a wake. **Do not step them:** `0B 05` and `0B 03` set the LCD panel's AVDD and VCOM voltages, not the sound. | The levels are those the stock firmware drives on the same unit. |
| Updater | Capture host request, recovery chord and trial expiry separately with PB6, PB13, PA12, PA13, PB14 and PB3. Observe through bootloader entry. | PB6 goes low before an enabled amp is disabled. PA12 stops low and PB13 is low before SWD restoration. PA13 remains available to a probe during early recovery. Host rails stay powered if already on. Record any later bootloader changes separately. |
| Amplifier sequence | `audio-test --step` in `control.py` switches PB6, PA13 and PB13 in turn. Then vary `amp_start`, `amp_warm`, `amp_rest` and the policy's warm-up and mute lead. | The amplifier's own turn-on and turn-off noise, and the shortest delays that hide it. Compare `audio-trace` with the scope to confirm the firmware's record. |
| Source mute | `source_mute` at 0, 50 and 200 ms with music playing. | Whether changing the source is audible without it. Leave it off if it is not. |
| Turn-indicator inputs | **Non-invasive first:** capture PF6, PF7 (LQFP48 pins 35/36; or read GPIOF `PID`, offset `0x10` = `0x40011C10`, bits 6 and 7 over SWD) and host frames while activating turn signal/hazard on a bench CAN source or vehicle. **Injection only on an isolated bench:** measure MCU VDD first; input absolute maximum is VDD+0.3 V (do not apply 5 V or 12 V). Confirm nothing else drives the pins, then pull PF6 low through a 10 k resistor or open-drain driver for >2 s and release; repeat for PF7 and both. | If PF6/PF7 drive the report: PF6 low gives `01 00 17 01` (left), PF7 low gives `03` (right), both give `05`, release gives `00`, with no CAN frame needed. Stock debounces about 400 ms on and 1.1 s off; allow >2 s. If only CAN is wired: CAN-box bytes appear on USART2/host as `E9 ...` and Android decodes them (and may still trigger turn camera via IPC `1049[11]`) while PF6/PF7 stay high and `01 00 17` stays `00`. Record which path the unit actually uses. |
| Shared timer | Compare 10, 60 and 500 ms beeps alone, retriggered, disabled in flight, and overlapping an IR frame. Observe PA11 and PA12. | IR has priority. PA12 stays low during IR and resumes only to the original beep deadline. A beep entirely inside an IR frame is dropped. A new beep restarts its deadline. Disable stops an active beep. Check actual periods and durations with a scope. |
| Flash interference | Align an ordinary settings save with the start, middle and end of tones. Repeat with rapid retriggers (at least 0.1 s apart, sooner ones are ignored), shutdown and trial writes. | An ordinary save waits for IR completion and for a quiet buzzer, with at most 500 ms of additional waiting attributable to beeps. Shutdown or that limit truncates a continuing tone before the save. Trial writes and updater entry take precedence. Check for stretched pulses, missed edges and delayed persistence after a power cycle. |

## Acoustic measurement plan (M1–M11)

Baseline before any sound-quality claim (`docs/audit/audio-2026-12-28/06-audio-quality-signal-integrity-report.md` §5, `AIP-006`). Capture the **stock** baseline on the same fixture first; never drive an unknown or shared pin; no testing in a moving vehicle. Prerequisites: `single-unit-runbook.md` Stages 0–7 (authorization, stock backup, board ID, SWD recovery) and the bench record above. Record board revision, amplifier and harness, firmware build, policy bytes, supply and load, probe type and sampling interval with a common time reference. Repeat cold start, sleep and wake at least three times per configuration and report outliers as well as typical values. All 12 symptom classes currently have an **empty measurement-evidence class**; a clean digital register trace does not close any of M1–M11.

| ID | Check | Instruments / stimulus | Acceptance evidence |
|---|---|---|---|
| M1 | Panel rails PF0/PF1 (AVDD) and PB4 (VCOM) | Scope/voltmeter at the panel rail test points while sending `0B 05 0..3` and `0B 03 0..100`; do not use audio gain settings as a stimulus | Rail levels match stock for each code; no audio-level change attributable to these pins (they are not audio gain) |
| M2 | Clipping & headroom | Swept level at maximum Android/DSP volume, THD+N vs level | Numeric clip point; compare stock |
| M3 | THD+N | 1 kHz reference, audio analyzer | Stock-referenced threshold |
| M4 | SNR / noise floor | Input terminated, A-weighting | Stock-referenced threshold; check mute/PA13 bias |
| M5 | Frequency response & channel separation | Swept sine, per-channel capture | ±dB limits and crosstalk from stock |
| M6 | Polarity / phase | Impulse / polarity test per channel | Channel polarity truth table |
| M7 | Impulse / pop and mute-before-amp-off | Scope on PB6, PA13, PB13 + audio output across boot, ignition off, source change, mute and amplifier timing changes, updater handover | Peak transient amplitude vs stock; PB6 low before PB13 off. The named timing presets are starting points, not a measured pop fix |
| M8 | Command-to-audio latency loopback | Trigger on serial command, record audio output onset | End-to-end ms including amp turn-on |
| M9 | Supply ripple, crank/ground loops, released-pin bias | Scope/PSRR sweep, released pin voltages, sleep current | Alternator ripple rejection; no floating/back-powered lines |
| M10 | ≥60 min soak + thermal/stress | Long playback, thermal chamber if available | No dropouts, stuck mute or volume jumps |
| M11 | Level-matched ABX (last) | Only after M1–M10 | No subjective claim without matched levels and M1–M10 deltas |

Stop if the hardware identity, electrical limits, audible transient limits, idle-current budget or recovery route cannot be established. A clean register trace alone does not close the electrical checks.
