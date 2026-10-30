# 定位与跑步校验：契约还原 + 客户端「定位」模块

日期：2026-10-30。对象：`com.zjwh.android_wh_physicalfitness` 7.3.93 (407)。
范围：**只读静态分析 + 契约还原**。本文不含真实账号、token、车牌级坐标；
坐标样例见 [`analysis/findings/2026-10-30-location.md`](../analysis/findings/2026-10-30-location.md)（已打码）。
原始证据见 [`analysis/findings/2026-10-30-location-raw.md`](../analysis/findings/2026-10-30-location-raw.md)
与 [`analysis/findings/2026-10-30-run-record-raw.md`](../analysis/findings/2026-10-30-run-record-raw.md)。

证据等级（沿用 docs/14 的口径）：

- **confirmed**：反编译产物 / Manifest / 字符串表直接可见，本文给出文件:行号。
- **likely**：静态代码支持，但服务端实现未取得。
- **unconfirmed**：客户端没有答案，必须抓包或服务端确认。

基线：

| 项 | 值 |
| --- | --- |
| 业务 dex | `analysis/dump/business.dex` → `analysis/jadx-business/sources/` |
| 字符串表 | `analysis/strings/classes.strings.txt`（含运行期 dump 的业务类名/字段名） |
| Dart 侧 | `analysis/dump/blutter/asm/sportworld_flutter/` |
| 客户端 | `client/`（Kotlin + Compose MD3，零第三方 SDK） |
| 真机 | `0586D49041A00540`，Android 17 / 25032RP42C |

---

## 0. 结论速览

| 问题 | 结论 | 等级 |
| --- | --- | --- |
| 用哪家定位 SDK | **只有高德 AMap**；`com/amap/api` 命中 1665 次，`com/baidu/location` 0 次，无 GMS/腾讯/华为定位 | confirmed |
| 业务代码是否直接用 `LocationManager` | 否。唯一涉及系统定位的是 `core/o00Oo0.java` 对 `ILocationManager` 的 Binder 代理，**只打日志不篡改** | confirmed |
| 坐标系 | 主坐标 **GCJ-02**；BD-09 只是 `SWLatLng.bLat/bLon` 兼容位，跑步链路恒 `-1.0`；WGS-84 只有常量名 | confirmed |
| App 有没有手写火星坐标公式 | **没有**。`6378245` / `0.00669342162296594323` / `3.14159265358979324` 在反编译源码与字符串中均 0 命中（本轮已复验） | confirmed |
| 坐标在哪几个请求里 | 明文只有五分点：`POST /api/v560/get/{key}/distance/{distance}` 的 `longitude/latitude`（GCJ-02）。全量轨迹走 OBS `run_data`（gzip+Base64） | confirmed |
| 轨迹为什么在正文里看不到 | `UploadFormatEntity.allLocJson` 被显式置 `""`；轨迹 JSON 写本地文件后经 `gzip → Base64(NO_WRAP)` 塞进 `run_data`，`PUT text/plain` 到 OBS | confirmed |
| `signRunRecord2` 是什么 | 纯 MD5（不是 HMAC）：排序后的 `k=v&k=v` 末尾贴 `getSecretKey(5)` 再取小写 hex。**只签「非空且非 signature」的键**，且只写 `signature` 一个字段 | confirmed（算法）/ unconfirmed（键集合） |
| 模拟定位怎么处理 | 跑步链路 AMap `setMockEnable(true)`——**照收不丢**，靠 `mockGpsStrategy/mockGpsProbability/disToRealLocation` 标记后交服务端；地图/选点链路 `setMockEnable(false)` | confirmed |
| 服务端反作弊怎么查 | `POST api/v670/runnings/hardware/antCheating/details`，body 只有 `rrid`，**不上传坐标** | confirmed |
| `UploadFormatEntity` 字段集合 | `method_ids 4033–4094`：**16 getter + 45 setter**（`setSegmentJson` 一次写 3 个 → 约 47 属性），集合本身是全的 | confirmed（属性）/ unconfirmed（JSON 键名） |
| 客户端先判的硬门槛 | 距离 `validDis >= selDistance`（默认 2000 m）、时长、配速带、步频带、终点 ≤25 m、3 天时效；阈值由 `api/v70103/runModePolicy` 下发 | confirmed（逻辑）/ unconfirmed（服务端阈值） |
| 逐点状态机 | `MyLocation.type`：`-1` 无效、`3` 出围栏、`7` >500 m/s 跳点、`5/6` 起终点、`8/9` 恢复 | confirmed |
| `api/v70380*` | 仅 `datapoint` 域一条 alipay auth，**与跑步上传无关** | confirmed |

