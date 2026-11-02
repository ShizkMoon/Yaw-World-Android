# `-10000` 复现手册：下一次真机上传前先造好证据面

日期：2026-11-02
适用版本：含 `[UPLOAD-TRACE]` 的客户端（本文件同批改动）
前置阅读：`analysis/findings/2026-11-02-upload-timing.md` §3、§6；`analysis/findings/2026-11-01-save-record-10000.md`

---

## 0. 这份手册解决什么

上一次真机失败（2026-11-01 20:00）在导出里只有一行响应：

```
I WireLog api/v70260/runnings/save/record ← 200 205ms len=71 error=-10000 message=成绩上传失败，服务器开小差，成绩已保存至本地，请稍后继续上传
```

没有请求体、没有请求体哈希、没有 OBS `PUT` 的状态。而 `-10000` 的 message 是服务端原样回传的
通用兜底串（`analysis/findings/2026-11-01-save-record-10000.md` §2），**不含任何原因**。
2026-11-02 已实测「我们的包确实带了 `data=`（带盐加密对）」且服务器 200 + `-10000`
（`analysis/findings/2026-11-02-original-sign.md:56`），所以密钥/加密形状不是问题。
剩下的只能是「服务端对这份包的业务校验」。

本手册让人照做一遍：**用合规包上传 → 失败后原地重试一次 → 抄回两组可对照的行**。
在拿到判定表命中的那一行之前，**不许再改正文任何一个键**。

---

## 1. 前置条件（不满足就白跑）

一次上传要被本客户端真正发出，必须同时过两道闸：

| 条件 | 出处 | 说明 |
| --- | --- | --- |
| **跑步时长 > 30 s** | `RunCompletion.isUploadable`（`MIN_UPLOAD_TIME_SECONDS = 30L`），`OutdoorRunViewModel.finishRun` 的 `mTotalTime <= 30` | 用**跑步计时**（暂停不计），不是墙钟 |
| **距离 ≥ 100 m** | 同上（`MIN_UPLOAD_DISTANCE_METERS = 100.0`） | 与官方 `mTotalDis < 100.0` 同界 |
| **通过点位 ≥ 1**（本次跑必须按规则取到并打卡的点） | 取点/打卡流程；`fivePointJson` 里 `isPass=true` 的数量 | 0 点会以 `complete=false` + `unCompleteReason=9` 组包，这本身就是一条待排除的变量；复现时**先跑一次全过的** |

同时入口是 `RunUploadQueue`：低于上述界值的记录会直接 `NotSent`，**不会**产生任何
`[UPLOAD-TRACE]` 行（连 `build` 都没有）。所以：

- 跑之前确认 GPS 正常（能拿到 fix、能进围栏、能打卡）；
- 跑够 **> 30 s 且 ≥ 100 m**，再点结束；
- 结束前不要用开发者工具改时间——`gmttime` 校时超过 5 分钟会直接 `Refused(时间校准)`，
  链停在 `time` 这一步，`build` 行都不会写（这是设计，不是缺陷）；
- **不要**在测试期间切换账号/老师绑定（会换 `unid`/`policy`，让两次对照失去可比性）。

建议的跑法：选一条围栏内、点位分散的路线，先慢走 200–300 m，再跑到 **≥ 40 s / ≥ 150 m**，
确保 1 个以上点位已被打到。

---

## 2. 操作流程（照做，不要临场发挥）

### 第 1 步：跑一次合规的

1. 正常开始、打卡、结束。等「上传中」结果出来。
2. 结果若是「上传失败」或「服务端拒绝」——**不要清缓存、不要杀进程、不要重新开始一次新跑**。
   失败后 `RunUploadPacket.apply` 会把可重试的拒绝写回 `PENDING`，队列会按退避继续试；
   我们要的是**同一条记录、同一台设备**上的第 2 次上传。

### 第 2 步：立刻手动重试 1 次

