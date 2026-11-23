package com.campusrun.client.data.run.session

import com.campusrun.client.data.api.NativeCore
import com.campusrun.client.data.location.CoordinateSystem
import com.campusrun.client.data.location.GeoPoint
import com.campusrun.client.data.location.LocationFix
import com.campusrun.client.data.run.track.SpeedPerTenSec
import com.campusrun.client.data.run.track.StepsPerTenSec
import com.campusrun.client.data.run.track.TenSecondRows
import com.campusrun.client.data.run.track.TrackSample
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonParser

/**
 * 跑步判定层（Rust，`core/src/collect/mod.rs`）在客户端侧的接口：一个 JSON 文档进，一个出来。
 *
 * 接口存在是为了让 JVM 单测能驱动 [RunSessionController] 而不加载 `.so`。任何实现都必须与引擎
 * 同一份契约，而契约本身已经钉死：`core/fixtures/collector_corpus.json` 是迁移前 Kotlin 判定层
 * 生成的语料，`core/tests/collector_corpus.rs` 逐字段重放，11 个场景逐位一致。
 *
 * 钟由调用方传（`SystemClock.elapsedRealtime()` 与 `System.currentTimeMillis()`），引擎不读平台钟。
 */
interface RunCollectorEngine {
    fun begin(requestJson: String): String

    fun restore(requestJson: String): String

    fun fix(requestJson: String): String

    fun tick(requestJson: String): String

    fun screenState(requestJson: String): String

    fun pause(requestJson: String): String

    fun resume(requestJson: String): String

    fun finish(requestJson: String): String
}

/**
 * 打分制判否的原因码之一（`core/src/collect/score.rs` 的 `REJECTION_SIGNAL`）。分数不够、
 * 星数/精度不达标都是这个码，所以它只决定「发一次弱信号事件」，不代表唯一原因。
 */
const val REJECTION_SIGNAL = "SIGNAL"

/** `FixAnswer.rejection` 里 mock 点的原因码（`core/src/collect/mod.rs` 的 `REJECTION_MOCK`）。 */
const val REJECTION_MOCK = "MOCK"

/** 真实现：八个入口都是 `NativeCore` 的同名 external。 */
object NativeRunCollector : RunCollectorEngine {
    override fun begin(requestJson: String): String = NativeCore.collectorBegin(requestJson)

    override fun restore(requestJson: String): String = NativeCore.collectorRestore(requestJson)

    override fun fix(requestJson: String): String = NativeCore.collectorFix(requestJson)

    override fun tick(requestJson: String): String = NativeCore.collectorTick(requestJson)

    override fun screenState(requestJson: String): String = NativeCore.collectorScreenState(requestJson)

    override fun pause(requestJson: String): String = NativeCore.collectorPause(requestJson)

    override fun resume(requestJson: String): String = NativeCore.collectorResume(requestJson)

    override fun finish(requestJson: String): String = NativeCore.collectorFinish(requestJson)
}

/**
 * 引擎发布的跑步状态（任何入口的出口都带一份）。
 *
 * [rowState] 是行里的屏幕列：1 亮屏 / 2 息屏 / 3 息屏超过 60 秒，一场内单调。它随会话落盘，因为
 * 最后一行可能比最后一次息屏广播更早。
 */
data class CollectorSnapshot(
    val status: RunSessionStatus,
    val elapsedMillis: Long,
    val accumulatedMillis: Long,
    val distanceMeters: Double,
    val rowState: Int,
)

/** 一个定位点的答案：这一行、它算不算进轨迹、以及这一跳加了多少米。 */
data class CollectorFix(
    val snapshot: CollectorSnapshot,
    val appended: Boolean,
    val rejection: String,
    val rowType: Int,
    val addedMeters: Double,
    /** `null` 只有两种情况：mock 点（引擎不建行）与「当时没在跑」。 */
    val row: TrackSample?,
)

/** 计时器一拍的答案：窗口关闭时带出这一对行。 */
data class CollectorTick(
    val snapshot: CollectorSnapshot,
    val wroteWindow: Boolean,
    val row: TenSecondRows?,
)

/**
 * 请求文档与答案的 JSON 编织，全部集中在这里。
 *
 * 请求的键名与 `core/src/collect/mod.rs` 的 serde 结构同名同大小写（那里 `rename_all =
 * "camelCase"`）；答案的键名同理。坐标一律 GCJ-02：`LocationFix.gcj02` 是适配层的转换结果，
 * 引擎不做基准变换。
 */
object CollectorJson {
    fun begin(
        nowElapsedMillis: Long,
        nowWallMillis: Long,
        timeIntervalSeconds: Int,
        fence: List<GeoPoint>?,
    ): String = JsonObject().apply {
        addProperty("nowElapsedMillis", nowElapsedMillis)
        addProperty("nowWallMillis", nowWallMillis)
        addProperty("timeIntervalSeconds", timeIntervalSeconds)
        add("fence", fence?.let { ring -> JsonArray().apply { ring.forEach { add(vertex(it)) } } } ?: JsonNull.INSTANCE)
    }.toString()

