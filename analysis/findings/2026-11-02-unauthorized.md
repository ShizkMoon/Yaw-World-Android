# `unauthorized` / `useMobilityTools` 与官方对齐（P14）

日期：2026-11-02。范围：Android 客户端 `client/`。`C/` = `client/app/src/main/java/com/campusrun/client/`，
`B/` = `analysis/jadx-business/sources/com/zjwh/android_wh_physicalfitness/`，
`E/` = `analysis/jadx-entity/sources/com/zjwh/android_wh_physicalfitness/`。

---

## §0 结论

1. `unauthorized` **不是常量 0**，是「权限不完整」标记：官方在建 `SportRecord` 时算一次
   （`B/core/sport/OooOo.java:448`），三个权限**全部**授予才是 0，缺任何一个就是 1。
2. 本 App 的清单缺 `MANAGE_EXTERNAL_STORAGE` 与 `ACCESS_BACKGROUND_LOCATION`（见 §2），
   所以**本机应得的 `unauthorized = 1`**，改动后客户端正文与签名都会发 1。
3. `useMobilityTools` 继续恒 0，但成立依据不是「官方默认 0」而是：我们发 `segmentJson=""`，
   官方 `setSegmentJson(str, i, z)` 对空串**直接 return**（`E/entity/UploadFormatEntity.java:463-467`），
   永远走不到写 1 的分支（`:486-490`）。已加注释与断言固定这一点。

---

## §1 官方判定式（逐条带行号）

### 1.1 值从哪来

`B/core/sport/OooOo.java:448`（`OooO00o(...)` 建 `SportRecord` 的分支）：

```java
this.OooO00o.setUnauthorized(
    ((XxPermissionHelper.OooO00o(MyApplication.OooOOo(), Arrays.asList(OooOo0o()))
      && XxPermissionHelper.OooO0O0(MyApplication.OooOOo(), "android.permission.ACCESS_BACKGROUND_LOCATION"))
     ? 1 : i8) ^ 1);        // i8 = 0
```

| 三权限齐全？ | `?1:0` | `^1` ⇒ `unauthorized` |
| --- | --- | --- |
| 是 | 1 | **0** |
| 否 | 0 | **1** |

### 1.2 三个权限是哪三个

- `B/othe/XxPermissionHelper.java:269-275`：

  ```java
  ArrayList list = o00Oo0.OooO0oO("android.permission.ACTIVITY_RECOGNITION",
                                  "android.permission.MANAGE_EXTERNAL_STORAGE");
  if (z) list.add("android.permission.CAMERA");
  return list;
  ```

- `B/core/sport/OooOo.java:46-48`：`OooOo0o()` = `XxPermissionHelper.OooO0oO(false)` ⇒ **不含 CAMERA**。
- `XxPermissionHelper.OooO00o(Context, List)`（`:218-221`）与 `OooO0O0(Context, String...)`（`:223-228`）
  都是「列表里每一个都 granted」的语义；空的或不存在的权限名按未授予处理。

⇒ 判定式：

```
allGranted(ACTIVITY_RECOGNITION) &&
allGranted(MANAGE_EXTERNAL_STORAGE) &&
allGranted(ACCESS_BACKGROUND_LOCATION)
  ? unauthorized = 0 : unauthorized = 1
```

### 1.3 谁消费它（同一个 getter，三处上传构建器）

- `B/core/sport/OooOo.java:320-326` `OooOooo()` → `sportRecord.getUnauthorized()`，记录为空时 0。
- 实时直传：`B/mvi/sport/CreditRunPIml.java:552` `uploadEntity.setUnauthorized(OooOo.OooO().OooOooo())`。
- 补传：`B/mvi/sport/helper/RunUploadHelper.java:284` 同上。
- 签名：与正文同值（`UploadSignEntity` 的 `unauthorized` 字段）。

---

## §2 本机权限实况（`client/app/src/main/AndroidManifest.xml`）

| 权限 | 清单里有没有 | 行号 |
| --- | --- | --- |
| `android.permission.ACTIVITY_RECOGNITION` | 有 | `:24` |
| `android.permission.MANAGE_EXTERNAL_STORAGE` | **没有** | —（全文件无此串） |
| `android.permission.ACCESS_BACKGROUND_LOCATION` | **没有** | —（`:12-13` / `:15-16` 的注释明确写了不申请） |

⇒ 三个条件缺两个 ⇒ **本机 `unauthorized = 1`**。

这是 App 自己清单决定的应用级事实，与机型无关；官方 App 在同样清单下也是 1。本任务按约束
**没有**新增这两个权限声明（`MANAGE_EXTERNAL_STORAGE` 会破坏上架；后台定位用户没给理由），
所以「对齐官方」与「本机取 1」是同一件事。

