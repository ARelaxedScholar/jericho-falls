# Project Specification: Jericho Falls

## 1. Overview & Product Vision
**Jericho Falls** is a 100% free, open-source, ultra-lightweight (less than 5 MB base release APK) companion suite for Moondrop wireless earbuds and audio hardware. It replaces the bloated, account-walled official Moondrop app with a **sans-I/O Rust core (`jericho-core`)** bridged via **Mozilla UniFFI** to a thin **Kotlin + Jetpack Compose Android shell**—plus a native **Linux/Windows/macOS desktop CLI (`jericho-cli`)**, an optional **open-source zero-knowledge E2EE sync relay (`jericho-syncd`)**, and a clean Swift `XCFramework` target for BLE-capable iOS builds.

### Core Principles
- **100% Free & Strictly Non-Commercial ("Magnanimous Engineer Wizard" Model):** Zero paywalls, zero subscriptions, zero ads, zero telemetry, zero account walls, and zero donation/sponsorship links anywhere in the app or repository. Both the base controller and the Edge AI / Neural Voice companion are free forever.
- **Zero-Knowledge Privacy by Construction:** The app functions 100% offline forever. When a user opts into cross-device sync (Android, Linux, Windows, macOS) or personal listening-time analytics, all settings, presets, agent configs, and listening stats are **end-to-end encrypted on the client (`HKDF-SHA256` + `XChaCha20-Poly1305`)** before leaving the device. Neither the maintainer nor any sync relay operator can ever inspect, correlate, or monetize user data.
- **Community-Driven Hardware & Voice Ecosystem:** Rather than soliciting financial donations, the project README, in-app Settings, and Community Registry focus exclusively on open-source contributions—inviting users to submit **Protocol Lab** packet captures for unmapped Moondrop devices, author JSON `DeviceProfile` descriptors, and share custom **`.jfvoice`** audio packs and AutoEq presets.
- **Clean-Room Implementation (MIT / Apache-2.0):** All protocol codecs, DSP math, preference learners, sync cryptography, and device profiles must be written cleanly from scratch in Rust using documented wire-protocol facts (GATT UUIDs, RFCOMM channels, byte opcodes, and register maps). **Do NOT copy-paste GPL-3.0 source files** from third-party repos (`FxxkMoondrop`, `PairFree`, `Gadgetbridge`, `PuddingPods`). Credit upstream reverse-engineering documentation in `ACKNOWLEDGMENTS.md`.
- **Play Store & Privacy Safe Distribution:**
  - **App Title:** `Jericho Falls` *(Never prefix the title with "Moondrop" to comply with Google Play Impersonation Policy).*
  - **Short Description:** `Unofficial lightweight controller & Parametric EQ for Moondrop Space Travel and wireless earbuds.`
  - **Non-Commercial Store Compliance:** Zero billing SDKs, external payment links, or funding redirects anywhere in the Play Store binary or GitHub repository, keeping the project purely non-commercial across Google Play, F-Droid, and GitHub Releases.
- **Two-Tier Modular Packaging (Google Play Policy Compliant):**
  - **Tier 1 — Base APK (less than 5 MB):** Rust `jericho-core` native library + thin Kotlin/Compose shell, 3-Layer Non-Destructive PEQ Engine with 5-band hardware biquad curve-refitter (Interactive 60s Ear Calibration Quiz + Multi-Listener Profiles, 10-band Stereo PEQ / AutoEq, Deterministic ISO 226:2023 Dynamic Loudness Compensation), 3-tier Track-Aware PEQ Preference Learner, E2EE Multi-Device Sync Vault & Encrypted Listening Analytics, unrestricted touch remapper, OS shortcuts, Protocol Lab, `.jfvoice` pack player, Android system `TextToSpeech`, and Multi-Agent Voice Bridge (Message & Call modes).
  - **Tier 2 — Standalone Free Companion APK (`Jericho Falls AI`):** Exclusive carrier for all executable native AI runtimes (`libsherpa-onnx-jni.so`, `liblitert.so`) exposed over a bound AIDL `Service` (or Google Play Feature Delivery). Model **weights only** (`.onnx`, `.tflite`, `.litertlm` data files) are fetched on demand from GitHub Releases with SHA-256 verification. **Executable `.so` or `.dex` binaries are NEVER downloaded dynamically from GitHub.**
- **Hardware Safety First:** Read/write runtime settings (ANC, PEQ, touch bindings, gain, game mode, hardware toggles) only. **Firmware OTA flashing and factory resets are explicitly out of scope** to eliminate bricking risks.

---

## 2. Target Hardware, Platform Matrix & Wire Protocols

### 2.1 Anti-Hallucination Rule (`PROTOCOL_VECTORS.md` Gate)
Coding agents **must NOT invent or guess** GATT characteristic UUIDs, payload byte offsets, checksum formulas, or PEQ fixed-point packing layouts. All codec implementations in `crates/jericho-core` must strictly implement the verified wire tables recorded in **`PROTOCOL_VECTORS.md`** (completed in **Milestone 0** from clean-room documentation and/or real captures against physical Space Travel hardware).

### 2.2 Platform & Transport Support Matrix
Because `jericho-core` is sans-I/O Rust, platform capabilities depend solely on OS Bluetooth stack permissions:

| Platform | Classic BT RFCOMM / SPP (`Space Travel 1`, `Pudding`) | BLE GATT (`Space Travel 2`, `Golden Ages 2`) | Transport Backend | Media Metadata Source (Track Learner & Stats) |
| :--- | :--- | :--- | :--- | :--- |
| **Android (8.0+ / API 26+)** | Supported (Channel 16 / SPP) | Supported | Android `BluetoothSocket` + `BluetoothGatt` + `CompanionDeviceManager` | `MediaSessionManager` (`NotificationListenerService`) |
| **Windows (10 / 11)** | Supported (Unrestricted WinRT RFCOMM) | Supported (WinRT GATT) | `windows` crate (`Devices_Bluetooth_*`, `Networking_Sockets`) | WinRT `GlobalSystemMediaTransportControlsSessionManager` |
| **Linux (BlueZ)** | Supported (`bluer` RFCOMM) | Supported (`bluer` / `btleplug`) | `bluer` + `btleplug` | D-Bus `MPRIS2` (`org.mpris.MediaPlayer2`) |
| **macOS** | Supported (`IOBluetooth` / SPP) | Supported (`btleplug` / CoreBluetooth) | `btleplug` + optional RFCOMM bridge | Optional `MediaRemote` / now-playing hook |
| **iOS (Community Tier)** | **Unsupported by Apple OS** *(Blocked without MFi `ExternalAccessory`)* | **Supported** (`9ECA0000` & GAIA-BLE models only) | Swift `CoreBluetooth` + UniFFI `XCFramework` | System-restricted (no cross-app observer) |

**Explicit classic variant:** the BT8932F-based Space Travel 2 additionally exposes a Classic SPP/RFCOMM control path. It is a separate profile/codec (`SpaceTravel2RfcommCodec`) that the user or platform must select explicitly; a generic SPP record or advertised name is **not** sufficient for detection.

### 2.3 Service-Fingerprint Auto-Routing (Never Rely on Device Name Alone)
`jericho-core` routes connections dynamically by inspecting discovered BLE GATT service UUIDs and Classic Bluetooth SDP records passed in from the platform transport layer:
1. **Qualcomm GAIA over BLE GATT → `GaiaV3BleCodec`**
   - Used by Qualcomm-based BLE Moondrop models (works on Android, Windows, Linux, macOS, and iOS).
