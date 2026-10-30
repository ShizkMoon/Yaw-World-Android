# `POST api/v70260/runnings/save/record` 跑步记录上传契约

日期：2026-10-30。目标：只读逆向，重建校园跑「记录上传」的请求模型、签名方式、
服务端校验约束与逐点轨迹编码。本轮**没有生成或模拟任何跑步数据**，也没有改动
仓库、没有执行 git。

证据等级（沿用 `docs/14-login-contract.md` 的约定）：

- **confirmed**：业务 dex / 资源 / 反编译输出直接可见。
- **likely**：静态代码可支持，但服务端实现未取得。
- **unconfirmed / 未确认**：客户端里没有答案，必须抓包或服务端确认。

证据基线（行号均指下列反编译目录内的文件）：

- `analysis/jadx-business/sources/` — 业务 dex（8.96 MB，class body 已剥离，实体类只剩
  `type_ids`/`method_ids`/`field_ids` 引用）。
- `analysis/dump/business.dex` — 原始业务 dex，用于读 `method_ids`/`proto_ids`。
- `analysis/dump/classes.dex` — 全量 dex 的头部（`strings/types` 只有 1061/133 条，数据
  段只是字符串池），用于核对字段名（如 `allLocJson`、`selDistance`、`uncomplete` 系列）。
- `analysis/strings/classes.strings.txt` — 字符串池，用于核对 `toString` 片段。
- `analysis/apktool/res/values/strings.xml` — 用户可见文案（错误提示）。

---

## 0. 结论速览

| 项 | 结论 | 状态 |
| --- | --- | --- |
| 主接口 | `POST /api/v70260/runnings/save/record` | **confirmed**（`net/CommonServer.java:602`） |
| 室内接口 | `POST /api/v68/indoor/save/record`（`sportType == 5` 时走这条） | **confirmed**（`CommonServer.java:598`、`CommonApiManager$getSaveSportRecord$2.java`） |
| 请求实体 | `com.zjwh.android_wh_physicalfitness.entity.UploadFormatEntity` | **confirmed** |
| 属性数量 | 45 个 setter / 16 个 getter；`setSegmentJson` 一次写 3 个字段 → 约 47 个字段 | **confirmed**（`business.dex` method_ids 4033–4094） |
| 请求体 | `application/json;charset=utf-8`，Gson 默认序列化 | **confirmed**（`RunUploadHelper.java:503-507`） |
| 签名 | 排序 `k=v&…` + 原生 salt(5) → MD5 小写 hex | **confirmed**（`core/o00O00O.java`、`core/HttpUtil.java`） |
| `originalSign` | **无 salt** 的排序 `k=v&…` 明文串，随 body 一起提交，作服务端兜底 | **confirmed**（`HttpUtil.signRunRecord`） |
| 轨迹主数据 | **不在 body 里**，作为 OBS 侧文件单独上传；body 只带一个空串 `allLocJson` | **confirmed**（`RunUploadHelper.java:242`、`manager/ObsClient.java`） |
| 校验模型 | 距离/时长/配速带/步频带/点位/终点 25 m/3 天窗口，全部客户端先判一遍 | **confirmed**（客户端）；服务端阈值 **未确认** |

---

## 1. 上传链路

```
RunUploadHelper.buildUploadData()          # helper/RunUploadHelper.java:160-401
  ├─ sportRecord.getLocList() / getSteps() / getSpeeds() / getFivePoint()
  ├─ 组装 UploadFormatEntity（45 个 setter）
  ├─ 组装 RunDataEntity（轨迹/步频/速度/分段/圈/人脸/extension）
  ├─ o0Oo0oo.OooOOoo(context, uuid, json)  # 本地写一份 json 文件
  ├─ ObsClient.OooOOO0(...)                # 预签名 PUT -> OBS 侧文件
  └─ HttpUtil.signRunRecord(entity, false) # originalSign + signature + JSON body
        └─ POST api/v70260/runnings/save/record
              └─ BasicBean<GetDrawChanceBean>（成功）/ onError(10304)（重复记录）
```

上传入口有两类：

| 入口 | 调用点 | 说明 |
| --- | --- | --- |
| 实时跑完直接上传 | `RunUploadHelper.OooO0o0()` → `signRunRecord(entity, false)` | `RunUploadHelper.java:503` |
| 历史补传/室内重传 | `mvi/run/mode/UploadRecordPImpl.java:242-252`、`RunHistoryDetailPImpl.java:689` | 室内走 `signExerciseRunRecord` |

`$sportType == 5` 的分流在 `net/CommonApiManager$getSaveSportRecord$2.java`：

```java
if (this.$sportType == 5) { obj = commonServer.getSaveRecord(requestBody, this); }
else { obj = commonServer.getSaveSportRecord(requestBody2, this); }
```

`CommonServer.java` 里两条声明（**已核对**）：

```java
:598    @POST("api/v68/indoor/save/record")
:602    @POST("api/v70260/runnings/save/record")
```

### 1.1 body 中不出现的字段

`setAllLocJson("")` 是唯一写死空串的地方（`RunUploadHelper.java:242`）；
真正的逐点轨迹走 OBS 侧文件，key 见 §4.6。

---

## 2. 请求实体 `UploadFormatEntity`

