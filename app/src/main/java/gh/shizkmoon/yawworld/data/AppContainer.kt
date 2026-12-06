package gh.shizkmoon.yawworld.data

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import gh.shizkmoon.yawworld.data.api.ApiEnvelopes
import gh.shizkmoon.yawworld.data.api.EntityCodec
import gh.shizkmoon.yawworld.data.diagnostics.DiagnosticsStore
import gh.shizkmoon.yawworld.data.model.entity.HomePageInfo
import gh.shizkmoon.yawworld.data.runarea.FileRunZoneCache
import gh.shizkmoon.yawworld.data.schoolroads.FileSchoolRoadsCache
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
import gh.shizkmoon.yawworld.data.api.CoreGateway
import gh.shizkmoon.yawworld.data.api.DebugOverrides
import gh.shizkmoon.yawworld.data.api.DeviceIdentity
import gh.shizkmoon.yawworld.data.api.NativeCore
import gh.shizkmoon.yawworld.data.api.NativeSimulator
import gh.shizkmoon.yawworld.data.api.SportsWorldApi
import gh.shizkmoon.yawworld.data.auth.AuthRepository
import gh.shizkmoon.yawworld.data.auth.GeeTestSettings
import gh.shizkmoon.yawworld.data.auth.RememberedCredentialsStore
import gh.shizkmoon.yawworld.data.auth.RemoteAuthRepository
import gh.shizkmoon.yawworld.data.location.AndroidLocationSource
import gh.shizkmoon.yawworld.data.runarea.CampusZoneRepository
import gh.shizkmoon.yawworld.data.runarea.CheckpointBoard
import gh.shizkmoon.yawworld.data.runarea.CheckpointRepository
import gh.shizkmoon.yawworld.data.runarea.ModRunZoneParser
import gh.shizkmoon.yawworld.data.runarea.ModRunZoneSource
import gh.shizkmoon.yawworld.data.location.DefaultLocationProvider
import gh.shizkmoon.yawworld.data.runarea.RemoteCampusZoneRepository
import gh.shizkmoon.yawworld.data.runarea.RemoteCheckpointRepository
import gh.shizkmoon.yawworld.data.runarea.RemoteRunFenceRepository
import gh.shizkmoon.yawworld.data.geocode.ReverseGeocoder
import gh.shizkmoon.yawworld.data.runarea.RunFenceRepository
import gh.shizkmoon.yawworld.data.runarea.RunZoneCache
import gh.shizkmoon.yawworld.data.location.RuntimePermissionGate
import gh.shizkmoon.yawworld.data.profile.ProfileRepository
import gh.shizkmoon.yawworld.data.profile.ProfileSnapshot
import gh.shizkmoon.yawworld.data.profile.ProfileUser
import gh.shizkmoon.yawworld.data.profile.RemoteProfileRepository
import gh.shizkmoon.yawworld.data.profile.RunProfileRepository
import gh.shizkmoon.yawworld.data.profile.TeacherCount
import gh.shizkmoon.yawworld.data.run.RemoteRunPolicyRepository
import gh.shizkmoon.yawworld.data.run.RunPolicyRepository
import gh.shizkmoon.yawworld.data.run.sensor.AndroidRunSensorRecorder
import gh.shizkmoon.yawworld.data.run.sensor.RunSensorRecorder
import gh.shizkmoon.yawworld.data.run.track.TrackStore
import gh.shizkmoon.yawworld.data.run.upload.HttpRunUploadGateway
import gh.shizkmoon.yawworld.data.run.upload.PendingUploadRecovery
import gh.shizkmoon.yawworld.data.run.upload.RunnerProfile
import gh.shizkmoon.yawworld.data.run.history.RunHistoryRepository
import gh.shizkmoon.yawworld.data.run.upload.RunUploadQueue
import gh.shizkmoon.yawworld.data.run.upload.RunUploadRepository
import gh.shizkmoon.yawworld.data.run.upload.UploadContext
import gh.shizkmoon.yawworld.data.run.upload.UploadPermissions
import gh.shizkmoon.yawworld.data.session.SessionStore
import gh.shizkmoon.yawworld.data.teacher.PreferencesTeacherBindingStorage
import gh.shizkmoon.yawworld.data.teacher.RemoteTeacherRepository
import gh.shizkmoon.yawworld.data.teacher.SelectedTeacherStore
import gh.shizkmoon.yawworld.data.teacher.TeacherRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Official server base URL; core signs requests against this same origin (`session::DEFAULT_BASE_URL`). */
private const val SERVER_BASE_URL = "https://run.gxapp.iydsj.com"

