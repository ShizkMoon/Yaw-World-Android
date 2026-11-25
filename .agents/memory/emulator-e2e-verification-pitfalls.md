---
name: emulator-e2e-verification-pitfalls
description: 真机端到端验收的输入注入与 UI dump 坑：MIUI 吞 tap、坐标漂移、Compose 禁用态不可见
created: 2026-11-25
reviewed: 2026-11-25
---

# 真机端到端验收：输入注入与 UI dump 的坑

- MIUI freeform 场景的手写笔浮层会把 `input tap` 判为笔触拦掉、只放行拖动；反证是同设备系统设置页 tap 正常、app 内 swipe 正常。改用 TAB + ENTER 焦点驱动，每步留 `focused=true` 的 bounds 取证。
- 「开始跑步」按钮热区实测比文本中心低约 22 px，验收脚本不能缓存按钮坐标，每次激活前重新 dump `bounds`。
- Compose 按钮禁用态在 `uiautomator dump` 里看不出来（merged semantics 的 Child 恒 `enabled=true`、`clickable=false`）；「不可点」一律用行为证据判定，不要只读 XML 属性。
- Android 16 上 `dumpsys activity activities` 已无 `mResumedActivity`，等价字段是 `topResumedActivity`；`uiautomator dump` 把含双引号的 text 写成单引号属性，文案统计脚本要带单引号分支。
- `build-with-sdk.sh` 输出路径固定，复跑会覆盖已安装包：先 `cp` 出产物再装，或从设备回取 `base.apk` 校验 sha。多 worker 同一 worktree 并发跑 Gradle 还会抢锁 / OOM（exit 137）/ 被 SIGTERM（exit 143）；隔离手段是 `-I` init script 把 `buildDir` 挪到独立目录、`--max-workers=1`，复验前核源码 mtime / sha，别拿缓存产物当最新版。

相关：[[emulator-live-mode-manual-login]]
