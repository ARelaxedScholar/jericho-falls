//! Cross-platform desktop CLI and Protocol Lab sniffer for Jericho Falls
//! (Milestone 2).
//!
//! Uses `jericho-core` as its pure sans-I/O engine and speaks Classic Bluetooth
//! RFCOMM directly on Linux (`AF_BLUETOOTH` / `BTPROTO_RFCOMM`), with offline
//! `--replay` and `--dry-run` support for hardware-free testing and trace capture.

mod media;
mod sync_stats;
mod transport;
mod tui;

use std::fs;
use std::io::{self, Write};
use std::path::PathBuf;
use std::time::Duration;

use clap::{Parser, Subcommand, ValueEnum};
use jericho_core::codec::{
    AncMode, BudBattery, GaiaV3BleCodec, GaiaV4RfcommCodec, GainLevel, Moondrop9EcaCodec,
    ProtocolCodec, ProtocolEvent, SpaceTravel2RfcommCodec,
};
use jericho_core::constants;
use jericho_core::fit::fit_composite_to_hardware_bands;
use jericho_core::profiles::DeviceProfile;
use jericho_core::session::{DeviceSession, SessionInput};
use jericho_core::{parse_autoeq_txt, serialize_autoeq_txt};

use crate::sync_stats::{StatsRangeArg, SyncCommand, run_stats_command, run_sync_command};
use crate::transport::{BluetoothAddr, RfcommStream, format_hex_bytes, parse_hex_bytes};

#[derive(Debug, Parser)]
#[command(
    name = "jericho",
    version,
    about = "Jericho Falls — lightweight Moondrop companion CLI & Protocol Lab"
)]
struct Cli {
    #[command(subcommand)]
    command: Command,
}

#[derive(Debug, Clone, Copy, ValueEnum)]
enum ProfileArg {
    /// Space Travel (Gen 1) — Classic RFCOMM channel 16, GAIA V4.
    St1,
    /// Space Travel 2 — BLE GATT, Bluetrum 9ECA0000.
    St2,
    /// Space Travel 2 — Classic SPP/RFCOMM channel 1 (explicit selection).
    St2Rfcomm,
    /// Golden Ages 2 — BLE GATT, Bluetrum 9ECA0000.
    Ga2,
    /// Moondrop Pudding (MD-TWS-056, Classic SPP/RFCOMM GAIA V4 ANC V2).
    Pudding,
    /// Moondrop Edge (over-ear ANC headphones, fw 1.4.0, Classic SPP/RFCOMM).
    Edge,
    /// Moondrop EVO 2 (wireless IEM earhook adapter, fw 1.2.0, Classic SPP/RFCOMM, 10-band PEQ, no ANC).
    Evo2,
}

impl From<ProfileArg> for DeviceProfile {
    fn from(value: ProfileArg) -> Self {
        match value {
            ProfileArg::St1 => Self::SpaceTravel1,
            ProfileArg::St2 => Self::SpaceTravel2,
            ProfileArg::St2Rfcomm => Self::SpaceTravel2Rfcomm,
            ProfileArg::Ga2 => Self::GoldenAges2,
            ProfileArg::Pudding => Self::Pudding,
            ProfileArg::Edge => Self::Edge,
            ProfileArg::Evo2 => Self::Evo2,
        }
    }
}

impl ProfileArg {
    fn default_rfcomm_channel(self) -> u8 {
        match self {
            Self::St2Rfcomm | Self::Pudding | Self::Edge | Self::Evo2 => constants::ST2_RF_CHANNEL,
            Self::St1 | Self::St2 | Self::Ga2 => constants::RFCOMM_CHANNEL,
        }
    }
}

