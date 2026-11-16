# unidbg 直接模拟运动世界校园 arm64 native 库（2026-11-17）

## 结论

`libswsport.so` 的 9 个 `getSecretKey` 分支全部跑通，取值与 `docs/15` 逐字一致，
最低验收线（`java` 命令直接跑、`getSecretKey(5)` 返回 33 字符密钥）达成。
`libnetseckit-4.2.4.so` 能加载、14 个 native 全部注册成功，能产出与真机同形态的
`headerSign` 信封（`d`/`h`/`k`/`p`/`t` 五个字段），但反向解密仍在输入格式上卡住。
`libdeepknow-lib.so` 能加载、2 个 native 注册，`getExtraData` 可用但只返回 48 字节
随机数，`getPostParamForDeepknow` 推进到 `Resources.getDisplayMetrics()` 停住。

对「无设备签名服务」路线的判断：密钥侧成立，指纹侧不成立。`getSecretKey` 全部是
编译期常量加 `.init_array` 解码，不需要任何设备特征，一次模拟即可把 7 个非空密钥
固化下来。`headerSign` 与 GeeGuard 参数是设备指纹，模拟器要把 `Context` 的
TelephonyManager、WifiManager、SensorManager、Build 等一整套补齐，才能生成与服务端
期望一致的参数，这部分工作以小时计。

| 库 | 加载 | 调用 | 产出 |
| --- | --- | --- | --- |
| `libswsport.so` | 成功，base `0x12000000`，size `0xc0000` | `getSecretKey(0..8)` | 9 个返回值全部与 `docs/15` 一致 |
| `libnetseckit-4.2.4.so` | 成功，SONAME `libnetsecsdk.so`，base `0x12000000`，size `0x3f0000` | `w3270a03dafee4a0a` / `w30f61757150c7426` | 480 / 492 字符信封；解密全空 |
| `libdeepknow-lib.so` | 成功，base `0x12000000`，size `0x61000` | `getExtraData`、`getPostParamForDeepknow` | 48 字节随机数；后者返回 `null` |

## 环境

- JDK 21.0.13：`C:\Users\Administrator\agent-src\tools\jdk21`
- Maven 3.9.9：`tools/unidbg/apache-maven-3.9.9/`，从
  `https://repo1.maven.org/maven2/org/apache/maven/apache-maven/3.9.9/apache-maven-3.9.9-bin.zip`
  下载。`dlcdn.apache.org` 在本机只返回 196 字节的占位响应，不要走那个源。
- unidbg：`com.github.zhkl0228:unidbg-android:0.9.9`，运行期依赖 16 个 jar，落在
  `tools/unidbg/lib/`（`unidbg-api`、`unicorn 1.0.15`、`capstone 3.1.8`、
  `keystone 0.9.7`、`jna 5.10.0`、`apk-parser 2.6.10` 等）。
- 构建：

```bash
cd tools/unidbg
JAVA_HOME=/c/Users/Administrator/agent-src/tools/jdk21 \
  ./apache-maven-3.9.9/bin/mvn -q -B dependency:copy-dependencies \
  -DoutputDirectory=lib -DincludeScope=runtime
./run.sh build
```

## 四个必须知道的坑

第一，`AndroidResolver(23)` 必须在 `loadLibrary` 之前挂上。缺了它每个 `DT_NEEDED`
都会失败（`libswsport.so load dependency libc.so failed`），`JUMP_SLOT` 重定位停在
磁盘上的 PLT0 地址 `0x10020`，第一次 `bl` 进导入函数就报
`UC_ERR_FETCH_UNMAPPED address=0x10020`。加上之后 unidbg 用自带的
`android/sdk23/lib64/libc.so` 等顶替。

第二，unidbg 不认宿主路径。`libnetseckit` 会 `open(ApplicationInfo.publicSourceDir)`，
`SimpleFileIO` 必须拿到宿主 `File`。写成 `new SimpleFileIO(oflags, new File(pathname), pathname)`
会得到 `file not exists: \data\app\com.zjwh.android_wh_physicalfitness\base.apk`，
加密直接返回空串。`NetsecEmu` 现在把 `args[1]` 的宿主文件塞进 `IOResolver`。

