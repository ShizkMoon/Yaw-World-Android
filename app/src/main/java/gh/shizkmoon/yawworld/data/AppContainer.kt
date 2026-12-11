package gh.shizkmoon.yawworld.data

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import gh.shizkmoon.yawworld.data.api.ApiEnvelopes
import gh.shizkmoon.yawworld.data.api.EntityCodec
import gh.shizkmoon.yawworld.data.api.coreAnswer
import gh.shizkmoon.yawworld.data.api.coreRequest
import gh.shizkmoon.yawworld.data.api.textAt
import gh.shizkmoon.yawworld.data.diagnostics.DiagnosticsLog
import gh.shizkmoon.yawworld.data.diagnostics.DiagnosticsStore
import gh.shizkmoon.yawworld.data.model.entity.HomePageInfo
import gh.shizkmoon.yawworld.data.schoolroads.RemoteSchoolModRepository
import gh.shizkmoon.yawworld.data.schoolroads.RemoteSchoolRoadsRepository
import gh.shizkmoon.yawworld.data.schoolroads.SchoolKey
import gh.shizkmoon.yawworld.data.schoolroads.SchoolModRepository
import gh.shizkmoon.yawworld.data.schoolroads.SchoolModState
import gh.shizkmoon.yawworld.data.schoolroads.SchoolRoadsDebug
import gh.shizkmoon.yawworld.data.schoolroads.SchoolRoadsRepository
import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import gh.shizkmoon.yawworld.BuildConfig
import gh.shizkmoon.yawworld.data.account.AccountDomain
import gh.shizkmoon.yawworld.data.account.FileAccountStore
import gh.shizkmoon.yawworld.data.api.CoreGateway
import gh.shizkmoon.yawworld.data.api.DebugOverrides
import gh.shizkmoon.yawworld.data.api.DeviceIdentity
import gh.shizkmoon.yawworld.data.api.NativeCore
import gh.shizkmoon.yawworld.data.api.NativeSession
import gh.shizkmoon.yawworld.data.api.NativeData
import gh.shizkmoon.yawworld.data.api.NativeSimulator
import gh.shizkmoon.yawworld.data.api.SportsWorldApi
import gh.shizkmoon.yawworld.data.auth.AuthRepository
import gh.shizkmoon.yawworld.data.auth.RememberedCredentialsStore
import gh.shizkmoon.yawworld.data.auth.RemoteAuthRepository
import gh.shizkmoon.yawworld.data.campus.CampusRepository
import gh.shizkmoon.yawworld.data.campus.CampusStore
import gh.shizkmoon.yawworld.data.campus.FileCampusStore
import gh.shizkmoon.yawworld.data.location.AndroidLocationSource
import gh.shizkmoon.yawworld.data.runarea.CampusZoneRepository
import gh.shizkmoon.yawworld.data.runarea.CheckpointBoard
import gh.shizkmoon.yawworld.data.runarea.CheckpointRepository
import gh.shizkmoon.yawworld.data.runarea.ModRunZoneParser
import gh.shizkmoon.yawworld.data.runarea.ModRunZoneSource
import gh.shizkmoon.yawworld.data.runarea.PointChain
import gh.shizkmoon.yawworld.data.runarea.SimulatorPointSource
import gh.shizkmoon.yawworld.data.location.DefaultLocationProvider
import gh.shizkmoon.yawworld.data.runarea.RemoteCampusZoneRepository
import gh.shizkmoon.yawworld.data.runarea.RemoteCheckpointRepository
import gh.shizkmoon.yawworld.data.runarea.RemoteRunFenceRepository
import gh.shizkmoon.yawworld.data.runarea.RunFenceRepository
import gh.shizkmoon.yawworld.data.location.RuntimePermissionGate
import gh.shizkmoon.yawworld.data.profile.ProfileRepository
import gh.shizkmoon.yawworld.data.profile.ProfileSnapshot
import gh.shizkmoon.yawworld.data.profile.ProfileUser
import gh.shizkmoon.yawworld.data.profile.RemoteProfileRepository
import gh.shizkmoon.yawworld.data.run.RemoteRunPolicyRepository
import gh.shizkmoon.yawworld.data.run.RunPolicyRepository
import gh.shizkmoon.yawworld.data.run.sensor.AndroidRunSensorRecorder
import gh.shizkmoon.yawworld.data.run.sensor.RunSensorRecorder
import gh.shizkmoon.yawworld.data.run.track.TrackStore
import gh.shizkmoon.yawworld.data.run.track.SavedRun
import gh.shizkmoon.yawworld.data.run.upload.HttpRunUploadGateway
import gh.shizkmoon.yawworld.data.run.upload.PendingUploadRecovery
import gh.shizkmoon.yawworld.data.run.upload.RunnerProfile
import gh.shizkmoon.yawworld.data.run.history.RunHistoryRepository
import gh.shizkmoon.yawworld.data.run.upload.RunUploadQueue
import gh.shizkmoon.yawworld.data.run.upload.RunUploadRepository
import gh.shizkmoon.yawworld.data.run.upload.SimulatorUpload
import gh.shizkmoon.yawworld.data.run.upload.UploadContext
import gh.shizkmoon.yawworld.data.run.upload.UploadPermissions
import gh.shizkmoon.yawworld.data.session.SessionStore
import gh.shizkmoon.yawworld.data.teacher.RemoteTeacherRepository
import gh.shizkmoon.yawworld.data.teacher.TeacherRepository
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Official server base URL; core signs requests against this same origin (`session::DEFAULT_BASE_URL`). */
private const val SERVER_BASE_URL = "https://run.gxapp.iydsj.com"

