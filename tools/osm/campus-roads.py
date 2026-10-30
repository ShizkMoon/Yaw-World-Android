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

Three details that matter:

* **Datum.** OSM is WGS-84; the fence, the checkpoints and the device fix are GCJ-02. Everything is
  converted here, once, so no transform runs on the draw path.
* **Clip.** Only geometry within `--margin` metres of the frame is kept, split into runs. Kept
  whole, a single OSM footpath into the hills stretches the frame by 1.5 km and shrinks the campus
  to a dot — that is what the first attempt looked like on device.
* **Areas, not just lines.** The extract carries what makes the map read as a campus: the campus
  polygon (`amenity=university`), buildings (`building=*`, incl. `amenity=hospital|restaurant|school`
  mapped as ways), water (`natural=water`), grounds (`natural=wood|scrub|grass`, `leisure=*`,
  `landuse=*`), and water lines (`waterway=stream|drain`, open polylines — culverts are skipped
  because they are underground). Without these the basemap is a scattering of streets.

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
import urllib.request
import xml.etree.ElementTree as ET

OSM_API = "https://api.openstreetmap.org/api/0.6/map?bbox={w},{s},{e},{n}"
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


def fetch(bbox: tuple[float, float, float, float]) -> bytes:
    s, w, n, e = bbox
    url = OSM_API.format(s=s, w=w, n=n, e=e)
    request = urllib.request.Request(url, headers={"User-Agent": "campus-run-client/1.0 (basemap extract)"})
    with urllib.request.urlopen(request, timeout=90) as response:
        return response.read()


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

# `natural` values that are a surface rather than water.
GROUND_NATURAL = {"wood", "scrub", "grass", "grassland", "heath", "bare_rock", "sand"}


def _area_kind(tags: dict[str, str]) -> str | None:
    if "building" in tags:
        return "building"
    amenity = tags.get("amenity")
    if amenity in AMENITY_AREAS:
        return AMENITY_AREAS[amenity]
    if tags.get("natural") == "water" or "water" in tags:
        return "water"
    if tags.get("natural") in GROUND_NATURAL:
        return "ground"
    if "leisure" in tags:
        return "ground"
    if tags.get("landuse") in ("grass", "forest", "recreation_ground", "school", "residential", "meadow"):
        return "ground"
    return None


def _as_ring(tags: dict[str, str], kind: str) -> bool:
    """A closed `amenity` way is a place only when it is one of the place kinds."""
    return kind is not None and (kind == "campus" or "building" in tags or "natural" in tags
                                 or "leisure" in tags or "landuse" in tags or "water" in tags)


def build(
    xml_bytes: bytes,
    bbox: tuple[float, float, float, float],
    frame: tuple[float, float, float, float],
    margin: float = 250.0,
    campus_name: str = "",
) -> dict:
    root = ET.fromstring(xml_bytes)
    nodes = {
        node.get("id"): (float(node.get("lat")), float(node.get("lon")))
        for node in root.findall("node")
    }
    s, w, n, e = bbox
    dlat, dlon = _margin_degrees(bbox, margin)
    inside_box = lambda p: (s - dlat) <= p[0] <= (n + dlat) and (w - dlon) <= p[1] <= (e + dlon)

    roads = []
    areas = []
    streams = []
    campus: dict | None = None
    dropped_ways = 0
    split_ways = 0
    dropped_areas = 0

    def gcj(nodes_):
        out = []
        for nd in nodes_:
            node = nodes.get(nd.get("ref"))
            if node is None:
                continue
            glon, glat = wgs84_to_gcj02(node[1], node[0])
            out.append([round(glat, 6), round(glon, 6)])
        return out

    def near_frame(points: list[list[float]]) -> bool:
        lats = [p[0] for p in points]
        lons = [p[1] for p in points]
        return (max(lats) >= frame[0] - dlat and min(lats) <= frame[2] + dlat
                and max(lons) >= frame[1] - dlon and min(lons) <= frame[3] + dlon)

    for way in root.findall("way"):
        tags = {tag.get("k"): tag.get("v") for tag in way.findall("tag")}
        name = tags.get("name", "")

        # Line water: a stream or a drain runs across the campus but is not a road.
        waterway = tags.get("waterway")
        if waterway in ("stream", "drain", "ditch"):
            # `layer=-1` / `tunnel=culvert` means it is piped: drawing it would invent a surface.
            if tags.get("tunnel") == "culvert" or tags.get("layer", "0").startswith("-"):
                continue
            points = gcj(way.findall("nd"))
            if len(points) >= 2 and near_frame(points):
                streams.append({"k": waterway, "n": name, "p": points})
            continue

        kind = tags.get("highway")
        if not kind:
            area_kind = _area_kind(tags) if any(k in tags for k in AREA_TAGS) else None
            if area_kind is not None and _as_ring(tags, area_kind):
                ring = gcj(way.findall("nd"))
                # Only closed rings are polygons; an open building way is data damage.
                if len(ring) >= 4 and ring[0] == ring[-1] and near_frame(ring):
                    if area_kind == "campus":
                        # The outermost university polygon: kept as the campus outline. The frame,
                        # not this polygon, decides what is drawn — a campus often includes hills
                        # and lakes the run area does not cover.
                        if campus is None or len(ring) > len(campus["p"]):
                            campus = {"n": name, "p": ring}
                        continue
                    areas.append({"k": area_kind, "n": name, "p": ring})
                    continue
                dropped_areas += 1
            continue

        points = gcj(way.findall("nd"))
        if len(points) < 2:
            continue
        # Split into maximal runs of in-box vertices: a way that leaves the campus is cut where it
        # leaves, instead of dragging 1.5 km of hillside into the fitted frame.
        runs: list[list[list[float]]] = []
        current: list[list[float]] = []
        for point in points:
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
    if campus_name:
        out["name"] = campus_name
    return out


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--bbox", help="frame as south,west,north,east in GCJ-02")
    parser.add_argument("--fence", help="raw `getGeoFenceForRun` reply to take the frame from")
    parser.add_argument("--margin", type=float, default=250.0, help="keep geometry within N metres of the frame")
    parser.add_argument("--xml", help="use a saved OSM XML instead of fetching")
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

    xml_bytes = pathlib.Path(args.xml).read_bytes() if args.xml else fetch(bbox)
    data = build(xml_bytes, bbox, frame, 0.0, campus_name)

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
    print(f"  areas: {len(data['areas'])} {area_kinds}")
    print(f"  streams: {len(data['streams'])}")


if __name__ == "__main__":
    main()
