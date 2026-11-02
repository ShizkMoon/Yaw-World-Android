# H4：线上「计分跑跑完直传」到底走哪条链

> 只读调查。未改动 `client/`、未改动 dex 反编译产物、未 `git add/commit/push`。
> 每条结论都贴了 `文件:行` 与原文，可用 `sed -n 'X,Yp' <path>` 复现。
> 强度标注：**confirmed** = 调用点/赋值点直接可见；**derived** = 由可达性推理得出（Java 侧无直接调用点，但所有入口都已穷举）；**unverified** = 无法从静态产物证明。
> 与 `2026-11-02-upload-chain-choice.md` 重叠的入口部分只做交叉引用，本文补的是「跑完那一刻」这一侧的取证（E3/E4 与逐字段对照）。

---

## §0 一句话结论

**线上走的是 A 链（Presenter/MVP）：`CreditRunPIml.getSportRecord()` → `complete = (mStatus == 1)`、`unCompleteReason = getUnCompleteReason()`、`selRunTime = getSelMinRunTime()`、`segmentJson = toJson(analysisList)`。**

- 入口部分 **confirmed**：`RunCreditFragment.prepositionService` 按 `policy` 0/1/2 分别启动 `RunRandomActivity`/`RunSequenceActivity`/`RunEndActivity`，三者都是 `RunCreditActivity` 的子类，presenter 是 `RunRandomPImpl`/`RunSequencePImpl`/`RunEndPImpl`，全部 `extends CreditRunPIml`。
- 「跑完时确实是 A 链在组包」 **derived**：唯一能走到 B 链（`CreditRunViewModel` + `RunUploadHelper`）的宿主 `CreditRunActivity` 在整个 Java 侧没有任何启动点（只有 manifest 声明 + 它自己的 lambda 内部类），所以 B 链在本 APK 里不可达。
- 唯一 **unverified** 的点：这条链上真正干活的几个方法（`finishSport`/`getPresenter`/`initData`/`getTipMsgAndSetStatus` 的调用点）在 dex 里是 `native` 或已被剥离，**A 链的运行时时序**只有 Java 骨架可证。B 链「不可达」这一判断不依赖这些方法——它依赖的是「没有人启动 `CreditRunActivity`」，这一点是穷举过的。

---

## E1：谁触发上传；两条链各自的可达性

### E1.1 计分跑起跑只有一个入口（confirmed）

`RunCreditFragment.java:1466-1540`：

```java
private final void prepositionService(...) {
    String str;
    int policy = this.viewModel.getPolicy();                      // :1468
    if (policy == 0) {
        str = "RunRandomActivity";
    } else if (policy != 1) {
        str = policy != 2 ? "RunFreeActivity" : "RunEndActivity";
    } else {
        str = "RunSequenceActivity";
    }
    ...
    int policy2 = RunCreditFragment.this.viewModel.getPolicy();
    if (policy2 == 0) {
        RunRandomActivity.Companion companion = RunRandomActivity.INSTANCE;   // :1517
        ... companion.OooO0O0(...);
        return;
    }
    if (policy2 == 1) {
        RunSequenceActivity.Companion companion2 = RunSequenceActivity.INSTANCE; // :1524
        ... companion2.OooO0O0(...);
        return;
    }
    if (policy2 != 2) { RunFreeActivity ... return; }               // :1531
    RunEndActivity.Companion companion4 = RunEndActivity.INSTANCE;  // :1537
    ... companion4.OooO0O0(...);
```

续跑同样只到这三个 Activity（`HomeActivity.java:870/872/874`）：

```java
} else if (((Boolean) this.OooO00o.getThird()).booleanValue()) {
    RunSequenceActivity.INSTANCE.OooO00o(...);          // :870
} else if (((SportRecord) this.OooO00o.getFirst()).getPolicy() == 2) {
    RunEndActivity.INSTANCE.OooO00o(...);               // :872
} else {
    RunRandomActivity.INSTANCE.OooO00o(...);            // :874
}
```

### E1.2 三个 Activity 的 presenter 类型（confirmed）

`CreditRunPIml.getSportRecord()` 是 `BaseRunPImpl.getSportRecord()` 在计分跑家族里的唯一具体实现，三个 PImpl 都不覆盖它。

