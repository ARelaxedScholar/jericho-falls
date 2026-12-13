//! Zero-Knowledge E2EE Multi-Device Sync Vault & Deterministic CRDT Merger
//! (`SPEC.md` §5.6.1, `AGENTS.md` §3.4).
//!
//! Runtime twin of `crates/jericho-core/verus/e2ee_crdt/spec.rs`:
//! - **Domain-Separated Key Derivation (`HKDF-SHA256`):**
//!   - `vault_id   = hex(HKDF(master_key, info="jericho-falls/v1/vault-id"))`
//!   - `auth_token = hex(HKDF(master_key, info="jericho-falls/v1/auth-token"))`
//!   - `enc_key    = HKDF(master_key, info="jericho-falls/v1/vault-enc")` (never leaves client)
//! - **Authenticated Encryption (`XChaCha20-Poly1305`):**
//!   - `JSON -> zlib deflate -> 4 KB padding -> XChaCha20-Poly1305` with
//!     `vault_id || schema_version` AAD and caller-supplied 24-byte nonce.
//! - **Deterministic Conflict-Free Merge (`merge_snapshots`):**
//!   - Per-UUID LWW records (`LwwRecord<T>`) with total tie-breaking order.
//!   - Per-`(date, device)` G-Counter stats buckets (`StatsStore::merge`).

use std::collections::BTreeMap;
use std::io::{Read, Write};

use chacha20poly1305::aead::{Aead, KeyInit, Payload};
use chacha20poly1305::{XChaCha20Poly1305, XNonce};
use flate2::Compression;
use flate2::read::ZlibDecoder;
use flate2::write::ZlibEncoder;
use hkdf::Hkdf;
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use thiserror::Error;

use crate::calibration::ListenerCalibrationProfile;
use crate::peq::PeqProfile;
use crate::stats::StatsStore;
use crate::voice::AgentEndpointConfig;

/// Current vault wire format schema version.
pub const VAULT_SCHEMA_VERSION: u32 = 1;

/// 4 KB padding quantum hiding exact plaintext size (`SPEC.md` §5.6.1).
pub const VAULT_PADDING_QUANTUM: usize = 4096;

/// HKDF info tag for public opaque `vault_id`.
pub const HKDF_INFO_VAULT_ID: &[u8] = b"jericho-falls/v1/vault-id";

/// HKDF info tag for relay Bearer `auth_token`.
pub const HKDF_INFO_AUTH_TOKEN: &[u8] = b"jericho-falls/v1/auth-token";

/// HKDF info tag for client-only encryption key (`enc_key`, never exported).
pub const HKDF_INFO_VAULT_ENC: &[u8] = b"jericho-falls/v1/vault-enc";

/// Wire blob header: `4-byte schema_version (LE) || 24-byte XChaCha20 nonce`.
const WIRE_HEADER_LEN: usize = 4 + 24;

/// Errors returned by E2EE vault derivation, encryption, or decryption.
#[derive(Debug, Clone, PartialEq, Eq, Error)]
pub enum CryptoError {
    /// Master sync key must be exactly 32 bytes (256 bits).
    #[error("invalid master key length: expected 32 bytes, found {0}")]
    InvalidMasterKeyLength(usize),
    /// Nonce must be exactly 24 bytes (192 bits) for XChaCha20-Poly1305.
    #[error("invalid nonce length: expected 24 bytes, found {0}")]
    InvalidNonceLength(usize),
    /// HKDF expansion failed.
    #[error("HKDF key derivation failed")]
    KeyDerivationFailed,
    /// Compression or serialization failed.
    #[error("vault encoding failed: {0}")]
    EncodingFailed(String),
    /// Ciphertext authentication failed (wrong key, tampered blob, or AAD mismatch).
    #[error("vault decryption/authentication failed")]
    DecryptionFailed,
    /// Ciphertext header was truncated or had an unsupported schema version.
    #[error("invalid vault ciphertext header")]
    InvalidCiphertextHeader,
}

/// Relay credentials safe to transmit to `jericho-syncd` (`SPEC.md` §4, §5.6.1).
///
/// Structurally excludes `enc_key` (`AGENTS.md` §3.4).
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct RelayCredentials {
    /// Hex-encoded 32-byte opaque vault identifier.
    pub vault_id: String,
    /// Hex-encoded 32-byte Bearer token proving write authorization.
    pub auth_token: String,
}

