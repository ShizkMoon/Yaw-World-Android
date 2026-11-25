---
name: basemap-removed-2026-11-25
description: 底图整体删除，地图只剩跑圈+校内路网；GeoFrame 独立
created: 2026-11-25
reviewed: 2026-11-25
---

# 底图整体删除（2026-11-25）

client 地图的数据来源从三个减到两个：**服务端跑圈**（围栏 / 打卡点 / 轨迹）与 **campus-nav 校内路网**。内置 `assets/campus-roads.json`、Overpass 远程底图整条链（core 的 `source::overpass`、`campus_source_overpass` FFI、`sourceOverpass` JNI、`Budgets.overpass` 90 s）、两份 Overpass 测试语料全部删除。

## 为什么

用户与仓库主都是 GDPU 的学生，开发围绕自己的学校。内置底图对应的却是一所虚拟校（虚构名「江城大学·东湖校区」，几何落点杭州），对实际开发没有服务对象；「跟随账号校区」的 Overpass 远程底图在本仓库的单校场景下也没有第二个消费者。两条底图链 + 概念护栏（`basemapFor` 跨校区拒画）+ ODbL 署名，维护成本全在为不存在的行为付费。

取证过程（渲染 PNG 对照真实瓦片）确认：`campus-roads.json` 是杭州某校的一次性 OSM 抽取；`guangyao-zhongshan.overpass.json` 是 GDPU 中山校区的抓取、含真实校名与建筑名——它是 AGENTS.md 挂了两天的脱敏遗留，随链路删除一并清掉。

## 什么留下来了

`CampusRoads.Frame` / `sameCampus` / `SAME_CAMPUS_METERS` 不是底图专用：围栏缓存判「同一校区」、`SchoolRoads` 带自己的 frame、`RunMapView` 相机兜底都靠它。提取为独立 [[geo-frame]]（`data/location/GeoFrame.kt`）。`RunRoadsCoordinator` 删除后，校内路网 latch 内联进 `RunViewModel`（它只剩这一件事）。

## 当时被否掉的选项

- **只删 Overpass 链、留内置资产**：虚拟校资产对开发者无用，留着就是下一个被排查对象。
- **保留 `CampusRoads` 类只删数据**：类里除 Frame/sameCampus 外全部成员（load/parse/Road/Area/belongsTo/isEmpty）唯一用途就是底图，留空壳不如删净。
- **保留 OSM 署名徽章**：ODbL 义务来自 OSM 几何；几何没了，署名也没了。

## 后续约束

下次重编 release `.so` 时必须同步 `NativeCore.expectedCoreVersion`（源码哈希已从 `277ba5d324f2` 变为 `7f80f9c613e8`）与 `jniLibs/SHA256SUMS`；JVM 测试用的桌面 DLL 必须带 `--features jni-bridge` 编（不带时 88 个 upload 测试 NPE，且报错只是 `NullPointerException`，不容易联想到 feature）。
