package com.campusrun.client.data.location

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request

/** 一次逆地理：坐标进，`省+市+区` 出；失败空串。实现可以是网络，也可以是测试里的假 provider。 */
fun interface AddressProvider {
    suspend fun reverse(latitude: Double, longitude: Double): String
}

/**
 * `SportRecord.address` 的拼装与坐标门限，官方口径的两条纯函数。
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
 */
object AddressText {
    /**
     * 官方的坐标门限：`lat > 1 && lng > 1`，否则直接空串。两个来源都吃同一个门限，所以「坐标非法」
     * 在两条路径上的结果一致。
     */
    fun usableCoordinate(latitude: Double, longitude: Double): Boolean =
        latitude > 1.0 && longitude > 1.0 && !latitude.isNaN() && !longitude.isNaN()

    /**
     * 高德 `regeocode` 响应 → `province + city + district`。
     *
     * `status != "1"` 或 `regeocode` 缺失即失败（与官方 `errorCode != 0` 同义）。三个字段缺哪个就
     * 少拼哪个，但直辖市两个字段同值**不**去重，官方也是原样拼接（会得到「北京市北京市海淀区」）。
     */
    fun fromAmap(root: JsonObject?): String {
        if (root == null || root.string("status") != "1") return ""
        val component = root.obj("regeocode")?.obj("addressComponent") ?: return ""
        return component.string("province") +
            component.string("city") +
            component.string("district")
    }

    /**
     * OpenStreetMap Nominatim `reverse` 响应 → `省+市+区`。
     *
     * Nominatim 的 `address` 是一张按层级命名的键表，同一层级在不同地方用不同的键（市可能是
     * `city` 也可能是 `municipality`，县是 `county`，镇是 `town`，街道是 `suburb`）。所以不能
     * 「省键一组、市键一组、区键一组」各取一个：`county` 会既当市又当区，缺 `city` 的县就会拼成
     * 「省镇县」。这里按行政层级从大到小走一张有序键表，最多取三段，相邻同值只留一段——那是数据源
     * 把同一个地名放了两次，与高德两个字段的拼接不是一回事。三段都空时退 `display_name` 的第一段，
     * 再不行就空串。
     */
    fun fromNominatim(root: JsonObject?): String {
        val address = root?.obj("address") ?: return ""
        val text = StringBuilder()
        var previous = ""
        var segments = 0
        for (key in NOMINATIM_HIERARCHY) {
            if (segments == MAX_SEGMENTS) break
            val value = address.string(key)
            if (value.isEmpty() || value == previous) continue
            text.append(value)
            previous = value
            segments++
        }
        if (text.isNotEmpty()) return text.toString()
        return root.string("display_name").substringBefore(',').trim()
    }

    /**
     * 从大到小的层级键表：省 → 市 → 县/镇 → 区/街道。前三个非空且相邻不同者就是「省市区」。
     */
    private val NOMINATIM_HIERARCHY = listOf(
        "state", "province", "region",
        "city", "municipality", "county", "town", "village",
        "district", "city_district", "suburb", "quarter", "neighbourhood",
    )

    /** 官方只拼三段 `province + city + district`，这里取同样多的层。 */
    private const val MAX_SEGMENTS = 3
}

/** `JsonObject` 的取字符串：缺键、`null`、非字符串都当空串，不抛。 */
private fun JsonObject.string(key: String): String {
    val value = get(key) ?: return ""
    if (value.isJsonNull || !value.isJsonPrimitive) return ""
    return value.asString.trim()
}

private fun JsonObject.obj(key: String): JsonObject? {
    val value = get(key) ?: return null
    return if (value.isJsonObject) value.asJsonObject else null
}

/**
 * 高德 Web 服务 `v3/geocode/regeo`：字段与 SDK 回调同名（`province/city/district`），拼法与官方
 * 逐字相同。key 从 BuildConfig 读，没配就不要实例化这个 provider。
 */
class AmapAddressProvider(
    private val key: String,
    private val client: OkHttpClient,
) : AddressProvider {
    override suspend fun reverse(latitude: Double, longitude: Double): String {
        if (key.isEmpty()) return ""
        val url = ReverseGeocoder.AMAP_REVERSE_URL.toHttpUrl().newBuilder()
            .addQueryParameter("key", key)
            .addQueryParameter("location", String.format(Locale.ROOT, "%.6f,%.6f", longitude, latitude))
            .build()
        return AddressText.fromAmap(fetchJson(client, url.toString(), userAgent = null))
    }
}

/**
 * OpenStreetMap Nominatim `reverse`。它有使用条款：必须带可识别的 User-Agent，且同一来源每秒
 * 最多一次请求，所以这里串一个进程级的节流器。
 */
class NominatimAddressProvider(
    private val client: OkHttpClient,
) : AddressProvider {
    override suspend fun reverse(latitude: Double, longitude: Double): String {
        REQUEST_SLOT.await()
        val url = ReverseGeocoder.NOMINATIM_REVERSE_URL.toHttpUrl().newBuilder()
            .addQueryParameter("format", "jsonv2")
            .addQueryParameter("lat", String.format(Locale.ROOT, "%.6f", latitude))
            .addQueryParameter("lon", String.format(Locale.ROOT, "%.6f", longitude))
            .addQueryParameter("accept-language", "zh-CN")
            .build()
        return AddressText.fromNominatim(fetchJson(client, url.toString(), USER_AGENT))
    }

    private companion object {
        /** Nominatim 的条款要求可识别的 UA；不带任何账号信息。 */
        const val USER_AGENT = "campusrun-android/0.5.0 (reverse geocode)"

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

/** 建请求、拿 JSON；非 2xx、空体、解析失败都是 `null`（调用方把它当「这次没有地址」）。 */
private suspend fun fetchJson(client: OkHttpClient, url: String, userAgent: String?): JsonObject? =
    withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .apply { if (userAgent != null) header("User-Agent", userAgent) }
            .get()
            .build()
        try {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@withContext null
                val body = response.body?.string() ?: return@withContext null
                JsonParser.parseString(body).takeIf { it.isJsonObject }?.asJsonObject
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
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
        const val AMAP_REVERSE_URL = "https://restapi.amap.com/v3/geocode/regeo"
        const val NOMINATIM_REVERSE_URL = "https://nominatim.openstreetmap.org/reverse"

        /** 单次逆地理的墙钟上限（官方是本地 SDK，没有这个上限；这里远低于它「不阻塞上传」的容限）。 */
        const val DEFAULT_TIMEOUT_MILLIS = 4_000L

        /**
         * 生产实现。[amapKey] 为空（或只有空白）时不建高德 provider，直接只用 Nominatim，
         * 少一次必然失败的请求。
         */
        fun create(amapKey: String, timeoutMillis: Long = DEFAULT_TIMEOUT_MILLIS): ReverseGeocoder {
            val client = OkHttpClient.Builder()
                .connectTimeout(timeoutMillis, TimeUnit.MILLISECONDS)
                .readTimeout(timeoutMillis, TimeUnit.MILLISECONDS)
                .callTimeout(timeoutMillis, TimeUnit.MILLISECONDS)
                .build()
            val trimmed = amapKey.trim()
            return ReverseGeocoder(
                amap = if (trimmed.isEmpty()) null else AmapAddressProvider(trimmed, client),
                nominatim = NominatimAddressProvider(client),
                timeoutMillis = timeoutMillis,
            )
        }
    }
}
