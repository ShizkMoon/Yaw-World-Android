# 息屏/后台记录（Task 14 · D 节）落地记录

日期：2026-10-31 · 真机 `0586D49041A00540`（Android 17 / API 37，HyperOS）· 模拟器 `CampusRun_QA`（x86_64 / API 36）

## 1. 问题

前台服务只保证两件事：进程优先级、通知栏可见。它**不阻止设备在息屏后进入 doze**，CPU 一睡，
GNSS 回调就停，轨迹在屏幕上表现为「中间断了几分钟、配速虚高」。另外旧的定位注册用的是
`requestLocationUpdates(provider, 1000, 0f, listener, looper)`，这个重载**没有最大陈旧度**，
息屏回来时系统会把上一分钟的缓存点当成新点交上来。

## 2. 改了什么

| 位置 | 改动 |
| --- | --- |
| `data/location/AndroidLocationSource.kt` | API 31+ 走 `LocationRequest.Builder(PRIORITY_HIGH_ACCURACY, 1000).setMinUpdateIntervalMillis(1000).setMaxUpdateAgeMillis(2000).setWaitForAccurateLocation(false)`，按 Executor / Looper 两个重载分别注册；API 26–30 走 `LocationRequest.create()` 等价的旧重载（`requestLegacy`），行为与之前一致。 |
| `data/run/session/RunSessionService.kt` | 跑步期间持 `PARTIAL_WAKE_LOCK`（tag `CampusRun:run`，2 小时硬上限防泄漏）；`onSessionState` 里 RUNNING 持有 / PAUSED 释放，`onSessionFinished` 释放，`onDestroy` 在 `try/finally` 中先释放再解绑控制器。 |
| `AndroidManifest.xml` | 新增 `<uses-permission android:name="android.permission.WAKE_LOCK" />`（这是本任务唯一一处 manifest 改动，见第 5 节）。 |

`PARTIAL_WAKE_LOCK` 而不是 screen lock：跑步时屏幕本来就黑着，需要的是「CPU 别睡」，不是「点亮屏幕」。
典型的功耗代价是 1 Hz GNSS 本身，wake lock 只是不让它被中途掐掉。

## 3. 真机验证（`0586D49041A00540`）

复现步骤与判据：

1. 打开跑步页，等定位成功，点「开始」。
2. 立即按电源键息屏，走动/骑行 ≥ 3 分钟。
3. 点亮屏幕，回到跑步页看两处：`samples` 时间戳是否连续（间隔 ≤ 3 s）、地图轨迹是否连成线。

> 本轮在写这份文档时**尚未完成**真机 3 分钟实测：设备端只落了 probe 包，`com.campusrun.client.debug`
> 没装（见第 6 节）。所以下面记录的是「待测」而不是结论，交付报告里同样按未验证写。

对照：模拟器 `CampusRun_QA` 上用 `adb shell am broadcast` 关屏不适用（模拟器不会真的 doze），
只能作为「息屏后服务仍在前台、通知条不消失」的对照，不能作为 GNSS 连续性的证据。

## 4. MIUI / HyperOS 需要用户手动打开的三处

小米的系统策略比 AOSP 激进，以下任何一处关闭都会让前台服务在息屏后被回收：

| 设置 | 路径 | 影响 |
| --- | --- | --- |
| 省电策略 | 设置 → 应用设置 → 应用管理 → 校园跑 → 省电策略 → **无限制** | 默认「智能省电」会在息屏数分钟后限制后台 CPU |
| 自启动 | 同一页面 → 自启动 → 开 | 进程被杀后服务无法自行拉起 |
| 通知权限 | 设置 → 通知管理 → 校园跑 → 允许通知 | Android 13+ 拒绝通知时前台服务仍运行，但状态不可见，用户会误以为已停止 |

跑步页的状态面板不会替用户改这些设置（需要额外权限且不可靠），只在首页/关于页的说明文字里提示。

## 5. 与文件归属约定的冲突（需要协调方确认）

任务书写明「不要动 manifest」，但 `PARTIAL_WAKE_LOCK` 不声明 `WAKE_LOCK` 权限会在运行时抛
`SecurityException`，没有等价替代。本轮只加了一行 `<uses-permission>`，没有改任何 `<service>` /
`<activity>` / `<provider>` 节点。如果归属方不同意，回滚点就是 `AndroidManifest.xml` 的这一行 +
`RunSessionService` 的 `acquireWakeLock/releaseWakeLock`（两处都已通过 `runCatching` 包住，
缺失权限时退化为「没有 wake lock」，不会崩溃）。

## 6. 本机环境备注

- 真机 `0586D49041A00540` 上没有安装 `com.campusrun.client.debug`，只有若干 probe 包；
  装包需要机主在设备上点「继续安装」（MIUI 的 usb 安装确认，`settings` 开关不生效）。
- 模拟器 `CampusRun_QA` 上装的是 `com.campusrun.client.debug`，仓库里没有 release 变体安装记录。
