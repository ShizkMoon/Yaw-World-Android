package com.campusrun.client.data

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import com.campusrun.client.data.diagnostics.DiagnosticsStore
import com.campusrun.client.data.location.CampusBasemapRepository
import com.campusrun.client.data.location.FileCampusBasemapCache
import com.campusrun.client.data.location.FileRunZoneCache
import com.campusrun.client.data.location.FileSchoolRoadsCache
import com.campusrun.client.data.location.RemoteCampusBasemapRepository
import com.campusrun.client.data.location.RemoteSchoolRoadsRepository
import com.campusrun.client.data.location.SchoolRoadsDebug
import com.campusrun.client.data.location.SchoolRoadsRepository
import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import com.campusrun.client.BuildConfig
import com.campusrun.client.data.api.CoreGateway
import com.campusrun.client.data.api.DebugOverrides
import com.campusrun.client.data.api.DeviceIdentity
import com.campusrun.client.data.api.NativeCore
import com.campusrun.client.data.api.SportsWorldApi
import com.campusrun.client.data.api.TestAccount
import com.campusrun.client.data.auth.AuthRepository
import com.campusrun.client.data.auth.DemoAuthRepository
import com.campusrun.client.data.auth.RemoteAuthRepository
import com.campusrun.client.data.location.AndroidLocationSource
import com.campusrun.client.data.location.AssetCampusZoneRepository
import com.campusrun.client.data.location.CampusZoneRepository
import com.campusrun.client.data.location.CheckpointRepository
import com.campusrun.client.data.location.DefaultLocationProvider
import com.campusrun.client.data.location.DemoCheckpointRepository
import com.campusrun.client.data.location.DemoRunFenceRepository
import com.campusrun.client.data.location.RemoteCampusZoneRepository
import com.campusrun.client.data.location.RemoteCheckpointRepository
import com.campusrun.client.data.location.RemoteRunFenceRepository
import com.campusrun.client.data.location.ReverseGeocoder
import com.campusrun.client.data.location.RunFenceRepository
import com.campusrun.client.data.location.RunZoneCache
import com.campusrun.client.data.location.RuntimePermissionGate
import com.campusrun.client.data.profile.DemoProfileRepository
import com.campusrun.client.data.profile.ProfileRepository
import com.campusrun.client.data.profile.ProfileSnapshot
import com.campusrun.client.data.profile.ProfileUser
import com.campusrun.client.data.profile.RemoteProfileRepository
import com.campusrun.client.data.profile.RunProfileRepository
import com.campusrun.client.data.profile.TeacherCount
import com.campusrun.client.data.run.DemoRunPolicyRepository
import com.campusrun.client.data.run.RemoteRunPolicyRepository
import com.campusrun.client.data.run.RunPolicyRepository
import com.campusrun.client.data.run.sensor.AndroidRunSensorRecorder
import com.campusrun.client.data.run.sensor.RunSensorRecorder
import com.campusrun.client.data.run.track.TrackStore
import com.campusrun.client.data.run.upload.HttpRunUploadGateway
import com.campusrun.client.data.run.upload.PendingUploadRecovery
import com.campusrun.client.data.run.upload.RunnerProfile
import com.campusrun.client.data.run.upload.RunUploadQueue
import com.campusrun.client.data.run.upload.RunUploadRepository
import com.campusrun.client.data.run.upload.UploadContext
import com.campusrun.client.data.run.upload.UploadPermissions
import com.campusrun.client.data.session.SessionStore
import com.campusrun.client.data.teacher.DemoTeacherRepository
import com.campusrun.client.data.teacher.PreferencesTeacherBindingStorage
import com.campusrun.client.data.teacher.RemoteTeacherRepository
import com.campusrun.client.data.teacher.SelectedTeacherStore
import com.campusrun.client.data.teacher.TeacherRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Live mode is selected only by an explicitly supplied Base URL. With no URL the app stays in
 * local demo mode; a configured URL never silently falls back to demo on network failure.
 */
