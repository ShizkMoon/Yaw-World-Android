# 真实账号 Live Probe（2026-10-30）

设备 `0586D49041A00540`（Xiaomi 25032RP42C，Android 17 / sdk 37），app
`com.campusrun.client.debug` `0.2.0-live-debug`（apk sha256 `23f2db8b…82c82`），
账号为真实本人账号（`autologin.real.json` → `autologin.json` 后冷启动自动登录成功，
`session_store.xml` 出现，`whiteboxReady=true`）。

所有请求都经由 `EndpointProbe` 用**生产拦截器栈**（SecureHeaders 的
`headerSign` 1568 B 网易易盾信封 + `CryptoBody` 白盒加密/解密）打出，不是 curl 模拟。
`EndpointProbe` 的 base URL 固定为 run 域 `https://run.gxapp.iydsj.com/`（`BuildConfig`），
所以 discovery 域的接口本轮**测不了**（见 §总表 case 14/15）。

证据目录：`analysis/api/probe-out/<run>/`（4 个 run，共 16 个 case），
机器可读结果：`analysis/api/live-probe-results.json`。
所有证据里 uid / token / 姓名 / 手机号 / 学号 / 班级名 / 教工名 / 坐标点已打码
（`<masked>`、`***`、`xxx***(len=n)`），只保留字段名、类型、长度和数值范围。

## 总表

| # | 端点 | 方法/域 | HTTP | 业务码 | 判定 | 证据 |
| --- | --- | --- | --- | --- | --- | --- |
| 1 | `/api/v76/user/homePageBaseUserInfo?uid=` | GET run | 200 | 10000 成功 | **confirmed** | `055551/01-p1-home-base-user.http.txt` |
| 2 | `/api/v70390/user/info` | GET run | 200 | 10000 成功 | **confirmed** | `055551/02-p2-user-info.http.txt` |
| 3 | `/api/v69/student/get/class` | GET run | 200 | 10000 成功 | **confirmed** | `055551/03-p3-student-class.http.txt` |
| 4 | `/api/v70230/runnings/records` | POST run | 200 | 10000 成功 | **confirmed** | `055551/04-p4-run-records.http.txt` |
| 5 | `/api/v70320/runnings/get_one_record` | POST run | 200 | 10000 成功 | **confirmed** | `055732/01-p5-one-record-rrid1.http.txt` |
| 6a | `/api/v55/runnings/recordssummary/semester` `{"sid":0}` | POST run | 200 | 10000 成功 | **confirmed**（但 `sid=0` 返回全零） | `055551/05-p6-record-summary.http.txt` |
| 6b | 同上 `{"sid":<当前学期>}` | POST run | 200 | 10000 成功 | **confirmed** | `060008/01-p6b-record-summary-sid9617.http.txt` |
| 7a | `/api/v41/running/getPersonalSemesterInfo` `{"sid":0}` | POST run | 200 | 10000 成功 | **confirmed** | `055551/06-p7-personal-semester-sid0.http.txt` |
| 7b | 同上 `{}`（空对象兜底） | POST run | 200 | 10000 成功 | **confirmed**（与 7a 逐字节相同） | `055732/03-p7b-personal-semester-empty.http.txt` |
| 7c | 同上 `{"sid":<当前学期>}` | POST run | 200 | 10000 成功 | **confirmed**（三项完全一致） | `060008/02-p7c-personal-semester-sid9617.http.txt` |
| 8 | `/api/v61101/campus/zonelist?unid=` | GET run | 200 | 10000 成功 | **confirmed** | `055551/07-p8-campus-zonelist.http.txt` |
| 9 | `/api/v1/getGeoFenceForRun` | POST run | 200 | 10000 成功 | **confirmed** | `055551/08-p9-geofence-run.http.txt` |
| 10 | `/api/v560/get/{key}/distance/{distance}` | POST run | 200 | **10137 请求不合法** | **business-error**（路由+鉴权通） | `055551/09-p10-five-points.http.txt` |
| 11 | `/api/v70300/message/allUnreadNum` | GET **discovery** | — | — | **not-tested（跨域未测）** | — |
| 11b | `/api/v70300/message/allUnreadNum` | GET **run（错域，对照用）** | 200 | 10000 成功 | 路由存在，但**不是生产路径** | `055551/10-p11-*`、`055827/02-p13-*` |
| 12 | `/api/v77/home/page` | POST run | 200 | 10000 成功 | **confirmed**（P1，已做） | `055827/01-p12-home-page.http.txt` |

