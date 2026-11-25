---
name: campusmap-was-removed
description: CampusMap 手绘地图已删，旧文档提到它别照着恢复
created: 2026-11-23
reviewed: 2026-11-25
---

# `CampusMap` 已删除，旧文档提到它别照着恢复

`CampusMap`（手绘 Canvas 地图）在 `0d936e1` 被 MapLibre 取代。它留下的支撑代码在 2026-11-23 一并删除：

- `MapProjection.kt` 整份（154 行）加它的测试（116 行）——`main` 里零引用；
- `CampusRoads` 的 `bounds()` 两个、`roadBounds`、`areaBounds`、`forFence()`、`namedAreas`、 `greenAreas`、`allPoints`——都是给 Canvas 每帧裁剪用的，现在只剩测试在调用；
- `SchoolRoads.isEmpty`；
- `OfflineMapStyle.basemapFor` 里一段**恒为 false** 的分支（`belongsTo` 第一行就是 `sameCampus`，`?: return null` 又保证 `built != null`，那段 fallback 永远走不到）。

**如果旧文档或注释里还提到 `CampusMap` / `MapProjection`，那是历史记录，不要照着恢复。2026-11-25 起 `CampusRoads` 本体与整条底图链也已删（[[basemap-removed-2026-11-25]]），本篇只剩这份删除清单的历史价值。**

相关：[[refactor-round-1-cleanup]]
