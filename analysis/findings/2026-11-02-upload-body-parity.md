# `save/record` 正文（`UploadFormatEntity`）与官方实时路径逐键对账（2026-11-02）

只读分析。本文只比对**正文 45 个键**（`bodyOf` 的 `addProperty`）在「我们」与「官方实时路径」
之间的取值来源与数值口径；行（`allLocJson` 里的 10 秒行、`segmentJson` 内容）已在
`2026-11-01-save-record-10000.md` §3.3.1、`2026-11-02-step-distance.md`、`2026-11-02-queue-num.md`
对完，这里不重复。时序（`gmttime`→凭证→PUT→`save/record`）见 `2026-11-02-upload-timing.md`；
`-10000` 现有证据见 `2026-11-01-save-record-10000.md` §2、§6。

**路径缩写**（每条引用都能原样 `sed -n "<行>p"` 复现）：

- `B/` = `analysis/jadx-business/sources/com/zjwh/android_wh_physicalfitness/`
- `E/` = `analysis/jadx-entity/sources/com/zjwh/android_wh_physicalfitness/`
- `C/` = `client/app/src/main/java/com/campusrun/client/`
- holder 类 `o00OoO0o/OooO0OO` 在 `analysis/jadx-entity/sources/o00OoO0o/OooO0OO.java`（**不在**
  `com/zjwh/...` 下），本文写作 `OooO0OO.java`。

`client/` 工作区在本轮进行中被其它进程改过多次。**行号漂移说明**：本版所有「我们」的行号按
`RunReportBuilder.kt` 的 **1245 行**版本重新核过（`bodyOf` 由旧的 `:915-976` 漂到 `:1173-1237`，
`signFields` 由 `:807-847` 漂到 `:907-951`，`calorie` 由「整场平均」改成逐 10 秒累加后落在
`:1056-1119`）。漂移量**各函数不同**（`bodyOf` +258、`signFields` +100），没有统一偏移量；
§2 表内已按新编号逐条重标，**引用的行号与正文内容不一致时，以内容为准**。其余文件的引用
是本轮现场 `sed` 复核过的行号。

**注意（第二次编辑期间）**：`client/` 仍在被别的 worker 修改，`TrackStore.kt`、
`RunUploadPacket.kt`、`RunSessionController.kt` 在本轮编辑过程中就变过一次（`SavedRun` 新增了
`stoppedAtEpochMillis`（`:36-44`）、`stopWallClockMillis` 改为优先用它（`RunUploadPacket.kt:110`）、
`endedAt` 写点整体 +5 行）。**凡本文引用 `C/` 的行号，都以「正文内容」为准**，行号只作定位。

**本版修订（2026-11-02 第二稿）**：①`uuid` 的判定由「判为不同源」改为「一致」并附四段证据（§2.2），
总数 8 → **7**；②新增 §7「两个悬而未决的问题」；③新增 §8「完成态映射逐分支复核」；
④撤回 §4.6 中「毫秒被截到秒」的怀疑（实测不成立，见 §7-QA）；⑤`stopTime` 因 `client/` 侧
新落地的 epoch 字段，改判「新记录已修、旧记录兼容路径仍偏离」（§4.6、§5）。

## 0. 结论表

**顶层 45 键：一致 22 / 不同源但可证等价 17 / 偏差 6。** 另有 **1 条无法证明的内层子项**
（`fivePointJson` 的 `FivePoint.lat/lon` 基准），与 6 条顶层偏差合起来就是下表 1–7 这 **7 条**。
**`uuid` 不在其中**：它经四段证据证实与官方同源同值，已移入 §2.2（「曾怀疑、已证实一致」）。
这 7 条里：口径已对齐、只余截断粒度的 **1** 条（`calorie`）；**主路径已落地、只剩边角**的 **2** 条
（`startTime`、`stopTime`——前者缺「服务重建不传 source」、后者缺旧记录兼容路径）；
要接 GeeGuard SDK 的 **2** 条（`errorCode`、`geeToken`）；
要补数据源的 **1** 条（`address`）；无静态证据只能冻结的 **1** 条（内层 `lat/lon`）。
另有**无法证明 3 项**：内层 `lat/lon` 基准（即上表 #7）、内层 `state`、
`errorCode`/`geeToken` 的取值分布。

| # | 键 | 偏差一句话 | 怎么处理 |
| --- | --- | --- | --- |
| 1 | `calorie` | 官方每满 10 秒按**当时**累计的时间/距离算一次 MET 并累加（`B/mvi/sport/BaseRunPImpl.java:2292`；函数 `B/core/o0000O0O.java:25-28`）；我们**已改为同一口径**（`C/data/run/upload/RunReportBuilder.kt:1056-1119`），残余差异只在数据源：官方读 Room 里 `int` 截断后的**累计值**再累加（`B/core/sport/BaseRunPImpl.java:2292-2296`、`:1244-1248`，DAO `E/entity/room/RunConsumptionDao.java:18`），我们用 double 累加后只截断一次（`RunReportBuilder.kt:1063-1089`） | 已修，残余差异 ≤0.01 kcal/段（登记，不必再改） |
| 2 | `startTime` | 官方用 `ServerDate.OooO0o()` 的服务器校时（`B/core/sport/OooOo.java:412-420`；要等一次 `ServerDate.OooO00o()` 同步落值，见 §7-QB），我们用 `calibratedStartEpochMillis`（`TrackStore.kt:50`；`RunUploadPacket.kt:86` 优先取它，缺失才退回首条样本的手机时钟 `:87`）。**已接线**：`AppContainer.kt:148-150` → `RunSessions.kt:54` → `RunSessionController.kt:194-212`（`gmttime` → `serverClock.sync` → 落盘）。缺口只剩「进程重建走 `buildDefault` 没传 source」 | **已修（主路径）**；冻结点见 §7-QB |
| 3 | `stopTime` | 官方取结束瞬间 `System.currentTimeMillis()`（`B/core/sport/OooOo.java:534-541`，写者 `:537`；只有时长 > 30 s 的结束路径调用它，见 §7-QA(b)）。我们把结束时刻**另存**了 `SavedRun.stoppedAtEpochMillis`（`C/data/run/track/TrackStore.kt:56-59`、`:494`），上传优先原样用它（`RunUploadPacket.kt:132`）；只有该字段为 0 的旧记录才走无时区 `LocalDateTime` 的兼容路径——按**当前**设备时区重建（`RunUploadPacket.kt:135`）、异常时退回 `startedAt + durationMillis`（`:137`） | **已修**（新记录不再偏离）；旧记录的兼容路径仍会偏离，见 §4.6 |
| 4 | `errorCode` | 官方是 GeeGuard 回执的结果码，PUT 成功后由回调改写（`BaseRunPImpl.java:802-824`、`:2547`；`B/core/DeepKnowUtils$emitSenseData$2.java:36-54`）；我们写死 `-999`（`RunReportBuilder.kt:1191`，常量 `:148`），而 `-999` 恰是「回执其它错误」的返回值 | 要接 SDK |
| 5 | `geeToken` | 同上：回执成功时官方发真 token，我们恒 `""`（`RunReportBuilder.kt:1196`；holder 默认 `E`-side `OooO0OO.java:22`、`:69-71`） | 要接 SDK |
| 6 | `address` | 官方首次定位即逆地理编码并写进记录（`BaseRunPImpl.java:1829-1845` → `B/core/sport/OooOo.java:492`），我们恒 `""`（`RunReportBuilder.kt:1185`） | 要补数据源 |
| 7 | 内层 `FivePoint.lat/lon` 基准 | 官方 `FivePoint.lat/lon` 是百度系（`docs/17-location-and-run-contract.md:80-83`），我们写 `gcj02ToBd09`（`RunReportBuilder.kt:888`、`:891-892`）；官方是「原样保留服务端裸坐标」还是「再变换一次」没有静态证据 | 无法证明，冻结 |

> 关于 `unCompleteReason`：逐分支比对（§4.3、§8）后，我们的码表与官方**逐值相同**，不构成数值偏差；
> 唯一未证的是官方「普通点不足」的计数集合，因此它不在这 7 条里，而列在 §6.12。

报告路径：`analysis/findings/2026-11-02-upload-body-parity.md`。

---

## 1. 官方实时路径的 setter 全表

### 1.1 谁在发这个包

`B/mvi/sport/BaseRunPImpl.java:1380` `public final UploadFormatEntity getUploadEntity()`
是**一个方法，两段，都会执行**：`:1403` `try {`，`:1564` `} catch (DbException e3) {`，`:1710`
`return uploadFormatEntity;`。两段是同一套 setter 的重复：

- 成功段 `:1401-1517`：`:1429` `dOooO0O0 = o00O0OO.OooO0O0(totalDis, this.mTotalDis)`（取大值，
  `analysis/jadx-business/sources/p039o00oOooO/o00O0OO.java:20-22`），`:1432-1441` 每 10 秒行的步数，
  `:1444-1448` 步频，`:1451-1455` 配速，`:1467` 建实体，`:1469-1517` 逐个 setter。
- `catch` 段 `:1568-1665`：`:1568`/`:1574-1575` 重取时间与距离，`:1577` 同一个取大值，
  `:1581-1588` 重算步数，`:1592-1600` 重算步频与配速，`:1617-1665` 重做同一套 setter（逐条见 §1.2 括注）。

产物在这两处被消费：`:558-566` 的 `Callable.call()` 调 `getSportRecord()`；
`B/mvi/sport/CreditRunPIml.java:511` `public String getSportRecord()`，`:515`
`UploadFormatEntity uploadEntity = getUploadEntity();`，`:556`
`return HttpUtil.signRunRecord(uploadEntity, false);`。触发链是 `BaseRunPImpl:2578` `uploadRecord()`
→ `:2585` `new OooOO0O().OooO00o()`。自由跑走 `B/mvi/sport/RunFreePImpl.java:432` 的同一套。

### 1.2 setter 全表（实体字段：`E/entity/UploadFormatEntity.java:14-60`）

| 键 | 官方写入处 | 值来源 |
| --- | --- | --- |
| `address` | `BaseRunPImpl.java:1506-1510`（catch 版 `:1654-1658`） | `sportRecord.getAddress()`，null→`""`；写者是首次定位的逆地理编码回调 `:1829-1845` → `B/core/sport/OooOo.java:484-498`（`:492` `setAddress(str)`） |
| `allLocJson` | `BaseRunPImpl.java:1474`（`:1622`） | 恒 `""` |
| `avgPower` | `:1511-1516`（`:1659-1664`） | `(int)(weight*1.1*60/pace/3.6)`，`pace` 是未舍入的 `dOooO0o0`，`weight` = `B/core/o0000O0O.java:13-23`（`OooO0O0()`：用户体重，缺失时男 67 / 女 54） |
| `avgStepFreq` | `:1444-1448` → `:1483`（`:1592-1596` → `:1631`） | `totalTime==0` → 0，否则 `o00oO0o.OooO0O0((stepsNum*60.0f)/totalTime)` |
| `calorie` | `:1497`（`:1645`） | 协程 `BaseRunPImpl$uploadEntity$totalKcalFromDb$1` → `E/entity/room/RunConsumptionDao.java:18` `OooO0O0(long)`，即逐 10 秒累加后落库的累计 kcal |
| `complete` | `CreditRunPIml.java:516-522` → `:550` | `mStatus == 1` |
| `errorCode` | `BaseRunPImpl.java:1470`（`:1618`） | `o00OoO0o.OooO0OO.OooO00o()`，默认 `-999`（`OooO0OO.java:23`、`:65-67`） |
| `faceCheck` | `CreditRunPIml.java:554` | `this.checkStatus`（字段 `BaseRunPImpl:113`；写者 `:657`、`:1553`，落库 `B/core/sport/OooOo.java:500-510` 经 `CreditRunPIml:476-483`） |
| `fivePointJson` | `CreditRunPIml.java:525` 构造 → `:549` | `Gson.toJson(new PointJsonEntity(false, Gson.toJson(点列表), runAreaId, geoFencesJson))` |
| `geeToken` | `BaseRunPImpl.java:1469`（`:1617`） | 同一 holder 的 `OooO0OO()`，默认 `""`（`OooO0OO.java:22`、`:69-71`） |
| `getPrize` | 实时路径无 setter 调用 | 默认 `false`（`UploadFormatEntity.java:24`；setter `:298`） |
| `goalId` | `:1501-1505`（`:1649-1653`） | 记录 `goalId`，null→0 ← `B/core/sport/OooOo.java:437-446`（`MyRunningGoalStore`） |
| `isUpload` | 实时路径无 setter 调用 | 默认 `false`（`:26`；setter `:306`） |
| `latitude`/`longitude` | 计分跑无 setter 调用 | 默认 `0.0`（`:27-28`）；写者只有室内（`B/mvi/indoor/ExerciseRunPImpl.java:362-363`、`B/mvi/indoor/o0OoOo0.java:172-173`） |
| `maxRunTime` | 计分跑无 setter 调用 | 默认 `0`（`:29`）；写者只有室内（`ExerciseRunPImpl.java:351`、`o0OoOo0.java:163`） |
| `minSteps` | 计分跑无 setter 调用 | 默认 `0`（`:30`）；写者只有室内（`ExerciseRunPImpl.java:352`、`o0OoOo0.java:162`） |
| `more` | 实时路径无 setter 调用 | 字段初始化 `= true`（`:31`） |
| `originalSign`/`signature` | `B/core/HttpUtil.java:210-211` | 见 §3 |
| `policy` | `:1498`（`:1646`） | `sportRecord.getPolicy()` ← `OooOo.java:422` ← `CreditRunPIml:646` 的 `mPolicy` |
| `roomId` | `:1496`（`:1644`） | `sportRecord.getRoomId()` ← `OooOo.java:423` ← `Oooo000(...)` 的 `i2`；两个实时调用方都传 **0**（`CreditRunPIml:646`、`RunFreePImpl:432`） |
| `selDistance` | `:1493-1495`（`:1641-1643`） | `CacheDataUtils.OooOOO0().OooO0o()` = `RunRuleModel.minDistance`（`E/entity/RunRuleModel.java:56`） |
| `selRunTime` | `:1488-1492`（`:1636-1640`） | `sportRecord.getSelMinRunTime()`（`mSportType==4`→0）← `OooOo.java:424` ← 起跑请求的 `mSelMinRunTime`（`CreditRunPIml:646`） |
| `selectedUnid` | `:1487`（`:1635`） | `sportRecord.getUnid()` ← `OooOo.java:416` ← `mUnId` = `B/core/Utils.java:863-874` `OooooOO()` |
| `segmentJson` | `CreditRunPIml.java:548` | `setSegmentJson(json, unqualifiedRate, isOpenTimeInterval)`；`E/entity/UploadFormatEntity.java:461-495`：`:462` 空则 `""`，非空也会在 `:494` 覆写回 `""` |
| `speed` | `:1451-1455` → `:1479`（`:1599-1603` → `:1627`） | `(totalTime/ceil2(totalDis))*50/3` → `setSpeed` = `(long)(round2(pace)*1000)`（`E/entity/UploadFormatEntity.java:373-375`） |
| `speedPerTenSec` | `:1485`（`:1633`） | `EmptyList` |
| `sportType` | `:1475`（`:1623`） | 记录 `sportType`，计分跑恒 1 |
| `startTime` | `:1480`（`:1628`） | `sportRecord.getCreateTime()` ← `OooOo.java:412`、`:420`（`ServerDate.OooO0o()`）；暂停恢复再覆写 `OooOo.java:512-520` |
| `status` | `CreditRunPIml.java:527` | `OooO0OO.OooO0oO()` 读静态 `OooOOOO`（`OooO0OO.java:6`、`:45-47`），**无显式初始化（0），全仓无写者** |
| `stepsPerTenSec` | `:1484`（`:1632`） | `EmptyList` |
| `stopTime` | `:1481`（`:1629`） | `sportRecord.getStopTime()` ← `OooOo.java:534-541`（`:537` `System.currentTimeMillis()`） |
| `themeId` | `:1486`（`:1634`） | `sportRecord.getThemeId()` ← `OooOo.java:433` ← DataStore `run_themeId` 缺省 **−1**；全仓无写者 |
| `totalAscent` | `:1517`（`:1665`） | `o0000oo.OooO00o(locList)`（既有报告已证与三数中位数包络同式） |
| `totalDis` | `:1429` → `:1477-1478`（`:1577` → `:1626`） | `(int) max(行末累计, mTotalDis)`（`o00O0OO.java:20-22`） |
| `totalSteps` | `:1432-1441` → `:1482`（`:1581-1588` → `:1630`） | 10 秒行 `state==0` 的 `stepsNum` 之和；`steps==null` 时 0 |
| `totalTime` | `:1421`/`:1431` → `:1476`（`:1568`/`:1578-1580` → `:1624`） | `mTotalTime` ← `timeChanged`（`BaseRunPImpl:2280`）← 秒计数 `B/core/sport/OooOOO.java:363-366` |
| `uid` | `:1472`（`:1621`） | `sportRecord.getUid()`（`OooOo.java:415`） |
| `unCompleteReason` | `CreditRunPIml.java:516-522` → `:551` | `mStatus==1`→0，否则 `getUnCompleteReason()`（`RunRandomPImpl.java:215-230`） |
| `unauthorized` | `CreditRunPIml.java:552` | `OooOo.OoooOooo()`（`OooOo.java:320-326`），值来自 `OooOo.java:448` |
| `useMobilityTools` | 仅 `setSegmentJson(String,int,boolean)`（`UploadFormatEntity.java:490`） | 空表分支 `:462-466` 直接 return → 默认 0 |
| `uuid` | `:1471` → `:1472`（`RunDataEntity` 写 uuid 是 `:1524`） | 记录 uuid 在**起跑时**由 `setUuid(Utils.Oooo0o())` 生成（`OooOo.java:421`）；打包前 `OooOo.Oooo()` 兜底「空才补生成并落库」（`OooOo.java:328-337`）；再 `setUuid(sportRecord.getUuid())`（`:1472`，catch 段 `:1620` 同）；同值写入 `RunDataEntity.uuid`（`:1524` → setter `E/.../RunDataEntity.java:257`） |
| `validDis` | `:1499`（`:1647`） | 与 `totalDis` 同一个 `i` |
| `validTime` | `:1500`（`:1648`） | 同 `totalTime`；`setTotalTime` 也写同一字段（`UploadFormatEntity.java:417-420`） |

