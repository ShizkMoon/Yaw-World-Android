# Windows 开发环境路线：脱壳重取、签名模拟、上传链对齐（2026-11-17）

> 运行环境：Android 手机（一期）→ Android/Wear 手表 → RTOS 手表。
> 开发环境：Windows 11 x86_64。运动核心跨平台，Android 是第一个宿主。

## 0. 背景与约束

- 工作机从 Linux/NixOS 换成 Windows 11 x86_64，无 ARM 真机。
- APK 与脱壳产物随旧机器丢失（全在 .gitignore），已从公开渠道重新下载：
  - `apk/base.apk` = 7.4.01 (build 409)，sha256 `59d8fd591516901cd2f5c312e10bcddb6fc22e253d8aa98bb0d1e67a3c7bde61`（apk101 渠道，应用市场最新版）
  - `apk/7.3.80-402.apk` = 7.3.80 (build 402)，sha256 `eda031d7a495698d51b604cca9014c49e191ba443b640073c320aec093d58211`（cr173 渠道，对照用）
  - 原分析对象 7.3.93 (build 407) 未找到干净直链；两版结构一致（NIS 壳 30 wrapper 类、libswsport/libnetseckit-4.2.4/libdeepknow-lib/libnesec 均在）。7.4.01 `libswsport.so` 导出表与 docs/15 记录的 7.3.93 完全一致（`getSecretKey` @0x1198c、五个导出同址）。
- 服务端契约不变（同一 API 域 `run.gxapp.iydsj.com`），但 jadx 类名/行号会漂移，所有 docs 里的 `file:line` 引用对 7.4.01 需重新生成。
- 目标：第三方客户端，部署目标是 **Android 手机**（第一阶段），后续 Android 手表与 RTOS 手表；跑完模拟一次跑步并上传，服务端无法区分它与官方客户端。**开发/分析/签名模拟环境限定 Windows**——工具链必须在 Windows 上跑得起来；运动核心（轨迹生成、配速、点位判定、上报包构造）做成跨平台库，Android 只是它的第一个宿主。
- 调研依据：同包名公开脱壳仓库 `sunguooli/yidun-shell-unpack-lab`（2026-11-03，样本 7.3.61）已实测：frida 在这壳上活不过 3 秒（4 条检测通道 + 内联 svc 自杀），但零注入 `/proc/<pid>/mem` dump 可行——这与本仓库 docs/12 的路线一致（不碰 frida）。

## 1. 总体路线

```mermaid
flowchart TD
    A["Phase A: x86_64 AVD + libndk_translation 零注入 dump 7.4.01 业务 dex"] --> B["Phase B: jadx 重出 7.4.01 上传链逐字段复核"]
    C["Phase C: unidbg 签名服务 libswsport / libnetseckit / libdeepknow"] --> D["Phase D: 跨平台核心 + Android 客户端"]
    B --> D
    E["已有探针抓包 analysis/api/probe-out + docs 契约"] --> B
    E --> C
```

A 与 C 互不依赖，并行；B 等 A；D 等 B+C。

## 2. Phase A — 模拟器环境 + dex 重取（worker-a）

复刻 docs/12 的成功路径，环境换 Windows：

1. sdkmanager 装 emulator、platform-tools（已有）、system-images;android-36;google_apis;x86_64（或最接近的可下 API）。镜像必须含 /system/lib64/libndk_translation.so——google_apis x86_64 镜像自带。
2. 建 AVD（参照 CampusRun_API36 配置：userdebug/google_apis 才有 adb root）。
3. adb root 验证 → 安装 7.4.01 → 启动到业务界面（隐私协议弹窗即可，不必登录）。
4. 零注入 dump：pidof → cat /proc/<pid>/maps 找 038\0 开头匿名段 → dd 拉段 → 补 dex\n → 校验 file_size/adler32（tools/dexdump/scanner.go 或手工）。
5. jadx 1.5.6 解出 analysis/jadx-business/、analysis/jadx-entity/（gitignore 内，不入库）。
6. 验收：business.dex class_defs > 8000、含 com.zjwh...mvi.sport.BaseRunPImpl、jadx 能开 UploadFormatEntity 方法体。

风险与回退：Windows emulator 需 WHPX/Hyper-V；若 API36 镜像无 libndk_translation 或 app 跑不起来，回退 BlueStacks 5（root 可开 + libndk）同法 dump；再退才是 qemu-user/unidbg 直接跑壳逻辑（工作量最大）。

## 3. Phase B — 7.4.01 上传链复核（worker-b，依赖 A）

在 7.4.01 jadx 输出上重跑 findings 的关键对账，产出 diff 报告 analysis/findings/2026-11-XX-7401-parity.md：

1. UploadFormatEntity 45 键集合与取值来源（对照 2026-11-02-upload-body-parity.md 的表）。
2. UploadSignEntity 31 字段与 sign 输入拼法。
3. headerSign 输入/输出、tokenSign salt 链（SportJniUtils.getSecretKey(5) 调用点、R.string.md5_sign_salt 资源值）。
4. 跑步链入口：policy 分发、finishSport/getSportRecord/uploadRecord/uploadObs 方法是否仍 native 化、Presenter/ViewModel 取舍结论是否成立。
5. com.geetest.core.GeeGuard 是否仍缺席；emitSenseData/isSessionIdPause 调用点。
6. 端点清单：save/record、obs/temporary/url、getserver/gmttime、getGeoFenceForRun、campus/zonelist、login 的 URL 版本号与注解。

