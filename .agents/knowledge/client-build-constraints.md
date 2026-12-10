---
name: client-build-constraints
description: 客户端构建硬约束：服务域名内置为常量（无需域名参数）、testDebugUnitTest 命令、JNI DLL 必须带 jni-bridge
updated: 2026-12-10
---

# 客户端构建硬约束

## 服务域名内置为常量（构建不需要域名参数）

```bash
export JAVA_HOME='<机器 JDK 路径>'   # demoliisher 的机器已设用户变量（2026-12-10 起 JDK 25），新终端无需手动 export
./gradlew :app:testDebugUnitTest --offline
./gradlew :app:assembleDebug --offline
```

跑测试前两个 Rust 仓库的 debug DLL 必须在场（都带 `--features jni-bridge` 编，JVM 测试只认 host 目标的 `.dll`，与手机 arm64 的 `.so` 无关）：

```bash
# yaw-world-protocol 与 yaw-world-running-simulator 各自的仓库里：
cargo build --features jni-bridge
# 然后带着环境变量跑：
# YAW_WORLD_PROTOCOL_HOME='D:\Projects\SportsWorldCrack\yaw-world-protocol'
# YAW_WORLD_SIMULATOR_HOME='D:\Projects\SportsWorldCrack\yaw-world-running-simulator'
```

服务域名是 Kotlin 常量 `AppContainer.kt` 的 `SERVER_BASE_URL`（`https://run.gxapp.iydsj.com`）；core 的 `session::DEFAULT_BASE_URL` 是同一域名，并同时作为 `path_sign` 签名 origin 的缺省值（Kotlin 侧调用只传 path，签名契约见 [[run-session-contract]]）。

- **首次**拉依赖需要代理（`-Dhttp.proxyHost=127.0.0.1 -Dhttp.proxyPort=7897`，https 同理）；依赖进缓存后 `--offline` 可用。
- 测试总数**会随上游重构变动，不要硬记数字**，每次实跑后以结果为准。
- JVM 测试通过 `yaw-world-protocol/target/debug/protocol.dll` 直接打真 core（crate 名 `protocol`）：`build.gradle.kts` 读环境变量 `YAW_WORLD_PROTOCOL_HOME`（指向 yaw-world-protocol 的 checkout），把它下面的 `target/debug/` 塞进测试 JVM 的 `java.library.path`（`YAW_WORLD_SIMULATOR_HOME` 同理打 simulator）。**变量没设时涉及真 core 的 upload 用例会失败（`CoreRunPacket.build` 返回 null）——这是有意设计，不是回归**；跨仓库的 `ApiContractTest` 断言在变量缺失时跳过。**DLL 必须带 `--features jni-bridge` 编**：不带时 upload 测试 NPE，报错只是 `NullPointerException`，不容易联想到 feature。
- **两个 `YAW_WORLD_*` 环境变量必须用 Windows 风格路径**：Git Bash 的 `/d/...` 写法会被 Gradle `file()` 当成相对路径解析失败，`java.library.path` 不注入，涉及真 core 的用例大片 `UnsatisfiedLinkError: no protocol`（2026-12-08 实测 162 项）——是路径写法问题，不是回归。
