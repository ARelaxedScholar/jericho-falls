//! Interactive industrial terminal UI (`ratatui` + `crossterm`) for Jericho Falls.
//!
//! Launches with `jericho tui --mac <MAC>` (or `jericho tui --demo` for an
//! offline preview). Keeps zero `unwrap`/`expect`/`panic`/unchecked indexing
//! per workspace clippy rules.

use std::io::{self, Write};
use std::time::Duration;

use crossterm::event::{self, Event, KeyCode, KeyEventKind};
use crossterm::execute;
use crossterm::terminal::{
    EnterAlternateScreen, LeaveAlternateScreen, disable_raw_mode, enable_raw_mode,
};
use jericho_core::codec::{
    AncMode, BudBattery, GainLevel, ProtocolCodec, ProtocolEvent, SpaceTravel2RfcommCodec,
};
use jericho_core::peq::{FilterType, PeqBand, PeqProfile, unpack_peq_39_bytes};
use ratatui::backend::CrosstermBackend;
use ratatui::layout::{Constraint, Direction, Layout, Rect};
use ratatui::style::{Color, Modifier, Style};
use ratatui::text::{Line, Span};
use ratatui::widgets::{Block, Borders, Gauge, Paragraph};
use ratatui::{Frame, Terminal};

use crate::transport::{BluetoothAddr, RfcommStream};

fn flat_5band_profile() -> PeqProfile {
    PeqProfile {
        preamp_db: 0.0,
        bands: vec![
            PeqBand {
                filter_type: FilterType::Peaking,
                freq_hz: 60,
                gain_db: 0.0,
                q: 0.71,
            },
            PeqBand {
                filter_type: FilterType::Peaking,
                freq_hz: 250,
                gain_db: 0.0,
                q: 1.0,
            },
            PeqBand {
                filter_type: FilterType::Peaking,
                freq_hz: 1000,
                gain_db: 0.0,
                q: 1.0,
            },
            PeqBand {
                filter_type: FilterType::Peaking,
                freq_hz: 4000,
                gain_db: 0.0,
                q: 1.0,
            },
            PeqBand {
                filter_type: FilterType::Peaking,
                freq_hz: 10000,
                gain_db: 0.0,
                q: 0.71,
            },
        ],
    }
}

/// Live TUI state rendered on every frame.
#[derive(Debug, Clone)]
pub struct TuiState {
    pub device_label: String,
    pub firmware: String,
    pub connected: bool,
    pub left_battery: BudBattery,
    pub right_battery: BudBattery,
    pub anc: AncMode,
    pub gain: GainLevel,
    pub multipoint: Option<bool>,
    pub peq: Option<PeqProfile>,
    pub status_line: String,
}

impl TuiState {
    #[must_use]
    pub fn new(device_label: String, demo_mode: bool) -> Self {
        Self {
            device_label,
            firmware: if demo_mode {
                "1.6.0 (demo)".to_owned()
            } else {
                "—".to_owned()
            },
            connected: demo_mode,
            left_battery: if demo_mode {
                BudBattery::Percentage(80)
            } else {
                BudBattery::Unknown
            },
            right_battery: if demo_mode {
                BudBattery::Percentage(85)
            } else {
                BudBattery::Unknown
            },
            anc: AncMode::Off,
            gain: GainLevel::High,
            multipoint: if demo_mode { Some(true) } else { None },
            peq: if demo_mode {
                Some(flat_5band_profile())
            } else {
                None
            },
            status_line: if demo_mode {
                "Demo mode — press 1/2/3 (ANC), l/m/h (Gain), d (Multipoint), f (Flat), q (Quit)"
                    .to_owned()
            } else {
                "Connecting over RFCOMM...".to_owned()
            },
        }
    }