写操作未测（未测原因：写操作，会改真实账号状态）：`v67/student/choose/class`、
`v43/student/cancel/class`、`v70100/run/calendar/add`、`v55/university/campusid`、
任何 delete/save/upload。

## 每条：请求形状与响应结构

> 字段列表 = 真实响应里出现过的 key 全集（数组只取第一项；同一对象类型内 key 取并集）。
> 类型用 JSON 字面类型，`null` 表示这次返回确实是 null（不代表字段类型是 null）。

### 1. `GET /api/v76/user/homePageBaseUserInfo?uid=<uid>`

请求：无 body，query `uid`（**整数形字符串**，服务端接受）。
响应 `data` 是**单个对象**，9 个字段：

| 字段 | 类型 | 样例 |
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

注意 `uid` 返回的是 **string**，而 `v70390/user/info` 里 `uid` 也是 string。

### 2. `GET /api/v70390/user/info`

请求：无 body、无 query。响应 `data` 是 `UserInfo` 单对象，**52 个字段**
（`uid` string、`username` string、`name` string、`unid` int、`campusName` string、
`sex` int、`icon` string、`campusId` **string**、`depart` string、`enrollmentYear` int、
`nickname` string、`role` int、`nameSecret`/`departmentSecret`/`yearSecret` int、
`registed` bool、`token` **null**（登录后这个接口不再下发 token）、`alias` string、
`userTag` string（`校区,性别,年份` 逗号拼接）、`departmentId` int、`infoComplete` bool、
`completeType` int、`hasEnum` bool、`height`/`weight` **float**、`gradeClass` string、
`classId` int、`showClassEnum` bool、`specialUser` bool、`birthday` null、`talent` bool、
`canUploadVideo` bool、`bindingWechat`/`bindingQQ`/`bindingApple` bool、`activateEmail` bool、
`email` null、`bindingHuaWei` bool、`telephone` string、`adVisible` bool、`creationEnable` bool、
`roleName` null、`accountBinding` null、`homePicture` null、`privilegeUser` bool、
`startTime`/`endTime` null、`headPendantUrl` null、`showCreditScore` bool、`creditScore` int、
`psign` string、`bicon` string）。

### 3. `GET /api/v69/student/get/class`

请求：无 body、无 query。响应 `data` 是对象，6 个字段：

- `startTime` / `endTime` / `systemTime`：**这次全部 null**（`Long` 但没填）
- `semesterName`：string，`2026-2027-1`
- `quitClass`：int（这次 =1）
- `teacherResModels`：array[36] of object（5 字段）
  - `mid` int，`teacherName` string，`campusId` **string**（数字形态），
    `myTeacher` bool，`classResModels` array of object
    - `cid` int，`className` string，`myClass` bool，`maxStudent` int（-1 = 不限），
      `studentCount` int

这 36 个老师 / 全部班级 `myTeacher=false`、`myClass=false`——**这是全校教师-班级目录，
不是本人班级**。客户端不要把它当"我的课"渲染。

### 4. `POST /api/v70230/runnings/records`

请求 body（`RunHistoryPImpl.java:2044-2048`）：
`{"pageNum":1,"pageSize":20,"sid":0,"type":1}`（sid=0 全学期，type=1 全部）。
响应 `data` 是**数组**，这次 9 条，每条 19 个 key（不是 `RunHistoryBean` 的 21 个）：

| 字段 | JSON 字面类型 | 样例 |
| --- | --- | --- |
| `rrid` | int | 1348067741 |
| `uuid` | string | 36 位 UUID |
| `sportType` | int | 1 |
| `totalTime` | **int** | 2609（秒） |
| `totalDis` | **float** | 6168.0（米，带 `.0`） |
| `startTime` / `stopTime` | int (epoch ms) | — |
| `complete` | bool | true |
| `recordUrl` | null | — |
| `prizeName` | null | — |
| `status` | int | 0 |
| `avgStepFreq` | int | 117 |
| `appealStatus` | int | 0 |
| `stepFreqStatus` | int | 0 |
| `validDis` | **float** | 6168.0 |
| `validTime` | **int** | 2609 |
| `themeImg` / `type` / `prize` | null | — |

