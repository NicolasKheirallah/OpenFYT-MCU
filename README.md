# OpenFYT MCU

An open-source project exploring a replacement head-unit controller. The first milestone is a C17 host simulator that distinguishes resuming from sleep, returning during an accessory delay, and starting after power-off.

**Status** · Reference prototype only. No board drivers, serial access, flash image or factory compatibility claim. The authoring session had access to vendor research. See [provenance](docs/provenance.md) before considering any clean-room implementation.

## Run locally

Requires CMake 3.20+, a C17 compiler and Ninja. Omit `-G Ninja` to use your default generator.

```sh
cmake -S . -B build -G Ninja
cmake --build build
ctest --test-dir build --output-on-failure
./build/openfyt-sim < prototype/examples/parking.txt
```

The example ends with two cold starts and one wake. Compare the output with [the expected trace](prototype/examples/parking.jsonl). To try your own timings, pass the grace and sleep durations in milliseconds.

```sh
printf 'on\noff\nwait 250\non\n' | ./build/openfyt-sim 100 500
```

Each line advances a virtual controller and emits a JSON snapshot. The clock moves only on `wait`. The [draft contract](specifications/power.md) defines the synthetic inputs. These are illustrative values with no intended vehicle use.

## Milestones

1. **Working** — deterministic host model, replay fixtures and boundary tests.
2. **Next** — define a simulated telemetry import for MCU Desk with explicit source labels. Keep simulated reports out of live vehicle logs.
3. **Research** — collect consented black-box observations separately, document provenance and review a behavior-only specification.
4. **Future** — independent implementation in an isolated workspace, followed by bench validation of a documented board.

[Contribution rules](CONTRIBUTING.md) · [MIT license](LICENSE)
