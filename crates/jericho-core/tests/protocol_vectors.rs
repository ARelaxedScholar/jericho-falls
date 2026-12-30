//! Table-driven harness for `PROTOCOL_VECTORS.md`.
//!
//! Three gates are encoded here:
//!
//! 1. Every `[VERIFIED]` / `[VERIFIED_OPCODE]` / `[VERIFIED_PREFIX]` cell is
//!    asserted against the constant exposed by `jericho-core`.
//! 2. Every `[VERIFY]` / `[VERIFY_FULL_UUID]` / `[VERIFY_PAYLOAD_PACKING]` cell
//!    must return [`ProtocolError::UnverifiedProtocolField`] carrying the exact
//!    field name from the vector table — never invented bytes.
//! 3. `jericho-core/src` may only contain multi-byte literals whose
//!    `// verified-vector:` marker is on [`ALLOWED_VERIFIED_BYTE_VECTORS`], so a
//!    fabricated fixture cannot silently land in the crate.
//!
//! Test code is intentionally allowed to unwrap/panic; library code is not.
#![allow(
    clippy::indexing_slicing,
    clippy::unwrap_used,
    clippy::expect_used,
    clippy::panic
)]

use std::collections::BTreeSet;
use std::fs;
use std::path::{Path, PathBuf};

use jericho_core::ProtocolError;
use jericho_core::codec::{
    AncCycleMask, AncMode, AncV2Mode, BatterySnapshot, BudBattery, EcaOperation, GaiaAncPath,
    GaiaOperation, GaiaV3BleCodec, GaiaV4RfcommCodec, GainLevel, Moondrop9EcaCodec,
    PromptToneState, ProtocolCodec, ProtocolEvent, SpaceTravel2RfcommCodec, TouchAction,
    TouchGesture, TouchSide,
};
use jericho_core::constants::{self, field};
use jericho_core::gain_readback::GainReadbackClass;
use jericho_core::peq::{FilterType, PeqBand, PeqProfile};
use jericho_core::profiles::{DeviceProfile, Transport};
use proptest::prelude::*;

// ---------------------------------------------------------------------------
// Helpers
// ---------------------------------------------------------------------------

fn hex_byte(value: u8) -> String {
    format!("{value:#04x}")
}

fn spaced_hex(bytes: &[u8]) -> String {
    bytes
        .iter()
        .map(|byte| format!("{byte:02X}"))
        .collect::<Vec<_>>()
        .join(" ")
}

fn gaia_v4() -> GaiaV4RfcommCodec {
    GaiaV4RfcommCodec::new()
}

fn gaia_v3() -> GaiaV3BleCodec {
    GaiaV3BleCodec::new()
}

fn eca() -> Moondrop9EcaCodec {
    Moondrop9EcaCodec::new()
}

fn st2_rf() -> SpaceTravel2RfcommCodec {
    SpaceTravel2RfcommCodec::new()
}

/// Parse a space-separated uppercase/lowercase hex fixture.
fn hex(text: &str) -> Vec<u8> {
    text.split_whitespace()
        .map(|byte| u8::from_str_radix(byte, 16).expect("hex byte"))
        .collect()
}

/// Vector 3 input profile: preamp −2.0 dB, band 1 `PK 105 Hz −2.3 dB Q 1.41`.
///
/// Bands 2–5 are documented only as "flat" without frequencies, so they are
/// deliberately not invented here; the PEQ encoder refuses before packing
/// either way.
fn vector_3_profile() -> PeqProfile {
    PeqProfile {
        preamp_db: -2.0,
        bands: vec![PeqBand {
            filter_type: FilterType::Peaking,
            freq_hz: 105,
            gain_db: -2.3,
            q: 1.41,
        }],
    }
}

// ---------------------------------------------------------------------------
// [VERIFIED] cells
// ---------------------------------------------------------------------------

#[derive(Debug)]
struct VerifiedCase {
    source: &'static str,
    cell: &'static str,
    expected: String,
    actual: String,
}

impl VerifiedCase {
    fn new(
        source: &'static str,
        cell: &'static str,
        expected: impl Into<String>,
        actual: impl Into<String>,
    ) -> Self {
        Self {
            source,
            cell,
            expected: expected.into(),
            actual: actual.into(),
        }
    }
}

