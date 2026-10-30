# 跑步门禁修复：老师绑定从「前置条件」降为「成绩归属」— 2026-10-30

> **边界**：只改 `client/` 产品代码与单测，只跑 `./gradlew :app:testDebugUnitTest`。
> **没碰设备**（无 adb / 无安装 / 无起跑）；**没改** `data/api/EndpointProbe.kt`、`data/api/NeteaseCipher.kt`；
> **没改** `docs/`、`analysis/`（本文件除外）；**没 git commit**。
> 绑定仍是写接口，本轮**没有**实现 `choose/class` 调用，老师页保持只读 + 现有绑定入口。

---

## 0. 一句话结论

「老师绑定」不再是起跑门槛：未绑定 / `quitClass=1` 时「开始跑步」照常可点，只在按钮上方多一行可忽略提示；
`quitClass` 从 `entity.TeaClassResModel` 解析成 `TeacherBindingStatus` 并进入跑步页与老师页 UI；
全量单测 **286 tests / 0 failures / 0 errors**。

---

## 1. 改动（文件:行 → 测试名）

### 1.1 新增状态模型（`quitClass` 从「解析了但没人读」变成可解释的状态）

| 位置 | 改动 | 测试 |
| --- | --- | --- |
| `client/app/src/main/java/com/campusrun/client/data/model/Models.kt:52-75` | 新增 `TeacherBindingStatus(quitClass: Boolean, semesterName: String?)`，`sentence()` 产出「本学期课程已退出（2026-2027-1），成绩不会记录」，无学期名时省略括号 | `RemoteTeacherRepositoryTest.quitSemesterIsParsedIntoTheBindingStatusAndLeavesNoCurrentBinding` |

### 1.2 仓储层：`quitClass` 解析 + 一次读、两处用

| 位置 | 改动 | 测试 |
| --- | --- | --- |
| `data/teacher/TeacherRepository.kt:28` | 新增 `bindingStatus()`，默认实现返回 `NONE`（Demo/测试无需改动） | — |
| `data/teacher/RemoteTeacherRepository.kt:45-68` | 私有 `TeacherBinding(teachers, status)` 缓存一次 `student/get/class`；`currentBinding()` 与 `bindingStatus()` 共用 | 同上 |
| `data/teacher/RemoteTeacherRepository.kt:163-168` | `quitClass = model.quitClass == 1`、`semesterName` 去空白后入 `TeacherBindingStatus` | 同上 |
| `data/teacher/DemoTeacherRepository.kt:99-101` | Demo 覆盖 `bindingStatus()` → `NONE`（没有学期概念） | — |

`currentBinding()` 的语义没变，只是写清楚了：**只有 `isBound`（即服务端 `myTeacher == true`）的那一位才是当前绑定**，全 false → `null`。

### 1.3 跑步 ViewModel：删掉硬门禁 + 可忽略提示

| 位置 | 改动 | 测试 |
| --- | --- | --- |
| `ui/run/RunViewModel.kt:258-263` | **删除** `startRun()` 里的 `if (teacher == null) { emit("先在「老师」页绑定一位老师"); return }` | `RunViewModelTest.runStartsWithoutTeacherAndOnlyCarriesANote` |
| `ui/run/RunViewModel.kt:79` | `RunUiState.teacherBinding: TeacherBindingStatus`（只用于提示行） | `RunViewModelTest.quitClassIsANoteAndNeverABlockReason` |
| `ui/run/RunViewModel.kt:125,133-141` | `refreshTeacherBinding()`：init 里拉一次状态，失败静默保留 `NONE`（提示是锦上添花，不构成错误） | 同上 |
| `ui/run/RunViewModel.kt:573` | `UNBOUND_NOTE = "未绑定老师，本次成绩不会记入课程"` | `runStartsWithoutTeacherAndOnlyCarriesANote` |
| `ui/run/RunViewModel.kt:594-595` | `blockReason(state): String?` = `canStart ? null : noStartMessage`（把「能不能起跑」收成一个可断言的出口） | 三个新测试都断言 `blockReason == null` |
| `ui/run/RunViewModel.kt:604-608` | `bindingNote(state, teacher)`：已绑定 → `null`；未绑定且 `quitClass` → 退课句；否则未绑定句 | `quitClassIsANoteAndNeverABlockReason`、`bindingATeacherClearsTheNoteWithoutChangingCanStart` |

