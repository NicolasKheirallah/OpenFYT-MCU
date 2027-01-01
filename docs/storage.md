# Flash storage, trial records and updates

Read from the source in `target/n32g031/app`. Sizes are bytes; words are 32 bit, little-endian.

## Map

| Range | Content | Written by |
|---|---|---|
| `0x08000000`–`0x08001DFF` | Resident bootloader | Never by OpenFYT |
| `0x08001E00` | Bootloader hand-over flag (`1` = wait for an update) | `enter_bootloader()` |
| `0x08002000`–`0x0800E7FF` | Application, at most 50 KiB (51,200 bytes) | The bootloader |
| `0x0800E800`–`0x0800EBFF` | Settings log, 2 pages of 512 | `store.c` |
| `0x0800EC00`–`0x0800EFFF` | Trial log, 2 pages of 512 | `trial.c` |
| `0x0800F000`–`0x0800FFFF` | Stock settings | Never; read once by `import.c` |

## Settings record (`store.c`)

| Word | Content |
|---|---|
| `0` | Magic `0x31535946`, written last |
| `1` | Store version (high half) and data size (low half) |
| `2` | Sequence number; the highest wins |
| `3..` | The `Settings` struct |
| last | CRC-32 of words `1` to the end of the data |

The data ends after the last part that is set: 228 bytes without macros and options, which older builds also read, 260 with macros, 348 with CAN options, 372 with audio options, 408 with Intelligent Power Management (`PowerPolicy`), 412 once settings built into an image were applied. A save chooses a free page or the other page and never erases the page that supplied the current loadable settings. A CRC-valid record from another version is kept and can be read through the same part-repair ladder at boot. If no safe target remains, the save returns `STORE_FOREIGN` without touching flash. A record with a bad CRC is ignored. If the newest record holds values this build refuses, only the part with the bad value is reset: the power limits, the power policy, the policy, the macros, the CAN options or the sound options. If that is not enough, all of these are reset. Learned keys and the rest are kept; failing that, the next older readable record is tried. A build that leaves a part out (`build.py --without`) stores and keeps that part's settings but does not check or use them.

When upgrading from the earlier 4+4 layout, the larger application overwrites old settings pages 0–2. First boot can recover one valid record from the surviving page at `0x0800E600`. It may be one to three saves older than the newest pre-update record. This fallback is used only when the new settings log has no readable record.

## Settings built into the image (`preset.c`)

`build.py --settings` adds a list of runs (offset, count, bytes) and a 4-byte mark, the CRC-32 of that list. If the mark in the stored settings (offset 408) differs, the runs are written over the settings at start-up, before the controller logic starts, and the result is saved with the new mark in one record. A power cut before the save therefore leaves the old settings, and the next start applies them again. If the result is not valid, the supply limits of `PowerPolicy` are cleared; if that does not help, the stored settings are used unchanged and nothing is saved. With storage state `failed` the runs apply to the defaults at each start and are not saved. A build without settings keeps the mark. Builds older than this one do not read a 412-byte record: they use the newest shorter one that is left.

## Stock import (`import.c`)

Runs only while the settings log is blank. It reads the original's page in force (8 pages of 512 at `0x0800F000`; word `0` is `0xEEEE` or erased, word `1` zero), each further word being a 16-bit key and two bytes of the value table. The table is used only if its marker is intact and an unfinished copy of it agrees with it. When the marker is the pending-update value `0xA9`, the chunk-A reset that stock applies before reading is reproduced: key 0 bit 2 is set, the second flags byte becomes `0x20`, the tuple bytes become `02 00 00 FF`, the threshold bytes become zero, and those fields are marked present before conversion. Stock's inverted beep bit (key 0 bit 2 means beep enabled) is inverted into OpenFYT's beep-off line bit; learned key modes are accepted as any byte, missing steering key rows keep defaults, and out-of-range window fields are clamped to their valid limits. The serial speed is not stored by the original.

## Trial record (`trial.c`)

