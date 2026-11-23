package com.campusrun.client.data.run.session

import com.campusrun.client.data.location.CoordinateSystem
import com.campusrun.client.data.location.GeoMath
import com.campusrun.client.data.location.GeoPoint
import com.campusrun.client.data.run.track.analysisQueueNum
import com.google.gson.JsonArray
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonParser

/**
 * 判定引擎的替身，只复刻**可观察契约**：跑步钟怎么走、每个入口的出口形状、行里的十一列怎么填。
 *
 * 判定规则（打分制、配速门、围栏、行类型分支、10 秒窗口的边界算法）**不在**这里复刻：它们在
 * `core/src/collect/` 的 Rust 单测与 `core/fixtures/collector_corpus.json` 里有逐字段断言。
 * 控制器单测测的是管道：钟怎么传进去、快照怎么并回会话、落盘与恢复、事件与收尾判定。
 *
 * 假引擎仍然做四件与真引擎同构的算术，因为管道断言离不开它们：跑步钟（暂停冻结、恢复只计到
 * 落盘那一刻）、行时间戳原样回传、`addedMeters` 用同一个 haversine、窗口里给的是差值不是累计值。
 */
class FakeCollectorEngine : RunCollectorEngine {
    var status = RunSessionStatus.IDLE
        private set

    /** 屏幕列：1 亮 / 2 息（超过 60 秒的 3 由引擎单测钉住，控制器只转发）。 */
    var rowState = 1
        private set

    var elapsedMillis = 0L
        private set
    var accumulatedMillis = 0L
        private set
    var distanceMeters = 0.0
        private set
    var sampleCount = 0
        private set
    var wroteWindows = 0
        private set

    /** 每个入口收到的原文（`入口名 to 文档`），用来断言时钟是怎么传进去的。 */
    val calls = mutableListOf<Pair<String, String>>()

    /** false ⇒ 下一次 fix 返回 `SIGNAL` 拒收且不建行，用来覆盖弱信号事件。 */
    var acceptNextFix = true

    /** 非 null 时下一次调用直接抛它，模拟 `.so` 装不上或入口崩了。 */
    var failWith: Throwable? = null

    private var startedAtWall = 0L
    private var runningSince = 0L
    private var timeIntervalSeconds = 0
    private var previous: GeoPoint? = null
    private var resumedSinceLastFix = false
    private var lastSteps = 0L
    private var lastDistance = 0.0
    private var windowStartWall = 0L
    private var nextWindowEnd = WINDOW_MILLIS
    private var tickCount = 0

    override fun begin(requestJson: String): String {
        record("begin", requestJson)
        val json = request(requestJson)
        status = RunSessionStatus.RUNNING
        elapsedMillis = 0L
        accumulatedMillis = 0L
        distanceMeters = 0.0
        sampleCount = 0
        wroteWindows = 0
        rowState = 1
        startedAtWall = json.long("nowWallMillis")
        runningSince = json.long("nowElapsedMillis")
        timeIntervalSeconds = json.int("timeIntervalSeconds")
        previous = null
        resumedSinceLastFix = false
        lastSteps = 0L
        lastDistance = 0.0
        windowStartWall = startedAtWall
        nextWindowEnd = WINDOW_MILLIS
        return snapshotJson().toString()
    }

    override fun restore(requestJson: String): String {
        record("restore", requestJson)
        val json = request(requestJson)
        val now = json.long("nowElapsedMillis")
        status = RunSessionStatus.valueOf(json.string("status") ?: RunSessionStatus.IDLE.name)
        accumulatedMillis = json.long("accumulatedMillis")
        val savedAt = json.long("savedAtElapsedMillis")
        startedAtWall = json.long("startedAtEpochMillis")
        distanceMeters = json.double("distanceMeters")
        timeIntervalSeconds = json.int("timeIntervalSeconds")
        // 落盘那一刻之后的时间不算跑步时间：进程死着的那几分钟不能进 duration。恢复后累计值就是
        // 重建出来的跑步钟，RUNNING 从 `now` 重新起算（与引擎 `Collector::restore` 同形）。
        val survived = if (status == RunSessionStatus.RUNNING) {
            (savedAt - json.long("runningSinceMillis")).coerceAtLeast(0L)
        } else {
            0L
        }
        accumulatedMillis += survived
        elapsedMillis = accumulatedMillis
        val samples = json.getAsJsonArray("samples")
        sampleCount = samples?.size() ?: 0
        // 基线是最后一个**被接收**的行：被拒的行不推进基线（与引擎同一个规则）。
        previous = (samples ?: JsonArray())
            .map { it.asJsonObject }
            .lastOrNull { it.int("rowType") != -1 }
            ?.let { GeoPoint(it.double("lat"), it.double("lng"), CoordinateSystem.GCJ02) }
        rowState = json.int("rowState").takeIf { it > 0 } ?: rowState
        runningSince = if (status == RunSessionStatus.RUNNING) now else 0L
        lastSteps = 0L
        lastDistance = distanceMeters
        wroteWindows = json.getAsJsonArray("stepRows")?.size() ?: 0
        windowStartWall = json.long("nowWallMillis")
        nextWindowEnd = elapsedMillis + WINDOW_MILLIS
        resumedSinceLastFix = status == RunSessionStatus.RUNNING
        return snapshotJson().toString()
    }

