---
name: client-build-constraints
description: 客户端构建硬约束：服务域名内置为常量（无需域名参数）、testDebugUnitTest 命令、JNI DLL 必须带 jni-bridge
updated: 2026-12-01
---

# 客户端构建硬约束

## 服务域名内置为常量（构建不需要域名参数）

```bash
export JAVA_HOME='D:\Program Files\Java\jdk-21.0.13+9'   # demoliisher 的机器，JDK 不在 PATH
./gradlew :app:testDebugUnitTest --offline
./gradlew :app:assembleDebug --offline
```

服务域名是 Kotlin 常量 `AppContainer.kt` 的 `SERVER_BASE_URL`（`https://run.gxapp.iydsj.com`）；core 的 `session::DEFAULT_BASE_URL` 是同一域名，并同时作为 `path_sign` 签名 origin 的缺省值（Kotlin 侧调用只传 path，签名契约见 [[run-session-contract]]）。

- **首次**拉依赖需要代理（`-Dhttp.proxyHost=127.0.0.1 -Dhttp.proxyPort=7897`，https 同理）；依赖进缓存后 `--offline` 可用。
- 测试总数**会随上游重构变动，不要硬记数字**，每次实跑后以结果为准。
- JVM 测试通过 `yaw-world-protocol/target/debug/protocol.dll` 直接打真 core（crate 名 `protocol`）：`build.gradle.kts` 读环境变量 `YAW_WORLD_PROTOCOL_HOME`（指向 yaw-world-protocol 的 checkout），把它下面的 `target/debug/` 塞进测试 JVM 的 `java.library.path`。**变量没设时涉及真 core 的 upload 用例会失败（`CoreRunPacket.build` 返回 null）——这是有意设计，不是回归**；跨仓库的 `ApiContractTest` 断言在变量缺失时跳过。**DLL 必须带 `--features jni-bridge` 编**：不带时 upload 测试 NPE，报错只是 `NullPointerException`，不容易联想到 feature。
