//! Milestone 6 CLI commands: Zero-Knowledge E2EE Sync (`jericho sync`) and
//! Listening Insights (`jericho stats`) (`SPEC.md` §5.6, §5.10).

use std::collections::BTreeMap;
use std::fs;
use std::io::Read as _;
use std::path::{Path, PathBuf};
use std::time::{SystemTime, UNIX_EPOCH};

use clap::{Subcommand, ValueEnum};
use jericho_core::{
    ListeningStatsTracker, ListeningSummaryReport, SyncVaultSnapshot, decrypt_vault_snapshot,
    derive_relay_credentials, encrypt_vault_snapshot, merge_snapshots,
};

use crate::transport::{format_hex_bytes, parse_hex_bytes};

#[derive(Debug, Subcommand)]
pub enum SyncCommand {
    /// Generate a fresh 256-bit Master Sync Key and store it locally.
    Init {
        /// Override local data directory (defaults to `~/.config/jericho-falls`).
        #[arg(long)]
        data_dir: Option<PathBuf>,
    },
    /// Pair this device by importing an existing 64-hex-char Master Sync Key.
    Pair {
        /// 32-byte Master Sync Key encoded as 64 hex characters.
        #[arg(long)]
        key: String,
        /// Override local data directory.
        #[arg(long)]
        data_dir: Option<PathBuf>,
    },
    /// Encrypt local vault with XChaCha20-Poly1305 and write `<vault_id>.jfvault` to a sync folder.
    Push {
        /// Target folder (e.g. Syncthing, Drive, or local backup directory).
        #[arg(long)]
        folder: PathBuf,
        /// Override local data directory.
        #[arg(long)]
        data_dir: Option<PathBuf>,
    },
    /// Decrypt `<vault_id>.jfvault` from a sync folder and CRDT-merge into the local vault.
    Pull {
        /// Source folder containing `<vault_id>.jfvault`.
        #[arg(long)]
        folder: PathBuf,
        /// Override local data directory.
        #[arg(long)]
        data_dir: Option<PathBuf>,
    },
}

#[derive(Debug, Clone, Copy, ValueEnum)]
pub enum StatsRangeArg {
    Week,
    Month,
    All,
}

fn default_data_dir() -> Result<PathBuf, String> {
    if let Ok(xdg) = std::env::var("XDG_CONFIG_HOME") {
        if !xdg.trim().is_empty() {
            return Ok(PathBuf::from(xdg).join("jericho-falls"));
        }
    }
    if let Ok(home) = std::env::var("HOME") {
        if !home.trim().is_empty() {
            return Ok(PathBuf::from(home).join(".config").join("jericho-falls"));
        }
    }
    Err("unable to determine config directory; pass --data-dir explicitly".to_owned())
}

fn resolve_data_dir(override_dir: Option<PathBuf>) -> Result<PathBuf, String> {
    match override_dir {
        Some(dir) => Ok(dir),
        None => default_data_dir(),
    }
}

fn key_path(data_dir: &Path) -> PathBuf {
    data_dir.join("sync_key.hex")
}

fn vault_json_path(data_dir: &Path) -> PathBuf {
    data_dir.join("vault.json")
}

#[cfg(unix)]
fn fill_os_random(buf: &mut [u8]) -> Result<(), String> {
    let mut f = fs::File::open("/dev/urandom")
        .map_err(|e| format!("failed to open /dev/urandom for OS entropy: {e}"))?;
    f.read_exact(buf)
        .map_err(|e| format!("failed to read OS entropy: {e}"))
}

#[cfg(not(unix))]
fn fill_os_random(buf: &mut [u8]) -> Result<(), String> {
    // Fallback mixing system clock nanos for non-Unix targets without extra crates.
    let nanos = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_nanos())
        .unwrap_or(0);
    let mut state = (nanos as u64) ^ ((nanos >> 64) as u64) ^ 0x9E37_79B9_7F4A_7C15;
    for byte in buf.iter_mut() {
        state ^= state << 13;
        state ^= state >> 7;
        state ^= state << 17;
        *byte = (state & 0xFF) as u8;
    }
    Ok(())
}

fn write_secret_file(path: &Path, content: &str) -> Result<(), String> {
    if let Some(parent) = path.parent() {
        fs::create_dir_all(parent)
            .map_err(|e| format!("failed to create {}: {e}", parent.display()))?;
    }
    fs::write(path, content).map_err(|e| format!("failed to write {}: {e}", path.display()))?;
    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt as _;
        let perms = fs::Permissions::from_mode(0o600);
        let _ = fs::set_permissions(path, perms);
    }
    Ok(())
}

