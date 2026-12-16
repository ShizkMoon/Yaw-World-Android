---
name: api-endpoint-contracts
description: 89 条端点全景表（分级/域/路径）、逐端点实测字段表（类型/单位/陷阱）、跨端点关系、absent 端点、写操作禁令
updated: 2026-12-16
---

# 端点契约（全景表 + 逐端点实测字段表）

> 本篇是 89 条端点的唯一来源（原机器可读骨架 `analysis/api/endpoint-catalog.json`、关系表 `endpoint-relations.json` 与实测汇总 `live-probe-results.json` 已于 2026-11-26 吸收进本篇后删除，原文随 git 历史可考）。字段类型、单位与陷阱只在本篇与 [[run-session-contract]]。静态证据的字段名来自反编译实体（502 个类，见 [[analysis-target]]），标注「实体推断」的未经服务端对拍。探针原始输出曾按时间戳批次入库（`analysis/api/probe-out/`），2026-11-26 起不再入库——全部结论已并进本篇与 [[run-session-contract]]，批次实验设计见下方「探针批次地图」。

## confidence 分级（六级）

`confirmed` = 有真实请求/响应证据（2026-10-30 真实账号 live probe 拿到 HTTP 200 + error=10000）；`static` = 只有反编译/字符串池/AOT 证据，从未对其发出过真实请求（细分 static_basis：dart_aot 69 / dex 3 / dart_aot+dex）；`routed` = 路由存在（401 ClientParameterException 或 500 版本号错误回显 path）但未鉴权验证成功——多为写操作刻意未测，不能当可用端点；`absent` = 404 路由不存在；`business-error` = 路由与鉴权都通但业务码拒绝（如 10137 sign 错）；`unconfirmed` = 未探测过或刻意未测——不能被当作可用端点。当前分布：**10 confirmed / 72 static / 3 routed / 2 absent / 2 business-error / 0 unconfirmed**。

## 探针批次地图（2026-10-30 真实账号采集）

探针原始输出是 2026-10-30 一天内对服务端的系统性证据采集（`ShizkMoon` 的真实账号，`gh.shizkmoon.yawworld.debug` 探针，原文随 git 历史可考）。四组差分实验，组内是「同一 spec 换一个变量重跑」：

| 组 | 批次（时间戳前缀） | 变量 | 验证什么 | 结论落点 |
| --- | --- | --- | --- | --- |
| 首轮摸底 | 055551 → 055732 → 055827 → 060008（续跑） | 无（带真实会话逐端点打一遍）；060008 把 sid=0 修正为真实 sid=9617 重测 | 各 confirmed 端点的响应形状（9 键 / 52 键 / 19 键×9 条等） | 本篇逐端点字段表（16 case 汇总曾存 `live-probe-results.json`，已删） |
| 路由存在性 | 073104、082355（同构） | 未登录冷启动 + 已知路由对照 + 伪造路径对照 | 401+path 回显=路由存在、404+"No message available"=不存在；082355 专扫 destinationRun/points 的 8 个路径变体全 404 → absent 实锤 | [[api-contract-basics]]「路由探测判据」、本篇 absent 行 |
| 带鉴权重跑 | 093041 | 073104 同 spec 补真 token | 取点 200/10000 返回 5 点；空 sign 与错 path 的 sign 都 10137 → sign 必须对且与 path 绑定；five/points 的 roomId 语义 | [[run-session-contract]]、README 已知限制 #2 |
| runModePolicy 全扫 | 094135、094106（同构，前者全量后者交叉） | runMode 0–9 / selectUnid 18401–18404 交叉 | `policy ∈ {0,1}` 恒定、`runAreaModels` 恒 null → 服务端当前不下发 policy=2（排除「只是这个校区」） | [[run-session-contract]] policy 节、README 已知限制 #1 |

## 89 条全景表

非 static 的 17 条逐一有专属小节（见下方各节）；72 条 static 全部来自反编译（Java dex 或 Dart AOT），从未打过真实请求。static 按业务域分组（域 = discovery 除非另注）：

