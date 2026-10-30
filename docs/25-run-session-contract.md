# 定点跑会话契约（起跑 → 取点 → 打卡判定 → 结束 → 上传）

对象：`com.zjwh.android_wh_physicalfitness` 7.3.93 (build 407)
方法：静态为主（jadx 反编译 + `libswsport.so` AArch64 反汇编 + ELF `.text` 字节扫描）；原版 app 的动态 hook 跳过（§7），
跑步链改为在自建探针上带真 token 实测（2026-10-30 09:30，见下方说明）
证据文件：[`analysis/findings/2026-10-30-run-session.md`](../analysis/findings/2026-10-30-run-session.md)（下文所有"证据 §N"都指该文件）；
实测证据：[`analysis/findings/2026-10-30-run-points-probe.md`](../analysis/findings/2026-10-30-run-points-probe.md)、
[`…-run-points-probe-authed.md`](../analysis/findings/2026-10-30-run-points-probe-authed.md)
证据等级沿用 `docs/16`：**confirmed**（有代码/实测）/ **business-error**（路由与鉴权都通、业务码拒绝）/ **absent**（路由线上不存在，404 与伪造路径同形）/ **likely** / **unconfirmed**

> **2026-10-30 09:30 起，本文的跑步链有三处由实测定论**（真实账号会话，`analysis/findings/2026-10-30-run-points-probe-authed.md`）：
> ① `destinationRun/points` 带真 token + 真 `sign` **仍然 404** → `absent` 定论；
> ② `distance/{d}` 只要 `sign` 正确就 **200/10000 并返回 5 个点** → `business-error` 的来源（10137）唯一变量是 `sign`，`runAreaId`/`uuid` 已排除；
> ③ `runModePolicy` 线上 `runMode 0–9` 只回 `policy ∈ {0,1}`、`runAreaModels` 恒 `null` → 服务端当前不下发定点跑。

---

## 0. 结论速览

| # | 结论 | 等级 |
| --- | --- | --- |
| 1 | 定点跑 = `policy == 2` → `RunEndStartViewModel` + `RunEndPImpl`（`mServiceType = 5`，`mPolicy = 2`） | confirmed |
| 2 | 定点跑取点**不走** `distance` 路由，走 `POST api/v560/get/destinationRun/points`（`type = 3`）——**客户端代码如此**；**该路由线上不存在**（带鉴权复现 404 + 8 个路径变体全 404），且 `type != 2` **无回退** → 定点跑在本服务端必然失败 | confirmed（客户端调用）/ **absent（线上 404）** |
| 3 | 随机/顺序跑走 `POST /api/v560/get/{key}/distance/{distance}`，`key` 硬编码 `1`，`distance` = `RunRuleModel.minDistance`（米，本账号 **1500**）；真 `sign` 下 200/10000 返回 5 个点 | confirmed（调用 + 实测） |
| 4 | `sign` **可离线算**：`MD5(("https://run.gxapp.iydsj.com"+path).replace("https","http") + salt5)`，32 位小写 hex | confirmed |
| 5 | 10137 的**唯一变量是 `sign`**，且 `sign` 与 path 绑定：同一请求只把 `sign` 换成真值即 200/10000；`sign=""` 与"用别的 path 的 sign"都 10137；`runAreaId` 取 `-1`/`0` 均 200、`uuid=""` + 真 sign 也 200 → **两项均排除**；`runec=""` 静态排除 | confirmed（实测） |
| 6 | `isValidPoint` 是**加权打分 > 65**，不是"连续 N 次"；权重表见 §4 | confirmed |
| 7 | 定点跑**没有逐点打卡**（`RunEndPImpl.getFivePoint()` 空方法体） | confirmed |
| 8 | 终点 25 m 判定（`core/sport/OooOO0`）**代码完整但调用链断了**，`isAroundEnd()` 全仓无调用方 | confirmed |
| 9 | 上传顺序：`gmttime` → OBS → `save/record`；时间同步失败**不阻塞**，时间差 >5 min 才阻塞 | confirmed |
| 10 | `allLocJson` 在 `save/record` 正文里**恒为空是设计如此**，轨迹只在 OBS 对象里 | confirmed |
| 11 | `runModePolicy` 线上 `runMode 0–9` 只回 `policy ∈ {0,1}`（仅 `runMode=1` 回 1），四个校区 id 结果相同，`runAreaModels` **恒 `null`** → 服务端当前**不下发** `policy=2`，定点跑的两条路（模式下发 + 路由存在性）都堵死 | confirmed（实测，限"现在/本账号/本服务端"） |

---

## 1. 状态机（文字版）

```
[准备] RunCreditFragment 读取 runModePolicy
   │  policy==0 → RunRandomStartViewModel (随机跑)
   │  policy==1 → RunSequenceStartViewModel (顺序跑)
   │  policy==2 → RunEndStartViewModel (定点跑)            ← 本文对象
   │  其它     → RunRandomStartViewModel
   ▼
[S0 待起跑] 用户点"开始"，setLocationPoint(true) 打开取点开关
   │
   ▼
[S1 等首个合法定位] AMap 每 5 s 回调 handleRunData(...)
   │   isValidPoint(gpsStatus, speed, count, radius, isGps, isEquals)
   │   ├─ false → mCount++；mCount==4 → 顶部提示、mCount 归零   （不阻塞，继续等）
   │   └─ true  → mValidLatLng = 本点；mCount = 0
   │
   ▼
[S2 取终点] 仅当 mValidLatLng 从 null 变为首点时触发一次
   │   POST api/v560/get/destinationRun/points   {type=3}
   │   body: longitude/latitude/selectedUnid/uuid/runec/runAreaId/sign
   │   ├─ 200 + PointAndPrize → mFivePoints = points；只取 subList(0,1) 展示；setMIsValid(true)
   │   │      → 预取 GeeTest token（interactive=5，partner.iydsj.com/api/v620/datacollection/geetest/deviceVerify）
   │   └─ 错误 → showFivePointError("获取终点失败", needFinish)
   │
   ▼
[S3 跑步中] 每次有效定位覆盖 mValidLatLng；不再取点
   │   getFivePoint(lat, lng) 是空方法 —— 无逐点打卡、无 per-point 请求
   │   mCount 只用于"连续 4 次无效就提示 GPS 差"
   │
   ▼
[S4 结束] finishSport(true)
   │   ├─ RunEndPImpl：mIsAroundEnd && mDisEnough && mTotalTime >= mSelMinRunTime
   │   │     → mFivePoints[0].setIsPass(true) + saveOrUpdate      （★ 静态不可达，见 §4.3）
   │   ├─ mTotalTime > 最小阈值 → updateLastValidPoint → addEntity → saveSportRecord()
   │   └─ 否则 → giveUpSportRecord()
   ▼
[S5 上传]（详见 §5）
   gmttime → OBS PUT → save/record → (签名兜底) → 成功/失败弹窗
```