`canStart()` 本身**没有**老师维度（原本就没有），所以「未绑定 → `canStart==true`、`blockReason==null`」成立的前提是点位/权限链路正常——单测用既有的 `FakeCheckpointRepository` + 已授权 + 有定位点覆盖这一前提。

### 1.4 跑步页 UI：按钮不再被替换

| 位置 | 改动 | 测试 |
| --- | --- | --- |
| `ui/run/RunScreen.kt:555-586` | IDLE 分支**始终**渲染 `run_start`（`enabled = canStart`）；未绑定/退课时在其**上方**渲染一行 `teacher_note` + 一个小的「去绑定」`TextButton`（`bind_teacher_cta` 保留 tag） | 单测覆盖 `bindingNote()`；UI 组合未跑 instrumentation（本轮只跑 unit test） |

被删掉的旧分支：`if (teacher == null) { Text("先绑定一位老师才能开始。") + Button("去绑定老师") } else { run_start }`——`run_start` 在这个分支里根本不渲染，这是真机「点不到开始」的直接原因。

### 1.5 老师页：把判断依据写明 + 退课说明（仍只读）

| 位置 | 改动 | 测试 |
| --- | --- | --- |
| `ui/teacher/TeacherScreen.kt:116-119` | 「当前绑定」下加一行判定依据：「以服务端标记「我的老师」的那一位为准；全部未标记时视为尚未绑定。」（`binding_criterion`） | — |
| `ui/teacher/TeacherScreen.kt:140-153` | 空态文案改为「尚未绑定老师」；`quitClass=1` 时追加「本学期课程已退出（…），成绩不会记录。绑定后成绩才能记入课程。」（`quit_class_note`） | `TeacherViewModelTest.aQuitSemesterIsExposedAsANoteOnTheTeacherPage` |
| `ui/teacher/TeacherViewModel.kt:36` | `TeacherUiState.binding: TeacherBindingStatus` | 同上 |
| `ui/teacher/TeacherViewModel.kt:73-95` | `reload()` 顺带读 `bindingStatus()`；该读取失败**不**把老师列表变成错误页（`getOrNull() ?: NONE`） | `TeacherViewModelTest.aFailedStatusReadKeepsTheListReadableAndFallsBackToNoNote` |
| `ui/teacher/TeacherScreen.kt:103` | 页头副标题改为「绑定老师决定成绩记到哪位老师名下，不影响能否跑步。」 | — |
| `ui/teacher/TeacherScreen.kt:237` | 解绑对话框改为「解绑后本次成绩不会记入课程，跑步本身不受影响。」 | — |

绑定接口调用路径（`bind()` / `unbind()`）**未改动**，老师页的绑定入口、空态、卡片都保留。

### 1.6 其他把绑定讲成门槛的文案

| 位置 | 改动 | 测试 |
| --- | --- | --- |
| `ui/profile/ProfileScreen.kt:205` | 未绑定时的副文案从「绑定后才能开始定点跑」改成「未绑定：本次成绩不会记入课程」 | — |

---

## 2. 原本是硬门禁的地方（grep 结果）

搜索词：`currentBinding` / `hasTeacher` / `去绑定` / `boundTeacher` / `isBound` / `quitClass` / `绑定后才能` / `先绑定一位老师`。

| # | 位置 | 原行为 | 判定 |
| --- | --- | --- | --- |
| 1 | `RunViewModel.startRun()`（原 :230-236） | 未绑定 → `emit("先在「老师」页绑定一位老师")` 并 **return**，起跑被拒 | **真门禁**，已删 |
| 2 | `RunScreen.RunControls` IDLE 分支（原 :556-591） | `teacher == null` → **整个换成**「先绑定一位老师才能开始。」+「去绑定老师」，`run_start` 不渲染 | **真门禁**，改为提示行 + 常驻按钮 |
| 3 | `ProfileScreen` 未绑定副文案「绑定后才能开始定点跑」 | 只是文案，但把绑定描述成前置条件 | 文案，已改 |
| 4 | `TeacherScreen` 解绑对话框「解绑后需要重新选择一位老师才能开始定点跑」 | 同上 | 文案，已改 |
| 5 | `TeacherViewModel.reload()` / `RemoteTeacherRepository.currentBinding()`（`firstOrNull { it.isBound }`） | 不是门禁，是「当前绑定」的唯一判定；全 false → null 本身正确 | 保留，语义写进注释与 UI 判定依据行 |
| 6 | `RunScreen.subtitle()`（:911） | `teacher == null → "… · 还没有绑定老师"` | 页眉状态描述，不是门禁；保留 |
| 7 | `TeacherScreen.TeacherCard(isBound=…)` / `BoundTeacherCard` | 卡片高亮/当前绑定标，不是门禁 | 保留 |
| 8 | `entity.TeaClassResModel.quitClass`（`Entities.kt:148`） | 解析了但**没有任何代码读**，UI 看不见「已退课」 | 已接入 `TeacherBindingStatus` |

