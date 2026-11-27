//! Run track generation — the Rust port of the retired runner/track/TrackGenerator.java.
//!
//! Produces the track the official client records: one GPS fix every five seconds, path length
//! within 50 m of the requested distance, elapsed equal to the requested duration, every fix inside
//! the fence, and a fix within 25 m of every mandatory checkpoint.
//!
//! The route is the checkpoints in nearest-neighbour order (or the fence ring when the server sent
//! no checkpoints), plus any waypoints the runner picked on the map, which are inserted into the
//! nearest leg of that tour one at a time. Each leg becomes a shallow arc, the joins are rounded by
//! one Chaikin pass, and every fix is displaced by a lateral wander (a per-lap drift, a short
//! wander, per-fix jitter) that is dropped where it would leave the fence.
//!
//! Values that a recording never carries as constants are drawn instead: the per-fix advance
//! carries a slow swell, a ripple, a shift and a mean-reverting wobble (normalised so the summed
//! advance is exactly the recorded length, the signed distance plus a draw inside 50 m), the
//! altitude carries a ground swell, a mean-reverting walk and receiver jitter around a campus
//! baseline, and accuracy, satellites and the GPS status jitter per fix. One `StdRng` seeded from
//! the plan's own numbers drives all of it, so the same arguments always give the same track.
//!
//! The official row shape rides on top of the geometry ([`blend_row_shape`], the port of the
//! Kotlin `TrackFabricator.blendOfficialRowShape`): rejected fixes (`type = -1`, GPS and network
//! fallback kinds), the sparse `type = 2` rows, an out-of-fence `type = 3` span on every track, the
//! screen-state phases 1→2→3, and the step distance that latches to one value from some row on.
//! Every fix therefore carries `locType`, `bdG`, `rowState` and `stepDistance`, not just the
//! coordinates, so the upload rows built from these samples match the device distribution.
//!
//! The recorded length is not the requested distance: an 8000 m plan records 7950..8050 m, drawn
//! once per plan, because a recording that ends on the round number the form asked for is the one
//! thing a real one never does.
//!
//! Two deliberate differences from the Java version, both required by the caller:
//! - the seed chain is the Java one, but the generator is `StdRng` rather than `java.util.Random`,
//!   so the tracks are the same shape and not the same numbers;
//! - the recorded-length correction runs up to three times instead of once, so the measured
//!   polyline lands within 0.1 % of the signed distance instead of within a few percent.
//!
//! Row types this generator emits are `5` on the start row, `6` on the finish row, `0` between
//! them, and `-1` / `2` / `3` from the shape pass. `7` (a hop under the pace gate) and `8` (resume)
//! are the row writer's: no generated hop is fast enough to trip the gate and a generated track has
//! no pause.

use rand::rngs::StdRng;
use rand::{Rng, SeedableRng};
use serde::{Deserialize, Serialize};

/// Sampling interval of the live recorder (``.agents/knowledge/run-session-contract.md``, `2026-11-02-sampling-interval-5s.md`).
pub const SAMPLE_INTERVAL_MILLIS: i64 = 5000;

/// Official completion gate: a run shorter than this never reaches `save/record`.
pub const MIN_DURATION_SECONDS: i64 = 30;

/// Official completion gate: a run shorter than this never reaches `save/record`.
pub const MIN_DISTANCE_METERS: f64 = 100.0;

/// `AMapLocation.getLocationType()` for a fix the GPS produced; the filter's hard GPS gate.
pub const LOCATION_TYPE_GPS: i64 = 1;

/// `AMapLocation.getGpsAccuracyStatus()`: 1 = GPS_ACCURACY_GOOD, the 30-point tier.
const GPS_ACCURACY_GOOD: i64 = 1;

/// `radius` of a moving fix, metres. The real distribution is not a band: 70 % of the 12,480 rows
/// are the AMap floor 3.79, the rest sit in 3.8..10.2, and 13 rows (under 0.2 %) are a long tail
/// up to 260.45. A uniform 4..18 band was the shape a formula draws, not the one a receiver sends.
const RADIUS_FLOOR_METERS: f64 = 3.79;
const RADIUS_FLOOR_SHARE: f64 = 0.70;
const ACCURACY_MIN_METERS: f64 = 3.8;
const ACCURACY_MAX_METERS: f64 = 10.2;
const ACCURACY_LONG_TAIL_CHANCE: f64 = 0.002;
const ACCURACY_LONG_TAIL_MIN_METERS: f64 = 100.0;
const ACCURACY_LONG_TAIL_MAX_METERS: f64 = 260.45;

/// The start fix is a good lock, not a jittered one, and cannot earn the speed points.
const START_ACCURACY_METERS: f64 = RADIUS_FLOOR_METERS;
const START_SATELLITES: i64 = 48;

/// `count` over the 12,480 real rows: min 0, median 48, max 82 (one app version 8..82, another
/// 11..81), so the draw is a Gaussian around 48 clamped to 6..82 rather than a uniform spread.
const SATELLITES_MIN: i64 = 6;
const SATELLITES_MAX: i64 = 82;
const SATELLITES_MEDIAN: f64 = 48.0;
const SATELLITES_SPREAD: f64 = 9.0;

/// `AMapLocation.getLocationType()`: 1 = GPS, 4 = network fix, 5 = offline cache.
const LOCATION_TYPE_NETWORK: i64 = 4;
const LOCATION_TYPE_OFFLINE: i64 = 5;

/// `MyLocation.state` (screen state): 1 = on, 2 = off, 3 = unlocked. A run only ever walks it
/// forward, so it is written as three phases, not per fix.
const ROW_STATE_ON: i64 = 1;
const ROW_STATE_OFF: i64 = 2;
const ROW_STATE_UNLOCKED: i64 = 3;

/// `AMapLocation.getGpsAccuracyStatus()` on a row the receiver did not place.
const BDG_UNKNOWN: i64 = -1;
/// `AMapLocation.getGpsAccuracyStatus()` on a GPS fix too weak to grade (under four satellites).
const BDG_NO_GRADE: i64 = 0;

/// Row types the generator itself writes. `-1` (rejected), `2` (sparse) and `3` (out of the fence)
/// are injected by [`blend_row_shape`]; `7` (a hop under the pace gate) is derived by the row
/// writer, never emitted here.
const TYPE_REJECTED: i64 = -1;
const TYPE_TWO: i64 = 2;
const TYPE_OUT_OF_FENCE: i64 = 3;

/// 官方行形态的掺入比例，与 Kotlin `TrackFabricator.blendOfficialRowShape` 同值（Java 侧的
/// `TrackGenerator.blendRowShape` 已随 runner 的 Java 实现层退役）：被拒行 1.13 %（3..6 行连成一段，其中 40 % 是 GPS 定点、
/// 20 % 的 GPS 定点只有 2..3 颗星）、`type = 2` 1.0 %、`type = 3` 4.7 %、锁死步距 8 %。
const REJECTED_ROW_SHARE: f64 = 0.011;
const REJECTED_BURST_MIN: usize = 3;
const REJECTED_BURST_MAX: usize = 6;
const REJECTED_GPS_SHARE: f64 = 0.4;
const REJECTED_GPS_WEAK_SHARE: f64 = 0.2;
const REJECTED_GPS_SATELLITES_MIN: i64 = 4;
const REJECTED_GPS_SATELLITES_MAX: i64 = 12;
const WEAK_FIX_SATELLITES_MIN: i64 = 2;
const WEAK_FIX_SATELLITES_MAX: i64 = 3;
/// Below this satellite count a GPS fix carries no accuracy grade (row `bdG = 0`).
const WEAK_FIX_SATELLITES: i64 = 4;
const REJECTED_GPS_RADIUS_MIN_METERS: f64 = 18.0;
const REJECTED_GPS_RADIUS_MAX_METERS: f64 = 36.0;
/// `radius` on a network fallback row: all 70 real rows carry 30.0.
const NETWORK_RADIUS_METERS: f64 = 30.0;
const TYPE_TWO_SHARE: f64 = 0.010;
const TYPE_OUT_OF_FENCE_SHARE: f64 = 0.047;
const STEP_DISTANCE_CHANCE: f64 = 0.08;
const STEP_DISTANCE_MIN: f64 = 8.0;
const STEP_DISTANCE_MAX: f64 = 100.0;

/// Lateral wander: two smooth position channels plus per-fix jitter, metres.
const WANDER_AMPLITUDE_METERS: f64 = 0.9;
const WANDER_WAVELENGTH_METERS: f64 = 80.0;
const WANDER_EAST_WAVELENGTH_METERS: f64 = 97.0;
const WANDER_JITTER_METERS: f64 = 0.3;

/// Route shape: the bow of a leg, the sampling of that bow, and the per-lap drift.
const LEG_BEND_MIN_METERS: f64 = 6.0;
const LEG_BEND_MAX_METERS: f64 = 20.0;
const LEG_BEND_MAX_SHARE: f64 = 0.08;
const LEG_SAMPLE_METERS: f64 = 20.0;
const DRIFT_AMPLITUDE_METERS: f64 = 7.0;
const DRIFT_WAVELENGTH_METERS: f64 = 5300.0;

/// Pace is not a metronome: a run holds a pace band for hundreds of metres, then drifts to
/// another. The segment model draws 4–8 legs of 600–2000 m each; inside a leg the pace wanders
/// ±8 % around the leg's own centre, and the centre is drawn from a band around the signed pace
/// so a 7 min/km runner dips to ~5 and lifts to ~9. Adjacent legs blend over a 150–300 m ramp,
/// so the curve is continuous, not a staircase. The factors are renormalised at the end, so the
/// average pace and therefore the signed `speed` stay what the caller asked for.
const PACE_SEGMENTS_MIN: usize = 4;
const PACE_SEGMENTS_MAX: usize = 8;
const PACE_SEGMENT_MIN_METERS: f64 = 600.0;
const PACE_SEGMENT_MAX_METERS: f64 = 2000.0;
const PACE_RAMP_MIN_METERS: f64 = 150.0;
const PACE_RAMP_MAX_METERS: f64 = 300.0;
const PACE_INNER_FRACTION: f64 = 0.08;
const PACE_INNER_STEP_METERS: f64 = 40.0;
const PACE_INNER_DECAY: f64 = 0.55;
const PACE_MIN_FACTOR: f64 = 0.72;
const PACE_MAX_FACTOR: f64 = 1.28;

