#!/usr/bin/env python3
"""Regenerate `client/app/src/main/assets/campus-roads.json` from OpenStreetMap.

The client draws its own map, so its basemap is a bundled vector extract, not a tile service.
This script is the reproducible half: fetch -> transform -> clip -> write, no runtime network.

    ./tools/osm/campus-roads.py                                   # this project's campus box
    ./tools/osm/campus-roads.py --fence analysis/.../geofence.json # frame from a live fence reply
    ./tools/osm/campus-roads.py --bbox 22.466,113.408,22.482,113.421

**Any campus, not just this one.** `--fence` takes the raw body of `api/v1/getGeoFenceForRun`
and uses the ring's `glat/glon` bounds as the frame, so the map is generated for whatever campus
the account actually runs on. Without it the script falls back to the box below (广东药科大学中山
校区, where this client was developed).

Four details that matter:

* **Datum.** OSM is WGS-84; the fence, the checkpoints and the device fix are GCJ-02. Everything is
  converted here, once, so no transform runs on the draw path.
* **Clip.** Only geometry within `--margin` metres of the frame is kept, split into runs. Kept
  whole, a single OSM footpath into the hills stretches the frame by 1.5 km and shrinks the campus
  to a dot — that is what the first attempt looked like on device.
* **Areas, not just lines.** The extract carries what makes the map read as a campus: the campus
  polygon (`amenity=university`), buildings (`building=*`, incl. `amenity=hospital|restaurant|school`
  mapped as ways), water (`natural=water`), vegetation (`natural=wood|scrub|grass`,
  `leisure=park|garden|nature_reserve`, `landuse=grass|forest|meadow`), bare ground, off-limits land,
  and water lines (`waterway=stream|drain`, open polylines — culverts are skipped because they are
  underground). Without these the basemap is a scattering of streets.
* **Relations, not just ways.** Large polygons — the reservoir, the forest, the nature reserve around
  campus — are OSM multipolygons, and their rings are usually **several open ways** that only become
  a ring when stitched end to end. Reading `way` elements alone loses them silently (this campus's
  lake was missing for exactly that reason), so the fetch is Overpass with `out body geom` — the mode
  matters, `out tags geom` returns relations with `members: []` and the rings vanish — and the
  rings are stitched here. The inners (islands, courtyards) become holes.

Source data: © OpenStreetMap contributors, ODbL-1.0. Attribution ships in the JSON and in the
map's about line.
"""

from __future__ import annotations

import argparse
import datetime
import json
import math
import pathlib
import re
import urllib.parse
import urllib.request

# Same order as the client's `CampusBasemapBuilder.ENDPOINTS`, for the same reason. From mainland
# networks overpass-api.de fails its TLS handshake outright and kumi.systems answers 502, so the
# French mirror — which is configured for this kind of bulk extract — goes first.
OVERPASS = (
    "https://overpass.openstreetmap.fr/api/interpreter",
    "https://overpass-api.de/api/interpreter",
    "https://overpass.kumi.systems/api/interpreter",
)
USER_AGENT = "campus-run-client/1.0 (basemap extract)"
OUT = pathlib.Path(__file__).resolve().parents[2] / "client/app/src/main/assets/campus-roads.json"

# Fallback frame in GCJ-02: the live `getGeoFenceForRun` ring's bounds, rounded outwards to the
# hundredth of a degree (the ring itself spans 113.411974–113.417467 / 22.469805–22.479599).
# `--fence` replaces it with the ring the server is currently serving.
DEFAULT_BBOX = (22.466, 113.408, 22.482, 113.421)  # south,west,north,east

# Fallback frame for THIS campus: the same ring, NOT the padded fetch box. The margin exists so
# ways crossing the boundary keep their geometry; it must never widen the drawn extent or the
# campus shrinks to a smudge in a district-wide view.
DEFAULT_FRAME = (22.4698, 113.4119, 22.4796, 113.4175)

