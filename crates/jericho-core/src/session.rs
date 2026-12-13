//! Sans-I/O `DeviceSession` state machine (`SPEC.md` §2.5, §4; `AGENTS.md` §3).
//!
//! This module is the runtime twin of the frozen Verus contract in
//! `crates/jericho-core/verus/device_session/spec.rs`.
//!
//! All transitions are pure, synchronous, and deterministic:
//! `(SessionState, SessionInput) -> (SessionState, Vec<SessionEffect>)`.
//! No sockets, clocks, or RNG are touched here.
//!
//! # Verified Invariants (`verus/device_session/`)
//!
//! 1. **PEQ Write Ordering (`AGENTS.md` §3.1, `SPEC.md` §2.5.1):** whenever
//!    [`PeqStep::WritePeqCurve`] (`0A 06`) is emitted, it is immediately
//!    preceded by [`PeqStep::ActivateCustomSlot`] (`0A 03`) and immediately
//!    followed by [`PeqStep::ReadBackVerify`] (`0A 05`). Unverified sessions
//!    or profiles with an unverified PEQ cap emit zero PEQ steps.
//! 2. **Dual-MAC Session Isolation (`AGENTS.md` §3.3, `SPEC.md` §2.5.3):** a
//!    disconnect on the secondary transport never tears down an active,
//!    verified primary control session and never emits
//!    [`SessionEffect::SessionLost`].
//! 3. **Stale LE Address Self-Healing (`SPEC.md` §2.5.4):** a clean BLE
//!    disconnect (`status == 0`) before handshake verification rotates
//!    `active_ble_candidate` modulo `ble_candidate_count` (when `> 1`) and
//!    emits [`SessionEffect::ConnectBleCandidate`].
//! 4. **Spatial Audio Head-Tracking Default (`SPEC.md` §2.5.5):** enabling
//!    spatial audio without an explicit angle override sets
//!    `head_tracking_angle_deg` to `30` (never `0`).
//! 5. **Single-Bud Battery Sentinel Preservation (`SPEC.md` §2.5.2):**
//!    [`BudBattery::InCase`] and [`BudBattery::Unknown`] are stored verbatim
//!    and never coerced to `BudBattery::Percentage(0)`.

use serde::{Deserialize, Serialize};

use crate::codec::{
    BatterySnapshot, BudBattery, GaiaAncPath, GaiaV3BleCodec, GaiaV4RfcommCodec,
    Moondrop9EcaCodec, ProtocolCodec, ProtocolEvent, SpaceTravel2RfcommCodec,
};
use crate::constants;
use crate::eq::{CompositeEqResult, EqCompositor};
use crate::error::ProtocolError;
use crate::fit::MAX_FIT_BANDS;
use crate::profiles::{DeviceProfile, Transport};

/// Default head-tracking angle when spatial audio is enabled without override
/// (`SPEC.md` §2.5.5).
pub const DEFAULT_SPATIAL_HEAD_TRACKING_DEG: u8 = 30;

/// Maximum legal head-tracking angle in degrees.
pub const MAX_HEAD_TRACKING_DEG: u8 = 90;

/// Lifecycle state of a single Bluetooth transport link.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
pub enum LinkState {
    /// No active connection.
    Disconnected,
    /// Dialing / establishing transport.
    Connecting,
    /// Transport connected, but service discovery / handshake not yet verified.
    ConnectedUnverified,
    /// Service discovery / handshake succeeded; control path is active.
    Verified,
}

impl LinkState {
    /// True iff the link is in a pre-handshake state (`Connecting` or
    /// `ConnectedUnverified`).
    #[must_use]
    pub const fn is_pre_handshake(self) -> bool {
        matches!(self, Self::Connecting | Self::ConnectedUnverified)
    }
}

/// Ordered steps of the hardware PEQ write pipeline (`PROTOCOL_VECTORS.md` §4.1).
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
pub enum PeqStep {
    /// `0A 03` — activate the Custom EQ preset slot before writing curve bytes.
    ActivateCustomSlot,
    /// `0A 06` — write the hardware PEQ curve payload (ACK-less).
    WritePeqCurve,
    /// `0A 05` — read back the hardware PEQ curve to verify persistence.
    ReadBackVerify,
}

