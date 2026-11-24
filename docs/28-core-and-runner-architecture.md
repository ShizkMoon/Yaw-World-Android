# 现行架构：证据层 → core → client → runner

日期：2026-11-22。本文取代 [`docs/archive/28-windows-port-plan.md`](archive/28-windows-port-plan.md)（Windows 移植路线）与 [`docs/archive/29-phase-d-architecture.md`](archive/29-phase-d-architecture.md)（Phase D 决策）。那两篇的判断仍然有效，但代码布局改了两轮：runner 是 Java 不是 Kotlin，加密面从官方 `.so` 转到了 Rust core。以本文为准。

## 0. 四层，依赖单向

| 层 | 位置 | 干什么 | 产物 |
| --- | --- | --- | --- |
| 证据层 | `apk/`、`analysis/` | 原始 APK、脱壳 dex、jadx 输出、字符串表、端点 catalog、findings | 分析结论，不给代码 |
| 协议核心 | `core/`（Rust crate `campusrun-core` 0.1.0） | `{d,h,k,p,t}` 信封、`{r,s,v}` 解密、KDF、md5/sha256、轨迹生成 | `libcampusrun_core.so`（3 个 ABI），C ABI + JNI |
| Android 客户端 | `client/`（Kotlin + Compose 0.4.1 / versionCode 5） | 登录、跑区、跑步、记录、老师绑定、个人信息 | `app-debug.apk` |
| 无头 runner | `runner/`（Java 21 CLI） | 登录 → 拉点位 → 生成轨迹 → 上传，命令行可跑 | `runner/out/**.class` |

client 与 runner 之间没有代码依赖，两边都只依赖 `core/` 的 C ABI。`tools/unidbg` 是第三方工具现场（官方 `.so` 的 arm64 模拟器），core 与它没有编译期关系，只在验证时互相对照。

## 1. 证据层

两个样本，别混：

| 项 | 7.3.93 | 7.4.01 |
| --- | --- | --- |
| 角色 | 逆向分析对象，`docs/01` 到 `docs/27` 的结论都基于它 | 当前工作样本，`apk/base.apk`，versionCode 409 |
| 大小 | 330,321,806 B | 331,188,204 B |
| SHA-256 | `1eefb0bd…73b3c7` | `59d8fd59…7bde61` |
| 主要用途 | 业务 dex 脱壳、端点契约、白盒加密结构 | 交叉复核（`analysis/findings/2026-11-17-7401-parity.md`）、unidbg 与 Rust 信封的对照基准 |

`analysis/dump/` 里三份 dex：`business.dex`（8.9 MB 业务层）、`entity.dex`（9.8 MB，补出 502 个 entity 类）、`classes.dex`（71.5 MB，壳 + 自定义容器）。目录清单与入库状态见仓库根 `README.md`。

## 2. `core/`：协议核心

`core/Cargo.toml`：`campusrun-core` 0.1.0，edition 2021，`rust-version = "1.88"`，`crate-type = ["cdylib", "staticlib", "rlib"]`。依赖 `serde`/`serde_json`/`rand`/`md5`/`sha2`/`aes`/`base64`/`flate2`/`rsa`，`jni 0.21` 是可选依赖。

按职责分五层，依赖单向（层与层之间只向下依赖；`ffi` / `jni` 在顶层）：

| 层 | 源文件 | 内容 |
| --- | --- | --- |
| 协议 | `core/src/envelope.rs` | `{d,h,k,p,t}` 信封的构造与解析；`{r,s,v}` 响应只有解析 |
| 协议 | `core/src/crypto.rs` | AES-128-CBC、RSA k 字段、响应 KDF（`derive_response_key`，对应 `libnetseckit` 例程 `0x3b4b8`，向量在 `tools/kdf-vectors.txt`） |
| 协议 | `core/src/headers.rs` | 23 个公共头、`tokenSign` / `headerSign` 两条 MD5 链、Java `HashMap` 迭代序复刻 |
| 协议 | `core/src/api/` | 端点表（`endpoints.rs`，29 行 × `@ApiCrypto` 四标志）与请求流水线（`call.rs`：装头、签名、信封、发送、响应三分支） |
| 协议 | `core/src/session.rs` | 会话与设备画像的结构体（token / uid / sid / 20 字段设备画像） |
| 协议 | `core/src/http.rs` | `ureq` on `rustls` 的阻塞 HTTP 与 `HttpClient` trait（`source/` 将来复用同一 trait） |
| 协议 | `core/src/geo.rs` | 平面几何（多边形射线法、弧长），`track.rs` 与 `collect/` 共用 |
| 上传包 | `core/src/report/` | 上报正文：`packet.rs`（45 键正文 + 31 字段签名）、`rows.rs`（逐点 `MyLocation` 行）、`series.rs`（10 秒列）、`laps.rs`（圈表）、`segments.rs`（分段表）、`json.rs`（定序 JSON 与数字格式）、`corpus.rs`（语料比对） |
| 生成 | `core/src/track.rs` | 轨迹生成（弧线腿、圈间漂移、配速波动、围栏内缩） |
| 判定 | `core/src/collect/` | 采集判定引擎：`mod.rs`（状态机）、`score.rs`（官方 `isValidPoint` 加权打分）、`sampler.rs`（10 秒列），见 `docs/32` |
| 数据 | `core/src/data/` | 纯数据语义，不碰网络、不读时钟：`school_key.rs`（归一化与 digest）、`school_roads.rs`（清单与路网几何，唯一一处 `[lon, lat]` 换轴）、`cache.rs`（键控文件缓存）、`calorie.rs`（MET / 千卡 / 体重回退）、`geocode.rs`（逆地理响应解析与缓存键）。**有意没有 `geojson` 模块**：绘图半在 Kotlin，core 只留换轴那一处 |
| 出口 | `core/src/ffi.rs` | C ABI，40 个 `campus_*`（含 14 个 `campus_data_*`、8 个 `campus_collector_*`） |
| 出口 | `core/src/jni.rs` | `feature = "jni-bridge"` 下的 35 个 `Java_com_campusrun_*` 符号 |

