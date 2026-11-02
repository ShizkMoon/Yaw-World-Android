# 官方点过滤规则 — `libswsport.so` `isValidPoint` 逆向规格

- 日期：2026-11-02
- 范围：只读调查。目标是**官方客户端接受哪些定位点进入轨迹**的判定规则，以及距离/速度门限。
- 工具：`readelf`、`r2 -a arm -b 64`（arm64）、`r2 -a arm -b 32`（armv7）、jadx 产物、`python3 -I`（字面量池/写指令扫描）。
- 结论可信度标注：**(confirmed)** = 工具输出直接可见；**(derived)** = 由指令语义推导但未动态验证；**(unverified)** = 没拿到证据。

---

## 0. TL;DR

1. `libswsport.so` 找到了，**stripped**，但 `isValidPoint` 是**导出的 JNI 符号**，能精确定位并完整反汇编，**没有被加固/加密挡住**。
2. `isValidPoint` 不是「硬门限」，而是**打分**：四个维度加分，总分**严格 > 65** 才通过；另有两个硬性条件（必须 GPS、必须不是与上一点完全同坐标）。分值上限是 **100**（30+30+30+10）。
3. **距离/速度没有 native 实现**。`libswsport.so` 只导出 5 个 JNI 函数（AES/MD5/蓝牙/密钥/`isValidPoint`），其他 `.so` 也没有相关导出。距离由 Java 调 `AMapUtils.calculateLineDistance`（球面，R=6 371 000 m），速度由 Java 用「距离 / 距上一点被接受的时间」算；官方**没有**任何「单跳 > N 米丢弃」的规则，只有一个 **2.0 m/s** 的「这一跳不计入里程」分支。
4. 我们 `TrackMath` 的 150 m / 100 m / 0.5 m / 拒 mock 四条规则，在官方里对应的东西分别**不存在 / 是加权档位 / 是精确相等 / 是放行**。逐条差异见 §7。

---

## 1. `.so` 识别

| 项 | 值 | 依据 |
| --- | --- | --- |
| arm64 路径 | `analysis/native/lib/arm64-v8a/libswsport.so` | `ls -l` |
| arm64 大小 / sha256 | 637 568 B / `f85fd2e9…6db3b0` | `sha256sum` |
| 与 `analysis/libs/arm64-v8a/`、`analysis/apktool/lib/arm64-v8a/` | 字节相同（此前已比过） | 前次会话 |
| armv7 路径 | `analysis/apktool/lib/armeabi-v7a/libswsport.so`，358 524 B，sha256 `047a12a6…1aaded1` | `sha256sum` |
| armv5 路径 | `analysis/apktool/lib/armeabi/libswsport.so`，362 612 B，sha256 `f2d1a1f1…6f274` | `sha256sum` |
| 架构 | ELF64 AArch64 / ELF32 ARM | `readelf -h` |
| stripped | **是**：`nm` 无符号，无 `.symtab`/`.strtab`；只剩 `.dynsym` | `nm` 报 `no symbols` |
| 构建 ID | `bd9bcad715f7cbf54685ffbed7ec1bc4e9f6befa` | `readelf -n` |
| 编译器注释 | `GCC: (GNU) 4.9.x 20150123 (prerelease)` + `clang version 6.0.0 (tags/RELEASE_600/final)` | `readelf -p .comment` |
| 段 | `.text` `0x10b20..0x737a8`；`.rodata` `0x737b0..0x76f58`；`.bss` `0xab350..0xbf850`（NOBITS） | `r2 iS` |
| 链接 | `BIND_NOW` + `GNU_RELRO`，NEEDED `libcrypto/libssl/liblog/libm/libstdc++/libdl/libc` | `analysis/native/reports/swsport-exports.txt` |
| 导出 JNI | 只有 5 个：`encodeByAES@0x11008`、`md5@0x122a8`、`getBluetoothInfo@0x11de8`、`decodeByAES@0x11340`、**`isValidPoint@0x10e84`（388 B）**、`getSecretKey@0x1198c` | 同上 |
| 动态注册 | **无**，没有 `RegisterNatives` 导入；`.init_array` 72 B 全零 | 同上 |

> 注意：导出表里确实有 6 行（`encodeByAES`/`md5`/`getBluetoothInfo`/`decodeByAES`/`isValidPoint`/`getSecretKey`）；上面「5 个」指业务相关 5 个 + `isValidPoint`。

