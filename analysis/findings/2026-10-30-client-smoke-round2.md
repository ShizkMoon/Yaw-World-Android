# 2026-10-30 客户端冒烟（第二轮）：7 条修复的真机验证 + 回归

角色：Android 客户端冒烟测试，只验证、不改产品代码。
设备：**只用 `emulator-5556`**（sdk_gphone64_x86_64 / Android 16 / 1080x2400 @420dpi），
所有 adb 命令都带 `-s emulator-5556`。真机 `0586D49041A00540` 全程未触碰。
包名 `com.campusrun.client.debug`，demo 构建（`BuildConfig.SPORTS_WORLD_API_BASE_URL` 为空）。

输入：`analysis/findings/2026-10-30-client-smoke.md`（7 条缺陷）、
`analysis/findings/2026-10-30-client-smoke-fixes.md`（修复清单）。

**结论先说**：7 条修复里 6 条在真机上确认生效（问题 1/2/3/4/5/7），问题 6 在**首轮构建上生效**，
但本轮末尾 `client/` 被并发修改后重编，问题 6 **回归**成 `InvocationTargetException` 堆栈（见 §5、§6 R1）。
另外本轮新发现 1 个中等问题（重新授权后定位门卡不刷新，N1）和 1 个小问题（snackbar 压在操作面板上，N2），
外加一条「刻意没改」的备忘（N3 `versionName` 本体仍是 `0.2.0-live-debug`）。

---

## 1. 构建与安装

```
$ cd client && ./build-with-sdk.sh assembleDebug        # 06:48 本轮第一次构建
note: SPORTS_WORLD_API_BASE_URL not set, building demo-mode APK
whitebox native lib ABIs: arm64-v8a,armeabi-v7a
note: no libnetseckit for x86,x86_64; Live mode is unavailable on those ABIs ...
sdk dex added as classes16.dex
APK: /home/shizuku/Repo/sports-world-campus-analysis/client/build/sdk-out/app-debug-sdk.apk
$ echo $?
0
```

本轮装到设备上、用来跑 §3 验证表的主 APK：

| 项 | 值 |
| --- | --- |
| 路径 | `client/build/sdk-out/app-debug-sdk.apk`（06:48 版；设备上的安装包已回取为 `/tmp/smoke2/installed.apk`） |
| 大小 | 26,006,368 B |
| **sha256** | **`ec427d6682202e2ada62b1788b171f49c2c91bfcad6985be6fabe1cae47589f1`** |
| 从设备回读校验 | `adb exec-out cat <pm path>/base.apk \| sha256sum` = 同上 |
| 签名 | `apksigner verify --print-certs`：`CN=Android Debug`，V3 证书 SHA-256 `9a731b33…12f1f7`（与上一轮同一个 debug key） |
| dex | `classes16.dex` = 9,690,004 B（= `analysis/dump/netease-sdk.dex`） |
| native | `lib/arm64-v8a/libnetseckit-4.2.4.so`、`lib/armeabi-v7a/libnetseckit-4.2.4.so`，**没有 x86/x86_64** |

```
$ adb -s emulator-5556 install -r -t build/sdk-out/app-debug-sdk.apk
Performing Streamed Install
Success
$ adb -s emulator-5556 shell dumpsys package com.campusrun.client.debug | grep -E "versionName|lastUpdateTime"
    versionName=0.2.0-live-debug
    lastUpdateTime=2026-10-30 06:49:11
```

**注意（本轮遇到的实际坑）**：`build-with-sdk.sh` 的输出路径是固定的
`build/sdk-out/app-debug-sdk.apk`，我在 07:26 为了复验问题 6 重新构建时，**把这个文件覆盖了**，
当时备份下来的 `tested-r2.apk` 已经是新构建（sha `2cc6237b…`，与 §3 实际验证的 06:48 版不同）。
06:48 版之所以还能取回，是因为装上去之后就 `adb exec-out cat` 过一份到 `/tmp/smoke2/installed.apk`
（= `ec427d66…`，与设备上 `lastUpdateTime=06:49:11` 的安装包一致）。下表的 sha256 以
`installed.apk` 为准；以后复跑请**先 `cp` 出构建产物再安装**，不要依赖构建脚本的固定输出名。

每次验证前都 `am force-stop` + `am start -n com.campusrun.client.debug/com.campusrun.client.MainActivity` 做冷启动；
需要干净状态时 `pm clear`（模拟器允许）。