### 5. `POST /api/v70320/runnings/get_one_record`

请求 body：`{"rrid": <上一条拿到的真实 rrid>}`（**只需要 rrid**，uuid/calculateBadge 可省略）。
响应 `data` = `RunHistoryDetailBean`，**53 个 key**（含继承自 RunHistoryBean 的 19 个）：

标量：`rrid` int、`sportType` int、`totalTime` **float**、`totalDis` **float**、`speed` float、
`startTime`/`stopTime` int(ms)、`complete` bool、`status` int、`avgStepFreq` int、
`appealStatus` int、`appealStatusInfo` string、`canAppeal` **int**（不是 bool）、
`stepFreqStatus` int、`statusInfo` string、`calorie` int、`isCheat` int、`policy` int、
`validTime` **int**、`validDis` **float**、`jsonFromObs` int、`uuid` string、`address` string、
`avgPower` int、`totalAscent` int、`totalDescent` int、`groundContactTime` int、
`verticalOscillation` int、`avgHeartRate` int、`restHeartRate` int、`maxHeartRate` int、
`vo2max` int、`totalSteps` int、`selDistance` **float**（1.0，不是 int）。
可空：`allLocJson`、`segmentJson`、`recordUrl`、`prizeName`、`badgeId`、`badgeURL`、
`homeAirdropImage`、`clickLinkNew`、`goalType`、`goalValue`、`themeImg`、`type`、`prize`。
数组：`reasonList` array[5] of `{complete:bool, reason:string, iconUrl:string,
completeStatus:int, type:int}`；`prizeList` array[0]；`photoList` array[0]；
另实测有两个不在 `docs/16` §9 里的标量 `speedTop`**float**、`speedBottom`**float**、
`stepTop`/`stepBottom` int。
另外 `fivePointJson` 是 **string**（这次 `""`），不是对象。

### 6. `POST /api/v55/runnings/recordssummary/semester`

请求 body：`{"sid": <int>}`。
- `sid=0` → `{"semesterDis":0,"semesterValidDis":0,"sname":"","semesterCount":0,"semesterValidCount":0}`
  （全零，`sname` 空串——**不是错误**，业务码仍是 10000）
- `sid=<当前学期 9617>` → `{"semesterDis":6168,"semesterValidDis":6168,"sname":"2026-2027-1","semesterCount":0,"semesterValidCount":0}`

类型：5 个字段**全是 int / string**（`semesterDis`、`semesterValidDis` int 米；
`sname` string；`semesterCount`、`semesterValidCount` int）。注意：即使本学期有 1 条有效跑步，
`semesterCount`/`semesterValidCount` 仍为 0——这两个计数口径和 `records` 的条数不一致。

### 7. `POST /api/v41/running/getPersonalSemesterInfo`

请求 body 三种都试了：`{"sid":0}`、`{}`、`{"sid":9617}`。**三者响应逐字节相同**，
说明服务端**忽略 body**，直接按登录态返回当前学期。响应 `data` 7 个字段：

| 字段 | 类型 | 值 |
| --- | --- | --- |
| `sid` | int | 9617 |
| `sname` | string | `2026-2027-1` |
| `startDate` / `endDate` | int (epoch ms) | — |
| `semesterGoal` | int | 0 |
| `semesterValid` | int | 6168 |
| `goalMethod` | int | 2 |

对比 `v77/home/page` 的 `semesterInfoModel`（见 §12）：同一个学期的
`semesterGoal` 在 home 里是 **100000.0（float，米）**，在这里是 **0（int）**；
`goalMethod` home=0 / 这里=2。**两个接口的目标值不一致**，客户端拿目标只能用 home 的那个
（`v41` 这个字段在这套账号上是假的）。

### 8. `GET /api/v61101/campus/zonelist?unid=<unid>`

请求：query `unid`（这次是字符串形态的数字）。响应 `data` 是数组，4 个元素，每元素 3 个 key：

`name` string（校区名）、`unid` int、`allowChange` bool。
**没有 `isSelected`**（实体类有，线上不返回）。

### 9. `POST /api/v1/getGeoFenceForRun`

