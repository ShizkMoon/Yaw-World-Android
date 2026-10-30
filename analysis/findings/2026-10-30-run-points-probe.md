# 定点跑取点路由实测（2026-10-30）

**一句话结论：** 无鉴权条件下已完成「路由存在性」定论 —— `POST api/v560/get/destinationRun/points`
与一条**故意编造**的路径在**同一次运行、同一套 header** 下返回逐字段相同的 404，而所有已知存在的
路由（含 `/api/v560/get/1/distance/2000`、`/api/v560/1/get/five/points`）同一次运行全部 401
「头信息不全」；因此**该路由在 `run.gxapp.iydsj.com` 上不存在**（不是鉴权挡住、不是缺 sign），
`docs/25` 说「定点跑唯一取点路由 = destinationRun/points」与线上不符。
带真 sign 的业务层判定（10137 是否消失）**尚未取得**，本报告 §7 已把可一条命令执行的 spec 写好，等会话窗口恢复。

---

## 0. 结论速览

| # | 结论 | 等级 |
| --- | --- | --- |
| 1 | `POST /api/v560/get/destinationRun/points` **线上不存在**：404 与伪造路径的 404 同形，且同一次运行中存在的路由都是 401 | **confirmed**（无鉴权可定，鉴权无关） |
| 2 | 404 与鉴权无关：网关判定路由在 token 校验**之前**（伪造路径/该路径都拿 404，已知路由拿 401） | **confirmed** |
| 3 | `sign` 离线公式复算与 `docs/25` §3.3 两条值**完全一致** | **confirmed**（复算见 §6） |
| 4 | 无鉴权时 `sign` 取真值 / 空串 / 另一条路径的 sign，响应完全相同（401 头信息不全）→ 无鉴权基线无法区分 sign 是否生效 | deemed（对照结果） |
| 5 | `POST /api/v560/1/get/five/points` 路由**存在**（401 而非 404） | confirmed |
| 6 | 定点跑在线上「取不到点」的成因被收窄为两种：**(a)** 客户端依赖一条已下线路由；**(b)** 它其实走别的路由/参数组合，尚未实测到 | **unconfirmed**（需带真 sign 的会话） |
| 7 | 本轮**没有**任何写操作请求发出（无 save/record、无 OBS、无登录） | confirmed（探针 case 清单见 §2） |

---

## 1. 环境与会话状态

| 项 | 值 |
| --- | --- |
| 设备 | `0586D49041A00540`（Xiaomi 25032RP42C，Android 17 / sdk 37 / arm64-v8a） |
| 包名 | `com.campusrun.client.debug` `0.2.0-live-debug` |
| 本轮 APK | sha256 `2cc6237b57bb6e8754c89f9463987a6494a75ee04e1824a91ee9fcf940ee3aa5` |
| 构建 | `cd client && ./build-with-sdk.sh assembleDebug -PSPORTS_WORLD_API_BASE_URL=https://run.gxapp.iydsj.com`（未改任何产品代码） |
| 白盒 | `whiteboxReady=true`（`headerSign` 正常 1420 B，不是 1568 B——见 §5.1） |
| 会话 | **无 session**（`session=none`），token / tokenSign / uid 三个 header 为空 |

### 1.1 为什么这一轮没有会话（以及一次必须记录的流程事故）

为强制「冷启动 + 重新登录」，本轮开头执行了 `pm clear com.campusrun.client.debug`。
**这是错误的操作**：它把 `/files/autologin.json`、`/files/autologin.real.json` 一并删掉
（App 还没重新生成），随后重登被服务端拒：

```text
POST /api/v70100/login
← 200 len=90 {"error":10121,"message":"登录失败，此账号已在其他设备登录，因账号保护机制，
  原状态未退出；请过一小时后登录或原设备退出后再登录","data":null}
```

`autologin.real.json` 的内容已按 logcat/前序报告恢复（48 B，未入库），文件已放回；
但**会话（session_store.xml）已丢失**，只能等单设备登录冷却窗口过去后由编排者派一次登录。

**流程教训（写进后续 runbook）：**
1. 需要「未登录冷启动」时**不要用 `pm clear`**，用 `am force-stop` + 临时改名 prefs / 移走 `autologin.json`
   （本轮第二次 dryRun 就是这么做的，见 §7.1，设备上凭据文件始终在位）。
