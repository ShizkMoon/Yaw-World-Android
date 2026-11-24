package com.campusrun.client.data.run.upload

import com.campusrun.client.data.location.GeoPoint
import com.campusrun.client.data.run.track.SpeedPerTenSec
import com.campusrun.client.data.run.track.StepsPerTenSec
import com.campusrun.client.data.run.track.TrackSample
import java.security.MessageDigest

/** One checkpoint as the server sent it (GCJ-02) plus whether this run reached it. */
data class RunFivePoint(
    val id: Int,
    val name: String,
    val gcj02: GeoPoint,
    val isFixed: Boolean,
    val passed: Boolean,
    /** Index in the server's `pointsResModels[]`; `FivePoint.compareTo` orders the run by it. */
    val position: Int,
)

/**
 * Everything `save/record` needs that the client cannot invent: the track, the server-issued run
 * context (unid, policy, selected distance, checkpoint set) and the two epoch timestamps.
 */
data class RunReportInput(
    val uuid: String,
    val uid: Int,
    val unid: Int,
    /** 上传的 `startTime`：服务器钟校准后的开跑时刻（`SportRecord.createTime`）。 */
    val startMillis: Long,
    /**
     * 每行 `flag` 与 `fivePointJson.flag` 的值：**开跑那一刻**落库的 `SportRecord.timestamp`，
     * 整场恒定，不随 [startMillis] 的校准而改（官方 `Oooo0o(long)` 只动 `createTime`）。
     * 缺省等于 [startMillis]，只给「没有单独记下原始开跑时刻」的旧构造用。
     */
    val flagMillis: Long = startMillis,
    val stopMillis: Long,
    /**
     * 暂停已扣除的跑步时长，毫秒；来自 `SavedRun.durationMillis`（会话的 `accumulatedMillis`），
     * 与官方 `SportRecord.getTotalTime()` 同口径——秒计数器只在跑步时 +1，暂停不推进。
     *
     * `null` 表示这份输入根本没有跑步计时（只给了两个墙钟时间的旧构造、0.3.0 之前没有落盘
     * `durationMillis` 的行）。为 null 或 ≤ 0 时回退到墙钟跨度——判定在 core
     * （`core/src/report/mod.rs` 的 `duration_seconds`），与报文层同一个函数。
     */
    val runDurationMillis: Long? = null,
    val samples: List<TrackSample>,
    val distanceMeters: Double,
    val totalSteps: Int,
    /**
     * `SportRecord.address`：轨迹起点的逆地理结果，`省+市+区` 直接拼接（`gaode/OooO.java:19-29`）。
     * 官方在定位回调里写一次，逆地理失败就是空串；本客户端由 [com.campusrun.client.data.location.ReverseGeocoder]
     * 在入队后、建包前现算，算不出来照发空串，不阻塞上传。正文与签名读同一个值。
     */
    val address: String = "",
    val fivePoints: List<RunFivePoint> = emptyList(),
    /** `SportRecord.geoFencesJson`: the selected area's fences exactly as the server sent them. */
    val geoFencesJson: String = "",
    val runAreaId: Int = -1,
    val freedomElectronicFence: Boolean = false,
    val selDistance: Int,
    val policy: Int,
    /**
     * `SportRecord.selMinRunTime`: the rule's `minRunTime`, which the real-time packet posts back as
     * `selRunTime`. `BaseRunPImpl.uploadEntity` sets it from the record for every sport type but 4
     * (free run); only the history builder hardcodes 0.
     */
    val selRunTime: Int = 0,
    /**
     * `RunRuleModel.timeInterval` in seconds, read from the run's own record
     * (`SavedRun.launch` → `RunReportInput`), never from today's rule — the rule may have changed
     * since the run. It is the length of one official analysis segment, and therefore what decides
     * every row's `queueNum` (the counter in `core/src/report/rows.rs`, read back for the
     * 10-second arrays by `queue_num_at`). 0 means the server sent none, which the official
     * client treats exactly like `< 10`: no segmentation, `queueNum` stays 0. Never a guessed 10.
     */
    val timeIntervalSeconds: Int = 0,
    /**
     * `SportRecord.complete`, from `CreditRunPIml.getSportRecord`: true only when the run's status
     * machine reached `mStatus == 1`. The server reads this to know whether the run met the rule.
     */
    val complete: Boolean = true,
    /** `SportRecord.unCompleteReason`; 0 when [complete] is true or the status maps to nothing. */
    val unCompleteReason: Int = 0,
    /**
     * `SportRecord.unauthorized`：`OooOo.java:448` 在建记录时算一次，
     * = `(ACTIVITY_RECOGNITION && MANAGE_EXTERNAL_STORAGE && ACCESS_BACKGROUND_LOCATION 全 granted) ? 0 : 1`
     * （权限清单 `XxPermissionHelper.java:269-275` 的 `OooO0oO(false)` + 额外的后台定位）。
     * **不是**开关，也不是「有权限 = 1」；由 [UploadPermissions.unauthorized] 从权限实况算出来。
     * 正文与签名读同一个值，缺省 0 只给不读权限的旧构造和测试用。
     */
    val unauthorized: Int = 0,
    val roomId: Int = 0,
    /** Stored default of `run_themeId` in the official app. */
    val themeId: Int = -1,
    val goalId: Int = 0,
    /** 1 = scored campus run (every live record); 4 = free run; 3 = room. */
    val sportType: Int = RunReportBuilder.SPORT_TYPE_SCORED,
    /** Profile weight, drives `avgPower` and `calorie`; 0 means "unknown" and the dex's fallback applies. */
    val weightKg: Double = 0.0,
    /** `UserInfo.sex == 1`; picks which weight fallback applies when [weightKg] is 0. */
    val male: Boolean = false,
    /**
     * `step_freq_json` 的行：本场跑步每满 10 个跑步秒一行，来自 `SavedRun.stepsPerTenSec`。
     * 空列表就是官方在不足 10 秒时的 `[]`，不是「没实现」。
     */
    val stepsPerTenSec: List<StepsPerTenSec> = emptyList(),
    /** `speed_json` 的行，与 [stepsPerTenSec] 逐行对应同一个 10 秒窗口。 */
    val speedPerTenSec: List<SpeedPerTenSec> = emptyList(),
    /**
     * `RunRuleModel.unqualifiedRate`（%）：`UploadFormatEntity.java:488` 的
     * `((int) ((i3 / size) * 100.0f)) >= unqualifiedRate` 里那个门限。
     *
     * 0 = 没读到规则（官方字段默认值也是 0）。此时非空分段表的百分比 ≥ 0 恒成立，只要
     * [openTimeInterval] 为真就置 1——这是官方在「规则缺失」时的字面结果，不是我们挑的默认值。
     * 线上规则正常时它是 30，不是 0。
     */
    val unqualifiedRate: Int = 0,
    /**
     * `SportRecord.isOpenTimeInterval()` = `timeInterval >= 10`（`SportRecord.java:263-265`）。
     *
     * 与 [timeIntervalSeconds] 同源，但不直接复用它：线上规则可能把 `timeInterval` 调成 0 而
     * 记录里仍留着建记录那一刻的值，两个字段在官方也是分开存的。false ⇒ `useMobilityTools`
     * 恒 0（`UploadFormatEntity.java:488` 的 `z` 项）。
     */
    val openTimeInterval: Boolean = false,
    /** `RunRuleModel.stepBottom`（每 10 秒步数门限）；> 0 时改写 `avgStep <= 0` 的分段行。 */
    val stepBottom: Double = 0.0,
    /** `RunRuleModel.intervalStepModel`；`== 1` 时 `useMobilityTools` 只数 256/131017 两种状态。 */
    val intervalStepModel: Int = 0,
    /** `RunRuleModel.speedStandard`；分段行的 `speedStandard` 列，也是 131017 行的比较基准。 */
    val speedStandard: Int = 0,
    /**
     * `RunRuleModel.speedTop`（min/km）：分析分段 `state` 的 256 位（配速过快）的比较基准。
     * `OooO0oO` 的段配速就是这个单位，不换算。0 = 服务端没给。
     */
    val speedTop: Double = 0.0,
    /**
     * `RunRuleModel.stepTop`：`> 0` 是「要不要判步频」的开关（`OooO00o.java:169-176`），
     * 131072 位比较的却是 [stepBottom]。0 = 服务端没给，于是永不判步频。
     */
    val stepTop: Int = 0,
)

