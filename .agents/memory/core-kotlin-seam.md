---
name: core-kotlin-seam
description: core 独占线上字节与业务，Kotlin 只剩 UI/胶水/薄壳
created: 2026-11-24
reviewed: 2026-11-24
---

# 前后端分离：core 是功能完整的核心，Kotlin 只剩前端

2026-11-24 owner 定了目标形态：**Rust core 本身是一个功能完整的核心，能够跨平台；Kotlin 只承担前端相关的部分**（原话与背景见 [[core-complete-kotlin-frontend]]）。

所以「哪些东西在 core 里」是契约问题，不是代码组织偏好。这一轮还是**换语言重写**，不是把文件挪个目录：迁移期间两侧暂时都有实现，每批结束要删掉 Kotlin 那份。

## 目标分层（core 内部）

| 层 | 放什么 | 边界 |
| --- | --- | --- |
| `api/` | 29 行端点表（路径/方法/`@ApiCrypto` 四标志）、23 个公共头、`tokenSign`、`headerSign`、包体信封、发送、响应三分支、上传包体与签名 | 线上字节的唯一真相；`CoreGateway` 的方法体只有行名 |
| `source/` | OSM / Overpass、高德与 Nominatim 逆地理、jsDelivr 清单与几何 | 无信封、无签名，不进端点表；走 `HttpClient` trait，测试可 mock。见 [[third-party-http-stays-okhttp]] |
| `data/` | 缓存、路网实体、校名归一化与 digest、卡路里、GeoJSON 几何与轴序转换 | 不碰网络，不认识 Kotlin 类型 |
| `collect/` | 判定引擎（`core/src/collect/`，已有） | 不迁，只被调用 |
| `session/` | 会话状态机（起跑 → 取点 → 判定 → 结束 → 上传） | 待建，状态在 core 内流转 |

Kotlin 只剩三样：Compose UI、平台胶水（传感器 / 位置 / 通知 / 持久化）、JSON 薄壳。薄壳把 core 交回的正文塞进 Gson 模型，不做业务判断。

## 迁移期的分界（今天是这个状态，不是终态）

| 今天归 core | 今天归 Kotlin |
| --- | --- |
| 端点表、23 个公共头、`tokenSign` / `headerSign` | 把正文解成实体（`ApiEnvelopes` / `EntityCodec` / Gson） |
| 包体信封、发送、响应三分支 | UI、编排、持久化 |
| 轨迹生成、判定引擎、上传包体与签名 | 第三方 HTTP（OSM / 逆地理 / jsDelivr） |
| 会话与设备字段的**消费** | 会话与设备字段的**持有** |

`CoreGateway` 的方法体只有行名。core 算出的 `dataJson` 客户端不读——`ApiReply` 只取 `status` 加一段文本，字段语义全在 Kotlin。这张表的右列就是接下来要搬走的清单。

## 「跑圈数据下载」拆开看

- **记录列表 / 详情**（汇总字段）：请求走 core，解码在 Kotlin。
- **轨迹本体**（`run_data`，gzip+Base64 逐列）：不走网关。先取 OBS 票据（core），再 GET 签名 URL——**只有 runner 有这条路径**（`FetchBodyCommand` → `ObsDownloader`，Java 的 `java.net.http`），客户端只有 PUT。core 里 `http::get_bytes` 零调用者，也没有 `campus_obs_get` 导出。
- **跑区围栏 / 打卡点**：传输在 core，解析在 Kotlin。
- **上传**：core 全链。

## 客户端今天没有历史记录页

`RunRepository` / `RemoteRunRepository` / `RunRecordPrefs` / `RunHistoryMapping` 全部零构造点，四条路由里没有一条读历史。仓库里有这些类不等于这个功能能跑，见 [[no-run-history-screen]]。

## core 独立成仓库时的五个挡路点

1. **JNI 符号名把 Kotlin 包名钉进 ABI**（21 个 `Java_com_campusrun_client_data_api_NativeCore_*`）。改包名不编译失败，只在第一次调用时 `UnsatisfiedLinkError`。
2. **已解决（批次 B-1，2026-11-24）**：产物契约落在三处——`client/app/src/main/jniLibs/SHA256SUMS` （每个 ABI 一条 sha256）、`verifyCoreChecksums`（`preBuild` 依赖，哈希不符即失败）、 `NativeCore.expectedCoreVersion`（`0.1.0+<源文件集 sha256 前 12 位>`，启动时 `assertCoreVersion()` 比对）。重编 `.so` 要同时改后两者，漏一个就是启动即崩。
3. **Kotlin 单测按相对路径读 core 语料**（`File("core/fixtures/run_report_corpus.json")`）。拆了就断；复制一份又是第二个真相源。语料应跟着 core 走，客户端只消费。
4. **Kotlin 侧仍是包体链的参考实现**（`buildInKotlin` 同时是生产回落路径与 JVM 测试路径）。批次 B-5 把它降为 test-only 或删除，生产回落随之消失，见 [[rejected-buildinkotlin-to-test]]。契约载体是语料 + `gen_corpus`，不是另一边的 Kotlin 代码。
5. **`CoreGateway` 手写镜像了 `session.rs` 的 `DeviceProfile` / `Session`**。这是「core 独占线上格式」唯一被违反的地方，靠 JSON 形状维持，两边各改一处就静默漂移。**批次 B-3**（`EntityCodec` 的 Rust 版）把正文解码收进 core，这份镜像一并撤销。

**runner 是第二个消费者**：29 行里只有 10 行走 core（`CoreApiClient.ENDPOINTS`），其余走自己的 `ApiClient.prepare` + `TokenSigner`。core 独立后 runner 也要吃同一份产物契约。

相关：[[third-party-http-stays-okhttp]]、[[school-roads-manifest-single-copy]]、 [[core-complete-kotlin-frontend]]