A = 6378245.0
EE = 0.00669342162296594323


def _transform_lat(x: float, y: float) -> float:
    r = -100.0 + 2.0 * x + 3.0 * y + 0.2 * y * y + 0.1 * x * y + 0.2 * math.sqrt(abs(x))
    r += (20.0 * math.sin(6.0 * x * math.pi) + 20.0 * math.sin(2.0 * x * math.pi)) * 2.0 / 3.0
    r += (20.0 * math.sin(y * math.pi) + 40.0 * math.sin(y / 3.0 * math.pi)) * 2.0 / 3.0
    r += (160.0 * math.sin(y / 12.0 * math.pi) + 320 * math.sin(y * math.pi / 30.0)) * 2.0 / 3.0
    return r


def _transform_lng(x: float, y: float) -> float:
    r = 300.0 + x + 2.0 * y + 0.1 * x * x + 0.1 * x * y + 0.1 * math.sqrt(abs(x))
    r += (20.0 * math.sin(6.0 * x * math.pi) + 20.0 * math.sin(2.0 * x * math.pi)) * 2.0 / 3.0
    r += (20.0 * math.sin(x * math.pi) + 40.0 * math.sin(x / 3.0 * math.pi)) * 2.0 / 3.0
    r += (150.0 * math.sin(x / 12.0 * math.pi) + 300.0 * math.sin(x / 30.0 * math.pi)) * 2.0 / 3.0
    return r


def wgs84_to_gcj02(lon: float, lat: float) -> tuple[float, float]:
    dlat = _transform_lat(lon - 105.0, lat - 35.0)
    dlon = _transform_lng(lon - 105.0, lat - 35.0)
    rad = lat / 180.0 * math.pi
    magic = math.sin(rad)
    magic = 1 - EE * magic * magic
    sqrt_magic = math.sqrt(magic)
    dlat = (dlat * 180.0) / ((A * (1 - EE)) / (magic * sqrt_magic) * math.pi)
    dlon = (dlon * 180.0) / (A / sqrt_magic * math.cos(rad) * math.pi)
    return lon + dlon, lat + dlat


def overpass_query(bbox: tuple[float, float, float, float]) -> str:
    """The same feature set `CampusBasemapBuilder.overpassQuery` requests on the device.

    `out body geom` (not `out tags geom`): geometry mode on a *relation* only works with the
    non-default modes, and `body geom` gives every element its tags, its bounds and its members'
    full coordinates in one reply.
    """
    s, w, n, e = bbox
    box = f"{s:.7f},{w:.7f},{n:.7f},{e:.7f}"
    return f"""
[out:json][timeout:120];
(
  way["highway"]({box});
  way["building"]({box});
  rel["building"]({box});
  way["natural"]({box});
  rel["natural"]({box});
  way["water"]({box});
  rel["water"]({box});
  way["leisure"]({box});
  rel["leisure"]({box});
  way["landuse"]({box});
  rel["landuse"]({box});
  way["waterway"]({box});
  way["amenity"]({box});
  way["name"]["amenity"="university"]({box});
  rel["name"]["amenity"="university"]({box});
  way["access"~"^(no|private)$"]({box});
  rel["access"~"^(no|private)$"]({box});
  way(r);
);
out body geom;
""".strip()


def fetch(bbox: tuple[float, float, float, float]) -> bytes:
    """Overpass interpreter reply, first mirror that answers. Retries are the caller's business."""
    data = urllib.parse.urlencode({"data": overpass_query(bbox)}).encode()
    error: Exception | None = None
    for host in OVERPASS:
        request = urllib.request.Request(host, data=data, headers={"User-Agent": USER_AGENT})
        try:
            with urllib.request.urlopen(request, timeout=180) as response:
                payload = response.read()
            # A busy mirror still answers HTTP 200 with an HTML error page, so parse before trusting.
            json.loads(payload)
            return payload
        except (OSError, ValueError) as exc:  # HTTPError is an OSError
            error = exc
            print(f"  {host}: {exc}")
    raise SystemExit(f"both Overpass mirrors failed: {error}")


