# Protocol Vectors & Wire Reference (`PROTOCOL_VECTORS.md`)

> **AGENT EXECUTION RULE (MILESTONE 0 HARD GATE):**
> Do **NOT** invent, guess, or stub placeholder byte arrays for any field marked `[VERIFY]`.
> 1. All fields marked `[VERIFIED]` are locked and must be enforced in `crates/jericho-core`.
> 2. Before implementing a codec method that depends on a `[VERIFY]` cell, populate that cell from clean-room protocol documentation or a live packet capture (`jericho-cli sniff` / Android GATT dump) against physical hardware.
> 3. Every vector in **Section 5** must map 1:1 to a deterministic unit test in `crates/jericho-core/tests/protocol_vectors.rs`.

---

## 1. Transport & Service Discovery Fingerprints

`DeviceSession::new_from_fingerprint` routes devices strictly by discovered service UUIDs and Classic BT SDP records—never by advertised device name alone.

### 1.1 Space Travel (Gen 1 — BT 5.3, Qualcomm SoC)
| Field | Value | Status |
| :--- | :--- | :--- |
| **Model ID** | `moondrop_space_travel_1` | `[VERIFIED]` |
| **Primary Transport** | Classic Bluetooth RFCOMM / SPP | `[VERIFIED]` |
| **RFCOMM Channel** | `16` (`0x10`), fallback to SDP SPP UUID lookup | `[VERIFIED]` |
| **Classic SPP Service UUID** | `00001101-0000-1000-8000-00805F9B34FB` | `[VERIFIED]` |
| **Qualcomm GAIA RFCOMM UUID** | `00001107-D102-11E1-9B23-00025B00A5A5` *(confirm via SDP dump)* | `[VERIFY]` |
| **Negotiated MTU** | `990` bytes | `[VERIFIED]` |
| **Codec Target** | `GaiaV4RfcommCodec` (`Vendor ID: 0x001D` / `29`) | `[VERIFIED]` |

### 1.2 Space Travel 2 (BT 6.0, Bluetrum `BT8932F` SoC) & Golden Ages 2
| Field | Value | Status |
| :--- | :--- | :--- |
| **Model IDs** | `moondrop_space_travel_2`, `moondrop_golden_ages_2` | `[VERIFIED]` |
| **Primary Transport** | BLE GATT | `[VERIFIED]` |
| **Primary GATT Service UUID** | `9ECA0000-XXXX-XXXX-XXXX-XXXXXXXXXXXX` *(prefix `9ECA0000`)* | `[VERIFIED_PREFIX]` / `[VERIFY_FULL_UUID]` |
| **TX Characteristic UUID (Write / WriteNoResp)** | `9ECA0001-XXXX-XXXX-XXXX-XXXXXXXXXXXX` *(confirm via GATT dump)* | `[VERIFY]` |
| **RX Characteristic UUID (Notify)** | `9ECA0002-XXXX-XXXX-XXXX-XXXXXXXXXXXX` *(confirm via GATT dump)* | `[VERIFY]` |
| **Client Characteristic Config (CCCD)** | `00002902-0000-1000-8000-00805F9B34FB` (`0x01, 0x00` enable notify) | `[VERIFIED]` |
| **Codec Target** | `Moondrop9EcaCodec` | `[VERIFIED]` |

### 1.3 Qualcomm GAIA over BLE GATT (Other Qualcomm Moondrop Models)
| Field | Value | Status |
| :--- | :--- | :--- |
| **Primary Transport** | BLE GATT | `[VERIFIED]` |
| **GAIA BLE Service UUID** | `00001100-D102-11E1-9B23-00025B00A5A5` *(confirm via GATT dump)* | `[VERIFY]` |
| **GAIA Command Characteristic (Write)** | `00001101-D102-11E1-9B23-00025B00A5A5` | `[VERIFY]` |
| **GAIA Response Characteristic (Notify)** | `00001102-D102-11E1-9B23-00025B00A5A5` | `[VERIFY]` |
| **Codec Target** | `GaiaV3BleCodec` | `[VERIFIED]` |

> **Classic variant of the same hardware:** the BT8932F-based Space Travel 2 also
> exposes a Classic SPP/RFCOMM control path. It is a **separate profile and
> codec** (`SpaceTravel2RfcommCodec`, §2A), selected explicitly by the user or
> platform. It is not a fallback for the §1.2 BLE path and must never be selected
> from a generic SPP UUID or an advertised device name alone.

