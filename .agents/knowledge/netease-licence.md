---
name: netease-licence
description: 易盾白盒 SecruityInfo 可直接复用：放行条件、677 KB 许可证包构成、身份伪装六项、信封行为、Android 17 接口回避
updated: 2026-11-30
---

# 易盾白盒与许可证包

`com.netease.NetSecKit.interfacejni.SecruityInfo` 可以**直接在第三方 App 里复用**：不需要 root、不需要原包名、不需要 Frida。

## 放行条件（契约）

SDK 判定宿主是否合法只做三件事：

1. 只回调一个 Java 方法——`Context.getApplicationInfo()`（AssetManager 从未被调用）；
2. 自己打开 `ApplicationInfo.sourceDir` 指向的 zip，读 **APK Signing Block** 里的签名证书；
3. 按名字取 `assets/pic_error_78219.png` 做模糊内容校验。

排除矩阵（对照实验确认不校验的东西）：debuggable、内存 dex 加载方式、targetSdk/版本号、包名单独改、libndk 翻译层、APK 整体哈希（改中间 1 字节/清零 20 MB 都能过）、中央目录、文件尺寸。

## 最小许可证包：677 KB

650 个 assets 条目二分删除定位到唯一必需资源 `assets/pic_error_78219.png`。合成包验证：仅该资源 + 官方签名块 = PASS（677 KB）；改名 FAIL（名字固定）、同尺寸全零 FAIL（内容参与校验）、真内容翻 1 字节 / 截短 1 字节 PASS（校验是模糊的）、随机内容 FAIL。**结论：必须带官方原样的这一个资源。**

`tools/make-license.sh`（已随 2026-11-28 逆向工具退役删除）曾从 330 MB 原包裁出这份许可证 APK。没有许可证文件时 `whitebox ready=false`，请求不带 `headerSign`，UI 不假装成功。

## 身份伪装范围（六项）

| 项 | 伪装成 |
| --- | --- |
| `ApplicationInfo.sourceDir` / `publicSourceDir` | 许可证 APK |
| `ApplicationInfo.packageName` / `processName` / `dataDir` / `Context.getPackageName()` | `com.zjwh.android_wh_physicalfitness` |
| `nativeLibraryDir` | **保持真实值**（SDK 从自己的 APK 里加载 `.so`） |

客户端因此可以保留自己的 `applicationId`，不必与官方 App 抢包名。

## 信封行为

同一明文两次加密：`d`/`h` 相同（确定性）、`k` 每次不同（key wrap 带随机数）——所以 headerSign **不能做固定期望值断言**。`p:"101"` 固定、`t` = 通道号（应用层只用通道 0）。

## Android 17 上的接口回避

`getCheckValue()` / `getFingerPrint()` 会去取 WiFi 信息，在 Android 17 上 SIGSEGV（SDK 兼容性 bug）。`headerSign` 用不到这两个接口，**不调用即可**。

## 服务端接受度（已实测确认）

客户端自生成的 `headerSign` 被网关接受：`login` / `user/info` / `student/get/class` / `recordssummary` 全 200/10000（2026-10-30 真机 live）。缺签名时网关回 **200 + 空体**——空 200 不是业务成功，这个对照是排查网关行为的基本判据（另见 [[server-behavior]]）。

**NeteaseCipher 的预检已删**（假阴性根因）：`extractNativeLibs=false` 的包在 Android 14+ 上 `nativeLibraryDir` 恒为空目录，「列目录找 `*netseckit*`」的预检必然假阴性（原版 app 同样为空）。现行设计 = 无预检、直接加载、catch `UnsatisfiedLinkError` 降级 null、失败打一行日志。**现在信封链走 Rust core，`NeteaseCipher` 只是对照实验路径**。