---

## 1. 定位栈

### 1.1 SDK 与原生库

```text
lib/arm64-v8a/libAMapSDK_NAVI_v10_0_700.so   (39.0 MB, 高德 3D 地图 10.0.700)
lib/armeabi-v7a/libAMapSDK_NAVI_v10_0_700.so
```

引用计数（`classes.strings.txt`）：`com/amap/api` **1665**、`com/baidu/location` **0**、
`com/tencent/map/geolocation` **0**、`com/google/android/gms/location` **0**、
`com/huawei/hms/location` **6**（仅广告 SDK 的类名清单里出现，业务未 import）。
本轮复验：`grep -c "com/amap/api"` = 1665，`grep -c "com/baidu/location"` = 0。

### 1.2 三条定位链路的参数不同

| 链路 | 类 | 模式 | 间隔 | mock |
| --- | --- | --- | --- | --- |
| **跑步** | `p011o00Ooooo/o000O0Oo`（`BaseLocationManager`） | `Hight_Accuracy` + `gpsFirst` + `setWifiScan(true)` + `setLocationCacheEnable(false)` | `setInterval(5000)` | **`setMockEnable(true)`** |
| 地图/选点 | `com/zjwh/map/gaode/Oooo0` | 默认 | 单次 | `setMockEnable(false)` |
| 单次/逆地理 | `com/zjwh/map/gaode/OooO` | `Battery_Saving` + `setOnceLocation(true)` | — | `setMockEnable(false)` |

跑步链路回调里的过滤（`o000O0Oo.java:55`）：

```java
if (aMapLocation.getLatitude() < 1.0d || aMapLocation.getLongitude() < 1.0d) return;
```

即"纬度 < 1"被当作"未填充"的哨兵——和 `o00O0O.OooO0Oo(SWLatLng, Context)` 的
`if (gLat < 1.0 || gLon < 1.0) 用百度坐标反算` 是同一套约定。

### 1.3 坐标实体

`com/zjwh/sw/map/entity/SWLatLng.java`（全文可读）：`gLat/gLon`（GCJ-02）+ `bLat/bLon`（BD-09），
构造参数序是 `(gLat, gLon, bLat, bLon)`。`SWFixedPoint` 继承它，构造时把
`(fivePoint.lat, fivePoint.lon, fivePoint.glat, fivePoint.glon)` 传成 `super(d3, d4, d, d2)`
——注意两两错位，`FivePoint.lat/lon` 是**百度系**。

唯一的转换代码（`com/zjwh/map/gaode/o00O0O.java:29`）委托 AMap `CoordinateConverter`
（`CoordType.BAIDU` → GCJ-02），App 自身不含椭球参数。

### 1.4 `LocationData`：21 个字段

类 `p011o00Ooooo/o000O00O`，`toString` 的顺序即构造参数顺序：

```text
LocationData(count, gLat, gLng, getTime, locType, radius, isGPSLocation,
             bdAltitude, bdDirection, bdGpsStatus, bdSpeed, bLat, bLng,
             userIndoorState, provider, mockGpsStrategy, realAddress,
             locationId, coorType, mockGpsProbability, disToRealLocation)
```

跑步链路的实参里 `bLat = bLng = -1.0`、`mockGpsStrategy = 1`、`mockGpsProbability = 0`、
`disToRealLocation = 0.0` 全是字面量（`o000O0Oo.java:80`）。`coorType` 取
`aMapLocation.getCoordType().toLowerCase()`，随点位一起上报——**服务端能据此判断客户端坐标是
GCJ-02 还是别的**。

### 1.5 围栏在本机过滤

`mvi/sport/model/RunStartViewModel.java:237`：

```java
boolean z = this.mFences.isEmpty() || isInFences(this.mFences, sWLatLng.OooO0OO(), sWLatLng.OooO0Oo());
```

