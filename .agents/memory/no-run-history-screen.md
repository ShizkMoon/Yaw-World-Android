---
name: no-run-history-screen
description: RunRepository 全家零构造点，客户端读不了历史，只有 runner 能
created: 2026-11-24
reviewed: 2026-11-24
---

# 客户端没有历史记录页

`data/run/RunRepository.kt`、`RemoteRunRepository.kt`、`DemoRunRepository.kt`、`RunRecordPrefs.kt` 全部**零构造点**：`AppContainer` 不建它们，`CampusRunApp` 的四条路由（run / record / profile / teacher）没有一条读历史。`loadRecords()` / `loadRecordDetail()` 在 `main` 里没有任何调用者。

**为什么记这条**：2026-11-23 排查「跑圈数据下载在不在 core 里」时，差点把「仓库里有 `RemoteRunRepository`」读成「客户端能下载历史」。两者不是一回事。

要读历史今天只有 runner：`list-records`（`runnings/records`）、`get-record` （`runnings/get_one_record`）、`fetch-body`（详情 + OBS GET，逐列解 gzip+Base64）。

这些类仍在仓库里是有意的：`RunHistoryMapping` 由 `RunHistoryMappingTest` 钉住契约， `RemoteRunRepository` 是「将来做历史页」的现成入口。**删它们之前先确认 owner 不再打算做这一页。**

相关：[[core-kotlin-seam]]、[[campusmap-was-removed]]
