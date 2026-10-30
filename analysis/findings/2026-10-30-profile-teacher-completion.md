# 「个人信息」与「老师信息」读取链补完（客户端，2026-10-30）

**一句话：** 本轮把 10-30 真机验收列出的三处「我的」页缺陷（本学期里程取不到、姓名/uid 无处展示、学号位）从
**代码**层面补齐并加了 24 条单测；老师页的写接口按裁定在**仓库层**锁死（任何调用在构造请求之前就返回「未开放」），
读侧保留 36 张卡片；所有改动只经过 `./gradlew` 与单测验收，**没有接触真机**。

> 说明：本轮未新增 live 探针。文中的端点事实全部来自既有的真机证据
> `analysis/findings/2026-10-30-live-probe.md` 与 `2026-10-30-client-live-e2e.md`；
> 凡是「按线上响应形状推断、尚未在真机上重放」的结论，都在下文标了 **静态推断**。

---

## 0. 结论与验收

| 项 | 结果 |
| --- | --- |
| 单测（本轮范围，最后一次干净跑） | `cd client && ./gradlew :app:testDebugUnitTest --console=plain`（筛 `data.profile.* + data.teacher.* + ui.profile.* + ui.teacher.*`）→ **BUILD SUCCESSFUL**，`2026-10-30 17:55:36 CST`：**10 classes / 66 tests / 0 failures / 0 errors / 0 skipped** |
| 单测（全量，参考） | `2026-10-30 17:33:20 CST` 的 43 个结果文件合计 **43 classes / 320 tests / 0 failures**；那次全量之后另一位 worker 仍在改 `ui/run/`，之后的全量跑会与其抢编译/进程（见 §5.2），因此**以本轮范围那 66 条为准** |
| 真机 | **未跑**（任务硬约束 1）。含 Compose UI 的视觉变化只由 `compileDebugKotlin` + 单测覆盖，没有截图验收 |
| 写接口 | `v67/student/choose/class`、`v43/student/cancel/class` **零调用**，由 `TeacherReadOnlyTest` 计数断言 |
| 脱敏 | 新增的 UI 文案只显示 `uid 14****09` 形式的掩码；错误文案只带 HTTP 状态码，**不带错误响应体** |

---

## 1. 问题 2：本学期里程取不到（复现与修复）

### 1.1 复现结论：当前 `ProfileRepository` 已不是 e2e 报告描述的那一版

`2026-10-30-client-live-e2e.md` §7 问题 2/3 指向的是 `ProfileRepository.kt:213`「仍在发 `{"sid":0}`」与
`:243-264 fetchGoal()`。本轮读实际文件确认（`client/` 整个目录在 `HEAD` 里是未跟踪的，所以只能以工作区为准）：
**那两处已经不存在**——现版本已经是
「home/page 取 sid → v41 兜底 → 用真 sid 发 recordssummary」，并且目标值只从 `home/page.semesterInfoModel`
（米）读。`ProfileSemesterRepositoryTest` 的 8 条测试就是钉这一套的。

因此本轮**不是**再修一次同一个 bug，而是找出「三级 fallback 仍会让卡片刻空白」的剩余路径：

| 剩余缺陷 | 位置（改前） | 真机上的表现 |
| --- | --- | --- |
| `fetchHomeSemester()` / `fetchPersonalSemester()` 把**所有**异常吞成 `null` | `ProfileRepository.kt:314-348`（改前） | home/page 500 时页面只说「没有拿到当前学期的 sid」，读者不知道是**哪个接口**失败 |
| `fetchRunSummary()` 的异常直接上抛，消息来自 `ApiEnvelopes`（可能含错误响应体前 240 字节） | 改前 `:258` | 卡片上可能出现一段服务端错误体，且没有「重试」 |
| 空数据与接口失败共用一个措辞 | 改前 `:240,:267` | 「没有跑步记录」和「接口挂了」看起来一样 |

### 1.2 改动

