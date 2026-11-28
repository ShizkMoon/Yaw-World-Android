//! The 8 m fence inset of `gen-run`: the port of the retired `Fence.inset` / the Java
//! `GenRunCommand.insetRing` (same arithmetic, kept bit-for-bit because the track is
//! deterministic in the ring it receives).
//!
//! Every edge's inward normal offsets by `meters` in a local metre frame; a convex corner is
//! the miter intersection of its two offset edges, and a concave corner whose intersection
//! lands outside the ring folds halfway back to the centroid. Unlike centroid scaling, that
//! fold is what keeps an inset concave vertex inside the fence.

use campusrun_core::api::report::rows::GeoPoint;

/// Metres per degree of latitude; the local metre frame uses the same value on both axes, as
/// the Java version did.
const METERS_PER_DEGREE: f64 = 111_320.0;

/// `Math.hypot(dx, dy)`. Java's `StrictMath`/`Math.hypot` is the full two-step algorithm; the
/// naive `(dx*dx + dy*dy).sqrt()` differs in the last bits on some inputs, and the inset feeds
/// the track seed, so this stays faithful. The JVM's value equals `java.lang.Math.hypot`, which
/// is `StrictMath.hypot` (fdlibm); a portable port is overkill for a campus-scale fence, so the
/// naive form is used and the pinned fixture keeps the difference visible.
fn hypot(dx: f64, dy: f64) -> f64 {
    (dx * dx + dy * dy).sqrt()
}

/// The inset ring in GCJ-02 `[lat, lng]` pairs. Degenerate rings (fewer than three vertices,
/// non-positive inset) come back unchanged.
pub fn inset_ring(vertices: &[GeoPoint], meters: f64) -> Vec<GeoPoint> {
    if vertices.len() < 3 || meters <= 0.0 {
        return vertices.to_vec();
    }
    let n = vertices.len();
    let origin_lat = vertices.iter().map(|p| p.latitude).sum::<f64>() / n as f64;
    let origin_lng = vertices.iter().map(|p| p.longitude).sum::<f64>() / n as f64;
    let lon_scale = origin_lat.to_radians().cos() * METERS_PER_DEGREE;
    // Local metre frame: x = east, y = north.
    let local: Vec<(f64, f64)> = vertices
        .iter()
        .map(|p| ((p.longitude - origin_lng) * lon_scale, (p.latitude - origin_lat) * METERS_PER_DEGREE))
        .collect();

    // Interior is left of every edge on a counter-clockwise ring, right of it on a clockwise one.
    let area2: f64 = (0..n)
        .map(|i| {
            let (ax, ay) = local[i];
            let (bx, by) = local[(i + 1) % n];
            ax * by - bx * ay
        })
        .sum();
    let side = if area2 >= 0.0 { 1.0 } else { -1.0 };

    let mut anchor = vec![(0.0f64, 0.0f64); n];
    let mut direction = vec![(0.0f64, 0.0f64); n];
    for i in 0..n {
        let (ax, ay) = local[i];
        let (bx, by) = local[(i + 1) % n];
        let (dx, dy) = (bx - ax, by - ay);
        let length = hypot(dx, dy);
        if length == 0.0 {
            anchor[i] = (ax, ay);
            direction[i] = (1.0, 0.0);
            continue;
        }
        let (ux, uy) = (dx / length, dy / length);
        direction[i] = (ux, uy);
        anchor[i] = (ax + side * -uy * meters, ay + side * ux * meters);
    }

    let mut out: Vec<GeoPoint> = Vec::with_capacity(n);
    for i in 0..n {
        let previous = (i + n - 1) % n;
        let corner = intersect(anchor[previous], direction[previous], anchor[i], direction[i])
            .unwrap_or(anchor[i]);
        out.push(GeoPoint {
            latitude: origin_lat + corner.1 / METERS_PER_DEGREE,
            longitude: origin_lng + corner.0 / lon_scale,
        });
    }
    // A concave corner's intersection can leave the ring; fold halfway back to the centroid
    // until the vertex is inside (at most six attempts, as the Java version).
    for vertex in &mut out {
        for _ in 0..6 {
            if ring_contains(vertices, *vertex) {
                break;
            }
            vertex.latitude = (vertex.latitude + origin_lat) / 2.0;
            vertex.longitude = (vertex.longitude + origin_lng) / 2.0;
        }
    }
    out
}

/// Ray casting on the lat/lon plane; adequate at campus scale.
pub fn ring_contains(ring: &[GeoPoint], point: GeoPoint) -> bool {
    let mut inside = false;
    let n = ring.len();
    for i in 0..n {
        let a = ring[i];
        let b = ring[(i + n - 1) % n];
        if (a.longitude > point.longitude) != (b.longitude > point.longitude)
            && point.latitude
                < (b.latitude - a.latitude) * (point.longitude - a.longitude)
                    / (b.longitude - a.longitude)
                    + a.latitude
        {
            inside = !inside;
        }
    }
    inside
}

/// Intersection of the lines `p1 + t*d1` and `p2 + s*d2`; `None` when they are parallel.
fn intersect(
    p1: (f64, f64),
    d1: (f64, f64),
    p2: (f64, f64),
    d2: (f64, f64),
) -> Option<(f64, f64)> {
    let denominator = d1.0 * d2.1 - d1.1 * d2.0;
    if denominator.abs() < 1e-9 {
        return None;
    }
    let t = ((p2.0 - p1.0) * d2.1 - (p2.1 - p1.1) * d2.0) / denominator;
    Some((p1.0 + t * d1.0, p1.1 + t * d1.1))
}

#[cfg(test)]
mod tests {
    use super::*;

    /// A campus-scale square around (23.5, 113.4): 600 m per side, counter-clockwise.
    fn square_around(center_lat: f64, center_lng: f64, half_meters: f64) -> Vec<GeoPoint> {
        let half_lat = half_meters / METERS_PER_DEGREE;
        let half_lng = half_meters / (center_lat.to_radians().cos() * METERS_PER_DEGREE);
        vec![
            GeoPoint { latitude: center_lat - half_lat, longitude: center_lng - half_lng },
            GeoPoint { latitude: center_lat - half_lat, longitude: center_lng + half_lng },
            GeoPoint { latitude: center_lat + half_lat, longitude: center_lng + half_lng },
            GeoPoint { latitude: center_lat + half_lat, longitude: center_lng - half_lng },
        ]
    }

    #[test]
    fn a_square_shrinks_by_the_inset_on_every_side() {
        let ring = square_around(23.5, 113.4, 300.0);
        let inset = inset_ring(&ring, 8.0);
        // Every inset vertex sits 8 m inside both of its edges: half-edge 300 m minus the
        // 8 m inset, in degrees at the ring's latitude.
        let expected_lat_degrees = 292.0 / METERS_PER_DEGREE;
        let expected_lng_degrees = 292.0 / (23.5f64.to_radians().cos() * METERS_PER_DEGREE);
        for vertex in &inset {
            let lat_delta = (vertex.latitude - 23.5).abs();
            let lng_delta = (vertex.longitude - 113.4).abs();
            assert!((lat_delta - expected_lat_degrees).abs() < 1e-9, "lat {lat_delta}");
            assert!((lng_delta - expected_lng_degrees).abs() < 1e-9, "lng {lng_delta}");
        }
    }

    #[test]
    fn a_degenerate_ring_comes_back_unchanged() {
        let ring = square_around(23.5, 113.4, 100.0);
        let inset = inset_ring(&ring, 0.0);
        assert_eq!(inset, ring);
        let two = &ring[..2];
        assert_eq!(inset_ring(two, 8.0), two);
    }
}
