//! AutoEq / Squiglink `ParametricEQ.txt` import and export.
//!
//! The accepted grammar is the one emitted by AutoEq and Squiglink:
//!
//! ```text
//! Preamp: -5.9 dB
//! Filter 1: ON PK Fc 105 Hz Gain -2.3 dB Q 1.41
//! Filter 2: ON LS Fc 80 Hz Gain 3.0 dB Q 0.70
//! ```
//!
//! * Blank lines and `#` comments are ignored.
//! * CRLF and LF line endings and a leading UTF-8 BOM are accepted.
//! * `ON` filters only. An `OFF` filter is rejected rather than silently
//!   dropped, so the caller can see that the file is not what the hardware
//!   profile expects.
//! * The documented ranges are enforced: frequency `20..=20_000 Hz`, gain
//!   `-12.0..=12.0 dB`, Q `0.1..=10.0`. Non-finite values are rejected.
//! * Fractional frequencies are rounded to the nearest integer because
//!   [`PeqBand::freq_hz`] is a `u16`.
//!
//! Parsing is total over arbitrary input: every failure is a typed
//! [`PeqParseError`], never a panic or an out-of-bounds access.

use thiserror::Error;

use crate::peq::{FilterType, PeqBand, PeqProfile};

/// Lowest accepted frequency in Hz.
pub const MIN_FREQ_HZ: f64 = 20.0;

/// Highest accepted frequency in Hz.
pub const MAX_FREQ_HZ: f64 = 20_000.0;

/// Lowest accepted band gain in dB.
pub const MIN_GAIN_DB: f64 = -12.0;

/// Highest accepted band gain in dB.
pub const MAX_GAIN_DB: f64 = 12.0;

/// Lowest accepted quality factor.
pub const MIN_Q: f64 = 0.1;

/// Highest accepted quality factor.
pub const MAX_Q: f64 = 10.0;

/// Every way an AutoEq document can be rejected.
#[derive(Debug, Clone, PartialEq, Error)]
pub enum PeqParseError {
    /// A non-blank line is neither a `Preamp` nor a `Filter` declaration.
    #[error("line {line}: unexpected content `{content}`")]
    UnexpectedLine {
        /// 1-based source line.
        line: usize,
        /// Trimmed line content, with comments removed.
        content: String,
    },

    /// The `Preamp:` value was not a number (optionally suffixed by dB).
    #[error("line {line}: invalid preamp value `{value}`")]
    InvalidPreamp {
        /// 1-based source line.
        line: usize,
        /// The offending value token.
        value: String,
    },

    /// More than one `Preamp:` line was present.
    #[error("line {line}: duplicate preamp declaration")]
    DuplicatePreamp {
        /// 1-based source line.
        line: usize,
    },

    /// A `Filter` line did not match the accepted grammar.
    #[error("line {line}: invalid filter declaration `{content}`")]
    InvalidFilter {
        /// 1-based source line.
        line: usize,
        /// Trimmed line content, with comments removed.
        content: String,
    },

    /// A numeric field was not a number.
    #[error("line {line}: `{field}` value `{value}` is not a number")]
    MalformedNumber {
        /// 1-based source line.
        line: usize,
        /// Which field failed to parse.
        field: &'static str,
        /// The offending value token.
        value: String,
    },

    /// A numeric field was `NaN` or infinite.
    #[error("line {line}: non-finite {field} value `{value}`")]
    NonFiniteValue {
        /// 1-based source line.
        line: usize,
        /// Which field was non-finite.
        field: &'static str,
        /// The offending value token.
        value: String,
    },

    /// The filter index was not a positive integer.
    #[error("line {line}: filter index `{value}` is not a positive integer")]
    InvalidFilterIndex {
        /// 1-based source line.
        line: usize,
        /// The offending index token.
        value: String,
    },

    /// The frequency was outside `20..=20_000 Hz`.
    #[error("line {line}: frequency {value} Hz outside 20..=20000 Hz")]
    FrequencyOutOfRange {
        /// 1-based source line.
        line: usize,
        /// The parsed value.
        value: f64,
    },

    /// The gain was outside `-12..=12 dB`.
    #[error("line {line}: gain {value} dB outside -12..=12 dB")]
    GainOutOfRange {
        /// 1-based source line.
        line: usize,
        /// The parsed value.
        value: f64,
    },