/** One channel: the official server, fixed in [SERVER_BASE_URL]. */
class AppContainer(context: Context) {
    private val appContext = context.applicationContext

    val sessionStore = SessionStore(appContext)
    val deviceIdentity = DeviceIdentity(appContext)

    /** The login screen's 记住密码: prefilled credentials, wiped on 退出登录. */
    val rememberedCredentials = RememberedCredentialsStore(appContext)

    /** Debug builds can try another `loginType` through overrides.json without a rebuild. */
    private val overrides: DebugOverrides? =
        if (BuildConfig.DEBUG) DebugOverrides(appContext) else null

    /**
     * The whole network layer. Every call goes to `NativeProtocol.apiCall` with a row name; the app
     * holds no HTTP client, no header block and no cipher of its own.
     */
    private val api: CoreGateway = run {
        // The checked-in `.so` carries its own version string; this checks it against
        // `NativeCore.expectedCoreVersion` so a stale artifact fails fast at launch.
        NativeCore.assertCoreVersion()
        // The simulator's checked-in `.so` reports its version the same way.
        NativeSimulator.assertSimulatorVersion()
        // Offline-device debugging: route the core through adb reverse. Rust sees no Android
        // proxy setting, so the URL must be handed over before the first call goes out.
        overrides?.proxyUrl()?.let { url ->
            val answer = NativeCore.setHttpProxy(url)
            DiagnosticsStore.append(
                DiagnosticsStore.LEVEL_INFO,
                "Launch",
                if ("\"ok\":true" in answer) "core 代理已设置 · $url"
                else "core 代理设置失败 · $answer",
            )
        }
        DiagnosticsStore.append(
            DiagnosticsStore.LEVEL_INFO,
            "Launch",
            "网络层装配完成 · core（" + NativeCore.version() + "）",
        )
        CoreGateway(
            sessions = sessionStore,
            device = deviceIdentity,
            server = SERVER_BASE_URL,
        )
    }

    val authRepository: AuthRepository = RemoteAuthRepository(
        api = api,
        sessionStore = sessionStore,
        server = SERVER_BASE_URL,
        overrides = overrides,
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    )

    val teacherRepository: TeacherRepository = RemoteTeacherRepository(api)

    /** The read side of run history: records paging, detail, and the OBS track. */
    val runHistoryRepository: RunHistoryRepository = RunHistoryRepository(api)