| Activity | 声明 | presenter 类型 | `getSportRecord` 实现 |
| --- | --- | --- | --- |
| `RunRandomActivity` | `RunRandomActivity.java:17` `extends RunCreditActivity<OooOo>` | `RunRandomPImpl`（`RunRandomPImpl.java:27` `extends CreditRunPIml<o00Oo0>`） | `CreditRunPIml.java:511` |
| `RunSequenceActivity` | `RunSequenceActivity.java:13` `extends RunRandomActivity` | `RunSequencePImpl`（`RunSequencePImpl.java:22` `extends RunRandomPImpl`，即间接继承 `CreditRunPIml`） | 同上 |
| `RunEndActivity` | `RunEndActivity.java:14` `extends RunCreditActivity<o000oOoO>` | `RunEndPImpl`（`RunEndPImpl.java:24` `extends CreditRunPIml<Oooo000>`） | 同上 |

`RunCreditActivity.java:36`：`public abstract class RunCreditActivity<T extends OooOo> extends BaseRunActivity<T>`。

### E1.3 B 链的宿主没有任何启动点（derived）

`CreditRunActivity.java:48`：`public final class CreditRunActivity extends BaseActivity<BaseRunFragmentBinding>`，manifest 里只有声明、没有外部入口：

`analysis/apktool/AndroidManifest.xml:214`
```xml
<activity android:exported="false" android:launchMode="singleTask"
          android:name="com.zjwh.android_wh_physicalfitness.mvi.run.CreditRunActivity"
          android:screenOrientation="portrait"/>
```

全仓 `grep -rln "CreditRunActivity" analysis/jadx*/sources --include=*.java` 只命中 4 个文件：它自己，以及它自己的三个 lambda 合成类（`mvi/run/OooOOOO.java:7`、`OooOOO.java:7`、`OooOo00.java:5`，全是 `public final /* synthetic */ CreditRunActivity OooOO0o;`）。**没有 `startActivity`、没有 `Companion.OooO00o`、没有反射按名启动**。

它的 ViewModel 是懒加载的，而且取用方法是 `native`：

```java
// CreditRunActivity.java:830-831
public CreditRunActivity() {
    final Function0 function0 = null;
    this.viewModel = new ViewModelLazy(kotlin.jvm.internal.o0OOO0o.OooO0O0(CreditRunViewModel.class), ...);
// CreditRunActivity.java:889
public final native CreditRunViewModel getViewModel();
```

`finishRun` 的全部调用点（`grep -rn "finishRun(" mvi/`）：

| 文件:行 | 调用 |
| --- | --- |
| `CreditRunActivity.java:198` / `:205` | 结束确认弹窗 `onCancel`/`onConfirm` → `finishRun(true)` |
| `CreditRunViewModel.java:762` | 定位服务 `OooO0OO.OooO00o() <= 0` 时的自动结束 → `finishRun(false)` |
| `OutdoorRunActivity.java:234/241`、`OutdoorRunViewModel.java:642/1867` | 户外跑（sportType=6），与计分跑无关 |
| `RunCreditActivity.java:67`、`RunFreeActivity.java:32` | 是 A 链 base 的**无参** `finishRun()`，不同方法 |

所以 `CreditRunViewModel.finishRun(boolean)` 的唯一外部入口是 `CreditRunActivity` 的弹窗回调，而 `CreditRunActivity` 没有启动点 → **B 链在本 APK 里不可达**（derived；`CreditRunViewModel` 的唯一 `new` 也在 `CreditRunActivity` 的构造器里，见 E2）。

### E1.4 A 链上传方法链（confirmed，除 `getTipMsgAndSetStatus` 的调用点）

```java
// BaseRunPImpl.java:2588
public void uploadScore() {
    this.mOnUpload = true;
    ... ((com.zjwh.android_wh_physicalfitness.mvi.sport.OooO0O0) obj).showUploadDialog(0);
    emitSenseData();                       // :2596
}
// BaseRunPImpl.java:1298
public final void emitSenseData() {
    kotlinx.coroutines.flow.OooOO0O.Oooo0OO(CommonApiManager.OooO00o.o000Oo0(new OooO00o()), ViewModelKt.getViewModelScope(this));
}
// BaseRunPImpl.java:293-316  (OooO00o.onSuccess(Long) —— 服务器时间门)
if (minutes <= 5) {
    BaseRunPImpl.this.uploadObs();         // :305
} else {
    BaseRunPImpl.this.showHandleNetworkTime();  // :307
}
...
BaseRunPImpl.this.uploadFailed();          // :314 (onError)
```