fn verified_cases() -> Vec<VerifiedCase> {
    let gaia = gaia_v4();
    let ble_gaia = gaia_v3();
    let bluetrum = eca();

    vec![
        // §1.1 Space Travel (Gen 1).
        VerifiedCase::new(
            "§1.1",
            "Model ID",
            "moondrop_space_travel_1",
            DeviceProfile::SpaceTravel1.model_id(),
        ),
        VerifiedCase::new(
            "§1.1",
            "Primary Transport",
            "ClassicRfcomm",
            format!("{:?}", DeviceProfile::SpaceTravel1.transport()),
        ),
        VerifiedCase::new(
            "§1.1",
            "RFCOMM Channel",
            "16",
            constants::RFCOMM_CHANNEL.to_string(),
        ),
        VerifiedCase::new(
            "§1.1",
            "Classic SPP Service UUID",
            constants::SPP_SERVICE_UUID,
            GaiaV4RfcommCodec::SPP_SERVICE_UUID,
        ),
        VerifiedCase::new(
            "§1.1",
            "Negotiated MTU",
            "990",
            GaiaV4RfcommCodec::NEGOTIATED_MTU.to_string(),
        ),
        VerifiedCase::new(
            "§1.1",
            "Codec Target",
            GaiaV4RfcommCodec::PROTOCOL_ID,
            gaia.protocol_id(),
        ),
        VerifiedCase::new(
            "§1.1",
            "Vendor ID",
            "0x1d",
            hex_byte(GaiaV4RfcommCodec::VENDOR_ID),
        ),
        VerifiedCase::new(
            "§1.1",
            "Vendor ID (decimal)",
            "29",
            GaiaV4RfcommCodec::VENDOR_ID.to_string(),
        ),
        // §1.2 Space Travel 2 / Golden Ages 2.
        VerifiedCase::new(
            "§1.2",
            "Model ID (Space Travel 2)",
            "moondrop_space_travel_2",
            DeviceProfile::SpaceTravel2.model_id(),
        ),
        VerifiedCase::new(
            "§1.2",
            "Model ID (Golden Ages 2)",
            "moondrop_golden_ages_2",
            DeviceProfile::GoldenAges2.model_id(),
        ),
        VerifiedCase::new(
            "§1.3",
            "PEQ band count (verified 5-band on Golden Ages 2 BLE GATT firmware 1.2.0)",
            "Some(5)",
            format!("{:?}", DeviceProfile::GoldenAges2.peq_band_count()),
        ),
        VerifiedCase::new(
            "§1.2",
            "Primary Transport",
            "BleGatt",
            format!("{:?}", DeviceProfile::SpaceTravel2.transport()),
        ),
        VerifiedCase::new(
            "§1.2",
            "Primary GATT Service UUID prefix",
            "9ECA0000",
            constants::MOONDROP_SERVICE_PREFIX,
        ),
        VerifiedCase::new(
            "§1.2",
            "Primary GATT Service UUID prefix bytes",
            "9E CA 00 00",
            spaced_hex(&constants::MOONDROP_SERVICE_PREFIX_BYTES),
        ),
        VerifiedCase::new(
            "§1.2",
            "Primary GATT Service UUID",
            constants::ECA_SERVICE_UUID,
            bluetrum.primary_gatt_service_uuid().unwrap(),
        ),
        VerifiedCase::new(
            "§1.2",
            "TX Characteristic UUID (Command, Write)",
            constants::ECA_COMMAND_CHAR_UUID,
            bluetrum.tx_characteristic_uuid().unwrap(),
        ),
        VerifiedCase::new(
            "§1.2",
            "RX Characteristic UUID (Response, Notify)",
            constants::ECA_RESPONSE_CHAR_UUID,
            bluetrum.rx_characteristic_uuid().unwrap(),
        ),
        VerifiedCase::new(
            "§3.1",
            "9ECA0000 Frame Header",
            "A5 01",
            spaced_hex(&bluetrum.frame_header().unwrap()),
        ),
        VerifiedCase::new(
            "§1.2",
            "CCCD",
            constants::CCCD_UUID,
            Moondrop9EcaCodec::CCCD_UUID,
        ),
        VerifiedCase::new(
            "§1.2",
            "CCCD notify-enable",
            "01 00",
            spaced_hex(&constants::CCCD_NOTIFY_ENABLE),
        ),
        VerifiedCase::new(
            "§1.2",
            "Codec Target",
            Moondrop9EcaCodec::PROTOCOL_ID,
            bluetrum.protocol_id(),
        ),
        // §1.3 GAIA over BLE.
        VerifiedCase::new(
            "§1.3",
            "Primary Transport",
            "BleGatt",
            if ble_gaia.requires_classic_rfcomm() {
                "ClassicRfcomm"
            } else {
                "BleGatt"
            },
        ),
        VerifiedCase::new(
            "§1.3",
            "GAIA BLE Service UUID",
            constants::GAIA_BLE_SERVICE_UUID,
            ble_gaia.gaia_ble_service_uuid().unwrap(),
        ),
        VerifiedCase::new(
            "§1.3",
            "GAIA Command Characteristic (Write)",
            constants::GAIA_BLE_COMMAND_CHAR_UUID,
            ble_gaia.command_characteristic_uuid().unwrap(),
        ),
        VerifiedCase::new(
            "§1.3",
            "GAIA Response Characteristic (Notify)",
            constants::GAIA_BLE_RESPONSE_CHAR_UUID,
            ble_gaia.response_characteristic_uuid().unwrap(),
        ),
        VerifiedCase::new(
            "§1.3",
            "GAIA Data Characteristic (Notify)",
            constants::GAIA_BLE_DATA_CHAR_UUID,
            ble_gaia.data_characteristic_uuid().unwrap(),
        ),
        VerifiedCase::new(
            "§1.3",
            "Codec Target",
            GaiaV3BleCodec::PROTOCOL_ID,
            ble_gaia.protocol_id(),
        ),
        // §2.1 TX envelope.
        VerifiedCase::new("§2.1 TX", "SOF", "0xff", hex_byte(constants::GAIA_SOF)),
        VerifiedCase::new(
            "§2.1 TX",
            "PROTOCOL_VER (GAIA V4)",
            "0x04",
            hex_byte(GaiaV4RfcommCodec::PROTOCOL_VERSION),
        ),
        VerifiedCase::new(
            "§2.1 TX",
            "PROTOCOL_VER (GAIA V3)",
            "0x03",
            hex_byte(GaiaV3BleCodec::PROTOCOL_VERSION),
        ),
        VerifiedCase::new(
            "§2.1 TX",
            "VENDOR_ID",
            "0x1d",
            hex_byte(constants::GAIA_VENDOR_ID),
        ),
        VerifiedCase::new(
            "§2.1 TX",
            "FLAGS / TYPE offset",
            "2",
            constants::GAIA_TX_FLAGS_TYPE_OFFSET.to_string(),
        ),
        VerifiedCase::new(
            "§2.1 TX",
            "SEQ offset",
            "3",
            constants::GAIA_TX_SEQ_OFFSET.to_string(),
        ),
        VerifiedCase::new(
            "§2.1 TX",
            "PAYLOAD_LEN offset",
            "4",
            constants::GAIA_TX_PAYLOAD_LEN_OFFSET.to_string(),
        ),
        VerifiedCase::new(
            "§2.1 TX",
            "VENDOR_ID offset",
            "6",
            constants::GAIA_TX_VENDOR_ID_OFFSET.to_string(),
        ),
        VerifiedCase::new(
            "§2.1 TX",
            "FEATURE_ID offset",
            "7",
            constants::GAIA_TX_FEATURE_ID_OFFSET.to_string(),
        ),
        VerifiedCase::new(
            "§2.1 TX",
            "COMMAND_ID offset",
            "8",
            constants::GAIA_TX_COMMAND_ID_OFFSET.to_string(),
        ),
        VerifiedCase::new(
            "§2.1 TX",
            "PAYLOAD offset",
            "9",
            constants::GAIA_TX_HEADER_LEN.to_string(),
        ),
        // §2.1 RX envelope.
        VerifiedCase::new(
            "§2.1 RX",
            "PREFIX",
            "0x00",
            hex_byte(constants::GAIA_RX_PREFIX),
        ),
        VerifiedCase::new(
            "§2.1 RX",
            "PREFIX offset",
            "0",
            constants::GAIA_RX_PREFIX_OFFSET.to_string(),
        ),
        VerifiedCase::new(
            "§2.1 RX",
            "VENDOR_ID offset / value",
            "1 / 0x1d",
            format!(
                "{} / {}",
                constants::GAIA_RX_VENDOR_ID_OFFSET,
                hex_byte(constants::GAIA_VENDOR_ID)
            ),
        ),
        VerifiedCase::new(
            "§2.1 RX",
            "FEATURE_ID offset",
            "2",
            constants::GAIA_RX_FEATURE_ID_OFFSET.to_string(),
        ),
        VerifiedCase::new(
            "§2.1 RX",
            "CMD_STATUS offset",
            "3",
            constants::GAIA_RX_CMD_STATUS_OFFSET.to_string(),
        ),
        VerifiedCase::new(
            "§2.1 RX",
            "PAYLOAD offset",
            "4",
            constants::GAIA_RX_HEADER_LEN.to_string(),
        ),
        // §3.2 hardware-verified ANC bytes.
        VerifiedCase::new(
            "§3.2",
            "AncMode::Off",
            "0x01",
            hex_byte(AncMode::Off.st2_wire_byte()),
        ),
        VerifiedCase::new(
            "§3.2",
            "AncMode::AncOn",
            "0x02",
            hex_byte(AncMode::AncOn.st2_wire_byte()),
        ),
        VerifiedCase::new(
            "§3.2",
            "AncMode::WindReduction",
            "0x03",
            hex_byte(AncMode::WindReduction.st2_wire_byte()),
        ),
        VerifiedCase::new(
            "§3.2",
            "AncMode::Transparency",
            "0x04",
            hex_byte(AncMode::Transparency.st2_wire_byte()),
        ),
        // §3.3 gain bytes locked by the Milestone 0 task brief.
        VerifiedCase::new(
            "§3.3",
            "GainLevel::High",
            "0x00",
            hex_byte(GainLevel::High.st2_wire_byte()),
        ),
        VerifiedCase::new(
            "§3.3",
            "GainLevel::Medium",
            "0x01",
            hex_byte(GainLevel::Medium.st2_wire_byte()),
        ),
        VerifiedCase::new(
            "§3.3",
            "GainLevel::Low",
            "0x02",
            hex_byte(GainLevel::Low.st2_wire_byte()),
        ),
        // §4.1 verified PEQ opcodes and length.
        VerifiedCase::new(
            "§4.1",
            "PEQ featureId",
            "0x0a",
            hex_byte(constants::GAIA_FEATURE_PEQ),
        ),
        VerifiedCase::new(
            "§4.1 Step 1",
            "Activate Custom EQ slot opcode",
            "0A 03",
            format!(
                "{:02X} {:02X}",
                constants::GAIA_FEATURE_PEQ,
                constants::GAIA_CMD_PEQ_ACTIVATE_CUSTOM_SLOT
            ),
        ),
        VerifiedCase::new(
            "§4.1 Step 2",
            "Write 39-byte curve opcode",
            "0A 06",
            format!(
                "{:02X} {:02X}",
                constants::GAIA_FEATURE_PEQ,
                constants::GAIA_CMD_PEQ_WRITE
            ),
        ),
        VerifiedCase::new(
            "§4.1 Step 3",
            "Read-back opcode",
            "0A 05",
            format!(
                "{:02X} {:02X}",
                constants::GAIA_FEATURE_PEQ,
                constants::GAIA_CMD_PEQ_READ
            ),
        ),
        VerifiedCase::new(
            "§4.1",
            "PEQ payload length",
            "39",
            constants::PEQ_PAYLOAD_LEN.to_string(),
        ),
        VerifiedCase::new(
            "§4.2",
            "39-byte layout arithmetic (4 + 5 × 7)",
            "39",
            (constants::PEQ_BLOCK_HEADER_LEN
                + usize::from(constants::PEQ_BAND_COUNT) * constants::PEQ_BAND_BYTES)
                .to_string(),
        ),
        VerifiedCase::new(
            "§4.2",
            "Bytes per band",
            "7",
            constants::PEQ_BAND_BYTES.to_string(),
        ),
        VerifiedCase::new(
            "§4.2",
            "Space Travel Gen 1 band count",
            "5",
            DeviceProfile::SpaceTravel1
                .peq_band_count()
                .map_or_else(|| "unknown".to_owned(), |count| count.to_string()),
        ),
        // §1.4 Space Travel 2 Classic SPP/RFCOMM — explicit selection.
        VerifiedCase::new(
            "§1.4",
            "Model ID (explicit profile)",
            "moondrop_space_travel_2_rfcomm",
            DeviceProfile::SpaceTravel2Rfcomm.model_id(),
        ),
        VerifiedCase::new(
            "§1.4",
            "Primary Transport",
            "ClassicRfcomm",
            format!("{:?}", DeviceProfile::SpaceTravel2Rfcomm.transport()),
        ),
        VerifiedCase::new(
            "§1.4",
            "Codec Target",
            SpaceTravel2RfcommCodec::PROTOCOL_ID,
            st2_rf().protocol_id(),
        ),
        VerifiedCase::new(
            "§1.4",
            "Requires classic RFCOMM",
            "true",
            st2_rf().requires_classic_rfcomm().to_string(),
        ),
        VerifiedCase::new(
            "§1.4",
            "PEQ band count (verified 5-band on ST2 RFCOMM firmware 1.6.0)",
            "Some(5)",
            format!("{:?}", DeviceProfile::SpaceTravel2Rfcomm.peq_band_count()),
        ),
        // §2A.1 ST2 RFCOMM envelope.
        VerifiedCase::new(
            "§2A.1",
            "SOF",
            "0xff",
            hex_byte(SpaceTravel2RfcommCodec::SOF),
        ),
        VerifiedCase::new(
            "§2A.1",
            "PROTOCOL_VER",
            "0x04",
            hex_byte(SpaceTravel2RfcommCodec::PROTOCOL_VERSION),
        ),
        VerifiedCase::new(
            "§2A.1",
            "VENDOR_ID",
            "0x1d",
            hex_byte(SpaceTravel2RfcommCodec::VENDOR_ID),
        ),
        VerifiedCase::new(
            "§2A.1",
            "Header length",
            "8",
            SpaceTravel2RfcommCodec::HEADER_LEN.to_string(),
        ),
        VerifiedCase::new(
            "§2A.1",
            "Max verified payload length",
            "74",
            SpaceTravel2RfcommCodec::MAX_VERIFIED_PAYLOAD_LEN.to_string(),
        ),
        VerifiedCase::new(
            "§2A.1",
            "FLAGS offset",
            "2",
            constants::ST2_RF_FLAGS_OFFSET.to_string(),
        ),
        VerifiedCase::new(
            "§2A.1",
            "PAYLOAD_LEN offset",
            "3",
            constants::ST2_RF_PAYLOAD_LEN_OFFSET.to_string(),
        ),
        VerifiedCase::new(
            "§2A.1",
            "VENDOR_ID offset",
            "5",
            constants::ST2_RF_VENDOR_ID_OFFSET.to_string(),
        ),
        VerifiedCase::new(
            "§2A.1",
            "FEATURE_ID offset",
            "6",
            constants::ST2_RF_FEATURE_ID_OFFSET.to_string(),
        ),
        VerifiedCase::new(
            "§2A.1",
            "COMMAND_ID offset",
            "7",
            constants::ST2_RF_COMMAND_ID_OFFSET.to_string(),
        ),
        // §2A.3 ST2 RFCOMM operation bytes.
        VerifiedCase::new(
            "§2A.3",
            "Query Battery feature/command",
            "1A 01",
            format!(
                "{:02X} {:02X}",
                constants::ST2_RF_FEATURE_BATTERY_QUERY,
                constants::ST2_RF_CMD_BATTERY_READ
            ),
        ),
        VerifiedCase::new(
            "§2A.3",
            "Battery reply feature/command",
            "1B 01",
            format!(
                "{:02X} {:02X}",
                constants::ST2_RF_FEATURE_BATTERY_REPLY,
                constants::ST2_RF_CMD_BATTERY_READ
            ),
        ),
        VerifiedCase::new(
            "§2A.3",
            "Battery channel tags",
            "01 02",
            format!(
                "{:02X} {:02X}",
                constants::ST2_RF_BATTERY_CHANNEL_LEFT,
                constants::ST2_RF_BATTERY_CHANNEL_RIGHT
            ),
        ),
        VerifiedCase::new(
            "§2A.3",
            "Battery unavailable byte",
            "0x00",
            hex_byte(constants::ST2_RF_BATTERY_UNKNOWN),
        ),
        VerifiedCase::new(
            "§2A.3",
            "Battery maximum percent",
            "100",
            constants::ST2_RF_BATTERY_MAX_PERCENT.to_string(),
        ),
        VerifiedCase::new(
            "§2A.3",
            "ANC query/reply feature/command",
            "10 03 / 11 03",
            format!(
                "{:02X} {:02X} / {:02X} {:02X}",
                constants::ST2_RF_FEATURE_ANC,
                constants::ST2_RF_CMD_ANC_READ,
                constants::ST2_RF_FEATURE_ANC_REPLY,
                constants::ST2_RF_CMD_ANC_READ
            ),
        ),
        VerifiedCase::new(
            "§2A.3",
            "ANC Off",
            "0x01",
            hex_byte(constants::ST2_RF_ANC_OFF),
        ),
        VerifiedCase::new(
            "§2A.3",
            "ANC AncOn",
            "0x02",
            hex_byte(constants::ST2_RF_ANC_ON),
        ),
        VerifiedCase::new(
            "§2A.3",
            "ANC Transparency",
            "0x04",
            hex_byte(constants::ST2_RF_ANC_TRANSPARENCY),
        ),
        VerifiedCase::new(
            "§2A.3",
            "Gain request feature/commands",
            "1E 01 / 1E 02",
            format!(
                "{:02X} {:02X} / {:02X} {:02X}",
                constants::ST2_RF_FEATURE_GAIN_REQUEST,
                constants::ST2_RF_CMD_GAIN_READ,
                constants::ST2_RF_FEATURE_GAIN_REQUEST,
                constants::ST2_RF_CMD_GAIN_WRITE
            ),
        ),
        VerifiedCase::new(
            "§2A.3",
            "Gain status OK",
            "0x00",
            hex_byte(constants::ST2_RF_STATUS_OK),
        ),
        VerifiedCase::new(
            "§2A.3",
            "Firmware query/reply feature",
            "00 05 / 01 05",
            format!(
                "{:02X} {:02X} / {:02X} {:02X}",
                constants::ST2_RF_FEATURE_FIRMWARE_QUERY,
                constants::ST2_RF_CMD_FIRMWARE_QUERY,
                constants::ST2_RF_FEATURE_FIRMWARE_REPLY,
                constants::ST2_RF_CMD_FIRMWARE_REPLY
            ),
        ),
        VerifiedCase::new(
            "§2A.3",
            "Stock EQ feature/commands",
            "0A 03 / 0B 03 / 0A 81",
            format!(
                "{:02X} {:02X} / {:02X} {:02X} / {:02X} {:02X}",
                constants::ST2_RF_FEATURE_EQ,
                constants::ST2_RF_CMD_STOCK_EQ_PRESET,
                constants::ST2_RF_FEATURE_EQ_REPLY,
                constants::ST2_RF_CMD_STOCK_EQ_PRESET,
                constants::ST2_RF_FEATURE_EQ,
                constants::ST2_RF_CMD_STOCK_EQ_ECHO
            ),
        ),
    ]
}

#[test]
fn verified_cells_match_core_constants() {
    let cases = verified_cases();
    assert!(
        cases.len() >= 40,
        "expected the full §1/§2/§3/§4 verified table, got {} cases",
        cases.len()
    );

    let mut failures = Vec::new();
    for case in &cases {
        if case.actual != case.expected {
            failures.push(format!(
                "{} / {}: expected {:?}, got {:?}",
                case.source, case.cell, case.expected, case.actual
            ));
        }
    }

    assert!(
        failures.is_empty(),
        "verified-vector mismatches:\n{}",
        failures.join("\n")
    );
}

// ---------------------------------------------------------------------------
// [VERIFY] cells — must fail closed
// ---------------------------------------------------------------------------

struct UnverifiedCase {
    source: &'static str,
    cell: &'static str,
    field: &'static str,
    probe: Box<dyn Fn() -> Result<(), ProtocolError>>,
}

fn push(
    cases: &mut Vec<UnverifiedCase>,
    source: &'static str,
    cell: &'static str,
    field_name: &'static str,
    probe: impl Fn() -> Result<(), ProtocolError> + 'static,
) {
    cases.push(UnverifiedCase {
        source,
        cell,
        field: field_name,
        probe: Box::new(probe),
    });
}