def _margin_degrees(bbox: tuple[float, float, float, float], metres: float) -> tuple[float, float]:
    s, w, n, e = bbox
    lat = (s + n) / 2
    dlat = metres / 110_540.0
    dlon = metres / (111_320.0 * math.cos(math.radians(lat)))
    return dlat, dlon


def read_fence(path: str) -> tuple[tuple[float, float, float, float], str]:
    """Frame from a `getGeoFenceForRun` reply: the ring's GCJ-02 bounds plus its name.

    Accepts the raw body, a saved `.http.txt` artifact (body after the headers), or a fixture that
    holds the `data.geoFences[0]` object directly. `glat/glon` is the GCJ-02 pair; `lat/lon` in the
    same payload is a different datum and must not be used for the frame.
    """
    text = pathlib.Path(path).read_text(encoding="utf-8")
    match = re.search(r'\{"error".*\}', text, re.S)
    body = match.group(0) if match else text
    payload = json.loads(body)
    data = payload.get("data", payload)
    fences = data.get("geoFences") or data.get("geoFencesForRun") or []
    if not fences:
        raise SystemExit(f"{path}: no geoFences[] in the payload")
    fence = fences[0]
    ring = []
    for point in fence.get("points", []):
        lat = point.get("glat", point.get("lat"))
        lon = point.get("glon", point.get("lon"))
        if lat is None or lon is None:
            continue
        ring.append((float(lat), float(lon)))
    if len(ring) < 3:
        raise SystemExit(f"{path}: fence {fence.get('id')} has {len(ring)} usable vertices")
    lats = [p[0] for p in ring]
    lons = [p[1] for p in ring]
    # The name is read back from the raw text, not the parsed object: saved artifacts are masked
    # (`"name": "***"`), and re-serialising a masked payload would ship a campus called "***".
    name = str(fence.get("name") or "").strip()
    if not name or set(name) <= {"*"}:
        found = re.search(r'"name"\s*:\s*"([^"*]{2,})"', body)
        name = found.group(1) if found else ""
    return (min(lats), min(lons), max(lats), max(lons)), name


def _expand(box: tuple[float, float, float, float], metres: float) -> tuple[float, float, float, float]:
    """Fetch box = frame + [metres]: geometry that crosses the campus edge keeps its shape."""
    dlat, dlon = _margin_degrees(box, metres)
    s, w, n, e = box
    return (s - dlat, w - dlon, n + dlat, e + dlon)


# Polygon tags worth drawing under the roads. `waterway` is a line (a stream or a drain), not an
# area, and is handled separately; the lake polygons come through `natural=water`.
AREA_TAGS = ("building", "natural", "leisure", "landuse", "amenity")

# `amenity` ways that are a *place* rather than a service. A university polygon is the campus
# itself; a hospital / restaurant / school way with no `building` tag is still a building.
AMENITY_AREAS = {
    "university": "campus",
    "college": "campus",
    "hospital": "building",
    "clinic": "building",
    "restaurant": "building",
    "canteen": "building",
    "school": "building",
    "library": "building",
    "dormitory": "building",
    "sports_centre": "ground",
    "pitch": "ground",
    "parking": "ground",
}

# `natural` values that are vegetation, drawn in the map's green.
GREEN_NATURAL = {"wood", "scrub", "grass", "grassland", "heath", "forest"}

# `natural` values that are bare surface rather than vegetation or water.
GROUND_NATURAL = {"bare_rock", "sand", "scree"}


