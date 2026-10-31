# Task 19 — 内置「全量日志导出」（0.3.0 发布前置）

Worktree: `/home/shizuku/Repo/sports-world-campus-analysis/client`。
先读：`data/diagnostics/DiagnosticsStore.kt`、`data/diagnostics/DiagnosticsExport.kt`、
`CampusRunApplication.kt`、`data/api/WireLogInterceptor.kt`、`ui/run/RunViewModel.kt:860-960`、
`ui/profile/AboutDiagnostics.kt`、`docs/2026-10-31-diagnostics.md`、
`.design/tasks/16-diagnostics-upload-recovery.md`。

## 现场问题

现在「我的 → 关于 → 导出诊断信息」只给 **最新 150 行**，而且 `DiagnosticsStore` 只收
**四类**事件：HTTP 响应摘要、未捕获异常、轨迹解码错误、手动重试。真机上出事后我们能拿到的
证据仍然极薄：跑位为什么没记上、前台服务为什么断、上传卡在哪一步，这些跑的**全是 logcat**，
release 包上用户抓不到 logcat，于是等于没有。

本任务把「导出」从「摘要」升级为**全量日志**：R8 的 logcat tag 过滤跑两份，一份照旧进
150 行的摘要环，另一份**全量**进滚动文件，导出时一起交出去。

## A. 全量日志管道（核心）

1. **`LogCollector`**（新文件 `data/diagnostics/LogCollector.kt`）：
   - 在 `CampusRunApplication.onCreate` 里 `start()`（放在 `DiagnosticsStore.install` 之后）；
   - 后台线程（`HandlerThread` 或 `CoroutineScope(Dispatchers.IO)`）跑
     `Runtime.getRuntime().exec(arrayOf("logcat", "-v", "threadtime", "-T", "<起始时间>"))`，
     逐行读 `BufferedReader`，写入滚动文件；
   - **过滤白名单**（tag 前缀）：`CampusRun`、`WireLog`、`UploadTrace`、`RetryUpload`、
     `RunSession`、`RunTrack`、`TrackStore`、`EndpointProbe`、`TokenSalt`，
     以及 `AndroidRuntime`（崩溃）、`ActivityManager`（进程/服务被杀时的那几行），
     **不以** `mapbox`/`maplibre`/`chatty` 之类高频框架 tag 起步——先按白名单实现，
     跑完一轮真机/模拟器后按实测噪声调（把调过之后的实际 grep 条件写进文档）；
   - 每行写前过 `DiagnosticsStore.scrub`（**同一道**，不许另写一套脱敏）；
   - 环形上限：单文件 **1 MB**，共 **2 个**滚动文件（`logs/full-1.log`、`logs/full-2.log`），
     当前文件满了改名再新建，最老的丢掉。等效上限 2 MB，对 3 万行的跑一次也够；
   - `logcat` 进程死亡（被系统杀、权限变更）要**自己重启，最多 3 次，间隔 5 s**，
     重启失败写一条 `W LogCollector 退出：<原因>` 到 `DiagnosticsStore`，不许静默；
   - `stop()` 供测试用，`close` 时 `destroy()` 子进程。
2. **不进全量文件的**：任何 body、token、手机号、学号、坐标 —— 由 `scrub` 保证；
   若发现某 tag 的行里有 GPS 坐标（`RunTrack` 的调试行可能会），在该 tag 上改用
   `RunTrack` 已有的脱敏格式，或在 `LogCollector` 里对该 tag 额外掩掉 `lat=/lon=` 段。
   **坐标绝对不能进导出文件**。
3. **导出文件结构**（`DiagnosticsExport.write`）：
   ```
   校园跑 · 诊断信息
   ==================
   版本 / 构建 / 渠道 / 设备 / Android / 时区 / 本机记录 / 导出时间   ← 已有
   
   全量日志（最近 500 行，来自 logs/full-*.log，不含令牌/手机号/学号/坐标/响应体）
   ------------------
   …（全量日志尾巴）
   
   最近事件摘要（最新 150 条）
   ------------------
   …（DiagnosticsStore.snapshot() 的尾巴，已有）
   ```
   - 同步加进导出的：**当前跑步会话状态**一行（`RunSessionController.state` 的快照：
     status / 已跑米数 / 点数 / 是否 live / 服务是否 active / 本机记录条数），
     这是「跑完记录去哪了」最快的答案；
   - **线程/协程**：导出在 `Dispatchers.IO` 上跑，`AboutDiagnostics` 现在是同步写，
     500 行 + 150 行也就几十 KB，同步可接受，但读两个文件必须放到 IO 线程，
     否则会掉帧。用 `rememberCoroutineScope()` + `withContext(Dispatchers.IO)`。
