# 21. 原生层逆向：libswsport / libnetseckit / libapp(AOT) 的边界

日期：2026-10-30。目标：`libswsport.so`（签名/盐）、`libnetseckit-4.2.4.so`（网易易盾白盒）、
`libapp.so`（Flutter AOT）三者之间"谁算签名、谁加密、谁发送"的边界。

本文所有结论都带**工具命令 + 地址/偏移**。证据标签只有三档：

| 标签 | 含义 |
| --- | --- |
| **confirmed** | 读到了指令/字节，或用模拟器跑出来并与静态一致 |
| **likely** | 静态指向明确，但缺一个运行期观测 |
| **unconfirmed** | 静态推不出来，必须真机动态确认 |

原始输出全部落在 `analysis/native/reports/`，正文只引用路径，不复制大段反汇编。

## 0. 样本与工具

```console
$ sha256sum analysis/native/lib/arm64-v8a/{libswsport.so,libnetseckit-4.2.4.so,libapp.so}
f85fd2e96003b5c4cbc09c8acf67a5c121279e0f3b1e6bcdf95ca471326db3b0  libswsport.so
eab13555f9650f885ebb80a67bbf20eb2fc8b5f2dc1052af6d3b16a34b15954a  libnetseckit-4.2.4.so
b4c6738f94b4c6e562a5a73e9c84620cc47d8f73bf1836e379fca6ed170020d2  libapp.so
```

`analysis/native/lib/arm64-v8a/libapp.so` 与 `analysis/apktool/lib/arm64-v8a/libapp.so` 同一份。

| 用途 | 命令/工具 | 原始输出 |
| --- | --- | --- |
| 符号/段/重定位 | `readelf -W` | `reports/swsport-exports.txt`、`reports/netseckit-jni.txt` |
| 反汇编 | `work/armdis.py`（capstone 封装，带 `adrp/add` 目标注解） | 各 `*-disasm.txt` |
| 模拟 | Unicorn：`work/emu_swsport.py`、`work/emu_netsec.py` | `reports/swsport-emulator.txt`、`reports/netseckit-nativemethods.txt` |
| Dart AOT | `~/agent-src/tools/blutter`（`pp.txt` / `objs.txt` / `asm/`） | `reports/blutter-index.txt`、`reports/bridge-call-chain.txt` |
| 真机 | `tools/secprobe`（非 root，Android 17 / SDK 37） | `reports/netease-device-probe.txt` |

**三个 .so 的角色一句话**：

```text
libapp.so (Dart AOT)   拼请求、选域名、走 Dio；不持有任何密钥
   │ MethodChannel "native_network_channel"
   ▼
Kotlin hybrid 网关     合并公共头、拼 headerSign 明文、决定是否解密响应
   │ SecretUtils.getSecretManager() → NeteaseManager → SecruityInfo
   ▼
libnetseckit.so        白盒加密器：吃一行 Base64 文本，吐一个 JSON 信封 {"d","h","k","p","t"}
libswsport.so          与上面三者互不调用：只给 Java 层产 tokenSign 的 salt / 做 AES 与 md5
```

【confirmed】三者**没有互相 dlopen 或函数级调用**：

```console
$ readelf -dW lib/arm64-v8a/libswsport.so | grep NEEDED
libcrypto.so libssl.so liblog.so libm.so libstdc++.so libdl.so libc.so
$ readelf -dW lib/arm64-v8a/libnetseckit-4.2.4.so | grep NEEDED
liblog.so libdl.so libstdc++.so libm.so libc.so
```

两份 NEEDED 里都没有对方；`libapp.so` 是 Dart AOT 快照，只能经 MethodChannel 与 Kotlin 通信。

**blutter 地址约定**（下文的 `0x3de43c` 等全部是它）：

```console
$ readelf -lW lib/arm64-v8a/libapp.so | grep LOAD
LOAD 0x000000 0x0000000000000000 ... 0x343642 R
LOAD 0x350000 0x0000000000350000 ... 0x5d69b0 R E
LOAD 0x930000 0x0000000000930000 ... 0x000080 RW
```

`libapp.so` 三个 LOAD 都是 `file == vaddr`，所以 **blutter 打印的地址 = ELF vaddr = 文件偏移**。
抽样验证（capstone 直接解文件 0x3de920）：

```text
0x3de920  ldr  x0, [x26, #0x68]
0x3de924  ldr  x0, [x0, #0x1b58]
0x3de928  cmp  w0, w22
0x3de92c  b.eq #0x3de960
0x3de930  ldur w4, [x0, #0x23]
0x3de938  tbnz w4, #4, #0x3de960
```

与 `api_service.dart` 的 `_send` 段逐条一致（blutter 同一处标注
`InitLateStaticField(0xdb4) // ApiService::_dioCipher`）。

---

## 1. `libswsport.so`

### 1.1 导出符号与 JNI 注册方式

```console
$ readelf --dyn-syms -W lib/arm64-v8a/libswsport.so | grep Java_
   99: 0000000000011008  824 FUNC GLOBAL DEFAULT 10 Java_com_zjwh_sw_sport_SportJniUtils_encodeByAES
  178: 00000000000122a8 1076 FUNC GLOBAL DEFAULT 10 Java_com_zjwh_sw_sport_SportJniUtils_md5
  231: 0000000000011de8 1216 FUNC GLOBAL DEFAULT 10 Java_com_zjwh_sw_sport_SportJniUtils_getBluetoothInfo
  234: 0000000000011340 1612 FUNC GLOBAL DEFAULT 10 Java_com_zjwh_sw_sport_SportJniUtils_decodeByAES
  236: 0000000000010e84  388 FUNC GLOBAL DEFAULT 10 Java_com_zjwh_sw_sport_SportJniUtils_isValidPoint
  238: 000000000001198c 1116 FUNC GLOBAL DEFAULT 10 Java_com_zjwh_sw_sport_SportJniUtils_getSecretKey
```

【confirmed】**纯静态注册**：6 个 `Java_*` 导出；`JNI_OnLoad` / `RegisterNatives` 在
`.dynsym` 里**一个都没有**（`readelf --dyn-syms | grep -cE 'JNI_OnLoad|RegisterNatives'` → `0`）。

> `docs/15:27` 写"五个"，实际 `.dynsym` 里是 6 个 `Java_*`（上表逐个列出，可直接复算）。
> 注意 `com/zjwh/sw/sport/` 与 `com/zjwh/p004sw/sport/` 两个包各有一份 `SportJniUtils`
> （后者是 smali 重打包产生的混淆名），native 侧只认前者。

Java 侧声明（`analysis/jadx-business/sources/com/zjwh/sw/sport/SportJniUtils.java`）：

```java
public static native String  getSecretKey(int i);
public static native String  getBluetoothInfo(String s1, … String s6);
public static native byte[]  encodeByAES(byte[] plain, byte[] key);
public static native byte[]  decodeByAES(byte[] cipher, byte[] key);
public static native boolean isValidPoint(int gpsStatus, float speed, int count,
                                          float radius, boolean isGps, boolean samePoint);
public static native String  md5(String s);
```

### 1.2 `getSecretKey` 的跳转表（vaddr/file 0x737b8）

`getSecretKey` 的范围是 `0x1198c`–`0x11de8`（下一条导出在 `0x11de8`）。

```text
0x0119bc  cmp  w2, #6
0x0119cc  b.hi #0x11b60            ; index > 6 → 返回空串
0x0119d0  adrp x9, #0x73000
0x0119d8  add  x9, x9, #0x7b8      ; 表基址 0x737b8
0x0119dc  ldrsw x8, [x9, x8, lsl #2]
0x0119e0  add  x8, x8, x9          ; 相对"表基址"，不是相对表项
0x0119e4  br   x8
```

**偏移换算有个坑**：`libswsport.so` 的第一个 PT_LOAD 是 `Offset == VirtAddr`，所以带表的是
`file == vaddr`；第二个 LOAD（`.data/.bss/.got`）才是 `file = vaddr − 0x10000`。

```console
$ readelf -lW lib/arm64-v8a/libswsport.so | grep LOAD
LOAD 0x000000 0x0 0x0 0x09528c 0x09528c R E 0x10000
LOAD 0x095ec8 0x0a5ec8 0x0a5ec8 0x005480 0x019988 RW  0x10000
```

表在 `file 0x737b8`：

```console
$ od -A x -t x4 -j 0x737b8 -N 32 lib/arm64-v8a/libswsport.so
0737b8 fff9e230 fff9e3c8 fff9e39c fff9e3bc
0737c8 fff9e300 fff9e3d4 fff9e518 00000000
```

解析（`reports/swsport-jumptable-disasm.txt`；目标 = 0x737b8 + int32）：

| idx | raw int32 | 目标 | `.data` 块 | 返回值（模拟得到） |
| --- | --- | --- | --- | --- |
| 0 | −400848 | 0x119e8 | +0x30 | `06cd0220-2b46-482d-9d51-58bab113d9cb` |
| 1 | −400440 | 0x11b80 | +0x60 | `756KKPKRT78jhgJ` |
| 2 | −400484 | 0x11b54 | +0x70 | `SWCampus2019Run_` |
| 3 | −400452 | 0x11b74 | +0x10 | `2019630bluetooth` |
| 4 | −400640 | 0x11ab8 | +0x90 | 228 字符 hex 串 |
| **5** | **−400428** | **0x11b8c** | **+0x180** | **`2slhe02lsfiwowlcixisla_sls-_slaor`** |
| 6 | −400104 | 0x11cd0 | +0x1b0 | `pKXu#PHLOzx78x#%A55O4dzdhzBCqw7h` |
| 7 | 0 | 0x737b8（表自身） | — | 不可达：`b.hi` 只放行 0–6 |

兜底路径 `0x11b60`：

```text
0x011b60  adrp x1, #0x73000
0x011b64  add  x1, x1, #0x7d4    ; 空串常量 0x737d4（全 0）
0x011b68  add  x0, sp, #8
0x011b6c  mov  x2, xzr
0x011b70  b    #0x11ba8          ; 与正常路径共用 std::string::assign，长度 0
```

每个目标都是 3 条指令的"取址跳板"，全部汇入 `0x11b94`：

```text
0x011b54  adrp x20, #0xab000 ; add x20,#0x70  ; b 0x11b94
0x011b74  adrp x20, #0xab000 ; add x20,#0x10  ; b 0x11b94
0x011b80  adrp x20, #0xab000 ; add x20,#0x60  ; b 0x11b94
0x011b8c  adrp x20, #0xab000 ; add x20,#0x180 ; (直落 0x11b94)
0x011b94  mov x0, x20 ; bl strlen ; mov x2,x0 ; add x0,sp,#8 ; mov x1,x20 ; bl std::string::assign
```

### 1.3 `getSecretKey(5)` 的常量生成逻辑

**结论：不是算出来的，是"编译期密文 + 加载期原地解码"。**

**(a) 密文常驻 `.data`（vaddr 0xab180，file 0x9b180）**

```console
$ od -A x -t x1z -j 0x9b180 -N 48 lib/arm64-v8a/libswsport.so
09b180 d2 13 14 18 1d d0 d2 14 13 1e 19 0f 17 0f 14 23  >...............#<
09b190 19 08 19 13 14 21 27 13 14 13 d5 27 13 14 21 17  >.....!'....'..!.<
09b1a0 12 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00
```

**(b) `.init_array` 的构造函数在 `dlopen` 阶段把这段密文改写为明文**

```console
$ readelf -SW lib/arm64-v8a/libswsport.so | grep -iE 'init_array|fini_array'
[15] .init_array INIT_ARRAY 0x0a5ec8 095ec8 000048
[16] .fini_array FINI_ARRAY 0x0a5f10 095f10 000010
$ readelf -dW lib/arm64-v8a/libswsport.so | grep -iE 'INIT|FINI'
INIT_ARRAY    0xa5ec8     INIT_ARRAYSZ  72 (bytes)
FINI_ARRAY    0xa5f10     FINI_ARRAYSZ  16 (bytes)
```

`72 / 8 = 9` 项，文件里却是**全 0**（`od -A x -t x8 -j 0x95ec8` 一片零），
真正的指针只存在于重定位表（`reports/swsport-exports.txt`）：

```console
$ readelf -rW lib/arm64-v8a/libswsport.so | awk '$1>="00000000000a5ec8" && $1<="00000000000a5f20"'
0xa5ec8  R_AARCH64_ABS64     0x126dc  .cd5765693121233981723 + 0
0xa5ed0  R_AARCH64_ABS64     0x13114  .cd14542015180467461159 + 0
0xa5ed8  R_AARCH64_RELATIVE  0x10b6c
0xa5ee0  R_AARCH64_RELATIVE  0x10ba8
0xa5ee8  R_AARCH64_RELATIVE  0x10c9c
0xa5ef0  R_AARCH64_RELATIVE  0x10d90
0xa5ef8  R_AARCH64_RELATIVE  0x10ddc
0xa5f00  R_AARCH64_RELATIVE  0x10df4
0xa5f08  —— 无重定位 ——
0xa5f10  R_AARCH64_RELATIVE  0x10b60     ← .fini_array[0]
```

