---
name: extract-session
description: Use when Windows-side experiments or scratch-draft verification scripts need the Sports World login state — reuses .agents/secrets/session.json when it is present and valid, otherwise pulls the debug app's prefs from the emulator over adb run-as (auto-starts the AVD, chains the fill-login skill when the app is signed out) and writes the params file. Never prints the token.
metadata:
  version: "2.0.0"
  date: "2026-11-28"
---

# 提取登录态（模拟器 debug 包 → 登录参数文件）

Windows 侧实验（`.scratch/` 草稿验证、协议实验脚本）需要的登录参数由本技能从模拟器上已登录的 debug 包提取：`adb run-as` 拉两份 prefs 原样落盘，解析出 token / uid / account / unid / server / deviceId 写成 `.agents/secrets/session.json`。滑块由 app 自己过，token 与 app 的 `deviceId` 的绑定原样保留，10121 单设备保护因此不触发。

## 用法

```bash
python .agents/skills/extract-session/scripts/extract_session.py           # 有会话直接用；没有就拉
python .agents/skills/extract-session/scripts/extract_session.py --force   # 无条件重新拉取
python .agents/skills/extract-session/scripts/extract_session.py --check   # 只报告状态，不写文件
```

三态流程（脚本自动走完）：

1. **有且有效**：`.agents/secrets/session.json` 存在、token 与 deviceId 非空 → 打印脱敏摘要直接退出（0）。
2. **没有或失效**：确保有可用设备（没有就自动拉起 AVD `yaww_test` 并等开机，可用 `AVD_NAME` 换目标），`adb exec-out run-as gh.shizkmoon.yawworld.debug cat` 拉两份 prefs 原样存进 `.agents/secrets/`（`session_store.xml`、`device_identity.xml`），解析写参数文件。
3. **app 未登录**（session 键缺失或 token 空）：退出码 2，先跑 `fill-login` 技能填表并**提交登录**（滑块由 app 自动过），等 app 进入已登录态再重跑本脚本。

## 产物形状

`.agents/secrets/session.json`：`token`（必填）、`uid`（数字）、`account`、`unid`（app 存的是字符串，技能归一成数字，空则 0）、`server`（网关覆盖，无则 `null`）、`device_id`（必填——提取自 app，与 token 绑定，实验请求应原样带着它以避开 10121）。原始 prefs XML（`session_store.xml`、`device_identity.xml`）与参数文件同目录，草稿实验可直读。

## 规则

- token 只落盘（`.agents/secrets/`，整目录 gitignore），从不打印、不进 transcript；账号只出现掩码（前三后二）。
- `ANDROID_SERIAL` / `ADB` / `ANDROID_SDK_ROOT` / `EMULATOR` / `AVD_NAME` 环境变量可覆写默认定位；多设备时先设 `ANDROID_SERIAL`。
- release 包不可 `run-as` 读取，也没有导出入口——凭据只存在于模拟器的私有目录，这是安全优点，不要给 release 加导出。
- token 服务端失效时 `--force` 重拉；模拟器上重新登录过就再跑一次本脚本。
- 参数文件损坏（形状不符）同样 `--force` 重拉，不要手改参数文件凑合。

## Status

2026-11-28 模拟器（旧 AVD campusrun_test / emulator-5554）实测——AVD 现名 yaww_test，此处为当时快照：提取 → 参数文件写出 → 脱敏摘要正常，`--check` 出口正常；app 未登录态退出码 2 走 fill-login 链。原验证 CLI 退役后本技能保留纯提取职能，产物供 `.scratch/` 草稿验证使用。
