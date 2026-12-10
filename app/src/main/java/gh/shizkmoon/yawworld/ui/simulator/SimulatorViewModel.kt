package gh.shizkmoon.yawworld.ui.simulator

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import gh.shizkmoon.yawworld.data.AppContainer
import com.google.gson.JsonParser
import gh.shizkmoon.yawworld.data.api.ApiException
import gh.shizkmoon.yawworld.data.api.ErrorMessages
import gh.shizkmoon.yawworld.data.api.NativeCore
import gh.shizkmoon.yawworld.data.api.NativeSession
import gh.shizkmoon.yawworld.data.api.NativeSimulator
import gh.shizkmoon.yawworld.data.api.coreAnswer
import gh.shizkmoon.yawworld.data.api.coreRequest
import gh.shizkmoon.yawworld.data.api.textAt
import gh.shizkmoon.yawworld.data.diagnostics.DiagnosticsLog
import gh.shizkmoon.yawworld.data.campus.CampusDocument
import gh.shizkmoon.yawworld.data.campus.CampusRepository
import gh.shizkmoon.yawworld.data.runarea.CheckpointBoard
import gh.shizkmoon.yawworld.data.runarea.SimulatorPointSource
import gh.shizkmoon.yawworld.data.geo.GeoPoint
import gh.shizkmoon.yawworld.data.runarea.RunZoneData
import gh.shizkmoon.yawworld.data.schoolroads.SchoolKey
import gh.shizkmoon.yawworld.data.schoolroads.SchoolModState
import gh.shizkmoon.yawworld.data.schoolroads.SchoolRoads
import gh.shizkmoon.yawworld.data.schoolroads.SchoolRoadsRepository
import gh.shizkmoon.yawworld.data.run.RunMode
import gh.shizkmoon.yawworld.data.run.track.CheckpointState
import gh.shizkmoon.yawworld.data.run.track.SavedRun
import gh.shizkmoon.yawworld.data.run.track.SimRecordBuilder
import gh.shizkmoon.yawworld.data.run.track.TrackSample
import gh.shizkmoon.yawworld.data.run.track.UploadState
import gh.shizkmoon.yawworld.data.run.upload.RunCompletion
import gh.shizkmoon.yawworld.data.run.upload.RunFivePoint
import gh.shizkmoon.yawworld.data.run.upload.SimulatorUpload
import gh.shizkmoon.yawworld.data.run.upload.UploadContext
import gh.shizkmoon.yawworld.data.run.upload.UploadResult
import gh.shizkmoon.yawworld.data.session.UserSession
import gh.shizkmoon.yawworld.data.simulator.SimulatorParams
import gh.shizkmoon.yawworld.data.simulator.SimulatorParamsStore
import gh.shizkmoon.yawworld.data.account.AccountDomain
import com.google.gson.JsonObject
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Where the record page is in its two-step job: build a route, look at it, then commit it.
 *
 * 生成 and 上传 are separate taps on purpose. A generated track is the one thing on this page a
 * runner has to *see* before it becomes a record — the trajectory is the whole point of the page,
 * and it is also where the sim's plan is checked by eye. So building one writes nothing:
 * [PREVIEWED] means the geometry is on the map and on nobody's server, and only [upload] sends it.
 */
enum class SimulatorPhase {
    /** Form is editable; nothing has been generated for the current inputs yet. */
    IDLE,

    /** The sim is building the record. */
    GENERATING,

    /** A record is drawn on the map and waiting for 上传; nothing has been written yet. */
    PREVIEWED,

    /** The record is on its way: the send is running, nothing else may touch the plan. */
    SENDING,

    /**
     * The send is over: the buttons read the phase (上传成功 while landed, 重新上传 after a
     * failed send's cooldown, back to 上传 when nothing was sent).
     */
    SENT,

    /** The last build failed; the reason went to the diagnostics log. */
    FAILED,
}

/**
 * What 生成 left on the map: the simulated record 上传 will send, in the runner's own numbers.
 *
 * [track] is the fix positions only — the same geometry the map draws and the packet carries.
 * [distanceMeters] is the sim's own `total_m`, and [durationSeconds] its own `total_sec`: the
 * sim plans a recorded length inside the rules' bounds and paces it with the physiological model,
 * so the preview and the uploaded `totalDis` read the same numbers.
 *
 * 六格数值的红态与计入值全部由 yws 的 `simPreview` 报出（Kotlin 只读和渲染，2026-12-07 用户口径）：
 * 配速/步频出带、开跑出窗各一枚布尔；计入是过起计线、扣今日已计入、受日上限封顶后的值，
 * 任一不合规记 0。
 */
data class RecordPreview(
    val track: List<GeoPoint>,
    val distanceMeters: Int,
    val durationSeconds: Long,
    /** Effective pace of the simulated record, seconds per kilometre. */
    val paceSecondsPerKm: Int,
    /** Mean moving cadence of the simulated record, steps per minute. */
    val cadenceSpm: Int,
    /** Wall-clock start of the simulated run (now − total seconds), epoch milliseconds. */
    val startEpochMillis: Long,
    /** 计入里程（米）：低于起计线记 0，超出当日剩余额度封顶，任一不合规记 0。 */
    val creditedMeters: Int,
    /** 四个红态格与两个窗口格的判定，口径在 yws 的 `sim_preview_json`。 */
    val paceTooSlow: Boolean,
    val paceTooFast: Boolean,
    val cadenceTooLow: Boolean,
    val cadenceTooHigh: Boolean,
    val outsideValidTime: Boolean,
    val outsideValidDate: Boolean,
) {
    /** 任一格红即不合格：服务端对这样的记录不给里程（计入一并记 0）。 */
    val qualified: Boolean
        get() = !paceTooSlow && !paceTooFast && !cadenceTooLow && !cadenceTooHigh &&
            !outsideValidTime && !outsideValidDate
}

/**
 * One physiological parameter the runner can override, with the slider bounds the sim enforces.
 *
 * The defaults are the sim model's own (the values that reproduce the observed sample runs);
 * every slider starts at them. Units are the model's own (m/s, metres,
 * seconds, a fraction) — the record page shows them as-is, the way the Windows client does.
 */
data class PhysioParam(
    val key: String,
    val label: String,
    val min: Float,
    val max: Float,
    val steps: Int,
    val default: Float,
    /** The value as the runner sees it, formatted; the wire value is [value]. */
    val format: (Float) -> String,
    val value: Float = default,
) {
    /** The wire form for the sim request (`params.<key>`). */
    val wire: Double get() = value.toDouble()

    fun with(value: Float) = copy(value = value)
}

/** The sim's parameter set as the page's sliders hold it, with the model's bounds. */
object PhysioParams {
    /** The model's bounds, quoted from `yaw-world-running-simulator/src/pacing.rs`. */
    private const val RUN_SPEED_MIN = 2.0f
    private const val RUN_SPEED_MAX = 5.0f
    private const val WALK_SPEED_MIN = 0.8f
    private const val WALK_SPEED_MAX = 2.0f
    private const val STAMINA_MIN = 100f
    private const val STAMINA_MAX = 6000f
    private const val REST_MIN = 10f
    private const val REST_MAX = 600f
    private const val DECAY_MIN = 0.5f
    private const val DECAY_MAX = 0.95f
    private const val LOITER_MAX = 30f

    val DEFAULTS: List<PhysioParam> = listOf(
        PhysioParam("runSpeedMps", "巡航跑速", RUN_SPEED_MIN, RUN_SPEED_MAX, 59, 3.0f, { "%.2f m/s".format(it) }),
        PhysioParam("walkSpeedMps", "步行速度", WALK_SPEED_MIN, WALK_SPEED_MAX, 23, 1.2f, { "%.2f m/s".format(it) }),
        PhysioParam("staminaM", "耐力池", STAMINA_MIN, STAMINA_MAX, 59, 800f, { "%.0f m".format(it) }),
        PhysioParam("restSec", "单次休息", REST_MIN, REST_MAX, 59, 60f, { "%.0f s".format(it) }),
        PhysioParam("staminaDecay", "休息后保留", DECAY_MIN, DECAY_MAX, 45, 0.8f, { "%.2f".format(it) }),
        PhysioParam("checkpointLoiterMax", "打卡点驻足上限", 0f, LOITER_MAX, 30, 4f, { "%.0f s".format(it) }),
    )

    /** The `params` document a simRun request carries, or `null` when every slider is at default. */
    fun wireOf(params: List<PhysioParam>): JsonObject? {
        val overrides = JsonObject()
        var changed = false
        for (param in params) {
            if (param.value != param.default) changed = true
            when (param.key) {
                "checkpointLoiterMax" -> {
                    // The band is [lo, hi]; the page exposes only the upper end, the lower stays 1.
                    val lo = 1.0.coerceAtMost(param.value.toDouble())
                    overrides.addProperty(
                        "checkpointLoiter",
                        listOf(lo, param.value.toDouble()),
                    )
                }

                else -> overrides.addProperty(param.key, param.wire)
            }
        }
        if (!changed) return null
        return overrides
    }

