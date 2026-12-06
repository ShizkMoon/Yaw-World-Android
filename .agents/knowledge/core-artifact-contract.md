---
name: core-artifact-contract
description: arm64 一份 .so 是入库产物：version() 自报源码版本，expectedCoreVersion 钉住，重编后两件事缺一不可
updated: 2026-12-05
---

# core 产物契约：`.so` 是入库产物，靠版本串钉住

`app/src/main/jniLibs/arm64-v8a/libprotocol.so` 是**手工 `cargo ndk` 编好再提交的二进制**（2026-11-30 起 x86_64 份按仓库体积最小原则删除，调试统一走 arm64 真机 iQOO；`abiFilters` 两个 build type 都只剩 arm64）。Gradle 里**故意没有**编译它们的 task：core 在自己的仓库（[yaw-world-protocol](https://github.com/demoliisher/yaw-world-protocol)），产物跟着 core 走，客户端只消费。

「APK 里跑的是哪份 core」靠版本串钉住：`.so` 自报 `version()` = `<crate 版本>+<src/**/*.rs 合并 sha256 前 12 位>`；`NativeCore.expectedCoreVersion` 抄一份；`AppContainer` 在 Live 装配时 `assertCoreVersion()` 比对，不符即抛 `IllegalStateException`。版本串两个出口同源：`yaw-world-protocol/src/ffi.rs` 的 `CORE_VERSION`（`build.rs` 注入），JNI 的 `version()` 读它。

> 曾经还有第二把钉子 `jniLibs/SHA256SUMS`（`verifyCoreChecksums` 构建期校验字节哈希），2026-12-05 按拍板移除：它与版本串防的失效方向重叠（字节变了而源码没变，只发生在同源码重编或手工弄错字节的窄场景），却要求每次重编多维护一份清单。残余保护面（「没重编」「只重编一部分」「忘了改常量」）全部由版本串在启动时兜住。

## 版本串算法是契约，改它等于让所有 `.so` 失配

`yaw-world-protocol/build.rs` 把 `src/` 下所有 `*.rs` 按相对路径排序，逐个喂进 sha256：相对路径（`/` 分隔）、一个 `0` 字节、8 字节小端长度、文件内容，取前 12 位。路径进哈希所以重命名也换值；长度前缀挡住拼接借位的假相等。`build.rs` 在算之前把 CRLF 归一成 LF，否则 Windows 的 `core.autocrlf=true` checkout 会算出另一个哈希。

## 重编之后必须做的两件事

1. 在 yaw-world-protocol 仓库里 `cargo ndk -t arm64-v8a -o <yaw-world-android>/app/src/main/jniLibs build --release --features jni-bridge`（`--features jni-bridge` 不能漏：不是默认 feature，漏了编出来的 `.so` 一个 `Java_gh_shizkmoon_yawworld_data_api_NativeCore_*` 符号都没有，装上启动即 `UnsatisfiedLinkError`。编完用 `strings libprotocol.so | grep -c Java_gh_shizkmoon` 数符号验证，当前 35 个——2026-12-06 起 x86_64 份不再编，`.so` 只出 arm64-v8a 一份）
2. 把 `.so` 自报的版本串（`adb` 装包启动失败信息或 cargo 运行 `version()` 都能看到）抄进 `NativeCore.expectedCoreVersion`。

漏第 2 步启动抛 `IllegalStateException`——故意的，不要绕过。

## 为什么是校验而不是在 Gradle 里编译

校验比编译便宜：在 Gradle 里挂 `cargo ndk` 会让客户端构建依赖 Rust 工具链与整套 NDK，换机器或 CI 直接红；core 独立后那个 task 还会指向另一个仓库的源码。代价是重编手动做，而契约的作用正是让「忘了重编」在启动期炸，而不是在真机上表现为一串错误的上行字节。
