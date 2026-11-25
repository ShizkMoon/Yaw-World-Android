# 极简第三方客户端 · 只读端点手册（P0）

日期：2026-10-30。目标：让一个只有「校园跑」和「老师绑定」两个功能的第三方客户端，照着本文就能把请求写对。**本文严格区分「静态已确认」与「实测未确认」，不混用。**

> **权威声明（2026-11-25）**：端点的完整契约（每个路径的字段、类型、单位、错误码、curl 模板）以 [`docs/24-api-reference.md`](24-api-reference.md) 为**唯一权威**。本文只保留三样 24 没有的东西：P0 速览（§0）、通用约定（§1）与实体字段表（§9）。§2–§8 的端点逐条分析是 2026-10-30 的探索期记录，结论已并入 `docs/24`、证据原文留在 `analysis/findings/` 与 `analysis/api/probe-out/`；两者冲突时以 `docs/24` 为准。

- 静态来源：`analysis/jadx-business/sources/`（业务 dex 反编译），行号均指该目录下的文件。
- 实测来源（第一轮，未登录）：`analysis/findings/2026-10-30-endpoint-probe.md`，设备 `0586D49041A00540`。
- 实测来源（第二轮，**真实账号**）：`analysis/findings/2026-10-30-live-probe.md`，证据原文 `analysis/api/probe-out/**/*.http.txt`，机器可读 `analysis/api/live-probe-results.json`。
- 实测来源（第三轮，**带真 token + 真 `sign` 的跑步链**）：`analysis/findings/2026-10-30-run-points-probe-authed.md`，证据原文 `analysis/api/probe-out/20261030-093041/`、`…-093534/`、`…-094106/`、`…-094135/`。这一轮改了三条结论：`destinationRun/points` 带鉴权仍 404、`{roomId}/get/five/points` 业务拒绝、 `distance/{d}` 真 `sign` 下 200/10000。
- 结构化条目：`analysis/api/endpoint-catalog.json`（89 条；`confidence` 一律是**服务端轴**，与本文同一套定义，见下方统计与 `confidence_axis` 字段）。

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

> **2026-10-30 更新**：会话恢复（真实本人账号冷启动自动登录成功，`whiteboxReady=true`）， `EndpointProbe` 用生产拦截器栈（易盾 `headerSign` + `CryptoBody` 白盒加解密）打了 16 个 case。下面这张表已被下面「实测结果」表取代；旧数字保留在本文是一段历史，**不要再引用旧数字**。

| 项 | 旧值（第一轮，仅作历史） | 2026-10-30 实测后 |
| --- | --- | --- |
| P0 端点总数 | 12 | 12（另新增 2 条确认可用的非 P0 端点） |
| 契约 confirmed（有真实成功响应） | 0 | **10** |
| 路由 confirmed（401 而非 404，证明 handler 存在） | 10 | 12（其中 10 条已升级为 confirmed） |
| 路由不存在（404，与伪造路径同构） | 2 | **2**（`campusZoneList`、`destinationRun/points`） |
| 响应体字段名有真实依据 | 0 | **10 条端点的完整字段集**（含类型与单位） |

**实测结果（真实账号，2026-10-30）**——证据原文在 `analysis/api/probe-out/`，完整分析在 `analysis/findings/2026-10-30-live-probe.md`：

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

1. **跨域**：`EndpointProbe` 的 base URL 固定为 run 域，`message/allUnreadNum` 的 discovery 路径测不了。 run 域上同路径返回 `200/10000/data:1` 只能证明「run 侧有镜像路由」，**不算 discovery 的确认**。
2. ~~**业务拒绝**：`v560/get/{key}/distance/{distance}` 拿到 10137，缺的是跑步会话里的 `runAreaId`/`runec`/`sign`，离线拿不到。~~ **已解**：`sign` 离线可算，带真 `sign` 实测 **200/10000 返回 5 个点**， 10137 的唯一变量就是 `sign`（`runAreaId`/`uuid` 已排除）。见 `analysis/findings/2026-10-30-run-points-probe-authed.md` §B.2/§C.1。
3. **写操作**：`choose/class`、`cancel/class`、`calendar/add`、`university/campusid` 四条一律跳过，没有发过一个会改真实账号状态的请求。
4. ~~**未在必测清单**：`destinationRun/points`、`{roomId}/get/five/points`、`teacher/get/student` 本轮没重测。~~ 前两条已在 2026-10-30 09:30 的带鉴权一轮补齐：`destinationRun/points` 仍 **404**（`absent`）、 `{roomId}/get/five/points` **200 + 10601/-10000**（`business-error`）。`teacher/get/student` 仍未探测。

