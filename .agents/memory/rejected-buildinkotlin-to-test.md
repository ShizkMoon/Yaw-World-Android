# 否决：把 `buildInKotlin` 移到 test

**曾经提过、核对后否掉。**

想法：`RunReportBuilder.buildInKotlin`（1114 行）在生产路径上只在 core 加载失败时才走，
看起来已退化成「给 core 当 oracle」，移进 `src/test` 能让 `RunReportBuilder.kt` 从 1477 行
降到 ~360 行。

**为什么不行**：JVM 单测里没有 `libcampusrun_core.so`，`build()` 必然回落到 `buildInKotlin`。
十几个 JVM 测试（`RunReportBuilderTest`、`RunReportBuilderCalorieTest`、
`RunReportRowFieldsInvarianceTest`、`RunUploadPacketTest` 等）都经 `build()` 走这条路。
所以它**同时是设备上的生产回落路径和 JVM 测试的执行路径**，不是 oracle 专用代码。移走会让
这些测试全部拿不到实现。

**替代做法**：抽出 `CalorieMath`（237 行，MET / 千卡 / 体重回退）。那部分与包体构造无关，
且 `RunReportBuilder` 保留同名委托，公开 API 与全部调用点一行未改。

相关：[[refactor-round-2-split]]
