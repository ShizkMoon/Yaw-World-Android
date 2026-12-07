package gh.shizkmoon.yawworld.data.run.upload

import gh.shizkmoon.yawworld.data.api.NativeCore
import gh.shizkmoon.yawworld.data.api.NativeProtocol
import gh.shizkmoon.yawworld.data.diagnostics.DiagnosticsLog
import gh.shizkmoon.yawworld.data.run.track.SpeedPerTenSec
import gh.shizkmoon.yawworld.data.run.track.StepsPerTenSec
import gh.shizkmoon.yawworld.data.run.track.TrackSample
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser

/**
 * 同一份上传包体，由 yaw-world-protocol 生成——这是唯一的实现。
 *
 * 把 [RunReportInput] 序列化成 core 的 `ReportInput`（`yaw-world-protocol/src/api/report/mod.rs` 的 serde 形状，
 * camelCase），调 `NativeProtocol.buildRunPacket`，再把返回的 body / envelope / 签名读回
 * [RunReport]。core 不可用（库加载失败）或输入无法表达成 core 的形状时返回 `null`——
 * **没有 Kotlin 回落**：`buildInKotlin` 已在 B-5 删除，调用方（[RunUploadRepository]）把
 * `null` 变成 `UploadResult.Failed`。JVM 单测靠 `yaw-world-protocol/target/debug/protocol.dll`
 * （`app/build.gradle.kts` 把它放进测试 JVM 的 `java.library.path`）走同一个真 core。
 *
 * 序列化只写 core 需要的键，键名与 core 的 `ReportInput` serde 形状同名同大小写；这里显式写出
 * `flagMillis` 与每个窗口的 `id` / `flag`（serde 的缺省值省略它们，见 [requestJson]）。`windows` 是
 * 唯一的形状转换：Kotlin 存的是 `step_freq_json` / `speed_json` 两列行，core 的模型是「一个
 * 10 秒窗口一行、同时驱动两列」，见 [windowsOf]。
 */
internal object CoreRunPacket {

    private const val TAG = "CoreRunPacket"

    /**
     * 用一次 `version()` 探针把「库能不能加载」缓存下来：类初始化失败只会发生一次（第二次是
     * `NoClassDefFoundError`），`runCatching` 收的是 `Throwable`，两种错误都落在里面。
     * 设备上是 `jniLibs` 的 `.so`；JVM 单测是 Gradle 塞进 `java.library.path` 的桌面 DLL。
     */
    private val available: Boolean by lazy {
        runCatching { NativeCore.version() }
            .onFailure { error ->
                DiagnosticsLog.i(TAG, "core unavailable, building packets in Kotlin: " + error.message)
            }
            .isSuccess
    }

    /**
     * 生成一次上传的包体，或 `null`（core 不可用 / core 拒绝了这份输入）。调用方必须把 `null`
     * 当成一次真实的失败，而不是「换个引擎再试」的信号。
     *
     * 拒绝不是一个静默的空包：`error` 一定会进诊断日志，带着 core 自己的句子。
     */
    fun build(input: RunReportInput, rrid: String): RunReport? {
        if (!available) return null
        val request = requestJson(input, rrid)
        if (request == null) {
            DiagnosticsLog.w(TAG, "10-second rows cannot be expressed as core windows; refusing to build")
            return null
        }
        val answer = runCatching { NativeProtocol.buildRunPacket(request) }.getOrElse { error ->
            DiagnosticsLog.w(TAG, "buildRunPacket failed: " + error.message)
            return null
        }
        val packet = runCatching { JsonParser.parseString(answer).asJsonObject }.getOrElse { error ->
            DiagnosticsLog.w(TAG, "buildRunPacket answered non-JSON: " + error.message)
            return null
        }
        packet.get("error")?.let { refusal ->
            DiagnosticsLog.w(TAG, "buildRunPacket refused the input: " + refusal.asString)
            return null
        }
        return runCatching { reportOf(packet, input) }.getOrElse { error ->
            DiagnosticsLog.w(TAG, "buildRunPacket answered an incomplete packet: " + error.message)
            null
        }
    }

