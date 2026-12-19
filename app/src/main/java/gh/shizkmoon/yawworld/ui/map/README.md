# Offline campus map — integration contract

## Public API

```kotlin
@Composable
fun RunMapView(
    state: RunMapState,
    modifier: Modifier = Modifier,
    onMapTap: ((GeoPoint) -> Unit)? = null,
)

data class RunMapState(
    val runner: GeoPoint? = null,
    val accuracyMeters: Float? = null,
    val checkpoints: List<CheckpointState> = emptyList(),
    val nextCheckpoint: CheckpointState? = null,
    val track: List<GeoPoint> = emptyList(),
    val fences: List<List<GeoPoint>> = emptyList(),
    val schoolRoads: SchoolRoads? = null,
    val fitToTrack: Boolean = false,
)
```

- Every coordinate is GCJ-02. `fences` are open rings (first vertex not repeated).
- `checkpoints` is the tracker's list, so `passed` and `order` drive the marker state and the Compose-drawn ordinal; `nextCheckpoint` is ringed more strongly than the rest.
- `track` is `samples.map { it.point }`; `schoolRoads` is the account's school road network (from the school mod). The map never fetches anything itself.
- `onMapTap` is the record page's pick-a-point hook; null keeps the map read-only.
- Camera subjects, in order: `fitToTrack` fits the run alone (history detail); otherwise the fence, else the school network's frame. With a fence the runner is followed only while inside it and only when `followRunner` is set (a live run); the idle console keeps its fence fit while fixes keep streaming for the start gate.

## Renderer

There is no map engine. The whole map is one Compose Canvas: the GCJ-02 geometry goes through one affine projection (`MapProjection`) and is stroked with the platform's draw calls. Layers bottom-to-top: school network (areas / roads, rings included), fence wash + outline, accuracy disc, track, checkpoint markers, runner dot; the ordinals are Compose text through the same projection, in the same frame.

- `MapCamera` owns the window and the fit/follow/clamp rules; `MapWindow` is the flat-GCJ-02 patch of ground; `MapPalette` is the light/dark paint table.
- A campus is under 2 km across, so the flat projection is exact enough at every zoom; the x axis carries a `cos(lat)` aspect correction so shapes are not stretched.
- Panning and pinch-zoom are `detectTransformGestures`; rotation and tilt do not exist. The camera is clamped so a pan cannot hide more than half the data's width in either direction, and while zoomed in the window stays inside the data.
- The old MapLibre stack (tile engine, style JSON, `assets/map/campus-map-style.json`, `libmaplibre.so`, `MAP_TEXTURE_MODE`) was removed with this rewrite: the engine drew a plain background plus the same overlays, which is a fraction of what it ships for.
