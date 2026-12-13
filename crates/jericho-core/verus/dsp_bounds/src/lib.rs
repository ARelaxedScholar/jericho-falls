//! Verified implementation of the frozen DSP-bounds contract.
//!
//! This is the Verus twin of the integer decisions in
//! `crates/jericho-core/src/{fit,eq,iso226}.rs`: the same clamp, band-count
//! cap, undo-depth cap, and ISO 226 shape table, proved to return exactly the
//! frozen `spec` values. `edelweiss` stages this file as a candidate next to
//! `spec.rs` and runs `verus --no-cheating`.
//!
//! Do not declare `mod spec;` here: `edelweiss` injects `pub mod spec;` when it
//! stages the candidate, and declaring it locally is a `SpecShadowing`
//! violation.

use vstd::prelude::*;
use crate::spec::{DspBoundsSpec, Iso226ShapeRow};

verus! {

/// Marker type binding the executable twins to `DspBoundsSpec`.
pub struct DspBounds;

impl DspBoundsSpec for DspBounds {
    fn clamp_gain_deci_db(g: i32) -> (result: i32) {
        if g < -120 {
            -120
        } else if g > 120 {
            120
        } else {
            g
        }
    }

    fn fitted_band_count(requested: u8) -> (result: usize) {
        let requested = requested as usize;
        if requested < 16 { requested } else { 16 }
    }

    fn next_undo_depth(depth: u32) -> (result: u32) {
        if depth >= 32 { 32 } else { depth + 1 }
    }

    fn iso226_shape() -> (result: [Iso226ShapeRow; 29]) {
        let rows = [
            Iso226ShapeRow { freq_hz: 20, alpha_milli: 635, l_u_milli: -31500, tf_deci_db: 781 },
            Iso226ShapeRow { freq_hz: 25, alpha_milli: 602, l_u_milli: -27200, tf_deci_db: 687 },
            Iso226ShapeRow { freq_hz: 32, alpha_milli: 569, l_u_milli: -23100, tf_deci_db: 595 },
            Iso226ShapeRow { freq_hz: 40, alpha_milli: 537, l_u_milli: -19300, tf_deci_db: 511 },
            Iso226ShapeRow { freq_hz: 50, alpha_milli: 509, l_u_milli: -16100, tf_deci_db: 440 },
            Iso226ShapeRow { freq_hz: 63, alpha_milli: 482, l_u_milli: -13100, tf_deci_db: 375 },
            Iso226ShapeRow { freq_hz: 80, alpha_milli: 456, l_u_milli: -10400, tf_deci_db: 315 },
            Iso226ShapeRow { freq_hz: 100, alpha_milli: 433, l_u_milli: -8200, tf_deci_db: 265 },
            Iso226ShapeRow { freq_hz: 125, alpha_milli: 412, l_u_milli: -6300, tf_deci_db: 221 },
            Iso226ShapeRow { freq_hz: 160, alpha_milli: 391, l_u_milli: -4600, tf_deci_db: 179 },
            Iso226ShapeRow { freq_hz: 200, alpha_milli: 373, l_u_milli: -3200, tf_deci_db: 144 },
            Iso226ShapeRow { freq_hz: 250, alpha_milli: 357, l_u_milli: -2100, tf_deci_db: 114 },
            Iso226ShapeRow { freq_hz: 315, alpha_milli: 343, l_u_milli: -1200, tf_deci_db: 86 },
            Iso226ShapeRow { freq_hz: 400, alpha_milli: 330, l_u_milli: -500, tf_deci_db: 62 },
            Iso226ShapeRow { freq_hz: 500, alpha_milli: 320, l_u_milli: 0, tf_deci_db: 44 },
            Iso226ShapeRow { freq_hz: 630, alpha_milli: 311, l_u_milli: 400, tf_deci_db: 30 },
            Iso226ShapeRow { freq_hz: 800, alpha_milli: 303, l_u_milli: 500, tf_deci_db: 22 },
            Iso226ShapeRow { freq_hz: 1000, alpha_milli: 300, l_u_milli: 0, tf_deci_db: 24 },
            Iso226ShapeRow { freq_hz: 1250, alpha_milli: 295, l_u_milli: -2700, tf_deci_db: 35 },
            Iso226ShapeRow { freq_hz: 1600, alpha_milli: 292, l_u_milli: -4200, tf_deci_db: 17 },
            Iso226ShapeRow { freq_hz: 2000, alpha_milli: 290, l_u_milli: -1200, tf_deci_db: -13 },
            Iso226ShapeRow { freq_hz: 2500, alpha_milli: 290, l_u_milli: 1400, tf_deci_db: -42 },
            Iso226ShapeRow { freq_hz: 3150, alpha_milli: 289, l_u_milli: 2300, tf_deci_db: -60 },
            Iso226ShapeRow { freq_hz: 4000, alpha_milli: 289, l_u_milli: 1000, tf_deci_db: -54 },
            Iso226ShapeRow { freq_hz: 5000, alpha_milli: 289, l_u_milli: -2300, tf_deci_db: -15 },
            Iso226ShapeRow { freq_hz: 6300, alpha_milli: 293, l_u_milli: -7200, tf_deci_db: 60 },
            Iso226ShapeRow { freq_hz: 8000, alpha_milli: 303, l_u_milli: -11200, tf_deci_db: 126 },
            Iso226ShapeRow { freq_hz: 10000, alpha_milli: 323, l_u_milli: -10900, tf_deci_db: 139 },
            Iso226ShapeRow { freq_hz: 12500, alpha_milli: 354, l_u_milli: -3500, tf_deci_db: 123 },
        ];
        proof {
            assert(rows@ =~= crate::spec::iso226_shape_rows()) by (compute);
            assert(crate::spec::iso226_shape_ok(rows@)) by (compute);
        }
        rows
    }

    fn sanitize_hardware_bands(
        gains_deci_db: &Vec<i32>,
        profile_band_cap: Option<u8>,
    ) -> (result: Vec<i32>) {
        let mut out: Vec<i32> = Vec::new();
        let cap = match profile_band_cap {
            Some(c) => c,
            None => return out,
        };
        let max_len = Self::fitted_band_count(cap);
        let input_len = gains_deci_db.len();
        let limit = if input_len < max_len { input_len } else { max_len };

        let mut i: usize = 0;
        while i < limit
            invariant
                i <= limit,
                limit <= input_len,
                limit <= max_len,
                max_len == crate::spec::fitted_band_count(cap as int),
                max_len <= cap as int,
                max_len <= 16,
                input_len == gains_deci_db@.len(),
                out@.len() == i as int,
                forall|j: int| 0 <= j < i as int ==>
                    -120 <= #[trigger] out@[j] <= 120
                    && out@[j] as int == crate::spec::clamp_gain_deci_db(gains_deci_db@[j] as int),
            decreases limit - i,
        {
            let clamped = Self::clamp_gain_deci_db(gains_deci_db[i]);
            out.push(clamped);
            i = i + 1;
        }
        out
    }
}

}