> 旧阻塞（历史记录）：上一轮设备上的 debug 包会话 token 已被服务端判定失效（`token有误或缓存中token不存在`），自动重登在 GeeTest 环节被拦下。本轮已通过恢复真实凭据冷启动解决，见 findings §卡点 5。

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

另有**三条**不在原 P0 清单里、但本轮确认可用的：`GET api/v70390/user/info`（52 字段）、 `POST api/v41/running/getPersonalSemesterInfo`（body 被服务端忽略），以及 `POST api/v77/home/page`（首页聚合，body 必须显式给 `{}`）。

> 「路由 confirmed」= 服务端返回 **401**（`ClientParameterException`）并且响应体里回显了该路径，说明 Spring 路由表里有这个 handler，只是 token 没过。 **404**（`No message available`）与故意伪造的 `/api/v99999/does/not/exist` 响应**逐字节同构**，说明该路径在网关里根本不存在。

### 0.3 任务书与 dex 冲突的地方（以 dex 为准）

| 任务书 | dex 实际 | 结论 |
| --- | --- | --- |
| `GET api/v55/university/campusid?uid=` | `@POST("api/v55/university/campusid")` + `@Body`（`CommonServer.java:273`） | **POST，JSON body**，没有 `uid` 查询参数 |
| 「api/v740 等」 | 全仓库 0 命中 | 该段不存在 |

### 0.4 为什么响应体字段名一个都确认不了（**已被本轮实测推翻，仅作历史**）

> 2026-10-30 之后：本节的前提不再成立。`entity` 包已从第二个 dex 恢复（`docs/23`），更重要的是本轮拿到了 **10 条端点的真实成功响应**，字段名有服务端真值可对拍（见 §0.1 的实测结果表与 §9.0 的差集）。本节保留是为了说明**旧文档为什么不能信**。

`com.zjwh.android_wh_physicalfitness.entity.*` 整个包**没有被提取出来**（`analysis/jadx-business/sources/.../android_wh_physicalfitness/entity/` 不存在）， `BaseUserInfoEntity` / `RunHistoryBean` / `RunHistoryDetailBean` / `UserInfo` / `TeaClassResModel` / `PointAndPrize` / `SingleSemesterRunInfo` 这些类在反编译树里**都不存在**。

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

Retrofit 相对路径没有前导 `/`，最终 URL = `https://run.gxapp.iydsj.com/` + `api/...`。 `v560/get/{key}/distance/{distance}` 带前导 `/`，解析成 host 根路径，结果相同。

### 1.2 响应信封（`BasicBean`）

```json
{ "error": 10000, "message": "成功", "data": … }
```

- 成功码 **10000**；`ApiEnvelope.kt:31` 同时接受 `0` 和 `10000`。
- 容错键：`error/status/code/resultCode` + `message/msg/desc` + `data`。
- 受保护路径上响应体是**密文**，先过易盾 `decryptStringFromServer`，失败才回退原文（`docs/14-login-contract.md` §0）。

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

1. **`IMEI` / `androidId` / `blMac` / `wifiMac` / `CustomDeviceId` 在 `getHeaderMap` 里是硬编码空串**，真正填值的只有另一条路径（`NativeNetworkCommonHeaders.java:94-127`）。两条路径并存，说明服务端对这几个字段不敏感——这也是本轮「换 DeviceId 仍然 401」的原因。
2. **`tokenSign`**：`core/HttpUtil.java:90-104` 组 map（只有 `timeStamp`、`token`、`uid` 三项），交给 `core/o00O00O.java:109-118`：`OooO0oO(map)` → `OooO0oo(map, SportJniUtils.getSecretKey(5))` → `OooO0O0(sortedKvString, salt)` → md5 小写 hex。当 `token` 为空或 `uid < 0` 时直接置 `""`（`core/HttpUtil.java:90-91`）。
3. **`headerSign`**：由 `net/CommonEncryptionInterceptor.java:418` 单独 `addHeader`，值 = `encryptStringToServer(new JSONObject(headerMap).toString())`，即易盾白盒对**整个 header map** 加密。这就是 curl 无法复现鉴权的根本原因——没有白盒 SDK 就生成不了这个头。