/** The three artifacts of one upload, produced together so they cannot disagree. */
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
)

/**
 * The upload packet of `POST api/v70260/runnings/save/record` — now a thin shell over
 * campusrun-core.
 *
 * The whole builder used to live here in Kotlin (`buildInKotlin`, 900+ lines): rows, envelope,
 * five-point container, signed body, both hashes. B-5 (2026-11-24) deleted it: the same wire
 * format implemented twice drifts silently, and the Kotlin copy was the last place the packet's
 * arithmetic survived outside Rust. What remains is the three data classes the callers speak in,
 * [build] forwarding to [CoreRunPacket] (Rust, via `NativeCore.buildRunPacket`), and the two
 * diagnostics helpers the upload trace reads.
 *
 * The wire-format rules (datum contract, the 31 signed keys, the 11 envelope keys, the MET table)
 * are documented where they are now implemented — `core/src/report/` (`mod.rs`, `rows.rs`,
 * `packet.rs`, `series.rs`), each pinned by `cargo test` and the corpus fixture
 * (`core/fixtures/run_report_corpus.json`).
 */
object RunReportBuilder {
    /** `sportType=1` is the scored campus run; every live record returns 1. */
    const val SPORT_TYPE_SCORED = 1

    /** The OBS prefix a run packet lives under (`ObsClient.OooOO0o()`). */
    const val OBJECT_PREFIX = "run_data"

