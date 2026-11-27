---
name: core-abi-surface
description: core 的 C ABI 目录要点、JNI 面、runner 与客户端的行名消费、登录链三特例、位级一致性事实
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

## JNI 面

35 个 `Java_com_campusrun_client_data_api_NativeCore_*` 符号，Kotlin 声明 34 个 `external fun`——`decryptEnvelope` 不声明，一律用 `decryptEnvelopeWithKey`。JNI 符号名把 Kotlin 包名钉进 ABI：改包名不编译失败，只在第一次调用时 `UnsatisfiedLinkError`。

## runner 与客户端都在 core 上（2026-11-27 起）

runner 的 Java 协议实现已整体删除（`ApiClient`/`CoreApiClient`/`signer`/`track`/`upload` 诸包）：**runner 与客户端一样，全部请求经 core 发出**，没有第二实现、没有 oracle 开关。runner 的网关是 `runner/src/runner/api/CoreGateway.java`（JNA 调 `campus_api_call_traced` / `campus_login` / `campus_home_sid` / `campus_entity_decode` / `campus_path_sign` / `campus_build_run_packet` / `campus_gen_track` / `campus_obs_put` / `campus_source_amap` / `campus_source_nominatim`），行名与客户端的 `CoreGateway` 同一张表。自检 `./runner/run.sh selftest` 跑 `RunnerSelfTest`：网关形状检查 + corpus 六组官方录制样本逐字节复算。

**`-Djna.encoding=UTF-8` 必须带**（`runner/run.sh` 已写死）：JNA 的字符串映射编码由 `jna.encoding` 控制，不跟随 `file.encoding`；缺了它 Windows 默认 ANSI（GBK），中文正文经 JNA 进 core 即变 `?`，body/签名全错（corpus parity 当场暴露）。

gen-run 仍留在 Java 的唯一业务件是**十秒窗口的步数合成**（`GenRunCommand.tenSecondWindows`：步长 1.15 m ±8% 抖动、上限 36 步、3 窗走/停段），core 把 windows 当输入、不发明步数。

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
- `Math.toRadians(x)` 在该 JDK 与 `x * (PI/180)` 逐位相同；**不要**写成 `x / 180.0 * PI`（可能差 1 ULP，一个 ULP 就够改掉 `totalDis` 末位）。钉子：`core/src/report/rows.rs` 的 haversine 用例（判据是与 JVM oracle 逐位相同，只在 MSVC 目标成立；GNU 目标差 2 ULP 是已知环境差异）。
- ART/bionic 与桌面 JVM 差 2 ULP（同一份源码，Android 链 bionic、ART 用同一份；桌面 JVM 实现不同）：设备上的一致性由 `CoreRunPacketParityTest.artTrigAndCoreAgreeOnThePinnedHaversineBits` 钉（断言 ART bits == core bits，不写字面值）。aarch64 真机待验。
- **core 与 Java 只在三个前置条件下等价**（差异只记录不修——修哪一侧都让另一侧对不上官方既有字节）：
  1. 末行 `type=6`：core 给「最后一个被接受行」，Java 给「最后一个样本行」——形态层不在末行追加被拒行；
  2. `type=7` 谓词：core 多一条 `!starts_new_segment()`，被 `measured_hops` 把段起点那一跳的 countedSteps 定 0 对冲——正文里不能有段起点；
  3. 续跑行（type 8）：core 的续跑分支早于配速门（跳距计 0 也保持 8）——生成器不造续跑行。
  失效场景：末行被拒、出现分段、喂未完成段——两侧的 `pathLength`/`stepsPerTenSec` 先分叉。
  （2026-11-27 起 Java 侧的唯一轨迹/建包实现已删，这份对照表降级为历史记录：线上的轨迹与包体只有 core 一份实现，等价性约束随 Java 参考实现一起退役。）

## 跨端路线

能复用的是协议与轨迹（core 全部）；不能复用的是「在设备本地跑官方 `.so`」。iOS / 鸿蒙 Next 的计划是**调自建签名服务**（协议在 core，签名走服务端同构），不是在 iOS 上加载 ELF——鸿蒙 ARM64 + ohos 跑不了 Android `.so`。