实体声明 47 个字段；`prizeName`/`recordUrl`（`:34-35`）实时路径保持 `null`，Gson 默认丢 `null`
→ 正文恰好 45 键。序列化用 `B/core/o0O0O00.java:12` `new Gson()`（**不**开 `serializeNulls`；
`:50-55` 的另一个工厂才开）。

---

## 2. 逐键对账（45 键全覆盖）

「我们」：`C/data/run/upload/RunReportBuilder.kt` 的 `bodyOf()` = `:1173-1237`，值来源另注。
判定只用四种：**一致 / 不同源但可证等价（给等式）/ 偏差 / 无法证明**。
**本表所有「我们」行号已按 1245 行版本重标**（旧版 `bodyOf :915-976` 的引用整体作废）；
以 `sed -n "<行>p"` 打出来的内容为准，行号只作定位提示。

| 键 | 我们怎么写（file:line） | 官方实时路径怎么写（来源 + file:line） | 判定 |
| --- | --- | --- | --- |
| `address` | 恒 `""`（`:1185`） | 首次定位逆地理编码写入记录（`B/mvi/sport/BaseRunPImpl.java:1829-1845` → `B/core/sport/OooOo.java:492`），打包读 `getAddress()`，null→`""`（`:1506-1510`）。真实校园跑必有值 | **偏差** |
| `allLocJson` | `""`（`:1186`） | `""`（`BaseRunPImpl.java:1474`） | 一致 |
| `avgPower` | `(((weight*1.1*60.0)/pace)/3.6).toInt()`，`pace` 未舍入（`:1157-1161`） | 同式（`:1511-1516`），`pace` 为未舍入 `dOooO0o0`，`weight` = `o0000O0O.OooO0O0()`（`B/core/o0000O0O.java:13-23`） | 不同源但可证等价：`pace = totalTime/ceil2(metres)*50/3` 两边同式（我们 `RunReportBuilder.kt:410-420`，官方 `:1451-1452`）；`weight` 同源（`user/info` 的 `weight`/`sex`，读入点 `RunUploadPacket.kt:111-121`，缺省回退 `RunReportBuilder.kt:954-958`）→ 同一实数，`(int)` 截断同 |
| `avgStepFreq` | `duration>0` 时 `Math.round((stepsNum*60.0f)/duration.toFloat())`，否则 0（`:257-269`） | `totalTime==0`→0，否则 `o00oO0o.OooO0O0((stepsNum*60.0f)/totalTime)`（`:1441-1448`）；`OooO0O0(float)` = `Math.round(float)` | 不同源但可证等价：同一个 `stepsNum`、同一个 `totalTime`、同一个 float→int 取整函数 |
| `calorie` | 逐 10 秒累加（`calorieOf` `:1139-1145` → `caloriesByTenSecondSegments` `:1056-1089` → `kilocaloriesForSegment` `:1104-1121`）；输入是 `input.speedPerTenSec`（`RunUploadPacket.kt:153` 从落盘行读回） | 每满 10 秒 `totalConsumptionKcal += OooO0OO(mTotalTime, mTotalDis, 10)`（`BaseRunPImpl.java:2292`；`OooO0OO` 用**当时**累计的时间/距离 `B/core/o0000O0O.java:25-28`），打包从 Room 读回累计的 `int`（`:2292-2296` 每段先 `(int)` 再累加落库，`:1497` 读回） | **偏差（已收窄到截断粒度）**：口径已同（见 §4.2）；官方每段 `(int)` 截断后累加，我们 double 累加后末次 `toInt()`（`RunReportBuilder.kt:1088`），差 ≤0.01 kcal/段 → 全程差 < 1 kcal，签名不同但幅度可忽略 |
| `complete` | `input.complete`（`:1190`）← `C/data/run/upload/RunCompletion.kt:67-101` | `mStatus == 1`（`CreditRunPIml:516-522`） | 不同源但可证等价：四项判据与 `RunRandomPImpl:160-204` / `RunSequencePImpl:89-112` 逐条同式（含 `mTotalTime <= 30` 短路与 `mDisEnough` 的公里两位小数比较）；**与「线上实际发出的包」不同源**（那条链恒 `true`），两种取向的选择理由见 §8.1、逐分支复核见 §8.3 |
| `errorCode` | `-999`（`:1191`，常量 `:148`） | holder `OooO00o()`，默认 `-999`（`OooO0OO.java:23`、`:65-67`），PUT 成功后由 `getEmitSenseData()` 的 GeeGuard 回调改写（`BaseRunPImpl:802-824`，调用点 `:2547`） | **偏差**：`-999` 是回执「其它错误码」的返回值（`DeepKnowUtils$emitSenseData$2.java:52-53`），不是「没做」的中性默认 |
| `faceCheck` | 恒 `0`（`:1192`） | `this.checkStatus`（`CreditRunPIml:554`）：配置不开启 → 0（`BaseRunPImpl:1544-1553`，`:1553` 显式 `checkStatus = 0`）；待抽检 1 / 未通过 2（`:657`） | 不同源但可证等价：仓库里 `analysis/api` 下共 19 处 `"runFaceCheckConfigDTO":null`（`grep -rho '"runFaceCheckConfigDTO":[^,}]*' analysis/api \| sort \| uniq -c` → `19 ...null`）→ 该场景官方 `checkStatus = 0`。适用边界见 §6.8 |
| `fivePointJson` | 容器 `{fivePointJson, freedomShowFence, geoFencesJson, runAreaId, useZip}`（`:875-881`），内层 11 键（`:887-901`） | `Gson.toJson(new PointJsonEntity(false, json, runAreaId, geoFencesJson))`（`CreditRunPIml:525`）；4 参构造把 `freedomShowFence` 置 false（`E/entity/PointJsonEntity.java:34-40`），内层 `FivePoint` 声明序见 `E/entity/database/FivePoint.java:15-46` | 不同源但可证等价（形状）：键集合相同；线上规则 `"freedomElectronicFence":0` → 两端同为 false；内层值与键序见子行 |
| ↳ 内层 `flag` | `input.startMillis`，整场恒定（`:884`、`:898`） | 记录 `timestamp`（`OooOo.java:412-417`，`:304-310` 为 getter）；落点写同一个值 | 不同源但可证等价：等式 `flag = SportRecord.timestamp = SportRecord.createTime`（`OooOo.java:417-420`），我们的 `startMillis` 就是开跑时刻；官方取行也用它 |
| ↳ 内层 `lat/lon` | `bd09 = gcj02ToBd09(point.gcj02)`（`:888`），写 `bd09.latitude/longitude`（`:891-892`） | `FivePoint.lat/lon` 是百度系（`docs/17-location-and-run-contract.md:80-83`）；值来自服务端点位的裸坐标（`analysis/findings/2026-10-30-coordinate-pair-glon-lat.md:34-54` 的偏移统计） | **无法证明**：只能证「`lat/lon` 与 `glat/glon` 是两套基准」；官方是原样保留裸坐标还是再变换一次，无静态证据 |
| ↳ 内层 `glat/glon` | `point.gcj02.latitude/longitude`（`:893-894`） | `glat/glon` 是 GCJ-02（`docs/17:80-83`） | 不同源但可证等价：我们的 `gcj02` 优先读服务端 `glat/glon`（`C/data/location/CheckpointRepository.kt:386-387`），同一对数字 |
| ↳ 内层 `pointName` | `point.name`（`:895`） | 服务端 `pointName`（`FivePoint.java:33-34`）；我们同样按 `pointName` 键读入（`CheckpointRepository.kt:367`） | 一致 |
| ↳ 内层 `isFixed` | `if (point.isFixed) 1 else 0`（`:896`） | `int`，1 = 必经点（`FivePoint.java:21-22`；判据 `RunRandomPImpl.java:289`） | 一致 |
| ↳ 内层 `isPass` | `point.passed`（`:897`） | `boolean`（`FivePoint.java:24-25`），过点写 `setIsPass(true)`（`RunRandomPImpl.java:288`） | 一致 |
| ↳ 内层 `position` | `point.position`（`:899`） | `setPosition(i)` = 路线下标（`B/mvi/sport/model/RunSequenceStartViewModel.java:99`） | 一致（0 基已由 `2026-11-01-save-record-10000.md` §3.3.1 证） |
| ↳ 内层 `state` | 恒 `0`（`:900`） | `FivePoint.state` 无写者（`grep "FivePoint.*setState"` 零命中），默认 `0`（`FivePoint.java:36-38`） | **无法证明**：只有「默认 0 + 无写者」，无线上样本 |
| ↳ 内层键序 | `id,lat,lon,glat,glon,pointName,isFixed,isPass,flag,position,state`（`:890-900`） | 声明序 `flag,id,isFixed,isPass,lat,lon,pointName,state,glon,glat,position`（`FivePoint.java:15-46`） | 不同源但可证等价（对签名无效）：内层 JSON 在签名里是**一个字符串值**（§3），键序不参与；服务端是否按名解析未证（§6.3） |
| `geeToken` | `""`（`:1196`） | holder 默认 `""`；PUT 成功后由 `getEmitSenseData()` 写入回执 token（`BaseRunPImpl:802-824`、`:2547`） | **偏差**：回执成功时官方发真 token，我们永远 `""` |
| `getPrize` | `false`（`:1197`） | 无 setter，默认 `false`（`UploadFormatEntity.java:24`、`:298`） | 一致 |
| `goalId` | `input.goalId`，默认 `0`（`:1198`、`:90`） | 记录 `goalId`，null→0（`:1501-1505`）← `OooOo.java:437-446` | 不同源但可证等价：「今日无目标」两边都是 0（官方 `OooOo.java:445`）；有目标时我们恒 0（§6.5） |
| `isUpload` | `false`（`:1199`） | 实时路径无写者，默认 `false`（`:26`、`:306`） | 一致 |
| `latitude` | `0.0`（`:1200`） | 计分跑无写者，默认 `0.0`（`:27`）；写者只有室内（`B/mvi/indoor/ExerciseRunPImpl.java:362`、`o0OoOo0.java:172`） | 一致 |
| `longitude` | `0.0`（`:1201`） | 同（`:28`；`ExerciseRunPImpl.java:363`、`o0OoOo0.java:173`） | 一致 |
| `maxRunTime` | `0`（`:1202`） | 计分跑无写者，默认 0（`:29`；`ExerciseRunPImpl.java:351`、`o0OoOo0.java:163`） | 一致 |
| `minSteps` | `0`（`:1203`） | 计分跑无写者，默认 0（`:30`；`ExerciseRunPImpl.java:352`、`o0OoOo0.java:162`） | 一致 |
| `more` | `true`（`:1204`） | 无 setter，字段初始化 `= true`（`:31`） | 一致 |
| `originalSign` | `RunUploadSigner.originalSign(fields)`（`:1205`；调用在 `:277-278`） | `B/core/o00O00O.OooO0Oo(map)`（`HttpUtil.java:210`）：过滤 → 自然序 → 拼串 → MD5 | 不同源但可证等价（算法）：`B/core/o00O00O.java:27-46` 自然序拼接、`:97-99` 无盐、`:69-95` MD5；字段集同（§3） |
| `policy` | `input.policy`（`:1206`） | `sportRecord.getPolicy()`（`:1498`）← `OooOo.java:422` ← 起跑请求的 `mPolicy` | 不同源但可证等价：同一份 `runModePolicy.policy`；我们写 `takeIf{it>=0} ?: 0`（`C/data/run/session/RunSessionHost.kt:70`），线上值 0/1 |
| `roomId` | `input.roomId`，默认 0（`:1207`、`:87`） | `sportRecord.getRoomId()`（`:1496`）← `OooOo.java:423` ← `Oooo000` 的 `i2`；两个实时调用方都传 0（`CreditRunPIml:646`、`RunFreePImpl:432`） | 一致 |
| `selDistance` | `launch.selDistance`（`:1208`）← `zone.policy.minDistanceMeters`（`C/ui/run/RunViewModel.kt:769`） | `CacheDataUtils.OooOOO0().OooO0o()` = `RunRuleModel.minDistance`（`:1493-1495`；`E/entity/RunRuleModel.java:56`） | 一致：同响应同字段（我们 `C/data/run/RunPolicy.kt:210` 读 `runRuleModel.minDistance`，线上 1500） |
| `selRunTime` | `launch.selMinRunTimeSeconds`（`:1209`）← `zone.policy.minRunTimeSeconds`（`RunViewModel.kt:770`） | `sportRecord.getSelMinRunTime()`（`:1489`）← `OooOo.java:424` ← 起跑请求的 `mSelMinRunTime`（`CreditRunPIml:646`；入参来源 `B/mvi/sport/credit/CreditRunViewModel.java:1505`） | 不同源但可证等价：两者都源自同一 `runRuleModel.minRunTime`（`RunPolicy.kt:211`）；跨会话规则变更未验证（§6.7） |
| `selectedUnid` | `input.unid`（`:1210`）← `SavedRun.unid`（`RunUploadPacket.kt:126`）← `session.unid`（`C/data/run/session/RunSessions.kt:49-51`） | `sportRecord.getUnid()`（`:1487`）← `OooOo.java:416` ← `mUnId` = `Utils.OooooOO()`（`B/core/Utils.java:863-874`） | 不同源但可证等价：都是「账号/所选校园的 unid」，两边都回退 −1（`RunSessions.kt:50`、`Utils.java:863-874`）；官方多一条 `sp_key_run_unid` 优先（§6.6） |
| `segmentJson` | `""`（`:1212`） | `CreditRunPIml:548` 传入分析结果，但 `setSegmentJson(String,int,boolean)` 在 `:494` 无条件覆写回 `""` | 一致（实时包体恒 `""`；有效值只在历史/详情路径） |
| `signature` | `RunUploadSigner.signature(fields)`（`:1213`；调用在 `:279`） | `o00O00O.OooO0oO(map)`（`HttpUtil.java:211`）：忽略大小写序 + salt5 | 不同源但可证等价（算法）：`B/core/o00O00O.java:18-20`、`:48-67`、`:109-119`；salt = `getSecretKey(5)` = `2slhe02lsfiwowlcixisla_sls-_slaor`（`docs/15-native-salt-and-headersign.md:14`；我们 `C/data/api/RequestSigner.kt:16` 同串） |
| `speed` | `storedSpeed()`：先 `setScale(2,HALF_UP)` 再 ×1000 截断（`:433-438`） | `setSpeed(dOooO0o0)`（`:1479`）= `(long)(round2(pace)*1000)`（`UploadFormatEntity.java:373-375`） | 一致（既有报告 §3.3.1 已给等式，登记） |
| `speedPerTenSec` | `[]`（`:1217`） | `EmptyList`（`:1485`） | 一致 |
| `sportType` | `1`（`:1218`、常量 `:141`） | 记录 `sportType`（`:1475`），计分跑恒 1 | 一致 |
| `startTime` | `snapshot.startedAtEpochMillis` = 首条样本的手机时间（`RunUploadPacket.kt:63`、`:127`） | `sportRecord.getCreateTime()`（`:1480`）← `ServerDate.OooO0o()`（`OooOo.java:412-420`；`B/core/ServerDate.java:21-23` 有服务器时刻时用 elapsedRealtime 外推，没有时退回手机时钟）；暂停恢复再覆写（`OooOo.java:512-520`） | **偏差**：口径不同（服务器校时 vs 手机时钟）；我们只在**上传前**比较偏差并拒绝（`C/data/run/upload/RunUploadRepository.kt:42-48`），不校正 |
| `status` | `LIVE_RUN_STATUS` = `0`（`:1220`、`:212`） | `CreditRunPIml:527` 读静态 `OooOOOO`（`OooO0OO.java:6`、`:45-47`），无初始化、全仓无写者 → 恒 0 | 不同源但可证等价：任何 GeeGuard 结果都不写该字段，两端恒 0 |
| `stepsPerTenSec` | `[]`（`:1221`） | `EmptyList`（`:1484`） | 一致 |
| `stopTime` | `snapshot.stoppedAtEpochMillis`（`RunUploadPacket.kt:70` 算出、`:75` 存、`:128` 取）：优先用 `run.endedAt` 按**设备时区**转 epoch（`RunUploadPacket.kt:97-103`），`endedAt` 的持久化格式是 `ISO_LOCAL_DATE_TIME`（`C/data/run/track/TrackStore.kt:313`、`:558-559`）——该格式**保留毫秒**（§4.6、§7-QA(a)），秒以下没丢 | 结束瞬间 `System.currentTimeMillis()`（`OooOo.java:534-541`，`:537`），只写 > 30 s 的结束路径 | **偏差（回退路径会给出与官方不同的值）**：毫秒不丢；偏离只发生在①换时区后重建、②回退命中（`startedAt + durationMillis`，暂停不推进，`:101-102`）。两条触发条件都在 §4.6 写清 |
| `themeId` | `-1`（`:1223`、`:89`） | `sportRecord.getThemeId()`（`:1486`）← `OooOo.java:433` ← DataStore `run_themeId` 缺省 −1；全仓无写入点 | 一致（线上恒 −1） |
| `totalAscent` | `totalAscent(samples)`：三数中位数包络后 `max−min`，负值归 0（`:488-506`），输入就是行里同一个 `bdAOf`（`:508`） | `o0000oo.OooO00o(locList)`（`:1517`） | 不同源但可证等价：同式；我们行里 `bdA` 缺失写 `0.0`（`bdAOf` `:508`，行写入点 `:775`），与函数输入同一批点 → 同一结果 |
| `totalDis` | `distanceMeters.toInt()`（`:1225`、`distanceOf` `:1240`） | `(int) max(行末累计 totalDis, mTotalDis)`（`:1429`、`:1477-1478`） | 不同源但可证等价：我们行末累计就是 `input.distanceMeters`（行按份额铺满全程，`:641`），`max(自身,自身)=自身`；截断同为向零 `(int)`。距离算法本身属行层（§4.4） |
| `totalSteps` | `stepsNumOf`：有行时 `Σ(state==0).stepsNum`，无行时回退 `input.totalSteps`（`:389-407`） | 10 秒行 `state==0` 之和；`steps == null` 时 0（`:1432-1441`、`:1482`） | 不同源但可证等价：有行分支同式；无行只影响不足 10 秒的跑步，那类两边都不上传（`RunCompletion.kt:64-65`） |
| `totalTime` | `durationSeconds`：`runDurationMillis/1000`，回退墙钟跨度（`:372-387`） | `mTotalTime`（`:1421`/`:1431` → `:1476`）← `timeChanged`（`:2280`）← 秒计数 `B/core/sport/OooOOO.java:363-366` | 一致（既有报告已证「暂停不推进」，我们同口径） |
| `uid` | `context.uid` = `session.uid`（`RunUploadPacket.kt:125`、`RunSessionHost.kt:67`、`C/data/run/upload/RunUploadQueue.kt:192-199`） | `sportRecord.getUid()`（`:1472`）← `OooOo.java:415` ← `UserInfo.uid` | 一致 |
| `unCompleteReason` | `input.unCompleteReason`（`:1229`）← `RunCompletion.kt:43-55`、`:75-101` | `mStatus==1`→0，否则码表（`RunRandomPImpl.java:215-230`）：`2/4→2`、`5→3`、`6→1`、`9→9`、`10→10`；距离不足是 `mStatus=6`（`:196-200`） | 不同源但可证等价：`REASON_SHORT=2`、`REASON_PASS=3`、`REASON_DISTANCE=1`、`REASON_SEQUENCE=9`、`REASON_TIME=10`（`RunCompletion.kt:43-55`）与官方码表**逐分支同值**（对照表见 §4.3）；唯一未证输入见 §6.12；**线上实际链恒发 0**（`RunUploadHelper.java:286`），选择理由见 §8.1 |
| `unauthorized` | `0`（`:1230`） | `(后台定位已授权 ? 1 : 0) ^ 1`（`OooOo.java:448`，经 `CreditRunPIml:552`） | 不同源但可证等价：官方 APK 声明 `ACCESS_BACKGROUND_LOCATION`（`analysis/apktool/AndroidManifest.xml:95`），我们**不声明**（`client/app/src/main/AndroidManifest.xml:9`、`:14`）→ 已授权设备上官方发 0，与我们恒 0 同值（官方未授权设备会发 1，我们无此状态，§4.8） |
| `useMobilityTools` | `0`（`:1231`） | `setSegmentJson` 的空表分支直接 return（`UploadFormatEntity.java:462-466`）→ 默认 0 | 一致 |
| `uuid` | `snapshot.uuid`（`:1232`）：首次入队生成一次并落盘（`RunUploadPacket.kt:57` 默认 `UUID.randomUUID()`、`:70` 写进快照），重试时原样复用（`:60` `run.upload?.let { return it }`）；**同一个值就是 OBS 对象名**（`RunReportBuilder.kt:309-311`） | 起跑时 `SportRecord.setUuid(Utils.Oooo0o())` 生成（`B/core/sport/OooOo.java:421`）；打包前 `OooOo.Oooo()`「空才补生成并落库」（`:328-337`），随后 `setUuid(...)` 进正文（`BaseRunPImpl.java:1472`，catch 段 `:1620`）；同一个值再写进 `RunDataEntity.uuid`（`BaseRunPImpl.java:1524` → `E/.../RunDataEntity.java:257`），**OBS 对象名取的就是它** | **一致**（四条证据见 §2.2「曾怀疑、已证实一致」；原判「OBS 用 `rrid`」是误读） |
| `validDis` | 同 `totalDis`（`:1233`） | `setValidDis(i)`（`:1499`），`i` 同 `totalDis` | 一致（同 `totalDis` 行） |
| `validTime` | 同 `totalTime`（`:1234`） | `setValidTime(totalTime)`（`:1500`）；`setTotalTime` 也写同字段（`UploadFormatEntity.java:417-420`） | 一致 |

