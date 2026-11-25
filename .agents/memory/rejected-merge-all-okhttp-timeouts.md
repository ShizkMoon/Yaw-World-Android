---
name: rejected-merge-all-okhttp-timeouts
description: 否决：三个超时是三个预算，不能合成一个
created: 2026-11-23
reviewed: 2026-11-23
---

# 否决：把三个 OkHttp 的超时合成一个

**曾经提过、核对后否掉。**

想法：三处 `OkHttpClient.Builder()` 各建一个客户端 = 三个连接池、三组空闲线程，看起来该合并。

**合并连接池是对的，合并超时是错的**——它们是三个不同的预算：

| 调用方 | 预算 | 为什么 |
| --- | --- | --- |
| Overpass | 90 s | 一次校区范围的查询天然慢，冷镜像要几十秒 |
| jsDelivr | 45 s | CDN 上一个 12 KB 文档；给宽只是因为移动网络不是 CDN |
| 逆地理 | 4 s | 跑在上传路径上，地址是可选项，绝不能拖住上传 |

合成一个数，不是把 Overpass 掐死，就是让逆地理卡住上传一分半。

**做法**：`ThirdPartyHttp` 共享底层连接池与 dispatcher，三个超时各自声明，理由写在那张表里。

相关：[[third-party-http-stays-okhttp]]、[[refactor-round-2-split]]