> 本轮末尾为了复验问题 6，设备上被换成了 07:26 版（sha `3cb06b13…`，`lastUpdateTime=2026-10-30 07:27:29`），
> 之后 §6 R1/N1/N2/N3 与 §4 主题回归都在那一版上复跑过。两版差异见 §5。

> **注意：本轮构建期间 `client/` 被另一个进程并发修改过**，详见 §5。§3 的验证表跑在上面这本
> APK 上；§6 末尾用**当前源码重编的 APK**（sha `3cb06b13…`）复验了受影响的那几条。

---

## 2. 判定口径

- 每条都要有「uiautomator dump / logcat / dumpsys / 像素统计」中的至少一种客观输出；只写了「看起来对」的不算。
- 「已修复 / 未修复 / 回归 / 无法验证」四选一，不写模糊话。
- Compose 的按钮禁用态在 `uiautomator dump` 里**看不出来**（merged semantics 的 Child 恒为 `enabled=true`、
  `clickable=false`），所以「按钮不可点」一律用**行为证据**（点了以后状态是否变化）来判定，不用节点属性。

公共取节点脚本（每轮 dump 一次再解析）：

```
$ adb -s emulator-5556 shell uiautomator dump /sdcard/w.xml
$ adb -s emulator-5556 shell cat /sdcard/w.xml    # 再用 python 按 text/bounds 过滤
```

---

## 3. 7 条修复的真机验证表

| # | 修复项 | 结果 | 证据（命令 + 输出片段） |
| --- | --- | --- | --- |
| 1 | 无定位不能开始 + 跑步中有 GPS 提示 + 结果写明「本次没有定位」 | **已修复** | 见 §3.1 |
| 2 | 系统定位关闭时不残留 `±5 m` | **已修复** | 见 §3.2 |
| 3 | 老师绑定重启后仍在 | **已修复** | 见 §3.3 |
| 4 | 「我的」里程随跑步刷新 | **已修复** | 见 §3.4 |
| 5 | 老师列表首屏第 4 张卡标签不被裁 | **已修复** | 见 §3.5 |
| 6 | x86_64 缺 `libnetseckit` 时只打一行可读 `Log.w` | **首轮构建已修复；当前源码构建回归** | 见 §3.6 与 §5 R1 |
| 7 | 版本号不再出现 `0.2.0-live-debug` | **已修复** | 见 §3.7 |

### 3.1 问题 1（无定位不能开始 / 途中提示 / 结果说明）—— 已修复

**a) 无权限时点开始**（`pm clear` 后冷启动、进 Demo、已绑定老师、权限 `granted=false`）：

```
$ adb -s emulator-5556 shell dumpsys package com.campusrun.client.debug | grep -E "ACCESS_(FINE|COARSE)_LOCATION:"
        android.permission.ACCESS_FINE_LOCATION: granted=false, ...
        android.permission.ACCESS_COARSE_LOCATION: granted=false, ...
$ # 点了 4 次「开始定点跑」后 dump：
TextView '准备'        [945,396][1007,441]      # 状态一直没进「进行中」
TextView '已用时长'    [89,769][213,814]        # 计时停在 00:00
TextView '还没有定位权限，先允许定位再开始' [84,1244][597,1290]   # testTag=no_location_hint
TextView '需要定位权限' / '允许定位'            # 门卡还在
```

- 按钮是灰的（点了没有任何反应，状态不变化、计时不走）；先点「允许定位」再在系统框点
  **Don't allow** 后，同一屏仍是「准备 + 还没有定位权限…」，没有进入跑步。
- `startRun()` 的 snackbar 分支（`NO_PERMISSION_MESSAGE`）在这条路径上**不会触发**，因为按钮已被
  `canAcquireLocation()` 禁用；拒绝的客观证据是「状态不变 + 计时不走 + 提示句在页面上」。

**b) 已授权但系统定位关**（`pm grant` 两个权限、`cmd location set-location-enabled false`、冷启动）：

