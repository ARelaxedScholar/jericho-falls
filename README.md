<p align="center">
  <img src="docs/logo.svg" width="96" height="96" alt="Jericho Falls Logo" />
</p>

<h1 align="center">Jericho Falls</h1>

<p align="center">
  <strong>A ~3.4 MB, 100% free, open-source companion app and Parametric EQ engine for Moondrop wireless earbuds and headphones.</strong><br/>
  No account walls. No ads. No telemetry. Runs 100% offline.
</p>

<p align="center">
  <a href="https://github.com/ARelaxedScholar/jericho-falls/releases/latest">
    <img src="https://img.shields.io/github/v/release/ARelaxedScholar/jericho-falls?include_prereleases&label=Download%20APK&color=D71921&style=for-the-badge" alt="Download Latest APK" />
  </a>
  <a href="https://arelaxedscholar.github.io/jericho-falls/">
    <img src="https://img.shields.io/badge/F--Droid-Add%20Repo-1C1C22?style=for-the-badge" alt="Add F-Droid Repo" />
  </a>
  <a href="https://apps.obtainium.imranr.dev/redirect?r=obtainium://add/https://github.com/ARelaxedScholar/jericho-falls">
    <img src="https://img.shields.io/badge/Install%20via-Obtainium-1C1C22?style=for-the-badge" alt="Install via Obtainium" />
  </a>
  <a href="LICENSE-MIT">
    <img src="https://img.shields.io/badge/License-MIT%20%2F%20Apache--2.0-1C1C22?style=for-the-badge" alt="MIT or Apache-2.0 License" />
  </a>
</p>

Jericho Falls replaces bloated, account-walled vendor apps with a formally verified, sans-I/O Rust core (`jericho-core`) bridged via Mozilla UniFFI to a thin Jetpack Compose Android app (`~3.4 MB` release APK) and a native Linux desktop CLI (`jericho-cli`).

<p align="center">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/1.png" width="240" alt="Home: Battery, ANC & Hardware Gain" />
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/2.png" width="240" alt="Sound: 5-Band & 10-Band Parametric EQ" />
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/3.png" width="240" alt="Profiles: 60s Ear Calibration" />
</p>

---

## Supported Hardware

| Model | Connection | Verified Controls | Hardware PEQ |
| :--- | :--- | :--- | :--- |
| **Moondrop Space Travel 2** (`fw 1.6.0`) | Classic SPP / RFCOMM | Battery (L/R), ANC (`Off`/`ANC`/`Transparency`), Gain (`High`/`Medium`/`Low`), Multipoint, Firmware | **5-band hardware PEQ** (`0A 03` / `0A 06` / `0A 05`) |
| **Moondrop Golden Ages 2** (`fw 1.2.0`) | BLE GATT (GAIA V3) | Battery (L/R/Case), ANC (`Off`/`ANC`/`Wind`/`Transparency`), Gain, Multipoint, Firmware | **5-band hardware PEQ** (43-byte BLE `0A 03` / `0A 06` / `0A 05`) |
| **Moondrop Pudding** (`MD-TWS-056`, `fw 3.5.6`) | Classic SPP / RFCOMM | Battery (L/R/Case), ANC V2, Gain, Indicator LED, Multipoint, Firmware | **Native 10-band hardware PEQ** (74-byte `00..09`) |
| **Moondrop EVO 2** (IEM Earhook, `fw 1.2.0`) | Classic SPP / RFCOMM | Battery (L/R), Gain, Multipoint, Firmware (no ANC hardware) | **Native 10-band hardware PEQ** (74-byte `00..09`) |
| **Moondrop Edge** (Over-Ear ANC, `fw 1.4.0`) | Classic SPP / RFCOMM | Single-channel Battery, ANC, Gain, Multipoint, Firmware | **5-band hardware PEQ** (39-byte `00..04`) |
| **Moondrop Block** (`MD-TWS-030`) & audio-only models | A2DP (no control protocol) | Software DSP over A2DP | **10-band Android Software PEQ**, AutoEq, Ear Calibration, L/R Balance |

**Have another Moondrop model?** (Space Travel Gen 1, Robin, Ultrasonic, Nekocake, etc.)
You can help unlock it in 5 minutes without writing code using the in-app **Lightspeed Auto-Mapper** or **[`CONTRIBUTING_DEVICES.md`](CONTRIBUTING_DEVICES.md)**.

