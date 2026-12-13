//! Zero-knowledge blind-blob HTTP sync relay (`SPEC.md` §5.6.2).
//!
//! Exposes strictly two routes:
//! - `GET /v1/vault/{vault_id}` (returns opaque encrypted blob + `ETag`)
//! - `PUT /v1/vault/{vault_id}` (authenticated via `Authorization: Bearer <auth_token>`,
//!   optimistic concurrency via `If-Match`, strict 2 MB max blob cap, per-vault
//!   rate limit, and 12-month inactivity TTL).
//!
//! Never inspects ciphertext, never stores plaintext `auth_token` (stores only
//! `SHA-256(auth_token)`), and reads all runtime config strictly from env vars.

use std::collections::HashMap;
use std::net::SocketAddr;
use std::sync::{Arc, RwLock};
use std::time::{Duration, Instant};

use axum::Router;
use axum::body::Bytes;
use axum::extract::{DefaultBodyLimit, Path, State};
use axum::http::{HeaderMap, HeaderValue, StatusCode, header};
use axum::response::IntoResponse;
use axum::routing::get;
use sha2::{Digest, Sha256};

/// Strict 2 MB maximum encrypted vault blob size (`SPEC.md` §5.6.2).
pub const MAX_VAULT_BLOB_BYTES: usize = 2 * 1024 * 1024;

/// Minimum interval between writes per vault (anti-abuse rate limit).
const MIN_WRITE_INTERVAL: Duration = Duration::from_millis(500);

/// Automatic inactivity TTL (365 days per `SPEC.md` §5.6.2).
const VAULT_TTL: Duration = Duration::from_secs(365 * 24 * 60 * 60);

#[derive(Debug, Clone)]
struct VaultRecord {
    auth_token_sha256: [u8; 32],
    revision: u64,
    blob: Bytes,
    last_touched: Instant,
}

#[derive(Debug, Default)]
struct RelayState {
    vaults: RwLock<HashMap<String, VaultRecord>>,
}

fn hash_token(token: &str) -> [u8; 32] {
    let digest = Sha256::digest(token.as_bytes());
    let mut out = [0u8; 32];
    out.copy_from_slice(&digest);
    out
}

fn is_valid_vault_id(vault_id: &str) -> bool {
    vault_id.len() == 64 && vault_id.bytes().all(|b| b.is_ascii_hexdigit())
}

fn extract_bearer(headers: &HeaderMap) -> Option<&str> {
    let value = headers.get(header::AUTHORIZATION)?.to_str().ok()?;
    let token = value.strip_prefix("Bearer ")?.trim();
    if token.len() < 16 { None } else { Some(token) }
}

fn format_etag(revision: u64) -> String {
    format!("\"v{revision}\"")
}

async fn get_vault(
    State(state): State<Arc<RelayState>>,
    Path(vault_id): Path<String>,
    headers: HeaderMap,
) -> impl IntoResponse {
    if !is_valid_vault_id(&vault_id) {
        return StatusCode::BAD_REQUEST.into_response();
    }
    let Some(token) = extract_bearer(&headers) else {
        return StatusCode::UNAUTHORIZED.into_response();
    };
    let token_hash = hash_token(token);

    let Ok(guard) = state.vaults.read() else {
        return StatusCode::INTERNAL_SERVER_ERROR.into_response();
    };
    let Some(record) = guard.get(&vault_id) else {
        return StatusCode::NOT_FOUND.into_response();
    };
    if record.last_touched.elapsed() > VAULT_TTL {
        return StatusCode::NOT_FOUND.into_response();
    }
    if record.auth_token_sha256 != token_hash {
        return StatusCode::FORBIDDEN.into_response();
    }

    let mut resp_headers = HeaderMap::new();
    if let Ok(etag) = HeaderValue::from_str(&format_etag(record.revision)) {
        resp_headers.insert(header::ETAG, etag);
    }
    resp_headers.insert(
        header::CONTENT_TYPE,
        HeaderValue::from_static("application/octet-stream"),
    );
    (StatusCode::OK, resp_headers, record.blob.clone()).into_response()
}

