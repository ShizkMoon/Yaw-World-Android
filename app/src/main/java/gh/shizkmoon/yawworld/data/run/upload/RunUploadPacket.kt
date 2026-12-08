package gh.shizkmoon.yawworld.data.run.upload

import gh.shizkmoon.yawworld.data.run.track.SavedRun
import gh.shizkmoon.yawworld.data.run.track.RunUploadSnapshot
import gh.shizkmoon.yawworld.data.run.track.UploadState

/**
 * The account and rule facts an upload needs but a [SavedRun] does not carry on its own.
 *
 * [uid] is the signed-in user; [unid] the campus the run belongs to; [selDistance] and [policy]
 * are the rule values in force at run time (read from `runModePolicy` and the run snapshot, never
 * re-derived at upload time); [teacherName] is quoted in the record.
 */
data class UploadContext(
    val uid: Int,
    val unid: Int,
    val selDistance: Int,
    val policy: Int,
    /** `RunRuleModel.minRunTime` in seconds; becomes the packet's `selRunTime`. */
    val selMinRunTimeSeconds: Int = 0,
    /**
     * `RunRuleModel.timeInterval` in seconds; persisted on the run's snapshot and used for every
     * row's `queueNum`. 0 = the rule had none (segmentation off), never a guessed 10.
     */
    val timeInterval: Int = 0,
    /**
     * `RunRuleModel.unqualifiedRate` — the `useMobilityTools` threshold. Persisted on the run's
     * snapshot for the same reason as [timeInterval]: a retry must quote the rule the run
     * ran under, not today's. 0 = the rule carried none.
     */
    val unqualifiedRate: Int = 0,
    /** `RunRuleModel.stepBottom`; > 0 makes the packet rewrite `avgStep <= 0` segment rows. */
    val stepBottom: Double = 0.0,
    /** `RunRuleModel.intervalStepModel`; `== 1` narrows the `useMobilityTools` count. */
    val intervalStepModel: Int = 0,
    /** `RunRuleModel.speedStandard`; written to every segment row and compared at `131017`. */
    val speedStandard: Int = 0,
    /** `RunRuleModel.speedTop`（min/km）; 分段状态位 256 的比较基准。 */
    val speedTop: Double = 0.0,
    /** `RunRuleModel.stepTop`; `> 0` 才判步频。 */
    val stepTop: Int = 0,
    val teacherName: String? = null,
    /** Profile weight in kg; 0 means "not read", and the dex fallback applies. */
    val weightKg: Double = 0.0,
    /** `UserInfo.sex == 1`; picks the 67 kg vs 54 kg fallback. */
    val male: Boolean = false,
    /**
     * `SportRecord.address` 的来源：开跑时 mod 的 `meta.address.city`（2026-12-14 起；此前由
     * ReverseGeocoder 轨迹起点逆地理现算，官方的定位回调逆地理被 mod 常量替换——校区跑步的
     * 答案就是校区所在市，比 policy/fence 还常量）。空串 = mod 没有 `meta.address`（旧 mod），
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