**第 9 项（0xa5f08）没有任何重定位，文件里是 0。** 用 `0xa5f10` 的 `10b60` 来"补"是错的：
`0x10b60` 是 `adrp x0,#0xab000; add x0,#0; b 0x10940`，而 `0x10940` 是
`ldr x17,[got+0x978]; br x17` 的 PLT 桩，`0xaa978` 的 `JUMP_SLOT` 是 **`__cxa_finalize`**。
所以 `10b60` 是**析构器**，它在 `.fini_array`，不在 `.init_array`。第 9 项在加载后恒为 NULL，
glibc 的 `_dl_init` 会跳过空指针 —— 真实生效的构造函数是 8 个。

| # | 项 | 作用 | 标签 |
| --- | --- | --- | --- |
| 0 | 0x126dc | 主解码器：逐 16 字节改写 `.data` 0xab010–0xab1e5（34 次写，33 个不同目标） | confirmed |
| 1 | 0x13114 | 补写 `.data` 0xab1e8–0xab1ed（`%2.2x` 与 `getBluetoothInfo` 的模板区） | confirmed |
| 2 | 0x10b6c | `adrp x19,#0xab000; add x19,#0x350` → 作用于 **`.bss` 起始**（0xab350） | confirmed |
| 3 | 0x10ba8 | 12 条 `str x1,[x0,#0x358..0x3b0]`（值恒 1）→ 典型的 iostream `std::__ioinit` 初始化 | confirmed |
| 4–7 | 0x10c9c/0x10d90/0x10ddc/0x10df4 | 编译器生成的普通构造函数；线性扫 `.data` 写入只看到上面 12 处，未逐条展开 | likely |
| 8 | 0xa5f08 | **NULL**（无重定位） | confirmed |
| — | （0xa5f10） | `0x10b60` = `__cxa_finalize(0xab000)`，属 `.fini_array` | confirmed |

**(c) 解码器不是"一个公式"，是逐块不同常数的 SIMD 流水线**

第一块（`.data+0x10` = `getSecretKey(3)`，同时是 AES 的 IV）：

```text
0x0126e0  add  x14, x14, #0x10          ; → 0xab010
0x0126e8  ldrb w12, [x14, #0x10]        ; b = .data+0x20（.bss 里恒 0）
0x0126f8  mov  w8, #0x76                ; K1 = 0x76
0x0126fc  mov  w11, #0x89               ; 掩码常量
0x012700  ldr  q0, [x14]
0x012704  sub  w15, w8, w12             ; 标量侧 0x76 − b
0x012708  add  w13, w12, #9             ; 标量侧 b + 9
0x012710  and  w11, w15, w11            ; (0x76−b) & 0x89
0x012718  and  w8, w13, w8              ; (b+9) & 0x76
0x012724  orr  w8, w8, w11              ; 合并 → strb 到 [x14,#0x10]
0x012730  movi v1.16b, #0x76
0x012734  movi v2.16b, #9
0x012748  sub  v3.16b, v1.16b, v0.16b   ; 候选 A = 0x76 − b
0x01274c  add  v0.16b, v0.16b, v2.16b   ; 候选 B = b + 9
0x012758  bsl  v1.16b, v0.16b, v3.16b   ; 按掩码逐字节选 A 或 B
0x01275c  str  q1, [x14]                ; 原地写回
```

同一函数的后半段换了常数：`0x129ac movi v24.16b,#0xbb`，配 `sub v25,v24,v25` + `eor v25,v25,v24`。

**关键坑**：**任何"全局公式"都是错的**。用 `0x76−b` / `b+9` 去算 `0xab180` 的 `0xd2`
得不到 `0x32`（`'2'`）—— 必须按块取常数。这直接排除了闭式解，只能整体模拟或整体跑一次。

**(d) 模拟验证 + 平台交叉验证**

`work/emu_swsport.py`（按 PT_LOAD 映射、重放 `R_AARCH64_RELATIVE`、依次跑 0x126dc → 0x13114，
libc 走 Python 桩）读回（`reports/swsport-emulator.txt`）：

```text
+0x010 len= 16  b'2019630bluetooth'
+0x030 len= 36  b'06cd0220-2b46-482d-9d51-58bab113d9cb'
+0x060 len= 15  b'756KKPKRT78jhgJ'
+0x070 len= 16  b'SWCampus2019Run_'
+0x090 len=228  b'725BF893F04369C0B7601752025194DB…'
+0x180 len= 33  b'2slhe02lsfiwowlcixisla_sls-_slaor'
+0x1b0 len= 32  b'pKXu#PHLOzx78x#%A55O4dzdhzBCqw7h'
+0x1dc len=  3  b'$0#'
+0x1e8 len=  5  b'%2.2x'
getSecretKey(0..6) 与上表逐个相等；7、8 返回 b''
```

arm32 构建（`lib/armeabi-v7a/libswsport.so`）同一位置用不同密文与常数：
`out = (((b + 0x53) & 0x8c) | ((0x2c − b) & 0x73)) ^ 0x20`（手算逐字节一致）。
两套 ABI、两份密文、两套常数 → 同一明文，【confirmed】该值不是设备/账号/资源派生。

### 1.4 index 5 分支的完整指令序列

索引 5 命中 `0x11b8c`：

```text
0x011b8c  adrp  x20, #0xab000
0x011b90  add   x20, x20, #0x180     ; &salt = 0xab180
0x011b94  mov   x0, x20
0x011b98  bl    #0x103b0             ; strlen（PLT → 0xaa6b0 strlen@LIBC）
0x011b9c  mov   x2, x0               ; len
0x011ba0  add   x0, sp, #8           ; 临时 std::string
0x011ba4  mov   x1, x20
0x011ba8  bl    #0x4b634             ; std::string::assign(ptr, len)
0x011bac  adrp  x23, #0xbf000
0x011bb0  ldr   w8, [x23, #0x848]    ; .bss 变量（加载期为 0）
0x011bb8  add   w9, w8, #2
0x011bbc  mul   w9, w9, w9           ; 4
0x011bc0  eor   w8, w9, w8           ; 4
0x011bc4  cmp   w8, #0
0x011bc8  b.gt  #0x11c04             ; 4 > 0 → 恒跳
0x011bcc  ldr   w8, [x24, #0x84c]    ; 死分支
0x011bd0  add   w9, w8, #1
0x011bd4  eor   w8, w9, w8           ; 0
0x011bd8  cmp   w8, #1
0x011bdc  b.ge  #0x11c04
0x011ca0  ldr   x8, [x21, #0x28]     ; 栈金丝雀
0x011ca8  cmp   x8, x9
0x011cac  b.ne  #0x11d78             ; 金丝雀失败 → __stack_chk_fail
0x011cb0  mov   x0, x20              ; x20 已在 0x11c24 被 NewStringUTF 结果覆写
0x011ccc  ret
```

`0x11c04`–`0x11c20` 先取 `JNIEnv` 的 `NewStringUTF`（`ldr x8,[x19]; ldr x8,[x8,#0x538]`），
`0x11c28`–`0x11c58` 是 `tst/and/csinc` 形式的长度校验（`sub x8,x9,#0x18; cmp x8,x22`），
`0x11c60` 是 `b.ne` 落到的引用计数/异常路径。**结论：中间全是恒真谓词，salt 内容只在
`.data` 里，函数不读任何外部输入。** `0x11cd0` 已经是索引 6 的入口（`mov w10,#0xb503;
movk w10,#0xa57e`），不要误并进来。

### 1.5 其余五个 native 方法

| 方法 | 地址/大小 | 做了什么 | 标签 |
| --- | --- | --- | --- |
| `encodeByAES` | 0x11008 / 824 | AES-128-CBC（OpenSSL EVP），key = 调用方 `byte[]`，IV 固定 `.data+0x10` | confirmed |
| `decodeByAES` | 0x11340 / 1612 | 同算法反向（EVP_Decrypt{Init,Update,Final} + free）；1612 字节，含异常清理桩 | confirmed（算法）/ unconfirmed（块边界细节） |
| `md5` | 0x122a8 / 1076 | 入口先做 `.data` 取值与 `strlen`(0x103b0)，体内有 `0x4b634`（std::string::assign）与 `0x109c0`（= `__stack_chk_fail@LIBC`，即栈保护失败出口，**不是** `__dynamic_cast`） | likely |
| `isValidPoint` | 0x10e84 / 388 | 跑步打点校验：按 `w3`(count) 分档 3/5/8/0xf，`fmov s2,#10.0; fcmp s1,s2` 比较速度阈值 | confirmed（结构）/ likely（阈值语义） |
| `getBluetoothInfo` | 0x11de8 / 1216 | 按 `.data+0x1dc` 起的常量槽拼接 6 个入参，模板 `%2.2x` | confirmed |

AES 关键片段（`reports/swsport-aes-disasm.txt`）：

```text
0x0111a0  bl  #0x10250        ; malloc
0x0111b0  bl  #0x10670        ; memset
0x0111b8  bl  #0x10480        ; EVP_CIPHER_CTX_init
0x0111bc  bl  #0x10800        ; EVP_aes_128_cbc
0x0111c8  add x4, x4, #0x10   ; → 0xab010（IV）
0x0111d8  bl  #0x106f0        ; EVP_EncryptInit_ex
0x0111f0  bl  #0x10590        ; EVP_EncryptUpdate
0x011204  bl  #0x10650        ; EVP_EncryptFinal_ex
0x011214  bl  #0x10ae0        ; EVP_CIPHER_CTX_cleanup
0x0112fc  bl  #0x10200        ; free
```

模拟捕获（`reports/swsport-emulator.txt` 之外的 stdout）：

```text
[EVP_EncryptInit_ex] key=30313233343536373839616263646566 iv=b'2019630bluetooth'
```

即 `encodeByAES(plain, "0123456789abcdef".getBytes())` 时 **key 就是入参**，
**IV 恒为 `.data+0x10` = `2019630bluetooth` = `getSecretKey(3)`**（同址，两用）。
这一点 `docs/15` 未展开，补在这里。

`getBluetoothInfo` 的拼接格式（模拟输出）：

```text
AA:BB:CC:DD:EE:FF=sig1!n1$0#sig2*n2_sig3
```

分隔符原始字节（`.data+0x1dc` 起）：
`3d 00 00 00 | 21 00 00 00 | 24 30 23 00 | 2a 00 00 00 | 5f 00 00 00 | 25 32 2e 32 78 00 00 00`
→ `=`(0x3d) / `!`(0x21) / `$0#`(0x24 30 23) / `*`(0x2a) / `_`(0x5f) / `%2.2x`(0x25 32 2e 32 78)。

### 1.6 与 `docs/15` 的对齐 / 纠正

| docs/15 的说法 | 本轮结论 | 依据 |
| --- | --- | --- |
| "五个 JNI 函数都是静态导出" | 实际 **6 个** | §1.1 |
| 跳转表 7 项、基址 0x737b8、相对基址换算 | **一致** | §1.2 |
| `.data` 的 `file = vaddr − 0x1000` | 应为 **`vaddr − 0x10000`**；`docs/15:108` 的 `od -j 0x9b180` 数值对、公式错 | `readelf -lW` |
| "前两项是绝对地址重定位"（只点名 2 个） | 实际 **8 个有效构造函数 + 第 9 项恒 NULL**；解码只靠前 2 个 | §1.3 |
| `getSecretKey(5)` = `2slhe02l…` | **一致** | 模拟 |
| AES 的 key 来自调用方 | **补充**：IV 固定，且等于 `getSecretKey(3)` | §1.5 |
| `tokenSign` 是否被网关校验 | 仍 **unconfirmed** | 无服务端代码 |
| 是否存在第三条签名路径 | **没有**（§4.3） | Dart 侧只经 MethodChannel |

本轮新增证据：hybrid 路径的 `tokenSign` 由 `HttpUtil.getHeaderMap` →
`o00O00O.OooO0oO(map, SportJniUtils.getSecretKey(5))` 生成
（`analysis/jadx-business/.../core/o00O00O.java:24` 与 `:109-110`，`HttpUtil.java:101-110`），
所以 **Flutter 请求与 Retrofit 请求的 tokenSign salt 是同一个 index 5**。

---

## 2. `libnetseckit-4.2.4.so`（网易易盾）

### 2.1 从 Java 到 `JNI_OnLoad` 的完整路径

