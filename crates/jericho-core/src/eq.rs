//! The 3-layer non-destructive PEQ compositor.
//!
//! Layers, in render order:
//!
//! * **Layer 0** — [`ListenerCalibrationProfile`] (interactive quiz). Its
//!   bands and software L/R balance sit under every other layer.
//! * **Layer 1** — the user's taste / song [`PeqProfile`] (AutoEq, 5–10
//!   virtual bands, global preamp). Iterative [`PeqDelta`] edits append
//!   bands here and are undoable.
//! * **Layer 2** — deterministic ISO 226 loudness compensation and optional
//!   ANC acoustic-load compensation.
//!
//! Layer changes are non-destructive: Layer 0 never mutates Layer 1, Layer 2
//! never mutates Layer 1, and turning Layer 0 off or reverting it recomputes
//! the exact pre-calibration composite. The undo stack stores only Layer 1
//! snapshots, is bounded to [`UNDO_STACK_LIMIT`] entries, and restores the
//! previous composed state bit-for-bit when Layers 0 and 2 are unchanged.
//!
//! The compositor is pure in-memory state: no I/O, no clocks, no randomness.

use std::collections::VecDeque;

use serde::{Deserialize, Serialize};

use crate::calibration::{ListenerCalibrationProfile, MAX_BALANCE_TRIM_DB};
use crate::dsp::sanitize_band;
use crate::fit::{fit_composite_to_hardware_bands, fitted_band_count};
use crate::iso226::compute_iso226_compensation_bands;
use crate::peq::{FilterType, PeqBand, PeqProfile};

/// Maximum number of undoable Layer 1 steps kept in memory.
pub const UNDO_STACK_LIMIT: usize = 32;

/// Undo-stack depth after one push: `min(depth + 1, 32)`.
///
/// This is the runtime twin of the frozen `dsp_bounds::next_undo_depth`
/// contract (`crates/jericho-core/verus/dsp_bounds/spec.rs`): the stack grows
/// by one per edit below the cap, never exceeds [`UNDO_STACK_LIMIT`], is at
/// least one after any non-zero starting depth, and is monotone non-decreasing.
#[must_use]
pub fn next_undo_depth(depth: u32) -> u32 {
    depth.saturating_add(1).min(UNDO_STACK_LIMIT as u32)
}

/// Maximum absolute global preamp accepted from any layer.
pub const MAX_PREAMP_DB: f32 = 60.0;

/// A relative Layer 1 edit.
///
/// Applying a delta adds `preamp_delta_db` to the Layer 1 preamp and appends
/// the supplied virtual bands. Every added band is clamped to the legal PEQ
/// range before it is stored.
#[derive(Debug, Clone, PartialEq, Default, Serialize, Deserialize)]
pub struct PeqDelta {
    /// Preamp change in dB.
    pub preamp_delta_db: f32,
    /// Virtual bands to append to Layer 1.
    pub bands: Vec<PeqBand>,
}

/// The composed target curve and its optional hardware fit.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct CompositeEqResult {
    /// Sum of all active layers (preamp + virtual bands).
    pub target: PeqProfile,
    /// Software-only L/R balance trim in dB (Layer 0 only).
    pub left_right_balance_db: f32,
    /// Best-effort hardware fit when a band limit is configured.
    pub fitted_hardware: Option<PeqProfile>,
}

/// Stateful 3-layer compositor.
#[derive(Debug, Clone)]
pub struct EqCompositor {
    layer0: Option<ListenerCalibrationProfile>,
    layer1: PeqProfile,
    layer2_iso226: Vec<PeqBand>,
    layer2_anc: Vec<PeqBand>,
    bypass: bool,
    hardware_band_limit: Option<u8>,
    undo_stack: VecDeque<PeqProfile>,
}

impl Default for EqCompositor {
    fn default() -> Self {
        Self::new()
    }
}

