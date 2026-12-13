//! Encrypted Personal Listening Time & Gear Analytics (`SPEC.md` §5.6.3).
//!
//! Stores per-day, per-device monotonic G-Counter buckets keyed by
//! `(date_yyyy_mm_dd, device_uuid)` so multi-device sync merges by exact set
//! union + elementwise `max` without ever double-counting.

use std::collections::BTreeMap;

use serde::{Deserialize, Serialize};

use crate::codec::AncMode;
use crate::learner::TrackMetadata;

/// Per-day, per-device monotonic G-Counter bucket (`SPEC.md` §5.6.3).
#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct DailyDeviceBucket {
    /// Total listening seconds recorded on this device for this date.
    pub total_secs: u64,
    /// Listening seconds broken down by earbud model id.
    pub secs_by_model: BTreeMap<String, u64>,
    /// Listening seconds broken down by ANC mode label.
    pub secs_by_anc: BTreeMap<String, u64>,
    /// Listening seconds broken down by active PEQ profile id.
    pub secs_by_profile: BTreeMap<String, u64>,
    /// Listening seconds broken down by artist name (encrypted inside vault).
    pub secs_by_artist: BTreeMap<String, u64>,
}

/// Runtime twin of `E2eeCrdtSpec::merge_gcounter` in `verus/e2ee_crdt/spec.rs`.
#[must_use]
pub const fn merge_gcounter(a: u64, b: u64) -> u64 {
    if b > a { b } else { a }
}

fn merge_counter_map(
    a: &BTreeMap<String, u64>,
    b: &BTreeMap<String, u64>,
) -> BTreeMap<String, u64> {
    let mut out = a.clone();
    for (key, &val_b) in b {
        let entry = out.entry(key.clone()).or_insert(0);
        *entry = merge_gcounter(*entry, val_b);
    }
    out
}

impl DailyDeviceBucket {
    /// Commutative, associative, idempotent G-Counter merge.
    #[must_use]
    pub fn merge(&self, other: &Self) -> Self {
        Self {
            total_secs: merge_gcounter(self.total_secs, other.total_secs),
            secs_by_model: merge_counter_map(&self.secs_by_model, &other.secs_by_model),
            secs_by_anc: merge_counter_map(&self.secs_by_anc, &other.secs_by_anc),
            secs_by_profile: merge_counter_map(&self.secs_by_profile, &other.secs_by_profile),
            secs_by_artist: merge_counter_map(&self.secs_by_artist, &other.secs_by_artist),
        }
    }
}

/// Serializable store of all `(date_yyyy_mm_dd, device_uuid)` buckets.
#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct StatsStore {
    /// Keyed by `"{date_yyyy_mm_dd}::{device_uuid}"`.
    pub buckets: BTreeMap<String, DailyDeviceBucket>,
}

impl StatsStore {
    /// Merge two multi-device stats stores via set union + per-key G-Counter `max`.
    #[must_use]
    pub fn merge(&self, other: &Self) -> Self {
        let mut out = self.buckets.clone();
        for (key, bucket) in &other.buckets {
            out.entry(key.clone())
                .and_modify(|existing| *existing = existing.merge(bucket))
                .or_insert_with(|| bucket.clone());
        }
        Self { buckets: out }
    }
}

/// Aggregated listening insights report.
#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct ListeningSummaryReport {
    /// Total listening seconds across all matched buckets.
    pub total_secs: u64,
    /// Seconds per earbud model id.
    pub secs_by_model: BTreeMap<String, u64>,
    /// Seconds per ANC mode.
    pub secs_by_anc: BTreeMap<String, u64>,
    /// Seconds per PEQ profile id.
    pub secs_by_profile: BTreeMap<String, u64>,
    /// Seconds per artist.
    pub secs_by_artist: BTreeMap<String, u64>,
}

/// Local-first listening stats tracker (`SPEC.md` §4, §5.6.3).
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ListeningStatsTracker {
    device_uuid: String,
    store: StatsStore,
}

