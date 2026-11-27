---
name: emulator-debugging
description: 模拟器/真机联调事实：Live 渠道与手动登录、arm-only 白盒、adb 坑、真机验收的注入与 dump 坑、并发 Gradle 隔离
updated: 2026-11-28
---

# 模拟器与真机联调

## 渠道与登录

- 客户端只有 **Live 一条渠道**。构建必须带 `-PSPORTS_WORLD_API_BASE_URL=https://run.gxapp.iydsj.com`；不带该参数编出的包启动即在 `AppContainer.init` 的 `check` 处报错。`RunOrigin.DEMO` 是**记录来源枚举**（标记本机未上传），与已删的演示模式无关，别删。
- 装完 debug 包后停在登录页：测试账号用 `.agents/skills/fill-login` 的脚本填（账密在 gitignore 的 `.agents/secrets/`，脚本只回显长度）；**不要替用户输入用户本人的凭据**。滑块由 app 自动过（`geetest_auto_switch` 默认开）。
- runner 需要登录态时**不重登**：跑 `.agents/skills/import-session` 技能（无参数文件时自动 `adb run-as` 拉两份 prefs、解析写 `.agents/secrets/session.json`，[[runner-e2e]]），token 与 app 的 deviceId 绑定原样保留。
- debug 构建只要外部 files 目录里存在**精确文件名** `autologin.json` 就自动 `signIn`；改成 `.real`/`.hold` 后缀不算禁用，禁用必须让这个精确名不存在（冷启动会消耗一次登录窗口）。
- **DebugOverrides 调试开关**：`files/overrides.json` 可覆盖 `signMode`（hash/tree/linked/lite/noauth）、`bodyJson`、`encryptBody`、`loginType`、`deviceName`、`osVersion`；解析失败静默回退默认 body。logcat 三个 tag：`WireLog`（SecureHeadersInterceptor 之前执行，不打印请求体）、`SignPayload`（Authorization 恒显示 `Basic ***`）、`CryptoBody`。实现在 `client/app/src/main/java/com/campusrun/client/data/api/DebugOverrides.kt`。
- **`pm clear` 会连用户放进 `files/` 的凭据文件一起删且不可逆**（ext_data_rw 整体 remove）——需要「未登录冷启动」时用 `am force-stop` + 临时改名凭据文件，不要 `pm clear`。
- **白盒库 arm-only 的旧边界已随 release 摘除 netseckit 消解**（信封归 `libcampusrun_core.so`，见 [[unidbg-and-sign]]）：x86_64 debug 模拟器 Live 登录实测可用（2026-11-24、2026-11-28）。release 仍只发 arm 双 ABI（`abiFilters`），x86_64 只有 debug 包。
- **MIUI 安装确认弹窗**：`settings put secure adb_install_need_confirm 0` 不生效，每次 `adb install` 要 `uiautomator dump` 读坐标后 `input tap`；`pm install` 成功后回读 `dumpsys package lastUpdateTime` 确认。
- 重装**完整包**（含 SDK dex）：`base.apk` 只剩 8 个 dex 的瘦身包登录挂死。

## adb 与包名

- `adb push` 到 `/sdcard/...` 必须加 `MSYS_NO_PATHCONV=1`，否则 Git Bash 把路径改写成 `C:/Program Files/Git/sdcard/...`。
- debug 包名是 `com.campusrun.client.debug`（`applicationIdSuffix`），查设备上装了什么用 `adb shell pm list packages | grep campusrun`，不要拿残留包名去 `dumpsys` 并把属性读成新包的。

## 真机端到端验收的坑

- MIUI freeform 场景的手写笔浮层会把 `input tap` 判为笔触拦掉、只放行拖动；反证是同设备系统设置页 tap 正常。改用 TAB + ENTER 焦点驱动，每步留 `focused=true` 的 bounds 取证。
- 「开始跑步」按钮热区实测比文本中心低约 22 px：验收脚本不能缓存按钮坐标，每次激活前重新 dump `bounds`。
- Compose 按钮禁用态在 `uiautomator dump` 里看不出来（merged semantics 的 Child 恒 `enabled=true`、`clickable=false`）；「不可点」一律用行为证据判定，不要只读 XML 属性。
- Android 16 上 `dumpsys activity activities` 已无 `mResumedActivity`，等价字段是 `topResumedActivity`；`uiautomator dump` 把含双引号的 text 写成单引号属性，文案统计脚本要带单引号分支。
- 曾有的 `build-with-sdk.sh`（2026-11-28 删）输出路径固定，复跑会覆盖已安装包——这条教训对任何固定输出路径的构建脚本都适用：先 `cp` 出产物再装，或从设备回取 `base.apk` 校验 sha。

## 多 worker 同一 checkout 并发跑 Gradle

实测出现 exit 137（OOM，测试 JVM 只有 `-Xmx512m`）、exit 143（被 SIGTERM）、load average ≈ 42，以及别人正在改源码中间态导致的编译失败（等对方恢复后重跑即绿，是环境问题不是代码问题）。隔离手段：`-I` init script 把 `project.buildDir` 挪到独立目录（避免 XML 报告被别人 `rm -rf`）、`--max-workers=1`、按方法名逐条 `--tests`。并发还会让「用来构建的代码」与「验证时的代码」不是同一版：复验前核源码 mtime / sha，别拿缓存产物当最新版。