def _area_kind(tags: dict[str, str]) -> str | None:
    if "building" in tags:
        return "building"
    amenity = tags.get("amenity")
    if amenity in AMENITY_AREAS:
        return AMENITY_AREAS[amenity]
    if tags.get("natural") == "water" or "water" in tags or tags.get("landuse") == "reservoir":
        return "water"
    if tags.get("natural") in GREEN_NATURAL:
        return "green"
    if tags.get("leisure") in ("park", "garden", "nature_reserve", "golf_course"):
        return "green"
    if tags.get("landuse") in ("grass", "forest", "meadow", "village_green", "recreation_ground"):
        return "green"
    if tags.get("natural") in GROUND_NATURAL:
        return "ground"
    if "leisure" in tags:
        return "ground"
    if tags.get("landuse") in ("school", "residential", "industrial", "commercial", "retail"):
        return "ground"
    return None


def _is_restricted(tags: dict[str, str]) -> bool:
    """OSM says this area is off-limits: `access=no|private`, military, construction, cemetery."""
    if tags.get("access") in ("no", "private"):
        return True
    if tags.get("landuse") in ("military", "construction", "cemetery"):
        return True
    if tags.get("amenity") in ("prison", "grave_yard"):
        return True
    return bool(tags.get("military"))


def _as_ring(tags: dict[str, str], kind: str) -> bool:
    """A closed `amenity` way is a place only when it is one of the place kinds."""
    return kind is not None and (kind == "campus" or "building" in tags or "natural" in tags
                                 or "leisure" in tags or "landuse" in tags or "water" in tags)


# Douglas-Peucker tolerance in degrees for polygon rings. The map shows ~1 km across a 1000 px
# canvas, so one pixel is about a metre; anything finer is invisible and only inflates the asset
# (a nature-reserve boundary is 2400 vertices on its own).
SIMPLIFY_DEGREES = 0.000008  # ≈ 0.9 m


def _simplify_ring(ring: list[list[float]], tolerance: float = SIMPLIFY_DEGREES) -> list[list[float]]:
    """Douglas-Peucker on a closed ring, keeping it closed and never below four vertices."""
    if len(ring) < 5:
        return ring
    points = ring[:-1] if ring[0] == ring[-1] else ring[:]
    keep = [False] * len(points)
    keep[0] = keep[-1] = True
    stack = [(0, len(points) - 1)]
    while stack:
        first, last = stack.pop()
        ax, ay = points[first]
        bx, by = points[last]
        dx, dy = bx - ax, by - ay
        norm = math.hypot(dx, dy)
        far, index = -1.0, -1
        for i in range(first + 1, last):
            px, py = points[i]
            if norm == 0:
                distance = math.hypot(px - ax, py - ay)
            else:
                distance = abs(dy * px - dx * py + bx * ay - by * ax) / norm
            if distance > far:
                far, index = distance, i
        if far > tolerance and index > 0:
            keep[index] = True
            stack.append((first, index))
            stack.append((index, last))
    simplified = [point for point, kept in zip(points, keep) if kept]
    if len(simplified) < 3:
        return ring
    simplified.append(simplified[0])
    return simplified


# Sutherland–Hodgman box clip in (lat, lon) space.
def _clip_ring(ring: list[list[float]], box: tuple[float, float, float, float]) -> list[list[float]]:
    """The part of a closed ring inside `box` = (south, west, north, east), as a closed ring.

    A nature reserve around the campus spans 15 km; keeping its whole outline bloats the asset and
    builds a 2400-vertex path every frame for geometry that is clipped away by the canvas anyway.
    The box is the fetch box, so nothing the map can show is lost.
    """
    s, w, n, e = box

    def clip(points, inside, intersect):
        out = []
        for i, current in enumerate(points):
            previous = points[i - 1]
            if inside(current):
                if not inside(previous):
                    out.append(intersect(previous, current))
                out.append(current)
            elif inside(previous):
                out.append(intersect(previous, current))
        return out

    def vertical(a, b, lon):
        t = (lon - a[1]) / (b[1] - a[1]) if b[1] != a[1] else 0.0
        return [a[0] + t * (b[0] - a[0]), lon]

    def horizontal(a, b, lat):
        t = (lat - a[0]) / (b[0] - a[0]) if b[0] != a[0] else 0.0
        return [lat, a[1] + t * (b[1] - a[1])]

    if not ring:
        return []
    ring = ring[:-1] if ring[0] == ring[-1] else list(ring)
    for inside, intersect in (
        (lambda p: p[1] >= w, lambda a, b: vertical(a, b, w)),
        (lambda p: p[1] <= e, lambda a, b: vertical(a, b, e)),
        (lambda p: p[0] >= s, lambda a, b: horizontal(a, b, s)),
        (lambda p: p[0] <= n, lambda a, b: horizontal(a, b, n)),
    ):
        ring = clip(ring, inside, intersect)
        if not ring:
            return []
    return ring + [ring[0]]


