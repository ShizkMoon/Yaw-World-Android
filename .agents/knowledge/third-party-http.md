---
name: third-party-http
description: 第三方 HTTP 在 core 的 source/ 层：不进端点表、不走信封；core 只发单个请求，编排留 Kotlin
updated: 2026-12-05
---

# 第三方数据在 core 的 `source/` 层，不进端点表

- **现状**：高德与 Nominatim 逆地理在 `yaw-world-protocol/src/source/`（`mod.rs` / `geocode.rs`），`campus_source_amap` / `campus_source_nominatim` 两个 C ABI + 两个 JNI。jsDelivr 的 mod 清单与文件拉取已升级为 mod 专属三方法（`schoolModManifest`/`schoolModDownload`/`schoolModParse`，见 [[school-roads-manifest]]），`source/cdn.rs` 与 `campus_source_catalog` / `campus_source_geojson` 已随 campus-nav 清单链退役删除（2026-12-05）；`sourceGeojson` JNI 入口仍在，Kotlin 侧只剩 androidTest 断言在调它。`app/src/main` 里 `import okhttp3` 已归零。OSM / Overpass 底图链已于 2026-11-25 整体删除。
- **不进 29 行端点表，也不进信封模型**。端点表假定「路径 + 方法 + `@ApiCrypto` 四标志 + `{d,h,k,p,t}` 信封」全套存在，第三方请求一样都没有。
- `source/` 只共享传输层：`yaw-world-protocol/src/http.rs` 的 `HttpClient` trait。测试里换一个 mock 就能断言请求形状，不必起本地服务器。
- 超时各自声明：CDN 45 s / 逆地理 4 s，写在 `yaw-world-protocol/src/source/mod.rs` 的 `Budgets`，并有 `the_budgets_are_forty_five_and_four_seconds` 测试钉住不可相等。

## core 只发单个请求，编排留在 Kotlin

逆地理的编排三样全在 Kotlin `ReverseGeocoder`，每一样都是「一次 FFI 装不下」：

| 留在 Kotlin 的 | 为什么 |
| --- | --- |
| 高德 → Nominatim 的回退顺序 | 界面要报「哪个来源答的」，两次独立调用才分得清 |
| 两个来源共享的 4 s 截止时间 | 拆成两次 FFI 调用会各看自己的窗口，预算静默翻倍 |
| Nominatim 每秒一次限速 | 进程级状态（上次什么时候问的），函数装不住 |

所以是 `campus_source_amap` 与 `campus_source_nominatim` 两个独立导出，不是一个带回退的 `geocode`。这条原则适用于后续任何「带重试 / 带限速 / 带跨调用状态」的第三方调用。

## 已知局限：TLS 根证书

core 的 `rustls` 用内置 `webpki-roots`，**不读系统证书库**（OkHttp 读）。主流 CA 都在里面，三个真实端点在桌面与模拟器上实测通过；企业代理或用户自定义 CA 会失败。遇到那种网络要给 core 加可注入的根证书集，不要开一条跳过校验的快捷方式。
