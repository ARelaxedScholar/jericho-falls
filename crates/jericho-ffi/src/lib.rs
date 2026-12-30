//! UniFFI 0.33 bridge crate (`cdylib` + `staticlib`) exporting `jericho-core`
//! to Kotlin (`com.jerichofalls.core`) and Swift (`JerichoCore`).
//!
//! All protocol logic, DSP math, and state transitions execute inside the
//! pure, synchronous, sans-I/O `jericho-core` crate; this crate only adapts
//! types across the FFI boundary and wraps [`jericho_core::DeviceSession`] in
//! a thread-safe `RwLock`.

#![warn(missing_debug_implementations)]
#![allow(
    clippy::unwrap_used,
    clippy::expect_used,
    clippy::panic,
    clippy::indexing_slicing
)]

use std::sync::{Arc, RwLock};

use jericho_core::{
    AgentEndpointConfig, AncCycleMask, AncMode, BatterySnapshot, BudBattery,
    CalibrationQuizResult, CompositeEqResult, CryptoError, DeviceProfile,
    DeviceSession as CoreDeviceSession, FilterType, GaiaV3BleCodec, GaiaV4RfcommCodec, GainLevel,
    LinkState, ListenerCalibrationProfile, Moondrop9EcaCodec, PeqBand, PeqDelta, PeqParseError,
    PeqProfile, PeqStep, PromptToneState, ProtocolCodec, ProtocolError, ProtocolEvent,
    RelayCredentials, SessionEffect, SessionInput, SessionState, SpaceTravel2RfcommCodec,
    Transport, TransportFingerprint, VoiceIntentDecision,
};
use thiserror::Error;

uniffi::setup_scaffolding!();

/// Length of the linked `jericho-core` version string, in bytes.
///
/// Retained as a lightweight C ABI smoke-test anchor for platform shells.
#[unsafe(no_mangle)]
pub extern "C" fn jericho_core_version_len() -> usize {
    jericho_core::VERSION.len()
}

/// Core version string exposed over UniFFI.
#[uniffi::export]
pub fn jericho_core_version() -> String {
    jericho_core::VERSION.to_owned()
}

/// Unified FFI error surface for protocol, parsing, and lock errors.
#[derive(Debug, Clone, PartialEq, Eq, Error, uniffi::Error)]
pub enum JerichoError {
    /// A protocol field marked `[VERIFY]` in `PROTOCOL_VECTORS.md` was requested.
    #[error("unverified protocol field: {field}")]
    UnverifiedProtocolField { field: String },
    /// Wire frame decoding or validation failed.
    #[error("protocol error: {detail}")]
    Protocol { detail: String },
    /// AutoEq `.txt` parsing failed.
    #[error("AutoEq parse error: {detail}")]
    Parse { detail: String },
    /// E2EE sync vault crypto error.
    #[error("crypto error: {detail}")]
    Crypto { detail: String },
    /// No verified device profile matched the supplied transport fingerprint.
    #[error("unrecognized transport fingerprint")]
    UnknownFingerprint,
    /// Internal session lock was poisoned.
    #[error("session state lock poisoned")]
    LockPoisoned,
}

impl From<CryptoError> for JerichoError {
    fn from(value: CryptoError) -> Self {
        Self::Crypto {
            detail: value.to_string(),
        }
    }
}

impl From<ProtocolError> for JerichoError {
    fn from(value: ProtocolError) -> Self {
        match value {
            ProtocolError::UnverifiedProtocolField(field) => Self::UnverifiedProtocolField {
                field: field.to_owned(),
            },
            other => Self::Protocol {
                detail: other.to_string(),
            },
        }
    }
}

impl From<PeqParseError> for JerichoError {
    fn from(value: PeqParseError) -> Self {
        Self::Parse {
            detail: value.to_string(),
        }
    }
}

/// Primary control transport kind.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum FfiTransport {
    ClassicRfcomm,
    BleGatt,
}

impl From<Transport> for FfiTransport {
    fn from(v: Transport) -> Self {
        match v {
            Transport::ClassicRfcomm => Self::ClassicRfcomm,
            Transport::BleGatt => Self::BleGatt,
        }
    }
}

impl From<FfiTransport> for Transport {
    fn from(v: FfiTransport) -> Self {
        match v {
            FfiTransport::ClassicRfcomm => Self::ClassicRfcomm,
            FfiTransport::BleGatt => Self::BleGatt,
        }
    }
}

/// Supported device profile.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum FfiDeviceProfile {
    SpaceTravel1,
    SpaceTravel2,
    SpaceTravel2Rfcomm,
    GoldenAges2,
    Pudding,
    Edge,
    Evo2,
}

impl From<DeviceProfile> for FfiDeviceProfile {
    fn from(v: DeviceProfile) -> Self {
        match v {
            DeviceProfile::SpaceTravel1 => Self::SpaceTravel1,
            DeviceProfile::SpaceTravel2 => Self::SpaceTravel2,
            DeviceProfile::SpaceTravel2Rfcomm => Self::SpaceTravel2Rfcomm,
            DeviceProfile::GoldenAges2 => Self::GoldenAges2,
            DeviceProfile::Pudding => Self::Pudding,
            DeviceProfile::Edge => Self::Edge,
            DeviceProfile::Evo2 => Self::Evo2,
        }
    }
}

impl From<FfiDeviceProfile> for DeviceProfile {
    fn from(v: FfiDeviceProfile) -> Self {
        match v {
            FfiDeviceProfile::SpaceTravel1 => Self::SpaceTravel1,
            FfiDeviceProfile::SpaceTravel2 => Self::SpaceTravel2,
            FfiDeviceProfile::SpaceTravel2Rfcomm => Self::SpaceTravel2Rfcomm,
            FfiDeviceProfile::GoldenAges2 => Self::GoldenAges2,
            FfiDeviceProfile::Pudding => Self::Pudding,
            FfiDeviceProfile::Edge => Self::Edge,
            FfiDeviceProfile::Evo2 => Self::Evo2,
        }
    }
}

/// Transport link lifecycle state.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum FfiLinkState {
    Disconnected,
    Connecting,
    ConnectedUnverified,
    Verified,
}

impl From<LinkState> for FfiLinkState {
    fn from(v: LinkState) -> Self {
        match v {
            LinkState::Disconnected => Self::Disconnected,
            LinkState::Connecting => Self::Connecting,
            LinkState::ConnectedUnverified => Self::ConnectedUnverified,
            LinkState::Verified => Self::Verified,
        }
    }
}

/// Single-bud or case battery state (preserves `InCase` and `Unknown`).
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum FfiBudBattery {
    Percentage { percent: u8 },
    InCase,
    Unknown,
}

impl From<BudBattery> for FfiBudBattery {
    fn from(v: BudBattery) -> Self {
        match v {
            BudBattery::Percentage(percent) => Self::Percentage { percent },
            BudBattery::InCase => Self::InCase,
            BudBattery::Unknown => Self::Unknown,
        }
    }
}

impl From<FfiBudBattery> for BudBattery {
    fn from(v: FfiBudBattery) -> Self {
        match v {
            FfiBudBattery::Percentage { percent } => Self::Percentage(percent),
            FfiBudBattery::InCase => Self::InCase,
            FfiBudBattery::Unknown => Self::Unknown,
        }
    }
}

/// ANC mode.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum FfiAncMode {
    Off,
    AncOn,
    WindReduction,
    Transparency,
}

impl From<AncMode> for FfiAncMode {
    fn from(v: AncMode) -> Self {
        match v {
            AncMode::Off => Self::Off,
            AncMode::AncOn => Self::AncOn,
            AncMode::WindReduction => Self::WindReduction,
            AncMode::Transparency => Self::Transparency,
        }
    }
}

impl From<FfiAncMode> for AncMode {
    fn from(v: FfiAncMode) -> Self {
        match v {
            FfiAncMode::Off => Self::Off,
            FfiAncMode::AncOn => Self::AncOn,
            FfiAncMode::WindReduction => Self::WindReduction,
            FfiAncMode::Transparency => Self::Transparency,
        }
    }
}

/// Software gain level.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum FfiGainLevel {
    Low,
    Medium,
    High,
}

impl From<GainLevel> for FfiGainLevel {
    fn from(v: GainLevel) -> Self {
        match v {
            GainLevel::Low => Self::Low,
            GainLevel::Medium => Self::Medium,
            GainLevel::High => Self::High,
        }
    }
}

impl From<FfiGainLevel> for GainLevel {
    fn from(v: FfiGainLevel) -> Self {
        match v {
            FfiGainLevel::Low => Self::Low,
            FfiGainLevel::Medium => Self::Medium,
            FfiGainLevel::High => Self::High,
        }
    }
}