2. **Qualcomm GAIA over Classic BT RFCOMM / SPP → `GaiaV4RfcommCodec`**
   - Used by Classic BT Qualcomm models including **Space Travel (Gen 1, BT 5.3)** (Channel `16`, MTU `990` bytes, Vendor ID `0x001D`) and **Moondrop Pudding (`MD-TWS-056`)** (5-level ANC mapping, 3-way Left/Right/Case battery, gain, and LED controls). Supported on Android, Windows, and Linux.
   - **TX Frame (`Host → Earbuds`):** `[0xFF, 0x04, type, seq, 0x00, 0x00, 0x1D, featureId, commandId, ...payload]`
   - **RX Frame (`Earbuds → Host`):** `[0x00, 0x1D, featureId, commandIdWithTypeFlags, ...payload]`
3. **Moondrop Proprietary BLE GATT (`9ECA0000-...`) → `Moondrop9EcaCodec`**
   - Used by Bluetrum-based models including **Space Travel 2 (BT 6.0, `BT8932F`)** and **Golden Ages 2 (GA2)** for ANC mode switching, EQ, mic/gain, and serial metadata. Supported across all platforms including iOS BLE.
4. **Space Travel 2 Classic SPP/RFCOMM (explicitly selected) → `SpaceTravel2RfcommCodec`**
   - Applies only when the user/platform explicitly chooses the Classic control path for the BT8932F-based Space Travel 2 (firmware `1.6.0` in the supplied capture). The RFCOMM server channel is `1` (L2CAP PSM `0x0003`), not the Gen-1 channel `16`. Generic SPP discovery (`00001101-...`) or an advertised name must never select this profile.
   - **Vendor frame:** `[0xFF, 0x04, 0x00, len_lo, len_hi, 0x1D, featureId, commandId, ...payload]`; the length is a little-endian `u16` at offsets `3..4`, `0x1D` is at offset `5`, and there is no vendor checksum (the RFCOMM FCS is transport-level).
   - **Verified operations:** battery query/response (`1A 01` / `1B 01`), ANC writes `10 04` with `01`/`02`/`04`, gain read/write `1E 01`/`1E 02` (`1E 02` writes `00`/`01`/`02`; the `1F 01` read-back was captured only as `01` = `Medium`, so `00`/`02` read-back fails closed), and firmware query `00 05` / reply `01 05`. Battery `0x00` maps to `BudBattery::Unknown` and the case reading is absent. Stock EQ selection, custom PEQ packing, Game Mode, touch remapping, and the BLE UUIDs remain `[VERIFY]` (see `PROTOCOL_VECTORS.md` §2A).
5. **Contributor Expansion Hooks (`Post-v0.2`):**
   - Desktop/EDGE protocol adapters (per `moondrop-link-desktop` findings), lightweight cross-platform desktop tray GUI (`Tauri v2` or `iced`), and USB HID transport (`hidapi` on desktop / `UsbManager` on Android) for Moondrop USB-C DACs/DSPs (**Dawn Pro, FreeDSP, MoonRiver 2 Ti**).

### 2.4 Per-Model ANC Opcode Table (`AncProfileLib`)
Do **not** assume uniform ANC integer codes across Moondrop models. Each `DeviceProfile` in `jericho-core` declares an explicit bidirectional map (`AncMode <-> u8`):
- **Space Travel 2 & Golden Ages 2 (Hardware-Verified Mapping):**
  - `0x01` = `Off` (Normal)
  - `0x02` = `AncOn` (Noise Canceling)
  - `0x03` = `WindReduction` *(Note: inverted vs. nominal defaults)*
  - `0x04` = `Transparency` *(Note: inverted vs. nominal defaults)*
- **Space Travel 2 Classic SPP/RFCOMM path (`SpaceTravel2RfcommCodec`):** `0x01` = `Off`, `0x02` = `AncOn`, and `0x04` = `Transparency` are capture-verified; `0x03` (`WindReduction`) was not observed on this path, so the codec fails closed for it. The BLE mapping above remains the verified mapping for the BLE path.
- **Moondrop Pudding (`MD-TWS-056`):** 5-state ANC code map per `PuddingPods` protocol spec.
- **Unverified / Community Models:** Fall back to nominal defaults (`1=Off, 2=ANC, 3=Transparency, 4=Wind`), allow user override in Protocol Lab, and **always serialize and write the full ANC state vector** when updating a single slot so adjacent slots never silently swap.

### 2.5 Mandatory Firmware Quirk Mitigations (Enforced in `jericho-core` State Machine)
1. **ACK-Less EQ Writes (`0A 06`) & Custom Slot Pre-Switch:**
   - When `DeviceSession::apply_peq` is invoked, the Rust command queue must emit the command to activate the **Custom** EQ preset slot (`0A 03`) *before* emitting the 39-byte 5-band PEQ payload (`0A 06`); otherwise firmware silently discards curve writes.
   - Because `0A 06` returns no acknowledgment frame, `DeviceSession` immediately enqueues a read-back frame (`0A 05`) to verify the new curve persisted.
   - **Hardware Stereo & Band-Count Constraint:** Moondrop onboard PEQ registers apply a shared stereo curve with a fixed hardware band cap (e.g., 5 bands on Space Travel Gen 1). Whenever the 3-layer virtual EQ stack exceeds `DeviceProfile::peq_band_count()`, `jericho-core` automatically runs its deterministic **Biquad Curve-Refitter** to fit the exact composite target curve into the available hardware bands. Any per-channel L/R balance trim from a Listener Calibration Profile is applied exclusively via Android's software audio pipeline (`DynamicsProcessing` / stereo balance).
2. **Single-Bud `"In Case"` Sentinel Handling:**
   - When one earbud rests inside the charging case, firmware reports an unconnected sentinel byte rather than `0%`. `BatteryLevel` in Rust models `enum BudBattery { Percentage(u8), InCase, Unknown }` so the UI, CLI, and voice readouts render `"In Case"` instead of `0%`.
   - On the Space Travel 2 Classic SPP/RFCOMM path the four-byte battery reply reports an unavailable/docked bud as `0x00`, which maps to `BudBattery::Unknown` (the official app rendered the docked right bud as "Offline"). The reply carries **no case field** on this path, so `case` is `None` (absent) — never `0%` and never `InCase`.
3. **Dual Classic + BLE MAC Address Isolation:**
   - Moondrop earbuds advertise separate Classic BT and BLE MAC addresses. `DeviceSession` binds paired Classic and BLE addresses into one logical device so a disconnect broadcast on the secondary transport does not tear down the active control session.
4. **Stale LE Address Self-Healing:**
   - Bluetooth restarts or re-pairing can rotate the earbuds' BLE random/static address. If a BLE connection terminates cleanly (`status == 0`) *before* completing initial service/handshake verification, the connection orchestrator immediately advances to the next candidate address instead of infinitely retrying a stale cached LE address.
5. **Spatial Audio Head-Tracking Invariant:**
   - On models supporting spatial audio + head tracking, enabling spatial audio in `DeviceSession` automatically sets head-tracking angle to `30°` rather than leaving it stuck at `0°` (`Off`), unless explicitly overridden by the user.

---

## 3. Technical Stack, Rust Workspace & APK Size Budget