### 2.1 C ABI

JSON 进、JSON 出，返回值是库分配的 `*mut c_char`，调用方一律用 `campus_free` 释放。

| 函数 | 输入 | 输出 |
| --- | --- | --- |
| `campus_version()` | 无 | `"<crate 版本>+<核心源文件集 sha256 前 12 位>"`，如 `0.1.0+7f079d283a23`；常量由 `build.rs` 注入，`NativeCore.expectedCoreVersion` 与之比对 |
| `campus_free(s)` | 上面任何函数的返回值 | 无 |
| `campus_gen_track` | `{"distanceMeters","durationSeconds","startMillis","checkpoints","polygon","pathWaypoints"}` | `{"samples":[...]}`，行格式与官方 `allLocJson` 一致；不可行时返回 `{"error":...}` |
| `campus_md5` | 原始字符串 | `{"md5":"..."}` |
| `campus_encrypt` | `{"body":"...","channel":"0"}` | 信封 JSON（`d/h/k/p/t` + wrapper） |
| `campus_encrypt_debug` | 同上 | 同上，额外回会话密钥；只给 runner 的 `RustSigner` 做离线实验 |
| `campus_decrypt` | `{"r":"...", ...}` | `{"ok","plaintext","config","trace"}`；解不开也是对象，`plaintext` 为 `null` |
| `campus_decrypt_with_key` | `{"r":"...","key":"<32 hex>"}` | `{"ok","plaintext"}` |
| `campus_response_key` | `{"one","two","three","four"}` | `{"ok","key":"<32 hex>"}`，缺字段时 `key` 为 `null` |
| `campus_build_run_packet` | `{"rrid","salt5","input"}` | 上报包体与信封：`{"ok","body","envelope","objectKey","runData","locJson","stepsPerTenSec","speedPerTenSec","laps","segments","fivePointJson","signFields","originalSign","signature",…}` |
| `campus_build_api_request` | 见下条 | 只装配不发送：`{"endpoint","method","url","headers":[{"name","value"}],"headerSignPlaintext","body","plaintextBody","encrypted"}` |
| `campus_api_call` | `{"endpoint","params","vars","session","authorization","nonce","timeStamp"}` | `ApiResult` 文档 `{"endpoint","ok","status","error","message","dataJson","raw","decrypted"}`；传输失败是 `status` 0 的正常答案，不是错误对象 |
| `campus_api_call_traced` | 同 `campus_api_call` | `{"request":<装配文档>,"result":<ApiResult>}`，给要落 dump 的调用方：再装配一次会换 nonce，dump 里的请求服务端就没见过 |
| `campus_obs_put` | `{"url","headers","body"}` | `{"status","body","location","failure"}`；预签名 URL 不跟随重定向，`status` 0 表示没发出去、`failure` 给一句传输层原因，403 是答案不是错误 |
| `campus_geo_distance` | `{"from":[lat,lng],"to":[lat,lng]}` | `{"meters":<f64>,"bits":"0x…"}`，行几何累加用的就是这一跳 |
| `campus_path_sign` | `{"path","origin"?,"salt"?}` | `{"sign"}`；`origin` 缺省是网关，`salt` 缺省是 `headers::SALT5`。core 只给签名，`sign` 字段由调用方写进五点正文 |
| `campus_login` | `{"session","account","password","loginType","uuid","smsCode"}` | `{"request","result","session","sessionError"}`；`session` 只在 `error=10000` 且 `data` 带 token 与 uid 时给出，否则 `sessionError` 说明缺什么 |
| `campus_home_sid` | `{"session"}` | `{"request","result","sid"}`；`sid` 取 `data.semesterInfoModel.sid`，失败时 `null` |
| `campus_collector_*`（8 个） | 起跑 / 恢复 / 修正 / 推进 / 屏幕态 / 暂停 / 继续 / 结束 | 采集判定引擎，见 `docs/32` |
| `campus_data_school_key` | `{"name":"…"}` | `{"normalized":"…","digest":"<64 hex 或空>"}`；digest 是 `campus-nav` 清单的键 |
| `campus_data_school_catalog` | `{"manifest":"<文档>"\|null}` | `{"entries":[{"digest","label","url"}]}`，坏文档给空表 |
| `campus_data_school_roads` | `{"geojson":…,"digest","label","url"}` | `{"ok":true,"roads":[…],"rings":[…],"areas":[…],"frame":{…}}`，点序 `[lat, lng]`、GCJ-02；无可画要素时 `{"ok":false}` |
| `campus_data_address` | `{"source":"amap"\|"nominatim","response":{…}\|null}` | `{"province","city","district"}`，高德三样都有、Nominatim 只给 city |
| `campus_data_geocode_key` | `{"lat","lng"}` | `{"key":"…"}` 或 `{"key":null}`（官方门槛 `lat > 1 && lng > 1` 不过） |
| `campus_data_calorie` | `{"profileWeightKg","male","distanceMeters","durationSeconds"}` | `{"kcal":n}`；整程均配速的旧口径，live 路径用下一个 |
| `campus_data_calorie_segments` | `{"distances":[每 10 秒增量],"durationSeconds","profileWeightKg","male"}` | `{"kcal":n}`；官方 live 口径：每个整 10 秒窗口一个 MET，求和后截断一次 |
| `campus_data_weight` | `{"profileWeightKg","male"}` | `{"weightKg":n}`；画像缺省时回退 67 / 54 kg |
| `campus_data_frame_key` | `{"frame":{south,west,north,east}}` | `{"key":"…"}`；包围盒取三位小数（约 100 m）后的缓存键 |
| `campus_data_cache_read` | `{"root","policy":"slug"\|"digest","maxBytes","maxEntries","key","ttlSecs"?,"nowSecs"?}` | `{"state":"fresh"\|"stale"\|"missing","text"\|"dataBase64"}`，命中时两个值字段恰有一个非空 |
| `campus_data_cache_write` | 同上 + `"text"` 或 `"dataBase64"` | `{"ok":true}`；策略拒掉的键不写也算成功 |
| `campus_data_cache_state` | 同 `cache_read` | `{"state":…}`，不读字节 |
| `campus_data_cache_keys` | `{"root","policy","maxBytes","maxEntries"}` | `{"keys":[…]}`,已排序 |
| `campus_data_cache_delete` | 同上 + `"key"` | `{"ok":true}`，删不存在的也算成功 |

