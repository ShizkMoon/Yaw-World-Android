---
name: official-sample-distribution
description: 24 条真机样本的分布结论：同期 cohort 规则、生成器 12 条现行常量的实证依据、只记档的四条
updated: 2026-12-01
---

# 真机样本分布与生成器常量依据

## 方法论规则（先于一切常量）

**只有同期 cohort（2026-05 之后 10 条）的特征进生成器**；旧 cohort 独有特征只记档不改几何——官方 App 版本变了服务端口径跟着变，旧样本特征可能是被淘汰的写法。

## 改了码的八条（生成器现行常量的依据）

1. `type=3` 一段占 4.7%：只作标记，不改几何。
2. `type=7` 0.1%：已覆盖（配速门）。
3. **`bdG` 三档规则**：非 GPS = -1、satellites<4 取 0、其余取 1；生成器只产 0（偶尔 1）。
4. `stepDistance` 逐点字段：约 8% 概率从某行起锁 8..100 m。
5. `SATELLITES_MAX = 82`。
6. radius 长尾 0.2% 上界 260.45，写 2 位小数。
7. `MAX_WINDOW_STEPS = 36`（avgCadence 上界 131.478 同源）。
8. `flag = start - 3175 ± 489 ms`。

## 只记档的四条（别照着改）

- `segment_json.state=256` 与 `type=8` 全在旧 cohort。
- `extension_json` 空 gzip 与缺键两形都收、包不写该键。
- `status=1` 与里程/完成度无函数关系，不反推——且 `RunBodyBuilder` 的 `status`（=useMobilityTools）与记录详情 `status` **同名不同义**。

## 语料钉（已退役）

`yaw-world-protocol/fixtures/run_report_corpus.json` v2 六组官方录制样本及其三方对拍（core `corpus.rs`、Kotlin `RunReportCorpusParityTest`、e2e selftest）已于 2026-11-28 整体删除：用户拍板黑箱字节对拍由数据可视化复检替代。样本的分布结论（上两节）仍是从 24 条真机样本得出的有效事实，与其载体是否在库无关。

## 12 列与 11 键

生成器 JNI 出口是 12 列口径（`fixes_json`）；真跑采集行 11 键、`bdG`/`speed` 由包体层派生（[[collect-engine]]）。拟真改造的远期计划见 [[track-humanlike-roadmap]]。
