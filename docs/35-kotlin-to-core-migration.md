# Kotlin 到 core 的迁移：业务下沉，薄壳留守

日期：2026-11-24。适用范围：`core/` 与 `client/` 的职责划分；`runner/` 作为第二个消费者同步跟进。

2026-11-24 owner 钉下目标形态：**Rust core 本身是一个功能完整的核心，能够跨平台；Kotlin 只承担前端相关的部分**。本文说明这句话落到代码上是什么形状、分几批搬、每批怎么算搬完。

**范围**：搬走 core 该有的业务逻辑（缓存、路网、逆地理、实体解码、会话状态），并删掉 Kotlin 里被替换的实现。**不做**：改官方协议（端点表不加行、信封字节不动）、加新功能、动版本号。

---

## 1. 为什么要搬

此前的边界是「线上字节归 core，字段语义归 Kotlin」（`AGENTS.md` §2.6，2026-11-23）。它在当时是对的：core 只覆盖官方协议的网络层，正文怎么解、缓存怎么存都在 Kotlin。

代价是 core 离开 Kotlin 就跑不起来。要把同一套逻辑给桌面端或 iOS 用，得把 `client/app/src/test/.../data/` 下 79 个测试类覆盖的那批实现用另一种语言再写一遍，而两份实现只能靠人眼比对。

新目标把 core 的职责扩到业务逻辑本身。判断标准只有一条：**换一个前端（Compose、CLI、网页），这段代码还要不要重写**。要重写的下沉 core，不要重写的留在 Kotlin。

---

## 2. 目标分层

```mermaid
flowchart TD
  UI["Compose UI"] --> Shell["JSON 薄壳 + 平台胶水（传感器 / 位置 / 通知 / 持久化）"]
  Shell -->|"C ABI / JNI"| Core["campusrun-core"]
  Core --> Api["api/ 官方协议：端点表、公共头、签名、信封、发送、三分支"]
  Core --> Source["source/ 第三方 HTTP：OSM、高德、Nominatim、jsDelivr"]
  Core --> Data["data/ 数据语义：缓存、路网实体、归一化、卡路里、GeoJSON"]
  Core --> Collect["collect/ 判定引擎（已有）"]
  Core --> Session["session/ 会话状态机（待建）"]
```

| 层 | 放什么 | 硬约束 |
| --- | --- | --- |
| `api/` | 29 行端点表（路径/方法/`@ApiCrypto` 四标志）、23 个公共头、`tokenSign`、`headerSign`、包体信封、发送、响应三分支（`{r,s,v}` 白盒 / Base64 JSON / 明文）、轨迹生成与上传包体（`core/src/report/`） | 线上字节的唯一真相 |
| `source/` | OSM / Overpass、高德与 Nominatim 逆地理、jsDelivr 清单与几何 | 无信封、无签名，**不进端点表**；走 `HttpClient` trait（`core/src/http.rs`），测试里换 mock |
| `data/` | 缓存、路网实体、校名归一化与 digest、卡路里、GeoJSON 几何与唯一一处轴序转换 | 不碰网络，不认识 Kotlin 类型 |
| `collect/` | 判定引擎（`core/src/collect/`，见 `docs/32`） | 只有一份实现，不迁 |
| `session/` | 起跑 → 取点 → 判定 → 结束 → 上传的状态流转 | 待建；状态在 core 内 |

Kotlin 剩三样，都不含业务判断：

- **Compose UI**：页面、导航、主题。
- **平台胶水**：传感器、定位、通知、`SharedPreferences` 这类 Android 专有物。
- **JSON 薄壳**：把 core 交回的正文塞进 Gson 模型。core 算出的 `dataJson` 客户端不读。

**端点表不加行。** 行名模型假定「路径 + 方法 + `@ApiCrypto` + `{d,h,k,p,t}`」全套存在，第三方请求一样都没有。第三方进 core 走 `source/` 自己的 HTTP 路径，不借用行名，也不复用信封。

---

## 3. 批次

顺序不能乱：B-1 不立契约，之后每批都要手工重编三个 `.so` 靠人核对；`data/` 不先下沉， `source/` 搬过去的数据没有地方放。

### 3.1 B-1 产物契约

`.so` 是手工 `cargo ndk` 编好入库的，gradle 没有编译它的 task。契约落在三处：

