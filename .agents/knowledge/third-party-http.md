---
name: third-party-http
description: 第三方 HTTP 在 core 的 source/ 层：只剩通用文档抓取 geojson；逆地理已退役，address 读 mod meta
updated: 2026-12-14
---

# 第三方数据在 core 的 `source/` 层，不进端点表

- **现状（2026-12-14）**：`source/` 只剩通用文档抓取一个入口（JNI `NativeSource.geojson`，Rust 门面 `source_geojson_json`）：调用方自己持 URL，原样取回文本；Kotlin 侧只有 androidTest 断言在调它。**运行时逆地理（高德 + Nominatim）整体退役**：`source/geocode.rs`、`data/address.rs`、`NativeSource.amap`/`nominatim`、`NativeData.address`（旧 `ReverseGeocoder` 与 `AMAP_WEB_KEY` 一并删除）。上传 `SportRecord.address` 改读 school mod 的 `meta.address.city`（随快照落盘，见 [[school-roads-manifest]] 与 mod 仓库 README 的 meta.address 契约；直筒子市如中山无县级区划，`district` 空串）。
- **不进 29 行端点表，也不进信封模型**。端点表假定「路径 + 方法 + `@ApiCrypto` 四标志 + `{d,h,k,p,t}` 信封」全套存在，第三方请求一样都没有。
- `source/` 只共享传输层：`yaw-world-core/protocol/src/http.rs` 的 `HttpClient` trait。测试里换一个 mock 就能断言请求形状，不必起本地服务器。

## 退役的编排原则（仍适用于未来的第三方调用）

退役前的逆地理链把「core 只发单个请求，编排留在 Kotlin」执行得很干净——回退顺序、共享截止时间、每秒限速都留在 Kotlin（`ReverseGeocoder`），core 的两个导出各自只发一次请求。这条原则依然有效：**带重试 / 带限速 / 带跨调用状态的第三方调用，状态不进 FFI 导出**；一次 FFI 调用只装一个请求。

## 已知局限：TLS 根证书

core 的 `rustls` 用内置 `webpki-roots`，**不读系统证书库**（OkHttp 读）。主流 CA 都在里面，真实端点在桌面与模拟器上实测通过；企业代理或用户自定义 CA 会失败。遇到那种网络要给 core 加可注入的根证书集，不要开一条跳过校验的快捷方式。
