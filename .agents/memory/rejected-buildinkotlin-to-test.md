---
name: rejected-buildinkotlin-to-test
description: 否决已被反转：buildInKotlin 移出 main，2026-11-24 owner 拍板
created: 2026-11-23
reviewed: 2026-11-23
---

# 否决：把 `buildInKotlin` 移到 test（2026-11-24 已被 owner 反转）

**曾经提过、核对后否掉；后来目标形态变了，这条否决本身也失效了。** 下面先记旧论证（历史），再记反转。

## 旧论证（2026-11-23，当时成立）

想法：`RunReportBuilder.buildInKotlin`（1114 行）在生产路径上只在 core 加载失败时才走，看起来已退化成「给 core 当 oracle」，移进 `src/test` 能让 `RunReportBuilder.kt` 从 1477 行降到 ~360 行。

否决理由：JVM 单测里没有 `libcampusrun_core.so`，`build()` 必然回落到 `buildInKotlin`。十几个 JVM 测试（`RunReportBuilderTest`、`RunReportBuilderCalorieTest`、 `RunReportRowFieldsInvarianceTest`、`RunUploadPacketTest` 等）都经 `build()` 走这条路。所以它**同时是设备上的生产回落路径和 JVM 测试的执行路径**，不是 oracle 专用代码。移走会让这些测试全部拿不到实现。

当时的替代做法：抽出 `CalorieMath`（237 行，MET / 千卡 / 体重回退）。那部分与包体构造无关，且 `RunReportBuilder` 保留同名委托，公开 API 与全部调用点一行未改。

## 2026-11-24 已被 owner 显式反转

owner 定了新目标形态：core 是功能完整的跨平台核心，Kotlin 只剩前端（[[core-complete-kotlin-frontend]]）。据此，批次 B-5 把 `buildInKotlin` **降为 test-only 或直接删除**，设备上的生产回落路径不再保留——`.so` 装不上就拒绝上传，与 `collect/` 现在的处理一致（见 `docs/32`）。

旧论证的两条前提逐条失效：

- 「它是生产回落路径」——生产回落本身是要撤销的东西，不是要保护的东西。
- 「十几个 JVM 测试经 `build()` 走它」——这批测试随 B-5 一起删或改写；契约载体改成语料 + `gen_corpus`，`cargo test` 直接跑在 core 里，不需要 JVM 侧再有一份 Kotlin 实现当 oracle。

**注意**：反转的是结论，不是理由。当时「移进 `src/test` 会让 JVM 测试拿不到实现」这个观察仍然正确——所以 B-5 不能只挪文件，必须同时处理那批测试，否则删掉回落路径的当天它们就全红。

相关：[[refactor-round-2-split]]、[[core-kotlin-seam]]、[[core-complete-kotlin-frontend]]