**相关 so 扫描**：`readelf --dyn-syms` 扫 `analysis/native/lib/arm64-v8a/*.so` 中名字含 `distance|speed|gps|sport` 的导出，只有 `libAMapSDK_NAVI_v10_0_700.so`（高德导航 SDK 的 `nativeSetGpsInfo` 等）和播放器类。**没有任何 .so 导出距离累加/速度计算函数**（confirmed）。所以 §6 的「距离/速度」实现只可能在 Dex 里。

**是否卡住**：没有。stripped 不影响导出符号；不透明谓词已用常量折叠还原（§4）。

---

## 2. JNI 签名与实参映射

Java 声明（`analysis/jadx-business/sources/com/zjwh/sw/sport/SportJniUtils.java:17`）：

```java
public static native boolean isValidPoint(int i, float f, int i2, float f2, boolean z, boolean z2);
```

调用点（`.../mvi/sport/model/RunStartViewModel.java:227-231`）：

```java
if (this.runAreaId != -1) {
    zIsValidPoint = SportJniUtils.isValidPoint(bdGpsStatus, bdSpeed, count, radius, isGPSLocation, isEquals(sWLatLng))
                    && isGPSLocation;
} else {
    zIsValidPoint = SportJniUtils.isValidPoint(bdGpsStatus, bdSpeed, count, radius, isGPSLocation, isEquals(sWLatLng));
}
```

实参来源（`p024o00Ooooo/o000O0Oo.java:80`，`AMapLocationListener`）：

```java
this$0.OooO0O0.OooO0OO(new o000O00O(
    aMapLocation.getSatellites(),            // count
    aMapLocation.getLatitude(), aMapLocation.getLongitude(),
    o00O0O.OooO00o(aMapLocation.getTime()),
    aMapLocation.getLocationType(),          // locType
    aMapLocation.getAccuracy(),              // radius (水平精度，米)
    aMapLocation.getLocationType() == 1,     // isGPSLocation
    aMapLocation.getAltitude(),
    aMapLocation.getBearing(),
    aMapLocation.getGpsAccuracyStatus(),     // bdGpsStatus
    aMapLocation.getSpeed(),                 // bdSpeed (m/s)
    ...));
```

**寄存器映射（静态 JNI）**：`x0=JNIEnv*`、`x1=jclass`，Java 第 1 个参数从 `w2` 开始。因此：

| 寄存器 | 参数 | 来源 |
| --- | --- | --- |
| `w2` | `bdGpsStatus` | `AMapLocation.getGpsAccuracyStatus()` |
| `s0` | `bdSpeed` | `AMapLocation.getSpeed()`（`android.location.Location` 语义，**m/s**） |
| `w3` | `count` | `AMapLocation.getSatellites()`（卫星数） |
| `s1` | `radius` | `AMapLocation.getAccuracy()`（米） |
| `w4` | `isGPSLocation` | `getLocationType() == 1` |
| `w5` | `isEquals` | 与 `mLastLatLng` 的 `gLat`/`gLon` **双 double 精确相等** |

证据：`w3` 的分档边界是 3/5/8/15（卫星数的典型语义）、`w2` 与 AMap 常量 `GPS_ACCURACY_GOOD=1 / GPS_ACCURACY_BAD=0 / GPS_ACCURACY_UNKNOWN=-1` 对得上、`s0`/`s1` 的浮点比较分别是 0 与 10/50/100。`isEquals` 实现见 `RunStartViewModel.java:281-295`（`OooO0OO()`=gLat、`OooO0Oo()`=gLon，`SWLatLng.java:25/29`）。

### 2.1 对旧文档的更正（重要）

- `analysis/findings/2026-10-30-run-session.md` §4.1 称「按调用点对应：`w0=bdGpsStatus`、`w1=count`、`w2=isGPSLocation`…」，**错误**。静态 JNI 一定有 `JNIEnv*`/`jclass` 两个前导参数，`w0`/`x1` 属于 JVM。
- 同一节称 `count` 是「连续定位回调序号」，**错误**。它是 `AMapLocation.getSatellites()`。
- `client/README.md:326` 与 `analysis/findings/2026-10-30-checkpoint-radius-25m.md:233` 称「`isValidPoint` 的定位精度阈值 ≤ 50 m」，**错误**。50 只是精度档位的分界（`10≤r<50` 得 20 分），不存在 50 m 硬门限。

