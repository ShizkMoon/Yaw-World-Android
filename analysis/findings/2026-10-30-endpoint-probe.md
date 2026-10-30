# 2026-10-30 极简客户端 P0 端点探针（原始证据）

设备 `0586D49041A00540`，Android 17（sdk 37），包 `com.campusrun.client.debug`
（versionName `0.2.0-live-debug`，versionCode 1），探针线程 `EndpointProbe`。
坐标、token、uid、DeviceId、nonce 一律打码；打码规则和产物原文见
[`analysis/findings/2026-10-30-endpoint-probe.md`](2026-10-30-endpoint-probe.md)。

**结论：本轮 P0 实测被服务端会话鉴权阻塞（HTTP 401），只有"路由是否存在"这一维度取得了真信号。**

---

## 0. 时间线与产物

| 时间（CST） | 动作 | 结果 |
| --- | --- | --- |
| 03:26 | 用 `build-with-sdk.sh` 重建并安装带 `EndpointProbe` 的 debug 包 | 安装成功，`shared_prefs/session_store.xml` 保留 |
| 03:27:03 | 第一轮 6 个 P0（home / campusid / student class / records / semester / zone） | 5×401，1×404 |
| 03:27–03:29 | autologin.json 自动重登：`checkGeeUse → data=false`，弹出 GeeTest，无 token |
| 03:29 | 重新登录失败，但旧 session 仍在；切换 salt 变体 | 全部 401 |
| 03:32 | header 变体矩阵（no-tokenSign / 自定义 CustomDeviceId / uid=-1 / fallback salt） | 全部 401，响应体完全相同 |
| 03:51 | 路由存在性矩阵（7 条 + 1 条故意不存在的对照） | 见 §2 |

产物（设备）：`/sdcard/Android/data/com.campusrun.client.debug/files/probe-out/<yyyyMMdd-HHmmss>/`。
本地副本：`.probe/out/first/`（03:27 首轮）、`.probe/out/route/`（03:51 路由矩阵）。

---

## 1. 环境（`00-environment.http.txt` 原文摘录）

```text
time=20261030-032703
device=Xiaomi 25032RP42C
android=17 (sdk 37)
package=com.campusrun.client.debug version=0.2.0-live-debug
apkSha256=3915dc6ed65d82d3df77ebde9444d9f14fc76458f9b201c7fab6dd37e6afd115
baseUrl=https://run.gxapp.iydsj.com/
dryRun=false
session=uid=14*** account=15*** school=广东*** <校区> server=https://run.gxapp.iydsj.com tokenLen=36
whiteboxReady=true
cases=6
```

`whiteboxReady=true` 表示易盾 `headerSign` 已经在客户端内生成（`NeteaseCipher` 自检通过），
所以本轮的失败**不是** `headerSign` 缺失。

---

## 2. 关键实测：受保护接口全部 401

### 2.1 统一的 401 响应体（`01-home_base` / `02-campus_id` / `03-student_class` /
`04-run_history` / `05-semester_summary` 五条完全同构）

```http
HTTP/1.1 401 Authorization Required
content-type: application/json;charset=UTF-8

{"timestamp":1793302022984,"status":401,"error":"Unauthorized",
 "exception":"com.iydsj.server.campusapi.exception.ClientParameterException",
 "message":"token有误或缓存中token不存在",
 "path":"/api/v76/user/homePageBaseUserInfo"}
```

`path` 字段回显的是**请求里真实发出的路径**，说明请求确实路由到了对应的 handler，
只是鉴权失败。这是"路由存在 + token 失效"的最强证据形态。

### 2.2 请求头（`01-home_base`，打码后）

```text
GET https://run.gxapp.iydsj.com/api/v76/user/homePageBaseUserInfo?uid=14689001
Accept: application/json
Content-Type: application/json
DeviceId: 8cb0***6ce (len=32)
appVersion: 7.3.93
headerSign: <len=1548>
nonce: 08aa***5b1 (len=36)
osType: 0
osVersion: 17
timeStamp: 1793302023519
token: 8a5e***a7c (len=36)
tokenSign: 6561***b1a (len=32)
uid: 14***
```

与 `docs/15-native-salt-and-headersign.md` §318-346 记录的官方 header 集合逐项一致。

### 2.3 header 变体矩阵（03:32，每次冷启动一个变体）

每条都是 `GET api/v76/user/homePageBaseUserInfo?uid=14689001`，只有下表一项不同：

| # | 变体 | 结果 | 说明 |
| --- | --- | --- | --- |
| 1 | baseline（`tokenSalt=native`） | 401 len=215 | 基准 |
| 2 | `tokenSign` 置空 | 401 len=215 | salt 算法不是判据 |
| 3 | 自定义 `CustomDeviceId=abcdef0123456789` | 401 len=215 | 设备绑定不是判据 |
| 4 | `uid=-1` | 401 len=215 | 只改 header uid 也不改变结果 |
| 5 | `tokenSalt=fallback`（`&wh2016_swcampus`） | 401 len=215 | 双 salt 都不是判据 |

> 结论已排除的本地因素：`headerSign` 缺失、`tokenSign` salt 选择、`DeviceId`/`CustomDeviceId`
> 差异、header `uid` 与 token 不一致。剩下的唯一解释是**这份 token 本身在服务端已失效**
> （缓存里没有它），或者账号在别处被踢下线。