---

## §3 改动

| 文件 | 改动 |
| --- | --- |
| `C/data/run/upload/UploadPermissions.kt`（新增） | `SIGNED` = 三个官方权限（`Manifest.permission.*` 常量）；`unauthorized(granted: (String) -> Boolean)` = 全给 0、否则 1。纯函数，不碰 `Context`。 |
| `C/data/run/upload/RunReportBuilder.kt` | `RunReportInput` 新增 `val unauthorized: Int = 0`（`:97-105` 的 KDoc 写明来源）；正文 `addProperty("unauthorized", input.unauthorized)`（现 `:1314`）；签名 `"unauthorized" to input.unauthorized.toString()`（现 `:1015`）。**两处同值**。`useMobilityTools` 我原本只加了「恒 0」的注释；随后 P13 把那两处取值改成由分段表算出的 `useMobilityTools` 变量，正文/签名/信封共用同一个 int（见 §4 的更正）。 |
| `C/data/run/upload/RunUploadPacket.kt` | `UploadContext.unauthorized` 字段；`inputOf(..., unauthorized: Int = 0)` 参数并映射进 `RunReportInput`。它和 `weightKg`/`male` 一样是「构包时的设备/账户事实」，不进 `RunUploadSnapshot`（与 `SportRecord` 里权限算一次、之后只被读取的效果一致）。 |
| `C/data/AppContainer.kt` | `uploadPermissionProbe` = `ContextCompat.checkSelfPermission(appContext, …)`；`val unauthorized: Int get() = UploadPermissions.unauthorized(probe)`（每次现查，用户中途改权限会反映到下一次上传）；`contextFor` 里传入。 |
| `C/ui/run/RunViewModel.kt` | 新构造参数 `uploadUnauthorized: () -> Int = { 0 }`；重试按钮构 `UploadContext` 时传入；`factory` 接 `container.unauthorized`。 |
| `C/data/run/session/RunSessionHost.kt` | `QueueRunUploadSink` 新参数 `unauthorized: () -> Int = { 0 }`，构 `UploadContext` 时传入。 |
| `C/data/run/session/RunSessions.kt` | `uploadSinkFor` 传 `{ container.unauthorized }`（**超出约束清单的一个文件**：`QueueRunUploadSink` 的唯一构造点在这里，不传就没有真值；改动仅此一处）。 |
| `C/data/run/upload/RunUploadQueue.kt` | `inputOf(..., unauthorized = context.unauthorized)`（**超出约束清单的一个文件**：`inputOf` 的唯一生产调用点在这里，是 `UploadContext → RunReportInput` 映射的实际位置）。 |
| 测试 | 新增 `UploadPermissionsTest`；`RunReportBuilderTest` 新增 `theBodyAndTheSignatureCarryTheRunsOwnUnauthorized` 并在 `input()` 加 `unauthorized` 参数；`RunUploadPacketTest` 新增 `thePacketForwardsThePermissionVerdict`。 |

`RunReportBuilder` 仍是纯 JVM（不 import 任何 Android API），权限读取只在 `AppContainer`/`RunViewModel`/
`RunSessionHost` 这些本来就持有 `Context`/容器的地方发生。

### 3.1 与官方的已知差异（诚实记录）

官方在建记录那一刻算完就存进 `SportRecord`，之后补传/历史重传读的是**落库值**；我们每个 run 的
`UploadContext` 是构包时现算（app 生命周期内每次重试也算一次）。因为结果只取决于应用清单+用户授权，
同一次安装里不会漂移；只有在「跑完 → 用户去设置里改权限 → 重试」这种极端序列下才会与官方不同。
要做到逐 run 固化，需要把值落进 `SavedRun`/`RunUploadSnapshot`——那会改存储结构，超出本任务范围，
留作后续。

---

## §4 `useMobilityTools` 恒 0 的依据

`E/entity/UploadFormatEntity.java:461-496`：

```java
public void setSegmentJson(String str, int i, boolean z) {
    String str2 = str == null ? "" : str;
    this.segmentJson = str2;
    if (str2.isEmpty()) {
        return;                 // :463-467  ← 空串直接返回，useMobilityTools 保持默认 0
    }
    ...
    if (((int) ((i3 / list.size()) * 100.0f)) >= i && z) {
        i2 = 1;                 // :486-490  分段开启 且 不达标段占比 ≥ 阈值 才写 1
    }
    this.useMobilityTools = i2;
    if (i2 == 1) {
        setStatus(1);           // :491-493
    }
}
```