/// Barometric altitude, metres. The campus sits on a low coastal shelf, so the base is in the mid
/// teens: the swell is the ground the route crosses, the walk is the barometer drifting from one
/// fix to the next, and the jitter is the receiver.
const ALTITUDE_BASE_METERS: f64 = 16.0;
const ALTITUDE_BASE_SPREAD_METERS: f64 = 2.5;
const ALTITUDE_LOW_SWELL: f64 = 3.5;
const ALTITUDE_LOW_WAVELENGTH: f64 = 2400.0;
const ALTITUDE_WALK_STEP: f64 = 1.1;
const ALTITUDE_JITTER_METERS: f64 = 0.35;

/// How far the recorded length may sit from the requested one, metres. A run ends on a fractional
/// metre count, so the posted `totalDis` is the plan's distance plus a draw inside this band.
const RECORDED_LENGTH_SPREAD_METERS: f64 = 50.0;

/// The radius the client accepts a fix for a mandatory point within, metres.
pub const CHECKPOINT_RADIUS_METERS: f64 = 25.0;

/// One GPS fix as the client records it, in the compact shape the Kotlin `TrackSample` is built
/// from: GCJ-02 coordinates, metres, epoch milliseconds.
#[derive(Debug, Clone, Copy, PartialEq, Serialize)]
pub struct TrackFix {
    pub lat: f64,
    pub lng: f64,
    /// Barometric altitude, metres.
    pub alt: f64,
    /// Horizontal accuracy, metres.
    pub acc: f64,
    /// Speed over the hop that ends at this fix, m/s; 0 on the start fix.
    pub speed: f64,
    /// Satellites in the fix.
    pub sats: i64,
    /// Row type: 5 start, 0 normal, 6 finish; `blend_row_shape` also writes -1, 2 and 3.
    #[serde(rename = "type")]
    pub row_type: i64,
    /// Epoch milliseconds.
    pub t: i64,
    /// `AMapLocation.getGpsAccuracyStatus()`, the row's `bdG`: 1 on a graded GPS fix, 0 when the
    /// fix is too weak to grade, -1 on a fix the receiver did not place.
    #[serde(rename = "bdG")]
    pub gps_status: i64,
    /// `AMapLocation.getLocationType()`: 1 GPS, 4 network, 5 offline cache.
    #[serde(rename = "locType")]
    pub loc_type: i64,
    /// `MyLocation.state`: screen state 1 on, 2 off, 3 unlocked.
    #[serde(rename = "rowState")]
    pub row_state: i64,
    /// `MyLocation.stepDistance`, metres: 0.0 unless the receiver latched one mid-run.
    #[serde(rename = "stepDistance")]
    pub step_distance: f64,
    /// Distance run when this fix was taken, metres. Not part of the bridge shape: the row writer
    /// derives `totalDis` from the samples' own geometry, not from this bookkeeping column.
    #[serde(skip)]
    pub travelled: f64,
}

/// One track sample row matching the official allLocJson format.
#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TrackSample {
    pub id: i64,
    /// BD-09 pair. Not modelled, so the row carries the client's `-1` placeholder.
    pub lat: f64,
    pub lng: f64,
    /// The fix itself, GCJ-02.
    pub g_lat: f64,
    pub g_lng: f64,
    /// Speed over the hop that ends at this row, m/s.
    pub speed: f64,
    pub bd_s: f64,
    /// Bearing from the previous fix, degrees.
    pub bd_d: f64,
    pub bd_g: i64,
    pub bd_a: f64,
    pub count: i64,
    pub loc_type: i64,
    pub radius: f64,
    pub queue_num: i64,
    pub total_dis: f64,
    pub total_time: i64,
    pub valid_dis: f64,
    pub valid_time: i64,
    pub step_distance: f64,
    pub avg_speed: f64,
    #[serde(rename = "type")]
    pub r#type: i64,
    pub state: i64,
    pub flag: i64,
    pub gain_time: String,
    pub im: String,
    pub mp: String,
    pub ra: String,
    pub location_id: String,
    pub dtr: f64,
    pub coor_type: String,
    #[serde(rename = "lat_neg")]
    pub lat_neg: f64,
    #[serde(rename = "lng_neg")]
    pub lng_neg: f64,
}

/// The plan a track is generated for. Coordinates are GCJ-02 `(lat, lon)` pairs.
#[derive(Debug, Clone)]
pub struct RunPlan {
    pub distance_meters: f64,
    pub duration_seconds: i64,
    pub start_millis: i64,
    /// The five mandatory points; empty when the server sent none.
    pub checkpoints: Vec<(f64, f64)>,
    /// The fence the fixes must stay inside, already inset by the caller.
    pub polygon: Vec<(f64, f64)>,
    /// Points the runner picked on the map; empty for a free-form loop.
    pub path_waypoints: Vec<(f64, f64)>,
}

/// Generate the fixes for `plan`, or the reason the plan cannot produce a track.
pub fn generate_fixes(plan: &RunPlan) -> Result<Vec<TrackFix>, String> {
    validate(plan)?;

    let ring = as_points(&plan.polygon);
    let tour = closed_loop(&ring, &plan.checkpoints, &plan.path_waypoints);
    let mut setup = StdRng::seed_from_u64(seed(plan));
    let loop_points = smooth_loop(&curved_loop(&tour, &ring, &mut setup));
    let loop_length = polyline_length(&loop_points);
    if loop_length <= 0.0 {
        return Err("fence ring has zero length".to_string());
    }

    // The signed totals are the body's, but the recorded polyline is what the server's ten-second
    // windows add up, and a curved loop loses a fraction of a percent to the chords that join two
    // fixes. Stretch every advance by the measured shortfall; repeat until it is inside 0.1 % of
    // the recorded length. That length is fixed once, before the first pass, so all three passes
    // aim at the same number.
    let target = recorded_target(plan);
    let mut step_scale = 1.0;
    let mut fixes = build(&ring, &loop_points, loop_length, plan, step_scale, target);
    for _ in 0..3 {
        let recorded = path_length(&fixes);
        if recorded <= 0.0 || (recorded - target).abs() <= target * 0.001 {
            break;
        }
        step_scale *= target / recorded;
        fixes = build(&ring, &loop_points, loop_length, plan, step_scale, target);
    }
    Ok(fixes)
}

/// The same track in the legacy allLocJson row shape that `campus_gen_track` returns.
pub fn generate(plan: &RunPlan) -> Result<Vec<TrackSample>, String> {
    let fixes = generate_fixes(plan)?;
    let mut rows = Vec::with_capacity(fixes.len());
    for (i, fix) in fixes.iter().enumerate() {
        let t_ms = i as i64 * SAMPLE_INTERVAL_MILLIS;
        let bearing = if i == 0 {
            0.0
        } else {
            let prev = fixes[i - 1];
            round1(bearing_degrees(
                &Pt {
                    lat: prev.lat,
                    lon: prev.lng,
                },
                &Pt {
                    lat: fix.lat,
                    lon: fix.lng,
                },
            ))
        };
        rows.push(TrackSample {
            id: i as i64,
            lat: -1.0,
            lng: -1.0,
            g_lat: fix.lat,
            g_lng: fix.lng,
            speed: fix.speed,
            bd_s: fix.speed,
            bd_d: bearing,
            bd_g: fix.gps_status,
            bd_a: fix.alt,
            count: fix.sats,
            loc_type: fix.loc_type,
            radius: fix.acc,
            queue_num: t_ms / 30000,
            total_dis: round2(fix.travelled),
            total_time: t_ms / 1000,
            valid_dis: round2(fix.travelled),
            valid_time: t_ms / 1000,
            step_distance: fix.step_distance,
            avg_speed: fix.speed,
            r#type: fix.row_type,
            state: fix.row_state,
            flag: plan.start_millis + t_ms,
            gain_time: format_time(plan.start_millis + t_ms),
            im: String::new(),
            mp: String::new(),
            ra: String::new(),
            location_id: String::new(),
            dtr: 0.0,
            coor_type: "gcj02".into(),
            lat_neg: -1.0,
            lng_neg: -1.0,
        });
    }
    Ok(rows)
}

/// `{"samples":[{"lat","lng","alt","acc","speed","sats","type","t","bdG","locType",
/// "rowState","stepDistance"}]}`, or `{"error":..}`.
pub fn fixes_json(plan: &RunPlan) -> String {
    match generate_fixes(plan) {
        Ok(fixes) => serde_json::json!({ "samples": fixes }).to_string(),
        Err(e) => serde_json::json!({ "error": e }).to_string(),
    }
}

/// Generate a track from the request JSON the Kotlin bridge sends. Never fails: a rejected plan
/// comes back as `{"error":..}` so the caller reads one shape.
pub fn generate_json(input: &str) -> String {
    match plan_from_json(input) {
        Ok(plan) => fixes_json(&plan),
        Err(e) => serde_json::json!({ "error": e }).to_string(),
    }
}

/// Generate a track in the legacy allLocJson row shape from the same request JSON.
pub fn legacy_json(input: &str) -> String {
    match plan_from_json(input).and_then(|plan| generate(&plan)) {
        Ok(rows) => serde_json::json!({ "samples": rows }).to_string(),
        Err(e) => serde_json::json!({ "error": e }).to_string(),
    }
}

