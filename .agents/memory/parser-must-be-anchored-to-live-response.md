---
name: parser-must-be-anchored-to-live-response
description: 解析器不能用候选键猜形状，失败也不许静默假兜底
created: 2026-11-25
reviewed: 2026-11-25
---

# 解析器必须被真实响应钉住，失败不许静默假兜底

线上取点响应键是 `pointsResModels`；`CheckpointParser` 当时用候选键「猜形状」、测试里没有任何真实响应夹具，5 个点被解析成 0 个、开始按钮直接消失。猜形状的解析器必须被真实响应钉住。

两处「静默假跑」已被删除：404 回退内置假点位、zonelist 解析出 0 跑区当空列表。旧行为让用户以为自己跑过；失败一律变可读文案 + 禁止开始。

错误要分层 Carry：取点失败时保留已取得的围栏（`partial`），不要无条件清空 `zone`，否则把「围栏成功」的证据一起抹掉。已下线路由（如 `destinationRun/points`，线上 404）保留声明但标注「不得回退」，堵死生产调用。

相关：[[server-point-set-unstable]]、[[contract-confidence-discipline]]
