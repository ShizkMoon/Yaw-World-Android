//! Replays `core/fixtures/collector_corpus.json` through the Rust collector.
//!
//! The corpus was produced by the Kotlin judgment layer this crate replaced
//! (`CollectorCorpusGeneratorTest`, deleted with `RunSessionMachine` / `RunTrack` /
//! `TrackPointScore` / `TenSecondSampler`). Each case is a `start` document (begin a run, or restore
//! one from a persisted session) plus the ops Kotlin pushed and the answer it gave for each. The
//! engine must reproduce the answers field by field, otherwise a runner's track would change shape
//! the day the client switched over.
//!
//! Four columns have no Kotlin oracle and are pinned by this corpus against the generator's
//! explicit rule instead (`locType` from the provider, `rowState` from the screen broadcasts,
//! `stepDistance` at `0.0`, and `rowType = 3` outside the fence): the generator writes what the
//! documented mapping says, so the rule itself is under test here as well.

use campusrun_core::collect::{
    BeginRequest, Collector, FixAnswer, FixRequest, NowRequest, RestoreRequest, ScreenStateRequest,
    Status, TickRequest,
};
use serde_json::Value;

fn corpus() -> Value {
    let text = std::fs::read_to_string(concat!(
        env!("CARGO_MANIFEST_DIR"),
        "/fixtures/collector_corpus.json"
    ))
    .expect("the collector corpus is committed");
    serde_json::from_str(&text).expect("the collector corpus is JSON")
}

#[test]
fn every_case_replays_to_the_answers_kotlin_gave() {
    let corpus = corpus();
    assert_eq!(
        corpus["version"].as_i64(),
        Some(1),
        "unknown corpus version"
    );
    let cases = corpus["cases"].as_array().expect("cases");
    assert!(cases.len() >= 10, "the corpus covers the judgment branches");
    let mut failures = Vec::new();
    for case in cases {
        let name = case["name"].as_str().expect("case name");
        let start = &case["start"];
        let mut collector = Collector::new();
        match start["kind"].as_str() {
            Some("begin") => {
                let request: BeginRequest =
                    serde_json::from_value(start.clone()).expect("a begin document");
                collector.begin(&request);
            }
            Some("restore") => {
                let request: RestoreRequest =
                    serde_json::from_value(start.clone()).expect("a restore document");
                collector.restore(&request);
                // The rest of the document is the stored session (inputs: `accumulatedMillis` there
                // is the persisted pre-death total). What Kotlin's `RunSessionMachine.restore`
                // answered is under `restored`, so that is what the engine's snapshot answers to.
                let expected = &start["restored"];
                let snapshot = serde_json::to_value(collector.snapshot()).expect("snapshot");
                let mut scratch = Vec::new();
                for key in [
                    "status",
                    "elapsedMillis",
                    "accumulatedMillis",
                    "distanceMeters",
                    "sampleCount",
                    "windowRows",
                    "rowState",
                ] {
                    compare(
                        name,
                        key,
                        &expected[key],
                        &snapshot[key],
                        false,
                        &mut scratch,
                    );
                }
                failures.extend(scratch);
            }
            other => panic!("{name}: unknown start kind {other:?}"),
        }

        let ops = case["ops"].as_array().expect("ops");
        let expected = case["expected"].as_array().expect("expected");
        assert_eq!(ops.len(), expected.len(), "{name}: one answer per op");
        for (index, (op, expected)) in ops.iter().zip(expected).enumerate() {
            let actual = run(&mut collector, op);
            let mut scratch = Vec::new();
            compare(
                name,
                &format!("op{index}:{}", op["op"].as_str().unwrap_or("?")),
                expected,
                &actual,
                false,
                &mut scratch,
            );
            failures.extend(scratch);
        }
    }
    assert!(
        failures.is_empty(),
        "{} disagreement(s) with the Kotlin oracle:\n{}",
        failures.len(),
        failures.join("\n")
    );
}