验收：每结论带 jadx-xxx/sources/...:line 或 .so 地址，差异项单独成表。

## 4. Phase C — unidbg 签名服务（worker-c，与 A 并行）

目标：在 Windows JVM 里直接跑 APK 的 arm64 .so，产出签名所需的全部原生计算结果，替代真机。

已抽出的 .so：analysis/libs/lib/arm64-v8a/{libswsport,libnetseckit-4.2.4,libdeepknow-lib,libnesec}.so

里程碑：

1. unidbg 环境（Java 21 + unidbg-android 依赖，Gradle/Maven 拉包；无 maven 就下 release jar 手搭 classpath）。
2. libswsport.so 先跑通：getSecretKey(5) 应返回 2slhe02lsfiwowlcixisla_sls-_slaor（docs/15 已证值）——这一步验证 unidbg 链路可行性，决定后续投入量级。
3. libnetseckit-4.2.4.so：headerSign（1568 字节输出）与 tokenSign 相关导出。需要补的 JNI/系统 stub：Context.getPackageName、Build.MODEL/BRAND、TelephonyManager、Settings.Secure、PackageManager signature——逐个补，unidbg 社区有现成模板。
4. libdeepknow-lib.so（GeeGuard）：emitSenseData/getEeToken/submitReceipt 等价导出；若初始化需要网络回传，先记录可达边界。
5. 产出：一个可复用的 JVM 签名服务 jar（HTTP 或 stdio 接口），输入 (url, body, headers)，输出 (tokenSign, headerSign, eeToken)。

验收：getSecretKey(5) 返回值正确；headerSign 输出格式与 probe-out 里 <len=1568> 一致；所有补的 stub 列清单。

## 5. Phase D — 客户端落地（依赖 B+C）

宿主分层：**运动核心跨平台**，外壳分端。

- 核心层（跨平台，Kotlin Multiplatform 或 Rust/C++ 静态库）：轨迹生成、5 s 采样、10 s 行聚合、配速/距离/卡路里计算、点位判定、45 键正文与 31 字段签名的构造、时序门控。所有平台相关输入（位置源、传感器、存储、网络）走接口注入——手机上接 Android LocationManager/SensorManager，手表上接 Wear Health Services / RTOS 传感器，模拟数据走同一接口。
- 签名层：C 阶段产出的 unidbg 签名服务在开发期放 Windows 本地（HTTP/stdio）；部署期两条路选一——(a) 手机端直接调 APK 抽出的 .so（libswsport 是 arm64，Android 手机原生能加载，只是要喂 Context），(b) 签名逻辑静态还原后纯 Kotlin/C 实现。(a) 快，(b) 干净且能上 RTOS。建议先 (a) 后 (b)。
- Android 手机端（第一阶段）：现有 client/ Kotlin 工程继续演进，网络层换成「核心层输出 + 签名层签名」，轨迹源接入「真实 GPS / 模拟轨迹」可切换。
- Android 手表（Wear OS，第二阶段）：同一核心 + 手表侧定位/心率。
- RTOS 手表（第三阶段）：核心层若为 Rust/C 可直接移植；RTOS 侧网络走蓝牙网关或直接 LTE，签名用 (b) 的纯实现——RTOS 上跑不了 .so。

第一阶段功能按 findings 全部对齐：

- 登录链：Basic auth /api/v70100/login + GeeTest gt4（docs/18 自动化方案）。
- 公共头全集：DeviceId/appVersion/osType/timeStamp/nonce/tokenSign/headerSign/CustomDeviceId/IMEI/androidId/appInstallTime/appUpdateTime/blMac/cpuModel/deviceName/isRoot/logicPixel/osVersion/physicPixel/wifiMac——按 probe-out 的字段清单造值（固定一台虚拟小米的设备画像）。
- 跑链：policy/zonelist/geofence 拉取 → 围栏内打点轨迹生成（5 s 采样、10 s 行、配速分布、calorie 分段——findings 2026-11-02 系列全有）→ gmttime 门 → OBS 凭证 → OBS PUT → GeeGuard 等待门（按官方时序）→ save/record。
- 点位数据：probe-out 里已有围栏与点位（geofence-run 的 37 点多边形、zonelist）；夜间无法实测新点位就用已有数据生成合规轨迹。
- 风控对齐：>30 s 且 >=100 m 才上传、state=1、unauthorized 值、speedPerTenSec/stepsPerTenSec 为空等全部沿用 findings 结论。

验收：Android 手机上一次合规跑上传返回 error=10000（或官方同等成功码），且能解释每个字段来源；核心层有非 Android 的可执行测试（JVM 单测直接跑）。

## 6. 时间盒

| Phase | 预计 | 卡点 |
| --- | --- | --- |
| A | 2-4 h | 镜像下载 1.5 GB、AVD 启动、libndk_translation 兼容 |
| B | 2-3 h | jadx 跑 30 min+、对照 |
| C | 4-10 h | unidbg stub 数量未知，libnetseckit 可能缠人 |
| D | 2-4 天 | 核心层抽象 + 字段对齐工程量大但全是已知；手表端另算 |
