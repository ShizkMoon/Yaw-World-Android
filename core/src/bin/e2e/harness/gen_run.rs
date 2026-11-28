//! `fetch-points` / `gen-run` / `upload`: the three flow steps of the e2e harness.
//!
//! `fetch-points` pulls the run configuration (four calls, in the client's order) and writes
//! the state file `gen-run` reads. `gen-run` is local except two optional calls (clock sync and
//! the reverse geocode); the track and the packet both come from the core, the fence inset and
//! the step windows from [`super::fence`] / [`super::windows`]. `upload` puts the packet in OBS
//! and asks the server to accept it — the body is the same bytes `gen-run` wrote, because both
//! signatures cover the field values and a rebuild would break them.

use super::dump::HttpDump;
use super::fence::inset_ring;
use super::windows::{flag_stamp, ten_second_windows};
use super::{data_of, now_millis, post_row, server_millis_of, Geocoder};
use campusrun_core::api;
use campusrun_core::api::report::rows::ReportSample;
use campusrun_core::api::report::{build_report, FivePoint, ReportInput, Window};
use super::mask;
use campusrun_core::session::Session;
use serde_json::{json, Map, Value};
use std::path::Path;

// ---------------------------------------------------------------- fetch-points

/// `fetch-points`: `runModePolicy` → `zonelist` → `geofence` → `fivePoint`. Writes the parsed
/// answers to `logs/points/` and the summary to `state/points.json`. The five-point row has
/// never been accepted live (`10137`); a refusal there is recorded, not fatal — the fence alone
/// generates a track.
pub fn fetch_points(
    client: &dyn campusrun_core::http::HttpClient,
    session: &Session,
    e2e_root: &Path,
    keep_going: bool,
    dump: &mut HttpDump,
) -> i32 {
    let points_dir = e2e_root.join("logs").join("points");
    let state_file = e2e_root.join("state").join("points.json");
    std::fs::create_dir_all(&points_dir).expect("create the points directory");

    println!("fetch-points unid={} account={}", session.unid, mask(&session.account));
    let mut state = Map::new();
    state.insert("unid".into(), json!(session.unid));
    let mut failures: Vec<String> = Vec::new();

    let policy = attempt(
        "runModePolicy",
        keep_going,
        &mut failures,
        || {
            let body = api::ordered_object(&[
                ("runMode", json!(1)),
                ("ruleUpdateTime", json!(0)),
                ("geoFenceUpdateTime", json!(0)),
                ("selectUnid", json!(session.unid)),
                ("operateType", json!(0)),
            ]);
            let envelope = post_row(client, session, "runModePolicy", Some(&body), &[], dump, "policy")?;
            let data = envelope.get("data").cloned().filter(|v| !v.is_null()).ok_or_else(|| {
                "runModePolicy returned no data".to_string()
            })?;
            write_points(&points_dir.join("policy.json"), &data);
            println!(
                "policy={} minDistance={}",
                data.get("policy").and_then(Value::as_i64).unwrap_or(0),
                data.get("runRuleModel")
                    .and_then(|r| r.get("minDistance"))
                    .and_then(Value::as_i64)
                    .unwrap_or(0)
            );
            Ok(data)
        },
    );
    if let Some(policy) = &policy {
        state.insert("policy".into(), policy.clone());
    }

    let zones = attempt("zonelist", keep_going, &mut failures, || {
        let vars = [("unid", session.unid.to_string())];
        let envelope = post_row(client, session, "zonelist", None, &vars, dump, "zonelist")?;
        let data = envelope.get("data").cloned().unwrap_or(Value::Array(Vec::new()));
        let out = json!({ "zones": data });
        write_points(&points_dir.join("zonelist.json"), &out);
        println!(
            "zonelist={} zones",
            out.get("zones").and_then(Value::as_array).map(|a| a.len()).unwrap_or(0)
        );
        Ok(out)
    });
    if let Some(zones) = zones {
        state.insert("zonelist".into(), zones);
    }

    let fence_data = attempt("getGeoFenceForRun", keep_going, &mut failures, || {
        let body = api::ordered_object(&[("geoFenceUpdateTime", json!(0))]);
        let envelope = post_row(client, session, "geofence", Some(&body), &[], dump, "geofence")?;
        let data = envelope.get("data").cloned().filter(|v| !v.is_null()).ok_or_else(|| {
            "getGeoFenceForRun returned no data".to_string()
        })?;
        write_points(&points_dir.join("geofence.json"), &data);
        Ok(data)
    });
    let Some(fence_data) = fence_data else {
        // Without a ring there is nothing to generate a track in; a partial state file would
        // only make the next command read a stale one.
        println!("no fence; state not written");
        report_failures(&failures);
        return 2;
    };
    let rings = fence_data.get("geoFences").and_then(Value::as_array).cloned().unwrap_or_default();
    let ids: Vec<i64> = rings
        .iter()
        .map(|ring| ring.get("id").and_then(Value::as_i64).unwrap_or(0))
        .collect();
    state.insert("geofence".into(), fence_data.clone());
    state.insert("fenceIds".into(), json!(ids));
    state.insert("geoFencesJson".into(), json!(geo_fences_json(&fence_data)));
    println!("geofence rings={}", rings.len());

    let min_distance = policy
        .as_ref()
        .and_then(|p| p.get("runRuleModel"))
        .and_then(|r| r.get("minDistance"))
        .and_then(Value::as_i64)
        .unwrap_or(0);
    let points = attempt("fivePoints", keep_going, &mut failures, || {
        five_points_call(client, session, &rings, min_distance, &points_dir, dump)
    });
    if let Some(points) = points {
        state.insert("fivePoints".into(), points);
    }

    write_points(&state_file, &Value::Object(state));
    println!("state={}", state_file.display());
    report_failures(&failures);
    if failures.is_empty() { 0 } else { 1 }
}