#[derive(Debug, Subcommand)]
enum Command {
    /// Print the verified device-profile matrix, or query live/replayed battery & firmware.
    Status {
        /// Target device profile (required with --mac or --replay).
        #[arg(long, value_enum, default_value_t = ProfileArg::St2Rfcomm)]
        profile: ProfileArg,
        /// Bluetooth MAC address (AA:BB:CC:DD:EE:FF) for live Classic RFCOMM query.
        #[arg(long)]
        mac: Option<BluetoothAddr>,
        /// Override RFCOMM channel (defaults to 1 for st2-rfcomm, 16 for st1).
        #[arg(long)]
        channel: Option<u8>,
        /// Offline hex reply frame(s) to decode instead of opening Bluetooth.
        #[arg(long)]
        replay: Vec<String>,
    },
    /// Print verified protocol fingerprints and the open [VERIFY] cells.
    Vectors,
    /// Request an ANC mode switch; unverified opcodes fail closed.
    Anc {
        /// Target ANC mode.
        #[arg(value_enum)]
        mode: AncModeArg,
        /// Target device profile.
        #[arg(long, value_enum, default_value_t = ProfileArg::St2Rfcomm)]
        profile: ProfileArg,
        /// Optional Bluetooth MAC address to transmit the encoded frame over RFCOMM.
        #[arg(long)]
        mac: Option<BluetoothAddr>,
        /// Override RFCOMM channel.
        #[arg(long)]
        channel: Option<u8>,
        /// Print the verified hex frame without transmitting.
        #[arg(long)]
        dry_run: bool,
    },
    /// Request a software gain level change; unverified opcodes fail closed.
    Gain {
        /// Target gain level.
        #[arg(value_enum)]
        level: GainLevelArg,
        /// Target device profile.
        #[arg(long, value_enum, default_value_t = ProfileArg::St2Rfcomm)]
        profile: ProfileArg,
        /// Optional Bluetooth MAC address to transmit the encoded frame over RFCOMM.
        #[arg(long)]
        mac: Option<BluetoothAddr>,
        /// Override RFCOMM channel.
        #[arg(long)]
        channel: Option<u8>,
        /// Print the verified hex frame without transmitting.
        #[arg(long)]
        dry_run: bool,
    },
    /// Toggle Dual-Device (Multipoint) on Space Travel 2 (RFCOMM).
    Multipoint {
        /// Target state (`on` or `off`).
        #[arg(value_enum)]
        state: MultipointArg,
        /// Optional Bluetooth MAC address to transmit the encoded frame over RFCOMM.
        #[arg(long)]
        mac: Option<BluetoothAddr>,
        /// Override RFCOMM channel (defaults to 1).
        #[arg(long, default_value_t = constants::ST2_RF_CHANNEL)]
        channel: u8,
        /// Print the verified hex frame without transmitting.
        #[arg(long)]
        dry_run: bool,
    },
    /// Launch the interactive industrial Terminal UI (ratatui).
    Tui {
        /// Bluetooth MAC address (AA:BB:CC:DD:EE:FF) for live Space Travel 2 control.
        #[arg(long)]
        mac: Option<BluetoothAddr>,
        /// Override RFCOMM channel (defaults to 1).
        #[arg(long, default_value_t = constants::ST2_RF_CHANNEL)]
        channel: u8,
        /// Run in offline demo mode without Bluetooth hardware.
        #[arg(long)]
        demo: bool,
    },
    /// Parametric EQ tools (AutoEq import/export, hardware curve refitter, and apply).
    Eq {
        #[command(subcommand)]
        action: EqCommand,
    },
    /// Protocol Lab hex sniffer and sanitized JSON trace exporter.
    Sniff {
        /// Target device profile used to decode incoming frames.
        #[arg(long, value_enum, default_value_t = ProfileArg::St2Rfcomm)]
        profile: ProfileArg,
        /// Bluetooth MAC address for live RFCOMM sniffing.
        #[arg(long)]
        mac: Option<BluetoothAddr>,
        /// Override RFCOMM channel.
        #[arg(long)]
        channel: Option<u8>,
        /// Number of frames to capture in live mode.
        #[arg(long, default_value_t = 16)]
        count: usize,
        /// Offline hex frames to replay and decode through DeviceSession.
        #[arg(long)]
        replay: Vec<String>,
        /// Optional path to write the sanitized JSON trace (`export_sanitized_trace`).
        #[arg(long)]
        trace_out: Option<PathBuf>,
    },
    /// Zero-Knowledge E2EE Sync Vault commands (`init`, `pair`, `push`, `pull`).
    Sync {
        #[command(subcommand)]
        action: SyncCommand,
    },
    /// Display decrypted local & synced Listening Insights (`week`, `month`, `all`).
    Stats {
        /// Reporting window.
        #[arg(long, value_enum, default_value_t = StatsRangeArg::Week)]
        range: StatsRangeArg,
        /// Override local data directory.
        #[arg(long)]
        data_dir: Option<PathBuf>,
    },
    /// Inspect currently playing Linux MPRIS2 track metadata for Track-Aware EQ.
    NowPlaying,
}