请求 body 从反编译恢复：`{"geoFenceUpdateTime":0}`
（`CommonApiManager$getGeoFenceForRun$1.java:42`，key 是 `geoFenceUpdateTime`，long）。
响应 `data` 是对象，2 个 key：

- `updateTime` int (epoch ms)
- `geoFences` array[1] of object，3 个 key：
  - `id` **int**、`name` string、`points` **array[37] of object**
  - points 每项 5 个 key：`lon` float、`lat` float、`glon` float、`glat` float、
    `pointsNumber` **int**（1..37 递增）

这是**跑区多边形**（首个顶点不在末尾重复），客户端 `GeoFenceBean2`/`GeoFence`/`Point`
解析字段名与线上完全一致。

### 10. `POST /api/v560/get/{key}/distance/{distance}`

请求：路径 `key=1`（`CommonApiManager$requestFivePoint$1.java:93` 硬编码）、`distance=2000`；
body 按 `CommonApiManager$requestFivePoint$1.java:77-84` 的 7 个 key
（`longitude`、`latitude`、`selectedUnid`、`uuid`、`runec`、`runAreaId`、`sign`）。
结果：**HTTP 200 + 业务码 10137 `请求不合法`，`data:null`**。

判定 `business-error`：路由和鉴权都通了（不是 401/404），拒绝发生在业务层。
原因大概率是 `runAreaId=0` / `runec=""` / `sign` 空（`sign = Utils.OooO0Oo(url)`，
是客户端对 `http://run.gxapp.iydsj.com/api/...` 做的 native 签名，探针给不了）——
这三点只有真正进入一次跑步会话、拿到 run policy 之后才有值。
**能用于客户端的结论：这个接口必须活在跑步会话里，不能离线取点位。**

### 11. `GET /api/v70300/message/allUnreadNum` —— 跨域未测

`EndpointProbe` 的 base 是 `BuildConfig.SPORTS_WORLD_API_BASE_URL`（run 域），
没有覆盖域名的手段；文首硬规则也不允许我为了测这一条去改探针之外的代码。
所以**生产路径（discovery 域）未测**。

对照实验（明确标注为"错域"）：在 run 域上打同一个路径，两次都是
`HTTP 200 {"error":10000,"data":1}`。说明 run 域**也挂了**这个路由并返回了一样的整型；
但生产客户端走的是 `https://discovery.gxapp.iydsj.com`（`CommonServerManager.java:75`），
**这条不能拿来当 discovery 的确认证据**，只能说明"run 侧镜像存在"。

### 12. `POST /api/v77/home/page`（P1）

请求 body 必须给 **`{}`**：`EndpointProbe` 在 body 为 null 时走 `Request.Builder.method("POST", null)`，
OkHttp 会抛 `IllegalArgumentException: method POST must have a request body`（第一次跑就撞了，
见 `055732/04-p12-home-page.http.txt` 的异常记录；第二次补 `{}` 后成功）。
响应 `data` 是对象，12 个 key，和 `HomePageInfo` 实体一一对应：

- `semesterInfoModel`：12 字段（`sid` int、`sname` string、`startDate`/`endDate` int、
  `semesterGoal` **float**、`semesterGoalCount` int、`goalMethod` int、
  `morningSemesterGoal` **float**、`morningSemesterGoalCount` int、`morningGoalMethod` int、
  `daysGoal` int、`daysGoalStandardMeter` **float**）
- `schoolInfoModel`：`name` string、`members` int、`schoolPicUrls` array、
  `adPositionPlatform` string
- `runModeModel` / `morningRunModeModel`：`freedomRunCalculate` bool
- `runModel`：9 字段，`totalDis`/`validTotalDis`/`morningTotalDis`/`morningValidTotalDis`
  **float（公里，不是米：6.168）**，其余 int
- `semesterInfo`：array[20] of `{sid, sname, startDate, endDate}`
- `configModel`：17 字段（广告位 / 浮窗 / 入口图，全部按实体顺序）
- `todayRunner`：`number` int、`avatarUrls` array[string]
- `shouldSign` bool、`openDiana` bool、`showFreeRunEnableSwitch` bool、`isSigned` **int**

## 字段名与 `docs/16` §9 实体字段表不一致的地方（客户端解析器要改）

