# 校园跑 · Android 第三方客户端

Kotlin + Jetpack Compose Material 3 客户端，只做两件事：**定点跑**和**记成绩**。底部只有两栏：**跑步 / 我的**；开屏直接落在跑步页。老师绑定和跑步记录是「我的」下的二级页面，不是底部入口。

- 没有广告、统计、推送、社交；没有设置中心，主题跟随系统。
- 地图是 MapLibre（`ui/map/RunMapView.kt`），风格内联（`assets/map/campus-map-style.json`）、几何运行时现拼，不取瓦片、不联网；地图只画服务端跑圈与校内路网两个数据源。
- 跑步记录在锁屏/切后台时继续记录（前台服务 + 通知栏暂停/继续/结束）。
- 跑完的记录按官方链路（时间门控 → OBS 凭证 → 上传信封 → `save/record`）自动上传（`RunUploadQueue`，失败自动重试）。

客户端只有 Live 一条渠道：构建时必须显式给 `-PSPORTS_WORLD_API_BASE_URL`，不带的包**启动就报错**（`AppContainer.init` 的 `check`）——宁可不能启动，也不要录一场永远送不出去的跑。

设计与取舍见 [`../`.agents/knowledge/client-data-mappings.md``](../`.agents/knowledge/client-data-mappings.md`)。

**设计契约**：[`../.agents/design/run-shell-spec.md`](../.agents/design/run-shell-spec.md) 是导航与跑步页布局、token、文案的唯一权威（两目的地、跑步页零滚动、手腕预算 360×740）。改 `ui/` 之前先读它。

## 运行

要求 JDK 17+、Android SDK Platform 36、Build-Tools 37.0.0。

### 构建与安装（必须显式提供 Base URL）

```bash
cd client
./gradlew assembleDebug \
  -PSPORTS_WORLD_API_BASE_URL=https://<confirmed-host>/
```

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell am start -n com.campusrun.client.debug/com.campusrun.client.MainActivity
```

Debug 包名是 `com.campusrun.client.debug`，Release 是 `com.campusrun.client`。

约束：

- 只接受 `https://`，不内置生产主机。
- `<confirmed-host>` 不是可用地址；必须由抓包/部署证据确认。
- `usesCleartextTraffic=false`，明文 HTTP 不会工作。
- `AppContainer` 装配 `RemoteAuthRepository` / `RemoteTeacherRepository` / `RemoteProfileRepository` / `RemoteCheckpointRepository`（`RemoteRunRepository` 契约仍在，但 UI 不再使用）；任何网络/解析失败都明确报错，不静默回退。

> **验证边界（2026-11-23 更新）**：`headerSign` 由 core 生成。23 个公共头由 `core/src/headers.rs` 拼好，`core/src/envelope.rs` 用移植进 Rust 的 netseckit 通道 101 信封封一遍，客户端只拿到现成的一整块头和现成的信封。线上请求不再经过易盾 SDK； `build-with-sdk.sh` 与 `tools/make-license.sh` 只是设备侧对照实验的工具（实验见 ``.agents/knowledge/netease-licence.md``），不参与 Live 构建。服务端接受度**已确认**（2026-10-30 真机 live： `login` / `user/info` / `student/get/class` / `recordssummary` 全 200/10000，见 `../`.agents/knowledge/emulator-debugging.md`` §3）。

### 含易盾 SDK 的构建

SDK 以独立 dex 形式提供，AGP 的 dex 管线吃不下，需要构建后合并：

```bash
./build-with-sdk.sh assembleDebug        # → build/sdk-out/app-debug-sdk.apk
```

脚本会挑一个空闲的 `classesN.dex` 槽位塞入 SDK dex（AGP 自己会产出多个 dex，固定用 `classes2.dex` 会覆盖掉 androidx.startup 的类），然后 `zipalign` + `apksigner` 重签。许可证文件由 `../tools/make-license.sh` 生成到 `app/src/main/assets/license.apk`。

## 已实现

### 底部导航（三项）