2. `pm clear` 会连带删掉用户放进去的 `autologin.real.json`（`files/` 是 `ext_data_rw`，不清空也会被整体 remove），
   恢复只能靠仓库外的副本，属于不可逆操作。

---

## 2. 用例清单（发了什么）

全部经 `EndpointProbe` 用**生产拦截器栈**（SecureHeaders `headerSign` + `CryptoBody` 加解密）发出，
base = `https://run.gxapp.iydsj.com/`。两轮：

| run 目录 | 目的 | case |
| --- | --- | --- |
| `20261030-072627` | 首轮（无会话，意外情况下的基线） | user/info、geofence、destrun、dist2000(真 sign)、dist2000(sign="")、five/points |
| `20261030-073104` | **三态对照**（本报告主证据） | user/info、伪造路径、destrun、dist2000(真 sign)、five/points、geofence、zonelist |
| `20261030-073321-dryrun` | `dryRun: true` 验证带鉴权 spec 的请求形状（不联网） | 11 条，见 §7 |

**没有发出**的请求类型：`v70100/login`（只在 07:27 由 App 自动登录触发过一次，之后全部停）、
任何 `save/record`、OBS、选课、改校区。探针 case 列表可逐条核对上表。

---

## 3. 总表

主证据：`20261030-073104`（同一次运行，同一设备、同一 header 栈、间隔 < 1 s）。

| # | 方法 | 路径 | HTTP | body | 判定 |
| --- | --- | --- | --- | --- | --- |
| a1 | GET | `/api/v70390/user/info`（**已知存在**） | **401** | `头信息不全` | 路由存在，鉴权未过 |
| a6 | POST | `/api/v1/getGeoFenceForRun`（已知存在） | **401** | `头信息不全` | 路由存在，鉴权未过 |
| a7 | GET | `/api/v61101/campus/zonelist`（已知存在） | **401** | `头信息不全` | 路由存在，鉴权未过 |
| a4 | POST | `/api/v560/get/1/distance/2000`（已知存在） | **401** | `头信息不全` | 路由存在，鉴权未过 |
| a5 | POST | `/api/v560/1/get/five/points`（已知存在） | **401** | `头信息不全` | 路由存在，鉴权未过 |
| a2 | POST | `/api/v560/get/__no_such_route__/points`（**伪造对照**） | **404** | `No message available` | 路由不存在（对照基线） |
| a3 | POST | `/api/v560/get/destinationRun/points` | **404** | `No message available` | **路由不存在** |

首轮 `20261030-072627` 独立复现同一结果：destrun 404、其余 5 条 401、`dist2000` 带真 sign 与 `sign=""`
两种 body 响应**逐字段相同**（都是 401 头信息不全）。

---

## 4. 三态对照：为什么 404 与鉴权无关

网关的判定顺序可以从同一次运行里读出来：

| 观测 | 形态 |
| --- | --- |
| 不存在的路由（伪造 / destrun） | `404 {"status":404,"error":"Not Found","message":"No message available","path":...}` —— **Spring 默认 404**，没有 `exception` 字段 |
| 存在的路由 + 无/错 token | `401 {"status":401,"exception":"com.iydsj.server.campusapi.exception.ClientParameterException","message":"头信息不全"}` |
| 存在的路由 + 有 token + 业务参数不合法 | `200 {"error":10137,"message":"请求不合法","data":null}`（上一轮 `055551/09` 的实测） |

关键点：**404 先于 token 校验**。destrun 的 404 响应体里没有 `exception`、没有 `ClientParameterException`，
和伪造路径逐字段同形（只有 `path` 与 `timestamp` 不同），说明它**根本没进网关的鉴权/业务链路**，
而是在路由匹配阶段就被 Spring 判定「无此 handler」。

一个反例风险需要排除：会不会「路由存在，但网关对缺 token 的请求先做路由匹配、匹配不到就 404」？
不可能——同一次运行里 a1/a4/a5/a6/a7 五条**确实存在**的路由在**同样缺 token**的情况下全部拿 401 而不是 404。
对照成立。

### 4.1 与 06:55 那一轮（有真实会话）的对照

`analysis/api/probe-out/20261030-055551/` 是 06:55 带真实会话的 run，其中：

- `09-p10-five-points.http.txt`：`/api/v560/get/1/distance/2000` → **200 / 10137**（穿过网关，业务层拒）
- 同 run 内 `/api/v560/{roomId}/get/five/points` 在更早一轮（`2026-10-30-endpoint-probe.md` §3）是 **401**

