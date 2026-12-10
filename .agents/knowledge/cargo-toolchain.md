---
name: cargo-toolchain
description: 两台机器 cargo 都已装但路径与目标不同：ShizkMoon 在 PATH 默认目标即可，demoliisher 在 D:\Program Files\rust 只能 GNU 目标
updated: 2026-12-10
---

# 两台机器的 cargo 工具链（都可用，结论不可互换）

**两台机器都能跑 `cargo test` 与重编 arm64 的 `.so`，但路径与工具链目标不同。** 环境结论必须标 GitHub 账户名，两套实测值互不通用。

## `ShizkMoon` 的机器

`cargo 1.100.0`、`rustc 1.100.0`、`cargo-ndk 4.1.2` 都在 PATH，三个 Android target 已装。`ANDROID_NDK_HOME` / `ANDROID_SDK_ROOT` / `ANDROID_HOME` 都是空的，`local.properties` 的 `sdk.dir` cargo-ndk 不读，每次要显式给：

```bash
# 工作目录：yaw-world-protocol 仓库（github.com/demoliisher/yaw-world-protocol）

rustup run stable-x86_64-pc-windows-gnu cargo test

export ANDROID_NDK_HOME='C:/Users/Administrator/agent-src/tools/android-sdk/ndk/android-ndk-r27c'
cargo ndk -t arm64-v8a \
  -o <yaw-world-android>/app/src/main/jniLibs build --release --features jni-bridge
```

## `demoliisher` 的机器

工具链装在 `D:\Program Files\rust`（用户变量 `RUSTUP_HOME` / `CARGO_HOME` 已设，2026-12-10；cargo bin 已入用户 PATH，cmd/powershell 直接可用）。NDK r27c 在 Android SDK 下，`cargo-ndk` 3.5.4。**必须写 `rustup run stable-x86_64-pc-windows-gnu`**：这台机器 VS 18 Community 只装了编译器，没有 `VC/Tools/MSVC/*/lib/x64`（缺 `msvcrt.lib`），MSVC 目标链接即失败（msvc 工具链已于 2026-12-10 卸载）；GNU 目标靠 `D:\Program Files\mingw64` 的 gcc 15.2 提供 C 编译器，`ring` 因此能编。

```bash
export RUSTUP_HOME='D:\Program Files\rust\rustup'
export CARGO_HOME='D:\Program Files\rust\cargo'
export PATH="/d/Program Files/mingw64/bin:/d/Program Files/rust/cargo/bin:$PATH"

rustup run stable-x86_64-pc-windows-gnu cargo test

export ANDROID_NDK_HOME='C:\Users\Administrator\AppData\Local\Android\Sdk\ndk\27.2.12479018'
rustup run stable-x86_64-pc-windows-gnu cargo ndk -t arm64-v8a \
  -o <yaw-world-android>/app/src/main/jniLibs build --release --features jni-bridge
```

## 两台机器的环境对照

| 项 | `demoliisher` 的机器 | `ShizkMoon` 的机器 |
| --- | --- | --- |
| JDK | `D:\Program Files\Java\jdk-25.0.5.1+2`，用户变量 `JAVA_HOME` 已设（2026-12-10） | `JAVA_HOME=C:\Users\Administrator\agent-src\tools\jdk21`，`java` 在 PATH |
| Gradle | 仓库 wrapper（**9.9.3**，2026-12-08 工具链升级；wrapper dists 已下载，新机器首次需代理） | 用 `gradlew`（AGP 9.5.3 最低 Gradle 9.6，旧的本机独立安装 8.14.4 已编不动此仓库） |
| Android SDK | `C:\Users\Administrator\AppData\Local\Android\Sdk` | `local.properties` 指向 `C:/Users/Administrator/agent-src/tools/android-sdk` |
| cargo / cargo-ndk | `D:\Program Files\rust`，不在 PATH，只能 GNU 目标 | 在 PATH，默认目标即可 |

**不要因为一条路径不存在就判定「旧设备」「过期」，先看它属于哪个账号。**

## 重编后核对 jniLibs 不混入旧名残留

`cargo ndk` 会把 `target/<triple>/release/` 里**所有** `.so` 拷进 `-o` 指定的目录——crate 改名（campusrun-core → yaw-world-protocol，历经中间名 yaww-core）时 cargo 不清理旧产物，target 里残留的 `libcampusrun_core.so` 会被一起拷进 `app/src/main/jniLibs/` 并打进 APK（2026-11-30 实测复现，APK 白白多 7 MB）。重编后核对 jniLibs 的 ABI 目录里只有当前产物名 `libprotocol.so`（crate 名 `protocol`）；混入旧名（libyaw_world_protocol.so、更早的 libcampusrun_core.so）就删 target 里的残留产物与 jniLibs 里的拷贝，重新打包。

## `cargo test` 结论不能跨机器复用

两台机器的 `cargo test` 现都应全绿（GNU 目标无已知失败；曾经的 haversine 位级用例只认 MSVC CRT 的三角函数，已删除）；报结论必须写明哪台机器、哪个工具链目标。

没实跑过的 core 结论不能写成「通过」；换到没装工具链的机器就如实说没验。
