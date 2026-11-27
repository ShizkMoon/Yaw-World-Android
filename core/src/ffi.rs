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

/// The `campus_data_*` exports, called the way a C caller calls them.
///
/// The module-level functions are covered next to the semantics they implement; what is checked
/// here is the wiring: a null pointer is refused, a good document comes back as JSON, and the
/// cache's bytes make the round trip through the pointer layer.
#[cfg(test)]
mod data_ffi_tests {
    use super::*;
    use std::fs;
    use std::path::PathBuf;
    use std::sync::atomic::{AtomicU32, Ordering};

    fn call(export: extern "C" fn(*const c_char) -> *mut c_char, input: &str) -> serde_json::Value {
        let text = CString::new(input).expect("no interior nul");
        let pointer = export(text.as_ptr());
        assert!(!pointer.is_null(), "a data export must always answer JSON");
        let out = unsafe { CStr::from_ptr(pointer) }
            .to_str()
            .expect("utf-8")
            .to_string();
        campus_free(pointer);
        serde_json::from_str(&out).expect("json")
    }

    /// A directory under the system temp dir, removed when the test ends.
    struct ScratchDir(PathBuf);

    impl ScratchDir {
        fn new(tag: &str) -> ScratchDir {
            static NEXT: AtomicU32 = AtomicU32::new(0);
            let path = std::env::temp_dir().join(format!(
                "campusrun-data-ffi-{}-{tag}-{}",
                std::process::id(),
                NEXT.fetch_add(1, Ordering::Relaxed),
            ));
            let _ = fs::remove_dir_all(&path);
            ScratchDir(path)
        }
    }

    impl Drop for ScratchDir {
        fn drop(&mut self) {
            let _ = fs::remove_dir_all(&self.0);
        }
    }

    fn cache_request(root: PathBuf) -> String {
        json!({
            "root": root.to_string_lossy(),
            "policy": "slug",
            "maxBytes": 409_600,
            "maxEntries": 8,
        })
        .to_string()
    }

    /// The cache request above, plus a key: the document every cache export but `keys` takes.
    fn with_key(request: &str, key: &str) -> String {
        let mut document: serde_json::Value = serde_json::from_str(request).expect("json");
        document["key"] = json!(key);
        document.to_string()
    }

