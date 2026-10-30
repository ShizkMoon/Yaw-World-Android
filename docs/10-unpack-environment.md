# 易盾 NIS 脱壳环境验证记录（2026-10-29）

> **后续更新（同日 05:00Z）**：x86_64 AVD（`CampusRun_API36`）+
> `libndk_translation` + `adb root` 路线已经成功取到业务 dex 与易盾 SDK dex。
> 本文的“未取得”结论只适用于 ARM64 AVD / qemu 路线；成功路径、内存地址、
> 补头方法与校验结果见 `docs/12-dex-extraction-and-auth.md`。

## 结论

本轮没有拿到业务 dex，也没有满足验收条件。

三条已排除或已定界的路线：

1. **qemu-system-aarch64 直接启动 API 33 arm64 镜像**：内核和 init first stage
   能在约 1 秒内起来，但 init 在 `switch_root` 之后、读 fstab 的同一位置必定
   重启；把 fstab 换成空文件也一样。失败点与 fstab 内容无关，卡在
   `-M virt` 设备模型与 ranchu 镜像的 first-stage 挂载路径之间。
2. **emulator-30.9.5（二进制自报 30.4.5）自带的 ranchu qemu**：这台机器上的 ranchu 没有 PCI 总线，
   emulator 固定追加的 `-soundhw hda`、`virtio-serial-pci`、
   `virtio_input_multi_touch_pci_*`、`virtio-wifi-pci` 全部创建失败。
3. **emulator 37.1.11**：启动器在进入 qemu 之前就拒绝 arm64 AVD
   （`Avd's CPU Architecture 'arm64' is not supported ... on x86_64 host`），
   这是编译期架构判断，`LD_PRELOAD` 伪造 `uname` 无效。

静态侧确认了 `classes.dex` 的真实结构：**前 66,316 字节是完整的壳 dex，后面
70,994,916 字节是一个自定义容器**。容器里 string_ids/type_ids 表和大量类名、
字符串是明文（能直接搜到 `AdvertiseControl`），但 header 与容器前缀被加密，
不是可以直接交给 jadx 的 dex。

## 环境与约束

| 项 | 值 |
| --- | --- |
| 宿主 | NixOS 26.11，x86_64，32 核，31 GiB RAM |
| qemu | mainline `qemu-system-aarch64` 11.1.2 |
| 加速 | `/dev/kvm` 存在，但只能跑 x86_64 guest；aarch64 走 TCG |
| 权限 | 本会话 `no_new_privs`，全程未用 sudo |
| Waydroid | 未改动、未重启 |
| 镜像 | `~/Android/sdk-rw/system-images/android-33/google_apis/arm64-v8a`（r17） |

镜像 SHA-256：

```text
251891dabb9155fcd2dc5ffc01f96fc442414ed77b53f64e2e7d457bdcb7a374  kernel-ranchu
71535ca2337aec4eee07a4cca644aee856a0fe250656e619ec872e6d1522b5d9  ramdisk.img
a445656a68c5ddbc31c21d38c06418756cc6f794bb410a040203043f13d67691  system.img
```

## 镜像不是"三个裸分区"

`system.img` 实际上是一块 **GPT 磁盘**：

```text
LBA 2048..4095      vbmeta   1 MiB
LBA 4096..16797695  super     8200 MiB
```

`super` 是 Android dynamic partitions，`lpdump` 结果（Slot 0）：

```text
system       0 .. 1632767   linear super 2048
system_dlkm  0 .. 679       linear super 1636352
system_ext   0 .. 356743    linear super 1638400
product      0 .. 4313751   linear super 1996800
vendor       0 .. 200983    linear super 6311936
```

这解释了为什么直接 `-M virt` 启动走不通：镜像的 first-stage fstab 期望 ranchu
固定地址上的设备，例如：

```text
/dev/block/platform/a003c00.virtio_mmio/by-name/metadata  /metadata ...
/dev/block/vdc                                            /data ...
system /system ext4 ro wait,logical,first_stage_mount
```

