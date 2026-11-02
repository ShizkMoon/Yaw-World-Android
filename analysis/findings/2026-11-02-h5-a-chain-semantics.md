# H5：A 链（实时直传）五个字段的语义核对

日期：2026-11-02。**只读**任务，本文件是唯一产出；**未改任何生产代码**，§建议 里的行号是「如果改，改这里」。
证据 = `analysis/jadx-*/sources/`（dex 反编译）+ `client/app/src/main/`（现有实现）+ 既有报告（引用而不重复取证）。

记号：`B/` = `analysis/jadx-business/sources/com/zjwh/android_wh_physicalfitness/`，
`E/` = `analysis/jadx-entity/sources/com/zjwh/android_wh_physicalfitness/`，
`C/` = `client/app/src/main/java/com/campusrun/client/`。
强度：**confirmed** = dex 直接可见；**derived** = 由调用链/等式推出；**unverified** = 无静态证据。

A 链已由 H4 证明（已证，见 `2026-11-02-h4-upload-entry.md`）：
`CreditRunPIml.getSportRecord()`（`B/mvi/sport/CreditRunPIml.java:511-556`）→
`BaseRunPImpl.getUploadEntity()`（`B/mvi/sport/BaseRunPImpl.java:1380-1710`）→
`HttpUtil.signRunRecord(uploadEntity, false)`（`B/core/HttpUtil.java:204-218`）→ `save/record`。
B 链不可达，本报告不讨论它，也**不建议**把 `complete` / `unCompleteReason` / `selRunTime` 改成 B 链常量。

---

## §0 结论表

