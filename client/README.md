# 校园跑 · Android 第三方客户端

Kotlin + Jetpack Compose Material 3 客户端，只保留两个功能：**定点跑**和**老师绑定**。
底部固定三个入口：**跑步、老师、我的**（「我的」只放账号信息、本学期数据和退出）。

- 没有广告、统计、推送、社交；没有设置中心，主题跟随系统。
- 没有第三方地图与广告 SDK：地图是自绘 Canvas（见 `ui/run/CampusMap.kt`）。
- 轨迹与跑步记录**只保存在本机**，页面上明确写「仅本机」，没有上传路径。

未配置 API Base URL 时是可完整点击的本地演示；显式配置 HTTPS Base URL 后自动切换到真实登录与真实只读接口。配置后网络失败会明确报错，**不会静默回退 Demo**。

设计与取舍见 [`../docs/22-client-minimal.md`](../docs/22-client-minimal.md)。

## 运行

要求 JDK 17+、Android SDK Platform 36、Build-Tools 37.0.0。

### 演示模式（默认，不需要服务器）

```bash
cd client
./gradlew assembleDebug
```

APK：

```text
client/app/build/outputs/apk/debug/app-debug.apk
```

安装：

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell am start -n com.campusrun.client.debug/com.campusrun.client.MainActivity
```

Debug 包名是 `com.campusrun.client.debug`，Release 是 `com.campusrun.client`。

### Live 模式（必须显式提供 Base URL）

```bash
./gradlew assembleDebug \
  -PSPORTS_WORLD_API_BASE_URL=https://<confirmed-host>/
```

约束：

- 只接受 `https://`，不内置生产主机。
- 换行里的 `<confirmed-host>` 不是可用地址；必须由抓包/部署证据确认。
- `usesCleartextTraffic=false`，明文 HTTP 不会工作。
- 配置后 `AppContainer` 装配 `RemoteAuthRepository` / `RemoteTeacherRepository` /
  `RemoteProfileRepository` / `RemoteCheckpointRepository`（`RemoteRunRepository` 契约仍在，
  但 UI 不再使用）；任何网络/解析失败都留在 Live 模式并显示错误。

> **验证边界（2026-10-29 更新）**：`headerSign` 已经能在客户端内生成。易盾 SDK 的
> 放行条件是宿主 APK 的签名块 + 一个内嵌资源，把 `ApplicationInfo.sourceDir` 指向
> 一份 677 KB 的许可证包即可（`tools/make-license.sh`，实验见
> `docs/13-netease-whitebox-and-licence.md`）。真机日志确认
> `NeteaseCipher: whitebox ready=true`。服务端接受度**已确认**（2026-10-30 真机 live：
> `login` / `user/info` / `student/get/class` / `recordssummary` 全 200/10000，见
> `../analysis/findings/2026-10-30-client-live-e2e.md` §3）。

### 含易盾 SDK 的构建

SDK 以独立 dex 形式提供，AGP 的 dex 管线吃不下，需要构建后合并：

```bash
./build-with-sdk.sh assembleDebug        # → build/sdk-out/app-debug-sdk.apk
```

脚本会挑一个空闲的 `classesN.dex` 槽位塞入 SDK dex（AGP 自己会产出多个 dex，固定用
`classes2.dex` 会覆盖掉 androidx.startup 的类），然后 `zipalign` + `apksigner` 重签。
许可证文件由 `../tools/make-license.sh` 生成到 `app/src/main/assets/license.apk`。

## 已实现

### 底部导航（固定三项）

| tab | 内容 |
| --- | --- |
| 跑步 | 定点跑状态机 + 自绘地图 + 本机记录 |
| 老师 | 当前绑定、搜索候选、绑定/解绑 |
| 我的 | 个人信息、本学期里程、当前老师、退出 |

### 跑步（定点跑）

- 状态机：准备 → 进行中 → 暂停/继续 → 已结束；结束时写入本机记录（最多 100 条）。
- **「放弃本次」只在暂停后出现，这是有意的**：`RUNNING` 下只有「暂停」「结束」，
  没有一次点击就能丢弃在跑的记录。跑步中误触是最贵的失败，暂停本身是明确的状态切换
  （胶囊变「已暂停」、配速/精度变 `—`、计时停住），人到这一刻才做「留不留这条记录」的决定。
  所以这是一条两段式：`RUNNING --暂停--> PAUSED --放弃本次--> IDLE`，
  「结束」对话框在 `PAUSED` 下同样提供放弃入口。