- `client/app/src/main/jniLibs/SHA256SUMS`：每个 ABI 的 `libcampusrun_core.so` 一条 sha256。
- `client/app/build.gradle.kts` 的 `verifyCoreChecksums`：缺文件、多文件、哈希不符都让 `preBuild` 失败，不等到运行时 `UnsatisfiedLinkError`。
- `NativeCore.expectedCoreVersion`（形如 `0.1.0+7f079d283a23`）：钉住「这份 `.so` 是哪套源码编的」，`assertCoreVersion()` 在启动时比对。

重编 `.so` 后两个钉子都要改：`SHA256SUMS` 重写，`expectedCoreVersion` 换成新哈希。这是唯一一批不改行为、只改「能不能验证」的活，所以排第一。

### 3.2 B-2a `data/` 层

搬缓存（`KeyedFileCache`）、路网实体（清单查表、几何解析）、校名归一化与 digest、逆地理响应解析与缓存键、卡路里（MET / 千卡 / 体重回退）。

**实际搬了什么**（2026-11-24，`4c12fc8`）：`core/src/data/` 六个文件——`mod.rs`、`school_key.rs`、`school_roads.rs`、`cache.rs`、`calorie.rs`、`geocode.rs`，导出 14 个 `campus_data_*`。Kotlin 侧 `SchoolKey` / `SchoolRoadsCatalog` / `SchoolRoadsParser` / `KeyedFileCache` / `AddressText` 改成薄壳，四个 JVM 测试类删除。

**没搬的一项，以及为什么**：

- **`CalorieMath` 不需要接线——生产路径已经不走它**。2026-11-24 复核：`RunReportBuilder.build` 先走 `CoreRunPacket.build`，而 core 的 `report/packet.rs` 有自己的 `calorie_of`（同一套 MET 分段求和），所以上传包的千卡在 core 内算完。`CalorieMath` 的唯一调用者是 `buildInKotlin`（`RunReportBuilder.kt:420`，在 `:373` 开始的函数体内），也就是 **corpus 对照测试的 oracle**。把它改成调 core 会让 oracle 与 core 同源，`RunReportCorpusParityTest` 与 `CoreRunPacketParityTest` 就失去意义——两边都错也会一起绿。**结论：保持纯 Kotlin，这正是它现在的作用。** 删掉它的时机是 B-5（`buildInKotlin` 整体退场），不是现在。
- **`RunZoneCache`（315 行）留在 Kotlin，理由是它的模型不在 `data/` 层**。它与 `KeyedFileCache` 的形状不同（一账号一文件、内容是一个列表、淘汰规则是「替换同校区 + 只留 N 条」），见 `.agents/memory/rejected-merge-runzonecache.md`；但更关键的是 `CachedRunZone` 挂着 `RunZoneData`，后者牵动 `CampusZone` / `RunCheckpoint` / `RunPolicy` / `RunFence` / `GeoPoint` / `GeoMath` 一整条跑区业务链。搬缓存等于先把跑区模型整体下沉，那是 B-4（`session/` 状态机）的规模，不是 `data/` 层的收尾。**判据**：`data/` 层只收「换一个前端也不用重写、且不依赖跑区模型」的纯语义；`RunZoneCache` 的存取规则依赖跑区模型，所以跟着 B-4 走。

**有意不搬的一项**：`GeoJsonFeatures`（`data/map/GeoJsonFeatures.kt`，124 行）。它构造 MapLibre 的 feature spec，是地图的绘图半，core 没有绘图消费者。core 只要那一处 `[lon, lat]` → 纬度在前的换轴，已经落在 `school_roads::point_of`（`core/src/data/mod.rs:21` 写明了这条理由）。

**归一化规则是契约**（见 `AGENTS.md` §2.4）：Rust 版的输出必须与 Kotlin 版逐字节相同，否则清单里所有 digest 一起失效。

### 3.3 B-2b `source/` 层

OSM 底图与 Overpass、高德与 Nominatim 逆地理、jsDelivr 清单与几何。三个超时预算原样搬： Overpass 90 s / CDN 45 s / 逆地理 4 s，理由见 `.agents/memory/rejected-merge-all-okhttp-timeouts.md`。搬完后 Kotlin 的 `ThirdPartyHttp.kt` 与三处调用点删除。

**已完成**（2026-11-24）。`core/src/source/` 四个文件（`mod.rs`、`geocode.rs`、`overpass.rs`、`cdn.rs`），26 个 `#[test]`；`campus_source_*` 四个 C ABI 与四个 JNI 导出。`ThirdPartyHttp.kt` 已删，`client/app/src/main` 里 `import okhttp3` 归零。