    /**
     * 进程死亡后的重建文档：会话本身 + 已落盘的行 + 两个钟。
     *
     * `stepsSoFar` 给 0：传感器随进程一起没了，恢复后从零重新计数，与官方重建后重新订阅同形。
     */
    fun restore(state: RunSessionState, nowElapsedMillis: Long, nowWallMillis: Long): String =
        JsonObject().apply {
            addProperty("nowElapsedMillis", nowElapsedMillis)
            addProperty("nowWallMillis", nowWallMillis)
            addProperty("status", state.status.name)
            addProperty("accumulatedMillis", state.accumulatedMillis)
            addProperty("runningSinceMillis", state.runningSinceMillis)
            addProperty("savedAtElapsedMillis", state.savedAtElapsedMillis)
            addProperty("startedAtEpochMillis", state.startedAtEpochMillis)
            addProperty("distanceMeters", state.distanceMeters)
            addProperty("stepsSoFar", 0L)
            addProperty("timeIntervalSeconds", state.launch.timeIntervalSeconds)
            addProperty("rowState", state.rowState)
            add("fence", fenceRing(state.launch.geoFencesJson)?.let { ring ->
                JsonArray().apply { ring.forEach { add(vertex(it)) } }
            } ?: JsonNull.INSTANCE)
            add("samples", JsonArray().apply { state.samples.forEach { add(sample(it)) } })
            add("stepRows", JsonArray().apply { state.stepsPerTenSec.forEach { add(GSON.toJsonTree(it)) } })
            add("speedRows", JsonArray().apply { state.speedPerTenSec.forEach { add(GSON.toJsonTree(it)) } })
        }.toString()

    fun fix(nowElapsedMillis: Long, fix: LocationFix): String {
        val point = fix.gcj02
        return JsonObject().apply {
            addProperty("nowElapsedMillis", nowElapsedMillis)
            addProperty("lat", point.latitude)
            addProperty("lng", point.longitude)
            addProperty("timestampMillis", fix.timestampMillis)
            add("accuracyMeters", number(fix.accuracyMeters.takeIf { it.isFinite() }))
            // `LocationFix` 没有海拔字段（`TrackSample.altitudeMeters` 也一直写 NaN），照实给 null。
            add("altitudeMeters", JsonNull.INSTANCE)
            addProperty("satellites", fix.satellites)
            addProperty("provider", fix.provider)
            addProperty("speedMetersPerSecond", fix.speedMetersPerSecond)
            addProperty("isMock", fix.isMock)
        }.toString()
    }

    fun tick(
        nowElapsedMillis: Long,
        nowWallMillis: Long,
        stepsSoFar: Long,
        timeIntervalSeconds: Int,
    ): String = JsonObject().apply {
        addProperty("nowElapsedMillis", nowElapsedMillis)
        addProperty("nowWallMillis", nowWallMillis)
        addProperty("stepsSoFar", stepsSoFar)
        addProperty("timeIntervalSeconds", timeIntervalSeconds)
    }.toString()

    fun screen(off: Boolean, nowWallMillis: Long): String = JsonObject().apply {
        addProperty("screenOff", off)
        addProperty("nowWallMillis", nowWallMillis)
    }.toString()

    /** pause / resume / finish 共用的文档：只有跑步钟。 */
    fun now(nowElapsedMillis: Long): String = JsonObject().apply {
        addProperty("nowElapsedMillis", nowElapsedMillis)
    }.toString()

    /** `{"error":..}` 或解析失败都返回 null：调用方自己决定怎么退。 */
    fun snapshot(answer: String): CollectorSnapshot? = answerObject(answer)?.let { json ->
        CollectorSnapshot(
            status = RunSessionStatus.valueOf(json.string("status") ?: return null),
            elapsedMillis = json.long("elapsedMillis"),
            accumulatedMillis = json.long("accumulatedMillis"),
            distanceMeters = json.double("distanceMeters"),
            rowState = json.int("rowState"),
        )
    }

    fun fixAnswer(answer: String, fix: LocationFix): CollectorFix? {
        val json = answerObject(answer) ?: return null
        val snapshot = snapshot(answer) ?: return null
        return CollectorFix(
            snapshot = snapshot,
            appended = json.boolean("appended"),
            rejection = json.string("rejection") ?: "NONE",
            rowType = json.int("rowType"),
            addedMeters = json.double("addedMeters"),
            row = json.objectOrNull("row")?.let { row ->
                // 引擎不写 `provider` / `speedMetersPerSecond`：它们只参与收点打分，不是行上的列。
                // 落盘的行要能重新喂回引擎（`restore` 的 `samples`），两列照收到的 fix 补齐。
                trackSample(row, fix.provider, fix.speedMetersPerSecond)
            },
        )
    }