    private fun JsonObject.addProperty(key: String, pair: List<Double>) {
        add(key, com.google.gson.JsonArray().apply { pair.forEach { add(it) } })
    }
}

/**
 * The record page's state: the loaded run area, the reference points, the mileage target, the
 * simulated record, its qualifying verdict, and the upload gate.
 *
 * [uploadState] is the last upload attempt's verdict for the record this page generated; it feeds
 * the 重新上传 gate only — the attempt's wording goes to [uploadDialog] and the diagnostics log.
 * The record itself
 * lives in this view model's memory, never on disk: a generation the runner does not like is one
 * more 生成 tap away, and the server keeps the copy of the ones that were sent.
 *
 * [preview] is the only thing 生成 writes. It is dropped whenever an input changes, so what the
 * map draws and what 上传 would send are always the same plan.
 */
data class SimulatorUiState(
    val loading: Boolean = true,
    val zoneName: String? = null,
    val fences: List<List<GeoPoint>> = emptyList(),
    val checkpoints: List<CheckpointState> = emptyList(),
    /**
     * The start point picked on the map, GCJ-02 — where the simulated run begins and where the
     * walk-home leg returns to, the same semantics the Windows client's 起点 carries. Null until
     * the first map tap; 生成 refuses to plan without one (2026-12-06 用户口径：起点自己选).
     */
    val startPoint: GeoPoint? = null,
    /** Requested distance, kilometres — the sim's mileage target. */
    val distanceKm: Float = SimulatorViewModel.MAX_DISTANCE_KM,
    /**
     * The slider's bounds, kilometres. The mod's own rule band (`minDistance` 起计 / `dayGoal`
     * 日上限) once the account's gender resolves — the same bounds the sim fast-fails on, so the
     * slider cannot offer a value the sim would refuse (2026-12-05 TODO：滑杆边界随规则收缩)。
     * Until then the page's own floor/ceiling applies, and the default rides that band's top
     * (2026-12-05 用户口径：目标里程默认值拉满).
     */
    val distanceBandKm: ClosedFloatingPointRange<Float> =
        SimulatorViewModel.MIN_DISTANCE_KM..SimulatorViewModel.MAX_DISTANCE_KM,
    val phase: SimulatorPhase = SimulatorPhase.IDLE,
    /** The simulated record the last 生成 built: on the map, in memory only. */
    val preview: RecordPreview? = null,
    /**
     * The last send's verdict; drives the 重新上传 gate. Its wording lives in [uploadDialog] and
     * the diagnostics log only — the buttons carry the state (上传中… / 重新上传 / 上传成功).
     */
    val uploadState: UploadState? = null,
    /**
     * The failed send's sentence for the dialog, or null when there is nothing to show. A refusal
     * carries the server's own words; a transport failure carries the exception's. Dismissing it
     * does not drop the record — 重新上传 keeps it — only the next send or 生成 clears it.
     */
    val uploadDialog: String? = null,
    /** True while the 重新上传 button is serving its [SimulatorViewModel.RETRY_COOLDOWN_MILLIS]. */
    val uploadCooldown: Boolean = false,
    /**
     * The account's school road network, drawn under the run area.
     *
     * Null until it loads, and null forever when the school has no published network — the page
     * keeps working on the basemap alone.
     */
    val schoolRoads: SchoolRoads? = null,
    val schoolRoadsLoading: Boolean = false,
    /** The school mod behind the simulation, as the shared holder publishes it. */
    val modLoading: Boolean = false,
    /** The ref the loaded mod was fetched at; empty when no mod is loaded. */
    val modRef: String = "",
    /**
     * The last run-area load's `runModePolicy` 11016 refusal (scoring is closed right now).
     * The button's reason chain no longer reads it (2026-12-09：刷新打卡点退役，11016 的拒绝
     * 由「请求打卡点」的弹窗转述服务端原句) — the flag stays for the diagnostics contract.
     */
    val outsideScoringWindow: Boolean = false,
    /**
     * The campus document could not serve a usable (fence, policy) — the page has nothing to
     * anchor a point request or a plan on (2026-12-09 官方退化链退役：fence/policy 只来自文档).
     * The generate button names it and stays grey; the server/transport failures of a point ask
     * live in [pointDialog] instead, so a stale sentence never blocks the one-shot retry.
     */
    val zoneError: String? = null,
    /**
     * The one-shot checkpoint request's failure sentence (2026-12-09 用户口径：取点失败弹窗报错).
     * Not the same channel as [zoneError] — the page's own first load failure stays a button
     * state (the page was never usable), while this one interrupts an action the runner took
     * (they picked a start and tapped 请求打卡点), so it speaks in a dialog. Dismissing it keeps
     * everything else as it was: the pin stays, the next tap asks again.
     */
    val pointDialog: String? = null,
    /**
     * Whether a rule band exists at all — the mod's `policy[sex]` or the server's own policy.
     * Both missing leaves the page unable to pace a record against the rules it will be judged by.
     */
    val rulesReady: Boolean = false,
    /**
     * The campus's mod carries no road network. The record generator walks the roads and refuses
     * a mod without them (`mod: mod has no roads`), so this page cannot plan here until someone
     * publishes a mod with `roads` for the campus.
     */
    val noRoads: Boolean = false,
    /** The physiological parameter sliders, each at the model default until moved. */
    val physio: List<PhysioParam> = PhysioParams.DEFAULTS,
) {
    /** The distance the plan will record, in metres — the sim's mileage target. */
    val distanceMeters: Double get() = distanceKm * 1000.0

    /** Both rule sources finished asking: the run area is no longer loading and the mod is in. */
    val rulesResolved: Boolean get() = !loading && !modLoading

    /**
     * Whether 生成 can do anything: a start point is picked on the map, the rules are known, and
     * no build is running.
     *
     * The pick is required (2026-12-06 用户口径：起点自己选): without one the plan's origin is
     * implicit — the sim would fall back to the server's first checkpoint — and a record whose
     * starting place the runner never chose is exactly the kind the page refuses to plan.
     *
     * 「规则未就绪」是唯一的可得性门：无规则时点位拿到了也规划不了，按钮先说门再谈请求；
     * 11016（非计分时段）不在此列——它拦的是取点请求本身，交给「请求打卡点」的弹窗转述
     * 服务端原句，让请求自己作答。
     */
    val canGenerate: Boolean
        get() = startPoint != null && !loading && checkpoints.isNotEmpty() && !noRoads &&
            !(rulesResolved && !rulesReady) &&
            phase != SimulatorPhase.GENERATING && phase != SimulatorPhase.SENDING

    /**
     * Whether the generate button should read 「请求打卡点」: a pin is down, the page resolved
     * (no first load running), but no checkpoint set is in hand — either the page's own load
     * never produced one, or the runner cleared none in the first place. The tap asks the server
     * once; success lands the points, failure speaks in a dialog (including the scoring window's
     * own sentence — if scoring is closed, the request itself answers it).
     *
     * Every other blocker (无路网, 规则未就绪) precedes it in the button's reason chain — those
     * gates say why no point request could ever help. So does [zoneError]: a campus document
     * with no usable fence/policy leaves the request nothing to anchor on, and the sentence
     * stays on the button instead.
     */
    val canRequestPoints: Boolean
        get() = startPoint != null && !loading && !noRoads && zoneError == null &&
            !(rulesResolved && !rulesReady) &&
            checkpoints.isEmpty() &&
            phase != SimulatorPhase.GENERATING && phase != SimulatorPhase.SENDING

    /**
     * Whether 上传 can do anything: a preview on screen, within the rules' bands, with mileage to
     * credit, and nothing being sent.
     *
     * It is a separate button, not a follow-up to 生成, because the preview is the thing being
     * approved. Every reason to keep it grey is decided here — an unqualified preview, or 计入为 0
     * (below the rule's floor) gets the server's no-mileage answer — so `upload()` guards on this
     * single property instead of repeating the checks.
     */
    val canUpload: Boolean
        get() = phase == SimulatorPhase.PREVIEWED && preview != null &&
            preview.qualified && preview.creditedMeters > 0

    /**
     * Whether 重新上传 can do anything: the record is still in memory after a failed send, and the
     * retry's cooldown has run out. Resending the same [SavedRun] keeps the server's dedup key, so
     * a retry is the same record to the server — never a second one.
     */
    val canRetryUpload: Boolean
        get() = phase == SimulatorPhase.SENT && uploadState == UploadState.PENDING && !uploadCooldown
}

