package gh.shizkmoon.yawworld.data.run.upload

import gh.shizkmoon.yawworld.data.api.NativeCore
import gh.shizkmoon.yawworld.data.api.NativeProtocol
import gh.shizkmoon.yawworld.data.api.coreAnswer
import gh.shizkmoon.yawworld.data.api.coreRequest
import gh.shizkmoon.yawworld.data.diagnostics.DiagnosticsLog
import gh.shizkmoon.yawworld.data.run.track.RunUploadSnapshot
import gh.shizkmoon.yawworld.data.run.track.SavedRun
import gh.shizkmoon.yawworld.data.run.track.TrackCodec
import gh.shizkmoon.yawworld.data.run.track.UploadState
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.security.MessageDigest

/** One checkpoint as the server sent it (GCJ-02) plus whether this run reached it. */
data class RunFivePoint(
    val id: Int,
    val pointName: String,
    val gcj02: gh.shizkmoon.yawworld.data.geo.GeoPoint,
    val isFixed: Boolean,
    val isPass: Boolean,
    /** Index in the server's `pointsResModels[]`; `FivePoint.compareTo` orders the run by it. */
    val position: Int,
)

/** The artifacts of one upload, produced together so they cannot disagree. */
data class RunReport(
    val bodyJson: String,
    val envelopeJson: String,
    val objectKey: String,
    val signFields: Map<String, String>,
    val originalSign: String,
    val signature: String,
    val locJson: String,
    val distanceMeters: Double,
    val durationSeconds: Long,
    /** 包体由它算出的输入文档（core 的 `reportInput`），诊断导出读。 */
    val reportInput: com.google.gson.JsonObject? = null,
)

/**
 * The upload packet of `POST api/v70260/runnings/save/record` — one door over core, from the
 * stored run to the finished packet.
 *
 * The whole builder used to live here in Kotlin (`buildInKotlin`, 900+ lines, deleted at B-5),
 * then as a `RunReportInput` projection over core (`CoreRunPacket`/`RunReportBuilder`, deleted
 * here): every surviving piece of that chain — the snapshot mint's two clock rules
 * (`stopWallClockMillis`, `flagStamp`), the field mapping, the two-column row merge — is
 * `yaw-world-protocol/src/api/report/savedrun.rs` now, and this object is the glue: serialise the
 * run through [TrackCodec]'s own disk codec (the one shape both sides already agree on), call
 * [NativeCore.savedRunPacket], read the packet back.
 *
 * The wire-format rules (datum contract, the 31 signed keys, the 11 envelope keys, the MET table)
 * are documented where they are implemented — `yaw-world-protocol/src/api/report/` — each pinned
 * by `cargo test`.
 */
object SavedRunPackets {
    private const val TAG = "SavedRunPackets"

    /**
     * 判定门，注入以便 JVM 单测在桌面 DLL 下走真 core（与 [NativeCore.savedRunPacket] 同一
     * 请求/应答契约）。core 不可用时整次建包失败——**没有 Kotlin 回落**：同一份报文两处实现
     * 会静默分叉，调用方把 `null` 变成上传失败。
     */
    internal var door: (String) -> String = { input -> NativeProtocol.savedRunPacket(input) }

    /** 用一次 `version()` 探针把「库能不能加载」缓存下来（与原 CoreRunPacket 同一读法）。 */
    private val available: Boolean by lazy {
        runCatching { NativeCore.version() }
            .onFailure { error -> DiagnosticsLog.i(TAG, "core unavailable: " + error.message) }
            .isSuccess
    }

    /** One door answer: the packet, the input document it was built from, and a minted snapshot. */
    data class SavedPacket(
        val report: RunReport,
        /** 包体由它算出，诊断导出读（`UploadPacketSummary` 的 19 键）。 */
        val reportInput: JsonObject,
        /** The snapshot the door minted for a run that had none; the caller persists it. */
        val mintedSnapshot: RunUploadSnapshot?,
    )