class AppContainer(context: Context) {
    private val appContext = context.applicationContext
    val isLive: Boolean = BuildConfig.SPORTS_WORLD_API_BASE_URL.isNotBlank()

    val sessionStore = SessionStore(appContext)
    val deviceIdentity = DeviceIdentity(appContext)

    /** Debug builds can try another `loginType` through overrides.json without a rebuild. */
    private val overrides: DebugOverrides? =
        if (BuildConfig.DEBUG) DebugOverrides(appContext) else null

    /**
     * Login prefill from `test-account.json` (debug only, see [TestAccount]). Exposed to the
     * login screen through [CampusRunApp][com.campusrun.client.ui.CampusRunApp]; a release build
     * has no reader and the sign-in click stays with the user either way.
     */
    val testAccount: TestAccount? = if (BuildConfig.DEBUG) TestAccount(appContext) else null

    /**
     * The whole network layer. Every call goes to `NativeCore.apiCall` with a row name; the app
     * holds no HTTP client, no header block and no cipher of its own.
     */
    private val api: SportsWorldApi? = if (isLive) {
        // `SHA256SUMS` proves the committed `.so` bytes are the ones on disk; it says nothing about
        // whether those bytes were built from the source this APK expects. This compares the
        // library's own version string against `NativeCore.expectedCoreVersion`.
        NativeCore.assertCoreVersion()
        DiagnosticsStore.append(
            DiagnosticsStore.LEVEL_INFO,
            "Launch",
            "Live 渠道装配完成 · 网络层=core（" + NativeCore.version() + "）",
        )
        CoreGateway(
            sessions = sessionStore,
            device = deviceIdentity,
            server = BuildConfig.SPORTS_WORLD_API_BASE_URL,
        )
    } else {
        null
    }

    val authRepository: AuthRepository = api?.let {
        RemoteAuthRepository(
            api = it,
            sessionStore = sessionStore,
            server = BuildConfig.SPORTS_WORLD_API_BASE_URL,
            overrides = overrides,
        )
    } ?: DemoAuthRepository()

    val teacherRepository: TeacherRepository = api?.let(::RemoteTeacherRepository)
        ?: DemoTeacherRepository()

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
    private val runUploadGateway: HttpRunUploadGateway? = api?.let(::HttpRunUploadGateway)

