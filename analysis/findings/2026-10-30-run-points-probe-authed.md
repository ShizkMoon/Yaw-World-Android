# 定点跑取点路由 · 带鉴权实测（2026-10-30）

**一句话结论：** 09:30:24 的第二次登录成功拿到会话，带真 token / 真 sign 跑完 11 条 case ——
**`POST /api/v560/get/destinationRun/points` 仍然 404**（不是鉴权问题，路由在 run 主机上不存在），
而 **`POST /api/v560/get/1/distance/2000` 在真 sign 下从 10137 变成 200/10000 并返回了完整的 5 个点**。
因果链同时被隔离：`sign=""` 与「用别的 path 的 sign」都复现 10137，而 `runAreaId=0`、`uuid=""` 都不影响结果。
结论：**线上可用的取点路由是 `distance` 那一条，定点跑在这台服务端上跑不起来**——客户端代码里没有任何地方用 `distance` 取定点跑的点，
而 `runModePolicy` 线上只回 `policy ∈ {0,1}`，压根不产生 `policy=2`（定点跑）这条分支。

---

## §A 登录与会话

| 项 | 值 |
| --- | --- |
| 第一次登录（08:14:40） | `200` / `10121`「此账号已在其他设备登录…请过一小时后登录」——冷却窗口内 |
| 冷启动防误触 | 08:18 探针前把 `autologin.json` 改名 `autologin.json.hold`，避免探针冷启动再发一次登录 |
| 第二次登录（09:30:24） | `200` / **`10000` 成功**，`data` 含 token（36 位）、`unid=18402`、`campusName=广东*** <校区>` |
| 会话落盘 | `shared_prefs/session_store.xml`（480 B）出现 |
| 探针环境 | `session=uid=14*** … tokenLen=36`、`whiteboxReady=true`、APK `2cc6…3aa5`、`0.2.0-live-debug` |
| 登录次数 | 全天两次，**每个冷却窗口各一次**；第二次由编排者明确授权（原答复选项 A 的第 2 步）。logcat 复核 09:30 之后只有一条 `POST /api/v70100/login` |

登录成功后立刻把 `autologin.json` 重新改名成 `autologin.json.hold`，此后的每一次探针冷启动都**不会再发登录**——
这是后面 5 轮探针（共 19 条请求）都能安全复用的原因。

---

## §B 主结果：11 条 case（`analysis/api/probe-out/20261030-093041/`）

### B.1 总表

| # | case | 请求 | HTTP | `error` | 判定 |
| --- | --- | --- | --- | --- | --- |
| g0 | user/info | `GET api/v70390/user/info` | 200 | 10000 | 会话有效，`unid=18402` |
| g1 | zonelist | `GET api/v61101/campus/zonelist?unid=18402` | 200 | 10000 | 4 个校区（18401–18404） |
| g2 | runModePolicy | `POST api/v70103/runModePolicy`（`runMode=4`） | 200 | 10000 | **`policy=0`**（真值，见 §E） |
| g3 | geofence | `POST api/v1/getGeoFenceForRun` | 200 | 10000 | 1 个围栏 `id=1421`，37 个顶点 |
| **k1** | **destrun** | `POST api/v560/get/destinationRun/points`，真 sign | **404** | — | **路由不存在** |
| **k2** | **dist2000 真 sign** | `POST api/v560/get/1/distance/2000` | **200** | **10000** | ✅ **取点成功，5 个点** |
| k3 | dist2000，`runAreaId=0` | 同上 | 200 | 10000 | 也成功 → `runAreaId` 不参与校验 |
| k4 | dist2000，`sign=""` | 同上 | 200 | **10137** | 对照：空 sign 必拒绝 |
| k5 | dist2000，用 destrun 的 sign | 同上 | 200 | **10137** | 对照：sign 与 path 绑定 |
| k6 | five/points（18402） | `POST api/v560/18402/get/five/points` | 200 | **10601** | 路由存在，业务拒绝 |
| k7 | five/points（1） | `POST api/v560/1/get/five/points` | 200 | **-10000** | 路由存在，服务端 NPE |