- 指标：已用时长、距离（km）、当前配速、已通过点位 n/N、定位精度。
- **自绘地图**：等距圆柱投影（`MapProjection`，经度乘 `cos(lat)`），绘制校园区轮廓、
  打卡点圆（未通过描边 / 已通过实心打勾）、当前位置蓝点 + 精度环、轨迹折线、1-2-5 比例尺。
- **底图自绘，数据来自 OpenStreetMap**（`assets/campus-roads.json`，约 21 KB / 45 条 way / 433 点，
  随 OSM 数据更新略有出入，已转 GCJ-02）。图上只有五层，按顺序叠：
  1. **路网** `roads`（`highway=*`，机动车道粗、步道细，忠于 OSM 走向）；
  2. **建筑** `areas[k=building]`（真实轮廓）；
  3. **水体** `areas[k=water]`（湖泊/水库，relation 多边形的内环是岛，按 even-odd 挖空）；
  4. **绿地** `areas[k=green]`（树林/草地/公园/保护区）；比校区大得多的绿地在最底层、透明度打折，
     它只是"周围有森林"的背景，不是整片校园都是草坪；
  5. **禁跑区** `restricted`（`access=no|private`、军事、施工、墓地、监狱；红色斜线阴影）。
  外加水系线 `streams`（明渠/溪流，`tunnel=culvert` 的地下段不画）和学校轮廓 `campus`（虚线）。
  **图上没有任何地名标签**，只有打卡点的数字——跑动中看一眼就够，标签只会糊在建筑上。
  数据 © OpenStreetMap contributors，ODbL-1.0，左下角印校名 + © OpenStreetMap；只在跑区 `frame`
  内绘制，运行时**不联网**。
  - **relation 必须读**：大湖、森林、保护区在 OSM 里是 multipolygon，环由多段 **open way** 拼成。
    只读 `way` 元素会整块丢失（本校区的人工湖就是这么丢的），只接受已闭合的成员会丢得更多。
    查询带 `way(r)` 把成员 way 选进来，`out body geom` 才带成员几何；拼环、挖洞、按 frame 外扩
    500 m 裁剪（Sutherland–Hodgman）都在 `CampusBasemapBuilder` 里做，单测覆盖
    （`aMultipolygonRingIsStitchedFromItsOpenWays` / `aPolygonFarLargerThanTheFrameIsCutDownToWhatTheMapCanShow`）。
  - **换学校**：`../tools/osm/campus-roads.py --fence <getGeoFenceForRun 原始响应>`，frame 直接取
    服务端围栏的 `glat/glon` 包围盒，不用改脚本里的常量。
  - **兼容**：资产里存了生成时的 `frame`；运行时若服务端围栏和它重叠不足 25%（换了校区/学校），
    底图整体不画，只留跑区、点位、轨迹——宁可没有底图，也不在别的校园里画出广药的宿舍楼
    （`CampusRoads.forFence`，测试 `aBasemapThatDoesNotBelongToTheFenceIsNotDrawn`）。
  - 有测试（`CampusRoadsTest.theBundledAssetIsNotSilentlyEmpty` / `…CarriesAreasAndNames` /
    `…IsScopedToTheFenceItWasGeneratedFor`）保证资产不会悄悄变空、丢多边形或换错学校。
  不引入高德/百度等地图 SDK。
- 打卡点来自 Live 四步链：`api/v70103/runModePolicy` →（`policy==2` 就此停止）→
  `api/v1/getGeoFenceForRun` 取几何 → `api/v560/get/1/distance/{minDistance}` 取点；
  几何字段只读 `points[].glon/glat`（GCJ-02），`campus/zonelist` **不含多边形、不当几何用**。
  Demo 用内置虚构校园区；**判定半径 25 m**（官方客户端 `<= 25.0d`），服务端给了半径就用服务端的。
- **这条链上真正发请求的三步都已在真实会话下 200/10000**（2026-10-30 09:30）：策略（`policy=0`）、
  围栏（`id=1421`，37 个顶点）、取点（5 个点）。`minDistance` 实测 **1500**（不是 2000），写死会取错范围。