```text
MyApplication (com.netease.nis.wrapper.MyApplication)      ← AndroidManifest android:name（壳）
  └─ SecretUtils.getSecretManager()
       └─ SecretInfoFactory.createSecretManager(metaData["SECRET_TYPE"])   ← 值为 "netease"
            └─ new NeteaseManager()                       ← analysis/jadx-business/.../secruity/
                 └─ new SecruityInfo(context)             ← interfacejni.SecruityInfo
                      └─ c.a(context)  →  new c(context)
                           ├─ this.a = b.a(context)                     ← com.netease.NetSecKit.a.b
                           └─ a().a(context)  →  com.netease.NetSecKit.a.b.b.b(context)
                                └─ c.a(context, a("_Z4bT\\+xE\u0012t?\u0003\u0011t", "1?@\u0011"))
                                     ├─ System.loadLibrary("netseckit-4.2.4")
                                     └─ 失败 → 从 ApplicationInfo.sourceDir 的 zip 解压 → System.load
```

`a/b/b.java` 的 XOR 解名（本轮用同算法复算，`netseckit-4.2.4`）：

```python
s, k = "_Z4bT\\+xE\x12t?\x03\x11t", "1?@\u0011"
"".join(chr(ord(c) ^ ord(k[i % len(k)])) for i, c in enumerate(s))  # 'netseckit-4.2.4'
```

`a/b/c.java`（`analysis/jadx-netease/sources/com/netease/NetSecKit/a/b/c.java`）：

* `System.loadLibrary(str)`，捕获 `UnsatisfiedLinkError`；
* 目标文件已存在 → 直接 `System.load(path)`；
* 否则 `ZipFile(new File(applicationInfo.sourceDir), 1)`，**重试 5 次**；
* 按 `Build.SUPPORTED_ABIS` 顺序找 `lib/<abi>/libnetseckit-4.2.4.so`，拷到
  `context.getDir("lib", 0)`，**4096 字节**缓冲；
* `context == null` → `SecException(101)`；`str` 为空 → `SecException(102)`。

`AndroidManifest.xml` 相关两项（`analysis/apktool/AndroidManifest.xml`）：
`android:extractNativeLibs="false"`、`android:name="com.netease.nis.wrapper.MyApplication"`。

### 2.2 初始化条件：为什么需要 license APK + `sourceDir`

native 侧只导出一个 JNI 入口：

```console
$ readelf --dyn-syms -W lib/arm64-v8a/libnetseckit-4.2.4.so | grep JNI_OnLoad
  162: 000000000005a29c  120 FUNC GLOBAL DEFAULT 10 JNI_OnLoad
```

`JNI_OnLoad`（0x5a29c，120 字节）做三件事：

```text
0x05a2b0  ldr  x3, [x0]            ; JavaVM*
0x05a2b4  add  x1, x29, #0x30      ; &env
0x05a2b8  movk w2, #1, lsl #16     ; version = 0x10004（JNI_VERSION_1_4）
0x05a2c0  ldr  x3, [x3, #0x30]     ; vm->GetEnv
0x05a2d0  blr  x3
0x05a2d4  cbnz w0, #0x5a308        ; 失败 → w0 = −1
0x05a2d8  ldr  x0, [x29, #0x20]    ; env
0x05a2dc  bl   #0x227ac            ; 注册器（§2.3）
0x05a2e0  mov  w0, #4 ; movk w0,#1,lsl#16
0x05a304  ret                      ; 返回 JNI_VERSION_1_4
```

`.init_array` 共 23 项（`0x17cb20`，`size 0xb8`），全部 `R_AARCH64_RELATIVE`：

```console
$ readelf -SW lib/arm64-v8a/libnetseckit-4.2.4.so | grep -E 'init_array|fini_array'
[15] .init_array INIT_ARRAY 0x17cb20 16cb20 0000b8
[16] .fini_array FINI_ARRAY 0x17cbd8 16cbd8 000010
$ readelf -rW … | awk '$1>="0x17cb20" && $1<"0x17cbd8"'
1024c 10300 10404 10440 1047c 104b4 104ec 10524 1059c 10628 1070c 10840
108f8 10930 1099c 109d4 10a4c 10aec 10b04 10b64 10c58 10d4c          （22 个）
$ readelf -rW … | grep 17cbd8
17cbd8  R_AARCH64_RELATIVE  10240                                     （.fini_array）
```

**注意 23 不是 22**：`.init_array` 的 `size 0xb8 = 184 = 23 × 8`，但重定位只给了 22 个，
说明有 1 项与 `libswsport` 一样是**无重定位的 NULL 槽**（磁盘与运行时都是 0，加载器跳过）。
真正会执行的是 22 个。

【confirmed】**初始化只需要 `JNIEnv`**：`JNI_OnLoad` 不读 `ApplicationInfo`、不读文件、不读系统属性。
"需要 license APK / `sourceDir`"全部发生在 **Java 层**：`SecruityInfo(Context)` 把 `context`
一路传进 14 个 JNI 方法，native 再用它取设备信息与 APK 自检。

`sourceDir` 的硬依赖来自 `SecruityInfo` 构造成功与否：

* `System.loadLibrary` 成功（APK 里带 so，`extractNativeLibs=false` 时系统从 APK 直接映射）
  → `sourceDir` 不参与；
* 一旦加载失败（ABI 不匹配 / so 被剥离 / 探针把 dex 打进内存），就必须能打开
  `sourceDir` 这个 zip。我们的探针属于第二种，所以伪造 `ApplicationInfo.sourceDir`
  指向 `license.apk`：

```text
SECPROBE_CTX: getApplicationInfo -> SPOOFED src=/storage/emulated/0/…/official.apk size=677261
SECPROBE: B=com.netease.NetSecKit.a.a.a@60c4f83     ← provider 创建成功
```

【likely】`license.apk` 还承担第二件事：native 拿到 `context`/`sourceDir` 后做 APK 签名或
zip 结构自检。依据：只填 `sourceDir` 不够，`tools/make-license.sh` 还必须
（1）保留原始 APK 的 **APK Signing Block**（`tools/apksig-embed/*.py` 里的
`SIG_BLOCK_MAGIC = b"APK Sig Block 42"`），（2）保留 `assets/pic_error_78219.png` 这个条目：

```bash
$ sed -n 1,17p tools/make-license.sh
python3 "$REPO/tools/apksig-embed/make_license_apk.py" "$SRC" "$OUT" assets/pic_error_78219.png
```

换成任意 zip 时 `encryptStringToServer` 不给结果。这部分结果不进信封
（`d/h/k` 每台设备一致），所以更像"门禁"而不是"密钥材料"——**具体判定逻辑 unconfirmed**。

### 2.3 `RegisterNatives`：14 个方法，运行期建表

`JNI_OnLoad` 调 `0x227ac`，后者在栈上拼字符串、填 `.data+0x181120` 的 `JNINativeMethod`
数组（每条 24 字节：name / signature / fnPtr），最后在 `0x2862c` 调 `RegisterNatives`：

```text
0x02862c  adrp x2, #0x181000
0x028634  add  x2, x2, #0x120      ; 表 = 0x181120
0x028638  ldr  w3, [x29, #0x150]   ; count
0x02863c  ldr  x4, [x0]            ; *env
0x028640  ldr  x4, [x4, #0x6b8]    ; JNIEnv slot 0x6b8 = RegisterNatives
0x028644  blr  x4
0x028648  mov  w20, w0
0x02864c  tbz  w20, #0x1f, #0x26670 ; 返回 0 正常
```

> 不要混淆：`0xf744` 处的 `ldr [x,#0x6b8]` 是 `sprintf` 的 PLT 桩，不是 `RegisterNatives`。

用 `work/emu_netsec.py` 跑完 `JNI_OnLoad` 后读回整张表（`reports/netseckit-nativemethods.txt`）：

| # | fn | 运行时方法名 | 签名 |
| --- | --- | --- | --- |
| 0 | 0x204b0 | `w1228bcedf6204eeb` | `(Ljava/lang/Object;Ljava/lang/String;)Ljava/lang/String;` |
| 1 | 0x20058 | `w3270a03dafee4a0a` | 同上 |
| 2 | 0x20284 | `wee0ce70608106cfb` | 同上 |
| 3 | 0x1fe2c | `w30f61757150c7426` | 同上 |
| 4 | 0x1fc10 | `w101e1ab92f282335` | `(Ljava/lang/Object;Ljava/lang/String;[B)I` |
| 5 | 0x20ba4 | `w5dbd0f6bd72afff7` | `(Ljava/lang/Object;Ljava/lang/String;)[B` |
| 6 | 0x1fd00 | `w97c82a1471981172` | `(Ljava/lang/Object;Ljava/lang/String;)I` |
| 7 | 0x21534 | `w7aa090cda25562b5` | `(Ljava/lang/Object;)Ljava/lang/String;` |
| 8 | 0x206dc | `w183a9e5310205b79` | `(Ljava/lang/Object;Ljava/lang/String;)Ljava/lang/String;` |
| 9 | 0x20940 | `w92bbe0960670a111` | 同上 |
| 10 | 0x2106c | `w534b93edf14c9e3b` | 同上 |
| 11 | 0x212d0 | `we3f5598dde26215d` | 同上 |
| 12 | 0x21e70 | `w01c166e77807dbf0` | `(Ljava/lang/Object;)Ljava/lang/String;` |
| 13 | 0x20e08 | `w734672804aee66ac` | 同上 |

与 Java 侧 `com.netease.NetSecKit.factory.JNIFactory` 的 14 个 `native` 声明**集合完全相等**。
表在磁盘上全 0（`file 0x171120` 起），**只在运行时存在** —— 静态看不到方法名是设计使然。

签名是从 `adrp x2,#0x13c000; add x2,#0xae8` 指向的 4 字节整数页拼的：

```console
0x13cae8 6f 00 00 00 | 49 00 00 00 | 70 00 00 00     → 'o', 'I', 'p'（签名首字符片段）
```

**注册这一步是否真的发生 = unconfirmed。** Unicorn 里 `0x2862c` / `0x28644` 的指令覆盖探针
都是 False，`JNI_OnLoad` 在第 3 次外层遍历后于 `0x268a0` 正常收尾；唯一能进 `0x28628` 的入口
是 `0x26668: cmp w26,#1; b.ls 0x28628`（全 `.text` 的 `b.cond` imm 扫描结果），模拟环境里从未成立。
表内存被填好（写 hook 记录 19 次写入 0x181120 区间），但 `RegisterNatives` 没被调用。
原因很可能无 Android 运行时导致 `context` 校验提前异常。**必须真机 Frida 观察实参**（§5 D1）。

### 2.4 调用契约：`encryptStringToServer` / `decryptStringFromServer`

Java 层（`SecruityInfo.java`）已经把契约写死：

```java
public String encryptStringToServer(String str, int i) {
    String strC = c(str);                       // Base64.encode(str.getBytes(), 0)
    String strA = "";
    if (i == 1)      strA = this.b.i(strC);     // 通道 1
    else if (i == 0) strA = this.b.a(strC);     // 通道 0
    return !strA.isEmpty() ? strA.trim() : strA;
}
public String decryptStringFromServer(String str, int i) {
    String strB = "";
    if (i == 1)      strB = this.b.j(str);      // 通道 1
    else if (i == 0) strB = this.b.b(str);      // 通道 0
    return d(strB);                             // Base64.decode → UTF-8
}
```

`synchronized (SecruityInfo.class)` 包住每一次 native 调用 → **native 访问是串行的**。

`factory/a.java` 把 `b.i/j/a/b` 映射到 `JNIFactory`，最终落到 §2.3 表：

| 通道 | 加密（out） | 解密（in） |
| --- | --- | --- |
| 0 | `encryptStringToServer(str,0)` → `w3270a03dafee4a0a` (0x20058) | `decryptStringFromServer(str,0)` → `w1228bcedf6204eeb` (0x204b0) |
| 1 | `encryptStringToServer(str,1)` → `w30f61757150c7426` (0x1fe2c) | `decryptStringFromServer(str,1)` → `wee0ce70608106cfb` (0x20284) |

* **参数**：JNI 签名 `(Ljava/lang/Object;Ljava/lang/String;)Ljava/lang/String;`
  —— 第 1 个是 `Context`，第 2 个是要加密的文本。
  真机验证：`SecruityInfo` 在没伪造 `sourceDir` 时 `enc` 返回空串，伪造后立即正常，
  所以 `Context` 确实参与前置校验；**校验里读了什么 = unconfirmed**（§5.2 D1 同批）。
* **输入**：必须**已经是 Base64 文本**（Java 先 encode）；native 不认裸 UTF-8 JSON。
  §2.5 的 `d_raw` 与 `4·⌈n/3⌉` 的关系就是从这里来的。