/**
 * The record generator: load the run area and the school mod, simulate a plausible scoring run
 * through the server's checkpoints, look at it on the map, then send it — only when it qualifies.
 *
 * The trajectory comes from `NativeSimulator.simRun`: the sim is the generator now (2026-12-05
 * TODO 批注：ywa 直接依赖 sim crate，protocol 不收编), reached over its own `libsimulator.so`.
 * Its plan is the school mod's roads/fence/rules plus the server's checkpoint answer,
 * so the drawn route always follows the campus's own network and the recorded numbers come from
 * the physiological model, not from slider guesses.
 *
 * The page is deliberately two taps. 生成 builds a record and draws it; it writes nothing anywhere.
 * 上传 sends the record that is on screen and only when it qualifies. 生成 again re-rolls it, so a
 * route that reads wrong costs one tap, not one upload.
 *
 * The record lives in memory only (2026-12-07 用户口径：模拟记录用之即弃). The history page and the
 * semester card read the server's own endpoints, and a failed upload is one 重新上传 tap — or one
 * more 生成 — away.
 *
 * The run area is read document-first for the reason the run page is: the server allows three point
 * requests per five minutes, and opening a second page must not spend one of them. 官方退化链
 * 退役后（2026-12-09）fence/policy 只来自 campus 文档，只有打卡点仍向官方现取。
 */