### 3.1 Tech Stack
- **Core Engine (Rust 2024 Edition):**
  - `jericho-core`: Pure, platform-agnostic (`no_std`-friendly logic with `alloc`/`std`), sans-I/O protocol codecs, device profiles, state machine, 3-layer composite PEQ compositor + 5-band biquad curve-refitter, ISO 226:2023 loudness & ANC compensation, stateful PEQ delta & Undo stack, 3-tier hierarchical track-preference learner, E2EE Sync Vault (`hkdf`, `sha2`, `chacha20poly1305`, `flate2`) with deterministic LWW + G-Counter CRDT merge, Encrypted Listening Analytics aggregator, AutoEq `.txt` parser/serializer, `.jfvoice` manifest parser, and Multi-Agent command/intent parser (`serde`, `serde_json`, `thiserror`).
  - `jericho-ffi`: Mozilla **`uniffi` (`0.33+`)** bindings (`cdylib` + `staticlib`) generating idiomatic Kotlin coroutines/data classes for Android and a clean Swift `XCFramework` target for BLE-only iOS/macOS frontends.
  - `jericho-cli`: Cross-platform desktop CLI & interactive TUI (`clap`, `tokio`) with native platform transport backends:
    - **Windows (`#[cfg(target_os = "windows")]`):** Official Microsoft **`windows` (`0.101+`)** crate using WinRT `Devices_Bluetooth`, `Devices_Bluetooth_Rfcomm` (`RfcommDeviceService` + `Networking_Sockets::StreamSocket` + `Storage_Streams::DataReader/DataWriter`), `Devices_Bluetooth_GenericAttributeProfile` (`BluetoothLEDevice` + `GattCharacteristic`), and `Media_Control::GlobalSystemMediaTransportControlsSessionManager`.
    - **Linux (`#[cfg(target_os = "linux")]`):** `bluer` (BlueZ RFCOMM + GATT), `btleplug`, and D-Bus `MPRIS2` media observer.
    - **macOS (`#[cfg(target_os = "macos")]`):** `btleplug` (CoreBluetooth BLE).
  - `jericho-syncd`: Optional, standalone, ultra-thin (~300-line) open-source Rust blind-blob sync relay (`axum` + SQLite or S3/R2 backing store) packaged with a Dockerfile and NixOS module. All deployment secrets are injected strictly via CI/environment variables—zero secrets in Git.
- **Android Shell (Kotlin 2.x + Jetpack Compose):**
  - Thin platform layer handling `BluetoothGatt` command serialization, Classic RFCOMM Channel 16 sockets, **`CompanionDeviceManager.startObservingDevicePresence`** (API 31+) zero-drain auto-connect, Material 3 UI (`DynamicColor`), Jetpack DataStore, real-time A2DP tone/sweep generator (`AudioTrack`) for the Interactive Calibration Quiz, `AudioManager` volume/attenuation observer (`getStreamVolumeDb` with step-ratio fallback), optional `DynamicsProcessing` software L/R balance trim, optional `NotificationListenerService` (`MediaSessionManager` track metadata observer), Quick Settings `TileService`, Jetpack Glance Home Screen Widget, `AudioFocusRequest` media ducking, and Android `TextToSpeech` / `SpeechRecognizer`.
- **Optional Edge AI Companion (`android/companion-ai` — Tier 2 APK):**
  - **Google LiteRT (`CompiledModel` API & `LiteRT-LM`):** Hardware-accelerated CPU/GPU/NPU inference for audio scene classification (INT8 YAMNet) and stateful multi-turn tool-calling SLM (`Qwen3-0.6B` `.litertlm`).
  - **Sherpa-ONNX (`k2-fsa/sherpa-onnx`):** Open-vocabulary Zipformer Keyword Spotting (KWS), streaming ASR, Silero VAD, and Kokoro-82M / Piper offline neural TTS.

### 3.2 Workspace & Directory Layout
```text
jericho-falls/
├── Cargo.toml                  # Rust workspace root + [profile.release] size optimizations
├── PROTOCOL_VECTORS.md         # Milestone 0 source-of-truth UUIDs, opcodes, checksums, & golden hex vectors
├── crates/
│   ├── jericho-core/           # Pure Rust: codecs, DeviceProfiles, DeviceSession, 3-Layer DSP + Refitter, TrackLearner, E2EE Vault, Stats, AgentRouter
│   ├── jericho-ffi/            # UniFFI bindings generating Kotlin (`com.jerichofalls.core`) & Swift XCFramework
│   ├── jericho-cli/            # Cross-platform desktop CLI with `windows-rs` WinRT RFCOMM/GATT + Linux BlueZ + E2EE Sync
│   └── jericho-syncd/          # Optional open-source zero-knowledge blind-blob HTTP relay (axum + SQLite/S3, env-only secrets)
├── android/
│   ├── app/                    # Thin Kotlin/Compose UI, BleGattTransport, RfcommTransport, CompanionPresence, CalibrationQuiz, SyncClient, StatsUI
│   ├── feature-edgeai/         # AIDL client bridge in base APK communicating with `com.jerichofalls.ai` (zero bundled native AI runtimes)
│   └── companion-ai/           # Standalone free APK (`com.jerichofalls.ai`) bundling Sherpa-ONNX/LiteRT `.so` runtimes + data-only weight downloader
├── ios/                        # Optional community SwiftUI BLE-only shell (CoreBluetooth + JerichoCore.xcframework)
└── registry/                   # Community-contributed JSON device profiles (80-model matrix), AutoEq presets, & .jfvoice voice packs
```

### 3.3 Release Size Budget & Build Flags (Enforcing `< 5 MB` Base APK)
- **Android Build:** Min SDK `26` (Android 8.0), Target SDK `35`. Enable `isMinifyEnabled = true` (R8 full mode) and `isShrinkResources = true`.
- **Rust Cross-Compilation (`cargo-ndk`):**
  - Target `arm64-v8a` (primary Play Store / GitHub release) and `armeabi-v7a` (split ABIs so users only download one `.so`).
  - Pass `-C link-arg=-Wl,-z,max-page-size=16384` to satisfy Android 15+ / Target SDK 35 **16 KB ELF page-size alignment** requirements.
  - Cargo release profile (`Cargo.toml`):
    ```toml
    [profile.release]
    opt-level = "z"
    lto = true
    codegen-units = 1
    panic = "abort"
    strip = "symbols"
    ```
- **Target APK Budget Breakdown:**
  - `libjericho_ffi.so` (`arm64-v8a`, stripped LTO, including E2EE crypto + biquad curve-fitter): `~0.9 MB – 1.3 MB`
  - R8-shrunk Kotlin/Compose bytecode + resources + Minimalist Chimes `.opus` pack: `~2.2 MB – 2.8 MB`
  - **Total Base Release APK:** `~3.3 MB – 4.1 MB` (strictly enforced by a `< 5 MB` CI check).

---

## 4. Core Rust Traits & UniFFI Contract (`jericho-core` & `jericho-ffi`)

`jericho-core` uses a **sans-I/O architecture**: Rust never opens OS Bluetooth sockets, audio streams, or HTTP connections directly inside `jericho-core`. Instead, platform shells feed raw byte frames, connection events, calibration answers, volume changes, track metadata, encrypted vault blobs, and voice transcripts into `jericho-core`, which returns deterministic hardware packets, merged vaults, or dispatch specs.