impl PeqStep {
    /// Verified `(feature_id, command_id)` opcode pair for this step.
    #[must_use]
    pub const fn opcode_pair(self) -> (u8, u8) {
        match self {
            Self::ActivateCustomSlot => (
                constants::GAIA_FEATURE_PEQ,
                constants::GAIA_CMD_PEQ_ACTIVATE_CUSTOM_SLOT,
            ),
            Self::WritePeqCurve => (constants::GAIA_FEATURE_PEQ, constants::GAIA_CMD_PEQ_WRITE),
            Self::ReadBackVerify => (constants::GAIA_FEATURE_PEQ, constants::GAIA_CMD_PEQ_READ),
        }
    }
}

/// Pure sans-I/O session state (runtime twin of `verus/device_session/spec.rs`).
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct SessionState {
    /// Primary control transport for this device profile.
    pub primary_transport: Transport,
    /// Lifecycle state of the Classic RFCOMM transport.
    pub classic_state: LinkState,
    /// Lifecycle state of the BLE GATT transport.
    pub ble_state: LinkState,
    /// Number of candidate BLE addresses known for this device (`>= 1`).
    pub ble_candidate_count: u8,
    /// Index of the currently selected BLE candidate (`< ble_candidate_count`).
    pub active_ble_candidate: u8,
    /// Verified hardware PEQ band cap (`0` means unverified / fail-closed).
    pub peq_band_cap: u8,
    /// Whether spatial audio is currently enabled.
    pub spatial_audio_enabled: bool,
    /// Head-tracking angle in degrees (`0..=90`, default `30` when enabled).
    pub head_tracking_angle_deg: u8,
    /// Last reported left earbud battery state.
    pub left_battery: BudBattery,
    /// Last reported right earbud battery state.
    pub right_battery: BudBattery,
    /// Last reported charging case battery state (`None` when hardware omits it).
    pub case_battery: Option<BudBattery>,
}

/// Pure sans-I/O inputs fed into [`SessionState::step`].
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub enum SessionInput {
    /// Platform started connecting on `transport`.
    TransportConnecting {
        /// Transport being dialed.
        transport: Transport,
    },
    /// Platform established raw link on `transport` (pre-handshake).
    TransportConnected {
        /// Transport that connected.
        transport: Transport,
    },
    /// Handshake / service discovery succeeded on `transport`.
    HandshakeVerified {
        /// Transport whose handshake succeeded.
        transport: Transport,
    },
    /// Platform observed a disconnect on `transport` with HCI/GATT `status`.
    TransportDisconnected {
        /// Transport that disconnected.
        transport: Transport,
        /// Transport disconnect status (`0` = clean disconnect).
        status: u8,
    },
    /// Request to emit a hardware PEQ write for a fitted curve of `band_count` bands.
    ApplyPeq {
        /// Number of bands in the fitted curve.
        band_count: u8,
    },
    /// Toggle spatial audio with an optional explicit head-tracking angle override.
    SetSpatialAudio {
        /// Target enabled state.
        enabled: bool,
        /// Optional explicit angle in degrees (clamped to `0..=90`); `None` uses `30`.
        angle_override: Option<u8>,
    },
    /// Decoded battery telemetry update.
    BatteryUpdated {
        /// Left bud reading.
        left: BudBattery,
        /// Right bud reading.
        right: BudBattery,
        /// Case reading, when reported.
        case: Option<BudBattery>,
    },
}

/// Pure sans-I/O effects emitted to the platform shell.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
pub enum SessionEffect {
    /// Emit one ordered step of the hardware PEQ write pipeline.
    EmitPeqStep(PeqStep),
    /// Ask the platform BLE shell to dial the candidate address at this index.
    ConnectBleCandidate(u8),
    /// Notify the platform shell that the primary control session was lost.
    SessionLost,
    /// Emit a spatial-audio configuration update with `(enabled, angle_deg)`.
    EmitSpatialConfig {
        /// Target enabled state.
        enabled: bool,
        /// Head-tracking angle in degrees.
        angle_deg: u8,
    },
}

/// Discovered service/SDP fingerprint used to route a device without relying
/// on advertised device name alone (`SPEC.md` §2.3).
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct TransportFingerprint {
    /// Discovered BLE GATT service UUID strings (case-insensitive).
    pub ble_service_uuids: Vec<String>,
    /// Whether Classic RFCOMM Channel 16 (Qualcomm GAIA V4) was discovered.
    pub has_gaia_rfcomm_channel_16: bool,
    /// Number of known BLE MAC candidates for stale-LE self-healing (`>= 1`).
    pub ble_candidate_count: u8,
}