impl EqCompositor {
    /// A flat compositor: preamp 0 dB, no bands, no active listener.
    #[must_use]
    pub fn new() -> Self {
        Self {
            layer0: None,
            layer1: PeqProfile {
                preamp_db: 0.0,
                bands: Vec::new(),
            },
            layer2_iso226: Vec::new(),
            layer2_anc: Vec::new(),
            bypass: false,
            hardware_band_limit: None,
            undo_stack: VecDeque::new(),
        }
    }

    /// A compositor with an initial Layer 1 profile.
    #[must_use]
    pub fn with_layer1(layer1: PeqProfile) -> Self {
        let mut compositor = Self::new();
        compositor.layer1 = layer1;
        compositor
    }

    /// The current Layer 1 profile (never modified by Layer 0 or Layer 2).
    #[must_use]
    pub fn layer1(&self) -> &PeqProfile {
        &self.layer1
    }

    /// The currently active Layer 0 calibration, if any.
    #[must_use]
    pub fn active_listener_calibration(&self) -> Option<&ListenerCalibrationProfile> {
        self.layer0.as_ref()
    }

    /// Number of undoable Layer 1 steps currently retained.
    #[must_use]
    pub fn undo_depth(&self) -> usize {
        self.undo_stack.len()
    }

    /// Whether the compositor is currently bypassed.
    #[must_use]
    pub fn is_bypassed(&self) -> bool {
        self.bypass
    }

    /// Compose and return the current target.
    #[must_use]
    pub fn current_state(&self) -> CompositeEqResult {
        self.compose()
    }

    /// Set, replace, or clear (`None`) the active Layer 0 calibration.
    ///
    /// Toggling the listener off this way restores the exact pre-calibration
    /// composite when Layers 1 and 2 are unchanged.
    pub fn set_active_listener_calibration(
        &mut self,
        profile: Option<ListenerCalibrationProfile>,
    ) -> CompositeEqResult {
        self.layer0 = profile.map(sanitize_listener_profile);
        self.compose()
    }

    /// Remove the active Layer 0 calibration.
    pub fn revert_listener_calibration(&mut self) -> CompositeEqResult {
        self.set_active_listener_calibration(None)
    }

    /// Replace Layer 1 with an explicit profile (pushing the previous Layer 1
    /// onto the bounded undo stack). Every band is sanitized to legal PEQ bounds.
    pub fn set_layer1_profile(&mut self, profile: PeqProfile) -> CompositeEqResult {
        self.push_undo();
        let preamp = if profile.preamp_db.is_finite() {
            profile.preamp_db.clamp(-MAX_PREAMP_DB, MAX_PREAMP_DB)
        } else {
            0.0
        };
        let bands = profile.bands.iter().filter_map(sanitize_band).collect();
        self.layer1 = PeqProfile {
            preamp_db: preamp,
            bands,
        };
        self.compose()
    }

    /// Reset Layer 1 to completely flat (`0.0 dB` preamp, no bands) and clear
    /// Layer 2 ISO 226 compensation, pushing the previous Layer 1 onto Undo.
    pub fn reset_flat(&mut self) -> CompositeEqResult {
        self.push_undo();
        self.layer1 = PeqProfile {
            preamp_db: 0.0,
            bands: Vec::new(),
        };
        self.layer2_iso226.clear();
        self.compose()
    }

    /// Apply a relative Layer 1 edit and push the previous Layer 1 profile
    /// onto the bounded undo stack.
    pub fn apply_peq_delta(&mut self, delta: PeqDelta) -> CompositeEqResult {
        self.push_undo();

        let offset = if delta.preamp_delta_db.is_finite() {
            f64::from(delta.preamp_delta_db)
                .clamp(-f64::from(MAX_PREAMP_DB), f64::from(MAX_PREAMP_DB))
        } else {
            0.0
        };
        let current_preamp = if self.layer1.preamp_db.is_finite() {
            f64::from(self.layer1.preamp_db)
        } else {
            0.0
        };
        self.layer1.preamp_db = (current_preamp + offset)
            .clamp(-f64::from(MAX_PREAMP_DB), f64::from(MAX_PREAMP_DB))
            as f32;

        self.layer1.bands = self
            .layer1
            .bands
            .iter()
            .filter_map(sanitize_band)
            .chain(delta.bands.iter().filter_map(sanitize_band))
            .collect();

        self.compose()
    }