async fn put_vault(
    State(state): State<Arc<RelayState>>,
    Path(vault_id): Path<String>,
    headers: HeaderMap,
    body: Bytes,
) -> impl IntoResponse {
    if !is_valid_vault_id(&vault_id) {
        return StatusCode::BAD_REQUEST.into_response();
    }
    if body.is_empty() || body.len() > MAX_VAULT_BLOB_BYTES {
        return StatusCode::PAYLOAD_TOO_LARGE.into_response();
    }
    let Some(token) = extract_bearer(&headers) else {
        return StatusCode::UNAUTHORIZED.into_response();
    };
    let token_hash = hash_token(token);
    let if_match = headers
        .get(header::IF_MATCH)
        .and_then(|v| v.to_str().ok())
        .map(str::trim);

    let Ok(mut guard) = state.vaults.write() else {
        return StatusCode::INTERNAL_SERVER_ERROR.into_response();
    };

    // Opportunistically evict expired vaults (> 12 months untouched).
    guard.retain(|_, rec| rec.last_touched.elapsed() <= VAULT_TTL);

    let now = Instant::now();
    let new_rev = match guard.get_mut(&vault_id) {
        Some(existing) => {
            if existing.auth_token_sha256 != token_hash {
                return StatusCode::FORBIDDEN.into_response();
            }
            if now.duration_since(existing.last_touched) < MIN_WRITE_INTERVAL {
                return StatusCode::TOO_MANY_REQUESTS.into_response();
            }
            let expected_etag = format_etag(existing.revision);
            if if_match != Some(expected_etag.as_str()) {
                return StatusCode::PRECONDITION_FAILED.into_response();
            }
            existing.revision = existing.revision.saturating_add(1);
            existing.blob = body;
            existing.last_touched = now;
            existing.revision
        }
        None => {
            if let Some(cond) = if_match {
                if cond != "*" {
                    return StatusCode::PRECONDITION_FAILED.into_response();
                }
            }
            guard.insert(
                vault_id,
                VaultRecord {
                    auth_token_sha256: token_hash,
                    revision: 1,
                    blob: body,
                    last_touched: now,
                },
            );
            1
        }
    };

    let mut resp_headers = HeaderMap::new();
    if let Ok(etag) = HeaderValue::from_str(&format_etag(new_rev)) {
        resp_headers.insert(header::ETAG, etag);
    }
    (StatusCode::OK, resp_headers).into_response()
}

fn build_router(state: Arc<RelayState>) -> Router {
    Router::new()
        .route("/v1/vault/{vault_id}", get(get_vault).put(put_vault))
        .layer(DefaultBodyLimit::max(MAX_VAULT_BLOB_BYTES))
        .with_state(state)
}

#[tokio::main]
async fn main() {
    let bind = std::env::var("JERICHO_SYNCD_BIND").unwrap_or_else(|_| "127.0.0.1:8787".to_owned());
    let Ok(addr) = bind.parse::<SocketAddr>() else {
        eprintln!("invalid JERICHO_SYNCD_BIND address: {bind}");
        std::process::exit(2);
    };
    let listener = match tokio::net::TcpListener::bind(addr).await {
        Ok(l) => l,
        Err(err) => {
            eprintln!("failed to bind {addr}: {err}");
            std::process::exit(1);
        }
    };
    println!("jericho-syncd listening on http://{addr}");
    let app = build_router(Arc::new(RelayState::default()));
    if let Err(err) = axum::serve(listener, app).await {
        eprintln!("server error: {err}");
        std::process::exit(1);
    }
}

#[cfg(test)]
#[allow(clippy::unwrap_used, clippy::expect_used)]
mod tests {
    use super::*;

    #[test]
    fn validates_vault_id_and_etag_formatting() {
        let valid = "a".repeat(64);
        assert!(is_valid_vault_id(&valid));
        assert!(!is_valid_vault_id("too-short"));
        assert!(!is_valid_vault_id(&"z".repeat(64)));
        assert_eq!(format_etag(1), "\"v1\"");
    }

    #[test]
    fn hashes_tokens_deterministically() {
        assert_eq!(hash_token("secret-token-1234"), hash_token("secret-token-1234"));
        assert_ne!(hash_token("secret-token-1234"), hash_token("other-token-5678"));
    }
}
