//! Deterministic hardware biquad curve refitter.
//!
//! The 3-layer virtual stack can contain far more filters than the earbuds'
//! shared stereo PEQ (five bands on Space Travel Gen 1). This module evaluates
//! the summed target magnitude on the 128-point log grid from
//! [`crate::dsp::log_frequency_grid`] and fits at most `max_hardware_bands`
//! peaking sections with a deterministic coordinate-descent least-squares
//! search.
//!
//! # Determinism
//!
//! * There is no RNG and no clock access.
//! * Centre frequencies are a fixed log-spaced set returned by
//!   [`fit_center_frequencies`].
//! * Every band is a `Peaking` section; the quality factor is chosen from the
//!   fixed deterministic set [`FIT_Q_CANDIDATES`].
//! * Candidate gains are the fixed grid `-12.0, -11.5, ..., +12.0 dB`, held as
//!   integer deci-dB and clamped through [`clamp_gain_deci_db`] before the
//!   single conversion to `f32`.
//! * Bands are visited in centre-frequency order and ties keep the earlier
//!   candidate. Repeated calls with identical input therefore return
//!   bit-identical output.
//!
//! # Preamp
//!
//! The band gains minimise the variance of the residual, which is independent
//! of a constant offset. The global preamp is then fitted as the mean residual
//! and clamped to `[-24, +24] dB` as a safety bound. Band gains are always
//! hard-clamped to `[-12.0, +12.0] dB`.

use crate::dsp::{
    MAX_FREQ_HZ, MIN_FREQ_HZ, biquad_coefficients, compute_peq_response_db, log_frequency_grid,
};
use crate::peq::{FilterType, PeqBand, PeqProfile};

/// Upper bound on the number of fitted hardware bands. Requests above this
/// are clamped (never exceeded); five bands is the only verified hardware cap
/// in `PROTOCOL_VECTORS.md`.
pub const MAX_FIT_BANDS: usize = 16;

/// Quality factor used by every fitted peaking section when it is first
/// created and the default candidate index.
pub const FIT_Q: f32 = 1.0;

/// Deterministic quality-factor candidates explored by the optimizer.
pub const FIT_Q_CANDIDATES: [f64; 5] = [0.5, 0.7, 1.0, 1.5, 2.0];

/// Index of [`FIT_Q`] in [`FIT_Q_CANDIDATES`].
const DEFAULT_Q_INDEX: usize = 2;

/// Lowest candidate gain in integer deci-dB (`-12.0 dB`).
const FIT_GAIN_MIN_DECI_DB: i32 = -120;

/// Highest candidate gain in integer deci-dB (`+12.0 dB`).
const FIT_GAIN_MAX_DECI_DB: i32 = 120;

/// Candidate gain step in integer deci-dB (`0.5 dB`).
const FIT_GAIN_STEP_DECI_DB: i32 = 5;

/// Number of candidate gains on `[-120, +120]` at [`FIT_GAIN_STEP_DECI_DB`].
const FIT_GAIN_CANDIDATES: usize = 49;

/// Maximum coordinate-descent sweeps.
const FIT_SWEEPS: usize = 8;

/// Safety bound on the fitted global preamp.
const PREAMP_LIMIT_DB: f64 = 24.0;

/// Fixed, deterministic log-spaced centre frequencies.
///
/// The centres are placed at the midpoints of `count` equal log intervals
/// between 20 Hz and 20 kHz, i.e.
/// `f_i = 20 * (1000)^((i + 0.5) / count)`. For five bands this yields
/// approximately `40, 159, 632, 2518, 10024 Hz` — the endpoints are avoided
/// deliberately because a band centred exactly at 20 Hz or 20 kHz spends most
/// of its shape outside the audible band.
#[must_use]
pub fn fit_center_frequencies(count: usize) -> Vec<u16> {
    (0..count)
        .map(|index| {
            let position = (index as f64 + 0.5) / count as f64;
            let center = MIN_FREQ_HZ * (MAX_FREQ_HZ / MIN_FREQ_HZ).powf(position);
            center.round().clamp(MIN_FREQ_HZ, MAX_FREQ_HZ) as u16
        })
        .collect()
}

fn gain_deci_db_for_index(index: usize) -> i32 {
    FIT_GAIN_MIN_DECI_DB + (index as i32) * FIT_GAIN_STEP_DECI_DB
}

