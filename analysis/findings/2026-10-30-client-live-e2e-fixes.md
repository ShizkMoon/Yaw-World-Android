# 真机 Live 验收缺陷修复（问题 2–7，2026-10-30）

**一句话：** `analysis/findings/2026-10-30-client-live-e2e.md` §7 的问题 2–7 全部在 `client/` 内修完，问题 1（`NeteaseCipher`）未触碰；单测 `classes=35 tests=230 failures=0 errors=0 skipped=0`（基线实跑 29 个测试类全绿）；未跑设备、未构建 APK、未 commit。

约束遵守情况：`EndpointProbe.kt`、`NeteaseCipher.kt` 未改动；未新增依赖；未改 `docs/`（本文件是任务要求的交付物，位于 `analysis/findings/`）。

---

## 问题 2（高）本学期里程取不到

**改动**

| 文件:行 | 改动 |
| --- | --- |
| `client/app/src/main/java/com/campusrun/client/data/profile/ProfileRepository.kt:277` | 新增 `fetchSemesterContext()`：先取 `sid`，再发 `recordssummary`。顺序 = home/page 优先，v41 兜底。 |
| `…/ProfileRepository.kt:295` | 新增 `fetchHomeSemester()`：`POST api/v77/home/page {}` → `HomePageInfo.semesterInfoModel`（sid + 目标 + 学期名）。失败/无字段 → `null`，不抛。 |
| `…/ProfileRepository.kt:324` | 新增 `fetchPersonalSemester()`：`POST api/v41/running/getPersonalSemesterInfo {"sid":0}` 只取 `sid`/`sname`，**不读**它的 `semesterGoal`（线上恒 0）。 |
| `…/ProfileRepository.kt:257` | `fetchRunSummary(sid)`：body 改为 `{"sid":<当前学期>}`；服务端回全零对象时返回 `null`。 |
| `…/ProfileRepository.kt:235` | `fetchSemester()` 改为「先 sid 后 summary」；拿不到 sid 时不发 `sid:0`，直接报「没有拿到当前学期的 sid」。 |
| `…/ProfileRepository.kt:267` | 全零对象从「契约可能已变」改成「本学期（<学期名>）还没有跑步记录」。 |
| `…/ProfileRepository.kt:131` | `ProfileMapping.isAllZero()`：判空口径从 3 个字段扩到 5 个（含 `semesterValidDis`/`semesterValidCount`）。 |
| `client/app/src/main/java/com/campusrun/client/data/model/entity/Entities.kt:296` | 新增 `HomePageInfo` / `HomeSemesterInfoModel`（`sid`/`sname`/`semesterGoal: Double`/`goalMethod`）。 |
| `client/app/src/main/java/com/campusrun/client/data/api/ConfirmedEndpoints.kt:50`、`SportsWorldApi.kt:94` | 新增 `HOME_PAGE = "api/v77/home/page"` 与 `POST homePage(@Body)`。 |

**测试**（`client/app/src/test/java/com/campusrun/client/data/profile/ProfileSemesterRepositoryTest.kt`）

| 测试 | 断言 |
| --- | --- |
| `summaryIsRequestedWithTheSemesterIdFromHomePageNeverZero` | 只发 `[9617]`，断言 `0 !in sent` |
| `mileageIsTheSemesterDistanceInKilometres` | `semesterDis=6168` → `6.168 km`、`runCount=3` |
| `fallsBackToThePersonalSemesterIdWhenHomePageHasNoSid` | home/page 无 sid 时用 v41 的 `9029`，且 v41 的 `semesterGoal=0` 不变成 0 km 目标 |
| `theGoalSurvivesEvenWhenOnlyTheFallbackKnowsTheSemesterId` | sid 来自 v41、目标来自 home/page，两者不互相拖累 |
| `anAllZeroSummaryForARealSidMeansNoRunsNotAContractChange` | 全零 → `semester == null`，文案含「还没有跑步记录」且不含「契约」 |
| `noUsableSemesterSkipsTheSummaryCallAndSaysSo` | 无 sid 时 `summaryBodies` 为空（没发 `sid:0`） |
| `homePageFailureDoesNotTakeDownTheUserCard` | home/page 500 不影响用户卡（`阿七` / `20231234`） |

`ProfileMappingTest.theAllZeroObjectIsRecognisedAsNoData` 单独钉 `isAllZero` 的判定边界。

**未修/限制：** 未在真机验证（本轮禁碰设备）；`home/page` 的 `sid` 与目标是否永远同步只能靠下一轮真机确认。

---

## 问题 3（中）目标值读错来源

**改动**