/// Biquad filter shape.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum FfiFilterType {
    Peaking,
    LowShelf,
    HighShelf,
}

impl From<FilterType> for FfiFilterType {
    fn from(v: FilterType) -> Self {
        match v {
            FilterType::Peaking => Self::Peaking,
            FilterType::LowShelf => Self::LowShelf,
            FilterType::HighShelf => Self::HighShelf,
        }
    }
}

impl From<FfiFilterType> for FilterType {
    fn from(v: FfiFilterType) -> Self {
        match v {
            FfiFilterType::Peaking => Self::Peaking,
            FfiFilterType::LowShelf => Self::LowShelf,
            FfiFilterType::HighShelf => Self::HighShelf,
        }
    }
}

/// Single parametric EQ band.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct FfiPeqBand {
    pub filter_type: FfiFilterType,
    pub freq_hz: u16,
    pub gain_db: f32,
    pub q: f32,
}

impl From<PeqBand> for FfiPeqBand {
    fn from(v: PeqBand) -> Self {
        Self {
            filter_type: v.filter_type.into(),
            freq_hz: v.freq_hz,
            gain_db: v.gain_db,
            q: v.q,
        }
    }
}

impl From<FfiPeqBand> for PeqBand {
    fn from(v: FfiPeqBand) -> Self {
        Self {
            filter_type: v.filter_type.into(),
            freq_hz: v.freq_hz,
            gain_db: v.gain_db,
            q: v.q,
        }
    }
}

/// Full parametric EQ profile.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct FfiPeqProfile {
    pub preamp_db: f32,
    pub bands: Vec<FfiPeqBand>,
}

impl From<PeqProfile> for FfiPeqProfile {
    fn from(v: PeqProfile) -> Self {
        Self {
            preamp_db: v.preamp_db,
            bands: v.bands.into_iter().map(Into::into).collect(),
        }
    }
}

impl From<FfiPeqProfile> for PeqProfile {
    fn from(v: FfiPeqProfile) -> Self {
        Self {
            preamp_db: v.preamp_db,
            bands: v.bands.into_iter().map(Into::into).collect(),
        }
    }
}

/// Relative Layer 1 PEQ delta.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct FfiPeqDelta {
    pub preamp_delta_db: f32,
    pub bands: Vec<FfiPeqBand>,
}

impl From<FfiPeqDelta> for PeqDelta {
    fn from(v: FfiPeqDelta) -> Self {
        Self {
            preamp_delta_db: v.preamp_delta_db,
            bands: v.bands.into_iter().map(Into::into).collect(),
        }
    }
}

/// Interactive 60-second Ear Calibration Quiz result.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct FfiCalibrationQuizResult {
    pub low_bass_centering_trim: f32,
    pub threshold_match_60_hz_db: f32,
    pub threshold_match_250_hz_db: f32,
    pub threshold_match_1000_hz_db: f32,
    pub threshold_match_4000_hz_db: f32,
    pub threshold_match_8000_hz_db: f32,
    pub threshold_match_12000_hz_db: f32,
}

impl From<FfiCalibrationQuizResult> for CalibrationQuizResult {
    fn from(v: FfiCalibrationQuizResult) -> Self {
        Self {
            low_bass_centering_trim: v.low_bass_centering_trim,
            threshold_match_60_hz_db: v.threshold_match_60_hz_db,
            threshold_match_250_hz_db: v.threshold_match_250_hz_db,
            threshold_match_1000_hz_db: v.threshold_match_1000_hz_db,
            threshold_match_4000_hz_db: v.threshold_match_4000_hz_db,
            threshold_match_8000_hz_db: v.threshold_match_8000_hz_db,
            threshold_match_12000_hz_db: v.threshold_match_12000_hz_db,
        }
    }
}

/// Synthesized Layer 0 listener calibration profile.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct FfiListenerCalibrationProfile {
    pub profile_id: String,
    pub listener_name: String,
    pub left_right_balance_trim_db: f32,
    pub bands: Vec<FfiPeqBand>,
}

impl From<ListenerCalibrationProfile> for FfiListenerCalibrationProfile {
    fn from(v: ListenerCalibrationProfile) -> Self {
        Self {
            profile_id: v.profile_id,
            listener_name: v.listener_name,
            left_right_balance_trim_db: v.left_right_balance_trim_db,
            bands: v.bands.into_iter().map(Into::into).collect(),
        }
    }
}

impl From<FfiListenerCalibrationProfile> for ListenerCalibrationProfile {
    fn from(v: FfiListenerCalibrationProfile) -> Self {
        Self {
            profile_id: v.profile_id,
            listener_name: v.listener_name,
            left_right_balance_trim_db: v.left_right_balance_trim_db,
            bands: v.bands.into_iter().map(Into::into).collect(),
        }
    }
}

/// Composed 3-layer EQ output (target curve + optional fitted hardware curve).
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct FfiCompositeEqResult {
    pub target: FfiPeqProfile,
    pub left_right_balance_db: f32,
    pub fitted_hardware: Option<FfiPeqProfile>,
}

impl From<CompositeEqResult> for FfiCompositeEqResult {
    fn from(v: CompositeEqResult) -> Self {
        Self {
            target: v.target.into(),
            left_right_balance_db: v.left_right_balance_db,
            fitted_hardware: v.fitted_hardware.map(Into::into),
        }
    }
}

/// Ordered hardware PEQ write-pipeline step.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum FfiPeqStep {
    ActivateCustomSlot,
    WritePeqCurve,
    ReadBackVerify,
}

impl From<PeqStep> for FfiPeqStep {
    fn from(v: PeqStep) -> Self {
        match v {
            PeqStep::ActivateCustomSlot => Self::ActivateCustomSlot,
            PeqStep::WritePeqCurve => Self::WritePeqCurve,
            PeqStep::ReadBackVerify => Self::ReadBackVerify,
        }
    }
}

/// Discovered service/SDP fingerprint for automatic profile routing.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct FfiTransportFingerprint {
    pub ble_service_uuids: Vec<String>,
    pub has_gaia_rfcomm_channel_16: bool,
    pub ble_candidate_count: u8,
}

impl From<FfiTransportFingerprint> for TransportFingerprint {
    fn from(v: FfiTransportFingerprint) -> Self {
        Self {
            ble_service_uuids: v.ble_service_uuids,
            has_gaia_rfcomm_channel_16: v.has_gaia_rfcomm_channel_16,
            ble_candidate_count: v.ble_candidate_count,
        }
    }
}

/// Immutable snapshot of [`DeviceSession`] state.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct FfiSessionState {
    pub primary_transport: FfiTransport,
    pub classic_state: FfiLinkState,
    pub ble_state: FfiLinkState,
    pub ble_candidate_count: u8,
    pub active_ble_candidate: u8,
    pub peq_band_cap: u8,
    pub spatial_audio_enabled: bool,
    pub head_tracking_angle_deg: u8,
    pub left_battery: FfiBudBattery,
    pub right_battery: FfiBudBattery,
    pub case_battery: Option<FfiBudBattery>,
}

impl From<&SessionState> for FfiSessionState {
    fn from(s: &SessionState) -> Self {
        Self {
            primary_transport: s.primary_transport.into(),
            classic_state: s.classic_state.into(),
            ble_state: s.ble_state.into(),
            ble_candidate_count: s.ble_candidate_count,
            active_ble_candidate: s.active_ble_candidate,
            peq_band_cap: s.peq_band_cap,
            spatial_audio_enabled: s.spatial_audio_enabled,
            head_tracking_angle_deg: s.head_tracking_angle_deg,
            left_battery: s.left_battery.into(),
            right_battery: s.right_battery.into(),
            case_battery: s.case_battery.map(Into::into),
        }
    }
}

/// Input event fed into [`DeviceSession::step`].
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Enum)]
pub enum FfiSessionInput {
    TransportConnecting {
        transport: FfiTransport,
    },
    TransportConnected {
        transport: FfiTransport,
    },
    HandshakeVerified {
        transport: FfiTransport,
    },
    TransportDisconnected {
        transport: FfiTransport,
        status: u8,
    },
    ApplyPeq {
        band_count: u8,
    },
    SetSpatialAudio {
        enabled: bool,
        angle_override: Option<u8>,
    },
    BatteryUpdated {
        left: FfiBudBattery,
        right: FfiBudBattery,
        case_battery: Option<FfiBudBattery>,
    },
}