fn gain_for_index(index: usize) -> f64 {
    f64::from(gain_deci_db_for_index(index)) / 10.0
}

/// Clamp one band gain into the hardware range in integer deci-dB.
///
/// This is the runtime twin of the frozen `dsp_bounds::clamp_gain_deci_db`
/// contract (`crates/jericho-core/verus/dsp_bounds/spec.rs`): the result is
/// always inside `[-120, 120]`, equals `g.clamp(-120, 120)`, and the clamp is
/// idempotent. `fit_composite_to_hardware_bands` computes every emitted band
/// gain in deci-dB and passes it through this helper before the single
/// conversion to `f32`.
#[must_use]
pub fn clamp_gain_deci_db(g: i32) -> i32 {
    g.clamp(FIT_GAIN_MIN_DECI_DB, FIT_GAIN_MAX_DECI_DB)
}

/// Number of hardware bands to emit for a request: `min(requested, MAX_FIT_BANDS)`.
///
/// This is the runtime twin of the frozen `dsp_bounds::fitted_band_count`
/// contract (`crates/jericho-core/verus/dsp_bounds/spec.rs`); every request is
/// capped at [`MAX_FIT_BANDS`] and never exceeded.
#[must_use]
pub fn fitted_band_count(requested: u8) -> usize {
    usize::from(requested).min(MAX_FIT_BANDS)
}

/// Sanitize a vector of band gains (in integer deci-dB) against a device
/// profile's verified hardware band cap (`AGENTS.md` §3.2).
///
/// This is the runtime twin of `DspBoundsSpec::sanitize_hardware_bands` in
/// `crates/jericho-core/verus/dsp_bounds/spec.rs`:
/// * When `profile_band_cap` is `None` (unverified hardware band count),
///   returns an empty vector (fail-closed).
/// * When `profile_band_cap` is `Some(cap)`, truncates to
///   `min(gains_deci_db.len(), fitted_band_count(cap))` and clamps every gain
///   via [`clamp_gain_deci_db`] into `[-120, 120]` deci-dB (`[-12.0, +12.0] dB`).
#[must_use]
pub fn sanitize_hardware_bands(
    gains_deci_db: &[i32],
    profile_band_cap: Option<u8>,
) -> Vec<i32> {
    let Some(cap) = profile_band_cap else {
        return Vec::new();
    };
    let limit = fitted_band_count(cap).min(gains_deci_db.len());
    gains_deci_db
        .iter()
        .take(limit)
        .map(|&g| clamp_gain_deci_db(g))
        .collect()
}

fn zero_gain_index() -> usize {
    (FIT_GAIN_CANDIDATES - 1) / 2
}

fn target_curve(layers: &[PeqProfile], grid: &[f64]) -> Vec<f64> {
    let mut target = vec![0.0; grid.len()];
    for layer in layers {
        let response = compute_peq_response_db(layer, grid);
        for (slot, value) in target.iter_mut().zip(response.iter()) {
            *slot += value;
        }
    }
    for value in &mut target {
        if !value.is_finite() {
            *value = 0.0;
        }
    }
    target
}

fn preamp_only(target: &[f64]) -> PeqProfile {
    let mean = if target.is_empty() {
        0.0
    } else {
        target.iter().sum::<f64>() / target.len() as f64
    };
    PeqProfile {
        preamp_db: mean.clamp(-PREAMP_LIMIT_DB, PREAMP_LIMIT_DB) as f32,
        bands: Vec::new(),
    }
}