`campus_data_*` 的共同约定：JSON 进、JSON 出，`{"error":…}` 只在**输入被拒**时出现；文档能解析但没有可画要素（如一个不含道路的 GeoJSON）不是错误，回 `{"ok":false}`——「这不是一份路网」也是答案。路径由调用方给，这一层不建目录、不选根目录、不读时钟。

### 2.2 JNI

`jni-bridge` feature 打开时导出 35 个 `Java_com_campusrun_client_data_api_NativeCore_*` 符号，Kotlin 侧由 `NativeCore` 声明其中 34 个（`decryptEnvelope` 没声明：客户端一律用 `decryptEnvelopeWithKey`，密钥从信封自身取）：

```kotlin
external fun encryptEnvelope(body: String, channel: String): String
external fun decryptEnvelopeWithKey(requestJson: String): String
external fun genRunTrack(inputJson: String): String
external fun md5Hex(input: String): String
external fun sha256Hex(input: String): String
external fun buildRunPacket(requestJson: String): String   // {"rrid","salt5","input"} → 包体/信封/签名，C ABI campus_build_run_packet 同一实现
external fun apiCall(requestJson: String): String           // 整个网关：campus_api_call
external fun login(requestJson: String): String             // 登录链：campus_login
external fun obsPut(requestJson: String): String            // 预签名 PUT：campus_obs_put
external fun pathSign(requestJson: String): String          // 五点正文的 sign：campus_path_sign
external fun haversineBits(requestJson: String): String     // 钉死坐标对的 f64 bits：campus_geo_distance
external fun collectorBegin(requestJson: String): String     // 采集引擎八个入口，见 docs/32
external fun collectorRestore(requestJson: String): String
external fun collectorFix(requestJson: String): String
external fun collectorTick(requestJson: String): String
external fun collectorScreenState(requestJson: String): String
external fun collectorPause(requestJson: String): String
external fun collectorResume(requestJson: String): String
external fun collectorFinish(requestJson: String): String
external fun schoolKey(requestJson: String): String          // campus_data_school_key
external fun schoolCatalog(requestJson: String): String      // campus_data_school_catalog
external fun schoolRoads(requestJson: String): String        // campus_data_school_roads
external fun address(requestJson: String): String            // campus_data_address
external fun geocodeKey(requestJson: String): String         // campus_data_geocode_key
external fun calorie(requestJson: String): String            // campus_data_calorie
external fun calorieSegments(requestJson: String): String    // campus_data_calorie_segments
external fun weight(requestJson: String): String             // campus_data_weight
external fun frameKey(requestJson: String): String           // campus_data_frame_key
external fun cacheRead(requestJson: String): String          // campus_data_cache_read
external fun cacheWrite(requestJson: String): String         // campus_data_cache_write
external fun cacheState(requestJson: String): String         // campus_data_cache_state
external fun cacheKeys(requestJson: String): String          // campus_data_cache_keys
external fun cacheDelete(requestJson: String): String        // campus_data_cache_delete
external fun version(): String
```

客户端的全部官方协议请求都从 `apiCall`/`login`/`obsPut` 出去，`encryptEnvelope`/`decryptEnvelopeWithKey` 只留给 debug 工具（`tools/`）做对照，`buildRunPacket`/`genRunTrack` 管生成轨迹与上报包体，`md5Hex`/`sha256Hex`/`pathSign` 管签名，`collector*` 八个入口管真跑的判定层（C ABI `campus_collector_begin/restore/fix/tick/screen_state/pause/resume/finish`，与 JNI 同源，见 `docs/32-run-collector-engine.md`）。`schoolKey` 到 `cacheDelete` 十四个是 `data/` 层的薄壳（C ABI `campus_data_*`，一一对应）；其中 `geocodeKey` / `calorie` / `calorieSegments` / `weight` / `frameKey` / `cacheState` 六个**今天在 Kotlin 侧还没有调用者**——core 已导出，接线是批次 B-2a 的收尾工作，见 `docs/35`。

