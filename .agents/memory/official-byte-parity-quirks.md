---
name: official-byte-parity-quirks
description: 官方包体的反直觉行为：整数除法、正文 segmentJson 恒空、取整模式与状态位笔误
created: 2026-11-25
reviewed: 2026-11-25
---

# 官方包体里几处反直觉的字节行为

这些是照抄官方实现时必须保留的「怪」，改了就不再字节对齐：

- `useMobilityTools` 的百分比是 `(int)((unqualified/size)*100.0f)`，`2/4` 先截断成 0 ⇒ **0%**；「4 段 2 段 = 50%」是需求 brief 的误读。core（`core/src/report/segments.rs`）现仍保留整数除法。
- 正文 `segmentJson` 恒 `""` 是官方 `setSegmentJson` 末行无条件清空的结果，不是缺口；信封里的 `segment_json` 是直接从本地表序列化的另一条路，不受清空影响。
- `is131017` 是官方方法名笔误，常量实为 131072；`state` 是等值判断不是位掩码，`256|131072` 时两个判断都不命中（官方 bug，照抄未修）。
- `Utils.OooOOOO` 用 `setScale(2, RoundingMode.UP)`，与 `HALF_UP` 只在 1490–1495 m 这段（规则是 1500 m）不同。

早期 Kotlin 实现里 `state` 恒 0 是「未判」不是「正常」（缺 `speedTop/stepTop/stepBottom/maxRunTime`，且官方公式本身方向 / 单位可疑）；core 后来实现了 `state_of`，不要把「恒 0」当现状。

相关：[[core-complete-kotlin-frontend]]
