package gh.shizkmoon.yawworld.data.location

import gh.shizkmoon.yawworld.data.geo.CoordinateSystem
import gh.shizkmoon.yawworld.data.geo.GeoPoint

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
 * Sampling policy: one GPS fix per 5 s, no minimum distance, matching the official client's 高德
 * `AMapLocationClientOption.setInterval(5000L)` (`com/zjwh/map/gaode/Oooo0.java:102` and the run
 * providers `p011o00Ooooo/o000O0Oo.java:105` / `p024o00Ooooo/o000O0Oo.java:105`). The official
 * option set has no fastest-interval knob — `setInterval` is the only cadence setting — and no
 * minimum-distance filtering; the filter that removes jitter lives in the run tracker, not here.
 *
 * The cadence is a constant of the registration, not of the provider instance: [start] builds a
 * fresh request every time, so 暂停→继续 / screen resume / service rebuild all re-register at the
 * same 5 s. The official client has the same shape — `OooOO0.OooO0o(...)` only calls
 * `setLocationOption` when it constructs the client, and `startLocation()` afterwards reuses that
 * option set, so a restart never changes the interval either.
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
     *
     * 这个计数同时是收点打分制（`core/src/collect/score.rs` 的 `satellite_points`）的 `countTier` 输入。它会在
     * 无 GNSS 硬件、只有网络定位、测试夹具、冷启动尚未收到 `GnssStatus` 回调时保持 0，而 0 落
     * `<3` 一档、0 分。这是「拿不到就按最差算」的直接后果：上传行里的 `count` 也是 0，官方在
     * 那个场景同样无从填出真实卫星数 —— 不是这里少采了一个可以采的量。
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
     *
     * Deliberately not [LOCATION_INTERVAL_MILLIS]: the official client has the same split — the
     * 5 s interval applies to the continuous providers (`Oooo0`, `o000O0Oo`), while the single-shot
     * paths use `setOnceLocation(true)` (`OooO` at `com/zjwh/map/gaode/OooO.java:58-59`,
     * `OooO0OO.java:24`), where `setInterval` is not consulted at all (none of them call it).
     * Tightening this button to 5 s would make a manual refresh sit unused behind the ongoing
     * registration, so it stays a one-fix request.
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
        val locationRequest = LocationRequest.Builder(LOCATION_INTERVAL_MILLIS)
            .setQuality(LocationRequest.QUALITY_HIGH_ACCURACY)
            .setMinUpdateIntervalMillis(LOCATION_INTERVAL_MILLIS)
            // 0 = 不攒批：高德 setInterval(5000) 是每 5 秒回调一次，不是把 5 秒内的点批量交付。
            .setMaxUpdateDelayMillis(0L)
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
            LOCATION_INTERVAL_MILLIS,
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
        // Ellipsoidal (WGS-84) height, the same quantity AMapLocation.getAltitude() hands the
        // official client: the 高德 SDK is a wrapper over the platform GNSS provider, and the
        // official app copies that value verbatim into `MyLocation.bdA`. Whether 高德 applies a
        // geoid correction on top is inside the closed-source SDK and cannot be proven from the
        // dex; the platform's own `Location.altitude` is the closest honest source available.
        val altitude = if (hasAltitude()) altitude else Double.NaN
        return LocationFix(
            point = GeoPoint(
                latitude = latitude,
                longitude = longitude,
                system = CoordinateSystem.WGS84,
                altitudeMeters = altitude,
            ),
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
        /**
         * 官方高德 `AMapLocationClientOption.setInterval(5000L)`：5 秒一个点。
         *
         * business dex 里 `setInterval` 只出现三次，且全是 5000：地图/选点
         * `com/zjwh/map/gaode/Oooo0.java:102`、跑步 `p011o00Ooooo/o000O0Oo.java:105` 与
         * `p024o00Ooooo/o000O0Oo.java:105`（两套跑步 provider，当前构建用哪个取决于 entry）。
         * 最后一次调用的位置都在 `startLocation()` 之前，之后停/启只调 `startLocation()` /
         * `stopLocation()`，不会改选项，所以**暂停、恢复、重建 service 都不会把间隔改回别的值**。
         *
         * 单次定位 `OooO.java:58-59`（`Battery_Saving` + `setOnceLocation(true)`）与地图单点
         * `OooO0OO.java:24` 不调 `setInterval`，一次性请求不受这个间隔约束。
         *
         * 全 dex 没有 `setMinTime` / `setFastestInterval` / `setSmallestDisplacement`（grep 为空），
         * 官方没有「最快间隔」和「最小位移」两个对应项，所以这里只对齐间隔，位移保持 0。
         */
        internal const val LOCATION_INTERVAL_MILLIS = 5_000L

        /** 官方选项里没有最小位移过滤（只靠 `isValidPoint` 判坐标相等），所以是 0。 */
        internal const val MIN_DISTANCE_METERS = 0f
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
