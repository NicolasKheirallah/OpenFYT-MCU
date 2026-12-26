# Provenance record

| Input | Origin | Disposition |
|---|---|---|
| Project goals | Owner conversation with prior exposure to firmware analysis | Reference side only |
| PWR-001, C17 model and tests | New synthetic design written in that same session | Reference side only |
| Parking fixture | Handwritten synthetic events and expected results | Reference side only |
| target/n32g031, HU specification | Written in the same exposed session. Behavior observed by running a private original image in a machine model. Register layout from the public device header | Reference side only. Not independent |
| Vendor images, disassembly, private logs, credentials | External to this project | Excluded |

## Separation plan

Treat this entire repository as reference-side material. It has no independently approved inputs yet. A repository boundary alone cannot establish clean-room independence.

1. An observation team keeps private source material and captures outside this repository. Document the device, permitted source, stimuli, observed outputs, units, timing uncertainty and repeatability.
2. A reviewer checks origin and rights, removes implementation details, and records the reviewed artifact digest, decision, identity and date. Keep rejected drafts out of the implementation workspace.
3. An independent team without exposure to reference material receives only the approved contract and permitted public documentation in a separate workspace. Do not copy this prototype or its fixtures into it.
4. A validation team reports differences through observable input/output cases. Record review history and obtain appropriate review before making independence or compatibility claims.
