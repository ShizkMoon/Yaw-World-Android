//! The 10-second series and its per-row step-interval jitter.
//!
//! Ported from `client/app/src/main/java/com/campusrun/client/data/run/track/TenSecondRow.kt`
//! (`StepsPerTenSec`, `SpeedPerTenSec`), `.../track/RowSeries.kt` (`queueNumAt`) and
//! `.../track/StepIntervalDiffs.kt` (the jitter itself).

use serde::Deserialize;

use super::json::{JObj, JVal};
use super::rows::RowPoint;
use super::{MIN_ANALYSIS_SEGMENT_SECONDS, TEN_SECOND_STATE_PENDING};

/// One 10-second window as it reaches the packet: the distance increment and the step increment.
///
/// The client records one of these per 10 running seconds; the packet layer adds the step-interval
/// jitter, the `queueNum` each row saw at write time, and the settlement state of the pace row.
#[derive(Debug, Clone, Deserialize, serde::Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Window {
    pub distance: f64,
    pub steps_num: i32,
    pub begin_time: i64,
    pub end_time: i64,
    /// 客户端行自己的 `id` 与 `flag` 列。缺省（语料就是缺省）时本行写行号与 `flagMillis`；
    /// 客户端把它存过的值带过来，`step_freq_json` / `speed_json` 才能与它落盘的行逐字节相同。
    /// `skip_serializing_if` 让语料那份 `input` 逐字节不变：这两个键缺省时不写，与旧文档同形。
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub id: Option<i32>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub flag: Option<i64>,
}

/// Both series of one snapshot, always the same length and the same window order.
pub struct TenSecondRows {
    pub steps: Vec<JObj>,
    pub speeds: Vec<JObj>,
}

impl TenSecondRows {
    pub fn steps_json(&self) -> String {
        super::json::array_of(&self.steps)
    }

    pub fn speeds_json(&self) -> String {
        super::json::array_of(&self.speeds)
    }

    /// Distances of the pace rows in order, which is what the calorie accumulator sums.
    pub fn distances(&self) -> Vec<f64> {
        self.speeds.iter().map(|row| row.float("distance")).collect()
    }
}

/// `queueNumAt`: the segment counter's value at the moment a 10-second row was written. The row
/// after a switch already sees the advanced number, so this is one row ahead of the crossing row.
pub fn queue_num_at(points: &[RowPoint], wall_millis: i64, time_interval_seconds: i32) -> i32 {
    if time_interval_seconds < MIN_ANALYSIS_SEGMENT_SECONDS || points.is_empty() {
        return 0;
    }
    if let Some(next) = points.iter().find(|point| point.timestamp_millis > wall_millis) {
        return next.queue_num;
    }
    let mut anchor = 0;
    for index in 0..points.len() - 1 {
        if points[index + 1].queue_num != points[index].queue_num {
            anchor = points[index].total_time;
        }
    }
    let last = &points[points.len() - 1];
    last.queue_num + i32::from(last.total_time - anchor >= time_interval_seconds as i64)
}

