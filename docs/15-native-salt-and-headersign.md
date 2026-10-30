# 原生 salt 与 headerSign 输入格式

日期：2026-10-29。目标：`libswsport.so` / `libapp.so` / 易盾 SDK。
本文只回答三个问题：

1. `SportJniUtils.getSecretKey(5)` 到底返回什么，来自哪里；
2. `headerSign` 的真实输入（字段集、顺序、编码）与输出格式；
3. client 现在用 `res/values/strings.xml` 的 `&wh2016_swcampus` 会不会让网关判错。

**结论先行**

| 问题 | 结论 | 状态 |
| --- | --- | --- |
| `getSecretKey(5)` | `2slhe02lsfiwowlcixisla_sls-_slaor`（33 字符） | **confirmed** |
| 来源 | `.data` 里的编译期常量，load 时由 `.init_array` 构造函数原地解码 | **confirmed** |
| 是否资源派生 / 运行时派生 | 都不是；不读 `Resources`、不读系统属性、不读文件 | **confirmed** |
| 官方主 REST 路径的 tokenSign salt | **native salt（index 5）** | **confirmed** |
| `&wh2016_swcampus` 用在哪 | 只用于 lite/`api/v76/datacollection/verify` 路径与异常 fallback | **confirmed** |
| 网关是否校验 tokenSign、是否同时接受两个 salt | 静态不可判 | **unknown** |
| 当前登录阻塞是否由 salt 引起 | 不是（动态已推进到 10003 GeeTest） | 动态证据 |

一句话：**client 的 header 集合和官方主路径一致，唯一差异是 tokenSign 的 salt；
登录请求（token 为空）不受影响，登录之后的鉴权请求建议切成 native salt。**

## 1. JNI 注册与实现

`libswsport.so` 没有 `RegisterNatives`，五个 JNI 函数都是**静态导出**，符号名即
`Java_<包名>_<类名>_<方法名>`。`com.zjwh.sw.sport.SportJniUtils` 的声明：

```java
public static native String getSecretKey(int i);   // analysis/jadx-business/.../sw/sport/SportJniUtils.java:15
```

动态符号表（命令在文末）：

```text
0x0001198c  1116 FUNC  Java_com_zjwh_sw_sport_SportJniUtils_getSecretKey
0x00011de8  1216 FUNC  Java_com_zjwh_sw_sport_SportJniUtils_getBluetoothInfo   (下一个函数)
```

所以 `getSecretKey` 的范围是 vaddr `0x1198c`–`0x11de8`（`lib/arm64-v8a/libswsport.so`）。
调用约定是 `(JNIEnv*, jclass, jint index)`，`w2` 就是 index。

函数开头是一个越界检查 + 跳转表：

```text
0x119bc  cmp  w2, 6
0x119c0  b.hi 0x11b60          ; index > 6 -> 返回空串
0x119d0  adrp x9, 0x73000
0x119dc  ldrsw x8, [x9, x8, lsl 2]   ; 表基址 0x737b8
0x119e0  add  x8, x8, x9
0x119e4  br   x8
```

跳转表在 vaddr `0x737b8`，7 个 int32 小端偏移（相对 `0x737b8`）：

```text
-400848 -400440 -400484 -400452 -400640 -400428 -400104
```

换算后：

| index | 目标 | 追加的 `.data` 块 | 返回值 |
| --- | --- | --- | --- |
| 0 | 0x119e8 | +0x30 | `06cd0220-2b46-482d-9d51-58bab113d9cb` |
| 1 | 0x11b80 | +0x60 | `756KKPKRT78jhgJ` |
| 2 | 0x11b54 | +0x70 | `SWCampus2019Run_` |
| 3 | 0x11b74 | +0x10 | `2019630bluetooth` |
| 4 | 0x11ab8 | +0x90 | 228 字符十六进制串（见 §2.2） |
| **5** | **0x11b8c** | **+0x180** | **`2slhe02lsfiwowlcixisla_sls-_slaor`** |
| 6 | 0x11cd0 | +0x1b0 | `pKXu#PHLOzx78x#%A55O4dzdhzBCqw7h` |
| >6 | 0x11b60 | 0x737d4（空串） | `""` |