`saveSportRecord()`（`BaseRunPImpl.java:2042`）是入口选择器：

```java
public void saveSportRecord() {
    if (this.mOnUpload) { return; }
    if (!Utils.OoooO(this.mContext.get())) { showUploadFailed(true); return; }
    try {
        if (com.zjwh...core.sport.OooOo.OooO().Oooo00O()) { uploadScore(); } else { uploadFailed(); }
    } catch (Exception e) { e.printStackTrace(); uploadFailed(); }
}
```

`uploadObs()`（`:2415`）先上传 OBS 载荷，再等 sessionId 回来，再组包+签名：

```java
public final void uploadObs() {
    RunDataUploadManger.OooO00o.OooOOo(DateUtil.OooO00o.OooO0OO("yyyyMMddHH", getUploadEntity().getStartTime()), this.runDataEntity, new Function1<...>...
        // 轮询：200ms × 100，直到 getIsSessionIdPause() == false
        r8.uploadRecord();                 // :2517（轮询结束后）
```

`uploadRecord()`（`:2578`）只是把 `OooOO0O`（`extends core.o000`，一个 Callable 任务）丢进线程池：

```java
public final void uploadRecord() {
    ... new OooOO0O().OooO00o();           // :2585
}
```

真正组包在这里（`BaseRunPImpl.java:560`）：

```java
public RequestBody call() throws Exception {
    String sportRecord = BaseRunPImpl.this.getSportRecord();   // :561
    if (sportRecord != null) {
        return RequestBody.Companion.create(sportRecord, MediaType.Companion.get("application/json;charset=utf-8"));
    }
    return null;
}
// :552-556
public void OooO(RequestBody requestBody) {
    ...
    BaseRunPImpl.this.getSaveSportRecord(requestBody);         // :555
}
// :870
private final void getSaveSportRecord(RequestBody params) {
    getFaceRecord();
    kotlinx.coroutines.flow.OooOO0O.Oooo0OO(CommonApiManager.OooO00o.o0000Oo0(params, new OooO0O0()), ViewModelKt.getViewModelScope(this));
}
```

`getTipMsgAndSetStatus()` 是 `mStatus` 的唯一写入者（E3），但**它在 Java 侧没有调用点**：`grep -rn "getTipMsgAndSetStatus" analysis/jadx-business/sources` 只命中 3 处声明——`CreditRunPIml.java:579`（抽象）、`RunRandomPImpl.java:151`、`RunEndPImpl.java:143`、`RunSequencePImpl.java:84`（实现）——以及接口 `mvi/run/OooOo.java:10`。调用它的 `finishSport()` / `autoFinishSport()` / `showSubmitDialog()` 在三个 Activity 里全是 `native`。**这是全篇唯一的 unverified 环节**：`mStatus` 一定由这三个实现写（写入点可见），但「谁在什么时候调它」不可见。

---

## E2：`CreditRunViewModel` / `CreditRunPIml` 的创建点

### B 链

| 对象 | 创建点 | 说明 |
| --- | --- | --- |
| `CreditRunViewModel` | `CreditRunActivity.java:831` `new ViewModelLazy(... CreditRunViewModel.class ...)`，取用方法 `:889 native getViewModel()` | 全仓唯一一处；`CreditRunViewModel.java:1043` 的构造器签名是 `(Application)`，与 `AndroidViewModel` 一致 |
| `RunUploadHelper` | `CreditRunViewModel.java:1049` `this.uploadHelper = new RunUploadHelper(ViewModelKt.getViewModelScope(this));` | 唯一创建点 |
| 宿主 Activity | 无（见 E1.3） | manifest 声明 + 无启动点 |

### A 链

