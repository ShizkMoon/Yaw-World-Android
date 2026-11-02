# 学分跑（sportType=1）到底走哪条上传链：Presenter vs ViewModel

> 只读调查，未改动 `client/` 任何文件。所有 `file:line` 均可用 `sed -n 'X,Yp' <path>` 复现。
> 与 `2026-11-02-upload-timing.md` 重叠的部分（时序、`uploadRecord` 内部、GeeGuard 与 `gmttime` 的区别、轮询）一律只引用，不重复。

---

## §0 结论

**本版本 APK 里，`sportType=1` 的学分跑在起跑时走的是 Presenter 链（`RunRandomActivity` / `RunSequenceActivity` / `RunEndActivity` → `RunXxxPImpl extends CreditRunPIml extends BaseRunPImpl`），不是 `CreditRunActivity` + `CreditRunViewModel` 那条链；证据强度：`likely`。**

强度定在 `likely` 而不是 `confirmed` 的唯一原因：这条链上真正干活的方法（`finishSport`、`getPresenter`、`initData`、`autoFinishSport`、`showSubmitDialog`）在 dex 里全是 `native`，构造位置在打包/加固层，Java 侧与所有已打包 `.so` 里都找不到对应实现或 `Java_com_zjwh_*` 符号（见 §5.1）。也就是说，**「入口指向哪条链」是确定的（§1），「那条链的运行时行为」只有 Java 骨架可证（§2/§3）**。

按这个结论，我们正文里应当修改的键是 **2 个**（`complete`、`unCompleteReason`，且只在 `policy=2` 时），其余 9 个维持现值 —— 详见 §4。

---

## §1 入口取证：从「开始跑步」到上传方法

### 1.1 学分跑入口只有一个：`RunCreditFragment`

| 步 | 动作 | 证据 |
| --- | --- | --- |
| 1 | `RunCreditFragment` 读 `viewModel.getPolicy()`，按 0/1/2 各选一个 Activity **名字** | `RunCreditFragment.java:1468-1474` |
| 2 | 权限回调成功后按同一 `policy` 分发（真正的启动点） | `RunCreditFragment.java:1516-1541` |
| 3 | `policy=0` → `RunRandomActivity.Companion.OooO0O0(...)` | `RunCreditFragment.java:1517-1522` |
| 4 | `policy=1` → `RunSequenceActivity.Companion.OooO0O0(...)` | `RunCreditFragment.java:1524-1529` |
| 5 | `policy=2` → `RunEndActivity.Companion.OooO0O0(...)` | `RunCreditFragment.java:1537-1540` |
| 6 | 续跑（列表里点「继续」）也按 `policy` 直连三个 Activity | `HomeActivity.java:865-875`（`:872` = `RunEndActivity`，`:874` = `RunRandomActivity`） |

**`CreditRunActivity` 在整个 dex 里没有任何启动点**：`grep -rn "CreditRunActivity" analysis/jadx*/sources` 只命中它自己、它自己的三个 lambda 内部类（`mvi/run/OooOOOO.java:7`、`OooOOO.java:7`、`OooOo00.java:5`，都是 `showUploadDialog`/`showCountdown` 的合成类）以及 `AndroidManifest.xml`。**Java 侧 0 个 `startActivity`/`Companion.OooO00o` 指向它**；它的 `:133 getViewModel().retryUpload()` 只在它自己被启动后才可能执行。

### 1.2 三个 Activity 的 Presenter 类型（决定走哪条 `getSportRecord`）

`CreditRunPIml.getSportRecord()` 是 `BaseRunPImpl.getSportRecord()`（抽象）在学分跑家族里的唯一具体实现，`RunEndPImpl` / `RunRandomPImpl` / `RunSequencePImpl` 都不覆盖它（`grep -n "String getSportRecord" mvi/sport/*.java` 只命中 `BaseRunPImpl:1344`、`CreditRunPIml:511`、`RunFreePImpl:346`、`BaseDueRunPImpl:1024`）。