- **两处静默假跑已删除**：取点 404/异常时不再回退到内置点位资产；`zonelist` 不再被当成跑区几何。
  `destinationRun/points` 带鉴权仍 404（`absent`），且服务端当前不下发 `policy=2`，所以这条分支线上不触发。
  详见 `../docs/22-client-minimal.md` §1.4、`../docs/25` §2.5/§2.6、`../docs/27-run-mode-availability.md` §4.2。
- 定位用 `LocationManager`（不接 GMS），GCJ-02；无权限、系统定位关闭、模拟位置各有独立提示，
  模拟位置与低精度点不计里程、不算打卡。
- 轨迹与记录**只保存在本机**（`SharedPreferences("local_run_tracks")`），不上传。
- 未绑定老师时**照常可以开始跑**，按钮上方只多一行可忽略提示「未绑定老师，本次成绩不会记入课程」（`RunViewModel.UNBOUND_NOTE`）；绑定只影响成绩归属，不是起跑门禁。

### 老师绑定

- 读取当前绑定 + 候选（同一个 `api/v69/student/get/class`，本地过滤），搜索 240 ms 防抖。
- 绑定走 `api/v67/student/choose/class`（body `{cid, mid}`，2026-10-30 实测确认），解绑走 `api/v43/student/cancel/class`（无 body）。
- 绑定的**成功判据是回读**：写完立刻重读 `student/get/class`，只有该老师 `myTeacher=true` 才算成功；
  200 + `error:10000` 不算。老师的班多于一个时必须先选班——写接口提交的是 `cid`，不是老师。
- 选中后出现轻量二次确认底栏，班里多于一个时底栏带一行可横向滑动的班级 chip。
- 绑定失败保留旧绑定并弹出服务端/网络错误原文。
- 当前老师持久化在本机，跑步页与「我的」共用。

### 我的

- 个人信息（`api/v76/user/homePageBaseUserInfo`，字段多候选）、本学期里程/次数
  （`api/v55/runnings/recordssummary/semester`，带进度条）、当前老师、退出登录。

### 其它

- 登录：可替换 `AuthRepository`；Demo 与 Live 两套实现，GeeTest 走原生 WebView。
- Material 3 色板，浅色/深色跟随系统，edge-to-edge。
- 无广告、推送、统计 SDK；Manifest 只声明 `INTERNET` 与定位权限（`usesCleartextTraffic=false`）。

## Live API 契约

证据来源：`analysis/jadx-business/sources/com/zjwh/android_wh_physicalfitness/net/CommonServer.java`、`CommonApiManager$getLogin$1.java`、`core/HttpUtil.java`、`core/o00O00O.java`、`hybrid/channel_runtime/net/NativeNetworkCommonHeaders.java`。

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
| 跑步历史 | POST | `api/v70230/runnings/records` | 契约保留，UI 不再使用（记录只在本机） |
| 单条跑步记录 | POST | `api/v70320/runnings/get_one_record` | 契约保留，未接入 UI |
| 保存跑步 | POST | `api/v70260/runnings/save/record` | 契约保留，**刻意不调用**（不伪造上传） |
| OBS 临时地址 | POST | `api/obs/temporary/url` | 契约保留，未使用 |

`docs/04` 里的旧路径（例如 `v70300/user/homePageBaseUserInfo`、`v70260/runnings/get_one_record`）与 Android 业务 dex 不一致时，以 `CommonServer` 的注解为准；`ConfirmedEndpoints.kt` 已同步。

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

`tokenSign` 的实现（`RequestSigner.kt`）：

```text
preSign = "timeStamp=<ms>&token=<token>&uid=<uid>" + "&wh2016_swcampus"
tokenSign = md5(preSign).lowercaseHex
```

键按字母序排序，盐来自 `res/values/strings.xml:md5_sign_salt`，算法来自 `core/o00O00O.java`。单元测试使用固定向量锁定了结果。

### 老师

没有确认的独立“搜索老师”接口。`getStudentClass` 返回当前账号的选课/老师数据，客户端对 `teacherName`、院系、标签做本地过滤。

