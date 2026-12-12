---
name: cargo-toolchain
description: 两台机器 cargo 都已装但路径与目标不同：ShizkMoon 在 PATH 默认目标即可，demoliisher 在 D:\Program Files\rust 只能 GNU 目标
updated: 2026-12-12
---

# 两台机器的 cargo 工具链（都可用，结论不可互换）

**两台机器都能跑 `cargo test`，也都能让 ywa 的 Gradle 编出 arm64 的 `.so`，但路径与工具链目标不同。** 环境结论必须标 GitHub 账户名，两套实测值互不通用。

`.so` 自 2026-12-12 起由 ywa 的 Gradle 编译（[[core-artifact-contract]]），不再手敲 `cargo ndk`；两台机器各自要保证的只有一件事：Gradle 进程能找到 cargo 与 NDK。

## `ShizkMoon` 的机器

`cargo 1.100.0`、`rustc 1.100.0`、`cargo-ndk 4.1.2` 都在 PATH，三个 Android target 已装。`ANDROID_NDK_HOME` / `ANDROID_SDK_ROOT` / `ANDROID_HOME` 都是空的，`local.properties` 的 `sdk.dir` cargo-ndk 不读；这台机器的 NDK 在 SDK 目录外（目录名 `android-ndk-r27c`，与 ywa 钉的 `ndkVersion` 27.2.12479018 对不上），Gradle 编 `.so` 前要显式给：

```bash
# 工作目录：yaw-world-protocol 仓库（github.com/demoliisher/yaw-world-protocol）

rustup run stable-x86_64-pc-windows-gnu cargo test

# 然后在 yaw-world-android 里 ./gradlew :app:assembleDebug 之前：
export ANDROID_NDK_HOME='C:/Users/Administrator/agent-src/tools/android-sdk/ndk/android-ndk-r27c'
```

Gradle 的 cargo 任务优先读 `ANDROID_NDK_HOME`，读到就不解析 SDK 下的 NDK。**这条路径在 `ShizkMoon` 的机器上没有实跑过**（2026-12-12 的改动只在 `demoliisher` 的机器验证）；首次构建若在 NDK 处失败，改为用 sdkmanager 装 `ndk;27.2.12479018`。

## `demoliisher` 的机器

工具链装在 `D:\Program Files\rust`（用户变量 `RUSTUP_HOME` / `CARGO_HOME` 已设，2026-12-10；cargo bin 已入用户 PATH，cmd/powershell 直接可用）。NDK r27c 在 Android SDK 下（`27.2.12479018`，与 ywa 钉的 `ndkVersion` 一致），`cargo-ndk` 3.5.4。**必须写 `rustup run stable-x86_64-pc-windows-gnu`**：这台机器 VS 18 Community 只装了编译器，没有 `VC/Tools/MSVC/*/lib/x64`（缺 `msvcrt.lib`），MSVC 目标链接即失败（msvc 工具链已于 2026-12-10 卸载）；GNU 目标靠 `D:\Program Files\mingw64` 的 gcc 15.2 提供 C 编译器，`ring` 因此能编。导出 `RUSTUP_HOME` 之后默认工具链就是 GNU，`cargo` 可直接调用（2026-12-12 实测）。

```bash
export RUSTUP_HOME='D:\Program Files\rust\rustup'
export CARGO_HOME='D:\Program Files\rust\cargo'
export PATH="/d/Program Files/mingw64/bin:/d/Program Files/rust/cargo/bin:$PATH"

rustup run stable-x86_64-pc-windows-gnu cargo test
```

ywa 的 Gradle 编 `.so` 时调用的是 PATH 上的 `cargo`（不带 `rustup run`），前提是 Gradle 进程继承到上面三行：普通终端由用户变量提供，在 yaw-world-android 里直接 `./gradlew :app:assembleDebug`。**ZCode 的 Git Bash 不继承这些用户变量**（2026-12-12 实测 `RUSTUP_HOME`、`CARGO_HOME`、`JAVA_HOME`、`ANDROID_NDK_HOME` 皆空，PATH 无 cargo），跑 Gradle 前先补四行：

```bash
export RUSTUP_HOME='D:\Program Files\rust\rustup'
export CARGO_HOME='D:\Program Files\rust\cargo'
export JAVA_HOME='/d/Program Files/Java/jdk-25.0.5.1+2'
export PATH="/d/Program Files/mingw64/bin:/d/Program Files/rust/cargo/bin:$PATH"
```

## 两台机器的环境对照

| 项 | `demoliisher` 的机器 | `ShizkMoon` 的机器 |
| --- | --- | --- |
| JDK | `D:\Program Files\Java\jdk-25.0.5.1+2`，用户变量 `JAVA_HOME` 已设（2026-12-10） | `JAVA_HOME=C:\Users\Administrator\agent-src\tools\jdk21`，`java` 在 PATH |
| Gradle | 仓库 wrapper（**9.9.3**，2026-12-08 工具链升级；wrapper dists 已下载，新机器首次需代理） | 用 `gradlew`（AGP 9.5.3 最低 Gradle 9.6，旧的本机独立安装 8.14.4 已编不动此仓库） |
| Android SDK | `C:\Users\Administrator\AppData\Local\Android\Sdk` | `local.properties` 指向 `C:/Users/Administrator/agent-src/tools/android-sdk` |
| cargo / cargo-ndk | `D:\Program Files\rust`，不在 PATH，只能 GNU 目标 | 在 PATH，默认目标即可 |

**不要因为一条路径不存在就判定「旧设备」「过期」，先看它属于哪个账号。**

## cargo ndk 会把 target 里的所有 `.so` 拷进输出目录

`cargo ndk` 会把 `target/<triple>/release/` 里**所有** `.so` 拷进 `-o` 指定的目录——crate 改名（campusrun-core → yaw-world-protocol，历经中间名 yaww-core）时 cargo 不清理旧产物，target 里残留的 `libcampusrun_core.so` 会被一起拷走（2026-11-30 曾因此让 APK 多 7 MB）。ywa 的 Gradle 任务只从该目录取 crate 自己的 `libprotocol.so` / `libsimulator.so`（2026-12-12 起），旧名残留进不了 APK；往别处手动 `-o` 时仍会全部带走。

## `cargo test` 结论不能跨机器复用

两台机器的 `cargo test` 现都应全绿（GNU 目标无已知失败；曾经的 haversine 位级用例只认 MSVC CRT 的三角函数，已删除）；报结论必须写明哪台机器、哪个工具链目标。

没实跑过的 core 结论不能写成「通过」；换到没装工具链的机器就如实说没验。