/// Fit the summed target of `layers` onto at most `max_hardware_bands`
/// peaking bands.
///
/// The returned profile always has at most `max_hardware_bands` bands (and at
/// most [`MAX_FIT_BANDS`]), every band gain is inside `[-12, +12] dB`, and
/// every output is finite. `max_hardware_bands == 0` returns a preamp-only
/// profile. An empty or flat target returns flat bands.
#[must_use]
pub fn fit_composite_to_hardware_bands(
    layers: &[PeqProfile],
    max_hardware_bands: u8,
) -> PeqProfile {
    let grid = log_frequency_grid();
    let target = target_curve(layers, &grid);
    let band_count = fitted_band_count(max_hardware_bands);
    if band_count == 0 {
        return preamp_only(&target);
    }

    let centers = fit_center_frequencies(band_count);
    let mut responses: Vec<Vec<Vec<Vec<f64>>>> = Vec::with_capacity(centers.len());
    for center in &centers {
        let mut per_q: Vec<Vec<Vec<f64>>> = Vec::with_capacity(FIT_Q_CANDIDATES.len());
        for q in FIT_Q_CANDIDATES {
            let mut per_gain: Vec<Vec<f64>> = Vec::with_capacity(FIT_GAIN_CANDIDATES);
            for index in 0..FIT_GAIN_CANDIDATES {
                let gain = gain_for_index(index);
                let coefficients =
                    biquad_coefficients(FilterType::Peaking, f64::from(*center), gain, q);
                let response = match coefficients {
                    Some(coefficients) => grid
                        .iter()
                        .map(|&freq_hz| coefficients.magnitude_db(freq_hz))
                        .collect(),
                    None => vec![0.0; grid.len()],
                };
                per_gain.push(response);
            }
            per_q.push(per_gain);
        }
        responses.push(per_q);
    }

    let mut selected: Vec<(usize, usize)> = vec![(DEFAULT_Q_INDEX, zero_gain_index()); band_count];
    for _ in 0..FIT_SWEEPS {
        let mut changed = false;
        for (band_index, band_responses) in responses.iter().enumerate() {
            let (current_q, current_gain) = selected
                .get(band_index)
                .copied()
                .unwrap_or((DEFAULT_Q_INDEX, zero_gain_index()));
            let mut residual = target.clone();
            for (other_index, other_band) in responses.iter().enumerate() {
                if other_index == band_index {
                    continue;
                }
                let (other_q, other_gain) = selected
                    .get(other_index)
                    .copied()
                    .unwrap_or((DEFAULT_Q_INDEX, zero_gain_index()));
                if let Some(other_response) = other_band
                    .get(other_q)
                    .and_then(|responses_for_q| responses_for_q.get(other_gain))
                {
                    for (slot, value) in residual.iter_mut().zip(other_response.iter()) {
                        *slot -= value;
                    }
                }
            }

            let mut best_q = current_q;
            let mut best_gain = current_gain;
            let mut best_error = f64::INFINITY;
            for (q_index, responses_for_q) in band_responses.iter().enumerate() {
                for (candidate_index, candidate_response) in responses_for_q.iter().enumerate() {
                    let mut sum = 0.0;
                    let mut sum_sq = 0.0;
                    let mut count = 0usize;
                    for (residual_value, candidate_value) in
                        residual.iter().zip(candidate_response.iter())
                    {
                        let difference = residual_value - candidate_value;
                        sum += difference;
                        sum_sq += difference * difference;
                        count += 1;
                    }
                    if count == 0 {
                        continue;
                    }
                    let error = sum_sq - sum * sum / count as f64;
                    if error < best_error - 1.0e-12 {
                        best_error = error;
                        best_q = q_index;
                        best_gain = candidate_index;
                    }
                }
            }

            if best_q != current_q || best_gain != current_gain {
                if let Some(slot) = selected.get_mut(band_index) {
                    *slot = (best_q, best_gain);
                }
                changed = true;
            }
        }
        if !changed {
            break;
        }
    }

    let bands: Vec<PeqBand> = centers
        .iter()
        .zip(selected.iter())
        .map(|(center, (q_index, gain_index))| {
            let gain_deci_db = clamp_gain_deci_db(gain_deci_db_for_index(*gain_index));
            let q = FIT_Q_CANDIDATES
                .get(*q_index)
                .copied()
                .unwrap_or(f64::from(FIT_Q));
            PeqBand {
                filter_type: FilterType::Peaking,
                freq_hz: *center,
                gain_db: gain_deci_db as f32 / 10.0,
                q: q as f32,
            }
        })
        .collect();

    let fitted = PeqProfile {
        preamp_db: 0.0,
        bands,
    };
    let fitted_response = compute_peq_response_db(&fitted, &grid);
    let residual_sum: f64 = target
        .iter()
        .zip(fitted_response.iter())
        .map(|(target_value, fitted_value)| target_value - fitted_value)
        .sum();
    let preamp = (residual_sum / grid.len() as f64).clamp(-PREAMP_LIMIT_DB, PREAMP_LIMIT_DB);

    PeqProfile {
        preamp_db: preamp as f32,
        bands: fitted.bands,
    }
}

#[cfg(test)]
mod tests {
    use proptest::prelude::*;

    use super::*;

