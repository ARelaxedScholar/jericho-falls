//! ISO 226:2023 normal equal-loudness-level contours and loudness
//! compensation.
//!
//! # Formula
//!
//! ISO 226:2023, Formula (1) (clause 4.1), gives the sound pressure level
//! `L_f` of a pure tone at frequency `f` that is perceived at loudness level
//! `L_N` phon (equally loud as a 1 kHz tone at `L_N` dB SPL):
//!
//! ```text
//! L_f = (10 / alpha_f) * log10[
//!           (4e-10)^(0.3 - alpha_f) * (10^(0.03 L_N) - 10^0.072)
//!         + 10^(alpha_f (T_f + L_U) / 10)
//!       ] - L_U
//! ```
//!
//! `T_f` is the threshold of hearing, `alpha_f` the loudness-perception
//! exponent, and `L_U` the linear transfer function to the inner ear
//! normalized at 1 kHz. At 1 kHz (`alpha_f = 0.3`, `L_U = 0`, `T_f = 2.4`)
//! the expression reduces exactly to `L_f = L_N`, which is the definition of
//! the phon.
//!
//! The 29 third-octave parameters in [`ISO226_BANDS`] are Table 1 of
//! ISO 226:2023 (third edition, 2023-03):
//!
//! ```text
//!   f Hz     alpha_f    L_U dB    T_f dB
//!      20      0.635     -31.5      78.1
//!      25      0.602     -27.2      68.7
//!    31.5      0.569     -23.1      59.5
//!      40      0.537     -19.3      51.1
//!      50      0.509     -16.1      44.0
//!      63      0.482     -13.1      37.5
//!      80      0.456     -10.4      31.5
//!     100      0.433      -8.2      26.5
//!     125      0.412      -6.3      22.1
//!     160      0.391      -4.6      17.9
//!     200      0.373      -3.2      14.4
//!     250      0.357      -2.1      11.4
//!     315      0.343      -1.2       8.6
//!     400      0.330      -0.5       6.2
//!     500      0.320       0.0       4.4
//!     630      0.311       0.4       3.0
//!     800      0.303       0.5       2.2
//!    1000      0.300       0.0       2.4
//!    1250      0.295      -2.7       3.5
//!    1600      0.292      -4.2       1.7
//!    2000      0.290      -1.2      -1.3
//!    2500      0.290       1.4      -4.2
//!    3150      0.289       2.3      -6.0
//!    4000      0.289       1.0      -5.4
//!    5000      0.289      -2.3      -1.5
//!    6300      0.293      -7.2       6.0
//!    8000      0.303     -11.2      12.6
//!   10000      0.323     -10.9      13.9
//!   12500      0.354      -3.5      12.3
//! ```
//!
//! The standard specifies no interpolation between the tabulated
//! frequencies; [`iso226_contour_spl_db`] therefore returns `None` for a
//! frequency that is not an exact table entry.
//!
//! # Compensation model
//!
//! `estimated_spl_db` and `reference_spl_db` are the estimated and
//! user-configured playback levels of the 1 kHz reference tone, i.e. they are
//! treated directly as loudness levels in phon. The *compensation delta* at a
//! frequency is
//!
//! ```text
//! delta(f) = L_f(estimated) - L_f(reference)
//! ```
//!
//! At low playback levels the contours spread apart: the SPL required at
//! 80 Hz drops less than the SPL required at 1 kHz, so
//! `delta(80) - delta(1 kHz)` is positive and the low shelf must boost.
//! The returned shelf gains are that relative delta, clamped to
//! `[-12, +12] dB`.

use serde::{Deserialize, Serialize};

use crate::peq::{FilterType, PeqBand};

/// Default reference listening level in dB SPL (SPEC §5.2).
pub const DEFAULT_REFERENCE_SPL_DB: f32 = 78.0;

/// Low-shelf centre used by the compensation model.
pub const LOW_SHELF_FREQ_HZ: u16 = 80;

/// High-shelf centre used by the compensation model.
pub const HIGH_SHELF_FREQ_HZ: u16 = 10_000;

/// Shelf shape equivalent to the RBJ `S = 1` slope.
pub const SHELF_Q: f32 = 0.707_106_77;

/// Minimum loudness level evaluated by the formula. Below the 1 kHz
/// reference threshold the bracketed term can become non-positive, which is
/// outside the standard's domain; clamping keeps every public result finite.
pub const MIN_PHON: f64 = 2.4;

