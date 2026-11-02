# 上传时序：OBS PUT 成功之后、`save/record` 之前，官方客户端到底做了什么

日期：2026-11-02
范围：只读排查。证据全部来自仓库内的 jadx 反编译产物与设备日志；未运行 gradle，未做任何 git 写操作。
结论标注规则：**确认** = 反编译代码可直接读出；**推测（强/中/弱）** = 代码给出线索但没有直接证据；**未找到** = 仓库内不存在。

---

## 0. 证据来源与两条路线的可见性

| 路线 | 是否存在 | 说明 |
| --- | --- | --- |
| jadx 业务 dex | 有 | `analysis/jadx-business/sources/.../mvi/sport/BaseRunPImpl.java` |
| apktool smali | **没有 `BaseRunPImpl`** | `analysis/apktool/` 下只有 30 个 `.smali`（`a/`、`com/netease/nis/wrapper/*`），没有业务类。本文件所有 Java 代码都来自 jadx，不是 smali |
| 原始 dex | 有 | `analysis/dump/business.dex`、`business-entity.dex`，本次未再反汇编（jadx 的字节码块已足够） |

两处 jadx 反编译失败点（不是代码缺失，是 jadx 的 region 上限）：

- `BaseRunPImpl.java:2440-2450`：`JadxOverflowException: Regions count limit reached`，轮询协程以带 `L1a/L59/L6a` 标签的字节码块给出；语义可从标签直接读出。
- `BaseRunPImpl.java:2520` 附近同理，`throw new UnsupportedOperationException("Method not decompiled: ...")`。

另有三个后台 agent 仍在跑（字段 dex 规格、原生轨迹门限、originalSign 取值），与本文结论无依赖。

---

## 1. `uploadRecord()` 全文：谁触发、调了什么、有没有等待/重试

### 1.1 方法体（`BaseRunPImpl.java:2578-2586`，完整）

```java
public final void uploadRecord() {
    o00o0000.OooOO0.OooO0O0("日志", "----跑步=====BaseRunPImpl-00000000000");
    MyRunningGoalStore myRunningGoalStore = MyRunningGoalStore.OooO00o;
    MyRunningGoalStore.RunType runTypeOooOOOO = myRunningGoalStore.OooOOOO(this.mSportType);
    if (runTypeOooOOOO != null) {
        myRunningGoalStore.OooO00o(runTypeOooOOOO);
    }
    new OooOO0O().OooO00o();
}
```

### 1.2 前置动作：刷新跑步目标缓存

- `MyRunningGoalStore.OooO00o(RunType)` 只是把该目标的两条 key 从 `share_date` SharedPreferences 里删掉：`MyRunningGoalStore.java:78-81` → `o0000OO0.OooO0Oo(str)` → `analysis/jadx-business/sources/com/zjwh/android_wh_physicalfitness/core/o0000OO0.java:87-91`（`editor.remove(str).commit()`）。
- 与上传结果无关，纯粹是 UI 目标进度的缓存失效。

### 1.3 真正的网络动作：`new OooOO0O().OooO00o()`

- `OooOO0O` 是 `core.o000` 的匿名子类，定义在 `BaseRunPImpl.java:518-567`。
- `core.o000.OooO00o()` 记录调用栈后把任务丢进线程池：`core/o000.java:210-227`（`executor.execute(OooO0OO())`，`OooO0OO()` 包成 `FutureTask`）。
- `call()` 的执行顺序：`core/o000.java:175-204`
  1. `OooO0Oo()` → `OooO0o()`（`onStart`，`BaseRunPImpl.OooOO0O` 未覆写，空实现）
  2. `OooO0o0(OooO00o())`，其中 `OooO00o()` = `this.OooOO0o.call()`（`core/o000.java:130-132`）——即子类 `call()`：
     ```java
     public RequestBody call() throws Exception {
         String sportRecord = BaseRunPImpl.this.getSportRecord();
         if (sportRecord != null) return RequestBody.create(sportRecord, MediaType.get("application/json;charset=utf-8"));
         return null;
     }
     ```
     （`BaseRunPImpl.java:558-566`）
  3. `OooO0o0(Object)` → `OooO(RequestBody)`（`core/o000.java:160-162`）→ 子类覆写：`BaseRunPImpl.java:550-556`
     ```java
     public void OooO(RequestBody requestBody) {
         super.OooO(requestBody);
         AppExtendKt.OooOo("上传数据" + requestBody);
         BaseRunPImpl.this.getSaveSportRecord(requestBody);
     }
     ```
  4. `OooO0OO()` → `OooO0oo()`（`onFinished`）→ 子类 `mUploadCount++`（`BaseRunPImpl.java:533-537`）