### 2.1 统计

**顶层 45 键 = 一致 22 + 等价 17 + 偏差 6；偏差明细 7 条（6 条顶层 + 1 条内层子项）。**

复核方法：取 §2 表每一行的第 2 列键名与**最后一个单元格**的判定首词；以 `↳` 开头的 9 行是内层
子行、不计入顶层。三个清单逐个点名、加总与 45 对得上，下面三行就是全部：

- 一致 22：`allLocJson`、`getPrize`、`isUpload`、`latitude`、`longitude`、`maxRunTime`、`minSteps`、
  `more`、`roomId`、`selDistance`、`segmentJson`、`speed`、`speedPerTenSec`、`sportType`、
  `stepsPerTenSec`、`themeId`、`totalTime`、`uid`、`useMobilityTools`、`uuid`、`validDis`、`validTime`。
- 等价 17：`avgPower`、`avgStepFreq`、`complete`、`faceCheck`、`fivePointJson`（形状）、`goalId`、
  `originalSign`、`policy`、`selRunTime`、`selectedUnid`、`signature`、`status`、`totalAscent`、
  `totalDis`、`totalSteps`、`unCompleteReason`、`unauthorized`。
- 偏差 6（顶层）：`address`、`calorie`、`errorCode`、`geeToken`、`startTime`、`stopTime`。

`22 + 17 + 6 = 45`。**偏差明细是 7 条**：上面 6 条顶层键，加 `fivePointJson` 判定列里登记的
内层 `FivePoint.lat/lon` 基准 1 条——那一行的顶层判定仍是「形状等价」，所以它不出现在顶层偏差里，
也不重复计数。`uuid` 见 §2.2 的「一致」清单（含四段证据）。

- 子行另计（9 行）：`flag`、`glat/glon`、内层键序 等价；`pointName`、`isFixed`、`isPass`、`position` 一致；
  内层 `lat/lon`（即第 7 条）、内层 `state`（**无法证明**）。

> 另有一条**条件性**差异，不计入上面的 7 条：`distanceEnough` 的取整方向与官方不同
> （官方 `RoundingMode.DOWN`，我们 `HALF_UP`，§8.3 有 JDK 实测），只在「距离落进
> `[0.995·S, S)` 米带、其余条件全过」时把 `complete`/`unCompleteReason` 翻成另一个值。
> 它不改变本表 45 个键的取值来源判定，但会改变个别包的判定结果，单列在 §8.3。

**偏差 7 条的处理分级**：口径已对齐、只余截断粒度的 **1**（`calorie`）；
主路径已落地、只剩边角的 **2**（`startTime`、`stopTime`）；要接 GeeGuard SDK **2**（`errorCode`、`geeToken`）；
要补数据源 **1**（`address`）；无静态证据、只能冻结 **1**（内层 `lat/lon` 基准）。
另有 **3 项无法证明**：内层 `lat/lon`、内层 `state`、`errorCode`/`geeToken` 的取值分布。

### 2.2 已排除项（曾怀疑、现已证实一致；下次别再怀疑）

