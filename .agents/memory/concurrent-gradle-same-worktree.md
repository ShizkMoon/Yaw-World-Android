---
name: concurrent-gradle-same-worktree
description: 多 worker 同一 checkout 跑 Gradle 会抢锁/OOM/被 SIGTERM，需隔离并核源码版本
created: 2026-11-25
reviewed: 2026-11-25
---

# 同一 worktree 上并发跑 Gradle 会互相干扰

多个 worker 同时在同一 checkout 上跑 `gradlew`，实测出现 exit 137（OOM，测试 JVM 只有 `-Xmx512m`）、exit 143（被 SIGTERM）、load average ≈ 42，以及别人正在改 `ui/run/` 中间态导致的编译失败；等对方编译恢复后重跑即绿，是环境问题不是代码问题。

隔离手段：`-I` init script 把 `project.buildDir` 挪到独立目录（避免 XML 报告被别人 `rm -rf`）、`--max-workers=1` 降并发、必要时按方法名逐条 `--tests` 跑。

并发还会让「用来构建的代码」与「验证时的代码」不是同一版：复验前核源码 mtime / sha，别拿缓存产物当最新版。

相关：[[env-notes-must-name-the-account]]
