# 极简第三方客户端 · 只读端点手册（P0）

日期：2026-10-30。目标：让一个只有「校园跑」和「老师绑定」两个功能的第三方客户端，
照着本文就能把请求写对。**本文严格区分「静态已确认」与「实测未确认」，不混用。**

- 静态来源：`analysis/jadx-business/sources/`（业务 dex 反编译），行号均指该目录下的文件。
- 实测来源（第一轮，未登录）：`analysis/findings/2026-10-30-endpoint-probe.md`，设备 `0586D49041A00540`。
- 实测来源（第二轮，**真实账号**）：`analysis/findings/2026-10-30-live-probe.md`，
  证据原文 `analysis/api/probe-out/**/*.http.txt`，机器可读 `analysis/api/live-probe-results.json`。
- 实测来源（第三轮，**带真 token + 真 `sign` 的跑步链**）：`analysis/findings/2026-10-30-run-points-probe-authed.md`，
  证据原文 `analysis/api/probe-out/20261030-093041/`、`…-093534/`、`…-094106/`、`…-094135/`。
  这一轮改了三条结论：`destinationRun/points` 带鉴权仍 404、`{roomId}/get/five/points` 业务拒绝、
  `distance/{d}` 真 `sign` 下 200/10000。
- 结构化条目：`analysis/api/endpoint-catalog.json`（89 条；`confidence` 一律是**服务端轴**，
  与本文同一套定义，见下方统计与 `confidence_axis` 字段）。

证据等级（catalog 与 `docs/24` 使用完全相同的六个取值）：

| 等级 | 含义 |
| --- | --- |
| **confirmed** | 有真实请求/响应证据（catalog 该条必有 `evidence.live_probe`）：HTTP 200 + `error=10000` |
| **business-error** | 路由与鉴权都通，业务码拒绝（如 10137 请求不合法） |
| **routed** | 路由存在（401 回显 path）但未鉴权验证 |
| **absent** | 路由不存在（404，与伪造路径逐字节同构） |
| **static** | 只有反编译 / 字符串池 / AOT 证据，从未发过真实请求 |
| **unconfirmed** | 未鉴权成功、也没有成功样本：或从未探测过路由，或**刻意未测**（写操作 / 跨域），不能据此上生产 |

**catalog 89 条统计（2026-10-30 带鉴权实测之后；`destinationRun/points` → `absent`、`{roomId}/get/five/points` → `business-error`）**：

| 等级 | 条数 |
| --- | --- |
| `confirmed` | **10** |
| `static` | **72** |
| `routed` | **3** |
| `unconfirmed` | **0** |
| `absent` | **2** |
| `business-error` | **2** |
| 合计 | 89 |

---

## 0. 结论速览

### 0.1 本轮状态

> **2026-10-30 更新**：会话恢复（真实本人账号冷启动自动登录成功，`whiteboxReady=true`），
> `EndpointProbe` 用生产拦截器栈（易盾 `headerSign` + `CryptoBody` 白盒加解密）打了 16 个 case。
> 下面这张表已被下面「实测结果」表取代；旧数字保留在本文是一段历史，**不要再引用旧数字**。

| 项 | 旧值（第一轮，仅作历史） | 2026-10-30 实测后 |
| --- | --- | --- |
| P0 端点总数 | 12 | 12（另新增 2 条确认可用的非 P0 端点） |
| 契约 confirmed（有真实成功响应） | 0 | **10** |
| 路由 confirmed（401 而非 404，证明 handler 存在） | 10 | 12（其中 10 条已升级为 confirmed） |
| 路由不存在（404，与伪造路径同构） | 2 | **2**（`campusZoneList`、`destinationRun/points`） |
| 响应体字段名有真实依据 | 0 | **10 条端点的完整字段集**（含类型与单位） |

**实测结果（真实账号，2026-10-30）**——证据原文在 `analysis/api/probe-out/`，
完整分析在 `analysis/findings/2026-10-30-live-probe.md`：

| 端点 | HTTP | 业务码 | 证据小节 | 证据文件 |
| --- | --- | --- | --- | --- |
| `GET /api/v76/user/homePageBaseUserInfo?uid=` | 200 | 10000 成功 | findings §1 | `20261030-055551/01-p1-home-base-user.http.txt` |
| `GET /api/v70390/user/info` | 200 | 10000 成功 | findings §2 | `20261030-055551/02-p2-user-info.http.txt` |
| `GET /api/v69/student/get/class` | 200 | 10000 成功 | findings §3 | `20261030-055551/03-p3-student-class.http.txt` |
| `POST /api/v70230/runnings/records` | 200 | 10000 成功 | findings §4 | `20261030-055551/04-p4-run-records.http.txt` |
| `POST /api/v70320/runnings/get_one_record` | 200 | 10000 成功 | findings §5 | `20261030-055732/01-p5-one-record-rrid1.http.txt` |
| `POST /api/v55/runnings/recordssummary/semester` | 200 | 10000 成功 | findings §6 | `20261030-055551/05-p6-record-summary.http.txt`、`20261030-060008/01-p6b-record-summary-sid9617.http.txt` |
| `POST /api/v41/running/getPersonalSemesterInfo` | 200 | 10000 成功 | findings §7 | `20261030-055551/06-p7-personal-semester-sid0.http.txt`、`20261030-055732/03-p7b-personal-semester-empty.http.txt`、`20261030-060008/02-p7c-personal-semester-sid9617.http.txt` |
| `GET /api/v61101/campus/zonelist?unid=` | 200 | 10000 成功 | findings §8 | `20261030-055551/07-p8-campus-zonelist.http.txt` |
| `POST /api/v1/getGeoFenceForRun` | 200 | 10000 成功 | findings §9 | `20261030-055551/08-p9-geofence-run.http.txt` |
| `POST /api/v77/home/page` | 200 | 10000 成功 | findings §12 | `20261030-055827/01-p12-home-page.http.txt` |

另有两条**不是 confirmed**：

| 端点 | HTTP | 业务码 | 判定 | 证据小节 |
| --- | --- | --- | --- | --- |
| `POST /api/v560/get/{key}/distance/{distance}` | 200 | **10137 请求不合法**；真 `sign` → **10000 成功** | `business-error`（路由+鉴权都通；10137 的唯一变量是 `sign`，已实测取到 5 个点） | findings §10 + `…-run-points-probe-authed.md` §B.2 |
| `GET /api/v70300/message/allUnreadNum` | — | — | **未测**（生产路径在 discovery 域，探针只能打 run 域） | findings §11 |

四类没测的东西，原因写死在这里，避免下次重复怀疑：

1. **跨域**：`EndpointProbe` 的 base URL 固定为 run 域，`message/allUnreadNum` 的 discovery 路径测不了。
   run 域上同路径返回 `200/10000/data:1` 只能证明「run 侧有镜像路由」，**不算 discovery 的确认**。
2. ~~**业务拒绝**：`v560/get/{key}/distance/{distance}` 拿到 10137，缺的是跑步会话里的
   `runAreaId`/`runec`/`sign`，离线拿不到。~~ **已解**：`sign` 离线可算，带真 `sign` 实测 **200/10000 返回 5 个点**，
   10137 的唯一变量就是 `sign`（`runAreaId`/`uuid` 已排除）。见 `analysis/findings/2026-10-30-run-points-probe-authed.md` §B.2/§C.1。
3. **写操作**：`choose/class`、`cancel/class`、`calendar/add`、`university/campusid` 四条一律跳过，
   没有发过一个会改真实账号状态的请求。
4. ~~**未在必测清单**：`destinationRun/points`、`{roomId}/get/five/points`、`teacher/get/student` 本轮没重测。~~
   前两条已在 2026-10-30 09:30 的带鉴权一轮补齐：`destinationRun/points` 仍 **404**（`absent`）、
   `{roomId}/get/five/points` **200 + 10601/-10000**（`business-error`）。`teacher/get/student` 仍未探测。

> 旧阻塞（历史记录）：上一轮设备上的 debug 包会话 token 已被服务端判定失效
> （`token有误或缓存中token不存在`），自动重登在 GeeTest 环节被拦下。本轮已通过
> 恢复真实凭据冷启动解决，见 findings §卡点 5。

### 0.2 P0 端点一览