`isInFences(ArrayList<ArrayList<SWLatLng>>, lat, lon)`（`:618`）是射线法，**用 GCJ 坐标**
（`OooO0OO/OooO0Oo`）。围栏数据来自 `POST api/v1/getGeoFenceForRun`，请求体**只有
`geoFenceUpdateTime`，不含客户端坐标**。

---

## 2. 跑步校验

### 2.1 点级校验：native 判定，Java 只看结果

`RunStartViewModel.java:228` / `RunFreeStartViewModel.java:205`：

```java
zIsValidPoint = SportJniUtils.isValidPoint(bdGpsStatus, bdSpeed, count, radius, isGPSLocation, isEquals(sWLatLng))
                && isGPSLocation;   // 强制跑模式下还要求 isGPSLocation
```

`isValidPoint` 的实现不在 Java 层（`libswsport.so`）。**参数含义（按官方客户端传参推断）**：
`bdGpsStatus` 卫星数、`bdSpeed` 速度、`count` 序号、`radius` 精度半径、`isGPSLocation` 是否 GPS、
`isEquals` 是否与上一点重合。具体阈值**无法从静态分析确认**（unconfirmed）——这也正是
客户端定位模块只做"质量分级 + 明确告知"，不做"合格判定"的原因。

### 2.2 五分点：唯一的明文坐标请求

```http
POST /api/v560/get/{key}/distance/{distance}     (key = 1)
longitude=<GCJ-02>, latitude=<GCJ-02>, selectedUnid, uuid, runec, runAreaId, sign
```

构造点 `net/CommonApiManager$requestFivePoint$1.java:77-83`；坐标取自
`mValidLatLng.getgLng()/getgLat()`（`RunSequenceStartViewModel.java:227-230`）。

`sign = Utils.OooO0Oo(url)`（`core/Utils.java:248-259`）：

```java
return o00O00O.OooO0o(("https://run.gxapp.iydsj.com" + url).replace("https", "http"),
                      SportJniUtils.getSecretKey(5));
// OooO0o(str, salt) == MD5(str + salt)，去掉 "https" 的 "s" 再签
```

同构接口：`POST api/v560/{roomId}/get/five/points`、`POST api/v560/get/destinationRun/points`
（仅指客户端请求形状相同；destinationRun/points 线上 404，见 §3.3）。

### 2.3 轨迹上传：`run_data`

```text
Gson(List<MyLocation>)            → LocJsonEntity(false, json)      BaseRunPImpl.java:1460-1475
  → UploadFormatEntity.allLocJson = ""                               ★ 正文不带轨迹
  → 写本地文件 {uuid}                                                 BaseRunPImpl.java:1533-1537
  → 读回 → GZIP → Base64(NO_WRAP)                                    core/o0OO00O.java:22-68
  → PUT https://iydsj-hbase-hot.obs.cn-east-3.myhuaweicloud.com/<type>/<startTime>/<uuid>.json
        Content-Type: text/plain                                      ObsClient$uploadStartTimeRunData$2.java:66-68,151-160
```

OBS 请求体（外层 fastjson 明文，每个值单独 gzip+Base64）：

| 键 | 内容 | 行 |
| --- | --- | --- |
| `rrid` / `uid` / `uuid` | 记录 id / 用户 id / 记录 uuid | `o0OO00O.java:86,89,92` |
| **`run_data`** | **全量轨迹 `LocJsonEntity`** | `:108` |
| `step_freq_json` / `speed_json` | 步频 / 配速 | `:111,114` |
| `segment_json` / `fixed_point_json` | 分段 / 定点 | `:127,130` |
| `runFaceCheck` / `extension_json` / `laps_json` | 人脸核验 / 扩展 / 圈次 | `:143,157,169` |

签名 URL 来自 `POST api/obs/temporary/url`（`net/CommonServer.java:473`）。
`RunDataEntity.getType()` 含 `"run"` 时走完整 payload，否则走轻量 payload（只有 `uid/uuid/step_json`）。

**给抓包/复核的人**：想看坐标，先 Base64 解码 `run_data` 再 gunzip，得到的是
`LocJsonEntity` 的 JSON，里面 `gLat/gLng/lat/lng/mp/dtr/coorType` 逐点位。

### 2.4 `signRunRecord2`

