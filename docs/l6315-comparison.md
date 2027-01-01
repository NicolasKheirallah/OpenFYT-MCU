# OpenFYT 0.7.0 vs. stock FYT L6315

**Stay on stock if you need a board-proven daily driver.** OpenFYT is an experimental option for owners who want to inspect MCU behavior, customize the firmware or reproduce a fault in the emulator. Both stock versions already support 24 steering functions.

This comparison covers FYT UIS7862 units with the Nations N32G031 and stock version string `NOR_53_L6315_N32P48F64_E60`. The two reference images are dated **2022-11-17** and **2025-03-28**. A UIS7862 processor alone does not establish compatibility. Exclude Topway TS10 and GigaDevice `G23P48F64` boards. Check the [full MCU identifier](user-guide.md#l6315-head-units-fyt-uis7862) before choosing an image.

## What you gain

| Goal | OpenFYT benefit | Practical limit |
|---|---|---|
| Diagnose a power or communication problem | A compatible host can query [live diagnostics](protocol.md#0xf2-live-diagnostics-snapshot) and inspect MCU events alongside serial traffic. | OpenFYT extensions require a client that understands them. The stock Android interface may never display them. |
| Keep learned controls when switching | On first use, OpenFYT reads recognized stock settings and saves subsequent changes in its own log. The stock pages stay untouched. | Changes made in OpenFYT do not sync back to stock. Keep your original firmware and a backup. |
| Investigate missed holds or unexpected restarts | The [comparison test](../target/n32g031/tests/l6315_parity_test.py) runs the same inputs against your build and both originals. You can change the [controller code](../target/n32g031/app/core.c) and repeat the test. | The emulator measures UART traffic and pin transitions. It cannot verify the wiring or Android integration. |

## What carries over

| Scenario | Stock behavior | OpenFYT behavior |
|---|---|---|
| Steering wheel learning | 24 fixed functions, including 11 Android actions | Learn, list and clear all 24. Each assignment uses six ADC readings. |
| Ignition returns while Android is preparing to suspend | Host power drops for five seconds | Repeats the five-second power cycle. A restart during this window is expected. |
| Ignition returns after suspend completes | PB14 and PB15 drop together. The power key returns after about one second, then host power about 200 ms later. | Reproduces that order and timing in the emulator. Parked serial wake and deep-off starts follow separate paths. |
| Normal ignition loss | Camera power drops around 600 ms and illumination around 1.1 seconds. | Confirms ignition loss after 600 ms and turns illumination off 500 ms later. Accessory retention or a configured delay can shift these edges. |
| Fan on cold boot | Off | Off. OpenFYT still turns the fan on when waking from sleep. |

### Which settings survive?

An existing OpenFYT record takes priority. With a blank OpenFYT log, the importer recognizes the [NOR E60 stock layout](storage.md#l6315-settings) and accepts a key only when all six channels are present. The migration test saved a learned key in each original firmware and passed its flash contents to OpenFYT. This checks both migration paths without establishing that every vendor setting transfers.

Older OpenFYT records keep their slot numbers. The six additional slots start unassigned, and existing slots use the L6315 fixed actions. Check assignments after upgrading.

## Measured hold times

With all 24 slots assigned and the default budget of 6,000 instructions per simulated millisecond, the emulator measured time from a steady press to completion of the UART frame.

| Firmware | 2-second mute action | 5-second action (`01 00 11 04`) |
|---|---:|---:|
| Stock 2022-11-17 | 2,064 ms | 5,074 ms |
| Stock 2025-03-28 | 2,064 ms | 5,064 ms |
| OpenFYT NOR E60 | 2,038 ms | 5,038 ms |

All three passed the key and suspend checks. Neither hold produced a duplicate or an extra short press on release. OpenFYT reuses a match while the six readings remain identical and runs the timers every tick. The small timing differences include filtering and transmission time. They do not predict a perceptible speedup in a vehicle.

To repeat the comparison, substitute local paths for the three firmware containers and run from the repository root.

```sh
python3 target/n32g031/tests/l6315_parity_test.py OPENFYT.BIN STOCK_2022.BIN STOCK_2025.BIN
```

## Remaining gaps

The physical steering ladder, noisy inputs, Android learning screen, fan on wake and actual host power sequencing still need board testing. OpenFYT ignores `32`, `06 23` through `06 26` and `C6`. The 2022 image gave no reply, which leaves its internal writes unknown. See the [user guide](user-guide.md#l6315-head-units-fyt-uis7862) for command details and the [flashing warnings](../README.md#warnings-read-before-flashing) before testing on hardware.