    fn band(filter_type: FilterType, freq_hz: u16, gain_db: f32, q: f32) -> PeqBand {
        PeqBand {
            filter_type,
            freq_hz,
            gain_db,
            q,
        }
    }

    fn smooth_target() -> Vec<PeqProfile> {
        vec![PeqProfile {
            preamp_db: -1.5,
            bands: vec![
                band(FilterType::LowShelf, 80, 4.0, 0.707_106_77),
                band(FilterType::HighShelf, 9_000, 2.5, 0.707_106_77),
            ],
        }]
    }

    fn three_band_target() -> Vec<PeqProfile> {
        vec![PeqProfile {
            preamp_db: -1.5,
            bands: vec![
                band(FilterType::LowShelf, 80, 4.0, 0.707_106_77),
                band(FilterType::Peaking, 1_200, -3.0, 1.0),
                band(FilterType::HighShelf, 9_000, 2.5, 0.707_106_77),
            ],
        }]
    }

    fn max_abs_error(target: &[PeqProfile], fitted: &PeqProfile) -> f64 {
        let grid = log_frequency_grid();
        let target_response = target_curve(target, &grid);
        let fitted_response = compute_peq_response_db(fitted, &grid);
        target_response
            .iter()
            .zip(fitted_response.iter())
            .map(|(target_value, fitted_value)| (target_value - fitted_value).abs())
            .fold(0.0_f64, f64::max)
    }

    #[test]
    fn center_frequencies_are_deterministic_and_in_range() {
        let centers = fit_center_frequencies(5);
        assert_eq!(centers, vec![40, 159, 632, 2_518, 10_024]);
        assert!(centers.iter().all(|freq| (20..=20_000).contains(freq)));
        assert!(fit_center_frequencies(0).is_empty());
    }

    #[test]
    fn smooth_target_fits_with_small_max_error() {
        let target = smooth_target();
        let fitted = fit_composite_to_hardware_bands(&target, 5);
        assert_eq!(fitted.bands.len(), 5);
        assert_eq!(fitted.bands[0].filter_type, FilterType::Peaking);
        let error = max_abs_error(&target, &fitted);
        assert!(error <= 1.0, "max error {error} dB");
    }

    #[test]
    fn smooth_three_band_target_fits_within_two_db() {
        let target = three_band_target();
        let fitted = fit_composite_to_hardware_bands(&target, 5);
        let error = max_abs_error(&target, &fitted);
        assert!(error <= 2.0, "max error {error} dB");
    }

    #[test]
    fn repeated_calls_are_bit_identical() {
        let target = smooth_target();
        let first = fit_composite_to_hardware_bands(&target, 5);
        let second = fit_composite_to_hardware_bands(&target, 5);
        assert_eq!(first, second);
        assert_eq!(first.preamp_db.to_bits(), second.preamp_db.to_bits());
        for (left, right) in first.bands.iter().zip(second.bands.iter()) {
            assert_eq!(left.gain_db.to_bits(), right.gain_db.to_bits());
            assert_eq!(left.freq_hz, right.freq_hz);
        }
    }

    #[test]
    fn zero_bands_request_returns_preamp_only() {
        let target = smooth_target();
        let fitted = fit_composite_to_hardware_bands(&target, 0);
        assert!(fitted.bands.is_empty());
        assert!(fitted.preamp_db.is_finite());
    }

    #[test]
    fn empty_target_returns_flat_profile() {
        let fitted = fit_composite_to_hardware_bands(&[], 5);
        assert_eq!(fitted.preamp_db, 0.0);
        assert!(fitted.bands.iter().all(|band| band.gain_db == 0.0));
    }

    #[test]
    fn band_count_never_exceeds_request_or_cap() {
        let target = smooth_target();
        for request in [1u8, 2, 5, 16, 64, 255] {
            let fitted = fit_composite_to_hardware_bands(&target, request);
            let expected = usize::from(request).min(MAX_FIT_BANDS);
            assert_eq!(fitted.bands.len(), expected, "request {request}");
        }
    }