    /**
     * 今天已经被服务端计入的里程（米），模拟页预览据此扣每日上限。
     *
     * 截断与封顶的口径在 core（[NativeCore.creditedToday]，`data/credited.rs`）：这里只把
     * 今天的记录递进去。读不到历史或 mod 时按 0 处理：规则无从截断时如实按单条显示，预览照常可用。
     */
    /** 历史列表成表门（[NativeCore.historyForm]），今天的计入从这里读。 */
    private val historyForm: (String) -> String = { input -> NativeData.historyForm(input) }

    suspend fun creditedTodayMeters(): Int {
        val zone = ZoneId.systemDefault()
        val today = LocalDate.now(zone)
        // 一次 historyForm 拿全（成表 + 逐条计入，计入引擎按日分桶封顶——今天行的 credited
        // 就是服务端今天已经付出的那部分）。读不到历史或 mod 时按 0 处理。
        val rows = runHistoryRepository.loadAll().getOrNull()?.rawRecords ?: JsonArray()
        val answer = coreAnswer(
            historyForm(
                coreRequest {
                    add("records", rows)
                    addProperty("mod", schoolModState.state.value.text)
                    addProperty("sex", accountDomain.profile?.sex?.takeIf { it == 0 || it == 1 } ?: 1)
                    addProperty("zoneOffsetSeconds", zone.rules.getOffset(Instant.now()).totalSeconds)
                },
            ),
        )
        if (answer.has("error")) {
            DiagnosticsLog.w("CreditedToday", "history form refused: ${answer.textAt("error")}")
            return 0
        }
        val table = answer.getAsJsonArray("rows") ?: return 0
        return table.sumOf { row ->
            val obj = row.takeIf { it.isJsonObject }?.asJsonObject ?: return@sumOf 0
            val startMillis = obj.get("startedAtMillis")?.takeIf { it.isJsonPrimitive }?.asLong ?: 0L
            val isToday = Instant.ofEpochMilli(startMillis).atZone(zone).toLocalDate() == today
            if (isToday) obj.get("credited")?.takeIf { it.isJsonPrimitive }?.asLong ?: 0 else 0
        }.toInt()
    }

    /**
     * 账号的学期区间清单（`home/page.semesterInfo` 的 `{sid, sname, startDate, endDate}`），
     * 历史页按学期分组用。读失败抛错由调用方兜底（分组是展示增强，回退按日）。
     */
    val semesterSpans: suspend () -> List<gh.shizkmoon.yawworld.ui.history.RunHistoryViewModel.SemesterSpan> = {
        val envelope = ApiEnvelopes.read(api.homePage("{}"))
        val page = EntityCodec.decodeObject(envelope.data, HomePageInfo::class.java, "homePage")
        page.semesterInfo.orEmpty().map { info ->
            gh.shizkmoon.yawworld.ui.history.RunHistoryViewModel.SemesterSpan(
                sid = info.sid,
                name = info.sname.orEmpty(),
                startMillis = info.startDate,
                endMillis = info.endDate,
            )
        }
    }

    /** Every finished run is written here; the upload queue later rewrites its snapshot in place. */
    val trackStore = TrackStore(appContext)

    /**
     * Step and heart-rate collection for one run window.
     *
     * App-scoped because sensor registration is expensive and must outlive a screen; the run
     * screen calls `start(at)` when the run starts and `stop()` when it finishes. On a build whose
     * manifest does not declare `ACTIVITY_RECOGNITION`/`BODY_SENSORS` the recorder reports the
     * sensors as unavailable instead of inventing readings.
     */
    val runSensorRecorder: RunSensorRecorder = AndroidRunSensorRecorder(appContext)

    /** The one gateway the app uploads through; also the `gmttime` source for the run's start clock. */
    private val runUploadGateway = HttpRunUploadGateway(api, sessionDocumentFor = api::sessionDocumentFor)