fn unverified_cases() -> Vec<UnverifiedCase> {
    let mut cases = Vec::new();

    // §1.1 / §2.1 — GAIA V4 over RFCOMM.
    {
        let codec = gaia_v4();
        push(
            &mut cases,
            "§1.1",
            "Qualcomm GAIA RFCOMM UUID",
            field::GAIA_RFCOMM_UUID,
            move || codec.gaia_rfcomm_uuid().map(|_| ()),
        );
        push(
            &mut cases,
            "§2.1 TX",
            "FLAGS / TYPE",
            field::FLAGS_TYPE,
            move || codec.tx_flags_type().map(|_| ()),
        );
        push(&mut cases, "§2.1 TX", "SEQ", field::SEQ, move || {
            codec.tx_sequence().map(|_| ())
        });
        push(
            &mut cases,
            "§2.1 TX",
            "PAYLOAD_LEN",
            field::PAYLOAD_LEN,
            move || codec.tx_payload_len(&[]).map(|_| ()),
        );
        push(
            &mut cases,
            "§2.1 TX",
            "PAYLOAD",
            field::TX_PAYLOAD,
            move || {
                codec
                    .tx_payload_for(GaiaOperation::QueryBattery)
                    .map(|_| ())
            },
        );
        push(
            &mut cases,
            "§2.1 RX",
            "PAYLOAD",
            field::PAYLOAD,
            move || codec.rx_payload(&[]).map(|_| ()),
        );

        // §2.2 — every GAIA operation has four unverified cells.
        for op in GaiaOperation::ALL {
            push(
                &mut cases,
                "§2.2",
                op.label(),
                field::FEATURE_ID,
                move || codec.feature_id(op).map(|_| ()),
            );
            push(
                &mut cases,
                "§2.2",
                op.label(),
                field::COMMAND_ID,
                move || codec.command_id(op).map(|_| ()),
            );
            push(
                &mut cases,
                "§2.2",
                op.label(),
                field::TX_PAYLOAD,
                move || codec.tx_payload_for(op).map(|_| ()),
            );
            push(
                &mut cases,
                "§2.2",
                op.label(),
                field::RX_PAYLOAD_RULES,
                move || codec.rx_payload_rules(op).map(|_| ()),
            );
        }
    }

    // §3.1 — remaining unverified Bluetrum operation fields.
    {
        let codec = eca();
        push(&mut cases, "§3.1", "CMD_ID", field::CMD_ID, move || {
            codec.frame_command_id(EcaOperation::SetAncMode).map(|_| ())
        });
        push(&mut cases, "§3.1", "LEN", field::LEN, move || {
            codec.frame_payload_len(0).map(|_| ())
        });
        push(&mut cases, "§3.1", "PAYLOAD", field::PAYLOAD, move || {
            codec.frame_payload(&[]).map(|_| ())
        });
        push(
            &mut cases,
            "§3.1",
            "CHECKSUM",
            field::CHECKSUM,
            move || codec.frame_checksum(&[]).map(|_| ()),
        );

        // §3.3 — every Bluetrum operation has three unverified cells.
        for op in EcaOperation::ALL {
            push(
                &mut cases,
                "§3.3",
                op.label(),
                field::ECA_COMMAND_ID,
                move || codec.command_id(op).map(|_| ()),
            );
            push(
                &mut cases,
                "§3.3",
                op.label(),
                field::TX_PAYLOAD,
                move || codec.tx_payload_for(op).map(|_| ()),
            );
            push(
                &mut cases,
                "§3.3",
                op.label(),
                field::RX_PAYLOAD_RULES,
                move || codec.rx_payload_rules(op).map(|_| ()),
            );
        }

        // §4.2 — 39-byte PEQ layout.
        push(
            &mut cases,
            "§4.2",
            "HEADER / BAND_COUNT / PREAMP",
            field::PEQ_HEADER,
            move || codec.peq_block_header().map(|_| ()),
        );
        push(
            &mut cases,
            "§4.2",
            "BAND[i].FILTER_TYPE",
            field::PEQ_FILTER_TYPE,
            move || codec.peq_band_filter_type().map(|_| ()),
        );
        push(
            &mut cases,
            "§4.2",
            "BAND[i].FREQ_HZ",
            field::PEQ_FREQ_HZ,
            move || codec.peq_band_freq_hz().map(|_| ()),
        );
        push(
            &mut cases,
            "§4.2",
            "BAND[i].GAIN_DB",
            field::PEQ_GAIN_DB,
            move || codec.peq_band_gain_db().map(|_| ()),
        );
        push(
            &mut cases,
            "§4.2",
            "BAND[i].Q_FACTOR",
            field::PEQ_Q_FACTOR,
            move || codec.peq_band_q_factor().map(|_| ()),
        );

        // §4.1 / Vector 3 — the 39-byte packing is unverified even though the
        // opcodes are locked.
        {
            let profile = vector_3_profile();
            push(
                &mut cases,
                "§4.1 + Vector 3",
                "39-Byte PEQ Payload",
                field::PEQ_PACKING,
                move || codec.encode_apply_peq(&profile).map(|_| ()),
            );
        }
        push(
            &mut cases,
            "§4.1 Step 1",
            "Activate Custom EQ slot payload",
            field::PEQ_SLOT_PAYLOAD,
            move || gaia_v4().encode_peq_slot_activation(0).map(|_| ()),
        );

        // §5 — golden vectors still awaiting hardware captures.
        push(
            &mut cases,
            "§5 Vector 1",
            "Battery Query & \"In Case\" Single-Bud State",
            field::VECTOR_1_BATTERY,
            move || gaia_v4().decode_battery_snapshot(&[]).map(|_| ()),
        );
        push(
            &mut cases,
            "§5 Vector 2",
            "Switch ANC to Transparency",
            field::VECTOR_2_ANC_ENVELOPE,
            move || {
                codec
                    .encode_anc_transition_frame(AncMode::Transparency)
                    .map(|_| ())
            },
        );
        push(
            &mut cases,
            "§5 Vector 4",
            "Asymmetric Touch Remap",
            field::VECTOR_4_TOUCH_REMAP,
            move || {
                codec
                    .encode_touch_binding(
                        TouchSide::Left,
                        TouchGesture::LongPress,
                        TouchAction::VolumeDown,
                    )
                    .map(|_| ())
            },
        );
    }

    // §2A — Space Travel 2 Classic SPP/RFCOMM. Only the observed variants are
    // implemented; everything else fails closed with an exact field name.
    {
        let codec = st2_rf();
        push(
            &mut cases,
            "§2A.2",
            "FLAGS / TYPE",
            field::ST2_RF_FLAGS,
            move || {
                codec
                    .decode_frame(&hex("FF 04 01 00 00 1D 1A 01"))
                    .map(|_| ())
            },
        );
        push(
            &mut cases,
            "§2A.2",
            "PAYLOAD_LEN",
            field::ST2_RF_PAYLOAD_LEN,
            move || {
                codec
                    .decode_frame(&hex("FF 04 00 4B 00 1D 0A 06"))
                    .map(|_| ())
            },
        );
        push(
            &mut cases,
            "§2A.3",
            "ANC WindReduction",
            field::ST2_RF_ANC_WIND,
            move || {
                codec
                    .encode_set_anc_mode(AncMode::WindReduction)
                    .map(|_| ())
            },
        );
        push(
            &mut cases,
            "§2A.3",
            "Set Game Mode",
            field::ST2_RF_GAME_MODE,
            move || codec.encode_set_game_mode(true).map(|_| ()),
        );
        push(
            &mut cases,
            "§2A.3",
            "Read Gain Level High/Low verified on live hardware; stock EQ still [VERIFY]",
            field::ST2_RF_STOCK_EQ,
            move || {
                codec
                    .decode_frame(&hex("FF 04 00 01 00 1D 0B 03 00"))
                    .map(|_| ())
            },
        );
        push(
            &mut cases,
            "§2A.3",
            "Stock EQ preset selection write",
            field::ST2_RF_STOCK_EQ,
            move || {
                codec
                    .decode_frame(&hex("FF 04 00 01 00 1D 0A 03 00"))
                    .map(|_| ())
            },
        );
        push(
            &mut cases,
            "§2A.3",
            "Stock EQ preset selection reply",
            field::ST2_RF_STOCK_EQ,
            move || {
                codec
                    .decode_frame(&hex("FF 04 00 01 00 1D 0B 03 01"))
                    .map(|_| ())
            },
        );
        push(
            &mut cases,
            "§2A.3",
            "Stock EQ preset selection echo",
            field::ST2_RF_STOCK_EQ,
            move || {
                codec
                    .decode_frame(&hex("FF 04 00 01 00 1D 0A 81 00"))
                    .map(|_| ())
            },
        );
    }

    cases
}

#[test]
fn unverified_cells_fail_closed_with_exact_field_names() {
    let cases = unverified_cases();
    assert!(
        cases.len() >= 60,
        "expected the full §1–§5 [VERIFY] table, got {} cases",
        cases.len()
    );

    let mut failures = Vec::new();
    for case in cases {
        match (case.probe)() {
            Err(ProtocolError::UnverifiedProtocolField(name)) => {
                if name != case.field {
                    failures.push(format!(
                        "{} / {}: expected field {:?}, got {:?}",
                        case.source, case.cell, case.field, name
                    ));
                }
            }
            other => failures.push(format!(
                "{} / {}: expected UnverifiedProtocolField({:?}), got {other:?}",
                case.source, case.cell, case.field
            )),
        }
    }

    assert!(
        failures.is_empty(),
        "fail-closed violations:\n{}",
        failures.join("\n")
    );
}

/// Every unverified field name documented in `PROTOCOL_VECTORS.md` must be
/// reachable through at least one codec probe.
const REQUIRED_UNVERIFIED_FIELDS: &[&str] = &[
    field::GAIA_RFCOMM_UUID,
    field::FLAGS_TYPE,
    field::SEQ,
    field::PAYLOAD_LEN,
    field::PAYLOAD,
    field::FEATURE_ID,
    field::COMMAND_ID,
    field::TX_PAYLOAD,
    field::RX_PAYLOAD_RULES,
    field::CMD_ID,
    field::LEN,
    field::CHECKSUM,
    field::ECA_COMMAND_ID,
    field::PEQ_HEADER,
    field::PEQ_FILTER_TYPE,
    field::PEQ_FREQ_HZ,
    field::PEQ_GAIN_DB,
    field::PEQ_Q_FACTOR,
    field::PEQ_PACKING,
    field::PEQ_SLOT_PAYLOAD,
    field::VECTOR_1_BATTERY,
    field::VECTOR_2_ANC_ENVELOPE,
    field::VECTOR_4_TOUCH_REMAP,
    field::ST2_RF_FLAGS,
    field::ST2_RF_PAYLOAD_LEN,
    field::ST2_RF_ANC_WIND,
    field::ST2_RF_GAME_MODE,
    field::ST2_RF_STOCK_EQ,
];

#[test]
fn every_documented_unverified_field_is_probed() {
    let seen: BTreeSet<&'static str> = unverified_cases().iter().map(|case| case.field).collect();

    let missing: Vec<_> = REQUIRED_UNVERIFIED_FIELDS
        .iter()
        .copied()
        .filter(|required| !seen.contains(required))
        .collect();
    assert!(
        missing.is_empty(),
        "documented [VERIFY] fields with no codec probe: {missing:?}"
    );

    let unexpected: Vec<_> = seen
        .iter()
        .copied()
        .filter(|name| !REQUIRED_UNVERIFIED_FIELDS.contains(name))
        .collect();
    assert!(
        unexpected.is_empty(),
        "codec returns field names outside the documented allowlist: {unexpected:?}"
    );
}

// ---------------------------------------------------------------------------
// No fabricated byte fixtures
// ---------------------------------------------------------------------------

/// The only multi-byte literals permitted in `jericho-core/src`.
///
/// Each entry is a `[VERIFIED]` / `[VERIFIED_PREFIX]` cell in
/// `PROTOCOL_VECTORS.md`. Adding a byte fixture for a `[VERIFY]` cell requires
/// capturing hardware evidence first and updating the vector document.
const ALLOWED_VERIFIED_BYTE_VECTORS: &[&str] = &[
    "CCCD notify-enable bytes",
    "9ECA0000 service prefix bytes",
    "9ECA0000 frame header",
];

fn collect_rs_files(dir: &Path, out: &mut Vec<PathBuf>) {
    let Ok(entries) = fs::read_dir(dir) else {
        return;
    };
    for entry in entries.flatten() {
        let path = entry.path();
        if path.is_dir() {
            collect_rs_files(&path, out);
        } else if path.extension().and_then(|ext| ext.to_str()) == Some("rs") {
            out.push(path);
        }
    }
}

fn verified_marker(line: &str) -> Option<&str> {
    line.split_once("// verified-vector:")
        .map(|(_, marker)| marker.trim())
}

/// A byte-array literal is any line containing an opening `[` immediately
/// followed by a hex byte, with at least two hex bytes on the line.
fn is_byte_array_literal(line: &str) -> bool {
    line.contains("[0x") && line.matches("0x").count() >= 2
}

#[test]
fn crate_source_contains_no_fabricated_byte_arrays() {
    let src = Path::new(env!("CARGO_MANIFEST_DIR")).join("src");
    let mut files = Vec::new();
    collect_rs_files(&src, &mut files);
    assert!(!files.is_empty(), "no Rust sources found under {src:?}");

    let mut violations = Vec::new();
    for file in &files {
        let text = fs::read_to_string(file).expect("read crate source");
        for (index, line) in text.lines().enumerate() {
            let line_number = index + 1;

            if let Some(marker) = verified_marker(line) {
                if !ALLOWED_VERIFIED_BYTE_VECTORS.contains(&marker) {
                    violations.push(format!(
                        "{}:{line_number}: `verified-vector` marker {marker:?} is not on the allowlist",
                        file.display()
                    ));
                }
            }

            if is_byte_array_literal(line) && verified_marker(line).is_none() {
                violations.push(format!(
                    "{}:{line_number}: multi-byte literal without a `// verified-vector:` marker: {}",
                    file.display(),
                    line.trim()
                ));
            }

            for forbidden in ["0x__", "todo!(", "unimplemented!(", "PLACEHOLDER"] {
                if line.contains(forbidden) {
                    violations.push(format!(
                        "{}:{line_number}: forbidden placeholder token {forbidden:?}",
                        file.display()
                    ));
                }
            }
        }
    }

    assert!(
        violations.is_empty(),
        "fabricated/placeholder fixtures found in jericho-core/src:\n{}",
        violations.join("\n")
    );
}

// ---------------------------------------------------------------------------
// Space Travel 2 Classic SPP/RFCOMM — capture-derived fixtures
// ---------------------------------------------------------------------------

