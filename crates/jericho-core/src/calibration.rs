//! Interactive psychoacoustic calibration quiz and multi-listener profiles
//! (EQ Layer 0).
//!
//! The quiz produces a [`ListenerCalibrationProfile`] from a
//! [`CalibrationQuizResult`]. The mapping is deliberately deterministic and
//! documented here:
//!
//! 1. The 1 kHz threshold-match response is the neutral reference. Every other
//!    response is expressed as a sensitivity delta relative to it:
//!    `delta(f) = response(f) - response(1 kHz)`. A positive delta means the
//!    listener needed more level at `f`, so the synthesized EQ boosts `f`.
//! 2. The bands are:
//!    * `LowShelf` at 80 Hz, `Q = 1/sqrt(2)`,
//!      gain `= 0.75 * delta(60) + 0.25 * delta(250)`.
//!    * `Peaking` at 250 Hz, `Q = 1.0`, gain `= 0.60 * delta(250)`.
//!    * `Peaking` at 4 kHz, `Q = 1.0`, gain `= delta(4000)`.
//!    * `HighShelf` at 10 kHz, `Q = 1/sqrt(2)`,
//!      gain `= 0.50 * delta(8000) + 0.50 * delta(12000)`.
//! 3. The 60–120 Hz left/right centering trim is a normalized `[-1, 1]`
//!    slider value. It becomes a software-only balance trim of
//!    `trim * 3.0 dB`, where positive shifts the image toward the right ear.
//!    It is never written into the 39-byte hardware PEQ payload.
//! 4. Every band gain is clamped to `[-12, +12] dB`. Non-finite quiz values
//!    are treated as the 1 kHz reference (a zero delta). There is no
//!    randomness and no clock access, so repeated calls with identical input
//!    are bit-identical.

use serde::{Deserialize, Serialize};

use crate::dsp::{MAX_GAIN_DB, MIN_GAIN_DB};
use crate::peq::{FilterType, PeqBand};

/// Frequencies probed by the threshold-matching stage, in Hz.
pub const QUIZ_FREQUENCIES_HZ: [u16; 6] = [60, 250, 1_000, 4_000, 8_000, 12_000];

/// Maximum software L/R balance trim in dB.
pub const MAX_BALANCE_TRIM_DB: f32 = 3.0;

/// Shelf shape equivalent to the RBJ `S = 1` slope.
pub const SHELF_Q: f32 = 0.707_106_77;

/// One listener's synthesized calibration (EQ Layer 0).
///
/// The bands are virtual EQ bands; the balance trim is applied by the
/// platform shell (`DynamicsProcessing` / stereo balance) and never packed
/// into the hardware PEQ payload.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct ListenerCalibrationProfile {
    /// Stable identifier chosen by the caller (for example a UUID).
    pub profile_id: String,
    /// Human-readable name shown in the "Active Listener" switcher.
    pub listener_name: String,
    /// Software-only L/R balance trim in dB, clamped to
    /// `[-MAX_BALANCE_TRIM_DB, +MAX_BALANCE_TRIM_DB]`. Positive values shift
    /// the image toward the right ear.
    pub left_right_balance_trim_db: f32,
    /// Virtual calibration bands, all clamped to the legal PEQ range.
    pub bands: Vec<PeqBand>,
}

impl ListenerCalibrationProfile {
    /// A profile with no correction (the "Default" listener).
    #[must_use]
    pub fn neutral(profile_id: impl Into<String>, listener_name: impl Into<String>) -> Self {
        Self {
            profile_id: profile_id.into(),
            listener_name: listener_name.into(),
            left_right_balance_trim_db: 0.0,
            bands: Vec::new(),
        }
    }
}

/// Answers collected by the ~60-second interactive listening quiz.
///
/// `low_bass_centering_trim` is the normalized Left/Right slider result for
/// the 60–120 Hz mono-bass centering sweep (`-1.0` = fully left, `0.0` =
/// centered, `+1.0` = fully right).
///
/// Each `threshold_match_*_db` is the level the listener reported at that
/// frequency. The 1 kHz value is the neutral anchor and is subtracted from the
/// other responses before the EQ is synthesized.
#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
pub struct CalibrationQuizResult {
    /// Normalized 60–120 Hz L/R centering slider value.
    pub low_bass_centering_trim: f32,
    /// Threshold-match response at 60 Hz in dB.
    pub threshold_match_60_hz_db: f32,
    /// Threshold-match response at 250 Hz in dB.
    pub threshold_match_250_hz_db: f32,
    /// Threshold-match response at 1 kHz in dB (neutral reference).
    pub threshold_match_1000_hz_db: f32,
    /// Threshold-match response at 4 kHz in dB.
    pub threshold_match_4000_hz_db: f32,
    /// Threshold-match response at 8 kHz in dB.
    pub threshold_match_8000_hz_db: f32,
    /// Threshold-match response at 12 kHz in dB.
    pub threshold_match_12000_hz_db: f32,
}

