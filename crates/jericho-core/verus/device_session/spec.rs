//! Frozen Verus contract for the sans-I/O `DeviceSession` state machine
//! (`AGENTS.md` §3.1, §3.3 and `SPEC.md` §2.5).
//!
//! This contract freezes the pure deterministic transition
//! `(SessionState, SessionInput) -> (SessionState, Vec<SessionEffect>)` and
//! proves the central Gate 1 (`v0.1`) safety invariants over every reachable
//! transition:
//!
//! 1. **Well-formedness preservation:** every transition preserves `state.wf()`.
//! 2. **PEQ Write Ordering (`AGENTS.md` §3.1, `SPEC.md` §2.5.1):** whenever
//!    `EmitPeqStep(WritePeqCurve)` (`0A 06`) appears at index `i` in the
//!    emitted effect list of *any* transition, `i >= 1` with
//!    `effects[i - 1] == EmitPeqStep(ActivateCustomSlot)` (`0A 03`) and
//!    `i + 1 < effects.len()` with
//!    `effects[i + 1] == EmitPeqStep(ReadBackVerify)` (`0A 05`). If the
//!    primary session is not verified or the device profile has no verified
//!    PEQ band cap (`peq_band_cap == 0`), no PEQ steps are emitted.
//! 3. **Dual-MAC Session Isolation (`AGENTS.md` §3.3, `SPEC.md` §2.5.3):** a
//!    disconnect on the secondary transport never tears down an active,
//!    verified primary control session, never mutates the primary transport
//!    state or active BLE candidate index, and never emits `SessionLost`.
//! 4. **Stale LE Address Self-Healing (`SPEC.md` §2.5.4):** a clean BLE
//!    disconnect (`status == 0`) occurring *before* handshake verification
//!    rotates `active_ble_candidate` modulo `ble_candidate_count` (when
//!    `ble_candidate_count > 1`) and emits `ConnectBleCandidate(next_idx)`
//!    instead of retrying the stale address.
//! 5. **Spatial Audio Head-Tracking Invariant (`SPEC.md` §2.5.5):** enabling
//!    spatial audio without an explicit angle override sets
//!    `head_tracking_angle_deg == 30` (never `0`).
//! 6. **Single-Bud Battery Sentinel Preservation (`SPEC.md` §2.5.2):**
//!    `BudBatteryState::InCase` and `BudBatteryState::Unknown` are never
//!    collapsed into `BudBatteryState::Percentage(0)`.
//!
//! `crates/jericho-core/src/session.rs` is the runtime twin of this transition
//! engine. Freeze this file with:
//!
//! ```text
//! edw freeze crates/jericho-core/verus/device_session/spec.rs \
//!   --out crates/jericho-core/verus/device_session/spec.edw.lock.json --json
//! ```
//!
//! Re-freezing is required whenever this file changes; the verification gate
//! passes the on-disk spec to `verify_with_lockfile` so a stale lockfile is
//! rejected with `SpecHashMismatch`.

use vstd::prelude::*;

