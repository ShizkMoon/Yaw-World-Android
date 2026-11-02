# 剩余「未证实偏差」只读收口（R2，2026-11-02）

只读核查。**本轮没有改 `client/`、没有跑 Gradle、没有碰 `analysis/device-logs/`、没有
`git add/commit/push`。** 唯一写入是本文件。

承接 `2026-11-02-upload-body-parity.md`（45 键对账已完成，不重开）。那一版留下的 6 个
「口径已知但证据不完整」的点在这里逐个收口。

**路径缩写**（与上一版一致）：

- `B/` = `analysis/jadx-business/sources/com/zjwh/android_wh_physicalfitness/`
- `E/` = `analysis/jadx-entity/sources/com/zjwh/android_wh_physicalfitness/`
- `C/` = `client/app/src/main/java/com/campusrun/client/`

**证据强度**：`confirmed` = 反编译体直接可读的事实；`derived` = 由已读代码按 Java/Kotlin
语义推得、无运行/抓包佐证；`unverified` = 本轮拿不到，写清缺什么。

**复现**：下文每个 `B/…:N` / `E/…:N` 都随附实际执行过的 `sed -n '<N>p'` 与输出首行
（多地引用的函数用 `sed -n 'a,bp'` 贴整段）。复跑时把 `B/`、`E/` 展开成上面的绝对前缀。

**行号漂移**：`RunReportBuilder.kt` 本轮实测 **1245 行**，`"unauthorized"` 在
`:943`（signFields）与 `:1230`（bodyOf），`"state"` 在 `:843` / `:900`。上一版引用的
`:939` 已漂移，本文全部按新行号。

---

## §0 结论表

| # | 问题 | 结论 | 证据强度 |
| --- | --- | --- | --- |
| Q1 | `unauthorized` 真实取值；`OooO00o(Context,List)` 是「全有」还是「任一」；官方有没有靠它跳过上传/弹窗 | **「全有」**：`XxPermissionHelper.OooO00o` 在过滤后为空时返回 `true`（vacuous），非空时转给 `OooOO0.OooO`，后者要求**每一个**都 granted（任一缺失即 `false`，空列表返回 `false`）。`OooOo0o()` = `{ACTIVITY_RECOGNITION, MANAGE_EXTERNAL_STORAGE}`，不为空，所以走的是「全有」分支。**指定设备（有 ACTIVITY_RECOGNITION、无 MANAGE_EXTERNAL_STORAGE）上 `unauthorized = 1`**。官方全库**没有任何一处**把它当分支条件，只写 DB、只进正文。客户端写 0 是偏差 | confirmed（语义）/ derived（设备取值） |
| Q2 | `speedPerTenSec`/`stepsPerTenSec` 会不会非空；跑完直传走哪条 | 实时路径恒为 `EmptyList.INSTANCE`；**只有历史详情重传**把本地 `speed_record` 读成非空 `speedPerTenSec`，`stepsPerTenSec` 连那里也空。跑完直传走的是 **`RunUploadHelper.OooO0o0`**，不是 `UploadRecordPImpl`。`OooOOO:666-667` 是 DB 写入方（`steps_record`/`speed_record`） | confirmed |
| Q3 | 打包时 `faceCheck` 等于什么 | `checkStatus` 原始字段默认 0；`BaseRunPImpl` 在「无人脸校验配置」分支显式置 0，`CreditRunPIml` 只在配置命中时写 1/2。我们写 0 在 `runFaceCheckConfigDTO == null` 时一致 | confirmed（写点）/ derived（配置缺失时取值） |
| Q4 | 45 键实体本身就是正文吗；加密/日志/序列化 | 正文 = `Gson.toJson(UploadFormatEntity)`（47 字段、无注解、`new Gson()` 不序列化 null → 45 键）；签名用的是另一个 31 字段 `UploadSignEntity`，不是正文；正文在 `BaseRunPImpl:554` 明文进 log。**新发现**：`save/record` 用的 `CommonServer` 客户端**装载了** `CommonEncryptionInterceptor`（策略硬编码 true），body 非 NORMAL_URL 即被换；但它又**不装** `headerSign` 拦截器，与抓包里带 headerSign 不符 → 要么客户端在别处补、要么 45 键层不是实际线上格式。两条都待证 | confirmed（结构与日志）/ unverified（线上信封、headerSign 来源） |
| Q5 | 行内 `state` 常量与官方实写值 | 链：`o0O00o0/OooO00o`（广播）→ `oo00oO/OooO0O0`（亮屏 1 / 息屏 2 / 解锁 3）→ `OooOOO0.OooO0Oo(int)` → `Utils.Oooo0oo` → `MyLocation` 九参构造。`state` 链上首值 **1**（不是 `MyLocation` 无参构造的 0），全程亮屏跑完官方写 **1**，客户端写 1 与之一致；**但 `C/…RunReportBuilder.kt:838-843` 的注释出处是错的** | confirmed（链）/ derived（实写值 1） |
| Q6 | GeeGuard 未初始化时官方还传不传 | `isSessionIdPause` **只在成功分支写 `false`**，不是「禁止上传」；`getEmitSenseData()` 回调一到就置 false，10 s 轮询到 `r5==100` 也会强置 false，然后 `uploadRecord()`。两条路都上传。`eeToken="", errorCode=-999` 就是官方静态初值 | confirmed |

---

## §1 Q1 — `unauthorized` 的真实取值

### 1.1 `OooO00o(Context,List)` 是「全有」

```bash
$ sed -n '217,222p' B/othe/XxPermissionHelper.java
    public static final boolean OooO00o(Context context, List names) {
        o00Ooo.OooO0oO(context, "context");
        o00Ooo.OooO0oO(names, "names");
        List listOooOO0 = OooOO0(names);
        return listOooOO0.isEmpty() || OooOO0.OooO(context, listOooOO0);
    }
```