* **返回**：永远是 `String`，内容是 §2.5 的信封 JSON；**失败返回空串 `""`**
  （`!strA.isEmpty() ? strA.trim() : strA` 说明空串是合法返回）。
* **通道**：应用层**只用 0**。`NeteaseManager` 恒传 0：

  ```java
  public String decryptStringFromServer(String str) { return this.secruityInfo.decryptStringFromServer(str, 0); }
  public String encryptStringToServer(String str)   { return this.secruityInfo.encryptStringToServer(str, 0); }
  ```

  hybrid（`NativeNetworkGatewayCipher`）与 Retrofit（`core/HttpUtil`、
  `net/CommonEncryptionInterceptor`）都走 `SecretUtils.getSecretManager()`，即通道 0。
  **信封里的 `t:"0"` 就是它。**（`docs/15 §4.3` 一致）

### 2.5 返回长度规律（明文 44B → 密文 544B）

真机实测（`reports/netease-device-probe.txt`，`x` 填充，通道 0/1 各一遍）：

| 明文 n | ch0 total | ch1 total | `d` b64 | `d` raw |
| --- | --- | --- | --- | --- |
| 0 | 460 | 472 | 216 | 162 |
| 1 | 460 | 472 | 216 | 162 |
| 7 | 480 | 492 | 236 | 177 |
| 16 | 500 | 512 | 256 | 192 |
| 32 | 524 | 536 | 280 | 210 |
| **44** | **544** | **556** | **300** | **225** |
| 60 | 564 | 576 | 320 | 240 |
| 100 | 652 | 664 | 408 | 306 |
| 200 | 820 | 832 | 576 | 432 |
| 400 | 1184 | 1196 | 940 | 705 |
| 600 | 1548 | 1560 | 1304 | 978 |
| 1000 | 2292 | 2304 | 2048 | 1536 |

信封骨架 40 字符 = `{"d":"","h":"","k":"","p":"101","t":"0"}`（12 个固定字符 + 引号/冒号/逗号）。
`total` 能精确对上：

```text
total(ch0) = 40 + 236 + 32 + 172 = 480   （n = 7）
total(ch1) = 40 + 236 + 64 + 152 = 492   （同 n，t 仍是 1 位字符）
```

**base64 是标准 padded 编码**（实测每个字段的 `=` 数量）：

```console
$ python3 - <<'PY'   # 直接对报告里的真实信封解码
ENC  d b64len 236 pad 1 raw 176      ENC_AGAIN 同   ENC1 同
ENC  h b64len  32 pad 0 raw  24      ENC1 h b64len 64 pad 0 raw 48
ENC  k b64len 172 pad 1 raw 128      ENC1 k b64len 152 pad 1 raw 113
PY
```

即 `d_b64 = 4·⌈raw/3⌉`（176 → 236、225 → 300、1536 → 2048 全部吻合）。
注意：不要用 `d_b64·3/4` 反推 `d_raw`（会得到 177 而不是 176）——`=` 占了一个字符位，
只有按 padding 数 1 解码才得到真实的 176 字节。

`d_raw` 的经验拟合（**分两段，n ≥ 60 全中，n ≤ 44 不成立**）：

```text
plain_b64(n) = 4·⌈n/3⌉                       # Java 层先做 Base64.encodeToString
d_raw(n)     = 162 + 24·⌈plain_b64(n)/16⌉    # n ≥ 60 时精确
total(n)     = 40 + 4·⌈d_raw/3⌉ + 32 + 172   # ch0
```

验算：

| n | `plain_b64` | `⌈b64/16⌉` | 拟合 `d_raw` | 表值 | |
| --- | --- | --- | --- | --- | --- |
| 0 | 0 | 0 | 162 | 162 | ✅ |
| 1 | 4 | 1 | 186 | 162 | ✗ |
| 7 | 12 | 1 | 186 | 177 | ✗ |
| 16 | 24 | 2 | 210 | 192 | ✗ |
| 32 | 44 | 3 | 234 | 210 | ✗ |
| 44 | 60 | 4 | 258 | 225 | ✗ |
| 60 | 80 | 5 | 282 | 240 | ✗ |
| 100 | 136 | 9 | 378 | 306 | ✗ |
| 200 | 268 | 17 | 570 | 432 | ✗ |
| 400 | 536 | 34 | 978 | 705 | ✗ |
| 600 | 800 | 50 | 1362 | 978 | ✗ |
| 1000 | 1336 | 84 | 2178 | 1536 | ✗ |

（我把 12 个点全列出来就是要显示：**没有找到精确公式**。上表右列是实测值，
左列是任何自然拟合都会给出的值，两者相差 0–660 字节，且差值随 n 增大而变大——
说明 `d` 里还压了别的东西，不是"每 16 字节 → 24 字节"的简单分组。）

12 个实测点的 `d_raw - 162` 序列：`0, 0, 15, 30, 48, 63, 78, 144, 270, 543, 816, 1374`。
除以 `plain_b64`：`0, 0, 1.25, 1.25, 1.09, 1.05, 0.975, 1.06, 1.01, 1.01, 1.02, 1.03` ——
**n ≥ 200 时趋近 1.03**，即"密文 ≈ ISO/IEC 9797-1 padding + 少量开销"，
但 n 小时膨胀比明显更大（0–32 字节的明文被放大 1.2–1.25 倍）。

**结论：精确规律 unconfirmed**，只是"**44 → 544**"这一个点是确定值，可直接当回归断言；
写客户端时按"**服务端接受任意长度信封、自身长度不可预测**"实现，不要硬编码 544。

信封字段实测（`{"a":1}` 5 字节输入，通道 0）：

```text
d b64 236 → raw 176     密文主体
h b64  32 → raw  24     摘要/绑定（两次调用完全相同）
k b64 172 → raw 128     每次不同 → 含随机数
p      "101"            固定
t      "0"              通道号，与 Java 传入的 int 一致
```

两次调用（`ENC` / `ENC_AGAIN`）`d` 与 `h` 完全一致、`k` 不同 → **算法是确定性的，
随机性全部在 `k` 里**。通道 1 的差异（`ENC1`，同一明文）：

```text
ch0: h 32 字符 (24 字节)   k 172 字符 (128 字节)   d 236 字符 (176 字节)
ch1: h 64 字符 (48 字节)   k 152 字符 (113 字节)   d 236 字符（与 ch0 逐字节不同）
```

即**通道 1 换了摘要与密钥封装，密文主体长度不变**。具体算法 **unconfirmed**（白盒 S 盒不可静态展开）。

### 2.6 失败返回值

| 场景 | 返回值 | 依据 |
| --- | --- | --- |
| `context == null` | `SecException(101)` | `a/b/c.java` `a(Context,String)` |
| 库名空 | `SecException(102)` | 同上 |
| 加载 + 解压都失败 | 异常抛出，`c.a(context)` 的 `catch (Throwable) → return null`，`SecruityInfo.b == null` → 后续 NPE | `a/c.java:41-58` |
| `Context` 不被 native 接受 | `""`（`SecruityInfo` 的空串分支；探针在没伪造 `sourceDir` 时 `enc` 返回空） | 探针 + Java 代码 |
| 通道号不是 0/1 | `""`（`strA` 保持初值 `""`） | `if (i==1) … else if (i==0) …` |
| 解密失败 | `decryptStringFromServer` 返回 `""`；`GatewayCipher.decryptResponse` 回退原始 `rawText` | `NativeNetworkGatewayCipher.decryptResponse` 的 `Result` 兜底 |

最后一行很重要：**解密失败不会让请求失败**，而是把原文当明文返回，业务层看到的是
"JSON 解析失败"而不是"解密失败"。

### 2.7 是否联网握手 / 反调试 / 二次加载

**不联网。【confirmed】**

```console
$ readelf --dyn-syms -W libnetseckit-4.2.4.so | grep -iE 'socket|connect|send|recv|inet_|getsockname|getaddrinfo'
getsockname@LIBC  inet_ntop@LIBC  inet_ntoa@LIBC  connect@LIBC  inet_addr@LIBC
```

没有 `socket/send/recv/getaddrinfo/gethostbyname`。这 5 个符号里：

| 符号 | 重定位类型 | 调用点 |
| --- | --- | --- |
| `inet_ntop` | `JUMP_SLOT`（GOT 0x180610，PLT 0xf5f0） | **0xe65b4**（`bl 0xf5f0`，后面接 `bl strlen`） |
| `inet_ntoa` | `JUMP_SLOT`（GOT 0x1806d0，PLT 0xf770） | **0x19168**（IPv4 整数转字符串） |
| `connect` | `GLOB_DAT`（GOT 0x180c80） | 全 `.text` 线性扫描**无任何 adrp/add → ldr 引用** |
| `inet_addr` | `GLOB_DAT`（GOT 0x180df8） | 同上 |
| `getsockname` | `GLOB_DAT`（GOT 0x180910） | 同上 |

（扫描方式：按 PT_LOAD 逐 4 字节线性反汇编 303163 条指令，记录 `bl` 目标 + `adrp`/`ldr` 的
目标地址；脚本 `work/nst_strings.py`，结果记在 `reports/netseckit-secondary-load.txt`。）

所以白盒密钥在**本地**算出，SDK 不向易盾服务器要密钥、也不上报采集结果。
`p:"101"` / `h` 是给**业务服务器**验证用的，不是易盾后台。

**PLT 桩表**（先建表，否则调用点全是错的）：

```console
$ # 逐桩解 adrp x16,#0x180000 + ldr x17,[x16,#imm]，与 .rela.plt 的 GOT 地址对照
$ ./work/venv/bin/python work/armdis.py lib/arm64-v8a/libnetseckit-4.2.4.so 0xfa50 --max 4
0x00fa50  adrp x16, #0x180000
0x00fa54  ldr  x17, [x16, #0x840]   ; -> 0x180840 = ptrace@LIBC
```

| 符号 | PLT 桩 | GOT | 调用点 | 说明 |
| --- | --- | --- | --- | --- |
| `ptrace` | 0xfa50 | 0x180840 | 0x4d6b8（唯一） | 包装器 0x4d6a0 = `return ptrace(0,0,0,0)`（PTRACE_TRACEME） |
| `dlopen` | 0xf9a0 | 0x1807e8 | 0x54770 | `dlopen("libc.so", 2)` —— **RTLD_NOW** |
| `dlsym` | 0xf910 | 0x180798 | 0x547b4 | `dlsym(h, "__system_property_get")` |
| `dlclose` | 0xf930 | 0x1807a8 | 0x547c0 | 取完符号立刻关句柄 |
| `signal` | 0xf7c0 | 0x1806f8 | 0x105e4（w0=5）/ 0x10600（w0=2） | 装 handler 0x4cf1c |
| `__cxa_atexit` | 0xfa00 | 0x180818 | 0x1069c / 0x106bc / 0x106dc | 见 §2.7 第 3 段（**不是 memcpy**） |
| `memset` | 0xf990 | 0x1807e0 | 0x546b8 / 0x547d8 | 给 resolver 的 char buf 清 0x100 字节 |
| `syscall` | 0xf980 | 0x1807d8 | 0xfdb90 / 0xfdc78 / 0xfdcf0 | 只用于 `x0=0x62`（`__NR_gettid`） |

**"二次加载"的真实内容**（不是加载易盾自家模块）：`0x54568` 在栈上逐字节拼
两段缓冲，经常量传播可完整解出：

```text
fp+0x58  7 字节  4b 4e 45 44 09 54 48
        → 0x54710 起 ^0x27 → "libc.so"            ← dlopen 的目标就是 libc
fp+0x60  21 字节 00 2c 0a 0a 07 11 08 32 2f 02 1d 1f 15 17 06 0d 26 38 02 11 74
        → 0x5477c 起链式异或（先 b[0x14]^=b[0]，再 b[i]^=b[i+1]，i=0x13..0）
        → "__system_property_get"                ← dlsym 的目标符号
```

解码复算：

```python
b=[0x00,0x2c,0x0a,0x0a,0x07,0x11,0x08,0x32,0x2f,0x02,0x1d,0x1f,
   0x15,0x17,0x06,0x0d,0x26,0x38,0x02,0x11,0x74]
b[0x14]^=b[0]
for i in range(0x13,-1,-1): b[i]^=b[i+1]
bytes(b).split(b'\0')[0]                                    # b'__system_property_get'
bytes(x^0x27 for x in [0x4b,0x4e,0x45,0x44,0x09,0x54,0x48])  # b'libc.so'
```

完整控制流（`0x54568`，`--max 70`）：