### B.2 逐条判定

**k1 `destinationRun/points` → 404（带真 token + 真 sign）。**
body 的 `sign = 959eb81bf04b7cf124f1a7c58ff5e7c0`（按 path 离线复算，与 `docs/25` §3.3 一致），header 里 `token` 36 位、`tokenSign` 32 位、`uid` 有值。
响应仍是 Spring 默认 404：`{"status":404,"error":"Not Found","message":"No message available"}`，没有 `exception` 字段。
对照：同一次运行里 g0/g1/g2/g3/k2/k3 全部 200 —— **鉴权已经通过，404 纯粹是「没有这个 handler」**。
这直接否掉了上一轮报告里保留的最后一种可能（「404 是因为没会话」）。

**k2 `distance/2000` 真 sign → 200/10000。**
上一轮（`20261030-055551`，有会话）同一路径返回 10137，当时 `sign=""`、`uuid=""`、`runAreaId=0`、`selectedUnid` 被打码。
本轮把 `sign` 换成真值后直接成功，说明 **`sign` 是 10137 的决定性变量**。

**k3 `runAreaId=0` → 200。**
`docs/25` §6 把 `runAreaId=0` 列为「并列可疑项」，本轮证否：`0` 与 `-1` 两种取值都返回 10000。
（`0` 确实不是客户端会写的值——静态实现只写 `-1` 或 `RunAreaModels.id`——但服务端不校验它。）

**k4 `sign=""` → 10137（复现上一轮）。**
与 k2 只差 `sign` 一个字段，结果从 200 掉到 10137。**因果成立。**

**k5 用 destrun 的 sign 去请求 distance 路由 → 10137。**
说明服务端不是「非空即通过」，而是**校验 sign 与 path 的对应关系**。这条同时解释了为什么「sign 随手填」在上一轮会撞 10137。

**k6 `18402/five/points` → 10601「获取跑步点位出错」。**
路由存在、鉴权通过、业务层明确拒绝。`18402` 是 `selectedUnid` 的值，不是 `roomId`；这个接口要的是**房间赛房间 id**，
校区 id 喂进去只会得到 10601。客户端里它本来就是死代码（`CommonApiManager$getDueRunFivePoint$1` 无实例化点）。

**k7 `1/five/points` → -10000「ERROR / Source must not be null」。**
服务端在这个 `roomId` 上抛了 NPE（`Source must not be null` 是业务层把空对象往下传的典型形态）。
与 k6 一起说明：**该路由可达，但只有真实房间 id 才有意义**；`1` 不是有效房间。

**频率限制（意外收获）：** 连续第 3 次请求取点后，服务端返回
`10603「您在前5分钟内获取点位已达到3次，在5分钟内无法再次获取点位」`。
这条限制只在「5 分钟内第 4 次」时触发，前 3 次均正常。后续任何取点实验都要按这个节奏排，否则会误判成参数错误。

---

## §C 因果隔离与地址族扫描

### C.1 `uuid` 是否参与校验（`analysis/api/probe-out/20261030-093534/`）

上一轮的 10137 样本里 `uuid=""`，`docs/25` §6 也把它列为可疑项。用一个只改 `uuid` 的对照把这条钉死：

| # | `sign` | `uuid` | 结果 |
| --- | --- | --- | --- |
| u1 | 真值 | `""` | **200 / 10000，5 个点** |
| u2 | 真值 | 合法 36 位 UUID | 10603（频率限制，不是参数错误） |

u1 成功即证否：**`uuid` 空不触发 10137**。u2 的 10603 是同一分钟内第 4 次请求触发的限流（见 §B.2 末尾），与参数无关。

### C.2 `destinationRun/*` 地址族扫描（`analysis/api/probe-out/20261030-082355/`，无会话时跑的）

为排除「只是写法不对」，把这一族 8 种写法与 2 个对照组放在同一次运行里：

