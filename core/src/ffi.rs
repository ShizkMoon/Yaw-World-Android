//! FFI entry points — plain C interface for Android JNI, iOS, and OpenHarmony.
//!
//! Every function takes and returns UTF-8 JSON strings allocated by this
//! library. Callers must free returned strings with campus_free().

#![allow(unused_unsafe)]
use serde_json::json;
use std::ffi::{c_char, CStr, CString};

/// Version string: `<package version>+<12 hex of the core source hash>`, injected by `build.rs`.
///
/// The JNI bridge returns this same constant. Two literals would let the C ABI and Kotlin disagree
/// about which source set the loaded `.so` was compiled from, which is the whole point of the
/// string: the `.so` is a checked-in artifact that no build task regenerates.
pub const CORE_VERSION: &str = env!("CORE_VERSION");

/// Version string.
#[no_mangle]
pub extern "C" fn campus_version() -> *mut c_char {
    cstr(CORE_VERSION)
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
        cstr(
            &json!({
                "sessionKey": key,
                "wrapper": wrapper,
                "envelope": crate::envelope::to_json(&env_obj),
            })
            .to_string(),
        )
    }
}

/// Decrypt a {r,s,v} response envelope.
/// Input JSON: {"r":"...","s":"...","v":"101"}
/// Optional "config": {"block":"auto|type1|type2",
///   "keyEncoding":"auto|hex32|raw16|ascii16|base64",
///   "mode":"cbc|ecb","iv":"zero|key|head","unpad":true}
/// Output JSON: {"ok":bool,"plaintext":string|null,"config":{...},"trace":{...}}
/// A failed decrypt is still an object with "plaintext":null, so callers read a
/// null field instead of handling a null pointer.
#[no_mangle]
pub extern "C" fn campus_decrypt(input: *const c_char) -> *mut c_char {
    unsafe {
        match str_of(input) {
            Some(s) => cstr(&decrypt_json(s)),
            None => cstr(&err("invalid input")),
        }
    }
}

/// Body of campus_decrypt, shared with the JNI `decryptEnvelope` export.
pub fn decrypt_json(input: &str) -> String {
    use crate::crypto::{
        decrypt_envelope_traced, AesMode, DecryptConfig, IvMode, KeyEncoding, Pkcs1Block,
    };

    let req: serde_json::Value = match serde_json::from_str(input) {
        Ok(v) => v,
        Err(e) => return err(&format!("invalid input: {e}")),
    };
    let r = req["r"].as_str().unwrap_or("");
    let s = req["s"].as_str().unwrap_or("");
    let v = match &req["v"] {
        serde_json::Value::String(text) => text.clone(),
        serde_json::Value::Number(n) => n.to_string(),
        _ => "101".to_string(),
    };

    let mut cfg = DecryptConfig::default();
    let over = &req["config"];
    if let Some(block) = over["block"].as_str() {
        cfg.block = Pkcs1Block::parse(block).unwrap_or(cfg.block);
    }
    if let Some(enc) = over["keyEncoding"].as_str() {
        cfg.key_encoding = KeyEncoding::parse(enc).unwrap_or(cfg.key_encoding);
    }
    if let Some(mode) = over["mode"].as_str() {
        cfg.mode = AesMode::parse(mode).unwrap_or(cfg.mode);
    }
    if let Some(iv) = over["iv"].as_str() {
        cfg.iv = IvMode::parse(iv).unwrap_or(cfg.iv);
    }
    if let Some(unpad) = over["unpad"].as_bool() {
        cfg.unpad = unpad;
    }

    let (plain, trace) = decrypt_envelope_traced(r, s, &v, &cfg);
    let hit = plain.is_some();
    let mut out = json!({
        "ok": hit,
        "plaintext": plain,
        "config": {
            "block": cfg.block.label(),
            "keyEncoding": cfg.key_encoding.label(),
            "mode": cfg.mode.label(),
            "iv": cfg.iv.label(),
            "unpad": cfg.unpad,
        },
    });
    out["trace"] = serde_json::to_value(&trace).unwrap_or(serde_json::Value::Null);
    out.to_string()
}

/// Decrypt a {r,s,v} response with a key the caller already derived (32 hex chars).
/// Input JSON: {"r":"...","key":"<32 hex>"}
/// Output JSON: {"ok":bool,"plaintext":string|null}
/// The response key is not in the envelope; see crypto::decrypt_response_with_key.
#[no_mangle]
pub extern "C" fn campus_decrypt_with_key(input: *const c_char) -> *mut c_char {
    unsafe {
        match str_of(input) {
            Some(s) => cstr(&decrypt_with_key_json(s)),
            None => cstr(&err("invalid input")),
        }
    }
}

/// Body of campus_decrypt_with_key.
pub fn decrypt_with_key_json(input: &str) -> String {
    let req: serde_json::Value = match serde_json::from_str(input) {
        Ok(v) => v,
        Err(e) => return err(&format!("invalid input: {e}")),
    };
    let r = req["r"].as_str().unwrap_or("");
    let key = req["key"].as_str().unwrap_or("");
    match crate::crypto::decrypt_response_with_key(r, key) {
        Some(plain) => json!({ "ok": true, "plaintext": plain }).to_string(),
        None => json!({ "ok": false, "plaintext": serde_json::Value::Null }).to_string(),
    }
}

/// Decrypt a `{"r":..,"s":..,"v":101}` response using the key derived from
/// the request wrapper's own keyData. One call does the whole response path:
/// pull keyDataOne/Two/Three/Four out of the wrapper, run derive_response_key,
/// and AES-decrypt `r` with the result (all-zero IV, PKCS#7).
/// Input JSON: {"response":<rsv envelope>,"wrapper":<encrypt wrapper>}
/// Output JSON: {"ok":true,"plaintext":"<body>"} or {"ok":false,"plaintext":null}
pub fn decrypt_with_wrapper_json(input: &str) -> String {
    let req: serde_json::Value = match serde_json::from_str(input) {
        Ok(v) => v,
        Err(e) => return err(&format!("invalid input: {e}")),
    };
    let response = &req["response"];
    let wrapper = &req["wrapper"];
    let r = response["r"].as_str().unwrap_or("");
    let fields = ["keyDataOne", "keyDataTwo", "keyDataThree", "keyDataFour"];
    let mut key_data = ["", "", "", ""];
    for (slot, name) in key_data.iter_mut().zip(fields) {
        match wrapper[name].as_str() {
            Some(v) => *slot = v,
            None => {
                return json!({ "ok": false, "plaintext": serde_json::Value::Null,
                               "error": format!("wrapper missing {name}") })
                .to_string()
            }
        }
    }
    let key =
        crate::crypto::derive_response_key(key_data[0], key_data[1], key_data[2], key_data[3]);
    let key_hex = crate::crypto::hex_encode(&key);
    match crate::crypto::decrypt_response_with_key(r, &key_hex) {
        Some(plain) => json!({ "ok": true, "plaintext": plain }).to_string(),
        None => json!({ "ok": false, "plaintext": serde_json::Value::Null }).to_string(),
    }
}

/// Derive the AES key of a `{"r":..,"s":..,"v":101}` response from the four
/// keyData strings of the request wrapper the server answered.
/// Input JSON: {"one":"..","two":"..","three":"..","four":".."}
/// Output JSON: {"ok":true,"key":"<32 hex>"}, or {"ok":false,"key":null} when a
/// field is missing.
/// This is the pure-Rust port of libnetseckit routine 0x3b4b8, the last call the
/// emulator still made on the response path.
#[no_mangle]
pub extern "C" fn campus_response_key(input: *const c_char) -> *mut c_char {
    unsafe {
        match str_of(input) {
            Some(s) => cstr(&response_key_json(s)),
            None => cstr(&err("invalid input")),
        }
    }
}

/// Body of campus_response_key, shared with the JNI bridge.
pub fn response_key_json(input: &str) -> String {
    let req: serde_json::Value = match serde_json::from_str(input) {
        Ok(v) => v,
        Err(e) => return err(&format!("invalid input: {e}")),
    };
    let mut fields = ["", "", "", ""];
    for (slot, name) in fields.iter_mut().zip(["one", "two", "three", "four"]) {
        match req[name].as_str() {
            Some(v) => *slot = v,
            None => return json!({ "ok": false, "key": serde_json::Value::Null }).to_string(),
        }
    }
    let key = crate::crypto::derive_response_key(fields[0], fields[1], fields[2], fields[3]);
    json!({ "ok": true, "key": crate::crypto::hex_encode(&key) }).to_string()
}

/// Build the run upload packet with this crate, the single source of truth for the format.
///
/// Input JSON: `{"rrid":"<request id>","salt5":"<RequestSigner.NATIVE_SALT>","input":{..}}`,
/// where `input` is `ReportInput` from `client/.../upload/RunReportBuilder.kt`. The ten-second
/// windows travel in the input, so the caller supplies the step and distance increments it
/// recorded instead of this crate inventing them.
///
/// Output JSON: the packet texts (`body`, `envelope`, `runData`, `stepsPerTenSec`,
/// `speedPerTenSec`, `laps`, `segments`, `fivePointJson`, `locJson`), the signature trio, the
/// signed field map, and the derived scalars, or `{"error":..}`.
#[no_mangle]
pub extern "C" fn campus_build_run_packet(input: *const c_char) -> *mut c_char {
    match str_of(input) {
        Some(s) => cstr(&build_run_packet_json(s)),
        None => cstr(&err("invalid input")),
    }
}

/// Body of `campus_build_run_packet`, shared with the JNI `buildRunPacket` export so the Android
/// client and every C caller reach the same implementation.
pub fn build_run_packet_json(input: &str) -> String {
    let request = match serde_json::from_str::<serde_json::Value>(input) {
        Ok(value) => value,
        Err(_) => return err("invalid input"),
    };
    let rrid = match request.get("rrid").and_then(|value| value.as_str()) {
        Some(value) => value.to_string(),
        None => return err("missing rrid"),
    };
    let salt5 = match request.get("salt5").and_then(|value| value.as_str()) {
        Some(value) => value.to_string(),
        None => return err("missing salt5"),
    };
    let report_input = match request.get("input") {
        Some(value) => match serde_json::from_value::<crate::ReportInput>(value.clone()) {
            Ok(input) => input,
            Err(error) => return err(&format!("input: {error}")),
        },
        None => return err("missing input"),
    };
    packet_json(&crate::build_report(&report_input, &rrid, &salt5))
}