```text
0x054590  ldr  x3, [x21, #0xd58]     ; 0x180d58 = __stack_chk_guard
0x0545a8  str  x6, [x29, #0x178]     ; 金丝雀入栈
0x0545b0..0x054638  逐条 strb 填 fp+0x58（"KNED"+3 字节）
0x054640..0x054688  逐条 strb 填 fp+0x60（21 字节）
0x05468c  bl   #0x121cf8             ; std::string 构造+拷贝（strlen → 分配 → copy）
0x054694  ldur x0, [x0, #-0x18]      ; 读 *(x1) 再取 -0x18，仅作空检查
0x054698  cbz  x0, #0x546e0          ; 空 → 直接返回（不解析）
0x0546a0  ldr  x26, [x25, #0x350]    ; 缓存槽 0x3ca350
0x0546a4  cbz  x26, #0x54710         ; 缓存空 → 解析
0x0546b8  bl   #0xf990               ; memset(vbuf, 0, 0x100)
0x0546c4  blr  x26                   ; 调用缓存的函数指针
0x0546cc  bl   #0xf7d0               ; strlen(vbuf)
0x0546dc  bl   #0x122dfc             ; std::string::append(vbuf, len) → 输出
0x054710  mov  w2, #0x27 ; eor …     ; 解析：^0x27 解出 "libc.so"
0x054770  bl   #0xf9a0               ; dlopen("libc.so", 2)
0x054778  cbz  x0, #0x547bc          ; 失败 → 静默返回
0x05477c..0x0547a8  链式异或 → "__system_property_get"
0x0547b4  bl   #0xf910               ; dlsym(handle, name)
0x0547b8  str  x0, [x25, #0x350]     ; 缓存到 .bss 0x3ca350
0x0547c0  bl   #0xf930               ; dlclose(handle)
0x0547e0  b    #0x546bc              ; 走 "memset + blr"
```

**结论：所谓"二次加载"不是加载另一份 so，而是 `dlopen("libc.so")` +
`dlsym("__system_property_get")`**，即运行期解析 libc 的 `__system_property_get`
去读系统属性（`ro.*` 一类指纹），与"白盒密钥"无关。

关于调用约定：`0x54580 mov x0, x8` 说明返回值是 `std::string`（x8 = 隐藏返回指针），
`x1` 被当作 `JNIEnv*` 使用（`ldr x0,[x23]` → 取 `*env`，再 `ldur x0,[x0,#-0x18]` 做空检查）。
**该空检查具体取的是哪个 JNI 函数 = unconfirmed**（JNIEnv 函数表里 `-0x18` 不对应标准的
`FindClass(6)` 槽位，静态无法确定是不是混淆后的索引）。

**静态无直接调用点 ≠ 不会执行**：`0x54568` 与 `0x4d6a0`（ptrace 桩）都只作为
`.data.rel.ro` 的**虚表项**存在，注册者在 `.init_array[8] = 0x1059c`：

```console
$ readelf -rW lib/arm64-v8a/libnetseckit-4.2.4.so | awk '$1>="000000000017ce30" && $1<="000000000017cf30"'
17ce30 4dc90  17ce38 4d71c  17ce40 4d6a0  17ce48 4cf30  17ce50 4d6c4
17ce58 4d6f0  17ce60 4cf38  17ce68 4cf40  17ce70 4cf90
17ce90 51594  …  17cf08 5435c  17cf10 54568  17cf18 54db0  17cf20 54400
```

```text
0x01059c  ; .init_array[8]（0x1059c）
0x0105b8  add  x3, x20, #0x318        ; x3 = .bss 静态对象 0x3ca318
0x0105bc  ldr  x2, [x2, #0xcc8]       ; 0x180cc8 = RELATIVE → 0x3ca558（另一静态）
0x0105c8  add  x1, x21, #0xf1c        ; x1 = 0x4cf1c（vtable[0]：计数器 +1）
0x0105cc  str  x2, [x3, #0x18]        ; obj[0x18] = 0x3ca558
0x0105d8  strb wzr, [x3, #0x10]       ; obj[0x10] = 0（SIGTRAP 未装）
0x0105dc  str  x2, [x3, #8]           ; obj[8]    = 0x17ce30（vtable）
0x0105e0  strb wzr, [x3, #0x11]       ; obj[0x11] = 0（SIGINT 未装）
0x0105e4  bl   #0xf7c0  (w0=5)        ; signal(SIGTRAP=5, 0x4cf1c)
0x0105ec  b.eq #0x105f8               ; SIG_ERR(-1) → 不置旗标
0x0105f0  mov  w0, #1
0x0105f4  strb w0, [x19, #8]          ; obj[0x10] = 1
0x0105fc  bl   #0xf7c0  (w0=2)        ; signal(SIGINT=2, 0x4cf1c)
0x010604  cmn  x0, #1
0x010608  b.eq #0x10618
0x010610  mov  w0, #1
0x010614  strb w0, [x20, #0x11]       ; obj[0x11] = 1
```

【confirmed】`0xf7c0` 是 `signal@LIBC` 的 PLT 桩（GOT **0x1806f8**）。
handler 体 `0x4cf1c` 已完整解出，只有一条路径：

```text
0x04cf1c  adrp x1, #0x3ca000
0x04cf20  ldr  w0, [x1, #0x318]      ; 计数器
0x04cf24  add  w0, w0, #1
0x04cf28  str  w0, [x1, #0x318]
0x04cf2c  ret
```

即**命中 SIGTRAP/SIGINT 只把计数器 +1，不自杀、不改行为**。【likely】用途是"探针检测/
票数统计"（加载后读 `obj[0x10]` / `obj[0x11]` 判断是否收到过信号）；`obj+0x10/0x11` 的
读取者静态没找到 = unconfirmed。

**`0x3ca350` 的两种用途不可混为一谈**：

* `0x54568` 把 `0x3ca350` 当 **8 字节函数指针**缓存（`0x547b8 str x0,[x25,#0x350]`，
  `0x546a0` / `0x547c4` 读回并 `blr`）；
* `.init_array[9] = 0x10628` 只用 `0x3ca350` 当**基址算偏移**（`add x20, x19, #8` → 0x3ca358），
  真正读写的对象是 **0x3ca358 / 0x3ca360 / 0x3ca368**（三段 `std::string`），
  从不读 0x3ca350 的内容。两者地址相邻但**不共享状态**。

`0x10628` 的真实动作是"3 段 5 字节局域名的 `std::string` + `__cxa_atexit` 注册"：

```text
0x010648  add  x19, x19, #0x350       ; x19 = 0x3ca350
0x010654  add  x20, x19, #8           ; x20 = 0x3ca358
0x01065c  add  x22, x22, #0x2f8       ; x22 = 0x1492f8（"restric" 附近的只读串）
0x010678  bl   #0x121cf8              ; std::string(0x3ca358) ← x22, len 由 x21 传出
0x010690  ldr  x20, [x20, #0xc98]     ; 0x180c98 = RELATIVE → 0x121f3c（静态函数）
0x01069c  bl   #0xfa00                ; __cxa_atexit(fn, &0x3ca358, &__dso_handle@0x181000)
0x0106a0  mov  x0, x25                ; x25 = 0x3ca360
0x0106ac  bl   #0x121cf8              ; 第二段
0x0106bc  bl   #0xfa00                ; __cxa_atexit
0x0106c0  mov  x0, x23                ; x23 = 0x3ca368
0x0106cc  bl   #0x121cf8              ; 第三段
0x0106dc  bl   #0xfa00                ; __cxa_atexit
```

两个容易读错的地方：(1) `bl 0xfa00` 是 `__cxa_atexit`，**不是** memcpy；(2) `0x10628`
**不调用** `__system_property_get`，它只构造字符串并注册退出回调。
`0x3ca358` 上真正的读取者 = **unconfirmed**。

调用侧是纯虚分派（同表 `0x4d6c4`）：

```text
0x04d6cc  ldrb w1, [x0, #8]      ; 开关
0x04d6d0  cbz  w1, #0x4d6e4      ; 关 → 直接返回 1
0x04d6d4  ldr  x1, [x0, #0x10]   ; 子对象 = 0x3ca558
0x04d6d8  mov  w0, #5            ; ⚠ 不是参数：x0 此处已被上面 ldrb 覆盖
0x04d6dc  ldr  x1, [x1]          ; 子对象->vtable[0]
0x04d6e0  blr  x1                ; 间接调用
```

所以"静态无直接调用点"≠"不会执行"。**哪个业务路径会调到 0x17cf10 / 0x17ce40 这两个槽
= unconfirmed**，需 hook（§5 D3/D4）。`0x3ca350` 的全库读点只有 `0x546a0` 与 `0x547c4`
（都在 `0x54568` 内）——全 `.text` 扫 `ldr …, #0x350]` 共 5 处，其余 3 处是栈槽
（`0xe5840` 的 `[x29,#0x350]`）或别的基础寄存器（`0x134d1c` / `0x1362f8`）。

---

## 3. `libapp.so`（Flutter AOT）

### 3.1 blutter 产物

```console
$ wc -l analysis/dump/blutter/pp.txt analysis/dump/blutter/objs.txt
45055 pp.txt
55389 objs.txt
$ find analysis/dump/blutter/asm -name '*.dart' | wc -l
1103
```

索引见 `reports/blutter-index.txt`。本文用到的 6 个文件：

```text
asm/sportworld_flutter/base/network/client/api_service.dart                       1178 行
asm/sportworld_flutter/base/network/client/net_dio_factory.dart                    291 行
asm/sportworld_flutter/base/network/interceptors/common_encryption_interceptor.dart 1323 行
asm/sportworld_flutter/base/network/interceptors/common_param_interceptor.dart      275 行
asm/sportworld_flutter/base/network/interceptors/net_exception_interceptor.dart    1115 行
asm/sportworld_flutter/hybrid/channel_runtime/net/native_network_bridge.dart       2271 行
```

**没有 OkHttp**【confirmed】：`grep -ril okhttp analysis/dump/blutter | wc -l` → `0`；
`net_dio_factory.dart` 里是 `IOHttpClientAdapter()`，底层 `dart:io` 的 `_HttpClient`。
Flutter 走 Dart 自己的 HTTP 栈，不经过 Java 的 OkHttp 拦截器 —— 这正是 hybrid 必须自己实现
headerSign 的原因。

### 3.2 `ApiService::_request` 的完整调用链

```text
ApiService::get / post
  └─ _request(0x3de43c)
       ├─ await _ensureBootstrap()                        0x3de4b4 → 0x409ef8
       │     ├─ NativeNetworkBridge::getBootstrapConfig   0x409fd8 → 0x40a150
       │     │    └─ MethodChannel.invokeMethod("native_network_channel", "get_bootstrap_config")
       │     │    └─ NativeNetworkBootstrapConfig.fromMap 0x40a518
       │     │         ├─ "domains"                       0x40a544 → field_7
       │     │         ├─ "auth"                          → field_f
       │     │         ├─ "device"                        → field_13
       │     │         ├─ "encipherEnabled"  0x40abc0      → field_23
       │     │         ├─ "httpLog"          0x40ac0c      → field_27
       │     │         ├─ "plainBodyRelativePaths"        0x40ac5c → field_2b
       │     │         └─ "plainBodyUrlContainsFragments" 0x40ac8c → field_2f
       │     ├─ CharlesProxy::applyBootstrapEnvironment   0x40a044 → 0x40a0fc
       │     └─ 日志 "bootstrap ok: env=… encipher=… httpLog=…"（0x40a07c 起）
       ├─ _requireBaseUrl()                                0x3de4c8 → 0x409dd0 → getBaseUrl 0x409df4
       ├─ _interpolate() × N（拼 URL + debugPrint "🚀 请求发出: "）
       ├─ Options() + copyWith()                           0x3de664 / 0x3de670
       └─ _send()                                          0x3de688 → 0x3de8f4
            ├─ bootstrap == null / encipherEnabled == false → _dioPlain  0x408ef8
            └─ 否则                                          → _dioCipher 0x409d44
                 两者都进 NetDioFactory::create(0x408f3c)，只有 bool 参数不同
            └─ 方法分派：POST/PUT/DELETE/其余
```

`_send` 的闸门（**关键点**）：

```text
0x3de920  ldr  x0, [THR, #0x68]
0x3de924  ldr  x0, [x0, #0x1b58]   ; StaticField 0xdac = bootstrap 配置
0x3de928  cmp  w0, w22             ; w22 = NULL
0x3de92c  b.eq 0x3de960
0x3de930  ldur w4, [x0, #0x23]     ; field_23 = encipherEnabled
0x3de938  tbnz w4, #4, 0x3de960    ; false → _dioPlain
0x3de93c  ldr  x0, [x0, #0x1b68]   ; InitLateStaticField(0xdb4) → _dioCipher
0x3de960  ldr  x0, [x0, #0x1b60]   ; InitLateStaticField(0xdb0) → _dioPlain
```