| 分组 | 条目 |
| --- | --- |
| 动态 feed（13） | `POST api/v70300/community/dynamic/{delete, draft/delete, draft/list, dynamic/share, like, publish(v70390), report(v70370)}`；feed 三入口 `feed/{follow, recommend, topic}`（fetchFeed 三元选择同一 post() 调用点）+ `GET feed/recommend/unread` + `feed/user`（个人主页 feed，body 含 pageNum/pageSize/userId/sortType/topicId）+ `POST api/v70380/community/dynamic/running/record`（跑步记录选择器，body `{pageNum, pageSize:40}`，响应 `RunRecordListPageResult`） |
| 评论（6） | `POST api/comment/v70300/{delete, like}`、`v70320/{list, sub/list}`、`v70370/quickComment/{list, track}` |
| 消息（9） | `GET api/v70300/message/{commentList, creatorList, followList, likeList, systemList, unreadSummary, allUnreadNum}`、`v70310/message/competitionList`、`v70370/message/sportMeetList`。`allUnreadNum` 的 `data` 是裸数字；生产路径在 discovery 域，run 域同路径 200 不能当证据 |
| 赛事与支付（14） | `POST api/competition/{detail, list, myList, order/cancel, order/detail, packageGroup, register, share}`、`GET competition/switch`、`POST api/pay/v70310/app`、`GET/POST api/v70310/competition/finishPrize{, /claim, /registrationOrder}`、`POST api/v70370/user/award/honorWall` |
| 话题（6） | `POST api/topic/v70300/choose/list`、`v70320/random/list`、`v70380/{home/hot/board, list}`、`api/v70380/topic/{details, status}` |
| 收货地址（6） | `api/v70310/user/deliveryAddress/{default(GET), delete, list(GET), regions(GET), save, setDefault}` |
| 用户关系（8） | `POST api/user/interest/v70300/{edit(body targetUid/editType), list(body uid/lastInterestTime/pageSize:40/queryType/nickName…)}`、`v70320/suggest/{close, list}(body {type})`、`api/user/mention/v70320/{list, search/list}`、`api/v70370/user/block/{edit(body uid/operateType), list(body pageNum/pageSize:40)}` |
| Flutter 侧用户资料（3） | `GET api/v70300/user/homePageBaseUserInfo`（run 域 v76 已 confirmed，见下；discovery 域同代是 Flutter 主路径，query uid 省略时取缓存自己）、`GET api/v70300/user/isUserBanned`（封禁守卫；2026-12-09 已实测 confirmed，见「用户与个人信息」专属小节）、`GET api/v70380/user/homePageExtendedInfo`（扩展统计/邀请/特权字段） |
| 其余散条（7） | `POST api/v70260/runnings/get_one_record`（run 域，Dart 侧详情，body `{rrid, uuid(空串截尾), calculateBadge:false}`，响应 `Map<String,dynamic>`）、`POST api/obs/temporary/url`（run 域，见「OBS 与上传」）、`POST api/v70100/run/calendar/add`（run 域，**写操作**，body 在 dex 不可见且 opaque——只读客户端不要调）、`POST api/v43/teacher/get/student`（run 域，教师点名册，body `{cid}` 唯一键）、`GET api/v70390/shareTemplate/list`、`POST api/v70340/resource/slot/list`、`POST api/v4/upload/image/2`（明文豁免名单成员） |

## 用户与个人信息

### `GET api/v70390/user/info`（confirmed，52 键）

完整个人信息的**主端点**，无 body 无 query。陷阱：`uid`/`campusId` 是 **string**（别做算术）；性别键名是 **`sex`** 不是 `gender`；院系键名是 **`depart`** 不是 `departmentName`；**`token` 恒 null**（登录后不再下发，别从这里取 token）；`height/weight` 是 float；头像线上是 **`bicon`**（实体写 `bIcon`，两个 key 都要接）。线上有实体没有的键：`bicon`、`bindingApple`、`bindingHuaWei`、`telephone`；实体有线上没回的：`bIcon, given, grade, isDialogShowEnable, logout, nick, psw, recommendEnable, timestamp`。全键清单（52）：uid, username, name, unid, campusName, sex, icon, campusId, depart, enrollmentYear, nickname, role, nameSecret, departmentSecret, yearSecret, registed, token(null), alias, userTag（逗号拼接校区/性别/年级）, departmentId, infoComplete, completeType, hasEnum, height, weight, gradeClass, classId, showClassEnum, specialUser, talent, birthday(null), canUploadVideo, bindingWechat, bindingQQ, bindingApple, activateEmail, bindingHuaWei, email(null), telephone, adVisible, creationEnable, roleName(null), accountBinding(null), homePicture(null), startTime(null), endTime(null), headPendantUrl(null), privilegeUser, showCreditScore, creditScore, psign, bicon。