index 5 的代码路径（0x11b8c）只有一条追加：

```text
0x11b8c  adrp x20, 0xab000
0x11b90  add  x20, x20, 0x180
0x11b94  mov  x0, x20
0x11b98  bl   strlen
0x11b9c  mov  x2, x0
0x11ba0  add  x0, sp, 8        ; 空 std::string
0x11ba4  mov  x1, x20
0x11ba8  bl   0x4b634          ; std::string::append(char*, size_t)
0x11bac  ...                    ; NewStringUTF(env, str)
```

汇编里大量 `ldr w8, [x23, 0x848]` / `[x24, 0x84c]` 是不透明谓词，读的是 `.bss`
（vaddr `0xbf848` / `0xbf84c`，加载时全 0），只影响永假分支，不参与取值。

Java 侧调用点（全部来自 `analysis/jadx-business`）：

| 位置 | index |
| --- | --- |
| `core/o00O00O.java:24,110` | 5（tokenSign 主实现） |
| `core/HttpUtil.java:getHeaderMap` → `o00O00O.OooO0oO` | 5（主 REST 头） |
| `hybrid/.../NativeNetworkGatewaySign.java:34` | 5 |
| `hybrid/.../NativeNetworkCommonHeaders.java:57` | 5 |
| `net/OooO0OO.java:59` | 不用 native，直接 `R.string.md5_sign_salt` |
| `core/sport/OooOOO.java:96`、`OooOOO0.java:95` | 2（AES 日志/上传） |
| `core/Utils.java:253` | 5（`https://run.gxapp.iydsj.com` 拼接后 AES） |
| `core/Utils.java:682-683` | 6（预热调用，丢弃返回值） |

## 2. salt 来源：编译期常量，load 时解码

### 2.1 `.data` 是混淆过的

`libswsport.so` 的 `.data`：vaddr `0xab000`，文件偏移 `0x9b000`（file = vaddr - 0x1000）。
salt 块在 vaddr `0xab180` / file `0x9b180`，33 字节 + 1 字节 NUL：

```console
$ od -A x -t x1z -j 0x9b180 -N 34 lib/arm64-v8a/libswsport.so
09b180 d2 13 14 18 1d d0 d2 14 13 1e 19 0f 17 0f 14 23
09b190 19 08 19 13 14 21 27 13 14 13 d5 27 13 14 21 17
09b1a0 12 00
```

原始字节不是可打印串，必须解码后才可用。**解码发生在库加载阶段**，不是
`getSecretKey` 里：`.init_array`（vaddr `0xa5ec8`）的前两项是绝对地址重定位，
指向两个带混淆名字的导出函数：

```console
$ readelf -rW lib/arm64-v8a/libswsport.so | grep -E "0a5ec8|0a5ed0"
00000000000a5ec8  000000ff00000101 R_AARCH64_ABS64  00000000000126dc .cd5765693121233981723 + 0
00000000000a5ed0  0000012400000101 R_AARCH64_ABS64  0000000000013114 .cd14542015180467461159 + 0
```

即 `init_array[0] = 0x126dc`、`init_array[1] = 0x13114`。前者原地重写整个 `.data`
（字符串逐块做 `((b+A)&M) | ((K-b)&~M)` 形式的位选择，块间常量不同）。这就是符号名
看起来像".cd…"的原因：混淆器把函数名换成了随机串，但保留了导出，好让链接器能把它
放进初始化数组。

### 2.2 模拟初始化后读回

用 Unicorn 映射 PT_LOAD、应用 `R_AARCH64_RELATIVE` 重定位、执行
`0x126dc` → `0x13114`（493 + 156 条指令）即可读回明文。核心代码：

