---
name: school-roads-manifest
description: 校内路网清单只有一份，在 campus-nav 走 jsDelivr，客户端按需拉取不打进 APK
updated: 2026-11-29
---

# 校内路网清单只有一份

清单在 `campus-nav` 仓库的 `assets/school-roads.json`，走 jsDelivr 发布；本仓库的客户端**读取**它。

**不要在两处各存一份清单，也不要往 APK 里打副本。**

**为什么**：客户端曾带一份内置种子，owner 交代过用 campus-nav 管理后核对发现理由站不住——条目指向的也是 jsDelivr，「首启离线可用」不成立；首启时还没有 `campusName` 本来也用不上；它是第二个真相源，有人加学校的那一刻就过期，而那正是清单存在的意义。

现行行为：按需拉取，失败不闩死（下次查找会重试），并区分「清单拉不到」（网络/发布故障，提示稍后重试）和「学校未发布」（`SchoolNotPublishedException`，界面照常可用）两种情况。清单条目 `{digest, label, url}`——每条自带完整 URL 没有共享 base，URL 建议钉 commit。新增学校 = 在 campus-nav 提 PR，不改客户端代码不发版。

## 取数链与缓存

`校名 → digest → 清单条目 →（debug 文件? 优先）→ 磁盘缓存 → jsDelivr → 解析 → 写缓存`：

- 缓存 `files/school-roads/<digest>.json`，一校一文件；文件名只接受 64 位小写 hex（不拼进路径），超 `MAX_BYTES`（512 KB）不读（正常文档只有 ~12 KB，超界说明不是它）。
- **解析失败不缓存**：空 features、坏 JSON、单点 LineString 都返回 null，缓存条目删掉重取——别把空结果钉死。
- `force` 只由「重新加载路网」触发，与「重新加载跑区」是两个按钮：两个数据源、两种失败原因。
- **debug 逃生口**：`Android/data/<pkg>/files/school-roads.geojson` 存在且可解析时优先于清单与网络（演示账号上检查渲染）；release 传 null 根本不读。

## `traverse` 语义（campus-nav 约定）

| 输入 | 归类 | 画法 |
| --- | --- | --- |
| LineString，无标记 | `roads` | 细棕实线 |
| LineString，`random_exclude: true` | `roads` 虚线**单独一层** | 门侧路段只画一次：它是语义——图里能走，但生成点位时永不选 |
| Polygon，`traverse: "ring"` | `rings` | 琥珀色虚线（跑道/环岛） |
| Polygon，`traverse: "area"` | `areas` | 淡填充 |
| Polygon，`traverse: "fence"` | 丢弃 | 围栏是服务端的 |

四个 source（`school-road/ring/area/gate`）与跑圈图层分组隔离（不泄漏进 run sources）；图层顺序在跑区与点位之下——路网是背景不是结论。页面行为：记录页/跑步页各自独立 latch（重进页面、旋转不重复请求）；加载失败只在图卡左下角写一行 MapHint，不弹窗不挡生成；校名从 session 每次现取不缓存（晚到的 campusName 也要能选对网络）。现存测试钉子：`SchoolOverlayStyleTest`（source 分组隔离与图层样式）；归一化规则的钉子在 core 的 `data/school_key.rs` 单测（见 [[school-key-normalization]]），Kotlin 侧三个解析/缓存直测已随 2026-11-27 的低价值测试清理退役。