/// One op, through the same entry point the client calls, answered as JSON.
fn run(collector: &mut Collector, op: &Value) -> Value {
    match op["op"].as_str() {
        Some("fix") => {
            let request: FixRequest = serde_json::from_value(op.clone()).expect("a fix document");
            let answer: FixAnswer = collector.fix(&request);
            serde_json::to_value(answer).expect("a fix answer")
        }
        Some("tick") => {
            let request: TickRequest = serde_json::from_value(op.clone()).expect("a tick document");
            serde_json::to_value(collector.tick(&request)).expect("a tick answer")
        }
        Some("pause") | Some("resume") | Some("finish") => {
            let request: NowRequest = serde_json::from_value(op.clone()).expect("a clock document");
            match op["op"].as_str().expect("op") {
                "pause" => collector.pause(request.now_elapsed_millis),
                "resume" => collector.resume(request.now_elapsed_millis),
                _ => collector.finish(request.now_elapsed_millis),
            }
            serde_json::to_value(collector.snapshot()).expect("a snapshot")
        }
        Some("screen") => {
            let request: ScreenStateRequest =
                serde_json::from_value(op.clone()).expect("a screen document");
            collector.screen_state(&request);
            serde_json::to_value(collector.snapshot()).expect("a snapshot")
        }
        other => panic!("unknown op {other:?}"),
    }
}

/// Collects every disagreement instead of stopping at the first, so one run of the test reports the
/// whole shape of a drift.
fn compare(
    case: &str,
    path: &str,
    expected: &Value,
    actual: &Value,
    exact: bool,
    out: &mut Vec<String>,
) {
    match expected {
        Value::Null => {
            if !actual.is_null() {
                out.push(format!("{case} {path}: expected null, got {actual}"));
            }
        }
        Value::Bool(want) => {
            if actual.as_bool() != Some(*want) {
                out.push(format!("{case} {path}: expected {want}, got {actual}"));
            }
        }
        Value::String(want) => {
            if actual.as_str() != Some(want.as_str()) {
                out.push(format!("{case} {path}: expected {want:?}, got {actual}"));
            }
        }
        Value::Number(want) => {
            let want = want.as_f64().expect("a number");
            match actual.as_f64() {
                Some(got) if got == want => {}
                other => out.push(format!("{case} {path}: expected {want}, got {other:?}")),
            }
        }
        Value::Array(want) => {
            let Some(items) = actual.as_array() else {
                out.push(format!("{case} {path}: expected an array, got {actual}"));
                return;
            };
            if want.len() != items.len() {
                out.push(format!(
                    "{case} {path}: expected {} entries, got {}",
                    want.len(),
                    items.len()
                ));
                return;
            }
            for (index, (want, got)) in want.iter().zip(items).enumerate() {
                compare(case, &format!("{path}[{index}]"), want, got, exact, out);
            }
        }
        Value::Object(want) => {
            let Some(fields) = actual.as_object() else {
                out.push(format!("{case} {path}: expected an object, got {actual}"));
                return;
            };
            if exact && fields.len() != want.len() {
                let mut have: Vec<_> = fields.keys().cloned().collect();
                let mut missing: Vec<_> = want
                    .keys()
                    .filter(|key| !fields.contains_key(*key))
                    .cloned()
                    .collect();
                have.sort();
                missing.sort();
                out.push(format!(
                    "{case} {path}: expected keys {missing:?} missing; field set {have:?}"
                ));
            }
            for (key, value) in want {
                // `op` labels the answer; it is not a field the engine returns.
                if key == "op" {
                    continue;
                }
                // A row, and the two halves of a window row, are wire shapes: their key set is the
                // contract. Everything above them is an answer whose extra keys are the run
                // snapshot, so only the keys the corpus names are compared.
                let exact_here = exact || matches!(key.as_str(), "row" | "steps" | "speed");
                match fields.get(key) {
                    Some(field) => compare(
                        case,
                        &format!("{path}.{key}"),
                        value,
                        field,
                        exact_here,
                        out,
                    ),
                    None if value.is_null() => {}
                    None => out.push(format!("{case} {path}.{key}: missing, expected {value}")),
                }
            }
        }
    }
}

#[test]
fn the_snapshot_of_a_finished_run_carries_the_exit_numbers() {
    let corpus = corpus();
    let case = corpus["cases"]
        .as_array()
        .expect("cases")
        .iter()
        .find(|case| case["name"] == "straight_gps_run")
        .expect("the straight run");
    let mut collector = Collector::new();
    let request: BeginRequest =
        serde_json::from_value(case["start"].clone()).expect("a begin document");
    collector.begin(&request);
    for op in case["ops"].as_array().expect("ops") {
        run(&mut collector, op);
    }
    let snapshot = collector.snapshot();
    // Twelve fixes eleven metres apart, each hop just under the pace gate's 2.0 min/km floor.
    assert!(
        (snapshot.distance_meters - 122.0).abs() < 2.0,
        "{}",
        snapshot.distance_meters
    );
    assert_eq!(snapshot.status, Status::Finished);
    assert_eq!(snapshot.accumulated_millis, 60_000);
    assert_eq!(snapshot.sample_count, 12);
    assert_eq!(snapshot.window_rows, 5);
}
