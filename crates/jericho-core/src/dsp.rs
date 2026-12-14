//! Biquad coefficient computation and magnitude-response evaluation.
//!
//! This module is the numeric backbone of the 3-layer PEQ engine: every
//! virtual [`crate::peq::PeqBand`] is a second-order section (biquad) whose
//! complex magnitude response is summed on a log-spaced frequency grid.
//!
//! # Modelling assumptions
//!
//! * **Sample rate:** the coefficients assume a 48 kHz sample rate, the rate
//!   used by the Android `DynamicsProcessing` / A2DP pipeline. A different
//!   rate only changes the frequency prewarping; it is exposed as
//!   [`SAMPLE_RATE_HZ`] so a future platform shell can re-derive it.
//! * **Filter design:** the audio-EQ cookbook recipes from Robert Bristow-
//!   Johnson ("RBJ Audio EQ Cookbook", 2 December 2005), with the standard
//!   bilinear-transform frequency prewarping `w0 = 2 * pi * f0 / fs`.
//! * **Shelves:** the RBJ shelf recipes are parameterised by a slope `S`;
//!   this crate exposes the equivalent `Q` form by using
//!   `alpha = sin(w0) / (2 Q)`. `Q = 1/sqrt(2)` therefore reproduces the RBJ
//!   `S = 1` shelf shape used by the calibration and ISO 226 layers.
//!
//! # RBJ formulas implemented
//!
//! All sections share `w0`, `cos(w0)`, `sin(w0)`, `alpha`, and
//! `A = 10^(gain_db / 40)`.
//!
//! ```text
//! Peaking:     b0 = 1 + alpha*A        a0 = 1 + alpha/A
//!              b1 = -2 cos(w0)         a1 = -2 cos(w0)
//!              b2 = 1 - alpha*A        a2 = 1 - alpha/A
//!
//! LowShelf:    b0 =    A[(A+1) - (A-1)cos(w0) + 2 sqrt(A) alpha]
//!              b1 =  2A[(A-1) - (A+1)cos(w0)]
//!              b2 =    A[(A+1) - (A-1)cos(w0) - 2 sqrt(A) alpha]
//!              a0 =       (A+1) + (A-1)cos(w0) + 2 sqrt(A) alpha
//!              a1 =   -2[(A-1) + (A+1)cos(w0)]
//!              a2 =       (A+1) + (A-1)cos(w0) - 2 sqrt(A) alpha
//!
//! HighShelf:   b0 =    A[(A+1) + (A-1)cos(w0) + 2 sqrt(A) alpha]
//!              b1 = -2A[(A-1) + (A+1)cos(w0)]
//!              b2 =    A[(A+1) + (A-1)cos(w0) - 2 sqrt(A) alpha]
//!              a0 =       (A+1) - (A-1)cos(w0) + 2 sqrt(A) alpha
//!              a1 =    2[(A-1) - (A+1)cos(w0)]
//!              a2 =       (A+1) - (A-1)cos(w0) - 2 sqrt(A) alpha
//! ```
//!
//! The coefficient set is normalised by `a0` before it is stored, and the
//! magnitude response at frequency `f` is evaluated on the unit circle:
//!
//! ```text
//! |H(e^jw)| = |b0 + b1 e^-jw + b2 e^-2jw| / |1 + a1 e^-jw + a2 e^-2jw|
//! dB        = 20 log10(|H|)
//! ```

use std::f64::consts::PI;
use std::sync::OnceLock;

use crate::peq::{FilterType, PeqBand, PeqProfile};

/// Sample rate assumed by [`biquad_coefficients`].
pub const SAMPLE_RATE_HZ: f64 = 48_000.0;

/// Lowest frequency in the analysis grid and the legal PEQ range.
pub const MIN_FREQ_HZ: f64 = 20.0;

/// Highest frequency in the analysis grid and the legal PEQ range.
pub const MAX_FREQ_HZ: f64 = 20_000.0;

/// Number of points in the log-spaced analysis grid.
pub const GRID_POINTS: usize = 128;

/// Minimum legal band gain in dB.
pub const MIN_GAIN_DB: f32 = -12.0;

/// Maximum legal band gain in dB.
pub const MAX_GAIN_DB: f32 = 12.0;

/// Minimum legal quality factor.
pub const MIN_Q: f32 = 0.1;

/// Maximum legal quality factor.
pub const MAX_Q: f32 = 10.0;

/// Nyquist frequency for [`SAMPLE_RATE_HZ`].
const NYQUIST_HZ: f64 = SAMPLE_RATE_HZ / 2.0;

