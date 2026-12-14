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

use std::sync::OnceLock;

use crate::dsp::{
    GRID_POINTS, MAX_FREQ_HZ, MIN_FREQ_HZ, biquad_coefficients, compute_peq_response_on_log_grid,
    log_grid_trig,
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

/// Number of strictly positive candidate gains (`+0.5, +1.0, ..., +12.0 dB`).
/// Because RBJ peaking filters satisfy `|H(-g, w)| = 1 / |H(+g, w)|`, the
/// negative-gain dB responses are exact negations of the positive-gain ones.
const FIT_POS_GAIN_CANDIDATES: usize = (FIT_GAIN_CANDIDATES - 1) / 2;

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

#[derive(Debug)]
struct GainCandidate {
    /// Zero-mean magnitude response `c[k] - mean(c)` on the 128-point log grid.
    centered: [f64; GRID_POINTS],
    /// Sum of squared centered entries `sum_k centered[k]^2`.
    norm_sq: f64,
}

#[derive(Debug)]
struct BandCandidates {
    /// Positive-gain candidates indexed by `[q_index][pos_gain_index]`.
    by_q: Vec<Vec<GainCandidate>>,
}

#[derive(Debug)]
struct BandResponseTable {
    centers: Vec<u16>,
    bands: Vec<BandCandidates>,
}

fn build_band_response_table(band_count: usize) -> BandResponseTable {
    let trig_table = log_grid_trig();
    let centers = fit_center_frequencies(band_count);
    let zero_idx = zero_gain_index();
    let inv_grid = 1.0 / GRID_POINTS as f64;

    let mut bands = Vec::with_capacity(centers.len());
    for &center in &centers {
        let mut by_q = Vec::with_capacity(FIT_Q_CANDIDATES.len());
        for q in FIT_Q_CANDIDATES {
            let mut per_pos_gain = Vec::with_capacity(FIT_POS_GAIN_CANDIDATES);
            for pos_idx in 0..FIT_POS_GAIN_CANDIDATES {
                let gain = gain_for_index(zero_idx + 1 + pos_idx);
                let mut raw = [0.0_f64; GRID_POINTS];
                if let Some(coefficients) =
                    biquad_coefficients(FilterType::Peaking, f64::from(center), gain, q)
                {
                    for (slot, trig) in raw.iter_mut().zip(trig_table.iter()) {
                        *slot = coefficients.magnitude_db_precomputed(
                            trig.sin_w,
                            trig.cos_w,
                            trig.sin_2w,
                            trig.cos_2w,
                        );
                    }
                }
                let mean = raw.iter().sum::<f64>() * inv_grid;
                let mut centered = [0.0_f64; GRID_POINTS];
                let mut norm_sq = 0.0_f64;
                for (slot, &val) in centered.iter_mut().zip(raw.iter()) {
                    let c = val - mean;
                    *slot = c;
                    norm_sq += c * c;
                }
                per_pos_gain.push(GainCandidate { centered, norm_sq });
            }
            by_q.push(per_pos_gain);
        }
        bands.push(BandCandidates { by_q });
    }

    BandResponseTable { centers, bands }
}

fn band_response_table(band_count: usize) -> Option<&'static BandResponseTable> {
    static CACHE: [OnceLock<BandResponseTable>; MAX_FIT_BANDS] =
        [const { OnceLock::new() }; MAX_FIT_BANDS];
    let slot = band_count.checked_sub(1).and_then(|idx| CACHE.get(idx))?;
    Some(slot.get_or_init(|| build_band_response_table(band_count)))
}

