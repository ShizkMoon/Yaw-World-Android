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
    val track: List<GeoPoint> = emptyList(),
    val fences: List<List<GeoPoint>> = emptyList(),
    val roads: CampusRoads? = null,
)
```

- Every coordinate is GCJ-02. `fences` are open rings (first vertex not repeated).
- `checkpoints` is the tracker's list, so `passed` and `order` drive the marker state and the
  Compose-drawn ordinal.
- `track` is `samples.map { it.point }`; `roads` is either `CampusRoads.load(context)` or the
  `CampusBasemapRepository.forFrame(frame)` result. The map never fetches anything itself.
- The map drops `roads` automatically when their frame belongs to another campus; the run area and
  checkpoints still render.

## Offline style

- Template: `assets/map/campus-map-style.json` (no URL, glyphs, sprite or key).
- Sources: built by `com.campusrun.client.data.map.OfflineMapStyle` as inline GeoJSON, one source
  per layer. Layers are `fill` / `line` / `circle` only; checkpoint ordinals are Compose text.
- APK: 22,712,824 bytes before MapLibre, 59,566,867 bytes after (+35.15 MiB) with
  `arm64-v8a`, `armeabi-v7a`, `x86_64`; `x86` is filtered out.
- Verified with `org.maplibre.gl:android-sdk:11.13.0`. `maplibre-compose:0.20.0` was skipped:
  its POM requires Kotlin 2.4.20 / Compose Multiplatform 1.12.1, which does not fit this module's
  Kotlin 2.3.21 / Compose 1.8 toolchain.