def _stitch_one(segments: list[list[tuple[float, float]]]) -> tuple[list[tuple[float, float]], list[int]] | None:
    """Grow one closed ring out of [segments], returning it and the indices it consumed.

    A multipolygon ring is usually several open ways joined end to end, in either direction and in
    either order. A segment that does not meet the growing ring leaves a gap — the ring is not a
    polygon then, and half a forest outline would be drawn as a triangle across campus.
    """
    ring = list(segments[0])
    used = [0]
    while ring[0] != ring[-1]:
        for index, segment in enumerate(segments):
            if index in used:
                continue
            if segment[0] == ring[-1]:
                ring.extend(segment[1:])
            elif segment[-1] == ring[-1]:
                ring.extend(reversed(segment[:-1]))
            elif segment[-1] == ring[0]:
                ring[:0] = segment[:-1]
            elif segment[0] == ring[0]:
                ring[:0] = list(reversed(segment[1:]))
            else:
                continue
            used.append(index)
            break
        else:
            return None
    return (ring, used) if len(ring) >= 4 else None


def _stitch_all(segments: list[list[tuple[float, float]]]) -> list[list[tuple[float, float]]]:
    pending = list(segments)
    rings = []
    while pending:
        stitched = _stitch_one(pending)
        if stitched is None:
            break
        ring, used = stitched
        rings.append(ring)
        pending = [seg for index, seg in enumerate(pending) if index not in used]
    return rings


def _relation_polygon(relation: dict) -> tuple[list, list] | None:
    """`(outer ring, [inner rings])` from a relation's `out body geom` members, WGS-84."""
    outer, inner = [], []
    for member in relation.get("members", []):
        if member.get("type") != "way":
            continue
        points = [(float(p["lat"]), float(p["lon"])) for p in (member.get("geometry") or []) if p]
        if len(points) < 2:
            continue
        (inner if member.get("role") == "inner" else outer).append(points)
    outers = _stitch_all(outer)
    if not outers:
        return None
    return max(outers, key=len), _stitch_all(inner)


