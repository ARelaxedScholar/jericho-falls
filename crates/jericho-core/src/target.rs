//! Offline AutoEq matching of a measured frequency response to a target.
//! Unlike a ParametricEQ.txt profile, neither input is a set of filters.

use crate::dsp::{GRID_POINTS, MIN_FREQ_HZ, biquad_coefficients, compute_peq_response_db};
use crate::fit::{clamp_gain_deci_db, fitted_band_count};
use crate::peq::{FilterType, PeqBand, PeqProfile};
use thiserror::Error;

// Don't try to invert the steep roll-off of an ear simulator above 10 kHz.
const HIGH_HZ: f64 = 10_000.0;
const MAX_BYTES: usize = 256 * 1024;
type Curve = [f64; GRID_POINTS];

#[derive(Debug, Error, PartialEq)]
pub enum CurveError {
    #[error("File exceeds 256 KiB")]
    TooLarge,
    #[error("Line {0}: expected two columns (Hz and dB)")]
    InvalidRow(usize),
    #[error("Line {0}: frequencies must be positive and strictly increasing")]
    Frequency(usize),
    #[error("Line {0}: expected a finite level between -240 and 240 dB")]
    Level(usize),
    #[error("The curve must cover 20 Hz through 10 kHz")]
    Coverage,
    #[error("Invalid response grid")]
    InvalidGrid,
    #[error("Choose 5 or 10 bands")]
    BandCount,
}

fn frequencies() -> Curve {
    std::array::from_fn(|i| {
        let t = i as f64 / (GRID_POINTS - 1) as f64;
        MIN_FREQ_HZ * (HIGH_HZ / MIN_FREQ_HZ).powf(t)
    })
}

/// Parse a two-column TXT/CSV response onto the same log grid for both inputs.
/// Reject malformed rows, duplicates and gaps at either end rather than silently
/// extrapolating. Extra samples outside the analysis range are allowed.
pub fn parse_response_curve(text: &str) -> Result<Curve, CurveError> {
    if text.len() > MAX_BYTES {
        return Err(CurveError::TooLarge);
    }
    let mut previous: Option<(f64, f64)> = None;
    let mut grid = frequencies();
    let mut pending = grid.iter_mut().peekable();
    let mut allow_header = true;
    for (index, raw) in text.trim_start_matches('\u{feff}').lines().enumerate() {
        let line = index + 1;
        let row = raw.split('#').next().unwrap_or_default().trim();
        if row.is_empty() || row.starts_with('*') {
            continue;
        }
        let (hz, db) = if let Some((a, b)) = row.split_once([',', ';']) {
            (a.trim(), b.trim())
        } else {
            let mut fields = row.split_whitespace();
            match (fields.next(), fields.next(), fields.next()) {
                (Some(a), Some(b), None) => (a, b),
                _ => return Err(CurveError::InvalidRow(line)),
            }
        };
        let header = allow_header
            && matches!(
                hz.to_ascii_lowercase().as_str(),
                "frequency" | "frequency (hz)" | "freq" | "hz"
            )
            && matches!(
                db.to_ascii_lowercase().as_str(),
                "db" | "spl" | "raw" | "spl (db)" | "level" | "target"
            );
        allow_header = false;
        if header {
            continue;
        }
        let hz: f64 = hz.parse().map_err(|_| CurveError::InvalidRow(line))?;
        let db: f64 = db.parse().map_err(|_| CurveError::InvalidRow(line))?;
        if !hz.is_finite() || hz <= 0.0 || previous.is_some_and(|(last, _)| hz <= last) {
            return Err(CurveError::Frequency(line));
        }
        if !(-240.0..=240.0).contains(&db) {
            return Err(CurveError::Level(line));
        }
        if let Some((last_hz, last_db)) = previous {
            while let Some(sample) = pending.next_if(|f| **f <= hz) {
                // ln can round adjacent, distinct frequencies to the same value.
                let span = hz.ln() - last_hz.ln();
                let fraction = if span == 0.0 {
                    0.0
                } else {
                    (sample.ln() - last_hz.ln()) / span
                };
                *sample = (last_db + (db - last_db) * fraction).clamp(-240.0, 240.0);
            }
        } else if hz > MIN_FREQ_HZ {
            return Err(CurveError::Coverage);
        }
        previous = Some((hz, db));
    }
    if pending.next().is_some() {
        return Err(CurveError::Coverage);
    }
    Ok(grid)
}

#[derive(Debug)]
pub struct TargetFit {
    pub profile: PeqProfile,
    /// Level-matched RMS difference in dB over the analysis grid.
    pub before_db: f64,
    pub after_db: f64,
}