### `GET api/v76/user/homePageBaseUserInfo?uid=`（confirmed，9 键）

user/info 的回退。9 键：`gender/name/perSign/campusName/departmentName/enrollmentYear/icon/uid/bicon`，全部同一轮形状：gender(int)、name/perSign/campusName/departmentName/icon/bicon(string)、enrollmentYear(int)、uid(**string** 8 位)。实体 `authorType` 线上不返回。`?uid=` 传整数形字符串服务端接受。历史上出现过的一次 401 是旧会话 token 过期，不是契约失败。

**头像两键的行为（2026-12-07 实测，uid=14859797 未设过头像）**：`icon` 与 `bicon` 同步返回**空串**——默认头像没有占位 URL，客户端必须自己渲染占位（现有昵称尾字做法仍然必要）。设置过头像的用户两键的值是**头像仓库的完整 URL**（同一仓库 `swapp-image.gxapp.iydsj.com/user-head-img/<日期>/<hash>.<jpg|jpeg|png>` 的实证见 home/page 的 `todayRunner.avatarUrls`；设头像后 user/info 两键的具体值未直接实测，是同仓库 URL 属推断）。

**头像仓库可下载性（同轮实测）**：`https://swapp-image.gxapp.iydsj.com/user-head-img/…` GET 200、`image/jpeg`（65 KB 样本）；**老域名 `http://swapp-images.iydsj.com`（无 gxapp，2019 年存量 URL）GET 404**——存量头像 URL 会失效，头像显示必须有加载失败回退。`avatarUrls` 里 http/https 混杂、三个域名并存（swapp-image.gxapp.iydsj.com / swapp-images.iydsj.com）。`GET api/v70300/message/{commentList,likeList}`（discovery 域）响应形状 `data:{hasMore,lastId,list:[]}`（本账号无人互动，列表空，未见作者头像形状）。

### `GET api/v70300/user/isUserBanned`（confirmed，2026-12-09）

裸 bool：`data` 是 `false`/`true` 字面量（无对象包裹，实测 5 字节）。run 域与 discovery 域两基址同秒实测均 200/10000（uid 14859797，解封后状态 `false`）。冻结期间（`true` 侧）的形状与解封时间字段未实测——官方跑步页 GO 按钮上方的红色实时倒计时（2026-12-08 月巡冻结现场，用户目击）数据源不在本端点；候选是 user/info 的 `startTime`/`endTime`（该两键解封后线上恒 null，冻结时可能被填上，置信级：推断），下次冻结发生时以 user/info + 本端点同刻对拍定谳。

### `GET api/v70103/university/getUserInformation`（static）

换校前查询（ChangeCampusBean），无参。

### `GET api/v70300/message/allUnreadNum`（static，跨域未测）

`data` 是裸数字。生产路径在 discovery 域，run 域同路径 200 不能当证据。

## 老师与选课

### `GET api/v69/student/get/class`（confirmed）

无参数（按 token 认人）。响应 `TeaClassResModel`：`{startTime, endTime, systemTime（**Long?，实测整轮 null**—— lateinit 未填充，别用原生 long 接）, semesterName, quitClass, teacherResModels[]}`。每老师 5 键 `mid`(int 老师主键)/`teacherName`/`campusId`(string，**实为教职工号**——官方「选择授课老师」页姓名下方那串数字，2026-12-08 现网逐行比对一致，不是校区 id)/`myTeacher`(bool)/`classResModels[]`；每班 5 键 `cid/className/myClass/maxStudent(-1=不限)/studentCount`。

