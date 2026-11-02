# 实时结束路径上的 `originalSign` 到底是什么（2026-11-02）

> 证据来源：`analysis/dump/business.dex`（`utils.HttpUtil` 的 jadx fallback 单类 dump，
> `/tmp/jadxsing/HttpUtilUtils.raw.java`）+ `analysis/dump/business-entity.dex`
> （`analysis/jadx-entity/sources/.../entity/UploadFormatEntity.java`、`UploadSignEntity.java`）
> + `analysis/jadx-business` 的调用点。
> **smali 路线不可用**：`analysis/apktool` 只有 30 个 netease 相关 smali，没有 `BaseRunPImpl.smali`、
> 也没有 `HttpUtil.smali`（`find analysis/apktool -name '*.smali' | wc -l` = 30，
> `find analysis/apktool -name 'BaseRunPImpl.smali'` = 0）。本文所有「代码原文」都是 dex 反编译产物，
> 不冒充 smali。
> 标注规则：**confirmed** = 有代码原文/实测；**推测** = 明写依据与强度。

---

## 0. 结论（先看这三条）

| # | 结论 | 强度 |
| --- | --- | --- |
| 1 | `signRunRecord2` **不写 `originalSign`**，只把带盐 MD5 写进 `signature`；但它**不在实时结束路径上**——实时 path 调的是 `signRunRecord(entity, false)`，后者两个字段都写，且**来自同一个 map**。 | **confirmed** |
| 2 | 因此实时 `save/record` 的 body 里 **`originalSign` 键一定存在且非空**（除非签名方法整体抛异常：那时返回 `""`，`call()` 仍会发一个**空 body**，见 §3）。实体缺省是 `null`，但 `null` 只在 `originalSign` 从未赋值时才出现，而这条路径上必赋值。 | **confirmed**（代码路径）/ 推理链完整 |
| 3 | 服务端是否因为 `originalSign`（缺失、格式或算法）返回 `-10000`：**dex 里没有任何证据，无法证实**。官方客户端走的是 `signRunRecord`，从自身设计上不可能发出「有 `signature` 没 `originalSign`」的包；`-10000` 在 APK 的客户端逻辑里**不是**上传专用码。 | **unconfirmed**（见 §4） |

一句话：**「实时包缺 `originalSign`」这个假设与 dex 冲突；`-10000` 另有成因（上一份 finding 已证实的一条：27 s / 289 m 的包官方根本不会发）。**

---

## 1. 先纠正坐标：`signRunRecord` 不在 `core/HttpUtil.java`

### 1.1 现象

`analysis/jadx-business/sources/com/zjwh/android_wh_physicalfitness/core/HttpUtil.java:204-234`
里确实有 `signRunRecord` / `signRunRecord2`，但那是 **jadx 默认 pass 把 `utils.HttpUtil` 错挂到 `core` 包**的产物。

证据（全部 confirmed）：

1. dex 里**只有** `Lcom/zjwh/android_wh_physicalfitness/utils/HttpUtil;`，没有 `core` 变体：
   ```
   $ for f in analysis/dump/*.dex; do grep -ac "core/HttpUtil" $f; grep -ac "utils/HttpUtil" $f; done
   business.dex        0 / 1
   business-entity.dex 0 / 1
   classes.dex         0 / 7
   netease-sdk.dex     0 / 5
   ```
2. jadx 产物树里**没有** `.../utils/HttpUtil.java`（只有错挂的那份 `core/HttpUtil.java`），也没有 `.../utils/` 目录：
   `ls analysis/jadx-business/sources/com/zjwh/android_wh_physicalfitness/utils/` → 不存在。
3. fallback 单类 dump（保留调用描述符）里，所有调用方引用的都是 `utils.HttpUtil`：
   - `/tmp/jadxfb/BaseRunPImpl.raw.java:419`
   - `/tmp/jadxfb/CreditRunPIml.raw.java:1024`
   - `/tmp/jadxfb/RunFreePImpl.raw.java:647`
   - `/tmp/jadxfb/BaseDueRunPImpl.raw.java:434`
4. `--single-class com.zjwh...core.HttpUtil` 报 "Input class not found"，`utils.HttpUtil` 能 dump 出来。

**影响**：`docs/17-location-and-run-contract.md:184,200,216-218`、`docs/24-api-reference.md` 里
「`core/HttpUtil.java:204/220`」的引用行号全部指向幻影文件；`RunUploadSigner.kt:9` 的注释同理。
代码内容本身是对的（jadx 把同一个类的字节码原样放错了包），但**行号与类名不可再引用**。
根因（推测，弱）：jadx 默认 pass 的包归属 bug；`analysis/jadx-business` 未保留 `.jobf`/git 记录，
无法进一步追溯该文件是何时由哪次运行生成的。