fn packet_json(report: &crate::Report) -> String {
    use crate::json::{JObj, JVal};

    let mut sign_fields = JObj::new();
    for (key, value) in &report.sign_fields {
        sign_fields.put(key, JVal::Str(value.clone()));
    }
    let mut out = JObj::new();
    out.put("ok", JVal::Bool(true))
        .put("body", JVal::Str(report.body_json.clone()))
        .put("envelope", JVal::Str(report.envelope_json.clone()))
        .put("objectKey", JVal::Str(report.object_key.clone()))
        .put("runData", JVal::Str(report.run_data_json.clone()))
        .put("locJson", JVal::Str(report.loc_json.clone()))
        .put("stepsPerTenSec", JVal::Str(report.steps_json.clone()))
        .put("speedPerTenSec", JVal::Str(report.speeds_json.clone()))
        .put("laps", JVal::Str(report.laps_json.clone()))
        .put("segments", JVal::Str(report.segments_json.clone()))
        .put("fivePointJson", JVal::Str(report.five_point_json.clone()))
        .put("signFields", JVal::Raw(sign_fields.to_json()))
        .put("originalSign", JVal::Str(report.original_sign.clone()))
        .put("signature", JVal::Str(report.signature.clone()))
        .put("distanceMeters", JVal::Int(report.distance_meters as i64))
        .put("durationSeconds", JVal::Int(report.duration_seconds))
        .put("steps", JVal::Int(report.steps as i64))
        .put("calorie", JVal::Int(report.calorie as i64))
        .put("speed", JVal::Int(report.speed_stored))
        .put("avgStepFreq", JVal::Int(report.avg_step_freq as i64))
        .put("totalAscent", JVal::Int(report.total_ascent as i64))
        .put(
            "useMobilityTools",
            JVal::Int(report.use_mobility_tools as i64),
        )
        .put(
            "status",
            JVal::Int(crate::status_of(report.use_mobility_tools) as i64),
        );
    out.to_json()
}

/// Assemble one gateway request without sending it.
///
/// Input JSON: `{"endpoint":"records","params":<body>,"session":<Session>,"vars":{..},
/// "authorization":"Basic ..","nonce":"..","timeStamp":<ms>}`.
///
/// `params` is the plaintext body. A string is used verbatim, so a caller that already built the
/// body keeps its member order; an object is serialised by `serde_json`, which sorts members.
/// `endpoint` is a row name of `api::endpoints` (`records`, `homePage`, ...), `session` is the
/// document `Session::to_json` writes (the device block travels inside it), `vars` fills the
/// `{name}` slots of the path and query, and `nonce`/`timeStamp` are pinned only for a replay.
///
/// Output JSON: `{"endpoint","method","url","headers":[{"name","value"},..],
/// "headerSignPlaintext","body","plaintextBody","encrypted"}` or `{"error":..}`.
#[no_mangle]
pub extern "C" fn campus_build_api_request(input: *const c_char) -> *mut c_char {
    match str_of(input) {
        Some(s) => cstr(&build_api_request_json(s)),
        None => cstr(&err("invalid input")),
    }
}

/// Body of `campus_build_api_request`.
pub fn build_api_request_json(input: &str) -> String {
    match api_prepared(input) {
        Ok(prepared) => api_request_json(&prepared),
        Err(error) => err(&error),
    }
}

/// Send one gateway request and return the opened answer.
///
/// Same input as `campus_build_api_request`; the answer is the `ApiResult` JSON of
/// `api::call::ApiResult::to_json` (`{"endpoint","ok","status","error","message","dataJson",
/// "raw","decrypted"}`), or `{"error":..}` when the request could not be assembled. A transport
/// failure is a normal answer with `status` 0, not an error object.
#[no_mangle]
pub extern "C" fn campus_api_call(input: *const c_char) -> *mut c_char {
    match str_of(input) {
        Some(s) => cstr(&api_call_json(s)),
        None => cstr(&err("invalid input")),
    }
}

/// Body of `campus_api_call`, shared with the JNI `apiCall` export.
pub fn api_call_json(input: &str) -> String {
    let prepared = match api_prepared(input) {
        Ok(prepared) => prepared,
        Err(error) => return err(&error),
    };
    let client = crate::http::UreqHttpClient::new();
    crate::api::api_call_prepared(&client, &prepared).to_json()
}

/// Same as [`campus_api_call`], and also hands back the request that went out.
///
/// A caller that has to dump an exchange cannot use [`campus_build_api_request`] for that: each
/// assembly seals fresh envelopes and picks a fresh nonce, so the dump would show a request the
/// server never saw. Output JSON: `{"request":<the build document>,"result":<the ApiResult
/// document>}`, or `{"error":..}` when the input does not name a callable request.
#[no_mangle]
pub extern "C" fn campus_api_call_traced(input: *const c_char) -> *mut c_char {
    match str_of(input) {
        Some(s) => cstr(&api_call_traced_json(s)),
        None => cstr(&err("invalid input")),
    }
}

/// Body of `campus_api_call_traced`.
pub fn api_call_traced_json(input: &str) -> String {
    api_call_traced_with(&crate::http::UreqHttpClient::new(), input)
}

/// PUT one presigned OBS object: the second half of the run upload.
///
/// Input JSON: `{"url":"https://…","headers":{"x-obs-…":"…"},"body":"…"}`. The URL carries
/// the signature in its query string, so the request never follows a redirect
/// (`crate::http::put_bytes`). Output JSON: `{"status":200,"body":"","location":null,
/// "failure":null}`. `status` is 0 when the request never left the process, and `failure`
/// then holds the transport sentence; a 403 is an answer the upload chain reports, not an
/// error document, because a signed URL must not be retried with another body.
#[no_mangle]
pub extern "C" fn campus_obs_put(input: *const c_char) -> *mut c_char {
    match str_of(input) {
        Some(s) => cstr(&obs_put_json(s)),
        None => cstr(&err("invalid input")),
    }
}

/// Body of [`campus_obs_put`], shared with the JNI `obsPut` export.
pub fn obs_put_json(input: &str) -> String {
    obs_put_with(&crate::http::UreqHttpClient::new(), input)
}

/// Read one run's OBS track object back and decode it into renderer-ready series.
///
/// Input JSON (either form): `{"ticket":<obsTicket data>,"objectKey":"run_data/…/uuid.json"}`
/// (or `startTime`+`uuid`+`sportType` instead of the key), or `{"detail":<recordDetail data>}`
/// for the legacy `jsonFromObs = 0` records whose track rides in the detail body. The ticket is
/// the raw `data` member of the obsTicket answer — ask for it with the ordinary `obsTicket`
/// endpoint row and the body from [`crate::obs_read::read_ticket_body`].
///
/// Output JSON: `{"source","runData":[rows],"steps","speeds","laps","segments","fixedPoints",
/// "columnBytes":{key:bytes}}`, or `{"error":"…"}`. A non-2xx from OBS is an error sentence (the
/// presigned URL is one-shot), and the eleven columns decode gzip+Base64 exactly as the official
/// `core/o0Oo0oo` does.
#[no_mangle]
pub extern "C" fn campus_obs_run_read(input: *const c_char) -> *mut c_char {
    match str_of(input) {
        Some(s) => cstr(&crate::obs_read::run_read_json(s)),
        None => cstr(&err("invalid input")),
    }
}

/// The `obs/temporary/url` request body for a **Get** ticket over one run object.
///
/// Input JSON: `{"startTime":<epoch ms>,"uuid":"…","sportType":1}` (or
/// `{"objectKey":"run_data/…"}` for a prebuilt key). Output JSON: the body string, with
/// `method:"Get"` and the read content type — distinct from the write path's
/// `text/plain` PUT body in those two fields only.
#[no_mangle]
pub extern "C" fn campus_obs_read_ticket_body(input: *const c_char) -> *mut c_char {
    match str_of(input) {
        Some(s) => cstr(&obs_read_ticket_body_json(s)),
        None => cstr(&err("invalid input")),
    }
}

/// Body of [`campus_obs_read_ticket_body`], shared with the JNI `obsReadTicketBody` export.
pub fn obs_read_ticket_body_json(input: &str) -> String {
    let request: serde_json::Value = match serde_json::from_str(input) {
        Ok(value) => value,
        Err(error) => return err(&format!("invalid input: {error}")),
    };
    let object_key = match request.get("objectKey").and_then(serde_json::Value::as_str) {
        Some(key) if !key.is_empty() => key.to_string(),
        _ => {
            let start = match request.get("startTime").and_then(serde_json::Value::as_i64) {
                Some(start) => start,
                None => return err("missing objectKey (or startTime+uuid)"),
            };
            let uuid = match request.get("uuid").and_then(serde_json::Value::as_str) {
                Some(uuid) if !uuid.is_empty() => uuid,
                _ => return err("missing uuid"),
            };
            let sport = request.get("sportType").and_then(serde_json::Value::as_i64).unwrap_or(1);
            crate::obs_read::object_key_of(start, uuid, sport)
        }
    };
    crate::obs_read::read_ticket_body(&object_key)
}

fn obs_put_with(client: &dyn crate::http::HttpClient, input: &str) -> String {
    let request: serde_json::Value = match serde_json::from_str(input) {
        Ok(value) => value,
        Err(error) => return err(&format!("invalid input: {error}")),
    };
    let url = match request.get("url").and_then(serde_json::Value::as_str) {
        Some(url) if !url.is_empty() => url.to_string(),
        _ => return err("missing url"),
    };
    let headers: Vec<(String, String)> = request
        .get("headers")
        .and_then(serde_json::Value::as_object)
        .map(|headers| {
            headers
                .iter()
                .map(|(name, value)| {
                    let value = match value {
                        serde_json::Value::String(text) => text.clone(),
                        other => other.to_string(),
                    };
                    (name.clone(), value)
                })
                .collect()
        })
        .unwrap_or_default();
    let body = request
        .get("body")
        .and_then(serde_json::Value::as_str)
        .unwrap_or("");
    match crate::http::put_bytes(client, &url, &headers, body.as_bytes()) {
        Ok(response) => json!({
            "status": response.status,
            "body": response.text_lossy(),
            "location": response.header("location"),
            "failure": serde_json::Value::Null,
        })
        .to_string(),
        Err(error) => json!({
            "status": 0,
            "body": "",
            "location": serde_json::Value::Null,
            "failure": error.to_string(),
        })
        .to_string(),
    }
}