---

## Install

* **Android (Direct APK):** Download `app-release.apk` from [GitHub Releases](https://github.com/ARelaxedScholar/jericho-falls/releases). All release and debug builds share one stable signing key, so updates install cleanly in place.
* **Android (F-Droid / Droid-ify / Neo Store):** Open the **[Jericho Falls F-Droid Repo](https://arelaxedscholar.github.io/jericho-falls/)** page to add the signed repository with one tap or QR code.
* **Android (Auto-Updates via Obtainium):** Tap **[Add to Obtainium](https://apps.obtainium.imranr.dev/redirect?r=obtainium://add/https://github.com/ARelaxedScholar/jericho-falls)** to track GitHub Releases automatically.
* **Linux Desktop CLI (`jericho-cli`):** Build from source with `cargo run -p jericho-cli -- --help` (direct Classic Bluetooth RFCOMM, zero `libdbus` C dependency).

---

## Why Jericho Falls?

- **Lightspeed First:** Instant startup, zero background polling (Android `CompanionDeviceManager` presence wakeups), `< 1 ms` median biquad curve-refitting in release builds, and a **~3.4 MB** release APK (well under the 5 MB ceiling) with Android 15+ 16 KB ELF page alignment.
- **100% Free & Strictly Non-Commercial:** Zero ads, zero paywalls, zero subscriptions, zero telemetry, zero accounts, and zero donation links. Both the base controller and the optional Edge AI companion are free forever.
- **Zero-Knowledge Privacy by Construction:** Works 100% offline forever. Optional multi-device sync encrypts all presets, calibration profiles, and listening analytics locally on your device (`HKDF-SHA256` + `XChaCha20-Poly1305`) before anything leaves your phone or desktop.
- **Clean-Room & Hardware-Safe:** Written cleanly from scratch under `MIT OR Apache-2.0`. Firmware OTA flashing and factory resets are intentionally out of scope to eliminate bricking risks.
- **Fail-Closed Protocol Discipline:** Jericho Falls never guesses Bluetooth UUIDs or opcodes. Any unverified protocol field in [`PROTOCOL_VECTORS.md`](PROTOCOL_VECTORS.md) returns an explicit typed error instead of transmitting speculative bytes.

---

## Features

### Core Audio & Earbud Control (`v0.1` Daily Driver)
- **3-Layer Non-Destructive Parametric EQ:**
  - **Layer 0 (Ear Calibration):** Optional ~60-second A2DP listening quiz synthesizing a personal correction profile and software L/R balance trim without mutating your taste EQ.
  - **Layer 1 (Taste / AutoEq):** Full AutoEq and Equalizer APO `.txt` import/export (including Peaking `PK` and Low/High Shelf `LSC`/`LSQ`/`HSC`/`HSQ` filters), iterative deltas, and a bounded 32-step Undo stack.
  - **AutoEq target matching (Android):** [Use a measurement to fit HiFiEndgame MKV, PEQdB Diamond, PEQdB Ultra, or a custom target](#matching-an-autoeq-target) without uploading your files.
  - **Layer 2 (Dynamic Loudness):** Deterministic ISO 226:2023 equal-loudness compensation for quiet listening levels.
  - **Hardware Biquad Refitter:** Exact pass-through when your peaking bands fit the hardware (5 bands on Space Travel 2, Golden Ages 2, & Edge; 10 bands on Pudding & EVO 2), and sub-millisecond deterministic curve-refitting hard-clamped to `[-12.0 dB, +12.0 dB]` when compressing larger stacks.
- **Accurate Telemetry & Controls:** Single-bud battery reporting (`"In Case"` / `"Offline"`, never fake `0%`), per-model ANC mode switching, hardware gain control, spatial audio (`30°` head-tracking default), Android Quick Settings Tile, Home Screen Widget, 14 themes, and a built-in **Protocol Lab** hex decoder + sanitized trace exporter.
- **Native Desktop CLI (`jericho-cli`):** Direct Linux Classic Bluetooth RFCOMM transport with `status`, `anc`, `gain`, `eq`, and `sniff` commands.

### Matching an AutoEq target

1. In the Android EQ editor, choose **5-Band HW** or **10-Band** and expand **AutoEq · Targets & .txt Import / Export**. Save your existing EQ first if you want to keep it.
2. **Choose measurement**: select a raw frequency response for your earbuds, not a compensation curve or filter list. Use measurements and targets from compatible measurement rigs. Bluetooth EQ read-back does not measure acoustic response.
3. Select **HiFiEndgame MKV**, **PEQdB Diamond** (not Diamond β), **PEQdB Ultra**, or **Import custom target**. The app fits the difference locally and previews the filters and level-matched RMS error. Neither picking a file nor changing the target applies EQ.
4. **Load** replaces Layer 1. Live mode sends it to connected earbuds; Manual mode lets you apply it later. Phone DSP applies immediately when enabled. Use **+ Save** to keep a preset. Existing AutoEq `Preamp:` / `Filter` text still goes in the separate paste box.

Use UTF-8 TXT or CSV up to 256 KiB with two columns (Hz and dB, decimal point), separated by whitespace, comma or semicolon. Frequencies must increase and span at least 20–10,000 Hz. Blank lines, `#` comments and `*` metadata lines are OK. Only the name and resampled levels of each custom target are saved privately on the device (up to 16). **Remove custom target** leaves the original file alone. The measurement is only kept while the panel is open.

The three built-ins are unofficial 64-point approximations of the HiFiEndgame and PEQdB curves in [PEQdB Studio](https://peqdb.com/studio) (2026-12-27). Each is a log-frequency least-squares fit over 20 Hz–10 kHz, referenced to 1 kHz, not a universal earbud preset. AutoEq compares 128 log-spaced points over that range, ignoring absolute SPL and the upper-treble roll-off above it. It generates shared cuts-only peaking filters (−12 to 0 dB per band, Q 0.4–4, 0 dB preamp). The error estimate is for those filters alone, not a physical measurement; extra layers, Phone DSP, or refitting to fewer hardware bands can change playback.

### Extended Suite (`v0.2`)
- **Voice Engine & Multi-Agent Bridge:** `.jfvoice` audio pack manifest validator, deterministic voice intent router (hardware commands + Multi-Agent Call and Message modes), and a 3-tier hierarchical `Track -> Artist -> Genre` EQ preference learner.
- **Zero-Knowledge E2EE Sync & Analytics:** Client-side `HKDF-SHA256` + `XChaCha20-Poly1305` vault encryption with 4 KB padding, deterministic LWW + G-Counter CRDT merging, per-device encrypted listening stats, and an optional self-hostable blind-blob HTTP relay (`crates/jericho-syncd`).
- **Optional Free Tier 2 AI Companion (`Jericho Falls AI`):** Standalone APK (`android/companion-ai`) bound over AIDL (`android/feature-edgeai`) so heavy AI runtimes never bloat the base APK. Enforces strict `TYPE_BUILTIN_MIC` routing (preserving stereo A2DP) and SHA-256 verified data-only model weight downloads.

---

## Formal Verification (`Verus` + `Edelweiss`)

`crates/jericho-core` is pure, synchronous, and sans-I/O (`#![forbid(unsafe_code)]`, `unwrap`/`expect`/`panic`/`indexing_slicing` denied in library code). Four central safety invariants are formally proved under pinned `verus --no-cheating` via `edelweiss` (**33 verified obligations, 0 errors**):

1. **PEQ Write Ordering (`verus/device_session`):** Any hardware PEQ write (`0A 06`) is always preceded by Custom slot activation (`0A 03`) and followed by read-back verification (`0A 05`).
2. **Dual-MAC Isolation & Quirk Safety (`verus/device_session`):** Secondary transport disconnects never tear down a verified primary session; clean pre-handshake BLE disconnects rotate stale LE candidate addresses; spatial audio defaults head-tracking to `30°`; battery sentinels never collapse to `0%`.
3. **Hardware DSP Bounds (`verus/dsp_bounds`):** Band counts never exceed the verified hardware cap (or 16), gains clamp strictly within `[-12.0, +12.0] dB`, undo depth is bounded to 32, and the 29-row ISO 226:2023 table shape is pinned.
4. **E2EE Key Separation & CRDT Merge Laws (`verus/e2ee_crdt`):** HKDF domains are pairwise distinct, `enc_key` is structurally excluded from relay credentials, and LWW / G-Counter merges satisfy commutativity, associativity, and idempotence.

---

## Repository Layout

| Path | Description |
| :--- | :--- |
| [`crates/jericho-core`](crates/jericho-core) | Pure sans-I/O Rust core: codecs, profiles, `DeviceSession`, 3-layer DSP + refitter, voice router, track learner, E2EE vault, listening stats, and Verus proofs |
| [`crates/jericho-ffi`](crates/jericho-ffi) | Mozilla UniFFI 0.33 bridge (`cdylib` + `staticlib`) generating Kotlin (`com.jerichofalls.core`) and Swift (`JerichoCore`) bindings |
| [`crates/jericho-cli`](crates/jericho-cli) | Cross-platform desktop CLI and Protocol Lab sniffer (native Linux RFCOMM) |
| [`crates/jericho-syncd`](crates/jericho-syncd) | Optional open-source zero-knowledge blind-blob HTTP sync relay (`axum` + Dockerfile) |
| [`android/app`](android/app) | Lean Jetpack Compose base APK (`com.jerichofalls.app`, ~3.4 MB release) |
| [`android/feature-edgeai`](android/feature-edgeai) | Thin AIDL client library in the base APK (zero native AI runtimes) |
| [`android/companion-ai`](android/companion-ai) | Standalone free Tier 2 AI companion APK (`com.jerichofalls.ai`) |
| [`SPEC.md`](SPEC.md) | Canonical architectural specification and release gates |
| [`PROTOCOL_VECTORS.md`](PROTOCOL_VECTORS.md) | Hardware-verified wire protocol tables and open `[VERIFY]` cells |
| [`CONTRIBUTING_DEVICES.md`](CONTRIBUTING_DEVICES.md) | 5-minute step-by-step guide to capture and submit your earbuds' protocol |

---

## Quick Start (Build & Test)

### 1. Run Tests & Formal Verification
```bash
# Run all Rust unit, property, and golden hex-vector tests
cargo test --workspace

# Run Clippy fail-closed lint gate
cargo clippy --workspace --all-targets -- -D warnings

# Run Verus / Edelweiss formal verification gate (requires pinned verus on PATH)
cargo test -p jericho-core --features edelweiss --test edelweiss_gate -- --nocapture
```

### 2. Use the Desktop CLI (Linux)
Pair and connect your Space Travel 2 earbuds, find their MAC with `bluetoothctl devices`, and run:

```bash
# Query live battery (renders "Offline / Unknown" when docked, never 0%)
cargo run -p jericho-cli -- status --profile st2-rfcomm --mac AA:BB:CC:DD:EE:FF

# Switch ANC modes (hardware-verified on Space Travel 2 firmware 1.6.0)
cargo run -p jericho-cli -- anc transparency --profile st2-rfcomm --mac AA:BB:CC:DD:EE:FF
cargo run -p jericho-cli -- anc anc --profile st2-rfcomm --mac AA:BB:CC:DD:EE:FF
cargo run -p jericho-cli -- anc off --profile st2-rfcomm --mac AA:BB:CC:DD:EE:FF

# Refit an AutoEq .txt file onto 5 hardware peaking bands
cargo run -p jericho-cli -- eq fit --file my_autoeq.txt --bands 5

# Sniff live frames and export a sanitized trace (no MAC address included)
cargo run -p jericho-cli -- sniff --profile st2-rfcomm --mac AA:BB:CC:DD:EE:FF --trace-out trace.json
```

### 3. Build the Android APK
Prebuilt APKs are uploaded on every green GitHub Actions CI run (`jericho-falls-apks` artifact). To build locally (requires `ANDROID_HOME`, `ANDROID_NDK_ROOT`, and `cargo-ndk`):

```bash
./scripts/build-android-jni.sh
cd android
gradle :app:assembleDebug :app:assembleRelease
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

---

## License & Acknowledgments

Licensed under either of **[MIT](LICENSE-MIT)** or **[Apache-2.0](LICENSE-APACHE)** at your option. See [`ACKNOWLEDGMENTS.md`](ACKNOWLEDGMENTS.md) for upstream reverse-engineering and standards credits.