| 文件:行 | 改动 |
| --- | --- |
| `…/ProfileRepository.kt:295-320` | `fetchGoal()` 整段删除；目标只从 `home/page.semesterInfoModel.semesterGoal`（**米**）取，`/ 1000.0` 转公里，`takeIf { it > 0.0 }` 保留。 |
| `…/ProfileRepository.kt:324-352` | v41 分支里明确注释且不读 `semesterGoal`，`goalKm = null`。 |

**测试：** `goalComesFromHomePageInMetresSoTheProgressBarAppears`（`100000.0 m → 100.0 km`，进度 6%；并断言 `personalCalls == 0`，即 home/page 有 sid 时根本不打 v41）、`fallsBackToThePersonalSemesterIdWhenHomePageHasNoSid`（v41 的 0 不会变成目标，`progressPercent` 为 `null`）。

---

## 问题 4（中）学号显示成手机号

**改动**

| 文件:行 | 改动 |
| --- | --- |
| `client/app/src/main/java/com/campusrun/client/data/auth/RemoteAuthRepository.kt:146-154` | `studentNo` 的兜底链去掉 `username`，只认 `studentNo/stuNo/studentId`，都没有则空串；**不再**用 `credentials.account`。 |
| `…/RemoteAuthRepository.kt:162` | 落盘时空串 → `null`。 |
| `client/app/src/main/java/com/campusrun/client/data/session/SessionStore.kt:29` | `UserSession.studentNo` 改 `String?`（`null` 表示「登录响应没给」）；`toCampusUser()` 用 `orEmpty()`。 |
| `client/app/src/main/java/com/campusrun/client/ui/profile/ProfileIdentity.kt:12` | 新增纯函数 `ProfileIdentity.line()`：**没有学号整行返回 `null`**（不再出现 `2025 ·` 这种半截）。 |
| `client/app/src/main/java/com/campusrun/client/ui/profile/ProfileScreen.kt:118` | 该行改为 `ProfileIdentity.line(...)?.let { Text(it) }`，`null` 时整段不渲染。 |

**测试**

| 测试 | 断言 |
| --- | --- |
| `RemoteAuthRepositoryTest.loginWithoutAStudentNumberLeavesItEmptyInsteadOfTheAccount` | 登录响应无学号 → `studentNo == ""`，落盘为 `null` |
| `RemoteAuthRepositoryTest.aStudentNumberInTheLoginResponseIsStillKept` | 响应里有学号时照旧保存（`S01`） |
| `ProfileIdentityTest.noStudentNumberMeansNoLineAtAll` / `aYearWithoutAStudentNumberDoesNotRenderAnEmptySlot` / `aStudentNumberWithoutAYearStillRenders` / `yearAndStudentNumberAreJoined` | 无学号 → `null`；有学号无年级 → 只显示学号 |
| `UserSessionTest.aSessionWithoutAStudentNumberStillBecomesACampusUser` / `theAccountIsNeverHandedOutAsAStudentNumber` | 旧会话（无学号）仍能恢复，账号不会当学号 |

**未修/限制：** 没有 Compose/单元 UI 测试环境（无 `ui-test-junit4` 的 `testImplementation`，未加依赖），所以 `ProfileScreen` 的「不渲染」是靠纯函数 + 调用点 `?.let` 保证，不是渲染快照断言。

---

## 问题 5（低）uid 类型

**改动**

| 文件:行 | 改动 |
| --- | --- |
| `client/app/src/main/java/com/campusrun/client/data/model/entity/Entities.kt:79` | `UserInfo.uid: String?` |
| `…/Entities.kt:104` | `BaseUserInfoEntity.uid: String?` |
| `client/app/src/main/java/com/campusrun/client/data/api/SportsWorldApi.kt:37` | `homePageBaseUserInfo(@Query("uid") uid: String)` |
| `client/app/src/main/java/com/campusrun/client/data/profile/ProfileRepository.kt`（`uid: () -> String?`） | 仓库持有字符串 uid，空串视为缺失 |
| `client/app/src/main/java/com/campusrun/client/data/AppContainer.kt`（`uid = { sessionStore.session.value?.uid?.toString() }`） | `SessionStore.uid` 保持 `Int`，这里是唯一写入前转换点（`Int → String`） |

登录侧 `RemoteAuthRepository.kt:139` 未变：仍是 `data.string(...)?.toIntOrNull()`，非数字 uid 会被拒（原有行为，未扩大改动面）。

**测试：** `EntityDecodingTest.uidIsKeptAsTheStringTheServerSends`（`"14865409"`、非数字 `"student-9527"`、缺失 → `null`、`BaseUserInfoEntity` 同样）、`ApiContractTest.homePageBaseUserInfoSendsTheUidAsAString`（反射断言 query 名 `uid`、参数类型 `String`）。已有断言改为字符串：`EntityDecodingTest`（3 处）、`EntityCodecTest`（3 处）、`EntityCodecTest.wrongFieldTypeFailsInsteadOfBeingCoerced` 改用 `enrollmentYear`（`uid` 现在能接受任意字符串，原先的「类型不符必须报错」用例不再成立）。