    #[test]
    fn the_school_key_export_carries_the_pinned_digest() {
        let out = call(
            campus_data_school_key,
            r#"{"name":"Demo University（Main Campus）"}"#,
        );
        assert_eq!(out["normalized"], json!("demouniversitymaincampus"));
        assert_eq!(
            out["digest"],
            json!("ae9c70ecca7d708f0f23b53f6349336e914f1a957d9d785b8ed348a867a8992b")
        );
        let refused = call(campus_data_school_key, r#"{"normalised":"typo"}"#);
        assert_eq!(refused["error"], json!("missing name"));
        let garbage = call(campus_data_school_key, "not json");
        assert!(garbage["error"]
            .as_str()
            .expect("error")
            .contains("invalid input"));
    }

    /// A one-road, one-ring document. It travels as the *value* of `geojson`, so its newlines are
    /// inside a JSON string and the outer document builds with `json!` rather than by hand.
    const GEOJSON: &str = r#"{"type":"FeatureCollection","features":[
      {"type":"Feature","properties":{"desc":"Road"},
       "geometry":{"type":"LineString","coordinates":[[113.41,22.47],[113.42,22.48]]}},
      {"type":"Feature","properties":{"desc":"Track","traverse":"ring"},
       "geometry":{"type":"Polygon","coordinates":[[[113.43,22.47],[113.44,22.47],[113.44,22.48],[113.43,22.47]]]}}]}"#;

    #[test]
    fn a_road_network_export_counts_what_it_found() {
        let out = call(
            campus_data_school_roads,
            &json!({
                "geojson": GEOJSON,
                "digest": "d",
                "label": "Demo",
                "url": "https://example.invalid/map.geojson",
            })
            .to_string(),
        );
        assert_eq!(out["ok"], json!(true));
        assert_eq!(out["roads"].as_array().expect("roads").len(), 1);
        assert_eq!(out["rings"].as_array().expect("rings").len(), 1);
        assert_eq!(out["roads"][0]["points"][0], json!([22.47, 113.41]));
        assert_eq!(
            out["sourceUrl"],
            json!("https://example.invalid/map.geojson")
        );
        assert_eq!(
            out["frame"],
            json!({"south": 22.47, "west": 113.41, "north": 22.48, "east": 113.44})
        );
    }

    #[test]
    fn a_document_with_nothing_drawable_is_ok_false_not_an_error() {
        let out = call(
            campus_data_school_roads,
            &json!({ "geojson": r#"{"type":"FeatureCollection","features":[]}"# }).to_string(),
        );
        assert_eq!(out["ok"], json!(false));
        assert!(out["error"].is_null());
    }

    #[test]
    fn an_amap_address_answers_the_city_segment() {
        let out = call(
            campus_data_address,
            r#"{"source":"amap","response":{"status":"1","regeocode":{"addressComponent":
                 {"province":"广东省","city":"深圳市","district":"南山区"}}}}"#,
        );
        assert_eq!(out["city"], json!("深圳市"));
        assert_eq!(out["province"], json!("广东省"));
        assert_eq!(out["district"], json!("南山区"));

        let nominatim = call(
            campus_data_address,
            r#"{"source":"nominatim","response":{"address":{"county":"英德市"}}}"#,
        );
        assert_eq!(nominatim["city"], json!("英德市"));
        assert_eq!(nominatim["province"], json!(""));

        let unknown = call(campus_data_address, r#"{"source":"baidu"}"#);
        assert_eq!(unknown["error"], json!("unknown source: baidu"));
    }

    #[test]
    fn the_calorie_exports_match_the_packet_fixture() {
        let segments = call(
            campus_data_calorie_segments,
            r#"{"distances":[25.0,25.0,25.0,25.0,25.0,25.0,25.0,25.0,25.0,25.0],
                "durationSeconds":100,"profileWeightKg":67.0,"male":true}"#,
        );
        assert_eq!(segments["kcal"], json!(16));
        // `100.0` and `100` are the same duration: JSON has one number type.
        let float_duration = call(
            campus_data_calorie_segments,
            r#"{"distances":[25.0,25.0,25.0,25.0,25.0,25.0,25.0,25.0,25.0,25.0],
                "durationSeconds":100.0,"profileWeightKg":67.0,"male":true}"#,
        );
        assert_eq!(float_duration["kcal"], json!(16));

        let whole_run = call(
            campus_data_calorie,
            r#"{"profileWeightKg":67.0,"male":true,"distanceMeters":6168.0,"durationSeconds":2609}"#,
        );
        assert_eq!(whole_run["kcal"], json!(427));

        let weight = call(
            campus_data_weight,
            r#"{"profileWeightKg":0.0,"male":false}"#,
        );
        assert_eq!(weight["weightKg"], json!(54.0));

        let refused = call(
            campus_data_calorie_segments,
            r#"{"durationSeconds":100,"profileWeightKg":67.0,"male":true}"#,
        );
        assert_eq!(refused["error"], json!("missing distances"));
        // A missing sex flag is refused instead of silently selecting 54 kg.
        let no_sex = call(
            campus_data_calorie_segments,
            r#"{"distances":[25.0],"durationSeconds":10,"profileWeightKg":67.0}"#,
        );
        assert_eq!(no_sex["error"], json!("missing male"));
    }

    #[test]
    fn a_cache_entry_makes_the_round_trip_through_the_exports() {
        let dir = ScratchDir::new("roundtrip");
        let request = cache_request(dir.0.clone());
        let document = "{\"roads\":[]}";

        let written = call(
            campus_data_cache_write,
            &json!({
                "root": dir.0.to_string_lossy(),
                "policy": "slug",
                "maxBytes": 409_600,
                "maxEntries": 8,
                "key": "campus-22475-113412-22489-113420",
                "text": document,
            })
            .to_string(),
        );
        assert_eq!(written["ok"], json!(true));

        let read = call(
            campus_data_cache_read,
            &with_key(&request, "campus-22475-113412-22489-113420"),
        );
        assert_eq!(read["state"], json!("fresh"));
        assert_eq!(read["text"], json!(document));
        assert!(read["dataBase64"].is_null());

        let keys = call(campus_data_cache_keys, &request);
        assert_eq!(keys["keys"], json!(["campus-22475-113412-22489-113420"]));

        // A ttl with a clock past the entry's age turns the same entry stale.
        let stale = call(
            campus_data_cache_read,
            &json!({
                "root": dir.0.to_string_lossy(),
                "policy": "slug",
                "maxBytes": 409_600,
                "maxEntries": 8,
                "key": "campus-22475-113412-22489-113420",
                "ttlSecs": 60,
                "nowSecs": 4_102_444_800u64,
            })
            .to_string(),
        );
        assert_eq!(stale["state"], json!("stale"));
        assert!(stale["text"].is_null());

        let deleted = call(
            campus_data_cache_delete,
            &json!({
                "root": dir.0.to_string_lossy(),
                "policy": "slug",
                "maxBytes": 409_600,
                "maxEntries": 8,
                "key": "campus-22475-113412-22489-113420",
            })
            .to_string(),
        );
        assert_eq!(deleted["ok"], json!(true));
        let gone = call(
            campus_data_cache_state,
            &with_key(&request, "campus-22475-113412-22489-113420"),
        );
        assert_eq!(gone["state"], json!("missing"));
    }

    #[test]
    fn a_cache_request_without_its_bounds_is_refused() {
        let refused = call(
            campus_data_cache_keys,
            r#"{"root":"C:/tmp/x","policy":"slug"}"#,
        );
        assert_eq!(refused["error"], json!("missing maxBytes"));
        let unknown = call(
            campus_data_cache_keys,
            r#"{"root":"C:/tmp/x","policy":"basemap","maxBytes":1,"maxEntries":1}"#,
        );
        assert_eq!(unknown["error"], json!("unknown policy: basemap"));
        let no_root = call(
            campus_data_cache_keys,
            r#"{"policy":"slug","maxBytes":1,"maxEntries":1}"#,
        );
        assert_eq!(no_root["error"], json!("missing root"));
        // A ttl without a clock cannot be judged.
        let no_clock = call(
            campus_data_cache_state,
            r#"{"root":"C:/tmp/x","policy":"slug","maxBytes":1,"maxEntries":1,
                "key":"campus-1-2-3-4","ttlSecs":60}"#,
        );
        assert_eq!(
            no_clock["error"],
            json!("missing nowSecs: a ttl needs the caller's clock")
        );
    }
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