**一个原则：core 只发单个请求，编排留在 Kotlin。** 三个理由，每个都是「一次 FFI 调用装不下」：

- **回退顺序**（高德 → Nominatim）是界面要报的东西（哪个来源答的），放在调用方才能让屏幕说清楚；
- **共享截止时间**要一个时钟。拆成两次 FFI 调用、各自只看自己那个窗口，预算会静默地翻倍——慢的高德加慢的 Nominatim 会拖住上传 8 s，而 4 s 这个数字就是为了阻止这个；
- **Nominatim 的每秒一次限速**是进程级状态（上次什么时候问的），一个每上传调一次的函数存不住，放 `static` 又会让同一进程里两个调用方共享一个它们没约定的闸门。

所以 `campus_source_amap` 与 `campus_source_nominatim` 是两个独立导出，`ReverseGeocoder` 保留 `withTimeoutOrNull` 的共享截止时间与 `RequestSlot` 的每秒一次闸门。测试已验证这条：`ReverseGeocoderTest` 六个用例（含“两个都挂住也只花一个预算”）不改一行仍然全绿。

**一个实测结论**：core 的 `rustls` 用内置的 `webpki-roots`，不读系统证书库（OkHttp 读）。三个真实端点在桌面与模拟器上都通：模拟器上 `SourceBridgeTest` 五个用例全过，证明四个 JNI 符号在入库的 arm64 `.so` 里存在、签名对得上、返回值形状正确。企业代理或自定义 CA 的网络会失败，那是这条路线的已知局限。

### 3.4 B-3 `EntityCodec` 的 Rust 版

响应正文到实体的解码收进 core。这一步顺带解决 `CoreGateway` 手写镜像 `session.rs` 的 `CoreDevice` / `CoreSession`（`AGENTS.md` §2.6 挡路点 5）：解码归 core 之后，那份靠 JSON 形状维持的镜像就没有存在理由。

### 3.5 B-4 `RunSession` 状态机

起跑 → 取点 → 判定 → 结束 → 上传的状态流转进 core。判定引擎已经在里面（`docs/32`），这一步把它上面的状态管理也搬进去，Kotlin 不再持十秒窗口与下一打卡点。

**部分完成**（2026-11-24）：`core/src/session/checkpoints.rs`，14 个 `#[test]` + 10 个 C ABI 层测试。

搬过去的是**打卡点判定与「下一个是谁」**，验收里「Kotlin 不再算判定窗口与下一打卡点」那半。25 m 闭区间、顺序跑一次只认第一个未过的点、随机跑认任意半径内的点、已过点不再变回未过——四条规则现在是 core 的，Kotlin 的 `CheckpointTracker` 只剩持有点列表并通过 `CheckpointRules` 问 core。

**「下一打卡点」原来有两份。** `CheckpointTracker.nextCheckpoint()` 和 `RunSessionState.nextCheckpoint`（持久化快照）各写了一遍「顺序取第一个未过 / 随机取最近未过」，一个 `<=` 写错就是屏幕和落盘记录不一致。现在两处都走 `CheckpointRules.default`。

**没有搬的：`RunSessionController` 本身**（900 行）。它的每一步都绑着 core 不打算拥有的东西——定位订阅、前台服务、落盘会话文档、上传队列。判定窗口（`collect/sampler.rs`）、收点打分（`collect/score.rs`）、打卡进度现在都在 core，控制器调它们。把控制器整体搬进去意味着 core 要开始管 Android 的生命周期，那不是「跨平台核心」的目标形态。

**JVM 测试怎么活下来的**：`CheckpointRules` 是可注入的（`default` 是个 `var`，与 `RunCollectorEngine` 同构），测试在 `@Before` 里装 `ScriptedCheckpointRules`。规则本身的断言在 `cargo test`，JVM 侧测的是持有者。

### 3.6 B-5 Kotlin 删重复实现

`RunReportBuilder.buildInKotlin` 降为 test-only 或直接删除，生产回落路径消失；`.so` 装不上就拒绝上传，与 `collect/` 现有处理一致。工程量的重点不在移文件，而在改那批经 `build()` 走 `buildInKotlin` 的 JVM 测试——它们在回落删掉的当天会全红。

**已完成**（2026-11-24）：

