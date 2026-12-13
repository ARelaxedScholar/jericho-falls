//! Required `edelweiss` formal-verification gate.
//!
//! Run with `cargo test -p jericho-core --features edelweiss -- --nocapture`.
//!
//! When a `verus` binary is on `PATH` this gate runs
//! [`edelweiss::verify_with_lockfile`] against each frozen contract in
//! `verus/` and requires a `Verified` verdict from the pinned toolchain:
//!
//! * `verus/gain_readback/` — the `1F 01` gain read-back classifier.
//! * `verus/dsp_bounds/` — the integer DSP bounds (gain clamp, fitted band
//!   count, undo depth, ISO 226 shape table, and hardware band-list sanitizer).
//! * `verus/device_session/` — the sans-I/O `DeviceSession` state machine
//!   (PEQ write ordering `0A 03 -> 0A 06 -> 0A 05`, Dual-MAC session isolation,
//!   stale LE address rotation, spatial audio `30°` head-tracking default, and
//!   single-bud battery sentinel preservation).
//! * `verus/e2ee_crdt/` — Release Gate 2 (`v0.2`) E2EE HKDF domain key
//!   separation (`enc_key` never exported) and LWW / G-Counter CRDT semilattice
//!   merge laws (commutativity, associativity, idempotence, monotonicity).
//!
//! The **on-disk** `spec.rs` is passed as the spec override, so a lockfile
//! that no longer matches the checked-in spec is rejected as stale
//! (`SpecHashMismatch`) instead of silently verifying the old text stored in
//! the lockfile.
//!
//! When `verus` is not installed the gate records the toolchain gap and does
//! not fail; the always-on `proptest` / exhaustive property tests in the
//! modules and `protocol_vectors.rs` remain the enforced fallback. A verifier
//! that is installed but rejects a proof, or whose version does not match the
//! pin, fails the gate.
#![cfg(feature = "edelweiss")]
#![allow(
    clippy::indexing_slicing,
    clippy::unwrap_used,
    clippy::expect_used,
    clippy::panic
)]

use std::fs;
use std::path::{Path, PathBuf};
use std::process::Command;

/// Verus release the frozen lockfiles and proofs were produced with.
///
/// Bump this together with both `spec.edw.lock.json` files (re-freeze) and the
/// CI/devShell `verus` install; `edelweiss` independently rejects any other
/// version with `VerifierVersionMismatch`.
const PINNED_VERUS_VERSION: &str = "0.2026.12.06.d8ac11a";

/// Frozen proof directories under `crates/jericho-core/verus/`.
const PROOF_DIRS: [&str; 4] = ["gain_readback", "dsp_bounds", "device_session", "e2ee_crdt"];

fn proof_dir(name: &str) -> PathBuf {
    Path::new(env!("CARGO_MANIFEST_DIR"))
        .join("verus")
        .join(name)
}

/// Installed `verus` version, or `None` when the binary is not on `PATH`.
///
/// A binary that exists but cannot report a version is treated as installed
/// and mismatched (the gate then fails) rather than as an absent toolchain.
fn installed_verus_version() -> Option<String> {
    let output = match Command::new("verus").arg("--version").output() {
        Ok(output) => output,
        Err(error) if error.kind() == std::io::ErrorKind::NotFound => return None,
        Err(error) => panic!("`verus --version` could not be executed: {error}"),
    };
    assert!(
        output.status.success(),
        "`verus --version` exited with {}; an installed verifier must work",
        output.status
    );
    let stdout = String::from_utf8_lossy(&output.stdout);
    let version = stdout
        .lines()
        .find_map(|line| line.trim().strip_prefix("Version:"))
        .map(|version| version.trim().to_string());
    Some(version.unwrap_or_else(|| stdout.trim().to_string()))
}

/// `true` when `verus` is absent and the property-test fallback applies.
fn verus_is_absent() -> bool {
    installed_verus_version().is_none()
}