---

## 3. `isValidPoint` 反汇编（arm64，`0x10e84..0x11004`）

命令：`r2 -q -e scr.color=0 -a arm -b 64 -c 's 0x10e84; pd 100' analysis/native/lib/arm64-v8a/libswsport.so`

```asm
0x10e84  cmp  w3, 3            ; count < 3
0x10e88  b.ge 0x10ea0
0x10e8c  mov  w8, wzr          ; countTier = 0
0x10e90  cmp  w2, 1
0x10e94  b.ne 0x10eb4
0x10e98  mov  w9, 0x1e         ; gpsTier = 30   (w2 == 1)
0x10e9c  b    0x10f10

0x10ea0  cmp  w3, 5            ; 3 <= count < 5
0x10ea4  b.ge 0x10ee8
0x10ea8  mov  w8, 5            ; countTier = 5
0x10eac  cmp  w2, 1
0x10eb0  b.eq 0x10e98

0x10eb4  adrp x9, 0xbf000      ; ---- 不透明谓词 1 ----
0x10eb8  ldr  w9, [x9, 0x84c]  ; w9 = DAT_001bf84c
0x10ebc  add  w9, w9, 0x31
0x10ec0  cmp  w9, 0x1e
0x10ec4  b.lt 0x10f00         ; 真路径
0x10ec8  ...                   ; (不可达) 另一次谓词 + 死循环 0x10ee4

0x10ee8  cmp  w3, 8            ; 5 <= count < 8
0x10eec  b.ge 0x10f74
0x10ef0  mov  w8, 0xf          ; countTier = 15
0x10ef4  cmp  w2, 1
0x10ef8  b.eq 0x10e98
0x10efc  b    0x10eb4

0x10f00  cmp  w2, 2
0x10f04  mov  w9, 0xf          ; 15
0x10f08  mov  w10, 0x14        ; 20
0x10f0c  csel w9, w10, w9, eq  ; gpsTier = (w2 == 2) ? 20 : 15

0x10f10  fmov s2, 10.0
0x10f14  fcmp s1, s2           ; radius < 10 ?
0x10f18  b.pl 0x10f24
0x10f1c  mov  w10, 0x1e        ; radiusTier = 30
0x10f20  b    0x10fcc

0x10f24  adrp x11, 0xbf000     ; ---- 不透明谓词 2 ----
0x10f2c  ldr  w10, [x10, 0x84c]; w10 = DAT_001bf84c
0x10f30  ldr  w11, [x11, 0x848]; w11 = DAT_001bf848
0x10f38  mul  w12, w10, w10
0x10f3c  madd w13, w11, w11, 1
0x10f40  sub  w14, w13, w12
0x10f44  cmp  w14, 0
0x10f48  b.gt 0x10f5c         ; 真路径

0x10f5c  adrp x13, 0x73000
0x10f60  ldr  s2, [x13, 0x7b0] ; s2 = 50.0f（`.rodata` 0x737b0）
0x10f64  fcmp s1, s2           ; radius < 50 ?
0x10f68  b.pl 0x10f90
0x10f6c  mov  w10, 0x14        ; radiusTier = 20
0x10f70  b    0x10fcc

0x10f74  cmp  w3, 0xf          ; 8 <= count < 15
0x10f78  mov  w8, 0x1e         ; 30
0x10f7c  mov  w9, 0x19         ; 25
0x10f80  csel w8, w9, w8, lt   ; countTier = (count < 15) ? 25 : 30
0x10f84  cmp  w2, 1
0x10f88  b.eq 0x10e98
0x10f8c  b    0x10eb4

0x10f90  sub  w12, w12, 1      ; ---- 不透明谓词 3 ----
0x10f94  add  w11, w11, 2
0x10f98  mul  w10, w12, w10
0x10f9c  mul  w11, w11, w11
0x10fa0  cmp  w10, 0xb
0x10fa4  cset w10, lt
0x10fa8  cmp  w11, 0
0x10fac  cset w11, gt
0x10fb0  orr  w10, w11, w10
0x10fb4  cbz  w10, 0x10fb4    ; 死循环（不可达）
0x10fb8  adrp x10, 0x73000
0x10fbc  ldr  s2, [x10, 0x7b4] ; s2 = 100.0f（`.rodata` 0x737b4）
0x10fc0  mov  w10, 0xa
0x10fc4  fcmp s1, s2           ; radius < 100 ?
0x10fc8  csel w10, w10, wzr, mi ; radiusTier = (r < 100) ? 10 : 0

0x10fcc  fcmp s0, 0.0
0x10fd0  mov  w11, 0xa
0x10fd4  csel w11, w11, wzr, gt ; speedTier = (speed > 0) ? 10 : 0
0x10fd8  add  w8, w11, w8       ; score = speedTier + countTier
0x10fdc  add  w8, w8, w9        ;       + gpsTier
0x10fe0  add  w8, w8, w10       ;       + radiusTier
0x10fe4  cmp  w8, 0x41          ; score > 65 ?
0x10fe8  cset w8, hi
0x10fec  tst  w4, 0xff          ; isGPSLocation != 0
0x10ff0  cset w9, ne
0x10ff4  tst  w5, 0xff          ; isEquals == 0
0x10ff8  and  w8, w9, w8
0x10ffc  cset w9, eq
0x11000  and  w0, w9, w8
0x11004  ret
```

