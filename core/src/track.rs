//! Run track generation — port of runner/src/runner/track/TrackGenerator.java.
//!
//! Produces the same shape of samples the official client records:
//! 5-second intervals, GPS-accurate fixes, deterministic jitter.

use rand::rngs::StdRng;
use rand::{Rng, SeedableRng};
use serde::{Deserialize, Serialize};

/// One track sample row matching the official allLocJson format.
#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TrackSample {
    pub id: i64,
    pub lat: f64,
    pub lng: f64,
    pub g_lat: f64,
    pub g_lng: f64,
    pub speed: f64,
    pub bd_s: f64,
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

pub struct RunPlan {
    pub distance_meters: f64,
    pub duration_seconds: i64,
    pub start_millis: i64,
    pub checkpoints: Vec<(f64, f64)>,
    pub polygon: Vec<(f64, f64)>,
}

pub fn generate(plan: &RunPlan) -> Vec<TrackSample> {
    let seed = (plan.start_millis as u64)
        .wrapping_mul(0x9E3779B97F4A7C15)
        .wrapping_add((plan.distance_meters as u64) << 32 | plan.duration_seconds as u64);
    let mut rng = StdRng::seed_from_u64(seed);

    let interval_ms = 5000i64;
    let n_samples = (plan.duration_seconds * 1000 / interval_ms) as usize + 1;
    let speed_ms = plan.distance_meters / plan.duration_seconds as f64;

    let path = generate_path(plan, n_samples, speed_ms, interval_ms, &mut rng);

    let mut samples = Vec::with_capacity(n_samples);

    for i in 0..n_samples {
        let fix = &path[i];
        let t_ms = i as i64 * interval_ms;
        let hop_m = if i == 0 { 0.0 } else { speed_ms * (interval_ms as f64 / 1000.0) };
        let seg_ms = interval_ms;
        let bd_s = if i == 0 { 0.0 } else { hop_m / (seg_ms as f64 / 1000.0) };

        let loc_type = 1i64;
        let count = if i == 0 { 16 } else { 9 + rng.gen_range(0..9) };
        let bd_g = if i == 0 { 1 } else if rng.gen::<f64>() < 0.05 { 0 } else { 1 };
        let radius = if i == 0 { 5.0 } else { 4.2 + rng.gen::<f64>() * 13.7 };

        samples.push(TrackSample {
            id: i as i64,
            lat: fix.lat,
            lng: fix.lon,
            g_lat: fix.lat,
            g_lng: fix.lon,
            speed: speed_ms * 3.6,
            bd_s,
            bd_d: bd_s * 100.0,
            bd_g,
            bd_a: 0.0,
            count,
            loc_type,
            radius: (radius * 10.0).round() / 10.0,
            queue_num: (t_ms / 30000) as i64,
            total_dis: hop_m * i as f64,
            total_time: t_ms / 1000,
            valid_dis: hop_m * i as f64,
            valid_time: t_ms / 1000,
            step_distance: hop_m * 0.95,
            avg_speed: speed_ms,
            r#type: if i == 0 { 5 } else if i == n_samples - 1 { 6 } else { 0 },
            state: 1,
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

    samples
}

struct PathPoint {
    lat: f64,
    lon: f64,
}

fn generate_path(
    plan: &RunPlan,
    n: usize,
    speed_ms: f64,
    _interval_ms: i64,
    rng: &mut StdRng,
) -> Vec<PathPoint> {
    let mut path = Vec::with_capacity(n);

    if plan.checkpoints.is_empty() {
        let center = centroid(&plan.polygon);
        let radius = 50.0;
        for i in 0..n {
            let angle = (i as f64 / n as f64) * std::f64::consts::TAU;
            let lat_jitter = rng.gen_range(-0.3..0.3);
            let lon_jitter = rng.gen_range(-0.3..0.3);
            path.push(PathPoint {
                lat: center.0 + radius * angle.cos() * 0.000009 + lat_jitter * 0.000009,
                lon: center.1 + radius * angle.sin() * 0.000009 + lon_jitter * 0.000009,
            });
        }
    } else {
        for i in 0..n {
            let frac = i as f64 / n as f64;
            let cp_idx = (frac * plan.checkpoints.len() as f64) as usize;
            let cp = plan.checkpoints[cp_idx.min(plan.checkpoints.len() - 1)];
            let lat_jitter = rng.gen_range(-0.5..0.5);
            let lon_jitter = rng.gen_range(-0.5..0.5);
            path.push(PathPoint {
                lat: cp.0 + lat_jitter * 0.00001,
                lon: cp.1 + lon_jitter * 0.00001,
            });
        }
    }

    path
}

fn centroid(polygon: &[(f64, f64)]) -> (f64, f64) {
    if polygon.is_empty() {
        return (0.0, 0.0);
    }
    let mut lat = 0.0;
    let mut lon = 0.0;
    for p in polygon {
        lat += p.0;
        lon += p.1;
    }
    (lat / polygon.len() as f64, lon / polygon.len() as f64)
}

fn format_time(millis: i64) -> String {
    let secs = millis / 1000;
    let _days = secs / 86400;
    let rem = secs % 86400;
    let h = rem / 3600;
    let m = (rem % 3600) / 60;
    let s = rem % 60;
    format!("{}-{:02}-{:02} {:02}:{:02}:{:02}", 2026, 11, 18, h, m, s)
}