| 项 | 结论 | 证据 |
| --- | --- | --- |
| **`uuid`（本轮重点更正）** | **一致**。官方正文 `uuid` 与 OBS 对象名用的是**同一个值**，且都在起跑时就已确定；我们同样「首次入队生成一次 → 落盘 → 重试复用 → 同一值拼对象名」。原先「官方对象名用 `rrid`」的误读已撤回 | 四段证据：<br>① **生成点**：`B/core/sport/OooOo.java:421` `setUuid(Utils.Oooo0o())`——起跑建 `SportRecord` 时就写，`Utils.Oooo0o()` = `UUID.randomUUID().toString()`（`B/core/Utils.java:652-654`）；<br>② **兜底**：`OooOo.java:328-337` 的 `Oooo()` 只在**空**时补生成并 `saveOrUpdate`，`BaseRunPImpl.java:1471` 在打包前调用它，`:1472` 把记录里的值 `setUuid(...)` 进正文（catch 段 `:1617`→`:1620` 同）；<br>③ **写给 OBS 实体**：`BaseRunPImpl.java:1524` `runDataEntity.Oooo000(sportRecord.getUuid().toString())`（setter `E/entity/rundata/RunDataEntity.java:257`）；`:1531-1542` 的 `o0Oo0oo.OooOOoo(context, uuid, json)` 是**本地缓存文件**（`filesDir/cacheRun`），不是 OBS 键；<br>④ **对象名**：`B/manager/ObsClient$uploadStartTimeRunData$2.java:67` `type + "/" + startTime + "/" + $json.OooOOOO() + ".json"`，其中 `$json` 是 `RunDataEntity`、`OooOOOO()` = `getUuid()`（`RunDataEntity.java:180`），`type` = `ObsClient.OooOO0o()` = `"run_data"`（`ObsClient.java:99-100`，经 `getType()` `:40-52`），`startTime` 由 `BaseRunPImpl.java:2415` 以 `DateUtil.OooO0OO("yyyyMMddHH", startTime)` 传入 → 对象名 = `run_data/<yyyyMMddHH(startTime)>/<uuid>.json`。<br>**`rrid` 的唯一写点**是 `BaseRunPImpl.java:343-347`（值来自上传后的抽奖机会 `GetDrawChanceBean`，日志字面量「室外rrid」），与 OBS 键无关 |
| `status` | 官方 `CreditRunPIml:527` 读 holder 静态 `OooOOOO`，无初始化、全仓无写者 → 恒 0；我们恒 0 | `OooO0OO.java:6`、`:45-47`；`grep "OooOOOO"` 只命中无关同名符号 |
| `avgStepFreq` | `Math.round(float)` 半进位，两边同一函数；`totalTime==0` 两边都 0 | `BaseRunPImpl:1444-1448`；`RunReportBuilder.kt:257-269` |
| `laps_json` | 不属本文（envelope 层），官方空 laps 走 `core/o0OO00O.java` 的长度门产出 `gzip("")` | 既有结论，见交接说明 |
| `roomId` / `themeId` | 实时调用方都传 0 / DataStore 缺省 −1 且无写入点 | `CreditRunPIml:646`、`RunFreePImpl:432`；`OooOo.java:433` |
| `more` / `getPrize` / `isUpload` | 实体默认 `true` / `false` / `false`，实时路径无 setter | `UploadFormatEntity.java:24`、`:26`、`:31`、`:298`、`:306` |
| `latitude` / `longitude` / `maxRunTime` / `minSteps` | 计分跑无写者，默认 0/0/0/0；写者只在室内 | `ExerciseRunPImpl.java:351-363`、`o0OoOo0.java:162-173` |
| `allLocJson` | 两端恒 `""` | `BaseRunPImpl:1474`、`:1622`；`RunReportBuilder.kt:1186` |
| `step/speedPerTenSec` | 两端都是空数组 | `BaseRunPImpl:1484-1485`、`:1632-1633`；`RunReportBuilder.kt:1217`、`:1221` |
| `useMobilityTools` | 空 `segmentJson` 分支提前 return，默认 0 | `UploadFormatEntity.java:462-466` |
| `segmentJson` | 实时包体恒 `""`（`:494` 无条件覆写），分析结果不会进正文 | `CreditRunPIml:548` + `UploadFormatEntity.java:461-495` |
| `faceCheck` | 线上 19 处 `runFaceCheckConfigDTO` 全 `null` → `checkStatus=0` | `BaseRunPImpl:1544-1553` |
| `unauthorized` | 官方声明后台定位而我们不声明 → 已授权设备上官方 0，与我们恒 0 同值 | `AndroidManifest.xml:95` vs `client/.../AndroidManifest.xml:9` |
| `totalTime` / `validTime` | 秒计数只在不暂停时推进，两边同口径 | `BaseRunPImpl:2280`、`OooOOO.java:363-366`、`RunReportBuilder.kt:372-387` |
| `selDistance` | 同响应同字段（`runRuleModel.minDistance`，线上 1500） | `BaseRunPImpl:1493-1495`、`RunPolicy.kt:210` |
| `speed` | 先两位小数再 ×1000 截断，同式 | `UploadFormatEntity.java:373-375`、`RunReportBuilder.kt:433-438` |
| `unCompleteReason` | 码表逐分支同值（§4.3 对照表） | `RunRandomPImpl:215-230`、`RunCompletion.kt:43-55` |
| `avgPower` / `totalAscent` / `totalSteps` | 同式（等式见 §2 各行） | `BaseRunPImpl:1432-1441`、`:1511-1517` |
| `originalSign` / `signature` | 同算法、同 salt5、同 31 键 | `o00O00O.java:27-46`、`:105-119`；`RunUploadSigner.kt:24`、`:27-45` |
| `fivePointJson` 形状 | 同容器键集、`freedomShowFence` 两端 false | `CreditRunPIml:525`、`PointJsonEntity.java:34-40` |
| 内层 `pointName` / `isFixed` / `isPass` / `position` / `flag` / `glat` / `glon` | 同键同值源 | `FivePoint.java:15-46`；`RunReportBuilder.kt:890-900` |

---

## 3. 签名口径

`B/core/HttpUtil.java:204-218`：

1. `:206` `new UploadSignEntity(uploadFormatEntity).OooO00o()` —— 反射遍历**自己的** 31 个声明字段
   （`E/entity/UploadSignEntity.java:10-40`），值一律 `String.valueOf`；`goalId` 是 `Integer`
   （`:19`），为 null 时字符串是 `"null"`。
2. `:207-209` **只有 `z == true` 才把 `roomId` 加进签名 map**；实时路径 `CreditRunPIml:556` 传
   `false` → 正文有 `roomId`，签名**没有**。
3. `:210` `originalSign = o00O00O.OooO0Oo(map)`：`OooOO0` 过滤（丢掉 `null` 值与名为 `signature`
   的键，`B/core/o00O00O.java:121-132`）→ 自然序 `String.compareTo`（`:27-46`）→ `k=v&…` →
   MD5 小写 hex（`:69-95`）。
4. `:211` `signature = o00O00O.OooO0oO(map)`：同样过滤，排序用 `compareToIgnoreCase`
   （`:18-20`、`:48-67`），拼串后**直接接 salt**（`:66`、`:105-107`），再 MD5（`:113-119`）。
5. `:213` 正文用 `o0O0O00.OooO00o(entity)` 序列化**整个实体**（45 键）。

与正文的差集：正文 45 键里 **`allLocJson`、`fivePointJson`、`isUpload`、`latitude`、`longitude`、
`maxRunTime`、`minSteps`、`more`、`roomId`、`segmentJson`、`speedPerTenSec`、`stepsPerTenSec`
不在签名里**（`prizeName`/`recordUrl` 本来就不发）。

我们的实现（`C/data/run/upload/RunUploadSigner.kt:23-50`）逐条同构：`join()` 先过滤 `null` 与
`signature`（`:42-47`），`TreeMap` 分别用自然序 / `CASE_INSENSITIVE_ORDER`（`:34-36`），
`signature` 追加 `SALT5 = RequestSigner.NATIVE_SALT`（`:24`、`:31-32`），该串即 `getSecretKey(5)`
（`docs/15-native-salt-and-headersign.md:14`、`:70`）。签名输入由 `signFields()`（`:807-847`）产出，
恰 31 键，值与正文同源（`build()` `:250-256` 用同一批局部变量）→ 签名与正文不会分叉。

两点必须写清楚，否则会被误读：

- **键序对签名无影响**（排序在 hash 前，`2026-11-01-save-record-10000.md` §5）；内层 `FivePoint`
  键序只可能影响服务端解析。
- **服务端校验什么，我们不知道**：`signature`/`originalSign` 要服务端重算才有意义，重算的字段集合
  只能靠抓包对照，而仓库里没有一次官方 `save/record` 成功请求体。我们能保证的只是「31 个键的值
  与官方同式」；若服务端校验的集合包含 `roomId`、`fivePointJson` 或 `allLocJson`，两边的入参差异
  不会体现在我们的实现里（§6.4）。

---

## 4. 每条偏差：能不能拿到真值、不能时怎么办、官方在该场景发什么

### 4.1 `errorCode` / `geeToken`

- **真值要什么**：一次 GeeGuard 回执（`respondedGeeToken` / `geeToken`）。
- **能不能拿到**：**不能**。`analysis/dump/classes.dex` 是 NIS 壳（`class_defs_size=30`），
  `jadx --single-class com.geetest.core.GeeGuard` 报 "Input class not found"；token 是运行时产物。
- **诚实替代**：`-999` 只能当「回执失败」的等价，不能当「没做也安全」。补一条真实的
  `emitSenseData` 回执（失败也发），失败时才 `("", -999)`。
- **官方在该场景发什么（有证据）**：`DeepKnowUtils$emitSenseData$2.java:36-54`——200 →
  `respondedGeeToken`；−200 → `("", -200)`；−300/−500/−501 → `geeToken`；其它 → `("", -999)`。
- **没有证据**：回执 200 时 `errorCode` 的具体数值。唯一写者是 `OooOOO0(int)`（`OooO0OO.java:77-79`），
  但 jadx 树里**没有任何调用点**（`grep` 只命中定义），说明它被壳内或 native 调用。

### 4.2 `calorie`（口径已对齐，只余截断粒度 —— 不再是「整场平均 vs 逐段」）

- **真值要什么**：逐 10 秒段 MET 的累加，**每段用该段结束时的累计时间/累计距离**。
- **官方怎么算（逐行证据）**：`BaseRunPImpl.java:2278` `timeChanged(long time)` 每秒被调，
  `:2280 this.mTotalTime = time;`，`:2286-2298` 的 `while (time >= lastConsumptionTime + 10)`：
  `:2292 totalConsumptionKcal += OooO0OO(this.mTotalTime, this.mTotalDis, 10)`、
  `:2295 lastConsumptionTime += 10`、`:2296 saveConsumptionSegment(段起点, (int) totalConsumptionKcal)`。
  **注意 `:2292` 同时传入「当前」`mTotalTime` 与「当前」`mTotalDis`，而不是段起点的值**；额定段长是
  常量 10（`:2285` 的 `long j = 10`）。`OooO0OO(j, d, i)` 见 `B/core/o0000O0O.java:24-28`：
  `d2 = d/1000`，`d2 <= 0 || d < 10` → 配速按 12 min/km，否则 `(j/60)/d2`；乘 `i/3600` 小时与体重
  （`:18-22`，权重回退男 67 / 女 54）。**不足 10 秒的尾巴不计**（循环条件是 `< last + 10`）。
  **恢复/打包**：`:1244-1248` 从 `RunConsumptionRecorder.OooO0O0(...)` 读回 `(段起点, 累计 int)`
  填回 `lastConsumptionTime` / `totalConsumptionKcal`（记录器见 `B/core/rundata/RunConsumptionRecorder.java`），
  `:1497` 再从 Room 取 MAX 作为正文值。
- **我们怎么算**：`RunReportBuilder.kt:1139-1145` `calorieOf` → `:1056-1089`
  `caloriesByTenSecondSegments`（逐行累加 `row.distance` 与 `SEGMENT_SECONDS=10`，
  `TAIL_SEGMENT_INCLUDED=false` `:187` 不加尾巴）→ `:1104-1121 kilocaloriesForSegment`
  （同一 `12.0` 门槛、同一 `metForPace` `Math.rint` 的 `:1127-1137`）。**与官方 `:2292` 的调用形状完全
  一致**（传的都是该行结束时的累计量）。
- **残余差异（为什么仍判「偏差」）**：官方每段先 `(int)` 截断再累加（`:2296` 传 `(int) dOooO0OO`
  写库，`:1245-1248` 恢复出来的是 int），我们是 double 累加、最后 `toInt()` 一次
  （`:1088`）。单段误差 < 1 kcal，全程差 < 段数 × 1 kcal；这是**截断粒度**差，不是公式差。
  另有一处真实输入差：官方用 `mTotalDis`（GPS 累计），我们用落盘的 10 秒行
  `SpeedPerTenSec.distance` 之和（`RunUploadPacket.kt:153`）；两者只在「行距与总距不一致」时才有差。
- **诚实替代**：无需再改公式；若要连截断也逐字节一致，把循环内改成
  `totalKcal = (totalKcal.toInt() + seg.toInt()).toDouble()` 即可（改的是 `RunReportBuilder.kt:1088`
  附近，属 `client/`，本轮不动）。

### 4.3 `unCompleteReason`（已核，非偏差；登记对照）

我们的码表（`C/data/run/upload/RunCompletion.kt:45-73` 常量、`:99-117` 分发、`:128-203` 三支）与官方
（`RunRandomPImpl.java:151-204`、`:215-230`；`RunSequencePImpl.java:89-112`）逐分支比对：

| 场景 | 官方 `mStatus` | 官方发 | 我们发 | 同值 |
| --- | --- | --- | --- | --- |
| `mTotalTime <= 30` | 2 | 2 | `REASON_SHORT = 2` | ✓ |
| 顺序跑、末点未过 | 9 | 9 | `REASON_SEQUENCE = 9` | ✓ |
| 顺序跑、时长不足 | 10 | 10 | `REASON_TIME = 10` | ✓ |
| 顺序跑、距离不足 | 6 | 1 | `REASON_DISTANCE = 1` | ✓ |
| 普通跑、必经点未过 | 4 | 2 | `REASON_SHORT = 2` | ✓ |
| 普通跑、普通点不足 | 5 | 3 | `REASON_PASS = 3` | ✓ |
| 普通跑、时长不足 | 10 | 10 | `REASON_TIME = 10` | ✓ |
| 普通跑、距离不足 | 6 | 1 | `REASON_DISTANCE = 1` | ✓ |

剩余未证（比原先小得多）：官方 `mPassEnough` 的「普通点」集合是**本次拿到的 `mFivePoints` 里**
`getIsPass() && getIsFixed() != 1` 的点（`RunRandomPImpl.java:51-65` 恢复时重算、`:316-329`
过点时重扫，两处同式，阈值 `>= 2`）；我们数的是服务端 checkpoint 列表里同一谓词的点
（`RunCompletion.kt:194` `checkpoints.count { it.passed && !it.isFixed } >= 2`）。
两者**只是列表来源可能不同**（官方是运行时点集，我们是服务端下发集）；`isFixed` 的取值口径已核
（`CheckpointRepository.kt:373` 只认 `isFixed == 1`，与 `FivePoint.java:21-22` 的 `int` 列一致）。
若两个列表在边界情况下不同，「普通点不足 vs 距离不足」可能翻转。见 §6.12。

### 4.4 距离本身（`totalDis`/`validDis` 的取值）

- **已证等价**：截断 `(int)`（`BaseRunPImpl:1477`）、行末累计 = 正文距离（行按份额铺满，`:641`）。
- **未证（属行层，不在本文判）**：两侧距离算法（`C/data/run/track/RunTrack.kt:386` 逐点累加 vs
  官方 GPS 过滤），由 `2026-11-02-point-filter-scoring-plan.md`、`2026-11-02-step-distance.md` 处理。

### 4.5 `startTime`

- **真值要什么**：服务器时间。`ServerDate.OooO0o()`：有 `gmttime` 时 `elapsedRealtime()` 外推
  （`B/core/ServerDate.java:21-23`），否则手机时钟。
- **能不能拿到**：**能**——上传链已经在取 `gmttime`（`RunUploadRepository.kt:40`），但只用来判断
  偏差（`:42-43`），没有校正开跑时刻。
- **诚实替代**：开跑前取一次 `gmttime`，按 `elapsedRealtime` 外推并写进快照；取不到时明确退回手机时钟。
- **官方在该场景发什么**：`ServerDate.OooO0o()`（`OooOo.java:412-420`），暂停恢复时用记录创建时刻回填
  （`OooOo.java:512-520`）。

### 4.6 `stopTime`（**原「毫秒被截到秒」的怀疑撤回，见 §7-QA(a)**）

- **真值要什么**：结束瞬间的毫秒时间戳。
- **能不能拿到**：能——结束那刻就在手里（`C/data/run/session/RunSessionController.kt:700`
  `System.currentTimeMillis()` → `:704` `endedAt = nowDateTime()`）。落盘用 `ISO_LOCAL_DATE_TIME`
  （`C/data/run/track/TrackStore.kt:349` 定义、`:609` 写、`:524` 读），但**该格式保留秒以下小数**：
  `LocalDateTime.now()` 带 9 位纳秒，格式化后按需写 `.SSS`/`.S`，回读 `toEpochMilli()` 逐值还原
  （JDK 实测 0/1/123/500/999 ms 五项全 `preserved=true`）。**所以「丢毫秒」不成立**，
  原先据此判的偏差理由作废。