| Activity | 泛型 / presenter 类型 | file:line | 该类型唯一实现 | 结论 |
| --- | --- | --- | --- | --- |
| `RunRandomActivity` | `extends RunCreditActivity<OooOo>` | `mvi/run/RunRandomActivity.java:17` | `RunRandomPImpl`（`mvi/sport/RunRandomPImpl.java:27`） | Presenter 链 |
| `RunSequenceActivity` | `extends RunRandomActivity` | `mvi/run/RunSequenceActivity.java:13` | `RunSequencePImpl`（`mvi/sport/RunSequencePImpl.java:22`） | Presenter 链 |
| `RunEndActivity` | `extends RunCreditActivity<com.zjwh...mvi.sport.o000oOoO>` | `mvi/run/RunEndActivity.java:14` | `RunEndPImpl`（`mvi/sport/RunEndPImpl.java:24`） | Presenter 链 |
| `CreditRunActivity` | `extends BaseActivity<...>`（**不是** `BaseRunActivity`），自带 `CreditRunViewModel` 字段 | `mvi/run/CreditRunActivity.java:48`、`:69`（`private final kotlin.OooOO0 viewModel`） | — | ViewModel 链 |

`RunEndActivity` 的 presenter 绑定还有一层独立佐证：dap 方法表里它声明了**两个** `getPresenter()`，与 Kotlin 协变返回的桥方法模式完全吻合：

```
acc=0x1041 virtual  getPresenter()Lcom/zjwh/android_wh_physicalfitness/mvi/sport/OooO00o;   ← 编译器桥
acc=0x0101 virtual  getPresenter()Lcom/zjwh/android_wh_physicalfitness/mvi/sport/o000oOoO;  ← 源码声明的返回类型
```

（同法：`RunRandomActivity` 是 `()Lmvi/run/OooOo;` @0x0101 + `()Lmvi/sport/OooO00o;` @0x1041。）桥方法只在源码写了更窄的协变返回类型时才会生成，所以 `RunEndActivity.getPresenter()` 的静态类型就是 `o000oOoO`；`grep -rn "o000oOoO" --include=*.java` 里**唯一实现该接口的类就是 `RunEndPImpl`**（`mvi/sport/o000oOoO.java:4` 是接口声明，实现只有 `RunEndPImpl`）。

对应到结束动作：`RunEndActivity.java:71` / `:51` 都是 `getPresenter().finishSport(true)` → `RunEndPImpl.finishSport`（`mvi/sport/RunEndPImpl.java:58`）→ `:108-110 if (needUpload) saveSportRecord()`。

### 1.3 从结束到上传方法的完整调用链（Presenter 链）

```
RunEndActivity.getPresenter().finishSport(true)                 mvi/run/RunEndActivity.java:71
  └ RunEndPImpl.finishSport(boolean)                            mvi/sport/RunEndPImpl.java:58-115
      └ BaseRunPImpl.saveSportRecord()                          mvi/sport/BaseRunPImpl.java:2042-2060
          └ uploadScore()                                       mvi/sport/BaseRunPImpl.java:2588-2596
              ├ mOnUpload = true                                :2589
              ├ view.showUploadDialog(0)                        :2593
              └ emitSenseData()（=网络校时，不是 GeeGuard）      :2595 → :1298-1300
                  └ CommonApiManager...o000Oo0(new OooO00o())   :1299
                      └ 时间差 ≤ 5 分钟 → uploadObs()           :304-305
                          └ uploadObs()                         :2415-2575
                              ├ OBS PUT 成功 → invoke2(String)  :2544-2549
                              │   ├ getEmitSenseData()          :2547  → GeeGuard 回执写静态量
                              │   └ 200ms × 100 轮询            :2468-2519
                              │       └ isSessionIdPause 归零 → uploadRecord()  :2517
                              └ uploadRecord()                  :2578-2586
                                  └ getSportRecord()            CreditRunPIml.java:511-557
                                      └ HttpUtil.signRunRecord(entity,false)  :556
```

（`emitSenseData` 与 `getEmitSenseData` 是两个不同的东西、轮询的 200ms×100 上限、`uploadRecord` 的内部结构，`2026-11-02-upload-timing.md` §1–§3 已完整证明，此处只引用。）

### 1.4 ViewModel 链为什么仍在 APK 里

`CreditRunViewModel` 是一套平行的、自洽的完整实现（`startUpload:1189-1242` → `uploadToObs:1312-1320` → `uploadRecord:1251-1310`；触发点 `finishRun:1356-1384` 的 `:1382 startUpload()` 与 `retryUpload:1501-1503`），但它**只被 `CreditRunActivity` 引用**（`grep -rln "CreditRunViewModel" --include=*.java` 除自身外只有 `mvi/run/CreditRunActivity.java`，见其 `:69` 字段与 `:133` / `:196` / `:198` 调用），而 `CreditRunActivity` 没有启动点（§1.1）。所以它在本版本里是**可达但无人进入**的死支路——不是「另一条也在用」，而是「两套并存、只有一套有入口」。

