//! UniFFI bindings generator entry point for Kotlin (`com.jerichofalls.core`)
//! and Swift (`JerichoCore`).
//!
//! Run with:
//! `cargo run -p jericho-ffi --features bindgen-cli --bin uniffi-bindgen -- generate --library target/debug/libjericho_ffi.so --language kotlin --out-dir ...`

fn main() {
    uniffi::uniffi_bindgen_main();
}
