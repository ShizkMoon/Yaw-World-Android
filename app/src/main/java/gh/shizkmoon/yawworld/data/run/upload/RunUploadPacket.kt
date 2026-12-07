package gh.shizkmoon.yawworld.data.run.upload

import gh.shizkmoon.yawworld.data.run.track.SavedRun
import gh.shizkmoon.yawworld.data.run.track.RunUploadSnapshot
import gh.shizkmoon.yawworld.data.run.track.UploadState
import java.time.ZoneId
import java.util.UUID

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
 * Glue between a stored [SavedRun] and the upload machinery.
 *
 * A run is sent at most once with a given `uuid`; the snapshot is minted before the first attempt
 * (so a crash mid-upload still leaves the key on disk) and every later attempt reuses it.
 */
object RunUploadPacket {
    /**
     * The snapshot to use for this run, or `null` when there is nothing to send (no track).
     *
     * [uuid] is only consulted when the run has no snapshot yet; [now] stamps the start time for
     * a run whose first sample carries no wall-clock stamp (legacy runs).
     */
    fun snapshotOf(
        run: SavedRun,
        context: UploadContext,
        uuid: () -> String = { UUID.randomUUID().toString() },
        now: Long = System.currentTimeMillis(),
    ): RunUploadSnapshot? {
        if (run.samples.isEmpty()) return null
        run.upload?.let { return it }

        // `startTime` = `SportRecord.createTime`, which the official client sets from
        // `ServerDate.OooO0o()` at start (`OooOo.java:412-418`) and then *replaces* with the
        // `gmttime` answer once it arrives (`Oooo0o(long)` :512-516). The calibrated value is on
        // the saved run; a row from before the field existed falls back to the first sample's
        // phone clock, which is the previous behaviour.
        val startedAt = run.calibratedStartEpochMillis.takeIf { it > 0 }
            ?: run.samples.first().timestampMillis.takeIf { it > 0 }
            ?: now
        // `stopTime` is the wall clock at the instant the run was finished, not the run clock:
        // `OooOo.Oooo0oO` (core/sport/OooOo.java:532-540) writes `System.currentTimeMillis()` at
        // finish (`RunRandomPImpl.java:112` calls it), and both the signed entity and the body take
        // it from `SportRecord.getStopTime()`. `SavedRun.durationMillis` is the run clock, which
        // pauses do not advance; signing it as the wall clock would make `stopTime - startTime`
        // shorter than the elapsed time and disagree with the timestamps on the track rows.
        val stoppedAt = stopWallClockMillis(run, startedAt, now)
        return RunUploadSnapshot(
            uuid = uuid(),
            state = UploadState.PENDING,
            startedAtEpochMillis = startedAt,
            stoppedAtEpochMillis = stoppedAt,
            selDistance = context.selDistance,
            policy = context.policy,
            selRunTime = context.selMinRunTimeSeconds,
            timeInterval = context.timeInterval,
            unqualifiedRate = context.unqualifiedRate,
            stepBottom = context.stepBottom,
            intervalStepModel = context.intervalStepModel,
            speedStandard = context.speedStandard,
            speedTop = context.speedTop,
            stepTop = context.stepTop,
            teacherName = context.teacherName,
            addressCity = context.addressCity,
        )
    }

    /**
     * The wall-clock instant the run finished, in epoch millis — the `stopTime` the packet signs.
     *
     * 官方口径（优先，新记录只走这一条）：`OooOo.java:537` 在结束瞬间写
     * `setStopTime(System.currentTimeMillis())` —— 手机墙钟、毫秒、结束那一刻，不是跑步计时，
     * 也不是最后一条样本的时间。所以 [SavedRun.stoppedAtEpochMillis] > 0 时**原样用它**：
     * 不做时区换算（它本来就是 epoch 毫秒），不做上下界替换（官方也不做），毫秒不截断。
     *
     * 兼容路径（旧记录，不再用于新记录）：0.3.0 之前的行没有这个字段，只有
     * [SavedRun.endedAt]（设备本地墙钟，`ISO_LOCAL_DATE_TIME`，无时区、无毫秒）。此时按设备
     * **当前**时区放回时间轴 —— 与记录时 `RunSessionController.nowDateTime()` 读它用的时区相同。
     * 若这个 `endedAt` 不可能是结束瞬间（早于开跑/最后一条样本，或比 [now] 晚一天以上：时钟
     * 跳变、或该字段出现前的行），退回 `startedAt + durationMillis`。这条兜底保证 `stopTime`
     * 不早于 `startTime`，是旧记录唯一诚实的答案。
     *
     * [startedAt] 是 `startTime`（可能已被服务器钟校准）；上界与兜底都用它，与签名里的
     * `startTime` 同一口径。
     */
    internal fun stopWallClockMillis(run: SavedRun, startedAt: Long, now: Long): Long {
        if (run.stoppedAtEpochMillis > 0L) return run.stoppedAtEpochMillis
        val lastSample = run.samples.lastOrNull()?.timestampMillis ?: startedAt
        val floor = maxOf(startedAt, lastSample)
        val candidate = run.endedAt.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        if (candidate >= floor && candidate - now <= ONE_DAY_MILLIS) return candidate
        return startedAt + run.durationMillis.coerceAtLeast(0L)
    }

    /** Epoch millis per day, bound on the sanity check in [stopWallClockMillis]. */
    private const val ONE_DAY_MILLIS = 24L * 60L * 60L * 1000L

    /**
     * `RunRuleModel.timeInterval_minValue`（`entity/RunRuleModel.java:9`）。`timeInterval` 低于
     * 它时官方不启用分析分段，`SportRecord.isOpenTimeInterval()`（`SportRecord.java:263-265`）
     * 也恰好是 `>= 10`。
     */
    private const val MIN_TIME_INTERVAL_SECONDS = 10