`RunCreditActivity` 与 `CreditRunActivity` 是两个完全不同的类（前者 `mvi/run/RunCreditActivity.java:36` 是 `BaseRunActivity` 的抽象子类；后者 `mvi/run/CreditRunActivity.java:48` 直接继承 `BaseActivity`），名字相近，容易误配。

---

## §2 两条链的 setter 对照

两条链都 `new UploadFormatEntity()`，序列化都用**不带 `serializeNulls` 的** `o0O0O00.OooO00o`（`core/o0O0O00.java:12`，`new Gson()`；带 `serializeNulls` 的是 `:43-52` 的 `OooO0Oo()`，本路径不用）。所以：**`String` 字段为 `null` 时整个键不出现；基本类型/布尔永远出现（0 / false）。**

### 2.1 链 A：Presenter（`BaseRunPImpl.getUploadEntity()` + `CreditRunPIml.getSportRecord()`）

`getUploadEntity()` 只有一个方法（`BaseRunPImpl.java:1380-1711`），方法体里有两段重复的构造块（`:1467-1560` 与 `:1590-1711`，jadx 标注为 code duplicated；两段都从 `new UploadFormatEntity()` 开始，`setGeeToken/setErrorCode` 分别在 `:1469/:1470` 与 `:1617/:1618`），字段取值一致。

| setter | 值来源 | 证据 |
| --- | --- | --- |
| `setGeeToken` | 静态 `o00OoO0o.OooO0OO.OooOOo`（默认 `""`） | `BaseRunPImpl.java:1469`；`jadx-entity/sources/o00OoO0o/OooO0OO.java:22`、`:69-71` |
| `setErrorCode` | 静态 `o00OoO0o.OooO0OO.OooOOoo`（默认 `-999`） | `BaseRunPImpl.java:1470`；`OooO0OO.java:23`、`:65-67` |
| `setUuid` / `setUid` / `setSportType` | `SportRecord` | `:1472`/`:1473`/`:1475` |
| `setAllLocJson("")` | 常量 | `:1474` |
| `setTotalTime` / `setTotalDis` / `setSpeed` / `setStartTime` / `setStopTime` | `SportRecord` | `:1476-1481` |
| `setTotalSteps` / `setAvgStepFreq` | 10 秒行聚合 | `:1482-1483` |
| `setStepsPerTenSec` / `setSpeedPerTenSec` | `o00Oo0.OooOO0O()`（空 list） | `:1484-1485` |
| **`setThemeId`** | `SportRecord.themeId`（见 2.3） | `:1486` |
| `setSelectedUnid` | `SportRecord.unid` | `:1487` |
| **`setSelRunTime`** | `SportRecord.selMinRunTime`（`sportType==4` 时写 0） | `:1488-1492` |
| `setSelDistance` | `CacheDataUtils.OooOOO0().OooO0o()` | `:1493-1495` |
| `setRoomId` / `setCalorie` / `setPolicy` / `setValidDis` / `setValidTime` / `setGoalId` / `setAddress` / `setAvgPower` / `setTotalAscent` | 各自来源 | `:1496-1517` |
| **`setStatus`** | 静态 `o00OoO0o.OooO0OO.OooOO0oO()` = 字段 `OooOOOO`（默认 0，**全 APK 无 Java 写入者**） | `CreditRunPIml.java:527`；`OooO0OO.java:6`、`:45-47` |
| **`setSegmentJson(json, unqualifiedRate, openTimeInterval)`** | `AnalysisStateDB` 列表序列化；**无论入参如何，方法末尾都把 `segmentJson` 置 `""`** | `CreditRunPIml.java:548`；`entity/UploadFormatEntity.java:461-496`（`:494 this.segmentJson = ""`） |
| **`setFivePointJson`** | `toJson(PointJsonEntity)` —— **容器对象**（5 个字段，见 §3） | `CreditRunPIml.java:549`；`entity/PointJsonEntity.java:6-13` |
| **`setComplete` / `setUnCompleteReason`** | `mStatus == 1` → `true`/`0`；否则 `false`/`getUnCompleteReason()` | `CreditRunPIml.java:516-522`、`:550-551` |
| **`setUnauthorized`** | `OooOo.OooO().OooOooo()` = `SportRecord.unauthorized` | `CreditRunPIml.java:552`；`core/sport/OooOo.java:320-326` |
| **`setThemeId`** | `OooOo.OooO().OooOoOO()` = `SportRecord.themeId`（覆盖 `:1486` 同值） | `CreditRunPIml.java:553`；`OooOo.java:288-294` |
| **`setFaceCheck`** | `this.checkStatus` | `CreditRunPIml.java:554` |
| `setUseMobilityTools` | 只由 `setSegmentJson(3 参)` 写：满足条件为 1，且顺带 `setStatus(1)` | `UploadFormatEntity.java:490-493` |
| **未设置**（保持字段默认） | `complete=false`、`errorCode=0`、`faceCheck=0`、`fivePointJson=null`、`geeToken=null`、`getPrize=false`、`isUpload=false`、**`more=true`**、`segmentJson=null`、`status=0`、`themeId=0`、`unCompleteReason=0`、`unauthorized=0`、`useMobilityTools=0` | `entity/UploadFormatEntity.java:19-57`（`:31 more = true`） |