包名：`com.zjwh.android_wh_physicalfitness.entity`。
类体被剥（`analysis/dump/business.dex` 的 `class_defs` 无该类定义），
因此**只有方法签名与调用点证据**，字段的 JSON 键名一律 **未确认**
（Gson 默认用字段名，但字段名没拿到；`@SerializedName` 也无从确认）。

方法区间 `method_ids 4033–4094`：1 个构造器 + 16 个 getter + 45 个 setter。

### 2.1 Getter（16 个，证明"可用于签名/回读"的属性）

`getComplete:Z`、`getFaceCheck:I`、`getFivePointJson:String`、`getMinSteps:I`、
`getPolicy:I`、`getRoomId:I`、`getSelRunTime:I`、`getSpeed:J`、`getSportType:I`、
`getStartTime:J`、`getStatus:I`、`getTotalDis:I`、`getTotalSteps:I`、
`getTotalTime:J`、`getUid:I`、`getUuid:String`。

注意 `getSpeed` 的返回类型是 **`long`**，但 `setSpeed` 的参数是 **`double`**
（`setSpeed V (D)`）——Gson 反序列化/回读会截断，属于实体的既有缺陷，记录在案。

### 2.2 Setter 与字段语义

| # | setter | 实参类型 | 上传时的取值来源 | 语义 | 状态 |
| --- | --- | --- | --- | --- | --- |
| 1 | `setUuid` | String | `sportRecord.getUuid()` | 记录 UUID，也是 OBS object key 的一段 | confirmed |
| 2 | `setUid` | int | `sportRecord.getUid()` | 用户 ID | confirmed |
| 3 | `setSportType` | int | `sportRecord.getSportType()` | 跑步模式（见 §2.3） | confirmed |
| 4 | `setTotalTime` | long | `MyLocation.getTotalTime()` | 总时长（秒） | confirmed |
| 5 | `setTotalDis` | int | `(int) max(d, loc.getTotalDis())` | 总距离（米） | confirmed |
| 6 | `setValidDis` | int | 同 `totalDis` | 有效距离（米），计分主口径 | confirmed |
| 7 | `setValidTime` | long | 同 `totalTime` | 有效时长（秒） | confirmed |
| 8 | `setSpeed` | double | `totalTime / round2(km) * 50 / 3` | **配速，单位"秒/1000 米"** | confirmed |
| 9 | `setStartTime` | long | `sportRecord.getCreateTime()` | 开始时间（ms 时间戳） | confirmed |
| 10 | `setStopTime` | long | `sportRecord.getStopTime()` | 结束时间（ms） | confirmed |
| 11 | `setTotalSteps` | int | 累加 `StepsPerTenSec.getState()==0` 的步数 | 总步数 | confirmed |
| 12 | `setAvgStepFreq` | int | `round(steps*60f/totalTime)` | 平均步频（步/分钟） | confirmed |
| 13 | `setStepsPerTenSec` | List | `Collections.emptyList()` | 逐 10 秒步频列表，**客户端恒传空数组** | confirmed |
| 14 | `setSpeedPerTenSec` | List | `Collections.emptyList()` | 逐 10 秒速度列表，**恒传空数组** | confirmed |
| 15 | `setSelDistance` | int | `RunRuleModel.OooO0o()`，缺省 2000 | 本次选中的目标距离（米） | confirmed |
| 16 | `setSelRunTime` | int | 字面量 `0` | 目标时长，上传时恒 0 | confirmed |
| 17 | `setThemeId` | int | `sportRecord.getThemeId()` | 跑道皮肤 ID | confirmed |
| 18 | `setSelectedUnid` | int | `sportRecord.getUnid()` | 校区/学校 unid | confirmed |
| 19 | `setRoomId` | int | `sportRecord.getRoomId()` | 约定跑房间 ID | confirmed |
| 20 | `setCalorie` | int | 协程算出的千卡 | 消耗热量 | confirmed |
| 21 | `setPolicy` | int | `sportRecord.getPolicy()` | 计分策略（随机/顺序/终点） | confirmed |
| 22 | `setGoalId` | Integer | `sportRecord.getGoalId()`，null→0 | 目标 ID | confirmed |
| 23 | `setAddress` | String | `sportRecord.getAddress()`，null→`""` | 起终点地址文本 | confirmed |
| 24 | `setTotalAscent` | int | `o0000oo.OooO00o(locList)` | 累计爬升（米） | confirmed |
| 25 | `setAvgPower` | int | `(weight*1.1*60/pace)/3.6` | 平均功率（W） | confirmed |
| 26 | `setStatus` | int | `o00OoO0o.OooO0OO.OooO0oO()` | 跑步状态码 | **未确认**（常量类未反编译） |
| 27 | `setFourPointJson`→`setFivePointJson` | String | `i==1` 时为五点 JSON，否则 `""` | 五点打卡结果 | confirmed |
| 28 | `setUnauthorized` | int | `OooOo.OooO().OooOooo()` | 未授权/越权标记 | likely |
| 29 | `setComplete` | boolean | `true` | 记录是否完整 | confirmed |
| 30 | `setUnCompleteReason` | int | `0` | 未完成原因码（0 上传时恒 0） | confirmed |
| 31 | `setSegmentJson` | (String,int,boolean) | `analysisList` JSON + `unqualifiedRate` + `openTimeInterval` | **一次写 3 个字段**：分段 JSON、不合格比例、是否开启时间区间 | confirmed |
| 32 | `setFaceCheck` | int | `0` / `1` / `2` | 人脸核验状态 | confirmed |
| 33 | `setGeeToken` | String | `oooO0OO.OooO0OO()` | 极验 token | confirmed |
| 34 | `setErrorCode` | int | `oooO0OO.OooO00o()` | 极验错误码 | confirmed |
| 35 | `setSignature` | String | `signRunRecord` 内部写入 | 带 salt 的 MD5 | confirmed |
| 36 | `setOriginalSign` | String | `signRunRecord` 内部写入 | 不带 salt 的排序串 | confirmed |
| 37 | `setAllLocJson` | String | `""` | 轨迹主数据（**空**，见 §1.1） | confirmed |
| 38 | `setIsUpload` | boolean | — | 仅历史/室内重传路径使用 | likely |
| 39 | `setPrizeName` | String | — | 仅历史详情/重传使用 | likely |
| 40 | `setRecordUrl` | String | — | 仅历史详情/重传使用 | likely |
| 41 | `setMore` | boolean | — | 仅历史详情/重传使用 | likely |
| 42 | `setLatitude` | double | — | 仅历史详情/重传使用 | likely |
| 43 | `setLongitude` | double | — | 仅历史详情/重传使用 | likely |
| 44 | `setMinSteps` | int | — | 仅室内/重传使用 | likely |
| 45 | `setMaxRunTime` | int | — | 仅室内/重传使用 | likely |