| tab | 内容 |
| --- | --- |
| 跑步 | 跑步控制台：状态胶囊 + 状态条 + 地图 + 四格指标 + 一个主操作。**零滚动** |
| 记录 | 记录构造器：地图点选途经点、滑杆定距离/配速/步频/开始时间，「生成」画预览、「上传」落盘进上传链 |
| 我的 | 个人信息、本学期里程、**我的老师**（二级页）、关于、退出 |

开屏落在跑步页；tab 切换保留「我的」的滚动位置。跑步页上的「去绑定」直接进 `我的老师`，返回回到「我的」（标准返回栈），不弹回跑步。

### 跑步（定点跑）

- 状态机：准备 → 进行中 → 暂停/继续 → 已结束；结束时写入本机记录（最多 100 条）。记录本身由前台服务 `RunSessionService` 持有，锁屏/切后台不断跑，通知栏有暂停/继续/结束。
- **「放弃本次」只在暂停后出现，这是有意的**：`RUNNING` 下只有「暂停」「结束」，没有一次点击就能丢弃在跑的记录。跑步中误触是最贵的失败，暂停本身是明确的状态切换（胶囊变「已暂停」、配速/精度变 `—`、计时停住），人到这一刻才做「留不留这条记录」的决定。所以这是一条两段式：`RUNNING --暂停--> PAUSED --放弃本次--> IDLE`，「结束」对话框在 `PAUSED` 下同样提供放弃入口。
- 指标：已用时长、距离（km）、当前配速、已通过点位 n/N、定位精度。
- **地图**：MapLibre（`org.maplibre.gl:android-sdk`，`ui/map/RunMapView.kt` + `data/map/OfflineMapStyle.kt`）。整套 style 在 `assets/map/campus-map-style.json`，每个 source 的内容都在构建时内联成 GeoJSON ——没有任何 `url:` 指向网络，运行时不取瓦片。地图占跑步页剩余高度，四项指标和一个主操作固定在下。打卡点数字是 Compose 文本叠在地图上，style 不带 `text-field`，所以图面不会出现地名标签。
- 打卡点来自 Live 四步链：`api/v70103/runModePolicy` →（`policy==2` 就此停止）→ `api/v1/getGeoFenceForRun` 取几何 → `api/v560/get/1/distance/{minDistance}` 取点；几何字段只读 `points[].glon/glat`（GCJ-02），`campus/zonelist` **不含多边形、不当几何用**。 **判定半径 25 m**（官方客户端 `<= 25.0d`），服务端给了半径就用服务端的。
- **这条链上真正发请求的三步都已在真实会话下 200/10000**（2026-10-30 09:30）：策略（`policy=0`）、围栏（`id=1421`，37 个顶点）、取点（5 个点）。`minDistance` 实测 **1500**（不是 2000），写死会取错范围。
- **两处静默假跑已删除**：取点 404/异常时不再回退到内置点位资产；`zonelist` 不再被当成跑区几何。 `destinationRun/points` 带鉴权仍 404（`absent`），且服务端当前不下发 `policy=2`，所以这条分支线上不触发。详见 `../`.agents/knowledge/client-data-mappings.md`` §1.4、`../`.agents/knowledge/run-session-contract.md`` §2.5/§2.6、`../`.agents/knowledge/client-architecture.md`` §4.2。
- 定位用 `LocationManager`（不接 GMS），GCJ-02；无权限、系统定位关闭、模拟位置各有独立提示，模拟位置与低精度点不计里程、不算打卡。
- 轨迹与记录先落在本机（`TrackStore`），跑完进上传链：

  - **Live 构建**：进 `RunUploadQueue`（服务器时间门控 → OBS 凭证 → `PUT` 信封 → `save/record`），失败按退避重试，uuid 跨重试复用；`10304` 视为已存在即成功；签名被拒时按 dex 的路径补发 `{uuid, originalSign}` 后停止重试。无轨迹的跑步两种构建都不上传，界面写「本次无轨迹·未上传」；这些文案集中在 `util/UploadCopy.kt`。
- 未绑定老师时**照常可以开始跑**，按钮上方只多一行可忽略提示「未绑定老师，本次成绩不会记入课程」（`RunViewModel.UNBOUND_NOTE`）；绑定只影响成绩归属，不是起跑门禁。