`metadata` 分区并不缺：它在 `encryptionkey.img` 这块 GPT 磁盘里
（`metadata`，LBA 2048..34815，16 MiB）；`vendor.img` 同样是一块带
`vendor` 分区的 GPT 磁盘。`a003c00.virtio_mmio` 是 ranchu 上加密盘对应的固定
槽位。`-M virt` 的 virtio-mmio 地址从 `a000000` 开始，没有 `a003c00` 这一路。
分区本身能被子内核识别（日志里 `vde: vde1 vde2`），所以问题在 init 的
fstab/挂载路径，而不是块设备枚举。

`ramdisk.img` 是 **LZ4 legacy**（magic `02 21 4c 18`），解压后是两个拼接的
cpio；第二个包含 `first_stage_ramdisk/fstab.ranchu` 和 `/lib/modules`。

## QEMU 启动试验

复现脚本：`tools/qemu-boot-attempt.sh`（mainline qemu，拷贝 AVD 磁盘到
`analysis/dump/qemu-2026-10-29/boot-virt/`，不碰原 AVD）。

实际命令（脚本展开后）：

```bash
qemu-system-aarch64 \
  -M virt,gic-version=2,highmem=off -cpu cortex-a57 -smp 4 -m 2048 \
  -display none -monitor none -serial file:$LOG -no-reboot \
  -kernel .../kernel-ranchu -initrd .../ramdisk.img \
  -drive if=none,id=system,format=raw,file=.../system.img,read-only=on \
  -device virtio-blk-device,drive=system \
  ...（vendor/userdata/cache/encryptionkey 同理）...
  -append "console=ttyAMA0 earlycon=pl011,0x09000000 qemu=1
androidboot.hardware=ranchu androidboot.selinux=permissive
androidboot.boot_devices=a000000.virtio_mmio,...
androidboot.vbmeta.size=6592 ...
androidboot.verifiedbootstate=orange qemu.encrypt=1 qemu.gles=0 ndns=2
panic=0 loglevel=8"
```

| 试验 | 变更 | 结果 | 退出码 | 日志 |
| --- | --- | --- | --- | --- |
| 1 | 原版 ramdisk | init 在 `Loading virtio_pci_modern_dev.ko` 后重启 | 0（guest 自行 reboot，`-no-reboot` 退出） | `logs/qemu-virt-20261029-041544.log` |
| 2 | 删除 fstab 的 metadata 行 | 同一位置重启 | 0 | `...041646.log` |
| 3 | 删除 modules.load 里的 virtio_pci* | 改在 `Loading virtio-rng.ko` 后重启 | 0 | `...041701.log` |
| 4 | modules.load 只留 blk+mmio | init 走完模块加载、`Switching root`、`ReadFstabFromDt`，35–170 ms 后重启 | 0 | `...041724.log` |
| 5 | 去掉 `force_normal_boot` | 同上 | 0 | `...041746.log` |
| 6 | `boot_devices` 列全 6 个槽 | 同上 | 0 | `...042036.log` |
| 7 | **fstab 换成空文件** | 同上，说明失败与 fstab 内容无关 | 0 | `...042050.log` |
| 8 | metadata 改 `/dev/block/by-name/metadata` | 同上 | 0 | `...042652.log` |
| 9 | fstab 同时放根目录 + `fstab_suffix=ranchu` | 同上 | 0 | `...042841.log` |

每次运行墙钟约 1.3–1.4 秒，guest 时间约 0.95–1.05 秒。日志末尾一致是：

```text
[    0.79] init: Switching root to '/first_stage_ramdisk'
[    0.80] init: [libfs_mgr]ReadFstabFromDt(): failed to read fstab from dt
[    0.83] reboot: Restarting system with command 'bootloader'
```

