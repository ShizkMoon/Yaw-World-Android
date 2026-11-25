---
name: server-point-set-unstable
description: 服务端对逐字节相同的取点请求返回不同点集，跑动中必须冻结点集
created: 2026-11-25
reviewed: 2026-11-25
---

# 服务端对相同请求返回不同点集，跑动中必须冻结点集

`v560/get/1/distance/{d}` 对逐字节相同的请求（同坐标 / 同 uuid / 同 sign / 同 selectedUnid）连发三次给出三套不同点集，不只是「按当前位置裁」。顺序跑 policy=1 的「第 N 个」因此不稳定：`CheckpointTracker.rebuilt()` 按 `id` 搬运 `passed`，换集合后已过的点可能消失、进度回落，`order` 按新数组下标重编会让「下一个」跳到另一个点。

客户端修法：`refreshZone()` 在 RUNNING / PAUSED 直接 return，闸门放在 `zoneLoading=true` 之前；IDLE / FINISHED 仍加载（`canStart` 依赖点数）。只改三行闸门，就用三条新测试守住——临时撤掉闸门重跑，测试立刻变红，证明断言真的有效。

已知边界：FINISHED 后 resume 仍换点集，但结果卡读 `lastRun` 快照、记录列表读 `SavedRun` 字段，已完成记录不被改写；只有 FINISHED 页顶部实时指标会跳。这是客户端兜底，服务端随机性仍在，任何直接调三段链的外部客户端都会遇到。

相关：[[run-gate-and-abandon-decisions]]、[[official-byte-parity-quirks]]
