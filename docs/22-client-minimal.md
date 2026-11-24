# 极简客户端 · 页面 ↔ 端点 ↔ 实体 对照表

日期：2026-10-30。适用范围：`client/`（`com.campusrun.client`）。

本文记录**数据层如何按真实响应模型解析**。entity 包已于本日从内存完整恢复（502 个类，见 `docs/23-entity-recovery.md`），所以客户端不再用「候选 key 逐个试」的容错写法，而是直接用 `analysis/jadx-entity/.../entity/**` 的字段表解码。字段表原文在 `docs/16-endpoint-coverage.md` §9。

| 等级 | 含义 |
| --- | --- |
| **confirmed** | dex 注解 + 实体类字段（编译产物）/ 真机响应直接可见 |
| **likely** | 静态代码支持，服务端实现未取得 |
| **unconfirmed** | 客户端里没有答案，必须抓包 |

---

## 0. 实现落点

| 层 | 文件 | 说明 |
| --- | --- | --- |
| 实体镜像 | `data/model/entity/Entities.kt` | 从 dex 反编译逐字段抄来（类名、字段名、类型、`@SerializedName`），去掉 xutils/umeng 依赖与中文 view 层 |
| 统一解码 | `data/api/ApiEnvelope.kt` 的 `EntityCodec` | `decodeObject` / `decodeArray` / `requireNested`：data 缺失、不是对象/数组、字段类型不符都抛 `ApiException`，**不会返回空对象** |
| 个人信息 | `data/profile/ProfileRepository.kt` + `ProfileMapping` | `UserInfo` → `ProfileUser`；`SingleSemesterRunInfo` → `SemesterSummary` |
| 老师 | `data/teacher/TeacherRepository.kt` + `TeacherMapping`，`RemoteTeacherRepository.kt` | `TeaClassResModel` → `List<Teacher>` |
| 跑步记录 | `data/run/RunRepository.kt` + `RunHistoryMapping`，`RemoteRunRepository.kt` | `List<RunHistoryBean>` → `List<RunRecord>`；`RunHistoryDetailBean` → `RunRecordDetail` |

**为什么不直接把 Gson 指向反编译类**：原类带 `@Column`、`@Table`、`@Nullable` 和 umeng/第三方常量，依赖一个不存在的 Android 运行时；但它们只是注解，不影响 JSON。客户端只保留字段契约，**不保留任何原版方法体**，所以也不存在「依赖原版实现」的问题。

---

## 1. 页面 → 端点

### 1.1 我的（`ui/profile/ProfileScreen.kt`）

| 用途 | 端点 | 方法 | 响应实体 | 状态 |
| --- | --- | --- | --- | --- |
| 完整用户信息 | `api/v70390/user/info` | GET，无参 | `entity.database.UserInfo`（57 字段） | 路由 confirmed（见 §5） |
| 用户信息回退 | `api/v76/user/homePageBaseUserInfo?uid=` | GET | `entity.mine.BaseUserInfoEntity` | 路由 + 字段 confirmed |
| 学期跑量 | `api/v55/runnings/recordssummary/semester` body `{"sid":0}` | POST | `entity.SingleSemesterRunInfo` | 路由 + body confirmed |
| 学期目标 | `api/v41/running/getPersonalSemesterInfo` | POST | `entity.sport.SemesterInfoModelV2` | 仅实体 confirmed；**body unconfirmed** |

**字段来源（`ProfileMapping`）**

| UI | 来源（`UserInfo`） | 回退（`BaseUserInfoEntity`） | 最后回退 |
| --- | --- | --- | --- |
| 昵称 | `nickname` → `nick` → `name` | `name` | 登录时的账号名 |
| 学校 | `campusName` | `campusName` | 登录时的学校 |
| 院系 | `depart` | `departmentName` | `null`（不显示） |
| 校区 | `campusName` | `campusName` | `null` |
| 学号 | `username` | —（该实体无学号） | 登录时的学号 |
| 入学年 | `enrollmentYear`（int，0 = 未设置） | 同左 | `null` |
| 学期跑量 | `SingleSemesterRunInfo.semesterDis`（米 ÷ 1000） | — | 无 |
| 有效跑量 | `semesterValidDis`（米 ÷ 1000） | — | 无 |
| 学期次数 / 有效次数 | `semesterCount` / `semesterValidCount` | — | 无 |
| 学期名 | `sname` → `SemesterInfoModelV2.sname` | — | 无 |
| 目标 | `SemesterInfoModelV2.semesterGoal`（米 ÷ 1000） | — | 无 → 不显示进度条 |

