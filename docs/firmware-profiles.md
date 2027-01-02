# L7870 NOR firmware profiles

For every option, use **Full** with `--dsp-gate --tv-ir`. All measurements below include the DSP gate and three amplifier starts per 60 seconds with 30 seconds of extra backoff. The gate requires MainServer readiness messages. The builder leaves DSP gating and TV IR off unless explicitly enabled.

Run from the repository root.

```sh
python3 target/n32g031/build.py build/full --profile full --dsp-gate --tv-ir --amp-cycle-max 3
python3 target/n32g031/build.py build/daily --profile daily --dsp-gate --without can-tap,audio-trace
```

The sizes below are from 2027-01-01. Full has since grown: with Clang 23.1.8 it is 68 bytes too large for the slot, and with GCC 16.2 it uses 51,156 bytes and overwrites the legacy settings page. See the [flash budget](flash-budget.md#report-timing-trim-2027-01-02) and [storage migration](storage.md).

| Profile | Clang bytes | GCC bytes | Omitted options |
|---|---:|---:|---|
| full | 50,644 | 50,404 | None |
| daily | 49,648 | 49,368 | TV IR, DVD keys, CAN loopback, injection and auto-baud |
| dsp | 49,800 | 49,640 | TV, touch and fixed IR, DVD keys, CAN loopback and injection, RGB effects |
| diagnostics | 50,236 | 50,100 | TV IR, DVD keys and RGB effects |
| minimal | 39,464 | 39,468 | All 21 options below |

## Individual savings

These earlier estimates measure bytes saved against Full with just that exclusion. Rerun the size script below for the current toolchain. Shared code and compiler optimizations make savings nonadditive. Use comma-separated names after `--without` to remove additional features from a profile. Companion reads [F4 02](protocol.md#f4-02-build-options) and the F6 power capabilities.

| Flag | Clang | GCC | What is removed |
|---|---:|---:|---|
| `power` | 3,880 | 3,872 | F6 power management, including presets and history |
| `can` | 4,076 | 3,884 | F5 extensions, including all CAN options below and GM telemetry |
| `macros` | 308 | 312 | Steering macros |
| `audio-log` | 1,072 | 1,072 | Audio counters and trace |
| `tv-ir` | 216 | 124 | TV tuner keys |
| `can-autobaud` | 492 | 612 | Automatic bitrate search |
| `can-tap` | 204 | 200 | Passive CAN tap |
| `can-inject` | 76 | 80 | CAN frame injection |
| `can-loopback` | 140 | 140 | CAN loopback tests |
| `can-rules` | 720 | 628 | Signal rules and PDC beep |
| `can-filters` | 376 | 348 | Traffic filters |
| `can-pdc` | 88 | 88 | Parking sensor beep |
| `touch-ir` | 176 | 220 | Touch IR |
| `fixed-ir` | 16 | 28 | Fixed keys 76 and 77 |
| `dvd-keys` | 116 | 92 | DVD key commands |
| `audio-trace` | 336 | 312 | F4 09 timeline only, counters remain |
| `power-history` | 192 | 156 | Power history |
| `power-profiles` | 80 | 96 | Built-in power presets |
| `rgb-effects` | 76 | 92 | RGB effects, static colors remain |
| `gm-telemetry` | 508 | 564 | GM telemetry extensions |
| `panel-learning` | 312 | 352 | Panel learning, existing mappings remain |

Reproduce the measurements with `python3 target/n32g031/tests/profile_sizes.py build/sizes-clang clang` and repeat with `build/sizes-gcc gcc`. Each CSV reports application bytes, savings and remaining space in the 51,200-byte slot. Sizes depend on compiler version and source revision.