| # | 端点 | 方法 | 路由 | 契约 | 实测 2026-10-30 | 说明 |
| --- | --- | --- | --- | --- | --- | --- |
| 1 | `api/v76/user/homePageBaseUserInfo` | GET | ✅ 401 | ✗ | ✅ **200/10000**，9 字段 | `uid` 在 query（整数形字符串） |
| 2 | `api/v55/runnings/recordssummary/semester` | POST | ✅ 401 | ✗ | ✅ **200/10000**，5 字段 | body `{sid}`；**`sid=0` 返回全零**，要传当前 sid |
| 3 | `api/v55/university/campusid` | **POST** | ✅ 401 | ✗ | — 未测（写操作） | **任务书写 GET，dex 是 POST** |
| 4 | `api/v69/student/get/class` | GET | ✅ 401 | ✗ | ✅ **200/10000**，36 个老师 | 无参数；是全校目录，不是本人班级 |
| 5 | `api/v67/student/choose/class` | POST | ✅ 401 | ✗ | — 未测（写操作） | **写操作；body 字段名无依据** |
| 6 | `api/v43/student/cancel/class` | POST | ✅ 401 | ✗ | — 未测（写操作） | **写操作；无 body** |
| 7 | `api/v70230/runnings/records` | POST | ✅ 401 | ✗ | ✅ **200/10000**，9 条 × 19 字段 | body 四字段 confirmed |
| 8 | `api/v70320/runnings/get_one_record` | POST | ✅ 401 | ✗ | ✅ **200/10000**，53 字段 | body 只要 `{rrid}` 就够 |
| 9 | `api/v560/running/campusZoneList` | POST | ❌ **404** | ✗ | ❌ **404**（定论路由不存在） | `absent`；与伪造路径逐字段同构，替代是 `GET v61101/campus/zonelist`。见 §2.1 |
| 10 | `api/v560/get/destinationRun/points` | POST | ❌ **404** | ✗ | ❌ **404（带鉴权复现）** | `absent`；8 变体全 404，同轮其它 case 全 200。见 §2.2 |
| 11 | `api/v560/get/{key}/distance/{distance}` | POST | ✅ 401 | ✗ | ⚠️ **200 / 10137**；真 `sign` → **200/10000** | `business-error`；10137 唯一变量是 `sign` |
| 12 | `api/v560/{roomId}/get/five/points` | POST | ✅ 401 | ✗ | ⚠️ **200 / 10601、-10000** | `business-error`；要真实房间 id；**App 里是死代码** |

另有**三条**不在原 P0 清单里、但本轮确认可用的：`GET api/v70390/user/info`（52 字段）、
`POST api/v41/running/getPersonalSemesterInfo`（body 被服务端忽略），以及
`POST api/v77/home/page`（首页聚合，body 必须显式给 `{}`）。

> 「路由 confirmed」= 服务端返回 **401**（`ClientParameterException`）并且响应体里回显了该路径，
> 说明 Spring 路由表里有这个 handler，只是 token 没过。
> **404**（`No message available`）与故意伪造的 `/api/v99999/does/not/exist` 响应**逐字节同构**，
> 说明该路径在网关里根本不存在。

### 0.3 任务书与 dex 冲突的地方（以 dex 为准）

| 任务书 | dex 实际 | 结论 |
| --- | --- | --- |
| `GET api/v55/university/campusid?uid=` | `@POST("api/v55/university/campusid")` + `@Body`（`CommonServer.java:273`） | **POST，JSON body**，没有 `uid` 查询参数 |
| 「api/v740 等」 | 全仓库 0 命中 | 该段不存在 |

### 0.4 为什么响应体字段名一个都确认不了（**已被本轮实测推翻，仅作历史**）

> 2026-10-30 之后：本节的前提不再成立。`entity` 包已从第二个 dex 恢复（`docs/23`），
> 更重要的是本轮拿到了 **10 条端点的真实成功响应**，字段名有服务端真值可对拍
> （见 §0.1 的实测结果表与 §9.0 的差集）。本节保留是为了说明**旧文档为什么不能信**。

`com.zjwh.android_wh_physicalfitness.entity.*` 整个包**没有被提取出来**
（`analysis/jadx-business/sources/.../android_wh_physicalfitness/entity/` 不存在），
`BaseUserInfoEntity` / `RunHistoryBean` / `RunHistoryDetailBean` / `UserInfo` /
`TeaClassResModel` / `PointAndPrize` / `SingleSemesterRunInfo` 这些类在反编译树里**都不存在**。

所以本文里出现的所有响应字段名，只有两个来源，且都不是服务端真值：

1. **Flutter mock**（`analysis/api/endpoint-catalog.json` 的 `models.*`）——客户端自己编的兜底数据；
2. **客户端解析代码里的 key 字符串**——作者按记忆写的，可能对也可能错。

这直接决定了：**没有一次真实成功响应，就不能写 parser。**

### 0.5 顺带发现的三个「静态坏味道」

| 端点 | 现象 | 证据 |
| --- | --- | --- |
| `v560/{roomId}/get/five/points` | **死代码**：`CommonApiManager$getDueRunFivePoint$1` 从未被实例化 | 全树只有它自己的 `create()`；顺序跑传 `type=2`，`type==2` 分支走的是 `get/{key}/distance/{distance}`（`CommonApiManager$requestFivePoint$1.java:113`） |
| `v560/get/destinationRun/points` | **客户端真的会走到**：定点跑 `RunEndStartViewModel.java:53` 传 `type=3`，`type ∉ {1,2}` 落到 `getFileEndPoint`，**没有回退**；该路由线上 404（`absent`） | `CommonApiManager$requestFivePoint$1.java:99-110`；带鉴权复现见 `analysis/findings/2026-10-30-run-points-probe-authed.md` §B.2 |
| `v560/running/campusZoneList` | **不可达 + 路由 404**：`CommonApiManager.OooOooo`（`CommonApiManager.java:176`）在 manager 之外零调用点 | 见 §2.1 |

---

## 1. 通用约定（所有 P0 共用）

### 1.1 主机

```text
run        https://run.gxapp.iydsj.com       ← 本手册全部 P0 都在这里
discovery  https://discovery.gxapp.iydsj.com ← 仅 message/* 这类端点
datapoint  https://datapoint.gxapp.iydsj.com ← 埋点 pv，与客户端功能无关
```

来源：`net/CommonServerManager.java:63`（run）、`:75`（discovery）。

Retrofit 相对路径没有前导 `/`，最终 URL = `https://run.gxapp.iydsj.com/` + `api/...`。
`v560/get/{key}/distance/{distance}` 带前导 `/`，解析成 host 根路径，结果相同。

### 1.2 响应信封（`BasicBean`）

```json
{ "error": 10000, "message": "成功", "data": … }
```

- 成功码 **10000**；`ApiEnvelope.kt:31` 同时接受 `0` 和 `10000`。
- 容错键：`error/status/code/resultCode` + `message/msg/desc` + `data`。
- 受保护路径上响应体是**密文**，先过易盾 `decryptStringFromServer`，失败才回退原文
  （`docs/14-login-contract.md` §0）。

### 1.3 请求头（受保护接口必带）

权威实现：`core/HttpUtil.java:66-125`（`getHeaderMap`）+ `net/OooO0OO.java:60-97`。完整集合：

```text
Accept: application/json
Content-Type: application/json
appVersion      versionName
DeviceId        CacheDataUtils.getDeviceId()
osVersion       Build 版本
deviceName      机型
osType          "0"
IMEI            ""            ← 常量空串
logicPixel      逻辑分辨率
physicPixel     物理分辨率
androidId       ""            ← 常量空串
blMac           ""            ← 常量空串
wifiMac         ""            ← 常量空串
cpuModel        处理器
isRoot          "0"/"1"
appUpdateTime   安装包更新时间
appInstallTime  首次安装时间
nonce           36 字符 UUID
timeStamp       System.currentTimeMillis()
CustomDeviceId  ""            ← 见下
uid             用户 id，未登录为 -1
token           会话 token
tokenSign       md5(...)，见下
```

三个反直觉点：

1. **`IMEI` / `androidId` / `blMac` / `wifiMac` / `CustomDeviceId` 在 `getHeaderMap` 里是硬编码空串**，
   真正填值的只有另一条路径（`NativeNetworkCommonHeaders.java:94-127`）。两条路径并存，
   说明服务端对这几个字段不敏感——这也是本轮「换 DeviceId 仍然 401」的原因。
2. **`tokenSign`**：`core/HttpUtil.java:90-104` 组 map（只有 `timeStamp`、`token`、`uid` 三项），
   交给 `core/o00O00O.java:109-118`：`OooO0oO(map)` → `OooO0oo(map, SportJniUtils.getSecretKey(5))`
   → `OooO0O0(sortedKvString, salt)` → md5 小写 hex。
   当 `token` 为空或 `uid < 0` 时直接置 `""`（`core/HttpUtil.java:90-91`）。
3. **`headerSign`**：由 `net/CommonEncryptionInterceptor.java:418` 单独 `addHeader`，
   值 = `encryptStringToServer(new JSONObject(headerMap).toString())`，即易盾白盒对**整个 header map** 加密。
   这就是 curl 无法复现鉴权的根本原因——没有白盒 SDK 就生成不了这个头。

### 1.4 请求体

- 所有 POST body 线上是**易盾密文**（`CryptoBodyInterceptor`）。
- 明文例外仅限 `CommonServerManager.NORMAL_URL`（`net/CommonServerManager.java:31-52`），
  **P0 一条都不在里面**。

### 1.5 curl 能做的只有路由探测

