# 应用概览

## 身份

| 字段 | 值 |
| --- | --- |
| 应用名 | 运动世界（用户常称运动世界校园） |
| 包名 | `com.zjwh.android_wh_physicalfitness` |
| 版本 | 7.3.93 / versionCode 407 |
| 开发者（应用宝页面） | 浙江万航信息科技有限公司 |
| 启动入口 | `com.zjwh.android_wh_physicalfitness.mvi.splash.SplashActivity` |
| 最低系统 | Android 8.0（API 26） |
| 目标系统 | Android 13（API 33） |

## 技术栈

应用是双栈结构，不是纯 Flutter，也不是纯原生：

- Flutter：`lib/arm64-v8a/libflutter.so`、`lib/arm64-v8a/libapp.so`、`assets/flutter_assets/`。
- 原生 Android：329 个 activity、60 个 service、20 个 receiver、31 个 provider。
- Kotlin MVI：dex 字符串表中出现大量 `com.zjwh.android_wh_physicalfitness.mvi.*` 类。
- 原生库：高德导航/定位、FFmpeg、TensorFlow Lite、SQLCipher、Flutter 引擎等。
- 推送与统计：友盟、个推、小米/华为/OPPO/vivo/荣耀推送、Bugly、MSA/OAID。
- 广告：自研聚合层 `advertise.*`，下游接入至少 10 家广告或广告相关 SDK。

Flutter 侧的 Dart 包路径显示源码目录名为 `sportworld_flutter`，例如：

```text
package:sportworld_flutter/api/user/profile_background_image_upload_api.dart
package:sportworld_flutter/base/network/obs/obs_image_upload_service.dart
```

## 加固

APK 使用网易易盾 NIS 外壳：

- `AndroidManifest.xml` 的 `application` 指向 `com.netease.nis.wrapper.MyApplication`。
- `classes.dex` 的 `class_defs_size` 只有 30，正常业务类全部不在静态 dex 中。
- 壳库包括 `libnesec.so`、`libnetseckit-4.2.4.so`、`libnesec-x86.so`。
- 壳类 `MyApplication` 在 `attachBaseContext` 中加载 native 库，并通过 `MyJni` 接管应用初始化。

因此，任何「直接 jadx 看业务代码」的尝试都会只看到壳。详细证据见 `01-packing-and-shell.md`。

## 攻击面

**历史**分析（含已归档的去广告研究）曾围绕四处；当前攻击面以 `docs/24`（端点手册）与 `docs/25`（跑步会话契约）为准：

1. ~~广告聚合层~~：`advertise.AdvertiseControl`、`AdManager`、`AdMatchStrategyResolver` 与各 provider。（已归档）
2. ~~服务端广告配置~~：`XYZAdConfigBean` 及其 `AdvOnOff` / `WhiteTeacher` 字段。（已归档）
3. ~~广告 SDK 自身~~：穿山甲、广点通、快手、百度、天目、AdGain、YFAN、华为、小米、京东。（已归档）
4. 业务 API：`*.iydsj.com` 下的用户、跑步、社区、赛事、消息、上传接口 —— 这条仍是现行攻击面，清单见 `docs/24`。

## 当前分析边界

本仓库只处理静态可见信息和本机运行时观察。没有账号凭据、没有服务端密钥、没有绕过跑步校验的实现。第三方客户端部分只整理 API 面和工程结构，不包含自动化刷跑或伪造定位。

## 当前产物清单（2026-10-30）

本文写于项目早期，当时的重点是广告。项目现在的定位是「逆向分析 + 第三方极简客户端」，
去广告已不在交付范围（`docs/archive/02`、`docs/archive/03`、`docs/archive/05`、`docs/archive/11` 作历史归档）。
当前实际产物如下，细节见 [`../README.md`](../README.md) 与 [`06-roadmap.md`](06-roadmap.md)。

| 产物 | 位置 | 说明 |
| --- | --- | --- |
| 脱壳 dex | `analysis/dump/` | 业务 dex 8,838 class_defs、entity 镜像 502 个类、易盾 SDK dex；均不入库 |
| 业务层 / 原生层逆向 | `docs/20`、`docs/21` | 七层摊平 + 三个 `.so` 的职责边界 |
| Dart AOT 地图 | `docs/09-dart-aot-api-map.md` | 1103 个 asm；Flutter 侧无登录、无选课 |
| 登录 / 滑块 | `docs/14`、`docs/18` | 契约钉死；滑块真机 17/17 |
| 端点手册 | `docs/24`、`analysis/api/endpoint-catalog.json` | 89 条分级（10 confirmed / 72 static / 3 routed / 0 unconfirmed / 2 absent / 2 business-error；数自 catalog，日期 2026-10-30），手册覆盖去重后 114 条 |
| 定点跑 / 老师绑定 | `docs/25`、`docs/26` | 会话契约 + 两条写接口契约 |
| 第三方客户端 | `client/`、`docs/22` | Kotlin + Compose MD3；真机 Live 验收通过，单测 331 条 / 43 类 |

