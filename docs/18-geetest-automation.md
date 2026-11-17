# GeeTest v4 滑块自动完成：客户端实现与复现

日期：2026-10-30。对象：客户端 `client/`（Kotlin + Compose，自建 WebView 承载 GeeTest 页面）。
契约本身见 [`docs/14-login-contract.md`](14-login-contract.md)（`checkGeeUse → GeeTest → geevalidate →
login` 共用同一 UUID），本文不重复。实验数据见
[`analysis/findings/2026-10-30-geetest.md`](../analysis/findings/2026-10-30-geetest.md)。

---

## 0. 结论速览

| 问题 | 结论 |
| --- | --- |
| 能不能用纯 JS 过 | **不能**。页内 `dispatchEvent` 产生的事件 `isTrusted=false`，SDK 全丢，`/verify` 永不触发 |
| 那用什么拖 | 原生 `MotionEvent` + `WebView.dispatchTouchEvent`，坐标 = 手柄中心（view px） |
| 缺口怎么找 | 页面内把 `background-image` 重绘到 canvas，用 slice 的 **alpha 掩码**与背景**暗度**做相关，取出缺口左上角 |
| 拖到哪 | 由页面实时回报 slice 的 `getBoundingClientRect().x`，闭环逼近缺口左边缘，**只许向右** |
| 什么时候能拖 | 必须等入场动画结束（slice 从右端滑回起点并静止 ≥400 ms） |
| 过冲了怎么办 | 没救。只能重开一次挑战（计入 3 次尝试预算） |
| 结果 | 真机 17/17 通过；单次尝试 15/17；≤2 次尝试 100%；真实账号闭环 `geevalidate 200 → login 200 → student/get/class 200` |

---

## 1. 页面与三层架构

```
LoginScreen ──signIn──▶ RemoteAuthRepository
                          │ checkGeeUse(data=false)
                          ▼
                    GeeTestSolver (GeeTestLauncher / GeeTestActivity)
                          │  Intent + 结果
                          ▼
   GeeTestActivity ──WebView──▶ gt4-index.html (assets)
        │                          ├─ gt4.js            (GeeTest SDK 1.9.9 内联副本)
        │                          └─ initGeetest4 → captchaObj
        ├─ JSInterface.gt4Notify / gt4AutoReport   ← page → host
        ├─ evaluateJavascript(...)                 → host → page
        └─ GeeTestTouchInjector.dispatchTouchEvent  (原生拖动)
```

页面本身是官方 `gt4-index.html`（未改动），参数经 `?x=<urlencoded json>` 传入；
`product=bind`、`captchaId=3b02ad39bd099fd3a8336d9347a189ab`（见 `GeeTestConfig`）。

**为什么分三层**：图片解析只有页面拿得到（跨域图片 + 画布尺寸），输入只有原生能给可信事件，
两者的连接点就是「页面回报 slice 实际位置」这一条通道。

---

## 2. 自动化时序

```
host                                page
 │  load gt4-index.html               │
 │◀──────────── ready ────────────────│  captchaObj.onReady
 │  captchaObj.showCaptcha()          │
 │  __gt4auto.waitSettled(12000)      │  等 slice 静止 400ms
 │◀────────── settled{x} ─────────────│
 │  __gt4auto.measure()               │
 │◀─ measure{notchLeft,sliceX,...} ───│
 │  __gt4auto.watchSlice()            │  每帧回报 slice.x
 │  ACTION_DOWN(手柄中心)              │
 │  ACTION_MOVE(前进 55% 剩余距离) ×N  │
 │◀────────── slice{x} ───────────────│
 │  …剩余 ≤2.5 CSS px → ACTION_UP      │
 │◀──────────── result ───────────────│  captchaObj.onSuccess
 │  geevalidate → login               │
```

超时：`DEFAULT_TIMEOUT_MILLIS = 8000`（从按下开始计），`maxAttempts = 3`。

---

## 3. 缺口定位（`gt4-autosolve.js`）

1. `geetest_bg` / `geetest_slice_bg` 的 `background-image` URL → `new Image()`（`crossOrigin='anonymous'`）→
   canvas → `getImageData`。图片来自 `static.geetest.com` 且带 CORS 头，**不污染画布**；
   若被污染，`measure()` 回报 `canvas-tainted`，宿主转走截图路径（§6）。
2. 背景图转暗度 `dark = 255 - luma`；slice 图取 alpha ≥128 为掩码。
3. 对每个候选位置计算 `掩码内平均暗度 - 掩码外平均暗度`，取最大值，再在其 ±2 px 内做一次精修。
   刻意**不用** slice 的 RGB（同一张图里几乎恒定）与背景亮度做 NCC——那会把平坦的亮区当缺口。
