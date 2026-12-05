---
name: school-roads-manifest
description: 校内路网数据源 = yaw-world-school-modules 的 mod 文件（roads 段即 FeatureCollection），campus-nav 清单已退役；modHash 与 SchoolKey 是两套键
updated: 2026-12-05
---

# 校内路网数据源：mod 文件

校内路网 overlay 与生成链共用同一份数据源：`yaw-world-school-modules`（`demoliisher/yaw-world-school-modules`，jsDelivr 发布）的 mod 文件。campus-nav 清单（`assets/school-roads.json`）已随该仓库删除而退役（2026-12-05，客户端侧死链全部清理）。

**不要在两处各存一份清单，也不要往 APK 里打副本。**

## 两套键，不能混用

- **modHash**：SHA-256(school 原文 UTF-8) 前 7 位 hex，**不归一化**——mod 文件名与清单键的口径（`RemoteSchoolModRepository.modHash`）。
- **SchoolKey.digestOf**：归一化（NFKC → 去空白标点 → 小写）后 SHA-256 全 64 位——跑区缓存、路网 overlay 磁盘缓存的键口径。

同一次会话里两个键并存：mod 文件缓存用 modHash（`files/school-mods/<hash7>.json`），路网 overlay 缓存用 digest（`files/school-roads/<digest>.json`）。

## 取数链（overlay）

`校名 → digest →（debug 文件? 优先）→ 磁盘缓存 → SchoolModRepository.load（mod 清单 → mod 文件）→ 取 roads 段交 core 解析 → 写缓存`：

- mod 的 `roads` 段本身就是 `FeatureCollection`（`{type, features}`），core 的 `data/school_roads.rs` 零改动解析；Point 要素自动忽略，`traverse: ring/area/fence` 语义见下表。缓存里存的是 **mod 全文**（label 从 `school` 字段回读）；旧版裸 FeatureCollection 缓存仍可解析（label 为空），不兼容时删除重取。
- mod 清单 `{"<hash7>": ["<ref1>", …]}`，**最后一个 ref 为默认版本**；文档通过 core 的第三方 HTTP 层（`sourceGeojson`）拉取，其 `geojson` 字段是**文档原文的字符串**，不是内嵌对象。
- 解析失败不缓存；`force` 只由「重新加载路网」触发；「学校未发布」（`SchoolModNotPublishedException`）与网络失败分开说。
- **debug 逃生口**：`Android/data/<pkg>/files/school-roads.geojson` 存在且可解析时优先于 mod 与缓存；release 传 null 根本不读。
- core 的 `source/cdn.rs` 里还留着指 campus-nav 的死链 manifest URL，由「准常量 mod 化」条目一并清理（客户端已不依赖它）。

## `traverse` 语义（mod 与 campus-nav 同约定）

| 输入 | 归类 | 画法 |
| --- | --- | --- |
| LineString，无标记 | `roads` | 细棕实线 |
| LineString，`random_exclude: true` | `roads` 虚线**单独一层** | 门侧路段只画一次：它是语义——图里能走，但生成点位时永不选 |
| Polygon，`traverse: "ring"` | `rings` | 琥珀色虚线（跑道/环岛） |
| Polygon，`traverse: "area"` | `areas` | 淡填充 |
| Polygon，`traverse: "fence"` | 丢弃 | 围栏是服务端的 |

四个 source（`school-road/ring/area/gate`）与跑圈图层分组隔离；图层顺序在跑区与点位之下。页面行为：记录页/跑步页各自独立 latch；加载失败只在图卡左下角写一行 MapHint；校名从 session 每次现取。现存测试钉子：`SchoolOverlayStyleTest`；归一化规则钉在 core 的 `data/school_key.rs` 单测（见 [[school-key-normalization]]）。
