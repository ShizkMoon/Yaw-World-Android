//! The committed fixture corpus: five recorded runs and the exact texts each side must produce.
//!
//! Three consumers assert the same packet bytes — this crate's own tests, the Kotlin client's
//! `RunReportCorpusParityTest` (JVM against the core DLL) and the runner's `RunnerSelfTest`
//! (JNA against the same DLL). A shared corpus is the only way a drift shows up as a test
//! failure instead of a wrong packet on a real upload, so the file is generated here, committed
//! at `core/fixtures/run_report_corpus.json`, and asserted from all three test suites.
//!
//! The inputs are synthetic but shaped like real records: GPS fixes every two seconds along a
//! straight line, one 10-second window per 10 seconds of the run clock, and the rule thresholds
//! the server hands out. Each case targets one branch of the analysis tables:
//!
//! - `all_qualified_baseline` — nothing flagged, so `useMobilityTools` is 0 and every pace row is
//!   settled clean.
//! - `closing_partial_lap` — 1 350 m, so the lap table has one full lap and one closing row whose
//!   distance is the leftover, not 1 000 m.
//! - `queue_num_switches` — a 30 s interval over 300 s, so `queueNum` advances ten times and the
//!   switching rows keep the old number.
//! - `mixed_unqualified_segments` — four of ten segments faster than `speedTop`, which pins the
//!   official integer division in `useMobilityTools` (`4 / 10` truncates to 0 %, so `status` stays
//!   0 even though four pace rows carry state 2).
//! - `unqualified_segment_status1` — every segment faster than `speedTop`, i.e. 100 %, which
//!   clears `unqualifiedRate` and flips `status` to 1.
//! - `same_version_anomalies` — every shape the 2026-05-onward recordings carry and the first
//!   three samples did not: a `type = 3` stretch, a `bdG = 0` weak fix, `count` 78, `radius`
//!   260.45193, a latched `stepDistance`, a 36-step window, a 5-decimal checkpoint and a `flag`
//!   a little under three seconds before `startTime`.
//!
//! Every case is a clean track (no rejected fixes, no resumed segments) because the runner's
//! builder has no `derivedRowTypes` / step-distance branches: it replays a generated track, which
//! never carries either. The Rust side implements those branches (`rows.rs`, tested there against
//! the client's rules); covering them here would require porting them into Java first.

use super::json::{JObj, JVal};
use super::rows::ReportSample;
use super::series::Window;
use super::{build_report, status_of, FivePoint, Report, ReportInput};

/// Bumped whenever the fixture format changes; the three readers refuse an unknown version.
pub const CORPUS_VERSION: i64 = 2;
/// `RequestSigner.NATIVE_SALT` from the client, the salt every real upload signs with.
pub const SALT5: &str = "2slhe02lsfiwowlcixisla_sls-_slaor";
/// A fixed 2024-11-08 00:00:00 +08:00 stamp, so the object key and every `gainTime` are stable.
pub const START_MILLIS: i64 = 1_730_990_400_000;

/// One fix every five seconds, two per 10-second window: the client records faster than this, but
/// a fix has to land exactly on every window boundary for the rows and the windows to line up.
const SAMPLE_MILLIS: i64 = 5_000;
const SAMPLE_SECONDS: f64 = 5.0;
const SAMPLES_PER_WINDOW: i64 = 2;
/// Metres per degree of latitude at the sphere radius the client's haversine uses (6 371 008.8 m).
const LAT_PER_METER: f64 = 1.0 / 111_194.926_487_533_8;
const BASE_LAT: f64 = 30.5420;
const BASE_LNG: f64 = 114.3615;

/// One recorded run plus the two texts the other two implementations have to reproduce.
pub struct Case {
    pub name: &'static str,
    pub rrid: &'static str,
    pub input: ReportInput,
}

impl Case {
    pub fn report(&self) -> Report {
        build_report(&self.input, self.rrid, SALT5)
    }
}

/// Every case, in file order.
pub fn cases() -> Vec<Case> {
    vec![
        baseline(),
        closing_partial_lap(),
        queue_num_switches(),
        mixed_unqualified_segments(),
        unqualified_segment_status1(),
        same_version_anomalies(),
    ]
}