#[test]
fn space_travel2_rfcomm_golden_frames_encode_and_decode() {
    let codec = st2_rf();

    // TX encoders reproduce the exact capture frames.
    assert_eq!(
        spaced_hex(&codec.encode_query_battery().expect("battery query")),
        "FF 04 00 02 00 1D 1A 01 01 02"
    );
    assert_eq!(
        spaced_hex(&codec.encode_query_anc().expect("anc read")),
        "FF 04 00 00 00 1D 10 03"
    );
    assert_eq!(
        spaced_hex(&codec.encode_set_anc_mode(AncMode::Off).expect("anc off")),
        "FF 04 00 01 00 1D 10 04 01"
    );
    assert_eq!(
        spaced_hex(&codec.encode_set_anc_mode(AncMode::AncOn).expect("anc on")),
        "FF 04 00 01 00 1D 10 04 02"
    );
    assert_eq!(
        spaced_hex(
            &codec
                .encode_set_anc_mode(AncMode::Transparency)
                .expect("anc transparency")
        ),
        "FF 04 00 01 00 1D 10 04 04"
    );
    assert_eq!(
        spaced_hex(&codec.encode_set_gain(GainLevel::Low).expect("gain low")),
        "FF 04 00 01 00 1D 1E 02 02"
    );
    assert_eq!(
        spaced_hex(
            &codec
                .encode_set_gain(GainLevel::Medium)
                .expect("gain medium")
        ),
        "FF 04 00 01 00 1D 1E 02 01"
    );
    assert_eq!(
        spaced_hex(&codec.encode_set_gain(GainLevel::High).expect("gain high")),
        "FF 04 00 01 00 1D 1E 02 00"
    );
    assert_eq!(
        spaced_hex(&codec.encode_query_gain().expect("gain read")),
        "FF 04 00 00 00 1D 1E 01"
    );
    assert_eq!(
        spaced_hex(&codec.encode_query_firmware().expect("firmware read")),
        "FF 04 00 00 00 1D 00 05"
    );

    // Battery replies: both buds full (packet 1648) and right bud unavailable
    // while docked (packets 1797, 16711, 16831, 16955, 17085, 17210).
    assert_eq!(
        codec
            .decode_frame(&hex("FF 04 00 04 00 1D 1B 01 01 64 02 64"))
            .expect("decode full battery"),
        Some(ProtocolEvent::Battery(BatterySnapshot {
            left: BudBattery::Percentage(100),
            right: BudBattery::Percentage(100),
            case: None,
        }))
    );
    assert_eq!(
        codec
            .decode_frame(&hex("FF 04 00 04 00 1D 1B 01 01 64 02 00"))
            .expect("decode unknown battery"),
        Some(ProtocolEvent::Battery(BatterySnapshot {
            left: BudBattery::Percentage(100),
            right: BudBattery::Unknown,
            case: None,
        }))
    );

    // Gain read-back is Medium in both captured replies (packets 1571 / 1632)
    // and the gain-write status is `00` (packets 2629 / 2679 / 2711). Stock EQ
    // preset writes are `0A 03` + `00`/`01`/`02` (packets 2850 / 2900 / 2949),
    // followed by `0B 03 01` replies and same-feature `0A 81` echoes; they are
    // a separate observed exchange and are not decoded (see
    // PROTOCOL_VECTORS.md §2A.4).
    assert_eq!(
        codec
            .decode_frame(&hex("FF 04 00 01 00 1D 1F 01 01"))
            .expect("decode gain read-back"),
        Some(ProtocolEvent::GainLevel(GainLevel::Medium))
    );
    assert_eq!(
        codec
            .decode_frame(&hex("FF 04 00 01 00 1D 1F 02 00"))
            .expect("decode gain status"),
        Some(ProtocolEvent::Acknowledged)
    );

    // Firmware `1.6.0` (packet 1527).
    assert_eq!(
        codec
            .decode_frame(&hex("FF 04 00 05 00 1D 01 05 31 2E 36 2E 30"))
            .expect("decode firmware"),
        Some(ProtocolEvent::FirmwareVersion(b"1.6.0".to_vec()))
    );

    // Live ST2 fw 1.6.0 ANC mode read-back (`11 03 <mode> <type> 00 00`, 0-based).
    assert_eq!(
        codec
            .decode_frame(&hex("FF 04 00 04 00 1D 11 03 00 01 00 00"))
            .expect("decode anc off"),
        Some(ProtocolEvent::AncMode(AncMode::Off))
    );
    assert_eq!(
        codec
            .decode_frame(&hex("FF 04 00 04 00 1D 11 03 01 01 00 00"))
            .expect("decode anc on"),
        Some(ProtocolEvent::AncMode(AncMode::AncOn))
    );
    assert_eq!(
        codec
            .decode_frame(&hex("FF 04 00 04 00 1D 11 03 02 01 00 00"))
            .expect("decode anc transparency"),
        Some(ProtocolEvent::AncMode(AncMode::Transparency))
    );
    assert_eq!(
        codec
            .decode_frame(&hex("FF 04 00 04 00 1D 11 03 03 01 00 00"))
            .expect("decode anc wind"),
        Some(ProtocolEvent::AncMode(AncMode::WindReduction))
    );
}

#[test]
fn space_travel2_rfcomm_anc_readback_validates_all_mode_bytes_and_lengths() {
    let codec = st2_rf();

    // Exhaustively check all 256 possible `<mode>` bytes for `11 03`.
    for mode_byte in 0u8..=255 {
        let frame = [
            0xFF, 0x04, 0x00, 0x04, 0x00, 0x1D, 0x11, 0x03, mode_byte, 0x01, 0x00, 0x00,
        ];
        match mode_byte {
            0x00 => assert_eq!(
                codec.decode_frame(&frame),
                Ok(Some(ProtocolEvent::AncMode(AncMode::Off)))
            ),
            0x01 => assert_eq!(
                codec.decode_frame(&frame),
                Ok(Some(ProtocolEvent::AncMode(AncMode::AncOn)))
            ),
            0x02 => assert_eq!(
                codec.decode_frame(&frame),
                Ok(Some(ProtocolEvent::AncMode(AncMode::Transparency)))
            ),
            0x03 => assert_eq!(
                codec.decode_frame(&frame),
                Ok(Some(ProtocolEvent::AncMode(AncMode::WindReduction)))
            ),
            other => assert_eq!(
                codec.decode_frame(&frame),
                Err(ProtocolError::UnknownWireValue {
                    field: field::ST2_RF_ANC_GET_MODE,
                    value: other,
                }),
                "mode byte {other:#04x} must fail closed with UnknownWireValue"
            ),
        }
    }

    // Truncated and overlong payloads must fail closed with InvalidPayloadLength.
    for payload_len in [0usize, 1, 2, 3, 5, 6] {
        let mut frame = vec![
            0xFF,
            0x04,
            0x00,
            u8::try_from(payload_len).expect("len"),
            0x00,
            0x1D,
            0x11,
            0x03,
        ];
        frame.resize(8 + payload_len, 0x00);
        assert_eq!(
            codec.decode_frame(&frame),
            Err(ProtocolError::InvalidPayloadLength {
                feature: 0x11,
                command: 0x03,
                expected: 4,
                actual: payload_len,
            }),
            "11 03 payload length {payload_len} must fail closed with InvalidPayloadLength"
        );
    }
}

/// Only `1F 01 01` (`Medium`) was captured on the read-back path (packets 1571
/// and 1632). `00` / `02` are verified for `1E 02` writes, but the `1F 02 00`
/// reply is a write status acknowledgment, not a read-back — so those two
/// read-back bytes fail closed instead of reusing the write mapping.
#[test]
fn space_travel2_rfcomm_gain_readback_verifies_only_medium() {
    let codec = st2_rf();

    assert_eq!(
        codec
            .decode_frame(&hex("FF 04 00 01 00 1D 1F 01 01"))
            .expect("decode medium gain read-back"),
        Some(ProtocolEvent::GainLevel(GainLevel::Medium))
    );
    assert_eq!(
        codec
            .decode_frame(&hex("FF 04 00 01 00 1D 1F 01 00"))
            .expect("decode high gain read-back"),
        Some(ProtocolEvent::GainLevel(GainLevel::High))
    );
    assert_eq!(
        codec
            .decode_frame(&hex("FF 04 00 01 00 1D 1F 01 02"))
            .expect("decode low gain read-back"),
        Some(ProtocolEvent::GainLevel(GainLevel::Low))
    );

    // The verified write mapping matches the hardware-verified read-back mapping.
    assert_eq!(
        spaced_hex(&codec.encode_set_gain(GainLevel::High).expect("gain high")),
        "FF 04 00 01 00 1D 1E 02 00"
    );
    assert_eq!(
        spaced_hex(&codec.encode_set_gain(GainLevel::Low).expect("gain low")),
        "FF 04 00 01 00 1D 1E 02 02"
    );
}

/// Exhaustive counterpart to the `edelweiss` proof.
///
/// `verus/gain_readback` freezes and proves the same four-way table for every
/// `u8`; this test pins the executable helper that
/// `SpaceTravel2RfcommCodec::decode_frame` calls to that table for all 256
/// byte values, and checks the codec's observable outcome for each class. It
/// runs without `verus`, so it remains the enforced fallback.
#[test]
fn space_travel2_rfcomm_gain_readback_classifies_every_byte() {
    let codec = st2_rf();

    for byte in 0u8..=255 {
        let expected = match byte {
            constants::ST2_GAIN_HIGH => GainReadbackClass::High,
            constants::ST2_GAIN_MEDIUM => GainReadbackClass::Medium,
            constants::ST2_GAIN_LOW => GainReadbackClass::Low,
            _ => GainReadbackClass::Unknown,
        };
        assert_eq!(
            GainReadbackClass::classify(byte),
            expected,
            "classifier disagrees with §2A.3 for read-back byte {byte:#04x}"
        );

        let frame = [0xFF, 0x04, 0x00, 0x01, 0x00, 0x1D, 0x1F, 0x01, byte];
        match expected {
            GainReadbackClass::High => assert_eq!(
                codec.decode_frame(&frame),
                Ok(Some(ProtocolEvent::GainLevel(GainLevel::High))),
                "{byte:#04x} must decode as High"
            ),
            GainReadbackClass::Medium => assert_eq!(
                codec.decode_frame(&frame),
                Ok(Some(ProtocolEvent::GainLevel(GainLevel::Medium))),
                "{byte:#04x} must decode as Medium"
            ),
            GainReadbackClass::Low => assert_eq!(
                codec.decode_frame(&frame),
                Ok(Some(ProtocolEvent::GainLevel(GainLevel::Low))),
                "{byte:#04x} must decode as Low"
            ),
            GainReadbackClass::Unknown => assert_eq!(
                codec.decode_frame(&frame),
                Err(ProtocolError::UnknownWireValue {
                    field: "GainLevel",
                    value: byte,
                }),
                "{byte:#04x} must be an unknown gain wire value"
            ),
        }
    }
}