```rust
pub trait ProtocolCodec: Send + Sync {
    fn protocol_id(&self) -> &'static str;
    fn requires_classic_rfcomm(&self) -> bool;
    fn encode_query_battery(&self) -> Vec<u8>;
    fn encode_set_anc_mode(&self, mode: AncMode, opcode_map: &[(AncMode, u8)]) -> Result<Vec<u8>, ProtocolError>;
    fn encode_set_anc_button_cycle(&self, modes: &[AncMode], opcode_map: &[(AncMode, u8)]) -> Result<Vec<u8>, ProtocolError>;
    fn encode_set_gain(&self, level: GainLevel) -> Result<Vec<u8>, ProtocolError>;
    fn encode_set_game_mode(&self, enabled: bool) -> Result<Vec<u8>, ProtocolError>;
    fn encode_apply_peq(&self, profile: &PeqProfile) -> Result<Vec<Vec<u8>>, ProtocolError>;
    fn encode_read_peq(&self) -> Option<Vec<u8>>;
    fn encode_set_touch_binding(
        &self,
        version: TouchProtocolVersion, // V2, V3, V4
        side: EarbudSide,
        gesture: TouchGesture,
        action: TouchAction,
    ) -> Result<Vec<u8>, ProtocolError>;
    fn encode_set_hardware_feature(&self, toggle: HardwareFeatureToggle) -> Result<Vec<u8>, ProtocolError>;
    fn decode_frame(&self, raw: &[u8]) -> Result<Option<ProtocolEvent>, ProtocolError>;
}

pub trait DeviceProfile: Send + Sync {
    fn model_id(&self) -> &'static str;
    fn display_name(&self) -> &'static str;
    fn supported_transports(&self) -> &'static [TransportKind]; // e.g., [ClassicRfcomm] vs [BleGatt]
    fn anc_opcode_map(&self) -> &'static [(AncMode, u8)];
    fn anc_compensation_bands(&self) -> &'static [PeqBand]; // Deterministic acoustic load delta for ANC On vs Off
    fn supported_gain_levels(&self) -> &'static [GainLevel];
    fn peq_band_count(&self) -> u8;
    fn supports_eq_post_gain(&self) -> bool;
    fn supports_game_mode(&self) -> bool;
    fn touch_protocol_version(&self) -> TouchProtocolVersion;
    fn available_touch_actions(&self) -> &'static [TouchAction];
    fn optional_capabilities(&self) -> &'static [HardwareCapability];
    fn create_codec(&self) -> Box<dyn ProtocolCodec>;
}

/// Exported over UniFFI to Kotlin (`com.jerichofalls.core.DeviceSession`) & Swift (`JerichoCore`)
#[derive(uniffi::Object)]
pub struct DeviceSession { /* internal RwLock<SessionState> */ }

#[uniffi::export]
impl DeviceSession {
    #[uniffi::constructor]
    pub fn new_from_fingerprint(fingerprint: TransportFingerprint) -> Arc<Self>;
    pub fn on_bytes_received(&self, transport: TransportKind, frame: Vec<u8>) -> SessionTransition;
    pub fn dispatch_command(&self, cmd: UserCommand) -> Result<Vec<OutgoingPacket>, ProtocolError>;

    /// Layer 0: Multi-Listener Calibration Profile management (non-destructive & reversible)
    pub fn set_active_listener_calibration(&self, profile: Option<ListenerCalibrationProfile>) -> Result<CompositeEqResult, ProtocolError>;
    pub fn revert_listener_calibration(&self) -> Result<CompositeEqResult, ProtocolError>;

    /// Layer 1: Stateful iterative stereo PEQ deltas + Undo stack
    pub fn apply_peq_delta(&self, delta: PeqDelta) -> Result<CompositeEqResult, ProtocolError>;
    pub fn undo_peq_step(&self) -> Result<Option<CompositeEqResult>, ProtocolError>;

    /// Layer 2: Deterministic ISO 226:2023 loudness & ANC acoustic compensation
    pub fn on_playback_level_changed(&self, volume_ratio: f32, attenuation_db: Option<f32>) -> Result<Option<CompositeEqResult>, ProtocolError>;
    pub fn set_iso226_loudness_enabled(&self, enabled: bool, reference_spl_db: f32) -> Result<CompositeEqResult, ProtocolError>;

    pub fn current_state(&self) -> DeviceStateSnapshot;
    pub fn export_sanitized_trace(&self) -> String;
}

/// Compresses N virtual biquad filters (Layers 0 + 1 + 2) onto M hardware bands (e.g., 5 bands on Space Travel)
/// by matching composite log-frequency magnitude response (128 points, 20 Hz - 20 kHz).
#[uniffi::export]
pub fn fit_composite_to_hardware_bands(
    virtual_layers: Vec<PeqProfile>,
    max_hardware_bands: u8,
) -> PeqProfile;

/// Synthesizes a reusable ListenerCalibrationProfile from Interactive Listening Quiz answers
#[uniffi::export]
pub fn synthesize_listener_calibration(
    profile_id: String,
    listener_name: String,
    quiz_responses: CalibrationQuizResult,
) -> ListenerCalibrationProfile;

/// Computes ISO 226:2023 equal-loudness delta filters relative to a reference listening SPL
#[uniffi::export]
pub fn compute_iso226_compensation_bands(
    estimated_spl_db: f32,
    reference_spl_db: f32,
) -> Vec<PeqBand>;

/// 3-Tier Hierarchical Track-Aware PEQ Preference Learner (`Track` -> `Artist` -> `Genre`)
#[derive(uniffi::Object)]
pub struct TrackPreferenceLearner { /* internal RwLock<PreferenceStore> */ }

#[uniffi::export]
impl TrackPreferenceLearner {
    #[uniffi::constructor]
    pub fn load_or_create(storage_json: Option<String>) -> Arc<Self>;
    pub fn on_track_changed(&self, track: TrackMetadata) -> Option<AutoSwitchRecommendation>;
    pub fn record_profile_reinforced(&self, track: TrackMetadata, profile_id: String, weight: f32);
    pub fn penalize_auto_switch(&self, track: TrackMetadata, profile_id: String);
    pub fn export_storage_json(&self) -> String;
}

/// Zero-Knowledge E2EE Sync Vault (HKDF-SHA256 + XChaCha20-Poly1305) & Deterministic Merger
#[uniffi::export]
pub fn generate_sync_key_phrase() -> SyncKeyBundle; // 256-bit key + 24-word mnemonic + QR payload

#[uniffi::export]
pub fn derive_relay_credentials(master_key_bytes: Vec<u8>) -> Result<RelayCredentials, CryptoError>; // vault_id + auth_token (never enc_key)

#[uniffi::export]
pub fn encrypt_vault_snapshot(master_key_bytes: Vec<u8>, snapshot: SyncVaultSnapshot) -> Result<Vec<u8>, CryptoError>;

#[uniffi::export]
pub fn decrypt_and_merge_vault(
    master_key_bytes: Vec<u8>,
    local_snapshot: SyncVaultSnapshot,
    remote_ciphertext: Vec<u8>,
) -> Result<SyncVaultSnapshot, CryptoError>;

/// Encrypted Listening Time & Gear Analytics Aggregator (Per-Device Daily CRDT Buckets)
#[derive(uniffi::Object)]
pub struct ListeningStatsTracker { /* internal RwLock<StatsStore> */ }

#[uniffi::export]
impl ListeningStatsTracker {
    #[uniffi::constructor]
    pub fn load_or_create(device_uuid: String, storage_json: Option<String>) -> Arc<Self>;
    pub fn record_listening_tick(&self, elapsed_secs: u32, model_id: String, anc_mode: AncMode, profile_id: Option<String>, track: Option<TrackMetadata>);
    pub fn query_summary(&self, range: StatsTimeRange) -> ListeningSummaryReport;
    pub fn export_storage_json(&self) -> String;
}

/// Parses spoken utterances into hardware commands, iterative EQ prompts, agent calls, or agent messages
#[uniffi::export]
pub fn route_voice_utterance(
    transcript: String,
    agents: Vec<AgentEndpointConfig>,
    preset_names: Vec<String>,
) -> VoiceIntentDecision;

/// Pure Rust biquad magnitude curve & AutoEq parser exported over UniFFI
#[uniffi::export]
pub fn compute_peq_response_db(profile: PeqProfile, frequencies_hz: Vec<f64>) -> Vec<f64>;

#[uniffi::export]
pub fn parse_autoeq_txt(raw_text: String) -> Result<PeqProfile, PeqParseError>;

#[uniffi::export]
pub fn serialize_autoeq_txt(profile: PeqProfile) -> String;
```

---