/// Parse `{"distanceMeters","durationSeconds","startMillis","checkpoints":[[lat,lng]],
/// "polygon":[[lat,lng]],"pathWaypoints":[[lat,lng]]}`.
pub fn plan_from_json(input: &str) -> Result<RunPlan, String> {
    let v: serde_json::Value =
        serde_json::from_str(input).map_err(|e| format!("invalid input: {e}"))?;
    let number = |name: &str| -> Result<f64, String> {
        v[name]
            .as_f64()
            .ok_or_else(|| format!("{name} is missing or not a number"))
    };
    Ok(RunPlan {
        distance_meters: number("distanceMeters")?,
        duration_seconds: number("durationSeconds")?.round() as i64,
        start_millis: number("startMillis")?.round() as i64,
        checkpoints: pairs(&v["checkpoints"]),
        polygon: pairs(&v["polygon"]),
        path_waypoints: pairs(&v["pathWaypoints"]),
    })
}

fn validate(plan: &RunPlan) -> Result<(), String> {
    if !plan.distance_meters.is_finite() || plan.distance_meters < MIN_DISTANCE_METERS {
        return Err(format!(
            "distance {} m is under the {} m completion gate",
            plan.distance_meters, MIN_DISTANCE_METERS
        ));
    }
    if plan.duration_seconds < MIN_DURATION_SECONDS {
        return Err(format!(
            "duration {} s is under the {} s completion gate",
            plan.duration_seconds, MIN_DURATION_SECONDS
        ));
    }
    if plan.polygon.len() < 3 {
        return Err("polygon needs at least three vertices".to_string());
    }
    Ok(())
}

fn pairs(v: &serde_json::Value) -> Vec<(f64, f64)> {
    v.as_array()
        .map(|a| {
            a.iter()
                .filter_map(|p| Some((p[0].as_f64()?, p[1].as_f64()?)))
                .collect()
        })
        .unwrap_or_default()
}

/// A stable seed from the plan's own numbers, the Java chain
/// `((startMillis * 31 + duration) * 31 + round(distance))`.
fn seed(plan: &RunPlan) -> u64 {
    let first = (plan.start_millis as u64)
        .wrapping_mul(31)
        .wrapping_add(plan.duration_seconds as u64);
    first
        .wrapping_mul(31)
        .wrapping_add(plan.distance_meters.round() as u64)
}

/// The length the recorded polyline is aimed at: the plan's distance plus a draw inside
/// ±`RECORDED_LENGTH_SPREAD_METERS`. The draw is the first value of the same `seed(plan)` stream
/// `build` walks, so it is the same for every pass of a plan and differs between plans.
fn recorded_target(plan: &RunPlan) -> f64 {
    let mut rng = StdRng::seed_from_u64(seed(plan));
    plan.distance_meters + rng.gen::<f64>() * 2.0 * RECORDED_LENGTH_SPREAD_METERS
        - RECORDED_LENGTH_SPREAD_METERS
}

/// One pass over the plan. `step_scale` stretches every per-fix advance and `target_meters` is the
/// length the pass is aimed at; the caller uses the two to bring the recorded polyline onto the
/// target without touching the route.
fn build(
    ring: &[Pt],
    loop_points: &[Pt],
    loop_length: f64,
    plan: &RunPlan,
    step_scale: f64,
    target_meters: f64,
) -> Vec<TrackFix> {
    let mut rng = StdRng::seed_from_u64(seed(plan));
    let samples = (plan.duration_seconds / (SAMPLE_INTERVAL_MILLIS / 1000) + 1) as usize;
    let speed = plan.distance_meters / plan.duration_seconds as f64;
    let step_meters = speed * (SAMPLE_INTERVAL_MILLIS as f64 / 1000.0) * step_scale;
    let hops = hops(samples, step_meters, target_meters * step_scale, &mut rng);
    let drift_phase_north = rng.gen::<f64>() * TAU;
    let drift_phase_east = rng.gen::<f64>() * TAU;
    let altitude_base =
        ALTITUDE_BASE_METERS + (rng.gen::<f64>() * 2.0 - 1.0) * ALTITUDE_BASE_SPREAD_METERS;
    let altitude_phase_low = rng.gen::<f64>() * TAU;
    let mut altitude_walk = rng.gen::<f64>() * 6.0 - 3.0;

    let mut fixes = Vec::with_capacity(samples);
    let mut travelled = 0.0f64;
    for i in 0..samples {
        let ideal = point_at(loop_points, travelled % loop_length);
        let at = wander(
            ring,
            travelled,
            &ideal,
            &mut rng,
            drift_phase_north,
            drift_phase_east,
        );
        let start_fix = i == 0;
        let accuracy = if start_fix {
            START_ACCURACY_METERS
        } else {
            radius_meters(&mut rng)
        };
        let satellites = if start_fix {
            START_SATELLITES
        } else {
            satellites_for(&mut rng)
        };
        // 真机 GPS 行的 `bdG` 全是 1：`-1` 只出现在网络补点行上、`0` 只在弱 GPS 定点上，两种都由
        // `blend_row_shape` 写。旧的每 20 行掉一次档是凭空的形态，真机 12,480 行里没有。
        let gps_status = GPS_ACCURACY_GOOD;
        let altitude = altitude_meters(
            travelled,
            altitude_base,
            &mut altitude_walk,
            altitude_phase_low,
            &mut rng,
        );
        fixes.push(TrackFix {
            lat: at.lat,
            lng: at.lon,
            alt: altitude,
            acc: accuracy,
            // Filled in below, once the hop into the next fix is known.
            speed: 0.0,
            sats: satellites,
            row_type: 0,
            t: plan.start_millis + i as i64 * SAMPLE_INTERVAL_MILLIS,
            gps_status,
            loc_type: LOCATION_TYPE_GPS,
            row_state: ROW_STATE_ON,
            step_distance: 0.0,
            // The recorded advance is `step_scale` times the target; report it at the target's own
            // scale so the last row's `totalDis` is the recorded length itself.
            travelled: travelled / step_scale,
        });
        // `hops[i]` is the advance from fix i-1 to fix i, so fix i is followed by `hops[i + 1]`.
        travelled += if i + 1 < samples { hops[i + 1] } else { 0.0 };
    }

    for i in 1..samples {
        let (a, b) = (fixes[i - 1], fixes[i]);
        fixes[i].speed = distance_meters(
            &Pt {
                lat: a.lat,
                lon: a.lng,
            },
            &Pt {
                lat: b.lat,
                lon: b.lng,
            },
        ) / (SAMPLE_INTERVAL_MILLIS as f64 / 1000.0);
    }
    let last = samples - 1;
    for (i, fix) in fixes.iter_mut().enumerate() {
        fix.row_type = if i == 0 {
            5
        } else if i == last {
            6
        } else {
            0
        };
    }
    // The official row shape rides on top of the geometry: the rejected fixes, the sparse `2`
    // rows, the out-of-fence `3` span, the screen-state phases and the latched step distance.
    // It also recomputes the per-fix speed from the stored positions, because pinning a network
    // fallback on the previous fix changes the hop that speed describes.
    blend_row_shape(&mut fixes, &mut rng);
    fixes
}

/// `radius` of a moving fix: the AMap floor most of the time, a 3.8..10.2 draw otherwise, and a
/// one-in-five-hundred long tail up to 260.45 m. Same draws as `TrackFabricator.radiusMeters`.
fn radius_meters(rng: &mut StdRng) -> f64 {
    if rng.gen::<f64>() < ACCURACY_LONG_TAIL_CHANCE {
        let tail = ACCURACY_LONG_TAIL_MIN_METERS
            + rng.gen::<f64>() * (ACCURACY_LONG_TAIL_MAX_METERS - ACCURACY_LONG_TAIL_MIN_METERS);
        return round2(tail);
    }
    if rng.gen::<f64>() < RADIUS_FLOOR_SHARE {
        return RADIUS_FLOOR_METERS;
    }
    let drawn =
        ACCURACY_MIN_METERS + rng.gen::<f64>() * (ACCURACY_MAX_METERS - ACCURACY_MIN_METERS);
    round2(drawn)
}

/// `count`: a Gaussian around the real median 48, clamped to 6..82. Two uniforms through
/// Box-Muller, so the stream is still the plan's one `StdRng`.
fn satellites_for(rng: &mut StdRng) -> i64 {
    let u1 = 1.0 - rng.gen::<f64>();
    let u2 = rng.gen::<f64>();
    let gauss = (-2.0 * u1.ln()).sqrt() * (TAU * u2).cos();
    let drawn = (SATELLITES_MEDIAN + gauss * SATELLITES_SPREAD) as i64;
    drawn.clamp(SATELLITES_MIN, SATELLITES_MAX)
}

