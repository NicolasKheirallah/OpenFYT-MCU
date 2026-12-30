# WK2 decoder matrix and verification checklist

Open **CAN-Box Health**. Live WK2 readings require FYT profile 2687350
(base 374, variant 41). Expand **Recording, calibration and trials** for
evidence collection. Keep raw exports private and review marker text before sharing.

Module 7 update 1019 carries fragments of the decoder serial stream.
Validate the checksum after reassembly. Frame types and sub-IDs below are
hexadecimal, SYU callbacks decimal, and P0 is the first payload byte.
[Vendor sources and example captures](chrisuthe-analysis.md) establish
layouts. A decoded value alone does not demonstrate a live SYU callback.

| 2E type | Companion readout or provisional callback mapping |
| --- | --- |
| 07 | Sub-IDs 1–10 decimal → 156–165. Big-endian 16 bits from P1, 24 bits for 5, 6, 9 and 10. |
| 10, 11 | Source and key requests, audio source flag. Read-only. |
| 12, 13 | Tire unit 405 and pressure words 406–409 in tenths, FL/FR/RL/RR. Type 13 P0 → hybrid state 410. |
| 14–16, 18, 1A, 30 | Radio frequency, RDS lines 1–4 and decoder version |
| 19 | P0 selects frequency slot 1–10 → 430–439. Remaining bytes are UTF-8. |
| 20 | P0 key identifier, P1 state or count. Page events 40, 41, 43 map to 310, 359, 384 when the corresponding vendor screen is active. |
| 17, 4D, 4E, 4F | Amplifier, vehicle attitude, tire targets and camera flags |
| 21, 27, 51 | Front climate, outside temperature and rear climate |
| 22, 23, 24 | Rear and front parking levels, doors. Level 10 is the fallback. No distance units. |
| 28 | P0–1 → 369 and 1031 (raw speed), P2–3 → 1032 (RPM). Both words unsigned little-endian. Vendor 369 display uses km/h. |
| 29 | Signed little-endian steering. Check centre, direction and physical scale independently. |
| 33 | P0–1 → 195, P2–3 → 196, P4–6 → 197, unsigned big-endian. WK2 units unknown. |
| 40 | [Settings decoder](../android/src/org/openfyt/companion/Wk2Settings.java) for 00–03, 10, 20, 21, 30, 40, 41, 50, 51, 60, 70, 80, 90, A0, A1, B0, C0, D0, E0 |
| 41 | P0 bits 6 and 7 are right and left indicator flags |
| 42 | CD state 181, repeat 182, random 183, P1 bits 2–4 → 352–354, P2 → 356 |
| 43 | Current and total tracks at P0–1 and P8–9, big-endian. Total time P2–4, elapsed P5–7 in hours, minutes and seconds. |
| 44 | UTF-16 from P4. P0 selects title, album, artist (1–3 → 192–194) or list (4 → 355, one-based P2–3 index). |
| 4C | P0 → 490. [Ford and Golf interpretations](chrisuthe-analysis.md#syu-490-and-vendor-display-evidence) do not establish WK2 meaning. |
| 48 | P0 bits 7–2 → 42, 43, 86, 67, 46, 47. P1 low nibble → 44. P2 → 40. |
| 49 | Drive mode, transmission, traction, suspension, steering, paddles, Eco and race settings. P0 bit pairs → 499–502. P1 top pair → 503 and bits 5–2 → 504–507. P2–7 → 508–513. |
| 52–56 | Vehicle gauges, hybrid power, driving history and charge schedule |
| 57–5A, 60 | Drive setup, shift light, launch settings, dyno and G-force |
| 5C | [Recurring WK2 sample](chrisuthe-analysis.md#cross-variant-5c-check) has payload 01. Reports flag other payloads. Function unknown. |
| 5D, 5F | Microphone and panel settings, ambient lighting |
| 63 | Rear screen, remote lock and source. P0 bits 7, 6 and 5–4 → 349, 350, 351 |

The matrix covers the 47 receive types in Chrisuthe’s wiki table plus the
separately observed 5C. Coverage means the app can interpret documented
fields. Some fields retain only the vendor number. The table does not
establish that every feature is installed or active on any particular WK2.
See [media and input parsing](../android/src/org/openfyt/companion/Wk2Media.java).

[Callback evidence](chrisuthe-analysis.md#wk2-callback-provenance-and-shared-indicators)
shows that 353 or 354 selects the Car UI branch, 397 and 398 share a
vendor indicator, and 490 can be locally generated. The companion
reports the two 59 bits independently and preserves 4C P0 as raw on WK2.

The numeric layouts for 07, 12, 13, 33, 48, 49 and 63 are provisional.
See [field extraction](../android/src/org/openfyt/companion/Wk2Telemetry.java)
for length checks and unit conversions.

| SYU | Source | Current evidence |
| --- | --- | --- |
| 227 | 52 P0–1 | Signed big-endian degrees. Vendor labels negative left and positive right. |
| 388 | 27 P0–1 | [Race cooldown ambient](chrisuthe-analysis.md#factory-diagnostics-and-display-conventions). P0 zero suppresses publication. |
| 370 | 40 C0 P3 | [Brake-service message](chrisuthe-analysis.md#brake-service-and-periodic-5c-evidence). WK2 vendor registration confirmed, live publication unverified. |
| 416 | 5D P1 | A/C selector on PA Ford variants 44–61 and 65–76. Excluded on WK2. |
| 514–521 | 40 70 P2 bits 7–0 | [Panel](chrisuthe-analysis.md#full-lijun-application-and-system-package-review) hidden on 2687350 and 5308790, shown on Grand Cherokee 786806 and 852342 |
| 522 | 40 80 P2 bit 7 | Vendor hybrid label Max Regeneration |
| 523 | 40 80 P2 bit 6 | Vendor E-Save, 0 Battery Save, 1 Battery Charge |
| 524 | 40 70 P3 bit 7 | 2026 steering-wheel ON icon highlight. WK2 publication and physical function unverified. |

## Hardware sign-off still required

- [ ] Record decoder model, trim, service build and profile. Check cold start, sleep,
  reconnect and profile switching on the physical FYT unit. Confirm no stale readings.
- [ ] Save an idle capture and repeat one labeled action and reversal at a time
  while parked. Compare independent recordings against direct callbacks.
  Mark missing equipment or silent callbacks as unobserved. For 370, compare existing passive captures only. Do not trigger brake service for a trial.
- [ ] Check climate units, door sides, steering centre and direction, RPM and
  individual parking sensor bands against independent references. Measure
  stationary targets before publishing any distance conversion.
- [ ] Review passenger-recorded speed data against an independent speed reference
  at several steady speeds. Check 369, 1031 and 1032 separately from 28.
- [ ] Bench-check board identity, UART routing, E9 byte order and loss under
  load, F2 discovery, USB fallback and reconnect. Keep the existing MCU protocol.
- [ ] Verify a same-signer upgrade with retained settings on the target unit.
  Run the release build with the trusted update public key and APK signing
  credentials. Verify the signer and rejection of invalid update packages
  before publishing. Do not use the debug build to flash firmware.