```python
import struct
from unicorn import *
from unicorn.arm64_const import *

img = open('analysis/libs/arm64-v8a/libswsport.so','rb').read()
phoff = struct.unpack_from('<Q', img, 0x20)[0]
phes  = struct.unpack_from('<H', img, 0x36)[0]
phn   = struct.unpack_from('<H', img, 0x38)[0]
shoff = struct.unpack_from('<Q', img, 0x28)[0]
shes  = struct.unpack_from('<H', img, 0x3a)[0]
shn   = struct.unpack_from('<H', img, 0x3c)[0]

segs, relas = [], []
for i in range(phn):
    t, fl, off, va, _, fs, ms, _ = struct.unpack_from('<IIQQQQQQ', img, phoff+i*phes)
    if t == 1:
        segs.append((va, off, fs, ms, fl))
for i in range(shn):
    _, typ, _, _, off, size, _, _, _, _ = struct.unpack_from('<IIQQQQIIQQ', img, shoff+i*shes)
    if typ == 4:
        for j in range(size//24):
            r_off, r_info, r_add = struct.unpack_from('<QQq', img, off+j*24)
            if (r_info & 0xffffffff) == 1027:
                relas.append((r_off, r_add))

mu = Uc(UC_ARCH_ARM64, UC_MODE_ARM)
for va, off, fs, ms, fl in segs:
    base = va & ~0xfff
    mu.mem_map(base, ((va+ms)-base+0xfff) & ~0xfff,
               UC_PROT_READ | (UC_PROT_WRITE if fl & 2 else 0) | (UC_PROT_EXEC if fl & 4 else 0))
    mu.mem_write(va, img[off:off+fs])
for r_off, r_add in relas:
    mu.mem_write(r_off, struct.pack('<Q', r_add & 0xffffffffffffffff))
mu.mem_map(0x7fff00000000, 0x100000)
mu.reg_write(UC_ARM64_REG_SP, 0x7fff00080000)

for fn in (0x126dc, 0x13114):                 # 两个构造函数，顺序同 init_array
    mu.reg_write(UC_ARM64_REG_LR, 0x1111000000000000)
    mu.emu_start(fn, 0x1111000000000000)

print(bytes(mu.mem_read(0xab180, 33)))        # b'2slhe02lsfiwowlcixisla_sls-_slaor'
```

结果（`getSecretKey(0..8)`，用同一份内存直接走 `0x1198c`、把 `NewStringUTF`
换成桩函数抓 `x1` 得到）：

```text
0  06cd0220-2b46-482d-9d51-58bab113d9cb
1  756KKPKRT78jhgJ
2  SWCampus2019Run_
3  2019630bluetooth
4  725BF893F04369C0B7601752025194DB0153DC846346E5267ECB327AA4002EC566ADA67C26F6DB28A2A4EC57867038DEE3678D8BC0878DCC94505DF38DB4B38B5B7EC8F44FD03E29FDD665CEE2735A30D90BB478B1E4C35B10838DAD5A003555A06CC98139F378A05ADFBC7EFBB1D4B2E6EC
5  2slhe02lsfiwowlcixisla_sls-_slaor
6  pKXu#PHLOzx78x#%A55O4dzdhzBCqw7h
7  (空)
8  (空)
```

### 2.3 32 位 ABI 交叉验证

APK 里还有 `lib/armeabi-v7a/libswsport.so`（不同构建、不同混淆常量）。它的 `.data`
vaddr `0x58000` / file `0x57000`，同一位置是 vaddr `0x58180`（file `0x57180`），
34 字节（含 NUL）：

```text
0ecdece8e3100eeccde2e7d1e9d1ecdde7d8e7cdecdfb9cdeccd2bb9cdecdfe9ce00
```

该构建的解码函数在 `0x9f34`（`init_array` vaddr `0x564e0` → `0x9f35`、`0xa609`），
对这块用的变换直接写在 0xa262–0xa284：

