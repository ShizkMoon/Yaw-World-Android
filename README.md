# 运动世界校园（`com.zjwh.android_wh_physicalfitness`）逆向分析与第三方客户端

本仓库做两件事，且只做这两件：

1. **对原 app 的全方位逆向 / 反编译分析**：加固壳、业务 dex、native 库、Flutter AOT、登录与签名、风控与跑步校验，以及各端点的契约。
2. **一个第三方原生 MD3 客户端**（`client/`，Kotlin + Compose）和**一套无头 runner**（`runner/`，Java 21）：客户端做校园定点跑（点位、时长、距离）、老师绑定（记录成绩）、个人信息读取；runner 在命令行跑通同一条链路。没有广告、统计、推送、社交。

两端共用一个 Rust 协议核心（`core/`）：`{d,h,k,p,t}` 请求信封、`{r,s,v}` 响应解密、KDF 与轨迹生成都在里面，通过 C ABI 和 JNI 暴露。分层与真实类布局见 `docs/28-core-and-runner-architecture.md`。

分析对象是 **7.3.93**（versionCode 407）；另有一份 **7.4.01**（versionCode 409）用于交叉复核协议与跑 unidbg 对照。本文没标版本的数字都来自 7.3.93。7.3.93 的 SHA-256 为 `1eefb0bd81adb5af29ef701fd8f3daf53b926b76f4b2a057e62e195ba873b3c7`，7.4.01 为 `59d8fd591516901cd2f5c312e10bcddb6fc22e253d8aa98bb0d1e67a3c7bde61`。分析对象及其过程产物（APK、脱壳 dump、抓包）不随仓库走，只存在于本地（`apk/` 与 `.gitignore` 钉住的目录）；仓库里入库的只有逆向的**结果**（`docs/`、findings、catalog）。逆向流程（脱壳、jadx、apksigner）由仓库主在自己的环境里完成，贡献者直接使用 `analysis/` 与 `docs/` 里的结论。

项目最初从「去广告」起步，**去广告已不在交付范围**：广告 SDK 清单、聚合层结构、patch 策略、Hook 方案都移到了 `docs/archive/`，只作历史产物，不再维护。

## 进度（一页看完，每行都能指到证据）

