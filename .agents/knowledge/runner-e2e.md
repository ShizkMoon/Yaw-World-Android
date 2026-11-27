---
name: runner-e2e
description: e2e runner（core 的 runner bin）的使用契约：登录态由 import-session 技能从模拟器 debug 包导入（core 只收调用方传参）、fetch-points、gen-run 逐字节可复现、upload body 不可重建；没有密码登录
updated: 2026-11-28
---

# e2e runner（导入会话 → 拉点位 → 生成轨迹 → 上传）

> runner 是 core 自己的 CLI：`core/src/bin/runner/`（入口 `main.rs`，编排逻辑在库的 `core/src/runnercmd/`），构建与 core 一起 `cargo build --release --bin runner`，产物 `core/target/release/runner.exe`。`runner/` 目录只放运行时状态（`state/`、`logs/`），整目录 gitignore；登录态凭据在 gitignore 的 `.agents/secrets/`。**没有网关层**：命令直接调 core 的 API 层（`api::prepare` / `api_call_prepared`），没有 JNA、没有跨语言 JSON。

## 登录态导入（技能编排；core 只收传参）

runner 不自己登录，core 也不接触模拟器：**登录参数由调用方传进来**。Windows 侧的调用方是 `.agents/skills/import-session` 技能——它把模拟器上已登录的 debug 包的会话取出来，写进 `.agents/secrets/session.json`（gitignore），runner 的每条命令从这份文件读参数（`runnercmd::SessionParams`）。技能三态：参数文件有且有效（token 与 device_id 非空）直接用；缺失、失效或 `--force` 时拉取——无可用设备自动起 AVD `campusrun_test` 等开机，`adb exec-out run-as com.campusrun.client.debug cat` 拉两份 prefs 原样存进 `.agents/secrets/`，实体引用（`&quot;`、`&#NNN;`）交 `xml.etree.ElementTree` 解码；app 未登录退出码 2，走 `.agents/skills/fill-login` 技能填表提交（滑块由 app 自动过）后重跑。

参数文件是跨语言契约，与 `SessionParams` 同源：`token`（必填）、`uid`（数字）、`account`、`unid`（app 存的是字符串，技能归一成数字，空则 0）、`server`（网关覆盖，无则 `null`）、`device_id`（必填）。runner 用 `device_id` 现构设备档案——**每个 runner 请求都顶着 app 的设备身份发出**，10121 单设备保护因此不触发（2026-11-28 实测：导入后 `runModePolicy` 的 11016 是业务拒绝、与登录态无关，`zonelist` 4 跑区、`geofence` 1 围栏全部通过）。设备档案其余八字段沿用参考设备形状：绑定键是 `deviceId`，其余只需请求内自洽。文件损坏（形状漂移）runner 启动即 panic——重跑技能加 `--force`，不要手改参数文件。release 包不可 `run-as` 读取，也没有导出入口——凭据只存在于模拟器的私有目录。token 服务端失效就 `--force` 重拉。**`logout` 会释放 app 当前这个登录会话（同一个 token）**。

## `fetch-points`

四个请求按客户端顺序：`runModePolicy` → `zonelist` → `geofence` → `fivePoint`。解析结果写 `runner/logs/points/`，汇总写 `runner/state/points.json`（`gen-run` 读这个）。`fivePoint` 历史上回 `10137 请求不合法`，命令记成 best-effort 不算失败——没有打卡点也能生成轨迹，`complete` 靠「没有必过点」成立。`runModePolicy` 被拒（如 11016 不在跑步时段）时 `minDistance` 缺失，`fivePoint` 本地短路不发请求。**没有围栏时不写 points.json**，免得下一步读到上一轮的旧围栏。`--keep-going` 被拒也继续，把所有应答收进同一 dump。登录参数文件缺失时以退出码 2 拒绝执行（技能导入前跑任何认证命令都是这个出口）。

## `gen-run`

纯本地不联网（校时与逆地理两个可选调用除外）。`--distance/--duration/--start/--uuid` 可钉；**`--start` 和 `--uuid` 固定后输出逐字节可复现**。轨迹与包体都在 core：`track::generate_json`（5 s 一个点、全程在内缩环内、每点带真实 GPS 帧字段——与客户端 JNI `genRunTrack` 同一函数）+ `build_report`（45 键正文、两签名）。core 内置两件 runner 的事：**8 m 边内法线 miter 内缩**（`runnercmd::fence::inset_ring`）与**十秒窗口的步数合成**（`runnercmd::windows`：步长 1.15 m ±8%、上限 36 步/窗、3 窗走/停段）。

## `upload`

`gmttime`（只报告时钟偏差）→ `obsTicket`（PUT 票据）→ `http::put_bytes`（不跟随重定向）→ 等 `--wait` 秒（默认 30）→ `saveRecord`。`--print-only` 只打印包体 sha256 不发请求。**`saveRecord` 的 body 就是 `gen-run` 写下的那一份字节，不重建**——两个签名覆盖字段值，重建即破签。

## 日志

每次运行一个 `runner/logs/e2e-<ts>/`，一个请求一个文件 `{nn}-{endpoint}.http.txt`（请求行、按发送顺序的头、明文与线上两列体、响应状态头、解密后体）。core 的 `api_call_prepared` 一次给出「实际发出的请求 + 打开的应答」，dump 记录的是服务端见过的那份字节。响应有三种形状（Base64 明文 JSON、明文 JSON、白盒信封）。`PUT` 到 OBS 也落 dump。

## 自检

`runner selftest`：网关形状检查（未知行名、缺占位符都是 core 的原话错误）。无需外部 DLL——就在 core 自己的进程里。

## 现行边界

同账号一小时二次登录回 `10121`（账号级单设备保护）：导入会话不复现这个问题（deviceId 与 app 一致）；在 app 已登录时让 runner 以自己的设备身份重新登录才会撞上——这正是密码登录链被退役的原因之一。上传链 2026-11-18 实跑验证（PUT 200、`save/record` 10000）；会话导入链 2026-11-28 实测（见登录态导入节）。2026-11-27 起历史读取归客户端历史页与 core 的 `campus_obs_run_read`，runner 与客户端走同一个 core 的同一批函数——e2e 验证的就是客户端的正式路径。