| 文件:行（改后） | 改动 |
| --- | --- |
| `ProfileRepository.kt:176-196` | 新增 `SemesterMessages`：`noSemesterId(detail)` / `noRecords(label)` / `summaryFailed(label, detail)`，把「哪条接口、下一步点哪」写成可单测的纯函数；`describeFailure` 委托给 `ApiErrorText.forEndpoint` |
| `client/app/src/main/java/com/campusrun/client/data/api/ApiErrorText.kt:34-54` | 新增 `ApiErrorText.forEndpoint(endpoint, error)`：`v77/home/page ← HTTP 500`。**HTTP 失败只输出状态码**，不吃 `ApiEnvelopes` 里那段响应体（`ProfileScreen` 会把它直接渲染给用户，而错误体可能回显账号字段） |
| `ProfileRepository.kt:380-403` | `fetchSemesterContext()` 改为收集 `notes`：home/page 与 v41 各自失败时把**端点名 + 原因**拼进异常文案，最后抛 `noSemesterId(...)` |
| `ProfileRepository.kt:405-473` | `fetchHomeSemester` / `fetchPersonalSemester` 接受 `MutableList<String> notes`，把「没有这一层、为什么没有」逐条记下（仍然逐层降级，不因一层失败就整体报错） |
| `ProfileRepository.kt:348-378` | `fetchRunSummary()` 单独 try/catch：`recordssummary` 失败 → `summaryFailed(...)`（含 `v55/runnings/recordssummary/semester ← HTTP 502` 与「点「刷新」重试」） |

**不伪造数字的约束如何保证：** `ProfileSnapshot.semester` 只在 `ProfileMapping.semester(info, …)` 成功时非空；
`fetchRunSummary` 对全零对象返回 `null` 并转成 `noRecords(...)`，而不是 `0.0 km`。

### 1.3 端点的证据等级

| 事实 | 等级 | 出处 |
| --- | --- | --- |
| `{"sid":0}` → 全零对象；`{"sid":9617}` → `semesterDis=6168` | **live**（真机 200/10000，`060008/01-p6b-record-summary-sid9617`） | `2026-10-30-live-probe.md` §6 |
| `home/page.semesterInfoModel.semesterGoal` 是**米**的 float（100000.0）且 `sid=9617` | **live** | 同上 §12 |
| `v41.getPersonalSemesterInfo` 的 `semesterGoal` 恒 0、body 被忽略 | **live** | 同上 §7 |
| 三级 fallback 的**顺序**（home/page → v41 → recordssummary） | 静态推断（客户端设计）+ live 支撑每一级本身 | 本文件 §1.2 |

---

## 2. 问题「我的」页信息完整性

### 2.1 改动

| 文件:行（改后） | 改动 |
| --- | --- |
| `ProfileRepository.kt:45-55` | `ProfileUser` 增加 `realName`、`uid`（两者都可空） |
| `ProfileRepository.kt:104-131` | `ProfileMapping.fromUserInfo` / `fromBaseUserInfo` 映射 `UserInfo.name → realName`、`UserInfo.uid`（线上是 **string**）→ `uid`；base 实体同样带 `uid` |
| `ProfileRepository.kt:230-259` | `load()` 的 user 兜底链：`user/info` → `homePageBaseUserInfo` → 本机会话；**uid 再兜一层 `sessionStore.uid`**（`AppContainer` 注入 `uid()`），保证 user/info 失败时「uid 无处展示」也不再成立 |
| `client/app/src/main/java/com/campusrun/client/data/AppContainer.kt:154-186` | `profileRepository(...)` 新注入 `teacherCount`：`teacherRepository.search("")` → `TeacherCount(total, bound)`。**与老师页共用同一个缓存读**，不额外再打一次 `get/class` |
| `client/app/src/main/java/com/campusrun/client/ui/profile/ProfileIdentity.kt:20-49` | 新增 `identityLine(realName, displayName, uid)` 与 `maskUid(uid)`：昵称就是真名时不重复打印；uid 只以 `14****09` 出现 |
| `client/app/src/main/java/com/campusrun/client/ui/profile/ProfileScreen.kt:79-140` | 首卡标题下新增「姓名 · uid」行（`testTag("profile_identity")`） |
| `ProfileScreen.kt:274-353` | 新增「资料」卡：学院 / 校区 / 年级 / 学号 / uid（掩码）逐行渲染，**有值才渲染**；`user/info` 失败时在卡底显示 `user_error`（不吞异常）。学号缺失 → 该行整段不渲染（保留原行为），账号手机号**永不**进入学号位 |
| `ProfileScreen.kt:355-411` | 老师卡副行改为「共 N 位可选老师 · 已绑定 M 位」；`get/class` 失败时该位置显示端点与重试提示（`teacher_error`） |