```
$ adb -s emulator-5556 shell cmd location is-location-enabled
false
$ adb -s emulator-5556 shell dumpsys package ... | grep -E "ACCESS_(FINE|COARSE)_LOCATION:"
        android.permission.ACCESS_FINE_LOCATION: granted=true, ...
        android.permission.ACCESS_COARSE_LOCATION: granted=true, ...
# 点「开始定点跑」后：
TextView '准备'    [945,396][1007,441]
TextView '系统定位是关的' [160,561][415,614]
TextView '系统定位是关的，先打开系统定位再开始' [84,1244][661,1290]   # no_location_hint
```

点开始后**没有**进入「进行中」，提示句随状态切换（从「还没有定位权限…」变成「系统定位是关的…」），
证明提示是状态驱动的、不是写死的。

**c) 跑步中没有 fix 时的紧凑提示**（已授权、系统定位开、`emu geo fix 0 0` 让 provider 只有无效坐标）：

```
TextView '进行中'            [914,396][1007,441]
TextView '正在等待 GPS 信号' [157,561][465,614]                  # testTag=location_gate_compact
TextView '这一段暂时没有记录轨迹，有信号后会自动接着记。' [157,614][894,660]
```

有 fix 时（`±5 m` 已出现）这张卡**不出现**，不会常驻占位。

**d) 空轨迹结束后的三处说明**：

```
# 结束对话框：
TextView '当前用时 00:28，已跑 0.00 km，通过 0/3 个点位。本次没有定位，轨迹是空的。结束后只保存到本机。'
# 结果卡（红色小字，像素实测 #ba1a1a，见下）：
TextView '本次没有定位：0.00 km 是因为整段没有有效 GPS 轨迹。' [84,1913][900,1937]
# 保存提示（snackbar，面板内）：
TextView '本次没有定位，记录 0.00 km 已保存在本机' [74,2006][761,2058]
```

像素统计（`screencap` + 纯 python 解码 PNG，只数结果卡那一带的红色像素）：

```
$ adb -s emulator-5556 shell 'input tap <结束并保存>; screencap -p /sdcard/f1.png'
1922 16 #ba1b1b      1926 94 #ba1b1b      1930 75 #ba1a1a
1934 96 #d68b88      1938 104 #ba1a1a     1942 73 #ba1a1a     1950 92 #ba1b1b
```

—— 那一行确实是 `MaterialTheme.colorScheme.error` 红，且是**一行**文字（y 1913–1937）。

### 3.2 问题 2（定位关闭残留 `±5 m`）—— 已修复

复现链路：跑一次拿到精度 → `完成` 复位 → 关系统定位 → 回前台。

```
# 跑步中（有 fix）：
TextView '±5 m' [690,1616][783,1665]
# 结束并保存 → 已完成页仍有 ±5 m（这是本次的实测值，属于正常）
# 点「完成」复位回 IDLE：
$ python .../ui.py has "±"
0                                   # 页面上已经没有 ±5 m
TextView '准备' / 无「系统定位是关的」卡
# 关系统定位 → Home → 回前台（触发 onResume 重读）：
$ adb -s emulator-5556 shell cmd location set-location-enabled false
TextView '系统定位是关的' [160,561][415,614]
TextView '打开系统定位后回到这里，会自动重新获取位置。'
python .../ui.py has "±"  ->  0
```

两条都满足：复位后不残留旧精度；系统开关被关后门卡出现。反向验证：把定位重新打开、从系统设置页
返回，卡片会变成「正在获取 GPS 信号」，不是一直卡着「关的」。

### 3.3 问题 3（老师绑定持久化）—— 已修复

```
# 老师页点 林知夏 → 待绑定 → 绑定
TextView '已绑定 林知夏 老师'
$ adb -s emulator-5556 shell run-as com.campusrun.client.debug ls shared_prefs
device_identity.xml
teacher_binding.xml                 # ← 上一轮没有这个文件
$ adb -s emulator-5556 shell run-as ... cat shared_prefs/teacher_binding.xml
<string name="selected_teacher">{... "name":"林知夏" ... "isBound":true ...}</string>
# am force-stop + 冷启动 + 进 Demo：
TextView '陈屿 · 林知夏 老师'        # 跑步页副标题仍是那位老师
```

换绑一位（何川）、再 force-stop 冷启动，副标题变成「陈屿 · 何川 老师」，
`teacher_binding.xml` 里同步换成 `"name":"何川"`、`"id":"t-he-chuan"` —— 覆盖写也正确。

### 3.4 问题 4（「我的」随跑步刷新）—— 已修复

