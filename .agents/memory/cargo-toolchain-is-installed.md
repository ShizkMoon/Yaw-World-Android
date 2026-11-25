---
name: cargo-toolchain-is-installed
description: 两台机器 cargo 都已装，路径与工具链目标不同；demoliisher 只能 GNU 目标
created: 2026-11-24
reviewed: 2026-11-24
---

# 两台机器的 cargo 工具链：都已装（2026-11-24 起）

**两台机器都能跑 `cargo test` 与重编三 ABI 的 `.so`，但路径与工具链目标不同，结论不可互换。**

2026-11-24 之前只有 `ShizkMoon` 的机器装了工具链，`demoliisher` 的机器没有——那时「core 测试跑不了」这句话是对的。那天在 `demoliisher` 的机器上补齐了，所以现在两套都有效。

## `ShizkMoon` 的机器

`cargo 1.100.0`、`rustc 1.100.0`、`cargo-ndk 4.1.2` 都在 PATH，三个 Android target 已装。`ANDROID_NDK_HOME` / `ANDROID_SDK_ROOT` / `ANDROID_HOME` 都是空的，而 `client/local.properties` 里那条 `sdk.dir` cargo-ndk 不读，所以每次都要显式给：

```bash
cd core && cargo test

export ANDROID_NDK_HOME='C:/Users/Administrator/agent-src/tools/android-sdk/ndk/android-ndk-r27c'
cargo ndk -t arm64-v8a -t armeabi-v7a -t x86_64 \
  -o ../client/app/src/main/jniLibs build --release --features jni-bridge
```

## `demoliisher` 的机器

工具链装在 `D:\Program Files\rust`（`RUSTUP_HOME` / `CARGO_HOME` 同处），**都不在 PATH**。NDK r27c 在 Android SDK 下，`cargo-ndk` 3.5.4。

```bash
export RUSTUP_HOME='D:\Program Files\rust\rustup'
export CARGO_HOME='D:\Program Files\rust\cargo'
export PATH="/d/Program Files/mingw64/bin:/d/Program Files/rust/cargo/bin:$PATH"

cd core
rustup run stable-x86_64-pc-windows-gnu cargo test

export ANDROID_NDK_HOME='C:\Users\Administrator\AppData\Local\Android\Sdk\ndk\27.2.12479018'
rustup run stable-x86_64-pc-windows-gnu cargo ndk -t arm64-v8a -t armeabi-v7a -t x86_64 \
  -o ../client/app/src/main/jniLibs build --release --features jni-bridge
```

**必须写 `rustup run stable-x86_64-pc-windows-gnu`**：这台机器上 VS 18 Community 只装了编译器，没有 `VC/Tools/MSVC/*/lib/x64`（缺 `msvcrt.lib`），MSVC 目标链接即失败。GNU 目标靠 `D:\Program Files\mingw64` 的 gcc 15.2 提供 C 编译器，`ring` 因此能编。

## 为什么 `cargo test` 的结论不能跨机器复用

`demoliisher` 的机器上是 **307 / 309 passed**，2 个失败是 `report::rows::tests::haversine_matches_the_java_oracle_bit_for_bit` 与 `ffi::transport_tests::the_pinned_pair_keeps_its_haversine_bits`，差 2 ULP。

原因不是代码：那两个用例的判据是「与 JVM oracle 逐位相同」，而这个性质只在 MSVC CRT 上成立。GNU 目标用 MinGW 的 libm，三角函数实现不同。**所以报 `cargo test` 结论时必须写明哪台机器、哪个工具链目标**，否则「2 个失败」会被下一个人读成回归。

## 两台机器的环境对照

`AGENTS.md` §3.1 的表格是 **`demoliisher` 的机器**，本文件第 1 节是 **`ShizkMoon` 的机器**。两套都有效，不互通：

| 项 | `demoliisher` 的机器 | `ShizkMoon` 的机器 |
| --- | --- | --- |
| JDK | `D:\Program Files\Java\jdk-21.0.13+9`，不在 PATH | `JAVA_HOME=C:\Users\Administrator\agent-src\tools\jdk21`，`java` 在 PATH |
| Gradle | `D:\Program Files\Gradle\gradle-8.14.4\bin\gradle.bat` | 那个目录不存在；用 `client/gradlew`（8.14.4 已在 `~/.gradle/wrapper/dists`，`--offline` 可用） |
| Android SDK | `C:\Users\Administrator\AppData\Local\Android\Sdk` | `client/local.properties` 指向 `C:/Users/Administrator/agent-src/tools/android-sdk` |
| cargo / cargo-ndk | 有，`D:\Program Files\rust`，不在 PATH | 有，在 PATH |
| Rust 工具链目标 | 只能用 `stable-x86_64-pc-windows-gnu`（MSVC 缺 CRT 库） | 默认即可 |

**不要因为一条路径不存在就判定「旧设备」「过期」，先看它属于哪个账号。**

## 一条仍然有效的习惯

**没实跑过的 core 结论不能写成「通过」。** 现在两台机器都能跑，所以这条从「跑不了」变成「跑一遍再写」；如果换到第三台没装工具链的机器，就如实说没验。

相关：[[core-artifact-contract]]、[[env-notes-must-name-the-account]]
