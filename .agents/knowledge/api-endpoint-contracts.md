---
name: api-endpoint-contracts
description: 逐端点实测契约：10 条 confirmed 端点的请求/响应字段表（类型/单位/陷阱）、absent 端点、写操作禁令
updated: 2026-11-26
---

# 逐端点契约（实测字段表）

> 机器可读骨架见 `analysis/api/endpoint-catalog.json`（89 条，confidence 六级：confirmed / business-error / routed / absent / static / unconfirmed；逐级定义与 static 细分 `static_basis: dart_aot 69 / dex 3` 在 catalog 顶层 `confidence_axis` 字段）与 `analysis/api/endpoint-relations.json`（7 条跨端点关系：同资源/回退/替代/前置）。**字段类型、单位与陷阱只在本篇**。静态证据的字段名来自反编译实体（502 个类，见 [[analysis-target]]），标注「实体推断」的未经服务端对拍。探针原始输出曾按时间戳批次入库（`analysis/api/probe-out/`），2026-11-26 起不再入库——全部结论已并进本篇与 [[run-session-contract]]，批次实验设计见下方「探针批次地图」。

## 探针批次地图（2026-10-30 真实账号采集）

探针原始输出是 2026-10-30 一天内对服务端的系统性证据采集（`ShizkMoon` 的真实账号，`com.campusrun.client.debug` 探针，原文随 git 历史可考）。四组差分实验，组内是「同一 spec 换一个变量重跑」：

| 组 | 批次（时间戳前缀） | 变量 | 验证什么 | 结论落点 |
| --- | --- | --- | --- | --- |
| 首轮摸底 | 055551 → 055732 → 055827 → 060008（续跑） | 无（带真实会话逐端点打一遍）；060008 把 sid=0 修正为真实 sid=9617 重测 | catalog 各 confirmed 端点的响应形状（9 键 / 52 键 / 19 键×9 条等） | 本篇逐端点字段表 + `analysis/api/live-probe-results.json`（16 case 汇总，仍入库） |
| 路由存在性 | 073104、082355（同构） | 未登录冷启动 + 已知路由对照 + 伪造路径对照 | 401+path 回显=路由存在、404+"No message available"=不存在；082355 专扫 destinationRun/points 的 8 个路径变体全 404 → absent 实锤 | [[api-contract-basics]]「路由探测判据」、本篇 absent 行 |
| 带鉴权重跑 | 093041 | 073104 同 spec 补真 token | 取点 200/10000 返回 5 点；空 sign 与错 path 的 sign 都 10137 → sign 必须对且与 path 绑定；five/points 的 roomId 语义 | [[run-session-contract]]、README 已知限制 #2 |
| runModePolicy 全扫 | 094135、094106（同构，前者全量后者交叉） | runMode 0–9 / selectUnid 18401–18404 交叉 | `policy ∈ {0,1}` 恒定、`runAreaModels` 恒 null → 服务端当前不下发 policy=2（排除「只是这个校区」） | [[run-session-contract]] policy 节、README 已知限制 #1 |

## 用户与个人信息

### `GET api/v70390/user/info`（confirmed，52 键）

完整个人信息的**主端点**。陷阱：`uid`/`campusId` 是 **string**（别做算术）；性别键名是 **`sex`** 不是 `gender`；院系键名是 **`depart`** 不是 `departmentName`；**`token` 恒 null**（登录后不再下发，别从这里取 token）；`height/weight` 是 float；头像线上是 **`bicon`**（实体写 `bIcon`，两个 key 都要接）。线上有实体没有的键：`bicon`、`bindingApple`、`bindingHuaWei`、`telephone`。

### `GET api/v76/user/homePageBaseUserInfo?uid=`（confirmed，9 键）

user/info 的回退。9 键：`gender/name/perSign/campusName/departmentName/enrollmentYear/icon/uid/bicon`。实体 `authorType` 线上不返回。`?uid=` 传整数形字符串服务端接受。

### `GET api/v70103/university/getUserInformation`（static）

换校前查询（ChangeCampusBean），无参。

### `GET api/v70300/message/allUnreadNum`（static，跨域未测）

`data` 是裸数字。生产路径在 discovery 域，run 域同路径 200 不能当证据。

## 老师与选课

### `GET api/v69/student/get/class`（confirmed）

无参数（按 token 认人）。响应 `TeaClassResModel`：`{startTime, endTime, systemTime（**Long?，会 null**）, semesterName, quitClass, teacherResModels[]}`。每老师 5 键 `mid`(int 老师主键)/`teacherName`/`campusId`(string)/`myTeacher`(bool)/`classResModels[]`；每班 5 键 `cid/className/myClass/maxStudent(-1=不限)/studentCount`。

**这是全校目录不是「我的课」**：实测 36 个老师全 `myTeacher=false`。绑定态唯一可靠来源是这里的 `myTeacher`/`myClass` 布尔（见 [[run-gate-and-abandon]]）。实体没有院系/职称/评分字段——不要编造。没有独立的搜索老师接口。**绑定后的回读形状变化**（解析必须容错）：绑定老师的 `classResModels` 只剩 `myClass:true` 的班，且 `maxStudent`/`studentCount` 从数值变 **null**。`quitClass:1` **不挡服务端绑定**（回读恒 1 但 choose/class 照样成功）——退出标记与能否重选不是同一门禁。

### `POST api/v67/student/choose/class`（写操作，body 已实测 confirmed）

body `{cid:<int 班级id>, mid:<int 老师id>}`——2026-10-30 真实账号实测回 10000 且 v69 回读翻转；键序不影响解析。响应 `BasicBean<String>`。`mid` 与 `cid` 两个命名空间差一个量级，且与 `UserInfo.classId`（行政班级）**不同域**。

