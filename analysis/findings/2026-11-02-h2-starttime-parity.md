# H2：`startTime` 来源核对（2026-11-02）

只读核对。本任务**没有改动任何生产代码**，唯一新增文件就是本文。

**路径缩写**（每条引用都能原样 `sed -n "<行>p"` 复现）：

- `B/` = `analysis/jadx-business/sources/com/zjwh/android_wh_physicalfitness/`
- `E/` = `analysis/jadx-entity/sources/com/zjwh/android_wh_physicalfitness/`
- `C/` = `client/app/src/main/java/com/campusrun/client/`

**证据强度定义**：**confirmed** = dex 里直接看到该语句；**derived** = 由多条 confirmed 事实
推出来的必然结果；**unverified** = 关键一环缺证据（native 代码、不在 dump 里的 dex 等）。

**行号漂移说明**：`C/` 在其它 worker 手里一直在改，本文所有 `C/` 引用都是**本轮现场 `sed` 过的
版本**（`RunSessionController.kt` 的 `requestStartTime` 在 `:194`、`calibrated` 在 `:200`，
`RunUploadPacket.kt` 的 `startedAt` 在 `:86-88`）。行号只作定位，**以正文内容为准**。

---

## 0. 结论表

| 问题 | 结论 | 证据强度 |
| --- | --- | --- |
| **Q1** `UploadFormatEntity.startTime` 从哪来 | 来自 `SportRecord.createTime`。创建记录时写一次（=`ServerDate.OooO00o.OooO0o()`），倒计时结束后 `requestStartTime()` 发一次 `gmttime`，成功后 `Oooo0o(long)` 把它**覆盖成 `gmttime` 的返回值**。`Oooo0o(long)` 全仓**只有 3 个调用点**，三个都挂在这条 `gmttime` 回调上，**跑步中没有任何其它代码改 `createTime`**。 | 写点 confirmed；覆盖点 confirmed；`Oooo0o` 调用点全集 confirmed；**「只在起跑那一刻触发一次」自由跑 confirmed**（`BaseRunActivity.showTimeDown()` 3 秒 `postDelayed` → `setStartAndFivePoint()` → `requestStartTime()`，全 Java），**评分跑 derived**（两条候选倒计时终点都调 `requestStartTime()`，但 native `showCountdown()` 走哪条 unverified） |
| **Q2** `SportRecord.timestamp` 与 `createTime` 是否总相等 | **不总相等。** 创建时两者同值（`OooOo.java:417`/`:418`）；`timestamp` 在 zjwh 包里**只有这一处写入**、全程不再动；`createTime` 有**第二处写入**（`:514` 的 `Oooo0o(long)`）。`gmttime` 成功的那一刻起两者就可能有差值，差值 = `gmttime` 答案 − 开跑时刻。 | `timestamp` 唯一写入点 confirmed；`createTime` 两个写入点 confirmed；「差值不恒为 0」derived（需要 `gmttime` 成功，正常情况下必然成功） |
| **Q3** 我们发的 `startTime` 是什么 | `startMillis` = `RunSessionController` 里**开跑那一刻在（新同步的）服务器钟上的投影**：`serverClock.now() - (clock() - startElapsed)`。语义上等于「起跑瞬间的服务器时间」，**不是第一次 GPS 定位、不是倒计时结束、也不是手机原始墙钟**（`gmttime` 成功时）。这条链路 **`derived`：与官方最终 `createTime` 同一时刻同一口径，差一个 RTT 量级（秒级）**。**唯一遗留偏差**：`calibratedStartEpochMillis == 0` 的旧记录会退回**第一个 GPS 采样点的时间**（`C/.../RunUploadPacket.kt:86-88`），这条路径确实错。 | 当前路径 derived（无法 dex 证明，官方同链路也走 gmttime）；旧行退路 confirmed（代码就是这么写的）；`objectKey` 跨小时的量化见 §3.5 |

一句话版本：**`startTime` 的「语义」已经对齐，「取值来源」也已经对齐；只剩旧数据退路一条**
（以及一个只在设备时区非中国时才会触发的 `objectKey` 前缀问题，见 §3.5）。

---

## 1. Q1 —— 官方 `startTime` 的完整来源链

### 1.1 记录创建：`timestamp` 与 `createTime` 同时写同一个值

