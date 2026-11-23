#![recursion_limit = "256"]
//! Campus run client core.
//!
//! Generates run track data, encrypts the {d,h,k,p,t} envelope, signs
//! requests in the same way the official client does, and builds the run
//! upload packet. Designed for FFI — every public function is `extern "C"`
//! with a plain data interface.

mod jni;
mod track;
mod crypto;
mod envelope;
mod geo;
mod report;
mod ffi;
pub mod collect;
pub mod headers;
pub mod http;
pub mod session;
pub mod api;

pub use track::*;
pub use crypto::*;
pub use envelope::*;
pub use report::*;