fn center(values: &mut Curve) -> f64 {
    let mean = values.iter().sum::<f64>() / GRID_POINTS as f64;
    let mut sum = 0.0;
    for v in values {
        *v -= mean;
        sum += *v * *v;
    }
    (sum / GRID_POINTS as f64).sqrt()
}

fn response(band: PeqBand, grid: &Curve) -> Curve {
    let Some(coeff) = biquad_coefficients(
        band.filter_type,
        f64::from(band.freq_hz),
        f64::from(band.gain_db),
        f64::from(band.q),
    ) else {
        return [0.0; GRID_POINTS];
    };
    grid.map(|hz| coeff.magnitude_db(hz))
}

/// Fit five or ten shared, cuts-only bells. The starting reference is the peak
/// of target minus measurement, not the absolute SPL of either recording.
/// Re-estimate the constant level offset after each sweep. This path is only
/// used on file import, not by the live composite/hardware refitter.
pub fn fit_autoeq_target(
    measurement: &[f64],
    target: &[f64],
    bands: u8,
) -> Result<TargetFit, CurveError> {
    if !matches!(bands, 5 | 10) {
        return Err(CurveError::BandCount);
    }
    if measurement.len() != GRID_POINTS
        || target.len() != GRID_POINTS
        || !measurement
            .iter()
            .chain(target)
            .all(|v| (-240.0..=240.0).contains(v))
    {
        return Err(CurveError::InvalidGrid);
    }
    let mut delta = [0.0; GRID_POINTS];
    for ((slot, desired), actual) in delta.iter_mut().zip(target).zip(measurement) {
        *slot = desired - actual;
    }
    let before_db = center(&mut delta);
    let peak = delta.iter().copied().fold(0.0, f64::max);
    let mut residual = delta.map(|v| (v - peak).max(-24.0));
    let grid = frequencies();
    let count = fitted_band_count(bands);
    let mut fitted: Vec<_> = (0..count)
        .map(|i| PeqBand {
            filter_type: FilterType::Peaking,
            freq_hz: (MIN_FREQ_HZ * (HIGH_HZ / MIN_FREQ_HZ).powf((i as f64 + 0.5) / count as f64))
                .round() as u16,
            q: 1.0,
            gain_db: 0.0,
        })
        .collect();

    // Project the residual onto unit cuts to shortlist a centre, Q and gain.
    // The true RBJ response is not linear in gain: only accept an improvement
    // evaluated with the actual quantized band, not the linear estimate.
    let mut candidates = Vec::new();
    for hz in grid {
        for q in [0.4, 0.55, 0.75, 1.0, 1.4, 2.0, 2.8, 4.0] {
            let band = PeqBand {
                filter_type: FilterType::Peaking,
                freq_hz: hz.round() as u16,
                gain_db: -1.0,
                q,
            };
            let unit = response(band, &grid);
            let norm = unit.iter().map(|v| v * v).sum::<f64>();
            candidates.push((band, unit, norm));
        }
    }
    for _ in 0..10 {
        let mut changed = false;
        for band in &mut fitted {
            let mut remaining = residual;
            for (slot, old) in remaining.iter_mut().zip(response(*band, &grid)) {
                *slot += old;
            }
            let mut best = *band;
            let mut improvement = 0.0;
            for (candidate, unit, norm) in &candidates {
                let dot: f64 = remaining.iter().zip(unit).map(|(r, u)| r * u).sum();
                let gain = clamp_gain_deci_db((10.0 * dot / norm).round() as i32).max(0);
                let cut = f64::from(gain) / 10.0;
                let score = cut * (2.0 * dot - cut * norm);
                if score > improvement {
                    improvement = score;
                    best = PeqBand {
                        gain_db: -(cut as f32),
                        ..*candidate
                    };
                }
            }
            if improvement == 0.0 {
                best.gain_db = 0.0;
            }
            if best == *band {
                continue;
            }
            for (slot, new) in remaining.iter_mut().zip(response(best, &grid)) {
                *slot -= new;
            }
            let energy = |curve: &Curve| curve.iter().map(|v| v * v).sum::<f64>();
            if energy(&remaining) + 1e-10 < energy(&residual) {
                residual = remaining;
                *band = best;
                changed = true;
            }
        }
        center(&mut residual);
        if !changed {
            break;
        }
    }
    fitted.sort_by_key(|band| band.freq_hz);
    let mut profile = PeqProfile {
        preamp_db: 0.0,
        bands: fitted,
    };
    for (slot, db) in delta
        .iter_mut()
        .zip(compute_peq_response_db(&profile, &grid))
    {
        *slot -= db;
    }
    let after_db = center(&mut delta);
    if after_db > before_db {
        for band in &mut profile.bands {
            band.gain_db = 0.0;
        }
    }
    Ok(TargetFit {
        profile,
        before_db,
        after_db: after_db.min(before_db),
    })
}