`B/core/sport/OooOo.java:412-418`（`Oooo000(int,int,int,int,int,int,String)` 内部）：

```java
412: long jOooO0o = ServerDate.OooO00o.OooO0o();
413: SportRecord sportRecord = new SportRecord();
414: this.OooO00o = sportRecord;
415: sportRecord.setUid(o00O0O0O.OooO00o().OooO0O0());
416: this.OooO00o.setUnid(i3);
417: this.OooO00o.setTimestamp(jOooO0o);
418: this.OooO00o.setCreateTime(jOooO0o);
...
421: this.OooO00o.setUuid(Utils.Oooo0o());
```

`ServerDate.OooO0o()` 本身（`B/core/ServerDate.java:21-23`）：

```java
21: public final long OooO0o() {
22:     return (OooO0O0 == 0 || OooO0OO == 0)
23:         ? System.currentTimeMillis()
24:         : (SystemClock.elapsedRealtime() - OooO0O0) + OooO0OO + OooO0Oo;
```

锚点由 `B/core/ServerDate$aSyncServerDate$1.java:28-33` 写入：

```java
ServerDate.OooO0O0 = SystemClock.elapsedRealtime();
ServerDate.OooO0OO = System.currentTimeMillis();
ServerDate.OooO0Oo = l.longValue() - ServerDate.OooO0OO;
```

即：**没同步过 → 手机墙钟；同步过 → 单调钟外推的服务器时间**。
静态字段 `OooO0O0/OooO0OO/OooO0Oo` 是**进程级**的，不持久化（`ServerDate.java:13-15`）。

### 1.2 覆盖点：`Oooo0o(long)` 只改 `createTime`

`B/core/sport/OooOo.java:512-520`：

```java
512: public void Oooo0o(long j) {
513:     if (OooOOo() != null) {
514:         OooOOo().setCreateTime(j);
515:         try {
516:             Utils.OooOo0o().saveOrUpdate(OooOOo());
```

`B/core/sport/OooOo.java:534-542`（对照：结束时间是另一个方法，写的是手机墙钟）：

```java
534: public void Oooo0oO() {
...
537:     OooOOo().setStopTime(System.currentTimeMillis());
```

### 1.3 `Oooo0o(long)` 的全部调用点 —— 只有 3 个

`grep -rn "Oooo0o("` 会因为名字混淆（`Utils.Oooo0o()`、`OooOOOooo0o()` 等）命中几百处，所以按
「接收 `long` 的那一个」精确检索 `OooOo.OooO().Oooo0o(`：

| # | 位置 | 所在类 | 触发者 |
| --- | --- | --- | --- |
| 1 | `B/mvi/sport/BaseRunPImpl.java:505` | 内部类 `OooOO0 implements OooO0O0`（`:500-511`） | `requestStartTime()`（`:894-896`）发 `CommonApiManager.o000Oo0(new OooOO0())` |
| 2 | `B/mvi/sport/outdoor/OutdoorRunViewModel.java:137` | 内部类 `OooO00o implements OooO0O0`（`:132-143`） | `requestStartTime()`（`:1440-1442`） |
| 3 | `B/mvi/sport/credit/CreditRunViewModel.java:136` | 内部类 `OooO00o implements OooO0O0`（`:132-143`） | `requestStartTime()`（`:1131-1133`） |

三处回调体完全一致：

```java
public void onSuccess(Long l) {
    if (l != null) {
        com.zjwh.android_wh_physicalfitness.core.sport.OooOo.OooO().Oooo0o(l.longValue());
    }
}
```

`BaseRunPImpl.java:894-896`：

```java
894: private final void requestStartTime() {
895:     kotlinx.coroutines.flow.OooOO0O.Oooo0OO(CommonApiManager.OooO00o.o000Oo0(new OooOO0()), ViewModelKt.getViewModelScope(this));
896: }
```

网络层（`B/net/CommonApiManager.java:597-599`）：

```java
597: public final OooO o000Oo0(com.zjwh...net.OooO0O0 oooO0O0) {
598:     return RequestManager.OooO0o0(RequestManager.OooO00o, new CommonApiManager$getSystemTime$1(null), oooO0O0, 0, 4, null);
```

`B/net/CommonServer.java:674-676`：

```java
674: @GET("api/v3/getserver/gmttime")
676: Object getSystemTime(@NotNull kotlin.coroutines.OooO0OO<? super BasicBean<Long>> oooO0OO);
```

