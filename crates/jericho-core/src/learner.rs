//! 3-Tier Hierarchical Track-Aware PEQ Preference Learner (`SPEC.md` §4, §5.2).
//!
//! Resolves EQ preset recommendations in strict specificity order:
//! `Track` -> `Artist` -> `Genre`, falling back only when a more specific tier
//! has insufficient positive weight. Pure, synchronous, and serializable to
//! JSON for offline local storage and E2EE vault sync.

use std::collections::BTreeMap;

use serde::{Deserialize, Serialize};

/// Minimum score required before recommending an automatic preset switch.
pub const AUTO_SWITCH_THRESHOLD: f32 = 1.5;

/// Score penalty applied when the user rejects or overrides an auto-switch.
pub const AUTO_SWITCH_PENALTY: f32 = 2.0;

/// Metadata supplied by the platform media observer (`MediaSessionManager`,
/// `MPRIS2`, or WinRT SMTC).
#[derive(Debug, Clone, PartialEq, Eq, Hash, Serialize, Deserialize)]
pub struct TrackMetadata {
    /// Track title.
    pub title: String,
    /// Primary artist name.
    pub artist: String,
    /// Optional genre tag.
    pub genre: Option<String>,
}

impl TrackMetadata {
    fn track_key(&self) -> Option<String> {
        let t = self.title.trim().to_ascii_lowercase();
        let a = self.artist.trim().to_ascii_lowercase();
        if t.is_empty() || a.is_empty() {
            None
        } else {
            Some(format!("{a}::{t}"))
        }
    }

    fn artist_key(&self) -> Option<String> {
        let a = self.artist.trim().to_ascii_lowercase();
        if a.is_empty() { None } else { Some(a) }
    }

    fn genre_key(&self) -> Option<String> {
        self.genre
            .as_deref()
            .map(|g| g.trim().to_ascii_lowercase())
            .filter(|g| !g.is_empty())
    }
}

/// Which hierarchy tier produced an [`AutoSwitchRecommendation`].
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
pub enum PreferenceTier {
    Track,
    Artist,
    Genre,
}

/// Recommended EQ preset switch for a newly playing track.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct AutoSwitchRecommendation {
    /// Winning preset identifier.
    pub profile_id: String,
    /// Tier that matched (`Track` > `Artist` > `Genre`).
    pub tier: PreferenceTier,
    /// Learned confidence weight.
    pub confidence: f32,
}

/// Serializable preference table (`tier_key -> (profile_id -> weight)`).
#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
pub struct PreferenceStore {
    pub tracks: BTreeMap<String, BTreeMap<String, f32>>,
    pub artists: BTreeMap<String, BTreeMap<String, f32>>,
    pub genres: BTreeMap<String, BTreeMap<String, f32>>,
}

/// Pure in-memory 3-tier track preference learner.
#[derive(Debug, Clone, Default, PartialEq)]
pub struct TrackPreferenceLearner {
    store: PreferenceStore,
}

impl TrackPreferenceLearner {
    /// Load from serialized JSON, or create an empty learner on `None` / invalid JSON.
    #[must_use]
    pub fn load_or_create(storage_json: Option<&str>) -> Self {
        let store = storage_json
            .and_then(|json| serde_json::from_str::<PreferenceStore>(json).ok())
            .unwrap_or_default();
        Self { store }
    }

    /// Export the preference store as compact JSON.
    #[must_use]
    pub fn export_storage_json(&self) -> String {
        serde_json::to_string(&self.store).unwrap_or_else(|_| "{}".to_owned())
    }

    /// Query the highest-priority tier (`Track` -> `Artist` -> `Genre`) for a
    /// preset recommendation above [`AUTO_SWITCH_THRESHOLD`].
    #[must_use]
    pub fn on_track_changed(&self, track: &TrackMetadata) -> Option<AutoSwitchRecommendation> {
        if let Some(key) = track.track_key() {
            if let Some(rec) = best_for_key(&self.store.tracks, &key, PreferenceTier::Track) {
                return Some(rec);
            }
        }
        if let Some(key) = track.artist_key() {
            if let Some(rec) = best_for_key(&self.store.artists, &key, PreferenceTier::Artist) {
                return Some(rec);
            }
        }
        if let Some(key) = track.genre_key() {
            if let Some(rec) = best_for_key(&self.store.genres, &key, PreferenceTier::Genre) {
                return Some(rec);
            }
        }
        None
    }