| 方向 | 状态 | 证据 |
| --- | --- | --- |
| 加固识别与脱壳 | 已脱壳：业务 dex 8,958,176 B / 8,838 class_defs，易盾 SDK dex 9,690,004 B；两份 adler32 均校验通过。第二份镜像补出 `entity` 包的 502 个类 | `docs/12`、`docs/23`、`docs/01`；失败路线在 `docs/archive/08-blackdex-android13.md`、`docs/archive/09-arm64-avd.md`、`docs/archive/10-unpack-environment.md` |
| Android 业务层 | 已摊平七层：4 个拦截器固定顺序、`ApiCryptoPolicy` 的 NORMAL_URL 兜底是死逻辑、错误码映射、请求头两套、Root 检测 6 项、GeeTest 三条触发路径、登录 6 分支状态机、token 落 `share_date` | `docs/20` |
| native / 三方库 | 已划清边界：`libswsport.so`（`getSecretKey(5)` = `2slhe02lsfiwowlcixisla_sls-_slaor`，`headerSign` 的 salt 来源）、`libnetseckit` 白盒放行条件（签名块 + `pic_error_78219.png`）、`libapp.so` 不持密钥 | `docs/21`；另见 `docs/15`、`docs/13` |
| Flutter AOT | 已恢复 1103 个 asm（`sportworld_flutter` 218 个）。Dart 侧没有登录/选课/选老师；跑步只有记录列表 + 单条详情两个接口 | `docs/09-dart-aot-api-map.md` |
| 登录与滑块 | 登录契约钉死（`POST /api/v70100/login`，Basic 认证 + 整体白盒密文 body + 同一次尝试的 `uuid`）；GeeTest v4 滑块原生拖动 17/17 通过，真实账号一次跑通 `geevalidate 200 → login 200 → student/get/class 200` | `docs/14`、`docs/18` |
| 端点手册 | 89 条端点机器可读清单，按服务端证据轴分级：**10 confirmed / 72 static / 3 routed / 0 unconfirmed / 2 absent / 2 business-error**（本页数字数自 `analysis/api/endpoint-catalog.json`）。`docs/24` 覆盖去重后 114 条路径 | `docs/24`、`analysis/api/endpoint-catalog.json`、`analysis/api/live-probe-results.json` |
| 定点跑会话 | 起跑→取点→判定→结束→上传全链路已还原（`sign` 可离线算；`isValidPoint` 是加权打分 > 65；轨迹只在 OBS `run_data` 里）。线上两处都实测堵死：`runModePolicy` 只回 `policy ∈ {0,1}`、`destinationRun/points` 带鉴权仍 404；可用的是 `distance/{minDistance}` | `docs/25`、`analysis/findings/2026-10-30-run-session.md`、`analysis/findings/2026-10-30-run-points-probe-authed.md` |
| 老师绑定 | 两条写接口调用形态钉死（`choose/class` 唯一 `@Body`；`cancel/class` 无参无 body）；`choose/class` 的 body 字段名被加固器抽成 native，静态不可恢复 | `docs/26`、`analysis/findings/2026-10-30-teacher-binding.md` |
| 客户端 | 0.4.1 / versionCode 5：跑步 / 记录 / 我的三栏，老师与历史记录在二级页；记录页按账号 `campusName` 自动叠加所属学校的 `campus-nav` 校内路网（校名 digest → jsDelivr 清单，取一次后离线缓存，新学校只加清单一行）；记录页「生成」只把轨迹画在图上、不动存储，「上传」才落盘并进上传链；跑完与记录页都按官方链路（时间门控 → OBS → `save/record`）上传；轨迹由 `libcampusrun_core.so` 生成，JNI 不可用时退到 Kotlin 实现；release 包已不带官方 netseckit。单测 818 项（`testDebugUnitTest`，2026-11-24 实跑） | `client/README.md`、`docs/28`、`docs/22` |
| Rust 协议核心 | `campusrun-core` 0.1.0：`{d,h,k,p,t}` 信封、`{r,s,v}` 解密、响应 KDF（`libnetseckit` 例程 `0x3b4b8` 的移植）、轨迹生成、采集判定引擎、`data/` 纯数据层；40 个 C ABI 函数（含 14 个 `campus_data_*`、8 个 `campus_collector_*`）+ 35 个 JNI 符号，`arm64-v8a` / `armeabi-v7a` / `x86_64` 三个 `.so` 入库，字节与源码版本双钉死 | `docs/28`、`core/src/ffi.rs`、`core/src/jni.rs` |
| runner | Java 21 CLI，`login → fetch-points → gen-run → upload` 全链路已通：2026-11-18 本机 `save/record` 回 `{"error":10000,"data":{"rrid":1368712352}}`；`get-record` 可拉回记录，`logout` 释放账号锁 | `docs/30`、`runner/run.sh`、`analysis/findings/2026-11-17-runner-e2e.md` |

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
| `tools/` | `unidbg`（官方 `.so` 的 arm64 模拟器）、`geetest`、`make-license.sh`、`unpack.sh`、`scan.sh` 等；现行 / 现场 / 归档的定性见 `docs/36` | 源码入库，`lib/`、`tmp/`、`out/` 忽略 |
| `docs/` | 分析文档；`docs/archive/` 是归档 | 入库 |
| `.agents/design/` | 客户端导航与布局契约（`run-shell-spec.md`）、任务卡（agent 读的底稿，2026-11-24 自 `.design/` 并入） | 入库 |

## 文档索引

`docs/` 下 27 篇现行文档。编号缺 07 与 19：07 曾计划为「广告时序」，随去广告一起废弃；19 未使用。

