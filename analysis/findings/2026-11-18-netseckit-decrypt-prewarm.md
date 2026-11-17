# libnetseckit 响应解密：四个假设的实验（2026-11-18）

目标：通道 0 的响应解密（`w1228bcedf6204eeb`）在模拟器里一直返回空串，`0x33fd8` 的 AES 密钥槽（`x29+0x2248`）从未被写。本轮把四个可能的解释各做一次实验，全部否定；顺带测到三件之前没有的事实。

结论：

| # | 假设 | 结果 | 依据 |
| --- | --- | --- | --- |
| 1 | 先跑三个只吃 Context 的 native（getFingerPrint / getMobileData / getCheckValue），密钥槽会被初始化 | 否定 | 三个 native 各自在 unidbg 缺 JNI 处中断，调用前后 AES 调用点的 16 字节槽完全不变，解密仍返回 `""` |
| 2 | 换成带包名、ApplicationInfo、files/data 目录的包装 Context，native 会走另一条分支 | 否定 | 解密路径的 JNI 调用与裸 Context 完全一致，输出仍为 `""` |
| 3 | 同一信封连续解密两次，第二次用第一次自己写下的密钥 | 否定 | 两次的密钥槽逐字节相同（都是 `a0f3ffe4…`），两次都返回 `""` |
| 4 | `s` 经 RSA 解出的 32 个 ASCII hex 字符可以直接当 AES-256 密钥解 `r` | 否定 | 6 种密钥形态 × ECB / CBC(零 IV) / CBC(worker IV) 共 18 组，PKCS#5 填充全部非法 |

## 0. 复现

```bash
cd tools/unidbg
export JAVA_HOME=/c/Users/Administrator/agent-src/tools/jdk21
./run.sh netsec-lab                        # 四个实验，结果写到 logs/netsec-decrypt-lab.txt
./run.sh netsec-lab @../../some-envelope.json
```

驱动 `src/NetsecDecryptLab.java`，信封默认用 `NetsecDecrypt.SAMPLE`（2026-11-17 08:53:22 抓的
`POST /api/v65/security/checkGeeUse` 真实响应，347 字节）。一次运行约 40 秒，含两次冷启动。

通道 1 的入口有两条分支，每次运行走哪条不定，所以保留了两份完整日志：
`logs/netsec-decrypt-lab.txt`（通道 1 在 `0x20284` 以 `UC_ERR_WRITE_UNMAPPED` 崩，没走到 `poly.a.f`，
.exp4 走实测载荷回退）与 `logs/netsec-decrypt-lab-keys.txt`（通道 1 走到 `poly.a.f`，
拿到运行期公钥，`s` 当场重算并打印 `matches S_PAYLOAD`）。下面引用的行都来自这两份文件。

本轮改动：`NetsecEmu.boot(File, File, boolean)` 增加包装 Context 分支与 `/sys/class/net/wlan0/address`
映射（用 `DeviceProfile.WIFI_MAC`）；`NetsecJni` 增加 Context 包装类、`getContentResolver`/
`getPackageManager`/`getConfiguration`、`getFilesDir`/`getDataDir`/`getCacheDir`、`java/io/File` 方法、
`android/os/Build*` 静态字段、`PackageInfo.firstInstallTime`/`lastUpdateTime`、`Process.myUid`、
`Settings.Secure.getStringForUser`、权限检查返回「已授予」、`poly.a.f` 参数的现场导出。

## 1. 预热三个 native

三个符号是全部 14 个注册 native 里唯一签名只有 `(Ljava/lang/Object;)Ljava/lang/String;` 的三个
（`w7aa090cda25562b5`、`w01c166e77807dbf0`、`w734672804aee66ac`）。Java 层把它们叫 getFingerPrint /
getMobileData / getCheckValue，但 .so 里没有这几个明文名字，所以本轮按符号记录。

每个 native 的实测走向：

| 符号 | 读到的外部资源 | 中断原因 |
| --- | --- | --- |
| `w7aa090cda25562b5` | `/sys/class/net/wlan0/address`、`getFilesDir()`、`files/.CMDatsetRequireRODADV.dat`、`/sys/class/power_supply`、`Settings.Secure.android_id`/`bluetooth_address` | `com/netease/NetSecKit/poly/a->a(I)Ljava/lang/String;`（native 回调 Java 层，dex 未在 VM 里执行） |
| `w01c166e77807dbf0` | `/proc/self/cmdline`、`Resources.getConfiguration()`、`PackageManager.getPackageInfo`、`PackageInfo.versionName`、`Build.SERIAL` | 同上，`poly/a->a(I)` |
| `w734672804aee66ac` | `/proc/self/cmdline`、`Build.SERIAL`、`Settings.Secure.android_id`/`bluetooth_address`、`/proc/net/arp` | `android/bluetooth/BluetoothAdapter->getDefaultAdapter()` |