字面量池核对（`r2 -c 's 0x737b0; pxw 8'`）：`0x42480000 0x42c80000` = `50.0f, 100.0f`（confirmed）。

### 3.1 不透明谓词为什么是死代码

`DAT_001bf848` / `DAT_001bf84c` 位于 `.bss`（`0xbf848/0xbf84c`）。扫描整个 `.so` 的 `str/strb/strh` 编码（`python3 -I`，遍历 `rt`/`rn`）：

```
0x848 str-hits 0 []
0x84c str-hits 0 []
0x848 strb hits 0 []
0x848 strh hits 0 []
0x84c strb hits 0 []
0x84c strh hits 0 []
```

`.init_array` 72 B 全零（`swsport-exports.txt`），且 `.bss` 是 NOBITS。结论：两变量载入时恒为 0，`0x31 < 30` 为假、`1 > 0` 为真，所以 `0x10eb4` 永远走 `b.lt 0x10f00`，`0x10f24` 永远走 `b.gt 0x10f5c`，`0x10f90` 的 `cbz` 永远落到 100 判定。`0x10ee4/0x10f58/0x10fb4` 三个死循环不可达（confirmed：写指令扫描；derived：载入值）。

armv7 变体（`0x91cc..0x9302`，`r2 -a arm -b 32`）是同一套逻辑：`r3` 转 `s0` 后与 0 比较给 `sb`（speed 10）、`sl` 是 count、`fp` 是 gps status、`[r7,0xc]` 是 radius，尾段 `0x9304` 之后 `add r6, sb; add r6, r8; add r2, r6`、`cmp` 结果与 GPS/相等标志相与（confirmed，细节略）。armv7 的 50/100 常量在 `0x934c`：`0x42480000, 0x42c80000`（`pxw`，confirmed）。armv5 变体的字面量池位置不同，未逐条复核（unverified）。

---

## 4. 化简后的判定逻辑

```java
boolean isValidPoint(int gpsStatus, float speed, int satellites,
                     float accuracyMeters, boolean isGps, boolean isSameAsLast) {
    int countTier;
    if (satellites < 3)       countTier = 0;
    else if (satellites < 5)  countTier = 5;
    else if (satellites < 8)  countTier = 15;
    else if (satellites < 15) countTier = 25;
    else                      countTier = 30;

    int gpsTier = (gpsStatus == 1) ? 30
                : (gpsStatus == 2) ? 20
                : 15;

    int radiusTier;
    if (accuracyMeters < 10f)        radiusTier = 30;
    else if (accuracyMeters < 50f)   radiusTier = 20;
    else if (accuracyMeters < 100f)  radiusTier = 10;
    else                             radiusTier = 0;

    int speedTier = (speed > 0f) ? 10 : 0;

    int score = countTier + gpsTier + radiusTier + speedTier;

    return score > 65            // 严格大于，不是 >=
        && isGps                 // 硬性：必须 locationType == GPS(1)
        && !isSameAsLast;        // 硬性：gLat/gLon 不能与上一点双 double 精确相等
}
```

