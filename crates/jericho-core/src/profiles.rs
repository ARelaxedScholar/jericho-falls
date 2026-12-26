//! Device profiles and transport routing.
//!
//! `DeviceSession::new_from_fingerprint` (Milestone 1) routes strictly by
//! discovered service UUIDs and Classic SDP records — never by advertised
//! device name alone. This module holds the Milestone 0 fingerprint data that
//! routing will consume.
//!
//! The Space Travel 2 Classic SPP/RFCOMM profile is the exception: it is only
//! selected explicitly, because the generic SPP UUID is shared by many devices.

use serde::{Deserialize, Serialize};

use crate::codec::{GaiaV3BleCodec, GaiaV4RfcommCodec, Moondrop9EcaCodec, SpaceTravel2RfcommCodec};
use crate::constants;

/// Primary control transport.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
pub enum Transport {
    /// Classic Bluetooth RFCOMM / SPP.
    ClassicRfcomm,
    /// BLE GATT.
    BleGatt,
}

/// Supported device profile.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
pub enum DeviceProfile {
    /// Space Travel (Gen 1) — Classic RFCOMM, GAIA V4.
    SpaceTravel1,
    /// Space Travel 2 — BLE GATT, Bluetrum `9ECA0000`.
    SpaceTravel2,
    /// Space Travel 2 — Classic SPP/RFCOMM, explicitly selected only.
    ///
    /// This is the same BT8932F hardware as [`Self::SpaceTravel2`], but it uses
    /// the distinct 8-byte `0x1D` vendor envelope in `PROTOCOL_VECTORS.md` §2A.
    /// It must only be chosen by an explicit user/platform selection; a generic
    /// SPP UUID or an advertised name is not sufficient to identify the model.
    SpaceTravel2Rfcomm,
    /// Golden Ages 2 (`fw 1.2.0`) — BLE GATT, Qualcomm GAIA V3 (`00001100-...`), 5-band PEQ.
    GoldenAges2,
    /// Moondrop Pudding (`MD-TWS-056`) — Classic SPP/RFCOMM, GAIA V4 ANC V2.
    Pudding,
    /// Moondrop Edge (over-ear ANC headphones, `fw 1.4.0`) — Classic SPP/RFCOMM,
    /// 5-band 39-byte PEQ, single-channel battery (`1B 01 00 <pct>`).
    Edge,
    /// Moondrop EVO 2 (wireless IEM earhook adapter, `fw 1.2.0`) — Classic SPP/RFCOMM,
    /// 10-band 74-byte PEQ (`00..09`), L/R battery, Gain, Multipoint, no ANC hardware.
    Evo2,
}

impl DeviceProfile {
    /// Every profile locked in `PROTOCOL_VECTORS.md` §1.
    pub const ALL: [Self; 7] = [
        Self::SpaceTravel1,
        Self::SpaceTravel2,
        Self::SpaceTravel2Rfcomm,
        Self::GoldenAges2,
        Self::Pudding,
        Self::Edge,
        Self::Evo2,
    ];

    /// Model id — §1.1 / §1.2 / §1.4 / §1.5 / §1.6 / §1.7 `[VERIFIED]`.
    #[must_use]
    pub const fn model_id(self) -> &'static str {
        match self {
            Self::SpaceTravel1 => constants::MODEL_ID_SPACE_TRAVEL_1,
            Self::SpaceTravel2 => constants::MODEL_ID_SPACE_TRAVEL_2,
            Self::SpaceTravel2Rfcomm => constants::MODEL_ID_SPACE_TRAVEL_2_RFCOMM,
            Self::GoldenAges2 => constants::MODEL_ID_GOLDEN_AGES_2,
            Self::Pudding => constants::MODEL_ID_PUDDING,
            Self::Edge => constants::MODEL_ID_EDGE,
            Self::Evo2 => constants::MODEL_ID_EVO_2,
        }
    }

    /// Primary transport — §1.1 / §1.2 / §1.4 / §1.5 / §1.6 / §1.7 `[VERIFIED]`.
    #[must_use]
    pub const fn transport(self) -> Transport {
        match self {
            Self::SpaceTravel1
            | Self::SpaceTravel2Rfcomm
            | Self::Pudding
            | Self::Edge
            | Self::Evo2 => Transport::ClassicRfcomm,
            Self::SpaceTravel2 | Self::GoldenAges2 => Transport::BleGatt,
        }
    }

    /// Codec protocol id — §1.1 / §1.2 / §1.4 / §1.5 / §1.6 / §1.7 `[VERIFIED]` codec targets.
    #[must_use]
    pub const fn protocol_id(self) -> &'static str {
        match self {
            Self::SpaceTravel1 => GaiaV4RfcommCodec::PROTOCOL_ID,
            Self::SpaceTravel2Rfcomm | Self::Pudding | Self::Edge | Self::Evo2 => {
                SpaceTravel2RfcommCodec::PROTOCOL_ID
            }
            Self::SpaceTravel2 => Moondrop9EcaCodec::PROTOCOL_ID,
            Self::GoldenAges2 => GaiaV3BleCodec::PROTOCOL_ID,
        }
    }

    /// Hardware PEQ band cap.
    ///
    /// - Space Travel Gen 1, Space Travel 2 Classic SPP/RFCOMM (`fw 1.6.0`),
    ///   Golden Ages 2 BLE GATT (`fw 1.2.0`), and Moondrop Edge (`fw 1.4.0`):
    ///   5 bands (39-byte block, header `00 04`).
    /// - Moondrop Pudding (`fw 3.5.6`) and Moondrop EVO 2 (`fw 1.2.0`): 10 bands
    ///   (74-byte block, header `00 09`), hardware-verified via Lightspeed
    ///   Auto-Mapper `PEQ_0_9` (`0A 05 00 09` -> 74-byte `0B 05 00 09` reply).
    /// - BLE GATT packing on `9ECA0000` (`SpaceTravel2`) remains `[VERIFY]`, hence `None`.
    #[must_use]
    pub const fn peq_band_count(self) -> Option<u8> {
        match self {
            Self::SpaceTravel1
            | Self::SpaceTravel2Rfcomm
            | Self::GoldenAges2
            | Self::Edge => Some(constants::PEQ_BAND_COUNT),
            Self::Pudding | Self::Evo2 => Some(constants::PEQ_10_BAND_COUNT),
            Self::SpaceTravel2 => None,
        }
    }

    /// Whether this hardware model exposes active noise cancellation controls.
    #[must_use]
    pub const fn supports_anc(self) -> bool {
        !matches!(self, Self::Evo2)
    }

    /// Whether the profile needs Classic RFCOMM.
    #[must_use]
    pub const fn requires_classic_rfcomm(self) -> bool {
        matches!(self.transport(), Transport::ClassicRfcomm)
    }

    /// Serializable fingerprint summary for shells, logs, and diagnostics.
    #[must_use]
    pub fn fingerprint_json(self) -> serde_json::Value {
        serde_json::json!({
            "model_id": self.model_id(),
            "transport": self.transport(),
            "protocol_id": self.protocol_id(),
            "peq_band_count": self.peq_band_count(),
        })
    }
}
