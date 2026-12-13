//! Platform Bluetooth RFCOMM transport and hex-frame utilities for `jericho-cli`.
//!
//! On Linux, [`LinuxRfcommTransport`] opens a native kernel `AF_BLUETOOTH` /
//! `BTPROTO_RFCOMM` socket directly via `libc` with zero C system-library
//! dependencies (`libdbus-1-dev` is not required).
//!
//! On Windows / macOS, platform transport builds are CI/devShell-gated per
//! `AGENTS.md` §5 and return a clear `Unsupported` error when invoked on
//! unsupported hosts.

use std::fmt;
use std::io;
use std::str::FromStr;
use std::time::Duration;

/// Parsed 6-byte Bluetooth MAC address (`AA:BB:CC:DD:EE:FF`).
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub struct BluetoothAddr(pub [u8; 6]);

impl BluetoothAddr {
    /// Bytes in BlueZ `bdaddr_t` little-endian wire order (LSB first).
    #[must_use]
    pub const fn to_bluez_le_bytes(self) -> [u8; 6] {
        [
            self.0[5], self.0[4], self.0[3], self.0[2], self.0[1], self.0[0],
        ]
    }
}

impl fmt::Display for BluetoothAddr {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        write!(
            f,
            "{:02X}:{:02X}:{:02X}:{:02X}:{:02X}:{:02X}",
            self.0[0], self.0[1], self.0[2], self.0[3], self.0[4], self.0[5]
        )
    }
}

impl FromStr for BluetoothAddr {
    type Err = String;

    fn from_str(s: &str) -> Result<Self, Self::Err> {
        let mut out = [0u8; 6];
        let mut count = 0usize;
        for (slot, part) in out.iter_mut().zip(s.trim().split(':')) {
            if part.len() != 2 {
                return Err(format!("invalid Bluetooth MAC octet `{part}` in `{s}`"));
            }
            *slot = u8::from_str_radix(part, 16)
                .map_err(|_| format!("non-hex Bluetooth MAC octet `{part}` in `{s}`"))?;
            count += 1;
        }
        if count != 6 || s.trim().split(':').count() != 6 {
            return Err(format!(
                "expected 6 colon-separated hex octets (AA:BB:CC:DD:EE:FF), got `{s}`"
            ));
        }
        Ok(Self(out))
    }
}

/// Parse a whitespace- or colon-separated hex string into bytes.
pub fn parse_hex_bytes(input: &str) -> Result<Vec<u8>, String> {
    let cleaned: String = input
        .chars()
        .filter(|c| !c.is_whitespace() && *c != ':' && *c != '-')
        .collect();
    if cleaned.is_empty() {
        return Ok(Vec::new());
    }
    if cleaned.len() % 2 != 0 {
        return Err(format!(
            "hex input has odd length ({} nibbles): `{input}`",
            cleaned.len()
        ));
    }
    let mut out = Vec::with_capacity(cleaned.len() / 2);
    let mut chars = cleaned.chars();
    while let (Some(hi), Some(lo)) = (chars.next(), chars.next()) {
        let pair = [hi, lo];
        let s: String = pair.into_iter().collect();
        let byte = u8::from_str_radix(&s, 16)
            .map_err(|_| format!("invalid hex byte `{s}` in `{input}`"))?;
        out.push(byte);
    }
    Ok(out)
}

/// Format raw bytes as uppercase space-separated hex.
#[must_use]
pub fn format_hex_bytes(bytes: &[u8]) -> String {
    bytes
        .iter()
        .map(|b| format!("{b:02X}"))
        .collect::<Vec<_>>()
        .join(" ")
}

/// Native Linux RFCOMM socket stream (`AF_BLUETOOTH`, `BTPROTO_RFCOMM`).
#[cfg(target_os = "linux")]
#[derive(Debug)]
pub struct RfcommStream {
    fd: std::os::fd::OwnedFd,
}

#[cfg(target_os = "linux")]
#[repr(C)]
struct SockAddrRc {
    rc_family: u16,
    rc_bdaddr: [u8; 6],
    rc_channel: u8,
}

#[cfg(target_os = "linux")]
impl RfcommStream {
    /// Connect to a Classic Bluetooth RFCOMM server channel on `mac`.
    pub async fn connect(mac: BluetoothAddr, channel: u8, timeout: Duration) -> io::Result<Self> {
        tokio::task::spawn_blocking(move || Self::connect_blocking(mac, channel, timeout))
            .await
            .map_err(|err| io::Error::other(format!("RFCOMM connect task panicked: {err}")))?
    }