/// The haversine of one pinned pair, bit for bit: what the row geometry accumulates.
///
/// Input JSON: `{"from":[lat,lng],"to":[lat,lng]}`. Output JSON: `{"meters":<f64>,
/// "bits":"0x…"}`. The instrumentation case `CoreRunPacketParityTest` compares the ART
/// result against `bits`: the shipped `.so` runs on ART/bionic, and `std` trigonometry is what
/// agrees with the JVM oracle on x64.
#[no_mangle]
pub extern "C" fn campus_geo_distance(input: *const c_char) -> *mut c_char {
    match str_of(input) {
        Some(s) => cstr(&geo_distance_json(s)),
        None => cstr(&err("invalid input")),
    }
}

/// Body of [`campus_geo_distance`], shared with the JNI `haversineBits` export.
pub fn geo_distance_json(input: &str) -> String {
    let request: serde_json::Value = match serde_json::from_str(input) {
        Ok(value) => value,
        Err(error) => return err(&format!("invalid input: {error}")),
    };
    let from = match point_of(&request, "from") {
        Some(point) => point,
        None => return err("missing from"),
    };
    let to = match point_of(&request, "to") {
        Some(point) => point,
        None => return err("missing to"),
    };
    let meters = from.distance_meters(to);
    json!({
        "meters": meters,
        "bits": format!("0x{:016x}", meters.to_bits()),
    })
    .to_string()
}

/// One `[lat,lng]` pair of [`geo_distance_json`].
fn point_of(request: &serde_json::Value, name: &str) -> Option<crate::report::GeoPoint> {
    let pair = request.get(name)?.as_array()?;
    Some(crate::report::GeoPoint {
        latitude: pair.first()?.as_f64()?,
        longitude: pair.get(1)?.as_f64()?,
    })
}

/// The run domain's per-request body signature.
///
/// Input JSON: `{"path":"api/v560/get/1/distance/2000","origin":"https://…","salt":"…"}`;
/// `origin` defaults to the gateway and `salt` to `headers::SALT5`. Output JSON: `{"sign":"…"}`.
/// The field name in the body is `sign`, and core does not add it: the five-point body belongs to
/// the caller, exactly as `runner/src/runner/cmd/FetchPointsCommand.java:210-216` builds it.
#[no_mangle]
pub extern "C" fn campus_path_sign(input: *const c_char) -> *mut c_char {
    match str_of(input) {
        Some(s) => cstr(&path_sign_json(s)),
        None => cstr(&err("invalid input")),
    }
}

/// Body of [`campus_path_sign`], shared with the JNI `pathSign` export.
pub fn path_sign_json(input: &str) -> String {
    let request: serde_json::Value = match serde_json::from_str(input) {
        Ok(value) => value,
        Err(error) => return err(&format!("invalid input: {error}")),
    };
    let path = match request.get("path").and_then(serde_json::Value::as_str) {
        Some(path) if !path.is_empty() => path,
        _ => return err("missing path"),
    };
    let origin = request
        .get("origin")
        .and_then(serde_json::Value::as_str)
        .unwrap_or(crate::session::DEFAULT_BASE_URL);
    let salt = request
        .get("salt")
        .and_then(serde_json::Value::as_str)
        .unwrap_or(crate::headers::SALT5);
    json!({ "sign": crate::headers::path_sign(origin, path, salt) }).to_string()
}

fn api_call_traced_with(client: &dyn crate::http::HttpClient, input: &str) -> String {
    let prepared = match api_prepared(input) {
        Ok(prepared) => prepared,
        Err(error) => return err(&error),
    };
    let result = crate::api::api_call_prepared(client, &prepared);
    json!({
        "request": api_request_value(&prepared),
        "result": result.to_value(),
    })
    .to_string()
}

/// Password login through the core: the body of `CommonServer.getLogin`, the `Authorization`
/// header, both envelopes, the send, and the session the answer describes.
///
/// Input JSON: `{"session":<Session>,"account":"..","password":"..","loginType":1,"uuid":"..",
/// "smsCode":".."}`. `session` is the anonymous one (`Session::anonymous`, `uid` -1, no token):
/// the device block inside it is where `device_model`, `os_version` and the header block come
/// from, and it is the profile the server binds the token to, so it must be the caller's own
/// device identity (the client passes its device values; the runner never logs in).
///
/// Output JSON: `{"request":<the build document>,"result":<the ApiResult document>,"session":
/// <Session>|null,"sessionError":".."}`, or `{"error":..}` when the input is not a login.
/// `session` is present only for an `error == 10000` answer whose `data` carries a token and a
/// uid; `sessionError` says what was missing otherwise.
#[no_mangle]
pub extern "C" fn campus_login(input: *const c_char) -> *mut c_char {
    match str_of(input) {
        Some(s) => cstr(&login_json(s)),
        None => cstr(&err("invalid input")),
    }
}

/// Body of `campus_login`.
pub fn login_json(input: &str) -> String {
    login_with(&crate::http::UreqHttpClient::new(), input)
}

fn login_with(client: &dyn crate::http::HttpClient, input: &str) -> String {
    let request: serde_json::Value = match serde_json::from_str(input) {
        Ok(value) => value,
        Err(error) => return err(&format!("invalid input: {error}")),
    };
    let session = match session_of(&request) {
        Ok(session) => session,
        Err(error) => return err(&error),
    };
    let account = text_of(&request, "account");
    let prepared = match crate::api::prepare_login(
        &session,
        &account,
        &text_of(&request, "password"),
        request
            .get("loginType")
            .and_then(serde_json::Value::as_i64)
            .unwrap_or(1) as i32,
        &text_of(&request, "uuid"),
        request.get("smsCode").and_then(serde_json::Value::as_str),
    ) {
        Ok(prepared) => prepared,
        Err(error) => return err(&error),
    };
    let outcome = crate::api::login_outcome(
        crate::api::api_call_prepared(client, &prepared),
        &account,
        session.device.clone(),
    );
    json!({
        "request": api_request_value(&prepared),
        "result": outcome.result.to_value(),
        "session": outcome.session_value(),
        "sessionError": outcome.session_error,
    })
    .to_string()
}

/// `POST api/v77/home/page` through the core: the semester id the record list takes as `sid`.
///
/// Input JSON: `{"session":<Session>}`.
///
/// Output JSON: `{"request":<the build document>,"result":<the ApiResult document>,"sid":9617}`,
/// or `{"error":..}` when the input carries no session. `sid` is `data.semesterInfoModel.sid`
/// and is `null` when the call failed or the answer has no such field; `result` then says why.
#[no_mangle]
pub extern "C" fn campus_home_sid(input: *const c_char) -> *mut c_char {
    match str_of(input) {
        Some(s) => cstr(&home_sid_json(s)),
        None => cstr(&err("invalid input")),
    }
}

/// Body of `campus_home_sid`.
pub fn home_sid_json(input: &str) -> String {
    home_sid_with(&crate::http::UreqHttpClient::new(), input)
}

fn home_sid_with(client: &dyn crate::http::HttpClient, input: &str) -> String {
    let request: serde_json::Value = match serde_json::from_str(input) {
        Ok(value) => value,
        Err(error) => return err(&format!("invalid input: {error}")),
    };
    let session = match session_of(&request) {
        Ok(session) => session,
        Err(error) => return err(&error),
    };
    let prepared = match crate::api::prepare(
        &session,
        &crate::api::CallRequest::new(&crate::api::endpoints::HOME_PAGE, "{}"),
    ) {
        Ok(prepared) => prepared,
        Err(error) => return err(&error),
    };
    let result = crate::api::api_call_prepared(client, &prepared);
    let sid = result
        .data()
        .and_then(|data| data.get("semesterInfoModel").cloned())
        .and_then(|model| model.get("sid").cloned())
        .and_then(|sid| sid.as_i64());
    json!({
        "request": api_request_value(&prepared),
        "result": result.to_value(),
        "sid": match sid {
            Some(sid) => serde_json::Value::from(sid),
            None => serde_json::Value::Null,
        },
    })
    .to_string()
}

/// The shared reader of both API exports: endpoint name, body, session, and the optional pins.
fn api_prepared(input: &str) -> Result<crate::api::PreparedCall, String> {
    let request: serde_json::Value = match serde_json::from_str(input) {
        Ok(value) => value,
        Err(error) => return Err(format!("invalid input: {error}")),
    };
    let name = request
        .get("endpoint")
        .and_then(serde_json::Value::as_str)
        .ok_or("missing endpoint")?;
    let endpoint = crate::api::by_name(name).ok_or_else(|| format!("unknown endpoint {name}"))?;
    let session = session_of(&request)?;

    let params = match request.get("params") {
        Some(serde_json::Value::String(text)) => text.clone(),
        Some(value) => value.to_string(),
        None => String::new(),
    };
    let vars: Vec<(String, String)> = request
        .get("vars")
        .and_then(serde_json::Value::as_object)
        .map(|vars| {
            vars.iter()
                .map(|(key, value)| {
                    let value = match value {
                        serde_json::Value::String(text) => text.clone(),
                        other => other.to_string(),
                    };
                    (key.clone(), value)
                })
                .collect()
        })
        .unwrap_or_default();
    let authorization = request
        .get("authorization")
        .and_then(serde_json::Value::as_str)
        .map(str::to_string);
    let nonce = request
        .get("nonce")
        .and_then(serde_json::Value::as_str)
        .map(str::to_string);
    let time_stamp_ms = request.get("timeStamp").and_then(serde_json::Value::as_u64);
    let debug = request
        .get("debug")
        .and_then(serde_json::Value::as_bool)
        .unwrap_or(false);

    let mut call = crate::api::CallRequest::new(endpoint, &params);
    call.vars = vars
        .iter()
        .map(|(key, value)| (key.as_str(), value.as_str()))
        .collect();
    call.authorization = authorization.as_deref();
    call.nonce = nonce.as_deref();
    call.time_stamp_ms = time_stamp_ms;
    call.debug = debug;
    crate::api::prepare(&session, &call)
}

