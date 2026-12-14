<p align="center">
  <img src="docs/logo.svg" width="96" height="96" alt="Jericho Falls Logo" />
</p>

# Jericho Falls

**An ultra-lightweight, 100% free, open-source companion app and Parametric EQ engine for Moondrop wireless earbuds.**

Jericho Falls replaces bloated, account-walled vendor apps with a formally verified, sans-I/O Rust core (`jericho-core`) bridged via Mozilla UniFFI to a thin Jetpack Compose Android app (`~2.8 MB` release APK) and a native desktop CLI (`jericho-cli`).

> **Download:** Grab the latest Android APK from the [GitHub Releases](https://github.com/ARelaxedScholar/jericho-falls/releases) page.

---

## Vision & Principles

- **Lightspeed First:** Instant startup, zero background polling (Android `CompanionDeviceManager` presence wakeups), `< 5 ms` biquad curve-refitting, and a **2.6 MB** release APK (less than half of our 5 MB ceiling) with Android 15+ 16 KB ELF page alignment.
- **100% Free & Strictly Non-Commercial:** Zero ads, zero paywalls, zero subscriptions, zero telemetry, zero accounts, and zero donation links. Both the base controller and the optional Edge AI companion are free forever.
- **Zero-Knowledge Privacy by Construction:** Works 100% offline forever. Optional multi-device sync encrypts all presets, calibration profiles, and listening analytics locally on your device (`HKDF-SHA256` + `XChaCha20-Poly1305`) before anything leaves your phone or desktop.
- **Clean-Room & Hardware-Safe:** Written cleanly from scratch under `MIT OR Apache-2.0`. Firmware OTA flashing and factory resets are intentionally out of scope to eliminate bricking risks.
- **Fail-Closed Protocol Discipline:** Jericho Falls never guesses Bluetooth UUIDs or opcodes. Any unverified protocol field in [`PROTOCOL_VECTORS.md`](PROTOCOL_VECTORS.md) returns an explicit typed error instead of transmitting speculative bytes.

---

## What It Does

### Core Audio & Earbud Control (`v0.1` Daily Driver)
- **3-Layer Non-Destructive Parametric EQ:**
  - **Layer 0 (Ear Calibration):** Optional ~60-second A2DP listening quiz synthesizing a personal correction profile and software L/R balance trim without mutating your taste EQ.
  - **Layer 1 (Taste / AutoEq):** Full AutoEq `.txt` import/export, iterative deltas, and a bounded 32-step Undo stack.
  - **Layer 2 (Dynamic Loudness):** Deterministic ISO 226:2023 equal-loudness compensation for quiet listening levels.
  - **Hardware Biquad Refitter:** Deterministically compresses N virtual filters onto your earbuds' hardware band cap, hard-clamped to `[-12.0 dB, +12.0 dB]`.
- **Accurate Telemetry & Controls:** Single-bud battery reporting (`"In Case"` / `"Offline"`, never fake `0%`), per-model ANC mode switching, hardware gain control, spatial audio (`30°` head-tracking default), Android Quick Settings Tile, and a built-in **Protocol Lab** hex decoder + sanitized trace exporter.
- **Native Desktop CLI (`jericho-cli`):** Direct Linux Classic Bluetooth RFCOMM transport (zero `libdbus` C dependency) with `status`, `anc`, `gain`, `eq`, and `sniff` commands.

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
| [`android/app`](android/app) | Lean Jetpack Compose base APK (`com.jerichofalls.app`, 2.6 MB release) |
| [`android/feature-edgeai`](android/feature-edgeai) | Thin AIDL client library in the base APK (zero native AI runtimes) |
| [`android/companion-ai`](android/companion-ai) | Standalone free Tier 2 AI companion APK (`com.jerichofalls.ai`) |
| [`SPEC.md`](SPEC.md) | Canonical architectural specification and release gates |
| [`PROTOCOL_VECTORS.md`](PROTOCOL_VECTORS.md) | Hardware-verified wire protocol tables and open `[VERIFY]` cells |
| [`CONTRIBUTING_DEVICES.md`](CONTRIBUTING_DEVICES.md) | 5-minute step-by-step guide to capture and submit your earbuds' protocol |

---

## Quick Start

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
Prebuilt APKs are also uploaded on every green GitHub Actions CI run (`jericho-falls-apks` artifact). To build locally (requires `ANDROID_HOME`, `ANDROID_NDK_ROOT`, and `cargo-ndk`):

```bash
./scripts/build-android-jni.sh
cd android
gradle :app:assembleDebug :app:assembleRelease
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

---

## Hardware Support & Contributing Captures

**Hardware-Verified Today:**
- **Moondrop Space Travel 2 (Classic SPP/RFCOMM, firmware `1.6.0`):** Battery read (`1A 01` / `1B 01`), ANC switching (`Off`, `ANC`, `Transparency`), Gain write & read-back (`High`, `Medium`, `Low`), Multipoint, Custom 5-band PEQ (`0A 03` / `0A 06` / `0A 05`), and Firmware query (`00 05` / `01 05`).
- **Moondrop Pudding (`MD-TWS-056`, Classic SPP/RFCOMM, firmware `3.5.6`):** Battery L/R/Case (`1A 01` / `1B 01`), ANC V2 (`40 03` / `40 04`), Gain (`1E 01` / `1F 01`), Indicator LED (`26 01` / `26 02`), Multipoint (`28 01`), Native 10-band Custom PEQ (`0A 03` / `0A 06` 74-byte `00..09` / `0A 05`), and Firmware query (`00 05` / `01 05`).
- **Moondrop Edge (Over-Ear ANC Headphones, Classic SPP/RFCOMM, firmware `1.4.0`):** Single-channel Battery (`1A 01` / `1B 01 00 <pct>`), ANC (`10 03` / `10 29`), Gain (`1E 01` / `1F 01`), Multipoint (`28 01`), Native 5-band Custom PEQ (`0A 03` / `0A 06` 39-byte `00..04` / `0A 05`), and Firmware query (`00 05` / `01 05`).

**Audio-Only Models (Android Phone DSP Supported, No Hardware Control Protocol):**
- **Moondrop Block (`MD-TWS-030`):** Does not expose a Moondrop Link hardware control protocol over SPP (`00001101`) or BLE. Full 10-band Android Software EQ, AutoEq import, 60-second Ear Calibration, and Listener Profiles (with per-ear L/R balance trim) work over A2DP.

**Help Map More Models & Features:**
Want to unlock 39-byte Custom PEQ packing, full `9ECA0000` BLE UUIDs, Game Mode, Touch Remapping, or add support for your Moondrop model (Space Travel Gen 1, Golden Ages 2, Robin, Ultrasonic, Pudding, etc.)?

Follow the 5-minute no-coding capture guide in **[`CONTRIBUTING_DEVICES.md`](CONTRIBUTING_DEVICES.md)** and open an issue or PR with your capture!

---

## License & Acknowledgments

Licensed under either of **[MIT](LICENSE-MIT)** or **[Apache-2.0](LICENSE-APACHE)** at your option. See [`ACKNOWLEDGMENTS.md`](ACKNOWLEDGMENTS.md) for upstream reverse-engineering and standards credits.