行为约定：

- `api/v70390/user/info` 失败才回退到 `v76`；两者都失败时 `ProfileSnapshot.userError` 非空，页面显示登录时的身份，不伪造字段。
- 学期接口失败时 `semester` 为 `null`、`semesterError` 带原因 —— **不显示任何里程数字**。
- 学期接口返回 `semesterDis/semesterCount/sname` 全空的对象时视为契约变化并报错，不当 0 公里。
- 目标接口只是「尽力而为」：失败只丢目标，不影响上面的跑量。

### 1.2 老师绑定（`ui/teacher/TeacherScreen.kt`）

| 用途 | 端点 | 方法 | 响应实体 | 状态 |
| --- | --- | --- | --- | --- |
| 当前绑定 + 候选老师 | `api/v69/student/get/class` | GET，无参 | `entity.TeaClassResModel` | 路由 + 字段 confirmed |
| 绑课 | `api/v67/student/choose/class` | POST | `BasicBean<String>` | 路由 confirmed；**键名 `{cid, mid}` likely（最佳假设，不可当契约）** |
| 解绑 | `api/v43/student/cancel/class` | POST，无 body | `BasicBean<String>` | confirmed |

**响应形状**（`TeaClassResModel`）：

```text
{ startTime, endTime, systemTime, semesterName, quitClass,
  teacherResModels: [ { mid, teacherName, campusId, myTeacher,
                        classResModels: [ { cid, className, myClass, studentCount, maxStudent } ] } ] }
```

**字段来源（`TeacherMapping`）**

| `Teacher` 字段 | 来源 | 说明 |
| --- | --- | --- |
| `id` | `"api-" + TeacherResModel.mid` | |
| `name` | `teacherName` | 为空的行整行丢弃 |
| `teacherMid` | `mid` | `mid == 0` 的行丢弃 |
| `classId` | 优先 `myClass == true` 的 `ClassResModel.cid`，否则第一个 class 的 `cid` | 无 class 时 `null` → 阻止提交选课 |
| `department` | 同上那个 class 的 `className`，其次任一 `className`，最后 `"未提供院系"` | 实体**没有**院系字段 |
| `tags` | 该老师名下所有 `className`（去重） | |
| `isBound` | `TeacherResModel.myTeacher` | **likely**：字段名推断为「当前绑定」。该 getter 在 dex 里没有调用点（`ChooseTeacherActivity` 方法体是 native 桩），需真机响应确认；若实际恒为 false，页面「当前绑定」会为空，属可见错误而非静默错误 |
| `title` | 常量 `"教师"` | 实体无职称字段 |
| `campus` | `""` | `campusId` 是 id 不是名字，**不冒充校区名** |
| `rating` / `sessionCount` | `0.0` / `0` | 实体无评分/人数，UI 不再显示编造的分数 |

行为约定：

- `teacherResModels` 缺失或为空时抛错（「当前账号可能尚未绑定班级」），不返回空列表冒充「没有老师」。
- `choose/class` 的 body 键名 `{cid, mid}` 是 **`likely`（最佳假设，不可当契约）**：来自 `ClassReqModel` 的两个实例字段，但没有任何证据把该类与 native 的 `uploadData` 连起来（见 `docs/26` §0/§0.1 与 `analysis/findings/2026-10-30-uploaddata-native-verify.md`）。代码里保留 `TODO(api)`；缺 `cid`/`mid` 时**不提交**，直接报错。

### 1.3 跑步记录 / 跑步卡片（`ui/run/`）

| 用途 | 端点 | 方法 | 响应实体 | 状态 |
| --- | --- | --- | --- | --- |
| 历史列表 | `api/v70230/runnings/records` body `{pageNum,pageSize,sid,type}` | POST | `BasicBean<List<entity.sport.RunHistoryBean>>` | body 四字段 confirmed |
| 单条详情 | `api/v70320/runnings/get_one_record` body `{uuid,rrid,calculateBadge}` | POST | `entity.sport.RunHistoryDetailBean` | body confirmed |