4. 输出（页面 CSS px）：

| 字段 | 含义 |
| --- | --- |
| `gapX` | 缺口在**背景图内**的 x（图像像素） |
| `bgX` / `scale` | 背景元素左边缘 / 图像像素→CSS 的缩放 |
| `notchLeft` | `bgX + scale * gapX`，缺口在**页面 CSS** 的绝对位置 |
| `sliceX` / `sliceW` | slice 左边缘 / 宽度（CSS） |
| `btnX/btnY/btnW/btnH` | 手柄按钮矩形（CSS），`btnX` 已是中心 |
| `score` | 相关得分；<18 视为弱匹配，不拖 |

> 早期版本把 `slice 图内 glyph 的左偏移` 从 `dx` 里减掉，但那一步算错了坐标参考系，
> 导致每次偏 9–15 px。现在**完全不看 glyph 内部偏移**：直接比较「slice 元素左边缘」与「缺口
> 绝对位置」，闭掉这一整类错误。

---

## 4. 拖动（`GeeTestTouchInjector`）

每步：读回 slice 的 x → 剩余 = `notchLeft - sliceX`（CSS）→ 步长 = `剩余 × 0.55`，夹在
`[2 px, 55 CSS px]`；发一条 `ACTION_MOVE`；剩余 ≤ `TOLERANCE_CSS (2.5)` 时 `ACTION_UP`。

- **只许向右**：实测往回拉 slice 不动（`need=-111` 时连发 4 次全部无效），所以步长上限
  保证收敛不过冲；万一过冲，注入器立即 `ACTION_UP` 而不是继续拉。
- **时间戳**：`MotionEvent.obtain(now, now, ...)`，`eventTime` 取发送时刻。早期用
  计划时间戳，被调度延迟污染后轨迹不单调，SDK 会丢。
- **按下未命中**：连续 6 步 slice 完全没动且指针仍在起点 40 px 内 → 抬手重按一次。
- **垂直抖动**：亚像素正弦，随行程衰减，避免「水平直线」这种机器特征。
- **取消**：`remainingCss()` 返回的页面已重载/已解出时发 `ACTION_CANCEL`。

坐标：`view_px = css × (webView.width / innerWidth)`。实测 945/420 = 2.25 = `devicePixelRatio`，
但代码不硬编码 dpr，`pageWidthCss` 来自页面回报（`settled`/`measure` 都带 `innerWidth`）。

---

## 5. 判据与重试（`GeeTestRetryState` / `GeeTestRetryMachine`）

- 成功判据只有一个：页面 `onSuccess` → `captchaObj.getValidate()` → bridge `result`。
- 失败（无缺口、弱匹配、拖动后 8 s 无结果、`onError/onFail`）→ `recordFailure()` →
  `reloadChallenge()` 重载页面，计数 +1。
- 3 次用尽 → `Exhausted`，界面给「再试一次 / 返回」，同时**手动拖拽始终可用**。
- 开关（`geetest_auto_switch`，默认自动）：关掉即 `handOverToUser()`，正在跑的闭环在下一个
  步进检查时停手；重新打开 `reset()` 重新计次。

单测覆盖：`GeeTestRetryMachineTest`（预算、手动接管、中途关开关、reset）、
`GeeTestDragTest`（坐标换算、`ease` 单调且不跳变）、`GeeTestPayloadTest`（4 字段解析与拒绝）。

---

## 6. 截图回退（`PixelCopy` 路径）

当页面拿不到自己图片（画布污染、`background-image` 不是 URL）时：

1. `PixelCopy` 抓 WebView 矩形 → RGBA → base64 交给页面；
2. `gt4-measure.js` 在整幅截图里按颜色/边缘找缺口与 slice 的裁剪框，输出 `dx`（设备像素）；
3. 注入器以 `scale=1`、`remainingCss = dx` 一次性拖到位。

触发条件写在 `onMeasureReported()`：`reason ∈ {canvas-tainted, no-image-url}`。
本轮真机未触发（画布始终干净），因此这条路径只有单测与桌面验证，属**未在真机确认**。

---

## 7. 已知失败模式