    /**
     * core 拒绝这份输入（形状投影不成 core 的窗口，或 core 自己说 no）时返回 `null`：
     * **没有 Kotlin 回落**。`buildInKotlin` 已在 B-5 删除——同一份报文两处实现会静默分叉，
     * 那正是这一批要消灭的东西。调用方（[RunUploadRepository]）把 `null` 变成
     * `UploadResult.Failed`：引擎不在，就不上报。与 `collect/` 的
     * 「判定引擎不可用就不起跑」同一条规则。
     */
    fun build(input: RunReportInput, rrid: String): RunReport? =
        CoreRunPacket.build(input, rrid)

    // ---- 诊断 -----------------------------------------------------------------

    /**
     * The map entries a signature is computed over, in **insertion order**, as `k1=v1&k2=v2&…`.
     *
     * This is not the string the server re-hashes: [RunUploadSigner] sorts the keys (natural for
     * `originalSign`, case-insensitive for `signature`) before joining. What this function exists
     * for is the diagnostics export: an upload that is rebuilt on a retry produces this string
     * again, and comparing two attempts' [signMaterialDigest] says whether the *values* changed.
     *
     * Contract, and every clause is load-bearing:
     * - key order is exactly [Map.entries]' iteration order (`signFields` is a `LinkedHashMap` kept
     *   in `UploadSignEntity` declaration order) — **never sorted here**, so a caller can see the
     *   map it actually has;
     * - values are reproduced verbatim, without escaping: the values are already the
     *   `String.valueOf` spelling the signer hashes;
     * - an empty value renders as `k=` and a Kotlin `null` renders the same way — the signer drops
     *   null values, but this line must never print the literal word `null` as if it were a value;
     * - one line, no newline (it may be pasted into a diagnostics line).
     */
    fun signMaterial(signFields: Map<String, String?>): String =
        signFields.entries.joinToString(separator = "&") { (key, value) -> "$key=${value.orEmpty()}" }

    /**
     * First 16 hex chars of `SHA-256(signMaterial)` over UTF-8 — short enough for the 300-char
     * diagnostics line, long enough that two different maps colliding is not a practical concern.
     *
     * The digest, not the material, is what a trace line carries: the material contains the uid,
     * the uuid and both epochs, and the store scrubs long digit runs.
     */
    fun signMaterialDigest(signFields: Map<String, String?>): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(signMaterial(signFields).toByteArray(Charsets.UTF_8))
        return digest.take(8).joinToString("") { byte -> "%02x".format(byte) }
    }
}
