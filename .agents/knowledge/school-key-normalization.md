---
name: school-key-normalization
description: 清单键是归一化校名的 SHA-256，归一化规则是契约，改了等于清单全失效
updated: 2026-12-01
---

# 校名 digest 与归一化

清单（campus-nav 的 `assets/school-roads.json`）的键是归一化校名的 SHA-256 hex：

NFKC（全角→半角）→ 去掉空白与 `·-—–_/\()（）[]【】<>《》,，.。:：;；'"` → lowercase → SHA-256。

**归一化是契约，不是实现细节**：改它等于让清单里所有已发布条目静默失效。规则由 core 的单测钉死（`yaw-world-protocol/src/data/school_key.rs`：同一校区的各种写法同键、去空白去标点但保留校名、空校名无键），Kotlin 侧 `data/schoolroads/SchoolRoads.kt` 的 `SchoolKey` 是同一份规则的镜像。

**为什么需要归一化**：服务端同一校区在不同接口里会带空格、不带空格、用全角或半角括号（登录响应的 `campusName` 与 `user/info` 的口径不同），归一化后必须同键。

摘要单向不可逆，清单里只出现摘要不出现校名，写进仓库不泄露真实校名。