**判定**：`-M virt` 能启动内核和 first stage，但无法完成 first-stage 挂载。
继续调参的收益低于换环境；30 分钟 timebox 到此为止。

### 两条被排除的 emulator 路线

```text
emulator-30.9.5（内部版本 30.4.5）：
  qemu-system-aarch64-headless: PCI bus not available for hda
  -> ranchu 机器没有 PCI，emulator 固定追加的 PCI 设备全部无法创建

emulator-37.1.11：
  FATAL | Avd's CPU Architecture 'arm64' is not supported by the QEMU2
          emulator on x86_64 host.
  -> 编译期判断；LD_PRELOAD 覆盖 uname 仍报同样错误
```

日志：`analysis/dump/qemu-2026-10-29/logs/emulator30-run1.log`、
`.../emulator37-real-verbose.log`、`.../emulator37-fakeuname.log`。

## 静态分析：classes.dex 的真实布局

`classes.dex` 头部（小端）：

```text
file_size        71061232   0x043c4ef0
header_size      112
string_ids_size  1061   off 0x70
type_ids_size    133    off 0x1104
proto_ids_size   366    off 0x1318
field_ids_size   73     off 0x2440
method_ids_size  656    off 0x2688
class_defs_size  30     off 0x3b08
data_size        50244  off 0x3ec8
```

按 dex 结构算，这个"合法 dex"在 **0x1030c（66,316 字节）** 就结束了。文件剩下
的 **70,994,916 字节** 是一个附加容器：

```text
0x000000..0x02c000   高熵区（约 7.9–8.0 bits/byte），header/索引
0x02c868             递增 u32 表，63,794 项，形似 string_ids
0x06ad34             递增 u32 表，10,412 项，形似 type_ids
0x669000 附近         明文 dex string_data（Lcom/... 开头的类描述符）
0x3386afd             "AdvertiseControl.kt" 明文
0x33f8246             "Lcom/zjwh/.../advertise/AdvertiseControl;" 明文
```

能直接看到的明文类名包括：

```text
Lcom/zjwh/android_wh_physicalfitness/advertise/AdvertiseControl;
Lcom/zjwh/android_wh_physicalfitness/DataBinderMapperImpl;
```

但容器第一个 string 指针（0x52b13e）指向的是高熵数据，不是合法 UTF-8
string_data；说明**字符串表是部分明文、部分加密**，不是简单地把 header 补回去
就能得到可解析 dex。jadx 对原 APK 仍然只输出 30 个壳类，没有
`AdvertiseControl` 的类定义。

**判定**：这不是"header 被改坏、其余全明文"的省事样本；没有运行时 key 或
libnesec 的解密实现，静态还原 class_defs 和 code_item 不可行。

## 静态分析：libnesec 的装载/解密路径

Java 侧（`analysis/jadx/sources`）：

1. `MyApplication.attachBaseContext` 调 `o.a(context, "nesec")` 加载 native 库。
2. `o.a` 先 `System.loadLibrary("nesec")`；失败才从 assets 解出
   `context.getDir("lib")/libnesec.so` 再 `System.load`，并反射修改
   `BaseDexClassLoader.pathList.nativeLibraryDirectories`。
3. `MyJni.load(this, pkg)` 走初始化；Java 侧还有大量 `n01...` native 桥接方法。

`a.auu.a.c()` 的解码规则已复现（Base64 + 循环 XOR `Netease`），关键明文：

```text
libnesec / libnesec64        assets 里的库名
libnesec.so                  filesDir/templib 下的落盘名
BUGRPT_SWITCH                meta-data 开关
x86 / x86_64 / arm64-v8a     ABI 分支
extract_switch_0 / provider_switch_1 / shell_limit_0
```

`MyJni` 的 asset 解包路径会**把前 4 个字节 XOR 0x37（55）**，且只对
`libnesec` / `libnesec64` 生效。但本 APK 的 `assets/` 里并没有这两个文件
（`unzip -l` 确认），所以这个 fallback 在当前版本是死路径；真正加载的是
`lib/arm64-v8a/libnesec.so`。