**这是全校目录不是「我的课」**：实测 36 个老师全 `myTeacher=false`。绑定态唯一可靠来源是这里的 `myTeacher`/`myClass` 布尔（见 [[run-gate-and-abandon]]）。绑定只有选老师 + 选课：实体没有职称/评分字段，也没有院系这一项，不要编造。没有独立的搜索老师接口。**绑定后的回读形状变化**（解析必须容错）：绑定老师的 `classResModels` 只剩 `myClass:true` 的班，且 `maxStudent`/`studentCount` 从数值变 **null**。`quitClass:1` **不挡服务端绑定**（回读恒 1 但 choose/class 照样成功）——退出标记与能否重选不是同一门禁。

### `POST api/v67/student/choose/class`（写操作，body 已实测 confirmed）

body `{cid:<int 班级id>, mid:<int 老师id>}`——2026-10-30 真实账号实测回 10000 且 v69 回读翻转；键序不影响解析。响应 `BasicBean<String>`。`mid` 与 `cid` 两个命名空间差一个量级，且与 `UserInfo.classId`（行政班级）**不同域**。

### `POST api/v43/student/cancel/class`（写操作，confirmed）

**无 body**（服务端按 token 撤销）。响应 `BasicBean<String>`。写操作纪律见下方「写操作与 routed 端点」。

## 学期与记录

### `POST api/v41/running/getPersonalSemesterInfo`（confirmed，响应形状）

**body 被服务端忽略**（`{"sid":0}`/`{}`/真实 sid 三种响应逐字节相同）——服务端按登录账号的当前学期作答。返回 `sid/sname/startDate/endDate(epoch 毫秒)/semesterValid(米)/semesterGoal/**0（本账号是假值，别用）**/goalMethod`。**学期目标只能从 home/page 拿**（见下）——同一学期这条回 `semesterGoal=0`、`goalMethod=2`，home/page 回 `100000.0` float、`goalMethod=0`，两处矛盾时以 home/page 为准。

### `POST api/v77/home/page`（confirmed）

**body 必须显式 `{}`**（body 为 null 时 OkHttp 直接抛 `IllegalArgumentException: method POST must have a request body`）。data 12 键：`semesterInfoModel`（12 字段，`semesterGoal` **float 米**=100000.0、`goalMethod`=0）、`schoolInfoModel`（name/members/schoolPicUrls/adPositionPlatform）、`runModeModel`/`morningRunModeModel`（freedomRunCalculate）、`runModel`（`totalDis/validTotalDis/morningTotalDis/morningValidTotalDis` 是 **float 公里**=6.168，其余 int）、`semesterInfo`（array[20] of `{sid, sname, startDate, endDate}`，起止是 **epoch 毫秒**——entity `homepage.SemesterInfo` 的 long（mxParser `OooO0o(long)`，2026-12-16 学期窗官方退化实现时按实体定谳））、`configModel`（17 字段，运营位/悬浮窗配置）、`todayRunner`（number int + avatarUrls[]）、`shouldSign(bool)`、`openDiana(bool)`、`showFreeRunEnableSwitch(bool)`、`isSigned`(**int**)。`semesterInfoModel.sid` 是**学期 sid 的唯一准确来源**；`semesterInfoModel.semesterGoal` **学期目标唯一可靠来源**。`runModel.totalDis` 是**公里**（float），与 `semesterDis`（米）不同。

### `POST api/v55/runnings/recordssummary/semester`（confirmed，5 键）

body `{sid}`；**`sid=0` 返回全零空对象**（`{semesterDis:0, semesterValidDis:0, sname:"", semesterCount:0, semesterValidCount:0}`，业务码仍是 10000——是空数据不是错误），必须传当前 sid（来自 get/class 或 home/page）。全部 5 键 int/string，`semesterDis/semesterValidDis` 是**米**；`semesterCount/semesterValidCount` 恒 0——**不能用来判「跑了几次」**（实测本学期有 1 次有效跑计数仍 0），条数以 records 为准。

### `POST api/v70230/runnings/records`（confirmed，19 键×9 条）

