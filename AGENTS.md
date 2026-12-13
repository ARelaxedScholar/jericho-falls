# AGENTS.md — Jericho Falls

## 1. The Lightspeed Principle (Supreme Directive)

**Speed is the ultimate principle.** Every architectural choice, line of Rust, UI interaction, and protocol state transition exists inside this single rule: maximize user velocity from intent to outcome.

### Sin (Anything That Slows the User Down)
- **Errors & Regressions:** Panics, race conditions, dropped Bluetooth sessions, bloated dependencies, or broken builds. (`panic = "abort"` is active in release—core logic must never panic on malformed input.)
- **Lies & Hallucinations:** Invented Bluetooth UUIDs, guessed opcodes, stubbed code masquerading as implemented, or deceptive UI states (e.g., reporting `0%` battery when a bud is docked `"In Case"`).
- **Incorrect Mental Models:** Leaky abstractions, hidden state mutations, destructive EQ overwrites, or silently degrading stereo A2DP to 16 kHz mono HFP/SCO by opening the earbuds' mic for passive listeners.

### Good (Everything That Accelerates the User)
- **Raw Speed & Optimization:** Zero-drain OS presence wakeups, `< 5 ms` biquad curve-refitting, `opt-level = "z"` LTO native binaries (`< 5 MB` base APK), and minimal round-trips.
- **Convenience & Ergonomics:** Sane defaults, non-destructive 3-layer DSP with instant multi-step Undo, offline-first operation, and crisp, predictable state transitions.
- **Sync Core, Async & Lazy Shell:** Keep `jericho-core` 100% synchronous, pure, and eager over in-memory state (never pull `tokio` or `async` into `jericho-core`). In `android/app` and `jericho-cli`, run all Bluetooth, disk, and network I/O asynchronously off the main thread, and lazy-load non-critical data (preset lists, `.jfvoice` packs, stats history, AIDL AI service) after first-frame render or on tab open.

---

## 2. Canonical Specification & Hard Gates

1. **Obey `SPEC.md`:** `SPEC.md` is the authoritative architectural blueprint. Do not deviate from its module boundaries, packaging split, or compliance rules.
2. **Respect the `PROTOCOL_VECTORS.md` Gate (Milestone 0):** Never guess or fabricate GATT characteristic UUIDs, RFCOMM channels, checksum formulas, or 39-byte PEQ packing layouts. Implement codecs strictly against verified entries in `PROTOCOL_VECTORS.md`.
3. **Enforce Release Gates:** Complete and verify **Release Gate 1 (`v0.1` Daily Driver)** before implementing **Release Gate 2 (`v0.2` Voice, Multi-Agent, E2EE Sync, Edge AI)**.
4. **Clean-Room & Hardware Safety:** Write all Rust code clean-room under `MIT OR Apache-2.0` (never copy GPL-3.0 source files). Firmware OTA flashing and factory resets are strictly forbidden.

---

## 3. Formal Verification with `edelweiss` (`crates/jericho-core`)

`jericho-core` is strictly **sans-I/O** and deterministic so its state machines, protocol codecs, DSP refitter, and E2EE vault CRDTs can be formally verified using **`edelweiss`**.

When writing or modifying `crates/jericho-core`, structure code so `edelweiss` verification remains clean and tractable:

- **Pure Deterministic Transitions:** Model state machines as pure transitions `(State, Input) -> (State', Vec<Effect>)`. Never read system clocks, OS randomness, or hardware sockets inside `jericho-core`; pass timestamps, nonces, and raw byte frames explicitly as parameters.
- **Total Functions Over Untrusted Input:** Every frame decoder and parser (`decode_frame`, `parse_autoeq_txt`, `decrypt_snapshot`) must be total over arbitrary byte/string inputs—returning `Result`/`Option` errors rather than indexing unchecked or panicking.
- **Explicit Checkable Invariants:** Preserve and verify these core invariants in `edelweiss` alongside `cargo test`:
  1. *PEQ Write Ordering:* Emitting a hardware PEQ write (`0A 06`) always emits Custom slot activation (`0A 03`) first and read-back verification (`0A 05`) immediately after.
  2. *Hardware DSP Bounds:* Fitted hardware PEQ profiles never exceed `DeviceProfile::peq_band_count()` and clamp all band gains strictly within `[-12.0 dB, +12.0 dB]`.
  3. *Dual-MAC Session Isolation:* A disconnect event on a secondary transport never tears down an active, verified primary control session.
  4. *E2EE Key Separation & Merge Laws:* `enc_key` is never exposed in relay credentials or trace exports, and `merge_snapshots` is associative, commutative, and idempotent.