```text
rsb.w r3, r1, 0x2c      ; 0x2c - b
adds  r1, 0x53          ; b + 0x53
and   r3, r3, 0x73
and   r1, r1, 0x8c
orrs  r1, r3
eor   r1, 0x20
```

即 `out = (((b + 0x53) & 0x8c) | ((0x2c - b) & 0x73)) ^ 0x20`。代入后逐字节得到
**与 arm64 完全相同的 33 字符**：

```text
arm32 dec: b'2slhe02lsfiwowlcixisla_sls-_slaor\x00'
MATCH: True
```

两套 ABI 用了不同的密文和不同的变换常量，却解出同一明文——这是"值不是巧合"的
强证据。

### 2.4 为什么不是资源派生，也不是运行时派生

- `getSecretKey` 只做 `strlen` + `std::string::append` + `NewStringUTF`，没有任何
  JNI 回调（`FindClass` / `GetStaticFieldID` / `CallObjectMethod`）或文件、属性读取；
- 两个构造函数只读写 `.data`，输入是链接期常量；
- salt 的值在 `.so` 里已有对应密文，且 arm32/arm64 两份构建解出一致；
- 官方 `NativeNetworkGatewaySign.salt()` 只在 native 调用**抛异常**时才回退到
  `R.string.md5_sign_salt`——正常路径用的是 native 值。

结论：**salt 是编译期常量**（随 `.so` 版本走），不是从 `strings.xml` 派生，也不是
按设备/账号/时间派生。换 APK 版本时值可能变，需要重新跑一次本文的解码。

## 3. 官方客户端里两个 salt 的分工

同一个 `run.gxapp.iydsj.com` 网关上，官方 7.3.93 同时存在两条头构造路径：

**A. 主 REST 路径（Retrofit/OkHttp，登录、老师、跑步等）**

`net/OooO0o.java` 的拦截器顺序：

```text
OooO0O0 (超时)  ->  OooOOOO  ->  OooO0OO (公共头)  ->  CommonEncryptionInterceptor (headerSign/body)
```

`OooO0OO.intercept` 判断 `liteHeaders`：

- `liteHeaders == false`（**除 verify 外的所有 URL**）→ `HttpUtil.getHeaderMap(ctx)`；
- `liteHeaders == true`（只有 `api/v76/datacollection/verify`）→ `OooO00o()` 的 12 头 map。

`HttpUtil.getHeaderMap` 里：

```java
strOooO0oO = o00O00O.OooO0oO(arrayMap);   // = OooO0oo(map, SportJniUtils.getSecretKey(5))
```

**所以主路径的 tokenSign 用的是 native salt。**

**B. lite / verify 路径**：`net/OooO0OO.OooO00o()` 第 59 行直接用
`R.string.md5_sign_salt`（`&wh2016_swcampus`）。Flutter 侧的
`NativeNetworkFlutterParamHeaders.verifyLiteHeaders()` 同样用资源 salt。
Flutter 全量头（`fullCommonParamHeaders` → `HttpUtil.getHeaderMap`）和
`NativeNetworkCommonHeaders.build()` 则回到 native salt。

**C. 异常 fallback**：`NativeNetworkGatewaySign.salt()` / `NativeNetworkCommonHeaders`
在 `getSecretKey(5)` 抛异常时才读 `R.string.md5_sign_salt`。

### 对 client 的判定

client 的 `SecureHeadersInterceptor` 发的 23 个字段与官方主路径
（`HttpUtil.getHeaderMap` + Accept/Content-Type/appVersion）**逐一对得上**，
HashMap 容量也一样（23 个 key，默认容量 16 在插入第 13 个时扩到 32，阈值 24），
所以 `headerSign` 的 JSON key 顺序也应当一致。真正的差异只有 `tokenSign`：

