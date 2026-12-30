//! Protocol constants transcribed from `PROTOCOL_VECTORS.md`.
//!
//! Only cells marked `[VERIFIED]`, `[VERIFIED_OPCODE]`, or `[VERIFIED_PREFIX]`
//! appear here as values. Cells marked `[VERIFY]` have no value at all: the
//! corresponding codec method returns
//! [`crate::ProtocolError::UnverifiedProtocolField`] with the exact field name
//! listed in [`field`].

/// Space Travel (Gen 1) model id — §1.1 `[VERIFIED]`.
pub const MODEL_ID_SPACE_TRAVEL_1: &str = "moondrop_space_travel_1";

/// Space Travel 2 model id — §1.2 `[VERIFIED]`.
pub const MODEL_ID_SPACE_TRAVEL_2: &str = "moondrop_space_travel_2";

/// Space Travel 2 Classic SPP/RFCOMM profile id — §1.4 `[VERIFIED]`.
///
/// This is an explicit profile selection for the same BT8932F hardware, not an
/// auto-detected fingerprint. Generic SPP discovery or an advertised name must
/// never select it.
pub const MODEL_ID_SPACE_TRAVEL_2_RFCOMM: &str = "moondrop_space_travel_2_rfcomm";

/// Golden Ages 2 model id — §1.2 `[VERIFIED]`.
pub const MODEL_ID_GOLDEN_AGES_2: &str = "moondrop_golden_ages_2";

/// Moondrop Pudding (`MD-TWS-056`) model id — §1.5 `[VERIFIED]`.
pub const MODEL_ID_PUDDING: &str = "moondrop_pudding";

/// Moondrop Edge (over-ear ANC headphones, `fw 1.4.0`) model id — §1.6 `[VERIFIED]`.
pub const MODEL_ID_EDGE: &str = "moondrop_edge";

/// Moondrop EVO 2 (wireless IEM earhook adapter, `fw 1.2.0`) model id — §1.7 `[VERIFIED]`.
pub const MODEL_ID_EVO_2: &str = "moondrop_evo_2";

/// Bluetrum `9ECA0000` full GATT service & characteristic UUIDs — §1.2 `[VERIFIED]`.
pub const ECA_SERVICE_UUID: &str = "9eca0000-7f3a-4f32-9a38-a91b2c6e0100";
pub const ECA_COMMAND_CHAR_UUID: &str = "9eca0001-7f3a-4f32-9a38-a91b2c6e0100";
pub const ECA_RESPONSE_CHAR_UUID: &str = "9eca0002-7f3a-4f32-9a38-a91b2c6e0100";
pub const ECA_NOTIFICATION_CHAR_UUID: &str = "9eca0003-7f3a-4f32-9a38-a91b2c6e0100";
pub const ECA_CAPABILITY_CHAR_UUID: &str = "9eca0004-7f3a-4f32-9a38-a91b2c6e0100";
pub const ECA_FW_INFO_CHAR_UUID: &str = "9eca0005-7f3a-4f32-9a38-a91b2c6e0100";

/// Qualcomm GAIA over BLE GATT UUIDs — §1.3 `[VERIFIED]`.
pub const GAIA_BLE_SERVICE_UUID: &str = "00001100-d102-11e1-9b23-00025b00a5a5";
pub const GAIA_BLE_COMMAND_CHAR_UUID: &str = "00001101-d102-11e1-9b23-00025b00a5a5";
pub const GAIA_BLE_RESPONSE_CHAR_UUID: &str = "00001102-d102-11e1-9b23-00025b00a5a5";
pub const GAIA_BLE_DATA_CHAR_UUID: &str = "00001103-d102-11e1-9b23-00025b00a5a5";

/// Classic Bluetooth RFCOMM channel for the Gen-1 SPP service — §1.1 `[VERIFIED]`.
pub const RFCOMM_CHANNEL: u8 = 16;

/// Classic Bluetooth RFCOMM server channel for Space Travel 2 Classic SPP — §1.4 `[VERIFIED]`.
pub const ST2_RF_CHANNEL: u8 = 1;

/// Bluetooth Serial Port Profile service UUID — §1.1 `[VERIFIED]`.
pub const SPP_SERVICE_UUID: &str = "00001101-0000-1000-8000-00805F9B34FB";

/// Negotiated MTU in bytes — §1.1 `[VERIFIED]`.
pub const NEGOTIATED_MTU: u16 = 990;

/// Qualcomm / Moondrop GAIA vendor id — §1.1 and §2.1 `[VERIFIED]`.
pub const GAIA_VENDOR_ID: u8 = 0x1D;

/// Standard Client Characteristic Configuration Descriptor — §1.2 `[VERIFIED]`.
pub const CCCD_UUID: &str = "00002902-0000-1000-8000-00805F9B34FB";