## 5. Detailed Feature Requirements

### 5.1 Dashboard & Extended Hardware Controls (`android/app` + `jericho-core`) — *v0.1*
- **Zero-Drain OS-Driven Auto-Connect (`CompanionDeviceManager`):** On Android 12+ (API 31+), register paired Moondrop earbuds via `CompanionDeviceManager.startObservingDevicePresence` so Android wakes *Jericho Falls* only when the earbuds actually connect, applies the active Listener + ISO 226 curve, and returns to sleep—eliminating background battery drain and OEM task-killer conflicts. Fall back to Bluetooth ACL connect broadcasts on API 26–30.
- **Non-Blocking Ear Calibration Invite Card (First-Open & Dashboard):**
  - Whenever no `ListenerCalibrationProfile` is configured yet (and the user hasn't permanently dismissed the banner), display a prominent, non-blocking **"Calibrate Sound to Your Ears (60s)"** card at the top of the Dashboard alongside a compact **Active Listener** switcher pill (`Default` / `Off` / `+ New Listener`).
  - Users can skip it completely, run it immediately before touching presets, or run it *after* building custom presets without losing any existing settings.
- **Battery Telemetry:** Display independent Left earbud, Right earbud, and Case (when supported) battery percentages, charging indicators, and `"In Case"` status for docked buds.
- **ANC Mode Switcher & Button-Cycle Editor:**
  - Segmented pill bar dynamically rendered from `DeviceProfile::anc_opcode_map` (`ANC On`, `Transparency`, `Normal`, `Wind Reduction`). Optimistic UI state in `DeviceSession` with automatic rollback if device ACK times out.
  - Where `AncButtonCycleCustomization` is supported, allow users to pick which modes cycle when long-pressing the earbud stem (e.g., toggle strictly between `ANC On` and `Transparency`, skipping `Off`).
- **Capability-Driven Hardware Toggles:** Dynamically render rows only for capabilities present in `DeviceProfile::optional_capabilities` (Gain Level `Low/Med/High`, `55 ms` Game Mode, LED Indicator, Multipoint Dual-Device, Spatial Audio + 30° Head Tracking, Wear Detection, Channel Swap, Auto-Sleep Timer, Find Earbuds Ring, and Onboard White Noise).

### 5.2 3-Layer Non-Destructive Parametric EQ Engine, Biquad Refitter, Calibration Quiz & ISO 226 Loudness

`jericho-core` composes three orthogonal, non-destructive EQ layers before quantizing to the earbuds' shared stereo PEQ bands (`[-12.0 dB, +12.0 dB]` clamped):

1. **Layer 0 — Interactive Psychoacoustic Calibration Quiz & Multi-Listener Profiles (*v0.1*, Base APK):**
   - **A2DP Listening Pipeline:** Runs a ~60-second interactive listening quiz using a pure-Kotlin `AudioTrack` sine/warble-tone generator over the **standard stereo A2DP music pipeline** (never HFP/SCO, avoiding firmware AEC distortion).
   - **Quiz Stages:**
     1. *Sub-Bass Fit & L/R Centering Sweep (`60 Hz – 120 Hz`):* Listener centers the mono bass image using a Left/Right slider to detect ear-tip seal asymmetry (stored as a software `DynamicsProcessing` L/R channel offset, separate from the stereo hardware PEQ).
     2. *Equal-Loudness Contour & Threshold Matching (`60 Hz`, `250 Hz`, `1 kHz` reference, `4 kHz`, `8 kHz`, `12 kHz`):* Listener taps *"Barely Audible / Matched"* as step tones sweep gently, compensating for individual ear-canal resonance and high-frequency sensitivity.
   - **Multi-Listener & Instant Reversibility:** Saves the output as a named **`ListenerCalibrationProfile`** (`"Default"`, `"Guest"`, etc.). Layer 0 sits cleanly *underneath* Layer 1; toggling Layer 0 **Off** or tapping **Revert Calibration** immediately restores the exact pre-calibration curve.
2. **Layer 1 — Multi-Band Stereo Taste / Song PEQ Editor (*v0.1*):**
   - Support 5 to 10+ virtual parametric bands, each configurable for Filter Type (`Peaking`, `Low Shelf`, `High Shelf`), Center Frequency (`20 Hz` – `20,000 Hz`), Gain (`-12.0 dB` to `+12.0 dB`, `0.1 dB` step), Q-Factor (`0.1` to `10.0`), and Global Preamp / Post-Gain (`dB`).
   - **Interactive Frequency Response Graph:** Custom Compose `Canvas` plotting the Layer 1 taste curve, the composed 3-layer target curve, and the fitted hardware response curve computed in Rust via `compute_peq_response_db` on a logarithmic frequency axis (`20 Hz` – `20 kHz`) with draggable control nodes.
   - **Local Preset Management & Multi-Step Undo Stack:** Save, rename, duplicate, and delete unlimited presets locally as JSON. Maintain a bounded in-memory **Undo Stack** in `DeviceSession`, plus **Bypass / Flat** toggle.
   - **AutoEq / Squiglink `.txt` Import & Export:** Handled in Rust via `parse_autoeq_txt` / `serialize_autoeq_txt` plus compact QR code sharing.
   - **Built-in Hardware Presets:** Allow switching between the earbuds' onboard DSP tuning presets where exposed by the protocol.
3. **Layer 2 — Deterministic ISO 226:2023 Dynamic Loudness & ANC Compensation (*v0.1*, Base APK):**
   - **Volume-Adaptive Equal-Loudness Compensation:** Observes Android `AudioManager` media stream volume changes (`getStreamVolumeDb` with normalized volume-index fallback on OEMs that return `0 dB`) combined with the earbuds' active `GainLevel` (`Low` / `Medium` / `High`) to estimate playback SPL.
   - Uses **ISO 226:2023** equal-loudness contour equations in `jericho-core` to deterministically compute smooth low-shelf (`~60–100 Hz`) and high-shelf (`~8–12 kHz`) perceptual loudness offsets relative to a user-configurable reference SPL (default `78 dB`). Debounced (`250 ms`) so dragging the volume slider never floods Bluetooth queues.
   - **Deterministic ANC Acoustic-Load Compensation:** Optional toggle applying `DeviceProfile::anc_compensation_bands()` whenever `AncOn` is active so sub-bass pressure shifts between `ANC On` and `Normal` stay tonally identical.
4. **Hardware Biquad Curve-Refitter (*v0.1*, `jericho-core`):**
   - Because stacking Layer 0 + a 10-band AutoEq Layer 1 + Layer 2 ISO 226 shelves yields 15+ virtual filters while Space Travel hardware accepts **5 stereo PEQ bands**, `fit_composite_to_hardware_bands` evaluates the summed target magnitude across 128 log-spaced frequency points (`20 Hz – 20 kHz`) and runs a fast deterministic least-squares/coordinate-descent biquad optimizer in Rust (`< 5 ms` on mobile CPU) to produce the optimal 5-band hardware approximation.
5. **Automatic Track-Aware PEQ Profile Learning (*v0.2*, Zero-Battery `MediaSessionManager` + `TrackPreferenceLearner`):**
   - **Passive Track Metadata Observer:** Observes active media session metadata (`TITLE`, `ARTIST`, `ALBUM`, `GENRE`) across Android (`MediaSessionManager`), Linux (`MPRIS2`), and Windows (`GlobalSystemMediaTransportControlsSessionManager`) with zero audio capture.
   - **3-Tier Hierarchical Lookup (`jericho-core`):** Queries local affinity scores in strict specificity order: **Tier 1 Exact Track** → **Tier 2 Artist** → **Tier 3 Genre**.
   - **Implicit Reinforcement & One-Tap Undo Decay:** Selecting a preset or saving an iterative Vibe-PEQ curve while a track plays reinforces `(track_key → profile_id)` (weight `1.0`) and `(artist_key → profile_id)` (weight `0.5`). Auto-switches display `"Switched to [Profile] · Undo"`; tapping **Undo** calls `penalize_auto_switch`.

### 5.3 Unrestricted Touch Control Remapper — *v0.1*
- Supports **Touch V2, V3, and V4** protocol encodings across Left and Right earbuds independently (`Single Tap`, `Double Tap`, `Triple Tap`, `Quadruple Tap`, `Long Press`).
- Allow asymmetric configurations blocked by the official Moondrop app (e.g., Left Single Tap = `Play/Pause`, Right Single Tap = `Disabled`; Left Long Press = `Volume Down`, Right Long Press = `Volume Up`).
- Available actions: `None`, `Play/Pause`, `Next Track`, `Previous Track`, `Volume Up`, `Volume Down`, `Cycle ANC Modes`, `Voice Assistant`, `Toggle Game Mode`, and **`Activate Jericho Voice Command`**.

### 5.4 Event Voice Engine & `.jfvoice` Pack System — *v0.2*
Because earbud prompt audio lives in read-only SoC flash, *Jericho Falls* listens to `SessionTransition::voice_events` emitted by `jericho-core` and plays customizable audio prompts over A2DP using `AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK` (smoothly lowering music volume during prompts).

- **Supported Trigger Events (`VoiceEvent`):**
  - `on_connect`, `on_disconnect`, `on_anc_on`, `on_transparency`, `on_anc_off`, `on_wind_mode`, `on_game_mode_on`, `on_game_mode_off`, `on_peq_switch` (`{preset_name}`), `on_battery_report` / `on_battery_low` (`{left_pct}`, `{right_pct}`, `{case_pct}`), `on_wake_ack`, `on_agent_call_started`, `on_agent_message_sent`, `on_command_error`.
- **Three Built-In Audio Backends:**
  1. **Minimalist Chimes (Default / Non-Verbal):** Crisp, zero-voice sonar/bell `.opus` cues.
  2. **`.jfvoice` Custom Audio Packs:** User-importable `.zip` archives containing `.opus`/`.wav` clips and a `manifest.json` validated in Rust.
  3. **Dynamic TTS Synthesis:** Uses Android's built-in `TextToSpeech` in the base APK (zero extra size) or the optional **Kokoro-82M / Piper ONNX** neural voice pack inside `Jericho Falls AI`.
- **Hardware Prompt Mute Hook:** When `HardwarePromptMute` is supported by `DeviceProfile`, automatically offer to silence overlapping stock earbud prompts.

### 5.5 Custom `"Hey [Name]"` Wake Word, A2DP Preservation & Multi-Agent Voice Bridge — *v0.2*
- **CRITICAL — Audio Routing & A2DP Preservation Invariant:**
  - All passive/always-on listeners (Hands-Free Custom Wake Word, Acoustic Scene ANC, Smart Speak-to-Chat) **MUST explicitly route `AudioRecord` to the phone's built-in microphone** via `AudioRecord.setPreferredDevice(builtInMicDeviceInfo)` (`AudioDeviceInfo.TYPE_BUILTIN_MIC`) and **NEVER** open Bluetooth SCO / HFP. Opening the earbuds' microphone forces Android to drop stereo A2DP down to 16 kHz mono phone-call quality.
  - Only **active Voice Call Mode** (`"Call {agent}"`) is permitted to hand off to Bluetooth HFP/SCO or VoIP call audio.
  - On Android 14+ (API 34+), any active background mic listener must run inside a compliant `FOREGROUND_SERVICE_MICROPHONE` service with a visible persistent status notification.
- **Trigger Modes:** Tap-to-Wake (Base APK, zero background drain) or Hands-Free Custom Wake Word (`sherpa-onnx` Zipformer KWS in Companion APK). Microphone listener binds strictly to `ConnectionState::Connected`.
- **Built-In Hardware Voice Commands (Parsed in `jericho-core`):** `"anc on"`, `"transparency"`, `"anc off"`, `"game mode [on|off]"`, `"battery"`, `"preset {name}"`, `"listener {name}"` / `"calibration off"`, `"undo eq"`, `"save preset as {name}"`.
- **Multi-Agent Bridge — Call Mode & Message Mode (Available in Base APK):**
  - Register **multiple agents** (e.g., `Hermes`, `Codex`, home assistant, Tasker bots) with phonetic aliases and independent **Call** and **Message** endpoints (HTTP/HTTPS `POST` webhook over LAN/Tailscale or Android `Intent` / deep link):
  - **1. Voice Call Mode (`"Call {agent}"` / `"Ring {agent}"`):** Applies `callEarbudPreAction` (`Transparency` + `Game Mode`), fires `callDispatch`, plays `on_agent_call_started`.
  - **2. Send Message Mode (`"Tell {agent} {message}"` / `"Message {agent} {message}"` / `"Ask {agent} {message}"`):** Uses end-of-utterance VAD capture on the phone mic (preserving stereo A2DP), dispatches `{{message}}` via `messageDispatch`, plays `on_agent_message_sent`, and optionally speaks a returned JSON `{"reply": "..."}` via the Event Voice Engine.

### 5.6 Zero-Knowledge E2EE Multi-Device Sync & Encrypted Listening Analytics — *v0.2*
Enables seamless persistence across Android, Linux, Windows, and macOS clients while making it cryptographically impossible for the maintainer or any server host to read user data.

#### 5.6.1 Cryptographic Vault Architecture (`jericho-core`)
- **Zero-Account Identity:** Turning on sync generates a high-entropy **256-bit Master Sync Key** locally (displayed as a 24-word recovery phrase and scannable QR code for instant desktop/phone pairing). Zero email addresses, usernames, or password databases exist.
- **Domain-Separated Key Derivation (`HKDF-SHA256`):**
  - `vault_id = hex(HKDF(master_key, info="jericho-falls/v1/vault-id"))` *(public opaque UUID sent to relay)*
  - `auth_token = hex(HKDF(master_key, info="jericho-falls/v1/auth-token"))` *(Bearer token proving write permission for `vault_id`)*
  - `enc_key = HKDF(master_key, info="jericho-falls/v1/vault-enc")` *(**NEVER leaves the client**)*
- **Authenticated Encryption (`XChaCha20-Poly1305`):**
  - Serializes `SyncVaultSnapshot` (PEQ presets, Listener Calibration profiles, Track Preference Learner weights, Agent configs — with optional opt-out for webhook bearer tokens — and Encrypted Listening Stats), compresses with `deflate`/`zlib`, pads to 4 KB boundaries (hiding exact payload size), and encrypts with `enc_key` + a fresh random 192-bit nonce per upload, binding `vault_id || schema_version` as Additional Authenticated Data (AAD).
- **Deterministic Conflict-Free Merge (`decrypt_and_merge_vault`):**
  - *Settings, Presets, Listener Profiles & Agents:* Per-UUID Last-Write-Wins (LWW) records with logical timestamps and deletion tombstones, so editing Preset A on Linux and Preset B on Android merges cleanly without data loss.
  - *Track Learner & Listening Analytics:* Keyed by `(date_yyyy_mm_dd, device_uuid)` per-device monotonic counters (G-Counter CRDT) so multi-device totals merge by exact set union + summation without double-counting.
- **Zero-Recovery UX Warning:** Setup UI clearly warns users that because encryption is strictly zero-knowledge, losing the 24-word Sync Key with no paired device renders the remote vault permanently unrecoverable.

#### 5.6.2 Dual-Backend Sync Transport
1. **Zero-Server "Bring Your Own Folder / S3" (Default, $0 Hosting Forever):**
   - Reads/writes a single encrypted file (`jericho-vault.enc`) into any user-selected folder (synced automatically via **Syncthing, Nextcloud, Google Drive, OneDrive, or iCloud**) or any S3-compatible bucket (e.g., Cloudflare R2 free tier).
2. **Optional Open-Source Blind-Blob Relay (`crates/jericho-syncd`):**
   - Minimal open-source Rust HTTP relay (`axum` + SQLite / S3 backend) exposing only `GET /v1/vault/{vault_id}` and `PUT /v1/vault/{vault_id}` authenticated via `Authorization: Bearer <auth_token>` and optimistic concurrency control (`ETag` / `If-Match` monotonic revision counter).
   - **Built-In Anti-Abuse Guardrails:** Enforces a strict **2 MB max blob size**, per-IP and per-vault write rate limits, and automatic garbage collection of vaults untouched for **greater than 12 months**.
   - **Open-Source Secret Hygiene:** `jericho-syncd` is 100% open source (MIT / Apache-2.0) with a Dockerfile and NixOS module for self-hosting; any community-hosted instance injects TLS/DB/rate-limit secrets exclusively via CI/environment variables.

#### 5.6.3 Encrypted Personal Listening Time & Gear Analytics (`ListeningStatsTracker`)
- **Opt-In & Local-First:** Piggybacks on the existing OS media observers (`MediaSessionManager` on Android, `MPRIS2` on Linux, `GlobalSystemMediaTransportControlsSessionManager` on Windows) whenever earbuds are connected. Zero external telemetry—all stats live inside the local store and sync strictly inside the E2EE vault.
- **Compact Daily Bucket Schema (`< 50 KB / year` compressed):**
  - Tracks per-day, per-device rollups: total listening minutes, breakdown by **earbud model**, **ANC vs. Transparency vs. Normal vs. Wind** duration split, **most-used PEQ & Listener Calibration profiles**, and **top artists / tracks / genres** (locally hashed or stored plaintext strictly inside the encrypted vault).
  - Surfaces a clean, private **"Listening Insights"** card in the app and `jericho stats` in the desktop CLI (weekly/monthly/all-time charts).

### 5.7 Optional Free On-Edge AI Companion (`android/feature-edgeai` & `android/companion-ai`) — *v0.2*
To preserve the sub-5 MB base APK **and** comply strictly with Google Play's Device & Network Abuse policy (which prohibits downloading executable `.so` / `.dex` code outside Play):
- **Executable Runtime Delivery:** All native inference libraries (`Sherpa-ONNX` and `LiteRT` `.so` files) are packaged exclusively inside the standalone, 100% free **`Jericho Falls AI`** companion APK (`com.jerichofalls.ai`, distributed via Google Play / F-Droid / GitHub Releases) exposing a bound AIDL interface (`IEdgeAiService`).
- **Data-Only Model Weight Downloader:** Inside `Jericho Falls AI`, users download individual model weight bundles (`.litertlm`, `.tflite`, `.onnx` — **strictly non-executable data files**) from GitHub Releases into `context.filesDir/ai_models/`, verified via SHA-256 digests before loading.
- **Capabilities (All Passive Audio Locked to Phone Built-In Mic):**
  1. **Acoustic Scene & Safety Awareness (`~5–15 MB` INT8 YAMNet via LiteRT `CompiledModel`):** Emergency siren/horn cut-through to Transparency (5s) and adaptive transit/wind/quiet switching.
  2. **Smart "Speak-to-Chat" (`~2 MB` Silero VAD + Speech-vs-Singing Classifier):** Drops to Transparency and ducks media on conversational speech only.
  3. **Stateful Iterative "Vibe-to-PEQ" (`Qwen3-0.6B` INT4 via LiteRT-LM):** Accepts current Layer 1 `PeqProfile` JSON + multi-turn conversational feedback and emits relative `PeqDelta` adjustments routed through `DeviceSession::apply_peq_delta` + Undo stack without overwriting Layer 0 Listener Calibration or Layer 2 ISO 226 curves.

### 5.8 Android OS Integrations (`android/app`) — *v0.1 / v0.2*
- **Quick Settings Tile (`AncQuickSettingsTileService`) (*v0.1*):** Cycles through user-selected ANC modes directly from the notification shade with active mode and battery subtitle.
- **Home Screen Widget (Jetpack Glance) (*v0.1*):** 2x1 / 4x1 widget showing Left/Right battery percentages and one-tap ANC / Transparency / Off buttons.
- **Optional Live Status Notification (*v0.2*):** Disabled by default; Material You dynamic-color notification with L/R battery levels and inline ANC toggles.

### 5.9 Contributor Reverse-Engineering Suite: "Protocol Lab" — *v0.1*
- Accessible via Settings → *Developer / Protocol Lab* (or 7 taps on version number).
- Live Hex Sniffer (ring buffer in `jericho-core`), BLE GATT / Classic SDP explorer, Raw Frame Injector, and one-tap sanitized JSON device report export (`DeviceSession::export_sanitized_trace()`).

### 5.10 Cross-Platform Desktop CLI & Windows WinRT Transport (`crates/jericho-cli`) — *v0.1 / v0.2*
- **Platform Transport Backends:** Windows (`windows` crate `v0.101+` WinRT RFCOMM + BLE GATT), Linux (`bluer` BlueZ RFCOMM + GATT), macOS (`btleplug` BLE).
- **Subcommands:**
  - `jericho status` — connected model, transport, and Left/Right/Case battery (`In Case` aware).
  - `jericho anc <on|transparency|off|wind>` — switches ANC mode from terminal or OS hotkey daemon.
  - `jericho eq apply <preset.txt>` — imports an AutoEq `.txt` file, runs the 5-band curve-refitter if needed, and writes to earbuds.
  - `jericho sniff` — streams live hex TX/RX frames.
  - `jericho sync <init|pair|push|pull>` (*v0.2*) — pairs with Android/desktop via Sync Key and syncs encrypted vault.
  - `jericho stats [--range week|month|all]` (*v0.2*) — displays decrypted cross-device listening-time and ANC breakdown.

### 5.11 iOS Architectural Boundary (`ios/`)
- `jericho-ffi` maintains a clean `aarch64-apple-ios` / `aarch64-apple-ios-sim` `XCFramework` build target.
- Strict BLE-only scope (`TransportKind::BleGatt` for Space Travel 2, Golden Ages 2, and BLE GAIA models) due to iOS `CoreBluetooth` prohibiting third-party Classic RFCOMM without MFi `ExternalAccessory`.

### 5.12 Community Registry & Open-Source Hardware Contribution Hub (`registry`)
- Optional, user-triggered sync against the static `registry/` directory in the GitHub repository (`jericho-falls`) containing community-contributed `DeviceProfile` JSON descriptors, AutoEq presets, and `.jfvoice` manifests.
- Surfaces *"Contribute Your Device / Voice Pack"* callouts in Settings and `PROTOCOL_LAB` in place of donations or sponsorships.

---

## 6. Permissions, Security & Store Compliance
- **Runtime & Foreground Service Permissions (Android 12–15 / API 31–35):**
  - Core: `BLUETOOTH_CONNECT` and `BLUETOOTH_SCAN` (with `neverForLocation` flag so `ACCESS_FINE_LOCATION` is NOT required on Android 12+), plus `REQUEST_OBSERVE_COMPANION_DEVICE_PRESENCE` for zero-drain auto-connect.
  - Optional Audio Listeners: `RECORD_AUDIO`, plus `FOREGROUND_SERVICE` and `FOREGROUND_SERVICE_MICROPHONE` with visible status notification when passive mic listening is active (Android 14+ compliance).
  - Optional Track-Aware Auto-EQ & Listening Stats: `BIND_NOTIFICATION_LISTENER_SERVICE` scoped strictly to `MediaSessionManager` playback metadata (`TITLE`, `ARTIST`, `ALBUM`, `GENRE`); notifications themselves are never read, logged, or transmitted.
  - Network: `INTERNET` used exclusively for user-triggered GitHub Registry / data-only AI model weight downloads, user-configured agent webhooks, and opt-in E2EE sync relay transport.
- **Cryptographic & Secret Security:**
  - Master Sync Key and agent webhook bearer tokens are stored in Android Keystore (`EncryptedSharedPreferences`) / OS secret service (Linux Secret Service, Windows DPAPI) and redacted from Protocol Lab exports.
  - `jericho-syncd` stores zero plaintext user data and receives all server operational secrets exclusively via environment variables / CI secrets.
- **Google Play Store Compliance:**
  - App name must remain `Jericho Falls` (no brand prefix in title).
  - Strictly non-commercial: zero payment SDKs, donation prompts, or external funding/sponsorship links anywhere in the Play Store binary or GitHub repository.
  - **Device & Network Abuse Compliance:** Never download executable `.so` or `.dex` files from GitHub or third-party servers. Executable native AI runtimes ship exclusively inside the signed `Jericho Falls AI` companion APK (or Play Feature Delivery); GitHub downloads are restricted strictly to SHA-256 verified model weight data files.

---

## 7. Phased Implementation Roadmap (Hard Release Gates for Agents)

Do **not** begin Release Gate 2 (`v0.2`) until Release Gate 1 (`v0.1`) compiles cleanly, passes all golden hex-vector tests, and is hardware-verified on physical Space Travel earbuds.

### Release Gate 1: `v0.1` — Daily Driver Core (Ship & Daily-Drive First)

1. **Milestone 0 — Verified Wire Protocol Sheet (`PROTOCOL_VECTORS.md` — Hard Blocker):**
   - Document exact GATT service/characteristic UUIDs, RFCOMM channel/MTU parameters, checksum rules, 39-byte PEQ fixed-point packing layout, and verified TX/RX golden hex vectors for Space Travel (Gen 1) and Space Travel 2.
2. **Milestone 1 — Pure Rust Core & Golden Vector Test Suite (`crates/jericho-core`):**
   - Implement `ProtocolCodec` (`GaiaV3BleCodec`, `GaiaV4RfcommCodec`, `Moondrop9EcaCodec`), `DeviceProfile` (`SpaceTravel1`, `SpaceTravel2`, `GoldenAges2`, `Pudding`), sans-I/O `DeviceSession`, 3-Layer non-destructive EQ compositor + **5-band hardware biquad curve-refitter**, ISO 226:2023 equal-loudness & ANC compensation, `synthesize_listener_calibration`, biquad frequency response calculator, and AutoEq `.txt` parser/serializer.
   - Enforce firmware quirk invariants (`0A 03` + `0A 06` + `0A 05` EQ pipeline, per-model `AncProfileLib` opcode maps, `BudBattery::InCase` sentinel, `30°` spatial head-tracking default) via `cargo test` against `PROTOCOL_VECTORS.md`.
3. **Milestone 2 — UniFFI Bindings & Cross-Platform Desktop CLI (`crates/jericho-ffi` & `crates/jericho-cli`):**
   - Generate Kotlin UniFFI bindings (`cargo-ndk`, `opt-level = "z"`, LTO, stripped, 16 KB ELF page-size alignment) and verify Swift `XCFramework` compilation.
   - Implement `jericho-cli` (`status`, `anc`, `eq apply`, `sniff`) with Linux BlueZ (`bluer`) and Windows WinRT (`windows` crate `RfcommDeviceService` + `BluetoothLEDevice`) transport backends. Verify on physical Space Travel hardware.
4. **Milestone 3 — Android Bluetooth Transport & Zero-Drain Presence Layer (`android/app`):**
   - Implement `RfcommTransport` (Channel 16 / SPP fallback), `BleGattTransport` (serialized GATT command queue, MTU negotiation, notification listener), and `CompanionDeviceManager.startObservingDevicePresence` wired into `DeviceSession` with dual Classic/BLE MAC isolation and stale-LE-address candidate rotation on `status == 0` disconnects.
5. **Milestone 4 — Thin Jetpack Compose Daily-Driver UI, Calibration Quiz & Shortcuts (`android/app`):**
   - Build Dashboard (non-blocking first-open Ear Calibration invite banner + Active Listener switcher, Battery with `"In Case"` state, ANC switcher + button-cycle editor, capability-driven hardware toggles), 60-second Interactive A2DP Psychoacoustic Calibration Quiz (`AudioTrack` tone/sweep generator + `DynamicsProcessing` L/R balance trim), PEQ Editor + Log-Frequency Curve Canvas + Undo stack + AutoEq Import + ISO 226 Dynamic Loudness toggle, Left/Right Touch Remapper (`V2/V3/V4`), `AncQuickSettingsTileService`, Glance Home Screen Widget, and Protocol Lab hex sniffer + sanitized trace exporter.
   - **Gate 1 Exit Criteria:** `< 5 MB` release APK verified via R8, zero crashes on reconnect/single-bud transitions, daily-driven on physical Space Travel earbuds.

### Release Gate 2: `v0.2` — "Magic" Release (Voice, Multi-Agent, E2EE Sync, Analytics & Edge AI)

6. **Milestone 5 — Event Voice Engine, Multi-Agent Voice Bridge & Track-Aware PEQ Learner:**
   - Implement `.jfvoice` ZIP pack loader, Minimalist Chimes `.opus` pack, Android `TextToSpeech` template renderer, Tap-to-Wake + phone-mic VAD utterance capture (preserving stereo A2DP), Multi-Agent Call & Message dispatcher (with optional sync reply read-back), and cross-platform media observers (`MediaSessionManager` / `MPRIS2` / WinRT SMTC) wired to `TrackPreferenceLearner`.
7. **Milestone 6 — Zero-Knowledge E2EE Sync Vault, `jericho-syncd` Relay & Listening Analytics:**
   - Implement `HKDF-SHA256` + `XChaCha20-Poly1305` vault encryption, deterministic LWW + G-Counter CRDT merger, and `ListeningStatsTracker` inside `jericho-core` (plus QR Sync Key pairing and Listening Insights UI in Android & `jericho-cli`).
   - Implement dual-backend sync transport (local/Syncthing/Drive/S3 folder + `crates/jericho-syncd` open-source blind-blob relay with 2 MB cap, `If-Match` CAS, IP rate limiting, 12-month TTL, and CI/env-only secrets).
8. **Milestone 7 — Standalone Free Edge AI Companion (`android/feature-edgeai` & `android/companion-ai`):**
   - Build standalone `Jericho Falls AI` APK bundling Sherpa-ONNX (Zipformer KWS, Silero VAD, Kokoro-82M) and LiteRT (INT8 YAMNet scene engine + multi-turn stateful `Qwen3-0.6B` `PeqDelta` generator) behind a bound AIDL `IEdgeAiService` contract.
   - Implement SHA-256 verified **data-only model weight** downloader inside `companion-ai`, enforcing strict `TYPE_BUILTIN_MIC` routing + Android 14+ `FOREGROUND_SERVICE_MICROPHONE` notifications.
9. **Milestone 8 — Store Release Hardening & CI Gates:**
   - Enforce `< 5 MB` base APK CI size gate, verify non-commercial Play Store compliance (no brand prefix in title, zero external payment/funding links, zero dynamic `.so`/`.dex` downloads), and configure GitHub Releases / F-Droid + Google Play AAB build pipelines.