**加密与否只由 `bootstrap.flags.encipherEnabled` 决定**，与 URL、与 `isNormal` 表都无关。
`_dioPlain` 与 `_dioCipher` 的形状：

```text
0x408ef8 _dioPlain : add x1, x22, #0x30（false） → bl 0x408f3c create
0x409d44 _dioCipher: add x1, x22, #0x20（true）  → bl 0x408f3c create
```

（blutter 全仓统计：`add x?,NULL,#0x20` = `true` 1883 次、`#0x30` = `false` 1887 次，无歧义。）
宿主 `NativeNetworkEncipherPolicy.isEncipherEnabled()` 恒 `true`，所以 `_send` 永远走
`_dioCipher`；只有 bootstrap 失败或 401 后 `StoreStaticField(0xdac, null)` 才会退到明文 Dio。

### 3.3 `NativeNetworkBridge` 的 op 分派表

Channel 名 `native_network_channel`（Kotlin `NativeNetworkChannel.register()` 里
`new MethodChannel(binaryMessenger, "native_network_channel")`）。Dart 侧调用点
`native_network_bridge.dart`。Kotlin 侧是**两级分派**：先按 `call.method` 的 `hashCode`，
再按 `op` 的 `hashCode`（数字与 `String.hashCode` 手算一致）：

| `call.method` | hashCode | 分支 |
| --- | --- | --- |
| `network_outbound` | 1593988577 | 二级按 `op` |
| `network_inbound` | −1333817752 | 只认 `decrypt_response` |
| `get_bootstrap_config` | 1346429948 | 直接 `buildBootstrapConfig()` |
| 其他 | — | `result.notImplemented()` |

`network_outbound` 的 `op`：

| `op` | hashCode | 返回 | 附加参数 |
| --- | --- | --- | --- |
| `common_param_headers` | 86251136 | `Map` 公共头（含 tokenSign） | `resolvedUrl` |
| `prepared_security` | 931301634 | `{resolvedUrl, finalHeaders, finalBodyText, needDecryptResponse, debug}` | `method, domain, path, headers, bodyText, needEncryptBody` |
| `host_action` | 1646680237 | `{ok:true}` | `action` ∈ {`clear_local_login_state`, `notify_http_unauthorized`} |
| `demo_native_publish_dynamic` | 1750576835 | demo 字符串 | `jsonBody` |
| 其他 | — | `result.error("unknown_outbound_op", …)` | — |

`network_inbound` 的 `op`：

| `op` | 返回 |
| --- | --- |
| `decrypt_response` | `{text: …}`；参数 `rawText` |
| 其他 | `result.error("unknown_inbound_op", …)` |

Dart 侧字面量（`reports/bridge-payload-literals.txt`，带 `[pp+…]` 池偏移）：
`"op" "prepared_security" "method" "domain" "path" "headers" "bodyText" "needEncryptBody"
→ "network_outbound"`；`"op" "common_param_headers" "resolvedUrl" "headers"`；
`"op" "host_action" "action"`；`"op" "decrypt_response" "rawText" → "network_inbound"`。

`getInterceptorPreparedRequestSecurity`（0x8b8f44）在 payload 里放的是**枚举名**而不是 URL，
并且每个字段取自哪个实参，blutter 的 `SetupParameters` 与 `StoreField` 都能一一对上：

```text
0x8b8f50  SetupParameters(this→fp-0x18, r2→fp-0x20, r3→fp-0x28, r5→fp-0x30,
                          r6→fp-0x38, r7→fp-0x40, 栈上 r4→fp-0x10)   ← r4 走栈（第 6 个实参）
0x8b8fc4  ldur x1, [fp, #-0x38]  → "method" 字段      = r6
0x8b8fd8  ldur x1, [fp, #-0x28]  → domain 枚举 r1->field_7 → 字符串 r5
0x8b8ff8  "run"      0x8b9000  "discovery"   0x8b9008  "dataCollection"
0x8b9018  "activity" 0x8b9020  "partner"
0x8b9034  StoreField r0->field_23 = r5            ; domain
0x8b9040  StoreField r0->field_2b = r4（fp-0x10） ; path      = 栈上第 6 个实参
0x8b9050  StoreField r0->field_33 = r2（fp-0x20） ; headers
0x8b9060  StoreField r0->field_3b = r3（fp-0x28） ; bodyText
0x8b9070  StoreField r0->field_43 = r1（fp-0x40） ; needEncryptBody = r7
```

即参数顺序是 `(this, method, path, headers, bodyText, needEncryptBody)`，
而**`needEncryptBody` = r7 = 第 6 个实参（只在 r7 里，因为 r4 走栈）**。
所以它是**调用方传进来的**，不是函数内算出来的。

调用方 `CommonEncryptionInterceptor.onRequest` 传的正是 `gatewayNeedEncryptBody` 的返回值：

```text
0x8b8b30  ldur w5, [x0, #0x2f]        ; extra map → fp-0xd8
0x8b8b48  _getValueOrData(extra, "skipBodyEncryption") → fp-0xe0（值）
0x8b8b88  r16 = true ; 动态转换         → x5 = 布尔
0x8b8bb0  bl NetworkRequestUtils::gatewayNeedEncryptBody → x0
0x8b8bb8  stur x0, [fp, #-0xd8]       ; ⚠ 覆盖了原来的 extra map 槽
0x8b8c30  ldur x7, [fp, #-0xd8]       ; → 第 6 实参 = gatewayNeedEncryptBody 的结果
```

【confirmed】`needEncryptBody` **就是** `gatewayNeedEncryptBody` 的返回值
（fp-0xd8 在 0x8b8bb8 被覆盖，之后不再写入）。

### 3.4 Dio 拦截器注册顺序

```text
NetDioFactory::create(0x408f3c)
0x408f64  tbnz w3,#4 → 0x408f74          ; 内部 bool 分支
0x408f94  BaseOptions()
0x408fb0  createDio()
0x408fb8  IOHttpClientAdapter()          ; 传输层 = dart:io _HttpClient
0x40900c  getInterceptorNetException()   ; [0]
0x409020  getInterceptorCommonParam()    ; [1]
0x409070  ldur x0,[fp,-0x10]; tbnz w0,#4 → 0x409100   ← 唯一开关
0x409078  getInterceptorCommonEncryption() ; [2]（仅在 flag=true 时挂）
0x409104  getInterceptorHttpLog()          ; [3]
```

顺序 **NetException → CommonParam → CommonEncryption → HttpLog**（`reports/bridge-call-chain.txt §1`）。
0x409070 的 `tbnz` 就是 `encipherEnabled`：false 时整条加密拦截器不挂。

`CommonEncryptionInterceptor.onRequest`（0x8b8760）关键步骤：

```text
0x8b879c  ApiService::_ensureBootstrap()
0x8b87cc  extra["skipEncryption"]
0x8b88d8  buildCommonParamInterceptorHeaders()   ; 再拿一次公共头
0x8b8b30  r5 = request->field_2f (extra map)
0x8b8b40  "skipBodyEncryption" → _getValueOrData
0x8b8b88  r16 = true ; blr (dynamic 转换)         ; → w5 = 布尔值（缺失即 null → false）
0x8b8bb0  NetworkRequestUtils::gatewayNeedEncryptBody(0x8b9578) → 存 [fp-0xd8]
0x8b8bd0  NetworkRequestUtils::normalizeHeaders(0x8b945c)
0x8b8bec  LinkedHashMap.from(headers)
0x8b8c00  remove("Content-Type")
0x8b8c38  getInterceptorPreparedRequestSecurity（第 7 个实参 r7 = [fp-0xd8]）
```

`gatewayNeedEncryptBody`（0x8b9578）的真实语义是一条三段短路：

```text
0x8b9598  tbnz w5,#4, 0x8b95ac     ; w5 = skipBodyEncryption；w5 为 false 才继续
0x8b959c  add  x0, NULL, #0x30     ; 否则 → return false
0x8b95ac  bl   shouldEncryptBody(0x8b9808)
0x8b95b0  tbz  w0,#4, 0x8b95c4     ; shouldEncryptBody 为 true 才继续，否则 return false
0x8b95c8  bl   NetworkBootstrapHolder::plainBodyPathMatches(0x8b95f8)
0x8b95cc  tbnz w0,#4, 0x8b95e0     ; 不匹配 → return true
0x8b95d0  add  x0, NULL, #0x30     ; 匹配（明文名单）→ return false
0x8b95e0  add  x0, NULL, #0x20     ; true
```

（Dart 布尔编码：`true = NULL+0x20` → bit5，`false = NULL+0x30` → bit4，
所以 `tbnz w,#4` = "为 false 则跳"、`tbz w,#4` = "为 true 则跳"。）

* `shouldEncryptBody(r1,r2)`（0x8b9808，指令级）：

  ```text
  0x8b9820  ldur w0, [x1, #7]           ; r1 的第一个字段（长度位）
  0x8b9824  cbz  w0, #0x8b9870          ; 为 0 → return false
  0x8b9834  GDT[cid_x0 - 0xff6]()       ; 对 r2 做一次动态零参调用（无参 getter/方法）
  0x8b9848  "GET"                        ; 与字面量比较（stp x16,x0,[SP]; blr）
  0x8b9864  eor  x1, x0, #0x10          ; 取反布尔
  ```

  结合调用点实参（`0x8b8b0c mov x3,x0` 后 `fp-0xe8` 是 `encodeBody()` 的文本、
  `0x8b8b2c` 的 `fp-0xe0` 来自 `request->field_7`），语义是"**body 非空且方法不是 GET**"。
  r2 具体指向 `RequestOptions` 的哪个成员（`field_7` 的偏移与动态方法槽位）**unconfirmed**。
* `plainBodyPathMatches`（0x8b95f8，属 `NetworkBootstrapHolder`）：`_normalizeRelativePath()` 后
  `_plainBodyRelativePaths.contains(p)` ∨ `url.contains(fragment)`；命中即"明文直通"。
* `_plainBodyRelativePaths` / `_plainBodyUrlContainsFragments` 的 Dart 侧默认值都是
  **`const []`**，真正内容由 `NetworkBootstrapHolder.apply`（0x40a1fc `StoreStaticField(0xdec)`）
  从 bootstrap 灌入。宿主下发的是 `NativeNetworkPlainBodyPaths`：

  ```text
  exactRelativePaths = ["/api/v4/upload/image/2", "/api/v70300/dynamic/exposure"]
  ```

**所以**：POST 且 header 非空、path 不在那两条里 → `gatewayNeedEncryptBody = true`，
且它的返回值经 `fp-0xd8` 直接成为 `getInterceptorPreparedRequestSecurity` 的第 6 实参
`needEncryptBody`（§3.3 末尾的 `0x8b8c30`）。
**"hybrid 的 POST body 会加密"因此是 confirmed（代码级），仍待抓包复核（§5 D6）。**

### 3.5 `compose()` 的字节级契约

`NativeNetworkRequestSecurityComposer.compose(method, domain, path, headers, bodyText, needEncryptBody)`：

```java
Map r = NativeNetworkGatewayUrls.resolveAndFlags(domain, path);
resolvedUrl = r["resolvedUrl"]; isNormal = r["isNormal"];

LinkedHashMap h = new LinkedHashMap();
for (e : headers.entrySet())                    h.put(e.key, e.value);   // ← Flutter 传来的
for (e : NativeNetworkFlutterParamHeaders.build(resolvedUrl).entrySet()) h.put(e.key, e.value); // ← 覆盖同名

String body = NativeNetworkGatewayBodyNormalizer.normalizeJson(path, bodyText);
if (method == "POST" && body.length() > 0)      h.put("Content-Length", String.valueOf(body.getBytes().length));

h.put("headerSign", cipher.headerSignFromOrderedEntries(entries(h), isNormal));
h.remove("Content-Length");

if (needEncryptBody && method == "POST" && body.length() > 0)
    body = cipher.encrypt(body, isNormal);

return {resolvedUrl, finalHeaders=h, finalBodyText=body,
        needDecryptResponse = !isNormal,
        debug = {composedVia:"native_prepared_merge_common_param", timeStamp, nonce, tokenSign}};
```

四个容易踩的点：

1. **`Content-Length` 参与签名但在发送前删除**。服务端看到的头里没有它，签名明文里有。
   客户端自签必须照做。
2. **`remove("Content-Length")` 是大小写敏感的**，Dart 侧若本来就带同名头会被一并删掉 →
   实际发出的 POST 可能没有 `Content-Length`（由 Dart 重新补）。**likely**，需抓包（§5 D11）。