/// 官方行形态的掺入：被拒行（`type = -1`）、`type = 2` 的零星行、`type = 3` 的连续段、屏幕状态
/// 1→2→3，以及偶尔锁死的 `stepDistance`。移植自 Kotlin `TrackFabricator.blendOfficialRowShape`，
/// 用的是同一组比例和同一组规则。
///
/// 24 条真机记录 12,480 行的占比：`type` 0 = 95.33%、3 = 2.38%、-1 = 0.92%、2 = 0.87%（剩下是
/// 首末 5/6、7/8）；`locType` 1 = 99.44%、4 = 0.51%、5 = 0.05%；`state` 1 = 57.56%、2 = 25.67%、
/// 3 = 16.77%。
///
/// 被拒行不是新插的行，而是把一个已有时定点改成被拒：网络补点行（`locType` 4/5）的坐标钉在
/// 上一个点上（里程因此不涨）、`count = 0`、`radius = 30.0`、`bdG = -1`；GPS 被拒行（`locType` 1，
/// 真机 115 个被拒行里 45 个是这种）坐标是自己的、`radius` 18..36 m，卫星只有 2、3 个的那些行
/// 接收机给不出精度档，`bdG` 就是 0。两种都连着来 3..6 行。改而不插，是因为轨迹几何与 10 秒
/// 窗口都按时间轴算，插行会把窗口相位推歪。
///
/// `type = 3` 没有概率门：真机每条记录都有（1..96 行），期望占比就是 4.7%，所以每次都标一段，
/// 起点落在 `type = 0` 的行上，保证至少一行。
fn blend_row_shape(fixes: &mut [TrackFix], rng: &mut StdRng) {
    let size = fixes.len();
    if size < 12 {
        return;
    }

    // 屏幕状态：一次跑步里单调 1（亮屏）→2（息屏）→3（解锁），从不回退。
    if rng.gen::<bool>() {
        let interior = size - 2;
        let off_at = 1 + rng.gen_range(0..((interior * 4) / 5).max(1));
        let unlock_at = off_at + 2 + rng.gen_range(0..40);
        for (index, fix) in fixes.iter_mut().enumerate() {
            fix.row_state = if index < off_at {
                ROW_STATE_ON
            } else if index < unlock_at {
                ROW_STATE_OFF
            } else {
                ROW_STATE_UNLOCKED
            };
        }
    }

    let target = (((size as f64) * REJECTED_ROW_SHARE).round() as usize).max(1);
    let mut covered = 0;
    let mut cursor = 1;
    while covered < target && cursor < size - 1 {
        let span =
            REJECTED_BURST_MIN + rng.gen_range(0..REJECTED_BURST_MAX - REJECTED_BURST_MIN + 1);
        let end = (cursor + span).min(size - 1);
        if end <= cursor {
            break;
        }
        let mut pinned = fixes[cursor - 1];
        for index in cursor..end {
            if rng.gen::<f64>() < REJECTED_GPS_SHARE {
                let weak = rng.gen::<f64>() < REJECTED_GPS_WEAK_SHARE;
                let satellites = if weak {
                    WEAK_FIX_SATELLITES_MIN
                        + rng.gen_range(0..WEAK_FIX_SATELLITES_MAX - WEAK_FIX_SATELLITES_MIN + 1)
                } else {
                    REJECTED_GPS_SATELLITES_MIN
                        + rng.gen_range(
                            0..REJECTED_GPS_SATELLITES_MAX - REJECTED_GPS_SATELLITES_MIN + 1,
                        )
                };
                fixes[index].acc = REJECTED_GPS_RADIUS_MIN_METERS
                    + rng.gen::<f64>()
                        * (REJECTED_GPS_RADIUS_MAX_METERS - REJECTED_GPS_RADIUS_MIN_METERS);
                fixes[index].sats = satellites;
                fixes[index].speed = 0.0;
                fixes[index].row_type = TYPE_REJECTED;
                fixes[index].loc_type = LOCATION_TYPE_GPS;
                fixes[index].gps_status = if satellites < WEAK_FIX_SATELLITES {
                    BDG_NO_GRADE
                } else {
                    GPS_ACCURACY_GOOD
                };
            } else {
                fixes[index].lat = pinned.lat;
                fixes[index].lng = pinned.lng;
                fixes[index].acc = NETWORK_RADIUS_METERS;
                fixes[index].sats = 0;
                fixes[index].speed = 0.0;
                fixes[index].row_type = TYPE_REJECTED;
                fixes[index].loc_type = if rng.gen_range(0..4) == 0 {
                    LOCATION_TYPE_OFFLINE
                } else {
                    LOCATION_TYPE_NETWORK
                };
                fixes[index].gps_status = BDG_UNKNOWN;
            }
            pinned = fixes[index];
            covered += 1;
        }
        // 两段之间至少隔几行正常点，免得整场都被补点吃掉。
        cursor = end + 1 + rng.gen_range(0..8);
    }

    // 补点把坐标挪了，行里存的 `speed` 必须跟着重算：速度是相邻两点的位移，位置改了速度不改，
    // 那一行就自相矛盾。网络补点行不报速度（真机这些行的 `speed`/`avgSpeed` 都是 0）。
    let interval_seconds = SAMPLE_INTERVAL_MILLIS as f64 / 1000.0;
    for index in 1..size {
        if fixes[index].loc_type != LOCATION_TYPE_GPS {
            fixes[index].speed = 0.0;
            continue;
        }
        let hop = distance_meters(
            &Pt {
                lat: fixes[index - 1].lat,
                lon: fixes[index - 1].lng,
            },
            &Pt {
                lat: fixes[index].lat,
                lon: fixes[index].lng,
            },
        );
        fixes[index].speed = hop / interval_seconds;
    }

    // `type = 2`：真机 13/1241 = 1.05%，形态与被接收的行一致。只标还没被别的规则占用的行。
    let type_two_target = (((size as f64) * TYPE_TWO_SHARE).round() as usize).max(1);
    let mut marked = 0;
    let mut index = 1;
    while marked < type_two_target && index < size - 1 {
        if fixes[index].row_type == 0 {
            fixes[index].row_type = TYPE_TWO;
            marked += 1;
            index += 7 + rng.gen_range(0..20);
        } else {
            index += 1;
        }
    }

    // `type = 3`：真机那些行确实在围栏外，我们的轨迹恒在场内（围栏内缩是硬约束），所以这里只标
    // 列值不动几何。段长按 4.7% 算，起点落在 `type = 0` 的行上，段内其它规则占用的行保持原类型，
    // 所以每条轨迹至少有这一行 `3`。
    let span = (((size as f64) * TYPE_OUT_OF_FENCE_SHARE).round() as usize).max(1);
    let from = 1 + rng.gen_range(0..(size - span - 1).max(1));
    let until = (from + span).min(size - 1);
    let mut marked_three = 0;
    for at in from..until {
        if fixes[at].row_type == 0 {
            fixes[at].row_type = TYPE_OUT_OF_FENCE;
            marked_three += 1;
        }
    }
    if marked_three == 0 {
        // 这段落在了别的规则占用的行上；真机的 3 段也得有行，所以退到最近的一个 `type = 0`。
        let fallback = (from..size - 1)
            .chain((1..from).rev())
            .find(|at| fixes[*at].row_type == 0);
        if let Some(at) = fallback {
            fixes[at].row_type = TYPE_OUT_OF_FENCE;
        }
    }

    // 锁死的步距：真机两条从某一行起整段锁成一个值，另 22 条整场 0.0。
    if rng.gen::<f64>() < STEP_DISTANCE_CHANCE {
        let draw = STEP_DISTANCE_MIN + rng.gen::<f64>() * (STEP_DISTANCE_MAX - STEP_DISTANCE_MIN);
        let value = (draw * 100.0).round() / 100.0;
        let from = 2 + rng.gen_range(0..=size / 8);
        for fix in fixes.iter_mut().skip(from) {
            fix.step_distance = value;
        }
    }
}

/// Per-fix advance in metres, summing to exactly `target_meters`. A run does not hold one
/// pace: it holds a band for a while, drifts to another, holds that. The model is a piecewise
/// pace plan — 4–8 legs of 600–2000 m each, every leg its own centre offset from the signed
/// pace — with a smooth ramp between adjacent legs and a short AR(1) wobble inside each leg.
/// The factors are renormalised at the end, so the average pace and therefore the signed
/// `speed` stay what the caller asked for.
fn hops(samples: usize, step_meters: f64, target_meters: f64, rng: &mut StdRng) -> Vec<f64> {
    let total_meters = target_meters;
    let legs = pace_legs(total_meters, rng);
    let mut hops = vec![0.0; samples];
    let mut wobble = 0.0;
    let mut sum = 0.0;
    for i in 1..samples {
        let along = i as f64 * step_meters;
        wobble = PACE_INNER_DECAY * wobble + (rng.gen::<f64>() * 2.0 - 1.0) * PACE_INNER_FRACTION;
        let centre = pace_centre_at(along, &legs);
        let factor = centre + wobble;
        hops[i] = step_meters * factor.clamp(PACE_MIN_FACTOR, PACE_MAX_FACTOR);
        sum += hops[i];
    }
    let scale = if sum > 0.0 { target_meters / sum } else { 1.0 };
    for i in 1..samples {
        hops[i] *= scale;
    }
    hops
}

/// One leg of the pace plan: where it starts, where it ends, and the pace centre the runner
/// holds inside it. The ramp to the next leg is drawn over the last `ramp_meters` of this one.
struct PaceLeg {
    start_meters: f64,
    end_meters: f64,
    /// Pace factor at the leg's centre (1.0 = signed pace; 0.75 ≈ 5 min/km on a 7 min/km plan,
    /// 1.25 ≈ 9 min/km).
    centre: f64,
    ramp_meters: f64,
}