    /**
     * `ServerDate.OooO0o()` 的服务器钟。开跑的 `startTime` 用它取，校正来自 [runUploadGateway]
     * 的 `gmttime`；一次校正失败时返回 `null`，控制器退回手机墙钟起跑。
     */
    val serverTimeSource: suspend () -> Long? = { runUploadGateway.serverTimeMillis() }

    /**
     * `SportRecord.unauthorized`（`OooOo.java:448`）：三个权限任何一个没授予就是 1。
     *
     * 本清单没有声明 `MANAGE_EXTERNAL_STORAGE` / `ACCESS_BACKGROUND_LOCATION`（见
     * `AndroidManifest.xml`），所以本机恒为 1 —— 官方在同样的清单下也是 1，这就是对齐。
     * 每次构包现查一遍，用户中途去设置里改权限也能反映到下一次上传；不缓存。
     */
    private val uploadPermissionProbe: (String) -> Boolean = { permission ->
        ContextCompat.checkSelfPermission(appContext, permission) == PackageManager.PERMISSION_GRANTED
    }

    /** 当前权限实况对应的 `unauthorized`，注入给每一个 [UploadContext] 构造点。 */
    val unauthorized: Int get() = UploadPermissions.unauthorized(uploadPermissionProbe)

    /** The send path both upload callers share: the real gateway, one call per attempt.
     * The mod's `validTime` windows ride with every attempt (per attempt: the mod can have been
     * switched between attempts) — the submission chain's admission test reads them in core. */
    private val runUploadRepository = RunUploadRepository(runUploadGateway) {
        schoolModState.state.value.doc?.validTime?.map { it.start to it.end }.orEmpty()
    }

    /**
     * The packet signs a calorie figure derived from the runner's body weight, exactly as the
     * official client does. The account store's cached profile answers it; a profile the store does
     * not have falls back to the dex's 67/54 kg, never to an invented weight.
     */
    private suspend fun uploadProfileOf(context: UploadContext): RunnerProfile? =
        accountDomain.profileOf(context.uid)?.let { profile ->
            RunnerProfile(weightKg = profile.weight, male = profile.sex == 1)
        }

    /**
     * Retryable `save/record` queue: one app-lifetime instance, so a failed upload survives the
     * run screen. Only the live-run record uses it; 模拟记录 is sent from the page's own memory.
     */
    val runUploadQueue: RunUploadQueue = RunUploadQueue(
        uploader = { input -> runUploadRepository.upload(input) },
        store = trackStore,
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
        profileFor = ::uploadProfileOf,
        contextFor = context@{ run ->
                // The row's own owner, not the signed-in session (2026-12-06 账号域整改): a
                // record made under one account is retried under that account even after a
                // switch. -1 (pre-field rows) keeps the old behaviour — the current session.
                val session = sessionStore.session.value
                val uid = run.ownerUid.takeIf { it >= 0 }
                    ?: session?.uid
                    ?: return@context null
                val owner = session ?: return@context null
                // A row that was never attempted has no rule snapshot to quote; minting one from
                // today's session would upload values the run did not run under.
                val snapshot = run.upload ?: return@context null
                UploadContext(
                    uid = uid,
                    unid = run.unid.takeIf { it >= 0 }
                        ?: owner.unid.toIntOrNull()
                        ?: -1,
                    selDistance = snapshot.selDistance,
                    policy = snapshot.policy,
                    selMinRunTimeSeconds = snapshot.selRunTime,
                    timeInterval = snapshot.timeInterval,
                    unqualifiedRate = snapshot.unqualifiedRate,
                    stepBottom = snapshot.stepBottom,
                    intervalStepModel = snapshot.intervalStepModel,
                    speedStandard = snapshot.speedStandard,
                    speedTop = snapshot.speedTop,
                    stepTop = snapshot.stepTop,
                    teacherName = snapshot.teacherName,
                    unauthorized = unauthorized,
                )
            },
    )

