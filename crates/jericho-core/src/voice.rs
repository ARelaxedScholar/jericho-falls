//! Event Voice Engine, `.jfvoice` pack manifest validation, and Multi-Agent
//! Voice Bridge intent router (`SPEC.md` §5.4, §5.5).
//!
//! Pure, synchronous, and deterministic: never accesses audio hardware or
//! network sockets. Platform shells feed transcripts and manifest JSON in and
//! execute the returned [`VoiceIntentDecision`] / audio cue plans.

use std::collections::BTreeMap;

use serde::{Deserialize, Serialize};
use thiserror::Error;

use crate::codec::AncMode;

/// Event triggers emitted to the Event Voice Engine (`SPEC.md` §5.4).
#[derive(Debug, Clone, PartialEq, Eq, Hash, Serialize, Deserialize)]
pub enum VoiceEvent {
    OnConnect,
    OnDisconnect,
    OnAncOn,
    OnTransparency,
    OnAncOff,
    OnWindMode,
    OnGameModeOn,
    OnGameModeOff,
    OnPeqSwitch { preset_name: String },
    OnBatteryReport {
        left_pct: Option<u8>,
        right_pct: Option<u8>,
        case_pct: Option<u8>,
    },
    OnBatteryLow {
        left_pct: Option<u8>,
        right_pct: Option<u8>,
    },
    OnWakeAck,
    OnAgentCallStarted { agent_name: String },
    OnAgentMessageSent { agent_name: String },
    OnCommandError { reason: String },
}

/// Validated `.jfvoice` audio pack `manifest.json` (`SPEC.md` §5.4).
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct VoicePackManifest {
    /// Stable pack identifier (e.g. `"minimalist_chimes"`).
    pub pack_id: String,
    /// Human-readable pack title.
    pub display_name: String,
    /// Pack schema version (must be `1`).
    pub schema_version: u32,
    /// Map of event trigger key (e.g. `"on_anc_on"`) to relative `.opus`/`.wav` path.
    pub clips: BTreeMap<String, String>,
}

