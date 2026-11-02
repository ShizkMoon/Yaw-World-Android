# P13 — `segment_json` 与 `useMobilityTools`

日期 2026-11-02 · 范围 `client/` · 任务 `task_0639ea2309b8`

## 0. 结论

1. 信封 `segment_json` 不再恒 `""`：由已有的 10 秒行（`TenSecondSampler` → `StepsPerTenSec` /
   `SpeedPerTenSec`）拼出 `AnalysisStateDB` 行，Gson 序列化后写进 `RunDataEntity.segment_json`。
2. `useMobilityTools` 不再硬编码 0：按 `UploadFormatEntity.setSegmentJson` 原文逐字复刻，在
   `build()` 里**只算一次**，信封之外正文与签名共用同一个 int。
3. 正文 `segmentJson` **保持 `""`** ——这是官方最终行为，不是缺口（见 §3.3）。
4. 与 brief 有一处硬冲突：brief 说「4 段里 2 段 = 50%」，jadx 原文是 int 除法 `2/4 = 0` ⇒ **0%**。
   本实现按 jadx（见 §6.1）。

## 1. 官方链路（jadx）

### 1.1 落库：`core/sport/OooO00o.java`

| 位置 | 行为 |
| --- | --- |
| `:54-62` | 构造器从 `CacheDataUtils.OooOOO0()` 读 `RunRuleModel`：`maxRunTime`、`stepTop`、`stepBottom`、`speedTop`、`speedBottom`、`speedStandard`、`intervalStepModel` |
| `:95-131` `OooO0Oo` | 按分析插件给的 `MyLocation` 分段，算 `totalTime = 末.总时 - 首.总时`、`totalDis = 末.总距 - 首.总距`、`stepsNum = Σ StepsPerTenSec.stepsNum` |
| `:106-108` | `totalTime == 0` ⇒ `return null`，**不落库**（本实现跳过 0 秒窗口） |
| `:132-145` `OooO0o` | 把该段覆盖到的 10 秒行 `StepsPerTenSec.setState(0)`、`SpeedPerTenSec.setState(z ? 0 : 2)` |
| `:155-196` `OooO0oO` | 算状态，见 §1.2 |
| `:67-79` `OooO` | `AnalysisStateDB` 落库：`distance / endTime / startTime / avgSpeed / avgStep / originAvgStep / state / flag / speedStandard / intervalStepModel` |

`OooO` 里 `setAvgStep((int) bean.OooO0O0())` 与 `setOriginAvgStep((int) bean.OooO0O0())` 是同**一个**
值（`:73-74`）；只有上传前那次改写会让两者分叉（§3.2）。

### 1.2 状态位：`OooO0oO`（`:155-196`）

```java
int i8 = (int) (((long) (i * 60)) / j);                 // 实测步频 = 步数*60/秒
double dOooO0o0 = d > 0.0d
        ? (1000 * j) / (AppExtendKt.OooO0o0(d) * 60.0d) // 配速 min/km
        : 0.0d;
if (j <= 5)              { i6 = 0; i7 = 0; }            // ≤5s 不判
else if (j <= j4 / 2) {                                 // 累计用时 ≤ maxRunTime/2：放宽到 70%
    i4 = dOooO0o0 >= d2 * 0.7d ? 0 : 256;
    i5 = (i2 > 0 && i8 < i3 * 0.7d) ? 131072 : 0;
} else {                                                // 超过一半：按原值判
    i4 = dOooO0o0 >= d2 ? 0 : 256;
    i5 = (i2 > 0 && i8 < i3) ? 131072 : 0;
}
int i9 = i7 | i6;                                       // state = 256 | 131072
```

**参数顺序**（调用点 `OooO00o.java:122`）：`OooO0oO(totalTime, totalDis, 段首时间, 段尾时间,
this.OooO0o0, this.OooO0o, this.OooO00o, stepsNum, this.OooO0OO, this.OooO0Oo)`，对应形参
`j, d, j2, j3, d2, d3, j4, i, i2, i3`。结合构造器（`:54-62`）：`d2 = speedTop`、
`d3 = speedBottom`（min/km）、`j4 = maxRunTime`（秒）、`i2 = stepTop`、`i3 = stepBottom`（每
10 秒步数）。`d3` 在函数体里**从未使用**。

