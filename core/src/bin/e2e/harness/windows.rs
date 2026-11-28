//! The ten-second step windows of `gen-run`: the port of the Java `GenRunCommand.tenSecondWindows`.
//!
//! The official recorder closes a window every ten running seconds and stores the window's own
//! step increment (`BaseRunPImpl` 10-second loop); the CLI has no step sensor, so the steps
//! are invented here from the fixes' distances and a stride draw. The core takes the windows as
//! input — only a pedometer knows the steps — so this module is the one producer of them, and
//! the pinned fixture keeps the Rust output byte-equal to the Java one it replaced.
//!
//! Shape of the draw: stride length 1.15 m uniform within ±8 % of the nominal per window, at
//! most 36 steps in a window, and a walk/pause stretch of three consecutive windows pressed to
//! 4..8 steps with chance 1.1 % — the shape 24 real recordings show (198 thirty-second segments,
//! 6 below the cadence floor). All draws are deterministic hashes of (start time, window index),
//! so a run pinned by `--start` reproduces byte for byte.

use campusrun_core::api::report::rows::{GeoPoint, ReportSample};

/// 每一步的距离，米。真机 `stepsNum` 是 0..33、均值 20.1，对应约 1.15 m 的步长。
const STRIDE_METERS: f64 = 1.15;
/// 步长在 ±8% 内按窗口抖动：步数列与 GPS 距离只是近似对应。
const STRIDE_WOBBLE: f64 = 0.08;
/// 10 秒窗口的步数上限：24 条真机全量统计推到 36（10 秒 36 步 = 216 spm 的可复算上沿）。
const MAX_WINDOW_STEPS: i32 = 36;
/// 走/停段：连续 3 个窗口压到 4..8 步，段平均落到步频下限下面（真机 6/198 段的形态）。
const SLOW_WINDOW_STEPS_MIN: i32 = 4;
const SLOW_WINDOW_STEPS_RANGE: i32 = 5; // steps = MIN + floor(roll * (8 - 4 + 1))
const SLOW_STRETCH_WINDOWS: i32 = 3;
const SLOW_STRETCH_CHANCE: f64 = 0.011;

/// One ten-second window in the shape `ReportInput.windows` takes.
#[derive(Debug, Clone, serde::Serialize)]
#[serde(rename_all = "camelCase")]
pub struct StepWindow {
    pub distance: f64,
    pub steps_num: i32,
    pub begin_time: i64,
    pub end_time: i64,
    pub id: i32,
}

/// The windows of one run: `duration_seconds / 10` of them, starting at the first fix's time.
pub fn ten_second_windows(
    samples: &[ReportSample],
    duration_seconds: i64,
    start_millis: i64,
) -> Vec<StepWindow> {
    let mut windows = Vec::new();
    let Some(first) = samples.first() else {
        return windows;
    };
    let first_millis = first.timestamp_millis;
    let count = (duration_seconds / 10) as i32;
    let mut slow_windows = 0;
    for i in 0..count {
        let from = first_millis + (i as i64) * 10_000;
        let to = from + 10_000;
        let distance = distance_within(samples, from, to);
        let mut steps = ((distance / stride_meters(start_millis, i as i64)) + 0.5).floor() as i32;
        if steps > MAX_WINDOW_STEPS {
            steps = MAX_WINDOW_STEPS;
        }
        // 走/停的一段：抽连续三个窗口压到 4..8 步；距离列不动，步数在这里本来就是独立的一列。
        if slow_windows == 0 && slow_roll(start_millis, i as i64) < SLOW_STRETCH_CHANCE {
            slow_windows = SLOW_STRETCH_WINDOWS;
        }
        if slow_windows > 0 {
            slow_windows -= 1;
            steps = SLOW_WINDOW_STEPS_MIN
                + (slow_roll(start_millis, (i + 7) as i64) * SLOW_WINDOW_STEPS_RANGE as f64) as i32;
        }
        windows.push(StepWindow {
            distance,
            steps_num: steps,
            begin_time: from,
            end_time: to,
            id: i + 1,
        });
    }
    windows
}

/// Stride length for one ten-second window, uniform within ±`STRIDE_WOBBLE` of the nominal and
/// deterministic in the run's start time and the window index.
pub fn stride_meters(start_millis: i64, window: i64) -> f64 {
    let h = start_millis
        .wrapping_mul(0x9E3779B97F4A7C15u64 as i64)
        .wrapping_add(window.wrapping_mul(0xBF58476D1CE4E5B9u64 as i64));
    let unit = unit_interval(h);
    STRIDE_METERS * (1.0 + STRIDE_WOBBLE * (unit * 2.0 - 1.0))
}

/// 每一步的确定性抽样，用来在窗口序列上抽走/停段，不引入随机数状态。
pub fn slow_roll(start_millis: i64, window: i64) -> f64 {
    let h = start_millis
        .wrapping_mul(0xD6E8FEB86659FD93u64 as i64)
        .wrapping_add(window.wrapping_mul(0x94D049BB133111EBu64 as i64));
    unit_interval(h)
}