> 第 38–45 项的依据：全 dex 的 `invoke-*` 扫描只命中 `RunHistoryPImpl`、
> `RunHistoryDetailPImpl`、`ExerciseRunPImpl`、`mvi/indoor/o0OoOo0.java`，
> 实时上传路径（`RunUploadHelper`/`CreditRunPIml`）从不调用这 8 个 setter。

### 2.3 `sportType` 取值（客户端可证部分）

| 值 | 含义 | 证据 |
| --- | --- | --- |
| 1 | 计分跑（随机点/顺序点共用基类） | `CreditRunPIml.java:351`、`BaseRunPImpl.java:760` |
| 3 | 约定终点跑 / 房间跑（`roomId` 参与签名） | `signRunRecord2(..., getSportType()==3)` |
| 4 | 自由跑（不计学期有效公里） | `RunFreePImpl.java:225`；`run_rule_tip_free`='自由跑将不记录学期有效公里成绩' |
| 5 | 室内 | `CommonApiManager$getSaveSportRecord$2`、`UploadRecordPImpl.java:104` |
| 6 | 自由跑的另一个变体（`sportType==6` 在 `RunHistoryPImpl` 大量出现，`BaseDueRunPImpl` 里 `i==6` 表示"没有围栏"） | likely，含义未确认 |
| 2 | 未在 `mvi/sport` 出现 | **未确认** |

---

## 3. 签名机制

### 3.1 三个对外入口（`core/HttpUtil.java`，**已逐行核对**）

```java
:192  public static String signExerciseRunRecord(UploadFormatEntity e) {
          Map m = new UploadExerciseSignEntity(e).OooO00o();
          e.setSignature(o00O00O.OooO0oO(m));   // 排序 k=v& + salt(5) -> MD5
          m.clear(); return o0O0O00.OooO00o(e); // Gson 默认
      }
:204  public static String signRunRecord(UploadFormatEntity e, boolean z) {
          Map m = new UploadSignEntity(e).OooO00o();
          if (z) { m.put("roomId", Integer.valueOf(e.getRoomId())); }
          e.setOriginalSign(o00O00O.OooO0Oo(m));  // 排序 k=v&，无 salt
          e.setSignature(o00O00O.OooO0oO(m));     // 排序 k=v& + salt(5) -> MD5
          m.clear(); return o0O0O00.OooO00o(e);  // <<< body = 这两个签名写回后的实体
      }
:220  public static String signRunRecord2(UploadFormatEntity e, boolean z) {
          Map m = new UploadSignEntity(e).OooO00o();
          if (z) { m.put("roomId", Integer.valueOf(e.getRoomId())); }
          String s = o00O00O.OooO(m); e.setSignature(s); m.clear(); return s;
      }
```

**关键点**

1. `signature` 与 `originalSign` **是写回实体后整体序列化成 body 的**，
   也就是说服务端拿到的 body 里同时有这两个字段（**confirmed**）。
2. `signRunRecord2` 只返回/写回 `signature`，**不写 `originalSign`**，
   用于服务端回 `"验证签名失败"` 后的补救通道（见 §3.4）。
3. 传入的 `z` 在调用点都是 `sportType == 3`：
   `BaseRunPImpl.java:377`、`BaseDueRunPImpl.java:351`。
   但 `RunUploadHelper.java:503` 传的是**常量 `false`** —— 即自动补传路径
   **不会**把 `roomId` 放进签名，而实时路径会。这是两条路径的签名输入不一致，
   已记录为风险点。

### 3.2 原语（`core/o00O00O.java`，全文 133 行已读）