    /// Undo the most recent Layer 1 edit, restoring the previous composed
    /// state exactly. Returns `None` when the stack is empty.
    pub fn undo_peq_step(&mut self) -> Option<CompositeEqResult> {
        let previous = self.undo_stack.pop_back()?;
        self.layer1 = previous;
        Some(self.compose())
    }

    /// Set the bypass/flat state. Bypass renders a flat target and clears the
    /// software balance and hardware fit; Layer 1 state is preserved.
    pub fn set_bypass(&mut self, bypass: bool) -> CompositeEqResult {
        self.bypass = bypass;
        self.compose()
    }

    /// Toggle bypass/flat.
    pub fn toggle_bypass(&mut self) -> CompositeEqResult {
        self.bypass = !self.bypass;
        self.compose()
    }

    /// Configure the hardware band cap used to populate
    /// [`CompositeEqResult::fitted_hardware`]. `None` disables fitting.
    pub fn set_hardware_band_limit(&mut self, max_hardware_bands: Option<u8>) -> CompositeEqResult {
        self.hardware_band_limit = max_hardware_bands;
        self.compose()
    }

    /// Replace Layer 2 ISO 226 compensation with a freshly computed shelf
    /// pair for the given playback level.
    pub fn set_iso226_compensation(
        &mut self,
        estimated_spl_db: f32,
        reference_spl_db: f32,
    ) -> CompositeEqResult {
        self.layer2_iso226 = compute_iso226_compensation_bands(estimated_spl_db, reference_spl_db);
        self.compose()
    }

    /// Remove Layer 2 ISO 226 compensation.
    pub fn clear_iso226_compensation(&mut self) -> CompositeEqResult {
        self.layer2_iso226.clear();
        self.compose()
    }

    /// Replace Layer 2 ANC acoustic-load compensation.
    pub fn set_anc_compensation(&mut self, bands: Vec<PeqBand>) -> CompositeEqResult {
        self.layer2_anc = bands.iter().filter_map(sanitize_band).collect();
        self.compose()
    }

    /// Remove Layer 2 ANC compensation.
    pub fn clear_anc_compensation(&mut self) -> CompositeEqResult {
        self.layer2_anc.clear();
        self.compose()
    }

    fn push_undo(&mut self) {
        let current = u32::try_from(self.undo_stack.len()).unwrap_or(u32::MAX);
        let target_depth = usize::try_from(next_undo_depth(current)).unwrap_or(usize::MAX);
        while self.undo_stack.len() >= target_depth {
            let _ = self.undo_stack.pop_front();
        }
        self.undo_stack.push_back(self.layer1.clone());
    }

