# 运动世界校园（`com.zjwh.android_wh_physicalfitness` 7.3.93）逆向分析与第三方极简客户端

本仓库做两件事，且只做这两件：

1. **对原 app 的全方位逆向 / 反编译分析**：加固壳、业务 dex、native 库、Flutter AOT、登录与签名、风控与跑步校验，以及各端点的契约。
2. **一个第三方原生 MD3 客户端**（`client/`，Kotlin + Compose）：功能极简 —— 校园定点跑（点位、时长、距离）、老师绑定（记录成绩）、个人信息读取。没有广告、统计、推送、社交。

项目最初是从「去广告」起步的。**去广告已不在交付范围**：相关分析（广告 SDK 清单、聚合层结构、patch 策略、Frida 方案）保留在 `docs/02`、`docs/03`、`docs/05`、`docs/11`，仅作历史产物归档，后续不再投入。

## 进度（一页看完，每行都能指到证据）

| 方向 | 状态 | 证据 |
| --- | --- | --- |
| 加固识别与脱壳 | 已脱壳：业务 dex 8,958,176 B / 8,838 class_defs，易盾 SDK dex 9,690,004 B；两份 adler32 均校验通过。第二份镜像补出 `entity` 包的 502 个类 | `docs/12`、`docs/23`、`docs/01`；失败路线 `docs/08`、`docs/09-arm64-avd.md`、`docs/10` |
| Android 业务层 | 已摊平七层：4 个拦截器固定顺序、`ApiCryptoPolicy` 的 NORMAL_URL 兜底是死逻辑、错误码映射、请求头两套、Root 检测 6 项、GeeTest 三条触发路径、登录 6 分支状态机、token 落 `share_date` | `docs/20` |
| native / 三方库 | 已划清边界：`libswsport.so`（`getSecretKey(5)` = `2slhe02lsfiwowlcixisla_sls-_slaor`，`headerSign` 的 salt 来源）、`libnetseckit` 白盒放行条件（签名块 + `pic_error_78219.png`）、`libapp.so` 不持密钥 | `docs/21`；另见 `docs/15`、`docs/13` |
| Flutter AOT | 已恢复 1103 个 asm（`sportworld_flutter` 218 个）。Dart 侧没有登录/选课/选老师；跑步只有记录列表 + 单条详情两个接口 | `docs/09-dart-aot-api-map.md` |
| 登录与滑块 | 登录契约钉死（`POST /api/v70100/login`，Basic 认证 + 整体白盒密文 body + 同一次尝试的 `uuid`）；GeeTest v4 滑块原生拖动 17/17 通过，真实账号闭环 `geevalidate 200 → login 200 → student/get/class 200` | `docs/14`、`docs/18` |
| 端点手册 | 89 条端点机器可读清单，按服务端证据轴分级：**10 confirmed / 72 static / 3 routed / 0 unconfirmed / 2 absent / 2 business-error**（本页数字数自 `analysis/api/endpoint-catalog.json`）。`docs/24` 覆盖去重后 114 条路径 | `docs/24`、`analysis/api/endpoint-catalog.json`、`analysis/api/live-probe-results.json` |
| 定点跑会话 | 起跑→取点→判定→结束→上传全链路已还原（`sign` 可离线算；`isValidPoint` 是加权打分 > 65；轨迹只在 OBS `run_data` 里）。线上两处都实测堵死：`runModePolicy` 只回 `policy ∈ {0,1}`、`destinationRun/points` 带鉴权仍 404；可用的是 `distance/{minDistance}` | `docs/25`、`analysis/findings/2026-10-30-run-session.md`、`analysis/findings/2026-10-30-run-points-probe-authed.md` |
| 老师绑定 | 两条写接口调用形态钉死（`choose/class` 唯一 `@Body`；`cancel/class` 无参无 body）；`choose/class` 的 body 字段名被加固器抽成 native，静态不可恢复 | `docs/26`、`analysis/findings/2026-10-30-teacher-binding.md` |
| 客户端 | 0.2.0 两栏可跑（跑步 / 我的，老师与跑步记录在二级页）；真机冷启动自动登录成功，「我的老师」页 36 张卡片与 `GET api/v69/student/get/class` 逐条对齐，「我的」页与接口一致；跑完按官方链路（时间门控 → OBS → `save/record`）上传，演示构建不发请求；单测 486 条 / 62 个测试类全绿（2026-10-31 本机实跑 `--rerun-tasks`） | `client/README.md`、`client/docs/2026-10-31-release.md`、`analysis/findings/2026-10-30-client-live-e2e.md` |

## 目标信息