**结论（confirmed）**：`createTime` 在每个运行周期内最多被改 **1 次**，改成的值是 `GET
api/v3/getserver/gmttime` 的返回毫秒数。没有任何「跑步过程中周期性校准」的代码。

### 1.4 `requestStartTime()` 三个调用点

| 位置 | 上下文 | 性质 |
| --- | --- | --- |
| `B/mvi/sport/outdoor/OutdoorRunViewModel.java:1952` | `onCountdownFinished()`（`:1945-1962`） | 倒计时结束 |
| `B/mvi/sport/credit/CreditRunViewModel.java:1489` | `onCountdownFinished()` 第 1 行（`:1488-1496`） | 倒计时结束 |
| `B/mvi/sport/BaseRunPImpl.java:2104` | `setStartAndFivePoint()` 第 1 行（`:2100`） | 倒计时结束（见 1.5） |

### 1.5 「倒计时结束 → `setStartAndFivePoint()`」链条（本轮新补的关键证据）

之前的疑虑是 `OutdoorRunActivity.showCountdown()` 是 `native`（`B/mvi/run/OutdoorRunActivity.java:922`），
无法证明倒计时用完会回调 `onCountdownFinished()`，因而无法证明 `Oooo0o` 一定会被调用。本轮找到了
**非 native 的那一半**：

`E/common/BaseRunActivity.java:1614-1649`（`showTimeDown()` 的真实实现）：

```java
1614: public void showTimeDown() {
...
1630:     LifecycleOwner lifecycleOwner2 = this.mTimeDownDialog;
1631:     if (lifecycleOwner2 != null) {
1632:         lifecycleOwner2.show();
1633:     }
...
1649:     handler.postDelayed(runnable, Config.MIN_TIMEOUT);
```

`E/common/BaseRunActivity.java:933-943`（`runnable` 的实体）：

```java
933: public static final void showTimeDown$lambda$18(BaseRunActivity baseRunActivity) {
...
939:     LifecycleOwner lifecycleOwner2 = baseRunActivity.mTimeDownDialog;
...
943:     baseRunActivity.getPresenter().setStartAndFivePoint();
```

`Config.MIN_TIMEOUT = 3000`（`E/com/tianmu/config/Config.java:5`；`BaseRunActivity.java:20`
`import com.tianmu.config.Config;`），即**倒计时 3 秒**，到点后 `postDelayed` 的 runnable
调 `presenter.setStartAndFivePoint()`。

`showTimeDown()` 的调用者，是**记录刚创建成功**的分支
（`B/mvi/sport/CreditRunPIml.java:644-652`，`RunFreePImpl.java:430-438` 同构）：

```java
644: public boolean initSportData() {
645:     Object obj;
646:     int iOooo000 = com.zjwh...core.sport.OooOo.OooO().Oooo000(this.mSportType, 0, this.mUnId, this.mSelDistance, this.mSelMinRunTime, this.mPolicy, this.mRunes);
647:     if (iOooo000 == 2 && (obj = ((BasePImpl) this).mView) != null) {
648:         kotlin.jvm.internal.o00Ooo.OooO0Oo(obj);
649:         ((com.zjwh.android_wh_physicalfitness.mvi.run.Oooo000) obj).showTimeDown();
650:     }
651:     this.mIsReStart = iOooo000 == 1;
```

`Oooo000` 的返回值语义（`B/core/sport/OooOo.java:470-473`）：**3** = 记录创建失败
（`:471 if (r9 == 0 || this.OooO00o == null) return 3;`，`r9` 是 `saveBindingId` 的成败标志）；**2** = 保存成功；**1** = 记录已存在
（恢复/重开）。所以「返回 2 → 弹 3 秒倒计时 → 倒计时到点 → `setStartAndFivePoint()` →
`requestStartTime()` → `Oooo0o(gmttime)`」是 dex 直接可证的路径（confirmed）。

**自由跑这条路已经闭环**：`RunFreePImpl:435` 把 `mView` 强转成 `mvi.sport.o00O0O` 调
`showTimeDown()`，实现在 `E/common/BaseRunActivity.java:1614`（`RunFreeActivity` 声明为
`extends BaseRunActivity<mvi.sport.o0OoOo0> implements mvi.sport.o00O0O`，
`B/mvi/run/RunFreeActivity.java:20`，类里没有覆写 `showTimeDown`），整条链 100% 是 Java。

