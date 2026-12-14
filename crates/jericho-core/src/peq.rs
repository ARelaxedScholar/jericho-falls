//! Parametric EQ model types and hardware-verified 39-byte wire packing.
//!
//! Live capture on Space Travel 2 firmware `1.6.0` (`PROTOCOL_VECTORS.md` §4.2)
//! verified the exact 39-byte (`4 + 5 * 7`) shared-stereo PEQ payload:
//!
//! - Byte `0`: start band index (`0x00`)
//! - Byte `1`: end band index (`0x04`, i.e. 5 bands)
//! - Bytes `2..=3`: global preamp (`i16` big-endian in `1/60 dB`)
//! - Bands `0..5` (7 bytes each at `4 + i * 7`):
//!   - `+0..=+1`: centre frequency in Hz (`u16` big-endian, `20..=20_000`)
//!   - `+2..=+3`: Q-factor in `Q4.12` (`u16` big-endian, `round(Q * 4096)`)
//!   - `+4`: filter type (`0x00` = `Peaking`)
//!   - `+5..=+6`: band gain (`i16` big-endian in `1/60 dB`, clamped to `[-12, +12] dB`)

use serde::{Deserialize, Serialize};

use crate::constants;
use crate::error::ProtocolError;

/// Biquad filter shape for a single PEQ band.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
pub enum FilterType {
    /// Peaking / parametric band (`0x00` on Space Travel 2 RFCOMM).
    Peaking,
    /// Low-shelf band.
    LowShelf,
    /// High-shelf band.
    HighShelf,
}

/// One PEQ band as the user / AutoEq profile expresses it (dB domain).
#[derive(Debug, Clone, Copy, PartialEq, Serialize, Deserialize)]
pub struct PeqBand {
    /// Biquad shape.
    pub filter_type: FilterType,
    /// Centre frequency in Hz (`20..=20_000` per §4.2).
    pub freq_hz: u16,
    /// Gain in dB.
    pub gain_db: f32,
    /// Quality factor.
    pub q: f32,
}

/// A full hardware PEQ curve.
///
/// §4.2 locks a shared stereo curve (`4 + 5 * 7 = 39` bytes); per-ear L/R
/// balance is applied by the Android software layer, never in this payload.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct PeqProfile {
    /// Global preamp / post-gain in dB.
    pub preamp_db: f32,
    /// Ordered bands.
    pub bands: Vec<PeqBand>,
}

impl PeqProfile {
    /// Number of bands, saturating at [`u8::MAX`] for pathological inputs.
    #[must_use]
    pub fn band_count(&self) -> u8 {
        u8::try_from(self.bands.len()).unwrap_or(u8::MAX)
    }
}

/// Neutral fallback centre frequencies (Hz) used to pad profiles with fewer
/// than 5 bands into the fixed 5-band hardware slot layout.
const NEUTRAL_PAD_FREQS_HZ: [u16; 5] = [60, 250, 1_000, 4_000, 10_000];

/// Neutral fallback centre frequencies (Hz) used to pad profiles with fewer
/// than 10 bands into the fixed 10-band hardware slot layout (Pudding `fw 3.5.6`).
const NEUTRAL_PAD_FREQS_10_HZ: [u16; 10] = [
    32, 64, 125, 250, 500, 1_000, 2_000, 4_000, 8_000, 16_000,
];

/// Default Q (`1 / sqrt(2) ~= 0.707`, wire `0x0B4F`) for neutral padded bands.
const NEUTRAL_PAD_Q: f32 = 0.707;

fn encode_gain_sixtieths_db(gain_db: f32, max_abs_db: f32) -> [u8; 2] {
    let finite = if gain_db.is_finite() { gain_db } else { 0.0 };
    let clamped = finite.clamp(-max_abs_db, max_abs_db);
    let scaled = (clamped * constants::PEQ_GAIN_SCALE_PER_DB).round();
    let raw = scaled.clamp(f32::from(i16::MIN), f32::from(i16::MAX)) as i16;
    raw.to_be_bytes()
}