    pub fn apply_event(&mut self, ev: ProtocolEvent) {
        match ev {
            ProtocolEvent::Battery(snap) => {
                self.left_battery = snap.left;
                self.right_battery = snap.right;
            }
            ProtocolEvent::GainLevel(g) => {
                self.gain = g;
            }
            ProtocolEvent::Multipoint(en) => {
                self.multipoint = Some(en);
            }
            ProtocolEvent::FirmwareVersion(bytes) => {
                let s = String::from_utf8_lossy(&bytes).into_owned();
                if !s.is_empty() {
                    self.firmware = s;
                }
            }
            ProtocolEvent::PeqReadBack(bytes) => {
                if let Ok(profile) = unpack_peq_39_bytes(&bytes) {
                    self.peq = Some(profile);
                }
            }
            ProtocolEvent::AncMode(m) => {
                self.anc = m;
            }
            ProtocolEvent::AncCycleMask(_)
            | ProtocolEvent::PromptTones(_)
            | ProtocolEvent::Acknowledged
            | ProtocolEvent::Notification(_) => {}
        }
    }
}

async fn sync_hardware(stream: &RfcommStream, state: &mut TuiState) {
    let codec = SpaceTravel2RfcommCodec::new();
    let queries = [
        codec.encode_query_battery(),
        codec.encode_query_gain(),
        codec.encode_query_multipoint(),
        codec.encode_query_firmware(),
    ];
    for frame in queries.into_iter().flatten() {
        if stream.send_frame(frame).await.is_ok() {
            if let Ok(Ok(rx)) =
                tokio::time::timeout(Duration::from_millis(500), stream.recv_frame(128)).await
            {
                if let Ok(Some(ev)) = codec.decode_frame(&rx) {
                    state.apply_event(ev);
                }
            }
        }
    }
    // Also read back the 39-byte hardware PEQ block (`0A 05 00 04`).
    if let Ok(peq_read) = codec.encode_query_peq() {
        if stream.send_frame(peq_read).await.is_ok() {
            if let Ok(Ok(rx)) =
                tokio::time::timeout(Duration::from_millis(600), stream.recv_frame(128)).await
            {
                if let Ok(Some(ev)) = codec.decode_frame(&rx) {
                    state.apply_event(ev);
                }
            }
        }
    }
    state.status_line = "Synced live hardware state".to_owned();
}

