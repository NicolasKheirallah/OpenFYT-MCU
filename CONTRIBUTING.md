# Contributing

This repository holds reference-side experiments. Use synthetic fixtures, state assumptions and identify the origin and license of contributions. Do not submit proprietary code, binaries, disassembly, private captures, identifiers or credentials. Keep the simulator (`prototype`) free of physical I/O. Register access belongs in `target`, serial access only in `target/n32g031/control.py`. Include tests for changed behavior and run the README commands. Review [provenance](docs/provenance.md) before participating in separate implementation work.

## CI builds and releases

The Host tests workflow uploads two artifacts on pushes and pull requests.
OpenFYT-Companion contains a developer APK except on Companion release tags.
OpenFYT-MCU contains 16 ZIPs covering L7870 and experimental L6315, each
with NOR, SHTU, YIN and AYI builds with and without E60. Extract the matching
archive before use. Each contains one file at its root, Stm32ud.bin for
L7870 or mcuall6315.bin for L6315. The extra L7870 binaries let Companion
select the installed branch and camera setting.

To build the archives locally, run
`bash .github/scripts/package-mcu.sh build/ci-mcu` with the firmware toolchain.

Release tags are independent. For MCU releases, set `RELEASE` in
`target/n32g031/build.py` to the full version and push the matching tag
(for example, `mcu-v0.6.2`). Companion tags use the version in AndroidManifest.xml.
Each tag starts its own run. Publication requires all tests and a matching
version. The MCU packaging check compares each ZIP with its expected variant,
version and, where available, the raw Companion download.
Restrict release tag creation to trusted maintainers.

Configure these GitHub Actions secrets before tagging.

- Both use `OPENFYT_RELEASE_PUBLIC_KEY` (RSA public key in PEM format).
- MCU uses the matching `OPENFYT_RELEASE_PRIVATE_KEY` (PEM) to sign the raw
  Companion downloads. CI verifies each signature before publishing.
- Companion uses `OPENFYT_APK_KEYSTORE_BASE64` (base64 of the existing signing
  keystore), `OPENFYT_APK_KEY_ALIAS`, `OPENFYT_APK_KEYSTORE_PASS` and optionally
  `OPENFYT_APK_KEY_PASS` when the key password differs.
- Companion release tags also require `OPENFYT_EXPECTED_APK_CERT_SHA256`, the
  expected production APK signing certificate SHA-256 fingerprint (hex, with or
  without colons). CI verifies the signed APK certificate and embedded MCU update
  key against these trusted values before upload. Configure a protected GitHub
  `release` environment with required reviewers for the publishing job.

### Verify a tagged release

Each component tag publishes `source.txt`, `toolchain.txt`, `SHA256SUMS` and `SHA256SUMS.sig` alongside its assets. Both tag types now require the release signing key pair in the release job. The manifest includes the component artifacts, metadata and any raw MCU signatures. CI rebuilds the default MCU update without the object cache and compares it byte for byte before release.

Download the assets for one tag into a clean directory. Using the trusted public key obtained independently, verify the signature before checking the files.

```sh
openssl dgst -sha256 -verify /path/to/trusted-public.pem -signature SHA256SUMS.sig SHA256SUMS
sha256sum -c SHA256SUMS
```