    /**
     * `{"rrid":..,"salt5":..,"input":{..}}` — the document `campus_build_run_packet` parses.
     *
     * 与 serde 缺省有三处字面差异：`flagMillis`，以及每个窗口的 `id` / `flag`。serde 缺省把它们
     * 当成 `startMillis`、行号、`flagMillis`；客户端手里是真实的行值，就写出来。`id` 这一处是
     * 必须的：存档行从来没有被赋过 id（线上恒 0），而行号缺省是 core 自己编的，两者并不相等
     * ——不写出去，`step_freq_json` 的 `id` 列就会与存档行不一致。
     *
     * `null` 只有一个原因：10 秒两列行没法写成 core 的窗口列表（见 [windowsOf]）。那种输入
     * core 只能造出与存档行不一致的表，宁可整个失败也不发一份「差不多的包」。
     */
    fun requestJson(input: RunReportInput, rrid: String): String? {
        val windows = windowsOf(input) ?: return null
        val root = JsonObject()
        root.addProperty("rrid", rrid)
        root.addProperty("salt5", RunUploadSigner.SALT5)
        root.add("input", inputJson(input, windows))
        return root.toString()
    }

    private fun inputJson(input: RunReportInput, windows: JsonArray): JsonObject = JsonObject().apply {
        addProperty("uuid", input.uuid)
        addProperty("uid", input.uid)
        addProperty("unid", input.unid)
        addProperty("startMillis", input.startMillis)
        addProperty("stopMillis", input.stopMillis)
        // `null` 与「没给」在 core 里是同一个分支（serde `default`），省略键即可；写成 0 会被
        // 当成「跑了一毫秒」而进 `durationSeconds` 的时钟分支。
        input.runDurationMillis?.let { addProperty("runDurationMillis", it) }
        addProperty("flagMillis", input.flagMillis)
        add("samples", JsonArray().apply { input.samples.forEach { add(sampleJson(it)) } })
        addProperty("distanceMeters", input.distanceMeters)
        addProperty("totalSteps", input.totalSteps)
        addProperty("address", input.address)
        add("fivePoints", JsonArray().apply { input.fivePoints.forEach { add(fivePointJson(it)) } })
        addProperty("geoFencesJson", input.geoFencesJson)
        addProperty("runAreaId", input.runAreaId)
        addProperty("freedomElectronicFence", input.freedomElectronicFence)
        addProperty("selDistance", input.selDistance)
        addProperty("policy", input.policy)
        addProperty("selRunTime", input.selRunTime)
        addProperty("timeIntervalSeconds", input.timeInterval)
        addProperty("complete", input.complete)
        addProperty("unCompleteReason", input.unCompleteReason)
        addProperty("unauthorized", input.unauthorized)
        addProperty("roomId", input.roomId)
        addProperty("themeId", input.themeId)
        addProperty("goalId", input.goalId)
        addProperty("sportType", input.sportType)
        addProperty("weightKg", input.weightKg)
        addProperty("male", input.male)
        add("windows", windows)
        addProperty("unqualifiedRate", input.unqualifiedRate)
        addProperty("openTimeInterval", input.openTimeInterval)
        addProperty("stepBottom", input.stepBottom)
        addProperty("intervalStepModel", input.intervalStepModel)
        addProperty("speedStandard", input.speedStandard)
        addProperty("speedTop", input.speedTop)
        addProperty("stepTop", input.stepTop)
    }

    /**
     * One fix, in the shape `ReportSample` deserialises.
     *
     * 精度与海拔在平台没报时是 `NaN`。JSON 没有 NaN，Gson 也拒绝写它，所以缺测就**省略键**：
     * serde 的 `Option` 缺省是 `None`，core 的 `ReportSample::accuracy` 把它变成 `NaN`（行里写
     * `radius = -1`）、`bd_a_of` 把它变成 `0.0`——与官方对缺测的写法逐位相同。
     */
    private fun sampleJson(sample: TrackSample): JsonObject = JsonObject().apply {
        addProperty("lat", sample.point.latitude)
        addProperty("lng", sample.point.longitude)
        addProperty("timestampMillis", sample.timestampMillis)
        if (sample.accuracyMeters.isFinite()) addProperty("accuracyMeters", sample.accuracyMeters)
        if (sample.altitudeMeters.isFinite()) addProperty("altitudeMeters", sample.altitudeMeters)
        addProperty("satellites", sample.satellites)
        addProperty("rowType", sample.rowType)
        addProperty("startsNewSegment", sample.startsNewSegment)
        // 定位源与屏幕状态也要过去：core 按 `locType` 决定 `bdG` 与坐标的小数位，按 `rowState`
        // 写行的 `state`。这两列缺了，core 造出来的行就与存档里的行不一样。
        addProperty("locType", sample.locType)
        addProperty("rowState", sample.rowState)
        // 步距逐行写：`ReportSample::step_distance` 没有 skip 属性，serde 每行都写这个键，两边
        // 形状必须一致；真机 22 条整场是 0.0，另两条从某一行起锁成一个值。
        addProperty("stepDistance", sample.stepDistanceMeters)
    }