    fn compose(&self) -> CompositeEqResult {
        if self.bypass {
            return CompositeEqResult {
                target: PeqProfile {
                    preamp_db: 0.0,
                    bands: Vec::new(),
                },
                left_right_balance_db: 0.0,
                fitted_hardware: None,
            };
        }

        let mut bands: Vec<PeqBand> = Vec::new();
        if let Some(layer0) = &self.layer0 {
            bands.extend(layer0.bands.iter().filter_map(sanitize_band));
        }
        bands.extend(self.layer1.bands.iter().filter_map(sanitize_band));
        bands.extend(self.layer2_iso226.iter().filter_map(sanitize_band));
        bands.extend(self.layer2_anc.iter().filter_map(sanitize_band));

        let preamp_db = if self.layer1.preamp_db.is_finite() {
            self.layer1.preamp_db.clamp(-MAX_PREAMP_DB, MAX_PREAMP_DB)
        } else {
            0.0
        };
        let target = PeqProfile { preamp_db, bands };
        let left_right_balance_db = self.layer0.as_ref().map_or(0.0, |profile| {
            sanitize_balance(profile.left_right_balance_trim_db)
        });
        let fitted_hardware = self.hardware_band_limit.map(|max_bands| {
            let cap = fitted_band_count(max_bands);
            let can_passthrough = cap > 0
                && target.bands.len() <= cap
                && target
                    .bands
                    .iter()
                    .all(|band| band.filter_type == FilterType::Peaking);
            if can_passthrough {
                PeqProfile {
                    preamp_db: target.preamp_db.clamp(-24.0, 24.0),
                    bands: target.bands.clone(),
                }
            } else {
                fit_composite_to_hardware_bands(std::slice::from_ref(&target), max_bands)
            }
        });

        CompositeEqResult {
            target,
            left_right_balance_db,
            fitted_hardware,
        }
    }
}

fn sanitize_balance(value: f32) -> f32 {
    if value.is_finite() {
        value.clamp(-MAX_BALANCE_TRIM_DB, MAX_BALANCE_TRIM_DB)
    } else {
        0.0
    }
}

fn sanitize_listener_profile(profile: ListenerCalibrationProfile) -> ListenerCalibrationProfile {
    ListenerCalibrationProfile {
        profile_id: profile.profile_id,
        listener_name: profile.listener_name,
        left_right_balance_trim_db: sanitize_balance(profile.left_right_balance_trim_db),
        bands: profile.bands.iter().filter_map(sanitize_band).collect(),
    }
}

#[cfg(test)]
mod tests {
    use proptest::prelude::*;

    use super::*;
    use crate::dsp::{MAX_GAIN_DB, MAX_Q, MIN_GAIN_DB, MIN_Q};
    use crate::peq::FilterType;

    /// Whether a band is inside every legal PEQ bound.
    fn band_is_in_range(band: &PeqBand) -> bool {
        band.gain_db.is_finite()
            && band.q.is_finite()
            && (f64::from(MIN_GAIN_DB)..=f64::from(MAX_GAIN_DB)).contains(&f64::from(band.gain_db))
            && (f64::from(MIN_Q)..=f64::from(MAX_Q)).contains(&f64::from(band.q))
            && (20..=20_000).contains(&band.freq_hz)
    }

    fn band(filter_type: FilterType, freq_hz: u16, gain_db: f32, q: f32) -> PeqBand {
        PeqBand {
            filter_type,
            freq_hz,
            gain_db,
            q,
        }
    }

    fn sample_layer1() -> PeqProfile {
        PeqProfile {
            preamp_db: -2.0,
            bands: vec![
                band(FilterType::Peaking, 105, -2.3, 1.41),
                band(FilterType::LowShelf, 80, 3.0, 0.707_106_77),
            ],
        }
    }

    fn sample_calibration() -> ListenerCalibrationProfile {
        ListenerCalibrationProfile {
            profile_id: "cal-1".to_string(),
            listener_name: "Guest".to_string(),
            left_right_balance_trim_db: 1.5,
            bands: vec![
                band(FilterType::LowShelf, 80, 4.0, 0.707_106_77),
                band(FilterType::HighShelf, 10_000, -2.0, 0.707_106_77),
            ],
        }
    }

    #[test]
    fn flat_compositor_is_flat() {
        let state = EqCompositor::new().current_state();
        assert_eq!(state.target.preamp_db, 0.0);
        assert!(state.target.bands.is_empty());
        assert_eq!(state.left_right_balance_db, 0.0);
        assert!(state.fitted_hardware.is_none());
    }