/// CCCD notify-enable value — §1.2 `[VERIFIED]` (`0x01, 0x00`).
pub const CCCD_NOTIFY_ENABLE: [u8; 2] = [0x01, 0x00]; // verified-vector: CCCD notify-enable bytes

/// Bluetrum `9ECA0000` GATT service UUID prefix — §1.2 `[VERIFIED_PREFIX]`.
pub const MOONDROP_SERVICE_PREFIX: &str = "9ECA0000";

/// `9ECA0000` prefix bytes — §1.2 `[VERIFIED_PREFIX]`.
pub const MOONDROP_SERVICE_PREFIX_BYTES: [u8; 4] = [0x9E, 0xCA, 0x00, 0x00]; // verified-vector: 9ECA0000 service prefix bytes

/// GAIA start-of-frame byte — §2.1 `[VERIFIED]`.
pub const GAIA_SOF: u8 = 0xFF;

/// GAIA V4 (RFCOMM) protocol version byte — §2.1 `[VERIFIED]`.
pub const GAIA_PROTOCOL_VER_V4: u8 = 0x04;

/// GAIA V3 protocol version byte — §2.1 `[VERIFIED]`.
pub const GAIA_PROTOCOL_VER_V3: u8 = 0x03;

/// GAIA RX prefix byte — §2.1 `[VERIFIED]`.
pub const GAIA_RX_PREFIX: u8 = 0x00;

// Byte offsets are read directly from the §2.1 frame envelopes (`[VERIFIED]`).
pub const GAIA_TX_SOF_OFFSET: usize = 0;
pub const GAIA_TX_PROTOCOL_VER_OFFSET: usize = 1;
pub const GAIA_TX_FLAGS_TYPE_OFFSET: usize = 2;
pub const GAIA_TX_SEQ_OFFSET: usize = 3;
pub const GAIA_TX_PAYLOAD_LEN_OFFSET: usize = 4;
pub const GAIA_TX_VENDOR_ID_OFFSET: usize = 6;
pub const GAIA_TX_FEATURE_ID_OFFSET: usize = 7;
pub const GAIA_TX_COMMAND_ID_OFFSET: usize = 8;
pub const GAIA_TX_HEADER_LEN: usize = 9;

pub const GAIA_RX_PREFIX_OFFSET: usize = 0;
pub const GAIA_RX_VENDOR_ID_OFFSET: usize = 1;
pub const GAIA_RX_FEATURE_ID_OFFSET: usize = 2;
pub const GAIA_RX_CMD_STATUS_OFFSET: usize = 3;
pub const GAIA_RX_HEADER_LEN: usize = 4;

/// PEQ feature id — §4.1 `[VERIFIED OPCODE]` prefix of `0A 03` / `0A 06` / `0A 05`.
pub const GAIA_FEATURE_PEQ: u8 = 0x0A;

/// Activate Custom EQ slot — §4.1 Step 1 `[VERIFIED OPCODE]`.
pub const GAIA_CMD_PEQ_ACTIVATE_CUSTOM_SLOT: u8 = 0x03;

/// Write 39-byte PEQ block (firmware returns no ACK) — §4.1 Step 2 `[VERIFIED OPCODE & LENGTH]`.
pub const GAIA_CMD_PEQ_WRITE: u8 = 0x06;

/// Read back the 39-byte PEQ block — §4.1 Step 3 `[VERIFIED OPCODE]`.
pub const GAIA_CMD_PEQ_READ: u8 = 0x05;

/// PEQ wire block length (5-band) — §4.1/§4.2 `[VERIFIED OPCODE & LENGTH]`.
pub const PEQ_PAYLOAD_LEN: usize = 39;

/// Hardware band count encoded by the 39-byte layout — §4.2.
pub const PEQ_BAND_COUNT: u8 = 5;

/// PEQ wire block length (10-band, Pudding `fw 3.5.6`) — §4.2 `[VERIFIED]`.
pub const PEQ_10_PAYLOAD_LEN: usize = 74;

/// Hardware band count encoded by the 74-byte layout (Pudding `fw 3.5.6`) — §4.2 `[VERIFIED]`.
pub const PEQ_10_BAND_COUNT: u8 = 10;

/// Bytes per packed band — §4.2 (`FILTER_TYPE` 1 + `FREQ_HZ` 2 + `GAIN_DB` 2 + `Q_FACTOR` 2).
pub const PEQ_BAND_BYTES: usize = 7;

/// Header / band-count / preamp prefix bytes — §4.2.
pub const PEQ_BLOCK_HEADER_LEN: usize = 4;

/// Space Travel 2 / Golden Ages 2 ANC wire bytes — §3.2 `[VERIFIED]`.
pub const ST2_ANC_OFF: u8 = 0x01;
pub const ST2_ANC_ON: u8 = 0x02;
pub const ST2_ANC_WIND_REDUCTION: u8 = 0x03;
pub const ST2_ANC_TRANSPARENCY: u8 = 0x04;

