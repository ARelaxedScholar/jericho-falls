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
use crate::peq::{PeqProfile, pack_peq_39_bytes, pack_peq_74_bytes};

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

/// ANC touch-hold button cycle mask (`10 29` / `10 2A` <-> `11 29` / `11 2A`).
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
pub struct AncCycleMask {
    /// Master cycle enable flag (byte 0, `0x00` or `0x01`).
    pub enabled: bool,
    /// Include Active Noise Cancellation in the touch-hold cycle (byte 1).
    pub anc_on: bool,
    /// Include Normal / ANC Off in the touch-hold cycle (byte 2).
    pub anc_off: bool,
    /// Include Ambient / Transparency in the touch-hold cycle (byte 3).
    pub transparency: bool,
}

/// Hardware prompt tones state (`1C 01` <-> `1D 01 <enabled> <level> <lang>`).
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
pub struct PromptToneState {
    /// Whether hardware voice/tone prompts are enabled (byte 0, `0x00` or `0x01`).
    pub enabled: bool,
    /// Prompt volume / level byte (byte 1).
    pub level: u8,
    /// Prompt language / pack byte (byte 2).
    pub language: u8,
}

/// A decoded protocol event.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum ProtocolEvent {
    /// Battery / "In Case" telemetry.
    Battery(BatterySnapshot),
    /// ANC state notification.
    AncMode(AncMode),
    /// ANC touch-hold button cycle mask (`11 29` / `11 2A`).
    AncCycleMask(AncCycleMask),
    /// Gain level read back from the device.
    GainLevel(GainLevel),
    /// Firmware version bytes read from the device.
    FirmwareVersion(Vec<u8>),
    /// Verified 39-byte or 74-byte hardware PEQ read-back payload (`0B 05`).
    PeqReadBack(Vec<u8>),
    /// Multipoint (dual-device) enabled state read back from the device (`29 01`).
    Multipoint(bool),
    /// Hardware prompt tones state read back from the device (`1D 01`).
    PromptTones(PromptToneState),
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

/// Active GAIA ANC command path selected from `BASIC.GET_SUPPORTED_FEATURES`
/// or the device profile (`PROTOCOL_VECTORS.md` §2B.2).
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Default, Serialize, Deserialize)]
pub enum GaiaAncPath {
    /// Qualcomm `AudioCuration` (`feature = 0x08`, `cmd = 3/4`) with Golden Ages 2
    /// asymmetric SET (1-based inverted) vs GET (0-based) mode mapping.
    #[default]
    AudioCurationGa2,
    /// Qualcomm `ANC V2` (`feature = 0x20`, `cmd = 3/4`) used by Moondrop Pudding
    /// (`MD-TWS-056`) and other 5-mode ANC V2 devices.
    AncV2,
}

/// Qualcomm ANC V2 mode enumeration (`feature = 0x20`, `PROTOCOL_VECTORS.md` §2B.2).
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
pub enum AncV2Mode {
    Off,
    AncOn,
    Transparency,
    WindReduction,
    Adaptive,
    Live,
}

impl AncV2Mode {
    /// Encode to the ANC V2 wire byte (`0..=5`).
    #[must_use]
    pub const fn to_wire_byte(self) -> u8 {
        match self {
            Self::Off => constants::GAIA_ANC_V2_OFF,
            Self::AncOn => constants::GAIA_ANC_V2_ON,
            Self::Transparency => constants::GAIA_ANC_V2_TRANSPARENCY,
            Self::WindReduction => constants::GAIA_ANC_V2_WIND,
            Self::Adaptive => constants::GAIA_ANC_V2_ADAPTIVE,
            Self::Live => constants::GAIA_ANC_V2_LIVE,
        }
    }

    /// Decode from an ANC V2 wire byte (`0..=5`).
    ///
    /// # Errors
    ///
    /// Returns [`ProtocolError::UnknownWireValue`] for bytes outside `0..=5`.
    pub fn from_wire_byte(byte: u8) -> Result<Self, ProtocolError> {
        match byte {
            constants::GAIA_ANC_V2_OFF => Ok(Self::Off),
            constants::GAIA_ANC_V2_ON => Ok(Self::AncOn),
            constants::GAIA_ANC_V2_TRANSPARENCY => Ok(Self::Transparency),
            constants::GAIA_ANC_V2_WIND => Ok(Self::WindReduction),
            constants::GAIA_ANC_V2_ADAPTIVE => Ok(Self::Adaptive),
            constants::GAIA_ANC_V2_LIVE => Ok(Self::Live),
            other => Err(ProtocolError::UnknownWireValue {
                field: "AncV2Mode",
                value: other,
            }),
        }
    }

    /// Collapse to the 4-state shell [`AncMode`].
    #[must_use]
    pub const fn to_anc_mode(self) -> AncMode {
        match self {
            Self::Off => AncMode::Off,
            Self::AncOn | Self::Adaptive => AncMode::AncOn,
            Self::Transparency | Self::Live => AncMode::Transparency,
            Self::WindReduction => AncMode::WindReduction,
        }
    }
}

/// Decoded GAIA V3/V4 core PDU (`[00 1D cmd_hi cmd_lo payload...]`).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct GaiaPdu<'a> {
    pub feature_id: u8,
    pub pdu_type: u8,
    pub command_id: u8,
    pub payload: &'a [u8],
}

/// Qualcomm GAIA V3/V4 Core PDU codec (`PROTOCOL_VECTORS.md` §1.3, §1.5, §2B).
///
/// Covers Golden Ages 2 (BLE), Space Travel 2 (BLE), U.C.T.S (BLE), and
/// Moondrop Pudding (`MD-TWS-056`, RFCOMM PDU).
#[derive(Debug, Default, Clone, Copy, PartialEq, Eq)]
pub struct GaiaV3BleCodec {
    anc_path: GaiaAncPath,
}

impl GaiaV3BleCodec {
    /// Stable protocol id.
    pub const PROTOCOL_ID: &'static str = "gaia_v3_ble";
    /// GAIA V3 protocol-version byte — §2.1 `[VERIFIED]`.
    pub const PROTOCOL_VERSION: u8 = constants::GAIA_PROTOCOL_VER_V3;
    /// GAIA vendor id — §1.3 / §2.1 `[VERIFIED]`.
    pub const VENDOR_ID: u8 = constants::GAIA_VENDOR_ID;
    /// GAIA BLE Service UUID — §1.3 `[VERIFIED]`.
    pub const BLE_SERVICE_UUID: &'static str = constants::GAIA_BLE_SERVICE_UUID;
    /// GAIA BLE Command (Write) UUID — §1.3 `[VERIFIED]`.
    pub const BLE_COMMAND_CHAR_UUID: &'static str = constants::GAIA_BLE_COMMAND_CHAR_UUID;
    /// GAIA BLE Response (Notify) UUID — §1.3 `[VERIFIED]`.
    pub const BLE_RESPONSE_CHAR_UUID: &'static str = constants::GAIA_BLE_RESPONSE_CHAR_UUID;
    /// GAIA BLE Data (Notify) UUID — §1.3 `[VERIFIED]`.
    pub const BLE_DATA_CHAR_UUID: &'static str = constants::GAIA_BLE_DATA_CHAR_UUID;