| 对象 | 创建点 | 说明 |
| --- | --- | --- |
| `CreditRunPIml` | 抽象类，无直接实例；子类 `RunRandomPImpl`/`RunSequencePImpl`/`RunEndPImpl` | 三者都由各自 Activity 的 `getPresenter()` 返回，而 `getPresenter()` 在 Activity 里是 `native` |
| 宿主 Activity | `RunCreditFragment.java:1517/1524/1537`、`HomeActivity.java:870/872/874` | confirmed |

`CreditRunPIml.java:84`：

```java
@JvmField
public int mStatus;
```

---

## E3：`mStatus` 的全部写入者，以及正常跑完时的值

全仓 `mvi/sport/` 下对 `mStatus` 的写入只有 6 个文件、15 处（`grep -rn "mStatus = " analysis/jadx-business/sources/com/zjwh/android_wh_physicalfitness/mvi/sport/`）：

| 文件 | 行 | 值 |
| --- | --- | --- |
| `RunRandomPImpl.java` | 161 / 168 / 177 / 183 / 190 / 197 | 2 / **1** / 4 / 5 / 10 / 6 |
| `RunSequencePImpl.java` | 92 / 96 / 103 / 107 / 110 | 2 / **1** / 9 / 10 / 6 |
| `RunEndPImpl.java` | 153 / 162 / 170 / 177 / 184 | 2 / **1** / 6 / 10 / 4 |
| `CreditRunPIml.java` | 590 | 2（`giveUpSportRecord()`） |

`CreditRunPIml.java:590`：

```java
public void giveUpSportRecord() {
    this.mStatus = 2;
    super.giveUpSportRecord();
}
```

正常跑完（未放弃、未超时/无效）时的赋值：

```java
// RunRandomPImpl.java:168 —— 随机点跑
} else if (this.mDisEnough && this.mPassEnough && this.mAssesPass && this.mTotalTime >= this.mSelMinRunTime) {
    this.mStatus = 1;
// RunSequencePImpl.java:96 —— 顺序跑
} else if (this.mDisEnough && this.mSequenceFinish && this.mTotalTime >= this.mSelMinRunTime) {
    this.mStatus = 1;
// RunEndPImpl.java:162 —— 终点跑
if (z && this.mIsAroundEnd && this.mTotalTime >= this.mSelMinRunTime) {
    this.mStatus = 1;
```

**结论（confirmed，写入点可见）：正常跑完 `mStatus == 1` → `complete = true`、`unCompleteReason = 0`。** 没跑完时不是固定值，而是按失败原因给真实码：

```java
// RunRandomPImpl.java:215-231
public int getUnCompleteReason() {
    int i = this.mStatus;
    if (i == 2 || i == 4) { return 2; }
    if (i == 5) { return 3; }
    if (i == 6) { return 1; }
    if (i != 9) { return i != 10 ? 0 : 10; }
    return 9;
}
// RunEndPImpl.java:202-210：2/4→2，6→1，10→10，其余 0
// RunSequencePImpl 不覆盖 getUnCompleteReason，直接继承 RunRandomPImpl 的映射（`grep -n "getUnCompleteReason"` 在 Sequence 文件里只命中 @Metadata）
```

`CreditRunPIml.getSportRecord()` 把它翻译成两个字段（`CreditRunPIml.java:511-556`）：

```java
public String getSportRecord() throws DbException {
    ...
    UploadFormatEntity uploadEntity = getUploadEntity();
    if (this.mStatus != 1) {
        unCompleteReason = getUnCompleteReason();
        z = false;
    } else {
        unCompleteReason = 0;
        z = true;
    }
    ...
    uploadEntity.setSegmentJson(analysisList != null ? o0O0O00.OooO0Oo().toJson(analysisList) : null,
                                sportRecordOooOOoo.getUnqualifiedRate(), sportRecordOooOOoo.isOpenTimeInterval()); // :548
    ...
    uploadEntity.setComplete(z);                       // :550
    uploadEntity.setUnCompleteReason(unCompleteReason);// :551
    ...
    return HttpUtil.signRunRecord(uploadEntity, false); // :556
}
```

`selRunTime` 在 `getUploadEntity()` 里（`BaseRunPImpl.java:1488-1492`，`:1636-1640` 是同一逻辑的第二个分支）：

```java
if (this.mSportType != 4) {
    uploadFormatEntity.setSelRunTime(sportRecordOooOOoo.getSelMinRunTime());
} else {
    uploadFormatEntity.setSelRunTime(0);
}
```