impl SessionState {
    /// Construct a well-formed initial session state for `profile`.
    ///
    /// `ble_candidate_count` is clamped to at least `1`, and `peq_band_cap` is
    /// capped at [`MAX_FIT_BANDS`] (`0` when the profile's PEQ band count is
    /// still unverified).
    #[must_use]
    pub fn new(profile: DeviceProfile, ble_candidate_count: u8) -> Self {
        let cap = profile
            .peq_band_cap_capped()
            .unwrap_or(0);
        Self {
            primary_transport: profile.transport(),
            classic_state: LinkState::Disconnected,
            ble_state: LinkState::Disconnected,
            ble_candidate_count: ble_candidate_count.max(1),
            active_ble_candidate: 0,
            peq_band_cap: cap,
            spatial_audio_enabled: false,
            head_tracking_angle_deg: 0,
            left_battery: BudBattery::Unknown,
            right_battery: BudBattery::Unknown,
            case_battery: None,
        }
    }

    /// Runtime check of the frozen `session_wf` invariant.
    #[must_use]
    pub const fn is_well_formed(&self) -> bool {
        self.ble_candidate_count >= 1
            && self.active_ble_candidate < self.ble_candidate_count
            && (self.peq_band_cap as usize) <= MAX_FIT_BANDS
            && self.head_tracking_angle_deg <= MAX_HEAD_TRACKING_DEG
            && (self.spatial_audio_enabled || self.head_tracking_angle_deg == 0)
    }

    /// Link state of the primary control transport.
    #[must_use]
    pub const fn primary_link(&self) -> LinkState {
        match self.primary_transport {
            Transport::ClassicRfcomm => self.classic_state,
            Transport::BleGatt => self.ble_state,
        }
    }

    /// Link state of the secondary transport.
    #[must_use]
    pub const fn secondary_link(&self) -> LinkState {
        match self.primary_transport {
            Transport::ClassicRfcomm => self.ble_state,
            Transport::BleGatt => self.classic_state,
        }
    }

    /// True iff the primary control transport has completed handshake verification.
    #[must_use]
    pub const fn primary_verified(&self) -> bool {
        matches!(self.primary_link(), LinkState::Verified)
    }

    /// Current battery snapshot.
    #[must_use]
    pub const fn battery_snapshot(&self) -> BatterySnapshot {
        BatterySnapshot {
            left: self.left_battery,
            right: self.right_battery,
            case: self.case_battery,
        }
    }

    /// Pure deterministic transition `(self, input) -> (next_state, effects)`.
    ///
    /// Runtime twin of `DeviceSessionSpec::step` in
    /// `crates/jericho-core/verus/device_session/spec.rs`.
    #[must_use]
    pub fn step(mut self, input: SessionInput) -> (Self, Vec<SessionEffect>) {
        match input {
            SessionInput::TransportConnecting { transport } => {
                self.set_link_state(transport, LinkState::Connecting);
                (self, Vec::new())
            }
            SessionInput::TransportConnected { transport } => {
                self.set_link_state(transport, LinkState::ConnectedUnverified);
                (self, Vec::new())
            }
            SessionInput::HandshakeVerified { transport } => {
                self.set_link_state(transport, LinkState::Verified);
                (self, Vec::new())
            }
            SessionInput::TransportDisconnected { transport, status } => {
                let was_primary_verified = self.primary_verified();
                let is_primary = transport == self.primary_transport;
                let ble_was_pre_handshake = self.ble_state.is_pre_handshake();
                let mut effects = Vec::new();

                if transport == Transport::BleGatt
                    && status == 0
                    && ble_was_pre_handshake
                    && self.ble_candidate_count > 1
                {
                    let next_candidate =
                        rotate_candidate(self.active_ble_candidate, self.ble_candidate_count);
                    self.active_ble_candidate = next_candidate;
                    self.ble_state = LinkState::Connecting;
                    effects.push(SessionEffect::ConnectBleCandidate(next_candidate));
                } else {
                    self.set_link_state(transport, LinkState::Disconnected);
                    if is_primary && was_primary_verified {
                        effects.push(SessionEffect::SessionLost);
                    }
                }
                (self, effects)
            }
            SessionInput::ApplyPeq { band_count } => {
                let mut effects = Vec::new();
                if self.primary_verified()
                    && self.peq_band_cap > 0
                    && band_count <= self.peq_band_cap
                {
                    effects.push(SessionEffect::EmitPeqStep(PeqStep::ActivateCustomSlot));
                    effects.push(SessionEffect::EmitPeqStep(PeqStep::WritePeqCurve));
                    effects.push(SessionEffect::EmitPeqStep(PeqStep::ReadBackVerify));
                }
                (self, effects)
            }
            SessionInput::SetSpatialAudio {
                enabled,
                angle_override,
            } => {
                let angle = if enabled {
                    angle_override.map_or(
                        DEFAULT_SPATIAL_HEAD_TRACKING_DEG,
                        clamp_head_tracking_angle,
                    )
                } else {
                    0
                };
                self.spatial_audio_enabled = enabled;
                self.head_tracking_angle_deg = angle;
                let effects = vec![SessionEffect::EmitSpatialConfig {
                    enabled,
                    angle_deg: angle,
                }];
                (self, effects)
            }
            SessionInput::BatteryUpdated { left, right, case } => {
                self.left_battery = left;
                self.right_battery = right;
                self.case_battery = case;
                (self, Vec::new())
            }
        }
    }