**关键点**：顶点取点**只发一次**，且必须在"用户已按取点"之后、第一个合法定位点到达时。
`beginFivePointRequest()` 的 seq 号用于丢弃过期响应（`RunEndStartViewModel.java:41,59`）。

### 1.1 `policy` 的来源链（唯一来源：`v70103/runModePolicy`）

```
RunCreditFragment（计分跑/校园跑）
  └─ RunPolicyViewModel.getPolicy(runMode=1, operateType=0, isStartSport)
       └─ POST https://run.gxapp.iydsj.com/api/v70103/runModePolicy
            body {runMode, ruleUpdateTime, geoFenceUpdateTime, selectUnid, operateType}
            └─ BasicBean<RandomConfigBean>.policy   ← 0 随机 / 1 顺序 / 2 定点
```

| 下发 `policy` | ViewModel | 取点路由 |
| --- | --- | --- |
| 0 | `RunRandomStartViewModel` | `v560/get/1/distance/{d}` |
| 1 | `RunSequenceStartViewModel` | `v560/get/1/distance/{d}`（同一条） |
| 2 | `RunEndStartViewModel` | `v560/get/destinationRun/points`（**线上 404**） |
| 其它（含 `-1` 初值） | `RunRandomStartViewModel` | `v560/get/1/distance/{d}` |

- **客户端没有本地常量、没有"校园跑强制 =2"之类分支、没有 fallback**；`policy` 只能由服务端写。
- 失败路径只有一个：`onPolicyFailed` → 开始按钮置灰 + 原样弹 `RandomConfigBean.message`。
- `HomeViewModel.isSequence()` 在 `policy == -1` 时按"第一个点 `position < 5`"本地推断顺序/随机，
  那是**显示层兜底**，不是策略来源，也不影响取点路由。
- **`home/page` 与 `campus/zonelist` 都不含跑法字段**：`home/page` 真实 200 响应的 12 个顶层键里
  没有 `policy`/`runModePolicy`/`allowRun`/`runConfig`（`runModeModel` 只有 `freedomRunCalculate`）；
  `zonelist` 每个校区只有 `name/unid/allowChange`。**两者都不能替代 `runModePolicy`**。
- 本账号当前 `policy`：**已实测**，`runMode 0–9` 只回 `0` 或 `1`（仅 `runMode=1` 回 `1`），`runAreaModels` 十次全 `null`；
  四个校区 id（18401–18404）结果相同。**服务端当前不下发 `policy=2`**，见 §2.6。
- 不能由此断言「官方 App 也不能定点跑」：下发可能按学校/时间/白名单动态变化，本节只覆盖
  「2026-10-30、本账号、本服务端」。但这足以说明**当前做不了定点跑**。

> 依据：`RunPolicyViewModel.java:125-147`、`CommonServer.java:585`、`RandomConfigBean.java:24,64`、
> `RunCreditFragment.java:1798-1806`；静态论证见 `docs/27` §1 与 `analysis/findings/2026-10-30-run-mode.md` §1/§4.2；
> 线上取值见 `analysis/findings/2026-10-30-run-points-probe-authed.md` §D 第 3 点，
> 原文 `analysis/api/probe-out/20261030-094135/`（`runMode 0–9`）与 `analysis/api/probe-out/20261030-094106/`（四个校区）。

---

## 2. 每步端点表

### 2.1 起跑阶段

| 步 | Method | Path | 关键参数 | 来源 | 等级 |
| --- | --- | --- | --- | --- | --- |
| 策略下发 | POST | `api/v70103/runModePolicy` | 无坐标（`docs/17 §3.3` 已记）；body `{runMode, ruleUpdateTime, geoFenceUpdateTime, selectUnid, operateType}` | `RunPolicyViewModel` | confirmed（§2.6） |
| **定点跑取点** | POST | `api/v560/get/destinationRun/points` | 见 §2.3 | `CommonServer.java:130,350`；`RunEndStartViewModel.java:53` | **absent（线上不存在：带鉴权复现 404 + 8 个路径变体全 404，同轮对照路由 401、伪造路径 404 同形）** |
| GeeTest 预取 | POST | `https://partner.iydsj.com/api/v620/datacollection/geetest/deviceVerify` | `geeToken, interactive=5, errorCode, [rrid], [uuid]` | `CommonApiManager$getKeepReceipt$1.java:53-68` | confirmed |
| 随机/顺序取点 | POST | `/api/v560/get/{key}/distance/{distance}` | 见 §2.3 | `CommonServer.java:752`；`RunRandomStartViewModel.java:44,141` | business-error（§2.5：真 `sign` 下 200/10000） |

### 2.2 `type` 路由（三选一，实现在 `CommonApiManager$requestFivePoint$1.java:84-123`）

| `type` | 调用方 | 实际路由 | 备注 |
| --- | --- | --- | --- |
| `1` | **无调用方** | `requestFivePoint(1, d, …)` | 死分支 |
| `2` | 随机跑 `:141`、顺序跑 `:323` | `requestFivePoint(1, d, …)` → `/api/v560/get/1/distance/{d}` | `key` 写死 1 |
| **`3`** | **定点跑 `:53`** | `getFileEndPoint(…)` → `/api/v560/get/destinationRun/points` | 无 distance 段；**该路由带真 token + 真 `sign` 也 404（`absent`）**，且 `type != 2` **没有回退** |

### 2.3 请求体字段（七个，顺序固定）

```json
{"longitude": <double, GCJ-02>, "latitude": <double, GCJ-02>, "selectedUnid": <int>,
 "uuid": "<36 字符 UUID>", "runec": "<String>", "runAreaId": <int>, "sign": "<32 hex>"}
```

