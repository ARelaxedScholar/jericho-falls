//! Sans-I/O protocol codecs.
//!
//! Three wire families are modelled:
//!
//! * Qualcomm GAIA V4 over RFCOMM (`GaiaV4RfcommCodec`, Space Travel Gen 1) and
//!   GAIA V3 over BLE (`GaiaV3BleCodec`, other Qualcomm Moondrop models).
//! * Bluetrum `9ECA0000` GATT (`Moondrop9EcaCodec`, Space Travel 2 / Golden Ages 2).
//! * The Space Travel 2 Classic SPP/RFCOMM `0x1D` vendor envelope
//!   (`SpaceTravel2RfcommCodec`), documented in `PROTOCOL_VECTORS.md` §2A and
//!   selected explicitly rather than by a generic SPP fingerprint.
//!
//! Every method that depends on a `[VERIFY]` cell returns
//! [`ProtocolError::UnverifiedProtocolField`] naming the exact field. Methods
//! backed by `[VERIFIED]` cells expose real constants (ANC bytes, gain bytes,
//! PEQ opcodes, transport fingerprints) and are exercised by
//! `tests/protocol_vectors.rs`.

use serde::{Deserialize, Serialize};

use crate::constants::{self, field};
use crate::error::ProtocolError;
use crate::gain_readback::GainReadbackClass;
use crate::peq::{PeqProfile, pack_peq_39_bytes};

/// ANC mode exposed to shells.
///
/// The Space Travel 2 / Golden Ages 2 wire bytes are hardware-verified in
/// `PROTOCOL_VECTORS.md` §3.2. Note the firmware quirk: `WindReduction` and
/// `Transparency` are inverted relative to the nominal `1=Off, 2=ANC,
/// 3=Transparency, 4=Wind` default, so callers must always write the full
/// state vector.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
pub enum AncMode {
    /// ANC disabled / normal.
    Off,
    /// Active noise cancellation.
    AncOn,
    /// Wind-noise suppression.
    WindReduction,
    /// Ambient pass-through.
    Transparency,
}

impl AncMode {
    /// Every verified mode, in wire-byte order.
    pub const ALL: [Self; 4] = [
        Self::Off,
        Self::AncOn,
        Self::WindReduction,
        Self::Transparency,
    ];

    /// Space Travel 2 / Golden Ages 2 wire byte — §3.2 `[VERIFIED]`.
    #[must_use]
    pub const fn st2_wire_byte(self) -> u8 {
        match self {
            Self::Off => constants::ST2_ANC_OFF,
            Self::AncOn => constants::ST2_ANC_ON,
            Self::WindReduction => constants::ST2_ANC_WIND_REDUCTION,
            Self::Transparency => constants::ST2_ANC_TRANSPARENCY,
        }
    }

    /// Inverse of [`Self::st2_wire_byte`].
    ///
    /// # Errors
    ///
    /// Returns [`ProtocolError::UnknownWireValue`] for bytes outside the
    /// verified §3.2 map.
    pub fn from_st2_wire_byte(byte: u8) -> Result<Self, ProtocolError> {
        match byte {
            constants::ST2_ANC_OFF => Ok(Self::Off),
            constants::ST2_ANC_ON => Ok(Self::AncOn),
            constants::ST2_ANC_WIND_REDUCTION => Ok(Self::WindReduction),
            constants::ST2_ANC_TRANSPARENCY => Ok(Self::Transparency),
            other => Err(ProtocolError::UnknownWireValue {
                field: "AncMode",
                value: other,
            }),
        }
    }
}

/// Software gain level (independent of the hardware PEQ).
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
pub enum GainLevel {
    /// Low gain.
    Low,
    /// Medium gain.
    Medium,
    /// High gain.
    High,
}

impl GainLevel {
    /// Every level, in wire-byte order.
    pub const ALL: [Self; 3] = [Self::High, Self::Medium, Self::Low];

    /// Space Travel 2 / Golden Ages 2 wire byte (`0x00 = High`, `0x01 = Medium`,
    /// `0x02 = Low`).
    #[must_use]
    pub const fn st2_wire_byte(self) -> u8 {
        match self {
            Self::High => constants::ST2_GAIN_HIGH,
            Self::Medium => constants::ST2_GAIN_MEDIUM,
            Self::Low => constants::ST2_GAIN_LOW,
        }
    }

    /// Inverse of [`Self::st2_wire_byte`].
    ///
    /// This is the **write** mapping verified through the `1E 02` gain writes.
    /// On the Space Travel 2 Classic SPP/RFCOMM path the `1F 01` read-back was
    /// only observed carrying `0x01` (`Medium`), so the codec gates the other
    /// read-back bytes separately (`PROTOCOL_VECTORS.md` §2A.3).
    ///
    /// # Errors
    ///
    /// Returns [`ProtocolError::UnknownWireValue`] for unmapped bytes.
    pub fn from_st2_wire_byte(byte: u8) -> Result<Self, ProtocolError> {
        match byte {
            constants::ST2_GAIN_HIGH => Ok(Self::High),
            constants::ST2_GAIN_MEDIUM => Ok(Self::Medium),
            constants::ST2_GAIN_LOW => Ok(Self::Low),
            other => Err(ProtocolError::UnknownWireValue {
                field: "GainLevel",
                value: other,
            }),
        }
    }
}

/// Battery state of one bud or the charging case.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
pub enum BudBattery {
    /// Remaining charge, percent.
    Percentage(u8),
    /// Bud is docked; firmware reports the sentinel byte instead of a percent.
    InCase,
    /// The bud is unavailable and the firmware reports no usable reading.
    ///
    /// On the Space Travel 2 Classic SPP/RFCOMM path this is the `0x00` byte
    /// observed while the right bud was docked; the official app rendered it
    /// as "Offline" rather than `0%`.
    Unknown,
}

/// Snapshot returned by a battery query.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct BatterySnapshot {
    /// Left bud.
    pub left: BudBattery,
    /// Right bud.
    pub right: BudBattery,
    /// Case, when reported.
    pub case: Option<BudBattery>,
}