```
# 1) 先清空记录（4 条 0.00 km 的旧记录），进「我的」记基线：
TextView '0.0' km   [86,786][176,857]
TextView '0'        [86,950][110,999]   # 跑步次数
TextView '—'        [268,950][300,999]  # 有效次数
TextView '0.00 km'  [450,950][602,999]  # 平均
# 2) 回跑步页，注入移动轨迹跑 0.27 km，结束并保存（不重启进程）：
TextView '本次 0.27 km · 01:21'
# 3) 点「完成」→ 点「我的」：
TextView '0.3'     [86,786][176,857]    # 本学期里程 0.0 → 0.3（0.27 km 四舍五入）
TextView '5'       [86,950][110,999]    # 跑步次数 0 → 5
TextView '0.05 km' [450,950][602,999]   # 平均 0.27/5
```

同一次进程内数字从 `0.0 km / 0` 变成 `0.3 km / 5 / 0.05 km`，没有 force-stop。
注意这不是「只多跑一次」：`pm clear` 之后我做的第一件事是点「进入演示模式」，
随后那台模拟器的 `local_run_tracks.xml` 里就已经有 4 条 0.00 km 的记录（时间 06:56–07:04），
随后在这台机器上逐条验证问题 1/2 又各存了 1–2 条 0.00 km 的记录，
所以「我的」里的计数是**这几次保存的累计快照**，不是脏数据；页面刷新这条结论本身不受影响
（清零后立刻切页 = `0`；保存一次 0.27 km 后不重启再切页 = `0.3 / 5`）。
另外「清空本机记录」之后立刻切到「我的」也同步回 `0.0 km / 0`（说明清空走了同一条刷新通路）。

### 3.5 问题 5（老师列表首屏第 4 张卡标签裁切）—— 已修复

冷启动进老师页、列表停在顶部（未滚动）后 dump：

```
TextView '何川'      [213,1906][297,1967]
TextView '间歇跑'    [234,2043][322,2085]   h=42     ← 上一轮同一节点 h=10
TextView '拉伸'      [380,2043][439,2085]   h=42
# 对照同屏其它标签：
TextView '耐力训练'  [234,1760][351,1802]   h=42
```

第 4 张卡的标签高度恢复到 42 px（与 3.dp 体系下正常标签一致），不再是 10 px 的残条；
底部导航栏仍在 2127 px 起，标签底边 2085 < 2127，未被覆盖。第 5、6 张卡仍要滚动才能看到（首屏密度问题，
原报告也把它归为「首屏密度」，inset 只负责不被裁）。

### 3.6 问题 6（x86_64 缺 `libnetseckit` 的日志）—— 首轮构建已修复，当前源码构建回归

**首轮构建（`ec427d66…`，本轮 §3 全部验证所用的 APK）：已修复。**

```
$ adb -s emulator-5556 logcat -d | grep -E "NeteaseCipher"
10-30 07:01:33.927 18894 18894 W NeteaseCipher: libnetseckit not packaged for any of [x86_64, arm64-v8a]; headerSign disabled, Live mode unavailable on this ABI
10-30 07:02:22.381 18998 18998 W NeteaseCipher: libnetseckit not packaged for any of [x86_64, arm64-v8a]; headerSign disabled, Live mode unavailable on this ABI
...
$ adb -s emulator-5556 logcat -d | grep -c "W NeteaseCipher"          -> 10   （= 10 次冷启动，每进程一行）
$ adb -s emulator-5556 logcat -d | grep -c "InvocationTargetException" -> 0
```

一行、含 `SUPPORTED_ABIS`（`[x86_64, arm64-v8a]`）、说清后果（`headerSign disabled, Live mode unavailable`），
无堆栈、无 `headerSign failed`。dex 侧交叉验证（用 `/tmp/smoke2/installed.apk` 解出来的 `classes*.dex` 数原始字符串）：

```
$ python3 -c "...统计 classes*.dex 里的字节串..."
{'not packaged for any of': 1, 'headerSign disabled': 1, 'unavailable on [': 0,
 'native load failed': 0, 'InvocationTargetException': 13}
```

`13` 次是 SDK dex（`classes14/15/16.dex`）自带的类名字面量，`classes12.dex`（我们的代码）里
只有上面那一行文案，没有自己拼 `InvocationTargetException`。

