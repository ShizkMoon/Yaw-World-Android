# `runner/`：账号登录 → 拉点位 → 生成轨迹 → 上传

日期：2026-11-17。这是 `runner/` 的使用说明。协议细节与实测证据在
[`analysis/findings/2026-11-17-runner-e2e.md`](../analysis/findings/2026-11-17-runner-e2e.md)，
登录契约见 [`docs/14-login-contract.md`](14-login-contract.md)，滑块见
[`docs/18-geetest-automation.md`](18-geetest-automation.md)，包体逐键对照见
[`analysis/findings/2026-11-02-upload-body-parity.md`](../analysis/findings/2026-11-02-upload-body-parity.md)。

## 0. 为什么是 Java

`client/` 是 Kotlin，但这台机器上没有 kotlinc/gradle，只有 JDK 21。runner 直接调用
`tools/unidbg/src/SignService.java` 暴露的 `encrypt`/`decrypt`/`salt`（同一个 JVM、同一套 arm64 库），
所以用 Java 写、用 `javac` 编。`SignService` 的注释里本来就写了"in-process callers such as
`runner/RunnerMain.java`"。

## 1. 构建与运行

```bash
./runner/run.sh build      # 先编 tools/unidbg/src，再编 runner/src
./runner/run.sh selftest   # 编完直接跑点位/围栏/总分/签名字段自检
./runner/run.sh help       # 子命令与选项
./runner/run.sh login      # 单步
./runner/run.sh e2e        # login → fetch-points → gen-run → upload，一步一停
```

`run.sh` 会 `cd` 到仓库根再用相对 classpath（`runner/out;tools/unidbg/out;tools/unidbg/lib/*`），因为 Git Bash 的
`/c/...` 绝对路径会让 JVM 找不到 jar。JVM 侧带 `-Drepo.root=. -Drunner.root=runner`。

## 2. 凭据

`runner/secrets.local.properties`（已在 `.gitignore` 里）：

```properties
account=手机号
password=密码
```

也可以用环境变量 `RUNNER_ACCOUNT` / `RUNNER_PASSWORD`，环境变量优先。日志里只出现掩码账号
（`153***16`）。`runner/state/`、`runner/logs/`、`runner/out/` 同样不入库。

## 3. 四个子命令

### 3.1 `login`

```
./runner/run.sh login                    # 正常流程
./runner/run.sh login --gee result.json  # 带上滑块结果
./runner/run.sh login --uuid <id>        # 钉住本次尝试的 uuid
```

顺序：`checkGeeUse` → （需要时）`geevalidate` → `login`。

`checkGeeUse` 的 `data:false` **不是**"不需要验证"，而是"这个 uuid 还没过滑块"。此时命令：

1. 打印 `captchaId` 与本次 `uuid`；
2. 写 `runner/state/login-attempt.json`（`captchaId`、`uuid`、掩码账号、下一步要 POST 的 endpoint、solver 必须产出的字段）；
3. 退出码 2。

滑块由 `tools/geetest/solve.sh` 完成（ego-browser 加载 APK 里的官方 `gt4-index.html`，页面内算缺口，
CDP 真实鼠标拖动，取 `captchaObj.getValidate()`），写 `runner/state/geetest-result.json`，再 `login --gee <file>`：
runner 从 `login-attempt.json` 取**同一个 uuid**（`geevalidate` 把验证状态挂在这个 uuid 上，换 uuid 等于白验），
POST `api/v70270/security/geevalidate`，通过后登录，成功则写 `runner/state/session.json`。

```bash
./runner/run.sh login                                   # 退出码 2，login-attempt.json 里有 uuid
./tools/geetest/solve.sh                                # 过滑块，写 geetest-result.json
./runner/run.sh login --gee runner/state/geetest-result.json
```

