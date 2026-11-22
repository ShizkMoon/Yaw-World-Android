//! The lap table (`laps_json`): one row per full kilometre plus a closing row, always.
//!
//! Ported from `client/app/src/main/java/com/campusrun/client/data/run/track/AnalysisLap.kt`.

use super::json::{JObj, JVal};
use super::rows::RowPoint;
use super::series::Window;
use super::LAP_METERS;

/// One `AnalysisLap` row, in its field order.
#[derive(Debug, Clone, PartialEq)]
pub struct AnalysisLap {
    pub avg_cadence: f64,
    pub avg_pace: f64,
    pub avg_stride: f64,
    pub cumulative_duration: i64,
    pub distance: f64,
    pub duration: i64,
    pub elevation_gain: f64,
    pub end_alt_abs: f64,
    pub end_alt_rel: f64,
    pub flag: i64,
    pub id: i64,
    pub is_full_lap: bool,
    pub lap_index: i32,
    pub step: i32,
}

impl AnalysisLap {
    pub fn to_json(&self) -> JObj {
        let mut row = JObj::new();
        row.put("avgCadence", JVal::F64(self.avg_cadence))
            .put("avgPace", JVal::F64(self.avg_pace))
            .put("avgStride", JVal::F64(self.avg_stride))
            .put("cumulativeDuration", JVal::Int(self.cumulative_duration))
            .put("distance", JVal::F64(self.distance))
            .put("duration", JVal::Int(self.duration))
            .put("elevationGain", JVal::F64(self.elevation_gain))
            .put("endAltAbs", JVal::F64(self.end_alt_abs))
            .put("endAltRel", JVal::F64(self.end_alt_rel))
            .put("flag", JVal::Int(self.flag))
            .put("id", JVal::Int(self.id))
            .put("isFullLap", JVal::Bool(self.is_full_lap))
            .put("lapIndex", JVal::Int(self.lap_index as i64))
            .put("step", JVal::Int(self.step as i64));
        row
    }
}

/// `AnalysisLaps.rowsOf`. The closing row is unconditional: a run that ends exactly on a kilometre
/// still gets a `distance = 0` partial lap, because the official finish path writes it.
pub fn laps_of(points: &[RowPoint], steps: &[Window], flag_millis: i64) -> Vec<AnalysisLap> {
    if points.is_empty() {
        return Vec::new();
    }
    let cumulative_steps = cumulative_steps(points, steps);
    let start_altitude = points[0].altitude_meters;
    let mut laps: Vec<AnalysisLap> = Vec::new();
    let mut lap_start_dis = 0.0;
    let mut lap_start_sec = 0;
    let mut lap_start_step = 0;
    let mut lap_ascent = 0.0;
    let mut previous_altitude = 0.0;
    let mut lap_index = 1;

    for index in 0..points.len() {
        let point = &points[index];
        if point.altitude_meters > 0.0 && previous_altitude > 0.0 {
            let climb = point.altitude_meters - previous_altitude;
            if climb > 0.0 {
                lap_ascent += climb;
            }
        }
        previous_altitude = point.altitude_meters;
        if point.total_dis - lap_start_dis >= LAP_METERS {
            laps.push(lap(
                laps.len() as i64 + 1,
                lap_index,
                true,
                LAP_METERS,
                point.total_time - lap_start_sec,
                point.total_time,
                cumulative_steps[index] - lap_start_step,
                point.altitude_meters,
                start_altitude,
                lap_ascent,
                flag_millis,
            ));
            lap_start_dis += LAP_METERS;
            lap_start_sec = point.total_time;
            lap_start_step = cumulative_steps[index];
            lap_index += 1;
            lap_ascent = 0.0;
        }
    }

    let last_point = &points[points.len() - 1];
    let remaining = last_point.total_dis - lap_start_dis;
    let full = remaining >= LAP_METERS;
    laps.push(lap(
        laps.len() as i64 + 1,
        lap_index,
        full,
        if full { LAP_METERS } else { remaining },
        last_point.total_time - lap_start_sec,
        last_point.total_time,
        cumulative_steps[cumulative_steps.len() - 1] - lap_start_step,
        last_point.altitude_meters,
        start_altitude,
        lap_ascent,
        flag_millis,
    ));
    laps
}

/// `cumulativeSteps`: the step windows closed by the time each row was written.
fn cumulative_steps(points: &[RowPoint], steps: &[Window]) -> Vec<i32> {
    let mut cumulative = vec![0; points.len()];
    let mut cursor = 0;
    let mut sum = 0;
    for (index, point) in points.iter().enumerate() {
        while cursor < steps.len() && steps[cursor].end_time <= point.timestamp_millis {
            sum += steps[cursor].steps_num;
            cursor += 1;
        }
        cumulative[index] = sum;
    }
    cumulative
}