/// Runs one call, or records the refusal with `--keep-going` (one dump directory then holds the
/// server's answer to every request in the chain, which is what a failed step is judged on).
fn attempt<T>(
    label: &str,
    keep_going: bool,
    failures: &mut Vec<String>,
    call: impl FnOnce() -> Result<T, String>,
) -> Option<T> {
    match call() {
        Ok(value) => Some(value),
        Err(message) => {
            failures.push(format!("{label}: {message}"));
            println!("{label} failed: {message}");
            if keep_going { None } else { panic!("{label}: {message}") }
        }
    }
}

fn report_failures(failures: &[String]) {
    if !failures.is_empty() {
        println!("failures={} {failures:?}", failures.len());
    }
}

/// `SportRecord.geoFencesJson`, the blob `save/record` posts back: Gson's field order for
/// `List<GeoFencesBean>`, i.e. `distance, id, name, points[{glat, glng, lat, lng}]`. The fence
/// answer's vertices already carry both datums, so this is a reorder, not a rebuild.
fn geo_fences_json(fence_data: &Value) -> String {
    let Some(rings) = fence_data.get("geoFences").and_then(Value::as_array) else {
        return String::new();
    };
    if rings.is_empty() {
        return String::new();
    }
    let beans: Vec<Value> = rings
        .iter()
        .map(|ring| {
            let points: Vec<Value> = ring
                .get("points")
                .and_then(Value::as_array)
                .map(|vertices| {
                    vertices
                        .iter()
                        .map(|v| {
                            json!({
                                "glat": v.get("glat").cloned().unwrap_or(json!(0.0)),
                                "glng": v.get("glon").cloned().unwrap_or(json!(0.0)),
                                "lat": v.get("lat").cloned().unwrap_or(json!(0.0)),
                                "lng": v.get("lon").cloned().unwrap_or(json!(0.0)),
                            })
                        })
                        .collect()
                })
                .unwrap_or_default();
            json!({
                "distance": 0.0,
                "id": ring.get("id").and_then(Value::as_i64).unwrap_or(0),
                "name": ring.get("name").cloned().unwrap_or(Value::Null),
                "points": points,
            })
        })
        .collect();
    // Compact form, matching fastjson's default output the server has seen.
    compact_json(&Value::Array(beans))
}

