//! Frozen Verus contract for Release Gate 2 (`v0.2`) E2EE key separation and
//! deterministic CRDT merge laws (`AGENTS.md` §3.4, `SPEC.md` §5.6.1).
//!
//! This contract freezes and proves:
//! 1. **Domain-Separated Key Derivation (`AGENTS.md` §3.4):** the three HKDF
//!    domains (`VaultId`, `AuthToken`, `EncKey`) have pairwise distinct domain
//!    tags, and `build_relay_credentials` never exposes `EncKey` (neither in
//!    `vault_id_domain` nor in `auth_token_domain`, nor in trace exports).
//! 2. **LWW Record CRDT Merge Laws (`merge_lww`):** for all records `a, b, c`:
//!    - Commutativity: `merge_lww(a, b) == merge_lww(b, a)`
//!    - Associativity: `merge_lww(merge_lww(a, b), c) == merge_lww(a, merge_lww(b, c))`
//!    - Idempotence:   `merge_lww(a, a) == a`
//! 3. **G-Counter CRDT Merge Laws (`merge_gcounter`):** for all counters `a, b, c`:
//!    - Commutativity: `merge_gcounter(a, b) == merge_gcounter(b, a)`
//!    - Associativity: `merge_gcounter(merge_gcounter(a, b), c) == merge_gcounter(a, merge_gcounter(b, c))`
//!    - Idempotence:   `merge_gcounter(a, a) == a`
//!    - Monotonicity:  `merge_gcounter(a, b) >= a && merge_gcounter(a, b) >= b`
//!
//! `crates/jericho-core/src/vault.rs` is the runtime twin of these contracts.
//! Freeze this file with:
//!
//! ```text
//! edw freeze crates/jericho-core/verus/e2ee_crdt/spec.rs \
//!   --out crates/jericho-core/verus/e2ee_crdt/spec.edw.lock.json --json
//! ```

use vstd::prelude::*;

verus! {

/// HKDF-SHA256 key derivation domains (`SPEC.md` §5.6.1).
#[derive(PartialEq, Eq)]
pub enum KeyDomain {
    /// `"jericho-falls/v1/vault-id"` — public opaque vault identifier.
    VaultId,
    /// `"jericho-falls/v1/auth-token"` — relay Bearer write token.
    AuthToken,
    /// `"jericho-falls/v1/vault-enc"` — client-only XChaCha20-Poly1305 key.
    EncKey,
}

/// Relay credential bundle proving `EncKey` is structurally excluded.
#[derive(PartialEq, Eq)]
pub struct RelayCredentialDomains {
    pub vault_id_domain: KeyDomain,
    pub auth_token_domain: KeyDomain,
}

/// Abstract Last-Write-Wins (LWW) CRDT record with total deterministic tie-breaking.
#[derive(PartialEq, Eq)]
pub struct LwwRecord {
    pub updated_at_ms: u64,
    pub tie_breaker: u64,
    pub deleted: bool,
    pub payload_hash: u64,
}

/// Numeric HKDF domain tag ensuring pairwise separation.
pub open spec fn domain_tag(d: KeyDomain) -> u8 {
    match d {
        KeyDomain::VaultId => 1u8,
        KeyDomain::AuthToken => 2u8,
        KeyDomain::EncKey => 3u8,
    }
}

/// True iff a key domain may legally leave the client in relay credentials or traces.
pub open spec fn is_exportable_domain(d: KeyDomain) -> bool {
    match d {
        KeyDomain::VaultId => true,
        KeyDomain::AuthToken => true,
        KeyDomain::EncKey => false,
    }
}

/// Strict total order on `LwwRecord` used for conflict-free LWW resolution.
///
/// Higher `updated_at_ms` wins; ties break deterministically by `tie_breaker`,
/// then tombstone precedence (`deleted == true` beats `false`), then `payload_hash`.
pub open spec fn lww_gt(a: LwwRecord, b: LwwRecord) -> bool {
    if a.updated_at_ms != b.updated_at_ms {
        a.updated_at_ms > b.updated_at_ms
    } else if a.tie_breaker != b.tie_breaker {
        a.tie_breaker > b.tie_breaker
    } else if a.deleted != b.deleted {
        a.deleted && !b.deleted
    } else {
        a.payload_hash > b.payload_hash
    }
}

/// Pure specification of LWW record merge.
pub open spec fn merge_lww_spec(a: LwwRecord, b: LwwRecord) -> LwwRecord {
    if lww_gt(b, a) { b } else { a }
}

/// Pure specification of per-device G-Counter merge.
pub open spec fn merge_gcounter_spec(a: u64, b: u64) -> u64 {
    if b > a { b } else { a }
}

/// Executable contract for verified E2EE key separation and CRDT merge primitives.
pub trait E2eeCrdtSpec {
    /// Return the unique HKDF domain tag for `d`.
    fn hkdf_domain_tag(d: KeyDomain) -> (tag: u8)
        ensures
            tag == domain_tag(d),
            domain_tag(KeyDomain::VaultId) != domain_tag(KeyDomain::AuthToken),
            domain_tag(KeyDomain::VaultId) != domain_tag(KeyDomain::EncKey),
            domain_tag(KeyDomain::AuthToken) != domain_tag(KeyDomain::EncKey);

    /// Construct relay credentials and prove `EncKey` is never exported.
    fn relay_credential_domains() -> (creds: RelayCredentialDomains)
        ensures
            creds.vault_id_domain == KeyDomain::VaultId,
            creds.auth_token_domain == KeyDomain::AuthToken,
            creds.vault_id_domain != KeyDomain::EncKey,
            creds.auth_token_domain != KeyDomain::EncKey,
            is_exportable_domain(creds.vault_id_domain),
            is_exportable_domain(creds.auth_token_domain),
            !is_exportable_domain(KeyDomain::EncKey);

    /// Merge two LWW records, proving commutativity, associativity, and idempotence.
    fn merge_lww(a: LwwRecord, b: LwwRecord) -> (res: LwwRecord)
        ensures
            res == merge_lww_spec(a, b),
            merge_lww_spec(a, b) == merge_lww_spec(b, a),
            merge_lww_spec(a, a) == a,
            forall|c: LwwRecord|
                #[trigger] merge_lww_spec(merge_lww_spec(a, b), c)
                    == merge_lww_spec(a, merge_lww_spec(b, c));

    /// Merge two monotonic G-Counter values, proving semilattice laws and monotonicity.
    fn merge_gcounter(a: u64, b: u64) -> (res: u64)
        ensures
            res == merge_gcounter_spec(a, b),
            res >= a && res >= b,
            merge_gcounter_spec(a, b) == merge_gcounter_spec(b, a),
            merge_gcounter_spec(a, a) == a,
            forall|c: u64|
                #[trigger] merge_gcounter_spec(merge_gcounter_spec(a, b), c)
                    == merge_gcounter_spec(a, merge_gcounter_spec(b, c));
}

}