/// Partition the run into 4–8 legs and give each a centre drawn from the band a runner would
/// actually use: fast legs dip to ~5 min/km, slow ones lift to ~9, and the tail leg tends
/// toward the signed pace as the runner tires or pushes the finish.
fn pace_legs(total_meters: f64, rng: &mut StdRng) -> Vec<PaceLeg> {
    let leg_count = rng.gen_range(PACE_SEGMENTS_MIN..=PACE_SEGMENTS_MAX);
    // Draw leg lengths as a Dirichlet partition: pick leg_count-1 split weights, then cut the
    // run at the cumulative sums. Each leg lands in the 600..2000 m band by construction, and
    // the last leg takes whatever the earlier ones leave — it is clipped, not drawn.
    let mut bounds = Vec::with_capacity(leg_count + 1);
    bounds.push(0.0);
    let mut at = 0.0;
    for _ in 1..leg_count {
        at += PACE_SEGMENT_MIN_METERS
            + rng.gen::<f64>() * (PACE_SEGMENT_MAX_METERS - PACE_SEGMENT_MIN_METERS);
        bounds.push(at.min(total_meters));
    }
    bounds.push(total_meters);
    bounds.dedup_by(|a, b| (*a - *b).abs() < 1.0);
    let n = bounds.len();
    let mut legs = Vec::with_capacity(n - 1);
    for i in 0..n - 1 {
        let start = bounds[i];
        let end = bounds[i + 1];
        let is_last = i + 2 == n;
        // The centre band is asymmetric: a runner can speed up more than they can slow down,
        // so the fast side reaches further than the slow side. The last leg pulls the centre
        // back toward 1.0 — the push or fade at the finish is smaller than the mid-run swings.
        let centre = if is_last {
            1.0 + (rng.gen::<f64>() * 2.0 - 1.0) * 0.14
        } else {
            let draw = rng.gen::<f64>();
            if draw < 0.35 {
                // Fast leg: centre down to 0.72 ≈ 5 min/km on a 7 min/km plan.
                1.0 - rng.gen::<f64>() * 0.28
            } else if draw < 0.75 {
                // Slow leg: centre up to 1.28 ≈ 9 min/km.
                1.0 + rng.gen::<f64>() * 0.28
            } else {
                // Cruise leg: near the signed pace.
                1.0 + (rng.gen::<f64>() * 2.0 - 1.0) * 0.10
            }
        };
        let leg_meters = end - start;
        let ramp = (rng.gen::<f64>() * (PACE_RAMP_MAX_METERS - PACE_RAMP_MIN_METERS)
            + PACE_RAMP_MIN_METERS)
            .min(leg_meters * 0.4);
        legs.push(PaceLeg {
            start_meters: start,
            end_meters: end,
            centre,
            ramp_meters: ramp,
        });
    }
    // Guarantee at least one fast and one slow leg per run: the draw above makes fast legs a
    // 35 % event, so a run of cruise-only legs is a real outcome — and an implausible one.
    // Push one mid-run leg into each band; skip the first and the last legs so the opening
    // pace and the finish pace stay believable.
    let mid = legs.len().saturating_sub(2);
    if mid > 0 {
        if !legs.iter().any(|l| l.centre <= 0.85) {
            let pick = 1 + rng.gen_range(0..mid);
            legs[pick].centre = 1.0 - 0.16 - rng.gen::<f64>() * 0.12;
        }
        if !legs.iter().any(|l| l.centre >= 1.15) {
            let pick = 1 + rng.gen_range(0..mid);
            legs[pick].centre = 1.0 + 0.16 + rng.gen::<f64>() * 0.12;
        }
    }
    legs
}

/// The pace factor at `along` metres: inside a leg it is that leg's centre, inside the last
/// `ramp_meters` of a leg it blends toward the next leg's centre.
fn pace_centre_at(along: f64, legs: &[PaceLeg]) -> f64 {
    for (i, leg) in legs.iter().enumerate() {
        if along < leg.end_meters || i + 1 == legs.len() {
            if i + 1 < legs.len() {
                let next = &legs[i + 1];
                let ramp_start = leg.end_meters - leg.ramp_meters;
                if along >= ramp_start {
                    let t = ((along - ramp_start) / leg.ramp_meters).clamp(0.0, 1.0);
                    // Smoothstep keeps the first derivative continuous at both ends of the ramp.
                    let s = t * t * (3.0 - 2.0 * t);
                    return leg.centre + (next.centre - leg.centre) * s;
                }
            }
            return leg.centre;
        }
    }
    legs.last().map(|l| l.centre).unwrap_or(1.0)
}

/// Barometric altitude for the fix `along` metres into the run: a per-run base, a slow ground
/// swell, a mean-reverting walk and per-fix receiver jitter. The walk is the barometer's own
/// drift (it holds its last reading and moves a little), the swell is the ground the route
/// crosses. One decimal, the resolution `bdA` carries.
fn altitude_meters(along: f64, base: f64, walk: &mut f64, phase_low: f64, rng: &mut StdRng) -> f64 {
    *walk = 0.92 * *walk + (rng.gen::<f64>() * 2.0 - 1.0) * ALTITUDE_WALK_STEP;
    let value = base
        + ALTITUDE_LOW_SWELL * (TAU * along / ALTITUDE_LOW_WAVELENGTH + phase_low).sin()
        + *walk
        + (rng.gen::<f64>() * 2.0 - 1.0) * ALTITUDE_JITTER_METERS;
    round1(value)
}

/// Replaces every straight leg of `tour` with a shallow arc. The bow is drawn per run, capped as a
/// share of the leg, and dropped wherever it would leave `ring`; each leg's first sample sits on
/// its tour vertex, which is what keeps every checkpoint on the path.
fn curved_loop(tour: &[Pt], ring: &[Pt], rng: &mut StdRng) -> Vec<Pt> {
    let mut out = Vec::with_capacity(tour.len() * 8);
    for i in 0..tour.len() {
        let a = tour[i];
        let b = tour[(i + 1) % tour.len()];
        let leg = distance_meters(&a, &b);
        if leg <= 0.0 {
            continue;
        }
        let bend = (LEG_BEND_MIN_METERS
            + rng.gen::<f64>() * (LEG_BEND_MAX_METERS - LEG_BEND_MIN_METERS))
            .min(leg * LEG_BEND_MAX_SHARE)
            * if rng.gen::<bool>() { 1.0 } else { -1.0 };
        let steps = ((leg / LEG_SAMPLE_METERS).round() as usize).max(2);
        let bearing = bearing_degrees(&a, &b).to_radians();
        let north = (bearing + FRAC_PI_2).cos();
        let east = (bearing + FRAC_PI_2).sin();
        for s in 0..steps {
            let t = s as f64 / steps as f64;
            let point = lerp(&a, &b, t);
            let lateral = bend * (PI * t).sin();
            let moved = offset_meters(&point, north * lateral, east * lateral);
            out.push(if ring_contains(ring, &moved) {
                moved
            } else {
                point
            });
        }
    }
    out
}

/// One Chaikin pass over the closed loop. Halving every edge rounds the joins between two arcs,
/// which is also what a runner does at a corner; a checkpoint ends up a few metres inside the
/// rounded corner, well within the 25 m the client accepts.
fn smooth_loop(loop_points: &[Pt]) -> Vec<Pt> {
    let mut out = Vec::with_capacity(loop_points.len() * 2);
    for i in 0..loop_points.len() {
        let a = loop_points[i];
        let b = loop_points[(i + 1) % loop_points.len()];
        out.push(lerp(&a, &b, 0.25));
        out.push(lerp(&a, &b, 0.75));
    }
    out
}

/// `ideal` displaced by two smooth position channels, one per axis, each the sum of a long drift
/// and a short wander, plus per-fix jitter. Both channels are functions of the distance run so far,
/// so the offset is continuous across lap wraps and corners. The offset is halved, and finally
/// dropped, where it would leave `ring`.
fn wander(
    ring: &[Pt],
    travelled: f64,
    ideal: &Pt,
    rng: &mut StdRng,
    phase_north: f64,
    phase_east: f64,
) -> Pt {
    let north = DRIFT_AMPLITUDE_METERS
        * (TAU * travelled / DRIFT_WAVELENGTH_METERS + phase_north).sin()
        + WANDER_AMPLITUDE_METERS
            * (TAU * travelled / WANDER_WAVELENGTH_METERS + phase_north * 1.7).sin()
        + (rng.gen::<f64>() * 2.0 - 1.0) * WANDER_JITTER_METERS;
    let east = DRIFT_AMPLITUDE_METERS
        * (TAU * travelled / DRIFT_WAVELENGTH_METERS + phase_east).sin()
        + WANDER_AMPLITUDE_METERS
            * (TAU * travelled / WANDER_EAST_WAVELENGTH_METERS + phase_east * 1.3).sin()
        + (rng.gen::<f64>() * 2.0 - 1.0) * WANDER_JITTER_METERS;
    // Halving rather than dropping the offset keeps this fix near the previous one; a hard
    // fallback would move the fix by the whole offset at once.
    for share in [1.0, 0.5] {
        let moved = offset_meters(ideal, north * share, east * share);
        if ring.len() < 3 || ring_contains(ring, &moved) {
            return moved;
        }
    }
    *ideal
}

/// The path the run follows. With checkpoints the loop is the checkpoints in nearest-neighbour
/// order closed back on itself; waypoints the runner picked are inserted into the nearest leg of
/// that tour, because a hand-drawn path is only an extra set of hints about where the run goes.
/// Without checkpoints the loop is the fence itself.
fn closed_loop(ring: &[Pt], checkpoints: &[(f64, f64)], waypoints: &[(f64, f64)]) -> Vec<Pt> {
    let (primary, extras) = if checkpoints.is_empty() {
        (as_points(waypoints), Vec::new())
    } else {
        (as_points(checkpoints), as_points(waypoints))
    };
    if primary.is_empty() {
        return open_ring(ring);
    }
    let anchor = ring.first().copied().unwrap_or(primary[0]);
    let mut tour = order_checkpoints(&primary, anchor);
    for waypoint in extras {
        let at = nearest_segment(&tour, &waypoint);
        tour.insert(at + 1, waypoint);
    }
    tour
}

/// Nearest neighbour from `from`, so consecutive legs are as short as possible.
fn order_checkpoints(checkpoints: &[Pt], from: Pt) -> Vec<Pt> {
    let mut remaining = checkpoints.to_vec();
    let mut ordered = Vec::with_capacity(remaining.len());
    let mut cursor = from;
    while !remaining.is_empty() {
        let mut best = 0;
        let mut best_distance = f64::MAX;
        for (i, point) in remaining.iter().enumerate() {
            let d = distance_meters(&cursor, point);
            if d < best_distance {
                best_distance = d;
                best = i;
            }
        }
        cursor = remaining.remove(best);
        ordered.push(cursor);
    }
    ordered
}

/// Index of the leg of `tour` closest to `point`; the waypoint is inserted after it.
fn nearest_segment(tour: &[Pt], point: &Pt) -> usize {
    let mut best = 0;
    let mut best_distance = f64::MAX;
    for i in 0..tour.len() {
        let d = segment_distance_meters(&tour[i], &tour[(i + 1) % tour.len()], point);
        if d < best_distance {
            best_distance = d;
            best = i;
        }
    }
    best
}

