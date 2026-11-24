# Task 02 — MapLibre offline campus map

Worktree: /home/shizuku/Repo/sports-world-campus-analysis/client. Read first: `app/src/main/java/com/campusrun/client/data/location/CampusRoads.kt`, `CampusBasemap.kt`, `data/location/RunFence.kt`, `ui/run/CampusMap.kt`, `/home/shizuku/Repo/sports-world-campus-analysis/tools/osm/campus-roads.py`, `analysis/findings/2026-10-30-coordinate-pair-glon-lat.md`.

## Target (ownership — edit only these)
- `app/build.gradle.kts` (dependencies + packaging only)
- new `app/src/main/java/com/campusrun/client/data/map/**`
- new `app/src/main/java/com/campusrun/client/ui/map/**`
- `app/src/main/assets/**` (new offline map assets; do not delete `campus-roads.json`, `gt4-*`, `lsazln.dat`, `nedig.properties`, `license.apk`)
- `app/src/test/java/com/campusrun/client/data/map/**` Do NOT touch `ui/run/RunScreen.kt`, `ui/run/RunViewModel.kt`, `ui/CampusRunApp.kt`, `data/AppContainer.kt` — another worker wires your composable in.

## Change
1. Add `org.maplibre.gl:android-sdk:11.13.0` (verified on Maven Central; aar carries arm64-v8a / armeabi-v7a / x86 / x86_64 `libmaplibre.so`, ~49 MB per ABI set). Add `org.maplibre.compose:maplibre-compose:0.20.0` only if it resolves and compiles against Kotlin 2.3.21 / Compose 1.8; if it does not, wrap the raw `MapView` in an `AndroidView` yourself and say so in the report.
2. Build an **offline** map source from the data the app already has:
   - a local style JSON (assets) with no remote sources and no API keys;
   - GeoJSON features for the campus basemap (`CampusRoads`: roads/areas/water/green/restricted/campus outline) and for the run overlay (fence polygon, checkpoints with pass state, runner position + accuracy ring, track polyline);
   - the GeoJSON for the campus floor comes from the existing `CampusBasemapRepository` (Overpass) result — reuse it, do not re-fetch. Coordinates are GCJ-02 like the rest of the app; the style must not reproject.
   - tile fallback: none. If no basemap data exists for the fence, the map shows the run area + checkpoints only (same rule as today: never draw another campus).
3. New public composable `RunMapView(state: RunMapState, modifier: Modifier)` in `ui/map/` where `RunMapState` is a plain data class (runner `GeoPoint?`, accuracy, checkpoints, passed flags, track points, fence rings, `CampusRoads?`), camera follows the runner, `UiSettings` with compass hidden, attribution "© OpenStreetMap contributors" in a corner, no zoom buttons. Must dispose the `MapView` lifecycle correctly (`onStart/onStop/onDestroy`, Compose `DisposableEffect`).
4. Keep `ui/run/CampusMap.kt` compiling (it will be deleted by the UI worker); do not modify it.

## Constraints
- `usesCleartextTraffic=false` stays; the map must work with the network off.
- No API key, no telemetry, no remote style URL, no glyph/sprite download at runtime (bundle any glyphs you need locally, or use `textField`-free layers plus Compose-drawn labels for checkpoint numbers — prefer the latter).
- APK size: adding 4 ABIs of `libmaplibre.so` is ~49 MB; configure `ndk { abiFilters }` in `defaultConfig` to `arm64-v8a`, `armeabi-v7a`, `x86_64` (the debug emulator is x86_64) and report the size delta.
- Do not run `git commit`/`git push`.

## Observable acceptance
- `./gradlew :app:assembleDebug` (network allowed for the first dependency resolve) green; run it a second time `--offline` and report that it is green too.
- `./gradlew :app:testDebugUnitTest --offline` green.
- A JVM test for the GeoJSON/style builder: given a `CampusRoads` fixture and a fence, the output has one source per layer, valid JSON, and no `http` URL anywhere.
- Report: dependency coordinates chosen, APK size before/after, how the style stays offline, and the exact public API of `RunMapView` + `RunMapState` (the UI worker depends on it).