| 字段 | 语义 | 值来源 | 等级 |
| --- | --- | --- | --- |
| `longitude` / `latitude` | 当前有效定位点，**GCJ-02** | `mValidLatLng.getgLng()/getgLat()` | confirmed |
| `selectedUnid` | 本次跑步选中的校区 id | `Utils.Oooo000()`：DataStore `sp_key_run_unid`（缺省 `-1`），否则 `UserInfo.getUnid()` | confirmed |
| `uuid` | 请求唯一 id | `UUID.randomUUID().toString()`，**每次取点新生成** | confirmed |
| `runec` | 跑步码 | `mRunec`，map 起跑链路初始化为 `""`，**无 setter 调用** → 恒 `""` | confirmed（逻辑） |
| `runAreaId` | 跑步区域 id | `-1`（无对口校区）或 `RunAreaModels.id`；**从不写 0** | confirmed |
| `sign` | 请求签名 | `Utils.OooO0Oo(url)`，见 §3 | confirmed |

### 2.4 `distance` 段的语义

- `key` = 字面量 `1`（不是 roomId、不是 uid）。全仓只有 `requestFivePoint(1, …)` 两处调用。
- `distance`（仅随机/顺序跑用）= `mDistance` = `RunRuleModel.minDistance`（`RunStartViewModel.java:161-167`；`RunRuleModel.java:56`）。
  `RunRuleModel` 为空时字段保持默认 `0`（`:69` 只声明不初始化）。
- 定点跑调用点传的是 `type = 3, mDistance = -1`（`RunEndStartViewModel.java:53` 末两实参 `3, (256&256)!=0 ? -1 : 0`），
  **`-1` 不进路径**（`destinationRun` 路由没有 `{distance}` 段），只是方法签名的占位。
- 单位 = **米**（与 `selDistance`/`totalDis` 同源；`RunUploadHelper.java:251` 把 `mTotalDis`（米，double）转 int 写 `totalDis`）。
- 实测样例路径段 `/2000`，与"米"一致；本账号真实下发值 `minDistance = 1500`（§2.6）。
- 服务端是否按米解释：`unconfirmed`（`/2000` 与 `/1500` 都被接受，能证明的是"数值合法"，不是单位）。

> **`analysis/api/endpoint-catalog.json` 原有一处事实错误（2026-10-30 已随本次合并更正）**：
> `run.destination_run_points.notes` 曾写 "No call site passes a type other than 1 or 2" 与
> "unreachable from its only caller"。实际 `RunEndStartViewModel.java:53` 明确传 `3`，
> `requestFivePoint$1.java:99-110` 的 `type != 2` 分支就是为它准备的——两句都不成立。

### 2.5 取点成功的 `data` 结构（`distance` 路由，真 `sign`）

`POST api/v560/get/1/distance/2000` 带真 token + 真 `sign` + `runAreaId=-1` → **HTTP 200 / `error=10000`**，
`bodyLen=685`，`data` 结构：

```json
{"error":10000,"message":"成功","data":{
  "pointsResModels":[{"lon":<double>,"lat":<double>,"isFixed":<0|1>,"pointName":<string>,"glon":<double>,"glat":<double>}],
  "prizeResModel":{"prizeName":null,"logoUrl":null,"saveTime":0,"get":false,"open":false},
  "sportStartTime":<long, 毫秒>
}}
```

| 字段 | 说明 |
| --- | --- |
| `pointsResModels` | 打卡点数组；**这 3 次成功取点每次都是 5 个**（不能断言恒为 5，样本只有 3 次） |
| `pointsResModels[].lon` / `lat` | **不是 WGS-84**（旧文档此处写错过）。比 `glon/glat` 稳定偏 `+0.0065°` 经 / `+0.00625°` 纬，约 962 m、方位 169–171°；按 WGS-84 转换反而更远（1289 m）。量级同 BD-09 但常数不一致，来源未确认。**不要用它做几何计算**，详见 `docs/24` §3.4.7 |
| `pointsResModels[].glon` / `glat` | **GCJ-02**，与围栏 `points[].glon/glat` 同系，地图上用这一对 |
| `pointsResModels[].isFixed` | `1` = 固定点、`0` = 随机点；**每次恰好 1 个 `isFixed=1`，但位置随机** |
| `pointsResModels[].pointName` | 中文点位名（「西南门旁」「主干道2」「学生宿舍6」…） |
| `prizeResModel` | 奖品槽位，3 次样本全空 |
| `sportStartTime` | 服务端生成的起跑时间戳（毫秒） |

**限流**：同一账号 5 分钟内第 4 次取点返回 `10603「您在前5分钟内获取点位已达到3次…」`（前 3 次正常）。
排取点实验必须按这个节奏，否则会误判成参数错误。

> 依据：`analysis/findings/2026-10-30-run-points-probe-authed.md` §E，
> 原文 `analysis/api/probe-out/20261030-093041/06-k2-dist2000-sign-area-none.http.txt`。

### 2.6 `runModePolicy` 线上实测值（本账号）

`POST api/v70103/runModePolicy`，body `{"runMode":N,"ruleUpdateTime":0,"geoFenceUpdateTime":0,"selectUnid":18402,"operateType":0}`：

| `runMode` | 0 | 1 | 2 | 3 | 4 | 5 | 6 | 7 | 8 | 9 |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| 返回 `policy` | 0 | **1** | 0 | 0 | 0 | 0 | 0 | 0 | 0 | 0 |

- `runAreaModels` **十次全 `null`**；`selectUnid` 在 18401–18404 之间扫过，结果相同。
- `policy=1` 那次（`runMode=1`）额外带回了 `geoFence.geoFences[{id:1421, points[37]}]`，其余 `geoFence` 为 `null`。
- `runRuleModel` 实际下发：`minDistance=1500`、`minRunTime=360`、`validTime 06:00–21:00`、`dayGoal=8000`。
- **结论**：服务端当前**不下发 `policy=2`**；定点跑的两条路（模式下发 + 路由存在性）都堵死。

> 依据：`analysis/findings/2026-10-30-run-points-probe-authed.md` §D 第 3 点、§B.1 `g2`/§G；
> 原文 `analysis/api/probe-out/20261030-093041/03-g2-run-mode-policy.http.txt`、`20261030-094135/`（rm0–rm9）、
> `20261030-094106/`（四个校区）。