    fn set_link_state(&mut self, transport: Transport, link: LinkState) {
        match transport {
            Transport::ClassicRfcomm => self.classic_state = link,
            Transport::BleGatt => self.ble_state = link,
        }
    }
}

/// Rotate BLE candidate index modulo `count`.
#[must_use]
const fn rotate_candidate(current: u8, count: u8) -> u8 {
    let next_u16 = (current as u16) + 1;
    if next_u16 < (count as u16) {
        next_u16 as u8
    } else {
        0
    }
}

/// Clamp a head-tracking angle override into `[0, 90]`.
#[must_use]
pub const fn clamp_head_tracking_angle(angle: u8) -> u8 {
    if angle > MAX_HEAD_TRACKING_DEG {
        MAX_HEAD_TRACKING_DEG
    } else {
        angle
    }
}

impl DeviceProfile {
    /// Verified hardware PEQ band cap clamped to [`MAX_FIT_BANDS`].
    #[must_use]
    pub const fn peq_band_cap_capped(self) -> Option<u8> {
        match self.peq_band_count() {
            Some(cap) if (cap as usize) <= MAX_FIT_BANDS => Some(cap),
            Some(_) => Some(MAX_FIT_BANDS as u8),
            None => None,
        }
    }
}

/// Route a discovered service/SDP fingerprint to a [`DeviceProfile`] without
/// ever relying on advertised device name (`SPEC.md` §2.3).
///
/// [`DeviceProfile::SpaceTravel2Rfcomm`] is never returned here because
/// generic SPP discovery is ambiguous; callers must construct it explicitly
/// via [`DeviceSession::new`].
#[must_use]
pub fn route_from_fingerprint(fingerprint: &TransportFingerprint) -> Option<DeviceProfile> {
    if fingerprint.has_gaia_rfcomm_channel_16 {
        return Some(DeviceProfile::SpaceTravel1);
    }
    let has_9eca = fingerprint.ble_service_uuids.iter().any(|uuid| {
        uuid.to_ascii_uppercase()
            .starts_with(constants::MOONDROP_SERVICE_PREFIX)
    });
    if has_9eca {
        return Some(DeviceProfile::SpaceTravel2);
    }
    None
}

/// High-level sans-I/O device session combining [`DeviceProfile`],
/// [`SessionState`], and the 3-layer [`EqCompositor`].
#[derive(Debug, Clone)]
pub struct DeviceSession {
    profile: DeviceProfile,
    state: SessionState,
    compositor: EqCompositor,
    trace: Vec<TraceEntry>,
}

/// Sanitized protocol-lab trace entry (never carries raw MACs or secrets).
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct TraceEntry {
    /// Monotonic sequence index within this session.
    pub seq: u64,
    /// Direction or origin (`"input"`, `"effect"`, `"rx_event"`, `"rx_error"`).
    pub kind: String,
    /// Human-readable sanitized summary.
    pub detail: String,
}

/// Maximum number of trace entries retained in memory.
const MAX_TRACE_ENTRIES: usize = 256;

impl DeviceSession {
    /// Create a session for an explicitly chosen [`DeviceProfile`].
    #[must_use]
    pub fn new(profile: DeviceProfile, ble_candidate_count: u8) -> Self {
        Self {
            profile,
            state: SessionState::new(profile, ble_candidate_count),
            compositor: EqCompositor::new(),
            trace: Vec::new(),
        }
    }