读法：**空列表（过滤后）→ `true`**（vacuous）；非空 → 交给 `OooOO0.OooO`，后者是「全部
granted」：

```bash
$ sed -n '123,134p' /tmp/r2-jadx/out3/sources/o00O0OO0/OooO00o.java
    public static boolean OooO0oO(Context context, List list) {
        if (list.isEmpty()) { return false; }
        Iterator it = list.iterator();
        while (it.hasNext()) {
            if (!((IPermission) it.next()).OooOO0(context)) { return false; }
        }
        return true;
    }
```

> ⚠ 这两级调用链在仓库内的可复现性有限：`o00O0OO0/OooO00o` 与 `oOO00O/OooOO0`（hjq 权限库）
> 在任何 dump dex 的 `class_defs` 里都不存在（幻影类），上面这段来自
> `analysis/extracts/memdex5/memdex5/carve_780088252a90_038.dex` 的 Frida 内存雕刻，
> JADX 输出在 `/tmp/r2-jadx/out3`（**临时目录，不入库**）。仓库内 `B/othe/XxPermissionHelper.java:221`
> 只能证明调用的是 `OooOO0.OooO`。语义在仓库内 **derived**，在 carve 上 **confirmed**（见 §7-5）。

### 1.2 `OooOo0o()` 返回什么

```bash
$ sed -n '46,48p' B/core/sport/OooOo.java
    public static String[] OooOo0o() {
        return (String[]) XxPermissionHelper.OooO0oO(false).toArray(new String[0]);
    }
$ sed -n '269,275p' B/othe/XxPermissionHelper.java
    public static final ArrayList OooO0oO(boolean z) {
        ArrayList arrayListOooO0oO = o00Oo0.OooO0oO("android.permission.ACTIVITY_RECOGNITION", "android.permission.MANAGE_EXTERNAL_STORAGE");
        if (z) {
            arrayListOooO0oO.add("android.permission.CAMERA");
        }
        return arrayListOooO0oO;
    }
```

`sed -n '47p'` → `        return (String[]) XxPermissionHelper.OooO0oO(false).toArray(new String[0]);`
列表 = `{ACTIVITY_RECOGNITION, MANAGE_EXTERNAL_STORAGE}`（`z=false`，不加 CAMERA）。
`OooOO0(names)` 还会按 `isUnusedBodyPermission` 过滤，但不动这两个。→ **confirmed**。

### 1.3 指定设备上 `unauthorized = 1`

```bash
$ sed -n '448p' B/core/sport/OooOo.java
            this.OooO00o.setUnauthorized(((XxPermissionHelper.OooO00o(MyApplication.OooOOo(), Arrays.asList(OooOo0o())) && XxPermissionHelper.OooO0O0(MyApplication.OooOOo(), "android.permission.ACCESS_BACKGROUND_LOCATION")) ? 1 : i8) ^ 1);
```

`i8 = 0`（同 `:360-361` 的初始化块）。代入：

| 情况 | `OooO00o` | `&& 后台定位` | `? 1 : 0` | `^ 1` |
| --- | --- | --- | --- | --- |
| 有 ACTIVITY_RECOGNITION，无 MANAGE_EXTERNAL_STORAGE | false | — | 0 | **1** |
| 两个都有 + 有后台定位 | true | true | 1 | 0 |
| 两个都有 + 无后台定位 | true | false | 0 | 1 |

即 `unauthorized` 语义是「**缺权限**」，1 = 缺。指定设备 **derived = 1**。

### 1.4 官方有没有靠它跳过上传/弹窗

```bash
$ grep -rn "getUnauthorized()\|OooOooo()" --include=*.java B/
com/…/mvi/sport/RunFreePImpl.java:350:        uploadEntity.setUnauthorized(…OooOo.OooO().OooOooo());
com/…/mvi/sport/CreditRunPIml.java:552:        uploadEntity.setUnauthorized(…OooOo.OooO().OooOooo());
com/…/mvi/sport/helper/RunUploadHelper.java:284:            uploadFormatEntity.setUnauthorized(OooOo.OooO().OooOooo());
com/…/mvi/run/mode/RunHistoryPImpl.java:1006:       uploadFormatEntity.setUnauthorized(sportRecord.getUnauthorized());
com/…/mvi/run/mode/RunHistoryPImpl.java:1331: …同样…
com/…/mvi/run/mode/RunHistoryPImpl.java:1688: …同样…
com/…/core/sport/OooOo.java:320/322:                    public int OooOooo() { … getUnauthorized(); }
```

其余命中（`plugin/OooOo00.java`、`PunchDialog.java`、`BluetoothService.java`）是**同名不同类**
的方法，与 `unauthorized` 无关。→ 全部命中里**没有一处**把 `unauthorized` 当 `if` 条件；
它只写 DB、只进正文。→ **confirmed**。

`OooOooo()` 自身：

```bash
$ sed -n '320,326p' B/core/sport/OooOo.java
    public int OooOooo() {
        if (OooOOo() != null) {
            return OooOOo().getUnauthorized();
        }
        Utils.OooooO0("跑步记录为空 unauthorized");
        return 0;
    }
```

记录为空兜底 0。

### 1.5 客户端

```bash
$ sed -n '943p' C/data/run/upload/RunReportBuilder.kt
        "unauthorized" to "0",
$ sed -n '1230p' C/data/run/upload/RunReportBuilder.kt
        addProperty("unauthorized", 0)
```

签名层与正文层都写 0。指定设备上官方写 1 → **偏差**（服务端是否校验见 §7-6）。

---

## §2 Q2 — `speedPerTenSec` / `stepsPerTenSec` 会不会非空

### 2.1 实时路径恒空

