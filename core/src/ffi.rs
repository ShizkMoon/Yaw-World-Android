//! FFI entry points — plain C interface for Android JNI, iOS, and OpenHarmony.
//!
//! Every function takes and returns UTF-8 JSON strings allocated by this
//! library. Callers must free returned strings with campus_free().

#![allow(unused_unsafe)]
use std::ffi::{c_char, CStr, CString};
use serde_json::json;

/// Version string.
#[no_mangle]
pub extern "C" fn campus_version() -> *mut c_char {
    cstr("0.1.0")
}

/// Free a string returned by this library.
#[no_mangle]
pub extern "C" fn campus_free(s: *mut c_char) {
    unsafe {
        if !s.is_null() {
            drop(CString::from_raw(s));
        }
    }
}

/// Generate a run track.
/// Input JSON: {"distanceMeters":2000,"durationSeconds":900,"startMillis":123,
///              "checkpoints":[[lat,lon],...],"polygon":[[lat,lon],...]}
/// Output JSON: {"samples":[TrackSample,...]}
#[no_mangle]
pub extern "C" fn campus_gen_track(input: *const c_char) -> *mut c_char {
    unsafe {
        let req = match parse(input) {
            Some(v) => v,
            None => return cstr(&err("invalid input")),
        };
        let plan = crate::track::RunPlan {
            distance_meters: req["distanceMeters"].as_f64().unwrap_or(2000.0),
            duration_seconds: req["durationSeconds"].as_i64().unwrap_or(900),
            start_millis: req["startMillis"].as_i64().unwrap_or(0),
            checkpoints: pairs(&req["checkpoints"]),
            polygon: pairs(&req["polygon"]),
        };
        let samples = crate::track::generate(&plan);
        cstr(&json!({ "samples": samples }).to_string())
    }
}

/// Compute MD5 (e.g. atlasSign helper). Input: raw string. Output: {"md5":"..."}
#[no_mangle]
pub extern "C" fn campus_md5(input: *const c_char) -> *mut c_char {
    unsafe {
        let s = match str_of(input) {
            Some(s) => s,
            None => return cstr(&err("invalid input")),
        };
        cstr(&json!({ "md5": crate::crypto::md5_hex(s.as_bytes()) }).to_string())
    }
}

/// Encrypt a body string into the {d,h,k,p,t} envelope.
/// Input JSON: {"body":"...","channel":"0"}
/// Output: the envelope JSON string (to be sent as the request body or headerSign).
#[no_mangle]
pub extern "C" fn campus_encrypt(input: *const c_char) -> *mut c_char {
    unsafe {
        let req = match parse(input) {
            Some(v) => v,
            None => return cstr(&err("invalid input")),
        };
        let body = req["body"].as_str().unwrap_or("");
        let channel = req["channel"].as_str().unwrap_or("0");
        let env_obj = crate::crypto::encrypt_envelope(body, channel);
        cstr(&crate::envelope::to_json(&env_obj))
    }
}

/// Debug encrypt — returns session key + wrapper + envelope for verification.
#[no_mangle]
pub extern "C" fn campus_encrypt_debug(input: *const c_char) -> *mut c_char {
    unsafe {
        let req = match parse(input) {
            Some(v) => v,
            None => return cstr(&err("invalid input")),
        };
        let body = req["body"].as_str().unwrap_or("");
        let channel = req["channel"].as_str().unwrap_or("0");
        let (key, wrapper, env_obj) = crate::crypto::encrypt_envelope_debug(body, channel);
        cstr(&json!({
            "sessionKey": key,
            "wrapper": wrapper,
            "envelope": crate::envelope::to_json(&env_obj),
        }).to_string())
    }
}

fn pairs(v: &serde_json::Value) -> Vec<(f64, f64)> {
    v.as_array().map(|a| a.iter().filter_map(|p| {
        Some((p[0].as_f64()?, p[1].as_f64()?))
    }).collect()).unwrap_or_default()
}

fn parse(p: *const c_char) -> Option<serde_json::Value> {
    let s = str_of(p)?;
    serde_json::from_str(s).ok()
}

fn str_of(p: *const c_char) -> Option<&'static str> {
    if p.is_null() { return None; }
    unsafe { CStr::from_ptr(p) }.to_str().ok()
}

fn cstr(s: &str) -> *mut c_char {
    CString::new(s).unwrap().into_raw()
}

fn err(msg: &str) -> String {
    json!({ "error": msg }).to_string()
}