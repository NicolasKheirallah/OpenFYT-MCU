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
  3 (XP). This describes the vendor transfer handler. Chrisuthe's
  [vehicle list](https://github.com/chrisuthe/7870-Projects/wiki/14-Supported-Vehicles)
  identifies the WK2 box as PA.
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