/// Space Travel 2 / Golden Ages 2 gain wire bytes (Milestone 0 task brief:
/// `0x00 = High`, `0x01 = Medium`, `0x02 = Low`; §3.3 keeps the hardware
/// capture cell open for confirmation).
pub const ST2_GAIN_HIGH: u8 = 0x00;
pub const ST2_GAIN_MEDIUM: u8 = 0x01;
pub const ST2_GAIN_LOW: u8 = 0x02;

// ---------------------------------------------------------------------------
// Space Travel 2 Classic SPP/RFCOMM 0x1D vendor framing — §2A.
// Only values observed in the supplied firmware-1.6.0 capture appear here.
// ---------------------------------------------------------------------------

/// ST2 RFCOMM vendor-frame SOF — §2A.1 `[VERIFIED]`.
pub const ST2_RF_SOF: u8 = 0xFF;

/// ST2 RFCOMM protocol-version byte — §2A.1 `[VERIFIED]`.
pub const ST2_RF_PROTOCOL_VER: u8 = 0x04;

/// ST2 RFCOMM flags byte; only `0x00` was observed — §2A.1 `[VERIFIED]`.
pub const ST2_RF_FLAGS: u8 = 0x00;

/// ST2 RFCOMM vendor id — §2A.1 `[VERIFIED]`.
pub const ST2_RF_VENDOR_ID: u8 = 0x1D;

/// ST2 RFCOMM fixed header length — §2A.1 `[VERIFIED]`.
pub const ST2_RF_HEADER_LEN: usize = 8;

/// ST2 RFCOMM `FLAGS / TYPE` offset — §2A.1 `[VERIFIED]`.
pub const ST2_RF_FLAGS_OFFSET: usize = 2;

/// ST2 RFCOMM little-endian payload-length offset — §2A.1 `[VERIFIED]`.
pub const ST2_RF_PAYLOAD_LEN_OFFSET: usize = 3;

/// ST2 RFCOMM vendor-id offset — §2A.1 `[VERIFIED]`.
pub const ST2_RF_VENDOR_ID_OFFSET: usize = 5;

/// ST2 RFCOMM feature-id offset — §2A.1 `[VERIFIED]`.
pub const ST2_RF_FEATURE_ID_OFFSET: usize = 6;

/// ST2 RFCOMM command-id offset — §2A.1 `[VERIFIED]`.
pub const ST2_RF_COMMAND_ID_OFFSET: usize = 7;

/// Space Travel 2 RFCOMM Custom PEQ preset slot index (`0A 03 3F`) — §2A.3 `[VERIFIED]`.
pub const ST2_RF_PEQ_CUSTOM_SLOT: u8 = 0x3F;

/// Space Travel 2 RFCOMM PEQ start band index (`0`) — §4.2 `[VERIFIED]`.
pub const ST2_RF_PEQ_START_BAND: u8 = 0x00;

/// Space Travel 2 RFCOMM PEQ end band index (`4`, i.e. 5 bands) — §4.2 `[VERIFIED]`.
pub const ST2_RF_PEQ_END_BAND: u8 = 0x04;

/// Pudding RFCOMM PEQ end band index (`9`, i.e. 10 bands) — §4.2 `[VERIFIED]`.
pub const PUDDING_RF_PEQ_END_BAND: u8 = 0x09;

/// Space Travel 2 RFCOMM PEQ filter type byte for Peaking (`0x00`) — §4.2 `[VERIFIED]`.
pub const ST2_RF_PEQ_FILTER_PEAKING: u8 = 0x00;

/// Space Travel 2 RFCOMM PEQ reply feature (`0x0A + 1`) — §2A.3 `[VERIFIED]`.
pub const ST2_RF_FEATURE_PEQ_REPLY: u8 = 0x0B;

/// PEQ gain fixed-point scale: 60 units per dB (`1/60 dB` per LSB, `i16 BE`) — §4.2 `[VERIFIED]`.
pub const PEQ_GAIN_SCALE_PER_DB: f32 = 60.0;

/// PEQ Q-factor fixed-point scale: `Q4.12` (`4096` per 1.0 Q, `u16 BE`) — §4.2 `[VERIFIED]`.
pub const PEQ_Q_SCALE: f32 = 4096.0;

/// Largest payload length accepted by the verified command decoders — §2A.2.
///
/// Covers both the 39-byte (`0x27`) 5-band and 74-byte (`0x4A`) 10-band
/// verified `0B 05` PEQ read-back replies.
pub const ST2_RF_MAX_VERIFIED_PAYLOAD_LEN: usize = PEQ_10_PAYLOAD_LEN;