**评分跑（credit）这条路仍差一环（unverified）**：`CreditRunPIml.java:649` 强转成
`mvi.run.Oooo000` 调的是 `showTimeDown()`；实现类有两个候选 —— manifest 里注册的
`CreditRunActivity`（`analysis/apktool/AndroidManifest.xml:214`，`showCountdown()` 为
native，`B/mvi/run/CreditRunActivity.java:911`），以及 `RunRandomActivity`
（`:209`，`extends RunCreditActivity extends BaseRunActivity`，走的是上面的 3 秒 Java 倒计时）。
dex 看不出一次评分跑到底进哪个 Activity，**哪条倒计时在跑未证实**；但两条路的终点都调
`requestStartTime()`，所以对 `createTime` 被覆盖这件事**不影响结论**。

### 1.6 Q1 结论

> `startTime` = `SportRecord.createTime`。它在**建记录那一刻**被写成
> `ServerDate.OooO0o()`，随后被**一次** `gmttime` 的返回值覆盖；`gmttime` 由
> `requestStartTime()` 触发，而 `requestStartTime()` 的 3 个调用点全在「倒计时结束」附近。
> **跑步过程中没有任何代码再改 `createTime`。**

对「起跑时刻」的定义因此是：**倒计时结束时的那一瞬（服务器口径），精确到 gmttime 请求往返
内的秒级**。既不是第一次 GPS 定位，也不是点「开始」按钮那一刻（差 3 秒倒计时）。

---

## 2. Q2 —— `timestamp` vs `createTime`

### 2.1 `timestamp` 的唯一写入点

`grep -rn "setTimestamp("`，限定到 zjwh 包里、排除注解元数据后，`SportRecord` 上的写入只有
一处：

```
B/core/sport/OooOo.java:417:            this.OooO00o.setTimestamp(jOooO0o);
```

其余命中都是别的实体（`BasicBean2`、`UserInfo`、`BluetoothDeviceBean`、`SportRecordV2`、
`RunFaceCheckEntity`）或实体自身的 setter 定义（`E/entity/database/SportRecord.java:363`）。
**`SportRecord.timestamp` 全程恒定 = 建记录时的 `ServerDate.OooO0o()`。**

### 2.2 `createTime` 的写入点

`grep -rn "setCreateTime("` 限定 zjwh 包：

```
B/core/sport/OooOo.java:418:            this.OooO00o.setCreateTime(jOooO0o);   // 创建
B/core/sport/OooOo.java:514:            OooOOo().setCreateTime(j);             // gmttime 覆盖
```

（`B/core/sport/Oooo000.java:112-113` 是**室内** `SportRecordV2` 的另一条路径：`timestamp` 写
`System.currentTimeMillis()`、`createTime` 写传进来的 `j`，两者**从一开始就可能不等**；
室外评分跑不走这条，列出仅供区分。）

### 2.3 两者何时相等、何时不等

| 时刻 | `timestamp` | `createTime` | 关系 |
| --- | --- | --- | --- |
| 建记录（倒计时前） | `ServerDate.OooO0o()` | 同值 | **相等** |
| `gmttime` 成功（倒计时后） | 不变 | `gmttime` 返回值 | **可能不等**，差值 = `gmttime` − 开跑时刻 |
| 整场跑步 | 不变 | 不变 | — |
| 上传（`save/record`） | 写进每行 `flag` 与 `fivePointJson.flag`（`BaseRunPImpl.java:1524` 附近以及各行构造） | 写进 `startTime`（`:1480`、`:1628`） | 可以相差数秒 |

`BaseRunPImpl.java:1475-1484`（上传实体）：

```java
1477: uploadFormatEntity.setTotalTime(totalTime);
1478: int i = (int) dOooO0O0;
1479: uploadFormatEntity.setTotalDis(i);
1480: uploadFormatEntity.setStartTime(sportRecordOooOOoo.getCreateTime());
1481: uploadFormatEntity.setStopTime(sportRecordOooOOoo.getStopTime());
```

`BaseRunPImpl.java:1524`（OBS 重试用的 `RunDataEntity.timestamp`）：

