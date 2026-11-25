---
name: oem-skin-layer-removed
description: OEM 五包皮肤层已整体删除，UI 收敛到 MD3 Expressive；别照旧文档恢复
created: 2026-11-25
reviewed: 2026-11-25
---

# OEM 皮肤层已删除，UI 审计 P0 已闭环

OEM 自适应皮肤层（按 `Build.MANUFACTURER` 切 HYPER / ONE / ORIGIN / COLOR / MATERIAL 五包 token）已在 commit `fe50305` 整体删除，UI 收敛到 MD3 Expressive。`OemStyle.kt`、`CampusStyle.kt`、`FloatingNavBar` / `FloatingNavItem`、`floatingSurface` token 与五包 token 表在当前代码树里都不存在，看到旧文档或旧审计提到它们，那是历史，不要照着恢复。

配套的那次 UI 审计 P0 已闭环：TeacherScreen 重复消费 `navigationBars` inset、重试按钮不足 44 dp、暗色次要文字对比度 3.8:1 三项已在 commit `9bb29df` 修；胶囊导航不悬浮一项随皮肤层删除作废。可复用的坑：`Scaffold` 的 `bottomBar` 已消费 `navigationBars` inset，目的地再读一次就是重复消费。

相关：[[campusmap-was-removed]]、[[basemap-removed-2026-11-25]]