#[derive(Debug, Subcommand)]
enum EqCommand {
    /// Parse an AutoEq `.txt` file and refit it to hardware peaking bands.
    Fit {
        /// Path to an AutoEq `.txt` file.
        #[arg(long)]
        file: PathBuf,
        /// Hardware band cap (default 5 for Space Travel Gen 1).
        #[arg(long, default_value_t = constants::PEQ_BAND_COUNT)]
        bands: u8,
    },
    /// Compose and run the verified 3-step PEQ write pipeline (wire packing fails closed if [VERIFY]).
    Apply {
        /// Path to an AutoEq `.txt` file.
        #[arg(long)]
        file: PathBuf,
        /// Target device profile.
        #[arg(long, value_enum, default_value_t = ProfileArg::St1)]
        profile: ProfileArg,
    },
}

#[derive(Debug, Clone, Copy, ValueEnum)]
enum AncModeArg {
    Off,
    Anc,
    Wind,
    Transparency,
}

impl From<AncModeArg> for AncMode {
    fn from(value: AncModeArg) -> Self {
        match value {
            AncModeArg::Off => Self::Off,
            AncModeArg::Anc => Self::AncOn,
            AncModeArg::Wind => Self::WindReduction,
            AncModeArg::Transparency => Self::Transparency,
        }
    }
}

#[derive(Debug, Clone, Copy, ValueEnum)]
enum GainLevelArg {
    Low,
    Medium,
    High,
}

#[derive(Debug, Clone, Copy, ValueEnum)]
enum MultipointArg {
    On,
    Off,
}

impl From<GainLevelArg> for GainLevel {
    fn from(value: GainLevelArg) -> Self {
        match value {
            GainLevelArg::Low => Self::Low,
            GainLevelArg::Medium => Self::Medium,
            GainLevelArg::High => Self::High,
        }
    }
}

fn codec_for(profile: DeviceProfile) -> Box<dyn ProtocolCodec> {
    match profile {
        DeviceProfile::SpaceTravel1 => Box::new(GaiaV4RfcommCodec::new()),
        DeviceProfile::SpaceTravel2 => Box::new(Moondrop9EcaCodec::new()),
        DeviceProfile::GoldenAges2 => Box::new(GaiaV3BleCodec::new()),
        DeviceProfile::SpaceTravel2Rfcomm
        | DeviceProfile::Pudding
        | DeviceProfile::Edge
        | DeviceProfile::Evo2 => Box::new(SpaceTravel2RfcommCodec::new()),
    }
}

fn format_bud_battery(b: BudBattery) -> String {
    match b {
        BudBattery::Percentage(p) => format!("{p}%"),
        BudBattery::InCase => "In Case".to_owned(),
        BudBattery::Unknown => "Offline / Unknown".to_owned(),
    }
}

fn write_line_to(writer: &mut impl Write, line: &str) -> io::Result<()> {
    writeln!(writer, "{line}")?;
    writer.flush()
}

fn write_stdout_line(line: &str) -> io::Result<()> {
    let mut out = io::stdout().lock();
    write_line_to(&mut out, line)
}

fn write_stderr_line(line: &str) {
    let mut err = io::stderr().lock();
    let _ = writeln!(err, "{line}");
    let _ = err.flush();
}

fn report_stdout_err(err: &io::Error) -> i32 {
    write_stderr_line(&format!("stdout write error: {err}"));
    1
}

#[tokio::main]
async fn main() {
    let cli = Cli::parse();
    let code = run(cli).await;
    if code != 0 {
        std::process::exit(code);
    }
}

