---
name: emulator-live-mode-manual-login
description: 联调一律 Live 模式，装完停在登录页等人工登录
created: 2026-11-23
reviewed: 2026-11-25
---

# 模拟器联调：一律 Live 模式，登录交给人工

- **只有 Live 一条渠道**：演示模式已于 2026-11-24 整体删除。构建必须带 `-PSPORTS_WORLD_API_BASE_URL=https://run.gxapp.iydsj.com`；不带该参数编出的包启动即在 `AppContainer.init` 的 `check` 处报错——宁可不能启动，也不要录一场永远送不出去的跑。
- 装完 debug 包后**停在登录页等用户手动登录**（含 GeeTest 滑块）。**不要替用户输入凭据。**
- debug 构建只要外部 files 目录里存在**精确文件名** `autologin.json` 就自动 `signIn`；改成 `.real`/`.hold` 后缀不算禁用，禁用必须让这个精确名不存在（冷启动会消耗一次登录窗口）。
- **Live 只能在 arm 设备验**：`libnetseckit-4.2.4.so` 只打包了 arm64-v8a / armeabi-v7a，x86_64 AVD 上没有，`headerSign` 恒不可用。不要为 x86_64 造假白盒，最多加可读日志说明能力缺失。
- `adb push` 到 `/sdcard/...` 必须加 `MSYS_NO_PATHCONV=1`，否则 Git Bash 会把路径改写成 `C:/Program Files/Git/sdcard/...`。