`core/HttpUtil.java:220`：

```java
Map map = new UploadSignEntity(uploadFormatEntity).OooO00o();
if (z) map.put("roomId", uploadFormatEntity.getRoomId());      // z = sportType == 3
uploadFormatEntity.setSignature(o00O00O.OooO(map));            // ★ 直接写 signature
```

`o00O00O.OooO(map)` = `OooO0o0(map, getSecretKey(5))` = `OooO0O0(OooOO0(map), salt)`：

1. `OooOO0(map)`：丢掉 `null` 值与键名 `signature`（`equalsIgnoreCase`），其余保留；
2. `OooO0O0(map, salt)`：键名按 `compareToIgnoreCase` 排序，拼 `k=v&k=v`，**末尾直接贴 salt**
   （无分隔符）；
3. `OooO0OO(str)`：`MessageDigest("MD5")` over `str.getBytes("UTF-8")`，逐字节 `& 0xff`，
   `<16` 补前导 `0`，`Integer.toHexString` → **小写 32 位 hex**。

三个入口的差别（`core/HttpUtil.java:192/204/220`，逐行核对）：

| 方法 | 写入实体 | 值 |
| --- | --- | --- |
| `signRunRecord(e, z)` | `originalSign` **和** `signature` | `originalSign = MD5(排序串)`，**无 salt**；`signature = MD5(排序串 + salt)` |
| **`signRunRecord2(e, z)`** | **只写 `signature`** | 同上带 salt 那个 |
| `signExerciseRunRecord(e)` | 只写 `signature` | 同上（`UploadExerciseSignEntity` 取键） |

**两个签名值不同**——`originalSign` 是明文兜底串，`signature` 才是带盐摘要。
`signRunRecord` 会在 `setOriginalSign`/`setSignature` 之后把实体整体 Gson 序列化成 body，
所以服务端两个字段都收得到。

`salt = SportJniUtils.getSecretKey(5)`，值见
[`docs/15-native-salt-and-headersign.md`](15-native-salt-and-headersign.md)；
摘要前那段 `toCharArray()` 循环是死代码，真正参与摘要的只有 `getBytes("UTF-8")`。

**`roomId` 只在 `sportType == 3` 时进签名字典**（`BaseRunPImpl.java:377`、
`BaseDueRunPImpl.java:351`）；但自动补传路径 `RunUploadHelper.java:503` 传的是常量 `false`
——**同一条记录经两条路径上传，签名输入可能不同**。这是原版的坑，不是我们能修的东西。

**重签兜底**：`BaseRunPImpl.java:373-378`，服务端回 `"验证签名失败"` 时重新调
`signRunRecord2`，再把结果发给 `POST api/runnings/upload/originalSign`，body 只有
`{uuid, originalSign}`（`CommonServer.java:720`）。注意传进去的值是**本地重算的 `signature`**
（带盐），字段名叫 `originalSign` 却是带盐值——命名和行为不一致，按代码为准。

**键集合 = unconfirmed**：`UploadSignEntity` 的类体不在 jadx 产物里（`entity/` 目录未导出），
只有描述符 `Lcom/zjwh/android_wh_physicalfitness/entity/UploadSignEntity;`
（`classes.strings.txt:461851,523709`），所以**无法离线复算 `signature`**。

### 2.5 `api/v70260/runnings/save/record`

声明：`net/CommonServer.java:602`，返回 `BasicBean<GetDrawChanceBean>`（注意不是记录详情）。
`sportType == 5`（室内）分流到 `POST api/v68/indoor/save/record`（`:598`）。

`UploadFormatEntity` = `business.dex` 的 `method_ids 4033–4094`：1 构造 + **16 getter + 45 setter**
（`setSegmentJson` 一次写 3 个字段，实际约 47 个属性）——**这就是字段全量**，不是抽样。

getter 只覆盖 16 个属性：`complete/faceCheck/fivePointJson/minSteps/policy/roomId/selRunTime/
speed/sportType/startTime/status/totalDis/totalSteps/totalTime/uid/uuid`。
**`getSpeed()` 返回 `long`，`setSpeed()` 收 `double`**——同一个字段的读写类型不一致，Gson 回读会截断。
这是原版实体的既有缺陷，记录在案。