| 方法 | 实现 | salt |
| --- | --- | --- |
| `OooO00o(Map)` | `Collections.sort` 自然序，拼 `k=v&k=v` | 无 |
| `OooO0O0(Map, s)` | `Collections.sort(..., compareToIgnoreCase)`，拼 `k=v&…` **末尾直接接 s** | s |
| `OooO0OO(String)` | `MessageDigest("MD5")` → 小写 hex（`b&255`，<16 补 `0`） | — |
| `OooO0Oo(Map)` | `OooO0OO(OooO00o(OooOO0(map)))` | **无 salt**（`originalSign`） |
| `OooO0Oo(Map)`→`OooO0oO(Map)` | `OooO0OO(OooO0O0(OooOO0(map), getSecretKey(5)))` | **salt(5)** |
| `OooO(Map)` | `OooO0o0(map, getSecretKey(5))` = 同上 | **salt(5)** |
| `OooOO0(Map)` | 丢掉 `null` 值 + 丢掉 key `equalsIgnoreCase("signature")` | — |

拼接模板（无分隔符、无 URL 编码、无 `=` 后引号）：

```
sortedKeysByIgnoreCase: key1=val1&key2=val2&...&keyN=valN  +  SALT
MD5( UTF-8( above ) ) -> lowercase hex (32 chars)
```

排序用的是 `compareToIgnoreCase`（`OooO0O0`），不是纯字典序；
也就是说签名里的键序是**大小写不敏感**比较，和 `originalSign` 用的
`Collections.sort`（自然序）在混合大小写键上可能不同序 —— 两个串**不一定**同序。

### 3.3 salt

| 项 | 值 | 证据 |
| --- | --- | --- |
| 取法 | `SportJniUtils.getSecretKey(5)` | `o00O00O.java:24,110` |
| 实值 | `2slhe02lsfiwowlcixisla_sls-_slaor`（33 字符） | `docs/15-native-salt-and-headersign.md`（只读引用） |
| 来源 | `libswsport.so` `.data@0xab180`，`.init_array` 运行时原地解码 | 同上 |
| Java 侧声明 | `com.zjwh.sw.sport.SportJniUtils`，`System.loadLibrary("swsport")` | `com/zjwh/sw/sport/SportJniUtils.java:7-17` |

结论：签名是**纯 Java MD5**，唯一的原生成分是一个常量 salt；
`messageDigest` 前的 `toCharArray()` 循环是死代码（结果未使用），
只对 `str.getBytes("UTF-8")` 做摘要。

### 3.4 `"验证签名失败"` 兜底链路（`BaseRunPImpl.java:375-381`）

```java
if (o00Ooo.OooO0O0("验证签名失败", str)) {
    String s = HttpUtil.signRunRecord2(getUploadEntity(), getUploadEntity().getSportType() == 3);
    uploadSing(s, getUploadEntity().getUuid());     // -> api/runnings/upload/originalSign
}
```

`api/runnings/upload/originalSign`（`CommonServer.java:720`）的 body 只有两个字段
（`CommonApiManager$getUploadSing$1`）：

```java
HashMap map = o0000O00.OooO0O0(OooOOOO.OooO00o("uuid", uuid),
                              OooOOOO.OooO00o("originalSign", originalSign));
```

即：先用 `signature` 试；被判"验证签名失败"后，把**本地重算的 `signature`**当
`originalSign` 上报，让服务端用它的私有算法重算并绑定到 `uuid`。服务端响应
`BasicBean<String>`，客户端 `OooO0OO.onSuccess` 里直接 `uploadFailed()` 并把
`RunDataEntity.OooOooO(true)` 落库（标记已失败）。

### 3.5 其他签名辅助

`core/Utils.java:248`（v560 系列接口的 `sign`）：

```java
return o00O00O.OooO0o(("https://run.gxapp.iydsj.com" + path).replace("https", "http"),
                      SportJniUtils.getSecretKey(5));
```

即 `sign = MD5( "http://run.gxapp.iydsj.com" + path + salt5 )`（`confirmed`）。

---

## 4. 嵌套模型与逐点编码

### 4.1 `LocJsonEntity`（轨迹容器）

`method_ids 3829–3831`：

```
<init>(Z, String)        # (flag, json)
OooO00o():String         # getter -> json
OooO0O0():Z              # getter -> flag
```

构造点（`RunUploadHelper.java:238`）：

```java
new LocJsonEntity(false, o0O0O00.OooO0Oo().toJson(locList == 0 ? Collections.emptyList() : locList))
```

第二个参数就是**整个 `List<MyLocation>` 的 Gson JSON**（`confirmed`）。

### 4.2 `PointJsonEntity`（点位/围栏容器）

两个构造器（`method_ids 3893–3898`）：

```
<init>(Z, String, Integer, String)
<init>(Z, String, Integer, String, Z)
OooO00o():String   OooO0O0():String   OooO0OO():Integer   OooO0Oo():Z
```

字段绑定证据是构造点（`RunUploadHelper.java:311-316`）：

```java
new PointJsonEntity(false,
                    json7,                       // 五点列表 JSON
                    numValueOf,                  // OooOo.OooOOO() -> runAreaId，null 时 -1
                    strOooO0oO == null ? "" : strOooO0oO,   // geoFencesJson
                    sportRecord.getFreedomElectronicFence() == 1)
```

`CreditRunPIml.java:529` 的另一处只给 4 个参数（无第 5 个 `Z`）。
因此 4 个字段的语义是：

