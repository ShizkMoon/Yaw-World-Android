package com.campusrun.client.data.location

/**
 * Builds a campus basemap for **whatever campus the account is actually at**.
 *
 * The bundled `assets/campus-roads.json` is one school's extract, shipped as the demo fallback.
 * [RemoteCampusBasemapRepository] is the other half: after login the run chain hands over the
 * server's own fence (`getGeoFenceForRun`), the fence's bounding box is the frame, and OpenStreetMap
 * is asked for the geometry inside it — roads, buildings, water, grounds, streams and the campus
 * outline. Everything is converted to GCJ-02 before it is handed to the map, exactly like the
 * offline generator (`tools/osm/campus-roads.py`), and cached so it is built once per campus and
 * read from disk after.
 *
 * Why not an AMap/Baidu basemap like the official app: those SDKs authenticate a tile request with
 * a key bound to *their* package name and signing certificate, so another client cannot reuse them.
 * OSM needs no key, and the conversion is the same work either way.
 *
 * A non-Chinese campus is refused rather than half-supported: the fence is in GCJ-02, which equals
 * WGS-84 outside China, but this client has no evidence of what the server sends there, and OSM data
 * for a foreign campus has no reason to be re-projected.
 */
interface CampusBasemapRepository {
    /**
     * A basemap covering [frame] (GCJ-02), built from OSM the first time and cached after.
     *
     * Never returns another campus's geometry, and never returns a *partial* one: a reply that
     * parsed into zero roads is not cached and is reported as a failure, so the next launch tries
     * again instead of rendering an empty campus forever.
     */
    suspend fun forFrame(frame: CampusRoads.Frame): Result<CampusRoads>

    /**
     * Forgets the cached answer for [frame], so the next [forFrame] asks OSM again.
     *
     * Backs the 「重新下载底图」 action: a campus built while Overpass was rate-limiting deserves a
     * retry that does not wait for the cache to age out.
     */
    fun invalidate(frame: CampusRoads.Frame)
}