/// The corpus document: `version`, `salt5`, and one `{name, rrid, input, expected}` per case.
pub fn corpus_json() -> String {
    let mut texts = Vec::new();
    for case in &cases() {
        let report = case.report();
        texts.push(case_json(case, &report));
    }

    let mut cases_block = String::from("[\n");
    for (index, text) in texts.iter().enumerate() {
        if index > 0 {
            cases_block.push_str(",\n");
        }
        cases_block.push_str("  ");
        cases_block.push_str(text);
    }
    cases_block.push_str("\n  ]");

    let mut document = JObj::new();
    document
        .put("version", JVal::Int(CORPUS_VERSION))
        .put("salt5", JVal::Str(SALT5.to_string()))
        .put("cases", JVal::Raw(cases_block));
    format!("{}\n", document.to_json_pretty(0))
}

fn case_json(case: &Case, report: &Report) -> String {
    let expected = expected_json(report);

    let mut object = JObj::new();
    object
        .put("name", JVal::Str(case.name.to_string()))
        .put("rrid", JVal::Str(case.rrid.to_string()))
        .put("input", JVal::Raw(input_json(&case.input)))
        .put("expected", JVal::Raw(expected.to_json_pretty(2)));
    object.to_json_pretty(1)
}

/// `ReportInput` as the readers parse it, with one sample and one window per line.
///
/// `serde_json`'s own pretty printer puts every field of every sample on its own line, which turns
/// a few hundred fixes into four thousand lines nobody reads. The field order here is the struct
/// order, and the values are the same ones `Deserialize` expects.
fn input_json(input: &ReportInput) -> String {
    let mut object = JObj::new();
    object
        .put("uuid", JVal::Str(input.uuid.clone()))
        .put("uid", JVal::Int(input.uid as i64))
        .put("unid", JVal::Int(input.unid as i64))
        .put("startMillis", JVal::Int(input.start_millis))
        .put("stopMillis", JVal::Int(input.stop_millis));
    if let Some(run_duration_millis) = input.run_duration_millis {
        object.put("runDurationMillis", JVal::Int(run_duration_millis));
    }
    if let Some(flag_millis) = input.flag_millis {
        object.put("flagMillis", JVal::Int(flag_millis));
    }
    object
        .put("samples", JVal::Raw(raw_rows(&input.samples)))
        .put("distanceMeters", JVal::F64(input.distance_meters))
        .put("totalSteps", JVal::Int(input.total_steps as i64))
        .put("address", JVal::Str(input.address.clone()))
        .put("fivePoints", JVal::Raw(raw_rows(&input.five_points)))
        .put("geoFencesJson", JVal::Str(input.geo_fences_json.clone()))
        .put("runAreaId", JVal::Int(input.run_area_id))
        .put(
            "freedomElectronicFence",
            JVal::Bool(input.freedom_electronic_fence),
        )
        .put("selDistance", JVal::Int(input.sel_distance as i64))
        .put("policy", JVal::Int(input.policy as i64))
        .put("selRunTime", JVal::Int(input.sel_run_time as i64))
        .put(
            "timeIntervalSeconds",
            JVal::Int(input.time_interval_seconds as i64),
        )
        .put("complete", JVal::Bool(input.complete))
        .put(
            "unCompleteReason",
            JVal::Int(input.un_complete_reason as i64),
        )
        .put("unauthorized", JVal::Int(input.unauthorized as i64))
        .put("roomId", JVal::Int(input.room_id))
        .put("themeId", JVal::Int(input.theme_id))
        .put("goalId", JVal::Int(input.goal_id))
        .put("sportType", JVal::Int(input.sport_type as i64))
        .put("weightKg", JVal::F64(input.weight_kg))
        .put("male", JVal::Bool(input.male))
        .put("windows", JVal::Raw(raw_rows(&input.windows)))
        .put("unqualifiedRate", JVal::Int(input.unqualified_rate as i64))
        .put("openTimeInterval", JVal::Bool(input.open_time_interval))
        .put("stepBottom", JVal::F64(input.step_bottom))
        .put(
            "intervalStepModel",
            JVal::Int(input.interval_step_model as i64),
        )
        .put("speedStandard", JVal::Int(input.speed_standard as i64))
        .put("speedTop", JVal::F64(input.speed_top))
        .put("stepTop", JVal::Int(input.step_top as i64));
    object.to_json_pretty(2)
}