中断点都在 unidbg 缺的 Java 侧，不是 native 自己拒绝。因此「预热失败是因为 native 判断环境不对」这一层
无法从本轮区分；能确定的是可执行到的部分没有改任何东西：

```text
[aes] call x0..x6 = 0x1271f680 0xe4fff628 0x10 0x12750000 0x70 0xe4fff3c8 0xe4fff3a4
    aes-call#1 keySlot=0xe4fff2e8 key=a0f3ffe40000000000f3ffe470000000 ivPtr=0xe4fff628 iv=edbfdafe...
[exp1] w7aa090cda25562b5 -> out=2 integrityChecks +0
```

三次预热之后每次解密仍然在同一个地址拿到同一串 `a0f3ffe4 00000000 00f3ffe4 70000000`，输出仍为 `""`
（`out=2` 是两个引号）。密钥槽在解密之间的内容确实会变（`f8805c12…` → `04000000…` → `…2f70726f632f7365`
→ `00000000…73620012…`，是 native 自己的栈帧复用），但 AES 调用点读到的永远是那 16 字节栈指针。

x0..x6 这一行同时确认了 §2.6 的调用形状：`x0` 通道对象，`x1` = IV 指针 `0xe4fff628`，`x2` = 16，
`x3` = 密文，`x4` = 0x70 = 112，`x5` = 输出指针，`x6` = 长度指针。

## 2. 包装 Context

`NetsecEmu.boot(..., true)` 交出去的 `ctx` 是 `NetsecJni.ContextStub`（类名 `android/content/Context`，
值是包名），并回答 `getPackageName`、`getApplicationInfo`（`publicSourceDir` →
`/data/app/com.zjwh.android_wh_physicalfitness/base.apk`，`processName` → 包名）、
`getFilesDir`/`getDataDir`/`getCacheDir`/`getNoBackupFilesDir`（`/data/user/0/<pkg>/...` 的
`java/io/File`）、`getPackageResourcePath`/`getPackageCodePath`。

运行结果：

```text
[exp2] context class=android.content.Context value=com.zjwh.android_wh_physicalfitness
[aes] call x0..x6 = 0x1271f020 0xe4fff628 0x10 0x12750000 0x70 0xe4fff3c8 0xe4fff3a4
    aes-call#1 keySlot=0xe4fff2e8 key=a0f3ffe40000000000f3ffe470000000 ivPtr=0xe4fff628 iv=bcfe8bfc...
[exp2] result -> still empty
```

解密过程中 native 只问 `getApplicationInfo()` 与 `ApplicationInfo.publicSourceDir`/`processName`，
一次都没问 `getPackageName`、`getFilesDir`、`getDataDir`。锚点文件存在：`apk/base.apk` 里
`assets/pic_error_78219.png` 1,197,048 字节。所以 Context 能提供的东西不在这条路径的因上。

## 3. 连续解密两次

同一信封在同一个 VM 里连解两次（还多解了两次作为对照，以及通道 1 一次）：

```text
[exp3] first=2 second=2 -> second call still empty
```

两次的 `keySlot`、`key`、`ivPtr`、`iv` 四个字段逐字节相同。同一次运行内 IV 也是固定的：
`logs/netsec-decrypt-lab-keys.txt` 里 boot A 的 7 次解密全部是 `edbfdafed884d486ace58ea61d392e7f`，
boot B（新进程）的 1 次是 `bcfe8bfca590b185fd86e8ff6036244f`。§2.7 写的「IV 每次运行都不同」成立，
但「每次调用都不同」不成立：IV 是一次运行内固定的 16 字节，跨进程才变。密钥槽则跨进程也固定成同样的
栈指针值，说明它跟堆/栈布局走，没有任何「第一次解密写进去」的痕迹。

## 4. `s` 当 AES-256 密钥

先确认 `s` 是谁：`poly.a.f` 的 `sig` 参数就是 `s` 的 128 字节原样（`6a216e6e40083d42d080998307f08780…`
与 `s` 的 base64 解码逐字节相等）。用 native 实际传进去的那把 X509 公钥（1024 位，模数
`00b9a6a953cec18d…`）做公开运算：

```text
[exp4] runtime key: 1024 bit, modulus starts 00b9a6a953ce
[exp4] s RSA/PKCS1 -> 32 bytes ascii=72b8d81b9cc8302b5b977e024d5e1fe6 (matches S_PAYLOAD)
[exp4] s RSA raw   -> 128 bytes, starts 0001 ff...
```

所以 §2.7 里那个 `72b8d81b9cc8302b5b977e024d5e1fe6` 就是 `s` 的载荷：PKCS#1 v1.5 type 1 块
（`00 01 ff ff …`），消息是 32 个 ASCII hex 字符 = 16 字节的十六进制写法。