计分跑（`runAreaId != -1`）的调用点还会**再与一次** `isGPSLocation`，等于 GPS 条件被重复要求，结果不变。

### 4.1 NaN 行为（derived）

`fcmp` 遇 NaN 置 `N=0,Z=0,C=1,V=1`，所以：

- `radius = NaN` → `<10` 判定 `b.pl` 取真 → `<50` 取真 → `<100` 的 `csel ... mi` 不成立 → **radiusTier = 0**（精度未知按最差算）。
- `speed = NaN` → `csel ... gt` 不成立 → **speedTier = 0**。

未动态验证（没有在真机跑 Frida），但这是 A64 标志语义的直接结论。

### 4.2 通过/驳回的直观例子

| 场景 | 分值 | 结果 |
| --- | --- | --- |
| GPS_GOOD(30) + 15 星(30) + 5 m(30) + 在动(10) | 100 | 通过 |
| GPS_GOOD(30) + 0 星(0) + 5 m(30) + 在动(10) | 70 | **通过**（卫星 0 颗也能过） |
| GPS_GOOD(30) + 5 星(15) + 20 m(20) + 静止(0) | 65 | **驳回**（正好 65，必须 >65） |
| GPS_GOOD(30) + 5 星(15) + 20 m(20) + 在动(10) | 75 | 通过 |
| GPS_BAD/UNKNOWN(15) + 10 星(25) + 5 m(30) + 在动(10) | 80 | 通过 |
| 非 GPS（网络/基站） | — | 一律驳回 |
| 与上一点坐标完全相同 | — | 一律驳回 |

---

## 5. 全部门限常量

| 维度 | 常量 | 含义 | 证据 |
| --- | --- | --- | --- |
| 卫星数 | `3 / 5 / 8 / 15` | 档位边界（左闭） | `0x10e84/0x10ea0/0x10ee8/0x10f74` 的 `cmp w3,{3,5,8,0xf}` |
| 卫星分 | `0 / 5 / 15 / 25 / 30` | 各档分值 | `mov w8,{wzr,5,0xf,0x19,0x1e}` |
| GPS 状态 | `1 / 2` | `GPS_ACCURACY_GOOD / BAD`；其余（含 -1）同档 | `0x10e90/0x10f00` 的 `cmp w2,{1,2}`；AMap 常量见 `/tmp/amapdec2/out2/.../AMapLocation.java`（源码产物，非仓库） |
| GPS 分 | `30 / 20 / 15` | `==1 / ==2 / 其他` | `mov w9,0x1e`、`csel w9,0x14,0xf,eq` |
| 精度（米） | `10 / 50 / 100` | 档位边界（左闭） | `0x10f10`（`fmov 10.0`）、`0x10f5c`（`50.0f`）、`0x10fb8`（`100.0f`） |
| 精度分 | `30 / 20 / 10 / 0` | `<10 / [10,50) / [50,100) / >=100` | `mov w10,{0x1e,0x14,0xa,0}` |
| 速度 | `0` | 仅「>0 得 10 分」，**不设上限、不判跳变** | `0x10fcc fcmp s0,0.0` + `csel ...,gt` |
| 速度分 | `10 / 0` | `>0 / <=0` | 同上 |
| 总分阈值 | `65`（严格 `>`） | 接受线；总分上限 100 | `0x10fe4 cmp w8,0x41` + `cset hi` |
| 硬条件 | GPS `!=0`、`isEquals==0` | 与分值无关 | `0x10fec`、`0x10ff4` |

**没有出现的常量**：150 m、100 m 精度硬门限、0.5 m 抖动门限、跳变距离、时间间隔、mock 标志。这些在 native 里统统不存在（confirmed：整个 `isValidPoint` 只有上面的比较）。

---

## 6. 距离 / 速度侧：不在 native

### 6.1 native 侧

`libswsport.so` 的 `.dynsym` 只有 §1 那 6 个 JNI 导出，没有 `getDistance`/`getSpeed`/类似名字；其余 `.so` 的导出扫描也没有（§1）。**结论：距离累加和速度计算是 Java/Dex 实现**（confirmed）。

### 6.2 Java 侧（服务端跑步累加器 `core/sport/OooOOO0.java`）