### 记录（生成 → 预览 → 上传）

- 记录页（`ui/record/`）是**记录构造器**，不是历史列表：地图上点选途经点，四个滑杆定距离/配速/ 步频/开始时间，然后**两个按钮**：左「生成」、右「上传」。
- **为什么是两个按钮**：轨迹是这页唯一需要先看一眼再决定的东西，也是将来校路网寻路算法接进来之后唯一能用眼睛验收的东西。所以：
  - **生成只画不写**：把轨迹画在页面顶部的 300 dp 地图上（复用跑步页同一个 `run-track` 图层，不是另一种颜色的线），并在按钮下面写一行「预览 7.96 km · 56:00 · 673 点 · 核心生成」。这一步**不碰** `TrackStore`、不排队、不发请求。
  - **每次生成都是新路线**：生成器用计划自身的数字做种子，所以每点一次「生成」把计划的时间窗整体后移 1 秒（`RecordGenViewModel.REROLL_STEP_MILLIS`），种子随之改变 → 轨迹不同；因为整个窗口一起移动，轨迹时间戳、记录时钟、上传行仍描述同一段跑。有预览时按钮文案变「重新生成」。
  - **改任何输入都会丢掉预览**：滑杆或路径点（加/撤销/清空）任一变化都把 `PREVIEWED` 退回 `IDLE` 并清空预览，否则「地图上画的」和「点上传会存的」会是两份不同的计划。已经保存的记录不受影响（那是既成事实）。
  - **上传只提交画着的那条**：`upload()` 存的是「生成」时捕获的轨迹与请求（含时钟），不是当时表单的当前值。先落 `TrackStore`，再交给同一条上传链（`RunUploadQueue`）；保存成功后预览清空，上传按钮失效，直到下一次生成。
  - 预览行会写出是哪个生成器产出的：`核心生成`（`libcampusrun_core.so` 的 `genRunTrack`）或 `Kotlin 兜底`（`.so` 没这个符号 / 拒绝了计划 / 跨度对不上，退到 `TrackFabricator`）。
- **校内路网叠加**：地图上叠一层账号所属学校的路网（`campus-nav` 发布的 GCJ-02 GeoJSON），与底图是两个独立数据源。按 `SchoolKey`（校名 NFKC 归一后去掉空白/标点/括号，再取 SHA-256）查**由 `campus-nav` 维护的清单** `assets/school-roads.json`（jsDelivr，`@main`），表项给出钉住某个 commit 的几何 URL；文件取一次后缓存在 `files/school-roads/<digest>.json`，之后离线可用。
  - **可扩展**：新增一所学校 = 在 `campus-nav` 提一个 PR（放一份 GeoJSON + 清单加一行），不改客户端代码、不发版、不打包几何。
  - **清单只有一份**：就是 `campus-nav` 里那份，APK **不**内置副本。内置副本会变成第二个事实源，别人加一所学校它就静默过期；而且副本里的条目同样指向 jsDelivr，救不了它想救的离线场景。清单在第一次查表时按需拉取（不在启动时预热），拉不到就报「清单下载失败」并下次重试。
  - 校名归一化是契约：服务端同一校区会带空格、不带空格、用全角或半角括号，几种拼写必须落到同一个 digest（`SchoolRoadsCatalogTest` 用合成校名钉死规则）。
  - **仓库里不出现真实校名**：只提交 digest（SHA-256 不可逆），测试用合成校名验证归一化规则。
  - **画法**：普通道路细棕线、`traverse:"ring"`（跑道/环岛）琥珀色虚线、`traverse:"area"`（广场）淡填充、`random_exclude` 的门侧路段单独一层细虚线——「在路网里、但生成点位时永不选用」这件事要看得见。四个 source 自成一组（`school-road` / `school-ring` / `school-area` / `school-gate`），两个页面共用。
  - **失败不阻塞**：这所学校没有清单条目（`SchoolNotPublishedException`）、下载失败、文件解析不出来，都只在图卡底部写一行原因，跑区和生成照常可用；「重新加载路网」与「重新加载跑区」是两个独立按钮。
  - **调试**：debug 包可在 `Android/data/com.campusrun.client.debug/files/school-roads.geojson` 放一份文档，它优先于清单与网络，release 不读这个路径。
  - **两个页面共用**：跑步页与记录页都把账号学校的路网传给地图（画在跑圈图层之下）；OSM 底图删除后，没有清单条目的学校地图上就只有跑圈与点位。

