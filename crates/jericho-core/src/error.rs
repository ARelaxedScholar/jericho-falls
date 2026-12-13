//! Protocol errors.
//!
//! The central rule of Milestone 0 lives in
//! [`ProtocolError::UnverifiedProtocolField`]: a codec that depends on a cell
//! marked `[VERIFY]` in `PROTOCOL_VECTORS.md` must refuse to run rather than
//! emit a guessed byte.

use thiserror::Error;

/// Every way a protocol codec can refuse or fail.
#[derive(Debug, Clone, PartialEq, Eq, Error)]
pub enum ProtocolError {
    /// The named field is still marked `[VERIFY]` in `PROTOCOL_VECTORS.md`.
    ///
    /// The payload is the exact field name from the source table so tests,
    /// logs, and the CLI can point at the missing hardware capture.
    #[error(
        "unverified protocol field `{0}`: capture hardware evidence before encoding or decoding"
    )]
    UnverifiedProtocolField(&'static str),

    /// A frame is shorter than the fixed header required to parse it.
    #[error("frame too short: expected at least {expected} bytes, found {actual}")]
    FrameTooShort { expected: usize, actual: usize },

    /// The declared payload length does not match the number of bytes present.
    #[error("payload length mismatch: header declares {declared} bytes, {actual} available")]
    PayloadLengthMismatch { declared: usize, actual: usize },

    /// A wire value has no mapping in the verified table.
    #[error("unknown wire value {value:#04x} for {field}")]
    UnknownWireValue { field: &'static str, value: u8 },

    /// The frame checksum did not match (formula is unverified until captured).
    #[error("checksum mismatch")]
    ChecksumMismatch,

    /// A structurally valid frame carries a feature/command pair that this
    /// codec has no verified decoder for.
    #[error("unknown command feature {feature:#04x} command {command:#04x}")]
    UnknownCommand { feature: u8, command: u8 },

    /// A recognized command carried a payload length that is not the verified
    /// length for that command.
    #[error(
        "invalid payload length for feature {feature:#04x} command {command:#04x}: expected {expected} bytes, found {actual}"
    )]
    InvalidPayloadLength {
        feature: u8,
        command: u8,
        expected: usize,
        actual: usize,
    },
}

impl ProtocolError {
    /// Shorthand for the fail-closed `[VERIFY]` refusal.
    #[must_use]
    pub const fn unverified(field: &'static str) -> Self {
        Self::UnverifiedProtocolField(field)
    }
}
