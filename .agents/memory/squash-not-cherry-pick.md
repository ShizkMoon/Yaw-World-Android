---
name: squash-not-cherry-pick
description: 一批相关提交在历史里只留一条
created: 2026-11-23
reviewed: 2026-11-25
---

# 合入上游用 squash

owner 明确要求过：一批相关提交最终在历史里**只有一条**。指的是**提交粒度**，不是 push 次数。

```bash
git switch -c <branch> origin/main
git merge --squash <旧tip>      # 冲突通常只在版本号
```

冲突时**保留上游的版本号**（见 [[no-version-bumps]]）。

相关：[[check-drift-before-push]]
