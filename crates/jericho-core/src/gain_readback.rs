//! Classification of the Space Travel 2 Classic SPP/RFCOMM gain read-back byte.
//!
//! Live hardware verification on Space Travel 2 firmware `1.6.0` confirmed
//! all three `1F 01` read-back values (`PROTOCOL_VECTORS.md` §2A.3):
//! `0x00` = `High`, `0x01` = `Medium`, `0x02` = `Low`, and every other byte
//! (`0x03..=0xFF`) is an unknown wire value.
//!
//! This module is the single pure implementation of that table. The executable
//! codec (`SpaceTravel2RfcommCodec::decode_frame`) calls it, and the frozen
//! Verus contract in `verus/gain_readback/spec.rs` states the same four-way
//! classification; `tests/edelweiss_gate.rs` requires `edelweiss` to prove the
//! classifier satisfies it before the gate passes.

use crate::constants;

/// Outcome of classifying one `1F 01` gain read-back byte — §2A.3.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum GainReadbackClass {
    /// `0x00`: hardware-verified read-back value for `High`.
    High,
    /// `0x01`: hardware-verified read-back value for `Medium`.
    Medium,
    /// `0x02`: hardware-verified read-back value for `Low`.
    Low,
    /// Every other byte: no mapping in the verified table.
    Unknown,
}

impl GainReadbackClass {
    /// Classify a `1F 01` gain read-back byte against §2A.3.
    #[must_use]
    pub const fn classify(byte: u8) -> Self {
        match byte {
            constants::ST2_GAIN_HIGH => Self::High,
            constants::ST2_GAIN_MEDIUM => Self::Medium,
            constants::ST2_GAIN_LOW => Self::Low,
            _ => Self::Unknown,
        }
    }
}