fn api_request_json(prepared: &crate::api::PreparedCall) -> String {
    api_request_value(prepared).to_string()
}

/// The `session` member of an input document. Every export needs one and none may invent it.
fn session_of(request: &serde_json::Value) -> Result<crate::session::Session, String> {
    let session_text = request.get("session").ok_or("missing session")?.to_string();
    crate::session::Session::from_json(&session_text).map_err(|error| error.to_string())
}

/// One string member, empty when absent. Credentials are read this way rather than refused here:
/// a blank password is the server's answer to give, not a relay error.
fn text_of(request: &serde_json::Value, name: &str) -> String {
    request
        .get(name)
        .and_then(serde_json::Value::as_str)
        .unwrap_or("")
        .to_string()
}

fn api_request_value(prepared: &crate::api::PreparedCall) -> serde_json::Value {
    let headers: Vec<serde_json::Value> = prepared
        .headers
        .pairs()
        .iter()
        .map(|(name, value)| json!({ "name": name, "value": value }))
        .collect();
    let mut out = json!({
        "endpoint": prepared.endpoint.name,
        "method": prepared.endpoint.method.as_str(),
        "url": prepared.url,
        "headers": headers,
        "headerSignPlaintext": prepared.header_sign_plaintext,
        "body": prepared.wire_body,
        "plaintextBody": prepared.plaintext_body,
        "encrypted": prepared.encrypted,
    });
    if let Some(debug) = &prepared.debug {
        out["debug"] = json!({
            "bodyWrapper": prepared.envelopes.body.as_deref().unwrap_or(""),
            "bodyOpens": debug.body,
            "headerWrapper": prepared.envelopes.header.as_str(),
            "headerOpens": debug.header,
        });
    }
    out
}

/// Start a run in the collector engine.
/// Input JSON: {"nowElapsedMillis":..,"nowWallMillis":..,"timeIntervalSeconds"?,"fence"?}.
/// Output JSON: the run snapshot, or {"error":..}. Same implementation as the JNI collectorBegin.
#[no_mangle]
pub extern "C" fn campus_collector_begin(input: *const c_char) -> *mut c_char {
    unsafe {
        match str_of(input) {
            Some(s) => cstr(&crate::collect::begin_json(s)),
            None => cstr(&err("invalid input")),
        }
    }
}

/// Rebuild the live run after a process death from the persisted session.
/// Output JSON: the restored snapshot, or {"error":..}.
#[no_mangle]
pub extern "C" fn campus_collector_restore(input: *const c_char) -> *mut c_char {
    unsafe {
        match str_of(input) {
            Some(s) => cstr(&crate::collect::restore_json(s)),
            None => cstr(&err("invalid input")),
        }
    }
}

/// Judge one fix and return the row it produced.
/// Input JSON: {"nowElapsedMillis","lat","lng","timestampMillis","accuracyMeters"?,
/// "altitudeMeters"?,"satellites","provider","speedMetersPerSecond","isMock"} (GCJ-02).
/// Output JSON: the run snapshot plus appended/rejection/rowType/addedMeters/row.
#[no_mangle]
pub extern "C" fn campus_collector_fix(input: *const c_char) -> *mut c_char {
    unsafe {
        match str_of(input) {
            Some(s) => cstr(&crate::collect::fix_json(s)),
            None => cstr(&err("invalid input")),
        }
    }
}

/// One tick of the run clock; closes a 10-second window when one is due.
/// Input JSON: {"nowElapsedMillis","nowWallMillis","stepsSoFar","timeIntervalSeconds"?}.
#[no_mangle]
pub extern "C" fn campus_collector_tick(input: *const c_char) -> *mut c_char {
    unsafe {
        match str_of(input) {
            Some(s) => cstr(&crate::collect::tick_json(s)),
            None => cstr(&err("invalid input")),
        }
    }
}

/// A screen on/off broadcast: {"screenOff":bool,"nowWallMillis":..}.
#[no_mangle]
pub extern "C" fn campus_collector_screen_state(input: *const c_char) -> *mut c_char {
    unsafe {
        match str_of(input) {
            Some(s) => cstr(&crate::collect::screen_state_json(s)),
            None => cstr(&err("invalid input")),
        }
    }
}

/// Freeze the run clock: {"nowElapsedMillis":..}.
#[no_mangle]
pub extern "C" fn campus_collector_pause(input: *const c_char) -> *mut c_char {
    unsafe {
        match str_of(input) {
            Some(s) => cstr(&crate::collect::pause_json(s)),
            None => cstr(&err("invalid input")),
        }
    }
}

/// Continue a paused run: {"nowElapsedMillis":..}.
#[no_mangle]
pub extern "C" fn campus_collector_resume(input: *const c_char) -> *mut c_char {
    unsafe {
        match str_of(input) {
            Some(s) => cstr(&crate::collect::resume_json(s)),
            None => cstr(&err("invalid input")),
        }
    }
}

/// End the run: {"nowElapsedMillis":..}. Outputs the final snapshot.
#[no_mangle]
pub extern "C" fn campus_collector_finish(input: *const c_char) -> *mut c_char {
    unsafe {
        match str_of(input) {
            Some(s) => cstr(&crate::collect::finish_json(s)),
            None => cstr(&err("invalid input")),
        }
    }
}

// ---------------------------------------------------------------------------------------------
// The data layer (`core/src/data/`): pure data semantics over caller-owned paths.
//
// Every export here takes and returns the same UTF-8 JSON document shape as the rest of this file:
// `str_of` in, `cstr` out, and `{"error":...}` for an input the layer refused before doing any
// work. A document that parsed but produced nothing (a GeoJSON with no drawable feature) is not an
// error: it answers `{"ok":false}`, because "this is not a road network" is an answer.
// ---------------------------------------------------------------------------------------------

/// The school-name digest the `campus-nav` manifest is keyed by.
/// Input JSON: {"name":"某大学（主校区）"}
/// Output JSON: {"normalized":"...","digest":"<64 lowercase hex, or empty>"}
#[no_mangle]
pub extern "C" fn campus_data_school_key(input: *const c_char) -> *mut c_char {
    unsafe {
        match str_of(input) {
            Some(s) => cstr(&school_key_json(s)),
            None => cstr(&err("invalid input")),
        }
    }
}

/// Body of campus_data_school_key.
pub fn school_key_json(input: &str) -> String {
    let request = match parse_str(input) {
        Ok(value) => value,
        Err(message) => return err(&message),
    };
    let name = match request["name"].as_str() {
        Some(name) => name,
        None => return err("missing name"),
    };
    json!({
        "normalized": crate::data::school_key::normalize(name),
        "digest": crate::data::school_key::digest_of(name),
    })
    .to_string()
}

/// Parse the published school → road-network manifest.
/// Input JSON: {"manifest":"<document>"|null}
/// Output JSON: {"entries":[{"digest","label","url"}]}, an empty list for a broken document.
#[no_mangle]
pub extern "C" fn campus_data_school_catalog(input: *const c_char) -> *mut c_char {
    unsafe {
        match str_of(input) {
            Some(s) => cstr(&school_catalog_json(s)),
            None => cstr(&err("invalid input")),
        }
    }
}

/// Body of campus_data_school_catalog.
pub fn school_catalog_json(input: &str) -> String {
    let request = match parse_str(input) {
        Ok(value) => value,
        Err(message) => return err(&message),
    };
    let manifest = request["manifest"].as_str();
    match serde_json::to_value(crate::data::school_roads::Catalog::parse(manifest)) {
        Ok(value) => value.to_string(),
        Err(cause) => err(&format!("catalog: {cause}")),
    }
}

/// One school's road network, out of the GeoJSON `campus-nav` publishes.
/// Input JSON: {"geojson":"<document>","digest":"..","label":"..","url":".."}
/// Output JSON: {"ok":true,"digest","label","sourceUrl","roads":[{name,points,excluded}],
/// "rings":[..],"areas":[{name,points}],"frame":{south,west,north,east}|null}, or {"ok":false}
/// when nothing drawable survives. Points are `[lat, lng]`, GCJ-02.
#[no_mangle]
pub extern "C" fn campus_data_school_roads(input: *const c_char) -> *mut c_char {
    unsafe {
        match str_of(input) {
            Some(s) => cstr(&school_roads_json(s)),
            None => cstr(&err("invalid input")),
        }
    }
}

/// Body of campus_data_school_roads.
pub fn school_roads_json(input: &str) -> String {
    let request = match parse_str(input) {
        Ok(value) => value,
        Err(message) => return err(&message),
    };
    let geojson = match request["geojson"].as_str() {
        Some(text) => text,
        None => return err("missing geojson"),
    };
    let network = crate::data::school_roads::parse(
        geojson,
        request["digest"].as_str().unwrap_or(""),
        request["label"].as_str().unwrap_or(""),
        request["url"].as_str().unwrap_or(""),
    );
    let Some(network) = network else {
        return json!({ "ok": false }).to_string();
    };
    match serde_json::to_value(&network) {
        Ok(mut value) => {
            value["ok"] = json!(true);
            value.to_string()
        }
        Err(cause) => err(&format!("school roads: {cause}")),
    }
}

/// A reverse-geocoding response → the segments `SportRecord.address` is built from.
/// Input JSON: {"source":"amap"|"nominatim","response":{...}|null}
/// Output JSON: {"province":"..","city":"..","district":".."}, where `city` is the stored
/// segment;
/// 高德 contributes all three, Nominatim only the city, and a failed lookup answers `""`.
#[no_mangle]
pub extern "C" fn campus_data_address(input: *const c_char) -> *mut c_char {
    unsafe {
        match str_of(input) {
            Some(s) => cstr(&address_json(s)),
            None => cstr(&err("invalid input")),
        }
    }
}

/// Body of campus_data_address.
pub fn address_json(input: &str) -> String {
    use crate::data::geocode;

    let request = match parse_str(input) {
        Ok(value) => value,
        Err(message) => return err(&message),
    };
    let source = match request["source"].as_str() {
        Some(label) => label,
        None => return err("missing source"),
    };
    let response = request.get("response").filter(|value| !value.is_null());
    match source {
        "amap" => match geocode::amap_parts(response) {
            Some(parts) => json!({
                "province": parts.province,
                "city": parts.city,
                "district": parts.district,
            })
            .to_string(),
            None => json!({ "province": "", "city": "", "district": "" }).to_string(),
        },
        "nominatim" => json!({
            "province": "",
            "city": geocode::nominatim_city(response),
            "district": "",
        })
        .to_string(),
        other => err(&format!("unknown source: {other}")),
    }
}