### 1.2 `signRunRecord` 真身（`utils.HttpUtil`，`/tmp/jadxsing/HttpUtilUtils.raw.java:347-372`）

```java
public static java.lang.String signRunRecord(com.zjwh.android_wh_physicalfitness.entity.UploadFormatEntity r2, boolean r3) {
        com.zjwh.android_wh_physicalfitness.entity.UploadSignEntity r0 = new com.zjwh.android_wh_physicalfitness.entity.UploadSignEntity
        r0.<init>(r2)
        java.util.Map r0 = r0.OooO00o()
        if (r3 == 0) goto L1b
        java.lang.String r3 = "roomId"
        int r1 = r2.getRoomId()
        java.lang.Integer r1 = java.lang.Integer.valueOf(r1)
        r0.put(r3, r1)
        goto L1b
    L1b:
        java.lang.String r3 = com.zjwh.android_wh_physicalfitness.utils.o00O00O.OooO0Oo(r0)   // 无盐
        r2.setOriginalSign(r3)                                                             // ★ 赋值
        java.lang.String r3 = com.zjwh.android_wh_physicalfitness.utils.o00O00O.OooO0oO(r0)   // 带盐
        r2.setSignature(r3)
        r0.clear()
        java.lang.String r2 = com.zjwh.android_wh_physicalfitness.utils.o0O0O00.OooO00o(r2)  // 默认 Gson
        return r2
    L31:
        r2.printStackTrace()
        java.lang.String r2 = ""
        return r2
}
```

### 1.3 `signRunRecord2` 真身（同文件 `:374-396`）

```java
public static java.lang.String signRunRecord2(com.zjwh.android_wh_physicalfitness.entity.UploadFormatEntity r2, boolean r3) {
        com.zjwh.android_wh_physicalfitness.entity.UploadSignEntity r0 = new com.zjwh.android_wh_physicalfitness.entity.UploadSignEntity
        r0.<init>(r2)
        java.util.Map r0 = r0.OooO00o()
        if (r3 == 0) goto L1b
        java.lang.String r3 = "roomId"
        int r1 = r2.getRoomId()
        java.lang.Integer r1 = java.lang.Integer.valueOf(r1)
        r0.put(r3, r1)
        goto L1b
    L1b:
        java.lang.String r3 = com.zjwh.android_wh_physicalfitness.utils.o00O00O.OooO(r0)   // 带盐
        r2.setSignature(r3)                                                             // 只写 signature
        r0.clear()
        return r3                                                                        // 返回签名值，不序列化 body
    L26:
        r2.printStackTrace()
        java.lang.String r2 = ""
        return r2
}
```

**回答用户 Q1 / Q2 的「是否有赋值」：没有。** `signRunRecord2` 里不存在
`setOriginalSign`（全 dex 只有 `utils.HttpUtil.signRunRecord` 与 `RunHistoryDetailPImpl:605`
的 `setSignature` 出现写签名；`setOriginalSign` 的唯一调用点就是 `signRunRecord`）。

### 1.4 用到的原语（`/tmp/jadxsing/com_zjwh_android_wh_physicalfitness_utils_o00O00O.java`）

| 入口 | 定义 | 语义 |
| --- | --- | --- |
| `OooO(map)` :29 | `= OooO0o0(map, SportJniUtils.getSecretKey(5))` | **带盐** |
| `OooO0oO(map)` :188 | `= OooO0oo(map, getSecretKey(5))` | **带盐** |
| `OooO0Oo(map)` :166 | `= OooO00o(OooOO0(map))` | **无盐** |
| `OooO0o0 / OooO0oo` | `OooO0O0(OooOO0(map), salt)` | 过滤 → `compareToIgnoreCase` 排序 → `k=v&…` → 末尾**直接贴 salt** → MD5 |
| `OooO00o(map)` :36 | `Collections.sort(keys)`（自然序）→ `k=v&…` → MD5 | 无盐分支的排序/拼接 |
| `OooOO0(map)` :208 | 丢掉 **值为 `null`** 的项 + 键名 `equalsIgnoreCase("signature")` 的项 | 其余原样保留 |
| `OooO0OO(str)` :115 | `MessageDigest("MD5")` over `getBytes("UTF-8")`，`&0xff`，补零，`toHexString` | 小写 32 hex；前面的 `toCharArray()` 循环是死代码 |