计分跑 `sportType == 1`，所以取**规则的最小跑步时长**，不是 0。

---

## E4：A 链的步骤顺序，以及与我们链的对照

### A 链实际顺序（confirmed，除轮询内部）

```
finishSport(native) ──> getTipMsgAndSetStatus()   [写 mStatus；调用点 native]
   └─> saveSportRecord()                          BaseRunPImpl.java:2042
        └─> uploadScore()                         BaseRunPImpl.java:2588
             ├─ showUploadDialog(0)
             └─> emitSenseData()                  BaseRunPImpl.java:1298
                  └─ 服务器时间门 o000Oo0          → onSuccess: |now-server| ≤ 5min 才继续
                       └─> uploadObs()            BaseRunPImpl.java:2415
                            ├─ RunDataUploadManger.OooOOo(startTime, runDataEntity, …)   ← OBS PUT
                            └─ 轮询 getIsSessionIdPause()：200ms × 100（最多 20s）
                                 └─> uploadRecord()                      :2578
                                      └─ OooOO0O.call() → getSportRecord()   :561
                                           └─ getUploadEntity() + setComplete/setUnCompleteReason
                                                + setSegmentJson + HttpUtil.signRunRecord(entity,false)
                                      └─ OooO(requestBody) → getSaveSportRecord(body)  :555/:870
                                           └─ CommonApiManager.o0000Oo0(body)  → POST save/record
```

要点：**组包与签名发生在 OBS PUT 之后**（`getSportRecord()` 在 `call()` 里才被调用），`mStatus` 早在结束弹窗那一刻就定了，两者之间隔着 OBS 上传 + 最多 20s 轮询。`complete`/`unCompleteReason` 因此反映的是「结束时刻的判定」，不是「上传时刻的状态」。

### B 链（不可达，仅供参考）

`CreditRunViewModel.startUpload()`（`:1189`）→ `uploadHelper.OooO0OO(onTimeOk=uploadToObs)`（`:1196`，门在 `RunUploadHelper.java:403`）→ `uploadToObs()`（`:1313`）里 `OooO0O0(app, 1, mTotalTime, mTotalDis)` 组包 → `OooO0Oo(...)` PUT → `uploadRecord(entity)`（`:1251`）→ `OooO0o0(entity,…)`（`RunUploadHelper.java:497`，`signRunRecord` + save）。

`RunUploadHelper.java:262/285/286`：

```java
uploadFormatEntity.setSelRunTime(0);          // :262
...
uploadFormatEntity.setComplete(true);         // :285
uploadFormatEntity.setUnCompleteReason(0);    // :286
```

整条 B 链没有 `setSegmentJson`。

### 我们的链

`RunUploadRepository.upload()`（`client/app/.../data/run/upload/RunUploadRepository.kt:38-110`）：

```
serverTimeMillis() 门（|now - server| > 容忍 → Refused）   :42-47
RunReportBuilder.build(input, rrid)                        :49
UploadPacketSummary.record(...)                            :52
fetchPutTicket(objectKey)                                  :61
gateway.put(ticket, envelopeJson)                          :86
gateway.saveRecord(bodyJson)                               :100
```

与官方的差异（顺序层面，都属事实描述，不是判断）：

| 项 | 官方 A | 我们 |
| --- | --- | --- |
| 时间门位置 | 结束上传前，`emitSenseData` 的 `o000Oo0` 回调里 | 同样在 build 之前（`:42`） |
| 组包时机 | OBS PUT **之后**（`call()` → `getSportRecord()`） | OBS PUT **之前**（`:49`） |
| OBS 后等待 | `isSessionIdPause` 轮询，200ms × 100 | 无 |
| 签名 | `HttpUtil.signRunRecord(entity, false)`，在 `getSportRecord()` 末尾 | `RunReportBuilder` 内，save 前 |
| `segmentJson` | `toJson(analysisList)`（`:548`） | 正文 `""`（`RunReportBuilder.kt:1296`） |

---

## §对我们的影响（逐字段：官方值 vs 我们的值）

