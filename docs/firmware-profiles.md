# L7870 NOR firmware profiles

For every option, use **Full** with `--dsp-gate --tv-ir`. All measurements below include the DSP gate and three amplifier starts per 60 seconds with 30 seconds of extra backoff. The gate requires MainServer readiness messages. The builder leaves DSP gating and TV IR off unless explicitly enabled.

Run from the repository root.

```sh
python3 target/n32g031/build.py build/full --profile full --dsp-gate --tv-ir --amp-cycle-max 3
python3 target/n32g031/build.py build/daily --profile daily --dsp-gate --without can-tap,audio-trace
```

Sizes in bytes of 0.7.1, measured on 2027-01-02 with Clang 23.1.8 and GCC 16.2.0. The older columns are from 2027-01-01 and kept as history. Every profile fits both the slot and the 50,688-byte limit that keeps the legacy settings page. See the [flash budget](flash-budget.md#current-sizes) and [storage migration](storage.md).

| Profile | Clang | GCC | Clang, 2027-01-01 | GCC, 2027-01-01 | Omitted options |
|---|---:|---:|---:|---:|---|
| full | 50,244 | 50,164 | 50,644 | 50,404 | None |
| daily | 49,248 | 49,200 | 49,648 | 49,368 | TV IR, DVD keys, CAN loopback, injection and auto-baud |
| dsp | 49,468 | 49,428 | 49,800 | 49,640 | TV, touch and fixed IR, DVD keys, CAN loopback and injection, RGB effects |
| diagnostics | 49,844 | 49,892 | 50,236 | 50,100 | TV IR, DVD keys and RGB effects |
| minimal | 39,696 | 39,688 | 39,464 | 39,468 | All 21 options below |

## Individual savings

Bytes saved against Full with just that exclusion, in the same sources. The older columns are the estimates of 2027-01-01. Shared code and compiler optimizations make savings nonadditive. Use comma-separated names after `--without` to remove additional features from a profile. Companion reads [F4 02](protocol.md#f4-02-build-options) and the F6 power capabilities.

| Flag | Clang | GCC | Clang, 2027-01-01 | GCC, 2027-01-01 | What is removed |
|---|---:|---:|---:|---:|---|
| `power` | 3,700 | 3,704 | 3,880 | 3,872 | F6 power management, including presets and history |
| `can` | 3,820 | 3,752 | 4,076 | 3,884 | F5 extensions, including all CAN options below and GM telemetry |
| `macros` | 316 | 304 | 308 | 312 | Steering macros |
| `audio-log` | 1,044 | 1,048 | 1,072 | 1,072 | Audio counters and trace |
| `tv-ir` | 248 | 108 | 216 | 124 | TV tuner keys |
| `can-autobaud` | 520 | 556 | 492 | 612 | Automatic bitrate search |
| `can-tap` | 184 | 164 | 204 | 200 | Passive CAN tap |
| `can-inject` | 80 | 80 | 76 | 80 | CAN frame injection |
| `can-loopback` | 136 | 140 | 140 | 140 | CAN loopback tests |
| `can-rules` | 644 | 596 | 720 | 628 | Signal rules and PDC beep |
| `can-filters` | 324 | 352 | 376 | 348 | Traffic filters |
| `can-pdc` | 96 | 88 | 88 | 88 | Parking sensor beep |
| `touch-ir` | 240 | 216 | 176 | 220 | Touch IR |
| `fixed-ir` | 16 | 16 | 16 | 28 | Fixed keys 76 and 77 |
| `dvd-keys` | 76 | 64 | 116 | 92 | DVD key commands |
| `audio-trace` | 308 | 272 | 336 | 312 | F4 09 timeline only, counters remain |
| `power-history` | 152 | 164 | 192 | 156 | Power history |
| `power-profiles` | 92 | 92 | 80 | 96 | Built-in power presets |
| `rgb-effects` | 84 | 96 | 76 | 92 | RGB effects, static colors remain |
| `gm-telemetry` | 488 | 528 | 508 | 564 | GM telemetry extensions |
| `panel-learning` | 208 | 280 | 312 | 352 | Panel learning, existing mappings remain |

Reproduce the measurements with `python3 target/n32g031/tests/profile_sizes.py build/sizes-clang clang` and repeat with `build/sizes-gcc gcc`. Each CSV reports application bytes, savings and remaining space in the 51,200-byte slot. Sizes depend on compiler version and source revision.