---

## 4. Definition of Done

Before considering any task complete:
1. `cargo test` passes all unit tests and `PROTOCOL_VECTORS.md` golden hex fixtures.
2. Modified `jericho-core` transitions and invariants are updated and verified against `edelweiss`.
3. Release artifacts respect the `< 5 MB` base APK ceiling and 16 KB ELF page-size alignment.

---

## 5. Verification Tooling (Milestone 0 Scaffold)

- **Fail-closed protocol gate.** `crates/jericho-core/tests/protocol_vectors.rs` is a
  table-driven mirror of `PROTOCOL_VECTORS.md`. Every `[VERIFIED]` /
  `[VERIFIED_OPCODE]` / `[VERIFIED_PREFIX]` cell is asserted against a real constant
  in `crates/jericho-core`. Every `[VERIFY]` / `[VERIFY_FULL_UUID]` /
  `[VERIFY_PAYLOAD_PACKING]` cell must return
  `ProtocolError::UnverifiedProtocolField("<exact field name>")`; a codec that cannot
  yet be implemented refuses to run instead of emitting placeholder bytes. The same
  suite scans `crates/jericho-core/src` and fails if any multi-byte literal is added
  without a `// verified-vector:` marker that appears in
  `ALLOWED_VERIFIED_BYTE_VECTORS`, so fabricated fixtures cannot land unnoticed.
- **`edelweiss` (formal verification).** `edelweiss 0.3` is wired in as an optional
  library dependency behind the `edelweiss` feature. Run it with
  `cargo test -p jericho-core --features edelweiss`. `edelweiss` links with a stock
  Rust toolchain, but its `freeze` / `verify` operations need a pinned `verus` binary
  on `PATH` (this repo pins `0.2026.12.06.d8ac11a`). The feature test probes for
  `verus`: when it is absent the test records the toolchain gap, and the always-on
  `proptest` / exhaustive property tests (codec totality over arbitrary frames,
  ANC/gain wire-byte round-trips, the 256-byte gain read-back classifier) remain the
  enforced fallback. When `verus` is present the gate requires a `Verified` verdict
  and fails if the installed version differs from the pin. If a future environment
  cannot build `edelweiss` at all, record that gap here instead of silently dropping
  the feature.
- **Frozen gain read-back proof (`crates/jericho-core/verus/gain_readback/`).**
  - **Contract:** Live hardware verification on Space Travel 2 firmware `1.6.0`
    (`PROTOCOL_VECTORS.md` §2A.3 / `SPEC.md` §2.3) confirmed all three `1F 01`
    read-back values: `0x00` ⇒ `High`, `0x01` ⇒ `Medium`, `0x02` ⇒ `Low`, and
    every other byte ⇒ `Unknown`, for every `u8`. `spec.rs` freezes
    `classify_gain_readback` and `GainReadbackSpec`, and `spec.edw.lock.json`
    is the checked-in edelweiss lockfile (schema 1, verifier
    `0.2026.12.06.d8ac11a`).
  - **Runtime binding:** `SpaceTravel2RfcommCodec::decode_frame` calls
    `jericho_core::gain_readback::GainReadbackClass::classify`, the single runtime
    implementation of the table; `verus/gain_readback/src/lib.rs` is its Verus twin
    implementing the frozen trait. The always-on
    `space_travel2_rfcomm_gain_readback_classifies_every_byte` test pins the runtime
    helper and the codec's observable outcome (event / `UnverifiedProtocolField` /
    `UnknownWireValue`) to that table over all 256 bytes, so the frozen-table proof
    describes the code the codec actually runs.
  - **Repeatable freeze / verify** (repo root; `edw` ships with `edelweiss 0.3`):
    ```bash
    edw freeze crates/jericho-core/verus/gain_readback/spec.rs \
      --out crates/jericho-core/verus/gain_readback/spec.edw.lock.json --json
    edw verify crates/jericho-core/verus/gain_readback \
      --lock crates/jericho-core/verus/gain_readback/spec.edw.lock.json --json
    cargo test -p jericho-core --features edelweiss -- --nocapture
    ```
    The feature gate loads the lockfile, checks its schema and verifier pin, compares
    the **on-disk** `spec.rs` with `lock.spec_content`, and calls
    `edelweiss::verify_with_lockfile(candidate, lock, Some(spec.rs))` — so a lockfile
    that no longer matches the checked-in spec is rejected as `SpecHashMismatch`
    instead of verifying the stale text. It requires verifier exit code `0` and a
    `Verified` verdict, and prints the verdict JSON plus Verus diagnostics. Re-freeze
    whenever `spec.rs` changes.
  - **Proof scope (exact):** only the `1F 01` gain read-back classification above.
    The proof does **not** cover packet parsing or envelope validation outside the
    classifier, PEQ ordering/bounds/packing, dual-MAC session transitions, or E2EE
    key/merge laws; those invariants and the remaining `[VERIFY]` protocol fields stay
    fail-closed and ungated by this proof (AGENTS.md §3.1-§3.4, SPEC.md §2A).