### 老师绑定

- 读取当前绑定 + 候选（同一个 `api/v69/student/get/class`，本地过滤），搜索 240 ms 防抖。
- 绑定走 `api/v67/student/choose/class`（body `{cid, mid}`，2026-10-30 实测确认），解绑走 `api/v43/student/cancel/class`（无 body）。
- 绑定的**成功判据是回读**：写完立刻重读 `student/get/class`，只有该老师 `myTeacher=true` 才算成功； 200 + `error:10000` 不算。老师的班多于一个时必须先选班——写接口提交的是 `cid`，不是老师。
- 选中后出现轻量二次确认底栏，班里多于一个时底栏带一行可横向滑动的班级 chip。
- 绑定失败保留旧绑定并弹出服务端/网络错误原文。
- 当前老师持久化在本机，跑步页与「我的」共用。

### 我的

- 个人信息（`api/v76/user/homePageBaseUserInfo`，字段多候选）、本学期里程/次数（`api/v55/runnings/recordssummary/semester`，带进度条）。
- **我的老师**（`ui/teacher/TeacherScreen.kt`）与**跑步记录**（`ui/history/HistoryScreen.kt`）都是「我的」的二级页。历史页 2026-11-27 回归：列表（分页、日期分组、达标徽章）+ 详情（轨迹地图 / 六格总览 / 每公里表 / 配速·步频·海拔曲线），数据走 `RunHistoryRepository`，轨迹由 core 的 `obsRunRead` 从 OBS 对象解出。
- 关于对话框：版本 + 上传说明。
- 退出登录。

### 其它

- 登录：可替换 `AuthRepository`（现役 `RemoteAuthRepository`），GeeTest 走原生 WebView。
- Material 3 色板，浅色/深色跟随系统，edge-to-edge。
- 无广告、推送、统计 SDK；Manifest 里的权限只有：`INTERNET`、`ACCESS_FINE/COARSE_LOCATION`、 `FOREGROUND_SERVICE(_LOCATION)`（跑步前台服务）、`POST_NOTIFICATIONS`（跑步通知）、 `ACTIVITY_RECOGNITION`（步数）与 `BODY_SENSORS`（心率）。除定位外的传感器权限都可拒绝，拒绝后只是对应指标变 `—`。`usesCleartextTraffic=false`。

## Live API 契约

证据来源：`.scratch/jadx-business/sources/com/zjwh/android_wh_physicalfitness/net/CommonServer.java`、`CommonApiManager$getLogin$1.java`、`core/HttpUtil.java`、`core/o00O00O.java`、`hybrid/channel_runtime/net/NativeNetworkCommonHeaders.java`。