每来一个点（`OooOo0o(...)`，即 `oo0o0Oo.OooOo0o` 回调，签名与 §2 的 provider 调用一致）：

```java
if (SportJniUtils.isValidPoint(i3, f3, i, f, z, OoooO0(sWLatLng))) {   // :424
    this.OooOooo = 0;                                                  // 连续驳回计数清零
    double d = (last == null) ? 0.0 : distance(last, cur);              // AMapUtils.calculateLineDistance
    double speed = Oooo00O(d, time, this.OooOoOO, (this.OooO0oo - this.OooOoo0) * 1000);
    iOooo = Oooo(d, speed, sWLatLng);                                  // 里程累加，返回 type
    ...
} else {
    Oooo0OO();          // this.OooOooo++  连续驳回计数
    iOooo = -1;         // type = -1
}
myLocationOoooO00.setType(iOooo);
myLocationOoooO00.setTotalDis(this.OooOoO0);
```

- 距离公式：`Oooo0.OooO0OO` → `o00O0O.OooO0O0` → `AMapUtils.calculateLineDistance(new LatLng(d3,d4), new LatLng(d,d2))`。
  反编译的 `AMapUtils`（`/tmp/amapdec2/out3/sources/com/amap/api/maps/AMapUtils.java:156`）：
  `return (float)(Math.asin(Math.sqrt(d14 + ((d15-d16)*(d15-d16))) / 2.0d) * 1.27420015798544E7d);`
  → 球面弦长，**R = 6 371 000 m**。
- 速度 `Oooo00O`（`:631`）：
  ```java
  long j4 = j - j2;                          // 距上一个「被接受」点的时间差
  if (j4 != 0) j3 = j4;                      // 否则退回 (运行秒数差)*1000
  double v = (d <= 0.0d || j3 <= 0) ? 0.0d : j3 / (round2(d) * 60.0d);
  if (v <= 0.0d || v > 10000.0d) return 0.0d;
  return v;
  ```
  单位是 **m/s**（ms / (m × 60) 等价于 `ms / m / 1000` 的倒数？核对：`j3` ms、`d` m，`j3 / (d*60)` = 1000·s/(d·60) = 16.67·(s/d)。**不是**物理 m/s，是「每米毫秒数 / 60」。只有「<2.0」的用法和「>10000 归零」有意义，不要把它当物理速度。)
- 里程累加 `Oooo`（`:566`，关键分支）：
  ```java
  double d3 = (d - this.Oooo0o0) - this.Oooo0OO;   // 本跳 - 待补偿步数距离 - 已挂账跳变
  double dAbs = d3 < 0 ? abs(d3) : 0.0;
  ...
  if (d2 < 2.0d) {                 // d2 = 上面的 speed
      this.Oooo0O0 += this.Oooo0OO;  // 这一跳不计入总里程（挂账），type = 7
      d3 = 0.0;
  } else {
      this.Oooo0O0 += dAbs;        // 计入 stepDistance
      ...                          // type 由 OooOooo() 决定，基类返回 0
  }
  this.OooOoO0 += d3 > 0.0d ? d3 : 0.0d;   // totalDis 只加非负部分
  ```
  **没有「跳变 > N 米」的常量**；超长跳变只是因为速度项巨大而照常计入（或 `>10000` 时速度归零 → `<2` → 不计）。
- 平均速度/配速 `OooOoo0`（`:550`）：`50.0 / (d * 3.0)`，d==0 时 0。
- 实时速度 `Oooo000`（`:623`）：`(j * 50) / (round2(totalDis) * 3.0)`，`(0,10000]` 外归零（`j` 秒）。
- 步数补偿 `OoooOOO`（`:772`）：当 `stepDistance + 挂账 < 选定距离 × 0.2` 且连续驳回 `> 2` 次且不在暂停恢复时，补 `(当前步数 - 上次补偿时步数) × 0.8 m`，并把总补偿封顶在「选定距离的 20%」。
- 恢复跑步首点：走 `OooOOo` 分支（`type = 8/9`），不参与速度/平均速度赋值（`RunTrack.kt` 注释所述行为与之一致）。
- **驳回点不是丢掉**：仍然 `saveBindingId` 落库，`type = -1`，`totalDis` 保持上一次值；轨迹绘制/统计按 `type != -1` 过滤（`BaseRunPImpl.java:839/1199`、`RunHistoryDetailPImpl.java:330`、`mvi/run/oo0o0Oo.java:35/48/120`、海报 `core/poster/OooO0o.java:76`）。
- `OooOooo()` 在基类是 `return 0`（`OooOOO0.java:561`），在五点围栏子类 `OooOOOO.java:22` 会按围栏返回类型码；它**不是距离门限**。