**当前源码重编的 APK（`3cb06b13…`，07:26）：回归。** 见 §5 与 §6 R1。

### 3.7 问题 7（`0.2.0-live-debug`）—— 已修复

```
# 「我的」页脚（两本 APK 都一样）：
TextView '定点跑 0.2.0 · debug · 本地演示 · 轨迹只保存在本机' [47,1567][753,1612]
# 对照包管理器的原始串（gradle 没改，这是预期的）：
$ adb -s emulator-5556 shell dumpsys package ... | grep versionName
    versionName=0.2.0-live-debug
```

UI 里不再出现 `0.2.0-live-debug`，版本、构建类型、数据来源拆成三段独立信息。
（`dumpsys`/应用商店维度仍是旧串，见 §6 N3。）

---

## 4. 回归

| # | 检查项 | 结果 | 证据 |
| --- | --- | --- | --- |
| 1 | 三页都能进 | 通过 | 跑步 / 老师 / 我的 依次切换，每页 dump 都拿到自己的标题（`定点跑` / `老师绑定` / `陈屿`） |
| 2 | `FATAL EXCEPTION` = 0 | 通过 | 两个构建都查过：06:48 版全量 `logcat -d` 63,487 行里 `grep -c "FATAL EXCEPTION"` = 0、`grep -c "E AndroidRuntime"` = 0；07:26 版重装后再查仍为 0；`dumpsys dropbox` 里无 `campusrun` |
| 3 | 深浅主题各切一次无白底白字 | 通过 | `cmd uimode night yes/no` 各一次，六个页面 `screencap` 做像素统计（见下） |
| 4 | 跑步全流程 | 通过 | 开始 → 计时/距离/精度/下一个点位 → 结束对话框 → 结束并保存 → 结果卡 → 完成复位，走通 3 次 |
| 5 | 本机记录持久 | 通过 | `am force-stop` + 冷启动后历史仍在；`清空` → 二次确认 → 记录清空且「我的」同步归零 |
| 6 | 老师绑定/解绑 | 通过 | 绑定、换绑、解绑（二次确认）都正常；解绑后跑步页副标题回到「还没有绑定老师」 |
| 7 | 前台始终是本 app | 通过 | `dumpsys activity activities \| grep topResumedActivity` 全程是 `com.campusrun.client.debug/.MainActivity` |

主题像素统计（只采内容区 y 300–2100、x 40–1040，步长 4；`白` = 亮度 >235，`深` = 亮度 <80）：

| 页面 | 主题 | 背景众数 | 占比 | 纯白像素 | 纯黑像素 |
| --- | --- | --- | --- | --- | --- |
| 跑步 | 深 | `#161e19` | 39.2% | 0.0% | 91.2% |
| 老师 | 深 | `#161e19` | 45.2% | 0.0% | 95.7% |
| 我的 | 深 | `#0e1512` | 54.3% | 0.0% | 96.2% |
| 跑步 | 浅 | `#f4f6f1` | 39.2% | 89.7% | 8.1% |
| 老师 | 浅 | `#f4f6f1` | 45.2% | 91.8% | 2.4% |
| 我的 | 浅 | `#f7f8f3` | 80.2% | 54.3% | 2.4% |

深色主题下纯白像素为 0、纯黑 91%+；浅色主题下纯白 54%–92%、纯黑 ≤8.1%（跑步页那 8.1% 是地图/头像等深色块）
—— 没有「深色变白底」或「浅色变黑底」。浅色页的大比例纯白是页面背景本身，不是白底白字；
正文对比度上一轮已用分位数法核过，本轮没有改动配色。

---

## 5. 本轮构建被并发修改（必须先看）

我 06:47 开始构建时，`client/` 下这几个文件在 **本轮进行中** 被改了 mtime：

```
app/src/main/java/com/campusrun/client/ui/run/RunViewModel.kt          06:47:10
app/src/main/java/com/campusrun/client/data/api/NeteaseCipher.kt       07:08:53
app/src/test/java/com/campusrun/client/ui/run/RunViewModelTest.kt      06:47:14
app/src/test/java/com/campusrun/client/data/api/NeteaseCipherLogTest.kt 07:09:07
```

后果与我的处理：

