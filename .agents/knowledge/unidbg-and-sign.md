---
name: unidbg-and-sign
description: runner 侧签名链路：unidbg SignService、JNI 符号钉包名、29 行只有 10 行走 core
updated: 2026-11-26
---

# runner 与签名链路

- runner 是无头 Java CLI（e2e harness），裸 `javac` 构建（`runner/run.sh`），不产生 Gradle daemon。构建命令：`./runner/run.sh build`；自检：`./runner/run.sh selftest`（`TrackParityTest` + `ApiParityTest`）。子命令使用契约见 [[runner-e2e]]。
- runner 只把 29 行端点里的 10 行路由给 core（`CoreApiClient.ENDPOINTS`），其余走自己那份 `ApiClient.prepare` + `TokenSigner`（unidbg `SignService`）。
- **JNI 符号名把 Kotlin 包名钉进了 ABI**（`Java_com_campusrun_client_data_api_NativeCore_*`，35 个）：改包名不会编译失败，只在第一次调用时 `UnsatisfiedLinkError`。core 独立成仓库时要处理这件事。
- 轨迹本体下载（`run_data`）只有 runner 有：`FetchBodyCommand` → `ObsDownloader`（Java `java.net.http`）；客户端只有 PUT。core 里 `http::get_bytes` 零调用者，也没有 `campus_obs_get` 导出。

## 签名后端三档（`-Drunner.signer`，默认 hybrid）

| 后端 | 机制 | 用在哪 |
| --- | --- | --- |
| `unidbg` | 进程内调 `tools/unidbg/src/SignService.java`，跑官方 `libnetseckit` + `libswsport` | 对照验证、Rust 结果有疑问时 |
| `rust` | JNA 调 `campus_encrypt_debug`，会话密钥落 `runner/logs/` | 离线解密实验 |
| `hybrid`（默认） | 请求走 Rust 信封；响应只有 `{r,s,v}` 没有密钥，用 `campus_response_key` 派生后 `campus_decrypt_with_key`，失败才回落官方库 | 日常 e2e |

`SignService` 为什么是 Java 且常驻：它要在同一个 JVM 里跑官方 arm64 库（runner 本身也因此是 Java 21 裸 javac 而非 Kotlin）；双入口——静态方法（进程内调用）+ stdio 行式 JSON。构建顺序 `SignService` 必须先编（`run.sh build` 已写死）；运行 classpath 用分号分隔（Windows JVM）。

官方 `.so` 现在的位置：`tools/unidbg` 的对照基准 + runner 的 unidbg/hybrid 后端。client 不再需要授权 PNG（[[netease-licence]]）。