/// `POST api/v560/get/{key}/distance/{distance}` with the run's anchor position. Best-effort:
/// the refusal is recorded in the state file and the command still succeeds.
#[allow(clippy::too_many_arguments)]
fn five_points_call(
    client: &dyn campusrun_core::http::HttpClient,
    session: &Session,
    rings: &[Value],
    min_distance: i64,
    points_dir: &Path,
    dump: &mut HttpDump,
) -> Result<Value, String> {
    let mut out = Map::new();
    if rings.is_empty() {
        out.insert("error".into(), json!("no fence, cannot ask for checkpoints"));
        return Ok(Value::Object(out));
    }
    if min_distance <= 0 {
        out.insert("error".into(), json!("runRuleModel.minDistance is 0; the route segment would be distance/0"));
        return Ok(Value::Object(out));
    }
    let first = &rings[0];
    let vertices = first.get("points").and_then(Value::as_array);
    let Some(vertices) = vertices.filter(|v| !v.is_empty()) else {
        out.insert("error".into(), json!("the first ring carries no vertices"));
        return Ok(Value::Object(out));
    };
    // The anchor is the ring's first vertex; the server ignores the field either way (probe k2/k3).
    let anchor = &vertices[0];
    let path = format!("api/v560/get/1/distance/{min_distance}");
    let body = api::ordered_object(&[
        ("longitude", anchor.get("lon").cloned().unwrap_or(json!(0.0))),
        ("latitude", anchor.get("lat").cloned().unwrap_or(json!(0.0))),
        // An int, not a string: `"selectedUnid":"<string>"` is what the 10137 sample carried.
        ("selectedUnid", json!(session.unid)),
        // `uuid` per request; empty is accepted (probe u1). `runec` empty outside a run (probe k2).
        ("uuid", json!("")),
        ("runec", json!("")),
        ("runAreaId", json!(first.get("id").and_then(Value::as_i64).unwrap_or(0))),
        // `sign` is `md5((origin+path).replace("https","http") + salt5)`; the core owns the salt.
        ("sign", json!(campusrun_core::api::headers::path_sign(campusrun_core::session::DEFAULT_BASE_URL, &path, campusrun_core::api::headers::SALT5))),
    ]);
    let vars = [("key", "1".to_string()), ("distance", min_distance.to_string())];
    match post_row(client, session, "fivePoint", Some(&body), &vars, dump, "fivepoints") {
        Ok(envelope) => {
            let data = envelope.get("data").cloned().unwrap_or(json!({}));
            write_points(&points_dir.join("fivePoints.json"), &data);
            out.insert("data".into(), data.clone());
            println!(
                "fivePoints={} points",
                data.get("pointsResModels").and_then(Value::as_array).map(|a| a.len()).unwrap_or(0)
            );
        }
        Err(message) => {
            // Recorded, not fatal: a refusal here points at the sign (path binding) or `validTime`.
            write_points(&points_dir.join("fivePoints.error.txt"), &Value::String(message.clone()));
            out.insert("error".into(), json!(message.clone()));
            println!("fivePoints refused: {message}");
        }
    }
    Ok(Value::Object(out))
}

fn write_points(file: &Path, value: &Value) {
    if let Some(parent) = file.parent() {
        std::fs::create_dir_all(parent).expect("create the points directory");
    }
    let text = match value {
        Value::String(text) => text.clone(),
        other => compact_json(other),
    };
    std::fs::write(file, text).expect("write the points file");
}

/// Compact JSON in the shape fastjson wrote it (no spaces), for the state files.
pub fn compact_json(value: &Value) -> String {
    serde_json::to_string(value).expect("serialise")
}

// ---------------------------------------------------------------- gen-run

/// The pinned plan one `gen-run` carries.
pub struct GenRunPlan {
    pub distance_meters: f64,
    pub duration_seconds: i64,
    /// `--start`: the caller-pinned time axis; both timestamps derive from it, no server clock.
    pub start_millis: Option<i64>,
    pub uuid: String,
    pub run_area_id_override: i64,
    /// `gmttime`'s answer, when one was fetched (absent offline or with `--start`).
    pub server_millis: Option<i64>,
    pub amap_key: String,
    /// `geeToken` / `errorCode` verbatim: the official values are `""` / -999 outside a
    /// GeeGuard callback (code 200).
    pub gee_token: String,
    pub error_code: i32,
}

