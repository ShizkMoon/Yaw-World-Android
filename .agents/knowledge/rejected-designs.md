---
name: rejected-designs
description: 被否掉的设计方案清单：合成超时、并 RunZoneCache、为拟真加契约字段、起服务器——别重新提
updated: 2026-11-26
---

# 被否掉的设计方案（不要重新提）

> 本篇只收**工程取舍**层面的否决（怎么做更差）；产品与合规的范围红线见 [[out-of-scope]]。

## 把第三方 HTTP 的超时合成一个

合并连接池是对的，合并超时是错的——它们是不同的预算：jsDelivr 45 s（CDN 上 12 KB 文档，给宽是因为移动网络不是 CDN）、逆地理 4 s（跑在上传路径上，地址是可选项，绝不能拖住上传）。合成一个数要么掐死 CDN 抓取，要么让逆地理卡住上传。现行做法：共享传输层（core 的 `HttpClient` trait），超时各自声明在 `Budgets`，并有测试钉住不可相等。

## 把 `RunZoneCache` 并进 `KeyedFileCache`

`FileCampusBasemapCache` 与 `FileSchoolRoadsCache` 是同一件事换两个名字，已并成 `KeyedFileCache`；但 `FileRunZoneCache` 形状不同——一个账号一个文件、里面装的是**列表**（最近几个校区的答案）不是「一个 key 一个值」、读取整体解码不是按键查、写入是「替换同校区旧条目 + 只留 N 条」与「最旧优先」淘汰不同。硬塞要两边都改形。且 `CachedRunZone` 挂着 `RunZoneData`，牵动跑区业务链整条，搬缓存等于先整体下沉跑区模型（那是 `session/` 状态机的规模）。

## 为拟真需求改跨语言契约

随机 salt、脏 GPS 开关之类的需求全部在现有字段的取值范围内做，不为 UI 需求改 core 的字节契约。同理「给请求加个字段」之前先问：core 的契约里有这个字段吗？

## 给 core 配上 `TcpListener`

core 是被前端调用的库，没有也不该有监听端口（见 [[core-migration-target]]）。

## 在 Gradle 里编译 `.so`

会让客户端构建依赖 Rust 工具链与整套 NDK，换机器或 CI 直接红；core 独立后那个 task 会指向另一个仓库的源码。校验（`SHA256SUMS` + `expectedCoreVersion`）比编译便宜（见 [[core-artifact-contract]]）。

## 开跳过 TLS 校验的快捷方式

企业代理或自定义 CA 的网络问题要给 core 加可注入的根证书集解决，不开跳过校验的快捷方式（见 [[third-party-http]]）。
