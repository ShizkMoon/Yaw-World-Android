---
name: client-build-constraints
description: 客户端构建硬约束：一键检查 utils/check.py、服务域名内置为常量（无需域名参数）、单步命令、JNI DLL 必须带 jni-bridge
updated: 2026-12-19
---

# 客户端构建硬约束

## 一键检查：`utils/check.py`

`python -I -X utf8 utils/check.py` 从仓库根执行，依次跑四步：`core-tests`（yaw-world-core 的 `cargo test --workspace`）、`core-host-lib`（`cargo build --features jni-bridge`）、`unit-tests`（`testDebugUnitTest`）、`release-apk`（`assembleRelease`，内含 JNI 契约核对，见 [[core-artifact-contract]]）；后三步对应 `release.yml` 的「Build the host core library」「Unit tests」「Assemble release APK」。命令行用法与步骤名以脚本自己的 `--help` 为准，这里只记设计动因与实测值。

- **顺序**：`cargo test` 不带 feature，会把 `target/debug` 的 DLL 覆盖成无 `Java_` 符号的版本（见下文），所以宿主库一步排在 `cargo test` 之后，单测拿到的 DLL 一定带 `jni-bridge`。
- **`--rerun`**：`testDebugUnitTest` 的任务输入不包含它运行时加载的 DLL，只改 Rust 时 Gradle 报 `UP-TO-DATE`，一项测试都不执行；脚本给这一步加任务级 `--rerun`，保证实跑。
- **失败处理**：某一步失败后其余步骤照跑，依赖它的步骤跳过（`unit-tests` 依赖宿主库步骤）；结束时按步列出结果与用时，有失败或跳过时退出码为 1。开工前先校验 `cargo`、`cargo-ndk`、`JAVA_HOME` 与 workspace 目录，缺项时一次列全并以 2 退出。
- **仓库位置**：默认取兄弟目录，`--core-home` 另指；路径由脚本原样传给 Gradle 的 `-PyawWorld.coreHome` 与单测的 `YAW_WORLD_CORE_HOME` 变量，不需要手工设置。
- **实测**（`demoliisher` 机器，2026-12-19，单 crate 布局）：改动后一次全量四步约 158 秒（`core-tests` 9.2 秒、`core-host-lib` 8.1 秒、`unit-tests` 20.4 秒、`release-apk` 119.8 秒），紧接着只重跑 `core-tests` 与 `unit-tests` 两步为 0.9 秒与 8.9 秒；`cargo test` 425 项通过，JVM 单测 78 类 697 项 0 失败 3 跳过。2026-12-12 双 crate 布局下的旧记录（缓存热时六步 18 秒、416 项、693 项 2 跳过）已不适用；注入 Rust 语法错误的试验（三步失败、`unit-tests` 跳过、退出码 1）未在单 crate 布局下复测。

脚本不跑 `--ignored` 的联网用例，也不复现 `release.yml` 的其余步骤（按固定 commit 拉取、签名、发布）。

## 服务域名内置为常量（构建不需要域名参数）

单步执行时用下面几条（一键检查内部就是它们）：

```bash
export JAVA_HOME='<机器 JDK 路径>'   # demoliisher 的机器已设用户变量（2026-12-10 起 JDK 25），新终端无需手动 export
./gradlew :app:testDebugUnitTest --offline
./gradlew :app:assembleDebug --offline
```

跑测试前核心 workspace 的 debug DLL 必须在场（带 `--features jni-bridge` 编，JVM 测试只认 host 目标的 `.dll`，与手机 arm64 的 `.so` 无关）：

```bash
# yaw-world-core workspace 根里：
cargo build -p protocol -p simulator --features jni-bridge
# 然后带着环境变量跑：
# YAW_WORLD_CORE_HOME='D:\Projects\SportsWorldCrack\yaw-world-core'
```

服务域名是 Kotlin 常量 `AppContainer.kt` 的 `SERVER_BASE_URL`（`https://run.gxapp.iydsj.com`）；core 的 `session::DEFAULT_BASE_URL` 是同一域名，并同时作为 `path_sign` 签名 origin 的缺省值（Kotlin 侧调用只传 path，签名契约见 [[run-session-contract]]）。

- **首次**拉依赖需要代理（`-Dhttp.proxyHost=127.0.0.1 -Dhttp.proxyPort=7897`，https 同理）；依赖进缓存后 `--offline` 可用。
- 测试总数**会随上游重构变动，不要硬记数字**，每次实跑后以结果为准。
- JVM 测试通过 `yaw-world-core/target/debug/protocol.dll` 直接打真 core（crate 名 `protocol`）：`build.gradle.kts` 读环境变量 `YAW_WORLD_CORE_HOME`（指向 yaw-world-core 的 workspace checkout），把它下面的 `target/debug/` 塞进测试 JVM 的 `java.library.path`（simulator 的 DLL 落同一目录，同一路径一起进）。**变量没设时涉及真 core 的 upload 用例会失败（`CoreRunPacket.build` 返回 null）——这是有意设计，不是回归**；跨仓库的 `ApiContractTest` 断言在变量缺失时跳过。**DLL 必须带 `--features jni-bridge` 编**：不带时 upload 测试 NPE，报错只是 `NullPointerException`，不容易联想到 feature。
- **`YAW_WORLD_CORE_HOME` 必须用 Windows 风格路径**：Git Bash 的 `/d/...` 写法会被 Gradle `file()` 当成相对路径解析失败，`java.library.path` 不注入，涉及真 core 的用例大片 `UnsatisfiedLinkError: no protocol`（2026-12-08 实测 162 项）——是路径写法问题，不是回归。
- **Gson 反射模型（字段名即 JSON 键、无 `@SerializedName`）靠包级 keep + mapping 门双保险，无需逐类维护**（2026-12-17 定稿）：`app/proguard-rules.pro` 对 9 个包整包 keep（`data.model.entity` / `run.track` / `run.session` / `run.sensor` / `geo` / `session` / `auth` / `simulator` / `account`）——新数据类放进这些包即自动安全；`utils/check.py` 的 mapping 门在 release-apk 后自动解析 `mapping.txt`，断言这 9 包的类「原名 → 原名」（跳过 R8 的 `$$ExternalSyntheticLambda`/`R8$$` 合成类），模型漂出包外即红。历史教训：0.7.0 漏保 Stored* 一族、release 铸包键名被混淆致上传全灭（「run has no samples」，iqoo logcat 定谳）；0.7.1 的修复把族名写错成 `TrackStore$Stored**`（实际嵌在 `object TrackCodec`，binary 名 `TrackCodec$StoredRun`），匹配零个类且 R8 不报错，带病发布——keep 规则匹配的是 **binary 类名**，写错不会响。新包放 Gson 模型时：要么放进既有 9 包之一，要么同步在 keep 清单与 check.py 的 `GSON_MODEL_PACKAGES` 各补一行。