/// A decoded protocol event.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum ProtocolEvent {
    /// Battery / "In Case" telemetry.
    Battery(BatterySnapshot),
    /// ANC state notification.
    AncMode(AncMode),
    /// Gain level read back from the device.
    GainLevel(GainLevel),
    /// Firmware version bytes read from the device.
    FirmwareVersion(Vec<u8>),
    /// Verified 39-byte hardware PEQ read-back payload (`0B 05`).
    PeqReadBack(Vec<u8>),
    /// Multipoint (dual-device) enabled state read back from the device (`29 01`).
    Multipoint(bool),
    /// Generic acknowledgement.
    Acknowledged,
    /// Payload that is structurally parseable but has no verified decoder yet.
    Notification(Vec<u8>),
}

/// Operations in the §2.2 GAIA feature / command table (Space Travel Gen 1,
/// Pudding). The opcode cells themselves are `[VERIFY]`.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
pub enum GaiaOperation {
    /// Query battery (L / R / case).
    QueryBattery,
    /// Get current ANC state.
    GetAncState,
    /// Set ANC mode.
    SetAncMode,
    /// Set gain level.
    SetGainLevel,
    /// Set 55 ms game mode.
    SetGameMode,
    /// Set touch binding (L/R).
    SetTouchBinding,
    /// Mute stock voice prompts.
    MuteStockVoicePrompts,
}

impl GaiaOperation {
    /// Every §2.2 row.
    pub const ALL: [Self; 7] = [
        Self::QueryBattery,
        Self::GetAncState,
        Self::SetAncMode,
        Self::SetGainLevel,
        Self::SetGameMode,
        Self::SetTouchBinding,
        Self::MuteStockVoicePrompts,
    ];

    /// Human-readable label matching the §2.2 "Operation" column.
    #[must_use]
    pub const fn label(self) -> &'static str {
        match self {
            Self::QueryBattery => "Query Battery (L / R / Case)",
            Self::GetAncState => "Get ANC State",
            Self::SetAncMode => "Set ANC Mode",
            Self::SetGainLevel => "Set Gain Level",
            Self::SetGameMode => "Set Game Mode (55 ms)",
            Self::SetTouchBinding => "Set Touch Binding (L/R)",
            Self::MuteStockVoicePrompts => "Mute Stock Voice Prompts",
        }
    }
}

/// Operations in the §3.3 Bluetrum `9ECA0000` command / telemetry table.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
pub enum EcaOperation {
    /// Query battery and serial.
    QueryBatteryAndSerial,
    /// Set ANC mode.
    SetAncMode,
    /// Set ANC button cycle.
    SetAncButtonCycle,
    /// Set gain level.
    SetGainLevel,
    /// Set game mode.
    SetGameMode,
    /// Set touch binding.
    SetTouchBinding,
    /// Read / write PEQ.
    ReadWritePeq,
}

impl EcaOperation {
    /// Every §3.3 row.
    pub const ALL: [Self; 7] = [
        Self::QueryBatteryAndSerial,
        Self::SetAncMode,
        Self::SetAncButtonCycle,
        Self::SetGainLevel,
        Self::SetGameMode,
        Self::SetTouchBinding,
        Self::ReadWritePeq,
    ];

    /// Human-readable label matching the §3.3 "Operation" column.
    #[must_use]
    pub const fn label(self) -> &'static str {
        match self {
            Self::QueryBatteryAndSerial => "Query Battery & Serial",
            Self::SetAncMode => "Set ANC Mode",
            Self::SetAncButtonCycle => "Set ANC Button Cycle",
            Self::SetGainLevel => "Set Gain Level",
            Self::SetGameMode => "Set Game Mode",
            Self::SetTouchBinding => "Set Touch Binding",
            Self::ReadWritePeq => "Read / Write PEQ",
        }
    }
}

/// Touch-remap side (Vector 4).
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
pub enum TouchSide {
    /// Left bud.
    Left,
    /// Right bud.
    Right,
}

/// Touch gesture (Vector 4).
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
pub enum TouchGesture {
    /// Single tap.
    SingleTap,
    /// Double tap.
    DoubleTap,
    /// Long press.
    LongPress,
}

/// Touch action (Vector 4).
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
pub enum TouchAction {
    /// Play / pause.
    PlayPause,
    /// Next track.
    NextTrack,
    /// Previous track.
    PreviousTrack,
    /// Volume up.
    VolumeUp,
    /// Volume down.
    VolumeDown,
    /// Voice assistant.
    VoiceAssistant,
    /// Cycle ANC modes.
    AncCycle,
}

/// Common codec surface.
///
/// Mirrors `SPEC.md` §4. Implementations are total over arbitrary input:
/// malformed frames produce `Err`, never a panic.
pub trait ProtocolCodec {
    /// Stable identifier used by `DeviceProfile`.
    fn protocol_id(&self) -> &'static str;

    /// Whether the transport is Classic Bluetooth RFCOMM (vs BLE GATT).
    fn requires_classic_rfcomm(&self) -> bool;

    /// Encode a battery query.
    fn encode_query_battery(&self) -> Result<Vec<u8>, ProtocolError>;

    /// Encode an ANC mode change.
    fn encode_set_anc_mode(&self, mode: AncMode) -> Result<Vec<u8>, ProtocolError>;

    /// Encode a gain change.
    fn encode_set_gain(&self, level: GainLevel) -> Result<Vec<u8>, ProtocolError>;

    /// Encode a game-mode toggle.
    fn encode_set_game_mode(&self, enabled: bool) -> Result<Vec<u8>, ProtocolError>;

    /// Encode the ordered 3-step PEQ write sequence (`0A 03` → `0A 06` → `0A 05`).
    fn encode_apply_peq(&self, profile: &PeqProfile) -> Result<Vec<Vec<u8>>, ProtocolError>;

    /// Decode one frame, if a complete frame is present.
    fn decode_frame(&self, raw: &[u8]) -> Result<Option<ProtocolEvent>, ProtocolError>;
}

/// Qualcomm GAIA V4 over Classic Bluetooth RFCOMM (Space Travel Gen 1).
#[derive(Debug, Default, Clone, Copy, PartialEq, Eq)]
pub struct GaiaV4RfcommCodec;

impl GaiaV4RfcommCodec {
    /// Stable protocol id.
    pub const PROTOCOL_ID: &'static str = "gaia_v4_rfcomm";
    /// GAIA V4 protocol-version byte — §2.1 `[VERIFIED]`.
    pub const PROTOCOL_VERSION: u8 = constants::GAIA_PROTOCOL_VER_V4;
    /// GAIA vendor id — §1.1 `[VERIFIED]`.
    pub const VENDOR_ID: u8 = constants::GAIA_VENDOR_ID;
    /// SPP RFCOMM channel — §1.1 `[VERIFIED]`.
    pub const RFCOMM_CHANNEL: u8 = constants::RFCOMM_CHANNEL;
    /// SPP service UUID — §1.1 `[VERIFIED]`.
    pub const SPP_SERVICE_UUID: &'static str = constants::SPP_SERVICE_UUID;
    /// Negotiated MTU — §1.1 `[VERIFIED]`.
    pub const NEGOTIATED_MTU: u16 = constants::NEGOTIATED_MTU;