/// Last-Write-Wins (LWW) CRDT record with deterministic tie-breaking.
///
/// Runtime twin of `LwwRecord` in `crates/jericho-core/verus/e2ee_crdt/spec.rs`.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct LwwRecord<T> {
    /// Logical update timestamp in milliseconds.
    pub updated_at_ms: u64,
    /// Deterministic tie-breaker (e.g., hashed device id).
    pub tie_breaker: u64,
    /// Tombstone flag (`true` = deleted; wins ties over `false`).
    pub deleted: bool,
    /// Optional record payload (`None` when `deleted == true`).
    pub value: Option<T>,
}

impl<T: Serialize + Clone> LwwRecord<T> {
    fn payload_hash(&self) -> u64 {
        let bytes = serde_json::to_vec(&self.value).unwrap_or_default();
        let digest = Sha256::digest(&bytes);
        let mut head = [0u8; 8];
        if let Some(slice) = digest.get(0..8) {
            head.copy_from_slice(slice);
        }
        u64::from_le_bytes(head)
    }

    /// Commutative, associative, idempotent LWW merge matching `verus/e2ee_crdt/spec.rs`.
    #[must_use]
    pub fn merge(&self, other: &Self) -> Self {
        let other_wins = if other.updated_at_ms != self.updated_at_ms {
            other.updated_at_ms > self.updated_at_ms
        } else if other.tie_breaker != self.tie_breaker {
            other.tie_breaker > self.tie_breaker
        } else if other.deleted != self.deleted {
            other.deleted && !self.deleted
        } else {
            other.payload_hash() > self.payload_hash()
        };
        if other_wins {
            other.clone()
        } else {
            self.clone()
        }
    }
}

/// Complete client-side vault snapshot encrypted inside `jericho-vault.enc`.
#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
pub struct SyncVaultSnapshot {
    /// Schema version (`1`).
    pub schema_version: u32,
    /// Named PEQ presets keyed by UUID (LWW CRDT).
    pub peq_presets: BTreeMap<String, LwwRecord<PeqProfile>>,
    /// Layer 0 listener calibration profiles keyed by UUID (LWW CRDT).
    pub listener_profiles: BTreeMap<String, LwwRecord<ListenerCalibrationProfile>>,
    /// Registered Multi-Agent endpoints keyed by agent_id (LWW CRDT).
    pub agents: BTreeMap<String, LwwRecord<AgentEndpointConfig>>,
    /// Multi-device listening analytics buckets (G-Counter CRDT).
    pub listening_stats: StatsStore,
}

fn hkdf_derive_32(master_key: &[u8], info: &[u8]) -> Result<[u8; 32], CryptoError> {
    if master_key.len() != 32 {
        return Err(CryptoError::InvalidMasterKeyLength(master_key.len()));
    }
    let hk = Hkdf::<Sha256>::new(None, master_key);
    let mut okm = [0u8; 32];
    hk.expand(info, &mut okm)
        .map_err(|_| CryptoError::KeyDerivationFailed)?;
    Ok(okm)
}

fn hex_lower(bytes: &[u8]) -> String {
    let mut out = String::with_capacity(bytes.len() * 2);
    for &b in bytes {
        use std::fmt::Write as _;
        let _ = write!(out, "{b:02x}");
    }
    out
}

/// Derive `vault_id` and `auth_token` from a 256-bit master sync key.
///
/// Never derives or exposes `enc_key` (`AGENTS.md` §3.4).
///
/// # Errors
///
/// Returns [`CryptoError::InvalidMasterKeyLength`] if `master_key.len() != 32`.
pub fn derive_relay_credentials(master_key: &[u8]) -> Result<RelayCredentials, CryptoError> {
    let vault_id_bytes = hkdf_derive_32(master_key, HKDF_INFO_VAULT_ID)?;
    let auth_token_bytes = hkdf_derive_32(master_key, HKDF_INFO_AUTH_TOKEN)?;
    Ok(RelayCredentials {
        vault_id: hex_lower(&vault_id_bytes),
        auth_token: hex_lower(&auth_token_bytes),
    })
}

fn build_aad(vault_id: &str, schema_version: u32) -> Vec<u8> {
    let mut aad = Vec::with_capacity(vault_id.len() + 4);
    aad.extend_from_slice(vault_id.as_bytes());
    aad.extend_from_slice(&schema_version.to_le_bytes());
    aad
}