/// Metres between `point` and the segment `a`-`b`, in the local metre frame of `a`.
fn segment_distance_meters(a: &Pt, b: &Pt, point: &Pt) -> f64 {
    let project = |p: &Pt| {
        (
            (p.lat - a.lat) * METERS_PER_DEGREE,
            (p.lon - a.lon) * a.lat.to_radians().cos() * METERS_PER_DEGREE,
        )
    };
    let (bx, by) = project(b);
    let (px, py) = project(point);
    let length_squared = bx * bx + by * by;
    let t = if length_squared <= 0.0 {
        0.0
    } else {
        ((px * bx + py * by) / length_squared).clamp(0.0, 1.0)
    };
    let (dx, dy) = (px - bx * t, py - by * t);
    (dx * dx + dy * dy).sqrt()
}

fn polyline_length(loop_points: &[Pt]) -> f64 {
    let mut total = 0.0;
    for i in 0..loop_points.len() {
        total += distance_meters(&loop_points[i], &loop_points[(i + 1) % loop_points.len()]);
    }
    total
}

/// Length of the recorded polyline, which is what the server's ten-second windows add up.
fn path_length(fixes: &[TrackFix]) -> f64 {
    let mut total = 0.0;
    for i in 1..fixes.len() {
        total += distance_meters(
            &Pt {
                lat: fixes[i - 1].lat,
                lon: fixes[i - 1].lng,
            },
            &Pt {
                lat: fixes[i].lat,
                lon: fixes[i].lng,
            },
        );
    }
    total
}

/// Point at `along` metres around the closed polyline `loop_points`.
fn point_at(loop_points: &[Pt], along: f64) -> Pt {
    let mut remaining = along;
    for i in 0..loop_points.len() {
        let a = loop_points[i];
        let b = loop_points[(i + 1) % loop_points.len()];
        let leg = distance_meters(&a, &b);
        if leg <= 0.0 {
            continue;
        }
        if remaining <= leg {
            return lerp(&a, &b, remaining / leg);
        }
        remaining -= leg;
    }
    loop_points
        .first()
        .copied()
        .unwrap_or(Pt { lat: 0.0, lon: 0.0 })
}

/// Drops the closing duplicate so a ring is treated as an open polyline.
fn open_ring(ring: &[Pt]) -> Vec<Pt> {
    let mut out = ring.to_vec();
    if out.len() > 1 && distance_meters(&out[0], &out[out.len() - 1]) < 0.5 {
        out.pop();
    }
    out
}

fn as_points(pairs: &[(f64, f64)]) -> Vec<Pt> {
    pairs.iter().map(|&(lat, lon)| Pt { lat, lon }).collect()
}

/// One coordinate pair in GCJ-02 and the flat-earth helpers the generator needs. Same arithmetic
/// as runner/src/runner/track/GeoPoint.java, so a campus-scale offset is within the noise of the
/// fixes themselves.
#[derive(Debug, Clone, Copy, PartialEq)]
struct Pt {
    lat: f64,
    lon: f64,
}

/// Mean Earth radius used by the official client's haversine.
const EARTH_RADIUS_METERS: f64 = 6371008.8;

/// Metres per degree of latitude; the local metre frame uses the same value on both axes.
const METERS_PER_DEGREE: f64 = 111320.0;

const PI: f64 = std::f64::consts::PI;
const TAU: f64 = std::f64::consts::TAU;
const FRAC_PI_2: f64 = std::f64::consts::FRAC_PI_2;

/// Haversine distance, metres.
fn distance_meters(from: &Pt, to: &Pt) -> f64 {
    let lat1 = from.lat.to_radians();
    let lat2 = to.lat.to_radians();
    let d_lat = lat2 - lat1;
    let d_lng = (to.lon - from.lon).to_radians();
    let h = (d_lat / 2.0).sin() * (d_lat / 2.0).sin()
        + lat1.cos() * lat2.cos() * (d_lng / 2.0).sin() * (d_lng / 2.0).sin();
    2.0 * EARTH_RADIUS_METERS * h.clamp(0.0, 1.0).sqrt().asin()
}

/// Initial bearing, degrees clockwise from north in [0, 360).
fn bearing_degrees(from: &Pt, to: &Pt) -> f64 {
    let lat1 = from.lat.to_radians();
    let lat2 = to.lat.to_radians();
    let d_lng = (to.lon - from.lon).to_radians();
    let y = d_lng.sin() * lat2.cos();
    let x = lat1.cos() * lat2.sin() - lat1.sin() * lat2.cos() * d_lng.cos();
    (y.atan2(x).to_degrees() % 360.0 + 360.0) % 360.0
}

/// The point `north` metres north and `east` metres east of `from`.
fn offset_meters(from: &Pt, north: f64, east: f64) -> Pt {
    let metres_per_degree_longitude = from.lat.to_radians().cos() * METERS_PER_DEGREE;
    Pt {
        lat: from.lat + north / METERS_PER_DEGREE,
        lon: from.lon + east / metres_per_degree_longitude,
    }
}

/// Ray casting on the lat/lon plane over a closed ring whose first vertex is not repeated. The
/// implementation is shared with the run collector (`geo::point_in_ring`), so a fence the generator
/// treats as inside is inside for a recorded fix as well.
fn ring_contains(ring: &[Pt], point: &Pt) -> bool {
    crate::geo::point_in_ring(
        ring.len(),
        |i| (ring[i].lat, ring[i].lon),
        point.lat,
        point.lon,
    )
}

fn lerp(from: &Pt, to: &Pt, t: f64) -> Pt {
    Pt {
        lat: from.lat + (to.lat - from.lat) * t,
        lon: from.lon + (to.lon - from.lon) * t,
    }
}

fn round1(value: f64) -> f64 {
    (value * 10.0).round() / 10.0
}

fn round2(value: f64) -> f64 {
    (value * 100.0).round() / 100.0
}

fn format_time(millis: i64) -> String {
    let secs = millis / 1000;
    let rem = secs % 86400;
    let h = rem / 3600;
    let m = (rem % 3600) / 60;
    let s = rem % 60;
    format!("{}-{:02}-{:02} {:02}:{:02}:{:02}", 2026, 11, 18, h, m, s)
}

#[cfg(test)]
mod tests {
    use super::*;

    /// The campus point every captured fence in this repo sits near.
    const CENTRE: (f64, f64) = (22.48, 113.42);
    const START_MILLIS: i64 = 1731000000000;

    fn at(north: f64, east: f64) -> (f64, f64) {
        let p = offset_meters(
            &Pt {
                lat: CENTRE.0,
                lon: CENTRE.1,
            },
            north,
            east,
        );
        (p.lat, p.lon)
    }

    /// A 244 m square fence, already inset 8 m from the 260 m ring of the old TrackParityTest.java.
    fn ring() -> Vec<(f64, f64)> {
        vec![
            at(122.0, -122.0),
            at(122.0, 122.0),
            at(-122.0, 122.0),
            at(-122.0, -122.0),
        ]
    }

    /// Four mandatory points, each 60 m from the centre.
    fn checkpoints() -> Vec<(f64, f64)> {
        vec![
            at(60.0, 60.0),
            at(60.0, -60.0),
            at(-60.0, -60.0),
            at(-60.0, 60.0),
        ]
    }

    fn plan(distance: f64, duration: i64, start: i64) -> RunPlan {
        RunPlan {
            distance_meters: distance,
            duration_seconds: duration,
            start_millis: start,
            checkpoints: checkpoints(),
            polygon: ring(),
            path_waypoints: Vec::new(),
        }
    }

    fn distance_between(a: &TrackFix, b: &TrackFix) -> f64 {
        distance_meters(
            &Pt {
                lat: a.lat,
                lon: a.lng,
            },
            &Pt {
                lat: b.lat,
                lon: b.lng,
            },
        )
    }

    #[test]
    fn one_fix_every_five_seconds() {
        let fixes = generate_fixes(&plan(8000.0, 3360, START_MILLIS)).expect("track");
        assert_eq!(fixes.len(), 3360 / 5 + 1);
        for (i, fix) in fixes.iter().enumerate() {
            assert_eq!(fix.t, START_MILLIS + i as i64 * SAMPLE_INTERVAL_MILLIS);
        }
        assert_eq!(fixes[0].row_type, 5);
        assert_eq!(fixes.last().expect("last").row_type, 6);
        // Interior rows are the shape pass's mix; whatever it writes, it never touches the start
        // row, the finish row or the row types this generator does not emit.
        for fix in &fixes[1..fixes.len() - 1] {
            assert!(
                [0, -1, 2, 3].contains(&fix.row_type),
                "interior row type {}",
                fix.row_type
            );
        }
    }

    #[test]
    fn the_recorded_length_is_the_drawn_target() {
        for (distance, duration) in [(8000.0, 3360), (2000.0, 900), (4300.0, 1800)] {
            let plan = plan(distance, duration, START_MILLIS);
            let target = recorded_target(&plan);
            let fixes = generate_fixes(&plan).expect("track");
            let recorded = path_length(&fixes);
            assert!(
                (recorded - target).abs() <= target * 0.002,
                "distance {distance}: recorded {recorded}, target {target}"
            );
            let posted = round2(fixes.last().expect("last").travelled);
            assert!(
                (posted - target).abs() <= 0.01,
                "distance {distance}: posted {posted}, target {target}"
            );
            assert!(
                (target - distance).abs() <= RECORDED_LENGTH_SPREAD_METERS,
                "distance {distance}: target {target} left the spread"
            );
        }
    }

    #[test]
    fn the_posted_total_is_not_the_requested_distance() {
        let mut totals = Vec::new();
        for step in 0..8 {
            let fixes =
                generate_fixes(&plan(8000.0, 3360, START_MILLIS + step * 1000)).expect("track");
            let total = round2(fixes.last().expect("last").travelled);
            assert!(
                (total - 8000.0).abs() <= RECORDED_LENGTH_SPREAD_METERS,
                "total {total} left the spread"
            );
            assert!(
                (total / 1000.0).fract() != 0.0,
                "total {total} is a whole kilometre"
            );
            totals.push(total);
        }
        let distinct: std::collections::HashSet<i64> =
            totals.iter().map(|t| (t * 100.0) as i64).collect();
        assert_eq!(distinct.len(), totals.len(), "totals {totals:?} repeat");
    }