| 场景 | 官方 | client 现状 | 影响 |
| --- | --- | --- | --- |
| 登录（token 空） | tokenSign = `""` | tokenSign = `""` | 无影响，salt 不参与 |
| 登录后鉴权请求 | native salt | `&wh2016_swcampus` | tokenSign 不同；若网关校验则判错 |
| verify 类 lite 接口 | `&wh2016_swcampus` | `&wh2016_swcampus` | 一致 |

结论：**`&wh2016_swcampus` 对 verify/明文接口是对的，对登录后的主接口是错的（静态
确定）**。动态侧补入非空 `uuid` 后错误码从 11307 推进到 10003（GeeTest），说明登录
body 已被成功解密、`headerSign` 被接受（见
`analysis/findings/2026-10-29-login-probe.md`）；salt 不是本轮登录阻塞，它只在拿到
token 之后才会显形。

## 4. headerSign 的真实输入

### 4.1 OkHttp / Retrofit 路径

`net/CommonEncryptionInterceptor.intercept`：

```java
Request request = chain.request();                       // 已经带 OooO0OO 加的公共头
OooO00o policy = OooO00o.OooO0o0.OooO00o(request);       // 读 @ApiCrypto，否则按 URL 兜底
HashMap map = new HashMap();
for (Pair pair : request.headers()) map.put(pair.getFirst(), pair.getSecond());
String json = new Gson().toJson(map);                    // 注意：HashMap，不是 LinkedHashMap
String sign = policy.OooO0OO() ? OooO0oO(json)
                               : StringsKt__StringsKt.o0000OO(json).toString();
request = ... .addHeader("headerSign", sign).build();
```

要点：

1. **输入是 JSON 文本本身**，不是 `k=v&` 拼接；`k=v&…+salt` 是 tokenSign 的算法。
2. 字段集 = 此刻请求上的**全部** header：Accept、Content-Type、appVersion、osType、
   DeviceId、osVersion、deviceName、IMEI、logicPixel、physicPixel、androidId、
   blMac、wifiMac、cpuModel、isRoot、appUpdateTime、appInstallTime、nonce、
   timeStamp、CustomDeviceId、uid、token、tokenSign，外加 Retrofit 的
   `@Header("Authorization")`（登录接口有）。
3. **不包含** `headerSign` 自己（还没加），也不包含 OkHttp 网络层后加的
   Host / Content-Length / Accept-Encoding / Connection。
4. 顺序 = `java.util.HashMap` 的桶遍历顺序（`(n-1) & (h ^ (h>>>16))`，容量按
   0.75 负载因子扩容），与代码里 put 的先后无关。同 key 重复只保留最后一个值。
5. `new Gson()` 默认 HTML 转义：`< > & = '` 会被写成 `\u003c \u003e \u0026
   \u003d \u0027`；默认不输出 null。
6. `StringsKt__StringsKt.o0000OO` 是 Kotlin stdlib 被 R8 改名后的方法（签名
   `CharSequence -> CharSequence`，调用点紧接 `.toString()`），行为与 `trim()`
   一致；作用在 Gson 输出上，而 Gson 不产生首尾空白，所以实际是 no-op。
7. `policy.OooO0OO()` 由 `@ApiCrypto.encryptHeaderSign()` 或 URL 兜底决定；未注解、
   且不在 `NORMAL_URL` 里时恒为 `true`。

输入形状（值仅示意，不含真实 token）：

```json
{"Accept":"application/json","Content-Type":"application/json","appVersion":"7.3.93","osType":"0","DeviceId":"<32hex>","osVersion":"<ver>","deviceName":"<model>","IMEI":"","logicPixel":"<w>x<h>","physicPixel":"<w>x<h>","androidId":"","blMac":"","wifiMac":"","cpuModel":"<cpu>","isRoot":"0","appUpdateTime":"<ms>","appInstallTime":"<ms>","nonce":"<uuid>","timeStamp":"<ms>","CustomDeviceId":"","uid":"<uid>","token":"<token>","tokenSign":"<md5hex>","Authorization":"Basic <base64>"}
```