```java
1524: this.runDataEntity.OooOoOO(sportRecordOooOOoo.getTimestamp());
```

`RunDataEntity.OooOO0o()` 就是 `timestamp`（`E/entity/rundata/RunDataEntity.java:164-166`,
`:235-237` setter 为 `OooOoOO`）。

### 2.4 官方自身的一处不自洽（顺带记录，不是本任务要改的东西）

正常上传的 OBS 目录前缀用 `createTime`：

- `B/mvi/sport/BaseRunPImpl.java:2416`
  `RunDataUploadManger.OooO00o.OooOOo(DateUtil.OooO00o.OooO0OO("yyyyMMddHH", getUploadEntity().getStartTime()), ...)`
- `B/mvi/sport/credit/CreditRunViewModel.java:1320` 同构

而**断网补传**路径的前缀用 `timestamp`：

- `B/core/rundata/RunSportUploadManger.java:153`
  `DateUtil.OooO00o.OooO0OO("yyyyMMddHH", runDataEntity.OooOO0o())`

`timestamp` 从不被校准，所以一次**跨了小时边界**且**先失败后补传**的记录，官方自己会把对象放进
上一个小时目录。这是官方的 bug，不是我们的对齐目标；列在这里是为了说明「我们固定用
`startMillis` 拼前缀」在补传场景下**不会**复现官方的这个怪癖（这比官方更一致，不是偏差）。

### 2.5 Q2 结论

> **不相等（一旦 `gmttime` 成功）。** `timestamp` = 建记录那一刻的服务器时间，全程不变，是每行
> `flag` 的基准；`createTime` = `gmttime` 答案，是上传的 `startTime`。两者差值一般就是
> `gmttime` 请求那一来一回的时间（几十到几百毫秒，弱网下可达秒级）。
> `BaseRunPImpl.java:2416` 与 `RunSportUploadManger.java:153` 用不同字段拼 OBS 前缀，是官方
> 自身的缺陷。

---

## 3. Q3 —— 我们发的 `startTime`

### 3.1 传参链（从可观察到不可观察）

| 位置 | 代码 | 说明 |
| --- | --- | --- |
| `C/data/run/upload/RunReportBuilder.kt:1004` | `"startTime" to input.startMillis.toString()` | 签名串里的字段 |
| `C/data/run/upload/RunReportBuilder.kt:1303` | `addProperty("startTime", input.startMillis)` | 正文 JSON 的字段 |
| `C/data/run/upload/RunReportBuilder.kt:373-374` | `objectKey(input) = "$OBJECT_PREFIX/${OBJECT_HOUR.format(Instant.ofEpochMilli(input.startMillis))}/${input.uuid}.json"` | OBS 前缀 |
| `C/data/run/upload/RunUploadPacket.kt:175` | `startMillis = snapshot.startedAtEpochMillis` | 快照 → 正文 |
| `C/data/run/upload/RunUploadPacket.kt:86-88` | `val startedAt = run.calibratedStartEpochMillis.takeIf { it > 0 } ?: run.samples.first().timestampMillis.takeIf { it > 0 } ?: now` | 快照的 `startedAtEpochMillis` 来源 |
| `C/data/run/upload/RunUploadPacket.kt:99` | `startedAtEpochMillis = startedAt` | 写进 `RunUploadSnapshot` |
| `C/data/run/session/RunSessionController.kt:624,700` | `buildSavedRun` 里 `calibratedStartEpochMillis = final.calibratedStartMillis ?: 0L` | 会话态 → `SavedRun` |
| `C/data/run/session/RunSessionController.kt:200` | `val calibrated = serverClock.now() - (clock() - startElapsed).coerceAtLeast(0L)` | **校准值怎么算** |
| `C/data/run/session/RunSessionController.kt:198-199` | `val serverMillis = serverTimeSource() ...; serverClock.sync(serverMillis)` | 先同步再投影 |
| `C/data/run/session/RunSessionController.kt:170` | `requestStartTime(startElapsed)` | 在 `start()` 里、定位启动**之前**调用 |
| `C/data/run/AppContainer.kt:148` | `serverTimeSource = ... gateway.serverTimeMillis()` | 数据源是 `gmttime` |
| `C/data/run/session/RunSessionMachine.kt:51-56`（赋值在 `:56`）| `startedAtEpochMillis = nowWallMillis` | 原始墙钟（`flag` 用，不参与 `startTime`） |
| `C/data/run/session/ServerClock.kt:39,47-51` | `now()` = 已同步时 `(elapsed()-anchorElapsed)+anchorWall+offset`；`sync()` 按官方顺序重设锚点 | 与 `ServerDate.OooO0o()` 同构 |