async fn run(cli: Cli) -> i32 {
    match cli.command {
        Command::Status {
            profile,
            mac,
            channel,
            replay,
        } => run_status(profile, mac, channel, &replay).await,
        Command::Vectors => match print_vectors() {
            Ok(()) => 0,
            Err(err) => report_stdout_err(&err),
        },
        Command::Anc {
            mode,
            profile,
            mac,
            channel,
            dry_run,
        } => {
            let core_profile = DeviceProfile::from(profile);
            let codec = codec_for(core_profile);
            match codec.encode_set_anc_mode(AncMode::from(mode)) {
                Ok(frame) => {
                    if let Err(err) = write_stdout_line(&format!(
                        "encoded {} byte ANC frame ({}): {}",
                        frame.len(),
                        core_profile.model_id(),
                        format_hex_bytes(&frame)
                    )) {
                        return report_stdout_err(&err);
                    }
                    if dry_run || mac.is_none() {
                        return 0;
                    }
                    if let Some(addr) = mac {
                        let ch = channel.unwrap_or_else(|| profile.default_rfcomm_channel());
                        return send_single_frame(addr, ch, frame).await;
                    }
                    0
                }
                Err(error) => {
                    write_stderr_line(&format!("fail-closed: {error}"));
                    2
                }
            }
        }
        Command::Gain {
            level,
            profile,
            mac,
            channel,
            dry_run,
        } => {
            let core_profile = DeviceProfile::from(profile);
            let codec = codec_for(core_profile);
            match codec.encode_set_gain(GainLevel::from(level)) {
                Ok(frame) => {
                    if let Err(err) = write_stdout_line(&format!(
                        "encoded {} byte gain frame ({}): {}",
                        frame.len(),
                        core_profile.model_id(),
                        format_hex_bytes(&frame)
                    )) {
                        return report_stdout_err(&err);
                    }
                    if dry_run || mac.is_none() {
                        return 0;
                    }
                    if let Some(addr) = mac {
                        let ch = channel.unwrap_or_else(|| profile.default_rfcomm_channel());
                        return send_single_frame(addr, ch, frame).await;
                    }
                    0
                }
                Err(error) => {
                    write_stderr_line(&format!("fail-closed: {error}"));
                    2
                }
            }
        }
        Command::Multipoint {
            state,
            mac,
            channel,
            dry_run,
        } => {
            let enabled = matches!(state, MultipointArg::On);
            let codec = SpaceTravel2RfcommCodec::new();
            match codec.encode_set_multipoint(enabled) {
                Ok(frame) => {
                    if let Err(err) = write_stdout_line(&format!(
                        "encoded {} byte multipoint frame: {}",
                        frame.len(),
                        format_hex_bytes(&frame)
                    )) {
                        return report_stdout_err(&err);
                    }
                    if dry_run || mac.is_none() {
                        return 0;
                    }
                    if let Some(addr) = mac {
                        return send_single_frame(addr, channel, frame).await;
                    }
                    0
                }
                Err(error) => {
                    write_stderr_line(&format!("fail-closed: {error}"));
                    2
                }
            }
        }
        Command::Tui { mac, channel, demo } => tui::run_tui(mac, channel, demo).await,
        Command::Eq { action } => {
            let mut stdout = io::stdout().lock();
            run_eq_to(action, &mut stdout)
        }
        Command::Sniff {
            profile,
            mac,
            channel,
            count,
            replay,
            trace_out,
        } => run_sniff(profile, mac, channel, count, &replay, trace_out).await,
        Command::Sync { action } => match run_sync_command(action) {
            Ok(msg) => match write_stdout_line(&msg) {
                Ok(()) => 0,
                Err(err) => report_stdout_err(&err),
            },
            Err(err) => {
                write_stderr_line(&format!("sync error: {err}"));
                1
            }
        },
        Command::Stats { range, data_dir } => match run_stats_command(range, data_dir) {
            Ok(msg) => match write_stdout_line(&msg) {
                Ok(()) => 0,
                Err(err) => report_stdout_err(&err),
            },
            Err(err) => {
                write_stderr_line(&format!("stats error: {err}"));
                1
            }
        },
        Command::NowPlaying => match media::query_mpris_now_playing() {
            Ok(Some(meta)) => {
                let text =
                    serde_json::to_string_pretty(&meta).unwrap_or_else(|_| format!("{meta:?}"));
                match write_stdout_line(&text) {
                    Ok(()) => 0,
                    Err(err) => report_stdout_err(&err),
                }
            }
            Ok(None) => match write_stdout_line("No active MPRIS2 media player detected.") {
                Ok(()) => 0,
                Err(err) => report_stdout_err(&err),
            },
            Err(err) => {
                write_stderr_line(&format!("media observer error: {err}"));
                1
            }
        },
    }
}