/// Clamp for frequency evaluation so `w` never lands exactly on a singularity.
const MIN_EVAL_FREQ_HZ: f64 = 1.0e-3;

/// Hard ceiling on any single magnitude value, keeping every public result
/// finite even for pathological profiles.
const MAX_RESPONSE_DB: f64 = 240.0;

/// Normalised biquad coefficients (`a0` divided out).
///
/// The transfer function is
/// `H(z) = (b0 + b1 z^-1 + b2 z^-2) / (1 + a1 z^-1 + a2 z^-2)`.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct BiquadCoefficients {
    /// Feed-forward `z^0` coefficient.
    pub b0: f64,
    /// Feed-forward `z^-1` coefficient.
    pub b1: f64,
    /// Feed-forward `z^-2` coefficient.
    pub b2: f64,
    /// Feedback `z^-1` coefficient (the denominator's `a0` is always 1).
    pub a1: f64,
    /// Feedback `z^-2` coefficient.
    pub a2: f64,
}

impl BiquadCoefficients {
    /// Complex magnitude response in dB at a precomputed `(sin(w), cos(w), sin(2w), cos(2w))` point.
    #[must_use]
    pub(crate) fn magnitude_db_precomputed(
        &self,
        sin_w: f64,
        cos_w: f64,
        sin_2w: f64,
        cos_2w: f64,
    ) -> f64 {
        // b0 + b1 e^-jw + b2 e^-2jw
        let num_re = self.b0 + self.b1 * cos_w + self.b2 * cos_2w;
        let num_im = -(self.b1 * sin_w + self.b2 * sin_2w);
        // 1 + a1 e^-jw + a2 e^-2jw
        let den_re = 1.0 + self.a1 * cos_w + self.a2 * cos_2w;
        let den_im = -(self.a1 * sin_w + self.a2 * sin_2w);

        let num_sq = num_re * num_re + num_im * num_im;
        let den_sq = den_re * den_re + den_im * den_im;
        if !num_sq.is_finite() || !den_sq.is_finite() {
            return 0.0;
        }

        let ratio = num_sq.max(1.0e-300) / den_sq.max(1.0e-300);
        let db = 10.0 * ratio.log10();
        if db.is_finite() {
            db.clamp(-MAX_RESPONSE_DB, MAX_RESPONSE_DB)
        } else {
            0.0
        }
    }

    /// Complex magnitude response in dB at `freq_hz`.
    ///
    /// The result is always finite. Frequencies outside `(0, Nyquist)` are
    /// clamped into the safe evaluation interval; a degenerate denominator
    /// (which cannot occur for a valid RBJ section) yields `0 dB`.
    #[must_use]
    pub fn magnitude_db(&self, freq_hz: f64) -> f64 {
        if !freq_hz.is_finite() {
            return 0.0;
        }
        let safe_freq = freq_hz.clamp(MIN_EVAL_FREQ_HZ, NYQUIST_HZ * (1.0 - 1.0e-9));
        let w = 2.0 * PI * safe_freq / SAMPLE_RATE_HZ;
        let (sin_w, cos_w) = w.sin_cos();
        let (sin_2w, cos_2w) = (2.0 * w).sin_cos();
        self.magnitude_db_precomputed(sin_w, cos_w, sin_2w, cos_2w)
    }
}

