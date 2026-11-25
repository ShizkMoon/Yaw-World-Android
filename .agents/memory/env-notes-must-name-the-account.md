---
name: env-notes-must-name-the-account
description: 环境记忆必须标 GitHub 账户名，否则两台机器实测值会被误读
created: 2026-11-24
reviewed: 2026-11-24
---

# 环境记忆必须标 GitHub 账户名

写任何「本机怎么怎么样」的记忆、表格、结论时，**必须带上 GitHub 账户名**：「`ShizkMoon` 的机器上 cargo 在 PATH」「`demoliisher` 的机器上 JDK 在 `D:\Program Files\...`」。

**为什么**：贡献者的电脑环境互不相同，同一个仓库里会同时存在好几套真实、但不互通的实测值。不标账号时，后来的人（和 AI）只会看到「两套路径对不上」，然后把它解释成**同一台机器换过配置**——即「旧设备」「过期信息」，于是删掉或忽略掉仍然有效的那一套。实际是**两台机器**，两套都有效。

具体会怎么误导（2026-11-24 真实发生过）：`cargo-toolchain-is-installed.md` 记的是 `ShizkMoon` 机器上 `agent-src/tools/` 下的工具链，而 `AGENTS.md` §3.1 表格是 `demoliisher` 机器的 `D:\Program Files\`。原文把前者写成「同一台机器上……那张表是旧机器的」，读到 `agent-src` 不存在就会判定「这条过期了」，进而得出「本机没装 cargo」——而真相是**当前这台机器确实没装，另一台装了**。两个结论都对，混在一起就都错。

## 怎么写

- 记忆文件**标题或首段**写明账号。
- 表格若混装多台机器，**加一列账号**，或表前一句话说明本节属于谁。
- 引用别人的实测值写「据 `ShizkMoon` 的记录」，不要写「本机」。
- 判断依据是 **git 提交者 / `gh api user`**，不是猜。

## 已知的两台机器

| 账号 | 特征 |
| --- | --- |
| `demoliisher` | JDK / Gradle / Android SDK 在 `D:\Program Files\` 与 `AppData\Local\Android\Sdk`；**无** cargo |
| `ShizkMoon` | 工具链在 `C:/Users/Administrator/agent-src/tools/`；**有** cargo / cargo-ndk |

细节见 [[cargo-toolchain-is-installed]]，规则本身在 `AGENTS.md` §3.1。

相关：[[emulator-live-mode-manual-login]]