### 2.2 逐项对照（验收表 §4 的三处缺陷）

| 验收项 | 改前 | 改后 | 证据等级 |
| --- | --- | --- | --- |
| 姓名 | 未显示 | 昵称 ≠ 姓名时在副行显示 `name`；相等时不重复 | **live**（`user/info.name` 3 字，`username` 5 位，见 e2e §6） |
| uid | 不展示 | `uid 14****09`（掩码） | **live**（`v70390.uid` 是 string，e2e §6.1） |
| 学院/校区 | 已正确 | 不变（迁入「资料」卡） | **live** |
| 年级 | 已正确 | 不变 | **live** |
| 学号 | 手机号 | 缺失即不渲染 | **live**（e2e 问题 4） |
| 教师门数 | 不展示 | 「共 36 位可选老师 · 已绑定 0 位」 | **live**（36 条、`myTeacher` 全 false，e2e §5） |

---

## 3. 老师页：36 张卡片 + 写接口锁死

### 3.1 改动

| 文件:行（改后） | 改动 |
| --- | --- |
| `client/app/src/main/java/com/campusrun/client/data/teacher/RemoteTeacherRepository.kt:103-119` | `writesEnabled = false`、`writesDisabledReason = BINDING_UNAVAILABLE`；`bind()` / `unbind()` **在方法体第一行**返回失败，不做 `cid`/`mid` 检查、不拼 body、不调 `chooseStudentClass`/`cancelStudentClass` |
| `RemoteTeacherRepository.kt:121-137` | 原推断 body 抽成 `chooseClassBody(teacher)`（`internal`，仅单测钉形状，**无人调用**），日后拿到抓包只需删掉早退 |
| `RemoteTeacherRepository.kt:145-179` | 读路径：失败**不缓存**（`load()` 只在成功时写 `cached`），所以「重试」会真的重发；失败文案经 `readFailure()` 带上端点名与 HTTP 状态；业务拒绝（`error != 10000`）单独标成「业务错误：<服务端 message>」 |
| `client/app/src/main/java/com/campusrun/client/data/teacher/TeacherRepository.kt:33-46` | 接口新增 `writesEnabled` / `writesDisabledReason`（默认 `true` / `null`，demo 实现不受影响） |
| `client/app/src/main/java/com/campusrun/client/ui/teacher/TeacherViewModel.kt:42-46,68-74,126-140,160-172` | UI 状态暴露 `writesEnabled`；`bindSelected()` / `unbind()` 在**仓库之前**就拦截并发一条事件（原因文案），不产生「已绑定」的假成功 |
| `client/app/src/main/java/com/campusrun/client/ui/teacher/TeacherScreen.kt:160-172,265-284` | 「当前绑定」卡下方新增 `writes_disabled_notice`：**可见但禁用**的按钮 + 原因文案；不静默隐藏 |
| `TeacherScreen.kt:284-336` | 已绑定卡的「解绑」按钮：`enabled = writesEnabled && !isUnbinding`，文字变成「未开放」 |
| `TeacherScreen.kt:420-478` | 底部 BindBar：按钮禁用、标签「未开放」、副行换成 `bind_disabled_reason`（完整原因） |

