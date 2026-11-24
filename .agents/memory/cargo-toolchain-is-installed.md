# `ShizkMoon` 的机器：已装 cargo 工具链（2026-11-24 起）

**适用范围：只对 `ShizkMoon` 的机器成立。** `demoliisher` 的机器上没有这套工具链——`agent-src` 目录不存在，cargo 不在 PATH，在那里跑 `cargo test` 会直接失败。那是**另一台机器**，不是「这条记忆过期了」。

2026-11-24 在 `ShizkMoon` 的机器上实测：`cargo 1.100.0`、`rustc 1.100.0`、`cargo-ndk 4.1.2` 都在 PATH， `aarch64-linux-android`、`armv7-linux-androideabi`、`x86_64-linux-android` 三个 target 已装。所以 core 的测试和三 ABI 的 `.so` 重编在那台机器上能跑、能验。

```bash
cd core && cargo test      # 2026-11-24 基线：251 + 8 + 2 passed，0 失败

export ANDROID_NDK_HOME='C:/Users/Administrator/agent-src/tools/android-sdk/ndk/android-ndk-r27c'
cargo ndk -t arm64-v8a -t armeabi-v7a -t x86_64 \
  -o ../client/app/src/main/jniLibs build --release --features jni-bridge
```

`ANDROID_NDK_HOME` 必须显式给：`ANDROID_NDK_HOME` / `ANDROID_SDK_ROOT` / `ANDROID_HOME` 三个环境变量都是空的，而 `client/local.properties` 里那条 `sdk.dir` cargo-ndk 不读。

## 两台机器的环境对照

`AGENTS.md` §3.1 的表格是 **`demoliisher` 的机器**，本文件是 **`ShizkMoon` 的机器**。两套都有效，不互通：

| 项 | `demoliisher` 的机器（§3.1 表格） | `ShizkMoon` 的机器（本文件） |
| --- | --- | --- |
| JDK | `D:\Program Files\Java\jdk-21.0.13+9`，不在 PATH | `JAVA_HOME=C:\Users\Administrator\agent-src\tools\jdk21`，`java` 在 PATH |
| Gradle | `D:\Program Files\Gradle\gradle-8.14.4\bin\gradle.bat` | 那个目录不存在；用 `client/gradlew`（8.14.4 已在 `~/.gradle/wrapper/dists`，`--offline` 可用） |
| Android SDK | `C:\Users\Administrator\AppData\Local\Android\Sdk` | `client/local.properties` 指向 `C:/Users/Administrator/agent-src/tools/android-sdk`（NDK r27c 在它下面） |
| cargo / cargo-ndk | 没有 | 有，在 PATH |

**不要因为一条路径不存在就判定「旧设备」「过期」，先看它属于哪个账号。**

## 为什么这个文件以前叫 no-cargo-on-this-machine

旧结论是反过来的：没有 cargo，core 测试跑不了，不许声称「core 测试通过」。那句话在 2026-11-23 是**对 `demoliisher` 的机器**说的，而 `ShizkMoon` 的机器在 2026-11-24 装上了工具链。留这段历史是因为它解释了一条仍然有效的习惯：**没实跑过的 core 结论不能写成「通过」**。有工具链的机器要跑一遍再写，没工具链的机器就如实说没验。

相关：[[core-artifact-contract]]