前提：我们的包是「A 的形状、B 的默认值、自己算的判定」三者混合。`RunReportBuilder.kt` 的默认值是 `complete = true`（`:92`）、`unCompleteReason = 0`（`:97`）、`selRunTime` 由调用方给（`:82`）、`segmentJson = ""`（`:1296`）。实际线上值由 `RunSessionController.kt:619-620` 从 `RunCompletion.outcomeOf(...)` 写入。

| 字段 | 官方 A（线上） | 官方 B（不可达） | 我们的值 | 一致？ |
| --- | --- | --- | --- | --- |
| `complete` | `mStatus == 1`，即**按规则真判**（`CreditRunPIml.java:550`） | 恒 `true`（`RunUploadHelper.java:285`） | `RunCompletion.outcomeOf()` 按 policy 真判（`RunCompletion.kt:145/172/197`）；`TrackStore` 缺省回落 `true`（`TrackStore.kt:599`） | ✅ 与 A 同语义 |
| `unCompleteReason` | `getUnCompleteReason()`：2/3/1/9/10（`CreditRunPIml.java:551`） | 恒 `0`（`RunUploadHelper.java:286`） | 同一套码（`RunCompletion.kt:60-72`） | ✅ 与 A 同语义 |
| `selRunTime` | `sportRecord.getSelMinRunTime()`（`BaseRunPImpl.java:1489`），仅 `sportType==4` 才 0 | 恒 `0`（`RunUploadHelper.java:262`） | `context.selMinRunTimeSeconds`（`RunUploadPacket.kt:103`）/ `snapshot.selRunTime`（`:194`），缺省 0（`TrackStore.kt:717`） | ✅ 与 A 同语义（需保证记录里有值） |
| `segmentJson` | `toJson(analysisList)`（`CreditRunPIml.java:548`） | 不设置 | `""`（`RunReportBuilder.kt:1296`） | ❌ **不一致** |
| `complete` 的时序 | 结束时刻判定，PUT 之后才写入包 | 恒真 | 结束时刻判定 | 语义一致 |

一句话：**除了 `segmentJson`，我们与线上 A 链逐字段同语义。** 之前担心的「`complete`/`unCompleteReason`/`selRunTime` 是不是该改成 B 的固定值」——按本报告的取证，**不该改**：B 链在这版 APK 里不可达，它的固定值是死代码。

---

## §建议

1. **`complete` / `unCompleteReason` / `selRunTime` 维持现状，不要改成 B 的固定值。** 理由：B 链不可达（E1.3），改过去等于把真实判定换成死代码的常量；`complete=true` 恒真会谎报成绩，服务端若复核（`faceCheck`、`unauthorized`、`analysisList` 都在同一包里）会判异常。风险为零的唯一改动是没有的——但**向 B 靠拢是纯负收益**。
2. **真正值得跟进的是 `segmentJson`**（E3/§对照表唯一不一致项）。官方 A 链在 `getSportRecord()` 里塞的是 `analysisList`（`AnalysisStateDB` 列表）的 JSON，我们恒为 `""`。这与 H4 的问题正交（不影响「走哪条链」的判断），但它是**下一个可测的字段差异**，建议单独开一个任务：确认 `setSegmentJson(list, unqualifiedRate, openTimeInterval)` 三参重载在 `openTimeInterval=false` 时是否仍序列化列表。
3. **A 链时序上的两处不可见风险（unverified，不建议据此改代码）**：
   - `getTipMsgAndSetStatus()` 的调用点 native → 无法证明「结束弹窗一定先于 `uploadRecord()`」。但 `mStatus` 的写入点全在 `getTipMsgAndSetStatus` 内，且 `getSportRecord()` 在 PUT 之后才读它，时序上留了足够间隔；除非 `mStatus` 默认 0 时直接上传，否则不会读到 0。我们的 `RunCompletion` 在结束时就定型，等价。
   - OBS 后的 `isSessionIdPause` 轮询（最多 20s）我们没有。官方在 PUT 成功后可能等 GeeGuard 回执才 save；若服务端 save 校验依赖该回执，缺轮询会是失败原因之一。这与 `-10000` 的既有调查相关，建议由那条线合并验证，不并入 H4。
4. **报告口径**：本报告没有改动任何代码；`client/` 与 `analysis/jadx-*` 均未写入。