/// Battery query feature — §2A.3 `[VERIFIED]`.
pub const ST2_RF_FEATURE_BATTERY_QUERY: u8 = 0x1A;

/// Battery reply feature (`query feature + 1`) — §2A.3 `[VERIFIED]`.
pub const ST2_RF_FEATURE_BATTERY_REPLY: u8 = 0x1B;

/// Battery read command — §2A.3 `[VERIFIED]`.
pub const ST2_RF_CMD_BATTERY_READ: u8 = 0x01;

/// Battery channel tag for the left bud — §2A.3 `[VERIFIED]`.
pub const ST2_RF_BATTERY_CHANNEL_SINGLE: u8 = 0x00;
pub const ST2_RF_BATTERY_CHANNEL_LEFT: u8 = 0x01;

/// Battery channel tag for the right bud — §2A.3 `[VERIFIED]`.
pub const ST2_RF_BATTERY_CHANNEL_RIGHT: u8 = 0x02;

/// Battery byte meaning "reading unavailable" — §2A.3 `[VERIFIED]`.
pub const ST2_RF_BATTERY_UNKNOWN: u8 = 0x00;

/// MIRAGE fw 3.5.2 (#16): non-percentage in the tagged case slot only.
pub const MIRAGE_RF_CASE_UNKNOWN: u8 = 0xFF;

/// Highest battery byte that is a valid percentage — §2A.3 `[VERIFIED]`.
pub const ST2_RF_BATTERY_MAX_PERCENT: u8 = 100;

/// ANC feature — §2A.3 `[VERIFIED]`.
pub const ST2_RF_FEATURE_ANC: u8 = 0x10;

/// ANC reply feature (`ST2_RF_FEATURE_ANC + 1`) — §2A.3 `[VERIFIED]`.
pub const ST2_RF_FEATURE_ANC_REPLY: u8 = 0x11;

/// ANC read command (`10 03` -> `11 03 <mode> <type> 00 00`) — §2A.3 `[VERIFIED]`.
pub const ST2_RF_CMD_ANC_READ: u8 = 0x03;

/// ANC set command — §2A.3 `[VERIFIED]`.
pub const ST2_RF_CMD_ANC_SET: u8 = 0x04;

/// ANC button cycle mask read command (`10 29` -> `11 29 <5B>`) — §2A.3 `[VERIFIED]`.
pub const ST2_RF_CMD_ANC_CYCLE_READ: u8 = 0x29;

/// ANC button cycle mask write command (`10 2A <5B>` -> `11 2A <5B>`) — §2A.3 `[VERIFIED]`.
pub const ST2_RF_CMD_ANC_CYCLE_WRITE: u8 = 0x2A;

/// ANC button cycle mask verified payload length (`[enabled, anc_on, anc_off, transparency, 00]`) — §2A.3 `[VERIFIED]`.
pub const ST2_RF_ANC_CYCLE_PAYLOAD_LEN: usize = 5;

/// ANC button cycle mask byte 0 (`0x01` = cycle enabled) — §2A.3 `[VERIFIED]`.
pub const ST2_RF_ANC_CYCLE_ENABLED: u8 = 0x01;

/// ANC button cycle mask trailing reserved byte (`0x00`) — §2A.3 `[VERIFIED]`.
pub const ST2_RF_ANC_CYCLE_RESERVED: u8 = 0x00;

/// ANC read-back (`11 03`) verified payload length — §2A.3 `[VERIFIED]`.
pub const ST2_RF_ANC_READ_PAYLOAD_LEN: usize = 4;

/// ANC read-back (`11 03`) 0-based mode wire bytes — §2A.3 `[VERIFIED]`.
pub const ST2_RF_ANC_GET_OFF: u8 = 0x00;
pub const ST2_RF_ANC_GET_ON: u8 = 0x01;
pub const ST2_RF_ANC_GET_TRANSPARENCY: u8 = 0x02;
pub const ST2_RF_ANC_GET_WIND: u8 = 0x03;

/// ANC `Off` wire byte on the RFCOMM path — §2A.3 `[VERIFIED]`.
pub const ST2_RF_ANC_OFF: u8 = 0x01;

/// ANC `AncOn` wire byte on the RFCOMM path — §2A.3 `[VERIFIED]`.
pub const ST2_RF_ANC_ON: u8 = 0x02;

/// ANC `Transparency` wire byte on the RFCOMM path — §2A.3 `[VERIFIED]`.
pub const ST2_RF_ANC_TRANSPARENCY: u8 = 0x04;

/// Gain request feature — §2A.3 `[VERIFIED]`.
pub const ST2_RF_FEATURE_GAIN_REQUEST: u8 = 0x1E;

/// Gain reply / status feature (`request feature + 1`) — §2A.3 `[VERIFIED]`.
pub const ST2_RF_FEATURE_GAIN_REPLY: u8 = 0x1F;