- 解析候选字段：`teacherResModels`、`classResModels`、`teachers`、`list`。
- 教师字段：`mid` / `teacherName` / `title` / `department` / `className` 等。
- 选课确认使用 `{cid, mid}`，键名来自 `ClassReqModel` 的两个字段，等级 **`likely`（最佳假设，不可当契约）**：
  该类在 entity dex 里没有任何外部构造点，无法证明 native 的 `uploadData` 用了它；键序 `unknown`
  （构造器实参序是 `mid` 先）。**仍需一次明文抓包确认**（App 自带
  `Log.d("----->>>加密前body …")`，不需要 root）。见 `../docs/26-teacher-binding-contract.md` §0.1 与
  `../analysis/findings/2026-10-30-uploaddata-native-verify.md`。缺少 `cid`/`mid` 时直接报 TODO，不提交空对象。

### 跑步（定点跑）

- 跑法：`POST api/v70103/runModePolicy` → `policy`（0 随机 / 1 顺序 / 2 定点），客户端无本地常量、无 fallback。
- 校园区几何：`POST api/v1/getGeoFenceForRun`（`{updateTime, geoFences:[{id,name,points[37]}]}`），
  只读 `points[].glon/glat`（GCJ-02）；**`campus/zonelist` 只有 `name/unid/allowChange`，没有多边形**。
- 打卡点：`POST api/v560/get/1/distance/{minDistance}`，**已实测可用**（`sign` 正确即 200/10000）：
  `data = {pointsResModels[{lon,lat,isFixed,pointName,glon,glat}], prizeResModel, sportStartTime}`，
  3 次样本每次 5 个点；`glon/glat` 是 GCJ-02（优先读），`lon/lat` **不是 WGS-84**
  （比 `glon/glat` 稳定偏约 962 m，BD-09 量级但常数不一致，见 `docs/24` §3.4.7）；
  半径字段给就用、没给用 25 m（= 官方客户端判定常量，服务端今天不下发这个字段）。
  **同一账号 5 分钟内最多取 3 次点**（第 4 次 `10603`）。
- `policy==2`（定点跑）**不发取点请求**：`api/v560/get/destinationRun/points` 带鉴权仍 404（`absent`），
  只显示服务端 `message`；且服务端当前 `runMode 0–9` 只回 `policy ∈ {0,1}`，这条分支线上不会触发。
- 点位与轨迹**只在本机**。保存跑步的接口（`api/v70260/runnings/save/record`）刻意不调用：
  真实上传需要 `UploadFormatEntity`、GPS 轨迹与 `signRunRecord2` 签名链路，
  这些都没有在真机上确认过，所以宁可不上传，也不伪造「已同步」。
- 历史请求体（`RunHistoryPImpl.requestHistoryList`）仍记录在案，供以后实现只读历史：

```json
{"pageNum":1,"pageSize":20,"sid":0,"type":0}
```

### 我的

- 个人信息：`GET api/v76/user/homePageBaseUserInfo?uid=`，多候选字段
  （`nickname/nickName/realName/name`、`schoolName`、`studentNo/stuNo/studentId`、
  `departmentName`、`enrollmentYear`），取不到就用登录响应的展示字段。
- 本学期：`POST api/v55/runnings/recordssummary/semester`，字段候选来自
  `SingleSemesterRunInfo.toString()` 模板：`semesterDis`、`semesterGoal`、
  `semesterValidDis`、`semesterCount`、`semesterValidCount`。请求体未确认，发空对象，
  被拒则在卡片上显示错误，**不显示 0 km**。

## 响应与错误

- 先按明文 JSON 解析 `BasicBean`：`error/status/code/resultCode`、`message/msg/desc`、`data`。
- 响应不是 JSON 对象、是 JSON 字符串、或缺少 `error/message/data` 根字段时，抛出带 `needsDecryption` 标记的错误，UI 显示 `needsDecryption`，**不会当作成功**。
- 业务错误码非 0 时显示服务端 `message`。
- 老师/跑步解析不到已知字段时显示契约错误，不把未知数据伪装成记录。

## 未确认 / TODO

- ~~`headerSign` 的**服务端接受度**~~ **已解决（2026-10-30）**：本地生成的易盾密文已被网关接受，
  真机 live 下 `login` → `user/info` / `student/get/class` / `recordssummary` 全 200/10000
  （`analysis/findings/2026-10-30-client-live-e2e.md` §3）。
