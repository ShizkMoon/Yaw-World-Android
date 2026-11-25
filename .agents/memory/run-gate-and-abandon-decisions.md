---
name: run-gate-and-abandon-decisions
description: 起跑门禁的两条产品决策：老师绑定不是门禁、放弃只从暂停入口给
created: 2026-11-25
reviewed: 2026-11-25
---

# 起跑门禁与放弃本次的产品决策

**老师绑定不是起跑门禁，只决定成绩归属**：未绑定 / `quitClass=1` 只在按钮上方显示可忽略提示 +「去绑定」，开始按钮常驻。真正阻断起跑的只有两处：`startRun()` 的 emit+return、`RunScreen` 把按钮整体替换成「去绑定老师」；其余 grep 命中都是文案或状态描述。绑定态唯一可靠来源是服务端 `myTeacher` 布尔；读取失败回退 `NONE`，不把老师列表变错误页。

**放弃本次只从 PAUSED 给**：误触成本不对称（RUNNING 三枚等宽按钮易误丢真实成绩）、暂停本身就是确认动作、RUNNING 已有暂停 / 结束两条出口。ViewModel 层也拒绝（`status != PAUSED` 直接 return），防止未来误加按钮静默丢数据；`abandonRun()` 刻意不碰 `trackStore`、不调网络。

协程测试坑：`while(isActive){delay(200)}` 的 ticker 不能被 `advanceUntilIdle()` 排空，否则虚拟时间死循环；RUNNING 阶段只用 `runCurrent()`，收口后再 `advanceUntilIdle()`。

相关：[[server-point-set-unstable]]
