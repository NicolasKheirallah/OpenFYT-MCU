# Scenario format 1

Each line is `TIME COMMAND`, with time in milliseconds since the start. `#` starts a comment. The same files run on the desktop (`openfyt-scenario FILE...`) and through JNI in the MCU Desk build checks. They run the controller logic only, not the board layer.

- Times never go back. Everything at one time takes effect in file order, before the controller's step for the next millisecond. An input changed twice at one time only shows its last value.
- `expect` looks at the state after all steps up to that time. `sent` and `silent` search what the controller sent since the last line that was not an `expect`.
- The first failed expectation or bad line ends the run. A run without checks does not pass.

| Command | Meaning |
|---|---|
| `acc on\|off`, `reverse on\|off` | Input lines |
| `supply N`, `steering CHANNEL LEVEL` | Analog levels, 0 to 255 |
| `host on\|off` | A host that reports every 2 s and agrees to suspend |
| `send HEX...` | One payload from the host |
| `reset` | Controller restarts. Settings and inputs stay |
| `expect power NAME` | off, supply, host, run, ask, confirm, settle, suspend, sleep, deep, wake |
| `expect LINE on\|off\|released` | supply, host, key, a8, sound, panel, acc, fan, sleep |
| `expect sent HEX...`, `expect silent HEX...` | A complete payload was, or was not, sent |