| 用途 | 方法 | 路径 | 当前实现 |
| --- | --- | --- | --- |
| 密码登录 | POST | `api/v70100/login` | 已实现：Basic + JSON |
| 当前选课/老师 | GET | `api/v69/student/get/class` | 已实现：读取当前绑定 + 候选 + 客户端过滤 |
| 取消选课（解绑） | POST | `api/v43/student/cancel/class` | 已接入「解绑」；请求体待确认 |
| 学生选课（绑定） | POST | `api/v67/student/choose/class` | 已接入「绑定」；请求体 `{cid, mid}` **2026-10-30 实测成功**，写入后以回读 `myTeacher` 为准 |
| 跑法策略 | POST | `api/v70103/runModePolicy` | 已接入：`policy` / `minDistance` / `runAreaModels[]` 的唯一来源；实测只回 `policy ∈ {0,1}` |
| 跑区几何 | POST | `api/v1/getGeoFenceForRun` | 已接入：跑区多边形（`glon/glat`），跑区几何的唯一来源；实测 200/10000，37 顶点 |
| 随机/顺序取点 | POST | `api/v560/get/1/distance/{minDistance}` | 已接入；`sign` 离线算，**实测 200/10000 返回 5 个点**（真 `sign`）；5 分钟内限 3 次 |
| 定点跑打卡点 | POST | `api/v560/get/destinationRun/points` | **不调用**：带鉴权实测仍 404（`absent`），`policy==2` 直接停 |
| 校园区列表 | POST | `api/v560/running/campusZoneList` | **不使用**：线上 404（旧常量已换成 `v61101/campus/zonelist`） |
| 学期跑步汇总 | POST | `api/v55/runnings/recordssummary/semester` | 已接入「我的」；body `{sid}` 已实测 200/10000（**`sid=0` 返回全零，要传当前 sid**） |
| 用户信息 | GET | `api/v76/user/homePageBaseUserInfo` | 已接入「我的」；字段多候选 |
| 跑步历史 | POST | `api/v70230/runnings/records` | 契约保留，UI 不用（记录本机优先，服务端历史不作为列表来源） |
| 单条跑步记录 | POST | `api/v70320/runnings/get_one_record` | 契约保留，未接入 UI |
| 保存跑步 | POST | `api/v70260/runnings/save/record` | **已接入**（Live）：`RunUploadQueue` 跑完自动提交；`10304` = 已存在，签名被拒按 dex 路径补发 `originalSign` |
| OBS 临时地址 | POST | `api/obs/temporary/url` | **已接入**（Live）：取 OBS `PUT` 凭证，信封 `PUT` 成功后才调 `save/record` |
| 服务器时间门控 | GET | `api/v3/getserver/gmttime` | **已接入**：与设备时钟偏差 > 5 分钟即拒传并显示服务端原话 |

早期端点清单草稿里的旧路径（例如 `v70300/user/homePageBaseUserInfo`、`v70260/runnings/get_one_record`）与 Android 业务 dex 不一致时，以 `CommonServer` 的注解为准；客户端不再自带路径表，行名与 path 只有 `core/src/api/endpoints.rs` 一处。

### 登录

```http
POST api/v70100/login
Authorization: Basic base64(username:password)
Content-Type: application/json

{"loginType":1,"device_model":"...","os_version":"..."}
```

- `loginType=1` 是密码登录，来自 `LoginActivity.goLogin(1)`。
- `uuid` / `smscode` 是可选项，当前客户端不发送。
- 成功后保存 `token`、`uid` 和展示字段到本机会话；重启仍保持登录。

### 请求头

每个业务请求都带：

```text
Accept, Content-Type, appVersion,
DeviceId, osType, osVersion, deviceName,
uid, token, timeStamp, tokenSign, nonce
```

`tokenSign` 的实现（`core/src/headers.rs` 的 `token_sign`）：

```text
preSign = "timeStamp=<ms>&token=<token>&uid=<uid>" + "&wh2016_swcampus"
tokenSign = md5(preSign).lowercaseHex
```

键按字母序排序，盐来自 `res/values/strings.xml:md5_sign_salt`，算法来自 `core/o00O00O.java`。单元测试使用固定向量锁定了结果。

### 老师

没有确认的独立“搜索老师”接口。`getStudentClass` 返回当前账号的选课/老师数据，客户端对 `teacherName`、院系、标签做本地过滤。

- 解析候选字段：`teacherResModels`、`classResModels`、`teachers`、`list`。
- 教师字段：`mid` / `teacherName` / `title` / `department` / `className` 等。
- 选课确认使用 `{cid, mid}`，键名来自 `ClassReqModel` 的两个字段，等级 **`likely`（最佳假设，不可当契约）**：该类在 entity dex 里没有任何外部构造点，无法证明 native 的 `uploadData` 用了它；键序 `unknown` （构造器实参序是 `mid` 先）。**仍需一次明文抓包确认**（App 自带 `Log.d("----->>>加密前body …")`，不需要 root）。见 `../`.agents/knowledge/api-endpoint-contracts.md`` §0.1 与 `../`.agents/knowledge/api-endpoint-contracts.md``。缺少 `cid`/`mid` 时直接报 TODO，不提交空对象。