- 异常分支：`call()` 捕获 `Exception` → `OooO0O0(e)` → `OooO0o0(Exception)` → 子类 `showUploadDialog(mUploadCount > 1 ? 2 : 1)`（`BaseRunPImpl.java:522-531`）；`Throwable` → `OooOO0(t)` 同样弹窗（`:539-548`）。

### 1.4 有没有等待 / 重试 / 轮询

- **`uploadRecord()` 内部没有**：没有 delay、没有循环、没有重试计数。它只是发起一次 `save/record`。
- 等待与轮询发生在**它被调用之前**（见第 3 节的 `isSessionIdPause` 循环）。
- 失败后也没有自动重试：`mUploadCount` 只用来决定弹窗文案（`BaseRunPImpl.java:530/547`），真正的重传靠 DAO 行未标记 + 下次进入/手动重试（与 `docs/25-run-session-contract.md:411-421` 一致）。

### 1.5 附带结论：`save/record` 正文里的 `geeToken` 是「此刻」读的

- `getSportRecord()` 每次都会重新 `getUploadEntity()`：`CreditRunPIml.java:515`；`getUploadEntity()` 在 `BaseRunPImpl.java:1380` 构建，其中
  ```java
  uploadFormatEntity.setGeeToken(oooO0OO.OooO0OO());   // :1469
  uploadFormatEntity.setErrorCode(oooO0OO.OooO00o());  // :1470
  ```
  读的是静态 `o00OoO0o.OooO0OO` 的当前值（`analysis/jadx-entity/sources/o00OoO0o/OooO0OO.java:22-23`，`OooOOo=""` / `OooOOoo=-999`）。
- 这意味着：`save/record` 的 `geeToken` 是否为空，取决于 GeeGuard 回调有没有在 `uploadRecord()` 之前把值写进静态量。**这是第 6 节推测的关键前提。**

**结论（确认）**：`uploadRecord()` 是一层很薄的壳——刷目标缓存 + 起一个 `FutureTask`；真正的工作在 `getSportRecord()`（建包 + 签名）和 `getSaveSportRecord()`（`getFaceRecord()` + POST）里。引用：`BaseRunPImpl.java:2578-2586`、`:518-567`、`:550-556`、`:870-873`；`core/o000.java:175-227`。

---

## 2. `emitSenseData()`：它是不是 `save/record` 的前置？请求是什么？

这里有两个同名不同物的方法，必须分开：

### 2.1 `public final void emitSenseData()`（`BaseRunPImpl.java:1298-1300`）——这是 `gmttime`

```java
public final void emitSenseData() {
    kotlinx.coroutines.flow.OooOO0O.Oooo0OO(CommonApiManager.OooO00o.o000Oo0(new OooO00o()), ViewModelKt.getViewModelScope(this));
}
```

- `CommonApiManager.o000Oo0` = `getSystemTime`：`net/CommonApiManager.java:597-599`。
- 端点：`GET api/v3/getserver/gmttime`，`net/CommonServer.java:674`。
- 它由 `uploadScore()` 调用（`BaseRunPImpl.java:2588-2596`，`:2595`），而 `uploadScore()` 由 `saveSportRecord()` 调用（`BaseRunPImpl.java:2042-2062`，`:2052`）。
- 回调 `BaseRunPImpl.OooO00o`（`:293-320`）：
  - `onSuccess`：`TimeUnit.MILLISECONDS.toMinutes(|now - serverTime|) <= 5` → `uploadObs()`（`:302-305`），否则 `showHandleNetworkTime()`（`:307`）；**`l == null` 时什么都不做**（`:299-309`，链会停在上传弹窗）；
  - `onError` → `uploadFailed()`（`:312-315`）。
