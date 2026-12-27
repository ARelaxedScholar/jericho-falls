#![allow(clippy::unwrap_used, clippy::indexing_slicing)]

use jericho_core::dsp::GRID_POINTS;
use jericho_core::target::{CurveError, fit_autoeq_target, parse_response_curve};
use jericho_core::{FilterType, parse_autoeq_txt, serialize_autoeq_txt};
use proptest::prelude::*;

#[test]
fn txt_and_csv_interpolate_in_log_hz_without_extrapolation() {
    let txt = "\u{feff}* REW\r\n# test\r\n20\t0\r\n10000 10 # endpoint\r\n20000 80";
    let csv = "Frequency (Hz),SPL (dB)\n20,0\n10000,10";
    let grid = parse_response_curve(txt).unwrap();
    assert_eq!(parse_response_curve(csv).unwrap(), grid);
    for (i, db) in grid.iter().enumerate() {
        let expected = 10.0 * i as f64 / (GRID_POINTS - 1) as f64;
        assert!((db - expected).abs() < 1e-10);
    }
    let close = parse_response_curve("20 90\n20.000000000000004 91\n10000 90").unwrap();
    assert!(close.iter().all(|db| db.is_finite()));
}

#[test]
fn reject_ambiguous_malformed_or_incomplete_files() {
    for input in [
        "",
        "20 0",
        "25 1\n10000 2",
        "20 1\n9900 2",
        "20,1,2\n10000,2",
        "20,,1\n10000,2",
        "20 NaN\n10000 1",
        "20 1\ninf 2",
        "0 1\n10000 1",
        "20 1\n20 2\n10000 3",
        "20 1\n10000 2\n9000 1",
        "20 1\n10000 2\nBAD",
        "20 1\n10000 241",
        "Filter 1: ON PK Fc 20 Hz Gain 2 dB Q 1.0",
    ] {
        assert!(parse_response_curve(input).is_err(), "accepted: {input}");
    }
    assert_eq!(
        parse_response_curve(&" ".repeat(262145)),
        Err(CurveError::TooLarge)
    );
    let flat = [0.0; GRID_POINTS];
    assert!(fit_autoeq_target(&[], &flat, 5).is_err());
    assert!(fit_autoeq_target(&flat, &[f64::NAN; GRID_POINTS], 10).is_err());
    assert!(fit_autoeq_target(&flat, &flat, 255).is_err());
}

#[test]
fn offsets_cancel_and_measured_peak_is_cut_not_boosted() {
    let measurement = parse_response_curve("20 88\n400 88\n1000 94\n2500 88\n10000 88").unwrap();
    let target = [75.0; GRID_POINTS];
    for count in [5, 10] {
        let flat = fit_autoeq_target(&measurement, &measurement.map(|x| x + 5.0), count).unwrap();
        assert!(flat.profile.bands.iter().all(|b| b.gain_db == 0.0));
        let fit = fit_autoeq_target(&measurement, &target, count).unwrap();
        assert!(fit.after_db < 0.25 * fit.before_db);
        assert_eq!(fit.profile.bands.len(), count as usize);
        assert_eq!(fit.profile.preamp_db, 0.0);
        assert!(
            fit.profile
                .bands
                .iter()
                .any(|b| (850..=1150).contains(&b.freq_hz) && b.gain_db < -1.0)
        );
        assert_eq!(
            fit.profile,
            fit_autoeq_target(&measurement, &[0.0; GRID_POINTS], count)
                .unwrap()
                .profile
        );
        assert_eq!(
            fit.profile,
            parse_autoeq_txt(&serialize_autoeq_txt(&fit.profile)).unwrap()
        );
    }
}

proptest! {
    #[test]
    fn arbitrary_text_is_total(input in ".{0,1024}") {
        if let Ok(grid) = parse_response_curve(&input) {
            prop_assert!(grid.iter().all(|x| x.is_finite()));
        }
    }
}

proptest! {
    #![proptest_config(ProptestConfig::with_cases(8))]
    #[test]
    fn arbitrary_valid_grids_respect_editor_limits(
        grid in prop::collection::vec(-240.0..=240.0f64, GRID_POINTS),
        count in prop_oneof![Just(5u8), Just(10u8)],
    ) {
        let fit = fit_autoeq_target(&grid, &[0.0; GRID_POINTS], count).unwrap();
        prop_assert!(fit.after_db <= fit.before_db);
        prop_assert_eq!(fit.profile.bands.len(), count as usize);
        for band in fit.profile.bands {
            prop_assert_eq!(band.filter_type, FilterType::Peaking);
            prop_assert!((20..=10000).contains(&band.freq_hz));
            prop_assert!((-12.0..=0.0).contains(&band.gain_db));
            prop_assert!((0.4..=4.0).contains(&band.q));
        }
    }
}