body 四字段：`pageNum`(从 1 起)/`pageSize`(硬编码 20)/`sid`(0=全部学期)/`type`(1 全部/2 按月/3 按周)。列表项 19 键（实体 `RunHistoryBean` 是 21，线上少 2）：`rrid(int)/uuid(string 36)/sportType(int)/totalTime(**int 秒**)/totalDis(**float 米**)/startTime/stopTime(epoch **毫秒**)/complete(bool)/recordUrl(null)/prizeName(null)/status(int)/avgStepFreq(int)/appealStatus(int)/stepFreqStatus(int)/validDis(**float 米**)/validTime(**int 秒**)/themeImg(null)/type(null)/prize(null)`。用 int 接 `*Dis` 丢精度。线上有实体没有的键 `avgStepFreq/stepFreqStatus`；实体有线上没回的 `flag/isUpload/recordId/speed`。`rrid` 是详情的主键。

**`status`/`appealStatus` 是复查结论，`complete` 不是**：`status` 0=正常，非 0=复查不通过（2026-12-08 月巡样本 `status=2`，官方列表标「无效」，同条 `complete` 仍为 true）；`appealStatus=4`=申诉未通过。详情同一条对应 `isCheat=1`、`statusInfo=你的跑步成绩已被系统判为可疑`、`reasonList` 里一条 `complete:false` 的「运动数据有问题」。客户端计入与「无效」标签必须吃这两个字段，只看 `complete` 会漏掉巡逻补标。

### `POST api/v70320/runnings/get_one_record`（confirmed，53 键）

详情契约三字段 `uuid/rrid/calculateBadge`（来自反编译）。**别把「只发 rrid 拿到 200」当详情契约**——那是另一个接口（`requestRunCompleteDialogInfo` 完成弹窗分支）。实测只发 `{"rrid": <真实值>}` 即 200/10000；`uuid/calculateBadge` 只影响跑完重算。Dart 侧 `v70260` 同资源未测，两代路径响应形状未必相同。详情陷阱：`totalTime` 是 **float**（列表里是 int）；`canAppeal` 是 **int 0/1** 不是 bool；`fivePointJson` 是**字符串**不是对象；`selDistance` 是 float；`speed` 单位是配速；`isCheat/policy/jsonFromObs` 是 int。完整轨迹**不在这里**——轨迹走 OBS 文件，详情只给汇总。线上另有反编译实体没有的键：`speedTop/speedBottom`（float）、`stepTop/stepBottom`（int）、`reasonList`（array[5] of `{complete(bool), reason(string), iconUrl(string), completeStatus(int), type(int)}`）；实体有线上没回的：`avgHeartRate/groundContactTime/maxHeartRate/restHeartRate/totalDescent/verticalOscillation/vo2max`。该轮可空的键：`allLocJson, segmentJson, recordUrl, prizeName, badgeId, badgeURL, homeAirdropImage, clickLinkNew, goalType, goalValue, themeImg, type, prize`。

## 校区、围栏与取点

### `GET api/v61101/campus/zonelist?unid=`（confirmed，4 条×3 键）

data 是数组（实测 4 条），每条 `name(string)/unid(int)/allowChange(bool)`，**没有多边形也没有 `isSelected`**（实体有但服务端不下发）——跑区轮廓只能用 getGeoFenceForRun。它替代的是已下线的 `v560/running/campusZoneList`（见 absent 小节）。query `unid` 传字符串形数字服务端接受。

### `POST api/v1/getGeoFenceForRun`（confirmed）

body 只有 `{geoFenceUpdateTime}`（0 = 全量），**不含客户端坐标**。响应 `{updateTime(int epoch ms), geoFences:[{id(int), name(string), points[37]}]}`；顶点键是 `lon/lat/glon/glat`（**不是** `lng/glng`，与 `GeoFenceBean2/GeoFence/Point` 精确对应、与 `GeoFencesPointBean` 的 `lat/lng/glat/glng` 不同），优先读 `glon/glat`（GCJ-02）；首顶点不在末尾重复。

### `POST /api/v560/get/{key}/distance/{distance}`（business-error → sign 对即 confirmed）

完整契约见 [[run-session-contract]]。

### absent / 死端点（一句状态）

