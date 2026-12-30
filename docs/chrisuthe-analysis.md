# Chrisuthe FYT findings for OpenFYT

Based on Antigravity's saved checkouts. The WK2 observations describe one vendor build. No head unit was connected for this review.

## Decoder traffic

The [7870 wiki raw stream notes](https://github.com/chrisuthe/7870-Projects/wiki/11-Raw-Frame-Stream) and [decoder protocol](https://github.com/chrisuthe/7870-Projects/wiki/15-The-Decoder-Box-Protocol) at wiki revision 83a1a4e trace vehicle CAN through a decoder box to serial bytes, MCU E9 messages and finally SYU module 7 update 1019. A 2E type identifies a decoder message. Treating it as a vehicle CAN identifier would mislabel the data.

**Keep the existing transport.** In [core.c](../target/n32g031/app/core.c), bus_emit sends a buffered prefix in E9. The [native tests](../target/n32g031/tests/core_test.c) already concatenate E9 payloads in host_takes. Android consumers should likewise retain partial frames across callbacks and drain all complete frames before waiting for more. Reset partial state on disconnect. A missing callback alone cannot distinguish an unsupported vendor service from an idle decoder.

The Android companion now subscribes to 1019 alongside codes 1000–1003. Its read-only DecoderStream tests use the existing adapter_framing fixture `2E 20 02 01 01 DB`. Replay it split at each byte boundary and twice in one callback. Expect one and two frames respectively. Reject a corrupted checksum, then recover on the next valid frame. Disconnect halfway through a frame and check that its suffix alone produces no event.

## Android integration

- [fyt-vendor-dsp a53a06e](https://github.com/chrisuthe/fyt-vendor-dsp/tree/a53a06e/hudsp/app/src/main/java/com/syu/ipc) corroborates [FytServiceClient](../android/src/org/openfyt/companion/FytServiceClient.java) registration order. Transaction 3 takes callback, update code and update flag. Transaction 4 omits the flag. This checks parcel layout only. Module 0 status callbacks cannot establish module 7 support.
- [wk2-climate 4a31226](https://github.com/chrisuthe/wk2-climate/tree/4a31226) reports empty synchronous reads and late initial values. On reconnect, restore subscriptions and show unknown values until updates arrive. Avoid inferring zero or off from silence.
- [7870-Projects 6284954](https://github.com/chrisuthe/7870-Projects/tree/6284954/probe) provides a comparison point for callback observations. Compare recorded bytes before interpreting climate fields.

## Hardware limits

[7870-bus-survey cb09539](https://github.com/chrisuthe/7870-bus-survey/blob/cb09539/HARDWARE_MAP.md) reports ttyS2 at 115200 with 88 55 framing and a vendor N32P48F64 string. The speed and header agree with [OpenFYT's host protocol](protocol.md). Neither establishes pin compatibility, firmware compatibility or a portable Android device path.

[wk2-bridge 0108365](https://github.com/chrisuthe/wk2-bridge/tree/0108365) observes direct vehicle CAN. [wk2DashCam 6b7bef4](https://github.com/chrisuthe/wk2DashCam/tree/6b7bef4) handles reverse video in Android. Neither establishes MCU pin assignments. The separate truck survey checklist was excluded from the repository per its handling instructions.

## WK2 telemetry evidence

The local FYT7870-SAAB 2025 LiJun export supplied two additional references.
The following class names refer to these builds only.

- `com.syu.ms`, SHA-256 `2805d487d54ebf6896b80eef227cbd939a5a22236ffb3a873d392b935844f18d`.
  The `i0.sc` parser matches the wiki layouts for 374/41. Its variant check
  includes 41. Cases 34 and 35 apply `j0.b0.D1` to each rear and front byte.
  Rear outputs correspond to MAIN 18–21. No metric distance thresholds appear
  in this lookup. Retain the raw codes until measured positions can be paired
  with individual sensors on the actual decoder.
- `com.syu.canbus`, SHA-256 `e0d521a0f9e103dfbb0561b4042193d7a24e433a7c9cfc06e645ccc2e4278459`.
  The PA Jeep activities and their 0374 layouts associate update numbers with
  gauge labels, units and scale factors. The G-force screen labels code 369
  km/h, but the available stationary capture cannot confirm moving speed.
  The companion retains raw speed for 28. The separate 5A dyno speed has
  unit bits. Optional equipment can emit placeholders, even plausible values.

Replaying the published 52 payload yields 14.6 V, 161 °F coolant and 19.1 psi
oil pressure under these conventions. No independent instrument readings
were available. See the [companion field guide](../android/README.md#wk2-doors-parking-sensors-and-decoder-fields).

### Settings reports for base 374, variant 41

The service's `i0.sc` case 64 selects 22 sub-IDs for this variant. The
companion uses the corresponding `Activity_374_*` value lists in the CAN-bus
APK. It keeps wire bytes separate from normalized update values. For example,
in sub-ID 64 the second data byte 20 maps to update 123 value 2, displayed
as a five-minute engine-off power delay. Unknown sub-IDs stay raw.

For `5D`, `Activity_374_Other` selects the beeper label for 358 on vehicle ID
2687350. The door-shutdown label applies to different IDs. Its list for 416
excludes this vehicle. For `5F`, `Activity_374_AmbientLightSet` assigns codes
199–206 from most to least significant bit, followed by color preset and RGB.
Tests use synthetic settings packets.

### Additional SYU labels in the 2025 LiJun CAN-bus APK

The table uses zero-based payload offsets including the settings sub-ID at P0.
The sub-IDs in the middle column are hexadecimal.

| SYU | Frame and source | Evidence and limits |
| --- | --- | --- |
| 142 | 40 B0, low nibble of P1 capped at 8 | `Callback_0374_XP1_ZiYouGuang.U_CARINDO_COMPASS_POINT`. The app shows the index without guessing its orientation. |
| 147 | 40 C0, P2 | `U_CARINFO_WIN_LIST`. The service also maps bits 0 and 1 to 218 and 223. The Safety and Brakemode activities associate these with side steps. Other bits have no confirmed interpretation. |
| 370 | 40 C0, P3 | `U_CARSET_D40_DC0_D3_B70` identifies only the byte. |
| 416 | 5D, P1 | `Activity_374_Other` offers A/C configuration on selected variants. ID 2687350 is absent from that branch. |
| 514–521 | 40 70, P2 bits 7 to 0 | `Activity_374_PanelButton` binds the eight callback constants to controls. `AdapterCarInfo` checks the switch for value 1. `Xp_374_FunctionlActi` hides menu item 26 for the WK2 profile, so these labels are provisional. |
| 522–523 | 40 80, P2 bits 7 and 6 | The callback constants specify offsets only. No matching WK2 control was found. |

### WK2 support check and passive verification

In the inspected 2025 LiJun service, the factory in i0.ht selects i0.sc for
base 374. The 5D branch forwards P1 to 416 without a variant test. Variant
41 enters the 40 branch containing sub-IDs 70, 80 and C0 (hex). The vendor
callback accepts update numbers below 524. The service caches scalar updates
and suppresses repeats in i0.ht.w0. These paths establish parser support only.

In the CAN-bus app, Activity_374_Other registers for 416 but excludes ID
2687350 from the selector. Xp_374_FunctionlActi starts with item 26 hidden
and the 2687350 branch leaves it hidden. The eight checkbox labels in
Activity_374_PanelButton therefore remain cross-profile references.
The constants for 370, 522 and 523 contain only byte and bit coordinates.
No matching vehicle controls were identified. The new comparison view can
check publication on a connected unit without transmitting decoder commands.

## 2026 LiJun cross-check

The preceding control search and callback limit apply to the 2025 APKs.
The 20260918 stock backup adds two labels. The following references are
to JADX output for these exact APKs. Some unrelated methods failed to
decompile, so absence of a match is inconclusive.

- com.syu.ms SHA-256 `227ea578354ac728991521c653f19d3476c525c278ddcae2f13f165eeb80c0ac`
- com.syu.canbus SHA-256 `a0d7a6610b6d65b73d948a78a21403dee43a919b3c98d08132fe9930ecdd97a1`

In the service, k0/wt.java line 2683 selects rc for base 374. See
k0/rc.java lines 1081–1216, 1302–1334 and 2128–2160 for dispatch and
field extraction. In the CAN app, com/syu/carinfo/xp/ziyouguang/
Activity_374_EVHybird.java lines 40–69 binds **522 to Max Regeneration**
and **523 to E-Save**, with Battery Save and Battery Charge in that order.
The hybrid page is shared. Its menu visibility cannot establish hardware support.
Activity_374_Other excludes 2687350 from the 416 selector. Xp_374_FunctionlActi
leaves panel item 26 hidden on this profile. Activity_374_PanelButton
binds 524 to the [steering-wheel ON icon](#frame-33-and-steering-panel-524). The separate warning handler below identifies 370.

Saved source revisions used for scope and provenance include 7870-Projects
6284954, its wiki 83a1a4e, wk2-climate 4a31226, 7870-bus-survey cb09539,
wk2-bridge 0108365, wk2DashCam 6b7bef4 and fyt-vendor-dsp a53a06e.
See the [decoder matrix and verification checklist](wk2-decoder.md).

## Brake service and periodic 5C evidence

The warning handler resolves the earlier uncertainty about 370. Both
service parsers forward the unsigned byte P3 of 40 C0 to module 7 update
370 (2025 i0.sc and 2026 k0.rc). In the CAN apps, the DEX instructions in
`com.syu.canbus.warn.DataPack$33.onNotify` (2025) and
`DataPack$36.onNotify` (2026) check for 370 and pass its nonzero value to
`UIPAJeepBrakeMode.showWindowTip`. The 2026 DataPack switch explicitly
selects mNotifyPAJeepBrakeMode and update 370 for Grand Cherokee 2687350.
This establishes vendor registration. Physical publication remains untested.

| Value | Meaning in the 2026 initTip switch |
| --- | --- |
| 0 | Handler skips the prompt. No mechanical state implied. |
| 1–4 | Entry blocked by motion, pressed brake pedal, applied parking brake or gear outside Park/Neutral, respectively |
| 5 | Exit blocked by motion |
| 6 | Exit prompt referencing the pedal and parking brake switch |
| 7 | Retraction reported, reset prompt |
| 8 | Reset and service exit reported |
| Other | Unmapped |

The companion only displays the messages. It does not reproduce the dialog's
command path. A cached report cannot establish the present brake state.

[Chrisuthe’s decoder notes](https://github.com/chrisuthe/7870-Projects/wiki/15-The-Decoder-Box-Protocol)
at 83a1a4e record 18 identical `2E 5C 01 01 A1` packets in 20 seconds.
The wiki describes the parser dropping that type. Neither inspected LiJun
base-374 receive path yielded a dedicated 5C mapping. The 2026 switch on
tt.f10911c containing decimal 92 selects a variant, not a received type.
Only the checksum-valid one-byte sample is annotated. Its repetition alone
cannot establish a heartbeat, an equipment state or a link to code 370.

## Cross-variant 5C check

The two ProtocolUpdate APKs provide vehicle catalogs. The 2025 export
(SHA-256 prefix `7c050786ed2f`) and the staged 2026 package
(`b6e7c6941fa2`) both list Grand Cherokee 2014–2022 profile 2687350
and its amplified sibling 5308790 in assets/canbus_sp.db. The catalog
identifies vehicles, without specifying frame meanings. Both IDs have
base 374. The app keeps the existing 2687350 scope.

The following receive paths distinguish the outer type from payload
byte P0. Numbers in the frame columns are hex. Service classes refer
to the LiJun APKs identified above.

| Outer type | P0 | 2025 / 2026 parser | Evidence |
| --- | --- | --- | --- |
| 20 | 5C | i0.jb / k0.hb | Base 334 checks a second byte and the foreground app. |
| 28 | 5C | i0.jb / k0.hb | Base 334 forwards P1 to callback 233. |
| 4E | 5C | i0.z3 / k0.x3 | The nested switch consumes P1. |
| 5C | 01 | i0.sc / k0.rc | No dedicated handler identified for the WK2 sample. |

To reproduce the distinction, follow the selector at the parser's type
offset, then check whether the nested selector reads that offset plus
two (P0 after the length byte). The CAN app constants ending in D28_D5C
or D4E_D5C also describe nested fields. None of these matches establishes
a callback for the outer 5C frame. The first three rows describe code
paths, not packets observed on a WK2.

Single-capture reports count validated 5C frames with exactly one byte
01 separately from all other payloads. The first differing event number
and complete frame allow comparison against the original JSONL. These
counts have no effect on confidence scoring.

## Remaining base-374 receive paths

The 2026 k0.rc receive switch at lines 1217–1301, 1429–1464, 1468–1662
and 2439–2500 covers the remaining input, preset, indicator, CD and 4C
reports. The 2025 i0.sc switch gives the same frequency, indicator, CD
and 490 coordinates. The CAN app's Callback_0374_XP1_ZiYouGuang names
the radio frequency slots, RDS, CD track, time and text callbacks.
The service helper l0.c0.a logs its first two arguments as right and left.
These bits are shown independently of the vendor camera UI.

For 20, the source key, value and raw bytes remain visible. Dispatch depends
on the selected profile, active source and foreground app. The 2026 q3,
r3 and s3 methods target drive mode, off-road and race options respectively.
The companion displays the request without opening activities or sending
commands. It keeps numeric identifiers for unnamed keys and flags.

For the other families, k0.wt.i0 uses the low 16 bits as the base and the
upper 16 bits as the variant. Base 334 selects hb. Base 139 selects x3
except for variant 7, which selects y3. Both bases route through l0.v
for 2E framing. The nested 4E selector 5C resolves to callback 241
via the inlined constant in i.a (2025 h.a). SYU discovery shows the
last nested values and resets them on profile change or disconnect.
They do not contribute to WK2 evidence or identify the outer 5C packet.

## SYU 490 and vendor display evidence

The 2025 and 2026 CAN APKs reference 490 in PAFordDoornumSetAct.
The 2026 CAN app also uses it in Golf7FunctionalDriverAssistanceActi.
These paths are independent. Both use decimal callback IDs.

| Profile | Parser and UI evidence | Read-only interpretation |
| --- | --- | --- |
| PA Ford, base 374 variants 44–61 and 65–76 | i0.sc and k0.rc, 4C P0. ActivityLauncher selects PAFordAllIndexActi, whose keypad page listens to 490. | PAFordDoornumSetAct and PAFordDoornumWindow use 1 incorrect entry, 2 added, 3 erased, 4 edit selection, 13 factory entry view, 14 mismatch, 15 new entry view. These are status messages only. |
| RZC Golf family, 2026 base 160 | k0.w4 routes type 40, P0 30, P3 bits 3–2 to 490. ConstGolf.isRZCGolf gates the listener. The driver assistance layout labels tv_text4 as attention warning sensitivity. | 0 low, 1 medium, 2 high. Leave 3 numeric. The inspected 2025 i0.y4 branch lacks this mapping. |
| WK2, base 374 variant 41 | Same 4C byte extraction as Ford. No corresponding WK2 control established. | Retain the raw value. Neither other profile's label is evidence for WK2. |

The companion displays these interpretations from validated frames.
They do not count as direct callbacks. It does not collect keypad entries,
send commands or change settings.

### Shared base-374 display fields

The 2026 CAN APK classes below are in com.syu.carinfo.xp.ziyouguang.
The shared vendor UI documents a display convention. Actual equipment and
live publication require separate evidence.

| Types | UI evidence and limits |
| --- | --- |
| 12, 13 | Activity_374_TireInfo assigns 406–409 to FL, FR, RL, RR in tenths of kPa, psi or bar per 405. FFFF means unavailable. Activity_374_HybridInfo labels 410 values 0–11. Unlisted values remain numeric. |
| 42, 63 | PAJeepRearSpeakers and its layout label CD states 0–6, shuffle 352, front/rear media 353 and source 356. PAJeepAllIndexActi checks 354 together with 353 but gives 354 no separate name. Activity_374_RearScreenSettings identifies 349–351. |
| 49 | Activity_374_DriveModeSet and AdapterCarInfo index the displayed choices directly. Launch 508 uses 0–8 for 1500–3500 rpm. Shift lights 509–513 use 0–17 for 2000–6250 rpm, both in steps of 250. The final group covers gears 5–8. |
| 53 | PAJeepESaveAct binds 239 to the second switch (Battery Charge) and 240 to the first (Battery Save). The bits are independent. |
| 57 | PAJeepDriveMode and the drive mode layout identify transmission, paddles, AWD, stability, suspension, steering and Eco. The three tracksport icons for 383 highlight neither, Track or Sport. These value tables differ from type 49. |
| 58, 59 | PAJeepShitLight, PAJeepLaunchControl, PAJeepLineLock and PAJeepRaceCoolDown show selection states. The latter binds 396 to Engine Off, both 397 and 398 to Hood Ajar, 399 to Battery Status and 400 to System Status. The two hood bits remain separate. No distinct Cooling Required binding was established. |

### Firmware check for standalone 5C

Checked both available stock MCU Intel HEX images. SHA-256 below covers
address-ordered bytes from 08000000 through the last record with FF gap fill.

- 20260608 `234a9686e008689e2dc87e2c4a0348dd412235b8249bc266cb29d1f65bdf2c51`
- 20260721 `243dbd959ba94611d45ee63e9300fe3bf971978903d98b4d6b6e526b4efbe398`

Neither image contains the literal 2E 5C prefix or the complete WK2 sample.
This check cannot exclude dynamically parsed or constructed messages.
The available MCU transport analysis describes E9 as a serial byte path.
The CAN app's ic_sync_0x5c is a Focus Sync icon. No dedicated decoder-box
firmware or alternative WK2 payload was available to establish the function.

## WK2 callback provenance and shared indicators

The 2025 and 2026 LiJun service command handlers were checked in JADX
fallback output because the normal decompilation skipped their bodies.
All observations below describe vendor logic. The companion only listens.

- **354.** In i0.sc and k0.rc, 42 P1 bits 3 and 4 map to 353 and 354.
  When the pair changes, either bit being set selects m1.u.A or o1.u.z.
  These helpers check the configured Car UI package (default com.syu.carui).
  When both clear, the rear speakers page is eligible only under additional
  foreground and source conditions. PAJeepAllIndexActi uses the same OR
  condition, confirmed in service command 19. PAJeepRearSpeakers uses
  353 for the front/rear selection. No independent user-facing label was
  found for 354. A frame matching this condition cannot prove an app opened.
- **397 and 398.** Both PAJeepRaceCoolDown versions register for the two
  callbacks independently. Both write btn_plus3. All six layout variants in
  each APK label that control Hood Ajar. The Cooling Required control is
  btn_plus6. Neither callback writes it. The screen can reflect whichever
  callback ran last. Keep 59 P3 bits 1 and 2 separate and count differences
  only within a single validated frame.
- **490.** Both base-374 command handlers also have a local publication
  path. In command 22 a first integer of at least 5 goes directly to
  i0.ht.w0 or k0.wt.z0 as callback 490. PAFordDoornumSetAct and
  PAFordDoornumWindow use this for UI values 13, 14 and 15. A 490 callback
  need not originate in 4C. The source of a particular callback cannot be
  inferred from its value. No matching WK2 consumer was found.
- **Standalone 5C.** Rechecked i0.sc.V2 and k0.rc.U2, including the three
  comparisons with decimal 92 in the 2026 receive path. These check
  variants. No outer type 5C handler was identified. The complete sample
  was absent from the DEX, native library and database entries checked in
  both sets of MainServer, CAN and ProtocolUpdate APKs. The available MCU
  E9 analysis describes a serial relay and the two stock image checks are
  recorded above. A literal search cannot rule out dynamically built frames.

The companion subscribes to 353, 354, 397, 398 and 490 outside the
12 guided targets. Live and single-recording reports separate direct
scalar callback counts from valid WK2 frame counts. Totals describe the
observations available in that recording. Cached events, capture gaps
and missing callbacks prevent causal conclusions.

## Frame 33 and steering panel 524

The 2025 LiJun i0.sc and 2026 k0.rc services dispatch decimal 51 (hex 33)
to three unsigned big-endian fields. P0–1 feed 195, P2–3 feed 196 and
P4–6 feed 197. The D30 names in Callback_0374_XP1_ZiYouGuang conflict
with both dispatchers. Type 30 carries the decoder version.
Xp_374_OilDisplayActi reads 156–165, leaving the WK2 meanings, scales
and unavailable values for 195–197 unresolved.

The same seven bytes have documented uses in base 424. LiJun i0.qe and
k0.oe, Callback_0424_XP_KeLeiAo and Xp_424_OilDisplayActi agree on variants
12, 16, 17 and 22–24. The 2026 parser adds 25–30, where the 2025 parser
used language callback 105. The companion labels these longer reports
as the 2026 layout.

| Payload | Base 424 callback | Reading in tenths | Unavailable |
|---|---|---|---|
| P0–1 | 101 | Average fuel consumption | FFFF |
| P2–3 | 104 | Average speed in km/h | FFFF |
| P4–6 | 102 | Total distance | FFFFFF |

Frame 38 P0 bits 1–0 (100) select L/100 km, km/L, US mpg or UK mpg in
order. Bit 3 (99) selects km or mi. The companion waits for a ten-byte
unit report and clears cached readings on profile changes. Matching byte
widths alone cannot establish these meanings on WK2.

For 40 70 the 2025 service ends at P2 and callback 521. Its exclusive
callback limit is 524. The 2026 k0.rc handler adds P3 bit 7 as 524
(0x20C) and raises the limit to 525. Activity_374_PanelButton binds it
to btn_plus3 in layout_0373_rzc_jeep_panelbutton. Xp_374_FunctionlActi
shows panel 26 on variants 12, 13, 88, 90 and 91 and hides it on WK2.

Both releases of RZC_Jeep_PanelButton use that view for base 373
U_SET_STEER_MAIN (172), sourced from 19 P0 bit 5 in i0.rc and k0.qc.
The ic_rzc_jeep_button3_n and _p assets match across releases. Both show
a steering wheel and ON. Only the highlight changes. This establishes
the display state. WK2 publication and the physical function remain open.

A literal search for 2E 33 07 and 2E 40 04 70 found no matching samples in
the six local MainServer, CAN and ProtocolUpdate APKs (including native
libraries and databases), the checksum-checked Intel HEX reconstructions
of stock MCU builds 20260608 and 20260721, or the saved Chrisuthe projects.
Dynamic assembly remains possible. No decoder-box firmware was available.

## Motion callbacks and steering overlay

In the 2025 i0.sc and 2026 k0.rc LiJun services, decimal case 40
(frame 28) sends the first unsigned little-endian word unchanged to both
1031 and 369, then the second to 1032. Callback_0374_XP1_ZiYouGuang
names 369 U_CARSET_D28_D0_D1. PAJeepGForceAct prints that integer
directly in tv_text5. Matching 369 and 1031 readings come from the same
source and cannot independently establish a road-speed conversion.

Case 41 (frame 29) passes the steering bytes and a reference magnitude
of 4600 for variant 41 to the tracking helper. The 2026 k0.wt.i helper
decodes signed little-endian, scales and clamps the result to the camera
overlay range, and supports a reversed or static display. The reference
magnitude therefore describes overlay scaling. Physical angle and direction
still need an independent measurement.

## Additional L6315 stock update check

The N32 entry extracted with bench.read_update from the 2025-03-28
NOR_53_L6315_N32P48F64_E60_V:1.0_FYT mcuall6315.bin is 42,819 bytes
(SHA-256 `4d26e3d6514d9dd61d92987dad52284dd358134dd15475f79f158dbe3549c860`).
The packaged entry contains no literal 2E 5C, 2E 33 07 or 2E 40 04 70.
This search cannot resolve dynamically assembled frames. The CAN APK
entry in FYTBACKUP.7z is zero bytes and supplies no additional parser.

## Full LiJun application and system package review

Verified the September 2026 AllAppUpdateA13.bin against the project's
recorded SHA-256. Scanned all 43 APKs for Jeep identifiers, callback names,
the complete 5C sample and potential firmware assets. The bundled CAN
and MainServer APKs match the previously inspected stock copies byte for
byte. The packaged ProtocolUpdate APK (SHA-256 prefix 20cb01e27acb)
differs from the staged copy. Its canbus_sp.db and canbus_hsp.db match
the earlier databases, while canbus.db differs.

| Grand Cherokee profile | Stock catalog labels | Xp_374_FunctionlActi panel 26 |
| --- | --- | --- |
| 786806 | DVD in canbus.db and canbus_hsp.db, Low in canbus_sp.db | Shown |
| 852342 | DVD AMP in canbus.db and canbus_hsp.db, High.AMP in canbus_sp.db | Shown |
| 2687350 and 5308790 | 2014–2022 and 2014–2022.Amp in canbus_sp.db | Hidden |

The companion displays 40 70 P2 selections on the panel-enabled profiles.
A report ending at P2 clears the previous P3 icon. These are frame values,
not proof of physical equipment or direct callback delivery.

In com.syu.carui (SHA-256 prefix 1edccc46f707), ActivityPA_Peep_RearSpeaker
registers 353 and 354 but has no individual onNotify case for either.
Callback_0374_XP_Jeep_All provides byte and bit names for 354, 397, 398
and 490 and repeats the D30 names for 195–197. The rear-speaker handler
clears the track and both clocks when 190 is FFFF. MainServer k0.rc
case 67 maps 190 to 43 P0–1, big-endian.

Scanned decompressed operations in 23 partitions of the August 2026
6318_1.zip payload for the full 5C sample and vehicle identifiers.
No exact sample appeared. The scan checked available operation hashes.
It did not unpack every compressed file inside partition filesystems.
Additional checks covered the November 2022 L6315 container, October
2025 and January 2026 NOR binaries and checksum-checked HEX records,
and June 2025 and July 2026 SHTU updates. None contained literal 2E 5C,
2E 33 07 or 2E 40 04 70. These searches cannot exclude dynamic parsing.

## Recursive firmware review

The August 2026 6318_1.zip payload yielded 23 partitions. SHA-256 matched
the manifest for every reconstructed image. The six EROFS filesystems
were odm, product, system, system_ext, vendor and vendor_dlkm. The first
product extraction stopped on case-colliding notification names. The
full verification and retry succeeded. Both Arcturus.ogg and arcturus.ogg
were read separately from the image and identified as Ogg audio.

The review traversed the boot and vendor_boot LZ4 ramdisks, 27 APEX
payload filesystems, nested APKs, JARs, skins and 143 Chromium resource
packs. The September LiJun AllAppUpdateA13.bin and companion configuration
archives were also traversed. File signatures identified ZIP containers
including cabinet.data and Can_Back.ogg. The latter holds two WebP assets
and can_1573316.xml for a different profile. The four launcher skins share
identical DEX content. A byte sequence resembling profile 2687350 alone
does not establish a handler.

Four encrypted resource ZIPs inside AllAppUpdateA13.bin could be listed
but their 6,031 entries could not be read with the available access.
They are res_doublecamera.ogg, res_fourcamera2.ogg and the two res_bt.ogg
files under core_ogg and core_ogg/UI1. No standalone decoder-box firmware
or new WK2 mapping for 5C, 195–197, 354, 397, 398, 490 or 524 was confirmed
in the readable files. The scan does not rule out code constructing frames
at runtime or data in unrecognized proprietary formats.

### Factory diagnostics and display conventions

- system/priv-app/DeviceTest/DeviceTest.apk contains
  com.DeviceTest.CanbusTestActivity. It enables module 7 callback 1019 and
  main module 0 callbacks 114 and 115. Its main listener uses the first
  integer for voltage and current respectively, with no stated scale.
  OpenFYT subscribes passively. The factory activity also changes the
  selected profile and transmits test data. OpenFYT does neither.
- PAJeepGForceAct writes 369 directly to tv_text5. All six
  layout_0374_pa_jeep_g_force.xml variants pair this field with km/h.
  The same activity labels 227 as negative left, zero neutral or positive
  right. This applies to the signed big-endian word at 52 P0–1. It does
  not determine the physical calibration of the separate 29 overlay.
- The 2025 i0.sc and 2026 k0.rc handlers for 27 send nonzero P0 plus
  P1 shifted left eight bits to 388 on variant 41. Zero P0 takes a
  separate unavailable path. PAJeepRaceCoolDown uses P0 minus 40 °F
  when P1 is 1 and (P0 minus 80) / 2 °C otherwise. The main climate
  path uses (P0 minus 79) / 2 °C. Both conventions are preserved.
- Activity_374_Other and AdapterCarInfo index 416 directly on base 374
  variants 44–61 and 65–76. Values 0–4 display 14 Hand, 14 Auto,
  16 Hand, 16 Auto and 18 Hand. WK2 retains the raw 5D P1 value.