/// `RunReportBuilder.tenSecondRowsOf`: rows keep their own `beginTime`/`endTime`/`stepsNum`, and
/// pick up the segment number and (for pace rows) the state the settlement assigned them.
pub fn ten_second_rows_of(
    windows: &[Window],
    flag_millis: i64,
    time_interval_seconds: i32,
    points: &[RowPoint],
    speed_row_states: &[i32],
) -> TenSecondRows {
    let pending_state = if time_interval_seconds >= MIN_ANALYSIS_SEGMENT_SECONDS {
        TEN_SECOND_STATE_PENDING
    } else {
        0
    };
    let mut steps = Vec::with_capacity(windows.len());
    let mut speeds = Vec::with_capacity(windows.len());
    for (index, window) in windows.iter().enumerate() {
        let queue_num = queue_num_at(points, window.end_time, time_interval_seconds);
        // `id` / `flag` 的缺省值就是本 crate 自己造的行：行号与全场恒定的 `flagMillis`。
        let row_id = window.id.unwrap_or(index as i32) as i64;
        let row_flag = window.flag.unwrap_or(flag_millis);
        let diffs = StepDiffs::of(window.steps_num, StepDiffs::seed(row_flag, index));
        let mut step_row = JObj::new();
        step_row
            .put("stepsNum", JVal::Int(window.steps_num as i64))
            .put("beginTime", JVal::Int(window.begin_time))
            .put("endTime", JVal::Int(window.end_time))
            .put("flag", JVal::Int(row_flag))
            .put("maxDiff", JVal::F32(diffs.max_diff))
            .put("minDiff", JVal::F32(diffs.min_diff))
            .put("avgDiff", JVal::F32(diffs.avg_diff))
            .put("state", JVal::Int(0))
            .put("queueNum", JVal::Int(queue_num as i64))
            .put("id", JVal::Int(row_id));
        steps.push(step_row);

        let mut speed_row = JObj::new();
        speed_row
            .put("distance", JVal::F64(window.distance))
            .put("beginTime", JVal::Int(window.begin_time))
            .put("endTime", JVal::Int(window.end_time))
            .put("flag", JVal::Int(row_flag))
            .put("state", JVal::Int(speed_row_states.get(index).copied().unwrap_or(pending_state) as i64))
            .put("queueNum", JVal::Int(queue_num as i64))
            .put("id", JVal::Int(row_id));
        speeds.push(speed_row);
    }
    TenSecondRows { steps, speeds }
}

/// The three float columns of a steps row, `0 / 1000 / 0` when the window has no samples.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct StepDiffs {
    pub max_diff: f32,
    pub min_diff: f32,
    pub avg_diff: f32,
}

impl StepDiffs {
    pub const NO_SAMPLE_MAX_DIFF: f32 = 0.0;
    pub const NO_SAMPLE_MIN_DIFF: f32 = 1000.0;
    pub const NO_SAMPLE_AVG_DIFF: f32 = 0.0;
    const WINDOW_MILLIS: f64 = 10_000.0;
    const JITTER_FRACTION: f64 = 0.08;
    const MIN_VALID_INTERVAL: f64 = 0.01;
    /// Spreads the row number over the seed bits (`StepIntervalDiffs.ROW_SEED_STRIDE`).
    const ROW_SEED_STRIDE: i64 = 0x2545_F491_4F6C_DD1D;

    /// `StepIntervalDiffs.seed(flagMillis, rowIndex)`.
    pub fn seed(flag_millis: i64, row_index: usize) -> i64 {
        flag_millis ^ (row_index as i64).wrapping_mul(Self::ROW_SEED_STRIDE)
    }

    /// `StepIntervalDiffs.of`: n steps over 10 s means a mean interval of `10000/n` ms, jittered by
    /// ±8 %, then folded with the official `max`/`min`/`avg` rules.
    pub fn of(steps_num: i32, seed: i64) -> StepDiffs {
        if steps_num <= 0 {
            return StepDiffs {
                max_diff: Self::NO_SAMPLE_MAX_DIFF,
                min_diff: Self::NO_SAMPLE_MIN_DIFF,
                avg_diff: Self::NO_SAMPLE_AVG_DIFF,
            };
        }
        let mean = Self::WINDOW_MILLIS / steps_num as f64;
        let mut random = XorWow::from_seed(seed);
        let mut max = 0.0;
        let mut min = Self::NO_SAMPLE_MIN_DIFF as f64;
        let mut sum = 0.0;
        let mut count = 0;
        for _ in 0..steps_num {
            let interval = mean * (1.0 + Self::JITTER_FRACTION * (random.next_double() * 2.0 - 1.0));
            max = if interval > max { interval } else { max };
            if interval > Self::MIN_VALID_INTERVAL {
                min = if interval < min { interval } else { min };
                sum += interval;
                count += 1;
            }
        }
        StepDiffs {
            max_diff: max as f32,
            min_diff: min as f32,
            avg_diff: (sum / count as f64) as f32,
        }
    }
}