async fn send_single_frame(mac: BluetoothAddr, channel: u8, frame: Vec<u8>) -> i32 {
    match RfcommStream::connect(mac, channel, Duration::from_secs(5)).await {
        Ok(stream) => match stream.send_frame(frame).await {
            Ok(()) => match write_stdout_line(&format!("transmitted over RFCOMM channel {channel}"))
            {
                Ok(()) => 0,
                Err(err) => report_stdout_err(&err),
            },
            Err(err) => {
                write_stderr_line(&format!("RFCOMM write error: {err}"));
                1
            }
        },
        Err(err) => {
            write_stderr_line(&format!("RFCOMM connect error (channel {channel}): {err}"));
            1
        }
    }
}

async fn run_status(
    profile_arg: ProfileArg,
    mac: Option<BluetoothAddr>,
    channel: Option<u8>,
    replay: &[String],
) -> i32 {
    if mac.is_none() && replay.is_empty() {
        return match print_status_matrix() {
            Ok(()) => 0,
            Err(err) => report_stdout_err(&err),
        };
    }

    let profile = DeviceProfile::from(profile_arg);
    let mut session = DeviceSession::new(profile, 1);

    if !replay.is_empty() {
        for hex in replay {
            match parse_hex_bytes(hex) {
                Ok(bytes) => match session.on_frame_received(&bytes) {
                    Ok((Some(ev), _)) => {
                        if let Err(err) = print_event(&ev) {
                            return report_stdout_err(&err);
                        }
                    }
                    Ok((None, _)) => {
                        if let Err(err) = write_stdout_line("rx: ignored/no-op frame") {
                            return report_stdout_err(&err);
                        }
                    }
                    Err(err) => {
                        write_stderr_line(&format!("decode error: {err}"));
                        return 2;
                    }
                },
                Err(err) => {
                    write_stderr_line(&format!("invalid hex: {err}"));
                    return 2;
                }
            }
        }
        return match print_session_battery(&session) {
            Ok(()) => 0,
            Err(err) => report_stdout_err(&err),
        };
    }

    if let Some(addr) = mac {
        let ch = channel.unwrap_or_else(|| profile_arg.default_rfcomm_channel());
        let codec = codec_for(profile);
        let query = match codec.encode_query_battery() {
            Ok(frame) => frame,
            Err(err) => {
                write_stderr_line(&format!("fail-closed: {err}"));
                return 2;
            }
        };
        let stream = match RfcommStream::connect(addr, ch, Duration::from_secs(5)).await {
            Ok(s) => s,
            Err(err) => {
                write_stderr_line(&format!("RFCOMM connect error (channel {ch}): {err}"));
                return 1;
            }
        };
        if let Err(err) = stream.send_frame(query).await {
            write_stderr_line(&format!("RFCOMM write error: {err}"));
            return 1;
        }
        match stream.recv_frame(256).await {
            Ok(reply) => {
                if let Err(err) = write_stdout_line(&format!(
                    "rx ({} bytes): {}",
                    reply.len(),
                    format_hex_bytes(&reply)
                )) {
                    return report_stdout_err(&err);
                }
                match session.on_frame_received(&reply) {
                    Ok((Some(ev), _)) => {
                        if let Err(err) = print_event(&ev) {
                            return report_stdout_err(&err);
                        }
                    }
                    Ok((None, _)) => {
                        if let Err(err) = write_stdout_line("rx: no event") {
                            return report_stdout_err(&err);
                        }
                    }
                    Err(err) => {
                        write_stderr_line(&format!("decode error: {err}"));
                        return 2;
                    }
                }
                match print_session_battery(&session) {
                    Ok(()) => 0,
                    Err(err) => report_stdout_err(&err),
                }
            }
            Err(err) => {
                write_stderr_line(&format!("RFCOMM read error: {err}"));
                1
            }
        }
    } else {
        0
    }
}