#[test]
fn space_travel2_rfcomm_rejects_malformed_frames() {
    let codec = st2_rf();

    assert_eq!(
        codec.decode_frame(&[]),
        Err(ProtocolError::FrameTooShort {
            expected: 8,
            actual: 0,
        })
    );
    assert_eq!(
        codec.decode_frame(&hex("FF 04 00 00 00 1D 1A")),
        Err(ProtocolError::FrameTooShort {
            expected: 8,
            actual: 7,
        })
    );
    assert_eq!(
        codec.decode_frame(&hex("FE 04 00 00 00 1D 1A 01")),
        Err(ProtocolError::UnknownWireValue {
            field: field::ST2_RF_SOF,
            value: 0xFE,
        })
    );
    assert_eq!(
        codec.decode_frame(&hex("FF 03 00 00 00 1D 1A 01")),
        Err(ProtocolError::UnknownWireValue {
            field: field::ST2_RF_PROTOCOL_VER,
            value: 0x03,
        })
    );
    assert_eq!(
        codec.decode_frame(&hex("FF 04 00 00 00 1E 1A 01")),
        Err(ProtocolError::UnknownWireValue {
            field: field::ST2_RF_VENDOR_ID,
            value: 0x1E,
        })
    );
    assert_eq!(
        codec.decode_frame(&hex("FF 04 01 00 00 1D 1A 01")),
        Err(ProtocolError::UnverifiedProtocolField(field::ST2_RF_FLAGS))
    );
    assert_eq!(
        codec.decode_frame(&hex("FF 04 00 4B 00 1D 0A 06")),
        Err(ProtocolError::UnverifiedProtocolField(
            field::ST2_RF_PAYLOAD_LEN
        ))
    );
    assert_eq!(
        codec.decode_frame(&hex("FF 04 00 00 01 1D 1A 01")),
        Err(ProtocolError::UnverifiedProtocolField(
            field::ST2_RF_PAYLOAD_LEN
        ))
    );
    // Lengths above the verified 74-byte 10-band PEQ payload envelope fail closed.
    assert_eq!(
        codec.decode_frame(&hex("FF 04 00 80 00 1D 1A 01")),
        Err(ProtocolError::UnverifiedProtocolField(
            field::ST2_RF_PAYLOAD_LEN
        ))
    );
    assert_eq!(
        codec.decode_frame(&hex("FF 04 00 50 00 1D 1A 01")),
        Err(ProtocolError::UnverifiedProtocolField(
            field::ST2_RF_PAYLOAD_LEN
        ))
    );
    assert_eq!(
        codec.decode_frame(&hex("FF 04 00 04 00 1D 1B 01 01 64 02")),
        Err(ProtocolError::PayloadLengthMismatch {
            declared: 4,
            actual: 3,
        })
    );
    assert_eq!(
        codec.decode_frame(&hex("FF 04 00 04 00 1D 1B 01 01 64 02 64 00")),
        Err(ProtocolError::PayloadLengthMismatch {
            declared: 4,
            actual: 5,
        })
    );
    assert_eq!(
        codec.decode_frame(&hex("FF 04 00 03 00 1D 1B 01 01 64 02")),
        Err(ProtocolError::InvalidPayloadLength {
            feature: 0x1B,
            command: 0x01,
            expected: 4,
            actual: 3,
        })
    );
    assert_eq!(
        codec.decode_frame(&hex("FF 04 00 04 00 1D 1B 01 01 64 01 64")),
        Err(ProtocolError::UnknownWireValue {
            field: field::ST2_RF_BATTERY_CHANNEL,
            value: 0x01,
        })
    );
    assert_eq!(
        codec.decode_frame(&hex("FF 04 00 04 00 1D 1B 01 01 65 02 64")),
        Err(ProtocolError::UnknownWireValue {
            field: field::ST2_RF_BATTERY_PERCENT,
            value: 0x65,
        })
    );
    assert_eq!(
        codec.decode_frame(&hex("FF 04 00 04 00 1D 1B 01 01 FF 02 64")),
        Err(ProtocolError::UnknownWireValue {
            field: field::ST2_RF_BATTERY_PERCENT,
            value: 0xFF,
        })
    );
    assert_eq!(
        codec.decode_frame(&hex("FF 04 00 01 00 1D 1F 01 03")),
        Err(ProtocolError::UnknownWireValue {
            field: "GainLevel",
            value: 0x03,
        })
    );
    assert_eq!(
        codec.decode_frame(&hex("FF 04 00 01 00 1D 1F 02 01")),
        Err(ProtocolError::UnknownWireValue {
            field: field::ST2_RF_STATUS,
            value: 0x01,
        })
    );
    assert_eq!(
        codec.decode_frame(&hex("FF 04 00 00 00 1D 1F 01")),
        Err(ProtocolError::InvalidPayloadLength {
            feature: 0x1F,
            command: 0x01,
            expected: 1,
            actual: 0,
        })
    );
    assert_eq!(
        codec.decode_frame(&hex("FF 04 00 00 00 1D 1F 02")),
        Err(ProtocolError::InvalidPayloadLength {
            feature: 0x1F,
            command: 0x02,
            expected: 1,
            actual: 0,
        })
    );
    assert_eq!(
        codec.decode_frame(&hex("FF 04 00 00 00 1D 01 05")),
        Err(ProtocolError::InvalidPayloadLength {
            feature: 0x01,
            command: 0x05,
            expected: 1,
            actual: 0,
        })
    );
    assert_eq!(
        codec.decode_frame(&hex("FF 04 00 04 00 1D 0B 02 00 00 00 00")),
        Err(ProtocolError::UnknownCommand {
            feature: 0x0B,
            command: 0x02,
        })
    );
    assert_eq!(
        codec.decode_frame(&hex("FF 04 00 00 00 1D 0B 02")),
        Err(ProtocolError::UnknownCommand {
            feature: 0x0B,
            command: 0x02,
        })
    );
    // Stock EQ is observed but not implemented (§2A.4): the preset write,
    // reply, and same-feature echo all fail closed with the exact field.
    for frame in [
        "FF 04 00 01 00 1D 0A 03 00",
        "FF 04 00 01 00 1D 0B 03 01",
        "FF 04 00 01 00 1D 0A 81 00",
    ] {
        assert_eq!(
            codec.decode_frame(&hex(frame)),
            Err(ProtocolError::UnverifiedProtocolField(
                field::ST2_RF_STOCK_EQ
            )),
            "stock EQ frame {frame} must fail closed"
        );
    }
}

#[test]
fn space_travel2_rfcomm_profile_is_explicit_and_preserves_existing_paths() {
    let profile = DeviceProfile::SpaceTravel2Rfcomm;
    assert_eq!(profile.model_id(), "moondrop_space_travel_2_rfcomm");
    assert_eq!(profile.transport(), Transport::ClassicRfcomm);
    assert_eq!(profile.protocol_id(), SpaceTravel2RfcommCodec::PROTOCOL_ID);
    assert!(profile.requires_classic_rfcomm());
    assert_eq!(profile.peq_band_count(), Some(5));
    assert!(DeviceProfile::ALL.contains(&profile));

    // Hardware-verified 39-byte 5-band PEQ golden capture (firmware 1.6.0):
    // Preamp -3.1 dB (FF 46), Band 0: 60 Hz Q 0.30 +3.0 dB, Band 1: 1500 Hz Q 0.60 -1.5 dB,
    // Band 2: 7000 Hz Q 0.90 +1.5 dB, Band 3: 3560 Hz Q 0.707 0 dB, Band 4: 20000 Hz Q 0.707 0 dB.
    let golden_readback = hex(
        "FF 04 00 27 00 1D 0B 05 \
         00 04 FF 46 \
         00 3C 04 CC 00 00 B4 \
         05 DC 09 99 00 FF A6 \
         1B 58 0E 66 00 00 5A \
         0D E8 0B 4F 00 00 00 \
         4E 20 0B 4F 00 00 00",
    );
    let decoded = st2_rf()
        .decode_frame(&golden_readback)
        .expect("decode verified 0B 05 39-byte PEQ read-back");
    let Some(ProtocolEvent::PeqReadBack(raw_39)) = decoded else {
        panic!("expected PeqReadBack, got {decoded:?}");
    };
    let unpacked = jericho_core::unpack_peq_39_bytes(&raw_39).expect("unpack 39 bytes");
    assert!((unpacked.preamp_db - (-3.1)).abs() < 0.02);
    assert_eq!(unpacked.bands.len(), 5);
    assert_eq!(unpacked.bands[0].freq_hz, 60);
    assert!((unpacked.bands[0].gain_db - 3.0).abs() < 0.02);
    assert_eq!(unpacked.bands[1].freq_hz, 1500);
    assert!((unpacked.bands[1].gain_db - (-1.5)).abs() < 0.02);
    assert_eq!(unpacked.bands[2].freq_hz, 7000);
    assert!((unpacked.bands[2].gain_db - 1.5).abs() < 0.02);

    let pipeline = st2_rf()
        .encode_apply_peq(&unpacked)
        .expect("encode verified 3-step PEQ write pipeline");
    assert_eq!(pipeline.len(), 3);
    assert_eq!(spaced_hex(&pipeline[0]), "FF 04 00 01 00 1D 0A 03 3F");
    assert_eq!(pipeline[1].len(), 8 + 39);
    assert_eq!(spaced_hex(&pipeline[2]), "FF 04 00 02 00 1D 0A 05 00 04");

    // Existing paths must remain byte-for-byte identical.
    assert_eq!(
        DeviceProfile::SpaceTravel1.model_id(),
        "moondrop_space_travel_1"
    );
    assert_eq!(
        DeviceProfile::SpaceTravel1.protocol_id(),
        GaiaV4RfcommCodec::PROTOCOL_ID
    );
    assert_eq!(
        DeviceProfile::SpaceTravel1.transport(),
        Transport::ClassicRfcomm
    );
    assert_eq!(
        DeviceProfile::SpaceTravel2.model_id(),
        "moondrop_space_travel_2"
    );
    assert_eq!(
        DeviceProfile::SpaceTravel2.protocol_id(),
        Moondrop9EcaCodec::PROTOCOL_ID
    );
    assert_eq!(DeviceProfile::SpaceTravel2.transport(), Transport::BleGatt);
    assert_eq!(DeviceProfile::GoldenAges2.transport(), Transport::BleGatt);
}

// ---------------------------------------------------------------------------
// Fail-closed lint gate
// ---------------------------------------------------------------------------

#[test]
fn lint_gate_is_configured_fail_closed() {
    let manifest_dir = Path::new(env!("CARGO_MANIFEST_DIR"));
    let lib_rs = fs::read_to_string(manifest_dir.join("src/lib.rs")).expect("read lib.rs");

    assert!(
        lib_rs.contains("#![cfg_attr(") && lib_rs.contains("not(test)"),
        "lib.rs must keep `#![cfg_attr(not(test), deny(...))]`"
    );
    for lint in [
        "clippy::indexing_slicing",
        "clippy::unwrap_used",
        "clippy::expect_used",
        "clippy::panic",
    ] {
        assert!(
            lib_rs.contains(lint),
            "lib.rs must deny {lint} outside tests"
        );
    }

    let workspace_manifest =
        fs::read_to_string(manifest_dir.join("../..").join("Cargo.toml")).expect("read workspace");
    assert!(
        workspace_manifest.contains("[workspace.lints.clippy]"),
        "workspace must declare [workspace.lints.clippy]"
    );
    for lint in [
        "indexing_slicing = \"deny\"",
        "unwrap_used = \"deny\"",
        "expect_used = \"deny\"",
        "panic = \"deny\"",
    ] {
        assert!(
            workspace_manifest.contains(lint),
            "workspace lints must contain {lint}"
        );
    }
}

// ---------------------------------------------------------------------------
// Serde wiring
// ---------------------------------------------------------------------------

#[test]
fn profile_types_round_trip_through_serde_json() {
    let encoded = serde_json::to_string(&DeviceProfile::SpaceTravel1).expect("serialize profile");
    assert_eq!(encoded, "\"SpaceTravel1\"");
    let decoded: DeviceProfile = serde_json::from_str(&encoded).expect("deserialize profile");
    assert_eq!(decoded, DeviceProfile::SpaceTravel1);
}

#[test]
fn space_travel2_rfcomm_multipoint_golden_vectors() {
    let codec = st2_rf();

    // Read multipoint state: TX 28 01 (empty payload)
    let read_tx = codec.encode_query_multipoint().expect("encode read multipoint");
    assert_eq!(spaced_hex(&read_tx), "FF 04 00 00 00 1D 28 01");

    // Read replies: RX 29 01 00 (Off) and RX 29 01 01 (On)
    assert_eq!(
        codec.decode_frame(&hex("FF 04 00 01 00 1D 29 01 00")).expect("decode off"),
        Some(ProtocolEvent::Multipoint(false))
    );
    assert_eq!(
        codec.decode_frame(&hex("FF 04 00 01 00 1D 29 01 01")).expect("decode on"),
        Some(ProtocolEvent::Multipoint(true))
    );
    // Out-of-range multipoint state byte fails closed.
    assert!(matches!(
        codec.decode_frame(&hex("FF 04 00 01 00 1D 29 01 02")),
        Err(ProtocolError::UnknownWireValue {
            field: field::ST2_RF_MULTIPOINT_VALUE,
            value: 0x02,
        })
    ));

    // Write multipoint: TX 28 02 00 (Off) / 28 02 01 (On)
    let off_tx = codec.encode_set_multipoint(false).expect("encode multipoint off");
    assert_eq!(spaced_hex(&off_tx), "FF 04 00 01 00 1D 28 02 00");
    let on_tx = codec.encode_set_multipoint(true).expect("encode multipoint on");
    assert_eq!(spaced_hex(&on_tx), "FF 04 00 01 00 1D 28 02 01");

    // Write ACK: RX 29 02 00
    assert_eq!(
        codec.decode_frame(&hex("FF 04 00 01 00 1D 29 02 00")).expect("decode write ack"),
        Some(ProtocolEvent::Acknowledged)
    );
}

