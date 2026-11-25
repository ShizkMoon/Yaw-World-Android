# 运动世界校园（`com.zjwh.android_wh_physicalfitness`）逆向分析与第三方客户端

本仓库做两件事，且只做这两件：

1. **对原 app 的全方位逆向 / 反编译分析**：加固壳、业务 dex、native 库、Flutter AOT、登录与签名、风控与跑步校验，以及各端点的契约。
2. **一个第三方原生 MD3 客户端**（`client/`，Kotlin + Compose）和**一套无头 runner**（`runner/`，Java 21）：客户端做校园定点跑（点位、时长、距离）、老师绑定（记录成绩）、个人信息读取；runner 在命令行跑通同一条链路。没有广告、统计、推送、社交。

两端共用一个 Rust 协议核心（`core/`）：`{d,h,k,p,t}` 请求信封、`{r,s,v}` 响应解密、KDF 与轨迹生成都在里面，通过 C ABI 和 JNI 暴露。分层与真实类布局见 `.agents/knowledge/core-migration-target.md` 与 `core-abi-surface.md`。

分析对象是 **7.3.93**（versionCode 407）；另有一份 **7.4.01**（versionCode 409）用于交叉复核协议与跑 unidbg 对照。本文没标版本的数字都来自 7.3.93。7.3.93 的 SHA-256 为 `1eefb0bd81adb5af29ef701fd8f3daf53b926b76f4b2a057e62e195ba873b3c7`，7.4.01 为 `59d8fd591516901cd2f5c312e10bcddb6fc22e253d8aa98bb0d1e67a3c7bde61`。分析对象及其过程产物（APK、脱壳 dump、抓包）不随仓库走，只存在于本地（`apk/` 与 `.gitignore` 钉住的目录）；仓库里入库的只有逆向的**结果**（findings、catalog 与 `.agents/knowledge/` 的结论）。逆向流程（脱壳、jadx、apksigner）由仓库主在自己的环境里完成，贡献者直接使用 `analysis/` 与知识库里的结论。

项目最初从「去广告」起步，**去广告已不在交付范围**：广告 SDK 清单、聚合层结构、patch 策略、Hook 方案这些早期研究的结论已转进 `.agents/knowledge/`，旧文档已从仓库移除，不再维护。

## 进度（一页看完，每行都能指到证据）