⚠ **这套公式本身自相矛盾**：`d2` 是 `speedTop`（=2.17，且构造器注释没写单位），`d3` 是
`speedBottom`（=.0，min/km）；判「超速」用的是 `dOooO0o0 >= d2`，而 `dOooO0o0` 是 min/km
（越小越快）——`>=` 方向与「超速」相反。也就是说官方在这个函数里把 `speedTop` / `speedBottom`
**传反了**，或干脆是死代码。`i2 > 0 && i8 < i3` 同样可疑（`i8` 是步/分，`i3` 是 10 秒步数）。

这是补状态位（§6.3）之前必须先解掉的歧义：照抄会把「超速」判成「太慢」。本任务只把这个发现
记录在案，不改状态位的实现。

### 1.3 落库行的等值判断：`entity/database/AnalysisStateDB.java:94-117`（原文）

```java
public boolean is131017() { return this.state == 131072; }
public boolean is256()    { return this.state == 256; }
public boolean is512()    { return this.state == 512; }
public boolean is65536()  { return this.state == 65536; }
public boolean isSpeedInValid() { return this.state != 0; }
public boolean isValid()  { return this.state == 0; }
```

`is131017` 的常量是 **131072**，方法名写错了，不是常量写错了。`state` 是**等值**，不是位掩码；
`state = 256 | 131072` 只有在两条件同时成立时才会出现，此时两个判断**都不命中**（见 §6.3）。

### 1.4 `useMobilityTools`：`entity/UploadFormatEntity.java:461-497`（原文核心）

```java
public void setSegmentJson(String str, int i, boolean z) {
    String str2 = str == null ? "" : str;
    this.segmentJson = str2;
    if (str2.isEmpty()) { return; }
    List<AnalysisStateDB> listOooO0OO = o0O0O00.OooO0OO(str, AnalysisStateDB.class);
    int i2 = 0;
    int i3 = 0;
    for (AnalysisStateDB analysisStateDB : listOooO0OO) {
        if (analysisStateDB.getIntervalStepModel() == 1) {
            if (analysisStateDB.is256()) { i3++; }
            else if (analysisStateDB.is131017()) {
                if (analysisStateDB.getAvgSpeed().doubleValue()
                        < analysisStateDB.getSpeedStandard() / 60.0f) { i3++; }
            }
        } else if (!analysisStateDB.isValid()
                && !analysisStateDB.is512()
                && !analysisStateDB.is65536()) { i3++; }
    }
    if (((int) ((i3 / listOooO0OO.size()) * 100.0f)) >= i && z) { i2 = 1; }
    this.useMobilityTools = i2;
    if (i2 == 1) { setStatus(1); }
    this.segmentJson = "";          // ← `:494`
}
```

`i` = `unqualifiedRate`，`z` = `SportRecord.isOpenTimeInterval()`
= `timeInterval >= 10`（`SportRecord.java:263-265`）。

### 1.5 信封里的 `segment_json` 是另一条路

`segment_json` 是 `RunDataEntity` 的列，由 `CreditRunPIml` 从本地表查出、Gson 序列化后直接塞进去
（`CreditRunPIml.java:191-200`；空表分支写 `""`，`:194`）。它**不经过** `setSegmentJson`，
所以不受 `:494` 的清空影响。

## 2. 字段对照表

`AnalysisStateDB` 的 11 个 `@Column`（`AnalysisStateDB.java:14-45`，列名与字段名逐字相同）↔ 本实现
`AnalysisSegment`：