除 #1、#2 外，其余都不是阻断路径。

---

## 3. 测试

命令（只此一条，未碰设备）：

```sh
cd client && ./gradlew :app:testDebugUnitTest
# BUILD SUCCESSFUL
# tests=286 failures=0 errors=0 skipped=0   （41 个 XML，聚合自 app/build/test-results/testDebugUnitTest/）
```

新增/改写的用例：

| 测试 | 断言要点 |
| --- | --- |
| `RunViewModelTest.runStartsWithoutTeacherAndOnlyCarriesANote` | 未绑定 + 链路正常 → `canStart==true`、`blockReason==null`、`bindingNote==UNBOUND_NOTE`；`startRun()` 真的进入 `RUNNING`，且事件里**没有**任何「老师」拦截 |
| `RunViewModelTest.quitClassIsANoteAndNeverABlockReason` | `quitClass=true` 解析进 `uiState.teacherBinding`；`canStart==true`、`blockReason==null`；提示句为「本学期课程已退出（2026-2027-1），成绩不会记录」；仍能起跑 |
| `RunViewModelTest.bindingATeacherClearsTheNoteWithoutChangingCanStart` | 同状态下 `teacher=null` 有提示、`teacher!=null` 提示消失，`canStart` 两次都为 true |
| `RemoteTeacherRepositoryTest.quitSemesterIsParsedIntoTheBindingStatusAndLeavesNoCurrentBinding` | 真机那 26987 B 响应的形状（`quitClass:1` + 全 `myTeacher:false`）→ `quitClass` 解析为 true、`currentBinding()==null`、`search("")` 仍返回 2 位候选 |
| `RemoteTeacherRepositoryTest.theOnlyMyTeacherRowIsTheCurrentBinding` | `myTeacher:true` 的那一位就是当前绑定；`quitClass=0` 时 `sentence()==null` |
| `TeacherViewModelTest.aQuitSemesterIsExposedAsANoteOnTheTeacherPage` | 老师页 `boundTeacher==null` + `binding.quitClass==true` + 退课句可读 |
| `TeacherViewModelTest.aFailedStatusReadKeepsTheListReadableAndFallsBackToNoNote` | 状态读取失败不掉整页，回退到无提示 |
| 删除 | `RunViewModelTest.runDoesNotStartWithoutTeacher`（它断言的正是被判定为产品逻辑错误的旧行为，已由 `runStartsWithoutTeacherAndOnlyCarriesANote` 取代） |

测试夹具新增 `RunViewModelTest.FakeBindingStatusRepository`：只实现 `bindingStatus()`，`bind/unbind/search` 直接 `error(...)`——跑步页一旦回退成「调写接口/查老师」就会立刻炸测试。

---

## 4. 未做 / 待验证

1. **未在真机上验证**（本轮约束：不碰设备）。下次装机验收看两点：`uiautomator` 里 IDLE 页应同时存在 `run_start` 与（`quitClass=1` 时）`teacher_note`；点「开始跑步」应进入 `RUNNING` 而不是弹「先去绑定」。
2. **绑定写接口仍未实现**：`choose/class` 请求体还是 `TODO(api)` 推断体（`RemoteTeacherRepository.kt:87-94` 原注释），老师页的绑定按钮会打到这条未确认的路径——本轮按要求保持只读语义、未改动。
3. `teacherRepository` 在 `RunViewModel` 里是**可空**参数（`null` 时只拿不到退课提示），这样纯 UI/状态机单测不必构造仓储；`factory()` 已接 `container.teacherRepository`。
