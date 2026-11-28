---
name: core-migration-target
description: core/Kotlin 边界现状：五层分层、归 Kotlin 三样、跑圈数据下载分工、e2e 验证 CLI 归 core
updated: 2026-11-28
---

# core 与 Kotlin 的边界现状

目标形态（owner 2026-11-24 拍板）：**Rust core 本身是功能完整的跨平台核心；Kotlin 只承担前端**。core 后续可能独立成仓库，这条边界当契约维护。「哪些东西在 core 里」是契约问题，不是代码组织偏好；迁移是**换语言重写**，不是挪文件，每批结束删掉 Kotlin 那份。

## core 内部五层

| 层 | 放什么 | 边界 |
| --- | --- | --- |
| `api/` | 29 行端点表（路径/方法/`@ApiCrypto` 四标志）、信封密码学与 KDF（`crypto.rs`）、`{d,h,k,p,t}` 信封（`envelope.rs`）、23 个公共头与两签名（`headers.rs`）、发送与响应三分支（`{r,s,v}` 白盒 / Base64 JSON / 明文，`call.rs`）、轨迹生成（`track.rs`）、上传包体（`report/`）、OBS 轨迹读回（`obs_read.rs`） | 线上字节的唯一真相；`CoreGateway` 的方法体只有行名 |
| `source/` | 第三方 HTTP：高德与 Nominatim 逆地理、jsDelivr 清单与几何 | 无信封无签名不进端点表；走 `HttpClient` trait 可 mock（见 [[third-party-http]]） |
| `data/` | 纯数据语义：缓存（`cache.rs`）、路网实体与清单查表（`school_roads.rs`）、校名归一化与 digest（`school_key.rs`）、卡路里（`calorie.rs`）、逆地理响应解析（`geocode.rs`）、正文容器判定（`entity.rs`） | 不碰网络、不认识 Kotlin 类型、**不读时钟**（"now" 由调用方传入）。**有意没有 `geojson` 模块**：绘图半在 Kotlin 的 `GeoJsonFeatures.kt`，core 只留唯一一处换轴在 `school_roads::point_of` |
| `collect/` | 判定引擎（规则见 [[collect-engine]]） | 只有一份实现，Kotlin 不再判收点、建行、算窗口 |
| `session/` | 会话状态机（起跑 → 取点 → 判定 → 结束 → 上传） | 会话文档由 `campus_session_document` 用 `Session` 自己拼，客户端只交九个设备值（`DEVICE_FIELDS` 顺序，个数不对被拒并报字段名）；正文容器形状判定由 `campus_entity_decode` 回答，e2e CLI 与客户端共用。打卡点判定已收进 `core/src/session/checkpoints.rs`（25 m 闭区间、顺序认第一个未过、随机认半径内、已过不变回），`CheckpointTracker`/`RunSessionState` 都走可注入的 `CheckpointRules`。**`RunSessionController`（900 行）不搬**：每步绑定位订阅/前台服务/落盘/上传队列，core 不管 Android 生命周期 |

验收标准：线上字节不变、断言在 cargo test、薄壳不加 JVM 测试、Kotlin 旧实现删干净。

**归 Kotlin 的只剩三样**：Compose UI、平台胶水（传感器 / 位置 / 通知 / 持久化）、JSON 薄壳。薄壳把 core 交回的正文塞进 Gson 模型，不做业务判断；core 算出的 `dataJson` 客户端**不读**（`ApiReply` 只取 `status` + 一段文本）。

**Kotlin 薄壳不写 JVM 测试**：业务断言落 `cargo test`（`source/` 和 `data/` 只依赖 `HttpClient` trait 与纯函数，mock 一行就能断言请求形状）；JSON 形状靠 androidTest 与联调。

## 「跑圈数据下载」不是一个动作

| 数据 | 谁发请求 | 谁解码 |
| --- | --- | --- |
| 记录列表 / 记录详情（汇总字段） | core（行名 `records` / `recordDetail`） | Kotlin |
| 轨迹本体读回（`run_data` 的 GET，gzip+Base64 逐列） | **不经过网关**：票据（core）→ GET 签名 URL → 逐列解 gzip+Base64，全在 core 的 `campus_obs_run_read` | Kotlin 只编排 |
| 跑区围栏 / 打卡点 | core（`geofence` / `fivePoint`，`sign` 走 `campus_path_sign`） | Kotlin |
| 上传 | core 全链（含包体与签名） | — |

## e2e 验证 CLI 归 core（2026-11-27 起）

e2e 不再是第二个外部消费者，它就在 core 里：`core/src/bin/e2e/`（编排逻辑在 bin 内的 `harness/`），与客户端 JNI 共用同一批函数。core 独立成仓库时 e2e 随行，`e2e/` 工作目录只留运行时状态（state/logs，gitignore；登录参数在 gitignore 的 `.agents/secrets/session.json`，由 import-session 技能从模拟器 debug 包导入——core 只收调用方传参，不接触模拟器）。

## 判断一段逻辑归谁

**换一个前端，这段代码还要不要重写？** 要 → 归前端（Compose UI、传感器、位置、通知、`filesDir` 这类平台胶水）；不用 → 归 core。

core 是**被前端调用的库**（cdylib + C ABI + JNI），不是监听端口的服务：没有也不该有 `TcpListener`、路由表、端口配置。「模拟后端」指「替前端把《运动世界》服务端的活干完」，不是自己起服务器。仓库里没有任何私钥（`crypto.rs` 只有 `RSA_MODULUS` 与 `RSA_PUBKEY_DER`），core 永远只能当客户端那一侧——这正是它该有的位置。对外面（C ABI 约定、路由表、位级一致性）见 [[core-abi-surface]]。
