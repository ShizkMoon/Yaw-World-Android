# Windows 11 上复刻 NIS 脱壳（运动世界校园 7.4.01）

## 结论

在 Windows 11 + WHPX 上按 `docs/12-dex-extraction-and-auth.md` 的路线重新脱壳成功。
7.4.01 的壳不再解出 2 个 dex，而是解出 8 个互不重复的 dex（合计 67,333 个
class_defs，71,286,092 字节）。8 个全部通过 `file_size` 与实际字节数、adler32
与头部 checksum 的双重校验。

| # | 匿名段（本次运行地址，ASLR 每次变） | 文件大小 | class_defs | adler32 | 内容 |
| --- | --- | --- | --- | --- | --- |
| 1 | `7df5d4cea000-7df5d51ac000` | 4,986,780 | 5,890 | `0x390b100e` | kotlin/reflect、rxjava1 |
| 2 | `7df5d51ad000-7df5d5a5f000` | 9,117,500 | 9,039 | `0xf8ee5d98` | 业务主 dex（5,394 个 app 类）+ flutter embedding |
| 3 | `7df5d5a60000-7df5d63be000` | 9,819,880 | 8,565 | `0xb344bce2` | 1,233 个 app 类（含全部 entity）+ yfanads、tianmu、小米推送 |
| 4 | `7df5d63bf000-7df5d6cde000` | 9,560,368 | 9,744 | `0x2aa76519` | 华为 HMS、京东广告、小米广告、OBS |
| 5 | `7df5d6cdf000-7df5d7548000` | 8,817,496 | 8,238 | `0x3ccc9f77` | Google、jackson、个推、极验 |
| 6 | `7df5d7549000-7df5d7dda000` | 8,980,676 | 8,675 | `0x56e90ee9` | 穿山甲、字节 msdk |
| 7 | `7df5d7ddb000-7df5d86e8000` | 9,486,952 | 8,541 | `0x7ff713c9` | 高德、adgain、glide、tfliteaisport |
| 8 | `7df5d86e9000-7df5d90f1000` | 10,516,440 | 8,641 | `0x89a3827f` | androidx camera / datastore / work |

产物：

- `analysis/dump/business.dex` = 表内 #2，jadx 输出 `analysis/jadx-business/`
- `analysis/dump/entity.dex` = 表内 #3，jadx 输出 `analysis/jadx-entity/`
- 其余 6 个解包后的 dex 与原始段转储留在 `analysis/dump/win/`
  （`seg-<addr>.dex`、`seg-<addr>.bin`、`manifest.json`）

8 个 dex 的 class descriptor 互不重叠（重复描述符 0 个），说明它们是同一套
multidex，不是同一文件的多份拷贝。

## 环境

| 项 | 值 |
| --- | --- |
| 宿主 | Windows 11 专业工作站版，i9-13980HX，32 GB RAM |
| 虚拟化 | Hyper-V 已启用；`HypervisorPlatform` 功能显示 Disabled，但 `emulator -accel-check` 报 `WHPX(10.0.26300) is installed and usable` |
| SDK 根 | `C:\Users\Administrator\agent-src\tools\android-sdk` |
| cmdline-tools | `C:\Users\Administrator\agent-src\tools\android-cmdline-tools\cmdline-tools\bin` |
| emulator | 37.2.13.0 |
| platform-tools | 37.0.1 |
| system image | `system-images;android-36;google_apis;x86_64`（`x86_64-36_r07.zip`） |
| 镜像指纹 | `google/sdk_gphone64_x86_64/emu64xa:16/BE2A.250530.026.F3/13894323:userdebug/dev-keys` |
| AVD | `CampusRun_API36`（pixel_6，data 8G，RAM 4096，8 核，`swiftshader_indirect`） |
| 目标 APK | `apk/base.apk` = 7.4.01，versionCode 409，`primaryCpuAbi=arm64-v8a`，sha256 `59d8fd591516901cd2f5c312e10bcddb6fc22e253d8aa98bb0d1e67a3c7bde61`（与 `docs/archive/28-windows-port-plan.md` 记录的 apk101 渠道值一致） |
| JDK | `C:\Users\Administrator\agent-src\tools\jdk21` |
| jadx | 1.5.6 |