    /// The quality factor was outside `0.1..=10.0`.
    #[error("line {line}: Q {value} outside 0.1..=10.0")]
    QualityOutOfRange {
        /// 1-based source line.
        line: usize,
        /// The parsed value.
        value: f64,
    },
}

/// Remove an inline `#` comment.
fn strip_comment(line: &str) -> &str {
    line.split_once('#').map_or(line, |(before, _)| before)
}

/// Trim a trailing `dB`/`db`/`DB`/`Db` suffix and surrounding whitespace.
fn strip_db_suffix(value: &str) -> &str {
    let trimmed = value.trim();
    let lowered = trimmed.to_ascii_lowercase();
    if lowered.ends_with("db") {
        trimmed
            .get(..trimmed.len().saturating_sub(2))
            .map_or(trimmed, str::trim)
    } else {
        trimmed
    }
}

/// Parse an AutoEq / Squiglink parametric-EQ text document.
///
/// # Errors
///
/// Returns a [`PeqParseError`] with the 1-based line number for any malformed,
/// non-finite, or out-of-range declaration. Empty input (or input containing
/// only comments and blank lines) is a valid, empty profile; this keeps
/// `parse(serialize(profile)) == profile` true for zero-band profiles.
pub fn parse_autoeq_txt(raw_text: &str) -> Result<PeqProfile, PeqParseError> {
    let mut preamp_db: f32 = 0.0;
    let mut seen_preamp = false;
    let mut bands: Vec<PeqBand> = Vec::new();

    for (index, raw_line) in raw_text.lines().enumerate() {
        let line_number = index + 1;
        let line = strip_comment(raw_line)
            .trim()
            .trim_start_matches('\u{feff}');
        if line.is_empty() {
            continue;
        }

        let Some((key, rest)) = line.split_once(':') else {
            return Err(PeqParseError::UnexpectedLine {
                line: line_number,
                content: line.to_string(),
            });
        };
        let key = key.trim();

        if key.eq_ignore_ascii_case("preamp") {
            if seen_preamp {
                return Err(PeqParseError::DuplicatePreamp { line: line_number });
            }
            let value_text = strip_db_suffix(rest);
            let parsed: f64 = value_text
                .parse()
                .map_err(|_| PeqParseError::InvalidPreamp {
                    line: line_number,
                    value: value_text.to_string(),
                })?;
            if !parsed.is_finite() {
                return Err(PeqParseError::NonFiniteValue {
                    line: line_number,
                    field: "preamp",
                    value: value_text.to_string(),
                });
            }
            let value32 = parsed as f32;
            if !value32.is_finite() {
                return Err(PeqParseError::NonFiniteValue {
                    line: line_number,
                    field: "preamp",
                    value: value_text.to_string(),
                });
            }
            preamp_db = value32;
            seen_preamp = true;
            continue;
        }

        let mut key_tokens = key.split_whitespace();
        let head = key_tokens.next();
        let index_token = key_tokens.next();
        let trailing_key = key_tokens.next();
        let is_filter = head.is_some_and(|token| token.eq_ignore_ascii_case("filter"));
        if !is_filter || index_token.is_none() || trailing_key.is_some() {
            return Err(PeqParseError::UnexpectedLine {
                line: line_number,
                content: line.to_string(),
            });
        }
        let Some(index_token) = index_token else {
            return Err(PeqParseError::UnexpectedLine {
                line: line_number,
                content: line.to_string(),
            });
        };
        let index_value: u32 =
            index_token
                .parse()
                .map_err(|_| PeqParseError::InvalidFilterIndex {
                    line: line_number,
                    value: index_token.to_string(),
                })?;
        if index_value == 0 {
            return Err(PeqParseError::InvalidFilterIndex {
                line: line_number,
                value: index_token.to_string(),
            });
        }

        let mut tokens = rest.split_whitespace();
        let on = tokens.next();
        let filter_code = tokens.next();
        let fc_keyword = tokens.next();
        let freq_token = tokens.next();
        let hz_keyword = tokens.next();
        let gain_keyword = tokens.next();
        let gain_token = tokens.next();
        let gain_db_keyword = tokens.next();
        let q_keyword = tokens.next();
        let q_token = tokens.next();
        let trailing = tokens.next();

        let grammar_ok = on.is_some_and(|token| token.eq_ignore_ascii_case("on"))
            && fc_keyword.is_some_and(|token| token.eq_ignore_ascii_case("fc"))
            && hz_keyword.is_some_and(|token| token.eq_ignore_ascii_case("hz"))
            && gain_keyword.is_some_and(|token| token.eq_ignore_ascii_case("gain"))
            && gain_db_keyword.is_some_and(|token| token.eq_ignore_ascii_case("db"))
            && q_keyword.is_some_and(|token| token.eq_ignore_ascii_case("q"))
            && trailing.is_none();
        if !grammar_ok {
            return Err(PeqParseError::InvalidFilter {
                line: line_number,
                content: line.to_string(),
            });
        }

        let Some(filter_code) = filter_code else {
            return Err(PeqParseError::InvalidFilter {
                line: line_number,
                content: line.to_string(),
            });
        };
        let filter_type = if filter_code.eq_ignore_ascii_case("pk") {
            FilterType::Peaking
        } else if filter_code.eq_ignore_ascii_case("ls")
            || filter_code.eq_ignore_ascii_case("lsc")
            || filter_code.eq_ignore_ascii_case("lsq")
        {
            FilterType::LowShelf
        } else if filter_code.eq_ignore_ascii_case("hs")
            || filter_code.eq_ignore_ascii_case("hsc")
            || filter_code.eq_ignore_ascii_case("hsq")
        {
            FilterType::HighShelf
        } else {
            return Err(PeqParseError::InvalidFilter {
                line: line_number,
                content: line.to_string(),
            });
        };

        let (Some(freq_token), Some(gain_token), Some(q_token)) = (freq_token, gain_token, q_token)
        else {
            return Err(PeqParseError::InvalidFilter {
                line: line_number,
                content: line.to_string(),
            });
        };

        let freq_hz = parse_finite(line_number, "frequency", freq_token)?;
        if !(MIN_FREQ_HZ..=MAX_FREQ_HZ).contains(&freq_hz) {
            return Err(PeqParseError::FrequencyOutOfRange {
                line: line_number,
                value: freq_hz,
            });
        }
        let gain_db = parse_finite(line_number, "gain", gain_token)?;
        if !(MIN_GAIN_DB..=MAX_GAIN_DB).contains(&gain_db) {
            return Err(PeqParseError::GainOutOfRange {
                line: line_number,
                value: gain_db,
            });
        }
        let q = parse_finite(line_number, "Q", q_token)?;
        if !(MIN_Q..=MAX_Q).contains(&q) {
            return Err(PeqParseError::QualityOutOfRange {
                line: line_number,
                value: q,
            });
        }

        bands.push(PeqBand {
            filter_type,
            freq_hz: freq_hz.round() as u16,
            gain_db: gain_db as f32,
            q: q as f32,
        });
    }

    Ok(PeqProfile { preamp_db, bands })
}