| Q | 官方值 / 来源 | 我们的值 / 来源 | 一致? |
| --- | --- | --- | --- |
| **Q1** `speed` 量纲 | **分/公里 × 1000**（整数）。中间量 `dOooO0o0 = (totalTime / ceil2_米(totalDis)) * 50 / 3` 是 **min/km**（`BaseRunPImpl.java:1451-1455`，backup 分支 `:1599-1603`，日志原文「配速」）；`setSpeed` 再 `(long)(setScale(2,HALF_UP)(d) * 1000)`（`E/entity/UploadFormatEntity.java:373-375`） | 同一公式同一取整：`paceMinutesPerKm`（`C/data/run/upload/RunReportBuilder.kt:474-479`，分母单位是米）+ `storedSpeed`（`:497-502`，`BigDecimal(pace.toString()).setScale(2,HALF_UP)` 后 ×1000 `toLong()`）。签名与正文共用同一个局部值（`:1002`、`:1298`）。测试钉死 7050/5000/3330（`client/app/src/test/.../RunReportBuilderTest.kt:1091-1103`） | ✅ 一致（derived，逐位相等）<br>6:30/km → 6500；6168 m/2609 s → 7050；289 m/27 s → 1560 |
| ↳ 被拒的那个包（0.3.0） | 同上 | 0.3.0 的 `speedMillis` 把**公里**当分母（`git show aae20d9:.../RunReportBuilder.kt:197-216`，且自注释写着 "milliseconds per kilometre … 7.05 m/s record stores 7047540"——单位与数值互相矛盾）⇒ 289 m/27 s → **1 551 720**（应 1560）、6168 m/2609 s → **7 047 540**（应 7050） | ⚠️ **该包是官方值的 1000 倍**。工作区已修（未提交）。**被拒并不能归因于它**，见 §对我们的影响 A |
| **Q2** `totalAscent` 输入集 | `locList = getLocList()`（`BaseRunPImpl.java:1408`）＝ `flag = timestamp AND count != -999 ORDER BY id`（`E/.../database/SportRecord.java:154-156`）。唯一排除的是收尾补写的合成总计行（`count = -999`，`BaseRunPImpl.java:2392`）。**被拒点不排除**：拒收只把 `type` 写 `-1`（`B/core/sport/OooOOO.java:529-532`），行照样落库（`:534-538`）。高度 = `MyLocation.bdA`（**米**，`E/.../MyLocation.java:31-32`）。算法 = 三数中位数包络 → `(int) max(max−min, 0)`（`B/core/o0000oo.java:13-40`） | `totalAscent(input.samples)`（`RunReportBuilder.kt:552-563`）：`build()` 传的是 `input.samples`（`:317`）＝ `run.samples` 全量（`RunUploadPacket.kt:185`），被拒样本也落盘且带 `rowType = -1`（`C/data/run/track/RunTrack.kt:249-253`、`:346-358`）。`bdAOf` 缺失→`0.0`（`:572-573`），`median3`（`:576-577`）已逐值验证与 dex 等价（216 组全等）。汇总与行内 `bdA`（`:848`）共用 `bdAOf`，不会自相矛盾 | ✅ 输入集相同、算法相同（derived）。⚠️ 残余：我们「无海拔」写 0.0 参与包络，混合场景会把爬升算高（与官方「AMap 非 GPS 点也给 0.0」的假设一致，但该假设未证） |
| **Q3** `avgStepFreq` / `totalSteps` | `totalSteps = Σ StepsPerTenSec(state==0).stepsNum`（`BaseRunPImpl.java:1433-1443`；`steps == null` → 0）；`avgStepFreq = totalTime == 0 ? 0 : Math.round((stepsNum * 60.0f) / totalTime)`（`:1444-1448`，float 域，`p048o00oOOo0/o00oO0o.java:18-23`）。**不是 10 秒行步频的平均**。分母 `totalTime` 是跑步计时，暂停不推进（`OooOOO.java:350-373`；暂停标志 `:386-389`） | `stepsNumOf` = `filter{state==0}.sumOf{stepsNum}`（`RunReportBuilder.kt:453-458`）；`avgStepFreq = Math.round((stepsNum * 60.0f) / duration.toFloat())`（`:302-315`，注释说明为何必须停在 float 域）；`duration` = `runDurationMillis/1000`（`:436-439`）←`RunSessionController.kt:708`←`accumulatedMillis`「不包含暂停区段」（`RunSessionState.kt:58-59`） | ✅ 一致（derived）。⚠️ 唯一差别：10 秒行为空时我们回退 `input.totalSteps`（`:457-458`），官方此时是 0；只影响 <10 s 的跑步与 0.3.0 旧记录 |
| ↳ 10 秒行 `state` | `StepsPerTenSec` 构造器写死 `state = 0`（`E/.../StepsPerTenSec.java:135`），全仓唯一改值点也写 0（`B/core/sport/OooO00o.java:136`） | 恒 0（`C/data/run/track/TenSecondRow.kt:31` 默认值） | ✅ 一致（confirmed） |
| **Q4** `validDis` / `validTime` | `validDis = (int) dOooO0O0`，与 `totalDis` 是**同一个局部量 `i`**（`BaseRunPImpl.java:1477-1478`、`:1499`；backup `:1647`）。`validTime = totalTime`（`:1500`）；`setTotalTime(long)` 本身也同时写 `validTime`（`E/.../UploadFormatEntity.java:417-420`） | `validDis = distance`、`validTime = duration`，`totalDis/totalTime` 用的就是同两个量（`RunReportBuilder.kt:1309/1311` 与 `:1318/1319`；签名 `:1009/1011` 与 `:1023/1024`） | ✅ 一致（derived） |
| ↳ `maxRunTime` / `minSteps` | A 链**从不赋值**：`grep setMaxRunTime\|setMinSteps` 在 `BaseRunPImpl` 零命中；写者只有室内（`B/mvi/indoor/ExerciseRunPImpl.java:351-352`、`o0OoOo0.java:162-163`）和室内记录初始化（`B/core/sport/Oooo000.java:118`，写的是 `SportRecordV2`）。`int` 默认 0（`E/.../UploadFormatEntity.java:29-30`），Gson 必发 `0`。签名实体 31 个字段里没有它们（`E/.../UploadSignEntity.java:10-40`） | 正文 `0`/`0`（`RunReportBuilder.kt:1280-1281`），`signFields` 不含这两个键（`:988-1025`，正好 31 项） | ✅ 一致（confirmed） |
| **Q5** `faceCheck` | `= this.checkStatus`（`CreditRunPIml.java:554`），`int` 字段默认 **0**（`BaseRunPImpl.java:112-113`）。人脸验证关闭 → 显式 `checkStatus = 0`（`:1550-1554`、`:1698-1702`；恢复分支 `:1265`）；开启 → 恢复时 `faceCheckState ? 1 : 2`（`:657`）、回调 `setFaceState`（`:2072-2074`）、协程（`BaseRunPImpl$uploadEntity$2.java:85`）。**正常跑步（无抽检）= 0** | 正文 `addProperty("faceCheck", 0)`（`:1270`），签名 `"faceCheck" to "0"`（`:994`） | ✅ 一致（confirmed）。前提是官方该场次「人脸验证关闭」——线上样本 `runFaceCheckConfigDTO` 全为 `null`（已证，见 `2026-11-02-upload-body-parity.md` §6.8） |
| ↳ `unauthorized` | `((allGranted(ACTIVITY_RECOGNITION, MANAGE_EXTERNAL_STORAGE) && granted(ACCESS_BACKGROUND_LOCATION)) ? 1 : 0) ^ 1`（`B/core/sport/OooOo.java:448`；权限表 `OooOo0o()` `:46-48` → `XxPermissionHelper.java:269-275`，`false` = 不含 CAMERA）。**建记录时算一次**，上传时读回（`OooOo.java:320-326` ← `CreditRunPIml.java:552`）。官方清单声明三个（`analysis/apktool/AndroidManifest.xml:95/105/107`）⇒ 权限齐 = **0**，缺任一 = **1** | 同一个式子（`C/data/run/upload/UploadPermissions.kt:38`），每次构包现查（`C/data/AppContainer.kt:159-164` → `:204` → `RunUploadPacket.kt:211`）。但本清单只声明 `ACTIVITY_RECOGNITION`（`client/app/src/main/AndroidManifest.xml:24`），缺另两个 ⇒ **恒 1** | ⚠️ **不一致**（我们恒等于「三权限不齐」分支）。0.3.0 发的是字面 `0`（`git show aae20d9:...RunReportBuilder.kt:411`、`:482`），P14 后改成按实况算——**注意 `upload-body-parity.md` §2:195 / §4.8 的「我们恒 0」已过期** |