45 个 setter 及其上传取值（详表见
[`2026-10-30-run-record-raw.md` §2.2](../analysis/findings/2026-10-30-run-record-raw.md)）：

| 组 | setter | 要点 |
| --- | --- | --- |
| 记录标识 | `uuid` `uid` `sportType` `themeId` `selectedUnid` `roomId` `policy` `goalId` | `sportType` 见下表；`roomId` 仅 `sportType==3` 参与签名 |
| 距离/时长 | `totalDis` `validDis` `totalTime` `validTime` `selDistance` `selRunTime` | 距离 int（米）、时长 long（秒）；`setValidTime/totalTime` 同值 |
| 配速/步频 | `speed` `avgStepFreq` `stepsPerTenSec` `speedPerTenSec` `totalSteps` | **`speed` 单位是「秒/1000 米」**，不是 m/s；两个 `*PerTenSec` **恒传空数组** |
| 功率/爬升 | `totalAscent` `avgPower` `calorie` | `avgPower = weight*1.1*60/pace/3.6`（W） |
| 时间 | `startTime` `stopTime` | ms 时间戳 |
| 文字/上下文 | `address` `status` `unauthorized` `complete` `unCompleteReason` `faceCheck` `geeToken` `errorCode` | `complete` 恒 `true`、`unCompleteReason` 上传时恒 `0` |
| 结构化 | `fivePointJson` `segmentJson` `allLocJson` | `allLocJson` **恒空串**；`segmentJson` 一次写 3 个属性 |
| 签名 | `signature` `originalSign` | 由 `signRunRecord` 写回 |
| 仅历史/重传 | `isUpload` `prizeName` `recordUrl` `more` `latitude` `longitude` `minSteps` `maxRunTime` | 实时路径从不调用（全 dex `invoke-*` 扫描） |

`sportType` 可证取值：`1` 计分跑、`3` 约定终点/房间跑、`4` 自由跑、`5` 室内、`6` 自由跑变体（likely）；
`2` 未出现。

**仍然 unconfirmed 的是 JSON 键名**：类体被剥，Gson 默认字段名与 `@SerializedName` 都看不到。
上面 45 个 setter 里只有一部分能在字符串池里找到同名字符串（`allLocJson`、`fivePointJson`、
`segmentJson`、`speedPerTenSec`、`unCompleteReason`、`selRunTime`、`validDis` 等），
`faceCheck`、`sportType`、`validTime` 是 0 命中。**不要把 setter 名当 JSON 键用。**

---

## 3. 服务端约束与反作弊

### 3.1 客户端先判的门槛（服务端阈值本地拿不到）

| 约束 | 客户端实现 | 默认值 | 等级 |
| --- | --- | --- | --- |
| 最小距离 | `validDis >= selDistance` / `totalDis` | `RunRuleModel` 下发，缺省 **2000 m** | confirmed（逻辑）/ unconfirmed（服务端） |
| 最小时长 | `totalTime >= selMinRunTime` | `rule.OooO0oO()`；自由跑 30 s | confirmed（逻辑）/ unconfirmed（默认常量） |
| 配速带 | `speed < top → 过快`，`> bottom → 过慢` | `rule` 下发；<=0 时回落 `o00OoO0o` 常量（类未反编译） | confirmed（逻辑）/ unconfirmed（默认） |
| 步频带 | `avgStep` 与 `stepTop/stepBottom` 比 | 同上 | confirmed（逻辑）/ unconfirmed（默认） |
| 配速单位 | **秒/1000 m** | <250 才格式化成 `4'10"` | confirmed |
| 终点判定 | `distance(cur, end) <= 25.0 m` | 25 m | confirmed |
| 上传时效 | `stopTime` 距今 `<= 3 天` | 259200000 ms | confirmed |
| 重复记录 | 服务端 `10304` | 视为已上传 | confirmed（错误码语义 likely） |

分模式完成条件：随机点 `距离 && 必经点打卡 && 普通点 >= 2 && 时长`；顺序跑 `距离 && 顺序完成 && 时长`
（未完 `mStatus=9`）；约定终点 `距离 && 距终点 <= 25 m && 时长`。

### 3.2 逐点状态机 `MyLocation.type`

`core/sport/OooOOO0.java:566` 的 `Oooo(本段距离, 本段配速, SWLatLng)`：