未开 feature 编出来的 `.so` 只有 C ABI，`System.loadLibrary` 会成功但 `NativeCore` 一调就 `UnsatisfiedLinkError`。当前入库的 `client/app/src/main/jniLibs/{arm64-v8a,armeabi-v7a,x86_64}/libcampusrun_core.so` 带 JNI 符号（`nm -D` 能看到 35 个 `Java_com_campusrun_*`，其中 8 个是 `collector*`、14 个是 `data*`），三个 ABI 的 sha256 钉在 `client/app/src/main/jniLibs/SHA256SUMS`，由 `verifyCoreChecksums` 在 `preBuild` 校验。

### 2.3 构建与分发

```bash
cd core
cargo ndk -t arm64-v8a -t armeabi-v7a -t x86_64 -o ../client/app/src/main/jniLibs build --release --features jni-bridge
# 一次出三个 ABI，直接落到 client/app/src/main/jniLibs/<abi>/libcampusrun_core.so
```

`--release` 要写在 `build` 之后：写在前面 cargo-ndk 4.1.2 会报 `unexpected argument '--release'`。单 ABI 手编也可以：

```bash
cargo build --release --target aarch64-linux-android --features jni-bridge
# 产物 core/target/aarch64-linux-android/release/libcampusrun_core.so，拷到 jniLibs/<abi>/
```

三个 ABI 各自编一次：`aarch64-linux-android`、`armv7-linux-androideabi`、`x86_64-linux-android`。`.so` 是构建必需产物，随仓库入库；`core/target/` 是编译中间件，不跟踪。同一份源码、同一个 NDK（r27c）编出的 `.so` 逐字节可复现，比对方式是重编后 `sha256sum` 与提交里记的对一遍。

## 3. `client/`：Android 宿主

Kotlin + Compose，MD3 Expressive，无广告统计推送社交。四个 tab：跑步、记录、我的、设置（老师绑定与历史记录在二级页）。

网络层不在 Kotlin 里。官方协议的装配、签名、信封、发送、解信封全在 core，Kotlin 只剩 UI 与调用编排：每个接口调用给 core 一个行名，拿回一个已经拆好的答案。阶段 3 之前客户端自带一份 `SecureHeadersInterceptor` + `CryptoBodyInterceptor` + `RustCipher` 的实现，和 core 那份已经分叉；现在客户端侧没有第二份协议代码，改协议只改 `core/`。

| 位置 | 角色 |
| --- | --- |
| `client/app/src/main/java/com/campusrun/client/data/api/NativeCore.kt` | `System.loadLibrary("campusrun_core")` + 上面 34 个 `external fun`，Kotlin 侧进 core 的唯一门；`expectedCoreVersion` 钉住 `.so` 自报的源码版本 |
| `.../data/api/CoreGateway.kt` | `SportsWorldApi` 的实现，也就是客户端的网络层：方法体只有行名（`records`、`saveRecord`…），装 `{"endpoint","params","vars","session"}` 后在 `Dispatchers.IO` 上调 `apiCall`；登录走 `login`、OBS 票据 PUT 走 `obsPut`、五点正文的签名走 `pathSign`；`GatewayFailure` 把「输入被拒」与「`status` 0」变成异常，其余交回 `ApiReply` |
| `.../data/api/SportsWorldApi.kt` | 纯 Kotlin 接口，无 retrofit 注解；入参出参都是 `String` 与 `ApiReply`，调用方拿不到任何 HTTP 库类型 |
| `.../data/api/ApiEnvelope.kt` | `ApiEnvelopes.read(ApiReply)` 把 core 的答案拆成 `BaseBean`：非 2xx 变 `ApiException("HTTP …")`，空白体变「服务器返回了空响应」，剩下照旧走 `error`/`data` |
| `.../data/api/WireLog.kt` | 日志与 `DiagnosticsStore` 落盘：端点名 + 业务码 + 耗时 + 白名单字段摘要，不落明文 |
| `.../data/run/upload/ObsUpload.kt` | 票据 PUT 交给 `api.obsPut`，自己只做 `Outcome` 到 `RunUploadGateway` 的映射（包括 403、`Location`、传输失败三种结果） |
| `.../data/location/CampusBasemap.kt`、`.../data/location/ReverseGeocoder.kt` | 瓦片与高德逆地理仍是 OkHttp：第三方 HTTP，不是官方协议，行名模型装不下，所以这一层不走 core |
| `.../data/run/track/TrackFabricator.kt` | 走 `genRunTrack`；JNI 不可用时退到 Kotlin 实现 |
| `.../ui/record/RecordGenViewModel.kt` | 记录页：地图点选路径 → 生成轨迹 → `RunUploadQueue` 上传 |
| `.../data/api/ErrorMessages.kt` | `10000/10003/10121/10137/10603/11016/401` 到可执行中文的映射，所有失败路径共用 |