    /// Construct the codec.
    #[must_use]
    pub const fn new() -> Self {
        Self
    }

    /// §1.1 `Qualcomm GAIA RFCOMM UUID` — `[VERIFY]`.
    ///
    /// # Errors
    ///
    /// Always [`ProtocolError::UnverifiedProtocolField`] until a clean SDP dump
    /// is captured.
    pub fn gaia_rfcomm_uuid(&self) -> Result<&'static str, ProtocolError> {
        Err(ProtocolError::unverified(field::GAIA_RFCOMM_UUID))
    }

    /// §2.1 TX `FLAGS / TYPE` — `[VERIFY]`.
    ///
    /// # Errors
    ///
    /// Always [`ProtocolError::UnverifiedProtocolField`].
    pub fn tx_flags_type(&self) -> Result<u8, ProtocolError> {
        Err(ProtocolError::unverified(field::FLAGS_TYPE))
    }

    /// §2.1 TX `SEQ` — `[VERIFY]`.
    ///
    /// # Errors
    ///
    /// Always [`ProtocolError::UnverifiedProtocolField`].
    pub fn tx_sequence(&self) -> Result<u8, ProtocolError> {
        Err(ProtocolError::unverified(field::SEQ))
    }

    /// §2.1 TX `PAYLOAD_LEN` — `[VERIFY]`.
    ///
    /// # Errors
    ///
    /// Always [`ProtocolError::UnverifiedProtocolField`].
    pub fn tx_payload_len(&self, _payload: &[u8]) -> Result<u16, ProtocolError> {
        Err(ProtocolError::unverified(field::PAYLOAD_LEN))
    }

    /// §2.1 TX `PAYLOAD` — `[VERIFY]`.
    ///
    /// # Errors
    ///
    /// Always [`ProtocolError::UnverifiedProtocolField`].
    pub fn tx_payload_for(&self, _op: GaiaOperation) -> Result<Vec<u8>, ProtocolError> {
        Err(ProtocolError::unverified(field::TX_PAYLOAD))
    }

    /// §2.1 RX `PAYLOAD` — `[VERIFY]`.
    ///
    /// # Errors
    ///
    /// Always [`ProtocolError::UnverifiedProtocolField`].
    pub fn rx_payload(&self, _raw: &[u8]) -> Result<&'static [u8], ProtocolError> {
        Err(ProtocolError::unverified(field::PAYLOAD))
    }

    /// §2.2 `featureId` — `[VERIFY]`.
    ///
    /// # Errors
    ///
    /// Always [`ProtocolError::UnverifiedProtocolField`].
    pub fn feature_id(&self, _op: GaiaOperation) -> Result<u8, ProtocolError> {
        Err(ProtocolError::unverified(field::FEATURE_ID))
    }

    /// §2.2 `commandId` — `[VERIFY]`.
    ///
    /// # Errors
    ///
    /// Always [`ProtocolError::UnverifiedProtocolField`].
    pub fn command_id(&self, _op: GaiaOperation) -> Result<u8, ProtocolError> {
        Err(ProtocolError::unverified(field::COMMAND_ID))
    }

    /// §2.2 `RX Payload & Sentinel Rules` — `[VERIFY]`.
    ///
    /// # Errors
    ///
    /// Always [`ProtocolError::UnverifiedProtocolField`].
    pub fn rx_payload_rules(&self, _op: GaiaOperation) -> Result<Vec<u8>, ProtocolError> {
        Err(ProtocolError::unverified(field::RX_PAYLOAD_RULES))
    }

    /// Vector 1 — battery query / `"In Case"` sentinel — `[VERIFY]`.
    ///
    /// # Errors
    ///
    /// Always [`ProtocolError::UnverifiedProtocolField`] until a live capture
    /// fixes the sentinel byte.
    pub fn decode_battery_snapshot(&self, _raw: &[u8]) -> Result<BatterySnapshot, ProtocolError> {
        Err(ProtocolError::unverified(field::VECTOR_1_BATTERY))
    }

    /// §4.1 Step 1 — custom EQ slot index payload — `[VERIFY PAYLOAD BYTES]`.
    ///
    /// The `0A 03` opcode is verified; the bytes that select the custom slot
    /// are not.
    ///
    /// # Errors
    ///
    /// Always [`ProtocolError::UnverifiedProtocolField`].
    pub fn encode_peq_slot_activation(&self, _slot_index: u8) -> Result<Vec<u8>, ProtocolError> {
        Err(ProtocolError::unverified(field::PEQ_SLOT_PAYLOAD))
    }
}

impl ProtocolCodec for GaiaV4RfcommCodec {
    fn protocol_id(&self) -> &'static str {
        Self::PROTOCOL_ID
    }

    fn requires_classic_rfcomm(&self) -> bool {
        true
    }

    fn encode_query_battery(&self) -> Result<Vec<u8>, ProtocolError> {
        Err(ProtocolError::unverified(field::FEATURE_ID))
    }

    fn encode_set_anc_mode(&self, _mode: AncMode) -> Result<Vec<u8>, ProtocolError> {
        Err(ProtocolError::unverified(field::COMMAND_ID))
    }

    fn encode_set_gain(&self, _level: GainLevel) -> Result<Vec<u8>, ProtocolError> {
        Err(ProtocolError::unverified(field::COMMAND_ID))
    }

    fn encode_set_game_mode(&self, _enabled: bool) -> Result<Vec<u8>, ProtocolError> {
        Err(ProtocolError::unverified(field::COMMAND_ID))
    }

    fn encode_apply_peq(&self, _profile: &PeqProfile) -> Result<Vec<Vec<u8>>, ProtocolError> {
        Err(ProtocolError::unverified(field::PEQ_PACKING))
    }

    fn decode_frame(&self, raw: &[u8]) -> Result<Option<ProtocolEvent>, ProtocolError> {
        if raw.len() < constants::GAIA_RX_HEADER_LEN {
            return Err(ProtocolError::FrameTooShort {
                expected: constants::GAIA_RX_HEADER_LEN,
                actual: raw.len(),
            });
        }
        Err(ProtocolError::unverified(field::PAYLOAD))
    }
}

