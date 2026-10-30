#!/usr/bin/env python3
"""Regenerate `client/app/src/main/assets/campus-roads.json` from OpenStreetMap.

The client draws its own map, so its basemap is a bundled vector extract, not a tile service.
This script is the reproducible half: fetch -> transform -> clip -> write, no runtime network.

    ./tools/osm/campus-roads.py                       # default campus box
    ./tools/osm/campus-roads.py --bbox 22.466,113.408,22.482,113.421

Two details that matter:

* **Datum.** OSM is WGS-84; the fence, the checkpoints and the device fix are GCJ-02. Roads are
  converted here, once, so no transform runs on the draw path. Sanity check from the 2026-10-30
  run: 36 of 62 OSM features fall inside the campus polygon after the transform, 1 of 62 without
  it — this campus really is published in WGS-84 and drawn on GCJ-02.
* **Clip.** Only geometry within `--margin` metres of the fence box is kept, split into runs. Kept
  whole, a single OSM footpath into the hills stretches the frame by 1.5 km and shrinks the campus
  to a dot — that is what the first attempt looked like on device.

Source data: © OpenStreetMap contributors, ODbL-1.0. Attribution ships in the JSON and in the
map's about line.
"""

from __future__ import annotations

import argparse
import json
import math
import pathlib
import urllib.request
import xml.etree.ElementTree as ET

OSM_API = "https://api.openstreetmap.org/api/0.6/map?bbox={w},{s},{e},{n}"
OUT = pathlib.Path(__file__).resolve().parents[2] / "client/app/src/main/assets/campus-roads.json"

# Campus box in GCJ-02: the live `getGeoFenceForRun` ring's bounds, rounded outwards to the
# hundredth of a degree (the ring itself spans 113.411974–113.417467 / 22.469805–22.479599).
DEFAULT_BBOX = (22.466, 113.408, 22.482, 113.421)  # south,west,north,east

# What goes into the JSON as `frame`: the same ring, NOT the padded fetch bbox. The margin exists
# so ways crossing the boundary keep their geometry; it must never widen the drawn extent or the
# campus shrinks to a smudge in a district-wide view.
FRAME = (22.4698, 113.4119, 22.4796, 113.4175)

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


def build(xml_bytes: bytes, bbox: tuple[float, float, float, float], margin: float = 250.0) -> dict:
    root = ET.fromstring(xml_bytes)
    nodes = {
        node.get("id"): (float(node.get("lat")), float(node.get("lon")))
        for node in root.findall("node")
    }
    s, w, n, e = bbox
    dlat, dlon = _margin_degrees(bbox, margin)
    inside_box = lambda p: (s - dlat) <= p[0] <= (n + dlat) and (w - dlon) <= p[1] <= (e + dlon)
    roads = []
    dropped_ways = 0
    split_ways = 0
    for way in root.findall("way"):
        tags = {tag.get("k"): tag.get("v") for tag in way.findall("tag")}
        kind = tags.get("highway")
        if not kind:
            continue
        points = []
        for nd in way.findall("nd"):
            node = nodes.get(nd.get("ref"))
            if node is None:
                continue
            glon, glat = wgs84_to_gcj02(node[1], node[0])
            points.append([round(glat, 6), round(glon, 6)])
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
            roads.append({"k": kind, "n": tags.get("name", ""), "p": run})
    if dropped_ways or split_ways:
        print(f"clipped at ±{margin:.0f} m: dropped {dropped_ways} ways, split {split_ways} ways")
    return {
        "source": "OpenStreetMap",
        "license": "ODbL-1.0",
        "attribution": "© OpenStreetMap contributors",
        "datum": "GCJ-02",
        "fetched": __import__("datetime").date.today().isoformat(),
        # frame = the campus box. The client clips roads to it so the margin never widens the
        # visible extent; without it the map fits the whole extract and the campus is a smudge.
        "frame": list(FRAME),
        "bbox_gcj": [s, w, n, e],
        "roads": roads,
    }


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--bbox", help="south,west,north,east in GCJ-02")
    parser.add_argument("--margin", type=float, default=250.0, help="keep geometry within N metres of the box")
    parser.add_argument("--xml", help="use a saved OSM XML instead of fetching")
    parser.add_argument("--out", default=str(OUT))
    args = parser.parse_args()

    bbox = DEFAULT_BBOX
    if args.bbox:
        bbox = tuple(float(x) for x in args.bbox.split(","))  # type: ignore[assignment]

    xml_bytes = pathlib.Path(args.xml).read_bytes() if args.xml else fetch(bbox)
    data = build(xml_bytes, bbox, args.margin)
    text = json.dumps(data, ensure_ascii=False, separators=(",", ":"))
    pathlib.Path(args.out).write_text(text, encoding="utf-8")
    kinds: dict[str, int] = {}
    for road in data["roads"]:
        kinds[road["k"]] = kinds.get(road["k"], 0) + 1
    print(f"{len(data['roads'])} ways, {sum(len(r['p']) for r in data['roads'])} points, "
          f"{len(text.encode())} bytes -> {args.out}")
    print(f"  kinds: {kinds}")


if __name__ == "__main__":
    main()
