package com.campusrun.client.data.location

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.GnssStatus
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.location.LocationRequest
import android.os.Build
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import androidx.core.content.ContextCompat
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean

/**
 * [LocationSource] over the platform [LocationManager].
 *
 * Deliberately not FusedLocationProviderClient: that pulls `com.google.android.gms:play-services-
 * location` (~1 MB plus the GMS runtime dependency) into an app whose whole point is having no
 * third-party SDK. `LocationManager.GPS_PROVIDER`/`NETWORK_PROVIDER` is sufficient for a campus
 * run and means the app also works on devices without Google services.
 *
 * Accuracy policy: GPS at 1 Hz, no minimum distance, because the run screen needs a continuous
 * track; the filter that removes jitter lives in the run tracker, not here.
 */
class AndroidLocationSource(
    context: Context,
    private val executor: Executor = ContextCompat.getMainExecutor(context),
) : LocationSource {
    private val appContext = context.applicationContext
    private val manager =
        appContext.getSystemService(Context.LOCATION_SERVICE) as LocationManager
    private val registered = AtomicBoolean(false)
    private val listener = LocationListener { location ->
        onFix?.invoke(location.toFix())
    }

    /**
     * Satellites used in the fix, straight from the GNSS engine — the same signal quality number
     * the official app reads from the AMap callback (`bdGpsStatus`), without the SDK.
     */
    @Volatile
    private var satellitesUsed = 0
    private val gnssCallback = object : GnssStatus.Callback() {
        override fun onSatelliteStatusChanged(status: GnssStatus) {
            var used = 0
            for (index in 0 until status.satelliteCount) {
                if (status.usedInFix(index)) used++
            }
            satellitesUsed = used
        }
    }

    private var onFix: ((LocationFix) -> Unit)? = null
    private var onError: ((String) -> Unit)? = null

    override fun isLocationEnabled(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            manager.isLocationEnabled
        } else {
            @Suppress("DEPRECATION")
            manager.isProviderEnabled(LocationManager.GPS_PROVIDER) ||
                manager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
        }

    /** Deep link target for the "去打开" button when [isLocationEnabled] is false. */
    fun locationSettingsIntent(): Intent =
        Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    // The permission guard is the local `hasFineOrCoarsePermission()` / `hasFinePermission()` pair,
    // which lint cannot follow through to `checkSelfPermission`; every call below is preceded by it.
    @SuppressLint("MissingPermission")
    override fun lastKnownFix(): LocationFix? {
        if (!hasFineOrCoarsePermission()) return null
        val candidates = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
            .mapNotNull { provider ->
                runCatching { manager.getLastKnownLocation(provider) }.getOrNull()
            }
        return candidates.maxByOrNull { it.time }?.toFix()
    }

    @SuppressLint("MissingPermission")
    override fun start(onFix: (LocationFix) -> Unit, onError: (String) -> Unit) {
        this.onFix = onFix
        this.onError = onError
        if (registered.get()) return
        if (!hasFineOrCoarsePermission()) {
            onError("缺少定位权限")
            return
        }
        val providers = enabledProviders()
        if (providers.isEmpty()) {
            onError("系统定位已关闭")
            return
        }
        // Coarse-only permission cannot legally register the GPS provider; network is enough there.
        val permitted = if (hasFinePermission()) providers else providers - LocationManager.GPS_PROVIDER
        if (permitted.isEmpty()) {
            onError("当前只有大致定位权限，无法获取 GPS 轨迹")
            return
        }
        // The Executor overload landed in API 30; below that the Looper overload is the only one.
        val useExecutor = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
        permitted.forEach { provider ->
            val request = runCatching {
                val requested = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    requestWithLocationRequest(provider, useExecutor)
                } else {
                    requestLegacy(provider)
                }
                require(requested) { "$provider 无法注册定位更新" }
            }
            request.exceptionOrNull()?.let { error ->
                // One provider failing (e.g. GPS without a fix) must not kill the other.
                onError(error.message ?: "$provider 不可用")
            }
        }
        registered.set(true)
        if (hasFinePermission()) {
            if (useExecutor) {
                runCatching { manager.registerGnssStatusCallback(executor, gnssCallback) }
            } else {
                runCatching {
                    manager.registerGnssStatusCallback(gnssCallback, Handler(Looper.getMainLooper()))
                }
            }
        }
    }

    /**
     * One-shot high-accuracy request used by the "刷新位置" button. Delivered on the same callback
     * as [start], so the UI has a single code path.
     */
    @SuppressLint("MissingPermission")
    fun requestSingleFix() {
        if (!hasFineOrCoarsePermission()) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val signal = CancellationSignal()
            runCatching {
                manager.getCurrentLocation(
                    LocationManager.GPS_PROVIDER,
                    signal,
                    executor,
                ) { location -> location?.let { onFix?.invoke(it.toFix()) } }
            }
        } else {
            @Suppress("DEPRECATION")
            val provider = enabledProviders().firstOrNull() ?: return
            runCatching {
                manager.requestSingleUpdate(provider, listener, Looper.getMainLooper())
            }
        }
    }

    /**
     * API 31+ form: a stated quality (high accuracy) instead of the legacy implicit "whatever the
     * provider gives", and a one-fix burst cap so a screen-on return cannot replay a backlog.
     *
     * The legacy `(minTime, minDistance)` pair has no max-age field on the platform class at all
     * (that is GMS `LocationRequest`); staleness is instead handled where the fixes are consumed —
     * every fix carries its own timestamp, and the tracker ignores one that is older than the last
     * accepted sample, so a replayed cached point can never extend a track.
     */
    // NewApi: only called behind `SDK_INT >= S`; lint does not follow that into this private
    // function, and there is no `@RequiresApi` in androidx for the platform LocationRequest.
    @SuppressLint("MissingPermission", "NewApi")
    private fun requestWithLocationRequest(provider: String, useExecutor: Boolean): Boolean {
        // The platform request has no max-age knob — that is a GMS `LocationRequest` field — so
        // staleness is bounded the other way: `setMaxUpdates` caps a burst at one fix and the
        // run tracker drops anything whose own timestamp is older than the last accepted one.
        val locationRequest = LocationRequest.Builder(MIN_INTERVAL_MILLIS)
            .setQuality(LocationRequest.QUALITY_HIGH_ACCURACY)
            .setMinUpdateIntervalMillis(MIN_INTERVAL_MILLIS)
            .setMaxUpdateDelayMillis(MIN_INTERVAL_MILLIS)
            .setMinUpdateDistanceMeters(MIN_DISTANCE_METERS)
            .build()
        return if (useExecutor) {
            manager.requestLocationUpdates(provider, locationRequest, executor, listener)
            true
        } else {
            // The platform overload has no Looper form; the listener is registered on the main
            // executor explicitly, which is the same thread this app's callbacks always ran on.
            manager.requestLocationUpdates(
                provider,
                locationRequest,
                ContextCompat.getMainExecutor(appContext),
                listener,
            )
            true
        }
    }

    /** API 26–30: no `LocationRequest` per provider, so the interval/distance pair is all there is. */
    @SuppressLint("MissingPermission")
    private fun requestLegacy(provider: String): Boolean {
        manager.requestLocationUpdates(
            provider,
            MIN_INTERVAL_MILLIS,
            MIN_DISTANCE_METERS,
            listener,
            Looper.getMainLooper(),
        )
        return true
    }

    override fun stop() {
        if (!registered.getAndSet(false)) return
        runCatching { manager.removeUpdates(listener) }
        runCatching { manager.unregisterGnssStatusCallback(gnssCallback) }
        satellitesUsed = 0
        onFix = null
        onError = null
    }

    private fun enabledProviders(): List<String> {
        val wanted = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
        return wanted.filter { provider ->
            runCatching { manager.isProviderEnabled(provider) }.getOrDefault(false)
        }
    }

    internal fun hasFineOrCoarsePermission(): Boolean =
        hasFinePermission() || hasCoarsePermission()

    internal fun hasFinePermission(): Boolean =
        ContextCompat.checkSelfPermission(appContext, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    internal fun hasCoarsePermission(): Boolean =
        ContextCompat.checkSelfPermission(appContext, Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    /** "只在本次使用"/"始终允许"? Only used to decide whether to say "去设置里开". */
    fun hasBackgroundPermission(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.Q ||
            ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.ACCESS_BACKGROUND_LOCATION,
            ) == PackageManager.PERMISSION_GRANTED

    private fun Location.toFix(): LocationFix {
        // Location.isMock is API 31+; before that isFromMockProvider. Both are advisory.
        val mock = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            isMock
        } else {
            @Suppress("DEPRECATION")
            isFromMockProvider
        }
        // Prefer wall-clock time for display; elapsedRealtimeNanos for age without clock jumps.
        val wallTime = if (time > 0) time else System.currentTimeMillis()
        val ageFromBoot = (SystemClock.elapsedRealtimeNanos() - elapsedRealtimeNanos) / 1_000_000
        return LocationFix(
            point = GeoPoint(latitude = latitude, longitude = longitude, system = CoordinateSystem.WGS84),
            accuracyMeters = if (hasAccuracy()) accuracy else Float.NaN,
            provider = provider ?: "unknown",
            timestampMillis = (wallTime - ageFromBoot.coerceAtLeast(0L)).coerceAtLeast(0L),
            isMock = mock,
            speedMetersPerSecond = if (hasSpeed()) speed else 0f,
            bearingDegrees = if (hasBearing()) bearing else 0f,
            satellites = satellitesUsed,
        )
    }

    companion object {
        private const val MIN_INTERVAL_MILLIS = 1_000L
        private const val MIN_DISTANCE_METERS = 0f
    }
}

/** [PermissionGate] over the activity's permission state, refreshed by the caller on resume. */
class RuntimePermissionGate(
    private val check: () -> Pair<Boolean, Boolean>,
) : PermissionGate {
    // (fineGranted, coarseGranted) — evaluated lazily each read so a settings change is picked up.
    private val state: () -> Pair<Boolean, Boolean> = check

    override fun status(): LocationPermission {
        val (fine, coarse) = state()
        return when {
            fine -> LocationPermission.GRANTED
            coarse -> LocationPermission.GRANTED_COARSE
            else -> LocationPermission.NOT_REQUESTED
        }
    }

    override val canRequest: Boolean get() = true
}
