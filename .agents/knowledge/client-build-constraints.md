---
name: client-build-constraints
description: 客户端构建硬约束：必须带 API base URL 参数否则启动即崩、testDebugUnitTest 命令、core/fixtures 钉原样字节
updated: 2026-11-27
---

# 客户端构建硬约束

## 构建必须带 API base URL（不带参数的包一装就崩）

```bash
cd client
export JAVA_HOME='D:\Program Files\Java\jdk-21.0.13+9'   # demoliisher 的机器，JDK 不在 PATH
'D:\Program Files\Gradle\gradle-8.14.4\bin\gradle.bat' :app:testDebugUnitTest --offline
'D:\Program Files\Gradle\gradle-8.14.4\bin\gradle.bat' :app:assembleDebug --offline \
  -PSPORTS_WORLD_API_BASE_URL=https://run.gxapp.iydsj.com
```

`BuildConfig.SPORTS_WORLD_API_BASE_URL` 为空时 `AppContainer` 的 `init` 直接 `check` 失败——宁可不能启动，也不要录一场永远送不出去的跑。

- **首次**拉依赖需要代理（`-Dhttp.proxyHost=127.0.0.1 -Dhttp.proxyPort=7897`，https 同理）；依赖进缓存后 `--offline` 可用。
- 测试总数**会随上游重构变动，不要硬记数字**，每次实跑后以结果为准。
- 演示模式已删，JVM 测试通过 `core/target/debug/campusrun_core.dll`（`build.gradle.kts` 塞进测试 JVM 的 `java.library.path`）直接打真 core。**DLL 必须带 `--features jni-bridge` 编**：不带时 88 个 upload 测试 NPE，报错只是 `NullPointerException`，不容易联想到 feature。

## core/fixtures 钉原样字节（已随语料删除）

本机 `core.autocrlf=true`。曾经 `core/fixtures/**` 在 `.gitattributes` 里钉成 `-text`（原样字节）防语料 fixture 被 autocrlf 换行；两个语料（run_report_corpus / collector_corpus）已于 2026-11-28 整体删除，该规则与其同删。现存的字节钉只剩 `client/app/src/main/jniLibs/SHA256SUMS` 的 `-text` 规则，不要删。