3. **顺序 = 插入序**：Flutter headers → `NativeNetworkFlutterParamHeaders.build()` → Content-Length
   → headerSign。Retrofit 那条链用 `HashMap`（桶序），**两条链的签名明文顺序不同，不能互换**。
4. `NativeNetworkFlutterParamHeaders.build(resolvedUrl)` 有两条分支：
   `resolvedUrl` 命中 `api/v76/datacollection/verify` → `verifyLiteHeaders()`，
   否则 → `fullCommonParamHeaders()`。

`fullCommonParamHeaders()` 自带 3 个固定头（`Accept`、`Content-Type`、`appVersion`），
再并入 `HttpUtil.getHeaderMap()` 的 **20 个**键：

```text
osType DeviceId osVersion deviceName IMEI logicPixel physicPixel androidId
blMac wifiMac cpuModel isRoot appUpdateTime appInstallTime nonce timeStamp
CustomDeviceId uid token tokenSign
```

合计 **3 + 20 = 23**，与 `docs/15` 的"23 个公共头"对得上。
`tokenSign` 由 `o00O00O.OooO0oO(ArrayMap{timeStamp, token, uid})` 生成，
salt = `SportJniUtils.getSecretKey(5)`（`o00O00O.java:24` 与 `:109`）。

`headerSign` 的明文与输出（`NativeNetworkGatewayCipher`）：

```java
private String encryptString(String input, boolean isNormal) {
    if (isNormal) return trim(input);                       // 明文
    return SecretUtils.getSecretManager().encryptStringToServer(trim(input));   // 通道 0
}
```

`headerSignFromOrderedEntries` 把 `[{key,value}, …]` 重建成 `LinkedHashMap` 后
`gson.toJson(map)`，**value 保留原类型（数字不加引号）**。

### 3.6 端点/字段映射 → `endpoint-catalog.json`（只写 evidence）

按简报，只写 `evidence`、不改结构。做法（`analysis/native/work/patch_catalog_evidence.py`）：

* 读 `analysis/api/endpoint-catalog.json`（只读加载），对每个 `endpoints[*].evidence`
  增加一个 `native_gateway` 对象；
* 结构断言：顶层 key 集合、每个端点的 key 集合、`evidence` 之外的全部字段值、数组长度
  都必须不变，`assert` 失败即退出；写前备份到 `reports/endpoint-catalog.before-native.json`。

```console
$ ./work/venv/bin/python work/patch_catalog_evidence.py --check
[check] 待更新端点: 0        ← 已打过，幂等
$ ./work/venv/bin/python work/patch_catalog_evidence.py
[ok] 更新 89 个端点的 evidence；新增 key 集合: {('native_gateway',)}
[ok] 备份: analysis/native/reports/endpoint-catalog.before-native.json
```

复核（`json.load` 统计）：

```text
top-level keys : schema_version generated_at target transport models absent_flows endpoints bridge_calls login_boundary semester_progress
endpoints      : 89
native_gateway : 89
is_normal=True : 0
request_body   : encrypted 63 / n/a (no body) 24 / trim_then_encrypt 1 / not_encrypted 1
trim_then_encrypt : /api/obs/temporary/url
not_encrypted     : /api/v4/upload/image/2
```

新增字段示例（`/api/obs/temporary/url`）：

```json
"native_gateway": {
  "resolved_url": "https://run.gxapp.iydsj.com/api/obs/temporary/url",
  "is_normal": false,
  "header_sign": "netease_whitebox_envelope",
  "request_body": "trim_then_encrypt",
  "response_decryption": "on",
  "netease_channel": 0,
  "source": "docs/21-native-layer-reverse.md §3.3; analysis/native/reports/catalog-isnormal-analysis.txt"
}
```

判定规则（每条都有代码依据）：

| 字段 | 取值 | 依据 |
| --- | --- | --- |
| `resolved_url` | `NativeNetworkGatewayUrls.resolve(domain, path)` | run / discovery / dataCollection / activity / partner |
| `is_normal` | `url.contains(NORMAL_URL[i])`，19 条白名单 | `CommonServerManager.NORMAL_URL` |
| `header_sign` | `isNormal ? trim(json) : encryptStringToServer(json)` | `NativeNetworkGatewayCipher.encryptString` |
| `request_body` | POST 才有；两条 `plainBodyRelativePaths` 不加密；`api/obs/temporary` 只 trim | `NativeNetworkPlainBodyPaths` + `BodyNormalizer` |
| `response_decryption` | `needDecryptResponse = !isNormal` | `compose()` |
| `netease_channel` | 恒 0 | `NeteaseManager` |

统计：**89 个端点里 0 个命中 `NORMAL_URL`**，全部走"headerSign 加密 + 响应解密"；
（87 为打补丁当时的快照；现 catalog 已是 89 条，`native_gateway` 覆盖 89/89）
`/api/v4/upload/image/2` body 不加密；`/api/obs/temporary/url` body 只 trim。
这与 `docs/17` 的 `login_boundary` / `absent_flows` 自洽：**登录、验证码、encryptData、
alipay/auth 这些明文接口不在 Dart AOT 里**，由原生 Java/Kotlin 的独立 OkHttp 客户端承担。

---

## 4. 三方数据流（文字时序图）

### 4.1 请求方向

```text
[业务 Dart 代码]
   │ ApiService::get/post(path, query, domain, …)
   ▼
[ApiService::_request 0x3de43c]
   │ await _ensureBootstrap()
   │    └─MethodChannel("native_network_channel").invokeMethod("get_bootstrap_config")
   │         ──(platform)──►  [Kotlin NativeNetworkChannel.dispatch]
   │                              case "get_bootstrap_config":
   │                                NativeNetworkSecurityHelper.buildBootstrapConfig()
   │                                  ├─ domains: run/discovery/dataCollection/activity/partner
   │                                  ├─ auth:    uid/token/loggedIn
   │                                  ├─ device:  rawDeviceId/deviceId/deviceName/osVersion
   │                                  └─ flags:   encipherEnabled=true, httpLog=false,
   │                                              plainBodyRelativePaths[],
   │                                              plainBodyUrlContainsFragments[]
   │         ◄──(platform)── {domains, auth, device, flags}
   │    └─ NativeNetworkBootstrapConfig.fromMap 0x40a518
   │    └─ NetworkBootstrapHolder.apply 0x40a1fc（灌 static field 0xdec/0xdf0）
   │ _requireBaseUrl() 选域名
   ▼
[ApiService::_send 0x3de8f4]
   │ encipherEnabled == true → _dioCipher 0x409d44 → NetDioFactory.create(true)
   ▼
[Dio 拦截器链]
   │ [1] CommonParamInterceptor
   │      └─MethodChannel.invokeMethod("network_outbound",
   │            {op:"common_param_headers", resolvedUrl})        ；23 个公共头
   │ [2] CommonEncryptionInterceptor.onRequest 0x8b8760
   │      ├─ gatewayNeedEncryptBody(...) → fp-0xd8（就是下面的 needEncryptBody）
   │      ├─ normalizeHeaders(); 删 "Content-Type"
   │      └─MethodChannel.invokeMethod("network_outbound",
   │            {op:"prepared_security", method, domain:"run", path, headers, bodyText,
   │             needEncryptBody:<gatewayNeedEncryptBody 的返回值>})
   │             ──(platform)──►  [Kotlin NativeNetworkChannel.prepareRequestSecurity]
   │                                 └─ NativeNetworkRequestSecurityComposer.compose()
   │                                      ├─ GatewayUrls.resolve → resolvedUrl / isNormal
   │                                      ├─ LinkedHashMap: Dart headers + 23 公共头
   │                                      ├─ BodyNormalizer.normalizeJson(path, bodyText)
   │                                      ├─ POST 且非空 → put("Content-Length", n)
   │                                      ├─ headerSignFromOrderedEntries(entries, isNormal)
   │                                      │    isNormal → trim(json)
   │                                      │    else     → Base64(json) → SecruityInfo
   │                                      │               .encryptStringToServer(b64, 0)
   │                                      │               → libnetseckit w3270a03dafee4a0a
   │                                      │               → {"d","h","k","p":"101","t":"0"}
   │                                      ├─ remove("Content-Length")
   │                                      ├─ needEncryptBody → encrypt(body)
   │                                      │    isNormal → trim；else → 同上，再套一层信封
   │                                      └─ needDecryptResponse = !isNormal
   │             ◄──(platform)── {resolvedUrl, finalHeaders, finalBodyText,
   │                               needDecryptResponse, debug}
   │      └─ request.copy(headers: finalHeaders, data: finalBodyText)
   ▼
[IOHttpClientAdapter / dart:io _HttpClient]      ；不是 OkHttp
   │ POST https://run.gxapp.iydsj.com/...
   │   headers: 22 个（Content-Length 已被 compose 删掉，Dart 自行补）+ headerSign(信封)
   │   body   : 信封字符串或明文 JSON
   ▼
[服务端]
```

### 4.2 响应方向

```text
[服务端]
   │ 200 {…} 或 {d,h,k,p,t} 信封
   ▼
[dart:io → Dio Response]
   │
[NetExceptionInterceptor]
   │ 401 → ApiService 闭包 0x409838: StoreStaticField(0xdac, null)
   │        + NativeNetworkBridge.notifyHttpUnauthorized
   │            → MethodChannel("network_outbound",
   │                {op:"host_action", action:"notify_http_unauthorized"})
   │            → Kotlin: RequestManager 退出登录 + LiveData.postValue(true)
   ▼
[CommonEncryptionInterceptor.onResponse]
   │ needDecryptResponse == true
   │    └─MethodChannel.invokeMethod("network_inbound",
   │          {op:"decrypt_response", rawText})
   │          ──(platform)──► [Kotlin NativeNetworkChannel.dispatch]
   │                            case "network_inbound":
   │                              NativeNetworkSecurityHelper.decryptResponse(rawText)
   │                                └─ GatewayCipher.decryptResponse
   │                                     ├─ Base64.decode(rawText.trim())
   │                                     ├─ SecruityInfo.decryptStringFromServer(b64, 0)
   │                                     │    → libnetseckit w1228bcedf6204eeb
   │                                     └─ 失败 → Result(exception) → 回退原始 rawText
   │          ◄──(platform)── {text: "…明文 JSON…"}
   ▼
[业务 Dart 代码]
```

### 4.3 三条"不交叉"的旁路（最容易误判）

```text
A. Retrofit/OkHttp（原生 Java：登录、老师、跑步、验证码）
     net/CommonEncryptionInterceptor → SecretUtils.getSecretManager() → 同一个 libnetseckit 通道 0
     headerSign 明文 = Gson(HashMap)   ← 桶序，与 hybrid 不同
     tokenSign salt  = SportJniUtils.getSecretKey(5) → libswsport

B. Flutter hybrid（本文主线）
     Dart → MethodChannel → Kotlin → libnetseckit；tokenSign 由 HttpUtil.getHeaderMap 填，
     salt 同样是 getSecretKey(5)

C. lite/verify 明文接口
     R.string.md5_sign_salt = "&wh2016_swcampus"（不是 native salt；
     只有 verifyLiteHeaders 与异常 fallback 用它）
```

**libswsport 只在 A、B 的 Java 侧被调用，Dart 从不直接调它** —— 这是"三者边界"的核心结论：
`libswsport` 是 **salt/AES 提供者**，`libnetseckit` 是 **白盒信封生成器**，
`libapp` 只是 **编排者**。

---

## 5. 盲区清单

### 5.1 自定义 VM / 混淆，静态不可展开