卡片只取必要字段（`RunHistoryMapping`）：

| 卡片/详情 | 来源 `RunHistoryBean` | 类型与单位 |
| --- | --- | --- |
| 记录 id | `uuid`，空则 `"remote-" + rrid` | |
| 开始时间 | `startTime` | epoch **秒**（> 1e11 视为毫秒） |
| 距离 | `totalDis` | **米** |
| 时长 | `totalTime` | **秒** → 统一转毫秒（> 100 000 视为已是毫秒） |
| 类型 / 状态 | `type` / `status` / `complete` | int / bool |

详情额外字段（`RunRecordDetail`）：`validDis`（米）、`calorie`（千卡）、`totalSteps`、`avgStepFreq`、 `speed`、`statusInfo`、`appealStatus`、`canAppeal == 1`。

行为约定：

- `data` 必须是数组；对象包一层的旧容错（`records/list/data/rows` 逐个试）已删除，改成明确报错。
- 空数组 = 真的没有记录。有记录但全部缺 `startTime` 时报错并给出条数，不静默变空。
- `RunRecord` 结构不变 —— 它同时是本机缓存格式（`RunRecordPrefs`），服务端加字段不应改动本地文件。
- `coachName` / `routeName` 在 `RunHistoryBean` 与详情实体里**都不存在**，因此线上记录为空串，不再从 `teacherName`/`areaName` 之类的猜测 key 取。

### 1.4 跑步链（跑法 → 围栏 → 点位）

Live 模式的可跑链是**四步、串行、任一步失败即失败**（`RemoteCheckpointRepository.load()`， `data/location/CheckpointRepository.kt:82-174`）：

| 步 | 端点 | 取什么 | 失败时 |
| --- | --- | --- | --- |
| 1 | `POST api/v70103/runModePolicy` | `policy`（0 随机 / 1 顺序 / 2 定点）、`minDistance`、`runAreaModels[]`、`message` | 报 `POLICY`，不发起跑 |
| 2 | `policy == 2` | —— | **就此停止**：显示服务端 `message`（空则「该校未开定点跑」），**不发任何取点请求** |
| 3 | `POST api/v1/getGeoFenceForRun` body `{"geoFenceUpdateTime":0}` | 选中跑区的多边形 | 报 `FENCE` |
| 4 | `POST api/v560/get/1/distance/{minDistance}` | 打卡点 | 报 `POINTS`（业务码原样显示；`10137`=签名不对，`10603`=限流，见下） |

**第 4 步已实测可用**（2026-10-30 09:30 真实会话）：`sign` 正确时 `200 / 10000`， `data = {pointsResModels[{lon,lat,isFixed,pointName,glon,glat}], prizeResModel, sportStartTime}` —— **键名就是这几个，没有嵌套**（服务端真值，`bodyLen=685`）：`glon/glat` 是 **GCJ-02**（地图用这一对）， `lon/lat` **不是 WGS-84**（比 `glon/glat` 稳定偏约 962 m，BD-09 量级但常数不一致，见 `docs/24` §3.4.7）； 3 次样本每次 5 个点、`isFixed=1` 恰好 1 个但位置随机。 `sign` 是唯一变量（空 `sign`、拿别条 path 的 `sign` 都 10137；`runAreaId=0`、`uuid=""` 均 200）。**同一账号 5 分钟内最多取 3 次点**，第 4 次回 `10603`。详见 `docs/25` §2.5。

要点：