/// Qualcomm GAIA V3 over BLE GATT (other Qualcomm Moondrop models).
#[derive(Debug, Default, Clone, Copy, PartialEq, Eq)]
pub struct GaiaV3BleCodec;

impl GaiaV3BleCodec {
    /// Stable protocol id.
    pub const PROTOCOL_ID: &'static str = "gaia_v3_ble";
    /// GAIA V3 protocol-version byte — §2.1 `[VERIFIED]`.
    pub const PROTOCOL_VERSION: u8 = constants::GAIA_PROTOCOL_VER_V3;
    /// GAIA vendor id — §1.3 / §2.1 `[VERIFIED]`.
    pub const VENDOR_ID: u8 = constants::GAIA_VENDOR_ID;

    /// Construct the codec.
    #[must_use]
    pub const fn new() -> Self {
        Self
    }

    /// §1.3 `GAIA BLE Service UUID` — `[VERIFY]`.
    ///
    /// # Errors
    ///
    /// Always [`ProtocolError::UnverifiedProtocolField`].
    pub fn gaia_ble_service_uuid(&self) -> Result<&'static str, ProtocolError> {
        Err(ProtocolError::unverified(field::GAIA_BLE_SERVICE_UUID))
    }

    /// §1.3 `GAIA Command Characteristic (Write)` — `[VERIFY]`.
    ///
    /// # Errors
    ///
    /// Always [`ProtocolError::UnverifiedProtocolField`].
    pub fn command_characteristic_uuid(&self) -> Result<&'static str, ProtocolError> {
        Err(ProtocolError::unverified(
            field::GAIA_COMMAND_CHARACTERISTIC_UUID,
        ))
    }

    /// §1.3 `GAIA Response Characteristic (Notify)` — `[VERIFY]`.
    ///
    /// # Errors
    ///
    /// Always [`ProtocolError::UnverifiedProtocolField`].
    pub fn response_characteristic_uuid(&self) -> Result<&'static str, ProtocolError> {
        Err(ProtocolError::unverified(
            field::GAIA_RESPONSE_CHARACTERISTIC_UUID,
        ))
    }
}

impl ProtocolCodec for GaiaV3BleCodec {
    fn protocol_id(&self) -> &'static str {
        Self::PROTOCOL_ID
    }

    fn requires_classic_rfcomm(&self) -> bool {
        false
    }

    fn encode_query_battery(&self) -> Result<Vec<u8>, ProtocolError> {
        Err(ProtocolError::unverified(field::FEATURE_ID))
    }

    fn encode_set_anc_mode(&self, _mode: AncMode) -> Result<Vec<u8>, ProtocolError> {
        Err(ProtocolError::unverified(field::COMMAND_ID))
    }

    fn encode_set_gain(&self, _level: GainLevel) -> Result<Vec<u8>, ProtocolError> {
        Err(ProtocolError::unverified(field::COMMAND_ID))
    }

    fn encode_set_game_mode(&self, _enabled: bool) -> Result<Vec<u8>, ProtocolError> {
        Err(ProtocolError::unverified(field::COMMAND_ID))
    }

    fn encode_apply_peq(&self, _profile: &PeqProfile) -> Result<Vec<Vec<u8>>, ProtocolError> {
        Err(ProtocolError::unverified(field::PEQ_PACKING))
    }

    fn decode_frame(&self, raw: &[u8]) -> Result<Option<ProtocolEvent>, ProtocolError> {
        if raw.len() < constants::GAIA_RX_HEADER_LEN {
            return Err(ProtocolError::FrameTooShort {
                expected: constants::GAIA_RX_HEADER_LEN,
                actual: raw.len(),
            });
        }
        Err(ProtocolError::unverified(field::PAYLOAD))
    }
}

/// Bluetrum `9ECA0000` BLE GATT codec (Space Travel 2, Golden Ages 2).
#[derive(Debug, Default, Clone, Copy, PartialEq, Eq)]
pub struct Moondrop9EcaCodec;

impl Moondrop9EcaCodec {
    /// Stable protocol id.
    pub const PROTOCOL_ID: &'static str = "moondrop_9eca";
    /// GATT service UUID prefix — §1.2 `[VERIFIED_PREFIX]`.
    pub const SERVICE_PREFIX: &'static str = constants::MOONDROP_SERVICE_PREFIX;
    /// GATT service prefix bytes — §1.2 `[VERIFIED_PREFIX]`.
    pub const SERVICE_PREFIX_BYTES: [u8; 4] = constants::MOONDROP_SERVICE_PREFIX_BYTES;
    /// CCCD UUID — §1.2 `[VERIFIED]`.
    pub const CCCD_UUID: &'static str = constants::CCCD_UUID;
    /// PEQ block length — §4.1 `[VERIFIED]`.
    pub const PEQ_PAYLOAD_LEN: usize = constants::PEQ_PAYLOAD_LEN;

    /// Construct the codec.
    #[must_use]
    pub const fn new() -> Self {
        Self
    }