/// The cache key for a coordinate's reverse-geocoded address.
/// Input JSON: {"lat":22.479294,"lng":113.416801}
/// Output JSON: {"key":"geo-22479-113417"} or {"key":null} for a coordinate the official gate
/// rejects (`lat > 1 && lng > 1`).
#[no_mangle]
pub extern "C" fn campus_data_geocode_key(input: *const c_char) -> *mut c_char {
    unsafe {
        match str_of(input) {
            Some(s) => cstr(&geocode_key_json(s)),
            None => cstr(&err("invalid input")),
        }
    }
}

/// Body of campus_data_geocode_key.
pub fn geocode_key_json(input: &str) -> String {
    let request = match parse_str(input) {
        Ok(value) => value,
        Err(message) => return err(&message),
    };
    let latitude = match number_of(&request, "lat") {
        Ok(value) => value,
        Err(message) => return err(&message),
    };
    let longitude = match number_of(&request, "lng") {
        Ok(value) => value,
        Err(message) => return err(&message),
    };
    json!({ "key": crate::data::geocode::cache_key(latitude, longitude) }).to_string()
}

/// The packet's kilocalories, from the whole-run average pace.
/// Input JSON: {"profileWeightKg":0.0,"male":true,"distanceMeters":6168.0,"durationSeconds":2609}
/// Output JSON: {"kcal":427}. Use campus_data_calorie_segments for the official live path.
#[no_mangle]
pub extern "C" fn campus_data_calorie(input: *const c_char) -> *mut c_char {
    unsafe {
        match str_of(input) {
            Some(s) => cstr(&calorie_json(s)),
            None => cstr(&err("invalid input")),
        }
    }
}

/// Body of campus_data_calorie.
pub fn calorie_json(input: &str) -> String {
    let request = match parse_str(input) {
        Ok(value) => value,
        Err(message) => return err(&message),
    };
    let weight = match number_of(&request, "profileWeightKg") {
        Ok(value) => value,
        Err(message) => return err(&message),
    };
    let male = match boolean_of(&request, "male") {
        Ok(value) => value,
        Err(message) => return err(&message),
    };
    let distance = match number_of(&request, "distanceMeters") {
        Ok(value) => value,
        Err(message) => return err(&message),
    };
    let duration = match seconds_of(&request, "durationSeconds") {
        Ok(value) => value,
        Err(message) => return err(&message),
    };
    json!({ "kcal": crate::data::calorie::calorie(weight, male, distance, duration) }).to_string()
}

/// The official live calorie chain: one MET per whole 10-second window, summed, truncated once.
/// Input JSON: {"distances":[25.0,...],"durationSeconds":100,"profileWeightKg":67.0,"male":true}
/// Here `distances` is `speed_json`'s per-window increments in metres, in running order.
/// Output JSON: {"kcal":16}, or 0 when there is no row at all.
#[no_mangle]
pub extern "C" fn campus_data_calorie_segments(input: *const c_char) -> *mut c_char {
    unsafe {
        match str_of(input) {
            Some(s) => cstr(&calorie_segments_json(s)),
            None => cstr(&err("invalid input")),
        }
    }
}

/// Body of campus_data_calorie_segments.
pub fn calorie_segments_json(input: &str) -> String {
    let request = match parse_str(input) {
        Ok(value) => value,
        Err(message) => return err(&message),
    };
    let rows = match request["distances"].as_array() {
        Some(rows) => rows,
        None => return err("missing distances"),
    };
    let mut distances = Vec::with_capacity(rows.len());
    for row in rows {
        match row.as_f64() {
            Some(distance) => distances.push(distance),
            None => return err("distances must be numbers"),
        }
    }
    let weight = match number_of(&request, "profileWeightKg") {
        Ok(value) => value,
        Err(message) => return err(&message),
    };
    let male = match boolean_of(&request, "male") {
        Ok(value) => value,
        Err(message) => return err(&message),
    };
    let duration = match seconds_of(&request, "durationSeconds") {
        Ok(value) => value,
        Err(message) => return err(&message),
    };
    json!({
        "kcal": crate::data::calorie::calories_by_ten_second_segments(
            &distances,
            duration,
            weight,
            male,
        ),
    })
    .to_string()
}

/// The body weight the arithmetic uses: the profile's, or the official 67 kg / 54 kg fallback.
/// Input JSON: {"profileWeightKg":0.0,"male":false}
/// Output JSON: {"weightKg":54.0}
#[no_mangle]
pub extern "C" fn campus_data_weight(input: *const c_char) -> *mut c_char {
    unsafe {
        match str_of(input) {
            Some(s) => cstr(&weight_json(s)),
            None => cstr(&err("invalid input")),
        }
    }
}

/// Body of campus_data_weight.
pub fn weight_json(input: &str) -> String {
    let request = match parse_str(input) {
        Ok(value) => value,
        Err(message) => return err(&message),
    };
    let weight = match number_of(&request, "profileWeightKg") {
        Ok(value) => value,
        Err(message) => return err(&message),
    };
    let male = match boolean_of(&request, "male") {
        Ok(value) => value,
        Err(message) => return err(&message),
    };
    json!({ "weightKg": crate::data::calorie::weight_of(weight, male) }).to_string()
}

/// The basemap cache's key for a campus frame: the box rounded to three decimals (~100 m).
/// Input JSON: {"frame":{"south":..,"west":..,"north":..,"east":..}}
/// Output JSON: {"key":"campus_22475-113412-22489-113420"}
#[no_mangle]
pub extern "C" fn campus_data_frame_key(input: *const c_char) -> *mut c_char {
    unsafe {
        match str_of(input) {
            Some(s) => cstr(&frame_key_json(s)),
            None => cstr(&err("invalid input")),
        }
    }
}

/// Body of campus_data_frame_key.
pub fn frame_key_json(input: &str) -> String {
    let request = match parse_str(input) {
        Ok(value) => value,
        Err(message) => return err(&message),
    };
    let frame = match frame_of(&request) {
        Ok(frame) => frame,
        Err(message) => return err(&message),
    };
    json!({ "key": crate::data::cache::frame_key(frame) }).to_string()
}

/// Read one cache entry.
/// Input JSON: {"root":"<dir>","policy":"slug"|"digest","maxBytes":409600,"maxEntries":8,
/// "key":"..","ttlSecs"?..,"nowSecs"?..}
/// Output JSON: {"state":"fresh"|"stale"|"missing","text":<string|null>,
/// "dataBase64":<string|null>}, with exactly one of the two value fields filled on a hit, and
/// `dataBase64` carries a value that is not valid UTF-8 instead of calling it missing.
#[no_mangle]
pub extern "C" fn campus_data_cache_read(input: *const c_char) -> *mut c_char {
    unsafe {
        match str_of(input) {
            Some(s) => cstr(&cache_read_json(s)),
            None => cstr(&err("invalid input")),
        }
    }
}

/// Body of campus_data_cache_read.
pub fn cache_read_json(input: &str) -> String {
    use crate::data::cache::EntryState;
    use base64::Engine as _;

    let request = match parse_str(input) {
        Ok(value) => value,
        Err(message) => return err(&message),
    };
    let cache = match cache_of(&request) {
        Ok(cache) => cache,
        Err(message) => return err(&message),
    };
    let key = match request["key"].as_str() {
        Some(key) => key,
        None => return err("missing key"),
    };
    let freshness = match freshness_of(&request) {
        Ok(freshness) => freshness,
        Err(message) => return err(&message),
    };
    match cache.read(key, freshness) {
        Some(bytes) => {
            let mut out = json!({
                "state": EntryState::Fresh.label(),
                "text": serde_json::Value::Null,
                "dataBase64": serde_json::Value::Null,
            });
            match String::from_utf8(bytes) {
                Ok(text) => out["text"] = json!(text),
                Err(cause) => {
                    out["dataBase64"] =
                        json!(base64::engine::general_purpose::STANDARD.encode(cause.into_bytes()))
                }
            }
            out.to_string()
        }
        None => json!({
            "state": cache.entry_state(key, freshness).label(),
            "text": serde_json::Value::Null,
            "dataBase64": serde_json::Value::Null,
        })
        .to_string(),
    }
}

/// Write one cache entry, then evict the oldest beyond `maxEntries`.
/// Input JSON: {"root":..,"policy":..,"maxBytes":..,"maxEntries":..,"key":"..",
/// "text":"<document>"} or {"dataBase64":".."} instead of `text`.
/// Output JSON: {"ok":true}. A key the policy rejects writes nothing and is still `{"ok":true}`.
#[no_mangle]
pub extern "C" fn campus_data_cache_write(input: *const c_char) -> *mut c_char {
    unsafe {
        match str_of(input) {
            Some(s) => cstr(&cache_write_json(s)),
            None => cstr(&err("invalid input")),
        }
    }
}

/// Body of campus_data_cache_write.
pub fn cache_write_json(input: &str) -> String {
    let request = match parse_str(input) {
        Ok(value) => value,
        Err(message) => return err(&message),
    };
    let cache = match cache_of(&request) {
        Ok(cache) => cache,
        Err(message) => return err(&message),
    };
    let key = match request["key"].as_str() {
        Some(key) => key,
        None => return err("missing key"),
    };
    let bytes = match value_of(&request) {
        Ok(bytes) => bytes,
        Err(message) => return err(&message),
    };
    match cache.write(key, &bytes) {
        Ok(()) => json!({ "ok": true }).to_string(),
        Err(cause) => err(&format!("write {}: {cause}", cache.root().display())),
    }
}

/// Whether a cache entry is fresh, stale or missing, without reading its bytes.
/// Input JSON: same as campus_data_cache_read.
/// Output JSON: {"state":"fresh"|"stale"|"missing"}
#[no_mangle]
pub extern "C" fn campus_data_cache_state(input: *const c_char) -> *mut c_char {
    unsafe {
        match str_of(input) {
            Some(s) => cstr(&cache_state_json(s)),
            None => cstr(&err("invalid input")),
        }
    }
}