### 跑步（定点跑）

- 跑法：`POST api/v70103/runModePolicy` → `policy`（0 随机 / 1 顺序 / 2 定点），客户端无本地常量、无 fallback。
- 校园区几何：`POST api/v1/getGeoFenceForRun`（`{updateTime, geoFences:[{id,name,points[37]}]}`），只读 `points[].glon/glat`（GCJ-02）；**`campus/zonelist` 只有 `name/unid/allowChange`，没有多边形**。
- 打卡点：`POST api/v560/get/1/distance/{minDistance}`，**已实测可用**（`sign` 正确即 200/10000）： `data = {pointsResModels[{lon,lat,isFixed,pointName,glon,glat}], prizeResModel, sportStartTime}`， 3 次样本每次 5 个点；`glon/glat` 是 GCJ-02（优先读），`lon/lat` **不是 WGS-84** （比 `glon/glat` 稳定偏约 962 m，BD-09 量级但常数不一致，见 ``.agents/knowledge/api-endpoint-contracts.md`` §3.4.7）；半径字段给就用、没给用 25 m（= 官方客户端判定常量，服务端今天不下发这个字段）。**同一账号 5 分钟内最多取 3 次点**（第 4 次 `10603`）。
- `policy==2`（定点跑）**不发取点请求**：`api/v560/get/destinationRun/points` 带鉴权仍 404（`absent`），只显示服务端 `message`；且服务端当前 `runMode 0–9` 只回 `policy ∈ {0,1}`，这条分支线上不会触发。
- 点位与轨迹先落本机；跑完按官方链路提交（见下文「上传链路」）。
- 上传链路按业务 dex 的四步实现，代码在 `data/run/upload/`：

  1. `GET api/v3/getserver/gmttime`，设备时钟与服务端偏差 > 5 分钟即拒传（`RunUploadRepository`）；
  2. `POST api/obs/temporary/url` 取 OBS 凭证；
  3. `PUT` 轨迹信封到 OBS（`ObsUpload` / `RunReportBuilder`）；
  4. `POST api/v70260/runnings/save/record`，`10304` = 已存在即成功，`验证签名失败` 时补发 `{uuid, originalSign}` 后停止重试。

`uuid` 在多次重试之间复用，所以重试不会产生重复记录。
- 历史请求体（`RunHistoryPImpl.requestHistoryList`）仍记录在案，供以后实现只读历史：

```json
{"pageNum":1,"pageSize":20,"sid":0,"type":0}
```

### 我的

- 个人信息：`GET api/v76/user/homePageBaseUserInfo?uid=`，多候选字段（`nickname/nickName/realName/name`、`schoolName`、`studentNo/stuNo/studentId`、 `departmentName`、`enrollmentYear`），取不到就用登录响应的展示字段。
- 本学期：`POST api/v55/runnings/recordssummary/semester`，字段候选来自 `SingleSemesterRunInfo.toString()` 模板：`semesterDis`、`semesterGoal`、 `semesterValidDis`、`semesterCount`、`semesterValidCount`。请求体未确认，发空对象，被拒则在卡片上显示错误，**不显示 0 km**。

## 响应与错误

- 先按明文 JSON 解析 `BasicBean`：`error/status/code/resultCode`、`message/msg/desc`、`data`。
- 响应不是 JSON 对象、是 JSON 字符串、或缺少 `error/message/data` 根字段时，抛出带 `needsDecryption` 标记的错误，UI 显示 `needsDecryption`，**不会当作成功**。
- 业务错误码非 0 时显示服务端 `message`。
- 老师/跑步解析不到已知字段时显示契约错误，不把未知数据伪装成记录。

## 未确认 / TODO