/** One channel: the official server, fixed in [SERVER_BASE_URL]. */
class AppContainer(context: Context) {
    private val appContext = context.applicationContext

    val sessionStore = SessionStore(appContext)
    val deviceIdentity = DeviceIdentity(appContext)

    /** The login screen's 记住密码: prefilled credentials, wiped on 退出登录. */
    val rememberedCredentials = RememberedCredentialsStore(appContext)

    /** The slider-automation switch, shown on the 我的 page and read by the captcha panel. */
    val geeTestSettings = GeeTestSettings(appContext)

    /** Debug builds can try another `loginType` through overrides.json without a rebuild. */
    private val overrides: DebugOverrides? =
        if (BuildConfig.DEBUG) DebugOverrides(appContext) else null

    /**
     * The whole network layer. Every call goes to `NativeCore.apiCall` with a row name; the app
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
    )

    val teacherRepository: TeacherRepository = RemoteTeacherRepository(api)

    /** The read side of run history: records paging, detail, and the OBS track. */
    val runHistoryRepository: RunHistoryRepository = RunHistoryRepository(api)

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
    private val runUploadGateway = HttpRunUploadGateway(api)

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

    /**
     * `SportRecord.address` 的来源：轨迹起点的逆地理，`省+市+区`。
     *
     * 高德 Web key 从 `BuildConfig.AMAP_WEB_KEY` 读（`-PAMAP_WEB_KEY=...`），缺省空——那时只用
     * Nominatim。两个都拿不到就是空串，与官方逆地理失败时的落库结果相同，上传照发。
     */
    private val reverseGeocoder: ReverseGeocoder = ReverseGeocoder.create(BuildConfig.AMAP_WEB_KEY)

