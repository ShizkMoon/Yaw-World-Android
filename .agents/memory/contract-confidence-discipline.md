---
name: contract-confidence-discipline
description: 置信度推导纪律：审计数字现场重算、字符串证据不等于路由存在、推断体不当契约
created: 2026-11-25
reviewed: 2026-11-25
---

# 契约置信度的推导纪律

- 审计 / brief 的统计数字要现场重算：审计说「其余 72 条 / 上表 67 条 / 表末 4 条」，按 catalog `doc_section` 重算是 `65+21+3=89`；72 是 `static` 总数，不是「不在 §3.7 的条数」。
- 审计前提也可能被证伪：两条 comment publish 路径它说 grep 0 命中应删除，实际在 `analysis/strings/libapp.strings.txt` 有命中（它指定的 `analysis/dump/` 路径不存在）；且**有字符串证据不等于路由存在**，标 `unconfirmed` 而非删除。
- 不能自证的数字改成弱化表述，不造清单；文档交叉引用用 § 编号而非行号，行号会漂。
- 静态推断的请求体不当契约：`choose/class` / `cancel/class` 当时用「调用计数断言」把写接口锁死成零调用，而不是靠注释说别调；实测 confirmed 后才解锁。
- 文档口径冲突时以 catalog / 现行 `docs/` 为准，历史 findings 里的数字是当时的快照，不要回写也不要照抄。

相关：[[parser-must-be-anchored-to-live-response]]
