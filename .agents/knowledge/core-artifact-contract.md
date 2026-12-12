---
name: core-artifact-contract
description: arm64 两份 .so 不入库（libprotocol.so、libsimulator.so），由 ywa 的 Gradle 在打包时经 cargo-ndk 从兄弟目录的两个 Rust 仓库编译；改了 Rust 源码重新执行 Gradle 即可，没有手动步骤
updated: 2026-12-12
---

# 产物契约：两个 `.so` 不入库，由 Gradle 在打包时编译

`libprotocol.so` 与 `libsimulator.so` 是**不入库的二进制**（2026-12-09 起从仓库移除：历史里每重编一次就永久多一份约 3 MB 的二进制，克隆体积因此涨到 77 MiB）。2026-12-12 起改由 ywa 的 Gradle 编译：`assembleDebug` / `assembleRelease` 打包时，`app/build.gradle.kts` 的 `CargoNdkBuild` 任务对每个 crate 执行 `cargo ndk -t arm64-v8a --platform <minSdk> build --release --features jni-bridge`，产物进 `app/build/generated/rustJniLibs/<crate>/arm64-v8a/` 并注册为 variant 的 jniLibs 源。2026-11-30 起 x86_64 份已删，`abiFilters` 两个 build type 都只剩 arm64。

| 产物 | 源码仓库（crate 名） | Kotlin 入口 | JNI 符号 |
| --- | --- | --- | --- |
| `libprotocol.so` | [yaw-world-protocol](https://github.com/demoliisher/yaw-world-protocol)（`protocol`） | `NativeCore` + `NativeProtocol`/`NativeRun`/`NativeData`/`NativeSource`/`NativeSession`（同一 `.so`，见 [[core-abi-surface]]） | 45 个 `Java_gh_shizkmoon_yawworld_data_api_Native*_*`（按 object 分六组，2026-12-12 实测） |
| `libsimulator.so` | [yaw-world-running-simulator](https://github.com/demoliisher/yaw-world-running-simulator)（`simulator`） | `NativeSimulator` | 4 个 `Java_gh_shizkmoon_yawworld_data_api_NativeSimulator_*`（`simRun`、`simPreview`、`simRecord`、`version`） |

符号数随 JNI 门面增减变动。两个仓库互不依赖，客户端各加载各的（`System.loadLibrary("protocol")` 与 `System.loadLibrary("simulator")`）。JNI 符号名把 Kotlin 包名与类名写进 `.so`，见 [[core-abi-surface]]。

## 任务怎么找到源码、NDK 与工具链

- **Rust 仓库位置**：默认是 ywa 的兄弟目录 `../yaw-world-protocol`、`../yaw-world-running-simulator`；放在别处或 CI 上用 `-PyawWorld.protocolHome=<路径>`、`-PyawWorld.simulatorHome=<路径>` 指定，Windows 上必须是 Windows 风格路径（`D:\…` 或 `D:/…`，Git Bash 的 `/d/…` 会被当成相对路径）。目录里没有 `Cargo.toml` 时任务失败，并提示这两种给法。
- **NDK**：`ndkVersion` 钉 27.2.12479018（与 `release.yml` 安装的版本一致），任务默认用 SDK 下这一份；shell 导出了非空 `ANDROID_NDK_HOME` 时优先用它，NDK 不在 SDK 目录下的机器靠这条（见 [[cargo-toolchain]]）。
- **cargo**：任务调用 PATH 上的 `cargo`，需要 Rust 工具链与 cargo-ndk，PATH 上找不到时任务失败。两台协作机器各自的前置见 [[cargo-toolchain]]。
- **增量**：任务的输入是 Rust 仓库里除 `target/` 与 `.git/` 外的全部文件、NDK 的 `source.properties` 与 `minSdk`，任一变化就重新执行 cargo，实际重编范围由 cargo 自己的指纹决定（缓存在各仓库的 `target/`）。`demoliisher` 机器实测（2026-12-12）：无改动时两个任务 `UP-TO-DATE`，整次 `assembleDebug` 3 秒；只改 protocol 源码后重编 11 秒左右，还原后产物与改动前逐字节一致。
- **只收具名产物**：cargo-ndk 会把 target 里的所有 `.so` 拷到输出目录（[[cargo-toolchain]] 记有旧名残留的事故），任务只取 crate 自己的 `lib<crate>.so` 进 APK。

JVM 单元测试不走这条路：它加载的是桌面端 DLL，手动步骤见 [[client-build-constraints]]；`testDebugUnitTest` 的任务图里没有 cargo 任务。

## 版本串：`.so` 自报源码版本，只作诊断

每个 `.so` 自报 `version()` = `<crate 版本>+<源文件集 sha256 前 12 位>`，Kotlin 侧在启动日志里记录（`AppContainer` 的「网络层装配完成 · core（…）」）。出口在 Rust：yaw-world-protocol 是 `src/ffi/mod.rs` 的 `CORE_VERSION`，yaw-world-running-simulator 是 `src/ffi.rs` 的 `SIMULATOR_VERSION`，都由各自 `build.rs` 注入。

发版包里是哪份源码由 `.github/workflows/release.yml` 的 `CORE_REF` / `SIMULATOR_REF` 负责：两个 Rust 仓库按这两个固定 commit 拉取后交给 Gradle 编译，同一个 tag 每次编出同一份源码。

> Kotlin 侧曾各抄一份常量（`expectedCoreVersion` / `expectedSimulatorVersion`）并在启动时比对，2026-12-12 随 Gradle 托管一并移除：常量存在的理由是 `.so` 没有任何 Gradle 任务编译、产物来源只能靠人钉住；托管之后产物必然来自当前源码，常量只剩「每改一行 Rust 就要手抄一次」的维护成本。更早的字节清单 `jniLibs/SHA256SUMS` 于 2026-12-05 移除。

## 版本串算法

`build.rs` 把 `src/` 下的 `*.rs` 按相对路径排序，逐个喂进 sha256：相对路径（`/` 分隔）、一个 `0` 字节、8 字节小端长度、文件内容，取前 12 位。路径进哈希所以重命名也换值；长度前缀挡住拼接借位的假相等。算之前把 CRLF 归一成 LF，否则 Windows 的 `core.autocrlf=true` checkout 会算出另一个哈希。

哈希范围各是自己的仓库：yaw-world-protocol 是 `src/` 下全部 `*.rs`；yaw-world-running-simulator 是 `src/` 下除 `cli.rs` 之外的全部 `*.rs`（`cli.rs` 是命令行二进制的源码，不在 `.so` 里）。