### 2.4 补充观察：`v55/university/campusid` 用空 body 也进了鉴权

```text
02-campus_id  POST /api/v55/university/campusid  body={}  ->  401 len=209
```

该接口的 body 在官方客户端里是 `{unid,campusid,name,nickname}`（`BindAccountActivity.java:290-296`），
空 body 依然先过鉴权，说明网关顺序是 **token 校验先于 body 参数校验**。

---

## 3. 路由存在性矩阵（03:51）

用"故意不存在的路径"做对照，区分 **404 = 网关没有这条路由** 与 **401 = 路由存在但鉴权失败**。

| # | 方法 | 路径 | 状态 | 响应 `message` | 判定 |
| --- | --- | --- | --- | --- | --- |
| 1 | POST | `/api/v560/running/campusZoneList` | **404** | No message available | **路由不存在** |
| 2 | GET | `/api/v560/running/campusZoneList` | **404** | No message available | 路由不存在（方法无关） |
| 3 | POST | `/api/v560/get/destinationRun/points` | **404** | No message available | **路由不存在** |
| 4 | POST | `/api/v560/get/1/distance/2` | **401** | token有误或缓存中token不存在 | **路由存在** |
| 5 | POST | `/api/v560/1/get/five/points` | **401** | token有误或缓存中token不存在 | **路由存在** |
| 6 | GET | `/api/v61101/campus/zonelist?unid=1` | **401** | token有误或缓存中token不存在 | **路由存在** |
| 7 | POST | `/api/v1/getGeoFenceForRun` | **401** | token有误或缓存中token不存在 | **路由存在** |
| 8 | POST | `/api/v99999/does/not/exist`（对照） | **404** | No message available | 对照组，符合预期 |

404 原文（`01-v560_zone_post`）：

```json
{"timestamp":1793303493830,"status":404,"error":"Not Found","message":"No message available","path":"/api/v560/running/campusZoneList"}
```

404 原文（`03-v560_dest_points`）：

```json
{"timestamp":1793303494125,"status":404,"error":"Not Found","message":"No message available","path":"/api/v560/get/destinationRun/points"}
```

401 原文（`04-v560_distance`）：

```json
{"timestamp":1793303494248,"status":401,"error":"Unauthorized","exception":"com.iydsj.server.campusapi.exception.ClientParameterException","message":"token有误或缓存中token不存在","path":"/api/v560/get/1/distance/2"}
```

### 3.1 这条发现说明什么

`v560` 命名空间在 `run.gxapp.iydsj.com` 上是**混合存在**的：
`/api/v560/{roomId}/get/five/points`、`/api/v560/get/{key}/distance/{distance}` 有路由，
而 `/api/v560/running/campusZoneList`、`/api/v560/get/destinationRun/points` 没有。
后者可能只在小程序/另一个网关版本里上线（`h5.gxapp.iydsj.com` 或未部署），也可能已经下线。
客户端 `CampusZoneRepository` / `CheckpointRepository` 现在指向 `run` host 的 `campusZoneList`，
**按实测必然 404**。

补充两条静态佐证（`docs/16` §0.5 / §2.1 有完整推导）：

- `CommonApiManager$getCampusZoneList$1` 调的是 `getCommonServer()`（run host），
  客户端里**不存在**指向 h5/discovery 的第二条通道，所以「换 host 就好」这个假设不成立。
- `CommonApiManager.OooOooo`（`:176`，即 campusZoneList 的入口）在 manager 之外**零调用点**，
  `NearBySchoolBean` 也不在提取出的 dex 里 —— 这条接口在本版本里既没有后端路由也没有前端调用。

另外注意 `v560/{roomId}/get/five/points` 虽然路由存在，但客户端里是**死代码**
（`CommonApiManager$getDueRunFivePoint$1` 从未被实例化，顺序跑 `type=2` 走的是
`get/{key}/distance/{distance}`），不要把它当成「顺序跑实际走的接口」。

---

## 4. 未取得的数据（明确不编造）

以下 P0 响应结构本轮**没有**真实样本，`docs/16` 里一律标 `unconfirmed`：

- `homePageBaseUserInfo` / `recordssummary/semester` / `university/campusid` 的 `data` 对象
- `student/get/class` 的 `teacherResModels` / `classResModels` 真实字段
- `choose/class` / `cancel/class` 的请求字段与返回
- `runnings/records` 分页字段、`get_one_record` 详情字段
- `campusZoneList` / `destinationRun/points` 的点位与多边形字段
- `get/{key}/distance/{distance}` / `{roomId}/get/five/points` 的 `PointAndPrize` 字段

已知的单位/坐标系线索来自纯静态分析，不是实测：

- `docs/17` 与 `analysis/findings/2026-10-30-location-raw.md`：业务定位统一用高德 GCJ-02；
  `FivePoint` 同时携带 `lat/lon`（GCJ-02）与 `bLat/bLon`（BD-09 兼容字段）。
- `run-record-raw.md`：`totalDis` 直接当米用、`totalTime` 当秒用。
- 以上都**没有**经过服务端响应验证。
