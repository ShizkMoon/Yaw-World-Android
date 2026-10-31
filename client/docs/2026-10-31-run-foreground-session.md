# 跑步前台会话（Task 04）落地记录

日期：2026-10-31 · 设备：`0586D49041A00540`（Android 17 / API 37，HyperOS）

## 1. 结构

新增 `app/src/main/java/com/campusrun/client/data/run/session/`：

| 文件 | 职责 |
| --- | --- |
| `RunSessionState.kt` | 会话状态（status / startedAt / accumulated / runningSince / samples / 点位通过 / policy / zone / fence / unid / selDistance）与事件 |
| `RunSessionMachine.kt` | 纯状态机：start / pause / resume / tick / ingest / finish / abandon / restore |
| `RunSessionStore.kt` | `SharedPreferences` 持久化（`run_session_state`，schemaVersion=1，Gson） |
| `RunSessionController.kt` | 进程级控制器：`StateFlow<RunSessionState>`、定位订阅、时钟、检查点、5 s 节流持久化、结束时写 `TrackStore` 并入队上传 |
| `RunNotification.kt` | 常驻通知与两个动作的 `PendingIntent` |
| `RunSessionService.kt` | `RunSessionService` + 通知命令执行 + `startForegroundService` 封装 |
| `RunSessions.kt` | 进程级单例装配（`MainActivity` 里 install） |

`RunViewModel` 退化成薄客户端：保留原有公开 API，内部只把 `uiState` 与控制器状态合并、把会话事件翻成提示；
`RunScreen.kt` 未改动，只多读了 `RunUiState.serviceActive`。

## 2. Manifest 差异

```diff
+    <uses-permission android:name="android.permission.FOREGROUND_SERVICE" />
+    <uses-permission android:name="android.permission.FOREGROUND_SERVICE_LOCATION" />
+    <uses-permission android:name="android.permission.POST_NOTIFICATIONS" />
     <uses-permission android:name="android.permission.ACCESS_FINE_LOCATION" />
     <uses-permission android:name="android.permission.ACCESS_COARSE_LOCATION" />

+        <service
+            android:name=".data.run.session.RunSessionService"
+            android:exported="false"
+            android:foregroundServiceType="location"
+            android:stopWithTask="false" />
```

没有 `ACCESS_BACKGROUND_LOCATION`，没有加 `ACTIVITY_RECOGNITION` / `BODY_SENSORS`。

## 3. 启动/停止契约

- 只在 `RunViewModel.startRun()` 通过校验（权限 + 点位）后，由 `RunSessionController.start()` → `AndroidRunSessionServiceControl.ensureStarted()` 调 `startForegroundService`；从应用启动路径不会起服务。
- 设备上服务记录可证：`createdFromFg=true`、`uidState: TOP`、`types=0x00000008`（location）。
- 结束 / 放弃 / `Service.onDestroy` 都走 `stopSelf()` 或 `stopService()`；`onDestroy` 先解绑 host、再把会话冻结为 PAUSED 并持久化，通知不会在销毁过程中重发。

## 4. 通知

- 渠道 `run_session`，IMPORTANCE_LOW、静音、无震动、无角标，id `42001`。
- 标题：`跑步中 · mm:ss · 0.00 km`；暂停后变 `已暂停 · mm:ss · 0.00 km`。正文 `校园跑正在记录本次跑步`。
- 动作：`暂停`/`继续`（同一槽位随状态切换）与 `结束`，都是 `PendingIntent.getService` 指向 `RunSessionService` 的 `ACTION_PAUSE/RESUME/FINISH`；`结束` 与界面上「结束并保存」调用同一个 `controller.finish()`。
- 点击通知本体打开 `MainActivity`（设备上已实测：点击后回到进行中的跑步页，计时未中断）。
- `dumpsys notification` 实测：`flags=ONGOING_EVENT|NO_CLEAR|FOREGROUND_SERVICE|SILENT`，`actions=2`。

