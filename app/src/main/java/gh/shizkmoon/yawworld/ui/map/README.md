# Offline campus map — integration contract

## Public API

```kotlin
@Composable
fun RunMapView(
    state: RunMapState,
    modifier: Modifier = Modifier,
)

data class RunMapState(
    val runner: GeoPoint? = null,
    val accuracyMeters: Float? = null,
    val checkpoints: List<CheckpointState> = emptyList(),
    val nextCheckpoint: CheckpointState? = null,
    val track: List<GeoPoint> = emptyList(),
    val fences: List<List<GeoPoint>> = emptyList(),
    val waypoints: List<GeoPoint> = emptyList(),
    val schoolRoads: SchoolRoads? = null,
)
```

- Every coordinate is GCJ-02. `fences` are open rings (first vertex not repeated).
- `checkpoints` is the tracker's list, so `passed` and `order` drive the marker state and the Compose-drawn ordinal; `nextCheckpoint` is ringed more strongly than the rest.
- `track` is `samples.map { it.point }`; `waypoints` is the record page's picked plan (empty on a live run); `schoolRoads` is the account's school road network (from the school mod). The map never fetches anything itself.
- When the fence list is empty the camera fits the school network's frame instead; with a fence the runner is followed only while inside it.

## Offline style

- Template: `assets/map/campus-map-style.json` (no URL, glyphs, sprite or key).
- Sources: built by `gh.shizkmoon.yawworld.data.map.OfflineMapStyle` as inline GeoJSON, one source per layer. Layers are `fill` / `line` / `circle` only; checkpoint ordinals are Compose text.
- Verified with `org.maplibre.gl:android-sdk:11.13.0`. `maplibre-compose:0.20.0` was skipped: its POM requires Kotlin 2.4.20 / Compose Multiplatform 1.12.1, which does not fit this module's Kotlin 2.3.21 / Compose 1.8 toolchain.