- **真实差异（改写为精确表述）**：**回退路径会给出与官方不同的值**，触发条件两条、都要同时
  满足才会偏离官方：
  1. **换时区**：`endedAt` 是无时区本地时间，上传时按**当前** `ZoneId.systemDefault()` 放到
     时间轴上（`RunUploadPacket.kt:135`，记录时的口径是 `RunSessionController.kt:739 localDateTime()`）。
     跑完到上传之间改了系统时区（含上传前重进 App 时设备时区已变、或记录在别的时区设备上重试），
     重建的 `stopTime` 就与结束时差一个时区偏移。
     官方是存 `long` 原值（`B/core/sport/OooOo.java:537` + `SportRecord.stopTime`），与时区无关。
  2. **回退命中**：`candidate` 早于 `max(startedAt, 最后一条样本)`、或比 `now` 晚一天以上时，
     走 `startedAt + durationMillis`（`RunUploadPacket.kt:136-137`）。`durationMillis` 是**跑步
     计时器**（暂停不推进），所以有暂停的那次跑步，回退值 = 结束时刻 − 累计暂停时长，
     与官方「结束墙钟」相差正是暂停总时长。
- **诚实替代（已落地）**：`SavedRun.stoppedAtEpochMillis`（`TrackStore.kt:59`），上传直接用它，
  两条触发条件对新记录一并消失（`RunUploadPacket.kt:132`）。旧记录仍是上面的两条。
- **官方在该场景发什么**：`System.currentTimeMillis()`（`B/core/sport/OooOo.java:534-541`，写者 `:537`），
  但**只有时长 > 30 s** 的结束路径才写（`RunRandomPImpl.java:98-112` 的 `:112`、`RunEndPImpl.java:93-99`、
  `RunFreePImpl.java:305-318` 的 `:318`；VM 链是 `CreditRunViewModel.java:1379` → `helper/OooO0O0.java:108-110`）；
  ≤30 s 那条直接 `giveUpSportRecord()`，不落库也不上传（见 §7-QA(b)）。

### 4.7 `address`

- **真值要什么**：开跑第一点的逆地理编码结果。
- **能不能拿到**：**不能**（我们的定位只给坐标）。任何本地猜测都是编数据。
- **诚实替代**：保持 `""`（等于官方「一次定位都没成功 / 逆地理编码失败」时的值：
  `BaseRunPImpl:1839-1841` 把 null 转 `""`）。
- **官方在该场景发什么**：`MapLogKt.OooO0OO(context, gLat, gLng, cb)` 成功 → 具体地址
  （`BaseRunPImpl:1829-1845`）；失败/无定位 → 保持空串。只在记录地址为空时尝试一次（判断在 `:1829`）。

### 4.8 `unauthorized`（登记，不算偏差）

- **等价条件**：官方 `OooOo.java:448` = `(定位权限 && 后台定位权限) ? 1 : 0 ^ 1`；
  我们恒 0，因为 manifest 不声明 `ACCESS_BACKGROUND_LOCATION`
  （`client/app/src/main/AndroidManifest.xml:9`、`:14`），在「已给全部权限」的设备上官方也是 0。
- **例外**：用户没给后台定位时官方发 1，我们仍 0——我们没有这个状态，改动等于主动声明一个并不追求的
  权限，不修。

---

## 5. 修复顺序（按对服务端可信度的影响排序）

| 序 | 修什么 | 为什么排这里 | 风险 |
| --- | --- | --- | --- |
| 1 | 真实 GeeGuard 回执（`emitSenseData` + 回调），`geeToken`/`errorCode` 由回执驱动，失败才 `("",-999)` | 唯一「官方有、我们完全没有」的系统行为（`BaseRunPImpl:802-824`、`:2547`）；写死 `-999` 恰好等于「回执失败」 | 高：要接 GeeGuard SDK（壳内实现不可读）；失败路径不得阻塞上传（最长 20 s 后强制放行，`BaseRunPImpl:2504`，见 `2026-11-02-upload-timing.md`） |
| 2 | `stopTime` 存 epoch 毫秒 | **已完成**（`SavedRun.stoppedAtEpochMillis`，`TrackStore.kt:36-44`、`:491`；`RunUploadPacket.kt:110` 优先读它）。新记录与官方同口径；只剩旧记录的兼容路径会偏离（§4.6） | 低：~~加字段~~ 已落地；旧记录若重传仍走 `LocalDateTime` 兼容路径，可考虑一次性回填 |
| 3 | `startTime` 用服务器校时 | 签名覆盖，官方口径明确（`OooOo.java:412-420`） | 中：开跑时要取服务器时刻并持久化；官方自己也可能取不到（§7-QB） |
| 4 | `calorie` 逐 10 秒累加 | **已实现**（`RunReportBuilder.kt:1056-1119`） | 低：残余是 `int` 截断粒度差（§4.2），不必再动 |
| 5 | `address` 保持 `""`，不编 | 无真值来源 | — |

不必修的：`faceCheck`、`status`、`unauthorized`、`themeId`、`roomId`、`goalId`、`totalAscent`、
`unCompleteReason`、`totalDis`/`totalSteps`/`validDis`/`validTime`（等式已给）。
冻结待证的：内层 `lat/lon` 基准、内层 `state`、服务端按名解析、签名校验集合。

---

## 6. 未核实项（不猜）

1. **服务端 `-10000` 的触发点**：仍无官方成功样本；`2026-11-01-save-record-10000.md` §6 结论不变。
2. **GeeGuard 回执 200 时 `errorCode` 的值**：唯一写者在壳内无调用点可见。
3. **服务端是否按名解析 `fivePointJson` 内层键**：只有常理推论，无抓包对照。
4. **`signature`/`originalSign` 服务端的校验字段集合**：无官方成功请求体；我们只保证 31 个值同式。
5. **`goalId` 有值时我们恒 0**：官方读 `MyRunningGoalStore`（`OooOo.java:437-446`），该 store 的
   持久化实现未读；线上是否有目标未核实。
6. **`selectedUnid` 的 `sp_key_run_unid` 优先链**：官方多一条（`Utils.java:863-874`），我们只读
   `session.unid`（`RunSessions.kt:49-51`）；换校区未重新进入的场景未验证。
7. **`selRunTime` 与规则同值**：官方取自起跑入参（`CreditRunViewModel.java:1505`），我们取自同一
   `runRuleModel.minRunTime`（`RunPolicy.kt:211`）；跨会话规则变更未验证。
8. **`faceCheck = 0` 的适用边界**：依据是仓库里 19 份线上规则响应的 `runFaceCheckConfigDTO` 全为
   `null`；某校区开启抽检后官方发 1/2，我们仍 0——未验证。
9. **`totalAscent` 在真实海拔设备上**：两侧算法同式但输入不同源（我们 `altitudeMeters` vs 官方
   `AMapLocation.getAltitude()`）。
10. **内层 `position` 的极端值**：官方把 `999` 当「无围栏」哨兵（`FivePoint.java:46`），我们从不产生；
    服务端下发越界值时两边行为未测。
11. **`fivePointJson` 容器 `runAreaId` 为 null**：`PointJsonEntity.runAreaId` 是 `Integer`
    （`E/entity/PointJsonEntity.java:12`），官方可能为 null（Gson 丢键）；我们总写整数 −1
    （`RunReportBuilder.kt:779` + `C/data/run/RunPolicy.kt:101`）。线上必有选中区，null 分支未验证。
12. **`mPassEnough` 的「普通点」计数集合**：§4.3 的唯一未证输入；需一次对照实验，不是代码改动。
    我们/官方两套计数器的逐行对照见 §8.3。
13. ~~官方 OBS 对象名的完整拼法~~：**已核实，不再悬置**——`run_data/<yyyyMMddHH(startTime)>/<uuid>.json`，
    拼串处 `B/manager/ObsClient$uploadStartTimeRunData$2.java:67`，证据见 §2.2 `uuid` 行①–④。
    `rrid` 不参与对象名（唯一写点 `BaseRunPImpl.java:343-347`）。

---

## 7. 两个悬而未决的问题

### 7.1 Q-A：`stopTime` 到底还差什么

#### (a) 「毫秒被截到秒」不成立，原报告 §4.6 的怀疑撤回

原来的怀疑是：`TrackStore` 用 `DateTimeFormatter.ISO_LOCAL_DATE_TIME`（`C/data/run/track/TrackStore.kt:349`）
存 `endedAt`（写点 `:609`、读点 `:524`），这个格式不写毫秒，于是上传时重建的 `stopTime`
被截到秒。**这条怀疑是错的，撤回。**

证据一（格式本身）：JDK 21 实测（`javac`+`java`，与 APK 运行时的
`java.time` 同一实现），`ISO_LOCAL_DATE_TIME` 对 `LocalDateTime` 输出**变长小数秒**：
整秒不写小数，其余写最短形式。回读再取 `getNano()/1_000_000`：

```
  0 -> 2026-11-02T10:20:30            ->   0  preserved=true
  1 -> 2026-11-02T10:20:30.001        ->   1  preserved=true
123 -> 2026-11-02T10:20:30.123        -> 123  preserved=true
500 -> 2026-11-02T10:20:30.5          -> 500  preserved=true
999 -> 2026-11-02T10:20:30.999        -> 999  preserved=true
```

证据二（我们这条链根本不再走它）：`SavedRun` 现在有 `stoppedAtEpochMillis`
（`TrackStore.kt:59`，落盘 `:613`、读回 `:528`），结束那一刻在
`RunSessionController.kt:700` 取一次 `System.currentTimeMillis()`、`:707` 写进 `SavedRun`；
上传时 `RunUploadPacket.kt:132` **优先原样返回它**，只有该值为 0（0.3.0 之前的旧行）才走
`endedAt` 重建（`:135`）。所以「毫秒被截」连旧行都不成立，只是新行连重建这一步都不走了。

> 顺带一条**文档缺陷**（不改代码，只登记）：`RunUploadPacket.kt:124-125` 的 KDoc 仍写着
> `endedAt`「无时区、无毫秒」——**「无毫秒」这半句是错的**（上面证据一）。这句话会诱导
> 后来的人重新下「毫秒被截」的结论，建议改成「无时区、有毫秒」。

#### (b) `stopTime` 现在还算不算偏差？——算，但只在一段兼容路径上

准确表述：**回退路径会给出与官方不同的值**。触发前提是 `run.stoppedAtEpochMillis == 0`
（`RunUploadPacket.kt:132` 的第一个分支没命中），在此前提上还要命中下面任一条：

| # | 触发条件 | 代码位置 | 与官方差多少 |
| --- | --- | --- | --- |
| 1 | **换时区**：`endedAt` 是无时区 `LocalDateTime`，上传时按**当前** `ZoneId.systemDefault()` 放到时间轴 | `RunUploadPacket.kt:135`（`run.endedAt.atZone(ZoneId.systemDefault())`）；写入时的时区口径见 `RunSessionController.kt:704` 的 `nowDateTime()`（`localDateTime()` 定义 `:739`） | 恰为一个时区偏移（如 +08:00 → +09:00 就是 3600000 ms） |
| 2 | **回退命中**：重建值早于 `max(startedAt, 最后一条样本)`，或比 `now` 晚一天以上 | `RunUploadPacket.kt:133-134`（`lastSample`/`floor`）、`:135`（candidate）、`:136`（`candidate >= floor && candidate - now <= ONE_DAY_MILLIS`，`ONE_DAY_MILLIS` 定义 `:141`）、`:137`（`startedAt + run.durationMillis`） | 恰好差**累计暂停时长**：`durationMillis` 是跑步计时器，暂停不推进（`TrackStore.kt:60` 注释），官方是结束墙钟（`OooOo.java:537`） |

官方在这条路径上是干净的：`OooOo.Oooo0oO()` 直接 `setStopTime(System.currentTimeMillis())`
（`B/core/sport/OooOo.java:534-540`，写者 `:537`），存的是 `long`，与时区、暂停、上传时刻都无关。

**官方也只在一个分支写它**：`mTotalTime > 30`（`RunRandomPImpl.java:98` 判断、`:112` 调用；
`RunEndPImpl.java:93`、`:99`；`RunFreePImpl.java:305`、`:318`；VM 链是
`CreditRunViewModel.java:1368` 判断 → `:1375` `recordHelper.OooO0o0()` →
`helper/OooO0O0.java:108-110` → 同一个 `OooOo.java:537`）。
`≤ 30 s` 那条走 `giveUpSportRecord()`（`RunRandomPImpl.java:98-100`；VM 走
`CreditRunViewModel.java:1369-1374` 的 `recordHelper.OooO0OO()`），既不落库也不上传，
所以「≤30 s 的 `stopTime`」两边都没有意义。

#### (c) 什么样本能证实/证伪

三种，成本从低到高：

1. **现场证伪（不需要改任何东西）**：跑一次 ≥30 s 的跑，导出 `save/record` 正文，
   比对 `stopTime` 与结束那一刻的钟。新记录走 `RunUploadPacket.kt:132`，
   `stopTime` 应当逐毫秒等于 `System.currentTimeMillis()`，即与秒以下的时间戳一致。
   若差 ≥1000 ms 或正好整千，才说明还有别的地方在截断。
2. **专门打兼容路径（这是唯一能证明「仍在偏」的样本）**：取一条 0.3.0 之前的记录
   （或把 `TrackStore` 里 `stoppedAtEpochMillis` 这个键删掉），跑完**先改系统时区**
   （+08:00 → +09:00），再进 App 上传，看 `stopTime` 是否整小时平移；
   再取一条带暂停的旧记录，让它命中回退（把 `endedAt` 改到早于最后一条样本），
   看 `stopTime - startTime` 是否恰好比墙钟少了暂停总时长。
3. **JVM 单测（最快，不碰真机）**：`stopWallClockMillis(run, startedAt, now)` 是 `internal`
   纯函数（`RunUploadPacket.kt:131-138`），注入一条 `stoppedAtEpochMillis = 0` 的 `SavedRun`，
   在调用前后切 `TimeZone.setDefault` / 构造跨时区的 `endedAt`，断言差值。

要**对照官方**，只能用官方 APK 在同一分钟跑一次、抓同样的正文比对；没有这个样本，
「官方对旧记录会发什么」就只能是 `OooOo.java:537` 的静态结论，属**未证实**。

### 7.2 Q-B：`gmttime` 那道 5 分钟门，不是服务器定时的 `createTime`

#### 官方在这件事上做了两件事，不是一个

1. **给的**：起跑时 `SportRecord.timestamp`/`createTime` = `ServerDate.OooO0o()`
   （`B/core/sport/OooOo.java:417`、`:418`，同一个值 `jOooO0o` 取自 `:413`）。然后**异步**
   再要一次 `gmttime`，成功就把记录里的 `createTime` **改写**成服务器时刻：
   `CreditRunViewModel.java:1131-1133` 发请求（`requestStartTime()`，由
   `onCountdownFinished()` `:1489` 调用）、`:131-139` 的 `onSuccess` 调
   `OooOo.Oooo0o(l.longValue())` → `OooOo.java:512-520`（`:514` `setCreateTime(j)` + `saveOrUpdate`）。
   同构调用点还有 `OutdoorRunViewModel.java:137`（定义 `:1440`、调用 `:1952`）、
   `BaseRunPImpl.java:505`（定义 `:894`、调用 `:2104`）。
2. **卡的**：上传前查一次 `gmttime`，偏差超过 5 分钟就**拒绝上传**并提示
   “请修改为准确的北京时间后再上传记录”（`RunUploadHelper$OooO00o.java:81-91`：
   `:83-85` `null` → 放行、`:86` `TimeUnit.MILLISECONDS.toMinutes(|now - server|) <= 5` →
   放行、`:87-89` 否则走 `onTimeError`；`:93-96` `onError` → 放行）。
   触发点在 `RunUploadHelper.java:403-408`（`OooO0OO`，`:407` 发起 `gmttime`）。