| 字段 | 值 |
| --- | --- |
| 包名 | `com.zjwh.android_wh_physicalfitness` |
| 版本 | `7.3.93` |
| versionCode | `407` |
| minSdk / targetSdk | 26 / 33 |
| ABI | `arm64-v8a`, `armeabi-v7a`, `armeabi` |
| 文件大小 | `330321806` 字节（约 315 MiB） |
| SHA-256 | `1eefb0bd81adb5af29ef701fd8f3daf53b926b76f4b2a057e62e195ba873b3c7` |
| 签名 | APK Signature Scheme v2/v3，证书 `CN=zjwh` |
| 证书 SHA-256 | `5c385520404ed86dd8aa6adf6c7b954662a5cb221ef79f3757a6b4c8003f101f` |

安装包未纳入 Git。`apk/base.apk` 只作为本地工作副本，重新获取方式见 `fetch-apk.sh`。

## 文档索引

`docs/` 下 00–27，一篇一行。注：缺 07 与 19（07 曾计划为「广告时序」，随去广告一起废弃；19 未使用）。

| 文档 | 讲什么 | 一句话结论 |
| --- | --- | --- |
| `docs/00-overview.md` | 应用身份、技术栈、加固、攻击面 | 双栈应用（Flutter + 原生），业务代码整体在易盾 NIS 壳里，静态 dex 只有 30 个类 |
| `docs/01-packing-and-shell.md` | 加固壳静态特征与脱壳现状 | `classes.dex` 71 MB 但 `class_defs_size=30`，jadx/apktool 只能看到壳，这是壳的性质而非工具失败 |
| `docs/02-ad-inventory.md` | **历史产物（去广告研究，已归档）** 广告 SDK 与组件清单 | 自研聚合层 `advertise.*` 下游接了十家左右 SDK；计数是 dex 字符串引用数，不等于实际类数 |
| `docs/03-ad-architecture.md` | **历史产物（去广告研究，已归档）** 广告聚合层结构 | `SplashActivity → SplashViewModel → AdvertiseControl.requestAdConfig → XYZAdConfigBean → provider` 的类名链，顺序未验证 |
| `docs/04-api-and-third-party-client.md` | 早期 API 面勘察与第三方客户端设想 | 主机名与路径清单来自字符串池；当时提的「第一版功能」已被 `docs/22`/`client/` 取代 |
| `docs/05-patch-strategies.md` | **历史产物（去广告研究，已归档）** 去广告路线取舍 | 运行时 hook 优于重打包（业务 dex 加密，改壳无意义），但这条路已放弃 |
| `docs/06-roadmap.md` | 当前真实进度与剩余工作 | 按「已交付 / 进行中 / 待做 / 明确不做」四段，每条指到文档或 findings |
| `docs/08-blackdex-android13.md` | BlackDex v3.2 的 Android 13 兼容修补 | 五处差异修完才能在 Waydroid/API 33 上用；最终脱壳没走 BlackDex，走的是 x86_64 AVD |
| `docs/09-arm64-avd.md` | 在 x86_64 主机上跑 ARM64 AVD 的尝试记录 | ARM64 AVD 在 x86_64 主机上跑不起来；替代路线是 x86_64 AVD + `libndk_translation` + `adb root` |
| `docs/09-dart-aot-api-map.md` | Dart AOT（`libapp.so`/`libflutter.so`）API 地图 | Flutter 侧只有 2 个跑步接口、没有登录；请求头/加密/签名全部由原生 `native_network_channel` 完成 |
| `docs/10-unpack-environment.md` | 易盾 NIS 脱壳环境验证（失败路线记录） | qemu/emulator 三条 ARM64 路线全部走不通；`classes.dex` 前 66,316 B 是完整壳 dex，后面 70 MB 是自定义容器 |
| `docs/11-ad-removal-plan.md` | **历史产物（去广告研究，已归档）** 基于静态证据的 Hook 计划 | 推荐的阻断顺序是 `AdActivity` → `AdManager` → provider → getter → SDK init；已随去广告放弃 |
| `docs/12-dex-extraction-and-auth.md` | 业务 dex 脱壳过程 | x86_64 AVD + libndk + `adb root` 从 `/proc/<pid>/mem` carve 出业务 dex，补回被抹的 4 字节 `dex\n` 头后校验通过 |
| `docs/13-netease-whitebox-and-licence.md` | 易盾白盒加密的放行条件 | 只认宿主 `sourceDir` 的签名块 + `assets/pic_error_78219.png`，因此 677 KB「许可证 APK」即可在第三方包里拿到真实密文 |
| `docs/14-login-contract.md` | `POST /api/v70100/login` 真实请求契约 | Basic 认证 + 整体密文 body；`loginType=1` 密码登录必须带同一次尝试的 `uuid`；`11307`/`10003` 两类失败都已解释 |
| `docs/15-native-salt-and-headersign.md` | 原生 salt 与 `headerSign` 输入格式 | `getSecretKey(5)` 是 `.data` 里的编译期常量，load 时由 `.init_array` 原地解码；主 REST 路径用 native salt，`&wh2016_swcampus` 只用于 lite 路径 |
| `docs/16-endpoint-coverage.md` | 只读端点手册（P0）+ 六个证据等级 + 字段表 | 89 条端点的判定方法与字段表都在这里；401 回显 path = 路由存在，404 与伪造路径同构 = 不存在 |
| `docs/17-location-and-run-contract.md` | 定位与跑步校验契约 + 客户端「定位」模块 | 只有高德 AMap；主坐标 GCJ-02；App 没有手写火星坐标公式；模拟定位照收不丢，交服务端判定 |
| `docs/18-geetest-automation.md` | GeeTest v4 滑块自动完成 | 纯 JS 不行（`isTrusted=false`），必须原生 `MotionEvent` + WebView；缺口靠 alpha 掩码与暗度相关找，真机 17/17 通过 |
| `docs/20-android-layer-reverse.md` | 业务层逆向总览（Android / dex） | dex 结构完好但 jadx 只吐 36.7% 的类（缺的是分 dex）；网络栈 4 个拦截器，`ApiCryptoPolicy` 的兜底是死逻辑 |
| `docs/21-native-layer-reverse.md` | 原生层逆向：三个 `.so` 的职责边界 | `libapp.so` 只拼请求不持密钥，`libnetseckit` 是白盒加密器，`libswsport.so` 只产 tokenSign 的 salt / 做 AES 与 MD5，三者互不调用 |
| `docs/22-client-minimal.md` | 极简客户端的页面 ↔ 端点 ↔ 实体对照 | 数据层直接按 `docs/23` 恢复的 entity 字段解码，不再逐 key 试容错；未确认项集中列在 §3 |
| `docs/23-entity-recovery.md` | `entity` 包的恢复 | 壳按阶段下发两份互不重叠的 dex 镜像（交集为 0），所以此前只拿到 16 个 entity 类；这次两块都 carve 到，补出 502 个 |
| `docs/24-api-reference.md` | 服务端 API 实现者手册（去重后 114 条路径） | 10 条 confirmed 端点带真实响应与单位；跨域、跑步会话、写操作三块仍未解决，逐条列了未测原因 |
| `docs/25-run-session-contract.md` | 定点跑会话契约（起跑→取点→判定→结束→上传） | `policy==2` 走 `RunEndStartViewModel`；`sign` 可离线算；10137 的成因里 `sign=""` 必然错，`runec=""` 可排除 |
| `docs/26-teacher-binding-contract.md` | 选老师 / 绑班级两条写接口的完整契约 | 调用形态钉死，但 `choose/class` 的 body 字段名被抽成 native 空桩，任何 `{"cid":…,"mid":…}` 实现都必须先动态验证 |
| `docs/27-run-mode-availability.md` | 定点跑可用性：`policy` 下发与取点路由的实测结论 | 服务端不下发 `policy=2`、`destinationRun/points` 带鉴权仍 404；能走的是随机/顺序跑 `distance/{d}` |