### 1.4 请求体

- 所有 POST body 线上是**易盾密文**（`CryptoBodyInterceptor`）。
- 明文例外仅限 `CommonServerManager.NORMAL_URL`（`net/CommonServerManager.java:31-52`）， **P0 一条都不在里面**。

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

单条 case 可带 `"overrides": {"tokenSalt": "native"}`，探针跑该 case 前写入 `overrides.json`、跑完恢复。产物落在 `probe-out/<时间戳>/<序号>-<id>.http.txt`，token/uid/DeviceId/nonce/uuid 等已打码、字段名保留；`probe.json` 跑完自动删除，避免每次启动都重放。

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

> 四条反证链（非整个 v560 缺席 / 非 host 写错 / 非 discovery 通道 / Flutter 侧双死代码）、404 原始 JSON、同轮 host/状态码矩阵与替代入口，已全部并入 `docs/24-api-reference.md` §4.1；原始证据见 `analysis/findings/2026-10-30-endpoint-probe.md`。

### 2.2 `POST /api/v560/get/destinationRun/points` —— 路由不存在（`absent`，定点跑必失败）

| 项 | 值 |
| --- | --- |
| URL | `https://run.gxapp.iydsj.com/api/v560/get/destinationRun/points` |
| 请求体 | 与 §2.3 完全相同（同一个 `requestFivePoint$1` 代码组装） |
| 静态响应模型 | `BasicBean<PointAndPrize>`（`CommonServer.java:350-351`） |
| 实测 | POST **404**：第一轮（无会话）8 个路径变体全 404、同轮对照路由 401、伪造路径 404 逐字段同形；2026-10-30 09:30 **带真 token + 真 `sign` 复现同一 404**，而同轮 g0/g1/g2/g3/k2/k3 全 200 |
| 结论 | 路由不存在（不是鉴权、不是缺 `sign`、不是写法）；定点跑 `RunEndStartViewModel.java:53` 确实传 `type=3` 且**无回退** → 定点跑在本服务端必然失败。另外服务端当前也不下发 `policy=2`（`runMode 0–9` 全扫只回 `{0,1}`） |

> body 七字段（`longitude`/`latitude`/`selectedUnid`/`uuid`/`runec`/`runAreaId`/`sign`，代码顺序见 `CommonApiManager$requestFivePoint$1.java:77-84`）与同轮 host 矩阵、原始响应体已并入 `docs/24-api-reference.md` §4.2；原始证据见 `analysis/findings/2026-10-30-run-points-probe-authed.md` §B.2/§C.2。

### 2.3 `POST /api/v560/get/{key}/distance/{distance}` —— 路由+鉴权通；`sign` 对了就 200/10000

| 项 | 值 |
| --- | --- |
| URL | `https://run.gxapp.iydsj.com/api/v560/get/{key}/distance/{distance}` |
| 路径参数 | `key`: int，**硬编码 1**（`CommonApiManager$requestFivePoint$1.java:93`）<br>`distance`: int，`getMDistance()`，**单位米** |
| 请求体 | §2.2 的七字段 |
| 静态响应模型 | `BasicBean<PointAndPrize>`（`CommonServer.java:752-753`） |
| 实测 | ①**200 + 10137「请求不合法」，`data:null`**（2026-10-30 05:55，`sign` 空串）；②**200 / 10000，返回 5 个点**（2026-10-30 09:30，真 `sign`） |

> **两轮实测对照**：①`sign=""` → 200 + **10137**；②真 `sign` → **200/10000，5 个点**。只改 `sign` 一个字段，所以 **10137 的唯一变量是 `sign`**，接口**不需要活的跑步会话**，5 分钟内限 3 次（第 4 次 `10603`）。`distance` 单位是米、`sign` 算法（https→http + native salt 5 + 小写 hex）、受控实验细节、触发条件（`mValidLatLng` 前置、`requestFivePoint` 空实现、三个真正的 StartViewModel）与 curl 三档结果均已并入 `docs/24-api-reference.md` §3.4.7；原始证据见 `analysis/findings/2026-10-30-run-points-probe-authed.md` §B.2/§C.1/§E。