- **删除**：`buildInKotlin` 及其依赖闭包（rowsOf、envelope、signFields、bodyOf、calorieOf、segmentsOf、lapsOf、tenSecondRowsOf、countedStepsMeters、全部数学辅助）从 `src/main` 整体退场；`CalorieMath.kt` 整文件删除（它是 oracle 的发动机，oracle 没了它就没有调用者）。`RunReportBuilder.kt` 从 1294 行减到 225 行：三个数据类 + `build()` 薄壳 + `signMaterial` / `signMaterialDigest`（诊断行）。
- **`build()` 返回 `RunReport?`**：core 加载失败、10 秒两列投影不成窗口、core 拒绝输入，都返回 `null`。`RunUploadRepository` 把 `null` 变成 `UploadResult.Failed("上报引擎不可用，成绩无法生成")`，一行 trace `build ok=false reason=core-unavailable`，不发任何网络请求。与 `collect/` 的「引擎不可用就不起跑」同一条规则。
- **JVM 测试改走真 core**：`client/app/build.gradle.kts` 给测试 JVM 的 `java.library.path` 塞 `core/target/debug/campusrun_core.dll`（Windows GNU 工具链，`cargo build` 产物；探针验证过 `NativeCore.version()` 返回与入库 `.so` 相同的 `0.1.0+277ba5d324f2`）。`CoreRunPacket` 的 `available` 探针照常工作，没有第二实现。797 个 JVM 测试跑的就是手机上那一份 Rust。
- **`CoreRunPacket.windowsOf` 修了一个真缺陷**：`id = 0`（没排号的存档行）以前被原样写进 `windows`，core 对 `Some(0)` 写 0、只对缺键补行号——与旧 Kotlin 链「`id > 0` 才用」的规则不一致。现在 `id <= 0` 省略键，由 core 补行号。
- **测试的去向**：直接调数学辅助的用例（rowPace、storedSpeed、totalAscent、legacy calorie 的分支值）删除——公式钉在 `cargo test`（`core/src/report/`、`core/src/data/calorie.rs`）；走包体的契约用例改经 `build()`（补 `!!`）继续钉字节；oracle 双路对测（`CoreRunPacketParityTest`）改写成设备侧 core 一致性用例（幂等、31 字段签名序、空序列、ART 位级）；新增 `RunReportCaloriePacketTest`（JVM 接线：签名与正文同值）与 RepositoryTest 的 core-unavailable 用例。`RunReportBuilderTest` 的 gzip 字节金标删除（deflate 每 runtime 不同，明文金标保留）。
- **验收**：`buildInKotlin` 不在 `src/main`；JVM 全量 797 passed / 0 failed / 2 skipped；`cargo test` 383 + 8 + 2（2 个已知 MinGW 2-ULP 环境差异不变）；runner `javac` 干净；模拟器上 app 启动正常、`CoreRunPacketParityTest` 3/3 过、`CoreRunPacketRequestTest`（JVM 语料往返）全绿。

当初量出的「136 处编译错误」最终没有发生成灾：`!!` 是机械补的，真正花时间的是 6 处 fixture 的两列 10 秒行等长性（core 的窗口模型要求两列成对，旧链各自算）与 `id=0` 投影规则的修正——这两个都是「测试输入形状 vs 生产采样器契约」的差异，不是行为回归。

---

## 4. 验收标准

每批都适用的四条：

1. **线上字节不变**：用 core 语料（`core/fixtures/`）+ `gen_corpus` 逐字节比对包体与签名，在 `cargo test` 里跑。
2. **断言在 `cargo test`**：`data/`、`source/` 只依赖纯函数与 `HttpClient` trait，mock 一行就能断言请求形状与输出。
3. **Kotlin 薄壳不加 JVM 测试**：JSON 形状靠 androidTest 与联调验证。
4. **删干净**：被替换的 Kotlin 实现与它专属的测试同一批删除，不留并存版本。

逐批的判据：

| 批次 | 算搬完的判据 |
| --- | --- |
| B-1 | `jniLibs/SHA256SUMS` 覆盖每个 ABI，`verifyCoreChecksums` 在哈希不符时让构建失败，`expectedCoreVersion` 与 `.so` 自报版本一致 |
| B-2a | 同一 fixture 下，core 的缓存键、路网几何、digest、卡路里输出与 Kotlin 旧实现逐字段相等；随后 Kotlin 实现与对应 JVM 测试删除 |
| B-2b | 三处请求由 core 发出，超时仍是 90 / 45 / 4 s；网络错、非 200、正文坏掉的失败路径与今天一致；`ThirdPartyHttp.kt` 删除。**已完成**：26 个 `#[test]` + 设备上五个 `SourceBridgeTest` 用例 |
| B-3 | 正文在 core 内解码；`CoreDevice` / `CoreSession` 镜像删除；runner 复用同一解码，10 行路由复查通过。**已完成**：`core/src/entity.rs` 的容器形状判定 + `campus_session_document`；runner 的 `ListRecordsCommand` 走 `campus_entity_decode`；10 行路由逐个核对过行名 |
| B-4 | 状态转换有测试；Kotlin 不再计算判定窗口与下一打卡点。**部分完成**：打卡点判定与「下一个是谁」已进 `core/src/session/checkpoints.rs`（14 个 `#[test]`）；判定窗口早在 `collect/sampler.rs`；`RunSessionController` 的平台耦合部分不搬，理由见 §3.5 |
| B-5 | **已完成**：`buildInKotlin` 不在 `src/main`；经 `build()` 的测试改走桌面 DLL 打真 core 或清零；`RunReportBuilder.kt` 225 行薄壳 |