1. 打开有失败记录的那个面板（「上传失败·点击重试」的那一行）。
2. **点一次重试**（只点一次）。
3. 等这一次的结论落定（成功，或再次失败）。

> 为什么必须在同一台设备、同一份记录上重试：`signMaterialDigest` 只对「同一份 `SavedRun`
> 重新组包」有意义。换设备/换账号/重新跑一次，摘要变化无法归因。

### 第 3 步：导出并抄回日志

1. 进「我的 → 关于 → 导出诊断信息」（`DiagnosticsStore` → `files/diagnostics/recent.log`）。
2. 导出后搜索 `[UPLOAD-TRACE]`，把**两次尝试的**行按时间顺序抄进下面的表格。
3. 同一份导出里再搜索 `save/record`，抄那两行 `WireLog` 摘要。

---

## 3. 要抄回来的确切行

### 3.1 四条 `[UPLOAD-TRACE]`（每次尝试各一组）

格式（`<...>` 是变量，其余逐字）：

```text
MM-DD HH:MM:SS I UploadTrace [UPLOAD-TRACE] build uuid=<4位一组> ok=true bodyKeys=45 bodyLen=<字节数> signDigest=<4位一组>
MM-DD HH:MM:SS I UploadTrace [UPLOAD-TRACE] ticket ok=true key=run_data/***/***.json
MM-DD HH:MM:SS I UploadTrace [UPLOAD-TRACE] obs status=200 len=0 failure=none
MM-DD HH:MM:SS I UploadTrace [UPLOAD-TRACE] save error=-10000 msg=成绩上传失败，服务器开小差，成绩已保存至本地，请稍后继续上传
```

各字段含义：

| 字段 | 含义 | 怎么用 |
| --- | --- | --- |
| `uuid` | 本次记录 uuid，按 4 位一组（`DiagnosticsStore` 会把 ≥7 位的连续数字打码，分组才能读） | 确认两次尝试是**同一条记录** |
| `ok` | build 恒 `true`（能走到这一行说明组包成功） | `false` 时链在更早处就断了，不在本手册范围 |
| `bodyKeys` | 正文**顶层**键数（不是列表数量） | 与另一次比较：变了就说明键集漂移 |
| `bodyLen` | `bodyJson` 的 UTF-8 字节数 | 变了说明值长度变了 |
| `signDigest` | `SHA-256(signMaterial)[:16]`，4 位一组 | **核心对照量**：两次相同 = 签名输入完全相同 |
| `ticket ok` | `api/obs/temporary/url` 是否拿到凭证 | `false` → 凭证阶段就失败，与正文无关 |
| `obs status` | OBS `PUT` 的 HTTP 状态；`0` 表示传输异常（没拿到 HTTP 回答） | 非 2xx → PUT 没成功 |
| `obs len` | OBS 响应的 UTF-8 字节数（2xx 通常 0） | 仅作完整性参考 |
| `obs failure` | 非 2xx 时是 OBS 的正文/异常文本，成功写 `none` | 403 常见 `SignatureDoesNotMatch` |
| `save error` | `save/record` 的业务码（`error=` 字段）；`signature` = 服务端回传"验证签名失败"；`none` = 没有可读业务码 | 与 `WireLog` 的 `error=` 对齐 |
| `save msg` | 服务端原样回传的 message（截 60 字） | 与 `WireLog` 的 `message=` 对齐 |

> 注意：`ticket` 行的 `key=run_data/***/***.json` 里小时目录和 uuid 都被 store 的数字规则
> 打码了，这是**预期**行为。要精确核对 objectKey，用同一份导出里的 `WireLog` 行
> （`api/obs/temporary/url` 附近）或 `UploadPacket` 身份行的 `obs=` 前缀。

### 3.2 两条 `save/record` 摘要（`WireLog`）

失败请求会多写一行 `req=` 摘要；成功调用只写 `←`：