4. **复制到剪贴板**同样取「全量 500 行 + 摘要 150 行」，不是只有摘要。

## B. 不新增权限、不上传

- 读自己的 logcat 用的是 app 自己的 uid，`android.permission.READ_LOGS` 是系统权限，
  **不要申请**（申请了也拿不到，只会多一条危险权限吓人）。如果实测 `exec("logcat")`
  在 release 包被 SELinux 拒绝，就退化为「只收 `Log.*` 回调」方案：加一个
  `LogCollector.println(level, tag, message)`，在 `WireLogInterceptor`、
  `RunViewModel`、`RunSessionService` 的关键路径上调用，并把这条退化路径写进文档。
  **先实测再决定**——在 `assembleDebug` 和 `assembleRelease` 两个包上都验。
- 仍然只在用户点导出时写文件；**不联网、不后台发送**。

## C. 可发现性（这是发布功能，不是调试开关）

- 「关于」里两个按钮保持：`导出诊断信息` / `复制到剪贴板`；
  文案下加一行 `labelMedium` 说明：`导出后可直接发到微信，不会上传到任何服务器`；
- 导出成功后用 `Toast` 说清楚「已导出 N 行 · 文件在系统分享面板里」，失败说清楚原因
  （现在失败只说「写不进去」，要带 `IOException` 的 message）。

## D. 测试

JVM 测试（不许依赖真 logcat）：
1. `LogCollector` 的行过滤：白名单 tag 收、非白名单丢、`scrub` 生效（构造一行含
   `13800138000` 与 `lat=30.5,lon=114.3` 的输入，断言输出里两者都不存在）；
2. 滚动：写入超过 1 MB 后，`full-1.log` 被改成 `full-2.log`，新 `full-1.log` 从空开始，
   最老内容消失；总字节 ≤ 2 MB + 一行；
3. `DiagnosticsExport.write` 的新结构：含 `全量日志`、`最近事件摘要`、`会话状态` 三段，
   顺序正确，头部字段一条不少；
4. `DiagnosticsExportTest` 里已有的「导出绝不含 token/手机号」用例继续过。

`./gradlew :app:testDebugUnitTest --offline`（基线 **564/0**，只增不减）。

## E. 实测（必须给证据）

模拟器 `emulator-5560`（720×1480 @320dpi，Android 15 / API 36，x86_64）：

1. 装 debug 包 → 跑一次完整流程（登录演示 → 开始 → 暂停 → 继续 → 长按结束 → 保存）
   → `我的 → 关于 → 导出诊断信息`，把生成文件 `adb pull` 出来，
   **脱敏检查后**把前 40 行贴进报告，并给出文件大小与总行数；
2. 同样流程跑 release 包（`./build-with-sdk.sh assembleRelease`，demo 渠道即可），
   验证 §B 里 logcat 是否可读这一条：报告必须明确写 **release 包能/不能 exec logcat**；
3. 连续跑 3 次并确认文件不超过 2 MB。

## F. 文件所有权

可改/新增：`data/diagnostics/**`、`CampusRunApplication.kt`、`ui/profile/AboutDiagnostics.kt`、
`data/api/WireLogInterceptor.kt`（只加 tag 调用，不改脱敏）、`app/src/test/**`、
`client/docs/**`、`client/screenshots/**`。
**不要动**：`ui/CampusRunApp.kt`、`ui/run/**`、`ui/map/**`、`data/location/**`、
`data/map/**`、`data/run/session/**`、`app/build.gradle.kts`（不加依赖、不改版本号）。
若确实需要 `RunViewModel`/`RunSessionService` 打点，**只允许加 `LogCollector`/`Log.*` 调用行**，
不许改逻辑。

## G. 约束

- 不运行 `git commit` / `git push`。
- 不向任何服务器发送日志。
- 日志里不得出现：token、手机号、学号、姓名、uid、坐标、请求/响应 body。
- 不申请 `READ_LOGS`。
