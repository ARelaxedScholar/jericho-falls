//! Linux `MPRIS2` media metadata observer for Track-Aware EQ (`SPEC.md` §5.5,
//! Milestone 5).
//!
//! Queries the active desktop media player via `playerctl` (zero extra Rust
//! crates) and normalizes metadata into `jericho_core::TrackMetadata` for
//! `TrackPreferenceLearner`.

use std::process::Command;

use jericho_core::TrackMetadata;

/// Parse a tab-separated `title\tartist\talbum\tgenre` line into [`TrackMetadata`].
#[must_use]
pub fn parse_mpris_tsv(line: &str) -> Option<TrackMetadata> {
    let trimmed = line.trim();
    if trimmed.is_empty() {
        return None;
    }
    let mut parts = trimmed.split('\t');
    let title = parts.next().unwrap_or("").trim().to_owned();
    let artist = parts.next().unwrap_or("").trim().to_owned();
    let _album = parts.next();
    let genre_raw = parts.next().unwrap_or("").trim();
    let genre = if genre_raw.is_empty() {
        None
    } else {
        Some(genre_raw.to_owned())
    };
    if title.is_empty() && artist.is_empty() {
        return None;
    }
    Some(TrackMetadata {
        title,
        artist,
        genre,
    })
}

/// Query the currently active Linux MPRIS2 player (`playerctl metadata`).
///
/// Returns `Ok(None)` when no media player is active or `playerctl` is not
/// installed on the host.
pub fn query_mpris_now_playing() -> Result<Option<TrackMetadata>, String> {
    let output = match Command::new("playerctl")
        .args([
            "metadata",
            "--format",
            "{{title}}\t{{artist}}\t{{album}}\t{{xesam:genre}}",
        ])
        .output()
    {
        Ok(out) => out,
        Err(err) if err.kind() == std::io::ErrorKind::NotFound => return Ok(None),
        Err(err) => return Err(format!("failed to invoke playerctl: {err}")),
    };

    if !output.status.success() {
        return Ok(None);
    }

    let text = String::from_utf8_lossy(&output.stdout);
    Ok(parse_mpris_tsv(&text))
}

#[cfg(test)]
#[allow(clippy::unwrap_used)]
mod tests {
    use super::*;

    #[test]
    fn parses_mpris_tsv_metadata_cleanly() {
        let meta = parse_mpris_tsv("Numb\tLinkin Park\tMeteora\tNu Metal\n").unwrap();
        assert_eq!(meta.title, "Numb");
        assert_eq!(meta.artist, "Linkin Park");
        assert_eq!(meta.genre.as_deref(), Some("Nu Metal"));
        assert!(parse_mpris_tsv("   \n").is_none());
    }
}