    /// Construct the codec using the default Golden Ages 2 `AudioCuration` path.
    #[must_use]
    pub const fn new() -> Self {
        Self {
            anc_path: GaiaAncPath::AudioCurationGa2,
        }
    }

    /// Construct the codec configured for a specific ANC path (e.g., `AncV2` for Pudding).
    #[must_use]
    pub const fn with_anc_path(anc_path: GaiaAncPath) -> Self {
        Self { anc_path }
    }

    /// Configured ANC path.
    #[must_use]
    pub const fn anc_path(&self) -> GaiaAncPath {
        self.anc_path
    }

    /// §1.3 `GAIA BLE Service UUID` — `[VERIFIED]`.
    pub fn gaia_ble_service_uuid(&self) -> Result<&'static str, ProtocolError> {
        Ok(Self::BLE_SERVICE_UUID)
    }

    /// §1.3 `GAIA Command Characteristic (Write)` — `[VERIFIED]`.
    pub fn command_characteristic_uuid(&self) -> Result<&'static str, ProtocolError> {
        Ok(Self::BLE_COMMAND_CHAR_UUID)
    }

    /// §1.3 `GAIA Response Characteristic (Notify)` — `[VERIFIED]`.
    pub fn response_characteristic_uuid(&self) -> Result<&'static str, ProtocolError> {
        Ok(Self::BLE_RESPONSE_CHAR_UUID)
    }

    /// §1.3 `GAIA Data Characteristic (Notify)` — `[VERIFIED]`.
    pub fn data_characteristic_uuid(&self) -> Result<&'static str, ProtocolError> {
        Ok(Self::BLE_DATA_CHAR_UUID)
    }

    /// Encode a raw GAIA V3/V4 PDU: `00 1D cmd_hi cmd_lo payload...`.
    #[must_use]
    pub fn encode_pdu(feature_id: u8, pdu_type: u8, command_id: u8, payload: &[u8]) -> Vec<u8> {
        let vendor = constants::GAIA_VENDOR_ID_U16.to_be_bytes();
        let cmd_val: u16 = ((u16::from(feature_id) & 0x7F) << 9)
            | ((u16::from(pdu_type) & 0x03) << 7)
            | (u16::from(command_id) & 0x7F);
        let cmd_bytes = cmd_val.to_be_bytes();
        let mut frame = Vec::with_capacity(constants::GAIA_V3_HEADER_LEN + payload.len());
        frame.extend_from_slice(&vendor);
        frame.extend_from_slice(&cmd_bytes);
        frame.extend_from_slice(payload);
        frame
    }

    /// Decode a raw GAIA V3/V4 PDU, validating length and `0x001D` vendor id.
    ///
    /// # Errors
    ///
    /// Returns [`ProtocolError::FrameTooShort`] or [`ProtocolError::UnknownWireValue`].
    pub fn decode_pdu(raw: &[u8]) -> Result<GaiaPdu<'_>, ProtocolError> {
        if raw.len() < constants::GAIA_V3_HEADER_LEN {
            return Err(ProtocolError::FrameTooShort {
                expected: constants::GAIA_V3_HEADER_LEN,
                actual: raw.len(),
            });
        }
        let Some(&v_hi) = raw.first() else {
            return Err(ProtocolError::FrameTooShort {
                expected: constants::GAIA_V3_HEADER_LEN,
                actual: raw.len(),
            });
        };
        let Some(&v_lo) = raw.get(1) else {
            return Err(ProtocolError::FrameTooShort {
                expected: constants::GAIA_V3_HEADER_LEN,
                actual: raw.len(),
            });
        };
        if u16::from_be_bytes([v_hi, v_lo]) != constants::GAIA_VENDOR_ID_U16 {
            return Err(ProtocolError::UnknownWireValue {
                field: "GAIA V3 vendor_id",
                value: v_lo,
            });
        }
        let Some(&c_hi) = raw.get(2) else {
            return Err(ProtocolError::FrameTooShort {
                expected: constants::GAIA_V3_HEADER_LEN,
                actual: raw.len(),
            });
        };
        let Some(&c_lo) = raw.get(3) else {
            return Err(ProtocolError::FrameTooShort {
                expected: constants::GAIA_V3_HEADER_LEN,
                actual: raw.len(),
            });
        };
        let cmd_val = u16::from_be_bytes([c_hi, c_lo]);
        let feature_id = u8::try_from((cmd_val >> 9) & 0x7F).unwrap_or(0);
        let pdu_type = u8::try_from((cmd_val >> 7) & 0x03).unwrap_or(0);
        let command_id = u8::try_from(cmd_val & 0x7F).unwrap_or(0);
        let payload = raw.get(constants::GAIA_V3_HEADER_LEN..).unwrap_or(&[]);
        Ok(GaiaPdu {
            feature_id,
            pdu_type,
            command_id,
            payload,
        })
    }

    /// Encode `BASIC.GET_SUPPORTED_FEATURES` (`00 1D 00 01`) — §2B.2 `[VERIFIED]`.
    #[must_use]
    pub fn encode_query_supported_features(&self) -> Vec<u8> {
        Self::encode_pdu(
            constants::GAIA_FEAT_BASIC,
            constants::GAIA_PDU_TYPE_COMMAND,
            constants::GAIA_CMD_BASIC_GET_SUPPORTED_FEATURES,
            &[],
        )
    }

    /// Parse `BASIC.GET_SUPPORTED_FEATURES` payload in either documented format:
    ///
    /// 1. Odd-length feature-pair list (`[has_more, feat, ver, ...]`, e.g. Pudding 23B).
    /// 2. 4-byte-multiple 32-bit feature bitmaps (e.g. Golden Ages 2).
    #[must_use]
    pub fn parse_supported_features(payload: &[u8]) -> Vec<u8> {
        let mut features = Vec::new();
        if payload.is_empty() {
            return features;
        }
        if payload.len() % 2 == 1 {
            // Official GAIA SDK pair-list format: byte 0 = hasMoreData, followed by (featureId, version).
            let mut idx = 1usize;
            while idx + 1 < payload.len() {
                if let Some(&feat) = payload.get(idx) {
                    features.push(feat);
                }
                idx += 2;
            }
        } else if payload.len() % 4 == 0 {
            // 32-bit bitmap format: bit position = featureId.
            for (word_idx, chunk) in payload.chunks_exact(4).enumerate() {
                if let (Some(&b0), Some(&b1), Some(&b2), Some(&b3)) =
                    (chunk.first(), chunk.get(1), chunk.get(2), chunk.get(3))
                {
                    let mask = u32::from_be_bytes([b0, b1, b2, b3]);
                    for bit in 0..32u32 {
                        if (mask & (1u32 << bit)) != 0 {
                            if let Ok(feat) = u8::try_from(word_idx * 32 + bit as usize) {
                                features.push(feat);
                            }
                        }
                    }
                }
            }
        }
        features
    }

    /// Encode 3-way battery query (`Left`, `Right`, `Case`) — §2B.2 `[VERIFIED]`.
    #[must_use]
    pub fn encode_query_battery_with_case(&self) -> Vec<u8> {
        Self::encode_pdu(
            constants::GAIA_FEAT_BATTERY,
            constants::GAIA_PDU_TYPE_COMMAND,
            constants::GAIA_CMD_BATTERY_GET_LEVELS,
            &[
                constants::GAIA_BATTERY_ID_LEFT,
                constants::GAIA_BATTERY_ID_RIGHT,
                constants::GAIA_BATTERY_ID_CASE,
            ],
        )
    }

    /// Encode current ANC mode query for the configured [`GaiaAncPath`] — §2B.2 `[VERIFIED]`.
    #[must_use]
    pub fn encode_query_anc_mode(&self) -> Vec<u8> {
        match self.anc_path {
            GaiaAncPath::AudioCurationGa2 => Self::encode_pdu(
                constants::GAIA_FEAT_AUDIO_CURATION,
                constants::GAIA_PDU_TYPE_COMMAND,
                constants::GAIA_CMD_AC_GET_CURRENT_MODE,
                &[],
            ),
            GaiaAncPath::AncV2 => Self::encode_pdu(
                constants::GAIA_FEAT_ANC_V2,
                constants::GAIA_PDU_TYPE_COMMAND,
                constants::GAIA_CMD_ANC_V2_GET_CURRENT_MODE,
                &[],
            ),
        }
    }

    /// Encode an explicit 5/6-mode ANC V2 mode write (`00 1D 40 04 <mode>`) — §2B.2 `[VERIFIED]`.
    #[must_use]
    pub fn encode_set_anc_v2_mode(&self, mode: AncV2Mode) -> Vec<u8> {
        Self::encode_pdu(
            constants::GAIA_FEAT_ANC_V2,
            constants::GAIA_PDU_TYPE_COMMAND,
            constants::GAIA_CMD_ANC_V2_SET_CURRENT_MODE,
            &[mode.to_wire_byte()],
        )
    }

    /// Encode gain read (`00 1D 1E 01`) — §2B.2 `[VERIFIED]`.
    #[must_use]
    pub fn encode_query_gain(&self) -> Vec<u8> {
        Self::encode_pdu(
            constants::GAIA_FEAT_GAIN,
            constants::GAIA_PDU_TYPE_COMMAND,
            constants::GAIA_CMD_GAIN_GET,
            &[],
        )
    }

    /// Encode indicator LED read (`00 1D 26 01`) — §2B.2 `[VERIFIED]`.
    #[must_use]
    pub fn encode_query_led(&self) -> Vec<u8> {
        Self::encode_pdu(
            constants::GAIA_FEAT_LED,
            constants::GAIA_PDU_TYPE_COMMAND,
            constants::GAIA_CMD_LED_GET,
            &[],
        )
    }

    /// Encode indicator LED write (`00 1D 26 02 <00|01>`) — §2B.2 `[VERIFIED]`.
    #[must_use]
    pub fn encode_set_led(&self, enabled: bool) -> Vec<u8> {
        Self::encode_pdu(
            constants::GAIA_FEAT_LED,
            constants::GAIA_PDU_TYPE_COMMAND,
            constants::GAIA_CMD_LED_SET,
            &[u8::from(enabled)],
        )
    }

    /// Encode firmware version read (`00 1D 00 05`) — §2B.2 `[VERIFIED]`.
    #[must_use]
    pub fn encode_query_firmware(&self) -> Vec<u8> {
        Self::encode_pdu(
            constants::GAIA_FEAT_BASIC,
            constants::GAIA_PDU_TYPE_COMMAND,
            constants::GAIA_CMD_BASIC_GET_FIRMWARE_VERSION,
            &[],
        )
    }

    /// Encode multipoint (dual-device) read (`00 1D 28 01`) — §2B.2 `[VERIFIED]`.
    #[must_use]
    pub fn encode_query_multipoint(&self) -> Vec<u8> {
        Self::encode_pdu(
            constants::GAIA_FEAT_MULTIPOINT,
            constants::GAIA_PDU_TYPE_COMMAND,
            constants::GAIA_CMD_MULTIPOINT_GET,
            &[],
        )
    }

    /// Encode multipoint (dual-device) toggle write (`00 1D 28 02 <00|01>`) — §2B.2 `[VERIFIED]`.
    #[must_use]
    pub fn encode_set_multipoint(&self, enabled: bool) -> Vec<u8> {
        Self::encode_pdu(
            constants::GAIA_FEAT_MULTIPOINT,
            constants::GAIA_PDU_TYPE_COMMAND,
            constants::GAIA_CMD_MULTIPOINT_SET,
            &[u8::from(enabled)],
        )
    }

    /// Encode 5-band hardware PEQ readback query (`00 1D 0A 05 00 04`) — §2B.2 `[VERIFIED]`.
    #[must_use]
    pub fn encode_query_peq(&self) -> Vec<u8> {
        Self::encode_pdu(
            constants::GAIA_FEAT_PEQ,
            constants::GAIA_PDU_TYPE_COMMAND,
            constants::GAIA_CMD_PEQ_READ,
            &[
                constants::ST2_RF_PEQ_START_BAND,
                constants::ST2_RF_PEQ_END_BAND,
            ],
        )
    }

    /// Decode GA2's 0-based `AudioCuration.GET_CURRENT_MODE` reply byte — §2B.2 `[VERIFIED]`.
    ///
    /// # Errors
    ///
    /// Returns [`ProtocolError::UnknownWireValue`] for bytes outside `0..=3`.
    pub fn decode_ga2_ac_get_mode(byte: u8) -> Result<AncMode, ProtocolError> {
        match byte {
            constants::GA2_AC_GET_OFF => Ok(AncMode::Off),
            constants::GA2_AC_GET_ANC_ON => Ok(AncMode::AncOn),
            constants::GA2_AC_GET_TRANSPARENCY => Ok(AncMode::Transparency),
            constants::GA2_AC_GET_WIND => Ok(AncMode::WindReduction),
            other => Err(ProtocolError::UnknownWireValue {
                field: "GA2 AudioCuration GET mode",
                value: other,
            }),
        }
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
        Ok(Self::encode_pdu(
            constants::GAIA_FEAT_BATTERY,
            constants::GAIA_PDU_TYPE_COMMAND,
            constants::GAIA_CMD_BATTERY_GET_LEVELS,
            &[
                constants::GAIA_BATTERY_ID_LEFT,
                constants::GAIA_BATTERY_ID_RIGHT,
            ],
        ))
    }

    fn encode_set_anc_mode(&self, mode: AncMode) -> Result<Vec<u8>, ProtocolError> {
        match self.anc_path {
            GaiaAncPath::AudioCurationGa2 => Ok(Self::encode_pdu(
                constants::GAIA_FEAT_AUDIO_CURATION,
                constants::GAIA_PDU_TYPE_COMMAND,
                constants::GAIA_CMD_AC_SET_MODE,
                &[mode.st2_wire_byte()],
            )),
            GaiaAncPath::AncV2 => {
                let v2 = match mode {
                    AncMode::Off => AncV2Mode::Off,
                    AncMode::AncOn => AncV2Mode::AncOn,
                    AncMode::Transparency => AncV2Mode::Transparency,
                    AncMode::WindReduction => AncV2Mode::WindReduction,
                };
                Ok(self.encode_set_anc_v2_mode(v2))
            }
        }
    }

    fn encode_set_gain(&self, level: GainLevel) -> Result<Vec<u8>, ProtocolError> {
        Ok(Self::encode_pdu(
            constants::GAIA_FEAT_GAIN,
            constants::GAIA_PDU_TYPE_COMMAND,
            constants::GAIA_CMD_GAIN_SET,
            &[level.st2_wire_byte()],
        ))
    }

    fn encode_set_game_mode(&self, _enabled: bool) -> Result<Vec<u8>, ProtocolError> {
        Err(ProtocolError::unverified(field::COMMAND_ID))
    }

    fn encode_apply_peq(&self, profile: &PeqProfile) -> Result<Vec<Vec<u8>>, ProtocolError> {
        // Hardware-verified 3-step 5-band BLE PEQ write pipeline on Golden Ages 2
        // (`fw 1.2.0`, `AGENTS.md` §3.1, `PROTOCOL_VECTORS.md` §2B.2, §4.2):
        // 1. `00 1D 0A 03 3F` — activate Custom EQ slot (`0x3F`).
        // 2. `00 1D 0A 06 <39 bytes>` — write 5-band shared-stereo PEQ curve.
        // 3. `00 1D 0A 05 00 04` — read back bands `0..=4` to verify persistence.
        let activate = Self::encode_pdu(
            constants::GAIA_FEAT_PEQ,
            constants::GAIA_PDU_TYPE_COMMAND,
            constants::GAIA_CMD_PEQ_ACTIVATE_CUSTOM_SLOT,
            &[constants::ST2_RF_PEQ_CUSTOM_SLOT],
        );
        let payload = pack_peq_39_bytes(profile);
        let write = Self::encode_pdu(
            constants::GAIA_FEAT_PEQ,
            constants::GAIA_PDU_TYPE_COMMAND,
            constants::GAIA_CMD_PEQ_WRITE,
            &payload,
        );
        let readback = Self::encode_pdu(
            constants::GAIA_FEAT_PEQ,
            constants::GAIA_PDU_TYPE_COMMAND,
            constants::GAIA_CMD_PEQ_READ,
            &[
                constants::ST2_RF_PEQ_START_BAND,
                constants::ST2_RF_PEQ_END_BAND,
            ],
        );
        Ok(vec![activate, write, readback])
    }

    fn decode_frame(&self, raw: &[u8]) -> Result<Option<ProtocolEvent>, ProtocolError> {
        let pdu = Self::decode_pdu(raw)?;
        if pdu.pdu_type == constants::GAIA_PDU_TYPE_ERROR {
            return Ok(None);
        }
        match (pdu.feature_id, pdu.command_id) {
            // Firmware version response (`00 1D 01 05 <ASCII>`, e.g. `1.2.0` on Golden Ages 2).
            (constants::GAIA_FEAT_BASIC, constants::GAIA_CMD_BASIC_GET_FIRMWARE_VERSION) => {
                if pdu.payload.is_empty() {
                    return Err(ProtocolError::PayloadLengthMismatch {
                        declared: 1,
                        actual: 0,
                    });
                }
                Ok(Some(ProtocolEvent::FirmwareVersion(pdu.payload.to_vec())))
            }
            // Hardware PEQ read-back (`00 1D 0B 05 <39B|74B>`).
            (constants::GAIA_FEAT_PEQ, constants::GAIA_CMD_PEQ_READ) => {
                if pdu.payload.len() != constants::PEQ_PAYLOAD_LEN
                    && pdu.payload.len() != constants::PEQ_10_PAYLOAD_LEN
                {
                    return Err(ProtocolError::PayloadLengthMismatch {
                        declared: constants::PEQ_PAYLOAD_LEN,
                        actual: pdu.payload.len(),
                    });
                }
                Ok(Some(ProtocolEvent::PeqReadBack(pdu.payload.to_vec())))
            }
            (
                constants::GAIA_FEAT_PEQ,
                constants::GAIA_CMD_PEQ_WRITE | constants::GAIA_CMD_PEQ_ACTIVATE_CUSTOM_SLOT,
            ) => Ok(Some(ProtocolEvent::Acknowledged)),
            // Battery response: pairs of [battery_id, percent].
            (constants::GAIA_FEAT_BATTERY, constants::GAIA_CMD_BATTERY_GET_LEVELS) => {
                if pdu.payload.is_empty() || pdu.payload.len() % 2 != 0 {
                    return Err(ProtocolError::PayloadLengthMismatch {
                        declared: pdu.payload.len() + 1,
                        actual: pdu.payload.len(),
                    });
                }
                let mut left = BudBattery::Unknown;
                let mut right = BudBattery::Unknown;
                let mut case = None;
                for pair in pdu.payload.chunks_exact(2) {
                    let (Some(&id), Some(&pct)) = (pair.first(), pair.get(1)) else {
                        continue;
                    };
                    let reading = if pct == 0 {
                        BudBattery::Unknown
                    } else if pct <= constants::ST2_RF_BATTERY_MAX_PERCENT {
                        BudBattery::Percentage(pct)
                    } else {
                        return Err(ProtocolError::UnknownWireValue {
                            field: "GAIA battery percentage",
                            value: pct,
                        });
                    };
                    match id {
                        constants::GAIA_BATTERY_ID_LEFT => left = reading,
                        constants::GAIA_BATTERY_ID_RIGHT => right = reading,
                        constants::GAIA_BATTERY_ID_CASE => case = Some(reading),
                        other => {
                            return Err(ProtocolError::UnknownWireValue {
                                field: "GAIA battery id",
                                value: other,
                            });
                        }
                    }
                }
                Ok(Some(ProtocolEvent::Battery(BatterySnapshot {
                    left,
                    right,
                    case,
                })))
            }
            // AudioCuration GET (0-based on GA2) and SET echo (1-based).
            (constants::GAIA_FEAT_AUDIO_CURATION, constants::GAIA_CMD_AC_GET_CURRENT_MODE) => {
                let Some(&mode_byte) = pdu.payload.first() else {
                    return Err(ProtocolError::PayloadLengthMismatch {
                        declared: 1,
                        actual: 0,
                    });
                };
                let mode = Self::decode_ga2_ac_get_mode(mode_byte)?;
                Ok(Some(ProtocolEvent::AncMode(mode)))
            }
            (constants::GAIA_FEAT_AUDIO_CURATION, constants::GAIA_CMD_AC_SET_MODE) => {
                let Some(&mode_byte) = pdu.payload.first() else {
                    return Ok(None);
                };
                let mode = AncMode::from_st2_wire_byte(mode_byte)?;
                Ok(Some(ProtocolEvent::AncMode(mode)))
            }
            // ANC V2 GET/SET response/notification (Pudding 5-mode).
            (
                constants::GAIA_FEAT_ANC_V2,
                constants::GAIA_CMD_ANC_V2_GET_CURRENT_MODE
                | constants::GAIA_CMD_ANC_V2_SET_CURRENT_MODE,
            ) => {
                let Some(&mode_byte) = pdu.payload.first() else {
                    return Err(ProtocolError::PayloadLengthMismatch {
                        declared: 1,
                        actual: 0,
                    });
                };
                let mode = AncV2Mode::from_wire_byte(mode_byte)?.to_anc_mode();
                Ok(Some(ProtocolEvent::AncMode(mode)))
            }
            // Gain GET reply.
            (constants::GAIA_FEAT_GAIN, constants::GAIA_CMD_GAIN_GET) => {
                let Some(&gain_byte) = pdu.payload.first() else {
                    return Err(ProtocolError::PayloadLengthMismatch {
                        declared: 1,
                        actual: 0,
                    });
                };
                let level = GainLevel::from_st2_wire_byte(gain_byte)?;
                Ok(Some(ProtocolEvent::GainLevel(level)))
            }
            (constants::GAIA_FEAT_GAIN, constants::GAIA_CMD_GAIN_SET) => {
                Ok(Some(ProtocolEvent::Acknowledged))
            }
            // Multipoint (Handset Service `0x14`: `00 1D 29 01 <00|01>` / `00 1D 29 02`).
            (constants::GAIA_FEAT_MULTIPOINT, constants::GAIA_CMD_MULTIPOINT_GET) => {
                let Some(&state) = pdu.payload.first() else {
                    return Err(ProtocolError::PayloadLengthMismatch {
                        declared: 1,
                        actual: 0,
                    });
                };
                match state {
                    constants::ST2_RF_MULTIPOINT_OFF => Ok(Some(ProtocolEvent::Multipoint(false))),
                    constants::ST2_RF_MULTIPOINT_ON => Ok(Some(ProtocolEvent::Multipoint(true))),
                    other => Err(ProtocolError::UnknownWireValue {
                        field: field::ST2_RF_MULTIPOINT_VALUE,
                        value: other,
                    }),
                }
            }
            (constants::GAIA_FEAT_MULTIPOINT, constants::GAIA_CMD_MULTIPOINT_SET) => {
                Ok(Some(ProtocolEvent::Acknowledged))
            }
            _ => Ok(None),
        }
    }
}