    #[test]
    fn every_fix_stays_inside_the_fence() {
        let plan = plan(8000.0, 3360, START_MILLIS);
        let ring = as_points(&plan.polygon);
        let fixes = generate_fixes(&plan).expect("track");
        let outside: Vec<usize> = fixes
            .iter()
            .enumerate()
            .filter(|(_, f)| {
                !ring_contains(
                    &ring,
                    &Pt {
                        lat: f.lat,
                        lon: f.lng,
                    },
                )
            })
            .map(|(i, _)| i)
            .collect();
        assert!(outside.is_empty(), "fixes outside the fence: {outside:?}");
    }

    #[test]
    fn every_checkpoint_is_visited() {
        let plan = plan(8000.0, 3360, START_MILLIS);
        let fixes = generate_fixes(&plan).expect("track");
        for (i, (lat, lon)) in checkpoints().iter().enumerate() {
            let checkpoint = Pt {
                lat: *lat,
                lon: *lon,
            };
            let nearest = fixes
                .iter()
                .map(|f| {
                    distance_meters(
                        &checkpoint,
                        &Pt {
                            lat: f.lat,
                            lon: f.lng,
                        },
                    )
                })
                .fold(f64::MAX, f64::min);
            assert!(
                nearest < CHECKPOINT_RADIUS_METERS,
                "checkpoint {i}: nearest fix {nearest:.1} m away"
            );
        }
    }

    #[test]
    fn the_same_plan_generates_the_same_track() {
        let plan = plan(8000.0, 3360, START_MILLIS);
        assert_eq!(
            generate_fixes(&plan).expect("track"),
            generate_fixes(&plan).expect("track")
        );
    }

    #[test]
    fn a_different_start_time_generates_a_different_route() {
        let a = generate_fixes(&plan(8000.0, 3360, START_MILLIS)).expect("track");
        let b = generate_fixes(&plan(8000.0, 3360, START_MILLIS + 1000)).expect("track");
        assert_eq!(a.len(), b.len());
        let moved = a
            .iter()
            .zip(&b)
            .filter(|(x, y)| x.lat != y.lat || x.lng != y.lng)
            .count();
        assert!(
            moved > a.len() / 2,
            "only {moved} of {} fixes moved",
            a.len()
        );
    }

    #[test]
    fn the_pace_is_not_constant() {
        let fixes = generate_fixes(&plan(8000.0, 3360, START_MILLIS)).expect("track");
        let hops: Vec<f64> = fixes
            .windows(2)
            .map(|w| distance_between(&w[0], &w[1]))
            .collect();
        let mean = hops.iter().sum::<f64>() / hops.len() as f64;
        let spread = hops.iter().fold(0.0f64, |acc, h| acc.max((h - mean).abs()));
        assert!(
            spread > mean * 0.05,
            "hop spread {spread:.2} m around {mean:.2} m"
        );
        assert!(fixes[1..]
            .iter()
            .all(|f| f.loc_type != LOCATION_TYPE_GPS || f.speed > 0.0));
        assert!(fixes[1..].iter().any(|f| f.speed > 0.0));
    }

    #[test]
    fn the_altitude_walks() {
        let fixes = generate_fixes(&plan(8000.0, 3360, START_MILLIS)).expect("track");
        let altitudes: Vec<f64> = fixes.iter().map(|f| f.alt).collect();
        let lowest = altitudes.iter().copied().fold(f64::MAX, f64::min);
        let highest = altitudes.iter().copied().fold(f64::MIN, f64::max);
        // The campus shelf: wide enough for the walk's swings, tight enough to catch a runaway.
        assert!(
            lowest > 4.0 && highest < 32.0,
            "altitude {lowest}..{highest}"
        );
        // The walk carries most of the relief, so the sequence is neither flat nor the two-tone
        // sine the swell-and-ripple shape drew.
        let mean = altitudes.iter().sum::<f64>() / altitudes.len() as f64;
        let variance = altitudes
            .iter()
            .map(|a| (a - mean) * (a - mean))
            .sum::<f64>()
            / altitudes.len() as f64;
        assert!(variance > 2.0, "altitude variance {variance:.2}");
        // One fix is five seconds of barometer: it moves a little, never in a jump.
        let deltas: Vec<f64> = altitudes.windows(2).map(|w| (w[1] - w[0]).abs()).collect();
        let mean_delta = deltas.iter().sum::<f64>() / deltas.len() as f64;
        let biggest = deltas.iter().fold(0.0f64, |acc, d| acc.max(*d));
        assert!(
            (0.2..1.5).contains(&mean_delta),
            "mean altitude step {mean_delta:.2} m"
        );
        assert!(biggest < 3.0, "biggest altitude step {biggest:.2} m");
        let distinct = altitudes
            .iter()
            .map(|a| (a * 10.0) as i64)
            .collect::<std::collections::HashSet<_>>();
        assert!(distinct.len() > 20, "{} distinct altitudes", distinct.len());
    }

    #[test]
    fn a_fix_lands_in_the_satellite_and_accuracy_bands() {
        let fixes = generate_fixes(&plan(8000.0, 3360, START_MILLIS)).expect("track");
        assert_eq!(fixes[0].sats, START_SATELLITES);
        assert!((fixes[0].acc - START_ACCURACY_METERS).abs() < f64::EPSILON);
        for fix in &fixes[1..] {
            assert!(
                (RADIUS_FLOOR_METERS - f64::EPSILON..=ACCURACY_MAX_METERS).contains(&fix.acc)
                    || (ACCURACY_LONG_TAIL_MIN_METERS..=ACCURACY_LONG_TAIL_MAX_METERS)
                        .contains(&fix.acc)
                    || fix.row_type == TYPE_REJECTED,
                "radius {}",
                fix.acc
            );
            // 网络补点的 `count` 是 0（接收机没看到卫星）；被拒的 GPS 定点只有 2..12 颗；
            // 其余 GPS 行落在 6..82 的区间里。
            if fix.loc_type == LOCATION_TYPE_GPS {
                if fix.row_type == TYPE_REJECTED {
                    assert!(
                        (WEAK_FIX_SATELLITES_MIN..=REJECTED_GPS_SATELLITES_MAX).contains(&fix.sats),
                        "{}",
                        fix.sats
                    );
                } else {
                    assert!(
                        (SATELLITES_MIN..=SATELLITES_MAX).contains(&fix.sats),
                        "{}",
                        fix.sats
                    );
                }
            } else {
                assert_eq!(fix.sats, 0);
            }
        }
        let floor = fixes[1..]
            .iter()
            .filter(|f| f.acc == RADIUS_FLOOR_METERS)
            .count();
        assert!(floor > fixes.len() / 3, "only {floor} fixes at the floor");
        // `bdG` is graded on every GPS fix above four satellites; 0 only appears on the weak
        // rejected fixes the shape pass writes.
        assert!(fixes[1..].iter().any(|f| f.gps_status == BDG_NO_GRADE));
        assert!(fixes[1..].iter().all(|f| f.gps_status != 2));
    }

    /// 上传行靠的是这批列值：每条轨迹都得有 type 3 的一段、被拒行、type 2 的零星行，`state` 只
    /// 向前走，`stepDistance` 要么整场 0、要么从某行起锁成同一个非零值。
    #[test]
    fn the_official_row_shape_is_on_every_track() {
        for (distance, duration) in [(8000.0, 3360), (2000.0, 900), (4300.0, 1800)] {
            let fixes = generate_fixes(&plan(distance, duration, START_MILLIS)).expect("track");
            let interior = &fixes[1..fixes.len() - 1];

            // `type = 3`：连续的段，至少一行，占比是 4.7%（段取整后向上到 1 行）。
            let three: Vec<usize> = interior
                .iter()
                .enumerate()
                .filter(|(_, f)| f.row_type == TYPE_OUT_OF_FENCE)
                .map(|(i, _)| i)
                .collect();
            assert!(!three.is_empty(), "distance {distance}: no type 3 row");
            let contiguous = three.windows(2).all(|w| w[1] == w[0] + 1);
            assert!(contiguous, "type 3 rows are not one span: {three:?}");

            let rejected: Vec<&TrackFix> = fixes
                .iter()
                .filter(|f| f.row_type == TYPE_REJECTED)
                .collect();
            assert!(!rejected.is_empty(), "distance {distance}: no rejected row");
            for (index, fix) in fixes.iter().enumerate() {
                if fix.row_type != TYPE_REJECTED {
                    continue;
                }
                if fix.loc_type == LOCATION_TYPE_GPS {
                    assert!((18.0..=36.0).contains(&fix.acc), "radius {}", fix.acc);
                    assert!(
                        (WEAK_FIX_SATELLITES_MIN..=REJECTED_GPS_SATELLITES_MAX).contains(&fix.sats),
                        "count {}",
                        fix.sats
                    );
                    assert_eq!(
                        fix.gps_status,
                        if fix.sats < WEAK_FIX_SATELLITES {
                            BDG_NO_GRADE
                        } else {
                            GPS_ACCURACY_GOOD
                        }
                    );
                } else {
                    assert!([LOCATION_TYPE_NETWORK, LOCATION_TYPE_OFFLINE].contains(&fix.loc_type));
                    assert_eq!(fix.acc, NETWORK_RADIUS_METERS);
                    assert_eq!(fix.sats, 0);
                    assert_eq!(fix.gps_status, BDG_UNKNOWN);
                    // 网络补点不报速度，坐标钉在上一个点上：里程不涨，总距离跟着冻结。
                    assert_eq!(fix.speed, 0.0);
                    // 网络补点的坐标钉在上一个点上：里程不涨，总距离跟着冻结。
                    assert_eq!(fix.lat, fixes[index - 1].lat);
                    assert_eq!(fix.lng, fixes[index - 1].lng);
                }
            }

            assert!(
                fixes.iter().any(|f| f.row_type == TYPE_TWO),
                "distance {distance}: no type 2 row"
            );

            let states: Vec<i64> = fixes.iter().map(|f| f.row_state).collect();
            assert!(states
                .iter()
                .all(|s| [ROW_STATE_ON, ROW_STATE_OFF, ROW_STATE_UNLOCKED].contains(s)));
            assert!(
                states.windows(2).all(|w| w[0] <= w[1]),
                "screen state went backwards: {states:?}"
            );

            let distances: Vec<f64> = fixes.iter().map(|f| f.step_distance).collect();
            let first_set = distances.iter().position(|d| *d != 0.0);
            match first_set {
                None => {}
                Some(from) => {
                    let value = distances[from];
                    assert!(
                        distances[from..].iter().all(|d| *d == value),
                        "stepDistance did not latch: {value} from row {from}"
                    );
                    assert!(from >= 2, "stepDistance latched on row {from}");
                }
            }
        }
    }