### 3.2 `calibrated` 到底代表哪个时刻

```kotlin
// RunSessionController.kt:198-200
val serverMillis = runCatching { serverTimeSource() }.getOrNull() ?: return@launch
serverClock.sync(serverMillis)
val calibrated = serverClock.now() - (clock() - startElapsed).coerceAtLeast(0L)
```

- `startElapsed` 是 `start()` 开头取的 `elapsedRealtime`（`:146`），在**起跑那一刻**；
- `sync()` 之后 `serverClock.now()` 与 `startElapsed` 用的是同一个单调钟，所以
  `now() - (now - startElapsed)` **恰好是「`startElapsed` 那一瞬在服务器钟上的时刻」**，
  与 `gmttime` 往返耗时无关；
- 因此语义 = **起跑瞬间的服务器时间**。

对照官方：官方在倒计时结束时发 `gmttime`，回调里**直接用返回值**覆盖 `createTime`，等于「
**响应时刻**的服务器时间」= 起跑时刻 + 一次 RTT。我们的投影把 RTT 也扣掉了，
结果比官方**最多早一个 RTT**（正常几十到几百毫秒，弱网可达数秒）。这与「同一时刻同一口径」在
秒级上等价，属 **derived**。

**起跑时刻的差异（3 秒）**：我们的 `start()` 就是起跑；官方是「点开始 → 3 秒倒计时
（`Config.MIN_TIMEOUT = 3000`） → 真正开始」。两边各自的「起跑」定义不同，但**都在各自的记录上
自洽**——官方 `createTime`、`timestamp`、`stopTime`、`totalTime` 全部以倒计时结束为基准，我们
也全部以 `start()` 为基准。所以这不是偏差，前提是**传给服务端的总时长也按同一基准**（`totalTime`
来自 `durationMillis`，与 `startMillis` 同源，见 `RunReportBuilder` 的 `flagMillis` 注释与
`RunUploadPacket` 的 `runDurationMillis`）。

### 3.3 三个「不该用」的候选时刻，现状逐条对照

| 候选 | 我们用的是这个吗 | 证据 |
| --- | --- | --- |
| 第一次 GPS 定位 | **正常路径不是**。仅在 `calibratedStartEpochMillis == 0` 的**旧记录**上才退回 `run.samples.first().timestampMillis` | `RunUploadPacket.kt:86-88`（退路是 confirmed；正常路径走 `calibrated`） |
| 倒计时结束 | **不是**（我们没有倒计时）。我们的 `startMillis` 就是 `start()` 那一刻的服务器投影 | `RunSessionController.kt:146-148, 170, 200` |
| 手机原始墙钟 | **不是**（`gmttime` 成功时）。`gmttime` 失败时 `requestStartTime()` 直接 `return@launch`，`calibratedStartMillis` 保持 `null`，上传时退回 `startedAtEpochMillis`（= `start()` 时刻的 `serverClock.now()`，未同步时即手机墙钟） | `RunSessionController.kt:198`（`?: return@launch`）、`RunUploadPacket.kt:86-88` 的 `calibratedStartEpochMillis = 0L` 退路、`RunSessionState.kt:44-58`（`startedAtEpochMillis` 在 `:44`、`calibratedStartMillis` 在 `:57`）的注释 |

**只有旧记录那条退路是真偏差**：`flagMillis` 用的 `run.startedAtEpochMillis`（原始墙钟）是对的，
但 `startMillis` 退回第一个采样点的时间是**我们已知的错误行为**（`RunUploadPacket.kt:81-88`
注释里也写了「a row from before the field existed falls back to the first sample's phone
clock, which is the previous behaviour」）。旧记录只在 `TrackStore.kt:612` 之前产生的数据里
出现（`calibratedStartEpochMillis = run.calibratedStartEpochMillis.takeIf { it > 0L }` 已经
写进持久化），实际影响面 = 升级前存的已完成但未上传的记录。

### 3.4 一个正常人不会踩、但值得记录的时区差异

