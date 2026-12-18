---
name: core-abi-surface
description: core 的 JNI 面、客户端的消费方式、登录链三特例、位级一致性事实
updated: 2026-12-12
---

# core 的对外面（JNI / 路由）

> 对外面只有一条：Android JNI。`yaw-world-core/protocol/src/jni.rs` 是 JNI 门，`yaw-world-core/protocol/src/ffi/` 是它下面的 JSON 辅助层（一函数对一 Kotlin 入口；`mod.rs` 是 Kotlin↔Rust 对照表，子模块 `protocol`/`run`/`data`/`source`/`session` 镜像 crate 内部分层），两者只在 `jni-bridge` feature 下编译。曾经面向验证 CLI 与桌面工具的 48 个 `campus_*` C ABI 导出已随 CLI 退役删除（2026-11-29），需要时从 git 历史找回。轨迹生成器不经过这道门：它有自己的 `libsimulator.so` 与 Kotlin 入口 `NativeSimulator`，见 [[core-artifact-contract]]。

## JNI 面

45 个 `Java_gh_shizkmoon_yawworld_data_api_Native*_*` 符号，拆在六个 Kotlin object（2026-12-14 起，object 名直接编进 JNI 符号，调用点可见归属；全部声明在 `NativeCore.kt` 一个文件里），Kotlin 声明 45 个 `external fun`，一一对应（2026-12-12 实测；此后两侧是否一致由 ywa 构建期的契约核对保证，见 [[core-artifact-contract]]）。同日两次演进：六 object 拆分与逆地理三导出退役（34→31），再并入 core 的 run 侧门（modCovers/runVerdict/savedRunPacket + credited/forms 族 13 导出，31→44），其后 `NativeSession` 增 `submitChain`（44→45）：

| object | 入口 | 层 |
| --- | --- | --- |
| `NativeProtocol`（10） | `apiCall`/`login`/`pathSign`/`buildRunPacket`/`savedRunPacket`/`obsPut`/`obsRunRead`/`obsPutTicketBody`/`obsReadTicketBody`/`obsTicketParse` | 官方协议 + 报文构建 |
| `NativeRun`（8） | `begin`/`restore`/`fix`/`tick`/`screenState`/`pause`/`resume`/`finish`（旧 `NativeCore.collector*`，前缀由 object 名承担） | 跑步判定引擎 |
| `NativeData`（14） | `schoolKey`/`schoolRoads`/`calorie`/`weight`/`cache*`（4）+ `historyTable`/`creditedToday`/`recordDetailForm`/`historyForm`/`semesterCard`/`runVerdict` | 纯数据语义 + 展示成表/判定 |
| `NativeSource`（1） | `geojson`（旧 `NativeCore.source*`；`amap`/`nominatim` 随逆地理退役） | 第三方 HTTP |
| `NativeSession`（10） | `sessionDocument`/`checkpoints`/`fivePoint`/`runPolicy`/`geoFencesJson`/`schoolMod*`（3）/`modCovers`/`submitChain` | 会话、校 mod 与跑步形状的文档 |
| `NativeCore`（2） | `version`/`setHttpProxy` | 版本串与进程级传输配置 |

Rust 侧符号分组见 `jni.rs` 模块头，JSON 门面 ↔ Kotlin 对照表见 `src/ffi/mod.rs`。上传 `address` 自 2026-12-14 起随快照走 school mod 的 `meta.address.city`（[[third-party-http]]），运行时逆地理整体退役；报文构包经 `SavedRunPackets` 门（`savedRunPacket`）在 core 完成。JNI 符号名把 Kotlin 包名与 object 名钉进 ABI：改包名或 object 名不产生编译错误，ywa 打包前的契约核对（[[core-artifact-contract]]）把这类不一致拦在构建期并列出对不上的符号。

## 客户端是 core 唯一的消费者

曾经的 e2e 验证 CLI（原名 runner）已于 2026-11-28 整体退役；Java 协议实现此前已随其 Rust 化删除。现在 core 的消费方只有客户端 JNI 一条。