**一句话**：Q1 当年是**真致命**（量纲差 1000 倍），现已与官方逐位相等；Q2/Q3/Q4/Q5-faceCheck 全部一致；
唯一仍开口的是 **Q5-`unauthorized`（我们恒 1，官方常规设备 0）**。

---

## §Q1 `speed`：完整展开

### 1.1 官方算的是什么（confirmed）

```java
// BaseRunPImpl.java:1429
dOooO0O0 = o00O0OO.OooO0O0(totalDis, this.mTotalDis);                 // max(,)   ← 米
// :1430-1432
if (totalTime <= o00OoO0o.OooO0OO.OooO0o0()) { totalTime = this.mTotalTime; }   // 阈值 30 s
// :1451-1455
if (dOooO0O0 > 0.0d) {
    dOooO0o0 = ((totalTime / AppExtendKt.OooO0o0(dOooO0O0)) * ((double) 50)) / ((double) 3);
} else { dOooO0o0 = 0.0d; }
AppExtendKt.OooOo("配速 " + dOooO0o0);                                   // 官方日志自己叫它「配速」
```

逐项定单位：

| 量 | 单位 | 依据 |
| --- | --- | --- |
| `totalTime` | **秒** | `mTotalTime` ← `timeChanged(long)`（`BaseRunPImpl.java:2278-2280`）← 计时器 `OooOOO.java:364-366` 每秒 +1 |
| `dOooO0O0` | **米** | `o00O0OO.OooO0O0(double,double)` = `Math.max`（`p052o00oOooO/o00O0OO.java:20-22`）；被 max 的 `this.mTotalDis` 由 `distanceChanged` 写入（`BaseRunPImpl.java:1155-1159`），累计单位米 |
| `AppExtendKt.OooO0o0(d)` | 入参**米**，只做「厘米取整」 | `new BigDecimal(String.valueOf(ceil(d*100)/100)).setScale(2, HALF_UP)`（`B/core/AppExtendKt.java:190-192`）——没有 ×/÷1000 |
| `50 / 3` | 换算系数 | `1000/60`：`(秒/米)·(1000/60) = (秒/60)/(米/1000) = 分/公里` |
| `dOooO0o0` | **分钟/公里** | 上面三项合成 |

### 1.2 setter 把它变成什么整数（confirmed）

```java
// E/entity/UploadFormatEntity.java:373-375
public void setSpeed(double d) {
    this.speed = (long) (AppExtendKt.OooOooO(d, 2) * 1000.0d);
}
// B/core/AppExtendKt.java:425-427
public static final double OooOooO(double d, int i) {
    return new BigDecimal(String.valueOf(d)).setScale(i, 4).doubleValue();   // 4 = HALF_UP
}
```

⇒ 正文 `speed` 的整数单位 = **min/km × 1000**（千分之一分每公里）。两步取整：
①`setScale(2, HALF_UP)`（十进制字符串构造，不是二进制近似）→ ②乘 1000 → ③`(long)` 截断。
`(long)` 对 `double` 截断的 IEEE754 隐患见 §1.5。

### 1.3 数值例子

| 场景 | totalTime / totalDis | 原始 pace | round2 | 正文整数 |
| --- | --- | --- | --- | --- |
| 教科书 6:30/km | 390 s / 1000 m | 6.5 | 6.50 | **6500** |
| 5:00/km | 300 s / 1000 m | 5.0 | 5.00 | **5000** |
| 3:20/km | 60 s / 300 m | 3.33333… | 3.33 | **3330** |
| 真机记录 | 2609 s / 6168 m | 7.049827 | 7.05 | **7050** |
| 被拒那个包（0.3.0 实际发的） | 27 s / 289 m | 1.557093 | 1.56 | **1560** ← 实际发了 **1 551 720** |