| 列 | 类型 | 官方来源 | 本实现 |
| --- | --- | --- | --- |
| `id` | int（主键） | xUtils 自增 | 1 基行号，随时间递增（最早 = 1） |
| `flag` | long | `MyLocation.flag` | `SportRecord.timestamp`（`RunReportInput.flagMillis`） |
| `startTime` | long | 段首 `gainTime` | `SpeedPerTenSec.beginTime` |
| `endTime` | long | 段尾 `gainTime` | `SpeedPerTenSec.endTime` |
| `distance` | Double | `末.总距 - 首.总距` | `SpeedPerTenSec.distance`（该 10 秒窗口内的距离） |
| `avgSpeed` | Double | `(1000*j)/(round2(d)*60)` = **min/km** | `distance / 窗口秒数` = **m/s**（偏离，见 §6.2） |
| `avgStep` | int | `stepsNum` | `StepsPerTenSec.stepsNum`；`stepBottom > 0 && ≤ 0` 时改写成 `(int) stepBottom` |
| `originAvgStep` | int | 同 `avgStep`（`OooO:73-74`） | 改写**前**的原值（`CreditRunPIml.java:539-546`） |
| `state` | int | `OooO0oO` 的 `i7 \| i6` | 恒 0（见 §6.3） |
| `speedStandard` | int | `RunRuleModel.speedStandard` | 规则快照同名值，缺省 0 |
| `intervalStepModel` | int | `RunRuleModel.intervalStepModel` | 规则快照同名值，缺省 0 |

**顺序**：官方 `getAnalysisList` 是 `orderBy("id", false)`（降序，`AnalysisStateDB.java:47-49`），
本实现 `rowsOf` 返回 `inOrder.asReversed()`，与信封同形。

## 3. 改动

### 3.1 新文件 `data/run/track/AnalysisSegment.kt`

- `data class AnalysisSegment`：11 个字段，名字与 `@Column` 一致，Gson 直接出官方列名。
- `object AnalysisSegments.rowsOf(steps, speeds, flagMillis, intervalStepModel, speedStandard, stepBottom)`：
  逐 10 秒窗口一行，窗口 ≤ 0 跳过，倒序返回。
- `is256 / is131017 / is512 / is65536 / isValid / isSpeedInValid`：照抄 §1.3，常量用字面量，
  `is131017` 保留错误方法名。
- `useMobilityToolsOf(segments, unqualifiedRate, openTimeInterval)`：照抄 §1.4 的判断与 int 除法。

### 3.2 `RunReportBuilder.kt`

```kotlin
val segments = segmentsOf(input)
val useMobilityTools = useMobilityToolsOf(segments, input.unqualifiedRate, input.openTimeInterval)
```

`segments` 只算一次，分别交给 `envelope(...)`（写 `segment_json`）与
`signFields(...)` / `bodyOf(...)`（写 `useMobilityTools`）。`buildEnvelope()` 单独调用时走
`segmentsOf(input)` 同一条路径。

### 3.3 正文 `segmentJson` 为什么仍是 `""`

`setSegmentJson(str, i, z)` 的**最后一行**无条件 `this.segmentJson = ""`（`UploadFormatEntity.java:494`）。
官方拿入参 JSON 只为了算 `useMobilityTools`，算完就清空。字段本身在
`UploadFormatEntity.java:37`，单参 setter 在 `:354`——要往正文里放内容，唯一的入口是这两个
（或者直接改字段），而官方对自己唯一的一次调用走的就是会清空的那条。

**注意**：`CreditRunPIml.getSportRecord` 传给这一步的是**未改写**的 `analysisList`
（`CreditRunPIml.java:548`），改写只作用于一份临时过滤表 `arrayList`。所以正文那次计算用的
`avgStep` 是原值，而信封用的 `analysisList` 是改写后的——两个路径在「有 0 步窗口」时会得到
不同的 `useMobilityTools`（信封那段 `segment_json` 里的 `avgStep` 已被改写为 `stepBottom`）。
本实现让正文与信封共享同一个 `segments`，是为了让签名/正文自洽；这条与官方的差异记录在
§6.5。

### 3.4 规则字段的落地

brief 点名的 5 个 `RunRuleModel` 字段在本任务之前**一个都没存**（只有 `timeInterval` 有）。
这次补上其中 4 个 —— `unqualifiedRate / stepBottom / intervalStepModel / speedStandard` ——
的整条管道（第 5 个 `openTimeInterval` 不是规则字段，由 `timeInterval >= 10` 直接派生）：