也就是说：**有 token 时**，`distance` 路由会进入业务层（200/10137），而 destrun 在 03:51 那轮
（有更好的 token 缓存、但 header 不全）仍然是 404。两轮不同会话状态、同一结果，
进一步坐实「destrun 不是鉴权问题」。

---

## 5. 每条详情（请求 / 响应）

### 5.1 a3 `POST /api/v560/get/destinationRun/points` → 404

请求（脱敏后原文，`analysis/api/probe-out/20261030-073104/03-a3-destrun-sign.http.txt`）：

```text
POST https://run.gxapp.iydsj.com/api/v560/get/destinationRun/points
body: {"longitude":0,"latitude":0,"selectedUnid":0,"uuid":"0000***0a1 (len=36)",
       "runec":"","runAreaId":-1,"sign":"959eb81bf04b7cf124f1a7c58ff5e7c0"}
headers: Accept, Content-Type, appVersion: 7.3.93, osType: 0, osVersion: 17,
         cpuModel: arm64-v8a, DeviceId: f186***94b (len=32), headerSign: <len=1420>,
         nonce: d3cd***e79 (len=36), timeStamp: 1793316665262,
         token: <empty>, tokenSign: <empty>, uid: <empty>
```

响应：

```json
{"timestamp":1793316664538,"status":404,"error":"Not Found",
 "message":"No message available","path":"/api/v560/get/destinationRun/points"}
```

`bodyLen=138`，`content-type=application/json;charset=UTF-8`，`elapsedMs=156`。

### 5.2 a2 `POST /api/v560/get/__no_such_route__/points` → 404（对照）

```json
{"timestamp":1793316664472,"status":404,"error":"Not Found",
 "message":"No message available","path":"/api/v560/get/__no_such_route__/points"}
```

`bodyLen=141`（多出的 3 B 正是路径长度差）。与 a3 逐字段同形。

### 5.3 a4 `POST /api/v560/get/1/distance/2000`（真 sign）→ 401

body 的 `sign` = `45732c140c185c94e096316a297a6065`（离线算，见 §6），`runAreaId=-1`。

```json
{"timestamp":1793316664693,"status":401,"error":"Unauthorized",
 "exception":"com.iydsj.server.campusapi.exception.ClientParameterException",
 "message":"头信息不全","path":"/api/v560/get/1/distance/2000"}
```

首轮 `20261030-072627` 里同路径有两发：`sign` 真值 vs `sign=""`，响应**逐字节相同**
（`bodyLen=196`，message `头信息不全`）。→ **无会话时 sign 是否有效对响应无影响**，无法作为「sign 是关键变量」的证据。

### 5.4 a5 `POST /api/v560/1/get/five/points` → 401（路由存在）

```json
{"timestamp":1793316664757,"status":401,"error":"Unauthorized",
 "exception":"com.iydsj.server.campusapi.exception.ClientParameterException",
 "message":"头信息不全","path":"/api/v560/1/get/five/points"}
```

即：上一轮记的「`{roomId}/get/five/points` 401」**不是 404**，路由存在；`roomId` 位置填字面量 `1` 也能匹配到路由
（Spring 路径变量不影响匹配）。这条路由在客户端是死代码（`CommonApiManager$getDueRunFivePoint$1` 无实例化点），
但**服务端部署着**。

### 5.5 a1 / a6 / a7 已知存在路由 → 401

`user/info`、`getGeoFenceForRun`（body `{"geoFenceUpdateTime":0}`）、`campus/zonelist?unid=18402`
三条均为 401 `头信息不全`，构成「路由存在」的对照组。

### 5.6 首轮 `20261030-072627` 之外的余额

首轮 6 条全部为无鉴权结果（`session=none`），除 destrun 404 外全部 401。原始文件在
`analysis/api/probe-out/20261030-072627/`。

---

## 6. `sign` 离线复算校验

公式（`docs/25` §3）：`sign = MD5_lower_hex( ("https://run.gxapp.iydsj.com"+path).replace("https","http") + salt5 )`，
`salt5 = "2slhe02lsfiwowlcixisla_sls-_slaor"`（33 字符）。

本轮用 Python 独立复算（不读 `docs/25` 的值）：

```text
path = /api/v560/get/1/distance/2000
base = http://run.gxapp.iydsj.com/api/v560/get/1/distance/2000
sign = 45732c140c185c94e096316a297a6065

path = /api/v560/get/destinationRun/points
base = http://run.gxapp.iydsj.com/api/v560/get/destinationRun/points
sign = 959eb81bf04b7cf124f1a7c58ff5e7c0
```