fn encode_q4_12(q: f32) -> [u8; 2] {
    let finite = if q.is_finite() { q } else { NEUTRAL_PAD_Q };
    let clamped = finite.clamp(0.1, 15.99);
    let scaled = (clamped * constants::PEQ_Q_SCALE).round();
    let raw = scaled.clamp(1.0, f32::from(u16::MAX)) as u16;
    raw.to_be_bytes()
}

/// Pack a [`PeqProfile`] into the hardware-verified 39-byte shared-stereo PEQ
/// payload (`PROTOCOL_VECTORS.md` §4.2).
///
/// Band gains are hard-clamped to `[-12.0, +12.0] dB`, frequencies to
/// `20..=20_000 Hz`, and profiles with fewer than 5 bands are padded with
/// neutral `0.0 dB` peaking bands.
#[must_use]
pub fn pack_peq_39_bytes(profile: &PeqProfile) -> [u8; constants::PEQ_PAYLOAD_LEN] {
    let mut out = [0u8; constants::PEQ_PAYLOAD_LEN];
    let [pre0, pre1] = encode_gain_sixtieths_db(profile.preamp_db, 24.0);
    if let Some(header) = out.get_mut(0..4) {
        header.copy_from_slice(&[
            constants::ST2_RF_PEQ_START_BAND,
            constants::ST2_RF_PEQ_END_BAND,
            pre0,
            pre1,
        ]);
    }

    let mut band_idx = 0usize;
    while band_idx < usize::from(constants::PEQ_BAND_COUNT) {
        let base = 4 + band_idx * 7;
        let (freq_hz, q, gain_db) = match profile.bands.get(band_idx) {
            Some(band) => (band.freq_hz.clamp(20, 20_000), band.q, band.gain_db),
            None => (
                NEUTRAL_PAD_FREQS_HZ
                    .get(band_idx)
                    .copied()
                    .unwrap_or(1_000),
                NEUTRAL_PAD_Q,
                0.0,
            ),
        };
        let [f0, f1] = freq_hz.to_be_bytes();
        let [q0, q1] = encode_q4_12(q);
        let [g0, g1] = encode_gain_sixtieths_db(gain_db, 12.0);

        if let Some(slot) = out.get_mut(base..base + 7) {
            slot.copy_from_slice(&[
                f0,
                f1,
                q0,
                q1,
                constants::ST2_RF_PEQ_FILTER_PEAKING,
                g0,
                g1,
            ]);
        }
        band_idx += 1;
    }

    out
}

/// Pack a [`PeqProfile`] into the hardware-verified 74-byte 10-band
/// shared-stereo PEQ payload (Moondrop Pudding `fw 3.5.6`,
/// `PROTOCOL_VECTORS.md` §4.2).
///
/// Band gains are hard-clamped to `[-12.0, +12.0] dB`, frequencies to
/// `20..=20_000 Hz`, and profiles with fewer than 10 bands are padded with
/// neutral `0.0 dB` peaking bands.
#[must_use]
pub fn pack_peq_74_bytes(profile: &PeqProfile) -> [u8; constants::PEQ_10_PAYLOAD_LEN] {
    let mut out = [0u8; constants::PEQ_10_PAYLOAD_LEN];
    let [pre0, pre1] = encode_gain_sixtieths_db(profile.preamp_db, 24.0);
    if let Some(header) = out.get_mut(0..4) {
        header.copy_from_slice(&[
            constants::ST2_RF_PEQ_START_BAND,
            constants::PUDDING_RF_PEQ_END_BAND,
            pre0,
            pre1,
        ]);
    }

    let mut band_idx = 0usize;
    while band_idx < usize::from(constants::PEQ_10_BAND_COUNT) {
        let base = 4 + band_idx * 7;
        let (freq_hz, q, gain_db) = match profile.bands.get(band_idx) {
            Some(band) => (band.freq_hz.clamp(20, 20_000), band.q, band.gain_db),
            None => (
                NEUTRAL_PAD_FREQS_10_HZ
                    .get(band_idx)
                    .copied()
                    .unwrap_or(1_000),
                NEUTRAL_PAD_Q,
                0.0,
            ),
        };
        let [f0, f1] = freq_hz.to_be_bytes();
        let [q0, q1] = encode_q4_12(q);
        let [g0, g1] = encode_gain_sixtieths_db(gain_db, 12.0);

        if let Some(slot) = out.get_mut(base..base + 7) {
            slot.copy_from_slice(&[
                f0,
                f1,
                q0,
                q1,
                constants::ST2_RF_PEQ_FILTER_PEAKING,
                g0,
                g1,
            ]);
        }
        band_idx += 1;
    }

    out
}