impl ListeningStatsTracker {
    /// Load from serialized JSON or start fresh for `device_uuid`.
    #[must_use]
    pub fn load_or_create(device_uuid: impl Into<String>, storage_json: Option<&str>) -> Self {
        let store = storage_json
            .and_then(|json| serde_json::from_str::<StatsStore>(json).ok())
            .unwrap_or_default();
        Self {
            device_uuid: device_uuid.into(),
            store,
        }
    }

    /// Borrow the underlying CRDT [`StatsStore`].
    #[must_use]
    pub const fn store(&self) -> &StatsStore {
        &self.store
    }

    /// Record one listening tick for `date_yyyy_mm_dd` (passed explicitly to
    /// keep `jericho-core` pure and sans-I/O).
    pub fn record_listening_tick(
        &mut self,
        date_yyyy_mm_dd: &str,
        elapsed_secs: u32,
        model_id: &str,
        anc_mode: AncMode,
        profile_id: Option<&str>,
        track: Option<&TrackMetadata>,
    ) {
        if elapsed_secs == 0 || date_yyyy_mm_dd.trim().is_empty() {
            return;
        }
        let secs = u64::from(elapsed_secs);
        let key = format!("{date_yyyy_mm_dd}::{}", self.device_uuid);
        let bucket = self.store.buckets.entry(key).or_default();
        bucket.total_secs = bucket.total_secs.saturating_add(secs);

        if !model_id.trim().is_empty() {
            let entry = bucket.secs_by_model.entry(model_id.to_owned()).or_insert(0);
            *entry = entry.saturating_add(secs);
        }
        let anc_label = match anc_mode {
            AncMode::Off => "off",
            AncMode::AncOn => "anc_on",
            AncMode::WindReduction => "wind_reduction",
            AncMode::Transparency => "transparency",
        };
        let anc_entry = bucket.secs_by_anc.entry(anc_label.to_owned()).or_insert(0);
        *anc_entry = anc_entry.saturating_add(secs);

        if let Some(pid) = profile_id.filter(|s| !s.trim().is_empty()) {
            let entry = bucket.secs_by_profile.entry(pid.to_owned()).or_insert(0);
            *entry = entry.saturating_add(secs);
        }
        if let Some(artist) = track
            .map(|t| t.artist.trim())
            .filter(|a| !a.is_empty())
        {
            let entry = bucket.secs_by_artist.entry(artist.to_owned()).or_insert(0);
            *entry = entry.saturating_add(secs);
        }
    }

    /// Sum all buckets whose date prefix is within `[start_date, end_date]`
    /// (inclusive, lexicographical `YYYY-MM-DD`; pass `None` for unbounded).
    #[must_use]
    pub fn query_summary(
        &self,
        start_date: Option<&str>,
        end_date: Option<&str>,
    ) -> ListeningSummaryReport {
        let mut report = ListeningSummaryReport::default();
        for (key, bucket) in &self.store.buckets {
            let date = key.split("::").next().unwrap_or("");
            if let Some(start) = start_date {
                if date < start {
                    continue;
                }
            }
            if let Some(end) = end_date {
                if date > end {
                    continue;
                }
            }
            report.total_secs = report.total_secs.saturating_add(bucket.total_secs);
            add_map(&mut report.secs_by_model, &bucket.secs_by_model);
            add_map(&mut report.secs_by_anc, &bucket.secs_by_anc);
            add_map(&mut report.secs_by_profile, &bucket.secs_by_profile);
            add_map(&mut report.secs_by_artist, &bucket.secs_by_artist);
        }
        report
    }

    /// Serialize store as compact JSON.
    #[must_use]
    pub fn export_storage_json(&self) -> String {
        serde_json::to_string(&self.store).unwrap_or_else(|_| "{}".to_owned())
    }
}

fn add_map(target: &mut BTreeMap<String, u64>, src: &BTreeMap<String, u64>) {
    for (k, &v) in src {
        let entry = target.entry(k.clone()).or_insert(0);
        *entry = entry.saturating_add(v);
    }
}
