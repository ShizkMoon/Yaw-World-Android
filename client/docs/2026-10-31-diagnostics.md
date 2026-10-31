# Task 16 — 真机事故可诊断化 + 待上传记录冷启动补传

Build: `./gradlew :app:assembleDebug -PSPORTS_WORLD_API_BASE_URL=<live>`; 验证用
`emulator-5560`（CampusRun_QA，1080×2400 @420dpi，`-gpu angle_indirect -no-window`）。
Tests: `:app:testDebugUnitTest` 552/552 绿（基线 520，本任务 +32）。Screenshots: `/tmp/t16-shots/`。

事故：2026-10-31 真机 35:22 / 5.44 km / 5-5 点的一次跑，结束时显示「上传失败·点击重试」，
点完成后页面回到 IDLE，用户认为「没存」。当时**没有任何可查的证据**：`WireLogInterceptor`
只在 `BuildConfig.DEBUG` 下挂（`ApiClientFactory.kt:27`），Live 包整个上传链路是哑的。

## 现在 Live 包会记什么

1. **每一次请求的响应摘要**，debug 与 release 都一样。`WireLogInterceptor` 改成总是挂载，
   `debug` 只决定要不要 `Log.i` 与要不要打印请求行；响应摘要始终写进 `DiagnosticsStore`：

   ```
   10-31 20:47:18 I WireLog https://run.gxapp.iydsj.com/api/obs/temporary/url ← 404 359ms len=0
   ```

   端点 + 状态 + 耗时 + 长度；JSON 信封再加 `error=… message=…`（message 截 60 字）。
   **不记**请求/响应 body、token、手机号、学号、坐标。查询串只保留参数名
   （`?{uid,unid}`），值一律丢弃。

2. **落盘环形日志** `files/diagnostics/recent.log`：`DiagnosticsStore`，400 条 / 256 KB
   双上限，线程安全，写失败静默；进程重启后继续追加。每行过一道 `scrub`：
   `SensitiveLog.redactJson` → 7 位以上连续数字 → 整段 UUID → 带 `?` 的 URL 只留端点。

3. **未捕获异常**：`CampusRunApplication` 注册全局 handler，`toString` + 前 40 帧栈写进同一
   文件（`E Crash`），再把异常交回原 handler，不改变崩溃行为。

4. **上传失败的人话原因**：`RunUploadSnapshot.message` 现在是
   `获取上传凭证失败（HTTP 404）` / `轨迹上传失败（HTTP 403: AccessDenied）` /
   `上传结果解析失败（error=…）` 这种句子，由 `UploadTrace`（ThreadLocal，按
   `obs/temporary/url`、`obs/put`、`save/record`、`originalSign` 记步骤原因）提供，
   `RunUploadRepository.describeStep` 统一格式。跑步记录行、状态条、导出文件读的是同一句。

5. **手动重试也留痕**：`RetryUpload 手动重试 记录=<id> 会话=有|无`。真机现场若只有「点了没
   反应」，这行能直接区分「按钮没接上」和「队列拒了」。

## 导出诊断（用户主动触发，不经服务端）

我的 → 关于 → **导出诊断信息** / **复制到剪贴板**。

- 文件写到 `cacheDir/exports/diagnostics-<yyyyMMdd-HHmmss>.txt`，经 `FileProvider`
  （authority `${applicationId}.diagnostics`，`res/xml/file_paths.xml` 只暴露 `exports/`）
  走系统分享；也可以直接复制文本去微信贴。
- 文件头只有排障需要且不指向个人的字段：

  ```
  校园跑 · 诊断信息
  版本: 0.2.0-debug (2)
  构建: debug
  渠道: Live
  设备: Google sdk_gphone64_x86_64
  Android: 16 (API 36)
  时区: Asia/Chongqing
  本机记录: 1 条
  导出时间: 2026-10-31 20:49:05

  最近日志（最新 150 条，不含令牌/手机号/坐标/响应体）
  ------------------
  …（日志正文）
  ```

- 导出只取最新 150 行：要的是出事那一次，不是整段历史。

## 待上传记录冷启动补传

`PendingUploadRecovery`：`PENDING` 且有轨迹的行，冷启动（会话恢复后）与
`NetworkCallback.onAvailable` 各触发一轮；首条立即、之后每条至少隔 5 s；一轮走完就结束，
不循环、不并发（队列按 run id 去重，恢复器自身也合并重叠触发）。
`UPLOADED` / `REFUSED` 不动；无轨迹的行不发（发了就是编数据）。

实测（`emulator-5560`，注入一条 PENDING 记录，服务端用 `postman-echo.com` 假 404）：

```
20:47:18 gmttime ← 404 → 20:47:18 obs/temporary/url ← 404
20:47:23 gmttime ← 404 → 20:47:24 obs/temporary/url ← 404   （第二轮：5 s 后，队列重试一次）
```

记录行上的「重试上传」走 `RunViewModel.retryUpload(id)`：自己从存储行拿规则快照、从会话拿
uid，显式把 `UploadContext` 交给队列（队列的 `contextFor` 对无快照行返回 null，会让按钮变成
静默空操作）。点一次 = 一条 `RetryUpload` 日志 + 一次 `gmttime`/`temporary/url`。

## 记录去哪了

- 跑步记录页首屏每行都有可见的 **重试上传**（`runCanRetry`），不用先打开状态面板。
- 行内一行失败原因（红字，超长省略），点一下弹完整句子。
- 计数改成 `已上传 n · 待重试 m · 无轨迹 k`（PENDING/REFUSED 都算「待重试」）。
- 解码失败不再静默清空：`TrackCodec.decodeReport` 返回 `DecodedRuns(runs, error)`，
  `TrackStore.lastReadError` / `TrackRecordsHealth` 把原因送到 `recordsError`，
  列表照常打开但会说「有 N 条跑步记录格式不正确，已跳过」。

## 怎么在真机上取证

```bash
# Live 包（release 同样有响应摘要，只是没有请求行）
adb logcat -s WireLog:V
adb -s <serial> shell cat /data/data/com.campusrun.client.debug/files/diagnostics/recent.log
# 或者让用户：我的 → 关于 → 导出诊断信息 → 发文件
```

## 未完成 / 归属冲突

- **跑完后的「本次记录已保存 · 未上传」snackbar（D1）没有做**：需要在
  `ui/run/RunScreen.kt` / `RunViewModel` 的 resetToIdle 路径上挂事件，而
  `RunScreen.kt`、`RunControls.kt`、`RunStatus.kt`、`ui/CampusRunApp.kt` 在本任务里是禁改文件。
  已发 `ask`（msg_e967e54a4325）等协调方裁决，未获回复。记录不会因此丢失：行在跑步记录里，
  且现在首屏就能重试。
- `RunViewModel.kt` 也在禁改清单里，但 D2/D3 的「按 id 重试」「recordsError 上浮」只能落在这里；
  改动是最小集：`retryUpload(runId)`、`retryUpload()` 转调、`recordsError` 赋值、工厂里传
  `uploadSession`。
- 顺带发现（非本任务、未修）：`emulator-5554/5558` 在宿主 NVIDIA + swiftshader 下打开
  Live 首页必然 ANR（`MapLibreSurfaceView.surfaceChanged` 等渲染线程，HEAD 基线同样复现），
  与本次改动无关。