impl CalibrationQuizResult {
    /// The quiz response for one of [`QUIZ_FREQUENCIES_HZ`].
    #[must_use]
    pub fn response_at(&self, freq_hz: u16) -> Option<f32> {
        match freq_hz {
            60 => Some(self.threshold_match_60_hz_db),
            250 => Some(self.threshold_match_250_hz_db),
            1_000 => Some(self.threshold_match_1000_hz_db),
            4_000 => Some(self.threshold_match_4000_hz_db),
            8_000 => Some(self.threshold_match_8000_hz_db),
            12_000 => Some(self.threshold_match_12000_hz_db),
            _ => None,
        }
    }
}

fn finite_or(value: f32, fallback: f32) -> f32 {
    if value.is_finite() { value } else { fallback }
}

fn clamp_gain(value: f64) -> f32 {
    value.clamp(f64::from(MIN_GAIN_DB), f64::from(MAX_GAIN_DB)) as f32
}

/// Synthesize a reusable [`ListenerCalibrationProfile`] from quiz answers.
///
/// The mapping is fully deterministic; see the module documentation for the
/// exact weights. Every produced band is inside the legal PEQ range and every
/// gain is clamped to `[-12, +12] dB`. Non-finite answers are treated as the
/// 1 kHz reference value.
#[must_use]
pub fn synthesize_listener_calibration(
    profile_id: impl Into<String>,
    listener_name: impl Into<String>,
    quiz_responses: CalibrationQuizResult,
) -> ListenerCalibrationProfile {
    let reference = finite_or(quiz_responses.threshold_match_1000_hz_db, 0.0);
    let delta = |response: f32| f64::from(finite_or(response, reference)) - f64::from(reference);

    let d_60 = delta(quiz_responses.threshold_match_60_hz_db);
    let d_250 = delta(quiz_responses.threshold_match_250_hz_db);
    let d_4000 = delta(quiz_responses.threshold_match_4000_hz_db);
    let d_8000 = delta(quiz_responses.threshold_match_8000_hz_db);
    let d_12000 = delta(quiz_responses.threshold_match_12000_hz_db);

    let low_shelf_gain = clamp_gain(0.75 * d_60 + 0.25 * d_250);
    let mid_gain = clamp_gain(0.60 * d_250);
    let presence_gain = clamp_gain(d_4000);
    let high_shelf_gain = clamp_gain(0.50 * d_8000 + 0.50 * d_12000);

    let trim = f64::from(finite_or(quiz_responses.low_bass_centering_trim, 0.0)).clamp(-1.0, 1.0);
    let balance_trim_db = (trim * f64::from(MAX_BALANCE_TRIM_DB)) as f32;

    let bands = vec![
        PeqBand {
            filter_type: FilterType::LowShelf,
            freq_hz: 80,
            gain_db: low_shelf_gain,
            q: SHELF_Q,
        },
        PeqBand {
            filter_type: FilterType::Peaking,
            freq_hz: 250,
            gain_db: mid_gain,
            q: 1.0,
        },
        PeqBand {
            filter_type: FilterType::Peaking,
            freq_hz: 4_000,
            gain_db: presence_gain,
            q: 1.0,
        },
        PeqBand {
            filter_type: FilterType::HighShelf,
            freq_hz: 10_000,
            gain_db: high_shelf_gain,
            q: SHELF_Q,
        },
    ];

    ListenerCalibrationProfile {
        profile_id: profile_id.into(),
        listener_name: listener_name.into(),
        left_right_balance_trim_db: balance_trim_db,
        bands,
    }
}

#[cfg(test)]
mod tests {
    use proptest::prelude::*;

    use super::*;

    #[test]
    fn quiz_accessor_matches_named_fields() {
        let quiz = CalibrationQuizResult {
            threshold_match_60_hz_db: 1.0,
            threshold_match_250_hz_db: 2.0,
            threshold_match_1000_hz_db: 3.0,
            threshold_match_4000_hz_db: 4.0,
            threshold_match_8000_hz_db: 5.0,
            threshold_match_12000_hz_db: 6.0,
            ..CalibrationQuizResult::default()
        };
        assert_eq!(quiz.response_at(60), Some(1.0));
        assert_eq!(quiz.response_at(250), Some(2.0));
        assert_eq!(quiz.response_at(1_000), Some(3.0));
        assert_eq!(quiz.response_at(4_000), Some(4.0));
        assert_eq!(quiz.response_at(8_000), Some(5.0));
        assert_eq!(quiz.response_at(12_000), Some(6.0));
        assert_eq!(quiz.response_at(500), None);
    }

    #[test]
    fn neutral_quiz_produces_flat_neutral_profile() {
        let profile =
            synthesize_listener_calibration("id", "Default", CalibrationQuizResult::default());
        assert_eq!(profile.bands.len(), 4);
        assert_eq!(profile.left_right_balance_trim_db, 0.0);
        assert!(profile.bands.iter().all(|band| band.gain_db == 0.0));
    }

