# 客户端真机端到端验收（2026-10-30）

**结论一句话：** 修掉 `NeteaseCipher` 的假阴性预检后，我们的客户端在真机 `0586D49041A00540` + 真实账号上冷启动自动登录成功，「老师」页 36 张卡片与 `GET api/v69/student/get/class` 的 `teacherResModels` 36 条逐一对上、「我的」页昵称/学院/校区/年级/教师门数全部与接口一致；但「我的」页有 3 个缺陷（学号位显示的是手机号、本学期里程取不到、姓名/uid 无处展示），本轮只记录不改。

---

## 1. 环境与构建

| 项 | 值 |
| --- | --- |
| 设备 | `0586D49041A00540` / Xiaomi 25032RP42C / Android 17 (sdk 37) / arm64-v8a / 页面 4096 |
| 包名 | `com.campusrun.client.debug`（原版 app `com.zjwh.android_wh_physicalfitness` 未触碰，其数据未读写） |
| 构建命令 | `cd client && ./build-with-sdk.sh assembleDebug -PSPORTS_WORLD_API_BASE_URL=https://run.gxapp.iydsj.com` |
| BuildConfig 校验 | 通过（脚本内置的 `BuildConfig.SPORTS_WORLD_API_BASE_URL` 断言没有失败） |
| 白盒 native | `whitebox native lib ABIs: arm64-v8a,armeabi-v7a` |

两个 APK，都装过：

| 用途 | 文件 | sha256 |
| --- | --- | --- |
| 修复前（06:58 构建，装机后失败） | `client/build/sdk-out/app-debug-sdk.apk` | `503358eb1f68e4fdf61fd453ad169b36b83d4593e19cd88e34333ec888abb614` |
| 修复后（本轮验收用的包，已装） | `client/build/sdk-out/app-debug-sdk.apk` | `905bcf495aadf9238aaf80e7dd8913a41793eac625398534cb790b6e9997b6c5` |

真机上 ATK 实测到的安装包也确实是修复后那个（`EndpointProbe` 环境文件自己记录了 `apkSha256=905bcf49…b6c5`）。

---

## 2. 本轮对产品代码的改动

按编排者的裁决，这是产品缺陷，在仓库 `client/` 里修，不是验证手段问题。

**改动 1：`client/app/src/main/java/com/campusrun/client/data/api/NeteaseCipher.kt`**

| 位置 | 改动 | 原因 |
| --- | --- | --- |
| `:79` | `create()` 变成 `createWithLoader { initialise(context) }` | 初始化不再预检，直接走真实加载 |
| `:82-101` | 原反射初始化整段抽成 `initialise()`，逻辑逐字未变 | 便于注入口 |
| `:67-78` | 删除 `nativeLibraryInstalled()`（列 `applicationInfo.nativeLibraryDir` 找 `*netseckit*`） | 该目录对 `extractNativeLibs=false` 的包在 Android 14+ 恒为空 →**必然假阴性**，把能加载的 SDK 直接毙掉 |
| `:104-106` | `missingLibraryMessage(abis, cause)` 改为「ABI + 失败原因 + 后果」一行 | 保留原来「把堆栈换成一行人话」的意图 |
| `:121-122` | `createWithLoader(load)`：`runCatching(load).onFailure(::logInitFailure).getOrNull()` | `UnsatisfiedLinkError`（含被 `InvocationTargetException` 包住的）一律降级为 `null`，不抛 |
| `:125-131` | `logInitFailure()` 自己 `runCatching` 包住 `Log` | JVM 单测里 `android.util.Log` 是 stub，日志不能变成崩溃点 |

**改动 2：`client/app/src/test/java/com/campusrun/client/data/api/NeteaseCipherLogTest.kt`**（6 个测试）

| 测试 | 断言 |
| --- | --- |
| `missingLibraryMessageNamesTheLibraryTheAbisTheCauseAndTheConsequence` | 一行日志含 `libnetseckit`、ABI 列表、失败原因、`headerSign disabled` |
| `missingLibraryMessageWorksWithoutACause` | 无 cause 时也有可读文案 |
| `anUnsatisfiedLinkErrorIsSwallowedAndReturnsNull` | 加载器抛 `UnsatisfiedLinkError` → 返回 `null`，不抛 |
| `anUnsatisfiedLinkErrorWrappedByReflectionIsAlsoSwallowed` | `InvocationTargetException(UnsatisfiedLinkError)` 同样降级 |
| `logInitFailureNeverThrows` | 打日志本身不抛 |
| `aSuccessfulLoaderResultIsReturnedUnchanged` | 成功路径原样返回实例 |