```bash
# 路由存在 -> 401，响应体 exception=ClientParameterException，path 回显
curl -s -o /dev/null -w '%{http_code}\n' \
  -X POST 'https://run.gxapp.iydsj.com/api/v560/get/1/distance/2' \
  -H 'Content-Type: application/json' -d '{}'          # => 401

# 路由不存在 -> 404，message="No message available"
curl -s -o /dev/null -w '%{http_code}\n' \
  -X POST 'https://run.gxapp.iydsj.com/api/v560/running/campusZoneList' \
  -H 'Content-Type: application/json' -d '{}'          # => 404
```

判定规则（本轮实测验证）：**`401 + path 回显` = 路由存在；`404 + "No message available"` = 路由不存在。**

### 1.6 怎么重新采真实数据

探针（`EndpointProbe.kt`）随阶段 3 的客户端薄壳化删除：它自己重建了一套拦截器栈，与本仓 core 已经分叉。现在的重采法是 core 的行加 runner 的 dump（`docs/30`），或直接调 `campus_api_call` 并看 `.http.txt` 的 `-- note --` 段。下面这段 adb 流程只在旧版 debug 包上成立，留作历史。

```bash
adb push probe.json /sdcard/Android/data/com.campusrun.client.debug/files/probe.json
adb shell am force-stop com.campusrun.client.debug
adb shell am start -n com.campusrun.client.debug/com.campusrun.client.MainActivity
adb shell ls /sdcard/Android/data/com.campusrun.client.debug/files/probe-out/
```

`probe.json`：

```json
{
  "dryRun": false,
  "cases": [
    {"id": "home", "method": "GET", "path": "api/v76/user/homePageBaseUserInfo",
     "query": {"uid": "<uid>"}},
    {"id": "records", "method": "POST", "path": "api/v70230/runnings/records",
     "body": {"pageNum": 1, "pageSize": 20, "sid": 0, "type": 1}}
  ]
}
```

单条 case 可带 `"overrides": {"tokenSalt": "native"}`，探针跑该 case 前写入 `overrides.json`、
跑完恢复。产物落在 `probe-out/<时间戳>/<序号>-<id>.http.txt`，token/uid/DeviceId/nonce/uuid
等已打码、字段名保留；`probe.json` 跑完自动删除，避免每次启动都重放。

---

## 2. 跑步区与定点跑（P0-9 ~ P0-12）

### 2.1 `POST /api/v560/running/campusZoneList` —— 路由不存在 + 死代码

| 项 | 值 |
| --- | --- |
| 方法 | POST（dex）；GET 也试过 |
| URL | `https://run.gxapp.iydsj.com/api/v560/running/campusZoneList` |
| 请求体 | `RequestBody` 透传，**字段名在 dex 里不可见**（`CommonApiManager$getCampusZoneList$1` 只持有 `String body`） |
| 静态响应模型 | `BasicBean<List<NearBySchoolBean>>`（`CommonServer.java:269-270`） |
| 实测 | POST **404**、GET **404**；2026-10-30 客户端 live 验收构建同轮仍 **404**，响应体与路径回显同形 → **已定论：路由不存在** |
| 结论 | 路由不存在；且客户端里也没有任何调用点。**替代入口 `GET api/v61101/campus/zonelist?unid=` 已 confirmed**（§2.5，但只有校区名与 id、没有多边形） |

实测原文：

```json
{"timestamp":1793303493830,"status":404,"error":"Not Found","message":"No message available","path":"/api/v560/running/campusZoneList"}
```

**「它属于哪个 host / 哪条通道」的判定依据**（按证据强度排序）：

1. **不是整个 v560 没部署**。同命名空间另外两条 `/api/v560/...` 返回 401（handler 存在），
   而这两条返回 404。所以是**具体路径**没发布，不是版本段整体缺席。
2. **不是 host 写错**。401 响应里的 `path` 字段与请求路径逐字符一致，说明请求确实到达了
   服务端并进了鉴权过滤器；404 则来自路由层，`error/message` 与伪造路径完全同构。
   同一时刻、同一 header 集，只有路径不同 → 差异只能来自路由表。
3. **不是走 discovery/datapoint 通道**。`CommonApiManager$getCampusZoneList$1` 调用的是
   `CommonServerManager.INSTANCE.getCommonServer()`，即 run host，没有第二条通道。
4. **Flutter 侧没有替代实现**。业务 dex 里 `getCampusZoneList` 的 manager 方法
   （`CommonApiManager.java:176`）在 manager 之外零调用点；entity 包里 `NearBySchoolBean`
   也不存在。也就是说这条接口在本版本里**既没有后端路由、也没有前端调用**，是一段遗留代码。

本轮实际请求过的 host 与状态码（完整表见 findings 文档）：

| Host | 路径 | 方法 | 状态 |
| --- | --- | --- | --- |
| run.gxapp.iydsj.com | `/api/v560/running/campusZoneList` | POST | 404 |
| run.gxapp.iydsj.com | `/api/v560/running/campusZoneList` | GET | 404 |
| run.gxapp.iydsj.com | `/api/v560/get/destinationRun/points` | POST | 404 |
| run.gxapp.iydsj.com | `/api/v560/get/1/distance/2` | POST | 401 |
| run.gxapp.iydsj.com | `/api/v560/1/get/five/points` | POST | 401 |
| run.gxapp.iydsj.com | `/api/v61101/campus/zonelist?unid=1` | GET | 401 |
| run.gxapp.iydsj.com | `/api/v1/getGeoFenceForRun` | POST | 401 |
| run.gxapp.iydsj.com | `/api/v99999/does/not/exist`（对照） | POST | 404 |
| discovery.gxapp.iydsj.com | `/api/v70300/message/allUnreadNum` | GET | 未测 |

**替代入口（均已实测）**：校区列表用 `GET api/v61101/campus/zonelist?unid=`（**200/10000，4 条**，见 §2.5——
但只有 `name/unid/allowChange`，**没有多边形**）；跑区多边形用 `POST api/v1/getGeoFenceForRun`
（**200/10000，`geoFences[].points[]` 37 点**，见 §2.6）。`campusZoneList` 的用途被这两条完全覆盖，
它自己仍是 `absent`。

### 2.2 `POST /api/v560/get/destinationRun/points` —— 路由不存在（`absent`，定点跑必失败）

| 项 | 值 |
| --- | --- |
| URL | `https://run.gxapp.iydsj.com/api/v560/get/destinationRun/points` |
| 请求体 | 与 §2.3 完全相同（同一个 `requestFivePoint$1` 代码组装） |
| 静态响应模型 | `BasicBean<PointAndPrize>`（`CommonServer.java:350-351`） |
| 实测 | POST **404**：第一轮（无会话）8 个路径变体全 404、同轮对照路由 401、伪造路径 404 逐字段同形；2026-10-30 09:30 **带真 token + 真 `sign` 复现同一 404**，而同轮 g0/g1/g2/g3/k2/k3 全 200 |
| 结论 | 路由不存在（不是鉴权、不是缺 `sign`、不是写法）；定点跑 `RunEndStartViewModel.java:53` 确实传 `type=3` 且**无回退** → 定点跑在本服务端必然失败。另外服务端当前也不下发 `policy=2`（`runMode 0–9` 全扫只回 `{0,1}`） |

body 全字段（`CommonApiManager$requestFivePoint$1.java:77-84`，顺序即代码顺序）：

```json
{
  "longitude": 0.0,
  "latitude": 0.0,
  "selectedUnid": 0,
  "uuid": "<36 字符 UUID>",
  "runec": "<跑步策略串>",
  "runAreaId": 0,
  "sign": "<md5>"
}
```

### 2.3 `POST /api/v560/get/{key}/distance/{distance}` —— 路由+鉴权通；`sign` 对了就 200/10000

| 项 | 值 |
| --- | --- |
| URL | `https://run.gxapp.iydsj.com/api/v560/get/{key}/distance/{distance}` |
| 路径参数 | `key`: int，**硬编码 1**（`CommonApiManager$requestFivePoint$1.java:93`）<br>`distance`: int，`getMDistance()`，**单位米** |
| 请求体 | §2.2 的七字段 |
| 静态响应模型 | `BasicBean<PointAndPrize>`（`CommonServer.java:752-753`） |
| 实测 | ①**200 + 10137「请求不合法」，`data:null`**（2026-10-30 05:55，`sign` 空串）；②**200 / 10000，返回 5 个点**（2026-10-30 09:30，真 `sign`） |

> **两轮实测对照**：①`key=1`、`distance=2000`、`sign=""`、`runAreaId=0`、`uuid=""` → 200 + **10137**；
> ②同一路径换成真 `sign` → **200 / 10000**，`data.pointsResModels` 5 个点。
> 中间只改 `sign` 一个字段，所以 **10137 的唯一变量是 `sign`**；`runAreaId` 取 `-1`/`0`、`uuid=""`
> 在真 `sign` 下均 200，**都不是原因**。`sign=""` 与"拿别条 path 的 `sign`"都复现 10137 → `sign` 与 path 绑定。
> **结论：这个接口不需要"活的跑步会话"，只要 `sign` 按 path 算对就能取点**（5 分钟内限 3 次，第 4 次回 `10603`）。
> 详见 `analysis/findings/2026-10-30-run-points-probe-authed.md` §B.2/§C.1/§E。