/// Body of campus_data_cache_state.
pub fn cache_state_json(input: &str) -> String {
    let request = match parse_str(input) {
        Ok(value) => value,
        Err(message) => return err(&message),
    };
    let cache = match cache_of(&request) {
        Ok(cache) => cache,
        Err(message) => return err(&message),
    };
    let key = match request["key"].as_str() {
        Some(key) => key,
        None => return err("missing key"),
    };
    let freshness = match freshness_of(&request) {
        Ok(freshness) => freshness,
        Err(message) => return err(&message),
    };
    json!({ "state": cache.entry_state(key, freshness).label() }).to_string()
}

/// The keys currently on disk, sorted.
/// Input JSON: {"root":..,"policy":..,"maxBytes":..,"maxEntries":..}
/// Output JSON: {"keys":["..",..]}. The `slug` policy drops `_`, so a basemap entry reads back as
/// `campus30250-120113-30263-120129` while the key that wrote it had an underscore.
#[no_mangle]
pub extern "C" fn campus_data_cache_keys(input: *const c_char) -> *mut c_char {
    unsafe {
        match str_of(input) {
            Some(s) => cstr(&cache_keys_json(s)),
            None => cstr(&err("invalid input")),
        }
    }
}

/// Body of campus_data_cache_keys.
pub fn cache_keys_json(input: &str) -> String {
    let request = match parse_str(input) {
        Ok(value) => value,
        Err(message) => return err(&message),
    };
    let cache = match cache_of(&request) {
        Ok(cache) => cache,
        Err(message) => return err(&message),
    };
    json!({ "keys": cache.keys() }).to_string()
}

/// Remove one cache entry. Removing what is not there is `{"ok":true}`.
/// Input JSON: {"root":..,"policy":..,"maxBytes":..,"maxEntries":..,"key":".."}
/// Output JSON: {"ok":true}
#[no_mangle]
pub extern "C" fn campus_data_cache_delete(input: *const c_char) -> *mut c_char {
    unsafe {
        match str_of(input) {
            Some(s) => cstr(&cache_delete_json(s)),
            None => cstr(&err("invalid input")),
        }
    }
}

/// Body of campus_data_cache_delete.
pub fn cache_delete_json(input: &str) -> String {
    let request = match parse_str(input) {
        Ok(value) => value,
        Err(message) => return err(&message),
    };
    let cache = match cache_of(&request) {
        Ok(cache) => cache,
        Err(message) => return err(&message),
    };
    let key = match request["key"].as_str() {
        Some(key) => key,
        None => return err("missing key"),
    };
    match cache.delete(key) {
        Ok(()) => json!({ "ok": true }).to_string(),
        Err(cause) => err(&format!("delete {}: {cause}", cache.root().display())),
    }
}

/// Parse a request body; a body that is not JSON is the error sentence.
fn parse_str(input: &str) -> Result<serde_json::Value, String> {
    serde_json::from_str(input).map_err(|cause| format!("invalid input: {cause}"))
}

fn number_of(request: &serde_json::Value, key: &str) -> Result<f64, String> {
    match request[key].as_f64() {
        Some(value) => Ok(value),
        None => Err(format!("missing {key}")),
    }
}

/// `true`/`false`, required: a missing sex flag would silently select the 54 kg fallback.
fn boolean_of(request: &serde_json::Value, key: &str) -> Result<bool, String> {
    match request[key].as_bool() {
        Some(value) => Ok(value),
        None => Err(format!("missing {key}")),
    }
}

/// A whole number of seconds. JSON has one number type, so `100` and `100.0` both arrive here and
/// both answer `100`.
fn seconds_of(request: &serde_json::Value, key: &str) -> Result<u64, String> {
    let value = number_of(request, key)?;
    if !value.is_finite() || value < 0.0 {
        return Err(format!("{key} must be a non-negative number"));
    }
    Ok(value.trunc() as u64)
}

fn frame_of(request: &serde_json::Value) -> Result<crate::data::Frame, String> {
    let frame = &request["frame"];
    Ok(crate::data::Frame {
        south: number_of(frame, "south")?,
        west: number_of(frame, "west")?,
        north: number_of(frame, "north")?,
        east: number_of(frame, "east")?,
    })
}

/// `{"root","policy","maxBytes","maxEntries"}` → a cache, or the sentence explaining what is
/// missing.
///
/// The bounds are required rather than defaulted: the client keeps them per cache (400 KiB and 8
/// campuses for the basemap, 512 KiB and 16 schools for the road network), and one cache's bound
/// silently applied to another is worse than a refused call.
fn cache_of(request: &serde_json::Value) -> Result<crate::data::cache::FileCache, String> {
    use crate::data::cache::{FileCache, KeyPolicy};

    let root = match request["root"].as_str() {
        Some(root) if !root.is_empty() => root,
        _ => return Err("missing root".to_string()),
    };
    let policy = match request["policy"].as_str() {
        Some(label) => match KeyPolicy::parse(label) {
            Some(policy) => policy,
            None => return Err(format!("unknown policy: {label}")),
        },
        None => return Err("missing policy".to_string()),
    };
    let max_bytes = request["maxBytes"].as_u64().ok_or("missing maxBytes")?;
    let max_entries = request["maxEntries"].as_u64().ok_or("missing maxEntries")?;
    let max_entries = usize::try_from(max_entries).map_err(|_| "maxEntries is too large")?;
    Ok(FileCache::new(root, max_bytes, max_entries, policy))
}

/// `ttlSecs` and `nowSecs` travel together or not at all.
///
/// A TTL without a clock cannot be judged, and nothing in this crate reads a platform clock, so the
/// caller supplies both. No `ttlSecs` means "believe the entry forever", which is what the basemap
/// and the road network do today.
fn freshness_of(
    request: &serde_json::Value,
) -> Result<Option<crate::data::cache::Freshness>, String> {
    let Some(ttl_secs) = request["ttlSecs"].as_u64() else {
        return Ok(None);
    };
    match request["nowSecs"].as_u64() {
        Some(now_secs) => Ok(Some(crate::data::cache::Freshness { ttl_secs, now_secs })),
        None => Err("missing nowSecs: a ttl needs the caller's clock".to_string()),
    }
}

/// The value a cache write stores: `text` as UTF-8, or `dataBase64` when the caller has bytes.
fn value_of(request: &serde_json::Value) -> Result<Vec<u8>, String> {
    use base64::Engine as _;

    if let Some(text) = request["text"].as_str() {
        return Ok(text.as_bytes().to_vec());
    }
    if let Some(encoded) = request["dataBase64"].as_str() {
        return base64::engine::general_purpose::STANDARD
            .decode(encoded)
            .map_err(|cause| format!("dataBase64: {cause}"));
    }
    Err("missing text or dataBase64".to_string())
}

fn parse(p: *const c_char) -> Option<serde_json::Value> {
    let s = str_of(p)?;
    serde_json::from_str(s).ok()
}

fn str_of(p: *const c_char) -> Option<&'static str> {
    if p.is_null() {
        return None;
    }
    unsafe { CStr::from_ptr(p) }.to_str().ok()
}

fn cstr(s: &str) -> *mut c_char {
    CString::new(s).unwrap().into_raw()
}

fn err(msg: &str) -> String {
    json!({ "error": msg }).to_string()
}

// ---------------------------------------------------------------------------------------------
// The source layer (`core/src/source/`): third-party HTTP.
//
// Unlike `campus_data_*`, these functions **send a request**. They take the same JSON-in /
// JSON-out shape and the same `{"error":...}` for a refused input, but a transport failure is a
// normal answer, not an error object: `{"ok":false,"failure":"..."}`. That split matters to the
// caller — "the input was wrong" is a bug in the app, "the CDN timed out" is a Tuesday.
//
// Every entry point builds its own `UreqHttpClient`; there is no global client and no connection
// pool shared across calls. `ureq` pools per `Agent` and this crate has no long-lived one, so a
// call costs a fresh TLS handshake. That is the same shape the Kotlin layer had (one client per
// budget) and it keeps this layer free of process-wide state, which is what makes it testable.
// ---------------------------------------------------------------------------------------------

/// One 高德 reverse-geocode request.
/// Input JSON: {"lat":22.479294,"lng":113.416801,"key":"..","timeoutMillis":4000?}
/// Output JSON: {"ok":true,"city":"中山市"} — `city` is `""` when 高德 could not name the
/// place — or {"ok":false,"failure":".."} when the request did not arrive.
///
/// **One request, no fallback.** The order (高德 then Nominatim), the shared four-second
/// deadline and Nominatim's one-per-second gate are the caller's; see
/// `core/src/source/geocode.rs` for why each of them needs state an FFI call cannot hold.
#[no_mangle]
pub extern "C" fn campus_source_amap(input: *const c_char) -> *mut c_char {
    unsafe {
        match str_of(input) {
            Some(s) => cstr(&source_amap_json(s)),
            None => cstr(&err("invalid input")),
        }
    }
}

/// Body of campus_source_amap.
pub fn source_amap_json(input: &str) -> String {
    let request = match parse_str(input) {
        Ok(value) => value,
        Err(message) => return err(&message),
    };
    let latitude = match number_of(&request, "lat") {
        Ok(value) => value,
        Err(message) => return err(&message),
    };
    let longitude = match number_of(&request, "lng") {
        Ok(value) => value,
        Err(message) => return err(&message),
    };
    let key = match request["key"].as_str() {
        Some(key) if !key.trim().is_empty() => key,
        _ => return err("missing key"),
    };
    let budget = millis_or(&request, "timeoutMillis", 4_000);
    let client = crate::http::UreqHttpClient::new();
    match crate::source::geocode::amap_reverse(&client, key, latitude, longitude, budget) {
        Ok(city) => json!({ "ok": true, "city": city }).to_string(),
        Err(failure) => json!({ "ok": false, "failure": failure.to_string() }).to_string(),
    }
}