fn load_master_key(data_dir: &Path) -> Result<[u8; 32], String> {
    let path = key_path(data_dir);
    let raw = fs::read_to_string(&path).map_err(|e| {
        format!(
            "missing master sync key at {} ({e}); run `jericho sync init` or `jericho sync pair` first",
            path.display()
        )
    })?;
    let bytes = parse_hex_bytes(raw.trim())?;
    if bytes.len() != 32 {
        return Err(format!(
            "invalid master sync key length: expected 32 bytes (64 hex chars), got {}",
            bytes.len()
        ));
    }
    let mut key = [0u8; 32];
    key.copy_from_slice(&bytes);
    Ok(key)
}

fn load_local_snapshot(data_dir: &Path) -> Result<SyncVaultSnapshot, String> {
    let path = vault_json_path(data_dir);
    if !path.exists() {
        return Ok(SyncVaultSnapshot::default());
    }
    let raw = fs::read_to_string(&path)
        .map_err(|e| format!("failed to read {}: {e}", path.display()))?;
    serde_json::from_str(&raw).map_err(|e| format!("corrupt local vault JSON: {e}"))
}

fn save_local_snapshot(data_dir: &Path, snapshot: &SyncVaultSnapshot) -> Result<(), String> {
    fs::create_dir_all(data_dir)
        .map_err(|e| format!("failed to create {}: {e}", data_dir.display()))?;
    let json = serde_json::to_string_pretty(snapshot)
        .map_err(|e| format!("failed to serialize vault snapshot: {e}"))?;
    let path = vault_json_path(data_dir);
    fs::write(&path, json).map_err(|e| format!("failed to write {}: {e}", path.display()))
}

fn encode_compact_hex(bytes: &[u8]) -> String {
    let mut out = String::with_capacity(bytes.len() * 2);
    for &b in bytes {
        use std::fmt::Write as _;
        let _ = write!(out, "{b:02x}");
    }
    out
}

pub fn run_sync_command(cmd: SyncCommand) -> Result<String, String> {
    match cmd {
        SyncCommand::Init { data_dir } => {
            let dir = resolve_data_dir(data_dir)?;
            let mut key = [0u8; 32];
            fill_os_random(&mut key)?;
            let key_hex = encode_compact_hex(&key);
            write_secret_file(&key_path(&dir), &format!("{key_hex}\n"))?;
            let creds = derive_relay_credentials(&key).map_err(|e| e.to_string())?;
            let snapshot = load_local_snapshot(&dir)?;
            save_local_snapshot(&dir, &snapshot)?;
            Ok(format!(
                "Initialized E2EE Sync Vault\n  Data dir : {}\n  Vault ID : {}\n  Sync Key : {} (keep private; scan/paste on other devices to pair)",
                dir.display(),
                creds.vault_id,
                key_hex,
            ))
        }
        SyncCommand::Pair { key, data_dir } => {
            let dir = resolve_data_dir(data_dir)?;
            let bytes = parse_hex_bytes(&key)?;
            if bytes.len() != 32 {
                return Err(format!(
                    "expected 32-byte (64 hex char) Master Sync Key, got {} bytes",
                    bytes.len()
                ));
            }
            let compact = encode_compact_hex(&bytes);
            write_secret_file(&key_path(&dir), &format!("{compact}\n"))?;
            let creds = derive_relay_credentials(&bytes).map_err(|e| e.to_string())?;
            Ok(format!(
                "Paired device with E2EE Sync Vault\n  Data dir : {}\n  Vault ID : {}\n  Key hex  : [stored with 0600 permissions]",
                dir.display(),
                creds.vault_id,
            ))
        }
        SyncCommand::Push { folder, data_dir } => {
            let dir = resolve_data_dir(data_dir)?;
            let key = load_master_key(&dir)?;
            let creds = derive_relay_credentials(&key).map_err(|e| e.to_string())?;
            let local = load_local_snapshot(&dir)?;

            let mut nonce = [0u8; 24];
            fill_os_random(&mut nonce)?;
            let blob = encrypt_vault_snapshot(&key, &nonce, &local).map_err(|e| e.to_string())?;

            fs::create_dir_all(&folder)
                .map_err(|e| format!("failed to create sync folder {}: {e}", folder.display()))?;
            let target = folder.join(format!("{}.jfvault", creds.vault_id));
            fs::write(&target, &blob)
                .map_err(|e| format!("failed to write {}: {e}", target.display()))?;

            Ok(format!(
                "Pushed encrypted vault\n  Vault ID : {}\n  Blob     : {} ({} bytes, 4 KB padded XChaCha20-Poly1305)\n  Nonce    : {}",
                creds.vault_id,
                target.display(),
                blob.len(),
                format_hex_bytes(&nonce),
            ))
        }
        SyncCommand::Pull { folder, data_dir } => {
            let dir = resolve_data_dir(data_dir)?;
            let key = load_master_key(&dir)?;
            let creds = derive_relay_credentials(&key).map_err(|e| e.to_string())?;
            let source = folder.join(format!("{}.jfvault", creds.vault_id));
            let blob = fs::read(&source)
                .map_err(|e| format!("failed to read remote vault {}: {e}", source.display()))?;

            let remote = decrypt_vault_snapshot(&key, &blob).map_err(|e| e.to_string())?;
            let local = load_local_snapshot(&dir)?;
            let merged = merge_snapshots(&local, &remote);
            save_local_snapshot(&dir, &merged)?;

            Ok(format!(
                "Pulled and CRDT-merged encrypted vault\n  Vault ID       : {}\n  PEQ presets    : {}\n  Ear profiles   : {}\n  Stats buckets  : {}",
                creds.vault_id,
                merged.peq_presets.len(),
                merged.listener_profiles.len(),
                merged.listening_stats.buckets.len(),
            ))
        }
    }
}

