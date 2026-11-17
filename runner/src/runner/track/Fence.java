package runner.track;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * One run-area ring from `GET api/v1/getGeoFenceForRun`.
 *
 * Live shape (captured 2026-10-30, `analysis/api/probe-out/20261030-055551/08-p9-geofence-run`):
 *
 * ```
 * {"updateTime": 1733276813000,
 *  "geoFences": [{"id": 1421, "name": "...",
 *                 "points": [{"lon": 113.42, "lat": 22.48, "glon": 113.41, "glat": 22.47,
 *                             "pointsNumber": 1}, ...]}]}
 * ```
 *
 * `glon/glat` is GCJ-02, `lon/lat` is the bare pair the server sent (BD-09 magnitude). The track is
 * generated in GCJ-02 and posted back with both pairs, exactly as `RunGeoFences.json` writes them.
 */
public final class Fence {
    public final int id;
    public final String name;
    /** Ring vertices in GCJ-02, first vertex not repeated at the end. */
    public final List<GeoPoint> boundary;
    /** The server's own BD-09 pair per vertex, or null when the ring arrived GCJ-only. */
    public final List<GeoPoint> bareBoundary;

    /** Metres per degree of latitude; the local metre frame uses the same value on both axes. */
    private static final double METERS_PER_DEGREE = 111320.0;

    public Fence(int id, String name, List<GeoPoint> boundary, List<GeoPoint> bareBoundary) {
        this.id = id;
        this.name = name;
        this.boundary = boundary;
        this.bareBoundary = bareBoundary;
    }

    /** Reads `data` of the fence envelope; rings with fewer than three vertices are dropped. */
    public static List<Fence> parse(JSONObject data) {
        JSONArray array = data == null ? null : data.getJSONArray("geoFences");
        if (array == null) {
            throw new IllegalStateException("fence response has no geoFences array");
        }
        List<Fence> fences = new ArrayList<>();
        for (int i = 0; i < array.size(); i++) {
            JSONObject obj = array.getJSONObject(i);
            JSONArray points = obj.getJSONArray("points");
            if (points == null || points.size() < 3) {
                continue;
            }
            List<GeoPoint> gcj = new ArrayList<>(points.size());
            List<GeoPoint> bare = new ArrayList<>(points.size());
            boolean anyBare = false;
            for (int p = 0; p < points.size(); p++) {
                JSONObject vertex = points.getJSONObject(p);
                gcj.add(new GeoPoint(
                        vertex.getDoubleValue("glat"),
                        vertex.getDoubleValue("glon"),
                        GeoPoint.Datum.GCJ02));
                if (vertex.containsKey("lat") && vertex.containsKey("lon")) {
                    bare.add(new GeoPoint(
                            vertex.getDoubleValue("lat"),
                            vertex.getDoubleValue("lon"),
                            GeoPoint.Datum.BD09));
                    anyBare = true;
                } else {
                    bare.add(null);
                }
            }
            // A ring that repeats its first vertex at the end is accepted by the official parser,
            // which then drops the duplicate before handing the ring on.
            if (gcj.size() > 1 && sameVertex(gcj.get(0), gcj.get(gcj.size() - 1))) {
                gcj.remove(gcj.size() - 1);
                bare.remove(bare.size() - 1);
            }
            if (gcj.size() < 3) {
                continue;
            }
            fences.add(new Fence(obj.getIntValue("id"), obj.getString("name"), gcj, anyBare ? bare : null));
        }
        return fences;
    }

    private static boolean sameVertex(GeoPoint a, GeoPoint b) {
        return Math.abs(a.latitude - b.latitude) < 1e-9 && Math.abs(a.longitude - b.longitude) < 1e-9;
    }

    /**
     * `SportRecord.geoFencesJson`, the blob `save/record` posts back: Gson's field order for
     * `List<GeoFencesBean>`, i.e. `distance, id, name, points[{glat, glng, lat, lng}]`.
     *
     * A vertex that arrived with both datums is written with the server's own numbers; the
     * GCJ-02 to BD-09 conversion only fills the gap for a ring received GCJ-only.
     */
    public static String geoFencesJson(List<Fence> fences) {
        if (fences.isEmpty()) {
            return "";
        }
        JSONArray out = new JSONArray();
        for (Fence fence : fences) {
            JSONArray points = new JSONArray();
            for (int i = 0; i < fence.boundary.size(); i++) {
                GeoPoint gcj = fence.boundary.get(i);
                GeoPoint bare = fence.bareBoundary == null ? null : fence.bareBoundary.get(i);
                if (bare == null || bare.datum != GeoPoint.Datum.BD09) {
                    bare = GeoPoint.gcj02ToBd09(gcj);
                }
                JSONObject vertex = new JSONObject(true);
                vertex.put("glat", gcj.latitude);
                vertex.put("glng", gcj.longitude);
                vertex.put("lat", bare.latitude);
                vertex.put("lng", bare.longitude);
                points.add(vertex);
            }
            JSONObject ring = new JSONObject(true);
            // `GeoFencesBean.distance` is only read to sort and is never set by the official client.
            ring.put("distance", 0.0);
            ring.put("id", fence.id);
            ring.put("name", fence.name);
            ring.put("points", points);
            out.add(ring);
        }
        return out.toJSONString();
    }