单测：`./gradlew :app:testDebugUnitTest` → `classes=29 tests=196 failures=0 errors=0 skipped=0`（基线 191，本轮 +5 净增）。

**为什么原来的预检一定是错的（证据）：**

```
$ adb -s 0586D49041A00540 shell dumpsys package com.campusrun.client.debug | grep -E "extractNativeLibs|primaryCpuAbi"
    extractNativeLibs=false
    primaryCpuAbi=arm64-v8a
$ adb shell ls /data/app/~~FY12…==/com.campusrun.client.debug-nL5…==/lib/arm64
total 6            # 0 个文件（修复前装机后）
# 原版 app 同样 extractNativeLibs=false，同目录同样 0 个文件：
$ adb shell ls /data/app/~~JmAa…==/com.zjwh.android_wh_physicalfitness-eLjf…==/lib/arm64
total 6
```

即：目录列表在**本机对任何 `extractNativeLibs=false` 的包都是空的**，跟库在不在无关。修复前 logcat：

```
W NeteaseCipher: libnetseckit not packaged for any of [arm64-v8a]; headerSign disabled, Live mode unavailable on this ABI
I AppContainer: headerSign unavailable
```

修复后：

```
I NeteaseCipher: whitebox ready=true
I AppContainer: headerSign enabled (whitebox SDK ready)
```

---

## 3. 登录链路逐步结果

冷启动（`session_store.xml` 已先删，`autologin.json` 与 `autologin.real.json` 字节相同，未做 cp）：

| 步骤 | 证据（logcat，已脱敏） | 结果 |
| --- | --- | --- |
| 白盒就绪 | `I NeteaseCipher: whitebox ready=true` | ✅ |
| `checkGeeUse` | `← 200 166ms body={"error":10000,"message":"成功","data":false}` | ✅ 返回 `false` → 需要滑块 |
| 滑块 | `GeeTestWeb: attempt=1 notch=266.3 … score=73.9` → `GeeTestWeb: solved; attempts=1` | ✅ 自动通过（1 次） |
| `geevalidate` | `← 200 238ms body={"error":10000,"message":"成功","data":""}` | ✅ |
| `login` | `← 200 189ms`，`data` 含 `token`（长度 36，未打印） | ✅ |
| 会话落盘 | `shared_prefs/session_store.xml`：存在，**单个 key `session`**；JSON 内 `token` 非空（`tokenLen=36`），`uid` 8 位数字 | ✅ |
| 建 Whm 后的首屏请求 | `user/info` 200/1027 B、`student/get/class` 200/26987 B、`recordssummary` 200/128 B | ✅ |

对比**修复前**的同一流程：所有请求都是 `← 200 … len=0 body=`（网关对无 `headerSign` 的请求回空体），UI 显示「登录失败 / 服务器返回了空响应」。所以那个空体不是契约问题，是缺签名被网关拦了。

滑块与登录共约 6.5 s（`07:09:47` 启动 → `07:09:53.87` login 200）。

---

## 4. 「我的」页验收表

页面文本用 `uiautomator dump` 取节点（截图未贴、dump 未提交）。