/// Gain read command — §2A.3 `[VERIFIED]`.
pub const ST2_RF_CMD_GAIN_READ: u8 = 0x01;

/// Gain write command — §2A.3 `[VERIFIED]`.
pub const ST2_RF_CMD_GAIN_WRITE: u8 = 0x02;

/// Successful gain-write status byte — §2A.3 `[VERIFIED]`.
pub const ST2_RF_STATUS_OK: u8 = 0x00;

/// Firmware query feature — §2A.3 `[VERIFIED]`.
pub const ST2_RF_FEATURE_FIRMWARE_QUERY: u8 = 0x00;

/// Firmware query command — §2A.3 `[VERIFIED]`.
pub const ST2_RF_CMD_FIRMWARE_QUERY: u8 = 0x05;

/// Firmware reply feature (`query feature + 1`) — §2A.3 `[VERIFIED]`.
pub const ST2_RF_FEATURE_FIRMWARE_REPLY: u8 = 0x01;

/// Firmware reply command — §2A.3 `[VERIFIED]`.
pub const ST2_RF_CMD_FIRMWARE_REPLY: u8 = 0x05;

/// GAIA push-notification subscription command (`00 07 <feature_id>` -> `01 07`) — §2A.3 `[VERIFIED]`.
pub const ST2_RF_CMD_SUBSCRIBE_NOTIFICATION: u8 = 0x07;

/// Hardware prompt tones request feature (`1C 01` / `1C 02`) — §2A.3 `[VERIFIED]`.
pub const ST2_RF_FEATURE_PROMPT_TONES_REQUEST: u8 = 0x1C;

/// Hardware prompt tones reply feature (`request feature + 1`, `1D 01` / `1D 02`) — §2A.3 `[VERIFIED]`.
pub const ST2_RF_FEATURE_PROMPT_TONES_REPLY: u8 = 0x1D;

/// Hardware prompt tones read command (`1C 01` -> `1D 01 <enabled> <level> <lang>`) — §2A.3 `[VERIFIED]`.
pub const ST2_RF_CMD_PROMPT_TONES_READ: u8 = 0x01;

/// Hardware prompt tones write command (`1C 02 <enabled> <level> <lang>` -> `1D 02 00`) — §2A.3 `[VERIFIED]`.
pub const ST2_RF_CMD_PROMPT_TONES_WRITE: u8 = 0x02;

/// Hardware prompt tones read-back (`1D 01`) verified payload length — §2A.3 `[VERIFIED]`.
pub const ST2_RF_PROMPT_TONES_READ_PAYLOAD_LEN: usize = 3;

/// Default prompt tones language byte (`0x00`) — §2A.3 `[VERIFIED]`.
pub const ST2_RF_PROMPT_TONES_DEFAULT_LANG: u8 = 0x00;

/// Stock EQ feature id — §2A.3 `[VERIFIED]` (`0A 03` writes).
pub const ST2_RF_FEATURE_EQ: u8 = 0x0A;

/// Stock EQ preset-selection command — §2A.3 `[VERIFIED]` (`0A 03` writes).
pub const ST2_RF_CMD_STOCK_EQ_PRESET: u8 = 0x03;

/// Stock EQ reply feature (`feature + 1`) — §2A.3 `[VERIFIED]` (`0B 03`).
pub const ST2_RF_FEATURE_EQ_REPLY: u8 = 0x0B;

/// Stock EQ same-feature echo command (`COMMAND_ID | 0x80`) — §2A.3
/// `[VERIFIED]` (`0A 81`).
pub const ST2_RF_CMD_STOCK_EQ_ECHO: u8 = 0x81;

/// Multipoint (dual-device) request feature — §2A.3 `[VERIFIED]` (`28 01` / `28 02`).
pub const ST2_RF_FEATURE_MULTIPOINT_REQUEST: u8 = 0x28;

/// Multipoint (dual-device) reply feature (`request feature + 1`) — §2A.3 `[VERIFIED]` (`29 01` / `29 02`).
pub const ST2_RF_FEATURE_MULTIPOINT_REPLY: u8 = 0x29;

/// Multipoint read command (`28 01` -> `29 01 <00|01>`) — §2A.3 `[VERIFIED]`.
pub const ST2_RF_CMD_MULTIPOINT_READ: u8 = 0x01;

/// Multipoint write command (`28 02 <00|01>` -> `29 02 00`) — §2A.3 `[VERIFIED]`.
pub const ST2_RF_CMD_MULTIPOINT_WRITE: u8 = 0x02;

/// Multipoint disabled wire byte — §2A.3 `[VERIFIED]`.
pub const ST2_RF_MULTIPOINT_OFF: u8 = 0x00;

/// Multipoint enabled wire byte — §2A.3 `[VERIFIED]`.
pub const ST2_RF_MULTIPOINT_ON: u8 = 0x01;