### `POST api/v43/student/cancel/class`（写操作，confirmed）

**无 body**（服务端按 token 撤销）。响应 `BasicBean<String>`。

**纪律：写操作（choose/cancel/campusid）未经明确授权一条都不发**——它们改真实教务/账号状态。学号语义由 `user/info.campusId` 承载，无独立 studentNo 字段。

## 学期与记录

### `POST api/v41/running/getPersonalSemesterInfo`（confirmed，响应形状）

**body 被服务端忽略**（`{"sid":0}`/`{}`/真实 sid 三种响应逐字节相同）。返回 `sid/sname/startDate/endDate(epoch 毫秒)/semesterValid(米)/semesterGoal/**0（本账号是假值，别用）**/goalMethod`。**学期目标只能从 home/page 拿**（见下）。

### `POST api/v77/home/page`（confirmed）

**body 必须显式 `{}`**（body 为 null 时 OkHttp 直接抛异常）。`semesterInfoModel.sid` 是**学期 sid 的唯一准确来源**；`semesterInfoModel.semesterGoal` 是 float 米（本账号 100000.0）——**学期目标唯一可靠来源**。`runModel.totalDis` 是**公里**（float），与 `semesterDis`（米）不同。

### `POST api/v55/runnings/recordssummary/semester`（confirmed，5 键）

body `{sid}`；**`sid=0` 返回全零空对象**（是空数据不是错误），必须传当前 sid（来自 get/class 或 home/page）。`semesterDis/semesterValidDis` 是**米**；`semesterCount/semesterValidCount` 恒 0——**不能用来判「跑了几次」**，条数以 records 为准。

### `POST api/v70230/runnings/records`（confirmed，19 键×9 条）

body 四字段：`pageNum`(从 1 起)/`pageSize`(硬编码 20)/`sid`(0=全部学期)/`type`(1 全部/2 按月/3 按周)。列表项陷阱：`totalDis/validDis` 是 **float 米**（用 int 接丢精度）；`totalTime/validTime` 是 **int 秒**；`startTime/stopTime` 是 epoch **毫秒**；`rrid` 是详情的主键；线上有实体没有的键 `avgStepFreq/stepFreqStatus`。

### `POST api/v70320/runnings/get_one_record`（confirmed，53 键）

详情契约三字段 `uuid/rrid/calculateBadge`（来自反编译）。**别把「只发 rrid 拿到 200」当详情契约**——那是另一个接口（`requestRunCompleteDialogInfo` 完成弹窗分支）。Dart 侧 `v70260` 同资源未测，两代路径响应形状未必相同。详情陷阱：`totalTime` 是 **float**（列表里是 int）；`canAppeal` 是 **int 0/1** 不是 bool；`fivePointJson` 是**字符串**不是对象；`selDistance` 是 float；`speed` 单位是配速。完整轨迹**不在这里**——轨迹走 OBS 文件，详情只给汇总。线上另有反编译实体没有的键：`speedTop/speedBottom`（float）、`stepTop/stepBottom`（int）、`reasonList`（array[5] of `{complete, reason, iconUrl, completeStatus, type}`）。

## 校区、围栏与取点

### `GET api/v61101/campus/zonelist?unid=`（confirmed，4 键）

只有 `name/unid/allowChange`，**没有多边形**——跑区轮廓只能用 getGeoFenceForRun。它替代的是已下线的 `v560/running/campusZoneList`（[[deleted-things]] 见 absent 端点）。实体 `isSelected` 线上不返回。

### `POST api/v1/getGeoFenceForRun`（confirmed）

body 只有 `{geoFenceUpdateTime}`（0 = 全量），**不含客户端坐标**。响应 `{updateTime, geoFences:[{id, name, points[37]}]}`；顶点键是 `lon/lat/glon/glat`（**不是** `lng/glng`），优先读 `glon/glat`（GCJ-02）；首顶点不在末尾重复。

### `POST /api/v560/get/{key}/distance/{distance}`（business-error → sign 对即 confirmed）

完整契约见 [[run-session-contract]]。

### absent / 死端点（一句状态）

- `POST api/v560/get/destinationRun/points`：**absent**——带真 token + 真 sign 复现 404 + 8 变体地址族全 404。定点跑在本服务端做不了。
- `POST api/v560/running/campusZoneList`：**absent**，替代是上面的 zonelist。
- `POST api/v560/{roomId}/get/five/points`：**business-error + App 内死代码**（要真实房间 id，喂校区 id 得 10601）。
- `POST api/config/preLogin`：登录页前置配置，无 uuid 字段，不要等它拿 uuid。
- `v740…` 系列：任务书笔误，全仓 0 命中。
- 另有 65 条社区/消息/话题外围端点全 `static`，见 catalog。

## OBS 与上传

### `POST api/obs/temporary/url`（confirmed）

body `{bucketName:"iydsj-hbase-hot", objectKey, method:"Put"|"Get", contentType:"text/plain"}`。返回预签名 URL 与实际要发的请求头（`actualSignedRequestHeaders`）——**OBS 上传不是客户端 HMAC**，签名全由服务端发下来，PUT 时原样带上即可。PUT **不跟随重定向**；403 是答案不是传输错误。

### `POST api/v70260/runnings/save/record`（confirmed）

45 键正文 + 31 字段签名；字段名即 `UploadFormatEntity` 的 Gson 字段名（无 `@SerializedName`，可直接对照）。**键数口径**：正文 45 键是 `bodyOf` 实发的键；entity 镜像里 `UploadFormatEntity` 是 48 setter / 47 字段（差额是 `setSegmentJson` 写 3 个键等一行写多键的情况）——以「发出去的 45」为准对拍。失败码语义与重试链见 [[run-session-contract]]。

### `POST api/v68/indoor/save/record`（static）

室内跑，未实现。