- ~~`headerSign` 的**服务端接受度**~~ **已解决（2026-10-30）**：本地生成的易盾密文已被网关接受，真机 live 下 `login` → `user/info` / `student/get/class` / `recordssummary` 全 200/10000 （``.agents/knowledge/emulator-debugging.md`` §3）。
- **易盾 SDK 已不在请求路径上（2026-11-23）**：`headerSign`、包体信封与响应信封都由 core 的纯 Rust 实现给出（`core/src/headers.rs`、`core/src/crypto.rs`、`core/src/envelope.rs`），客户端不再加载 `libnetseckit`，也就没有 `nativeLibraryInstalled()` 那类预检，没有 `createWithLoader` 的降级分支，也没有 `headerSign disabled` 这条日志。当时那段预检的结论（`nativeLibraryDir` 在 Android 14+ 恒为空，必然假阴性）留在 ``.agents/knowledge/emulator-debugging.md`` §2。
- `DeviceId` 仍是每安装一次的随机 32 位 hex，不是官方 OAID/指纹算法。
- ~~请求体/响应体加密：服务端可能使用易盾/SecretUtils；当前只处理明文 JSON，加密响应标记 `needsDecryption`~~ **已解决（2026-11-23）**：加解密由 core 的纯 Rust 实现承接（同上条）；core 解不开的响应仍标记 `needsDecryption`（`ApiEnvelope.kt:54`）。
- 绑定/解绑请求体的键序：`{cid, mid}` 与 `{mid, cid}` 都实测成功，服务端不依赖键序； `api/v43/student/cancel/class` 客户端**确定不发 body**（Retrofit 层无参数），服务端是否要求 body 未知。两者都**没有抓包确认**；缺少 `cid`/`mid` 时直接报 TODO，不提交空对象。
- `api/v560/get/1/distance/{minDistance}` 的**响应形状已由服务端真值确定**（2026-10-30 09:30 真实会话， `sign` 正确即 200/10000）：`data = {pointsResModels[{lon,lat,isFixed,pointName,glon,glat}], prizeResModel, sportStartTime}`， `glon/glat` 是 GCJ-02、`lon/lat` 不是 WGS-84（约 962 m 偏移，BD-09 量级，见 ``.agents/knowledge/api-endpoint-contracts.md`` §3.4.7），每次 5 个点（3 次样本），`isFixed=1` 恰好 1 个但位置随机。见 ``.agents/knowledge/run-session-contract.md`` §2.5。`CheckpointParser` 的多候选容错**保留**（成本为零，且服务端字段未来可能变），但已不再是"形状未知"。请求体七字段与 `sign` 算法同时被证有效。注意**同一账号 5 分钟内最多取 3 次点**，第 4 次回 `10603` —— 联调时别连点。
- `api/v560/get/destinationRun/points`：**线上不存在（`absent`）**，不是"待确认"——带真 token + 真 `sign` 复现 404，且服务端当前不下发 `policy=2`（`runMode 0–9` 全扫只回 0/1）。`policy==2` 直接停止，不调用。
- `api/v55/runnings/recordssummary/semester` 的请求体（学期 id 字段）。
- `api/v76/user/homePageBaseUserInfo` 的精确字段名（多候选，未用真实账号验证）。
- 服务端打卡半径字段名（`radius`/`radiusMeters`/`range` 三个候选都读）：服务端今天**完全不发**这个字段，兜底是官方客户端判定常量 **25 m**（`<=`，见 ``.agents/knowledge/run-session-contract.md``）。
- 原版 `SportJniUtils.isValidPoint` 的精度/速度阈值：当前按经验值（精度 ≤ 50 m，单段 > 100 m 只画不计）。
- token 刷新、设备绑定/切换（18001/18002/18003）、`DeviceId` 的真实指纹算法。
- 生产级 token 存储（当前 SharedPreferences，TODO 换 EncryptedSharedPreferences/Keystore）。
- 模拟位置只做提示（`Location.isMock` 可被 root 清除），没有更硬的防作弊。
- 上传链路已实现，但只有 `arm64-v8a` / `armeabi-v7a` 带 `libnetseckit`，x86_64 模拟器上 Live 登录不可用（`headerSign` 降级为 `null`），所以上传链路只在 ARM 真机上有真实证据；模拟器上验证的是单元测试。
- 极验（GeeTest）的 `emitSenseData` 未接，极端风控场景可能被拒。

## 验证