    #[test]
    fn one_khz_anchor_makes_equal_responses_flat() {
        let quiz = CalibrationQuizResult {
            low_bass_centering_trim: 0.0,
            threshold_match_60_hz_db: 5.0,
            threshold_match_250_hz_db: 5.0,
            threshold_match_1000_hz_db: 5.0,
            threshold_match_4000_hz_db: 5.0,
            threshold_match_8000_hz_db: 5.0,
            threshold_match_12000_hz_db: 5.0,
        };
        let profile = synthesize_listener_calibration("id", "Guest", quiz);
        assert!(profile.bands.iter().all(|band| band.gain_db.abs() < 1.0e-6));
    }

    #[test]
    fn sensitivity_deltas_map_to_the_matching_bands() {
        let quiz = CalibrationQuizResult {
            low_bass_centering_trim: 1.0,
            threshold_match_60_hz_db: 6.0,
            threshold_match_250_hz_db: 4.0,
            threshold_match_1000_hz_db: 0.0,
            threshold_match_4000_hz_db: -3.0,
            threshold_match_8000_hz_db: 2.0,
            threshold_match_12000_hz_db: 4.0,
        };
        let profile = synthesize_listener_calibration("id", "Listener", quiz);
        let low = profile.bands[0];
        assert_eq!(low.filter_type, FilterType::LowShelf);
        assert!((low.gain_db - 5.5).abs() < 1.0e-5, "{low:?}");
        assert!((profile.bands[1].gain_db - 2.4).abs() < 1.0e-5);
        assert!((profile.bands[2].gain_db + 3.0).abs() < 1.0e-5);
        assert!((profile.bands[3].gain_db - 3.0).abs() < 1.0e-5);
        assert!((profile.left_right_balance_trim_db - 3.0).abs() < 1.0e-6);
    }

    #[test]
    fn extreme_answers_stay_clamped() {
        let quiz = CalibrationQuizResult {
            low_bass_centering_trim: 100.0,
            threshold_match_60_hz_db: 1.0e30,
            threshold_match_250_hz_db: -1.0e30,
            threshold_match_1000_hz_db: 0.0,
            threshold_match_4000_hz_db: f32::MAX,
            threshold_match_8000_hz_db: f32::MIN,
            threshold_match_12000_hz_db: f32::MAX,
        };
        let profile = synthesize_listener_calibration("id", "Loud", quiz);
        assert_eq!(profile.left_right_balance_trim_db, 3.0);
        assert!(
            profile
                .bands
                .iter()
                .all(|band| (-12.0..=12.0).contains(&band.gain_db))
        );
    }

    #[test]
    fn non_finite_answers_are_treated_as_neutral() {
        let quiz = CalibrationQuizResult {
            low_bass_centering_trim: f32::NAN,
            threshold_match_60_hz_db: f32::NAN,
            threshold_match_250_hz_db: f32::INFINITY,
            threshold_match_1000_hz_db: f32::NAN,
            threshold_match_4000_hz_db: f32::NEG_INFINITY,
            threshold_match_8000_hz_db: f32::NAN,
            threshold_match_12000_hz_db: f32::INFINITY,
        };
        let profile = synthesize_listener_calibration("id", "NaN", quiz);
        assert!(profile.bands.iter().all(|band| band.gain_db == 0.0));
        assert_eq!(profile.left_right_balance_trim_db, 0.0);
    }

    #[test]
    fn synthesis_is_deterministic() {
        let quiz = CalibrationQuizResult {
            low_bass_centering_trim: -0.25,
            threshold_match_60_hz_db: 2.0,
            threshold_match_250_hz_db: -1.0,
            threshold_match_1000_hz_db: 0.5,
            threshold_match_4000_hz_db: 1.5,
            threshold_match_8000_hz_db: -2.0,
            threshold_match_12000_hz_db: 3.0,
        };
        let first = synthesize_listener_calibration("id", "A", quiz.clone());
        let second = synthesize_listener_calibration("id", "A", quiz);
        assert_eq!(first, second);
    }

    proptest! {
        #[test]
        fn synthesized_bands_are_always_legal(
            trim in proptest::num::f32::ANY,
            r60 in proptest::num::f32::ANY,
            r250 in proptest::num::f32::ANY,
            r1000 in proptest::num::f32::ANY,
            r4000 in proptest::num::f32::ANY,
            r8000 in proptest::num::f32::ANY,
            r12000 in proptest::num::f32::ANY,
        ) {
            let quiz = CalibrationQuizResult {
                low_bass_centering_trim: trim,
                threshold_match_60_hz_db: r60,
                threshold_match_250_hz_db: r250,
                threshold_match_1000_hz_db: r1000,
                threshold_match_4000_hz_db: r4000,
                threshold_match_8000_hz_db: r8000,
                threshold_match_12000_hz_db: r12000,
            };
            let profile = synthesize_listener_calibration("id", "P", quiz);
            prop_assert!(profile.left_right_balance_trim_db.is_finite());
            prop_assert!((-MAX_BALANCE_TRIM_DB..=MAX_BALANCE_TRIM_DB)
                .contains(&profile.left_right_balance_trim_db));
            for band in &profile.bands {
                prop_assert!(band.gain_db.is_finite());
                prop_assert!((-12.0..=12.0).contains(&band.gain_db));
                prop_assert!((20..=20_000).contains(&band.freq_hz));
                prop_assert!((0.1..=10.0).contains(&band.q));
            }
        }
    }
}
