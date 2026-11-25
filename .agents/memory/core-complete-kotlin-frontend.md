---
name: core-complete-kotlin-frontend
description: 目标形态：core 是功能完整的跨平台核心，Kotlin 只剩前端
created: 2026-11-24
reviewed: 2026-11-24
---

# core 变功能完整的跨平台核心，Kotlin 只剩前端

2026-11-24 owner 的指令：**Kotlin 只承担前端相关的部分……Rust Core 本身是一个功能完整的核心，能够跨平台**。

这句话反转了此前的一条结论。2026-11-23 的边界是「线上字节归 core、字段语义归 Kotlin」，理由是 core 当时只覆盖官方协议的网络层。新目标把 core 的职责扩到业务逻辑本身，Kotlin 退成 UI 加平台胶水。分层与逐批计划见 `docs/35-kotlin-to-core-migration.md`，可执行的硬边界在 `AGENTS.md` §2.6。

## 分层

core 内部按职责分五层，互不越界：

| 层 | 放什么 |
| --- | --- |
| `api/` | 官方协议：端点表、公共头、`tokenSign` / `headerSign`、信封、发送、响应三分支 |
| `source/` | 第三方 HTTP：OSM / Overpass、高德与 Nominatim 逆地理、jsDelivr |
| `data/` | 纯数据语义：缓存、路网实体、归一化与 digest、卡路里、GeoJSON 几何与轴序 |
| `collect/` | 判定引擎（已有） |
| `session/` | 会话状态机（待建） |

Kotlin 剩三样：Compose UI、平台胶水（传感器 / 位置 / 通知 / 持久化）、JSON 薄壳。

`source/` 和 `api/` 不共享端点表，也不共享信封——行名模型假定「路径 + 方法 + `@ApiCrypto` + `{d,h,k,p,t}`」全套存在，第三方请求一样都没有。见 [[third-party-http-stays-okhttp]]。

## 批次顺序

| 批次 | 做什么 | 2026-11-24 状态 |
| --- | --- | --- |
| B-1 | 产物契约：`.so` 的 sha256 进 `jniLibs/SHA256SUMS`，`verifyCoreChecksums` 卡构建，`expectedCoreVersion` 钉源码 | 已完成（`860a6cd`） |
| B-2a | `data/` 层：缓存、路网实体、归一化与 digest、卡路里、GeoJSON 几何 | 部分完成（`4c12fc8`）：缓存 / 路网 / digest / 逆地理键已下沉，Kotlin 侧改薄壳；**`CalorieMath` 未接**（core 已导出 `campus_data_calorie` / `calorie_segments` / `weight`，Kotlin 一个都没调），**`RunZoneCache` 未搬也没写理由**，`GeoJsonFeatures` 有意不搬（绘图半，见 `core/src/data/mod.rs`） |
| B-2b | `source/` 层：三处第三方 HTTP 搬进 core | 未开始（`core/src/source/` 还不存在，四个 Kotlin 文件仍 `import okhttp3`） |
| B-3 | `EntityCodec` 的 Rust 版，撤销 `CoreGateway` 手写的会话镜像 | 未开始 |
| B-4 | `RunSession` 状态机 | 未开始（`RunSessionController.kt` 900 行未动） |
| B-5 | Kotlin 删重复实现，只剩薄壳 | 未开始（`buildInKotlin` 1114 行仍在 `src/main`，且仍是 `RunReportBuilder.kt:333` 的生产回落） |

顺序不能乱：B-1 不立契约，后面每批都要手工重编 `.so` 并靠人核对；`data/` 不先下沉， `source/` 搬过去也无处落数据。

## 两条已拍板的决定

**生产回落路径反转。** `RunReportBuilder.buildInKotlin` 从「设备上的生产回落」降为 test-only 或直接删除。此前否决「移出 main」的前提是「它是生产回落路径」，前提没了，否决失效。旧论证留在 [[rejected-buildinkotlin-to-test]]，不删——不然下次还会有人照着旧理由提一遍。

**薄壳不写 JVM 测试。** 业务断言落 `cargo test`：`source/` 和 `data/` 只依赖 `HttpClient` trait 与纯函数，mock 一行就能断言请求形状和输出，比 JVM 侧起 OkHttp MockWebServer 便宜。Kotlin 薄壳的 JSON 形状靠 androidTest 与联调验证。现有那批 JVM `data` 测试（79 个测试类）随迁移逐批删除，不是一次删光。

相关：[[core-kotlin-seam]]、[[core-is-a-library-not-a-server]]、[[third-party-http-stays-okhttp]]、 [[rejected-buildinkotlin-to-test]]、[[school-roads-manifest-single-copy]]