| 文档 | 讲什么 | 一句话结论 |
| --- | --- | --- |
| `docs/00-overview.md` | 应用身份、技术栈、加固、攻击面 | 双栈应用（Flutter + 原生），业务代码整体在易盾 NIS 壳里，静态 dex 只有 30 个类 |
| `docs/01-packing-and-shell.md` | 加固壳静态特征与脱壳现状 | `classes.dex` 71 MB 但 `class_defs_size=30`，jadx/apktool 只能看到壳，这是壳的性质而非工具失败 |
| `docs/06-roadmap.md` | 当前真实进度与剩余工作 | 按「已交付 / 进行中 / 待做 / 明确不做」四段，每条指到文档或 findings |
| `docs/09-dart-aot-api-map.md` | Dart AOT（`libapp.so`/`libflutter.so`）API 地图 | Flutter 侧只有 2 个跑步接口、没有登录；请求头/加密/签名全部由原生 `native_network_channel` 完成 |
| `docs/12-dex-extraction-and-auth.md` | 业务 dex 脱壳过程 | x86_64 AVD + libndk + `adb root` 从 `/proc/<pid>/mem` carve 出业务 dex，补回被抹的 4 字节 `dex\n` 头后校验通过 |
| `docs/13-netease-whitebox-and-licence.md` | 易盾白盒加密的放行条件 | 只认宿主 `sourceDir` 的签名块 + `assets/pic_error_78219.png`，因此 677 KB「许可证 APK」即可在第三方包里拿到真实密文 |
| `docs/14-login-contract.md` | `POST /api/v70100/login` 真实请求契约 | Basic 认证 + 整体密文 body；`loginType=1` 密码登录必须带同一次尝试的 `uuid`；`11307`/`10003` 两类失败都已解释 |
| `docs/15-native-salt-and-headersign.md` | 原生 salt 与 `headerSign` 输入格式 | `getSecretKey(5)` 是 `.data` 里的编译期常量，load 时由 `.init_array` 原地解码；主 REST 路径用 native salt，`&wh2016_swcampus` 只用于 lite 路径 |
| `docs/16-endpoint-coverage.md` | P0 端点速览 + 六个证据等级 + 实体字段表 | 89 条端点的判定方法、P0 速览与字段表在这里；完整端点契约以 `docs/24` 为准；401 回显 path = 路由存在，404 与伪造路径同构 = 不存在 |
| `docs/17-location-and-run-contract.md` | 定位与跑步校验契约 + 客户端「定位」模块 | 只有高德 AMap；主坐标 GCJ-02；App 没有手写火星坐标公式；模拟定位照收不丢，交服务端判定 |
| `docs/18-geetest-automation.md` | GeeTest v4 滑块自动完成 | 纯 JS 不行（`isTrusted=false`），必须原生 `MotionEvent` + WebView；缺口靠 alpha 掩码与暗度相关找，真机 17/17 通过 |
| `docs/20-android-layer-reverse.md` | 业务层逆向总览（Android / dex） | dex 结构完好但 jadx 只吐 36.7% 的类（缺的是分 dex）；网络栈 4 个拦截器，`ApiCryptoPolicy` 的兜底是死逻辑 |
| `docs/21-native-layer-reverse.md` | 原生层逆向：三个 `.so` 的职责边界 | `libapp.so` 只拼请求不持密钥，`libnetseckit` 是白盒加密器，`libswsport.so` 只产 tokenSign 的 salt / 做 AES 与 MD5，三者互不调用 |
| `docs/22-client-minimal.md` | 极简客户端的页面 ↔ 端点 ↔ 实体对照 | 数据层直接按 `docs/23` 恢复的 entity 字段解码，不再逐 key 试容错；未确认项集中列在 §3 |
| `docs/23-entity-recovery.md` | `entity` 包的恢复 | 壳按阶段下发两份互不重叠的 dex 镜像（交集为 0），所以此前只拿到 16 个 entity 类；这次两块都 carve 到，补出 502 个 |
| `docs/24-api-reference.md` | 服务端 API 实现者手册（去重后 114 条路径） | 10 条 confirmed 端点带真实响应与单位；跨域与 `choose/class` 的 body 仍是缺口，逐条列了未测原因 |
| `docs/25-run-session-contract.md` | 定点跑会话契约（起跑→取点→判定→结束→上传） | `policy==2` 走 `RunEndStartViewModel`；`sign` 可离线算；10137 的成因里 `sign=""` 必然错，`runec=""` 可排除 |
| `docs/26-teacher-binding-contract.md` | 选老师 / 绑班级两条写接口的完整契约 | 调用形态钉死，但 `choose/class` 的 body 字段名被抽成 native 空桩，任何 `{"cid":…,"mid":…}` 实现都必须先动态验证 |
| `docs/27-run-mode-availability.md` | 定点跑可用性：`policy` 下发与取点路由的实测结论 | 服务端不下发 `policy=2`、`destinationRun/points` 带鉴权仍 404；能走的是随机/顺序跑 `distance/{d}` |
| `docs/28-core-and-runner-architecture.md` | 现行架构：证据层 → `core/` → `client/` → `runner/` | 协议核心是一份 Rust crate，客户端与 CLI 都只依赖它的 C ABI；替换了原 28、29 两篇 |
| `docs/30-runner-e2e.md` | `runner/` 的使用说明：登录 → 拉点位 → 生成轨迹 → 上传 | `run.sh` 的子命令、凭据、滑块衔接与逐请求日志格式；协议证据在 `analysis/findings/2026-11-17-runner-e2e.md` |
| `docs/31-device-sample-distribution.md` | 24 条真机记录的全量统计 | 只有与目标版本同期的 10 条进生成器；旧客户端独有的 4 个特征只记档，另 8 个特征据此改过生成器 |
| `docs/32-run-collector-engine.md` | 采集引擎分层：判定在 Rust，适配在 Kotlin | 判定层只有一份实现（`core/src/collect/`），Kotlin 不再判收点、建行、算十秒窗口；`.so` 装不上即起跑拒绝，没有兜底 |
| `docs/33-record-school-roads.md` | 记录页 / 跑步页按学校叠加 `campus-nav` 校内路网：清单、取数、画法 | 校名 digest 查表 → jsDelivr → 磁盘缓存；地图只画跑圈与这份路网（OSM 底图已于 2026-11-25 删除）；新学校只加清单一行 |
| `docs/34-record-generate-preview-upload.md` | 记录页「生成并上传」拆成「生成」+「上传」：预览画什么、什么时候失效、为什么可重掷 | 生成只画不写、每次点击把时间窗后移 1 秒换种子、改输入即丢预览、上传只提交画着的那条 |
| `docs/35-kotlin-to-core-migration.md` | 业务下沉 core 的迁移计划：目标分层、B-1 到 B-5 批次、每批验收判据 | core 分 `api` / `source` / `data` / `collect` / `session` 五层，Kotlin 只剩 UI、平台胶水与 JSON 薄壳；端点表不加行，第三方数据走 `source/` |
| `docs/36-tools-guide.md` | `tools/` 工具箱导航：按「有没有活着的消费方」把脚本分为现行 / 现场 / 归档三档 | 别按文件名判断——`campus-roads.py` 产出已随底图删除、`frida/` 已退出范围；现行依赖只有 unidbg 签名、geetest 滑块、recon、KDF 向量等少数几个 |

