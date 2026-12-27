//! Fit peaking cuts that move a measured frequency response towards a target.

use crate::dsp::{GRID_POINTS, MIN_FREQ_HZ, biquad_coefficients};
use crate::fit::{clamp_gain_deci_db, fit_center_frequencies, fitted_band_count};
use crate::peq::{FilterType, PeqBand, PeqProfile};

/// Ear simulators are unreliable above this, so don't try to fix their roll-off.
const HIGH_HZ: f64 = 10_000.0;

type Curve = [f64; GRID_POINTS];

fn grid() -> Curve {
    std::array::from_fn(|i| {
        MIN_FREQ_HZ * (HIGH_HZ / MIN_FREQ_HZ).powf(i as f64 / (GRID_POINTS - 1) as f64)
    })
}

/// Read Hz and dB from the first two columns of each line, skipping lines that
/// don't start with numbers. `None` unless the frequencies increase from 25 Hz
/// or lower to at least 10 kHz.
#[must_use]
pub fn parse_curve(text: &str) -> Option<Curve> {
    let mut points: Vec<(f64, f64)> = Vec::new();
    for line in text.lines() {
        let mut fields = line
            .split(|c: char| c.is_whitespace() || matches!(c, ',' | ';'))
            .filter(|field| !field.is_empty())
            .map(str::parse::<f64>);
        let (Some(Ok(hz)), Some(Ok(db))) = (fields.next(), fields.next()) else {
            continue;
        };
        let x = hz.ln();
        if !x.is_finite()
            || !(-240.0..=240.0).contains(&db)
            || points.last().is_some_and(|p| p.0 >= x)
        {
            return None;
        }
        points.push((x, db));
    }
    if points.first()?.0 > 25_f64.ln() || points.last()?.0 < HIGH_HZ.ln() {
        return None;
    }
    let mut curve = grid();
    for slot in &mut curve {
        let x = slot.ln();
        let next = points
            .partition_point(|p| p.0 < x)
            .clamp(1, points.len() - 1);
        let (a, b) = (points.get(next - 1)?, points.get(next)?);
        *slot = a.1 + (b.1 - a.1) * ((x - a.0) / (b.0 - a.0)).clamp(0.0, 1.0);
    }
    Some(curve)
}

#[derive(Debug)]
pub struct TargetFit {
    pub profile: PeqProfile,
    /// RMS difference from the target in dB, ignoring overall level.
    pub before_db: f64,
    pub after_db: f64,
}

fn add(a: &Curve, b: &Curve, scale: f64) -> Curve {
    let mut sum = *a;
    for (slot, value) in sum.iter_mut().zip(b) {
        *slot += scale * value;
    }
    sum
}

fn dot(a: &Curve, b: &Curve) -> f64 {
    a.iter().zip(b).map(|(x, y)| x * y).sum()
}

/// Remove the mean level and return the remaining RMS.
fn center(curve: &mut Curve) -> f64 {
    let mean = curve.iter().sum::<f64>() / GRID_POINTS as f64;
    *curve = curve.map(|v| v - mean);
    (dot(curve, curve) / GRID_POINTS as f64).sqrt()
}

fn response(band: &PeqBand, grid: &Curve) -> Curve {
    let (hz, gain, q) = (band.freq_hz.into(), band.gain_db.into(), band.q.into());
    biquad_coefficients(band.filter_type, hz, gain, q)
        .map_or([0.0; GRID_POINTS], |c| grid.map(|hz| c.magnitude_db(hz)))
}

