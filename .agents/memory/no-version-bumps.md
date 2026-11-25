---
name: no-version-bumps
description: 版本号归 owner，随编译分发决定
created: 2026-11-23
reviewed: 2026-11-25
---

# 不动版本号

`client/app/build.gradle.kts` 的 `versionCode` / `versionName` **归 owner**，随编译分发决定。

我们只做局部功能开发，不自行升版本。同理 `README.md` 进度表里的版本描述也不主动改——那一行上游自己也长期没同步，属于上游遗留，不是要修的 bug。

**为什么记这条**：2026-11-23 有一次 squash 时把冲突解成了「保留我们的 0.6.0」，被 owner 明确纠正「不修改版本号，版本号交给仓库主随编译分发决定」。冲突的默认解应该是保留上游的版本号。

相关：[[squash-not-cherry-pick]]