class SimulatorViewModel(
    /**
     * 模拟页的点-only 现取面（2026-12-09 官方退化链退役）：zone 的 fence/policy 来自 campus
     * 文档，打卡点单独向官方 v560 现取；模拟页不再问 `runModePolicy`/`getGeoFenceForRun`，
     * 文档不可用即无法规划，没有官方链兜底。Null in tests that build the view model without a
     * point path.
     */
    private val pointSource: SimulatorPointSource? = null,
    private val accountDomain: AccountDomain,
    /**
     * The process-wide board of the latest live checkpoint answer; null (tests) skips it. Read
     * before any point request — a hit inherits the 实跑 page's points without spending one of
     * the throttle's three requests — and written after a page-fetched answer, so the next page
     * entry inherits too.
     */
    private val checkpointBoard: CheckpointBoard? = null,
    /**
     * The campus-level standing configuration (fence/policy), served by [CampusRepository] — the
     * replacement of the retired per-answer run-zone cache (2026-12-06 校级合并). The checkpoint
     * points are never part of it.
     */
    private val campusRepository: CampusRepository? = null,
    /** Null in tests that build the view model without an upload path. */
    private val upload: SimulatorUpload? = null,
    private val uploadSession: () -> UserSession? = { null },
    private val uploadUnauthorized: () -> Int = { 0 },
    /** Where the runner is, so the repository picks the campus they stand on; null is "unknown". */
    private val locationAnchor: () -> GeoPoint? = { null },
    /**
     * The account's school name (`campusName` from the profile), which selects the mod and the
     * road network. Null in a build with no session; both overlays are then simply not loaded.
     */
    private val school: () -> String? = { null },
    /** The school → network manifest lookup. Null disables the overlay entirely (old builds). */
    private val schoolRoadsRepository: SchoolRoadsRepository? = null,
    /**
     * The session's mod state (rules / validTime / ref, shared with 我的). Null disables
     * generation (the page says so instead of guessing).
     */
    private val modState: SchoolModState? = null,
    /** The account's profile fact source; sex picks the sim's gender and rules side. */
    private val profileRepository: GenderSource? = null,
    /**
     * 今天已经被服务端计入的里程（米）。每日上限是当天累计的，预览一条记录时要扣掉
     * 已有部分；读不到时按 0 处理，预览照常显示单条的口径。
     */
    private val creditedTodayMeters: suspend () -> Int = { 0 },
    /**
     * 滑杆参数的设备级缓存（2026-12-10 用户口径：每次点击生成时缓存）。Null（tests）跳过
     * 读写：构造时恢复上次缓存的目标里程与生理滑杆，一次「生成」被受理时把当前值写回。
     */
    private val paramsStore: SimulatorParamsStore? = null,
    private val nowMillis: () -> Long = { System.currentTimeMillis() },
    /**
     * Where the record is built. Injected so a test can pin it to the dispatcher its clock runs
     * on: the simulation is tens of thousands of arithmetic steps and has no business on the main
     * thread.
     */
    private val computeDispatcher: CoroutineDispatcher = Dispatchers.Default,
    /**
     * The sim call, injected so a JVM test can drive it with canned answers without a native
     * library: the production call is [NativeSimulator.simRun].
     */
    private val simulate: (String) -> String = { input -> NativeSimulator.simRun(input) },
    /**
     * The preview door, injected for the same reason: the six stats and their red states are the
     * record's own answer (`NativeSimulator.simPreview` in production), not a Kotlin derivation.
     */
    private val simPreview: (String) -> String = { input -> NativeSimulator.simPreview(input) },
    /** 窗口/学期判定门（[NativeCore.modCovers]）——yws 的两个 `inValid*` 由此喂入。 */
    private val modCovers: (String) -> String = { input -> NativeSession.modCovers(input) },
    /** 记录形状门（[NativeSimulator.simRecord]），JVM 单测注入 canned 应答。 */
    private val simRecord: (String) -> String = { input -> NativeSimulator.simRecord(input) },
) : ViewModel() {

    private val _uiState = MutableStateFlow(SimulatorUiState())
    val uiState: StateFlow<SimulatorUiState> = _uiState.asStateFlow()

    /** The answer the map and the uploaded record are built from; kept out of the UI state on purpose. */
    private var loadedZone: RunZoneData? = null

    /**
     * The built record behind [SimulatorUiState.preview], with its rows.
     *
     * Kept out of the UI state for the same reason as [loadedZone]: the page draws a polyline and
     * a few numbers, not the ten-second rows. It is what 上传 sends, so it is only ever the record
     * the preview describes — an input change drops both.
     */
    private var previewedRecord: PreviewedRecord? = null

    /**
     * The record 上传 is holding, in memory only: the run with its upload snapshot minted, plus the
     * rule values it ran under. Every retry reuses this exact object so the server sees the same
     * `uuid`; it is dropped on success (nothing left to resend) and when a new 生成 replaces it.
     */
    private var pendingUpload: SavedRun? = null
    private var pendingUploadContext: UploadContext? = null

    /**
     * The attempt number the current chain is on. Held beside the record so a hand retry continues
     * the same chain — the count is per generation, not per tap.
     */
    private var uploadAttempt = 0

    /** The 重新上传 button's cooldown timer; cancelled by any new send or 生成. */
    private var cooldownJob: Job? = null

    /** One-shot ping when a send lands (drives the page's 上传成功 system toast). */
    private val _uploadSuccess = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val uploadSuccess: SharedFlow<Unit> = _uploadSuccess

    private var zoneJob: Job? = null
    private var generateJob: Job? = null
    private var uploadJob: Job? = null
    private var schoolRoadsJob: Job? = null

    /** Whether this ViewModel has already asked for the run area; [ensureZone]'s latch. */
    private var zoneRequested = false

    /** Whether the school network has been asked for; its own latch, so both loads stay cheap. */
    private var schoolRequested = false

    /** What makes each 生成 tap a different record: the sim's seed moves one step per tap. */
    private var reroll = 0

    init {
        restoreParams()
        observeModState()
    }

    /**
     * The sliders' last cached values, restored once per ViewModel (2026-12-10 用户口径：设备级
     * 缓存). Distance and the physiological sliders restore separately: an entry without one half
     * falls back to that half's defaults, never to a fabricated plan. A restored distance clamps
     * into the band the mod later narrows (the same ride the observer below applies).
     */
    private fun restoreParams() {
        val saved = paramsStore?.read() ?: return
        _uiState.update { state ->
            state.copy(
                distanceKm = saved.distanceKm?.let { value -> value.coerceIn(state.distanceBandKm.start, state.distanceBandKm.endInclusive) } ?: state.distanceKm,
                physio = saved.physio?.takeIf { it.isNotEmpty() }?.let { cached ->
                    state.physio.map { param -> cached[param.key]?.let { param.with(it.coerceIn(param.min, param.max)) } ?: param }
                } ?: state.physio,
            )
        }
    }

    /**
     * The generate tap's cache write: the plan's two slider halves, exactly as the request
     * carries them. A refused or failed build never reaches here — the sliders describe the
     * runner's intent, which a 生成 tap states whether or not the record builds.
     */
    private fun cacheParams() {
        val store = paramsStore ?: return
        val state = _uiState.value
        store.write(
            SimulatorParams(
                distanceKm = state.distanceKm,
                physio = state.physio.associate { it.key to it.value },
            ),
        )
    }

    /**
     * Mirrors the session's mod state into this page's UI state. The state is shared with 我的;
     * a ref switch there re-renders the record page's readiness with no further wiring.
     *
     * Each arrival also re-reads the slider's distance band out of the mod's rule band: the
     * gender resolves once per collection tick (cheap), and a band the mod carries replaces the
     * page's own floor/ceiling — the same bounds the sim fast-fails on, so the slider stops
     * offering values 生成 would refuse. The current target rides the band: a value outside the
     * new band is clamped into it, so the form never carries a plan the sim would reject.
     */
    private fun observeModState() {
        val state = modState ?: return
        viewModelScope.launch {
            state.state.collect { mod ->
                if (mod.doc != null && !mod.loading) {
                    val band = distanceBandOf(mod.text)
                    if (band != null) {
                        _uiState.update {
                            it.copy(
                                distanceBandKm = band,
                                distanceKm = it.distanceKm.coerceIn(band.start, band.endInclusive),
                            )
                        }
                    }
                }
                _uiState.update {
                    it.copy(
                        modLoading = mod.loading,
                        modRef = mod.ref,
                        rulesReady = it.rulesReady || modHasPolicy(mod.text),
                        noRoads = if (mod.doc != null && !mod.loading) !hasRoads(mod.text) else it.noRoads,
                    )
                }
            }
        }
    }

    /** Whether the mod text carries the folded `policy` object at all. */
    private fun modHasPolicy(modJson: String): Boolean = runCatching {
        com.google.gson.JsonParser.parseString(modJson).asJsonObject
            .get("policy")?.isJsonObject == true
    }.getOrDefault(false)

    /** Whether the mod text carries a non-empty `roads.features` array. */
    private fun hasRoads(modJson: String): Boolean = runCatching {
        com.google.gson.JsonParser.parseString(modJson).asJsonObject
            .getAsJsonObject("roads")?.getAsJsonArray("features")?.size() ?: 0 > 0
    }.getOrDefault(false)

    /** The rule-band values the slider's distance band reads, in the rule's units. (判定与计入已归
     * yws 的 simPreview，这里只剩滑杆的 minDistance/dayGoal。) */
    private data class ModRuleBand(
        /** 起计里程（米）：低于它服务端不给里程；0 表示规则没给。 */
        val minDistance: Int,
        /** 每日计分上限（米）：超出部分不计；0 表示规则没给。 */
        val dayGoal: Double,
    )

    /** The distance band out of the mod's `distanceBandBySex[gender]`; null when the mod does not carry it. */
    private fun modRules(modJson: String, sex: Int): ModRuleBand? = runCatching {
        val bands = com.google.gson.JsonParser.parseString(modJson).asJsonObject
            .getAsJsonObject("policy")?.getAsJsonArray("distanceBandBySex")
            ?.takeIf { it.isJsonArray && it.size() == 2 } ?: return null
        val band = bands[sex.takeIf { it == 0 || it == 1 } ?: 1]
            ?.takeIf { it.isJsonArray && it.asJsonArray.size() >= 2 }?.asJsonArray ?: return null
        ModRuleBand(
            minDistance = band[0].takeIf { it.isJsonPrimitive }
                ?.let { runCatching { it.asDouble }.getOrNull() }?.toInt() ?: 0,
            dayGoal = band[1].takeIf { it.isJsonPrimitive }
                ?.let { runCatching { it.asDouble }.getOrNull() } ?: 0.0,
        )
    }.getOrNull()

    /**
     * The distance band the account's own rule side carries, kilometres: `minDistance`（起计）to
     * `dayGoal`（日上限）. Null when the profile has no gender or the mod carries no such band —
     * the page's own bounds then stand in.
     */
    private suspend fun distanceBandOf(modJson: String): ClosedFloatingPointRange<Float>? {
        val sex = sexOf() ?: return null
        val rule = modRules(modJson, sex) ?: return null
        val minKm = rule.minDistance.takeIf { it > 0 }?.let { it / 1000f } ?: return null
        val maxKm = rule.dayGoal.takeIf { it > 0.0 }?.let { (it / 1000.0).toFloat() } ?: return null
        if (minKm > maxKm) return null
        return minKm..maxKm
    }

    // ---- run area ---------------------------------------------------------

    /**
     * The record page's first-composition call: asks for the run area at most once per ViewModel.
     *
     * The shell creates this ViewModel on cold start, next to the run console's, so loading from
     * `init` spent one of the allow-listed point requests before the page had ever been opened.
     * The page calls this instead, and the latch means a recomposition, a second entry into 模拟,
     * or a failed load all leave the quota alone; the one-shot 「请求打卡点」 is the page's only
     * deliberate extra request (2026-12-09 用户口径：刷新打卡点退役).
     */
    fun ensureZone() {
        if (zoneRequested) return
        loadZone()
    }

    // ---- school road network ----------------------------------------------

    /**
     * The record page's second first-composition call: load the account's school network once.
     *
     * Separate from [ensureZone] on purpose. The two come from different places (the server's run
     * chain vs. a jsDelivr-hosted document), fail for different reasons, and one must never block
     * the other: a school with no published network still gets its run area, and a server hiccup
     * still gets the overlay if it was cached.
     */
    fun ensureSchoolRoads() {
        if (schoolRequested) return
        loadSchoolRoads()
    }

    /**
     * The record page's third first-composition call: the session's school mod.
     *
     * The mod state is process-wide ([gh.shizkmoon.yawworld.data.schoolroads.SchoolModState]) —
     * the 我的 page shares it — so this is a cheap `ensure` on a holder that may already carry
     * the mod. Generation without a mod is refused with the reason, not silently attempted: the
     * sim's roads/fence/rules are the plan's whole substance, and a missing mod is a
     * configuration gap the page can name.
     */
    fun ensureSchoolMod() {
        modState?.ensure(school())
    }

    /**
     * Fetches (or reads from cache) the network for [school]. [force] is 「重新加载路网」.
     *
     * The school is resolved per call rather than stored: the profile can load after this page is
     * first composed, and a `campusName` that arrives late must still pick the right network.
     */
    fun loadSchoolRoads(force: Boolean = false) {
        if (schoolRoadsJob?.isActive == true) return
        val repository = schoolRoadsRepository ?: return
        // A blank name is handed to the repository rather than rejected here: in a debug build an
        // on-device document is the source of truth regardless of what the account says, and the
        // repository is where "which source applies" is decided.
        val name = school().orEmpty()
        schoolRequested = true
        schoolRoadsJob = viewModelScope.launch {
            _uiState.update { it.copy(schoolRoadsLoading = true) }
            repository.load(name, force)
                .onSuccess { roads ->
                    DiagnosticsLog.i(
                        TAG,
                        "school network ${roads.label}: ${roads.roads.size} roads, " +
                            "${roads.rings.size} rings, ${roads.areas.size} areas",
                    )
                    _uiState.update {
                        it.copy(schoolRoads = roads, schoolRoadsLoading = false)
                    }
                }
                .onFailure { error ->
                    // The page keeps working: the basemap and the run area are enough to plan.
                    val message = error.message?.takeIf { it.isNotBlank() } ?: "校内路网加载失败"
                    DiagnosticsLog.w(TAG, "school network load failed: $message")
                    _uiState.update { it.copy(schoolRoadsLoading = false) }
                }
        }
    }

    /**
     * Paints the document's fence/policy first, then the board's live answer if one exists for this
     * campus, and only asks the point route when neither did.
     *
     * Sources, in order:
     *
     * 1. the campus document's fence/policy — a frame for the map while anything else loads;
     * 2. the process-wide [checkpointBoard] — the 实跑 page's latest live answer, points
     *    included. This is the inheritance contract (2026-12-06 用户口径：跑步页请求到的打卡点
     *    由模拟页继承): a board hit means the page spends none of the throttle's three requests.
     *    The board is memory-only and holds exactly one campus, so a digest match is the whole
     *    check — no staleness rule here, the reader decides (2026-12-06 用户口径：「新鲜」暂不设
     *    短时限，补交窗口以天计).
     * 3. the server — the points alone ([SimulatorPointSource]), when no board entry matches.
     *    官方退化链退役（2026-12-09 用户口径）：模拟页不再问 `runModePolicy`/`getGeoFenceForRun`
     *    ——fence/policy 只从 campus 文档来，文档不可用即无法规划（点位留空，不问官方）；
     *    打卡点仍单独现取。
     *
     * A page-fetched answer is published back to the board (this page entered the app first, so
     * the next entry inherits it); a board hit is not re-published, the entry is already there.
     *
     * [viaRequest] marks the 「请求打卡点」 tap (a one-shot the runner or 生成 themselves asked
     * for): its failure speaks in [SimulatorUiState.pointDialog], the interrupting channel —
     * the page's own first load keeps its failures in `zoneError` on the button's reason chain.
     *
     * The simulator ignores location when picking the disk entry (2026-12-05 用户口径：模拟页面
     * 的地图组件应该忽视定位的): the entry is picked by the account's campus digest alone. The
     * point request still passes the anchor, whose null leads it to the fence's centroid.
     */
    private fun loadZone(viaRequest: Boolean = false) {
        if (zoneJob?.isActive == true) return
        zoneRequested = true
        zoneJob = viewModelScope.launch {
            _uiState.update { it.copy(loading = true, outsideScoringWindow = false) }
            val digest = school()?.takeIf(String::isNotBlank)?.let(SchoolKey::digestOf).orEmpty()
            val anchor = locationAnchor()
            // The campus document is the school's own file (digest-keyed, no account inside), so
            // the school string alone picks it — the 「模拟页忽视定位」 rule keeps holding for the
            // stored fence/policy.
            val document = campusRepository?.load(school().orEmpty())
            if (document != null) {
                // A stored file with roads settles the question early; the mod observer stays
                // the authority on the live text, so an absent segment here does not latch.
                if (document.hasRoads) _uiState.update { it.copy(noRoads = false) }
            }
            val fence = document?.toRunFence()
            val policy = document?.toRunPolicy(1)
            val usable = fence != null && policy != null && policy.minDistance > 0 &&
                document != null && !staleCampus(document.fenceStamp ?: document.policyStamp)
            if (usable) {
                applyZone(
                    RunZoneData(zone = null, checkpoints = emptyList(), policy = policy, fence = fence),
                )
            }
            val boarded = checkpointBoard?.entryFor(digest)
            if (boarded != null) {
                // The 实跑 page's answer, points included: paint it and stop here. No re-publish
                // — the board already holds this entry.
                applyZone(boarded.data)
                prefillStartPoint(boarded.anchor)
                _uiState.update { it.copy(loading = false, zoneError = null) }
                return@launch
            }
            if (!usable) {
                // 文档不可用（无 fence/policy 或过期）＝这所学校的模拟无法规划。官方退化链已
                // 退役：这里不再问 runModePolicy/getGeoFenceForRun，点位留空，页面按「无打卡
                // 点」灰掉生成（roads 缺失的「无路网」由 mod observer 单独表达）。
                DiagnosticsLog.w(TAG, "run area unavailable: the campus document carries no usable fence/policy")
                _uiState.update {
                    it.copy(
                        loading = false,
                        zoneError = if (it.checkpoints.isEmpty()) "暂无可用的跑区配置，无法取打卡点" else null,
                    )
                }
                return@launch
            }
            val source = pointSource
            if (source == null) {
                _uiState.update { it.copy(loading = false) }
                return@launch
            }
            source.load(policy!!, fence!!, anchor)
                .onSuccess { data ->
                    applyZone(data)
                    prefillStartPoint(anchor)
                    _uiState.update { it.copy(loading = false, zoneError = null) }
                    // This page asked first, so its answer becomes the board's: the next page
                    // entry inherits it instead of spending another request.
                    checkpointBoard?.publish(data, digest, nowMillis(), anchor)                }
                .onFailure { error ->
                    DiagnosticsLog.w(TAG, "run area load failed: ${error.message}")
                    // A document hit keeps the fence drawn. The 「请求打卡点」 tap answers its
                    // own failure in the dialog (2026-12-09 用户口径：取点失败弹窗报错) — the
                    // page's own load keeps the button instead: writing the sentence into
                    // `zoneError` would park it in front of the one-shot retry forever, and
                    // 「请求打卡点」 is the page's only answer to a failed load now.
                    if (viaRequest) {
                        _uiState.update {
                            it.copy(
                                loading = false,
                                outsideScoringWindow = isScoringWindowRejection(error),
                                pointDialog = ErrorMessages.forDisplay(error, "暂时拿不到打卡点"),
                            )
                        }
                        return@launch
                    }
                    _uiState.update {
                        it.copy(
                            loading = false,
                            outsideScoringWindow = isScoringWindowRejection(error),
                        )
                    }
                }
        }
    }

    /**
     * The 「请求打卡点」 tap, and 生成's own detour when it lands with no points in hand
     * (2026-12-09 用户口径：取消「刷新打卡点」，一次成功请求贯穿整次 App 使用).
     *
     * The page inherits the 实跑 page's answer through the board and asks the server itself only
     * once per entry; this is the deliberate extra request after that failed to produce points —
     * one request, one draw, and the set that lands stays for the whole session. No re-roll: the
     * entry is a no-op while the board or this page already holds points, so a second tap cannot
     * spin the throttle's three-per-five-minutes budget (the retired 「刷新打卡点」 spent one
     * every tap).
     *
     * A hit lands exactly like the page's own load: points on the map, start-pin prefill from
     * the anchor, publish back to the board. A refusal or a transport failure puts the sentence
     * into [SimulatorUiState.pointDialog] and changes nothing else — the pin stays, the next tap
     * asks again.
     */
    fun requestCheckpoints() {
        if (zoneJob?.isActive == true) return
        if (_uiState.value.checkpoints.isNotEmpty()) return
        loadZone(viaRequest = true)
    }

    /** Close the one-shot checkpoint request's failure dialog. */
    fun dismissPointDialog() {
        _uiState.update { it.copy(pointDialog = null) }
    }

    /** The fence stamp is older than the campus-level freshness rule. */
    private fun staleCampus(stamp: CampusDocument.Stamp?): Boolean {
        stamp ?: return true
        return nowMillis() - stamp.at >= CAMPUS_MAX_AGE_MILLIS
    }

    private fun applyZone(data: RunZoneData) {
        loadedZone = data
        val checkpoints = data.checkpoints.mapIndexed { index, checkpoint ->
            CheckpointState(
                id = checkpoint.id,
                name = checkpoint.name,
                point = checkpoint.gcj02,
                radiusMeters = checkpoint.radiusMeters,
                // Nothing has run yet: the points are targets on this page, not visited ones. The
                // The record marks them all passed, because the generator visits every one.
                passed = false,
                order = index + 1,
                isFixed = checkpoint.isFixed,
            )
        }
        _uiState.update {
            it.copy(
                zoneName = data.zone?.name,
                fences = listOfNotNull(data.fence?.boundary ?: data.zone?.boundary)
                    .filter { ring -> ring.size >= 3 },
                checkpoints = checkpoints,
                // The server answered with a policy (the cache path passes the stored one), so a
                // rule band exists even if the mod never lands.
                rulesReady = it.rulesReady || data.policy.mode != null,
            )
        }
    }

    /** Whether a run-area failure is the server's 11016: scoring is closed right now. */
    private fun isScoringWindowRejection(error: Throwable): Boolean {
        var cause: Throwable? = error
        while (cause != null) {
            if (cause is ApiException && cause.code == SCORING_WINDOW_REJECTION) return true
            cause = cause.cause
        }
        return false
    }

    /** The server's own checkpoint rows, carrying `isFixed`; empty before the zone loads. */
    private fun serverCheckpoints(): List<gh.shizkmoon.yawworld.data.runarea.RunCheckpoint> =
        loadedZone?.checkpoints.orEmpty()

    // ---- start point ------------------------------------------------------

    /**
     * Prefills the start pin from where the runner stood when the inherited answer was fetched
     * (2026-12-06 用户口径：把定位点代入模拟页的起跑点).
     *
     * Exactly once per run-area answer and only into an empty slot: the pin is a suggestion the
     * runner then treats as their own pick — a tap moves it, 「重选起点」 clears it, and no later
     * fix or re-entry may drag it (the locator drifts; a pin that moves under the runner is not
     * a plan they made). This is prefill, not the 「模拟页忽视定位」 rule's inversion: picking
     * disk entries still ignores location; the pin merely starts from it.
     *
     * [anchor] is the board's recorded position when the answer was inherited, or this page's
     * own locator when the page fetched the answer itself. Null (no fix anywhere) leaves the
     * slot empty. The fence check [setStartPoint] applies is skipped here on purpose: prefill
     * happens right after the fence landed, and the walk-home leg makes the runner's own
     * position inside the campus the normal case — an outlying fix is still the runner's
     * wherever, and a refusal sentence would read as an error for a pin they never placed.
     */
    private fun prefillStartPoint(anchor: GeoPoint?) {
        if (anchor == null || !anchor.isValid) return
        if (_uiState.value.startPoint != null) return
        dropStalePreview()
        _uiState.update { it.copy(startPoint = anchor) }
    }

    /**
     * One tap on the map sets (or moves) the start point. Ignored while a build or an upload is
     * running, so the plan cannot move under it.
     *
     * A tap outside the run area's fence is refused by name: the record is sent as a run that
     * stayed inside the campus, so a pin out in the street would make it a lie. The point is a
     * sim input, not decoration — the next 生成 plans from it, and the walk-home leg returns to
     * it (the Windows client's 起点 semantics).
     */
    fun setStartPoint(point: GeoPoint) {
        if (!point.isValid) return
        if (isBusy()) return
        val fence = _uiState.value.fences.firstOrNull()
        if (fence != null && !gh.shizkmoon.yawworld.data.geo.GeoMath.contains(point, fence)) {
            // Refused taps keep the old pin and are logged, not displayed: the buttons and the
            // preview red ink carry everything the page says.
            DiagnosticsLog.i(TAG, "start point refused: outside the fence")
            return
        }
        dropStalePreview()
        _uiState.update { it.copy(startPoint = point) }
    }

    /**
     * Removes the start point so a new one can be picked (the top bar's 「重选起点」).
     *
     * The preview drops with it: the drawn record was planned from the old origin, and a plan
     * whose start is gone is not a plan the runner looked at.
     */
    fun clearStartPoint() {
        if (isBusy()) return
        if (_uiState.value.startPoint == null) return
        dropStalePreview()
        _uiState.update { it.copy(startPoint = null) }
    }

    // ---- parameters -------------------------------------------------------

    fun setDistanceKm(value: Float) {
        dropStalePreview()
        _uiState.update { state ->
            val band = state.distanceBandKm
            state.copy(distanceKm = value.coerceIn(band.start, band.endInclusive))
        }
    }

    /** One physiological slider moved; drops the preview like any other plan input. */
    fun setPhysio(key: String, value: Float) {
        dropStalePreview()
        _uiState.update { state ->
            state.copy(
                physio = state.physio.map { param ->
                    if (param.key == key) param.with(value.coerceIn(param.min, param.max)) else param
                },
            )
        }
    }

    /** A build or an upload owns the plan; taps and sliders wait for it. */
    private fun isBusy(): Boolean = when (_uiState.value.phase) {
        SimulatorPhase.GENERATING, SimulatorPhase.SENDING -> true
        else -> false
    }

    /**
     * Drops a drawn preview because the form moved under it.
     *
     * Only a preview is dropped, and only while it is still uncommitted. A record that was already
     * sent keeps its upload line: that happened, and nudging a slider cannot un-happen it — the
     * next 生成 starts a new plan and clears the old outcome itself.
     */
    private fun dropStalePreview() {
        val state = _uiState.value
        val stale = state.phase == SimulatorPhase.PREVIEWED ||
            (state.phase == SimulatorPhase.FAILED && state.preview != null)
        if (!stale) return
        previewedRecord = null
        _uiState.update { it.copy(phase = SimulatorPhase.IDLE, preview = null) }
    }

    // ---- generate (preview only) ------------------------------------------

    /**
     * Simulates the record for the current plan and draws it. Writes nothing.
     *
     * Every tap re-rolls: the sim's seed advances once per tap, so two taps on the same form are
     * two different records. The plan's clock is stamped by the submission chain's rule — the run
     * just ended, `start = now − total seconds` — so the form has no time slider to hold.
     *
     * 上传 is the only thing that sends, and it sends exactly the geometry on the map.
     *
     * A tap with a pin down but no points in hand (2026-12-09 用户口径：生成键兼职判断——有起点
     * 无打卡点时先请求一次打卡点，成功即走原路，失败弹窗报错) detours into the one-shot
     * [requestCheckpoints] instead of planning: the sim cannot tour checkpoints it was never
     * given.
     */
    fun generate() {
        if (_uiState.value.canRequestPoints) {
            requestCheckpoints()
            return
        }
        val state = _uiState.value
        if (isBusy()) return
        // 生成 is gated on a start point and a non-empty checkpoint set (`canGenerate`), so the
        // page's own button cannot reach these two with anything missing.
        val zone = checkNotNull(loadedZone) { "generate without a loaded run area" }
        // The document the sim runs against: the campus store's file (mod shape, whole), falling
        // back to the mod state's live text. A document without roads is the degenerate cue —
        // `simRun` tours the checkpoints inside the fence and answers in the same record shape
        // (2026-12-06 用户口径：roads 有无决定模拟走 mod 还是退化).
        val mod = campusDocumentText() ?: modState?.state?.value?.text?.takeIf { it.isNotBlank() }
        if (mod == null) {
            DiagnosticsLog.w(TAG, "generate refused: no mod text")
            _uiState.update { it.copy(phase = SimulatorPhase.FAILED) }
            return
        }
        // The tap is accepted: cache the plan's sliders (2026-12-10 用户口径：每次点击生成时缓存)
        // — the record itself may still fail to build, the parameters are the runner's stated intent.
        cacheParams()
        generateJob = viewModelScope.launch {
            val sex = sexOf()
            if (sex == null) {
                DiagnosticsLog.w(TAG, "generate refused: no account sex")
                _uiState.update { it.copy(phase = SimulatorPhase.FAILED) }
                return@launch
            }
            val request = SimRequest(
                modJson = mod,
                sex = sex,
                startPoint = state.startPoint,
                targetMeters = state.distanceMeters,
                seed = (nowMillis() / 1000 + reroll * REROLL_STEP_SECONDS) and 0x7FFFFFFF,
                params = PhysioParams.wireOf(state.physio),
            )
            reroll++
            // A new generation replaces whatever was being sent: the old record's retry chain
            // would otherwise keep reporting a run the page no longer shows.
            uploadJob?.cancel()
            cooldownJob?.cancel()
            previewedRecord = null
            pendingUpload = null
            pendingUploadContext = null
            uploadAttempt = 0
            _uiState.update {
                it.copy(
                    phase = SimulatorPhase.GENERATING,
                    preview = null,
                    uploadState = null,
                    uploadDialog = null,
                    uploadCooldown = false,
                )
            }
            val built = withContext(computeDispatcher) { buildRecord(request, zone) }
            val alreadyToday = runCatching { creditedTodayMeters() }.getOrDefault(0)
            built
                .onSuccess { raw -> preview(raw, request, alreadyToday) }
                .onFailure { error ->
                    DiagnosticsLog.w(TAG, "generate failed: ${error.message}")
                    _uiState.update { it.copy(phase = SimulatorPhase.FAILED) }
                }
        }
    }

    /**
     * The campus document as the sim request's `mod` text, or null when the store has nothing for
     * this school. The whole document (mod shape + `yaw` ledger) is what the FFI door takes.
     */
    private fun campusDocumentText(): String? {
        val repository = campusRepository ?: return null
        val school = school().orEmpty()
        if (school.isBlank()) return null
        return runCatching {
            kotlinx.coroutines.runBlocking {
                val digest = gh.shizkmoon.yawworld.data.schoolroads.SchoolKey.digestOf(school)
                repository.document(digest)?.toJson()
            }
        }.getOrNull()
    }

    /**
     * Where the generator reads the account's sex from. The account domain satisfies it in
     * production; a test satisfies it with a fixture, because the repository's HTTP face is not
     * something a JVM test should stand up.
     */
    interface GenderSource {
        /** `UserInfo.sex` as the wire sent it: 1 male, 0 female, -1 unset. Null when unknown. */
        suspend fun sex(): Int?
    }

    /** The account's sex as the server sends it (1 male, 0 female); null when unknown. */
    private suspend fun sexOf(): Int? {
        val sex = profileRepository?.sex() ?: return null
        return when (sex) {
            PROFILE_SEX_MALE, PROFILE_SEX_FEMALE -> sex
            else -> null
        }
    }

    /**
     * mod 的两个准入判定（[NativeCore.modCovers]，窗口/学期判定的唯一实现），以
     * `(键, 值)` 对的形式给进 yws 的 simPreview 请求——判定缺席（规则没带该阈值）不进请求，
     * yws 自己的兜底解析按「无阈值=不判」接住。
     */
    private fun modCoversVerdicts(modJson: String, startMillis: Long, zoneOffset: Int): List<Pair<String, Boolean>> {
        val answer = coreAnswer(
            modCovers(
                coreRequest {
                    addProperty("text", modJson)
                    addProperty("startMillis", startMillis)
                    addProperty("zoneOffsetSeconds", zoneOffset)
                },
            ),
        )
        answer.get("error")?.takeIf { it.isJsonPrimitive }?.let { error ->
            DiagnosticsLog.w(TAG, "modCovers failed: ${error.asString}")
            return emptyList()
        }
        return listOf("inValidTime", "inValidDate").mapNotNull { key ->
            answer.get(key)?.takeIf { !it.isJsonNull && it.isJsonPrimitive }?.asBoolean?.let { key to it }
        }
    }

    /** Publishes a built record as the preview: the map's polyline and the numbers beside it. */
    private fun preview(raw: String, request: SimRequest, alreadyToday: Int) {
        // The six stats and their verdicts are the record's own answer (yws 的 simPreview，判定
        // 与计入都在那边): the door carries a refused plan's own error through, so the page fails
        // the same way simRun would have. The start stamp is the same truncation the door applies
        // (start = now − total_sec 截断)，预计算它只为把 mod 的两个准入判定先在 core 算好——
        // 窗口/学期判定的唯一实现在 NativeCore.modCovers，yws 收事实不收第二份规则。
        val now = nowMillis()
        val zoneOffset = ZoneId.systemDefault().rules.getOffset(Instant.now()).totalSeconds
        val totalSec = runCatching { JsonParser.parseString(raw).asJsonObject.get("total_sec")?.takeIf { it.isJsonPrimitive }?.asDouble }
            .getOrNull() ?: 0.0
        val startEpochMillis = now - (totalSec.toLong()) * 1000
        // 没有窗口/学期阈值时判定是 null：省略键，yws 的兜底解析（无规则=不判）接住。
        val requestJson = coreRequest {
            addProperty("raw", raw)
            addProperty("mod", request.modJson)
            addProperty("sex", request.sex)
            addProperty("nowMillis", now)
            addProperty("alreadyToday", alreadyToday)
            addProperty("zoneOffsetSeconds", zoneOffset)
            modCoversVerdicts(request.modJson, startEpochMillis, zoneOffset).forEach { (key, value) ->
                addProperty(key, value)
            }
        }
        val answer = coreAnswer(simPreview(requestJson))
        if (answer.has("error")) {
            DiagnosticsLog.w(TAG, "generate failed: ${answer.textAt("error")}")
            _uiState.update { it.copy(phase = SimulatorPhase.FAILED) }
            return
        }
        fun longAt(key: String): Long = answer.get(key)?.takeIf { it.isJsonPrimitive }?.asLong ?: 0L
        fun intAt(key: String): Int = answer.get(key)?.takeIf { it.isJsonPrimitive }?.asInt ?: 0
        fun boolAt(key: String): Boolean = answer.get(key)?.takeIf { it.isJsonPrimitive }?.asBoolean ?: false
        // The record itself is parsed for the map and the upload chain only; the stamp is the
        // answer's own start (the submission chain's rule, applied inside the door).
        val record = SimRecordBuilder.parse(raw, startEpochMillis)
        previewedRecord = PreviewedRecord(record = record, request = request)
        val preview = RecordPreview(
            track = record.samples.map { sample -> sample.point },
            distanceMeters = intAt("distanceMeters"),
            durationSeconds = longAt("durationSeconds"),
            paceSecondsPerKm = intAt("paceSecondsPerKm"),
            cadenceSpm = intAt("cadenceSpm"),
            startEpochMillis = startEpochMillis,
            creditedMeters = intAt("creditedMeters"),
            paceTooSlow = boolAt("paceTooSlow"),
            paceTooFast = boolAt("paceTooFast"),
            cadenceTooLow = boolAt("cadenceTooLow"),
            cadenceTooHigh = boolAt("cadenceTooHigh"),
            outsideValidTime = boolAt("outsideValidTime"),
            outsideValidDate = boolAt("outsideValidDate"),
        )
        _uiState.update {
            it.copy(
                phase = SimulatorPhase.PREVIEWED,
                preview = preview,
            )
        }
        DiagnosticsLog.i(
            TAG,
            "previewed distance=${preview.distanceMeters} duration=${preview.durationSeconds}s " +
                "pace=${preview.paceSecondsPerKm}s/km cadence=${preview.cadenceSpm}spm " +
                "samples=${record.samples.size} qualified=${preview.qualified} " +
                "credited=${preview.creditedMeters}",
        )
    }

    /** The sim call. Pure apart from the injected call; off the main thread. */
    private fun buildRecord(request: SimRequest, zone: RunZoneData): Result<String> {
        return runCatching {
            val serverPoints = zone.checkpoints
            // The picked start point rides the request; 生成 is gated on a pick (canGenerate).
            val start = checkNotNull(request.startPoint)
            simulate(
                SimRecordBuilder.requestJson(
                    modJson = request.modJson,
                    start = start,
                    checkpoints = serverPoints,
                    sex = request.sex,
                    targetMeters = request.targetMeters,
                    seed = request.seed,
                    params = request.params,
                ),
            )
        }
    }

    // ---- upload (commit the preview) --------------------------------------

    /**
     * Sends the previewed record: mint its upload snapshot, then hand it to [SimulatorUpload].
     *
     * Only a qualified record reaches here — the button is disabled otherwise, and `canUpload` is
     * the other half of the same rule. It sends exactly what 生成 drew — the captured
     * [PreviewedRecord], never the form as it stands now.
     */
    fun upload() {
        if (!_uiState.value.canUpload) return
        val previewed = previewedRecord ?: return
        val zone = loadedZone ?: return
        cooldownJob?.cancel()
        uploadJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    phase = SimulatorPhase.SENDING,
                    uploadDialog = null,
                    uploadCooldown = false,
                )
            }
            send(previewed.record, zone)
        }
    }

    /**
     * 重新上传：上一次发送失败后，把内存里的同一份记录重发。
     *
     * 同一个 [SavedRun] 带着第一次铸好的快照，所以 `uuid` 不变——服务端把重发认作同一条记录，
     * 不会产生第二条。按钮在失败后先冷却 [RETRY_COOLDOWN_MILLIS] 再激活（2026-12-07 用户口径）。
     */
    fun retryUpload() {
        if (!_uiState.value.canRetryUpload) return
        val run = pendingUpload ?: return
        val context = pendingUploadContext ?: return
        cooldownJob?.cancel()
        uploadJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    phase = SimulatorPhase.SENDING,
                    uploadDialog = null,
                    uploadCooldown = false,
                )
            }
            sendPrepared(run, context)
        }
    }

    /** Close the failure dialog. The record stays in memory for 重新上传; the next send clears it. */
    fun dismissUploadDialog() {
        _uiState.update { it.copy(uploadDialog = null) }
    }

    /**
     * Build the record and send it, or say why it is not leaving the phone.
     *
     * Nothing is written to disk: the record is the in-memory [SavedRun] below, kept only while
     * the upload is pending. The server keeps its own copy of the ones that land, and the runner
     * can regenerate one that does not with a single tap.
     */
    private suspend fun send(
        record: SimRecordBuilder.SimRecord,
        zone: RunZoneData,
    ) {
        val session = uploadSession()
        val teacherName = accountDomain.selectedTeacher.value?.name ?: UNBOUND_TEACHER
        val unid = session?.unid?.toIntOrNull() ?: -1
        // The generator reaches every mandatory point (that is what it is for), so the rows are the
        // whole set with the visit flag set and `position` as the server's array index.
        val fivePoints = serverCheckpoints().mapIndexed { index, checkpoint ->
            RunFivePoint(
                id = checkpoint.id,
                pointName = checkpoint.name,
                gcj02 = checkpoint.gcj02,
                isFixed = checkpoint.isFixed,
                isPass = true,
                position = index,
            )
        }
        val startMillis = record.samples.first().timestampMillis
        val stopMillis = record.samples.last().timestampMillis
        val run = SavedRun(
            id = "gen-$startMillis",
            startedAt = localDateTimeOf(startMillis),
            endedAt = localDateTimeOf(stopMillis),
            startedAtEpochMillis = startMillis,
            calibratedStartEpochMillis = startMillis,
            stoppedAtEpochMillis = stopMillis,
            durationMillis = record.durationSeconds * 1000L,
            distanceMeters = record.distanceMeters,
            checkpointsPassed = fivePoints.size,
            checkpointsTotal = fivePoints.size,
            coachName = teacherName,
            zoneName = zone.zone?.name ?: UNKNOWN_ZONE,
            samples = record.samples,
            stepsPerTenSec = record.stepsPerTenSec,
            speedPerTenSec = record.speedPerTenSec,
            totalSteps = record.totalSteps,
            unid = unid,
            ownerUid = session?.uid ?: -1,
            fivePoints = fivePoints,
            geoFencesJson = zone.geoFencesJson,
            runAreaId = zone.policy.runAreaId,
            freedomElectronicFence = zone.policy.freedomElectronicFence,
            sequential = zone.policy.mode == RunMode.SEQUENCE,
            complete = true,
        )
        val context = session?.let {
            UploadContext(
                uid = it.uid,
                unid = unid,
                selDistance = zone.policy.minDistance,
                policy = zone.policy.policy,
                selMinRunTimeSeconds = zone.policy.minRunTime,
                timeInterval = zone.policy.timeInterval,
                unqualifiedRate = zone.policy.unqualifiedRate,
                stepBottom = zone.policy.stepBottom,
                intervalStepModel = zone.policy.intervalStepModel,
                speedStandard = zone.policy.speedStandard,
                speedTop = zone.policy.speedTop,
                stepTop = zone.policy.stepTop,
                teacherName = teacherName,
                unauthorized = uploadUnauthorized(),
                addressCity = modState?.state?.value?.doc?.addressCity ?: "",
            )
        }
        val uploadable = RunCompletion.isUploadable(
            run.durationMillis / 1000,
            run.distanceMeters.toDouble(),
        )
        val prepared = if (upload != null && context != null && uploadable) {
            upload.prepared(run, context)
        } else {
            null
        }
        DiagnosticsLog.i(
            TAG,
            "generated distance=${run.distanceMeters} " +
                "duration=${run.durationMillis / 1000}s samples=${run.samples.size} " +
                "rows=${run.stepsPerTenSec.size} steps=${run.totalSteps} " +
                "uploading=${prepared != null}",
        )
        if (prepared == null || context == null) {
            previewedRecord = null
            pendingUpload = null
            pendingUploadContext = null
            uploadAttempt = 0
            // Nothing left the phone and there is nothing to say on the page: the upload button is
            // grey again, and the reason goes to the log (no channel / no session / under the gate).
            DiagnosticsLog.w(
                TAG,
                when {
                    upload == null -> "upload refused: no upload path"
                    context == null -> "upload refused: no session"
                    !uploadable -> "upload refused: under the ${RunCompletion.MIN_UPLOAD_TIME_SECONDS}s/" +
                        "${RunCompletion.MIN_UPLOAD_DISTANCE_METERS.toInt()}m gate"
                    else -> "upload refused: the record has no track"
                },
            )
            _uiState.update {
                it.copy(
                    phase = SimulatorPhase.SENT,
                    preview = null,
                    uploadState = null,
                )
            }
            return
        }
        pendingUpload = prepared
        pendingUploadContext = context
        previewedRecord = null
        _uiState.update {
            it.copy(
                phase = SimulatorPhase.SENDING,
                preview = null,
                uploadState = UploadState.PENDING,
            )
        }
        sendPrepared(prepared, context)
    }

    /**
     * Send [run] once — there is no automatic retry (2026-12-07 用户口径：退役自动重试).
     *
     * A failure (transport or the server's refusal alike) puts the reason into [uploadDialog] and
     * hands 重新上传 to the runner after a cooldown; an upload releases the record and lands as
     * 「上传成功」 on the greyed button plus the page's toast. Every attempt's verdict goes to the
     * log; the page reads only the phase and [SimulatorUiState.uploadState].
     */
    private suspend fun sendPrepared(run: SavedRun, context: UploadContext) {
        val sender = upload ?: return
        uploadAttempt++
        val result = try {
            sender.send(run, context)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            UploadResult.Failed(error.message ?: error.javaClass.simpleName)
        }
        DiagnosticsLog.i(TAG, formatNote(uploadAttempt, result))
        when (result) {
            is UploadResult.Uploaded -> {
                pendingUpload = null
                pendingUploadContext = null
                uploadAttempt = 0
                _uiState.update {
                    it.copy(phase = SimulatorPhase.SENT, uploadState = UploadState.UPLOADED)
                }
                _uploadSuccess.tryEmit(Unit)
            }

            is UploadResult.Refused -> failSend(dialogText(result))
            is UploadResult.Failed -> failSend(result.reason)

            // send() 已预先排除「低于官方界值」与快照铸不出的情形；一条已备好的记录再走到这里
            // 只能是内部错误，就地崩溃（fast-fail）而不是静默吞掉。
            UploadResult.NotSent -> error("send answered NotSent for a prepared record")
        }
    }

    /** The button's 重新上传 gate for a failed send: the reason, a cooldown, the record in memory. */
    private fun failSend(dialog: String) {
        _uiState.update {
            it.copy(
                phase = SimulatorPhase.SENT,
                uploadState = UploadState.PENDING,
                uploadDialog = dialog,
            )
        }
        startRetryCooldown()
    }

    private fun startRetryCooldown() {
        _uiState.update { it.copy(uploadCooldown = true) }
        cooldownJob?.cancel()
        cooldownJob = viewModelScope.launch {
            delay(RETRY_COOLDOWN_MILLIS)
            _uiState.update { it.copy(uploadCooldown = false) }
        }
    }

    /** The dialog's words for a refusal: what refused it, then the server's own sentence. */
    private fun dialogText(result: UploadResult.Refused): String = buildString {
        result.subject?.takeIf { it.isNotBlank() }?.let {
            append(it)
            append('\n')
        }
        append(result.message)
    }

    /** One diagnostics line per attempt, in the runner's words plus the server's own sentence. */
    private fun formatNote(attempt: Int, result: UploadResult): String = when (result) {
        is UploadResult.Uploaded ->
            if (result.duplicate) "第 $attempt 次 · 重复提交（服务端视为已上传）" else "第 $attempt 次 · 上传成功"
        is UploadResult.Refused -> buildString {
            append("第 ").append(attempt).append(" 次 · 服务端拒绝")
            result.subject?.takeIf { it.isNotBlank() }?.let { append("（").append(it).append("）") }
            append("：").append(result.message)
        }
        is UploadResult.Failed -> "第 $attempt 次 · 上传失败：${result.reason}"
        UploadResult.NotSent -> "第 $attempt 次 · 未发送：低于官方 ${
            RunCompletion.MIN_UPLOAD_TIME_SECONDS
        }s/${RunCompletion.MIN_UPLOAD_DISTANCE_METERS.toInt()}m 界值"
    }

    /** The plan one 生成 tap commits to; captured so the build cannot read a moving form. */
    private data class SimRequest(
        val modJson: String,
        val sex: Int,
        /** The picked start point, GCJ-02; 生成 is gated on it, so the page never sends null. */
        val startPoint: GeoPoint?,
        /** The mileage target, metres; the sim checks it against the mod's rules bounds. */
        val targetMeters: Double,
        /** The sim's seed; one step per tap makes each tap a different record. */
        val seed: Long,
        /** The physiological overrides, or null when every slider sits at the model default. */
        val params: JsonObject?,
    )

    /**
     * What 生成 built and 上传 will commit: the record, and the request it was built from.
     *
     * The request is captured here rather than re-read from the form at 上传 time: a slider nudged
     * between the two taps would otherwise send a record whose distance disagrees with the
     * geometry under it.
     */
    private data class PreviewedRecord(
        val record: SimRecordBuilder.SimRecord,
        val request: SimRequest,
    )

    companion object {
        const val TAG = "Simulator"

        /**
         * 一学期（约 4 个月）：fence/policy 是校区级准常量（2026-12-05 用户口径），campus 文档
         * 的段超过这个年龄才走官方链刷新。与实跑页同口径。
         */
        const val CAMPUS_MAX_AGE_MILLIS = 120L * 24L * 60L * 60L * 1000L

        // The floors are the upload gate's, with room to spare: the shortest plan this page can
        // express is 0.5 km, above `save/record`'s 30 s and 100 m gate. The ceiling is the sim's
        // own sanity bound. Both are the fall-back band only — once the mod's rule band arrives
        // (`minDistance`/`dayGoal`) the slider rides it, and the default target is that band's
        // top (2026-12-05 用户口径：目标里程默认值拉满).
        const val MIN_DISTANCE_KM = 0.5f
        const val MAX_DISTANCE_KM = 21f

        /** Profile sex constants (`ProfileUser.SEX_*`) without importing the class here. */
        const val PROFILE_SEX_MALE = 1
        const val PROFILE_SEX_FEMALE = 0

        /** `runModePolicy`'s "outside the scoring window" business error. */
        const val SCORING_WINDOW_REJECTION = 11016

        const val UNKNOWN_ZONE = "未识别校园区"
        const val UNBOUND_TEACHER = "未绑定"

        /** How far each 生成 tap advances the sim's seed, in seconds. */
        private const val REROLL_STEP_SECONDS = 1L

        /**
         * 上传失败到「重新上传」激活之间的冷却（2026-12-07 用户口径：失败弹窗报错，按钮先冷却
         * 5 秒再激活）——给用户一点读完弹窗的间隙，也防住手滑连点重发同一条记录。
         */
        const val RETRY_COOLDOWN_MILLIS = 5_000L

        fun factory(container: AppContainer): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                SimulatorViewModel(
                    pointSource = container.simulatorPoints,
                    checkpointBoard = container.checkpointBoard,
                    accountDomain = container.accountDomain,
                    campusRepository = container.campusRepository,
                    upload = container.simulatorUpload,
                    uploadSession = { container.sessionStore.session.value },
                    uploadUnauthorized = { container.unauthorized },
                    locationAnchor = { container.locationProvider.currentFix()?.gcj02 },
                    school = { container.sessionStore.session.value?.school },
                    schoolRoadsRepository = container.schoolRoadsRepository,
                    modState = container.schoolModState,
                    profileRepository = object : GenderSource {
                        override suspend fun sex(): Int? =
                            container.accountDomain.profile?.sex?.takeIf { it == 0 || it == 1 }
                    },
                    creditedTodayMeters = { container.creditedTodayMeters() },
                    paramsStore = container.simulatorParamsStore,
                )
            }
        }
    }
}

private fun localDateTimeOf(epochMillis: Long): LocalDateTime =
    Instant.ofEpochMilli(epochMillis).atZone(ZoneId.systemDefault()).toLocalDateTime()
