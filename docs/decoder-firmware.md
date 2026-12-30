# Identifying the FYT CAN decoder

Open **CAN-Box Health → SYU signal discovery** to see the profile,
the decoder version when available, and the last updater ID reported
by FYT. Record the box label and hardware revision separately. An updater
ID alone cannot establish that an image is compatible.

## What the two LiJun releases establish

- In 2025 i0.sc → i0.ht.L and 2026 k0.rc → k0.wt.M, frame 30 supplies
  a string to module 7 callback 1005. MainServer can replay the cached
  value on registration (2026 k0.xt). The companion displays this separately
  from the frame 30 reading and clears it on a profile change or disconnect.
- The 2025 k0.d and 2026 m0.d selectors use the low 16 bits for the
  base and the high 16 bits for the variant. Base 374 variants 14–18
  select 15 (BNR). Other base 374 variants, including 41 and 81, select
  3 (XP). XP identifies the transfer handler. The WK2 box is listed
  as PA.
- ConnectionCanUp listens on module 14 callback 100. FinalCanUp names
  IDs 1–23. The 2026 m0.e service can replay the current ID, including
  zero before selection. OpenFYT subscribes passively and preserves
  unknown IDs numerically. It never requests selection or transfer.

## Where the image comes from

ProtocolUpdate's ProtocolProvider opens vehicle catalogs. The separate
CAN app's XpUpdateActi opens FYT File Manager. Page_Grid passes the
selected path as update_file. FileReceiver stores that path and the XP
handler m0.z reads the selected file. This path supplies no fixed WK2
filename, bundled image or download URL. The available N32 updates target
the head unit MCU. The OpenFYT vehicles.bin files are vehicle catalogs
and the AK, C and DU binaries under assets/dsp are audio assets.

## XP transfer observations

LiJun 2025 k0.z and 2026 m0.z publish module 14 codes 0 and 1 as the
file offset and total file length in bytes. Code 2 is the result.
The CAN app's Callback_0003_XP and XpUpdateActi label values 1–8 as
started, transferring, success, failure, mismatch, excessive size,
CRC error and file error. The service can suppress unchanged values.
Missing counters are possible even during a transfer.

OpenFYT shows the last observed result only after module 14 code 100
reports ID 3. A predicted XP profile alone does not enable these labels.
A complete byte count describes the sender's position. Only a separate
result of 3 reports success. The companion never initiates a transfer.

In 2026 m0.z, W2 describes the selected file using its length and
the sum of unsigned bytes, both big-endian 32-bit values. X2 advances
in chunks of up to 64 bytes. V2 handles E1 and E2 on this separate
update path. There is no 5C branch in that handler.

## Encrypted resource inventory

The archive directories expose the following encrypted file entries.
Counts exclude directory records. Only member metadata was available.

| Resource pack | Entries | Visible file types |
| --- | ---: | --- |
| Double camera | 3,765 | PNG, XML, WebP, two ZIPs and one extensionless entry |
| Four camera | 1,261 | XML, PNG, GLSL, WebP, JPEG and one extensionless entry |
| Bluetooth | 447 | PNG, XML and one extensionless entry |
| Bluetooth UI1 | 558 | PNG, XML and one extensionless entry |

The two nested names are raw-1024x768.zip and raw-2000x1200.zip.
No visible member name identifies a WK2 image. Contents remain unverified
without accessible extracts or the matching archive credentials.

## Executable and memory layout checks

Run `python3 prototype/tools/decoder_image.py INPUT` on a raw image or
a ZIP containing one UPDE member with an optional same-stem BIN. All offsets are relative to the
uncompressed input. The [layout inspector](../prototype/tools/decoder_layout.py)
reports evidence independently of filenames, vehicle profiles and updater IDs.

