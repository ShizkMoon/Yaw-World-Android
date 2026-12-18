---
name: core-artifact-contract
description: arm64 的 libcore.so 不入库，由 ywa 的 Gradle 在打包时经 cargo-ndk 从兄弟目录 yaw-world-core 的 crate 目录编译，并在打包前核对 .so 导出与 Kotlin 声明一致；改了 Rust 源码重新执行 Gradle 即可，没有手动步骤
updated: 2026-12-18
---

# 产物契约：两个 `.so` 不入库，由 Gradle 在打包时编译

`libcore.so` 是**不入库的二进制**（前身 libprotocol.so 与 libsimulator.so 自 2026-12-09 起从仓库移除：历史里每重编一次就永久多一份约 3 MB 的二进制，克隆体积因此涨到 77 MiB）。2026-12-12 起改由 ywa 的 Gradle 编译，2026-12-18 起单 crate 一份 `.so`：`app/build.gradle.kts` 的 `CargoNdkBuild` 执行 `cargo ndk -t arm64-v8a --platform <minSdk> build --release --features jni-bridge`，产物落 `app/build/intermediates/rust/core/arm64-v8a/`；`check<Variant>JniContract` 核对通过后把 `.so` 拷进 `app/build/generated/rustJniLibs/<variant>/arm64-v8a/`，这个目录才注册为 variant 的 jniLibs 源，`assembleDebug` / `assembleRelease` 都经过它。2026-11-30 起 x86_64 份已删，`abiFilters` 两个 build type 都只剩 arm64。