    /// Reinforce `profile_id` for `track` across all populated tiers with a
    /// positive finite `weight`.
    pub fn record_profile_reinforced(
        &mut self,
        track: &TrackMetadata,
        profile_id: &str,
        weight: f32,
    ) {
        if !weight.is_finite() || weight <= 0.0 || profile_id.trim().is_empty() {
            return;
        }
        let clamped = weight.min(10.0);
        if let Some(key) = track.track_key() {
            add_weight(&mut self.store.tracks, key, profile_id, clamped);
        }
        if let Some(key) = track.artist_key() {
            add_weight(&mut self.store.artists, key, profile_id, clamped * 0.6);
        }
        if let Some(key) = track.genre_key() {
            add_weight(&mut self.store.genres, key, profile_id, clamped * 0.3);
        }
    }

    /// Penalize `profile_id` when the user manually overrides an auto-switch.
    pub fn penalize_auto_switch(&mut self, track: &TrackMetadata, profile_id: &str) {
        if let Some(key) = track.track_key() {
            add_weight(&mut self.store.tracks, key, profile_id, -AUTO_SWITCH_PENALTY);
        }
        if let Some(key) = track.artist_key() {
            add_weight(
                &mut self.store.artists,
                key,
                profile_id,
                -(AUTO_SWITCH_PENALTY * 0.5),
            );
        }
    }
}

fn add_weight(
    table: &mut BTreeMap<String, BTreeMap<String, f32>>,
    key: String,
    profile_id: &str,
    delta: f32,
) {
    let entry = table
        .entry(key)
        .or_default()
        .entry(profile_id.to_owned())
        .or_insert(0.0);
    *entry = (*entry + delta).clamp(-10.0, 100.0);
}

fn best_for_key(
    table: &BTreeMap<String, BTreeMap<String, f32>>,
    key: &str,
    tier: PreferenceTier,
) -> Option<AutoSwitchRecommendation> {
    let candidates = table.get(key)?;
    let mut best: Option<(&String, f32)> = None;
    for (profile_id, &score) in candidates {
        if score.is_finite() && score >= AUTO_SWITCH_THRESHOLD {
            let replace = match best {
                None => true,
                Some((_, best_score)) => score > best_score,
            };
            if replace {
                best = Some((profile_id, score));
            }
        }
    }
    best.map(|(profile_id, confidence)| AutoSwitchRecommendation {
        profile_id: profile_id.clone(),
        tier,
        confidence,
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn hierarchy_prefers_track_over_artist_over_genre_and_respects_penalties() {
        let mut learner = TrackPreferenceLearner::load_or_create(None);
        let track_a = TrackMetadata {
            title: "Song A".to_owned(),
            artist: "Artist X".to_owned(),
            genre: Some("Electronic".to_owned()),
        };
        let track_b = TrackMetadata {
            title: "Song B".to_owned(),
            artist: "Artist X".to_owned(),
            genre: Some("Electronic".to_owned()),
        };

        // Reinforce Artist X with "bass" via Song A multiple times.
        learner.record_profile_reinforced(&track_a, "bass", 3.0);
        let rec_a = learner.on_track_changed(&track_a).expect("track match");
        assert_eq!(rec_a.tier, PreferenceTier::Track);
        assert_eq!(rec_a.profile_id, "bass");

        // Song B inherits Artist X ("bass").
        let rec_b = learner.on_track_changed(&track_b).expect("artist fallback");
        assert_eq!(rec_b.tier, PreferenceTier::Artist);
        assert_eq!(rec_b.profile_id, "bass");

        // Penalizing Song A suppresses the unwanted auto-switch.
        learner.penalize_auto_switch(&track_a, "bass");
        learner.penalize_auto_switch(&track_a, "bass");
        assert_eq!(learner.on_track_changed(&track_a), None);

        // JSON persistence round-trips cleanly.
        let json = learner.export_storage_json();
        let reloaded = TrackPreferenceLearner::load_or_create(Some(&json));
        assert_eq!(reloaded, learner);
    }
}