- **`policy` 没有本地常量、没有 override、没有 fallback**：`RunMode` 只由服务端 `policy` 决定（`data/run/RunPolicy.kt`）。`policy` 未知（`-1` 或未来新值）与官方一致地归入随机/顺序那一条链。
- **线上当前不会走到第 2 步**：`runMode 0–9` 全扫只回 `policy ∈ {0,1}`、`runAreaModels` 恒 `null`。第 2 步的停止分支是**防御性**的（服务端若哪天开始下发 2 也不至于假跑），不是常规路径。
- **围栏几何的字段是 `points[].lon/lat/glon/glat`，不是 `lng/glng`**。优先读 `glon/glat` （GCJ-02 那一份，官方 `RunSequencePImpl:200` 用的就是它）；只有裸 `lon/lat` 的顶点走 BD-09 逆变换（不是 WGS-84，见 `docs/24` §3.4.7）。若误把另一基准的 `lon/lat` 当 GCJ-02，轨迹会整体偏约 962 m。
- `minDistance` 必须来自第 1 步：客户端本地 `mDistance` 初值为 0，先发请求会变成 `distance/0`。拿不到 `minDistance` 时不发请求，直接报「服务端没有下发最小距离」。本账号真实下发值是 **1500**（不是 2000），所以更不能写死。
- `runAreaId` = 选中跑区的 `RunAreaModels.id`，无对口区时为 `-1`；`uuid` 每次现场生成； `sign = MD5(("https://run.gxapp.iydsj.com"+path).replace("https","http") + salt5)`，离线可算（`RequestSigner.pathSign`，见 `docs/25` §3）。
- **两处静默假跑已删除**：
  1. 取点 404/异常时**不再回退到内置点位资产**——原来 `RemoteCheckpointRepository` 在 404、异常或空结果时用 bundled asset 顶上，App 看起来能用，但点位与账号跑区无关（`docs/27` §4.2 称其为「唯一会直接误导用户的点」）；
  2. **`zonelist` 不再被当成跑区几何**——`GET api/v61101/campus/zonelist` 每个校区只有 `name/unid/allowChange`，**没有多边形**；跑区轮廓只来自 `v1/getGeoFenceForRun`。旧解析器要求 `boundary.size >= 3`，真实 `zonelist` 因此被解析成 0 个区。
- **演示模式已整体删除**（2026-11-24）。客户端只有 Live 一条渠道：没有内置虚构校区、没有假老师、没有假学生资料，也没有不请服务器就能进入的入口。

  **收获**：每一屏只有一种真相。之前演示模式下“个人信息、校内路网、上传队列”三样都是 `null`，看上去像三个独立的 bug，实际是同一个原因。

  **代价**：`MainFlowTest` 与 `TransitionMotionTest`（9 个 instrumentation 用例）整个建在 `demo_login` 上，已删。它们覆盖的“两栏外壳、老师绑定、完整跑步周期”当前没有自动化替代品，那些路径靠真机联调。要恢复得先解决“Live 登录需要真账号与网络”，那是另一件事。

  **空参数编出来的包启动就报错**：`BuildConfig.SPORTS_WORLD_API_BASE_URL` 为空时，`AppContainer` 的 `init` 直接 `check` 失败。宁可不能启动，也不要录一场永远送不出去的跑。

> 依据：`docs/25` §1.1/§2/§2.5/§2.6、`docs/27` §0/§3.1/§4.3；实测数值见 `analysis/findings/2026-10-30-run-points-probe-authed.md` §B/§D/§E；端点分级见 `docs/16` §2.2（`destinationRun/points` 为 `absent`）。

---

## 2. 与旧实现的差异（本轮改动）

| 位置 | 旧 | 新 |
| --- | --- | --- |
| 个人信息 | 试 `nickname/nickName/realName/name/userName`、`schoolName/studentNo/...` | 实体字段 `nickname/nick/depart/campusName/username` |
| 学期 | 试 `semesterDis/semesterValidDis/distance/totalDis`，目标试 4 个 key | `SingleSemesterRunInfo` 四字段 + `SemesterInfoModelV2.semesterGoal` |
| 老师 | 递归遍历任意 JSON，`mid/teacherId/id` 试序，`realName/name` 兜底 | `TeaClassResModel.teacherResModels[].mid/teacherName` |
| 跑步列表 | 递归找 `records/list/data/rows`，`recordId/rrid/id/uuid` 试序 | `List<RunHistoryBean>`，`uuid`/`rrid` |
| 错误处理 | 字段不识别时多半返回空/null | `EntityCodec` 带端点名 + 字段路径的 `ApiException` |

---

## 3. 未确认项（需要抓包/真机）

