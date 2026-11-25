---
name: ai-docs-are-not-committed-alone
description: 只改 AGENTS.md / .agents/ 的会话不提交不推送，等有代码改动一并提
created: 2026-11-24
reviewed: 2026-11-24
---

# 只动 AI 工作流的改动：不提交、不推送

2026-11-24 owner 定的规矩：**一次会话如果只改了 AI 工作流相关的东西——`AGENTS.md`、 `.agents/`（含 `memory/`）——就不提交也不推送**，改动留在工作区，等下一次有真实改动时一并提交推送。

## 豁免的前提是「只」

**同一次会话里还改了 `docs/`、`README.md`、代码、测试、构建脚本或资产，就已经不是「只动 AI 工作流」**，`AGENTS.md` 与 `.agents/` 的改动必须和它们进同一笔提交。不要拆成单独一条，也不要留在工作区等下一批——它们本来就是被那笔改动引发、为解释那笔改动而写的。

2026-11-24 真实踩过一次：修 `docs/28`、`docs/35`、`README.md` 的过期计数时，顺手改了 `AGENTS.md` 的 `data/` 行和 `.agents/memory/` 的几条记忆，却按「只动 AI 工作流」把后者留在工作区，只推了 docs。owner 纠正：「`.agents/` 或 `AGENTS.md` 的改动是要随 docs 或代码改动一并提交的」。

根因是旧措辞把触发条件写成了「等后面有真实**代码**改动时一并提交」，于是「同批改了 docs」读起来像仍可豁免。正确读法见 `AGENTS.md` §1.3.1：豁免只管「只」那一种情形。

## 其余细则

- **`docs/` 与 `README.md` 是交付物**，永远照常提交。它们出现在会话里，正是「一并提交」的触发条件，不是「docs 自己单独提交、记忆继续攒着」。
- 判断标准是「有没有改到会被人运行或阅读的东西」：代码、测试、构建脚本、资产、`docs/`、`README.md` 都算。
- 攒着的时候**不要 `git add`**，让它们保持未暂存，避免下一个人接手时误以为已提交。
- 一并提交时，正文写清这一笔除了代码/文档还带了哪些记忆更新。

**为什么**：`AGENTS.md` 与 `.agents/memory/` 是给 agent 看的工作底稿，不是交付物。它们单独成一次提交会把历史切碎，也让「这一笔改了什么功能」变难查；但它们又必须紧跟实际改动，所以最自然的落点是和引发它们的那次改动放在一起。

**来由**：2026-11-24 有两条纯文档提交（`783f05b`、`d81f560`）已经推上去，被 owner 要求回撤。回撤方式：`git branch backup/docs-before-revert d81f560` + `git format-patch` 到 `_backup/`， `git reset --mixed ec06314`（保留工作区改动），再 `git push --force-with-lease=main:<远端当前SHA>`。文档改动原样留在工作区。

相关：[[squash-not-cherry-pick]]、[[check-drift-before-push]]