第三，`AbstractJni` 是抽象类但没有任何抽象方法，必须写成匿名子类实例化，再用
`vm.setJni(...)` 挂上。库在 `JNI_OnLoad` 里发 JNI 调用时缺它会直接抛
`Please vm.setJni(jni)`。

第四，`libnetseckit` 的注册闸门是静态字段读取，不是函数调用。`JNI_OnLoad` 先
`FindClass(com/netease/NetSecKit/poly/a)`，再 `GetStaticIntField` 读 `o` 和 `p`，
两者为 0 才走到 `0x28648` 的 `RegisterNatives`。`NetsecJni.getStaticIntField` 对
`com/netease/NetSecKit/poly/*` 一律返回 0，`docs/21` 里「RegisterNatives 未确认」
的问题就此关闭。

## libswsport.so

```bash
cd tools/unidbg && ./run.sh swsport
```

`SportJniUtils.getSecretKey(I)Ljava/lang/String;` 是静态导出 `0x1198c`，跳转表在
`0x737b8`，`index > 6` 返回空串。

| index | 长度 | 值 |
| --- | --- | --- |
| 0 | 36 | `06cd0220-2b46-482d-9d51-58bab113d9cb` |
| 1 | 15 | `756KKPKRT78jhgJ` |
| 2 | 16 | `SWCampus2019Run_` |
| 3 | 16 | `2019630bluetooth` |
| 4 | 228 | `725BF893F04369C0B7601752025194DB0153DC846346E5267ECB327AA4002EC566ADA67C26F6DB28A2A4EC57867038DEE3678D8BC0878DCC94505DF38DB4B38B5B7EC8F44FD03E29FDD665CEE2735A30D90BB478B1E4C35B10838DAD5A003555A06CC98139F378A05ADFBC7EFBB1D4B2E6EC` |
| 5 | 33 | `2slhe02lsfiwowlcixisla_sls-_slaor` |
| 6 | 32 | `pKXu#PHLOzx78x#%A55O4dzdhzBCqw7h` |
| 7 | 0 | 空串 |
| 8 | 0 | 空串 |

整个过程只调用了 `NewStringUTF`，不需要 `vm.setJni`，因为 `libswsport.so` 没有
`JNI_OnLoad`。

## libnetseckit-4.2.4.so

### 注册

`JNI_OnLoad` 在 `0x28648` 调 `RegisterNatives(com/netease/NetSecKit/factory/JNIFactory, 14)`，
方法表在运行时构造于 `0x12181120`。14 个符号的完整签名与偏移：

| 符号 | 签名 | 偏移 |
| --- | --- | --- |
| `w1228bcedf6204eeb` | `(Ljava/lang/Object;Ljava/lang/String;)Ljava/lang/String;` | `0x204b0` |
| `w3270a03dafee4a0a` | 同上，`t=0` 加密通道 | `0x20058` |
| `wee0ce70608106cfb` | 同上 | `0x20284` |
| `w30f61757150c7426` | 同上，`t=1` 加密通道 | `0x1fe2c` |
| `w101e1ab92f282335` | `(Ljava/lang/Object;Ljava/lang/String;[B)I` | `0x1fc10` |
| `w5dbd0f6bd72afff7` | `(Ljava/lang/Object;Ljava/lang/String;)[B` | `0x20ba4` |
| `w97c82a1471981172` | `(Ljava/lang/Object;Ljava/lang/String;)I` | `0x1fd00` |
| `w7aa090cda25562b5` | `(Ljava/lang/Object;)Ljava/lang/String;` | `0x21534` |
| `w183a9e5310205b79` | `(Ljava/lang/Object;Ljava/lang/String;)Ljava/lang/String;` | `0x206dc` |
| `w92bbe0960670a111` | 同上 | `0x20940` |
| `w534b93edf14c9e3b` | 同上 | `0x2106c` |
| `we3f5598dde26215d` | 同上 | `0x212d0` |
| `w01c166e77807dbf0` | `(Ljava/lang/Object;)Ljava/lang/String;` | `0x21e70` |
| `w734672804aee66ac` | `(Ljava/lang/Object;)Ljava/lang/String;` | `0x20e08` |

### 信封