/// Bluetrum BLE frame minimum length: `MAGIC VER TYPE CMD SEQ LEN` — §3.1 `[VERIFIED]`.
pub const ECA_MIN_FRAME_LEN: usize = 6;

/// Bluetrum `9ECA0000` fixed frame magic (`0xA5`) and version (`0x01`) — §3.1 `[VERIFIED]`.
pub const ECA_FRAME_MAGIC: u8 = 0xA5;
pub const ECA_FRAME_VERSION: u8 = 0x01;
pub const ECA_FRAME_HEADER: [u8; 2] = [0xA5, 0x01]; // verified-vector: 9ECA0000 frame header
pub const ECA_MAX_PAYLOAD_LEN: usize = 14;
pub const ECA_FRAME_TYPE_COMMAND: u8 = 1;
pub const ECA_FRAME_TYPE_RESPONSE: u8 = 2;
pub const ECA_FRAME_TYPE_NOTIFICATION: u8 = 3;

/// Bluetrum `9ECA0000` verified command IDs — §3.1 `[VERIFIED]`.
pub const ECA_CMD_GET_AUDIO_SOURCE: u8 = 1;
pub const ECA_CMD_SET_AUDIO_SOURCE: u8 = 2;
pub const ECA_CMD_GET_CAPABILITY: u8 = 3;
pub const ECA_CMD_GET_FW_VERSION: u8 = 4;
pub const ECA_CMD_GET_DEVICE_VOLUME: u8 = 5;
pub const ECA_CMD_SET_DEVICE_VOLUME: u8 = 6;
pub const ECA_CMD_GET_PRESET_EQ: u8 = 7;
pub const ECA_CMD_SET_PRESET_EQ: u8 = 8;
pub const ECA_CMD_GET_PEQ_CONFIG: u8 = 9;
pub const ECA_CMD_SET_PEQ_PREGAIN: u8 = 10;
pub const ECA_CMD_GET_PEQ_POINT: u8 = 11;
pub const ECA_CMD_SET_PEQ_POINT: u8 = 12;
pub const ECA_CMD_COMMIT_PEQ: u8 = 13;
pub const ECA_CMD_GET_MIC_GAIN: u8 = 14;
pub const ECA_CMD_SET_MIC_GAIN: u8 = 15;
pub const ECA_CMD_PING: u8 = 127;

// ---------------------------------------------------------------------------
// Qualcomm GAIA V3/V4 Core PDU constants — §2B `[VERIFIED]`.
// ---------------------------------------------------------------------------

/// GAIA V3/V4 16-bit big-endian Qualcomm vendor id (`0x001D`) — §2B.1 `[VERIFIED]`.
pub const GAIA_VENDOR_ID_U16: u16 = 0x001D;
pub const GAIA_V3_HEADER_LEN: usize = 4;

/// GAIA V3/V4 PDU type bits (`(type << 7)` inside `commandValue`) — §2B.1 `[VERIFIED]`.
pub const GAIA_PDU_TYPE_COMMAND: u8 = 0;
pub const GAIA_PDU_TYPE_NOTIFICATION: u8 = 1;
pub const GAIA_PDU_TYPE_RESPONSE: u8 = 2;
pub const GAIA_PDU_TYPE_ERROR: u8 = 3;

/// GAIA V3/V4 feature IDs — §2B.2 `[VERIFIED]`.
pub const GAIA_FEAT_BASIC: u8 = 0x00;
pub const GAIA_FEAT_ANC_V1: u8 = 0x02;
pub const GAIA_FEAT_PEQ: u8 = 0x05;
pub const GAIA_FEAT_AUDIO_CURATION: u8 = 0x08;
pub const GAIA_FEAT_BATTERY: u8 = 0x0D;
pub const GAIA_FEAT_PROMPT_TONES: u8 = 0x0E;
pub const GAIA_FEAT_GAIN: u8 = 0x0F;
pub const GAIA_FEAT_LED: u8 = 0x13;
pub const GAIA_FEAT_MULTIPOINT: u8 = 0x14;
pub const GAIA_FEAT_ANC_V2: u8 = 0x20;

/// GAIA V3/V4 command IDs — §2B.2 `[VERIFIED]`.
pub const GAIA_CMD_BASIC_GET_SUPPORTED_FEATURES: u8 = 1;
pub const GAIA_CMD_BASIC_GET_FIRMWARE_VERSION: u8 = 5;
pub const GAIA_CMD_ANC_V1_GET_STATE: u8 = 1;
pub const GAIA_CMD_ANC_V1_SET_STATE: u8 = 2;
pub const GAIA_CMD_AC_GET_CURRENT_MODE: u8 = 3;
pub const GAIA_CMD_AC_SET_MODE: u8 = 4;
pub const GAIA_CMD_ANC_V2_GET_CURRENT_MODE: u8 = 3;
pub const GAIA_CMD_ANC_V2_SET_CURRENT_MODE: u8 = 4;
pub const GAIA_CMD_BATTERY_GET_LEVELS: u8 = 1;
pub const GAIA_CMD_GAIN_GET: u8 = 1;
pub const GAIA_CMD_GAIN_SET: u8 = 2;
pub const GAIA_CMD_LED_GET: u8 = 1;
pub const GAIA_CMD_LED_SET: u8 = 2;
pub const GAIA_CMD_MULTIPOINT_GET: u8 = 1;
pub const GAIA_CMD_MULTIPOINT_SET: u8 = 2;