- **它不是 `save/record` 的"确认"接口**，是上传链的**第一步**（先校时再传 OBS）。
- 注意与 ViewModel 版共用的 `RunUploadHelper$OooO00o`（`mvi/sport/helper/RunUploadHelper.java:83-96`）的映射差异：那边 `null`/请求失败 → `onTimeOk`（照样上传），`≤5 min` → `onTimeError`（提示改时间），`>5 min` → `onError`（失败）。Presenter 版没有 `null` 分支，且 `onError` 直接 `uploadFailed()`。`docs/25-run-session-contract.md:382-391` 记录的语义与 ViewModel 版一致。

**结论（确认）**：`emitSenseData()`（public）= 时间校准 GET，是整条链的入口，不是 `save/record` 的确认步骤。

### 2.2 `private final void getEmitSenseData()`（`BaseRunPImpl.java:802-824`）——这是 GeeGuard 回执

```java
public final void getEmitSenseData() {
    DeepKnowUtils.OooO00o.OooO0OO(new Function2<String, Integer, kotlin.oo000o>(this) {
        ...
        public final void invoke(@Nullable String str, int i) {
            o00OoO0o.OooO0OO oooO0OO = o00OoO0o.OooO0OO.OooO00o;
            oooO0OO.OooOOO0(i);        // errorCode
            oooO0OO.OooOOO(str);       // geeToken
            this.this$0.setSessionIdPause(false);
        }
    });
}
```

- `core/DeepKnowUtils.java:52-55`：`OooO0OO(Function2)` → 协程 → `DeepKnowUtils$emitSenseData$2`。
- `core/DeepKnowUtils$emitSenseData$2.java:69-77`：`GeeGuard.submitReceipt(applicationContext, null, CallbackHandler)`。
- 结果码映射（`DeepKnowUtils$emitSenseData$2.java:35-54`）：
  - `200` → `geeGuardReceipt.respondedGeeToken`；
  - `-200` → `""`；
  - `-300 / -500 / -501` → `geeGuardReceipt.geeToken`；
  - 其他 → `""` + `-999`。
- **它没有应用自己定义的 HTTP 端点**。请求由 GeeTest SDK（`com.geetest.core.GeeGuard`）发出，是回执/态势提交，不是业务 API。`docs/20-android-layer-reverse.md:601-617` 已记：`com/geetest/core/GeeGuard` 的实现类**不在 dump 里**（`§7.2`，引用 21 实现 0），所以回执具体打到哪个域名、什么 body，仓库内**无法确认**。
- 它**是** `save/record` 的前置，但方式是"把 `geeToken`/`errorCode` 写进静态量 + 放开 `isSessionIdPause` 门"，不是"调用一个确认接口"。

### 2.3 第三条容易混淆的 GeeTest 调用：起跑前的 `deviceVerify`

- `POST https://partner.iydsj.com/api/v620/datacollection/geetest/deviceVerify`，body `{geeToken, interactive=5, errorCode, [rrid], [uuid]}`：`net/CommonApiManager.java:313-315` → `CommonApiManager$getKeepReceipt$1.java:52-64`。
- 调用点：定点/随机/顺序取点流程的取点成功回调（`RunEndStartViewModel.java:95-119`、`RunRandomStartViewModel.java:99`、`RunSequenceStartViewModel.java:281`、`ExerciseRunPImpl.java:419`）。
- 与上传无关，**不要**把它当成"OBS 之后的确认"。

**结论（确认）**：`getEmitSenseData()` 是 GeeGuard 回执（SDK 调用，非 HTTP 业务接口），写完静态量后放行轮询；`emitSenseData()` 是 `gmttime`。

---

## 3. `isSessionIdPause` 是什么、轮询间隔/上限、过不去会怎样

### 3.1 字段与写者