Native 侧：

| 文件 | 架构 | 大小 | 特征 |
| --- | --- | --- | --- |
| `lib/arm64-v8a/libnesec.so` | AArch64 | 1,846,096 | section 被改名为 `.gnu.fragment` / `.gnu.draft` / `.gnu.stub`，dynstr 全是乱码 |
| `lib/arm64-v8a/libnesec-x86.so` | x86-64 | 2,034,576 | 同一套改名 section，是给 libndk/宿主用的变体 |
| `lib/arm64-v8a/libnetseckit-4.2.4.so` | AArch64 | 1,516,424 | 独立的 netsec kit |

`readelf -Ws libnesec.so` 只能看到 `strcpy/popen/mmap/dlopen` 等导入；导出符号名
同样是乱码，`Java_*` 和 `JNI_OnLoad` 都不可见，说明 JNI 注册和字符串都在运行时
解密。仅靠静态 `strings` 拿不到解密算法。

## 验收判定

| 条件 | 结果 |
| --- | --- |
| 至少一个 dex 的 `class_defs_size` 远大于 30 | 未达成 |
| 类定义里有 `AdvertiseControl` | 未达成（只有明文字符串，没有 class_def） |
| jadx 能打开并显示方法体 | 未达成 |
| 可重复的 dex 提取流程 | 未达成（qemu 环境在 first-stage 挂载处失败） |

## 下一条最有把握的路线

优先级 1：**ARM64 真机（root）+ frida-server**。这是唯一能绕开 libndk 翻译层、
又能直接读 ART 内存的环境。

```bash
adb root
adb push frida-server-17.2.15-android-arm64 /data/local/tmp/frida-server
adb shell chmod 755 /data/local/tmp/frida-server
adb shell '/data/local/tmp/frida-server &'
frida-ps -U | grep -i 运动世界

frida-dexdump -U -f com.zjwh.android_wh_physicalfitness \
  -o analysis/dump/device --sleep 12
```

导出的每个 dex 先验头：

```bash
python3 - <<'PY'
import struct,sys,glob
for f in sorted(glob.glob('analysis/dump/device/*.dex')):
    b=open(f,'rb').read(112)
    n=struct.unpack_from('<I',b,0x60)[0]
    print(f, 'class_defs_size=',n)
PY
```

`class_defs_size` 远大于 30 的那个再交给 jadx：

```bash
jadx -d analysis/jadx-device analysis/dump/device/classes.dex
rg -l 'class AdvertiseControl' analysis/jadx-device
```

优先级 2：**ARM64 云主机原生跑同一个 AVD**（GCE T2A / AWS Graviton + KVM）。
宿主是 aarch64 时 emulator 37.1.11 不会再触发架构检查，可以直接用
`emulator -avd arm64-api33`，再按上面的 Frida 流程走。

优先级 3：**BlackDex 补丁包**（`~/agent-src/tools/BlackDex/release/BlackDex64-patched.apk`）
在 ARM64 真机上再试；Android 13 的 Java 兼容问题已修通，剩下的只是 native hook
需要真实 ARM64 执行环境。

## 复现与产物

```text
tools/qemu-boot-attempt.sh                      QEMU 启动脚本（可改 RAMDISK/TIMEOUT）
analysis/dump/qemu-2026-10-29/logs/             全部串口日志（含每次重启点）
analysis/dump/qemu-2026-10-29/partitions/       GPT 分区：vbmeta.img、super.img
analysis/dump/qemu-2026-10-29/lp/               lpunpack 出来的 system/vendor/product/...
analysis/dump/qemu-2026-10-29/boot-virt/        测试用磁盘副本和改过的 ramdisk
analysis/dump/classes.dex                       从 APK 抽出的壳 dex
```

注意：`analysis/dump/` 已在 `.gitignore` 里，日志和镜像副本不入库。