/// Compress, 4 KB pad, and encrypt a [`SyncVaultSnapshot`] using
/// `XChaCha20-Poly1305` with an explicitly supplied 192-bit `nonce`.
///
/// # Errors
///
/// Returns [`CryptoError`] on invalid key/nonce length or encoding failure.
pub fn encrypt_vault_snapshot(
    master_key: &[u8],
    nonce: &[u8],
    snapshot: &SyncVaultSnapshot,
) -> Result<Vec<u8>, CryptoError> {
    if nonce.len() != 24 {
        return Err(CryptoError::InvalidNonceLength(nonce.len()));
    }
    let creds = derive_relay_credentials(master_key)?;
    let enc_key = hkdf_derive_32(master_key, HKDF_INFO_VAULT_ENC)?;

    let json = serde_json::to_vec(snapshot)
        .map_err(|e| CryptoError::EncodingFailed(e.to_string()))?;

    let mut encoder = ZlibEncoder::new(Vec::new(), Compression::default());
    encoder
        .write_all(&json)
        .map_err(|e| CryptoError::EncodingFailed(e.to_string()))?;
    let compressed = encoder
        .finish()
        .map_err(|e| CryptoError::EncodingFailed(e.to_string()))?;

    // Frame: 4-byte compressed_len (LE) || compressed || zero-padding to 4 KB multiple.
    let unpadded_len = 4usize.saturating_add(compressed.len());
    let padded_len = unpadded_len.div_ceil(VAULT_PADDING_QUANTUM) * VAULT_PADDING_QUANTUM;
    let mut plaintext = Vec::with_capacity(padded_len);
    let comp_len_u32 = u32::try_from(compressed.len())
        .map_err(|_| CryptoError::EncodingFailed("compressed payload exceeds u32".to_owned()))?;
    plaintext.extend_from_slice(&comp_len_u32.to_le_bytes());
    plaintext.extend_from_slice(&compressed);
    plaintext.resize(padded_len, 0u8);

    let cipher = XChaCha20Poly1305::new((&enc_key).into());
    let xnonce = XNonce::from_slice(nonce);
    let aad = build_aad(&creds.vault_id, VAULT_SCHEMA_VERSION);
    let ciphertext = cipher
        .encrypt(
            xnonce,
            Payload {
                msg: &plaintext,
                aad: &aad,
            },
        )
        .map_err(|_| CryptoError::EncodingFailed("AEAD encryption failed".to_owned()))?;

    let mut blob = Vec::with_capacity(WIRE_HEADER_LEN + ciphertext.len());
    blob.extend_from_slice(&VAULT_SCHEMA_VERSION.to_le_bytes());
    blob.extend_from_slice(nonce);
    blob.extend_from_slice(&ciphertext);
    Ok(blob)
}

/// Authenticate, decrypt, unpad, and decompress a vault ciphertext blob.
///
/// # Errors
///
/// Returns [`CryptoError`] on wrong key, tampered ciphertext, AAD mismatch, or
/// corrupt compressed payload.
pub fn decrypt_vault_snapshot(
    master_key: &[u8],
    blob: &[u8],
) -> Result<SyncVaultSnapshot, CryptoError> {
    let Some(header) = blob.get(0..WIRE_HEADER_LEN) else {
        return Err(CryptoError::InvalidCiphertextHeader);
    };
    let Some(ciphertext) = blob.get(WIRE_HEADER_LEN..) else {
        return Err(CryptoError::InvalidCiphertextHeader);
    };

    let mut version_bytes = [0u8; 4];
    if let Some(v) = header.get(0..4) {
        version_bytes.copy_from_slice(v);
    }
    let schema_version = u32::from_le_bytes(version_bytes);
    if schema_version != VAULT_SCHEMA_VERSION {
        return Err(CryptoError::InvalidCiphertextHeader);
    }

    let Some(nonce_slice) = header.get(4..WIRE_HEADER_LEN) else {
        return Err(CryptoError::InvalidCiphertextHeader);
    };

    let creds = derive_relay_credentials(master_key)?;
    let enc_key = hkdf_derive_32(master_key, HKDF_INFO_VAULT_ENC)?;
    let cipher = XChaCha20Poly1305::new((&enc_key).into());
    let xnonce = XNonce::from_slice(nonce_slice);
    let aad = build_aad(&creds.vault_id, schema_version);

    let plaintext = cipher
        .decrypt(
            xnonce,
            Payload {
                msg: ciphertext,
                aad: &aad,
            },
        )
        .map_err(|_| CryptoError::DecryptionFailed)?;

    let Some(len_slice) = plaintext.get(0..4) else {
        return Err(CryptoError::DecryptionFailed);
    };
    let mut len_bytes = [0u8; 4];
    len_bytes.copy_from_slice(len_slice);
    let comp_len = usize::try_from(u32::from_le_bytes(len_bytes))
        .map_err(|_| CryptoError::DecryptionFailed)?;
    let end = 4usize
        .checked_add(comp_len)
        .ok_or(CryptoError::DecryptionFailed)?;
    let Some(compressed) = plaintext.get(4..end) else {
        return Err(CryptoError::DecryptionFailed);
    };

    let mut decoder = ZlibDecoder::new(compressed);
    let mut json = Vec::new();
    decoder
        .read_to_end(&mut json)
        .map_err(|_| CryptoError::DecryptionFailed)?;

    serde_json::from_slice(&json).map_err(|_| CryptoError::DecryptionFailed)
}