    /// §1.2 `Primary GATT Service UUID` — `[VERIFY_FULL_UUID]`.
    ///
    /// # Errors
    ///
    /// Always [`ProtocolError::UnverifiedProtocolField`].
    pub fn primary_gatt_service_uuid(&self) -> Result<&'static str, ProtocolError> {
        Err(ProtocolError::unverified(field::PRIMARY_GATT_SERVICE_UUID))
    }

    /// §1.2 `TX Characteristic UUID (Write / WriteNoResp)` — `[VERIFY]`.
    ///
    /// # Errors
    ///
    /// Always [`ProtocolError::UnverifiedProtocolField`].
    pub fn tx_characteristic_uuid(&self) -> Result<&'static str, ProtocolError> {
        Err(ProtocolError::unverified(field::TX_CHARACTERISTIC_UUID))
    }

    /// §1.2 `RX Characteristic UUID (Notify)` — `[VERIFY]`.
    ///
    /// # Errors
    ///
    /// Always [`ProtocolError::UnverifiedProtocolField`].
    pub fn rx_characteristic_uuid(&self) -> Result<&'static str, ProtocolError> {
        Err(ProtocolError::unverified(field::RX_CHARACTERISTIC_UUID))
    }

    /// §3.1 `HEADER` — `[VERIFY]`.
    ///
    /// # Errors
    ///
    /// Always [`ProtocolError::UnverifiedProtocolField`].
    pub fn frame_header(&self) -> Result<[u8; 2], ProtocolError> {
        Err(ProtocolError::unverified(field::HEADER))
    }

    /// §3.1 `CMD_ID` — `[VERIFY]`.
    ///
    /// # Errors
    ///
    /// Always [`ProtocolError::UnverifiedProtocolField`].
    pub fn frame_command_id(&self, _op: EcaOperation) -> Result<u8, ProtocolError> {
        Err(ProtocolError::unverified(field::CMD_ID))
    }

    /// §3.1 `LEN` — `[VERIFY]`.
    ///
    /// # Errors
    ///
    /// Always [`ProtocolError::UnverifiedProtocolField`].
    pub fn frame_payload_len(&self, _payload_len: usize) -> Result<u8, ProtocolError> {
        Err(ProtocolError::unverified(field::LEN))
    }

    /// §3.1 `PAYLOAD` — `[VERIFY]`.
    ///
    /// # Errors
    ///
    /// Always [`ProtocolError::UnverifiedProtocolField`].
    pub fn frame_payload<'a>(&self, _payload: &'a [u8]) -> Result<&'a [u8], ProtocolError> {
        Err(ProtocolError::unverified(field::PAYLOAD))
    }

    /// §3.1 `CHECKSUM` — `[VERIFY]`.
    ///
    /// # Errors
    ///
    /// Always [`ProtocolError::UnverifiedProtocolField`].
    pub fn frame_checksum(&self, _frame: &[u8]) -> Result<u8, ProtocolError> {
        Err(ProtocolError::unverified(field::CHECKSUM))
    }

    /// §3.3 `Command ID` — `[VERIFY]`.
    ///
    /// # Errors
    ///
    /// Always [`ProtocolError::UnverifiedProtocolField`].
    pub fn command_id(&self, _op: EcaOperation) -> Result<u8, ProtocolError> {
        Err(ProtocolError::unverified(field::ECA_COMMAND_ID))
    }

    /// §3.3 `TX Payload` — `[VERIFY]`.
    ///
    /// # Errors
    ///
    /// Always [`ProtocolError::UnverifiedProtocolField`].
    pub fn tx_payload_for(&self, _op: EcaOperation) -> Result<Vec<u8>, ProtocolError> {
        Err(ProtocolError::unverified(field::TX_PAYLOAD))
    }

    /// §3.3 `RX Payload & Sentinel Rules` — `[VERIFY]`.
    ///
    /// # Errors
    ///
    /// Always [`ProtocolError::UnverifiedProtocolField`].
    pub fn rx_payload_rules(&self, _op: EcaOperation) -> Result<Vec<u8>, ProtocolError> {
        Err(ProtocolError::unverified(field::RX_PAYLOAD_RULES))
    }

    /// §4.2 `HEADER / BAND_COUNT / PREAMP` — `[VERIFY]`.
    ///
    /// # Errors
    ///
    /// Always [`ProtocolError::UnverifiedProtocolField`].
    pub fn peq_block_header(&self) -> Result<[u8; constants::PEQ_BLOCK_HEADER_LEN], ProtocolError> {
        Err(ProtocolError::unverified(field::PEQ_HEADER))
    }

    /// §4.2 `BAND[i].FILTER_TYPE` — `[VERIFY]`.
    ///
    /// # Errors
    ///
    /// Always [`ProtocolError::UnverifiedProtocolField`].
    pub fn peq_band_filter_type(&self) -> Result<u8, ProtocolError> {
        Err(ProtocolError::unverified(field::PEQ_FILTER_TYPE))
    }

    /// §4.2 `BAND[i].FREQ_HZ` — `[VERIFY]`.
    ///
    /// # Errors
    ///
    /// Always [`ProtocolError::UnverifiedProtocolField`].
    pub fn peq_band_freq_hz(&self) -> Result<u16, ProtocolError> {
        Err(ProtocolError::unverified(field::PEQ_FREQ_HZ))
    }

    /// §4.2 `BAND[i].GAIN_DB` — `[VERIFY]`.
    ///
    /// # Errors
    ///
    /// Always [`ProtocolError::UnverifiedProtocolField`].
    pub fn peq_band_gain_db(&self) -> Result<i16, ProtocolError> {
        Err(ProtocolError::unverified(field::PEQ_GAIN_DB))
    }

    /// §4.2 `BAND[i].Q_FACTOR` — `[VERIFY]`.
    ///
    /// # Errors
    ///
    /// Always [`ProtocolError::UnverifiedProtocolField`].
    pub fn peq_band_q_factor(&self) -> Result<u16, ProtocolError> {
        Err(ProtocolError::unverified(field::PEQ_Q_FACTOR))
    }

    /// Vector 2 — TX envelope for an ANC switch — `[VERIFY_ENVELOPE]`.
    ///
    /// The `Transparency` opcode `0x04` itself is verified (§3.2); the frame
    /// envelope is not.
    ///
    /// # Errors
    ///
    /// Always [`ProtocolError::UnverifiedProtocolField`].
    pub fn encode_anc_transition_frame(&self, _mode: AncMode) -> Result<Vec<u8>, ProtocolError> {
        Err(ProtocolError::unverified(field::VECTOR_2_ANC_ENVELOPE))
    }

    /// Vector 2 — RX envelope for an ANC switch — `[VERIFY_ENVELOPE]`.
    ///
    /// # Errors
    ///
    /// Always [`ProtocolError::UnverifiedProtocolField`].
    pub fn decode_anc_transition_frame(&self, _raw: &[u8]) -> Result<AncMode, ProtocolError> {
        Err(ProtocolError::unverified(field::VECTOR_2_ANC_ENVELOPE))
    }

    /// Vector 4 — asymmetric touch remap — `[VERIFY]`.
    ///
    /// # Errors
    ///
    /// Always [`ProtocolError::UnverifiedProtocolField`].
    pub fn encode_touch_binding(
        &self,
        _side: TouchSide,
        _gesture: TouchGesture,
        _action: TouchAction,
    ) -> Result<Vec<u8>, ProtocolError> {
        Err(ProtocolError::unverified(field::VECTOR_4_TOUCH_REMAP))
    }
}