- 字段：`BaseRunPImpl.java:146` `private boolean isSessionIdPause;`
- 构造时置 `true`：`BaseRunPImpl.java:768`。
- getter：`BaseRunPImpl.java:1808-1811`；setter：`BaseRunPImpl.java:2095-2096`。
- 在 BaseRunPImpl 这条链上，**只有两个写者**：
  1. `getEmitSenseData()` 的 GeeGuard 回调：`BaseRunPImpl.java:822`；
  2. 轮询循环自己的兜底超时：`BaseRunPImpl.java:2504`（`countTime == 100` 时强制 `false`）。
  （全仓 grep `setSessionIdPause|isSessionIdPause` 确认，业务类之外无其他写入。）

### 3.2 轮询循环（jadx 字节码块，`BaseRunPImpl.java:2450-2519`）

反编译失败原因是 `JadxOverflowException`（`:2444-2449`），以下按标签还原：

```
L1a: if (!isSessionIdPause()) goto L6a
     log("日志", isSessionIdPause + " SessionId 没有回" + countTime)   // :2481-2485
     countTime.element += 1                                           // :2486-2490
     delay(200ms)                                                     // :2492-2493
L59: if (countTime.element == 100) { setSessionIdPause(false); goto L1a; }  // :2496-2505
L6a: log("日志", "SessionId 回来了" + countTime)                       // :2511-2515
     this$0.uploadRecord();                                           // :2517
```

- 间隔 200 ms，计数上限 100 → **最多约 20 秒**。
- 到期无条件 `setSessionIdPause(false)`，然后照常 `uploadRecord()`。
- 循环的启动点：OBS 成功回调 `BaseRunPImpl.uploadObs.1.invoke2`（`BaseRunPImpl.java:2544-2549`）：
  ```java
  this.this$0.getEmitSenseData();     // :2547
  ViewModelKt.getViewModelScope(...); // 启动 AnonymousClass1 循环  :2548
  ```

### 3.3 如果它一直不放开

- 20 秒后强制放开，上传继续；此时 `geeToken` 静态量仍是默认值 `""`、`errorCode` 仍是 `-999`（`o00OoO0o/OooO0OO.java:22-23`）。
- 也就是说这个门**不是硬失败**，只是"等 GeeGuard 回执最多 20 秒"。

### 3.4 同一模式的其他复制

- `BaseDueRunPImpl.java:2008`、`:2021`（到期跑）
- `mvi/run/mode/UploadRecordPImpl.java:688-711`（历史记录补传）
- `mvi/run/mode/RunHistoryDetailPImpl.java:3285-3308`（历史详情补传；注意其 `getEmitSenseData()` 走的是 `CommonApiManager.Oooo0o`，`:1382-1406`，同样是 GeeGuard 包装）

**结论（确认）**：`isSessionIdPause` = "GeeGuard 回执还没回来"的本地闸门；200 ms × 100 ≈ 20 s 后强制放行；不会因为回执失败而永久卡住。

---

## 4. 从"点结束"到 `save/record` 返回：请求顺序（Presenter 版，户外计分跑）

以下为 `BaseRunPImpl` + `CreditRunPIml` 这条链。行号均指 `analysis/jadx-business/sources/...`。