    /// Create a session by routing a discovered [`TransportFingerprint`].
    ///
    /// Returns `None` when no verified service/SDP fingerprint matches.
    #[must_use]
    pub fn new_from_fingerprint(fingerprint: &TransportFingerprint) -> Option<Self> {
        let profile = route_from_fingerprint(fingerprint)?;
        Some(Self::new(profile, fingerprint.ble_candidate_count))
    }

    /// Active device profile.
    #[must_use]
    pub const fn profile(&self) -> DeviceProfile {
        self.profile
    }

    /// Current immutable session state snapshot.
    #[must_use]
    pub const fn state(&self) -> &SessionState {
        &self.state
    }

    /// Shared reference to the 3-layer EQ compositor.
    #[must_use]
    pub const fn compositor(&self) -> &EqCompositor {
        &self.compositor
    }

    /// Mutable reference to the 3-layer EQ compositor.
    pub fn compositor_mut(&mut self) -> &mut EqCompositor {
        &mut self.compositor
    }

    /// Advance the verified state machine by one [`SessionInput`].
    pub fn step(&mut self, input: SessionInput) -> Vec<SessionEffect> {
        self.push_trace("input", format!("{input:?}"));
        let (next, effects) = self.state.clone().step(input);
        self.state = next;
        for effect in &effects {
            self.push_trace("effect", format!("{effect:?}"));
        }
        effects
    }

    /// Export a sanitized JSON trace for Protocol Lab diagnostics (`SPEC.md` §4, §5.9).
    ///
    /// Contains only the device profile fingerprint, current session state, and
    /// bounded trace entries; never includes raw Bluetooth MAC addresses or keys.
    #[must_use]
    pub fn export_sanitized_trace(&self) -> String {
        serde_json::json!({
            "version": crate::VERSION,
            "profile": self.profile.fingerprint_json(),
            "state": self.state,
            "trace": self.trace,
        })
        .to_string()
    }

    fn push_trace(&mut self, kind: &str, detail: String) {
        if self.trace.len() >= MAX_TRACE_ENTRIES {
            let _ = self.trace.remove(0);
        }
        let seq = self
            .trace
            .last()
            .map_or(0, |last| last.seq.saturating_add(1));
        self.trace.push(TraceEntry {
            seq,
            kind: kind.to_owned(),
            detail,
        });
    }

    /// Compose the 3-layer EQ stack, refit it to the profile's verified
    /// hardware band cap, and advance the session to emit the ordered 3-step
    /// PEQ write pipeline (`0A 03` -> `0A 06` -> `0A 05`).
    ///
    /// # Errors
    ///
    /// Returns [`ProtocolError::UnverifiedProtocolField`] when the device
    /// profile has no verified hardware PEQ band cap.
    pub fn apply_composite_eq(
        &mut self,
    ) -> Result<(CompositeEqResult, Vec<SessionEffect>), ProtocolError> {
        let cap = self
            .profile
            .peq_band_cap_capped()
            .ok_or_else(|| ProtocolError::unverified(constants::field::PEQ_PACKING))?;
        let composed = self.compositor.set_hardware_band_limit(Some(cap));
        let band_count = composed
            .fitted_hardware
            .as_ref()
            .map_or(0, crate::peq::PeqProfile::band_count);
        let effects = self.step(SessionInput::ApplyPeq { band_count });
        Ok((composed, effects))
    }

    /// Decode an incoming raw frame using the profile's verified codec and
    /// apply any resulting state transition (such as battery updates).
    ///
    /// # Errors
    ///
    /// Propagates any [`ProtocolError`] returned by the profile's codec.
    pub fn on_frame_received(
        &mut self,
        raw: &[u8],
    ) -> Result<(Option<ProtocolEvent>, Vec<SessionEffect>), ProtocolError> {
        let event = match self.profile {
            DeviceProfile::SpaceTravel1 => GaiaV4RfcommCodec::new().decode_frame(raw),
            DeviceProfile::SpaceTravel2 => Moondrop9EcaCodec::new().decode_frame(raw),
            DeviceProfile::GoldenAges2 => GaiaV3BleCodec::new().decode_frame(raw),
            DeviceProfile::Pudding => {
                GaiaV3BleCodec::with_anc_path(GaiaAncPath::AncV2).decode_frame(raw)
            }
            DeviceProfile::SpaceTravel2Rfcomm => {
                SpaceTravel2RfcommCodec::new().decode_frame(raw)
            }
        };

        let event = match event {
            Ok(ev) => {
                if let Some(ref parsed) = ev {
                    self.push_trace("rx_event", format!("{parsed:?}"));
                }
                ev
            }
            Err(err) => {
                self.push_trace("rx_error", err.to_string());
                return Err(err);
            }
        };

        let effects = match &event {
            Some(ProtocolEvent::Battery(snapshot)) => self.step(SessionInput::BatteryUpdated {
                left: snapshot.left,
                right: snapshot.right,
                case: snapshot.case,
            }),
            _ => Vec::new(),
        };

        Ok((event, effects))
    }
}