写回 JSON：`HttpUtil.signRunRecord(entity,false)` 先用 `UploadSignEntity` 反射出 30 字段签名（`core/HttpUtil.java:204-218`；`entity/UploadSignEntity.java:74-106`），再用非 null Gson 序列化整个 `UploadFormatEntity`（`:213`）。

### 2.2 链 B：ViewModel（`RunUploadHelper.buildUploadData`）

| setter | 值来源 | 证据 |
| --- | --- | --- |
| `setGeeToken` / `setErrorCode` | **同样读那对静态量** | `helper/RunUploadHelper.java:243-244` |
| `setUuid` / `setUid` / `setSportType` | `SportRecord` | `:245-246`、`:249` |
| `setAllLocJson("")` | 常量 | `:248` |
| `setTotalTime` / `setTotalDis` / `setSpeed` / `setStartTime` / `setStopTime` | 入参/`SportRecord` | `:250-255` |
| `setTotalSteps` / `setAvgStepFreq` / `setStepsPerTenSec` / `setSpeedPerTenSec` | 10 秒行 | `:256-259` |
| **`setThemeId`** | `SportRecord.themeId` | `:260` |
| `setSelectedUnid` | `SportRecord.unid` | `:261` |
| **`setSelRunTime(0)`** | **硬编码 0**（与链 A 不同） | `:262` |
| `setSelDistance` | `CacheDataUtils`，为空时兜底 **2000** | `:263-264` |
| `setRoomId` / `setCalorie` / `setPolicy` / `setValidDis` / `setValidTime` / `setGoalId` / `setAddress` / `setTotalAscent` / `setAvgPower` | 各自来源 | `:265-281` |
| **`setStatus`** | **同一个**静态 `OooOOOO` | `:282` |
| **`setFivePointJson`** | `sportType==1` 时 `toJson(list3 ?: emptyList)` —— **裸数组**（与链 A 的容器不同） | `:283` |
| **`setComplete(true)` / `setUnCompleteReason(0)`** | **恒定完赛**（与链 A 的 `mStatus` 判定不同） | `:285-286` |
| **`setFaceCheck`** | 仅 `sportType==1||4` 时设置：`!faceEnabled ? 0 : (!allPassed ? 2 : 1)` | `:385`（块 `:333-389`） |
| **未设置** | `unauthorized`（→0）、`useMobilityTools`（→0）、**`segmentJson` 从不调用 → null → 键不出现**（链 A 是 `""`） | 全方法无 `setSegmentJson`/`setUnauthorized` |
| 返回 | `return new Pair(uploadFormatEntity, runDataEntity)`；`SportRecord == null` 时返回 `null` | `:396`；`:173-176` |

### 2.3 `themeId` 的真实默认值（两条链共用）

`SportRecord.themeId` ← `DataStoreUtils.OooO0Oo("run_themeId", -1)`，**默认 -1**：`core/sport/OooOo.java:433`（另见 `core/Utils.java:530,657,777,788` 同键同默认）。所以「用户从没选过主题」时官方发的是 **`-1`**，不是 0。

---

## §3 逐字段对照

> 「序列化后」一列按 §2 的 Gson 规则（非 null Gson、`String` null 丢键）。
> 「我方现值」= `client/.../RunReportBuilder.kt` 的正文与签名。