fn target_curve_on_log_grid(layers: &[PeqProfile]) -> [f64; GRID_POINTS] {
    let mut target = [0.0_f64; GRID_POINTS];
    for layer in layers {
        let response = compute_peq_response_on_log_grid(layer);
        for (slot, &value) in target.iter_mut().zip(response.iter()) {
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

fn apply_band_response(
    residual: &mut [f64; GRID_POINTS],
    band_candidates: &BandCandidates,
    q_index: usize,
    gain_index: usize,
    sign: f64,
) {
    let zero_idx = zero_gain_index();
    let (pos_idx, effective_sign) = if gain_index > zero_idx {
        (gain_index - zero_idx - 1, sign)
    } else if gain_index < zero_idx {
        (zero_idx - gain_index - 1, -sign)
    } else {
        return;
    };

    if let Some(candidate) = band_candidates
        .by_q
        .get(q_index)
        .and_then(|q_list| q_list.get(pos_idx))
    {
        for (slot, &val) in residual.iter_mut().zip(candidate.centered.iter()) {
            *slot += effective_sign * val;
        }
    }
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
    let target = target_curve_on_log_grid(layers);
    let band_count = fitted_band_count(max_hardware_bands);
    let Some(table) = band_response_table(band_count) else {
        return preamp_only(&target);
    };

    let zero_idx = zero_gain_index();
    let inv_grid = 1.0 / GRID_POINTS as f64;
    let mut selected = [(DEFAULT_Q_INDEX, zero_idx); MAX_FIT_BANDS];
    let mut residual = target;

    for _ in 0..FIT_SWEEPS {
        let mut changed = false;
        for (band_index, band_candidates) in table.bands.iter().enumerate() {
            let (current_q, current_gain) = selected
                .get(band_index)
                .copied()
                .unwrap_or((DEFAULT_Q_INDEX, zero_idx));

            // Remove the current band's contribution from the running residual.
            apply_band_response(&mut residual, band_candidates, current_q, current_gain, 1.0);

            // Center the residual once per band visit.
            let r_mean = residual.iter().sum::<f64>() * inv_grid;
            let mut r_tilde = [0.0_f64; GRID_POINTS];
            let mut r_norm_sq = 0.0_f64;
            for (slot, &r_val) in r_tilde.iter_mut().zip(residual.iter()) {
                let c = r_val - r_mean;
                *slot = c;
                r_norm_sq += c * c;
            }

            let mut best_q = current_q;
            let mut best_gain = current_gain;
            let mut best_error = f64::INFINITY;

            for (q_index, q_candidates) in band_candidates.by_q.iter().enumerate() {
                let mut dots = [0.0_f64; FIT_POS_GAIN_CANDIDATES];
                for (dot_slot, candidate) in dots.iter_mut().zip(q_candidates.iter()) {
                    let mut dot = 0.0_f64;
                    for (&r_val, &c_val) in r_tilde.iter().zip(candidate.centered.iter()) {
                        dot += r_val * c_val;
                    }
                    *dot_slot = dot;
                }

                // Evaluate negative gains in ascending order (-12.0 .. -0.5 dB).
                for (neg_index, (&dot, candidate)) in
                    dots.iter().zip(q_candidates.iter()).rev().enumerate()
                {
                    let error = r_norm_sq + 2.0 * dot + candidate.norm_sq;
                    if error < best_error - 1.0e-12 {
                        best_error = error;
                        best_q = q_index;
                        best_gain = neg_index;
                    }
                }

                // Evaluate zero gain (0.0 dB).
                if r_norm_sq < best_error - 1.0e-12 {
                    best_error = r_norm_sq;
                    best_q = q_index;
                    best_gain = zero_idx;
                }

                // Evaluate positive gains in ascending order (+0.5 .. +12.0 dB).
                for (pos_idx, (&dot, candidate)) in dots.iter().zip(q_candidates.iter()).enumerate()
                {
                    let error = r_norm_sq - 2.0 * dot + candidate.norm_sq;
                    if error < best_error - 1.0e-12 {
                        best_error = error;
                        best_q = q_index;
                        best_gain = zero_idx + 1 + pos_idx;
                    }
                }
            }

            // Re-apply the chosen band's contribution to the running residual.
            apply_band_response(&mut residual, band_candidates, best_q, best_gain, -1.0);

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

    let bands: Vec<PeqBand> = table
        .centers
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
    let fitted_response = compute_peq_response_on_log_grid(&fitted);
    let residual_sum: f64 = target
        .iter()
        .zip(fitted_response.iter())
        .map(|(target_value, fitted_value)| target_value - fitted_value)
        .sum();
    let preamp = (residual_sum * inv_grid).clamp(-PREAMP_LIMIT_DB, PREAMP_LIMIT_DB);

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
        let target_response = target_curve_on_log_grid(target);
        let fitted_response = compute_peq_response_on_log_grid(fitted);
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

    #[test]
    #[ignore = "release-mode latency benchmark; run with `cargo test --release -p jericho-core bench_fit_composite_latency -- --ignored --nocapture`"]
    fn bench_fit_composite_latency() {
        let mut seed: u64 = 0x5EED_F00D_CAFE_BABE;
        let mut next_u64 = || {
            seed ^= seed << 13;
            seed ^= seed >> 7;
            seed ^= seed << 17;
            seed
        };

        let mut cases = Vec::with_capacity(64);
        for case_idx in 0..64 {
            let max_bands = (5 + (case_idx % 12)) as u8; // 5..=16
            let total_deltas = 5 + (next_u64() as usize % 36); // 5..=40
            let mut layers = vec![
                PeqProfile {
                    preamp_db: -1.5,
                    bands: Vec::new(),
                },
                PeqProfile {
                    preamp_db: 0.0,
                    bands: Vec::new(),
                },
                PeqProfile {
                    preamp_db: -0.5,
                    bands: Vec::new(),
                },
            ];
            for d in 0..total_deltas {
                let layer_idx = d % 3;
                let filter_type = match next_u64() % 3 {
                    0 => FilterType::Peaking,
                    1 => FilterType::LowShelf,
                    _ => FilterType::HighShelf,
                };
                let freq_hz = (20 + (next_u64() % 19_981)) as u16;
                let gain_db = ((next_u64() % 241) as f32 - 120.0) / 10.0;
                let q = 0.5 + ((next_u64() % 25) as f32) / 10.0;
                layers[layer_idx].bands.push(PeqBand {
                    filter_type,
                    freq_hz,
                    gain_db,
                    q,
                });
            }
            cases.push((layers, max_bands));
        }

        let mut durations_us = Vec::with_capacity(cases.len());
        let mut max_err_db = 0.0_f64;
        for (layers, max_bands) in &cases {
            let start = std::time::Instant::now();
            let fitted = std::hint::black_box(fit_composite_to_hardware_bands(
                std::hint::black_box(layers),
                *max_bands,
            ));
            let elapsed_us = start.elapsed().as_micros();
            durations_us.push(elapsed_us);
            assert!(fitted.bands.len() <= usize::from(*max_bands));
            max_err_db = max_err_db.max(max_abs_error(layers, &fitted));
        }

        durations_us.sort_unstable();
        let median_us = durations_us[durations_us.len() / 2];
        let p95_us = durations_us[(durations_us.len() * 95) / 100];
        let max_us = durations_us[durations_us.len() - 1];
        println!(
            "fit_composite_to_hardware_bands (n={}): median={} us ({:.3} ms), p95={} us ({:.3} ms), max={} us ({:.3} ms), worst_err={:.3} dB",
            durations_us.len(),
            median_us,
            median_us as f64 / 1000.0,
            p95_us,
            p95_us as f64 / 1000.0,
            max_us,
            max_us as f64 / 1000.0,
            max_err_db
        );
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