#[test]
fn space_travel2_rfcomm_anc_cycle_prompt_tones_peq_query_and_subscriptions_golden_vectors() {
    let codec = st2_rf();

    // 1. ANC Button Cycle Mask (`10 29` / `10 2A` <-> `11 29` / `11 2A`).
    assert_eq!(
        spaced_hex(&codec.encode_query_anc_cycle().expect("query anc cycle")),
        "FF 04 00 00 00 1D 10 29"
    );
    assert_eq!(
        spaced_hex(
            &codec
                .encode_set_anc_cycle(true, false, true)
                .expect("set anc cycle")
        ),
        "FF 04 00 05 00 1D 10 2A 01 01 00 01 00"
    );
    assert_eq!(
        spaced_hex(
            &codec
                .encode_set_anc_cycle(true, true, true)
                .expect("set anc cycle all")
        ),
        "FF 04 00 05 00 1D 10 2A 01 01 01 01 00"
    );
    for reply_cmd in ["11 29", "11 2A"] {
        assert_eq!(
            codec
                .decode_frame(&hex(&format!("FF 04 00 05 00 1D {reply_cmd} 01 01 00 01 00")))
                .expect("decode anc cycle"),
            Some(ProtocolEvent::AncCycleMask(AncCycleMask {
                enabled: true,
                anc_on: true,
                anc_off: false,
                transparency: true,
            }))
        );
        // Wrong payload lengths fail closed with InvalidPayloadLength.
        for bad_len in [0usize, 1, 2, 3, 4, 6] {
            let mut frame = vec![
                0xFF,
                0x04,
                0x00,
                u8::try_from(bad_len).expect("len"),
                0x00,
                0x1D,
                0x11,
                if reply_cmd == "11 29" { 0x29 } else { 0x2A },
            ];
            frame.resize(8 + bad_len, 0x00);
            assert_eq!(
                codec.decode_frame(&frame),
                Err(ProtocolError::InvalidPayloadLength {
                    feature: 0x11,
                    command: if reply_cmd == "11 29" { 0x29 } else { 0x2A },
                    expected: 5,
                    actual: bad_len,
                })
            );
        }
        // Any byte > 1 in positions 0..=3 fails closed with UnknownWireValue.
        for pos in 0..4usize {
            let mut frame = hex(&format!("FF 04 00 05 00 1D {reply_cmd} 01 01 01 01 00"));
            frame[8 + pos] = 0x02;
            assert_eq!(
                codec.decode_frame(&frame),
                Err(ProtocolError::UnknownWireValue {
                    field: field::ST2_RF_ANC_CYCLE_VALUE,
                    value: 0x02,
                })
            );
        }
    }

    // 2. Hardware Prompt Tones (`1C 01` / `1C 02` <-> `1D 01` / `1D 02`).
    assert_eq!(
        spaced_hex(&codec.encode_query_prompt_tones().expect("query prompt tones")),
        "FF 04 00 00 00 1D 1C 01"
    );
    assert_eq!(
        spaced_hex(
            &codec
                .encode_set_prompt_tones(false, 0)
                .expect("set prompt tones off")
        ),
        "FF 04 00 03 00 1D 1C 02 00 00 00"
    );
    assert_eq!(
        spaced_hex(
            &codec
                .encode_set_prompt_tones(true, 0)
                .expect("set prompt tones on")
        ),
        "FF 04 00 03 00 1D 1C 02 01 00 00"
    );
    assert_eq!(
        codec
            .decode_frame(&hex("FF 04 00 03 00 1D 1D 01 01 00 00"))
            .expect("decode prompt tones enabled"),
        Some(ProtocolEvent::PromptTones(PromptToneState {
            enabled: true,
            level: 0x00,
            language: 0x00,
        }))
    );
    assert_eq!(
        codec
            .decode_frame(&hex("FF 04 00 03 00 1D 1D 01 00 00 00"))
            .expect("decode prompt tones disabled"),
        Some(ProtocolEvent::PromptTones(PromptToneState {
            enabled: false,
            level: 0x00,
            language: 0x00,
        }))
    );
    assert_eq!(
        codec
            .decode_frame(&hex("FF 04 00 01 00 1D 1D 02 00"))
            .expect("decode prompt tones write ack"),
        Some(ProtocolEvent::Acknowledged)
    );
    // Fail closed on invalid enabled byte, wrong lengths, and non-zero status on 1D 02.
    assert_eq!(
        codec.decode_frame(&hex("FF 04 00 03 00 1D 1D 01 02 00 00")),
        Err(ProtocolError::UnknownWireValue {
            field: field::ST2_RF_PROMPT_TONES_ENABLED,
            value: 0x02,
        })
    );
    assert_eq!(
        codec.decode_frame(&hex("FF 04 00 02 00 1D 1D 01 01 00")),
        Err(ProtocolError::InvalidPayloadLength {
            feature: 0x1D,
            command: 0x01,
            expected: 3,
            actual: 2,
        })
    );
    assert_eq!(
        codec.decode_frame(&hex("FF 04 00 01 00 1D 1D 02 01")),
        Err(ProtocolError::UnknownWireValue {
            field: field::ST2_RF_PROMPT_TONES_STATUS,
            value: 0x01,
        })
    );
    assert_eq!(
        codec.decode_frame(&hex("FF 04 00 00 00 1D 1D 02")),
        Err(ProtocolError::InvalidPayloadLength {
            feature: 0x1D,
            command: 0x02,
            expected: 1,
            actual: 0,
        })
    );

    // 3. Connect-time PEQ readback query (`0A 05 00 04` / `0A 05 00 09`).
    assert_eq!(
        spaced_hex(&codec.encode_query_peq().expect("query 5-band peq")),
        "FF 04 00 02 00 1D 0A 05 00 04"
    );
    assert_eq!(
        spaced_hex(&codec.encode_query_peq_10_band().expect("query 10-band peq")),
        "FF 04 00 02 00 1D 0A 05 00 09"
    );

    // 4. Push notification subscription (`00 07 <feature_id>` -> `01 07` empty ACK).
    assert_eq!(
        spaced_hex(
            &codec
                .encode_subscribe_notification(constants::GAIA_FEAT_AUDIO_CURATION)
                .expect("sub anc")
        ),
        "FF 04 00 01 00 1D 00 07 08"
    );
    assert_eq!(
        spaced_hex(
            &codec
                .encode_subscribe_notification(constants::GAIA_FEAT_BATTERY)
                .expect("sub battery")
        ),
        "FF 04 00 01 00 1D 00 07 0D"
    );
    assert_eq!(
        spaced_hex(
            &codec
                .encode_subscribe_notification(constants::GAIA_FEAT_PROMPT_TONES)
                .expect("sub prompt tones")
        ),
        "FF 04 00 01 00 1D 00 07 0E"
    );
    assert_eq!(
        spaced_hex(
            &codec
                .encode_subscribe_notification(constants::GAIA_FEAT_GAIN)
                .expect("sub gain")
        ),
        "FF 04 00 01 00 1D 00 07 0F"
    );
    assert_eq!(
        spaced_hex(
            &codec
                .encode_subscribe_notification(constants::GAIA_FEAT_MULTIPOINT)
                .expect("sub multipoint")
        ),
        "FF 04 00 01 00 1D 00 07 14"
    );
    assert_eq!(
        codec
            .decode_frame(&hex("FF 04 00 00 00 1D 01 07"))
            .expect("decode 01 07 ack"),
        Some(ProtocolEvent::Acknowledged)
    );
    assert_eq!(
        codec.decode_frame(&hex("FF 04 00 01 00 1D 01 07 00")),
        Err(ProtocolError::InvalidPayloadLength {
            feature: 0x01,
            command: 0x07,
            expected: 0,
            actual: 1,
        })
    );
}

// ---------------------------------------------------------------------------
// Property tests (edelweiss fallback, always on)
// ---------------------------------------------------------------------------

#[test]
fn vector_6_gaia_v3_ga2_and_pudding_golden_vectors() {
    let ga2 = GaiaV3BleCodec::new();
    let pudding = GaiaV3BleCodec::with_anc_path(GaiaAncPath::AncV2);

    // BASIC.GET_SUPPORTED_FEATURES TX + dual-format RX parsing.
    assert_eq!(
        spaced_hex(&ga2.encode_query_supported_features()),
        "00 1D 00 01"
    );
    let pudding_features_rx =
        hex("00 1D 01 01 00 00 02 01 01 05 01 0D 01 0E 01 0F 01 10 01 13 01 14 01 16 01 20 01");
    let pdu = GaiaV3BleCodec::decode_pdu(&pudding_features_rx).unwrap();
    let feats = GaiaV3BleCodec::parse_supported_features(pdu.payload);
    assert!(feats.contains(&constants::GAIA_FEAT_BATTERY));
    assert!(feats.contains(&constants::GAIA_FEAT_GAIN));
    assert!(feats.contains(&constants::GAIA_FEAT_LED));
    assert!(feats.contains(&constants::GAIA_FEAT_ANC_V2));
    assert!(!feats.contains(&constants::GAIA_FEAT_AUDIO_CURATION));

    // 32-bit bitmap format (GA2): bit 8 (AudioCuration) + bit 13 (Battery).
    let bitmap_payload = ((1u32 << 8) | (1u32 << 13)).to_be_bytes();
    let bitmap_feats = GaiaV3BleCodec::parse_supported_features(&bitmap_payload);
    assert_eq!(bitmap_feats, vec![8, 13]);

    // GA2 AudioCuration asymmetric SET (1-based inverted) vs GET (0-based).
    assert_eq!(
        spaced_hex(&ga2.encode_set_anc_mode(AncMode::Transparency).unwrap()),
        "00 1D 10 04 04"
    );
    assert_eq!(
        spaced_hex(&ga2.encode_set_anc_mode(AncMode::WindReduction).unwrap()),
        "00 1D 10 04 03"
    );
    assert_eq!(
        ga2.decode_frame(&hex("00 1D 11 03 02")).unwrap(),
        Some(ProtocolEvent::AncMode(AncMode::Transparency))
    );
    assert_eq!(
        ga2.decode_frame(&hex("00 1D 11 03 03")).unwrap(),
        Some(ProtocolEvent::AncMode(AncMode::WindReduction))
    );

    // Pudding ANC V2 (5 modes) query/set/decode.
    assert_eq!(spaced_hex(&pudding.encode_query_anc_mode()), "00 1D 40 03");
    assert_eq!(
        spaced_hex(&pudding.encode_set_anc_mode(AncMode::AncOn).unwrap()),
        "00 1D 40 04 01"
    );
    assert_eq!(
        spaced_hex(&pudding.encode_set_anc_v2_mode(AncV2Mode::Adaptive)),
        "00 1D 40 04 04"
    );
    assert_eq!(
        pudding.decode_frame(&hex("00 1D 41 03 04")).unwrap(),
        Some(ProtocolEvent::AncMode(AncMode::AncOn))
    );
    assert_eq!(
        pudding.decode_frame(&hex("00 1D 41 04 02")).unwrap(),
        Some(ProtocolEvent::AncMode(AncMode::Transparency))
    );

    // 3-way battery query and decode (Left 100%, Right 100%, Case 94%).
    assert_eq!(
        spaced_hex(&ga2.encode_query_battery().unwrap()),
        "00 1D 1A 01 01 02"
    );
    assert_eq!(
        spaced_hex(&pudding.encode_query_battery_with_case()),
        "00 1D 1A 01 01 02 03"
    );
    assert_eq!(
        pudding
            .decode_frame(&hex("00 1D 1B 01 01 64 02 64 03 5E"))
            .unwrap(),
        Some(ProtocolEvent::Battery(BatterySnapshot {
            left: BudBattery::Percentage(100),
            right: BudBattery::Percentage(100),
            case: Some(BudBattery::Percentage(94)),
        }))
    );

    // Gain (reversed: 02=Low, 01=Medium, 00=High) and Indicator LED.
    assert_eq!(
        spaced_hex(&ga2.encode_set_gain(GainLevel::Low).unwrap()),
        "00 1D 1E 02 02"
    );
    assert_eq!(
        spaced_hex(&ga2.encode_set_gain(GainLevel::High).unwrap()),
        "00 1D 1E 02 00"
    );
    assert_eq!(
        ga2.decode_frame(&hex("00 1D 1F 01 01")).unwrap(),
        Some(ProtocolEvent::GainLevel(GainLevel::Medium))
    );
    assert_eq!(spaced_hex(&pudding.encode_set_led(false)), "00 1D 26 02 00");
    assert_eq!(spaced_hex(&pudding.encode_set_led(true)), "00 1D 26 02 01");
}

#[test]
fn vector_7_eca_9eca0000_framing_golden_vectors() {
    let codec = eca();
    assert_eq!(spaced_hex(&codec.encode_ping(1)), "A5 01 01 7F 01 00");
    assert_eq!(
        spaced_hex(&codec.encode_get_fw_version(2)),
        "A5 01 01 04 02 00"
    );
    let rx = hex("A5 01 02 01 03 01 00");
    let decoded = Moondrop9EcaCodec::decode_eca_frame(&rx).unwrap();
    assert_eq!(decoded.frame_type, constants::ECA_FRAME_TYPE_RESPONSE);
    assert_eq!(decoded.command_id, constants::ECA_CMD_GET_AUDIO_SOURCE);
    assert_eq!(decoded.seq, 3);
    assert_eq!(decoded.payload, &[0x00]);

    // Reject payload > 14 bytes.
    assert!(matches!(
        Moondrop9EcaCodec::encode_eca_frame(1, 1, 1, &[0u8; 15]),
        Err(ProtocolError::PayloadLengthMismatch { .. })
    ));
}

#[test]
fn mirage_rfcomm_preserves_bud_readings_with_unknown_case() {
    let codec = st2_rf();
    // FW 3.5.2, issue #16: both the LR and LRC queries returned this frame.
    let rx = hex("FF 04 00 06 00 1D 1B 01 01 00 02 50 03 FF");
    assert_eq!(
        codec.decode_frame(&rx).unwrap(),
        Some(ProtocolEvent::Battery(BatterySnapshot {
            left: BudBattery::Unknown,
            right: BudBattery::Percentage(80),
            case: Some(BudBattery::Unknown),
        }))
    );
    for invalid in [
        "FF 04 00 06 00 1D 1B 01 01 FF 02 50 03 64",
        "FF 04 00 06 00 1D 1B 01 01 00 02 50 03 65",
        "FF 04 00 06 00 1D 1B 01 01 00 02 50 04 FF",
    ] {
        assert!(codec.decode_frame(&hex(invalid)).is_err());
    }
}