- **已修（2026-10-30）**：`NeteaseCipher` 的 `nativeLibraryInstalled()` 预检已删除。
  它列 `applicationInfo.nativeLibraryDir` 找 `*netseckit*`，而该目录对 `extractNativeLibs=false` 的包
  在 Android 14+ 恒为空（原版 app 同设备同样为空），**必然假阴性**——SDK 明明能加载却被判成不可用，
  导致 Live 全部空响应。现在改为**直接加载**：`createWithLoader { initialise(context) }`，
  `UnsatisfiedLinkError`（含被 `InvocationTargetException` 包住的）由 `catch` 降级为 `null`，
  并只打一行日志（`libnetseckit unavailable on [<abis>]: <cause>; headerSign disabled`）。
  依据 `analysis/findings/2026-10-30-client-live-e2e.md` §2。
- `DeviceId` 仍是每安装一次的随机 32 位 hex，不是官方 OAID/指纹算法。
- 请求体/响应体加密：服务端可能使用易盾/SecretUtils；当前只处理明文 JSON，加密响应标记 `needsDecryption`。
- 绑定/解绑请求体的键序：`{cid, mid}` 与 `{mid, cid}` 都实测成功，服务端不依赖键序；
  `api/v43/student/cancel/class` 客户端**确定不发 body**（Retrofit 层无参数），服务端是否要求 body 未知。
  两者都**没有抓包确认**；缺少 `cid`/`mid` 时直接报 TODO，不提交空对象。
- `api/v560/get/1/distance/{minDistance}` 的**响应形状已由服务端真值确定**（2026-10-30 09:30 真实会话，
  `sign` 正确即 200/10000）：`data = {pointsResModels[{lon,lat,isFixed,pointName,glon,glat}], prizeResModel, sportStartTime}`，
  `glon/glat` 是 GCJ-02、`lon/lat` 不是 WGS-84（约 962 m 偏移，BD-09 量级，见 `docs/24` §3.4.7），
  每次 5 个点（3 次样本），`isFixed=1` 恰好 1 个但位置随机。
  见 `docs/25` §2.5。`CheckpointParser` 的多候选容错**保留**（成本为零，且服务端字段未来可能变），
  但已不再是"形状未知"。请求体七字段与 `sign` 算法同时被证有效。注意**同一账号 5 分钟内最多取 3 次点**，
  第 4 次回 `10603` —— 联调时别连点。
- `api/v560/get/destinationRun/points`：**线上不存在（`absent`）**，不是"待确认"——带真 token + 真 `sign` 复现 404，
  且服务端当前不下发 `policy=2`（`runMode 0–9` 全扫只回 0/1）。`policy==2` 直接停止，不调用。
- `api/v55/runnings/recordssummary/semester` 的请求体（学期 id 字段）。
- `api/v76/user/homePageBaseUserInfo` 的精确字段名（多候选，未用真实账号验证）。
- 服务端打卡半径字段名（`radius`/`radiusMeters`/`range` 三个候选都读）：服务端今天**完全不发**这个字段，
  兜底是官方客户端判定常量 **25 m**（`<=`，见 `analysis/findings/2026-10-30-checkpoint-radius-25m.md`）。
- 原版 `SportJniUtils.isValidPoint` 的精度/速度阈值：当前按经验值（精度 ≤ 50 m，
  单段 > 100 m 只画不计）。
- token 刷新、设备绑定/切换（18001/18002/18003）、`DeviceId` 的真实指纹算法。
- 生产级 token 存储（当前 SharedPreferences，TODO 换 EncryptedSharedPreferences/Keystore）。
- 模拟位置只做提示（`Location.isMock` 可被 root 清除），没有更硬的防作弊。
- 上传链路（`signRunRecord2`、`UploadFormatEntity`）**不实现**，轨迹只在本机。

## 验证

```bash
./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
ANDROID_SERIAL=emulator-5560 ./gradlew :app:connectedDebugAndroidTest
```

结果：

