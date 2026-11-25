---
name: rejected-merge-runzonecache
description: 否决：RunZoneCache 存取形状不同，并进 KeyedFileCache 要两边改形
created: 2026-11-23
reviewed: 2026-11-25
---

# 否决：把 `RunZoneCache` 并进 `KeyedFileCache`

**曾经提过、核对后否掉。**

`FileCampusBasemapCache` 和 `FileSchoolRoadsCache` 是同一件事换了两个名字（key 一个文件、读/写/删/淘汰逐字相同），已经并成 `KeyedFileCache`。第三份 `FileRunZoneCache` 看着也一样。

**为什么不能并**：

- 它**一个账号一个文件**，里面装的是一个**列表**（最近几个校区的答案），不是「一个 key 一个值」；
- 读取是 `read(): List<CachedRunZone>` 整体解码，不是 `read(key)` 按键查；
- 写入是「替换同校区的旧条目 + 只留 N 条」，淘汰规则与 `KeyedFileCache` 的「最旧优先」不同。

硬塞进来要两边都改形，`KeyedFileCache` 会从「一个 key 一个文件」变成两个模式。

相关：[[refactor-round-2-split]]