    /**
     * 模拟页的一次性上传：记录只在内存里，重试由页面自己的协程决定（2026-12-07 用户口径）。
     *
     * 它不碰 [TrackStore]，也不进 [runUploadQueue]：模拟记录用之即弃，历史页与学期进度读的是
     * 服务端接口。
     */
    val simulatorUpload: SimulatorUpload = SimulatorUpload(
        uploader = { input -> runUploadRepository.upload(input) },
        profileFor = ::uploadProfileOf,
    )

    /** App-lifetime scope for the recovery triggers; they must outlive any screen. */
    private val recoveryScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * Sends the records a previous process left `PENDING`.
     *
     * The queue's backoff dies with the process, and after the 2026-10-31 field run the stranded
     * row was never looked at again: the run page had reset to IDLE and nothing else read stored
     * rows. One round on cold start, one on every network return, each paced at one record per
     * five seconds — never a loop, never concurrent.
     */
    val pendingUploadRecovery: PendingUploadRecovery = PendingUploadRecovery(
        store = { trackStore.read() },
        queue = runUploadQueue,
        scope = recoveryScope,
    )

    init {
        // "Cold start" only means something once there is an account: a row's upload context is
        // the signed-in uid, so a round before sign-in would be a silent no-op that spent the one
        // trigger. The restored session is already in the flow at construction, so this fires on
        // the first frame for a returning user and on the first frame after login otherwise.
        recoveryScope.launch {
            sessionStore.session.filterNotNull().first()
            pendingUploadRecovery.onAppStarted()
        }
        registerNetworkRecovery()
    }