/// Parse one finite `f64`, mapping parse failures and non-finite values onto
/// the typed error surface.
fn parse_finite(line: usize, field: &'static str, value: &str) -> Result<f64, PeqParseError> {
    let trimmed = value.trim();
    let parsed: f64 = trimmed
        .parse()
        .map_err(|_| PeqParseError::MalformedNumber {
            line,
            field,
            value: trimmed.to_string(),
        })?;
    if parsed.is_finite() {
        Ok(parsed)
    } else {
        Err(PeqParseError::NonFiniteValue {
            line,
            field,
            value: trimmed.to_string(),
        })
    }
}

/// Format a float without forcing a fixed number of decimals. The shortest
/// representation round-trips through `f32` parsing.
fn format_number(value: f32) -> String {
    let mut text = value.to_string();
    if !text.contains('.') && !text.contains('e') && !text.contains('E') {
        text.push_str(".0");
    }
    text
}

/// Serialise a profile as an AutoEq / Squiglink `ParametricEQ.txt` document.
///
/// Band indices are emitted in `1..=n` order, so
/// `parse_autoeq_txt(&serialize_autoeq_txt(&profile)) == Ok(profile)` for any
/// profile whose values are within the parser's documented ranges.
#[must_use]
pub fn serialize_autoeq_txt(profile: &PeqProfile) -> String {
    let mut output = String::new();
    output.push_str("Preamp: ");
    output.push_str(&format_number(profile.preamp_db));
    output.push_str(" dB\n");

    for (index, band) in profile.bands.iter().enumerate() {
        let code = match band.filter_type {
            FilterType::Peaking => "PK",
            FilterType::LowShelf => "LS",
            FilterType::HighShelf => "HS",
        };
        output.push_str("Filter ");
        output.push_str(&(index + 1).to_string());
        output.push_str(": ON ");
        output.push_str(code);
        output.push_str(" Fc ");
        output.push_str(&band.freq_hz.to_string());
        output.push_str(" Hz Gain ");
        output.push_str(&format_number(band.gain_db));
        output.push_str(" dB Q ");
        output.push_str(&format_number(band.q));
        output.push('\n');
    }
    output
}