（`analysis/findings/2026-11-01-save-record-10000.md` 里那句「speedMillis = 毫秒每公里」是错的：
`(分/公里)×1000` 是「千分之一分每公里」，不是毫秒/公里；数值 1551720 两者都能对上，但语义只有前者成立——
因为官方报文的 `speed` 字段类型是 `long`、来自 `setSpeed(double)`。）

### 1.4 同一个仓库里另外三处「speed」不是同一个量

| 位置 | 粒度 | 单位 | 依据 |
| --- | --- | --- | --- |
| 正文 `UploadFormatEntity.speed` | 整场 | **min/km × 1000**（long） | `UploadFormatEntity.java:373-375` |
| 行 `MyLocation.speed` | 逐点 | **min/km**（double，**不** ×1000） | `OooOOO.java:184-194`（`Oooo0oo`：`毫秒 / (ceil2(米) * 60)` = 分/公里），写入 `:517` |
| 行 `MyLocation.avgSpeed` | 逐点 | **m/s**（`50/(3·min/km)`） | `OooOOO.java:173-178`（`Oooo0OO`），写入 `:516` |
| `SpeedPerTenSec.distance` | 每 10 秒 | **该窗口的 Δ距离（米）**，根本不是速度 | `OooOOO.java:659-667` |

我们行内两列已按此分开：`rowPaceMinutesPerKm`（`RunReportBuilder.kt:513-514`，委托 `TrackMath`）、
`rowAvgSpeedMetersPerSecond`（`:521-522`，`50/(pace*3)`，注释强调「必须用未取整的原始 pace」），
写入点 `:843`（avgSpeed）与 `:908`（speed）。

**10 秒行与正文无关**：A 链把两个数组都设成空
（`setStepsPerTenSec(OooOO0O())`/`setSpeedPerTenSec(OooOO0O())`，`BaseRunPImpl.java:1484-1485`），
它们只进 OBS 信封的 `step_freq_json`/`speed_json`（`E/entity/rundata/RunDataEntity.java:59-67`；
我们写 `RunReportBuilder.kt:599-600`）。所以「10 秒行的 speed 是什么单位」对 `save/record` 没有影响。

### 1.5 我们的实现（逐位对齐）

```kotlin
// RunReportBuilder.kt:474-479
fun paceMinutesPerKm(distanceMeters: Double, durationSeconds: Long): Double {
    if (distanceMeters <= 0.0 || durationSeconds <= 0L) return 0.0
    val metres = ceil(distanceMeters * 100.0) / 100.0
    if (metres <= 0.0) return 0.0
    return (durationSeconds / metres) * 50.0 / 3.0
}
// :497-502
fun storedSpeed(distanceMeters: Double, durationSeconds: Long): Long {
    val pace = paceMinutesPerKm(distanceMeters, durationSeconds)
    if (pace <= 0.0) return 0L
    val rounded = BigDecimal(pace.toString()).setScale(2, RoundingMode.HALF_UP)
    return (rounded.toDouble() * 1000.0).toLong()
}
```

- 分母是**米**、`ceil2` 到厘米、`50/3` 在线性乘除的**最后**（`(t/m)*50/3` 与 `(t/m)*(50/3)` 在双精度下
  只在末位有 ulp 级差异，而下一步就是 `setScale(2, HALF_UP)`，容差 ≥5e-3）。
- `BigDecimal(pace.toString())` 与 dex 的 `BigDecimal(String.valueOf(d))` 同一条构造路径 ⇒ 同 round2。
- 正文 `addProperty("speed", speedStored)`（`:1298`）与签名 `"speed" to speedStored.toString()`（`:1002`）
  用的是**同一个局部值**（`build()` 里只算一次，`:318`），物理上不可能分叉。
- 测试：5000 / 3330 / 7050 与两条零边界（`RunReportBuilderTest.kt:1091-1103`）。

**一个端点计算问题（delta，不是偏差）**：零点几秒的计时差会被公式放大 1000 倍（`t/m` 再 ×`50/3`、再 ×1000）。
例如 289 m 跑 27 s vs 28 s：1560 vs **1618**。所以「官方值」必须按**同一个 `totalTime`/`totalDis`** 比，
跨包比较 `speed` 没有意义。我们的 `distanceOf`（`:1325`）与官方 `max(totalDis, mTotalDis)` 同源
（两边都是「数据库里程」，见 `RunSessionController.kt:709` 的 `distanceMeters`），不会出现「一边取行末累计、
一边取 GPS 累加」的错位。

**残余（unverified，量级 ≤1，两边同病）**：`setScale(2)` 之后 `×1000` 在 IEEE754 下可能落在 `N.999…`
（如 2.01 min/km → `2009.9999999999998`），`(long)` 截断成 2009。这**不是我们的偏差**——dex 是同一段代码同一语义
（Kotlin `toLong()` 与 Java `(long)` 都是向零截断）。**不要**把它「修」成 `round()`：那才会制造不一致。