| # | 路径 | HTTP |
| --- | --- | --- |
| e0 | `/api/v560/get/1/distance/2000`（已知存在） | **401** → 路由存在 |
| e1 | `/api/v560/get/destinationRun/points` | 404 |
| e2 | `…/destinationRun/point`（单数） | 404 |
| e3 | `…/get/destinationRun`（无尾段） | 404 |
| e4 | `/api/v560/destinationRun/points`（无 `get`） | 404 |
| e5 | `…/destinationRun/points/`（尾斜杠） | 404 |
| e6 | `…/destination_run/points`（下划线） | 404 |
| e7 | `…/destinationrun/points`（全小写） | 404 |
| e8 | `/api/v560/get/__no_such_route__/points`（伪造对照） | 404 |

e0 拿 401 而 e1–e8 全 404 且响应体逐字段同形（只有 `path` 不同）→ **不是字符集、大小写、尾斜杠、单复数的问题**。
`destinationRun` 在整个字符串池里只有一个实例（`analysis/strings/classes.strings.txt:518002`），内容就是客户端写死的那条。
加上 §B.2 的带鉴权复现：**`absent` 定论，不需要会话、不受写法影响。**

---

## §D 定点跑为什么在线上跑不起来（静态链条）

取点成功后，剩下的问题是「客户端会不会走到 `distance` 这条路」。静态结论是否定的，且新增了一条线上实测：

1. **客户端唯一的取点入参是 `policy`**：`RunCreditFragment.java:1802`
   `policy == 0 → RunRandomStartViewModel`、`policy == 1 → RunSequenceStartViewModel`、`policy == 2 → RunEndStartViewModel`、其它 → 随机跑。
2. **三个 ViewModel 的 `requestFivePoint` 都调 `CommonApiManager.o000OoOO(...)`**，只有 `type` 与 `url` 不同：

   | ViewModel | 行 | `type` | `url` | 实际路由 |
   | --- | --- | --- | --- | --- |
   | `RunRandomStartViewModel` | `:141` | `2` | `str` | `/api/v560/get/1/distance/{mDistance}` |
   | `RunSequenceStartViewModel` | `:323` | `2` | `str` | 同上 |
   | **`RunEndStartViewModel`** | **`:53`** | **`3`** | **`CommonServer.GetEndPoint`** | **`/api/v560/get/destinationRun/points`** |

   `o000OoOO`（`CommonApiManager.java:618`）把 `type`/`url` 原样塞进 `requestFivePoint$1` 的字段（构造器 `:33-47`），
   所以「`type=3` 只被定点跑用到」是**静态可证的**；分支本身（`invokeSuspend` 的 `if (i2 != 2)` → `getFileEndPoint`）
   也是正常可达的 Kotlin 代码，不存在「反编译造出不可达分支」的问题——**这条路客户端真的会走，只是服务端没有这个 handler**。
3. **线上 `runModePolicy` 根本不产生 `policy=2`。** 本轮把 `runMode` 从 0 到 9 全扫了一遍（`analysis/api/probe-out/20261030-094135/`），
   `selectUnid` 在 18401–18404 之间也扫过（`20261030-094106/`）：

   | `runMode` | 0 | 1 | 2 | 3 | 4 | 5 | 6 | 7 | 8 | 9 |
   | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
   | 返回 `policy` | 0 | **1** | 0 | 0 | 0 | 0 | 0 | 0 | 0 | 0 |

   只有 `runMode=1`（计分跑）回 `policy=1`，其余全部 `policy=0`；`runAreaModels` **十次全是 `null`**，
   四个校区 id 的结果也一样。

**合起来：** 服务端当前给这个账号下发的模式只有随机跑与顺序跑，定点跑（`policy=2`）没有下发；
即便下发，`RunEndStartViewModel:53` 调用的 `destinationRun` 路由在线上也不存在。两条路都堵死。