| 字段 | 链 A（Presenter） | 链 B（VM/历史） | 我方现值 | 是否需改 |
| --- | --- | --- | --- | --- |
| `geeToken` | 静态量，正常情况下 `""`；**只有** `getEmitSenseData()` 的 GeeGuard 回调成功才非空（`DeepKnowUtils$emitSenseData$2.java:44-57`：200→`respondedGeeToken`，-300/-500/-501→`geeToken`，-200/其他→`""`） | 同左，**但本链没有任何代码调用 GeeGuard 去填它**（`mvi/sport/credit/` 与 `helper/` 下 `grep -rln "DeepKnowUtils\|GeeGuard"` 为 0 命中） | `""`（`RunReportBuilder.kt:869`、`:755`） | 否 |
| `errorCode` | 静态量：成功 `-999` → 变成 GeeGuard 实际返回码（200 时是 200，-200/-300/-500/-501 原样，其他 → `-999`） | 同左，且永远停在 `-999` | `-999`（`:864`、`:753`，`ERROR_CODE_UNCHECKED` 定义在 `:147`） | 否 |
| `complete` | `mStatus == 1`（`CreditRunPIml.java:516-522`） | 恒 `true`（`:285`） | `input.complete`（`:863`/`:752`） | **是**（仅 `policy=2`，见 §4） |
| `unCompleteReason` | `mStatus==1→0`；否则按各 PImpl：`2/4→2`、`5→3`、`6→1`、`9→9`、`10→10`（`RunEndPImpl.java:203-211`、`RunRandomPImpl.java:215-230`、`RunSequencePImpl.java:85-113`） | 恒 `0` | `input.unCompleteReason`（`:902`/`:773`） | **是**（仅 `policy=2`，见 §4） |
| `status` | 静态 `OooOOOO`，**全 APK 无 Java 写入者 → 恒 0** | 同一个静态量，同样恒 0 | `0`（`:893`/`:765`） | 否 |
| `segmentJson` | `setSegmentJson(json,rate,open)` 之后恒 `""`（`UploadFormatEntity.java:494`）→ **键存在、值为空串** | 从不调用 → `null` → **键不存在** | `""`（`:885`） | 否（与链 A 一致） |
| `fivePointJson` | `toJson(PointJsonEntity)` = 容器 JSON 字符串：`{fivePointJson, freedomShowFence, geoFencesJson, runAreaId, useZip}`（`PointJsonEntity.java:6-13`，构造于 `CreditRunPIml.java:525`） | 裸数组 `[...]`（`:283`） | 容器（`:868` → `fivePointContainer` `:707-713`） | 否（与链 A 一致） |
| `themeId` | `SportRecord.themeId` ← `run_themeId` 默认 **-1** | 同 | `-1`（`:89`、`:896`） | 否（已一致；若运行期读到别的值则以运行期为准） |
| `faceCheck` | `this.checkStatus`；**人脸验证未开启时显式置 0**（`BaseRunPImpl.java:1552-1554` / `:1698-1702`） | 仅 1/4 类设置，其余 0（`:385`） | `0`（`:865`/`:754`） | 否（我方无刷脸流程 → 0 正是官方「未开启」的值） |
| `isUpload` | 从不设置 → `false`（`:26`） | 同 | `false`（`:872`） | 否 |
| `more` | 从不设置 → 字段初值 `true`（`:31`） | 同 | `true`（`:877`） | 否 |
| `getPrize` | 从不设置 → `false`（`:24`） | 同 | `false`（`:870`/`:756`） | 否 |
| `unauthorized`（顺带） | `SportRecord.unauthorized`：写记录时 `((前台权限 && 后台定位权限) ? 1 : 0) ^ 1`（`OooOo.java:448`），两条权限都给时 = **0** | 从不设置 → 0 | `0`（`:903`/`:774`） | 否 |
| `useMobilityTools`（顺带） | 默认 0；仅当 `segmentJson` 3 参解析判定命中且 `openTimeInterval` 时为 1，**并同时把 `status` 改成 1**（`UploadFormatEntity.java:487-493`） | 从不设置 → 0 | `0`（`:904`） | 否 |

**签名实体覆盖面**（决定改键要不要同步改签名）：`UploadSignEntity` 含 `geeToken / errorCode / complete / unCompleteReason / status / themeId / faceCheck / getPrize / useMobilityTools / selRunTime / selDistance`，**不含** `segmentJson / fivePointJson / isUpload / more / unauthorized`（`entity/UploadSignEntity.java:10-39`）。故 §4 要改的 `complete`、`unCompleteReason` 必须**正文与签名两处同步**。