    /**
     * Retryable `save/record` queue: one app-lifetime instance, so a failed upload survives the
     * run screen.
     */
    val runUploadQueue: RunUploadQueue = run {
        val repository = RunUploadRepository(runUploadGateway)
        val runProfile = RunProfileRepository(api)
        RunUploadQueue(
            uploader = { input -> repository.upload(input) },
            store = trackStore,
            scope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
            // The packet signs a calorie figure derived from the runner's body weight, exactly as
            // the official client does. Cached for the process; a failed read falls back to the
            // dex's 67/54 kg, never to an invented weight.
            profileFor = {
                runProfile.user()?.let { user ->
                    RunnerProfile(weightKg = user.weight, male = user.sex == ProfileUser.SEX_MALE)
                }
            },
            // 官方在定位回调里逆地理一次、存进 `SportRecord.address`；这里在入队时算一次，
            // 取轨迹起点。`TrackSample.point` 已是 GCJ-02，与高德接口的坐标系同源，不再做偏移。
            addressFor = { run ->
                val first = run.samples.firstOrNull()
                if (first == null) {
                    ""
                } else {
                    reverseGeocoder.resolve(first.point.latitude, first.point.longitude)
                }
            },
            contextFor = context@{ run ->
                val session = sessionStore.session.value ?: return@context null
                // A row that was never attempted has no rule snapshot to quote; minting one from
                // today's session would upload values the run did not run under.
                val snapshot = run.upload ?: return@context null
                UploadContext(
                    uid = session.uid,
                    unid = run.unid.takeIf { it >= 0 }
                        ?: session.unid.toIntOrNull()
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
    }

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
    val runPolicyRepository: RunPolicyRepository = RemoteRunPolicyRepository(api)

    /**
     * Campus zones, drawn from the geofences above — `campus/zonelist` carries no polygon and
     * parsing it as one is what produced 0 zones before.
     */
    val campusZoneRepository: CampusZoneRepository = RemoteCampusZoneRepository(runFenceRepository)

    /**
     * Checkpoints for the run area. The mod goes first (2026-12-05 用户口径：无缓存先 mod 后
     * 官方): fence and rules out of the school mod, points still the official route. A mod that
     * is missing or refuses falls through to the official chain (policy → fence → points), which
     * also owns every error sentence. There is no bundled fallback: a failed chain is an error
     * the screen states, because fake points made a run look recorded when it never left the
     * device.
     */
    val checkpointRepository: CheckpointRepository = RemoteCheckpointRepository(
        api = api,
        policyRepository = runPolicyRepository,
        fenceRepository = runFenceRepository,
        selectedUnid = selectedUnid,
        modZone = modZone@{
            if (schoolModState.state.value.text.isBlank()) return@modZone null
            val sex = runnerProfileRepository.user()?.sex ?: return@modZone null
            if (sex != 0 && sex != 1) return@modZone null
            schoolModState.state.value.text to sex
        },
        modZoneSource = ModRunZoneSource { text, sex -> ModRunZoneParser.parse(text, sex) },
    )

    /**
     * The run pages' shared in-process board of the latest live checkpoint answer (see
     * [CheckpointBoard]). The 实跑 page writes every successful chain, the 模拟 page reads before
     * it would spend its own point request. Memory only — the disk layer stays fence/policy.
     */
    val checkpointBoard = CheckpointBoard()

    /**
     * The school mod for the record generator: roads, fence and per-gender rules in one document,
     * published by `yaw-world-school-modules` (one hash-named file per campus, manifest-indexed).
     * Cached one file per mod hash, next to the road overlay's cache.
     */
    val schoolModRepository: SchoolModRepository = RemoteSchoolModRepository(
        cacheDirectory = java.io.File(appContext.filesDir, "school-mods"),
    )

    /**
     * The session's school-mod attributes ([SchoolModState]): the parsed rules/validTime/ref the
     * 我的 page's mod row and the record page's generation chain both read, loaded cache-first
     * through [schoolModRepository]. One process-lifetime holder, like the session itself.
     */
    val schoolModState: SchoolModState = SchoolModState(
        repository = schoolModRepository,
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    )

    /**
     * The school's own routing network, one file per school.
     *
     * The source is the school **mod** (`yaw-world-school-modules`, served over jsDelivr): its
     * `roads` segment is the overlay's FeatureCollection, so the map layer and the record
     * generator read the same document — a school is added by a pull request there and nothing
     * here goes stale. The mod itself is fetched on the first lookup (and cached by
     * [schoolModRepository]); the parsed network is cached per school digest on top. A school the
     * mods manifest does not know reports that plainly and the page keeps working on the basemap
     * alone.
     */
    val schoolRoadsRepository: RemoteSchoolRoadsRepository = RemoteSchoolRoadsRepository(
        cache = FileSchoolRoadsCache(java.io.File(appContext.filesDir, "school-roads")),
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
     * The signed-in runner's profile facts for the record generator: the sim picks the gender side
     * of the mod's rules from `UserInfo.sex`. Same cache semantics the upload queue's profile read
     * has — one process-lifetime `RunProfileRepository`, so the two callers share one request.
     */
    val runnerProfileRepository: RunProfileRepository = RunProfileRepository(api)

    /**
     * Last run-chain answer per school, on disk.
     *
     * The file key is the school-name digest, not the account: the answer's fields (fence, policy)
     * describe the campus, so every account of the same school reuses one file — that is also what
     * makes the fence available on a device that has never seen a scoring window, as long as any
     * same-school account ever cached it. Sign-out clears the session only, not this.
     *
     * The server allows three point requests per five minutes; without this every cold start and
     * every return from the background re-asked, got throttled, and the screen dropped the points
     * (and with them the campus fence).
     */
    val runZoneCache: RunZoneCache = FileRunZoneCache(
        directory = java.io.File(appContext.filesDir, "run-zones"),
        account = {
            sessionStore.session.value?.school?.let { SchoolKey.digestOf(it) }.orEmpty()
        },
    )

    /** Persisted: the binding has to survive a restart, the run records quote it as a snapshot. */
    val selectedTeacherStore = SelectedTeacherStore(PreferencesTeacherBindingStorage(appContext))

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
            // The same cached `student/get/class` read the 老师 page shows: the 我的 tab quotes
            // that list instead of issuing a second, possibly divergent one.
            teacherCount = {
                val teachers = teacherRepository.search("").getOrThrow()
                Result.success(
                    TeacherCount(
                        total = teachers.size,
                        bound = teachers.count { it.isBound },
                    ),
                )
            },
            runPolicyRepository = runPolicyRepository,
            // The campus id (`session.unid`), the same `selectUnid` the run chain sends.
            selectUnid = selectedUnid,
            // The session's mod window judges which complete runs the server credits (有效次数).
            modState = schoolModState,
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
