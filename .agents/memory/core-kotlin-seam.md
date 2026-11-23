# 前后端分离：线上字节归 core，字段语义归 Kotlin

owner 交代的目标形态是 **Rust core + Kotlin 前端**，并且**core 后续可能单独挪到别的仓库开发**。
所以「哪些东西在 core 里」是契约问题，不是代码组织偏好。

## 分界

| 归 core | 归 Kotlin |
| --- | --- |
| 端点表（29 行，路径/方法/`@ApiCrypto` 四标志） | 把正文解成实体（`ApiEnvelopes` / `EntityCodec` / Gson） |
| 23 个公共头、`tokenSign`、`headerSign` | UI、编排、持久化 |
| 包体信封、发送、响应三分支 | 第三方 HTTP（OSM / 逆地理 / jsDelivr） |
| 轨迹生成、判定引擎、上传包体与签名 | 会话与设备字段的**持有**（core 只消费 JSON 文档） |

`CoreGateway` 的方法体只有行名。core 算出的 `dataJson` 客户端**不读**——`ApiReply` 只取
`status` + 一段文本，字段语义全在 Kotlin。

## 「跑圈数据下载」拆开看

- **记录列表 / 详情**（汇总字段）：请求走 core，解码在 Kotlin。
- **轨迹本体**（`run_data`，gzip+Base64 逐列）：不走网关。先取 OBS 票据（core），再 GET 签名
  URL——**只有 runner 有这条路径**（`FetchBodyCommand` → `ObsDownloader`，Java 的
  `java.net.http`），客户端只有 PUT。core 里 `http::get_bytes` 零调用者，也没有
  `campus_obs_get` 导出。
- **跑区围栏 / 打卡点**：传输在 core，解析在 Kotlin。
- **上传**：core 全链。

**客户端今天没有历史记录页**：`RunRepository` / `RemoteRunRepository` / `RunRecordPrefs` /
`RunHistoryMapping` 全部零构造点，四条路由里没有一条读历史。仓库里有这些类 ≠ 这个功能能跑。

## core 独立成仓库时的五个挡路点

1. **JNI 符号名把 Kotlin 包名钉进 ABI**（21 个 `Java_com_campusrun_client_data_api_NativeCore_*`）。
   改包名不编译失败，只在第一次调用时 `UnsatisfiedLinkError`。
2. **`.so` 手工 `cargo ndk` 编好入库**，gradle 无构建 task，`SHA256SUMS` 不覆盖它。
   跨仓库要一份产物契约：ABI 清单 + sha256 + core 版本。
3. **Kotlin 单测按相对路径读 core 语料**（`File("core/fixtures/run_report_corpus.json")`）。
   拆了就断；复制一份又是第二个真相源。语料应跟着 core 走，客户端只消费。
4. **Kotlin 侧仍是包体链的参考实现**（`buildInKotlin` 同时是生产回落路径与 JVM 测试路径）。
   契约载体必须是语料 + `gen_corpus`，不能是另一边的 Kotlin 代码。
5. **`CoreGateway` 手写镜像了 `session.rs` 的 `DeviceProfile` / `Session`**。这是「core 独占线上
   格式」唯一被违反的地方，靠 JSON 形状维持，两边各改一处就静默漂移。

另外 **runner 是第二个消费者**：29 行里只有 10 行走 core（`CoreApiClient.ENDPOINTS`），其余走
自己的 `ApiClient.prepare` + `TokenSigner`。core 独立后 runner 也要吃同一份产物契约。

相关：[[third-party-http-stays-okhttp]]、[[school-roads-manifest-single-copy]]、
[[rejected-buildinkotlin-to-test]]
