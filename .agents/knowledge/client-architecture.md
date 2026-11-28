---
name: client-architecture
description: 客户端现状事实：无历史记录页、跑圈 GeoJSON 四份现拼字符串、有效运动范围链路、OEM 皮肤层已删
updated: 2026-11-27
---

# 客户端架构事实

## 历史记录页（2026-11-27 回归）

`ui/history/` 两页：列表（`HistoryScreen`，records 分页、日期分组、达标徽章、整卡片点击进详情）与详情（`HistoryDetailScreen`，轨迹地图复用 `RunMapView`、六格总览、每公里五列表、配速/步频/海拔三条 Canvas 曲线）。数据在 `data/run/history/RunHistoryRepository`：records 分页（pageSize 20、短页即止、sid=0 全部学期）、`recordDetail` 摘要、OBS 轨迹（`NativeCore.obsRunRead`，core 下载并解码 11 列；legacy `jsonFromObs=0` 直接读详情内联 `allLocJson`）。

e2e 不再承担历史读取：其历史读取子命令（`list-records` / `get-record` / `fetch-body`）与 `ObsDownloader` 已删。`RunHistoryMapping`（旧映射，被 `RunHistoryMappingTest` 钉住）与 `RemoteRunRepository`（旧骨架）仍在，新 UI 不用它们——旧条目先留，等旧测试归并后再清。

## 跑圈 GeoJSON 不是文件，是四份现拼的字符串

地图上没有 `.geojson` 文件被读出来画。`OfflineMapStyle.sourceFeatures()` 每次把坐标现拼成 JSON 字符串塞给 MapLibre：

| 图层 | 画什么 | 来源 |
| --- | --- | --- |
| `run-fence`（**有效运动范围**） | 跑区边界圈 | 实时 `POST api/v1/getGeoFenceForRun` |
| 校内路网 | 能寻路的细道路网 | jsDelivr 上的 `campus-nav` 清单 |
| 轨迹 / 预览 | 上传过的 / 将要上传的轨迹 | `TrackStore` / 生成的轨迹 |

**「有效运动范围」的链路**：跑步页和记录页走同一个仓库，只有一处代码（`CheckpointRepository.load`）：`runModePolicy`（body 五字段 `{runMode, ruleUpdateTime, geoFenceUpdateTime, selectUnid, operateType}`）→ `getGeoFenceForRun` → `pickFence(anchor)` → `v560/get/1/distance/{d}`。`policy=2`（定点跑）就停止并显示服务端 message——防御分支，线上当前只下发 0/1；`minDistance` 拿不到不发请求（否则 `distance/0`）。围栏顶点双写 `glat/glon`（GCJ-02）与 `lat/lng`（BD-09）。Live 模式下取不到就是报错、**没有圈**——没有内置兜底，假点位会让没出门的跑步看起来像跑过了。

**围栏还管两件事**：轨迹生成范围（`RecordGenViewModel` 把围栏内缩 8 m 交给 `genRunTrack`，core 保证每个点不出圈）；「同一校区」判定（围栏缓存与 `SchoolRoads` 的 frame 比对）。

## UI 已收敛到 MD3 Expressive，无 OEM 皮肤层

OEM 自适应皮肤层（按 `Build.MANUFACTURER` 切 HYPER / ONE / ORIGIN / COLOR / MATERIAL 五包 token）已整体删除。`OemStyle.kt`、`CampusStyle.kt`、`FloatingNavBar` / `FloatingNavItem`、`floatingSurface` token 与五包 token 表在当前代码树里都不存在，旧文档或旧审计提到它们是历史，不要照着恢复。

可复用的坑：`Scaffold` 的 `bottomBar` 已消费 `navigationBars` inset，目的地再读一次就是重复消费。
