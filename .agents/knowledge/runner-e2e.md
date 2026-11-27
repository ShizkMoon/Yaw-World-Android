---
name: runner-e2e
description: runner 跑链验证器的使用契约：login 退出码 2、fetch-points、gen-run 逐字节可复现、upload body 不可重建；历史读取已归客户端
updated: 2026-11-27
---

# runner 跑链验证器（账号登录 → 拉点位 → 生成轨迹 → 上传）

> 构建命令与签名后端见 [[unidbg-and-sign]]；core 路由表见 [[core-abi-surface]]。凭据在 `runner/secrets.local.properties`（`account`/`password`）或环境变量 `RUNNER_ACCOUNT`/`RUNNER_PASSWORD`（优先），日志只出掩码账号。`runner/state/`、`runner/logs/`、`runner/out/` 不入库。

## `login`

`checkGeeUse` → （需要时）滑块 → `geevalidate` → `login`。`checkGeeUse` 的 `data:false` **不是**「不需要验证」，而是「这个 uuid 还没过滑块」：此时命令打印 captchaId 与 uuid、写 `runner/state/login-attempt.json`、**退出码 2**。然后 `tools/geetest/solve.sh` 过滑块写 `geetest-result.json`，再 `login --gee <file>`——runner 从 login-attempt 取**同一个 uuid**。成功写 `runner/state/session.json`。

探针开关（只为验证协议层）：`--plain-body`、`--no-header-sign`、`--skip-geecheck`——前两个只对 `-Drunner.api=java` 有意义，core 永远同时盖 body 与 headerSign。

## `fetch-points`

四个请求按客户端顺序：`runModePolicy` → `zonelist` → `getGeoFenceForRun` → `fivePoints`。解析结果写 `runner/logs/points/`，汇总写 `runner/state/points.json`（`gen-run` 读这个）。`fivePoints` 历史上回 `10137 请求不合法`，命令记成 best-effort 不算失败——没有打卡点也能生成轨迹，`complete` 靠「没有必过点」成立。**没有围栏时不写 points.json**，免得下一步读到上一轮的旧围栏。`--keep-going` 被拒也继续，把所有应答收进同一 dump。

## `gen-run`

纯本地不联网。`--distance/--duration/--start/--uuid` 可钉；**`--start` 和 `--uuid` 固定后输出逐字节可复现**（抖动种子取自 start/distance/duration）。轨迹口径：5 s 一个点、10 s 一行、>30 s 且 ≥100 m 才允许上传、全程在围栏内（按边内法线 miter 内缩，不是向质心缩放）、总距离与总时长落在签名数字上。每个点带真实 GPS 帧字段（`locType=1`、`count` 9–17、`bdG` 大多数 1、`radius` 4–18 m），每行能过官方 `isValidPoint >65` 门槛（`PointFilter` 逐行复算，最低 70 分）。`unauthorized` 恒 1（本机有 ACTIVITY_RECOGNITION、没有 MANAGE_EXTERNAL_STORAGE）。

## `upload`

`gmttime`（只报告时钟偏差）→ `obs/temporary/url` → `PUT` 信封（不跟随重定向）→ 等 `--wait` 秒（默认 30）→ `save/record`。`--print-only` 只打印包体 sha256 不发请求。**`save/record` 的 body 就是 `gen-run` 写下的那一份字节，不重建**——两个签名覆盖字段值，重建即破签。

## 日志

每次运行一个 `runner/logs/e2e-<ts>/`，一个请求一个文件 `{nn}-{endpoint}.http.txt`（请求行、按发送顺序的头、明文与线上两列体、响应状态头、解密后体）。响应有三种形状（Base64 明文 JSON、明文 JSON、白盒信封），白盒通道的输出自己还可能是 Base64。`PUT` 到 OBS 也落 dump（`{nn}-obs-put.http.txt`）。

## 现行边界

同账号一小时二次登录回 `10121`（账号级单设备保护）：重登等一小时或在原设备退出。整条链已 core 实跑验证（login 10000、PUT 200、save/record 10000）。2026-11-27 起历史读取归客户端历史页与 core 的 `campus_obs_run_read`：runner 的 `list-records` / `get-record` / `fetch-body` 与 `ObsDownloader` 已删，`fetch-body` 回读 run_data 的证据由客户端详情页（或手动 OBS GET）复现。
