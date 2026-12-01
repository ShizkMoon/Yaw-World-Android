---
name: core-artifact-contract
description: arm64 一份 .so 是入库产物：SHA256SUMS 钉字节、version() 钉源码，重编后三件事缺一不可
updated: 2026-12-01
---

# core 产物契约：`.so` 是入库产物，用「字节 + 源码」两把钉子钉住

`app/src/main/jniLibs/arm64-v8a/libyaww_core.so` 是**手工 `cargo ndk` 编好再提交的二进制**（2026-11-30 起 x86_64 份按仓库体积最小原则删除，调试统一走 arm64 真机 iQOO；`abiFilters` 两个 build type 都只剩 arm64）。Gradle 里**故意没有**编译它们的 task：core 在自己的仓库（[yaw-world-core](https://github.com/demoliisher/yaw-world-core)），产物跟着 core 走，客户端只消费。

「APK 里跑的是哪份 core」有两个失效方向，各一把钉子：

| 失效方向 | 典型原因 | 钉子 |
| --- | --- | --- |
| 工作区的字节和提交的字节不是同一份 | 改完没重编，或重编了没提交 | `jniLibs/SHA256SUMS` + `verifyCoreChecksums`（`:app:preBuild` 依赖，不符即构建失败） |
| 字节和当前源码对不上 | 改了 core 源码没重编，或只重编了一部分 ABI | `.so` 自报 `version()` = `<crate 版本>+<src/**/*.rs 合并 sha256 前 12 位>`；`NativeCore.expectedCoreVersion` 抄一份；`AppContainer` 在 Live 装配时 `assertCoreVersion()` 比对 |

两把都需要：哈希清单对「全是旧字节但彼此一致」的情况是沉默的。版本串两个出口同源：`yaww-core/src/ffi.rs` 的 `CORE_VERSION`（`build.rs` 注入），JNI 的 `version()` 读它。

## 哈希算法是契约，改它等于让所有 `.so` 失配

`yaww-core/build.rs` 把 `src/` 下所有 `*.rs` 按相对路径排序，逐个喂进 sha256：相对路径（`/` 分隔）、一个 `0` 字节、8 字节小端长度、文件内容，取前 12 位。路径进哈希所以重命名也换值；长度前缀挡住拼接借位的假相等。`build.rs` 在算之前把 CRLF 归一成 LF，否则 Windows 的 `core.autocrlf=true` checkout 会算出另一个哈希。

## 重编之后必须做的三件事

1. 在 yaw-world-core 仓库里 `cargo ndk -t arm64-v8a -o <yaw-world-android>/app/src/main/jniLibs build --release --features jni-bridge`（`--features jni-bridge` 不能漏：不是默认 feature，漏了编出来的 `.so` 一个 `Java_gh_shizkmoon_yawworld_data_api_NativeCore_*` 符号都没有，装上启动即 `UnsatisfiedLinkError`。编完用 `strings libyaww_core.so | grep -c Java_gh_shizkmoon` 数符号验证，当前 33 个）
2. `sha256sum -b` 重编的 `.so` 写回 `SHA256SUMS`，格式 `<hash>` + 空格 + `*` + `arm64-v8a/libyaww_core.so`（二进制模式标记），行尾 LF。`.gitattributes` 已用 `-text` 钉死（autocrlf 克隆换成 CRLF 后 `sha256sum -c` 直接报格式错误）。
3. 把 `.so` 自报的版本串（`adb` 装包启动失败信息或 cargo 运行 `version()` 都能看到）抄进 `NativeCore.expectedCoreVersion`。

漏第 2 步构建失败，漏第 3 步启动抛 `IllegalStateException`——两种都是故意的，不要绕过。

## 为什么是校验而不是在 Gradle 里编译

校验比编译便宜：在 Gradle 里挂 `cargo ndk` 会让客户端构建依赖 Rust 工具链与整套 NDK，换机器或 CI 直接红；core 独立后那个 task 还会指向另一个仓库的源码。代价是重编手动做，而契约的作用正是让「忘了重编」在构建期或启动期炸，而不是在真机上表现为一串错误的上行字节。