---

## §4 具体建议

### 4.1 先分清我们的 `policy` 落到哪一支

我方 `RunPolicy.kt` 的 `RunMode`：`RANDOM(0)` / `SEQUENCE(1)` / `DESTINATION(2)`；`RunSessionController.kt:509` 只把 **`policy==1`** 交给顺序分支（`sequential = final.launch.sequential` ← `RunViewModel.kt:779 state.policyMode == RunMode.SEQUENCE`）。也就是说：**`policy=0` 与 `policy=2` 现在共用 `RunCompletion.outcomeOf(sequential=false)` 那套「随机点」判定**（`RunCompletion.kt:89-99`）。而这套判定的 1/2/3/9/10 语义正是 `RunRandomPImpl.getUnCompleteReason` 的镜像（`RunRandomPImpl.java:215-230`）。

对照官方三支：

| policy | 官方 Activity | 官方 PImpl | 完赛条件 | reason 值域 |
| --- | --- | --- | --- | --- |
| 0 | `RunRandomActivity` | `RunRandomPImpl` | `mDisEnough && mPassEnough && mAssesPass && mTotalTime >= mSelMinRunTime` | 2/3/1/10 |
| 1 | `RunSequenceActivity` | `RunSequencePImpl` | `mDisEnough && mSequenceFinish && mTotalTime >= mSelMinRunTime` | 2/9/10/1 |
| **2** | `RunEndActivity` | **`RunEndPImpl`** | **`mDisEnough && mIsAroundEnd && mTotalTime >= mSelMinRunTime`** | **2/2/1(?)/10**（见下） |

`RunEndPImpl.getTipMsgAndSetStatus`（`RunEndPImpl.java:143-199`）的完整分支：

```
mTotalTime <= 30s                → mStatus = 2   （→ reason 2）
mDisEnough && mIsAroundEnd && t>=selMin  → mStatus = 1   （→ complete=true, reason 0）
!mDisEnough                      → mStatus = 6   （→ reason 1）
t < selMin                       → mStatus = 10  （→ reason 10）
否则（距离够、时间够、但没到终点） → mStatus = 4   （→ reason 2）
```

`getUnCompleteReason`（`RunEndPImpl.java:202-211`）：`2||4 → 2`、`6 → 1`、`10 → 10`、其他 → 0。**`5`（点数不够）与 `9`（顺序未完成）在这个 PImpl 里永远不会出现**——`policy=2` 没有「随机点/顺序点」这两个概念，判据是**有没有到达终点**（`mIsAroundEnd`，`RunEndPImpl.java:24` 的私有字段 + `isAroundEnd()` 覆盖）。

### 4.2 因此：`policy=2` 时我方需要改 2 个键

**要改的键：`complete`、`unCompleteReason`（正文 `RunReportBuilder.kt:863`/`:902` + 签名 `:752`/`:773`）。**

理由：现在 `policy=2` 走的是随机点分支（`:89-99`），会：

- 因为**没有任何非固定点被通过**而 `passEnough=false` → 返回 `unCompleteReason = 3`（`RunCompletion.kt:46`、`:96`）；
- 若连固定评估点也没过 → `2`（`:95`）。

但 `RunEndPImpl` 里 `3` 根本不存在，而「距离够 + 时间够 + 到终点」就能判 `complete=true`。参照实现应为：

```
if (duration <= 30s)                    → (false, 2)
else if (!distanceEnough)               → (false, 1)
else if (duration < selRunTime)         → (false, 10)
else if (!aroundEnd)                    → (false, 2)     ← 对应 mStatus 4
else                                    → (true, 0)
```

（`aroundEnd` 判据本身要另证：`RunEndPImpl.isAroundEnd()` 的定义在 `RunEndPImpl.java:219`，判定的是与终点围栏的距离；本次未展开，列入 §5。）

**`policy=0` 与 `policy=1` 不需要改**：`RunCompletion.kt:78-99` 的两支与 `RunSequencePImpl.java:85-113` / `RunRandomPImpl.java:150-230` 逐分支一致（含 `9` 只在顺序链、`3` 只在随机链）。

### 4.3 另外 9 个键：维持现值，理由已写进 §3 的形式

