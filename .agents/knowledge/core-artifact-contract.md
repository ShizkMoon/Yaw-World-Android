---
name: core-artifact-contract
description: arm64 两份 .so 不入库（libprotocol.so、libsimulator.so）：version() 自报源码版本，expectedCoreVersion 与 expectedSimulatorVersion 各固定一份，编出后两件事缺一不可
updated: 2026-12-09
---

# 产物契约：两个 `.so` 不入库，各靠版本串固定

`app/src/main/jniLibs/arm64-v8a/` 下的 `libprotocol.so` 与 `libsimulator.so` 是**构建期由 `cargo ndk` 编出、不入库的二进制**（2026-12-09 起从仓库移除：历史里每重编一次就永久多一份约 3 MB 的二进制，克隆体积因此涨到 77 MiB；`.gitignore` 逐文件忽略这两个名字）。2026-11-30 起 x86_64 份已删，调试统一走 arm64 真机 iQOO；`abiFilters` 两个 build type 都只剩 arm64。

Gradle 里**故意没有**编译它们的 task：两个产物各在自己的仓库里编译，客户端只消费。本地构建与 CI 都在打包前把它们放进 `jniLibs`，缺库时 `checkNativeLibraries`（`app/build.gradle.kts`）立刻失败，不会产出一个启动即 `UnsatisfiedLinkError` 的 APK。

| 产物 | 源码仓库 | Kotlin 入口 | JNI 符号 |
| --- | --- | --- | --- |
| `libprotocol.so` | [yaw-world-protocol](https://github.com/demoliisher/yaw-world-protocol)（crate 名 `protocol`） | `NativeCore` + `NativeProtocol`/`NativeRun`/`NativeData`/`NativeSource`/`NativeSession`（同一 `.so`，见 [[core-abi-surface]]） | 44 个 `Java_gh_shizkmoon_yawworld_data_api_Native*_*`（按 object 分六组） |
| `libsimulator.so` | [yaw-world-running-simulator](https://github.com/demoliisher/yaw-world-running-simulator)（crate 名 `simulator`） | `NativeSimulator` | 4 个 `Java_gh_shizkmoon_yawworld_data_api_NativeSimulator_*`（`simRun`、`simPreview`、`simRecord`、`version`） |

两个仓库互不依赖，客户端各加载各的（`System.loadLibrary("protocol")` 与 `System.loadLibrary("simulator")`）。JNI 符号名把 Kotlin 包名与类名写进 `.so`，见 [[core-abi-surface]]。

「APK 里跑的是哪份源码」靠版本串固定：每个 `.so` 自报 `version()` = `<crate 版本>+<源文件集 sha256 前 12 位>`，Kotlin 侧各抄一份常量；`AppContainer` 在装配时各比对一次，不符即抛 `IllegalStateException`。

| 产物 | 版本串出口（Rust） | 固定它的常量（Kotlin） | 启动核对 |
| --- | --- | --- | --- |
| `libprotocol.so` | `yaw-world-protocol/src/ffi/mod.rs` 的 `CORE_VERSION`（其 `build.rs` 注入） | `NativeCore.expectedCoreVersion` | `NativeCore.assertCoreVersion()` |
| `libsimulator.so` | `yaw-world-running-simulator/src/ffi.rs` 的 `SIMULATOR_VERSION`（其 `build.rs` 注入） | `NativeSimulator.expectedSimulatorVersion` | `NativeSimulator.assertSimulatorVersion()` |

> 曾经还有第二把钉子 `jniLibs/SHA256SUMS`（`verifyCoreChecksums` 构建期校验字节哈希），2026-12-05 按拍板移除：它与版本串防的失效方向重叠（字节变了而源码没变，只发生在同源码重编或手工弄错字节的窄场景），却要求每次重编多维护一份清单。残余保护面（「没重编」「只重编一部分」「忘了改常量」）全部由版本串在启动时兜住。

## 版本串算法是契约，改它等于让所有 `.so` 失配

`build.rs` 把 `src/` 下的 `*.rs` 按相对路径排序，逐个喂进 sha256：相对路径（`/` 分隔）、一个 `0` 字节、8 字节小端长度、文件内容，取前 12 位。路径进哈希所以重命名也换值；长度前缀挡住拼接借位的假相等。算之前把 CRLF 归一成 LF，否则 Windows 的 `core.autocrlf=true` checkout 会算出另一个哈希。

哈希范围各是自己的仓库：yaw-world-protocol 是 `src/` 下全部 `*.rs`；yaw-world-running-simulator 是 `src/` 下除 `cli.rs` 之外的全部 `*.rs`（`cli.rs` 是命令行二进制的源码，不在 `.so` 里）。

## 重编之后必须做的两件事（改了哪个仓库就做哪一份）

1. 在对应的仓库里编译（`--features jni-bridge` 不能漏：不是默认 feature，漏了编出来的 `.so` 一个 `Java_gh_shizkmoon_yawworld_` 符号都没有，装上启动即 `UnsatisfiedLinkError`；`.so` 只出 arm64-v8a 一份）：

   ```bash
   # 工作目录：yaw-world-protocol，产物 libprotocol.so
   cargo ndk -t arm64-v8a -o <yaw-world-android>/app/src/main/jniLibs build --release --features jni-bridge

   # 工作目录：yaw-world-running-simulator，同一条命令，产物 libsimulator.so
   cargo ndk -t arm64-v8a -o <yaw-world-android>/app/src/main/jniLibs build --release --features jni-bridge
   ```

   编完数符号（2026-12-09 实测）：`strings libprotocol.so | grep -c Java_gh_shizkmoon_yawworld` 为 44，`libsimulator.so` 为 4。数字随 JNI 门面增减变动，只用来确认「不是 0」。
2. 把 `.so` 自报的版本串（`adb` 装包启动失败信息或 cargo 运行 `version()` 都能看到）抄进对应的常量：`NativeCore.expectedCoreVersion` 或 `NativeSimulator.expectedSimulatorVersion`。

漏第 2 步启动抛 `IllegalStateException`——故意的，不要绕过。

## 为什么本地不挂 Gradle 编译，发布却在 CI 编

本地校验比编译便宜：在 Gradle 里挂 `cargo ndk` 会让每次构建都要求 Rust 工具链与整套 NDK，改一行 Kotlin 也得先把工具链备齐。发布需要可复现的产物，工具链成本只在发布时付一次，所以 `.github/workflows/release.yml` 用 `cargo ndk` 编出 arm64 产物，随后 `Check the shipped libraries against the pinned versions` 一步把 `.so` 自报的版本串与 Kotlin 常量比对，不一致直接失败。代价是本地重编手动做，而契约的作用正是让「忘了重编」在启动期炸，而不是在真机上表现为一串错误的上行字节。
