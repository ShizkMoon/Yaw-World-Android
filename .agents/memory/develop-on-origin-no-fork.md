---
name: develop-on-origin-no-fork
description: owner 已授权直接 push，不再用 fork；仓库无 CI，绿了靠本地
created: 2026-11-23
reviewed: 2026-11-25
---

# 直接在原仓库开发，不用 fork

2026-11-23 起，本仓库 owner 已授权直接 push。此前 `demoliisher/sports-world-campus-analysis` 这个 fork 已删除，**不要再建**。

**为什么**：fork 唯一的价值是「没有写权限时也能提改动」。owner 给了权限之后，fork 只剩成本—— 每次上游 force-push 都要在 fork 上重建历史，还要维护跨 fork 的 PR 写法。

**代价要记住**：本仓库**没有分支保护、没有 push 触发的 CI**。`.github/workflows/release.yml` 只在打 `v*` tag 或手动 `dispatch` 时跑。所以「测试绿了」这件事只能靠本地实跑，不能等 CI 兜底。

相关：[[check-drift-before-push]]