/// Launch the interactive `ratatui` dashboard.
pub async fn run_tui(mac: Option<BluetoothAddr>, channel: u8, demo: bool) -> i32 {
    let is_demo = demo || mac.is_none();
    let label = mac.map_or_else(
        || "Space Travel 2 (Demo)".to_owned(),
        |addr| format!("Space Travel 2 ({addr})"),
    );
    let mut state = TuiState::new(label, is_demo);

    let stream = if let Some(addr) = mac {
        match RfcommStream::connect(addr, channel, Duration::from_secs(5)).await {
            Ok(s) => {
                state.connected = true;
                sync_hardware(&s, &mut state).await;
                Some(s)
            }
            Err(err) => {
                let _ = writeln!(io::stderr(), "RFCOMM connect failed: {err}");
                return 1;
            }
        }
    } else {
        None
    };

    if let Err(err) = enable_raw_mode() {
        let _ = writeln!(io::stderr(), "failed to enable terminal raw mode: {err}");
        return 1;
    }
    let mut stdout = io::stdout();
    if let Err(err) = execute!(stdout, EnterAlternateScreen) {
        let _ = disable_raw_mode();
        let _ = writeln!(io::stderr(), "failed to enter alternate screen: {err}");
        return 1;
    }

    let backend = CrosstermBackend::new(stdout);
    let mut terminal = match Terminal::new(backend) {
        Ok(t) => t,
        Err(err) => {
            let _ = disable_raw_mode();
            let _ = writeln!(io::stderr(), "failed to create terminal: {err}");
            return 1;
        }
    };

    let codec = SpaceTravel2RfcommCodec::new();
    let mut exit_code = 0;

    loop {
        if let Err(err) = terminal.draw(|f| draw_ui(f, &state)) {
            let _ = writeln!(io::stderr(), "render error: {err}");
            exit_code = 1;
            break;
        }

        match event::poll(Duration::from_millis(120)) {
            Ok(true) => {
                if let Ok(Event::Key(key)) = event::read() {
                    if key.kind != KeyEventKind::Press {
                        continue;
                    }
                    match key.code {
                        KeyCode::Char('q') | KeyCode::Esc => break,
                        KeyCode::Char('1') => {
                            state.anc = AncMode::Off;
                            send_anc(&codec, stream.as_ref(), AncMode::Off, &mut state).await;
                        }
                        KeyCode::Char('2') => {
                            state.anc = AncMode::AncOn;
                            send_anc(&codec, stream.as_ref(), AncMode::AncOn, &mut state).await;
                        }
                        KeyCode::Char('3') => {
                            state.anc = AncMode::Transparency;
                            send_anc(&codec, stream.as_ref(), AncMode::Transparency, &mut state)
                                .await;
                        }
                        KeyCode::Char('l') => {
                            state.gain = GainLevel::Low;
                            send_gain(&codec, stream.as_ref(), GainLevel::Low, &mut state).await;
                        }
                        KeyCode::Char('m') => {
                            state.gain = GainLevel::Medium;
                            send_gain(&codec, stream.as_ref(), GainLevel::Medium, &mut state).await;
                        }
                        KeyCode::Char('h') => {
                            state.gain = GainLevel::High;
                            send_gain(&codec, stream.as_ref(), GainLevel::High, &mut state).await;
                        }
                        KeyCode::Char('d') => {
                            let next = !state.multipoint.unwrap_or(false);
                            state.multipoint = Some(next);
                            if let Some(s) = stream.as_ref() {
                                if let Ok(frame) = codec.encode_set_multipoint(next) {
                                    let _ = s.send_frame(frame).await;
                                    let _ = tokio::time::timeout(
                                        Duration::from_millis(400),
                                        s.recv_frame(64),
                                    )
                                    .await;
                                    state.status_line = format!(
                                        "Multipoint set to {}",
                                        if next { "ON" } else { "OFF" }
                                    );
                                }
                            } else {
                                state.status_line = format!(
                                    "[Demo] Multipoint {}",
                                    if next { "ON" } else { "OFF" }
                                );
                            }
                        }
                        KeyCode::Char('f') => {
                            let flat = flat_5band_profile();
                            if let Some(s) = stream.as_ref() {
                                if let Ok(frames) = codec.encode_apply_peq(&flat) {
                                    for frame in frames {
                                        let _ = s.send_frame(frame).await;
                                        tokio::time::sleep(Duration::from_millis(90)).await;
                                    }
                                    if let Ok(Ok(rx)) = tokio::time::timeout(
                                        Duration::from_millis(600),
                                        s.recv_frame(128),
                                    )
                                    .await
                                    {
                                        if let Ok(Some(ev)) = codec.decode_frame(&rx) {
                                            state.apply_event(ev);
                                        }
                                    }
                                    state.status_line =
                                        "Flashed Flat (0.0 dB) 5-band PEQ".to_owned();
                                }
                            } else {
                                state.peq = Some(flat);
                                state.status_line = "[Demo] Reset PEQ to Flat (0.0 dB)".to_owned();
                            }
                        }
                        KeyCode::Char('r') => {
                            if let Some(s) = stream.as_ref() {
                                sync_hardware(s, &mut state).await;
                            } else {
                                state.status_line = "[Demo] State refreshed".to_owned();
                            }
                        }
                        _ => {}
                    }
                }
            }
            Ok(false) => {}
            Err(_) => break,
        }
    }

    let _ = disable_raw_mode();
    let _ = execute!(terminal.backend_mut(), LeaveAlternateScreen);
    let _ = terminal.show_cursor();
    exit_code
}