| 现象 | 根因 | 处理 |
| --- | --- | --- |
| 事件到了但 slice 不动、无 `/verify` | 入场动画未结束，SDK 闸门未开 | `waitSettled()` 等静止 400 ms |
| slice 跟随拖动，但释放后 `result:fail` | 释放点偏 9–15 px（按下时 slice 被平移） | 途中读回真实位置，闭环逼近 |
| 需要往回修正时完全无响应 | 滑块只响应向右 | 步长封顶，从左侧收敛 |
| 页内 JS 拖动从不触发 `/verify` | `isTrusted=false` | 原生注入 |
| `Cannot read properties of undefined (reading 'measure')` | `<script src>` 注入是异步的，`measure()` 抢跑 | `loadHelpers()` 内联求值 helper 源码 |
| `measure raw={}` | `evaluateJavascript` 不等 Promise | 结果改走 `JSInterface.gt4AutoReport` |
| `attempt 1 failed: 页面未返回滑块位置` | 回报里没有 `btnW` | 回报补 `btnW/btnH`，缺失时显式失败 |
| 快照拖动基准：freeform 窗口原点每次启动都变（`[1622,132]`/`[2140,132]`） | MIUI 自由窗口 | 注入用 view 内坐标，不依赖窗口原点 |
| 主机 headless 直接调 `/verify` 返回 `60500` | 该出口 IP 的会话被封 | 只在真机跑 |
| `login button clicked isLive=false` | 某次不带 `-P...` 的构建把 Base URL 写成空串 | `build-with-sdk.sh` 构建后校验 `BuildConfig.java` |

---

## 8. 复现步骤

```bash
# 0) 依赖：adb 设备已授权；MIUI 的「USB 安装」确认框需要自动点掉（见下）
export D=0586D49041A00540

# 1) 构建（必须带 URL，否则会进 demo 模式）
cd client && SPORTS_WORLD_API_BASE_URL=https://run.gxapp.iydsj.com ./build-with-sdk.sh assembleDebug
#   产物 client/build/sdk-out/app-debug-sdk.apk

# 2) 安装（MIUI 会弹「继续安装」，用 uiautomator 读坐标后点）
( adb -s $D install -r -d client/build/sdk-out/app-debug-sdk.apk & )
sleep 3
adb -s $D shell uiautomator dump /sdcard/ui.xml
adb -s $D shell cat /sdcard/ui.xml | grep -o 'text="继续安装"[^>]*bounds="[^"]*"'

# 3) 三处都必须回读，缺一不可
adb -s $D shell dumpsys package com.campusrun.client.debug | grep lastUpdateTime
adb -s $D pull $(adb -s $D shell pm path com.campusrun.client.debug | sed 's/package://' | tr -d '\r') /tmp/a.apk
unzip -l /tmp/a.apk | grep classes16.dex          # SDK dex 必须在
grep 'SPORTS_WORLD_API_BASE_URL =' \
  client/app/build/generated/source/buildConfig/debug/com/campusrun/client/BuildConfig.java

# 4) 触发登录：files/autologin.json 一旦存在，debug 包启动即自动登录
adb -s $D shell "printf '{\"account\":\"<acct>\",\"password\":\"<pwd>\"}' \
  > /sdcard/Android/data/com.campusrun.client.debug/files/autologin.json"
adb -s $D shell am force-stop com.campusrun.client.debug; adb -s $D logcat -c
adb -s $D shell am start -n com.campusrun.client.debug/com.campusrun.client.MainActivity

# 5) 看结果（约 45 s）
adb -s $D logcat -d | grep -E "GeeTestWeb: (attempt=|approach|solved)|geevalidate|v70100/login|get/class"
#   期望：approach 若干行 → solved; attempts=N → geevalidate 200 error:10000
#        → login 200（token） → /api/v69/student/get/class 200
```

页面侧调试（可选）：`WebView.setWebContentsDebuggingEnabled(true)` 已开；
`adb forward tcp:9333 localabstract:webview_devtools_remote_<pid>`，再用 Playwright
`connectOverCDP('http://127.0.0.1:9333')` 即可在页面里跑 `__gt4auto.debug()` /
直接采样 `slice` 的 `getBoundingClientRect().x`。

---

## 9. 文件索引

| 文件 | 作用 |
| --- | --- |
| `ui/auth/GeeTestActivity.kt` | 承载页面、桥、时序、重试编排 |
| `ui/auth/GeeTestTouchInjector.kt` | 原生 MotionEvent 闭环拖动 |
| `ui/auth/GeeTestLauncher.kt` | `GeeTestSolver` 实现（Activity + 结果） |
| `data/auth/GeeTestDrag.kt` | 坐标换算、缺口目标、`ease` |
| `data/auth/GeeTestRetryState.kt` | 尝试预算与状态机 |
| `data/auth/GeeTestPayload.kt` | `getValidate()` 四字段解析 |
| `data/auth/GeeTestSettings.kt` | 自动/手动开关（默认自动） |
| `assets/gt4-autosolve.js` | 缺口定位、实时位置回报、静止等待 |
| `assets/gt4-measure.js` | 截图回退的缺口定位 |
| `assets/gt4-index.html`, `assets/gt4.js` | 官方页面与 SDK（未改动） |