    private fun fivePointJson(point: RunFivePoint): JsonObject = JsonObject().apply {
        addProperty("id", point.id)
        addProperty("name", point.pointName)
        addProperty("gcj02Lat", point.gcj02.latitude)
        addProperty("gcj02Lng", point.gcj02.longitude)
        addProperty("isFixed", point.isFixed)
        addProperty("passed", point.isPass)
        addProperty("position", point.position)
    }

    /**
     * `step_freq_json` / `speed_json` 的两列行 → core 的 `windows`：一行一个 10 秒窗口，
     * `stepsNum` 取步频列，`distance` 取配速列。`id` 只有 >0 才写出去（没排号的行让 core 补行号）；
     * `flag` 原样带过去。存档行从未被赋过 id（线上恒 0），所以缺省分支才是常态。
     *
     * 这个投影**只在能量出同一份行时才成立**，两条都是硬条件，任一条不成立就返回 `null`
     * （→ 上传失败，见文件头）:
     *
     * - 两列必须等长：core 的窗口同时写两行，少一行或多一行都无法表示；
     * - 同一窗口的 `beginTime` / `endTime` / `flag` / `id` 必须两列一致：core 一个窗口只写一组值。
     *
     * 线上两列由 `yaw-world-protocol/src/collect/sampler.rs` / `TrackFabricator` 成对写出，落盘再读回来也保持成对；
     * 这两条用来挡住「存档行自相矛盾」，不是常态分支。核算的代价是一次遍历，换的是「core 产出的
     * 表永远等于存档里的表」。
     */
    private fun windowsOf(input: RunReportInput): JsonArray? {
        val steps = input.stepsPerTenSec
        val speeds = input.speedPerTenSec
        if (steps.size != speeds.size) return null
        val windows = JsonArray()
        for (index in steps.indices) {
            val step: StepsPerTenSec = steps[index]
            val speed: SpeedPerTenSec = speeds[index]
            if (step.beginTime != speed.beginTime || step.endTime != speed.endTime) return null
            if (step.flag != speed.flag || step.id != speed.id) return null
            windows.add(
                JsonObject().apply {
                    addProperty("distance", speed.distance)
                    addProperty("stepsNum", step.stepsNum)
                    addProperty("beginTime", step.beginTime)
                    addProperty("endTime", step.endTime)
                    // `id = 0` 是「还没排号」的行：与旧 Kotlin 链同一条规则——>0 用行自己的，
                    // 否则省略键，让 core 补行号（`window.id.unwrap_or(index + 1)`）。存档行从未
                    // 被赋过 id（线上恒 0），所以缺省分支才是常态。
                    if (step.id > 0) addProperty("id", step.id)
                    addProperty("flag", step.flag)
                },
            )
        }
        return windows
    }

    /**
     * core 的答案 → [RunReport]。`signFields` 是 core 按 `UploadSignEntity` 的声明顺序写的对象，
     * Gson 的 `JsonObject` 保留插入顺序，所以签名用的顺序原样带过来。
     *
     * `distanceMeters` 用输入值，不用 core 回的那个 int：[RunReport.distanceMeters] 一直是
     * `input.distanceMeters`，调用方读到的「本次距离」不能从 `8423.7` 变成 `8423`。
     */
    private fun reportOf(packet: JsonObject, input: RunReportInput): RunReport {
        val fields = LinkedHashMap<String, String>()
        packet.getAsJsonObject("signFields").entrySet().forEach { (key, value) ->
            fields[key] = value.asString
        }
        return RunReport(
            bodyJson = packet.get("body").asString,
            envelopeJson = packet.get("envelope").asString,
            objectKey = packet.get("objectKey").asString,
            signFields = fields,
            originalSign = packet.get("originalSign").asString,
            signature = packet.get("signature").asString,
            locJson = packet.get("locJson").asString,
            distanceMeters = input.distanceMeters,
            durationSeconds = packet.get("durationSeconds").asLong,
        )
    }
}