| type | 条件 | 含义 |
| --- | --- | --- |
| `-1` | `isValidPoint(...) == false` | **无效点，不入库不入轨迹** |
| `0` | 正常 | 有效点 |
| `3` | 围栏存在且点在围栏外 | **跑出围栏，不计 validDis** |
| `7` | 配速 `< 2.0`（即 `> 500 m/s`） | **异常跳点，疑似作弊/漂移** |
| `8` / `9` | 暂停/后台恢复（未拉活 / 拉活） | 恢复标记 |
| `5` / `6` | 起点 / 暂停结束收尾点 | 轨迹重建时跳过 `-1`，`5` 额外画成起点图标 |

`type` 是**服务端可能重算也可能信任**的字段（unconfirmed）。第三方客户端若要复刻，
只能照抄这套分类，不能反过来推出"服务端会放过哪些点"。

### 3.3 相关端点

| 端点 | 作用 | 坐标入参 | 等级 |
| --- | --- | --- | --- |
| `api/v560/running/campusZoneList` | 校园区列表（`BasicBean<List<NearBySchoolBean>>`） | 未找到 | **`absent`（线上 404，与伪造路径逐字节同构；替代入口 `GET api/v61101/campus/zonelist`，只有 `name/unid/allowChange`、无多边形）** |
| `api/v560/get/destinationRun/points` | 定点跑目标点（`BasicBean<PointAndPrize>`） | **GCJ `longitude/latitude` 明文** | **`absent`（线上不存在：带真 token + 真 `sign` 复现 404 + 8 变体地址族扫描；`2026-10-30-run-points-probe-authed.md` §B/§C）** |
| `api/v560/{roomId}/get/five/points` | 房间赛点位 | 同上 | **`business-error`（路由存在，200 但业务拒绝：`roomId` 必须是真实房间 id，喂校区 id 得 10601、喂 `1` 得 -10000 NPE；`2026-10-30-run-points-probe-authed.md` §B.2）** |
| `api/v1/getGeoFenceForRun` | 围栏多边形 | **只有 `geoFenceUpdateTime`** | confirmed |
| `api/v70103/runModePolicy` | 跑法规则下发（`runMode/ruleUpdateTime/geoFenceUpdateTime/selectUnid/operateType`） | **无坐标** | confirmed |
| `api/v670/runnings/hardware/antCheating/details` | 反作弊结论（`AntCheatingDetailsEntity`） | **只有 `rrid`** | confirmed |
| `api/runnings/upload/originalSign` | 签名兜底 `{uuid, originalSign}` | 无坐标 | confirmed |
| `api/runnings/photos/v70320/save` | 跑步照片 | `glon/glat`（GCJ） | confirmed |
| `api/v1/obs/error` | OBS 上传失败上报 | 无 | confirmed |
| `api/obs/temporary/url` | OBS 临时签名 URL | 无 | confirmed |
| `api/v61101/campus/zonelist`（GET） | 校区列表的另一入口 | 无 | confirmed |
| `api/v70380*` | 全 dex 只有 `datapoint` 域下一条 `/api/v70380/run/alipay/auth` | — | confirmed（**与上传无关**） |

> 跑步会话的完整契约（`type 1/2/3` 分派、`distance/{d}`、`v70103/runModePolicy`、上传链）在
> [`docs/25`](25-run-session-contract.md)；本文只管定位与围栏，端点表只保留与坐标/围栏直接相关的那几条。

模拟定位的**判定位置**是三个悬空点（都属于 unconfirmed）：

1. `mockGpsStrategy` 恒为字面量 `1`（`o000O0Oo.java:80`），无分支赋其他值；
2. `MyLocation.mp`（↔`mockGpsProbability`，String 型）的原始写入点未找到，只有拷贝链；
3. `dtr`（↔`disToRealLocation` 的 double）只有 `setDtr` 一处写入。

`mvi/sport/BaseDueRunPImpl.java:114-123` 残留了 `UPLOAD_TYPE_MOCK = 1 / UPLOAD_TYPE_HOOK = 2 /
UPLOAD_TYPE_VIRTUAL = 3`，但**三个常量全仓 0 处引用**——很可能是被裁掉的旧逻辑。