`solve.sh` 只读两个位置：`runner/state/login-attempt.json`（uuid、captchaId）和可选的
`tools/geetest/solve-args.json`（`{uuid, captchaId, attempts, minScore}`）。每次尝试的缺口测量、失败截图写
`tools/geetest/out/<run stamp>-*`（已忽略）。成功判据只有页面 `onSuccess`，`getValidate()` 四字段齐才算过；
缺一个就换新挑战，默认 4 次，缺口相关得分 <65 的那次直接换、不拖。滑块几何与桌面侧的坑见
[`docs/18`](18-geetest-automation.md) §11。

探针开关（只为验证协议层，正常不用）：`--plain-body`、`--no-header-sign`、`--skip-geecheck`。前两个只对
`-Drunner.api=java` 有意义：core 永远同时盖 body 与 `headerSign`，所以在 core 路上带它们时 `login` 会额外打一行
`note:` 提醒。

默认（`-Drunner.api=core`）下 `checkGeeUse`、`geevalidate`、`login` 三步都由 core 的行构造与发送，
`login` 还由 core 从应答里解出 session（`campus_login` 的 `session` 字段），runner 只负责把滑块 token 送进去、
把 `session.json` 写下来。见 `docs/28` §10。

### 3.2 `fetch-points`

```
./runner/run.sh fetch-points                 # 任一步被拒就停
./runner/run.sh fetch-points --keep-going    # 被拒也继续，把所有应答收进同一个 dump
```

四个请求，按客户端 `RemoteCheckpointRepository.load` 的顺序：`runModePolicy` → `zonelist` →
`getGeoFenceForRun` → `fivePoints`。解析后的数据写 `runner/logs/points/{policy,zonelist,geofence,fivePoints}.json`，
汇总写 `runner/state/points.json`（`gen-run` 读这个）。

`fivePoints`（`api/v560/get/1/distance/{minDistance}`）历史上一直回 `10137 请求不合法`，命令把它记成
`fivePoints.error.txt` 而不是失败：没有打卡点也能生成轨迹，只是 `complete` 只能靠"没有必过点"成立。

没有围栏时**不写** `runner/state/points.json`，免得下一步读到上一轮的旧围栏。

### 3.3 `gen-run`

```
./runner/run.sh gen-run --distance 2000 --duration 900
./runner/run.sh gen-run --distance 2000 --duration 900 --start 1794873600000 --uuid 00000000-0000-4000-8000-000000000000
```

纯本地，不联网。读 `runner/state/points.json` + `runner/state/session.json`，写 `runner/state/run.json`：
信封、45 键正文、31 字段签名、两个 md5、采样点。

| 选项 | 默认 | 含义 |
| --- | --- | --- |
| `--distance` | 2000 | 签名的 `totalDis`，米 |
| `--duration` | 900 | 签名的 `totalTime`，秒 |
| `--start` | 当前时间减 duration | `startTime`，毫秒 |
| `--uuid` | 新 uuid4 | 记录 id，也是 OBS objectKey 的最后一段 |
| `--points` | `runner/state/points.json` | 点位文件 |
| `--out` | `runner/state/run.json` | 输出 |

轨迹口径：5 s 一个点、10 s 一行、`>30 s` 且 `≥100 m` 才允许上传、全程在围栏内（按边内法线 miter 内缩，
不是向质心缩放）、总距离与总时长落在签名的数字上。每个点带真实 GPS 帧的字段：`locType=1`、
`count` 9–17、`bdG` 绝大多数为 1（约 1/20 落到 0 或 2）、`radius` 4–18 m、侧向 1 m 级的漂移，
因此每行都能过官方 `isValidPoint` 的 `>65` 分门槛（`PointFilter` 逐行复算，最低 70 分）。
`--start` 和 `--uuid` 固定后输出逐字节可复现（抖动种子取自 `start`/`distance`/`duration`）。
正文与 31 字段签名里的 `unauthorized` 恒为 1：本机有 `ACTIVITY_RECOGNITION`、没有
`MANAGE_EXTERNAL_STORAGE`（`analysis/findings/2026-11-02-remaining-gaps.md` Q1）。

