# 2026-10-29 脱壳环境验证：qemu 直启与 classes.dex 容器

## 环境

```text
host      NixOS 26.11 / x86_64 / 32 cores / 31 GiB
qemu      mainline qemu-system-aarch64 11.1.2 (TCG)
sdk image ~/Android/sdk-rw/system-images/android-33/google_apis/arm64-v8a
image     google_apis arm64-v8a API 33 r17
权限       no_new_privs，全程无 sudo；Waydroid 未改动
```

镜像校验：

```text
251891dabb9155fcd2dc5ffc01f96fc442414ed77b53f64e2e7d457bdcb7a374  kernel-ranchu
71535ca2337aec4eee07a4cca644aee856a0fe250656e619ec872e6d1522b5d9  ramdisk.img
a445656a68c5ddbc31c21d38c06418756cc6f794bb410a040203043f13d67691  system.img
```

## 命令与结果

### 1. 镜像结构

```bash
python3  # 解析 GPT
```

```text
b'EFI PART' ... entries_lba=2 num=128
0 vbmeta   LBA 2048..4095       1 MiB
1 super    LBA 4096..16797695   8200 MiB
```

```bash
dd if=system.img of=super.img bs=1M skip=2 count=8200
lpdump super.img
```

```text
Metadata version: 10.0 / size 668 / max 65536 / slots 2
system        extents 0..1632767   linear super 2048
system_dlkm   0..679               linear super 1636352
system_ext    0..356743            linear super 1638400
product       0..4313751           linear super 1996800
vendor        0..200983            linear super 6311936
```

耗时 2.5 s，退出码 0。

`lpunpack -p system -p vendor -p product -p system_ext -p system_dlkm` 耗时
1.7 s，退出码 0，产物在 `analysis/dump/qemu-2026-10-29/lp/`：

```text
system.img       835,977,216
vendor.img       102,903,808
product.img    2,208,641,024
system_ext.img   182,652,928
system_dlkm.img      348,160
```

### 2. ramdisk

```bash
lz4 -dc ramdisk.img > ramdisk.cpio      # magic 02 21 4c 18 = LZ4 legacy
```

解压后 3,282,944 字节，含 **两个拼接 cpio**（`TRAILER!!!` 出现 2 次）。
第二个 archive 里才有：

```text
first_stage_ramdisk/fstab.ranchu
lib/modules/{virtio_blk,virtio_console,virtio_dma_buf,virtio_mmio,
             virtio_pci,virtio_pci_modern_dev,virtio-rng,
             vmw_vsock_virtio_transport}.ko
```

fstab 关键行：

```text
system  /system ext4 ro wait,logical,first_stage_mount
/dev/block/vdc /data ...
/dev/block/platform/a003c00.virtio_mmio/by-name/metadata /metadata ...
```

`metadata` 并不缺，它在 `encryptionkey.img` 里：

```text
encryptionkey.img  GPT: metadata  LBA 2048..34815  (16 MiB)
vendor.img         GPT: vendor    LBA 2048..204799
```

`a003c00.virtio_mmio` 是 ranchu 上加密盘的固定槽位；`-M virt` 的槽位从
`a000000` 开始，路径对不上。

### 3. mainline qemu 直启

脚本：`tools/qemu-boot-attempt.sh`（可用 `RAMDISK=`、`TIMEOUT=` 覆盖）。

| # | 改动 | 最后一行 | 退出码 | 日志 |
| --- | --- | --- | --- | --- |
| 1 | 原版 | `Loading module virtio_pci_modern_dev.ko` → reboot @1.05s | 0 | `qemu-virt-20261029-041544.log` |
| 2 | fstab 去 metadata | reboot @0.96s | 0 | `...041646.log` |
| 3 | modules.load 去 virtio_pci* | `Loading virtio-rng.ko` → reboot @0.95s | 0 | `...041701.log` |
| 4 | modules.load 只留 blk+mmio | `Switching root` / `ReadFstabFromDt` → reboot @0.94s | 0 | `...041724.log` |
| 5 | 去 force_normal_boot | 同上 @1.01s | 0 | `...041746.log` |
| 6 | boot_devices 列全 6 槽 | 同上 @0.97s | 0 | `...042036.log` |
| 7 | **fstab 置空** | 同上 @0.83s | 0 | `...042050.log` |
| 8 | metadata 改 `/dev/block/by-name/metadata` | 同上 @1.06s | 0 | `...042652.log` |
| 9 | fstab 放根目录 + `fstab_suffix=ranchu` | 同上 @1.11s | 0 | `...042841.log` |

共 7 次，单次墙钟 1.3–1.4 s，均为 guest 自行 reboot、`-no-reboot` 使 qemu
正常退出。日志目录：`analysis/dump/qemu-2026-10-29/logs/`。

关键片段（第 7 次，空 fstab，仍然失败）：

```text
[0.777] init: Loaded 2 kernel modules took 101 ms
[0.784] init: Not moving /system/bin/snapuserd ... No such file or directory
[0.790] init: Switching root to '/first_stage_ramdisk'
[0.796] init: [libfs_mgr]ReadFstabFromDt(): failed to read fstab from dt
[0.831] reboot: Restarting system with command 'bootloader'
```

结论：失败点与 fstab 内容、模块列表、`force_normal_boot`、`boot_devices` 都无关；
`-M virt` 的设备模型不足以完成该镜像的 first-stage 挂载。