## 客户端行名映射（22 行 + 3 个非行入口）

客户端没有开关没有回落：能发的行全部经 `CoreGateway` 走 core。调用方分布：读侧 `userInfo/homePageBaseUserInfo/homePage/semesterSummary/personalSemesterInfo`（Profile）、`records/recordDetail`（RunHistoryRepository）；跑步链 `runModePolicy`（RunPolicy）、`zonelist/geofence`（RunFence）、`fivePoint`/`destinationRunPoints` + `pathSign`（CheckpointRepository）；上传 `obsTicket/saveRecord/originalSign/gmttime` + `obsPut`；老师 `studentClass/chooseStudentClass/cancelStudentClass`；登录链 `checkGeeUse/geevalidate/logout` + `login`。客户端不碰的 6 行：`loginNoAuth/preLogin/dataIndex/homePageHead/recordDetailLegacy/obsError`。

## 登录链三特例

1. **登录前没有 session**：两端的网关都用 `Session::anonymous`（uid -1、空 token、真设备块）——与 App 登录前发的那套头一致，不需要为登录再造一条链。
2. **`login` 一个出口**回 `{request, result, session, sessionError}`；`session` 只在 `error=10000` 且 data 带 token 与 uid 时给出。
3. **`Authorization` 是 core 行唯一接受的额外头**；其余额外头直接报错——23 个头由 core 自己生成。

## sid 与字节对齐

`runnings/records` 的 `sid` 唯一准确来源是 `home/page` 的 `data.semesterInfoModel.sid`（[[api-endpoint-contracts]]）。`headerSign` 覆盖的签名文本两侧必须逐字节相同：Gson 默认 HTML-safe（`< > & = '` 写 unicode 转义），fastjson 不转——core 侧 `yaw-world-core/protocol/src/api/headers.rs` 的 `gson_escape` 是这张表的唯一实现，两端共享。

## 位级一致性事实（改形态层前必读）

- 行距与方位角一律用 `std` 的三角函数（无直接 libm 依赖）。
- `Math.toRadians(x)` 在该 JDK 与 `x * (PI/180)` 逐位相同；**不要**写成 `x / 180.0 * PI`（可能差 1 ULP，一个 ULP 就够改掉 `totalDis` 末位）。桌面侧的位级钉子（rows.rs 与 ffi.rs 的两条 haversine 用例）已于 2026-11-27 删除：判据「与 JVM oracle 逐位相同」只在 MSVC 目标成立，GNU 目标差 2 ULP 是环境差异，两条在 demoliisher 的机器上无法通过。语料对拍（run_report_corpus / collector_corpus 两个 fixture）已于 2026-11-28 整体删除，改由数据可视化复检承担对人类可读的合法性检查。
- 设备端钉子（`CoreRunPacketParityTest` 的 haversineBits 用例：ART bits == core bits）已随 `NativeCore.haversineBits` 入口退役删除（2026-11-29）——该入口只有这一个消费者。ART/bionic 与桌面 JVM 差 2 ULP 的事实不变，aarch64 真机从未验过；当前没有任何位级对拍测试，位级正确性由 `collect/` 与 `api/report/` 的单测 + 数据可视化复检共同覆盖。
- **等价性对照表已退役**（2026-11-27 起 Java 侧的唯一轨迹/建包参考实现已删，线上的轨迹与包体只有 core 一份实现）：曾经的三个前置条件（末行 type=6、type=7 谓词、续跑行）是 Rust 移植时与 Java 参考实现的对拍记录，现在只是历史记录；几何与判定规则本身以 `collect/`、`api/report/` 的测试为准。

## 跨端路线

能复用的是协议与轨迹（core 全部）；不能复用的是「在设备本地跑官方 `.so`」。iOS / 鸿蒙 Next 的计划是**调自建签名服务**（协议在 core，签名走服务端同构），不是在 iOS 上加载 ELF——鸿蒙 ARM64 + ohos 跑不了 Android `.so`。
