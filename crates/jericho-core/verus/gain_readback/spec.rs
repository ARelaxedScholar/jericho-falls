//! Frozen Verus contract for the Space Travel 2 Classic SPP/RFCOMM gain
//! read-back classifier (`PROTOCOL_VECTORS.md` §2A.3, `SPEC.md` §2.3, and
//! `AGENTS.md` §3).
//!
//! Live hardware verification on Space Travel 2 firmware `1.6.0` confirmed
//! all three `1F 01` read-back replies:
//! * `0x00` => `High` (`FF 04 00 01 00 1D 1F 01 00`)
//! * `0x01` => `Medium` (`FF 04 00 01 00 1D 1F 01 01`)
//! * `0x02` => `Low` (`FF 04 00 01 00 1D 1F 01 02`)
//! * Every other byte (`0x03..=0xFF`) => `Unknown`.
//!
//! `crates/jericho-core/src/gain_readback.rs` is the runtime twin of this
//! classifier; `SpaceTravel2RfcommCodec::decode_frame` calls it. Freeze this
//! file with:
//!
//! ```text
//! edw freeze crates/jericho-core/verus/gain_readback/spec.rs \
//!   --out crates/jericho-core/verus/gain_readback/spec.edw.lock.json --json
//! ```
//!
//! Re-freezing is required whenever this file changes; the verification gate
//! passes the on-disk spec to `verify_with_lockfile` so a stale lockfile is
//! rejected with `SpecHashMismatch`.

use vstd::prelude::*;

verus! {

/// Outcome of classifying one `1F 01` gain read-back byte.
pub enum GainReadbackClass {
    /// `0x00`: hardware-verified read-back value for `High`.
    High,
    /// `0x01`: hardware-verified read-back value for `Medium`.
    Medium,
    /// `0x02`: hardware-verified read-back value for `Low`.
    Low,
    /// Every other byte (`0x03..=0xFF`): no mapping in the verified table.
    Unknown,
}

/// Frozen classification table for the `1F 01` gain read-back byte.
///
/// The body is the authority for the proof: the candidate must show its
/// executable classifier returns exactly this value for every `u8`.
pub open spec fn classify_gain_readback(byte: u8) -> GainReadbackClass {
    if byte == 0x00 {
        GainReadbackClass::High
    } else if byte == 0x01 {
        GainReadbackClass::Medium
    } else if byte == 0x02 {
        GainReadbackClass::Low
    } else {
        GainReadbackClass::Unknown
    }
}

/// Executable contract every verified read-back classifier must implement.
pub trait GainReadbackSpec {
    /// Classify one read-back byte.
    ///
    /// The postconditions pin the exact bijection over `{0x00, 0x01, 0x02}`
    /// (`High`, `Medium`, `Low`) and `Unknown` for every other `u8`.
    fn classify(byte: u8) -> (result: GainReadbackClass)
        ensures
            result == classify_gain_readback(byte),
            (byte == 0x00) == (result is High),
            (byte == 0x01) == (result is Medium),
            (byte == 0x02) == (result is Low),
            (byte != 0x00 && byte != 0x01 && byte != 0x02) == (result is Unknown);
}

}
