---
name: runner-e2e
description: e2e runner（core 的 runner bin）的使用契约：login 退出码 2、fetch-points、gen-run 逐字节可复现、upload body 不可重建；命令本身就在 core 里
updated: 2026-11-27
---

# e2e runner（账号登录 → 拉点位 → 生成轨迹 → 上传）

> runner 是 core 自己的 CLI：`core/src/bin/runner/`（入口 `main.rs`，编排逻辑在库的 `core/src/runnercmd/`），构建与 core 一起 `cargo build --release --bin runner`，产物 `core/target/release/runner.exe`。凭据在 `runner/secrets.local.properties`（`account`/`password`）或环境变量 `RUNNER_ACCOUNT`/`RUNNER_PASSWORD`（优先），日志只出掩码账号。`runner/` 目录只放运行时状态（`state/`、`logs/`、secrets），整目录 gitignore。**没有网关层**：命令直接调 core 的 API 层（`api::prepare` / `api_call_prepared` / `login`），没有 JNA、没有跨语言 JSON。

## `login`

`checkGeeUse` → （需要时）滑块 → `geevalidate` → `login`。`checkGeeUse` 的 `data:false` **不是**「不需要验证」，而是「这个 uuid 还没过滑块」：此时命令打印 captchaId 与 uuid、写 `runner/state/login-attempt.json`、**退出码 2**。然后 `tools/geetest/solve.sh` 过滑块写 `geetest-result.json`，再 `runner login --gee <file>`——从 login-attempt 取**同一个 uuid**。成功写 `runner/state/session.json`。

## `fetch-points`

四个请求按客户端顺序：`runModePolicy` → `zonelist` → `geofence` → `fivePoint`。解析结果写 `runner/logs/points/`，汇总写 `runner/state/points.json`（`gen-run` 读这个）。`fivePoint` 历史上回 `10137 请求不合法`，命令记成 best-effort 不算失败——没有打卡点也能生成轨迹，`complete` 靠「没有必过点」成立。**没有围栏时不写 points.json**，免得下一步读到上一轮的旧围栏。`--keep-going` 被拒也继续，把所有应答收进同一 dump。

## `gen-run`

纯本地不联网（校时与逆地理两个可选调用除外）。`--distance/--duration/--start/--uuid` 可钉；**`--start` 和 `--uuid` 固定后输出逐字节可复现**。轨迹与包体都在 core：`track::generate_json`（5 s 一个点、全程在内缩环内、每点带真实 GPS 帧字段——与客户端 JNI `genRunTrack` 同一函数）+ `build_report`（45 键正文、两签名）。core 内置两件 runner 的事：**8 m 边内法线 miter 内缩**（`runnercmd::fence::inset_ring`）与**十秒窗口的步数合成**（`runnercmd::windows`：步长 1.15 m ±8%、上限 36 步/窗、3 窗走/停段）。

## `upload`

`gmttime`（只报告时钟偏差）→ `obsTicket`（PUT 票据）→ `http::put_bytes`（不跟随重定向）→ 等 `--wait` 秒（默认 30）→ `saveRecord`。`--print-only` 只打印包体 sha256 不发请求。**`saveRecord` 的 body 就是 `gen-run` 写下的那一份字节，不重建**——两个签名覆盖字段值，重建即破签。

## 日志

每次运行一个 `runner/logs/e2e-<ts>/`，一个请求一个文件 `{nn}-{endpoint}.http.txt`（请求行、按发送顺序的头、明文与线上两列体、响应状态头、解密后体）。core 的 `api_call_prepared` 一次给出「实际发出的请求 + 打开的应答」，dump 记录的是服务端见过的那份字节。响应有三种形状（Base64 明文 JSON、明文 JSON、白盒信封）。`PUT` 到 OBS 也落 dump。

## 自检

`runner selftest`：网关形状检查（未知行名、缺占位符都是 core 的原话错误）+ corpus 六组官方录制样本重建对拍（`cargo test` 的 `report::corpus` 已钉，selftest 是同一断言的 CLI 面）。无需外部 DLL——就在 core 自己的进程里。

## 现行边界

同账号一小时二次登录回 `10121`（账号级单设备保护）：重登等一小时或在原设备退出。整条链已 core 实跑验证（login 10000、PUT 200、save/record 10000）。2026-11-27 起历史读取归客户端历史页与 core 的 `campus_obs_run_read`，runner 与客户端走同一个 core 的同一批函数——e2e 验证的就是客户端的正式路径。
