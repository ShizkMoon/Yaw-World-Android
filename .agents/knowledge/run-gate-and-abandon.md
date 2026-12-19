---
name: run-gate-and-abandon
description: 起跑门禁与放弃本次的现行设计：老师绑定不是门禁只决定成绩归属、放弃只从暂停入口给
updated: 2026-12-20
---

# 起跑门禁与放弃本次的现行设计

**老师绑定不是起跑门禁，只决定成绩归属**：未绑定 / `quitClass=1` 只在按钮上方显示可忽略提示 +「去绑定」，开始按钮常驻。真正阻断起跑的只有两处：`startRun()` 的 emit+return、`RunScreen` 把按钮整体替换成「去绑定老师」；其余 grep 命中都是文案或状态描述。绑定态唯一可靠来源是服务端 `myTeacher` 布尔（`student/get/class` 回读）；读取失败回退 `NONE`，不把老师列表变错误页。绑课写接口 body `{cid, mid}` 已实测 confirmed（键序不影响解析），见 [[api-endpoint-contracts]]。

**放弃本次只从 PAUSED 给**：误触成本不对称（RUNNING 三枚等宽按钮易误丢真实成绩）、暂停本身就是确认动作、RUNNING 已有暂停 / 结束两条出口。ViewModel 层也拒绝（`status != PAUSED` 直接 return），防止未来误加按钮静默丢数据；`abandonRun()` 刻意不碰 `trackStore`、不调网络。登出/账号切换另外走 `RunSessionController.discard()`：任意 live 状态（含 RUNNING）直接丢弃进行中会话并清 `run_session_state`，不写记录、不动已保存记录（2026-12-20）。