关键：**没有**任何逻辑排除 `originalSign`（它根本不在输入 map 里），也没有对空串的特判。
`signature` 键只在 map 里原本就有 `signature` 时才会被丢，而 `UploadSignEntity` 不含该字段。

`OooO` 与 `OooO0oO` 在实现上是同一函数（`OooO` = `OooO0o0`，`OooO0oO` = `OooO0oo`，
后者只是多拼了两行日志字符串再取 MD5），**同一输入下两者结果必然相同**（confirmed，逐行比对）。

### 1.5 参与签名的键（`UploadSignEntity.OooO00o()` 反射，`entity/UploadSignEntity.java:45-71`）

反射 `getDeclaredFields()`，字段名 = 键名，值 `String.valueOf(...)`（`Integer goalId` 为 `null` 时
字符串是 `"null"`，也会进摘要）。31 个键：

```
address avgPower avgStepFreq calorie complete errorCode faceCheck geeToken getPrize
goalId policy selDistance selRunTime selectedUnid speed sportType startTime status
stopTime themeId totalAscent totalDis totalSteps totalTime uid unCompleteReason
unauthorized useMobilityTools uuid validDis validTime
```

`roomId` 不在类字段里，只能由调用方 `put("roomId", Integer.valueOf(...))` 补进去；
`signature` / `originalSign` 都不在键集合里。

> 顺带修正 `docs/17:225-227` 的旧结论「`UploadSignEntity` 类体不在 jadx 产物里，键集合 unconfirmed」：
> `analysis/jadx-entity/.../UploadSignEntity.java` 已有完整类体与 31 字段，键集合现在是 **confirmed**。

---

## 2. 实时结束路径实际调用的是 `signRunRecord`，不是 `signRunRecord2`

调用链（全部 `analysis/jadx-business`，confirmed）：

```
BaseRunPImpl.saveSportRecord()                    :2042   （门禁：mOnUpload / 网络）
  └ uploadScore() → emitSenseData（校时 ±5 min）
      → uploadObs()                                :2415
      → uploadRecord() → new OooOO0O()             :2578
          OooOO0O.call()                           :560
            └ String sportRecord = BaseRunPImpl.this.getSportRecord();
            └ RequestBody.create(sportRecord, "application/json;charset=utf-8")
          OooOO0O.OooO(RequestBody)                :552 → getSaveSportRecord(requestBody)
```

`getSportRecord()` 是实现类覆写的抽象方法（`BaseRunPImpl.java:1024` 声明），两个实现：

| 实现 | 文件:行 | 结尾 |
| --- | --- | --- |
| 计分跑 | `mvi/sport/CreditRunPIml.java:556` | `return HttpUtil.signRunRecord(uploadEntity, false);` |
| 自由跑 | `mvi/sport/RunFreePImpl.java:357` | `return HttpUtil.signRunRecord(uploadEntity, false);` |

两个调用点的第二个实参都是**常量 `false`**，即实时路径**不把 `roomId` 放进签名 map**。

`signRunRecord2` 的全部调用点只有三处，且都在**错误分支**里：

| 位置 | 触发 | 用途 |
| --- | --- | --- |
| `BaseRunPImpl.java:375-381` | 服务端 `message == "验证签名失败"` | 重算 `signature` → `uploadSing(sign, uuid)` |
| `BaseDueRunPImpl.java:349-353` | 同上 | 同上 |
| `mvi/run/mode/UploadRecordPImpl.java:529-535` | 同上（历史补传） | 同上 |

`uploadSing(originalSign, uuid)` → `CommonApiManager.java:734 o0OoO0o(...)` →
`POST api/runnings/upload/originalSign`（`net/CommonServer.java:720-722`），body 只有
`{uuid, originalSign}`，且这里的 `originalSign` 实参**装的是带盐的 `signature` 值**（命名陷阱）。

---

## 3. `originalSign` 的缺省与 JSON 键存在性

- 字段声明：`UploadFormatEntity.java:32 private String originalSign;` —— **无初始化器**，
  因此 Java 默认值是 `null`（不是 `""`）。`signature`（`:41`）同理。
- 序列化器：`signRunRecord` 用 `o0O0O00.OooO00o(entity)`（`/tmp/jadxsing/..._o0O0O00.java:15-24`），
  内部是 `OooO00o` = **`new Gson()`**（`:8-12`），Gson 默认**不输出 `null` 字段**。
  另一个带 `serializeNulls()` 的实例是 `OooO0O0`/`OooO0o0()`（`:73-84`），**不在这条路径上**。