```bash
$ sed -n '1484,1485p' B/mvi/sport/BaseRunPImpl.java
                uploadFormatEntity.setStepsPerTenSec(kotlin.collections.o00Oo0.OooOO0O());
                uploadFormatEntity.setSpeedPerTenSec(kotlin.collections.o00Oo0.OooOO0O());
$ sed -n '49,51p' /home/shizuku/Repo/sports-world-campus-analysis/analysis/jadx-business/sources/kotlin/collections/o00Oo0.java
    public static final List OooOO0O() {
        return EmptyList.INSTANCE;
    }
```

同款 `EmptyList.INSTANCE` 还出现在 `B/mvi/run/mode/RunHistoryPImpl.java:693`、`:705`，
以及 `RunHistoryDetailPImpl` 的 `stepsPerTenSec`（下）。→ **confirmed**。

### 2.2 唯一会非空的地方：历史详情

```bash
$ sed -n '636,639p' B/mvi/run/mode/RunHistoryDetailPImpl.java
            uploadFormatEntity.setStepsPerTenSec(o00Oo0.OooOO0O());
            uploadFormatEntity.setTotalSteps(RunHistoryDetailPImpl.this.mTotalSteps);
            uploadFormatEntity.setAvgStepFreq(RunHistoryDetailPImpl.this.mAvgStepFreq);
            uploadFormatEntity.setSpeedPerTenSec(RunHistoryDetailPImpl.this.mSpeedPerTenSecList);
```

`mSpeedPerTenSecList` 来自本地表：

```bash
$ sed -n '1784p' B/mvi/run/mode/RunHistoryDetailPImpl.java
        this.mSpeedPerTenSecList = sportRecord.getSpeeds(this.timestamp);
$ sed -n '199,201p' E/entity/database/SportRecord.java
    public List getSpeeds(long j) {
        return selector(SpeedPerTenSec.class).where("flag", "=", Long.valueOf(this.timestamp)).orderBy("id").all();
    }
```

即 `speedPerTenSec` 非空、`stepsPerTenSec` 仍空。注意这是**历史详情**的构建，与实际是否发出
还要看 `:689` 的 `HttpUtil.signRunRecord(...)`（同函数内，见 §2.4）。

### 2.3 跑完直传走哪条

```bash
$ sed -n '1130p' B/mvi/sport/outdoor/OutdoorRunViewModel.java
            Pair pairOooO0O0 = OutdoorRunViewModel.this.uploadHelper.OooO0O0(OutdoorRunViewModel.this.getApplication(), 6, OutdoorRunViewModel.this.mTotalTime, OutdoorRunViewModel.this.mTotalDis);
$ sed -n '497,506p' B/mvi/sport/helper/RunUploadHelper.java
    public final void OooO0o0(UploadFormatEntity entity, Function1 onSuccess, Function0 onDuplicate, Function0 onError) {
        …
        String strSignRunRecord = HttpUtil.signRunRecord(entity, false);
        …
        OooOO0O.Oooo0OO(CommonApiManager.OooO00o.o0000Oo0(companion.create(strSignRunRecord, MediaType.Companion.get("application/json;charset=utf-8")), new OooO0O0(onSuccess, entity, onDuplicate, onError)), this.OooO00o);
    }
```

`uploadHelper.OooO0o0(...)` 才是发请求的那一步。`CreditRunViewModel:1251` 与
`OutdoorRunViewModel:1622` 的 `uploadRecord(entity)` 最终也都调 `uploadHelper.OooO0o0`。

**`UploadRecordPImpl` 的调用方**：

```bash
$ grep -rn "uploadRecord(" --include=*.java B/ | grep -v "public void uploadRecord"
…/mvi/run/RunHistoryActivity.java:163/170 …
…/mvi/run/RunHistoryFragment.java:131 …
…/mvi/run/RunHistoryFragment$initRecyclerView$1$1$uploadRecord$1.java:68/96/132 …
…/mvi/run/RunHistoryDetailActivity.java:830/1033/1052/1070 …
…/mvi/indoor/ExerciseRecordActivity.java:144/185 …（室内，走 `api/v68/indoor/save/record`）
```

**全部是历史/室内重传 UI**，跑完直传不经过它。→ **confirmed**。

（`BaseRunPImpl:2517`、`BaseDueRunPImpl:2021` 的 `r8.uploadRecord()` 是**同名无参**方法，
不是 `UploadRecordPImpl`；它们最后也汇到 §6 的 `uploadRecord()` → `OooOO0O` 请求体。）

### 2.4 `OooOOO:666-667` 的来源

```bash
$ sed -n '666,667p' B/core/sport/OooOOO.java
        StepsPerTenSec stepsPerTenSec = new StepsPerTenSec(i, this.OoooOO0, jCurrentTimeMillis, jOooOoo0, this.OoooO00, this.OoooO0, this.OoooO0O, iOooO0o0, this.Oooo0O0);
        SpeedPerTenSec speedPerTenSec = new SpeedPerTenSec(d, this.OoooOO0, jCurrentTimeMillis, jOooOoo0, iOooO0o0, this.Oooo0O0);
```

外层 `:659-683 Ooooo00()` 用 `saveBindingId()` 落表，`@Table` 名分别是
`steps_record` / `speed_record`（`E/entity/database/StepsPerTenSec.java`、`SpeedPerTenSec.java`）。
`flag` 是当前记录的时间戳，与 `SportRecord.getSpeeds` 的过滤键同一套。

### 2.5 结论

实时路径两字段 `[]`，客户端做 `[]` **一致**。历史详情重传 `speedPerTenSec` 非空，我们不做
历史重传、无偏差。官方历史详情是否**真的**发出非空 `speedPerTenSec`，本轮无抓包 → 实际频次
**unverified**（§7-4）。

---

## §3 Q3 — 打包时 `faceCheck`

### 3.1 字段与写点