| # | 动作 | 端点 / 方法 | 关键参数 | 证据 |
| --- | --- | --- | --- | --- |
| 1 | 结束跑步，满足 `mTotalTime > 30` 才上传 | — | — | `mvi/sport/RunEndPImpl.java:92-113`，`:107 addEntity()`、`:109 saveSportRecord()` |
| 2 | `saveSportRecord()`：防重入、无网直接失败、`OooOo().Oooo00O()` 放行后进上传 | — | — | `BaseRunPImpl.java:2042-2062`，`:2052 uploadScore()` |
| 3 | `uploadScore()`：`mOnUpload=true`、弹窗 0、`emitSenseData()` | — | — | `BaseRunPImpl.java:2588-2596` |
| 4 | 校时 | `GET api/v3/getserver/gmttime` | 无 | `BaseRunPImpl.java:1298-1300`；`net/CommonApiManager.java:597-599`；`net/CommonServer.java:674` |
| 5 | 时间差 ≤5 min → `uploadObs()`；>5 min → 提示改时间；请求失败 → `uploadFailed()`；返回 null → 什么都不做 | — | 本地与服务器时间差的绝对分钟数 | `BaseRunPImpl.java:297-315` |
| 6 | 进入 OBS 上传管理器 | — | `yyyyMMddHH(startTime)` | `BaseRunPImpl.java:2415`；`core/rundata/RunDataUploadManger.java:386-392` |
| 7 | DAO 闸门：同 uuid/uid 且已上传 → 直接走成功回调，**不再 PUT** | — | `uuid`、`timestamp` | `RunDataUploadManger$uploadUUID$1.java:76-83` |
| 8 | 申请预签名 | `POST api/obs/temporary/url` | `bucketName="iydsj-hbase-hot"`、`objectKey="<type>/<yyyyMMddHH>/<uuid>.json"`、`method="Put"`、`contentType="text/plain"` | `manager/ObsClient$uploadStartTimeRunData$2.java:66-68`；`net/CommonServer.java:473`；`net/CommonApiManager.java:698-704` |
| 9 | PUT 对象 | `PUT https://iydsj-hbase-hot.obs.cn-east-3.myhuaweicloud.com/<objectKey>` | header 取自 `ObsTemporary.actualSignedRequestHeaders`，body `text/plain`，`followRedirects(false)`，仅 `isSuccessful()` 算成功 | `ObsClient$putObst$2.java:67-88`（`:73` 判成功）；`entity/rundata/ObsTemporary.java`（`actualSignedRequestHeaders` / `signedUrl`） |
| 10 | OBS 成功 → 标记 `upload_success=true` 回写 DAO → 进入 Presenter 成功回调 | — | — | `RunDataUploadManger$uploadUUID$1.java:101-106`；`RunDataUploadManger$uploadAliOSS$1.java:65-68`（历史补传路径） |
| 11 | 成功回调：**先** `getEmitSenseData()`（GeeGuard 回执），**再**启动轮询 | GeeTest SDK（无应用层 URL） | `GeeGuard.submitReceipt(ctx, null, handler)` | `BaseRunPImpl.java:2544-2549`；`core/DeepKnowUtils.java:52-55`；`DeepKnowUtils$emitSenseData$2.java:69-77` |
| 12 | 轮询 `isSessionIdPause`，200 ms × 100 | — | — | `BaseRunPImpl.java:2450-2517` |
| 13 | `uploadRecord()`：刷目标缓存 + 起 `OooOO0O` 任务 | — | — | `BaseRunPImpl.java:2578-2586`、`:518-567` |
| 14 | 建包 + 签名（**此时**读 `geeToken`/`errorCode`） | — | `HttpUtil.signRunRecord(entity, false)` | `CreditRunPIml.java:511-557`（尤其 `:515`、`:549-554`、`:556`；`setGeeToken` 在 `BaseRunPImpl.java:1469-1470`）；`core/HttpUtil.java:204` |
| 15 | `getSaveSportRecord(body)`：**并行**发两条 | ① `POST https://datapoint.gxapp.iydsj.com/api/v70240/run/pv`（人脸/跑步 PV）<br>② `POST api/v70260/runnings/save/record`（sportType==5 时 `api/v68/indoor/save/record`） | ① `{unid, uuid, runRecordDetails}`<br>② 签名后的 `UploadFormatEntity` JSON | `BaseRunPImpl.java:870-873`；`getFaceRecord()` `:827-829` → `BaseRunPImpl$C06971` `:679-739`；`net/CommonApiManager.java:405-407`；`net/CommonApiManager$getRunPv$1.java:43`；`net/CommonServer.java:598-604` |
| 16a | `save/record` 成功（`bean != null`）→ 记 rrid、更新 DAO、刷目标、删蓝牙消息、`uploadSuccess(bean)` | — | — | `BaseRunPImpl.java:328-356` |
| 16b | 成功但 `bean == null` → 只 `dismissUploadDialog()`，**不**删本地记录、不调 `uploadSuccess`（即"已上传/重复"时本地行留在 DAO，`onFinished` 后 `mOnUpload=false`） | — | — | `BaseRunPImpl.java:335-337`（无条件关弹窗）、`:338-356`（仅 `bean != null` 才收尾） |
| 16c | 失败 `error == 10304` → 当成功 | — | — | `BaseRunPImpl.java:367-371` |
| 16d | 失败 message **精确等于** `验证签名失败` → `signRunRecord2()` 后 `POST api/runnings/upload/originalSign` | `{uuid, originalSign}` | `BaseRunPImpl.java:375-382`；`net/CommonServer.java:720-722` |
| 16e | 其他失败 → `showUploadDialog(mUploadCount > 1 ? 2 : 1)`，记录留 DAO | — | — | `BaseRunPImpl.java:372-374` |
| 16f | `onFinished` → `mOnUpload = false` | — | — | `BaseRunPImpl.java:385-391` |
| — | OBS 失败支路（对照） | `POST api/v1/obs/error` | `errorMessage, errorCode, startTime, runDataEntity` | `BaseRunPImpl.java:2550-2568`（`getUploadObsError` 调用）、`:875-877`；`net/CommonServer.java:716-718` |