---

## §Q2 `totalAscent` 的输入集

### 2.1 `locList` 是什么（confirmed）

```java
// E/.../database/SportRecord.java:154-156
public List<MyLocation> getLocList(DbManager dbManager) throws DbException {
    return dbManager.selector(MyLocation.class)
        .where("flag", "=", Long.valueOf(this.timestamp))
        .and("count", "!=", -999)
        .orderBy("id").findAll();
}
```

- 唯一排除项 `count = -999` = 收尾补写的**合成总计行**（`BaseRunPImpl.java:2386-2396`：
  `setTotalTime(mTotalTime)`、`setTotalDis(mTotalDis)`、`setCount(-999)`），不是轨迹点。
- **被拒点没被排除**：`OooOOO` 对每次回调都 `saveBindingId(myLocation)`（`:538`）；
  判无效时只是 `iOoooOOO = -1`（`:529-532`）→ `setType(-1)`（`:534`）。行仍在表里 ⇒ 仍在 `locList` 里。
- 起跑行（`type = 5`）、恢复基线行（`:518-522`）、收尾行也都在。

### 2.2 算法（引用既有结论）

三数中位数包络 → `(int) max(max − min, 0)`（`B/core/o0000oo.java:13-40`；中位数 `OooO0O0(a,b,c)` `:42-50`）。
逐行结论已证（见 `2026-11-02-upload-body-parity.md` §2 `totalAscent` 行、§4.4），本报告只补输入集与该行的等价性：
我按 6 个取值枚举全部 216 组 `(prev, cur, next)`（含负数/小数），我们 `median3` 与 dex 分支**逐一相等**。

### 2.3 我们传的是什么（derived）

```kotlin
// RunReportBuilder.kt:552-563
fun totalAscent(samples: List<TrackSample>): Int {
    if (samples.size < 2) return 0
    val altitudes = samples.map(::bdAOf)
    val envelope = altitudes.mapIndexed { index, current ->
        val previous = altitudes.getOrNull(index - 1) ?: current
        val next = altitudes.getOrNull(index + 1) ?: current
        median3(previous, current, next)
    }
    return ((envelope.maxOrNull() ?: 0.0) - (envelope.minOrNull() ?: 0.0)).coerceAtLeast(0.0).toInt()
}
```

- `build()` 传 `input.samples`（`:317`）← `run.samples`（`RunUploadPacket.kt:185`）← `RunTrack` 的**全部**样本
  （被拒样本 `addRow(sample, TrackSample.TYPE_REJECTED)`，`C/data/run/track/RunTrack.kt:353/358/368/398`）。
  `RunTrack.kt:249-253` 的注释也是按 `getLocList` 不过滤 `type` 写的。⇒ 输入集同构。
- 高度字段对得上：官方 `bdA` = AMap `getAltitude()`（**米**，double，`E/.../MyLocation.java:31-32`）；
  我们 `TrackSample.altitudeMeters` = `Location.getAltitude()`（`C/data/location/AndroidLocationSource.kt:294`，
  `GeoPoint.kt:22`，拿不到时 `NaN`）→ `bdAOf` 写 `0.0`（`:572-573`）。
- 汇总与行内共用 `bdAOf`（`:554` 与 `:848`）⇒ 「行里 0、汇总却忽略它」这种矛盾结构上不会发生。

### 2.4 唯一残余

混合场景（真实海拔 30 m 的点 + 若干 `NaN→0` 的点）：包络下界被拉到 0，`totalAscent` 虚高约 30 m。
官方 `bdA` 恒有值（0 或真实值），没有「缺失」这个状态。**建议维持现状**（见 §建议 2），
因为「跳过 NaN」会让行内 `bdA`（0.0）与汇总（忽略）分叉，而官方没有这个分支。

---

## §Q3 `avgStepFreq` / `totalSteps`

### 3.1 官方（confirmed）

```java
// BaseRunPImpl.java:1433-1448
if (steps != null) {
    stepsNum = 0;
    for (StepsPerTenSec s : steps) { if (s.getState() == 0) stepsNum += s.getStepsNum(); }
} else { stepsNum = 0; }
if (totalTime == 0) { iOooO0O0 = 0; }
else { iOooO0O0 = o00oO0o.OooO0O0((stepsNum * 60.0f) / totalTime); }   // Math.round(float)
```

- **不是**「10 秒行步频的平均」，而是「总步数 / 总跑步秒 × 60」，一次算完。`derived`。
- 分母 `totalTime`：计时器每秒 `OooO0oo++` 后 `timeChanged(j2)`（`OooOOO.java:364-366`）；
  暂停时入口第一件事 `if (!this.OooO0o0) return;`（`:350-359`），暂停标志由 `OooOO0O` 写 `:388`。
  ⇒ **暂停时间不进分母**（confirmed）。