```bash
$ sed -n '113p;120p;146p' B/mvi/sport/BaseRunPImpl.java
    public int checkStatus;
    public boolean faceCheckState;
    private boolean isSessionIdPause;
$ grep -n "this.checkStatus = " B/mvi/sport/BaseRunPImpl.java
1265:                        this.checkStatus = 0;
1553:                        this.checkStatus = 0;
1701:        this.checkStatus = 0;
```

```bash
$ sed -n '1550,1555p' B/mvi/sport/BaseRunPImpl.java
                if (zOooO0o) {
                    kotlinx.coroutines.OooOO0.OooO0Oo(…, new BaseRunPImpl$uploadEntity$2(sportRecordOooOOoo, runFaceCheckConfigDTO, this, null), 2, (Object) null);
                } else {
                    this.checkStatus = 0;
                }
                com.zjwh.android_wh_physicalfitness.core.sport.OooOo.OooO().Oooo0OO(this.checkStatus);
```

即**无配置分支硬置 0**，再同步进 `OooOo` 单例；`zOooO0o` 为真时改由 `uploadEntity$2` 协程决定
（内部就是 `faceCheckConfig != null` 那套 1/2 推导）。

另有注释提到 `:657 checkStatus = faceCheckState ? 1 : 2`、`:765 faceCheckState = true`、
`:768 isSessionIdPause = true`，以及 `:2072-2074 setFaceState(...)` 回写 DB 的 `faceState`，
都不覆盖上面三个 0 写点。

### 3.2 `CreditRunPIml` 的 `checkStatus`

```bash
$ sed -n '474,484p' B/mvi/sport/CreditRunPIml.java
    public void addRunFaceCheckData(@Nullable String imageUrl, boolean checkStatus, int failureReason, boolean serverCheckStatus, boolean isAlipayFaceVerify, @Nullable String alipayUuid) {
        kotlinx.coroutines.OooOO0.OooO0Oo(…);
        if (this.checkStatus == 1) {
            if (checkStatus && this.faceCheckState) {
                this.checkStatus = 1;
            } else {
                this.checkStatus = 2;
            }
            com.zjwh.android_wh_physicalfitness.core.sport.OooOo.OooO().Oooo0OO(this.checkStatus);
        }
    }
$ sed -n '730p' B/mvi/sport/CreditRunPIml.java
                this.checkStatus = z2 ? 1 : 2;
```

`CreditRunPIml` 没有显式初始化 `checkStatus` → Java 默认 **0**；`:474` 有 `== 1` 守卫，
`:730` 只在 `runFaceCheckConfigDTO.OooO0o() && z` 时进入。**没有配置时它一直是 0。**

### 3.3 打包点

```bash
$ sed -n '552,556p' B/mvi/sport/CreditRunPIml.java
        uploadEntity.setUnauthorized(com.zjwh.android_wh_physicalfitness.core.sport.OooOo.OooO().OooOooo());
        uploadEntity.setThemeId(com.zjwh.android_wh_physicalfitness.core.sport.OooOo.OooO().OooOoOO());
        uploadEntity.setFaceCheck(this.checkStatus);
        o00o0000.OooOO0.OooO0O0("日志", "计分跑---上传的数据---CreditRunPImpl " + analysisList);
        return HttpUtil.signRunRecord(uploadEntity, false);
```

即 `faceCheck = this.checkStatus`，无配置时 = **0**。→ **confirmed**。

### 3.4 重传路径

`RunHistoryPImpl:1018-1025` 从 DB `faceCheck` 按「配置 + `checkStatus`」重推 `0/2/1`；
`RunHistoryDetailPImpl:675` 直接透传 `bean.getFaceCheck()`。两条都**不造新值**，源头仍是
上面几个 0 写点。

### 3.5 结论

我们写 0：`runFaceCheckConfigDTO == null` 时与官方一致（`analysis/api` 里
`runFaceCheckConfigDTO` 19 处命中全 `null`）。若服务端下发过非空配置，官方会写 1/2、我们
仍 0，那才是偏差。本轮无配置非空样本 → §7-7。

---

## §4 Q4 — 45 键实体本身就是正文吗

### 4.1 实体

```bash
$ grep -c '^    private ' E/entity/UploadFormatEntity.java
47
$ sed -n '14p;60p' E/entity/UploadFormatEntity.java
    private String address;
    private long validTime;
```

47 个 `private` 字段，`:14` 起 `address`、`:60` 止 `validTime`，**无 `@SerializedName` /
`transient` / `@Expose`**。

### 4.2 序列化器

```bash
$ sed -n '10,20p' B/core/o0O0O00.java
public abstract class o0O0O00 {
    public static Gson OooO00o = new Gson();
    public static Gson OooO0O0;

    public static String OooO00o(Object obj) {
        Gson gson = OooO00o;
        return gson != null ? gson.toJson(obj) : "";
    }
    …
```

`new Gson()` 默认 `serializeNulls = false` → null 字段被省略 → 47 − 2 = **45 键**。
→ 45 键就是正文本身，**confirmed**（结构层）。

### 4.3 签名对象不是正文

```bash
$ sed -n '204,218p' B/core/HttpUtil.java
    public static String signRunRecord(UploadFormatEntity uploadFormatEntity, boolean z) {
        try {
            Map mapOooO00o = new UploadSignEntity(uploadFormatEntity).OooO00o();
            if (z) {
                mapOooO00o.put("roomId", Integer.valueOf(uploadFormatEntity.getRoomId()));
            }
            uploadFormatEntity.setOriginalSign(o00O00O.OooO0Oo(mapOooO00o));
            uploadFormatEntity.setSignature(o00O00O.OooO0oO(mapOooO00o));
            mapOooO00o.clear();
            return o0O0O00.OooO00o(uploadFormatEntity);
        } catch (Exception e) {
            e.printStackTrace();
            return "";
        }
    }
$ sed -n '45,72p' E/entity/UploadSignEntity.java
    public Map OooO00o() {
        …Field[] declaredFields…
        ArrayMap … String.valueOf(obj) …
    }
```