```text
MM-DD HH:MM:SS I WireLog https://<host>/api/v70260/runnings/save/record ← 200 <ms>ms len=<n> error=-10000 message=成绩上传失败，服务器开小差，成绩已保存至本地，请稍后继续上传
MM-DD HH:MM:SS I WireLog POST https://<host>/api/v70260/runnings/save/record req=<字段摘要> ← 200 <ms>ms len=<n> error=-10000 message=成绩上传失败，服务器开小差，成绩已保存至本地，请稍后继续上传
```

- 第二行是 `WireLogInterceptor` 在「业务失败」时追加的请求侧摘要（白名单字段：
  `sportType totalDis validDis totalTime validTime speed complete unCompleteReason selRunTime
  selDistance status errorCode calorie avgPower totalSteps avgStepFreq policy themeId goalId roomId
  selectedUnid useMobilityTools faceCheck totalAscent`）。它**能**直接看出 `complete` /
  `selRunTime` / `unCompleteReason` / `calorie` / `avgPower` 的实际值，和 `signDigest` 互补。
- `len=71` 是服务端真实返回的字节数；两次若仍是 71，说明返回的还是同一句兜底话术。

### 3.3 一并抄回的上下文行（用来排除低层原因）

```text
I WireLog https://<host>/api/v3/getserver/gmttime ← 200 <ms>ms len=<n> error=10000 message=成功
I WireLog POST https://<host>/api/obs/temporary/url ← 200 <ms>ms len=<n> ...
I UploadPacket obs=run_data/<小时> area=<n> unid=<n> point=<通过>/<总数> start=... stop=...
I UploadPacket:verdict keys=45 complete=... selRunTime=... unCompleteReason=...
```

`gmttime` 不是 200、或 `point=0/5`，先把这些解决掉再看 `-10000`。

---

## 4. 判定表

把两次尝试的 `[UPLOAD-TRACE]` 四元组和 `save/record` 摘要对齐后，按下表判：

| 观察 | 指向 |
| --- | --- |
| 两次 `signDigest` 相同、都 `-10000` | 正文/签名形状稳定，问题在服务端对这份面板的业务校验（时长/点位/围栏/未授权） |
| 两次 `signDigest` 不同、都 `-10000` | 正文里有随重试变化的字段（先用 diff 找出是哪个键） |
| `obs status` 非 2xx | PUT 没成功，`save/record` 的 `-10000` 可能是后续连带 |
| `ticket ok=false` | 凭证阶段就失败，与正文无关 |
| 一次 `-10000`、一次成功 | 时序/限流/登录态，不是正文 |

补充说明（不改变上表结论，只帮助定位）：

- 「两次 `signDigest` 相同」的严格含义：`signFields` 的**键序与每个值**都相同。
  `signFields` 里含 `startTime`/`stopTime`/`uuid`/`totalTime`/`speed`/`calorie` 等，
  所以如果摘要变了，先看 `bodyLen` 与 `req=` 摘要里的哪个字段不同——不要先怀疑签名算法
  （签名键集与算法本轮**未改**，见 §5）。
- 如果两次 `signDigest` 相同但 `save/record` 的 `len` 或 `message` 变了，说明服务端
  对**同一份**输入的结论不稳定 → 时间是变量（限流、幂等窗口、登录态过期），不是正文。
- `10304`（记录已存在）在 trace 里写成 `save ok=true code=10304 duplicate=true`，
  那是成功，不要当成 `-10000` 的变体。

---

## 5. 硬性约束（写在最前面，也写在最后面）

1. **在拿到判定表命中的那一行之前，不许再改正文任何一个键。**
   本轮代码只加观测：`RunReportBuilder.signFields` 的键集、顺序与取值**未动**
   （`signMaterial` / `signMaterialDigest` 是新增的只读函数，不参与签名）；
   `ObsUpload.bareClient()` 的四个参数**未动**；上传顺序（`time → ticket → put → save`）**未动**。
