# Task 16 — 真机事故可诊断化 + 待上传记录冷启动补传

Worktree: `/home/shizuku/Repo/sports-world-campus-analysis/client`。
先读：`data/api/ApiClientFactory.kt`、`data/api/WireLogInterceptor.kt`、
`data/run/upload/RunUploadQueue.kt`、`data/run/upload/RunUploadRepository.kt`、
`data/run/track/TrackStore.kt`、`data/AppContainer.kt`、`ui/profile/HistoryScreen.kt`、
`.design/tasks/14-basemap-integrity-labels.md`（不要重叠它的文件）。

## 现场事故（真机、Live 包，2026-10-31 18:58）

- 跑完 35:22 / 5.44 km / 5-5 点位，状态条「上传失败·点击重试」；
- 用户点「完成」后**界面回到 IDLE**（`resetToIdle` 就是干这个，正常），
  但用户报告「没存」——**结论未证实**：`上次记录` 存在
  `shared_prefs/local_run_tracks.xml`，`reset` 路径不写这个文件；
- **我们拿不到任何现场证据**：`WireLogInterceptor` 只在 `BuildConfig.DEBUG` 时挂上
  （`ApiClientFactory.kt:27`），Live release 包等于全盲。这是本次要根治的。

## A. release 也留证据（最高优先级）

1. `WireLogInterceptor` 拆成两层：
   - **请求行**（URL/方法/头名）仍只在 debug 记；
   - **响应摘要**（`← code 1234ms len=… error=… message=…`，**绝不含 body 与 data**）在
     `BuildConfig.DEBUG == false` 时也记，tag 用 `WireLog`，并且同时投递给一个
     `DiagnosticsStore.append(summary)`。
2. 新增 `data/diagnostics/DiagnosticsStore.kt`（新包，不与其它任务冲突）：
   - 环形缓冲，落盘 `files/diagnostics/recent.log`，上限 256 KB / 400 条，滚动裁剪；
   - 记录：`时间戳 级别 tag 摘要`，**不含** token、手机号、姓名、坐标；
   - 线程安全（`synchronized`），写失败静默（诊断不能拖垮主流程）；
   - `snapshot(): String` 供导出。
3. 崩溃可诊断：全局 `Thread.setDefaultUncaughtExceptionHandler` 在 `Application`
   里包一层，把 `toString()` + 栈前 40 行写进同一个 log 再交回默认 handler。
   找不到 Application 类就新建一个并在 manifest 注册（当前 manifest 没有 `android:name`）。
4. 上传失败的**人话原因**落到 `RunUploadSnapshot.message`：
   - `获取上传凭证失败` / `轨迹上传失败` / `上传结果解析失败` 都要带上真实原因
     （HTTP code + 服务端 `message`，例如「获取上传凭证失败（HTTP 500）」「轨迹上传失败（HTTP 403）」），
     不许只留一句笼统话；
   - `上传结果解析失败` 要带上 envelope 的 `error` 号。
5. 状态表（`RunStatusSheet` 的「上传」行）把上面这句原文显示出来（现在显示的是
   `uploadPresentation` 的 message，确认它真的有值；若没有，就在这里补上传递链）。
   —— 注意 `RunStatus.kt` 是 task 14 的领地：**只改 `uploadSheetValue` 这一处**，
   若与 task 14 冲突（文件已被改），先 `git diff` 看清再最小化改动，冲突就只改
   `RunFormupport`… 即 `ui/run/components/RunFormat.kt` 里 `uploadPresentation` 的 message 传递。

## B. 一键导出诊断（给非技术用户）

- 在「我的 → 关于」里加一行「导出诊断信息」：把 `DiagnosticsStore.snapshot()` +
  版本号 + 设备型号 + Android 版本 + 时区 + 是否 demo + 本机记录条数，写进
  `cacheDir/diagnostics-<时间>.txt`，用 `FileProvider` + `ACTION_SEND` 拉起分享面板
  （不经网络、不在后台偷偷上传）。
- 另有「复制到剪贴板」一项，方便对方直接粘贴到微信。
- manifest 加 `FileProvider`（`androidx.core.content.FileProvider`）+ `res/xml/file_paths.xml`。

## C. 待上传记录的冷启动补传

现状：`RunUploadQueue` 只有 `enqueue`（结束时）与手动 `retry`；进程死后 `PENDING`
的记录**永远不会再自己试**。

1. App 启动时（`AppContainer` 初始化后、主界面首次组合前）扫描
   `TrackStore.read()` 里 `upload?.state == PENDING` 且 `samples.isNotEmpty()` 的记录，
   逐条 `queue.retry(id, force = false)`，节奏：首条立即、后续每条间隔 ≥ 5 s，
   **只跑一轮**，不因为失败而循环。
