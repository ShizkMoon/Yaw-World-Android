---
name: memory-rotate
description: 记忆滚动复查（记忆迭代）机制。每次对话收尾前，按 frontmatter 的 created 找最早创建的【记忆总数/10】篇（排除本轮已修正过的）结合当前事实修正；精简优先，过时表述直接删而非追加。Use when wrapping up a session (收尾 / 复查记忆 / memory rotate), when AGENTS.md §7 instructs to run it, or when asked to 复查旧记忆.
---

# 记忆滚动复查（memory rotate）

每次对话**任务收尾之前**，除了中途已经做过的关键词匹配修正之外，还要按创建时间滚动复查一批最旧的记忆。规则定义在 `AGENTS.md` §7，这里只写怎么执行。

## 快速路径

```bash
cd <repo>
# 1. 挑出本批文件（ceil(总数/10) 篇，排除本轮已修正过的）
python -I .agents/skills/memory-rotate/scripts/pick.py .agents/memory <今天日期 YYYY-MM-DD> \
  --skip <本轮已修正的文件名>...
# 2. 逐篇复查后，用 touch-frontmatter.py 把 reviewed 写为今天
python -I .agents/skills/memory-rotate/scripts/touch-frontmatter.py .agents/memory <文件名>...
```

`python -I` 必须带，理由同 [[markdown-reflow-shares-one-structure-definition]] 所在技能：防止仓库里的同名模块被导入。

## frontmatter 约定

每篇记忆的 YAML 头带两个日期字段（无 frontmatter 的老文件补上时 `created` 取 `git log --reverse --format=%as --diff-filter=A -- <file>` 的第一条）：

```yaml
---
name: some-memory
description: 一句话，用于关键词匹配判断相关性
created: 2026-11-23
reviewed: 2026-11-25
---
```

- `created`：git 首次提交日期，**永不改动**——排序锚点。
- `reviewed`：上次复查日期。轮换脚本用它把「本轮已处理」排除在下轮之外；**全文无需改动时只更新它**，这就是「使之下轮不会被视为旧记忆」的落点。

`pick.py` 把 `created` 为空/缺失的文件视为最旧优先入选，所以补 frontmatter 不急，下轮自然会轮到它们。

## 修正原则（精简优先）

1. **结合当前事实核对**：记忆说的是否仍是事实？被上游提交、架构迁移（如 5.3 业务下沉）、删除推翻的内容按现状改写。
2. **整篇无用的删整篇**，有用的一两句话转移到相关记忆或 `AGENTS.md` 再删；同时更新 `.agents/memory/README.md` 索引。删除是正常操作，不是异常。
3. **过时表述直接改写或删除，不追加**。「2026-XX-XX 用户决定……」式的追加日志是最差的形态——读者要自己拼装出「现在到底怎样」。正确结果是**正文只描述现状**，历史进「为什么」一句话带过。
4. 无需改动 → 只跑 `touch-frontmatter.py` 更新 `reviewed`。

## 验收

- `pick.py` stderr 的 `total=` 应等于 `.agents/memory/*.md` 数减 1（README）。
- 每篇被处理（含仅刷新 reviewed）的文件，frontmatter 必须带上 `created` 与 `reviewed`。
- 删过文件时 `README.md` 索引同步删行；改动后跑 markdown-reflow 的 `scan.py`，必须 `files_with_wrap=0`。