| 层 | 文件:行 |
| --- | --- |
| 解析 | `RunPolicy.kt:238-241`（`RunPolicyParser.parse`，缺失一律 0，带 `file:行` 注释） |
| 字段 | `RunPolicy.kt:88/94/96/102` |
| 跑步启动快照 | `RunSessionState.kt:142-148`（`RunLaunch`） |
| 入队 | `RunSessionHost.kt:82-85`、`RunViewModel.kt:781-784` |
| 落盘 | `TrackStore.kt:187-193`（`RunUploadSnapshot`）、`:477-481`（编码用可空壳）、`:694-697`、`:719-722` |
| 重建 | `RunUploadPacket.kt:33-39`、`:105-108`、`:202-206`；`AppContainer.kt:199-202`；`RunViewModel.kt:932-935`（手动重试） |
| 映射 | `RunUploadPacket.kt:203`：`openTimeInterval = snapshot.timeIntervalSeconds >= 10` |

`stepBottom` 在 `RunRuleModel` 里是 `int`（`:28`），这里用 `Double` 只是为了复用现有的
`doubleOrNull` 解析路径与 `rowsOf` 的签名；比较与改写都用整数值语义。

**旧记录的边界**：`unqualifiedRate` 缺失时按 0 处理。官方 `SportRecord.getUnqualifiedRate()`
是 `int`、默认 0，所以规则真的没给时官方也会在 `0 >= 0` 下置 1——这一点是照抄。但**跨版本**
的待上传记录（`timeIntervalSeconds` 已落盘、`unqualifiedRate` 还没落盘的那一小段）会被读成
0；因为 `timeIntervalSeconds` 缺失的旧记录同时会让 `openTimeInterval = false`，实际只影响
「P13 之前那一版」录下的待传记录。不额外加猜测逻辑：官方字段就是 0，凭空的默认值比照抄更糟。

**仍未存**：`speedBottom`、`speedTop`、`stepTop`（`RunRuleModel.java:25/27/29`）。它们是 §1.2 状态位
的唯一输入，没有它们就无法判「超速 / 步频低」—— 见 §6.3。

## 4. 单测

新增 `client/app/src/test/java/com/campusrun/client/data/run/track/AnalysisSegmentsTest.kt`（13 个）：

- 3 个窗口 → 3 行，逐字段断言（`id`、`flag`、`startTime`、`endTime`、`distance`、`avgSpeed`、
  `avgStep`、`originAvgStep`、`speedStandard`、`intervalStepModel`、`state`），并断言倒序。
- `avgStep <= 0 && stepBottom > 0` 被改写成 `(int) stepBottom`，`originAvgStep` 留原值。
- `stepBottom == 0` 不改写。
- `endTime == beginTime` 的窗口被跳过。
- 空输入 → 空表。
- Gson 序列化后 keySet 恰好是那 11 个列名。
- `useMobilityToolsOf`：4 段全未达标 → 1；4 段 2 段 → **0**（int 除法）；3 段 1 段 → 0（不是 33）；
  `openTimeInterval = false` → 0；空表 → 0；非 0 且非 512/65536 才算未达标；
  `intervalStepModel == 1` 只看 256 / 131017-且-速度不够。

`RunReportBuilderTest.kt` 补 4 个端到端用例：

- 信封 `segment_json` 经 gzip + Base64 解码后是合法 JSON 数组，恰好 11 个键，`id` 降序。
- 空表时仍是 `""` 而不是 `[]`。
- 正文 `segmentJson == ""`，正文与签名的 `useMobilityTools` 同值。
- `timeIntervalSeconds < 10` 时 `useMobilityTools` 恒 0。

## 5. 验收

见文末「验收输出」。

## 6. 与 brief 的偏差（都以 jadx 为准）

### 6.1 `(2/4)*100 ≠ 50`