/// GAIA battery component IDs — §2B.2 `[VERIFIED]`.
pub const GAIA_BATTERY_ID_LEFT: u8 = 1;
pub const GAIA_BATTERY_ID_RIGHT: u8 = 2;
pub const GAIA_BATTERY_ID_CASE: u8 = 3;

/// GAIA ANC V2 mode bytes (Pudding `MD-TWS-056`) — §2B.2 `[VERIFIED]`.
pub const GAIA_ANC_V2_OFF: u8 = 0;
pub const GAIA_ANC_V2_ON: u8 = 1;
pub const GAIA_ANC_V2_TRANSPARENCY: u8 = 2;
pub const GAIA_ANC_V2_WIND: u8 = 3;
pub const GAIA_ANC_V2_ADAPTIVE: u8 = 4;
pub const GAIA_ANC_V2_LIVE: u8 = 5;

/// Golden Ages 2 AudioCuration GET (0-based) mode bytes — §2B.2 `[VERIFIED]`.
pub const GA2_AC_GET_OFF: u8 = 0;
pub const GA2_AC_GET_ANC_ON: u8 = 1;
pub const GA2_AC_GET_TRANSPARENCY: u8 = 2;
pub const GA2_AC_GET_WIND: u8 = 3;

/// Exact field names from `PROTOCOL_VECTORS.md` used by
/// [`crate::ProtocolError::UnverifiedProtocolField`].
///
/// Every string names a documented field from §1/§2A/§3.1/§4.2, a §2.2/§3.3
/// column header, or a §5 vector title. The §2A names are qualified for the
/// Classic SPP/RFCOMM path.
pub mod field {
    // §1 Transport & service discovery fingerprints.
    pub const GAIA_RFCOMM_UUID: &str = "Qualcomm GAIA RFCOMM UUID";
    pub const PRIMARY_GATT_SERVICE_UUID: &str = "Primary GATT Service UUID";
    pub const TX_CHARACTERISTIC_UUID: &str = "TX Characteristic UUID (Write / WriteNoResp)";
    pub const RX_CHARACTERISTIC_UUID: &str = "RX Characteristic UUID (Notify)";
    pub const GAIA_BLE_SERVICE_UUID: &str = "GAIA BLE Service UUID";
    pub const GAIA_COMMAND_CHARACTERISTIC_UUID: &str = "GAIA Command Characteristic (Write)";
    pub const GAIA_RESPONSE_CHARACTERISTIC_UUID: &str = "GAIA Response Characteristic (Notify)";

    // §2.1 GAIA frame envelope.
    pub const FLAGS_TYPE: &str = "FLAGS / TYPE";
    pub const SEQ: &str = "SEQ";
    pub const PAYLOAD_LEN: &str = "PAYLOAD_LEN";
    pub const PAYLOAD: &str = "PAYLOAD";

    // §2.2 GAIA feature / command table columns.
    pub const FEATURE_ID: &str = "featureId";
    pub const COMMAND_ID: &str = "commandId";
    pub const TX_PAYLOAD: &str = "TX Payload";
    pub const RX_PAYLOAD_RULES: &str = "RX Payload & Sentinel Rules";

    // §3.1 Bluetrum frame.
    pub const HEADER: &str = "HEADER";
    pub const CMD_ID: &str = "CMD_ID";
    pub const LEN: &str = "LEN";
    pub const CHECKSUM: &str = "CHECKSUM";

    // §3.3 Bluetrum command / telemetry columns.
    pub const ECA_COMMAND_ID: &str = "Command ID";

    // §4.2 PEQ 39-byte layout.
    pub const PEQ_HEADER: &str = "HEADER / BAND_COUNT / PREAMP";
    pub const PEQ_FILTER_TYPE: &str = "BAND[i].FILTER_TYPE";
    pub const PEQ_FREQ_HZ: &str = "BAND[i].FREQ_HZ";
    pub const PEQ_GAIN_DB: &str = "BAND[i].GAIN_DB";
    pub const PEQ_Q_FACTOR: &str = "BAND[i].Q_FACTOR";

    /// §4.1 / Vector 3 `[VERIFY_PAYLOAD_PACKING]`.
    pub const PEQ_PACKING: &str = "39-Byte PEQ Payload";