### 4.2 Flutter / hybrid 路径

`NativeNetworkRequestSecurityComposer.compose`：

1. `LinkedHashMap` 按 Flutter 传来的 headerEntries 顺序放入；
2. 追加 `NativeNetworkFlutterParamHeaders.build(url)`（顺序：Accept、Content-Type、
   appVersion、osType、DeviceId、osVersion、deviceName、IMEI、logicPixel、
   physicPixel、androidId、blMac、wifiMac、cpuModel、isRoot、appUpdateTime、
   appInstallTime、nonce、timeStamp、CustomDeviceId、uid、token、tokenSign）；
3. POST 且有 body 时再 `put("Content-Length", len)`；
4. 把当前 entries 快照成 `List<{key,value}>` → `headerSignFromOrderedEntries` 重建
   `LinkedHashMap` → `gson.toJson` → 加密；
5. **签名后** 从最终请求里 `remove("Content-Length")`。

所以 hybrid 路径是**插入顺序**、且签了 `Content-Length` 但请求里不发送它。两条路径
的 JSON 字段集和顺序都不同，不能混用。

### 4.3 输出格式

`SecruityInfo.encryptStringToServer(json, 0)` 的内部顺序（`analysis/jadx-netease`）：

```text
plain JSON --Base64.encode(..., 0)--> text --JNIFactory.w3270a03dafee4a0a--> envelope --trim()--> headerSign
```

`headerSign` 是易盾白盒的**信封 JSON**，真机实测形状（docs/13）：

```json
{"d":"<密文>","h":"<32 hex>","k":"<key wrap>","p":"101","t":"0"}
```

- `d` 同一明文两次相同（确定性），`k` 每次不同（key wrap 带随机数），所以
  **headerSign 不能做固定期望值断言**，只能看服务端是否接受；
- 输入是 Base64 文本，不是原始 JSON 字节；`t=0` 对应 `encryptStringToServer` 的
  0 号通道（响应解密用同一通道）；
- 信封由 `libnetseckit-4.2.4.so` 生成（Java 层没有拼 JSON 的代码）。

## 5. 证据强度

| 结论 | 强度 | 依据 |
| --- | --- | --- |
| `getSecretKey(5)` 的值 | confirmed | arm64 全函数模拟 + arm32 独立解码，两者逐字节一致 |
| 值来自编译期常量、非资源/运行时派生 | confirmed | 反汇编无 JNI/文件/属性访问；构造函数只写 `.data` |
| `getSecretKey` 是静态导出、无 RegisterNatives | confirmed | `.dynsym` 有 `Java_..._getSecretKey`，无 `RegisterNatives` 调用 |
| 官方主路径用 native salt | confirmed | `HttpUtil.getHeaderMap` → `o00O00O.OooO0oO` → index 5 |
| `&wh2016_swcampus` 仅 lite/verify + fallback | confirmed | 三处调用点均为 verify URL 分支或 catch 分支 |
| headerSign 输入 = Gson(header map) | confirmed | 两套实现都直接 `gson.toJson(map)`，无自定义序列化器 |
| 网关是否校验 tokenSign / 接受双 salt | **unknown** | 无服务端代码，静态不可判 |
| `&wh2016_swcampus` 在登录后是否被判错 | **likely 会**（若校验） | 与官方主路径不一致；未做带 token 的实测 |

## 6. 非 root 动态验证方案（≤15 分钟）

### E1（约 5 分钟）直接读回 salt —— 判定 "静态结论是否等于运行时"

不 root、不 Frida。做一个最小 APK：

1. 把 `lib/arm64-v8a/{libswsport.so,libcrypto.so,libssl.so,libstdc++.so}` 放进
   `src/main/jniLibs/arm64-v8a/`（后三个从官方 APK 同目录取）；
