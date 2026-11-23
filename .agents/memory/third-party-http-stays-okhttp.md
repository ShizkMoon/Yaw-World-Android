# 官方协议在 Rust core，第三方 HTTP 仍是 OkHttp

官方协议网络层已整体搬进 Rust core（`CoreGateway`），Kotlin 侧不再有 Retrofit / 签名 / 信封。
但**第三方 HTTP 仍走 OkHttp**：OSM 底图、高德/Nominatim 逆地理、jsDelivr 清单与几何。

**这是上游文档明确保留的例外**，不要试图把它们塞进行名模型——它们不是官方协议，没有信封、
没有签名、没有 `{d,h,k,p,t}`。

三处共用连接池（`ThirdPartyHttp`），但**超时各自声明**，见
[[rejected-merge-all-okhttp-timeouts]]。
