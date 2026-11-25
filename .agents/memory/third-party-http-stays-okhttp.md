---
name: third-party-http-stays-okhttp
description: 第三方数据在 core 的 source/ 层，不进端点表；core 只发单个请求
created: 2026-11-23
reviewed: 2026-11-25
---

# 第三方数据在 core 的 `source/` 层，不进端点表

文件名沿用旧结论，是为了让既有链接不失效；结论已经变了两次。OSM / Overpass 底图链已于 2026-11-25 整体删除（[[basemap-removed-2026-11-25]]），`source/` 现在只剩三个文件：`mod.rs`、`geocode.rs`、`cdn.rs`。

## 现在的结论（2026-11-25 现状）

- **搬迁已完成。** 高德与 Nominatim 逆地理、jsDelivr 清单与几何都在 `core/src/source/`，`campus_source_amap` / `campus_source_nominatim` / `campus_source_catalog` / `campus_source_geojson` 四个 C ABI + 四个 JNI。`client/app/src/main` 里 `import okhttp3` 已归零，`ThirdPartyHttp.kt` 已删。
- **不进 29 行端点表，也不进信封模型。** 端点表假定「路径 + 方法 + `@ApiCrypto` 四标志 + `{d,h,k,p,t}` 信封」全套存在，第三方请求一样都没有。
- `source/` 只共享传输层：`core/src/http.rs` 的 `HttpClient` trait。测试里换一个 mock 就能断言请求形状，不必起本地服务器。
- 超时仍然各自声明：CDN 45 s / 逆地理 4 s，写在 `core/src/source/mod.rs` 的 `Budgets`，理由见 [[rejected-merge-all-okhttp-timeouts]]。Overpass 那 90 s 预算随底图删除一起消失。

## 一条新原则：core 只发单个请求，编排留在 Kotlin

逆地理看起来该整个搬进 core，实际不该。三样东西留在 `ReverseGeocoder`，每一样都是「一次 FFI 调用装不下」：

| 留在 Kotlin 的 | 为什么 |
| --- | --- |
| 高德 → Nominatim 的回退顺序 | 界面要报「哪个来源答的」，两次独立调用才分得清 |
| 两个来源共享的 4 s 截止时间 | 拆成两次 FFI 调用会各看自己的窗口，预算静默翻倍 |
| Nominatim 每秒一次限速 | 进程级状态（上次什么时候问的），函数装不住，放 `static` 又会让两个调用方共享一个没约定的闸门 |

所以是 `campus_source_amap` 与 `campus_source_nominatim` 两个独立导出。这条原则适用于后续任何「带重试 / 带限速 / 带跨调用状态」的第三方调用。

## 已知局限：TLS 根证书

core 的 `rustls` 用内置的 `webpki-roots`，**不读系统证书库**（OkHttp 读）。主流 CA 都在里面，三个真实端点在桌面与模拟器上都实测通过；但**企业代理或用户自定义 CA 会失败**。遇到那种网络要给 core 加可注入的根证书集，不要开一条跳过校验的快捷方式。

## 历史：两次结论变化

- **2026-11-23**：结论是「第三方 HTTP 永远不进 core，这是上游文档明确保留的例外」。推理是行名模型装不下第三方，而 core 当时只有行名模型这一条网络路径，于是「装不下行名模型」被读成了「不能进 core」。
- **2026-11-24 上午**：目标改成 core 是功能完整的跨平台核心（[[core-complete-kotlin-frontend]]），于是决定搬进 `source/`。前半句仍然成立——`source/` 就是为了让「不进端点表」继续成立而加的。
- **2026-11-24 下午**：搬完，并确认了上面那条「单个请求」原则。

相关：[[core-kotlin-seam]]、[[school-roads-manifest-single-copy]]、[[three-geo-datums]]、[[core-is-a-library-not-a-server]]
