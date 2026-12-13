//! Parametric EQ model types.
//!
//! The wire packing of [`PeqProfile`] into the 39-byte block is **not**
//! implemented here: byte offsets 0..39 are marked `[VERIFY]` in
//! `PROTOCOL_VECTORS.md` §4.2, so encoders return
//! [`crate::ProtocolError::UnverifiedProtocolField`] instead of guessing
//! endianness, fixed-point scale, or filter-type codes.

use serde::{Deserialize, Serialize};

/// Biquad filter shape for a single PEQ band.
///
/// The wire values (`0x00` / `0x01` / `0x02`) are `[VERIFY]` and therefore
/// deliberately absent.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
pub enum FilterType {
    /// Peaking / parametric band.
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
/// §4.2 locks a shared stereo curve (`4 + 5 * 7 = 39` bytes) for Space
/// Travel Gen 1; per-ear L/R balance is applied by the Android software layer,
/// never in this payload.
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