/// `gen-run`: read the points file, generate the fixes and the packet in the core, write the
/// run file. `--start`/`--uuid` pinned, the output is byte-for-byte reproducible.
pub fn gen_run(
    _client: &dyn campusrun_core::http::HttpClient,
    session: &Session,
    _e2e_root: &Path,
    plan: GenRunPlan,
    points_file: &Path,
    out_file: &Path,
    dump: &mut HttpDump,
) -> i32 {
    let state = read_json(points_file);
    let fence_data = state.get("geofence").cloned().unwrap_or_else(|| {
        panic!(
            "{} has no geofence; run `e2e fetch-points` first",
            points_file.display()
        )
    });
    let rings = fence_data
        .get("geoFences")
        .and_then(Value::as_array)
        .cloned()
        .unwrap_or_default();
    let first_ring = rings.first().unwrap_or_else(|| panic!("fence response carried no usable ring"));
    let vertices: Vec<campusrun_core::api::report::rows::GeoPoint> = first_ring
        .get("points")
        .and_then(Value::as_array)
        .map(|points| {
            points
                .iter()
                .map(|v| campusrun_core::api::report::rows::GeoPoint {
                    latitude: v.get("glat").and_then(Value::as_f64).unwrap_or(0.0),
                    longitude: v.get("glon").and_then(Value::as_f64).unwrap_or(0.0),
                })
                .collect()
        })
        .unwrap_or_default();
    let polygon = inset_ring(&vertices, 8.0);
    let checkpoints = checkpoints_of(&state);

    // `--start` is the caller's pinned time axis: both values derive from it, no server clock.
    // Without it, `startTime` is "server time + the monotonic time since", `stopTime` is the
    // bare device wall clock at the end — the two official assignment points.
    let (start_millis, stop_millis) = match plan.start_millis {
        Some(start) => (start, start + plan.duration_seconds * 1000),
        None => {
            let now = now_millis();
            (now - plan.duration_seconds * 1000, now)
        }
    };

    // The fixes: `campus_gen_track`'s own JSON interface, so the track plan is the same one the
    // FFI callers build.
    let track_input = json!({
        "distanceMeters": plan.distance_meters,
        "durationSeconds": plan.duration_seconds,
        "startMillis": start_millis,
        "checkpoints": checkpoints.iter().map(|p| json!([p.latitude, p.longitude])).collect::<Vec<_>>(),
        "polygon": polygon.iter().map(|p| json!([p.latitude, p.longitude])).collect::<Vec<_>>(),
        "pathWaypoints": Vec::<Value>::new(),
    });
    let fixes: Value = serde_json::from_str(&campusrun_core::api::track::generate_json(&track_input.to_string()))
        .expect("gen_track answer");
    if fixes.get("error").and_then(Value::as_str).is_some() {
        panic!(
            "the core refused the track plan: {}",
            fixes.get("error").and_then(Value::as_str).unwrap_or("")
        );
    }
    let samples_json = fixes.get("samples").cloned().unwrap_or(Value::Array(Vec::new()));
    // The fixes are the `TrackFix` bridge columns (lat/lng/alt/acc/speed/sats/type/t/bdG/
    // locType/rowState/stepDistance); the packet takes the `ReportSample` rows, so this is the
    // same column mapping the Java `packetSamples` did.
    let samples: Vec<ReportSample> = samples_json
        .as_array()
        .map(|fixes| {
            fixes
                .iter()
                .map(|fix| ReportSample {
                    lat: fix.get("lat").and_then(Value::as_f64).unwrap_or(0.0),
                    lng: fix.get("lng").and_then(Value::as_f64).unwrap_or(0.0),
                    timestamp_millis: fix.get("t").and_then(Value::as_i64).unwrap_or(0),
                    accuracy_meters: fix.get("acc").and_then(Value::as_f64).map(|v| v as f32),
                    altitude_meters: fix.get("alt").and_then(Value::as_f64),
                    satellites: fix.get("sats").and_then(Value::as_i64).unwrap_or(0) as i32,
                    row_type: fix.get("type").and_then(Value::as_i64).unwrap_or(0) as i32,
                    // The CLI has no resume rows: a pause ends one record and opens another,
                    // so no sample starts a new segment.
                    starts_new_segment: false,
                    loc_type: fix.get("locType").and_then(Value::as_i64).unwrap_or(1) as i32,
                    row_state: fix.get("rowState").and_then(Value::as_i64).unwrap_or(1) as i32,
                    step_distance: fix.get("stepDistance").and_then(Value::as_f64).unwrap_or(0.0),
                })
                .collect()
        })
        .unwrap_or_default();

    // The reverse geocode of the start; `--offline` passes an empty key, so this stays offline.
    let mut geocoder = Geocoder::new(plan.amap_key.clone());
    let address = samples
        .first()
        .map(|first| geocoder.address_of(first.lat, first.lng))
        .unwrap_or_default();

    let input = packet_input(
        &state,
        &samples,
        start_millis,
        stop_millis,
        plan.duration_seconds,
        &address,
        checkpoints.len(),
        &plan,
        session,
    );
    let report = build_report(&input, &plan.uuid, campusrun_core::api::headers::SALT5);

    let mut out = Map::new();
    out.insert("uuid".into(), json!(plan.uuid));
    out.insert("uid".into(), json!(session.uid));
    out.insert("unid".into(), json!(session.unid));
    out.insert("startMillis".into(), json!(start_millis));
    out.insert("stopMillis".into(), json!(stop_millis));
    out.insert("distanceMeters".into(), json!(plan.distance_meters));
    out.insert("durationSeconds".into(), json!(plan.duration_seconds));
    out.insert("objectKey".into(), json!(report.object_key));
    out.insert("originalSign".into(), json!(report.original_sign));
    out.insert("signature".into(), json!(report.signature));
    out.insert(
        "signFields".into(),
        serde_json::from_str::<Value>(&{
            let mut fields = campusrun_core::api::report::json::JObj::new();
            for (key, value) in &report.sign_fields {
                fields.put(key, campusrun_core::api::report::json::JVal::Str(value.clone()));
            }
            fields.to_json()
        })
        .expect("sign fields"),
    );
    out.insert("bodyJson".into(), json!(report.body_json));
    out.insert("envelopeJson".into(), json!(report.envelope_json));
    out.insert("body".into(), serde_json::from_str::<Value>(&report.body_json).expect("body json"));
    out.insert(
        "rows".into(),
        json!(serde_json::from_str::<Value>(&report.run_data_json)
            .ok()
            .and_then(|v| v.as_array().map(|a| a.len()))
            .unwrap_or(0)),
    );
    out.insert("steps".into(), json!(report.steps));
    out.insert("calorie".into(), json!(report.calorie));
    out.insert("speed".into(), json!(report.speed_stored));
    out.insert("samples".into(), samples_json);

    if let Some(parent) = out_file.parent() {
        std::fs::create_dir_all(parent).expect("create the out directory");
    }
    std::fs::write(out_file, compact_json(&Value::Object(out))).expect("write the run file");

    println!("run={}", out_file.display());
    println!(
        "track samples={} window={}s checkpoints={}",
        samples.len(),
        plan.duration_seconds,
        checkpoints.len()
    );
    println!(
        "body keys=45 sha256={} bytes={}",
        sha256_hex(report.body_json.as_bytes()),
        report.body_json.as_bytes().len()
    );
    println!(
        "totalDis={} totalTime={} totalSteps={} calorie={} speed={} objectKey={}",
        report.distance_meters as i64,
        report.duration_seconds,
        report.steps,
        report.calorie,
        report.speed_stored,
        report.object_key
    );
    println!(
        "startTime={start_millis} stopTime={stop_millis} gmttime={} address=\"{address}\"",
        plan.server_millis
            .map(|ms| ms.to_string())
            .unwrap_or_else(|| "none".to_string())
    );
    println!(
        "geeToken len={} errorCode={}",
        plan.gee_token.len(),
        plan.error_code
    );
    0
}

