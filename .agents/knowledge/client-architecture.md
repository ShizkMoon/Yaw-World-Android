---
name: client-architecture
description: 客户端现状事实：core 全责/Kotlin 前端的分层契约、模型属性名与官方键同名、历史记录页两页读服务端、data 层按域分包；模拟页官方退化链已退役（2026-12-09）
updated: 2026-12-10
---

# 客户端架构事实

## 分层契约：core 全责，Kotlin 只剩前端

core（ywp 仓库）是功能完整的核心：官方协议、第三方 HTTP（高德 / Nominatim 逆地理、jsDelivr 清单）都在 core 的 `source/` 层，Kotlin 不发 HTTP——`app/src/main` 出现 `import okhttp3` 就是回归。Kotlin 只剩 Compose UI、平台胶水（传感器/位置/通知/持久化）与 JSON 薄壳：薄壳把 core 交回的正文塞进 Gson 模型，不做业务判断；core 算出的 `dataJson` 客户端不读。**新代码一律写进 core**（在它的仓库里）——在 Kotlin 里再实现一份业务逻辑，等于给删除清单添一条。

## 模型属性名与官方 JSON 键同名

客户端与 protocol 的数据模型属性名与运动世界官方 JSON 键保持同名，不自造同义词：官方返回 `minDistance` 属性就叫 `minDistance`，返回 `isPass` 属性就叫 `isPass`；官方没有的派生值才允许另起名，且名字要说明派生关系。禁止「同义不同名」映射（官方 `sex` 塞进属性 `male` 这类），发现旧的就地归一。三个例外维度：wire 契约键永远不动（31 签名键、`fivePointJson` 行键、`geoFencesJson` blob 键是服务端契约，序列化层用 `@SerializedName`（Gson）或 `#[serde(rename)]`（Rust）钉住，属性名怎么改都不影响）；磁盘 schema 键改动会让旧缓存失效，改前先想清要不要版本迁移；两套键的校名契约见 [[school-key-normalization]]。

## 历史记录页（2026-11-27 回归）

`ui/history/` 两页：列表（`HistoryScreen`，records 分页、学期两级分组、无效记录红标「无效」、整卡片点击进详情）与详情（`HistoryDetailScreen`，轨迹地图复用 `RunMapView`、六格总览、每公里五列表、配速/步频/海拔三条 Canvas 曲线）。数据在 `data/run/history/RunHistoryRepository`：records 分页（pageSize 20、短页即止、sid=0 全部学期）、`recordDetail` 摘要、OBS 轨迹（`NativeCore.obsRunRead`，core 下载并解码 11 列；legacy `jsonFromObs=0` 直接读详情内联 `allLocJson`）。无效判定 = `complete == false`，或开跑时刻不在 mod 的 `validTime` 窗口内（只审开跑——拟真链 start=now−总用时倒推，服务端 11016 同口径；2026-12-05 用户批注）；窗口判定在 `SchoolModState.isInvalidRun`，mod 未加载时只有 `complete` 可读。

## data 层按域分包（2026-11-29）

`data/` 下的包与内容一一对应，新代码按域落包：

| 包 | 装什么 |
| --- | --- |
| `data/geo/` | 纯几何：`GeoPoint`/`CoordinateSystem`、`GeoMath`、`GeoFrame`、`CoordinateTransforms`。无 Android 类型，无网络 |
| `data/location/` | 设备定位源：`AndroidLocationSource`、`LocationProvider`、`LocationFix` |
| `data/runarea/` | 官方跑区链（policy → fence → points）：`CampusZone`、`CheckpointRepository`、`RunFence`、`RunGeoFences`、`CheckpointBoard`。围栏/跑法的磁盘缓存已并进 `data/campus/`（2026-12-06） |
| `data/campus/` | 校园级文档与缓存：`CampusDocument`（mod 形状 + `yaw` 记账键）、`CampusStore`/`CampusRepository`、`KeyedFileCache`（键=归一化 digest）。roads/policy/fence 三段一处存储，详见 [[campus-cache-account-domain]] |
| `data/account/` | 账号域：`AccountProfile`/`AccountStore`/`AccountDomain`（一 uid 一文件，选课与老师绑定一起缓存；换号清理的唯一入口） |
| `data/schoolroads/` | 校 mod 下载面与 overlay 解析：`SchoolModRepository`（清单/ref 切换，键=原文 SHA-256 前 7 位）、`SchoolRoads`、`SchoolRoadsRepository` |
（`data/geocode/` 的第三方逆地理 `ReverseGeocoder` 已于 2026-12-14 退役删除：上传 `address` 读 mod 的 `meta.address.city`，随快照落盘。）