#[cfg(test)]
mod tests {
    use proptest::prelude::*;

    use super::*;

    fn arb_transport() -> impl Strategy<Value = Transport> {
        prop_oneof![Just(Transport::ClassicRfcomm), Just(Transport::BleGatt)]
    }

    fn arb_link_state() -> impl Strategy<Value = LinkState> {
        prop_oneof![
            Just(LinkState::Disconnected),
            Just(LinkState::Connecting),
            Just(LinkState::ConnectedUnverified),
            Just(LinkState::Verified),
        ]
    }

    fn arb_battery() -> impl Strategy<Value = BudBattery> {
        prop_oneof![
            (0u8..=100u8).prop_map(BudBattery::Percentage),
            Just(BudBattery::InCase),
            Just(BudBattery::Unknown),
        ]
    }

    fn arb_session_state() -> impl Strategy<Value = SessionState> {
        (
            arb_transport(),
            arb_link_state(),
            arb_link_state(),
            1u8..=8u8,
            0u8..=16u8,
            any::<bool>(),
            0u8..=90u8,
            arb_battery(),
            arb_battery(),
            prop::option::of(arb_battery()),
        )
            .prop_flat_map(
                |(
                    primary_transport,
                    classic_state,
                    ble_state,
                    ble_candidate_count,
                    peq_band_cap,
                    spatial_audio_enabled,
                    raw_angle,
                    left_battery,
                    right_battery,
                    case_battery,
                )| {
                    (0u8..ble_candidate_count).prop_map(move |active_ble_candidate| SessionState {
                        primary_transport,
                        classic_state,
                        ble_state,
                        ble_candidate_count,
                        active_ble_candidate,
                        peq_band_cap,
                        spatial_audio_enabled,
                        head_tracking_angle_deg: if spatial_audio_enabled { raw_angle } else { 0 },
                        left_battery,
                        right_battery,
                        case_battery,
                    })
                },
            )
    }

    fn arb_session_input() -> impl Strategy<Value = SessionInput> {
        prop_oneof![
            arb_transport().prop_map(|transport| SessionInput::TransportConnecting { transport }),
            arb_transport().prop_map(|transport| SessionInput::TransportConnected { transport }),
            arb_transport().prop_map(|transport| SessionInput::HandshakeVerified { transport }),
            (arb_transport(), prop_oneof![Just(0u8), 1u8..=255u8]).prop_map(
                |(transport, status)| SessionInput::TransportDisconnected { transport, status }
            ),
            (0u8..=20u8).prop_map(|band_count| SessionInput::ApplyPeq { band_count }),
            (any::<bool>(), prop::option::of(any::<u8>())).prop_map(|(enabled, angle_override)| {
                SessionInput::SetSpatialAudio {
                    enabled,
                    angle_override,
                }
            }),
            (arb_battery(), arb_battery(), prop::option::of(arb_battery())).prop_map(
                |(left, right, case)| SessionInput::BatteryUpdated { left, right, case }
            ),
        ]
    }

    fn peq_write_ordering_holds(effects: &[SessionEffect]) -> bool {
        for (idx, effect) in effects.iter().enumerate() {
            if *effect == SessionEffect::EmitPeqStep(PeqStep::WritePeqCurve) {
                if idx == 0 || idx + 1 >= effects.len() {
                    return false;
                }
                if effects[idx - 1] != SessionEffect::EmitPeqStep(PeqStep::ActivateCustomSlot) {
                    return false;
                }
                if effects[idx + 1] != SessionEffect::EmitPeqStep(PeqStep::ReadBackVerify) {
                    return false;
                }
            }
        }
        true
    }