---

## 10. 未完成 / 风险

1. **单次尝试 88%（15/17）**：两次失败样本都是「按下未命中手柄、slice 不动」。最终包的 5 次
   全部一次过，重按逻辑未再被触发；若重按后仍不中，本轮尝试作废（预算 3 次，故整体仍 100%）。
   可以把重按放宽成多次，代价是拖得更久、更像机器。
2. **截图回退路径未真机验证**（画布未被污染，从未触发）。
3. **`ease()` 目前只用于参考**：闭环步长本身已经决定轨迹形状，`ease` 是留给开放环路径的。
4. **凭据不在仓库**：`autologin.json` 由操作者提供；本仓库示例一律用 `<probe-account>/probe`。
5. **`docs/14`、`docs/15` 未改动**（按约束）。

## 11. 桌面复现：runner 用 ego-browser 过滑块

`runner/` 不在 Android 上跑，所以客户端那套 MotionEvent 注入口用不上。同一套算法换了一个执行环境：
`tools/geetest/solve.mjs` 由 `ego-browser nodejs` 启动（Chromium 156），把 APK 里抽出来、已落在
`tools/geetest/assets/` 的官方 `gt4-index.html` + `gt4.js` 用本地 http 服务喂给页面（`file://` 的 origin
是 `null`，取图会被 CORS 挡），
页面内跑 `client/app/src/main/assets/gt4-autosolve.js` 的 `measure()`，再用 CDP 的真实鼠标事件拖动。

分工与 §1 的三层一致，只是「原生输入」换成了 CDP：

| 层 | Android | 桌面 |
| --- | --- | --- |
| 页面与 SDK | assetLoader 拦 `appassets.androidplatform.net` | `http://127.0.0.1:<port>/gt4-index.html?x=…` |
| 缺口定位 | `gt4-autosolve.js` `measure()` | 同一个文件，`page.evaluate((0, eval)(src))` |
| 输入 | `MotionEvent` + `dispatchTouchEvent` | `Input.dispatchMouseEvent`（pressed/moved/released） |
| 结果 | `JSInterface` → bridge | 直接读 `captchaObj.getValidate()` |

六处与 Android 不同、值得记下来的地方：

1. **`measure()` 返回对象里的 `btnX` 是按钮左边缘**（`result.btnX = btnRect.x`），report 里的才是中心。
   按左边缘按下 SDK 不响应，slice 一步不动。按压点用 `btnRect.x + btnRect.w / 2`。
2. **`page.mouse.move()` 每次约 900 ms**（agent 光标动画），够把一次闭环拖动拖到 9 s 并超时。改用
   `page.cdp('Input.dispatchMouseEvent')` 手发事件：`isTrusted` 仍为 true，单步 16–30 ms。
3. **窗口内布局很小**：`innerWidth=2752`、dpr=1.25 时背景元素只有 301.8×201.3 CSS px，图片 300 px
   宽（`scale≈1.006`），缺口精度 ±2 CSS px 以内。由 `measure()` 的 `notchLeft` 直接给页面绝对坐标，
   不需要 dpr 换算。
4. **每次尝试都要新文档**：对同一 URL 再 `goto()` 可能被当成 no-op，拿到的还是上一个挑战（slice 停在
   半路，剩余距离算成负数）。第 2 次起用 `reload()`，并在 init script 里写 `__gt4bootAt`，等它变大才继续。
5. **`/verify` 失败是哑的**：页面只收到 `{type:"fail",data:{captchaId,lotNumber,captchaType:"slide",failCount}}`，
   没有错误码。挂 `XMLHttpRequest`/`fetch` 钩子抓不到这个请求（SDK 不走这两条），所以只能靠 `fail` 消息兜底。
6. **缺口相关得分是可用信号**：解开的挑战 `score` 在 67–98，明显测错的在 50–61。脚本对 `score < 65`
   直接放弃这次挑战、重载，不再拿一个错误候选去耗一次 `/verify` 失败。

单次尝试不是必过：置位正确（释放点与 `notchLeft` 差 ≤2.5 px）时也会被 `/verify` 判 fail，看起来是轨迹与
环境指纹的联合判定，与像素精度无关。默认 4 次尝试；本会话出现过连续 3 次 fail 的窗口，也出现过重跑即过的
窗口，所以失败时重跑一次比盯着一次 run 调参划算。产物 `runner/state/geetest-result.json` 同时给两种字段名：
`lotNumber/captchaOutput/passToken/genTime`（`geevalidate` body 用这套，见 `docs/14` §5.2）和
`lot_number/...`（SDK 原样，便于对照）。