/// The `ReportInput` the packet builds from, filled from the fetched points and the generated
/// fixes. The windows are invented by [`super::windows`] — the core takes them as input because
/// only a pedometer knows the steps.
#[allow(clippy::too_many_arguments)]
fn packet_input(
    state: &Value,
    samples: &[ReportSample],
    start_millis: i64,
    stop_millis: i64,
    duration_seconds: i64,
    address: &str,
    checkpoint_count: usize,
    plan: &GenRunPlan,
    session: &Session,
) -> ReportInput {
    let policy = state.get("policy");
    let rules = policy.and_then(|p| p.get("runRuleModel"));
    let policy_value = policy.and_then(|p| p.get("policy")).and_then(Value::as_i64).unwrap_or(0) as i32;
    let distance = plan.distance_meters;
    let int_rule = |key: &str| rules.and_then(|r| r.get(key)).and_then(Value::as_i64).unwrap_or(0) as i32;
    let sel_distance = rules
        .map(|r| r.get("minDistance").and_then(Value::as_i64).unwrap_or(distance as i64) as i32)
        .unwrap_or(distance as i32);
    // `UploadFormatEntity.java:487-488` compares it with the unqualified-segment share.
    let unqualified_rate = int_rule("unqualifiedRate");
    // `RunUploadHelper.java:311`: the live path copies `freedomElectronicFence == 1` into
    // `PointJsonEntity.freedomShowFence`.
    let freedom_electronic_fence = rules
        .map(|r| r.get("freedomElectronicFence").and_then(Value::as_i64) == Some(1))
        .unwrap_or(false);
    let run_area_id = if plan.run_area_id_override >= 0 {
        plan.run_area_id_override
    } else {
        first_area_id(policy)
    };
    // `fetch-points` writes this from the parsed rings; a hand-made points file may omit it.
    let geo_fences_json = state.get("geoFencesJson").and_then(Value::as_str).unwrap_or("").to_string();
    let five_points = five_points_of(state);
    let complete = five_points.iter().all(|p| p.passed);

    let windows: Vec<Window> = ten_second_windows(samples, duration_seconds, start_millis)
        .into_iter()
        .map(|w| Window {
            distance: w.distance,
            steps_num: w.steps_num,
            begin_time: w.begin_time,
            end_time: w.end_time,
            id: Some(w.id),
            flag: None,
        })
        .collect();

    println!(
        "checkpoints in packet={checkpoint_count} complete={complete} policy={policy_value} \
         selDistance={sel_distance} selRunTime={}",
        int_rule("minRunTime")
    );

    ReportInput {
        uuid: plan.uuid.clone(),
        uid: session.uid,
        unid: session.unid,
        start_millis,
        stop_millis,
        run_duration_millis: Some(duration_seconds * 1000),
        flag_millis: Some(flag_stamp(start_millis)),
        samples: samples.to_vec(),
        distance_meters: distance,
        total_steps: 0,
        address: address.to_string(),
        five_points,
        geo_fences_json,
        run_area_id,
        freedom_electronic_fence,
        sel_distance,
        policy: policy_value,
        sel_run_time: int_rule("minRunTime"),
        time_interval_seconds: int_rule("timeInterval"),
        complete,
        un_complete_reason: if complete { 0 } else { 1 },
        unauthorized: 0,
        room_id: 0,
        theme_id: -1,
        goal_id: 0,
        sport_type: 1,
        weight_kg: 0.0,
        male: true,
        windows,
        unqualified_rate,
        // The official predicate is `timeInterval >= 10` (`SportRecord.java:263-265`).
        open_time_interval: int_rule("timeInterval") >= 10,
        step_bottom: rules
            .and_then(|r| r.get("stepBottom"))
            .and_then(Value::as_f64)
            .unwrap_or(0.0),
        interval_step_model: int_rule("intervalStepModel"),
        speed_standard: int_rule("speedStandard"),
        speed_top: rules
            .and_then(|r| r.get("speedTop"))
            .and_then(Value::as_f64)
            .unwrap_or(0.0),
        step_top: int_rule("stepTop"),
    }
}