| 方向 | 状态 | 证据 |
| --- | --- | --- |
| 加固识别与脱壳 | 已脱壳：业务 dex 8,958,176 B / 8,838 class_defs，易盾 SDK dex 9,690,004 B；两份 adler32 均校验通过。第二份镜像补出 `entity` 包的 502 个类 | `.agents/knowledge/unpack-failed-routes.md`（失败路线）、`analysis-target.md`（壳解剖与 dump 结构） |
| Android 业务层 | 已摊平七层：4 个拦截器固定顺序、`ApiCryptoPolicy` 的 NORMAL_URL 兜底是死逻辑、错误码映射、请求头两套、Root 检测 6 项、GeeTest 三条触发路径、登录 6 分支状态机、token 落 `share_date` | `.agents/knowledge/android-layer-map.md` |
| native / 三方库 | 已划清边界：`libswsport.so`（`getSecretKey(5)` = `2slhe02lsfiwowlcixisla_sls-_slaor`，`headerSign` 的 salt 来源）、`libnetseckit` 白盒放行条件（签名块 + `pic_error_78219.png`）、`libapp.so` 不持密钥 | `.agents/knowledge/native-so-boundaries.md`；另见 `api-contract-basics.md`、`netease-licence.md` |
| Flutter AOT | 已恢复 1103 个 asm（`sportworld_flutter` 218 个）。Dart 侧没有登录/选课/选老师；跑步只有记录列表 + 单条详情两个接口 | `.agents/knowledge/flutter-aot-map.md` |
| 登录与滑块 | 登录契约钉死（`POST /api/v70100/login`，Basic 认证 + 整体白盒密文 body + 同一次尝试的 `uuid`）；GeeTest v4 滑块原生拖动 17/17 通过，真实账号一次跑通 `geevalidate 200 → login 200 → student/get/class 200` | `.agents/knowledge/login-flow-contract.md`、`geetest-automation.md` |
| 端点手册 | 89 条端点机器可读清单，按服务端证据轴分级：**10 confirmed / 72 static / 3 routed / 0 unconfirmed / 2 absent / 2 business-error**（本页数字数自 `analysis/api/endpoint-catalog.json`）。字段级契约见知识库 | `.agents/knowledge/api-endpoint-contracts.md`、`analysis/api/endpoint-catalog.json`、`analysis/api/live-probe-results.json` |
| 定点跑会话 | 起跑→取点→判定→结束→上传全链路已还原（`sign` 可离线算；`isValidPoint` 是加权打分 > 65；轨迹只在 OBS `run_data` 里）。线上两处都实测堵死：`runModePolicy` 只回 `policy ∈ {0,1}`、`destinationRun/points` 带鉴权仍 404；可用的是 `distance/{minDistance}` | `.agents/knowledge/run-session-contract.md`、`analysis/findings/2026-10-30-run-session.md`、`analysis/findings/2026-10-30-run-points-probe-authed.md` |
| 老师绑定 | 两条写接口调用形态钉死（`choose/class` 唯一 `@Body`；`cancel/class` 无参无 body）；`choose/class` 的 body 字段名被加固器抽成 native，静态不可恢复 | `.agents/knowledge/api-endpoint-contracts.md`（老师与选课）、`analysis/findings/2026-10-30-teacher-binding.md` |
| 客户端 | 0.4.1 / versionCode 5：跑步 / 记录 / 我的三栏，老师与历史记录在二级页；记录页按账号 `campusName` 自动叠加所属学校的 `campus-nav` 校内路网（校名 digest → jsDelivr 清单，取一次后离线缓存，新学校只加清单一行）；记录页「生成」只把轨迹画在图上、不动存储，「上传」才落盘并进上传链；跑完与记录页都按官方链路（时间门控 → OBS → `save/record`）上传；轨迹由 `libcampusrun_core.so` 生成，JNI 不可用时退到 Kotlin 实现；release 包已不带官方 netseckit。单测 818 项（`testDebugUnitTest`，2026-11-24 实跑） | `client/README.md`、`.agents/knowledge/client-architecture.md`、`client-data-mappings.md` |
| Rust 协议核心 | `campusrun-core` 0.1.0：`{d,h,k,p,t}` 信封、`{r,s,v}` 解密、响应 KDF（`libnetseckit` 例程 `0x3b4b8` 的移植）、轨迹生成、采集判定引擎、`data/` 纯数据层；40 个 C ABI 函数（含 14 个 `campus_data_*`、8 个 `campus_collector_*`）+ 35 个 JNI 符号，`arm64-v8a` / `armeabi-v7a` / `x86_64` 三个 `.so` 入库，字节与源码版本双钉死 | `.agents/knowledge/core-abi-surface.md`、`core/src/ffi.rs`、`core/src/jni.rs` |
| runner | Java 21 CLI，`login → fetch-points → gen-run → upload` 全链路已通：2026-11-18 本机 `save/record` 回 `{"error":10000,"data":{"rrid":1368712352}}`；`get-record` 可拉回记录，`logout` 释放账号锁 | `.agents/knowledge/runner-e2e.md`、`runner/run.sh`、`analysis/findings/2026-11-17-runner-e2e.md` |

## 样本

| 字段 | 值 |
| --- | --- |
| 包名 | `com.zjwh.android_wh_physicalfitness` |
| ABI | `arm64-v8a`、`armeabi-v7a`、`armeabi` |
| 签名 | APK Signature Scheme v2/v3，证书 `CN=zjwh` |
| 证书 SHA-256 | `5c385520404ed86dd8aa6adf6c7b954662a5cb221ef79f3757a6b4c8003f101f` |
| 7.3.93 | versionCode `407`，330,321,806 B，SHA-256 `1eefb0bd81adb5af29ef701fd8f3daf53b926b76f4b2a057e62e195ba873b3c7`，minSdk 26 / targetSdk 33。逆向分析对象 |
| 7.4.01 | versionCode `409`，331,188,204 B，SHA-256 `59d8fd591516901cd2f5c312e10bcddb6fc22e253d8aa98bb0d1e67a3c7bde61`，`primaryCpuAbi=arm64-v8a`。交叉复核样本 |

安装包不随仓库走（逆向过程产物只在本地）：需要复现逆向流程时自己取 APK（官方渠道或自己设备上的 base.apk），放到任意本地路径后显式传给工具脚本（`./tools/unpack.sh /path/to/base.apk`）。

## 仓库结构

