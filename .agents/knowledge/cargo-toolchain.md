---
name: cargo-toolchain
description: 两台机器 cargo 都已装但路径与目标不同：ShizkMoon 在 PATH 默认目标即可，demoliisher 在 D:\Program Files\rust 只能 GNU 目标
updated: 2026-11-27
---

# 两台机器的 cargo 工具链（都可用，结论不可互换）

**两台机器都能跑 `cargo test` 与重编三 ABI 的 `.so`，但路径与工具链目标不同。** 环境结论必须标 GitHub 账户名，两套实测值互不通用。

## `ShizkMoon` 的机器

`cargo 1.100.0`、`rustc 1.100.0`、`cargo-ndk 4.1.2` 都在 PATH，三个 Android target 已装。`ANDROID_NDK_HOME` / `ANDROID_SDK_ROOT` / `ANDROID_HOME` 都是空的，`client/local.properties` 的 `sdk.dir` cargo-ndk 不读，每次要显式给：

```bash
cd core && cargo test

export ANDROID_NDK_HOME='C:/Users/Administrator/agent-src/tools/android-sdk/ndk/android-ndk-r27c'
cargo ndk -t arm64-v8a -t armeabi-v7a -t x86_64 \
  -o ../client/app/src/main/jniLibs build --release --features jni-bridge
```

## `demoliisher` 的机器

工具链装在 `D:\Program Files\rust`（`RUSTUP_HOME` / `CARGO_HOME` 同处），**不在 PATH**。NDK r27c 在 Android SDK 下，`cargo-ndk` 3.5.4。**必须写 `rustup run stable-x86_64-pc-windows-gnu`**：这台机器 VS 18 Community 只装了编译器，没有 `VC/Tools/MSVC/*/lib/x64`（缺 `msvcrt.lib`），MSVC 目标链接即失败；GNU 目标靠 `D:\Program Files\mingw64` 的 gcc 15.2 提供 C 编译器，`ring` 因此能编。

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

## 两台机器的环境对照

| 项 | `demoliisher` 的机器 | `ShizkMoon` 的机器 |
| --- | --- | --- |
| JDK | `D:\Program Files\Java\jdk-21.0.13+9`，不在 PATH | `JAVA_HOME=C:\Users\Administrator\agent-src\tools\jdk21`，`java` 在 PATH |
| Gradle | `D:\Program Files\Gradle\gradle-8.14.4\bin\gradle.bat` | 用 `client/gradlew`（wrapper dists 已有 8.14.4，`--offline` 可用） |
| Android SDK | `C:\Users\Administrator\AppData\Local\Android\Sdk` | `client/local.properties` 指向 `C:/Users/Administrator/agent-src/tools/android-sdk` |
| cargo / cargo-ndk | `D:\Program Files\rust`，不在 PATH，只能 GNU 目标 | 在 PATH，默认目标即可 |

**不要因为一条路径不存在就判定「旧设备」「过期」，先看它属于哪个账号。**

## `cargo test` 结论不能跨机器复用

`demoliisher` 的机器（GNU 目标）上 2 个失败是 `report::rows` 与 `ffi::transport_tests` 的 haversine 位级用例，差 2 ULP——判据是「与 JVM oracle 逐位相同」，只在 MSVC CRT 上成立，GNU 的 MinGW libm 三角函数实现不同。**是环境差异，不是代码缺陷。** 报结论必须写明哪台机器、哪个工具链目标。

没实跑过的 core 结论不能写成「通过」；换到没装工具链的机器就如实说没验。