| 位序 | 类型 | 语义 | 状态 |
| --- | --- | --- | --- |
| 1 | boolean | 固定点标记（上传恒 `false`） | confirmed（值） / 未确认（名字） |
| 2 | String | 五点列表 JSON | confirmed |
| 3 | Integer | `runAreaId`（跑区 ID，`-1` 表示无） | confirmed |
| 4 | String | `geoFencesJson`（电子围栏 JSON） | confirmed |
| 5 | boolean | `freedomElectronicFence == 1` | confirmed（值） |

### 4.3 `MyLocation`（`entity/database/MyLocation`，逐点主模型）

`business.dex` 的 `get*` 集合（`method_ids 4354–4413`），共 30 个属性：

| 字段 | 类型 | 语义 | 状态 |
| --- | --- | --- | --- |
| `id` | int | 自增主键 | likely |
| `lat` / `lng` | double | 百度坐标纬度/经度 | confirmed |
| `gLat` / `gLng` | double | 高德/国测坐标（围栏判定用这套） | confirmed（`getgLat`/`getgLng`） |
| `gainTime` | String | 定位时间，`yyyy-MM-dd HH:mm:ss` | confirmed |
| `locType` | int | 定位来源类型（百度 `Location.getLocType`） | likely |
| `radius` | float | 定位精度半径（米） | confirmed（`isValidPoint` 用） |
| `speed` | double | 本段速度 → 上传时会转成配速 | confirmed |
| `avgSpeed` | double | 平均速度 | confirmed |
| `totalDis` | double | 累计距离（米） | confirmed |
| `validDis` | double | **有效**累计距离（米），服务端计分口径 | confirmed |
| `totalTime` | long | 累计时长（秒） | confirmed |
| `validTime` | long | 有效时长（秒） | confirmed |
| `stepDistance` | double | 本段计步折算距离 | confirmed |
| `queueNum` | int | 定位队列序号 | confirmed |
| `count` | int | 采样计数（`setCount`），`-999` 用于标记重算点 | confirmed（值） |
| `flag` | long | 本次跑步的 `OooOo.OooO().OooOoo0()` 标记，用于一条记录内关联 | confirmed |
| `state` | int | 点位状态位（`setState`，`OooO00o`/`OooOOO0` 里写 0） | likely |
| `type` | int | **点位类型**，见 §4.4 | confirmed |
| `bdA` / `bdD` | double / float | 百度海拔 / 方向 | likely |
| `bdG` / `bdS` | int / float | 百度 GPS 状态 / 速度 | confirmed（`isValidPoint` 入参） |
| `coorType` | String | 坐标系标识（`bd09ll` 等） | likely |
| `locationId` | String | 定位 SDK 的 location id | likely |
| `ra` | String | 逆向/地址串（`realAddress`） | likely |
| `im` | String | 室内标记串（`isIndoor`） | likely |
| `mp` | String | mock 定位策略/概率串 | likely |
| `dtr` | double | `disToRealLocation`（到"真实位置"的距离） | likely |

`MyLocation{id=` 之后紧接着是 `MyStudentBean{viewType=`，说明这个类的
`toString` 在发布构建里被裁成前缀了 —— **属性的完整 JSON 键名不可从字符串池恢复**（未确认）。

### 4.4 `MyLocation.type` —— 逐点状态机

判定点在 `core/sport/OooOOO0.java:566` 的 `Oooo(double d, double d2, SWLatLng sWLatLng)`
（`d` = 本段距离，`d2` = 本段配速，单位"秒/1000 m"）：

| type | 触发条件（按代码分支顺序） | 含义 | 状态 |
| --- | --- | --- | --- |
| `3` | 围栏存在且 `!fence.contains(point)`（`OooOOO0.java:598-600`） | 跑出电子围栏 | confirmed |
| `7` | `d2 < 2.0`（配速 < 2 s/1000m，即速度 > 500 m/s 的异常跳点） | 移动过快，疑似作弊/漂移 | confirmed |
| `8` | 从暂停/后台恢复且 `OooOo0 == false`；`d2 >= 2` 时还会 `OooOooo()`（= `return 0`） | 恢复跑步（未拉活） | confirmed |
| `9` | 同上但 `OooOo0 == true` | 恢复跑步（拉活） | confirmed |
| `-1` | `isValidPoint(...)` 为 false 的分支 | **无效点**，不入库、不入轨迹 | confirmed |
| `5` | `RunStartViewModel:236`、`RunFreeStartViewModel:213` 起点 | 起点 | confirmed |
| `6` | `BaseRunPImpl:2372`、`BaseDueRunPImpl:1912`、`helper/OooO0O0:68` | 暂停/结束时的收尾点 | confirmed |
| `0` | `OooOooo(SWLatLng)` 直接 `return 0` | 正常有效点 | confirmed |

轨迹重建时只跳过 `type == -1`（`BaseRunPImpl.java:1199`：`if (myLocation2.getType() != -1)`），
`type == 5` 额外画成起点图标。

### 4.5 其余嵌套模型