| path | 本轮复算 | `docs/25` §3.3 | 一致 |
| --- | --- | --- | --- |
| `/api/v560/get/1/distance/2000` | `45732c140c185c94e096316a297a6065` | `45732c140c185c94e096316a297a6065` | ✅ |
| `/api/v560/get/destinationRun/points` | `959eb81bf04b7cf124f1a7c58ff5e7c0` | `959eb81bf04b7cf124f1a7c58ff5e7c0` | ✅ |

**`docs/25` §3.3 无误，无需修正。** 顺带为两个新路径补算（供 §7 spec 用）：

| path | sign |
| --- | --- |
| `/api/v560/18402/get/five/points` | `625df4dbc2d53af07bac3c917069de78` |
| `/api/v560/1/get/five/points` | `6f97c87d358140802353c428b675d771` |

---

## 7. 带鉴权 spec（已写好，会话恢复后一条命令执行）

文件：`analysis/api/probe-specs/2026-10-30-run-points-authed.json`（11 条 case，`dryRun: false`）。
已用 `dryRun: true` 在同设备上验证过**全部 11 条请求形状**（不联网）：产物
`analysis/api/probe-out/20261030-073321-dryrun/`（坐标入库时已按 3 位小数脱敏，`sign`/`uuid`/`selectedUnid` 未改）。

执行方式：

```sh
cd /home/shizuku/Repo/sports-world-campus-analysis
adb -s 0586D49041A00540 push analysis/api/probe-specs/2026-10-30-run-points-authed.json \
  /sdcard/Android/data/com.campusrun.client.debug/files/probe.json
adb -s 0586D49041A00540 shell am force-stop com.campusrun.client.debug
adb -s 0586D49041A00540 shell am start -n com.campusrun.client.debug/com.campusrun.client.MainActivity
# 等 30 s，取 files/probe-out/<新时间戳>/
```

（前提：会话已恢复，即 `00-environment` 里 `session=uid=...` 不是 `none`。登录由编排者单独派，本 spec 不触发登录。）

### 7.1 数据准备（都来自只读接口，不用操作者实时定位）

| 字段 | 值 | 来源 |
| --- | --- | --- |
| `longitude` / `latitude` | `113.415164` / `22.475403`（GCJ-02） | `getGeoFenceForRun` 返回的 `geoFences[0].points[].glon/glat` 37 个顶点的**算术均值**；已用射线法验证**落在多边形内部** |
| `selectedUnid` | `18402` | `v70390/user/info` 的 `unid`（该账号唯一校区） |
| `uuid` | 每 case 一条合法 36 位 UUID | 本地生成 |
| `runec` | `""` | 静态结论：map 起跑链路恒空 |
| `runAreaId` | `-1`（k1/k2/k4/k5）、`0`（k3） | 静态：`-1` 或 `RunAreaModels.id`，从不写 `0`；`0` 保留为「上一轮发过的可疑值」对照 |
| `sign` | 按各自 path 离线算 | §6 |

不取用操作者实时定位的理由：围栏顶点的均值必然在校园内，且与设备当前位置无关。

### 7.2 case 清单与要回答的问题

| id | 请求 | 判定什么 |
| --- | --- | --- |
| g0 | `GET v70390/user/info` | 会话有效性门槛（非 200/10000 则本轮 spec 作废） |
| g1 | `GET v61101/campus/zonelist?unid=18402` | 拿校区列表（同时确认 unid 口径） |
| g2 | `POST v70103/runModePolicy` body `{}` | **`runAreaId` 的真正来源**；若返回 `runAreas[]`，用其 `id` 再补一发（见 §8 遗留） |
| g3 | `POST v1/getGeoFenceForRun` | 复核围栏（点数、`id`） |
| **k1** | `POST v560/get/destinationRun/points`，真 sign，`runAreaId=-1` | **主线**：有会话时它是否仍是 404（若变 404→200/10000，则 §0 结论 #1 需降级为「鉴权前不可见」） |
| **k2** | `POST v560/get/1/distance/2000`，真 sign，`runAreaId=-1` | 10137 是否消失 → 证明 `sign` 是关键变量 |
| k3 | 同上，`runAreaId=0` | 对照组：`runAreaId=0` 是否单独触发 10137 |
| **k4** | 同上，`sign=""` | 对照：10137 必须复现（否则说明 sign 不参与校验） |
| k5 | 同上路径，但 `sign` 用 **destrun 的** sign | 对照：sign 是否绑定到 path |
| k6 | `POST v560/18402/get/five/points`，真 sign | 房间赛路由在带会话时的业务判定 |
| k7 | `POST v560/1/get/five/points`，真 sign | 同上（`roomId` 字面量 1） |