/// `pointsResModels[]` 的 `glat/glng`（GCJ-02），core 自己做最近邻排序。
fn checkpoints_of(state: &Value) -> Vec<campusrun_core::api::report::rows::GeoPoint> {
    state
        .get("fivePoints")
        .and_then(|p| p.get("data"))
        .and_then(|d| d.get("pointsResModels"))
        .and_then(Value::as_array)
        .map(|models| {
            models
                .iter()
                .map(|model| campusrun_core::api::report::rows::GeoPoint {
                    latitude: model.get("glat").and_then(Value::as_f64).unwrap_or(0.0),
                    longitude: model.get("glon").and_then(Value::as_f64).unwrap_or(0.0),
                })
                .collect()
        })
        .unwrap_or_default()
}

/// `pointsResModels[]` when `fetch-points` got an answer; ids start at 1 (real samples are
/// 1-5 / 11-15 / 41-45, never 0). The generated loop visits every checkpoint, so all are passed.
fn five_points_of(state: &Value) -> Vec<FivePoint> {
    state
        .get("fivePoints")
        .and_then(|p| p.get("data"))
        .and_then(|d| d.get("pointsResModels"))
        .and_then(Value::as_array)
        .map(|models| {
            models
                .iter()
                .enumerate()
                .map(|(i, model)| FivePoint {
                    id: (i + 1) as i64,
                    name: model
                        .get("pointName")
                        .and_then(Value::as_str)
                        .unwrap_or("打卡点")
                        .to_string(),
                    gcj02_lat: model
                        .get("glat")
                        .or_else(|| model.get("lat"))
                        .and_then(Value::as_f64)
                        .unwrap_or(0.0),
                    gcj02_lng: model
                        .get("glon")
                        .or_else(|| model.get("lng"))
                        .and_then(Value::as_f64)
                        .unwrap_or(0.0),
                    is_fixed: model.get("isFixed").and_then(Value::as_i64) == Some(1),
                    passed: true,
                    position: i as i64,
                })
                .collect()
        })
        .unwrap_or_default()
}

