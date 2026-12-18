---
name: server-behavior
description: 服务端行为与协议怪癖：点集不稳定、取点限流、月巡账号冻结、官方包体的反直觉字节行为
updated: 2026-12-09
---

# 服务端行为与协议怪癖

## 月巡账号冻结（2026-12-08 现场唯一一次目击）

月巡人工复查除了给单条记录补标「无效」（见 [[credited-mileage-daily-cap]]），还对账号实施**限时冻结**：冻结期间跑步页 GO（开始）按钮不可用，按钮上方显示**红色实时剩余时长倒计时**（用户目击，2026-12-08）；未申诉、未手动操作，冻结到点自动解除（2026-12-09 01:05 实测 `isUserBanned=false`、全读端点恢复正常）。冻结时长规则未实测（封禁起点与倒计时终值均无样本）。被冻结账号的会话（token）仍然有效——冻结期间实测到打卡点请求被拒（业务拒绝而非 401），读端点照常可读。倒计时的数据源候选与下次冻结的实测清单见 [[api-endpoint-contracts]] 的 isUserBanned 小节。同账号 `creditScore=320`（2026-12-09 解封后实测），与冻结阈值的关系未知。

## 服务端对相同取点请求返回不同点集，跑动中必须冻结点集

`v560/get/1/distance/{d}` 对逐字节相同的请求（同坐标 / 同 uuid / 同 sign / 同 selectedUnid）连发三次给出三套不同点集，不只是「按当前位置裁」。顺序跑 policy=1 的「第 N 个」因此不稳定：`CheckpointTracker.rebuilt()` 按 `id` 搬运 `passed`，换集合后已过的点可能消失、进度回落，`order` 按新数组下标重编会让「下一个」跳到另一个点。

客户端修法：`refreshZone()` 在 RUNNING / PAUSED 直接 return，闸门放在 `zoneLoading=true` 之前；IDLE / FINISHED 仍加载（`canStart` 依赖点数）。已知边界：FINISHED 后 resume 仍换点集，但结果卡读 `lastRun` 快照、记录列表读 `SavedRun` 字段，已完成记录不被改写。这是客户端兜底，服务端随机性仍在，任何直接调三段链的外部客户端都会遇到。

## 取点限流

同一账号取点位 **5 分钟内最多 3 次**，第 4 次返回 `10603`。联调时别连点。代码里对应 `RunViewModel` 的冷却窗口与「刚刷新过点位，N 秒后再试」提示。

## 网关行为

- **无有效 `headerSign` → HTTP 200 + Content-Length: 0（空 200 不是业务成功）**；带 appVersion 但缺头 → 500 `版本号格式错误!`。
- 路由探测与 401 排查判据见 [[api-contract-basics]]；响应信封 `BasicBean` 的键别名（error/status/code/resultCode、message/msg/desc）同见该篇。

## 官方包体里必须保留的「怪」（改了就不再字节对齐）

- `useMobilityTools` 的百分比是 `(int)((unqualified/size)*100.0f)`，`2/4` 先截断成 0 ⇒ **0%**；「4 段 2 段 = 50%」是需求 brief 的误读。core（`yaw-world-core/protocol/src/report/segments.rs`）保留整数除法。
- 正文 `segmentJson` 恒 `""` 是官方 `setSegmentJson` 末行无条件清空的结果，不是缺口；信封里的 `segment_json` 是直接从本地表序列化的另一条路，不受清空影响。
- `is131017` 是官方方法名笔误，常量实为 131072；`state` 是等值判断不是位掩码，`256|131072` 时两个判断都不命中（官方 bug，照抄未修）。
- `Utils.OooOOOO` 用 `setScale(2, RoundingMode.UP)`，与 `HALF_UP` 只在 1490–1495 m 这段（规则是 1500 m）不同。
- 早期 Kotlin 实现里 `state` 恒 0 是「未判」不是「正常」（缺 `speedTop/stepTop/stepBottom/maxRunTime`）；core 已实现 `state_of`，不要把「恒 0」当现状。