async fn send_anc(
    codec: &SpaceTravel2RfcommCodec,
    stream: Option<&RfcommStream>,
    mode: AncMode,
    state: &mut TuiState,
) {
    if let Some(s) = stream {
        if let Ok(frame) = codec.encode_set_anc_mode(mode) {
            match s.send_frame(frame).await {
                Ok(()) => state.status_line = format!("ANC switched to {mode:?}"),
                Err(err) => state.status_line = format!("ANC TX error: {err}"),
            }
        }
    } else {
        state.status_line = format!("[Demo] ANC -> {mode:?}");
    }
}

async fn send_gain(
    codec: &SpaceTravel2RfcommCodec,
    stream: Option<&RfcommStream>,
    level: GainLevel,
    state: &mut TuiState,
) {
    if let Some(s) = stream {
        if let Ok(frame) = codec.encode_set_gain(level) {
            match s.send_frame(frame).await {
                Ok(()) => {
                    let _ = tokio::time::timeout(Duration::from_millis(400), s.recv_frame(64)).await;
                    state.status_line = format!("Hardware Gain set to {level:?}");
                }
                Err(err) => state.status_line = format!("Gain TX error: {err}"),
            }
        }
    } else {
        state.status_line = format!("[Demo] Gain -> {level:?}");
    }
}

fn battery_ratio_and_label(b: BudBattery) -> (f64, String) {
    match b {
        BudBattery::Percentage(p) => (f64::from(p).clamp(0.0, 100.0) / 100.0, format!("{p}%")),
        BudBattery::InCase => (0.0, "In Case".to_owned()),
        BudBattery::Unknown => (0.0, "Offline".to_owned()),
    }
}

/// Pure render function (also testable headless with `TestBackend`).
pub fn draw_ui(frame: &mut Frame<'_>, state: &TuiState) {
    let accent = Color::Rgb(215, 25, 33); // Nothing Signal Red
    let muted = Color::DarkGray;

    let rows = Layout::default()
        .direction(Direction::Vertical)
        .margin(1)
        .constraints([
            Constraint::Length(3),
            Constraint::Length(3),
            Constraint::Length(5),
            Constraint::Min(8),
            Constraint::Length(3),
        ])
        .split(frame.area());

    if let Some(&header_area) = rows.first() {
        let status_dot = if state.connected { "● LIVE" } else { "○ OFFLINE" };
        let header = Paragraph::new(Line::from(vec![
            Span::styled(
                " JERICHO FALLS ",
                Style::default()
                    .fg(Color::White)
                    .bg(accent)
                    .add_modifier(Modifier::BOLD),
            ),
            Span::raw(format!("  {}   ", state.device_label)),
            Span::styled(
                format!("{status_dot} · v{}", state.firmware),
                Style::default().fg(if state.connected { Color::Green } else { muted }),
            ),
        ]))
        .block(Block::default().borders(Borders::ALL).title(" COMPANION "));
        frame.render_widget(header, header_area);
    }

    if let Some(&batt_area) = rows.get(1) {
        draw_battery_row(frame, batt_area, state, accent);
    }

    if let Some(&ctrl_area) = rows.get(2) {
        let mp_label = match state.multipoint {
            Some(true) => "ON",
            Some(false) => "OFF",
            None => "—",
        };
        let controls = Paragraph::new(vec![
            Line::from(vec![
                Span::styled(" NOISE CONTROL: ", Style::default().fg(muted)),
                Span::styled(
                    format!("{:?}", state.anc),
                    Style::default().fg(accent).add_modifier(Modifier::BOLD),
                ),
                Span::raw("   [1] Off  [2] ANC  [3] Ambient"),
            ]),
            Line::from(vec![
                Span::styled(" HARDWARE GAIN: ", Style::default().fg(muted)),
                Span::styled(
                    format!("{:?}", state.gain),
                    Style::default().fg(accent).add_modifier(Modifier::BOLD),
                ),
                Span::raw("   [l] Low  [m] Med  [h] High"),
            ]),
            Line::from(vec![
                Span::styled(" DUAL-DEVICE  : ", Style::default().fg(muted)),
                Span::styled(
                    mp_label,
                    Style::default().fg(accent).add_modifier(Modifier::BOLD),
                ),
                Span::raw("   [d] Toggle Multipoint"),
            ]),
        ])
        .block(Block::default().borders(Borders::ALL).title(" CONTROLS "));
        frame.render_widget(controls, ctrl_area);
    }

    if let Some(&peq_area) = rows.get(3) {
        let mut lines = Vec::new();
        if let Some(ref peq) = state.peq {
            lines.push(Line::from(vec![
                Span::styled(" PREAMP: ", Style::default().fg(muted)),
                Span::styled(
                    format!("{:+.2} dB", peq.preamp_db),
                    Style::default().fg(accent).add_modifier(Modifier::BOLD),
                ),
                Span::raw("   [f] Reset Flat   [r] Read Back"),
            ]));
            for (idx, band) in peq.bands.iter().enumerate() {
                let bar_units = ((band.gain_db.abs() / 12.0) * 14.0).round() as usize;
                let bar: String = if band.gain_db >= 0.0 {
                    format!("+{}", "█".repeat(bar_units))
                } else {
                    format!("-{}", "░".repeat(bar_units))
                };
                lines.push(Line::from(format!(
                    " B{}  {:5} Hz  {:>+6.2} dB  Q {:>4.2}   {}",
                    idx + 1,
                    band.freq_hz,
                    band.gain_db,
                    band.q,
                    bar
                )));
            }
        } else {
            lines.push(Line::from(
                " No PEQ curve loaded yet. Press [r] to read back 0B 05 from earbuds.",
            ));
        }
        let peq_widget = Paragraph::new(lines).block(
            Block::default()
                .borders(Borders::ALL)
                .title(" 5-BAND HARDWARE PEQ "),
        );
        frame.render_widget(peq_widget, peq_area);
    }

    if let Some(&footer_area) = rows.get(4) {
        let footer = Paragraph::new(format!(
            " {}   |   [r] Refresh  [q] Quit",
            state.status_line
        ))
        .block(Block::default().borders(Borders::ALL).title(" STATUS "));
        frame.render_widget(footer, footer_area);
    }
}