    /// Pins the runtime clamp to the frozen `dsp_bounds::clamp_gain_deci_db`
    /// contract over every gain in the legal probe domain `[-200, 200]`.
    #[test]
    fn clamp_gain_deci_db_matches_frozen_contract_over_legal_gains() {
        for gain in -200i32..=200 {
            let clamped = clamp_gain_deci_db(gain);
            assert!(
                (-120..=120).contains(&clamped),
                "gain {gain} clamped to {clamped}, outside [-120, 120]"
            );
            assert_eq!(
                clamped,
                gain.clamp(-120, 120),
                "gain {gain} is not clamp(g, -120, 120)"
            );
            assert_eq!(
                clamp_gain_deci_db(clamped),
                clamped,
                "clamp is not idempotent at {gain}"
            );
        }
    }

    /// Pins the runtime band-count helper to the frozen
    /// `dsp_bounds::fitted_band_count` contract over every `u8` request.
    #[test]
    fn fitted_band_count_matches_frozen_contract_over_all_u8() {
        for requested in 0u8..=u8::MAX {
            let count = fitted_band_count(requested);
            assert!(
                count <= usize::from(requested),
                "request {requested} emitted {count} bands"
            );
            assert!(count <= 16, "request {requested} exceeded the 16-band cap");
            assert_eq!(
                count,
                usize::from(requested).min(16),
                "request {requested} is not min(requested, 16)"
            );
        }
    }

    #[test]
    fn fitted_bands_are_always_legal() {
        let target = smooth_target();
        let fitted = fit_composite_to_hardware_bands(&target, 5);
        for band in &fitted.bands {
            assert!(band.gain_db.is_finite());
            assert!((-12.0..=12.0).contains(&band.gain_db));
            assert!((20..=20_000).contains(&band.freq_hz));
            assert!((0.1..=10.0).contains(&band.q));
        }
    }

    proptest! {
        #![proptest_config(ProptestConfig::with_cases(64))]

        #[test]
        fn fit_is_deterministic_and_legal_for_arbitrary_input(
            max_bands in 0u8..=16,
            layer_count in 0usize..3,
            bands in prop::collection::vec(
                (
                    prop_oneof![
                        Just(FilterType::Peaking),
                        Just(FilterType::LowShelf),
                        Just(FilterType::HighShelf),
                    ],
                    20u16..=20_000,
                    -1.0e6f32..1.0e6,
                    -1.0e6f32..1.0e6,
                ),
                0..4,
            ),
        ) {
            let mut layers = Vec::new();
            for _ in 0..layer_count {
                layers.push(PeqProfile {
                    preamp_db: -1.0,
                    bands: bands
                        .iter()
                        .map(|&(filter_type, freq_hz, gain_db, q)| PeqBand {
                            filter_type,
                            freq_hz,
                            gain_db,
                            q,
                        })
                        .collect(),
                });
            }
            let first = fit_composite_to_hardware_bands(&layers, max_bands);
            let second = fit_composite_to_hardware_bands(&layers, max_bands);
            prop_assert_eq!(&first, &second);
            prop_assert!(first.bands.len() <= usize::from(max_bands).min(MAX_FIT_BANDS));
            prop_assert!(first.preamp_db.is_finite());
            for band in &first.bands {
                prop_assert!(band.gain_db.is_finite());
                prop_assert!((-12.0..=12.0).contains(&band.gain_db));
                prop_assert!((20..=20_000).contains(&band.freq_hz));
                prop_assert!((0.1..=10.0).contains(&band.q));
            }
        }

        /// Pins `sanitize_hardware_bands` to `DspBoundsSpec::sanitize_hardware_bands`
        /// in `crates/jericho-core/verus/dsp_bounds/spec.rs`.
        #[test]
        fn sanitize_hardware_bands_matches_frozen_contract(
            gains in prop::collection::vec(-1000i32..=1000i32, 0..32),
            profile_band_cap in prop::option::of(any::<u8>()),
        ) {
            let out = sanitize_hardware_bands(&gains, profile_band_cap);
            match profile_band_cap {
                None => prop_assert!(out.is_empty()),
                Some(cap) => {
                    let expected_len = gains.len().min(fitted_band_count(cap));
                    prop_assert_eq!(out.len(), expected_len);
                    prop_assert!(out.len() <= usize::from(cap));
                    prop_assert!(out.len() <= MAX_FIT_BANDS);
                    prop_assert!(out.len() <= gains.len());
                    for (i, &g) in out.iter().enumerate() {
                        prop_assert!((-120..=120).contains(&g));
                        prop_assert_eq!(g, clamp_gain_deci_db(gains[i]));
                    }
                }
            }
        }
    }
}