- `POST api/v560/get/destinationRun/points`：**absent**——带真 token + 真 sign 复现 404 + 8 变体地址族全 404（`destinationRun/points, point, 无尾段, 无 get 段, 尾斜杠, 下划线, 小写` + 伪造对照；同轮已知路由 401）。定点跑在本服务端做不了。静态侧 `type==3`（`RunEndStartViewModel`）确实路由到这条且 **type≠2 无回退**——官方客户端自己调它也会失败。早期「调用方传不出 type=3」的表述是错的，已于 2026-10-30 修正。body 七字段与取点相同（见 [[run-session-contract]]）。
- `POST api/v560/running/campusZoneList`：**absent**（GET 同样 404，与伪造路径 `/api/v99999/does/not/exist` 逐字节同形）；同代 `/api/v560/get/1/distance/2` 与 five/points 都 401，**不是 v560 整代未部署**。调用方 `CommonApiManager.OooOooo` 在该构建里零调用点（死代码）。替代是上面的 zonelist。
- `POST api/v560/{roomId}/get/five/points`：**business-error + App 内死代码**。路由与鉴权都通，但 roomId 喂校区 unid（18402）得 `10601 获取跑步点位出错`、喂 1 得 `-10000` 服务端 NPE（`Source must not be null`）——它要的是真实房间 id，校区 unid 永远不是。`CommonApiManager$getDueRunFivePoint$1` 从不被实例化（type=2 被 `RunSequenceStartViewModel` 路由到 distance 路径）。不要对着它建客户端。body 与取点同一套七字段。
- `POST api/config/preLogin`：登录页前置配置，无 uuid 字段，不要等它拿 uuid。
- `v740…` 系列：任务书笔误，全仓 0 命中。

## 写操作与 routed 端点

`routed` 三条都是**写操作刻意未测**（未授权一条都不发——它们改真实教务/账号状态）：

- `POST api/v55/university/campusid`（routed）：body `{unid, campusid, name, nickname}`（`BindAccountActivity` 构建）。名为 id 实际返回**完整 UserInfo**（校园绑定结果）。写操作未测。
- `POST api/v67/student/choose/class`（routed → 写操作 body 已实测 confirmed）：body `{cid, mid}`——2026-10-30 真实账号实测回 10000 且 v69 回读翻转；键序不影响解析。响应 `BasicBean<String>`。`mid` 与 `cid` 两个命名空间差一个量级，且与 `UserInfo.classId`（行政班级）**不同域**。
- `POST api/v43/student/cancel/class`（routed）：**无 body**（服务端按 token 撤销 token 所属学生的班）。响应 `BasicBean<String>`。

**纪律：写操作（choose/cancel/campusid/calendar/add）未经明确授权一条都不发。**学号语义由 `user/info.campusId` 承载，无独立 studentNo 字段。

## OBS 与上传

### `POST api/obs/temporary/url`（confirmed）

body `{bucketName:"iydsj-hbase-hot", objectKey, method:"Put"|"Get", contentType:"text/plain"}`。返回预签名 URL 与实际要发的请求头（`actualSignedRequestHeaders`）——**OBS 上传不是客户端 HMAC**，签名全由服务端发下来，PUT 时原样带上即可。PUT **不跟随重定向**；403 是答案不是传输错误。

### `POST api/v70260/runnings/save/record`（confirmed）

45 键正文 + 31 字段签名；字段名即 `UploadFormatEntity` 的 Gson 字段名（无 `@SerializedName`，可直接对照）。**键数口径**：正文 45 键是 `bodyOf` 实发的键；entity 镜像里 `UploadFormatEntity` 是 48 setter / 47 字段（差额是 `setSegmentJson` 写 3 个键等一行写多键的情况）——以「发出去的 45」为准对拍。失败码语义与重试链见 [[run-session-contract]]。

### `POST api/v68/indoor/save/record`（static）

室内跑，未实现。旁证（外部参照 7.3.40，2026-11-27）：签名 16 键 `avgStepFreq/complete/latitude/longitude/maxRunTime/minSteps/policy/selRunTime/selectedUnid/sportType(=5)/startTime/stopTime/totalSteps/totalTime/unCompleteReason/uuid`（无 speed/selDistance/calorie 等）；`unCompleteReason`：完成 0、时长不足 10、步数不足 11；OBS 轻量分支 `uid/uuid/step_json` 三键、对象名前缀 `indoor_json/`。旁证级，实现前先用真包或抓包定谳。