fn run_eq_to(action: EqCommand, out: &mut impl Write) -> i32 {
    match action {
        EqCommand::Fit { file, bands } => {
            let raw = match fs::read_to_string(&file) {
                Ok(text) => text,
                Err(err) => {
                    write_stderr_line(&format!("failed to read {}: {err}", file.display()));
                    return 1;
                }
            };
            let parsed = match parse_autoeq_txt(&raw) {
                Ok(profile) => profile,
                Err(err) => {
                    write_stderr_line(&format!("AutoEq parse error: {err}"));
                    return 2;
                }
            };
            let fitted = fit_composite_to_hardware_bands(&[parsed], bands);
            match write_line_to(out, &serialize_autoeq_txt(&fitted)) {
                Ok(()) => 0,
                Err(err) => report_stdout_err(&err),
            }
        }
        EqCommand::Apply { file, profile } => {
            let raw = match fs::read_to_string(&file) {
                Ok(text) => text,
                Err(err) => {
                    write_stderr_line(&format!("failed to read {}: {err}", file.display()));
                    return 1;
                }
            };
            let parsed = match parse_autoeq_txt(&raw) {
                Ok(p) => p,
                Err(err) => {
                    write_stderr_line(&format!("AutoEq parse error: {err}"));
                    return 2;
                }
            };
            let core_profile = DeviceProfile::from(profile);
            let mut session = DeviceSession::new(core_profile, 1);
            session.step(SessionInput::HandshakeVerified {
                transport: core_profile.transport(),
            });
            let _ = session.compositor_mut().apply_peq_delta(jericho_core::PeqDelta {
                preamp_delta_db: parsed.preamp_db,
                bands: parsed.bands,
            });
            let (composed, effects) = match session.apply_composite_eq() {
                Ok(pair) => pair,
                Err(err) => {
                    write_stderr_line(&format!("fail-closed: {err}"));
                    return 2;
                }
            };
            if let Err(err) = write_line_to(out, &format!("verified PEQ pipeline effects: {effects:?}"))
            {
                return report_stdout_err(&err);
            }
            let codec = codec_for(core_profile);
            let Some(fitted) = composed.fitted_hardware else {
                write_stderr_line("fail-closed: no hardware fit available");
                return 2;
            };
            match codec.encode_apply_peq(&fitted) {
                Ok(frames) => {
                    for (idx, frame) in frames.iter().enumerate() {
                        if let Err(err) = write_line_to(
                            out,
                            &format!("step {}: {}", idx + 1, format_hex_bytes(frame)),
                        ) {
                            return report_stdout_err(&err);
                        }
                    }
                    0
                }
                Err(err) => {
                    write_stderr_line(&format!("fail-closed on wire packing: {err}"));
                    2
                }
            }
        }
    }
}

async fn run_sniff(
    profile_arg: ProfileArg,
    mac: Option<BluetoothAddr>,
    channel: Option<u8>,
    count: usize,
    replay: &[String],
    trace_out: Option<PathBuf>,
) -> i32 {
    let profile = DeviceProfile::from(profile_arg);
    let mut session = DeviceSession::new(profile, 1);

    if !replay.is_empty() {
        for (idx, hex) in replay.iter().enumerate() {
            match parse_hex_bytes(hex) {
                Ok(bytes) => {
                    if let Err(err) = write_stdout_line(&format!(
                        "[replay #{idx}] ({} bytes): {}",
                        bytes.len(),
                        format_hex_bytes(&bytes)
                    )) {
                        return report_stdout_err(&err);
                    }
                    match session.on_frame_received(&bytes) {
                        Ok((Some(ev), _)) => {
                            if let Err(err) = print_event(&ev) {
                                return report_stdout_err(&err);
                            }
                        }
                        Ok((None, _)) => {
                            if let Err(err) = write_stdout_line("  -> no event") {
                                return report_stdout_err(&err);
                            }
                        }
                        Err(err) => {
                            if let Err(io_err) = write_stdout_line(&format!("  -> error: {err}")) {
                                return report_stdout_err(&io_err);
                            }
                        }
                    }
                }
                Err(err) => {
                    write_stderr_line(&format!("invalid hex at replay #{idx}: {err}"));
                    return 2;
                }
            }
        }
    } else if let Some(addr) = mac {
        let ch = channel.unwrap_or_else(|| profile_arg.default_rfcomm_channel());
        let stream = match RfcommStream::connect(addr, ch, Duration::from_secs(10)).await {
            Ok(s) => s,
            Err(err) => {
                write_stderr_line(&format!("RFCOMM connect error (channel {ch}): {err}"));
                return 1;
            }
        };
        for idx in 0..count {
            match stream.recv_frame(512).await {
                Ok(bytes) if bytes.is_empty() => break,
                Ok(bytes) => {
                    if let Err(err) = write_stdout_line(&format!(
                        "[live #{idx}] ({} bytes): {}",
                        bytes.len(),
                        format_hex_bytes(&bytes)
                    )) {
                        return report_stdout_err(&err);
                    }
                    match session.on_frame_received(&bytes) {
                        Ok((Some(ev), _)) => {
                            if let Err(err) = print_event(&ev) {
                                return report_stdout_err(&err);
                            }
                        }
                        Ok((None, _)) => {
                            if let Err(err) = write_stdout_line("  -> no event") {
                                return report_stdout_err(&err);
                            }
                        }
                        Err(err) => {
                            if let Err(io_err) = write_stdout_line(&format!("  -> error: {err}")) {
                                return report_stdout_err(&io_err);
                            }
                        }
                    }
                }
                Err(err) => {
                    write_stderr_line(&format!("RFCOMM read stopped at frame #{idx}: {err}"));
                    break;
                }
            }
        }
    } else {
        write_stderr_line("sniff requires either --mac <MAC> or at least one --replay <HEX>");
        return 2;
    }

    if let Some(path) = trace_out {
        let json = session.export_sanitized_trace();
        if let Err(err) = fs::write(&path, json) {
            write_stderr_line(&format!("failed to write trace to {}: {err}", path.display()));
            return 1;
        }
        if let Err(err) = write_stdout_line(&format!("sanitized trace written to {}", path.display()))
        {
            return report_stdout_err(&err);
        }
    }
    0
}

