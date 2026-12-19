---
name: school-roads-manifest
description: 校内路网数据源 = yaw-world-school-modules 的 mod 文件（roads 段即 FeatureCollection），campus-nav 清单已退役；modHash 与 SchoolKey 是两套键
updated: 2026-12-19
---

# 校内路网数据源：mod 文件

校内路网 overlay 与生成链共用同一份数据源：`yaw-world-school-modules`（`demoliisher/yaw-world-school-modules`，jsDelivr 发布）的 mod 文件。campus-nav 清单（`assets/school-roads.json`）已随该仓库删除而退役（2026-12-05，客户端侧死链全部清理）。

**不要在两处各存一份清单，也不要往 APK 里打副本。**

## 两套键，不能混用

- **modHash**：SHA-256(school 原文 UTF-8) 前 7 位 hex，**不归一化**——mod 文件名与清单键的口径（`RemoteSchoolModRepository.modHash`）。
- **SchoolKey.digestOf**：归一化（NFKC → 去空白标点 → 小写）后 SHA-256 全 64 位——跑区缓存（campus 文件）的键口径；`SchoolRoads.digest` 元数据同口径。

2026-12-06 校级合并后（[[campus-cache-account-domain]]）：文档段存 campus 文件 `files/campus/<digest>.json`（digest = SchoolKey 口径）；modHash 只用于下载寻址。**overlay 没有自己的磁盘缓存**（2026-12-07 修订）：`RemoteSchoolRoadsRepository` 直接解析 `SchoolModRepository.load` 的文档正文，缓存只在 mod 仓库一层——曾经并存的两层各存一份且 overlay 层无 force 入口，一份 2026-11-30 的 pre-mod 旧快照因此在地图上活到 2026-12-07（28 条 vs mod 34 条），删层前设备上只能手动 `run-as` 清 `files/school-roads/` 恢复。

## 取数链（overlay）

`校名 → digest →（debug 文件? 优先）→ SchoolModRepository.load（文本缓存 → mod 清单 → mod 文件）→ 取 roads 段交 core 解析`：

- mod 的 `roads` 段本身就是 `FeatureCollection`（`{type, features}`），core 的 `data/school_roads.rs` 零改动解析；Point 要素自动忽略，`traverse: ring/area/fence` 语义见下表。overlay 不落盘、不写缓存。
- mod 清单 `{"<hash7>": ["<ref1>", …]}`，**最后一个 ref 为默认版本**；取数走 [[core-migration-target]] 的 mod 三方法（`schoolModManifest` 检查清单 / `schoolModParse` 读取 / `schoolModDownload` 下载并自动读取），文档原文在回答的 `text` 字段。
- **manifest 的 CDN 新鲜度（2026-12-09 实测坑）**：manifest 在 `@main` 下，jsDelivr 边缘缓存最长 12 小时（`s-maxage=43200`），查询参数穿不透（jsDelivr 剥 query 仍命中旧对象）；mod 文件按 `@<commit>` 固定，不受影响。每次 manifest 更新后必须跑 mods 仓库 `utils/purge.py`（官方 purge 接口 + 比对本地清单验证），否则客户端看不到新 ref——iQOO 上曾因此读到 9 小时前的旧 manifest、最新 mod 取不到。
- 解析失败不缓存；「学校未发布」（`SchoolModNotPublishedException`）与网络失败分开说。`force` 参数仍在 `SchoolRoadsRepository.load` 签名上，但「重新加载路网」按钮已随模拟页改版删除（三个刷新按钮先并成「刷新打卡点」，后者也于 2026-12-09 随点位刷新滥用治理退役），当前没有调用者传 `true`——mod 的重下只随我的页「学校模组」弹窗的 ref 切换发生。
- **debug 逃生口**：`Android/data/<pkg>/files/school-roads.geojson` 存在且可解析时优先于 mod；release 传 null 根本不读。

## `traverse` 语义（mod 与 campus-nav 同约定）

| 输入 | 归类 | 画法 |
| --- | --- | --- |
| LineString | `roads` | 细棕实线 |
| Polygon，`traverse: "ring"` | `rings` | 细棕实线（跑道/环岛，与 `roads` 同画法） |
| Polygon，`traverse: "area"` | `areas` | 淡填充 |
| Polygon，`traverse: "fence"` | 丢弃 | 围栏是服务端的 |

`random_exclude` 自 2026-12-19 起不再读取（见 [[deleted-things]]）：它是客户端还自己随机取点时给门口段打的标记，点位改由服务端下发后已无用途。旧 mod 里带着这个标记的道路与其余 `roads` 画法相同，新 mod 不需要再标。

三类要素由 `RunMapView` 的 `drawSchool` 绘制（`roads` 与 `rings` 合成一个循环画同一款式），顺序在围栏、精度圈、轨迹、检查点、跑者之下。页面行为：模拟页/跑步页各自独立 latch；加载失败只进诊断日志、界面静默降级（不画路网）；校名从 session 每次现取。mod 的解析属性（规则带、有效时段、ref、当前文本）另有进程级持有者 `SchoolModState`（我的页与模拟页共读一个流），历史页的无效判定也从它取窗口。归一化规则钉在 core 的 `data/school_key.rs` 单测（见 [[school-key-normalization]]）。