/// Compute normalised RBJ biquad coefficients.
///
/// Returns `None` when any parameter is non-finite, when `freq_hz` is outside
/// `(0, Nyquist)`, or when `q <= 0`; callers must treat `None` as a silent
/// (0 dB) band. Use [`sanitize_band`] to clamp a band into the legal range
/// first.
#[must_use]
pub fn biquad_coefficients(
    filter_type: FilterType,
    freq_hz: f64,
    gain_db: f64,
    q: f64,
) -> Option<BiquadCoefficients> {
    if !freq_hz.is_finite() || !gain_db.is_finite() || !q.is_finite() {
        return None;
    }
    if freq_hz <= 0.0 || freq_hz >= NYQUIST_HZ || q <= 0.0 {
        return None;
    }

    let w0 = 2.0 * PI * freq_hz / SAMPLE_RATE_HZ;
    let (sin_w0, cos_w0) = w0.sin_cos();
    let amplitude = 10.0_f64.powf(gain_db / 40.0);
    if !amplitude.is_finite() || amplitude <= 0.0 {
        return None;
    }
    let alpha = sin_w0 / (2.0 * q);
    if !alpha.is_finite() {
        return None;
    }

    let (b0, b1, b2, a0, a1, a2) = match filter_type {
        FilterType::Peaking => {
            let alpha_a = alpha * amplitude;
            let alpha_over_a = alpha / amplitude;
            (
                1.0 + alpha_a,
                -2.0 * cos_w0,
                1.0 - alpha_a,
                1.0 + alpha_over_a,
                -2.0 * cos_w0,
                1.0 - alpha_over_a,
            )
        }
        FilterType::LowShelf => {
            let two_sqrt_a_alpha = 2.0 * amplitude.sqrt() * alpha;
            (
                amplitude * ((amplitude + 1.0) - (amplitude - 1.0) * cos_w0 + two_sqrt_a_alpha),
                2.0 * amplitude * ((amplitude - 1.0) - (amplitude + 1.0) * cos_w0),
                amplitude * ((amplitude + 1.0) - (amplitude - 1.0) * cos_w0 - two_sqrt_a_alpha),
                (amplitude + 1.0) + (amplitude - 1.0) * cos_w0 + two_sqrt_a_alpha,
                -2.0 * ((amplitude - 1.0) + (amplitude + 1.0) * cos_w0),
                (amplitude + 1.0) + (amplitude - 1.0) * cos_w0 - two_sqrt_a_alpha,
            )
        }
        FilterType::HighShelf => {
            let two_sqrt_a_alpha = 2.0 * amplitude.sqrt() * alpha;
            (
                amplitude * ((amplitude + 1.0) + (amplitude - 1.0) * cos_w0 + two_sqrt_a_alpha),
                -2.0 * amplitude * ((amplitude - 1.0) + (amplitude + 1.0) * cos_w0),
                amplitude * ((amplitude + 1.0) + (amplitude - 1.0) * cos_w0 - two_sqrt_a_alpha),
                (amplitude + 1.0) - (amplitude - 1.0) * cos_w0 + two_sqrt_a_alpha,
                2.0 * ((amplitude - 1.0) - (amplitude + 1.0) * cos_w0),
                (amplitude + 1.0) - (amplitude - 1.0) * cos_w0 - two_sqrt_a_alpha,
            )
        }
    };

    if !a0.is_finite() || a0.abs() <= f64::MIN_POSITIVE {
        return None;
    }
    let coefficients = BiquadCoefficients {
        b0: b0 / a0,
        b1: b1 / a0,
        b2: b2 / a0,
        a1: a1 / a0,
        a2: a2 / a0,
    };
    let finite = [
        coefficients.b0,
        coefficients.b1,
        coefficients.b2,
        coefficients.a1,
        coefficients.a2,
    ]
    .iter()
    .all(|value| value.is_finite());
    if finite { Some(coefficients) } else { None }
}

/// Clamp one band into the legal PEQ range.
///
/// Returns `None` when the gain or Q is non-finite. Frequencies are clamped
/// into `[MIN_FREQ_HZ, MAX_FREQ_HZ]`, gains into
/// `[MIN_GAIN_DB, MAX_GAIN_DB]`, and Q into `[MIN_Q, MAX_Q]`.
#[must_use]
pub fn sanitize_band(band: &PeqBand) -> Option<PeqBand> {
    if !band.gain_db.is_finite() || !band.q.is_finite() {
        return None;
    }
    let freq_hz = f64::from(band.freq_hz).clamp(MIN_FREQ_HZ, MAX_FREQ_HZ);
    let gain_db = f64::from(band.gain_db).clamp(f64::from(MIN_GAIN_DB), f64::from(MAX_GAIN_DB));
    let q = f64::from(band.q).clamp(f64::from(MIN_Q), f64::from(MAX_Q));
    Some(PeqBand {
        filter_type: band.filter_type,
        freq_hz: freq_hz as u16,
        gain_db: gain_db as f32,
        q: q as f32,
    })
}

/// The 128-point log-spaced analysis grid from 20 Hz to 20 kHz, inclusive.
///
/// `grid[0] == 20.0`, `grid[127] == 20_000.0`, and the points are strictly
/// increasing. This is the grid used by the hardware curve refitter.
#[must_use]
pub fn log_frequency_grid() -> [f64; GRID_POINTS] {
    std::array::from_fn(|index| {
        // Pin the endpoints exactly so callers can rely on `grid[0]` and
        // `grid[GRID_POINTS - 1]` being the documented band edges; only the
        // interior points pay the floating-point `powf` rounding cost.
        if index == 0 {
            MIN_FREQ_HZ
        } else if index == GRID_POINTS - 1 {
            MAX_FREQ_HZ
        } else {
            let position = index as f64 / (GRID_POINTS - 1) as f64;
            MIN_FREQ_HZ * (MAX_FREQ_HZ / MIN_FREQ_HZ).powf(position)
        }
    })
}