---

## 问题 6（低）日志脱敏

**改动**

| 文件:行 | 改动 |
| --- | --- |
| `client/app/src/main/java/com/campusrun/client/data/api/SensitiveLog.kt:12-31` | `sensitiveKeys` 增加 `name`、`teacherName`、`className`、`telephone`、`psign`、`alias`（`studentNo` 原本就有）。 |
| `client/app/src/main/java/com/campusrun/client/data/api/WireLogInterceptor.kt:33,44` | **响应体不再打印**。改打 `← 200 137ms len=145 error=10000 message=成功`：只有长度 + 信封的 `error`/`message`（`message` 截 60 字），`data` 正文一律不落日志。 |
| `…/WireLogInterceptor.kt:55` | 新增 `envelopeSummary()`：非 JSON 体返回空串，只留长度。 |
| `…/WireLogInterceptor.kt:73` | 新增 `describeUrl()`：请求行只打 path + **query 参数名**（`?{uid}`），值（uid/unid 都是标识符）不打。 |

**测试**（`client/app/src/test/java/com/campusrun/client/data/api/SensitiveKeysTest.kt`）

| 测试 | 断言 |
| --- | --- |
| `newlySensitiveKeysAreRedacted` | 7 个新 key 的值全部打码，`error` 保留 |
| `newSensitiveKeysAreAlsoRedactedAsHeaders` | 同名 header 打码，无关 header 原样 |
| `bodyLogLineCarriesOnlyTheEnvelopeSummary` | 日志行含 `error=`/`message=`，不含手机号、不含 `"data"`、不含姓名 |
| `nonJsonBodyIsLoggedAsALengthOnly` | 非 JSON（网关 HTML）只出长度 |
| `urlLogKeepsThePathAndParameterNamesButNotTheirValues` | `…/zonelist?{unid}`，不含 `14865409` |

**未修：** `SecureHeadersInterceptor.kt:106` 的 `SignPayload` 仍整段打签名头 JSON（值为已脱敏的 `***`，键名是协议字段，不含姓名/手机号），本轮未动；如需彻底关闭可另开一条。

---

## 问题 7（低）跑区 404

**改动**

| 文件:行 | 改动 |
| --- | --- |
| `client/app/src/main/java/com/campusrun/client/data/api/ConfirmedEndpoints.kt:28` | `CAMPUS_ZONE_LIST = "api/v61101/campus/zonelist"` |
| `client/app/src/main/java/com/campusrun/client/data/api/SportsWorldApi.kt:70-74` | 由 `@POST(@Body)` 改为 `@GET` + `@Query("unid") unid: String` |
| `client/app/src/main/java/com/campusrun/client/data/location/CampusZoneRepository.kt:57` | `RemoteCampusZoneRepository` 改签名 `(api, unid: () -> String?)`；**非 2xx / 业务错 / 异常一律 `Result.success(emptyList())`**，不再把 `HTTP 404: Not Found` 传上去 |
| `…/CampusZoneRepository.kt:86` | 新增 `CampusZoneParser.parseCampusList()`：只接受 `data` 数组里**带 `boundary`** 的条目（`unid` 也作为 id 候选），无多边形的条目跳过 → 空列表 |
| `client/app/src/main/java/com/campusrun/client/data/location/CheckpointRepository.kt:48-92` | `RemoteCheckpointRepository` 改为「asset 多边形 + `destinationRun/points`」：跑区为空时直接 `RunZoneData.EMPTY`（不再抛「没有返回可用校园区」）；点位失败降级为 zone 自带点位 |
| `client/app/src/main/java/com/campusrun/client/data/AppContainer.kt:97` | 接线：`RemoteCampusZoneRepository(api, unid = { session.unid })`；`unid` 来自登录响应的 `unid/schoolId/schoolUnid/campusId`（`RemoteAuthRepository.kt:166`，解析不到就是空串） |

**测试**（`client/app/src/test/java/com/campusrun/client/data/location/RemoteCampusZoneRepositoryTest.kt`）