### 2.4 `POST /api/v560/{roomId}/get/five/points` —— 房间赛取点（死代码）

| 项 | 值 |
| --- | --- |
| URL | `https://run.gxapp.iydsj.com/api/v560/{roomId}/get/five/points` |
| 路径参数 | `roomId`: int |
| 请求体 | 与 §2.2 相同 |
| 静态响应模型 | `BasicBean<PointAndPrize>`（`CommonServer.java:326-327`） |
| 实测 | **401**（第一轮）；2026-10-30 09:30 带鉴权 **200** + 业务码拒绝：`roomId=18402` → **10601**、`roomId=1` → **-10000**（服务端 NPE） |
| 结论 | 路由与鉴权都通（`business-error`），但要的是**真实房间赛房间 id**，校区 id 永远不行；客户端**从不调用** |

> 这是 App 内死代码（唯一调用者只被自身 `create()` 引用，`type=2` 实际走 §2.3）。完整契约见 `docs/24-api-reference.md` §4.3；原始证据见 `analysis/findings/2026-10-30-run-points-probe-authed.md` §B.1。

### 2.5 `GET /api/v61101/campus/zonelist` —— 校园区列表候选

| 项 | 值 |
| --- | --- |
| URL | `https://run.gxapp.iydsj.com/api/v61101/campus/zonelist?unid=<unid>` |
| 查询参数 | `unid`: string（学校 id） |
| 静态响应模型 | `BasicBean<List<MyCampusBean>>`（`CommonServer.java:457-458`） |
| 实测 | **200/10000**，4 条（2026-10-30，真实账号），见 findings §8 |

> 线上每项只有 `name`/`unid`/`allowChange` 三键、无多边形，替代不了 `campusZoneList` 的跑区用途（跑区多边形用 §2.6）。完整字段见 `docs/24-api-reference.md` §3.2.5。

### 2.6 `POST /api/v1/getGeoFenceForRun` —— 电子围栏

| 项 | 值 |
| --- | --- |
| URL | `https://run.gxapp.iydsj.com/api/v1/getGeoFenceForRun` |
| 请求体 | `{"geoFenceUpdateTime": <long>}`（`CommonApiManager$getGeoFenceForRun$1.java:42`），0 = 全量 |
| 静态响应模型 | `BasicBean<GeoFenceBean2>`（`CommonServer.java:354-355`） |
| 实测 | **200/10000**（2026-10-30，真实账号），见 findings §9 |

> 线上结构 `geoFences[].points[]` 37 点（键 `lon/lat/glon/glat/pointsNumber`），字段名与 `GeoFenceBean2` 一致；`RunStartViewModel.requestGeoFence(:307/:348)` 用它判断当前点是否在围栏内，可直接替代 `campusZoneList` 的跑区用途。完整结构与用点见 `docs/24-api-reference.md` §3.4.8。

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

`authorType` 没返回；`uid` 线上是 string、实体是 int。Flutter mock 的 key 是客户端自编兜底（三套 key 需按优先级回退、单位推断未验证）与 GET 也需完整鉴权头，已并入 `docs/24-api-reference.md` §3.2.2。

### 3.2 `POST /api/v55/runnings/recordssummary/semester`

| 项 | 值 |
| --- | --- |
| URL | `https://run.gxapp.iydsj.com/api/v55/runnings/recordssummary/semester` |
| 请求体 | `{"sid": <int>}` |
| 静态响应模型 | `BasicBean<SingleSemesterRunInfo>`（`CommonServer.java:650-651`） |
| 实测 | **200/10000**（2026-10-30，真实账号），见 findings §6 |

> ⚠️ `sid=0` 返回**全零空对象**（业务码仍 10000，不是错误），要传**当前** sid 才有数据；`semesterCount`/`semesterValidCount` 恒 0、与 `records` 条数口径不一致，别拿来判「跑了几次」。`requestAllSemesterHeadInfo()` 走另一个无 body 接口，别混。5 字段表、sid 代码来源与 curl 已并入 `docs/24-api-reference.md` §3.4.2。

