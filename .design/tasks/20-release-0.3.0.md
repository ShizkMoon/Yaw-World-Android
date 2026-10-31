# Task 20 — 把 v0.3.0 发出去

Worktree: `/home/shizuku/Repo/sports-world-campus-analysis/client`。
只发布，不改产品逻辑。前置条件：task 19 的 P0/P1 已合入并验证过。

## A. 版本号

`app/build.gradle.kts` 的 `versionCode = 3` / `versionName = "0.3.0"` 已由协调方改好，**不要改回**。
检查 `util/BuildLabels.kt` 与其单测里没有硬编码 `0.2.0` 作为断言值（现在的 `BuildLabelsTest`
用的是 `"0.2.0-live-debug"` 之类的输入样例，可以留在样例里，但不要出现「当前版本必须是 0.2.0」的断言）。

## B. 全量验证（每条都要贴真实输出）

1. `./gradlew :app:testDebugUnitTest --offline` —— 统计 tests/failures/errors，写进文档。
2. `./gradlew :app:lintDebug --offline` —— 0 error；warning 数照实写。
3. `ANDROID_SERIAL=emulator-5560 ./gradlew :app:connectedDebugAndroidTest --offline`
   —— 9/9（`MainFlowTest` 6 + `TransitionMotionTest` 3）。跑之前先
   `adb -s emulator-5560 shell pm clear com.campusrun.client.debug`，否则恢复的现场会让
   `enterDemo()` 找不到 `demo_login`。跑完把 XML 里的 tests/failures 贴出来。
4. 两个 release 包：
   ```
   ./build-with-sdk.sh assembleRelease -PSPORTS_WORLD_API_BASE_URL=https://run.gxapp.iydsj.com
   cp build/sdk-out/app-release-sdk.apk build/release/campus-run-0.3.0-live.apk
   ./build-with-sdk.sh assembleRelease
   cp build/sdk-out/app-release-sdk.apk build/release/campus-run-0.3.0-demo.apk
   cd build/release && sha256sum campus-run-0.3.0-*.apk > SHA256SUMS
   ```
   两个包的 `BuildConfig.SPORTS_WORLD_API_BASE_URL` 用 `dexdump`/`aapt2` 复核后写进文档。

## C. 真包实测（演示渠道）

在 `emulator-5560` 上装 `campus-run-0.3.0-demo.apk`，按顺序走一遍并把每一步的
`uiautomator dump` 关键文本记下来：

1. 启动 → 演示 → 开始跑步 → 等 20 s → 通知里点「结束…」→ 确认框出现
2. 「继续跑」→ 再进对话框 → 「结束并保存」→ 结果页出现「开始下一次」
3. 我的 → 关于 → 导出诊断信息 → 用
   `adb -s emulator-5560 shell cat /data/data/com.campusrun.client/cache/exports/diagnostics-*.txt`
   把**文件全文**贴进报告（先自查没有 token/手机号/学号/姓名/坐标）。
4. 报告里必须明确写出：这一版导出文件里「全量日志」和「最近事件摘要」两节**各自**有什么内容；
   如果某节仍为空，写清原因，不要美化。

## D. 文档

新建 `client/docs/2026-11-01-release-0.3.0.md`，结构照抄 `client/docs/2026-10-31-release.md`：
改了什么 / 验证表格（含上面每条的实测结果）/ 发布包大小与 SHA-256 / 签名指纹 / 渠道差异 / 已知限制。
已知限制那一节必须保留并更新为：x86_64 无 `libnetseckit`、GeeTest `emitSenseData` 未实现、
自签密钥、上传不保证送达、token 明文存储、以及 task 17（真服务端端到端）**未能在本机复现**。

## E. 约束

- 不运行 `git commit` / `git push` / `gh release create`，这些由协调方做。
- 签名材料只在 `~/.android/`，不要复制进仓库。
- 截图放 `client/screenshots/`，用 `adb exec-out screencap -p` 实拍。
