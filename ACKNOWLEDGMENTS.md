# Acknowledgments

Jericho Falls is a clean-room implementation written from scratch under `MIT OR Apache-2.0`. No GPL-3.0 source files are copied or derived into this repository.

We gratefully acknowledge the upstream open-source reverse-engineering documentation, standards, and verification tooling that made this project possible:

- **Moondrop / Qualcomm GAIA / Bluetrum Reverse-Engineering Community:**
  - `FxxkMoondrop` (documented wire-protocol observations for Space Travel and Bluetrum `9ECA0000` devices)
  - `PairFree` (documented Qualcomm GAIA RFCOMM/BLE transport framing)
  - `Gadgetbridge` (documented Bluetooth companion patterns and firmware quirk observations)
  - `PuddingPods` (documented Moondrop Pudding `MD-TWS-056` protocol notes)
- **Hardware Captures & Testing:**
  - `@ziyadizuhir-png` (MOONDROP Pudding `MD-TWS-056` / `fw 3.5.6` live RFCOMM capture & native 10-band PEQ / 3-way battery verification, Issue #2)
  - `Rukariio` (MOONDROP EDGE `fw 1.4.0` live RFCOMM Lightspeed probe, single-channel over-ear battery & 5-band PEQ verification; MOONDROP Block `MD-TWS-030` probe confirming audio-only A2DP behavior)
  - `@cobaltty` (Moondrop Golden Ages 2 `fw 1.2.0` live BLE GATT Lightspeed probe, 5-band BLE PEQ, Multipoint, Firmware `1.2.0`, and AudioCuration ANC verification, Issue #12)
  - `@fishyPo0p` (MOONDROP EVO 2 `fw 1.2.0` live RFCOMM Lightspeed probe, native 10-band PEQ, L/R battery, Gain, and Multipoint verification, Issue #14)
  - `@windigerbus` (MOONDROP MIRAGE `MD-TWS-063` / `fw 3.5.2` live RFCOMM capture, `0xFF` case-battery fix, MIRAGE hardware verification, and Android RFCOMM startup/timeout fixes, Issue #16 / PR #17)
- **Audio & Psychoacoustic Standards:**
  - ISO 226:2023 (*Acoustics: Normal equal-loudness-level contours*)
  - Robert Bristow-Johnson (*Audio EQ Cookbook* RBJ biquad filter equations)
  - AutoEq `.txt` Parametric EQ profile format
  - Super* Review ([squig.link](https://squig.link)) frequency response measurements
  - HiFiEndgame MKV, PEQdB Diamond β and PEQdB Ultra targets, approximated from [PEQdB Studio](https://peqdb.com/studio)
- **Core Tooling & Formal Verification:**
  - Mozilla UniFFI (Rust <-> Kotlin / Swift FFI bindings)
  - Verus & Edelweiss (fail-closed formal verification of `jericho-core` invariants)
  - RustCrypto (`hkdf`, `sha2`, `chacha20poly1305`)
