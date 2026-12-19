---
name: emulator-debugging
description: 模拟器/真机联调事实：官方单通道与手动登录、白盒边界、adb 坑、模拟器断网根因、真机验收的注入与 dump 坑、并发 Gradle 隔离
updated: 2026-12-19
---

# 模拟器与真机联调

## 模拟器断网与起机

- **yaw-world-test 每次冷启动 guest 内缺默认路由**（2026-12-16 定谳）：`ip route` 只有 `10.0.2.0/24` 链路路由、没有 `via 10.0.2.2` 的默认路由，症状是 guest ping IP 100% 丢包、DNS unknown host；宿主机网络正常时也复现。`-dns-server` 只治解析治不了路由。修法：`adb root` 后 `ip route add default via 10.0.2.2 dev <网卡>`（网卡名取含 `src 10.0.2.15` 的行）。`.agents/skills/emu-up` 把冷启动、等待、补路由、ping 验证合成一条命令。
- **模拟器进程必须分离启动**：Git Bash `nohup emulator.exe … &` 起的实例出现过窗口卡死，且卡死后连 `adb emu kill` 都挂住，只能 `taskkill //F //IM emulator.exe //T` 全杀；应使用分离进程 + `-no-snapshot` 冷启动（emu-up 已内置）。`-no-snapshot` 不读不写快照，规避坏快照卡死。
- **此环境 ICMP 整体被过滤**：guest ping 任何地址（含服务域名解析出的 IP）恒 100% 丢包但 TCP/DNS 照常通；Android 自身验证探测走被墙地址，`dumpsys connectivity` 恒 `PARTIAL_CONNECTIVITY`。**判网只能用 DNS 解析**（对 `run.gxapp.iydsj.com` 解析成功即通），ping 收包与 VALIDATED 标志都不是断网证据（2026-12-16 实测定谳）。

## 渠道与登录

- 客户端只有**官方一条通道**：服务域名内置为 Kotlin 常量（同 core 的 `DEFAULT_BASE_URL`），构建不需要域名参数（[[client-build-constraints]]）。
- 装完 debug 包后的登录态：冷启动由 `RemoteAuthRepository` 构造时从 `SessionStore`（SharedPreferences `session_store`）恢复已存会话直接进 `SignedIn`，不需要重登；未登录时停在登录页，测试账号用工作区根 `.agents/skills/fill-login` 的脚本填（账密在工作区根 gitignore 的 `.agents/secrets/`；脚本支持 `--account <号>` 按号选 pool 条目，agent 可读 secret 里的 account/gender/own 字段、密码不可读不回显，输出只回显长度），**不要替用户输入用户本人的凭据**。滑块由 app 自动过（`geetest_auto_switch` 默认开）。「记住密码」（2026-12-01 起）只预填登录页，勾选状态存 SharedPreferences，不等于自动登录。
- **DebugOverrides 调试开关**：`files/overrides.json` 可覆盖 `signMode`（hash/tree/linked/lite/noauth）、`bodyJson`、`encryptBody`、`loginType`、`deviceName`、`osVersion`；解析失败静默回退默认 body。logcat 三个 tag：`WireLog`（SecureHeadersInterceptor 之前执行，不打印请求体）、`SignPayload`（Authorization 恒显示 `Basic ***`）、`CryptoBody`。实现在 `app/src/main/java/gh/shizkmoon/yawworld/data/api/DebugOverrides.kt`。
- **`pm clear` 连 SharedPreferences 的会话与记住密码一起删且不可逆**——需要「未登录冷启动」时用 `am force-stop` + `pm clear`（此时它反而是正确的工具，因为没有 files 凭据文件要保了）；只想换账号不删缓存时用「我的」页退出登录。
- **白盒库 arm-only 的旧边界已随 release 摘除 netseckit 消解**（信封归 `libprotocol.so`，见 [[unidbg-and-sign]]）：x86_64 debug 模拟器 Live 登录实测可用（2026-11-24、2026-11-28）。2026-12-06 起 x86_64 库已删，debug 与 release 两个 build type 都只打包 arm64-v8a（`abiFilters`）。
- **MIUI 安装确认弹窗**：`settings put secure adb_install_need_confirm 0` 不生效，每次 `adb install` 要 `uiautomator dump` 读坐标后 `input tap`；`pm install` 成功后回读 `dumpsys package lastUpdateTime` 确认。
- 重装**完整包**（含 SDK dex）：`base.apk` 只剩 8 个 dex 的瘦身包登录挂死。

## adb 与包名

- `adb push` 到 `/sdcard/...` 必须加 `MSYS_NO_PATHCONV=1`，否则 Git Bash 把路径改写成 `C:/Program Files/Git/sdcard/...`。
- debug 包名是 `gh.shizkmoon.yawworld.debug`（`applicationIdSuffix`），查设备上装了什么用 `adb shell pm list packages | grep yawworld`，不要拿残留包名去 `dumpsys` 并把属性读成新包的。

## 真机端到端验收的坑

- MIUI freeform 场景的手写笔浮层会把 `input tap` 判为笔触拦掉、只放行拖动；反证是同设备系统设置页 tap 正常。改用 TAB + ENTER 焦点驱动，每步留 `focused=true` 的 bounds 取证。
- 「开始跑步」按钮热区实测比文本中心低约 22 px：验收脚本不能缓存按钮坐标，每次激活前重新 dump `bounds`。
- Compose 按钮禁用态在 `uiautomator dump` 里看不出来（merged semantics 的 Child 恒 `enabled=true`、`clickable=false`）；「不可点」一律用行为证据判定，不要只读 XML 属性。
- Android 16 上 `dumpsys activity activities` 已无 `mResumedActivity`，等价字段是 `topResumedActivity`；`uiautomator dump` 把含双引号的 text 写成单引号属性，文案统计脚本要带单引号分支。
- 曾有的 `build-with-sdk.sh`（2026-11-28 删）输出路径固定，复跑会覆盖已安装包——这条教训对任何固定输出路径的构建脚本都适用：先 `cp` 出产物再装，或从设备回取 `base.apk` 校验 sha。

## 多 worker 同一 checkout 并发跑 Gradle

实测出现 exit 137（OOM，测试 JVM 只有 `-Xmx512m`）、exit 143（被 SIGTERM）、load average ≈ 42，以及别人正在改源码中间态导致的编译失败（等对方恢复后重跑即绿，是环境问题不是代码问题）。隔离手段：`-I` init script 把 `project.buildDir` 挪到独立目录（避免 XML 报告被别人 `rm -rf`）、`--max-workers=1`、按方法名逐条 `--tests`。并发还会让「用来构建的代码」与「验证时的代码」不是同一版：复验前核源码 mtime / sha，别拿缓存产物当最新版。