`signRunRecord` **返回 `uploadFormatEntity` 的 JSON**；`UploadSignEntity` 只用来算
`originalSign`/`signature`（31 字段 map，全 `String.valueOf`，null 变成字符串 `"null"`）。→ **confirmed**。

### 4.4 正文进日志是明文

```bash
$ sed -n '552,556p' B/mvi/sport/BaseRunPImpl.java
        public void OooO(RequestBody requestBody) {
            super.OooO(requestBody);
            AppExtendKt.OooOo("上传数据" + requestBody);
            BaseRunPImpl.this.getSaveSportRecord(requestBody);
        }
```

`AppExtendKt.OooOo` → `LogUtil.d`。抓 logcat 就能拿到明文正文（正文层对账的现成入口）。

### 4.5 传输层：装了加密拦截器，但缺 headerSign

```bash
$ sed -n '58,63p' B/net/CommonServerManager.java
    public final CommonServer getCommonServer() {
        CommonServer commonServer = INSTANCE;
        if (commonServer == null) {
            synchronized (this) {
                commonServer = (CommonServer) new OooO0o(false, 1, null).OooO0O0(CommonServer.class, "https://run.gxapp.iydsj.com");
                …
$ sed -n '16,34p' B/net/OooO0o.java
public final class OooO0o extends com.zjwh.android_wh_physicalfitness.httpmanager.net.OooO00o {
    …
    public OkHttpClient.Builder OooO00o(OkHttpClient.Builder builder) {
        …
        if (this.OooO0O0) {
            builder.addInterceptor(new OooO0O0());
            builder.addInterceptor(new OooOOOO());
            builder.addInterceptor(new OooO0OO());
            if (NativeNetworkEncipherPolicy.INSTANCE.isEncipherEnabled()) {
                builder.addInterceptor(new CommonEncryptionInterceptor());
            }
        }
        return builder;
    }
    public /* synthetic */ OooO0o(boolean z, int i, o000oOoO o000oooo) {
        this((i & 1) != 0 ? true : z);
    }
$ sed -n '10,22p' B/hybrid/channel_runtime/net/NativeNetworkEncipherPolicy.java
    public static final NativeNetworkEncipherPolicy INSTANCE = …;
    private NativeNetworkEncipherPolicy() {
    }
    public final boolean isEncipherEnabled() {
        return true;
    }
```

`new OooO0o(false, 1, null)` 走合成构造：`(i & 1) != 0` → `z = true` → `OooO0O0 = true`
→ **拦截器是装上的**。`save/record` 用的是 `CommonServerManager.getCommonServer()` 这个
客户端（`CommonApiManager$getSaveSportRecord$1` 里 `CommonServerManager.INSTANCE.getCommonServer()`），
`@POST` 上**没有 `@ApiCrypto`**，所以加密开关取自 URL 白名单兜底：

```bash
$ sed -n '25,62p' B/net/OooO00o.java
        public final OooO00o OooO00o(Request request) {
            …
            ApiCrypto apiCrypto = … method.getAnnotation(ApiCrypto.class);
            if (apiCrypto != null) {
                return new OooO00o(apiCrypto.encryptBody(), apiCrypto.decryptResponse(), apiCrypto.encryptHeaderSign(), apiCrypto.liteHeaders());
            }
            OooO00o oooO00oOooO0O0 = OooO0O0(request.url().toString());
            …
            return oooO00oOooO0O0;
        }

        public final OooO00o OooO0O0(String url) {
            …
            ArrayList<String> normal_url = CommonServerManager.INSTANCE.getNORMAL_URL();
            …
            return new OooO00o(!z, !z, true, …);
        }
```

`NORMAL_URL`（`B/net/CommonServerManager.java:31-53`）**不含** `save/record`：

```bash
$ sed -n '31,53p' B/net/CommonServerManager.java
        ArrayList<String> arrayList = new ArrayList<>();
        arrayList.add("api/v76/datacollection/verify");
        …
        arrayList.add("api/v70100/run/facecheck/save");
        arrayList.add("api/v70240/run/pv");
        arrayList.add("api/v70380/run/alipay/auth");
        NORMAL_URL = arrayList;
```

→ `z = false` → `(!z)=true` → **body 加密**、headerSign 加密。

body 加密本身：

```bash
$ sed -n '264,267p' B/net/CommonEncryptionInterceptor.java
    public final RequestBody OooO0o(String str, com.zjwh.android_wh_physicalfitness.net.OooO00o oooO00o) {
        if (oooO00o.OooO0O0()) {
            str = OooO0oO(str);
        }
$ sed -n '278,286p' B/net/CommonEncryptionInterceptor.java
            if (OooO0oo(requestBodyBody2.contentType())) {
                …
                OooOOO0(new OooO00o.OooO0O0("----->>>加密前body " + string));
                requestBodyBody = OooO0o(string, oooO00o);
                OooOOO0(new OooO00o.OooO0O0("----->>>加密后body " + requestBodyBody));
```

`OooO0oO` = `SecretUtils.getSecretManager().encryptStringToServer(...)`
（`B/net/CommonEncryptionInterceptor.java:327-333`）→ `NeteaseManager.encryptStringToServer`
→ `SecruityInfo.encryptStringToServer(str, 0)`（native）。