/// `kotlin.random.Random(seed)` — Kotlin's default generator is `XorWowRandom`, not SplitMix64.
///
/// The jitter is the packet's only randomness, so this is the one place where the client's exact
/// PRNG matters: `Random(seed)` is `XorWowRandom(seed.toInt(), (seed ushr 32).toInt())`, whose
/// constructor discards 64 outputs before the first draw.
struct XorWow {
    x: i32,
    y: i32,
    z: i32,
    w: i32,
    v: i32,
    addend: i32,
}

impl XorWow {
    fn from_seed(seed: i64) -> Self {
        XorWow::new(seed as i32, (seed >> 32) as i32)
    }

    fn new(seed1: i32, seed2: i32) -> Self {
        let mut random = XorWow {
            x: seed1,
            y: seed2,
            z: 0,
            w: 0,
            v: !seed1,
            addend: (seed1 << 10) ^ ((seed2 as u32 >> 4) as i32),
        };
        for _ in 0..64 {
            random.next_int();
        }
        random
    }

    fn next_int(&mut self) -> i32 {
        let mut t = self.x;
        t ^= (t as u32 >> 2) as i32;
        self.x = self.y;
        self.y = self.z;
        self.z = self.w;
        self.w = self.v;
        let v0 = self.v;
        self.v = v0 ^ (v0 << 4) ^ (t ^ (t << 1));
        self.addend = self.addend.wrapping_add(362_437);
        self.v.wrapping_add(self.addend)
    }

    fn next_bits(&mut self, bits: i32) -> i32 {
        (self.next_int() as u32 >> (32 - bits)) as i32
    }

