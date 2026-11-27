---
name: unidbg-and-sign
description: 签名归 core、JNI 符号钉包名；曾经的 unidbg 外部仲裁已退役
updated: 2026-11-28
---

# 签名链路与仲裁（unidbg 已退役）

- **签名归 core**：23 个公共头、`tokenSign`、`headerSign`、两层包体信封全部在 `core/src/crypto.rs` + `headers.rs` 里生成，两端不发第二实现。runner 的 Java 协议层已随 runner Rust 化（2026-11-27）彻底消失——runner 现在是 core 的 CLI bin，连签名调用方都不跨语言。
- runner 是 core 自己的 bin（`core/src/bin/runner/`），`cargo build --release --bin runner` 构建，不产生 JVM、不产生 Gradle daemon。子命令使用契约见 [[runner-e2e]]。
- **JNI 符号名把 Kotlin 包名钉进了 ABI**（`Java_com_campusrun_client_data_api_NativeCore_*`，35 个）：改包名不会编译失败，只在第一次调用时 `UnsatisfiedLinkError`。core 独立成仓库时要处理这件事。
- 轨迹本体下载（`run_data` 的 GET）读路径归客户端历史页 + core 的 `campus_obs_run_read`；core 里 `http::get_bytes` 只被 obs_read 用。

## unidbg `SignService`（已退役，2026-11-28）

官方 `libswsport.so` + `libnetseckit-4.2.4.so` 的 arm64 模拟器，曾是**白盒信封的外部仲裁**：Rust core 的解密拒绝一个 `{r,s,v}` 体时，用 `./run.sh serve`（stdio 行式 JSON）问官方库判定是体坏还是 core 错。`tools/unidbg/` 三件套（`SignService.java` / `NetsecJni.java` / `DeviceProfile.java`）随「逆向过程产物与逆向工具不入库」的用户拍板整体删除（2026-11-28），2026-11-27 已先删 20 个 Netsec*/Kdf*/DiffDriver 探针类与 7 个 python 脚本，结论全部沉淀在 [[api-contract-basics]] 与 [[core-abi-surface]] 里。

它也是仓库最后一个 Java 文件——删后仓库内不再有 Java 源码（client 的 jniLibs `.so` 与 Gradle wrapper jar 是产物不是源码）。签名问题的现行判据：core 单测 + 联调实测；官方行为参照需要时从 git 历史找回三件套、unidbg 框架与 KDF 向量录制（`tools/kdf-vectors.txt`）。