### 4.1 与 ViewModel 新版链路的顺序差异（重要）

- `CreditRunViewModel`：`startUpload()`（`:1189-1242`）→ `gmttime` → `uploadToObs()`（`:1320`）→ OBS 成功 → `uploadRecord(entity)`（`:1251-1253`，走 `RunUploadHelper.OooO0o0`，`:497`）。**没有任何 GeeGuard 调用**（`:136` 附近只有 `Oooo0o(` 的日期/存储调用；全文件无 `Oooo0o` 回执）。
- `OutdoorRunViewModel`：`startUpload()` → `gmttime` → `requestEmitSenseDataThenUpload()`（`:1419-1436`，即 GeeGuard）→ `uploadToObs()`（`:1846`）→ `uploadRecord()`（`:1622`）。**GeeGuard 在 OBS 之前**，与 Presenter 版的"OBS 之后"相反。
- 结论：官方客户端三条链路对 GeeGuard 的位置并不统一；"OBS 后再等 SessionId"只属于 **Presenter 版**（`BaseRunPImpl` / `BaseDueRunPImpl` / 历史补传 `UploadRecordPImpl`、`RunHistoryDetailPImpl`）。

---

## 5. 仓库里有没有官方客户端的请求/响应样本？

**没有。明确结论：仓库内不存在任何真实的 `save/record` 请求体、OBS PUT 请求体、或 `getserver/gmttime` 请求样本。**

已逐项检查：

| 位置 | 内容 | 是否含请求体 |
| --- | --- | --- |
| `analysis/device-logs/20261101/diagnostics-20261101-200024.txt` | 只有 `WireLog` 的**响应侧**摘要：`:68` gmttime ← 200 len=51；`:74` `api/obs/temporary/url ← 200 len=475`；`:80` `api/v70260/runnings/save/record ← 200 len=71 error=-10000 message=成绩上传失败，服务器开小差…`；重试轮次 `:94/:98/:106`、`:176/:182/:188`、`:202/:206/:214` | **否**。没有 body、没有 header、没有 OBS PUT 的 URL/状态 |
| `analysis/api/probe-out/20261030-055732/` | 7 个 `.http.txt`：`get_one_record`、`getPersonalSemesterInfo`、`home/page`、环境探测 | 只有 `get_one_record` 一条真实请求体 `{"rrid":1348067741}`（`01-p5-one-record-rrid1.http.txt`），**不是** `save/record` |
| `analysis/api/live-probe-results.json`、`endpoint-catalog.json`、`endpoint-relations.json` | 端点目录/探测结果 | 无 `save/record` 请求样本 |
| `analysis/network/`、`analysis/dynamic/` | **空目录** | — |
| 全仓 `*.har` / `*.pcap` / `*.pcapng` | `find` 结果为空 | — |
| `docs/25-run-session-contract.md:360-380`、`:393-409` | 上传顺序图 | 是**反编译推导的示意图**，不是抓包样本 |
| `docs/24-api-reference.md:1100-1200` | `save/record` 字段表 | 字段表，不是样本 |