fn print_event(ev: &ProtocolEvent) -> io::Result<()> {
    match ev {
        ProtocolEvent::Battery(b) => write_stdout_line(&format!(
            "  -> Battery: left={}, right={}, case={}",
            format_bud_battery(b.left),
            format_bud_battery(b.right),
            b.case
                .map_or_else(|| "none".to_owned(), format_bud_battery)
        )),
        other => write_stdout_line(&format!("  -> {other:?}")),
    }
}

fn print_session_battery(session: &DeviceSession) -> io::Result<()> {
    let snap = session.state().battery_snapshot();
    write_stdout_line(&format!(
        "Battery — Left: {}, Right: {}, Case: {}",
        format_bud_battery(snap.left),
        format_bud_battery(snap.right),
        snap.case
            .map_or_else(|| "Absent".to_owned(), format_bud_battery)
    ))
}

fn print_status_matrix() -> io::Result<()> {
    let mut out = io::stdout().lock();
    writeln!(
        out,
        "{:<36} {:<14} {:<16} PEQ bands",
        "Model", "Transport", "Codec"
    )?;
    for profile in DeviceProfile::ALL {
        let bands = profile
            .peq_band_count()
            .map_or_else(|| "unverified".to_owned(), |count| count.to_string());
        writeln!(
            out,
            "{:<36} {:<14} {:<16} {}",
            profile.model_id(),
            format!("{:?}", profile.transport()),
            profile.protocol_id(),
            bands
        )?;
    }
    out.flush()
}

fn print_vectors() -> io::Result<()> {
    let mut out = io::stdout().lock();
    writeln!(out, "RFCOMM channel (ST1)   : {}", constants::RFCOMM_CHANNEL)?;
    writeln!(out, "RFCOMM channel (ST2)   : {}", constants::ST2_RF_CHANNEL)?;
    writeln!(out, "SPP service UUID       : {}", constants::SPP_SERVICE_UUID)?;
    writeln!(out, "Negotiated MTU         : {}", constants::NEGOTIATED_MTU)?;
    writeln!(out, "GAIA vendor id         : {:#04x}", constants::GAIA_VENDOR_ID)?;
    writeln!(
        out,
        "9ECA0000 prefix        : {} ({})",
        constants::MOONDROP_SERVICE_PREFIX,
        format_hex_bytes(&constants::MOONDROP_SERVICE_PREFIX_BYTES)
    )?;
    writeln!(out, "CCCD                   : {}", constants::CCCD_UUID)?;
    writeln!(
        out,
        "PEQ opcodes            : {:02X} {:02X} / {:02X} {:02X} / {:02X} {:02X}",
        constants::GAIA_FEATURE_PEQ,
        constants::GAIA_CMD_PEQ_ACTIVATE_CUSTOM_SLOT,
        constants::GAIA_FEATURE_PEQ,
        constants::GAIA_CMD_PEQ_WRITE,
        constants::GAIA_FEATURE_PEQ,
        constants::GAIA_CMD_PEQ_READ
    )?;
    writeln!(out, "PEQ payload length     : {} bytes", constants::PEQ_PAYLOAD_LEN)?;
    writeln!(out)?;
    writeln!(out, "Cells marked [VERIFY] in PROTOCOL_VECTORS.md are not implemented:")?;
    writeln!(
        out,
        "codecs return ProtocolError::UnverifiedProtocolField(\"<exact field name>\")."
    )?;
    out.flush()
}