| 项 | 期望（接口真相） | 实际（页面） | 一致 | 证据 |
| --- | --- | --- | --- | --- |
| 昵称 | `v70390/user/info.nickname`（19 字符） | `***`（19 字符） | ✅ | dump：首卡标题 |
| 姓名 | `name`（3 字） | **未显示** | ❌ 缺 | dump 仅昵称 |
| 学院 | `depart`（8 字） | `**学院`，与接口一致 | ✅ | 首卡副行 `**校区 · **学院` |
| 校区 | `campusName`（11 字） | `**校区`，与接口一致 | ✅ | 同上 |
| 年级 | `enrollmentYear=2025` | `2025` | ✅ | 学号行前缀 |
| 学号位 | `username`（5 位学号） | **11 位手机号 `13****`** | ❌ 错 | `2025 · 13****` |
| 本学期里程 | `recordssummary {"sid":9617}` → `semesterDis=6168` m = **6.2 km** | **没有数字**，卡片显示「学期里程接口返回了空对象…契约可能已变」 | ❌ 取不到 | 见 §7 问题 2 |
| 本学期目标/进度 | `home/page.semesterInfoModel.semesterGoal=100000.0` m → 100 km，进度 6% | 无 | ❌ 缺（因上一条整卡空） | — |
| 绑定老师 | `myTeacher` 全 false | 「还没有绑定老师 / 绑定后才能开始定点跑」 | ✅ | dump |
| uid 是否被截断/为 null | `v70390.uid` / `v761.uid` 线上都是 **string** | 页面不展示 uid；`session_store` 内 `uid` 8 位完整，`homePageBaseUserInfo?uid=` 拼出的也是同一 8 位数 | ✅ 内部正确 | `SignPayload uid=***`、探针 `GET …/homePageBaseUserInfo?uid=14***`（8 位） |

---

## 5. 「老师」页验收表

| 项 | 期望（接口真相） | 实际（页面） | 一致 | 证据 |
| --- | --- | --- | --- | --- |
| 老师条数 | `teacherResModels` **36** 条 | 滚动收集到 **36** 张不同老师卡片 | ✅ | UI 滚动采样 12 轮，`unique=36` 后连续 3 轮不再增长 |
| 姓名 | 36 个 `teacherName` | 36 个不同名字（报告不抄写） | ✅ | 同上 |
| 学院/班级 | 每师 `classResModels[]`（全库 255 个班） | 卡片标题 = 首个班级名，下方班级 chip | ✅ 结构一致 | dump：`周三12节体适8班能中山` 等 |
| 当前绑定 | `myTeacher` 全 `false`、`myClass` 全 `false` | 「当前绑定：还没有绑定老师」，无「已绑定」标记 | ✅ 与设计一致 | dump：`'还没有绑定老师'` |
| 老师职称 | 无此字段 | 统一渲染常量「教师」 | ✅（有意降级，不编造） | `TeacherMapping.UNKNOWN_TITLE` |
| `campusId` | string（如 `"11942"`） | 未当 int 解析、未当校区名显示 | ✅ | `TeacherRepository.kt:63` `campus=` |
| 崩溃/空态 | — | 无崩溃、无空态误判 | ✅ | `RemoteTeacherRepository.loadTeachers()` 的 `rows.isEmpty()` 分支未触发 |

页面与接口**条数完全一致**（36 = 36）。

---

## 6. 字段对拍（页面 vs 接口 vs 实体）

接口真值取自本轮 `EndpointProbe`（6 个 case，生产拦截器栈，全部打码落盘）：

| 接口 | HTTP | bodyLen | 关键结构 |
| --- | --- | --- | --- |
| `GET api/v69/student/get/class` | 200 | 26987 | 36 师 / 255 班 / `myTeacher` true 0 / `myClass` true 0 / `campusId` 全 string |
| `GET api/v70390/user/info` | 200 | 1027 | 52 key；`uid`、`username`、`campusId` 均 **string** |
| `POST api/v55/…/recordssummary/semester {"sid":9617}` | 200 | 145 | `semesterDis=6168`，`semesterValidDis=6168`，`sname=2026-2027-1` |
| `POST api/v41/…/getPersonalSemesterInfo {}` | 200 | 175 | `sid=9617`，`semesterGoal=0`，`goalMethod=2` |
| `POST api/v77/home/page {}` | 200 | — | `semesterInfoModel.semesterGoal=100000.0`（米），`runModel.totalDis=6.168`（公里） |
| `POST api/v70230/runnings/records` | 200 | — | 多条，`totalDis` 为 float 米（6168.0…） |

对拍结论：