#[cfg(test)]
mod tests {
    use proptest::prelude::*;

    use super::*;

    const SAMPLE: &str = "# AutoEq export\r\n\
        Preamp: -5.9 dB\r\n\
        \r\n\
        Filter 1: ON PK Fc 105 Hz Gain -2.3 dB Q 1.41\r\n\
        Filter 2: ON LS Fc 80 Hz Gain 3.0 dB Q 0.70\r\n\
        Filter 3: ON HS Fc 10000 Hz Gain 2.5 dB Q 0.70\r\n";

    #[test]
    fn parses_real_autoeq_document_with_crlf_and_comments() {
        let profile = parse_autoeq_txt(SAMPLE).expect("valid AutoEq document");
        assert!((profile.preamp_db + 5.9).abs() < 1.0e-6);
        assert_eq!(profile.bands.len(), 3);
        assert_eq!(profile.bands[0].filter_type, FilterType::Peaking);
        assert_eq!(profile.bands[0].freq_hz, 105);
        assert!((profile.bands[0].gain_db + 2.3).abs() < 1.0e-6);
        assert!((profile.bands[0].q - 1.41).abs() < 1.0e-6);
        assert_eq!(profile.bands[1].filter_type, FilterType::LowShelf);
        assert_eq!(profile.bands[2].filter_type, FilterType::HighShelf);
    }

    #[test]
    fn accepts_utf8_bom() {
        let text = format!("\u{feff}{SAMPLE}");
        let profile = parse_autoeq_txt(&text).expect("BOM-prefixed document");
        assert_eq!(profile.bands.len(), 3);
    }

    #[test]
    fn empty_and_comment_only_documents_are_empty_profiles() {
        for text in ["", "\n\n", "# only a comment\n", "\r\n# c\r\n"] {
            let profile = parse_autoeq_txt(text).expect("empty document");
            assert_eq!(
                profile,
                PeqProfile {
                    preamp_db: 0.0,
                    bands: Vec::new()
                }
            );
        }
    }

    #[test]
    fn serialization_round_trips_empty_profile() {
        let profile = PeqProfile {
            preamp_db: -1.25,
            bands: Vec::new(),
        };
        let text = serialize_autoeq_txt(&profile);
        assert_eq!(parse_autoeq_txt(&text), Ok(profile));
    }

    #[test]
    fn rejects_non_finite_and_out_of_range_values() {
        let cases = [
            ("Preamp: NaN dB\n", "non-finite"),
            ("Preamp: inf dB\n", "non-finite"),
            ("Filter 1: ON PK Fc 19 Hz Gain 0 dB Q 1\n", "range"),
            ("Filter 1: ON PK Fc 20001 Hz Gain 0 dB Q 1\n", "range"),
            ("Filter 1: ON PK Fc 100 Hz Gain 12.1 dB Q 1\n", "range"),
            ("Filter 1: ON PK Fc 100 Hz Gain 0 dB Q 0.09\n", "range"),
            ("Filter 1: ON PK Fc 100 Hz Gain 0 dB Q 10.1\n", "range"),
        ];
        for (text, _label) in cases {
            assert!(parse_autoeq_txt(text).is_err(), "{text:?}");
        }
    }

