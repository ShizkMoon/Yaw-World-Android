# 定点跑会话契约：证据（2026-10-30）

对象：`com.zjwh.android_wh_physicalfitness` 7.3.93 (build 407)。
范围：**定点跑（终点跑）** 一次会话的完整链路 —— 进入 → 取点 → 打卡判定 → 结束 → 上传。
方法：纯静态（jadx 产物 + `libswsport.so` AArch64 反汇编 + ELF `.text` 字节扫描）。
动态观测：**跳过**，原因见 §10。

本文件只放证据，结论与表格见 `docs/25-run-session-contract.md`。
证据等级沿用 `docs/16` 的轴：`confirmed`（有代码/实测证据）/ `likely`（多条间接证据）/ `unconfirmed`。

> 未改动：`client/`、`docs/16`、`docs/21`、`docs/24`、`analysis/api/endpoint-catalog.json`。
> 未做写操作、未上传轨迹、未改动真实账号状态、未 git commit。

---

## 1. 状态机：定点跑从哪进、每个状态发哪个请求

### 1.1 入口分流（confirmed）

`mvi/home/run/RunCreditFragment.java:1795-1805`：

```java
if (policy == 0) {
    runRandomStartViewModel = new RunRandomStartViewModel();
} else if (policy != 1) {
    runRandomStartViewModel = policy != 2 ? new RunRandomStartViewModel() : new RunEndStartViewModel();
} else {
    runRandomStartViewModel = new RunSequenceStartViewModel();
}
```