## `analysis/` 目录说明

| 目录 | 内容 | 是否入库 |
| --- | --- | --- |
| `analysis/api/` | `endpoint-catalog.json`（89 条端点，机器可读）、`endpoint-relations.json`（跨界关系）、`live-probe-results.json`（真实账号 16 case 结果）、`probe-specs/`（探针输入）、`probe-out/<时间戳>/`（探针原始 `.http.txt`） | 入库 |
| `analysis/findings/` | 按日期的证据记录（2026-10-29 / 2026-10-30 各一份），文档里的「证据 §N」都指这里 | 入库 |
| `analysis/jadx/`、`analysis/jadx-business/`、`analysis/jadx-netease/`、`analysis/jadx-entity/` | jadx 反编译输出（壳 / 业务 / 易盾 SDK / entity 镜像） | 不入库，需本地重建 |
| `analysis/apktool/` | apktool 解包（manifest、资源、原生库） | 不入库 |
| `analysis/dump/` | 脱壳产物：`business.dex`、`business-entity.dex`、`netease-sdk.dex`、`classes.dex`、Blutter 全量输出 | 不入库 |
| `analysis/native/` | `lib/`（抽出的 `.so`，约 108 MB）、`work/`（分析脚本 + `venv/`、`ghidra/` 本地环境）、`reports/`（readelf、反汇编、Unicorn 模拟、设备探针的原始输出） | `reports/` 与脚本入库；`lib/`、`work/venv`、`work/ghidra` 不应入库 |
| `analysis/strings/` | dex / `libapp` 字符串表、SDK 前缀、端点、主机清单 | 大文件单列在 `.gitignore`，其余入库 |
| `analysis/recon/` | badging、manifest 树、组件计数、zip 清单 | 入库 |
| `analysis/libs/`、`analysis/extracts/`、`analysis/dynamic/`、`analysis/network/` | 抽出的库、内存段片段、动态观测与抓包的临时目录 | 不入库 |