    fun tickAnswer(answer: String): CollectorTick? {
        val json = answerObject(answer) ?: return null
        val snapshot = snapshot(answer) ?: return null
        val wrote = json.boolean("wroteWindow")
        val row = json.objectOrNull("row")
        return CollectorTick(
            snapshot = snapshot,
            wroteWindow = wrote && row != null,
            row = row?.let {
                TenSecondRows(
                    steps = listOf(GSON.fromJson(it.get("steps"), StepsPerTenSec::class.java)),
                    speeds = listOf(GSON.fromJson(it.get("speed"), SpeedPerTenSec::class.java)),
                )
            },
        )
    }

    /**
     * `geoFencesJson` 的第一个环（GCJ-02 的 `glat/glng`），没有环或格式不认识时 null。
     *
     * 服务器回的每个顶点同时带两套基准：`glat/glng` 是 GCJ-02，`lat/lng` 是原始 BD-09。判定必须用
     * GCJ-02 —— 用另一套会把每个跑者整体挪 600 米开外（`RunFence` 的说明）。
     */
    fun fenceRing(geoFencesJson: String): List<GeoPoint>? {
        if (geoFencesJson.isBlank()) return null
        val root = runCatching { JsonParser.parseString(geoFencesJson) }.getOrNull() as? JsonArray ?: return null
        val points = root.firstOrNull()?.asJsonObject?.get("points") as? JsonArray ?: return null
        val ring = points.mapNotNull { vertex ->
            val json = vertex.asJsonObject
            val lat = json.optionalDouble("glat") ?: return@mapNotNull null
            val lng = json.optionalDouble("glng") ?: return@mapNotNull null
            GeoPoint(lat, lng, CoordinateSystem.GCJ02)
        }
        // 引擎要求「首点不重复」，服务器给的就是不重复的环；不足三个顶点等于没有围栏。
        return ring.takeIf { it.size >= 3 }
    }

    private val GSON = com.google.gson.Gson()

    private fun vertex(point: GeoPoint): JsonArray = JsonArray().apply {
        add(point.latitude)
        add(point.longitude)
    }

    /** 一行 `ReportSample`：十一键，`bdG` 与 `speed` 是报文层派生的，不在文档里。 */
    private fun sample(sample: TrackSample): JsonObject = JsonObject().apply {
        addProperty("lat", sample.point.latitude)
        addProperty("lng", sample.point.longitude)
        addProperty("timestampMillis", sample.timestampMillis)
        add("accuracyMeters", number(sample.accuracyMeters.takeIf { it.isFinite() }))
        add("altitudeMeters", sample.altitudeMeters.takeIf { it.isFinite() }?.let { com.google.gson.JsonPrimitive(it) } ?: JsonNull.INSTANCE)
        addProperty("satellites", sample.satellites)
        addProperty("rowType", sample.rowType)
        addProperty("startsNewSegment", sample.startsNewSegment)
        addProperty("locType", sample.locType)
        addProperty("rowState", sample.rowState)
        addProperty("stepDistance", sample.stepDistanceMeters)
    }

    private fun trackSample(row: JsonObject, provider: String, speedMetersPerSecond: Float): TrackSample =
        TrackSample(
            point = GeoPoint(row.double("lat"), row.double("lng"), CoordinateSystem.GCJ02),
            timestampMillis = row.long("timestampMillis"),
            accuracyMeters = row.optionalDouble("accuracyMeters")?.toFloat() ?: Float.NaN,
            altitudeMeters = row.optionalDouble("altitudeMeters") ?: Double.NaN,
            startsNewSegment = row.boolean("startsNewSegment"),
            satellites = row.int("satellites"),
            provider = provider,
            speedMetersPerSecond = speedMetersPerSecond,
            rowType = row.int("rowType"),
            locType = row.int("locType"),
            rowState = row.int("rowState"),
            stepDistanceMeters = row.double("stepDistance"),
        )

    private fun number(value: Number?): JsonElement =
        if (value == null) JsonNull.INSTANCE else com.google.gson.JsonPrimitive(value)

    private fun answerObject(answer: String): JsonObject? {
        val json = runCatching { JsonParser.parseString(answer) }.getOrNull() as? JsonObject ?: return null
        return json.takeIf { !it.has("error") }
    }

    private fun JsonObject.string(key: String): String? =
        get(key)?.takeIf { it.isJsonPrimitive }?.asString

    private fun JsonObject.long(key: String): Long = get(key)?.asLong ?: 0L

    private fun JsonObject.int(key: String): Int = get(key)?.asInt ?: 0

    private fun JsonObject.double(key: String): Double = get(key)?.asDouble ?: 0.0

    private fun JsonObject.boolean(key: String): Boolean = get(key)?.asBoolean ?: false

    private fun JsonObject.objectOrNull(key: String): JsonObject? =
        get(key)?.takeIf { it.isJsonObject }?.asJsonObject

    private fun JsonObject.optionalDouble(key: String): Double? =
        get(key)?.takeIf { it.isJsonPrimitive }?.asDouble
}
