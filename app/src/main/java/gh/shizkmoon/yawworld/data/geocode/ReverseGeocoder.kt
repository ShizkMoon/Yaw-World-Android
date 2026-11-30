package gh.shizkmoon.yawworld.data.geocode

import gh.shizkmoon.yawworld.data.api.NativeCore
import gh.shizkmoon.yawworld.data.api.coreAnswer
import gh.shizkmoon.yawworld.data.api.coreRequest
import gh.shizkmoon.yawworld.data.api.textAt
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** 一次逆地理：坐标进，`市` 出；失败空串。实现可以是网络，也可以是测试里的假 provider。 */
fun interface AddressProvider {
    suspend fun reverse(latitude: Double, longitude: Double): String
}

/**
 * `SportRecord.address` 的坐标门限。
 *
 * 官方只有一条来源：高德定位回调里的逆地理结果，`map/gaode/OooO.java:19-29`
 *
 * ```java
 * String str = (lat > 1 && lng > 1)
 *     ? (aMapLocation.getProvince() + aMapLocation.getCity() + aMapLocation.getDistrict())
 *     : "";
 * ```
 *
 * 三段直接首尾拼接、没有分隔符；失败时 `OooOO0O.java:60-71` 不写记录，上传读到的是空串
 * （`RunUploadHelper.java:277-281`）。所以「取不到就写 `""`」是官方的失败态，不是兜底发明。
 *
 * 真机记录里 `address` 存的是「中山市」，只有一个市名：省 + 市 + 区三段拼起来与服务端存的
 * 形态不符（DIFF 报告第 13 条）。所以只取市，取哪一段的规则在 core（`data::geocode`）。
 */
object AddressText {
    /**
     * 官方的坐标门限：`lat > 1 && lng > 1`，否则直接空串。两个来源都吃同一个门限，所以「坐标非法」
     * 在两条路径上的结果一致。（core 的 `data::geocode::usable_coordinate` 是同一个判据。）
     */
    fun usableCoordinate(latitude: Double, longitude: Double): Boolean =
        latitude > 1.0 && longitude > 1.0 && !latitude.isNaN() && !longitude.isNaN()
}

/**
 * 高德 Web 服务 `v3/geocode/regeo`：字段与 SDK 回调同名（`province/city/district`），拼法与官方
 * 逐字相同。key 从 BuildConfig 读，没配就不要实例化这个 provider。
 *
 * 请求本身（URL、`lng,lat` 的顺序、`%.6f`）与响应解析都在 core 的 `source::geocode` 与
 * `data::geocode`。这里只剩协程：core 是阻塞库，调用必须离开 Main。
 */
class AmapAddressProvider(
    private val key: String,
    private val timeoutMillis: Long,
) : AddressProvider {
    override suspend fun reverse(latitude: Double, longitude: Double): String {
        if (key.isEmpty()) return ""
        return withContext(Dispatchers.IO) {
            coreAnswer(
                NativeCore.sourceAmap(
                    coreRequest {
                        addProperty("lat", latitude)
                        addProperty("lng", longitude)
                        addProperty("key", key)
                        addProperty("timeoutMillis", timeoutMillis)
                    },
                ),
            ).textAt("city")
        }
    }
}

/**
 * OpenStreetMap Nominatim `reverse`。它有使用条款：必须带可识别的 User-Agent，且同一来源每秒
 * 最多一次请求，所以这里串一个进程级的节流器。
 *
 * User-Agent 与请求构造在 core；每秒一次的闸门留在这里，因为它是进程级状态，一次 FFI 调用装不下。
 */
class NominatimAddressProvider(
    private val timeoutMillis: Long,
) : AddressProvider {
    override suspend fun reverse(latitude: Double, longitude: Double): String {
        REQUEST_SLOT.await()
        return withContext(Dispatchers.IO) {
            coreAnswer(
                NativeCore.sourceNominatim(
                    coreRequest {
                        addProperty("lat", latitude)
                        addProperty("lng", longitude)
                        addProperty("timeoutMillis", timeoutMillis)
                    },
                ),
            ).textAt("city")
        }
    }

    private companion object {
        /** 一秒一次的礼貌间隔，跨实例共享。 */
        val REQUEST_SLOT = RequestSlot(minIntervalMillis = 1_000L)
    }
}

/** `Mutex` 加时间戳的串行闸门：保证两次请求之间至少隔 [minIntervalMillis]。 */
internal class RequestSlot(private val minIntervalMillis: Long) {
    private val mutex = Mutex()
    private var lastMillis = 0L

    suspend fun await() {
        mutex.withLock {
            val wait = lastMillis + minIntervalMillis - System.currentTimeMillis()
            if (wait > 0L) delay(wait)
            lastMillis = System.currentTimeMillis()
        }
    }
}

/**
 * 逆地理一个坐标，按固定的先后顺序试两个来源：
 *
 * 1. 高德（配了 `AMAP_WEB_KEY` 时）；
 * 2. OpenStreetMap Nominatim。
 *
 * 两个都失败就是空串，与官方「逆地理没成功」的落库结果相同，上传照发不误。总预算
 * [timeoutMillis] 是两个来源**共用**的：第一个花掉的时间从第二个里扣，所以最坏情况也不会超过
 * 一个预算（官方没有这个限制，它是本地 SDK 同步返回；这里必须自己兜）。
 *
 * 两个 provider 都可注入，单测用假 provider 覆盖「高德拿到就返回」「高德空串走 Nominatim」
 * 「都空串」和「超时」四条路径，不打网络。
 */
class ReverseGeocoder(
    private val amap: AddressProvider?,
    private val nominatim: AddressProvider,
    private val timeoutMillis: Long = DEFAULT_TIMEOUT_MILLIS,
) {
    suspend fun resolve(latitude: Double, longitude: Double): String {
        if (!AddressText.usableCoordinate(latitude, longitude)) return ""
        val deadlineNanos = System.nanoTime() + timeoutMillis * 1_000_000L
        if (amap != null) {
            val fromAmap = attempt(amap, latitude, longitude, remainingMillis(deadlineNanos))
            if (fromAmap.isNotEmpty()) return fromAmap
        }
        return attempt(nominatim, latitude, longitude, remainingMillis(deadlineNanos))
    }

    private suspend fun attempt(
        provider: AddressProvider,
        latitude: Double,
        longitude: Double,
        budgetMillis: Long,
    ): String {
        if (budgetMillis <= 0L) return ""
        return withTimeoutOrNull(budgetMillis) {
            try {
                provider.reverse(latitude, longitude)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                ""
            }
        } ?: ""
    }

    private fun remainingMillis(deadlineNanos: Long): Long =
        ((deadlineNanos - System.nanoTime()) / 1_000_000L).coerceAtLeast(0L)

    companion object {
        /** 单次逆地理的墙钟上限（官方是本地 SDK，没有这个上限；这里远低于它「不阻塞上传」的容限）。 */
        const val DEFAULT_TIMEOUT_MILLIS = 4_000L

        /**
         * 生产实现。[amapKey] 为空（或只有空白）时不建高德 provider，直接只用 Nominatim，
         * 少一次必然失败的请求。
         */
        fun create(amapKey: String, timeoutMillis: Long = DEFAULT_TIMEOUT_MILLIS): ReverseGeocoder {
            val trimmed = amapKey.trim()
            return ReverseGeocoder(
                amap = if (trimmed.isEmpty()) null else AmapAddressProvider(trimmed, timeoutMillis),
                nominatim = NominatimAddressProvider(timeoutMillis),
                timeoutMillis = timeoutMillis,
            )
        }
    }
}