    #[test]
    fn pace_autocorrelation_decays_like_a_runner_not_a_metronome() {
        // A real pace trace is autocorrelated: the next 20 s looks like the last, but the shape
        // two minutes later is not periodic. The sinusoid version failed this on lag 40+ (the
        // correlation came back up instead of decaying to zero).
        let fixes = generate_fixes(&plan(8000.0, 3360, START_MILLIS)).expect("track");
        // 被拒行不进配速序列：网络补点的坐标钉在上一个点上，那一跳是 0，量到的是接收机的补点
        // 行为，不是跑步的节奏。真机配速也只看被接受的点。
        let accepted: Vec<&TrackFix> = fixes
            .iter()
            .filter(|f| f.row_type != TYPE_REJECTED)
            .collect();
        let hops: Vec<f64> = accepted
            .windows(2)
            .map(|w| distance_between(w[0], w[1]))
            .collect();
        let n = hops.len();
        let mean = hops.iter().sum::<f64>() / n as f64;
        let var = hops.iter().map(|h| (h - mean).powi(2)).sum::<f64>() / n as f64;
        let corr = |lag: usize| -> f64 {
            hops.iter()
                .take(n - lag)
                .enumerate()
                .map(|(i, h)| (h - mean) * (hops[i + lag] - mean))
                .sum::<f64>()
                / ((n - lag) as f64 * var)
        };
        let c1 = corr(1);
        let c12 = corr(12);
        let c120 = corr(120);
        // 5 s samples: lag 1 ≈ same effort, lag 12 ≈ a minute later, lag 120 ≈ ten minutes on.
        // 5 s samples: lag 1 is the next fix (GPS noise caps it at ~0.4), lag 12 is a minute
        // later, lag 120 is ten minutes on.
        assert!(c1 > 0.2, "lag-1 pace correlation {c1:.2} too low");
        assert!(c1 > c12, "correlation did not decay: {c1:.2} -> {c12:.2}");
        assert!(
            c120.abs() < 0.5,
            "ten-minute correlation {c120:.2} still periodic"
        );
    }

    #[test]
    fn the_pace_has_fast_and_slow_legs_not_just_jitter() {
        // The user asked for "一段时间 7 分配，也有可能一段时间 9 分配": the pace must hold
        // bands, not wobble around one value. This test asserts the raw hop factors themselves
        // carry fast and slow legs: at least one contiguous 12-fix stretch below 0.90×mean and
        // one above 1.10×mean. A jitter-only model cannot produce 12 consecutive off-centre
        // hops; a band model can.
        let fixes = generate_fixes(&plan(8000.0, 3360, START_MILLIS)).expect("track");
        let hops: Vec<f64> = fixes
            .windows(2)
            .map(|w| distance_between(&w[0], &w[1]))
            .collect();
        let mean = hops.iter().sum::<f64>() / hops.len() as f64;
        let fast = hops.iter().map(|h| *h < mean * 0.90).collect::<Vec<_>>();
        let slow = hops.iter().map(|h| *h > mean * 1.10).collect::<Vec<_>>();
        let longest_run = |mask: &[bool]| -> usize {
            let mut best = 0;
            let mut run = 0;
            for &b in mask {
                run = if b { run + 1 } else { 0 };
                best = best.max(run);
            }
            best
        };
        let fast_stretch = longest_run(&fast);
        let slow_stretch = longest_run(&slow);
        assert!(
            fast_stretch >= 12,
            "no 60 s fast stretch (longest {fast_stretch} fixes ≈ {} s)",
            fast_stretch * 5
        );
        assert!(
            slow_stretch >= 12,
            "no 60 s slow stretch (longest {slow_stretch} fixes ≈ {} s)",
            slow_stretch * 5
        );
    }

    #[test]
    fn a_waypoint_moves_the_route_and_keeps_the_invariants() {
        let mut with = plan(8000.0, 3360, START_MILLIS);
        with.path_waypoints = vec![at(0.0, 0.0), at(90.0, 0.0)];
        let free = generate_fixes(&plan(8000.0, 3360, START_MILLIS)).expect("track");
        let fixes = generate_fixes(&with).expect("track");
        assert_eq!(fixes.len(), free.len());
        let moved = fixes
            .iter()
            .zip(&free)
            .filter(|(x, y)| x.lat != y.lat)
            .count();
        assert!(
            moved > fixes.len() / 2,
            "only {moved} of {} fixes moved",
            fixes.len()
        );
        let ring = as_points(&with.polygon);
        assert!(fixes.iter().all(|f| ring_contains(
            &ring,
            &Pt {
                lat: f.lat,
                lon: f.lng
            }
        )));
        assert!((path_length(&fixes) - recorded_target(&with)).abs() <= 16.0);
        for (lat, lon) in checkpoints() {
            let checkpoint = Pt { lat, lon };
            let nearest = fixes
                .iter()
                .map(|f| {
                    distance_meters(
                        &checkpoint,
                        &Pt {
                            lat: f.lat,
                            lon: f.lng,
                        },
                    )
                })
                .fold(f64::MAX, f64::min);
            assert!(
                nearest < CHECKPOINT_RADIUS_METERS,
                "checkpoint {nearest:.1} m away"
            );
        }
    }

    #[test]
    fn the_bridge_json_has_the_eight_fields() {
        let input = serde_json::json!({
            "distanceMeters": 8000,
            "durationSeconds": 3360,
            "startMillis": START_MILLIS,
            "checkpoints": checkpoints(),
            "polygon": ring(),
            "pathWaypoints": [],
        })
        .to_string();
        let out = generate_json(&input);
        let v: serde_json::Value = serde_json::from_str(&out).expect("json");
        let samples = v["samples"].as_array().expect("samples");
        assert_eq!(samples.len(), 673);
        let first = &samples[0];
        assert_eq!(first["type"], serde_json::json!(5));
        assert_eq!(first["t"], serde_json::json!(START_MILLIS));
        assert!(first["lat"].is_f64() && first["lng"].is_f64());
        assert!(first["alt"].is_f64() && first["acc"].is_f64());
        assert!(first["speed"].is_f64() && first["sats"].is_i64());
        // 上传行要的四列也得过来，否则 Kotlin 的 `parseTrackSamples` 只能给缺省值，包体就又回到
        // 「全是 0 型行、locType 恒 1」的老形态。
        assert_eq!(first["bdG"], serde_json::json!(GPS_ACCURACY_GOOD));
        assert_eq!(first["locType"], serde_json::json!(LOCATION_TYPE_GPS));
        assert_eq!(first["rowState"], serde_json::json!(ROW_STATE_ON));
        assert!(first["stepDistance"].is_f64());
        assert_eq!(samples.last().expect("last")["type"], serde_json::json!(6));
        assert_eq!(
            samples.last().expect("last")["t"],
            serde_json::json!(START_MILLIS + 672 * 5000)
        );
    }

    #[test]
    fn the_legacy_exit_keeps_the_all_loc_row_shape() {
        let input = serde_json::json!({
            "distanceMeters": 2000,
            "durationSeconds": 900,
            "startMillis": START_MILLIS,
            "checkpoints": checkpoints(),
            "polygon": ring(),
            "pathWaypoints": [],
        })
        .to_string();
        let out = legacy_json(&input);
        let v: serde_json::Value = serde_json::from_str(&out).expect("json");
        let rows = v["samples"].as_array().expect("samples");
        assert_eq!(rows.len(), 181);
        assert_eq!(rows[0]["type"], serde_json::json!(5));
        assert_eq!(rows[0]["lat"], serde_json::json!(-1.0));
        assert!(rows[0]["gLat"].is_f64());
        assert_eq!(rows[0]["locType"], serde_json::json!(LOCATION_TYPE_GPS));
        assert_eq!(rows[0]["count"], serde_json::json!(START_SATELLITES));
        assert_eq!(rows[0]["coorType"], serde_json::json!("gcj02"));
        assert_eq!(
            rows.last().expect("last")["totalTime"],
            serde_json::json!(900)
        );
        let total = rows.last().expect("last")["totalDis"]
            .as_f64()
            .expect("totalDis");
        let target = recorded_target(&plan(2000.0, 900, START_MILLIS));
        assert!(
            (total - target).abs() <= 0.01,
            "totalDis {total}, target {target}"
        );
        assert!(
            (total - 2000.0).abs() <= RECORDED_LENGTH_SPREAD_METERS,
            "totalDis {total}"
        );
    }

    #[test]
    fn an_under_gate_plan_is_rejected() {
        let short = plan(50.0, 900, START_MILLIS);
        assert!(generate_fixes(&short)
            .unwrap_err()
            .contains("completion gate"));
        let brief = plan(2000.0, 20, START_MILLIS);
        assert!(generate_fixes(&brief)
            .unwrap_err()
            .contains("completion gate"));
        let mut unfenced = plan(2000.0, 900, START_MILLIS);
        unfenced.polygon.clear();
        assert!(generate_fixes(&unfenced).unwrap_err().contains("polygon"));
        assert!(generate_json("not json").contains("error"));
    }
}