- 结论：
  - 若 `originalSign` 为 `null` → JSON 里**没有** `originalSign` 键；
  - 但实时路径必经 `signRunRecord` 的 `setOriginalSign(OooO0Oo(map))`，该值恒为 32 位 hex
    字符串（`OooO0Oo` 永不返回 null，异常时 `OooO0OO` 返回 `""`，`:115` 附近 catch → `""`），
    所以 **body 里 `originalSign` 键存在且为 32 位小写 hex**。
  - 只有一种例外：`signRunRecord` 整体抛异常（`new UploadSignEntity(...)` / 反射 / Gson
    任一环节）→ 返回 `""`，`OooOO0O.call()` 拿到非 null 的 `""`，仍会 `RequestBody.create("")`，
    **发一个空 body**。此路径下 `originalSign` 键不存在（整个 body 都不是 JSON）。
    强度：代码可证「会发空串 body」；官方是否真的走到这一步无法从线上样本证明（**推测**：几乎不可能，
    因为 `UploadSignEntity` 构造与反射都无外部依赖）。
- body 中 `signature` 同理恒存在（同一函数里写）。

---

## 4. 服务端会不会因为 `originalSign` 拒绝：能证与不能证

**能证（confirmed）**：

1. `-10000` 在客户端只存在于支付/开屏逻辑，不在上传链路上：
   `hybrid/dialog/HybridPaySdkContract.java:13 PAY_STATUS_FAILED = -10000`、
   `HybridNativeDialogHandlers.java:99`、`mvi/splash/SplashActivity.java:121`、`AdActivity.java:82`。
   上传侧的错误文案（如 `成绩上传失败…`）来自服务端响应体，客户端只是透传
   （`HttpRunUploadGateway.classifySave` → `ApiEnvelopes.outcome`）。服务端为什么用同一个码是服务端的事，
   从 APK 无法得知含义映射。
2. 客户端**没有任何**针对空/缺失 `originalSign` 的本地处理或重试分支：唯一的签名相关分支是
   `message == "验证签名失败"`（`BaseRunPImpl:375`），它对 `originalSign` 是否为空**不做判断**。
3. 服务端对签名的显式失败信号是**文案** `"验证签名失败"`，不是 `-10000`（`BaseRunPImpl:375`、
   `BaseDueRunPImpl:349`、`UploadRecordPImpl:529` 三处都按该字符串分支）。真机 20 00:10 那次
   `save/record` 回的是 `-10000 + 成绩上传失败…`，**不是** `验证签名失败`。

**不能证（unconfirmed）**：

- 服务端是否校验 `originalSign`、怎么校验（重算明文？只查非空？）、缺失时返回什么码，
  **dex 里没有、APK 里没有服务端代码**，线上也没有「同一包体仅改 `originalSign`」的 A/B 样本。
- 因此「`originalSign` 导致 `-10000`」目前既不能证实也不能证伪，只能判为**低概率**：
  依据是 (a) 官方客户端在该路径上永远带这个键，(b) 服务端若因签名问题拒绝，客户端预期会收到
  `验证签名失败` 并触发重签兜底，而实测没触发。

**已知的更可信成因**（见 `2026-11-01-save-record-10000.md` §0.1/§3，confirmed）：
那次记录 289 m / 27 s / 0/5 点，官方 `OutdoorRunViewModel.finishRun` 在 ≤30 s 或 <100 m 时
**本地就丢弃**，根本不会发 `save/record`；且当时的包体混用了实时/历史 setter、`fivePointJson`
形状不对、缺 `segmentJson`。这些都比 `originalSign` 更可能是 `-10000` 的来源。

---

## 5. 历史路径 vs 实时路径：`signature` 是否等价

| 路径 | 调用 | 第二个实参 | `originalSign` | `signature` |
| --- | --- | --- | --- | --- |
| 实时（计分/自由跑） | `CreditRunPIml:556`、`RunFreePImpl:357` | 常量 `false` | 写 | 写 |
| 历史补传（实体） | `RunUploadHelper:503` | 常量 `false` | 写 | 写 |
| 历史补传（失败记录） | `UploadRecordPImpl:252` | `sportType == 3` | 写 | 写 |
| 室内跑 | `UploadRecordPImpl:246` | — | 不写 | 写（`UploadExerciseSignEntity`） |

- **两个字段由同一个 map 算出**：`signature` 与 `originalSign` 共享 `UploadSignEntity.OooO00o()`
  的返回（同一 `Map` 对象，`signRunRecord` 里先 `OooO0Oo` 后 `OooO0oO`，再 `clear()`）。
  不存在「一个用 map、一个用别的输入」的情况。
