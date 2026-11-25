---
name: desensitize-school-names
description: 真实校名/校区名不进仓库，含拼音与资产里的 OSM 名称
created: 2026-11-23
reviewed: 2026-11-25
---

# 真实校名、校区必须脱敏

**提交到仓库的文本里不能出现真实学校名或校区名**，包括拼音缩写和拼音文件名。

做法：

- 清单里只留 SHA-256 摘要（`SchoolKey.digestOf()`），单向不可逆。
- 测试用合成校名（`Demo University Main Campus`）钉归一化规则。
- fixture 文件名用 `published-campus.map.json` 这类中性名。
- 连 `AGENTS.md` 自己也不能写真实校名，所以自查命令不把校名抄成模式，改用 CJK 字符区间加文件清单人工确认。
- 用户可见的错误文案只带 HTTP 状态码、不吃错误响应体：响应体可能回显账号字段，而文案会被 UI 直接渲染。

**为什么**：这不是保密要求，是「别人的学校不该由我们替它出现在仓库里」。2026-11-23 清理时发现 `assets/campus-roads.json` 里 107 个 OSM 名称（含校名、图书馆、正门、路名）这样的漏网。**2026-11-25 底图整体删除后，底图资产、OSM 语料与 `guangyao` 标识符遗留已一并清掉**（见 [[basemap-removed-2026-11-25]]），这条规则的现存约束只剩测试用合成校名与文档自查。

相关：[[school-key-normalization]]