/// Decoded Bluetrum `9ECA0000` BLE frame (`PROTOCOL_VECTORS.md` §3.1).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct EcaFrame<'a> {
    pub frame_type: u8,
    pub command_id: u8,
    pub seq: u8,
    pub payload: &'a [u8],
}

/// Bluetrum `9ECA0000` BLE GATT codec (Space Travel 2, Golden Ages 2, NEKOCAKE).
#[derive(Debug, Default, Clone, Copy, PartialEq, Eq)]
pub struct Moondrop9EcaCodec;

impl Moondrop9EcaCodec {
    /// Stable protocol id.
    pub const PROTOCOL_ID: &'static str = "moondrop_9eca";
    /// GATT service UUID prefix — §1.2 `[VERIFIED_PREFIX]`.
    pub const SERVICE_PREFIX: &'static str = constants::MOONDROP_SERVICE_PREFIX;
    /// GATT service prefix bytes — §1.2 `[VERIFIED_PREFIX]`.
    pub const SERVICE_PREFIX_BYTES: [u8; 4] = constants::MOONDROP_SERVICE_PREFIX_BYTES;
    /// Full `9ECA0000` GATT service UUID — §1.2 `[VERIFIED]`.
    pub const SERVICE_UUID: &'static str = constants::ECA_SERVICE_UUID;
    /// Command (Write) characteristic UUID — §1.2 `[VERIFIED]`.
    pub const COMMAND_CHAR_UUID: &'static str = constants::ECA_COMMAND_CHAR_UUID;
    /// Response (Notify) characteristic UUID — §1.2 `[VERIFIED]`.
    pub const RESPONSE_CHAR_UUID: &'static str = constants::ECA_RESPONSE_CHAR_UUID;
    /// Notification (Notify) characteristic UUID — §1.2 `[VERIFIED]`.
    pub const NOTIFICATION_CHAR_UUID: &'static str = constants::ECA_NOTIFICATION_CHAR_UUID;
    /// Capability (Read) characteristic UUID — §1.2 `[VERIFIED]`.
    pub const CAPABILITY_CHAR_UUID: &'static str = constants::ECA_CAPABILITY_CHAR_UUID;
    /// Firmware Info (Read) characteristic UUID — §1.2 `[VERIFIED]`.
    pub const FW_INFO_CHAR_UUID: &'static str = constants::ECA_FW_INFO_CHAR_UUID;
    /// CCCD UUID — §1.2 `[VERIFIED]`.
    pub const CCCD_UUID: &'static str = constants::CCCD_UUID;
    /// PEQ block length — §4.1 `[VERIFIED]`.
    pub const PEQ_PAYLOAD_LEN: usize = constants::PEQ_PAYLOAD_LEN;