`geeToken / errorCode / status / segmentJson / fivePointJson / themeId / faceCheck / isUpload / more / getPrize` —— 我方现值与 **链 A（Presenter，本结论选中的那条）** 的实际值逐项一致，不需要改。

值得注意的是：**`geeToken=""` / `errorCode=-999` 本身并没有错**。`-999` 正是官方 GeeGuard 回执的兜底码（`DeepKnowUtils$emitSenseData$2.java:56-57`），`""` 正是 **`-200` 分支**的值（`:49-51`）。所以「我们硬编码这对值」和「官方在 GeeGuard 未通过时发的东西」是同一个形状；真正的差距不在键值，而在于官方在正常路径上会先拿到 200 并把 `respondedGeeToken` 写进去。**这条差距无法靠改正文键解决**，需要先解决 GeeGuard 回执本身（§5.3）。

---

## §5 未证实项（不猜）

1. **`native` 方法的实现位置未定位。** `RunEndActivity` 的 `getPresenter()` / `finishSport()` / `initData()` / `autoFinishSport()` / `showSubmitDialog()` 在 dex 里 `acc=0x0101` 且方法表无对应 code（`native`）；`RunRandomActivity`/`RunSequenceActivity`/`RunFreeActivity` 同理。在所有已打包 `.so`（含 `libijiami_1011.so`、`libzxprotect.so`、`libnesec.so`）里 `grep Java_com_zjwh_` 无命中，`analysis/apktool` 下也无对应 smali。**因此「`RunEndActivity` 运行时真的 new 了 `RunEndPImpl`」这一步没有直接字节码证据**，只能由「源码类型 `o000oOoO` + 唯一实现 + 桥方法存在」推断。这是 §0 把强度压在 `likely` 的全部分量所在。
2. **`CreditRunActivity` 能否被非 Java 入口启动**（如原生推送、WebView/Flutter bridge、动态下发路由）。manifest 里它 `exported=false` 且 `launchMode=2`（`analysis/recon/manifest.xmltree:483-486`），Java 侧无启动点；但 `exported=false` 不能排除同包内的 native 代码启动它。本次未穷尽 native 侧的字符串。
3. **GeeGuard 回执的请求内容与成功条件**：`submitReceipt` 的入参、`respondedGeeToken` 的产生条件、服务端是否强制校验——全部未证，也不在本次任务范围。相关事实只有：`DeepKnowUtils.OooO0OO(Function2)` 走 `submitReceipt(ctx, null, cb)`（`DeepKnowUtils$emitSenseData$2.java`），`OooO0Oo(JSONObject)` 走 `submitReceipt(ctx, json, cb)` 且回调为空（`DeepKnowUtils$emitSenseData$1.java`）。
4. **`mIsAroundEnd` 的判定来源**：`RunEndPImpl.isAroundEnd()` 的具体实现（终点围栏距离阈值）本次未展开，§4.2 的 `aroundEnd` 建议以「参考实现」给出，落地前需补证。
5. **`policy=2` 在线上服务器是否可达**：我方 `RunPolicy.kt:28` 的注释写着「DESTINATION 在线上服务器不可用——点路由 404」。若学校确实只发 `policy=0`，则 §4.2 的修改是**防御性**的、当前不会触发。本条与 `RunEndPImpl` 存在并不矛盾（客户端保留完整实现，服务器可以选择不发）。
6. **`status` 静态量是否可能被 native 侧写入**：Java 侧确认零写入者（§2.1），但 native 代码可能直接改 `OooO0OO.OooOOOO`。若如此，`status` 可能非 0，我方 `0` 就需要跟着变。未证。
7. **「短跑根本不上传」这一点两边可能不同**：`RunEndPImpl.finishSport` 只要 `needUpload=true` 就走 `saveSportRecord()`（`RunEndPImpl.java:108-110`），而 `RunEndPImpl.getTipMsgAndSetStatus` 对 `mTotalTime <= 30s` 只是判 `mStatus = 2`（`RunEndPImpl.java:151-153`）——**官方似乎仍会把不足 30 秒的记录以 `complete=false / reason=2` 传上去**。我方 `RunCompletion.isUploadable`（`RunCompletion.kt:64-65`）是「≤30s 或 <100m 一律不上传」。这条差异本次未验证（需要看 `saveSportRecord` 之外的调用方或 `mOnUpload` 守卫），若确认，则会影响「哪些记录会出现在服务器上」，但不影响 §4 的键值结论。