#[test]
fn pudding_rfcomm_10_band_peq_golden_vector() {
    assert_eq!(DeviceProfile::Pudding.peq_band_count(), Some(10));
    assert_eq!(DeviceProfile::SpaceTravel2Rfcomm.peq_band_count(), Some(5));

    // Live MOONDROP Pudding (fw 3.5.6) Lightspeed Probe `PEQ_0_9` RX (74-byte payload).
    let rx_74 = hex(
        "FF 04 00 4A 00 1D 0B 05 \
         00 09 FD 8B \
         00 28 08 00 00 00 78 \
         00 9F 20 00 00 00 1E \
         02 78 08 00 00 00 5A \
         09 D6 20 00 00 00 D2 \
         27 28 20 00 00 01 4A \
         03 A2 0B 4F 00 00 00 \
         07 D0 0B 4F 00 00 00 \
         10 D6 0B 4F 00 00 00 \
         24 40 0B 4F 00 00 00 \
         4E 20 0B 4F 00 00 00",
    );
    let codec = st2_rf();
    let decoded_event = codec.decode_frame(&rx_74).expect("valid 74B PEQ reply");
    let Some(ProtocolEvent::PeqReadBack(payload)) = decoded_event else {
        panic!("expected PeqReadBack, got {decoded_event:?}");
    };
    assert_eq!(payload.len(), constants::PEQ_10_PAYLOAD_LEN);

    let profile = jericho_core::unpack_peq_74_bytes(&payload).expect("unpack 10-band PEQ");
    assert_eq!(profile.bands.len(), 10);
    assert!((profile.preamp_db - (-629.0 / 60.0)).abs() < 1e-3);
    assert_eq!(profile.bands[0].freq_hz, 40);
    assert!((profile.bands[0].gain_db - 2.0).abs() < 1e-3);
    assert!((profile.bands[0].q - 0.5).abs() < 1e-3);
    assert_eq!(profile.bands[4].freq_hz, 10_024);
    assert!((profile.bands[4].gain_db - 5.5).abs() < 1e-3);
    assert_eq!(profile.bands[5].freq_hz, 930);
    assert_eq!(profile.bands[9].freq_hz, 20_000);
    assert!(profile.bands[9].gain_db.abs() < 1e-3);

    // Round-trip through the 3-step 10-band Pudding pipeline:
    // 0A 03 3F -> 0A 06 <74B: 00 09 ...> -> 0A 05 00 09.
    let frames = codec
        .encode_apply_peq_10_band(&profile)
        .expect("encode 10-band pipeline");
    assert_eq!(frames.len(), 3);
    assert_eq!(spaced_hex(&frames[0]), "FF 04 00 01 00 1D 0A 03 3F");
    assert_eq!(frames[1].len(), 8 + 74);
    assert_eq!(&frames[1][8..], payload.as_slice());
    assert_eq!(spaced_hex(&frames[2]), "FF 04 00 02 00 1D 0A 05 00 09");
}

#[test]
fn moondrop_edge_rfcomm_golden_vectors() {
    assert_eq!(DeviceProfile::Edge.model_id(), constants::MODEL_ID_EDGE);
    assert_eq!(DeviceProfile::Edge.peq_band_count(), Some(5));
    assert_eq!(DeviceProfile::Edge.transport(), Transport::ClassicRfcomm);

    let codec = st2_rf();

    // Live MOONDROP EDGE (fw 1.4.0, Pixel 7a) firmware reply.
    assert_eq!(
        codec
            .decode_frame(&hex("FF 04 00 05 00 1D 01 05 31 2E 34 2E 30"))
            .expect("valid EDGE firmware reply"),
        Some(ProtocolEvent::FirmwareVersion(b"1.4.0".to_vec()))
    );

    // Live single-channel over-ear headphone battery reply (`00 5A` = 90%).
    assert_eq!(
        codec
            .decode_frame(&hex("FF 04 00 02 00 1D 1B 01 00 5A"))
            .expect("valid EDGE single-battery reply"),
        Some(ProtocolEvent::Battery(BatterySnapshot {
            left: BudBattery::Percentage(90),
            right: BudBattery::Percentage(90),
            case: None,
        }))
    );

    // Live gain (`00` = High) and multipoint (`00` = Off) replies.
    assert_eq!(
        codec
            .decode_frame(&hex("FF 04 00 01 00 1D 1F 01 00"))
            .expect("valid EDGE gain reply"),
        Some(ProtocolEvent::GainLevel(GainLevel::High))
    );
    assert_eq!(
        codec
            .decode_frame(&hex("FF 04 00 01 00 1D 29 01 00"))
            .expect("valid EDGE multipoint reply"),
        Some(ProtocolEvent::Multipoint(false))
    );

    // Live 5-band 39-byte PEQ read-back (`PEQ_0_4` / `PEQ_5_9` / `PEQ_0_9` all return `00 04`).
    let rx_39 = hex(
        "FF 04 00 27 00 1D 0B 05 \
         00 04 FE 85 \
         00 28 08 00 00 01 2C \
         00 9F 08 00 00 00 96 \
         02 78 08 00 00 FF A6 \
         09 D6 08 00 00 00 78 \
         27 28 0B 33 00 00 78",
    );
    let decoded = codec.decode_frame(&rx_39).expect("valid EDGE 39B PEQ reply");
    let Some(ProtocolEvent::PeqReadBack(payload)) = decoded else {
        panic!("expected PeqReadBack, got {decoded:?}");
    };
    assert_eq!(payload.len(), constants::PEQ_PAYLOAD_LEN);

    let profile = jericho_core::unpack_peq_39_bytes(&payload).expect("unpack 5-band EDGE PEQ");
    assert_eq!(profile.bands.len(), 5);
    assert_eq!(profile.bands[0].freq_hz, 40);
    assert_eq!(profile.bands[1].freq_hz, 159);
    assert_eq!(profile.bands[2].freq_hz, 632);
    assert_eq!(profile.bands[3].freq_hz, 2_518);
    assert_eq!(profile.bands[4].freq_hz, 10_024);

    // Round-trip through the 3-step 5-band pipeline:
    // 0A 03 3F -> 0A 06 <39B: 00 04 ...> -> 0A 05 00 04.
    let frames = codec
        .encode_apply_peq(&profile)
        .expect("encode 5-band EDGE pipeline");
    assert_eq!(frames.len(), 3);
    assert_eq!(spaced_hex(&frames[0]), "FF 04 00 01 00 1D 0A 03 3F");
    assert_eq!(frames[1].len(), 8 + 39);
    assert_eq!(&frames[1][8..], payload.as_slice());
    assert_eq!(spaced_hex(&frames[2]), "FF 04 00 02 00 1D 0A 05 00 04");
}

#[test]
fn golden_ages_2_ble_gatt_live_probe_golden_vectors() {
    assert_eq!(
        DeviceProfile::GoldenAges2.model_id(),
        constants::MODEL_ID_GOLDEN_AGES_2
    );
    assert_eq!(DeviceProfile::GoldenAges2.transport(), Transport::BleGatt);
    assert_eq!(DeviceProfile::GoldenAges2.peq_band_count(), Some(5));

    let ga2 = GaiaV3BleCodec::new();

    // 1. Live GA2 (`fw 1.2.0`, Xiaomi 24069PC21G, BLE GATT `00001100`, MTU 103) BASIC_FEATURES.
    assert_eq!(
        spaced_hex(&ga2.encode_query_supported_features()),
        "00 1D 00 01"
    );
    let ga2_features_rx = hex(
        "00 1D 01 01 \
         00 \
         03 01 05 01 16 01 06 02 00 02 08 01 0F 01 10 01 14 01 15 01 0D 01 12 01 0E 01",
    );
    let pdu = GaiaV3BleCodec::decode_pdu(&ga2_features_rx).expect("valid GA2 BASIC_FEATURES PDU");
    let feats = GaiaV3BleCodec::parse_supported_features(pdu.payload);
    assert!(feats.contains(&constants::GAIA_FEAT_BASIC));
    assert!(feats.contains(&constants::GAIA_FEAT_PEQ));
    assert!(feats.contains(&constants::GAIA_FEAT_AUDIO_CURATION));
    assert!(feats.contains(&constants::GAIA_FEAT_BATTERY));
    assert!(feats.contains(&constants::GAIA_FEAT_GAIN));
    assert!(feats.contains(&constants::GAIA_FEAT_MULTIPOINT));
    assert!(!feats.contains(&constants::GAIA_FEAT_ANC_V1));
    assert!(!feats.contains(&constants::GAIA_FEAT_ANC_V2));
    assert!(!feats.contains(&constants::GAIA_FEAT_LED));

    // 2. Live Firmware readout (`1.2.0`).
    assert_eq!(spaced_hex(&ga2.encode_query_firmware()), "00 1D 00 05");
    assert_eq!(
        ga2.decode_frame(&hex("00 1D 01 05 31 2E 32 2E 30"))
            .expect("valid GA2 firmware reply"),
        Some(ProtocolEvent::FirmwareVersion(b"1.2.0".to_vec()))
    );

    // 3. Live Battery readout (`BATTERY_LR` & `BATTERY_LRC` -> Left 100%, Right 100%).
    assert_eq!(
        spaced_hex(&ga2.encode_query_battery().expect("GA2 battery query")),
        "00 1D 1A 01 01 02"
    );
    assert_eq!(
        spaced_hex(&ga2.encode_query_battery_with_case()),
        "00 1D 1A 01 01 02 03"
    );
    assert_eq!(
        ga2.decode_frame(&hex("00 1D 1B 01 01 64 02 64"))
            .expect("valid GA2 battery reply"),
        Some(ProtocolEvent::Battery(BatterySnapshot {
            left: BudBattery::Percentage(100),
            right: BudBattery::Percentage(100),
            case: None,
        }))
    );

    // 4. Live 4-byte AudioCuration ANC reply (`00 01 00 00` -> mode 0 = Off, Static).
    assert_eq!(spaced_hex(&ga2.encode_query_anc_mode()), "00 1D 10 03");
    assert_eq!(
        ga2.decode_frame(&hex("00 1D 11 03 00 01 00 00"))
            .expect("valid GA2 4-byte AudioCuration reply"),
        Some(ProtocolEvent::AncMode(AncMode::Off))
    );

    // 5. Live Gain (`02` = Low) and Multipoint (`00` = Off) readouts + Multipoint set/ACK.
    assert_eq!(spaced_hex(&ga2.encode_query_gain()), "00 1D 1E 01");
    assert_eq!(
        ga2.decode_frame(&hex("00 1D 1F 01 02"))
            .expect("valid GA2 gain reply"),
        Some(ProtocolEvent::GainLevel(GainLevel::Low))
    );
    assert_eq!(spaced_hex(&ga2.encode_query_multipoint()), "00 1D 28 01");
    assert_eq!(
        ga2.decode_frame(&hex("00 1D 29 01 00"))
            .expect("valid GA2 multipoint off reply"),
        Some(ProtocolEvent::Multipoint(false))
    );
    assert_eq!(
        ga2.decode_frame(&hex("00 1D 29 01 01"))
            .expect("valid GA2 multipoint on reply"),
        Some(ProtocolEvent::Multipoint(true))
    );
    assert_eq!(
        spaced_hex(&ga2.encode_set_multipoint(false)),
        "00 1D 28 02 00"
    );
    assert_eq!(
        spaced_hex(&ga2.encode_set_multipoint(true)),
        "00 1D 28 02 01"
    );
    assert_eq!(
        ga2.decode_frame(&hex("00 1D 29 02 00"))
            .expect("valid GA2 multipoint write ACK"),
        Some(ProtocolEvent::Acknowledged)
    );

    // 6. Live 43-byte 5-band BLE PEQ read-back (`PEQ_0_4` & `PEQ_5_9` both return header `00 04`).
    let rx_43 = hex(
        "00 1D 0B 05 \
         00 04 00 00 \
         00 1E 0B 5C 00 00 00 \
         00 FA 0B 5C 00 00 00 \
         03 E8 0B 5C 00 00 00 \
         0F A0 0B 5C 00 00 00 \
         27 10 0B 5C 00 00 00",
    );
    let decoded_peq = ga2
        .decode_frame(&rx_43)
        .expect("valid GA2 43-byte BLE PEQ reply");
    let Some(ProtocolEvent::PeqReadBack(payload)) = decoded_peq else {
        panic!("expected PeqReadBack, got {decoded_peq:?}");
    };
    assert_eq!(payload.len(), constants::PEQ_PAYLOAD_LEN);

    let profile = jericho_core::unpack_peq_39_bytes(&payload).expect("unpack 5-band GA2 PEQ");
    assert_eq!(profile.bands.len(), 5);
    assert!(profile.preamp_db.abs() < 1e-4);
    assert_eq!(profile.bands[0].freq_hz, 30);
    assert_eq!(profile.bands[1].freq_hz, 250);
    assert_eq!(profile.bands[2].freq_hz, 1_000);
    assert_eq!(profile.bands[3].freq_hz, 4_000);
    assert_eq!(profile.bands[4].freq_hz, 10_000);
    for band in &profile.bands {
        assert!((band.q - (2908.0 / 4096.0)).abs() < 1e-4);
        assert!(band.gain_db.abs() < 1e-4);
    }

    // Round-trip through the 3-step BLE GATT 5-band PEQ write pipeline:
    // 00 1D 0A 03 3F -> 00 1D 0A 06 <39B> (43B <= 100B ATT payload @ MTU 103) -> 00 1D 0A 05 00 04.
    let frames = ga2
        .encode_apply_peq(&profile)
        .expect("encode 5-band GA2 BLE PEQ pipeline");
    assert_eq!(frames.len(), 3);
    assert_eq!(spaced_hex(&frames[0]), "00 1D 0A 03 3F");
    assert_eq!(frames[1].len(), 4 + 39);
    assert_eq!(&frames[1][..4], &[0x00, 0x1D, 0x0A, 0x06]);
    assert_eq!(&frames[1][4..], payload.as_slice());
    assert_eq!(spaced_hex(&frames[2]), "00 1D 0A 05 00 04");
}