impl From<FfiSessionInput> for SessionInput {
    fn from(v: FfiSessionInput) -> Self {
        match v {
            FfiSessionInput::TransportConnecting { transport } => Self::TransportConnecting {
                transport: transport.into(),
            },
            FfiSessionInput::TransportConnected { transport } => Self::TransportConnected {
                transport: transport.into(),
            },
            FfiSessionInput::HandshakeVerified { transport } => Self::HandshakeVerified {
                transport: transport.into(),
            },
            FfiSessionInput::TransportDisconnected { transport, status } => {
                Self::TransportDisconnected {
                    transport: transport.into(),
                    status,
                }
            }
            FfiSessionInput::ApplyPeq { band_count } => Self::ApplyPeq { band_count },
            FfiSessionInput::SetSpatialAudio {
                enabled,
                angle_override,
            } => Self::SetSpatialAudio {
                enabled,
                angle_override,
            },
            FfiSessionInput::BatteryUpdated {
                left,
                right,
                case_battery,
            } => Self::BatteryUpdated {
                left: left.into(),
                right: right.into(),
                case: case_battery.map(Into::into),
            },
        }
    }
}

/// Effect emitted by [`DeviceSession`] to the platform shell.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum FfiSessionEffect {
    EmitPeqStep { step: FfiPeqStep },
    ConnectBleCandidate { candidate_index: u8 },
    SessionLost,
    EmitSpatialConfig { enabled: bool, angle_deg: u8 },
}

impl From<SessionEffect> for FfiSessionEffect {
    fn from(v: SessionEffect) -> Self {
        match v {
            SessionEffect::EmitPeqStep(step) => Self::EmitPeqStep { step: step.into() },
            SessionEffect::ConnectBleCandidate(candidate_index) => {
                Self::ConnectBleCandidate { candidate_index }
            }
            SessionEffect::SessionLost => Self::SessionLost,
            SessionEffect::EmitSpatialConfig { enabled, angle_deg } => {
                Self::EmitSpatialConfig { enabled, angle_deg }
            }
        }
    }
}

/// Result of composing and applying the 3-layer EQ stack to hardware.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct FfiApplyEqResult {
    pub composite: FfiCompositeEqResult,
    pub effects: Vec<FfiSessionEffect>,
}

/// Composed EQ result paired with the exact ordered wire frames (`0A 03` -> `0A 06` -> `0A 05`).
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct FfiApplyEqPackets {
    pub composite: FfiCompositeEqResult,
    pub frames: Vec<Vec<u8>>,
}

/// Decoded protocol event surfaced across FFI.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Enum)]
pub enum FfiProtocolEvent {
    Battery {
        left: FfiBudBattery,
        right: FfiBudBattery,
        case_battery: Option<FfiBudBattery>,
    },
    AncMode {
        mode: FfiAncMode,
    },
    AncCycleMask {
        enabled: bool,
        anc_on: bool,
        anc_off: bool,
        transparency: bool,
    },
    GainLevel {
        level: FfiGainLevel,
    },
    FirmwareVersion {
        version: String,
    },
    PeqReadBack {
        bytes: Vec<u8>,
    },
    Multipoint {
        enabled: bool,
    },
    PromptTones {
        enabled: bool,
        level: u8,
        language: u8,
    },
    Acknowledged,
    Notification {
        bytes: Vec<u8>,
    },
}

impl From<ProtocolEvent> for FfiProtocolEvent {
    fn from(v: ProtocolEvent) -> Self {
        match v {
            ProtocolEvent::Battery(BatterySnapshot { left, right, case }) => Self::Battery {
                left: left.into(),
                right: right.into(),
                case_battery: case.map(Into::into),
            },
            ProtocolEvent::AncMode(mode) => Self::AncMode { mode: mode.into() },
            ProtocolEvent::AncCycleMask(AncCycleMask {
                enabled,
                anc_on,
                anc_off,
                transparency,
            }) => Self::AncCycleMask {
                enabled,
                anc_on,
                anc_off,
                transparency,
            },
            ProtocolEvent::GainLevel(level) => Self::GainLevel {
                level: level.into(),
            },
            ProtocolEvent::FirmwareVersion(bytes) => Self::FirmwareVersion {
                version: String::from_utf8_lossy(&bytes).into_owned(),
            },
            ProtocolEvent::PeqReadBack(bytes) => Self::PeqReadBack { bytes },
            ProtocolEvent::Multipoint(enabled) => Self::Multipoint { enabled },
            ProtocolEvent::PromptTones(PromptToneState {
                enabled,
                level,
                language,
            }) => Self::PromptTones {
                enabled,
                level,
                language,
            },
            ProtocolEvent::Acknowledged => Self::Acknowledged,
            ProtocolEvent::Notification(bytes) => Self::Notification { bytes },
        }
    }
}

/// Decoded protocol event paired with any state-machine effects produced.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct FfiFrameOutcome {
    pub event: Option<FfiProtocolEvent>,
    pub effects: Vec<FfiSessionEffect>,
}

/// Thread-safe UniFFI handle around [`jericho_core::DeviceSession`].
#[derive(Debug, uniffi::Object)]
pub struct DeviceSession {
    inner: RwLock<CoreDeviceSession>,
}

#[uniffi::export]
impl DeviceSession {
    /// Construct a session for an explicitly chosen device profile.
    #[uniffi::constructor]
    pub fn new(profile: FfiDeviceProfile, ble_candidate_count: u8) -> Arc<Self> {
        Arc::new(Self {
            inner: RwLock::new(CoreDeviceSession::new(profile.into(), ble_candidate_count)),
        })
    }

    /// Construct a session by routing a discovered transport fingerprint.
    #[uniffi::constructor]
    pub fn new_from_fingerprint(
        fingerprint: FfiTransportFingerprint,
    ) -> Result<Arc<Self>, JerichoError> {
        let fp: TransportFingerprint = fingerprint.into();
        CoreDeviceSession::new_from_fingerprint(&fp)
            .map(|session| {
                Arc::new(Self {
                    inner: RwLock::new(session),
                })
            })
            .ok_or(JerichoError::UnknownFingerprint)
    }

    /// Active device profile.
    pub fn profile(&self) -> Result<FfiDeviceProfile, JerichoError> {
        let guard = self.inner.read().map_err(|_| JerichoError::LockPoisoned)?;
        Ok(guard.profile().into())
    }

    /// Immutable snapshot of the current session state.
    pub fn current_state(&self) -> Result<FfiSessionState, JerichoError> {
        let guard = self.inner.read().map_err(|_| JerichoError::LockPoisoned)?;
        Ok(guard.state().into())
    }

    /// Advance the verified state machine by one input event.
    pub fn step(&self, input: FfiSessionInput) -> Result<Vec<FfiSessionEffect>, JerichoError> {
        let mut guard = self.inner.write().map_err(|_| JerichoError::LockPoisoned)?;
        Ok(guard
            .step(input.into())
            .into_iter()
            .map(Into::into)
            .collect())
    }

    /// Decode an incoming raw frame and apply any resulting state transition.
    pub fn on_frame_received(&self, raw: Vec<u8>) -> Result<Vec<FfiSessionEffect>, JerichoError> {
        let mut guard = self.inner.write().map_err(|_| JerichoError::LockPoisoned)?;
        let (_event, effects) = guard.on_frame_received(&raw)?;
        Ok(effects.into_iter().map(Into::into).collect())
    }

    /// Decode an incoming raw frame, apply any state transition, and return both
    /// the decoded [`FfiProtocolEvent`] and emitted effects.
    pub fn decode_and_apply_frame(&self, raw: Vec<u8>) -> Result<FfiFrameOutcome, JerichoError> {
        let mut guard = self.inner.write().map_err(|_| JerichoError::LockPoisoned)?;
        let (event, effects) = guard.on_frame_received(&raw)?;
        Ok(FfiFrameOutcome {
            event: event.map(Into::into),
            effects: effects.into_iter().map(Into::into).collect(),
        })
    }

    /// Set, replace, or clear the active Layer 0 listener calibration.
    pub fn set_active_listener_calibration(
        &self,
        profile: Option<FfiListenerCalibrationProfile>,
    ) -> Result<FfiCompositeEqResult, JerichoError> {
        let mut guard = self.inner.write().map_err(|_| JerichoError::LockPoisoned)?;
        Ok(guard
            .compositor_mut()
            .set_active_listener_calibration(profile.map(Into::into))
            .into())
    }

    /// Clear the active Layer 0 listener calibration.
    pub fn revert_listener_calibration(&self) -> Result<FfiCompositeEqResult, JerichoError> {
        let mut guard = self.inner.write().map_err(|_| JerichoError::LockPoisoned)?;
        Ok(guard.compositor_mut().revert_listener_calibration().into())
    }