第 1 件才是 `startTime` 的来源；第 2 件只决定「发不发」。

#### 我们做了什么（第二次核对，与第一稿不同）

- 第 2 件（上传前拒绝）已完整落地且**口径比官方更严**：`RunUploadRepository.kt:42-48`
  取 `gateway.serverTimeMillis()`，`abs(clock() - serverTime) > CLOCK_TOLERANCE_MILLIS`
  （`:229` = `5 * 60_000`，`:226` 定义分钟数）就 `Refused(CLOCK_MESSAGE)`；文案 `:232`
  与官方 `RunUploadHelper$OooO00o.java:86-90` 的 `onTimeError` 分支那句逐字相同
  （官方文案落地在 `CreditRunViewModel.startUpload.2`，`:1226-1235`）。
  差异：官方用 `TimeUnit.MILLISECONDS.toMinutes(abs(Δ)) <= 5`，**截断**取整，
  所以 5:59 的偏差照样放行；我们直接比毫秒，超过 5:00 就拒。
  另外官方 `onError`（请求失败）走 `onTimeOk`（`:94-96`），我们 `:42` 的
  `runCatching{}.getOrNull()` 也是 `null` 放行——这一条一致。
- 第 1 件（`createTime` 校正）**已经接线，不再是我上一稿说的「没接」**：
  `AppContainer.kt:148-150` 用 `runUploadGateway.serverTimeMillis()` 造了
  `serverTimeSource`；`RunSessions.install`（`RunSessions.kt:54`）把它传给控制器；
  控制器 `:147` 起跑取 `serverClock.now()`（已同步时就是服务器钟）、`:170` 调
  `requestStartTime(startElapsed)`、`:194-212` 异步取 `gmttime` → `:199 serverClock.sync`
  → `:200` 把起跑时刻投影到新钟上 → `:210` `publish(..., persist = true)`（落盘）。
  失败分支 `:198` 的 `?: return@launch` 静默退回手机钟。
  **两个仍然存在的缺口**：
  1. `RunSessions.buildDefault`（`:80-103`，进程死掉后服务重建走这条）**没有传**
     `serverTimeSource`，于是这条路径上的 `requestStartTime` 永远拿到默认的 `{ null }`
     （`RunSessionController.kt:75`），起跑时刻停留在手机钟。
  2. `RunViewModel.kt:227-235` 的测试构造也没传（这是有意的，但要写进测试说明）。

**结论**：`startTime` 现在**大部分情况**与官方同源；唯一确定的口径缺口是「控制器由服务重建」
那条路径。这不再是 §0 里「可修」那种从零开始的工作，而是补一个构造参数。

#### 为什么那道门仍然不能代替 `createTime`

1. **时机不对**：门在上传前跑，距开跑几十秒到几天；`createTime` 是**开跑那一瞬**。
   门通过只能说明「此刻手机钟准」，不能给出「开跑那一刻的服务器时间」。
2. **语义不对**：门比的是 `|phone_now - server_now|`（`RunUploadRepository.kt:44`），
   一个标量偏差；`createTime` 是一个**绝对时刻**。
3. **不落任何值**：门通过后没有任何东西写进记录或快照（`:42-48` 只在拒绝分支 `return`）。
4. **官方的两件事是分开写的**：`createTime` 由 `OooOo.Oooo0o(long)` 改写
   （`B/core/sport/OooOo.java:512-520`，`:514` `setCreateTime(j)`），
   触发点是 `CreditRunViewModel.onCountdownFinished()`（`:1489`）里的
   `requestStartTime()`（定义 `:1131-1133`）；门是上传链上的另一处。
   即便「门」通过一万次，也不会改写任何一条记录的 `createTime`。
5. 唯一相同的地方是「拿不到 `gmttime` 就都用手机钟」：这与官方 `onError → onTimeOk`
   （`RunUploadHelper$OooO00o.java:94-96`）和 `OooO0o()` 的未同步分支
   （`B/core/ServerDate.java:21-23`）是同一条保守默认，不构成校正。
6. **补充（这条容易被忽略）**：官方 `ServerDate.OooO00o()`（异步同步锚点的方法，
   `ServerDate.java:17-19`）**全仓没有调用者**——我逐仓 grep 过，零命中。
   所以官方 `OooO0o()` 里的 `OooO0O0/OooO0OO` 两个锚点**永远是 0**，
   起跑那一刻的 `createTime` 在官方实现里也是 `System.currentTimeMillis()`。
   真正让它变成服务器时间的，只有 `onCountdownFinished` 那次 `Oooo0o(long)`。
   这也说明：**官方的「服务器时间」不是一条常驻时钟，是一次性的改写**；
   把我们的 `ServerClock` 说成「模拟 ServerDate」只在「有校准值」这一点上成立。

#### 真要修，得碰哪些文件（本轮不改）

| # | 文件 | 位置 | 要做什么 |
| --- | --- | --- | --- |
| 1 | `C/data/run/session/RunSessions.kt` | `buildDefault` `:81-106` | 补传 `serverTimeSource`（服务重建路径现在拿不到 `gmttime`） |
| 2 | `C/data/run/session/RunSessionController.kt` | `:75` 的默认值、`:378-390` 的 `attachDependencies` | 默认值保留 `{ null }`（演示/测试），但重建路径必须显式传 |
| 3 | `C/data/AppContainer.kt` | `:148-150` | 已就位，无需改 |
| 4 | `C/data/run/session/RunSessionState.kt` + `RunSessionStore.kt` | `calibratedStartMillis`（`:57`）、编码 `RunSessionStore.kt:74`、解码 `:77-82`（`schemaVersion` 校验在 `:81`） | 已能落盘；**不要动 `schemaVersion`**——对不上会丢弃进行中的会话 |
| 5 | `C/data/run/track/TrackStore.kt` | `calibratedStartEpochMillis` 写 `:612`、读 `:527`（blob 键声明 `:492`） | 已就位 |
| 6 | `C/data/run/upload/RunUploadPacket.kt` | `:86` 的优先级 | 已就位（校准值 > 首条样本 > now） |
| 7 | `C/data/run/upload/RunUploadRepository.kt` | `:44` | 若要逐字对齐官方，把毫秒比较换成 `toMinutes(...) <= 5`（截断语义） |
| 8 | `HttpRunUploadGateway` / `RunUploadGateway` | `HttpRunUploadGateway.kt:27` / `RunUploadGateway.kt:13` | 已就位；注意它吞异常返回 `null` |

#### 修了也存在的风险（写下来，别当成能消除）

1. **进程重建**：`gmttime` 还没回来进程就被杀，`calibratedStartMillis` 仍是 `null`，
   上传退回手机钟。官方同样（它的 `createTime` 也停在起跑时的手机钟值），属**对齐**；
   但**不要**为了「看起来有值」编一个。
2. **校准失败是静默的**：`serverTimeSource()` 抛异常 → `:198` 的 `?: return@launch`
   → 什么都不写；成功才有诊断行（`:203-208`）。失败时看不出这次是不是手机钟。
   建议（不改代码）补一条对称的 `DiagnosticsStore` 记录。
3. **时区**：`startTime` 是 epoch 毫秒，不带时区；但 `SavedRun.startedAt` 是
   `LocalDateTime`（`TrackStore.kt:33`，由 `RunSessionController.kt:739` 的
   `localDateTime()` 按**写记录时的设备时区**换算）。若中途改过时区，这个 legacy 字段会偏；
   `startTime` 不受影响（走 `RunUploadPacket.kt:86`），**别把两者混为一谈**。
4. **两次 `gmttime` 的时刻不同**：官方在倒计时结束那刻请求（`onCountdownFinished`），
   我们也在 `start()` 后立刻请求（`:161`），但两次请求的往返抖动仍在。
   `ServerClock` 用 `elapsedRealtime` 外推（`ServerClock.kt:39` 的 `now()`、`:47-52` 的 `sync()`），
   起跑时刻被重新投影（`RunSessionController.kt:200`）；**做不到逐毫秒等于官方**，
   保证的是「同口径、同秒级」。
5. **`setCreateTime` 的语义**：官方**改写** `createTime` 而不动 `timestamp`（flag）
   ——`OooOo.java:417-418` 起跑时两个都写成同一个值，`:514` 只改 `createTime`。
   我们照此拆成 `startedAtEpochMillis`（flag）与 `calibratedStartMillis`（startTime）
   （`TrackStore.kt:42`、`:50`；上传时 `RunUploadPacket.kt:179` 用前者作 flag、`:86` 用后者作 startTime）。
   改动时别把 flag 也校准了。

---

## 8. 完成态映射逐分支复核

### 8.1 线上实际走哪条链：计分跑走链 B，链 A 的判据状态机没有调用者

先交代「谁的字节码是我真读过的」——这一条决定了下面每个「未证实」的分量。

**APK 加固，工作树里的 jadx 树是内存 dump 恢复出来的。** `apk/base.apk` 里只有一个 71 MB 的
`classes.dex`，而它的头部只声明 30 个类（`~/Android/Sdk/build-tools/37.0.0/dexdump -f
analysis/dump/classes.dex` → `class_defs_size : 30`），其中没有一个业务类：真代码是运行时解到内存再
`dex2oat` 的。`analysis/jadx-business/` 取自 `analysis/extracts/memdex5/`（`analysis/dump/business.dex`
即其中一份，8.8 MB / 8838 个类）。**内存 dump 不是完整安装包**：外层 Activity 的方法体大量被剥成
native——`RunRandomActivity` 在 dex 里只剩 `<clinit>`/`<init>`/一个桥接 `getPresenter` 有字节码，
`finishSport`/`initData`/`passPoint`/`setFivePoint`/`updatePassIcon` 全是
`access 0x0101 (PUBLIC NATIVE)`、`code : (none)`；`RunCreditActivity` 同（`autoFinishSport`、
`showLoadingDialog`、`showSubmitDialog` 全 native）；`OutdoorRunActivity.showFinishConfirmDialog` /
`showUploadDialog` / `showCountdown` 是 `PRIVATE FINAL NATIVE`，只剩 `access$…` 合成桥。
所以下表每行都标了证据来自哪一侧。

| 链 | 路径与证据 | 证据强度 |
| --- | --- | --- |
| **B（ViewModel）——实际在跑** | 结束确认对话框的回调 → `CreditRunViewModel.finishRun(true)` / `OutdoorRunViewModel.finishRun(true)` → `startUpload()`（`credit/CreditRunViewModel.java:1189`，调用点 `:1382`）→ `RunUploadHelper.OooO0O0(context, 1, mTotalTime, mTotalDis)`（定义 `RunUploadHelper.java:158`）→ **`setComplete(true)`（`:285`）、`setUnCompleteReason(0)`（`:286`）** | **dex 实测**：`CreditRunActivity$OooO0o.onCancel/onConfirm` 里确有 `invoke-virtual CreditRunViewModel.finishRun:(Z)V`（`/tmp/business_dump.txt` 偏移 `2435ae`、`2435de`）；`OutdoorRunActivity$OooO0o` 同（`248666`、`248696` → `OutdoorRunViewModel.finishRun:(Z)V`）。jadx 侧同行：`mvi/run/CreditRunActivity.java:198`、`:205`；`OutdoorRunActivity.java:234`、`:241` |
| **B 的回调是谁挂的** | `showFinishConfirmDialog` → 该类 | **部分未证实**：`showFinishConfirmDialog` 是 native（dex 实测 `PRIVATE FINAL NATIVE`），**不建包、去对话框**这段看不见；能证的是 `access$showFinishConfirmDialog` 的 `PUBLIC STATIC FINAL SYNTHETIC` 桥存在、且 `OooO0o`（构造参数 `(Z, CreditRunActivity)`）是唯一调 `finishRun` 的回调类。缺的证据：`showFinishConfirmDialog` 的 Java 体，或一次带堆栈的 runtime hook |
| **A（Presenter）** | 唯一把 `mStatus` 变成正文的地方是 `CreditRunPIml.getSportRecord()`（`CreditRunPIml.java:511`）：`mStatus != 1` → `complete=false` + `getUnCompleteReason()`（`:516-522`）→ `setComplete`/`setUnCompleteReason`（`:550-551`）。唯一调用者是 `BaseRunPImpl$OooOO0O.call()`（`BaseRunPImpl.java:561`，接口 `:518`），`OooOO0O` 只由 `uploadRecord()` 的 `new OooOO0O().OooO00o()` 创建（`:2585`） | `getSportRecord` 与 `uploadRecord` 都是**有字节码的**（jadx 正常反编译）；`uploadRecord()` 的调用点 `BaseRunPImpl.java:2517` 落在 jadx 失败块里（`:2520-2521` `UnsupportedOperationException`），**读不出谁调** |
| **A 能不能发出包** | `saveSportRecord()`（`BaseRunPImpl.java:2042`）→ `Oooo00O()`（`OooOo.java:476`，即「本地记录 `isUpload()` 仍为 false」）→ `uploadScore()`（`:2588`）→ `emitSenseData()`（`:1298`）→ `uploadRecord()` | 有字节码。`Oooo00O()` 只在 `BaseRunPImpl.java:2051`、`BaseDueRunPImpl.java:1655` 被调用——**计分跑/顺序跑/终点跑经 VM 上传的路径不会回头走它**（VM 自己在 `RunUploadHelper.java:285-286` 组装包） |

- **`getTipMsgAndSetStatus()` 全仓没有调用者。** 证据是 dex 级的：在**唯一**含该字符串的 dex 里
  （`business.dex`，与内存 carve 同一文件），4 个方法定义（`RunRandomPImpl.java:151`、
  `RunSequencePImpl.java:84`、`RunEndPImpl.java:143` 与 abstract 的 `CreditRunPIml.java:579`）
  加 1 个接口声明（`mvi/run/OooOo.java:10`），**`invoke` 指令零条**
  （`grep -c "invoke.*getTipMsgAndSetStatus" /tmp/business_dump.txt` → 0）。
  注意这只覆盖能看到的 5 个 dex 类：`classes.dex` 被掏空、`OutdoorRunActivity` 一类的方法体是 native，
  **若某个 native 方法体里有调用，静态查不到**。缺的证据：jadx 的 xref 之外，一次 runtime hook
  或 `RunCreditActivity` 的原生体。
- `mStatus` 的另一处写点是 `CreditRunPIml.giveUpSportRecord()` 的 `:590`（`mStatus = 2`），
  那是 ≤30 s 放弃路径，不上传。

**结论**：计分跑/顺序跑/终点跑的结束，走的是链 B，正文里的两个字段被
`RunUploadHelper.java:285-286` 写成 `complete=true`、`unCompleteReason=0`，**与完赛情况无关**；
判据状态机（`getTipMsgAndSetStatus` + `getUnCompleteReason`）在能看到的字节码里没有任何调用者，
是「算了但没发」的路径。我们发的是真实判定（`RunCompletion.outcomeOf`，`RunCompletion.kt:99-117`），
**与线上实际包不同源**——这不是 bug，是一个必须说明的取舍，见 8.7。