`ro.debuggable=1`、`ro.build.type=userdebug` 来自镜像本身，`adb root` 直接可用。
`/system/lib64/libndk_translation.so` 存在，`ro.product.cpu.abilist=x86_64,arm64-v8a`，
应用以 arm64 翻译方式运行，业务 UI（协议弹窗）正常出现，截图
`analysis/dump/win/screen1.png`。

## 安装与建 AVD

```bash
SDK='C:\Users\Administrator\agent-src\tools\android-sdk'
CTL=/c/Users/Administrator/agent-src/tools/android-cmdline-tools/cmdline-tools/bin
yes | $CTL/sdkmanager.bat --sdk_root="$SDK" \
  "platform-tools" "emulator" "platforms;android-36" "build-tools;36.0.0" \
  "system-images;android-36;google_apis;x86_64"

echo no | $CTL/avdmanager.bat create avd -n CampusRun_API36 \
  -k "system-images;android-36;google_apis;x86_64" -d pixel_6 --force
```

`config.ini` 调整（`~/.android/avd/CampusRun_API36.avd/config.ini`）：

```text
disk.dataPartition.size=8G
hw.ramSize=4096
hw.cpu.ncore=8
hw.gpu.enabled=yes
hw.gpu.mode=swiftshader_indirect
vm.heapSize=512
fastboot.forceColdBoot=yes
fastboot.forceFastBoot=no
firstboot.bootFromLocalSnapshot=no
firstboot.bootFromDownloadableSnapshot=no
```

坑一：`avdmanager` 在 `--sdk_root` 指向非标准布局时把 `image.sysdir.1` 写成
`android-sdk\system-images\...`，emulator 启动时报
`Broken AVD system path. Check your ANDROID_SDK_ROOT value`。改成
`image.sysdir.1=system-images\android-36\google_apis\x86_64\`（相对 SDK 根）即可。
顺手用的脚本：`C:\Users\Administrator\agent-src\tools\android-sdk\fix-sysdir.py`。

启动（无窗口，避免抢焦点）：

```bash
cd /c/Users/Administrator/agent-src/tools/android-sdk/emulator
./emulator.exe -avd CampusRun_API36 -no-window -no-audio -no-boot-anim \
  -no-snapshot -gpu swiftshader_indirect -accel on -memory 4096 -cores 8 \
  -port 5554 > ../emulator-5554.log 2>&1 &
adb -s emulator-5554 wait-for-device
adb -s emulator-5554 shell getprop sys.boot_completed   # 1
adb -s emulator-5554 root                               # restarting adbd as root
adb -s emulator-5554 shell getprop ro.debuggable        # 1
```

## 装包与取内存

```bash
A='adb -s emulator-5554'
$A install -r -d apk/base.apk            # 331 MB，6.5 秒
$A shell am start -W -n com.zjwh.android_wh_physicalfitness/.mvi.splash.SplashActivity
$A shell pidof com.zjwh.android_wh_physicalfitness      # 3938（本次）
```

`/proc/3938/cmdline` 里进程名就是包名，`TracerPid: 0`，全程没有装过
frida-server，只做 `dd` 读 `/proc/<pid>/mem`。

扫段（`tools/scan-anon.sh`，推送到 `/data/local/tmp` 执行）：

```bash
$A push tools/scan-anon.sh /data/local/tmp/scan-anon.sh
$A shell "chmod 755 /data/local/tmp/scan-anon.sh; /data/local/tmp/scan-anon.sh 3938" \
  > analysis/dump/win/anon-scan.txt
```

531 个匿名 rw-p 段，其中 8 个段首是 `30 33 38 00`（`038\0`）。段首即 dex 起点，
段长度正好等于 `file_size + 4` 向上取整到页。

坑二：设备上的 `mksh` 算术是 32 位有符号，`$((0x7df5d4cea000 / 4096))` 会溢出成
负数，`dd` 报 `dd: bad -176918`。改成把页号按十六进制字面量交给 `dd`：
`skip=0x${start%???}`（页对齐地址去掉末三位十六进制就是页号）。

坑三：`adb shell` 走 pty，二进制会做 LF→CRLF 转换（4096 字节变 4107 字节）。
二进制一律用 `adb exec-out` 或先 `dd` 到 `/data/local/tmp` 再 `adb pull`。

拉段：

```bash
START=0x7df5d51ad000
PAGES=2226
$A shell "dd if=/proc/3938/mem of=/data/local/tmp/seg-7df5d51ad000.bin \
  bs=4096 skip=0x7df5d51ad count=$PAGES"
