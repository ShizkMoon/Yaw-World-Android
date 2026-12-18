---
name: school-key-normalization
description: 校名有两套键口径：SchoolKey.digestOf（归一化 SHA-256 全长，缓存键）与 modHash（原文 SHA-256 前 7 位，mod 文件名）；归一化规则是契约
updated: 2026-12-07
---

# 校名 digest 与归一化

校名到键有**两套口径并存**，用途不同，不能互相替代：

1. **SchoolKey.digestOf**（`data/schoolroads/SchoolRoads.kt`，实现在 core `school_key.rs`）：NFKC（全角→半角）→ 去空白与 `·-—–_/\()（）[]【】<>《》,，.。:：;；'"` → lowercase → SHA-256 **全长 64 位**。用于跑区缓存键（campus 文件）与 `SchoolRoads.digest` 元数据（overlay 的磁盘缓存键随 `FileSchoolRoadsCache` 退役，2026-12-07）。
2. **modHash**（`RemoteSchoolModRepository.modHash`）：school 原文（服务端会话原样，**不归一化**）的 SHA-256 前 7 位 hex。用于 mod 文件名与 mods 清单键（`yaw-world-school-modules` 的 `collected/<hash7>.json` 与 `manifest.json`）—— mods 仓库 README 把文件名钉在原文上。

**为什么保留归一化**：服务端同一校区在不同接口里会带空格、不带空格、用全角或半角括号，归一化后本地缓存必须同键（服务端 `campusName` 与 `user/info` 口径不同）。mod 文件名选原文口径是 mods 仓库的发布决定（清单与文件名天然一致，客户端不改原文）。

归一化规则由 core 的单测钉死（`yaw-world-core/protocol/src/data/school_key.rs`：同一校区的各种写法同键、去空白去标点但保留校名、空校名无键），Kotlin 侧 `SchoolKey` 是同一份规则的镜像。

摘要单向不可逆，入库文本只出现摘要不出现校名，不泄露真实校名。