/// Maximum loudness level evaluated by the formula. Values above the
/// standard's 90 phon ceiling are extrapolations; 120 phon is a hard safety
/// bound that keeps `10^(0.03 L_N)` well inside `f64` range.
pub const MAX_PHON: f64 = 120.0;

/// One ISO 226:2023 Table 1 row.
#[derive(Debug, Clone, Copy, PartialEq, Serialize, Deserialize)]
pub struct Iso226Band {
    /// Preferred third-octave centre frequency in Hz.
    pub frequency_hz: f64,
    /// Loudness-perception exponent `alpha_f`.
    pub alpha: f64,
    /// Inner-ear transfer magnitude `L_U` in dB, normalized at 1 kHz.
    pub l_u_db: f64,
    /// Threshold of hearing `T_f` in dB.
    pub threshold_db: f64,
}

/// ISO 226:2023 Table 1, 29 preferred third-octave frequencies.
pub const ISO226_BANDS: [Iso226Band; 29] = [
    Iso226Band {
        frequency_hz: 20.0,
        alpha: 0.635,
        l_u_db: -31.5,
        threshold_db: 78.1,
    },
    Iso226Band {
        frequency_hz: 25.0,
        alpha: 0.602,
        l_u_db: -27.2,
        threshold_db: 68.7,
    },
    Iso226Band {
        frequency_hz: 31.5,
        alpha: 0.569,
        l_u_db: -23.1,
        threshold_db: 59.5,
    },
    Iso226Band {
        frequency_hz: 40.0,
        alpha: 0.537,
        l_u_db: -19.3,
        threshold_db: 51.1,
    },
    Iso226Band {
        frequency_hz: 50.0,
        alpha: 0.509,
        l_u_db: -16.1,
        threshold_db: 44.0,
    },
    Iso226Band {
        frequency_hz: 63.0,
        alpha: 0.482,
        l_u_db: -13.1,
        threshold_db: 37.5,
    },
    Iso226Band {
        frequency_hz: 80.0,
        alpha: 0.456,
        l_u_db: -10.4,
        threshold_db: 31.5,
    },
    Iso226Band {
        frequency_hz: 100.0,
        alpha: 0.433,
        l_u_db: -8.2,
        threshold_db: 26.5,
    },
    Iso226Band {
        frequency_hz: 125.0,
        alpha: 0.412,
        l_u_db: -6.3,
        threshold_db: 22.1,
    },
    Iso226Band {
        frequency_hz: 160.0,
        alpha: 0.391,
        l_u_db: -4.6,
        threshold_db: 17.9,
    },
    Iso226Band {
        frequency_hz: 200.0,
        alpha: 0.373,
        l_u_db: -3.2,
        threshold_db: 14.4,
    },
    Iso226Band {
        frequency_hz: 250.0,
        alpha: 0.357,
        l_u_db: -2.1,
        threshold_db: 11.4,
    },
    Iso226Band {
        frequency_hz: 315.0,
        alpha: 0.343,
        l_u_db: -1.2,
        threshold_db: 8.6,
    },
    Iso226Band {
        frequency_hz: 400.0,
        alpha: 0.330,
        l_u_db: -0.5,
        threshold_db: 6.2,
    },
    Iso226Band {
        frequency_hz: 500.0,
        alpha: 0.320,
        l_u_db: 0.0,
        threshold_db: 4.4,
    },
    Iso226Band {
        frequency_hz: 630.0,
        alpha: 0.311,
        l_u_db: 0.4,
        threshold_db: 3.0,
    },
    Iso226Band {
        frequency_hz: 800.0,
        alpha: 0.303,
        l_u_db: 0.5,
        threshold_db: 2.2,
    },
    Iso226Band {
        frequency_hz: 1000.0,
        alpha: 0.300,
        l_u_db: 0.0,
        threshold_db: 2.4,
    },
    Iso226Band {
        frequency_hz: 1250.0,
        alpha: 0.295,
        l_u_db: -2.7,
        threshold_db: 3.5,
    },
    Iso226Band {
        frequency_hz: 1600.0,
        alpha: 0.292,
        l_u_db: -4.2,
        threshold_db: 1.7,
    },
    Iso226Band {
        frequency_hz: 2000.0,
        alpha: 0.290,
        l_u_db: -1.2,
        threshold_db: -1.3,
    },
    Iso226Band {
        frequency_hz: 2500.0,
        alpha: 0.290,
        l_u_db: 1.4,
        threshold_db: -4.2,
    },
    Iso226Band {
        frequency_hz: 3150.0,
        alpha: 0.289,
        l_u_db: 2.3,
        threshold_db: -6.0,
    },
    Iso226Band {
        frequency_hz: 4000.0,
        alpha: 0.289,
        l_u_db: 1.0,
        threshold_db: -5.4,
    },
    Iso226Band {
        frequency_hz: 5000.0,
        alpha: 0.289,
        l_u_db: -2.3,
        threshold_db: -1.5,
    },
    Iso226Band {
        frequency_hz: 6300.0,
        alpha: 0.293,
        l_u_db: -7.2,
        threshold_db: 6.0,
    },
    Iso226Band {
        frequency_hz: 8000.0,
        alpha: 0.303,
        l_u_db: -11.2,
        threshold_db: 12.6,
    },
    Iso226Band {
        frequency_hz: 10_000.0,
        alpha: 0.323,
        l_u_db: -10.9,
        threshold_db: 13.9,
    },
    Iso226Band {
        frequency_hz: 12_500.0,
        alpha: 0.354,
        l_u_db: -3.5,
        threshold_db: 12.3,
    },
];