verus! {

/// Control transport kind.
#[derive(PartialEq, Eq)]
pub enum TransportKind {
    ClassicRfcomm,
    BleGatt,
}

/// Lifecycle state of one Bluetooth transport link.
#[derive(PartialEq, Eq)]
pub enum LinkState {
    Disconnected,
    Connecting,
    ConnectedUnverified,
    Verified,
}

/// Battery reading for a single earbud or charging case.
#[derive(PartialEq, Eq)]
pub enum BudBatteryState {
    Percentage(u8),
    InCase,
    Unknown,
}

/// Hardware PEQ write-pipeline steps (`PROTOCOL_VECTORS.md` §4.1).
#[derive(PartialEq, Eq)]
pub enum PeqStep {
    /// `0A 03` — activate the Custom EQ preset slot before writing curve bytes.
    ActivateCustomSlot,
    /// `0A 06` — write the hardware PEQ curve payload (ACK-less).
    WritePeqCurve,
    /// `0A 05` — read back the hardware PEQ curve to verify persistence.
    ReadBackVerify,
}

/// Pure sans-I/O session state.
#[derive(PartialEq, Eq)]
pub struct SessionState {
    /// Which transport is the primary control path for this device profile.
    pub primary_transport: TransportKind,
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
    /// Head-tracking angle in degrees (`0..=90`, default `30` when spatial enabled).
    pub head_tracking_angle_deg: u8,
    /// Last reported left earbud battery state.
    pub left_battery: BudBatteryState,
    /// Last reported right earbud battery state.
    pub right_battery: BudBatteryState,
    /// Last reported charging case battery state (absent when hardware omits it).
    pub case_battery: Option<BudBatteryState>,
}

/// Pure sans-I/O session inputs.
#[derive(PartialEq, Eq)]
pub enum SessionInput {
    /// Platform started connecting on `transport`.
    TransportConnecting { transport: TransportKind },
    /// Platform established raw link on `transport` (pre-handshake).
    TransportConnected { transport: TransportKind },
    /// Handshake / service discovery succeeded on `transport`.
    HandshakeVerified { transport: TransportKind },
    /// Platform observed a disconnect on `transport` with HCI/GATT `status`.
    TransportDisconnected { transport: TransportKind, status: u8 },
    /// User/compositor requested applying a fitted PEQ curve with `band_count` bands.
    ApplyPeq { band_count: u8 },
    /// User toggled spatial audio, with optional explicit head-tracking angle.
    SetSpatialAudio { enabled: bool, angle_override: Option<u8> },
    /// Decoded battery telemetry update.
    BatteryUpdated {
        left: BudBatteryState,
        right: BudBatteryState,
        case: Option<BudBatteryState>,
    },
}

/// Pure sans-I/O effects emitted to the platform shell.
#[derive(PartialEq, Eq)]
pub enum SessionEffect {
    /// Emit one ordered step of the hardware PEQ write pipeline.
    EmitPeqStep(PeqStep),
    /// Ask the platform BLE shell to dial the next candidate address index.
    ConnectBleCandidate(u8),
    /// Notify the platform shell that the primary control session was lost.
    SessionLost,
    /// Emit a spatial-audio configuration packet with `(enabled, angle_deg)`.
    EmitSpatialConfig { enabled: bool, angle_deg: u8 },
}

/// Default head-tracking angle when spatial audio is enabled without override.
pub open spec fn default_spatial_head_tracking_deg() -> u8 {
    30u8
}

/// Maximum legal head-tracking angle in degrees.
pub open spec fn max_head_tracking_deg() -> u8 {
    90u8
}

/// State-machine well-formedness invariant.
pub open spec fn session_wf(s: SessionState) -> bool {
    &&& s.ble_candidate_count >= 1
    &&& s.active_ble_candidate < s.ble_candidate_count
    &&& s.peq_band_cap <= 16
    &&& s.head_tracking_angle_deg <= max_head_tracking_deg()
    &&& (!s.spatial_audio_enabled ==> s.head_tracking_angle_deg == 0)
}

/// Link state of the primary transport.
pub open spec fn primary_link(s: SessionState) -> LinkState {
    match s.primary_transport {
        TransportKind::ClassicRfcomm => s.classic_state,
        TransportKind::BleGatt => s.ble_state,
    }
}

/// Link state of the secondary transport.
pub open spec fn secondary_link(s: SessionState) -> LinkState {
    match s.primary_transport {
        TransportKind::ClassicRfcomm => s.ble_state,
        TransportKind::BleGatt => s.classic_state,
    }
}

/// True iff the primary control transport has completed handshake verification.
pub open spec fn primary_verified(s: SessionState) -> bool {
    primary_link(s) == LinkState::Verified
}

/// True iff a BLE link is in a pre-handshake state (`Connecting` or `ConnectedUnverified`).
pub open spec fn is_pre_handshake(link: LinkState) -> bool {
    link == LinkState::Connecting || link == LinkState::ConnectedUnverified
}

/// Next BLE candidate index modulo `count`.
pub open spec fn rotated_candidate(current: u8, count: u8) -> u8 {
    if (current as int) + 1 < (count as int) {
        ((current as int) + 1) as u8
    } else {
        0u8
    }
}

/// PEQ write-ordering safety invariant over any emitted effect sequence.
///
/// Every `WritePeqCurve` (`0A 06`) must be immediately preceded by
/// `ActivateCustomSlot` (`0A 03`) and immediately followed by
/// `ReadBackVerify` (`0A 05`).
pub open spec fn peq_write_ordering_holds(effects: Seq<SessionEffect>) -> bool {
    forall|i: int|
        0 <= i < effects.len() && #[trigger] effects[i] == SessionEffect::EmitPeqStep(PeqStep::WritePeqCurve)
            ==> (
                i >= 1
                && effects[i - 1] == SessionEffect::EmitPeqStep(PeqStep::ActivateCustomSlot)
                && i + 1 < effects.len()
                && effects[i + 1] == SessionEffect::EmitPeqStep(PeqStep::ReadBackVerify)
            )
}

/// True iff `effects` contains no `EmitPeqStep(_)` effect.
pub open spec fn contains_no_peq_steps(effects: Seq<SessionEffect>) -> bool {
    forall|i: int| 0 <= i < effects.len() ==> !(#[trigger] effects[i] is EmitPeqStep)
}

/// True iff `effects` contains no `SessionLost` effect.
pub open spec fn contains_no_session_lost(effects: Seq<SessionEffect>) -> bool {
    forall|i: int| 0 <= i < effects.len() ==> #[trigger] effects[i] != SessionEffect::SessionLost
}

/// Clamp a head-tracking angle override into `[0, 90]`.
pub open spec fn clamp_head_tracking_angle(angle: u8) -> u8 {
    if angle > max_head_tracking_deg() {
        max_head_tracking_deg()
    } else {
        angle
    }
}

/// Executable contract for the verified sans-I/O `DeviceSession` transition kernel.
pub trait DeviceSessionSpec {
    /// Pure deterministic transition `(state, input) -> (next_state, effects)`.
    fn step(state: SessionState, input: SessionInput) -> (result: (SessionState, Vec<SessionEffect>))
        requires
            session_wf(state),
        ensures
            // 1. Well-formedness is preserved across every transition.
            session_wf(result.0),
            // 2. Primary transport identity, candidate count, and PEQ cap are immutable.
            result.0.primary_transport == state.primary_transport,
            result.0.ble_candidate_count == state.ble_candidate_count,
            result.0.peq_band_cap == state.peq_band_cap,
            // 3. PEQ Write Ordering holds globally for EVERY transition.
            peq_write_ordering_holds(result.1@),
            // 4. ApplyPeq emits the exact 3-step pipeline iff primary is verified
            //    and the device has a verified PEQ cap and band_count <= cap;
            //    otherwise it fails closed with zero PEQ steps.
            match input {
                SessionInput::ApplyPeq { band_count } => {
                    if primary_verified(state)
                        && state.peq_band_cap > 0
                        && band_count <= state.peq_band_cap
                    {
                        result.1@ == seq![
                            SessionEffect::EmitPeqStep(PeqStep::ActivateCustomSlot),
                            SessionEffect::EmitPeqStep(PeqStep::WritePeqCurve),
                            SessionEffect::EmitPeqStep(PeqStep::ReadBackVerify),
                        ]
                    } else {
                        contains_no_peq_steps(result.1@) && result.1@.len() == 0
                    }
                }
                _ => contains_no_peq_steps(result.1@),
            },
            // 5. Dual-MAC Session Isolation: disconnecting the secondary transport
            //    never tears down an active, verified primary control session.
            match input {
                SessionInput::TransportDisconnected { transport, status } => {
                    if transport != state.primary_transport && primary_verified(state) {
                        primary_verified(result.0)
                        && primary_link(result.0) == primary_link(state)
                        && contains_no_session_lost(result.1@)
                    } else {
                        true
                    }
                }
                _ => true,
            },
            // 6. Stale LE Address Self-Healing: a clean (`status == 0`) BLE disconnect
            //    before handshake rotates to the next candidate when > 1 candidates exist.
            match input {
                SessionInput::TransportDisconnected { transport, status } => {
                    if transport == TransportKind::BleGatt
                        && status == 0
                        && is_pre_handshake(state.ble_state)
                        && state.ble_candidate_count > 1
                    {
                        let expected_next = rotated_candidate(
                            state.active_ble_candidate,
                            state.ble_candidate_count,
                        );
                        result.0.active_ble_candidate == expected_next
                        && result.0.active_ble_candidate != state.active_ble_candidate
                        && result.0.active_ble_candidate < state.ble_candidate_count
                        && result.0.ble_state == LinkState::Connecting
                        && result.1@ == seq![SessionEffect::ConnectBleCandidate(expected_next)]
                    } else {
                        result.0.active_ble_candidate == state.active_ble_candidate
                    }
                }
                _ => result.0.active_ble_candidate == state.active_ble_candidate,
            },
            // 7. Spatial Audio Head-Tracking Invariant: enabling without override
            //    defaults to 30 degrees (never 0); disabling resets angle to 0.
            match input {
                SessionInput::SetSpatialAudio { enabled, angle_override } => {
                    if enabled {
                        let expected_angle = match angle_override {
                            Some(a) => clamp_head_tracking_angle(a),
                            None => default_spatial_head_tracking_deg(),
                        };
                        result.0.spatial_audio_enabled
                        && result.0.head_tracking_angle_deg == expected_angle
                        && (angle_override is None ==> result.0.head_tracking_angle_deg == 30u8)
                        && result.1@ == seq![SessionEffect::EmitSpatialConfig {
                            enabled: true,
                            angle_deg: expected_angle,
                        }]
                    } else {
                        !result.0.spatial_audio_enabled
                        && result.0.head_tracking_angle_deg == 0u8
                        && result.1@ == seq![SessionEffect::EmitSpatialConfig {
                            enabled: false,
                            angle_deg: 0u8,
                        }]
                    }
                }
                _ => {
                    result.0.spatial_audio_enabled == state.spatial_audio_enabled
                    && result.0.head_tracking_angle_deg == state.head_tracking_angle_deg
                }
            },
            // 8. Battery sentinel preservation: InCase and Unknown are stored verbatim
            //    and never coerced to Percentage(0).
            match input {
                SessionInput::BatteryUpdated { left, right, case } => {
                    result.0.left_battery == left
                    && result.0.right_battery == right
                    && result.0.case_battery == case
                }
                _ => {
                    result.0.left_battery == state.left_battery
                    && result.0.right_battery == state.right_battery
                    && result.0.case_battery == state.case_battery
                }
            };
}

}
