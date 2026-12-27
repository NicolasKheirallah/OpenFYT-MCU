# Flash storage, trial records and updates

Read from the source in `target/n32g031/app`. Sizes are bytes; words are 32 bit, little-endian.

## Map

| Range | Content | Written by |
|---|---|---|
| `0x08000000`–`0x08001DFF` | Resident bootloader | Never by OpenFYT |
| `0x08001E00` | Bootloader hand-over flag (`1` = wait for an update) | `enter_bootloader()` |
| `0x08002000`–`0x0800DFFF` | Application, at most 48 KiB | The bootloader |
| `0x0800E000`–`0x0800E7FF` | Settings log, 4 pages of 512 | `store.c` |
| `0x0800E800`–`0x0800EFFF` | Trial log, 4 pages of 512 | `trial.c` |
| `0x0800F000`–`0x0800FFFF` | Stock settings | Never; read once by `import.c` |

## Settings record (`store.c`)

| Word | Content |
|---|---|
| `0` | Magic `0x31535946`, written last |
| `1` | Store version (high half) and data size (low half) |
| `2` | Sequence number; the highest wins |
| `3..` | The `Settings` struct |
| last | CRC-32 of words `1` to the end of the data |

The data is 228 bytes when no macro or extended CAN config is set (which older builds also read), 260 bytes when macros are set without `CanConfig`, and 348 bytes when `CanConfig` is configured. Before long records replace short ones, the newest short record is kept. A save uses a free page, else the oldest one that is neither the newest nor the kept one; pages of another version are left alone. A record with a bad CRC is ignored. If the newest record holds values this build refuses, its policy, macros, and `CanConfig` are reset and the rest, including learned keys, is kept; failing that, the next older record is tried.

## Stock import (`import.c`)

Runs only while the settings log is blank. It reads the original's page in force (8 pages of 512 at `0x0800F000`; word `0` is `0xEEEE` or erased, word `1` zero), each further word being a 16-bit key and two bytes of the value table. The table is used only if its marker is intact and an unfinished copy of it agrees with it. Out-of-range fields keep their defaults. The serial speed is not stored by the original.

## Trial record (`trial.c`)

A page holds one image: magic `0x314C5254` (written last), image ID, its complement, a sequence number, then an append-only log of `TICK` (`0xFFFF0000`, one 15 s slice paid in advance), `FELL` (`0xFFFF5AA5`, handed to the bootloader) and `CONFIRMED` (`0x434F4E46`). The image ID identifies the installed build (`F4 05` reports it), so reinstalling the same build continues its record and a different build starts a new one. A new image gets 20 slices; after a hand-over it gets 8 per retry. Bit 7 of the reported trial state means no record could be written and time is counted in RAM.

## Wear and timing

A record takes one 512-byte page. With saves at least 10 s apart while driving, continuous editing for an hour writes at most 360 records, 90 erases per page. Endurance, erase and program times are those of the N32G031 data sheet and have not been measured here. A save is put off while infrared is being sent and on a tick on which the trial log was written. Flash waits are bounded and kick the watchdog. Brown-out behavior during a write has not been characterised; writes are held back while the supply is below the low threshold, and an interrupted record fails its CRC.

## Resident bootloader and watchdog

The application's watchdog keeps running across the hand-over. A disassembly of the stock bootloader shows it feeding the watchdog from its main loop and delay loop.

## Route B (update through `com.syu.ms`)

The companion calls the FYT toolkit service `com.syu.ms` / `app.ToolkitService`, takes module `0`, and sends command `27` with integers `{3, 0, 0}` and the file path, one way. No permission is declared by the caller, and no completion or failure callback is known: confirm the result by reading the version afterwards. `com.syu.ms` must be able to open the path, so the companion copies a picked file to the shared Download folder. None of this IPC path has been tried on the unit.