**但这里有一处矛盾，本轮未解**：同一 `intercept()` 的 `:403-418` 会
`addHeader("headerSign", strOooO0oO)`，而抓包记录（`analysis/findings/2026-10-29-login-contract.md`）
里的 `save/record` 请求是**带 headerSign 的**；可 `headerSign` 只由这个拦截器（或
`core/HttpUtil:184` 的 xUtils 路径、`NativeNetworkRequestSecurityComposer:61` 的 hybrid 路径）
产生。三条可能：①我们抓的就是这条链、45 键是「加密前」、线上格式待解；②`save/record` 实际
走的是另一个客户端；③我们抓的包是别的阶段。**需要抓一条 `save/record` 的线上字节**才能定。
→ **unverified**（§7-1）。

### 4.6 结论

- 45 键 = 正文 = `Gson.toJson(UploadFormatEntity)`：**confirmed**。
- 签名 31 字段 ≠ 正文：**confirmed**。
- 明文日志可抓：**confirmed**。
- 线上信封（是否 `{"data":…}`、headerSign 从哪来）：**unverified**。**不影响** 45 键对账
  （那是对明文层做的），但复刻请求不能用「明文 JSON 直接 PUT」的假设。

---

## §5 Q5 — 行内 `state`（屏幕状态）

### 5.1 常量与条件

```bash
$ sed -n '20,37p' analysis/jadx-business/sources/o0O00o0/OooO00o.java
        @Override // android.content.BroadcastReceiver
        public void onReceive(Context context, Intent intent) {
            String action = intent.getAction();
            if ("android.intent.action.SCREEN_ON".equals(action)) {
                if (OooO00o.this.OooO0OO != null) { OooO00o.this.OooO0OO.OooO00o(); }
            } else if ("android.intent.action.SCREEN_OFF".equals(action)) {
                if (OooO00o.this.OooO0OO != null) { OooO00o.this.OooO0OO.OooO0OO(); }
            } else {
                if (!"android.intent.action.USER_PRESENT".equals(action) …) return;
                OooO00o.this.OooO0OO.OooO0O0();
            }
        }
$ sed -n '108,130p' analysis/jadx-business/sources/oo00oO/OooO0O0.java
    @Override // o0O00o0.OooO0O0
    public void OooO00o() {
        oo00oO.OooO0OO oooO0OO = this.OooOOOO;
        if (oooO0OO != null) {
            oooO0OO.OooO0Oo(1);
        }
    }

    @Override // o0O00o0.OooO0O0
    public void OooO0O0() {
        oo00oO.OooO0OO oooO0OO = this.OooOOOO;
        if (oooO0OO != null) {
            oooO0OO.OooO0Oo(3);
        }
    }

    @Override // o0O00o0.OooO0O0
    public void OooO0OO() {
        oo00oO.OooO0OO oooO0OO = this.OooOOOO;
        if (oooO0OO != null) {
            oooO0OO.OooO0Oo(2);
        }
```

接口注释写明：`OooO00o()` = SCREEN_ON（`:110-113`），`OooO0O0()` = USER_PRESENT（`:116-119`），
`OooO0OO()` = SCREEN_OFF（`:124-128`）→ **亮屏 1 / 解锁 3 / 息屏 2**，**confirmed**。
注意 `oo00oO/OooO0O0.java` 不在 `com/zjwh/...` 下，路径是 `B/../oo00oO/OooO0O0.java`。

### 5.2 默认值链

```bash
$ sed -n '64p;116p;188,191p' B/core/sport/OooOOO0.java
    public int Oooo00O;
        this.Oooo00O = 1;
    public void OooO0Oo(int i) {
        this.Oooo00O = i;
    }
```

构造写 **1**。`OoooO00(...)` 把它作为实参交给 `Utils.Oooo0oo(...)`：

```bash
$ sed -n '678,688p' B/core/Utils.java
    public static MyLocation Oooo0oo(int i, double d, double d2, String str, int i2, float f, double d3, float f2, int i3, float f3, double d4, double d5, int i4, String str2, int i5, String str3, String str4, int i6, double d6) {
        MyLocation myLocation = new MyLocation(d4, d5, str, i, d3, f2, i3, f3, i5);
        myLocation.setLocationId(str3);
        myLocation.setCoorType(str4);
        SportJniUtils.getSecretKey(6);
        SportJniUtils.getSecretKey(6);
        myLocation.setDtr(d6);
        myLocation.setLocType(i2);
        myLocation.setRadius(f);
        return myLocation;
    }
```

`i5` 是第 15 个形参，落到 `MyLocation` 九参构造的第 9 个（`int i3`）：

```bash
$ sed -n '412,424p' E/entity/database/MyLocation.java
    public MyLocation(double d, double d2, String str, int i, double d3, float f, int i2, float f2, int i3) {
        …
        this.state = i3;
        …
    }
```

`MyLocation` 无参构造**不设** `state`（`sed -n '122,128p'` 只设 lng/lat/gLng/gLat），
但实时路径用的是九参构造，所以 `state` 首值为 **1**。

### 5.3 一直亮屏跑完 → 官方写 1

`Oooo00O` 初值 1，若真收到 `SCREEN_ON` 再写一次 1，不变。→ **derived = 1**。

### 5.4 客户端

```bash
$ sed -n '838,843p' C/data/run/upload/RunReportBuilder.kt
                // `state` 是**屏幕状态码**，不是暂停码：1 = 亮屏（官方默认）/ 2 = 息屏 / 3 = 解锁
                // （plugin/OooOOO0.java:249-259，`plugin/OooO0O0.java` 的广播接收，`plugin/OooOo00.java`）。
                // 官方从不写 0，所以这里写 1。暂停不改 state；真正的屏幕状态跟随要监听三个系统广播，
                // 已列入后续，在此之前不伪造 2/3。
                addProperty("state", 1)
```

取值 1 与官方一致（derived）；内层 `fivePointJson` 的 `state` 写 0（`:900`），
`FivePoint.state` 无初值 → 0（`E/entity/database/FivePoint.java:36-37`），**一致**。
但注释出处是错的 → §8-1。

---

