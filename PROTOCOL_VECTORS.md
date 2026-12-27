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
| **Primary GATT Service UUID** | `9eca0000-7f3a-4f32-9a38-a91b2c6e0100` *(prefix `9ECA0000`, `FxxkMoondrop/ADAPTATION.md`)* | `[VERIFIED]` |
| **TX Characteristic UUID (Command, Write)** | `9eca0001-7f3a-4f32-9a38-a91b2c6e0100` | `[VERIFIED]` |
| **RX Characteristic UUID (Response, Notify)** | `9eca0002-7f3a-4f32-9a38-a91b2c6e0100` | `[VERIFIED]` |
| **Notification Characteristic UUID (Notify)** | `9eca0003-7f3a-4f32-9a38-a91b2c6e0100` | `[VERIFIED]` |
| **Capability Characteristic UUID (Read)** | `9eca0004-7f3a-4f32-9a38-a91b2c6e0100` | `[VERIFIED]` |
| **Firmware Info Characteristic UUID (Read)** | `9eca0005-7f3a-4f32-9a38-a91b2c6e0100` | `[VERIFIED]` |
| **Client Characteristic Config (CCCD)** | `00002902-0000-1000-8000-00805F9B34FB` (`0x01, 0x00` enable notify) | `[VERIFIED]` |
| **Codec Target** | `Moondrop9EcaCodec` (coexists with `GaiaV3BleCodec` on same GATT link) | `[VERIFIED]` |

### 1.3 Qualcomm GAIA over BLE GATT (Golden Ages 2 `fw 1.2.0`, Space Travel 2 BLE, U.C.T.S, Qualcomm Models)
| Field | Value | Status |
| :--- | :--- | :--- |
| **Model ID (live BLE GATT capture)** | `moondrop_golden_ages_2` (`fw 1.2.0`, negotiated GATT `mtu = 103`, LE Audio + GAIA BLE; no `9ECA0000` service) | `[VERIFIED]` |
| **Primary Transport** | BLE GATT | `[VERIFIED]` |
| **GAIA BLE Service UUID** | `00001100-d102-11e1-9b23-00025b00a5a5` *(`FxxkMoondrop/ADAPTATION.md` & live GA2 `fw 1.2.0` probe)* | `[VERIFIED]` |
| **GAIA Command Characteristic (Write)** | `00001101-d102-11e1-9b23-00025b00a5a5` | `[VERIFIED]` |
| **GAIA Response Characteristic (Notify)** | `00001102-d102-11e1-9b23-00025b00a5a5` | `[VERIFIED]` |
| **GAIA Data Characteristic (Notify)** | `00001103-d102-11e1-9b23-00025b00a5a5` | `[VERIFIED]` |
| **Hardware PEQ (Golden Ages 2 `fw 1.2.0`)** | 5 bands (`39` bytes, header `00 04`); `PEQ_0_4` and `PEQ_5_9` both return `00 1D 0B 05 00 04 ...` | `[VERIFIED]` |
| **Codec Target** | `GaiaV3BleCodec` | `[VERIFIED]` |

### 1.5 Moondrop Pudding (`MD-TWS-056`) — Classic SPP/RFCOMM GAIA V4
| Field | Value | Status |
| :--- | :--- | :--- |
| **Model ID** | `moondrop_pudding` | `[VERIFIED]` |
| **Primary Transport** | Classic Bluetooth RFCOMM / SPP (`PuddingPods/PUDDING_ADAPTATION.md`) | `[VERIFIED]` |
| **Classic SPP Service UUID** | `00001101-0000-1000-8000-00805F9B34FB` | `[VERIFIED]` |
| **ANC Path** | Qualcomm ANC V2 (`feature = 0x20`, `cmd = 3/4`), 5 modes (`00`=Off, `01`=Base ANC, `02`=Transparency, `03`=Wind, `04`=Adaptive) | `[VERIFIED]` |
| **Battery** | 3-way GAIA Battery (`feature = 0x0D`, `cmd = 1`): `1`=Left, `2`=Right, `3`=Case | `[VERIFIED]` |
| **Gain & Indicator LED** | Gain `00 1D 1E 01/02` (`2`=Low, `1`=Med, `0`=High); LED `00 1D 26 01/02` (`0`=Off, `1`=On) | `[VERIFIED]` |
| **Codec Target** | `GaiaV3BleCodec` (shared 4-byte GAIA V3/V4 PDU `[00 1D cmd_hi cmd_lo payload]`) | `[VERIFIED]` |