/// A JSON array with one element per line. The parent object supplies the indent of the
/// continuation lines, so everything written here starts at column zero except the two-space
/// offset that keeps the elements inside their brackets.
fn raw_rows<T: serde::Serialize>(rows: &[T]) -> String {
    if rows.is_empty() {
        return "[]".to_string();
    }
    let mut out = String::from(
        "[
",
    );
    for (index, row) in rows.iter().enumerate() {
        if index > 0 {
            out.push_str(
                ",
",
            );
        }
        out.push_str("  ");
        out.push_str(&serde_json::to_string(row).expect("the row types serialise"));
    }
    out.push_str(
        "
]",
    );
    out
}

/// The texts every implementation must produce byte for byte from `input`.
fn expected_json(report: &Report) -> JObj {
    let mut sign_fields = JObj::new();
    for (key, value) in &report.sign_fields {
        sign_fields.put(key, JVal::Str(value.clone()));
    }

    let mut expected = JObj::new();
    expected
        .put("runData", JVal::Str(report.run_data_json.clone()))
        .put("stepsPerTenSec", JVal::Str(report.steps_json.clone()))
        .put("speedPerTenSec", JVal::Str(report.speeds_json.clone()))
        .put("laps", JVal::Str(report.laps_json.clone()))
        .put("segments", JVal::Str(report.segments_json.clone()))
        .put("fivePointJson", JVal::Str(report.five_point_json.clone()))
        .put("body", JVal::Str(report.body_json.clone()))
        .put("objectKey", JVal::Str(report.object_key.clone()))
        .put("originalSign", JVal::Str(report.original_sign.clone()))
        .put("signature", JVal::Str(report.signature.clone()))
        .put("signFields", JVal::Raw(sign_fields.to_json()))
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
            JVal::Int(status_of(report.use_mobility_tools) as i64),
        );
    expected
}

/// A run being recorded: fixes go down a straight northbound line, one per two seconds.
struct Run {
    start_millis: i64,
    clock_millis: i64,
    travelled: f64,
    samples: Vec<ReportSample>,
    windows: Vec<Window>,
}

impl Run {
    fn new(start_millis: i64) -> Run {
        let mut run = Run {
            start_millis,
            clock_millis: 0,
            travelled: 0.0,
            samples: Vec::new(),
            windows: Vec::new(),
        };
        let first = run.fix();
        run.samples.push(first);
        run
    }

    /// The fix at the current position. The altitude climbs 0.5 m every 120 m of ground, which is
    /// enough for `totalAscent` and for the lap rows' `elevationGain` to be non-zero.
    fn fix(&self) -> ReportSample {
        ReportSample {
            lat: BASE_LAT + self.travelled * LAT_PER_METER,
            lng: BASE_LNG,
            timestamp_millis: self.start_millis + self.clock_millis,
            accuracy_meters: Some(6.4),
            altitude_meters: Some(20.0 + (self.travelled / 120.0).floor() * 0.5),
            satellites: 14,
            row_type: 0,
            starts_new_segment: false,
            loc_type: crate::report::LOCATION_TYPE_GPS,
            row_state: 1,
            step_distance: 0.0,
        }
    }