    /// Apply a relative Layer 1 PEQ delta and push the previous state onto the undo stack.
    pub fn apply_peq_delta(&self, delta: FfiPeqDelta) -> Result<FfiCompositeEqResult, JerichoError> {
        let mut guard = self.inner.write().map_err(|_| JerichoError::LockPoisoned)?;
        Ok(guard
            .compositor_mut()
            .apply_peq_delta(delta.into())
            .into())
    }

    /// Replace Layer 1 with an explicit profile (pushing previous state onto Undo).
    pub fn set_layer1_profile(
        &self,
        profile: FfiPeqProfile,
    ) -> Result<FfiCompositeEqResult, JerichoError> {
        let mut guard = self.inner.write().map_err(|_| JerichoError::LockPoisoned)?;
        Ok(guard
            .compositor_mut()
            .set_layer1_profile(profile.into())
            .into())
    }

    /// Reset Layer 1 and Layer 2 ISO 226 to completely flat (undoable).
    pub fn reset_eq_flat(&self) -> Result<FfiCompositeEqResult, JerichoError> {
        let mut guard = self.inner.write().map_err(|_| JerichoError::LockPoisoned)?;
        Ok(guard.compositor_mut().reset_flat().into())
    }

    /// Undo one Layer 1 PEQ step, returning `None` if the undo stack is empty.
    pub fn undo_peq_step(&self) -> Result<Option<FfiCompositeEqResult>, JerichoError> {
        let mut guard = self.inner.write().map_err(|_| JerichoError::LockPoisoned)?;
        Ok(guard.compositor_mut().undo_peq_step().map(Into::into))
    }

    /// Update Layer 2 ISO 226 equal-loudness compensation.
    pub fn set_iso226_compensation(
        &self,
        estimated_spl_db: f32,
        reference_spl_db: f32,
    ) -> Result<FfiCompositeEqResult, JerichoError> {
        let mut guard = self.inner.write().map_err(|_| JerichoError::LockPoisoned)?;
        Ok(guard
            .compositor_mut()
            .set_iso226_compensation(estimated_spl_db, reference_spl_db)
            .into())
    }

    /// Refit the 3-layer composite EQ to the device's verified hardware band cap
    /// and emit the ordered 3-step PEQ write pipeline (`0A 03` -> `0A 06` -> `0A 05`).
    pub fn apply_composite_eq(&self) -> Result<FfiApplyEqResult, JerichoError> {
        let mut guard = self.inner.write().map_err(|_| JerichoError::LockPoisoned)?;
        let (composite, effects) = guard.apply_composite_eq()?;
        Ok(FfiApplyEqResult {
            composite: composite.into(),
            effects: effects.into_iter().map(Into::into).collect(),
        })
    }

    /// Export a sanitized JSON trace for Protocol Lab diagnostics.
    pub fn export_sanitized_trace(&self) -> Result<String, JerichoError> {
        let guard = self.inner.read().map_err(|_| JerichoError::LockPoisoned)?;
        Ok(guard.export_sanitized_trace())
    }

    /// Encode a battery query frame for this session's active device profile.
    pub fn encode_query_battery(&self) -> Result<Vec<u8>, JerichoError> {
        let guard = self.inner.read().map_err(|_| JerichoError::LockPoisoned)?;
        let frame = match guard.profile() {
            DeviceProfile::SpaceTravel1 => GaiaV4RfcommCodec::new().encode_query_battery()?,
            DeviceProfile::SpaceTravel2 => Moondrop9EcaCodec::new().encode_query_battery()?,
            DeviceProfile::GoldenAges2 => GaiaV3BleCodec::new().encode_query_battery_with_case(),
            DeviceProfile::SpaceTravel2Rfcomm
            | DeviceProfile::Pudding
            | DeviceProfile::Edge
            | DeviceProfile::Evo2 => SpaceTravel2RfcommCodec::new().encode_query_battery()?,
        };
        Ok(frame)
    }

    /// Encode an ANC mode read frame for profiles with verified ANC read-back
    /// (`SpaceTravel2Rfcomm`, `Edge`, `GoldenAges2`, `Pudding`).
    pub fn encode_query_anc_mode(&self) -> Result<Vec<u8>, JerichoError> {
        let guard = self.inner.read().map_err(|_| JerichoError::LockPoisoned)?;
        let frame = match guard.profile() {
            DeviceProfile::GoldenAges2 => GaiaV3BleCodec::new().encode_query_anc_mode(),
            DeviceProfile::Pudding => SpaceTravel2RfcommCodec::new().encode_query_anc_v2_rfcomm()?,
            DeviceProfile::SpaceTravel2Rfcomm | DeviceProfile::Edge => {
                SpaceTravel2RfcommCodec::new().encode_query_anc()?
            }
            DeviceProfile::SpaceTravel1 | DeviceProfile::SpaceTravel2 | DeviceProfile::Evo2 => {
                return Err(
                    ProtocolError::unverified(jericho_core::constants::field::COMMAND_ID).into(),
                );
            }
        };
        Ok(frame)
    }

    /// Encode an ANC mode read frame (`10 03` on ST2/Edge RFCOMM, `40 03` on Pudding,
    /// `00 1D 10 03` on Golden Ages 2).
    pub fn encode_query_anc(&self) -> Result<Vec<u8>, JerichoError> {
        self.encode_query_anc_mode()
    }

    /// Encode an ANC mode write frame for this session's active device profile.
    pub fn encode_set_anc_mode(&self, mode: FfiAncMode) -> Result<Vec<u8>, JerichoError> {
        let guard = self.inner.read().map_err(|_| JerichoError::LockPoisoned)?;
        let core_mode: AncMode = mode.into();
        let frame = match guard.profile() {
            DeviceProfile::SpaceTravel1 => GaiaV4RfcommCodec::new().encode_set_anc_mode(core_mode)?,
            DeviceProfile::SpaceTravel2 => {
                Moondrop9EcaCodec::new().encode_set_anc_mode(core_mode)?
            }
            DeviceProfile::GoldenAges2 => GaiaV3BleCodec::new().encode_set_anc_mode(core_mode)?,
            DeviceProfile::Pudding => {
                SpaceTravel2RfcommCodec::new().encode_set_anc_v2_rfcomm(core_mode)?
            }
            DeviceProfile::SpaceTravel2Rfcomm | DeviceProfile::Edge => {
                SpaceTravel2RfcommCodec::new().encode_set_anc_mode(core_mode)?
            }
            DeviceProfile::Evo2 => {
                return Err(
                    ProtocolError::unverified(jericho_core::constants::field::COMMAND_ID).into(),
                );
            }
        };
        Ok(frame)
    }

    /// Refit the 3-layer composite EQ to the device's verified hardware band cap,
    /// advance the verified state machine, and encode the ordered 3-step wire
    /// frames (`0A 03 3F` -> `0A 06 <39|74 bytes>` -> `0A 05 00 <04|09>`).
    pub fn encode_apply_composite_eq(&self) -> Result<FfiApplyEqPackets, JerichoError> {
        let mut guard = self.inner.write().map_err(|_| JerichoError::LockPoisoned)?;
        let (composite, _effects) = guard.apply_composite_eq()?;
        let fitted = composite
            .fitted_hardware
            .as_ref()
            .ok_or_else(|| JerichoError::Protocol {
                detail: "no hardware fit available".to_owned(),
            })?;
        let frames = match guard.profile() {
            DeviceProfile::SpaceTravel1 => GaiaV4RfcommCodec::new().encode_apply_peq(fitted)?,
            DeviceProfile::SpaceTravel2 => Moondrop9EcaCodec::new().encode_apply_peq(fitted)?,
            DeviceProfile::GoldenAges2 => GaiaV3BleCodec::new().encode_apply_peq(fitted)?,
            DeviceProfile::SpaceTravel2Rfcomm | DeviceProfile::Edge => {
                SpaceTravel2RfcommCodec::new().encode_apply_peq(fitted)?
            }
            DeviceProfile::Pudding | DeviceProfile::Evo2 => {
                SpaceTravel2RfcommCodec::new().encode_apply_peq_10_band(fitted)?
            }
        };
        Ok(FfiApplyEqPackets {
            composite: composite.into(),
            frames,
        })
    }