> 不能从「`policy` 从来不是 2」推出「官方 App 也不能定点跑」——服务端可能按学校/时间/白名单动态下发，
> 本次只覆盖「现在、这个账号、这台服务端」。但这足以说明**当前做不了定点跑**。
>
> 也不要把这里的第 2 点读成「客户端有 fallback 到 distance」：三个 ViewModel 是**互斥**的，
> `policy` 决定谁被实例化，`policy=2` 时只有 `RunEndStartViewModel` 存在，它没有任何走 `distance` 的分支。

---

## §E 取点成功的 `data` 结构（定点跑能不能做的关键）

k2（`distance/2000`，真 sign，`runAreaId=-1`）返回 `bodyLen=685`：

```json
{"error":10000,"message":"成功","data":{
  "pointsResModels":[   // array, len = 5
    {"lon":<double>,"lat":<double>,"isFixed":<int 0|1>,"pointName":<string>,"glon":<double>,"glat":<double>}
  ],
  "prizeResModel":{"prizeName":null,"logoUrl":null,"saveTime":0,"get":false,"open":false},
  "sportStartTime":<long, 毫秒>
}}
```

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `pointsResModels` | array，本次长度 **5** | 取 `distance` 米内可用的打卡点 |
| `pointsResModels[].lon` / `lat` | double | WGS-84 系（与 `glon/glat` 差约 0.0065°） |
| `pointsResModels[].glon` / `glat` | double | **GCJ-02 系**，与围栏点位同系，是地图上用的那套 |
| `pointsResModels[].isFixed` | int | `1` = 固定点（本次 1 个），`0` = 随机点 |
| `pointsResModels[].pointName` | string | 中文点位名（「西南门旁」「主干道2」「学生宿舍6」…） |
| `prizeResModel` | object | 奖品槽位，本次全空 |
| `sportStartTime` | long | 服务端生成的起跑时间戳（毫秒） |

要点：
- **三次成功取点（k2 / k3 / u1）返回的都是 5 个点，但内容每次不同**：`isFixed=1` 的位置分别是第 4 / 第 1 / 第 4 个，
  点名的组合也各不相同——服务端每次随机抽。样本只有 3 次，**只能确认「每次 5 个」在这 3 次里成立，不能断言恒为 5**。
- `isFixed=1` 的点每次恰好 1 个，但**是哪一个是随机的**。
- 与 `RunCreditFragment`/`RunFreeFragment` 的日志格式 `"起点…/n 五个点"+fivePoints` 一致：客户端确实按「五个点」用。

---

## §F 对 `docs/25` / catalog 的修订建议（本报告不改它们）

| 位置 | 现行 | 建议改为 |
| --- | --- | --- |
| `docs/25` §0 #2 | 「定点跑取点**不走** `distance`，走 `POST api/v560/get/destinationRun/points`｜confirmed」 | 拆两句：客户端代码如此（confirmed）；**该路由线上 404**（confirmed，带鉴权复现 + 8 变体扫描） |
| `docs/25` §2.1 表 | `destinationRun/points` 等级「confirmed（路由）/ unconfirmed（线上是否 404）」 | `confirmed（客户端调用）/ absent（线上 404）` |
| `docs/25` §6 表 | `runAreaId=0`、`uuid=""` 列为 10137 并列可疑项 | **两者都排除**：`runAreaId` 取 `-1`/`0` 均 200；`uuid=""` + 真 sign 也 200。**10137 的唯一变量是 `sign`**（且 sign 与 path 绑定） |
| `docs/25` §6「三个可疑项里服务端到底校验哪几个：unconfirmed」 | — | **已闭合**：只校验 `sign` |
| `docs/25` §10 未确认项「`destinationRun/points` 线上是否 404」 | 未关闭 | **已关闭：是 404** |
| `docs/25` 新增 | — | 建议补一条：`v70103/runModePolicy` 线上实测 `runMode 0–9` 只回 `policy ∈ {0,1}`、`runAreaModels` 恒 `null`（本报告 §D） |
| `analysis/api/endpoint-catalog.json` → `run.destination_run_points` | `confidence: "unconfirmed"` | `"absent"` |
| `analysis/api/endpoint-catalog.json` → `run.{roomId}/get/five/points` | `"unconfirmed"` | `"business-error"`（路由存在；`roomId` 必须是真实房间 id，喂校区 id 得 10601，喂 `1` 得 -10000 NPE） |