    /**
     * `flag` 列的取值：官方是 `SportRecord.timestamp`（建记录那一刻落库），与 `startTime`（被
     * `gmttime` 校准过的 `createTime`）是两个字段，官方包体里从不相等。
     *
     * 24 条真机记录全部比 `startTime` 早 2686..3664 ms（均值 −3180），同一版本那 10 条是
     * 2859..3664。客户端与 runner 用同一式：`start − 3175 + ±490 ms` 的确定性抖动（同一份计划
     * 重算得到同一个值），落点 −3664..−2686。之前这里直接取 `startedAtEpochMillis`，生成的记录
     * 两个字段相等、偏移为 0，是首页 RECORD 每一条上传都带的指纹。
     */
    internal fun flagStamp(startMillis: Long): Long {
        val jitter = Math.floorMod((startMillis / 1000L) * 2_654_435_761L, 979L) - 489L
        return startMillis - FLAG_OFFSET_MILLIS + jitter
    }

    /**
     * `flag` 相对 `startTime` 的中心偏移，ms。24 条真机记录的均值是 −3180；3175 让抖动区间
     * ±490 正好盖住观测到的 −3664..−2686。
     */
    private const val FLAG_OFFSET_MILLIS = 3_175L

    /**
     * Everything the packet builder (`RunReportBuilder.build` → core) needs, read back out of
     * the stored run.
     *
     * [weightKg] / [male] arrive from `api/v70400/user/info`. They are not part of the stored
     * snapshot on purpose: they are profile facts, not rule facts, and the official client also
     * reads them at packet-build time. When the read failed the dex's fallback applies (67 kg for
     * `sex == 1`, 54 kg otherwise), which is what the original would have signed too.
     */
    fun inputOf(
        run: SavedRun,
        snapshot: RunUploadSnapshot,
        uid: Int = -1,
        weightKg: Double = 0.0,
        male: Boolean = false,
        /*
         * `SportRecord.getUnauthorized()` 来自建记录那一刻的权限状态，与成绩判定无关，所以它和
         * `weightKg`/`male` 一样是「构建包时的账户/设备事实」，不进 [RunUploadSnapshot]。
         * 缺省沿用 [RunReportInput] 的 0，只有不读权限的测试用这种旧调用。
         */
        unauthorized: Int = 0,
    ): RunReportInput =
        RunReportInput(
            uuid = snapshot.uuid,
            uid = uid,
            unid = run.unid,
            startMillis = snapshot.startedAtEpochMillis,
            // `flag` 是开跑时落库的 `SportRecord.timestamp`，不是被 `gmttime` 校准过的
            // `createTime`：官方两个字段差 2.7..3.7 s，从相等（差 0）。快照的
            // `startedAtEpochMillis` 可能已是校准值，而 `SavedRun.startedAtEpochMillis` 仍是原始
            // 手机钟；旧行没有这个字段（0），退回快照值，再按同一式落到观测区间。
            flagMillis = flagStamp(
                run.startedAtEpochMillis.takeIf { it > 0 } ?: snapshot.startedAtEpochMillis,
            ),
            stopMillis = snapshot.stoppedAtEpochMillis,
            // 跑步计时（暂停已扣除）。重试时 `snapshotOf` 原样返回已落盘的快照，而这里读的是
            // `run.durationMillis` —— 它由 `TrackStore` 持久化、任何一次 `apply` 都不会改写它，
            // 所以第 N 次重试拿到的仍是同一次跑步的时长，不会被 0 覆盖，也不会被墙钟跨度替换。
            runDurationMillis = run.durationMillis.takeIf { it > 0L },
            samples = run.samples,
            distanceMeters = run.distanceMeters.toDouble(),
            totalSteps = run.totalSteps,
            address = snapshot.addressCity,
            fivePoints = run.fivePoints,
            geoFencesJson = run.geoFencesJson,
            runAreaId = run.runAreaId,
            freedomElectronicFence = run.freedomElectronicFence,
            selDistance = snapshot.selDistance,
            policy = snapshot.policy,
            selRunTime = snapshot.selRunTime,
            // `RunRuleModel.timeInterval` in force at run time, from the run's own upload snapshot
            // (it is persisted there so a process restart cannot lose it). 0 = the rule had none;
            // the row `queueNum`s then stay 0, which is what the official client does below 10.
            timeInterval = snapshot.timeInterval,
            // 分析分段的四个规则值，同样从这份签名用的快照里取：回填的是「跑步当时」的规则，
            // 不是今天重新拉到的规则。`openTimeInterval` 按官方口径由 `timeInterval >= 10` 直接
            // 判定（`SportRecord.java:263-265` 的 `isOpenTimeInterval`），规则没给就是 0 ⇒ false。
            unqualifiedRate = snapshot.unqualifiedRate,
            openTimeInterval = snapshot.timeInterval >= MIN_TIME_INTERVAL_SECONDS,
            stepBottom = snapshot.stepBottom,
            intervalStepModel = snapshot.intervalStepModel,
            speedStandard = snapshot.speedStandard,
            speedTop = snapshot.speedTop,
            stepTop = snapshot.stepTop,
            complete = run.complete,
            unCompleteReason = run.unCompleteReason,
            weightKg = weightKg,
            male = male,
            unauthorized = unauthorized,
            // 已采集好的 10 秒行原样带进信封；不足 10 秒时是空列表，序列化为 `[]`。
            stepsPerTenSec = run.stepsPerTenSec,
            speedPerTenSec = run.speedPerTenSec,
        )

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