`distance` 的单位是**米**（confirmed）：
`RunStartViewModel.java:165` → `mDistance = runRuleModel.OooO0o()`，`RunRuleModel` 为 null 时取 `2`；本账号真实下发 `minDistance=1500`，
`RunStartViewModel.java:419` 把它 `/1000.0` 后拼成「最少要跑 X 公里」。

`sign`（`core/Utils.java:248-258`）：

```text
md5( ("https://run.gxapp.iydsj.com" + url).replace("https","http") + getSecretKey(5) )
```

注意三点：**https 换成 http 再算**；salt 是 native salt（index 5）；**小写 hex**，
没有 `k=v&` 前缀。`url` 是完整路径 `/api/v560/get/1/distance/<distance>`。

curl 等价（只能看路由/鉴权层级）：

```bash
curl -s -X POST 'https://run.gxapp.iydsj.com/api/v560/get/1/distance/2000' \
  -H 'Content-Type: application/json' \
  -d '{"longitude":<lng>,"latitude":<lat>,"selectedUnid":<unid>,"uuid":"00000000-0000-0000-0000-000000000000","runec":"","runAreaId":<areaId>,"sign":"<md5>"}'
# 未登录/无效 token => {"status":401,...,"message":"token有误或缓存中token不存在"}
# 有效 token、sign 为空或与 path 不匹配 => {"error":10137,"message":"请求不合法","data":null}
# 有效 token、sign = md5(("https://run.gxapp.iydsj.com"+path).replace("https","http")+salt5) => 200/10000
```

**触发条件**（`RunSequenceStartViewModel.java:215-245`）：必须先有 `mValidLatLng`
（为空则直接 return，不发请求）。
另外 `RunStartViewModel.requestFivePoint`（`:534`）是**空实现**，只置 `mIsValid = true`；
真正发请求的是 `RunSequenceStartViewModel` / `RunFreeStartViewModel` / `RunRandomStartViewModel`。

> 第二轮实测环境：`distance=2000`、`runAreaId=-1`、`runec=""`、真 `sign` → **200/10000，5 个点**。
> 所以"必须在活的跑步会话里"这个旧结论**不成立**：`runAreaId` 取 `-1`/`0` 都行、`uuid` 空也行，只有 `sign` 必须对。
> 服务端 limit：5 分钟内第 4 次取点回 `10603`。

| 项 | 值 |
| --- | --- |
| URL | `https://run.gxapp.iydsj.com/api/v560/{roomId}/get/five/points` |
| 路径参数 | `roomId`: int |
| 请求体 | 与 §2.2 相同 |
| 静态响应模型 | `BasicBean<PointAndPrize>`（`CommonServer.java:326-327`） |
| 实测 | **401**（第一轮）；2026-10-30 09:30 带鉴权 **200** + 业务码拒绝：`roomId=18402` → **10601**、`roomId=1` → **-10000**（服务端 NPE） |
| 结论 | 路由与鉴权都通（`business-error`），但要的是**真实房间赛房间 id**，校区 id 永远不行；客户端**从不调用** |

证据：`CommonApiManager$getDueRunFivePoint$1` 只被自己的 `create()` 引用，没有任何
`new CommonApiManager$getDueRunFivePoint$1(...)` 出现在 manager 里；顺序跑传 `type=2`，
而 `type==2` 走的是 §2.3 的路径。所以这个端点要么是老版本遗留，要么是给别的入口预留的。

如果要做「房间式跑步」，只能靠实测确认它是否等价于 §2.3。

### 2.5 `GET /api/v61101/campus/zonelist` —— 校园区列表候选

| 项 | 值 |
| --- | --- |
| URL | `https://run.gxapp.iydsj.com/api/v61101/campus/zonelist?unid=<unid>` |
| 查询参数 | `unid`: string（学校 id） |
| 静态响应模型 | `BasicBean<List<MyCampusBean>>`（`CommonServer.java:457-458`） |
| 实测 | **200/10000**，4 条（2026-10-30，真实账号），见 findings §8 |

线上每项**只有 3 个 key**：`name`(string)、`unid`(int)、`allowChange`(bool)；
`MyCampusBean.isSelected` 实体里有、线上**不返回**。**没有多边形/点位字段**——
所以它**替代不了** `campusZoneList` 的「跑区多边形」用途；跑区多边形要用
§2.6 `getGeoFenceForRun`（本轮确认 200/10000，`geoFences[].points[]` 37 个点，
键为 `lon/lat/glon/glat/pointsNumber`）。

### 2.6 `POST /api/v1/getGeoFenceForRun` —— 电子围栏

| 项 | 值 |
| --- | --- |
| URL | `https://run.gxapp.iydsj.com/api/v1/getGeoFenceForRun` |
| 请求体 | `{"geoFenceUpdateTime": <long>}`（`CommonApiManager$getGeoFenceForRun$1.java:42`），0 = 全量 |
| 静态响应模型 | `BasicBean<GeoFenceBean2>`（`CommonServer.java:354-355`） |
| 实测 | **200/10000**（2026-10-30，真实账号），见 findings §9 |

线上结构：`{updateTime: int(epoch ms), geoFences: [ {id:int, name:string,
points: [37 × {lon,lat,glon,glat (float), pointsNumber:int 1..37}] } ]}`。
首个顶点不在末尾重复。字段名与客户端 `GeoFenceBean2`/`GeoFence`/`Point` **完全一致**
（**不是** `GeoFencesPointBean` 的 `lat/lng/glat/glng`）。

`RunStartViewModel.requestGeoFence(context, gLat, gLon, selectedPoint)`（`:307`，参数名见 `:348` 的调用）用它判断
「当前点是否在允许跑步的围栏内」。**本轮之后它可以直接替代 `campusZoneList`**：
拿跑区多边形用它，拿校区列表用 §2.5。

---

## 3. 个人信息（P0-1 ~ P0-3）

### 3.1 `GET /api/v76/user/homePageBaseUserInfo?uid=`

| 项 | 值 |
| --- | --- |
| URL | `https://run.gxapp.iydsj.com/api/v76/user/homePageBaseUserInfo?uid=<uid>` |
| 查询参数 | `uid`: int（`@Query("uid")`，`CommonServer.java:449-450`） |
| 请求体 | 无 |
| 静态响应模型 | `BasicBean<BaseUserInfoEntity>` |
| 实测 | **200/10000**（2026-10-30，真实账号），见 findings §1 |
| 字段线索 | `analysis/api/live-probe-results.json` `p1-home-base-user`（**服务端真值**） |

线上 `data` 是**单个对象，9 个字段**（数组只取第一项；类型取自 JSON 字面类型）：

| 字段 | 类型 | 本次值 |
| --- | --- | --- |
| `gender` | int | 1 |
| `name` | string | 姓名（已打码） |
| `perSign` | string | `""` |
| `campusName` | string | 校区全名 |
| `departmentName` | string | 学院名 |
| `enrollmentYear` | int | 2025 |
| `icon` | string | `""` |
| `uid` | **string** | 8 位数字字符串 |
| `bicon` | string | `""` |

`authorType`（实体里有）这次**没返回**。`uid` 线上是 **string**，实体是 `int`——
拼 query 时直接 `toString()` 恰好正确，但不要拿它做算术。

以下 Flutter mock 的 key 是**客户端自己编的兜底数据**，与线上无关，不要当契约：

```text
gender, name, personalSign, campusName, departmentName, enrollmentYear, uid,
avatar, userAvatar, headIcon, headUrl, icon, registerDays,
runCountCalorie, runCountConsume, runCountLength, runCountTime,
run_count_consume, run_count_length, run_count_time,
totalRunCalories, totalRunMeters, totalRunSeconds,
sameSchool, status, ip, backgroundUrl, bgUrl, bIcon, bicon
```

同一语义三套 key（`runCountLength` / `run_count_length` / `totalRunMeters`），
说明客户端自己在兼容多版本；解析时必须按优先级回退。单位推断（**未验证**）：
`*Meters` 米、`*Seconds` 秒、`*Calories` 千卡。

curl 等价：

```bash
curl -s 'https://run.gxapp.iydsj.com/api/v76/user/homePageBaseUserInfo?uid=<uid>' \
  -H 'Accept: application/json'
# => {"timestamp":…,"status":401,…,"message":"token有误或缓存中token不存在"}
```

GET 也要带完整鉴权头，**不是公开接口**。

### 3.2 `POST /api/v55/runnings/recordssummary/semester`

| 项 | 值 |
| --- | --- |
| URL | `https://run.gxapp.iydsj.com/api/v55/runnings/recordssummary/semester` |
| 请求体 | `{"sid": <int>}` |
| 静态响应模型 | `BasicBean<SingleSemesterRunInfo>`（`CommonServer.java:650-651`） |
| 实测 | **200/10000**（2026-10-30，真实账号），见 findings §6 |