卡片数据本身**未改**：36 张卡片仍由 `TeacherMapping.teachers()` 从 `teacherResModels`（`mid`/`teacherName`/`classResModels[]`）生成，
`campusId` 不当名字、职称固定「教师」、评分/次数保持 0（不编造）。

### 3.2 写接口零调用的保证方式

`TeacherReadOnlyTest` 用一个计数 API：
`bind()` / `unbind()` 返回失败且 `chooseCalls == 0 && cancelCalls == 0`；
`chooseClassBody()` 只断言字段集合 `{cid, mid, className, teacherName}` 与取值，不发送。
这不是「注释说别调」，而是**调用计数断言**。

### 3.3 证据等级

| 事实 | 等级 |
| --- | --- |
| `get/class` → `TeaClassResModel{teacherResModels[], quitClass, semesterName}`，36 师/255 班 | **live**（e2e §5/§6） |
| `choose/class` 的 body 形状 | **静态推断**（`ChooseCourseEvt(cid, className, mid, teacherName)`），从未抓包 → 因此锁死 |
| `cancel/class` 的 body | **未知**（dex 里无请求体）→ 因此锁死 |

---

## 4. 失败降级：每个端点都能说清「哪条失败、可不可重试」

| 端点 | 失败时的用户可见文案 | 代码位置 |
| --- | --- | --- |
| `v70390/user/info` + `v76/user/homePageBaseUserInfo` 都失败 | `用户信息读取失败：v70390/user/info ← HTTP 401；回退 v76/user/homePageBaseUserInfo 也失败：… 。点「刷新」重试。`（`profile_details` 卡内 `user_error`） | `ProfileRepository.kt:261-306` |
| 两级都拿不到 `sid` | `没有查到当前学期的 sid：v77/home/page ← HTTP 500；v41/running/getPersonalSemesterInfo ← HTTP 503。… 点「刷新」重试。` | `ProfileRepository.kt:380-403` |
| `v55/recordssummary/semester` 失败 | `本学期（2026-2027-1）的里程没有读到：v55/runnings/recordssummary/semester ← HTTP 502。点「刷新」重试。` + 卡内「重试」按钮 | `ProfileRepository.kt:348-378`、`ProfileScreen.kt:438-449` |
| 该学期确实没有记录 | `本学期（2026-2027-1）还没有跑步记录：… 返回的是空数据，没有里程可显示。`（不再是「契约可能已变」） | `ProfileRepository.kt:181-187` |
| `v69/student/get/class` 失败 | 老师页 `ErrorState`（原文 + 重试）；「我的」页老师卡显示 `v69/student/get/class ← HTTP 500。老师门数暂时读不到，点「刷新」重试。` | `RemoteTeacherRepository.kt:149-179`、`ProfileRepository.kt:246-252` |
| 整体 `load()` 抛错（不该发生） | `个人信息加载失败：v70390/user/info ← …。点「刷新」重试。`，页面渲染 `ErrorState` + 重试 | `ProfileRepository.kt:230-259`、`ProfileScreen.kt:196-206` |

没有任何一条路径是「空白页」或「静默吞异常」：每条失败都落在某个可见的 `Text`/`ErrorState` 上，并且都带重试入口。

---

## 5. 测试

`cd client && ./gradlew :app:testDebugUnitTest --console=plain --tests "com.campusrun.client.data.profile.*"
--tests "com.campusrun.client.data.teacher.*" --tests "com.campusrun.client.ui.profile.*"
--tests "com.campusrun.client.ui.teacher.*"` → **BUILD SUCCESSFUL**，
`2026-10-30 17:55:36 CST`：**10 classes / 66 tests / 0 failures / 0 errors / 0 skipped**。
早先一次全量跑（`17:33:20 CST`）是 43 classes / 320 tests / 0 failures；那次之后 `ui/run/` 还在被改，全量跑不再稳定，
所以本报告以 66 条为准（`ui/run` 不在本任务范围）。

### 5.1 本轮新增（24 条）