fn draw_battery_row(frame: &mut Frame<'_>, area: Rect, state: &TuiState, accent: Color) {
    let cols = Layout::default()
        .direction(Direction::Horizontal)
        .constraints([Constraint::Percentage(50), Constraint::Percentage(50)])
        .split(area);

    let (l_ratio, l_label) = battery_ratio_and_label(state.left_battery);
    let (r_ratio, r_label) = battery_ratio_and_label(state.right_battery);

    if let Some(&left_area) = cols.first() {
        let g = Gauge::default()
            .block(Block::default().borders(Borders::ALL).title(" LEFT BUD "))
            .gauge_style(Style::default().fg(accent))
            .ratio(l_ratio)
            .label(l_label);
        frame.render_widget(g, left_area);
    }
    if let Some(&right_area) = cols.get(1) {
        let g = Gauge::default()
            .block(Block::default().borders(Borders::ALL).title(" RIGHT BUD "))
            .gauge_style(Style::default().fg(accent))
            .ratio(r_ratio)
            .label(r_label);
        frame.render_widget(g, right_area);
    }
}

#[cfg(test)]
#[allow(clippy::expect_used)]
mod tests {
    use ratatui::Terminal;
    use ratatui::backend::TestBackend;

    use super::*;

    #[test]
    fn tui_renders_demo_dashboard_without_panic() {
        let backend = TestBackend::new(100, 30);
        let mut terminal = Terminal::new(backend).expect("create test terminal");
        let state = TuiState::new("Space Travel 2 (Test)".to_owned(), true);
        terminal.draw(|f| draw_ui(f, &state)).expect("draw tui");
        let buf = terminal.backend().buffer().clone();
        let text: String = buf.content.iter().map(|c| c.symbol()).collect();
        assert!(text.contains("JERICHO FALLS"));
        assert!(text.contains("5-BAND HARDWARE PEQ"));
    }
}
