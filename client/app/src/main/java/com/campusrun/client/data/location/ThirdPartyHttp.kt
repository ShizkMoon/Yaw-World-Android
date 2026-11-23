package com.campusrun.client.data.location

import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient

/**
 * The HTTP clients for this app's **third-party** calls: OSM Overpass, AMap/Nominatim reverse
 * geocoding, jsDelivr.
 *
 * The official protocol does not go through OkHttp at all — it is `CoreGateway` over the Rust core
 * (see `docs/28`), which is why these are the only three callers. They are third-party reads, and
 * they share one connection pool and one dispatcher: three separate `OkHttpClient`s meant three
 * pools, three idle-thread groups, and three places to forget a timeout.
 *
 * **The timeouts are not shared, because they are not the same budget.**
 *
 * | caller | budget | why |
 * | --- | --- | --- |
 * | Overpass | 90 s | an area query over a whole campus is slow by nature, and a cold mirror answers in tens of seconds |
 * | jsDelivr | 45 s | a 12 KB document on a CDN; generous only because a mobile link is not a CDN |
 * | reverse geocode | 4 s | it runs inside the upload path and must never hold the upload up |
 *
 * Folding those into one number would either time out a legitimate Overpass build or let a reverse
 * geocode stall an upload for a minute and a half. So what is shared is everything except the
 * budget.
 */
internal object ThirdPartyHttp {

    /** The pool and dispatcher every client below is built on. */
    private val base: OkHttpClient by lazy { OkHttpClient.Builder().build() }

    /** Overpass: the canonical slow query. */
    fun overpass(): OkHttpClient = budget(base, connectSeconds = 20, readSeconds = 60, callSeconds = 90)

    /** jsDelivr: a small static document. */
    fun cdn(): OkHttpClient = budget(base, connectSeconds = 15, readSeconds = 30, callSeconds = 45)

    /**
     * Reverse geocoding: one short call on the upload path.
     *
     * All three timeouts are [timeoutMillis] because the caller's contract is "answer inside this
     * window or give up" — the address is optional and an upload must not wait for it.
     */
    fun geocoder(timeoutMillis: Long): OkHttpClient =
        budget(base, connectSeconds = 0, readSeconds = 0, callSeconds = 0, allMillis = timeoutMillis)

    private fun budget(
        from: OkHttpClient,
        connectSeconds: Long,
        readSeconds: Long,
        callSeconds: Long,
        allMillis: Long? = null,
    ): OkHttpClient = from.newBuilder()
        .apply {
            if (allMillis != null) {
                connectTimeout(allMillis, TimeUnit.MILLISECONDS)
                readTimeout(allMillis, TimeUnit.MILLISECONDS)
                callTimeout(allMillis, TimeUnit.MILLISECONDS)
            } else {
                connectTimeout(connectSeconds, TimeUnit.SECONDS)
                readTimeout(readSeconds, TimeUnit.SECONDS)
                callTimeout(callSeconds, TimeUnit.SECONDS)
            }
        }
        .build()
}