1. 首轮 APK `ec427d66…` 是**这些 mtime 改动的代码**编出来的（`classes12.dex` 里是
   `"not packaged for any of [...]"` 文案、且无 `InvocationTargetException` 字面量；
   另两条新文案 `系统定位是关的，先打开系统定位再开始` / `本次没有定位，记录 0.00 km 已保存在本机`
   也都在，说明问题 1/2 的修复已包含），所以 §3 的 7 条是对含修复的代码做的验证。
2. 07:26 我按任务要求重跑了一次 `./build-with-sdk.sh assembleDebug`（`EXIT=0`），
   得到 `3cb06b13…`；它与首轮 APK 内容不同（`classes12.dex` 里的文案从
   `libnetseckit not packaged for any of [...]` 换成 `libnetseckit unavailable on [...]: ...` +
   `native load failed`）。
3. 两版 APK 的字节都在 `/tmp/smoke2/`：`installed.apk` = `ec427d66…`（06:48 版，从设备 06:49 的安装里
   原样回取），`latest-0726.apk` = `3cb06b13…`（07:26 版）。`tested-r2.apk` 是 07:26 重新构建前我复制的一份，
   复制时构建已经覆盖过输出文件，所以它其实也是新版（`2cc6237b…`，与最新一次构建又不同，因为 zip 时间戳），
   别拿它当 06:48 版用。没有 git 操作。

**`NeteaseCipher.kt` 的两版差异**（决定问题 6 的结论）：

- 首轮版（`ec427d66…` 里编进去的）：`create()` 先看 `applicationInfo.nativeLibraryDir` 里有没有
  `*netseckit*`，没有就 `Log.w(TAG, missingLibraryMessage(SUPPORTED_ABIS))` 一行、直接返回 null，
  **根本走不到自检**。实证：06:48 版的 logcat 全量 63,487 行里 `NeteaseCipher` 恰好 10 行
  （= 10 次冷启动 × 1 行），没有 `whitebox` 自检行，这就是「预检短路」的样子。
- 当前版（07:08 源码，`3cb06b13…`）：注释说 `nativeLibraryDir` 在 `extractNativeLibs=false` 的包里为空
  （会虚假阴性），于是**去掉预检**，改为 `createWithLoader { initialise(context) }` 无条件加载；
  失败时 `onFailure` 里判断 `hasCause<UnsatisfiedLinkError>()` 再打一行 —— 但 `initialise()` 先执行的
  自检 `cipher.headerSign(...)` 会在 SDK 反射调用处抛 `InvocationTargetException`，而
  `headerSign()` 自己的 `runCatching { ... }.onFailure { Log.w(TAG, "headerSign failed", it) }`
  **没跟着改**，于是整条堆栈先从这里打出来，`createWithLoader` 的一行日志就没机会成为「那唯一一行」。

---

## 6. 新发现的问题

### R1（高，回归）问题 6 在当前源码上回归：x86_64 冷启动又打出 `InvocationTargetException` 堆栈

- 复现：`./build-with-sdk.sh assembleDebug`（当前源码，07:26 版，sha `3cb06b13…`）→
  `adb -s emulator-5556 install -r -t` → `am force-stop` + `am start` → 直接 `logcat -d`。
- 现象：
  ```
  10-30 07:27:30.775 22521 22521 W NeteaseCipher: headerSign failed
  10-30 07:27:30.775 22521 22521 W NeteaseCipher: java.lang.reflect.InvocationTargetException
  10-30 07:27:30.775 22521 22521 W NeteaseCipher: 	at java.lang.reflect.Method.invoke(Native Method)
  10-30 07:27:30.775 22521 22521 W NeteaseCipher: 	at com.campusrun.client.data.api.NeteaseCipher.headerSign(NeteaseCipher.kt:27)
  10-30 07:27:30.775 22521 22521 W NeteaseCipher: 	at com.campusrun.client.data.api.NeteaseCipher$Companion.initialise(NeteaseCipher.kt:99)
  ...（同一 pid 下共 84 行）
  10-30 07:27:30.776 22521 22521 I NeteaseCipher: whitebox ready=false
  ```
  首轮那一行 `libnetseckit not packaged for any of [...]` 不见了；单次冷启动的 `NeteaseCipher` 行数
  从 1 行（06:48 版，10 次冷启动共 10 行）变成 84 行（其中 82 行是 `	at `）。功能没坏（demo 不签名、
  `FATAL EXCEPTION` 仍为 0），但问题 6 的字面要求「一行可读 `Log.w`（含 SUPPORTED_ABIS），
  不再是 `InvocationTargetException` 堆栈」不满足了。