> 这一节改写的原因：8.1 初稿把链 A 写成「唯一瓶颈是 `uploadRecord()` 落在 jadx 失败块里」，
> 又把 `RunRandomActivity:55/:66`、`RunEndActivity:71`、`RunFreeActivity:77/:88` 当成「presenter
> 完成路径可达」的证据。**那段证据撤回**：`RunRandomActivity.java` 是从含被掏空 `classes.dex` 的
> dump 里恢复的，类的 `switch` 表与 `R$id` 补全过，dex 里这些方法本身是 `PUBLIC NATIVE`。
> 它证明不了任何一条链在跑。dex 能证明的只有一条：`finishRun(Z)V` 的调用点在
> **`CreditRunActivity$OooO0o` 与 `OutdoorRunActivity$OooO0o` 里**，即对话框回调。

### 8.2 `policy` 到实现类：官方 0/1/2 三台机器，我们三支都已接上（2 支靠 8.6 复核）

| policy | 官方入口 | 判据机器 | 我们的分支 |
| --- | --- | --- | --- |
| 0 | `mvi/run/RunRandomActivity.java:17`（`extends RunCreditActivity<OooOo>`） | `RunRandomPImpl.java:151-212`、`:263-265` | 随机支（`sequential = false`） |
| 1 | `mvi/run/RunSequenceActivity.java:13`（`extends RunRandomActivity`） | `RunSequencePImpl.java:84-120`、`:150-152` | 顺序支 |
| 2 | `mvi/home/run/RunCreditFragment.java:1537`（`policy == 2` → `RunEndActivity`；`:1472` 同时说明 `policy != 0/1` 时是 `RunFreeActivity`/`RunEndActivity` 二选一） | `RunEndPImpl.java:143-199`、`:273-275` | **有独立支**：`destinationOutcome`（`RunCompletion.kt:128-150`）；分支选择用 `final.launch.policy`（`RunSessionController.kt:583`）。`RunLaunch.sequential`（`RunViewModel.kt:790` `state.policyMode == RunMode.SEQUENCE`）只是收点逻辑的旧字段，**不参与判定**。终点半径官方是 `<= 25.0d`（`core/sport/OooOO0.java:13-14`），与我们 `CHECKPOINT_RADIUS_METERS = 25.0` 同值；链与残差见 8.6 |
| 其它/未下发 | —（`RunPolicy.kt:17-19` 注释说官方路由到随机 VM） | — | `RunMode.UNKNOWN` → 随机支 |

### 8.3 `outcomeOf` 逐分支（我方 `RunCompletion.kt:99-117`）

#### 判据表

| # | 官方判据（file:line） | 我方对应（`RunCompletion.kt`） | 判定 |
| --- | --- | --- | --- |
| 1 | `mTotalTime <= 30` → `mStatus = 2`（`RunRandomPImpl.java:160-161`、`RunSequencePImpl.java:91-92`、`RunEndPImpl.java:152-153`；阈值 `o00OoO0o/OooO0OO.java:19` `OooOOO = 30`，取值 `:41-43`） | 三支各自开头 `durationSeconds <= MIN_UPLOAD_TIME_SECONDS` → `REASON_SHORT`（`:136`、`:164`、`:190`；常量 `:45`） | **一致**（同为 `<=`，且同为整数秒） |
| 2 | 随机成功：`mDisEnough && mPassEnough && mAssesPass && mTotalTime >= mSelMinRunTime` → 1（`RunRandomPImpl.java:167` 条件、`:168` 写 `mStatus = 1`） | 四个标志位 `:191-194`，成功判定 `distanceEnough && passEnough && assessPass && timeEnough`（`:196-197`） | **一致**（四项、同一与顺序无关） |
| 3 | 随机失败序：`!mAssesPass`→4（条件 `:176`，写 `:177`）、`!mPassEnough`→5（`:182`/`:183`）、`mTotalTime < mSelMinRunTime`→10（`:189`/`:190`）、else→6（`:196`/`:197`）（`RunRandomPImpl.java:176-202`） | `!assessPass`→`REASON_SHORT`、`!passEnough`→`REASON_PASS`、`!timeEnough`→`REASON_TIME`、else→`REASON_DISTANCE`（`:198-201`） | **一致**（分支顺序逐个相同） |
| 4 | 顺序成功：`mDisEnough && mSequenceFinish && mTotalTime >= mSelMinRunTime` → 1（条件 `RunSequencePImpl.java:95`，写 `:96`） | `distanceEnough && last?.passed == true && timeEnough`（`:171-172`） | **一致**（`last` 的定义见 #6） |
| 5 | 顺序失败序：`!mSequenceFinish`→9（`:102`/`:103`）、`mTotalTime < mSelMinRunTime`→10（`:106`/`:107`）、else→6（`:110`/`:111`）（`RunSequencePImpl.java:102-113`） | `last?.passed != true`→`REASON_SEQUENCE`、`!timeEnough`→`REASON_TIME`、else→`REASON_DISTANCE`（`:173-175`） | **一致** |
| 6 | `mSequenceFinish`：从**末尾**扫，跳过 `position == 999`，第一个非 999 点的 `isPass`（`RunSequencePImpl.java:44-53`，`mPointSize = position + 1` `:50`）；运行中过点时 `i == mPointSize - 1`（`:181-182`） | `checkpoints.filter { it.position != SENTINEL_POSITION }.maxByOrNull { it.position }` 的 `passed`（`:170`、常量 `:79`） | **一致**（结构相同）；**未证实**的一点：我们假定 `position` 就是官方 `mPointSize - 1` 的那个下标（`RunFivePoint.position` 注释 `RunReportBuilder.kt:34-35`、`CheckpointRepository.kt` 的 0 基结论见 §2.3 的子行 `position`）。缺的证据：一次顺序跑的实际点位下发表与官方 `FivePoint.position` 对照 |
| 7 | `mPassEnough`：全表重扫 `isPass && isFixed != 1`，`i >= 2`（`RunRandomPImpl.java:316-329`；恢复时同式 `:51-65`） | `checkpoints.count { it.passed && !it.isFixed } >= 2`（`:194`） | **一致**（谓词与阈值同）；**未证实**：两份列表是否同一集合（§6.12）。注：VM 的 `mPassCount++` 计数器（`CreditRunViewModel.java:586-592`）**不重扫**，但它只喂 VM 的 `isSportComplete`（`:1457-1473`），**不进正文**（链 B 恒 true），所以不影响本判定 |
| 8 | `mAssesPass`：任一 `isPass && isFixed == 1` 的点（`RunRandomPImpl.java:55-59`、`:289-292`；顺序跑 `RunSequencePImpl.java:174-176`） | `checkpoints.any { it.passed && it.isFixed }`（`:193`） | **一致**（谓词同）。**未证实**一点：官方是「一旦为真就不再复位」的累积标志（全部写点都是 `if (!mAssesPass) mAssesPass = true` 或直接 `= true`，没有 `false` 写入），我们是每次收尾时对最终列表**重算**。两者只有在「过点后被服务端删点 / 列表被替换」时才会分叉；缺的证据是这类点集变更的样本 |
| 9 | `mDisEnough`（阈值与取整）：`Utils.OooOOOO(mTotalDis) >= Utils.OooOOOO(mSelDistance)`（`BaseRunPImpl.java:1163`；`Utils.java:338-340` = `new BigDecimal(km + 1.0E-7).setScale(2, ROUND_DOWN)`；`mSelDistance` 是 `int` 字段（`BaseRunPImpl.java:218`）） | `round2(meters/1000 + 1e-7) >= round2(sel/1000 + 1e-7)`，`round2` 用 `HALF_UP`（`:229-230`；`distanceEnough` 在 `:226-227`） | **不一致（取整方向）**——见下面的实测；其余（同一个 `+1e-7`、同两位小数、同公里单位）一致 |
| 10 | 恢复路径的 `mDisEnough` 用**未取整**的原始米：`myLocation.getTotalDis() >= mSelDistance`（`BaseRunPImpl.java:1197`） | 无对应（我们只在结束时算一次） | **不一致（官方自身内部矛盾）**：同一次跑步，未重启与重启后可能得到不同的 `mDisEnough`。我们不模拟这条路径，属**已知取舍**，见 8.8 |
| 11 | **`selRunTime` 的两个运算符不一致**：成功支用 `mTotalTime >= mSelMinRunTime`（随机 `:167`、顺序 `:95`、终点 `:161`），失败支用 `mTotalTime < mSelMinRunTime`（随机 `:190`、顺序 `:106`、终点 `:176`） | 成功支 `durationSeconds >= selRunTimeSeconds`（`timeEnough`，`:143`/`:166`/`:192`），失败支 `!timeEnough` 即 `<` | **一致（本身自洽）**：`>=` 与 `<` 是互补式，`==` 落在成功侧；三支同构。唯一的风险不在运算符，在**入参来源**——`selRunTime` 与规则不同源（§0 的 `selRunTime` 行、§6.7），跨会话规则变更时两边可能拿到不同值 |

#### 第 9 条的实测（这不是理论差异）

Java 21 直接跑官方那两个式子（`Utils.OooOOOO` 的 `RoundingMode.DOWN` vs 我们的 `HALF_UP`）：

```
1000.0   official=1.00 ourRound2=1.00  flip=false
1495.0   official=1.49 ourRound2=1.50  flip=true
1496.0   official=1.49 ourRound2=1.50  flip=true
1499.0   official=1.49 ourRound2=1.50  flip=true
1499.7   official=1.49 ourRound2=1.50  flip=true
1499.99  official=1.49 ourRound2=1.50  flip=true
1500.0   official=1.50 ourRound2=1.50  flip=false
1505.0   official=1.50 ourRound2=1.51  flip=true
1549.0   official=1.54 ourRound2=1.55  flip=true
1550.0   official=1.55 ourRound2=1.55  flip=false
```

`selDistance = 1500` m 时官方阈值是 `1.50`：距离落在 **`[1495, 1500)` 米**，
官方判「不够」（`mDisEnough = false` → `mStatus = 6` → `unCompleteReason = 1`），
我们判「够」（可能 `complete = true`）。一般地说，只要该距离的公里值第三位小数 ≥ 5，
两边就分叉；分叉带宽最多 5 米，且只在其余三项都通过时才会改变最终判定。

**这是 §2 表里 `complete`/`unCompleteReason` 两行判「等价」之外的一条条件性差异**，
已在 §2.1 末尾单列；修法是把 `RunCompletion.round2` 的 `RoundingMode.HALF_UP` 改成 `DOWN`
（本轮不改代码）。

#### 理由码表（`getUnCompleteReason`，`RunRandomPImpl.java:215-230`）

| `mStatus` | 官方发 | 场景 | 我方常量 |
| --- | --- | --- | --- |
| 2 / 4 | 2 | ≤30 s；评估点未过 | `REASON_SHORT = 2`（`:61`） |
| 5 | 3 | 普通点不足 | `REASON_PASS = 3`（`:64`） |
| 6 | 1 | 距离不足 | `REASON_DISTANCE = 1`（`:67`） |
| 9 | 9 | 顺序跑未跑完 | `REASON_SEQUENCE = 9`（`:70`） |
| 10 | 10 | 时长不足 | `REASON_TIME = 10`（`:73`） |
| 其它（含 1） | 0 | 正常完成 | `complete = true → 0`（`:145`、`:172`、`:196-197`） |

`RunEndPImpl.java:202-211` 的码表不同（`:204` 把 4 也映射成 2、没有 5、没有 9），
印证 policy 2 是另一台机器——见 8.6。

### 8.4 官方 flag setter 全表（阈值与运算符）

| flag | 写点 | 阈值/运算符 | 说明 |
| --- | --- | --- | --- |
| `mDisEnough` | `BaseRunPImpl.java:1163` | `Utils.OooOOOO(mTotalDis) >= Utils.OooOOOO(mSelDistance)`，`DOWN` 两位小数 | 每次距离更新重算（`distanceChanged` `:1155` 起；`distance >= 10.0` 才进 `:1159-1163`） |
| | `BaseRunPImpl.java:1197` | `myLocation.getTotalDis() >= mSelDistance`（**原始米**，`mSelDistance` 是 int） | 恢复跑步时覆写（`drawOldLocus` `:1174` 起，`:1182` 重读规则） |
| | `BaseRunPImpl.java:1757` | `bundle.getBoolean("save_dis_enough")` | 进程重建恢复；写点 `:1969` |
| `mAssesPass` | `RunRandomPImpl.java:59` | 恢复扫描：任一点 `isPass && isFixed == 1` → `true` | 只置真，无复位（`:51-65`） |
| | `RunRandomPImpl.java:291` | 过点回调：该点 `isFixed == 1`，且 `!mAssesPass` 才写 | 同上 |
| | `RunSequencePImpl.java:174-176` | 过点回调：该点 `isFixed == 1 && !mAssesPass` | 同上 |
| | `BaseRunPImpl.java:1763` | `bundle.getBoolean("save_asses_pass")` | 恢复；写点 `:1971` |
| `mPassEnough` | `RunRandomPImpl.java:63-64` | 恢复扫描 `i >= 2`（`i` = `isPass && isFixed != 1` 的计数） | 只置真 |
| | `RunRandomPImpl.java:327-328` | 过点后全表重扫：`!mPassEnough && i >= 2` | 同上 |
| | `RunSequencePImpl.java:178-179` | **无条件** `!mPassEnough → true`（顺序跑只要进过 `passFivePoint` 就置真） | 顺序跑的 `mPassEnough` 不参与判定（`:95` 用的是 `mSequenceFinish`） |
| | `BaseRunPImpl.java:1760` | `bundle.getBoolean("save_pass_enough")` | 恢复；写点 `:1970` |
| `mSequenceFinish` | `RunSequencePImpl.java:44-53` | 恢复：从末尾扫，第一个非 999 点的 `isPass`（同时把 `mPointSize` 设为 `position + 1`，`:50`） | - |
| | `RunSequencePImpl.java:181-182` | 过点：`i == mPointSize - 1`，且 `!mSequenceFinish` 才写 | `mPointSize` 初值 0（`:30`） |
| | `RunSequencePImpl.java:136` | `bundle.getBoolean(SAVE_SEQUENCE_FINISH)` | 恢复；写点 `:157` |
| `mStatus` | `RunRandomPImpl.java:161/168/177/183/190/197`、`RunSequencePImpl.java:92/96/103/107/110`、`RunEndPImpl.java:153/162/170/177/184`、`CreditRunPIml.java:590` | 见 8.3 | **全部位于 `getTipMsgAndSetStatus()` 内（无调用者）+ 放弃路径** → 线上包里恒 `mStatus = 0` |

### 8.5 两个门是两回事，没有混用

