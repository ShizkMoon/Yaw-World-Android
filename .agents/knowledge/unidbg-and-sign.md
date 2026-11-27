---
name: unidbg-and-sign
description: unidbg SignService（官方 .so 的外部仲裁）、JNI 符号钉包名、runner 全 core 化后的签名归属
updated: 2026-11-27
---

# 签名链路与 unidbg 仲裁

- **签名归 core**（2026-11-27 起 runner 也一样）：23 个公共头、`tokenSign`、`headerSign`、两层包体信封全部在 `core/src/crypto.rs` + `headers.rs` 里生成，两端不发第二实现。runner 的 Java 协议层（`ApiClient`/`TokenSigner`/unidbg 后端三档）已整体删除。
- runner 是无头 Java CLI（e2e harness），裸 `javac` 构建（`runner/run.sh`），不产生 Gradle daemon。构建：`./runner/run.sh build`；自检：`./runner/run.sh selftest`（`RunnerSelfTest`：网关形状检查 + corpus 逐字节复算）。子命令使用契约见 [[runner-e2e]]。
- **JNI 符号名把 Kotlin 包名钉进了 ABI**（`Java_com_campusrun_client_data_api_NativeCore_*`，35 个）：改包名不会编译失败，只在第一次调用时 `UnsatisfiedLinkError`。core 独立成仓库时要处理这件事。
- 轨迹本体下载（`run_data` 的 GET）现在谁都不做：读路径归客户端历史页 + core 的 `campus_obs_run_read`；core 里 `http::get_bytes` 只被 obs_read 用。

## unidbg `SignService`（`tools/unidbg/`）

官方 `libswsport.so` + `libnetseckit-4.2.4.so` 的 arm64 模拟器，**白盒信封的外部仲裁**：Rust core 的解密拒绝一个 `{r,s,v}` 体时，用 `./run.sh serve`（stdio 行式 JSON）问官方库判定是体坏还是 core 错。目录里只剩三件套：`SignService.java`（模拟器宿主 + 协议入口）、`NetsecJni.java`（DVM 的 JNI 环境）、`DeviceProfile.java`（指纹常量）；2026-11-27 删掉了 20 个 Netsec*/Kdf*/DiffDriver 探针类与 7 个 python 脚本，结论全部沉淀在 [[api-contract-basics]] 与 [[core-abi-surface]]里。

为什么是 Java 且常驻：它要在同一个 JVM 里跑官方 arm64 库。库与 APK 是过程产物，在 `.scratch/libs/` 与 `apk/`（AGENTS §1.5），不入仓库。client 不再需要授权 PNG（[[netease-licence]]）。