fn unpack_peq_block(
    raw: &[u8],
    expected_len: usize,
    band_count: u8,
) -> Result<PeqProfile, ProtocolError> {
    if raw.len() != expected_len {
        return Err(ProtocolError::InvalidPayloadLength {
            feature: constants::ST2_RF_FEATURE_PEQ_REPLY,
            command: constants::GAIA_CMD_PEQ_READ,
            expected: expected_len,
            actual: raw.len(),
        });
    }

    let preamp_raw = i16::from_be_bytes([
        raw.get(2).copied().unwrap_or(0),
        raw.get(3).copied().unwrap_or(0),
    ]);
    let preamp_db = f32::from(preamp_raw) / constants::PEQ_GAIN_SCALE_PER_DB;

    let mut bands = Vec::with_capacity(usize::from(band_count));
    let mut band_idx = 0usize;
    while band_idx < usize::from(band_count) {
        let base = 4 + band_idx * 7;
        let Some(chunk) = raw.get(base..base + 7) else {
            break;
        };
        let freq_hz = u16::from_be_bytes([
            chunk.first().copied().unwrap_or(0),
            chunk.get(1).copied().unwrap_or(0),
        ]);
        let q_raw = u16::from_be_bytes([
            chunk.get(2).copied().unwrap_or(0),
            chunk.get(3).copied().unwrap_or(0),
        ]);
        let filter_byte = chunk.get(4).copied().unwrap_or(0);
        let filter_type = match filter_byte {
            constants::ST2_RF_PEQ_FILTER_PEAKING => FilterType::Peaking,
            other => {
                return Err(ProtocolError::UnknownWireValue {
                    field: "PeqFilterType",
                    value: other,
                });
            }
        };
        let gain_raw = i16::from_be_bytes([
            chunk.get(5).copied().unwrap_or(0),
            chunk.get(6).copied().unwrap_or(0),
        ]);
        bands.push(PeqBand {
            filter_type,
            freq_hz,
            gain_db: f32::from(gain_raw) / constants::PEQ_GAIN_SCALE_PER_DB,
            q: f32::from(q_raw) / constants::PEQ_Q_SCALE,
        });
        band_idx += 1;
    }

    Ok(PeqProfile { preamp_db, bands })
}

/// Unpack a hardware-verified 39-byte `0B 05` PEQ read-back payload into a
/// [`PeqProfile`].
///
/// # Errors
///
/// Returns [`ProtocolError::InvalidPayloadLength`] if `raw.len() != 39`, or
/// [`ProtocolError::UnknownWireValue`] for an unverified filter-type byte.
pub fn unpack_peq_39_bytes(raw: &[u8]) -> Result<PeqProfile, ProtocolError> {
    unpack_peq_block(raw, constants::PEQ_PAYLOAD_LEN, constants::PEQ_BAND_COUNT)
}

/// Unpack a hardware-verified 74-byte `0B 05` 10-band PEQ read-back payload
/// (Moondrop Pudding `fw 3.5.6`) into a [`PeqProfile`].
///
/// # Errors
///
/// Returns [`ProtocolError::InvalidPayloadLength`] if `raw.len() != 74`, or
/// [`ProtocolError::UnknownWireValue`] for an unverified filter-type byte.
pub fn unpack_peq_74_bytes(raw: &[u8]) -> Result<PeqProfile, ProtocolError> {
    unpack_peq_block(
        raw,
        constants::PEQ_10_PAYLOAD_LEN,
        constants::PEQ_10_BAND_COUNT,
    )
}