fn merge_lww_map<T: Serialize + Clone>(
    a: &BTreeMap<String, LwwRecord<T>>,
    b: &BTreeMap<String, LwwRecord<T>>,
) -> BTreeMap<String, LwwRecord<T>> {
    let mut out = a.clone();
    for (k, rec_b) in b {
        out.entry(k.clone())
            .and_modify(|existing| *existing = existing.merge(rec_b))
            .or_insert_with(|| rec_b.clone());
    }
    out
}

/// Deterministic, associative, commutative, idempotent merge of two
/// [`SyncVaultSnapshot`]s (`AGENTS.md` §3.4, `SPEC.md` §5.6.1).
#[must_use]
pub fn merge_snapshots(
    local: &SyncVaultSnapshot,
    remote: &SyncVaultSnapshot,
) -> SyncVaultSnapshot {
    SyncVaultSnapshot {
        schema_version: local.schema_version.max(remote.schema_version),
        peq_presets: merge_lww_map(&local.peq_presets, &remote.peq_presets),
        listener_profiles: merge_lww_map(&local.listener_profiles, &remote.listener_profiles),
        agents: merge_lww_map(&local.agents, &remote.agents),
        listening_stats: local.listening_stats.merge(&remote.listening_stats),
    }
}

/// Decrypt a remote ciphertext blob and merge it conflict-free with `local`.
///
/// # Errors
///
/// Propagates [`CryptoError`] if decryption fails.
pub fn decrypt_and_merge_vault(
    master_key: &[u8],
    local: &SyncVaultSnapshot,
    remote_ciphertext: &[u8],
) -> Result<SyncVaultSnapshot, CryptoError> {
    let remote = decrypt_vault_snapshot(master_key, remote_ciphertext)?;
    Ok(merge_snapshots(local, &remote))
}

/// Encrypt a JSON-serialized [`SyncVaultSnapshot`] into an authenticated 4 KB-padded blob.
///
/// # Errors
///
/// Returns [`CryptoError`] on invalid JSON, key/nonce length, or encryption failure.
pub fn encrypt_vault_snapshot_json(
    master_key: &[u8],
    nonce: &[u8],
    snapshot_json: &str,
) -> Result<Vec<u8>, CryptoError> {
    let snapshot: SyncVaultSnapshot = serde_json::from_str(snapshot_json)
        .map_err(|err| CryptoError::EncodingFailed(err.to_string()))?;
    encrypt_vault_snapshot(master_key, nonce, &snapshot)
}

/// Decrypt an authenticated vault blob into a JSON-serialized [`SyncVaultSnapshot`].
///
/// # Errors
///
/// Returns [`CryptoError`] on authentication failure or serialization failure.
pub fn decrypt_vault_snapshot_json(
    master_key: &[u8],
    ciphertext: &[u8],
) -> Result<String, CryptoError> {
    let snapshot = decrypt_vault_snapshot(master_key, ciphertext)?;
    serde_json::to_string(&snapshot).map_err(|err| CryptoError::EncodingFailed(err.to_string()))
}

/// Deterministically CRDT-merge two JSON-serialized [`SyncVaultSnapshot`]s.
///
/// # Errors
///
/// Returns [`CryptoError::EncodingFailed`] on malformed JSON.
pub fn merge_vault_snapshots_json(
    local_json: &str,
    remote_json: &str,
) -> Result<String, CryptoError> {
    let local: SyncVaultSnapshot = serde_json::from_str(local_json)
        .map_err(|err| CryptoError::EncodingFailed(err.to_string()))?;
    let remote: SyncVaultSnapshot = serde_json::from_str(remote_json)
        .map_err(|err| CryptoError::EncodingFailed(err.to_string()))?;
    let merged = merge_snapshots(&local, &remote);
    serde_json::to_string(&merged).map_err(|err| CryptoError::EncodingFailed(err.to_string()))
}