`policy` 来自 `RunPolicyViewModel.onSuccess` 的 `randomConfigBean.OooO0Oo()`（`mvi/sport/model/RunPolicyViewModel.java:87` 一带），
中文映射在 `RunCreditFragment.java:1995-2004`（策略=随机跑/顺序跑/**终点跑**）。
即：**`policy == 2` → `RunEndStartViewModel`**，这是"定点跑/终点跑"的起跑 VM。

对应的运行期 presenter 是 `mvi/sport/RunEndPImpl.java:28`，构造里写死：

```java
this.mServiceType = 5;
this.mPolicy = 2;
```

`RunEndStartViewModel extends RunStartViewModel`（`mvi/sport/model/RunEndStartViewModel.java:27`），
所以状态字段（`mCount` / `mValidLatLng` / `mIsValid` / `runAreaId` / `mDistance`）全部继承自 `RunStartViewModel`。

### 1.2 触发取点的条件（confirmed）

`mvi/sport/model/RunStartViewModel.java:250-254`：

```java
if (this.mValidLatLng == null) {
    this.mValidLatLng = myLocationOooo0oo;
    if (this.mPoint) {                      // mPoint = 用户点了"取点"（setLocationPoint）
        requestFivePoint(true);
    }
} else {
    this.mValidLatLng = myLocationOooo0oo;
}
```

也就是：**第一个通过 `isValidPoint` 的定位点**才会触发取点请求，而且只在用户主动按了取点之后。
之后每次有效定位只覆盖 `mValidLatLng`，不再重复取点（去重由 `beginFivePointRequest()` 的 seq 号完成，
`RunEndStartViewModel.java:41`+`:59` 的 `isFivePointRequestValid`）。

### 1.3 三类跑法的取点请求对照（confirmed）

全部经由同一个方法 `CommonApiManager.o000OoOO(...)`（`net/CommonApiManager.java:618`），
只有 `type` 与 `url` 不同：

| 跑法 | 调用点 | type | url 入参 | 最终路由 |
| --- | --- | --- | --- | --- |
| 随机跑 | `mvi/sport/model/RunRandomStartViewModel.java:141` | `2` | `"/api/v560/get/1/distance/" + getMDistance()`（`:44`） | `POST /api/v560/get/1/distance/{d}` |
| 顺序跑 | `mvi/sport/model/RunSequenceStartViewModel.java:323` | `2` | 同上（`:223`） | `POST /api/v560/get/1/distance/{d}` |
| **定点跑** | `mvi/sport/model/RunEndStartViewModel.java:53` | **`3`** | `CommonServer.GetEndPoint` = `"/api/v560/get/destinationRun/points"`（`net/CommonServer.java:130`） | `POST /api/v560/get/destinationRun/points` |

`type` 没有 `1` 的调用方（`grep -rn "o000OoOO(" --include=*.java` 只有上面三处传 1/2/3 中的 2、2、3）。
这个常量只在起跑阶段出现，与其他业务的 type 值无关。

### 1.4 type 路由实现（confirmed）

`net/CommonApiManager$requestFivePoint$1.java:84-123`：

```java
int i2 = this.$type;
if (i2 == 1) { ... commonServer.requestFivePoint(1, i3, requestBodyCreate, this);      }   // :93
if (i2 != 2) { ... commonServer2.getFileEndPoint(requestBodyCreate2, this);             }   // :106  ← type 3
...            commonServer3.requestFivePoint(1, i4, requestBodyCreate3, this);             // :119  ← type 2
```

- `type == 1` → `requestFivePoint(1, mDistance, …)`，注意**是死分支**（无调用方）。
- `type == 2` → `requestFivePoint(1, mDistance, …)`，`key` 硬编码 `1`，`distance` = `mDistance`。
- `type == 3` → `getFileEndPoint(...)`，**不带 distance 路径段**，走 `destinationRun` 固定路由。

### 1.5 请求体构造（confirmed）

`net/CommonApiManager$requestFivePoint$1.java:76-83`，字段顺序与类型：

```java
JSONObject jSONObject = new JSONObject();
jSONObject.put("longitude", this.$longitude);          // double
jSONObject.put("latitude",  this.$latitude);           // double
jSONObject.put("selectedUnid", this.$unid);            // int
jSONObject.put("uuid", this.$uuid);                    // String
jSONObject.put("runec", this.$runec);                  // String
jSONObject.put("runAreaId", this.$runAreaId);          // int
jSONObject.put("sign", Utils.OooO0Oo(this.$url));      // String
```

`Content-Type: application/json;charset=utf-8`（`:91/:104/:117`）。

入参来源：

| 字段 | 来源 | 证据 |
| --- | --- | --- |
| `longitude` / `latitude` | `mValidLatLng.getgLng()` / `getgLat()`（**GCJ-02**） | `RunEndStartViewModel.java:46-49` |
| `selectedUnid` | `Utils.Oooo000()` = DataStore `sp_key_run_unid`（缺省 -1），否则 `UserInfo.getUnid()` | `core/Utils.java:591-595` |
| `uuid` | `Utils.Oooo0o()` = `UUID.randomUUID().toString()`，**每次取点新生成** | `core/Utils.java:652-654` |
| `runec` | `getMRunec()`；`RunStartViewModel.mRunec = ""`（`:89`），`setMRunec` 在 map 起跑链路**无调用方** | `RunStartViewModel.java:89,396,567-569` |
| `runAreaId` | `getRunAreaId()`；来自 `setRunAreaIdInternal(x)`，无对口校区时写 `-1` | `RunCreditFragment.java:1822/1828/1836`；`RunStartViewModel.java:576-582` |
| `sign` | `Utils.OooO0Oo(url)`，见 §6 | `core/Utils.java:248-259` |

`runAreaId` 的取值来源 `RunAreaModels`（`entity/RunAreaModels.java`，类体存在）：
`id:int` / `valid:boolean` / `name:String` / `fenceIds:List<Integer>` / `select:boolean`，
`OooO0O0()` 返回 `id`。`RunCreditFragment.java:1818-1841`：有 `getRunAreaModels().get(selectedPosition)` 就写它的 `id`，
否则写 `-1`。**不会写 0**。

`mDistance`（顺序/随机跑用）：`RunStartViewModel.java:161-167` 构造时取 `RunRuleModel.OooO0o()` = `minDistance`（`entity/RunRuleModel.java:56`），
`RunRuleModel` 为空则不赋值，字段保持默认 `0`（`mDistance` 声明在 `:69`）。`setMDistance` 只有声明无外部调用方（`grep setMDistance` 只有自身 `:554` 与 `RunFreeStartViewModel:496` 的声明）。
**所以线上 `distance` 段实际是 `RunRuleModel.minDistance` 的数值**（默认 2000 的说法来自 `RunUploadHelper.java:258` 的 `selDistance` 兜底 `2000`，与本处无关，见 §9）。

---

## 2. 10137「请求不合法」成因

### 2.1 实测记录（已有）

`analysis/api/probe-out/20261030-055551/09-p10-five-points.http.txt`：

```text
POST https://run.gxapp.iydsj.com/api/v560/get/1/distance/2000
{"longitude":113.3,"latitude":22.4,"selectedUnid":"<masked>","uuid":"","runec":"","runAreaId":0,"sign":""}
→ http=200 OK, bodyLen=45
{"error": 10137, "message": "请求不合法", "data": null}
```

带完整鉴权头（`token`/`tokenSign`/`uid`/`DeviceId`/`headerSign` len=1568/`nonce`/`timeStamp`），
所以不是 401/404 —— 路由与网关鉴权都过了，拒绝发生在业务层。

### 2.2 逐字段比对：静态实现 vs 该请求

| 字段 | 静态实现会发 | 实测请求 | 是否可疑 |
| --- | --- | --- | --- |
| `longitude/latitude` | `mValidLatLng` 的 GCJ 坐标 | `113.3 / 22.4`（明显是手填的广州中心） | 可能（坐标不在任何校区围栏内） |
| `selectedUnid` | int，`sp_key_run_unid` 或 `UserInfo.getUnid()` | 被 mask，原始值未知 | 可能（必须与 token 的 uid 匹配） |
| `uuid` | `UUID.randomUUID()`（36 字符） | `""` | **可疑** |
| `runec` | `""`（map 起跑链路恒空） | `""` | **不是原因**（与实现一致） |
| `runAreaId` | `-1` 或真实 `RunAreaModels.id` | `0` | **可疑**（实现永远不发 0） |
| `sign` | `MD5(("https://run.gxapp.iydsj.com"+url).replace("https","http") + salt5)`，32 位小写 hex | `""` | **必然不对** |

### 2.3 `sign` 是离线可算的（confirmed，纠正 docs/16 §2.3 / docs/24 §3.4.7）

`core/Utils.java:248-259`：

```java
public static String OooO0Oo(String str) {
    if (TextUtils.isEmpty(str)) { return null; }
    return o00O00O.OooO0o(("https://run.gxapp.iydsj.com" + str).replace("https", "http"),
                          SportJniUtils.getSecretKey(5));
}
```

`core/o00O00O.java:101-103`：`OooO0o(a,b) = OooO0OO(a + b)`。
`core/o00O00O.java:69-95`：`OooO0OO` = `MessageDigest("MD5")` over `str.getBytes("UTF-8")`，逐字节 `& 0xff`，<16 补 `"0"`，`Integer.toHexString` → **小写 32 位 hex**。
（`:72-76` 那段 `toCharArray()` 循环是死代码，结果没被使用。）

`salt5 = SportJniUtils.getSecretKey(5) = "2slhe02lsfiwowlcixisla_sls-_slaor"`（33 字符，docs/15:14 已验字节）。

所以只需要 **url 字符串**，不需要任何会话状态。实测算式（python，`-I`）：

```text
path  /api/v560/get/1/distance/2000
base  http://run.gxapp.iydsj.com/api/v560/get/1/distance/2000
sign  45732c140c185c94e096316a297a6065

path  /api/v560/get/destinationRun/points
base  http://run.gxapp.iydsj.com/api/v560/get/destinationRun/points
sign  959eb81bf04b7cf124f1a7c58ff5e7c0
```

注意 `.replace("https","http")` 是全局替换：被替换的只是前缀 `https://` 里的 `https`，拼出来的 base 串里没有第二个 `https`，所以等价于"把 scheme 降级成 http 后参与摘要"。

**结论（pin）**：10137 的必然后果之一是 `sign` 缺失——静态实现里这个字段永远非空 32 hex，
而请求里是 `""`。`runAreaId=0` 与 `uuid=""` 是另外两个与实现不符的点（实现分别只会发 `-1`/真实 id 和 36 字符 UUID），
属于**并列可疑项**；三者中哪一个被服务端真正拒绝，静态无法区分（`unconfirmed`）。
`runec` 可以排除：实现在这条链路上本来就发 `""`。

**修正后的结论**：`endpoint-catalog.json` 中"sign 只能在真实跑步会话里拿到"的说法不成立；
`docs/24 §3.4.7` 把 `sign` 列为"缺跑步会话参数"同样不成立。

---

## 3. 定点跑取点走的是 `destinationRun` 路由

`net/CommonServer.java:130`：`public static final String GetEndPoint = "/api/v560/get/destinationRun/points";`
`net/CommonServer.java:350-352`：

```java
@POST("api/v560/get/destinationRun/points")
Object getFileEndPoint(@Body @NotNull RequestBody requestBody,
                       @NotNull kotlin.coroutines.OooO0OO<? super BasicBean<PointAndPrize>> oooO0OO);
```

`PointAndPrize` 类体存在（`entity/response/PointAndPrize.java`）：

```java
private List<FivePoint> pointsResModels;
private long sportStartTime;
```

即响应只给点列表 + `sportStartTime`，**没有 `distance` 维度**。

`RunEndStartViewModel.java:63-94` 拿到响应后：
1. `mFivePoints.clear()` + `addAll(pointAndPrize.OooO00o())`；
2. 映射成 `SWFixedPoint(lat, lon, glat, glon, isFixed, position, isPass, pointName)`；
3. `mView.showFivePoint(arrayList.subList(0, 1), new SWLatLng(gLat, gLng, lat, lng), 1)` —— **只展示/使用第 0 个点**；
4. `setMIsValid(true)`；
5. 预取 GeeTest token：`CommonApiManager.Oooo0o(...)` → `OooooOo(geeToken, 5, -1, null, code)`
   → `getKeepReceipt$1` 打 `https://partner.iydsj.com/api/v620/datacollection/geetest/deviceVerify`，
   body `{geeToken, interactive:5, errorCode, [rrid], [uuid]}`（`net/CommonApiManager$getKeepReceipt$1.java:53-68`）。

`type == 3` 与 `CommonServer.GetEndPoint` 在**全仓只有这一处组合**（`grep o000OoOO(` 四命中，三处在起跑 VM）。

`RunEndStartViewModel.java:53` 的末两个实参是 `3`（type）与 `(256 & 256) != 0 ? -1 : 0`（distance）；
既然 `256 & 256 == 256 != 0`，`mDistance` 实参恒为 **`-1`**。`destinationRun` 路由没有 `{distance}` 段，
所以这个 `-1` 只是方法签名占位，不进 URL。

> **纠 `endpoint-catalog.json`**：`run.destination_run_points` 的 notes 写
> "No call site passes a type other than 1 or 2" 与 "unreachable from its only caller"，
> 这两句都不成立 —— `RunEndStartViewModel.java:53` 明确传 `3`，
> `CommonApiManager$requestFivePoint$1.java:99-110` 的 `i2 != 2` 分支就是为它准备的。
> （目录由他人维护，本轮只读未改。）

`analysis/api/endpoint-catalog.json` 记录该路由**上一轮实测 404**，与 bogus 控制路径的响应一致（confidence `unconfirmed`）。
两条证据放在一起：定点跑取点在原版里走的是一个**看起来已下线**的路由，而"能用的"取点路由是 `/api/v560/get/{key}/distance/{distance}`。
客户端是否有回退到 distance 路由的分支：**代码里没有**（`RunEndStartViewModel` 只覆盖 `requestFivePoint(Z)`，没有 fallback）。
真机上这条路由是否 404、404 之后 UI 如何表现：`unconfirmed`（需要一次真实起跑，本轮不能做）。

---

## 4. 点级有效性：`SportJniUtils.isValidPoint`

### 4.1 Java 侧调用点（confirmed）

`mvi/sport/model/RunStartViewModel.java:227-231`：

```java
if (this.runAreaId != -1) {
    zIsValidPoint = SportJniUtils.isValidPoint(bdGpsStatus, bdSpeed, count, radius, isGPSLocation, isEquals(sWLatLng))
                    && isGPSLocation;
} else {
    zIsValidPoint = SportJniUtils.isValidPoint(bdGpsStatus, bdSpeed, count, radius, isGPSLocation, isEquals(sWLatLng));
}
```

JNI 声明：`com/zjwh/sw/sport/SportJniUtils.java:17`
`public static native boolean isValidPoint(int i, float f, int i2, float f2, boolean z, boolean z2);`

按调用点对应：`w0 = bdGpsStatus(int)`、`s0 = bdSpeed(float)`、`w1 = count(int)`、`s1 = radius(float)`、
`w2 = isGPSLocation(boolean)`、`w3 = isEquals(boolean)`。

其中 `bdGpsStatus` 语义在日志里可见（`RunStartViewModel.java:226`）：
`"vivoTag", "bdGpsStatus: " + bdGpsStatus + ", bdSpeed : " + bdSpeed + ", count :" + count + ", radius : " + radius + ", isGPSLocation:" + isGPSLocation + ", isEquals " + isEquals`
—— `count` 是**连续定位回调序号**，`radius` 是**水平精度半径（米）**。
`isEquals` 实现（`:282-292`）：`mLastLatLng` 与当前点的 `gLat`/`gLng` 两个 double **完全相等**才 true。

### 4.2 native 实现（confirmed，反汇编）

符号 `Java_com_zjwh_sw_sport_SportJniUtils_isValidPoint` @ `0x10e84`–`0x11004`（388 字节）。
`r2 -q -e scr.color=0 -a arm -b 64 -c "s 0x10e84; pd 90" analysis/libs/arm64-v8a/libswsport.so`：

```asm
0x10e84  cmp  w3, 3          ; count < 3 ?
0x10e88  b.ge 0x10ea0
0x10e8c  mov  w8, wzr        ; base = 0
0x10e90  cmp  w2, 1          ; isGPS == 1 ?
0x10e94  b.ne 0x10eb4
0x10e98  mov  w9, 0x1e       ; w9 = 30
0x10e9c  b    0x10f10
0x10ea0  cmp  w3, 5
0x10ea4  b.ge 0x10ee8
0x10ea8  mov  w8, 5          ; 3..4  base = 5
0x10eac  cmp  w2, 1
0x10eb0  b.eq 0x10e98
0x10eb4  adrp x9, 0xbf000
0x10eb8  ldr  w9, [x9, 0x84c]   ; ★ 全局 A（只读，见 §4.4）
0x10ebc  add  w9, w9, 0x31      ; w9 = A + 49
0x10ec0  cmp  w9, 0x1e          ; A + 49 < 30 ?
0x10ec4  b.lt 0x10f00
0x10ec8  adrp x9, 0xbf000
0x10ecc  ldr  w9, [x9, 0x848]   ; 全局 B
0x10ed0  add  w11, w9, 1
0x10ed4  add  w10, w9, 2
0x10ed8  mul  w9, w11, w9       ; B*(B+1)
0x10edc  mul  w9, w9, w10       ; *(B+2)   （三个连续整数之积，恒为偶数）
0x10ee0  tbz  w9, 0, 0x10f00    ; 恒成立 → 永不执行 0x10ee4
0x10ee4  b    0x10ee4           ; ★ 死循环（不可达）
0x10ee8  cmp  w3, 8
0x10eec  b.ge 0x10f74
0x10ef0  mov  w8, 0xf           ; 5..7  base = 15
0x10ef4  cmp  w2, 1
0x10ef8  b.eq 0x10e98
0x10efc  b    0x10eb4
0x10f00  cmp  w2, 2
0x10f04  mov  w9, 0xf           ; 15
0x10f08  mov  w10, 0x14         ; 20
0x10f0c  csel w9, w10, w9, eq   ; w9 = (isGPS==2) ? 20 : 15
0x10f10  fmov s2, 10.00000000
0x10f14  fcmp s1, s2            ; radius < 10 ?
0x10f18  b.pl 0x10f24
0x10f1c  mov  w10, 0x1e         ; w10 = 30
0x10f20  b    0x10fcc
0x10f24  ...                    ; (另一条 radius 分档路径，见下)
0x10f5c  adrp x13, 0x73000
0x10f60  ldr  s2, [x13, 0x7b0]  ; s2 = 50.0f
0x10f64  fcmp s1, s2
0x10f68  b.pl 0x10f90
0x10f6c  mov  w10, 0x14         ; 10 <= radius < 50 → 20
0x10f70  b    0x10fcc
0x10f74  cmp  w3, 0xf
0x10f78  mov  w8, 0x1e         ; >=15 base = 30
0x10f7c  mov  w9, 0x19         ; 25
0x10f80  csel w8, w9, w8, lt   ; count 8..14 → 25
0x10f84  cmp  w2, 1
0x10f88  b.eq 0x10e98
0x10f8c  b    0x10eb4
0x10fb8  adrp x10, 0x73000
0x10fbc  ldr  s2, [x10, 0x7b4] ; s2 = 100.0f
0x10fc0  mov  w10, 0xa
0x10fc4  fcmp s1, s2
0x10fc8  csel w10, w10, wzr, mi ; radius >= 100 → 0，否则 10
0x10fcc  fcmp s0, 0.0           ; 速度 > 0 ?
0x10fd0  mov  w11, 0xa
0x10fd4  csel w11, w11, wzr, gt ; 10 / 0
0x10fd8  add  w8, w11, w8       ; score = 速度分 + 序号分
0x10fdc  add  w8, w8, w9        ;   + GPS 分
0x10fe0  add  w8, w8, w10       ;   + 精度分
0x10fe4  cmp  w8, 0x41          ; > 65 ?
0x10fe8  cset w8, hi
0x10fec  tst  w4, 0xff          ; isGPSLocation != 0 ?
0x10ff0  cset w9, ne
0x10ff4  tst  w5, 0xff          ; isEquals == 0 ?
0x10ff8  and  w8, w9, w8
0x10ffc  cset w9, eq
0x11000  and  w0, w9, w8
0x11004  ret
```

常量字节（`r2 -c "px 8 @ 0x737b0"`）：`0x737b0 = 0000 4842` = **50.0f**，`0x737b4 = 0000 c842` = **100.0f**。

**权重表**（满分 85）：

| 项 | 条件 | 分 |
| --- | --- | --- |
| 序号 `count` | `< 3` / `3–4` / `5–7` / `8–14` / `>= 15` | `0` / `5` / `15` / `25` / `30` |
| GPS 类型 `isGPSLocation` | `== 1` / `== 2` / 其它 | `30` / `20` / `15` |
| 精度半径 `radius` | `< 10` / `10–50` / `50–100` / `>= 100` | `30` / `20` / `10` / `0` |
| 速度 `bdSpeed` | `> 0` / `<= 0` | `10` / `0` |

判定：`score > 65 && isGPSLocation != 0 && isEquals == 0`。

**要点**：
- `count <= 4` 时最高只能拿 `5 + 30 + 30 + 10 = 75`，但阈值是 `> 65`，所以 **`count ∈ {3,4}` 可以通过**（75 > 65）；`count < 3` 时最高 `0 + 30 + 30 + 10 = 70` 也 **> 65**，同样能通过。
  换句话说：**native 层没有"必须连续 N 个点"的门槛**，只有加权分数。
- 阈值是**严格大于 65**（`cset hi` 是 `C=1 && Z=0`，即 `score > 0x41`）。
- 通过率下限：`GPS==1 && radius<10 && speed>0` 时 `30+30+10 = 70 > 65`，**即使 count 分是 0 也通过**。
- `isEquals == true`（经纬度与上一点完全相等）**直接失败**。
- native **不强制 GPS**：`isGPSLocation` 只是加权 30 分，`!= 0` 是"布尔化检查"，所以传入 `2`/其它非零也满足。
  真正"强制 GPS"的是 Java 侧：`runAreaId != -1` 时额外 `&& isGPSLocation`（`RunStartViewModel.java:228`）。
- `0x10e84` 处的函数没有 JNI 参数展开（`w0..w5` 直接用），与 `isValidPoint(int,float,int,float,boolean,boolean)` 的寄存器分配一致。

### 4.3 拿不到"必须连续 N 次"的证据

`mCount`（`RunStartViewModel.java:264-272`）是**失败计数**，不是成功计数：

```java
} else {                       // isValidPoint == false
    ...
    this.mCount++;
}
this.mLastLatLng = sWLatLng;
if (this.mCount == 4) {
    this.mCount = 0;
    AppExtendKt.OooOo("计分跑 mCount " + i);
    mView.showTopState(2);      // 4 次连续无效 → 顶部提示"GPS 信号差"
}
```

成功的分支里 `this.mCount = 0;`（`:232`）。所以 `mCount` 只用于"连续 4 次无效就提示用户"，不参与任何"连续 N 次有效才认定到达"的判定。
`count` 入参本身来自 `o000O00O.OooO0oo()`（定位回调序号），见 `RunStartViewModel.java:206` 的 `handleLocationData` 参数展开。

### 4.4 两个全局变量（bss+0x84c / bss+0x848）永远为 0 —— `.text` 全量扫描

`0x10eb4` 分支读 `[0xbf84c]`，`0x10ec8` 分支读 `[0xbf848]`。这两个是 `.bss` 里的 int 槽。

扫描方法：解析 ELF section header 取 `.text`（vaddr `0x10b20`，文件偏移 `0x10b20`，size `0x62c88`）。

两轮扫描结果（数字不完全一致，原因见下）：

| 轮次 | 匹配方式 | `[0xbf84c]` | `[0xbf848]` | store 命中 |
| --- | --- | --- | --- | --- |
| 1 | 只匹配 32/64 位 `LDR/STR` **无符号偏移**，立即数字段按缩放反算 | LDR 42 | LDR 42 | **0** |
| 2 | 同上 + `LDP/STP` + `LDR/STR` 非标度 + 128 位，且要求 `ADRP` 结果恰为 `0xbf000` 页 | LDR 19 | LDR 16 | **0** |

第 2 轮比第 1 轮少，是因为它额外要求 `adrp` 的页基址精确等于 `0xbf000`；`0xbf84c` 这种"页内偏移 0x84c + 页 0xbf"的寻址
用 `adrp x9, 0xbf000; ldr w9, [x9, 0x84c]` 必要且充分，第 2 轮的 19/16 条是**真正指向目标的那批**，
第 1 轮多出来的命中是同一页内相邻偏移（`0x848`/`0x84c` 各自被两轮都覆盖，说明两轮解析的 imm 缩放有差异，属于扫描器口径问题，不影响 store 结论）。
两轮唯一的共同结论一致且明确：**没有任何 store 类指令指向这两个地址**。

**结论**：`.swsport` 的 `.text` 里没有任何一条指令向这两个 `.bss` 槽写入。它们没有对应的 `.data` 初始化（`.bss` 语义 = 零初始化），
所以运行时恒为 `0`。因此：

- `0x10eb8` 读出的 `w9 = 0` → `w9 + 49 = 49 >= 30` → `b.lt` 不成立 → 落进 `0x10ec8`；
- `0x10ecc` 读出 `w9 = 0` → `(0+1)*0*(0+2) = 0` → `tbz w9,0` 恒跳 `0x10f00`；
- `0x10ee4` 的 `b 0x10ee4` 自旋 **不可达**。

即：这段是**死代码**，实际只有 `0x10f00` 之后的"GPS 分 + 精度分 + 速度分 + 序号分"生效。
另一个后果：`w8`（序号分）在 `b 0x10eb4` 之前已经算好，不会被这条路径覆盖，所以 §4.2 的权重表是完整的。

> 旁证：`grep -rn "1024\|2048" docs` 无相关注释；docs/21 未展开该函数。本节的扫描脚本可复现（见 §11）。

---

## 5. 打卡判定

### 5.1 定点跑没有"逐点打卡"（confirmed）

`mvi/sport/RunEndPImpl.java:130`：

```java
@Override // com.zjwh.android_wh_physicalfitness.mvi.sport.CreditRunPIml
public void getFivePoint(double latitude, double longitude) {
}
```

空方法体 —— 定点跑在跑动过程中**不会**因为"靠近某个中间点"而打卡，也没有 per-point 的网络请求。
对比：
- 随机跑 `mvi/sport/RunRandomPImpl.java:338-360`：遍历未通过点，haversine `<= 25.0` → 返回 2（`isFixed==1`）或 1；
- 顺序跑 `RunSequencePImpl.java`：只判第一个未通过点，`position==999` 哨兵返回 0。

两者的半径都硬编码 `25.0`，`core/sport/plugin/FivePointPlugin.java:256-273` 同数值（`OooOOOO(fivePoint, sWLatLng, ctx)`）。

### 5.2 终点判定：`isAroundEnd()` → `<= 25.0 m`（confirmed，但用例法是死代码）

`mvi/sport/RunEndPImpl.java:219-233`：

```java
public boolean isAroundEnd() {
    List<FivePoint> list = this.mFivePoints;
    if (list != null && list.size() > 0) {
        FivePoint fivePoint = list.get(0);
        if (getRunLocationService() != null) {
            this.mIsAroundEnd = getRunLocationService().OooOO0(fivePoint.getGlat(), fivePoint.getGlon());
        }
        ...
    }
}
```

`service/RunLocationService.java:118-123` → `mLocationManager.OooOoO0(lat, lng)`。

`core/sport/OooOO0.java`（全文 16 行）：

```java
public class OooOO0 extends OooOOO0 {
    public OooOO0(Context context) { super(context); }

    @Override // BaseLocationManager, p016o00OoOo0.OooOO0O
    public boolean OooOoO0(double d, double d2) {
        return this.OooO0OO.OooO0OO(this.OooOo0o, new SWLatLng(d, d2, -1.0d, -1.0d)) <= 25.0d;
    }
}
```

`this.OooO0OO.OooO0OO(a, b)` = haversine 距离（米）；`OooOo0o` 是当前位置。
基类 `OooOOO0` 的 `OooOoO0`（`core/sport/OooOOO0.java`）签名相同，行为见 `OooO0OO.java:71` 的同名比较。

**谁用它**：`core/sport/OooO0O0.OooO00o(context, serviceType)` 的 `case 5: oooOOOO = new OooOO0(context);`（`core/sport/OooO0O0.java:60-65`）。
`serviceType == 5` 是定点跑：`RunEndPImpl` 构造 `mServiceType = 5`，
且 `BaseRunPImpl.resolveServiceTypeForBind()`（`:900-928`）对 `CreditRunPIml` 且 `mPolicy == 2` 也返回 `5`。

**但调用链断了**：`isAroundEnd()` 在整个 jadx 产物里**没有任何调用方**（`grep -rn "isAroundEnd()" --include=*.java` 只有接口声明 `mvi/sport/o000oOoO.java:7` 与实现本身）。
`mIsAroundEnd` 也只有 `:230` 一处赋值（在 `isAroundEnd()` 内部），无其它写点。
后果在 `RunEndPImpl.getTipMsgAndSetStatus()`（`:142-201`）里可见：
结束面板按 `mTotalTime` / `mDisEnough` / `mTotalTime >= mSelMinRunTime` 分支，
最后只剩 `msg_not_around_end`（`else`，`:195`）可达，因为 `mIsAroundEnd` 恒 false：

```
:161  if (z && this.mIsAroundEnd && this.mTotalTime >= this.mSelMinRunTime)   → msg_finish_complete_due   // 不可达
:169  else if (!z)                                                          → msg_finish_uncomplete_dis
:179  else if (this.mTotalTime < this.mSelMinRunTime)                       → msg_finish_uncomplete_time
:187  else                                                                  → msg_not_around_end   ← 实际落点
```

同理 `finishSport` 的 `if (this.mIsAroundEnd && ...)`（`:75`）与 `isSportComplete()`（`:274`）
在静态可达路径下恒为 false。

实际生效的"能否上传"判定有两条并行实现，取决于哪一个界面在用：

(a) **Presenter 版**（`RunEndActivity extends RunCreditActivity<o000oOoO>`，`mvi/run/RunEndActivity.java:14,51,71`）——
用 `RunEndPImpl.isAroundEnd()` 这条链，但如前所述 `mIsAroundEnd` 恒 false，落点恒为 `msg_not_around_end`。

(b) **ViewModel 版**（`mvi/sport/credit/CreditRunViewModel.java:1457-1471`）：

```java
public final boolean isSportComplete() {
    if (this.mTotalDis < 100.0d || this.mTotalTime <= o00OoO0o.OooOO0O.OooO0o0()) { return false; }
    int i = this.mPolicy;
    if (i != 0) {
        if (i == 1) { return this.mAssessPass; }
        if (i != 2 && this.mPassCount < 2 && !this.mAssessPass) { return false; }
    } else if (this.mPassCount < 2 && !this.mAssessPass) {
        return false;
    }
    return true;
}
```

`policy == 2`（定点跑）时两个内层分支都不进，**直接返回 true** —— 只要 `totalDis >= 100 m` 且时长过最小阈值。
`RunEndPImpl.isSportComplete()`（`:274`）虽然重写了 `mDisEnough && mIsAroundEnd && mTotalTime >= mSelMinRunTime`，
它实现的是 `mvi/sport/OooO00o` 接口，与 ViewModel 层的 `isSportComplete()` 是**两套并行实现**，互不覆盖。

**结论**：定点跑的"到达终点"在 Java 层有两份实现：
(a) `RunEndPImpl`/`core/sport/OooOO0` 的 25 m 圆判定 —— 代码完整、`serviceType 5` 正确装配，**但 `isAroundEnd()` 无人调用，触发条件是死的**；
(b) `CreditRunViewModel.isSportComplete()` —— `policy == 2` 时恒 true，只校验 `>= 100 m` 与最小时长。
线上实际是哪一份在决定"成绩是否有效"，静态无法确定（`unconfirmed`，需一次真实结束跑观测 UI 文案：`"未达成跑步条件"` vs `"完成"`，
见 `CreditRunViewModel.java:1075`）。

`finishSport` 的落库动作（`RunEndPImpl.java:75-88`）：三条件同时成立才把 `mFivePoints.get(0).setIsPass(true)` 并 `saveOrUpdate` —— 与 (a) 绑定；
而 `mIsAroundEnd` 恒 false，所以这段落库在静态可达路径下不会执行。

### 5.3 服务端确认（unconfirmed）

客户端**没有**"到点打卡"的单独请求：
`net/CommonServer.java` 里与 point/pass/check 相关的路由只有
`api/v65/security/checkGeeUse`、`api/v560/{roomId}/get/five/points`、`api/v560/get/destinationRun/points`、
`api/v53/runnings/indoor/checkRecord`、`api/v690/users/reset/pass`、`api/v75/users/check/code`。
逐点状态最终通过 `fivePointJson`（`PointJsonEntity`）随 `save/record` 一起提交：

`entity/PointJsonEntity.java`：

```java
private String fivePointJson;
private boolean freedomShowFence;
@Nullable private String geoFencesJson;
private Integer runAreaId;
private boolean useZip;
```

构造：`RunUploadHelper.java:305-318`，`runAreaId = OooOo.OooO().OooOOO()`（缺省 `-1`），
`geoFencesJson = OooOo.OooO().OooO0oO()`，`freedomShowFence = sportRecord.getFreedomElectronicFence() == 1`。
`FivePoint` 类体（`entity/database/FivePoint.java`）：`flag,id,isFixed,isPass,lat,lon,pointName,state,glon,glat,position`。
服务端是否重算 `isPass`/`validDis`：`unconfirmed`（无响应样本）。

---

## 6. 结束 → 上传：顺序与失败回退

### 6.1 主链（confirmed，ViewModel 版）

`mvi/sport/credit/CreditRunViewModel.java`：

```text
finishRun(needUpload)                     :1356
  └─ startUpload()                        :1189  网络检查 → sendEvent(Oooo000(0)) → uploadHelper.OooO0OO(...)
       └─ RunUploadHelper.OooO0OO(onTimeOk, onTimeError, onError)   :402
            └─ CommonApiManager.o000Oo0(getSystemTime)  →  GET api/v3/getserver/gmttime
                 onSuccess(Long serverMs)          RunUploadHelper$OooO00o:79-87
                   null           → onTimeOk     (:83)
                   |Δ| <= 5 分钟  → onTimeError  → "请修改为准确的北京时间后再上传" (:84)
                   else           → onError      → handleUploadFailed() (:85)
                 onError(...)     → onTimeOk     (:89)
       └─ onTimeOk = uploadToObs()        :1313
            └─ uploadHelper.OooO0O0(context, 1, mTotalTime, mTotalDis)  → Pair<UploadFormatEntity, RunDataEntity>  :158
            └─ uploadHelper.OooO0Oo(startTimeHour, runDataEntity, ok, err)  :410
                 └─ RunDataUploadManger.OooOOo(...)  → OBS 预签名 + PUT
                      ok  → uploadRecord(uploadFormatEntity)   :1251
                      err → handleUploadFailed()               :1347
       └─ onError = handleUploadFailed()  :1121
```

注意 `RunUploadHelper$OooO00o.onSuccess` 的分支名与语义是**反的**：
`this.OooO00o` 是 `onTimeOk`（因 `null` 触发），`this.OooO0O0` 是 `onTimeError`（因 `|Δ| <= 5 min` 触发），
`this.OooO0OO` 是 `onError`（因时间差过大触发）。调用点 `CreditRunViewModel.java:1316-1337` 三个实参顺序为
`uploadToObs / "请修改为准确的北京时间后再上传" / handleUploadFailed`，与上述绑定一致。
**结论**：时间同步失败**不会**阻塞上传（走 `onTimeOk`）；时间差过大才阻塞。

### 6.2 `uploadRecord` 与失败回退（confirmed）

`CreditRunViewModel.java:1251-1310`：

```text
uploadRecord(entity):  mUploadCount++
  └─ uploadHelper.OooO0o0(entity, onSuccess, onDuplicate, onError)     :497
       └─ body = HttpUtil.signRunRecord(entity, false)                 :204
       └─ POST api/v70260/runnings/save/record  (application/json)
  onSuccess(bean)  → recordHelper.OooO0OO(); sendEvent(上传成功 + 抽奖)  :1268-1274
  onDuplicate      → recordHelper.OooO0OO(); sendEvent(已完成但无抽奖)   :1276-1290
  onError          → handleUploadFailed()                              :1294-1310
handleUploadFailed(): sendEvent(Oooo000(mUploadCount > 1 ? 2 : 1))     :1121-1123
```

`RunUploadHelper$OooO0O0.onSuccess(GetDrawChanceBean)`（`:103-150`）：
`bean != null` 才走 `$onSuccess`；`bean == null` 走**去重回调**（服务端重投/已上传）。
这一点与 `docs/17 §2.5` 记录的"`10304` 视为已上传"是同一语义的两层实现（Presenter 层看错误码，ViewModel 层看空 bean）。

### 6.3 Presenter 版（`BaseRunPImpl`，旧链路，仍是可对照的第二实现）

`mvi/sport/BaseRunPImpl.java`：

```text
saveSportRecord()                    :2042
  if (mOnUpload) return;  if (!网络) showUploadFailed(true)
  else uploadScore() / uploadFailed()
uploadScore()                        :2588   mOnUpload = true; showUploadDialog(0); emitSenseData()
emitSenseData()                      :1298   → CommonApiManager.o000Oo0(new OooO00o())   // GET gmttime
  OooO00o.onSuccess(Long l)          :298-320
     |Δ| <= 5 min → uploadObs()  ;  else showHandleNetworkTime()
  OooO00o.onError                    :322-325  → uploadFailed()
uploadObs()                          :2415
  RunDataUploadManger.OooOOo(hourStart, runDataEntity, ok, err)
    ok  → "SessionId 回来了" → uploadRecord()      :2578
    err → getUploadObsError(msg, code, startTime, entity) → CommonApiManager.o000OO00(...)  :876
getSaveSportRecord(RequestBody)      :870      getFaceRecord() + CommonApiManager.o0000Oo0(...)
  onError: 10304 → uploadSuccess(null) + dismissUploadDialog
           "验证签名失败" → signRunRecord2(entity, sportType == 3) → uploadSing(sign, uuid)
           其它 → showUploadDialog(mUploadCount > 1 ? 2 : 1)          :376-390
uploadSing(originalSign, uuid)       :1024     → POST api/runnings/upload/originalSign
uploadSuccess(bean)                  :2598     removeSportRecord() + MainDataEvt(true)
```

`RunDataUploadManger.OooOOo(startTime, recordEntity, success, failure)`（`core/rundata/RunDataUploadManger.java:386`）：

- `$uploadUUID$1` 的逻辑（同文件 `:306-330` 一带）：若 DAO 已存在同 `uuid/uid` 的行且 `OooOOO()`（已上传标记）为真 →
  直接 `function3.invoke("")` 返回，**不重复 PUT**；
- 否则 `OooO0oO(entity)` 置"上传中"，执行 OBS；
- 成功 → `OooOooO(true)` + `update(entity)` + 成功回调；失败 → `OooOooO(false)` + `update(entity)` + 失败回调。

### 6.4 OBS 细节（confirmed）

`manager/ObsClient.java`：

- `OooOOOO(Map, String, byte[], String, Function1, String, Function1, cont)`（`:112`） = 预签名 PUT 入口；
- `$uploadStartTimeRunData$2`：`CommonApiManager.o0ooOO0(..., "iydsj-hbase-hot", key, "Put", "text/plain", null, 16, null)`（`:68`）
  → `POST api/obs/temporary/url`（`net/CommonServer.java:473`）；
- PUT 目标：`"https://iydsj-hbase-hot.obs.cn-east-3.myhuaweicloud.com/" + key`（`:151`），
  `Content-Type: text/plain`（`:160`）；
- `key = "<type>/<startTime>/<uuid>.json"`（`$uploadStartTimeRunData$2` 构造，docs/17 §2.3 已核）。

### 6.5 `allLocJson` 到底能不能为空（confirmed：按设计就是空）

`mvi/sport/helper/RunUploadHelper.java:248`：

```java
uploadFormatEntity.setAllLocJson("");
```

`UploadFormatEntity.java:15` 声明 `private String allLocJson;`，`getAllLocJson()` 在 `:66`。
`allLocJson` 在 `buildUploadData`（`RunUploadHelper.java:196-390`）里**只被赋成 `""`**，没有任何其它写点。

轨迹的唯一去处是 `RunDataEntity`：
`:238` `LocJsonEntity(false, gson.toJson(locList))` → `:293` `gson.toJson(locJsonEntity)` → 写文件（`OooOOoo(context, uuid, json)`）
→ OBS payload（`core/o0OO00O.java` 的 gzip+Base64 逐值编码，docs/17 §2.3）。

所以 `save/record` 正文里 `allLocJson` 为空**是原版行为，不是 bug**。
但服务端是否要求 OBS 对象先存在（即 `save/record` 会不会去读 `<type>/<startTime>/<uuid>.json`）——`unconfirmed`。
从客户端顺序看，OBS 成功是 `save/record` 的**前置**（`uploadToObs().ok → uploadRecord()`），
且 OBS 失败时**不会**继续 `save/record`，只会 `handleUploadFailed()`。

### 6.6 另一条相关路径：`RunUploadHelper.OooO0Oo` 与 `BaseRunPImpl.uploadObs` 是同一入口

`RunUploadHelper.OooO0Oo`（`:410`）内部就是 `RunDataUploadManger.OooOOo(...)`，与 `BaseRunPImpl.uploadObs()`（`:2415`）
调的是同一个管理器方法。两个 UI 架构（旧 Presenter / 新 ViewModel）共用同一条上传实现，差别只在回调节点。

---

## 7. 签名：`signRunRecord` / `signRunRecord2` / `UploadSignEntity`

`core/HttpUtil.java`：

```java
:199 signExerciseRunRecord(e)        → setSignature(OooO0oO(map))
:204 signRunRecord(e, z)  { Map m = new UploadSignEntity(e).OooO00o(); if (z) m.put("roomId", e.getRoomId());
                            e.setOriginalSign(o00O00O.OooO0oO(m));   // 无盐：排序 k=v& 串
                            e.setSignature(o00O00O.OooO0oO(m));      // 带盐：MD5(串 + salt5)
                            return gson(e); }
:220 signRunRecord2(e, z) { ... e.setSignature(o00O00O.OooO(map)); return signature; }
```

`core/o00O00O.java`：

| 方法 | 行 | 行为 |
| --- | --- | --- |
| `OooO(Map)` | `:23` | `OooO0o0(map, getSecretKey(5))` |
| `OooO00o(Map)` | `:27-46` | `Collections.sort`（**区分大小写**）拼 `k=v&…` |
| `OooO0O0(Map, salt)` | `:48-67` | `Collections.sort(..., compareToIgnoreCase)` 拼 `k=v&…` + **直接贴 salt** |
| `OooO0OO(String)` | `:69-95` | MD5 → 小写 hex |
| `OooO0o0(Map, salt)` | `:105-107` | `OooO0O0(OooOO0(map), salt)` |
| `OooOO0(Map)` | `:121-131` | 丢 `null` 值、丢键名 `equalsIgnoreCase("signature")` |

**`UploadSignEntity` 类体存在**（`analysis/jadx-entity/sources/.../entity/UploadSignEntity.java`，107 行），
`OooO00o()`（`:45-72`）用反射取 `getClass().getDeclaredFields()`，键名 = 字段名，值 = `String.valueOf(obj)`（String 直接放）。

**签名键集合（31 个，confirmed）**：

```text
address avgPower avgStepFreq calorie complete errorCode faceCheck geeToken getPrize goalId
policy selDistance selRunTime selectedUnid speed sportType startTime status stopTime themeId
totalAscent totalDis totalSteps totalTime uid unCompleteReason unauthorized useMobilityTools
uuid validDis validTime
```

（`z == true` 时额外 `roomId`；`signType == 3` 才为真。）
`OooOO0` 会丢掉所有 `null`——但 `OooO00o()` 里 `String.valueOf(null)` = `"null"`（字符串），
只有 `String` 类型字段若真是 `null` 才会被 `OooOO0` 丢弃（`obj != null` 检查）。即 `geeToken`/`address`/`uuid` 为 null 时**不进签名串**。

`signRunRecord` 与 `signRunRecord2` 的差别只在**是否回写 `originalSign`**：
前者两个都写，后者只写 `signature`。
`docs/17 §2.4` 的表格与代码一致（已逐行复核）。

> `docs/17 §6.5` 说"`UploadSignEntity` 类体缺失、无法离线复算 `signature`"——**不成立**，类体在 jadx-entity 产物里，
> 键集合与 `toString` 逻辑都可读。

### 7.1 `sportType` 与 `roomId`

`UploadSignEntity` 构造（`:74-106`）从 `UploadFormatEntity` 逐个字段拷贝，`roomId` **不在** `UploadSignEntity` 字段里，
是 `signRunRecord`/`signRunRecord2` 手工 `put("roomId", ...)`。

`RunUploadHelper.OooO0o0` 传的是常量 `false`（`:503`）：
`String strSignRunRecord = HttpUtil.signRunRecord(entity, false);`
所以 **ViewModel 上传链路永远不把 `roomId` 纳入签名**，即使 `sportType == 3`。
只有 Presenter 链路 `BaseRunPImpl` 在重签兜底里用 `getSportType() == 3` 动态决定（`docs/17 §2.4` 已记）。
同一记录经两条链路重传，签名输入可能不同 —— 原版既有问题。

### 7.2 重签兜底

`BaseRunPImpl.java:376-390`：服务端回 `"验证签名失败"`（字符串精确匹配）→
`signRunRecord2(getUploadEntity(), getSportType() == 3)` 得到新 `signature` →
`uploadSing(sign, uuid)`（`:1024`）→ `POST api/runnings/upload/originalSign`（`net/CommonServer.java:720`），
body `{uuid, originalSign}`，值实际是**带盐 `signature`**（命名与行为不一致，`docs/17` 已记）。

---

## 8. 与服务端返回结构相关的实体（本轮新增可读）

`analysis/jadx-entity/sources/com/zjwh/android_wh_physicalfitness/entity/`：

| 文件 | 关键内容 |
| --- | --- |
| `UploadSignEntity.java` | 31 字段 + 反射签名（§7） |
| `UploadFormatEntity.java` | 497 行，45+ 字段含 `allLocJson/fivePointJson/segmentJson/selDistance/validDis/validTime/originalSign/signature` |
| `RunRuleModel.java` | `minDistance`(:56)/`minRunTime`(:64)/`maxRunTime`(:60)/`minSteps`(:68)/`speedTop`(:84)/`speedBottom`(:80)/`stepTop`(:96)/`stepBottom`(:92)/`timeInterval`(:104)/`validTime`(:116) |
| `RunAreaModels.java` | `id/valid/name/fenceIds/select`，`OooO0O0()` = `id` |
| `LocJsonEntity.java` | `allLocJson:String` + `useZip:boolean` |
| `PointJsonEntity.java` | `fivePointJson/geoFencesJson/runAreaId/useZip/freedomShowFence` |
| `response/PointAndPrize.java` | `pointsResModels:List<FivePoint>` + `sportStartTime:long` |
| `database/FivePoint.java` | `flag/id/isFixed/isPass/lat/lon/pointName/state/glon/glat/position`，`position` 默认 `Config.InteractStyleType.RAIN` |
| `database/MyLocation.java` | 30 属性，含 `@SerializedName` 别名（`avgspeed`/`gaintime`/`totalDis`/`totalTime`/`locType`） |

---

## 9. `distance` 段的语义

`net/CommonServer.java:752-754`：

```java
@POST("/api/v560/get/{key}/distance/{distance}")
Object requestFivePoint(@Path("key") int i, @Path("distance") int i2, @Body @NotNull RequestBody requestBody, ...);
```

- `key` 在唯一调用点硬编码 `1`（`CommonApiManager$requestFivePoint$1.java:93/119`），**不是 roomId、不是用户 id**。
  无其它取值来源（`requestFivePoint(1, ...)` 两处都是字面量 1）。
- `distance` = `mDistance` = `RunRuleModel.minDistance`（§1.5）。`RunUploadHelper.java:258` 的
  `setSelDistance(runRuleModel != null ? runRuleModel.OooO0o() : 2000)` 是**上传实体的兜底 2000**，
  与起跑请求无关，两者共用 `minDistance` 字段但不同代码路径。
- 单位：`RunRuleModel.minDistance` 是 `int`，与 `selDistance`/`totalDis` 同源；
  `totalDis` 在 `UploadFormatEntity` 里是 `long` 且与 `mTotalDis`（米，`double`）同量级（`RunUploadHelper.java:251` `setTotalDis((int) dOooO0O0)`），
  `validDis` 同值。所以 `distance` 语义 = **米**（`confirmed（逻辑）`；服务端是否按米解释 `unconfirmed`）。
- 实测样例路径段是 `/2000`（`analysis/api/probe-out/.../09-p10-five-points.http.txt`），与"米"一致。

---

## 10. 动态观测：跳过（附原因）

任务允许"如果原 app 装了，只做只读观测"。

**实测结果**（设备 `0586D49041A00540`）：

```text
$ adb -s 0586D49041A00540 shell pidof com.zjwh.android_wh_physicalfitness
18104                                        ← 原 app 已安装且在跑（7.3.93/407）

$ frida-ps -D 0586D49041A00540
  （能列出进程，jailed 端点可用）

$ frida -f com.zjwh.android_wh_physicalfitness -D 0586D49041A00540 -l /dev/null
Failed to spawn: need Gadget to attach on jailed Android;
its default location is: /home/shizuku/.cache/frida/gadget-android-arm64.so

$ frida -p 18104 -D 0586D49041A00540 -q -e "console.log(Process.arch);"
Failed to attach: unable to connect to remote frida-server: closed
```

设备非 root，`/data/local/tmp/` 无 `frida-server*`，无 `su`。
spawn 需要 gadget（要推 `.so`），attach 需要 frida-server（要 root 或 gadget 注入）。
两者都要求**往设备写文件**，超出"只读观测"授权，且任务明确说不装东西。
→ **本节跳过**。观测脚本已写好备用：`/tmp/sw-run-hook.js`
（hook `okhttp3.Request$Builder.build`、`okhttp3.Response.isSuccessful`、`core.Utils.OooO0Oo(String)`、
`SportJniUtils.getSecretKey(int)`、`CommonApiManager.o000OoOO`、四个起跑 VM 的 `requestFivePoint(Z)`）；
一旦有 gadget 或 root，直接 `frida -U -f <pkg> -l /tmp/sw-run-hook.js` 即可拿到真实请求形状。

因此本文件所有"线上实际值"（`runAreaId` 实测、`distance` 实测、`sign` 实测）仍为 `unconfirmed`，
静态结论不受影响。

---

## 11. 复现命令

```bash
# 1) 取点调用点与 type 路由
grep -rn "o000OoOO(" analysis/jadx-business/sources --include=*.java
sed -n '76,124p' 'analysis/jadx-business/sources/com/zjwh/android_wh_physicalfitness/net/CommonApiManager$requestFivePoint$1.java'

# 2) sign 离线复算
python3 -I -c '
import hashlib
salt="2slhe02lsfiwowlcixisla_sls-_slaor"
p="/api/v560/get/1/distance/2000"
s=("https://run.gxapp.iydsj.com"+p).replace("https","http")
print(s); print(hashlib.md5((s+salt).encode()).hexdigest())'
# → http://run.gxapp.iydsj.com/api/v560/get/1/distance/2000
# → 45732c140c185c94e096316a297a6065

# 3) isValidPoint 反汇编
r2 -q -e scr.color=0 -a arm -b 64 -c "s 0x10e84; pd 90" analysis/libs/arm64-v8a/libswsport.so
r2 -q -e scr.color=0 -a arm -b 64 -c "px 8 @ 0x737b0" analysis/libs/arm64-v8a/libswsport.so   # 50.0f, 100.0f

# 4) bss 全局变量写入扫描（0 store）
python3 -I - <<'PY'
import struct
d=open("analysis/libs/arm64-v8a/libswsport.so","rb").read()
e_shoff=struct.unpack_from("<Q",d,0x28)[0]; e_sh=struct.unpack_from("<H",d,0x3a)[0]
e_shn=struct.unpack_from("<H",d,0x3c)[0]; e_shs=struct.unpack_from("<H",d,0x3e)[0]
sh=lambda i: struct.unpack_from("<IIQQQQIIQQ",d,e_shoff+i*e_sh)
st=sh(e_shs)[4]
nm=lambda o: d[st+o:d.index(b"\0",st+o)].decode()
text=[sh(i) for i in range(e_shn) if nm(sh(i)[0])==".text"][0]
addr,off,size=text[3],text[4],text[5]
T={0xbf84c,0xbf848}
sext=lambda v,b: v-(1<<b) if v>>(b-1) else v
pages={}; hits=[]
for i in range(0,size,4):
    pc=addr+i; w=struct.unpack_from("<I",d,off+i)[0]
    if (w&0x9F000000)==0x90000000:
        pages[w&0x1F]=(pc&~0xFFF)+(sext((((w>>5)&0x7FFFF)<<2)|((w>>29)&3),21)<<12); continue
    base=pages.get((w>>5)&0x1F)
    if base!=0xbf000: continue
    op=w&0xFFC00000; k=None; imm=None
    if op in (0xF9400000,0xF9000000): k="LDR64" if op==0xF9400000 else "STR64"; imm=((w>>10)&0xFFF)*8
    elif op in (0xB9400000,0xB9000000): k="LDR32" if op==0xB9400000 else "STR32"; imm=((w>>10)&0xFFF)*4
    elif op in (0xA9000000,0xAD000000): k="STP"; imm=sext((w>>15)&0x7F,7)*8
    elif op in (0xA9400000,0xAD400000): k="LDP"; imm=sext((w>>15)&0x7F,7)*8
    elif (w&0xFFE00C00)==0xB8000000: k="ST-unscaled"; imm=sext((w>>12)&0x1FF,9)
    elif (w&0xFFE00C00)==0xB8400000: k="LD-unscaled"; imm=sext((w>>12)&0x1FF,9)
    elif op in (0xFD000000,0xFD400000): k="STR/ LDR128"; imm=((w>>10)&0xFFF)*16
    if k and imm is not None and base+imm in T: hits.append((hex(pc),k,hex(base+imm)))
print([h for h in hits if h[1].startswith("ST")])      # []
from collections import Counter; print(Counter(h[1] for h in hits))
PY

# 5) 上传链
sed -n '1188,1360p' analysis/jadx-business/sources/com/zjwh/android_wh_physicalfitness/mvi/sport/credit/CreditRunViewModel.java
sed -n '400,520p' analysis/jadx-business/sources/com/zjwh/android_wh_physicalfitness/mvi/sport/helper/RunUploadHelper.java
sed -n '290,400p' analysis/jadx-business/sources/com/zjwh/android_wh_physicalfitness/mvi/sport/BaseRunPImpl.java
```

---

## 12. 本轮未确认项（明确列出，未写成结论）

1. **10137 的真实拒因**：`sign` 必错（已证），但 `runAreaId=0` / `uuid=""` / 伪造坐标是否也会被拒绝，
   以及服务端是否只校验 `sign` —— 需要一次带正确 `sign` 的受控请求（本轮不做写操作/不碰账号）。
2. **`api/v560/get/destinationRun/points` 线上是否 404**，以及 404 后 `RunEndStartViewModel.onError`
   的 UI 表现（`"获取终点失败"`）是否就是线上现状 —— 需要真实起跑，本轮跳过。
3. **定点跑"到达终点"到底由哪一套实现生效**：`RunEndPImpl.isAroundEnd()`（死调用）还是
   `CreditRunViewModel.isSportComplete()`（`policy==2` 恒 true）。
4. **服务端是否重算** `isPass` / `validDis` / `totalDis`，以及是否要求 OBS 对象先存在。
5. **`RunRuleModel.minDistance` / `minRunTime` 的实际下发值**（服务端配置，静态只知字段与兜底 2000/30s）。
6. `distance` 路由段的单位，服务端是否按米解释（静态只能证明客户端同源为米）。