    /// Construct the codec.
    #[must_use]
    pub const fn new() -> Self {
        Self
    }

    /// §1.2 `Primary GATT Service UUID` — `[VERIFIED]`.
    pub fn primary_gatt_service_uuid(&self) -> Result<&'static str, ProtocolError> {
        Ok(Self::SERVICE_UUID)
    }

    /// §1.2 `TX Characteristic UUID (Command, Write)` — `[VERIFIED]`.
    pub fn tx_characteristic_uuid(&self) -> Result<&'static str, ProtocolError> {
        Ok(Self::COMMAND_CHAR_UUID)
    }

    /// §1.2 `RX Characteristic UUID (Response, Notify)` — `[VERIFIED]`.
    pub fn rx_characteristic_uuid(&self) -> Result<&'static str, ProtocolError> {
        Ok(Self::RESPONSE_CHAR_UUID)
    }

    /// §1.2 `Notification Characteristic UUID (Notify)` — `[VERIFIED]`.
    pub fn notification_characteristic_uuid(&self) -> Result<&'static str, ProtocolError> {
        Ok(Self::NOTIFICATION_CHAR_UUID)
    }

    /// §1.2 `Capability Characteristic UUID (Read)` — `[VERIFIED]`.
    pub fn capability_characteristic_uuid(&self) -> Result<&'static str, ProtocolError> {
        Ok(Self::CAPABILITY_CHAR_UUID)
    }

    /// §1.2 `Firmware Info Characteristic UUID (Read)` — `[VERIFIED]`.
    pub fn fw_info_characteristic_uuid(&self) -> Result<&'static str, ProtocolError> {
        Ok(Self::FW_INFO_CHAR_UUID)
    }

    /// §3.1 `HEADER` (`A5 01`) — `[VERIFIED]`.
    pub fn frame_header(&self) -> Result<[u8; 2], ProtocolError> {
        Ok(constants::ECA_FRAME_HEADER)
    }

    /// Encode a Bluetrum `9ECA0000` frame — §3.1 `[VERIFIED]`.
    ///
    /// # Errors
    ///
    /// Returns [`ProtocolError::PayloadLengthMismatch`] if `payload.len() > 14`.
    pub fn encode_eca_frame(
        frame_type: u8,
        command_id: u8,
        seq: u8,
        payload: &[u8],
    ) -> Result<Vec<u8>, ProtocolError> {
        if payload.len() > constants::ECA_MAX_PAYLOAD_LEN {
            return Err(ProtocolError::PayloadLengthMismatch {
                declared: constants::ECA_MAX_PAYLOAD_LEN,
                actual: payload.len(),
            });
        }
        let len_u8 = u8::try_from(payload.len()).unwrap_or(0);
        let mut frame = Vec::with_capacity(constants::ECA_MIN_FRAME_LEN + payload.len());
        frame.push(constants::ECA_FRAME_MAGIC);
        frame.push(constants::ECA_FRAME_VERSION);
        frame.push(frame_type);
        frame.push(command_id);
        frame.push(seq);
        frame.push(len_u8);
        frame.extend_from_slice(payload);
        Ok(frame)
    }

    /// Decode a Bluetrum `9ECA0000` frame — §3.1 `[VERIFIED]`.
    ///
    /// # Errors
    ///
    /// Returns [`ProtocolError::FrameTooShort`], [`ProtocolError::UnknownWireValue`],
    /// or [`ProtocolError::PayloadLengthMismatch`].
    pub fn decode_eca_frame(raw: &[u8]) -> Result<EcaFrame<'_>, ProtocolError> {
        if raw.len() < constants::ECA_MIN_FRAME_LEN {
            return Err(ProtocolError::FrameTooShort {
                expected: constants::ECA_MIN_FRAME_LEN,
                actual: raw.len(),
            });
        }
        let (Some(&magic), Some(&ver), Some(&frame_type), Some(&command_id), Some(&seq), Some(&len)) = (
            raw.first(),
            raw.get(1),
            raw.get(2),
            raw.get(3),
            raw.get(4),
            raw.get(5),
        ) else {
            return Err(ProtocolError::FrameTooShort {
                expected: constants::ECA_MIN_FRAME_LEN,
                actual: raw.len(),
            });
        };
        if magic != constants::ECA_FRAME_MAGIC {
            return Err(ProtocolError::UnknownWireValue {
                field: "9ECA magic",
                value: magic,
            });
        }
        if ver != constants::ECA_FRAME_VERSION {
            return Err(ProtocolError::UnknownWireValue {
                field: "9ECA version",
                value: ver,
            });
        }
        if !(constants::ECA_FRAME_TYPE_COMMAND..=constants::ECA_FRAME_TYPE_NOTIFICATION)
            .contains(&frame_type)
        {
            return Err(ProtocolError::UnknownWireValue {
                field: "9ECA frame_type",
                value: frame_type,
            });
        }
        let payload_len = usize::from(len);
        if payload_len > constants::ECA_MAX_PAYLOAD_LEN {
            return Err(ProtocolError::PayloadLengthMismatch {
                declared: constants::ECA_MAX_PAYLOAD_LEN,
                actual: payload_len,
            });
        }
        let expected_total = constants::ECA_MIN_FRAME_LEN + payload_len;
        if raw.len() != expected_total {
            return Err(ProtocolError::PayloadLengthMismatch {
                declared: expected_total,
                actual: raw.len(),
            });
        }
        let payload = raw.get(constants::ECA_MIN_FRAME_LEN..).unwrap_or(&[]);
        Ok(EcaFrame {
            frame_type,
            command_id,
            seq,
            payload,
        })
    }

    /// Encode a `9ECA0000` `PING` frame (`cmd = 127`) — §3.1 `[VERIFIED]`.
    #[must_use]
    pub fn encode_ping(&self, seq: u8) -> Vec<u8> {
        vec![
            constants::ECA_FRAME_MAGIC,
            constants::ECA_FRAME_VERSION,
            constants::ECA_FRAME_TYPE_COMMAND,
            constants::ECA_CMD_PING,
            seq,
            0,
        ]
    }

    /// Encode a `9ECA0000` `GET_FW_VERSION` frame (`cmd = 4`) — §3.1 `[VERIFIED]`.
    #[must_use]
    pub fn encode_get_fw_version(&self, seq: u8) -> Vec<u8> {
        vec![
            constants::ECA_FRAME_MAGIC,
            constants::ECA_FRAME_VERSION,
            constants::ECA_FRAME_TYPE_COMMAND,
            constants::ECA_CMD_GET_FW_VERSION,
            seq,
            0,
        ]
    }

    /// Encode a `9ECA0000` `GET_AUDIO_SOURCE` frame (`cmd = 1`) — §3.1 `[VERIFIED]`.
    #[must_use]
    pub fn encode_get_audio_source(&self, seq: u8) -> Vec<u8> {
        vec![
            constants::ECA_FRAME_MAGIC,
            constants::ECA_FRAME_VERSION,
            constants::ECA_FRAME_TYPE_COMMAND,
            constants::ECA_CMD_GET_AUDIO_SOURCE,
            seq,
            0,
        ]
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

    /// Encode the verified ANC mode read (`10 03`).
    ///
    /// # Errors
    ///
    /// Only if the fixed frame length cannot be represented, which cannot
    /// happen for the verified empty payload.
    pub fn encode_query_anc(&self) -> Result<Vec<u8>, ProtocolError> {
        Self::build_frame(
            constants::ST2_RF_FEATURE_ANC,
            constants::ST2_RF_CMD_ANC_READ,
            &[],
        )
    }

    /// Encode the verified ANC button cycle mask read (`10 29`).
    ///
    /// # Errors
    ///
    /// Only if the fixed frame length cannot be represented, which cannot
    /// happen for the verified empty payload.
    pub fn encode_query_anc_cycle(&self) -> Result<Vec<u8>, ProtocolError> {
        Self::build_frame(
            constants::ST2_RF_FEATURE_ANC,
            constants::ST2_RF_CMD_ANC_CYCLE_READ,
            &[],
        )
    }

    /// Encode the verified ANC button cycle mask write
    /// (`10 2A 01 <anc_on> <anc_off> <transparency> 00`).
    ///
    /// # Errors
    ///
    /// Only if the fixed frame length cannot be represented, which cannot
    /// happen for the verified 5-byte payload.
    pub fn encode_set_anc_cycle(
        &self,
        anc_on: bool,
        anc_off: bool,
        transparency: bool,
    ) -> Result<Vec<u8>, ProtocolError> {
        Self::build_frame(
            constants::ST2_RF_FEATURE_ANC,
            constants::ST2_RF_CMD_ANC_CYCLE_WRITE,
            &[
                constants::ST2_RF_ANC_CYCLE_ENABLED,
                u8::from(anc_on),
                u8::from(anc_off),
                u8::from(transparency),
                constants::ST2_RF_ANC_CYCLE_RESERVED,
            ],
        )
    }

    /// Encode the verified hardware prompt tones read (`1C 01`).
    ///
    /// # Errors
    ///
    /// Only if the fixed frame length cannot be represented, which cannot
    /// happen for the verified empty payload.
    pub fn encode_query_prompt_tones(&self) -> Result<Vec<u8>, ProtocolError> {
        Self::build_frame(
            constants::ST2_RF_FEATURE_PROMPT_TONES_REQUEST,
            constants::ST2_RF_CMD_PROMPT_TONES_READ,
            &[],
        )
    }

    /// Encode the verified hardware prompt tones write
    /// (`1C 02 <enabled> <level> 00`).
    ///
    /// # Errors
    ///
    /// Only if the fixed frame length cannot be represented, which cannot
    /// happen for the verified 3-byte payload.
    pub fn encode_set_prompt_tones(
        &self,
        enabled: bool,
        level: u8,
    ) -> Result<Vec<u8>, ProtocolError> {
        Self::build_frame(
            constants::ST2_RF_FEATURE_PROMPT_TONES_REQUEST,
            constants::ST2_RF_CMD_PROMPT_TONES_WRITE,
            &[
                u8::from(enabled),
                level,
                constants::ST2_RF_PROMPT_TONES_DEFAULT_LANG,
            ],
        )
    }

    /// Encode the verified 5-band hardware PEQ read-back query (`0A 05 00 04`).
    ///
    /// # Errors
    ///
    /// Only if the fixed frame length cannot be represented, which cannot
    /// happen for the verified 2-byte payload.
    pub fn encode_query_peq(&self) -> Result<Vec<u8>, ProtocolError> {
        Self::build_frame(
            constants::GAIA_FEATURE_PEQ,
            constants::GAIA_CMD_PEQ_READ,
            &[
                constants::ST2_RF_PEQ_START_BAND,
                constants::ST2_RF_PEQ_END_BAND,
            ],
        )
    }

    /// Encode the verified 10-band hardware PEQ read-back query (`0A 05 00 09`).
    ///
    /// # Errors
    ///
    /// Only if the fixed frame length cannot be represented, which cannot
    /// happen for the verified 2-byte payload.
    pub fn encode_query_peq_10_band(&self) -> Result<Vec<u8>, ProtocolError> {
        Self::build_frame(
            constants::GAIA_FEATURE_PEQ,
            constants::GAIA_CMD_PEQ_READ,
            &[
                constants::ST2_RF_PEQ_START_BAND,
                constants::PUDDING_RF_PEQ_END_BAND,
            ],
        )
    }

    /// Encode a verified GAIA push-notification subscription
    /// (`00 07 <feature_id>` -> `01 07` ACK).
    ///
    /// # Errors
    ///
    /// Only if the fixed frame length cannot be represented, which cannot
    /// happen for the verified 1-byte payload.
    pub fn encode_subscribe_notification(&self, feature_id: u8) -> Result<Vec<u8>, ProtocolError> {
        Self::build_frame(
            constants::ST2_RF_FEATURE_FIRMWARE_QUERY,
            constants::ST2_RF_CMD_SUBSCRIBE_NOTIFICATION,
            &[feature_id],
        )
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

    /// Encode Pudding RFCOMM ANC V2 query (`FF 04 00 00 00 1D 40 03`).
    pub fn encode_query_anc_v2_rfcomm(&self) -> Result<Vec<u8>, ProtocolError> {
        Self::build_frame(0x40, constants::GAIA_CMD_ANC_V2_GET_CURRENT_MODE, &[])
    }

    /// Encode Pudding RFCOMM ANC V2 mode write (`FF 04 00 01 00 1D 40 04 <mode>`).
    pub fn encode_set_anc_v2_rfcomm(&self, mode: AncMode) -> Result<Vec<u8>, ProtocolError> {
        let v2 = match mode {
            AncMode::Off => AncV2Mode::Off,
            AncMode::AncOn => AncV2Mode::AncOn,
            AncMode::Transparency => AncV2Mode::Transparency,
            AncMode::WindReduction => AncV2Mode::WindReduction,
        };
        Self::build_frame(
            0x40,
            constants::GAIA_CMD_ANC_V2_SET_CURRENT_MODE,
            &[v2.to_wire_byte()],
        )
    }

    /// Encode Pudding RFCOMM indicator LED read (`FF 04 00 00 00 1D 26 01`).
    pub fn encode_query_led_rfcomm(&self) -> Result<Vec<u8>, ProtocolError> {
        Self::build_frame(0x26, constants::GAIA_CMD_LED_GET, &[])
    }

    /// Encode Pudding RFCOMM indicator LED write (`FF 04 00 01 00 1D 26 02 <00|01>`).
    pub fn encode_set_led_rfcomm(&self, enabled: bool) -> Result<Vec<u8>, ProtocolError> {
        Self::build_frame(0x26, constants::GAIA_CMD_LED_SET, &[u8::from(enabled)])
    }

    /// Encode the ordered 3-step 10-band PEQ write sequence for Moondrop Pudding
    /// (`fw 3.5.6`, `PROTOCOL_VECTORS.md` §4.2):
    /// 1. `0A 03 3F` — activate Custom EQ slot (`0x3F`).
    /// 2. `0A 06 <74 bytes>` — write 10-band (`00..09`) shared-stereo PEQ curve.
    /// 3. `0A 05 00 09` — read back bands `0..=9` (74-byte `0B 05`) to verify.
    ///
    /// # Errors
    ///
    /// Returns [`ProtocolError`] if frame construction fails.
    pub fn encode_apply_peq_10_band(
        &self,
        profile: &PeqProfile,
    ) -> Result<Vec<Vec<u8>>, ProtocolError> {
        let activate = Self::build_frame(
            constants::GAIA_FEATURE_PEQ,
            constants::GAIA_CMD_PEQ_ACTIVATE_CUSTOM_SLOT,
            &[constants::ST2_RF_PEQ_CUSTOM_SLOT],
        )?;
        let payload = pack_peq_74_bytes(profile);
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
                constants::PUDDING_RF_PEQ_END_BAND,
            ],
        )?;
        Ok(vec![activate, write, readback])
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
                // Moondrop Edge (`fw 1.4.0`, over-ear headphones) returns 2 bytes (`00 VV`);
                // Space Travel 2 returns 4 bytes (`01 LL 02 RR`); Moondrop Pudding
                // (`fw 3.5.6`, Issue #2) returns 6 bytes (`01 LL 02 RR 03 CC`).
                match payload {
                    [single_tag, single_value] => {
                        if *single_tag != constants::ST2_RF_BATTERY_CHANNEL_SINGLE {
                            return Err(ProtocolError::UnknownWireValue {
                                field: field::ST2_RF_BATTERY_CHANNEL,
                                value: *single_tag,
                            });
                        }
                        let level = Self::battery_value(*single_value)?;
                        Ok(Some(ProtocolEvent::Battery(BatterySnapshot {
                            left: level,
                            right: level,
                            case: None,
                        })))
                    }
                    [left_tag, left_value, right_tag, right_value] => {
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
                    [left_tag, left_value, right_tag, right_value, case_tag, case_value] => {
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
                        if *case_tag != constants::GAIA_BATTERY_ID_CASE {
                            return Err(ProtocolError::UnknownWireValue {
                                field: field::ST2_RF_BATTERY_CHANNEL,
                                value: *case_tag,
                            });
                        }
                        Ok(Some(ProtocolEvent::Battery(BatterySnapshot {
                            left: Self::battery_value(*left_value)?,
                            right: Self::battery_value(*right_value)?,
                            // MIRAGE #16: preserve the two bud readings when the case
                            // returns FF. Never interpret this byte as a percentage.
                            case: Some(match *case_value {
                                constants::MIRAGE_RF_CASE_UNKNOWN => BudBattery::Unknown,
                                value => Self::battery_value(value)?,
                            }),
                        })))
                    }
                    _ => Err(ProtocolError::InvalidPayloadLength {
                        feature: *feature,
                        command: *command,
                        expected: 4,
                        actual: payload.len(),
                    }),
                }
            }
            (constants::ST2_RF_FEATURE_ANC_REPLY, constants::ST2_RF_CMD_ANC_READ) => {
                // Live Space Travel 2 fw 1.6.0 capture: `11 03 <mode> <type> 00 00`,
                // where `<mode>` is 0-based (`00`=Off, `01`=AncOn, `02`=Transparency,
                // `03`=WindReduction). Wrong-length payloads fail closed with
                // `InvalidPayloadLength`; unknown mode bytes fail closed with
                // `UnknownWireValue`.
                let [mode_byte, _mode_type, _reserved0, _reserved1] = payload else {
                    return Err(ProtocolError::InvalidPayloadLength {
                        feature: *feature,
                        command: *command,
                        expected: constants::ST2_RF_ANC_READ_PAYLOAD_LEN,
                        actual: payload.len(),
                    });
                };
                let mode = match *mode_byte {
                    constants::ST2_RF_ANC_GET_OFF => AncMode::Off,
                    constants::ST2_RF_ANC_GET_ON => AncMode::AncOn,
                    constants::ST2_RF_ANC_GET_TRANSPARENCY => AncMode::Transparency,
                    constants::ST2_RF_ANC_GET_WIND => AncMode::WindReduction,
                    other => {
                        return Err(ProtocolError::UnknownWireValue {
                            field: field::ST2_RF_ANC_GET_MODE,
                            value: other,
                        });
                    }
                };
                Ok(Some(ProtocolEvent::AncMode(mode)))
            }
            (
                constants::ST2_RF_FEATURE_ANC_REPLY,
                constants::ST2_RF_CMD_ANC_CYCLE_READ | constants::ST2_RF_CMD_ANC_CYCLE_WRITE,
            ) => {
                // Live Space Travel 2 fw 1.6.0 capture:
                // `11 29 01 <anc_on> <anc_off> <transparency> 00` /
                // `11 2A 01 <anc_on> <anc_off> <transparency> 00`.
                let [enabled_b, anc_on_b, anc_off_b, transparency_b, _reserved] = payload else {
                    return Err(ProtocolError::InvalidPayloadLength {
                        feature: *feature,
                        command: *command,
                        expected: constants::ST2_RF_ANC_CYCLE_PAYLOAD_LEN,
                        actual: payload.len(),
                    });
                };
                let decode_bool = |byte: u8| -> Result<bool, ProtocolError> {
                    match byte {
                        0x00 => Ok(false),
                        0x01 => Ok(true),
                        other => Err(ProtocolError::UnknownWireValue {
                            field: field::ST2_RF_ANC_CYCLE_VALUE,
                            value: other,
                        }),
                    }
                };
                Ok(Some(ProtocolEvent::AncCycleMask(AncCycleMask {
                    enabled: decode_bool(*enabled_b)?,
                    anc_on: decode_bool(*anc_on_b)?,
                    anc_off: decode_bool(*anc_off_b)?,
                    transparency: decode_bool(*transparency_b)?,
                })))
            }
            (
                constants::ST2_RF_FEATURE_PROMPT_TONES_REPLY,
                constants::ST2_RF_CMD_PROMPT_TONES_READ,
            ) => {
                // Live Space Travel 2 fw 1.6.0 capture: `1D 01 <enabled> <level> <lang>`.
                let [enabled_b, level, language] = payload else {
                    return Err(ProtocolError::InvalidPayloadLength {
                        feature: *feature,
                        command: *command,
                        expected: constants::ST2_RF_PROMPT_TONES_READ_PAYLOAD_LEN,
                        actual: payload.len(),
                    });
                };
                let enabled = match *enabled_b {
                    0x00 => false,
                    0x01 => true,
                    other => {
                        return Err(ProtocolError::UnknownWireValue {
                            field: field::ST2_RF_PROMPT_TONES_ENABLED,
                            value: other,
                        });
                    }
                };
                Ok(Some(ProtocolEvent::PromptTones(PromptToneState {
                    enabled,
                    level: *level,
                    language: *language,
                })))
            }
            (
                constants::ST2_RF_FEATURE_PROMPT_TONES_REPLY,
                constants::ST2_RF_CMD_PROMPT_TONES_WRITE,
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
                        field: field::ST2_RF_PROMPT_TONES_STATUS,
                        value: *status,
                    });
                }
                Ok(Some(ProtocolEvent::Acknowledged))
            }
            (
                constants::ST2_RF_FEATURE_FIRMWARE_REPLY,
                constants::ST2_RF_CMD_SUBSCRIBE_NOTIFICATION,
            ) => {
                if !payload.is_empty() {
                    return Err(ProtocolError::InvalidPayloadLength {
                        feature: *feature,
                        command: *command,
                        expected: 0,
                        actual: payload.len(),
                    });
                }
                Ok(Some(ProtocolEvent::Acknowledged))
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
                if payload.len() != constants::PEQ_PAYLOAD_LEN
                    && payload.len() != constants::PEQ_10_PAYLOAD_LEN
                {
                    return Err(ProtocolError::InvalidPayloadLength {
                        feature: *feature,
                        command: *command,
                        expected: constants::PEQ_PAYLOAD_LEN,
                        actual: payload.len(),
                    });
                }
                Ok(Some(ProtocolEvent::PeqReadBack(payload.to_vec())))
            }
            // Pudding (`fw 3.5.6`, Issue #2) emits a `0B 06` ACK after `0A 06` PEQ writes.
            (constants::ST2_RF_FEATURE_PEQ_REPLY, constants::GAIA_CMD_PEQ_WRITE) => {
                Ok(Some(ProtocolEvent::Acknowledged))
            }
            // Pudding ANC V2 reply (`41 03` / `41 04 <mode>`).
            (
                0x41,
                constants::GAIA_CMD_ANC_V2_GET_CURRENT_MODE
                | constants::GAIA_CMD_ANC_V2_SET_CURRENT_MODE,
            ) => {
                let [mode_byte] = payload else {
                    return Err(ProtocolError::InvalidPayloadLength {
                        feature: *feature,
                        command: *command,
                        expected: 1,
                        actual: payload.len(),
                    });
                };
                let mode = AncV2Mode::from_wire_byte(*mode_byte)?.to_anc_mode();
                Ok(Some(ProtocolEvent::AncMode(mode)))
            }
            // Pudding indicator LED reply (`27 01` / `27 02`).
            (0x27, constants::GAIA_CMD_LED_GET | constants::GAIA_CMD_LED_SET) => {
                Ok(Some(ProtocolEvent::Acknowledged))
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