    /**
     * `onAvailable` is the only signal that the phone has a network again; without it a run that
     * failed in a dead zone stays `PENDING` until the next cold start.
     */
    private fun registerNetworkRecovery() {
        val recovery = pendingUploadRecovery ?: return
        val manager = appContext.getSystemService(ConnectivityManager::class.java) ?: return
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                recovery.onNetworkAvailable()
            }
        }
        runCatching { manager.registerNetworkCallback(request, callback) }
            .onFailure { error ->
                // Registration needs ACCESS_NETWORK_STATE; a failure must not stop the app, but it
                // does mean the only recovery path left is the cold start, so record it.
                DiagnosticsStore.append(
                    DiagnosticsStore.LEVEL_WARN,
                    "NetworkRecovery",
                    "网络回调注册失败：${error.javaClass.simpleName}: ${error.message.orEmpty().take(80)}",
                )
            }
    }

    /**
     * Campus id used by the run chain as `selectedUnid` / `selectUnid`.
     *
     * Mirrors `Utils.Oooo000()`: the run's chosen campus, else the account's own unid; `-1` when
     * neither is known. This client has no separate run-campus preference yet.
     */
    private val selectedUnid: () -> Int = {
        sessionStore.session.value?.unid?.toIntOrNull() ?: -1
    }

    /**
     * Run-area polygons (`POST api/v1/getGeoFenceForRun`). A failure is reported as one: there is
     * no bundled ring to fall back to, because a fake fence makes a run look legal.
     */
    val runFenceRepository: RunFenceRepository = RemoteRunFenceRepository(api)

    /**
     * Run-mode policy (`POST api/v70103/runModePolicy`) — the only source of `policy` and
     * `minDistance`; there is no local default.
     */
    val runPolicyRepository: RunPolicyRepository = RemoteRunPolicyRepository(
        api = api,
        // The runPolicy door signs the request with the session document, so it must arrive here;
        // the default (`{ "" }`) parses as JsonNull and the door refuses with
        // "session json: invalid type: null" (2026-12-07 真机复现，c3d8f3b 重构遗留).
        sessionDocument = { api.sessionDocumentFor() },
    )

    /**
     * Campus zones, drawn from the geofences above — `campus/zonelist` carries no polygon and
     * parsing it as one is what produced 0 zones before.
     */
    val campusZoneRepository: CampusZoneRepository = RemoteCampusZoneRepository(runFenceRepository)

    /** The session's campus name, as the run chain and the campus store both key on it. */
    private val schoolName: () -> String? = { sessionStore.session.value?.school }

    /**
     * Checkpoints for the run area. The campus document goes first (2026-12-07 用户口径：先缓存
     * 后 mod 最后官方): fence and rules out of the campus file (stored, then the school mod,
     * then the official chain — see [campusRepository]), points still the official route. A
     * document without a usable (fence, policy) falls through to the official chain
     * (policy → fence → points), which also owns every error sentence. There is no bundled
     * fallback: a failed chain is an error the screen states, because fake points made a run look
     * recorded when it never left the device.
     *
     * 实跑页专用：a school without a published mod must still run, so the official chain stays.
     * The 模拟 page retired it (2026-12-09，见 [simulatorPoints]).
     */
    val checkpointRepository: CheckpointRepository = RemoteCheckpointRepository(
        policyRepository = runPolicyRepository,
        fenceRepository = runFenceRepository,
        selectedUnid = selectedUnid,
        modZone = modZone@{
            val school = schoolName().orEmpty()
            val document = campusRepository.load(school)
            val sex = accountDomain.profile?.sex?.takeIf { it == 0 || it == 1 } ?: return@modZone null
            val policy = document.toRunPolicy(sex)
            if (policy == null || policy.minDistance <= 0) return@modZone null
            Triple(school, document.toJson(), sex)
        },
        modZoneSource = ModRunZoneSource { school, text, sex -> ModRunZoneParser.parse(text, sex, school) },
        fivePoint = { input -> NativeSession.fivePoint(input) },
        session = { api.sessionDocumentFor() },
    )

    /**
     * 模拟页的点链（2026-12-09 官方退化链退役）：fence/policy 已由 campus 文档给出，这里只向
     * 官方 v560 现取打卡点——模拟页不再有 runModePolicy/getGeoFenceForRun 的退化路径。失败
     * 原样交给页面（11016 的业务码在 cause 链上），没有任何兜底。
     */
    private val simulatorPointChain = PointChain(
        fivePoint = { input -> NativeSession.fivePoint(input) },
        session = { api.sessionDocumentFor() },
    )

    val simulatorPoints: SimulatorPointSource = SimulatorPointSource { policy, fence, anchor ->
        try {
            Result.success(simulatorPointChain.zone(policy, fence, anchor, selectedUnid()))
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Result.failure(error)
        }
    }

    /**
     * The run pages' shared in-process board of the latest live checkpoint answer (see
     * [CheckpointBoard]). The 实跑 page writes every successful chain, the 模拟 page reads before
     * it would spend its own point request. Memory only — the disk layer stays fence/policy.
     */
    val checkpointBoard = CheckpointBoard()

    /**
     * The record page's slider parameters, device-level (2026-12-10 用户口径：每次点击生成时缓存)
     * — not account-keyed and not cleared on sign-out: the sliders describe the phone owner's
     * body, not the account's.
     */
    val simulatorParamsStore: gh.shizkmoon.yawworld.data.simulator.SimulatorParamsStore =
        gh.shizkmoon.yawworld.data.simulator.SharedPreferencesSimulatorParamsStore(appContext)

    /**
     * The school mod for the record generator: roads, fence and per-gender rules in one document,
     * published by `yaw-world-school-modules`. The fetch face only — the document text itself is
     * cached inside the campus file (2026-12-06 校级合并：三处校级缓存并成一份).
     */
    val schoolModRepository: SchoolModRepository = RemoteSchoolModRepository(
        cacheDirectory = java.io.File(appContext.filesDir, "school-mods"),
    )


    /**
     * The campus-level store: one file per school digest (`files/campus/<digest>.json`), the mod
     * shape plus this client's `yaw` ledger. Serves fence/policy to the run chain, roads to the
     * overlay and the whole document to the simulator — the three former caches (run-zones,
     * school-roads, school-mods' text copies) are this one file now.
     */
    val campusStore: CampusStore = FileCampusStore(
        directory = java.io.File(appContext.filesDir, "campus"),
    )

    /**
     * The campus scheduler: digest → stored document → missing/stale segments re-asked in order
     * (roads from the mod; policy/fence stored → mod → official) → merged and written back.
     */
    val campusRepository: CampusRepository = CampusRepository(
        store = campusStore,
        mods = schoolModRepository,
        runPolicyRepository = runPolicyRepository,
        runFenceRepository = runFenceRepository,
        selectUnid = selectedUnid,
    )

    /**
     * The session's school-mod attributes ([SchoolModState]): the parsed rules/validTime/ref the
     * 我的 page's mod row and the record page's generation chain both read. The document text
     * comes from the campus store; the mod repository is asked only for the ref-switching face.
     */
    val schoolModState: SchoolModState = SchoolModState(
        repository = schoolModRepository,
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
        // 显式切换（模组弹窗选版本）后把新文档盖进校级缓存：模拟生成与地图读的是这份
        // 文件，只换 mod 仓库的文本会让两处版本不一致。
        onDownloaded = { school, pick ->
            campusRepository.applyModDocument(school, pick.text, pick.ref)
        },
    )

    /**
     * The school's own routing network, parsed from the mod's roads segment — the overlay and the
     * record generator read the same document, so a school is added by a pull request in the mods
     * repository and nothing here goes stale. A school whose document carries no roads reports
     * that plainly and the page keeps working on the basemap alone.
     */
    val schoolRoadsRepository: RemoteSchoolRoadsRepository = RemoteSchoolRoadsRepository(
        mods = schoolModRepository,
        debugDocument = {
            if (BuildConfig.DEBUG) {
                appContext.getExternalFilesDir(null)?.resolve(SchoolRoadsDebug.FILE_NAME)
            } else {
                null
            }
        },
    )

    /**
     * The account domain: one holder that watches the session's uid, loads the uid's cached
     * profile facts (campus, sex, weight, the semester's enrolment) and resets the process-wide
     * holders on a switch or a sign-out (2026-12-06 账号域整改).
     */
    val accountDomain: AccountDomain = AccountDomain(
        sessionRepository = sessionStore,
        store = FileAccountStore(appContext),
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
        onSwitch = listOf(
            { checkpointBoard.clear() },
        ),
    )

    init {
        // The account domain watches the session from the first frame: the restored session loads
        // its cached profile right away, a sign-out or a rejected session drops the holders.
        accountDomain.start()
    }


    /**
     * Profile source. Needs the signed-in user's display fields, which only the login screen has,
     * so it is built on demand instead of at container construction.
     */
    fun profileRepository(
        fallbackDisplayName: String,
        fallbackSchool: String,
        fallbackStudentNo: String,
    ): ProfileRepository {
        val fallback = ProfileSnapshot(
            user = ProfileUser(
                displayName = fallbackDisplayName,
                campusName = fallbackSchool,
                username = fallbackStudentNo,
            ),
        )
        return RemoteProfileRepository(
            api = api,
            uid = { sessionStore.session.value?.uid?.toString() },
            fallback = fallback,
            // The session's mod window judges which complete runs the server credits (有效次数)
            // and carries the `validDate` span the semester card measures against.
            modState = schoolModState,
            // The account store receives what this read learned (sex, weight, campus fields) and
            // hands back the cached facts when the read failed (2026-12-06 账号域整改).
            accountStore = accountDomain,
        )
    }

    /**
     * Single long-lived location subscription. Created lazily so the run screen's permission click
     * is what actually registers a provider — never app start.
     */
    val locationProvider: DefaultLocationProvider by lazy {
        val policy = AndroidLocationSource(appContext)
        DefaultLocationProvider(
            source = policy,
            permissions = RuntimePermissionGate {
                val fine = ContextCompat.checkSelfPermission(
                    appContext,
                    Manifest.permission.ACCESS_FINE_LOCATION,
                ) == PackageManager.PERMISSION_GRANTED
                val coarse = ContextCompat.checkSelfPermission(
                    appContext,
                    Manifest.permission.ACCESS_COARSE_LOCATION,
                ) == PackageManager.PERMISSION_GRANTED
                fine to coarse
            },
        )
    }
}
