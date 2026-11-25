---
name: school-key-normalization
description: 校名 digest 是契约，归一化规则改了等于清单全失效
created: 2026-11-23
reviewed: 2026-11-25
---

# 校名 digest 是契约

清单的键是归一化校名的 SHA-256：

NFKC（全角→半角）→ 去掉空白与 `·-—–_/\()（）[]【】<>《》,，.。:：;；'"` → lowercase → SHA-256 hex。

**归一化是契约，不是实现细节**：改它等于让清单里所有已发布条目静默失效。所以规则由 `SchoolRoadsCatalogTest` 用合成校名逐条钉死。

**为什么需要归一化**：服务端同一校区在不同接口里会带空格、不带空格、用全角或半角括号（登录响应的 `campusName` 与 `user/info` 的口径不同），归一化后必须同键。

摘要写进仓库不泄露校名（单向），所以清单里只出现摘要，不出现校名——见 [[desensitize-school-names]]。