这把公钥不在 .so 镜像里：模数 `b9a6a953…` 全文件搜不到，它是运行时拼出来的。文件里 0x171990 处的
RSA-1024 SPKI（模数 `00ccb3a6c585be65…`，162 字节）是另一把钥匙，用它开 `s` 得到的是随机串
（`b4ac2b8accdc7994…`），PKCS#1 反填充直接报错。`poly.a.f` 的调用现场因此是本轮唯一拿到运行期公钥的途径
（`NetsecJni.lastX509Key`）。

然后按 §4 的假设试密钥，`r` 的 112 字节、7 个 AES 块，判据是 native 自己的填充校验（末字节 1..16 且
末 n 字节都等于 n）：

| 密钥 | 长度 | ECB | CBC 零 IV | CBC worker IV |
| --- | --- | --- | --- | --- |
| `s` 载荷 ASCII（`37326238…`） | 32 | 非法 | 非法 | 非法 |
| `s` 载荷 hex 解码（`72b8d81b…`） | 16 | 非法 | 非法 | 非法 |
| 载荷前 16 个 ASCII | 16 | 非法 | 非法 | 非法 |
| 载荷后 16 个 ASCII | 16 | 非法 | 非法 | 非法 |
| native 实际读到的密钥槽 | 16 | 非法 | 非法 | 非法 |
| 全零 | 16 | 非法 | 非法 | 非法 |

末尾一块的明文（CBC 下最后一块与 IV 无关，所以两种 IV 给出同一结果）第一字节就是乱码，末字节 `c3`、`81`、
`fb` 之类，没有一组落在合法填充里。`s` 的载荷不是 `r` 的密钥。

## 5. 顺带确认的几件事

- `poly.a.f` 是通道 1（`wee0ce70608106cfb`）入口路径里的调用，不是通道 0 的：`logs/netsec-decrypt-lab-keys.txt`
  里它紧接在 `1. post-prewarm channel 1 … out=""`/`aes-call: not reached` 之后，同一轮运行里通道 0 的
  每次解密都没有碰它；`./run.sh netsec-decrypt` 的输出顺序也一样（通道 0 结果 → `poly.a.f` → 通道 1 结果）。
  `sig` 传的就是信封的 `s`（128 字节逐字节相等）。
- `poly.a.f` 的 `expected` 参数每次运行都变，长度恒为 64 字节，内容是 64 个 ASCII hex 字符
  （其中一次是 `97a8df34d855ab5b8596bc9c99b97981356db30f31f6d19b0d7872eb6c2e16bc`）。`sig` 的明文只有 32 字节，
  两个数组长度都不同，`Arrays.equals` 永远为假。这条完整性校验在模拟器里结构上不可能通过；
  它和 `r` 能不能解开没有因果关系（`r` 的 AES 调用在通道 0 里，先于通道 1 执行）。
- 能不能拿到运行期公钥取决于通道 1 这次走到哪里：`logs/netsec-decrypt-lab-keys.txt` 走到了（`poly.a.f`
  完整跑完），`logs/netsec-decrypt-lab.txt` 没走到（通道 1 在 `0x20284` 就崩，`NetsecJni.integrityChecks`
  全程为 0，`aes-call: not reached`）。两条分支都不依赖预热：`./run.sh netsec-decrypt` 不做任何预热也走到了。
  因此 `NetsecDecryptLab` 在没有抓到公钥时回落到实测载荷常量 `S_PAYLOAD`，抓到时会重算并打印
  `matches S_PAYLOAD` 自校验。
- 通道 1（`wee0ce70608106cfb`）有时在 `0x20284` 以 `UC_ERR_WRITE_UNMAPPED` 崩掉
  （`logs/netsec-decrypt-lab.txt`），有时能走到 `poly.a.f` 并返回 `""`（`logs/netsec-decrypt-lab-keys.txt`）。
  两种走向都与本轮四个假设无关，但它是通道 1 的主要未知。

## 6. 剩下的路

密钥槽 `x29-0x18` 在每次 AES 调用时都是同一串栈指针，四个实验都没能让它变成 16 字节密钥。按现有证据，
密钥不可能来自 Context、预热、上一次解密，也不来自 `s` 的载荷。剩下两个可查的方向：

1. 请求方向：`r` 可能是用客户端自己发出的那个 AES 密钥加密的（也就是 `k` 里被服务端 RSA 包起来的那个），
   客户端把它留在某个全局/JNI 对象里。查法是在 encrypt 调用后记录 `0x33fd8` 的密钥指针**在 worker 里**
   是否已被写过，以及 encrypt 的 `d` 与 response 的 `r` 是否同密钥可互解。
2. 直接量运行期密钥：在真机上对 `0xf6084` 下 Frida hook 读 `args[1]`，或者在模拟器里对 `0xf6148`
   （`ldr q0,[x20]`）下断点，把 `x20` 指向的 16 字节与信封各字段对照。

两条都不在本轮范围内。
