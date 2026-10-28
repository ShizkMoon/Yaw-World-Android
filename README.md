# 运动世界校园 Android 分析与去广告研究

目标安装包是 `com.zjwh.android_wh_physicalfitness`（应用标签「运动世界」，通常也称「运动世界校园」）。本仓库记录安装包元数据、加固壳特征、广告 SDK 清单、广告聚合层结构，以及去广告和第三方客户端的可行路线。

## 当前状态

| 项目 | 状态 |
| --- | --- |
| 安装包归档与校验 | 已完成 |
| Manifest / 组件 / ABI 勘察 | 已完成 |
| 广告 SDK 与聚合层清单 | 已完成（基于 dex 字符串表） |
| 网易易盾壳识别 | 已确认 |
| 业务 dex 脱壳 | 未完成 |
| 运行时去广告脚本 | 已提供探针与阻断脚本，待真机验证 |
| 重打包去广告 | 暂不可行，原因见 `docs/05-patch-strategies.md` |
| 第三方客户端 | API 面已列出，尚未实现 |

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

## 第一轮结论

1. 这是 Flutter + 原生 Android 混合应用：`assets/flutter_assets/`、`libapp.so` 与 `libflutter.so` 存在，同时有 329 个 activity、60 个 service、31 个 provider。
2. 业务代码被网易易盾（netease nis）整体加固。`classes.dex` 名义上有 71 MB，但 `class_defs_size = 30`，jadx 只能看到 `com.netease.nis.wrapper.*` 和极少量辅助类。
3. 广告不是单一 SDK，而是自研聚合层 `com.zjwh.android_wh_physicalfitness.advertise.*`，下游至少接入穿山甲、广点通、快手、百度、天目、AdGain、YFAN、华为、小米 Mimo、京东等 SDK。
4. 应用侧存在 `XYZAdConfigBean` 与 `AdvertiseControl.requestAdConfig`，从命名看配置由服务端下发，`AdvOnOff`、`WhiteTeacher`、`ExpiredOpenScreen`、`IndexScreen`、`ReturnIndexScreen`、`RunScreen`、`MinePageAd` 控制各广告位。这比逐个杀 SDK 更适合作为去广告切入点（待抓包确认）。
5. Waydroid（Android 13 + libndk）可以启动应用，但 Frida 17.19 在 arm64 翻译进程上 attach 会关闭连接，1 GB ART 堆扫描也未找到完整 dex。脱壳需要在真 ARM64 手机上做，或改用 BlackDex 一类工具。

## 三条路线

| 路线 | 思路 | 现状 | 风险 |
| --- | --- | --- | --- |
| 运行时去广告 | LSPosed / Frida hook 聚合层与 SDK 初始化 | 推荐，脚本已起步 | 需要 root 或 LSPosed；类签名待脱壳确认 |
| 重打包 | apktool 改 smali 后重签 | 暂不可行 | 业务 dex 加密，改壳无意义；重签可能触发校验 |
| 第三方客户端 | 直接复用服务端 API | 可行但工作量大 | 登录、签名、设备指纹、TLS 都要复现 |

## 快速开始

```bash
./tools/env-check.sh
./fetch-apk.sh /path/to/base.apk
./tools/unpack.sh
./tools/scan.sh
```

脱壳需要一台 ARM64 真机（或能正常注入的 arm64 环境）：

```bash
./tools/dump-dex.sh
```

运行时观察：

```bash
frida -U -f com.zjwh.android_wh_physicalfitness -l tools/frida/enumerate-ads.js
frida -U -f com.zjwh.android_wh_physicalfitness -l tools/frida/block-ads.js
```

## 目录

```text
apk/                     本地 APK（不入库）
analysis/
  recon/                 badging、manifest 树、组件计数、zip 清单
  strings/               dex / libapp 字符串、SDK 前缀、端点
  findings/              按日期的证据记录
  jadx/                  jadx 输出（不入库）
  apktool/               apktool 输出（不入库）
  libs/                  抽出的 arm64 native libs（不入库）
  dump/                  脱壳输出（不入库）
docs/                    分析文档与路线
tools/                   unpack / scan / dump / build / verify
tools/frida/             运行时探针与阻断脚本
patches/                 补丁候选与验证状态
```

## 证据口径

文档里区分三类说法：

- **已确认**：直接来自 APK、manifest、dex 头、字符串表或本机命令输出。
- **高置信推断**：类名、方法名、字段名齐全，但方法体尚未看到。
- **待验证**：只有命名或调用链线索，需要脱壳后读代码或真机 hook 确认。

`analysis/strings/` 下的 SDK 计数是 dex 字符串表中的类描述符引用数，不等于实际类数，也不能单独证明某 SDK 在运行时一定初始化。

