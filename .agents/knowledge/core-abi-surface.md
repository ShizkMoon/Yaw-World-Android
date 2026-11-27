---
name: core-abi-surface
description: core 的 C ABI 目录要点、JNI 面、runner 与客户端的消费方式、登录链三特例、位级一致性事实
updated: 2026-11-27
---

# core 的对外面（C ABI / JNI / 路由）

> 完整 ABI 表以 `core/src/ffi.rs` 为准；本篇记的是**约定与易错点**。JSON 进、JSON 出，返回值是库分配的 `*mut c_char`，调用方一律 `campus_free` 释放。

## C ABI 共同约定

- `campus_version()` 返回 `<crate 版本>+<src/**/*.rs 合并 sha256 前 12 位>`（[[core-artifact-contract]]）。
- **传输失败是正常答案不是错误**：`campus_api_call` 的结果里 `status=0` 表示没发出去/传输层失败，`failure` 字段给原因；`campus_obs_put` 的 `403` 是答案（预签名 URL 不跟随重定向）。
- `campus_data_*` 系列（14 个）：`{"ok":false}` 不是错误（无可画要素/无条目），不建目录、不读时钟。
- `campus_api_call_traced`：给要落 dump 的调用方——再装配一次会换 nonce，dump 里的请求服务端就没见过。
- `campus_encrypt_debug`：额外回会话密钥，只给离线实验用。
- `campus_build_run_packet` 走包体。**客户端 JNI 的 `genRunTrack` 走 `track::generate_json`（TrackFix 形状）**——2026-11-27 起 runner 也走 `generate_json`；此前 Java runner 经已删除的 `campus_gen_track` 拿 legacy 行再用 TrackFix 的键名去读（`lat/lng/t`），读出来全是 `-1/0`，那个包是坏的。`campus_gen_track` 与整条 legacy 链路（`track::generate` / `TrackSample` / `legacy_json` / `format_time`）已于 2026-11-27 删除：全仓无调用方（全部走 `generate_json`），C ABI 不留兼容出口，未来跨平台消费方需要时从 git 历史找回。

## JNI 面

35 个 `Java_com_campusrun_client_data_api_NativeCore_*` 符号，Kotlin 声明 34 个 `external fun`——`decryptEnvelope` 不声明，一律用 `decryptEnvelopeWithKey`。JNI 符号名把 Kotlin 包名钉进 ABI：改包名不编译失败，只在第一次调用时 `UnsatisfiedLinkError`。

## runner 与客户端都在 core 上（2026-11-27 起）

runner 是 **core 自己的 bin**（`core/src/bin/runner/`，编排逻辑在库的 `core/src/runnercmd/`）：Java 协议实现已整体删除，连 JNA 网关层也没有——命令直接调 core 的 API 层，与客户端 JNI 共用同一批函数（`api::prepare`/`api_call_prepared`/`login`/`build_report`/`track::generate_json`）。自检 `runner selftest`：网关形状检查。

gen-run 需要的两件 core 侧业务已进库：**8 m 边内法线 miter 内缩**（`runnercmd::fence::inset_ring`）与**十秒窗口的步数合成**（`runnercmd::windows`：步长 1.15 m ±8%、上限 36 步、3 窗走/停段）——core 把 windows 当输入、不发明步数的历史定位不变，只是生产者从 Java 搬进了 core。

## 客户端行名映射（22 行 + 3 个非行入口）

客户端没有开关没有回落：能发的行全部经 `CoreGateway` 走 core。调用方分布：读侧 `userInfo/homePageBaseUserInfo/homePage/semesterSummary/personalSemesterInfo`（Profile）、`records/recordDetail`（RemoteRunRepository）；跑步链 `runModePolicy`（RunPolicy）、`zonelist/geofence`（RunFence）、`fivePoint`/`destinationRunPoints` + `campus_path_sign`（CheckpointRepository）；上传 `obsTicket/saveRecord/originalSign/gmttime` + `campus_obs_put`；老师 `studentClass/chooseStudentClass/cancelStudentClass`；登录链 `checkGeeUse/geevalidate/logout` + `campus_login`。客户端不碰的 6 行：`loginNoAuth/preLogin/dataIndex/homePageHead/recordDetailLegacy/obsError`。

## 登录链三特例

1. **登录前没有 session**：两端的网关都用 `Session::anonymous`（uid -1、空 token、真设备块）——与 App 登录前发的那套头一致，不需要为登录再造一条链。
2. **`login` 一个 FFI 出口** `campus_login` 回 `{request, result, session, sessionError}`；`session` 只在 `error=10000` 且 data 带 token 与 uid 时给出。
3. **`Authorization` 是 core 行唯一接受的额外头**；其余额外头直接报错——23 个头由 core 自己生成。

## sid 与字节对齐

`runnings/records` 的 `sid` 唯一准确来源是 `home/page` 的 `data.semesterInfoModel.sid`（[[api-endpoint-contracts]]）。`headerSign` 覆盖的签名文本两侧必须逐字节相同：Gson 默认 HTML-safe（`< > & = '` 写 unicode 转义），fastjson 不转——core 侧 `core/src/headers.rs` 的 `gson_escape` 是这张表的唯一实现，两端共享。

## 位级一致性事实（改形态层前必读）

- 行距与方位角一律用 `std` 的三角函数（无直接 libm 依赖）。
- `Math.toRadians(x)` 在该 JDK 与 `x * (PI/180)` 逐位相同；**不要**写成 `x / 180.0 * PI`（可能差 1 ULP，一个 ULP 就够改掉 `totalDis` 末位）。桌面侧的位级钉子（rows.rs 与 ffi.rs 的两条 haversine 用例）已于 2026-11-27 删除：判据「与 JVM oracle 逐位相同」只在 MSVC 目标成立，GNU 目标差 2 ULP 是环境差异，两条在 demoliisher 的机器上无法通过。位级一致性的现行判据是设备端 `CoreRunPacketParityTest`（下条）；语料对拍（run_report_corpus / collector_corpus 两个 fixture）已于 2026-11-28 整体删除，改由数据可视化复检承担对人类可读的合法性检查。
- ART/bionic 与桌面 JVM 差 2 ULP（同一份源码，Android 链 bionic、ART 用同一份；桌面 JVM 实现不同）：设备上的一致性由 `CoreRunPacketParityTest.artTrigAndCoreAgreeOnThePinnedHaversineBits` 钉（断言 ART bits == core bits，不写字面值）。aarch64 真机待验。
- **等价性对照表已退役**（2026-11-27 起 Java 侧的唯一轨迹/建包参考实现已删，线上的轨迹与包体只有 core 一份实现）：曾经的三个前置条件（末行 type=6、type=7 谓词、续跑行）是 Rust 移植时与 Java 参考实现的对拍记录，现在只是历史记录；几何与判定规则本身以 `collect/`、`report/` 的测试为准。

## 跨端路线

能复用的是协议与轨迹（core 全部）；不能复用的是「在设备本地跑官方 `.so`」。iOS / 鸿蒙 Next 的计划是**调自建签名服务**（协议在 core，签名走服务端同构），不是在 iOS 上加载 ELF——鸿蒙 ARM64 + ohos 跑不了 Android `.so`。