**未能做的设备验证**：这台 HyperOS（Android 17）的通知栏不接受 `adb input` 的下拉展开手势，多次滑动均保持折叠（截图即折叠态），
因此两个动作按钮没能真机点按。动作到控制器的那一段由 `RunSessionControllerTest`（结束 / 暂停 / 继续三条用例）覆盖，
服务端的 `onStartCommand → RunSessionCommands.execute` 在真机上被 `ACTION_START` 走过同一条路径。

## 5. 恢复行为

- 持久化：状态变化立即写，计时类 tick 每 5 s 最多写一次；`savedAtElapsedMillis` 记录写入时刻的已用时长。
- 进程被杀后重建：`RunSessions.install()` 读盘恢复，RUNNING 会话只把 `savedAtElapsedMillis` 之前的时长算进去，然后从现在重新走表（不会把死掉的那段算成跑步时间），并由 `ensureServiceForRestoredRun()` 重新拉起前台服务。
- 设备实测（`am force-stop` 两次）：
  - 07:55 杀掉 → 重进 08:46，状态 `进行中`，服务重新 `isForeground=true` `createdFromFg=true`；
  - 09:21 持久化值 → 重进 09:54，差值与真实经过时间一致，没有跳跃。
- 设备实测（Activity 重建、进程仍在）：`am start` 重开 Activity 后进入演示模式，跑步页直接是 `进行中`，计时继续。
- 已知限制（与本任务无关）：演示模式的登录态只在内存里，Activity 重建后会回到登录页；点「进入演示模式」后跑步状态照常恢复。

## 6. 设备验收

- 新跑 00:06 起跑 → Home 后台 → 通知栏 `跑步中 · 02:21 · 0.00 km`（后台计时在走）→ 返回应用，计时继续、无归零。
- 截图：`screenshots/15-run-notification-fgs-light.png`（后台状态下拉通知栏，跑步通知在最上方）。
- 应用内 暂停 → 10:57 冻结 10 s 无漂移，通知标题同步为 `已暂停 · 10:57 · 0.02 km` → 继续 → 11:01 继续走表。
- 应用内 结束（确认弹窗「结束本次跑步？」）→ 生成 `0.02 km · 11:33` 记录并出现在「本机记录」，`dumpsys activity services` 里已无 `RunSessionService`；通知由 `stopForeground(STOP_FOREGROUND_REMOVE)` 撤下（服务记录已空，单独的通知残留未再复查）。

## 7. POST_NOTIFICATIONS 被拒时的前台服务（API 37）

实现上：通知权限只由 `MainActivity` 在第一次出现 live 会话时请求一次，结果被忽略（`{}` 回调）；
跑步和服务的启动代码不看该权限，`startForeground()` 无条件调用。

平台规则（Android 13 起）：拒绝 `POST_NOTIFICATIONS` **不会**阻止 `startForegroundService` / `startForeground`，
前台服务照常运行；该服务的通知不出现在通知栏，只在「任务管理器」的「正在运行的应用」里可见。
所谓「notification-less FGS」指的是不调用 `startForeground()`，本实现并不属于这种情形，因此不触发 Android 14+ 的
`ForegroundServiceDidNotStartInTimeException` 或通知缺失导致的崩溃。

**未在本机实测**：任务在设备上收尾时没有再跑「撤销权限 → 起跑」这一组（应用当时被 HyperOS 留在小窗模式），
所以这条结论来自平台规则与实现代码，不是设备证据；需要真机确认时应补一次 `pm revoke ... POST_NOTIFICATIONS` 后起跑。

## 8. 测试

- `./gradlew :app:assembleDebug :app:testDebugUnitTest` → BUILD SUCCESSFUL，449 个用例 0 失败。
- 新增 `RunSessionControllerTest`（10 个用例）：暂停/继续累加、通知「结束」动作、通知暂停/继续动作、进程死亡恢复（RUNNING 与 PAUSED）、
  放弃不写盘、放弃在 RUNNING 下被拒、结束写入 `SavedRun` 并带上上传载荷、`onDestroy` 冻结计时、状态编解码往返。