    #[test]
    fn layer0_off_and_revert_restore_exact_precalibration_curve() {
        let mut compositor = EqCompositor::with_layer1(sample_layer1());
        let _ = compositor.set_hardware_band_limit(Some(5));
        let _ = compositor.set_iso226_compensation(55.0, 78.0);
        let before = compositor.current_state();

        let _ = compositor.set_active_listener_calibration(Some(sample_calibration()));
        let with_calibration = compositor.current_state();
        assert_ne!(with_calibration, before);

        let _ = compositor.set_active_listener_calibration(None);
        assert_eq!(compositor.current_state(), before);

        let _ = compositor.set_active_listener_calibration(Some(sample_calibration()));
        let _ = compositor.revert_listener_calibration();
        assert_eq!(compositor.current_state(), before);
    }

    #[test]
    fn layer0_and_layer2_never_mutate_layer1() {
        let mut compositor = EqCompositor::with_layer1(sample_layer1());
        let layer1_before = compositor.layer1().clone();

        let _ = compositor.set_active_listener_calibration(Some(sample_calibration()));
        let _ = compositor.set_iso226_compensation(55.0, 78.0);
        let _ = compositor.set_anc_compensation(vec![band(FilterType::LowShelf, 60, 2.0, 0.7)]);
        let _ = compositor.clear_iso226_compensation();
        let _ = compositor.clear_anc_compensation();
        let _ = compositor.revert_listener_calibration();

        assert_eq!(compositor.layer1(), &layer1_before);
    }

    #[test]
    fn undo_restores_previous_composed_state_exactly() {
        let mut compositor = EqCompositor::with_layer1(sample_layer1());
        let _ = compositor.set_active_listener_calibration(Some(sample_calibration()));
        let _ = compositor.set_iso226_compensation(55.0, 78.0);
        let before = compositor.current_state();

        let applied = compositor.apply_peq_delta(PeqDelta {
            preamp_delta_db: -1.5,
            bands: vec![band(FilterType::Peaking, 1_000, 2.5, 1.0)],
        });
        assert_ne!(applied, before);

        let restored = compositor.undo_peq_step().expect("one undo step");
        assert_eq!(restored, before);
        assert_eq!(compositor.current_state(), before);
        assert_eq!(compositor.layer1(), &sample_layer1());
    }

    #[test]
    fn undo_stack_is_bounded_to_32_steps() {
        let mut compositor = EqCompositor::new();
        for _ in 0..40 {
            let _ = compositor.apply_peq_delta(PeqDelta {
                preamp_delta_db: 0.1,
                bands: Vec::new(),
            });
        }
        assert_eq!(compositor.undo_depth(), UNDO_STACK_LIMIT);
        for _ in 0..UNDO_STACK_LIMIT {
            assert!(compositor.undo_peq_step().is_some());
        }
        assert!(compositor.undo_peq_step().is_none());
        assert_eq!(compositor.undo_depth(), 0);
    }

    /// Pins the runtime undo-depth helper (and therefore `push_undo`) to the
    /// frozen `dsp_bounds::next_undo_depth` contract over depths `0..=1000`.
    #[test]
    fn next_undo_depth_matches_frozen_contract_over_legal_depths() {
        for depth in 0u32..=1000 {
            let next = next_undo_depth(depth);
            assert!(next <= 32, "depth {depth} produced {next}");
            if depth >= 1 {
                assert!(next >= 1, "depth {depth} produced {next}");
            }
            assert_eq!(
                next,
                depth.saturating_add(1).min(32),
                "depth {depth} is not min(depth + 1, 32)"
            );
            if depth < 1000 {
                assert!(
                    next <= next_undo_depth(depth + 1),
                    "next_undo_depth is not monotone at {depth}"
                );
            }
        }
        assert_eq!(next_undo_depth(u32::MAX), 32);
    }

