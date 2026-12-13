//! Verified implementation of the frozen gain read-back contract.
//!
//! This is the Verus twin of `crates/jericho-core/src/gain_readback.rs`: the
//! same four-arm classifier, proved to return exactly the frozen
//! `spec::classify_gain_readback` table for every `u8`. `edelweiss` stages this
//! file as a candidate next to `spec.rs` and runs `verus --no-cheating`.
//!
//! Do not declare `mod spec;` here: `edelweiss` injects `pub mod spec;` when it
//! stages the candidate, and declaring it locally is a `SpecShadowing`
//! violation.

use vstd::prelude::*;
use crate::spec::{GainReadbackClass, GainReadbackSpec};

verus! {

/// Marker type binding the executable classifier to `GainReadbackSpec`.
pub struct SpaceTravel2GainReadback;

impl GainReadbackSpec for SpaceTravel2GainReadback {
    fn classify(byte: u8) -> (result: GainReadbackClass) {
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
}

}