> 常见误解：`RunUploadHelper.java:258` 的 `selDistance` 兜底 `2000` 是**上传实体**的兜底，不是起跑请求的 `distance`，
> 两者虽共用 `minDistance` 字段，走的不是同一条代码路径。

---

## 3. 签名：`sign` 是离线可算的

`core/Utils.java:248-259` + `core/o00O00O.java:69-107`：

```text
base = ("https://run.gxapp.iydsj.com" + path).replace("https", "http")
sign = MD5_hex_lower( base + salt5 )        salt5 = "2slhe02lsfiwowlcixisla_sls-_slaor"（33 字符）
```

- `replace("https","http")` 是全局替换，实际只影响前缀，等价于"scheme 降级后参与摘要"。
- `OooO0OO` 的 `toCharArray()` 循环（`:72-76`）是死代码，真正参与摘要的是 `getBytes("UTF-8")`。
- 输出：逐字节 `& 0xff`，`<16` 补 `0`，`Integer.toHexString` → **小写、32 位**。

已算好的两条：

| path | base | sign |
| --- | --- | --- |
| `/api/v560/get/1/distance/2000` | `http://run.gxapp.iydsj.com/api/v560/get/1/distance/2000` | `45732c140c185c94e096316a297a6065` |
| `/api/v560/get/destinationRun/points` | `http://run.gxapp.iydsj.com/api/v560/get/destinationRun/points` | `959eb81bf04b7cf124f1a7c58ff5e7c0` |

> 这条结论**推翻**了三处旧写法：`docs/16 §2.3`、`docs/24 §3.4.7/§4`、`analysis/api/endpoint-catalog.json` 里
> "`sign` 只能在真实跑步会话内获得 / 缺跑步会话参数" 的说法。`sign` 只依赖 path 字符串，不需要会话。

### 3.1 记录签名（上传阶段）——与 `sign` 不同的一套

| 函数 | 写入 | 值 |
| --- | --- | --- |
| `HttpUtil.signRunRecord(e, z)` `:204` | `originalSign` **和** `signature` | `originalSign` = 排序 `k=v&…`（无盐）；`signature` = `MD5(串 + salt5)` |
| `HttpUtil.signRunRecord2(e, z)` `:220` | 只写 `signature` | 同上带盐那个 |

排序规则两种都用 `compareToIgnoreCase`（`o00O00O.java:48-67`），salt **直接贴末尾无分隔符**；
`OooOO0(map)`（`:121-131`）丢 `null` 值与键名 `signature`。

**签名键集合 = `UploadSignEntity` 的 31 个字段**（类体已可读，见 `docs/23`、findings §7）：

```text
address avgPower avgStepFreq calorie complete errorCode faceCheck geeToken getPrize goalId
policy selDistance selRunTime selectedUnid speed sportType startTime status stopTime themeId
totalAscent totalDis totalSteps totalTime uid unCompleteReason unauthorized useMobilityTools
uuid validDis validTime
```

`z == true`（`sportType == 3`）时额外 `roomId`。
**坑**：ViewModel 上传链路 `RunUploadHelper.OooO0o0`（`:497`）传常量 `false`，
所以即使 `sportType == 3` 也**不**把 `roomId` 纳入签名；只有 Presenter 链路的"验证签名失败"重签兜底才动态判断。

---

## 4. 打卡判定

### 4.1 点级有效性：`isValidPoint`（native，已完整还原）

JNI：`isValidPoint(int gpsStatus, float speed, int count, float radius, boolean isGps, boolean isEquals)`
（`com/zjwh/sw/sport/SportJniUtils.java:17`，符号入口 `0x10e84`，388 字节）。

**加权打分表**（满分 85）：

| 项 | 条件 | 分 |
| --- | --- | --- |
| 序号 `count` | `<3` / `3–4` / `5–7` / `8–14` / `≥15` | `0` / `5` / `15` / `25` / `30` |
| GPS 类型 `isGps` | `==1` / `==2` / 其它 | `30` / `20` / `15` |
| 精度半径 `radius` | `<10 m` / `10–50` / `50–100` / `≥100` | `30` / `20` / `10` / `0` |
| 速度 `speed` | `>0` / `≤0` | `10` / `0` |

**判定**：`score > 65` **且** `isGps != 0` **且** `isEquals == false`。

要点：
- 阈值是**严格大于 65**（汇编 `cmp w8, 0x41; cset hi`）。
- **没有"连续 N 次"门槛**。`count < 3` 也能通过（`30+30+10 = 70 > 65`）。
- `radius < 10 && isGps==1 && speed>0` 时 `70 > 65`，**即使序号分为 0 也通过**。
- `isEquals == true`（与上一点 `gLat/gLng` 完全相等）**直接失败**。
- native **不强制 GPS**，只是加权；真正强制的是 Java：`runAreaId != -1` 时额外 `&& isGPSLocation`（`RunStartViewModel.java:228`）。
- 汇编里 `0x10eb4` 那段读 `.bss` 全局 `[0xbf84c]` / `[0xbf848]` 的分支是**死代码**：
  `.text` 全量扫描（两轮，不同匹配口径）**0 条 store 指令**指向这两个地址 → 恒为 0 → 恒跳 `0x10f00`，
  连 `0x10ee4` 的自旋也不可达。详见 findings §4.4。

`mCount` 是**失败计数器**：`isValidPoint == false` 时 `mCount++`，到 4 就提示"GPS 信号差"并归零；
成功时 `mCount = 0`。与打卡判定无关（`RunStartViewModel.java:264-272`）。

### 4.2 定点跑：没有逐点打卡

```java
// mvi/sport/RunEndPImpl.java:130
@Override public void getFivePoint(double latitude, double longitude) { }
```

跑动过程中没有 per-point 请求，也没有"经过中间点就打卡"的逻辑。
对比：随机跑 `RunRandomPImpl.java:338-360`（遍历未过点，haversine ≤ 25 m 返回 2/1）、
顺序跑 `RunSequencePImpl`（只判首个未过点，`position == 999` 哨兵返回 0）、
插件版 `FivePointPlugin.java:256-273`（同样 25 m）。