输入 `{"a":1}` 经 base64 得到 `eyJhIjoxfQ==`（12 字符），通道 0 返回 480 字符串，
通道 1 返回 492 字符串，每次运行都不同（`/dev/urandom` 参与）：

```text
enc0 = {"d":"HWgWTfPXcYbzNlXsuXJ0PF1FA31VTFGcX/TwQDZl+8iEq..." , "h":"f3a8873dd9d941e1a5236d946f11d6d8","k":"...","p":"101","t":"0"}
enc1 = {"d":"uUCpK6GyaTlNsGnvUdZJCWY/leE+US7XtLQK2p3neZE..." , "h":"641a20a9...a57c54f","k":"...","p":"101","t":"1"}
```

字段长度：`d` 236 字符（base64）、`k` 172（通道 0）/ 152（通道 1）字符、
`h` 32 个十六进制字符（`t=0`，MD5 形态）或 64 个（`t=1`，SHA-256 形态）、
`p` 恒为 `101`。真机抓包里 `<len=1568>` 是同一结构，`d` 更长，因为输入是完整设备
JSON，当前只喂了 12 字符的 `{"a":1}`。

### APK 校验

native 打开 `publicSourceDir` 并校验内容，不是只看文件是否存在：

| 指向的文件 | 结果 |
| --- | --- |
| `apk/base.apk`（331 MB，真实包） | 正常产出信封 |
| 228 字节的 zip，里面只有一个 108 字节的假 `classes.dex` | 返回空串 |
| 10 字节的文本文件 | 返回空串 |

所以这条路必须带真实 APK，或者至少构造一个通过它解析的 zip（v2/v3 签名块大概率在
检查范围内，未验证）。

### 反向解密

`w1228bcedf6204eeb`（通道 0）和 `wee0ce70608106cfb` 对整段信封、单独 `d` 字段、
带引号的原串都返回空串，并且在返回前没有发出任何 JNI 调用。两个函数的头部都是
`operator new(0xb0)` + 构造函数 `0x984b0(env, ctx, str)` + 虚调用 `[vtable+0x70]`
返回 `bool`，`false` 时走 `0x2010c` 的 `NewStringUTF("")`。也就是对象在 `init()`
里就把输入判掉了，还没轮到 `Context`。

其余 4 个符号是摘要，不是解密器，同一输入两次运行的输出完全相同：

| 符号 | 对 `eyJhIjoxfQ==` 的输出 | 形态 |
| --- | --- | --- |
| `w183a9e5310205b79` / `w92bbe0960670a111` | `BFA0B22343DD7716D98EEF5212E915A4` | 32 字符十六进制，两符号同值 |
| `w534b93edf14c9e3b` | `B91E53630BF5305F625D6BB807C3D63DC03D5FF3` | 40 字符 |
| `we3f5598dde26215d` | `E3432070B67BF1799720CC111B20DB5CC833D9AC` | 40 字符，另一种盐 |

这 4 个都不是输入的直接 MD5/SHA-1（`md5("eyJhIjoxfQ==")` = `6F659EDD...`，
`sha1` = `1142BF9E...`），试了 13 个常见盐（`netease`、`ntes`、`yidun` 等）也没有命中，
说明盐是二进制常量或者密钥来自初始化时的随机数之外的固定表。

`w7aa090cda25562b5`、`w01c166e77807dbf0`、`w734672804aee66ac`、
`w101e1ab92f282335`、`w5dbd0f6bd72afff7`、`w97c82a1471981172` 在当前桩下全部返回
`null`，需要真实的 `Context` 内部状态（设备信息对象），不是签名问题。

## libdeepknow-lib.so

`JNI_OnLoad`（`0x10f20`）注册 2 个 native 到 `com/geetest/mobinfo/GtMobHelper`：
`getPostParamForDeepknow(Lcom/geetest/mobinfo/ConfigInterface;Landroid/content/Context;)[B`
在 `0x10ee8`，`getExtraData(Landroid/content/Context;Ljava/lang/String;)[B` 在 `0x10f18`。

`getExtraData(ctx, "campus")` 返回 48 字节，`NewByteArray(48)` + `SetByteArrayRegion`，
每次运行都不同（两次样本 `a8e25318c2e8993a...`、`b0fdb492eb386a7e...`），全程没有
`socket`/`connect` 系统调用，是纯本地计算，形态更像随机 IV 或填充，不是稳定的设备 token。