/// Precomputed unit-circle trig values for one frequency point on [`log_frequency_grid`].
#[derive(Debug, Clone, Copy)]
pub(crate) struct GridTrig {
    pub(crate) sin_w: f64,
    pub(crate) cos_w: f64,
    pub(crate) sin_2w: f64,
    pub(crate) cos_2w: f64,
}

/// Cached unit-circle trig values for the 128-point log frequency grid.
pub(crate) fn log_grid_trig() -> &'static [GridTrig; GRID_POINTS] {
    static GRID_TRIG: OnceLock<[GridTrig; GRID_POINTS]> = OnceLock::new();
    GRID_TRIG.get_or_init(|| {
        let grid = log_frequency_grid();
        std::array::from_fn(|index| {
            let freq_hz = grid.get(index).copied().unwrap_or(MIN_FREQ_HZ);
            let safe_freq = freq_hz.clamp(MIN_EVAL_FREQ_HZ, NYQUIST_HZ * (1.0 - 1.0e-9));
            let w = 2.0 * PI * safe_freq / SAMPLE_RATE_HZ;
            let (sin_w, cos_w) = w.sin_cos();
            let (sin_2w, cos_2w) = (2.0 * w).sin_cos();
            GridTrig {
                sin_w,
                cos_w,
                sin_2w,
                cos_2w,
            }
        })
    })
}

/// Evaluate `profile` on [`log_frequency_grid`] using precomputed trig tables.
#[must_use]
pub(crate) fn compute_peq_response_on_log_grid(profile: &PeqProfile) -> [f64; GRID_POINTS] {
    let preamp = if profile.preamp_db.is_finite() {
        f64::from(profile.preamp_db)
    } else {
        0.0
    };
    let coefficients: Vec<BiquadCoefficients> = profile
        .bands
        .iter()
        .filter_map(|band| {
            let band = sanitize_band(band)?;
            biquad_coefficients(
                band.filter_type,
                f64::from(band.freq_hz),
                f64::from(band.gain_db),
                f64::from(band.q),
            )
        })
        .collect();

    let trig_table = log_grid_trig();
    let mut out = [preamp; GRID_POINTS];
    for coeff in &coefficients {
        for (slot, trig) in out.iter_mut().zip(trig_table.iter()) {
            *slot += coeff.magnitude_db_precomputed(
                trig.sin_w,
                trig.cos_w,
                trig.sin_2w,
                trig.cos_2w,
            );
        }
    }
    for value in &mut out {
        if value.is_finite() {
            *value = value.clamp(-MAX_RESPONSE_DB, MAX_RESPONSE_DB);
        } else {
            *value = 0.0;
        }
    }
    out
}

