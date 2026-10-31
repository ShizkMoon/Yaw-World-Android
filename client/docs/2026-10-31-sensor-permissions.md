# 传感器权限与运行时申请（步数 / 心率）

## 权限 diff

`app/src/main/AndroidManifest.xml` 新增：

```xml
<!-- 跑步计步：Android 10+ 起 TYPE_STEP_COUNTER 属于活动识别权限；签名记录要写 totalSteps。 -->
<uses-permission android:name="android.permission.ACTIVITY_RECOGNITION" />
<!-- 跑步心率：TYPE_HEART_RATE 需要身体传感器权限；无心率传感器的设备不会弹窗申请。 -->
<uses-permission android:name="android.permission.BODY_SENSORS" />
```

`ACCESS_FINE_LOCATION` / `ACCESS_COARSE_LOCATION` / `FOREGROUND_SERVICE` /
`FOREGROUND_SERVICE_LOCATION` / `POST_NOTIFICATIONS` 保持不变，没有新增
`ACCESS_BACKGROUND_LOCATION`。

## 请求流程

`MainActivity` 原来单独申请 `POST_NOTIFICATIONS`，现在改成同一个
`ActivityResultContracts.RequestMultiplePermissions`：

- 只在 `runSession.state` 首次进入 live（RUNNING / PAUSED，包括进程重启后恢复的 run）时请求一次；
- `POST_NOTIFICATIONS` 仅在 API 33+ 且未授权时加入；
- `ACTIVITY_RECOGNITION` 仅在 API 29+ 且未授权时加入；
- `BODY_SENSORS` 仅在 API 33+、设备存在 `TYPE_HEART_RATE`、且未授权时加入
  （API < 33 是安装期权限，不弹运行时框；没有心率传感器的设备根本不问）。

权限决策抽在 `data/run/sensor/RunSensorRecorder.kt` 的纯函数
`sensorPermissionsToRequest(...)` 与 `stepSensorPermissionSatisfied(...)`，不依赖
`Build.VERSION.SDK_INT` 的运行时值，因此可以在 JVM 上覆盖 API 矩阵。

拒绝不会阻断 run：`RunSessionController.start()` 本来就用 `runCatching` 包住
`sensorRecorder.start()`，而 recorder 现在在 `registerListener` 前先检查授权，授权缺失时
不注册、不抛异常，`stop()` 返回 `stepSource = NONE`、`steps = 0`、各 available 标记为
`false` 的 summary。签名记录的 `totalSteps` 因此诚实保持 0，而不是编造步数。

## Recorder 行为

- `AndroidRunSensorRecorder` 增加 internal 构造器（`SensorManager?` + `sdkInt` +
  `permissionCheck` + `nowMillis`），供 JVM 测试构造“从未注册成功”的场景；
- `start()`：`ACTIVITY_RECOGNITION` 满足（API < 29 视为满足）才注册步数传感器，
  `BODY_SENSORS` 满足且有传感器才注册心率；
- `stop()`：即使一个 listener 都没注册，也正常返回 unavailable summary；
- 跑动中被撤权限：Android 会杀掉进程（实测 `pm revoke` 后 PID 从 30584 变为 32753）。
  平台重启进程后，持久化的 RUNNING session 被恢复，权限重新申请；拒绝后新 recorder 以
  “未授权”路径启动，run 仍然可结束，GPS 已落盘的轨迹保留，`totalSteps` 仍为 0。
  如果进程不被杀，listener 只是不再收到事件，不会抛异常，`stop()` 返回撤权前的累计值。

## 验证

`./gradlew :app:assembleDebug :app:testDebugUnitTest --offline`：BUILD SUCCESSFUL，
470 个 JVM 测试（60 个测试类），0 failed，0 errors，0 skipped。其中：

- `SensorPermissionTest`：7 个（API 28 / 29 / 32 / 33，granted/denied，无心率传感器）；
- `RunSensorRecorderTest`：11 个（含未注册 listener 的 stop summary、授权后 counter delta）。

设备 `0586D49041A00540`（API 37，无心率传感器）：

- 从空闲状态点“开始跑步”，弹出“允许‘校园跑’获取身体运动的信息？”；
- 拒绝后 run 正常进入 RUNNING，结束时落盘 `stepCounterAvailable=false`、`totalSteps=0`；
- 同意后下一次 run 落盘 `stepCounterAvailable=true`、`totalSteps=0`（没有走动，无法制造步数）；
- 无法在设备上真实步行，因此“授权后 counter delta 会计入”由
  `RunSensorRecorderTest.aGrantedCounterStillBecomesTheRunTotal` 与已有的
  `theRunDeltaIsTheDifferenceFromTheFirstFix` 证明，未声称设备步行证据。
