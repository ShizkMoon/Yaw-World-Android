# Task 14 — 底图完整性与点位标注跟随地图

日期：2026-10-31 · 范围：`Data/location/CampusBasemap.kt`、`CampusRoads.kt`、`ui/map/RunMapView.kt`、
`ui/run/RunViewModel.kt`（`ensureBasemap`/`ensureRoads`）、`ui/run/components/RunStatus.kt`（底图行）、
`app/src/test/**`、`client/screenshots/**`。

## 1. 底图整片消失的根因（复现 + 证据）

三层原因叠在一起，缺一层都不会空：

1. **点位请求被限流**：服务端每 5 分钟只给 3 次点位请求。`RunViewModel.init` 的 `refreshZone()`、
   `RunScreen` 的 `LifecycleResumeEffect { refreshZone() }`、息屏回来再 resume 一次 = 恰好 3 次，
   第 4 次被限流。`onFailure` 把 `checkpointStates` 清空、`checkpointsTotal` 归零，随后
   `ensureBasemap(partial)` 拿不到 `zone` → `Frame.of()` 为 null → `Frame.of()` 比对失败 →
   `OfflineMapStyle.basemapFor()` 把底图整块过滤掉。道路和建筑一起消失，不是「画了一半」。
2. **两个 Overpass 镜像都不可达**：从本机网络 `overpass-api.de` TLS 握手直接失败
   （`GnuTLS handshake failed`），`kumi.systems` 超时/502（`overpass.osm.ch` 虽然能连但库是空的，
   `mail.ru` 504）。所以第一次拉底图必然 `timeout`。
3. **只含建筑的应答被写进缓存**：OSM 在负载高时会回一个只有 `building`、没有 `highway` 的
   应答；旧逻辑「解析成功就落盘」，等于把这个校区永久钉成空白。

修法是三条：A 段把点位请求收敛到「冷启动无缓存 / 缓存过期 / 用户点刷新」；镜像顺序改为
`overpass.openstreetmap.fr` 优先；`isDrawable()` 拒绝零道路的应答且不落盘，schemaVersion 升到 2
让旧 blob 失效。改完在模拟器实测：`I CampusBasemap: built campus_30253-120117-30260-120126:
314 roads, 116 areas, 1 streams, campus=108`，地图完整出来（`screenshots/38-map-basemap.png`）。

## 2. 兜底底图曾经是「别的学校」

`assets/campus-roads.json` 原来是另一所学校（22.47/113.41），而演示跑区
「江城大学 · 东湖校区」在 30.25/120.12，相差 900 km，`belongsTo()` 必然 false →
本地演示模式在没网/没缓存时底图就是空白。

已用 `tools/osm/campus-roads.py --bbox 30.2496,120.1133,30.2628,120.1294 --margin 250` 重新生成：
frame `[30.2496, 120.1133, 30.2628, 120.1294]`，811 条路 / 301 个区域（其中 202 个建筑、22 片水、
69 片绿地）。`campus-zones.json` 的 note 同步改写为坐标口径。
`CampusRoadsTest` 的边界检查改为 30.24–30.27 / 120.10–120.14。

生成脚本的镜像顺序也跟客户端对齐（`overpass.openstreetmap.fr` 优先），否则在国内网络下跑一次
必然两个镜像全挂。

> 后续（2026-11-23）：这份底图的 OSM 名称（楼名、路名、校名）已全部清空，`name` 与 `campus.n`
> 都改写成虚构的「江城大学 · 东湖校区」。几何是公共数据派生物、坐标是真实位置，但标签属于
> 「这是哪所学校」的信息，不入库。规则与测试见 `client/README.md` 的「名称不入库」一条。

## 3. 相机越界 = 大片空白（不是渲染 bug）

复现：在 `emulator-5554` 上把地图往左拖一次，卡片右侧 1/3 变成纯 `#F2F0EA`，且**不会自愈**。
一开始怀疑是 `textureMode` 渲染缺陷，实测否掉了这个猜测：

| 环境 | SurfaceView | textureMode(true) |
| --- | --- | --- |
| emulator-5554（SwiftShader / 后来换 `-gpu host` 也一样） | 一次拖动后右侧 1/3 空白 | 同样空白 |
| 小米 0586D49041A00540（真机 GPU） | 完整 | 完整 |

读相机位置才看清真相：拖动后 `cameraPosition.target` 经度到 120.129，而底图只裁到 frame±500 m
（东界约 120.1327），视口已经越过数据边界——空白处本来就是「离线底图没有数据」，没有瓦片兜底
就只剩背景色。

修法：给相机加 `setLatLngBoundsForCameraTarget()`，范围取**围栏**的 bounds（没有围栏时取底图
frame），而不是几何 bounds——`老和山游步道` 这种被裁到 500 m 外的小路会把 bounds 拉大，照样
能拖出空白。MapLibre 把 bounds 存在 `Style` 对象里，换主题 / 重设 style 会丢，所以在
`style` 与 `Lifecycle.ON_RESUME` 时重新下发。实测拖动被挡在数据边缘停住，画面始终有内容。

## 4. 渲染器选择

结论：**默认 SurfaceView**（不设 `textureMode`）。

- 真机上两条路径都完整；SurfaceView 是默认路径，不用每帧多一次纹理拷贝。
- 模拟器上两条路径都会在越界后留空白——那是第 3 节的数据边界问题，跟渲染器无关。
- 留了一个测试钩子 `System.getProperty("campusrun.map.texture") == "true"` 可切到 textureMode，
  用于以后回归对比；应用内没有任何地方设置它。

## 5. 序号跟随地图

`OnCameraMoveStartedListener` 只在 `REASON_API_GESTURE`（手指拖动）时把序号淡出，`onCameraIdle`
后再用 120 ms 淡入（`LABEL_FADE_MS`）。程序驱动的移动（跑步时每秒一次的跟随）**不隐藏**——
那正是跑者盯着环看的时候，而且程序移动与序号读的是同一帧的 camera 值，不会错位。

`screenshots/40-map-label-midpan.png` 是拖动过程中的录帧：地图卡片整体在平移（第 2 点图标被推到
卡片左上），只有 1 号环和中下部的点位标记（都在 Compose 层）停在原位——这就是「序号不跟地图走」
的证据；手指抬起后 120 ms 内淡回，`screenshots/38` 为最终静止帧。
`screenshots/39-map-checkpoint-next.png` 是 `nextCheckpoint` 的描边环特写（`next=true`）。

## 6. 验证

- `./gradlew :app:testDebugUnitTest --offline` → 520 个用例 0 失败（含 A 段 6 个新用例、
  `BasemapLayerCountTest` 9 个、`CampusBasemapCacheTest` 6 个）。
- `./gradlew :app:assembleDebug --offline` 无警告；`lintDebug` 见报告。
- 截图：`38-map-basemap.png`（720×1480 = 360×740 dp）、`39-map-checkpoint-next.png`、`40-map-label-midpan.png`。