// ---------------------------------------------------------------------------------------------
// The entity and session-document exports, through their C entry points.
// ---------------------------------------------------------------------------------------------

#[cfg(test)]
mod entity_ffi_tests {
    use super::*;

    fn call(f: extern "C" fn(*const c_char) -> *mut c_char, input: &str) -> String {
        let c = CString::new(input).expect("no interior nul");
        let p = f(c.as_ptr());
        assert!(!p.is_null(), "an export must always answer JSON");
        let out = unsafe { CStr::from_ptr(p) }
            .to_str()
            .expect("utf-8")
            .to_string();
        campus_free(p);
        out
    }

    fn decode(input: &str) -> serde_json::Value {
        serde_json::from_str(&call(campus_entity_decode, input)).expect("json")
    }

    #[test]
    fn a_row_list_is_read_wherever_the_document_keeps_it() {
        let bare = decode(r#"{"endpoint":"records","shape":"rows","data":"[{\"rrid\":1},{\"rrid\":2}]"}"#);
        assert_eq!(bare["ok"], json!(true));
        assert_eq!(bare["kind"], json!("array"));
        assert_eq!(bare["rowCount"], json!(2));

        // The page-object form both paged endpoints have used.
        let paged = decode(
            r#"{"endpoint":"records","shape":"rows","data":"{\"list\":[{\"rrid\":1}],\"total\":1}"}"#,
        );
        assert_eq!(paged["ok"], json!(true));
        assert_eq!(paged["kind"], json!("object"));
        assert_eq!(paged["rowCount"], json!(1));
        let records =
            decode(r#"{"endpoint":"zonelist","shape":"rows","data":"{\"records\":[1,2,3]}"}"#);
        assert_eq!(records["rowCount"], json!(3));
    }

    #[test]
    fn an_empty_list_is_a_success_with_no_rows() {
        let out = decode(r#"{"endpoint":"records","shape":"rows","data":"[]"}"#);
        assert_eq!(out["ok"], json!(true));
        assert_eq!(out["rowCount"], json!(0));
        assert_eq!(out["rows"], json!([]));
    }

    #[test]
    fn a_wrong_shape_is_an_error_that_names_both_sides() {
        let out = decode(r#"{"endpoint":"records","shape":"rows","data":"{\"rrid\":1}"}"#);
        assert_eq!(out["ok"], json!(false));
        let message = out["error"].as_str().expect("error text");
        assert!(message.contains("records"), "{message}");
        assert!(message.contains("object"), "{message}");
        assert!(message.contains("array of rows"), "{message}");
    }

    #[test]
    fn an_absent_member_is_reported_as_absent_not_as_empty() {
        let missing = decode(r#"{"endpoint":"records","shape":"rows"}"#);
        assert_eq!(missing["ok"], json!(false));
        assert!(missing["error"].as_str().unwrap().contains("absent"));
        let null = decode(r#"{"endpoint":"records","shape":"rows","data":null}"#);
        assert_eq!(null["ok"], json!(false));
    }

    #[test]
    fn any_shape_passes_every_document_through() {
        // Built with `json!` so the escaping of the inner document is not this test's subject.
        for data in ["1793310952348", r#""""#, r#"{"rrid":1368712352}"#, "[]"] {
            let input = json!({
                "endpoint": "gmttime",
                "shape": "any",
                "data": data,
            })
            .to_string();
            let out = decode(&input);
            assert_eq!(out["ok"], json!(true), "{data}");
        }
    }

    #[test]
    fn a_scalar_data_member_has_no_rows() {
        let out = decode(r#"{"endpoint":"gmttime","shape":"any","data":"1793310952348"}"#);
        assert_eq!(out["ok"], json!(true));
        assert_eq!(out["kind"], json!("scalar"));
        assert!(out.get("rows").is_none(), "a scalar carries no rows");
    }

    #[test]
    fn bad_input_is_refused_by_name() {
        let no_endpoint = decode(r#"{"shape":"rows","data":"[]"}"#);
        assert_eq!(no_endpoint["error"], json!("missing endpoint"));
        let bad_shape = decode(r#"{"endpoint":"records","shape":"pages","data":"[]"}"#);
        assert!(bad_shape["error"].as_str().unwrap().contains("unknown shape"));
        let not_json = decode("{");
        assert!(not_json["error"].as_str().unwrap().contains("invalid input"));
    }

    #[test]
    fn a_session_document_is_built_by_the_struct_that_reads_it() {
        let out = call(
            campus_session_document,
            r#"{"uid":12345,"token":"t0ken","unid":9617,"sid":0,"account":"13800000000",
                "device":["Xiaomi M2012K11AC","14","7.3.93","0123456789abcdef","arm64-v8a",
                "393x873","1080x2400","1792737588888","1795070388888"]}"#,
        );
        let value: serde_json::Value = serde_json::from_str(&out).expect("json");
        assert_eq!(value["uid"], json!(12345));
        assert_eq!(value["token"], json!("t0ken"));
        assert_eq!(value["unid"], json!(9617));
        assert_eq!(value["sid"], json!(0));
        assert_eq!(value["device"]["deviceName"], json!("Xiaomi M2012K11AC"));
        assert_eq!(value["device"]["deviceId"], json!("0123456789abcdef"));
        // No override means the key is absent, exactly like the runner's session file.
        assert!(value.get("server").is_none());
        // And the document reads back as the same session.
        let parsed =
            crate::session::Session::from_json(&out).expect("the document is a session");
        assert!(parsed.is_logged_in());
        assert_eq!(parsed.base_url(), crate::session::DEFAULT_BASE_URL);
    }

    #[test]
    fn a_session_override_and_the_anonymous_state_both_work() {
        let custom = call(
            campus_session_document,
            r#"{"uid":1,"token":"t","server":"https://run.example.test",
                "device":{"deviceName":"a","osVersion":"1","appVersion":"1","deviceId":"d",
                "cpuModel":"c","logicPixel":"1x1","physicPixel":"2x2",
                "appInstallTime":"0","appUpdateTime":"0"}}"#,
        );
        let value: serde_json::Value = serde_json::from_str(&custom).expect("json");
        assert_eq!(value["server"], json!("https://run.example.test"));

        // The logged-out document `CoreGateway` used to spell out by hand.
        let anonymous = call(
            campus_session_document,
            r#"{"uid":-1,"token":"","device":["a","1","1","d","c","1x1","2x2","0","0"]}"#,
        );
        let parsed = crate::session::Session::from_json(&anonymous).expect("session");
        assert!(!parsed.is_logged_in());
        assert_eq!(parsed.uid, -1);
    }

    #[test]
    fn a_device_block_of_the_wrong_size_is_refused_with_the_field_names() {
        let out = call(
            campus_session_document,
            r#"{"uid":1,"token":"t","device":["a","1","1","d"]}"#,
        );
        let value: serde_json::Value = serde_json::from_str(&out).expect("json");
        let message = value["error"].as_str().expect("error text");
        assert!(message.contains("9"), "{message}");
        assert!(message.contains("deviceName"), "{message}");
    }

    #[test]
    fn a_session_document_without_a_device_is_refused() {
        let out = call(campus_session_document, r#"{"uid":1,"token":"t"}"#);
        let value: serde_json::Value = serde_json::from_str(&out).expect("json");
        assert_eq!(value["error"], json!("missing device"));
    }
}

// ---------------------------------------------------------------------------------------------
// The checkpoint tracker, through its C entry point.
// ---------------------------------------------------------------------------------------------

#[cfg(test)]
mod checkpoints_ffi_tests {
    use super::*;

    fn call(input: &str) -> serde_json::Value {
        let c = CString::new(input).expect("no interior nul");
        let p = campus_checkpoints(c.as_ptr());
        assert!(!p.is_null(), "the export must always answer JSON");
        let out = unsafe { CStr::from_ptr(p) }
            .to_str()
            .expect("utf-8")
            .to_string();
        campus_free(p);
        serde_json::from_str(&out).expect("json")
    }

    /// Three points 100 m apart going north from the origin, the first one at the origin.
    fn zone() -> serde_json::Value {
        json!([
            {"id": 0, "name": "gate", "lat": 22.479, "lng": 113.416},
            {"id": 1, "name": "track", "lat": 22.479899, "lng": 113.416},
            {"id": 2, "name": "dorm", "lat": 22.480798, "lng": 113.416}
        ])
    }

    #[test]
    fn begin_answers_the_points_and_the_next_one() {
        let out = call(&json!({"op": "begin", "points": zone()}).to_string());
        assert_eq!(out["ok"], json!(true));
        assert_eq!(out["total"], json!(3));
        assert_eq!(out["passed"], json!(0));
        // No fix yet, so the first unpassed point is "next".
        assert_eq!(out["next"]["id"], json!(0));
        assert_eq!(out["next"]["distance"], json!(null));
    }

    #[test]
    fn update_passes_the_point_under_the_runner_and_names_the_new_next() {
        let out = call(
            &json!({
                "op": "update",
                "state": zone(),
                "fix": {"latitude": 22.479, "longitude": 113.416},
            })
            .to_string(),
        );
        assert_eq!(out["ok"], json!(true));
        assert_eq!(out["passed"], json!(1));
        assert_eq!(out["newlyPassed"].as_array().map(|rows| rows.len()), Some(1));
        assert_eq!(out["newlyPassed"][0]["id"], json!(0));
        // A random run: the second point is the nearest unpassed one.
        assert_eq!(out["next"]["id"], json!(1));
        // Distances are recorded for every point, which is what the map labels.
        assert!(out["points"][1]["distance"].as_f64().unwrap() > 99.0);
    }

    #[test]
    fn a_sequential_run_admits_only_the_first_unpassed_point() {
        // Standing on the second point: a random run would pass it, a sequential one may not.
        let out = call(
            &json!({
                "op": "update",
                "sequential": true,
                "state": zone(),
                "fix": {"latitude": 22.479899, "longitude": 113.416},
            })
            .to_string(),
        );
        assert_eq!(out["passed"], json!(0), "point 1 is not next");
        assert_eq!(out["newlyPassed"], json!([]));
        assert_eq!(out["next"]["id"], json!(0));
    }

    #[test]
    fn begin_replays_a_saved_run_without_un_passing_anything() {
        // The persisted state says point 0 is passed and its distance is known.
        let saved = json!([
            {"id": 0, "name": "gate", "lat": 22.479, "lng": 113.416,
             "passed": true, "distance": 3.5},
            {"id": 1, "name": "track", "lat": 22.479899, "lng": 113.416, "passed": false},
        ]);
        let out = call(&json!({"op": "begin", "points": zone(), "state": saved}).to_string());
        assert_eq!(out["passed"], json!(1));
        assert_eq!(out["points"][0]["passed"], json!(true));
        assert_eq!(out["points"][0]["distance"], json!(3.5));
        assert_eq!(out["next"]["id"], json!(1));
    }

    #[test]
    fn next_reads_the_persisted_state() {
        let state = json!([
            {"id": 0, "name": "gate", "lat": 22.479, "lng": 113.416, "passed": true},
            {"id": 1, "name": "track", "lat": 22.479899, "lng": 113.416,
             "passed": false, "distance": 12.0},
        ]);
        let out = call(&json!({"op": "next", "state": state}).to_string());
        assert_eq!(out["ok"], json!(true));
        assert_eq!(out["next"]["id"], json!(1));
        // Every point passed: `next` is JSON null, not an empty object.
        let done = json!([{"id": 0, "lat": 22.479, "lng": 113.416, "passed": true}]);
        let out = call(&json!({"op": "next", "state": done}).to_string());
        assert_eq!(out["next"], json!(null));
    }

    #[test]
    fn rebuild_moves_the_pass_flags_by_id() {
        // Point 0 was passed; the zone comes back with the same ids plus one more.
        let state = json!([{"id": 0, "lat": 22.479, "lng": 113.416, "passed": true}]);
        let points = json!([
            {"id": 0, "name": "gate", "lat": 22.479, "lng": 113.416},
            {"id": 1, "name": "track", "lat": 22.479899, "lng": 113.416},
        ]);
        let out = call(
            &json!({"op": "rebuild", "points": points, "state": state}).to_string(),
        );
        assert_eq!(out["total"], json!(2));
        assert_eq!(out["passed"], json!(1));
        assert!(out["points"][0]["passed"].as_bool().unwrap());
    }

    #[test]
    fn reset_clears_every_flag() {
        let state = json!([{"id": 0, "lat": 22.479, "lng": 113.416, "passed": true,
                            "distance": 2.0}]);
        let out = call(&json!({"op": "reset", "state": state}).to_string());
        assert_eq!(out["passed"], json!(0));
        assert_eq!(out["points"][0]["passed"], json!(false));
        assert_eq!(out["points"][0]["distance"], json!(null));
    }

    #[test]
    fn a_server_radius_and_the_default_both_apply() {
        let points = json!([
            {"id": 0, "name": "wide", "lat": 22.479, "lng": 113.416, "radius": 50.0},
            {"id": 1, "name": "default", "lat": 22.4807, "lng": 113.416},
        ]);
        let out = call(
            &json!({"op": "begin", "points": points, "radius": 25.0}).to_string(),
        );
        assert_eq!(out["points"][0]["radius"], json!(50.0));
        assert_eq!(out["points"][1]["radius"], json!(25.0));
    }

    #[test]
    fn an_invalid_fix_passes_nothing() {
        let out = call(
            &json!({
                "op": "update",
                "state": zone(),
                "fix": {"latitude": 95.0, "longitude": 113.416},
            })
            .to_string(),
        );
        assert_eq!(out["passed"], json!(0));
        assert_eq!(out["newlyPassed"], json!([]));
    }

    #[test]
    fn bad_input_is_refused_by_name() {
        assert_eq!(call(&json!({"points": zone()}).to_string())["error"], json!("missing op"));
        let unknown = call(&json!({"op": "teleport", "points": zone()}).to_string());
        assert!(unknown["error"].as_str().unwrap().contains("unknown op"));
        let no_points = call(&json!({"op": "begin"}).to_string());
        assert_eq!(no_points["error"], json!("missing points"));
        let no_fix = call(&json!({"op": "update", "state": zone()}).to_string());
        assert_eq!(no_fix["error"], json!("missing fix"));
    }
}