官方 `DateUtil.OooO0OO(formatStr, j)`（`B/core/DateUtil.java:155-162`）用
`new SimpleDateFormat(formatStr, Locale.CHINA)`（`:285-287`），**没有 `setTimeZone`** —
`SimpleDateFormat` 默认用**设备时区**。我们是 `ZoneId.of("Asia/Shanghai")`
（`C/data/run/upload/RunReportBuilder.kt:274,278`）。

- 设备时区 = 中国：完全一致；
- 设备时区 = UTC 等其它时区：官方前缀与我们的前缀**恒差 8 小时**（如果服务器真的按官方那种
  前缀取值，则我们的对象会被投到另一个小时目录）。**但服务器是否按这个前缀校验无法从客户端
  dex 证明（unverified）**，而且这是**我们比官方更稳定**的一处，不建议动。

### 3.5 `objectKey` 跨小时的量化

公式（两边一致）：

- 我们：`run_data/<yyyyMMddHH(startMillis, Asia/Shanghai)>/<uuid>.json`
  （`C/.../RunReportBuilder.kt:373-374`；前缀常量 `"run_data"` 在 `:186`，
  官方 `ObsClient.OooOO0o()` 返回 `"run_data"`，`B/manager/ObsClient.java:99-101`）
- 官方：`type + "/" + startTime + "/" + uuid + ".json"`，`type` 由 `RunDataEntity.getType()`
  提供（默认值即 `run_data`，`E/entity/rundata/RunDataEntity.java:47,68,274`），
  `startTime` 是 `DateUtil.OooO0OO("yyyyMMddHH", createTime)` 的结果
  （`B/manager/ObsClient$uploadStartTimeRunData$2.java:67`）

**偏差多少秒会导致跨小时？**

设真实 `startTime` 为 `t`，我们算出的为 `t'`，`|t' − t| = δ`。

1. **小时桶**每 3600 s 翻转一次，所以 **δ ≥ 3600 s 必然跨桶**（此时无论 t 在哪都会翻）。
2. **δ < 3600 s 时是概率事件**：只有当 `t` 落在整点前/后 `δ` 内才会翻，概率 ≈ `2δ / 3600`。
   - δ = 1 s → 0.056%（约每 1800 场一次）
   - δ = 30 s → 1.7%
   - δ = 300 s → 17%
3. 对我们的实际误差：
   - 正常路径（`gmttime` 成功）：δ = 官方的那一个 RTT − 我们扣掉的 RTT ≈ 0～数秒，**基本不会跨桶**
   - `gmttime` 失败：δ = |服务器时间 − 手机墙钟|，**超过 1 小时就直接跨桶**（手机时间错 1 小时以上并不罕见）
   - 旧记录退路：δ = 从 `start()` 到第一个**被接受的位置采样**的时间。`SavedRun.samples` 是
     轨迹采样（`C/data/run/track/TrackStore.kt:73` `val samples: List<TrackSample>`），一个定位
     fix 一条，不是 10 秒行；冷启动、隧道、室内起步时首点可能比 `start()` 晚数十秒到分钟级，
     因此这条退路的 δ 是**唯一会稳定跨桶**的正常代码路径
4. 官方的时区口径（设备时区）与我们的固定东八区：非中国设备恒差 8 h = **必然跨桶**，见 §3.4。

**结论**：`objectKey` 在我们的正常路径上是安全的；真正的风险点是**旧记录退路**和**gmttime 失败**。
没有任何证据表明服务器会校验前缀，所以「跨桶」本身是否导致上传失败 **unverified**；但它是
`sportRecord.createTime` 与行内 `flag` 不一致带来的**唯一可见副作用**，值得记录。

---

## 4. 建议

### 4.1 结论：**`startTime` 已对齐，无需改动**

正常路径（`gmttime` 成功）的 `startMillis` 与官方 `createTime` 的语义完全一致：
「起跑时服务器口径的时刻」。差值只有 RTT 量级，且我们的做法（投影扣除 RTT）比官方（直接用响应
时间）更准，不影响任何下游判断。

### 4.2 若编排者认为应当处理旧数据（**不建议现在改，留决策**）

唯一真偏差在 `C/data/run/upload/RunUploadPacket.kt:86-88`：

```kotlin
val startedAt = run.calibratedStartEpochMillis.takeIf { it > 0 }
    ?: run.samples.first().timestampMillis.takeIf { it > 0 }
    ?: now
```