`sid` 取值（`RunHistoryPImpl.java:353-361`，`put` 在 `:356`，confirmed）：

```kotlin
jSONObject.put("sid", if (isAllSemester()) 0 else mSid)
```

> ⚠️ **实测修正**：`sid=0` **不是**「全部学期/全校视图」，而是返回一个**全零空对象**
> `{"semesterDis":0,"semesterValidDis":0,"sname":"","semesterCount":0,"semesterValidCount":0}`
> ——业务码仍是 10000，**不是错误**。要拿数据必须传**当前** `sid`
> （值来自 `get/class` 的学期或 `home/page` 的 `semesterInfoModel.sid`）。
> 传当前 sid 时返回 `semesterDis:6168, semesterValidDis:6168, sname:"2026-2027-1"`。
> 另：即使本学期有 1 条有效跑步，`semesterCount`/`semesterValidCount` 仍是 0——
> 这两个计数口径和 `records` 的条数**不一致**，不要拿来判「跑了几次」。

`SingleSemesterRunInfo` 线上 5 个字段**全部实测**：

| 字段 | 线上类型 | 本次值 |
| --- | --- | --- |
| `semesterDis` | int（米） | 6168 |
| `semesterValidDis` | int（米） | 6168 |
| `sname` | string | `2026-2027-1` |
| `semesterCount` | int | 0 |
| `semesterValidCount` | int | 0 |

同文件的 `requestAllSemesterHeadInfo()` 走的是**另一个**无 body 接口（`AllSemesterRunInfo`），两者别混。

curl 等价：

```bash
curl -s -X POST 'https://run.gxapp.iydsj.com/api/v55/runnings/recordssummary/semester' \
  -H 'Content-Type: application/json' -d '{"sid":0}'
```

### 3.3 `POST /api/v55/university/campusid`

| 项 | 值 |
| --- | --- |
| 方法 | **POST**（任务书写 GET，dex 是 POST） |
| URL | `https://run.gxapp.iydsj.com/api/v55/university/campusid` |
| 请求体 | `{"unid":<int>,"campusid":"<string>","name":"<string>","nickname":"<string>"}` |
| 静态响应模型 | `BasicBean<UserInfo>`（`CommonServer.java:273-274`） |
| 实测 | **401**（空 body 也是 401 → 鉴权早于参数校验） |

body 来源（**confirmed**，`mvi/register/BindAccountActivity.java:290-296`）：
四个键 `unid` / `campusid` / `name` / `nickname`，其中 `unid` 装箱成 int，
其余三个是 string。

方法名 `getCheckInterface` 有误导性：它不是「查 id」，而是**绑定校区**并返回完整 `UserInfo`。
只读客户端只在「首次绑定学校」时需要；只想读自己校区，用已有 token 调
`student/get/class` 更快。

curl 等价：

```bash
curl -s -X POST 'https://run.gxapp.iydsj.com/api/v55/university/campusid' \
  -H 'Content-Type: application/json' \
  -d '{"unid":<unid>,"campusid":"<campusid>","name":"<校区名>","nickname":"<昵称>"}'
```

---

## 4. 老师与选课（P0-4 ~ P0-6）

### 4.1 `GET /api/v69/student/get/class`

| 项 | 值 |
| --- | --- |
| URL | `https://run.gxapp.iydsj.com/api/v69/student/get/class` |
| 参数 | 无（服务端按 token 定位学生） |
| 静态响应模型 | `BasicBean<TeaClassResModel>`（`CommonServer.java:658-659`） |
| 实测 | **200/10000**（2026-10-30，真实账号），见 findings §3 |

线上 `data` 6 个字段：

| 字段 | 类型 | 本次值 |
| --- | --- | --- |
| `startTime` / `endTime` / `systemTime` | **Long，这次全是 null** | `null` |
| `semesterName` | string | `2026-2027-1` |
| `quitClass` | int | 1 |
| `teacherResModels` | array[36] of object | 5 字段：`mid`(int)、`teacherName`(string)、`campusId`(**string**)、`myTeacher`(bool)、`classResModels`(array) |
| `classResModels[]` | array | `cid`(int)、`className`(string)、`myClass`(bool)、`maxStudent`(int，-1=不限)、`studentCount`(int) |

> ⚠️ **这是全校教师-班级目录，不是本人班级**：36 个老师全部 `myTeacher=false`，
> 所有班级 `myClass=false`。客户端**不要**把它当「我的课」渲染。
> `startTime`/`endTime`/`systemTime` 这次是 `null`，实体是 `Long`——用 `Long?` 接，
> 用 `long` 基本类型会拿到 0 或 NPE。

`mid` = 老师 id、`cid` = 班级 id。getter 使用点：
`mvi/mine/ChooseTeacherActivity.java:121`（`getTeacherName`）、
`mvi/mine/ChooseCourseActivity.java:128-131`（`getMid` / `getCid` / `getClassName`）。

这是「绑老师」唯一可用的**读**接口，没有独立的「搜索老师」接口。
`ChooseCourseEvt` / `TeacherResModel` / `ClassResModel` 的类体同样不在提取出的 dex 里。

```text
{ teacherResModels: [ { mid, teacherName, campusId, myTeacher, classResModels: [ { cid, className, myClass, maxStudent, studentCount } ] } ],
  semesterName, quitClass, startTime, endTime, systemTime }
```

curl 等价：

```bash
curl -s 'https://run.gxapp.iydsj.com/api/v69/student/get/class'
```

### 4.2 `POST /api/v67/student/choose/class` —— 写操作，字段名无依据

| 项 | 值 |
| --- | --- |
| URL | `https://run.gxapp.iydsj.com/api/v67/student/choose/class` |
| 请求体 | **字段名未确认**（下面解释） |
| 静态响应模型 | `BasicBean<String>`（`CommonServer.java:801-802`） |
| 实测 | **401** |

为什么字段名确认不了：`uploadStudentClass` 在 dex 里是 `RequestBody` 透传
（`CommonApiManager.java:671-673` → `CommonApiManager$uploadStudentClass$1`，只持 `String body`），
而拼 body 的那段代码（`ChooseCourseActivity` 里的选课点击）**不在提取出的 dex 里**。
全树搜 `put("cid"` / `put("mid"`，只命中 `CommonApiManager$getStudentList$1.java:45` 的
`{"cid": ...}`（那是老师端名单接口），**没有任何一处拼 `mid`**。

所以「`{"cid":…,"mid":…}`」是**从实体字段名推断的猜测**，不是编译产物里的字符串。
需要实测确认。

对只读客户端的建议：**不要实现这条**。老师绑定只需要读 §4.1 展示老师；
真正「选课」是教务侧行为，第三方替用户点选课会改真实教务状态。

curl 等价（**仅用于确认字段名，不要在未核实前对真实账号执行**）：

```bash
curl -s -X POST 'https://run.gxapp.iydsj.com/api/v67/student/choose/class' \
  -H 'Content-Type: application/json' -d '{"cid":<cid>,"mid":<mid>}'
```

### 4.3 `POST /api/v43/student/cancel/class` —— 写操作，无 body

| 项 | 值 |
| --- | --- |
| URL | `https://run.gxapp.iydsj.com/api/v43/student/cancel/class` |
| 请求体 | 无 |
| 静态响应模型 | `BasicBean<String>`（`CommonServer.java:185-186`） |
| 实测 | **401** |

语义是「取消 token 对应学生的选课」，不需要 body。调用点在
`MyCourseActivity` / `ChooseTeacherActivity`（jadx 里是 native 桩，方法体不可见）。
只读客户端**不得调用**。

### 4.4 附带：`POST /api/v43/teacher/get/student`（老师端名单，非 P0）

| 项 | 值 |
| --- | --- |
| URL | `https://run.gxapp.iydsj.com/api/v43/teacher/get/student` |
| 请求体 | **`getStudentList`** 的请求体 `{"cid": <int>}`（`CommonApiManager$getStudentList$1.java:45`，confirmed）。注意**不是** `choose/class` 的 body——后者键名 `{cid, mid}` 只是 `likely`、不可当契约（见 §4.2 与 `docs/26` §0.1） |
| 静态响应模型 | `BasicBean<StudentBean>`（`CommonServer.java:662-663`） |
| 实测 | 未探测 |

只有老师角色账号可用；学生客户端绑老师不需要它。已登记进 catalog 备查。

---

## 5. 跑步记录（P0-7 ~ P0-8）

### 5.1 `POST /api/v70230/runnings/records`

| 项 | 值 |
| --- | --- |
| URL | `https://run.gxapp.iydsj.com/api/v70230/runnings/records` |
| 请求体 | `{"pageNum":<int>,"pageSize":<int>,"sid":<int>,"type":<int>}` |
| 静态响应模型 | `BasicBean<List<RunHistoryBean>>`（`CommonServer.java:577-578`） |
| 实测 | **200/10000**，9 条（2026-10-30，真实账号），见 findings §4 |