/// Convert a Unix timestamp (seconds) to civil `YYYY-MM-DD` (Howard Hinnant's algorithm).
fn unix_days_to_iso_date(days_since_epoch: i64) -> String {
    let z = days_since_epoch + 719_468;
    let era = if z >= 0 { z } else { z - 146_096 } / 146_097;
    let doe = z - era * 146_097;
    let yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365;
    let y = yoe + era * 400;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let d = doy - (153 * mp + 2) / 5 + 1;
    let m = mp + if mp < 10 { 3 } else { -9 };
    let year = y + i64::from(m <= 2);
    format!("{year:04}-{m:02}-{d:02}")
}

fn start_date_for_range(range: StatsRangeArg, today_days: i64) -> Option<String> {
    match range {
        StatsRangeArg::Week => Some(unix_days_to_iso_date(today_days - 6)),
        StatsRangeArg::Month => Some(unix_days_to_iso_date(today_days - 29)),
        StatsRangeArg::All => None,
    }
}

fn format_duration_hms(secs: u64) -> String {
    let hours = secs / 3600;
    let mins = (secs % 3600) / 60;
    if hours > 0 {
        format!("{hours}h {mins:02}m")
    } else if mins > 0 {
        format!("{mins}m {}s", secs % 60)
    } else {
        format!("{secs}s")
    }
}

fn format_top_breakdown(map: &BTreeMap<String, u64>, limit: usize) -> String {
    if map.is_empty() {
        return "  (none)".to_owned();
    }
    let mut entries: Vec<(&String, &u64)> = map.iter().collect();
    entries.sort_by(|a, b| b.1.cmp(a.1).then_with(|| a.0.cmp(b.0)));
    entries
        .into_iter()
        .take(limit)
        .map(|(k, v)| format!("  - {k}: {}", format_duration_hms(*v)))
        .collect::<Vec<_>>()
        .join("\n")
}

pub fn format_stats_report(range: StatsRangeArg, report: &ListeningSummaryReport) -> String {
    let range_label = match range {
        StatsRangeArg::Week => "Last 7 days",
        StatsRangeArg::Month => "Last 30 days",
        StatsRangeArg::All => "All time",
    };
    format!(
        "Listening Insights ({range_label})\n\
         Total listening time: {}\n\
         \n\
         By Earbud Model:\n{}\n\
         \n\
         By ANC Mode:\n{}\n\
         \n\
         By PEQ Profile:\n{}\n\
         \n\
         Top Artists:\n{}",
        format_duration_hms(report.total_secs),
        format_top_breakdown(&report.secs_by_model, 5),
        format_top_breakdown(&report.secs_by_anc, 5),
        format_top_breakdown(&report.secs_by_profile, 5),
        format_top_breakdown(&report.secs_by_artist, 5),
    )
}

pub fn run_stats_command(
    range: StatsRangeArg,
    data_dir: Option<PathBuf>,
) -> Result<String, String> {
    let dir = resolve_data_dir(data_dir)?;
    let snapshot = load_local_snapshot(&dir)?;
    let storage_json = serde_json::to_string(&snapshot.listening_stats)
        .map_err(|e| format!("failed to serialize stats store: {e}"))?;
    let tracker = ListeningStatsTracker::load_or_create("cli", Some(&storage_json));

    let today_secs = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_secs())
        .unwrap_or(0);
    let today_days = i64::try_from(today_secs / 86_400).unwrap_or(0);
    let start = start_date_for_range(range, today_days);
    let report = tracker.query_summary(start.as_deref(), None);

    Ok(format_stats_report(range, &report))
}