- **跨路径等价性**：给定**同一个实体状态**，`signRunRecord(e, false)` 与 `signRunRecord2(e, false)`
  产出的 `signature` 完全相同（都走 `OooO`/`OooO0oO` → `OooO0O0(OooOO0(map), salt)`）。
  差异只在两点：
  1. `roomId` 是否进 map——实时路径恒 `false`，`UploadRecordPImpl:252` 传 `sportType == 3`；
     所以 `sportType == 3` 的记录经历史路径补传时，`signature` 会与实时路径**不同**（官方自身的坑，docs/17:216-218 已记）。
  2. `signRunRecord2` 额外用 `OooO`（与 `OooO0oO` 实现等价），且**不序列化 body**、只返回签名串。
- 实时路径的签名**不受** `setSegmentJson` / `setFivePointJson` / `complete` 等 31 键之外字段影响：
  `UploadSignEntity` 只挑 31 个固定字段，`segmentJson`、`fivePointJson`、`speedPerTenSec`、
  `stepsPerTenSec`、`allLocJson`、`latitude/longitude`、`roomId`（除 `z=true`）、`isUpload`、
  `maxRunTime`、`minSteps`、`more`、`prizeName`、`recordUrl` 都不在 map 里。

---

## 6. 对当前客户端的只读观察（未改动任何代码）

- `client/.../upload/RunReportBuilder.kt:182-184,644` 同时算 `originalSign` 与 `signature`，
  `bodyOf` 写入 `"originalSign"` / `"signature"` 两个键 → 与官方实时路径**结构一致**。
- `RunUploadSigner.kt:27-32` 的两种算法与 dex 一致：`originalSign` = 自然序 + 无盐；
  `signature` = `compareToIgnoreCase` 序 + salt5。
- `signFields`（`RunReportBuilder.kt:477-509`）的 31 个键与 `UploadSignEntity` 的 31 个字段
  **完全一致**；`goalId` 用 `Int` 非空（官方 `getGoalId()==null → 0`，两边都序列化为 `0`），
  因此 `String.valueOf` 不会出现 `"null"` 分歧。
- `RunUploadRepository.kt:66-72` 在 `SignatureRejected` 时用 `report.signature` 重签上报，
  与官方 `uploadSing(signRunRecord2(...), uuid)` 的语义一致（官方同样把带盐值塞进 `originalSign`）。
- 这一块的推测（**推测，中等强度**）：既然线上 `save/record` 从未回 `验证签名失败`，
  当前包体的 `originalSign` / `signature` 大概不是 `-10000` 的直接原因；`-10000` 更可能来自
  服务端对记录本身的业务校验（时长/距离/点位/未授权等）。要证实只能做「同包体仅换一个字段」
  的对照实验，或抓到官方客户端成功上传的完整 body 做逐字段 diff。

---

## 7. 证据边界（明确列出没有的东西）

1. **无 smali**：`analysis/apktool` 只有 netease 的 30 个 smali，`BaseRunPImpl.smali`、
   `HttpUtil.smali` 均不存在；所有结论来自 dex 反编译（fallback 单类 dump 保留描述符，可交叉验证）。
2. **无服务端代码/日志**：`-10000` 的触发条件无法从客户端证据推出。线上样本里
   `analysis/api`、`analysis/network`、`analysis/recon`、`analysis/dynamic`、`analysis/extracts`
   都没有包含 `originalSign` 字段的请求抓包（`grep -rl originalSign` 为空）。
3. **无官方成功上传的完整 body**：因此无法确认官方 body 里 `originalSign` 的实际长度/前缀，
   也无法做「仅差一个字段」的对照。
4. **幻影文件**：`core/HttpUtil.java` 是 `utils.HttpUtil` 的错挂产物，行号不可引用；
   其生成时间与原因无法追溯（无 `.jobf`、无 git 记录）。

## 8. 需要顺手更正的文档（本次未改，只记录）

| 位置 | 现状 | 应改为 |
| --- | --- | --- |
| `docs/17-location-and-run-contract.md:184,200,216-218` | `core/HttpUtil.java:204/220` | `utils.HttpUtil`（`signRunRecord` 无行号可引，或注明 jadx 幻影） |
| `docs/17-location-and-run-contract.md:225-227` | 「`UploadSignEntity` 类体不在 jadx 产物里，键集合 unconfirmed」 | 键集合已 confirmed（`analysis/jadx-entity/.../UploadSignEntity.java`，31 键，见 §1.5） |
| `docs/24-api-reference.md` 3.5.4 注释 | 行号引用同上 | 同上 |
| `client/.../upload/RunUploadSigner.kt:9` | 注释引 `core/HttpUtil.java:204-234` | 引 `utils.HttpUtil`（代码内容无误） |
