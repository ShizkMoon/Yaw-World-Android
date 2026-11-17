#![recursion_limit = "256"]
//! Campus run client core.
//!
//! Generates run track data, encrypts the {d,h,k,p,t} envelope, and signs
//! requests in the same way the official client does. Designed for FFI —
//! every public function is `extern "C"` with a plain data interface.

mod jni;
mod track;
mod crypto;
mod envelope;
mod body;
mod ffi;

pub use track::*;
pub use crypto::*;
pub use envelope::*;
pub use body::*;