| 类 | 关键成员（来自 `method_ids`） | 说明 |
| --- | --- | --- |
| `entity/StepsPerTenSec` | `<init>(I,J,J,J,F,F,F,I,I)`、`getStepsNum():I`、`getState():I`、`setState(I)` | 10 秒步频窗口；`state==0` 才计入总步数 |
| `entity/SpeedPerTenSec` | `<init>(D,J,J,J,I,I)`、`setState(I)` | 10 秒速度窗口；`OooO00o.java:134-141` 里 `state=0` |
| `entity/database/FivePoint` | `id:I`、`lat/lon:D`、`glat/glon:D`、`pointName:String`、`isFixed:I`、`isPass:Z`、`position:I`、`flag:J` | 只读 `get*` + 3 个 `set*`（`setIsPass`/`setPosition`/`setFlag`）；`flag` 用来和 `OooOo.OooO().OooOoo0()` 对表 |
| `core/rundata/RunDataEntity` | 18 参构造器 `(String,String,String,String,String,String,String,String,String,String,Z,J,String,String,I,String,I,Lkotlin/jvm/internal/o000oOoO;)` | Kotlin 默认参数类，最后一个是 `o000oOoO`（DefaultConstructorMarker） |

`StepsPerTenSec`/`SpeedPerTenSec` 的上传在实时路径里是**空列表**
（`setStepsPerTenSec(o00Oo0.OooOO0O())` = `kotlin.collections.o00Oo0.OooOO0O()`，
已核对返回 `EmptyList.INSTANCE`），真实数据只在 OBS 侧文件的
`step_freq_json` / `speed_json` 里。

### 4.6 OBS 侧文件（轨迹真正落地的地方）

打包器 `core/o0OO00O.java`：

- `OooO00o(byte[])`：`GZIPOutputStream` 压缩 → `Base64.encodeToString(bytes, 2)`
  （`2` = `NO_WRAP`），返回字符串。
- `OooO0O0(RunDataEntity)`：fastjson 组装 10 个键，每个值都是 gzip+Base64：

| 键 | 来源 | 状态 |
| --- | --- | --- |
| `rrid` | `entity.OooO0o0()` | confirmed |
| `uid` | `entity.OooOOO0()` | confirmed |
| `uuid` | `entity.OooOOOO()` | confirmed |
| `run_data` | `entity.OooO0O0()` 或 `OooO0oo()` | confirmed |
| `step_freq_json` | `entity.OooOO0O()` | confirmed |
| `speed_json` | `entity.OooOO0()` | confirmed |
| `segment_json` | `entity.OooO()` | confirmed |
| `fixed_point_json` | `entity.OooO0OO()` | confirmed |
| `runFaceCheck` | `entity.OooO0o()` | confirmed |
| `extension_json` | `entity.OooO00o()` | confirmed |
| `laps_json` | `entity.OooO0Oo()` | confirmed |

- `OooO0OO(RunDataEntity)`（室内变体）：只有 `uid`、`uuid`、`step_json` 三个键。

对象 key 与 PUT 参数（`manager/ObsClient$uploadStartTimeRunData$2.java`）：

```java
String key = this.$json.getType() + "/" + this.$startTime + "/" + this.$json.OooOOOO() + ".json";
CommonApiManager.o0ooOO0(CommonApiManager.OooO00o, "iydsj-hbase-hot", key,
                         "Put", "text/plain", null, 16, null);
String url = "https://iydsj-hbase-hot.obs.cn-east-3.myhuaweicloud.com/" + objectKey;
ObsTemporary t = gson.fromJson(result, ObsTemporary.class);
obsClient.OooOOOO(t.OooO00o() /*headers*/, t.OooO0O0() /*signedUrl*/, body, "text/plain", ...);
```

`ObsClient.OooOO0o()` = `"run_data"`（室外），`OooOO0O()` = `"indoor_json"`（室内）。
签名 URL 由 `api/obs/temporary/url`（`CommonServer.java:473`）返回。

---

## 5. 校验约束

### 5.1 客户端可证的硬门槛

| 约束 | 客户端实现 | 值 | 状态 |
| --- | --- | --- | --- |
| 最小距离 | `myLocation.getValidDis() >= mSelDistance`（`BaseDueRunPImpl.java:804`）/ `getTotalDis()`（`BaseRunPImpl.java:1197`） | `selDistance` 来自 `RunRuleModel.OooO0o()`，缺省 2000 m | confirmed |
| 最小时长 | `mTotalTime >= mSelMinRunTime`（`RunRandomPImpl.java:167`、`RunEndPImpl.java:274`） | `OooOo.java:425`：`rule!=null ? rule.OooO0oO() : (z ? 30 : i5)`；`z` 为自由跑 | confirmed（取值）/ 未确认（默认 i5） |
| 配速带 | `speedChanged`：`speed < mSpeedTop → 2`，`speed > mSpeedBottom → 1`，否则 `0`（`BaseRunPImpl.java:2242-2251`） | `mSpeedTop/mSpeedBottom` 取 `RunRuleModel.OooOOO()/OooOO0o()`，<=0 时回落 `o00OoO0o.OooO0OO` 常量 | confirmed（逻辑）/ **未确认**（默认常量） |
| 步频带 | `avgStep < mStepBottom → 1`；`avgStep > mStepTop → 2` | `mStepTop/mStepBottom` = `rule.OooOOOo()/OooOOOO()`（`BaseRunPImpl.java:787-788`） | confirmed（逻辑）/ 未确认（默认） |
| 配速单位 | `speedChanged` 先检查 `speed < 250.0` 才格式化（`BaseRunPImpl.java:2235`）；`Utils.OooOOo(d)` = `int 部分 + "'" + round(小数*60) + "\""` | 内部单位**秒/1000 m**；`250` 是"4'10\"" 以上才显示 | confirmed |
| 配速下限保护 | `Oooo00O`：`j3 / (round2(km) * 60)`，`<=0` 或 `> 10000` 归零 | 防止除零/异常值 | confirmed |
| 跑出围栏 | `MyLocation.type == 3`，不计入 `validDis` | — | confirmed |
| 跳点 | `type == 7`（配速 < 2 s/1000m，即 > 500 m/s） | — | confirmed |
| 点位有效性 | `SportJniUtils.isValidPoint(bdGpsStatus, bdSpeed, count, radius, isGPSLocation, isEquals(last))` | 六个入参：GPS 状态、速度、计数、精度半径、是否 GPS 定位、是否与上一点完全相同 | confirmed（调用点）/ **未确认**（内部阈值） |
| 区域跑额外要求 | `if (runAreaId != -1) isValidPoint(...) && isGPSLocation`（`RunStartViewModel.java:228`） | 有跑区时必须 GPS 定位 | confirmed |
| 上传时效 | `stopTime` 距今 `<= 259200000` ms（3 天） | 过期文案"数据超过3天，不再自动上传" | confirmed（`RunSportUploadMeter.java:136,208,317`） |
| 重复记录 | 服务端 `10304` → `uploadSuccess(null)` 且关弹窗 | 视为已上传 | confirmed（错误码语义 likely） |

