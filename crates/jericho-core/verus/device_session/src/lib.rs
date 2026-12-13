//! Verified implementation of the frozen `DeviceSessionSpec` contract.
//!
//! This is the Verus twin of `crates/jericho-core/src/session.rs`: the exact
//! pure deterministic transition `(SessionState, SessionInput) -> (SessionState,
//! Vec<SessionEffect>)` proved against `verus/device_session/spec.rs` under
//! `verus --no-cheating`.
//!
//! Do not declare `mod spec;` here: `edelweiss` injects `pub mod spec;` when it
//! stages the candidate, and declaring it locally is a `SpecShadowing`
//! violation.

use vstd::prelude::*;
use crate::spec::{
    DeviceSessionSpec, LinkState, PeqStep, SessionEffect, SessionInput, SessionState,
    TransportKind, clamp_head_tracking_angle, is_pre_handshake, max_head_tracking_deg,
    primary_verified, rotated_candidate,
};

verus! {

/// Marker type binding the executable transition kernel to `DeviceSessionSpec`.
pub struct DeviceSessionKernel;

impl DeviceSessionKernel {
    fn is_primary_verified(state: &SessionState) -> (res: bool)
        ensures
            res == primary_verified(*state),
    {
        match state.primary_transport {
            TransportKind::ClassicRfcomm => matches!(state.classic_state, LinkState::Verified),
            TransportKind::BleGatt => matches!(state.ble_state, LinkState::Verified),
        }
    }

    fn same_transport(a: &TransportKind, b: &TransportKind) -> (res: bool)
        ensures
            res == (*a == *b),
    {
        match (a, b) {
            (TransportKind::ClassicRfcomm, TransportKind::ClassicRfcomm) => true,
            (TransportKind::BleGatt, TransportKind::BleGatt) => true,
            _ => false,
        }
    }

    fn is_pre_handshake_exec(link: &LinkState) -> (res: bool)
        ensures
            res == is_pre_handshake(*link),
    {
        match link {
            LinkState::Connecting | LinkState::ConnectedUnverified => true,
            LinkState::Disconnected | LinkState::Verified => false,
        }
    }

    fn rotate_candidate_exec(current: u8, count: u8) -> (res: u8)
        requires
            count >= 1,
            current < count,
        ensures
            res == rotated_candidate(current, count),
            res < count,
            count > 1 ==> res != current,
    {
        let next_u16: u16 = (current as u16) + 1u16;
        if next_u16 < (count as u16) {
            next_u16 as u8
        } else {
            0u8
        }
    }

    fn clamp_angle_exec(angle: u8) -> (res: u8)
        ensures
            res == clamp_head_tracking_angle(angle),
            res <= max_head_tracking_deg(),
    {
        if angle > 90u8 {
            90u8
        } else {
            angle
        }
    }
}

impl DeviceSessionSpec for DeviceSessionKernel {
    fn step(state: SessionState, input: SessionInput) -> (result: (SessionState, Vec<SessionEffect>)) {
        match input {
            SessionInput::TransportConnecting { transport } => {
                let mut next = state;
                match transport {
                    TransportKind::ClassicRfcomm => {
                        next.classic_state = LinkState::Connecting;
                    }
                    TransportKind::BleGatt => {
                        next.ble_state = LinkState::Connecting;
                    }
                }
                let effects: Vec<SessionEffect> = Vec::new();
                (next, effects)
            }
            SessionInput::TransportConnected { transport } => {
                let mut next = state;
                match transport {
                    TransportKind::ClassicRfcomm => {
                        next.classic_state = LinkState::ConnectedUnverified;
                    }
                    TransportKind::BleGatt => {
                        next.ble_state = LinkState::ConnectedUnverified;
                    }
                }
                let effects: Vec<SessionEffect> = Vec::new();
                (next, effects)
            }
            SessionInput::HandshakeVerified { transport } => {
                let mut next = state;
                match transport {
                    TransportKind::ClassicRfcomm => {
                        next.classic_state = LinkState::Verified;
                    }
                    TransportKind::BleGatt => {
                        next.ble_state = LinkState::Verified;
                    }
                }
                let effects: Vec<SessionEffect> = Vec::new();
                (next, effects)
            }
            SessionInput::TransportDisconnected { transport, status } => {
                let was_primary_verified = Self::is_primary_verified(&state);
                let is_primary = Self::same_transport(&transport, &state.primary_transport);
                let is_ble = matches!(transport, TransportKind::BleGatt);
                let ble_was_pre_handshake = Self::is_pre_handshake_exec(&state.ble_state);
                let candidate_count = state.ble_candidate_count;
                let active_candidate = state.active_ble_candidate;

                let mut next = state;
                let mut effects: Vec<SessionEffect> = Vec::new();

                if is_ble
                    && status == 0u8
                    && ble_was_pre_handshake
                    && candidate_count > 1u8
                {
                    let next_candidate = Self::rotate_candidate_exec(active_candidate, candidate_count);
                    next.active_ble_candidate = next_candidate;
                    next.ble_state = LinkState::Connecting;
                    effects.push(SessionEffect::ConnectBleCandidate(next_candidate));
                    proof {
                        assert(effects@ =~= seq![SessionEffect::ConnectBleCandidate(next_candidate)]);
                    }
                } else {
                    match transport {
                        TransportKind::ClassicRfcomm => {
                            next.classic_state = LinkState::Disconnected;
                        }
                        TransportKind::BleGatt => {
                            next.ble_state = LinkState::Disconnected;
                        }
                    }
                    if is_primary && was_primary_verified {
                        effects.push(SessionEffect::SessionLost);
                    }
                }

                (next, effects)
            }
            SessionInput::ApplyPeq { band_count } => {
                let verified = Self::is_primary_verified(&state);
                let mut effects: Vec<SessionEffect> = Vec::new();
                if verified && state.peq_band_cap > 0u8 && band_count <= state.peq_band_cap {
                    effects.push(SessionEffect::EmitPeqStep(PeqStep::ActivateCustomSlot));
                    effects.push(SessionEffect::EmitPeqStep(PeqStep::WritePeqCurve));
                    effects.push(SessionEffect::EmitPeqStep(PeqStep::ReadBackVerify));
                    proof {
                        assert(effects@ =~= seq![
                            SessionEffect::EmitPeqStep(PeqStep::ActivateCustomSlot),
                            SessionEffect::EmitPeqStep(PeqStep::WritePeqCurve),
                            SessionEffect::EmitPeqStep(PeqStep::ReadBackVerify),
                        ]);
                    }
                }
                (state, effects)
            }
            SessionInput::SetSpatialAudio { enabled, angle_override } => {
                let mut next = state;
                let mut effects: Vec<SessionEffect> = Vec::new();
                if enabled {
                    let angle = match angle_override {
                        Some(a) => Self::clamp_angle_exec(a),
                        None => 30u8,
                    };
                    next.spatial_audio_enabled = true;
                    next.head_tracking_angle_deg = angle;
                    effects.push(SessionEffect::EmitSpatialConfig {
                        enabled: true,
                        angle_deg: angle,
                    });
                    proof {
                        assert(effects@ =~= seq![SessionEffect::EmitSpatialConfig {
                            enabled: true,
                            angle_deg: angle,
                        }]);
                    }
                } else {
                    next.spatial_audio_enabled = false;
                    next.head_tracking_angle_deg = 0u8;
                    effects.push(SessionEffect::EmitSpatialConfig {
                        enabled: false,
                        angle_deg: 0u8,
                    });
                    proof {
                        assert(effects@ =~= seq![SessionEffect::EmitSpatialConfig {
                            enabled: false,
                            angle_deg: 0u8,
                        }]);
                    }
                }
                (next, effects)
            }
            SessionInput::BatteryUpdated { left, right, case } => {
                let mut next = state;
                next.left_battery = left;
                next.right_battery = right;
                next.case_battery = case;
                let effects: Vec<SessionEffect> = Vec::new();
                (next, effects)
            }
        }
    }
}

}