四字段全部 **confirmed**（`RunHistoryPImpl.java:2044-2049`，`put` 在 `:2045-2048`）：

```kotlin
jSONObject.put("pageNum", mPageNum)
jSONObject.put("pageSize", 20)
jSONObject.put("sid", if (isAllSemester()) 0 else mSid)
jSONObject.put("type", mRequestType)
```

| 字段 | 类型 | 取值 |
| --- | --- | --- |
| `pageNum` | int | 从 1 开始，翻页自增（`RunHistoryPImpl.java:2036`） |
| `pageSize` | int | **硬编码 20** |
| `sid` | int | 0 = 全部学期；否则学期 id |
| `type` | int | **1 = 全部、2 = 按月、3 = 按周**（`RunHistoryFragment.java:226-228`：`tvTypeAll/tvTypeMonth/tvTypeWeek` 分别对应 `requestType == 1/2/3`） |

**真实响应**（findings §4）：`data` 是**数组**，本次 9 条，每条 **19 个 key**
（不是 `RunHistoryBean` 的 21 个）：

| 字段 | 线上类型 | 说明 |
| --- | --- | --- |
| `rrid` | int | 记录主键（详情用它） |
| `uuid` | string | 36 位 UUID |
| `sportType` | int | 1 |
| `totalTime` | **int** | 秒（2609） |
| `totalDis` | **float** | 米（6168.0，带 `.0`） |
| `startTime` / `stopTime` | int | epoch **毫秒** |
| `complete` | bool | true |
| `status` | int | 0 |
| `avgStepFreq` | int | 117（**实体里没有**） |
| `appealStatus` | int | 0 |
| `stepFreqStatus` | int | 0（**实体里没有**） |
| `validDis` | **float** | 6168.0 |
| `validTime` | **int** | 2609 |
| `recordUrl` / `prizeName` / `themeImg` / `type` / `prize` | null | 本次为 null |

线上有、实体没有：`avgStepFreq`、`stepFreqStatus`。这次响应里没出现（实体有）：
`flag`、`isUpload`、`recordId`、`speed`。`totalDis`/`validDis` 是 **float** 不是 int，
用 int 字段接会丢精度或抛异常。`totalTime` 在列表里是 **int 秒**，在详情里是 **float**。

curl 等价：

```bash
curl -s -X POST 'https://run.gxapp.iydsj.com/api/v70230/runnings/records' \
  -H 'Content-Type: application/json' \
  -d '{"pageNum":1,"pageSize":20,"sid":0,"type":1}'
```

### 5.2 `POST /api/v70320/runnings/get_one_record`

| 项 | 值 |
| --- | --- |
| URL | `https://run.gxapp.iydsj.com/api/v70320/runnings/get_one_record` |
| 请求体 | `{"uuid":<string>,"rrid":<int>,"calculateBadge":<bool>}` |
| 静态响应模型 | `BasicBean<RunHistoryDetailBean>`（`CommonServer.java:477-478`） |
| 实测 | **200/10000**，53 字段（2026-10-30，真实账号），见 findings §5 |

字段来源 **confirmed**（`RunHistoryDetailPImpl.java:3141-3143`）：

```kotlin
jSONObject.put("uuid", mUuId)
jSONObject.put("rrid", mRrId)
jSONObject.put("calculateBadge", mNeedShowRunCompleteDialog)
```

另一处 `requestRunCompleteDialogInfo()`（`:3122-3129`，`put` 在 `:3124`）只发 `{"rrid": …}`，
走的是**另一个** manager 方法（`getRunCompleteInfo`，`CommonApiManager.java:391-394`）。
两者目标不同，别混：详情用 §5.2 的三字段版。

`RunHistoryDetailBean` 线上 **53 个 key**（含继承 `RunHistoryBean` 的 19 个），本轮实测：

- `totalTime` **float**、`totalDis` float、`speed` float、`validTime` **int**、`validDis` float
- `canAppeal` **int**（0/1，不是 bool）、`isCheat`/`policy`/`jsonFromObs` int、`calorie` int、`totalSteps` int
- `selDistance` **float**（1.0，实体是 int）
- `fivePointJson` 是 **string**（这次 `""`），不是对象
- `reasonList` = array of `{complete:bool, reason:string, iconUrl:string, completeStatus:int, type:int}`
- `prizeList` / `photoList` = 空数组
- 实体里没有的标量：`avgHeartRate`、`groundContactTime`、`maxHeartRate`、`restHeartRate`、
  `totalDescent`、`verticalOscillation`、`vo2max`（以及 §9 原有但没列进实体表的 `speedTop`/`speedBottom` float、`stepTop`/`stepBottom` int）

完整轨迹点**不在**这个响应里（`run-record-raw.md`：轨迹走 OBS 侧文件），详情接口只给汇总。

curl 等价：

```bash
curl -s -X POST 'https://run.gxapp.iydsj.com/api/v70320/runnings/get_one_record' \
  -H 'Content-Type: application/json' \
  -d '{"uuid":"<uuid>","rrid":<rrid>,"calculateBadge":false}'
```

---

## 6. P1（`home/page` 已实测，其余未测）

| 端点 | 方法 | 主机 | 参数 | 模型 | 状态 |
| --- | --- | --- | --- | --- | --- |
| `api/v77/home/page` | POST | run | body 必须给 `{}` | `BasicBean<HomePageInfo>`（`CommonServer.java:374-375`） | **✅ 200/10000，12 字段**（findings §12） |
| `api/v70100/run/calendar/add` | POST | run | 透传 | `BasicBean<String>`（`CommonServer.java:149-150`） | 未测（写操作） |
| `api/v70300/message/allUnreadNum` | GET | **discovery** | 无 | `BasicBean<Integer>`（`DiscoveryServer.java:290`） | **未测**（探针只能打 run 域） |
| `api/v740…` | — | — | — | — | **不存在**（全仓库 0 命中） |

`v77/home/page` 实测后价值变了：它是**唯一**给出正确学期目标的地方
（`semesterInfoModel.semesterGoal` = 100000.0 float 米、`goalMethod`=0），
同时给出 `runModel`（**公里 float**）与 `semesterInfo[20]` 学期列表。
要注意 body 必须显式 `{}`，否则 OkHttp 直接抛 `method POST must have a request body`。
`allUnreadNum` 是本轮唯一**跨域测不了**的端点：run 域同路径返回 200/10000/data:1，
但生产路径在 discovery 域，**不能拿来当确认证据**。

---

## 7. 下次实测升级的步骤（token 恢复后）

> **2026-10-30：本节 1–4 步已执行完毕。** 真实账号会话已恢复，10 条端点拿到 200/10000，
> 字段表已回填 §3/§4/§5 与 §9.0。剩余未完成的是第 5 步（跑步会话内的五分点）与
> `message/allUnreadNum` 的跨域测量——后者需要给 `EndpointProbe` 加 host 覆盖字段，
> 本轮按「不改产品代码」的规则没有做。下面是原始步骤，留作下次迭代参考。

1. 拿到新 token（重新登录后 `shared_prefs/session_store.xml` 会更新，**不要把 token 写进仓库**）。
2. 用 §1.6 的 `probe.json` 一次跑这 10 条（路由已确认存在）：
   `homePageBaseUserInfo` / `recordssummary/semester` / `university/campusid` /
   `student/get/class` / `runnings/records` / `get_one_record` /
   `v61101/campus/zonelist` / `v1/getGeoFenceForRun` /
   `v560/get/1/distance/{d}` / `v560/{roomId}/get/five/points`。
3. 拿到 `runnings/records` 的原始 JSON 后，把真实 key 写进
   `RunRecordListItem.observed_json_keys`，核对 `totalDis`/`totalTime` 单位。
4. `campusZoneList` / `destinationRun/points` 继续 404 → 转查 `v61101/campus/zonelist` 与
   `v1/getGeoFenceForRun` 的返回，判断能否替代（§2.5、§2.6）。
5. `get/{key}/distance/{distance}` 需要跑步会话（`runAreaId` + `runec`），单靠 token 不够，
   见 §2.3 触发条件；`{roomId}/get/five/points` 先确认 `roomId` 与 `runAreaId` 是否同值。
6. 每条拿到真实响应后把 catalog 里对应条目 `confidence` 改成 `confirmed` 并补
   `models.observed_json_keys`。

---

## 8. 本轮排除的本地因素（避免下次重复怀疑）

同一端点、同一时刻、只改一项，服务端返回**完全一致**的 401：

| 因素 | 是否成立 |
| --- | --- |
| `headerSign` 缺失 | 否（`whiteboxReady=true`，header 里 `headerSign` 长 1548 字符） |
| `tokenSign` salt 选错 | 否（native 与 fallback 都 401） |
| `tokenSign` 完全不带 | 否（置空仍 401） |
| `DeviceId` / `CustomDeviceId` 与 token 不匹配 | 否（换自定义 DeviceId 仍 401；且这两个字段在主路径里本来就是空串） |
| header `uid` 与 token 不一致 | 否（uid=-1 仍 401） |
| Base URL 写错 | 否（401 响应里的 `path` 与请求一致） |
| **服务端会话失效** | **是**（唯一与全部证据一致的解释） |

