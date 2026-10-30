# 2026-10-29 原生 salt：getSecretKey(5) 证据记录

对象：`lib/arm64-v8a/libswsport.so`
（sha256 `f85fd2e96003b5c4cbc09c8acf67a5c121279e0f3b1e6bcdf95ca471326db3b0`）
与 `lib/armeabi-v7a/libswsport.so`（来自 `apk/base.apk`）。

## 结论

```text
SportJniUtils.getSecretKey(5) = "2slhe02lsfiwowlcixisla_sls-_slaor"   (33 chars)
```

状态：**confirmed**（静态，双 ABI 交叉验证 + 全函数模拟）。来源：`.data` 中的
编译期常量，由 `.init_array` 构造函数在库加载时原地解码；不读资源、不读系统属性、
不依赖运行时状态。

## 1. 实现位置

```console
$ readelf --dyn-syms -W lib/arm64-v8a/libswsport.so | grep getSecretKey
238: 000000000001198c 1116 FUNC GLOBAL DEFAULT 10 Java_com_zjwh_sw_sport_SportJniUtils_getSecretKey
```

- vaddr `0x1198c`，长度 1116 → 结束于 `0x11de8`（下一个函数 `getBluetoothInfo`）。
- 静态导出，仓库里没有 `RegisterNatives` 调用；Java 声明在
  `com/zjwh/sw/sport/SportJniUtils.java:15`。
- 参数：`(JNIEnv*, jclass, jint index)`。

## 2. 跳转表

```console
$ od -A x -t d4 -j 0x737b8 -N 28 lib/arm64-v8a/libswsport.so
0737b8     -400848     -400440     -400484     -400452
0737c8     -400640     -400428     -400104
```

基址 `0x737b8`，`cmp w2, 6; b.hi 0x11b60` 越界返回空串。

| index | 目标 | `.data` 块 | 值 |
| --- | --- | --- | --- |
| 0 | 0x119e8 | +0x30 | `06cd0220-2b46-482d-9d51-58bab113d9cb` |
| 1 | 0x11b80 | +0x60 | `756KKPKRT78jhgJ` |
| 2 | 0x11b54 | +0x70 | `SWCampus2019Run_` |
| 3 | 0x11b74 | +0x10 | `2019630bluetooth` |
| 4 | 0x11ab8 | +0x90 | 228 char hex（见 §4） |
| 5 | 0x11b8c | +0x180 | **`2slhe02lsfiwowlcixisla_sls-_slaor`** |
| 6 | 0x11cd0 | +0x1b0 | `pKXu#PHLOzx78x#%A55O4dzdhzBCqw7h` |
| >6 | 0x11b60 | 0x737d4 | `""` |

index 5 路径只有一次 `append`：

```text
0x11b8c  adrp x20, 0xab000
0x11b90  add  x20, x20, 0x180
0x11b94  mov  x0, x20
0x11b98  bl   strlen
0x11b9c  mov  x2, x0
0x11ba0  add  x0, sp, 8
0x11ba4  mov  x1, x20
0x11ba8  bl   0x4b634        ; std::string::append
0x11bac  ... NewStringUTF(env, str)
```

## 3. 谁解码 `.data`

`.data` 在文件里是密文（vaddr `0xab000` / file `0x9b000`），load 时由
`.init_array`（vaddr `0xa5ec8`）前两项解码：

```console
$ readelf -rW lib/arm64-v8a/libswsport.so | grep -E "0a5ec8|0a5ed0"
00000000000a5ec8  000000ff00000101 R_AARCH64_ABS64  00000000000126dc .cd5765693121233981723 + 0
00000000000a5ed0  0000012400000101 R_AARCH64_ABS64  0000000000013114 .cd14542015180467461159 + 0
```

`0x126dc` 原地重写 `.data`（Unicorn 计数 493 条指令），`0x13114` 156 条。
两个函数只做逐块位选择 `((b+A)&M) | ((K-b)&~M)`，块间常量不同；无 JNI 调用、
无文件/属性访问。`.bss` 的 `0xbf848` / `0xbf84c` 只被不透明谓词读取（恒 0）。

## 4. 密文与明文

arm64（33 字节 + NUL）：

```console
$ od -A x -t x1z -j 0x9b180 -N 34 lib/arm64-v8a/libswsport.so
09b180 d2 13 14 18 1d d0 d2 14 13 1e 19 0f 17 0f 14 23
09b190 19 08 19 13 14 21 27 13 14 13 d5 27 13 14 21 17
09b1a0 12 00
```

