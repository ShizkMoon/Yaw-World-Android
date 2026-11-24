# 第三方数据可以进 core，但走 `source/` 层，不进端点表

2026-11-24 起：OSM / Overpass、高德与 Nominatim 逆地理、jsDelivr 清单与几何**搬进 Rust core**
的 `source/` 层。文件名沿用旧结论，是为了让既有链接不失效；结论本身已经变了。

## 新结论

- 第三方数据**可以**进 core。目标是 core 成为功能完整的跨平台核心
  （[[core-complete-kotlin-frontend]]），数据源逻辑留在 Kotlin，等于每接一个数据源都要两边改。
- 但**不进 29 行端点表，也不进信封模型**。端点表假定「路径 + 方法 + `@ApiCrypto` 四标志 +
  `{d,h,k,p,t}` 信封」全套存在，第三方请求一样都没有。
- `source/` 走 core 自己的 `HttpClient` trait（`core/src/http.rs`，生产实现是 `UreqHttpClient`）。
  测试里换一个 mock 实现就能断言请求形状，不必起本地服务器。
- 超时仍然各自声明，三个预算一个都不能合：Overpass 90 s / CDN 45 s / 逆地理 4 s，理由见
  [[rejected-merge-all-okhttp-timeouts]]。

## 为什么曾经不进（2026-11-23 的结论，已作废）

当时的写法是「第三方 HTTP 永远不进 core，这是上游文档明确保留的例外，不要试图塞进行名模型」。

推理是：行名模型装不下第三方，而 core 当时只有行名模型这一条网络路径，于是「装不下行名模型」
被读成了「不能进 core」。

前半句今天仍然成立，后半句不成立。`source/` 层就是为了让前半句继续成立而加的：它和 `api/` 一样
用 `HttpClient` 发请求，但不共享端点表、不共享信封、不共享签名。

## 搬迁完成前

三处第三方客户端（`client/.../data/location/ThirdPartyHttp.kt`）今天仍在 Kotlin 的 OkHttp 上，
共享连接池、超时各自声明。搬完之前不要在 Kotlin 侧加新的第三方调用点，也不要在 core 里给
`source/` 开第二条 HTTP 实现。

相关：[[core-kotlin-seam]]、[[school-roads-manifest-single-copy]]、[[three-geo-datums]]