| 测试类 | 条数 | 钉住的东西 |
| --- | --- | --- |
| `data/profile/ProfileDegradationTest.kt`（新） | 7 | 两层学期源同时失败时**两条端点名都出现**、`HTTP 500/503`、其余卡片不受影响；`recordssummary` 失败时不伪造里程且**错误响应体不进文案**；user 双层失败仍保留会话身份且**会话 uid 仍展示**；老师门数来自共享读、失败时不显示 0；没有老师源时既无计数也无错误 |
| `data/teacher/TeacherReadOnlyTest.kt`（新） | 9 | `bind`/`unbind` 零请求（计数断言）；`writesEnabled=false`；推断 body 形状；读失败带端点名 + 可重试；**业务拒绝保留服务端原话**；**读失败不缓存**（第二次真的重发并成功）；成功读被缓存（切 tab 不重发）；空 `teacherResModels` 有话说 |
| `ui/profile/ProfileIdentityTest.kt`（+4） | 4 | 「姓名 · uid 掩码」拼接、昵称=真名不重复、无值不出行、各种长度 uid 的掩码 |
| `data/profile/ProfileMappingTest.kt`（+3） | 3 | `name → realName`、`uid` 按 string 读（base 实体同样）、uid 缺失时保留会话值 |
| `ui/teacher/TeacherViewModelTest.kt`（+1） | 1 | 只读模式下 bind/unbind 不发送、不产生假成功、事件里给出原因 |

合计 **+24**（7 + 9 + 4 + 3 + 1）。

> 新增测试里的 live 形状（`{"sid":9617,…}`、`semesterDis=6168`、`semesterGoal=100000.0`、36 条 `teacherResModels`、
> `uid` 为 string）全部取自 10-30 的探针产物，测试里已脱敏。

### 5.2 关于并发跑测试的说明（按协调者的提醒）

同一 worktree 里还有另一个 worker 在跑 `./gradlew`（验「放弃本次跑步」）。本轮实测到两次
`Process 'Gradle Test Executor' finished with non-zero exit value 137/143`——发生在对方正在改
`ui/run/RunScreen.kt`（`No parameter with name 'sequential'`、`Unresolved reference 'SEQUENCE_HINT'`）
与 `ui/run/CampusMap.kt` 的中间态；等对方编译恢复后重跑即 `BUILD SUCCESSFUL`。
本轮**没有**删 `.gradle` 锁、没有反复起 `--no-daemon`。上面两个数是两次独立跑的结果，
`ui/run/*` 的条数属于对方的改动，仅作全量参考。

---

## 6. 没做的事 / 已知限制

- **没有真机验收**（硬约束）：Compose 层的视觉变化（`profile_identity`、`profile_details`、`writes_disabled_notice`、
  `bind_disabled_reason` 等 testTag）只经编译与纯函数单测覆盖，没有截图。
- **没碰** `client/README.md` 与任何 `docs/`（协调者的提醒；`analysis/findings/2026-10-30-deliverable-audit.md`
  的 P0/P1/P2 由各自的 owner 处理）。本轮唯一新写的非代码文件就是这份报告。
- **`ui/run/` 与 `data/run/`、`data/location/` 未触碰**（另一位 worker 正在改）。
- **`EndpointProbe.kt` / `NeteaseCipher.kt` 未改**（硬约束 6）。
- `profileRepository()` 现在把 `TeacherRepository` 的读接进来：**首次进入「我的」页会顺带触发一次 `get/class`**
  （与老师页共用缓存，之后不再重发）。如果希望「我的」页完全不依赖教师接口，把 `AppContainer.kt:170-181`
  的 `teacherCount` 参数去掉即可，页面会整行省略。
- 老师页的「未开放」状态是**仓库层**的：等写接口抓包确认后，删掉 `RemoteTeacherRepository.bind/unbind` 的早退、
  把 `writesEnabled` 改回 `true` 即可恢复按钮，UI 不用动。
- `2026-10-30-client-live-e2e.md` 里问题 5（uid 实体 Int）已在此之前修好（`Entities.kt` 的 `uid: String?`），本轮未再改。