    /** Perimeter length in metres. */
    public double perimeterMeters() {
        double total = 0;
        for (int i = 0; i < boundary.size(); i++) {
            total += GeoPoint.distanceMeters(boundary.get(i), boundary.get((i + 1) % boundary.size()));
        }
        return total;
    }

    public GeoPoint centroid() {
        double lat = 0;
        double lon = 0;
        for (GeoPoint point : boundary) {
            lat += point.latitude;
            lon += point.longitude;
        }
        return new GeoPoint(lat / boundary.size(), lon / boundary.size(), GeoPoint.Datum.GCJ02);
    }

    /**
     * The ring offset inward by [meters]: every edge is shifted along its inward normal and adjacent
     * offset lines are intersected, which is the construction that stays inside a concave outline.
     * A homothety about the centroid does not: at a concave vertex the scaled vertex lands outside
     * the original ring, and a track that crosses the fence is what the server rejects.
     *
     * The construction runs in a local metre frame, so the offset is a plain 2-D problem. A miter
     * longer than the ring is wide can still land outside; those vertices are pulled toward the
     * centroid until they are inside.
     */
    public List<GeoPoint> inset(double meters) {
        if (meters <= 0) {
            return new ArrayList<>(boundary);
        }
        GeoPoint origin = centroid();
        double lonScale = Math.cos(Math.toRadians(origin.latitude)) * METERS_PER_DEGREE;
        int n = boundary.size();
        double[][] local = new double[n][2];
        for (int i = 0; i < n; i++) {
            local[i][0] = (boundary.get(i).longitude - origin.longitude) * lonScale;
            local[i][1] = (boundary.get(i).latitude - origin.latitude) * METERS_PER_DEGREE;
        }
        double area2 = 0;
        for (int i = 0; i < n; i++) {
            double[] a = local[i];
            double[] b = local[(i + 1) % n];
            area2 += a[0] * b[1] - b[0] * a[1];
        }
        // Interior is left of every edge on a counter-clockwise ring, right of it on a clockwise one.
        double side = area2 >= 0 ? 1.0 : -1.0;
        double[][] anchor = new double[n][2];
        double[][] direction = new double[n][2];
        for (int i = 0; i < n; i++) {
            double[] a = local[i];
            double[] b = local[(i + 1) % n];
            double dx = b[0] - a[0];
            double dy = b[1] - a[1];
            double length = Math.hypot(dx, dy);
            if (length == 0) {
                anchor[i][0] = a[0];
                anchor[i][1] = a[1];
                direction[i][0] = 1;
                direction[i][1] = 0;
                continue;
            }
            double ux = dx / length;
            double uy = dy / length;
            direction[i][0] = ux;
            direction[i][1] = uy;
            anchor[i][0] = a[0] + side * -uy * meters;
            anchor[i][1] = a[1] + side * ux * meters;
        }
        List<GeoPoint> out = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            int previous = (i + n - 1) % n;
            double[] corner = intersect(anchor[previous], direction[previous], anchor[i], direction[i]);
            if (corner == null) {
                corner = anchor[i];
            }
            out.add(new GeoPoint(
                    origin.latitude + corner[1] / METERS_PER_DEGREE,
                    origin.longitude + corner[0] / lonScale,
                    GeoPoint.Datum.GCJ02));
        }
        for (int i = 0; i < n; i++) {
            GeoPoint vertex = out.get(i);
            for (int attempt = 0; attempt < 6 && !contains(vertex); attempt++) {
                vertex = GeoPoint.lerp(vertex, origin, 0.5);
            }
            out.set(i, vertex);
        }
        return out;
    }

    /** Intersection of the lines `p1 + t*d1` and `p2 + s*d2`, or null when they are parallel. */
    private static double[] intersect(double[] p1, double[] d1, double[] p2, double[] d2) {
        double denominator = d1[0] * d2[1] - d1[1] * d2[0];
        if (Math.abs(denominator) < 1e-9) {
            return null;
        }
        double t = ((p2[0] - p1[0]) * d2[1] - (p2[1] - p1[1]) * d2[0]) / denominator;
        return new double[] {p1[0] + t * d1[0], p1[1] + t * d1[1]};
    }

    /** Ray casting on the lat/lon plane; adequate at campus scale. */
    public boolean contains(GeoPoint point) {
        boolean inside = false;
        for (int i = 0, j = boundary.size() - 1; i < boundary.size(); j = i++) {
            GeoPoint a = boundary.get(i);
            GeoPoint b = boundary.get(j);
            boolean straddles = (a.latitude > point.latitude) != (b.latitude > point.latitude);
            if (straddles) {
                double x = (b.longitude - a.longitude) * (point.latitude - a.latitude)
                        / (b.latitude - a.latitude) + a.longitude;
                if (point.longitude < x) {
                    inside = !inside;
                }
            }
        }
        return inside;
    }
}
