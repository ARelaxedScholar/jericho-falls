//! Verified implementation of the frozen `E2eeCrdtSpec` contract.
//!
//! Runtime twin: `crates/jericho-core/src/vault.rs`.
//! Staged by `edelweiss` and checked with `verus --no-cheating`.

use vstd::prelude::*;
use crate::spec::{
    E2eeCrdtSpec, KeyDomain, LwwRecord, RelayCredentialDomains, merge_gcounter_spec,
    merge_lww_spec,
};

verus! {

/// Marker type binding the executable E2EE/CRDT kernel to `E2eeCrdtSpec`.
pub struct E2eeCrdtKernel;

impl E2eeCrdtSpec for E2eeCrdtKernel {
    fn hkdf_domain_tag(d: KeyDomain) -> (tag: u8) {
        match d {
            KeyDomain::VaultId => 1u8,
            KeyDomain::AuthToken => 2u8,
            KeyDomain::EncKey => 3u8,
        }
    }

    fn relay_credential_domains() -> (creds: RelayCredentialDomains) {
        RelayCredentialDomains {
            vault_id_domain: KeyDomain::VaultId,
            auth_token_domain: KeyDomain::AuthToken,
        }
    }

    fn merge_lww(a: LwwRecord, b: LwwRecord) -> (res: LwwRecord) {
        let b_wins = if b.updated_at_ms != a.updated_at_ms {
            b.updated_at_ms > a.updated_at_ms
        } else if b.tie_breaker != a.tie_breaker {
            b.tie_breaker > a.tie_breaker
        } else if b.deleted != a.deleted {
            b.deleted && !a.deleted
        } else {
            b.payload_hash > a.payload_hash
        };

        proof {
            assert(merge_lww_spec(a, b) == merge_lww_spec(b, a));
            assert(merge_lww_spec(a, a) == a);
            assert forall|c: LwwRecord|
                #[trigger] merge_lww_spec(merge_lww_spec(a, b), c)
                    == merge_lww_spec(a, merge_lww_spec(b, c))
            by {};
        }

        if b_wins { b } else { a }
    }

    fn merge_gcounter(a: u64, b: u64) -> (res: u64) {
        proof {
            assert(merge_gcounter_spec(a, b) == merge_gcounter_spec(b, a));
            assert(merge_gcounter_spec(a, a) == a);
            assert forall|c: u64|
                #[trigger] merge_gcounter_spec(merge_gcounter_spec(a, b), c)
                    == merge_gcounter_spec(a, merge_gcounter_spec(b, c))
            by {};
        }
        if b > a { b } else { a }
    }
}

}