- `state == 0` 过滤在实时路径恒为真（构造器写死 0，`E/.../StepsPerTenSec.java:135`；唯一改值点写 0，
  `B/core/sport/OooO00o.java:136`），但不能去掉：分析段会重写行表，过滤保证口径不变。

### 3.2 我们（derived）

```kotlin
// RunReportBuilder.kt:302-315
val avgStepFreq = if (duration > 0L) {
    Math.round((stepsNum * 60.0f) / duration.toFloat())
} else { 0 }
// :453-458
private fun stepsNumOf(input: RunReportInput): Int =
    input.stepsPerTenSec
        .filter { it.state == 0 }
        .sumOf { it.stepsNum }
        .takeIf { input.stepsPerTenSec.isNotEmpty() }
        ?: input.totalSteps
```

- 同式、同 float 域（`:303-314` 的注释解释了为什么不能用 `Long` 做分母：会提升成 Double，走到
  `Math.round(double)` 重载）。`stepsNum` 只算一次、`totalSteps` 与 `avgStepFreq` 共用（`:301`、`:309`）。
- 分母 `duration` 同口径：`runDurationMillis` ← `SavedRun.durationMillis = final.accumulatedMillis`
  （`RunSessionController.kt:708`），`RunSessionState.kt:58-59`「Run time accumulated up to the last pause;
  excludes paused spans」。
- 10 秒行 `state` 恒 0（`TenSecondRow.kt:31`）⇒ 过滤前后同值。

### 3.3 唯一差别（有意为之）

`stepsPerTenSec` 为空 → 我们回退 `input.totalSteps`，官方给 0。影响两条路：①<10 s 的跑步；
②0.3.0 时期没落 10 秒行的旧记录。第 ② 条是主动保留的（否则重传签 0 步）。

---

## §Q4 `validDis` / `validTime` / `maxRunTime` / `minSteps`

```java
// BaseRunPImpl.java:1476-1500（backup 分支 :1624-1648 同形）
uploadFormatEntity.setTotalTime(totalTime);            // :1476
int i = (int) dOooO0O0;                                // :1477
uploadFormatEntity.setTotalDis(i);                     // :1478
uploadFormatEntity.setSpeed(dOooO0o0);                 // :1479
uploadFormatEntity.setTotalSteps(stepsNum);            // :1482
uploadFormatEntity.setAvgStepFreq(iOooO0O0);           // :1483
...
uploadFormatEntity.setValidDis(i);                     // :1499 ← 同一个 i
uploadFormatEntity.setValidTime(totalTime);            // :1500
```

| 键 | 官方 | 我们 | 判定 |
| --- | --- | --- | --- |
| `validDis` | `(int) max(行末累计 totalDis, mTotalDis)`，与 `totalDis` 同一变量 | `distance` = `distanceOf(input)`（`:297`），与 `totalDis` 同一变量（`:1309`/`:1318`） | ✅ derived 等价 |
| `validTime` | `totalTime` | `duration` | ✅ derived 等价；`setTotalTime` 自己也写 `validTime`（`E/.../UploadFormatEntity.java:417-420`），两条路径同值 |
| `maxRunTime` | A 链**从不赋值** → `int` 默认 0（`:29`）；写者只有室内（`ExerciseRunPImpl.java:351`、`o0OoOo0.java:163`）与室内记录初始化（`Oooo000.java:118`，写 `SportRecordV2`） | 正文 `0`（`:1280`），签名不含 | ✅ confirmed |
| `minSteps` | 同上（`:30`；写者 `ExerciseRunPImpl.java:352`、`o0OoOo0.java:162`、`Oooo000.java:119`） | 正文 `0`（`:1281`），签名不含 | ✅ confirmed |

两点备忘：

1. primitive `int` 非 null ⇒ Gson **一定发**这两个键，值 0。我们确实写了。
2. 它们**不在签名里**：`UploadSignEntity` 31 个字段（`E/.../UploadSignEntity.java:10-40`）没有它们；
   我们的 `signFields`（`RunReportBuilder.kt:988-1025`）正好 31 项、同样不含。

---

## §Q5 `unauthorized` 与 `faceCheck`

### 5.1 `unauthorized` 的完整实现（confirmed）

```java
// B/core/sport/OooOo.java:448（建 SportRecord 时算一次）
this.OooO00o.setUnauthorized(
    ((XxPermissionHelper.OooO00o(MyApplication.OooOOo(), Arrays.asList(OooOo0o()))
      && XxPermissionHelper.OooO0O0(MyApplication.OooOOo(), "android.permission.ACCESS_BACKGROUND_LOCATION"))
     ? 1 : i8) ^ 1);          // i8 = 0
```