| 测试 | 断言 |
| --- | --- |
| `zonesAreRequestedFromTheZonelistPathWithTheSchoolUnid` | 路径 `api/v61101/campus/zonelist`、query `unid=18401` |
| `a404IsAnEmptyListNotAFailure` | 404 → `success(empty)`，错误信息不含 `404` |
| `aNetworkErrorIsAlsoAnEmptyList` | `IOException` → `success(empty)` |
| `aBusinessErrorIsAnEmptyList` | `10137` → `success(empty)` |
| `theZonelistShapeCarriesNoPolygonSoNoZoneIsInvented` | 线上 4 条 `{name,unid,allowChange}` → 0 个 zone（不造 0 面积多边形） |
| `aPolygonIsParsedWhenTheServerSendsOne` | 带 `boundary` 的条目正常解析（`id=18401`、名称） |

`ApiContractTest.campusZoneListIsAGetWithTheUnidQuery` 用注解反射钉住 verb/path/query，防止再退回 POST 404 路径。

**为什么线上仍会是空态（不算未修，是数据面事实）：** 实测 `GET api/v61101/campus/zonelist` 的 `data` 只有 `name`/`unid`/`allowChange`，没有任何坐标或多边形（live-probe §8）。客户端不能凭空生成多边形，所以 Live 模式下跑区列表应为**空列表 + 「还没有可用的校园区数据」空态**，而不是 404 文案。若后续要真实多边形，需要 `POST api/v1/getGeoFenceForRun`（live-probe §9，已 confirmed 37 点多边形），本轮未接：它属于新接口 + 新契约，超出「修 404 文案」的范围，且没有真机可验证。

---

## 测试结果

```
cd client && ./gradlew :app:testDebugUnitTest
classes=35 tests=230 failures=0 errors=0 skipped=0
```

基线（改动前实跑同命令，退出码 0）：29 个测试类（`test-results` XML 数，本轮实测）；用例数 196 取自 `2026-10-30-client-live-e2e.md` §2 的记录，本轮未重新统计基线用例数。

---

## 改动文件

**主代码**

- `client/app/src/main/java/com/campusrun/client/data/api/ConfirmedEndpoints.kt`
- `client/app/src/main/java/com/campusrun/client/data/api/SportsWorldApi.kt`
- `client/app/src/main/java/com/campusrun/client/data/api/SensitiveLog.kt`
- `client/app/src/main/java/com/campusrun/client/data/api/WireLogInterceptor.kt`
- `client/app/src/main/java/com/campusrun/client/data/model/entity/Entities.kt`
- `client/app/src/main/java/com/campusrun/client/data/profile/ProfileRepository.kt`
- `client/app/src/main/java/com/campusrun/client/data/auth/RemoteAuthRepository.kt`
- `client/app/src/main/java/com/campusrun/client/data/session/SessionStore.kt`
- `client/app/src/main/java/com/campusrun/client/data/location/CampusZoneRepository.kt`
- `client/app/src/main/java/com/campusrun/client/data/location/CheckpointRepository.kt`
- `client/app/src/main/java/com/campusrun/client/data/AppContainer.kt`
- `client/app/src/main/java/com/campusrun/client/ui/profile/ProfileScreen.kt`
- `client/app/src/main/java/com/campusrun/client/ui/profile/ProfileIdentity.kt`（新增）

**测试**

- `client/app/src/test/java/com/campusrun/client/data/profile/ProfileSemesterRepositoryTest.kt`（新增，7 个）
- `client/app/src/test/java/com/campusrun/client/data/profile/ProfileMappingTest.kt`（+1）
- `client/app/src/test/java/com/campusrun/client/data/api/SensitiveKeysTest.kt`（新增，5 个）
- `client/app/src/test/java/com/campusrun/client/data/api/ApiContractTest.kt`（新增，4 个）
- `client/app/src/test/java/com/campusrun/client/data/api/EntityCodecTest.kt`（改断言 + 改用例输入）
- `client/app/src/test/java/com/campusrun/client/data/model/entity/EntityDecodingTest.kt`（+2，改 3 处 uid 断言）
- `client/app/src/test/java/com/campusrun/client/data/auth/RemoteAuthRepositoryTest.kt`（+2）
- `client/app/src/test/java/com/campusrun/client/data/location/RemoteCampusZoneRepositoryTest.kt`（新增，6 个）
- `client/app/src/test/java/com/campusrun/client/data/session/UserSessionTest.kt`（新增，2 个）
- `client/app/src/test/java/com/campusrun/client/ui/profile/ProfileIdentityTest.kt`（新增，4 个）
- `client/app/src/test/java/com/campusrun/client/data/teacher/RemoteTeacherRepositoryTest.kt`（仅签名跟改）

---

## 未做

- 未跑设备、未构建 APK、未 install（本轮约束）。
- 未接 `POST api/v1/getGeoFenceForRun`（真实跑区多边形），见问题 7 末尾。
- `ProfileScreen` 的「无学号不渲染」没有 Compose 渲染级测试（无 `ui-test` 单测依赖，未新增依赖）。
- 未 git commit。