| 门 | 官方 | 我们 | 运算符 |
| --- | --- | --- | --- |
| ① 状态机「太短」（只决定正文 `complete`） | `mTotalTime <= o00OoO0o.OooO0OO.OooO0o0()`（`RunRandomPImpl.java:160`、`RunSequencePImpl.java:91`、`RunEndPImpl.java:152`；阈值 `o00OoO0o/OooO0OO.java:19` `OooOOO = 30`，取值 `:41-43`，类在 `analysis/jadx-entity/sources/o00OoO0o/OooO0OO.java`） | `durationSeconds <= MIN_UPLOAD_TIME_SECONDS`（`RunCompletion.kt:136`/`:164`/`:190`，常量 `:45`） | `<=` → 正好 30 s 判「太短」；**两边一致** |
| ② 本地「干脆不发」（决定建不建包） | 计分跑/顺序跑/终点跑：**只有 30 s**——VM `CreditRunViewModel.java:1368`（`<= 30` → `:1369-1374` 放弃），presenter `RunRandomPImpl.java:98`（`:99-100` 放弃）；顺序跑不覆写 `finishSport`（全文无 `finishSport`，grep 零命中），继承 `RunRandomPImpl`；终点跑 `RunEndPImpl.java:93`（`> 30` 才走 `:109` `saveSportRecord()`，否则 `:112` 放弃） | `isUploadable = durationSeconds > MIN_UPLOAD_TIME_SECONDS && distanceMeters >= MIN_UPLOAD_DISTANCE_METERS`（`RunCompletion.kt:81-82`），在 `RunSessionController.kt:287` 对**所有 policy** 生效 | 取反后 `> 30` **且** `>= 100`；**多了一道 100 m** |
| ③ 本地「干脆不发」（自由跑专用） | 自由跑 `RunFreePImpl.java:305`：`mTotalTime <= 30 || mTotalDis < 100.0` → 放弃；VM `mvi/sport/outdoor/OutdoorRunViewModel.java:1880` 同式 | 同 ②（我们只有这一处门） | 官方自由跑与我们的 `isUploadable` **逐字等价**；差别只在作用域 |
| ④ 自由跑 VM 的「完赛」判据（只决定**弹窗文案**，不进正文） | `mvi/sport/outdoor/OutdoorRunViewModel.java:1880` 的 `if` 是 `finishRun(boolean)`（`:1867` 起）里的「放弃」：`:1881-1885` 收尾后 `return`，`:1886` 之后才 `recordHelper` 写记录；另有一处同式 `isSportComplete()` 在 `credit/CreditRunViewModel.java:1457-1473`（`:1458` 也是 `mTotalDis < 100.0d \|\| mTotalTime <= 30`），**唯一调用点是弹窗文案** `:1066 buildFinishTip` 里的 `:1075`（`!isSportComplete() ? "未达成跑步条件" : msg_finish_complete`） | 无对应（我们的结束文案不走这个判据） | **不影响正文**；列在这里是为了证明「`> 30` 的发送门」与「`<= 30` 的状态机门」之外还有同阈值比较，但它只喂 UI / 放弃分支 |

**结论：两个门没有混用。** ① 是状态机内部的判据（产出 `mStatus`，只影响正文），
②/③ 是发送前的闸门（产出「发不发」）。它们共用同一个阈值 30，但方向相反
（① `<=` 判短、② `> 30` 才发），代码里也是两个独立调用点
（`RunCompletion.outcomeOf` 内部 vs `RunSessionController.kt:287`），**没有合并，也没有互相替代**。

**但 100 m 门的作用域抄错了**：它是自由跑（③）的门。计分跑/顺序跑/终点跑的官方路径
**不查距离就直接发**，正文里写 `complete=false` + `unCompleteReason=1`（`mStatus = 6`）。
影响：一次 60 s / 40 m 的计分跑，官方会传，我们连包都不建（记录仍在本地、可手动重试）。
修法是给 `RunSessionController.kt:287` 加 policy 判断：只有自由跑（`RunLaunch` 的
`policy` 为自由跑值 / `RunMode` 非计分）才套 100 m。**本任务不改代码。**

### 8.6 policy = 2 是另一台机器：分支我们已有，阈值已证同值

`RunEndPImpl.getTipMsgAndSetStatus()`（`:143-199`）：

```
<= 30s                                    → mStatus = 2   (条件 :152，写 :153)
disEnough && mIsAroundEnd && t >= selMin  → mStatus = 1   (:161 / :162)
!disEnough                                → mStatus = 6   (:169 / :170)
t < selMin                                → mStatus = 10  (:176 / :177)
else                                      → mStatus = 4   (:184)  「没到终点」
```

- **成功判据换成 `mIsAroundEnd`**（`RunEndPImpl.java:273-275` 的 `isSportComplete` 同样是
  `mDisEnough && mIsAroundEnd && mTotalTime >= mSelMinRunTime`）：终点围栏内
  （`isAroundEnd()` `:219-235`，`:230` 取 `runLocationService.OooOO0(fivePoint.getGlat(), getGlon())`
  的返回值，`:234` 返回），不是「过点」。也没有 `mAssesPass` / `mPassEnough` 参与。
  （**顺序提醒**：这里的失败序是 `!disEnough` **先于** `t < selMin`，与随机/顺序跑相反；
  我们的 `destinationOutcome` `:144-149` 已按同一顺序写。）
- **半径已证 = 25.0 m，与我们的常量同值。** 完整链（每一跳都能 `sed`）：
  1. `mvi/sport/BaseRunPImpl.java:899-915 resolveServiceTypeForBind()`：`mPolicy == 2` → `num = 5`（`:912`）；
  2. `core/sport/OooO0O0.java:60-61`：`case 5: oooOOOO = new OooOO0(context);`
     （`OooO00o(Context,int)` 的工厂，`service/RunLocationService.java:285` 的 `onBind` 用它建 `mLocationManager`）；
  3. `core/sport/OooOO0.java:13-14`：
     `return this.OooO0OO.OooO0OO(this.OooOo0o, new SWLatLng(d, d2, -1.0d, -1.0d)) <= 25.0d;`
     ——终点判定的阈值就在这里，`<=`，25.0 米。
  我们这边 `CHECKPOINT_RADIUS_METERS = 25.0`（`CheckpointTracker.kt:26`），
  `destinationOutcome` 用 `destinationDistanceMeters <= CHECKPOINT_RADIUS_METERS`（`RunCompletion.kt:140-142`），
  **阈值与方向都一致**。
- **半径里剩下的两个残差**（不影响阈值，属于口径，缺证据）：
  - 距离算式：官方用 `OooOOO0.OooO0OO(SWLatLng, SWLatLng)`（`OooOO0.java:14` 调的是
    `OooOOO0.OooO0OO`；该方法在 `OooOOO0.java` 内只有调用点 `:427`，定义不在本 dex 里，
    是 bmap SDK 的实现）。我们用 `GeoMath.distanceMeters`（`GeoMath.kt:24-32`，haversine，
    `EARTH_RADIUS_METERS`）。两者在 25 m 尺度上的差是厘米级，但**未证实逐位一致**；
    缺的证据是 `OooOOO0.OooO0OO` 的反编译，或一次「29.9 m vs 25.1 m」的对照样本。
  - 坐标系：官方把终点坐标包成 `SWLatLng(d, d2, -1.0d, -1.0d)`，第三个参数传 `-1.0d`；
    它是不是 GCJ-02/BD-09 标志位，取决于 `SWLatLng` 的构造语义，**未展开**。
    我们两侧都显式 `asSystem(CoordinateSystem.GCJ02)`（`RunSessionController.kt:614-621`）。
- **码表也不同**：`RunEndPImpl.java:202-211`，`:204` 把 4（没到终点）映射成 **2**，与「太短」同码；
  没有 3、没有 9（`:206-209` 只有 6→1、10→10、其它→0）。
- **注意 `finishSport` 里还有一次判定**（`:75`）：`mIsAroundEnd && mDisEnough && mTotalTime >= mSelMinRunTime`
  → 把第 0 个点 `setIsPass(true)` 落库（`:84`），且**在链 A 的 `getTipMsgAndSetStatus` 之外**，
  所以在线上走的链 B 里也照样发生。这是**正文 `fivePointJson` 的副作用**：
  终点跑判成 complete 时，终点点的 `isPass` 会变成 1。我们的对应处理在
  `RunSessionController.kt:272`（调用 `applyDestinationCheckin`，实现 `:577` 起：`POLICY_DESTINATION` 时按同一个三元判据给 index 0 标 passed）。
- **我们**：**已经有终点支**（`destinationOutcome`，`RunCompletion.kt:128-150`），
  判据是 `distanceEnough && aroundEnd && timeEnough`，`aroundEnd` = 最后一帧到
  `launch.checkpoints[0]` 的距离 `<= 25.0`（`RunSessionController.kt:614-621`）。
  与官方逐项对得上：30 s 的 `<=` 门（`:136`）、`mDisEnough`（`:137`）、`mIsAroundEnd`（`:140-142`）、
  `mTotalTime >= mSelMinRunTime`（`:143`）；失败序也一致（`!disEnough→6`、`!timeEnough→10`、
  else→4，见 `:146-148`）。**不是「落在随机支」**——8.2 初稿的那句撤回。
- **§8.3 #2/#3 的行号锚已经改成 `mStatus` 写点**：成功支条件 `RunRandomPImpl.java:167`、
  写 `:168`；失败序 `:177`（4）、`:183`（5）、`:190`（10）、`:197`（6）。
- **是否可达**：`RunPolicy.kt:28` 注释「线上服务器不可用——点路由 404」，所以当前大概率不触发；
  但一旦触发，`policy == 2` 走 `destinationOutcome`（`RunCompletion.kt:111`），不是随机支。
  **未证实**：缺一次 policy=2 的线上规则响应（证明服务端真的会下发 `policy=2` 与超过 0 个 checkpoint）。
- **`isSportComplete` 不是发送门**：`RunEndPImpl.java:273-275` 与 VM 的
  `CreditRunViewModel.java:1457-1473` 都只在**弹窗文案**里被读（见 8.5 第 ④ 行），
  正文的 `complete` 不来自它。残差是「VM 的 `isSportComplete` 多查一道 100 m，presenter 的不查」，
  但两者都不进正文，所以不影响 §2 的判定。

### 8.7 对 `2026-11-02-upload-chain-choice.md` 结论的复核

那份报告的结论我逐条复核过，**不能直接接受**，要分两半看：

1. **「`policy=0` 与 `policy=1` 不需要改」——判据层成立，发送层与取整层不成立。**
   它的依据是 `RunCompletion.kt` 两支与 `RunSequencePImpl.java:84-120` /
   `RunRandomPImpl.java:151-212` 逐分支一致。**我复核后的结论**：
   - 分支**结构与顺序**确实一致（8.3 #1–#8 全部「一致」）。
   - 但有两处**还没证到的输入**（8.3 #6 的 `position` 口径、#7 的列表来源），
     在样本出现前不能写「逐字一致」。
   - `distanceEnough` 的**取整方向不同**（8.3 #9）：`HALF_UP` vs `DOWN`，
     `[S-5, S)` 米带会把 `complete` 从 false 翻成 true。这是 policy=0/1 都受影响的一条，
     **所以「不需要改」对 policy=0/1 也不成立**——至少 `round2` 要改。
   - 终点半径**已证同值 25.0 m**（`OooOO0.java:13-14`；链见 8.6），不是 8.3 初稿里说的
     「假定值」；终点跑剩下的只是算式口径（8.6「半径里剩下的两个残差」），不是阈值。
   - 链 B（线上真正走的）在 `RunUploadHelper.java:285-286` 把两个字段**写死**，
     「不需要改」的准确含义只是「我们发真实判定，不比官方多发或少发任何东西」，
     **不是**「我们的包与官方一致」。官方每一个包都是 `true/0`。
2. **「`policy=2` 需要改」——方向对，但理由要换。** 它写的是「只有随机/顺序两支，
   `RunEndPImpl` 的 3 不存在」；实际是：我们**已经有了**终点支
   （`RunCompletion.destinationOutcome` `:128-150`，判据 `destinationDistanceMeters <=
   CHECKPOINT_RADIUS_METERS`，`RunSessionController.kt:597` 调用 / `:614-621` 计算后传入），
   所以问题不是「没有分支」，也不是「半径没证」：
   官方半径**已证 = 25.0 m**（`core/sport/OooOO0.java:13-14`，链见 8.6），
   与我们 `CHECKPOINT_RADIUS_METERS = 25.0`（`CheckpointTracker.kt:26`）同值。
   真正剩下的只有**距离算式与坐标系口径**（`OooOOO0.OooO0OO` 与 `SWLatLng(...-1.0d)`），
   属「未证实、需要样本」，不动分支逻辑。
   **对 policy=0/1 的「不需要改」同理只到分支层**：结构/顺序一致（8.3 #1–#8），
   但 `round2` 取整方向要改（#9）+ 两处输入口径未证（#6 的 `position`、#7 的列表来源），
   所以「一行不用改」不成立。
3. 它列的「短跑两边可能不同」这一条，本轮查清：计分跑两边都只查 30 s；
   不同的是**我们多了一道 100 m 门**（8.5）。方向相反——是**我们会漏发**，不是官方会漏发。

### 8.8 我方结论（本任务不改代码）

1. **`distanceEnough` 的取整方向要改**：`RunCompletion.round2` 用 `HALF_UP`（`:229-230`），
   官方 `Utils.OooOOOO` 是 `RoundingMode.DOWN`（`core/Utils.java:338-340`）加 `+1e-7`。
   后果见 8.3：`[S-5, S)` 米带会把 `complete` 从 `false` 翻成 `true`。
   改法：`HALF_UP → DOWN`，`+1e-7` 保留。**这条对 policy 0/1/2 全都适用。**
2. **policy=2 的终点半径不用改**：分支已在（`destinationOutcome` `:128-150`），
   官方半径**已证 = 25.0 m**（`core/sport/OooOO0.java:13-14`，链见 8.6），
   与 `CHECKPOINT_RADIUS_METERS = 25.0`（`CheckpointTracker.kt:26`）同值、同 `<=` 方向。
   剩下的只是口径：`OooOOO0.OooO0OO` 的算式与 `SWLatLng(..., -1.0d)` 的坐标系标志，
   **未证实**，缺的证据是该方法的反编译，或一次「29.9 m vs 25.1 m」的对照样本。
   在拿到样本前不建议改常量——改了反而更远离官方。
3. **100 m 门的作用域收窄到自由跑**（`RunSessionController.kt:287` 现在对所有 policy 生效）。
   计分跑/顺序跑/终点跑应当像官方一样「不够也发，正文里写 false + reason」。
4. **`complete`/`unCompleteReason` 继续发真实判定**（不回退到官方的恒 `true/0`）。
   理由：官方那两条是「算了但没发」，服务端是否重算**无样本**（§6.1）；
   发真实值至少让服务端的判断有输入。这是**决定**，不是「已证实等价」。
5. **两个门保持分离**，并各自保留 `<=` / `>` 的方向（8.5）；不要把 `MIN_UPLOAD_TIME_SECONDS`
   从「状态机判据」与「本地发送门」合成一个函数。
6. 明确记为**未证实**、需要样本的：`mTotalTime` 的秒取整方式（我们是
   `final.accumulatedMillis / 1000` 向下取整，`RunSessionController.kt:580`；
   官方是 `long` 秒计数器 `OooOOO.java:363-366`）、`mPassEnough` 的列表来源（§6.12）、
   终点距离的算式与坐标系（8.6 两个残差）、服务端是否重算 `complete`、
   `RunEndPImpl.isAroundEnd()` 取的 `getRunLocationService()` 与 `onBind` 里建的
   `mLocationManager` 是否同一个实例（`RunLocationService.java:285` 建、`:118-124` 用；
   `BaseRunPImpl.setRunLocationService` 的传参点未展开——**这不影响 25.0 m 阈值本身**，
   只影响「终点跑到判定时到底绑定的是不是 policy 2 那个 service」）。