    fn connect_blocking(mac: BluetoothAddr, channel: u8, timeout: Duration) -> io::Result<Self> {
        use std::os::fd::{AsRawFd, FromRawFd, OwnedFd};

        const AF_BLUETOOTH: libc::c_int = 31;
        const BTPROTO_RFCOMM: libc::c_int = 3;

        // SAFETY: standard Linux socket(2) call creating an RFCOMM stream socket.
        let raw_fd = unsafe { libc::socket(AF_BLUETOOTH, libc::SOCK_STREAM, BTPROTO_RFCOMM) };
        if raw_fd < 0 {
            return Err(io::Error::last_os_error());
        }
        // SAFETY: `raw_fd >= 0` is a freshly created file descriptor we exclusively own.
        let fd = unsafe { OwnedFd::from_raw_fd(raw_fd) };

        let tv = libc::timeval {
            tv_sec: i64::try_from(timeout.as_secs()).unwrap_or(5),
            tv_usec: i64::from(timeout.subsec_micros()),
        };
        // SAFETY: valid `timeval` pointer and size for `SO_RCVTIMEO` / `SO_SNDTIMEO`.
        unsafe {
            let _ = libc::setsockopt(
                fd.as_raw_fd(),
                libc::SOL_SOCKET,
                libc::SO_RCVTIMEO,
                (&raw const tv).cast::<libc::c_void>(),
                std::mem::size_of::<libc::timeval>() as libc::socklen_t,
            );
            let _ = libc::setsockopt(
                fd.as_raw_fd(),
                libc::SOL_SOCKET,
                libc::SO_SNDTIMEO,
                (&raw const tv).cast::<libc::c_void>(),
                std::mem::size_of::<libc::timeval>() as libc::socklen_t,
            );
        }

        let addr = SockAddrRc {
            rc_family: AF_BLUETOOTH as u16,
            rc_bdaddr: mac.to_bluez_le_bytes(),
            rc_channel: channel,
        };
        // SAFETY: `addr` is a properly initialized `sockaddr_rc` for `AF_BLUETOOTH`.
        let rc = unsafe {
            libc::connect(
                fd.as_raw_fd(),
                (&raw const addr).cast::<libc::sockaddr>(),
                std::mem::size_of::<SockAddrRc>() as libc::socklen_t,
            )
        };
        if rc < 0 {
            return Err(io::Error::last_os_error());
        }
        Ok(Self { fd })
    }

    /// Write one raw frame to the RFCOMM socket.
    pub async fn send_frame(&self, frame: Vec<u8>) -> io::Result<()> {
        use std::os::fd::AsRawFd;

        let raw_fd = self.fd.as_raw_fd();
        tokio::task::spawn_blocking(move || {
            let mut offset = 0usize;
            while offset < frame.len() {
                let Some(slice) = frame.get(offset..) else {
                    break;
                };
                // SAFETY: `raw_fd` is valid for the duration of this awaited call,
                // and `slice` points to valid initialized bytes.
                let written = unsafe {
                    libc::write(
                        raw_fd,
                        slice.as_ptr().cast::<libc::c_void>(),
                        slice.len(),
                    )
                };
                if written < 0 {
                    return Err(io::Error::last_os_error());
                }
                if written == 0 {
                    return Err(io::Error::new(
                        io::ErrorKind::WriteZero,
                        "RFCOMM socket closed during write",
                    ));
                }
                offset += usize::try_from(written).unwrap_or(0);
            }
            Ok(())
        })
        .await
        .map_err(|err| io::Error::other(format!("RFCOMM write task failed: {err}")))?
    }

    /// Read up to `max_bytes` from the RFCOMM socket.
    pub async fn recv_frame(&self, max_bytes: usize) -> io::Result<Vec<u8>> {
        use std::os::fd::AsRawFd;

        let raw_fd = self.fd.as_raw_fd();
        let cap = max_bytes.clamp(1, 2048);
        tokio::task::spawn_blocking(move || {
            let mut buf = vec![0u8; cap];
            // SAFETY: `raw_fd` is valid for the duration of this awaited call,
            // and `buf` has `cap` writable bytes.
            let n = unsafe { libc::read(raw_fd, buf.as_mut_ptr().cast::<libc::c_void>(), cap) };
            if n < 0 {
                return Err(io::Error::last_os_error());
            }
            let count = usize::try_from(n).unwrap_or(0);
            buf.truncate(count);
            Ok(buf)
        })
        .await
        .map_err(|err| io::Error::other(format!("RFCOMM read task failed: {err}")))?
    }
}

/// Non-Linux RFCOMM stub (Windows WinRT / macOS targets are CI-gated per `AGENTS.md` §5).
#[cfg(not(target_os = "linux"))]
#[derive(Debug)]
pub struct RfcommStream;

#[cfg(not(target_os = "linux"))]
impl RfcommStream {
    /// Returns `Unsupported` on non-Linux hosts until platform backends are compiled there.
    pub async fn connect(_mac: BluetoothAddr, _channel: u8, _timeout: Duration) -> io::Result<Self> {
        Err(io::Error::new(
            io::ErrorKind::Unsupported,
            "native RFCOMM sockets are enabled on Linux; use --replay or build on the target OS",
        ))
    }

    /// Unsupported on non-Linux hosts.
    pub async fn send_frame(&self, _frame: Vec<u8>) -> io::Result<()> {
        Err(io::Error::new(
            io::ErrorKind::Unsupported,
            "RFCOMM send unsupported on this host",
        ))
    }

    /// Unsupported on non-Linux hosts.
    pub async fn recv_frame(&self, _max_bytes: usize) -> io::Result<Vec<u8>> {
        Err(io::Error::new(
            io::ErrorKind::Unsupported,
            "RFCOMM recv unsupported on this host",
        ))
    }
}
