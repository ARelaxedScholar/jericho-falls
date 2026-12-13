//! Frozen Verus contract for the Milestone 1 DSP integer bounds
//! (`SPEC.md` §4, `SPEC.md` §5.2, and `AGENTS.md` §3).
//!
//! Verus has no `f32` / `f64` model, so this contract deliberately covers only
//! the integer-shaped decisions inside the DSP core: the gain clamp, the
//! fitted band-count cap, the bounded undo depth, and the *shape* of the
//! ISO 226:2023 Table 1 parameter table. It does **not** model biquad
//! magnitude, the ISO 226 contour formula, fit least-squares error/accuracy,
//! AutoEq string parsing, calibration float mapping, or protocol fields;
//! those stay `proptest`-gated and are outside this proof's scope (see the
//! `AGENTS.md` §5 paragraph).
//!
//! `crates/jericho-core/src/fit.rs`, `eq.rs`, and `iso226.rs` are the runtime
//! twins of these contracts. Freeze this file with:
//!
//! ```text
//! edw freeze crates/jericho-core/verus/dsp_bounds/spec.rs \
//!   --out crates/jericho-core/verus/dsp_bounds/spec.edw.lock.json --json
//! ```
//!
//! Re-freezing is required whenever this file changes; the verification gate
//! passes the on-disk spec to `verify_with_lockfile` so a stale lockfile is
//! rejected with `SpecHashMismatch`.
//!
//! # Modelling conventions
//!
//! * All gains are **integer deci-dB** (`1.0 dB == 10`), so the hardware band
//!   range `[-12.0, +12.0] dB` is exactly `[-120, 120]`.
//! * `Iso226ShapeRow.freq_hz` is `u16`. The standard's 31.5 Hz third-octave
//!   centre cannot be represented exactly; this table stores the nearest
//!   integer hertz (`32`, i.e. round-half-up), and the runtime pin test applies
//!   the same `.round()` mapping. Every other centre is already integral.
//! * `alpha_milli`, `l_u_milli`, and `tf_deci_db` are the Table 1 values scaled
//!   by `1000`, `1000`, and `10` respectively. The 1 kHz reference row is
//!   therefore frozen as `(1000, 300, 0, 24)`.

use vstd::prelude::*;