    override fun fix(requestJson: String): String {
        record("fix", requestJson)
        val json = request(requestJson)
        advanceClock(json.long("nowElapsedMillis"))
        val point = GeoPoint(json.double("lat"), json.double("lng"), CoordinateSystem.GCJ02)
        // mock 点连行都不建（引擎 `core/src/collect/mod.rs` 的 `REJECTION_MOCK` 分支）：设备上
        // 这是模拟位置提供方塞进来的假点，存进轨迹就污染了记录。
        if (json.boolean("isMock")) {
            val answer = snapshotJson()
            answer.addProperty("appended", false)
            answer.addProperty("rejection", REJECTION_MOCK)
            answer.addProperty("rowType", -1)
            answer.addProperty("addedMeters", 0.0)
            answer.add("row", JsonNull.INSTANCE)
            return answer.toString()
        }
        val accepted = status == RunSessionStatus.RUNNING && acceptNextFix
        if (!accepted) {
            val answer = snapshotJson()
            answer.addProperty("appended", false)
            answer.addProperty("rejection", REJECTION_SIGNAL)
            answer.addProperty("rowType", -1)
            answer.addProperty("addedMeters", 0.0)
            answer.add("row", JsonNull.INSTANCE)
            return answer.toString()
        }
        val hop = previous?.let { GeoMath.distanceMeters(it, point) } ?: 0.0
        val rowType = if (resumedSinceLastFix) 8 else 0
        // 先改状态再造答案：引擎的出口快照是**这一跳之后**的累计值。
        distanceMeters += hop
        sampleCount += 1
        previous = point
        resumedSinceLastFix = false
        val answer = snapshotJson()
        answer.addProperty("appended", true)
        answer.addProperty("rejection", "NONE")
        answer.addProperty("rowType", rowType)
        answer.addProperty("addedMeters", hop)
        answer.add("row", rowJson(json, rowType))
        return answer.toString()
    }

    override fun tick(requestJson: String): String {
        record("tick", requestJson)
        val json = request(requestJson)
        advanceClock(json.long("nowElapsedMillis"))
        // 单测里没有人真的在跑步：超过一小时的拍数只可能是「断言已经失败、ticker 还活着」。
        // 直接抛出来让 `runTest` 立刻红，比静默收尾更可诊断。TICK_BUDGET 同时是虚拟时间的
        // 天花板：真要有用例要跑满一小时以上，先抬这个常量。
        if (++tickCount > TICK_BUDGET) {
            throw IllegalStateException("ticker 在 $TICK_BUDGET 拍后仍在跑，断言应该已经失败")
        }
        val answer = snapshotJson()
        val stepsSoFar = json.long("stepsSoFar")
        if (status != RunSessionStatus.RUNNING || elapsedMillis < nextWindowEnd) {
            answer.addProperty("wroteWindow", false)
            answer.add("row", JsonNull.INSTANCE)
            return answer.toString()
        }
        // 一拍只结一个窗口（与引擎一致：同一拍越过多个边界也只写一行）。
        wroteWindows += 1
        val endWall = json.long("nowWallMillis")
        val beginWall = windowStartWall
        val steps = (stepsSoFar - lastSteps).coerceAtLeast(0L).toInt()
        val distance = distanceMeters - lastDistance
        val queueNum = analysisQueueNum(elapsedMillis / 1_000L, timeIntervalSeconds)
        answer.addProperty("wroteWindow", true)
        answer.add(
            "row",
            JsonObject().apply {
                add(
                    "steps",
                    JsonObject().apply {
                        addProperty("avgDiff", 0f)
                        addProperty("beginTime", beginWall)
                        addProperty("endTime", endWall)
                        addProperty("flag", startedAtWall)
                        addProperty("id", wroteWindows)
                        addProperty("maxDiff", 0f)
                        addProperty("minDiff", 1000f)
                        addProperty("queueNum", queueNum)
                        addProperty("state", 0)
                        addProperty("stepsNum", steps)
                    },
                )
                add(
                    "speed",
                    JsonObject().apply {
                        addProperty("beginTime", beginWall)
                        addProperty("distance", distance)
                        addProperty("endTime", endWall)
                        addProperty("flag", startedAtWall)
                        addProperty("id", 0)
                        addProperty("queueNum", queueNum)
                        addProperty("state", 0)
                    },
                )
            },
        )
        lastSteps = stepsSoFar
        lastDistance = distanceMeters
        windowStartWall = endWall
        nextWindowEnd = elapsedMillis + WINDOW_MILLIS
        return answer.toString()
    }