/// Matching pursuit: re-pick each band in turn until no change helps.
#[must_use]
pub fn fit_target(measured: &Curve, target: &Curve, bands: u8) -> TargetFit {
    let grid = grid();
    let mut residual = add(target, measured, -1.0);
    let before_db = center(&mut residual);
    let peak = residual.iter().copied().fold(0.0, f64::max);
    residual = residual.map(|v| v - peak);

    let cut = |freq_hz, q, gain_db| PeqBand {
        filter_type: FilterType::Peaking,
        freq_hz,
        gain_db,
        q,
    };
    let mut candidates = Vec::new();
    for hz in grid {
        for q in [0.4, 0.55, 0.75, 1.0, 1.4, 2.0, 2.8, 4.0] {
            let band = cut(hz.round() as u16, q, -1.0);
            let shape = response(&band, &grid);
            candidates.push((band, shape, dot(&shape, &shape)));
        }
    }
    let mut fitted: Vec<_> = fit_center_frequencies(fitted_band_count(bands))
        .into_iter()
        .map(|hz| cut(hz, 1.0, 0.0))
        .collect();
    for _ in 0..10 {
        let mut changed = false;
        for band in &mut fitted {
            let rest = add(&residual, &response(band, &grid), 1.0);
            let mut best = (0.0, cut(band.freq_hz, 1.0, 0.0));
            for (candidate, shape, norm) in &candidates {
                let along = dot(&rest, shape);
                let gain = clamp_gain_deci_db((10.0 * along / norm).round() as i32).max(0);
                let gain = f64::from(gain) / 10.0;
                let score = gain * (2.0 * along - gain * norm);
                if score > best.0 {
                    best = (score, cut(candidate.freq_hz, candidate.q, -gain as f32));
                }
            }
            // The score assumes dB scale linearly with gain, so check the real filter.
            let next = add(&rest, &response(&best.1, &grid), -1.0);
            if dot(&next, &next) + 1e-9 < dot(&residual, &residual) {
                residual = next;
                *band = best.1;
                changed = true;
            }
        }
        center(&mut residual);
        if !changed {
            break;
        }
    }
    fitted.sort_by_key(|band| band.freq_hz);
    TargetFit {
        profile: PeqProfile {
            preamp_db: 0.0,
            bands: fitted,
        },
        before_db,
        after_db: center(&mut residual),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use proptest::prelude::*;

    #[test]
    fn reads_common_exports_and_rejects_the_rest() {
        let rew = parse_curve("* REW\r\nFreq SPL Phase\r\n20.3 0 9\r\n10000 10 9\r\n20000 80 9");
        let csv = parse_curve("frequency,raw\n20.3,0\n10000,10");
        assert!(rew.is_some());
        assert_eq!(rew, csv);
        for bad in [
            "",
            "30 1\n10000 1",
            "20 1\n9000 1",
            "20 1\n20 1\n10000 1",
            "20 1\n10000 NaN",
        ] {
            assert_eq!(parse_curve(bad), None, "{bad}");
        }
        assert_eq!(parse_curve("Filter 1: ON PK Fc 20 Hz Gain 2 dB Q 1"), None);
    }

    #[test]
    fn cuts_a_peak_and_ignores_level() {
        let flat = [75.0; GRID_POINTS];
        let peak = parse_curve("20 88\n400 88\n1000 94\n2500 88\n10000 88").unwrap();
        for bands in [5, 10] {
            let fit = fit_target(&peak, &flat, bands);
            assert_eq!(fit.profile.bands.len(), usize::from(bands));
            assert!(fit.after_db < 0.25 * fit.before_db);
            let same = fit_target(&peak, &peak.map(|v| v + 5.0), bands);
            assert!(same.profile.bands.iter().all(|b| b.gain_db == 0.0));
        }
    }

    proptest! {
        #![proptest_config(ProptestConfig::with_cases(8))]
        #[test]
        fn any_curve_stays_within_editor_limits(v in prop::collection::vec(-240.0..240.0, GRID_POINTS)) {
            let fit = fit_target(&v.try_into().unwrap(), &[0.0; GRID_POINTS], 10);
            prop_assert!(fit.after_db.is_finite());
            for b in fit.profile.bands {
                prop_assert!((-12.0..=0.0).contains(&b.gain_db) && (0.4..=4.0).contains(&b.q));
            }
        }

        #[test]
        fn any_text_is_safe(text in ".{0,512}") {
            let _ = parse_curve(&text);
        }
    }
}