| 环节 | 事实 | 依据 |
| --- | --- | --- |
| `OooOo0o()` | `XxPermissionHelper.OooO0oO(false).toArray()` = `["ACTIVITY_RECOGNITION", "MANAGE_EXTERNAL_STORAGE"]` | `OooOo.java:46-48` → `XxPermissionHelper.java:269-275` |
| `OooO00o(Context, List)` | 「全部授予」：`OooOO0(names)` 过滤掉未使用的 body 权限后，`OooOO0.OooO(context, list)` | `XxPermissionHelper.java:217-222`；过滤 `:284-300`；谓词 `XxPermissionHelper$toPermissions$1.java:18-22` → `OooO0OO` 判 `BODY_SENSORS*` 集合（`:25`） |
| `OooO0O0(Context, String...)` | 同上，varargs 版 | `:224-229` |
| `ACCESS_BACKGROUND_LOCATION` 能否被解析 | 能，权限名 switch 有分支 | `:193-197` |
| 返回值 | 三权限全齐 → `1 ^ 1 = 0`；缺任一 → `0 ^ 1 = 1`。**只有两个分支** | `:448` |
| 消费 | 建记录时算一次 → `OooOo.OooOooo()`（`:320-326`，记录空时返回 0）← `CreditRunPIml.java:552` | confirmed |

我们：同一式子（`C/data/run/upload/UploadPermissions.kt:38`），`SIGNED` 三个权限（`:25-29`），
每次构包现查（`C/data/AppContainer.kt:159-164`，注入点 `:204`）。**输入不同**：本清单只声明
`ACTIVITY_RECOGNITION`（`client/app/src/main/AndroidManifest.xml:24`），另两个未声明 ⇒ `checkSelfPermission`
永远 DENIED ⇒ **恒 1**。官方在「三权限齐全」的设备上发 0。

两个旧结论要更正引用：
- `2026-11-02-upload-body-parity.md` §2:195 / §4.8 写「我们恒 0 …… 两端同值」——**已过期**（P14 之前）。
- 0.3.0 发的是字面 0（`git show aae20d9:.../RunReportBuilder.kt:411`、`:482`）。
  **`UploadPermissions.kt` 目前仍是未跟踪文件**（`git status` 显示 `??`）⇒ 这个改动还没进任何提交。

### 5.2 `faceCheck`（confirmed）

| 场景 | 官方值 | 依据 |
| --- | --- | --- |
| 人脸验证**未开启**（线上样本全是这种） | **0** | `this.checkStatus = 0`：`BaseRunPImpl.java:1550-1554`（正常收尾）、`:1698-1702`（catch 分支）、`:1265`（恢复）；字段默认 0（`:112-113`） |
| 开启且通过 / 待抽检 | 1 | `faceCheckState ? 1 : 2`（`:657`）、`setFaceState`（`:2072-2074`） |
| 开启且未通过 | 2 | 同上 |
| 抽检结果异步到达 | 协程写 1/2（`BaseRunPImpl$uploadEntity$2.java:85`），**本包已带旧值发出** | derived |

正文写入 `CreditRunPIml.java:554` `setFaceCheck(this.checkStatus)`。正常跑步 = 0 = 我们（`:1270`、`:994`）。

---

## §对我们的影响

### A. 可能参与 `-10000` 的

| 项 | 现状 |
| --- | --- |
| **Q1 正文 `speed`** | 被拒的那个包（0.3.0）发的是官方值的 1000 倍（289 m/27 s：**1 551 720** vs 1560）。工作区已修。**但不能据此认定 `-10000` 是它**：`-10000` 是服务端**兜底码**（`2026-11-01-save-record-10000.md` §3 已归类），而 1 551 720 min/km ≈ 64 km/h 这种骇人的配速，更可能触发的是**成绩合理性**判定而不是兜底；且 0.3.0 的包**同时**有 `complete` 硬编 `true`、缺 `segmentJson` 键、`totalAscent=0` 三处偏差（已证，见同一报告 §0），无法把归因单独挂在 `speed` 上。**unverified**。 |
| **Q5 `unauthorized = 1`** | 仍是差异。官方在常规已授权设备上发 0；我们发 1 是**真的**（清单确实缺权限），不是编造。服务端是否读它、读了做什么，无静态证据。**unverified**。 |
| 其余（Q2/Q3/Q4/Q5-faceCheck） | 本次核对后可按这几个字段排除量纲级偏差。剩余差异只在「<10 s / 旧记录 / 混合海拔」边界上。 |

