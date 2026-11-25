---
name: refactor-round-1-cleanup
description: 第一轮重构：删联调现场、清资产地名、删死代码
created: 2026-11-23
reviewed: 2026-11-25
---

# 第一轮重构：清理（2026-11-23，`45e0051`）

三块内容，都不碰生产路径的行为。

## 删掉不该入库的东西

- `.w/`（29 个文件）：uiautomator dump、截图、一次性脚本，以及 `zone.json`——里面是真实围栏坐标加真实打卡点名，两者合起来就是「这是哪所学校」的位置指纹。
- `tools/.pair.json`、`tools/.fp*.out|err`：解出来的 `wrapper` 里是真实 `uid` / `token` / `tokenSign` / `deviceName`，`.fp.err` 里还有完整信封。`analysis/findings/` 都做了打码，唯独这几个点文件漏了。
- 补 `.gitignore`：`.w/`、`tools/.pair.json`、`tools/.fp*.out|err`，以及常驻未跟踪但 `git add -A` 会顺手带进来的 `gt4-loading.gif`、`lsazln.dat`、`libnetseckit-*.so` （上游 `5765b13` 有意从 release 里摘掉的正是这几个）。

## 清掉资产里的真实地名

`assets/campus-roads.json` 有 107 个 OSM 名称，24 个指向具体地点。全部 `n` 字段清空， `name` / `campus.n` 改成虚构演示校名。逐字段比对确认几何未变：811 条路 / 301 个区域 / 围栏环 / frame / `bbox_gcj` 与改动前完全一致。

## 删死代码（约 500 行）

见 [[campusmap-was-removed]]。

相关：[[refactor-round-2-split]]