### 1.4 Space Travel 2 — Classic SPP/RFCOMM Control Path (Explicit Selection Only)
| Field | Value | Status |
| :--- | :--- | :--- |
| **Model ID (explicit profile)** | `moondrop_space_travel_2_rfcomm` | `[VERIFIED]` |
| **Primary Transport** | Classic Bluetooth SPP / RFCOMM (L2CAP PSM `0x0003`) | `[VERIFIED]` |
| **RFCOMM Server Channel** | `1` (DLCI `3` in the initiating direction) | `[VERIFIED]` |
| **Classic SPP Service UUID** | `00001101-0000-1000-8000-00805F9B34FB` | `[VERIFIED]` |
| **Firmware Observed** | `1.6.0` (ASCII, response payload) | `[VERIFIED]` |
| **Codec Target** | `SpaceTravel2RfcommCodec` (`space_travel_2_rfcomm`) | `[VERIFIED]` |
| **Selection Rule** | Explicit profile selection only; generic SPP + advertised name are insufficient | `[VERIFIED]` |

**Capture evidence (both supplied `btsnoop_hci.log` files; the second is the complete superset of the first):**
- SDP ServiceSearchAttribute response packet `1462` contains the Serial Port service (`19 11 01`), the text `"SPP"` (`25 03 53 50 50`), and the RFCOMM protocol descriptor `36 00 05 19 00 03 08 01` — UUID `0x0003` (RFCOMM) with **server channel `1`**.
- The L2CAP Connection Request for PSM `0x0003` is packet `881`. In this Android capture the RFCOMM channel is carried on the dynamic L2CAP CID `0x0042`; the RFCOMM server channel is nevertheless `1`.
- DLCI `3` (server channel `1`, initiator direction) is established by the SABM at packet `1472` (address `0x0D`, control `0x3F`) and acknowledged by the UA at packet `1474` (address `0x0D`, control `0x73`).
- Firmware `1.6.0` is returned at packet `1527`: `FF 04 00 05 00 1D 01 05 31 2E 36 2E 30`.

---

## 2. Protocol A: Qualcomm GAIA V3/V4 (`GaiaV4RfcommCodec` / `GaiaV3BleCodec`)

Applies to **Space Travel (Gen 1)** and **Moondrop Pudding (`MD-TWS-056`)**.

### 2.1 Frame Envelope Layout

#### TX Frame (`Host -> Earbuds`)
```text
Byte:   0     1     2     3     4     5     6     7          8          9..N
      +-----+-----+-----+-----+-----+-----+-----+----------+----------+------------+
Hex:  | 0xFF| 0x04| TYPE| SEQ |LEN_H|LEN_L| 0x1D|FEATURE_ID|COMMAND_ID|  PAYLOAD   |
      +-----+-----+-----+-----+-----+-----+-----+----------+----------+------------+
```
| Byte Offset | Field | Value / Encoding | Status |
| :--- | :--- | :--- | :--- |
| `0` | `SOF` | `0xFF` | `[VERIFIED]` |
| `1` | `PROTOCOL_VER` | `0x04` (GAIA V4 RFCOMM) / `0x03` (GAIA V3) | `[VERIFIED]` |
| `2` | `FLAGS / TYPE` | Bitmask (e.g., `0x00` command, `0x01` checksum present) | `[VERIFY]` |
| `3` | `SEQ` | Rolling sequence byte `0x00..0xFF` (or `0x00` if stateless) | `[VERIFY]` |
| `4..5` | `PAYLOAD_LEN` | Big-endian `u16` length of payload following header | `[VERIFY]` |
| `6` | `VENDOR_ID` | `0x1D` (`29` — Qualcomm / Moondrop GAIA vendor space) | `[VERIFIED]` |
| `7` | `FEATURE_ID` | Subsystem feature selector (see Section 2.2) | `[VERIFIED]` |
| `8` | `COMMAND_ID` | Command opcode within feature (see Section 2.2) | `[VERIFIED]` |
| `9..N` | `PAYLOAD` | Command-specific arguments | `[VERIFY]` |

#### RX Frame (`Earbuds -> Host`)
```text
Byte:   0     1     2          3                    4..N
      +-----+-----+----------+--------------------+------------+
Hex:  | 0x00| 0x1D|FEATURE_ID|CMD_ID_WITH_FLAGS   |  PAYLOAD   |
      +-----+-----+----------+--------------------+------------+
```
| Byte Offset | Field | Value / Encoding | Status |
| :--- | :--- | :--- | :--- |
| `0` | `PREFIX` | `0x00` (or RFCOMM framing header bytes — verify raw socket read) | `[VERIFIED]` |
| `1` | `VENDOR_ID` | `0x1D` (`29`) | `[VERIFIED]` |
| `2` | `FEATURE_ID` | Echoed `featureId` | `[VERIFIED]` |
| `3` | `CMD_STATUS` | `commandId` combined with response/notification type flags | `[VERIFIED]` |
| `4..N` | `PAYLOAD` | Response data or unsolicited notification payload | `[VERIFY]` |