阶段 3 删掉的重复实现：`ApiClientFactory`、`SecureHeadersInterceptor`（头表与 headerSign）、`CryptoBodyInterceptor`、`CampusCipher`/`RustCipher`/`NeteaseCipher`、`RequestSigner`、`ConfirmedEndpoints`、`EndpointProbe`，连同它们的单测。`retrofit2` 的依赖也一并从 `client/app/build.gradle.kts` 去掉，`okhttp` 留着给上面那一行第三方 HTTP；gson 从 `converter-gson` 的传递依赖改成显式 `2.13.1`，与去掉前的解析结果同版（正文的成员次序靠 gson 写，换版就是换字节）。

release 包不带 `libnetseckit-4.2.4.so`、`lsazln.dat`、`gt4-loading.gif`（commit `a195333`），白盒 SDK 的对照现在只剩 `tools/make-license.sh` 与 `analysis/` 下的样本，客户端的加解密只有 core 一份。

构建：

```bash
cd client
./gradlew :app:assembleDebug          # 演示模式
./build-with-sdk.sh assembleDebug -PSPORTS_WORLD_API_BASE_URL=https://run.gxapp.iydsj.com
```

## 4. `runner/`：无头 CLI

Java 21，不是 Kotlin：这台机器上只有 JDK 21，没有 kotlinc/Gradle，而 `tools/unidbg/src/SignService.java` 本来就要在同一个 JVM 里跑官方 arm64 库。包根 `runner.`，源码在 `runner/src/runner/`。

| 包 | 类 | 职责 |
| --- | --- | --- |
| （根） | `RunnerMain`、`Logging` | 子命令分派、日志 |
| `api` | `ApiClient`、`ApiException`、`Endpoints`、`HttpDump` | HTTP、请求头、端点常量、逐请求落盘 |
| `cmd` | `LoginCommand`、`FetchPointsCommand`、`GenRunCommand`、`UploadCommand`、`GetRecordCommand`、`LogoutCommand` | 六个单步 |
| `signer` | `SignerBackend`、`UnidbgSigner`、`RustSigner`、`HybridSigner` | 信封签名后端 |
| `crypto` | `TokenSigner` | md5 链 + `getSecretKey(5)` 常量 |
| `track` | `TrackGenerator`、`PointFilter`、`Fence`、`GeoPoint`、`RunBodyBuilder`、`TrackSample`、`TrackParityTest` | 轨迹、官方 `isValidPoint` 复算、围栏、正文与签名 |
| `upload` | `ObsUploader` | OBS 票据 → `PUT` |
| `device` | `DeviceProfile` | 固定设备画像（20 字段，与 unidbg 侧同一份） |
| `session` | `Session` | `runner/state/session.json` 读写 |

没有 `UploadChain`、`AesCipher` 这两个类：上传编排在 `UploadCommand`，AES 在 core 的 `campus_encrypt`/`campus_decrypt` 里。

### 4.1 签名后端

`-Drunner.signer` 选，默认 `hybrid`。

| 后端 | 机制 | 用在哪 |
| --- | --- | --- |
| `unidbg` | 进程内调 `tools/unidbg/src/SignService.java`，跑官方 `libnetseckit` + `libswsport` | 对照验证、Rust 结果有疑问时 |
| `rust` | JNA 调 `campus_encrypt_debug`，会话密钥落 `runner/logs/` | 离线解密实验 |
| `hybrid`（默认） | 请求走 Rust 信封；响应只有 `{r,s,v}` 没有密钥，用 `campus_response_key` 派生后 `campus_decrypt_with_key`，失败才回落官方库 | 日常 e2e |

### 4.2 构建顺序与子命令

```bash
./runner/run.sh build      # 先 javac tools/unidbg/src（-cp 'lib/*'），再 javac runner/src
./runner/run.sh selftest   # runner.track.TrackParityTest：点位/围栏/总分/签名字段
./runner/run.sh login | fetch-points | gen-run | upload | get-record | logout | e2e | help
```

`SignService` 必须先编，runner 编译时 classpath 里要有它。运行 classpath 固定 `runner/out;tools/unidbg/out;tools/unidbg/lib/*`，JVM 参数 `-Drepo.root=. -Drunner.root=runner`，`run.sh` 先 `cd` 到仓库根，因为 Git Bash 给出的 `/c/...` 绝对路径 JVM 解析不了。

`runner/secrets.local.properties`、`runner/state/`、`runner/logs/`、`runner/out/` 都在 `.gitignore` 里。用法细节见 [`docs/30-runner-e2e.md`](30-runner-e2e.md)。

## 5. 签名面：官方 `.so` 没被重写，但也只剩对照用

Phase D 的原决策仍然成立：`libnetseckit-4.2.4.so` 里的 14 个 native 白盒 cipher（`d/h/k/p/t` 信封、自定义 S 盒 + RSA 封装的 session key）不值得逐字节重写，它的授权锚点只是 `assets/pic_error_78219.png`。`tools/make-license.sh` 把 330 MB 原包裁成约 0.7 MB 的授权宿主 APK（保留签名块 + 那一个 PNG），SDK 打开 `ApplicationInfo.sourceDir` 时就认。

之后的进展改变的是「谁来产信封」，不是这个判断：

- commit `699aa1e` 把 channel 0 的 `{d,h,k,p,t}` 移植成 Rust，`ca3db49` 做到与官方字节一致；
- `14a93bf`/`570bb14` 解开响应侧 KDF，`campus_response_key` 取代了模拟器在响应路径上的最后一次调用；
- `7195de7` 用 `libcampusrun_core.so` 替掉 client 里的官方 SDK，`a195333` 把不再需要的 `.so` 从包里删掉。