`-10000` 的其它已知成因（`complete`、`segmentJson`、`fivePointJson` 形状）属 H4/10000 报告范围；
按本任务约束，**不建议**把它们改成 B 链常量。

### B. 只影响成绩展示

- `totalAscent` 在混合海拔场景可能虚高（`NaN→0` 拉低下界）。
- `totalSteps` 在无 10 秒行时回退 `input.totalSteps`。
两者都不改签名集合，也不改变 `save/record` 的必填形状。

### C. 无影响

- 行内 `speed`/`avgSpeed`（min/km、m/s）、10 秒行两个数组（只进 OBS 信封）、`maxRunTime`/`minSteps`（恒 0）、
  `faceCheck`（恒 0）。

---

## §建议（只写「改哪一行、改成什么」，本轮**不动手**）

1. **Q1：不要动。** `RunReportBuilder.kt:474-479` / `:497-502` 已与 dex 逐位一致，测试钉死（`RunReportBuilderTest.kt:1091-1103`）。
   特别注意**不要**把 `(rounded.toDouble() * 1000.0).toLong()` 改成 `Math.round(...)`：dex 就是截断。
2. **Q2：维持现状。** 若一定要区分「缺海拔」与「海拔 0」，改动点在 `RunReportBuilder.kt:552-554`（把 `samples.map(::bdAOf)`
   换成 `samples.mapNotNull { it.altitudeMeters.takeIf(Double::isFinite) }`），但这样行内 `bdA`（`:848` 的 0.0）与汇总口径分叉，
   与官方（全量参与包络）不同 ⇒ **不推荐**。
3. **Q3：维持现状。** 严格对齐的话删 `RunReportBuilder.kt:457-458` 的 `?: input.totalSteps` 两行，但 0.3.0 旧记录会签 0 步 ⇒ 不建议。
4. **Q5 `unauthorized`：二选一。**
   - (a) **维持现状（恒 1）**——推荐。本客户端不依赖全盘存储/后台定位也能跑，为一个 `unauthorized=0` 去要两个高危权限不划算。
     `AppContainer.kt:154-157` 的注释（「本机恒为 1 …… 官方在同样的清单下也是 1，这就是对齐」）结论正确。
   - (b) 想让值按实况变成 0/1：在 `client/app/src/main/AndroidManifest.xml:24` 之后补
     `<uses-permission android:name="android.permission.MANAGE_EXTERNAL_STORAGE"/>` 与
     `<uses-permission android:name="android.permission.ACCESS_BACKGROUND_LOCATION"/>`，并在开跑前**真的**申请
     （`MANAGE_EXTERNAL_STORAGE` 需要 `ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION` 跳系统设置，否则永远 granted 不了）。
     代码一行不用改。**若只声明不申请 ⇒ 仍是 1，且多两个永不满足的权限**。
5. **文档（非代码）**：`2026-11-02-upload-body-parity.md` §2:195 / §4.8 / §5:249 的「我们恒 0」已被 P14 取代，
   建议改为「按实况算，本清单下恒 1」。本轮按「只写一份报告」的约束**没有改它**。

---

## §未证实清单

1. **服务端如何用 `speed`**：是否校验、与谁比（行内配速？`totalDis/totalTime` 反算？）、越界是否 → `-10000`。无静态证据。
2. **`-10000` 的确切成因**仍未证。本次只能确认：`speed` 量纲问题**真实存在过**（0.3.0）、现已修；
   其余四问不再有量纲级偏差。要继续缩小范围需要一份**修复后**的包被接受的样本，或服务端错误日志。
3. **服务端是否读 `unauthorized`**、读 `1` 是否降级/拒收。
4. **`locList` 是否真的等于「每一次定位回调」**：我只证到「构造出的 `MyLocation` 都会落库」；
   更上游（`PluginableLocationManager`）写库前是否丢弃部分回调没有逐行核。若有丢弃，我们的 `samples` 基数与
   `locList` 可能不同，`totalAscent` 的边缘会移动。
5. **`AMapLocation.getAltitude()` 在非 GPS 点是否恒 0.0**：`bdA` 是原值 double，我们据此把 0 当「缺失哨兵」。
   若 AMap 给别的值，§Q2 的「同值」结论要重开。
6. **`checkStatus` 的异步窗口**：`BaseRunPImpl$uploadEntity$2.java:57-86` 在实体返回**之后**才写 1/2；
   开启人脸验证的场次，本包 `faceCheck` 可能是旧值。官方自己有此时序，我们（无抽检）不涉及，仅登记。
7. **`totalSteps` 回退对旧记录的影响**：取决于服务端是否用 `totalSteps` 反推展示步频，无样本可比。
8. **`speed` 的 IEEE754 截断**（§1.5）：两边同段代码 ⇒ 不构成偏差，但「服务端是否用十进制回读再比对」无证据。