1. **`UserInfo` 的 JSON key 是否就是字段名**：字段表来自编译产物（`@Column`/`@SerializedName`），但**没有一次成功登录的真实响应**做对拍。`bIcon`/`nickname` 的 alternate 已按原注解保留。
2. **`api/v70390/user/info` 的真实响应**：路由已确认存在（§5），返回 500 而非 404；字段未经真机验证。
3. **`api/v41/running/getPersonalSemesterInfo` 的请求体**：实体的 `semesterGoal` 是 int，单位按「与跑量同口径（米）」推断；body 现在发 `{"sid":0}`，属于猜测，失败只丢目标。
4. **`SingleSemesterRunInfo.semesterDis` 的单位**：字段名静态可得，服务端样本没有。客户端按米处理。若实际是公里，页面会显示 1000 倍里程（可见错误，不是静默错误）。
5. **`TeacherResModel` 的院系/职称/评分**：实体确实没有这些字段。若产品需要，只能另找端点。 `myTeacher` 作为「当前绑定」的判断依据同样是推断（getter 无调用点）。
6. **`choose/class` 请求体**：键名 `{cid, mid}` 为 `likely`、键序 `unknown`，见 §1.2 与 `docs/26` §0.1。
7. **`runHistory` 的 `type`**：`1/2/3 = 全部/按月/按周` 来自 `RunHistoryFragment` 的切换控件；客户端目前固定 `type = 1`，未做分页（`pageNum` 固定 1、`pageSize` 20）。
8. **`get_one_record` 的 `calculateBadge`**：原版传的是「是否显示完成弹窗」的状态位，只读客户端固定 `false`。

---

## 4. 测试

`client/app/src/test/java/com/campusrun/client/data/`：

| 文件 | 覆盖 |
| --- | --- |
| `model/entity/EntityDecodingTest.kt` | `UserInfo` 全 57 字段 + `@SerializedName` alternate；`BaseUserInfoEntity`；`SemesterInfo`；`SingleSemesterRunInfo`；`TeaClassResModel`/`ClassResModel`/`StuClassResModel`/`StudentResModel`；`RunHistoryBean`/`RunHistoryDetailBean` |
| `profile/ProfileMappingTest.kt` | `UserInfo` → `ProfileUser` 全字段与回退链；`enrollmentYear=0`；米→公里与进度百分比 |
| `teacher/RemoteTeacherRepositoryTest.kt` | `TeaClassResModel` 解码、`myClass` 优先、缺 id/名字丢弃、去重、默认值不编造 |
| `run/RunHistoryMappingTest.kt` | 列表解码、`totalTime` 秒→毫秒、`startTime` 秒/毫秒、空数组、非数组报错、详情映射 |
| `api/EntityCodecTest.kt` | data 缺失/标量/字段类型错误/嵌套缺失都报错 |

JSON 样本全部虚构，键名取自 `docs/16` §9 字段表。

---

## 5. 本轮新端点的路由确认（2026-10-30）

只用未登录请求探测路由存在性（与 docs/16 §0.2 同一方法：401/500 回显路径 = handler 存在， 404 与伪造路径同构 = 不存在）：

```console
$ curl -s 'https://run.gxapp.iydsj.com/api/v70390/user/info'
{"status":500,"exception":"...ClientParameterException","message":"版本号格式错误!","path":"/api/v70390/user/info"}
$ curl -s -X POST 'https://run.gxapp.iydsj.com/api/v41/running/getPersonalSemesterInfo' -d '{"sid":0}'
{"status":500,"exception":"...ClientParameterException","message":"版本号格式错误!","path":"/api/v41/running/getPersonalSemesterInfo"}
$ curl -s 'https://run.gxapp.iydsj.com/api/v99999/does/not/exist'
{"status":404,"message":"No message available","path":"/api/v99999/does/not/exist"}
```

前两条在参数校验阶段返回错误且回显路径，说明 Spring 路由表里有这两个 handler；对照组 404。**字段与业务语义仍未确认**，需要 token 恢复后跑一次真实请求。

> **已覆盖（2026-10-30 后续，本节保留作历史）**：两条都在真实会话下打过——`GET v70390/user/info` **200/10000、52 字段**；`POST v41/running/getPersonalSemesterInfo` **200/10000**（body 被服务端忽略）。见 `docs/16` §0.2 与 `analysis/findings/2026-10-30-live-probe.md`。