    /// Encode a hardware gain write frame for this session's active device profile.
    pub fn encode_set_gain(&self, level: FfiGainLevel) -> Result<Vec<u8>, JerichoError> {
        let guard = self.inner.read().map_err(|_| JerichoError::LockPoisoned)?;
        let core_level: GainLevel = level.into();
        let frame = match guard.profile() {
            DeviceProfile::SpaceTravel1 => GaiaV4RfcommCodec::new().encode_set_gain(core_level)?,
            DeviceProfile::SpaceTravel2 => Moondrop9EcaCodec::new().encode_set_gain(core_level)?,
            DeviceProfile::GoldenAges2 => GaiaV3BleCodec::new().encode_set_gain(core_level)?,
            DeviceProfile::SpaceTravel2Rfcomm
            | DeviceProfile::Pudding
            | DeviceProfile::Edge
            | DeviceProfile::Evo2 => SpaceTravel2RfcommCodec::new().encode_set_gain(core_level)?,
        };
        Ok(frame)
    }

    /// Encode a hardware gain read frame (`1E 01`) for this session's active device profile.
    pub fn encode_query_gain(&self) -> Result<Vec<u8>, JerichoError> {
        let guard = self.inner.read().map_err(|_| JerichoError::LockPoisoned)?;
        let frame = match guard.profile() {
            DeviceProfile::SpaceTravel2Rfcomm
            | DeviceProfile::Pudding
            | DeviceProfile::Edge
            | DeviceProfile::Evo2 => SpaceTravel2RfcommCodec::new().encode_query_gain()?,
            DeviceProfile::GoldenAges2 => GaiaV3BleCodec::new().encode_query_gain(),
            DeviceProfile::SpaceTravel1 | DeviceProfile::SpaceTravel2 => {
                return Err(ProtocolError::unverified(jericho_core::constants::field::COMMAND_ID).into());
            }
        };
        Ok(frame)
    }

    /// Encode a firmware version read frame (`00 05`) for this session's active device profile.
    pub fn encode_query_firmware(&self) -> Result<Vec<u8>, JerichoError> {
        let guard = self.inner.read().map_err(|_| JerichoError::LockPoisoned)?;
        let frame = match guard.profile() {
            DeviceProfile::SpaceTravel2Rfcomm
            | DeviceProfile::Pudding
            | DeviceProfile::Edge
            | DeviceProfile::Evo2 => SpaceTravel2RfcommCodec::new().encode_query_firmware()?,
            DeviceProfile::GoldenAges2 => GaiaV3BleCodec::new().encode_query_firmware(),
            DeviceProfile::SpaceTravel1 | DeviceProfile::SpaceTravel2 => {
                return Err(ProtocolError::unverified(jericho_core::constants::field::COMMAND_ID).into());
            }
        };
        Ok(frame)
    }

    /// Encode a multipoint (dual-device) read frame (`28 01`) for this session's active device profile.
    pub fn encode_query_multipoint(&self) -> Result<Vec<u8>, JerichoError> {
        let guard = self.inner.read().map_err(|_| JerichoError::LockPoisoned)?;
        let frame = match guard.profile() {
            DeviceProfile::SpaceTravel2Rfcomm
            | DeviceProfile::Pudding
            | DeviceProfile::Edge
            | DeviceProfile::Evo2 => SpaceTravel2RfcommCodec::new().encode_query_multipoint()?,
            DeviceProfile::GoldenAges2 => GaiaV3BleCodec::new().encode_query_multipoint(),
            DeviceProfile::SpaceTravel1 | DeviceProfile::SpaceTravel2 => {
                return Err(
                    ProtocolError::unverified(jericho_core::constants::field::ST2_RF_MULTIPOINT)
                        .into(),
                );
            }
        };
        Ok(frame)
    }

    /// Encode a multipoint (dual-device) toggle write frame (`28 02 <00|01>`).
    pub fn encode_set_multipoint(&self, enabled: bool) -> Result<Vec<u8>, JerichoError> {
        let guard = self.inner.read().map_err(|_| JerichoError::LockPoisoned)?;
        let frame = match guard.profile() {
            DeviceProfile::SpaceTravel2Rfcomm
            | DeviceProfile::Pudding
            | DeviceProfile::Edge
            | DeviceProfile::Evo2 => {
                SpaceTravel2RfcommCodec::new().encode_set_multipoint(enabled)?
            }
            DeviceProfile::GoldenAges2 => GaiaV3BleCodec::new().encode_set_multipoint(enabled),
            DeviceProfile::SpaceTravel1 | DeviceProfile::SpaceTravel2 => {
                return Err(
                    ProtocolError::unverified(jericho_core::constants::field::ST2_RF_MULTIPOINT)
                        .into(),
                );
            }
        };
        Ok(frame)
    }

    /// Encode a GAIA `BASIC.GET_SUPPORTED_FEATURES` query (`00 1D 00 01`) for GAIA BLE profiles.
    pub fn encode_query_supported_features(&self) -> Result<Vec<u8>, JerichoError> {
        let guard = self.inner.read().map_err(|_| JerichoError::LockPoisoned)?;
        match guard.profile() {
            DeviceProfile::GoldenAges2 => {
                Ok(GaiaV3BleCodec::new().encode_query_supported_features())
            }
            DeviceProfile::SpaceTravel1
            | DeviceProfile::SpaceTravel2
            | DeviceProfile::SpaceTravel2Rfcomm
            | DeviceProfile::Pudding
            | DeviceProfile::Edge
            | DeviceProfile::Evo2 => {
                Err(ProtocolError::unverified(jericho_core::constants::field::COMMAND_ID).into())
            }
        }
    }

    /// Encode a Pudding indicator LED read (`FF 04 00 00 00 1D 26 01`).
    pub fn encode_query_led(&self) -> Result<Vec<u8>, JerichoError> {
        let guard = self.inner.read().map_err(|_| JerichoError::LockPoisoned)?;
        match guard.profile() {
            DeviceProfile::Pudding => Ok(SpaceTravel2RfcommCodec::new().encode_query_led_rfcomm()?),
            DeviceProfile::SpaceTravel1
            | DeviceProfile::SpaceTravel2
            | DeviceProfile::SpaceTravel2Rfcomm
            | DeviceProfile::GoldenAges2
            | DeviceProfile::Edge
            | DeviceProfile::Evo2 => {
                Err(ProtocolError::unverified(jericho_core::constants::field::COMMAND_ID).into())
            }
        }
    }

    /// Encode a Pudding indicator LED toggle (`FF 04 00 01 00 1D 26 02 <00|01>`).
    pub fn encode_set_led(&self, enabled: bool) -> Result<Vec<u8>, JerichoError> {
        let guard = self.inner.read().map_err(|_| JerichoError::LockPoisoned)?;
        match guard.profile() {
            DeviceProfile::Pudding => {
                Ok(SpaceTravel2RfcommCodec::new().encode_set_led_rfcomm(enabled)?)
            }
            DeviceProfile::SpaceTravel1
            | DeviceProfile::SpaceTravel2
            | DeviceProfile::SpaceTravel2Rfcomm
            | DeviceProfile::GoldenAges2
            | DeviceProfile::Edge
            | DeviceProfile::Evo2 => {
                Err(ProtocolError::unverified(jericho_core::constants::field::COMMAND_ID).into())
            }
        }
    }

    /// Encode an ANC button cycle mask read (`FF 04 00 00 00 1D 10 29`) for
    /// Space Travel 2 / Edge RFCOMM profiles.
    pub fn encode_query_anc_cycle(&self) -> Result<Vec<u8>, JerichoError> {
        let guard = self.inner.read().map_err(|_| JerichoError::LockPoisoned)?;
        match guard.profile() {
            DeviceProfile::SpaceTravel2Rfcomm | DeviceProfile::Edge => {
                Ok(SpaceTravel2RfcommCodec::new().encode_query_anc_cycle()?)
            }
            DeviceProfile::SpaceTravel1
            | DeviceProfile::SpaceTravel2
            | DeviceProfile::GoldenAges2
            | DeviceProfile::Pudding
            | DeviceProfile::Evo2 => {
                Err(ProtocolError::unverified(jericho_core::constants::field::COMMAND_ID).into())
            }
        }
    }

    /// Encode an ANC button cycle mask write
    /// (`FF 04 00 05 00 1D 10 2A 01 <anc_on> <anc_off> <transparency> 00`)
    /// for Space Travel 2 / Edge RFCOMM profiles.
    pub fn encode_set_anc_cycle(
        &self,
        anc_on: bool,
        anc_off: bool,
        transparency: bool,
    ) -> Result<Vec<u8>, JerichoError> {
        let guard = self.inner.read().map_err(|_| JerichoError::LockPoisoned)?;
        match guard.profile() {
            DeviceProfile::SpaceTravel2Rfcomm | DeviceProfile::Edge => {
                Ok(SpaceTravel2RfcommCodec::new()
                    .encode_set_anc_cycle(anc_on, anc_off, transparency)?)
            }
            DeviceProfile::SpaceTravel1
            | DeviceProfile::SpaceTravel2
            | DeviceProfile::GoldenAges2
            | DeviceProfile::Pudding
            | DeviceProfile::Evo2 => {
                Err(ProtocolError::unverified(jericho_core::constants::field::COMMAND_ID).into())
            }
        }
    }