| 产物 | 源码 crate | Kotlin 入口 | JNI 符号 |
| --- | --- | --- | --- |
| `libcore.so` | [yaw-world-core](https://github.com/demoliisher/yaw-world-core) 的 crate `core` | `NativeCore`/`NativeProtocol`/`NativeRun`/`NativeData`/`NativeSource`/`NativeSession`（协议六 object）+ `NativeSim`（生成器三入口，2026-12-18 由 `NativeSimulator` 改名收编、`version` 入口随单版本串退役，见 [[core-abi-surface]]） | 47 个 `Java_gh_shizkmoon_yawworld_data_api_Native*_*`（按 object 分七组） |

符号数是 2026-12-18 的合并后快照，只作快照，两个集合是否一致由下节的构建期核对负责。单 crate（[yaw-world-core](https://github.com/demoliisher/yaw-world-core)，2026-12-18 由原 yaw-world-protocol 与 yaw-world-running-simulator 两仓先并 workspace 再并 crate），客户端只加载一份（`System.loadLibrary("core")`）。JNI 符号名把 Kotlin 包名与类名写进 `.so`，见 [[core-abi-surface]]。

## 构建期核对：`.so` 导出与 Kotlin 声明是同一集合

JNI 面两侧都手写（Kotlin 的 `external fun`、Rust 的 `fn Java_…`），彼此不告知。此前一侧单独改动只在运行期第一次调用时暴露为 `UnsatisfiedLinkError`。`check<Variant>JniContract` 把这类事故前移到打包前，两侧都自动推导，没有入库文件，也没有更新步骤：

- **`.so` 一侧**：对每份库执行 NDK 自带的 `llvm-nm -D --defined-only --just-symbol-name`，取 `Java_` 开头的定义符号。
- **Kotlin 一侧**：读本模块编译出的类文件（`variant.artifacts.forScope(PROJECT)` 交出的类目录与 `R.jar`），用 ASM 读带 `ACC_NATIVE` 的方法，按 `Java_` + 类名（`/` 换 `_`）+ `_` + 方法名拼出 JNI 名。
- **比较口径**：两份库的导出取并集再与声明比较。ART 按类加载器查找本地方法，符号导出在哪份 `.so` 里不影响解析，核对口径与运行期行为一致。
- **失配即构建失败**，消息逐行列出差额，分两类：`declared in Kotlin, exported by no library`（Rust 缺导出，或 CI 上 `CORE_REF` 指向的 commit 早于 Kotlin 的新调用）与 `exported by <库>, declared nowhere in Kotlin`（导出无人声明）。

不覆盖的范围：只比方法名，参数或返回类型变了而名字没变时仍要到运行期才暴露；JVM 单元测试加载的桌面端 DLL 不经过这道核对（同一份源码，缺符号由单测加载时自行报错）；需要改写的名字（类名或方法名含 `_`、`$`，或 `external fun` 过载）拼不出真实符号名，按缺失上报。

> 评估过 NectarLink 的「入库指纹」做法（导出面排序哈希入库，有意变更需显式更新），2026-12-12 未采用：每次合法增减 JNI 面都多一步更新，而 Rust 删掉 Kotlin 仍在调用的导出时，照提示更新指纹即可通过，要到运行期才报错。

## 任务怎么找到源码、NDK 与工具链

- **Rust crate 位置**：默认是 ywa 的兄弟目录 `../yaw-world-core`（crate 即仓库根）；放在别处或 CI 上用 `-PyawWorld.coreHome=<路径>` 指定，Windows 上必须是 Windows 风格路径（`D:\…` 或 `D:/…`，Git Bash 的 `/d/…` 会被当成相对路径）。目录里没有 `Cargo.toml` 时任务失败，并提示这两种给法。
- **NDK**：`ndkVersion` 钉 27.2.12479018（与 `release.yml` 安装的版本一致），任务默认用 SDK 下这一份；shell 导出了非空 `ANDROID_NDK_HOME` 时优先用它，NDK 不在 SDK 目录下的机器靠这条（见 [[cargo-toolchain]]）。契约核对用的 `llvm-nm` 也从这份 NDK 里找（`toolchains/llvm/prebuilt/*/bin`），找不到或多于一个时核对任务失败。
- **cargo**：任务调用 PATH 上的 `cargo`，需要 Rust 工具链与 cargo-ndk，PATH 上找不到时任务失败。两台协作机器各自的前置见 [[cargo-toolchain]]。
- **增量**：cargo 任务的输入是 crate 目录里除 `target/` 与 `.git/` 外的全部文件、NDK 的 `source.properties` 与 `minSdk`，任一变化就重新执行 cargo，实际重编范围由 cargo 自己的指纹决定（缓存在 crate 的 `target/`）。核对任务的输入是 `.so` 与本模块编译出的类文件，所以只改 Kotlin 时 cargo 任务不重跑。`demoliisher` 机器实测（2026-12-12）：无改动时整次 `assembleDebug` 2 秒（38 个任务全部 `UP-TO-DATE`）；只改 protocol 源码（增删一个导出）后整次约 17 秒，还原后产物与改动前逐字节一致（`libprotocol.so` 的 sha256 前八位 `5c3ea7cc`）。
- **只收具名产物**：cargo-ndk 会把 target 里的所有 `.so` 拷到输出目录（[[cargo-toolchain]] 记有旧名残留的事故），任务只取 crate 自己的 `lib<crate>.so` 进 APK。

JVM 单元测试不走这条路：它加载的是桌面端 DLL，手动步骤见 [[client-build-constraints]]；`testDebugUnitTest` 的任务图里没有 cargo 任务，也没有核对任务。

## 版本串：`.so` 自报源码版本，只作诊断

`.so` 自报 `version()` = `<crate 版本>+<源文件集 sha256 前 12 位>`，Kotlin 侧在启动日志里记录（`AppContainer` 的「网络层装配完成 · core（…）」）。出口在 Rust：crate 的 `src/ffi/mod.rs` 的 `CORE_VERSION`，由 `build.rs` 注入。2026-12-18 单 crate 后只有这一把版本串（`SIMULATOR_VERSION` 随两把 `.so` 合并退役），hash 覆盖含 `sim/` 在内的全部源集——sim 侧改动也会换这个值。

发版包里是哪份源码由 `.github/workflows/release.yml` 的 `CORE_REF` 负责：core 按这个固定 commit 拉取后交给 Gradle 编译，同一个 tag 每次编出同一份源码。

> Kotlin 侧曾各抄一份常量（`expectedCoreVersion` / `expectedSimulatorVersion`）并在启动时比对，2026-12-12 随 Gradle 托管一并移除：常量存在的理由是 `.so` 没有任何 Gradle 任务编译、产物来源只能靠人钉住；托管之后产物必然来自当前源码，常量只剩「每改一行 Rust 就要手抄一次」的维护成本。更早的字节清单 `jniLibs/SHA256SUMS` 于 2026-12-05 移除。

## 版本串算法

`build.rs` 把 `src/` 下的 `*.rs` 按相对路径排序，逐个喂进 sha256：相对路径（`/` 分隔）、一个 `0` 字节、8 字节小端长度、文件内容，取前 12 位。路径进哈希所以重命名也换值；长度前缀挡住拼接借位的假相等。算之前把 CRLF 归一成 LF，否则 Windows 的 `core.autocrlf=true` checkout 会算出另一个哈希。

哈希范围是 crate 的 `src/` 下全部 `*.rs`（含 `sim/`；`src/bin/` 的 CLI 源不在内）。