对第三方客户端的含义：**客户端自己无法判定"合格"，只能如实标记**。我们的实现照此办理
（§4.3），不复制那三个常量去"伪造清白"。

---

## 4. 客户端实现

目录：`client/app/src/main/java/com/campusrun/client/`。

### 4.1 数据层 `data/location/`

| 文件 | 职责 | 关键点 |
| --- | --- | --- |
| `GeoPoint.kt` | 坐标值 | **带坐标系标签**（`WGS84/GCJ02/BD09`），不可能被静默误用 |
| `GeoMath.kt` | 与基准无关的几何 | haversine、方位角、射线法点在多边形内、点到边/线段距离、轨迹长度 |
| `CoordinateTransforms.kt` | GCJ-02 / BD-09 转换 | Krasovsky 1940（`A=6378245.0`, `EE=0.00669342162296594323`），反算迭代 3 次 |
| `LocationFix.kt` | 单次定位结果 + 状态机 | `isMock`、`satellites`、`isStale`、`isCoarse`；`LocationState`/`LocationPermission` |
| `LocationSafety.kt` | 点位可信度分级 | `GOOD/WEAK/COARSE/STALE/MOCK` + `mockGpsStrategy/Probability/disToRealLocation` 镜像 |
| `CampusZone.kt` | 校园区/打卡点 + 匹配 | `ZoneMatch.Inside/Outside/NoZones/NoFix`；超出校园尺度不显示步行提示 |
| `LocationProvider.kt` | `LocationSource`/`PermissionGate` 抽象 + `DefaultLocationProvider` | 权限、系统开关、lastKnown（≤120 s）三级回退 |
| `AndroidLocationSource.kt` | 平台实现 | `LocationManager`，**不引 play-services-location**；GPS 1 Hz；`GnssStatus` 取卫星数 |
| `CampusZoneRepository.kt` | 校园区数据 | `RemoteCampusZoneRepository`（真机、走登录态）/ `AssetCampusZoneRepository`（演示） |

**给原版做对照的三个点**：

1. **坐标系**：平台给 WGS-84，`LocationFix.gcj02` 转成 GCJ-02 后再和校园区比——和原版
   `gLat/gLng` 的口径一致。`CampusZone` 构造时 `require(boundary.all { it.system == GCJ02 })`，
   混进 WGS 多边形会直接抛异常而不是算错。
2. **模拟定位**：`Location.isMock`（API 31+）/ `isFromMockProvider`（<31），命中即红色告警
   "本次跑步不会被计入有效成绩"。**只告警不阻断**——原版跑步链路同样 `setMockEnable(true)`
   照收点位，判定权在服务端。
3. **不做合格判定**：`SportJniUtils.isValidPoint` 的阈值在 native，我们拿不到，所以客户端只说
   "这个点可信到什么程度"，不说"这个跑有效"。

### 4.2 UI 层 `ui/location/`

`LocationCard(viewModel)` 挂在校园跑页（`RunScreen` 的 LazyColumn 第一屏），复用现有 MD3
组件（`StatusPill`/`HorizontalStats`/`Hairline`），状态机：

| 状态 | 展示 |
| --- | --- |
| `Idle/PermissionMissing` | "允许定位"按钮（`RequestMultiplePermissions`，FINE+COARSE 一起要） |
| `ServiceDisabled` | "打开系统定位设置"（深链 `ACTION_LOCATION_SOURCE_SETTINGS`） |
| `Acquiring` | 进度条 + "走到室外会更快" |
| `Active` | 坐标（5 位小数，GCJ-02）、精度/来源/更新/卫星、可信度告警、校园区匹配 |
| `Failed` | 原因原文（例如"当前只有大致定位权限，无法获取 GPS 轨迹"） |

生命周期：`ON_RESUME` 重新读权限并 `refresh()`；离开页面 `onCleared()` 取消订阅——
Manifest 只申请前台定位，**不申请 `ACCESS_BACKGROUND_LOCATION`**。

真实设备复验：把临时 `files/zones.json` 推到 debug 包外部目录（构造一个包住真实定位点的
"测试校区"），截图 `client/build/device-test/location-inside-zone.png`；删除后再截
`location-outside-zone.png`。两张都肉眼确认过，后者暴露出一个真 bug：1091 km 外仍打印
"往东北方向走约 12999 分钟"，已加 `walkingHint`（>5 km 返回 null）与
`MAX_CHECKPOINT_DISPLAY_METERS` 修掉。