另外记录一个操作坑：第一次在 PTY 后台用 `-nographic` 启动，qemu 读 stdin 触发
SIGTTIN，进程处于 `T (stopped)`，日志为 0 字节。改成
`-display none -serial file:$LOG` 后正常。

### 4. 被排除的 emulator 路线

```bash
ANDROID_SDK_ROOT=~/Android/sdk-rw ~/Android/emulator-30.9.5/emulator/emulator \
  -avd arm64-api33 -no-window -no-audio -no-snapshot -gpu off -accel off -verbose
# exit=0，qemu 子进程报：
# qemu-system-aarch64-headless: PCI bus not available for hda
```

```bash
/nix/store/...-android-sdk-emulator-37.1.11/.../emulator \
  -avd arm64-api33 -no-window -no-audio -no-snapshot -gpu off -accel off
# exit=1
# FATAL | Avd's CPU Architecture 'arm64' is not supported by the QEMU2
#         emulator on x86_64 host. System image must match the host architecture.
```

用 `LD_PRELOAD` 的 `uname` shim 把 `machine` 改成 `aarch64` 后结果一致，说明是
编译期判断，不是 `uname`。

### 5. classes.dex 容器

```bash
unzip -o apk/base.apk classes.dex -d analysis/dump/
```

头部（正确字段偏移）：

```text
file_size        71061232
header_size      112
string_ids       1061 @ 0x70
type_ids         133  @ 0x1104
proto_ids        366  @ 0x1318
field_ids        73   @ 0x2440
method_ids       656  @ 0x2688
class_defs       30   @ 0x3b08
data_size        50244 @ 0x3ec8
```

逻辑 dex 结束于 `0x3ec8 + 0xc444 = 0x1030c`（66,316 字节）；文件尾随
70,994,916 字节。

尾随区 4 KiB 窗口熵：

```text
0x000000  H=7.90   (加密前缀)
0x010000  H=7.95
0x020000  H=7.94
0x030000  H=6.21   出现递增 u32
0x060000  H=5.66
0x170000  H=3.81
0x440000  H=2.89
```

递增 u32 表检测：

```text
0x2c868  63,794 项（string_ids 形状）
0x6ad34  10,412 项（type_ids 形状）
```

明文命中（尾随区偏移）：

```text
0x669137  "Lcom/zjwh/android_wh_physicalfitness/DataBinderMapperImpl;"
0x33767f1 "AdvertiseControl.kt"
0x33e7f3a "Lcom/zjwh/android_wh_physicalfitness/advertise/AdvertiseControl;"
```

但第一个 string 指针（0x52b13e）指向高熵数据，解不出合法 UTF-8 字符串；说明
容器是部分明文、部分加密，不是"只坏 header"的 dex。

`jadx` 对原 APK 的产物：

```bash
rg -l 'AdvertiseControl' analysis/jadx/sources | wc -l   # 0
find analysis/jadx/sources -name '*.java' | wc -l        # 31
```

### 6. libnesec

```text
lib/arm64-v8a/libnesec.so      ELF64 AArch64  1,846,096  entry 0x932dc
lib/arm64-v8a/libnesec-x86.so  ELF64 x86-64   2,034,576
lib/arm64-v8a/libnetseckit-4.2.4.so  1,516,424
```

`readelf -S libnesec.so`：

```text
[ 1] .gnu.fragment  0x190  size 0x137e70  AX
[ 5] .eh_intent     0x14c000
[ 8] .gnu.draft     0x14c040 size 0x11658 AX
[ 9] .gnu.stub      0x161b18 size 0x2200 WA
[12] .dynstr        0x179d90 size 0x51018
```

`.dynstr` 中的符号名是乱码，`JNI_OnLoad` / `Java_*` 均不可见；导入表正常
（`dlopen/dlsym/mmap/mprotect/popen/uname` 等）。即字符串和 JNI 注册在运行时
解密，静态 strings 拿不到算法。

### 7. Java 侧解码结果

`a.auu.a.c()` = Base64 + 循环 XOR `"Netease"`。解出的关键串：

```text
libnesec / libnesec64 / libnesec.so
lib
BUGRPT_SWITCH
x86 / x86_64 / arm64-v8a
extract_switch_0 / provider_switch_1 / shell_limit_0
dalvik.system.BaseDexClassLoader / pathList / nativeLibraryDirectories
```

`MyJni` 的 asset fallback 对 `libnesec` / `libnesec64` 只处理前 4 字节
（`bArr[i] ^ 55`），但 `unzip -l apk/base.apk` 中 **没有** `assets/libnesec*`，
该分支在本版本是死路径。

## 判定

- qemu 直启失败边界明确：first stage 的 fstab/mount，不是内核、不是块设备。
- 静态无法产出可解析 dex：容器前缀加密、字符串部分明文。
- 未满足验收；下一步必须是真实 ARM64 执行环境。

## 下一步命令（ARM64 真机）

```bash
adb root
adb push frida-server-17.2.15-android-arm64 /data/local/tmp/frida-server
adb shell chmod 755 /data/local/tmp/frida-server
adb shell '/data/local/tmp/frida-server &'
frida-dexdump -U -f com.zjwh.android_wh_physicalfitness \
  -o analysis/dump/device --sleep 12
```

校验 `class_defs_size` 与 `AdvertiseControl` 的命令见
`docs/archive/10-unpack-environment.md`「下一条最有把握的路线」。