原始日志见 `analysis/findings/2026-10-30-endpoint-probe.md` §2.3。
---

## 9. 实体字段表（反编译确认，2026-10-30）

本节字段全部来自 **decompile**（`analysis/dump/business-entity.dex` 经 jadx 输出到
`analysis/jadx-entity/`；`BasicBean` 来自 `analysis/dump/business.dex` → `analysis/jadx-business/`），
不是猜测。`JSON key` 列只在源码里写了 `@SerializedName` 时才有值；`—` 表示字段名即 key（Gson 默认）。

> 取证：`business-entity.dex` 9,370,148 B、version 038、`class_defs_size=8388`，
> 其中 `com.zjwh.android_wh_physicalfitness.entity.**` 定义 502 个类（`business.dex` 里 entity 只有 16 个）。
> 恢复过程见 `docs/23-entity-recovery.md`。

### 9.0 live 实测差集（2026-10-30）

本节所有表都是**反编译**结果，不是服务端真值。真实账号 live probe 之后，
以下实体与线上响应**不完全一致**（完整表见
`analysis/findings/2026-10-30-live-probe.md` §「字段名与 `docs/16` §9 实体字段表不一致的地方」）：

| 实体 | live-only（线上有、实体没有） | dex-only（这次响应里没出现） |
| --- | --- | --- |
| `BaseUserInfoEntity` | — | `authorType` |
| `UserInfo` | `bicon`、`bindingApple`、`bindingHuaWei`、`telephone` | `bIcon`、`given`、`grade`、`isDialogShowEnable`、`logout`、`nick`、`psw`、`recommendEnable`、`timestamp` |
| `RunHistoryBean`（列表项） | `avgStepFreq`、`stepFreqStatus` | `flag`、`isUpload`、`recordId`、`speed` |
| `RunHistoryDetailBean`（含继承） | `avgHeartRate`、`groundContactTime`、`maxHeartRate`、`restHeartRate`、`totalDescent`、`verticalOscillation`、`vo2max` | `checkInterval`、`errorCode`、`faceCheck`、`flag`、`geeToken`、`getPrize`、`goalId`、`isUpload`、`more`、`prize`、`recordId`、`roomId`、`selMinRunTime`、`selectedUnid`、`signature`、`themeImg`、`timeInterval`、`type`、`uid`、`unauthorized`、`unqualifiedRate`、`useMobilityTools` |
| `MyCampusBean` | — | `isSelected` |
| `SchoolInfoModel` | `members`、`adPositionPlatform` | — |
| `SemesterInfo`（home `semesterInfo[]`） | — | `viewType` |
| `GeoFencesBean`（仅作对照，线上走 `GeoFenceBean2`） | — | `distance` |

「dex-only」只代表**这次响应里没出现**（可能只是数据为空），不代表字段一定错；
但客户端如果是严格反序列化，必须容忍它缺失。另有 8 处**类型级**不一致
（`uid` 是 string、`campusId` 是 string、`totalDis`/`validDis` 是 float、
`canAppeal` 是 int、围栏点位键是 `lon/lat/glon/glat`、`startTime` 可能为 null、
`runModel.totalDis` 是公里而 `semesterDis` 是米、`semesterGoal` 两处不一致），
详见 findings 同节第 1–8 条。


### UserInfo

> live 实测差集：见 §9.0（线上多 `bicon`/`bindingApple`/`bindingHuaWei`/`telephone`；
> 线上 `uid` 是 string）。

| 字段 | 类型 | JSON key | 来源 |
| --- | --- | --- | --- |
| `accountBinding` | `Integer` | — | entity |
| `activateEmail` | `boolean` | — | entity |
| `alias` | `String` | — | entity |
| `bIcon` | `String` | `bIcon (alt: bicon)` | entity |
| `bindingQQ` | `boolean` | — | entity |
| `bindingWechat` | `boolean` | — | entity |
| `birthday` | `String` | — | entity |
| `campusId` | `String` | — | entity |
| `campusName` | `String` | — | entity |
| `canUploadVideo` | `boolean` | — | entity |
| `classId` | `int` | — | entity |
| `completeType` | `int` | — | entity |
| `creditScore` | `int` | — | entity |
| `depart` | `String` | — | entity |
| `departmentId` | `int` | — | entity |
| `departmentSecret` | `int` | — | entity |
| `email` | `String` | — | entity |
| `endTime` | `long` | — | entity |
| `enrollmentYear` | `int` | — | entity |
| `given` | `boolean` | — | entity |
| `grade` | `String` | — | entity |
| `gradeClass` | `String` | — | entity |
| `hasEnum` | `boolean` | — | entity |
| `headPendantUrl` | `String` | — | entity |
| `height` | `float` | — | entity |
| `homePicture` | `String` | — | entity |
| `icon` | `String` | — | entity |
| `infoComplete` | `boolean` | — | entity |
| `logout` | `boolean` | — | entity |
| `name` | `String` | — | entity |
| `nameSecret` | `int` | — | entity |
| `nick` | `String` | — | entity |
| `nickname` | `String` | `nickname (alt: nickName, nick_name)` | entity |
| `privilegeUser` | `boolean` | — | entity |
| `psign` | `String` | — | entity |
| `psw` | `String` | — | entity |
| `registed` | `boolean` | — | entity |
| `role` | `int` | — | entity |
| `roleName` | `String` | — | entity |
| `showClassEnum` | `boolean` | — | entity |
| `showCreditScore` | `boolean` | — | entity |
| `specialUser` | `Boolean` | — | entity |
| `startTime` | `long` | — | entity |
| `talent` | `boolean` | — | entity |
| `timestamp` | `long` | — | entity |
| `token` | `String` | — | entity |
| `uid` | `int` | — | entity |
| `unid` | `int` | — | entity |
| `userTag` | `String` | — | entity |
| `username` | `String` | — | entity |
| `yearSecret` | `int` | — | entity |
| `sex` | `int` | — | entity |
| `weight` | `float` | — | entity |
| `adVisible` | `boolean` | — | entity |
| `recommendEnable` | `boolean` | — | entity |
| `creationEnable` | `boolean` | — | entity |
| `isDialogShowEnable` | `boolean` | — | entity |

### BaseUserInfoEntity

> live 实测差集：见 §9.0（线下这次没返回 `authorType`；线上 `uid` 是 string）。

| 字段 | 类型 | JSON key | 来源 |
| --- | --- | --- | --- |
| `authorType` | `Integer` | — | entity |
| `bicon` | `String` | — | entity |
| `campusName` | `String` | — | entity |
| `departmentName` | `String` | — | entity |
| `enrollmentYear` | `int` | — | entity |
| `gender` | `int` | — | entity |
| `icon` | `String` | — | entity |
| `name` | `String` | — | entity |
| `perSign` | `String` | — | entity |
| `uid` | `int` | — | entity |

### HomePageInfo

> live 实测差集：见 §9.0（`schoolInfoModel` 线上多 `members`/`adPositionPlatform`；
> `semesterInfo[]` 线上没有 `viewType`；`runModel.totalDis` 等是**公里 float**）。

| 字段 | 类型 | JSON key | 来源 |
| --- | --- | --- | --- |
| `configModel` | `ConfigModel` | — | entity |
| `isSigned` | `int` | — | entity |
| `morningRunModeModel` | `RunModeModel` | — | entity |
| `openDiana` | `boolean` | — | entity |
| `runModeModel` | `RunModeModel` | — | entity |
| `runModel` | `RunModel` | — | entity |
| `schoolInfoModel` | `SchoolInfoModel` | — | entity |
| `semesterInfo` | `List<SemesterInfo>` | — | entity |
| `semesterInfoModel` | `SemesterInfoModel` | — | entity |
| `shouldSign` | `boolean` | — | entity |
| `showFreeRunEnableSwitch` | `boolean` | — | entity |
| `todayRunner` | `TodayRunnerModel` | — | entity |

### SingleSemesterRunInfo

| 字段 | 类型 | JSON key | 来源 |
| --- | --- | --- | --- |
| `semesterCount` | `int` | — | entity |
| `semesterDis` | `int` | — | entity |
| `semesterValidCount` | `int` | — | entity |
| `semesterValidDis` | `int` | — | entity |
| `sname` | `String` | — | entity |

### AllSemesterRunInfo

| 字段 | 类型 | JSON key | 来源 |
| --- | --- | --- | --- |
| `totalCount` | `int` | — | entity |
| `totalDays` | `int` | — | entity |
| `totalDis` | `int` | — | entity |

### TeacherResModel

| 字段 | 类型 | JSON key | 来源 |
| --- | --- | --- | --- |
| `campusId` | `String` | — | entity |
| `classResModels` | `List<ClassResModel>` | — | entity |
| `mid` | `int` | — | entity |
| `myTeacher` | `boolean` | — | entity |
| `teacherName` | `String` | — | entity |