> **Scope note:** the 9-byte GAIA V4 envelope above is the **Space Travel Gen 1**
> path. The Space Travel 2 Classic SPP/RFCOMM capture uses the distinct 8-byte
> `0x1D` envelope in §2A, where `0x1D` is byte `5` (not byte `6`) and the
> payload length is the little-endian `u16` at bytes `3..4`. Frames from the
> §2A path must never be routed to `GaiaV4RfcommCodec`.

### 2.2 GAIA Feature & Command Opcodes (Space Travel Gen 1 / Pudding)
| Operation | `featureId` | `commandId` | TX Payload | RX Payload & Sentinel Rules | Status |
| :--- | :--- | :--- | :--- | :--- | :--- |
| **Query Battery (L / R / Case)** | `0x__` | `0x__` | `[]` | `[left_pct, right_pct, case_pct]` — Sentinel `0xFF` (or `0x7F`) = `BudBattery::InCase` | `[VERIFY]` |
| **Get ANC State** | `0x__` | `0x__` | `[]` | Current ANC mode byte | `[VERIFY]` |
| **Set ANC Mode** | `0x__` | `0x__` | `[anc_opcode]` | ACK frame (verify `Off`, `AncOn`, `Transparency` opcodes) | `[VERIFY]` |
| **Set Gain Level** | `0x__` | `0x__` | `[gain_opcode]` | `Low = 0x__`, `Medium = 0x__`, `High = 0x__` | `[VERIFY]` |
| **Set Game Mode (55 ms)** | `0x__` | `0x__` | `[0x00 | 0x01]` | `0x00 = Off`, `0x01 = On` | `[VERIFY]` |
| **Set Touch Binding (L/R)** | `0x__` | `0x__` | `[side, gesture, action]` | Verify `TouchProtocolVersion` (`V2` / `V3` / `V4`) byte order | `[VERIFY]` |
| **Mute Stock Voice Prompts** | `0x__` | `0x__` | `[0x00 | 0x01]` | Optional capability (`HardwarePromptMute`) | `[VERIFY]` |

---

## 2A. Protocol C: Space Travel 2 Classic SPP/RFCOMM (`SpaceTravel2RfcommCodec`)

Applies to the **BT8932F-based Space Travel 2** when the user or platform
**explicitly selects** the Classic SPP control path documented in §1.4. This is
not the GAIA V4 codec and not the BLE `9ECA0000` codec. Discovering the generic
SPP UUID (`00001101-0000-1000-8000-00805F9B34FB`) or an advertised device name
is **insufficient** to select this profile.

### 2A.1 Vendor Frame Envelope
```text
Byte:   0     1     2      3      4      5      6         7         8..N
      +-----+-----+------+------+------+------+---------+---------+-----------+
Hex:  | 0xFF| 0x04|FLAGS |LEN_L |LEN_H | 0x1D |FEATURE  |COMMAND  |  PAYLOAD  |
      +-----+-----+------+------+------+------+---------+---------+-----------+
```
| Byte Offset | Field | Value / Encoding | Status |
| :--- | :--- | :--- | :--- |
| `0` | `SOF` | `0xFF` | `[VERIFIED]` |
| `1` | `PROTOCOL_VER` | `0x04` | `[VERIFIED]` |
| `2` | `FLAGS / TYPE` | `0x00` in every observed frame; no other value observed | `[VERIFIED]` observed / `[VERIFY]` variants |
| `3..4` | `PAYLOAD_LEN` | Little-endian `u16`, exactly the number of payload bytes that follow; observed lengths are `0`, `1`, `2`, `3`, `4`, `5`, `21`, and `29`. The verified decoder envelope accepts `0..=5` only. | `[VERIFIED]` observed `0..=5` / `[VERIFY]` `21` and `29` attribution |
| `5` | `VENDOR_ID` | `0x1D` | `[VERIFIED]` |
| `6` | `FEATURE_ID` | Subsystem selector (see §2A.3) | `[VERIFIED]` |
| `7` | `COMMAND_ID` | Command opcode within the feature (see §2A.3) | `[VERIFIED]` |
| `8..N` | `PAYLOAD` | Command-specific bytes | `[VERIFIED]` per operation |
| — | `CHECKSUM` | **No vendor-level checksum.** The frame ends at `8 + LEN`; the trailing RFCOMM FCS is transport-level and is not part of this envelope. | `[VERIFIED]` observed / `[VERIFY]` variants |

The total vendor-frame length is `8 + PAYLOAD_LEN`. This is **not** the 9-byte
GAIA V4 envelope in §2.1: `0x1D` is at offset `5` here, and the length field is a
little-endian `u16` at offsets `3..4`.

