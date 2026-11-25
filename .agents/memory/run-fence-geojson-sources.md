---
name: run-fence-geojson-sources
description: 跑圈 GeoJSON 不是文件，是四份现拼的字符串
created: 2026-11-24
reviewed: 2026-11-24
---

# 跑圈 GeoJSON 不是文件，是四份现拼的字符串

地图上没有 `.geojson` 文件被读出来画。`OfflineMapStyle.sourceFeatures()` 每次把坐标现拼成一段 JSON 字符串塞给 MapLibre。四份，四个来源：

| 图层 | 画什么 | 来源 |
| --- | --- | --- |
| `run-fence`（**有效运动范围**） | 跑区边界圈 | 实时 `POST api/v1/getGeoFenceForRun` |
| 底图 | 建筑/水/绿地/OSM 路 | APK 的 `assets/campus-roads.json`；跑步页**还会先试 Overpass 下载**，记录页不会 |
| 校内路网 | 能寻路的细道路网 | jsDelivr 上的 `campus-nav` 清单 |
| 演示兜底 | 虚构校区围栏 + 打卡点 | APK 的 `assets/campus-zones.json` |

## 「有效运动范围」的链路

**跑步页和记录页走同一个仓库**，只有一处代码（`CheckpointRepository.load`）：

`runModePolicy` → `getGeoFenceForRun` → `pickFence(anchor)` → `v560/get/1/distance/{d}`

围栏每个顶点双写 `glat/glon`（GCJ-02，只读这套）与 `lat/lng`（BD-09，读错偏 600–700 m）。 Live 模式下取不到就是报错、**没有圈**（没有内置兜底：假点位会让没出门的跑步看起来像跑过了）。演示模式读 `campus-zones.json` 的虚构校区（120.12 / 30.25），与真实校区差一千多公里。

## 围栏还管两件事

- **底图要不要画**：`basemapFor` 拿围栏包围盒比对底图包围盒，不是同校区就整块不画。
- **轨迹生成范围**：`RecordGenViewModel` 把围栏内缩 8 m 交给 `genRunTrack`，core 保证每个点不出圈。

## 一个现存不一致

跑步页 `RunScreen.kt:202` 是 `uiState.basemap ?: bundledRoads`（先试下载），记录页 `RecordGenScreen.kt:67` 直接 `CampusRoads.load(context)`（只读 APK）。同一个校区，两个页面可能画不同的底图。

相关：[[core-is-a-library-not-a-server]]、[[three-geo-datums]]、[[school-roads-manifest-single-copy]]