如果要修，**改法**是把退路从「第一个采样点」换成「旧记录的原始开跑墙钟」，也就是：

```kotlin
val startedAt = run.calibratedStartEpochMillis.takeIf { it > 0 }
    ?: run.startedAtEpochMillis.takeIf { it > 0 }
    ?: run.samples.first().timestampMillis.takeIf { it > 0 }
    ?: now
```

理由：旧记录没有 `calibratedStartEpochMillis` 时，官方当时的 `createTime` 也是**未同步或已同步的
`ServerDate.OooO0o()`**，它最接近的替代是 `SavedRun.startedAtEpochMillis`（`start()` 那一刻的
`serverClock.now()`，见 `RunSessionController.kt:146-148` + `RunSessionMachine.kt:56`），而不是
第一条坐标。`samples.first()` 只在连 `startedAtEpochMillis` 都是 0 的极端损坏数据上才有意义。

**代价**：`samples.first()` 不是 10 秒行而是**第一条被接受的位置采样**（`TrackStore.kt:73`），
所以旧记录的偏差可能到分钟级，不像看上去那么无害；但改动仍只影响升级前的旧行，而且这段代码
**属于 P11 的改动范围，本任务明确不动 P11 的文件**。因此本条只作为建议上报，由编排者决定
是否另派任务。

### 4.3 需要同步更新的既有文档（同样留给编排者）

`analysis/findings/2026-11-02-upload-body-parity.md` 目前把 `startTime` 列为「偏差」之一。按本轮
核对，该判断应改为「正常路径已对齐，仅旧记录退路有偏差」。**我没有改那份文档**（不属于本任务
允许的改动范围）。

---

## 5. 未证实清单

以下各点**没有**拿到 dex 直接证据，结论里凡涉及它们的都按 derived 或 unverified 处理：

1. **评分跑（credit）走哪个 Activity / 哪条倒计时**。`OutdoorRunActivity.java:922` 与
   `CreditRunActivity.java:911` 的 `showCountdown()` 都是 native，实现不在 dump 里；dex 也看不出
   一次评分跑会进 `CreditRunActivity` 还是 `RunRandomActivity`。自由跑那条链已闭环（§1.5），
   评分跑只知道「两条候选路径终点都调 `requestStartTime()`」，**哪条真正在跑未证实**。
2. **`gmttime` 是否每个运行周期内恰好成功一次**。`onError` 是空方法（三处回调类都一样），没有
   重试逻辑；`onSuccess` 是否可能被多次回调由网络层决定，dex 里看不出来。
3. **服务器是否按 `objectKey` 前缀校验 / 是否要求前缀等于 `startTime` 的小时桶**。
   `obs/temporary/url` 只是把 `objectKey` 原样带上去（`C/.../HttpRunUploadGateway.kt:36-39`，
   官方 `CommonApiManager.o0ooOO0(..., "iydsj-hbase-hot", str, "Put", "text/plain", ...)`），
   服务端校验规则不可见。
4. **`ServerDate.OooO00o.OooO0o()` 在起跑前是否已被别处同步过**。`ServerDate` 的锚点是进程级静态
   字段，理论上任何更早的 `gmttime` 调用（`ServerDate.OooO00o()` 引导同步、`AdEventTrackingManager`、
   `EventTrackingManager` 等）都可能让「未同步」状态不存在；**未找到** `ServerDate.OooO00o()` 的
   所有调用点（本轮只确认了 `OooO0o()` 的读取方，没追引导同步的触发时机）。
5. **我们 `ServerClock` 每控制器一个、且不跨会话继承**（`RunSessionController.kt:70`
   `private val serverClock: ServerClock = ServerClock()`）。这意味着**同一会话内**我们与官方
   一致（都是「同步一次、之后单调外推」）；但**上一次会话的同步**在我们这边不会保留，官方会保留。
   这在 `gmttime` 连续失败时会造成两边取值的系统差异，**无法在 dex 里量化**（没有官方在弱网下的
   实测数据）。
6. **官方 `DateUtil` 的 `SimpleDateFormat` 默认时区**是否真的生效（没有 `setTimeZone` 的调用）。
   本轮的判断基于 `java.text.SimpleDateFormat` 的标准行为，没有在设备上打日志验证。