    /**
     * The packet for one attempt, built from the stored run as it sits on disk.
     *
     * A run with no samples answers `null` — there is nothing to send and a packet built from it
     * would be invented data. A run without a snapshot gets one minted inside the door (the
     * caller persists [SavedPacket.mintedSnapshot] before the network sees it); a run with one
     * reuses it, so every attempt of the same record signs the same `uuid`.
     */
    fun build(
        run: SavedRun,
        context: UploadContext,
        rrid: String,
        uuid: String,
        nowMillis: Long,
        weightKg: Double = 0.0,
        male: Boolean = false,
        address: String = "",
    ): SavedPacket? {
        if (!available) return null
        if (run.samples.isEmpty()) return null
        val savedRun = runCatching { TrackCodec.encodeRun(run) }.getOrElse { error ->
            DiagnosticsLog.w(TAG, "stored-run encode failed: $error")
            return null
        }
        val request = coreRequest {
            addProperty("savedRun", savedRun)
            add("context", contextJson(context, uuid, nowMillis, weightKg, male, address))
            addProperty("rrid", rrid)
            addProperty("salt5", RunUploadSigner.SALT5)
        }
        val answer = runCatching { coreAnswer(door(request)) }.getOrElse { error ->
            DiagnosticsLog.w(TAG, "savedRunPacket failed: $error")
            return null
        }
        answer.get("error")?.takeIf { it.isJsonPrimitive }?.let { error ->
            DiagnosticsLog.w(TAG, "savedRunPacket refused: ${error.asString}")
            return null
        }
        val reportInput = answer.getAsJsonObject("reportInput") ?: return null
        // 铸造的快照钉住本次入队的 address（mod 的 meta.address.city）：重试引用跑步当时的事实。
        val minted = answer.get("snapshot")?.takeIf { it.isJsonObject }?.asJsonObject?.let { snapshotOf(it, context) }
        return SavedPacket(reportOf(answer, run.distanceMeters.toDouble()), reportInput, minted)
    }

    private fun contextJson(
        context: UploadContext,
        uuid: String,
        nowMillis: Long,
        weightKg: Double,
        male: Boolean,
        address: String,
    ): JsonObject = JsonObject().apply {
        addProperty("uid", context.uid)
        addProperty("unauthorized", context.unauthorized)
        addProperty("address", address)
        // core 无时区数据库：设备当前 UTC 偏移由调用方给（中国无 DST，固定偏移即真值）。
        addProperty(
            "zoneOffsetSeconds",
            java.time.ZoneId.systemDefault().rules.getOffset(java.time.Instant.now()).totalSeconds,
        )
        addProperty("selDistance", context.selDistance)
        addProperty("policy", context.policy)
        addProperty("selMinRunTimeSeconds", context.selMinRunTimeSeconds)
        addProperty("timeInterval", context.timeInterval)
        addProperty("unqualifiedRate", context.unqualifiedRate)
        addProperty("stepBottom", context.stepBottom)
        addProperty("intervalStepModel", context.intervalStepModel)
        addProperty("speedStandard", context.speedStandard)
        addProperty("speedTop", context.speedTop)
        addProperty("stepTop", context.stepTop)
        context.teacherName?.let { addProperty("teacherName", it) }
        addProperty("weightKg", weightKg)
        addProperty("male", male)
        // 铸造分支才需要：存档没有快照时用这一个 uuid，重试链复用它。
        addProperty("uuid", uuid)
        addProperty("nowMillis", nowMillis)
    }