    /// §4.1 Step 1 `[VERIFY PAYLOAD BYTES]` — the custom-slot index payload.
    pub const PEQ_SLOT_PAYLOAD: &str = "PAYLOAD BYTES";

    // §5 golden vectors.
    pub const VECTOR_1_BATTERY: &str = "Vector 1: Battery Query & \"In Case\" Single-Bud State";
    pub const VECTOR_2_ANC_ENVELOPE: &str = "Vector 2: Switch ANC to Transparency";
    pub const VECTOR_4_TOUCH_REMAP: &str = "Vector 4: Asymmetric Touch Remap";

    // §2A Space Travel 2 Classic SPP/RFCOMM.
    /// §2A.1 `FLAGS / TYPE` — only `0x00` observed.
    pub const ST2_RF_FLAGS: &str = "FLAGS / TYPE (ST2 RFCOMM)";
    /// §2A.1 `PAYLOAD_LEN` — observed `0`, `1`, `2`, `3`, `4`, `5`, `21`, `29`;
    /// verified decoders accept `0..=5` only.
    pub const ST2_RF_PAYLOAD_LEN: &str = "PAYLOAD_LEN (ST2 RFCOMM)";
    /// §2A.3 `WindReduction` wire byte — not observed on the RFCOMM path.
    pub const ST2_RF_ANC_WIND: &str = "ANC wire byte 0x03 (ST2 RFCOMM)";
    /// §2A.3 ANC read-back (`11 03`) mode byte — field name for `UnknownWireValue`.
    pub const ST2_RF_ANC_GET_MODE: &str = "ANC read-back mode (ST2 RFCOMM)";
    /// §2A.3 `Set Game Mode` — not observed on the RFCOMM path.
    pub const ST2_RF_GAME_MODE: &str = "Set Game Mode (ST2 RFCOMM)";
    /// §2A.1 `SOF` — field name for `UnknownWireValue`.
    pub const ST2_RF_SOF: &str = "SOF (ST2 RFCOMM)";
    /// §2A.1 `PROTOCOL_VER` — field name for `UnknownWireValue`.
    pub const ST2_RF_PROTOCOL_VER: &str = "PROTOCOL_VER (ST2 RFCOMM)";
    /// §2A.1 `VENDOR_ID` — field name for `UnknownWireValue`.
    pub const ST2_RF_VENDOR_ID: &str = "VENDOR_ID (ST2 RFCOMM)";
    /// §2A.3 battery channel tag — field name for `UnknownWireValue`.
    pub const ST2_RF_BATTERY_CHANNEL: &str = "Battery channel tag (ST2 RFCOMM)";
    /// §2A.3 battery percentage — field name for `UnknownWireValue`.
    pub const ST2_RF_BATTERY_PERCENT: &str = "Battery percentage (ST2 RFCOMM)";
    /// §2A.3 gain-write status byte — field name for `UnknownWireValue`.
    pub const ST2_RF_STATUS: &str = "Gain status byte (ST2 RFCOMM)";
    /// §2A.3 `Read Gain Level` reply bytes `00` / `02` — never observed on the
    /// `1F 01` read-back (both captured replies carry `01`), so the codec fails
    /// closed rather than assuming the `1E 02` write mapping reads back.
    pub const ST2_RF_GAIN_READBACK: &str = "Gain read-back value (ST2 RFCOMM)";
    /// §2A.3 stock EQ preset selection — observed `0A 03` / `0B 03` / `0A 81`
    /// frames; the codec does not expose the operation yet.
    pub const ST2_RF_STOCK_EQ: &str = "Stock EQ preset selection (ST2 RFCOMM)";
    /// §2A.3 multipoint state byte — field name for `UnknownWireValue`.
    pub const ST2_RF_MULTIPOINT_VALUE: &str = "Multipoint state byte (ST2 RFCOMM)";
    /// §2A.3 multipoint operation — unverified on non-RFCOMM profiles.
    pub const ST2_RF_MULTIPOINT: &str = "Multipoint toggle";
    /// §2A.3 ANC button cycle mask boolean byte (`0..=1`) — field name for `UnknownWireValue`.
    pub const ST2_RF_ANC_CYCLE_VALUE: &str = "ANC button cycle byte (ST2 RFCOMM)";
    /// §2A.3 hardware prompt tones enabled byte (`0..=1`) — field name for `UnknownWireValue`.
    pub const ST2_RF_PROMPT_TONES_ENABLED: &str = "Prompt tones enabled byte (ST2 RFCOMM)";
    /// §2A.3 hardware prompt tones write status byte — field name for `UnknownWireValue`.
    pub const ST2_RF_PROMPT_TONES_STATUS: &str = "Prompt tones status byte (ST2 RFCOMM)";
}
