package gh.shizkmoon.yawworld.data.run.upload

import gh.shizkmoon.yawworld.data.api.ApiException
import gh.shizkmoon.yawworld.data.api.NativeCore
import gh.shizkmoon.yawworld.data.api.NativeData
import gh.shizkmoon.yawworld.data.api.bool
import gh.shizkmoon.yawworld.data.api.coreAnswer
import gh.shizkmoon.yawworld.data.api.coreRequest
import gh.shizkmoon.yawworld.data.api.int
import com.google.gson.JsonObject

/**
 * `save/record`'s `(complete, unCompleteReason)`, as `CreditRunPIml.getSportRecord` signs them.
 *
 * The server reads `complete` to decide whether the run met the rule set it handed out, so the
 * verdict has to come from the run itself — every packet the earlier builds sent claimed
 * `complete=true` and `unCompleteReason=0`, including a 289 m run that never reached a checkpoint.
 */
data class RunOutcome(
    val complete: Boolean,
    /** 0 when [complete]; otherwise the status machine's reason code. */
    val unCompleteReason: Int,
)

/**
 * The verdicts the official client computes at 结束 — one door over
 * `yaw-world-core/protocol/src/data/verdict.rs`（`NativeCore.runVerdict`），判定引擎在 core，这里只剩
 * 请求的拼装与答案的读取：
 *
 * - [isUploadable] 是 `OutdoorRunViewModel.finishRun` 的上传门（`mTotalTime <= 30 || mTotalDis <
 *   100.0` → 就地收下，什么都不发）；
 * - [outcomeOf] 是 `getTipMsgAndSetStatus` + `getUnCompleteReason`，状态机由服务端 `policy`
 *   选（`BaseRunPImpl.resolveServiceTypeForBind`：0 → 随机、1 → 顺序、2 → 终点；未知照旧按
 *   随机判）。
 *
 * 两个常量仍留在这一侧只为了话术与诊断里引用官方界值；比较本身在 core（含 BigDecimal
 * HALF_UP 千米圆整——比较原始米数会把 1499.7 m 对 1500 m 规则判错，原 Kotlin 实现的那条
 * 已知偏差记录见 `.agents/knowledge/run-session-contract.md`）。
 */
object RunCompletion {
    /** `o00OoO0o.OooO0OO.OooO0o0()`. */
    const val MIN_UPLOAD_TIME_SECONDS = 30L

    /** `OutdoorRunViewModel.finishRun`: `mTotalDis < 100.0`. */
    const val MIN_UPLOAD_DISTANCE_METERS = 100.0

    /** `RandomConfigBean.policy = 2`: `RunEndPImpl` (终点跑). */
    const val POLICY_DESTINATION = 2

    /** Status 2 (too short) and 4 (assessment point missed / destination far) both map to 2. */
    const val REASON_SHORT = 2

    /** Status 5: not enough of the random checkpoints were collected. */
    const val REASON_PASS = 3

    /** Status 6: distance short of `selDistance`. */
    const val REASON_DISTANCE = 1

    /** Status 9: the sequence did not finish. Sequential runs only. */
    const val REASON_SEQUENCE = 9

    /** Status 10: `minRunTime` not reached. */
    const val REASON_TIME = 10

    /**
     * `Config.RAIN`: the `position` the server gives a checkpoint no run can pass. The sequence
     * machine skips it when looking for the last real point, so completion does too.
     */
    const val SENTINEL_POSITION = 999

    /**
     * 判定门，注入以便 JVM 单测在不带 `.so` 时喂 canned 应答（与 [NativeCore.runVerdict]
     * 同一请求/应答契约）。
     */
    internal var door: (String) -> String = { input -> NativeData.runVerdict(input) }

    /** `mTotalTime <= 30 || mTotalDis < 100.0` → the official client keeps the run and uploads nothing. */
    fun isUploadable(durationSeconds: Long, distanceMeters: Double): Boolean {
        val answer = coreAnswer(
            door(
                coreRequest {
                    addProperty("durationSeconds", durationSeconds)
                    addProperty("distanceMeters", distanceMeters)
                },
            ),
        )
        return answer.bool("uploadable") ?: false
    }

    /**
     * The `(complete, unCompleteReason)` pair for a finished run.
     *
     * [policy] selects the status machine; it is the server's `policy`, **not** the
     * `RunLaunch.sequential` flag — those disagree for a destination run (`sequential == false` yet
     * neither random nor sequential rules apply).
     *
     * [destinationDistanceMeters] is only read for [POLICY_DESTINATION]: the distance from the last
     * accepted fix to `checkpoints.first()` (the finish, GCJ-02), or [Double.NaN] when there is no
     * fix to measure from.
     *
     * [checkpoints] for a destination run may be out of `position` order; the finish is list index 0,
     * exactly as `RunEndPImpl` reads `mFivePoints.get(0)`.
     */
    fun outcomeOf(
        durationSeconds: Long,
        distanceMeters: Double,
        selDistanceMeters: Int,
        selRunTimeSeconds: Int,
        checkpoints: List<RunFivePoint>,
        policy: Int,
        destinationDistanceMeters: Double,
    ): RunOutcome {
        val answer = coreAnswer(
            door(
                coreRequest {
                    addProperty("durationSeconds", durationSeconds)
                    addProperty("distanceMeters", distanceMeters)
                    addProperty("selDistanceMeters", selDistanceMeters)
                    addProperty("selRunTimeSeconds", selRunTimeSeconds)
                    addProperty("policy", policy)
                    // Kotlin 无法把 NaN 写进 JSON：没有最后一钉就省略键，core 读成「没有」。
                    if (destinationDistanceMeters.isFinite()) {
                        addProperty("destinationDistanceMeters", destinationDistanceMeters)
                    }
                    add(
                        "checkpoints",
                        com.google.gson.JsonArray().apply {
                            checkpoints.forEach { point ->
                                add(
                                    JsonObject().apply {
                                        addProperty("isPass", point.isPass)
                                        addProperty("isFixed", point.isFixed)
                                        addProperty("position", point.position)
                                    },
                                )
                            }
                        },
                    )
                },
            ),
        )
        answer.get("error")?.takeIf { it.isJsonPrimitive }?.let { error ->
            throw ApiException("收尾判定失败：${error.asString}")
        }
        return RunOutcome(
            complete = answer.bool("complete") ?: false,
            unCompleteReason = answer.int("unCompleteReason") ?: 0,
        )
    }
}
