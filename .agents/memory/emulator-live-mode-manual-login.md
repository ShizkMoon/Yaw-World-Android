---
name: emulator-live-mode-manual-login
description: 联调一律 Live 模式，装完停在登录页等人工登录
created: 2026-11-23
reviewed: 2026-11-23
---
# 模拟器联调：一律 Live 模式，登录交给人工

- **一律 Live 模式**，不要演示模式。演示账号的校名是虚构的，不在任何清单里，按学校加载路网这类功能在演示模式下验证不了。
- 构建要带 `-PSPORTS_WORLD_API_BASE_URL=https://run.gxapp.iydsj.com`；不带该参数就是演示渠道。
- 装完 debug 包后**停在登录页等用户手动登录**（含 GeeTest 滑块）。**不要替用户输入凭据。**
- `adb push` 到 `/sdcard/...` 必须加 `MSYS_NO_PATHCONV=1`，否则 Git Bash 会把路径改写成 `C:/Program Files/Git/sdcard/...`。