### 3.3 `POST /api/v55/university/campusid`

| 项 | 值 |
| --- | --- |
| 方法 | **POST**（任务书写 GET，dex 是 POST） |
| URL | `https://run.gxapp.iydsj.com/api/v55/university/campusid` |
| 请求体 | `{"unid":<int>,"campusid":"<string>","name":"<string>","nickname":"<string>"}` |
| 静态响应模型 | `BasicBean<UserInfo>`（`CommonServer.java:273-274`） |
| 实测 | **401**（空 body 也是 401 → 鉴权早于参数校验） |

> 空 body 也 401 → 鉴权早于参数校验；方法名 `getCheckInterface` 名不副实（实为绑定校区返回完整 `UserInfo`），只读客户端仅首次绑定需要。四字段 body 来源（`BindAccountActivity.java:290-296`）与 curl 已并入 `docs/24-api-reference.md` §3.2.4。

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

> ⚠️ **这是全校教师-班级目录，不是本人班级**：36 个老师全部 `myTeacher=false`，所有班级 `myClass=false`。客户端**不要**把它当「我的课」渲染。 `startTime`/`endTime`/`systemTime` 这次是 `null`，实体是 `Long`——用 `Long?` 接，用 `long` 基本类型会拿到 0 或 NPE。

> 这是「绑老师」唯一可用的**读**接口（全校教师-班级目录，非本人班级），无独立搜索老师接口。getter 使用点、类体不在 dex、响应结构与 curl 已并入 `docs/24-api-reference.md` §3.3.1；实测体见 `analysis/findings/2026-10-30-teacher-binding.md`。

### 4.2 `POST /api/v67/student/choose/class` —— 写操作，字段名无依据

| 项 | 值 |
| --- | --- |
| URL | `https://run.gxapp.iydsj.com/api/v67/student/choose/class` |
| 请求体 | **字段名未确认**（下面解释） |
| 静态响应模型 | `BasicBean<String>`（`CommonServer.java:801-802`） |
| 实测 | **401** |

> 字段名无依据：dex 是 `RequestBody` 透传、拼 body 代码不在 dex，全树只命中 `getStudentList$1.java:45` 的 `{"cid"}`、**没有任何 `put("mid")`** → `{cid,mid}` 是猜测。对只读客户端：**不要实现这条**（会改真实教务状态）。证据细节与 curl 已并入 `docs/24-api-reference.md` §3.3.2；写操作实测（2026-10-30 晚，`{cid,mid}` 回 10000）见 `analysis/findings/2026-10-30-teacher-bind-live.md` 与 `docs/26`。

### 4.3 `POST /api/v43/student/cancel/class` —— 写操作，无 body

| 项 | 值 |
| --- | --- |
| URL | `https://run.gxapp.iydsj.com/api/v43/student/cancel/class` |
| 请求体 | 无 |
| 静态响应模型 | `BasicBean<String>`（`CommonServer.java:185-186`） |
| 实测 | **401** |

> 语义是「取消 token 对应学生的选课」，无 body；调用点在 `MyCourseActivity` / `ChooseTeacherActivity`（jadx 里是 native 桩）。只读客户端**不得调用**。完整契约见 `docs/24-api-reference.md` §3.3.3。

### 4.4 附带：`POST /api/v43/teacher/get/student`（老师端名单，非 P0）

| 项 | 值 |
| --- | --- |
| URL | `https://run.gxapp.iydsj.com/api/v43/teacher/get/student` |
| 请求体 | **`getStudentList`** 的请求体 `{"cid": <int>}`（`CommonApiManager$getStudentList$1.java:45`，confirmed）。注意**不是** `choose/class` 的 body——后者键名 `{cid, mid}` 只是 `likely`、不可当契约（见 §4.2 与 `docs/26` §0.1） |
| 静态响应模型 | `BasicBean<StudentBean>`（`CommonServer.java:662-663`） |
| 实测 | 未探测 |

> `{"cid"}` body 是 confirmed，且**不是** `choose/class` 的猜测 body；仅老师账号可用、学生绑老师不需要。完整契约见 `docs/24-api-reference.md` §3.3.4。

---

## 5. 跑步记录（P0-7 ~ P0-8）

### 5.1 `POST /api/v70230/runnings/records`