/// Sum the preamp and every band's magnitude response in dB.
///
/// The function is total over finite input: invalid bands (non-finite gain or
/// Q) are skipped, out-of-range bands are clamped by [`sanitize_band`],
/// non-finite frequencies produce `0.0` dB, and the final value is clamped to
/// `[-240, +240]` dB. The result therefore never contains `NaN` or infinity.
#[must_use]
pub fn compute_peq_response_db(profile: &PeqProfile, frequencies_hz: &[f64]) -> Vec<f64> {
    let preamp = if profile.preamp_db.is_finite() {
        f64::from(profile.preamp_db)
    } else {
        0.0
    };
    let coefficients: Vec<BiquadCoefficients> = profile
        .bands
        .iter()
        .filter_map(|band| {
            let band = sanitize_band(band)?;
            biquad_coefficients(
                band.filter_type,
                f64::from(band.freq_hz),
                f64::from(band.gain_db),
                f64::from(band.q),
            )
        })
        .collect();

    frequencies_hz
        .iter()
        .map(|&freq_hz| {
            if !freq_hz.is_finite() {
                return 0.0;
            }
            let mut db = preamp;
            for coefficients in &coefficients {
                db += coefficients.magnitude_db(freq_hz);
            }
            if db.is_finite() {
                db.clamp(-MAX_RESPONSE_DB, MAX_RESPONSE_DB)
            } else {
                0.0
            }
        })
        .collect()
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

    fn profile(bands: Vec<PeqBand>) -> PeqProfile {
        PeqProfile {
            preamp_db: 0.0,
            bands,
        }
    }

    #[test]
    fn peaking_magnitude_at_center_equals_gain() {
        let response = compute_peq_response_db(
            &profile(vec![band(FilterType::Peaking, 1_000, 6.0, 1.0)]),
            &[1_000.0],
        );
        assert!((response[0] - 6.0).abs() < 1.0e-6, "{response:?}");
    }

    #[test]
    fn preamp_and_multiple_bands_sum() {
        let profile = PeqProfile {
            preamp_db: -2.0,
            bands: vec![
                band(FilterType::Peaking, 1_000, 6.0, 1.0),
                band(FilterType::Peaking, 1_000, 3.0, 1.0),
            ],
        };
        let response = compute_peq_response_db(&profile, &[1_000.0]);
        assert!((response[0] - 7.0).abs() < 1.0e-5, "{response:?}");
    }

    #[test]
    fn low_shelf_reaches_gain_at_low_frequency_and_unity_at_high() {
        let response = compute_peq_response_db(
            &profile(vec![band(FilterType::LowShelf, 100, 6.0, 0.707_106_77)]),
            &[20.0, 20_000.0],
        );
        assert!((response[0] - 6.0).abs() < 0.2, "{response:?}");
        assert!(response[1].abs() < 0.05, "{response:?}");
    }

    #[test]
    fn high_shelf_reaches_gain_at_high_frequency_and_unity_at_low() {
        let response = compute_peq_response_db(
            &profile(vec![band(FilterType::HighShelf, 10_000, 6.0, 0.707_106_77)]),
            &[20.0, 20_000.0],
        );
        assert!(response[0].abs() < 0.05, "{response:?}");
        assert!((response[1] - 6.0).abs() < 0.2, "{response:?}");
    }

    #[test]
    fn grid_is_128_log_spaced_points_in_range() {
        let grid = log_frequency_grid();
        assert_eq!(grid.len(), GRID_POINTS);
        assert_eq!(grid[0], MIN_FREQ_HZ);
        assert_eq!(grid[GRID_POINTS - 1], MAX_FREQ_HZ);
        assert!(grid.windows(2).all(|pair| pair[1] > pair[0]));
    }

    #[test]
    fn preamp_only_profile_is_constant() {
        let profile = PeqProfile {
            preamp_db: -3.5,
            bands: Vec::new(),
        };
        let response = compute_peq_response_db(&profile, &[20.0, 1_000.0, 20_000.0]);
        assert!(response.iter().all(|value| (*value + 3.5).abs() < 1.0e-9));
    }

    #[test]
    fn extreme_profile_response_is_finite() {
        let profile = PeqProfile {
            preamp_db: f32::INFINITY,
            bands: vec![
                band(FilterType::Peaking, 0, f32::NAN, f32::INFINITY),
                band(FilterType::LowShelf, u16::MAX, f32::MAX, 0.0),
                band(FilterType::HighShelf, 1, f32::MIN, f32::MIN_POSITIVE),
            ],
        };
        let response = compute_peq_response_db(
            &profile,
            &[f64::NEG_INFINITY, -1.0, 0.0, 20.0, 1_000.0, 20_000.0, 1.0e9],
        );
        assert!(response.iter().all(|value| value.is_finite()));
    }

    #[test]
    fn out_of_band_frequencies_are_safe() {
        let coefficients =
            biquad_coefficients(FilterType::Peaking, 1_000.0, 3.0, 1.0).expect("valid biquad");
        for freq in [-1.0, 0.0, 1.0e-9, f64::MAX, 24_000.0, 1.0e12] {
            assert!(coefficients.magnitude_db(freq).is_finite());
        }
    }

    proptest! {
        #[test]
        fn arbitrary_finite_profiles_produce_finite_responses(
            freq_hz in 0u16..=u16::MAX,
            gain_db in -1.0e6f32..1.0e6,
            q in -1.0e6f32..1.0e6,
            preamp_db in -1.0e6f32..1.0e6,
            filter_type in prop_oneof![
                Just(FilterType::Peaking),
                Just(FilterType::LowShelf),
                Just(FilterType::HighShelf),
            ],
            samples in prop::collection::vec(-1.0e6f64..1.0e6, 0..32),
        ) {
            let profile = PeqProfile {
                preamp_db,
                bands: vec![PeqBand { filter_type, freq_hz, gain_db, q }],
            };
            let response = compute_peq_response_db(&profile, &samples);
            prop_assert_eq!(response.len(), samples.len());
            prop_assert!(response.iter().all(|value| value.is_finite()));
        }
    }
}
