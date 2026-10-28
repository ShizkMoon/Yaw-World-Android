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

分析或去广告主要围绕四处：

1. 广告聚合层：`advertise.AdvertiseControl`、`AdManager`、`AdMatchStrategyResolver` 与各 provider。
2. 服务端广告配置：`XYZAdConfigBean` 及其 `AdvOnOff` / `WhiteTeacher` 字段。
3. 广告 SDK 自身：穿山甲、广点通、快手、百度、天目、AdGain、YFAN、华为、小米、京东。
4. 业务 API：`*.iydsj.com` 下的用户、跑步、社区、赛事、消息、上传接口。

## 当前分析边界

本仓库只处理静态可见信息和本机运行时观察。没有账号凭据、没有服务端密钥、没有绕过跑步校验的实现。第三方客户端部分只整理 API 面和工程结构，不包含自动化刷跑或伪造定位。