### 6.3 采样链

`p024o00Ooooo/o000O0Oo.java:99-140`（官方跑步定位 provider）：

```java
option.setLocationMode(Hight_Accuracy);
option.setGpsFirst(true);
option.setHttpTimeOut(30000L);
option.setNeedAddress(false);
option.setOnceLocation(false);
option.setOnceLocationLatest(false);
AMapLocationClientOption.setLocationProtocol(HTTP);
option.setSensorEnable(false);
option.setWifiScan(true);
option.setLocationCacheEnable(false);
option.setMockEnable(true);          // ← 模拟位置不拦
option.setInterval(5000L);           // ← 5 秒一个点
```

旧版 `com/zjwh/map/gaode/Oooo0.java` 同一套选项但 `setMockEnable(false)`、`setInterval(5000L)`（`:70-110`）。工作人员当前配置用哪个 provider 取决于构建；两个实现都存在。**5 秒间隔**是两边共有的。

---

## 7. 与 `TrackMath` 的差异

我方定义（`client/app/src/main/java/com/campusrun/client/data/run/track/RunTrack.kt:27-58`）：`MAX_HOP_METERS=150.0`、`MAX_ACCURACY_METERS=100f`、`MIN_SAMPLE_SPACING_METERS=0.5`、mock 直接拒。`RunTrack.append` 顺序：mock → `point.isValid` → 精度 → `<0.5 m` 拒 → `>150 m` 加入但不计距离 → 否则加入并累加。

| 项目 | 我们 | 官方 | 影响 |
| --- | --- | --- | --- |
| **接受判定** | 4 条独立硬规则，全过才收 | 4 维加权，**总分 > 65** + GPS + 坐标不等 | 完全不同构。官方可能接受我们拒的点（如 0 星但精度 5 m 的 GPS 点：70 分），也可能拒我们收的点（如 5 星、20 m、静止：65 分不通过） |
| 精度 | 硬性 `<= 100 m`（NaN 放行） | 加权：`<10→30`、`[10,50)→20`、`[50,100)→10`、`>=100→0`；NaN 按 0 分 | 我们丢掉的 80 m 点，官方可能靠别的维度凑过 65；反之 110 m 但 GPS 好 + 星多 + 在动（30+30+0+10=70）官方**仍接受**，我们丢 |
| 卫星数 | 不建模 | 主评分项：`<3→0`、`3-4→5`、`5-7→15`、`8-14→25`、`>=15→30` | 我们无法解释「精度好但星少被拒」的官方行为；也无法复现「0 星也能过」 |
| GPS 状态 | 不建模 | `==1→30`、`==2→20`、其他→15 | 同上 |
| 是否 GPS | 只看 `point.isValid`（坐标范围） | 硬性 `locationType == 1` | 官方网络/基站/离线定位点**一律不进轨迹**；我们只要坐标合法就收 |
| 抖动 | `< 0.5 m` 拒 | 仅 `gLat/gLon` **双 double 精确相等**才拒（`isEquals`） | 0.01–0.49 m 的移动官方保留；但它们对 `totalDis` 的贡献是 0（速度项 <2 走「不计」分支），所以**里程影响接近零，只是多一行 type=7 的点** |
| 单跳距离 | `>150 m` 加入但不计距离 | **无距离阈值**；`speed` 落在 `(0,10000]` 之外 → 速度 0 → 跳变不计里程（type 7） | 我们的 150 m 截断会少算官方会算的距离：官方对 300 m/5 s 的跳变，速度 = 5000/... 若 ≤10000 就照加 300 m。需按 §6.2 的 `Oooo00O` 公式才能对齐 |
| mock | 直接拒 | provider `setMockEnable(true)` 转发，`isValidPoint` 不看 mock 标志 | 官方接受模拟点；我们拒。若目标是「与官方落同一批点」，这条必须放开（或在 `LocationSafety` 单独控制） |
| 采样间隔 | `MIN_INTERVAL_MILLIS = 1_000`（GPS 请求） | AMap `setInterval(5000)` | 官方 5 s 一个点；我们 1 s。轨迹密度、每跳距离、速度项都不同 |
| 距离公式 | haversine，R=6 371 008.8 m（`GeoMath.kt:11`） | 球面弦长，R=6 371 000 m（`AMapUtils:156`） | 校园尺度 <0.5% 闭合差；逐点 round 到 2 位后基本不可见，但严格对齐时用官方公式 |
| 距离累计 | 各跳独立相加（除 150 m 截断） | `d3 = hop - 待补偿 - 已挂账`；`totalDis += max(d3,0)`；`stepDistance += abs(d3)` | 官方有「步数补偿」和「跳变挂账」，里程不是逐跳简单和；我们缺这两个状态 |
| 速度/配速 | 不计算门限（上传按分段距离/时间） | 速度 = `elapsed / (round2(hop)*60)`；`<2` 或 `>10000` 视为无效跳变；另有实时速度 `(s*50)/(round2(totalDis)*3)`、配速 `50/(hop*3)` | 官方配速/速度特定的常量（3、50、10000、2.0）我们一个都没有 |
| 剔除点存储 | 不加入 samples | 仍落库（`type=-1`），仅绘制/统计过滤 | 若复现上传行，官方会带 `type=-1` 的行；我们目前所有行都是 `5/6/0`（`RunReportBuilder.kt:517`） |

