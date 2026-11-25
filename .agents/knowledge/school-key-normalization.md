---
name: school-key-normalization
description: 清单键是归一化校名的 SHA-256，归一化规则是契约，改了等于清单全失效
updated: 2026-11-26
---

# 校名 digest 与归一化

清单（campus-nav 的 `assets/school-roads.json`）的键是归一化校名的 SHA-256 hex：

NFKC（全角→半角）→ 去掉空白与 `·-—–_/\()（）[]【】<>《》,，.。:：;；'"` → lowercase → SHA-256。

**归一化是契约，不是实现细节**：改它等于让清单里所有已发布条目静默失效。规则由 `SchoolRoadsCatalogTest` 用合成校名（`Demo University Main Campus`）逐条钉死。

**为什么需要归一化**：服务端同一校区在不同接口里会带空格、不带空格、用全角或半角括号（登录响应的 `campusName` 与 `user/info` 的口径不同），归一化后必须同键。

摘要单向不可逆，清单里只出现摘要不出现校名，写进仓库不泄露真实校名。