其余域不变：`api/`（网关与信封薄壳）、`auth/`、`teacher/`、`profile/`（仓库）、`run/`（政策、历史、传感器、会话、轨迹、上传、计分口径 `CreditedMileage`；见 [[credited-mileage-daily-cap]]）、`map/`（地图样式）、`model/`（客户端模型 + 官方实体）、`session/`、`diagnostics/`。六个页面的 ViewModel 一律在 `ui/<页面>/`。`ui/run/components/` 三件套：`RunFormat.kt`（数字与状态文案格式化）、`RunStatus.kt`（状态条 UI + 状态条模型 + 状态 sheet）、`RunUploadPresentation.kt`（FINISHED 区的上传状态呈现）。

## 跑圈 GeoJSON 不是文件，是四份现拼的字符串

地图上没有 `.geojson` 文件被读出来画。`OfflineMapStyle.sourceFeatures()` 每次把坐标现拼成 JSON 字符串塞给 MapLibre：

| 图层 | 画什么 | 来源 |
| --- | --- | --- |
| `run-fence`（**有效运动范围**） | 跑区边界圈 | 实时 `POST api/v1/getGeoFenceForRun` |
| 校内路网 | 能寻路的细道路网 | jsDelivr 上的 `yaw-world-school-modules` mod 文件（roads 段） |
| 轨迹 / 预览 | 上传过的 / 将要上传的轨迹 | `TrackStore` / 生成的轨迹 |

**「有效运动范围」的链路**：跑步页和模拟页走同一个仓库，只有一处代码（`CheckpointRepository.load`）：`runModePolicy`（body 五字段 `{runMode, ruleUpdateTime, geoFenceUpdateTime, selectUnid, operateType}`）→ `getGeoFenceForRun` → `pickFence(anchor)` → `v560/get/1/distance/{d}`。`policy=2`（定点跑）就停止并显示服务端 message——防御分支，线上当前只下发 0/1；`minDistance` 拿不到不发请求（否则 `distance/0`）。围栏顶点双写 `glat/glon`（GCJ-02）与 `lat/lng`（BD-09）。Live 模式下取不到就是报错、**没有圈**——没有内置兜底，假点位会让没出门的跑步看起来像跑过了。**2026-12-09 起只跑步页如此**：模拟页官方退化链退役，zone 的 fence/policy 只从 campus 文档来（fence≥3 点 + policy 可用 + 不过期），文档不可用即无法规划（不问官方），打卡点经共享的 `PointChain` 单独向 v560 现取；业务拒绝码（如 11016）从点链的 cause 透传——2026-12-09 起「非计分时段」按钮态随刷新按钮退役，11016 由「请求打卡点」的失败弹窗转述服务端原句。

**围栏还管两件事**：轨迹生成范围（生成链用服务端打卡点与 mod 路网计划路线，sim 保证每点在路网内）；「同一校区」判定（围栏缓存与 `SchoolRoads` 的 frame 比对）。

## UI 已收敛到 MD3 Expressive，无 OEM 皮肤层

OEM 自适应皮肤层（按 `Build.MANUFACTURER` 切 HYPER / ONE / ORIGIN / COLOR / MATERIAL 五包 token）已整体删除。`OemStyle.kt`、`CampusStyle.kt`、`FloatingNavBar` / `FloatingNavItem`、`floatingSurface` token 与五包 token 表在当前代码树里都不存在，旧文档或旧审计提到它们是历史，不要照着恢复。

可复用的坑：`Scaffold` 的 `bottomBar` 已消费 `navigationBars` inset，目的地再读一次就是重复消费。
