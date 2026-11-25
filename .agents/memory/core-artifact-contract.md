---
name: core-artifact-contract
description: 三份 .so 是入库产物：SHA256SUMS 钉字节，campus_version() 钉源码
created: 2026-11-24
reviewed: 2026-11-24
---

# core 产物契约：三份 `.so` 是入库产物，用「字节 + 源码」两把钉子钉住

2026-11-24（批次 B-1）。`client/app/src/main/jniLibs/<abi>/libcampusrun_core.so` 三份是**手工 `cargo ndk` 编好再提交的二进制**。Gradle 里**故意没有**编译它们的 task：core 之后可能独立成仓库，产物跟着 core 走，客户端只消费。

「APK 里跑的是哪份 core」有两个失效方向，各一把钉子：

| 失效方向 | 典型原因 | 钉子 |
| --- | --- | --- |
| 工作区的字节和提交的字节不是同一份 | 改完没重编，或重编了没提交 | `jniLibs/SHA256SUMS` + `verifyCoreChecksums`（`:app:preBuild` 依赖，不符即构建失败） |
| 字节和当前源码对不上 | 改了 core 源码没重编，或只重编了一部分 ABI | `.so` 自报 `campus_version()` = `<crate 版本>+<src/**/*.rs 合并 sha256 前 12 位>`；`NativeCore.expectedCoreVersion` 抄一份；`AppContainer` 在 Live 装配时 `assertCoreVersion()` 比对 |

第一把钉子回答「这份字节是不是仓库里那一份」，第二把回答「这份字节是不是这套源码编的」。两把都需要，因为哈希清单对「全是旧字节但彼此一致」的情况是沉默的。

版本串的两个出口同源：`core/src/ffi.rs` 的 `CORE_VERSION`（`env!("CORE_VERSION")`，由 `core/build.rs` 注入），C ABI 的 `campus_version()` 和 JNI 的 `version()` 都读它。2026-11-24 之前两边各硬编码一个 `"0.1.0"`，是这套契约里唯一一个已知漂移点，已经去掉。

## 哈希算法是契约，改它等于让所有 `.so` 失配

`core/build.rs` 把 `src/` 下所有 `*.rs` 按相对路径排序，逐个喂进 sha256：相对路径（`/` 分隔）、一个 `0` 字节、8 字节小端长度、文件内容，最后取前 12 位十六进制。路径进哈希，所以重命名也会换值；长度前缀挡住「两份内容拼接后被借位」的假相等。`cargo:rerun-if-changed=src` 挂在目录上， `src/` 下增删改都会重算。

## 重编之后必须做的三件事

1. `cargo ndk -t arm64-v8a -t armeabi-v7a -t x86_64 -o ../client/app/src/main/jniLibs build --release --features jni-bridge`
2. `cd client/app/src/main/jniLibs && sha256sum <abi>/libcampusrun_core.so ...` 的结果写回 `SHA256SUMS`，格式 `<hash>` + 两个空格 + `<abi>/libcampusrun_core.so`，行尾 LF。`.gitattributes` 里已经用 `-text` 钉死：autocrlf 的克隆会把它换成 CRLF，`sha256sum -c` 直接报「no properly formatted checksum lines found」。
3. 把新的 `campus_version()` 抄进 `NativeCore.expectedCoreVersion`。

漏第 2 步，`:app:verifyCoreChecksums` 让构建失败；漏第 3 步，Live 渠道启动时 `assertCoreVersion()` 抛 `IllegalStateException`。两种都是故意的，不要绕过。

## 为什么是校验而不是在 Gradle 里编译

校验比编译便宜得多：在 Gradle 里挂 `cargo ndk` 会让客户端构建依赖 Rust 工具链和整套 NDK，换台机器或 CI 直接红；core 独立成仓库后，那个 task 还会指向另一个仓库的源码。代价是重编仍要手动做，而契约的作用正是让「忘了重编」在构建期或启动期炸，而不是在真机上表现为一串错误的上行字节。

相关：[[core-kotlin-seam]]、[[cargo-toolchain-is-installed]]、[[no-version-bumps]]
