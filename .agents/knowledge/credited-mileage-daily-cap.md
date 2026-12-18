---
name: credited-mileage-daily-cap
description: 服务端计入里程按日累计封顶的口径；历史页与模拟页共用 CreditedMileage，单条输入用官方 records 的 validDis，学期有效次数从 records 数且随 mod 窗口到位重读
updated: 2026-12-17
---

# 计入里程与有效次数

## 计分口径

服务端对一条跑法先过 `minDistance` 起计线（低于它记 0），再把**同一自然日的有效跑合计**压到 `dayGoal`（每日计分上限，米）。上限按天共用，按单条分别封顶会多算。设备时区的自然日、当天按开跑时刻排序扣额度；无效记录记 0 且不占当天额度。两条都超过当天总额时，扣减先后只影响单条显示值，合计不变。

**单条里程的输入是官方 `records` 列表的 `validDis`**（2026-12-07 起，`RunRecord.validDistanceMeters`）：它是服务端对这条记录自己的判定里程，**不含日封顶**——现网实测（2026-12-07，GDPU 账号）12-06 两条 `validDis` 6760 / 5099，学期卡只认 8000。所以日上限仍在本地按天分配；字段缺失或为 0 时回落 `totalDis`。`validDis` 也不反映无效判定：一条 `complete=false` 的导出记录 `validDis` 仍是原值 2881，所以「无效记 0」靠三样：`complete`、mod `validTime` 窗口，以及服务端的复查结论——列表 `status != 0` 或 `appealStatus == 4`（申诉未通过）。2026-12-08 月巡样本：一条 `complete=true` 的记录被官方标「无效」，列表 `status=2`、`appealStatus=4`，详情 `isCheat=1`、`statusInfo=你的跑步成绩已被系统判为可疑`。**该条已于 2026-12-09 翻回**（用户未申诉、服务端单方面回滚：`status` 2→0、`isCheat` 1→0、`appealStatus` 4→1，详见下方翻案记录与 [[api-endpoint-contracts]]）——月巡「无效」判定每次都要重读列表，不能缓存。

客户端两处展示都走 core 的同一份计入引擎（`yaw-world-core/protocol/src/data/credited.rs`）：

- 历史页走 `NativeData.historyForm`：一批记录进，成表行 + 每条 `credited`/`invalid` 出，**输出行保持输入页序**（服务器 `records` 是、最新在前），`credited` 按记录 id 回填。引擎的 `of_days` 按日升序返回，不能拿它的输出按位置与输入行 zip——两者顺序不同，会把每条记录的计入里程整体错位到别的记录上。
- 模拟页 `SimulatorViewModel.creditedMeters` 用 `AppContainer.creditedTodayMeters()` 取当天服务端已计里程，剩余额度 = `dayGoal − 已计`。额度用完时预览计入 0，上传门槛 `canUpload` 随之关闭——不能靠再跑一条把上限顶开。读不到历史或 mod 时按已计 0、规则不截断处理，预览照常可用。

学期进度的大数字来自服务端 `recordssummary/semester` 的 `semesterValidDis`（米 ÷ 1000），是服务端按上述口径累计后的成绩里程；detail 见 [[api-endpoint-contracts]] 与 [[client-data-mappings]]。

真机数值核对（GDPU，2026-12-06）：同一天两条有效跑 `6.76 + 5.10 = 11.86 km`，服务端当天只给 `8.00 km`；排除已标无效的那条后，历史页逐条计入之和 `57.73 km` 减掉多算的 `3.86 km` 得 `53.87 km`，与学期卡显示的 `53.9 km` 一致。

2026-12-08 复核：本学期 11 条记录里，月巡标无效的一条（`status=2`）与开跑在 06:00–21:00 窗外的一条各记 0，其余逐条计入之和 `53.909 km`，与 `recordssummary/semester` 的 `semesterValidDis=53909` 完全一致。

2026-12-09 追记：月巡那条翻回有效（见上），上面的 `53909` 是翻案前的实况；翻案后的 `recordssummary/semester` 未复测，历史页逐条计入会自动多回 `5099 m`（`validDis` 原值），下轮读学期卡时顺带对拍一次。

## 有效次数

`SingleSemesterRunInfo.semesterCount/semesterValidCount` 是死字段恒 0，客户端从 records 自己数：记录条数与计入引擎的同步判定——**计入 0 的行既带「无效」徽标也不进有效次数**（2026-12-17 用户口径：计 0 必标无效，判定同源；线上 11.19 当日 13:23 的 8000 m 吃满上限，其后四条计入 0 却无徽标，唯一标了的 20:37 与它们同一成因，漏标属实）。`record_counts` 与历史页 `historyForm` 共用 `of_days` 引擎。mod 异步加载，首次读取时窗口还没到位，先按 `complete` 数出的结果偏大；`ProfileViewModel` 订阅 `schoolModState.state` 的 `doc` 变化，在窗口到位后补一次读取。相关字段口径见 [[api-endpoint-contracts]]，mod 状态见 [[client-architecture]]。