- `assembleDebug` 通过。
- 356 个 JVM 单元测试（45 个类）通过，0 失败。与「小而美」改动直接相关的：
  haversine（`GeoMath`）、打卡判定（`CheckpointTracker`：25 m 默认半径、越界不通过、
  服务端半径覆盖、累计通过、最近未通过点）、轨迹累计（`RunTrack`：模拟位置/低精度拒绝、
  跳点只画不计）、本机存储（`TrackStore`：含 `NaN` 精度往返、损坏 JSON 容错）、
  地图投影（`MapProjection`：方向、米制比例、fit、1-2-5 比例尺）、老师解析
  （`RemoteTeacherRepository`：多候选键、根/嵌套绑定）、学期汇总（`SemesterSummary`）、
  以及 `RunViewModel` / `TeacherViewModel` 状态机。
- 4 个 Compose 仪器测试（`MainFlowTest`）：三个底部入口、老师搜索/绑定/解绑、
  跑步开始/暂停/继续/结束、搜索无结果空态。
- `lintDebug` 0 errors / 16 warnings（全部是依赖可升级版本与 `mipmap-anydpi-v26` 目录提示）。

APK 路径：

```text
client/app/build/outputs/apk/debug/app-debug.apk
```

Demo 构建（`-PSPORTS_WORLD_API_BASE_URL=`）SHA-256：

```text
1a322d661178b586b9c26c835749f2583f7ca12c4d3b0f4935d34b876a817af8
```

> 构建 Live 包时不要在 `gradle.properties` 里写死 Base URL；仓库任何文件都不包含生产地址。

## 真机验证（0450 设备，文本 dump）

在 `0586D49041A00540`（`com.campusrun.client.debug`）上用
`adb shell uiautomator dump` 逐页核对（本任务禁止截图）：

| 页面 | 实测到的文案 |
| --- | --- |
| 登录 | 「本地演示模式」「进入演示模式」 |
| 跑步 | 「定点跑」「陈屿 · 还没有绑定老师」「已通过点位 0/3」「先绑定一位老师才能开始。」「本地演示」——注（2026-10-30 补）：「先绑定一位老师才能开始。」是**改门禁之前**的 dump 原文，该拦截已删，未绑定老师也能开始跑，见上文「跑步（定点跑）」节 |
| 老师 | 「老师绑定」「当前绑定 / 还没有绑定老师」「林知夏 / 副教授 / 体育学院 · 田径教研室」选中后「待绑定 · 林知夏 / 绑定后用于下一次定点跑 / 绑定」 |
| 我的（模拟器） | 「本学期」「0.0 km」「目标 60 km」「绑定的老师 / 林知夏」「退出演示账号」「轨迹只保存在本机」 |

跑步全流程在 `emulator-5556` 上确认：开始 → 进行中 → 暂停 → 已暂停 → 继续 → 结束 →
「当前用时 00:16，已跑 0.00 km，通过 0/3 个点位。结束后只保存到本机。」→ 结束并保存 →
「本次记录只保存在本机」。

已知环境问题：该真机被其它会话同时安装 Live 包，演示会话会被 `pm clear`/覆盖，
因此「真机绑定点按下去无反应」是环境抢占造成的，同一构建在模拟器上绑定成功并出现
「已绑定 林知夏 老师」。

## 结构

```text
client/app/src/main/java/com/campusrun/client/
  data/
    api/          Retrofit 契约、端点、签名、请求头、响应解析
    auth/         AuthRepository + Demo/Remote 实现、GeeTest
    session/      token/uid 会话持久化
    location/     定位源、GCJ-02、几何、地图投影、校园区与打卡点仓库
    teacher/      老师仓库（读取/绑定/解绑）与当前选择
    run/track/    CheckpointTracker、RunTrack、本机 TrackStore
    profile/      个人信息与学期汇总
    model/        跨层数据模型
  ui/
    auth/         登录（Demo/Live）
    run/          RunScreen + CampusMap（自绘 Canvas）
    teacher/      当前绑定 / 搜索 / 绑定 / 解绑
    profile/      我的（信息、学期、老师、退出）
    components/   通用卡片、空/错误/加载态
    theme/        Material 3 色板与字体（跟随系统深浅色）
app/src/test/                JVM 单元测试（356）
app/src/androidTest/         Compose 主流程测试（4）
screenshots/                 旧版截图（已过时，仅保留作历史记录）
```