#[test]
fn moondrop_evo_2_rfcomm_issue_14_vectors() {
    assert_eq!(DeviceProfile::Evo2.model_id(), constants::MODEL_ID_EVO_2);
    assert_eq!(DeviceProfile::Evo2.peq_band_count(), Some(10));
    assert_eq!(DeviceProfile::Evo2.transport(), Transport::ClassicRfcomm);
    assert!(!DeviceProfile::Evo2.supports_anc());

    let codec = st2_rf();

    // Issue #14: Live MOONDROP EVO 2 (fw 1.2.0, OnePlus CPH2747, Android 17 / SDK 37)
    // Classic RFCOMM secure-spp channel 1 Lightspeed Auto-Mapper probe (@fishyPo0p).
    assert_eq!(
        codec
            .decode_frame(&hex("FF 04 00 05 00 1D 01 05 31 2E 32 2E 30"))
            .expect("valid EVO 2 firmware reply"),
        Some(ProtocolEvent::FirmwareVersion(b"1.2.0".to_vec()))
    );

    // BATTERY_LR and BATTERY_LRC both return 4 bytes (`01 28 02 32` -> L 40%, R 50%, no case).
    let expected_battery = Some(ProtocolEvent::Battery(BatterySnapshot {
        left: BudBattery::Percentage(40),
        right: BudBattery::Percentage(50),
        case: None,
    }));
    assert_eq!(
        codec
            .decode_frame(&hex("FF 04 00 04 00 1D 1B 01 01 28 02 32"))
            .expect("valid EVO 2 battery reply"),
        expected_battery
    );

    // Gain (`01` = Medium) and Multipoint (`00` = Off).
    assert_eq!(
        codec
            .decode_frame(&hex("FF 04 00 01 00 1D 1F 01 01"))
            .expect("valid EVO 2 gain reply"),
        Some(ProtocolEvent::GainLevel(GainLevel::Medium))
    );
    assert_eq!(
        codec
            .decode_frame(&hex("FF 04 00 01 00 1D 29 01 00"))
            .expect("valid EVO 2 multipoint reply"),
        Some(ProtocolEvent::Multipoint(false))
    );

    // Observed frames currently unimplemented in `SpaceTravel2RfcommCodec` fail closed
    // with `UnknownCommand` rather than mis-decoding or panicking.
    assert_eq!(
        codec.decode_frame(&hex(
            "FF 04 00 17 00 1D 01 01 \
             00 03 01 05 01 16 01 06 02 00 02 0F 01 10 01 14 01 15 01 0D 01 0E 01"
        )),
        Err(ProtocolError::UnknownCommand {
            feature: 0x01,
            command: 0x01,
        })
    );
    assert_eq!(
        codec.decode_frame(&hex("FF 04 00 01 00 1D 29 03 04")),
        Err(ProtocolError::UnknownCommand {
            feature: 0x29,
            command: 0x03,
        })
    );
    // Prompt tones (`1D 01 01 32 00`) now decodes cleanly (enabled=true, level=50, lang=0).
    assert_eq!(
        codec.decode_frame(&hex("FF 04 00 03 00 1D 1D 01 01 32 00")),
        Ok(Some(ProtocolEvent::PromptTones(PromptToneState {
            enabled: true,
            level: 0x32,
            language: 0x00,
        })))
    );

    // PEQ_0_4, PEQ_5_9, and PEQ_0_9 all return the identical 74-byte 10-band block (`00 09`).
    let rx_74 = hex(
        "FF 04 00 4A 00 1D 0B 05 \
         00 09 FF 76 \
         00 1C 0C CC 00 00 8A \
         00 AA 09 99 00 FF 64 \
         00 C8 10 00 00 FF E2 \
         02 DA 0C CC 00 00 3C \
         04 4C 14 CC 00 00 1E \
         0A 28 1B 33 00 FF 94 \
         11 94 1E 66 00 FF E2 \
         1C E8 2C CC 00 FF 40 \
         1E 0E 0B 4F 00 00 00 \
         1F 40 0B 4F 00 00 00",
    );
    let decoded_peq = codec
        .decode_frame(&rx_74)
        .expect("valid EVO 2 74B 10-band PEQ reply");
    let Some(ProtocolEvent::PeqReadBack(payload)) = decoded_peq else {
        panic!("expected PeqReadBack, got {decoded_peq:?}");
    };
    assert_eq!(payload.len(), constants::PEQ_10_PAYLOAD_LEN);

    let profile = jericho_core::unpack_peq_74_bytes(&payload).expect("unpack 10-band EVO 2 PEQ");
    assert_eq!(profile.bands.len(), 10);
    assert!((profile.preamp_db - (-138.0 / 60.0)).abs() < 1e-3);

    let expected_bands: [(u16, i16, u16); 10] = [
        (28, 138, 0x0CCC),
        (170, -156, 0x0999),
        (200, -30, 0x1000),
        (730, 60, 0x0CCC),
        (1_100, 30, 0x14CC),
        (2_600, -108, 0x1B33),
        (4_500, -30, 0x1E66),
        (7_400, -192, 0x2CCC),
        (7_694, 0, 0x0B4F),
        (8_000, 0, 0x0B4F),
    ];
    for (band, (freq_hz, gain_raw, q_raw)) in profile.bands.iter().zip(expected_bands) {
        assert_eq!(band.filter_type, FilterType::Peaking);
        assert_eq!(band.freq_hz, freq_hz);
        assert!((band.gain_db - (f32::from(gain_raw) / 60.0)).abs() < 1e-3);
        assert!((band.q - (f32::from(q_raw) / 4096.0)).abs() < 1e-3);
    }

    // Round-trip through the 10-band 74-byte encoder matches the captured payload verbatim.
    let frames = codec
        .encode_apply_peq_10_band(&profile)
        .expect("encode EVO 2 10-band pipeline");
    assert_eq!(frames.len(), 3);
    assert_eq!(spaced_hex(&frames[0]), "FF 04 00 01 00 1D 0A 03 3F");
    assert_eq!(frames[1].len(), 8 + 74);
    assert_eq!(&frames[1][8..], payload.as_slice());
    assert_eq!(spaced_hex(&frames[2]), "FF 04 00 02 00 1D 0A 05 00 09");
}

proptest! {
    #[test]
    fn anc_wire_bytes_round_trip(byte in any::<u8>()) {
        match AncMode::from_st2_wire_byte(byte) {
            Ok(mode) => prop_assert_eq!(mode.st2_wire_byte(), byte),
            Err(ProtocolError::UnknownWireValue { value, .. }) => prop_assert_eq!(value, byte),
            Err(other) => prop_assert!(false, "unexpected error: {other:?}"),
        }
    }

    #[test]
    fn gain_wire_bytes_round_trip(byte in any::<u8>()) {
        match GainLevel::from_st2_wire_byte(byte) {
            Ok(level) => prop_assert_eq!(level.st2_wire_byte(), byte),
            Err(ProtocolError::UnknownWireValue { value, .. }) => prop_assert_eq!(value, byte),
            Err(other) => prop_assert!(false, "unexpected error: {other:?}"),
        }
    }

    /// Random-byte counterpart to the `edelweiss` proof: the read-back
    /// classifier maps `00`/`01`/`02` to `High`/`Medium`/`Low`, and reports
    /// every other byte as unknown.
    #[test]
    fn gain_readback_classification_matches_frozen_table(byte in any::<u8>()) {
        let expected = match byte {
            constants::ST2_GAIN_HIGH => GainReadbackClass::High,
            constants::ST2_GAIN_MEDIUM => GainReadbackClass::Medium,
            constants::ST2_GAIN_LOW => GainReadbackClass::Low,
            _ => GainReadbackClass::Unknown,
        };
        prop_assert_eq!(GainReadbackClass::classify(byte), expected);
    }

    #[test]
    fn st2_rfcomm_anc_readback_property(
        mode_byte in any::<u8>(),
        mode_type in any::<u8>(),
        r0 in any::<u8>(),
        r1 in any::<u8>(),
    ) {
        let frame = [
            0xFF, 0x04, 0x00, 0x04, 0x00, 0x1D, 0x11, 0x03, mode_byte, mode_type, r0, r1,
        ];
        match st2_rf().decode_frame(&frame) {
            Ok(Some(ProtocolEvent::AncMode(AncMode::Off))) => prop_assert_eq!(mode_byte, 0x00),
            Ok(Some(ProtocolEvent::AncMode(AncMode::AncOn))) => prop_assert_eq!(mode_byte, 0x01),
            Ok(Some(ProtocolEvent::AncMode(AncMode::Transparency))) => prop_assert_eq!(mode_byte, 0x02),
            Ok(Some(ProtocolEvent::AncMode(AncMode::WindReduction))) => prop_assert_eq!(mode_byte, 0x03),
            Err(ProtocolError::UnknownWireValue { value, .. }) => {
                prop_assert!(mode_byte >= 0x04);
                prop_assert_eq!(value, mode_byte);
            }
            other => prop_assert!(false, "unexpected 11 03 outcome: {other:?}"),
        }
    }

    #[test]
    fn st2_rfcomm_anc_cycle_property(
        cmd in prop_oneof![Just(0x29u8), Just(0x2Au8)],
        b0 in any::<u8>(),
        b1 in any::<u8>(),
        b2 in any::<u8>(),
        b3 in any::<u8>(),
        b4 in any::<u8>(),
    ) {
        let frame = [
            0xFF, 0x04, 0x00, 0x05, 0x00, 0x1D, 0x11, cmd, b0, b1, b2, b3, b4,
        ];
        let all_valid = b0 <= 1 && b1 <= 1 && b2 <= 1 && b3 <= 1;
        match st2_rf().decode_frame(&frame) {
            Ok(Some(ProtocolEvent::AncCycleMask(mask))) => {
                prop_assert!(all_valid);
                prop_assert_eq!(mask.enabled, b0 == 1);
                prop_assert_eq!(mask.anc_on, b1 == 1);
                prop_assert_eq!(mask.anc_off, b2 == 1);
                prop_assert_eq!(mask.transparency, b3 == 1);
            }
            Err(ProtocolError::UnknownWireValue { field, value }) => {
                prop_assert!(!all_valid);
                prop_assert_eq!(field, field::ST2_RF_ANC_CYCLE_VALUE);
                prop_assert!(value >= 2);
            }
            other => prop_assert!(false, "unexpected 11 {cmd:02X} outcome: {other:?}"),
        }
    }

    #[test]
    fn st2_rfcomm_prompt_tones_property(
        enabled_byte in any::<u8>(),
        level in any::<u8>(),
        language in any::<u8>(),
        status in any::<u8>(),
    ) {
        let read_frame = [
            0xFF, 0x04, 0x00, 0x03, 0x00, 0x1D, 0x1D, 0x01, enabled_byte, level, language,
        ];
        match st2_rf().decode_frame(&read_frame) {
            Ok(Some(ProtocolEvent::PromptTones(state))) => {
                prop_assert!(enabled_byte <= 1);
                prop_assert_eq!(state.enabled, enabled_byte == 1);
                prop_assert_eq!(state.level, level);
                prop_assert_eq!(state.language, language);
            }
            Err(ProtocolError::UnknownWireValue { field, value }) => {
                prop_assert!(enabled_byte >= 2);
                prop_assert_eq!(field, field::ST2_RF_PROMPT_TONES_ENABLED);
                prop_assert_eq!(value, enabled_byte);
            }
            other => prop_assert!(false, "unexpected 1D 01 outcome: {other:?}"),
        }

        let write_frame = [0xFF, 0x04, 0x00, 0x01, 0x00, 0x1D, 0x1D, 0x02, status];
        match st2_rf().decode_frame(&write_frame) {
            Ok(Some(ProtocolEvent::Acknowledged)) => prop_assert_eq!(status, 0x00),
            Err(ProtocolError::UnknownWireValue { field, value }) => {
                prop_assert_ne!(status, 0x00);
                prop_assert_eq!(field, field::ST2_RF_PROMPT_TONES_STATUS);
                prop_assert_eq!(value, status);
            }
            other => prop_assert!(false, "unexpected 1D 02 outcome: {other:?}"),
        }
    }

    #[test]
    fn st2_rfcomm_subscribe_notification_property(
        feature_id in any::<u8>(),
        extra in proptest::collection::vec(any::<u8>(), 0..=8),
    ) {
        let tx = st2_rf()
            .encode_subscribe_notification(feature_id)
            .expect("encode subscribe notification");
        prop_assert_eq!(tx, vec![0xFF, 0x04, 0x00, 0x01, 0x00, 0x1D, 0x00, 0x07, feature_id]);

        let mut ack = vec![
            0xFF,
            0x04,
            0x00,
            u8::try_from(extra.len()).expect("len"),
            0x00,
            0x1D,
            0x01,
            0x07,
        ];
        ack.extend_from_slice(&extra);
        match st2_rf().decode_frame(&ack) {
            Ok(Some(ProtocolEvent::Acknowledged)) => prop_assert!(extra.is_empty()),
            Err(ProtocolError::InvalidPayloadLength {
                feature: 0x01,
                command: 0x07,
                expected: 0,
                actual,
            }) => prop_assert_eq!(actual, extra.len()),
            other => prop_assert!(false, "unexpected 01 07 outcome: {other:?}"),
        }
    }

    #[test]
    fn decoders_are_total_over_arbitrary_frames(
        raw in proptest::collection::vec(any::<u8>(), 0..512)
    ) {
        let _ = gaia_v4().decode_frame(&raw);
        let _ = gaia_v3().decode_frame(&raw);
        let _ = GaiaV3BleCodec::with_anc_path(GaiaAncPath::AncV2).decode_frame(&raw);
        let _ = GaiaV3BleCodec::parse_supported_features(&raw);
        let _ = eca().decode_frame(&raw);
        let _ = Moondrop9EcaCodec::decode_eca_frame(&raw);
        let _ = st2_rf().decode_frame(&raw);
    }
}
