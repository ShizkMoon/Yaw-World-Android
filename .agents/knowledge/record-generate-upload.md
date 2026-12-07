---
name: record-generate-upload
description: 模拟页生成只画不写、上传在内存里直接发不落盘（失败弹窗报错+5s冷却重新上传，成功置灰+系统Toast；页面无常驻状态行）；轨迹来自 simulator 仓库自带的 JNI 入口 NativeSimulator.simRun（独立的 libsimulator.so），配速步频由拟真模型给出、超 mod 规则带红标禁上传；目标里程滑杆边界随 mod 规则带收缩、默认拉满；模拟页忽视定位；roads 有无决定 mod 模式还是退化模式；输入一变预览失效
updated: 2026-12-07
---

# 模拟页生成与上传是两个点击

模拟页（`ui/simulator/`，2026-12-06 由 `ui/record/` 改名；启动默认页 2026-12-06 改回实跑页 `startDestination = Routes.RUN`）的「生成并上传」拆成两个按钮：左「生成」（预览后变「重新生成」）、右「上传」。**生成只把轨迹画在页面地图上，不碰 `TrackStore`、不发业务请求**；`upload()` 把这条记录放进内存直接发送，不落盘、不进上传队列（2026-12-07 用户口径：模拟记录用之即弃）。

状态机六态：`IDLE / GENERATING / PREVIEWED / SENDING / SENT / FAILED`（原 SAVING/SAVED 已随落盘退役改名），派生量 `canGenerate` / `canUpload`——`upload()` 只守 `canUpload` 一道闩（判定不合格与计入 0 都已并进它），无合格预览时点上传是空操作。

**为什么**：轨迹是这页唯一要先看一眼再决定的东西。单按钮把「造一条轨迹」和「把它变成一条真实成绩」绑在一起，想看看效果就得付一次真实上传。

## 生成链（2026-12-05 换 sim 后）

1. 数据源：跑区（campus 文档 `data/campus/` 缓存优先 + 服务端 `runModePolicy → geofence → fivePoint`，打卡点 `RunCheckpoint` 含 `isFixed`）+ 校 mod（roads 段随 campus 文档，ref 切换走 `SchoolModRepository`）+ 账号性别（`AccountDomain.profile.sex`，1 男 0 女 -1 未设）。**模拟页忽视定位**（2026-12-05 用户口径）：campus 文档按校名 digest 挑选，不拿 GNSS anchor 做覆盖过滤——人在哪里与「给哪个校区拟计划」无关；服务端请求仍传 anchor，null 时链路自会回落围栏质心。**点位继承**（2026-12-06 用户口径：跑步页请求到的打卡点由模拟页继承）：进程级 `CheckpointBoard`（内存白板，`data/runarea/CheckpointBoard.kt`）持有最近一次活链答案（`RunZoneData` + 校名 digest + 请求时刻 + anchor）；实跑页每次取点成功写板，模拟页进页先读板——命中同 digest 就零请求画点，未命中才自己请求并回写；「重新加载」强制绕板直连服务端。**打卡点不进磁盘缓存**（2026-12-06 用户口径，理由从「服务端每天换点位」改为：一次请求只拿到校点池抽出的一角（实测每轮 5 点），存它存不全池子；真要全池只能靠多账号历史轨迹统计分析进 mod，成本不成比例）。**起点图钉预填**（2026-12-06 用户口径：把定位点代入模拟页的起跑点）：进页拿到跑区答案后，把白板 entry 的 anchor（或本页自己的定位）填进空着的起点位——只填一次、用户已选不覆盖、无定位留空；填时不做围栏检查。**roads 有无决定生成走哪条路**（2026-12-06 用户口径：policy/fence 可以从服务器下载到，用 roads 判断进模拟还是退化）：campus 文档带非空 roads = 整份文档直接喂 `simRun`；roads 缺席 = 该校没有 mod 路网，`simRun` 内部自动分流到退化模式（2026-12-07 接上 JNI）：`ffi::sim_run_json` 在 `SchoolMod::from_value` 报 roads 缺失时，取 mod 的 `fence.points` 与请求里的打卡点构造 `DegeneratePlan`，走 `build_degenerate_record`，输出与 mod 路径同形状的 `RunRecord`（fixes 带累计步数、`cadence_series` 等），客户端不再拒绝、也不区分两路。退化路线巡打卡点闭环、不经过起点（无路网可依）。
2. 轨迹来自 `NativeSimulator.simRun`（simulator 仓库自带的 `libsimulator.so`，与 core 的 `.so` 互不依赖，见 [[core-artifact-contract]]）：输入 `{"mod":<mod 原文>,"start":[lng,lat],"points":[…],"sex":<0 女|1 男>,"targetM":米,"seed":u64}`，输出 sim 的 RunRecord（snake_case；`fixes[].t` 相对秒、`fixes[].steps` 累计步数）。`SimRecordBuilder` 转 `TrackSample`（t×1000 拼墙钟，start = now − total_sec）与 10 秒行。Kotlin 兜底 `TrackFabricator` 已整体退役。**目标里程滑杆边界随 mod 规则带收缩**（2026-12-05 TODO 落地）：mod 到达后从 `rules[gender]` 读 `minDistance`（起计）/`dayGoal`（日上限）收缩 `distanceBandKm`（同 sim `resolve_target` 的 fast-fail 带，滑杆不再提供会被拒绝的值）；默认值拉满带上限（2026-12-05 用户口径）；规则缺失（0 值或无性别）回落页面自带 0.5–21 km。0.5 km 刻度随带宽算。
3. 合格判定（`RecordQualification`）：配速带 `[speedTop×60, speedBottom×60]` 秒/公里（规则值是 min/km 浮点）、步频带 `[stepBottom, stepTop]` 步/分（规则值已是 spm，**无 ×6 换算**，core `segments.rs` 的 avg_step=steps×60/total_time）、有效时段（只审开跑时刻是否落在 mod 规则的 `validTime` 窗口内，判定在 `SchoolModDoc.coversStart`）与学期窗（开跑日期是否落在 `validDate` 区间内，`SchoolModDoc.coversSeason`；2026-12-07 用户口径：时段与学期双判）。任一不合格：对应数字红标、计入记 0、上传按钮置灰显示「不可上传」，`upload()` 只守 `canUpload` 一道闩。