另：上一轮 `2026-10-30-run-points-probe.md` §8.1 留的两种可能，本轮已判定为 **(a) 客户端依赖的是一条不存在的路由**，
(b)「实际走 distance 但缺参数」不成立——`distance` 路由只要 sign 正确就能取点，但客户端没有用 `distance` 取定点跑点的代码路径。

---

## §G spec 的修正（本轮改动）

| 位置 | 原样 | 改成 | 依据 |
| --- | --- | --- | --- |
| `k6` path | `api/v560/{UNID}/get/five/points` | `api/v560/18402/get/five/points` | 占位符未替换，实测 URL 被转义成 `%7BUNID%7D`；改后 sign `625df4…de78` 自动对上 |
| `g2` body | `{}` | `{"runMode":4,"ruleUpdateTime":0,"geoFenceUpdateTime":0,"selectUnid":18402,"operateType":0}` | `RunPolicyViewModel.getPolicy()` `:125-145` 的真实字段；字段名是 `selectUnid` 不是 `selectedUnid` |
| `k5` 预期 | 「用 destrun 的 sign」 | 保留（对照） | 本轮实测确为 10137，符合预期 |

备份：`analysis/api/probe-specs/2026-10-30-run-points-authed.json.bak-before-k6fix`。
`EndpointProbe.kt` **没有 bug，未改**。

---

## §H 约束执行记录

| 约束 | 执行情况 |
| --- | --- |
| 登录次数 | 2 次，每个冷却窗口各 1 次（08:14 → 10121；09:30 → 成功，编排者授权）。之后所有冷启动都在 `autologin.json` 被改名的状态下进行，未再触发登录 |
| 不发写操作 | 全部 case 为 GET/POST 读接口；无 save/record、无 choose/cancel class、无上传 |
| 禁止 `pm clear`/`uninstall` | 未执行；`autologin.real.json` md5 全程 `866e…ab45` 未变 |
| 只用真机 `0586D49041A00540` | 全程 `-s`；`emulator-5556` 未触碰 |
| 脱敏 | 探针产物自带掩码（token/uid/uuid/DeviceId/nonce 已打码）；本报告 token/uid 不写真值，经纬度保留 3 位小数 |
| 不改 `client/` 产品代码 | 未改 |
| 不 commit | 未 commit |

### H.1 设备残留

- `/files/autologin.json.hold`（原名 `autologin.json`，内容未改，md5 `866e…ab45`）——**恢复方式：`mv autologin.json.hold autologin.json`**。
  留在 `.hold` 是有意的：只要它不在原名位置，App 冷启动就不会自动登录，避免下次误触 10121。
- `/files/autologin.real.json` 原样保留。
- `probe.json` 由探针每次跑完自删，设备上无残留。
- `probe-out/` 下 7 个 run 目录仍在设备上，仓库里有副本。

---

## §I 未做 / 限制

- 没有取到 `destinationRun` 的任何响应体（路由不存在，取不到）。
- 没有验证「官方 App 现在能不能定点跑」——需要服务端下发 `policy=2` 才能观察到，本轮扫遍 `runMode 0–9` 都没有。
- `10603` 限流使单轮 case 数被压到 3 次取点以内，后续要测更多参数变体必须**分批 + 间隔 5 分钟**。
- `k3` 与 `k2` 返回的点位内容不同，无法用「同一次请求内对照」的方式证明 `runAreaId` 唯一地不影响内容；
  只能证明**不影响是否成功**（都 200/10000）。若要证明它不影响点集，需要间隔 5 分钟各跑一次并比较分布——本轮未做。