/// The splitmix-style finaliser the Java version used to map one hash into `[0, 1)`.
fn unit_interval(h: i64) -> f64 {
    let mut x = h ^ (h >> 32) as i64;
    x = x.wrapping_mul(0xD1343397A5D6DD75u64 as i64);
    x ^= (x >> 29) as i64;
    x = x.wrapping_mul(0xC1BB59CF0FD1FF31u64 as i64);
    x ^= (x >> 32) as i64;
    (x as u64 & 0x1FFFFFFFFFFFFF) as f64 / (1u64 << 53) as f64
}

/// Distance covered inside `[from, to)` — the overlap share of every hop in between. This is
/// the Java version's own plain haversine (the standard formula, radius 6 371 008.8), used
/// because the windows are approximations; do not swap in `GeoPoint::distance_meters` — its
/// clamped variant shifts the step counts the fixture pins.
fn distance_within(samples: &[ReportSample], from: i64, to: i64) -> f64 {
    let mut total = 0.0;
    for pair in samples.windows(2) {
        let a = &pair[0];
        let b = &pair[1];
        let (at, bt) = (a.timestamp_millis, b.timestamp_millis);
        if bt <= from || at >= to {
            continue;
        }
        let leg = haversine(a.lat, a.lng, b.lat, b.lng);
        let span = bt - at;
        if span <= 0 {
            continue;
        }
        let overlap_from = at.max(from);
        let overlap_to = bt.min(to);
        total += leg * (overlap_to - overlap_from).max(0) as f64 / span as f64;
    }
    total
}

/// The haversine in metres; the windows are approximations, so the standard formula suffices.
fn haversine(lat1: f64, lng1: f64, lat2: f64, lng2: f64) -> f64 {
    let rad = std::f64::consts::PI / 180.0;
    let d_lat = (lat2 - lat1) * rad;
    let d_lng = (lng2 - lng1) * rad;
    let a = (d_lat / 2.0).sin() * (d_lat / 2.0).sin()
        + (lat1 * rad).cos() * (lat2 * rad).cos() * (d_lng / 2.0).sin() * (d_lng / 2.0).sin();
    2.0 * 6_371_008.8 * a.sqrt().asin()
}

/// `flag` 列的取值来源：官方 `SportRecord.timestamp` 与 `startTime` 是两个字段。24 条真机记录
/// 全部比 `startTime` 早 2686..3664 ms，这里取 start − 3175 加 ±490 ms 的确定性抖动，覆盖
/// −3664..−2686（同一份计划重跑得到同一个值）。
pub fn flag_stamp(start_millis: i64) -> i64 {
    let jitter = (start_millis / 1000).wrapping_mul(2_654_435_761i64).rem_euclid(979) - 489;
    start_millis - 3175 + jitter
}

/// Unused convenience: a GeoPoint view of one sample, for tests that reason in coordinates.
#[allow(dead_code)]
fn point_of(sample: &ReportSample) -> GeoPoint {
    GeoPoint { latitude: sample.lat, longitude: sample.lng }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn sample(lat: f64, lng: f64, t: i64) -> ReportSample {
        ReportSample {
            lat,
            lng,
            timestamp_millis: t,
            accuracy_meters: None,
            altitude_meters: None,
            satellites: 0,
            row_type: 0,
            starts_new_segment: false,
            loc_type: 1,
            row_state: 1,
            step_distance: 0.0,
        }
    }

    #[test]
    fn flag_stamp_stays_in_the_measured_band() {
        // 覆盖 −3664..−2686 的设计带宽。
        for start in [1_730_990_400_000i64, 1_793_000_000_000, 0, i64::from(1_600_000_000) * 1000] {
            let stamp = flag_stamp(start);
            let offset = start - stamp;
            assert!((2686..=3664).contains(&offset), "offset {offset} for start {start}");
        }
    }

    #[test]
    fn windows_are_deterministic_and_cover_the_run_clock() {
        let samples: Vec<ReportSample> = (0..91)
            .map(|i| sample(23.0 + i as f64 * 0.00002, 113.0, 1_793_000_000_000 + i * 10_000))
            .collect();
        let first = ten_second_windows(&samples, 900, 1_793_000_000_000);
        let again = ten_second_windows(&samples, 900, 1_793_000_000_000);
        assert_eq!(first.len(), 90);
        assert_eq!(
            serde_json::to_string(&first).unwrap(),
            serde_json::to_string(&again).unwrap()
        );
        assert_eq!(first[0].begin_time, 1_793_000_000_000);
        assert_eq!(first[0].id, 1);
        assert!(first.iter().all(|w| w.steps_num >= 0 && w.steps_num <= 36));
    }
}