### 4.3 终点判定：25 m 圆 —— 代码在，但触发链断了

```java
// core/sport/OooOO0.java:13-15（serviceType 5 专用，定点跑）
public boolean OooOoO0(double d, double d2) {
    return this.OooO0OO.OooO0OO(this.OooOo0o, new SWLatLng(d, d2, -1.0d, -1.0d)) <= 25.0d;
}
```

装配链是完整的：`RunEndPImpl.mServiceType = 5` → `resolveServiceTypeForBind()`（`BaseRunPImpl.java:900-928`）
对 `CreditRunPIml + mPolicy == 2` 返回 `5` → `core/sport/OooO0O0.OooO00o(context, 5)` 的 `case 5` 造 `new OooOO0(context)`。

但是：
- `RunEndPImpl.isAroundEnd()`（`:219-233`）是整个仓库里 `isAroundEnd` 的**唯一实现**，
  而 `grep -rn "isAroundEnd()"` 在全部 jadx 产物中**没有任何调用方**（只有接口声明 `mvi/sport/o000oOoO.java:7`）。
- `mIsAroundEnd` 只有 `RunEndPImpl.java:230` 一处赋值（就在 `isAroundEnd()` 内部），无其它写点。

后果（`RunEndPImpl.getTipMsgAndSetStatus()` `:142-201`，结束面板文案分支）：

```
:161  z && mIsAroundEnd && totalTime >= selMinRunTime  → msg_finish_complete_due   ← 不可达
:169  !z                                              → msg_finish_uncomplete_dis
:179  totalTime < selMinRunTime                       → msg_finish_uncomplete_time
:187  else                                            → msg_not_around_end         ← 实际落点
```

同理 `finishSport` 里"三条件成立才 `mFivePoints[0].setIsPass(true)`"（`:75-88`）与
`RunEndPImpl.isSportComplete()`（`:274`）在静态可达路径下恒为 false。

**并行实现**：ViewModel 层的 `CreditRunViewModel.isSportComplete()`（`:1457-1471`）
在 `policy == 2` 时**恒返回 true**（只要 `totalDis ≥ 100 m` 且时长过最小阈值）。
线上哪一套生效：`unconfirmed`（需要一次真实结束跑看弹的是"完成"还是"未在终点附近"）。

### 4.4 服务端如何确认（unconfirmed）

客户端**没有**"到点打卡"的单独请求。逐点状态随 `save/record` 一起提交：

`entity/PointJsonEntity.java`：`fivePointJson / geoFencesJson / runAreaId / useZip / freedomShowFence`
（构造在 `RunUploadHelper.java:305-318`，`runAreaId` 缺省 `-1`）。
`FivePoint` 字段：`flag,id,isFixed,isPass,lat,lon,pointName,state,glon,glat,position`。

服务端是否重算 `isPass`/`validDis`、是否要求 OBS 对象先存在：`unconfirmed`（无响应样本）。

---

## 5. 结束 → 上传顺序

### 5.1 主链（ViewModel 版，`CreditRunViewModel`）

```
finishRun(true)                                   :1356
 └─ startUpload()                                 :1189
     └─ RunUploadHelper.OooO0OO(onTimeOk, onTimeError, onError)   :402
         └─ GET api/v3/getserver/gmttime
              null          → onTimeOk      = uploadToObs()
              |Δ| ≤ 5 min   → onTimeError   = "请修改为准确的北京时间后再上传"   ★ 阻塞
              else          → onError       = handleUploadFailed()
              请求失败       → onTimeOk
     └─ uploadToObs()                              :1313
         └─ buildUploadData → Pair<UploadFormatEntity, RunDataEntity>
         └─ RunDataUploadManger.OooOOo(hour, entity, ok, err)      :386
              ├─ DAO 已有同 uuid/uid 且已上传标记 → 直接成功，不重复 PUT
              ├─ POST api/obs/temporary/url  {bucketName:"iydsj-hbase-hot", objectKey, method:"Put", contentType:"text/plain"}
              ├─ PUT https://iydsj-hbase-hot.obs.cn-east-3.myhuaweicloud.com/<type>/<startTime>/<uuid>.json
              ├─ ok  → uploadRecord(entity)                     :1251
              └─ err → handleUploadFailed()                     :1121
 └─ uploadRecord(entity)  mUploadCount++
     └─ POST api/v70260/runnings/save/record   (body = signRunRecord(entity,false))
         ├─ 成功(bean!=null)  → 关闭记录、发"上传成功+抽奖"事件
         ├─ 成功(bean==null)  → 视为重复/已上传，直接关闭记录
         └─ 失败             → sendEvent(上传失败, mUploadCount > 1 ? 2 : 1)
```

**时间校验的真实语义**（`RunUploadHelper$OooO00o.onSuccess` `:79-87`，注意字段名与语义相反）：

| 服务端返回 | 走哪个回调 | 语义 |
| --- | --- | --- |
| `null` | `OooO00o`（= `onTimeOk`） | 拿不到时间 → **照样上传** |
| `|Δ| ≤ 5 min` | `OooO0O0`（= `onTimeError`） | 时间"对得上" → **提示用户改时间，阻塞** |
| `|Δ| > 5 min` | `OooO0OO`（= `onError`） | 通过 |
| 请求失败 | `OooO00o` | 照样上传 |

即：**`gmttime` 的成败不决定上传，只有"本地时间与服务端偏差 ≤5 分钟"这一种情况会阻断上传**（因为此时说明设备时间被改过，成绩不可信）。

### 5.2 Presenter 版（`BaseRunPImpl`，旧链路，可作第二实现对照）

```
saveSportRecord()          :2042   已在上传中→return；无网→showUploadFailed(true)
 └─ uploadScore()          :2588   mOnUpload = true; showUploadDialog(0); emitSenseData()
     └─ GET api/v3/getserver/gmttime        :1298 → OooO00o.onSuccess :298-320
          |Δ| ≤ 5 min → uploadObs() ；否则 showHandleNetworkTime()
          onError     → uploadFailed()
 └─ uploadObs()            :2415   RunDataUploadManger.OooOOo(hourStart, runDataEntity, ok, err)
      ok  → "SessionId 回来了" → uploadRecord()      :2578
      err → getUploadObsError(msg, code, startTime, entity) → POST api/v1/obs/error
 └─ uploadRecord()         :2578   → getSaveSportRecord(body)  :870 → POST api/v70260/runnings/save/record
      onError:
        10304（重复）            → uploadSuccess(null) + dismissUploadDialog
        "验证签名失败"（精确匹配）→ signRunRecord2(entity, sportType==3) → POST api/runnings/upload/originalSign {uuid, originalSign}
        其它                     → showUploadDialog(mUploadCount > 1 ? 2 : 1)，记录留在队列等下次重传
```