/// Errors returned by [`parse_jfvoice_manifest`].
#[derive(Debug, Clone, PartialEq, Eq, Error)]
pub enum VoicePackError {
    /// JSON syntax or schema error.
    #[error("invalid .jfvoice manifest JSON: {0}")]
    InvalidJson(String),
    /// Unsupported manifest schema version.
    #[error("unsupported .jfvoice schema version {0} (expected 1)")]
    UnsupportedSchemaVersion(u32),
    /// Empty required metadata field.
    #[error("empty .jfvoice field `{0}`")]
    EmptyField(&'static str),
    /// Unsafe clip path (absolute path, `..` traversal, or unsupported extension).
    #[error("unsafe or unsupported clip path `{0}`")]
    UnsafeClipPath(String),
}

/// Parse and validate a `.jfvoice` `manifest.json` string.
///
/// Rejects path traversal (`..`, leading `/` or `\`, drive prefixes) and only
/// permits `.opus` or `.wav` audio files.
///
/// # Errors
///
/// Returns [`VoicePackError`] if JSON is invalid, schema != 1, metadata is
/// empty, or any clip path fails safety validation.
pub fn parse_jfvoice_manifest(raw_json: &str) -> Result<VoicePackManifest, VoicePackError> {
    let manifest: VoicePackManifest =
        serde_json::from_str(raw_json).map_err(|e| VoicePackError::InvalidJson(e.to_string()))?;
    if manifest.schema_version != 1 {
        return Err(VoicePackError::UnsupportedSchemaVersion(
            manifest.schema_version,
        ));
    }
    if manifest.pack_id.trim().is_empty() {
        return Err(VoicePackError::EmptyField("pack_id"));
    }
    if manifest.display_name.trim().is_empty() {
        return Err(VoicePackError::EmptyField("display_name"));
    }
    for path in manifest.clips.values() {
        if !is_safe_audio_clip_path(path) {
            return Err(VoicePackError::UnsafeClipPath(path.clone()));
        }
    }
    Ok(manifest)
}

fn is_safe_audio_clip_path(path: &str) -> bool {
    if path.is_empty()
        || path.starts_with('/')
        || path.starts_with('\\')
        || path.contains("..")
        || path.contains('\\')
        || path.contains(':')
    {
        return false;
    }
    let lower = path.to_ascii_lowercase();
    lower.ends_with(".opus") || lower.ends_with(".wav")
}

/// Registered Multi-Agent Voice Bridge endpoint (`SPEC.md` §5.5).
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct AgentEndpointConfig {
    /// Stable agent identifier.
    pub agent_id: String,
    /// Primary spoken name (e.g. `"Hermes"`, `"Codex"`).
    pub display_name: String,
    /// Phonetic / alternate spoken aliases.
    pub aliases: Vec<String>,
    /// Optional Call Mode endpoint URL or deep link.
    pub call_endpoint: Option<String>,
    /// Optional Message Mode HTTP/HTTPS POST webhook URL.
    pub message_endpoint: Option<String>,
    /// Whether Call Mode applies `Transparency + Game Mode` before dialing.
    pub call_earbud_pre_action: bool,
}

/// Deterministic decision returned by [`route_voice_utterance`].
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub enum VoiceIntentDecision {
    /// Switch ANC mode.
    SetAnc(AncMode),
    /// Toggle Game Mode.
    SetGameMode(bool),
    /// Speak current battery status.
    ReportBattery,
    /// Activate a named EQ preset.
    SwitchPreset { preset_name: String },
    /// Activate a named Layer 0 listener calibration profile.
    SwitchListener { listener_name: String },
    /// Turn Layer 0 listener calibration off.
    CalibrationOff,
    /// Undo one Layer 1 EQ step.
    UndoEq,
    /// Save the current EQ curve under `preset_name`.
    SavePresetAs { preset_name: String },
    /// Multi-Agent Call Mode (`"Call {agent}"` / `"Ring {agent}"`).
    CallAgent {
        agent_id: String,
        display_name: String,
        apply_pre_action: bool,
    },
    /// Multi-Agent Message Mode (`"Tell/Message/Ask {agent} {message}"`).
    MessageAgent {
        agent_id: String,
        display_name: String,
        message: String,
    },
    /// Utterance did not match a known command or registered agent.
    Unrecognized { transcript: String },
}

/// Parse a spoken utterance into a hardware command or Multi-Agent Bridge
/// dispatch (`SPEC.md` §5.5).
#[must_use]
pub fn route_voice_utterance(
    transcript: &str,
    agents: &[AgentEndpointConfig],
    preset_names: &[String],
) -> VoiceIntentDecision {
    let trimmed = transcript.trim();
    let lower = normalize_utterance(trimmed);
    if lower.is_empty() {
        return VoiceIntentDecision::Unrecognized {
            transcript: trimmed.to_owned(),
        };
    }

    // 1. Built-in hardware voice commands.
    match lower.as_str() {
        "anc on" | "noise canceling" | "noise cancelling" | "enable anc" => {
            return VoiceIntentDecision::SetAnc(AncMode::AncOn);
        }
        "transparency" | "ambient" | "ambient mode" | "transparency mode" => {
            return VoiceIntentDecision::SetAnc(AncMode::Transparency);
        }
        "anc off" | "normal" | "normal mode" | "disable anc" => {
            return VoiceIntentDecision::SetAnc(AncMode::Off);
        }
        "wind mode" | "wind reduction" => {
            return VoiceIntentDecision::SetAnc(AncMode::WindReduction);
        }
        "game mode on" | "enable game mode" | "game mode" => {
            return VoiceIntentDecision::SetGameMode(true);
        }
        "game mode off" | "disable game mode" => {
            return VoiceIntentDecision::SetGameMode(false);
        }
        "battery" | "battery status" | "battery level" => {
            return VoiceIntentDecision::ReportBattery;
        }
        "calibration off" | "disable calibration" | "clear calibration" => {
            return VoiceIntentDecision::CalibrationOff;
        }
        "undo eq" | "undo" => {
            return VoiceIntentDecision::UndoEq;
        }
        _ => {}
    }

    if let Some(rest) = lower.strip_prefix("save preset as ") {
        let name = rest.trim();
        if !name.is_empty() {
            return VoiceIntentDecision::SavePresetAs {
                preset_name: name.to_owned(),
            };
        }
    }

    if let Some(rest) = lower.strip_prefix("preset ") {
        let query = rest.trim();
        if !query.is_empty() {
            let matched = preset_names
                .iter()
                .find(|p| p.trim().eq_ignore_ascii_case(query))
                .cloned()
                .unwrap_or_else(|| query.to_owned());
            return VoiceIntentDecision::SwitchPreset {
                preset_name: matched,
            };
        }
    }

    if let Some(rest) = lower.strip_prefix("listener ") {
        let name = rest.trim();
        if !name.is_empty() {
            return VoiceIntentDecision::SwitchListener {
                listener_name: name.to_owned(),
            };
        }
    }

    // 2. Multi-Agent Call Mode: "call {agent}" / "ring {agent}".
    for prefix in ["call ", "ring "] {
        if let Some(rest) = lower.strip_prefix(prefix) {
            if let Some(agent) = find_agent_exact(rest.trim(), agents) {
                return VoiceIntentDecision::CallAgent {
                    agent_id: agent.agent_id.clone(),
                    display_name: agent.display_name.clone(),
                    apply_pre_action: agent.call_earbud_pre_action,
                };
            }
        }
    }

    // 3. Multi-Agent Message Mode: "tell {agent} {msg}" / "message {agent} {msg}" / "ask {agent} {msg}".
    for prefix in ["tell ", "message ", "ask "] {
        if let Some(rest) = lower.strip_prefix(prefix) {
            if let Some((agent, message)) = split_agent_and_message(rest.trim(), agents) {
                return VoiceIntentDecision::MessageAgent {
                    agent_id: agent.agent_id.clone(),
                    display_name: agent.display_name.clone(),
                    message,
                };
            }
        }
    }

    VoiceIntentDecision::Unrecognized {
        transcript: trimmed.to_owned(),
    }
}

fn normalize_utterance(input: &str) -> String {
    let mut out = String::with_capacity(input.len());
    let mut prev_space = false;
    for ch in input.chars() {
        if ch.is_alphanumeric() || ch == '\'' || ch == '-' {
            for lc in ch.to_lowercase() {
                out.push(lc);
            }
            prev_space = false;
        } else if !prev_space && !out.is_empty() {
            out.push(' ');
            prev_space = true;
        }
    }
    out.trim().to_owned()
}

fn agent_names(agent: &AgentEndpointConfig) -> Vec<String> {
    let mut names = Vec::with_capacity(1 + agent.aliases.len());
    names.push(normalize_utterance(&agent.display_name));
    for alias in &agent.aliases {
        names.push(normalize_utterance(alias));
    }
    names
}

fn find_agent_exact<'a>(
    spoken_name: &str,
    agents: &'a [AgentEndpointConfig],
) -> Option<&'a AgentEndpointConfig> {
    agents
        .iter()
        .find(|agent| agent_names(agent).iter().any(|n| !n.is_empty() && n == spoken_name))
}