    #[test]
    fn parses_equalizer_apo_lsc_hsc_document() {
        let apo = "\
Preamp: -7.9 dB
Filter 1: ON LSC Fc 66 Hz Gain 1.3 dB Q 0.700
Filter 2: ON PK Fc 129 Hz Gain -1.6 dB Q 0.540
Filter 3: ON PK Fc 2130 Hz Gain 3.6 dB Q 1.240
Filter 4: ON PK Fc 4011 Hz Gain -2.5 dB Q 2.000
Filter 5: ON PK Fc 6408 Hz Gain -12.0 dB Q 2.000
Filter 6: ON PK Fc 7953 Hz Gain 12.0 dB Q 2.000
Filter 7: ON HSC Fc 9249 Hz Gain -2.0 dB Q 0.700
Filter 8: ON PK Fc 11064 Hz Gain 7.2 dB Q 2.000
";
        let profile = parse_autoeq_txt(apo).expect("valid Equalizer APO document");
        assert!((profile.preamp_db + 7.9).abs() < 1.0e-5);
        assert_eq!(profile.bands.len(), 8);
        assert_eq!(profile.bands[0].filter_type, FilterType::LowShelf);
        assert_eq!(profile.bands[0].freq_hz, 66);
        assert_eq!(profile.bands[6].filter_type, FilterType::HighShelf);
        assert_eq!(profile.bands[6].freq_hz, 9249);
        assert_eq!(profile.bands[7].filter_type, FilterType::Peaking);
        assert_eq!(profile.bands[7].freq_hz, 11064);

        // LSQ / HSQ aliases also map to LowShelf / HighShelf.
        let q_shelves = "Filter 1: ON LSQ Fc 80 Hz Gain 2.0 dB Q 0.71\n\
                         Filter 2: ON HSQ Fc 8000 Hz Gain -1.5 dB Q 0.71\n";
        let parsed = parse_autoeq_txt(q_shelves).expect("LSQ/HSQ shelves");
        assert_eq!(parsed.bands[0].filter_type, FilterType::LowShelf);
        assert_eq!(parsed.bands[1].filter_type, FilterType::HighShelf);
    }

    #[test]
    fn rejects_off_and_unknown_filter_types() {
        assert!(parse_autoeq_txt("Filter 1: OFF PK Fc 100 Hz Gain 0 dB Q 1\n").is_err());
        assert!(parse_autoeq_txt("Filter 1: ON LPQ Fc 100 Hz Gain 0 dB Q 1\n").is_err());
        assert!(parse_autoeq_txt("Filter 0: ON PK Fc 100 Hz Gain 0 dB Q 1\n").is_err());
        assert!(parse_autoeq_txt("Filter one: ON PK Fc 100 Hz Gain 0 dB Q 1\n").is_err());
    }

    #[test]
    fn rejects_duplicate_preamp() {
        assert!(matches!(
            parse_autoeq_txt("Preamp: -2 dB\nPreamp: -3 dB\n"),
            Err(PeqParseError::DuplicatePreamp { .. })
        ));
    }

    #[test]
    fn rejects_unknown_lines_with_typed_error() {
        assert!(matches!(
            parse_autoeq_txt("Nonsense: 1\n"),
            Err(PeqParseError::UnexpectedLine { .. })
        ));
    }

    proptest! {
        #[test]
        fn arbitrary_text_never_panics(text in any::<String>()) {
            let _ = parse_autoeq_txt(&text);
        }

        #[test]
        fn parse_serialize_round_trips_valid_profiles(
            preamp_db in -60.0f32..60.0,
            bands in prop::collection::vec(
                (
                    prop_oneof![
                        Just(FilterType::Peaking),
                        Just(FilterType::LowShelf),
                        Just(FilterType::HighShelf),
                    ],
                    20u16..=20_000,
                    -12.0f32..=12.0,
                    0.1f32..=10.0,
                ),
                0..12,
            ),
        ) {
            let profile = PeqProfile {
                preamp_db,
                bands: bands
                    .into_iter()
                    .map(|(filter_type, freq_hz, gain_db, q)| PeqBand {
                        filter_type,
                        freq_hz,
                        gain_db,
                        q,
                    })
                    .collect(),
            };
            let text = serialize_autoeq_txt(&profile);
            prop_assert!(!text.is_empty());
            prop_assert_eq!(parse_autoeq_txt(&text), Ok(profile));
        }
    }
}