现在官方 `.so` 的位置是：`tools/unidbg` 里的对照基准，以及 `runner` 的 `unidbg`/`hybrid` 后端。client 不再需要授权 PNG。

## 6. 跨端现状

| 宿主 | 状态 | 说明 |
| --- | --- | --- |
| Android | 已实现 | `client/` 0.4.1，`libcampusrun_core.so` 三 ABI；官方协议的 HTTP 层在 core，Kotlin 不再持有网络实现 |
| 桌面命令行 | 已实现 | `runner/`，JVM + JNA 调同一份 core |
| Wear OS 手表 | 未开始 | 无代码 |
| RTOS 手表 | 未开始 | 无代码 |
| iOS | 未开始 | 计划是调自建签名服务（协议在 core，签名走服务端同构），而非在 iOS 上加载 ELF |
| 鸿蒙 Next | 未开始 | ARM64 + ohos 跑不了 Android `.so`，路径同 iOS |

跨端能复用的是协议与轨迹（`core/` 全部），不能复用的是「在设备本地跑官方 `.so`」这一条。core 的 C ABI 本来就是为这条边界设计的：iOS/鸿蒙侧只调 `campus_*`，签名缺的那一段交给服务端。

Android 这一端已经是「core 就是网络层」的形态：`client/` 里没有第二份头表、信封或签名代码，换宿主时能带走的也只是 `core/` 与那几个 JNI 声明。

## 7. 一次 e2e 的顺序

```mermaid
sequenceDiagram
    participant CLI as runner
    participant Core as libcampusrun_core
    participant GW as run.gxapp.iydsj.com
    participant OBS as OBS
    CLI->>GW: checkGeeUse / geevalidate / login
    GW-->>CLI: token + uid（session.json）
    CLI->>GW: runModePolicy, zonelist, getGeoFenceForRun, distance/{d}
    GW-->>CLI: policy=1, 4 个 zone, 围栏周长 3305 m, 5 个点
    CLI->>Core: campus_gen_track 或 Java TrackGenerator
    Core-->>CLI: 45 键正文 + 31 字段签名 + 采样点（run.json）
    CLI->>GW: obs/temporary/url（信封）
    GW-->>CLI: 上传票据
    CLI->>OBS: PUT 信封（不跟随重定向）
    CLI->>GW: save/record（gen-run 写下的原字节，不重建）
    GW-->>CLI: error=10000, rrid
```

2026-11-18 本机实跑，`save/record` 回 `{"error":10000,"data":{"rrid":1368712352,"completed":true}}`，日志在 `runner/logs/e2e-20261118-164024/03-save-record.http.txt`（不入库，本机现场）。

2026-11-23 同一条链改走 core 再跑一遍：`checkGeeUse`（core 行）、`geevalidate`（core 行）、`login`（`campus_login`）回 `error=10000`；`obs/temporary/url`（core 行，`method:Put`）票据拿到后 `PUT` 回 200；`save/record`（core 行）回 `{"error":10000,"data":{"rrid":1373295892,"completed":true}}`。`login`/`upload`/`fetch-body`/`list-records` 会在自己的日志目录写一个 `{nn}-api-backend.txt`（`nn` 是该目录内的流水号），内容是 `api=core` 或 `api=java`。标记机制晚于上面两次运行：12:01 的 login 目录与 12:02 的 upload 目录里没有这个文件，那两次判别 core 路径看 `.http.txt` 的 `-- note --` 段——core 路的 `CoreApiClient.dumpExchange` 会把 result.message 写成 note，Java 路不写（同目录 `01-gmttime.http.txt` 无 note 段，gmttime 不在 core 路由表里，一有一无判别器成立）。`PUT` 到 OBS 现在也落 dump：`runner/src/runner/upload/ObsUploader.java` 的 `put(ticket, body, dump, slug)` 在 2xx、4xx、传输失败三条路上都写 `{nn}-obs-put.http.txt`，与网关那些行同一格式（请求行、按发送顺序排的头、两列相同的体、响应状态与响应头、`-- note --`）。2026-11-23 本机用一个本地 `HttpServer` 验过一份：`01-obs-put.http.txt`，请求行 `PUT http://127.0.0.1:56949/run_data%2Fx.json?X-Obs-Date=1`，头序 `Content-Type: text/plain` / `X-Amz-Content-SHA256` / `Authorization`，两列体都是 `{"rrid":"MA=="}`（`len=15`），响应 `status=200`，`-- body decrypted --` 写 `<none: raw text is the payload>`。下一次 e2e 的「`PUT` 回 200」就有文件级证据。头的取法是先装 `Content-Type` 再盖票据的头（同名票据值原位替换），dump 里那三行就是线上发出去的三行。

## 8. 约束（踩过的坑）