2. **不要**在复现会话里顺手改 `status`、`complete`、`geeToken`、`errorCode`、
   `selRunTime`、`calorie`、`avgPower`、`speed` 或任何加密/签名参数——那会让本次证据作废。
3. **不要**用 27 s / 289 m / 0 点的包复现：本客户端已拒绝发送（`RunUploadQueue.kt:184`），
   上一次 `-10000` 是修复前的包，且官方客户端对这个包根本不会上传
   （`OutdoorRunViewModel.finishRun`，见 `2026-11-01-save-record-10000.md` §0.1）。
4. 失败后**只重试一次**再导出。多次重试会让「哪一组对应哪一次」难以对齐；确实需要第三次，
   每组单独抄。
5. 导出文件不要贴进任何公开渠道；`[UPLOAD-TRACE]` 已经不含正文，但 `WireLog` 的其他行
   可能含服务端原样回传的文本。

---

## 6. 判完之后往哪走（按判定分支，不预设答案）

| 判定 | 下一步（各一条，不展开） |
| --- | --- |
| 两次相同、都 `-10000` | 服务端业务校验。逐字段做「同包体只换一个字段」的对照实验，一次只动一个键，且每次都要拿到新的 `signDigest` + `req=` 摘要记录 |
| 两次不同、都 `-10000` | 先 diff 两次的 `req=` 摘要与 `bodyLen`，锁定变动的键，再判断它是否本应稳定（例如 `stopTime` 本应恒定） |
| `obs status` 非 2xx | 先修 PUT：核对 `actualSignedRequestHeaders` 与 `contentType=text/plain`，不要动正文 |
| `ticket ok=false` | 先修凭证：看 `WireLog` 的 `api/obs/temporary/url` 状态与 `message`，不要动正文 |
| 一次失败一次成功 | 记下两次的时间差与登录态，按「时序/限流/登录态」处理，正文不动 |

复现结果回填到 `analysis/findings/2026-11-01-save-record-10000.md` 新增一节，并附上本表命中的行。

---

## 附：本机单测产出的真实样例（2026-11-02，非手写）

以下四行是 `RunUploadRepositoryTest.theUploadTraceNamesEveryStepOfARefusedAttempt` 走的真实链路
（fake gateway，`save/record` 回放 2026-11-01 的原句），以及 `TraceSampleDumpTest` 临时打印出来的
同一组行（该临时测试已删除）：

```text
10-14 17:46:40 I UploadTrace [UPLOAD-TRACE] build uuid=0b7c-1f7e-8a2b-4c1d-9e3f-2a5b6c7d-8e9f ok=true bodyKeys=45 bodyLen=930 signDigest=5d09-9281-594e-0134
10-14 17:46:40 I UploadTrace [UPLOAD-TRACE] ticket ok=true key=run_data/***/***.json
10-14 17:46:40 I UploadTrace [UPLOAD-TRACE] obs status=200 len=0 failure=none
10-14 17:46:40 I UploadTrace [UPLOAD-TRACE] save error=-10000 msg=成绩上传失败，服务器开小差，成绩已保存至本地，请稍后继续上传
```

`signMaterial` 的键序（同一份 `RunReportBuilder.build()` 产出）——前 5 个键两边完全一致：

```text
signFields 前 5 键: address, avgPower, avgStepFreq, calorie, complete
signMaterial 前 5:  address=, avgPower=163, avgStepFreq=210, calorie=85, complete=true
```

（上例是测试 fixture：1.65 km / 600 s / 2100 步 / 无档案 → 54 kg 兜底，`calorie=85`、`avgPower=163`；
真机数字以设备导出为准。）

全量单测：`./gradlew :app:testDebugUnitTest` → BUILD SUCCESSFUL，**83 个套件 / 753 个测试，
0 失败、0 错误、0 跳过**（用 `xml.etree.ElementTree` 解析 `app/build/test-results/testDebugUnitTest/*.xml`）。