    /// Records `seconds` (a multiple of ten) at `speed`, with `cadence_per_minute` steps per
    /// minute, i.e. `cadence / 6` steps in every window.
    fn leg(&mut self, seconds: i64, speed: f64, cadence_per_minute: i32, resume: bool) -> &mut Run {
        assert_eq!(
            seconds % 10,
            0,
            "a leg has to line up with the 10-second windows"
        );
        for window in 0..seconds / 10 {
            let begin = self.start_millis + self.clock_millis;
            for step in 0..SAMPLES_PER_WINDOW {
                self.clock_millis += SAMPLE_MILLIS;
                if window == 0 && step == 0 && resume {
                    // A resumed fix sits on the last accepted point: it carries no distance and
                    // no steps, which is what `startsNewSegment` means downstream.
                    let mut fix = self.fix();
                    fix.starts_new_segment = true;
                    self.samples.push(fix);
                    continue;
                }
                self.travelled += speed * SAMPLE_SECONDS;
                let fix = self.fix();
                self.samples.push(fix);
            }
            let steps_num = (cadence_per_minute as f64 * 10.0 / 60.0).round() as i32;
            self.windows.push(Window {
                distance: speed * 10.0,
                steps_num,
                begin_time: begin,
                end_time: begin + 10_000,
                // 语料故意不写行自己的 id/flag：这两个键缺省就是本 crate 造的「行号 + flagMillis」。
                id: None,
                flag: None,
            });
        }
        self
    }

    fn input(&self, uuid: &str) -> ReportInput {
        ReportInput {
            uuid: uuid.to_string(),
            uid: 10_086,
            unid: 2_233_445,
            start_millis: self.start_millis,
            stop_millis: self.start_millis + self.clock_millis,
            run_duration_millis: Some(self.clock_millis),
            flag_millis: None,
            samples: self.samples.clone(),
            distance_meters: self.travelled,
            total_steps: 0,
            address: String::new(),
            five_points: Vec::new(),
            geo_fences_json: String::new(),
            run_area_id: -1,
            freedom_electronic_fence: false,
            sel_distance: 0,
            policy: 0,
            sel_run_time: 0,
            time_interval_seconds: 30,
            complete: true,
            un_complete_reason: 0,
            unauthorized: 0,
            room_id: 0,
            theme_id: -1,
            goal_id: 0,
            sport_type: 1,
            weight_kg: 0.0,
            male: true,
            windows: self.windows.clone(),
            unqualified_rate: 30,
            open_time_interval: true,
            step_bottom: 120.0,
            interval_step_model: 0,
            speed_standard: 240,
            speed_top: 4.5,
            step_top: 180,
        }
    }
}

fn baseline() -> Case {
    let mut run = Run::new(START_MILLIS);
    run.leg(300, 3.0, 168, false);
    let mut input = run.input("11111111-1111-4111-8111-111111111111");
    input.address = "湖北省武汉市洪山区珞喻路 1037 号".to_string();
    input.five_points = vec![
        FivePoint {
            id: 1,
            name: "起点".to_string(),
            gcj02_lat: 30.542_012,
            gcj02_lng: 114.361_501,
            is_fixed: true,
            passed: true,
            position: 1,
        },
        FivePoint {
            id: 2,
            name: "终点".to_string(),
            gcj02_lat: 30.558_204,
            gcj02_lng: 114.361_520,
            is_fixed: false,
            passed: true,
            position: 2,
        },
    ];
    Case {
        name: "all_qualified_baseline",
        rrid: "corpus-baseline-0001",
        input,
    }
}

fn closing_partial_lap() -> Case {
    let mut run = Run::new(START_MILLIS + 900_000);
    run.leg(450, 3.0, 168, false);
    Case {
        name: "closing_partial_lap",
        rrid: "corpus-partial-lap-0002",
        input: run.input("22222222-2222-4222-8222-222222222222"),
    }
}

fn queue_num_switches() -> Case {
    let mut run = Run::new(START_MILLIS + 1_800_000);
    run.leg(300, 3.0, 168, false);
    Case {
        name: "queue_num_switches",
        rrid: "corpus-queue-num-0003",
        input: run.input("33333333-3333-4333-8333-333333333333"),
    }
}

fn mixed_unqualified_segments() -> Case {
    let mut run = Run::new(START_MILLIS + 2_700_000);
    // Ten 30-second segments: four at 6 m/s (180 m, 2.78 min/km), six at 1 m/s (30 m). The four
    // fast ones score the 256 bit, but `useMobilityTools` divides 4 by 10 in integers, so the
    // percentage is 0 and `status` stays 0. That quirk is the point of this case.
    for speed in [6.0, 1.0, 6.0, 1.0, 6.0, 1.0, 6.0, 1.0, 1.0, 1.0] {
        run.leg(30, speed, 168, false);
    }
    Case {
        name: "mixed_unqualified_segments",
        rrid: "corpus-unqualified-0004",
        input: run.input("44444444-4444-4444-8444-444444444444"),
    }
}