### 1.6 Moondrop Edge (Over-Ear ANC Headphones, `fw 1.4.0`) — Classic SPP/RFCOMM
| Field | Value | Status |
| :--- | :--- | :--- |
| **Model ID** | `moondrop_edge` | `[VERIFIED]` |
| **Primary Transport** | Classic Bluetooth RFCOMM / SPP (`insecure-spp-fallback`, channel `1`) | `[VERIFIED]` |
| **Classic SPP Service UUID** | `00001101-0000-1000-8000-00805F9B34FB` | `[VERIFIED]` |
| **Firmware Observed** | `1.4.0` (`FF 04 00 05 00 1D 01 05 31 2E 34 2E 30`) | `[VERIFIED]` |
| **Battery** | Single-channel over-ear reply (`1B 01 00 <pct>`, e.g. `1B 01 00 5A` = 90%) | `[VERIFIED]` |
| **ANC / Gain / Multipoint** | ANC `10 03` / `10 29`; Gain `1E 01` -> `1F 01 00` (High); Multipoint `28 01` -> `29 01 00`, policy `28 03` -> `29 03 01` | `[VERIFIED]` |
| **Hardware PEQ** | 5 bands (`39` bytes, header `00 04`); `PEQ_0_4`, `PEQ_5_9`, and `PEQ_0_9` all return `0B 05 00 04 ...` | `[VERIFIED]` |
| **Codec Target** | `SpaceTravel2RfcommCodec` (`space_travel_2_rfcomm`) | `[VERIFIED]` |

### 1.7 Moondrop EVO 2 (`fw 1.2.0`, Issue #14) — Classic SPP/RFCOMM
*Capture credit: `@fishyPo0p` (OnePlus CPH2747, Android 17 / SDK 37, Lightspeed Auto-Mapper).*

| Field | Value | Status |
| :--- | :--- | :--- |
| **Model ID** | `moondrop_evo_2` (`DeviceProfile::Evo2`, 10-band hardware PEQ, no ANC hardware) | `[VERIFIED]` |
| **Primary Transport** | Classic Bluetooth RFCOMM / SPP (`secure-spp`, requested channel `1`) | `[VERIFIED]` |
| **SDP UUIDs** | `00001101` (SPP), `0000110B` (A2DP Sink), `0000110E` (AVRCP), `0000111E` (HFP) | `[VERIFIED]` |
| **Firmware Observed** | `1.2.0` (`FF 04 00 05 00 1D 01 05 31 2E 32 2E 30`) | `[VERIFIED]` |
| **BASIC Features (`00 01`)** | 23-byte reply `01 01`: `has_more=0`, pairs `03:1, 05:1, 16:1, 06:2, 00:2, 0F:1, 10:1, 14:1, 15:1, 0D:1, 0E:1` *(RFCOMM decoder returns `UnknownCommand`)* | `[VERIFIED]` raw / `[VERIFY]` decoder |
| **Battery** | `1B 01 01 28 02 32` (`L = 40%`, `R = 50%`, no case byte in `BATTERY_LR` or `BATTERY_LRC`) | `[VERIFIED]` |
| **Gain / Multipoint** | Gain `1E 01` -> `1F 01 01` (`Medium`); Multipoint `28 01` -> `29 01 00` (`Off`) | `[VERIFIED]` |
| **Multipoint Policy (`28 03`)** | `29 03 04` *(mode labels open; RFCOMM decoder returns `UnknownCommand`)* | `[VERIFY]` |
| **Auxiliary Toggle/Slider (`1C 01`)** | `1D 01 01 32 00` *(feature label open; RFCOMM decoder returns `UnknownCommand`)* | `[VERIFY]` |
| **ANC / LED Probes** | No reply: `ANC_V1`, `ANC_AC`, `ANC_CYCLE`, `ANC_V2`, `LED` | `[VERIFIED]` observed |
| **Hardware PEQ** | **10 bands (`74` bytes, header `00 09`)**; `PEQ_0_4`, `PEQ_5_9`, and `PEQ_0_9` all return the same 74-byte `0B 05 00 09 FF 76 <10 × 7B>` block | `[VERIFIED]` read-back / `[VERIFY]` write path |
| **Codec Target** | `SpaceTravel2RfcommCodec` (`space_travel_2_rfcomm`) | `[VERIFIED]` |

