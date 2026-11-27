---
name: geetest-automation
description: GeeTest v4 滑块自动化（客户端内）：纯 JS 过不了必须原生注入、缺口定位算法、闭环拖动、重试预算与 uuid 绑定
updated: 2026-11-28
---

# GeeTest v4 滑块自动化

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

Android：`ui/auth/GeeTest*`、`data/auth/GeeTest*`、`assets/gt4-index.html`（官方未改动副本）与 `gt4-autosolve.js`。曾经的桌面求解器 `tools/geetest/`（ego-browser + CDP 真实鼠标）已于 2026-11-28 随 runner 密码登录链退役——runner 的会话改为从模拟器 debug 包导入（[[runner-e2e]]），滑块由 app 自己过；桌面坑位结论随 git 历史可考。
