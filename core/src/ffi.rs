//! FFI entry points — plain C interface for Android JNI, iOS, and OpenHarmony.
//!
//! Every function takes and returns UTF-8 JSON strings allocated by this
//! library. Callers must free returned strings with campus_free().

#![allow(unused_unsafe)]
use serde_json::json;
use std::ffi::{c_char, CStr, CString};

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
///              "checkpoints":[[lat,lon],...],"polygon":[[lat,lon],...],
///              "pathWaypoints":[[lat,lon],...]}
/// Output JSON: {"samples":[TrackSample,...]} in the official allLocJson row shape, or
/// {"error":..} when the plan cannot produce a track. Same generator as the JNI genRunTrack.
#[no_mangle]
pub extern "C" fn campus_gen_track(input: *const c_char) -> *mut c_char {
    unsafe {
        match str_of(input) {
            Some(s) => cstr(&crate::track::legacy_json(s)),
            None => cstr(&err("invalid input")),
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
/// from, and it is the profile the server binds the token to, so it must be the one
/// `runner/state/device.json` holds rather than a fresh one.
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

#[cfg(test)]
mod api_ffi_tests {
    use super::*;

    fn session_value() -> serde_json::Value {
        let session = crate::session::Session {
            uid: 12345,
            token: "abc123def456".to_string(),
            unid: 9617,
            sid: 9617,
            account: "13800000000".to_string(),
            server: None,
            device: crate::session::DeviceProfile::reference(
                "0123456789abcdef0123456789abcdef",
                1_793_000_000_000,
            ),
        };
        serde_json::from_str(&session.to_json().expect("session json")).expect("session")
    }

    fn build(request: serde_json::Value) -> serde_json::Value {
        serde_json::from_str(&build_api_request_json(&request.to_string())).expect("json")
    }

    #[test]
    fn a_records_request_carries_the_header_block_and_an_envelope() {
        let out = build(serde_json::json!({
            "endpoint": "records",
            "params": "{\"pageNum\":1,\"pageSize\":20,\"sid\":9617,\"type\":1}",
            "session": session_value(),
            "nonce": "00000000-0000-4000-8000-000000000000",
            "timeStamp": 1_793_000_000_000u64,
        }));
        assert_eq!(out["endpoint"], json!("records"));
        assert_eq!(out["method"], json!("POST"));
        assert_eq!(
            out["url"],
            json!("https://run.gxapp.iydsj.com/api/v70230/runnings/records")
        );
        assert_eq!(out["encrypted"], json!(true));
        let headers = out["headers"].as_array().expect("headers");
        assert_eq!(headers.len(), 24);
        assert_eq!(headers[23]["name"], json!("headerSign"));
        // A string `params` is used verbatim, so the body keeps the caller's member order.
        assert_eq!(
            out["plaintextBody"],
            json!("{\"pageNum\":1,\"pageSize\":20,\"sid\":9617,\"type\":1}")
        );
        let wire: serde_json::Value =
            serde_json::from_str(out["body"].as_str().expect("wire body")).expect("envelope");
        assert_eq!(wire["p"], json!("101"));
        assert_eq!(wire["t"], json!("0"));
    }

    #[test]
    fn a_query_placeholder_comes_from_the_session() {
        let out = build(serde_json::json!({
            "endpoint": "zonelist",
            "session": session_value(),
        }));
        assert_eq!(out["method"], json!("GET"));
        assert_eq!(
            out["url"],
            json!("https://run.gxapp.iydsj.com/api/v61101/campus/zonelist?unid=9617")
        );
        assert!(out["body"].is_null());
    }

    #[test]
    fn an_unknown_endpoint_is_named_in_the_error() {
        let out = build(serde_json::json!({ "endpoint": "nope", "session": session_value() }));
        assert_eq!(out["error"], json!("unknown endpoint nope"));
    }

    #[test]
    fn a_request_without_a_session_is_refused_before_any_socket() {
        let out: serde_json::Value =
            serde_json::from_str(&api_call_json(r#"{"endpoint":"records"}"#)).expect("json");
        assert_eq!(out["error"], json!("missing session"));
    }

    #[test]
    fn malformed_input_is_rejected() {
        for input in ["", "not json", "[]"] {
            let out: serde_json::Value = serde_json::from_str(&build_api_request_json(input))
                .unwrap_or_else(|_| json!({ "error": "not json" }));
            assert!(out["error"].is_string(), "{input}");
        }
    }

    /// A client that answers with a fixed body instead of a socket.
    struct FixedClient(String);

    impl crate::http::HttpClient for FixedClient {
        fn execute(
            &self,
            _request: &crate::http::HttpRequest,
        ) -> Result<crate::http::HttpResponse, crate::http::HttpError> {
            Ok(crate::http::HttpResponse {
                status: 200,
                headers: Vec::new(),
                body: self.0.clone().into_bytes(),
            })
        }
    }

    #[test]
    fn the_traced_call_echoes_the_request_it_sent() {
        let input = serde_json::json!({
            "endpoint": "records",
            "params": "{\"pageNum\":1,\"pageSize\":20,\"sid\":9617,\"type\":1}",
            "session": session_value(),
        })
        .to_string();
        let client = FixedClient(r#"{"error":10000,"message":"成功","data":[]}"#.to_string());
        let out: serde_json::Value =
            serde_json::from_str(&api_call_traced_with(&client, &input)).expect("json");

        assert_eq!(out["request"]["endpoint"], json!("records"));
        assert_eq!(out["request"]["method"], json!("POST"));
        assert_eq!(
            out["request"]["headers"].as_array().expect("headers").len(),
            24
        );
        assert_eq!(
            out["request"]["plaintextBody"],
            json!("{\"pageNum\":1,\"pageSize\":20,\"sid\":9617,\"type\":1}")
        );
        let wire: serde_json::Value =
            serde_json::from_str(out["request"]["body"].as_str().expect("body")).expect("envelope");
        assert_eq!(wire["p"], json!("101"));
        assert_eq!(out["result"]["ok"], json!(true));
        assert_eq!(out["result"]["dataJson"], json!("[]"));
    }

    #[test]
    fn the_traced_call_refuses_an_unknown_endpoint_before_it_sends() {
        let out: serde_json::Value =
            serde_json::from_str(&api_call_traced_json(r#"{"endpoint":"nope","session":{}}"#))
                .expect("json");
        assert_eq!(out["error"], json!("unknown endpoint nope"));
    }

    #[test]
    fn a_debug_build_hands_back_both_wrappers() {
        let out = build(serde_json::json!({
            "endpoint": "records",
            "params": "{\"pageNum\":1,\"pageSize\":20,\"sid\":9617,\"type\":1}",
            "session": session_value(),
            "debug": true,
        }));
        assert_eq!(out["debug"]["bodyOpens"], json!(true));
        assert_eq!(out["debug"]["headerOpens"], json!(true));
        let wrapper: serde_json::Value =
            serde_json::from_str(out["debug"]["bodyWrapper"].as_str().expect("wrapper"))
                .expect("wrapper json");
        let four = wrapper["keyDataFour"].as_str().expect("keyDataFour");
        assert!((8..=12).contains(&four.chars().count()), "{four}");
    }

    /// The C ABI itself: a `char*` that `campus_free` can release, and an error object rather
    /// than a null pointer when the input is null.
    #[test]
    fn the_c_abi_answers_with_a_freeable_document() {
        let input = CString::new(r#"{"endpoint":"nope","session":{}}"#).expect("no nul");
        for pointer in [
            campus_build_api_request(input.as_ptr()),
            campus_api_call(input.as_ptr()),
            campus_build_api_request(std::ptr::null()),
            campus_api_call(std::ptr::null()),
        ] {
            assert!(!pointer.is_null(), "an API export must always return JSON");
            let text = unsafe { CStr::from_ptr(pointer) }
                .to_str()
                .expect("utf-8")
                .to_string();
            campus_free(pointer);
            let out: serde_json::Value = serde_json::from_str(&text).expect("json");
            assert!(out["error"].is_string(), "{text}");
        }
    }
    /// One canned answer, and the requests that asked for it.
    struct Canned {
        body: &'static str,
        seen: std::cell::RefCell<Vec<crate::http::HttpRequest>>,
    }

    impl Canned {
        fn new(body: &'static str) -> Self {
            Self {
                body,
                seen: std::cell::RefCell::new(Vec::new()),
            }
        }
    }

    impl crate::http::HttpClient for Canned {
        fn execute(
            &self,
            request: &crate::http::HttpRequest,
        ) -> Result<crate::http::HttpResponse, crate::http::HttpError> {
            self.seen.borrow_mut().push(request.clone());
            Ok(crate::http::HttpResponse {
                status: 200,
                headers: Vec::new(),
                body: self.body.as_bytes().to_vec(),
            })
        }
    }

    fn anonymous_session_value() -> serde_json::Value {
        let session = crate::session::Session::anonymous(crate::session::DeviceProfile::reference(
            "0123456789abcdef0123456789abcdef",
            1_793_000_000_000,
        ));
        serde_json::from_str(&session.to_json().expect("session json")).expect("session")
    }

    #[test]
    fn campus_login_returns_the_session_the_answer_describes() {
        let client = Canned::new(
            r#"{"error":10000,"message":"成功","data":{"token":"t0ken","uid":14689001,"unid":18402}}"#,
        );
        let out: serde_json::Value = serde_json::from_str(&login_with(
            &client,
            &json!({
                "session": anonymous_session_value(),
                "account": "13900000000",
                "password": "secret",
                "loginType": 1,
                "uuid": "uuid-1"
            })
            .to_string(),
        ))
        .expect("json");
        assert_eq!(out["session"]["uid"], json!(14689001));
        assert_eq!(out["session"]["token"], json!("t0ken"));
        assert_eq!(out["session"]["unid"], json!(18402));
        assert_eq!(out["session"]["account"], json!("13900000000"));
        assert_eq!(out["result"]["ok"], json!(true));
        assert_eq!(out["request"]["endpoint"], json!("login"));

        // The request document is the one that went out, `Authorization` included.
        let authorization = out["request"]["headers"]
            .as_array()
            .expect("headers")
            .iter()
            .find(|pair| pair["name"] == json!("Authorization"))
            .map(|pair| pair["value"].as_str().unwrap_or("").to_string());
        assert_eq!(
            authorization.as_deref(),
            Some(crate::api::call::basic_authorization("13900000000", "secret").as_str())
        );
        assert_eq!(client.seen.borrow().len(), 1);
    }

    #[test]
    fn campus_login_keeps_a_refusal_and_names_a_missing_token() {
        let refused = Canned::new(r#"{"error":10003,"message":"验证码已过期","data":null}"#);
        let out: serde_json::Value = serde_json::from_str(&login_with(
            &refused,
            &json!({"session": anonymous_session_value(), "account": "a", "password": "b"})
                .to_string(),
        ))
        .expect("json");
        assert_eq!(out["session"], serde_json::Value::Null);
        assert_eq!(out["sessionError"], json!(""));
        assert_eq!(out["result"]["error"], json!("10003"));

        let tokenless = Canned::new(r#"{"error":10000,"message":"成功","data":{"uid":5}}"#);
        let out: serde_json::Value = serde_json::from_str(&login_with(
            &tokenless,
            &json!({"session": anonymous_session_value(), "account": "a", "password": "b"})
                .to_string(),
        ))
        .expect("json");
        assert_eq!(out["session"], serde_json::Value::Null);
        assert!(out["sessionError"]
            .as_str()
            .expect("text")
            .contains("token"));
    }

    #[test]
    fn campus_home_sid_reads_the_semester_id() {
        let client = Canned::new(
            r#"{"error":10000,"message":"成功","data":{"semesterInfoModel":{"sid":9617}}}"#,
        );
        let out: serde_json::Value = serde_json::from_str(&home_sid_with(
            &client,
            &json!({"session": anonymous_session_value()}).to_string(),
        ))
        .expect("json");
        assert_eq!(out["sid"], json!(9617));
        assert_eq!(out["request"]["endpoint"], json!("homePage"));
        assert_eq!(out["result"]["ok"], json!(true));

        // No `semesterInfoModel` is a null sid, not a made-up 0.
        let missing = Canned::new(r#"{"error":10000,"message":"成功","data":{}}"#);
        let out: serde_json::Value = serde_json::from_str(&home_sid_with(
            &missing,
            &json!({"session": anonymous_session_value()}).to_string(),
        ))
        .expect("json");
        assert_eq!(out["sid"], serde_json::Value::Null);
    }

    #[test]
    fn a_login_without_a_session_is_refused_before_any_socket() {
        let client = Canned::new("{}");
        let out: serde_json::Value =
            serde_json::from_str(&login_with(&client, &json!({"account": "a"}).to_string()))
                .expect("json");
        assert!(out["error"].as_str().expect("error").contains("session"));
        assert!(client.seen.borrow().is_empty());
    }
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
#[cfg(test)]
mod ffi_tests {
    use super::*;

    fn call(input: &str) -> String {
        let c = CString::new(input).expect("no interior nul");
        let p = campus_decrypt(c.as_ptr());
        assert!(!p.is_null(), "campus_decrypt must always return JSON");
        let out = unsafe { CStr::from_ptr(p) }
            .to_str()
            .expect("utf-8")
            .to_string();
        campus_free(p);
        out
    }

    #[test]
    fn garbage_envelope_returns_structured_json() {
        let out = call("{\"r\":\"test\",\"s\":\"test\",\"v\":\"101\"}");
        let v: serde_json::Value = serde_json::from_str(&out).expect("json");
        assert_eq!(v["ok"], json!(false));
        assert!(v["plaintext"].is_null());
        assert_eq!(v["trace"]["stage"], json!("pkcs1"));
        assert_eq!(v["trace"]["version"], json!("101"));
        assert_eq!(v["config"]["mode"], json!("cbc"));
        assert_eq!(v["config"]["iv"], json!("zero"));
        assert_eq!(v["config"]["block"], json!("auto"));
        assert_eq!(v["config"]["keyEncoding"], json!("auto"));
        assert_eq!(v["config"]["unpad"], json!(true));
        assert!(v["trace"]["error"].as_str().unwrap().contains("block"));
    }

    #[test]
    fn numeric_version_is_accepted() {
        let out = call("{\"r\":\"test\",\"s\":\"test\",\"v\":101}");
        let v: serde_json::Value = serde_json::from_str(&out).expect("json");
        assert_eq!(v["trace"]["version"], json!("101"));
        assert_eq!(v["trace"]["stage"], json!("pkcs1"));
    }

    #[test]
    fn config_overrides_are_applied() {
        let out = call(
            "{\"r\":\"AA==\",\"s\":\"AA==\",\"v\":\"101\",\"config\":\
                        {\"mode\":\"ecb\",\"iv\":\"key\",\"block\":\"type2\",\
                         \"keyEncoding\":\"raw16\",\"unpad\":false}}",
        );
        let v: serde_json::Value = serde_json::from_str(&out).expect("json");
        assert_eq!(v["config"]["mode"], json!("ecb"));
        assert_eq!(v["config"]["iv"], json!("key"));
        assert_eq!(v["config"]["block"], json!("type2"));
        assert_eq!(v["config"]["keyEncoding"], json!("raw16"));
        assert_eq!(v["config"]["unpad"], json!(false));
        assert_eq!(v["trace"]["stage"], json!("pkcs1"));
        assert_eq!(v["trace"]["block_type"], json!(""));
    }

    #[test]
    fn unknown_version_reports_the_stage() {
        let out = call("{\"r\":\"test\",\"s\":\"test\",\"v\":\"7\"}");
        let v: serde_json::Value = serde_json::from_str(&out).expect("json");
        assert_eq!(v["trace"]["stage"], json!("version"));
        assert_eq!(v["ok"], json!(false));
    }

    #[test]
    fn null_pointer_is_rejected() {
        let p = campus_decrypt(std::ptr::null());
        assert!(!p.is_null());
        let out = unsafe { CStr::from_ptr(p) }
            .to_str()
            .expect("utf-8")
            .to_string();
        campus_free(p);
        assert!(out.contains("invalid input"));
    }

    #[test]
    fn malformed_json_is_rejected() {
        let out = call("not json");
        assert!(out.contains("invalid input"));
    }
}

#[cfg(test)]
mod response_key_ffi_tests {
    use super::*;

    fn call(input: &str) -> serde_json::Value {
        let c = CString::new(input).expect("no interior nul");
        let p = campus_response_key(c.as_ptr());
        assert!(!p.is_null(), "campus_response_key must always return JSON");
        let out = unsafe { CStr::from_ptr(p) }
            .to_str()
            .expect("utf-8")
            .to_string();
        campus_free(p);
        serde_json::from_str(&out).expect("json")
    }

    #[test]
    fn derives_the_key_of_a_recorded_wrapper() {
        let v = call(
            r#"{"one":"d301424a","two":"17934f2a816","three":"cd718c7879","four":"425$W1/)Ms"}"#,
        );
        assert_eq!(v["ok"], json!(true));
        assert_eq!(v["key"], json!("e4c8f88ae6e8cda6cae8f5fe7a793a41"));
    }

    #[test]
    fn missing_field_reports_not_ok() {
        let v = call("{\"one\":\"d301424a\",\"two\":\"17934f2a816\",\"three\":\"cd718c7879\"}");
        assert_eq!(v["ok"], json!(false));
        assert!(v["key"].is_null());
    }

    #[test]
    fn malformed_input_is_rejected() {
        let v = call("not json");
        assert!(v["error"].is_string());
    }
}

#[cfg(test)]
mod run_packet_ffi_tests {
    use super::*;

    fn call(input: &str) -> serde_json::Value {
        let c = CString::new(input).expect("no interior nul");
        let p = campus_build_run_packet(c.as_ptr());
        assert!(
            !p.is_null(),
            "campus_build_run_packet must always return JSON"
        );
        let out = unsafe { CStr::from_ptr(p) }
            .to_str()
            .expect("utf-8")
            .to_string();
        campus_free(p);
        serde_json::from_str(&out).expect("json")
    }

    /// The JNI export and the C ABI must answer with the same bytes for the same request: the
    /// Android client reaches the core through [build_run_packet_json], every C host through
    /// `campus_build_run_packet`.
    #[test]
    fn the_shared_entry_point_answers_like_the_c_abi() {
        let corpus: serde_json::Value =
            serde_json::from_str(&crate::corpus::corpus_json()).expect("corpus json");
        let salt5 = corpus["salt5"].clone();
        for entry in corpus["cases"].as_array().expect("cases") {
            let request = json!({ "rrid": entry["rrid"], "salt5": salt5, "input": entry["input"] });
            let text = request.to_string();
            let shared: serde_json::Value =
                serde_json::from_str(&build_run_packet_json(&text)).expect("json");
            assert_eq!(shared, call(&text));
        }
    }

    #[test]
    fn the_shared_entry_point_rejects_a_broken_request() {
        let out: serde_json::Value =
            serde_json::from_str(&build_run_packet_json("not json")).expect("json");
        assert_eq!(out["error"], json!("invalid input"));
    }

    #[test]
    fn the_packet_matches_the_committed_corpus() {
        let corpus: serde_json::Value =
            serde_json::from_str(&crate::corpus::corpus_json()).expect("corpus json");
        let salt5 = corpus["salt5"].clone();
        for entry in corpus["cases"].as_array().expect("cases") {
            let request = json!({ "rrid": entry["rrid"], "salt5": salt5, "input": entry["input"] });
            let out = call(&request.to_string());
            let expected = &entry["expected"];
            let name = entry["name"].as_str().expect("name");
            assert_eq!(out["ok"], json!(true), "{name}");
            for key in [
                "body",
                "runData",
                "stepsPerTenSec",
                "speedPerTenSec",
                "laps",
                "segments",
                "fivePointJson",
                "objectKey",
                "originalSign",
                "signature",
            ] {
                assert_eq!(out[key], expected[key], "{name}: {key}");
            }
            for key in [
                "distanceMeters",
                "durationSeconds",
                "steps",
                "calorie",
                "speed",
                "avgStepFreq",
                "totalAscent",
                "useMobilityTools",
                "status",
            ] {
                assert_eq!(out[key], expected[key], "{name}: {key}");
            }
        }
    }

    #[test]
    fn a_missing_field_is_named_in_the_error() {
        assert!(call("{}")["error"]
            .as_str()
            .expect("error")
            .contains("rrid"));
        assert!(call("not json")["error"].is_string());
        assert!(call(r#"{"rrid":"x","salt5":"y"}"#)["error"]
            .as_str()
            .expect("error")
            .contains("input"));
    }
}

#[cfg(test)]
mod transport_tests {
    use super::*;

    /// A client that records what it was asked to send.
    struct Recording {
        status: u16,
        body: &'static str,
        seen: std::cell::RefCell<Vec<crate::http::HttpRequest>>,
    }

    impl Recording {
        fn new(status: u16, body: &'static str) -> Self {
            Self {
                status,
                body,
                seen: std::cell::RefCell::new(Vec::new()),
            }
        }
    }

    impl crate::http::HttpClient for Recording {
        fn execute(
            &self,
            request: &crate::http::HttpRequest,
        ) -> Result<crate::http::HttpResponse, crate::http::HttpError> {
            self.seen.borrow_mut().push(request.clone());
            Ok(crate::http::HttpResponse {
                status: self.status,
                headers: vec![("Location".to_string(), "/bucket/object".to_string())],
                body: self.body.as_bytes().to_vec(),
            })
        }
    }

    /// A client whose socket never opens.
    struct Offline;

    impl crate::http::HttpClient for Offline {
        fn execute(
            &self,
            _request: &crate::http::HttpRequest,
        ) -> Result<crate::http::HttpResponse, crate::http::HttpError> {
            Err(crate::http::HttpError::Transport("dns".to_string()))
        }
    }

    #[test]
    fn the_obs_put_sends_the_signed_headers_and_the_text_body() {
        let client = Recording::new(200, "");
        let out: serde_json::Value = serde_json::from_str(&obs_put_with(
            &client,
            r#"{"url":"https://obs.test/run_data/1?Signature=x",
                "headers":{"x-obs-acl":"private","Content-Type":"text/plain"},
                "body":"row\n"}"#,
        ))
        .expect("json");

        let seen = client.seen.borrow();
        let request = seen.first().expect("one request");
        assert_eq!(request.method.as_str(), "PUT");
        assert_eq!(request.url, "https://obs.test/run_data/1?Signature=x");
        // `serde_json` objects are sorted, so the header pairs arrive in key order; HTTP header
        // order carries no meaning to OBS and the signature lives in the query string.
        assert_eq!(
            request.headers,
            vec![
                ("Content-Type".to_string(), "text/plain".to_string()),
                ("x-obs-acl".to_string(), "private".to_string()),
            ]
        );
        assert_eq!(request.body.as_deref(), Some(b"row\n".as_ref()));
        assert!(
            !request.follow_redirects,
            "a signed URL must not be re-sent"
        );
        assert_eq!(out["status"], json!(200));
        assert_eq!(out["failure"], serde_json::Value::Null);
        assert_eq!(out["location"], json!("/bucket/object"));
    }

    #[test]
    fn a_rejected_put_is_an_answer_not_an_error_document() {
        let out: serde_json::Value = serde_json::from_str(&obs_put_with(
            &Recording::new(403, "AccessDenied"),
            r#"{"url":"https://obs.test/x"}"#,
        ))
        .expect("json");
        assert_eq!(out["status"], json!(403));
        assert_eq!(out["body"], json!("AccessDenied"));
        assert_eq!(out["failure"], serde_json::Value::Null);
    }

    #[test]
    fn a_transport_failure_puts_the_sentence_in_failure() {
        let out: serde_json::Value =
            serde_json::from_str(&obs_put_with(&Offline, r#"{"url":"https://obs.test/x"}"#))
                .expect("json");
        assert_eq!(out["status"], json!(0));
        assert_eq!(out["failure"], json!("transport: dns"));
    }

    #[test]
    fn an_input_without_a_url_is_refused_before_anything_is_sent() {
        let client = Recording::new(200, "");
        let out: serde_json::Value =
            serde_json::from_str(&obs_put_with(&client, r#"{"headers":{}}"#)).expect("json");
        assert_eq!(out["error"], json!("missing url"));
        assert!(client.seen.borrow().is_empty());
    }

    /// The pinned pair of `core/src/report/rows.rs`'s
    /// `haversine_matches_the_java_oracle_bit_for_bit`, through the export the instrumentation
    /// case calls. If this ever changes, the device case and the JVM oracle disagree.
    #[test]
    fn the_pinned_pair_keeps_its_haversine_bits() {
        let out: serde_json::Value = serde_json::from_str(&geo_distance_json(
            r#"{"from":[22.474531663857494,113.41360107257938],
                "to":[22.474604142169984,113.41370359905383]}"#,
        ))
        .expect("json");
        assert_eq!(out["bits"], json!("0x402a8710916b1b9f"));
    }

    #[test]
    fn a_pair_without_both_points_is_refused() {
        assert_eq!(
            serde_json::from_str::<serde_json::Value>(&geo_distance_json(r#"{"from":[1,2]}"#))
                .expect("json")["error"],
            json!("missing to")
        );
    }
}