#[cfg(test)]
#[allow(clippy::unwrap_used, clippy::expect_used, clippy::panic)]
mod tests {
    use super::*;
    use jericho_core::codec::AncMode;
    use jericho_core::learner::TrackMetadata;

    #[test]
    fn sync_init_pair_push_pull_merges_two_devices_and_rejects_tamper() {
        let root = std::env::temp_dir().join(format!(
            "jericho_cli_sync_test_{}",
            std::process::id()
        ));
        let _ = fs::remove_dir_all(&root);
        let dev_a = root.join("dev_a");
        let dev_b = root.join("dev_b");
        let sync_folder = root.join("shared");

        // 1. Device A initializes a fresh E2EE sync vault.
        let init_out = run_sync_command(SyncCommand::Init {
            data_dir: Some(dev_a.clone()),
        })
        .expect("init succeeds");
        assert!(init_out.contains("Vault ID"));

        let key_hex = fs::read_to_string(key_path(&dev_a))
            .expect("key saved")
            .trim()
            .to_owned();
        assert_eq!(key_hex.len(), 64);

        // 2. Device B pairs using Device A's Sync Key.
        let pair_out = run_sync_command(SyncCommand::Pair {
            key: key_hex.clone(),
            data_dir: Some(dev_b.clone()),
        })
        .expect("pair succeeds");
        assert!(pair_out.contains("Paired device"));

        // 3. Record listening stats on Device A and push encrypted vault.
        let mut tracker_a = ListeningStatsTracker::load_or_create("device-a", None);
        tracker_a.record_listening_tick(
            "2026-12-12",
            1800,
            "space_travel_2",
            AncMode::AncOn,
            Some("harman"),
            Some(&TrackMetadata {
                title: "Neon".to_owned(),
                artist: "Daft Punk".to_owned(),
                genre: Some("Electronic".to_owned()),
            }),
        );
        let snap_a = SyncVaultSnapshot {
            listening_stats: tracker_a.store().clone(),
            ..SyncVaultSnapshot::default()
        };
        save_local_snapshot(&dev_a, &snap_a).expect("save snap A");

        let push_out = run_sync_command(SyncCommand::Push {
            folder: sync_folder.clone(),
            data_dir: Some(dev_a.clone()),
        })
        .expect("push succeeds");
        assert!(push_out.contains("Pushed encrypted vault"));

        // 4. Device B has its own local listening stats, then pulls and CRDT-merges.
        let mut tracker_b = ListeningStatsTracker::load_or_create("device-b", None);
        tracker_b.record_listening_tick(
            "2026-12-12",
            900,
            "space_travel_2",
            AncMode::Transparency,
            None,
            None,
        );
        let snap_b = SyncVaultSnapshot {
            listening_stats: tracker_b.store().clone(),
            ..SyncVaultSnapshot::default()
        };
        save_local_snapshot(&dev_b, &snap_b).expect("save snap B");

        let pull_out = run_sync_command(SyncCommand::Pull {
            folder: sync_folder.clone(),
            data_dir: Some(dev_b.clone()),
        })
        .expect("pull succeeds");
        assert!(pull_out.contains("Stats buckets  : 2"));

        // 5. Query stats on Device B -> sees combined 2700s (45m 0s) without double counting.
        let stats_out = run_stats_command(StatsRangeArg::All, Some(dev_b.clone()))
            .expect("stats succeeds");
        assert!(stats_out.contains("45m 0s"), "unexpected stats output: {stats_out}");
        assert!(stats_out.contains("Daft Punk"));

        // 6. Tampering with the encrypted blob causes pull to fail closed.
        let key_bytes = parse_hex_bytes(&key_hex).expect("hex");
        let creds = derive_relay_credentials(&key_bytes).expect("creds");
        let blob_path = sync_folder.join(format!("{}.jfvault", creds.vault_id));
        let mut tampered = fs::read(&blob_path).expect("read blob");
        if let Some(last) = tampered.last_mut() {
            *last ^= 0xFF;
        }
        fs::write(&blob_path, tampered).expect("write tampered");
        let err = run_sync_command(SyncCommand::Pull {
            folder: sync_folder,
            data_dir: Some(dev_b),
        })
        .expect_err("tampered blob must be rejected");
        assert!(err.contains("decryption/authentication failed"));

        let _ = fs::remove_dir_all(&root);
    }

    #[test]
    fn unix_days_to_iso_date_matches_known_dates() {
        assert_eq!(unix_days_to_iso_date(0), "1970-01-01");
        assert_eq!(unix_days_to_iso_date(20_454), "2026-01-01");
    }
}