/// One Nominatim reverse-geocode request.
/// Input JSON: {"lat":22.479294,"lng":113.416801,"timeoutMillis":4000?}
/// Output JSON: {"ok":true,"city":"中山市"} — `city` is `""` when Nominatim could not name
/// the place — or {"ok":false,"failure":".."} when the request did not arrive.
///
/// The caller owns the one-per-second gate; this function sends when called.
#[no_mangle]
pub extern "C" fn campus_source_nominatim(input: *const c_char) -> *mut c_char {
    unsafe {
        match str_of(input) {
            Some(s) => cstr(&source_nominatim_json(s)),
            None => cstr(&err("invalid input")),
        }
    }
}

/// Body of campus_source_nominatim.
pub fn source_nominatim_json(input: &str) -> String {
    let request = match parse_str(input) {
        Ok(value) => value,
        Err(message) => return err(&message),
    };
    let latitude = match number_of(&request, "lat") {
        Ok(value) => value,
        Err(message) => return err(&message),
    };
    let longitude = match number_of(&request, "lng") {
        Ok(value) => value,
        Err(message) => return err(&message),
    };
    let budget = millis_or(&request, "timeoutMillis", 4_000);
    let client = crate::http::UreqHttpClient::new();
    match crate::source::geocode::nominatim_reverse(&client, latitude, longitude, budget) {
        Ok(city) => json!({ "ok": true, "city": city }).to_string(),
        Err(failure) => json!({ "ok": false, "failure": failure.to_string() }).to_string(),
    }
}
/// The `campus-nav` manifest.
/// Input JSON: {"url":".."?,"timeoutMillis":45000?}
/// Output JSON: {"ok":true,"entries":[{"digest","label","url"}]} on a publish with at least one
/// school; {"ok":false,"reason":"empty"|"unreachable","failure":".."} otherwise.
///
/// `empty` and `unreachable` are different on purpose: the first is a broken publish, the second is
/// one bad launch. Both leave the caller retrying, but a screen says different things.
#[no_mangle]
pub extern "C" fn campus_source_catalog(input: *const c_char) -> *mut c_char {
    unsafe {
        match str_of(input) {
            Some(s) => cstr(&source_catalog_json(s)),
            None => cstr(&err("invalid input")),
        }
    }
}

/// Body of campus_source_catalog.
pub fn source_catalog_json(input: &str) -> String {
    let request = match parse_str(input) {
        Ok(value) => value,
        Err(message) => return err(&message),
    };
    let url = request["url"]
        .as_str()
        .unwrap_or(crate::source::cdn::MANIFEST_URL);
    let budget = millis_or(&request, "timeoutMillis", 45_000);
    let client = crate::http::UreqHttpClient::new();
    match crate::source::cdn::fetch_catalog(&client, url, budget) {
        crate::source::cdn::CatalogFetch::Published(catalog) => match serde_json::to_value(&catalog) {
            Ok(mut value) => {
                value["ok"] = json!(true);
                value.to_string()
            }
            Err(cause) => err(&format!("catalog: {cause}")),
        },
        crate::source::cdn::CatalogFetch::EmptyPublish => {
            json!({ "ok": false, "reason": "empty" }).to_string()
        }
        crate::source::cdn::CatalogFetch::Unreachable(failure) => json!({
            "ok": false,
            "reason": "unreachable",
            "failure": failure.to_string(),
        })
        .to_string(),
    }
}

/// One school's GeoJSON, downloaded as text.
/// Input JSON: {"url":"..","timeoutMillis":45000?}
/// Output JSON: {"ok":true,"geojson":"<document>"} or {"ok":false,"failure":".."}.
///
/// The text goes back verbatim; parsing it is `campus_data_school_roads`, a separate call. Keeping
/// them apart means a caller can cache the document without parsing it twice.
#[no_mangle]
pub extern "C" fn campus_source_geojson(input: *const c_char) -> *mut c_char {
    unsafe {
        match str_of(input) {
            Some(s) => cstr(&source_geojson_json(s)),
            None => cstr(&err("invalid input")),
        }
    }
}

/// Body of campus_source_geojson.
pub fn source_geojson_json(input: &str) -> String {
    let request = match parse_str(input) {
        Ok(value) => value,
        Err(message) => return err(&message),
    };
    let url = match request["url"].as_str() {
        Some(url) if !url.is_empty() => url,
        _ => return err("missing url"),
    };
    let budget = millis_or(&request, "timeoutMillis", 45_000);
    let client = crate::http::UreqHttpClient::new();
    match crate::source::cdn::fetch_geojson(&client, url, budget) {
        Ok(text) => json!({ "ok": true, "geojson": text }).to_string(),
        Err(failure) => json!({ "ok": false, "failure": failure.to_string() }).to_string(),
    }
}

/// A `timeoutMillis` field, or the given default when it is absent, zero or not a number.
fn millis_or(request: &serde_json::Value, key: &str, default_millis: u64) -> std::time::Duration {
    match request[key].as_u64() {
        Some(millis) if millis > 0 => std::time::Duration::from_millis(millis),
        _ => std::time::Duration::from_millis(default_millis),
    }
}

// ---------------------------------------------------------------------------------------------
// The entity layer (`core/src/entity.rs`): what an answered `data` member *is*.
//
// Pure functions over text the caller already has -- nothing here sends a request or reads a file,
// so every one of them is a `cargo test` assertion rather than a device check.
// ---------------------------------------------------------------------------------------------

/// Read an answered call's `data` member as the shape an endpoint's contract says it has.
///
/// Input JSON: `{"endpoint":"records","shape":"rows"|"object"|"any","data":"<compact JSON>"}`.
/// `data` is `ApiResult::data_json`'s text; an absent member is `null` or the key left out, which
/// is not the same as `"[]"`.
///
/// Output JSON: `{"ok":true,"kind":"object"|"array"|"scalar"|"absent","rows":[...],"rowCount":N}`
/// -- `rows` is present for the two shapes that carry rows, wherever the document keeps them
/// (`data` itself, or `list`/`records` inside it). A contract mismatch is `{"ok":false,"error":".."}`,
/// and malformed input is `{"error":".."}`.
///
/// The distinction this preserves is the one the client's `EntityCodec` exists for: an empty answer
/// (`"[]"`) is a success with no rows, and a wrong-shaped answer is an error. Collapsing them is how
/// "the student ran nothing" gets reported for "the contract changed".
#[no_mangle]
pub extern "C" fn campus_entity_decode(input: *const c_char) -> *mut c_char {
    match str_of(input) {
        Some(s) => cstr(&entity_decode_json(s)),
        None => cstr(&err("invalid input")),
    }
}

/// Body of [`campus_entity_decode`].
pub fn entity_decode_json(input: &str) -> String {
    let request: serde_json::Value = match serde_json::from_str(input) {
        Ok(value) => value,
        Err(error) => return err(&format!("invalid input: {error}")),
    };
    let endpoint = match request.get("endpoint").and_then(serde_json::Value::as_str) {
        Some(endpoint) if !endpoint.is_empty() => endpoint,
        _ => return err("missing endpoint"),
    };
    let shape = match request.get("shape").and_then(serde_json::Value::as_str) {
        None | Some("any") => crate::entity::Shape::Any,
        Some("object") => crate::entity::Shape::Object,
        Some("rows") => crate::entity::Shape::Rows,
        Some(other) => return err(&format!("unknown shape: {other}")),
    };
    let data = request
        .get("data")
        .and_then(serde_json::Value::as_str)
        .filter(|text| !text.is_empty());
    match crate::entity::decode(endpoint, shape, data) {
        Ok(container) => {
            let mut out = json!({
                "ok": true,
                "kind": container.kind(),
            });
            if let Some(rows) = container.rows() {
                out["rows"] = serde_json::Value::Array(rows.to_vec());
                out["rowCount"] = json!(rows.len());
            }
            out.to_string()
        }
        Err(error) => json!({ "ok": false, "error": error.to_string() }).to_string(),
    }
}

/// The session document a gateway call signs with, built by the struct that reads it.
///
/// Input JSON: `{"uid":123,"token":"..","unid":9617,"sid":0,"account":"..","server":null,
/// "device":["deviceName","osVersion","appVersion","deviceId","cpuModel","logicPixel",
/// "physicPixel","appInstallTime","appUpdateTime"]}`.
///
/// `device` is the nine values of `DEVICE_FIELDS`, positionally. A caller that already holds a
/// `DeviceProfile` can send the object form instead (`"device":{..}`), which is what `campus_login`
/// takes.
///
/// Output JSON: the `Session` document (`{"uid","token","unid","sid","account","device":{..}}`,
/// plus `"server"` when there is an override), or `{"error":".."}`.
///
/// **Why this exists.** `CoreGateway` in the client spelled this document out field by field in
/// Kotlin -- a hand-copied mirror of `session.rs` kept in step by nothing but care. A field added
/// here was silently dropped there, and the failure mode was a header the server binds nothing to.
/// Now the shape is the struct's, and the client passes values.
#[no_mangle]
pub extern "C" fn campus_session_document(input: *const c_char) -> *mut c_char {
    match str_of(input) {
        Some(s) => cstr(&session_document_json(s)),
        None => cstr(&err("invalid input")),
    }
}

/// Body of [`campus_session_document`].
pub fn session_document_json(input: &str) -> String {
    let request: serde_json::Value = match serde_json::from_str(input) {
        Ok(value) => value,
        Err(error) => return err(&format!("invalid input: {error}")),
    };
    let device = match request.get("device") {
        Some(serde_json::Value::Array(values)) => {
            let values: Vec<String> = values
                .iter()
                .map(|value| match value.as_str() {
                    Some(text) => text.to_string(),
                    None => value.to_string(),
                })
                .collect();
            match crate::session::DeviceProfile::from_values(&values) {
                Ok(device) => device,
                Err(error) => return err(&error.to_string()),
            }
        }
        // The object form: the same nine camelCase keys `DeviceProfile` serialises.
        Some(object @ serde_json::Value::Object(_)) => {
            match serde_json::from_value::<crate::session::DeviceProfile>(object.clone()) {
                Ok(device) => device,
                Err(error) => return err(&format!("device: {error}")),
            }
        }
        _ => return err("missing device"),
    };
    let session = crate::session::Session::logged_in(
        int_or(&request, "uid", -1),
        request
            .get("token")
            .and_then(serde_json::Value::as_str)
            .unwrap_or(""),
        int_or(&request, "unid", 0),
        int_or(&request, "sid", 0),
        request
            .get("account")
            .and_then(serde_json::Value::as_str)
            .unwrap_or(""),
        request.get("server").and_then(serde_json::Value::as_str),
        device,
    );
    match session.to_json() {
        Ok(text) => text,
        Err(error) => err(&error.to_string()),
    }
}