    /// Encode a hardware prompt tones read (`FF 04 00 00 00 1D 1C 01`).
    pub fn encode_query_prompt_tones(&self) -> Result<Vec<u8>, JerichoError> {
        let guard = self.inner.read().map_err(|_| JerichoError::LockPoisoned)?;
        match guard.profile() {
            DeviceProfile::SpaceTravel2Rfcomm
            | DeviceProfile::Edge
            | DeviceProfile::Pudding
            | DeviceProfile::Evo2 => {
                Ok(SpaceTravel2RfcommCodec::new().encode_query_prompt_tones()?)
            }
            DeviceProfile::SpaceTravel1
            | DeviceProfile::SpaceTravel2
            | DeviceProfile::GoldenAges2 => {
                Err(ProtocolError::unverified(jericho_core::constants::field::COMMAND_ID).into())
            }
        }
    }

    /// Encode a hardware prompt tones write (`FF 04 00 03 00 1D 1C 02 <enabled> <level> 00`).
    pub fn encode_set_prompt_tones(
        &self,
        enabled: bool,
        level: u8,
    ) -> Result<Vec<u8>, JerichoError> {
        let guard = self.inner.read().map_err(|_| JerichoError::LockPoisoned)?;
        match guard.profile() {
            DeviceProfile::SpaceTravel2Rfcomm
            | DeviceProfile::Edge
            | DeviceProfile::Pudding
            | DeviceProfile::Evo2 => {
                Ok(SpaceTravel2RfcommCodec::new().encode_set_prompt_tones(enabled, level)?)
            }
            DeviceProfile::SpaceTravel1
            | DeviceProfile::SpaceTravel2
            | DeviceProfile::GoldenAges2 => {
                Err(ProtocolError::unverified(jericho_core::constants::field::COMMAND_ID).into())
            }
        }
    }

    /// Encode a connect-time hardware PEQ read-back query (`0A 05 00 04` for
    /// 5-band devices, `0A 05 00 09` for 10-band Pudding / EVO 2).
    pub fn encode_query_peq(&self) -> Result<Vec<u8>, JerichoError> {
        let guard = self.inner.read().map_err(|_| JerichoError::LockPoisoned)?;
        match guard.profile() {
            DeviceProfile::SpaceTravel2Rfcomm | DeviceProfile::Edge => {
                Ok(SpaceTravel2RfcommCodec::new().encode_query_peq()?)
            }
            DeviceProfile::Pudding | DeviceProfile::Evo2 => {
                Ok(SpaceTravel2RfcommCodec::new().encode_query_peq_10_band()?)
            }
            DeviceProfile::GoldenAges2 => Ok(GaiaV3BleCodec::new().encode_query_peq()),
            DeviceProfile::SpaceTravel1 | DeviceProfile::SpaceTravel2 => {
                Err(ProtocolError::unverified(jericho_core::constants::field::PEQ_PACKING).into())
            }
        }
    }

    /// Encode a GAIA push-notification subscription (`FF 04 00 01 00 1D 00 07 <feature_id>`).
    pub fn encode_subscribe_notification(&self, feature_id: u8) -> Result<Vec<u8>, JerichoError> {
        let guard = self.inner.read().map_err(|_| JerichoError::LockPoisoned)?;
        match guard.profile() {
            DeviceProfile::SpaceTravel2Rfcomm
            | DeviceProfile::Edge
            | DeviceProfile::Pudding
            | DeviceProfile::Evo2 => {
                Ok(SpaceTravel2RfcommCodec::new().encode_subscribe_notification(feature_id)?)
            }
            DeviceProfile::SpaceTravel1
            | DeviceProfile::SpaceTravel2
            | DeviceProfile::GoldenAges2 => {
                Err(ProtocolError::unverified(jericho_core::constants::field::COMMAND_ID).into())
            }
        }
    }
}

/// Unpack a verified 39-byte (5-band) or 74-byte (10-band) hardware PEQ
/// read-back payload (`0B 05`) into a structured [`FfiPeqProfile`].
#[uniffi::export]
pub fn unpack_peq_readback(raw_bytes: Vec<u8>) -> Result<FfiPeqProfile, JerichoError> {
    let profile = match raw_bytes.len() {
        jericho_core::constants::PEQ_PAYLOAD_LEN => jericho_core::unpack_peq_39_bytes(&raw_bytes)?,
        jericho_core::constants::PEQ_10_PAYLOAD_LEN => {
            jericho_core::unpack_peq_74_bytes(&raw_bytes)?
        }
        actual => {
            return Err(ProtocolError::InvalidPayloadLength {
                feature: jericho_core::constants::ST2_RF_FEATURE_PEQ_REPLY,
                command: jericho_core::constants::GAIA_CMD_PEQ_READ,
                expected: jericho_core::constants::PEQ_PAYLOAD_LEN,
                actual,
            }
            .into());
        }
    };
    Ok(profile.into())
}

/// Route a discovered service/SDP fingerprint to a [`FfiDeviceProfile`].
#[uniffi::export]
pub fn route_from_fingerprint(fingerprint: FfiTransportFingerprint) -> Option<FfiDeviceProfile> {
    let fp: TransportFingerprint = fingerprint.into();
    jericho_core::route_from_fingerprint(&fp).map(Into::into)
}

/// Fit N virtual PEQ layers onto at most `max_hardware_bands` peaking filters.
#[uniffi::export]
pub fn fit_composite_to_hardware_bands(
    virtual_layers: Vec<FfiPeqProfile>,
    max_hardware_bands: u8,
) -> FfiPeqProfile {
    let layers: Vec<PeqProfile> = virtual_layers.into_iter().map(Into::into).collect();
    jericho_core::fit_composite_to_hardware_bands(&layers, max_hardware_bands).into()
}

/// Synthesize a reusable Layer 0 listener calibration profile from quiz answers.
#[uniffi::export]
pub fn synthesize_listener_calibration(
    profile_id: String,
    listener_name: String,
    quiz_responses: FfiCalibrationQuizResult,
) -> FfiListenerCalibrationProfile {
    jericho_core::synthesize_listener_calibration(
        profile_id,
        listener_name,
        quiz_responses.into(),
    )
    .into()
}

/// Compute ISO 226:2023 equal-loudness compensation bands.
#[uniffi::export]
pub fn compute_iso226_compensation_bands(
    estimated_spl_db: f32,
    reference_spl_db: f32,
) -> Vec<FfiPeqBand> {
    jericho_core::compute_iso226_compensation_bands(estimated_spl_db, reference_spl_db)
        .into_iter()
        .map(Into::into)
        .collect()
}

/// Compute composite PEQ frequency response in dB at the requested frequencies.
#[uniffi::export]
pub fn compute_peq_response_db(profile: FfiPeqProfile, frequencies_hz: Vec<f64>) -> Vec<f64> {
    let core_profile: PeqProfile = profile.into();
    jericho_core::compute_peq_response_db(&core_profile, &frequencies_hz)
}

/// Parse an AutoEq `.txt` profile.
#[uniffi::export]
pub fn parse_autoeq_txt(raw_text: String) -> Result<FfiPeqProfile, JerichoError> {
    Ok(jericho_core::parse_autoeq_txt(&raw_text)?.into())
}

/// Serialize a PEQ profile to AutoEq `.txt` format.
#[uniffi::export]
pub fn serialize_autoeq_txt(profile: FfiPeqProfile) -> String {
    let core_profile: PeqProfile = profile.into();
    jericho_core::serialize_autoeq_txt(&core_profile)
}

/// Relay credentials safe to transmit to `jericho-syncd` (never exposes `enc_key`).
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct FfiRelayCredentials {
    pub vault_id: String,
    pub auth_token: String,
}

impl From<RelayCredentials> for FfiRelayCredentials {
    fn from(v: RelayCredentials) -> Self {
        Self {
            vault_id: v.vault_id,
            auth_token: v.auth_token,
        }
    }
}

/// Registered Multi-Agent Voice Bridge endpoint (`SPEC.md` §5.5).
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct FfiAgentEndpointConfig {
    pub agent_id: String,
    pub display_name: String,
    pub aliases: Vec<String>,
    pub call_endpoint: Option<String>,
    pub message_endpoint: Option<String>,
    pub call_earbud_pre_action: bool,
}