以下全部是 **live 响应 vs 反编译实体** 的差集，`live-only` = 线上有、实体没有；
`dex-only` = 实体有、这次 live 没返回（可能是这次数据为空，不一定是字段不存在，
已按"这次没出现"而不是"字段错"来判断，但只要客户端是**严格反序列化**就必须知道它可能缺）。

| 实体 | live-only（线上多出来的 key） | dex-only（这次没出现的字段） |
| --- | --- | --- |
| `BaseUserInfoEntity` | — | `authorType` |
| `UserInfo` | **`bicon`**、**`bindingApple`**、**`bindingHuaWei`**、**`telephone`** | `bIcon`、`given`、`grade`、`isDialogShowEnable`、`logout`、`nick`、`psw`、`recommendEnable`、`timestamp` |
| `RunHistoryBean`（列表项） | **`avgStepFreq`**、**`stepFreqStatus`** | `flag`、`isUpload`、`recordId`、`speed` |
| `RunHistoryDetailBean`（+继承 RunHistoryBean） | **`avgHeartRate`**、**`groundContactTime`**、**`maxHeartRate`**、**`restHeartRate`**、**`totalDescent`**、**`verticalOscillation`**、**`vo2max`** | `checkInterval`、`errorCode`、`faceCheck`、`flag`、`geeToken`、`getPrize`、`goalId`、`isUpload`、`more`、`prize`、`recordId`、`roomId`、`selMinRunTime`、`selectedUnid`、`signature`、`themeImg`、`timeInterval`、`type`、`uid`、`unauthorized`、`unqualifiedRate`、`useMobilityTools` |
| `MyCampusBean` | — | `isSelected` |
| `GeoFencesBean`（`getGeoFenceForRun` 用 `GeoFenceBean2` 的 `GeoFence/Point`，这条只作对照） | — | `distance` |
| `SchoolInfoModel` | **`members`**、**`adPositionPlatform`** | — |
| `SemesterInfo`（home `semesterInfo[]`） | — | `viewType` |

其它**类型级**不一致（不是字段名，但同样会让解析器出错）：

1. `UserInfo.uid` / `username` / `BaseUserInfoEntity.uid`：**线上是 string**，实体是 `int`。
   客户端 `SessionStore.uid` 是 Int——现在能跑是因为 Gson 把数字串读成 int 也能过，
   但 `homePageBaseUserInfo?uid=` 拼 query 时如果直接 `toString()` 恰好是对的；
   任何把 `uid` 当数字做算术/比较的地方要注意是字符串。
2. `campusId`、`departmentId` 之外的 id：`campusId` 是 **string**（"<campusId>"），
   `TeacherResModel.campusId` 也是 string，**不要当 int**。
3. `RunHistoryBean.totalDis` / `validDis`：**线上是 float（6168.0）**，实体是 `int`。
   `RunHistoryDetailBean.totalTime` 线上 float、`validTime` 线上 int；
   `selDistance` 线上 float（1.0），实体 `int`。用 `int` 字段接会丢精度或抛
   `NumberFormatException`（Gson 会容忍 6168.0→int，但 `6.168` 这种就危险）。
4. `RunHistoryDetailBean.canAppeal` 是 **int**（0/1），`AppealStatus` 系列是 int 常量，
   不是 boolean。
5. `getGeoFenceForRun` 的 `geoFences[].points[]` 是 **`lon/lat/glon/glat`**，
   而 `GeoFencesBean.points[]`（`GeoFencesPointBean`）的字段是 `lat/lng/glat/glng`。
   线上走的是 `GeoFenceBean2`（`Point` 类），只有 `GeoFenceBean2` 那条会命中；
   如果客户端按 `GeoFencesPointBean` 解析会拿不到 `lng`/`glng`。
6. `TeaClassResModel.startTime/endTime/systemTime` 这次**全是 null**，但实体是 `Long`；
   如果客户端用 `long` 基本类型会 NPE/0 值，要用 `Long?`。
7. `home/page` 的 `runModel.totalDis` 是 **公里 float**（6.168），而
   `recordssummary/semester.semesterDis` 是 **米 int**（6168）——同名不同单位，别混用。
8. `v41/getPersonalSemesterInfo` 的 `semesterGoal` 是 int 且为 0，`goalMethod`=2；
   `home/page.semesterInfoModel.semesterGoal` 是 100000.0 float、`goalMethod`=0。
   同一个值两处不一致，**目标值以 home 为准**。

