#![recursion_limit = "256"]
//! Campus run client core.
//!
//! Generates run track data, encrypts the {d,h,k,p,t} envelope, signs
//! requests in the same way the official client does, and builds the run
//! upload packet. Designed for FFI — every public function is `extern "C"`
//! with a plain data interface.
//!
//! Layout, top to bottom: `api/` is the official-protocol layer (endpoints,
//! signatures, envelopes, packet, track, OBS read-back); `source/` is
//! third-party HTTP; `data/` is pure data semantics; `collect/` is the
//! checkpoint/step judging engine; `session/` is the session state. `http.rs`
//! (transport) and `geo.rs` (geometry) are the shared bases both the protocol
//! and the third-party layers stand on; `ffi.rs` / `jni.rs` are the platform
//! doors. The e2e CLI lives in `bin/e2e/` (its orchestration is harness code,
//! not library surface).

pub mod api;
pub mod collect;
pub mod data;
mod ffi;
mod geo;
pub mod http;
mod jni;
pub mod session;
pub mod source;