verus! {

/// One ISO 226:2023 Table 1 row in integer units.
pub struct Iso226ShapeRow {
    /// Third-octave centre frequency in Hz (nearest integer; see module docs).
    pub freq_hz: u16,
    /// Loudness-perception exponent `alpha_f`, scaled by 1000.
    pub alpha_milli: u32,
    /// Inner-ear transfer magnitude `L_U` in dB, scaled by 1000.
    pub l_u_milli: i32,
    /// Threshold of hearing `T_f` in dB, scaled by 10 (deci-dB).
    pub tf_deci_db: i32,
}

/// Frozen gain clamp in integer deci-dB.
///
/// The hardware PEQ contract (`SPEC.md` §5.2) clamps every band gain to
/// `[-12.0, +12.0] dB`, i.e. `[-120, 120]` deci-dB. The clamp is idempotent:
/// clamping an already-clamped value is a no-op.
pub open spec fn clamp_gain_deci_db(g: int) -> int {
    if g < -120 {
        -120
    } else if g > 120 {
        120
    } else {
        g
    }
}

/// Frozen fitted-band count: `min(requested, 16)`.
///
/// `fit::MAX_FIT_BANDS` is 16. A request is never exceeded, and the emitted
/// band count is exactly the request capped at 16 for every `u8`.
pub open spec fn fitted_band_count(requested: int) -> int {
    if requested < 16 { requested } else { 16 }
}

/// Frozen post-push undo depth: `min(depth + 1, 32)`.
///
/// The undo stack is bounded to 32 entries (`eq::UNDO_STACK_LIMIT`), grows by
/// one per edit below the cap, never shrinks on push, and is at least one
/// after any non-zero starting depth.
pub open spec fn next_undo_depth(depth: int) -> int {
    if depth + 1 < 32 { depth + 1 } else { 32 }
}

/// The 29 ISO 226:2023 Table 1 rows in integer units.
///
/// This sequence is the frozen authority for the shipped
/// `iso226::ISO226_BANDS` table: exactly 29 rows, strictly increasing centre
/// frequencies from 20 Hz to 12500 Hz, and a 1 kHz reference row of
/// `(1000, 300, 0, 24)`.
pub open spec fn iso226_shape_rows() -> Seq<Iso226ShapeRow> {
    seq![
        Iso226ShapeRow { freq_hz: 20, alpha_milli: 635, l_u_milli: -31500i32, tf_deci_db: 781i32 },
        Iso226ShapeRow { freq_hz: 25, alpha_milli: 602, l_u_milli: -27200i32, tf_deci_db: 687i32 },
        Iso226ShapeRow { freq_hz: 32, alpha_milli: 569, l_u_milli: -23100i32, tf_deci_db: 595i32 },
        Iso226ShapeRow { freq_hz: 40, alpha_milli: 537, l_u_milli: -19300i32, tf_deci_db: 511i32 },
        Iso226ShapeRow { freq_hz: 50, alpha_milli: 509, l_u_milli: -16100i32, tf_deci_db: 440i32 },
        Iso226ShapeRow { freq_hz: 63, alpha_milli: 482, l_u_milli: -13100i32, tf_deci_db: 375i32 },
        Iso226ShapeRow { freq_hz: 80, alpha_milli: 456, l_u_milli: -10400i32, tf_deci_db: 315i32 },
        Iso226ShapeRow { freq_hz: 100, alpha_milli: 433, l_u_milli: -8200i32, tf_deci_db: 265i32 },
        Iso226ShapeRow { freq_hz: 125, alpha_milli: 412, l_u_milli: -6300i32, tf_deci_db: 221i32 },
        Iso226ShapeRow { freq_hz: 160, alpha_milli: 391, l_u_milli: -4600i32, tf_deci_db: 179i32 },
        Iso226ShapeRow { freq_hz: 200, alpha_milli: 373, l_u_milli: -3200i32, tf_deci_db: 144i32 },
        Iso226ShapeRow { freq_hz: 250, alpha_milli: 357, l_u_milli: -2100i32, tf_deci_db: 114i32 },
        Iso226ShapeRow { freq_hz: 315, alpha_milli: 343, l_u_milli: -1200i32, tf_deci_db: 86i32 },
        Iso226ShapeRow { freq_hz: 400, alpha_milli: 330, l_u_milli: -500i32, tf_deci_db: 62i32 },
        Iso226ShapeRow { freq_hz: 500, alpha_milli: 320, l_u_milli: 0i32, tf_deci_db: 44i32 },
        Iso226ShapeRow { freq_hz: 630, alpha_milli: 311, l_u_milli: 400i32, tf_deci_db: 30i32 },
        Iso226ShapeRow { freq_hz: 800, alpha_milli: 303, l_u_milli: 500i32, tf_deci_db: 22i32 },
        Iso226ShapeRow { freq_hz: 1000, alpha_milli: 300, l_u_milli: 0i32, tf_deci_db: 24i32 },
        Iso226ShapeRow { freq_hz: 1250, alpha_milli: 295, l_u_milli: -2700i32, tf_deci_db: 35i32 },
        Iso226ShapeRow { freq_hz: 1600, alpha_milli: 292, l_u_milli: -4200i32, tf_deci_db: 17i32 },
        Iso226ShapeRow { freq_hz: 2000, alpha_milli: 290, l_u_milli: -1200i32, tf_deci_db: -13i32 },
        Iso226ShapeRow { freq_hz: 2500, alpha_milli: 290, l_u_milli: 1400i32, tf_deci_db: -42i32 },
        Iso226ShapeRow { freq_hz: 3150, alpha_milli: 289, l_u_milli: 2300i32, tf_deci_db: -60i32 },
        Iso226ShapeRow { freq_hz: 4000, alpha_milli: 289, l_u_milli: 1000i32, tf_deci_db: -54i32 },
        Iso226ShapeRow { freq_hz: 5000, alpha_milli: 289, l_u_milli: -2300i32, tf_deci_db: -15i32 },
        Iso226ShapeRow { freq_hz: 6300, alpha_milli: 293, l_u_milli: -7200i32, tf_deci_db: 60i32 },
        Iso226ShapeRow { freq_hz: 8000, alpha_milli: 303, l_u_milli: -11200i32, tf_deci_db: 126i32 },
        Iso226ShapeRow { freq_hz: 10000, alpha_milli: 323, l_u_milli: -10900i32, tf_deci_db: 139i32 },
        Iso226ShapeRow { freq_hz: 12500, alpha_milli: 354, l_u_milli: -3500i32, tf_deci_db: 123i32 },
    ]
}

/// Shape contract for the ISO 226 table, quantified over every row index:
/// 29 rows, endpoints 20 Hz / 12500 Hz, a frozen 1 kHz reference row, every
/// frequency inside `[20, 12500]`, and strictly increasing frequencies.
pub open spec fn iso226_shape_ok(rows: Seq<Iso226ShapeRow>) -> bool {
    &&& rows.len() == 29
    &&& rows[0].freq_hz == 20
    &&& rows[28].freq_hz == 12500
    &&& rows[17].freq_hz == 1000
    &&& rows[17].alpha_milli == 300
    &&& rows[17].l_u_milli == 0
    &&& rows[17].tf_deci_db == 24
    &&& (forall|i: int| 0 <= i < 29 ==> #[trigger] rows[i].freq_hz >= 20 && rows[i].freq_hz <= 12500)
    &&& (forall|i: int| 0 <= i < 28 ==> #[trigger] rows[i].freq_hz < #[trigger] rows[i + 1].freq_hz)
}

/// Executable contract every verified DSP-bounds implementation must satisfy.
pub trait DspBoundsSpec {
    /// Clamp one gain in deci-dB.
    ///
    /// The result is exactly [`clamp_gain_deci_db`], always inside
    /// `[-120, 120]`, and the clamp is idempotent.
    fn clamp_gain_deci_db(g: i32) -> (result: i32)
        ensures
            result as int == clamp_gain_deci_db(g as int),
            -120 <= result <= 120,
            clamp_gain_deci_db(result as int) == result as int;

    /// Number of hardware bands to emit for a request.
    ///
    /// The result never exceeds the request or the 16-band cap, and equals
    /// `min(requested, 16)` for every legal `u8` request.
    fn fitted_band_count(requested: u8) -> (result: usize)
        ensures
            result as int == fitted_band_count(requested as int),
            result as int <= requested as int,
            result as int <= 16;

    /// Undo-stack depth after one push.
    ///
    /// The result is exactly `min(depth + 1, 32)`, never exceeds 32, is at
    /// least one from any non-zero depth, and is monotone non-decreasing in
    /// `depth`.
    fn next_undo_depth(depth: u32) -> (result: u32)
        ensures
            result as int == next_undo_depth(depth as int),
            result <= 32,
            depth >= 1 ==> result >= 1,
            depth > 0 ==> next_undo_depth(depth as int - 1) <= result as int;

    /// The frozen ISO 226 shape table.
    ///
    /// The returned array is exactly [`iso226_shape_rows`] and satisfies the
    /// quantified [`iso226_shape_ok`] predicate.
    fn iso226_shape() -> (result: [Iso226ShapeRow; 29])
        ensures
            result@.len() == 29,
            result@ =~= iso226_shape_rows(),
            iso226_shape_ok(result@);

    /// Enforce hardware PEQ band-count and per-band gain bounds over a full
    /// fitted band list (`AGENTS.md` §3.2).
    ///
    /// * When `profile_band_cap` is `None` (unverified hardware band count),
    ///   returns an empty vector (fail-closed).
    /// * When `profile_band_cap` is `Some(cap)`, the output length never
    ///   exceeds `cap`, never exceeds `16`, and never exceeds the input length;
    ///   every emitted band gain is clamped via `clamp_gain_deci_db` into
    ///   `[-120, 120]` deci-dB (`[-12.0, +12.0] dB`).
    fn sanitize_hardware_bands(
        gains_deci_db: &Vec<i32>,
        profile_band_cap: Option<u8>,
    ) -> (result: Vec<i32>)
        ensures
            match profile_band_cap {
                None => result@.len() == 0,
                Some(cap) => {
                    let max_len = fitted_band_count(cap as int);
                    let expected_len = if gains_deci_db@.len() < max_len {
                        gains_deci_db@.len() as int
                    } else {
                        max_len
                    };
                    result@.len() == expected_len
                    && result@.len() <= cap as int
                    && result@.len() <= 16
                    && result@.len() <= gains_deci_db@.len()
                    && (forall|i: int| 0 <= i < result@.len() ==>
                        -120 <= #[trigger] result@[i] <= 120
                        && result@[i] as int == clamp_gain_deci_db(gains_deci_db@[i] as int)
                    )
                }
            };
}

}