1. `.so` 必须带 `jni-bridge` 编，否则 `NativeCore` 全部 `UnsatisfiedLinkError`。
2. `SignService` 与 runner 的编译顺序不能反，`run.sh build` 已经写死。
3. `runner` 的 classpath 用分号分隔（Windows JVM），换成冒号会找不到类。
4. `save/record` 的 body 必须是 `gen-run` 写下的那一份字节。两个签名覆盖字段值，重建即破签。
5. 客户端 release 包不带官方 `.so`，`NeteaseCipher` 只在带 SDK 的 debug 包上生效，别拿 release 包的现象去判断白盒 SDK 的行为。
6. 行距与方位角一律用 `std` 的三角函数：无直接 `libm` 依赖、无 `libm::` 调用（`Cargo.lock` 里仍随 `rsa` 经 `num-traits` 传递一份，没人调它）。在与 oracle 同机的 Windows x64 构建机（Temurin 21）上实测，JVM 的 `Math.sin/cos/asin/atan2` 与 `std` 在这批坐标上逐位相同，与 fdlibm 端口（`libm` 0.2）在个别输入上差 1 ULP，一个 ULP 就够改掉 `totalDis` 的末位：`gen-run --offline --start 1733000000000 --uuid 11111111-1111-1111-1111-111111111111 --core` 曾经 Java 78.31285764684196、core 78.31285764684193。钉死这条的是 `core/src/report/rows.rs` 的 `haversine_matches_the_java_oracle_bit_for_bit`（22.474531663857494,113.41360107257938 → 22.474604142169984,113.41370359905383 必须是 `0x402a8710916b1b9f`）。别照“对齐取整次序”去改 `to_radians` 的写法：这个 JDK 的 `Math.toRadians(x)` 就是 `x * (PI/180.0)`，改成 `x/180.0*PI` 会把语料顶翻。Android 端的位级一致性 2026-11-23 在 AVD x86_64 API 36 上实测：`client/app/src/androidTest/java/com/campusrun/client/data/run/upload/CoreRunPacketParityTest.kt` 的 `artTrigAndCoreAgreeOnThePinnedHaversineBits` 对同一对坐标比 ART 的 `Math.sin/cos/asin/sqrt` 与入库 `.so` 的产出，两侧都是 `0x402a8710916b1ba1`（13.26379827911825 m），与 JVM oracle 的 `0x402a8710916b1b9f` 差 2 ULP。原因：`.so` 在 Android 上链接 bionic，ART 用的是同一份 bionic，两边同路；桌面 JVM 的实现不同。所以跨平台绝对值由 JVM oracle 的测试钉，设备上的一致性由这条 instrumentation 用例钉（它断言 ART bits == core bits，不写字面值）。aarch64 待真机：同一份源码换 target 编，但 arm64 的 bionic 是否与 x86_64 逐位同答没测，用例已在套件里，真机上跑一次就有数。

## 9. 已知不变量：core 与 Java 只在这些前置条件下等价

下面几处两侧写法不同，值之所以一样，靠的是生成器造的正文形态。改形态层（补点、拒点、分段、续跑）之前先看这一节，否则 `gen-run --core` 的双路比对会翻在末行或分段边界上。这些差异只记录，不修：修哪一侧都会让另一侧的输出对不上官方的既有字节。

- 末行 `type`：core 给“最后一个被接受行”写 6（`last_accepted_index`，`core/src/report/rows.rs:295-301`），Java 给“最后一个样本行”写 6（`index == last`，`runner/src/runner/track/RunBodyBuilder.java:505`）。等价条件：最后一个样本就是最后一个被接受的样本，形态层不在末行追加被拒行。失效：末行 `rowType == -1` 时 Java 仍写 6，core 写该行自己的派生类型。
- `type = 7`（`TYPE_TOO_FAST`）：core 的谓词多一条 `!starts_new_segment()`（`core/src/report/rows.rs:370`），Java 的没有（`RunBodyBuilder.java:497-504`）。这条差异能对冲，是因为 core 的 `measured_hops` 把段起点那一跳的 `countedSteps` 定成 0（`core/src/report/rows.rs:398-402`），Java 的 `countedSteps` 照常算（`RunBodyBuilder.java:371-387`）：同一行 core 是 `steps == 0` 但被排除，Java 是 `steps != 0` 直接不进谓词，两边都保留原类型。等价条件：正文里没有段起点。失效：出现分段时两侧的 `pathLength`、`stepsPerTenSec` 先分叉（core 少算边界那一跳），`type` 反而一致。
- 续跑行（`type = 8`）：core 的续跑分支早于配速门，所以续跑行即使这一跳计 0 也保持 8（`core/src/report/rows.rs:354-357`）；runner 生成器不造续跑行（`RunBodyBuilder.java:367` 注释写了同一件事），所以这条差异在 runner 的语料上看不出来。失效：把带未完成段的记录喂给 `campus_gen_track`，或让 `gen-run` 支持接着上一段跑。

## 10. 路由与自检

`-Drunner.api` 只有两个取值，`core`（默认）与 `java`；其它值（包括 `selftest`）会在这里被拒绝：`runner.api must be core or java, not "…"`（`runner/src/runner/api/ApiBackend.java:15-23`）。自检不是这个属性的取值，而是 `run.sh` 的子命令 `./runner/run.sh selftest`：它先 `build`，再跑 `runner.track.TrackParityTest`（Java 行写入器 vs `core/fixtures/run_report_corpus.json` 的逐字节）与 `runner.api.ApiParityTest`（两侧各自构造客户端、钉住 nonce 与时钟逐字段比对），全程不看 `-Drunner.api`，所以 selftest 通过只说明两边能互相对上，不说明命令行走的是哪条路。