这段我写报告时是按「分段未实现、正文恒发 `segmentJson=""`」论证的。**本任务进行中被更新了**：
同一工作区的分段任务（P13）随后落了 `AnalysisSegment.kt` / `useMobilityToolsOf`，正文的
`segmentJson` 仍恒 `""`（`RunReportBuilder.kt:1289-1298`，官方 `setSegmentJson` 最后一行
`:494` 无条件清空），但签名与正文的 `useMobilityTools` 现在来自 `segmentsOf(input)` 算出的分段表
（`RunReportBuilder.kt:291-294`），不再是常量。

结论不变、依据变了：分段表为空（本任务测试的输入没有 10 秒行）时 `useMobilityToolsOf` 在
`AnalysisSegment.kt:171` 直接返回 0；有分段时它按 `:170-188` 复刻 `setSegmentJson` 的公式
（`:486-490`，`openTimeInterval` = `timeInterval >= 10`）。所以正文/签名/信封三处同值，
正常跑完（分段关闭或全部达标）仍是 0。
`RunReportBuilderTest.theBodyAndTheSignatureCarryTheRunsOwnUnauthorized` 只断言「空分段输入下
两侧都是 0」，不锁死有分段时的值（那是 P13 的覆盖面）。

---

## §5 验证

### 5.1 先红（把构建器两处临时改回字面量 `0`，只跑新用例）

```
> Task :app:testDebugUnitTest

RunReportBuilderTest > theBodyAndTheSignatureCarryTheRunsOwnUnauthorized FAILED
    org.junit.ComparisonFailure at RunReportBuilderTest.kt:1173

6 tests completed, 1 failed
BUILD FAILED in 36s
```

JUnit 报告里的断言信息：

```
theBodyAndTheSignatureCarryTheRunsOwnUnauthorized
org.junit.ComparisonFailure: expected:<[1]> but was:<[0]>
    at ...RunReportBuilderTest.kt:1173
```

（`UploadPermissionsTest` 4 个用例、`RunUploadPacketTest.thePacketForwardsThePermissionVerdict` 在红态
下也通过——它们不经过构建器的两处取值，正好说明这两条测试各自守的是哪一段。）

### 5.2 后绿

还原构建器后（此时分段任务已落定，`compileDebugKotlin` 通过）：

```
$ ./gradlew :app:compileDebugKotlin --console=plain --no-daemon --max-workers=2
BUILD SUCCESSFUL in 5s

$ ./gradlew :app:testDebugUnitTest --console=plain --no-daemon --max-workers=1 \
    --tests '...upload.UploadPermissionsTest' --tests '...upload.RunReportBuilderTest' \
    --tests '...upload.RunUploadPacketTest' --tests '...upload.RunUploadQueueTest'
BUILD SUCCESSFUL in 7s
```

逐类结果（`app/build/test-results/testDebugUnitTest/`）：

| 类 | 用例数 | 失败 | 错误 | 跳过 |
| --- | --- | --- | --- | --- |
| `RunReportBuilderTest` | 62 | 0 | 0 | 0 |
| `RunUploadPacketTest` | 18 | 0 | 0 | 0 |
| `RunUploadQueueTest` | 13 | 0 | 0 | 0 |
| `UploadPermissionsTest` | 4 | 0 | 0 | 0 |

（含新增的 `theBodyAndTheSignatureCarryTheRunsOwnUnauthorized`、`thePacketForwardsThePermissionVerdict`、
`thePermissionVerdictReachesTheBuiltPacket`。）

### 5.3 全量单测：本任务内未跑完

`./gradlew :app:testDebugUnitTest`（不带 `--tests`）两次未走到结论，原因都不是本任务：

1. Gradle daemon 跑全量时崩溃退出（`Gradle build daemon disappeared unexpectedly`）。
2. 以 `--no-daemon` 重跑时，`RunSessionControllerTest`
   `aServerClockCorrectionRewritesTheStartTimeButNotTheRawStamp`（`RunSessionControllerTest.kt:639`）
   在测试 worker 里自旋 13 分钟以上（线程栈停在那一行，CPU 100%），全量跑不到头。该文件属于会话
   控制器任务，本任务未触碰。

结论：**改动面已验证（编译 + 相关四类共 97 个用例全绿）；全量单测要等那个自旋用例修好后重跑**，
建议由最后收尾的任务统一跑一次 `./gradlew :app:testDebugUnitTest --console=plain`。

### 5.4 验收 grep

```
$ grep -n 'addProperty("unauthorized"\|"unauthorized" to' \
    client/app/src/main/java/com/campusrun/client/data/run/upload/RunReportBuilder.kt
1015:       "unauthorized" to input.unauthorized.toString(),
1314:       addProperty("unauthorized", input.unauthorized)
```

两处都引用 `input.unauthorized`，没有字面量 `0`。