    proptest! {
        /// Pins every postcondition of the frozen `verus/device_session/spec.rs`
        /// contract against the runtime `SessionState::step` implementation.
        #[test]
        fn runtime_step_matches_frozen_device_session_contract(
            state in arb_session_state(),
            input in arb_session_input(),
        ) {
            prop_assert!(state.is_well_formed());
            let (next, effects) = state.clone().step(input.clone());

            // 1. Well-formedness preserved.
            prop_assert!(next.is_well_formed());
            // 2. Immutable configuration fields preserved.
            prop_assert_eq!(next.primary_transport, state.primary_transport);
            prop_assert_eq!(next.ble_candidate_count, state.ble_candidate_count);
            prop_assert_eq!(next.peq_band_cap, state.peq_band_cap);
            // 3. Global PEQ write ordering.
            prop_assert!(peq_write_ordering_holds(&effects));

            // 4-8. Input-specific postconditions.
            match input {
                SessionInput::ApplyPeq { band_count } => {
                    if state.primary_verified()
                        && state.peq_band_cap > 0
                        && band_count <= state.peq_band_cap
                    {
                        prop_assert_eq!(
                            effects,
                            vec![
                                SessionEffect::EmitPeqStep(PeqStep::ActivateCustomSlot),
                                SessionEffect::EmitPeqStep(PeqStep::WritePeqCurve),
                                SessionEffect::EmitPeqStep(PeqStep::ReadBackVerify),
                            ]
                        );
                    } else {
                        prop_assert!(effects.is_empty());
                    }
                }
                SessionInput::TransportDisconnected { transport, status } => {
                    if transport != state.primary_transport && state.primary_verified() {
                        prop_assert!(next.primary_verified());
                        prop_assert_eq!(next.primary_link(), state.primary_link());
                        prop_assert!(!effects.contains(&SessionEffect::SessionLost));
                    }
                    if transport == Transport::BleGatt
                        && status == 0
                        && state.ble_state.is_pre_handshake()
                        && state.ble_candidate_count > 1
                    {
                        let expected_next =
                            (state.active_ble_candidate + 1) % state.ble_candidate_count;
                        prop_assert_eq!(next.active_ble_candidate, expected_next);
                        prop_assert_ne!(next.active_ble_candidate, state.active_ble_candidate);
                        prop_assert_eq!(next.ble_state, LinkState::Connecting);
                        prop_assert_eq!(
                            effects,
                            vec![SessionEffect::ConnectBleCandidate(expected_next)]
                        );
                    } else {
                        prop_assert_eq!(next.active_ble_candidate, state.active_ble_candidate);
                    }
                }
                SessionInput::SetSpatialAudio { enabled, angle_override } => {
                    if enabled {
                        let expected = angle_override
                            .map_or(DEFAULT_SPATIAL_HEAD_TRACKING_DEG, clamp_head_tracking_angle);
                        prop_assert!(next.spatial_audio_enabled);
                        prop_assert_eq!(next.head_tracking_angle_deg, expected);
                        if angle_override.is_none() {
                            prop_assert_eq!(next.head_tracking_angle_deg, 30);
                        }
                        prop_assert_eq!(
                            effects,
                            vec![SessionEffect::EmitSpatialConfig {
                                enabled: true,
                                angle_deg: expected,
                            }]
                        );
                    } else {
                        prop_assert!(!next.spatial_audio_enabled);
                        prop_assert_eq!(next.head_tracking_angle_deg, 0);
                        prop_assert_eq!(
                            effects,
                            vec![SessionEffect::EmitSpatialConfig {
                                enabled: false,
                                angle_deg: 0,
                            }]
                        );
                    }
                }
                SessionInput::BatteryUpdated { left, right, case } => {
                    prop_assert_eq!(next.left_battery, left);
                    prop_assert_eq!(next.right_battery, right);
                    prop_assert_eq!(next.case_battery, case);
                }
                _ => {
                    prop_assert!(effects.iter().all(|e| !matches!(e, SessionEffect::EmitPeqStep(_))));
                }
            }
        }
    }

    #[test]
    fn fingerprint_routing_never_auto_selects_st2_rfcomm() {
        let generic_spp = TransportFingerprint {
            ble_service_uuids: Vec::new(),
            has_gaia_rfcomm_channel_16: false,
            ble_candidate_count: 1,
        };
        assert_eq!(route_from_fingerprint(&generic_spp), None);

        let st1 = TransportFingerprint {
            ble_service_uuids: Vec::new(),
            has_gaia_rfcomm_channel_16: true,
            ble_candidate_count: 2,
        };
        assert_eq!(route_from_fingerprint(&st1), Some(DeviceProfile::SpaceTravel1));

        let st2 = TransportFingerprint {
            ble_service_uuids: vec!["9eca0000-0000-1000-8000-00805f9b34fb".to_owned()],
            has_gaia_rfcomm_channel_16: false,
            ble_candidate_count: 3,
        };
        assert_eq!(route_from_fingerprint(&st2), Some(DeviceProfile::SpaceTravel2));
    }