## 快速开始

环境自检与解包：

```bash
./tools/env-check.sh
./fetch-apk.sh /path/to/base.apk
./tools/unpack.sh
./tools/scan.sh
```

### 构建客户端

演示模式（不需要服务器，可完整点击）：

```bash
cd client
./gradlew assembleDebug
```

Live 模式（必须显式给 HTTPS Base URL，脚本会把易盾 SDK dex 合进 APK 并重签）：

```bash
cd client
./build-with-sdk.sh assembleDebug \
  -PSPORTS_WORLD_API_BASE_URL=https://run.gxapp.iydsj.com
# 产物：client/build/sdk-out/app-debug-sdk.apk
```

`build-with-sdk.sh` 会检查 `BuildConfig.SPORTS_WORLD_API_BASE_URL` 是否真的写进了包，也会打印哪些 ABI 带 `libnetseckit`。包里没有这个 so 的 ABI 上 Live 模式不可用（Demo 不受影响）。

### 跑单测

```bash
cd client
./gradlew :app:testDebugUnitTest        # 340 tests / 44 classes，全绿为基线
./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug   # 一次跑全
```

### 真机跑 EndpointProbe

探针内置在 debug 客户端里（`client/app/src/main/java/com/campusrun/client/data/api/EndpointProbe.kt`），吃手机上一个 `probe.json`：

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

### 过滑块

滑块不需要手工操作：登录流程里 `checkGeeUse` 返回 `data=true` 时，客户端自己拉起 `GeeTestActivity`（自建 WebView 承载官方 `gt4-index.html`），用原生 `MotionEvent` 拖动、按 slice 实时位置闭环逼近缺口，成功后回填 `geevalidate` 并继续登录。实现与调参见 `docs/18`，实验数据见 `analysis/findings/2026-10-30-geetest.md`。

## 已知限制

1. **定点跑两条路都堵死**。①`POST /api/v560/get/destinationRun/points` **线上不存在（`absent`）**：8 个路径变体全部 404，且**带真 token + 真 `sign` 复现同一 404**（同轮其它 case 全 200），伪造路径 404 与它逐字段同形 → 不是鉴权、不是缺 `sign`；原 app 的 `type==3` 确实走这条且**无回退**。②`POST api/v70103/runModePolicy` 线上 `runMode 0–9` 只回 `policy ∈ {0,1}`、`runAreaModels` 恒 `null`，**服务端当前根本不下发 `policy=2`**。catalog 已把该条由 `unconfirmed` 改判 `absent`。详见 `analysis/findings/2026-10-30-run-points-probe-authed.md` §B.2/§C.2/§D。
2. **`POST /api/v560/get/{key}/distance/{distance}` 可用，前提是 `sign` 对**。第一轮 10137 的唯一变量就是 `sign`：真 `sign` → **200/10000 并返回 5 个点**，空 `sign` 或"用别条 path 的 `sign`"都 10137；`runAreaId` 取 `-1`/`0`、`uuid=""` 均不影响。catalog 保持 `business-error`（真实样本里仍见过 10137）。注意同一账号 **5 分钟内最多取 3 次点**，第 4 次回 `10603`。
3. **写操作一条都没实测**。`choose/class`、`cancel/class` 只有静态契约（`docs/26`），`choose/class` 的 body 字段名静态不可恢复。
4. **`message/allUnreadNum` 跨域未测**。该端点在 discovery 域，探针的 base URL 固定为 run 域，只能测到路由存在。
5. **x86_64 没有 `libnetseckit`**。白盒 SDK 只带 `arm64-v8a`/`armeabi-v7a`，x86_64 模拟器上 Live 模式（`headerSign`）不可用，只能跑 Demo。

## 证据口径

文档里区分几类说法：

- **已确认（confirmed）**：直接来自 APK、manifest、dex 头、字符串表、反汇编、本机命令输出，或有真实请求/响应（HTTP 200 + `error=10000`）。
- **高置信推断（likely）**：类名、方法名、字段名齐全，但方法体或服务端实现尚未看到。
- **待验证（unconfirmed）**：只有命名或调用链线索，需要动态 hook、抓包或服务端确认。

端点清单另用服务端证据轴分级（`confirmed` / `business-error` / `routed` / `absent` / `static` / `unconfirmed`），定义见 `analysis/api/endpoint-catalog.json` 的 `confidence_axis` 字段与 `docs/24` §0。`analysis/strings/` 下的 SDK 计数是 dex 字符串表里的类描述符引用数，不等于实际类数。
