#![recursion_limit = "256"]
//! Campus run client core.
//!
//! Generates run track data, encrypts the {d,h,k,p,t} envelope, signs
//! requests in the same way the official client does, and builds the run
//! upload packet. Designed for FFI — every public function is `extern "C"`
//! with a plain data interface.

pub mod api;
pub mod collect;
mod crypto;
pub mod data;
pub mod entity;
mod envelope;
mod ffi;
mod geo;
pub mod headers;
pub mod http;
mod jni;
mod obs_read;
mod report;
pub mod runnercmd;
pub mod session;
pub mod source;
mod track;

pub use crypto::*;
pub use envelope::*;
pub use obs_read::*;
pub use report::*;
pub use track::*;