A page holds one image: magic `0x314C5254` (written last), image ID, its complement, a sequence number, then an append-only log of `TICK` (`0xFFFF0000`, one 15 s slice paid in advance), `FELL` (`0xFFFF5AA5`, handed to the bootloader) and `CONFIRMED` (`0x434F4E46`). The image ID identifies the installed build (`F4 05` reports it), so reinstalling the same build continues its record and a different build starts a new one; with two pages a new image uses a blank page, an unfinished header or, last, the oldest record. A new image gets 20 slices; after a hand-over it gets 8 per retry. Bit 7 of the reported trial state means no record could be written and time is counted in RAM.

The old 4+4 trial pages 0 and 1 occupied the new settings pages; old trial pages 2 and 3 occupy the new trial log. On first boot, a legacy trial marker in either settings page causes the new trial pages and both old marker words to be retired before a matching image ID can be adopted. If PVD or a flash fault blocks that first attempt, the trial continues in RAM-only mode. The next successful settings save (already supply/PVD/backoff-gated) retries migration once; it does not spin on flash, and the RAM trial state continues until the retry succeeds.

## Wear and timing

A record takes one 512-byte page. A ready host starts a five-tick countdown on the last edit, so the save becomes due after 4–5 s. With the ready gate closed, the core requests a save immediately. The board still checks supply, active waveforms, imminent audio transitions and the write cooldown. Power-down and bootloader hand-over paths can request an earlier bounded flush, still behind PVD, supply, ADC, waveform and trial-write gates. Continuous edits are checkpointed after a 15 s maximum interval rather than postponed forever. Flash writes are at least 250 ms apart. Transient failures retry after 15 s, with a 60 s backoff after repeated failures; a permanent foreign/no-target state performs no flash operation. At the fastest ready-host cadence, 900 records/hour means 450 erases/page/hour. Actual endurance, erase/program time and brownout behavior require silicon measurement. Flash waits are bounded and feed the watchdog; an interrupted record fails its CRC and leaves the other loadable record in place.

## Resident bootloader and watchdog

On hand-over, the application retries a transient settings failure once when supply permits. It also retries the boot flag once, checking the page again before programming. The resident loader replaces the application request (`1`) with its own status (`2`). If power fails before the erase, the previous application can start again. If it fails after the erase, the blank flag leaves the resident loader available for a new transfer. Neither path supplies a second copy of the application.

Run `python3 target/n32g031/tests/recovery_parity_test.py <openfyt.bin> <stock-full.hex>` with the sibling ELF and the July 21, 2026 stock dump. The test reboots from flash snapshots at erase and program boundaries. It seeds the handshake counters near expiry to test the last two ticks. The model cannot establish electrical brownout thresholds or the state of a partially programmed word.

The application's watchdog keeps running across the hand-over. A disassembly of the stock bootloader shows it feeding the watchdog from its main loop and delay loop.

## Route B (update through `com.syu.ms`)

The companion calls the FYT toolkit service `com.syu.ms` / `app.ToolkitService`, takes module `0`, and sends command `27` with integers `{3, 0, 0}` and a unique shared-copy path, one way. It reads and validates one byte snapshot, writes that exact snapshot to a fresh read-only file, re-reads and rechecks its SHA-256 and signature, then sends the path. It never overwrites that dispatch file in place. The service still opens the path later, so binding verification through service consumption would require file-descriptor/content-handle IPC. A Binder success means queued, not completed; confirm the reported MCU version afterwards. None of this IPC path has been tried on the unit.

### L6315 settings

The NOR E60 images from November 2022 and March 2025 check markers at byte offsets 221 and 222. Both must be `56`, except that the first may be `A9` during update. The 112 two-byte values include six banks of 24 steering samples starting at byte 7. A key is imported only if every channel is present. L7870 key modes and time windows are absent. An update resets the beep bit, second flags byte and tuple, and retains the threshold.

OpenFYT appends six additional six-byte keys after the original 412-byte settings layout. L6315 writes a 448-byte payload. Shorter OpenFYT records load with those six slots unassigned. The stock pages remain read-only. Existing OpenFYT keys retain their slot numbers and take on the corresponding fixed functions.