$A pull /data/local/tmp/seg-7df5d51ad000.bin analysis/dump/win/
```

补头与校验（`tools/verify-dump.py`，一次处理多个段）：

```bash
python tools/verify-dump.py analysis/dump/win analysis/dump/win/seg-*.bin
```

剥掉 4 字节 magic 后，头部字段整体前移，读偏移是 `checksum=0x04`、
`file_size=0x1c`、`header_size=0x20`、`endian_tag=0x24`、`class_defs_size=0x5c`。
一开始按标准布局读 `0x08` 当 checksum，8 个 dex 全报 MISMATCH；改到 `0x04` 后全
match。

校验输出：

```text
seg-7df5d4cea000.dex   size=4986780 class_defs=5890 strings=30649 adler=0x390b100e/match len_ok=True
seg-7df5d51ad000.dex   size=9117500 class_defs=9039 strings=56890 adler=0xf8ee5d98/match len_ok=True app.base_run_pimpl,app.gee_token,app.unauthorized,nis.sdk,flutter
seg-7df5d5a60000.dex   size=9819880 class_defs=8565 strings=66194 adler=0xb344bce2/match len_ok=True app.base_run_pimpl,app.gee_token,app.unauthorized,app.all_loc_json
seg-7df5d63bf000.dex   size=9560368 class_defs=9744 strings=67753 adler=0x2aa76519/match len_ok=True nis.sdk,flutter
seg-7df5d6cdf000.dex   size=8817496 class_defs=8238 strings=57574 adler=0x3ccc9f77/match len_ok=True app.gee_token
seg-7df5d7549000.dex   size=8980676 class_defs=8675 strings=45571 adler=0x56e90ee9/match len_ok=True app.unauthorized
seg-7df5d7ddb000.dex   size=9486952 class_defs=8541 strings=60040 adler=0x7ff713c9/match len_ok=True
seg-7df5d86e9000.dex   size=10516440 class_defs=8641 strings=82606 adler=0x89a3827f/match len_ok=True
```

sha256（解包后、补头后）：

```text
#1 c766ca9a6649634ac728a68337027cfd4290dfe431b49b0305b9099c47006b66
#2 01fc522ae0f8d8f017822de3067ad2afd60f997c41e555357ba9e638374d0c61  business.dex
#3 5a9d80fb0ccc69040e62192d443371be947b4b0eb49fac74a0ceff4674a55c3f  entity.dex
#4 499e33bbb7ed4c0f6fa27507984619a684cb51b86c23a8671a0bec52e6c1a87c
#5 4ac7f319d68b2cc0fc6f6e28348950cf961d879cba991f68cbf424e389cd222c
#6 07c36a3a77b50c864e0d60d9d7700a097995823dd8df3cbdec97914365a6df25
#7 cc15973ff06760f18b75ed8df48211759794c1a3c02aa184d5c24f8b1bc90f91
#8 cbde179bddbbfa0da98f849351b45d01cdf91c027a2ce4c3200209c4bd322d03
```

## jadx

```bash
export PATH="/c/Users/Administrator/agent-src/tools/jdk21/bin:$PATH"
export JADX_OPTS="-Xmx8G"
JADX=/c/Users/Administrator/agent-src/tools/jadx/bin/jadx.bat
$JADX -d analysis/jadx-business --no-res analysis/dump/business.dex   # 3,955 个 java，35 个类失败
$JADX -d analysis/jadx-entity  --no-res analysis/dump/entity.dex      # 4,737 个 java，22 个类失败
```

单个 9 MB dex 十几秒跑完，`-Xmx8G` 只是保险；失败类数与 7.3.93 那次（35 个）
同量级，属于 jadx 对个别畸形/超大方法的常规放弃，不是取包问题。

## 验收证据

业务主 dex 反编译出的 `BaseRunPImpl`：

```text
analysis/jadx-business/sources/com/zjwh/android_wh_physicalfitness/mvi/sport/BaseRunPImpl.java
151,794 字节，148 个带方法体的方法签名
:869  public final void getSaveSportRecord(RequestBody params) {
:875  public final void getUploadObsError(String errorMessage, String errorCode, long startTime, RunDataEntity runDataEntity) {
```

`UploadFormatEntity` 在 entity dex 里，类名未被混淆：

```text
analysis/jadx-entity/sources/com/zjwh/android_wh_physicalfitness/entity/UploadFormatEntity.java
:15  private String allLocJson;
:20  private int errorCode;
:23  private String geeToken;
:56  private int unauthorized;
```

`com/zjwh/android_wh_physicalfitness/` 类在 8 个 dex 里的分布：

| dex | app 类数 |
| --- | --- |
| #2 business | 5,394 |
| #3 entity | 1,233 |
| #4 | 280 |
| #6 | 31 |
| #8 | 24 |
| #1/#5/#7 | 0 |

## 与 docs/12 的差异

| 项 | docs/12（7.3.93，Linux） | 本次（7.4.01，Windows 11） |
| --- | --- | --- |
| 版本 | 7.3.93 / 407 | 7.4.01 / 409 |
| payload 数 | 2（业务 dex + netease sdk dex） | 8（一套 multidex，class descriptor 不重叠） |
| 业务 dex | 8,958,176 B / 8,838 class_defs / `0x8a3aed87` | 9,117,500 B / 9,039 class_defs / `0xf8ee5d98` |
| 独立 netease sdk dex | 9,690,004 B / 9,529 class_defs | 没有。`com/netease/nis/` 只剩 5 个类（在 #4），壳的 30 个 `com.netease.nis.wrapper` 类仍在 APK 的 `classes.dex` 里 |
| entity 位置 | 与业务同 dex（`analysis/jadx-business`） | 单独 dex（#3），`analysis/jadx-entity` |
| 段地址 | `7b9e76456000` 起的两段 | `7df5d4cea000` 起连续 8 段，每段长度 = `file_size+4` 页对齐 |
| 虚拟化 | Linux KVM | Windows 11 WHPX（emulator 37.2.13） |
| 二进制传输 | `adb pull` | `adb pull` 可用，但 `adb shell` 直出会 CRLF 污染，必须 `exec-out` |
| 头部读偏移 | 文档给的是补头后的 `0x20` | 剥头状态下 checksum 在 `0x04`，file_size 在 `0x1c`，class_defs 在 `0x5c` |

其他：`apk/base.apk` 里只有 `classes.dex`（71,534,700 B，壳），没有任何
`classes2.dex` 之类的明文 dex，8 个 payload 全部来自壳的运行时解密。

## 已知边界

- 根目录 `manifest.json` 还写着 7.3.93 / 407 / sha256 `1eefb0bd...`，那是旧 APK 的记录；`apk/base.apk` 现在是 7.4.01，两份数据对不上。该文件不在本次可写范围内，未改。
- 只扫了每个匿名段的段首。若某 payload 落在更大段的中部，本方法会漏；本次 8 个
  段的长度与 `file_size+4` 页对齐精确吻合，漏掉第九个 dex 的可能性低但没有做全
  内存 `038` 模式扫描来排除。
- dex 顺序与 APK 内 `classesN.dex` 的编号对应关系无法从 APK 直接确认（APK 内只有
  一个壳 dex），表里的编号只是匿名段地址顺序。
- `analysis/jadx-business` 只喂了业务主 dex，跨 dex 引用的 entity/SDK 类型是未解析
  符号；需要看调用链时把 #3 一起喂给 jadx 或先看 `analysis/jadx-entity`。
- 本次只到隐私协议页，没有点「同意」，没有登录，没有验证 docs/12 里的认证链路在
  7.4.01 是否变化。

## 新增脚本

- `tools/scan-anon.sh`：在设备上遍历一个进程的匿名 rw-p 段，打印每段前 16 字节。
- `tools/verify-dump.py`：补 `dex\n`、按头部字段与实际长度校验、算 adler32 与
  sha256、报告业务标记，直接产出可喂 jadx 的 dex。