## 升级建议（给编排者合并，不直接改 `endpoint-catalog.json`）

`analysis/api/endpoint-catalog.json` 目前 87 条，其中 18 条 `unconfirmed`。按本轮实测：

| catalog id | 现行 confidence | 建议 | 依据 |
| --- | --- | --- | --- |
| `run.home_page_base_user` | unconfirmed | **confirmed** | 200/10000，结构见 §1 |
| `run.semester_record_summary` | unconfirmed | **confirmed** | 200/10000；**并且要修正 notes**：`sid=0` 不是"全校视图"而是**全零空对象**，要拿数据必须传当前 `sid`（§6） |
| `teacher.student_get_class` | unconfirmed | **confirmed** | 200/10000，36 个老师全 `myTeacher=false`（§3） |
| `run.history_records` | unconfirmed | **confirmed** | 200/10000，9 条（§4） |
| `run.history_get_one_record` | unconfirmed | **confirmed** | 200/10000，53 字段（§5） |
| `run.campus_zone_list` | unconfirmed | **保持 unconfirmed / 改判 absent** | 本轮**没重测**（上一轮已证 404，`docs/16` §2.1）；建议直接标 `absent`，替换为 `v61101/campus/zonelist` |
| `run.five_points_by_distance` | unconfirmed | **business-error（路由+鉴权确认）** | 200/10137，§10；契约仍缺，需在跑步会话内取 |
| `user.v61101_campus_zonelist` | unconfirmed | **confirmed** | 200/10000，4 条（§8） |
| `run.geofence_for_run` | unconfirmed | **confirmed** | 200/10000，body `{"geoFenceUpdateTime":0}`（§9） |
| `run.v77_home_page` | unconfirmed | **confirmed** | 200/10000，body 必须 `{}`（§12） |
| `message.all_unread_num` | unconfirmed | **保持 unconfirmed（跨域未测）** | 本轮无法在 discovery 域复现；run 域的 10000 **不算数** |
| `run.destination_run_points` | unconfirmed | 本轮**未测**（410 未在必测清单） | 上一轮 404 |
| `run.five_points_by_room` | unconfirmed | 本轮**未测** | 上一轮 401 |
| `run.calendar_add` | unconfirmed | **未测原因：写操作** | — |
| `teacher.student_choose_class` | unconfirmed | **未测原因：写操作** | — |
| `teacher.student_cancel_class` | unconfirmed | **未测原因：写操作** | — |
| `run.university_campusid` | unconfirmed | **未测原因：写操作**（会改校区绑定） | — |
| `teacher.teacher_get_student` | unconfirmed | 本轮**未测**（老师端，非 P0） | — |

**catalog 里没有、但本轮已确认的两条**（建议新增）：

| 建议 id | 端点 | 判定 |
| --- | --- | --- |
| `user.info_v70390` | `GET /api/v70390/user/info` | confirmed（52 字段，§2） |
| `semester.personal_semester_info` | `POST /api/v41/running/getPersonalSemesterInfo` | confirmed（body 被忽略，§7） |

## 卡点与未测说明

1. **跨域**：`EndpointProbe` 只能用 run 域，`message/allUnreadNum` 的 discovery 路径测不了。
   要测只能在 `EndpointProbe` 里加一个 `host` 覆盖字段（本轮按硬规则没改产品代码）。
2. **业务拒绝**：`v560/get/{key}/distance/{distance}` 拿到 10137，缺的是跑步会话里的
   `runAreaId`/`runec`/`sign`，离线拿不到。
3. **写操作**：清单里 4 条一律跳过，没有发过一个会改账号状态的请求。
4. **探针行为**：`EndpointProbe` 在 body 为 null 的 POST 上会抛
   `IllegalArgumentException: method POST must have a request body`（OkHttp 限制）。
   本轮没改探针，用 `"body":{}` 绕过；如果以后要测无 body 的 POST，
   应该改 `Which method` 那段用 `.post(ByteArray(0).toRequestBody(null))`。
5. **会话稳定性**：第一次冷启动因为 `/files/autologin.json` 里是旧凭据，`v70100/login`
   返回 10175「账号或密码错误」，`session_store.xml` 不存在——按任务书执行
   `cp autologin.real.json autologin.json` 后重新冷启动，登录 200/10000，会话建立成功。