brief 写「4 段里 2 段未达标 ⇒ 50%」。jadx `UploadFormatEntity.java:487` 是
`(int) ((i3 / list.size()) * 100.0f)`，`i3` 与 `size` 都是 `int`，`2/4` **先截断成 0**，再乘 100 ⇒ 0。
3 段里 1 段同理是 0 而不是 33。本实现与单测都按 int 除法；只有全部未达标才是 100%。

副作用：在真实规则 `unqualifiedRate = 30` 下（`analysis/api/probe-out/20261030-094135/01-rm0.http.txt:38`），
除非 100% 的段都不达标，否则 `useMobilityTools` 恒 0。这与官方行为一致——官方这段公式本身就
几乎不会触发，不是我们写错了。

### 6.0 与 §1.2 的对应关系（为什么本实现的状态判断是另一个模型）

`AnalysisStateDB.state` 的**官方**来源是 §1.2（跑的过程中由分析插件逐段算好、落库）。
本实现没有那个插件，产不出这个状态，所以 `state` 恒 0（§6.3）。

`useMobilityToolsOf` 里的「达标 / 未达标」是**另一个**模型：它读的是落库行上的 `state`，
判断规则在 `UploadFormatEntity.setSegmentJson`（§1.4）。两者名字接近但来源不同——
不要因为本实现复刻了 §1.4 就以为 `state` 也该由 §1.4 算。

### 6.2 `avgSpeed` 单位

brief 要求 `avgSpeed = distance / 窗口秒数`，即 **m/s**；官方 `OooO0oO` 写的是
`(1000*totalTime)/(round2(totalDis)*60)`，即 **min/km**。例：1000 m / 300 s ⇒ 官方 **5.0**
（min/km），本实现 **3.33**（m/s），不是同一个数，只是量纲不同时容易看错。

本实现按 brief 写 m/s，并在 `rowsOf` 的 KDoc 里标注。数据本身是 10 秒窗口的**增量**
（`TenSecondSampler` 里 `distanceDelta` / `stepsDelta`），所以 m/s 是窗口平均速度，数值合理；
但服务端如果拿 `avgSpeed` 当配速用，单位就错了。影响面：服务端是否用 `avgSpeed` 判成绩未证实。

与 `useMobilityTools` 的关系：`is131017` 分支的比较是 `avgSpeed < speedStandard / 60.0f`
（= 15.0），官方两边都是 min/km；本实现左边是 m/s，**单位不一致**。该分支目前不会命中
（`state` 恒 0，§6.3），但一旦补上状态位，`avgSpeed` 必须同时改成 min/km：

```kotlin
// 官方口径：min/km
avgSpeed = if (speed.distance > 0.0) (1000.0 * windowSeconds) / (round2(speed.distance) * 60.0) else 0.0
```

### 6.3 `state` 恒 0

§1.2 需要 `speedTop`（构造器里传给 `d2`，配速类）、`stepTop`、`stepBottom`、`maxRunTime`
才能判 256 / 131072。这四个字段本仓库**全都没存**（`RunPolicy` 里没有 `maxRunTime`，§3.4
表末），所以 `state` 一律写 0 —— 这是「未判」，不是「判为正常」。

即便把字段补齐，§1.2 的公式还有两处方向/单位问题（`d2` 用 `speedTop` 判「超速」、`i8` 与
`i3` 单位不一致）没解，补之前必须先定口径。

后果：`intervalStepModel == 1` 时公式数不到任何行 ⇒ 未达标 0% ⇒ `useMobilityTools` 恒 0。
`intervalStepModel != 1` 时 `isValid()` 恒真 ⇒ 同样 0%。这条分支的测试用人工构造的
`state` 覆盖，不依赖真实数据。

另外注意 §1.2 的 `i9 = i7 | i6`：两条件同时成立时 `state = 256 | 131072 = 131328`，此时
`is256()` 和 `is131017()` **都不命中**，该行在 `intervalStepModel == 1` 下被算成「达标」。
这是官方 bug，照抄未修（本实现目前产不出非 0 state，所以暂不触发）。

### 6.4 `id` 不是自增主键