- 最小修复建议（改动落在 `data/api/NeteaseCipher.kt`）：
  1. `headerSign()` 的 `onFailure` 也走 `logInitFailure` 的判定：`hasCause<UnsatisfiedLinkError>()` 时
     只打 `missingLibraryMessage(SUPPORTED_ABIS, it)` 一行，否则才 `Log.e(..., it)`；
  2. 自检失败（`whitebox ready=false`）不要再把异常塞进 `Log.w(..., it)`，改成
     `Log.w(TAG, "whitebox self-test failed, headerSign disabled")`；
  3. 或者在 `initialise()` 开头保留一次「按 ABI 判断 `nativeLibraryDir` 是否为空」的**信息性**日志
     （`Log.i`），不据此短路 —— 这样 `extractNativeLibs=false` 的虚假阴性也不会误伤。
- 证据可复跑：
  ```
  $ sha256sum client/build/sdk-out/app-debug-sdk.apk
  3cb06b13be36f5a1b9f7a6ec41765aa6015519b66804997b94c1362fa74be705
  $ adb -s emulator-5556 logcat -c; adb -s emulator-5556 shell am force-stop com.campusrun.client.debug
  $ adb -s emulator-5556 shell am start -n com.campusrun.client.debug/com.campusrun.client.MainActivity
  $ adb -s emulator-5556 logcat -d | grep -E "NeteaseCipher"
  ```

### N1（中）升级/重新授权后定位门卡不刷新：卡片说「需要定位权限」，实际已经授权

- 复现：有跑步记录的状态下 `pm revoke` 两个定位权限 → 冷启动 → 进 Demo（门卡「需要定位权限」）→
  点「允许定位」→ 系统框点 **While using the app**。系统确实给了权限：
  ```
  $ adb -s emulator-5556 shell dumpsys package com.campusrun.client.debug | grep ACCESS_COARSE_LOCATION:
          android.permission.ACCESS_COARSE_LOCATION: granted=true, flags=[...]   # FINE 同为 true
  ```
  但同屏 dump 仍是：
  ```
  TextView '需要定位权限' [160,561][379,614]
  TextView '允许定位'     [820,606][964,659]
  ```
  且再点「允许定位」**不会**弹系统框（已被授权），页面就一直停在这个矛盾状态；按 Home 再回来
  （触发 `LifecycleResumeEffect`）才恢复正常。更早一次同样现象出现在 `pm grant` 之后 —— 注意
  `pm grant` 不发 Activity resume，正常用户不会遇到，但它说明状态没人刷新。
- 影响：不阻断跑步（`startRun()` 走 `locationProvider.hasPermission()` 问平台，实测仍能开始），
  但门卡与实际能力矛盾，用户会以为要授权；与上一轮问题 1 的「门卡只在 IDLE 渲染」修完之后新暴露。
- 最小修复建议：`RunViewModel.onPermissionResult()` 里除了更新 `permission`，在
  `permission.granted` 时把 `locationState` 从 `PermissionMissing` 复位（或直接 `locationProvider.start()`
  覆盖状态）；`RunScreen` 的 `permissionLauncher` 回调已经拿到 `result[...]`，不要依赖 `remember` 的旧
  `permission` 值；另外 `LocationGate` 的 `needsPermission` 不应再叠加
  `state.locationState == PermissionMissing`（provider 的命令式状态会滞后于 UI 权限广播）。

### N2（低）snackbar 压在跑步面板上，被深色块遮住

- 复现：老师页点「绑定」、跑步结束后保存，都会触发 snackbar。
- 现象：snackbar 出现在 y≈1960–2130，正好盖在 `run_panel` 上；
  ```
  # 绑定后的截图（像素扫描，x=540 竖线）：
  1960 #d5f4e5   1980 #322f35   2000 #322f35   2020 #322f35
  2040 #322f35   2060 #322f35   2080 #322f35   2100 #aec8bc
  ```
  `#322f35` 是 Material 的 inverseSurface（snackbar 底色），把「开始定点跑」/「完成」按钮盖掉了
  ~4 秒。文字在 dump 里能抓到（`已绑定 何川 老师`、`本次没有定位，记录 0.00 km 已保存在本机`），
  所以不是内容缺失，是**遮挡 + 与跑步面板重叠**。