### 5.3 各失败点的回退

| 失败点 | 后果 | 是否自动重试 |
| --- | --- | --- |
| `gmttime` 请求失败 | 继续上传 | — |
| `gmttime` 偏差 ≤5 min | 阻断，提示改设备时间 | 用户手动重试 |
| OBS 预签名失败 / PUT 失败 | `handleUploadFailed`；`RunDataUploadManger` 标记为未上传并保留 DAO 行 | 下次 `retryUpload` / 重新进入时重传 |
| `save/record` 网络错误 | 弹窗（按 `mUploadCount` 分级） | 记录保留 |
| `save/record` → `10304` | 视为已上传，直接成功 | — |
| `save/record` → `"验证签名失败"` | 重算 `signature` 后打 `originalSign` 兜底接口 | 一次 |
| OBS 成功但 `save/record` 失败 | OBS 对象已在云端，记录未落库；重传时会重新 PUT（DAO 未标记） | 下次重传 |

### 5.4 `allLocJson` 能不能为空

**能，而且就是空。** `RunUploadHelper.java:248` 直接 `setAllLocJson("")`，
`UploadFormatEntity.allLocJson`（`:15`）在整个 `buildUploadData` 里**没有任何其它写点**。

轨迹的唯一载体是 OBS 对象：
`LocJsonEntity(false, gson.toJson(locList))`（`:238`）→ 写本地文件 → gzip + Base64 → PUT。
`LocJsonEntity`（`entity/LocJsonEntity.java`）只有两个字段：`allLocJson: String`、`useZip: boolean`。

所以 `save/record` 正文里 `allLocJson` 为空是**原版设计**，不是缺参数。
但"服务端是否要求 OBS 对象先存在"：`unconfirmed`（客户端顺序上是 OBS 先成功后 `save/record`，OBS 失败则不继续）。

---

## 6. 10137「请求不合法」成因 —— 已闭合：只校验 `sign`

### 6.1 第一轮实测（2026-10-30 05:55，无真 `sign`）

```text
POST https://run.gxapp.iydsj.com/api/v560/get/1/distance/2000
{"longitude":113.3,"latitude":22.4,"selectedUnid":"<masked>","uuid":"","runec":"","runAreaId":0,"sign":""}
带完整鉴权头（token/tokenSign/uid/DeviceId/headerSign len=1568/nonce/timeStamp）
→ HTTP 200  body={"error":10137,"message":"请求不合法","data":null}
```

路由与网关鉴权都过了（不是 401/404），拒绝发生在业务层。

### 6.2 逐字段对照静态实现

| 字段 | 静态实现会发 | 第一轮实测 | 判定（含第二轮实测） |
| --- | --- | --- | --- |
| `longitude/latitude` | 当前有效定位点（GCJ-02） | `113.3 / 22.4`（手填的广州中心） | **不构成拒绝**：第二轮用真实坐标 `113.415164 / 22.475403` 成功（是否校验围栏未单独对照） |
| `selectedUnid` | int | 被 mask | **不构成拒绝**：第二轮真值 `18402` 成功 |
| `uuid` | `UUID.randomUUID()`（36 字符） | `""` | **已排除**：`uuid=""` + 真 `sign` → 200/10000（§6.4） |
| `runec` | `""`（map 起跑恒空） | `""` | **排除**（实现本来就发空，两轮都发空） |
| `runAreaId` | `-1` 或真实 `RunAreaModels.id` | `0` | **已排除**：`0` 与 `-1` 均 200/10000（§6.4） |
| `sign` | 32 位小写 hex | `""` | **唯一变量**（§6.3） |

### 6.3 结论：`sign` 是唯一变量，且与 path 绑定

| case | 只改什么 | 结果 |
| --- | --- | --- |
| `distance/2000` + 真 `sign` | 基准 | **200 / 10000，5 个点** |
| `distance/2000` + `sign=""` | `sign` 空 | 10137 |
| `distance/2000` + **`destinationRun` 那条 path 的 `sign`** | 拿别人的 sign | 10137 |
| `distance/2000` + 真 `sign` + `runAreaId=0` | 区域 id | 200 / 10000 |
| `distance/2000` + 真 `sign` + `uuid=""` | 请求 id | 200 / 10000 |

- 服务端**不是"非空即通过"**，而是校验 `sign` 与 path 的对应关系——这解释了第一轮"随手填 sign 也 10137"。
- 三个原可疑项里**只有 `sign` 成立**；`runAreaId`、`uuid` **全部排除**。
- `runec=""` 在两轮的**成功请求里也是 `""`**，静态与实测一致，不是原因。

> 依据：`analysis/findings/2026-10-30-run-points-probe-authed.md` §B.2 / §C.1；
> 原文 `analysis/api/probe-out/20261030-093041/`（k1–k5）、`analysis/api/probe-out/20261030-093534/`（u1/u2）。

---

## 7. 动态观测：跳过

设备 `0586D49041A00540` 上原 app（7.3.93/407）已安装并在运行（pid 18104）。但：

```text
frida-ps -D 0586D49041A00540                                → 可用（能列进程）
frida -f <pkg> -D … -l /dev/null                            → Failed to spawn: need Gadget to attach on jailed Android
frida -p 18104 -D … -q -e "console.log(Process.arch);"      → Failed to attach: unable to connect to remote frida-server: closed
```

设备非 root，`/data/local/tmp` 无 `frida-server*`，无 `su`。spawn 要推 gadget、attach 要 root/frida-server，
都要往设备写文件 → 超出"只读观测"授权。**按任务要求跳过，未安装任何东西**。