#[cfg(test)]
mod tests {
    use proptest::prelude::*;

    use super::*;
    use crate::stats::DailyDeviceBucket;

    fn arb_lww_u32() -> impl Strategy<Value = LwwRecord<u32>> {
        (any::<u64>(), any::<u64>(), any::<bool>(), prop::option::of(any::<u32>())).prop_map(
            |(updated_at_ms, tie_breaker, deleted, value)| LwwRecord {
                updated_at_ms,
                tie_breaker,
                deleted,
                value,
            },
        )
    }

    proptest! {
        /// Pins runtime `LwwRecord::merge` and `merge_gcounter` to the frozen
        /// `verus/e2ee_crdt/spec.rs` semilattice laws (commutativity,
        /// associativity, idempotence).
        #[test]
        fn lww_merge_satisfies_crdt_semilattice_laws(
            a in arb_lww_u32(),
            b in arb_lww_u32(),
            c in arb_lww_u32(),
        ) {
            prop_assert_eq!(a.merge(&b), b.merge(&a));
            prop_assert_eq!(a.merge(&a), a.clone());
            prop_assert_eq!(a.merge(&b).merge(&c), a.merge(&b.merge(&c)));
        }

        #[test]
        fn gcounter_merge_satisfies_crdt_semilattice_laws(
            a in any::<u64>(),
            b in any::<u64>(),
            c in any::<u64>(),
        ) {
            use crate::stats::merge_gcounter;
            prop_assert_eq!(merge_gcounter(a, b), merge_gcounter(b, a));
            prop_assert_eq!(merge_gcounter(a, a), a);
            prop_assert_eq!(merge_gcounter(merge_gcounter(a, b), c), merge_gcounter(a, merge_gcounter(b, c)));
            prop_assert!(merge_gcounter(a, b) >= a);
            prop_assert!(merge_gcounter(a, b) >= b);
        }
    }

    #[test]
    fn relay_credentials_never_expose_enc_key_and_domains_are_distinct() {
        let master = [0x42u8; 32];
        let creds = derive_relay_credentials(&master).expect("derive creds");
        let enc_key_hex = hex_lower(&hkdf_derive_32(&master, HKDF_INFO_VAULT_ENC).expect("enc"));

        assert_ne!(creds.vault_id, creds.auth_token);
        assert_ne!(creds.vault_id, enc_key_hex);
        assert_ne!(creds.auth_token, enc_key_hex);
        let serialized = serde_json::to_string(&creds).expect("json");
        assert!(!serialized.contains(&enc_key_hex));
    }

    #[test]
    fn vault_encrypt_decrypt_and_merge_round_trips_and_rejects_tampering() {
        let master = [0x11u8; 32];
        let nonce = [0x22u8; 24];

        let mut local = SyncVaultSnapshot {
            schema_version: VAULT_SCHEMA_VERSION,
            ..Default::default()
        };
        local.listening_stats.buckets.insert(
            "2026-12-12::linux".to_owned(),
            DailyDeviceBucket {
                total_secs: 600,
                ..Default::default()
            },
        );

        let mut remote = SyncVaultSnapshot {
            schema_version: VAULT_SCHEMA_VERSION,
            ..Default::default()
        };
        remote.listening_stats.buckets.insert(
            "2026-12-12::android".to_owned(),
            DailyDeviceBucket {
                total_secs: 900,
                ..Default::default()
            },
        );

        let mut blob = encrypt_vault_snapshot(&master, &nonce, &remote).expect("encrypt");
        // Ciphertext payload is padded to 4 KB quantum (+ 28-byte header + 16-byte Poly1305 tag).
        assert_eq!((blob.len() - WIRE_HEADER_LEN - 16) % VAULT_PADDING_QUANTUM, 0);

        let merged = decrypt_and_merge_vault(&master, &local, &blob).expect("decrypt + merge");
        assert_eq!(merged.listening_stats.buckets.len(), 2);

        // Tampering any ciphertext byte must fail AEAD verification.
        if let Some(last) = blob.last_mut() {
            *last ^= 0xFF;
        }
        assert_eq!(
            decrypt_vault_snapshot(&master, &blob),
            Err(CryptoError::DecryptionFailed)
        );
    }
}