### 2A.2 Evidence Qualification (flag, length, checksum variants)
- **Direction:** both host→buds and buds→host frames use the same 8-byte header.
- **Flags:** every observed TX and RX frame has `FLAGS = 0x00`. A non-zero flags
  byte is an unobserved variant and is rejected as unverified.
- **Length:** every observed frame declares a little-endian length that exactly
  equals the number of payload bytes present. The capture contains payload
  lengths `0`, `1`, `2`, `3`, `4`, `5`, `21`, and `29`; examples are packet
  `1572` (length `3`), packet `1491` (length `21`), and packet `1583`
  (length `29`). The verified decoder envelope remains `0..=5`, so the `21`-
  and `29`-byte frames are observed but not attributed to a verified operation
  and are rejected as unverified. A 39-byte PEQ block is still unobserved on
  this path and is likewise rejected. A declared length that does not equal the
  bytes present is a malformed frame.
- **Checksum:** no vendor checksum byte was observed. Trailing bytes beyond
  `8 + LEN` are rejected; the RFCOMM FCS is removed by the platform transport.
- **Sequence / type flags:** no sequence byte and no response/notification type
  flag were observed. The §2.1 GAIA `SEQ` and `FLAGS / TYPE` semantics do not
  apply here.
- **Answer routing:** the usual observed answer is `FEATURE_ID + 1` with the
  request's `COMMAND_ID` echoed (for example `1A→1B`, `1E→1F`, `00→01`, and
  `0A→0B`). Stock EQ preset writes (`0A 03`) additionally produce a
  same-feature echo `0A 81` whose payload repeats the selected value, after the
  `0B 03 01` status reply. Reply routing must therefore treat `0A 81` as part
  of the stock-EQ exchange rather than as an independent request, and must not
  assume that every `0A` frame is a new request.

### 2A.3 Operations
| Operation | TX (`FEATURE COMMAND` + payload) | RX (`FEATURE COMMAND` + payload) | Evidence Packets | Status |
| :--- | :--- | :--- | :--- | :--- |
| **Query Battery (L / R)** | `1A 01` + `01 02` | `1B 01` + `01 LL 02 RR` | `1645→1648`, `1786→1797`, `16390→16398`, `16699→16711`, `16826→16831`, `16946→16955`, `17075→17085`, `17201→17210` | `[VERIFIED]` |
| **Battery Unavailable** | — | `RR = 0x00` → `BudBattery::Unknown`; case byte absent → `case: None` | `1797`, `16711`, `16831`, `16955`, `17085`, `17210` | `[VERIFIED]` |
| **Set ANC Mode** | `10 04` + `01` (`Off`) / `02` (`AncOn`) / `04` (`Transparency`) | No inbound ACK observed | `2014`, `2458`, `2506` | `[VERIFIED]`; `03` (`WindReduction`) `[VERIFY]` |
| **Read Gain Level** | `1E 01` + empty | `1F 01` + `01` (`Medium`, both observed replies) | `1560→1571`, `1623→1632` | `[VERIFIED]` opcodes and `01` read-back; `00` (`High`) / `02` (`Low`) read-back `[VERIFY]` |
| **Set Gain Level** | `1E 02` + `02` (`Low`) / `01` (`Medium`) / `00` (`High`) | `1F 02` + `00` (status ACK) | `2620→2629`, `2672→2679`, `2701→2711` | `[VERIFIED]` |
| **Query Firmware Version** | `00 05` + empty | `01 05` + ASCII version (`1.6.0` observed) | `1522→1527` | `[VERIFIED]` |
| **Read Multipoint (Dual-Device)** | `28 01` + empty | `29 01` + `00` (`Off`) / `01` (`On`) | Live ST2 fw `1.6.0` snoop (`22:23:12` -> `00`, `22:24:04` -> `01`) | `[VERIFIED]` |
| **Set Multipoint (Dual-Device)** | `28 02` + `00` (`Off`) / `01` (`On`) | `29 02` + `00` (status ACK) | Live ST2 fw `1.6.0` snoop (`22:24:03` -> `29 02 00`, confirmed via `28 01` -> `29 01 01`) | `[VERIFIED]` |
| **Stock EQ Preset Selection** | `0A 03` + `00` / `01` / `02` | `0B 03` + `01`, then same-feature echo `0A 81` + selected value (`00` / `01` / `02`) | `2850→2858` + `2860`, `2900→2910` + `2912`, `2949→2962` + `2963` | `[VERIFIED]` opcodes / `[VERIFY]` operation — see §2A.4 |
| **Custom PEQ** | `0A 03 3F` -> `0A 06 <39B>` -> `0A 05 00 04` | `0B 05 <39B>` exact echo | Live ST2 fw `1.6.0` snoop | `[VERIFIED]` |
| **ANC Cycle Mask (Observed)** | `10 29` (read) / `10 2A <5B>` (write) | `11 29 <5B>` / `11 2A <5B>` echo | Live ST2 fw `1.6.0` snoop | `[VERIFY]` — byte-to-mode UI mapping open |
| **Multipoint Policy (Observed)** | `28 03` (read) / `28 04 <00..04>` (write) | `29 03 <mode>` / `29 04 00` | Live ST2 fw `1.6.0` snoop | `[VERIFY]` — mode labels open |
| **Auxiliary Toggle/Slider (Observed)** | `1C 01` (read) / `1C 02 <en> <lvl> 00` | `1D 01 <en> <lvl> 00` / `1D 02 00` | Live ST2 fw `1.6.0` snoop | `[VERIFY]` — feature label open |
| **Game Mode** | — | — | — | `[VERIFY]` — open |
| **Touch Remapping** | — | — | — | `[VERIFY]` — open |
| **BLE UUIDs** | Not applicable on this Classic path | — | §1.2 | `[VERIFY]` — unchanged |