| 路径 | 内容 | 入库 |
| --- | --- | --- |
| `analysis/` | 逆向证据：端点 catalog、findings、脱壳产物、反编译输出、字符串表 | 部分，见下表 |
| `core/` | Rust crate `campusrun-core`（信封、解密、KDF、轨迹），C ABI + JNI | 源码入库，`target/` 忽略 |
| `client/` | Android 客户端（Kotlin + Compose） | 源码 + 三个 `libcampusrun_core.so` 入库，`build/` 忽略 |
| `runner/` | 无头 CLI（Java 21），e2e harness | 源码入库，`out/`、`state/`、`logs/`、`secrets.local.properties` 忽略 |
| `tools/` | `unidbg`（官方 `.so` 的 arm64 模拟器）、`geetest`、`make-license.sh`、`unpack.sh`、`scan.sh` 等；现行 / 现场 / 归档的定性见 `.agents/skills/tools-guide/` | 源码入库，`lib/`、`tmp/`、`out/` 忽略 |
| `.agents/` | AI 工作流：`knowledge/`（技术知识库）、`memory/`（决策日志）、`skills/`、`design/`（任务卡底稿） | 入库 |

技术事实与协议契约的查找入口是 [`.agents/knowledge/README.md`](.agents/knowledge/README.md)（索引按主题分组）；决策脉络按日在 [`.agents/memory/`](.agents/memory/)。

## `analysis/` 目录说明

| 目录 | 内容 | 是否入库 |
| --- | --- | --- |
| `analysis/api/` | `endpoint-catalog.json`（89 条端点，机器可读）、`endpoint-relations.json`、`live-probe-results.json`（真实账号 16 case）、`probe-specs/`、`probe-out/<时间戳>/` | 入库 |
| `analysis/findings/` | 按日期的证据记录，顶层 62 份（2026-10-29 到 2026-11-18），文档里的「证据 §N」都指这里；18 篇任务回执与初期前端截图已删除，有用结论转进 `.agents/knowledge/` | 入库 |
| `analysis/dump/` | 脱壳产物：`business.dex`、`entity.dex`、`classes.dex`，netseckit 内存段与 KDF 分析笔记 | 不入库（`analysis/dump/` 整目录在 `.gitignore`） |
| `analysis/strings/` | dex / `libapp` 字符串表、SDK 前缀、端点、主机清单 | 三个大文件（`classes.strings.txt`、`libapp.strings.txt`、`class-descriptors.txt`）忽略，其余入库 |
| `analysis/native/` | `lib/`（抽出的 54 个 `.so`，约 108 MB）、`work/`（分析脚本 + `venv/`、`ghidra/`）、`reports/`（readelf、反汇编、Unicorn 模拟、设备探针原始输出） | `reports/` 与脚本入库；`lib/`、`work/venv`、`work/ghidra` 忽略 |
| `analysis/recon/` | badging、manifest 树、组件计数、zip 清单 | 入库 |
| `analysis/jadx-business/`、`analysis/jadx-entity/` | jadx 反编译输出（业务 dex / entity 镜像） | 不入库，需本地重建 |
| `analysis/libs/` | 抽出的库与内存段片段的临时目录 | 不入库 |

`analysis/strings/` 下的 SDK 计数是 dex 字符串表里的类描述符引用数，不等于实际类数。

## 快速开始

环境自检（解包流程由仓库主在自己的环境完成，脚本接受显式 APK 路径）：

```bash
./tools/env-check.sh
./tools/unpack.sh /path/to/base.apk
./tools/scan.sh /path/to/base.apk
```

构建客户端：

演示模式（不需要服务器，可完整点击）：

```bash
cd client
./gradlew assembleDebug
```

Live 模式（必须显式给 HTTPS Base URL）：

```bash
cd client
./build-with-sdk.sh assembleDebug \
  -PSPORTS_WORLD_API_BASE_URL=https://run.gxapp.iydsj.com
# 产物：client/build/sdk-out/app-debug-sdk.apk
```

`build-with-sdk.sh` 会检查 `BuildConfig.SPORTS_WORLD_API_BASE_URL` 是否真的写进了包，并在缺 `libnetseckit` 的 ABI 上提示官方 SDK 不可用。当前信封链走 Rust core，不需要那份 SDK；脚本的提示只影响 `NeteaseCipher` 这条对照路径。

跑单测：

```bash
cd client
./gradlew :app:testDebugUnitTest        # 818 项，基线
./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug   # 一次跑全
```

跑 runner：

```bash
./runner/run.sh build
./runner/run.sh selftest
./runner/run.sh login
./runner/run.sh e2e
```

真机跑 EndpointProbe：探针内置在 debug 客户端里（`client/app/src/main/java/com/campusrun/client/data/api/EndpointProbe.kt`），吃手机上一个 `probe.json`：