### 4.3 与原版的对照表

| 项 | 原版 | 客户端 | 差异理由 |
| --- | --- | --- | --- |
| 定位源 | AMap SDK（native） | `LocationManager` + `GnssStatus` | 零第三方 SDK 是硬约束；GPS/网络 provider 足够 |
| 坐标系 | GCJ-02（SDK 内部转） | GCJ-02（`CoordinateTransforms` 自实现，已用 Python 对拍） | 不能引 AMap Java SDK |
| 采样 | 5 s 间隔 | 1 s、0 距离（轨迹由上层滤波） | 只读展示，不做轨迹上送 |
| mock | `setMockEnable(true)`，标记字段 | `isMock` → `LocationSafety.Trust.MOCK` → 告警 | 只告警不阻断，与原版"由服务端判"一致 |
| 兜底 | `setLocationCacheEnable(false)` | `lastKnownFix`，≤120 s 才用 | 首次进入页面不至于空白 |
| 坐标上传 | 五分点明文 / 轨迹 OBS | **不上传** | 本模块只读展示当前位置 |

---

## 5. 复现命令

```console
# SDK / 坐标系
grep -c "com/amap/api" analysis/strings/classes.strings.txt           # 1665
grep -c "com/baidu/location" analysis/strings/classes.strings.txt     # 0
grep -rl -F "6378245" analysis/strings analysis/jadx-business/sources  # 空
grep -rn "setMockEnable" analysis/jadx-business/sources

# 签名链路
sed -n '200,240p' analysis/jadx-business/sources/com/zjwh/android_wh_physicalfitness/core/HttpUtil.java
sed -n '20,135p' analysis/jadx-business/sources/com/zjwh/android_wh_physicalfitness/core/o00O00O.java

# 轨迹上传
sed -n '1455,1540p' analysis/jadx-business/sources/com/zjwh/android_wh_physicalfitness/mvi/sport/BaseRunPImpl.java
sed -n '74,180p' analysis/jadx-business/sources/com/zjwh/android_wh_physicalfitness/core/o0OO00O.java

# 类体缺失（应为空）
find analysis/jadx-business/sources -name "UploadFormatEntity.java" -o -name "MyLocation.java" \
     -o -name "LocJsonEntity.java" -o -name "FivePoint.java" -o -name "UploadSignEntity.java"

# 客户端
cd client && ./gradlew :app:assembleDebug :app:testDebugUnitTest
```

---

## 6. 未确认项

1. **JSON 键名**：`UploadFormatEntity` / `UploadSignEntity` / `MyLocation`（30 属性）/ `LocJsonEntity` /
   `FivePoint` / `RunDataEntity` / `AntCheatingDetailsEntity` / `NearBySchoolBean` / `PointAndPrize`
   的类体全部缺失（`entity/` 目录未导出，`business.dex` 只有 `method_ids`/`field_ids`）。
   属性集合可以从方法表恢复（§2.5），但 **Gson 键名恢复不了**——`MyLocation` 的 `toString` 被裁成
   `MyLocation{id=` 前缀，字符串池里的 `, selDistance=` 片段是通用键池，绑定不到具体类。
2. `SportJniUtils.isValidPoint(...)` 的阈值（卫星数下限、精度上限、速度上限、重复点判定）在
   `libswsport.so`，未逆。
3. `mockGpsStrategy` 恒为 1、`mp/dtr/ra` 写入点未找到——模拟定位的最终判定在 native 或服务端。
4. `api/v560/running/campusZoneList` 的响应结构（`NearBySchoolBean` 字段）未知；客户端的
   `CampusZoneParser` 因此做成多键容错（`id|campusZoneId|zoneId`、`boundary|points|polygon`…）。
5. `signRunRecord2` 的键集合来自 `UploadSignEntity`，缺失；salt 本身的字节已验证（docs/15）。
6. AMap SDK 内部的 GCJ-02 公式未在仓库内展开（`com.amap.api.*` 类未反编译），本客户端用的是
   公开公式，已与独立 Python 实现逐位对拍（`CoordinateTransformsTest`）。