impl From<FfiAgentEndpointConfig> for AgentEndpointConfig {
    fn from(v: FfiAgentEndpointConfig) -> Self {
        Self {
            agent_id: v.agent_id,
            display_name: v.display_name,
            aliases: v.aliases,
            call_endpoint: v.call_endpoint,
            message_endpoint: v.message_endpoint,
            call_earbud_pre_action: v.call_earbud_pre_action,
        }
    }
}

/// Deterministic decision returned by [`route_voice_utterance`].
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Enum)]
pub enum FfiVoiceIntentDecision {
    SetAnc { mode: FfiAncMode },
    SetGameMode { enabled: bool },
    ReportBattery,
    SwitchPreset { preset_name: String },
    SwitchListener { listener_name: String },
    CalibrationOff,
    UndoEq,
    SavePresetAs { preset_name: String },
    CallAgent {
        agent_id: String,
        display_name: String,
        apply_pre_action: bool,
    },
    MessageAgent {
        agent_id: String,
        display_name: String,
        message: String,
    },
    Unrecognized { transcript: String },
}

impl From<VoiceIntentDecision> for FfiVoiceIntentDecision {
    fn from(v: VoiceIntentDecision) -> Self {
        match v {
            VoiceIntentDecision::SetAnc(mode) => Self::SetAnc { mode: mode.into() },
            VoiceIntentDecision::SetGameMode(enabled) => Self::SetGameMode { enabled },
            VoiceIntentDecision::ReportBattery => Self::ReportBattery,
            VoiceIntentDecision::SwitchPreset { preset_name } => Self::SwitchPreset { preset_name },
            VoiceIntentDecision::SwitchListener { listener_name } => {
                Self::SwitchListener { listener_name }
            }
            VoiceIntentDecision::CalibrationOff => Self::CalibrationOff,
            VoiceIntentDecision::UndoEq => Self::UndoEq,
            VoiceIntentDecision::SavePresetAs { preset_name } => Self::SavePresetAs { preset_name },
            VoiceIntentDecision::CallAgent {
                agent_id,
                display_name,
                apply_pre_action,
            } => Self::CallAgent {
                agent_id,
                display_name,
                apply_pre_action,
            },
            VoiceIntentDecision::MessageAgent {
                agent_id,
                display_name,
                message,
            } => Self::MessageAgent {
                agent_id,
                display_name,
                message,
            },
            VoiceIntentDecision::Unrecognized { transcript } => Self::Unrecognized { transcript },
        }
    }
}

/// Parse a spoken utterance into a hardware command or Multi-Agent Bridge intent.
#[uniffi::export]
pub fn route_voice_utterance(
    transcript: String,
    agents: Vec<FfiAgentEndpointConfig>,
    preset_names: Vec<String>,
) -> FfiVoiceIntentDecision {
    let core_agents: Vec<AgentEndpointConfig> = agents.into_iter().map(Into::into).collect();
    jericho_core::route_voice_utterance(&transcript, &core_agents, &preset_names).into()
}

/// Derive relay credentials (`vault_id` + `auth_token`, never `enc_key`) from a
/// 32-byte master sync key.
#[uniffi::export]
pub fn derive_relay_credentials(
    master_key_bytes: Vec<u8>,
) -> Result<FfiRelayCredentials, JerichoError> {
    Ok(jericho_core::derive_relay_credentials(&master_key_bytes)?.into())
}

/// Encrypt a JSON-encoded `SyncVaultSnapshot` using `HKDF-SHA256` +
/// `XChaCha20-Poly1305` with 4 KB padding and a caller-supplied 24-byte nonce.
#[uniffi::export]
pub fn encrypt_vault_snapshot_json(
    master_key_bytes: Vec<u8>,
    nonce_bytes: Vec<u8>,
    snapshot_json: String,
) -> Result<Vec<u8>, JerichoError> {
    Ok(jericho_core::vault::encrypt_vault_snapshot_json(
        &master_key_bytes,
        &nonce_bytes,
        &snapshot_json,
    )?)
}

/// Decrypt an authenticated `XChaCha20-Poly1305` vault blob back into a
/// JSON-encoded `SyncVaultSnapshot`.
#[uniffi::export]
pub fn decrypt_vault_snapshot_json(
    master_key_bytes: Vec<u8>,
    ciphertext: Vec<u8>,
) -> Result<String, JerichoError> {
    Ok(jericho_core::vault::decrypt_vault_snapshot_json(
        &master_key_bytes,
        &ciphertext,
    )?)
}