唯一"接近真实"的一条：`01-p5-one-record-rrid1.http.txt` 的**响应**里有 `"jsonFromObs": 1`（同一行 `"allLocJson": null`、`"fivePointJson": ""`），说明服务器在读取记录时会去 OBS 取对象。这条是**读取侧**响应，不能证明 `save/record` 写入时的时序约束。

---

## 6. 官方客户端在 OBS PUT 与 `save/record` 之间，到底有没有"上传完成确认"接口？

### 6.1 直接结论

**没有。** 在 OBS PUT 成功与 `POST api/v70260/runnings/save/record` 之间，Presenter 版只做两件事：

1. `getEmitSenseData()` —— GeeGuard 回执（SDK 调用，不是应用定义的 HTTP 接口），结果写入 `o00OoO0o.OooO0OO` 静态量（`BaseRunPImpl.java:802-824`、`DeepKnowUtils.java:52-55`、`DeepKnowUtils$emitSenseData$2.java:35-77`）；
2. 等 `isSessionIdPause` 变 `false`，最长 200 ms × 100 ≈ 20 s（`BaseRunPImpl.java:2450-2517`）。

OBS 成功回调的完整内容就是这两步，没有第三个调用：`BaseRunPImpl.java:2544-2549`。`CommonServer` 里也不存在任何"确认/PUT 完成/session 校验"的注解：`@POST` 列表见 `net/CommonServer.java` 全文，上传相关只有 `:473 api/obs/temporary/url`、`:598 api/v68/indoor/save/record`、`:602 api/v70260/runnings/save/record`、`:716 api/v1/obs/error`、`:720 api/runnings/upload/originalSign`。

### 6.2 那我们是不是漏了一步？

**不是漏了一个"确认 API"，而是漏了 GeeGuard 回执本身，以及它产出的两个签名入参。**

- `UploadSignEntity` 会把 `geeToken`、`errorCode` 纳入签名域：`analysis/jadx-entity/sources/.../UploadSignEntity.java:76-108`（`:97-98`）。
- 我们的客户端把这两个字段写死：`client/app/src/main/java/com/campusrun/client/data/run/upload/RunReportBuilder.kt:530`（`"errorCode" to ERROR_CODE_UNCHECKED.toString()`）、`:532`（`"geeToken" to ""`，紧凑内联 JSON）、`:639`、`:644`（`addProperty` 版）；常量定义在 `:128`（`ERROR_CODE_UNCHECKED = -999`）。
- 官方默认值恰好也是 `""` / `-999`（`o00OoO0o/OooO0OO.java:22-23`），所以**只要 GeeGuard 超时**，官方发出去的也是 `""` / `-999`。`-10000` 的第一现场（`diagnostics-20261101-200024.txt:80`）里，我们的包正好就是这个组合。
- 仓库内没有任何抓包能证明服务器会因为 `geeToken=""` 返回 `-10000`。

**推测（强度：中）**：`geeToken=""` + `errorCode=-999` 是服务器 `-10000` 的候选原因之一。依据：① 两字段参与签名（`UploadSignEntity.java:76-108`）；② 官方唯一会在上传时更新它们的路径就是 GeeGuard 回执（`BaseRunPImpl.java:802-824`）；③ 我们完全没有任何回执/GeeGuard 调用（`grep -rn 'GeeGuard\|submitReceipt' client/app/src/main/java` 零命中；`geeToken` 只命中实体字段 `data/model/entity/Entities.kt:233` 与上面两处写死的 `""`；客户端里的其它 GeeTest 代码全在登录流程 `data/auth/*`、`ui/auth/*`，与上传无关）。反证：官方自身在 GeeGuard 超时/其他错误码时也发 `""`/`-999`，且返回 `-10000` 的那次请求我们无法看到请求体，无法排除字段问题。**要用真实 >30 s/≥100 m 的一次跑验证**，而不是继续用弱包。

### 6.3 另一个可能更关键的差异：时间顺序（推测，强度：中）