impl ProtocolCodec for Moondrop9EcaCodec {
    fn protocol_id(&self) -> &'static str {
        Self::PROTOCOL_ID
    }

    fn requires_classic_rfcomm(&self) -> bool {
        false
    }

    fn encode_query_battery(&self) -> Result<Vec<u8>, ProtocolError> {
        Err(ProtocolError::unverified(field::ECA_COMMAND_ID))
    }

    fn encode_set_anc_mode(&self, _mode: AncMode) -> Result<Vec<u8>, ProtocolError> {
        Err(ProtocolError::unverified(field::ECA_COMMAND_ID))
    }

    fn encode_set_gain(&self, _level: GainLevel) -> Result<Vec<u8>, ProtocolError> {
        Err(ProtocolError::unverified(field::ECA_COMMAND_ID))
    }

    fn encode_set_game_mode(&self, _enabled: bool) -> Result<Vec<u8>, ProtocolError> {
        Err(ProtocolError::unverified(field::ECA_COMMAND_ID))
    }

    fn encode_apply_peq(&self, _profile: &PeqProfile) -> Result<Vec<Vec<u8>>, ProtocolError> {
        Err(ProtocolError::unverified(field::PEQ_PACKING))
    }

    fn decode_frame(&self, raw: &[u8]) -> Result<Option<ProtocolEvent>, ProtocolError> {
        if raw.len() < constants::ECA_MIN_FRAME_LEN {
            return Err(ProtocolError::FrameTooShort {
                expected: constants::ECA_MIN_FRAME_LEN,
                actual: raw.len(),
            });
        }
        Err(ProtocolError::unverified(field::PAYLOAD))
    }
}

/// Space Travel 2 Classic SPP/RFCOMM codec (BT8932F, firmware 1.6.0 capture).
///
/// This models the **explicitly selected** Classic control path documented in
/// `PROTOCOL_VECTORS.md` §1.4 / §2A. It is neither the GAIA V4 codec used by
/// Space Travel Gen 1 nor the BLE `9ECA0000` codec used by the default Space
/// Travel 2 / Golden Ages 2 path. Discovering the generic SPP UUID or an
/// advertised device name must never select this codec.
///
/// Envelope: `FF 04 00 LEN_L LEN_H 1D FEATURE COMMAND [PAYLOAD]`, where `LEN`
/// is a little-endian `u16` and no vendor checksum is present. Every decoder
/// path is total: malformed input returns an error, never a panic.
#[derive(Debug, Default, Clone, Copy, PartialEq, Eq)]
pub struct SpaceTravel2RfcommCodec;

impl SpaceTravel2RfcommCodec {
    /// Stable protocol id.
    pub const PROTOCOL_ID: &'static str = "space_travel_2_rfcomm";
    /// Vendor-frame SOF — §2A.1 `[VERIFIED]`.
    pub const SOF: u8 = constants::ST2_RF_SOF;
    /// Vendor-frame protocol version — §2A.1 `[VERIFIED]`.
    pub const PROTOCOL_VERSION: u8 = constants::ST2_RF_PROTOCOL_VER;
    /// Vendor id — §2A.1 `[VERIFIED]`.
    pub const VENDOR_ID: u8 = constants::ST2_RF_VENDOR_ID;
    /// Fixed header length — §2A.1 `[VERIFIED]`.
    pub const HEADER_LEN: usize = constants::ST2_RF_HEADER_LEN;
    /// Largest payload accepted by the verified command decoders — §2A.2.
    ///
    /// The capture also contains frames declaring `21` and `29` payload bytes
    /// (packets `1491` and `1583`); those frames are not decoded and fail closed
    /// as unverified.
    pub const MAX_VERIFIED_PAYLOAD_LEN: usize = constants::ST2_RF_MAX_VERIFIED_PAYLOAD_LEN;

    /// Construct the codec.
    #[must_use]
    pub const fn new() -> Self {
        Self
    }

    fn build_frame(feature: u8, command: u8, payload: &[u8]) -> Result<Vec<u8>, ProtocolError> {
        let declared =
            u16::try_from(payload.len()).map_err(|_| ProtocolError::InvalidPayloadLength {
                feature,
                command,
                expected: usize::from(u16::MAX),
                actual: payload.len(),
            })?;
        let [len_lo, len_hi] = declared.to_le_bytes();
        let mut frame = Vec::with_capacity(Self::HEADER_LEN + payload.len());
        frame.push(Self::SOF);
        frame.push(Self::PROTOCOL_VERSION);
        frame.push(constants::ST2_RF_FLAGS);
        frame.push(len_lo);
        frame.push(len_hi);
        frame.push(Self::VENDOR_ID);
        frame.push(feature);
        frame.push(command);
        frame.extend_from_slice(payload);
        Ok(frame)
    }

    fn battery_value(value: u8) -> Result<BudBattery, ProtocolError> {
        match value {
            constants::ST2_RF_BATTERY_UNKNOWN => Ok(BudBattery::Unknown),
            1..=100 => Ok(BudBattery::Percentage(value)),
            other => Err(ProtocolError::UnknownWireValue {
                field: field::ST2_RF_BATTERY_PERCENT,
                value: other,
            }),
        }
    }

    /// Encode the verified gain-level read (`1E 01`).
    ///
    /// # Errors
    ///
    /// Only if the fixed frame length cannot be represented, which cannot
    /// happen for the verified empty payload.
    pub fn encode_query_gain(&self) -> Result<Vec<u8>, ProtocolError> {
        Self::build_frame(
            constants::ST2_RF_FEATURE_GAIN_REQUEST,
            constants::ST2_RF_CMD_GAIN_READ,
            &[],
        )
    }

    /// Encode the verified firmware-version read (`00 05`).
    ///
    /// # Errors
    ///
    /// Only if the fixed frame length cannot be represented, which cannot
    /// happen for the verified empty payload.
    pub fn encode_query_firmware(&self) -> Result<Vec<u8>, ProtocolError> {
        Self::build_frame(
            constants::ST2_RF_FEATURE_FIRMWARE_QUERY,
            constants::ST2_RF_CMD_FIRMWARE_QUERY,
            &[],
        )
    }

    /// Encode the verified multipoint (dual-device) state read (`28 01`).
    ///
    /// # Errors
    ///
    /// Only if the fixed frame length cannot be represented, which cannot
    /// happen for the verified empty payload.
    pub fn encode_query_multipoint(&self) -> Result<Vec<u8>, ProtocolError> {
        Self::build_frame(
            constants::ST2_RF_FEATURE_MULTIPOINT_REQUEST,
            constants::ST2_RF_CMD_MULTIPOINT_READ,
            &[],
        )
    }

