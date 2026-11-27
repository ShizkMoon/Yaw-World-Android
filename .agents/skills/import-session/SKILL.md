---
name: import-session
description: Use when a runner command (core's e2e CLI) or any Windows-side consumer needs the Sports World login state — reuses .agents/secrets/session.json when it is present and valid, otherwise pulls the debug app's prefs from the emulator over adb run-as (auto-starts the AVD, chains the fill-login skill when the app is signed out) and writes the params file. Never prints the token.
metadata:
  version: "1.0.0"
  date: "2026-11-28"
---

# 导入登录态（模拟器 debug 包 → runner 登录参数）

core 只接收调用方传参：它既没有密码登录，也不接触模拟器。Windows 侧的登录参数由本技能编排——从模拟器上已登录的 debug 包把会话取出来，写成 `.agents/secrets/session.json`，runner 的每条命令都从这份文件读参数（`SessionParams`，形状契约见 [[runner-e2e]]）。滑块由 app 自己过，token 与 app 的 `deviceId` 的绑定原样保留，10121 单设备保护因此不触发。

## 用法

```bash
python .agents/skills/import-session/scripts/import_session.py           # 有会话直接用；没有就拉
python .agents/skills/import-session/scripts/import_session.py --force   # 无条件重新拉取
python .agents/skills/import-session/scripts/import_session.py --check   # 只报告状态，不写文件
```

三态流程（脚本自动走完）：

1. **有且有效**：`.agents/secrets/session.json` 存在、token 与 deviceId 非空 → 打印脱敏摘要直接退出（0）。runner 各命令立刻可用。
2. **没有或失效**：确保有可用设备（没有就自动拉起 AVD `campusrun_test` 并等开机，可用 `AVD_NAME` 换目标），`adb exec-out run-as com.campusrun.client.debug cat` 拉两份 prefs 原样存进 `.agents/secrets/`（`session_store.xml`、`device_identity.xml`），解析出 token/uid/account/unid/server/deviceId 写参数文件。
3. **app 未登录**（session 键缺失或 token 空）：退出码 2，先跑 `fill-login` 技能填表并**提交登录**（滑块由 app 自动过），等 app 进入已登录态再重跑本脚本。

## 规则

- token 只落盘（`.agents/secrets/`，整目录 gitignore），从不打印、不进 transcript；账号只出现掩码（前三后二）。
- `ANDROID_SERIAL` / `ADB` / `ANDROID_SDK_ROOT` / `EMULATOR` / `AVD_NAME` 环境变量可覆写默认定位；多设备时先设 `ANDROID_SERIAL`。
- **`logout` 会释放 app 当前这个登录会话**（同一个 token）——除非明确要登出，不要对导入的会话跑 `runner logout`。
- release 包不可 `run-as` 读取，也没有导出入口——凭据只存在于模拟器的私有目录，这是安全优点，不要给 release 加导出。
- token 服务端失效（runner 报认证类拒绝）时 `--force` 重拉即可；模拟器上重新登录过就再跑一次本脚本。
- 参数文件损坏（runner 启动即 panic 提示形状不符）同样 `--force` 重拉，不要手改参数文件凑合。

## Files

- `scripts/import_session.py` — 三态全流程；实体引用（`&quot;`、`&#NNN;`）由 `xml.etree.ElementTree` 解码，`UserSession` JSON 只提取 token/uid/account/unid/server，`unid` 空则 0。
- 产出三份文件，全部在 gitignore 的 `.agents/secrets/`：两份原始 prefs XML + `session.json`（参数文件）。

## Status

2026-11-28 模拟器（campusrun_test / emulator-5554）实测：app 已登录态下拉取 → 参数文件写出 → `runner fetch-points --keep-going` 全链通过（`runModePolicy` 的 11016 为业务拒绝、与登录态无关，`zonelist` 4 跑区、`geofence` 1 围栏全过），10121 未触发；重复运行走「有且有效」出口直接返回。