/// Deterministically CRDT-merge two JSON-encoded `SyncVaultSnapshot`s
/// (associative, commutative, idempotent per Verus `e2ee_crdt` proof).
#[uniffi::export]
pub fn merge_vault_snapshots_json(
    local_json: String,
    remote_json: String,
) -> Result<String, JerichoError> {
    Ok(jericho_core::vault::merge_vault_snapshots_json(
        &local_json,
        &remote_json,
    )?)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn linked_core_version_is_non_empty() {
        assert!(jericho_core_version_len() > 0);
        assert_eq!(jericho_core_version(), jericho_core::VERSION);
    }

    #[test]
    fn ffi_device_session_runs_verified_peq_pipeline_and_exports_trace() {
        let session = DeviceSession::new(FfiDeviceProfile::SpaceTravel1, 2);
        let effects = session
            .step(FfiSessionInput::HandshakeVerified {
                transport: FfiTransport::ClassicRfcomm,
            })
            .expect("step");
        assert!(effects.is_empty());

        let applied = session.apply_composite_eq().expect("SpaceTravel1 5-band PEQ");
        assert_eq!(
            applied.effects,
            vec![
                FfiSessionEffect::EmitPeqStep {
                    step: FfiPeqStep::ActivateCustomSlot
                },
                FfiSessionEffect::EmitPeqStep {
                    step: FfiPeqStep::WritePeqCurve
                },
                FfiSessionEffect::EmitPeqStep {
                    step: FfiPeqStep::ReadBackVerify
                },
            ]
        );

        let trace = session.export_sanitized_trace().expect("trace");
        assert!(trace.contains("moondrop_space_travel_1"));
        assert!(trace.contains("ActivateCustomSlot"));
    }

    #[test]
    fn ffi_autoeq_and_refitter_round_trip() {
        let raw = "Preamp: -2.0 dB\nFilter 1: ON PK Fc 100 Hz Gain 3.0 dB Q 1.0\n".to_owned();
        let parsed = parse_autoeq_txt(raw).expect("parse");
        assert_eq!(parsed.bands.len(), 1);
        let fitted = fit_composite_to_hardware_bands(vec![parsed.clone()], 5);
        assert!(fitted.bands.len() <= 5);
        let serialized = serialize_autoeq_txt(parsed);
        assert!(serialized.contains("Preamp: -2.0 dB"));
    }

    #[test]
    fn ffi_golden_ages_2_ble_session_encodes_peq_firmware_multipoint_and_anc() {
        let session = DeviceSession::new(FfiDeviceProfile::GoldenAges2, 1);
        assert_eq!(session.current_state().expect("state").peq_band_cap, 5);
        assert_eq!(
            session.encode_query_firmware().expect("fw"),
            vec![0x00, 0x1D, 0x00, 0x05]
        );
        assert_eq!(
            session.encode_query_anc_mode().expect("anc"),
            vec![0x00, 0x1D, 0x10, 0x03]
        );
        assert_eq!(
            session.encode_query_multipoint().expect("mp"),
            vec![0x00, 0x1D, 0x28, 0x01]
        );
        assert_eq!(
            session.encode_set_multipoint(true).expect("set mp"),
            vec![0x00, 0x1D, 0x28, 0x02, 0x01]
        );

        session
            .step(FfiSessionInput::HandshakeVerified {
                transport: FfiTransport::BleGatt,
            })
            .expect("verify ble");
        let packets = session.encode_apply_composite_eq().expect("ga2 5-band peq");
        assert_eq!(packets.frames.len(), 3);
        assert_eq!(packets.frames[0], vec![0x00, 0x1D, 0x0A, 0x03, 0x3F]);
        assert_eq!(packets.frames[1].len(), 43);
        assert_eq!(packets.frames[2], vec![0x00, 0x1D, 0x0A, 0x05, 0x00, 0x04]);

        let fw_outcome = session
            .decode_and_apply_frame(vec![0x00, 0x1D, 0x01, 0x05, 0x31, 0x2E, 0x32, 0x2E, 0x30])
            .expect("decode fw");
        assert_eq!(
            fw_outcome.event,
            Some(FfiProtocolEvent::FirmwareVersion {
                version: "1.2.0".to_owned(),
            })
        );
    }

    #[test]
    fn ffi_moondrop_evo_2_session_encodes_10_band_peq_and_rejects_anc() {
        let session = DeviceSession::new(FfiDeviceProfile::Evo2, 1);
        assert_eq!(session.current_state().expect("state").peq_band_cap, 10);
        assert!(session.encode_set_anc_mode(FfiAncMode::AncOn).is_err());
        assert!(session.encode_query_anc_mode().is_err());
        assert!(session.encode_query_anc().is_err());
        assert!(session.encode_query_led().is_err());
        assert_eq!(
            session.encode_query_firmware().expect("fw"),
            vec![0xFF, 0x04, 0x00, 0x00, 0x00, 0x1D, 0x00, 0x05]
        );
        assert_eq!(
            session.encode_query_multipoint().expect("mp"),
            vec![0xFF, 0x04, 0x00, 0x00, 0x00, 0x1D, 0x28, 0x01]
        );

        session
            .step(FfiSessionInput::HandshakeVerified {
                transport: FfiTransport::ClassicRfcomm,
            })
            .expect("verify rfcomm");
        let packets = session.encode_apply_composite_eq().expect("evo2 10-band peq");
        assert_eq!(packets.frames.len(), 3);
        assert_eq!(
            packets.frames[0],
            vec![0xFF, 0x04, 0x00, 0x01, 0x00, 0x1D, 0x0A, 0x03, 0x3F]
        );
        assert_eq!(packets.frames[1].len(), 8 + 74);
        assert_eq!(
            packets.frames[2],
            vec![0xFF, 0x04, 0x00, 0x02, 0x00, 0x1D, 0x0A, 0x05, 0x00, 0x09]
        );
    }

    #[test]
    fn ffi_st2_rfcomm_and_edge_encode_query_anc_and_decode_11_03_readback() {
        for profile in [FfiDeviceProfile::SpaceTravel2Rfcomm, FfiDeviceProfile::Edge] {
            let session = DeviceSession::new(profile, 1);
            let expected = vec![0xFF, 0x04, 0x00, 0x00, 0x00, 0x1D, 0x10, 0x03];
            assert_eq!(session.encode_query_anc().expect("query anc"), expected);
            assert_eq!(
                session.encode_query_anc_mode().expect("query anc mode"),
                expected
            );

            let tp_outcome = session
                .decode_and_apply_frame(vec![
                    0xFF, 0x04, 0x00, 0x04, 0x00, 0x1D, 0x11, 0x03, 0x02, 0x01, 0x00, 0x00,
                ])
                .expect("decode 11 03 transparency");
            assert_eq!(
                tp_outcome.event,
                Some(FfiProtocolEvent::AncMode {
                    mode: FfiAncMode::Transparency,
                })
            );

            assert!(
                session
                    .decode_and_apply_frame(vec![
                        0xFF, 0x04, 0x00, 0x04, 0x00, 0x1D, 0x11, 0x03, 0x04, 0x01, 0x00, 0x00,
                    ])
                    .is_err()
            );
            assert!(
                session
                    .decode_and_apply_frame(vec![
                        0xFF, 0x04, 0x00, 0x02, 0x00, 0x1D, 0x11, 0x03, 0x02, 0x01,
                    ])
                    .is_err()
            );
        }
    }

    #[test]
    fn ffi_st2_rfcomm_full_parity_anc_cycle_prompt_tones_peq_query_and_subscriptions() {
        let session = DeviceSession::new(FfiDeviceProfile::SpaceTravel2Rfcomm, 1);

        // 1. ANC Button Cycle Mask (`10 29` / `10 2A` <-> `11 29` / `11 2A`).
        assert_eq!(
            session.encode_query_anc_cycle().expect("query anc cycle"),
            vec![0xFF, 0x04, 0x00, 0x00, 0x00, 0x1D, 0x10, 0x29]
        );
        assert_eq!(
            session
                .encode_set_anc_cycle(true, false, true)
                .expect("set anc cycle"),
            vec![
                0xFF, 0x04, 0x00, 0x05, 0x00, 0x1D, 0x10, 0x2A, 0x01, 0x01, 0x00, 0x01, 0x00
            ]
        );
        let cycle_rx = session
            .decode_and_apply_frame(vec![
                0xFF, 0x04, 0x00, 0x05, 0x00, 0x1D, 0x11, 0x29, 0x01, 0x01, 0x00, 0x01, 0x00,
            ])
            .expect("decode 11 29");
        assert_eq!(
            cycle_rx.event,
            Some(FfiProtocolEvent::AncCycleMask {
                enabled: true,
                anc_on: true,
                anc_off: false,
                transparency: true,
            })
        );
        let cycle_echo = session
            .decode_and_apply_frame(vec![
                0xFF, 0x04, 0x00, 0x05, 0x00, 0x1D, 0x11, 0x2A, 0x01, 0x01, 0x01, 0x01, 0x00,
            ])
            .expect("decode 11 2A");
        assert_eq!(
            cycle_echo.event,
            Some(FfiProtocolEvent::AncCycleMask {
                enabled: true,
                anc_on: true,
                anc_off: true,
                transparency: true,
            })
        );

        // 2. Hardware Prompt Tones (`1C 01` / `1C 02` <-> `1D 01` / `1D 02`).
        assert_eq!(
            session
                .encode_query_prompt_tones()
                .expect("query prompt tones"),
            vec![0xFF, 0x04, 0x00, 0x00, 0x00, 0x1D, 0x1C, 0x01]
        );
        assert_eq!(
            session
                .encode_set_prompt_tones(false, 0)
                .expect("set prompt tones off"),
            vec![0xFF, 0x04, 0x00, 0x03, 0x00, 0x1D, 0x1C, 0x02, 0x00, 0x00, 0x00]
        );
        assert_eq!(
            session
                .encode_set_prompt_tones(true, 0)
                .expect("set prompt tones on"),
            vec![0xFF, 0x04, 0x00, 0x03, 0x00, 0x1D, 0x1C, 0x02, 0x01, 0x00, 0x00]
        );
        let tones_rx = session
            .decode_and_apply_frame(vec![
                0xFF, 0x04, 0x00, 0x03, 0x00, 0x1D, 0x1D, 0x01, 0x01, 0x00, 0x00,
            ])
            .expect("decode 1D 01");
        assert_eq!(
            tones_rx.event,
            Some(FfiProtocolEvent::PromptTones {
                enabled: true,
                level: 0,
                language: 0,
            })
        );
        let tones_ack = session
            .decode_and_apply_frame(vec![0xFF, 0x04, 0x00, 0x01, 0x00, 0x1D, 0x1D, 0x02, 0x00])
            .expect("decode 1D 02");
        assert_eq!(tones_ack.event, Some(FfiProtocolEvent::Acknowledged));

        // 3. Connect-time PEQ readback (`0A 05 00 04`) + unpack helper.
        assert_eq!(
            session.encode_query_peq().expect("query peq"),
            vec![0xFF, 0x04, 0x00, 0x02, 0x00, 0x1D, 0x0A, 0x05, 0x00, 0x04]
        );
        let raw_peq = vec![
            0x00, 0x04, 0xFF, 0x46, 0x00, 0x3C, 0x04, 0xCC, 0x00, 0x00, 0xB4, 0x05, 0xDC, 0x09,
            0x99, 0x00, 0xFF, 0xA6, 0x1B, 0x58, 0x0E, 0x66, 0x00, 0x00, 0x5A, 0x0D, 0xE8, 0x0B,
            0x4F, 0x00, 0x00, 0x00, 0x4E, 0x20, 0x0B, 0x4F, 0x00, 0x00, 0x00,
        ];
        let unpacked = unpack_peq_readback(raw_peq).expect("unpack 39B PEQ");
        assert_eq!(unpacked.bands.len(), 5);
        assert_eq!(unpacked.bands[0].freq_hz, 60);
        assert!(unpack_peq_readback(vec![0u8; 12]).is_err());

        // 4. Push notification subscription (`00 07 <feat>` -> `01 07` ACK).
        for feat in [0x08u8, 0x0D, 0x0E, 0x0F, 0x14] {
            assert_eq!(
                session
                    .encode_subscribe_notification(feat)
                    .expect("subscribe notification"),
                vec![0xFF, 0x04, 0x00, 0x01, 0x00, 0x1D, 0x00, 0x07, feat]
            );
        }
        let sub_ack = session
            .decode_and_apply_frame(vec![0xFF, 0x04, 0x00, 0x00, 0x00, 0x1D, 0x01, 0x07])
            .expect("decode 01 07");
        assert_eq!(sub_ack.event, Some(FfiProtocolEvent::Acknowledged));
        assert!(
            session
                .decode_and_apply_frame(vec![0xFF, 0x04, 0x00, 0x01, 0x00, 0x1D, 0x01, 0x07, 0x00])
                .is_err()
        );
    }
}
