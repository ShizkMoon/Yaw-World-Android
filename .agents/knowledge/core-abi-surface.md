---
name: core-abi-surface
description: core 的 C ABI 目录要点、JNI 面、runner 路由表与客户端行名映射、登录链三特例、位级一致性事实
updated: 2026-11-26
---

# core 的对外面（C ABI / JNI / 路由）

> 完整 ABI 表以 `core/src/ffi.rs` 为准；本篇记的是**约定与易错点**。JSON 进、JSON 出，返回值是库分配的 `*mut c_char`，调用方一律 `campus_free` 释放。

## C ABI 共同约定

- `campus_version()` 返回 `<crate 版本>+<src/**/*.rs 合并 sha256 前 12 位>`（[[core-artifact-contract]]）。
- **传输失败是正常答案不是错误**：`campus_api_call` 的结果里 `status=0` 表示没发出去/传输层失败，`failure` 字段给原因；`campus_obs_put` 的 `403` 是答案（预签名 URL 不跟随重定向）。
- `campus_data_*` 系列（14 个）：`{"ok":false}` 不是错误（无可画要素/无条目），不建目录、不读时钟。
- `campus_api_call_traced`：给要落 dump 的调用方——再装配一次会换 nonce，dump 里的请求服务端就没见过。
- `campus_encrypt_debug`：额外回会话密钥，只给 runner 的 `RustSigner` 做离线实验。

## JNI 面

35 个 `Java_com_campusrun_client_data_api_NativeCore_*` 符号，Kotlin 声明 34 个 `external fun`——`decryptEnvelope` 不声明，一律用 `decryptEnvelopeWithKey`。JNI 符号名把 Kotlin 包名钉进 ABI：改包名不编译失败，只在第一次调用时 `UnsatisfiedLinkError`。

## runner 路由表（10 行，`CoreApiClient.servesPath`）

**按 path 逐条成立，不是进程开关**；表里没有的 path 在 `-Drunner.api=core` 下也回落 `ApiClient` 自己的实现。

| 组 | path | core 行名 |
| --- | --- | --- |
| 读侧 | `records`、`get_one_record`(v70320)、`get_one_record`(v70260) | `records`、`recordDetail`、`recordDetailLegacy` |
| 上传 | `obs/temporary/url`、`runnings/save/record` | `obsTicket`、`saveRecord` |
| 登录链 | `checkGeeUse`、`geevalidate`、`login`、`logout` | 同名 |
| 学期 | `v77/home/page` | `homePage` |

`-Drunner.api` 只有两个取值 `core`（默认）/`java`；`java` 是 core 的 oracle。自检 `./runner/run.sh selftest` 是子命令不是这个属性的取值，它通过只说明两边能互相对上，不说明命令行走的是哪条路——判别看日志目录里的 `{nn}-api-backend.txt`（`api=core|java`）或 core 路独有的 `-- note --` 段。

## 客户端行名映射（22 行 + 3 个非行入口）

客户端没有开关没有回落：能发的行全部经 `CoreGateway` 走 core。调用方分布：读侧 `userInfo/homePageBaseUserInfo/homePage/semesterSummary/personalSemesterInfo`（Profile）、`records/recordDetail`（RemoteRunRepository）；跑步链 `runModePolicy`（RunPolicy）、`zonelist/geofence`（RunFence）、`fivePoint`/`destinationRunPoints` + `campus_path_sign`（CheckpointRepository）；上传 `obsTicket/saveRecord/originalSign/gmttime` + `campus_obs_put`；老师 `studentClass/chooseStudentClass/cancelStudentClass`；登录链 `checkGeeUse/geevalidate/logout` + `campus_login`。客户端不碰的 6 行：`loginNoAuth/preLogin/dataIndex/homePageHead/recordDetailLegacy/obsError`。

## 登录链三特例

1. **登录前没有 session**：`ApiClient.core(path)` 用 `Session.anonymous(device)`（uid -1、空 token、真设备块）——与 App 登录前发的那套头一致，不需要为登录再造一条链。
2. **`login` 一个 FFI 出口** `campus_login` 回 `{request, result, session, sessionError}`；`session` 只在 `error=10000` 且 data 带 token 与 uid 时给出。
3. **`Authorization` 是 core 行唯一接受的额外头**；其余额外头直接报错——23 个头由 core 自己生成。

## sid 与字节对齐

`runnings/records` 的 `sid` 唯一准确来源是 `home/page` 的 `data.semesterInfoModel.sid`（[[api-endpoint-contracts]]）。`headerSign` 覆盖的签名文本两侧必须逐字节相同：Gson 默认 HTML-safe（`< > & = '` 写 unicode 转义），fastjson 不转——runner 侧 `ApiClient.gsonEscapeHtml` 补同一张转义表，core 侧对应 `core/src/headers.rs` 的 `gson_escape`。

## 位级一致性事实（改形态层前必读）

- 行距与方位角一律用 `std` 的三角函数（无直接 libm 依赖）。
- `Math.toRadians(x)` 在该 JDK 与 `x * (PI/180)` 逐位相同；**不要**写成 `x / 180.0 * PI`（可能差 1 ULP，一个 ULP 就够改掉 `totalDis` 末位）。钉子：`core/src/report/rows.rs` 的 `haversine_matches_the_java_oracle_bit_for_bit`。
- ART/bionic 与桌面 JVM 差 2 ULP（同一份源码，Android 链 bionic、ART 用同一份；桌面 JVM 实现不同）：设备上的一致性由 `CoreRunPacketParityTest.artTrigAndCoreAgreeOnThePinnedHaversineBits` 钉（断言 ART bits == core bits，不写字面值）；跨平台绝对值由 JVM oracle 的测试钉。aarch64 真机待验。
- **core 与 Java 只在三个前置条件下等价**（差异只记录不修——修哪一侧都让另一侧对不上官方既有字节）：
  1. 末行 `type=6`：core 给「最后一个被接受行」，Java 给「最后一个样本行」——形态层不在末行追加被拒行；
  2. `type=7` 谓词：core 多一条 `!starts_new_segment()`，被 `measured_hops` 把段起点那一跳的 countedSteps 定 0 对冲——正文里不能有段起点；
  3. 续跑行（type 8）：core 的续跑分支早于配速门（跳距计 0 也保持 8）——runner 生成器不造续跑行。
  失效场景：末行被拒、出现分段、喂未完成段——两侧的 `pathLength`/`stepsPerTenSec` 先分叉。

## 跨端路线

能复用的是协议与轨迹（core 全部）；不能复用的是「在设备本地跑官方 `.so`」。iOS / 鸿蒙 Next 的计划是**调自建签名服务**（协议在 core，签名走服务端同构），不是在 iOS 上加载 ELF——鸿蒙 ARM64 + ohos 跑不了 Android `.so`。
