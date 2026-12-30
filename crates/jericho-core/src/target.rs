//! Fit peaking cuts that move a measured frequency response towards a target.

use crate::dsp::{GRID_POINTS, biquad_coefficients};
use crate::fit::{clamp_gain_deci_db, fitted_band_count};
use crate::peq::{FilterType, PeqBand, PeqProfile};

type Curve = [f64; GRID_POINTS];

/// Limits for target matching only, not for the live hardware refitter.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct TargetLimits {
    pub min_hz: u16,
    pub max_hz: u16,
    pub min_q: f32,
    pub max_q: f32,
    pub max_cut_db: u8,
    /// Limit requested treble lift relative to the mids, not individual filter gains.
    pub treble_lift_db: Option<u8>,
}

impl TargetLimits {
    fn hz_at(self, position: f64) -> f64 {
        let low = f64::from(self.min_hz);
        low * (f64::from(self.max_hz) / low).powf(position)
    }

    fn grid(self) -> Result<Curve, &'static str> {
        if self.min_hz < 20 || self.max_hz > 10_000 || self.min_hz >= self.max_hz {
            return Err("Choose increasing frequencies from 20 to 10000 Hz");
        }
        if !(0.4..=self.max_q).contains(&self.min_q) || self.max_q > 4.0 {
            return Err("Choose a Q range within 0.4 to 4.0");
        }
        if !(1..=12).contains(&self.max_cut_db) || self.treble_lift_db.is_some_and(|db| db > 6) {
            return Err("Invalid cut or treble limit");
        }
        Ok(std::array::from_fn(|i| {
            self.hz_at(i as f64 / (GRID_POINTS - 1) as f64)
        }))
    }
}