    /// Encode the verified multipoint (dual-device) toggle write (`28 02 <00|01>`).
    ///
    /// # Errors
    ///
    /// Only if the fixed frame length cannot be represented, which cannot
    /// happen for the verified 1-byte payload.
    pub fn encode_set_multipoint(&self, enabled: bool) -> Result<Vec<u8>, ProtocolError> {
        let value = if enabled {
            constants::ST2_RF_MULTIPOINT_ON
        } else {
            constants::ST2_RF_MULTIPOINT_OFF
        };
        Self::build_frame(
            constants::ST2_RF_FEATURE_MULTIPOINT_REQUEST,
            constants::ST2_RF_CMD_MULTIPOINT_WRITE,
            &[value],
        )
    }
}

impl ProtocolCodec for SpaceTravel2RfcommCodec {
    fn protocol_id(&self) -> &'static str {
        Self::PROTOCOL_ID
    }

    fn requires_classic_rfcomm(&self) -> bool {
        true
    }

    fn encode_query_battery(&self) -> Result<Vec<u8>, ProtocolError> {
        Self::build_frame(
            constants::ST2_RF_FEATURE_BATTERY_QUERY,
            constants::ST2_RF_CMD_BATTERY_READ,
            &[
                constants::ST2_RF_BATTERY_CHANNEL_LEFT,
                constants::ST2_RF_BATTERY_CHANNEL_RIGHT,
            ],
        )
    }

    fn encode_set_anc_mode(&self, mode: AncMode) -> Result<Vec<u8>, ProtocolError> {
        let byte = match mode {
            AncMode::Off => constants::ST2_RF_ANC_OFF,
            AncMode::AncOn => constants::ST2_RF_ANC_ON,
            AncMode::Transparency => constants::ST2_RF_ANC_TRANSPARENCY,
            AncMode::WindReduction => {
                return Err(ProtocolError::unverified(field::ST2_RF_ANC_WIND));
            }
        };
        Self::build_frame(
            constants::ST2_RF_FEATURE_ANC,
            constants::ST2_RF_CMD_ANC_SET,
            &[byte],
        )
    }

    fn encode_set_gain(&self, level: GainLevel) -> Result<Vec<u8>, ProtocolError> {
        Self::build_frame(
            constants::ST2_RF_FEATURE_GAIN_REQUEST,
            constants::ST2_RF_CMD_GAIN_WRITE,
            &[level.st2_wire_byte()],
        )
    }

    fn encode_set_game_mode(&self, _enabled: bool) -> Result<Vec<u8>, ProtocolError> {
        Err(ProtocolError::unverified(field::ST2_RF_GAME_MODE))
    }

    fn encode_apply_peq(&self, profile: &PeqProfile) -> Result<Vec<Vec<u8>>, ProtocolError> {
        // Hardware-verified 3-step PEQ write pipeline on Space Travel 2 firmware 1.6.0
        // (`AGENTS.md` §3.1, `PROTOCOL_VECTORS.md` §4.1-§4.2):
        // 1. `0A 03 3F` — activate Custom EQ slot (`0x3F`).
        // 2. `0A 06 <39 bytes>` — write 5-band shared-stereo PEQ curve (ACK-less).
        // 3. `0A 05 00 04` — read back bands `0..=4` to verify persistence.
        let activate = Self::build_frame(
            constants::GAIA_FEATURE_PEQ,
            constants::GAIA_CMD_PEQ_ACTIVATE_CUSTOM_SLOT,
            &[constants::ST2_RF_PEQ_CUSTOM_SLOT],
        )?;
        let payload = pack_peq_39_bytes(profile);
        let write = Self::build_frame(
            constants::GAIA_FEATURE_PEQ,
            constants::GAIA_CMD_PEQ_WRITE,
            &payload,
        )?;
        let readback = Self::build_frame(
            constants::GAIA_FEATURE_PEQ,
            constants::GAIA_CMD_PEQ_READ,
            &[
                constants::ST2_RF_PEQ_START_BAND,
                constants::ST2_RF_PEQ_END_BAND,
            ],
        )?;
        Ok(vec![activate, write, readback])
    }

    fn decode_frame(&self, raw: &[u8]) -> Result<Option<ProtocolEvent>, ProtocolError> {
        let Some(header) = raw.get(..Self::HEADER_LEN) else {
            return Err(ProtocolError::FrameTooShort {
                expected: Self::HEADER_LEN,
                actual: raw.len(),
            });
        };
        let [
            sof,
            version,
            flags,
            len_lo,
            len_hi,
            vendor,
            feature,
            command,
        ] = header
        else {
            return Err(ProtocolError::FrameTooShort {
                expected: Self::HEADER_LEN,
                actual: raw.len(),
            });
        };

        if *sof != Self::SOF {
            return Err(ProtocolError::UnknownWireValue {
                field: field::ST2_RF_SOF,
                value: *sof,
            });
        }
        if *version != Self::PROTOCOL_VERSION {
            return Err(ProtocolError::UnknownWireValue {
                field: field::ST2_RF_PROTOCOL_VER,
                value: *version,
            });
        }
        if *vendor != Self::VENDOR_ID {
            return Err(ProtocolError::UnknownWireValue {
                field: field::ST2_RF_VENDOR_ID,
                value: *vendor,
            });
        }
        if *flags != constants::ST2_RF_FLAGS {
            return Err(ProtocolError::unverified(field::ST2_RF_FLAGS));
        }

        let declared = usize::from(u16::from_le_bytes([*len_lo, *len_hi]));
        let available = raw.len().saturating_sub(Self::HEADER_LEN);
        // §2A.2: observed lengths are 0..=5 plus 21 and 29; only the verified
        // 0..=5 envelope is accepted. Longer declared lengths fail closed before
        // command-specific validation.
        if declared > Self::MAX_VERIFIED_PAYLOAD_LEN {
            return Err(ProtocolError::unverified(field::ST2_RF_PAYLOAD_LEN));
        }
        if declared != available {
            return Err(ProtocolError::PayloadLengthMismatch {
                declared,
                actual: available,
            });
        }
        let Some(payload) = raw.get(Self::HEADER_LEN..) else {
            return Err(ProtocolError::PayloadLengthMismatch {
                declared,
                actual: 0,
            });
        };

        match (*feature, *command) {
            (constants::ST2_RF_FEATURE_BATTERY_REPLY, constants::ST2_RF_CMD_BATTERY_READ) => {
                let [left_tag, left_value, right_tag, right_value] = payload else {
                    return Err(ProtocolError::InvalidPayloadLength {
                        feature: *feature,
                        command: *command,
                        expected: 4,
                        actual: payload.len(),
                    });
                };
                if *left_tag != constants::ST2_RF_BATTERY_CHANNEL_LEFT {
                    return Err(ProtocolError::UnknownWireValue {
                        field: field::ST2_RF_BATTERY_CHANNEL,
                        value: *left_tag,
                    });
                }
                if *right_tag != constants::ST2_RF_BATTERY_CHANNEL_RIGHT {
                    return Err(ProtocolError::UnknownWireValue {
                        field: field::ST2_RF_BATTERY_CHANNEL,
                        value: *right_tag,
                    });
                }
                Ok(Some(ProtocolEvent::Battery(BatterySnapshot {
                    left: Self::battery_value(*left_value)?,
                    right: Self::battery_value(*right_value)?,
                    case: None,
                })))
            }
            (constants::ST2_RF_FEATURE_GAIN_REPLY, constants::ST2_RF_CMD_GAIN_READ) => {
                let [level] = payload else {
                    return Err(ProtocolError::InvalidPayloadLength {
                        feature: *feature,
                        command: *command,
                        expected: 1,
                        actual: payload.len(),
                    });
                };
                // §2A.3: live Space Travel 2 firmware 1.6.0 hardware verification
                // confirmed all three `1F 01` gain read-back replies (`00 = High`,
                // `01 = Medium`, `02 = Low`). Every other byte returns
                // `UnknownWireValue`. The table lives in `crate::gain_readback`,
                // matching the frozen Verus contract in `verus/gain_readback`.
                match GainReadbackClass::classify(*level) {
                    GainReadbackClass::High => {
                        Ok(Some(ProtocolEvent::GainLevel(GainLevel::High)))
                    }
                    GainReadbackClass::Medium => {
                        Ok(Some(ProtocolEvent::GainLevel(GainLevel::Medium)))
                    }
                    GainReadbackClass::Low => {
                        Ok(Some(ProtocolEvent::GainLevel(GainLevel::Low)))
                    }
                    GainReadbackClass::Unknown => Err(ProtocolError::UnknownWireValue {
                        field: "GainLevel",
                        value: *level,
                    }),
                }
            }
            (constants::ST2_RF_FEATURE_GAIN_REPLY, constants::ST2_RF_CMD_GAIN_WRITE) => {
                let [status] = payload else {
                    return Err(ProtocolError::InvalidPayloadLength {
                        feature: *feature,
                        command: *command,
                        expected: 1,
                        actual: payload.len(),
                    });
                };
                if *status != constants::ST2_RF_STATUS_OK {
                    return Err(ProtocolError::UnknownWireValue {
                        field: field::ST2_RF_STATUS,
                        value: *status,
                    });
                }
                Ok(Some(ProtocolEvent::Acknowledged))
            }
            (constants::ST2_RF_FEATURE_PEQ_REPLY, constants::GAIA_CMD_PEQ_READ) => {
                if payload.len() != constants::PEQ_PAYLOAD_LEN {
                    return Err(ProtocolError::InvalidPayloadLength {
                        feature: *feature,
                        command: *command,
                        expected: constants::PEQ_PAYLOAD_LEN,
                        actual: payload.len(),
                    });
                }
                Ok(Some(ProtocolEvent::PeqReadBack(payload.to_vec())))
            }
            (constants::ST2_RF_FEATURE_FIRMWARE_REPLY, constants::ST2_RF_CMD_FIRMWARE_REPLY) => {
                if payload.is_empty() {
                    return Err(ProtocolError::InvalidPayloadLength {
                        feature: *feature,
                        command: *command,
                        expected: 1,
                        actual: 0,
                    });
                }
                Ok(Some(ProtocolEvent::FirmwareVersion(payload.to_vec())))
            }
            (
                constants::ST2_RF_FEATURE_MULTIPOINT_REPLY,
                constants::ST2_RF_CMD_MULTIPOINT_READ,
            ) => {
                let [state] = payload else {
                    return Err(ProtocolError::InvalidPayloadLength {
                        feature: *feature,
                        command: *command,
                        expected: 1,
                        actual: payload.len(),
                    });
                };
                match *state {
                    constants::ST2_RF_MULTIPOINT_OFF => Ok(Some(ProtocolEvent::Multipoint(false))),
                    constants::ST2_RF_MULTIPOINT_ON => Ok(Some(ProtocolEvent::Multipoint(true))),
                    other => Err(ProtocolError::UnknownWireValue {
                        field: field::ST2_RF_MULTIPOINT_VALUE,
                        value: other,
                    }),
                }
            }
            (
                constants::ST2_RF_FEATURE_MULTIPOINT_REPLY,
                constants::ST2_RF_CMD_MULTIPOINT_WRITE,
            ) => {
                let [status] = payload else {
                    return Err(ProtocolError::InvalidPayloadLength {
                        feature: *feature,
                        command: *command,
                        expected: 1,
                        actual: payload.len(),
                    });
                };
                if *status != constants::ST2_RF_STATUS_OK {
                    return Err(ProtocolError::UnknownWireValue {
                        field: field::ST2_RF_STATUS,
                        value: *status,
                    });
                }
                Ok(Some(ProtocolEvent::Acknowledged))
            }
            // §2A.3/§2A.4: the stock-EQ exchange is observed (`0A 03` preset
            // writes, `0B 03` replies, and same-feature `0A 81` echoes) but the
            // preset mapping and payload semantics are still `[VERIFY]`. Refuse
            // with the exact field instead of decoding or echoing it.
            (constants::ST2_RF_FEATURE_EQ, constants::ST2_RF_CMD_STOCK_EQ_PRESET)
            | (constants::ST2_RF_FEATURE_EQ_REPLY, constants::ST2_RF_CMD_STOCK_EQ_PRESET)
            | (constants::ST2_RF_FEATURE_EQ, constants::ST2_RF_CMD_STOCK_EQ_ECHO) => {
                Err(ProtocolError::unverified(field::ST2_RF_STOCK_EQ))
            }
            (feature, command) => Err(ProtocolError::UnknownCommand { feature, command }),
        }
    }
}