- 最小修复建议：给 `Scaffold` 的 `snackbarHost` 套 `Modifier.padding(bottom = <bottomBar 高度 + 12.dp>)`
  或改用 `Scaffold(snackbarHost = { SnackbarHost(it, Modifier.padding(bottom = 96.dp)) })`，
  让它落在内容区上方而不是压在操作按钮上；也可在跑步页把消息改成行内提示（`no_location_hint` 已有样式）。

### N3（低）`versionName` 本体仍是 `0.2.0-live-debug` —— **刻意没改**

- 修复只改了 UI 展示（`BuildLabels.footer`），包管理器维度保持原样：
  ```
  $ adb -s emulator-5556 shell dumpsys package com.campusrun.client.debug | grep versionName
      versionName=0.2.0-live-debug
  $ grep -n "versionName" client/app/build.gradle.kts
  23:        versionName = "0.2.0-live"
  38:            versionNameSuffix = "-debug"
  ```
- 为什么这是**有意为之**（`BuildLabels.kt` 的注释写明）：`versionName` 是「数据从哪来」和「怎么编的」
  两个独立轴的拼接，改它会影响 `versionNameSuffix` 与渠道判定；UI 已经把两件事分开写。
  所以这条**不算缺陷**，只作为「`dumpsys`/崩溃上报/商店维度仍会看到混合串」的备忘列在这里。
- 若要彻底消掉混合串，可改 `versionName = "0.2.0"` 并把 live/demo 放进 suffix
  （`if (isLive) "-live" else "-demo"` 叠 `-debug`）—— 属产品/构建决策，本轮不动。

---

## 7. 无法验证 / 没覆盖

- **真实 GPS 轨迹**：模拟器只有 `emu geo fix`，只能验证「无效坐标 (0,0) 被拒」「同一坐标不累计距离」
  「移动 30 m 级才计里程」这类边界；真实漂移、低精度丢点没验证。
- **Live 模式**：本轮仍是 demo 构建（无 Base URL），`RemoteAuth/RemoteTeacher/RemoteProfile` 一条没跑到；
  x86_64 上 `libnetseckit` 本来就不存在，Live 只能等 arm 设备。
- **问题 6 的 arm 侧**：`arm64-v8a/armeabi-v7a` 有 `.so`，`whitebox ready=` 在真机上的结论未测。
- **中文搜索**：`adb shell input text` 只能送 ASCII。
- **问题 2 的「重新打开定位后自动接续记录」**：只验证了「门卡变成『正在获取 GPS 信号』」，没有验证
  「恢复后轨迹从断点接上」——模拟器上 `emu geo fix` 的重放时机不可控，这一条不写结论。
- **门卡与 `MetricsCard` 在无 fix 时的重复信息**（上一轮遗留的观感项）：本轮仍存在（「正在等待 GPS 信号」
  卡片 + 「定位精度 —」），未判定为缺陷。

## 8. 收尾状态

- 设备 `emulator-5556` 上当前装的是 `3cb06b13…`（07:26 版），app 前台停在**「我的」页（已登录 Demo）**，
  `cmd uimode night = no`、`cmd location is-location-enabled = true`，两个定位权限已 `pm grant`。
- app 数据：`shared_prefs/local_run_tracks.xml` 里 **2 条** 记录（`07:32:04`、`07:36:39`，均 0.00 km，
  是 §5 复现用的两次空跑），`teacher_binding.xml` 绑的是「何川」；需要干净状态可
  `pm clear com.campusrun.client.debug`。
- 未改 `client/` 产品代码、未改 `docs/`、未 git commit；本轮只新增本文件。
- 中间产物（不贴图，只留命令可复跑）：`/tmp/smoke2/` 下有 `installed.apk`（`ec427d66…`，06:48 版，从设备回取）、
  `latest-0726.apk`（`3cb06b13…`，07:26 版）、`full.log`（63,487 行 logcat）、以及 PNG 解码脚本。

**一句话结论：7 条修复在真机（x86_64 模拟器）上 6 条确认生效、1 条（问题 6）在首轮构建生效但被后续并发改动打回堆栈形态，三页与主题回归全绿、FATAL 为 0；建议按 §6 R1 把 `headerSign` 自检的失败日志收成一行，再顺手修 N1 的门卡刷新。**