```bash
adb push probe.json /sdcard/Android/data/com.campusrun.client.debug/files/probe.json
adb shell am force-stop com.campusrun.client.debug
adb shell am start -n com.campusrun.client.debug/com.campusrun.client.MainActivity
adb shell ls /sdcard/Android/data/com.campusrun.client.debug/files/probe-out/
```

`probe.json` 形如：

```json
{
  "dryRun": false,
  "cases": [
    {"id": "home", "method": "GET", "path": "api/v76/user/homePageBaseUserInfo",
     "query": {"uid": "<uid>"}},
    {"id": "records", "method": "POST", "path": "api/v70230/runnings/records",
     "body": {"pageNum": 1, "pageSize": 20, "sid": 0, "type": 1}}
  ]
}
```

产物落在 `probe-out/<时间戳>/<序号>-<id>.http.txt`。单条 case 可带 `"overrides": {"tokenSalt": "native"}`。详细规则见 `.agents/knowledge/api-contract-basics.md`。**注意**：需要「未登录冷启动」时用 `am force-stop` + 临时改名凭据文件，不要用 `pm clear`（会连凭据一起删掉，不可逆）。

过滑块：登录流程里 `checkGeeUse` 返回 `data=true` 时，客户端自己拉起 `GeeTestActivity`（自建 WebView 承载官方 `gt4-index.html`），用原生 `MotionEvent` 拖动、按 slice 实时位置逼近缺口，成功后回填 `geevalidate` 并继续登录。实现与调参见 `.agents/knowledge/geetest-automation.md`，实验数据见 `analysis/findings/2026-10-30-geetest.md`。

## 已知限制

1. **定点跑两条路都堵死**。①`POST /api/v560/get/destinationRun/points` **线上不存在（`absent`）**：8 个路径变体全部 404，且**带真 token + 真 `sign` 复现同一 404**（同轮其它 case 全 200），伪造路径 404 与它逐字段同形 → 不是鉴权、不是缺 `sign`；原 app 的 `type==3` 确实走这条且**无回退**。②`POST api/v70103/runModePolicy` 线上 `runMode` 0 到 9 只回 `policy ∈ {0,1}`、`runAreaModels` 恒 `null`，**服务端当前根本不下发 `policy=2`**。catalog 已把该条由 `unconfirmed` 改判 `absent`。详见 `analysis/findings/2026-10-30-run-points-probe-authed.md` §B.2/§C.2/§D。
2. **`POST /api/v560/get/{key}/distance/{distance}` 可用，前提是 `sign` 对**。第一轮 10137 的唯一变量就是 `sign`：真 `sign` → **200/10000 并返回 5 个点**，空 `sign` 或「用别条 path 的 `sign`」都 10137；`runAreaId` 取 `-1`/`0`、`uuid=""` 均不影响。catalog 保持 `business-error`（真实样本里仍见过 10137）。同一账号 **5 分钟内最多取 3 次点**，第 4 次回 `10603`。
3. **写操作只实测了上传这一条**。`save/record` 已在 runner 上跑通（2026-11-18 回 `error=10000`），`choose/class`、`cancel/class` 仍只有静态契约（`.agents/knowledge/api-endpoint-contracts.md`），`choose/class` 的 body 字段名静态不可恢复。
4. **`message/allUnreadNum` 跨域未测**。该端点在 discovery 域，探针的 base URL 固定为 run 域，只能测到路由存在。
5. **客户端不再带官方白盒 SDK**。release 包删掉了 `libnetseckit` 与授权素材（commit `a195333`），信封由 `libcampusrun_core.so` 产出；需要对照官方实现时用 `tools/unidbg` 或给 debug 包补 SDK。

## 证据口径

文档里区分几类说法：

- **已确认（confirmed）**：直接来自 APK、manifest、dex 头、字符串表、反汇编、本机命令输出，或有真实请求/响应（HTTP 200 + `error=10000`）。
- **高置信推断（likely）**：类名、方法名、字段名齐全，但方法体或服务端实现尚未看到。
- **待验证（unconfirmed）**：只有命名或调用链线索，需要动态 hook、抓包或服务端确认。

端点清单另用服务端证据轴分级（`confirmed` / `business-error` / `routed` / `absent` / `static` / `unconfirmed`），定义见 `analysis/api/endpoint-catalog.json` 的 `confidence_axis` 字段与 `.agents/knowledge/api-endpoint-contracts.md`。