### 1.8 Moondrop MIRAGE (`MD-TWS-063`, `fw 3.5.2`, Issue #16) — Classic SPP/RFCOMM
*Capture credit: `@windigerbus` (Nothing A142, Android 17 / SDK 37, Lightspeed Auto-Mapper). Note: open PR #17 proposes routing `MOONDROP MIRAGE` / `MD-TWS-063` to `DeviceProfile::Pudding` and treating `0xFF` in the case-battery slot as `BudBattery::Unknown`.*

| Field | Value | Status |
| :--- | :--- | :--- |
| **Model ID** | `moondrop_pudding` *(routing proposed in PR #17)* | `[VERIFY]` |
| **Primary Transport** | Classic Bluetooth RFCOMM / SPP (`secure-spp`, requested channel `1`) | `[VERIFIED]` |
| **SDP UUIDs** | `00001101` (SPP), `0000110B` (A2DP Sink), `0000110E` (AVRCP), `0000111E` (HFP) | `[VERIFIED]` |
| **Firmware Observed** | `3.5.2` (`FF 04 00 05 00 1D 01 05 33 2E 35 2E 32`) | `[VERIFIED]` |
| **BASIC Features (`00 01`)** | 23-byte reply `01 01`, byte-for-byte identical to Pudding (`has_more=0`, pairs `00:2, 01:1, 05:1, 0D:1, 0E:1, 0F:1, 10:1, 13:1, 14:1, 16:1, 20:1`) *(RFCOMM decoder returns `UnknownCommand`)* | `[VERIFIED]` raw / `[VERIFY]` decoder |
| **Battery (`1A 01`)** | Both `BATTERY_LR` and `BATTERY_LRC` return `1B 01 01 00 02 50 03 FF` (`L=Unknown`, `R=80%`, case=`0xFF`). Current `main` rejects `0xFF` with `UnknownWireValue`, discarding `R=80%`. | `[VERIFIED]` raw / `[VERIFY]` case `0xFF` handling (PR #17) |
| **ANC V2 (`40 03`)** | `41 03 00` (`Off`). No reply: `ANC_V1`, `ANC_AC`, `ANC_CYCLE` | `[VERIFIED]` read-back / `[VERIFY]` writes |
| **Gain / LED / Multipoint** | Gain `1E 01` -> `1F 01 00` (`High`); LED `26 01` -> `27 01 00` (`Acknowledged`); Multipoint `28 01` -> `29 01 00` (`Off`) | `[VERIFIED]` read-back / `[VERIFY]` writes |
| **Multipoint Policy (`28 03`)** | `29 03 01` *(mode labels open; RFCOMM decoder returns `UnknownCommand`)* | `[VERIFY]` |
| **Auxiliary Toggle/Slider (`1C 01`)** | `1D 01 01 22 01` *(feature label open; RFCOMM decoder returns `UnknownCommand`)* | `[VERIFY]` |
| **Hardware PEQ** | **10 bands (`74` bytes, header `00 09`)**; unlike EVO 2, slices match Pudding: `PEQ_0_4` returns 39B (`00 04`), `PEQ_5_9` returns 39B (`05 09`), `PEQ_0_9` returns 74B (`00 09 00 25 <10 × 7B>`) | `[VERIFIED]` read-back / `[VERIFY]` write path |
| **Codec Target** | `SpaceTravel2RfcommCodec` (`space_travel_2_rfcomm`) | `[VERIFIED]` |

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

## 2B. Protocol D: Qualcomm GAIA V3/V4 Core PDU (`GaiaV3BleCodec`)

Applies to **Golden Ages 2 (BLE)**, **Space Travel 2 (BLE)**, **U.C.T.S (BLE)**, and **Moondrop Pudding (`MD-TWS-056`, RFCOMM PDU)** per clean-room protocol docs (`FxxkMoondrop/ADAPTATION.md` and `PuddingPods/PUDDING_ADAPTATION.md`).

### 2B.1 Packet Format `[VERIFIED]`
```text
Byte:   0      1      2           3           4..N
      +------+------+-----------+-----------+-----------+
Hex:  | 0x00 | 0x1D | CMD_VAL_H | CMD_VAL_L |  PAYLOAD  |
      +------+------+-----------+-----------+-----------+
```
- `vendor_id = 0x001D` (big-endian `u16`).
- `command_value = ((feature_id as u16) << 9) | ((pdu_type as u16) << 7) | (command_id as u16)` (big-endian `u16`).
- `pdu_type`: `0 = Command`, `1 = Notification`, `2 = Response`, `3 = Error`.

### 2B.2 Verified Feature IDs & Commands
| Feature | ID | Commands | Notes | Status |
| :--- | :---: | :--- | :--- | :--- |
| **BASIC** | `0x00` | `1 = GET_SUPPORTED_FEATURES`, `5 = GET_FIRMWARE_VERSION` | `00 1D 00 01` -> odd-length `[has_more, feat, ver, ...]` pair list (Pudding 23B, GA2 27B) or 32-bit bitmap; `00 1D 00 05` -> `00 1D 01 05 <ASCII>` (`1.2.0` on GA2) | `[VERIFIED]` |
| **ANC V1** | `0x02` | `1 = GET_ANC_STATE`, `2 = SET_ANC_STATE` | Legacy ANC path | `[VERIFIED]` |
| **EQ / PEQ** | `0x05` | `3 = ACTIVATE_CUSTOM_SLOT`, `5 = READ_PEQ`, `6 = WRITE_PEQ` | `00 1D 0A 03 3F` -> `00 1D 0A 06 <39B>` -> `00 1D 0A 05 00 04` (`00 1D 0B 05 <39B>` verified live on GA2 `fw 1.2.0`) | `[VERIFIED]` |
| **AudioCuration (AC)** | `0x08` | `3 = GET_CURRENT_MODE`, `4 = SET_MODE` | **GA2 asymmetry:** SET `Off=1, AncOn=2, Wind=3, Transparency=4`; GET `00 1D 11 03 <mode> <type> 00 00` (`0=Off, 1=AncOn, 2=Transparency, 3=Wind`, 0-based!) | `[VERIFIED]` |
| **Battery** | `0x0D` | `1 = GET_BATTERY_LEVELS` | TX `[1, 2]` or `[1, 2, 3]`; RX pairs `[id, pct]` (`1=Left`, `2=Right`, `3=Case`) | `[VERIFIED]` |
| **Gain** | `0x0F` | `1 = GET_GAIN`, `2 = SET_GAIN` | `00 1D 1E 01` / `00 1D 1E 02 <v>`; `2=Low, 1=Medium, 0=High` (reversed) | `[VERIFIED]` |
| **Indicator LED** | `0x13` | `1 = GET_LED`, `2 = SET_LED` | `00 1D 26 01` / `00 1D 26 02 <v>`; `0=Off, 1=On` | `[VERIFIED]` |
| **Multipoint (Handset)** | `0x14` | `1 = GET_MULTIPOINT`, `2 = SET_MULTIPOINT` | `00 1D 28 01` -> `00 1D 29 01 <00|01>` (`0=Off, 1=On`, verified live on GA2 `fw 1.2.0`); `00 1D 28 02 <00|01>` -> `00 1D 29 02` | `[VERIFIED]` |
| **ANC V2** | `0x20` | `3 = GET_CURRENT_MODE`, `4 = SET_CURRENT_MODE` | `00 1D 40 03/04`; `0=Off, 1=AncOn (Base), 2=Transparency, 3=Wind, 4=Adaptive, 5=Live` | `[VERIFIED]` |

---

## 3. Protocol B: Bluetrum `9ECA0000` BLE GATT (`Moondrop9EcaCodec`)

Applies to **Space Travel 2 (`BT8932F`)**, **Golden Ages 2 (GA2)**, **NEKOCAKE**, and other Bluetrum Moondrop devices (coexists with `GaiaV3BleCodec` on the same GATT link).

### 3.1 BLE Packet Framing (`FxxkMoondrop/ADAPTATION.md`)
```text
Byte:   0      1      2          3          4     5           6..N
      +------+------+----------+----------+-----+-----------+--------------------+
Hex:  | 0xA5 | 0x01 | FRAME_TY | CMD_ID   | SEQ | PAYLOAD_L | PAYLOAD (<= 14 B)  |
      +------+------+----------+----------+-----+-----------+--------------------+
```
| Byte Offset | Field | Value / Encoding | Status |
| :--- | :--- | :--- | :--- |
| `0..1` | `HEADER` | `[0xA5, 0x01]` (fixed magic `0xA5`, version `0x01`) | `[VERIFIED]` |
| `2` | `FRAME_TYPE` | `1 = Command`, `2 = Response`, `3 = Notification` | `[VERIFIED]` |
| `3` | `CMD_ID` | Command identifier (`1..=15`, `127 = Ping`) | `[VERIFIED]` |
| `4` | `SEQ` | Rolling sequence byte matching request and response | `[VERIFIED]` |
| `5` | `LEN` | Payload byte length (`<= 14` bytes; no trailing checksum) | `[VERIFIED]` |
| `6..N` | `PAYLOAD` | Command payload (`LEN` bytes) | `[VERIFIED]` |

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

**Band-count evidence status — `[VERIFIED]` 5-band (ST1 / ST2 / GA2 / Edge) & 10-band (Pudding `fw 3.5.6`).**
- **Space Travel Gen 1, Space Travel 2 (`fw 1.6.0`), & Moondrop Edge (`fw 1.4.0`, Lightspeed Auto-Mapper capture):** 5 bands (`39` bytes, header `00 04`). On Moondrop Edge, `PEQ_0_4`, `PEQ_5_9`, and `PEQ_0_9` all return the same 39-byte `0B 05 00 04 ...` block.
- **Moondrop Golden Ages 2 (`fw 1.2.0`, Lightspeed Auto-Mapper BLE GATT capture):** **5 bands (`39` bytes, header `00 04`)** over Qualcomm GAIA BLE `00001100-d102-11e1-9b23-00025b00a5a5` (negotiated `mtu = 103`). Both `PEQ_0_4` (`00 1D 0A 05 00 04`) and `PEQ_5_9` (`00 1D 0A 05 05 09`) return the 43-byte `00 1D 0B 05 00 04 00 00 <5 × 7B>` reply (`30 / 250 / 1000 / 4000 / 10000 Hz`, `Q 0.71` / `0x0B5C`, `Peaking`, `0.0 dB`). `DeviceProfile::GoldenAges2.peq_band_count()` is `Some(5)` and writes `00 1D 0A 03 3F` -> `00 1D 0A 06 <39B>` -> `00 1D 0A 05 00 04`.
- **Moondrop Pudding (`fw 3.5.6`, Lightspeed Auto-Mapper capture):** **10 bands (`74` bytes, header `00 09`)** hardware-verified via `PEQ_0_4` (`0A 05 00 04` -> 39B), `PEQ_5_9` (`0A 05 05 09` -> 39B), and `PEQ_0_9` (`0A 05 00 09` -> 74B `0B 05 00 09 FD 8B <10 × 7B>`). `DeviceProfile::Pudding.peq_band_count()` is `Some(10)` and writes the 3-step sequence `0A 03 3F` -> `0A 06 <74B: 00 09 ...>` -> `0A 05 00 09`.
- **Moondrop EVO 2 (`fw 1.2.0`, Issue #14, Lightspeed Auto-Mapper capture):** **10 bands (`74` bytes, header `00 09`)** over Classic SPP/RFCOMM (`secure-spp`, channel `1`). Unlike Pudding, `PEQ_0_4` (`0A 05 00 04`), `PEQ_5_9` (`0A 05 05 09`), and `PEQ_0_9` (`0A 05 00 09`) all return the full 74-byte `0B 05 00 09 FF 76 <10 × 7B>` block (`preamp -2.30 dB`, bands `28 / 170 / 200 / 730 / 1100 / 2600 / 4500 / 7400 / 7694 / 8000 Hz`). Write pipeline (`0A 03 3F` -> `0A 06 <74B>` -> `0A 05 00 09`) is not yet hardware-captured on EVO 2 (`[VERIFY]`).
- **Moondrop MIRAGE (`MD-TWS-063`, `fw 3.5.2`, Issue #16, Lightspeed Auto-Mapper capture):** **10 bands (`74` bytes, header `00 09`)** over Classic SPP/RFCOMM (`secure-spp`, channel `1`). Matches Pudding's sliced read-back: `PEQ_0_4` (`0A 05 00 04`) returns 39B (`00 04`), `PEQ_5_9` (`0A 05 05 09`) returns 39B (`05 09`), and `PEQ_0_9` (`0A 05 00 09`) returns the 74-byte `0B 05 00 09 00 25 <10 × 7B>` block (`preamp +0.62 dB`, bands `40 / 159 / 632 / 2518 / 10024 / 2143 / 4487 / 6659 / 874 / 7476 Hz`). Write pipeline is not yet hardware-captured on MIRAGE (`[VERIFY]`).
- External notes: `FxxkMoondrop/ADAPTATION.md` documents a 9ECA per-point PEQ API (`GET_PEQ_CONFIG` / `GET_PEQ_POINT` / `SET_PEQ_POINT` / `COMMIT_PEQ`) without a band count and marks that client unverified on hardware (`SpaceTravel2` BLE remains `None` / fail-closed).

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

### Vector 6: GAIA V3/V4 Core PDU (`GaiaV3BleCodec` — Golden Ages 2 & Pudding)
- **Status:** `[VERIFIED]` (`FxxkMoondrop/ADAPTATION.md`, `PuddingPods/PUDDING_ADAPTATION.md`, & live Golden Ages 2 `fw 1.2.0` BLE GATT Lightspeed capture).
- **BASIC Supported Features Query TX:** `00 1D 00 01`
- **BASIC Supported Features RX (Pudding 23-byte pair list):** `00 1D 01 01 00 00 02 01 01 05 01 0D 01 0E 01 0F 01 10 01 13 01 14 01 16 01 20 01`
- **BASIC Supported Features RX (GA2 `fw 1.2.0` 27-byte pair list):** `00 1D 01 01 00 03 01 05 01 16 01 06 02 00 02 08 01 0F 01 10 01 14 01 15 01 0D 01 12 01 0E 01`
- **Firmware Query TX / RX (GA2 `fw 1.2.0`):** `00 1D 00 05` -> `00 1D 01 05 31 2E 32 2E 30`
- **ANC V2 Query TX (Pudding):** `00 1D 40 03`
- **ANC V2 Response RX (Adaptive = `04`):** `00 1D 41 03 04` (or `00 1D C0 03 04` when `type=2` RESPONSE bit is in bit 7)
- **ANC V2 Set TX (Base ANC = `01`):** `00 1D 40 04 01`
- **AudioCuration Set TX (GA2 Transparency = `04`):** `00 1D 10 04 04`
- **AudioCuration Get TX / RX (GA2 `fw 1.2.0` 4-byte Off = `00`, Static = `01`):** `00 1D 10 03` -> `00 1D 11 03 00 01 00 00` (and 0-based Transparency = `00 1D 11 03 02`)
- **Battery Query TX (L/R & L/R/Case):** `00 1D 1A 01 01 02`, `00 1D 1A 01 01 02 03`
- **Battery Response RX (GA2 L 100%, R 100%):** `00 1D 1B 01 01 64 02 64`
- **Battery Response RX (Pudding L 100%, R 100%, Case 94%):** `00 1D 1B 01 01 64 02 64 03 5E`
- **Gain Query TX / RX (GA2 Low = `02`):** `00 1D 1E 01` -> `00 1D 1F 01 02`
- **Gain Set TX (Low = `02`, Medium = `01`, High = `00`):** `00 1D 1E 02 02`, `00 1D 1E 02 01`, `00 1D 1E 02 00`
- **Multipoint Query TX / RX (GA2 Off = `00`):** `00 1D 28 01` -> `00 1D 29 01 00`
- **Multipoint Set TX (Off = `00`, On = `01`):** `00 1D 28 02 00`, `00 1D 28 02 01`
- **Indicator LED Set TX (Off = `00`, On = `01`):** `00 1D 26 02 00`, `00 1D 26 02 01`
- **5-Band BLE PEQ Read TX / RX (GA2 `fw 1.2.0`, 43 bytes = `4B` header + `39B` curve):** `00 1D 0A 05 00 04` -> `00 1D 0B 05 00 04 00 00 00 1E 0B 5C 00 00 00 00 FA 0B 5C 00 00 00 03 E8 0B 5C 00 00 00 0F A0 0B 5C 00 00 00 27 10 0B 5C 00 00 00`

### Vector 7: Bluetrum `9ECA0000` Private Protocol (`Moondrop9EcaCodec`)
- **Status:** `[VERIFIED]` framing & command IDs (`FxxkMoondrop/ADAPTATION.md`).
- **PING Command TX (`seq=1`):** `A5 01 01 7F 01 00`
- **GET_FW_VERSION Command TX (`seq=2`):** `A5 01 01 04 02 00`
- **GET_AUDIO_SOURCE Response RX (`seq=3`, Bluetooth=`0x00`):** `A5 01 02 01 03 01 00`

### Vector 8: Moondrop EVO 2 Classic SPP/RFCOMM (`fw 1.2.0`, Issue #14)
- **Status:** `[VERIFIED]` read-only probe capture (`@fishyPo0p`, OnePlus CPH2747, Android 17 / SDK 37, `secure-spp` channel `1`). Write commands, `DeviceProfile::Evo2`, `BASIC_FEATURES` (`01 01`), `MP_POLICY` (`29 03`), and `AUX_1C` (`1D 01`) decoding remain `[VERIFY]`.
- **BASIC_FEATURES TX / RX (23 bytes):** `FF 04 00 00 00 1D 00 01` -> `FF 04 00 17 00 1D 01 01 00 03 01 05 01 16 01 06 02 00 02 0F 01 10 01 14 01 15 01 0D 01 0E 01`
- **FIRMWARE TX / RX (`1.2.0`):** `FF 04 00 00 00 1D 00 05` -> `FF 04 00 05 00 1D 01 05 31 2E 32 2E 30`
- **BATTERY_LR TX / RX (`L=40%`, `R=50%`):** `FF 04 00 02 00 1D 1A 01 01 02` -> `FF 04 00 04 00 1D 1B 01 01 28 02 32`
- **BATTERY_LRC TX / RX (no case byte returned):** `FF 04 00 03 00 1D 1A 01 01 02 03` -> `FF 04 00 04 00 1D 1B 01 01 28 02 32`
- **GAIN TX / RX (`Medium = 01`):** `FF 04 00 00 00 1D 1E 01` -> `FF 04 00 01 00 1D 1F 01 01`
- **MULTIPOINT TX / RX (`Off = 00`):** `FF 04 00 00 00 1D 28 01` -> `FF 04 00 01 00 1D 29 01 00`
- **MP_POLICY TX / RX (`04`, label open):** `FF 04 00 00 00 1D 28 03` -> `FF 04 00 01 00 1D 29 03 04`
- **AUX_1C TX / RX (`01 32 00`, label open):** `FF 04 00 00 00 1D 1C 01` -> `FF 04 00 03 00 1D 1D 01 01 32 00`
- **10-Band PEQ Read TX (`PEQ_0_4`, `PEQ_5_9`, `PEQ_0_9`):** `FF 04 00 02 00 1D 0A 05 00 04`, `FF 04 00 02 00 1D 0A 05 05 09`, `FF 04 00 02 00 1D 0A 05 00 09`
- **10-Band PEQ Read RX (identical 74-byte block for all 3 queries):** `FF 04 00 4A 00 1D 0B 05 00 09 FF 76 00 1C 0C CC 00 00 8A 00 AA 09 99 00 FF 64 00 C8 10 00 00 FF E2 02 DA 0C CC 00 00 3C 04 4C 14 CC 00 00 1E 0A 28 1B 33 00 FF 94 11 94 1E 66 00 FF E2 1C E8 2C CC 00 FF 40 1E 0E 0B 4F 00 00 00 1F 40 0B 4F 00 00 00`
- **No reply:** `ANC_V1`, `ANC_AC`, `ANC_CYCLE`, `ANC_V2`, `LED`

### Vector 9: Moondrop MIRAGE Classic SPP/RFCOMM (`MD-TWS-063`, `fw 3.5.2`, Issue #16)
- **Status:** `[VERIFIED]` read-only probe capture (`@windigerbus`, Nothing A142, Android 17 / SDK 37, `secure-spp` channel `1`). Write commands, `BASIC_FEATURES` (`01 01`), `MP_POLICY` (`29 03`), and `AUX_1C` (`1D 01`) decoding remain `[VERIFY]`. PR #17 proposes routing to `DeviceProfile::Pudding` and treating case byte `0xFF` as `BudBattery::Unknown`.
- **BASIC_FEATURES TX / RX (23 bytes, identical to Pudding):** `FF 04 00 00 00 1D 00 01` -> `FF 04 00 17 00 1D 01 01 00 00 02 01 01 05 01 0D 01 0E 01 0F 01 10 01 13 01 14 01 16 01 20 01`
- **FIRMWARE TX / RX (`3.5.2`):** `FF 04 00 00 00 1D 00 05` -> `FF 04 00 05 00 1D 01 05 33 2E 35 2E 32`
- **BATTERY_LR TX / RX (`L=Unknown`, `R=80%`, `case=0xFF`):** `FF 04 00 02 00 1D 1A 01 01 02` -> `FF 04 00 06 00 1D 1B 01 01 00 02 50 03 FF`
- **BATTERY_LRC TX / RX (`L=Unknown`, `R=80%`, `case=0xFF`):** `FF 04 00 03 00 1D 1A 01 01 02 03` -> `FF 04 00 06 00 1D 1B 01 01 00 02 50 03 FF`
- **ANC_V2 TX / RX (`Off = 00`):** `FF 04 00 00 00 1D 40 03` -> `FF 04 00 01 00 1D 41 03 00`
- **GAIN TX / RX (`High = 00`):** `FF 04 00 00 00 1D 1E 01` -> `FF 04 00 01 00 1D 1F 01 00`
- **LED TX / RX (`00`, acknowledged):** `FF 04 00 00 00 1D 26 01` -> `FF 04 00 01 00 1D 27 01 00`
- **MULTIPOINT TX / RX (`Off = 00`):** `FF 04 00 00 00 1D 28 01` -> `FF 04 00 01 00 1D 29 01 00`
- **MP_POLICY TX / RX (`01`, label open):** `FF 04 00 00 00 1D 28 03` -> `FF 04 00 01 00 1D 29 03 01`
- **AUX_1C TX / RX (`01 22 01`, label open):** `FF 04 00 00 00 1D 1C 01` -> `FF 04 00 03 00 1D 1D 01 01 22 01`
- **PEQ_0_4 TX / RX (39 bytes, `00 04`):** `FF 04 00 02 00 1D 0A 05 00 04` -> `FF 04 00 27 00 1D 0B 05 00 04 00 25 00 28 08 00 00 FE B6 00 9F 08 00 00 FE 20 02 78 08 00 00 FD 30 09 D6 08 00 00 FE 02 27 28 0B 33 00 FF 10`
- **PEQ_5_9 TX / RX (39 bytes, `05 09`):** `FF 04 00 02 00 1D 0A 05 05 09` -> `FF 04 00 27 00 1D 0B 05 05 09 00 25 08 5F 08 7B 00 FE D4 11 87 28 00 00 00 B4 1A 03 06 3D 00 00 B4 03 6A 04 CD 00 FF 34 1D 34 09 48 00 00 B4`
- **PEQ_0_9 TX / RX (74 bytes, `00 09`):** `FF 04 00 02 00 1D 0A 05 00 09` -> `FF 04 00 4A 00 1D 0B 05 00 09 00 25 00 28 08 00 00 FE B6 00 9F 08 00 00 FE 20 02 78 08 00 00 FD 30 09 D6 08 00 00 FE 02 27 28 0B 33 00 FF 10 08 5F 08 7B 00 FE D4 11 87 28 00 00 00 B4 1A 03 06 3D 00 00 B4 03 6A 04 CD 00 FF 34 1D 34 09 48 00 00 B4`
- **No reply:** `ANC_V1`, `ANC_AC`, `ANC_CYCLE`

---

## 6. 5-Minute Hardware Capture Checklist (Populating `[VERIFY]` Cells)

Run this exact sequence once against your physical **Space Travel** and **Space Travel 2** earbuds (via `jericho-cli sniff` or Android `adb logcat` / HCI snoop log) to lock down every `[VERIFY]` cell in this document:

1. **Discovery Dump:** Record full SDP service list (Gen 1) and full BLE GATT service + characteristic UUID tree (Gen 2).
2. **Battery & Single-Bud Sentinel:** Capture initial battery frame with both buds out, then place **Right bud in case** and capture the updated frame to confirm the `"In Case"` sentinel byte.
3. **ANC Cycle:** Switch `Normal (Off)` -> `ANC On` -> `Transparency` -> `Wind` (if supported) and record TX/RX pairs.
4. **Gain & Game Mode:** Toggle `Low` -> `Medium` -> `High` gain and `Game Mode Off` -> `On`.
5. **5-Band PEQ Reference Capture:** Set a known test curve in the official app (e.g., Band 1 `100 Hz, +3.0 dB, Q 1.0`, Band 2 `1000 Hz, -3.0 dB, Q 2.0`, Bands 3–5 `0.0 dB`) and record the exact `0A 03`, `0A 06`, and `0A 05` 39-byte payload bytes to lock endianness and fixed-point scaling.
6. **Touch Binding Capture:** Rebind Left Single Tap and Right Long Press once to lock `TouchProtocolVersion` byte offsets.