    fn next_double(&mut self) -> f64 {
        let hi = self.next_bits(26) as f64;
        let lo = self.next_bits(27) as f64;
        (hi * (1u64 << 27) as f64 + lo) / (1u64 << 53) as f64
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Pinned against `kotlin.random.Random(seed).nextDouble()` on kotlin-stdlib 2.3.21.
    #[test]
    fn xorwow_matches_kotlin_random() {
        let mut first = XorWow::from_seed(1_730_999_000_000);
        assert_eq!(first.next_double(), 0.3173046214851424);
        assert_eq!(first.next_double(), 0.6279503186682637);
        assert_eq!(first.next_double(), 0.06944965537036552);

        let mut second = XorWow::from_seed(1_730_999_000_001);
        assert_eq!(second.next_double(), 0.6573944241559524);

        let mut third = XorWow::from_seed(4_541_129_657_938_252_143);
        assert_eq!(third.next_double(), 0.9787847513428842);
    }

    #[test]
    fn a_window_without_steps_is_the_official_no_sample_sentinel() {
        let diffs = StepDiffs::of(0, 42);
        assert_eq!(diffs.max_diff, 0.0);
        assert_eq!(diffs.min_diff, 1000.0);
        assert_eq!(diffs.avg_diff, 0.0);
    }

    #[test]
    fn diffs_stay_inside_the_jitter_band_and_are_stable() {
        let first = StepDiffs::of(43, StepDiffs::seed(1_730_999_000_000, 3));
        let again = StepDiffs::of(43, StepDiffs::seed(1_730_999_000_000, 3));
        assert_eq!(first, again, "same seed must reproduce the row exactly");
        let mean = 10_000.0 / 43.0;
        assert!(first.max_diff as f64 <= mean * 1.08 + 1e-3);
        assert!(first.min_diff as f64 >= mean * 0.92 - 1e-3);
        assert!(first.avg_diff < first.max_diff);
        assert!(first.avg_diff > first.min_diff);
    }

    #[test]
    fn queue_num_reads_the_next_row_and_carries_one_past_the_end() {
        let points = vec![
            RowPoint { index: 0, timestamp_millis: 1_000, total_time: 0, total_dis: 0.0, queue_num: 0, altitude_meters: 0.0 },
            RowPoint { index: 1, timestamp_millis: 11_000, total_time: 10, total_dis: 30.0, queue_num: 0, altitude_meters: 0.0 },
            RowPoint { index: 2, timestamp_millis: 31_000, total_time: 30, total_dis: 90.0, queue_num: 1, altitude_meters: 0.0 },
            RowPoint { index: 3, timestamp_millis: 41_000, total_time: 40, total_dis: 120.0, queue_num: 1, altitude_meters: 0.0 },
        ];
        assert_eq!(queue_num_at(&points, 1_000, 30), 0);
        assert_eq!(queue_num_at(&points, 20_000, 30), 1, "the row after the switch already carries 1");
        // Past the last point: the anchor is the row before the last switch (total_time 10), and
        // 40 - 10 >= 30, so the counter has moved on by one.
        assert_eq!(queue_num_at(&points, 90_000, 30), 2);
        assert_eq!(queue_num_at(&points, 90_000, 5), 0);
    }

    #[test]
    fn rows_carry_the_state_the_settlement_assigned() {
        let windows = vec![
            Window { distance: 30.0, steps_num: 43, begin_time: 0, end_time: 10_000, id: None, flag: None },
            Window { distance: 31.0, steps_num: 44, begin_time: 10_000, end_time: 20_000, id: None, flag: None },
        ];
        let points = vec![RowPoint { index: 0, timestamp_millis: 0, total_time: 0, total_dis: 0.0, queue_num: 0, altitude_meters: 0.0 }];
        let rows = ten_second_rows_of(&windows, 1_730_999_000_000, 30, &points, &[1, 2]);
        assert_eq!(rows.speeds[0].int("state"), 1);
        assert_eq!(rows.speeds[1].int("state"), 2);
        assert_eq!(rows.steps[0].int("state"), 0);
        assert_eq!(rows.steps[1].int("state"), 0);
        assert_eq!(rows.distances(), vec![30.0, 31.0]);
    }

    /// The client's stored rows carry their own `id` and `flag`; when the request spells them out
    /// the two series rows must copy those values instead of the row number and `flagMillis`, which
    /// is what makes the core's packet identical to the one the Kotlin chain builds from the same
    /// rows. Both keys absent (the corpus) keeps the old numbering.
    #[test]
    fn a_window_carrying_its_own_id_and_flag_keeps_them() {
        let windows = vec![
            Window { distance: 30.0, steps_num: 43, begin_time: 0, end_time: 10_000, id: Some(0), flag: Some(0) },
            Window { distance: 31.0, steps_num: 44, begin_time: 10_000, end_time: 20_000, id: Some(0), flag: Some(0) },
        ];
        let points = vec![RowPoint { index: 0, timestamp_millis: 0, total_time: 0, total_dis: 0.0, queue_num: 0, altitude_meters: 0.0 }];
        let rows = ten_second_rows_of(&windows, 1_730_999_000_000, 30, &points, &[0, 0]);
        assert_eq!(rows.steps[0].int("id"), 0);
        assert_eq!(rows.steps[1].int("id"), 0);
        assert_eq!(rows.speeds[1].int("id"), 0);
        // The jitter seed follows the row's own flag, exactly as `StepIntervalDiffs.seed(flag, i)`
        // does in the sampler; with flag 0 it is the row index alone.
        let expected = StepDiffs::of(44, StepDiffs::seed(0, 1));
        let max_diff = format!("\"maxDiff\":{}", crate::report::java_float(expected.max_diff));
        assert!(rows.steps[1].to_json().contains(&max_diff), "{}", rows.steps[1].to_json());
        assert_eq!(rows.steps[1].int("flag"), 0);
        assert_eq!(rows.speeds[0].int("flag"), 0);

        // Same two windows without the two keys: row numbers and `flagMillis`, which is what the
        // corpus stores and what the packet has always carried for a core-built input.
        let plain: Vec<Window> = windows
            .iter()
            .map(|window| Window { id: None, flag: None, ..window.clone() })
            .collect();
        let defaulted = ten_second_rows_of(&plain, 1_730_999_000_000, 30, &points, &[0, 0]);
        assert_eq!(defaulted.steps[1].int("id"), 1);
        assert_eq!(defaulted.steps[0].int("flag"), 1_730_999_000_000);
    }
}