    #[test]
    fn bypass_is_reversible_and_does_not_mutate_layers() {
        let mut compositor = EqCompositor::with_layer1(sample_layer1());
        let _ = compositor.set_active_listener_calibration(Some(sample_calibration()));
        let active = compositor.current_state();

        let bypassed = compositor.set_bypass(true);
        assert!(bypassed.target.bands.is_empty());
        assert_eq!(bypassed.target.preamp_db, 0.0);
        assert_eq!(bypassed.left_right_balance_db, 0.0);
        assert!(bypassed.fitted_hardware.is_none());
        assert!(compositor.is_bypassed());

        let _ = compositor.set_bypass(false);
        assert_eq!(compositor.current_state(), active);
        assert_eq!(compositor.layer1(), &sample_layer1());
    }

    #[test]
    fn direct_peaking_within_cap_preserves_exact_frequencies() {
        let profile = PeqProfile {
            preamp_db: -3.5,
            bands: vec![
                PeqBand {
                    filter_type: FilterType::Peaking,
                    freq_hz: 129,
                    gain_db: -1.6,
                    q: 0.54,
                },
                PeqBand {
                    filter_type: FilterType::Peaking,
                    freq_hz: 2130,
                    gain_db: 3.6,
                    q: 1.24,
                },
            ],
        };
        let mut compositor = EqCompositor::with_layer1(profile.clone());
        let state = compositor.set_hardware_band_limit(Some(10));
        let hw = state.fitted_hardware.expect("hardware profile");
        assert_eq!(hw.bands.len(), 2);
        assert_eq!(hw.bands[0].freq_hz, 129);
        assert_eq!(hw.bands[1].freq_hz, 2130);
        assert!((hw.preamp_db - (-3.5)).abs() < 1e-6);

        // Adding a shelf forces curve refitting onto peaking hardware bands.
        let mut with_shelf = profile;
        with_shelf.bands.push(PeqBand {
            filter_type: FilterType::LowShelf,
            freq_hz: 66,
            gain_db: 2.0,
            q: 0.70,
        });
        let shelf_state = compositor.set_layer1_profile(with_shelf);
        let fitted = shelf_state.fitted_hardware.expect("refitted profile");
        assert!(fitted.bands.len() <= 10);
        assert!(
            fitted
                .bands
                .iter()
                .all(|b| b.filter_type == FilterType::Peaking)
        );
    }

    #[test]
    fn empty_and_extreme_deltas_stay_legal() {
        let mut compositor = EqCompositor::new();
        let result = compositor.apply_peq_delta(PeqDelta {
            preamp_delta_db: f32::MAX,
            bands: vec![
                band(FilterType::Peaking, 0, f32::MAX, 0.0),
                band(FilterType::LowShelf, u16::MAX, f32::MIN, f32::INFINITY),
            ],
        });
        assert!(result.target.preamp_db.is_finite());
        assert!(result.target.preamp_db <= MAX_PREAMP_DB);
        assert!(result.target.bands.iter().all(band_is_in_range));
        assert_eq!(result.target.bands.len(), 1);
    }

    proptest! {
        #[test]
        fn arbitrary_deltas_produce_legal_targets(
            preamp in proptest::num::f32::ANY,
            bands in prop::collection::vec(
                (
                    prop_oneof![
                        Just(FilterType::Peaking),
                        Just(FilterType::LowShelf),
                        Just(FilterType::HighShelf),
                    ],
                    0u16..=u16::MAX,
                    proptest::num::f32::ANY,
                    proptest::num::f32::ANY,
                ),
                0..8,
            ),
        ) {
            let mut compositor = EqCompositor::new();
            let delta = PeqDelta {
                preamp_delta_db: preamp,
                bands: bands
                    .into_iter()
                    .map(|(filter_type, freq_hz, gain_db, q)| PeqBand {
                        filter_type,
                        freq_hz,
                        gain_db,
                        q,
                    })
                    .collect(),
            };
            let result = compositor.apply_peq_delta(delta);
            prop_assert!(result.target.preamp_db.is_finite());
            for band in &result.target.bands {
                prop_assert!(band_is_in_range(band), "{band:?}");
            }
            prop_assert_eq!(compositor.undo_depth(), 1);
            prop_assert!(compositor.undo_peq_step().is_some());
        }
    }
}