    #[test]
    fn apply_composite_eq_emits_verified_3_step_pipeline_on_st1() {
        let mut session = DeviceSession::new(DeviceProfile::SpaceTravel1, 2);
        session.step(SessionInput::HandshakeVerified {
            transport: Transport::ClassicRfcomm,
        });
        let (composed, effects) = session
            .apply_composite_eq()
            .expect("SpaceTravel1 has verified 5-band PEQ cap");
        let fitted = composed
            .fitted_hardware
            .expect("SpaceTravel1 has verified 5-band PEQ cap");
        assert!(fitted.band_count() <= 5);
        assert_eq!(
            effects,
            vec![
                SessionEffect::EmitPeqStep(PeqStep::ActivateCustomSlot),
                SessionEffect::EmitPeqStep(PeqStep::WritePeqCurve),
                SessionEffect::EmitPeqStep(PeqStep::ReadBackVerify),
            ]
        );
        assert_eq!(PeqStep::ActivateCustomSlot.opcode_pair(), (0x0A, 0x03));
        assert_eq!(PeqStep::WritePeqCurve.opcode_pair(), (0x0A, 0x06));
        assert_eq!(PeqStep::ReadBackVerify.opcode_pair(), (0x0A, 0x05));
    }

    #[test]
    fn apply_composite_eq_fails_closed_on_unverified_peq_profile() {
        let mut session = DeviceSession::new(DeviceProfile::SpaceTravel2, 2);
        session.step(SessionInput::HandshakeVerified {
            transport: Transport::BleGatt,
        });
        let err = session
            .apply_composite_eq()
            .expect_err("SpaceTravel2 PEQ packing is still [VERIFY]");
        assert_eq!(
            err,
            ProtocolError::UnverifiedProtocolField(constants::field::PEQ_PACKING)
        );
    }

    #[test]
    fn secondary_disconnect_preserves_verified_primary_session() {
        let mut session = DeviceSession::new(DeviceProfile::SpaceTravel1, 2);
        session.step(SessionInput::HandshakeVerified {
            transport: Transport::ClassicRfcomm,
        });
        session.step(SessionInput::HandshakeVerified {
            transport: Transport::BleGatt,
        });
        let effects = session.step(SessionInput::TransportDisconnected {
            transport: Transport::BleGatt,
            status: 19,
        });
        assert!(session.state().primary_verified());
        assert_eq!(session.state().classic_state, LinkState::Verified);
        assert_eq!(session.state().ble_state, LinkState::Disconnected);
        assert!(!effects.contains(&SessionEffect::SessionLost));
    }

    #[test]
    fn st2_rfcomm_battery_frame_updates_session_without_coercing_unknown_to_zero() {
        let mut session = DeviceSession::new(DeviceProfile::SpaceTravel2Rfcomm, 1);
        // Build the verified §2A.3 battery reply from named protocol constants
        // (left = 90%, right = 0x00 -> Unknown, no case field).
        let reply = [
            constants::ST2_RF_SOF,
            constants::ST2_RF_PROTOCOL_VER,
            constants::ST2_RF_FLAGS,
            4,
            0,
            constants::ST2_RF_VENDOR_ID,
            constants::ST2_RF_FEATURE_BATTERY_REPLY,
            constants::ST2_RF_CMD_BATTERY_READ,
            constants::ST2_RF_BATTERY_CHANNEL_LEFT,
            90,
            constants::ST2_RF_BATTERY_CHANNEL_RIGHT,
            constants::ST2_RF_BATTERY_UNKNOWN,
        ];
        let (event, effects) = session
            .on_frame_received(&reply)
            .expect("valid ST2 RFCOMM battery reply");
        assert!(matches!(event, Some(ProtocolEvent::Battery(_))));
        assert!(effects.is_empty());
        assert_eq!(session.state().left_battery, BudBattery::Percentage(90));
        assert_eq!(session.state().right_battery, BudBattery::Unknown);
        assert_eq!(session.state().case_battery, None);
    }
}