## 跨端点关系（7 条，全部来自反编译调用点）

| 关系 | 类型 | 依据 |
| --- | --- | --- |
| `run.home_page_base_user` → `user.home_page_base_info` | same_resource | Java v76（`CommonServer`）vs Dart v70300 同一业务对象的两代路径 |
| `user.home_page_base_info` → `run.home_page_base_user` | fallback | `getSplashUserInfo`（v70300）是主取资料路径；v76 是它失败时的回退 |
| `run.campus_zone_list` → `user.v61101_campus_zonelist` | replaces | campusZoneList 404 已死，v61101/campus/zonelist 是替代（见 absent 小节） |
| `run.history_get_one_record` ↔ `running.get_one_record` | same_resource | Java v70320 vs Dart v70260 同资源两代路径 |
| `run.destination_run_points` → `run.five_points_by_distance` | replaces | destinationRun 分支不可达且路由 404；type==1/2 都解析到 `get/{key}/distance/{distance}` |
| `user.v61101_campus_zonelist` → `run.university_campusid` | prerequisite | zonelist 供给 campusid 绑定所需的 unid |
| `upload.obs_temporary_url` → `run.history_get_one_record` | prerequisite | 轨迹先 PUT OBS 再保存记录；详情经 `jsonFromObs` 回读 |

## 探针采集环境（live-probe 16 case 元数据）

**7.4.21 新端点**（2026-11-27 反编译复核，来自外部 dump `classes7.dex` 端点表字符串面——全 222 条 `api/` 串与知识库正文差分出的新增，static 级，未实测）：

| 端点 | 备注 |
| --- | --- |
| `GET/POST api/v70400/user/info` | user/info 的 v70400 代次（我们 confirmed 的是 v70390） |
| `api/v70410/home/config` | home/config 的 v70410 代次（discovery 域 v70250 的更新代） |
| `api/v70380/run/alipay/auth` | 支付宝授权，**生产基址是 datapoint 域**（串前缀 `<https://datapoint.gxapp.iydsj.com`，datapoint 域又一成员） |
| `api/v61300/user/userLogout` | 登出 v61300 代次（现有 `v6/user/logout` 仍在） |
| `api/v61200/getSwitchTextMessage` | 开关文本消息 |
| `api/v68/runnings/refreshRecord` | 记录刷新（v68 代次） |
| `api/v1/runnings/getUserScore` | 用户得分查询 |
| `api/v560/app/update/get_next` | 应用更新 |
| `api/v70100/run/facecheck/save` | 人脸抽检保存（run 域 calendar 族旁） |
| `api/v70101/user/{addShield,getShield}` | 用户屏蔽 |

同轮确认仍在场的旧端点：`v70260/runnings/save/record`、31 签名键、OBS 11 键、`v70103/runModePolicy`、`v3/getserver/gmttime`、`v1/getGeoFenceForRun`、`v560/get/{key}/distance/{d}`（destinationRun/points 字符串仍在，线上 404 的实测结论不因此改变）。**`api/v70260/runnings/get_one_record` 字符串从 7.4.21 消失**——只剩 `v70320` 一条；core 的 `recordDetailLegacy` 行名若仍指向 v70260，该行在这版客户端已无对应。另外 `v560/running/campusZoneList` 字符串仍在（与 404 实测一致，死字符串未清）。

2026-10-30 真实账号 16 case（首轮摸底组）的采集环境：设备 Xiaomi 25032RP42C（Android 17, sdk 37），探针包 `gh.shizkmoon.yawworld.debug 0.2.0-live-debug`，会话为真 token（36 字符）+ 白盒就绪，全部打 run 域基址。**所有 `confirmed` 判级都以这一轮为证据**——逐 case 的请求、HTTP/业务码与逐字段 `data_shape`（类型 + 脱敏样本值）曾存于 `analysis/api/live-probe-results.json`（已删，形状结论并入本篇各小节，原文随 git 历史可考）。同轮踩过的两个口径陷阱留在 case notes 里：`allUnreadNum` 探针只打 run 域而生产路径在 discovery（跨域 200 不算证据）；`home/page` 的 body-less POST 在 OkHttp 客户端侧就抛异常（不是服务端行为）。