fn split_agent_and_message<'a>(
    rest: &str,
    agents: &'a [AgentEndpointConfig],
) -> Option<(&'a AgentEndpointConfig, String)> {
    for agent in agents {
        for name in agent_names(agent) {
            if name.is_empty() {
                continue;
            }
            if let Some(after) = rest.strip_prefix(&name) {
                if after.starts_with(' ') {
                    let msg = after.trim();
                    if !msg.is_empty() {
                        return Some((agent, msg.to_owned()));
                    }
                }
            }
        }
    }
    None
}

#[cfg(test)]
mod tests {
    use super::*;

    fn sample_agents() -> Vec<AgentEndpointConfig> {
        vec![AgentEndpointConfig {
            agent_id: "hermes-1".to_owned(),
            display_name: "Hermes".to_owned(),
            aliases: vec!["hermez".to_owned(), "home bot".to_owned()],
            call_endpoint: Some("https://lan.local/call".to_owned()),
            message_endpoint: Some("https://lan.local/msg".to_owned()),
            call_earbud_pre_action: true,
        }]
    }

    #[test]
    fn routes_builtin_hardware_commands() {
        let agents = sample_agents();
        let presets = vec!["Harman Target".to_owned()];

        assert_eq!(
            route_voice_utterance("ANC on!", &agents, &presets),
            VoiceIntentDecision::SetAnc(AncMode::AncOn)
        );
        assert_eq!(
            route_voice_utterance("Transparency", &agents, &presets),
            VoiceIntentDecision::SetAnc(AncMode::Transparency)
        );
        assert_eq!(
            route_voice_utterance("game mode off", &agents, &presets),
            VoiceIntentDecision::SetGameMode(false)
        );
        assert_eq!(
            route_voice_utterance("preset harman target", &agents, &presets),
            VoiceIntentDecision::SwitchPreset {
                preset_name: "Harman Target".to_owned()
            }
        );
        assert_eq!(
            route_voice_utterance("undo eq", &agents, &presets),
            VoiceIntentDecision::UndoEq
        );
    }

    #[test]
    fn routes_multi_agent_call_and_message_modes() {
        let agents = sample_agents();
        assert_eq!(
            route_voice_utterance("Call Hermes", &agents, &[]),
            VoiceIntentDecision::CallAgent {
                agent_id: "hermes-1".to_owned(),
                display_name: "Hermes".to_owned(),
                apply_pre_action: true,
            }
        );
        assert_eq!(
            route_voice_utterance("Tell home bot turn off the lights", &agents, &[]),
            VoiceIntentDecision::MessageAgent {
                agent_id: "hermes-1".to_owned(),
                display_name: "Hermes".to_owned(),
                message: "turn off the lights".to_owned(),
            }
        );
    }

    #[test]
    fn validates_jfvoice_manifest_and_blocks_path_traversal() {
        let good = r#"{"pack_id":"chimes","display_name":"Minimalist Chimes","schema_version":1,"clips":{"on_anc_on":"clips/anc_on.opus"}}"#;
        let parsed = parse_jfvoice_manifest(good).expect("valid manifest");
        assert_eq!(parsed.pack_id, "chimes");

        let traversal = r#"{"pack_id":"bad","display_name":"Bad","schema_version":1,"clips":{"on_anc_on":"../evil.opus"}}"#;
        assert!(matches!(
            parse_jfvoice_manifest(traversal),
            Err(VoicePackError::UnsafeClipPath(_))
        ));

        let bad_ext = r#"{"pack_id":"bad","display_name":"Bad","schema_version":1,"clips":{"on_anc_on":"clips/run.so"}}"#;
        assert!(matches!(
            parse_jfvoice_manifest(bad_ext),
            Err(VoicePackError::UnsafeClipPath(_))
        ));
    }
}