/// An `i32` member, or `default` when it is absent or not a number.
fn int_or(request: &serde_json::Value, key: &str, default: i32) -> i32 {
    request
        .get(key)
        .and_then(serde_json::Value::as_i64)
        .map(|value| value as i32)
        .unwrap_or(default)
}

// ---------------------------------------------------------------------------------------------
// The checkpoint tracker (`core/src/session/checkpoints.rs`), through its C entry point.
//
// One export with an `op`, rather than four: the tracker is stateful, so a caller has to keep the
// same handle across calls anyway, and four functions would be four copies of the same input
// parsing. `begin` / `update` / `next` / `rebuild` / `reset` are the whole surface the client uses.
// ---------------------------------------------------------------------------------------------

/// The live run's checkpoint progress: which points are passed, and which one is next.
///
/// Input JSON: `{"op":"begin","points":[{"id":1,"name":"..","lat":22.4,"lng":113.4,"radius":25?,
/// "fixed":true?}],"radius":25?,"sequential":false?,"state":[<the same point plus "passed" and
/// "distance">]?}`.
///
/// - `begin` — a tracker over `points`. `state` replays a saved run: pass flags and measured
///   distances are restored by `id`, so a process death does not un-pass what was already reached.
/// - `update` — judge `{"lat","lng"}` against every point; answers the ones that just passed and
///   the new `next`.
/// - `next` — the point the runner is working towards, under the run's rule.
/// - `rebuild` — a tracker over new `points` whose pass flags move by `id`.
/// - `reset` — clear every flag and distance.
///
/// Output JSON: `{"ok":true,"points":[...],"passed":N,"total":N,"next":<point>|null,
/// "newlyPassed":[...]}` for `begin`/`update`/`rebuild`/`reset`, and `{"ok":true,"next":..}` for
/// `next`. A refused input is `{"error":".."}`.
///
/// **Why this is a handle and not a value.** The tracker's state is the run's state; rebuilding it
/// from a document on every fix would make "a checkpoint never un-passes" a property of the caller
/// instead of the code. The caller keeps the tracker in the document it already persists
/// (`state` above) and hands it back on `begin`.
#[no_mangle]
pub extern "C" fn campus_checkpoints(input: *const c_char) -> *mut c_char {
    match str_of(input) {
        Some(s) => cstr(&checkpoints_json(s)),
        None => cstr(&err("invalid input")),
    }
}

/// Body of [`campus_checkpoints`].
pub fn checkpoints_json(input: &str) -> String {
    let request: serde_json::Value = match serde_json::from_str(input) {
        Ok(value) => value,
        Err(error) => return err(&format!("invalid input: {error}")),
    };
    let op = match request.get("op").and_then(serde_json::Value::as_str) {
        Some(op) => op,
        None => return err("missing op"),
    };
    let radius = request
        .get("radius")
        .and_then(serde_json::Value::as_f64)
        .filter(|value| *value > 0.0)
        .unwrap_or(crate::session::checkpoints::CHECKPOINT_RADIUS_METERS);
    let sequential = request
        .get("sequential")
        .and_then(serde_json::Value::as_bool)
        .unwrap_or(false);

    // `next` only reads the state the caller persisted; every other op moves it.
    if op == "next" {
        let states = match states_of(&request, "state") {
            Ok(states) => states,
            Err(message) => return err(&message),
        };
        let tracker = tracker_from(&states, radius, sequential);
        return json!({ "ok": true, "next": next_value(tracker.next()) }).to_string();
    }

    let mut tracker = match op {
        "begin" => {
            // The server's points, with the caller's saved flags replayed over them by `id`.
            let points = match states_of(&request, "points") {
                Ok(points) => points,
                Err(message) => return err(&message),
            };
            let mut tracker = tracker_from(&points, radius, sequential);
            // Replay a saved run: pass flags and distances move by `id`, which is how a zone
            // reload keeps them and how a restored session gets them back.
            if let Ok(saved) = states_of(&request, "state") {
                for state in saved {
                    tracker.restore(state.id, state.passed, state.distance_meters);
                }
            }
            tracker
        }
        "rebuild" => {
            let points = match states_of(&request, "points") {
                Ok(points) => points,
                Err(message) => return err(&message),
            };
            let previous = match states_of(&request, "state") {
                Ok(states) => tracker_from(&states, radius, sequential),
                Err(_) => crate::session::checkpoints::CheckpointTracker::empty(sequential),
            };
            previous.rebuilt(&points)
        }
        "update" => {
            let states = match states_of(&request, "state") {
                Ok(states) => states,
                Err(message) => return err(&message),
            };
            let mut tracker = tracker_from(&states, radius, sequential);
            let fix = match request.get("fix") {
                Some(fix) => match lat_lng_of(fix) {
                    Ok(point) => point,
                    Err(message) => return err(&format!("fix: {message}")),
                },
                None => return err("missing fix"),
            };
            let answer = tracker.update(fix);
            return json!({
                "ok": true,
                "points": points_value(tracker.all()),
                "passed": tracker.passed_count(),
                "total": tracker.total(),
                "next": next_value(answer.next),
                "newlyPassed": points_value(&answer.newly_passed),
            })
            .to_string();
        }
        "reset" => {
            let states = match states_of(&request, "state") {
                Ok(states) => states,
                Err(message) => return err(&message),
            };
            let mut tracker = tracker_from(&states, radius, sequential);
            tracker.reset();
            tracker
        }
        other => return err(&format!("unknown op: {other}")),
    };
    json!({
        "ok": true,
        "points": points_value(tracker.all()),
        "passed": tracker.passed_count(),
        "total": tracker.total(),
        "next": next_value(tracker.next()),
    })
    .to_string()
}

/// A tracker built from already-parsed states, keeping their pass flags.
///
/// `states_of` reads `passed` and `distance` off the same rows, so a tracker rebuilt from the
/// caller's persisted document starts where the run actually was — the property the client's
/// `CheckpointTracker` had, and the reason this export takes `state` on every op that judges.
fn tracker_from(
    states: &[crate::session::checkpoints::CheckpointState],
    radius: f64,
    sequential: bool,
) -> crate::session::checkpoints::CheckpointTracker {
    let mut tracker = crate::session::checkpoints::CheckpointTracker::empty(sequential);
    for state in states {
        tracker.push(state.clone(), radius);
    }
    tracker
}

/// A point out of a row that carries `lat`/`lng`.
///
/// The client's `GeoPoint` writes `latitude`/`longitude`; these documents use the short names
/// because that is what the run's own state uses (`RunSessionState` and the zone parser both say
/// `lat`/`lng`). Both spellings are accepted, so a caller can hand back what `points` answered.
fn lat_lng_of(row: &serde_json::Value) -> Result<crate::report::GeoPoint, String> {
    let latitude = row
        .get("lat")
        .or_else(|| row.get("latitude"))
        .and_then(serde_json::Value::as_f64);
    let longitude = row
        .get("lng")
        .or_else(|| row.get("longitude"))
        .and_then(serde_json::Value::as_f64);
    match (latitude, longitude) {
        (Some(latitude), Some(longitude)) => Ok(crate::report::GeoPoint {
            latitude,
            longitude,
        }),
        _ => Err("missing lat/lng".to_string()),
    }
}

/// `(id, passed, distance)` out of a saved `state` member: what a `begin` replays.
fn states_of(
    request: &serde_json::Value,
    member: &str,
) -> Result<Vec<crate::session::checkpoints::CheckpointState>, String> {
    let array = match request.get(member) {
        Some(serde_json::Value::Array(rows)) => rows,
        _ => return Err(format!("missing {member}")),
    };
    let mut out = Vec::with_capacity(array.len());
    for row in array {
        let point = match lat_lng_of(row) {
            Ok(point) => point,
            Err(message) => return Err(format!("state: {message}")),
        };
        out.push(crate::session::checkpoints::CheckpointState {
            id: row.get("id").and_then(serde_json::Value::as_i64).unwrap_or(0) as i32,
            name: row
                .get("name")
                .and_then(serde_json::Value::as_str)
                .unwrap_or("")
                .to_string(),
            point,
            radius_meters: row
                .get("radius")
                .and_then(serde_json::Value::as_f64)
                .filter(|value| *value > 0.0)
                .unwrap_or(crate::session::checkpoints::CHECKPOINT_RADIUS_METERS),
            is_fixed: row
                .get("fixed")
                .and_then(serde_json::Value::as_bool)
                .unwrap_or(false),
            passed: row
                .get("passed")
                .and_then(serde_json::Value::as_bool)
                .unwrap_or(false),
            distance_meters: row
                .get("distance")
                .and_then(serde_json::Value::as_f64)
                .unwrap_or(f64::NAN),
            order: row.get("order").and_then(serde_json::Value::as_i64).unwrap_or(0) as i32,
        });
    }
    Ok(out)
}

/// The client's `CheckpointState` shape, including the two fields `state` carries back.
fn points_value(states: &[crate::session::checkpoints::CheckpointState]) -> serde_json::Value {
    serde_json::Value::Array(
        states
            .iter()
            .map(|state| {
                json!({
                    "id": state.id,
                    "name": state.name,
                    "lat": state.point.latitude,
                    "lng": state.point.longitude,
                    "radius": state.radius_meters,
                    "fixed": state.is_fixed,
                    "passed": state.passed,
                    // A point never measured has no distance; `null` says so, where `NaN` is not
                    // JSON and `0.0` would claim the runner is standing on it.
                    "distance": if state.distance_meters.is_finite() {
                        serde_json::Value::from(state.distance_meters)
                    } else {
                        serde_json::Value::Null
                    },
                    "order": state.order,
                })
            })
            .collect(),
    )
}

/// `next` as the client reads it, or JSON `null` when every point is passed.
fn next_value(state: Option<crate::session::checkpoints::CheckpointState>) -> serde_json::Value {
    match state {
        Some(state) => points_value(&[state])
            .as_array()
            .and_then(|rows| rows.first().cloned())
            .unwrap_or(serde_json::Value::Null),
        None => serde_json::Value::Null,
    }
}