## 三条规则

1. **每次「生成」都是新路线**：种子 = `(now/1000 + reroll) and 0x7FFFFFFF`，每次点击 reroll 步进 1（`REROLL_STEP_SECONDS`）。
2. **输入一变预览就失效**（`dropStalePreview()`）：滑杆或起跑点任一变化把 `PREVIEWED` 打回 `IDLE`。`SAVED` 不动——已经发出去的是既成事实。
3. **上传只提交画着的那条**：`upload()` 存的是生成时捕获的 `PreviewedRecord`（含请求），不是表单当前值。发送开始时清空预览；成功后内存里的记录释放，失败则保留供「重试上传」。

## 上传（内存，2026-12-07）

上传链不再经过 `RunUploadQueue` / `PendingUploadRecovery` / `TrackStore`——三者只服务实跑记录。

- `SimulatorUpload`（`data/run/upload/SimulatorUpload.kt`）在第一次发送前铸好上传快照（`uuid` + 规则值），记录留在 `SimulatorViewModel.pendingUpload`；重试复用同一份，服务端去重键不变。
- **没有自动重试**（2026-12-07 用户口径：退役自动重试）：一次发送一次结果。失败（传输失败与服务端拒绝一视同仁）弹窗报错——拒绝时带上服务端原句（`subject` + `message`），按钮变「重新上传」，先冷却 5 秒再激活；重发是同一条记录（同一个 uuid）。冷却期、新发送、新生成都清弹窗；`uploadAttempt` 是 ViewModel 成员，随生成/终态归零，重发续号。
- 成功后内存释放（`pendingUpload` 清空），按钮置灰显示「上传成功」，页面发系统 Toast「上传成功」；要再走上传判断必须先重新生成。
- 页面关闭即作废：历史页与学期进度读服务端接口，重生成是一次点击。
- 上传按钮文案：上传中… / 重新上传（冷却后激活）/ 不可上传（计入为 0，涵盖配速、步频、时段、学期窗全部不合规）/ 上传成功（置灰）/ 上传。
- **页面没有常驻状态与报错行**（2026-12-07 用户口径：底部 Outcome 整块退役）：两按钮 + 预览卡红字承载全部界面提示，唯一例外是发送失败的弹窗。围栏外点击、无通道/无会话/不到门槛、生成失败仍只进 `DiagnosticsLog`。

## 预览的约定

- 画在跑步页同一个 `run-track` 图层上，不另配色：预览就是「一条如果上传了就会存在的轨迹」。
- 预览卡六格：实跑 · 配速 · 步频 / 计入 · 用时 · 始时；配速、步频不合规或计入为 0 时对应数字标红。预览、`SavedRun.distanceMeters`、上传包体 `totalDis` 三处必须是同一个数。
- sim 的计划起点 = 地图选定的起点（`SimulatorUiState.startPoint`，同 Windows 端的起点语义：决定开跑位置与返途终点）；没有起点时生成按钮不可用（`canGenerate`）。地图点击设/移这**一个**起点，围栏外拒绝。
