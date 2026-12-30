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
