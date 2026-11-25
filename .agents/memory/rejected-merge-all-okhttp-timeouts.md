---
name: rejected-merge-all-okhttp-timeouts
description: 否决：三个超时是三个预算，不能合成一个
created: 2026-11-23
reviewed: 2026-11-25
---

# 否决：把第三方 HTTP 的超时合成一个

**曾经提过、核对后否掉。** 2026-11-25 起只需守两个预算（Overpass 底图链整目录删除，原 90 s 一项随之消失，见 [[basemap-removed-2026-11-25]]）。

想法：每个调用方各建一个 `OkHttpClient` = 多套连接池与空闲线程，看起来该合并。

**合并连接池是对的，合并超时是错的**——它们是不同的预算：

| 调用方 | 预算 | 为什么 |
| --- | --- | --- |
| jsDelivr | 45 s | CDN 上一个 12 KB 文档；给宽只是因为移动网络不是 CDN |
| 逆地理 | 4 s | 跑在上传路径上，地址是可选项，绝不能拖住上传 |

合成一个数，要么掐死 CDN 抓取，要么让逆地理卡住上传一分半。**这条原则在 2026-11-24 第三方 HTTP 整体下沉 core 后依然成立**：`core/src/source/mod.rs` 的 `Budgets` 用 `cdn=45s` / `geocoder=4s` 两个值表达同一件事，并有 `the_budgets_are_forty_five_and_four_seconds` 测试钉住不可相等。

**做法**：共享底层连接池与 dispatcher（Kotlin 时代是 `ThirdPartyHttp`，现在是 core 的 `HttpClient` trait），超时各自声明。

相关：[[third-party-http-stays-okhttp]]、[[refactor-round-2-split]]