官方是 xUtils 自增主键，跨多次运行连续递增；本实现每次上传从 1 开始。信封里 `id` 只影响
`orderBy`，服务端是否拿它做去重未证实。若后续发现服务端按 `id` 冲突，需改成
「本次运行起始 id = 历史行数 + 1」。

### 6.5 正文与信封用同一份 `segments`

官方两条路径的输入不是同一份列表（正文用改写前的 `analysisList`，信封用改写后的，
`CreditRunPIml.java:548`）；本实现为了「签名/正文/信封自洽」共用一份。后果：有 0 步窗口
且 `stepBottom > 0` 时，正文的 `useMobilityTools` 可能与官方不同。

在实战里这条几乎不触发：官方公式是 int 除法，只有 100% 未达标才非 0；而 `stepBottom` 改写
恰好把所有 0 步行的 `state` 置 0（= 达标），所以「改写前 100% 未达标、改写后不是」需要
`intervalStepModel == 1` 且所有行都是 256 —— 这是可以构造出来的，但本实现 `state` 恒 0，
暂时产不出 256。若将来补上 §1.2 的状态位，这里要跟着改成「正文用改写前的副本」。

## 7. 红线自查

- `unauthorized`：本任务未改动；`RunUploadPacket.kt` 里那几行是 P14 的工作，属于工作区里
  别人的未提交改动。
- 正文 `segmentJson`：仍是 `""`，只加了注释（`RunReportBuilder.kt:1289-1296`）。
- 未执行 `git add/commit/push`。
- 未改动 `analysis/device-logs/`。
- 所有常量、字段名、公式都标了 `文件:行号`；拿不到的已明确写「未证实」/「未判」。

**本任务实际改动的文件**（其余 `git status` 里的改动来自同一工作区的其他任务）：

```
新  client/app/src/main/java/com/campusrun/client/data/run/track/AnalysisSegment.kt
新  client/app/src/test/java/com/campusrun/client/data/run/track/AnalysisSegmentsTest.kt
改  client/app/src/main/java/com/campusrun/client/data/run/upload/RunReportBuilder.kt
改  client/app/src/test/java/com/campusrun/client/data/run/upload/RunReportBuilderTest.kt
改  client/app/src/main/java/com/campusrun/client/data/run/RunPolicy.kt
改  client/app/src/main/java/com/campusrun/client/data/run/session/RunSessionState.kt
改  client/app/src/main/java/com/campusrun/client/data/run/session/RunSessionHost.kt
改  client/app/src/main/java/com/campusrun/client/data/run/track/TrackStore.kt
改  client/app/src/main/java/com/campusrun/client/data/run/upload/RunUploadPacket.kt
改  client/app/src/main/java/com/campusrun/client/data/AppContainer.kt
改  client/app/src/main/java/com/campusrun/client/ui/run/RunViewModel.kt
新  analysis/findings/2026-11-02-analysis-segments.md
```

## 8. 验收输出

### 8.1 新单测先红（修断言前，jadx 口径）

```
$ ./gradlew :app:testDebugUnitTest --tests '...AnalysisSegmentsTest' --console=plain -q
12 tests completed, 3 failed
```

```
TEST-...AnalysisSegmentsTest.xml :: theOtherModelCountsEveryNonZeroStateExcept512And65536
  "state=0 不应算未达标" expected:<0> but was:<1>
TEST-...AnalysisSegmentsTest.xml :: halfTheSegmentsUnqualifiedAtRateFiftyTurnsItOn
  expected:<1> but was:<0>
TEST-...AnalysisSegmentsTest.xml :: theIntervalModelOnlyCountsSpeedFastAndSlowStep
  expected:<0> but was:<1>
```

三处都是**断言写错**，不是实现错：

- 前两处（`state=0` 不应算未达标、131017-但-速度够）用的是 `unqualifiedRate = 0`，
  而官方是 `percent >= i && z`，`0 >= 0` 恒真 ⇒ 只要表非空就返回 1。测试应当用正阈值。
- `2/4` 那处按 brief 期望 50，官方 int 除法是 0（§6.1）。