| 位置 | 现象 | 为什么是盲区 | 需要什么 |
| --- | --- | --- | --- |
| `libnetseckit` 加密核心 | 表驱动字节置换（`eor w16,w2 / ldrb w6,[x19,#8] / eor w15,w15,w16` 链式），无明文 S 盒 | 白盒把密钥折进查找表，静态只能看出"链式 XOR + 置换" | 已知明文 trace 中间值，做等价模型 |
| `libnetseckit` 的 `k` 字段 | 每次不同（128 字节 raw），`d`/`h` 每次相同 | 随机数源（getrandom? urandom? 时间?）静态不可判 | hook `getrandom` / `open("/dev/urandom")` |
| `libnetseckit` 通道 1 | h 24→48 字节、k 128→113 字节，`d` 长度不变但内容不同 | 算法分支在 `wee0ce70608106cfb` / `w30f61757150c7426` 内 | 与通道 0 做差分 |
| `libnetseckit` 的 `RegisterNatives` 闸门 | `0x26668 cmp w26,#1; b.ls 0x28628` 模拟中从未成立 | 前置条件是 `context` 校验，Unicorn 无 Android 运行时 | 真机 Frida hook `RegisterNatives` |
| `libnetseckit` 的 vtable 分派 | 0x17cf10(0x54568)、0x17ce40(0x4d6a0) 无直接调用者，只经 `0x4d6c4` 的 `blr` 到达 | 不知道哪个业务路径会走到这两个槽 | hook `dlopen`/`ptrace`，或对 `.data` 0x3ca318 下断 |
| `libnetseckit` 的 APK 自检 | license.apk 必须保留签名块 + `assets/pic_error_78219.png` | 读 zip 的哪个字段、怎么进门禁，未知 | 差分：逐步删改 license.apk 看返回变化 |
| `libswsport` 的 `.data` 解码器 | 0x126dc 逐块不同常数（0x76/0x89、0xbb…），掩码来自 `.bss` 零值 | 无闭式公式 | 已用 Unicorn 解决；**换版本必须重跑** |
| `libswsport` 的 `md5` | 1076 字节，体内只有 `std::string::assign` 与 `__stack_chk_fail` 出口，MD5 主体未逐条展开 | 不确定是标准 MD5 还是变体 | 已知向量对比（`md5("")` / `md5("abc")`） |
| `libswsport` 第 3–7 个构造函数 | 0x10ba8/0x10c9c/0x10d90/0x10ddc/0x10df4 未逐个展开 | 是否也改写 `.data` 未知（已确认 0x126dc 覆盖 0xab010–0xab1e5、0x13114 覆盖 0xab1e8–0xab1ed） | 逐个跑一遍 Unicorn，比对 `.data` 差异 |
| `libapp.so` 的类名 | blutter 只有 `_`（AOT 剥离符号），靠 `pp.txt` 字符串池与调用图推断 | 只有 `[pp+…]` 字面量可靠 | `objs.txt` + 地址交叉；见 `reports/blutter-index.txt` |
| `libapp.so` 的 `GDT[cid_x0 + 0x…]` | `shouldEncryptBody` 有 `GDT[cid_x0-0xff6]()` | Dart 接口分派表，静态不知落到哪个实现 | 结合 `objs.txt` 的 cid 表 |

### 5.2 必须动态才能确认的结论

| # | 结论 | 当前标签 | 动态方案（≤15 分钟） |
| --- | --- | --- | --- |
| D1 | `RegisterNatives` 真的注册了 14 个方法，名字/签名与 §2.3 一致 | unconfirmed | Frida hook `JNIEnv->RegisterNatives`，打印 count + 每条 name/sig |
| D2 | `getSecretKey(5)` 运行时值 = `2slhe02l…` | confirmed（模拟） | 最小 APK 打一条 `SALTPROBE:5=…` |
| D3 | 哪个路径调到 vtable 槽 0x17cf10（`__system_property_get` 装载） | unconfirmed | hook `dlopen`/`dlsym`，打印 `args[0]` 与返回 |
| D4 | `ptrace(PTRACE_TRACEME)` 是否被间接调用 | unconfirmed（静态无直接调用者） | hook `ptrace`；若从不命中，静态结论坐实 |
| D5 | hybrid 请求的 headerSign 明文顺序 = 插入序 + Content-Length | confirmed（代码）/ 缺抓包 | mitmproxy 抓一个 POST，用 JVM 复算 Gson(LinkedHashMap) 比对 |
| D6 | 真实 POST 的 body 是信封而非明文（= `gatewayNeedEncryptBody` 返回 true） | confirmed（代码）/ 待抓包 | 抓包看 body 是否可读 JSON |
| D7 | `isNormal` 白名单"明文直通"是否真的发生 | likely（89 端点全 false，但白名单路径本身没被调用过） | 打一个 `api/v76/datacollection/pv` 看 headerSign 是否等于明文 JSON |
| D8 | `tokenSign` 是否被网关校验 / 双 salt 兼容 | unconfirmed | `docs/15 §6 E2` 的双盐对照 |
| D9 | 通道 1 与通道 0 的差异（h 24→48、k 128→113） | unconfirmed | 同一明文跑 `encryptStringToServer(str, 1)`，比较 `d` |
| D10 | `h` / `k` 的随机源 | unconfirmed | hook `getrandom` / `open`；同进程连续两次看 `k` 是否共用随机流 |
| D11 | `Content-Length` 被 `remove` 后，Dart 是否会补 | likely | 抓包看 POST 是否有 `Content-Length` |
| D12 | `0x4cf1c`（SIGTRAP/SIGINT handler）是否只是计数器 | unconfirmed | 对 `0x3ca318` 下硬件写断点，看谁在写 |

### 5.3 本轮的已知局限

* **Unicorn 没有映射 heap**：`libnetseckit` 的 `malloc` 走桩返回固定指针，§2.3 的表能读出来，
  但依赖堆布局的路径（vtable 分派）不可信。
* **没有真机 root**：动态证据全部来自 `tools/secprobe`（非 root、伪造 `Context`），
  它**不加载官方 `libapp.so`**，所以 Dart 侧只有静态 + blutter。
* **blutter 版本绑定**：`libapp.so` = `b4c6738f…`；换 APK 版本后 `pp.txt` 偏移全部失效。
* **`p:"101"` 的含义**未解：可能 SDK 版本、可能算法版本，二进制里没有对应字符串。
* `libswsport` 的 `.data` 解码器只对当前版本做了完整模拟；arm64 与 arm32 的常数不同。
* `emu_swsport.py` 里 `0x103b0`(strlen)/`0x10250`(malloc)/`0x10670`(memset)/`0x10200`(free)/
  `0x10800`(EVP_aes_128_cbc)/`0x106f0`(EVP_EncryptInit_ex) 等 174 个 PLT 桩用 Python 实现；
  `_dioCipher` 之类只走 `strlen`+`assign` 的路径是可靠的，涉及 EVP 实际加解密的返回值未校验。

---

## 6. 复现命令

```bash
cd /home/shizuku/Repo/sports-world-campus-analysis/analysis/native

# ---- libswsport ----
readelf --dyn-syms -W lib/arm64-v8a/libswsport.so | grep -E 'Java_|JNI_OnLoad'
readelf -lW        lib/arm64-v8a/libswsport.so                 # 两个 PT_LOAD
readelf -SW        lib/arm64-v8a/libswsport.so | grep -iE 'init_array|fini_array'
readelf -dW        lib/arm64-v8a/libswsport.so | grep -iE 'INIT|FINI'
readelf -rW        lib/arm64-v8a/libswsport.so | awk '$1>="00000000000a5ec8" && $1<="00000000000a5f20"'
od -A x -t x4 -j 0x737b8 -N 32 lib/arm64-v8a/libswsport.so    # 跳转表（file==vaddr）
od -A x -t x1z -j 0x9b180 -N 48 lib/arm64-v8a/libswsport.so   # salt 密文（vaddr−0x10000）
./work/venv/bin/python work/armdis.py lib/arm64-v8a/libswsport.so 0x11b8c --max 60   # index 5
./work/venv/bin/python work/armdis.py lib/arm64-v8a/libswsport.so 0x126dc --max 40   # 解码器
./work/venv/bin/python work/armdis.py lib/arm64-v8a/libswsport.so 0x13114 --max 22   # 第二构造器
./work/venv/bin/python work/armdis.py lib/arm64-v8a/libswsport.so 0x11008 --max 90   # encodeByAES
./work/venv/bin/python work/armdis.py lib/arm64-v8a/libswsport.so 0x10b60 --max 4    # __cxa_finalize 桩
./work/venv/bin/python work/emu_swsport.py lib/arm64-v8a/libswsport.so               # 全套模拟

# ---- libnetseckit ----
readelf --dyn-syms -W lib/arm64-v8a/libnetseckit-4.2.4.so | grep JNI_OnLoad
readelf --dyn-syms -W lib/arm64-v8a/libnetseckit-4.2.4.so | grep -iE 'socket|connect|send|recv|inet_'
readelf -rW lib/arm64-v8a/libnetseckit-4.2.4.so | grep -E 'dlopen|dlsym|dlclose|ptrace|signal|connect'
readelf -SW lib/arm64-v8a/libnetseckit-4.2.4.so | grep -E 'init_array|fini_array'
readelf -rW lib/arm64-v8a/libnetseckit-4.2.4.so | awk '$1>="000000000017ce30" && $1<="000000000017cf20"'
./work/venv/bin/python work/armdis.py lib/arm64-v8a/libnetseckit-4.2.4.so 0x5a29c --max 30   # JNI_OnLoad
./work/venv/bin/python work/armdis.py lib/arm64-v8a/libnetseckit-4.2.4.so 0x2862c --max 12   # RegisterNatives
./work/venv/bin/python work/armdis.py lib/arm64-v8a/libnetseckit-4.2.4.so 0x54568 --max 70   # libc.so + __system_property_get
./work/venv/bin/python work/armdis.py lib/arm64-v8a/libnetseckit-4.2.4.so 0x1059c --max 40   # vtable + signal()
./work/venv/bin/python work/armdis.py lib/arm64-v8a/libnetseckit-4.2.4.so 0x4cf1c --max 8    # signal handler 体
./work/venv/bin/python work/armdis.py lib/arm64-v8a/libnetseckit-4.2.4.so 0x10628 --max 60   # std::string ×3 + __cxa_atexit
./work/venv/bin/python work/armdis.py lib/arm64-v8a/libnetseckit-4.2.4.so 0x4d6a0 --max 12   # ptrace 桩
./work/venv/bin/python work/emu_netsec.py lib/arm64-v8a/libnetseckit-4.2.4.so              # 注册表

# ---- libapp (blutter) ----
~/agent-src/tools/blutter/blutter.py analysis/native/lib/arm64-v8a analysis/dump/blutter
grep -n 'network_outbound\|prepared_security\|get_bootstrap_config' \
    analysis/dump/blutter/asm/sportworld_flutter/hybrid/channel_runtime/net/native_network_bridge.dart
grep -n 'getInterceptor' analysis/dump/blutter/asm/sportworld_flutter/base/network/client/net_dio_factory.dart

# ---- catalog 证据 ----
./work/venv/bin/python work/patch_catalog_evidence.py --check
./work/venv/bin/python work/patch_catalog_evidence.py

# ---- 真机 ----
adb -s <serial> shell am start -n com.campusrun.secprobe/.MainActivity
adb -s <serial> logcat -v brief | grep SECPROBE
```

> blutter 的 CLI 是 `blutter.py <indir> <outdir>`，`indir` 必须**同时含** `libapp.so` 与
> `libflutter.so`（`blutter.py:238` 的原话："An apk or a directory that contains both
> libapp.so and libflutter.so"）。两个目录都满足，本文用 `analysis/native/lib/arm64-v8a`
> （与 `analysis/native/lib` 的哈希同源，省一次跨目录引用）。
> 其余 flag 只有 `--rebuild` / `--vs-sln` / `--no-analysis` / `--dart-version`，
> **没有** `--libs` / `--dart` / `--output`。

## 7. 产物索引（`analysis/native/reports/`）

| 文件 | 内容 |
| --- | --- |
| `swsport-exports.txt` | 6 个 JNI 导出、NEEDED、init_array/fini_array 节头与重定位 |
| `swsport-jumptable-disasm.txt` | 跳转表原始字节、7 个目标、`b.hi` 兜底、两段 LOAD |
| `swsport-getSecretKey-disasm.txt` | 全函数反汇编（460 行） |
| `swsport-aes-disasm.txt` | encode/decode 反汇编 + EVP 调用点 |
| `swsport-emulator.txt` | `.data` 解码结果、`getSecretKey(0..8)`、AES key/IV、`.data` 原始字节 |
| `netseckit-jni.txt` | `JNI_OnLoad` 与 0x227ac 的反汇编 |
| `netseckit-nativemethods.txt` | 14 条 `JNINativeMethod`、JNIFactory 对应、签名页、闸门 |
| `netseckit-secondary-load.txt` | PLT 桩全表（110 项，含 GOT 地址）、dlopen/dlsym/dlclose/ptrace/signal/syscall 调用点、`libc.so` + `__system_property_get` 的解码脚本、虚表 0x17ce30 与静态对象 0x3ca318 |
| `netseckit-obfuscated-strings.txt` | 79 个可疑串、单字节 XOR 搜索（0 命中）、样例解码 |
| `blutter-index.txt` | pp/objs/asm 规模、6 个关键文件、grep 命中（带地址） |
| `bridge-call-chain.txt` | 拦截器顺序、`_request` 链、`encipherEnabled` 闸门 |
| `bridge-payload-literals.txt` | Dart 侧全部 bridge 字面量与行号 |
| `netease-device-probe.txt` | 真机信封、长度矩阵、`d/h/k` 解码字节数 |
| `catalog-isnormal-analysis.txt` | 89 端点 × 白名单/明文路径判定 |
| `endpoint-catalog.before-native.json` | catalog 打补丁前的快照 |