12 篇归档文档（去广告研究、脱壳失败路线、已删除的 OEM 皮肤层、被合并的 28/29 原件）在 `docs/archive/`，索引与归档原因见 `docs/archive/README.md`。

## `analysis/` 目录说明

| 目录 | 内容 | 是否入库 |
| --- | --- | --- |
| `analysis/api/` | `endpoint-catalog.json`（89 条端点，机器可读）、`endpoint-relations.json`、`live-probe-results.json`（真实账号 16 case）、`probe-specs/`、`probe-out/<时间戳>/` | 入库 |
| `analysis/findings/` | 按日期的证据记录，顶层 62 份（2026-10-29 到 2026-11-18），文档里的「证据 §N」都指这里；`archive/` 是 18 篇任务回执（归档原因见其 README）；`_shots/` 放截图 | 入库 |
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

产物落在 `probe-out/<时间戳>/<序号>-<id>.http.txt`。单条 case 可带 `"overrides": {"tokenSalt": "native"}`。详细规则见 `docs/16` §1.6。**注意**：需要「未登录冷启动」时用 `am force-stop` + 临时改名凭据文件，不要用 `pm clear`（会连凭据一起删掉，不可逆）。

过滑块：登录流程里 `checkGeeUse` 返回 `data=true` 时，客户端自己拉起 `GeeTestActivity`（自建 WebView 承载官方 `gt4-index.html`），用原生 `MotionEvent` 拖动、按 slice 实时位置逼近缺口，成功后回填 `geevalidate` 并继续登录。实现与调参见 `docs/18`，实验数据见 `analysis/findings/2026-10-30-geetest.md`。