### 5.2 分模式的完成条件

| 模式 | 完成判定 | 证据 |
| --- | --- | --- |
| 随机点（`RunRandomPImpl`） | `mDisEnough && mPassEnough && mAssesPass && mTotalTime >= mSelMinRunTime` | `RunRandomPImpl.java:167,263-265` |
| `mAssesPass` | 任一 `FivePoint.getIsFixed()==1` 的点被打卡 | `RunRandomPImpl.java:58-61,291` |
| `mPassEnough` | 非固定点通过数 `>= 2`（"普通点位小于2个"） | `RunRandomPImpl.java:64,328`、`strings.xml:897` |
| 顺序跑（`RunSequencePImpl`） | `mDisEnough && mSequenceFinish && mTotalTime >= mSelMinRunTime`，否则 `mStatus=9` | `RunSequencePImpl.java:26,48`、`strings.xml:893` |
| 约定终点（`RunEndPImpl`） | `mDisEnough && mIsAroundEnd && mTotalTime >= mSelMinRunTime` | `RunEndPImpl.java:273-274` |
| 终点判定 | `distance(cur, fivePoint.glat/glon) <= 25.0d` | `core/sport/OooOO0.OooOoO`、`RunEndPImpl.java:230`、`BaseRunPImpl` 的 `passPointAndBackType` `<= 25.0d` |

`mStatus` 与 `unCompleteReason` 映射（`RunRandomPImpl.getUnCompleteReason`）：

| mStatus | 触发 | `unCompleteReason` |
| --- | --- | --- |
| 1 | 全部达成 | 0 |
| 2 | `mTotalTime <= OooO0o0()`（时长下限） | — |
| 4 | `!mAssesPass` | 2 |
| 5 | `!mPassEnough` | 3 |
| 6 | 距离不足 | 1 |
| 9 | 顺序未完 | 9 |
| 10 | 时长不足 | 10 |

### 5.3 客户端可证的下发字段（`api/v70103/runModePolicy`）

请求体（`mvi/sport/model/RunPolicyViewModel.java:126-147`，**已核对**）：

```java
j.put("runMode", runMode);
j.put("ruleUpdateTime", rule != null ? rule.OooOOoo() : 0L);
j.put("geoFenceUpdateTime", fence != null ? fence.OooO0O0() : 0L);
j.put("selectUnid", unid);
j.put("operateType", operateType);
```

响应 `RandomConfigBean` → `RunRuleModel` + `GeoFenceBean` + 人脸配置，缓存到
`sp_run_rule` / `sp_run_rule_exercise` / `sp_geo_fence`。

`RunRuleModel` 被客户端消费的字段（`OooOo.java:411-432`）：

| 访问器 | 用途 |
| --- | --- |
| `OooO0o()` | 目标距离（米） |
| `OooO0oO()` | 最小时长（秒） |
| `OooOOO()` / `OooOO0o()` | 配速上限 / 下限（秒/1000 m） |
| `OooOOOo()` / `OooOOOO()` | 步频上限 / 下限 |
| `OooOOo()` | 不合格比例（`unqualifiedRate`） |
| `OooOOo0()` | 时间区间（`timeInterval`） |
| `OooO0O0()` | 自由电子围栏开关 |
| `OooOOoo()` | 规则版本时间，用于增量下发 |

### 5.4 相关接口清单（`net/CommonServer.java`，行号已核对）