| 项 | 值 |
| --- | --- |
| URL | `https://run.gxapp.iydsj.com/api/v70230/runnings/records` |
| 请求体 | `{"pageNum":<int>,"pageSize":<int>,"sid":<int>,"type":<int>}` |
| 静态响应模型 | `BasicBean<List<RunHistoryBean>>`（`CommonServer.java:577-578`） |
| 实测 | **200/10000**，9 条（2026-10-30，真实账号），见 findings §4 |

> 四字段 body confirmed（`pageNum` 从 1、`pageSize` 硬编码 20、`sid`、`type` 1/2/3）；`data` 是数组、本次 9 条 × 19 key；`totalDis`/`validDis` 是 float、`totalTime` 列表里是 int 秒（详情里是 float），线上有实体无 `avgStepFreq`/`stepFreqStatus`。字段表、代码来源与 curl 已并入 `docs/24-api-reference.md` §3.4.5；实测原文见 `analysis/findings/2026-10-30-live-probe.md` §4。

### 5.2 `POST /api/v70320/runnings/get_one_record`

| 项 | 值 |
| --- | --- |
| URL | `https://run.gxapp.iydsj.com/api/v70320/runnings/get_one_record` |
| 请求体 | `{"uuid":<string>,"rrid":<int>,"calculateBadge":<bool>}` |
| 静态响应模型 | `BasicBean<RunHistoryDetailBean>`（`CommonServer.java:477-478`） |
| 实测 | **200/10000**，53 字段（2026-10-30，真实账号），见 findings §5 |

> 详情接口本身是**三字段契约**（`uuid`/`rrid`/`calculateBadge`，`RunHistoryDetailPImpl.java:3141-3143`）；实测那条 200 只发 `{"rrid"}` 走的是**另一个**接口 `requestRunCompleteDialogInfo`（完成弹窗用），别混。线上 53 key、`selDistance` float、`fivePointJson` string 等字段表，以及**完整轨迹走 OBS、详情只给汇总**，均已并入 `docs/24-api-reference.md` §3.4.6；实测原文见 `analysis/findings/2026-10-30-live-probe.md` §5 与 `analysis/findings/2026-10-30-run-record-raw.md`。

---

## 6. P1（`home/page` 已实测，其余未测）

| 端点 | 方法 | 主机 | 参数 | 模型 | 状态 |
| --- | --- | --- | --- | --- | --- |
| `api/v77/home/page` | POST | run | body 必须给 `{}` | `BasicBean<HomePageInfo>`（`CommonServer.java:374-375`） | **✅ 200/10000，12 字段**（findings §12） |
| `api/v70100/run/calendar/add` | POST | run | 透传 | `BasicBean<String>`（`CommonServer.java:149-150`） | 未测（写操作） |
| `api/v70300/message/allUnreadNum` | GET | **discovery** | 无 | `BasicBean<Integer>`（`DiscoveryServer.java:290`） | **未测**（探针只能打 run 域） |
| `api/v740…` | — | — | — | — | **不存在**（全仓库 0 命中） |

> `home/page` 是**唯一**给出正确学期目标的地方（body 必须显式 `{}`）；`allUnreadNum` 是唯一跨域测不了的端点（run 域同路径 200/data:1 不算 discovery 确认）；`calendar/add` 写操作未测；`v740…` 全仓库 0 命中。完整字段与说明已并入 `docs/24-api-reference.md` §3.6.4/§3.2.7。

---

## 7. 下次实测升级的步骤（token 恢复后）

> **2026-10-30：本节 1–4 步已执行完毕。** 真实账号会话已恢复，10 条端点拿到 200/10000，字段表已回填 §3/§4/§5 与 §9.0。剩余未完成的是第 5 步（跑步会话内的五分点）与 `message/allUnreadNum` 的跨域测量——后者需要给 `EndpointProbe` 加 host 覆盖字段，本轮按「不改产品代码」的规则没有做。下面是原始步骤，留作下次迭代参考。