    /**
     * `ServerDate.OooO0o()` 的服务器钟。开跑的 `startTime` 用它取，校正来自 [runUploadGateway]
     * 的 `gmttime`。演示模式没有服务器，`null` → 控制器退回手机墙钟起跑。
     */
    val serverTimeSource: (suspend () -> Long?)? = runUploadGateway?.let { gateway ->
        { gateway.serverTimeMillis() }
    }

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
     * Retryable `save/record` queue. Null in demo mode, where there is no server to send to; live
     * mode gets one app-lifetime queue so a failed upload survives the run screen.
     */
    val runUploadQueue: RunUploadQueue? = api?.let { live ->
        val repository = RunUploadRepository(requireNotNull(runUploadGateway) { "gateway requires api" })
        val runProfile = RunProfileRepository(live)
        RunUploadQueue(
            uploader = { input -> repository.upload(input) },
            store = trackStore,
            scope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
            // The packet signs a calorie figure derived from the runner's body weight, exactly as
            // the official client does. Cached for the process; a failed read falls back to the
            // dex's 67/54 kg, never to an invented weight.
            profileFor = {
                runProfile.user()?.let { user ->
                    RunnerProfile(weightKg = user.weightKg, male = user.male)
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
                    timeIntervalSeconds = snapshot.timeIntervalSeconds,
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
    val pendingUploadRecovery: PendingUploadRecovery? = runUploadQueue?.let { queue ->
        PendingUploadRecovery(
            store = { trackStore.read() },
            queue = queue,
            scope = recoveryScope,
        )
    }

    init {
        // "Cold start" only means something once there is an account: a row's upload context is
        // the signed-in uid, so a round before sign-in would be a silent no-op that spent the one
        // trigger. The restored session is already in the flow at construction, so this fires on
        // the first frame for a returning user and on the first frame after login otherwise.
        recoveryScope.launch {
            sessionStore.session.filterNotNull().first()
            pendingUploadRecovery?.onAppStarted()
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
     * Run-area polygons (`POST api/v1/getGeoFenceForRun`). Live mode asks the server; demo mode
     * reuses the bundled fictional rings so the map still has a shape.
     */
    val runFenceRepository: RunFenceRepository = api?.let(::RemoteRunFenceRepository)
        ?: DemoRunFenceRepository(AssetCampusZoneRepository(appContext))

    /**
     * Run-mode policy (`POST api/v70103/runModePolicy`) — the only source of `policy` and
     * `minDistance`; there is no local default.
     */
    val runPolicyRepository: RunPolicyRepository = api?.let(::RemoteRunPolicyRepository)
        ?: DemoRunPolicyRepository()

    /**
     * Campus zones. Live mode draws them from the geofences above — `campus/zonelist` carries no
     * polygon and parsing it as one is what produced 0 zones before. Demo mode reads the bundled
     * fictional polygons.
     */
    val campusZoneRepository: CampusZoneRepository = if (isLive) {
        RemoteCampusZoneRepository(runFenceRepository)
    } else {
        AssetCampusZoneRepository(appContext)
    }

    /**
     * Checkpoints for the run area. Live mode walks the real chain: policy → fence → points.
     * There is no bundled fallback: a failed chain is an error the screen states, because fake
     * points made a run look recorded when it never left the device.
     */
    val checkpointRepository: CheckpointRepository = api?.let { live ->
        RemoteCheckpointRepository(
            api = live,
            policyRepository = runPolicyRepository,
            fenceRepository = runFenceRepository,
            selectedUnid = selectedUnid,
        )
    } ?: DemoCheckpointRepository(appContext)

    /**
     * On-device basemap builder (OSM → GCJ-02), keyed by the fence the server serves.
     *
     * This is what makes the map follow the account's campus instead of the one the APK was built
     * for. It is allowed to fail: the map then shows the run area alone.
     */
    val campusBasemapRepository: CampusBasemapRepository = RemoteCampusBasemapRepository(
        cache = FileCampusBasemapCache(java.io.File(appContext.filesDir, "basemaps")),
    )

    /**
     * The school's own routing network, one file per school.
     *
     * The manifest is published by `campus-nav` (`assets/school-roads.json`, served over jsDelivr)
     * and is the **only** copy — the app bundles neither the manifest nor any geometry, so a school
     * is added by a pull request there and nothing here goes stale. The manifest is fetched on the
     * first lookup and each network is cached per school. A school the manifest does not know
     * reports that plainly and the page keeps working on the basemap alone — which is also what a
     * demo account sees, because its campus is fictional.
     */
    val schoolRoadsRepository: RemoteSchoolRoadsRepository = RemoteSchoolRoadsRepository(
        cache = FileSchoolRoadsCache(java.io.File(appContext.filesDir, "school-roads")),
        debugDocument = {
            if (BuildConfig.DEBUG) {
                appContext.getExternalFilesDir(null)?.resolve(SchoolRoadsDebug.FILE_NAME)
            } else {
                null
            }
        },
    )

    /**
     * Last run-chain answer per account, on disk.
     *
     * The server allows three point requests per five minutes; without this every cold start and
     * every return from the background re-asked, got throttled, and the screen dropped the points
     * (and with them the campus fence the basemap is keyed by).
     */
    val runZoneCache: RunZoneCache = FileRunZoneCache(
        directory = java.io.File(appContext.filesDir, "run-zones"),
        account = { sessionStore.session.value?.uid?.toString().orEmpty() },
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
                school = fallbackSchool,
                studentNo = fallbackStudentNo,
            ),
        )
        return api?.let { live ->
            RemoteProfileRepository(
                api = live,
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
            )
        } ?: DemoProfileRepository(
            user = fallback.user,
            localStats = {
                val runs = trackStore.read()
                runs.sumOf { it.distanceMeters } / 1000.0 to runs.size
            },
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
