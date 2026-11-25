# Task 17 — 真服务端上传链端到端复现（真实账号，非伪造）

Worktree: `/home/shizuku/Repo/sports-world-campus-analysis/client`。先读：`data/run/upload/RunReportBuilder.kt`、`data/run/upload/RunUploadRepository.kt`、 `data/run/upload/HttpRunUploadGateway.kt`、`data/run/upload/RunUploadSigner.kt`、 `data/api/ConfirmedEndpoints.kt`、`data/api/ApiClientFactory.kt`、 `.agents/design/tasks/16-diagnostics-upload-recovery.md`、`analysis/findings/2026-10-30-run-record-raw.md`、 `analysis/findings/2026-11-17-runner-e2e.md`（起跑 e2e 的旧回执已删除，关键坑见 `.agents/memory/emulator-e2e-verification-pitfalls.md`）。

## 背景（现场事故，2026-10-31 18:22 真机 Live 包）

用户真实跑完 35:22 / 5.44 km / 5-5 点位，`save/record` 被服务端**拒绝**，历史里显示「上传失败」。 Live 包是 release，`WireLogInterceptor` 只在 DEBUG 挂载，`run-as` 也不可用，**服务端的拒绝理由一个字都没留下**。

## 已排除的路径（我本轮已实测，不要重做）

| 方案 | 结果 |
| --- | --- |
| x86_64 模拟器 + `adb emu geo fix` | 客户端 `RunTrack.append` 在 `isMock` 时直接丢弃（`SampleRejection.MOCK`，`RunTrack.kt:99`），所以距离永远 0.00，也绝不会上传 —— **不能用来测真上传** |
| arm64 模拟器 | 本机 x86_64 + KVM 跑不了 arm64 系统镜像；`libnetseckit.so` 也只有 arm，注册机不可用 → Live 登录本身就不可能 |
| 手工 HTTP 复刻 | 缺 `headerSign`（NetEase whitebox 输出，`SecureHeadersInterceptor` 里 cipher 为 null 就不发），大概率 401，拿到的是假阴性 |
| 已有凭据 | `autologin.json` 已随外部目录重建消失，仓库里没有任何凭据 |

**结论：只有真实账号 + 真实服务端能复现。**

## A. 有凭据时的执行路径

用户会在应用里亲自输入账号密码（**不要索取、不要读取、不要落盘**）。拿到已登录会话后按下面顺序做，每步都要证据：

1. `probe.json` 只读探针（`EndpointProbe`，debug 包）先打一发 `GET api/v3/getserver/gmttime`，记录**设备时间与服务器时间的差值**。
> `RunUploadRepository` 在 `|Δ| > 5 min` 时直接返回「请修改为准确的北京时间后再上传」，这是当前最有嫌疑的拒绝分支之一。差多少、方向如何，用数字写出来。
2. 再打 `PUT` 凭证流程的前置：`POST api/obs/temporary/url`（参数按 `HttpRunUploadGateway` 的实现来），记录 HTTP 码与 envelope `error/message`。
3. **真实跑步走完整链路**：用户在真机（`0586D49041A00540`，arm64、live 能力齐全）上用 debug 包跑一段 ≥ 500 m 的真实轨迹（走两圈就行），点结束。期间 `adb logcat -s WireLog EndpointProbe TokenSalt` 全程录制到文件。
4. 失败时必须拿到：`save/record` 的 HTTP 码 + envelope `error` + `message` 原文；成功时记录 `uuid` 与返回体里的 `drawChance` 等字段（脱敏后入文档）。

## B. 拿不到凭据时（降到「可诊断」而不是「可复现」）

既然没有凭据，就把下一次真机失败的信息量最大化：

1. 实现（与 task 16 不冲突的部分，若 task 16 已做就直接复用）：
   - release 也写一条诊断摘要（HTTP 码、耗时、envelope 的 `error`/`message`，**不含 body**）；
   - `RunUploadRepository` 的失败文案带 HTTP 码与 error 号；
   - 历史行内显示这条原文。
2. 写一份**给非技术用户的操作单** `client/docs/2026-10-31-upload-repro.md`：三步（打开关于页 → 导出诊断 → 把文字贴回来），每步配一张模拟器截图。截图用 `emulator-5554` 拍，**不要**拍真机。
3. 在文档里列出各拒绝分支的**用户可自行核对**的特征：
   - 时钟闸门 → 设置里「自动设置时间」关着、或时间与北京时间差 > 5 分钟；
   - `验证签名失败` → 服务端回该文案（客户端会再发一次 `originalSign`）；
   - `获取上传凭证失败` → 多半是 OBS 临时地址接口或网络策略；
   - `轨迹上传失败` → OBS PUT 失败（凭证过期 / 403 / 网络）。**只有拿到原文才能定，不要在这份文档里猜结论。**

## C. 交付

1. 更新 `client/docs/2026-10-31-upload-repro.md`：已确认的分支、未确认的分支、复现步骤。
2. 若 A 段跑通：把**成功那次的完整请求摘要**（脱敏）写进文档，证明链路本身是通的。
3. 若 A 段跑不通：如实写「本轮没有可用凭据，未能端到端复现」，并写清 B 段落地了什么、下一次真机失败能拿到哪些字段。
4. `./gradlew :app:testDebugUnitTest --offline` 绿；`assembleDebug --offline` 通过。

## D. 文件所有权

`client/docs/**`、`data/run/upload/RunUploadRepository.kt`（文案带码）、 `ui/profile/HistoryScreen.kt`（行内原因，若 task 16 已改则合并）、 `app/src/test/**`。**不要动**：`data/location/**`、`data/map/**`、`ui/map/**`、`ui/CampusRunApp.kt`、 `ui/run/RunScreen.kt`、`ui/run/components/RunControls.kt`、`build.gradle.kts`。

## E. 硬约束

- **不得**索取、读取、打印、复制、落盘任何账号、密码、token、uid。
- **不得**在任何设备上伪造轨迹并上传（`RunTrack` 已拒绝 mock 点，不要绕过它）。
- 不在真机上做 `pm clear` / 卸载 / 修改 `files/` 下的凭据文件。
- 不运行 `git commit` / `git push`。
