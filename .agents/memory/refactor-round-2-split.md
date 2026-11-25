---
name: refactor-round-2-split
description: 第二轮重构：拆五个大文件，纯移动 + 委托
created: 2026-11-23
reviewed: 2026-11-25
---

# 第二轮重构：拆分（2026-11-23，`dd8bc4a` → `51ebf37`，历史记录）

五条提交，全部是**移动代码 + 委托**，没有行为变更。每一步都单独跑过全量测试，数字始终是 859 项 / 0 失败 / 2 跳过。

> **现状提示**：这轮拆出的底图类（`CampusBasemap` 四件套、`RunRoadsCoordinator`）与三套 `OkHttpClient` 里的 Overpass 一项，已在 2026-11-25 底图删除中一起消失（[[basemap-removed-2026-11-25]]），第三方 HTTP 也已整体下沉 core（[[third-party-http-stays-okhttp]]）。本记忆只记「那次重构怎么做、边界怎么选」，其中的类名与测试数字**不是当前代码形状**，不要照着恢复。活到今天的只有 `KeyedFileCache`、`GeoJsonFeatures`（轴序转换唯一处）与 `CalorieMath` 这条思路。

| 提交 | 做了什么 |
| --- | --- |
| `dd8bc4a` | `CampusBasemap.kt` 738 行拆成 4 个文件（接口 39 / 缓存 56 / 远端 190 / 纯 builder 440）；`test/…/ui/location/` 归位到 `data/location/` |
| `8865879` | 三套文件缓存并成 `KeyedFileCache`；三个 `OkHttpClient` 并成 `ThirdPartyHttp`；两处逐字相同的 `nextCheckpoint` 并成 `nextCheckpointOf` |
| `17dda43` | `RunViewModel` 抽出 `RunRoadsCoordinator`，构造参数 17 → 14 |
| `822c484` | `OfflineMapStyle` 抽出 `GeoJsonFeatures`（七个几何构造，含唯一一处轴序转换） |
| `51ebf37` | `RunReportBuilder` 抽出 `CalorieMath`（MET / 千卡 / 体重回退），保留同名委托 |

**拆分的边界怎么选**：

- 有状态 / 无状态。`CampusBasemap` 的前三个文件碰磁盘和网络，最后一个只吃字符串、可纯单测。
- 归属。底图与校内路网是「地图的网络层」，不决定能不能起跑、不读轨迹，所以不属于 `RunViewModel`。
- 语义。卡路里那 190 行是生理学算术，不碰 JSON / 签名 / 轨迹行，跟「包体怎么拼」无关。

**一个副作用值得记**：缓存合并顺手修了隐患——三份文件缓存的路径校验只有 school-roads 那份检查了 64 位 hex，basemap 那份只做 `length in 6..40` 的弱校验。现在 `fileNameFor` 是唯一入口。

**没做的**：`RunViewModel` 继续拆（上传 / 老师绑定 / 跑区缓存）收益递减、风险递增； `basemapFor` 的 25% 重叠规则看着像冗余，但它是 `belongsTo` 的第二道判据，删之前要先造出「同校区但都不含对方中心」的反例。

相关：[[refactor-round-1-cleanup]]、[[rejected-buildinkotlin-to-test]]、 [[rejected-merge-all-okhttp-timeouts]]、[[rejected-merge-runzonecache]]