所有 case 都不含写操作。

---

## 8. 结论与 docs/25 修订建议

### 8.1 定点跑线上实际走哪条路由

- **`api/v560/get/destinationRun/points` 在 `run.gxapp.iydsj.com` 上不存在**（confirmed，鉴权无关）。
  客户端 `RunEndStartViewModel` → `CommonApiManager$requestFivePoint$1` 的 `type == 3` 分支指向它，
  线上必然落到 `RunEndStartViewModel.onError` → 搜「获取终点失败」。
- **不存在「换 distance 路由就成」的证据**：代码里没回退分支，本轮也没测出一条「定点跑取得点」的成功路径。
- 因此「定点跑在线上到底走哪条」的**当前最强答案**是：
  **客户端声明的那条线上没有**；剩下两种可能（a 服务端另有部署 / b 实际走 `distance` 路由但需要别的参数）
  只能靠 §7 的 authed spec 判定，**现在还不能写成哪一条**。

### 8.2 对 `docs/25` 的修订建议（本报告不改 doc）

| 位置 | 现行 | 建议改为 |
| --- | --- | --- |
| §0 结论 #2 | 「定点跑取点**不走** `distance` 路由，走 `POST api/v560/get/destinationRun/points`（`type = 3`）｜confirmed」 | 拆两句：**客户端代码如此**（confirmed，静态）；**该路由线上返回 404**（confirmed，本报告 §4）→ 定点跑线上取点路径 **unconfirmed** |
| §2.1 表 | `destinationRun/points` 等级「confirmed（路由）/ unconfirmed（线上是否 404）」 | `confirmed（客户端调用）/ **absent（线上 404）**`，附本报告证据 |
| §9 表 #4 | 「该路由只被定点跑的 type==3 用到，且上一轮实测 404；线上可达性 unconfirmed」 | 升级为 **absent**（本轮同运行对照已定），不再是 unconfirmed |
| §10 未确认项 #2 | 「`destinationRun/points` 线上是否 404」 | **已关闭**：是 404，且与鉴权无关 |

`analysis/api/endpoint-catalog.json` 的 `run.destination_run_points` 建议从 `unconfirmed` 改为 `absent`
（依据本报告 §4；catalog 由他人维护，本轮未改）。

### 8.3 还缺什么才能把「可选路由」写死

1. **会话**（token/tokenSign/uid/DeviceId 必须来自真实会话）——本轮唯一缺口。
2. **`runAreaId` 的真实值**：`v70103/runModePolicy` 的 `runAreas[]` → `RunAreaModels.id`（§7.2 的 g2）。
3. **定点跑是否要求 `selectedUnid` 与 token 账号绑定**（上一轮 10137 的可疑项之一）。
4. 若 k1 仍是 404、k2 变成 200/10000：则「定点跑在线上没有专用取点接口」可以写成结论，
   并需要人工确认官方 App 在当前版本是否还能发起点定跑（这是产品层面的事实，不是静态能答的）。

---

## 9. 未做 / 限制

- **没有**取到任何业务层响应的 `data` 结构（`PointAndPrize` 的字段名/数组长度）——被 401 挡住；不编造。
- **没有**发登录、没有发任何写操作。
- `v70103/runModePolicy` 的 body 只有静态线索（`$runMode` + `$jsonObject` 原样），`{}` 是否被接受未知；
  g2 即为试探，失败不影响 k1–k7。
- 首轮 `20261030-072627` 的 `headerSign` 是 1420 B，而 06:55 那轮是 1568 B：白盒信封长度**随 install 变**
  （本轮 `pm clear` 后 `device_identity.xml` 重建，`DeviceId` 由 `1470***ac0` 变为 `f186***94b`）。
  这本身是「`headerSign` 与 install 绑定」的一个旁证，但**不在本任务范围**，只记录不推断。
- 设备上 `files/` 现有 `autologin.json` 与 `autologin.real.json`（均 48 B，已恢复）；`probe.json` 每次运行后由探针自删。