## §6 Q6 — GeeGuard 未初始化时官方还传不传

### 6.1 `isSessionIdPause` 不是「禁止上传」

```bash
$ sed -n '146p' B/mvi/sport/BaseRunPImpl.java
    private boolean isSessionIdPause;
$ sed -n '768p' B/mvi/sport/BaseRunPImpl.java
        this.isSessionIdPause = true;
$ sed -n '2095,2097p' B/mvi/sport/BaseRunPImpl.java
    public final void setSessionIdPause(boolean z) {
        this.isSessionIdPause = z;
    }
```

唯一读点在 `OooOO0` 这段 `SuspendLambda`：

```bash
$ sed -n '2466,2476p' B/mvi/sport/BaseRunPImpl.java
                        kotlin.OooOOO.OooO0O0(r8)
                    L1a:
                        com.zjwh.android_wh_physicalfitness.mvi.sport.BaseRunPImpl<T …> r8 = r7.this$0
                        boolean r8 = r8.getIsSessionIdPause()
                        java.lang.String r1 = "日志"
                        if (r8 == 0) goto L6a
                        com.zjwh.android_wh_physicalfitness.mvi.sport.BaseRunPImpl<T …> r8 = r7.this$0
                        boolean r8 = r8.getIsSessionIdPause()
                        kotlin.jvm.internal.Ref$LongRef r3 = r7.$countTime
$ sed -n '2497,2517p' B/mvi/sport/BaseRunPImpl.java
                        long r3 = r8.element
                        r5 = 100
                        int r8 = (r3 > r5 ? 1 : (r3 == r5 ? 0 : -1))
                        if (r8 != 0) goto L1a
                        com.zjwh.android_wh_physicalfitness.mvi.sport.BaseRunPImpl<T …> r8 = r7.this$0
                        r1 = 0
                        r8.setSessionIdPause(r1)
                        goto L1a
                    L6a:
                        …
                        r8.append("SessionId 回来了")
                        …
                        r8.uploadRecord()
```

读法：`getIsSessionIdPause()` 为真 → 每 200 ms 递增 `$countTime`；到 `100`（≈20 s）就
`setSessionIdPause(false)` 再跳回 `L1a`；`false` 时记「SessionId 回来了」并 `uploadRecord()`。
**超时一定上传。**

### 6.2 谁置 false

`getEmitSenseData()` 的 GeeGuard 回调（smali 抽出的 Java 桩 `:802-825`）：

```bash
$ sed -n '802,823p' B/mvi/sport/BaseRunPImpl.java
    public final void getEmitSenseData() {
        DeepKnowUtils.OooO00o.OooO0OO(new Function2<String, Integer, kotlin.oo000o>(this) { // from class: …BaseRunPImpl.getEmitSenseData.1
            …
            public final void invoke(@Nullable String str, int i) {
                o00OoO0o.OooO0OO oooO0OO = o00OoO0o.OooO0OO.OooO00o;
                oooO0OO.OooOOO0(i);
                oooO0OO.OooOOO(str);
                this.this$0.setSessionIdPause(false);
            }
        });
    }
```

回调一到（不论成功/失败/`-999`）就置 false。**两条路都汇到 `uploadRecord()`**，→ **confirmed**。

### 6.3 `geeToken="", errorCode=-999` 是否官方可达

```bash
$ sed -n '19,24p' analysis/jadx-entity/sources/o00OoO0o/OooO0OO.java
    public static int OooOOOo = 1;
    public static String[] OooOOo0 = {…};
    public static String OooOOo = "";
    public static int OooOOoo = -999;
```

即 holder 的**静态初值**就是 `("", -999)`。`DeepKnowUtils$emitSenseData$2` 里
200/-200/-300/-500/-501 各有映射，其余写到同一组 `("", -999)`。所以「GeeGuard 没回话」
时官方上送的就是 `geeToken=""`、`errorCode=-999` —— 我们现在的值**正是官方可达值**，→ **confirmed**。

### 6.4 `requestEmitSenseDataThenUpload` 与 `uploadObs` 不是同一条链

```bash
$ sed -n '1419,1440p' B/mvi/sport/outdoor/OutdoorRunViewModel.java
    public final void requestEmitSenseDataThenUpload() {
        CommonApiManager.OooO00o.Oooo0o(new Function2<String, Integer, oo000o>() { …
            public final void invoke(@Nullable String str, int i) {
                o00OoO0o.OooO0OO oooO0OO = o00OoO0o.OooO0OO.OooO00o;
                oooO0OO.OooOOO(str);
                oooO0OO.OooOOO0(i);
                OutdoorRunViewModel.this.uploadToObs();
            }
        });
    }
$ sed -n '2415,2417p' B/mvi/sport/BaseRunPImpl.java
    public final void uploadObs() {
        RunDataUploadManger.OooO00o.OooOOo(DateUtil.OooO00o.OooO0OO("yyyyMMddHH", getUploadEntity().getStartTime()), this.runDataEntity, new Function1<String, kotlin.oo000o>(this) {
```

两条都是独立的上传入口（OBS 段数据），**共享同一个 GeeGuard 回调内核** `DeepKnowUtils$emitSenseData$2`
（`CommonApiManager.Oooo0o` → `DeepKnowUtils.OooO0OO`），所以 `geeToken`/`errorCode` 同源；
但串行控制不同：`BaseRunPImpl` 有 `isSessionIdPause` 的 20 s 兜底，`OutdoorRunViewModel` 那条没有。
→ **confirmed**。

---

## §7 仍然未证实清单