1. **`uid` / `username` 线上是 string，客户端实体是 Int** —— 本轮无实际损伤：Gson 把 `uid=<masked>` 读成 Int 成功，值 8 位未截断，`homePageBaseUserInfo?uid=` 拼出的与线上一致。但这是「恰好没炸」，不是契约正确（见问题 5）。
2. **`TeacherResModel.campusId` 是 string** —— 客户端本身按 `String?` 接，`TeacherMapping` 也不当 id 用，✅。
3. **老师列表 `myTeacher` 全 false** —— 客户端按设计显示「未绑定」，且不做「第一个老师 = 当前老师」的推断，✅（若日后要做 `choose/class`，绑定态只能靠自己维护，接口不告诉）。
4. **`recordssummary` 的 `sid` 语义**：`sid=0` 返回全零空对象，`sid=<当前学期>` 才返回 6168 —— 客户端仍发 `sid:0`（问题 2）。
5. **同一个目标值两处不一致**：`v41` 的 `semesterGoal=0`、`home/page` 的 `semesterGoal=100000.0`（米）—— 客户端 `fetchGoal()` 读的是 `v41`，拿到 0 会被 `takeIf { it > 0 }` 丢掉（问题 3）。

---

## 7. 问题清单与最小修复建议

### 问题 1（高，已修）`headerSign` 被自己的预检禁掉

- 文件：`client/app/src/main/java/com/campusrun/client/data/api/NeteaseCipher.kt`（原 `:113 nativeLibraryInstalled()`、原 `:72`）
- 现象：真机 `arm64-v8a` 上 `whitebox ready` 从不出现，所有接口 `200 + len=0`，UI「登录失败 / 服务器返回了空响应」。
- 进程：目录推测在 `extractNativeLibs=false` 的 Android 14+ 恒为空（原版 app 同样为空），与库是否存在无关。
- 处置：按编排者要求删掉预检，改为「直接加载 + catch `UnsatisfiedLinkError` + 一行日志 + 返回 null」，并补 6 个单测。**已修，本报告下文所有验收都跑在修复后的包上。**

### 问题 2（高，未修）本学期里程取不到：`recordssummary` 仍在发 `sid:0`

- 文件：`client/app/src/main/java/com/campusrun/client/data/profile/ProfileRepository.kt:213`（body `{"sid":0}`）与 `:221-224`（把空对象判成契约变更）
- 实测：`{"sid":0}` → `{"semesterDis":0,…,"sname":""}`（业务码 10000，不是错误）；`{"sid":9617}` → `semesterDis=6168`。
- 后果：「我的」页整张学期卡只显示错误文案，没有里程、没有目标、没有进度条。
- 最小修复：先取当前 `sid`（`POST api/v41/running/getPersonalSemesterInfo` 的 `sid`，或 `home/page.semesterInfoModel.sid`），再用它发 `recordssummary`；把 `semesterDis<=0 && sname==""` 的判定改成「`sid` 非当前学期」而不是「契约变了」。

### 问题 3（中，未修）目标值读错来源，进度条永远不出现

- 文件：`ProfileRepository.kt:243-264`（`fetchGoal()` 读 `v41.semesterGoal`，`takeIf { it > 0 }`）
- 实测：`v41.semesterGoal=0`、`goalMethod=2`；真目标只在 `v77/home/page.semesterInfoModel.semesterGoal=100000.0`（**米**）且 `goalMethod=0`。
- 后果：即使问题 2 修好，进度条与「目标 100 km」也不会出现。
- 最小修复：`fetchGoal()` 改打 `POST api/v77/home/page {}`，取 `semesterInfoModel.semesterGoal`（米 → 公里除以 1000），别再读 `v41`。

### 问题 4（中，未修）`username` 不是学号，学号位显示成手机号

- 文件：`client/app/src/main/java/com/campusrun/client/data/auth/RemoteAuthRepository.kt:150`（`studentNo = data.string("studentNo","stuNo","studentId","username")`）+ `ui/profile/ProfileScreen.kt:119`（`profileUser?.studentNo ?: user.studentNo`）
- 实测：`user/info.username` 是 **5 位学号**；但登录响应里没有 `studentNo`/`stuNo`/`studentId`，于是 `username` 兜底失败 → 落到 `credentials.account`（登录账号，11 位手机号）。
- 后果：首屏与「我的」页都把 11 位手机号当学号显示（`2025 · 13****`）。
- 最小修复：`ProfileMapping.fromUserInfo` 已经优先用 `user.username`（`ProfileRepository.kt:85`），问题只出在登录态兜底值：登录阶段不要用 `credentials.account` 填 `studentNo`，留空；`ProfileScreen` 在 `studentNo` 为空时整段不渲染，等 `user/info` 回来再显示。或把 `name`/`username` 加进登录响应解析的兜底链后再落 `SessionStore`。