**Battery payload rules:** `LL` and `RR` are the left/right readings paired with
channel tags `01` and `02`. `0x64` is `100%`; `0x00` is `BudBattery::Unknown`
(the app rendered the docked right bud as "Offline"). No `0xFF` / `0x7F`
"In Case" sentinel and no case reading were observed on this path, so the case
reading is **absent** (`None`), not `InCase`.

**Gain read-back rules:** live hardware verification on Space Travel 2 firmware
`1.6.0` confirmed all three `1F 01` gain read-back replies (`1E 02 00` -> `1E 01`
-> `1F 01 00` = `High`; `1E 02 01` -> `1E 01` -> `1F 01 01` = `Medium`;
`1E 02 02` -> `1E 01` -> `1F 01 02` = `Low`). `SpaceTravel2RfcommCodec`
therefore decodes `00` / `01` / `02` as `GainLevel::{High, Medium, Low}` and
returns `UnknownWireValue { field: "GainLevel" }` for every byte in
`0x03..=0xFF`, matching the frozen `verus/gain_readback` contract.

### 2A.4 Stock EQ Preset Selection — Observed, Still Not Exposed
The stock-EQ exchange is the `0A 03` family, not `1F 02`:

- TX `0A 03 00`, `0A 03 01`, and `0A 03 02` at packets `2850`, `2900`, and
  `2949`.
- The device replied `0B 03 01` at packets `2858`, `2910`, and `2962`.
- A same-feature echo `0A 81` followed at packets `2860`, `2912`, and `2963`,
  carrying the selected value (`00`, `01`, `02` respectively).