/// Reference exponent `alpha_r` at 1 kHz (ISO 226:2023).
const REFERENCE_ALPHA: f64 = 0.3;

/// Reference threshold `T_r` at 1 kHz in dB (ISO 226:2023).
const REFERENCE_THRESHOLD_DB: f64 = 2.4;

/// Square of the 20 µPa reference pressure, in Pa².
const P0_SQUARED: f64 = 4.0e-10;

fn lookup_band(freq_hz: f64) -> Option<&'static Iso226Band> {
    if !freq_hz.is_finite() {
        return None;
    }
    ISO226_BANDS
        .iter()
        .find(|band| (band.frequency_hz - freq_hz).abs() < 1.0e-9)
}

/// Sound pressure level in dB SPL of a pure tone at `freq_hz` that is
/// perceived at loudness level `loudness_phon`.
///
/// Returns `None` when `freq_hz` is not one of the 29 Table 1 frequencies or
/// when `loudness_phon` is non-finite. The phon value is clamped into
/// `[MIN_PHON, MAX_PHON]` so the logarithm's argument stays positive.
#[must_use]
pub fn iso226_contour_spl_db(loudness_phon: f64, freq_hz: f64) -> Option<f64> {
    if !loudness_phon.is_finite() {
        return None;
    }
    let band = lookup_band(freq_hz)?;
    let phon = loudness_phon.clamp(MIN_PHON, MAX_PHON);

    let base = P0_SQUARED.powf(REFERENCE_ALPHA - band.alpha);
    let loudness_term = 10.0_f64.powf(0.03 * phon) - 10.0_f64.powf(0.03 * REFERENCE_THRESHOLD_DB);
    let threshold_term = 10.0_f64.powf(band.alpha * (band.threshold_db + band.l_u_db) / 10.0);
    let bracket = base * loudness_term + threshold_term;
    if !bracket.is_finite() || bracket <= 0.0 {
        return None;
    }
    let spl = (10.0 / band.alpha) * bracket.log10() - band.l_u_db;
    if spl.is_finite() { Some(spl) } else { None }
}

/// Change in the equal-loudness-contour SPL at `freq_hz` when the listening
/// level moves from `reference_spl_db` to `estimated_spl_db`.
///
/// The result is `L_f(estimated) - L_f(reference)`. It is negative whenever
/// the estimated level is below the reference (the contour moves down), and
/// it is large in magnitude at low frequencies for a large level change.
#[must_use]
pub fn iso226_compensation_delta_db(
    freq_hz: f64,
    estimated_spl_db: f32,
    reference_spl_db: f32,
) -> Option<f64> {
    let estimated = if estimated_spl_db.is_finite() {
        f64::from(estimated_spl_db)
    } else {
        DEFAULT_REFERENCE_SPL_DB.into()
    };
    let reference = if reference_spl_db.is_finite() {
        f64::from(reference_spl_db)
    } else {
        DEFAULT_REFERENCE_SPL_DB.into()
    };
    let estimated_spl = iso226_contour_spl_db(estimated, freq_hz)?;
    let reference_spl = iso226_contour_spl_db(reference, freq_hz)?;
    let delta = estimated_spl - reference_spl;
    if delta.is_finite() { Some(delta) } else { None }
}