解码后：

```text
2slhe02lsfiwowlcixisla_sls-_slaor
```

arm32（vaddr `0x58180` / file `0x57180`，34 字节含 NUL）：

```text
0ecdece8e3100eeccde2e7d1e9d1ecdde7d8e7cdecdfb9cdeccd2bb9cdecdfe9ce00
```

解码函数 `0x9f34`（init_array vaddr `0x564e0` → `0x9f35` / `0xa609`），该块在
`0xa262`–`0xa284` 使用：

```text
rsb.w r3, r1, 0x2c ; adds r1, 0x53 ; and r3, 0x73 ; and r1, 0x8c ; orrs r1,r3 ; eor r1, 0x20
=> out = (((b + 0x53) & 0x8c) | ((0x2c - b) & 0x73)) ^ 0x20
```

结果与 arm64 完全一致：

```text
arm32 dec: b'2slhe02lsfiwowlcixisla_sls-_slaor\x00'
MATCH: True
```

## 5. 全函数模拟输出

映射 PT_LOAD、应用 1473 条 `R_AARCH64_RELATIVE`、先跑两个构造函数，再把
`NewStringUTF` 换成桩函数执行 `0x1198c`：

```text
0  06cd0220-2b46-482d-9d51-58bab113d9cb
1  756KKPKRT78jhgJ
2  SWCampus2019Run_
3  2019630bluetooth
4  725BF893F04369C0B7601752025194DB0153DC846346E5267ECB327AA4002EC566ADA67C26F6DB28A2A4EC57867038DEE3678D8BC0878DCC94505DF38DB4B38B5B7EC8F44FD03E29FDD665CEE2735A30D90BB478B1E4C35B10838DAD5A003555A06CC98139F378A05ADFBC7EFBB1D4B2E6EC
5  2slhe02lsfiwowlcixisla_sls-_slaor
6  pKXu#PHLOzx78x#%A55O4dzdhzBCqw7h
7  (empty)
8  (empty)
```

注：模拟需要为 `strlen` / `memcpy` / `memmove` 等 PLT 导入打桩；未打桩时会在
`bl strlen` 处以 `PC=0` 崩，属模拟环境缺桩，不是代码路径问题。

## 6. Java 侧用法

| 位置 | salt |
| --- | --- |
| `core/HttpUtil.getHeaderMap` → `o00O00O.OooO0oO` | index 5（主 REST 路径） |
| `core/o00O00O.java:24,110` | index 5 |
| `hybrid/.../NativeNetworkGatewaySign.salt()` | index 5，异常时 fallback 资源值 |
| `hybrid/.../NativeNetworkCommonHeaders.build()` | index 5，异常时 fallback |
| `net/OooO0OO.java:59`（仅 lite/verify 分支） | `R.string.md5_sign_salt` |
| `hybrid/.../NativeNetworkFlutterParamHeaders.verifyLiteHeaders()` | `R.string.md5_sign_salt` |
| `core/sport/OooOOO`、`OooOOO0`、`CreditRunPIml` | index 2（AES key） |

`R.string.md5_sign_salt` = `&wh2016_swcampus`
（`analysis/apktool/res/values/strings.xml:841`）。

## 7. 未确认

- 网关是否真的校验 `tokenSign`、是否同时接受两个 salt：静态无解，需要带登录态做
  双盐对照（文档 §6 E2）。
- 动态 worker 已证明 `headerSign` 被接受（11307 → 10003），与本条结论不冲突：
  登录请求 token 为空，tokenSign 本来就是空串。

## 8. 复现

```bash
readelf --dyn-syms -W analysis/libs/arm64-v8a/libswsport.so | grep getSecretKey
od -A x -t d4 -j 0x737b8 -N 28 analysis/libs/arm64-v8a/libswsport.so
od -A x -t x1z -j 0x9b180 -N 34 analysis/libs/arm64-v8a/libswsport.so
readelf -rW analysis/libs/arm64-v8a/libswsport.so | grep -E "0a5ec8|0a5ed0"
r2 -q -a arm -b 64 -c 's 0x11b8c; pd 8' analysis/libs/arm64-v8a/libswsport.so
unzip -o apk/base.apk lib/armeabi-v7a/libswsport.so -d /tmp/arm32
od -A x -t x1z -j 0x57180 -N 34 /tmp/arm32/lib/armeabi-v7a/libswsport.so
```

初始化与取值的完整脚本见 `docs/15-native-salt-and-headersign.md` §2.2。
