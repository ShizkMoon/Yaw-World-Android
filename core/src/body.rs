//! Request body construction — 45-key upload format and signing.
//!
//! Port of runner/src/runner/track/UploadBodyBuilder.java and SignService.java.
//! Builds the JSON body, computes headerSign (MD5 of sorted fields + salt),
//! and produces the final request string.

use crate::crypto;
use serde::{Deserialize, Serialize};
use serde_json::{json, Map, Value};
use base64::{engine::general_purpose::STANDARD as B64, Engine};

/// Build the 45-key upload body for save/record.
/// Port of UploadBodyBuilder.build() — the exact field order matters
/// because the official client serializes keys in this sequence.
pub fn build_upload_body(
    _uid: &str,
    unid: i64,
    run_area_id: &str,
    selected_unid: &str,
    uuid: &str,
    run_data_gzip_b64: &str,
    extension_json: &str,
    fixed_point_json: &str,
    laps_json: &str,
    run_face_check: &str,
    segment_json: &str,
    speed_json: &str,
    step_freq_json: &str,
) -> Value {
    json!({
        "appversion": "7.4.01",
        "battaryState": "1",
        "bsPermission": "0",
        "challengeScore": "0",
        "currStep": "0",
        "currTime": "",
        "dailyStep": "0",
        "deviceInfo": "",
        "distance": "",
        "extensionJson": extension_json,
        "fixedPointJson": fixed_point_json,
        "free": "1",
        "gpsNumber": "0",
        "hardware": "",
        "hasSign": "0",
        "isFaceCheck": "0",
        "isTask": "0",
        "lapsJson": laps_json,
        "latitude": "0",
        "longitude": "0",
        "model": "",
        "moveKind": "1",
        "nowRunRecordId": "",
        "number": "0",
        "pace": "0",
        "phoneNumber": "",
        "pointsJson": "[]",
        "runAreaId": run_area_id,
        "runData": run_data_gzip_b64,
        "runFaceCheck": run_face_check,
        "runMode": "1",
        "runStatus": "1",
        "schoolName": "",
        "score": "0",
        "segmentJson": segment_json,
        "selectedUnid": selected_unid,
        "sensorJson": "{}",
        "sign": "",
        "speedJson": speed_json,
        "startTime": "",
        "stepFreqJson": step_freq_json,
        "steps": "0",
        "studentNumber": "",
        "token": "",
        "totalDistance": "0",
        "totalStepFreq": "0",
        "totalTime": "0",
        "unid": unid,
        "uuid": uuid,
        "version": "409",
    })
}

/// Sign field list — 31 fields in exact order for atlasSign.
const SIGN_FIELDS: &[&str] = &[
    "appversion", "battaryState", "bsPermission", "challengeScore",
    "currStep", "currTime", "dailyStep", "deviceInfo", "distance",
    "extensionJson", "fixedPointJson", "free", "gpsNumber", "hardware",
    "hasSign", "isFaceCheck", "isTask", "lapsJson", "latitude",
    "longitude", "model", "moveKind", "nowRunRecordId", "number",
    "pace", "phoneNumber", "pointsJson", "runAreaId", "runData",
    "runFaceCheck", "runMode",
];

/// Compute the headerSign for a request.
/// MD5 of URL path + field values + salt.
/// Port of SignService.atlasSign().
pub fn header_sign(url_path: &str, body: &Value, salt: &str) -> String {
    let mut input = String::new();
    input.push_str(url_path);
    for field in SIGN_FIELDS {
        if let Some(v) = body.get(*field) {
            match v {
                Value::String(s) => input.push_str(s),
                Value::Number(n) => input.push_str(&n.to_string()),
                _ => {}
            }
        }
    }
    input.push_str(salt);
    crypto::md5_hex(input.as_bytes())
}

/// Gzip + base64 encode track data.
pub fn gzip_b64(data: &[u8]) -> String {
    use flate2::write::GzEncoder;
    use flate2::Compression;
    use std::io::Write;
    let mut enc = GzEncoder::new(Vec::new(), Compression::fast());
    enc.write_all(data).unwrap();
    let compressed = enc.finish().unwrap();
    B64.encode(&compressed)
}