备用脚本已写好：`/tmp/sw-run-hook.js`（hook `okhttp3.Request$Builder.build`、`Response.isSuccessful`、
`core.Utils.OooO0Oo(String)`、`SportJniUtils.getSecretKey(int)`、`CommonApiManager.o000OoOO`、四个起跑 VM 的 `requestFivePoint(Z)`）。
有 gadget 或 root 时直接 `frida -U -f <pkg> -l /tmp/sw-run-hook.js` 即可拿到真实请求形状。

---

## 8. 最小可复制 curl

`sign` 已离线算好，直接可用（token 等占位符需要真实账号）：

```bash
PATH_SEG="/api/v560/get/1/distance/2000"
SALT="2slhe02lsfiwowlcixisla_sls-_slaor"
SIGN=$(python3 -c "import hashlib,sys; s=('https://run.gxapp.iydsj.com'+sys.argv[1]).replace('https','http'); print(hashlib.md5((s+sys.argv[2]).encode()).hexdigest())" "$PATH_SEG" "$SALT")
# → 45732c140c185c94e096316a297a6065

curl -sS -X POST "https://run.gxapp.iydsj.com${PATH_SEG}" \
  -H "Content-Type: application/json;charset=utf-8" \
  -H "Accept: application/json" \
  -H "token: <ACCESS_TOKEN>" \
  -H "tokenSign: <TOKEN_SIGN>" \
  -H "uid: <UID>" \
  -H "DeviceId: <32 位设备 id>" \
  -H "appVersion: 7.3.93" \
  -H "osType: 0" \
  -H "osVersion: 17" \
  -H "timeStamp: $(date +%s%3N)" \
  -H "nonce: <36 位随机串>" \
  -H "headerSign: <网易易盾 headerSign>" \
  --data-binary "{
    \"longitude\": 113.3,
    \"latitude\": 22.4,
    \"selectedUnid\": <unid, 来自 token 账号的 UserInfo.getUnid()>,
    \"uuid\": \"$(cat /proc/sys/kernel/random/uuid)\",
    \"runec\": \"\",
    \"runAreaId\": -1,
    \"sign\": \"${SIGN}\"
  }"
```

**哪些字段必须来自真实会话**（不能离线构造）：

| 字段 | 来源 | 能否离线 |
| --- | --- | --- |
| `sign` | 只依赖 path + salt5 | **能**（已给值；**这是唯一被服务端校验的字段**） |
| `runec` | map 起跑链路恒 `""` | 能（就是空串；成功的实测请求里也是空） |
| `uuid` | 本地 `UUID.randomUUID()` | 能（实测发 `""` 也 200） |
| `longitude/latitude` | 设备当前 GCJ-02 坐标 | 能（手填；实测用真实坐标成功，是否校验围栏未单独对照） |
| `selectedUnid` | 账号绑定的校区 id | **不能**（必须真账号的 `UserInfo.getUnid()` 或 `sp_key_run_unid`） |
| `runAreaId` | 客户端从 `runModePolicy` 的 `runAreas` 里取 `RunAreaModels.id` | **事实上不必**（实测 `-1` 与 `0` 都 200/10000）；客户端仍按实现发 `-1` |
| `token` / `tokenSign` / `uid` | 登录态 | **不能** |
| `headerSign` | 网易易盾白盒（`docs/13`、`docs/15`） | **不能**（需 native 实现或真机） |
| `timeStamp` / `nonce` / `DeviceId` | 本地生成 + 设备 | 部分能（`DeviceId` 需与账号绑定） |

**注意**：这条 curl 会把 `longitude/latitude` 送到服务端。任务要求"不做写操作、不上传轨迹、不改账号状态"，
本文档写下这条命令时**未执行**它。等价的 POST 后来在真机上以探针形式跑过（2026-10-30 09:30，真 token + 真 `sign`），
结果 **200/10000、5 个点**（§2.5）；`selectedUnid` 必须是真账号的校区 id，`runAreaId` 则 `-1`/`0` 都行。

---

## 9. 与 `docs/17` 的差异

`docs/17-location-and-run-contract.md` 的 §2/§3/§6 是本轮的重点修订对象。

