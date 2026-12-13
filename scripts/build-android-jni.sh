#!/usr/bin/env bash
set -euo pipefail

# Build Android JNI shared libraries (`arm64-v8a`, `x86_64`) with Android 15+
# 16 KB ELF page-size alignment (`SPEC.md` §3.3, `AGENTS.md` §4.3) and
# regenerate Kotlin UniFFI bindings into `android/app/src/main/java`.

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$REPO_ROOT"

if ! command -v cargo-ndk >/dev/null 2>&1; then
  echo "error: cargo-ndk is required (install via: cargo install cargo-ndk)" >&2
  exit 1
fi

export RUSTFLAGS="${RUSTFLAGS:-} -C link-arg=-Wl,-z,max-page-size=16384"

cargo ndk \
  -t arm64-v8a \
  -t x86_64 \
  -o android/app/src/main/jniLibs \
  build -p jericho-ffi --release

# Regenerate Kotlin bindings from an unstripped host debug library so UniFFI
# metadata symbols remain intact (release builds set `strip = "symbols"`).
cargo build -p jericho-ffi
cargo run -p jericho-ffi --features bindgen-cli --bin uniffi-bindgen -- \
  generate \
  --library target/debug/libjericho_ffi.so \
  --language kotlin \
  --no-format \
  --out-dir android/app/src/main/java

echo "Android JNI libs and Kotlin UniFFI bindings updated cleanly."