The `1F 02 00` packets at `2629`, `2679`, and `2711` are the **gain-write
acknowledgments** for the `1E 02` writes at `2620`, `2672`, and `2701` (the
`1E` request's `FEATURE_ID + 1` reply with status `0x00`). They are not
stock-EQ traffic and must not be used as stock-EQ evidence. The `0A 03`, `0B 03`,
and `0A 81` frame opcodes are capture-verified; the preset-name mapping and the
status/echo payload semantics remain `[VERIFY]`.

The `0A 03` opcode also appears in §4.1 as custom-slot activation. The capture
attributes these one-byte-payload writes to stock-preset selection; the payload
that selects the custom slot remains `[VERIFY]`. The codec does not expose a
stock-EQ operation, so observed `0A 03`, `0B 03`, and `0A 81` frames fail closed
with `UnverifiedProtocolField("Stock EQ preset selection (ST2 RFCOMM)")` rather
than being decoded or echoed. Custom PEQ packing, game mode, touch remapping,
and the BLE UUIDs remain open.

---

## 3. Protocol B: Bluetrum `9ECA0000` BLE GATT (`Moondrop9EcaCodec`)

Applies to **Space Travel 2 (`BT8932F`)** and **Golden Ages 2 (GA2)**.

### 3.1 BLE Packet Framing
```text
Byte:   0       1       2       3       4..N        N+1
      +-------+-------+-------+-------+-----------+----------+
Hex:  | HDR_0 | HDR_1 |CMD_ID |  LEN  |  PAYLOAD  | CHECKSUM |
      +-------+-------+-------+-------+-----------+----------+
```
| Byte Offset | Field | Value / Encoding | Status |
| :--- | :--- | :--- | :--- |
| `0..1` | `HEADER` | Frame magic bytes (e.g., `0xFF, 0x55` or `0xAA, 0x__`) | `[VERIFY]` |
| `2` | `CMD_ID` | Command / register identifier | `[VERIFY]` |
| `3` | `LEN` | Payload byte length | `[VERIFY]` |
| `4..N` | `PAYLOAD` | Command payload | `[VERIFY]` |
| `N+1` | `CHECKSUM` | Sum / XOR / CRC8 over frame bytes | `[VERIFY]` |

### 3.2 Hardware-Verified ANC Opcode Map (`Space Travel 2` & `Golden Ages 2`)
> **CRITICAL QUIRK:** `WindReduction` (`0x03`) and `Transparency` (`0x04`) are **inverted** relative to nominal defaults (`1=Off, 2=ANC, 3=Transparency, 4=Wind`). Always write the full ANC state vector when updating a slot so adjacent modes do not swap.

| `AncMode` Enum | Wire Byte (`u8`) | Notes | Status |
| :--- | :--- | :--- | :--- |
| `AncMode::Off` | `0x01` | Normal / ANC disabled | `[VERIFIED]` |
| `AncMode::AncOn` | `0x02` | Active Noise Cancellation enabled | `[VERIFIED]` |
| `AncMode::WindReduction` | `0x03` | Wind noise suppression mode | `[VERIFIED]` |
| `AncMode::Transparency` | `0x04` | Ambient pass-through mode | `[VERIFIED]` |

### 3.3 Bluetrum `9ECA0000` Command & Telemetry Table
| Operation | Command ID | TX Payload | RX Payload & Sentinel Rules | Status |
| :--- | :--- | :--- | :--- | :--- |
| **Query Battery & Serial** | `0x__` | `[]` | `[left_pct, right_pct, case_pct, ...]` — Sentinel byte = `BudBattery::InCase` | `[VERIFY]` |
| **Set ANC Mode** | `0x__` | `[anc_byte]` (from Section 3.2) | Echo / status ACK | `[VERIFY]` |
| **Set ANC Button Cycle** | `0x__` | Bitmask / ordered list of enabled `AncMode` bytes | Full ANC cycle vector | `[VERIFY]` |
| **Set Gain Level** | `0x__` | `[gain_byte]` (`Low`, `Medium`, `High`) | Status ACK | `[VERIFY]` |
| **Set Game Mode** | `0x__` | `[0x00 | 0x01]` | Status ACK | `[VERIFY]` |
| **Set Touch Binding** | `0x__` | `[side, gesture, action]` | Status ACK | `[VERIFY]` |
| **Read / Write PEQ** | `0x__` | See Section 4 (verify if Bluetrum uses 39-byte layout or distinct GATT EQ payload) | Current PEQ band array | `[VERIFY]` |

---

## 4. Parametric EQ (PEQ) 39-Byte Wire Packing & Quirk Pipeline

### 4.1 Mandatory 3-Step Write & Verification Sequence
1. **Step 1 — Activate Custom EQ Slot (`0A 03`):**
   - Transmit command `0A 03` with the Custom EQ slot index payload *before* writing filter coefficients. Firmware silently ignores curve writes if a stock hardware preset is active. `[VERIFIED OPCODE]` / `[VERIFY PAYLOAD BYTES]`
2. **Step 2 — Write 39-Byte 5-Band PEQ Payload (`0A 06`):**
   - Transmit command `0A 06` carrying the 39-byte packed filter block. **Firmware returns NO ACK packet for `0A 06`.** `[VERIFIED OPCODE & LENGTH]`
3. **Step 3 — Read-Back Verification (`0A 05`):**
   - Immediately enqueue command `0A 05` to read back the 39-byte PEQ block and assert equality against the transmitted curve. `[VERIFIED OPCODE]`

### 4.2 39-Byte PEQ Payload Byte-Offset Layout (`[u8; 39]`)
> **Hardware Constraint:** Moondrop onboard EQ applies a **shared stereo curve** (5 bands on Space Travel Gen 1; confirm band count on Space Travel 2). Per-ear L/R balance adjustments are handled strictly in Android software (`DynamicsProcessing`), never in this 39-byte payload.

```text
Offset:  0     1     2     3     4..10     11..17    18..24    25..31    32..38
       +-----+-----+-----+-----+---------+---------+---------+---------+---------+
Field: | HDR / SLOT / PREAMP   | BAND 1  | BAND 2  | BAND 3  | BAND 4  | BAND 5  |
       |      (4 bytes)        | (7 B)   | (7 B)   | (7 B)   | (7 B)   | (7 B)   |
       +-----+-----+-----+-----+---------+---------+---------+---------+---------+
Total = 4 + (5 * 7) = 39 bytes
```

| Byte Offset | Width | Field | Encoding / Scale Formula | Status |
| :--- | :--- | :--- | :--- | :--- |
| `0..3` | `4 B` | `HEADER / BAND_COUNT / PREAMP` | Confirm exact header bytes, active band count (`0x05`), and global preamp/post-gain encoding | `[VERIFY]` |
| `4 + (i * 7) + 0` | `1 B` | `BAND[i].FILTER_TYPE` | `0x00 = Peaking`, `0x01 = LowShelf`, `0x02 = HighShelf` *(confirm enum values)* | `[VERIFY]` |
| `4 + (i * 7) + 1..2` | `2 B` | `BAND[i].FREQ_HZ` | `u16` (`20..20000` Hz) — confirm Little-Endian vs. Big-Endian | `[VERIFY]` |
| `4 + (i * 7) + 3..4` | `2 B` | `BAND[i].GAIN_DB` | `i16` fixed-point (e.g., `(gain_db * 100.0).round() as i16` or `* 10.0`) — confirm scale & endianness | `[VERIFY]` |
| `4 + (i * 7) + 5..6` | `2 B` | `BAND[i].Q_FACTOR` | `u16` fixed-point (e.g., `(q * 100.0).round() as u16` or `* 1000.0`) — confirm scale & endianness | `[VERIFY]` |

---

## 5. Golden Hex Test Vectors (`cargo test` Fixtures)

Once captured from real hardware, paste raw space-separated uppercase hex frames below. `crates/jericho-core` unit tests parse these vectors directly.

### Vector 1: Battery Query & `"In Case"` Single-Bud State (`Space Travel 1`)
- **Status:** `[VERIFY]`
- **TX (`Host -> Buds`):** `FF 04 00 01 00 00 1D __ __`
- **RX (`Buds -> Host`, Left `85%`, Right `In Case`, Case `60%`):** `00 1D __ __ 55 FF 3C`
- **Expected Rust Assertion:**
  ```rust
  DeviceStateSnapshot {
      left_battery: BudBattery::Percentage(85),
      right_battery: BudBattery::InCase,
      case_battery: Some(BudBattery::Percentage(60)),
      ..
  }
  ```

### Vector 2: Switch ANC to Transparency (`Space Travel 2` — Inverted Opcode `0x04`)
- **Status:** `[VERIFY_ENVELOPE]` / `[VERIFIED_OPCODE_0x04]`
- **TX (`Host -> Buds`):** `__ __ __ __ 04 __`
- **RX (`Buds -> Host`):** `__ __ __ __ 04 __`
- **Expected Rust Assertion:** `state.anc_mode == AncMode::Transparency`

### Vector 3: 3-Step Custom PEQ Write & Read-Back Verification (`0A 03` -> `0A 06` -> `0A 05`)
- **Status:** `[VERIFY_PAYLOAD_PACKING]`
- **Input `PeqProfile`:** Preamp `-2.0 dB`, Band 1 `PK 105 Hz -2.3 dB Q 1.41`, Bands 2–5 flat (`0.0 dB`, `Q 1.0`).
- **TX Step 1 (Activate Custom Slot `0A 03`):** `FF 04 __ __ __ __ 1D 0A 03 __`
- **TX Step 2 (Write 39-Byte Curve `0A 06`, ACK-less):** `FF 04 __ __ 00 27 1D 0A 06 [39 BYTES]`
- **TX Step 3 (Read-Back Verify `0A 05`):** `FF 04 __ __ 00 00 1D 0A 05`
- **RX Step 3 (Echoed 39-Byte Curve):** `00 1D 0A 05 [39 BYTES]`

### Vector 4: Asymmetric Touch Remap (`Left Long Press -> Volume Down`, `Right Long Press -> Volume Up`)
- **Status:** `[VERIFY]`
- **TX Left (`Host -> Buds`):** `__ __ __ __ __ __`
- **TX Right (`Host -> Buds`):** `__ __ __ __ __ __`

### Vector 5: Space Travel 2 Classic SPP/RFCOMM (`SpaceTravel2RfcommCodec`)
- **Status:** `[VERIFIED]` for the implemented frames below (capture-derived; firmware `1.6.0`). The stock-EQ frames are observed but not decoded (see §2A.4).
- **Query Battery TX:** `FF 04 00 02 00 1D 1A 01 01 02`
- **Battery RX (both `100%`):** `FF 04 00 04 00 1D 1B 01 01 64 02 64`
- **Battery RX (right unavailable / "Offline"):** `FF 04 00 04 00 1D 1B 01 01 64 02 00`
- **ANC Off TX:** `FF 04 00 01 00 1D 10 04 01`
- **ANC On TX:** `FF 04 00 01 00 1D 10 04 02`
- **ANC Transparency TX:** `FF 04 00 01 00 1D 10 04 04`
- **Gain Low TX:** `FF 04 00 01 00 1D 1E 02 02`
- **Gain Medium TX:** `FF 04 00 01 00 1D 1E 02 01`
- **Gain High TX:** `FF 04 00 01 00 1D 1E 02 00`
- **Read Gain TX:** `FF 04 00 00 00 1D 1E 01`
- **Gain Readback RX (Medium only; packets `1571` / `1632`):** `FF 04 00 01 00 1D 1F 01 01`
- **Gain Readback RX, High/Low (not observed on read-back; fails closed):** `FF 04 00 01 00 1D 1F 01 00` (`High` only as an `1E 02` write) / `FF 04 00 01 00 1D 1F 01 02` (`Low` only as an `1E 02` write)
- **Gain Write Status RX:** `FF 04 00 01 00 1D 1F 02 00`
- **Firmware Query TX:** `FF 04 00 00 00 1D 00 05`
- **Firmware RX (`1.6.0`):** `FF 04 00 05 00 1D 01 05 31 2E 36 2E 30`
- **Stock EQ TX (`00` / `01` / `02`; packets `2850` / `2900` / `2949`):** `FF 04 00 01 00 1D 0A 03 00`, `FF 04 00 01 00 1D 0A 03 01`, `FF 04 00 01 00 1D 0A 03 02`
- **Stock EQ reply RX (packets `2858` / `2910` / `2962`):** `FF 04 00 01 00 1D 0B 03 01`
- **Stock EQ echo RX (packets `2860` / `2912` / `2963`; repeats the selected value):** `FF 04 00 01 00 1D 0A 81 00` (the `01` / `02` selections echo `01` / `02`)
- **Expected Rust Assertions:**
  ```rust
  BatterySnapshot {
      left: BudBattery::Percentage(100),
      right: BudBattery::Percentage(100),
      case: None,
  }
  // and, while the right bud is docked:
  BatterySnapshot {
      left: BudBattery::Percentage(100),
      right: BudBattery::Unknown,
      case: None,
  }
  ```
- **Malformed-frame assertions:**
  - Non-zero flags (`FF 04 01 00 00 1D 1A 01`) → `UnverifiedProtocolField("FLAGS / TYPE (ST2 RFCOMM)")`.
  - Declared length `39` (`FF 04 00 27 00 1D 0A 06 ...`) → `UnverifiedProtocolField("PAYLOAD_LEN (ST2 RFCOMM)")`.
  - Declared length `21` or `29` (the observed long-payload packets `1491` / `1583`) → `UnverifiedProtocolField("PAYLOAD_LEN (ST2 RFCOMM)")`; only the verified `0..=5` envelope is accepted.
  - Trailing byte after a complete battery frame → `PayloadLengthMismatch`.
  - Battery channel tags other than `01` then `02` → `UnknownWireValue`.
  - Battery percentage `0x65..=0xFF` → `UnknownWireValue`.
  - Unrecognized `FEATURE COMMAND` pair → `UnknownCommand`.
  - Stock EQ frames (`0A 03`, `0B 03`, `0A 81`; see §2A.4) → `UnverifiedProtocolField("Stock EQ preset selection (ST2 RFCOMM)")`.
  - `1F 01` read-back `00` / `02` → `UnverifiedProtocolField("Gain read-back value (ST2 RFCOMM)")`; only the observed `01` (`Medium`) read-back decodes, and other bytes remain `UnknownWireValue` on `"GainLevel"`.
  - `WindReduction` write, game-mode write, and custom-PEQ write → `UnverifiedProtocolField`.

---

## 6. 5-Minute Hardware Capture Checklist (Populating `[VERIFY]` Cells)

Run this exact sequence once against your physical **Space Travel** and **Space Travel 2** earbuds (via `jericho-cli sniff` or Android `adb logcat` / HCI snoop log) to lock down every `[VERIFY]` cell in this document:

1. **Discovery Dump:** Record full SDP service list (Gen 1) and full BLE GATT service + characteristic UUID tree (Gen 2).
2. **Battery & Single-Bud Sentinel:** Capture initial battery frame with both buds out, then place **Right bud in case** and capture the updated frame to confirm the `"In Case"` sentinel byte.
3. **ANC Cycle:** Switch `Normal (Off)` -> `ANC On` -> `Transparency` -> `Wind` (if supported) and record TX/RX pairs.
4. **Gain & Game Mode:** Toggle `Low` -> `Medium` -> `High` gain and `Game Mode Off` -> `On`.
5. **5-Band PEQ Reference Capture:** Set a known test curve in the official app (e.g., Band 1 `100 Hz, +3.0 dB, Q 1.0`, Band 2 `1000 Hz, -3.0 dB, Q 2.0`, Bands 3–5 `0.0 dB`) and record the exact `0A 03`, `0A 06`, and `0A 05` 39-byte payload bytes to lock endianness and fixed-point scaling.
6. **Touch Binding Capture:** Rebind Left Single Tap and Right Long Press once to lock `TouchProtocolVersion` byte offsets.