---

## 8. 要「落在同一批点」需要复现的最小规格

1. **接受判定**（逐点）：
   ```
   score = countTier(satellites) + gpsTier(gpsAccuracyStatus)
         + radiusTier(accuracy) + (speed > 0 ? 10 : 0)
   accept = score > 65 && isGps(locationType == 1) && !sameAsLastPoint
   ```
   - `sameAsLastPoint` 是 `gLat` 与 `gLon` 的 **double 精确相等**（不能用 epsilon）。
   - 首点 `isEquals=false`，可接受（仍需 `isGps`）。
   - `runAreaId != -1` 时 `isGps` 被要求两次，等价。
2. **距离**：用 `AMapUtils.calculateLineDistance` 同公式（R=6 371 000），逐点 `round2(d) = BigDecimal((d + 1e-4).toString()).setScale(2, HALF_UP)`（`Utils.OooOO0`）。
3. **速度项**：`speed = elapsedMs / (round2(hop) * 60)`；`speed <= 0 || speed > 10000` → 0；`speed < 2.0` → 该跳 `totalDis` 不加、`stepDistance` 加挂账、`type=7`。
4. **驳回点**：保留，`type=-1`，距离字段等于上一次累计值。
5. **采样**：5 s 间隔；请求 GPS 优先、Hight_Accuracy；mock 不拦（若要与官方行为一致）。

> 注意：`/app/src/main/java/.../RunReportBuilder.kt` 里现在的 `type` 恒为 `5/6/0`，没有 `-1/7` 语义。若要逐字节复现官方上传，需要按上面 3/4 生成类型码——这一轮**没有改代码**，仅记录差距。

---

## 9. 未验证 / 边界

- `DAT_001bf848`/`DAT_001bf84c` 恒为 0：写指令扫描（全部 `str/strb/strh` 编码）+ `.init_array` 全零 + `.bss` NOBITS 三条证据；但没有真机内存 dump 复核（unverified 的一小步）。
- NaN 分支行为由 `fcmp` 标志语义推导，没跑 Frida（unverified）。
- arm64 的 `w2/w3` 映射依据（a）静态 JNI ABI、（b）分档边界与 `getSatellites()/getGpsAccuracyStatus()` 语义吻合；没有抓 `RegisterNatives` 表（不存在）或动态 hook。
- armv5 (`armeabi`) 变体只核了字面量池位置不同，未逐条复核（unverified）。
- 距离/速度的「官方服务端是否二次校验」不在本轮范围；`type` 码的完整语义（0/3/5/6/7/8/9）只确认了出现位置，未逐个反推。
- `AMapUtils` 反编译产物在 `/tmp/amapdec2/out3/`（仓库外），不是仓库里的可复现路径；公式文本已抄录在 §6.2。
