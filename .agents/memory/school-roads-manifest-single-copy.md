---
name: school-roads-manifest-single-copy
description: 路网清单只有一份，在 campus-nav，客户端按需拉，不打进 APK
created: 2026-11-23
reviewed: 2026-11-23
---

# 校内路网清单只有一份

清单在 `campus-nav` 仓库的 `assets/school-roads.json`，走 jsDelivr 发布；本仓库的客户端**读取**它。

**不要在两处各存一份清单，也不要往 APK 里打副本。**

**为什么**：2026-11-23 之前客户端带了一份内置种子，owner 问「为什么我明明已经交代过用 campus-nav 管理 school-roads，还是产生了 assets/school-roads.json」。核对后发现那份种子的理由站不住：

- 它的条目指向的也是 jsDelivr，所以「首启离线可用」并不成立；
- 首启时还没有 `campusName`，本来也用不上；
- 它是第二个真相源，有人加学校的那一刻就过期——而那正是清单存在的意义。

所以改成按需拉取，失败不闩死（下次查找会重试），并区分「清单拉不到」和「学校未发布」两种情况。

相关：[[school-key-normalization]]、[[third-party-http-stays-okhttp]]
