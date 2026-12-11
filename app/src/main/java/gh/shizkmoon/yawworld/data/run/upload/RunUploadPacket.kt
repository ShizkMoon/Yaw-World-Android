package gh.shizkmoon.yawworld.data.run.upload

import com.google.gson.JsonObject
import gh.shizkmoon.yawworld.data.run.track.SavedRun
import gh.shizkmoon.yawworld.data.run.track.RunUploadSnapshot
import gh.shizkmoon.yawworld.data.run.track.UploadState

/**
 * The account and rule facts an upload needs but a [SavedRun] does not carry on its own.
 *
 * [uid] is the signed-in user; [unid] the campus the run belongs to. [ruleSnapshot] is the rule
 * values in force at run time, quoted as one door object（`RunContext.rules`，键名见
 * [RunPolicy.ruleSnapshot]/[RunUploadSnapshot.ruleSnapshot]）——不再逐字段搬运，门内直读。
 */
data class UploadContext(
    val uid: Int,
    val unid: Int,
    /**
     * The run-time rule snapshot（跑步页从起跑时的 [RunPolicy]，重试从落盘的
     * [RunUploadSnapshot]）：`selDistance`/`policy`/`selMinRunTimeSeconds`/`timeInterval`/
     * `unqualifiedRate`/`stepBottom`/`intervalStepModel`/`speedStandard`/`speedTop`/`stepTop`。
     */
    val ruleSnapshot: JsonObject,
    val teacherName: String? = null,
    /** Profile weight in kg; 0 means "not read", and the dex fallback applies. */
    val weightKg: Double = 0.0,
    /** `UserInfo.sex == 1`; picks the 67 kg vs 54 kg fallback. */
    val male: Boolean = false,
    /**
     * `SportRecord.address` 的来源：开跑时 mod 的 `meta.address` 字符串（2026-12-14 起；此前由
     * ReverseGeocoder 轨迹起点逆地理现算，官方的定位回调逆地理被 mod 常量替换——校区跑步的
     * 答案就是校区地址原文，比 policy/fence 还常量）。空串 = mod 没有 `meta.address`（旧 mod），
     * 落官方的空地址失败态。
     */
    val addressCity: String = "",
    /**
     * `SportRecord.unauthorized`，由 [UploadPermissions.unauthorized] 按本机权限实况算出：
     * 三个签名权限全授予 ⇒ 0，否则 1（`OooOo.java:448`）。每个构造点都从容器传进来，缺省 0
     * 只给不读权限的单测用。
     */
    val unauthorized: Int = 0,
)

/** The two profile facts the packet signs: body weight and which fallback it implies. */
data class RunnerProfile(
    val weightKg: Double?,
    val male: Boolean,
)

/**
 * The stored row's upload state machine.
 *
 * The packet itself and the snapshot mint (including their two clock rules) are
 * `SavedRunPackets`/core now; what stays here is the only stateful half: how a send result
 * updates the stored row.
 */
object RunUploadPacket {
    /**
     * The run with its upload state updated from [result].
     *
     * `Uploaded` is terminal because the server has it. A refusal is terminal only when it will not
     * change; one the server asked to retry later stays `PENDING` so a process that dies mid-backoff
     * still sends the record on the next launch. `Failed` stays retryable.
     */
    fun apply(run: SavedRun, result: UploadResult): SavedRun {
        val snapshot = run.upload ?: return run
        val next = when (result) {
            is UploadResult.Uploaded -> snapshot.copy(state = UploadState.UPLOADED, message = null)
            is UploadResult.Refused -> snapshot.copy(
                state = if (result.retryable) UploadState.PENDING else UploadState.REFUSED,
                message = result.message,
            )
            is UploadResult.Failed -> snapshot.copy(state = UploadState.PENDING, message = result.reason)
            // Nothing was sent and nothing will be: the row is kept, never retried on its own.
            UploadResult.NotSent -> snapshot.copy(state = UploadState.REFUSED, message = null)
        }
        return run.copy(upload = next)
    }
}
