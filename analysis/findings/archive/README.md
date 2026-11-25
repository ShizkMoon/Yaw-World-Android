# findings 归档

归档日期 2026-11-25。这里放**任务回执型** findings：正文主要是「本轮改了 client/ 哪些文件、单测多少绿、边界声明（没碰设备/没 commit）」，而它们描述的实现大多已被后续 Kotlin → core 迁移（`docs/32`、`docs/35`）覆盖，今天读不到有效结论。保留理由与 `docs/archive/README.md` 一致：证据还查得到、过程值得追溯。现行结论看 `docs/` 与顶层 `analysis/findings/`，冲突时以现行文档为准。

本目录里的文件互相引用（都是同一批历史链条），引用文字仍是原名，路径视为相对本目录。它们**没有被任何 `docs/` 或 `README.md` 引用**，所以归档不影响现行文档的证据链。

| 文件 | 归档原因 |
| --- | --- |
| `2026-10-30-client-smoke.md`、`-fixes.md`、`-round2.md`、`2026-10-30-client-smoke-round2-fixes.md` | 客户端冒烟验收各轮回执：改码 + 单测绿；结论（如 headerSign 日志一行化）已在代码与测试中 |
| `2026-10-30-run-start-e2e.md`、`-round2.md`、`-round3.md`、`-fixes.md` | 起跑链路 e2e 三轮验收与修复回执，结论已进 `docs/25` |
| `2026-10-30-run-abandon.md`、`-and-order-e2e.md`、`2026-10-30-run-chain-impl.md`、`-run-gate-fixes.md`、`-freeze-points-midrun.md` | 跑步入口/放弃/取点链路的实现记录，Kotlin 实现已下沉 core，旧记录过期 |
| `2026-10-30-profile-teacher-completion.md`、`2026-11-02-destination-completion.md` | 任务完成回执 |
| `2026-11-02-feature-trim.md`、`-analysis-segments.md`、`-verification.md` | 功能收敛分析、验证回执；现状看 `docs/` 架构文档 |
| `2026-10-30-doc-consistency-fixes.md` | 文档一致性修复回执（区别于顶层仍被引用的 `deliverable-audit.md`、`doc-patrol.md`） |
