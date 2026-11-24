# 本机已装 cargo 工具链（2026-11-24 起）

2026-11-24 实测：`cargo 1.100.0`、`rustc 1.100.0`、`cargo-ndk 4.1.2` 都在 PATH，
`aarch64-linux-android`、`armv7-linux-androideabi`、`x86_64-linux-android` 三个 target 已装。
所以 core 的测试和三 ABI 的 `.so` 重编在本机能跑、能验。

```bash
cd core && cargo test      # 2026-11-24 基线：251 + 8 + 2 passed，0 失败

export ANDROID_NDK_HOME='C:/Users/Administrator/agent-src/tools/android-sdk/ndk/android-ndk-r27c'
cargo ndk -t arm64-v8a -t armeabi-v7a -t x86_64 \
  -o ../client/app/src/main/jniLibs build --release --features jni-bridge
```

`ANDROID_NDK_HOME` 必须显式给：`ANDROID_NDK_HOME` / `ANDROID_SDK_ROOT` / `ANDROID_HOME` 三个
环境变量都是空的，而 `client/local.properties` 里那条 `sdk.dir` cargo-ndk 不读。

同一台机器上另外两个跟 `AGENTS.md` §3.1 表格不一致的实测值（那张表是旧机器的）：

| 项 | 表格写的 | 实测 |
| --- | --- | --- |
| JDK | `D:\Program Files\Java\jdk-21.0.13+9`，不在 PATH | `JAVA_HOME=C:\Users\Administrator\agent-src\tools\jdk21`，`java` 在 PATH |
| Gradle | `D:\Program Files\Gradle\gradle-8.14.4\bin\gradle.bat` | 那个目录不存在；用 `client/gradlew`（8.14.4 已在 `~/.gradle/wrapper/dists`，`--offline` 可用） |
| Android SDK | `C:\Users\Administrator\AppData\Local\Android\Sdk` | `client/local.properties` 指向 `C:/Users/Administrator/agent-src/tools/android-sdk`（NDK r27c 在它下面） |

## 为什么这个文件以前叫 no-cargo-on-this-machine

旧结论是反过来的：本机没有 cargo，core 测试跑不了，不许声称「core 测试通过」。那句话在
2026-11-23 是对的，工具链是之后装的。留这段历史是因为它解释了一条仍然有效的习惯：
**没实跑过的 core 结论不能写成「通过」**。今天能跑了，要求没变，只是从「说不知道」变成
「跑一遍再说」。

相关：[[core-artifact-contract]]