- 官方 Presenter 版在 PUT 成功后会**先等 GeeGuard 回执（最多 20 s）**再 `save/record`（`BaseRunPImpl.java:2544-2549`、`:2450-2517`）。
- 我们：PUT 成功 → 立即 `saveRecord`（`client/.../upload/RunUploadRepository.kt:53-64`，`gateway.saveRecord(report.bodyJson)` 在 `:64`）；轮询与 GeeGuard 都不存在。
- 弱-中强度依据：最终一致性的服务端语义没有直接证据；但 `01-p5-one-record-rrid1.http.txt` 的 `jsonFromObs: 1` 表明服务器会从 OBS 读对象，PUT 与 save 之间若存在"对象可见性/落库"竞态，官方那 20 s（通常只有几十到几百毫秒，回执很快）就是保险丝。**不能据此断言 `-10000` 的根因**，只能说我们的时序与官方不一致。

### 6.4 顺带确认的两个事实

1. `-10000` 不是"上传未确认"的专用错误码，是服务器兜底话术："成绩上传失败，服务器开小差，成绩已保存至本地，请稍后继续上传"（`diagnostics-20261101-200024.txt:80`；`analysis/findings/2026-11-01-save-record-10000.md`）。
2. 那次失败包（289 m / 27 s / 过点 0/5）官方客户端**根本不会上传**：
   - `OutdoorRunViewModel.finishRun` 的门限是 `mTotalTime <= 30 || mTotalDis < 100.0`（`OutdoorRunViewModel.java:1880`，`isSportComplete()` 同式见 `:1928-1930`）；
   - `CreditRunViewModel.finishRun` 只卡时间 `mTotalTime <= 30`（`CreditRunViewModel.java:1368`），距离门限在提示文案分支 `:1072`；
   - Presenter 版只卡时间 `mTotalTime > 30`（`RunEndPImpl.java:93`）。
   我们的客户端现在也拒绝它：`RunSessionController.kt:187`、`RunUploadQueue.kt:184`、`RunCompletion.kt:64`。因此 `-10000` 不能再用这个包复现——**必须用合规包（>30 s 且 ≥100 m）实测**，才能判断 `geeToken`/时序是否真的是根因。

---

## 7. 一页结论

1. **OBS PUT 之后没有"上传完成确认"接口。** 官方只做 GeeGuard 回执 + 最多 20 s 的 `isSessionIdPause` 等待，然后 `save/record`。证据：`BaseRunPImpl.java:2544-2549`、`:2450-2517`、`:802-824`；`net/CommonServer.java:473-604`。
2. **`uploadRecord()` 本身不等待、不重试。** 全部工作在 `getSportRecord()`（建包/签名，`CreditRunPIml.java:511-557`）和 `getSaveSportRecord()`（`getFaceRecord()` + POST，`BaseRunPImpl.java:870-873`）。失败分支靠 `mUploadCount` 调弹窗，`10304`/`验证签名失败` 特判（`BaseRunPImpl.java:367-382`）。
3. **仓库内没有任何真实上传抓包。** 唯一实测证据是 2026-11-01 设备日志的响应摘要（`diagnostics-20261101-200024.txt:68/74/80/94/98/106/176/182/188/202/206/214`），无请求体；`analysis/network`、`analysis/dynamic` 为空，无 HAR/PCAP。
4. **我们的差异有两处，且都可改**：① 从未调用 GeeGuard，`geeToken` 恒 `""`、`errorCode` 恒 `-999`（`RunReportBuilder.kt:530/532/639/644`，常量见 `:128`）；② PUT 成功后立刻 `save/record`，没有官方那 20 s 门（`RunUploadRepository.kt:64`）。两处与 `-10000` 的因果关系是**推测（中）**，需用合规包实测。

---

## 8. 附：本次未回答/无法回答的点

- GeeGuard 回执打到哪个域名、body 是什么：实现类 `com.geetest.core.GeeGuard` 不在 dump（`docs/20-android-layer-reverse.md:601-617`、`§7.2`），**未找到**。
- 服务器在 `save/record` 内部是否校验 `geeToken`、校验强度如何：无服务端代码、无请求样本，**未找到**。
- `mvi/sport/BaseRunPImpl` 的 smali：`analysis/apktool/` 下 30 个文件里没有，**未找到**（业务类只有 jadx 产物）。
