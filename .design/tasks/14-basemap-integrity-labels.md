# Task 14 — 底图完整性与点位标注跟随地图

Worktree: `/home/shizuku/Repo/sports-world-campus-analysis/client`。
先读：`data/location/CampusBasemap.kt`、`data/location/CampusRoads.kt`、`data/map/OfflineMapStyle.kt`、
`ui/map/RunMapView.kt`、`ui/run/RunViewModel.kt`（`ensureBasemap` / `ensureRoads`）、
`tools/osm/campus-roads.py`、`docs/` 里底图相关记录。

## 用户原话

> 「地图会出现这种丢失东西的情况」（截图：同一校区，第二次只剩一大片绿地 + 零星建筑，路网几乎全没了）
> 「我指的是路网和各种建筑缺失」
> 「点位那个数字应该是直接在地图上而不是类似叠加的形式（防止移动过程中数字偏移）」
> 「获取点位时运动中就保持点位稳定（现在一次获取五个点，开始运动后这五个点就不能动了）也不要无端切换，
> 也就是除非主动点击刷新或者关闭软件后打开，不要刷新点位（包括没开始运动前）」

## 先说根因（已核实，按这个修）

截图 1 里状态条是「跑区已拿到，您在前5分钟内获取点位已达到3次，在5分钟内无法再次获取点…」，
同时 `0/0`、开始按钮禁用——**点位请求被服务端限流**。而客户端这边：

- `RunViewModel.init { refreshZone() }` 一次；
- `RunScreen` 的 `LifecycleResumeEffect { … refreshZone() }`——**每次回到前台/切回 tab 都刷**；
- 唯一的闸门是 `isSessionLive()` 和 `zoneJob?.isActive`。

所以冷启动 + 一次 tab 往返 + 一次息屏回来 = 3 次请求 = 撞上 5 分钟 3 次的限流。
限流后 `onFailure` 把 `checkpointStates` 清空、`checkpointsTotal=0`，**点位从地图上消失**、
开始按钮变灰；`ensureBasemap(partial)` 拿到的 partial 没有 `zone`，`Frame.of()` 为 null →
底图与「这个校区」的归属判断失效 → `basemapFor` 返回 null → **路网和建筑整片消失**。
这就是「丢东西」的来源：不是 OSM 没数据，是客户端把已拿到的数据丢掉了。

## A. 点位/跑区稳定（最高优先级）

1. **持久化最近一次的跑区结果**：`RunZoneData`（zone 边界、fence、checkpoints、policy、geoFencesJson）
   序列化到 `files/`（复用 `TrackStore` 的写法或 `FileCampusBasemapCache` 的模式），
   **按「账号 + 校区」存**，冷启动时**先读缓存直接上屏**，再决定要不要刷新。
2. **刷新时机只允许三种**：
   - 冷启动且缓存不存在（或缓存超过 12 小时）；
   - 用户在状态表里点「刷新点位」（现有 `RETRY_ZONE` / `strip` 的重试也归到这里）；
   - 用户点的刷新按钮。
   **删掉** `LifecycleResumeEffect` 里的 `refreshZone()`（保留 `ensureLocationUpdates()`）；
   `init` 里改成「有缓存就用缓存，没有才请求」。
3. **同一校区不换**：请求带的 anchor 若落在已缓存 fence 内，就直接用缓存；只有 anchor **持续**落在
   fence 外 ≥30 秒，才提示「你已离开这个跑区」，并由用户点「切换跑区」才重新请求。
   绝不能因为一次粗定位就换跑区、换 fence、换底图。
4. **运动中冻结**：`startRun()` 时把当前 `checkpoints + policy + fence + geoFencesJson` 固化成
   `RunLaunch`（已经有 `launch.checkpoints` 这个结构），**整个 RUNNING/PAUSED/FINISHED 期间一律不再
   请求点位**；重进 App 若会话仍 live，从会话状态恢复这套点位，不重新请求。
5. **限流要如实说**：服务端限流时状态条写「点位请求太频繁，5 分钟后可再试」并给重试按钮，
   **保留上一次的点位**（如果缓存里有），不要让地图变空。
6. 新增 JVM 测试：缓存命中不发请求；缓存过期才发；anchor 在 fence 内不发；anchor 在 fence 外 <30s 不发；
   运动中 `refreshZone()` 直接返回；限流失败保留旧点位。

## B. 底图完整性

同一校区两次渲染，第二次几乎没有路网和建筑——底图构建/缓存链也有缺陷，一并修：

1. **空/坏结果被永久缓存**：`RemoteCampusBasemapRepository.build` 在 build 成功后**无条件写缓存**，
   包括解析出 0 条路的结果；缓存键是 fence 3 位小数包围盒，`MAX_CAMPUSES=8` 只按时间淘汰。
   一次失败（Overpass 限流/超时/空响应）会把这个校区钉死成空底图。修：只有 `roads` 非空才写缓存；
   缓存加 `schemaVersion`，失配即重建；「确认无数据」的结果单独标记 + 7 天后允许重试。
2. **失败没有重试入口**：`CampusBasemapRepository` 加 `invalidate(frame)`；状态表加一行
   「底图：N 条路 / M 个建筑」+「重新下载底图」按钮，失败写明原因。
