//! # jericho-core
//!
//! Pure, synchronous, sans-I/O protocol core for Moondrop wireless earbuds.
//!
//! Milestone 0 scope: transport fingerprints, GAIA / Bluetrum frame constants,
//! and the fail-closed codec surface. Everything that depends on a field marked
//! `[VERIFY]` in `PROTOCOL_VECTORS.md` returns
//! [`ProtocolError::UnverifiedProtocolField`] with the exact field name from the
//! source table — no placeholder bytes are ever produced.
//!
//! Milestone 1 adds the pure DSP core: RBJ biquad response evaluation
//! ([`dsp`]), AutoEq import/export ([`autoeq`]), ISO 226:2023 loudness
//! compensation ([`iso226`]), listener calibration synthesis ([`calibration`]),
//! the non-destructive 3-layer compositor ([`eq`]), and the deterministic
//! hardware curve refitter ([`fit`]).
//!
//! This crate never opens sockets, reads clocks, or performs I/O. Platform
//! shells (`jericho-ffi`, `jericho-cli`, Android) feed raw frames in and carry
//! encoded frames out.
#![cfg_attr(
    not(test),
    deny(
        clippy::indexing_slicing,
        clippy::unwrap_used,
        clippy::expect_used,
        clippy::panic
    )
)]
// Unit tests are compiled into this crate and may use the usual test
// conveniences (assertions, direct indexing of fixed fixtures).
#![cfg_attr(
    test,
    allow(
        clippy::indexing_slicing,
        clippy::unwrap_used,
        clippy::expect_used,
        clippy::panic
    )
)]
#![forbid(unsafe_code)]
#![warn(missing_debug_implementations)]

pub mod autoeq;
pub mod calibration;
pub mod codec;
pub mod constants;
pub mod dsp;
pub mod eq;
pub mod error;
pub mod fit;
pub mod gain_readback;
pub mod iso226;
pub mod learner;
pub mod peq;
pub mod profiles;
pub mod session;
pub mod stats;
pub mod target;
pub mod vault;
pub mod voice;

pub use autoeq::{PeqParseError, parse_autoeq_txt, serialize_autoeq_txt};
pub use calibration::{
    CalibrationQuizResult, ListenerCalibrationProfile, synthesize_listener_calibration,
};
pub use codec::{
    AncMode, BatterySnapshot, BudBattery, EcaOperation, GaiaOperation, GaiaV3BleCodec,
    GaiaV4RfcommCodec, GainLevel, Moondrop9EcaCodec, ProtocolCodec, ProtocolEvent,
    SpaceTravel2RfcommCodec, TouchAction, TouchGesture, TouchSide,
};
pub use constants::field;
pub use dsp::{
    BiquadCoefficients, biquad_coefficients, compute_peq_response_db, log_frequency_grid,
};
pub use eq::{CompositeEqResult, EqCompositor, PeqDelta};
pub use error::ProtocolError;
pub use fit::{fit_composite_to_hardware_bands, sanitize_hardware_bands};
pub use iso226::{
    compute_iso226_compensation_bands, iso226_compensation_delta_db, iso226_contour_spl_db,
    iso226_relative_compensation_db,
};
pub use learner::{
    AutoSwitchRecommendation, PreferenceStore, PreferenceTier, TrackMetadata,
    TrackPreferenceLearner,
};
pub use peq::{
    FilterType, PeqBand, PeqProfile, pack_peq_39_bytes, pack_peq_74_bytes, unpack_peq_39_bytes,
    unpack_peq_74_bytes,
};
pub use profiles::{DeviceProfile, Transport};
pub use session::{
    DEFAULT_SPATIAL_HEAD_TRACKING_DEG, DeviceSession, LinkState, MAX_HEAD_TRACKING_DEG, PeqStep,
    SessionEffect, SessionInput, SessionState, TraceEntry, TransportFingerprint,
    clamp_head_tracking_angle, route_from_fingerprint,
};
pub use stats::{
    DailyDeviceBucket, ListeningStatsTracker, ListeningSummaryReport, StatsStore, merge_gcounter,
};
pub use target::{TargetFit, TargetLimits, fit_target};
pub use vault::{
    CryptoError, LwwRecord, RelayCredentials, SyncVaultSnapshot, VAULT_PADDING_QUANTUM,
    VAULT_SCHEMA_VERSION, decrypt_and_merge_vault, decrypt_vault_snapshot,
    derive_relay_credentials, encrypt_vault_snapshot, merge_snapshots,
};
pub use voice::{
    AgentEndpointConfig, VoiceEvent, VoiceIntentDecision, VoicePackError, VoicePackManifest,
    parse_jfvoice_manifest, route_voice_utterance,
};

/// Crate version shared with `jericho-ffi` and `jericho-cli`.
pub const VERSION: &str = env!("CARGO_PKG_VERSION");

/// Optional formal-verification hook (`edelweiss` feature).
///
/// `edelweiss` is a Verus-backed gate: the library links with a stock Rust
/// toolchain, while `freeze` / `verify` additionally need a `verus` binary on
/// `PATH`. See `tests/edelweiss_gate.rs` and the "Verification Tooling"
/// section of `AGENTS.md`.
#[cfg(feature = "edelweiss")]
pub mod formal {
    /// Lockfile schema version this crate's `edelweiss` integration expects.
    pub const LOCKFILE_SCHEMA_VERSION: u32 = edelweiss::LOCKFILE_SCHEMA_VERSION;
}