#[allow(clippy::too_many_arguments)]
fn lap(
    id: i64,
    lap_index: i32,
    full_lap: bool,
    distance: f64,
    duration: i64,
    cumulative_duration: i64,
    step: i32,
    end_altitude: f64,
    start_altitude: f64,
    elevation_gain: f64,
    flag_millis: i64,
) -> AnalysisLap {
    let mut avg_cadence = 0.0;
    let mut avg_pace = 0.0;
    let mut avg_stride = 0.0;
    if duration > 0 {
        avg_cadence = step as f64 * 60.0 / duration as f64;
        avg_pace = if full_lap {
            duration as f64 / 60.0
        } else if distance > 0.0 {
            duration as f64 * 1000.0 / (distance * 60.0)
        } else {
            0.0
        };
    }
    if step > 0 {
        avg_stride = if full_lap {
            100_000.0 / step as f64
        } else {
            distance * 100.0 / step as f64
        };
    }
    AnalysisLap {
        avg_cadence,
        avg_pace,
        avg_stride,
        cumulative_duration,
        distance,
        duration,
        elevation_gain,
        end_alt_abs: end_altitude,
        end_alt_rel: end_altitude - start_altitude,
        flag: flag_millis,
        id,
        is_full_lap: full_lap,
        lap_index,
        step,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn point(index: usize, timestamp: i64, total_time: i64, total_dis: f64, altitude: f64) -> RowPoint {
        RowPoint {
            index,
            timestamp_millis: timestamp,
            total_time,
            total_dis,
            queue_num: 0,
            altitude_meters: altitude,
        }
    }

    fn windows(steps_num: i32, count: usize) -> Vec<Window> {
        (0..count)
            .map(|index| Window {
                distance: 30.0,
                steps_num,
                begin_time: index as i64 * 10_000,
                end_time: (index as i64 + 1) * 10_000,
                id: None,
                flag: None,
            })
            .collect()
    }

    #[test]
    fn full_lap_uses_minutes_and_centimetres_per_step() {
        // 1 km in 300 s with 500 steps: avgPace = 300/60 = 5 min/km, avgStride = 100000/500 = 200 cm.
        let points = vec![
            point(0, 0, 0, 0.0, 10.0),
            point(1, 60_000, 60, 400.0, 10.0),
            point(2, 120_000, 120, 800.0, 10.0),
            point(3, 180_000, 180, 1100.0, 10.0),
        ];
        let steps = windows(50, 18);
        let laps = laps_of(&points, &steps, 7);
        assert_eq!(laps.len(), 2);
        assert!(laps[0].is_full_lap);
        assert_eq!(laps[0].distance, 1000.0);
        assert_eq!(laps[0].duration, 180);
        assert_eq!(laps[0].avg_pace, 3.0);
        assert_eq!(laps[0].avg_stride, 100_000.0 / 900.0);
        assert_eq!(laps[0].step, 900);
        assert_eq!(laps[0].avg_cadence, 300.0);
        assert_eq!(laps[0].lap_index, 1);
        assert_eq!(laps[0].id, 1);
        assert!(!laps[1].is_full_lap);
        assert_eq!(laps[1].distance, 100.0);
        assert_eq!(laps[1].cumulative_duration, 180);
        assert_eq!(laps[1].step, 0, "the closing row carries no steps of its own");
        assert_eq!(laps[1].avg_stride, 0.0);
        assert_eq!(laps[1].lap_index, 2);
    }

    #[test]
    fn partial_lap_pace_uses_distance_in_its_denominator() {
        // 100 m in 40 s: 40 * 1000 / (100 * 60) = 6.6667 min/km.
        let points = vec![
            point(0, 0, 0, 0.0, 10.0),
            point(1, 40_000, 40, 100.0, 10.0),
        ];
        let laps = laps_of(&points, &windows(0, 0), 7);
        assert_eq!(laps.len(), 1);
        let lap = &laps[0];
        assert!(!lap.is_full_lap);
        assert_eq!(lap.distance, 100.0);
        assert_eq!(lap.avg_pace, 40.0 * 1000.0 / (100.0 * 60.0));
        assert_eq!(lap.avg_stride, 0.0, "no steps, no stride");
        assert_eq!(lap.avg_cadence, 0.0);
    }

    #[test]
    fn a_run_that_ends_on_the_kilometre_still_writes_a_zero_lap() {
        let points = vec![
            point(0, 0, 0, 0.0, 10.0),
            point(1, 60_000, 60, 1000.0, 10.0),
        ];
        let laps = laps_of(&points, &windows(0, 0), 7);
        assert_eq!(laps.len(), 2);
        assert_eq!(laps[1].distance, 0.0);
        assert_eq!(laps[1].duration, 0);
        assert_eq!(laps[1].step, 0);
        assert!(!laps[1].is_full_lap);
    }

    #[test]
    fn elevation_is_the_sum_of_positive_climbs_inside_the_lap() {
        let points = vec![
            point(0, 0, 0, 0.0, 10.0),
            point(1, 60_000, 60, 400.0, 12.5),
            point(2, 120_000, 120, 800.0, 11.0),
            point(3, 180_000, 180, 1100.0, 13.0),
        ];
        let laps = laps_of(&points, &windows(0, 0), 7);
        assert_eq!(laps[0].elevation_gain, 4.5);
        assert_eq!(laps[0].end_alt_abs, 13.0);
        assert_eq!(laps[0].end_alt_rel, 3.0, "relative to the first point of the run");
        assert_eq!(laps[1].elevation_gain, 0.0);
    }
}