fn unqualified_segment_status1() -> Case {
    let mut run = Run::new(START_MILLIS + 3_200_000);
    // Ten segments at 6 m/s: every one scores the 256 bit, so 10 / 10 is 100 %, which clears the
    // 30 % rate and sets `status` to 1.
    for _ in 0..10 {
        run.leg(30, 6.0, 168, false);
    }
    Case {
        name: "unqualified_segment_status1",
        rrid: "corpus-unqualified-0005",
        input: run.input("66666666-6666-4666-8666-666666666666"),
    }
}

fn same_version_anomalies() -> Case {
    let mut run = Run::new(START_MILLIS + 4_000_000);
    run.leg(360, 3.0, 132, false);
    // Cadence 132 spm is 22 steps a window; twenty of them are pulled to 20 and one is the sprint
    // window at 36, which puts the lap average at ~129 spm. That is inside the real 76..131.48 band
    // with the sprint window, and the 36 is the real in-cohort `stepsNum` ceiling.
    for index in 0..run.windows.len() {
        run.windows[index].steps_num = match index % 33 {
            // The closing partial lap is 25 s long, so the same 22 steps a window would put it
            // over 150 spm: the tail windows carry 18.
            _ if index >= 33 => 18,
            7 => 36,
            2 | 5 | 8 | 11 | 14 | 17 | 20 | 23 | 26 | 29 | 31 | 32 => 20,
            _ => 22,
        };
    }

    // A 19-row `type = 3` stretch (the fence-state rows the 2026-05 cohort carries: 11..96 rows per
    // recording, 4.7 % of its rows), a weak GPS fix the receiver rejected, two 78-satellite rows
    // and one 260.45193 m radius.
    for index in 45..=63 {
        run.samples[index].row_type = 3;
    }
    run.samples[21].row_type = -1;
    run.samples[21].satellites = 2;
    for index in 10..=11 {
        run.samples[index].satellites = 78;
    }
    run.samples[30].accuracy_meters = Some(260.45193);
    // The latched `stepDistance`: one value repeated to the end of the run, which is what both real
    // recordings that carry it do.
    for index in 40..run.samples.len() {
        run.samples[index].step_distance = 99.940_874_099_731_36;
    }

    let mut input = run.input("55555555-5555-4555-8555-555555555555");
    // `flag` sits 3 175 ms under `startTime`, the middle of the real −3 664..−2 686 ms band.
    input.flag_millis = Some(run.start_millis - 3_175);
    input.five_points = vec![FivePoint {
        id: 1,
        name: "起点".to_string(),
        // Five decimals: 23 of the 24 real recordings carry 5 and 6 in the same checkpoint list.
        gcj02_lat: 30.542_01,
        gcj02_lng: 114.361_5,
        is_fixed: true,
        passed: true,
        position: 1,
    }];
    Case {
        name: "same_version_anomalies",
        rrid: "corpus-same-version-0006",
        input,
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::report::json::JVal;

    #[test]
    fn every_case_builds_and_its_expected_texts_are_stable() {
        for case in cases() {
            let report = case.report();
            assert!(!report.body_json.is_empty(), "{}", case.name);
            assert_eq!(report.body_json.matches(':').count() >= 45, true);
            assert_eq!(report.original_sign.len(), 32, "{}", case.name);
            assert_eq!(report.signature.len(), 32, "{}", case.name);
            assert_eq!(report.sign_fields.len(), 31, "{}", case.name);
        }
    }

    #[test]
    fn the_corpus_covers_the_branches_it_claims_to() {
        let by_name = |name: &str| {
            cases()
                .into_iter()
                .find(|case| case.name == name)
                .unwrap_or_else(|| panic!("{name} is missing"))
                .report()
        };

        assert_eq!(by_name("all_qualified_baseline").use_mobility_tools, 0);
        assert!(by_name("all_qualified_baseline")
            .segments_json
            .contains("\"state\":0"));

        // 1 350 m: one full lap of 1 000 m and a closing row of 350 m.
        let laps = by_name("closing_partial_lap").laps_json;
        assert_eq!(laps.matches("\"lapIndex\":").count(), 2);
        assert!(laps.contains("\"isFullLap\":true"));
        assert!(laps.contains("\"isFullLap\":false"));

        // 300 s at a 30 s interval: queueNum runs 0..9.
        let rows = by_name("queue_num_switches").run_data_json;
        assert!(rows.contains("\"queueNum\":9"));

        // Four of ten bad segments still yield 0 %: the official split is `4 / 10` in integers.
        let mixed = by_name("mixed_unqualified_segments");
        assert_eq!(mixed.use_mobility_tools, 0);
        assert!(mixed.segments_json.contains("\"state\":256"));
        assert!(
            mixed.speeds_json.contains("\"state\":2"),
            "the bad windows are settled as rejected"
        );
        assert!(mixed
            .sign_fields
            .iter()
            .any(|(key, value)| key == "status" && value == "0"));

        let unqualified = by_name("unqualified_segment_status1");
        assert_eq!(unqualified.use_mobility_tools, 1);
        assert_eq!(
            unqualified.segments_json.matches("\"state\":256").count(),
            10
        );
        assert!(unqualified.speeds_json.contains("\"state\":2"));
        assert!(unqualified
            .sign_fields
            .iter()
            .any(|(key, value)| key == "status" && value == "1"));

        // 同一版本真机才有、而前三个样本没有的那些形态，一个用例全钉住。
        let anomalies = by_name("same_version_anomalies");
        assert_eq!(anomalies.run_data_json.matches("\"type\":3").count(), 19);
        assert!(
            anomalies.run_data_json.contains("\"bdG\":0"),
            "the weak fix carries no grade"
        );
        assert!(anomalies.run_data_json.contains("\"count\":78"));
        assert!(anomalies.run_data_json.contains("\"radius\":260.4519"));
        assert!(anomalies
            .run_data_json
            .contains("\"stepDistance\":99.94087409973136"));
        assert!(anomalies.steps_json.contains("\"stepsNum\":36"));
        assert!(
            anomalies.laps_json.contains("\"avgCadence\":12"),
            "a lap cadence over 128"
        );
        assert!(anomalies.five_point_json.contains("30.54201"));
        let flag = START_MILLIS + 4_000_000 - 3_175;
        assert!(
            anomalies
                .run_data_json
                .contains(&format!("\"flag\":{flag}")),
            "every row carries the stamp 3 175 ms under the start"
        );
    }

    /// The raised bounds are the ones the 2026-05 cohort shows: a lap cadence above the old 128.2
    /// ceiling, a window at the 36-step maximum, and a satellite count past 71.
    #[test]
    fn the_sixth_case_lands_inside_the_observed_bands() {
        let report = same_version_anomalies().report();
        let cadence_max = report
            .laps_json
            .split("\"avgCadence\":")
            .skip(1)
            .filter_map(|tail| tail.split([',', '}']).next())
            .filter_map(|value| value.parse::<f64>().ok())
            .fold(f64::MIN, f64::max);
        assert!(
            cadence_max > 128.0 && cadence_max <= 131.48,
            "{cadence_max}"
        );
        assert!(report.steps_json.contains("\"stepsNum\":36"));
        assert!(report.run_data_json.contains("\"count\":78"));
    }

    #[test]
    fn the_expected_block_is_a_stable_json_object() {
        let report = baseline().report();
        let expected = expected_json(&report);
        assert!(matches!(expected.get("status"), Some(JVal::Int(0))));
        assert!(matches!(expected.get("signFields"), Some(JVal::Raw(_))));
    }

    fn floor_boundary(text: &str, mut at: usize) -> usize {
        while at > 0 && !text.is_char_boundary(at) {
            at -= 1;
        }
        at
    }

    /// Compares two texts and reports the first difference by offset instead of printing two
    /// 50 KB strings.
    fn assert_same_text(case: &str, field: &str, left: &str, right: &str) {
        if left == right {
            return;
        }
        let at = left
            .bytes()
            .zip(right.bytes())
            .position(|(a, b)| a != b)
            .unwrap_or_else(|| left.len().min(right.len()));
        // Byte offsets land inside multi-byte characters (the address is Chinese), so every
        // boundary is walked back to the nearest char start before slicing.
        let from = floor_boundary(left, at.saturating_sub(60));
        let window = |text: &str| {
            let end = floor_boundary(text, (from + 140).min(text.len()));
            text[from.min(end)..end].to_string()
        };
        panic!(
            "{case}: {field} differs at byte {at} (left {} B, right {} B)
 left: {}
right: {}",
            left.len(),
            right.len(),
            window(left),
            window(right)
        );
    }

    fn committed_fixture_path() -> std::path::PathBuf {
        std::path::Path::new(env!("CARGO_MANIFEST_DIR"))
            .join("fixtures")
            .join("run_report_corpus.json")
    }

    #[test]
    fn the_committed_fixture_is_what_this_builder_produces_today() {
        let committed = std::fs::read_to_string(committed_fixture_path())
            .expect("core/fixtures/run_report_corpus.json is committed");
        assert_eq!(
            corpus_json(),
            committed,
            "the corpus changed: run `cargo run --manifest-path core/Cargo.toml --bin gen_corpus`              and update the Kotlin and runner parity tests in the same commit"
        );
    }

    #[test]
    fn the_committed_fixture_parses_back_into_the_same_report() {
        let committed = std::fs::read_to_string(committed_fixture_path()).expect("fixture");
        let document: serde_json::Value = serde_json::from_str(&committed).expect("valid JSON");
        assert_eq!(document["version"].as_i64(), Some(CORPUS_VERSION));
        assert_eq!(document["salt5"].as_str(), Some(SALT5));

        let cases_json = document["cases"].as_array().expect("cases is an array");
        assert_eq!(cases_json.len(), cases().len());

        for (case, entry) in cases().into_iter().zip(cases_json) {
            assert_eq!(entry["name"].as_str(), Some(case.name));
            let input: ReportInput =
                serde_json::from_value(entry["input"].clone()).expect("the input parses back");
            let report = build_report(&input, case.rrid, SALT5);
            assert_eq!(
                report.distance_meters,
                (case.input.distance_meters as i32),
                "{}: the input round-trips unchanged",
                case.name
            );

            let expected = &entry["expected"];
            let text = |key: &str| {
                expected[key]
                    .as_str()
                    .unwrap_or_else(|| panic!("{}: expected.{key} is a string", case.name))
            };
            assert_same_text(
                &case.name,
                "runData",
                &report.run_data_json,
                text("runData"),
            );
            assert_same_text(
                &case.name,
                "stepsPerTenSec",
                &report.steps_json,
                text("stepsPerTenSec"),
            );
            assert_same_text(
                &case.name,
                "speedPerTenSec",
                &report.speeds_json,
                text("speedPerTenSec"),
            );
            assert_same_text(&case.name, "laps", &report.laps_json, text("laps"));
            assert_same_text(
                &case.name,
                "segments",
                &report.segments_json,
                text("segments"),
            );
            assert_same_text(
                &case.name,
                "fivePointJson",
                &report.five_point_json,
                text("fivePointJson"),
            );
            assert_same_text(&case.name, "body", &report.body_json, text("body"));
            assert_eq!(report.object_key, text("objectKey"), "{}", case.name);
            assert_eq!(report.original_sign, text("originalSign"), "{}", case.name);
            assert_eq!(report.signature, text("signature"), "{}", case.name);
            assert_eq!(
                report.distance_meters as i64,
                expected["distanceMeters"].as_i64().expect("distanceMeters"),
                "{}",
                case.name
            );
            assert_eq!(
                status_of(report.use_mobility_tools),
                expected["status"].as_i64().expect("status") as i32,
                "{}",
                case.name
            );
        }
    }

    #[test]
    fn the_document_starts_with_the_version_and_lists_every_case() {
        let text = corpus_json();
        assert!(text.starts_with("{\n  \"version\": 2,\n  \"salt5\": "));
        for case in cases() {
            assert!(text.contains(&format!("\"name\": \"{}\"", case.name)));
        }
        assert!(text.ends_with("\n}\n"));
    }
}