---

## 5. 当前进度

2026-11-24 检查时的状态：

- **B-1 已完成**（`860a6cd`）：三个 ABI 的 `.so` 在 `jniLibs/SHA256SUMS` 里有条目（`sha256sum -c` 全部 OK）， `verifyCoreChecksums` 已挂到 `preBuild`，`NativeCore.expectedCoreVersion` 为 `0.1.0+7f079d283a23`。
- **B-2a 已完成**（`4c12fc8` + 2026-11-24 收尾）：`core/src/data/` 六个文件、约 2005 行、51 个 `#[test]`；14 个 `campus_data_*` 导出；Kotlin 侧五个类改成薄壳。收尾补了 `FileCampusBasemapCache.keyFor` → `campus_data_frame_key`（见 §3.2）。
- **五个导出零调用者，且都有理由**：`geocodeKey` / `calorie` / `calorieSegments` / `weight` / `cacheState`。前四个的 Kotlin 消费者不存在或不该存在（`calorie*` / `weight` 见 §3.2 的 oracle 论证），`cacheState` 见下一条。
- **`cacheState` 不能直接接**：core 的 `Freshness` 按**文件 mtime** 判新旧，Kotlin 的「空答案一周后重试」读的是**文档内的 `fetchedAt` 字段**（`RemoteCampusBasemapRepository.kt:45`）。两者不等价，硬接会让「OSM 这个校区确实没有路」的缓存提前或延后失效。要接先统一时间源。
- **B-2b 已完成**（`5b069f4`）：`core/src/source/` 四个文件、26 个 `#[test]`、四个 `campus_source_*` 导出；`ThirdPartyHttp.kt` 删除。
- **B-3 已完成**（2026-11-24）：`core/src/entity.rs` 的容器形状判定（13 个 `#[test]`）与 `campus_session_document`（10 个 C ABI 层测试）；`CoreDevice` / `CoreSession` 镜像删除；runner 的 `ListRecordsCommand` 改走 `campus_entity_decode`。
- **B-4 部分完成**（2026-11-24）：`core/src/session/checkpoints.rs`（14 个 `#[test]` + 10 个 C ABI 层测试）；`CheckpointTracker` 与 `RunSessionState` 都不再自己算「下一个打卡点」。
- **B-5 已完成**（2026-11-24）：`buildInKotlin` 退出 `src/main`，`build()` 无回落，core 不可用即拒绝上传；JVM 测试走桌面 DLL 打真 core。详见 §3.6。
- **重编 `.so` 必须带 `--features jni-bridge`**：漏了就没有任何 JNI 符号，装上去启动即 `UnsatisfiedLinkError`。2026-11-24 踩过一次，见 `AGENTS.md` §3.3。

### 5.1 一个已修的跨平台缺陷（2026-11-24）

`core/build.rs` 原先对 `core/src/**/*.rs` 的**磁盘原始字节**做 sha256，于是 `CORE_VERSION` 取决于 checkout 的行尾：`core.autocrlf=true`（Windows）是 CRLF，`false` 是 LF，同一份提交算出两个哈希。后果是 **Windows 上编出的 `.so` 自报的版本与 `expectedCoreVersion` 不符，`assertCoreVersion()` 启动即崩**——而 `docs/28` §2.3 恰恰说「同一份源码、同一个 NDK 编出的 `.so` 逐字节可复现」。

修法：`build.rs` 先把 CRLF 归一成 LF 再进哈希（`normalize_line_endings`）。对入库的三份 `.so` 是空操作（它们本来就是按 LF 算的 `7f079d283a23`），所以**不需要重编 `.so`**；它只让「在 Windows 上重编」不再产出一个自报错版本的库。