2. 声明与官方同名的类并调用：

```java
package com.zjwh.sw.sport;
public abstract class SportJniUtils {
    static { System.loadLibrary("swsport"); }
    public static native String getSecretKey(int i);
}
// MainActivity:
for (int i = 0; i <= 8; i++) Log.i("SALTPROBE", i + "=" + SportJniUtils.getSecretKey(i));
```

3. `adb install` → `adb logcat -s SALTPROBE`。

**判据**：`5=2slhe02lsfiwowlcixisla_sls-_slaor` → 静态结论 confirmed。
若不同（例如带乱码/空串），说明运行时还有一层未发现的处理，把 logcat 原文记下来，
再回到 `.init_array` 查是否被 packer 改写。

### E2（约 5 分钟）tokenSign 双盐对照 —— 判定网关是否校验 salt

前提：已有登录态（真实账号，token 不落盘、不进日志）。对同一个鉴权 GET：

1. 用 native salt 算 tokenSign 发一次；
2. 用 `&wh2016_swcampus` 算 tokenSign 发一次（其余 header 完全相同）。

**判据**：

- 只有 native 通过 → 网关按主路径 salt 校验，client 必须切 native；
- 两者都通过 → 网关在迁移期双 salt 兼容，client 可暂不切；
- 两者都失败 → tokenSign 不是判据，问题在 token/设备/风控，转向别的方向。

### E3（约 5 分钟）headerSign 字段集敏感性

保持 `headerSign` 的输入与 client 的 23 头一致，只把 map 换成官方 lite 的 12 头
（`hash` / `lite` / `noauth` 三种 `signMode` 已由动态 worker 验证过对结果无影响），
观察业务码是否变化。

**判据**：业务码变化 → 服务端对字段集敏感，必须逐字段对齐；不变 → 只校验
密文有效性，字段集不敏感，可保持现状。

## 7. 复现命令

```bash
cd /home/shizuku/Repo/sports-world-campus-analysis

# 符号与段
readelf --dyn-syms -W analysis/libs/arm64-v8a/libswsport.so | grep getSecretKey
readelf -SW analysis/libs/arm64-v8a/libswsport.so | grep -E "\.data|init_array"

# 跳转表（7 个 int32）
od -A x -t d4 -j 0x737b8 -N 28 analysis/libs/arm64-v8a/libswsport.so

# salt 密文
od -A x -t x1z -j 0x9b180 -N 34 analysis/libs/arm64-v8a/libswsport.so

# 构造函数指针
readelf -rW analysis/libs/arm64-v8a/libswsport.so | grep -E "0a5ec8|0a5ed0"

# 反汇编 index 5 分支
r2 -q -a arm -b 64 -c 's 0x1198c; pd 280' analysis/libs/arm64-v8a/libswsport.so
r2 -q -a arm -b 64 -c 's 0x11b8c; pd 8'   analysis/libs/arm64-v8a/libswsport.so

# arm32 交叉验证
unzip -o apk/base.apk lib/armeabi-v7a/libswsport.so -d /tmp/arm32
od -A x -t x1z -j 0x57180 -N 34 /tmp/arm32/lib/armeabi-v7a/libswsport.so
r2 -q -a arm -b 16 -c 's 0x9f34; pd 700' /tmp/arm32/lib/armeabi-v7a/libswsport.so | sed -n '250,300p'
```

模拟脚本见 §2.2；解码只在 `lib/arm64-v8a` 上跑过一次，arm32 用 §2.3 的公式手算
校验。

## 8. 未决

- 网关对 `tokenSign` 的具体校验方式（是否存在、是否双 salt 兼容）——需要 E2；
- `headerSign` 解密后服务端是逐字段比对还是只验密文——需要 E3；
- `libapp.so`（Flutter AOT）里是否还有第三条签名路径——本轮未展开，现有 Java 层
  证据已能解释登录/跑步链路。