### TeaClassResModel

| 字段 | 类型 | JSON key | 来源 |
| --- | --- | --- | --- |
| `endTime` | `Long` | — | entity |
| `quitClass` | `int` | — | entity |
| `semesterName` | `String` | — | entity |
| `startTime` | `Long` | — | entity |
| `systemTime` | `Long` | — | entity |
| `teacherResModels` | `List<TeacherResModel>` | — | entity |

### ClassResModel

| 字段 | 类型 | JSON key | 来源 |
| --- | --- | --- | --- |
| `cid` | `int` | — | entity |
| `className` | `String` | — | entity |
| `maxStudent` | `int` | — | entity |
| `myClass` | `boolean` | — | entity |
| `studentCount` | `int` | — | entity |

### StuClassResModel

| 字段 | 类型 | JSON key | 来源 |
| --- | --- | --- | --- |
| `cid` | `int` | — | entity |
| `className` | `String` | — | entity |
| `studentNum` | `int` | — | entity |

### StudentResModel

| 字段 | 类型 | JSON key | 来源 |
| --- | --- | --- | --- |
| `campusId` | `String` | — | entity |
| `currentExerciseCount` | `int` | — | entity |
| `currentRunCount` | `int` | — | entity |
| `iconUrl` | `String` | — | entity |
| `sex` | `int` | — | entity |
| `studentName` | `String` | — | entity |
| `totalExerciseCount` | `int` | — | entity |
| `totalRunCount` | `int` | — | entity |
| `uid` | `int` | — | entity |

### StudentBean

| 字段 | 类型 | JSON key | 来源 |
| --- | --- | --- | --- |
| `goalMethod` | `int` | — | entity |
| `studentInfo` | `List<StudentResModel>` | — | entity |

### MyCampusBean

> live 实测差集：见 §9.0（线上**不返回** `isSelected`）。

| 字段 | 类型 | JSON key | 来源 |
| --- | --- | --- | --- |
| `allowChange` | `boolean` | — | entity |
| `isSelected` | `boolean` | — | entity |
| `name` | `String` | — | entity |
| `unid` | `int` | — | entity |

### NearBySchoolBean

| 字段 | 类型 | JSON key | 来源 |
| --- | --- | --- | --- |
| `campusName` | `String` | — | entity |
| `id` | `int` | — | entity |
| `unid` | `int` | — | entity |
| `viewType` | `int` | — | entity |

### UploadFormatEntity

| 字段 | 类型 | JSON key | 来源 |
| --- | --- | --- | --- |
| `address` | `String` | — | entity |
| `allLocJson` | `String` | — | entity |
| `avgPower` | `int` | — | entity |
| `avgStepFreq` | `int` | — | entity |
| `calorie` | `int` | — | entity |
| `complete` | `boolean` | — | entity |
| `errorCode` | `int` | — | entity |
| `faceCheck` | `int` | — | entity |
| `fivePointJson` | `String` | — | entity |
| `geeToken` | `String` | — | entity |
| `getPrize` | `boolean` | — | entity |
| `goalId` | `Integer` | — | entity |
| `isUpload` | `boolean` | — | entity |
| `latitude` | `double` | — | entity |
| `longitude` | `double` | — | entity |
| `maxRunTime` | `int` | — | entity |
| `minSteps` | `int` | — | entity |
| `more` | `boolean` | — | entity |
| `originalSign` | `String` | — | entity |
| `policy` | `int` | — | entity |
| `prizeName` | `String` | — | entity |
| `recordUrl` | `String` | — | entity |
| `roomId` | `int` | — | entity |
| `segmentJson` | `String` | — | entity |
| `selDistance` | `int` | — | entity |
| `selRunTime` | `int` | — | entity |
| `selectedUnid` | `int` | — | entity |
| `signature` | `String` | — | entity |
| `speed` | `long` | — | entity |
| `speedPerTenSec` | `List<SpeedPerTenSec>` | — | entity |
| `sportType` | `int` | — | entity |
| `startTime` | `long` | — | entity |
| `status` | `int` | — | entity |
| `stepsPerTenSec` | `List<StepsPerTenSec>` | — | entity |
| `stopTime` | `long` | — | entity |
| `themeId` | `int` | — | entity |
| `totalAscent` | `int` | — | entity |
| `totalDis` | `int` | — | entity |
| `totalSteps` | `int` | — | entity |
| `totalTime` | `long` | — | entity |
| `uid` | `int` | — | entity |
| `unCompleteReason` | `int` | — | entity |
| `unauthorized` | `int` | — | entity |
| `useMobilityTools` | `int` | — | entity |
| `uuid` | `String` | — | entity |
| `validDis` | `int` | — | entity |
| `validTime` | `long` | — | entity |

### RunHistoryBean

> live 实测差集：见 §9.0（线上多 `avgStepFreq`/`stepFreqStatus`；
> `totalDis`/`validDis` 线上是 **float**，`totalTime`/`validTime` 是 **int**）。

| 字段 | 类型 | JSON key | 来源 |
| --- | --- | --- | --- |
| `appealStatus` | `int` | — | entity |
| `complete` | `boolean` | — | entity |
| `flag` | `long` | — | entity |
| `isUpload` | `boolean` | — | entity |
| `prize` | `Integer` | — | entity |
| `prizeName` | `String` | — | entity |
| `recordId` | `int` | — | entity |
| `recordUrl` | `String` | — | entity |
| `rrid` | `int` | — | entity |
| `speed` | `double` | — | entity |
| `sportType` | `int` | — | entity |
| `startTime` | `long` | — | entity |
| `status` | `int` | — | entity |
| `stopTime` | `long` | — | entity |
| `themeImg` | `String` | — | entity |
| `totalDis` | `int` | — | entity |
| `totalTime` | `long` | — | entity |
| `type` | `int` | — | entity |
| `uuid` | `String` | — | entity |
| `validDis` | `int` | — | entity |
| `validTime` | `long` | — | entity |

### RunHistoryDetailBean

> live 实测差集：见 §9.0（线上多 `avgHeartRate`/`groundContactTime`/`maxHeartRate`/
> `restHeartRate`/`totalDescent`/`verticalOscillation`/`vo2max`；`totalTime`/`selDistance`
> 线上是 float，`canAppeal` 是 int）。

| 字段 | 类型 | JSON key | 来源 |
| --- | --- | --- | --- |
| `address` | `String` | — | entity |
| `allLocJson` | `String` | — | entity |
| `appealStatusInfo` | `String` | — | entity |
| `avgPower` | `int` | — | entity |
| `avgStepFreq` | `int` | — | entity |
| `badgeId` | `String` | — | entity |
| `badgeURL` | `String` | — | entity |
| `calorie` | `int` | — | entity |
| `canAppeal` | `int` | — | entity |
| `checkInterval` | `Integer` | — | entity |
| `clickLinkNew` | `String` | — | entity |
| `errorCode` | `int` | — | entity |
| `faceCheck` | `int` | — | entity |
| `fivePointJson` | `String` | — | entity |
| `geeToken` | `String` | — | entity |
| `getPrize` | `boolean` | — | entity |
| `goalId` | `Integer` | — | entity |
| `goalType` | `Integer` | — | entity |
| `goalValue` | `Integer` | — | entity |
| `homeAirdropImage` | `String` | — | entity |
| `isCheat` | `int` | — | entity |
| `jsonFromObs` | `int` | — | entity |
| `more` | `boolean` | — | entity |
| `photoList` | `List<RunPhotoItemDTO>` | — | entity |
| `policy` | `int` | — | entity |
| `prizeList` | `List<PrizeListBean>` | — | entity |
| `reasonList` | `List<CompleteConditionBean>` | — | entity |
| `roomId` | `int` | — | entity |
| `segmentJson` | `String` | — | entity |
| `selDistance` | `int` | — | entity |
| `selMinRunTime` | `int` | — | entity |
| `selectedUnid` | `int` | — | entity |
| `signature` | `String` | — | entity |
| `speedBottom` | `double` | — | entity |
| `speedTop` | `double` | — | entity |
| `statusInfo` | `String` | — | entity |
| `stepBottom` | `int` | — | entity |
| `stepFreqStatus` | `int` | — | entity |
| `stepTop` | `int` | — | entity |
| `timeInterval` | `int` | — | entity |
| `totalAscent` | `int` | — | entity |
| `totalSteps` | `int` | — | entity |
| `uid` | `int` | — | entity |
| `unCompleteReason` | `int` | — | entity |
| `unauthorized` | `int` | — | entity |
| `unqualifiedRate` | `int` | — | entity |
| `useMobilityTools` | `int` | — | entity |

### BasicBean

| 字段 | 类型 | JSON key | 来源 |
| --- | --- | --- | --- |
| `data` | `T` | — | httpmanager |
| `errorCode` | `int` | `error (alt: status, code, resultCode)` | httpmanager |
| `errorMsg` | `String` | `message (alt: msg, desc)` | httpmanager |


