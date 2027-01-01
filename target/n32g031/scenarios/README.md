# Scenario format 1

Each line is `TIME COMMAND`, with time in milliseconds since the start. `#` starts a comment. The same files run on the desktop (`openfyt-scenario FILE...`) and through JNI in the MCU Desk build checks. They run the controller logic only, not the board layer.

- Times never go back. Everything at one time takes effect in file order, before the controller's step for the next millisecond. An input changed twice at one time only shows its last value.
- `expect` looks at the state after all steps up to that time. `sent` and `silent` search what the controller sent since the last line that was not an `expect`.
- The first failed expectation or bad line ends the run. A run without checks does not pass.

| Command | Meaning |
|---|---|
| `acc on\|off`, `reverse on\|off` | Input lines |
| `host_armed on\|off` | PA3 qualification from the board. The parked wake counter advances only while armed. |
| `supply N`, `steering CHANNEL LEVEL` | Analog levels, 0 to 255 |
| `host on\|off` | A host that reports every 2 s and agrees to suspend |
| `send HEX...` | One payload from the host |
| `reset` | Controller restarts. Settings and inputs stay |
| `expect power NAME` | off, supply, host, run, ask, confirm, settle, suspend, sleep, deep, wake |
| `expect LINE on\|off\|released` | supply, host, key, a8, panel, acc, fan, sleep, sound (PB6), mute (PA13), amp, antenna, beep, avdd0 and avdd1 (PF0 and PF1) |
| `expect sent HEX...`, `expect silent HEX...` | A complete payload was, or was not, sent |

| Audio command | Meaning |
|---|---|
| `trace audio on` or `trace audio off` | Record the initial state and each subsequent audio edge with a millisecond timestamp |
| `expect mute_mask N` | Match the PB6 cause mask exactly, decimal 0 to 255 |

[Audio example](audio.txt) covers debug handover, amplifier warm-up, repeated mute, reverse, the panel supply step, beep and a 530 ms dip. To replay a captured scenario, retain input commands and generated expectations in order and remove trace controls, power transition messages and the final summary. The scenario test checks both an unchanged replay and a deliberately inverted amplifier edge.