/// Run every frozen-contract check for one proof directory.
///
/// The lockfile schema, verifier pin, and on-disk spec/lockfile equality are
/// checked even when `verus` is absent; only a genuinely missing verifier
/// downgrades to a recorded `GAP`. An installed verifier must match the pin
/// and must return exit code `0` with a `Verified` verdict.
fn assert_frozen_proof_verifies(name: &str) {
    let candidate = proof_dir(name);
    let spec = candidate.join("spec.rs");
    let lock = candidate.join("spec.edw.lock.json");
    assert!(spec.is_file(), "{name}: missing frozen spec at {spec:?}");
    assert!(lock.is_file(), "{name}: missing lockfile at {lock:?}");
    assert!(
        candidate.join("src").join("lib.rs").is_file(),
        "{name}: missing verified candidate at {candidate:?}"
    );

    let lockfile = edelweiss::Lockfile::load(&lock).expect("load frozen lockfile");
    assert_eq!(
        lockfile.schema_version,
        edelweiss::LOCKFILE_SCHEMA_VERSION,
        "{name}: lockfile schema version is stale; re-freeze the spec"
    );
    assert_eq!(
        lockfile.verifier_version, PINNED_VERUS_VERSION,
        "{name}: lockfile was frozen with a different verus version; re-freeze with the pinned toolchain"
    );

    // Use the on-disk spec for the verification check: a lockfile that no
    // longer matches the checked-in spec fails as stale before `verus` runs.
    let on_disk_spec = fs::read_to_string(&spec).expect("read frozen spec");
    assert_eq!(
        on_disk_spec.replace("\r\n", "\n"),
        lockfile.spec_content,
        "{name}: spec.rs has drifted from the frozen lockfile; re-run `edw freeze`"
    );

    let Some(version) = installed_verus_version() else {
        eprintln!(
            "GAP: `verus` not on PATH — skipping edelweiss verification of {name}; \
             the always-on property tests remain the enforced fallback"
        );
        return;
    };
    assert_eq!(
        version, PINNED_VERUS_VERSION,
        "{name}: installed verus does not match the pinned verifier version"
    );

    let report =
        edelweiss::verify_with_lockfile(&candidate, &lock, Some(&spec)).expect("edelweiss run");
    eprintln!("edelweiss {name} verdict: {}", report.to_json_value());
    eprintln!(
        "verus diagnostics ({name}):\n{}",
        report.verifier_diagnostics.trim()
    );

    assert_eq!(
        report.verifier_exit_code, 0,
        "{name}: pinned verus rejected the proof"
    );
    assert!(
        report.is_verified(),
        "{name}: the frozen proof did not verify: {}",
        report.to_json_value()
    );
}

#[test]
fn edelweiss_links_and_reports_verus_toolchain_state() {
    assert_eq!(
        edelweiss::LOCKFILE_SCHEMA_VERSION,
        1,
        "unexpected edelweiss lockfile schema version"
    );
    assert_eq!(
        jericho_core::formal::LOCKFILE_SCHEMA_VERSION,
        edelweiss::LOCKFILE_SCHEMA_VERSION,
        "core and edelweiss disagree on the lockfile schema version"
    );

    match installed_verus_version() {
        Some(version) => {
            assert_eq!(
                version, PINNED_VERUS_VERSION,
                "installed verus must match the pinned verifier version"
            );
            eprintln!("edelweiss gate: verus available ({version}) — freeze/verification can run");
        }
        None => {
            eprintln!(
                "GAP: `verus` not on PATH — edelweiss freeze/verify deferred; \
                 proptest property tests remain the enforced fallback"
            );
        }
    }
}

#[test]
fn frozen_gain_readback_proof_verifies() {
    assert_frozen_proof_verifies("gain_readback");
}

#[test]
fn frozen_dsp_bounds_proof_verifies() {
    assert_frozen_proof_verifies("dsp_bounds");
}

#[test]
fn frozen_device_session_proof_verifies() {
    assert_frozen_proof_verifies("device_session");
}

#[test]
fn frozen_e2ee_crdt_proof_verifies() {
    assert_frozen_proof_verifies("e2ee_crdt");
}

#[test]
fn stale_lockfile_is_rejected_by_on_disk_spec_binding() {
    if verus_is_absent() {
        eprintln!(
            "GAP: `verus` not on PATH — stale-lockfile binding checks deferred; \
             the pre-verification spec/lockfile equality checks still run above"
        );
        return;
    }

    for name in PROOF_DIRS {
        let candidate = proof_dir(name);
        let spec = candidate.join("spec.rs");
        let lock = candidate.join("spec.edw.lock.json");

        let drifted_spec = std::env::temp_dir().join(format!(
            "jericho_{name}_drift_{}_{}.rs",
            std::process::id(),
            std::time::SystemTime::now()
                .duration_since(std::time::UNIX_EPOCH)
                .expect("system clock before unix epoch")
                .as_nanos()
        ));
        let mut drifted = fs::read_to_string(&spec).expect("read frozen spec");
        drifted.push_str("\n// untracked drift: this text is not in the frozen lockfile\n");
        fs::write(&drifted_spec, drifted).expect("write drifted spec copy");

        let report = edelweiss::verify_with_lockfile(&candidate, &lock, Some(&drifted_spec));
        let _ = fs::remove_file(&drifted_spec);
        let report = report.expect("edelweiss run");

        match &report.verdict {
            edelweiss::Verdict::Rejected(violations) => {
                assert!(
                    violations
                        .iter()
                        .any(|violation| violation.kind
                            == edelweiss::ViolationKind::SpecHashMismatch),
                    "{name}: expected SpecHashMismatch for a drifted on-disk spec, got {violations:?}"
                );
            }
            edelweiss::Verdict::Verified(_) => {
                panic!("{name}: a drifted on-disk spec must invalidate the frozen lockfile");
            }
        }
    }
}