### 3.4 `upload`

```
./runner/run.sh upload --print-only            # 只打印包体 sha256
./runner/run.sh upload --input runner/state/run.json
```

`--print-only` 不发请求。正常路径：`gmttime`（只用于报告本机时钟偏差）→ `obs/temporary/url` →
`PUT` 信封（不跟随重定向）→ 等 `--wait` 秒（默认 30，`isSessionIdPause`）→ `save/record`。

`save/record` 的 body 就是 `gen-run` 写下的那一份字节，不重建：两个签名覆盖字段值，重建即破签。

## 4. 日志

每次运行一个 `runner/logs/e2e-<ts>/`，一个请求一个文件 `{nn}-{endpoint}.http.txt`：

```
time=...
== REQUEST ==
POST https://run.gxapp.iydsj.com/api/...

-- headers (full, in send order) --
Accept: application/json
...
headerSign: {"d":"...","h":"...","k":"...","p":"101","t":"0"}

-- body plaintext (what the interceptors consume) --
{"loginType":1,...}

-- body on wire (len=672) --
{"d":"...","h":"...","k":"...","p":"101","t":"0"}

== RESPONSE ==
status=200 elapsedMs=130
content-type: application/json;charset=UTF-8
...

-- body raw (len=347) --
{"r":"...","s":"...","v":101}

-- body decrypted --
eyJlcnJvciI6MTAwMDMs...
```

响应有三种形状（Base64 明文 JSON、明文 JSON、白盒信封），`-- body decrypted --` 是白盒通道的输出，
它自己还可能是 Base64，`ApiClient.ApiResponse.text()` 会再解一层。

`login`、`upload`、`fetch-body`、`list-records` 还会写一个 `{nn}-api-backend.txt`（`nn` 是目录内流水号），内容是
`api=core` 或 `api=java`。两侧的请求字节是逐字对齐的，光看 `.http.txt` 分不出谁发的；除了这个标记，core 路的
`.http.txt` 还带 `-- note --` 段（Java 路不写 note），同样能事后判别。标记机制是 2026-11-23 12:05 之后的构建才有的，
更早的 e2e 目录里只有 note 段可看。

## 5. 当前状态

- 登录已打通：`checkGeeUse` 仍回 `data:false`，`tools/geetest/solve.sh` 过滑块后 `geevalidate` 200，
  `login` 回 `error=10000`，`session.json` 有 `uid`/`token`/`unid`。证据见
  `analysis/findings/2026-11-17-runner-e2e.md` §7。
- 同一账号一小时内第二次登录回 `10121 此账号已在其他设备登录`，属账号级单设备保护，与滑块无关。
  要重登就等一小时，或在原设备退出。
- 真 token 下 `fetch-points` 四个请求全通：`policy=1 minDistance=1500`、4 个 zone、围栏周长 3305 m；
  `fivePoints` 仍回 `10137 请求不合法`（历史问题，命令记为 best-effort）。
- 上传的请求构造已被服务端受理（假 token 得到业务 401 `该用户不存在`，不是签名错误）。
- 轨迹与包体本地全通，双签名可独立复算。
- 2026-11-23 真 token 下跑通，且整条链走 core（`-Drunner.api=core`，即默认值）：
  `login` 回 `error=10000`（`api=core`，token 36 字符）；`gen-run --core` 双路 body 逐字节相同
  （sha256=`43090da0d9b8e3cb7b7fb6f77bff6cc09e064fca794d590b15c1e9c88c6f667b`，5723 字节）；
  `obs/temporary/url` 的 `Put` 票据与 `PUT` 回 200；`save/record` 回
  `{"error":10000,"data":{"rrid":1373295892,"completed":true}}`；再 `fetch-body --rrid 1373295892`
  用 `Get` 票据把自己刚传的 `run_data`（90430 字节、181 行）读回来。票据两个方向至此都是实跑，
  不再是推论。
