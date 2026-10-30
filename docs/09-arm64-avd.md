# ARM64 AVD 安装与运行记录

> **后续更新（同日 05:00Z）**：ARM64 AVD 在 x86_64 主机上仍不可用；替代路线是
> x86_64 AVD + `libndk_translation` + `adb root`，目标应用仍以
> `primaryCpuAbi=arm64-v8a` 运行，并已成功取出业务 dex。见
> `docs/12-dex-extraction-and-auth.md`。

目标：在 x86_64 NixOS 上准备一个 Android 13 ARM64 AVD，用于运行 BlackDex
（ARM native）并避开 Waydroid 的 libndk 翻译层。

## 已安装

```text
镜像目录：~/Android/sdk-rw/system-images/android-33/google_apis/arm64-v8a
AVD 名称：arm64-api33
镜像包：google_apis arm64-v8a API 33 r17
SHA-1：47516ccb88230c42965940a929f51053562ee351
```

系统镜像使用 curl 手动下载后解压；`sdkmanager` 在当前代理下解 zip 会报
`Error reading Zip content from a SeekableByteChannel`。

AVD 配置已把 data 分区从 10G 降到 4G，并关闭音频。

## 启动尝试

| emulator | 结果 |
| --- | --- |
| 37.1.11 | `AVD's CPU Architecture 'arm64' is not supported ... on x86_64 host` |
| 30.4.5 | 能进入 ARM64 QEMU，但 ranchu 机器无 PCI，`virtio-snd-pci`/`hda` 失败 |
| 30.4.5 + `-M virt` | 能进 Android init，约 38 秒 guest 时间后 QEMU `SIGSEGV` |
| 31.3.14 | 同样拒绝 ARM64 on x86_64 |

直接调用 emulator 自带的 `qemu-system-aarch64` 可绕过架构检查，但 `-M virt`
与 Android 13 镜像的设备模型不匹配，稳定复现 SIGSEGV。`-gpu off`、`-gpu guest`、
关闭 `VirtioSndCard` 都没有解决。

## 当前状态

- 镜像和 AVD 保留在本地。
- 为了让 Nix 包装的 `avdmanager` 看到镜像，曾把
  `~/Android/sdk-rw/system-images` bind mount 到 Nix SDK 的 `system-images`；
  测试后已卸载，Nix SDK 恢复原状。
- 如需再次尝试：

```bash
sudo mount --bind ~/Android/sdk-rw/system-images \
  /nix/store/0hdnzlbcphzd50z0m2bvgldnhnmfij07-androidsdk/libexec/android-sdk/system-images
```

## 结论

x86_64 主机上的 Android Emulator 无法可靠运行 Android 13 ARM64 镜像。
继续在 AVD 上投入的收益很低。脱壳应优先使用真实 ARM64 设备/云 ARM64 设备，
或回到 Frida 路线。
