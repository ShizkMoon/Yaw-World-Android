# 路线图

## P0：拿到业务 dex

目标：得到 `class_defs_size` 远大于 30 的 dex，并能用 jadx 打开 `AdvertiseControl`。

任务：

- 在 ARM64 真机上准备 `frida-server`（arm64）与 `frida-dexdump`；
- 冷启动应用后 dump；
- 如果 Frida 不行，改用 BlackDex；
- 把 dump 放到 `analysis/dump/`，不要提交；
- 记录工具版本、设备、系统、失败日志。

验收：

```text
jadx 能打开 com.zjwh.android_wh_physicalfitness.advertise.AdvertiseControl
能看到 requestAdConfig 的方法体
能看到 XYZAdConfigBean 的构造与 getter
```

## P1：确认广告链路

目标：画出真实的启动广告时序。

任务：

- 在 `SplashActivity`、`SplashViewModel`、`AdvertiseControl`、`AdManager` 下断点或打日志；
- 记录 `requestAdConfig` 的请求 URL、响应 JSON、回调线程；
- 记录 `XYZAdConfigBean` 各字段的实际值；
- 确认 `AdvOnOff` 是按广告位还是全局；
- 确认 `WhiteTeacher` 的判定依据。

产出：

```text
docs/07-ad-flow-verified.md
analysis/findings/<date>-ad-flow.md
```

## P2：Frida 去广告原型

目标：不改 APK，冷启动无开屏广告，主流程正常。

任务：

- 用 `enumerate-ads.js` 拿到真实方法签名；
- 在 `block-ads.js` 里补目标；
- 先只关开屏，再关 banner，再关信息流；
- 记录每次改动后的崩溃/空白/卡顿。

验收：

- 冷启动 10 次，0 次开屏广告；
- 首页、跑步记录、我的、登录均正常；
- 无广告 SDK 初始化崩溃。

## P3：LSPosed 模块

目标：把 Frida 原型固化成可开关的模块。

任务：

- 建立 `patches/lsposed/` Gradle 工程；
- 提供总开关与按广告位开关；
- 提供日志级别；
- 适配应用版本号，版本不匹配时默认只观察不阻断。

## P4：第三方客户端 MVP

目标：只读客户端，不包含广告与推送。

任务：

- 抓包确认登录与 token；
- 实现用户信息、跑步记录、首页；
- 处理证书与请求头；
- 不实现上传跑步记录。

## 待定

- 是否值得做桌面端（Flutter desktop / Tauri）；
- 是否要把广告配置做成可视化开关；
- 是否要跟踪多个应用版本做 hook 兼容层。

