---
name: knowledge-rotate
description: 知识库滚动复查（知识迭代）机制。每次对话收尾前，按 frontmatter 的 updated 找最久未核实的【知识总数/10】篇（排除本轮已核实过的）结合当前事实修正；精简优先，过时表述直接删而非追加。Use when wrapping up a session (收尾 / 复查知识 / knowledge rotate), when AGENTS.md §7 instructs to run it, or when asked to 复查旧知识.
---

# 知识库滚动复查（knowledge rotate）

每次对话**任务收尾之前**，除了中途对关键词匹配到的知识文件做过的修正之外，还要滚动复查一批最久未核实的知识：**按 `updated` 排序取最早的【知识文件总数 / 10】篇（向上取整，排除本轮已核实过的）**，逐篇结合当前事实修正。规则定义在 `AGENTS.md` §7，这里只写怎么执行。

**为什么轮换的是 knowledge 而不是 memory**：memory 现在是决策日志，记录的是「当时为什么这么定」，不存在与事实冲突，不会过期，不轮换；knowledge 只留最新事实，会随架构演进过期，必须持续核对——这就是知识迭代的落点。

## 快速路径

```bash
cd <repo>
# 1. 挑出本批文件（ceil(总数/10) 篇，排除本轮已核实过的）
python -I .agents/skills/knowledge-rotate/scripts/pick.py .agents/knowledge <今天日期 YYYY-MM-DD> \
  --skip <本轮已核实的文件名>...
# 2. 逐篇核实后，用 touch-frontmatter.py 把 updated 写为今天
python -I .agents/skills/knowledge-rotate/scripts/touch-frontmatter.py .agents/knowledge <文件名>...
```

`python -I` 必须带：防止仓库里的同名模块被导入。

## frontmatter 约定

每篇知识只有三个字段：

```yaml
---
name: geo-datums
description: 一句话，用于关键词匹配判断相关性
updated: 2026-11-26
---
```

- `updated`：上次核实日期。轮换脚本用它排除「本轮已处理」；**全文无需改动时只更新它**，使之下轮不再被选中。**没有 `created` 字段**——知识不记历史，创建日期没有信息量（git log 有）。
- 新建知识文件时 `updated` 写当天。

## 修正原则（精简优先）

1. **结合当前事实核对**：知识说的是否仍是事实？被架构迁移、删除、上游提交推翻的内容按现状改写。
2. **整篇无用的删整篇**，有用的一两句话并进相关知识再删；同时更新 `.agents/knowledge/README.md` 索引。删除是正常操作，不是异常。
3. **过时表述直接改写或删除，不追加**。正确结果是**正文只描述现状**；决策变动的来龙去脉不写在这里，去 `.agents/memory/` 当天的日志文件记一笔。
4. 无需改动 → 只跑 `touch-frontmatter.py` 更新 `updated`。

## 与 memory 日志的配合

复查中发现某条知识被推翻（比如 owner 拍板改了设计）：先在 `.agents/memory/` 当天文件记决策日志，再改写知识正文、刷 `updated`。知识只留结论，日志只留变动。

## 验收

- `pick.py` stderr 的 `total=` 应等于 `.agents/knowledge/*.md` 数减 1（README）。
- 每篇被处理（含仅刷新 updated）的文件，frontmatter 必须带 `updated`。
- 删过文件时 `README.md` 索引同步删行；改动后跑 markdown-reflow 的 `scan.py`，必须 `files_with_wrap=0`。
