---
name: real-device-iqoo-debug
description: iQOO 真机（V2061A）取代模拟器做联调：无网共享方案（adb reverse + core 显式代理）、安装脚本、mod 缓存坑
updated: 2026-12-06
---

# iQOO 真机联调（取代模拟器）

2026-12-06 起调试统一用 iQOO 真机（serial `GQM7IZ4HRWBAFAMF`，V2061A，arm64-v8a），不再用 x86_64 模拟器——电脑硬盘吃紧，模拟器镜像可删（AVD `yaw-world-test` 与系统镜像不再需要）。`jniLibs/x86_64/libprotocol.so` 已删，`abiFilters` 两个 build type 只剩 arm64-v8a。

## 安装

- OriginOS 安装确认弹窗用 `D:\Projects\phoneFlashing\adb-install-auto.sh`（uiautomator dump 勾选 + 点继续安装），`ADB_SERIAL=GQM7IZ4HRWBAFAMF bash adb-install-auto.sh <apk>`。装完回读 `pm dump` 的 `primaryCpuAbi=arm64-v8a` 与 `lastUpdateTime` 确认。

## 无网真机共享电脑网络（core 的 HTTP 全走这里）

手机没插卡没 WiFi；浏览器能上网是因为走 Android Java 网络栈（认 `settings put global http_proxy`），**core 的 ureq 读不到这两者**——Rust 层不读 Android 代理设置，应用进程也没有环境变量。唯一通路：

1. 电脑代理监听 `0.0.0.0:7897`（本机实测，Clash 类工具默认只听 127.0.0.1 时 adb reverse 也能通，因为 reverse 是 adb 隧道不是局域网转发）。
2. `adb -s GQM7IZ4HRWBAFAMF reverse tcp:3128 tcp:7897`（每次重连 USB 后要重设）。
3. `settings put global http_proxy 127.0.0.1:3128`——只影响 Java 栈（浏览器、WebView 构成的 GeeTest），对 core 无效但顺手设了无害。
4. core 侧：`files/overrides.json` 写 `{"proxy":"127.0.0.1:3128"}`，`DebugOverrides.proxyUrl()` 在装配时调 `NativeCore.setHttpProxy`（2026-12-06 新增 JNI 入口，`http.rs` 的 `set_proxy_url` 进程级全局，ureq `Proxy` 走 HTTP CONNECT）。清空/删字段 = 直连。

overrides.json 是外挂调试文件，凭据与代理都只落设备不进仓库。

## mod 缓存两处坑（2026-12-06 修）

- `SchoolModSource.cachedPick` 校验字段曾写死 `"rules"`——mod 文档 2026-12-05 已改名 `policy`（c918ee6），旧校验会把任何好缓存判废删掉。教训：**改名提交漏改字符串探针**，`git grep '"rules"'` 当时能抓到。
- `download()` 写缓存前没 `mkdirs()`，`files/school-mods/` 不存在时 `writeText` 抛 `FileNotFoundException … ENOENT`，原始异常消息被 `SchoolModState` 原样上屏——下载明明成功却报「文件不存在」。缓存目录创建放 `download()` 里，别依赖调用方。
- 真机日志看 app 内环：`adb shell run-as gh.shizkmoon.yawworld.debug cat files/logs/full-1.log`（DiagnosticsLog 走 `Log.isLoggable` 门，logcat 默认看不到 INFO；`files/diagnostics/recent.log` 与 `files/logs/full-1.log` 才是全量）。要看 debug 级 tag 先 `setprop persist.log.tag.<TAG> INFO` 再重启 app。

## 服务器限频

`fivePoint{distance,key}` 5 分钟窗口最多 3 次，超了返回「您在前5分钟内获取点位已达到3次…」。真机反复重装验证时会撞上，等窗口过去再点刷新，不是代码问题。

## 与 [[emulator-debugging]] 的关系

模拟器条目里的 adb/包名/真机验收坑仍适用；MIUI 章节对 OriginOS 同样参考（弹窗 resource-id 不同，以脚本为准）。