1. 拿到新 token（重新登录后 `shared_prefs/session_store.xml` 会更新，**不要把 token 写进仓库**）。
2. 用 §1.6 的 `probe.json` 一次跑这 10 条（路由已确认存在）： `homePageBaseUserInfo` / `recordssummary/semester` / `university/campusid` / `student/get/class` / `runnings/records` / `get_one_record` / `v61101/campus/zonelist` / `v1/getGeoFenceForRun` / `v560/get/1/distance/{d}` / `v560/{roomId}/get/five/points`。
3. 拿到 `runnings/records` 的原始 JSON 后，把真实 key 写进 `RunRecordListItem.observed_json_keys`，核对 `totalDis`/`totalTime` 单位。
4. `campusZoneList` / `destinationRun/points` 继续 404 → 转查 `v61101/campus/zonelist` 与 `v1/getGeoFenceForRun` 的返回，判断能否替代（§2.5、§2.6）。
5. `get/{key}/distance/{distance}` 需要跑步会话（`runAreaId` + `runec`），单靠 token 不够，见 §2.3 触发条件；`{roomId}/get/five/points` 先确认 `roomId` 与 `runAreaId` 是否同值。
6. 每条拿到真实响应后把 catalog 里对应条目 `confidence` 改成 `confirmed` 并补 `models.observed_json_keys`。

---

## 8. 本轮排除的本地因素（避免下次重复怀疑）

排查 401 时先读这一节的核心结论：同一端点、同一时刻、只改一项，服务端返回**完全一致**的 401；逐一排除六类本地因素（`headerSign` 缺失、`tokenSign` salt 错、`tokenSign` 不带、`DeviceId` 不匹配、header `uid` 不一致、Base URL 写错）后，**唯一与全部证据一致的解释是服务端会话失效**。完整排除表已移入 `docs/24-api-reference.md` §1.4b；原始日志见 `analysis/findings/2026-10-30-endpoint-probe.md` §2.3。
---

## 9. 实体字段表（反编译确认，2026-10-30）

本节字段全部来自 **decompile**（`analysis/dump/business-entity.dex` 经 jadx 输出到 `analysis/jadx-entity/`；`BasicBean` 来自 `analysis/dump/business.dex` → `analysis/jadx-business/`），不是猜测。`JSON key` 列只在源码里写了 `@SerializedName` 时才有值；`—` 表示字段名即 key（Gson 默认）。

> 取证：`business-entity.dex` 9,370,148 B、version 038、`class_defs_size=8388`，其中 `com.zjwh.android_wh_physicalfitness.entity.**` 定义 502 个类（`business.dex` 里 entity 只有 16 个）。恢复过程见 `docs/23-entity-recovery.md`。

### 9.0 live 实测差集（2026-10-30）

本节所有表都是**反编译**结果，不是服务端真值。真实账号 live probe 之后，以下实体与线上响应**不完全一致**（完整表见 `analysis/findings/2026-10-30-live-probe.md` §「字段名与 `docs/16` §9 实体字段表不一致的地方」）：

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

「dex-only」只代表**这次响应里没出现**（可能只是数据为空），不代表字段一定错；但客户端如果是严格反序列化，必须容忍它缺失。另有 8 处**类型级**不一致（`uid` 是 string、`campusId` 是 string、`totalDis`/`validDis` 是 float、 `canAppeal` 是 int、围栏点位键是 `lon/lat/glon/glat`、`startTime` 可能为 null、 `runModel.totalDis` 是公里而 `semesterDis` 是米、`semesterGoal` 两处不一致），详见 findings 同节第 1–8 条。


### UserInfo

> live 实测差集：见 §9.0（线上多 `bicon`/`bindingApple`/`bindingHuaWei`/`telephone`；线上 `uid` 是 string）。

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

> live 实测差集：见 §9.0（`schoolInfoModel` 线上多 `members`/`adPositionPlatform`； `semesterInfo[]` 线上没有 `viewType`；`runModel.totalDis` 等是**公里 float**）。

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

> live 实测差集：见 §9.0（线上多 `avgStepFreq`/`stepFreqStatus`； `totalDis`/`validDis` 线上是 **float**，`totalTime`/`validTime` 是 **int**）。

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

> live 实测差集：见 §9.0（线上多 `avgHeartRate`/`groundContactTime`/`maxHeartRate`/ `restHeartRate`/`totalDescent`/`verticalOscillation`/`vo2max`；`totalTime`/`selDistance` 线上是 float，`canAppeal` 是 int）。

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