fn first_area_id(policy: Option<&Value>) -> i64 {
    let areas = policy.and_then(|p| p.get("runAreaModels")).and_then(Value::as_array);
    let Some(areas) = areas else { return -1 };
    if areas.is_empty() {
        return -1;
    }
    areas
        .iter()
        .find(|area| area.get("select").and_then(Value::as_bool) == Some(true))
        .or_else(|| areas.first())
        .and_then(|area| area.get("id"))
        .and_then(Value::as_i64)
        .unwrap_or(-1)
}

fn read_json(file: &Path) -> Value {
    let text = std::fs::read_to_string(file)
        .unwrap_or_else(|error| panic!("cannot read {}; run `e2e fetch-points` first: {error}", file.display()));
    serde_json::from_str(&text).unwrap_or_else(|error| panic!("{file:?} is not JSON: {error}"))
}

pub fn sha256_hex(bytes: &[u8]) -> String {
    use sha2::{Digest, Sha256};
    let mut hasher = Sha256::new();
    hasher.update(bytes);
    let digest = hasher.finalize();
    digest.iter().map(|b| format!("{b:02x}")).collect()
}

// ---------------------------------------------------------------- upload

/// The pause between the OBS `PUT` and `save/record` (`isSessionIdPause`).
pub const DEFAULT_PAUSE_SECONDS: u64 = 30;

const BUCKET: &str = "iydsj-hbase-hot";
const CONTENT_TYPE: &str = "text/plain";