def build(
    payload: bytes | str,
    bbox: tuple[float, float, float, float],
    frame: tuple[float, float, float, float],
    margin: float = 250.0,
    campus_name: str = "",
    stats: dict | None = None,
) -> dict:
    root = json.loads(payload)
    if "elements" not in root:
        raise SystemExit("not an Overpass reply (no elements[])")
    s, w, n, e = bbox
    dlat, dlon = _margin_degrees(bbox, margin)
    inside_box = lambda p: (s - dlat) <= p[0] <= (n + dlat) and (w - dlon) <= p[1] <= (e + dlon)

    roads: list[dict] = []
    areas: list[dict] = []
    streams: list[dict] = []
    restricted: list[dict] = []
    campus: dict | None = None
    dropped_ways = 0
    split_ways = 0
    dropped_areas = 0

    def gcj(wgs_points):
        out = []
        for lat, lon in wgs_points:
            glon, glat = wgs84_to_gcj02(lon, lat)
            out.append([round(glat, 6), round(glon, 6)])
        return out

    def near_frame(points: list[list[float]]) -> bool:
        lats = [p[0] for p in points]
        lons = [p[1] for p in points]
        return (max(lats) >= frame[0] - dlat and min(lats) <= frame[2] + dlat
                and max(lons) >= frame[1] - dlon and min(lons) <= frame[3] + dlon)

    def add_area(kind: str, name: str, ring: list[list[float]], holes: list[list[list[float]]] | None = None):
        nonlocal campus
        if kind == "campus":
            # The outermost university polygon: kept as the campus outline. The frame, not this
            # polygon, decides what is drawn — a campus often includes hills and lakes the run area
            # does not cover.
            if campus is None or len(ring) > len(campus["p"]):
                campus = {"n": name, "p": ring}
            return
        area = {"k": kind, "n": name, "p": ring}
        if holes:
            area["h"] = holes
        (restricted if kind == "restricted" else areas).append(area)

    def area_kind_of(tags: dict[str, str]) -> str | None:
        if _is_restricted(tags):
            return "restricted"
        if not any(key in tags for key in AREA_TAGS):
            return None
        kind = _area_kind(tags)
        return kind if kind is not None and _as_ring(tags, kind) else None

    for element in root["elements"]:
        tags = {key: str(value) for key, value in (element.get("tags") or {}).items()}
        name = tags.get("name", "")

        if element.get("type") == "relation":
            # Large polygons live in relations, and their rings are stitched from open ways.
            polygon = _relation_polygon(element)
            if polygon is None:
                continue
            outer, inners = polygon
            ring = gcj(outer)
            if not near_frame(ring):
                continue
            kind = area_kind_of(tags)
            if kind is None:
                continue
            # The fetch box, not the frame: this is exactly how much the client can ever draw.
            ring = _simplify_ring(_clip_ring(ring, bbox))
            if len(ring) < 4:
                continue
            holes = [_simplify_ring(_clip_ring(gcj(inner), bbox)) for inner in inners]
            add_area(kind, name, ring, [hole for hole in holes if len(hole) >= 4])
            continue

        if element.get("type") != "way":
            continue
        points = [(float(p["lat"]), float(p["lon"])) for p in (element.get("geometry") or []) if p]
        if not points:
            continue

        # Line water: a stream or a drain runs across the campus but is not a road.
        waterway = tags.get("waterway")
        if waterway in ("stream", "drain", "ditch"):
            # `layer=-1` / `tunnel=culvert` means it is piped: drawing it would invent a surface.
            if tags.get("tunnel") == "culvert" or tags.get("layer", "0").startswith("-"):
                continue
            line = gcj(points)
            if len(line) >= 2 and near_frame(line):
                streams.append({"k": waterway, "n": name, "p": line})
            continue

        kind = tags.get("highway")
        if not kind:
            area_kind = area_kind_of(tags)
            if area_kind is not None:
                ring = gcj(points)
                # Only closed rings are polygons; an open building way is data damage.
                if len(ring) >= 4 and ring[0] == ring[-1] and near_frame(ring):
                    add_area(area_kind, name, ring)
                    continue
                dropped_areas += 1
            continue

        line = gcj(points)
        if len(line) < 2:
            continue
        # Split into maximal runs of in-box vertices: a way that leaves the campus is cut where it
        # leaves, instead of dragging 1.5 km of hillside into the fitted frame.
        runs: list[list[list[float]]] = []
        current: list[list[float]] = []
        for point in line:
            if inside_box(point):
                current.append(point)
            else:
                if len(current) >= 2:
                    runs.append(current)
                current = []
        if len(current) >= 2:
            runs.append(current)
        if not runs:
            dropped_ways += 1
            continue
        if len(runs) > 1:
            split_ways += 1
        for run in runs:
            roads.append({"k": kind, "n": name, "p": run})

    if dropped_ways or split_ways or dropped_areas:
        print(
            f"clipped at ±{margin:.0f} m: dropped {dropped_ways} roads, split {split_ways} roads, "
            f"dropped {dropped_areas} non-closed/outside areas"
        )
    # The polygon's own label is the better campus name when OSM has one (the fence name may be
    # masked in an archived artifact, or may be the school's internal zone name).
    if campus and campus.get("n") and not campus_name:
        campus_name = campus["n"]
    out = {
        "source": "OpenStreetMap",
        "license": "ODbL-1.0",
        "attribution": "© OpenStreetMap contributors",
        "datum": "GCJ-02",
        "fetched": datetime.date.today().isoformat(),
        # frame = the campus box (the server's fence, when `--fence` was used). The client clips to
        # it so the margin never widens the visible extent; it also refuses to draw this basemap
        # when the live fence sits somewhere else entirely (a different school).
        "frame": [round(v, 6) for v in frame],
        "bbox_gcj": [round(v, 6) for v in bbox],
        "campus": campus,
        "roads": roads,
        "areas": areas,
        "streams": streams,
    }
    if restricted:
        out["restricted"] = restricted
    if campus_name:
        out["name"] = campus_name
    if stats is not None:
        stats.update(
            elements=len(root["elements"]),
            relations=sum(1 for el in root["elements"] if el.get("type") == "relation"),
            holes=sum(len(area.get("h") or []) for area in areas + restricted),
            dropped_roads=dropped_ways,
            split_roads=split_ways,
            dropped_areas=dropped_areas,
        )
    return out


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--bbox", help="frame as south,west,north,east in GCJ-02")
    parser.add_argument("--fence", help="raw `getGeoFenceForRun` reply to take the frame from")
    parser.add_argument("--margin", type=float, default=250.0, help="keep geometry within N metres of the frame")
    parser.add_argument("--json", help="use a saved Overpass reply instead of fetching")
    parser.add_argument("--out", default=str(OUT))
    args = parser.parse_args()

    frame = DEFAULT_FRAME
    campus_name = ""
    if args.fence:
        frame, campus_name = read_fence(args.fence)
    if args.bbox:
        frame = tuple(float(x) for x in args.bbox.split(","))  # type: ignore[assignment]
        if len(frame) != 4:
            raise SystemExit("--bbox needs four values: south,west,north,east")
    # The fetch box is the frame plus a margin; `build` clips back down to the frame.
    bbox = _expand(frame, args.margin * 2)

    payload = pathlib.Path(args.json).read_bytes() if args.json else fetch(bbox)
    stats: dict = {}
    data = build(payload, bbox, frame, 0.0, campus_name, stats)

    text = json.dumps(data, ensure_ascii=False, separators=(",", ":"))
    pathlib.Path(args.out).write_text(text, encoding="utf-8")
    kinds: dict[str, int] = {}
    for road in data["roads"]:
        kinds[road["k"]] = kinds.get(road["k"], 0) + 1
    area_kinds: dict[str, int] = {}
    for area in data["areas"]:
        area_kinds[area["k"]] = area_kinds.get(area["k"], 0) + 1
    print(f"frame {data['frame']}  campus {campus_name or (data['campus'] or {}).get('n', '—')}")
    print(f"{len(data['roads'])} ways, {sum(len(r['p']) for r in data['roads'])} points, "
          f"{len(text.encode())} bytes -> {args.out}")
    print(f"  kinds: {kinds}")
    print(f"  areas: {len(data['areas'])} {area_kinds}  holes: {stats.get('holes', 0)}")
    print(f"  restricted: {len(data.get('restricted', []))}")
    print(f"  streams: {len(data['streams'])}")
    print(f"  from {stats.get('elements', 0)} elements, {stats.get('relations', 0)} relations")


if __name__ == "__main__":
    main()