/// Read Hz and dB from the first two columns. Require increasing frequencies
/// covering the fit, allowing exports that start slightly above 20 Hz.
fn parse_curve(text: &str, grid: &Curve) -> Option<Curve> {
    let mut points: Vec<(f64, f64)> = Vec::new();
    let mut previous_hz = None;
    for line in text.lines() {
        let mut fields = line
            .split(|c: char| c.is_whitespace() || matches!(c, ',' | ';'))
            .filter(|field| !field.is_empty())
            .map(str::parse::<f64>);
        let (Some(Ok(hz)), Some(Ok(db))) = (fields.next(), fields.next()) else {
            continue;
        };
        // Check the order even for discarded FFT bins. DC has no log frequency,
        // and ultrasonic bins can contain -inf or the analyzer's noise floor.
        if !hz.is_finite() || hz < 0.0 || previous_hz.is_some_and(|prev| hz <= prev) {
            return None;
        }
        previous_hz = Some(hz);
        if hz == 0.0 || hz > 20_000.0 {
            continue;
        }
        let x = hz.ln();
        if !(-240.0..=240.0).contains(&db) || points.last().is_some_and(|p| p.0 >= x) {
            return None;
        }
        points.push((x, db));
    }
    if points.len() < 2
        || points.first()?.0 > grid.first()?.max(25.0).ln()
        || points.last()?.0 < grid.last()?.round().ln()
    {
        return None;
    }
    let mut curve = *grid;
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

#[derive(Debug, PartialEq)]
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

/// Cuts can still make treble much louder *relative* to the rest of the music.
/// Don't chase insertion-dependent dips: ease in a ceiling on upward correction
/// from 3 to 6 kHz. Leave cuts alone. The reference must ignore file level.
fn limit_treble(delta: &mut Curve, grid: &Curve, lift_db: u8) {
    let mids = grid
        .iter()
        .zip(delta.iter())
        .filter_map(|(&hz, &db)| (500.0..=2000.0).contains(&hz).then_some(db));
    // For a treble-only fit, reference the low edge instead of looking outside the range.
    let reference = match mids.clone().count() {
        0 => delta.first().copied().unwrap_or_default(),
        n => mids.sum::<f64>() / n as f64,
    };
    let ceiling = reference + f64::from(lift_db);
    for (db, hz) in delta.iter_mut().zip(grid) {
        let weight = (hz / 3000.0).log2().clamp(0.0, 1.0);
        *db -= weight * (*db - ceiling).max(0.0);
    }
}

/// Fit and score the same constrained target, on a grid spanning only the requested range.
pub fn fit_target(
    measured: &str,
    target: &str,
    bands: u8,
    limits: TargetLimits,
) -> Result<TargetFit, &'static str> {
    let grid = limits.grid()?;
    let measured = parse_curve(measured, &grid)
        .ok_or("Measurement needs two columns (Hz, dB) covering the fit range")?;
    let target = parse_curve(target, &grid)
        .ok_or("Target needs two columns (Hz, dB) covering the fit range")?;
    let mut residual = add(&target, &measured, -1.0);
    if let Some(lift) = limits.treble_lift_db {
        limit_treble(&mut residual, &grid, lift);
    }
    let before_db = center(&mut residual);
    let peak = residual.iter().copied().fold(0.0, f64::max);
    residual = residual.map(|v| v - peak);

    let cut = |freq_hz, q: f32, gain_db| PeqBand {
        filter_type: FilterType::Peaking,
        freq_hz,
        gain_db,
        q: q.clamp(limits.min_q, limits.max_q),
    };
    let mut candidates = Vec::new();
    let mut qs = vec![0.4_f32, 0.55, 0.75, 1.0, 1.4, 2.0, 2.8, 4.0];
    for q in &mut qs {
        *q = q.clamp(limits.min_q, limits.max_q);
    }
    qs.dedup();
    for hz in grid {
        for &q in &qs {
            let band = cut(hz.round() as u16, q, -1.0);
            let shape = response(&band, &grid);
            candidates.push((band, shape, dot(&shape, &shape)));
        }
    }
    // Even unused (0 dB) bands must be legal in the editor and respect the user's limits.
    let count = fitted_band_count(bands);
    let mut fitted: Vec<_> = (0..count)
        .map(|i| {
            let position = (i as f64 + 0.5) / count as f64;
            cut(limits.hz_at(position).round() as u16, 1.0, 0.0)
        })
        .collect();
    let max_cut = i32::from(limits.max_cut_db) * 10;
    // Matching pursuit: re-pick each band in turn until no change helps.
    for _ in 0..10 {
        let mut changed = false;
        for band in &mut fitted {
            let rest = add(&residual, &response(band, &grid), 1.0);
            let mut best = (0.0, cut(band.freq_hz, 1.0, 0.0));
            for (candidate, shape, norm) in &candidates {
                let along = dot(&rest, shape);
                let gain =
                    clamp_gain_deci_db((10.0 * along / norm).round() as i32).clamp(0, max_cut);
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
    Ok(TargetFit {
        profile: PeqProfile {
            preamp_db: 0.0,
            bands: fitted,
        },
        before_db,
        after_db: center(&mut residual),
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    use proptest::prelude::*;

    const LIMITS: TargetLimits = TargetLimits {
        min_hz: 20,
        max_hz: 10_000,
        min_q: 0.4,
        max_q: 2.0,
        max_cut_db: 10,
        treble_lift_db: Some(6),
    };

    #[test]
    fn reads_common_exports_and_rejects_the_rest() {
        let grid = LIMITS.grid().unwrap();
        let parse = |text| parse_curve(text, &grid);
        let rew = parse("* REW\r\nFreq SPL Phase\r\n20.3 0 9\r\n10000 10 9\r\n20000 80 9");
        let csv = parse("frequency,raw\n20.3,0\n10000,10");
        assert!(rew.is_some());
        assert_eq!(rew, csv);
        for bad in [
            "",
            "30 1\n10000 1",
            "20 1\n9000 1",
            "20 1\n20 1\n10000 1",
            "20 1\n10000 NaN",
        ] {
            assert_eq!(parse(bad), None, "{bad}");
        }
        assert_eq!(parse("Filter 1: ON PK Fc 20 Hz Gain 2 dB Q 1"), None);
    }

    #[test]
    fn ignores_dc_and_ultrasonic_bins_without_relaxing_order_or_coverage() {
        let grid = LIMITS.grid().unwrap();
        let parse = |text| parse_curve(text, &grid);
        let clean = "20 5\n10000 -1";
        let fft = "0 -inf\n20 5\n10000 -1\n22050 -350\n24000 NaN";
        assert_eq!(parse(fft), parse(clean));
        assert_eq!(
            fit_target(fft, clean, 5, LIMITS),
            fit_target(clean, fft, 5, LIMITS)
        );
        for bad in [
            "0 1\n100 1\n10000 1", // DC cannot supply low-end coverage.
            "20 1\n9000 1\n22050 0",
            "20 1\n0 0\n10000 1",
            "20 1\n10000 1\n24000 -350\n22050 -350",
            "20 1\n10000 1\n22050 1\n22050 1",
            "-1 0\n20 1\n10000 1",
            "20 1\n1000 -350\n10000 1",
            "20 1\n10000 1\ninf 0",
        ] {
            assert_eq!(parse(bad), None, "{bad}");
        }
    }

    #[test]
    fn cuts_a_peak_and_ignores_level() {
        let flat = "20 75\n10000 75";
        let peak = "20 88\n400 88\n1000 94\n2500 88\n10000 88";
        for bands in [5, 10] {
            let fit = fit_target(peak, flat, bands, LIMITS).unwrap();
            assert_eq!(fit.profile.bands.len(), usize::from(bands));
            assert!(fit.after_db < 0.25 * fit.before_db);
            let same = fit_target("20 80\n10000 80", flat, bands, LIMITS).unwrap();
            assert!(same.profile.bands.iter().all(|b| b.gain_db == 0.0));
        }
    }

    #[test]
    fn fit_ignores_out_of_range_peaks_and_bounds_inactive_bands() {
        let limits = TargetLimits {
            min_hz: 80,
            max_hz: 6000,
            min_q: 1.7,
            max_q: 1.7,
            ..LIMITS
        };
        let fit = fit_target("20 99\n80 0\n6000 0\n10000 -40", "80 0\n6000 0", 10, limits).unwrap();
        assert!(fit.before_db < 1e-8 && fit.after_db < 1e-8);
        for b in fit.profile.bands {
            assert!((80..=6000).contains(&b.freq_hz) && b.gain_db == 0.0 && b.q == 1.7);
        }
    }

    #[test]
    fn treble_limit_is_relative_and_only_softens_upward_correction() {
        let grid = LIMITS.grid().unwrap();
        for level in [-60.0, 0.0, 80.0] {
            let mut delta = grid.map(|hz| {
                level
                    + if hz < 3000.0 {
                        0.0
                    } else if hz < 8000.0 {
                        14.0
                    } else {
                        -9.0
                    }
            });
            limit_treble(&mut delta, &grid, 3);
            for (db, hz) in delta.into_iter().zip(grid) {
                if hz >= 8000.0 {
                    assert_eq!(db, level - 9.0);
                } else if hz >= 6000.0 {
                    assert_eq!(db, level + 3.0);
                } else if hz <= 3000.0 {
                    assert_eq!(db, level);
                }
            }
        }
    }

    proptest! {
        #![proptest_config(ProptestConfig::with_cases(8))]
        #[test]
        fn any_curve_stays_within_limits(v in prop::collection::vec(-240.0..240.0, GRID_POINTS),
            max_hz in 1000..=10000u16, cut in 1..=12u8, max_q in 0.4..=4.0f32) {
            let limits = TargetLimits { max_hz, max_cut_db: cut, max_q, ..LIMITS };
            let text = LIMITS.grid().unwrap().into_iter().zip(v).map(|(f, db)| format!("{f} {db}\n")).collect::<String>();
            let fit = fit_target(&text, "20 0\n10000 0", 10, limits).unwrap();
            prop_assert!(fit.after_db.is_finite());
            prop_assert_eq!(fit.profile.preamp_db, 0.0);
            for b in fit.profile.bands {
                prop_assert_eq!(b.filter_type, FilterType::Peaking);
                prop_assert!((20..=max_hz).contains(&b.freq_hz));
                prop_assert!((-f32::from(cut)..=0.0).contains(&b.gain_db) && (0.4..=max_q).contains(&b.q));
            }
        }

        #[test]
        fn any_text_is_safe(text in ".{0,512}") {
            let _ = parse_curve(&text, &LIMITS.grid().unwrap());
        }
    }
}