`-Drunner.api=core` 的实际覆盖范围写在 `CoreApiClient.servesPath`（`runner/src/runner/api/CoreApiClient.java:82-84`）的那张表里：表里有的 path 走 core，没有的仍走 `ApiClient` 自己的实现。路由判定发生在 `ApiClient.core(path)`（`runner/src/runner/api/ApiClient.java:213-221`），用静态表先判再构造客户端，所以没编 `.so` 的机器上跑一条 Java 路的命令不会因为 `Native.load` 先炸。`-Drunner.api=java` 是 core 的 oracle；表里没有的行在 `core` 模式下也回落到 `ApiClient`，所以“路由到 core”永远是按 path 逐条成立，不是整个进程一个开关。

表里现在是十行，按用途分四组：

| 组 | path | core 行名 |
| --- | --- | --- |
| 读侧 | `records`、`get_one_record`（v70320）、`get_one_record`（v70260） | `records`、`recordDetail`、`recordDetailLegacy` |
| 上传 | `obs/temporary/url`、`runnings/save/record` | `obsTicket`、`saveRecord` |
| 登录链 | `checkGeeUse`、`geevalidate`、`login`、`logout` | `checkGeeUse`、`geevalidate`、`login`、`logout` |
| 学期 | `v77/home/page` | `homePage` |

客户端没有开关，也没有回落：能发的行全部经 `CoreGateway` 走 core，一共 22 个行加三个非行入口（登录取 `campus_login`、票据 PUT 取 `campus_obs_put`、五点签名取 `campus_path_sign`）。表里每行对应 `client/app/src/main/java/com/campusrun/client/data/api/CoreGateway.kt` 的一个方法：

| 用途 | core 行名 | 客户端调用方 |
| --- | --- | --- |
| 读侧 | `userInfo`、`homePageBaseUserInfo`、`homePage`、`semesterSummary`、`personalSemesterInfo` | `.../data/profile/ProfileRepository.kt` |
| 读侧 | `records`、`recordDetail` | `.../data/run/RemoteRunRepository.kt` |
| 跑步链 | `runModePolicy` | `.../data/run/RunPolicy.kt` |
| 跑步链 | `zonelist`、`geofence` | `.../data/location/RunFence.kt` |
| 跑步链 | `fivePoint`、`destinationRunPoints` + `campus_path_sign` | `.../data/location/CheckpointRepository.kt` |
| 上传 | `obsTicket`、`saveRecord`、`originalSign`、`gmttime` + `campus_obs_put` | `.../data/run/upload/HttpRunUploadGateway.kt`、`.../data/run/upload/ObsUpload.kt` |
| 老师 | `studentClass`、`chooseStudentClass`、`cancelStudentClass` | `.../data/teacher/RemoteTeacherRepository.kt` |
| 登录链 | `checkGeeUse`、`geevalidate`、`logout` + `campus_login` | `.../data/auth/RemoteAuthRepository.kt` |

客户端不碰的六个行：`loginNoAuth`、`preLogin`、`dataIndex`、`homePageHead`、`recordDetailLegacy`、`obsError`。两个反例是 `.../data/location/CampusBasemap.kt`（离线瓦片）与 `.../data/location/ReverseGeocoder.kt`（高德逆地理）：它们走 OkHttp，但发的是第三方 HTTP，不是网关协议，行名模型装不下，所以不进这张表。

登录链上三个特例，写在这里是因为它们都不在“一行 + 一个 body”的形状里：

1. 登录前没有 session。`ApiClient.core(path)` 在没有 session 时用 `Session.anonymous(device)`（`uid -1`、空 token、真设备块），这正是 App 登录前发的那套头，所以 `checkGeeUse`/`geevalidate` 走的是与 Java 侧同一个 `ApiClient` 实例，不需要为登录再造一条链。
2. `login` 的 body、`Basic base64(account:password)`、信封、发送与响应解析都在 core 里，一个 FFI 出口 `campus_login`（`core/src/ffi.rs`）回 `{request,result,session,sessionError}`；`session` 里的 token/uid 回落规则与 `Session::from_login_data`（`core/src/session.rs`）一致，Java 侧 `Session.fromLoginData` 是同一套读法。
3. `Authorization` 是 core 行唯一接受的额外头（`CoreApiClient.authorizationOf`），其它额外头仍然直接报错，因为其余 23 个头由 core 自己生成。

学期 `sid` 与记录列表的关系：`api/v70230/runnings/records` 的 `sid` 由 `api/v77/home/page` 的 `data.semesterInfoModel.sid` 给出，这是唯一准确来源（docs/16 §12）。`list-records --sid current` 会先调这一行（core 路径上是 `campus_home_sid`）再把拿到的整数填进列表请求；`--sid 0` 仍是“全部学期”的入口，默认值不变。

两侧签名的文本必须逐字节相同：`headerSign` 覆盖的是 `new Gson().toJson(map)`，Gson 默认 HTML-safe，`< > & = '` 会写成 unicode 转义。fastjson 不转这些字符，登录行带 `Authorization` 时 Base64 的 `=` 就会让两侧签出不同字节，所以 `ApiClient.gsonEscapeHtml`（`runner/src/runner/api/ApiClient.java`）在 fastjson 输出上补了同一张转义表，core 侧对应 `core/src/headers.rs:370` 的 `gson_escape`。

`run.sh` 不转发 `-D`，所以 `java` 那条 oracle 路要直接起 JVM：

```bash
"/c/Users/Administrator/agent-src/tools/jdk21/bin/java" \
  -cp 'runner/out;tools/unidbg/out;tools/unidbg/lib/*' \
  -Drepo.root=. -Drunner.root=runner -Drunner.api=java runner.RunnerMain login
```