| # | `docs/17` 原文 | 本轮结论 | 影响 |
| --- | --- | --- | --- |
| 1 | §2.1 / §6.2：`isValidPoint` 的阈值"无法从静态分析确认（unconfirmed）" | **已完整还原**：加权打分 > 65、四项权重表、`isEquals` 一票否决、`.bss` 分支是死代码 | 由 unconfirmed → **confirmed** |
| 2 | §2.1 说 `isValidPoint` 参数是"卫星数、速度、序号、精度半径" | `bdGpsStatus` 是 **GPS 状态码**（`isGPSLocation == 1` 才是真 GPS），不是卫星数；`count` 是**定位回调序号**不是"序号" | 语义修正 |
| 3 | §2.2：`sign` 只在跑步会话内可得（与 `docs/16` 一致） | **可离线算**，本轮给出两条现成值；带真值实测 `distance` 路由 200/10000，`sign` 是 10137 的唯一变量 | 推翻 |
| 4 | §3.3 表格：`api/v560/get/destinationRun/points` 标 `confirmed` | 该路由**只被定点跑的 `type == 3` 用到**；**线上不存在**：8 个路径变体全 404，同轮对照路由 401、伪造路径 404 同形；带真 token + 真 `sign` 复现同一 404 → **`absent`**（定论） | 等级改为 **`absent`** |
| 5 | 全文没有区分 `type` 1/2/3 | 三种跑法走**两条不同路由**：随机/顺序 → `distance/{d}`（type 2），定点 → `destinationRun/points`（type 3），type 1 是死分支 | **新增**（`docs/17` 完全没提） |
| 5b | `analysis/api/endpoint-catalog.json` `run.destination_run_points.notes`："No call site passes a type other than 1 or 2"、"unreachable from its only caller" | **错误**：`RunEndStartViewModel.java:53` 传 `3`，`requestFivePoint$1.java:99-110` 就为它准备 | **已于 2026-10-30 连同 `confidence` 一起更正**（catalog 已改为 `absent` 并重写 notes） |
| 6 | 全文没有"定点跑无逐点打卡" | `RunEndPImpl.getFivePoint()` 是空方法体、`getTargetData` 加"在终点附近提交" | **新增** |
| 7 | §3.1 表格："分模式完成条件 …… 约定终点 `距离 && 距终点 <= 25 m && 时长`" | 25 m 逻辑**代码在但调用链断了**（`isAroundEnd()` 无调用方，`mIsAroundEnd` 恒 false）；ViewModel 层的 `isSportComplete()` 在 `policy==2` 时**恒 true** | 需要改：不是"同时满足"，而是"两套实现，一套死一套恒真" |
| 8 | §2.5 说 `UploadFormatEntity` 只有 method_ids、类体缺失 | **类体存在**（`analysis/jadx-entity/sources/.../entity/UploadFormatEntity.java`，497 行，45+ 字段全可读） | 由 unconfirmed → **confirmed** |
| 9 | §6.1 / §6.5：`UploadSignEntity` 类体缺失、"无法离线复算 signature" | **类体存在**（107 行）；31 个签名键 = 字段名（反射）；`signature` 可离线复算 | 由 unconfirmed → **confirmed** |
| 10 | §6.1：`MyLocation`/`FivePoint` 等实体类体缺失、Gson 键名恢复不了 | `MyLocation`（30 属性，带 `@SerializedName` 别名）、`FivePoint`、`LocJsonEntity`、`PointJsonEntity`、`PointAndPrize`、`RunRuleModel`、`RunAreaModels` 类体**都能读** | 由 unconfirmed → **confirmed** |
| 11 | §2.4："`signRunRecord` 会在 `setOriginalSign`/`setSignature` 之后把实体整体 Gson 序列化成 body，所以服务端两个字段都收得到" | 正确；补充：**ViewModel 上传链路永远传 `false`**，`roomId` 从不进签名 | 补充 |
| 12 | §2.3：`allLocJson = ""` 是"正文不带轨迹"（带 ★ 标记，语气像缺陷） | 是**设计如此**，不是缺陷：轨迹只走 OBS；`UploadFormatEntity.allLocJson` 全类无其它写点 | 措辞修正 |
| 13 | §3.3：`api/v560/{roomId}/get/five/points` 标 `confirmed` | 带鉴权实测**可达但无可用值**：`roomId=18402`（校区 id）→ 10601，`roomId=1` → -10000 NPE；App 内仍是**死代码**（无调用方） | 等级改为 **`business-error`**（不是可用端点） |
| 14 | 全文未提 `runAreaId` 的取值来源 | `-1` 或 `RunAreaModels.id`，**从不写 0**（实测服务端不校验它，`0`/`-1` 均 200） | **新增** |
| 15 | 全文未提 `distance` 的单位与来源 | `distance` = `RunRuleModel.minDistance`，单位**米**；`key` 写死 `1` | **新增** |
| 16 | 全文未提 GeeTest 预取 | 定点跑取点成功后立刻预取 `interactive=5` 的 token（`getKeepReceipt$1` → `partner.iydsj.com/api/v620/datacollection/geetest/deviceVerify`） | **新增** |
| 17 | 全文未提 `mCount` 语义 | `mCount` 是**失败计数器**（连续 4 次无效 → 提示），不是"连续有效 N 次" | **新增 / 纠偏** |

### 9.1 `docs/17` 仍然正确、本轮未推翻的部分

- §2.4 签名函数三分（`signRunRecord`/`signRunRecord2`/`signExerciseRunRecord`）的表格与代码逐行一致。
- §2.4 末尾关于 `roomId` 只在 `sportType == 3` 且两条链路签名输入可能不同的记录（本轮补充了"ViewModel 链路传 false"）。
- §2.5 `UploadFormatEntity` 的 getter 只覆盖 16 个属性、`getSpeed()` 返回 `long` 而 `setSpeed()` 收 `double`——已复核，正确。
- §3.2 `MyLocation.type` 状态机（`-1/0/3/5/6/7/8/9`）——本轮未重新验证，与 `core/sport/OooOOO0.java:566` 一致，保留原等级。
- §3.3 端点表里除 `destinationRun` 与 `{roomId}/get/five/points` 两条外的等级。

---

## 10. 未确认项（明确列出，未写成结论）

1. ~~**10137 的服务端真实拒因**~~ —— **已关闭**：唯一变量是 `sign`（且与 path 绑定）；
   `runAreaId`、`uuid` 都已实测排除，详见 §6。仍**未单独对照**的只剩"伪造坐标是否会因围栏校验被拒"（不影响结论）。
2. ~~**`api/v560/get/destinationRun/points` 线上是否 404**~~ —— **已关闭：是 404，且是路由不存在**。
   第一轮（无会话）8 个路径变体全 404，同一轮里存在的路由（含 `v560/get/1/distance/2000`）全部 401，
   伪造路径的 404 与它逐字段同形；第二轮**带真 token + 真 `sign`** 复现同一 404（同轮 g0/g1/g2/g3/k2/k3 全 200），
   404 先于 token 校验，**与鉴权无关**。
   因此 `RunEndStartViewModel.onError` 的 `"获取终点失败"` 就是定点跑的线上现状；
   客户端**没有**回退到 `distance` 路由的分支，`type != 2` 直接落到 `getFileEndPoint`。
   定论见 `analysis/findings/2026-10-30-run-points-probe.md` §4 + `…-run-points-probe-authed.md` §B.2/§C.2，
   汇总见 `docs/27` §0 第 4/5 条。
   **原挂在条 2 下的 open 项「服务端是否仍会下发 `policy == 2`」也已关闭**：`runMode 0–9` 全扫只回 `{0,1}`，
   见 §2.6。
3. **定点跑"到达终点"到底由哪一套实现生效**：`RunEndPImpl`/`OooOO0` 的 25 m 判定（调用链已断）vs
   `CreditRunViewModel.isSportComplete()`（`policy==2` 恒 true）。
4. **服务端是否重算** `isPass`/`validDis`/`totalDis`，以及是否要求 OBS 对象先存在。
5. ~~**`RunRuleModel.minDistance` / `minRunTime` 的实际下发值**~~ —— **已拿到**：本账号 `minDistance=1500`、
   `minRunTime=360`（秒）、`validTime 06:00–21:00`、`dayGoal=8000`，见 §2.6。是否按学校/时间变化：未测。
6. `distance` 路由段的单位，服务端是否按米解释（静态只能证明客户端同源为米）。
7. `headerSign`（网易易盾白盒）的构造——见 `docs/13`/`docs/15`，本轮未涉及。