### 问题 5（低，未修）`UserInfo.uid` 实体是 Int，线上是 string

- 文件：`client/app/src/main/java/com/campusrun/client/data/model/entity/Entities.kt:74`（`var uid: Int = 0`），`BaseUserInfoEntity.uid: Int`（`:98`）
- 本轮没有炸（8 位数字串能被 Gson 读成 Int，`homePageBaseUserInfo?uid=` 拼出来也对），但一旦服务端下发非纯数字或超 int 的 uid 就会 `NumberFormatException`。
- 最小修复：`uid` 改 `String?`，`SessionStore.uid` 保持 Int 前先 `toIntOrNull()`，查询参数改 `@Query("uid") uid: String`。

### 问题 6（低，未修）真实姓名会进 logcat，且 `studentNo` 没进脱敏表

- 文件：`client/app/src/main/java/com/campusrun/client/data/api/WireLogInterceptor.kt:23`（`body=${redacted.take(400)}`）+ `data/api/SensitiveLog.kt:6-21`（敏感 key 集合）
- 实测：`v70390/user/info` 的 `name`（真实姓名）在 logcat 里未打码；探针那边因为自己的 sensitiveKeys 含 `name` 才没漏。
- 最小修复：`SensitiveLog.sensitiveKeys` 增加 `"name"`、`"teacherName"`、`"className"`、`"telephone"`、`"psign"`、`"alias"`，并且 `WireLogInterceptor` 的 body 打印只保留长度或只打印 `error/message`。

### 问题 7（低，未修）跑步页拿不到跑区，页面直接显示 `HTTP 404: Not Found`

- 文件：`client/app/src/main/java/com/campusrun/client/data/api/ConfirmedEndpoints.kt:28`（`CAMPUS_ZONE_LIST = "api/v560/running/campusZoneList"`）
- 实测：同一构建对 `POST api/v560/running/campusZoneList` 返回 `404 {"status":404,…,"path":"/api/v560/running/campusZoneList"}`；`live-probe` 上一轮已把该 id 判成 absent（换 `v61101/campus/zonelist`）但代码还在打旧路径。
- 后果：跑步首页的 404 文案直接显示给用户。（不影响本轮「能拿到信息」的判定。）
- 最小修复：删掉这条常量并改打 `GET api/v61101/campus/zonelist?unid=`（已 confirmed，4 条），或至少把这行 404 吞成空态。

---

## 8. 证据与脱敏

- 探针产物（脱敏后）在设备 `/sdcard/Android/data/com.campusrun.client.debug/files/probe-out/20261030-071235/`：`00-environment`、`01-e2e-class-full`（26 987 B）、`02-e2e-user-info`、`03-e2e-summary-sid9617`、`04-e2e-personal-semester`、`05-e2e-home-page`、`06-e2e-records`。
- 本报告所有数字（36 师 / 255 班 / 6168 m / 100000 m / 52 字段 / tokenLen=36 / uid 8 位）都来自上述文件与 `uiautomator dump` 节点，没有一条是估算。
- 未贴截图；`uiautomator dump` 原始 XML 未入库（其中的真实姓名在与本报告不一致时以本报告的 `姓**` 为准）。
- 页面节点里出现的真实姓名/手机号，本报告已替换为 `**`；接口里的姓名只写长度。

## 9. 未做 / 限制

- 断网、关定位、弱网等异常场景本轮未测（任务书明确不要求）。
- 老师「绑定/解绑」是写操作，未测（body 仍是 TODO）。
- `WireLogInterceptor` 只打 body 前 400 字符，所以 logcat 里的 `get/class` 只能看到第一个老师；36 条的对拍是靠 `EndpointProbe` 的完整响应 + UI 滚动计数完成的。
- 原版 app `com.zjwh.android_wh_physicalfitness` 只读了 `dumpsys`/目录元数据，未启动、未读其数据。