2. 网络恢复时（`ConnectivityManager.NetworkCallback` 的 `onAvailable`）再触发一轮，
   同样只跑一轮、同样限速。
3. 两条路径都要有 JVM 测试：`PENDING` 记录会被补传；`UPLOADED/REFUSED` 不会被重发；
   同一 run 不会并发发两次。

## D. 「记录去哪了」的可验证性

1. `resetToIdle()` 之后在跑步页加一行**可关闭**的收尾提示（`Snackbar` 或状态条已用其一，
   取现成组件）：「本次记录已保存 · 未上传 · 去跑步记录里可以重试上传」，带一个
   「查看」按钮跳 `profile/history`。**不要新加布局高度**，用现有 `RunControls` 的
   `SECONDARY_SLOT` 之外的 Snackbar 通道（`CampusRunApp` 已有 `snackbarHost`）。
2. 「跑步记录」列表里，未上传的行必须在**第一屏可见处**就有「重试上传」入口
   （现在要点进状态表）；确认 `HistoryScreen` 的行内已有 retry 或补一个 `TextButton`，
   并加一条 `RunScreenSourceTest`/`HistoryScreenSourceTest` 断言。
   **现场事故证明这是硬缺口**：真机那次 5.44 km 的记录在历史里显示「上传失败」，
   但 `HistoryRunRow` 没有 `clickable`，用户「点不进去」，而 `resetToIdle()` 之后
   跑页的重试入口也没了 —— 这条记录在 App 内**再也没有重试的路径**。
   `RunUploadQueue.retry(force = true)` 本身允许重发 REFUSED 行并复用同一 `uuid`
   （重复由服务端 `10304` 兜成 `AlreadyRecorded`），所以补 UI 是安全且幂等的。
3. 行内要能直接看到失败原因（截断到一行，点开看全文），不能只写「上传失败」四个字。
4. 计数文案自相矛盾：`uploadBreakdown` 把 REFUSED 算进「未上传」，于是出现
   「已上传 0 · 待上传 0 · 未上传 1」，而这一行恰恰**可以**手动重试。
   改成三段：已上传 / 待重试（PENDING 或 REFUSED）/ 无轨迹，并同步 `HistoryScreen` 的测试。
3. `TrackCodec.decode` 解析失败的记录目前是**静默丢弃**（`mapNotNull` + `getOrDefault`）：
   改成「单条坏记录跳过但把错误写进 `DiagnosticsStore`」，整体解析失败也写；
   若整表解析失败，`refreshSavedRuns()` 必须把 `recordsError` 显示出来，不能静默变空。

## E. 验收

1. `./gradlew :app:testDebugUnitTest --offline` 绿（基线 520/0，只增不减）。
2. `./gradlew :app:assembleDebug --offline`、`:app:lintDebug --offline` 不新增 error。
3. 手写一段 `docs/2026-10-31-diagnostics.md`：说明 Live 包现在能留哪些证据、
   导出文件长什么样、如何用 `adb logcat -s WireLog` 抓（含 debug 包名与 release 包名）。
4. 给出模拟器实测证据：`adb logcat -s WireLog` 抓到的上传摘要至少 3 行；
   导出诊断文件的实际内容贴进报告（先脱敏检查）。

## F. 文件所有权

新增 `data/diagnostics/**`、`res/xml/file_paths.xml`、`*Application.kt`；
可改 `data/api/WireLogInterceptor.kt`、`data/api/ApiClientFactory.kt`、`data/AppContainer.kt`、
`data/run/upload/RunUploadQueue.kt`、`data/run/upload/RunUploadRepository.kt`、
`data/run/track/TrackStore.kt`、`ui/profile/About*` 或等价、`AndroidManifest.xml`、
`ui/run/components/RunFormat.kt`（仅 message 传递）、`ui/profile/HistoryScreen.kt`、
`app/src/test/**`、`client/docs/**`。
**不要动**：`data/location/**`、`data/map/**`、`ui/map/**`、`ui/CampusRunApp.kt`、
`ui/run/RunScreen.kt`、`ui/run/RunViewModel.kt`、`ui/run/components/RunControls.kt`、
`ui/run/components/RunStatus.kt`、`build.gradle.kts` 的依赖块（不加新库）。

## G. 约束

- 诊断日志**绝不**包含：token、手机号、学号、姓名、坐标、请求/响应 body。
- 导出必须由用户主动触发，不经服务端。
- 不运行 `git commit` / `git push`。