| 行 | 接口 | 方法名 | 返回 |
| --- | --- | --- | --- |
| 269 | `POST api/v560/running/campusZoneList` | `getCampusZoneList` | `BasicBean<List<NearBySchoolBean>>` |
| 326 | `POST api/v560/{roomId}/get/five/points` | `getDueRunFivePoint(@Path roomId, @Body)` | `BasicBean<PointAndPrize>` |
| 350 | `POST api/v560/get/destinationRun/points` | `getFileEndPoint(@Body)` | `BasicBean<PointAndPrize>` |
| 752 | `POST /api/v560/get/{key}/distance/{distance}` | `requestFivePoint(@Path key, @Path distance, @Body)` | `BasicBean<PointAndPrize>` |
| 354 | `POST api/v1/getGeoFenceForRun` | `getGeoFenceForRun` | `BasicBean<GeoFenceBean2>` |
| 585 | `POST api/v70103/runModePolicy` | `getRunPolicy(@Body)` | `BasicBean<RandomConfigBean>` |
| 398 | `POST api/v59/indoorRunModePolicy` | — | 室内策略 |
| 473 | `POST api/obs/temporary/url` | `getObsTemporaryUrl(@Body)` | `BasicBean<String>` |
| 602 | `POST api/v70260/runnings/save/record` | `getSaveSportRecord(@Body)` | `BasicBean<GetDrawChanceBean>` |
| 598 | `POST api/v68/indoor/save/record` | `getSaveRecord(@Body)` | `BasicBean<GetDrawChanceBean>` |
| 716 | `POST api/v1/obs/error` | `getUploadObsError` | `BasicBean<String>` |
| 720 | `POST api/runnings/upload/originalSign` | `getUploadSing` | `BasicBean<String>` |
| 457 | `GET api/v61101/campus/zonelist` | — | 校区列表（另一个入口） |

v560 三个点位接口共用同一个 body（`CommonApiManager$requestFivePoint$1`，**全文已读**）：

```java
jSONObject.put("longitude", longitude);
jSONObject.put("latitude", latitude);
jSONObject.put("selectedUnid", unid);
jSONObject.put("uuid", uuid);
jSONObject.put("runec", runec);
jSONObject.put("runAreaId", runAreaId);
jSONObject.put("sign", Utils.OooO0Oo(url));
// type == 1 -> requestFivePoint(1, mDistance, ...)
// type == 2 -> requestFivePoint(1, mDistance, ...)   // 两条路一样，j 里的 key 都是 1
// 其它     -> getFileEndPoint(body)
```

`utl` 传进来的 `url` 就是 `/api/v560/…` 的路径本身，`Utils.OooO0Oo(str)` 里
拼 `http://run.gxapp.iydsj.com` 前缀再算 `sign`（§3.5）。

`runec`、`runAreaId` 的来源见 `BaseRunPImpl` 的 `mRunec` 字段与
`OooOo.OooOOO()`；`runec` 为服务端下发的跑区加密串（语义 **未确认**）。

### 5.5 `api/v70380*`

全 dex 只有一条：

```
https://datapoint.gxapp.iydsj.com/api/v70380/run/alipay/auth
```

调用点 `net/CommonApiManager$getAliPayAuthPv$1.java:43`（`@Url` 动态地址），
同时在 `CommonServerManager.java:51` 的免签名白名单里。**与跑步记录上传无关**。

---

## 6. 未确认清单（不要当成结论用）

| # | 缺口 | 影响 |
| --- | --- | --- |
| 1 | `UploadFormatEntity` / `UploadSignEntity` 的**字段名与 JSON 键名**（类体被剥，字符串池里 `, selDistance=` 这类片段只是通用键池，不能绑定到具体类） | 直接构造 body 时键名必须抓包确认 |
| 2 | `UploadSignEntity.OooO00o()` 到底取哪些属性入签名（key 集合与顺序不可见） | 只能确定算法框架，无法离线复算 `signature` |
| 3 | `SportJniUtils.isValidPoint` 内部阈值（`libswsport.so` 未分析） | 逐点过滤规则 |
| 4 | `o00OoO0o.OooO0OO` 的默认常量（`OooO()`/`OooO0oo()`/`OooO0o0()`/`OooO0oO()` 等 12 个方法） | 默认配速带、最小时长；类未生成 java |
| 5 | `MyLocation` 30 个字段的 JSON 键名（`toString` 被裁成 `MyLocation{id=`） | 轨迹 JSON 的键名 |
| 6 | `RandomConfigBean` / `RunRuleModel` 的 JSON 字段名 | 规则下发契约 |
| 7 | `MyLocation.type == 5/6/8/9` 的服务端处理方式 | 服务端是否也跳过这些点 |
| 8 | 服务端 `status` 取值表（`setStatus` 的常量来源） | 上传状态语义 |
| 9 | `runec`、`runAreaId` 的取值与校验 | 点位接口参数 |
| 10 | `sportType == 2`/`== 6` 的确切含义 | 模式判定 |
| 11 | 服务端是否独立再算一遍距离/配速、是否与 `validDis` 对齐 | 上传后能否计分 |
| 12 | `originalSign` 在服务端的实际用途（兜底？审计？） | 重放风险 |

---

## 7. 一句话总结

跑步上传 = **一个 45 个 setter 的扁平实体**（`UploadFormatEntity`）+
**两个签名**（无 salt 的 `originalSign`、带 `salt(5)` 的 MD5 `signature`）+
**一份 OBS 侧文件**（gzip+Base64 的 10 键 JSON，`run_data/<startTime>/<uuid>.json`）；
轨迹逐点模型是 30 字段的 `MyLocation`，客户端在本地就用
`validDis / selDistance / selMinRunTime / 配速带 / 步频带 / 五点 / 25 m 终点 / 3 天时效`
把这套数据筛过一轮，服务端阈值本地无法取得。