修正断言后另发现 `RunReportBuilderTest` 里一处把正文 `segmentJson` 写成 `"0"` 的笔误
（实现一直是 `""`）：

```
TEST-...RunReportBuilderTest.xml :: useMobilityToolsComesFromTheSegmentTableAndTheBodyJsonStaysEmpty
  org.junit.ComparisonFailure: expected:<[0]> but was:<[]>
    at RunReportBuilderTest.kt:1253
```

### 8.2 新单测全绿

```
$ ./gradlew :app:testDebugUnitTest \
    --tests '...AnalysisSegmentsTest' --tests '...RunReportBuilderTest' \
    --tests '...RunUploadPacketTest' --console=plain
BUILD SUCCESSFUL in 1s
EXIT=0

TEST-...data.run.track.AnalysisSegmentsTest.xml   tests 13 fail 0 err 0
TEST-...data.run.upload.RunReportBuilderTest.xml  tests 62 fail 0 err 0
TEST-...data.run.upload.RunUploadPacketTest.xml   tests 18 fail 0 err 0
```

### 8.3 编译

```
$ ./gradlew :app:compileDebugKotlin --console=plain
BUILD SUCCESSFUL in 5s
```

### 8.4 `grep` 验收（`RunReportBuilder.kt`）

```
$ grep -n 'segment_json\|useMobilityTools\|segmentJson' \
    client/app/src/main/java/com/campusrun/client/data/run/upload/RunReportBuilder.kt

291:        // 分段表**只算一次**：信封 `segment_json` 与正文/签名的 `useMobilityTools` 必须来自
294:        val useMobilityTools = useMobilityToolsOf(segments, input.unqualifiedRate, input.openTimeInterval)
323:            input, distance, duration, stepsNum, avgStepFreq, speedStored, ascent, calorie, useMobilityTools,
329:            useMobilityTools,
605:            put(this, "segment_json", if (segments.isEmpty()) "" else gson.toJson(segments))
1021:        "useMobilityTools" to useMobilityTools.toString(),
1289:        // **正文的 `segmentJson` 恒为 `""`，这是官方的最终结果，不是缺实现。**
1296:        addProperty("segmentJson", "")
1316:        addProperty("useMobilityTools", useMobilityTools)
```

- `segment_json` 不再是常量 `""`（`:605`，空表时才写 `""`）。
- `useMobilityTools` 在 `:294` 只求值一次，`:323` / `:329` / `:1021` / `:1316` 全是同一个
  `useMobilityTools` 变量（签名与正文同值）。
- `segmentJson` 仍是 `""`（`:1296`），带 `:1289` 起的注释。

### 8.5 全套单测（⚠ 未能在本机跑完）

```
$ ./gradlew :app:testDebugUnitTest --console=plain
```

- 第一次（默认并发）：13 分钟后 `Process 'Gradle Test Executor 4' finished with non-zero
  exit value 137`（OOM 被杀）。
- 第二次（`--max-workers=2`）：4 分钟后 `exit value 143`（被别的进程 SIGTERM）。
- 第三次（`--max-workers=1`）：单 worker 连跑 3 分钟仍一个结果文件都没落盘，其他任务的
  测试 worker 同时在抢 CPU，`load average ≈ 42`，无法在合理时间内完成，已中止。

**这是环境问题，不是代码问题**：同一个工作区里还有别的任务在跑 Gradle 测试，机器 32 核
/ 31 GiB 被 20+ 个 python 进程与多组测试 worker 占满；单测进程堆只有 `-Xmx512m`。

已用**定向跑**（§8.2）覆盖本次改动涉及的主要类：`AnalysisSegmentsTest`（新）、
`RunReportBuilderTest`（含 4 个新用例）、`RunUploadPacketTest`（规则字段传递），共 93 个
用例全绿。`RunPolicy` / `TrackStore` / `RunSessionState` 的改动只加字段与默认值，没有
改既有逻辑，但它们的测试类**没有在本轮跑过**。

建议合并前在空载机器上补跑一次全套。