    private fun snapshotOf(doc: JsonObject, context: UploadContext): RunUploadSnapshot = RunUploadSnapshot(
        uuid = doc.get("uuid")?.asString ?: "",
        state = UploadState.PENDING,
        startedAtEpochMillis = doc.get("startedAt")?.takeIf { it.isJsonPrimitive }?.asLong ?: 0L,
        stoppedAtEpochMillis = doc.get("stoppedAt")?.takeIf { it.isJsonPrimitive }?.asLong ?: 0L,
        selDistance = doc.get("selDistance")?.takeIf { it.isJsonPrimitive }?.asInt ?: 0,
        policy = doc.get("policy")?.takeIf { it.isJsonPrimitive }?.asInt ?: 0,
        selRunTime = doc.get("selRunTime")?.takeIf { it.isJsonPrimitive }?.asInt ?: 0,
        timeInterval = doc.get("timeInterval")?.takeIf { it.isJsonPrimitive }?.asInt ?: 0,
        unqualifiedRate = doc.get("unqualifiedRate")?.takeIf { it.isJsonPrimitive }?.asInt ?: 0,
        stepBottom = doc.get("stepBottom")?.takeIf { it.isJsonPrimitive }?.asDouble ?: 0.0,
        intervalStepModel = doc.get("intervalStepModel")?.takeIf { it.isJsonPrimitive }?.asInt ?: 0,
        speedStandard = doc.get("speedStandard")?.takeIf { it.isJsonPrimitive }?.asInt ?: 0,
        speedTop = doc.get("speedTop")?.takeIf { it.isJsonPrimitive }?.asDouble ?: 0.0,
        stepTop = doc.get("stepTop")?.takeIf { it.isJsonPrimitive }?.asInt ?: 0,
        teacherName = doc.get("teacherName")?.takeIf { it.isJsonPrimitive }?.takeIf { !it.isJsonNull }?.asString,
        addressCity = context.addressCity,
    )

    /**
     * core 的答案 → [RunReport]。`signFields` 是 core 按 `UploadSignEntity` 的声明顺序写的对象，
     * Gson 的 `JsonObject` 保留插入顺序，所以签名用的顺序原样带过来。
     *
     * `distanceMeters` 用输入值，不用 core 回的那个 int：[RunReport.distanceMeters] 一直是
     * 存档里的本次距离，不能从 `8423.7` 变成 `8423`。
     */
    private fun reportOf(packet: JsonObject, distanceMeters: Double): RunReport {
        val fields = LinkedHashMap<String, String>()
        packet.getAsJsonObject("signFields").entrySet().forEach { (key, value) ->
            fields[key] = value.asString
        }
        val reportInput = packet.getAsJsonObject("reportInput")
        return RunReport(
            bodyJson = packet.get("body").asString,
            envelopeJson = packet.get("envelope").asString,
            objectKey = packet.get("objectKey").asString,
            signFields = fields,
            originalSign = packet.get("originalSign").asString,
            signature = packet.get("signature").asString,
            locJson = packet.get("locJson").asString,
            distanceMeters = distanceMeters,
            durationSeconds = packet.get("durationSeconds").asLong,
            reportInput = reportInput,
        )
    }

    // ---- 诊断 -----------------------------------------------------------------

    /**
     * The map entries a signature is computed over, in **insertion order**, as `k1=v1&k2=v2&…`.
     *
     * This is not the string the server re-hashes: the signer sorts the keys (natural for
     * `originalSign`, case-insensitive for `signature`) before joining. What this function exists
     * for is the diagnostics export: an upload that is rebuilt on a retry produces this string
     * again, and comparing two attempts' [signMaterialDigest] says whether the *values* changed.
     *
     * Contract, and every clause is load-bearing:
     * - key order is exactly [Map.entries]' iteration order (`signFields` is a `LinkedHashMap`
     *   kept in `UploadSignEntity` declaration order) — **never sorted here**;
     * - values are reproduced verbatim, without escaping;
     * - an empty value renders as `k=` and a Kotlin `null` renders the same way;
     * - one line, no newline.
     */
    fun signMaterial(signFields: Map<String, String?>): String =
        signFields.entries.joinToString(separator = "&") { (key, value) -> "$key=${value.orEmpty()}" }

    /**
     * First 16 hex chars of `SHA-256(signMaterial)` over UTF-8 — short enough for the 300-char
     * diagnostics line, long enough that two different maps colliding is not a practical concern.
     */
    fun signMaterialDigest(signFields: Map<String, String?>): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(signMaterial(signFields).toByteArray(Charsets.UTF_8))
        return digest.take(8).joinToString("") { byte -> "%02x".format(byte) }
    }

    /** `run_body` 的长度诊断里唯一还需要解析应答的地方（键数）。 */
    fun bodyKeyCount(bodyJson: String): Int =
        runCatching { JsonParser.parseString(bodyJson).asJsonObject.size() }.getOrDefault(-1)
}