- **Frozen DSP integer-bounds proof (`crates/jericho-core/verus/dsp_bounds/`).**
  - **Contract:** `SPEC.md` §4/§5.2 caps every hardware band gain at
    `[-12.0, +12.0] dB`, fits at most 16 hardware bands, and bounds the Layer 1 undo
    stack to 32 entries; `iso226.rs` ships ISO 226:2023 Table 1 as 29 third-octave
    rows. `spec.rs` freezes that integer skeleton: (1) `clamp_gain_deci_db(g: i32)`
    returns `clamp(g, -120, 120)` in integer deci-dB, stays inside `[-120, 120]`, and
    is idempotent; (2) `fitted_band_count(requested: u8)` equals
    `min(requested, 16)` and never exceeds either the request or the cap; (3)
    `next_undo_depth(depth: u32)` equals `min(depth + 1, 32)`, never exceeds 32, is at
    least one from a non-zero depth, and is monotone non-decreasing; (4)
    `iso226_shape_ok` proves over every index that `Iso226ShapeRow` has exactly 29
    rows, strictly increasing frequencies from 20 Hz to 12500 Hz, and the 1 kHz row
    frozen as `(1000, 300, 0, 24)`. `spec.edw.lock.json` is the checked-in edelweiss
    lockfile (schema 1, verifier `0.2026.12.06.d8ac11a`).
  - **Runtime binding:** `fit::clamp_gain_deci_db` is the single clamp for emitted
    band gains (computed as integer deci-dB and converted to `f32` once);
    `fit::fitted_band_count` produces the emitted band count; `eq::next_undo_depth`
    drives `EqCompositor::push_undo`; and `verus/dsp_bounds/src/lib.rs` is the Verus
    twin. The always-on
    `fit::tests::{clamp_gain_deci_db_matches_frozen_contract_over_legal_gains,
    fitted_band_count_matches_frozen_contract_over_all_u8}`,
    `eq::tests::next_undo_depth_matches_frozen_contract_over_legal_depths`, and
    `iso226::tests::runtime_bands_match_frozen_integer_shape_table` tests pin the
    runtime helpers and the shipped table to those contracts over all gains in
    `[-200, 200]` deci-dB, all `u8` requests, depths `0..=1000`, and all 29 rows. The
    integer table stores the 31.5 Hz centre as `32` (nearest integer hertz) because
    `freq_hz` is `u16`; the pin test applies the same `.round()` mapping.
  - **Repeatable freeze / verify** (repo root):
    ```bash
    edw freeze crates/jericho-core/verus/dsp_bounds/spec.rs \
      --out crates/jericho-core/verus/dsp_bounds/spec.edw.lock.json --json
    edw verify crates/jericho-core/verus/dsp_bounds \
      --lock crates/jericho-core/verus/dsp_bounds/spec.edw.lock.json --json
    cargo test -p jericho-core --features edelweiss -- --nocapture
    ```
    `tests/edelweiss_gate.rs` applies the same lockfile-schema, verifier-pin,
    on-disk-spec, exit-code, and `Verified` checks to this directory as to
    `gain_readback`, and the stale-lockfile test covers both proof directories.
  - **Proof scope (exact):** only the integer invariants above (including
    `sanitize_hardware_bands` over arbitrary `Vec<i32>` band lists against
    `Option<u8>` hardware profile caps, bounding length to `min(cap, 16)` and
    every band gain to `[-120, 120]` deci-dB). Verus has no `f32`/`f64` model,
    so biquad magnitude evaluation, the ISO 226 contour formula, fit
    least-squares error/accuracy, AutoEq string parsing, calibration float
    mapping, and every protocol field stay outside this proof and remain
    `proptest`-gated / fail-closed.