/// Relative compensation gain in dB at `freq_hz`.
///
/// This subtracts the 1 kHz contour change (`estimated - reference` for
/// ordinary levels) from the contour change at `freq_hz`. A positive value means that frequency needs a boost
/// to keep the reference tonal balance; a negative value means it needs a
/// cut. Frequencies outside Table 1 or non-finite SPLs return `0.0`.
#[must_use]
pub fn iso226_relative_compensation_db(
    freq_hz: f64,
    estimated_spl_db: f32,
    reference_spl_db: f32,
) -> f64 {
    let Some(delta) = iso226_compensation_delta_db(freq_hz, estimated_spl_db, reference_spl_db)
    else {
        return 0.0;
    };
    let base_delta =
        iso226_compensation_delta_db(1_000.0, estimated_spl_db, reference_spl_db).unwrap_or(0.0);
    let relative = delta - base_delta;
    if relative.is_finite() {
        relative.clamp(-12.0, 12.0)
    } else {
        0.0
    }
}

/// Compute the smooth low-shelf and high-shelf loudness-compensation bands
/// for the current playback level.
///
/// The low shelf sits at [`LOW_SHELF_FREQ_HZ`] and the high shelf at
/// [`HIGH_SHELF_FREQ_HZ`], both with [`SHELF_Q`]. Every gain is clamped to
/// `[-12.0, +12.0] dB`, and the function is total over finite `f32` inputs:
/// non-finite SPLs fall back to the reference/default level, and the returned
/// bands never contain `NaN` or infinity.
#[must_use]
pub fn compute_iso226_compensation_bands(
    estimated_spl_db: f32,
    reference_spl_db: f32,
) -> Vec<PeqBand> {
    let low_gain = iso226_relative_compensation_db(
        f64::from(LOW_SHELF_FREQ_HZ),
        estimated_spl_db,
        reference_spl_db,
    ) as f32;
    let high_gain = iso226_relative_compensation_db(
        f64::from(HIGH_SHELF_FREQ_HZ),
        estimated_spl_db,
        reference_spl_db,
    ) as f32;

    vec![
        PeqBand {
            filter_type: FilterType::LowShelf,
            freq_hz: LOW_SHELF_FREQ_HZ,
            gain_db: low_gain.clamp(-12.0, 12.0),
            q: SHELF_Q,
        },
        PeqBand {
            filter_type: FilterType::HighShelf,
            freq_hz: HIGH_SHELF_FREQ_HZ,
            gain_db: high_gain.clamp(-12.0, 12.0),
            q: SHELF_Q,
        },
    ]
}

#[cfg(test)]
mod tests {
    use proptest::prelude::*;

    use super::*;

    #[test]
    fn table_has_29_documented_rows() {
        assert_eq!(ISO226_BANDS.len(), 29);
        assert_eq!(
            ISO226_BANDS.first().map(|band| band.frequency_hz),
            Some(20.0)
        );
        assert_eq!(
            ISO226_BANDS.last().map(|band| band.frequency_hz),
            Some(12_500.0)
        );
    }

    #[test]
    fn one_khz_table_row_matches_the_standard() {
        let band = lookup_band(1_000.0).expect("1 kHz table entry");
        assert!((band.alpha - 0.300).abs() < 1.0e-12);
        assert!((band.l_u_db).abs() < 1.0e-12);
        assert!((band.threshold_db - 2.4).abs() < 1.0e-12);
    }