| # | 未证实项 | 缺什么证据才能定 |
| --- | --- | --- |
| 7-1 | 线上正文信封：是不是 `{"data":"<密文>"}`、有无二次 base64；`save/record` 的 headerSign 到底由谁产生（`CommonEncryptionInterceptor:418` / `core/HttpUtil:184` / `NativeNetworkRequestSecurityComposer:61`） | 抓一条 `save/record` 的**线上字节**并与 logcat 的 `加密前body` 对照；或 Frida hook `SecruityInfo.encryptStringToServer` 看入参与返回 |
| 7-2 | `Config.InteractStyleType.RAIN` 的数值（`FivePoint.position` 默认值） | 该类在反编译产物里没有定义（只命中引用）；需 carve `Config` 内部类，或真机读 `FivePoint` 默认行 |
| 7-3 | `FivePoint.state` 的生产者（内层 `fivePointJson.state` 我们写 0） | 全库无 `FivePoint.setState` 调用；需抓官方一条含五点位的历史详情重传包，或 carve 出构造点 |
| 7-4 | `RunHistoryDetailPImpl` 实际发出非空 `speedPerTenSec` 的样本 | 静态可读（§2.2），但没抓到实际请求；需真机点一次历史详情「重新上传」并抓包 |
| 7-5 | hjq 权限库「全有」语义在**仓库内**的可复现性 | `o00O0OO0/OooO00o`、`oOO00O/OooOO0` 在任何 dump dex 都没有 `class_def`；只有 `/tmp` 里的 carve 产物。要入库需把 `carve_780088252a90_038.dex` 的 JADX 输出落到 `analysis/`（本轮只读，未落） |
| 7-6 | 服务端是否校验 `unauthorized`（客户端 0 vs 官方 1） | 抓一条官方 `unauthorized=1` 的成功包；或看服务端错误码是否区分 |
| 7-7 | 人脸校验配置非空时官方的 `faceCheck` 实际分布（我们恒 0） | `analysis/api` 里 `runFaceCheckConfigDTO` 全 `null`；需要配置 `OooO0o()==true` 的账号跑一次并抓 `faceCheck` |
| 7-8 | 是否存在「App 启动后自动重放 `RunDataEntity`」的后台路径 | `RunDataUploadManger` 的调用点已全部读过（实时/历史 UI）；需真机杀进程重启后观察是否有自动重传 |

---

## §8 需修正的既有结论

### 8-1 `RunReportBuilder.kt:838-843` 的注释出处是错的

**原句**：

```bash
$ sed -n '838,843p' C/data/run/upload/RunReportBuilder.kt
                // `state` 是**屏幕状态码**，不是暂停码：1 = 亮屏（官方默认）/ 2 = 息屏 / 3 = 解锁
                // （plugin/OooOOO0.java:249-259，`plugin/OooO0O0.java` 的广播接收，`plugin/OooOo00.java`）。
                // 官方从不写 0，所以这里写 1。暂停不改 state；真正的屏幕状态跟随要监听三个系统广播，
                // 已列入后续，在此之前不伪造 2/3。
                addProperty("state", 1)
```

**问题**：`plugin/OooOOO0.java` / `plugin/OooO0O0.java` 不含屏幕状态常量（那是五点位插件）。
真实链：

`B/o0O00o0/OooO00o`（SCREEN_ON/OFF/USER_PRESENT 广播，`:23-36`）
→ `oo00oO/OooO0O0.OooO00o/OooO0O0/OooO0OO`（1/3/2，`:108-130`）
→ `B/core/sport/OooOOO0.OooO0Oo(int)`（`:188-191`，字段初值 `:116` 的 1）
→ `B/core/Utils.Oooo0oo(int,…)`（`:678-688`）
→ `E/entity/database/MyLocation` 九参构造（`:412-424`，`this.state = i3`）。

**取值不变**（1 仍对），**只改注释出处**。

### 8-2 `2026-10-29-login-contract.md:89-93` 的「不覆盖 body」需要加限定

**原句**：headerSign 是 `encryptStringToServer(HashMap of headers)`，「不覆盖 body」。

**问题**：那句**只对 headerSign 本身成立**。同一拦截器还会换掉 JSON 正文：

```bash
$ sed -n '278,286p' B/net/CommonEncryptionInterceptor.java
            if (OooO0oo(requestBodyBody2.contentType())) {
                …
                OooOOO0(new OooO00o.OooO0O0("----->>>加密前body " + string));
                requestBodyBody = OooO0o(string, oooO00o);
```

`NativeNetworkEncipherPolicy:16-18` 硬编码 `return true`，`save/record` 不在 `NORMAL_URL`
（`:31-53`）→ `OooO0o` 里 `OooO00o.OooO0O0()` 为真 → body 被加密。

**应改成**：「headerSign 不覆盖 body；但 body 在 URL 不在 NORMAL_URL 时会被
`CommonEncryptionInterceptor` 换成密文（策略硬编码 true），`save/record` 属于该集合。
信封格式未定（§7-1）。」这也**不推翻** 45 键对账（那是对明文层做的），但复刻请求时不能用
「明文 JSON 直接 PUT」的假设。

### 8-3 客户端 `unauthorized` 恒 0 应标为偏差

`C/data/run/upload/RunReportBuilder.kt:943`（signFields）与 `:1230`（bodyOf）都写 0，
官方在指定设备（有 ACTIVITY_RECOGNITION、无 MANAGE_EXTERNAL_STORAGE、有
ACCESS_BACKGROUND_LOCATION）上算出 **1**（§1.3）。上一版把这条列为「一致」，**应改为偏差**
（除非服务端不校验，见 §7-6）。

---

## 附：本轮未做的事（保证只读）

- 未改 `client/` 任何文件，未跑 Gradle，未 `git add/commit/push`。
- 未碰 `analysis/device-logs/`。
- `/tmp/r2-jadx/out3` 是 JADX 临时产物，**没有**写入仓库；要把 §1.1 的证据入库见 §7-5。
- 文中所有 `sed`/`grep` 命令均已实际执行，代码块首行即真实输出（长输出已截断处标了 `…`）。