## 已知限制

1. **定点跑两条路都堵死**。①`POST /api/v560/get/destinationRun/points` **线上不存在（`absent`）**：8 个路径变体全部 404，且**带真 token + 真 `sign` 复现同一 404**（同轮其它 case 全 200），伪造路径 404 与它逐字段同形 → 不是鉴权、不是缺 `sign`；原 app 的 `type==3` 确实走这条且**无回退**。②`POST api/v70103/runModePolicy` 线上 `runMode` 0 到 9 只回 `policy ∈ {0,1}`、`runAreaModels` 恒 `null`，**服务端当前根本不下发 `policy=2`**。catalog 已把该条由 `unconfirmed` 改判 `absent`。详见 `analysis/findings/2026-10-30-run-points-probe-authed.md` §B.2/§C.2/§D。
2. **`POST /api/v560/get/{key}/distance/{distance}` 可用，前提是 `sign` 对**。第一轮 10137 的唯一变量就是 `sign`：真 `sign` → **200/10000 并返回 5 个点**，空 `sign` 或「用别条 path 的 `sign`」都 10137；`runAreaId` 取 `-1`/`0`、`uuid=""` 均不影响。catalog 保持 `business-error`（真实样本里仍见过 10137）。同一账号 **5 分钟内最多取 3 次点**，第 4 次回 `10603`。
3. **写操作只实测了上传这一条**。`save/record` 已在 runner 上跑通（2026-11-18 回 `error=10000`），`choose/class`、`cancel/class` 仍只有静态契约（`docs/26`），`choose/class` 的 body 字段名静态不可恢复。
4. **`message/allUnreadNum` 跨域未测**。该端点在 discovery 域，探针的 base URL 固定为 run 域，只能测到路由存在。
5. **客户端不再带官方白盒 SDK**。release 包删掉了 `libnetseckit` 与授权素材（commit `a195333`），信封由 `libcampusrun_core.so` 产出；需要对照官方实现时用 `tools/unidbg` 或给 debug 包补 SDK。

## 证据口径

文档里区分几类说法：

- **已确认（confirmed）**：直接来自 APK、manifest、dex 头、字符串表、反汇编、本机命令输出，或有真实请求/响应（HTTP 200 + `error=10000`）。
- **高置信推断（likely）**：类名、方法名、字段名齐全，但方法体或服务端实现尚未看到。
- **待验证（unconfirmed）**：只有命名或调用链线索，需要动态 hook、抓包或服务端确认。

端点清单另用服务端证据轴分级（`confirmed` / `business-error` / `routed` / `absent` / `static` / `unconfirmed`），定义见 `analysis/api/endpoint-catalog.json` 的 `confidence_axis` 字段与 `docs/24` §0。
