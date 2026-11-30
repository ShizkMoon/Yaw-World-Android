---
name: geetest-automation
description: GeeTest v4 滑块自动化（客户端内）：透明浮层、纯 JS 过不了必须原生注入、缺口定位算法、闭环拖动、重试预算与 uuid 绑定
updated: 2026-11-30
---

# GeeTest v4 滑块自动化

## 呈现：透明浮层，不是页面（2026-11-30 改）

`ui/auth/GeeTestPanel.kt` 用 Compose `Dialog`（`usePlatformDefaultWidth=false`）承载**全屏透明 WebView**，验证码组件本体浮在登录页上——官方 bind 产品的形态。三个坑：

- **Compose 1.8.x 的 `DialogProperties` 没有 dim 参数**：`decorFitsSystemWindows=false` 时 DialogWrapper 选 `FloatingDialogWindowTheme` 主题，其中 `android:backgroundDimEnabled=true`。它叠在 SDK 自己的网页遮罩上会出一圈「更黑的矩形」（WebView 边界）。修法：`DialogWindowProvider.window.setDimAmount(0f)` + `clearFlags(FLAG_DIM_BEHIND)`，只留 SDK 的遮罩。
- **WebView 必须全屏**：`showCaptcha()` 弹出的完整面板画在网页 viewport 里，WebView 只占一块矩形时面板被裁剪且 SDK 遮罩只剩一块。
- **点遮罩取消**：SDK 对外点触发 `onClose` → 桥 `close` → `GeeTestOutcome.Cancelled`，登录链回流错误「已取消安全验证」（真机 iQOO 实测）。

挑战生命周期在 `GeeTestPanelHolder`：`attach()`（首次组合，重置重试并加载）与 `releaseWebView()`（onDispose）成对；`AndroidView.factory` 创建 WebView 时自己 `loadUrl`，`attach()` 里的 reload 只对复用生效。

自动求解开关在「我的」页（`ProfileScreen` 的 `GeeTestAutomationRow`，`AppContainer.geeTestSettings` 单例），debug 包可见；弹窗内不再嵌开关。

## 核心约束

- **纯 JS 过不了**：页内 `dispatchEvent` 的事件 `isTrusted=false`，SDK 全丢，`/verify` 永不触发。必须原生 `MotionEvent` + `WebView.dispatchTouchEvent`（Android）或 CDP 真实鼠标事件（桌面）。
- **拖动只许向右**：往回拉 slice 不动；闭环逼近（每步读回 slice 真实 x，步长 = 剩余 × 0.55，夹在 [2, 55] CSS px），从左侧收敛保证不过冲。过冲没救，只能重开挑战。
- **必须等入场动画结束**：slice 从右端滑回起点并静止 ≥400 ms（`waitSettled`）才能拖。
- **成功判据唯一**：页面 `onSuccess` → `captchaObj.getValidate()` 四字段齐（`lot_number/pass_token/gen_time/captcha_output`），任一为空算失败。
- **`geevalidate` 把验证状态挂在 uuid 上**：`checkGeeUse`、`geevalidate`、`login` 三个请求必须用同一个 uuid（客户端在 `RemoteAuthRepository` 生成一次），换 uuid 等于白验（[[login-flow-contract]]）。

## 缺口定位（页面内 `gt4-autosolve.js` 的 `measure()`）

背景图重绘到 canvas，slice 取 alpha ≥128 做掩码，与背景暗度做相关取缺口左上角；±2 px 精修。**刻意不用 slice 的 RGB 与背景亮度做 NCC**——那会把平坦亮区当缺口。`score` 是可用信号：Android <18 不拖；桌面 <65 直接换挑战不拖。输出 `notchLeft`（缺口在页面 CSS 的绝对位置）、`sliceX`、`btnX/btnY/btnW/btnH`。

## 重试预算

Android 3 次。失败（无缺口、弱匹配、拖动后超时无结果、`onError/onFail`）→ reload 换新挑战。预算用尽给「再试一次」，**手动拖拽始终可用**；开关 `geetest_auto_switch` 默认自动，关掉即停手交人工。

## 截图回退（PixelCopy 路径）

页面拿不到自己图片（画布污染 `canvas-tainted` / 无 image URL）时：`PixelCopy` 抓 WebView → base64 交页面按颜色/边缘找缺口 → 一次性拖到位。**未在真机触发过**（画布始终干净），只有单测与桌面验证。

## 文件落点

Android：`ui/auth/GeeTestPanel.kt`（面板+holder）、`ui/auth/GeeTestLauncher.kt`（挂起等待）、`ui/auth/GeeTestTouchInjector.kt`、`data/auth/GeeTest*`、`assets/gt4-index.html`（官方未改动副本）与 `gt4-autosolve.js`。`GeeTestActivity` 已于 2026-11-30 随弹窗化删除（manifest 声明一并删）。曾经的桌面求解器 `tools/geetest/`（ego-browser + CDP 真实鼠标）已于 2026-11-28 随原验证 CLI 的密码登录链退役（会话改从模拟器 debug 包导入），滑块由 app 自己过；桌面坑位结论随 git 历史可考。

诊断日志标签 `GeeTestWeb` / `GeeTestAuto` / `GeeTestPanel` 已进 `LogCollector.TAGS` 白名单（2026-11-30 补，此前 full-1.log 里看不到极验轨迹）。