验证：本机（`demoliisher`，`core.autocrlf=true`）重编 `x86_64`，`.so` 内的版本串是 `0.1.0+7f079d283a23`，与钉死的值一致。

验证基线（2026-11-24，B-2b 之后）：

- `testDebugUnitTest`：**818 项 / 88 类 / 0 失败 / 2 跳过**，与 B-2b 之前逐项相同（这次没动 JVM 测试）。
- `cargo test`：**333 通过 / 2 失败**（B-2b 新增 26 个 `source::` 用例）。两个失败仍是 `report::rows` 与 `ffi::transport_tests` 的 haversine 位级用例，原因是本机用 `stable-x86_64-pc-windows-gnu`（MinGW libm 与 MSVC CRT 的三角函数差 2 ULP），不是代码缺陷；那两个用例的判据本来就是「与 JVM oracle 逐位相同」，只在 MSVC 目标上成立。另有 8 + 2 个集成测试（`tests/api_pipeline.rs`、`tests/collector_corpus.rs`）。
- `assembleDebug`：通过（`verifyCoreChecksums` 对三个 ABI 的新 sha256 全部匹配）。
- **模拟器实测**（`campusrun_test`，Pixel 7 / API 36 / arm64）：`SourceBridgeTest` 五个用例全过；Live 模式启动后 `logcat` 无 `UnsatisfiedLinkError`、无 `assertCoreVersion` 失败、无崩溃，跑步页正常渲染校区与打卡点。

> 环境：`demoliisher` 的机器原先没有 cargo。2026-11-24 装到 `D:\Program Files\rust`（`RUSTUP_HOME` / `CARGO_HOME` 同处），MSVC 工具链因缺 `lib/x64`（VS 18 未装 CRT 库）不可用，改用 `stable-x86_64-pc-windows-gnu` + `D:\Program Files\mingw64` 的 gcc 15.2；NDK r27c 装在 SDK 下，`cargo-ndk` 3.5.4 用 GNU 工具链编。

> 环境：`demoliisher` 的机器原先没有 cargo。2026-11-24 装到 `D:\Program Files\rust`（`RUSTUP_HOME` / `CARGO_HOME` 同处），MSVC 工具链因缺 `lib/x64`（VS 18 未装 CRT 库）不可用，改用 `stable-x86_64-pc-windows-gnu` + `D:\Program Files\mingw64` 的 gcc 15.2；NDK r27c 装在 SDK 下，`cargo-ndk` 3.5.4 用 GNU 工具链编。

进度会过期，**以代码和 `git log` 为准**，本文只记批次定义与验收判据。

---

## 6. 不做的事

- 不改官方协议：端点表仍是 29 行，信封、签名、包体字节不变。
- 不加新功能。迁移期间遇到「顺手加个功能」的诱惑，先记下来，搬完再说。
- 不动版本号（`client/app/build.gradle.kts` 归 owner）。
- 不把第三方数据塞进端点表——需要的话说明模型读错了。
- 不为了跨平台提前抽 trait。等 B-4 之后真有第二个前端再抽。

## 7. 已知风险

- **工具链按机器不同**（`.agents/memory/cargo-toolchain-is-installed.md`）：两台机器都能 `cargo test`，但 `demoliisher` 只能用 GNU 目标，而 GNU 目标上那两个 haversine 位级用例必然失败。**报 `cargo test` 结论时必须写明哪台机器、哪个目标**，否则「2 个失败」会被下一个人读成回归。
- **`.so` 手工入库 + 三个 ABI**：每批都要重编三份，漏一个就是设备上的 `UnsatisfiedLinkError`。 B-1 的校验任务就是为这个准备的，别绕过它。
- **`jni` feature 渗漏**：`data/` 与 `source/` 的公共 API 不能出现 `jni` 类型，否则跨平台目标在第一步就断了。
- **语料相对路径**（`File("core/fixtures/run_report_corpus.json")`）在 B-1 之后仍然存在，真正拆仓库时才断。
- **runner 是第二个消费者**：它只把 10 行路由给 core，其余走自己的 `ApiClient`。 B-3 之后要复查它是否还在解一份独立的实体。
- **第三方 HTTPS 的根证书由 core 自带**（`rustls` + `webpki-roots`），不读系统证书库。主流 CA 都在里面，但**企业代理或用户自定义的 CA 会失败**（OkHttp 不会）。遇到那种网络要给 core 加一个可注入的根证书集，而不是开一条快捷方式跳过校验。