```bash
./gradlew :app:testDebugUnitTest --offline
./gradlew :app:assembleDebug :app:assembleDebugAndroidTest --offline
./gradlew :app:lintDebug --offline
ANDROID_SERIAL=emulator-5554 ./gradlew :app:connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=com.campusrun.client.MainFlowTest
```

结果（0.5.1，2026-11-23 本仓库实跑）：

| 命令 | 结果 |
| --- | --- |
| `testDebugUnitTest --offline` | **766 个测试 / 85 个类，0 失败**（2 项跳过）（2026-11-27 实跑） |
| `assembleDebug` + `assembleDebugAndroidTest --offline` | BUILD SUCCESSFUL |
| `lintDebug --offline` | **0 errors / 21 warnings**（依赖可升级版本与目录提示为主） |
| `connectedDebugAndroidTest` | 9/9 通过（2026-11-01 那次；其后演示模式与主流程测试删除，现 androidTest 8 个 `@Test`：source 桥 / 采集引擎 / 包体对照，需真机跑） |

APK 路径：

```text
client/app/build/outputs/apk/debug/app-debug.apk
```

发布包不随仓库走（按 tag 由仓库主编译分发）；当前版本 0.5.1 / versionCode 7。

> Base URL 只从构建参数来，不要在 `gradle.properties` 里写死。仓库里有一处生产主机字面量：`core/src/session.rs` 的 `DEFAULT_BASE_URL`（`https://run.gxapp.iydsj.com/`），它既是会话的默认网关，也是跑步域请求体签名里 `origin` 的默认值（`core/src/headers.rs` 的 `path_sign`；dex 侧是 `core/Utils.OooO0Oo` 把 origin 拼进待签名串），**不是**客户端硬编码的网络目标——请求实际发往哪由 Base URL 决定。它编在打进 APK 的 `libcampusrun_core.so` 里（`strings` 可见）。渠道由构建参数决定，不由版本号决定：`-PSPORTS_WORLD_API_BASE_URL=…` 有值即实连。

## 截图

仓库**不保留截图**（2026-11-26 起）：此前的 360×740 dp 浅色/深色矩阵（`screenshots/01-*` … `58-*`，另有根目录 `screenshot-release.png` / `screenshot-rust.png`）是 QA 与 UI 评审的现场记录，已按过程产物处理——整体删除，原文随 git 历史可考。Live 渠道的上传分支（待上传 / 已上传 / 上传失败）由单元测试钉住，本就没有截图。

验收要用截图时输出到仓库根的 **`.scratch/`**（整目录 gitignore，见 `AGENTS.md` §1.5），按批次建子目录，不留进仓库；正式发布时文档内插图的规范另行规定。

## 结构

```text
client/app/src/main/java/com/campusrun/client/
  data/
    api/          CoreGateway、端点、请求头、信封与响应解析
    auth/         AuthRepository（Remote）+ GeeTest
    session/      token/uid 会话持久化
    location/     定位源、GCJ-02、几何、校园区与打卡点仓库；校名 digest 与校内路网（SchoolRoads*）
    map/          MapLibre 离线 style 与 source 构造（OfflineMapStyle）
    teacher/      老师仓库（读取/绑定/解绑）与当前选择
    run/track/    CheckpointTracker、TrackSample、本机 TrackStore
    run/session/  前台服务会话：状态机、控制器、通知、宿主
    run/sensor/   步数（COUNTER/DETECTOR）与心率采样
    run/upload/   上传链路：时间门控、OBS 凭证、信封、save/record、重试队列
    profile/      个人信息与学期汇总
    model/        跨层数据模型
  ui/
    auth/         登录
    run/          跑步页：RunScreen + RunViewModel + components/（格式、状态条、指标、控制、对话框）
    map/          RunMapView（MapLibre）+ RunMapState
    teacher/      我的老师（二级页）：当前绑定 / 搜索 / 绑定 / 解绑
    profile/      我的页
    components/   通用卡片、空/错误/加载态
    theme/        Material 3 色板、字体与动效（跟随系统深浅色）
app/src/test/                JVM 单元测试
app/src/androidTest/         仪器测试：source 桥、采集引擎、包体对照（8）
app/src/main/assets/map/     MapLibre style
```