3. **步行道没画**：`Road.isFoot` 只认 `footway/path/steps`，OSM 校园大量是 `pedestrian`、`service`、
   `track`、`living_street`、`cycleway`。`pedestrian` 应走 `ROAD` 层（通常比 footway 宽），
   `service` 画细线。改分层时同步 `CampusBasemapBuilderTest`。
4. **建筑被地面盖住**：核对 `areaKind()` 是否把 `building` 误判成 `ground`；图层顺序
   `GROUND(0.35)` 在 `BUILDING(0.92)` 之前。写夹具测试：20 条 road + 30 个 building →
   输出 GeoJSON 里 `basemap-road` ≥ 20、`basemap-building` ≥ 30。
5. **裁剪丢数据**：`forFence` 用 25% 重叠判定，围栏轻微移动就可能整张底图消失。改成就近复用。

## C. 点位序号贴图

现状：序号是 MapLibre 上面的 Compose `Canvas`，靠 `projection.toScreenLocation()` 算屏幕坐标，
`remember(cameraTick, …)` 重算。MapView 是 **SurfaceView**（独立合成层），相机缓动期间
SurfaceView 与 Compose 覆盖层不是同一帧同步，所以移动时数字会漂。

要求（按优先级，必须给证据）：
1. **首选**：MapView 换 TextureView 合成（`MapLibreMapOptions().textureMode(true)` 或等价开关），
   让地图与覆盖层同管线。换完验证主题切换、`setStyle` 重设、生命周期不回归；
   上一轮修过的夜模式切换 ANR（`MapLibreSurfaceView$RenderThread.onWindowResize`）不能回来。
2. 兜底：缓动期间隐藏序号、`idle` 后 120ms 淡入。
3. 无论哪条：给「移动中录屏抽帧」证明序号不漂。

另外：**下一个点位**要能一眼认出（`RunUiState.nextCheckpoint` 已有、UI 从未读）：给下一个点加
`primary` 描边环，不改布局。

## D. 息屏/后台记录必须真的成立

现状（已核实）：`RunSessionService` 是 `foregroundServiceType="location"` + `START_STICKY`，
计时用 `SystemClock.elapsedRealtime()`（睡眠不受影响），但：

- `AndroidLocationSource` 用的是 `requestLocationUpdates(provider, 1000L, 0f, …)` 老接口，没有
  `LocationRequest`（`PRIORITY_HIGH_ACCURACY`、`setInterval/setFastestInterval/setMaxWaitTime`）；
- 没有 `WAKE_LOCK` 权限，也没有运行期间持 `PARTIAL_WAKE_LOCK`；
- 用户机型是 **MIUI**，后台杀进程最激进。

要求：
1. 改用 `LocationRequest.Builder(PRIORITY_HIGH_ACCURACY, 1000).setMinUpdateIntervalMillis(1000)
   .setMaxUpdateAgeMillis(2000)`（API 31+），低版本走 `LocationRequest.create()` 兼容分支。
2. 运行期间持 `PARTIAL_WAKE_LOCK`（manifest 加 `WAKE_LOCK`），`pause/finish/onDestroy` 释放；
   漏释放就是耗电问题，用 `finally` 兜底。
3. **实测证据（必须）**：真机 `0586D49041A00540` 上开跑 → `adb shell input keyevent 26` 息屏 →
   等 ≥3 分钟 → 亮屏 → 截图证明：计时连续、采样点数量增长、通知栏还在、没有断档。
   若 MIUI 仍然杀后台，记录现象并给出用户侧设置指引（自启动 / 省电策略「无限制」），
   写进 `client/docs/2026-10-31-motion.md` 或新建 `docs/2026-10-31-background-run.md`。
   模拟器上也要跑一遍（`emulator-5554`）作为对照。

## C. 验收

1. `./gradlew :app:testDebugUnitTest --offline` 绿；新增测试：空结果不写缓存、schema 版本失配重建、
   `pedestrian` 归为道路层、夹具路网/建筑计数。
2. `./gradlew :app:assembleDebug --offline`、`:app:lintDebug --offline` 不新增 warning。
3. 截图（360×740）：`38-map-basemap.png`（该校区的路网+建筑完整）、`39-map-checkpoint-next.png`
   （下一个点有描边环）、`40-map-label-midpan.png`（相机缓动中抽帧，序号仍压在点上）。
4. 报告里写清：底图缺失的**根因**（是缓存钉死、还是解析过滤、还是 Overpass 失败），以及你如何证明。

## D. 文件所有权

`data/location/CampusBasemap.kt`、`data/location/CampusRoads.kt`、`data/map/OfflineMapStyle.kt`、
`ui/map/RunMapView.kt`、`ui/run/RunViewModel.kt`（仅 `ensureBasemap/ensureRoads`）、
`ui/run/components/RunStatus.kt`（仅状态表底图行）、`app/src/test/**`、`client/screenshots/**`、`client/docs/**`。
**不要动**：`data/run/session/**`、`ui/CampusRunApp.kt`、`ui/run/components/RunControls.kt`、`build.gradle.kts`、manifest。

## E. 约束

- 运行时不联网取瓦片这条不变；底图仍然只在首次为校区构建时访问 Overpass。
- 不改配色；不改零滚动。
- 不运行 `git commit` / `git push`。