`getPostParamForDeepknow` 需要 `ConfigInterface` 对象。一路补桩，按出现顺序：

| # | 缺失项 | 处理 |
| --- | --- | --- |
| 1 | `ConfigInterface.getMobConfigMap()Ljava/util/Map;` | 返回包着 `HashMap` 的 `ProxyDvmObject` |
| 2 | `java/util/HashMap.containsKey("reinforce")Z` | 返回 `true`，否则函数立刻返回 `null` |
| 3 | `ConfigInterface.getGlobalHelper()Z` | 返回 `false`（`true` 未测） |
| 4 | `Context.getPackageManager()Landroid/content/pm/PackageManager;` | 桩对象 |
| 5 | `Context.getApplicationInfo()Landroid/content/pm/ApplicationInfo;` | `publicSourceDir` / `processName` |
| 6 | `PackageManager.getApplicationLabel(ApplicationInfo)CharSequence` | 返回 `运动世界校园` |
| 7 | `java/net/URLEncoder.encode(String,String)String` | 用 JDK 的同名方法实现 |
| 8 | `Context.getPackageName()String` | `com.zjwh.android_wh_physicalfitness` |
| 9 | `PackageManager.getPackageInfo(String,I)PackageInfo` | 自建 `PackageInfoObject` |
| 10 | `PackageInfo.versionName` / `versionCode` | `7.3.93` / `407` |
| 11 | `IntentFilter.<init>(String)` + `Context.registerReceiver(...)Intent` | action 是 `android.intent.action.BATTERY_CHANGED`，调用 4 次，返回 `null` |
| 12 | `Context.getResources()Landroid/content/res/Resources;` | 桩对象 |
| 13 | `Resources.getDisplayMetrics()Landroid/util/DisplayMetrics;` | **卡点** |

`Resources.getDisplayMetrics` 之后没再前进，因为屏幕分辨率、密度、`Configuration`
都属于同一组设备指纹，逐个补下去会连到 `TelephonyManager`、`WifiManager`、
`SensorManager`、`Build.*`。目前没有观察到任何网络调用，GeeGuard 这一段是本地采集。

## 复现

```bash
cd tools/unidbg
./run.sh swsport                       # 9 个 index
./run.sh swsport 5                     # 单值，2 秒内
NETSEC_PROBE=1 ./run.sh netsec         # 信封 + 6 个未探符号（约 60 秒，要读 331 MB APK）
./run.sh deepknow campus               # getExtraData + getPostParamForDeepknow
```

日志在 `tools/unidbg/logs/`：`swsport.log`、`netsec.log`、`netsec-register.txt`
（14 个符号与闸门）、`deepknow.log`。

## 剩余工作量

| 工作 | 估计 | 卡在哪 |
| --- | --- | --- |
| netseckit 解密 | 4-8 小时 | 需要真机抓包里配套的 `d`/`k` 与请求体，或者反向 `0x984b0` 构造函数里的输入格式判断 |
| deepknow 完整参数 | 6-12 小时 | 13 个 stub 之后还有 DisplayMetrics/Configuration/Telephony/Wifi/Sensor 一组，且要填合理值 |
| 无签名服务端到端 | 未定 | 即使本地产出参数，服务端是否接受模拟器指纹未验证 |

## 未决问题

1. `headerSign` 的 `h` 在 `t=0` 时是 32 位十六进制、`t=1` 时 64 位，是否只是 MD5/SHA-256
   的摘要长度差异，还是要和 `d` 一起参与某种校验，未验证。
2. native 返回的信封曾被观察到带首尾双引号和换行（483 字符），当前构建返回干净 JSON。
   差异来自哪次改动未定位，`NetsecEmu.normalize()` 对两种形态都能处理。
3. `getMobConfigMap` 里真实 APK 会放哪些键（目前只塞了 `reinforce`），需要读
   `classes.dex` 里 `ConfigInterface` 的实现类。
4. 只含真实签名的精简 APK 能否通过 `libnetseckit` 的校验，未测；如果能，就可以把
   331 MB 的依赖降到一个几 MB 的夹具。