- For [ELF](https://refspecs.linuxfoundation.org/elf/elfspec.pdf) executable
  and shared object headers, the scanner checks encoding, table bounds
  and load segment sizes and alignment. It reports e_machine, entry,
  file offsets, virtual and physical addresses and file versus memory
  sizes. Addresses are header values. Relocation and actual flash placement
  require separate evidence.
- For [PE](https://learn.microsoft.com/en-us/windows/win32/debug/pe-format),
  it follows the offset at 0x3C from each MZ candidate and checks the
  indicated signature. This is a signature check only.
- The raw vector heuristic looks for a word-aligned stack pointer in
  0x20xxxxxx, three nearby Thumb handler pointers below 0x20000000 and
  four zero reserved words at offsets 28–43, as in the
  [Arm CMSIS Cortex-M4 startup example](https://github.com/ARM-software/CMSIS_5/blob/develop/Device/ARM/ARMCM4/Source/GCC/startup_ARMCM4.S).
  Vendors can populate these slots or use other address ranges.

### Results for the 67,648-byte sample

No ELF magic or PE signature was present. The sole MZ at decimal 60308
has a relative pointer of 0xA3101FFA beyond the member. No sequence of
16 zero bytes occurs anywhere, excluding the intact example vector
layout above. This cannot exclude Cortex-M hardware. The observed file
boundary at 1024 has no established relationship to a flash address.

As a control, the July 2026 stock N32 app produced a vector candidate
at offset zero with initial SP 0x20001090 and reset vector 0x0800CCB5.
An OpenFYT ELF fixture reported Arm and five load segments matching
GNU readelf. These controls belong to the head unit, not the decoder.

### Hardware checks in the host updater

Both LiJun XP handlers (2025 k0.z and 2026 m0.z) start their file
counters at zero. The visible metadata carries length and sum. Neither
handler reads a processor ID, board revision, destination address or
entry point from the selected file. In 2026 the profile 11993544 branch
changes transfer timing and response handling. Both versions also
special-case 8716727 on a CRC error. These branches do not compare a
board identity with the file. The UI defines result 5 as mismatch, but
neither inspected XP class explicitly publishes that result. Silence
cannot confirm compatibility.

A matching board identifier and revision from the decoder plus a vendor
release manifest would establish intended fitment. A documented executable
or linker map for that build would establish the CPU and address ranges.
No such pairing was available for this sample.

## Comparing vendor packages

Run `python3 prototype/tools/decoder_image.py first.zip --compare second.zip third.UPDE`.
The output is one JSON record per input. The comparison flags repeated
UPDE digests even when filenames differ. Each paired BIN is inspected
independently. No update is sent. The scanner never substitutes a BIN
for an UPDE.

Four Simple Soft product pages linked ZIPs with same-stem BIN and
UPDE members. The site served these downloads over HTTP after HTTPS
certificate validation failed. ZIP CRCs passed. This checks file integrity
without authenticating the publisher. Use these samples for analysis only.

| Product page | Build label in BIN | UPDE bytes | BIN bytes | App vector offset | Initial SP | Reset vector |
| --- | --- | ---: | ---: | --- | --- | --- |
| [RP5-CH-004](http://www.ssinterface.com/show.php?id=742) | R4 V1.01.100BYPS | 39,872 | 43,968 | 0x1400 | 0x20002440 | 0x0800AA97 |
| [RP5-CH-001](http://www.ssinterface.com/show.php?id=744) | CH V2.00.111BYPS | 54,976 | 59,072 | 0x1400 | 0x20002D58 | 0x0800E5A3 |
| [CH-SS-07](http://www.ssinterface.com/show.php?id=745) | CK V1.01.108BYPS | 57,088 | 61,184 | 0x1400 | 0x200035C8 | 0x0800EDD7 |
| [FD-SS-D3](http://www.ssinterface.com/show.php?id=738) | SF02D1.01.110BYPT6 | 68,984 | 84,344 | 0x4000 | 0x20004548 | 0x080147AF |

The raw BINs have little-endian Cortex-M style startup and application
vectors. GNU Arm objdump in Thumb mode shows Thumb-2 instructions in
the CH-004 and CH-SS-07 applications. The reset vectors are odd Thumb
pointers. Assuming a 0x08000000 base, all eight reset targets fall inside
their files. The two candidate application bases are therefore 0x08001400
and 0x08004000. Stack pointers fall in the 0x20000000 region. They do
not determine total SRAM capacity or a chip part number.

The first three BINs share an identical 4096-byte startup region
(SHA-256 `de1876978f8eaf9633c7a2b6edd81cc5575ab742324da48a37fca6bc8ea93ddb`).
It contains IAP SS-V2.13S and has initial SP 0x200018D8 and reset
vector 0x08000C01. Each BIN range [0x1000, 0x1400) equals the first
1024 bytes of its own UPDE. FD-SS-D3 begins with SP 0x20001400 and
reset vector 0x08003005. Only the length relationship holds there.
The scanner computes the possible prefix length by subtracting the
BIN length after the second vector table from the UPDE size. It reports
a matching offset only after exact comparison.

Relative to each application vector table, +0x00 holds the stack pointer,
+0x04 through +0xE8 hold 58 odd in-range words, and +0xEC holds the
serial baud setting 0x9600 (38,400). The reserved slots at +0x1C through +0x28 repeat a
handler address. At +0xF0 the first three have AIAP V1.10U and the fourth
has FF fill. The build label begins at +0xFC. These offsets describe the
BIN application, not the UPDE header.

The original 67,648-byte download has no paired BIN. Even a matching
product listing for an earlier release does not establish its board,
memory map or compatibility. No BIN or UPDE is included in the repository.

## Artery target checks and serial settings

The [target inspector](../prototype/tools/decoder_targets.py) recognizes
two Thumb routines in the readable BINs. They load a word at 0x1FFFF7F0,
take its top byte (address 0x1FFFF7F3), and compare the value at
0xE0042000 against different PIDs for each project byte. The scanner
requires the address references, branch signatures and PID comparisons.
A PID literal in isolation is insufficient. In particular 0x700301C5
also occurs in the F413 part table with a different package.

| Project | PID | Candidate in the routine | Flash | SRAM options |
| --- | --- | --- | --- | --- |
| 05 | 700301C5 | AT32F415CBT7 | 128 KiB | 32 KiB |
| 05 | 700301C4 | AT32F415RBT7 | 128 KiB | 32 KiB |
| 04 | 700301C3 | AT32F413CBT7 | 128 KiB | 16, 32 or 64 KiB |
| 04 | 700301C1 | AT32F413RBT7 | 128 KiB | 16, 32 or 64 KiB |

The [OpenOCD part table](https://www.openocd.org/doc/doxygen/html/artery_8c_source.html)
supplies PID, model, flash and 1024-byte page sizes. Artery documents
[configurable F413 SRAM](https://www.arterytek.com/cn/product/AT32F413.jsp)
and [F415 SRAM](https://arterytek.com/en/product/AT32F415.jsp).
Artery's [F413 identification example](https://www.arterychip.com/download/APNOTE/AN0021_AT32F413_Get_started_guide_ZH_V2.0.4.pdf#page=31)
and [F415 guide](https://www.arterychip.com/download/APNOTE/AN0022_AT32F415_Get_started_guide_ZH_V2.0.5.pdf#page=23)
explain the project and PID combination. The latter example differs
from the actual BIN reads and OpenOCD on the project address and RBT7
PID. The table follows the observed checks and OpenOCD names. Verify
the part marking before relying on a package assignment.

| BIN | Routine file offset | Compared variants | Initial application SP above 0x20000000 |
| --- | --- | --- | ---: |
| RP5CH004 | 0x8764 | CBT7 only, both families | 9,280 bytes |
| RP5CH001 | 0xD4AC | CBT7 only, both families | 11,608 bytes |
| CHSS07 | 0xD9C0 | CBT7 only, both families | 13,768 bytes |
| FDSSD3 | 0x1C9A | CBT7 and RBT7, both families | 17,736 bytes |

The first three checks occur in the application and the last in the
startup region. Their flags establish recognized parts only. A 128 KiB
window at 0x08000000 ends at 0x0801FFFF. All four reference 0x0801FFF0.
The first three also compare the final 1 KiB page at 0x0801FC00.
The FDSSD3 initial stack pointer exceeds a contiguous 16 KiB SRAM
window at the assumed base. No installed part or active SRAM setting
can be read from these files. The standalone UPDE has no such readable
routine and inherits none of these assignments.

The application field at +0xEC is a little-endian serial rate. In RP5CH001
the load at file offset 0x57F2 feeds the configuration passed at 0x5868.
The routine at 0xA334 divides the peripheral clock by the selected rate
and writes the divider at USART1 base 0x40013800 plus 8. The alternate
path loads 115,200. The FDSSD3 application checks the same field against
a seven-rate table at 0x13460. All four store 38,400. This field cannot
establish the active serial rate or vehicle CAN bit rate. The scanner
retains the original word and adds a baud label only with a corroborating
reference. The UPDE prefix is a separate structure.

## CAN and LIN peripheral evidence

The generic scanner follows Thumb calls in the application and checks
the peripheral addresses used by the called routines. These are static
observations of initialization code. No transceiver or connector was
probed. Offsets below are hexadecimal positions in the public BINs.

| BIN | GPIO setup | CAN1 routine | RX / TX pin candidates | USART2 LIN path |
| --- | --- | --- | --- | --- |
| RP5CH004 | 5924 | 68EE | PB8 / PB9 | No detected match |
| RP5CH001 | 4BF8 | 8E86 | PB8 / PB9 | No detected match |
| CHSS07 | 581C | 82FE | PB8 / PB9 | No detected match |
| FDSSD3 | 45C4 | 71E2 | PA11 / PA12 | 12E70 |

The first three routines set up two GPIOB pins before calling a CAN1
routine that reads control at 0x40006400, clears doze and requests
freeze. The fourth configures GPIOA and calls another CAN1 routine
that requests freeze and checks status. The pin pairs differ even
though the firmware recognizes overlapping MCU families. An absent
signature cannot establish that CAN2 or LIN is absent.

FDSSD3 also prepares PA2 and PA3 near a USART2 configuration path.
The setup selects 9,600 baud, loads the 0x40004400 peripheral address
and calls a clock-divider routine. The following calls select 11-bit
break detection and enable LIN in CTRL2. This corroborates the build
banner independently of its text. The application header's 38,400
setting belongs to a different configuration path. Neither value
identifies the CAN bit rate.

Reference definitions are in Artery's [F413 GPIO header](https://github.com/ArteryTek/AT32F413_Firmware_Library/blob/master/libraries/drivers/inc/at32f413_gpio.h),
[F415 peripheral map](https://github.com/ArteryTek/AT32F415_Firmware_Library/blob/master/libraries/cmsis/cm4/device_support/at32f415.h),
[CAN control layout](https://github.com/ArteryTek/AT32F415_Firmware_Library/blob/master/libraries/drivers/inc/at32f415_can.h)
and [USART break and LIN definitions](https://github.com/ArteryTek/AT32F415_Firmware_Library/blob/master/libraries/drivers/inc/at32f415_usart.h).

Both paired ZIP inspection and standalone BIN comparison report
`peripheral_evidence`. The unpaired V2.00.127BYPS download has no
readable evidence for these checks. A fresh copy of the manufacturer’s
[listed archive](http://www.ssinterface.com/upload/file/20230825/1692945186852192.zip)
matched the prior V1.01.108BYPS ZIP SHA-256. No new UPDE header fields
or PCB revision identifiers were established. Physical compatibility
requires the target board revision, MCU marking and routing between
the MCU pins, transceivers and harness, together with a matching release.

## LIN board selection

Only FDSSD3 among the four samples matches this sequence. The inspector
reports `board_selection` under USART2 in `peripheral_evidence`. The
9,600 baud setup is conditional. The following offsets are in the BIN.

| Offset | Observed behavior |
| --- | --- |
| 0x13C0E | Calls 0x140BC to configure PA5 as a pulled-up input. The GPIO routine at 0x6FF0 handles mode 0x48 by setting the latch at 0x7038. |
| 0x13C42 | Calls 0x140DA, which returns 1 for PA5 low. A zero result skips the call to 0x12DDE. |
| 0x13D18 | A separate call to the same reader gates the LIN BUS BOARD diagnostic. |
| 0x12DFE | Calls 0x12E16 to configure PA2, PA3 and PA5 and enable USART2 LIN. PA5 becomes an output at the call at 0x12E6C. |
| 0x12E02 | Calls 0x12EE6, which branches to the GPIO set routine at 0x7098 with GPIOA mask 0x20. This writes PA5 high. |

The initial selection level and subsequent output value describe different
phases. The firmware does not establish whether PA5 connects directly to
a transceiver, a board strap or other circuitry. These observations do
not determine external enable polarity, chip identity or UPDE fields.

### PA5 and the shared output

FDSSD3 samples PA5 at 0x142B6 before the separate LIN gate at 0x13C42.
The first check selects a GPIO output. The second decides whether to
initialize USART2 LIN. The two samples can differ.

| First PA5 sample | Action at 0x142BA | Output configured at 0x142F0 |
| --- | --- | --- |
| High | Keep the current descriptor | PA2 on initial startup |
| Low | Write mask 1 and GPIOB | PB0 |

The application startup table at 0x1475C describes one source and one
destination. Its source displacement at 0x14764 resolves to 0x147EE.
The routine at 0x1461A expands 393 bytes into 4,326 bytes starting at
0x20000000. A negative signed count repeats the next byte that many
times in absolute value. A nonnegative count copies count plus one
literal bytes. The descriptor at 0x20001090 contains mask 4 and GPIOA
(0x40010800). This is a readable BIN initialization record, separate
from the UPDE header.

The writer at 0x14358 loads that same descriptor. A nonzero argument
sets the selected output and zero clears it. With both samples low,
PB0 takes over the output and PA2 serves as LIN TX. This establishes
the firmware assignment and latch polarity only. The external load,
PCB continuity, inverter stages and transceiver part numbers remain
unknown. The inspector reports the assignment in
`board_selection.output_route` only when the startup data, selector,
GPIO setup and writer agree.

### Paired GPIO outputs

In FDSSD3 the routine at 0x8344 writes a selector at 0x20001079.
The first nonzero test selects 2, the second selects 1, and both
clear selects 4. The switch at 0x143E0 reads this byte and calls the
selected output writer at 0x14358 before branching to the PB5 writer
at 0x14298. These values are independent of the PA7 reset codes.

| Selector | PA2 or PB0 latch | PB5 latch |
| --- | --- | --- |
| 1 | High | Low |
| 2 | Low | High |
| Other, including 4 | Low | Low |

The inspector reports these sequential writes in
`board_selection.output_route.selector`. PB5 belongs to GPIOB.
The PA5 board check uses GPIOA. Neither the load on these outputs nor
the physical polarity beyond the MCU is known.

The [vendor product photograph](http://www.ssinterface.com/upload/annex/16789372510.jpg)
shows an enclosed unit marked D1.02.109BYPT6, while the
[published package](https://www.ssinterface.com/show.php?id=738)
contains D1.01.110BYPT6. The QR payload gives model and application
information only. The image provides no legible transceiver markings,
PCB revision or trace continuity. No part or external net is assigned
from that photograph.

## Nominal CAN1 bit rates

The four readable BIN applications configure an external PLL source,
a multiplier of nine, AHB division by one and APB1 division by two.
Their clock calculation routines use 8 MHz for the external source.
This implies a nominal 72 MHz system clock and 36 MHz CAN peripheral
clock. The physical crystal and active clock were not measured.

| BIN | PLL setup offset | Timing call offsets | Prescaler | Nominal kbit/s |
| --- | --- | --- | ---: | ---: |
| RP5CH004 | 0x71D2 | 0x9CE4, 0x9D20 | 32 | 125 |
| RP5CH004 | 0x71D2 | 0x9D04 | 48 | 83⅓ |
| RP5CH001 | 0xD0FE | 0xE080 | 32 | 125 |
| CHSS07 | 0xD4FA | 0xE6C0 | 32 | 125 |
| FDSSD3 | 0xFAB6 | 0x4634 | 8 | 500 |

These are file offsets. The first three BINs pass the timing through
shared state. FDSSD3 supplies it directly to the initialization call.
All four write the timing register at CAN1 offset 0x1C. Both segment
fields contain 3, representing four time quanta each. With one sync
quantum, a bit occupies nine quanta. The prescaler argument is decremented
before the register write. Applying [Artery's CAN timing formula](https://www.arterychip.com/download/FAQ/FAQ0055_How_to_understand_baud_rate_calculation_formula_EN_V2.0.0.pdf)
gives 36,000,000 divided by nine times the prescaler. The RP5CH004
paths are alternatives. A static scan cannot tell which is active.

The scanner reports timing under CAN1 in `peripheral_evidence`. It
withholds `nominal_bps` when the associated clock pattern is missing.
No inferred rate is applied to the unpaired UPDE or used to configure
a device. The application +0xEC word is a serial setting. The CAN
timing comes from executable code and adds no verified UPDE prefix
field. Reset and wake diagnostics describe a transceiver without giving
a part number. No board schematic or legible transceiver marking was
available to identify it.

## Transceiver diagnostics

In RP5CH004 the configuration switch at BIN offset `0x9CCC` stores a byte
at `0x20002233`. The diagnostic switch at `0x9F16` reads that same byte.
The inspector checks both branches and the PC-relative label references
before attaching `mode_evidence` to individual CAN1 timing calls.

| Selector | Vendor label | Timing call | Nominal kbit/s |
| --- | --- | --- | ---: |
| 0x55 | High | 0x9CE4 | 125 |
| 0xAA | Fault-tolerant | 0x9D04 | 83⅓ |
| Other | Det... | 0x9D20 | 125 |

The default label alone cannot establish how detection works. The other
three images lack this verified mapping, even where rates coincide.

The BIN layout reports `transceiver_diagnostics` separately. The reset
message switches at RP5CH004 0x9EE4, RP5CH001 0xE1E0, CHSS07 0xE854
and FDSSD3 0x13D60 map getter results 0, 1 and 3 to POWER ON, WAKEUP
and NORMAL. Other values print UNKNOW STATE (vendor spelling). These
are firmware status values. No diagnostic assigns them to a specific
CAN or LIN chip.

### Table-driven transceiver startup

The inspector follows the GPIO descriptor passed to the startup routine
and checks that its status store feeds the reset diagnostic getter.
Two readable BINs match this path.

| BIN | Descriptor | Call | First PB0 read | Second PB0 read |
| --- | --- | --- | --- | --- |
| RP5CH001 | 0xE390 | 0xE088 | 0x4B22 | 0x4B48 |
| CHSS07 | 0xEA04 | 0xE6C8 | 0x5746 | 0x576C |

On the two-sample path the firmware sets PA15 and clears PC13 (state 3).
PB0 low yields POWER ON. If PB0 is high, the firmware clears both
outputs (state 2) and reads PB0 again. Low yields WAKEUP and high
yields NORMAL. Other branches can skip the probe. The report records
the MCU latch levels under `transceiver_diagnostics.startup_gpio`.
The state 3 levels differ from FDSSD3, so its proposed external pin
roles cannot be transferred to these BINs.

### Full-port masks

RP5CH004 passes the descriptor at 0xA100 to 0x57AE from 0x9D42.
On the two-sample path, setup at 0x573E passes the halfword masks to
0x3BD6. Both eight-pin loops check the mask and update the low and high
configuration registers. Zero masks have separate handling. The two
0xFFFF values reach the driver as full masks.

| Slot | Firmware behavior on this path |
| --- | --- |
| 0xA100 | GPIOB input mask 0xFFFF. The reader at 0x3C96 returns 1 if any selected input is high. |
| 0xA108 | GPIOC output mask 0xFFFF. The clear helper at 0x3CA8 writes the entire mask. |
| 0xA110 | GPIOA output mask 0x8000. PA15 is set in state 3 and cleared in state 2. |

The report uses `startup_gpio.port_masks` for this pattern. No individual
GPIOB status or GPIOC control net can be inferred. The fourth slot is
outside the three configurations traced here. Branches can skip sampling,
and physical pad availability and external polarity remain unverified.

### Sleep and wake GPIO evidence

Only FDSSD3 matched this path in the four paired samples. The scanner
reports `transceiver_diagnostics.sleep_gpio` for the readable BIN. The
driver caches a byte at `0x2000432C`, separate from the reset status above.
Each helper writes two GPIO masks before storing the byte. The writers
at 0x7098 and 0x709C use [Artery GPIO SCR and CLR](https://github.com/ArteryTek/AT32F413_Firmware_Library/blob/master/libraries/drivers/inc/at32f413_gpio.h)
at offsets 0x10 and 0x14 respectively. Levels below describe output latch
writes, without assumptions about external inversion.

| Cached state | Helper offset | PA15 | PB4 | Observed call context |
| ---: | --- | --- | --- | --- |
| 0 | 0x4462 | High | High | After wake or reset/error diagnostic |
| 1 | 0x4484 | High | Low | Sleep request after CAN quiet |
| 2 | 0x44C8 | Low | Low | Second startup sample after PA7 high |
| 3 | 0x44A6 | Low | High | First startup sample, also counter reaches 0x30 at 0x13F94 |

At 0x13FC8 the driver checks for state 1. The call at 0x13FD0 reads
PA7 via 0x4598 and 0x708A (input register +8, mask 0x80). Low takes
the wake diagnostic path and calls the state 0 helper. In a separate
check at 0x13FA0, low selects the reset/repower message and high selects
the error message. The input meaning depends on context.

PCB continuity or a schematic is still needed to identify the connected
IC pins and any inversion. No CAN or LIN part number, UPDE header field
or physical pin measurement follows from these register writes.

### Startup reset classification

FDSSD3 calls 0x4548 from 0x13BB4. It selects state 3 at 0x4552,
configures GPIO and samples PA7 at 0x4564. Only a high sample reaches
the state 2 call at 0x4572 and the second read at 0x457C. Both reads
use the same input helper as the wake check. The result goes to
0x2000432D, read by the diagnostic getter at 0x431E. The inspector
reports this link as `transceiver_diagnostics.reset_probe`.

| PA7 in state 3 | PA7 in state 2 | Reset code | Vendor label |
| --- | --- | ---: | --- |
| Low | Skipped | 0 | POWER ON |
| High | Low | 1 | WAKEUP |
| High | High | 3 | NORMAL |

State 2 therefore serves as the second startup test. It is never a
reset code in this routine. The GPIO sequence is consistent with PA15
as EN, PB4 as active-low standby and PA7 as active-low ERR on a
[TJA1041A](https://www.nxp.com/docs/en/data-sheet/TJA1041A.pdf)
or [TJA1043](https://www.nxp.com/docs/en/data-sheet/TJA1043.pdf)
style interface. Both expose power-on and wake flags through mode
selection. This is a wiring hypothesis only. The report leaves physical
routing and part numbers unset. The probe supplies no LIN identification.

A fresh download of the V2.00.127BYPS archive matched the previous ZIP
(SHA-256 `f2e7aaea0ec6534d5f77edc490d8dc3c14ac2d939adc474bc4589fd3b9782e62`).
Its sole entry is the 67,648-byte UPDE. No mode or pin assignment from
the four reference BINs is assigned to that release.

## Public WK2 update candidate

[T’EYES lists a heated steering wheel update](https://teyes.nz/pages/heated-steering-wheel-canbus-update-jeep-grand-cherokee-wk2-2013-2020)
for the 2013–2020 WK2 and explicitly marks it XP-only and unconfirmed.
Its [published archive](https://drive.google.com/file/d/1FqqqiyLqF-GGGMtb3Nv_N1cIKEPziQ4B/view?usp=share_link)
passed a ZIP integrity check. These identifiers document the inspected
download and do not authenticate the publisher or prove compatibility.

| File | Bytes | SHA-256 |
| --- | ---: | --- |
| RP5-CH-002_V2.00.127BYPS_260420.zip | 42,592 | `f2e7aaea0ec6534d5f77edc490d8dc3c14ac2d939adc474bc4589fd3b9782e62` |
| RP3CH002_V2.00.127BYPS_260420.UPDE | 67,648 | `7eebe844c391410777ac12fccf5eef78a886d1ecd4b5b95b1c5252805e356c26` |

The RP5 and RP3 prefixes differ. No matching PA hardware revision was
established. The payload contained no literal 2E 5C 01 01 A1, 2E 33 07,
2E 40 04 70, 2E 42 03, 2E 59 04 or 2E 4C 01. This does not exclude
dynamic frame construction. The update description does not establish
a heated-wheel meaning for callback 524. No image was installed or
included in the companion.

### Model evidence and file layout

[Simple Soft’s application guide](https://www.ssinterface.com/show.php?id=745)
pairs RP5-CH-002 with CH-SS-07 and lists the Grand Cherokee for 2014–2019.
The T’EYES listing spans 2013–2020. The guide covers interface fitment.
Neither source confirms a particular board revision for this file, or
that RP3CH002 is interchangeable with RP5-CH-002. The companion displays the reported
version for any profile. It makes no vehicle or hardware inference from
that string, which can be cached.

The download is a single-member Deflate ZIP. Its member CRC32 is
`CEBE7C07`. Offsets below refer to the uncompressed UPDE member.

| Byte range (inclusive) | Observation |
| --- | --- |
| 0–639 | Sparse region with repeated FB and several short changing spans |
| 640–959 | 320 bytes of 04 |
| 960–1023 | 64 bytes of FF |
| 1024–67647 | 66,624 remaining bytes |

The transition at 1024 is observable. A header length, processor type,
load address and entry point remain unverified. The XP handler reads
the whole member from offset zero. The 64-byte transport size does
not establish an internal record size.

Run `python3 prototype/tools/decoder_image.py path/to/download.zip` or
pass the extracted UPDE. The tool checks ZIP member integrity and reports the payload SHA-256.
It lists constant spans of at least 64 bytes within the first 4096 bytes.
The XP counters describe how XP would split the file, independent of model. The tool does not authorize or perform installation.

## Matching a standalone update to a BIN

Use `python3 prototype/tools/decoder_image.py release.zip --candidate-bin one.bin two.bin`
for raw BIN candidates. The first JSON line describes the update. Each
following line reports independent checks for a two-vector BIN layout.

- The release token in the UPDE filename is compared with the readable
  application label at +0xFC. Missing or ambiguous tokens give JSON null.
  A filename is a hint, even when the version agrees.
- The size estimate is UPDE bytes plus the BIN application offset minus
  1024. It assumes the length relationship from the four published pairs.
- The prefix check compares the entire first 1024 UPDE bytes with the
  1024 bytes immediately preceding the application vector table.
  Three known pairs agree. FD-SS-D3 does not, so a failed prefix check
  alone cannot rule out a pairing. None of the checks certifies hardware.

For update-to-update comparisons, `--compare` reports differing byte
counts and up to 32 half-open ranges within the first KiB. These are
observed file differences. They do not assign meanings to protected data.

### V2.00.127BYPS comparison

The original ZIP has one local entry at byte zero. Its compressed data
ends at 42,454, where the central directory starts. The end record at
42,570 ends at EOF. No separate BIN member or appended bytes were found.
The [product page](http://www.ssinterface.com/show.php?id=745) still links
the older CHSS07 V1.01.108BYPS package. A local search inspected 421
ZIP-compatible file directories for model names, release tokens and
candidate BIN sizes. It did not inspect every nested archive body.

| Published comparison | Differing prefix bytes out of 1024 | Expected BIN bytes under that layout | Actual BIN bytes |
| --- | ---: | ---: | ---: |
| RP5CH004 | 64 | 71,744 | 43,968 |
| RP5CH001 | 66 | 71,744 | 59,072 |
| CHSS07 | 66 | 71,744 | 61,184 |
| FDSSD3 | 1,016 | 83,008 | 84,344 |

All four BIN build labels differ from V2.00.127BYPS. The first three
UPDE files and the original share constant spans at [640,960) and
[960,1024). Within [84,603) the three older files contain only FB.
The original differs from that fill at [256,259), [303,320) and
[323,352). Their functions remain unknown. The different FDSSD3 layout
makes the pattern unsuitable as a universal format identifier.

A vendor release record linking the exact digest to a BIN and supported
PCB revisions is still missing. A board label and MCU marking would
allow comparison with that record. Matching a model alias, a processor
family or repeated bytes alone cannot establish interchangeability.

### UPDE prefix read boundaries

Three paired BINs contain an exact copy of their own first 1,024 UPDE
bytes at BIN offset 0x1000. Their applications copy 64 bytes from
each of two positions in that region. The source loads below are BIN
file offsets. Both calls in each image use the same halfword copy loop.

| Pair | UPDE 0x000–0x03F | UPDE 0x240–0x27F |
| --- | --- | --- |
| RP5CH004 | 0x1744 | 0x17A6 |
| RP5CH001 | 0x6A50 | 0x6AB2 |
| CHSS07 | 0x9958 | 0x99BA |

The second copy ends immediately before offset 0x280, where the observed
0x04 fill begins. These are read boundaries. They do not establish the
meaning of the contents or a uniform record size. The inspector emits
`paired_bin.prefix_reads` only for an exact 1 KiB match with both source
addresses, counts and copy calls verified. FDSSD3 and the unpaired
V2.00.127BYPS release do not qualify.

The same three boot sections load 0x080013FC at BIN offset 0xAB4.
The instruction at 0xABE reads a 32-bit word and the next comparison
tests for 0xFFFFFFFF. This identifies a distinct read at prefix offsets
0x3FC–0x3FF inside the apparent FF fill. The inspector records the value
and comparison separately in `paired_bin.prefix_tail_read`. All three
values are all ones. The comparison alone cannot establish a field name
or the meaning of other values. No matching boot section is available
for V2.00.127BYPS.

### Prefix tail counter

In RP5CH004, RP5CH001 and CHSS07 the startup code at BIN offset
0x1F4 loads the address of the last word of the matched prefix.
It extracts the low 24 bits and stores them in a working counter.
Under some startup conditions an all-ones word selects the corresponding
word of a second 1 KiB region. The same low 24 bits are extracted there.
The stored 0xFFFFFFFF in all three packages therefore cannot be reported
as an actual length of 16,777,215 bytes.

The code compares the counter with 1,024 at 0x2A0 and checks for zero at
0x362 and 0x4BA. Both calls at 0x39E and 0x4B4 reach 0x54A, where two
address cursors advance by 64 bytes and the counter decreases by 64.
The inspector reports this behavior under
`paired_bin.prefix_tail_read.counter_usage`. The binaries share startup
code, so this is evidence for one implementation across three releases.
The high byte's full meaning, the origin of a populated count and its
relationship to the overall file length remain unresolved. No counter
interpretation is assigned to FDSSD3 or standalone UPDE files.

The 1,024-byte array in the 2026 FYT XP handler (m0.z) buffers incoming
protocol fragments. Its overflow check resets receive counters. It
provides no independent evidence of UPDE header size.

### BIN header read evidence

The inspector reports `header_reads` when code references the exact
field addresses and matches the fixed-width copies. Offsets below point
to the source address loads in the BIN.

| Image | Application +0xFC (20 bytes) | Application +0xF0 (12 bytes) | Startup +0xEC (20 bytes) |
| --- | --- | --- | --- |
| RP5CH004 | 0x1F96 | 0x1FCA | — |
| RP5CH001 | 0x72A2 | 0x72D6 | — |
| CHSS07 | 0xA1AA | 0xA1DE | — |
| FDSSD3 | 0x06FE | — | 0x06F6 |

In the first three images, internal selector 1 copies the build slot
as ten halfwords. Selector 9 copies the AIAP slot as three words.
FDSSD3 uses the same byte loop for the startup and build slots.
A dash indicates no match for that copy pattern. These internal
selectors have no established meaning as wire commands or UPDE fields.

Additional vendor photographs for [RP5-CH-004](http://www.ssinterface.com/upload/annex/16789331150.jpg),
[RP5-CH-001](http://www.ssinterface.com/upload/annex/16789329460.jpg),
[RP5-CH-002](http://www.ssinterface.com/upload/annex/16789330090.jpg)
and [FD-SS-09](http://www.ssinterface.com/upload/annex/16789370560.jpg)
show enclosed units. None exposes legible transceiver markings or
PCB traces. The RP5 label cannot establish RP3 compatibility.

### Startup label and independent build date

All four standalone BIN controls contain a separate 20-byte startup
label slot at file offset 0xEC. The application-relative +0xEC is the
serial rate. These offsets refer to different vector tables. A second
copy of the application label occurs next to a build banner containing
a compiler date and time. No timezone is recorded.

| BIN | Startup label | Build timestamp | Other banner text |
| --- | --- | --- | --- |
| RP5CH004 | IAP SS-V2.13S | 2022-12-29 14:42:20 | LIB 1.10.000 |
| RP5CH001 | IAP SS-V2.13S | 2023-04-03 13:56:25 | LIB 1.10.000 |
| CHSS07 | IAP SS-V2.13S | 2023-06-01 18:29:19 | LIB 1.10.000 |
| FDSSD3 | SS-V2.08 | 2023-04-12 17:37:15 | LIN BUS BOARD |

The scanner reports a build timestamp only for one valid banner near
a matching repeated application label. It checks the YYMMDD token
separately from version and size. All four positive controls agree on
the date. Both the board text and the library version are observations,
not proof of PCB identity or a compatible peripheral configuration.

The [distributor listing](https://teyes.nz/pages/heated-steering-wheel-canbus-update-jeep-grand-cherokee-wk2-2013-2020)
still points to the same single-member ZIP. A fresh download reproduced
its SHA-256. The suffix 260420 suggests April 20, 2026 by analogy with
the four controls. No BIN timestamp verifies that date. A follow-up local
scan checked 424 outer and 82 nested ZIP-compatible archives, including
626 candidate entries. The five entries beyond the size or depth limit
were large firmware, OTA and support bundles. Size-only hits were copies
of a kernel module and an image resource. No matching release was found.

The observations above concern public BIN metadata. They establish no
additional field semantics inside the protected UPDE prefix.

## Searching unpacked firmware

Run `python3 prototype/tools/decoder_image.py candidate.UPDE unpacked/`
on regular files after extraction. The tool reports the first exact
offset, or a reference-to-file offset map for partial matches. It does
not decompress archives. A partial match alone cannot identify a box.

The downloaded file would span 1,057 full 64-byte chunks with an
unsigned byte sum of `0x0069F41B`. These are file properties, not a
record of a transfer. The image contains no standard ZIP, 7z, gzip,
XZ, LZ4 frame, Zstandard, little-endian SquashFS, Android boot or ELF
magic in the tested forms. Its 48-byte span at offset 512 consists
entirely of FB bytes and also occurs in unrelated graphics. The original scan
used offsets 0, 8192, 33000, 64000 and 67600 for this file. The generic
scanner now samples the ends and every eighth of the input length.

### August 2026 FYT comparison

The [firmware inventory](fyt-decoder.md#recursive-firmware-review)
includes the head unit OTA and the separate LiJun application package.
An unaligned byte search of the reconstructed partitions and readable
extracted content found neither the full download nor any of the five
sample spans. A case-insensitive extension search hit `mic.UPDE` at
product partition offset 677086499 (the dot), adjacent to microphone
resource text. No corresponding update file surfaced in the extracted
tree. No literal `2E 5C 01 01 A1` surfaced in this comparison.

The Cortex-M check looked for a little-endian SRAM stack pointer and
Thumb reset, NMI and HardFault vectors in the first 2 MiB at 0x08000000.
It detected the stock N32 application at offset zero. This narrow test
cannot exclude different memory maps, other processors, or differently
packaged images. Four protected packs remain outside the content scan.

## Alternate base 374 callback table

A public [profile list](https://github.com/vasyl91/FYT-Launcher-Mod/blob/65fbd59a6bb6ac24196d6630770ab6246014f8bc/decompiled_com.syu.canbus/classes.dex/sources/com/syu/module/canbus/FinalCanbus.java)
includes 2687350. The same repository contains separate
[487-limit](https://github.com/vasyl91/FYT-Launcher-Mod/blob/65fbd59a6bb6ac24196d6630770ab6246014f8bc/decompiled_com.syu.canbus/classes.dex/sources/com/syu/module/canbus/Callback_0374_XP1_ZiYouGuang.java)
and [524-limit](https://github.com/vasyl91/FYT-Launcher-Mod/blob/65fbd59a6bb6ac24196d6630770ab6246014f8bc/decompiled_com.syu.canbus/classes.dex.new/sources/com/syu/module/canbus/Callback_0374_XP1_ZiYouGuang.java)
tables. The limits are exclusive. Profile number alone cannot select one.

| Frame field | LiJun | Alternate (487) |
| --- | --- | --- |
| 42 P1 bits 3 and 4 | 353, 354 | 341, 342 |
| 59 P3 bits 1 and 2 | 397, 398 | 385, 386 |
| 4C P0 | 490 | 478 |
| 5D P1 | 416 | 404 |
| 40 C0 P3 | 370 | 358 |
| 12 P7–8 | 409 | 397 |
| 13 P0 | 410 | 398 |
| 60 P4–5 and P6–7 | 365, 366 | 353, 354 |

The alternate [cooldown screen](https://github.com/vasyl91/FYT-Launcher-Mod/blob/65fbd59a6bb6ac24196d6630770ab6246014f8bc/decompiled_com.syu.canbus/classes.dex/sources/com/syu/carinfo/xp/ziyouguang/PAJeepRaceCoolDown.java)
also sends both bits to the same button. The alternate table names
183–185 as D30 fields. Those names alone cannot prove a frame 33 mapping.
Its 416 is an RDS field. Never apply a blanket offset across these tables.

## Public resource search

Exact archive names, inner ZIP names and distinctive asset names produced
no verified unpacked copies. The [public Bluetooth skin notes](https://github.com/PimpinPumpkin/fyt7862-mods/blob/24c47f7ff4031c3ce14609754683f00211fffa4c/docs/07-skin-system.md)
describe a different 190000002_yx package. The stock packs here belong
to 190000011_2000x1200. A shared filename cannot establish a match.