    override fun screenState(requestJson: String): String {
        record("screen-state", requestJson)
        val json = request(requestJson)
        val off = json.get("screenOff")?.asBoolean ?: false
        rowState = maxOf(rowState, if (off) 2 else 1)
        return snapshotJson().toString()
    }

    override fun pause(requestJson: String): String {
        record("pause", requestJson)
        advanceClock(request(requestJson).long("nowElapsedMillis"))
        accumulatedMillis = elapsedMillis
        runningSince = 0L
        status = RunSessionStatus.PAUSED
        return snapshotJson().toString()
    }

    override fun resume(requestJson: String): String {
        record("resume", requestJson)
        val now = request(requestJson).long("nowElapsedMillis")
        runningSince = now
        status = RunSessionStatus.RUNNING
        resumedSinceLastFix = true
        return snapshotJson().toString()
    }

    override fun finish(requestJson: String): String {
        record("finish", requestJson)
        advanceClock(request(requestJson).long("nowElapsedMillis"))
        accumulatedMillis = elapsedMillis
        runningSince = 0L
        status = RunSessionStatus.FINISHED
        return snapshotJson().toString()
    }

    /** 收到的原文里最后一个入口名（测试读调用顺序用）。 */
    fun entryNames(): List<String> = calls.map { it.first }

    private fun advanceClock(now: Long) {
        // 起跑瞬间的 `elapsedRealtime` 可以是 0，所以判据只能是状态，不能是 `runningSince == 0`。
        if (status == RunSessionStatus.RUNNING) {
            elapsedMillis = accumulatedMillis + (now - runningSince).coerceAtLeast(0L)
        }
    }

    private fun record(entry: String, document: String) {
        failWith?.let { error ->
            failWith = null
            throw error
        }
        calls += entry to document
    }

    private fun request(document: String): JsonObject = JsonParser.parseString(document).asJsonObject

    private fun snapshotJson(): JsonObject = JsonObject().apply {
        addProperty("status", status.name)
        addProperty("elapsedMillis", elapsedMillis)
        addProperty("accumulatedMillis", accumulatedMillis)
        addProperty("distanceMeters", distanceMeters)
        addProperty("sampleCount", sampleCount)
        addProperty("windowRows", wroteWindows)
        addProperty("rowState", rowState)
    }

    /** 十一键的出口行：引擎写什么键，这里就写什么键（`bdG` / `speed` 由报文层派生，不在行里）。 */
    private fun rowJson(fix: JsonObject, rowType: Int): JsonObject = JsonObject().apply {
        addProperty("lat", fix.double("lat"))
        addProperty("lng", fix.double("lng"))
        addProperty("timestampMillis", fix.long("timestampMillis"))
        add("accuracyMeters", fix.get("accuracyMeters") ?: JsonNull.INSTANCE)
        add("altitudeMeters", fix.get("altitudeMeters") ?: JsonNull.INSTANCE)
        addProperty("satellites", fix.int("satellites"))
        addProperty("rowType", rowType)
        addProperty("startsNewSegment", rowType == 8)
        addProperty("locType", if (fix.string("provider") == "gps") 1 else 4)
        addProperty("rowState", rowState)
        addProperty("stepDistance", 0.0)
    }

    private fun JsonObject.string(key: String): String? =
        get(key)?.takeIf { it.isJsonPrimitive }?.asString

    private fun JsonObject.long(key: String): Long = get(key)?.asLong ?: 0L

    private fun JsonObject.int(key: String): Int = get(key)?.asInt ?: 0

    private fun JsonObject.double(key: String): Double = get(key)?.asDouble ?: 0.0

    private fun JsonObject.boolean(key: String): Boolean = get(key)?.asBoolean ?: false

    private fun JsonObject.getAsJsonArray(key: String): JsonArray? = get(key) as? JsonArray

    private companion object {
        const val WINDOW_MILLIS = 10_000L
        /** 一小时的拍数；超过它说明测试已经失败，会话得自己收掉（见 [tick]）。 */
        const val TICK_BUDGET = 3_600
    }
}