- **Frozen `DeviceSession` state-machine proof (`crates/jericho-core/verus/device_session/`).**
  - **Contract:** `AGENTS.md` §3.1, §3.3 and `SPEC.md` §2.5 define the pure
    sans-I/O `DeviceSession` transition `(SessionState, SessionInput) ->
    (SessionState, Vec<SessionEffect>)`. `spec.rs` freezes `DeviceSessionSpec::step`
    and proves over every well-formed state and every input:
    1. *Well-formedness preservation:* `session_wf(state) ==> session_wf(next)`.
    2. *PEQ Write Ordering (`AGENTS.md` §3.1):* globally over every transition,
       every `EmitPeqStep(WritePeqCurve)` (`0A 06`) is immediately preceded by
       `EmitPeqStep(ActivateCustomSlot)` (`0A 03`) and immediately followed by
       `EmitPeqStep(ReadBackVerify)` (`0A 05`). Unverified sessions or profiles
       with `peq_band_cap == 0` emit zero PEQ steps (fail-closed).
    3. *Dual-MAC Session Isolation (`AGENTS.md` §3.3):* disconnecting the
       secondary transport never tears down an active, verified primary control
       session and never emits `SessionLost`.
    4. *Stale LE Address Self-Healing (`SPEC.md` §2.5.4):* a clean BLE
       disconnect (`status == 0`) before handshake verification rotates
       `active_ble_candidate` modulo `ble_candidate_count` (when `> 1`) and
       emits `ConnectBleCandidate(next)`.
    5. *Spatial Audio Head-Tracking Invariant (`SPEC.md` §2.5.5):* enabling
       spatial audio without an override sets `head_tracking_angle_deg == 30`
       (never `0`); disabling resets it to `0`.
    6. *Single-Bud Battery Sentinel Preservation (`SPEC.md` §2.5.2):*
       `BudBatteryState::InCase` and `BudBatteryState::Unknown` are stored
       verbatim and never coerced to `Percentage(0)`.
    `spec.edw.lock.json` is the checked-in edelweiss lockfile (schema 1,
    verifier `0.2026.12.06.d8ac11a`).
  - **Runtime binding:** `crates/jericho-core/src/session.rs` implements
    `SessionState::step` and `DeviceSession`; the always-on `proptest`
    `session::tests::runtime_step_matches_frozen_device_session_contract` pins
    every postcondition of `verus/device_session/spec.rs` against the runtime
    transition across arbitrary well-formed states and inputs.
  - **Repeatable freeze / verify** (repo root):
    ```bash
    edw freeze crates/jericho-core/verus/device_session/spec.rs \
      --out crates/jericho-core/verus/device_session/spec.edw.lock.json --json
    edw verify crates/jericho-core/verus/device_session \
      --lock crates/jericho-core/verus/device_session/spec.edw.lock.json --json
    cargo test -p jericho-core --features edelweiss -- --nocapture
    ```
  - **Proof scope (exact):** covers the Gate 1 (`v0.1`) sans-I/O `DeviceSession`
    state machine above. Raw wire-byte serialization of `[VERIFY]` fields
    (including the 39-byte PEQ payload packing) remains fail-closed in codecs,
    and Release Gate 2 (`v0.2`) E2EE vault key separation / CRDT merge laws
    (`AGENTS.md` §3.4) are deferred until Gate 1 is complete per `SPEC.md` §7.
- **Platform build gate.** The only build target exercised natively in this
  repository/CI is Linux `x86_64-unknown-linux-gnu` (desktop). Android
  (`cargo-ndk`, including the 16 KB ELF page-size flag and the `< 5 MB` APK check),
  Windows (WinRT `RfcommDeviceService` / `BluetoothLEDevice`), and macOS/iOS
  (`XCFramework`) builds are CI/devShell-gated; they are not required to pass on a
  plain Linux checkout.
