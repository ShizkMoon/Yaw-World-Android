---
name: unpack-failed-routes
description: 脱壳失败路线：BlackDex/ARM64 AVD/qemu 都走不通，成功路线是零注入 mem dump，frida 会被壳杀
created: 2026-11-25
reviewed: 2026-11-25
---

# 脱壳失败路线：别再重走，成功路线是零注入 dump

早期为取业务 dex 试过 BlackDex、ARM64 AVD、mainline qemu，全部失败；成功路线最终是 x86_64 AVD + `libndk_translation` + `adb root` 从 `/proc/<pid>/mem` **零注入** carve（见 `docs/12`）。本篇只记「哪条路为什么死」，不代表那些工具现在还能用——逆向归仓库主（[[reverse-eng-not-a-contributor-job]]）。

- **frida 不能用在原壳上**：4 条检测通道 + 内联 svc 自杀，进程活不过 3 秒。这正是成功路线不注入的原因；同包名公开脱壳仓库 `sunguooli/yidun-shell-unpack-lab`（样本 7.3.61）也实测零注入可行。
- **BlackDex v3.2 / Android 13（Waydroid + libndk）**：Java 兼容性问题可以补到能装、能启动、能进 `Unpacking...`，但目标虚拟进程随即死在它自带的 ARM native hook——64 位 `SIGBUS` on `/memfd:exec`（libndk 翻译执行区），32 位 `invalid pointer` / `recursed signal handler call`。平台翻译跑不了这类 hook，不是 Java 层补丁不够。
- **x86_64 主机上的 ARM64 AVD 不可用**：emulator 37.x / 31.x 在进入 qemu 前就因架构判断拒绝（伪造 `uname` 无效）；30.4.5 能进 ARM64 QEMU 但 ranchu 无 PCI，声卡全部创建失败，换 `-M virt` 后进 init 约 38 秒即 `SIGSEGV`。换用 qemu 直调也绕不过设备模型不匹配。
- **mainline qemu `-M virt` 卡在 first-stage**：改 fstab、删 virtio 模块、去 `force_normal_boot` 等一组尝试全在 `ReadFstabFromDt` 后重启——根因是与 `-M virt` 的 virtio-mmio 槽位不符，与 fstab 内容无关。
- **静态还原壳 dex 不可行**：`classes.dex` 前 66,316 字节是合法壳 dex，其余是自定义容器；string_ids / type_ids 部分明文（能搜到 `AdvertiseControl`）但指针指向高熵区，补回 header 也还原不出 class_defs。asset 解包那套 XOR 0x37 只针对本 APK 里不存在的 `libnesec`，是死路径。

相关：[[reverse-eng-not-a-contributor-job]]、[[cargo-toolchain-is-installed]]（环境记忆标账号）