/// `upload`: server clock, presigned ticket, `PUT`, a pause, then `save/record` — the dex's
/// order (`RunUploadHelper`). The body is the same bytes `gen-run` wrote.
pub fn upload(
    client: &dyn campusrun_core::http::HttpClient,
    session: &Session,
    run_file: &Path,
    print_only: bool,
    pause_seconds: u64,
    dump: &mut HttpDump,
) -> i32 {
    let run = read_json(run_file);
    let body_json = run
        .get("bodyJson")
        .and_then(Value::as_str)
        .unwrap_or_else(|| panic!("{run_file:?} is missing bodyJson"))
        .to_string();
    let envelope_json = run
        .get("envelopeJson")
        .and_then(Value::as_str)
        .unwrap_or_else(|| panic!("{run_file:?} is missing envelopeJson"))
        .to_string();
    let object_key = run
        .get("objectKey")
        .and_then(Value::as_str)
        .unwrap_or_else(|| panic!("{run_file:?} is missing objectKey"))
        .to_string();

    let body_keys = serde_json::from_str::<Value>(&body_json)
        .ok()
        .and_then(|v| v.as_object().map(|o| o.len()))
        .unwrap_or(0);
    println!(
        "upload body keys={body_keys} sha256={} bytes={}",
        sha256_hex(body_json.as_bytes()),
        body_json.as_bytes().len()
    );
    println!(
        "objectKey={object_key} originalSign={} signature={}",
        run.get("originalSign").and_then(Value::as_str).unwrap_or(""),
        run.get("signature").and_then(Value::as_str).unwrap_or("")
    );
    if print_only {
        println!("--print-only: nothing sent");
        return 0;
    }

    let server_millis = match gmt_time(client, session, dump) {
        Ok(ms) => ms,
        Err(message) => {
            println!("gmttime unavailable: {message}");
            println!("FAILED at gmttime; upload not attempted");
            return 3;
        }
    };
    let drift = server_millis - now_millis();
    println!("gmttime={server_millis} drift={drift}ms");
    if drift.abs() > 5 * 60 * 1000 {
        println!(
            "WARNING: device clock is {}s off the server; regenerate the run with `gen-run --start` \
             if the server refuses the window",
            drift / 1000
        );
    }

    let ticket = match obs_ticket(client, session, &object_key, dump) {
        Ok(ticket) => ticket,
        Err(message) => {
            println!("obsTicket failed: {message}");
            return 3;
        }
    };
    let headers = ticket
        .get("actualSignedRequestHeaders")
        .cloned()
        .unwrap_or(Value::Object(Map::new()));
    let signed_url = ticket
        .get("signedUrl")
        .and_then(Value::as_str)
        .unwrap_or_default()
        .to_string();
    println!(
        "obs signedUrl host={} headers={}",
        host_of(&signed_url),
        headers.as_object().map(|o| o.len()).unwrap_or(0)
    );

    // The presigned PUT itself: `http::put_bytes` with the no-redirect policy (a signed URL
    // must not be retried with another body, so a 3xx is an answer the caller sees).
    let header_pairs: Vec<(String, String)> = headers
        .as_object()
        .map(|object| {
            object
                .iter()
                .map(|(name, value)| {
                    let value = match value {
                        Value::String(text) => text.clone(),
                        other => other.to_string(),
                    };
                    (name.clone(), value)
                })
                .collect()
        })
        .unwrap_or_default();
    let put_result = campusrun_core::http::put_bytes(client, &signed_url, &header_pairs, envelope_json.as_bytes());
    let (put_status, put_body, put_failure) = match put_result {
        Ok(response) => (
            response.status as i64,
            response.text_lossy(),
            String::new(),
        ),
        Err(error) => (0, String::new(), error.to_string()),
    };
    println!(
        "obs PUT status={}{}{}",
        put_status,
        if put_failure.is_empty() { String::new() } else { format!(" failure={put_failure}") },
        if put_body.is_empty() { String::new() } else { format!(" body={}", preview(&put_body, 300)) },
    );
    if put_status != 200 {
        println!("FAILED at OBS PUT; save/record not attempted");
        return 4;
    }

    if pause_seconds > 0 {
        println!("waiting {pause_seconds}s (isSessionIdPause)");
        std::thread::sleep(std::time::Duration::from_secs(pause_seconds));
    }

    match post_row(client, session, "saveRecord", Some(&body_json), &[], dump, "save-record") {
        Ok(envelope) => {
            println!("save/record ok: {envelope}");
            0
        }
        Err(message) => {
            println!("save/record refused: {message}");
            5
        }
    }
}

/// `GET api/v3/getserver/gmttime` through the core's row; the clock check of the upload chain.
fn gmt_time(
    client: &dyn campusrun_core::http::HttpClient,
    session: &Session,
    dump: &mut HttpDump,
) -> Result<i64, String> {
    let envelope = post_row(client, session, "gmttime", None, &[], dump, "gmttime")?;
    server_millis_of(&envelope)
        .ok_or_else(|| format!("gmttime returned no usable number: {envelope}"))
}

/// The presigned `PUT` ticket: `POST api/obs/temporary/url` with method `Put`.
fn obs_ticket(
    client: &dyn campusrun_core::http::HttpClient,
    session: &Session,
    object_key: &str,
    dump: &mut HttpDump,
) -> Result<Value, String> {
    let body = api::ordered_object(&[
        ("bucketName", json!(BUCKET)),
        ("objectKey", json!(object_key)),
        ("method", json!("Put")),
        ("contentType", json!(CONTENT_TYPE)),
    ]);
    let envelope = post_row(client, session, "obsTicket", Some(&body), &[], dump, "obs-ticket")?;
    data_of(&envelope, "obsTicket")
}

fn host_of(url: &str) -> String {
    let Some(start) = url.find("://") else { return url.to_string() };
    let rest = &url[start + 3..];
    match rest.find('/') {
        Some(end) => rest[..end].to_string(),
        None => rest.to_string(),
    }
}

fn preview(text: &str, limit: usize) -> String {
    if text.len() <= limit {
        text.to_string()
    } else {
        format!("{}...", &text[..limit])
    }
}