    /// Pins every runtime [`ISO226_BANDS`] row to the frozen integer table in
    /// `crates/jericho-core/verus/dsp_bounds/spec.rs` (`alpha * 1000`,
    /// `L_U * 1000`, `T_f * 10`), so the frozen shape describes the shipped
    /// table. The 31.5 Hz centre is stored as nearest integer hertz (`32`)
    /// because the frozen `freq_hz` field is `u16`.
    #[test]
    fn runtime_bands_match_frozen_integer_shape_table() {
        const FROZEN: [(u16, u32, i32, i32); 29] = [
            (20, 635, -31_500, 781),
            (25, 602, -27_200, 687),
            (32, 569, -23_100, 595),
            (40, 537, -19_300, 511),
            (50, 509, -16_100, 440),
            (63, 482, -13_100, 375),
            (80, 456, -10_400, 315),
            (100, 433, -8_200, 265),
            (125, 412, -6_300, 221),
            (160, 391, -4_600, 179),
            (200, 373, -3_200, 144),
            (250, 357, -2_100, 114),
            (315, 343, -1_200, 86),
            (400, 330, -500, 62),
            (500, 320, 0, 44),
            (630, 311, 400, 30),
            (800, 303, 500, 22),
            (1_000, 300, 0, 24),
            (1_250, 295, -2_700, 35),
            (1_600, 292, -4_200, 17),
            (2_000, 290, -1_200, -13),
            (2_500, 290, 1_400, -42),
            (3_150, 289, 2_300, -60),
            (4_000, 289, 1_000, -54),
            (5_000, 289, -2_300, -15),
            (6_300, 293, -7_200, 60),
            (8_000, 303, -11_200, 126),
            (10_000, 323, -10_900, 139),
            (12_500, 354, -3_500, 123),
        ];

        assert_eq!(ISO226_BANDS.len(), FROZEN.len(), "row count");
        assert_eq!(FROZEN[0].0, 20, "first frozen centre");
        assert_eq!(FROZEN[28].0, 12_500, "last frozen centre");
        assert_eq!(FROZEN[17], (1_000, 300, 0, 24), "frozen 1 kHz row");
        assert!(
            FROZEN.windows(2).all(|pair| pair[0].0 < pair[1].0),
            "frozen centres must be strictly increasing"
        );

        for (band, &(freq_hz, alpha_milli, l_u_milli, tf_deci_db)) in
            ISO226_BANDS.iter().zip(FROZEN.iter())
        {
            assert_eq!(
                band.frequency_hz.round() as u16,
                freq_hz,
                "frequency row {freq_hz} Hz"
            );
            assert_eq!(
                band.alpha,
                f64::from(alpha_milli) / 1000.0,
                "alpha at {freq_hz} Hz"
            );
            assert_eq!(
                band.l_u_db,
                f64::from(l_u_milli) / 1000.0,
                "L_U at {freq_hz} Hz"
            );
            assert_eq!(
                band.threshold_db,
                f64::from(tf_deci_db) / 10.0,
                "T_f at {freq_hz} Hz"
            );
        }
    }

    #[test]
    fn one_khz_contour_matches_phon_level_within_half_db() {
        for phon in [40.0, 60.0, 80.0] {
            let spl = iso226_contour_spl_db(phon, 1_000.0).expect("1 kHz table entry");
            assert!((spl - phon).abs() < 0.5, "phon {phon}: contour SPL {spl}");
        }
    }

    #[test]
    fn table_mis_transcription_is_detected_at_low_frequency() {
        // A wrong alpha/L_U/T_f at 80 Hz moves the 40-phon contour by several
        // dB. The published value is ~68.3 dB SPL.
        let spl = iso226_contour_spl_db(40.0, 80.0).expect("80 Hz table entry");
        assert!((spl - 68.3).abs() < 1.0, "80 Hz 40-phon contour: {spl}");
    }

    #[test]
    fn low_frequency_compensation_delta_is_large_and_negative_below_reference() {
        let delta = iso226_compensation_delta_db(80.0, 40.0, 78.0).expect("80 Hz table entry");
        assert!(delta < -15.0, "low-frequency delta: {delta}");

        let bands = compute_iso226_compensation_bands(40.0, 78.0);
        let low = bands
            .iter()
            .find(|band| band.filter_type == FilterType::LowShelf)
            .expect("low shelf");
        assert!(low.gain_db > 0.0, "low shelf gain: {}", low.gain_db);
        assert!(low.gain_db <= 12.0);
    }

    #[test]
    fn reference_level_is_flat() {
        let bands = compute_iso226_compensation_bands(78.0, 78.0);
        assert!(bands.iter().all(|band| band.gain_db.abs() < 1.0e-6));
        assert_eq!(bands.len(), 2);
    }

    #[test]
    fn high_frequency_compensation_is_a_boost_below_reference() {
        let high = iso226_relative_compensation_db(10_000.0, 40.0, 78.0);
        assert!(high > 0.0, "high-frequency gain: {high}");
        assert!(high <= 12.0);
    }

    #[test]
    fn contour_lookup_rejects_non_table_frequencies() {
        assert!(iso226_contour_spl_db(40.0, 1_234.0).is_none());
        assert!(iso226_contour_spl_db(f64::NAN, 1_000.0).is_none());
    }

    proptest! {
        #[test]
        fn compensation_is_finite_and_clamped_for_any_finite_spl(
            estimated in -1.0e30f32..1.0e30,
            reference in -1.0e30f32..1.0e30,
        ) {
            let bands = compute_iso226_compensation_bands(estimated, reference);
            prop_assert_eq!(bands.len(), 2);
            for band in &bands {
                prop_assert!(band.gain_db.is_finite());
                prop_assert!((-12.0..=12.0).contains(&band.gain_db));
                prop_assert!((20..=20_000).contains(&band.freq_hz));
                prop_assert!((0.1..=10.0).contains(&band.q));
            }
        }
    }
}
