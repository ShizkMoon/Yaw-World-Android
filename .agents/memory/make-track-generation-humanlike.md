---
name: make-track-generation-humanlike
description: 远期 TODO：轨迹拟真分三批
created: 2026-11-24
reviewed: 2026-11-24
---

# 生成轨迹拟真化按三批推进（远期 TODO）

2026-11-24 与仓库主定下的方向：「生成并上传」的轨迹生成要分三批改得更像真人跑出来的。排序标准是**不新增跨语言字段、改动小、收益大**。这是远期计划，不是已完成的事——每一批动手前先看本文和当时的官方行为证据（`analysis/findings/`）。

## 第一批：只用现有字段做文章

1. **脏 GPS**：`RunReportBuilder` 的 `bdG` 写死 `BDG_UNKNOWN = -1`、`locType = 0`、`state = 1`，三个都是常量；官方对同一字段的取值随定位状态变化。应与生成器的 accuracy/satellites 波动联动（官方 score 门 `isValidPoint > 65` 就是靠这几项打分的）。
2. **步频贴住速度**：core `track.rs` 与 Kotlin 兜底 `TrackFabricator.rowsFor` 里步频/速度是解耦的（Kotlin 侧 `speed` 是与位置无关的 AR(1) 序列，步数只有 `coerceAtLeast(20)` 下限）；应改成步频 = 速度/步幅的函数加噪声。注意请求参数 `stepFreq` core 目前解析了但没用上。
3. **停顿**：红绿灯、低头系鞋带、打卡点驻足——GPS 点在停顿处聚集、speed=0。时长用既有双钟表达（`flag` 原始钟、`totalTime` 不含暂停），不需要新字段。

## 第二批：生理与路线物理

4. **疲劳**：配速随里程缓慢变差。现在的配速腿模型（4–8 段、因子 0.72–1.28）是对称的，没有整体漂移项，8 km 最后一公里和第一公里一样快，不像人。
5. **路线物理**：弯道减速、跑道内外道周长差（每外道一圈约 +7 m）、坡度对配速的影响。

## 第三批：契约内微调

6. **长度误差改比例制**：`RECORDED_LENGTH_SPREAD_METERS = 50.0` 是绝对值。8 km 时 ±0.6% 无感，但 500 m 时 ±10% 一眼假。改成按距离的比例误差；改动要过 core 的 recorded-length 断言。**跑测试前先确认机器**：`ShizkMoon` 的机器装了 cargo 可以直接跑（见 [[cargo-toolchain-is-installed]]），`demoliisher` 的机器没有，得靠 runner 或对方验证。

## 被否掉的

- **为拟真新增跨语言契约字段**（随机 salt、脏 GPS 开关之类）：[[core-kotlin-seam]] 定的边界是线上字节归 core，为拟真需求改契约不划算。上面三批全部在现有字段的取值范围内做。
- **把配速做成完全恒定**：服务器的检查只卡总量（时长=距离×配速的恒等式、`stepDistance` 的 2.0 min/km 行类型门），逐秒配速是装饰性的；恒定反而比有快有慢更假。

相关：[[record-generate-then-upload]]、[[core-kotlin-seam]]