#[cfg(test)]
#[allow(clippy::unwrap_used, clippy::expect_used, clippy::indexing_slicing)]
mod tests {
    use super::*;

    #[test]
    fn parses_bluetooth_mac_and_bluez_le_order() {
        let addr: BluetoothAddr = "AA:BB:CC:DD:EE:FF".parse().expect("valid MAC");
        assert_eq!(addr.0, [0xAA, 0xBB, 0xCC, 0xDD, 0xEE, 0xFF]);
        assert_eq!(addr.to_bluez_le_bytes(), [0xFF, 0xEE, 0xDD, 0xCC, 0xBB, 0xAA]);
        assert_eq!(addr.to_string(), "AA:BB:CC:DD:EE:FF");
        assert!("invalid".parse::<BluetoothAddr>().is_err());
    }

    #[test]
    fn parses_spaced_and_compact_hex() {
        let a = parse_hex_bytes("FF 04 00 04 00").expect("spaced hex");
        let b = parse_hex_bytes("ff04000400").expect("compact hex");
        assert_eq!(a, b);
        assert_eq!(format_hex_bytes(&a), "FF 04 00 04 00");
        assert!(parse_hex_bytes("ABC").is_err());
    }

    #[tokio::test]
    async fn anc_dry_run_succeeds_for_st2_rfcomm_and_fails_closed_for_ble() {
        let ok = run(Cli::parse_from([
            "jericho",
            "anc",
            "transparency",
            "--profile",
            "st2-rfcomm",
            "--dry-run",
        ]))
        .await;
        assert_eq!(ok, 0);

        let unverified = run(Cli::parse_from([
            "jericho",
            "anc",
            "transparency",
            "--profile",
            "st2",
            "--dry-run",
        ]))
        .await;
        assert_eq!(unverified, 2);
    }

    #[tokio::test]
    async fn sniff_replay_decodes_st2_rfcomm_battery_and_writes_sanitized_trace() {
        let trace_path = std::env::temp_dir().join("jericho_cli_sniff_test.json");
        let code = run(Cli::parse_from([
            "jericho",
            "sniff",
            "--profile",
            "st2-rfcomm",
            "--replay",
            "FF 04 00 04 00 1D 1B 01 01 5A 02 00",
            "--trace-out",
            trace_path.to_str().expect("utf8 path"),
        ]))
        .await;
        assert_eq!(code, 0);
        let trace = fs::read_to_string(&trace_path).expect("trace written");
        let _ = fs::remove_file(&trace_path);
        assert!(trace.contains("moondrop_space_travel_2_rfcomm"));
        assert!(trace.contains("Percentage(90)"));
        assert!(trace.contains("Unknown"));
    }

    struct EnospcWriter;

    impl Write for EnospcWriter {
        fn write(&mut self, _buf: &[u8]) -> io::Result<usize> {
            Err(io::Error::from_raw_os_error(28))
        }

        fn flush(&mut self) -> io::Result<()> {
            Err(io::Error::from_raw_os_error(28))
        }
    }

    #[test]
    fn eq_fit_handles_enospc_stdout_error_without_panicking() {
        let sample_path = std::env::temp_dir().join("jericho_cli_enospc_sample.txt");
        let sample = "Preamp: -4.2 dB\nFilter 1: ON PK Fc 60 Hz Gain 3.5 dB Q 0.71\nFilter 2: ON PK Fc 3000 Hz Gain -2.0 dB Q 1.4\n";
        fs::write(&sample_path, sample).expect("write sample");

        let mut sink = EnospcWriter;
        let code = run_eq_to(
            EqCommand::Fit {
                file: sample_path.clone(),
                bands: 5,
            },
            &mut sink,
        );
        let _ = fs::remove_file(&sample_path);
        assert_eq!(code, 1);
    }
}
