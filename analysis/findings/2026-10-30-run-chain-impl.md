# 跑步链路重做（顺序/随机取点 + 修静默假跑）— 实现记录（2026-10-30）

对象：`client/`（Kotlin/Compose 第三方客户端 `com.campusrun.client`）
依据：[`docs/27-run-mode-availability.md`](../../docs/27-run-mode-availability.md)、
[`docs/25-run-session-contract.md`](../../docs/25-run-session-contract.md) §2.3/§3/§5、
[`analysis/findings/2026-10-30-run-mode.md`](2026-10-30-run-mode.md)、
[`analysis/findings/2026-10-30-run-points-probe.md`](2026-10-30-run-points-probe.md)

> 本轮**没有发任何请求、没有碰设备**。只跑了 `cd client && ./gradlew :app:testDebugUnitTest`。
> **未 git commit。** 未改 `docs/`、未改 `analysis/`（除本文件），未改 `data/api/EndpointProbe.kt`。

---

## 0. 一句话结论

跑链现在按 `docs/27` 路线 B 实现：**先 `runModePolicy` → 再 `getGeoFenceForRun` → 再
`v560/get/1/distance/{minDistance}`**；`policy=2` 在客户端就地停下并显示服务端文案；两处
「静默假跑」——**404 回退内置假点位**、**zonelist 解析出 0 个跑区**——都已删除，失败一律变成
可读文案 + 禁止开始。取点请求体与 `sign` 按契约实现，但**仍未实测**（见 §3）。

---

## 1. 改了什么（文件:行 → 测试名）

### 1.1 新增：跑法策略

| 位置 | 内容 |
| --- | --- |
| `data/run/RunPolicy.kt:24` | `RunMode`（0 随机 / 1 顺序 / 2 定点 / 其它 UNKNOWN），`usesDistanceChain`：定点走另一条已下线路由，不算「可用」 |
| `data/run/RunPolicy.kt:55` | `RunArea`（id/name/valid/select/fenceIds）与 `RunPolicy`（policy/mode/minDistance/areas/geoFenceUpdateTime/message）；`runAreaId` 无匹配区时是 **-1，不是 0**；`distanceChainReady` 要求 `minDistance > 0` |
| `data/run/RunPolicy.kt:111` | `RemoteRunPolicyRepository`：`POST api/v70103/runModePolicy`，body 五字段 `{runMode:1, ruleUpdateTime:0, geoFenceUpdateTime:0, selectUnid, operateType:0}` |
| `data/run/RunPolicy.kt:147` | `DemoRunPolicyRepository`（演示模式：policy=1，minDistance=2000） |
| `data/run/RunPolicy.kt:166` | `RunPolicyParser`：信封错误 / `data:null` **原样保留服务端 `message`**；缺 `policy` 报错而不是静默默认 |
| `data/api/ConfirmedEndpoints.kt:41-56` | 新增 `RUN_MODE_POLICY` / `RUN_DISTANCE_POINTS_SUFFIX` / `RUN_GEO_FENCE` |
| `data/api/SportsWorldApi.kt:86-107` | `runModePolicy` / `runDistancePoints(@Path distance)` / `runGeoFences` |

测试：
- `RunPolicyParserTest.policyZeroIsRandom` / `policyOneIsSequentialAndKeepsTheAreaIdForThePointRequest` /
  `policyTwoIsDestinationAndTheDistanceChainIsNotAvailable` / `anUnknownPolicyFallsBackToTheRandomChainLikeTheOfficialClient`
- `RunPolicyParserTest.aBusinessErrorKeepsTheServerMessageWordForWord` / `aMissingDataStillCarriesTheServerMessage`
  （「失败不吞 message」）
- `RunPolicyParserTest.missingPolicyIsAnErrorNotASilentDefault` /
  `noAreaMeansRunAreaIdMinusOne` / `noMinDistanceBlocksThePointRequestInsteadOfAskingForDistanceZero`
- `ApiContractTest.runModePolicyIsAPostWithoutParameters` / `runDistancePointsPutsTheDistanceInThePath` /
  `runGeoFencesIsAPostToTheGeofencePath`

### 1.2 新增：跑区几何改为围栏接口

| 位置 | 内容 |
| --- | --- |
| `data/location/RunFence.kt:23` | `RunFence`（id/name/boundary，**GCJ-02**）、`RunFenceSet` |
| `data/location/RunFence.kt:60` | `RemoteRunFenceRepository`：`POST api/v1/getGeoFenceForRun`，body `{"geoFenceUpdateTime":0}` |
| `data/location/RunFence.kt:104` | `RunFenceParser`：按实测字段 **`points[].glon/glat`** 解析（`lon/lat` 只是同环的另一基准副本，不进模型；`lng/glng` 仅作最后兜底键），<3 点丢弃，重复首点闭合环去重 |
| `data/location/CampusZoneRepository.kt:57` | `RemoteCampusZoneRepository` 改吃 `RunFenceRepository`：zonelist 不再是几何来源；0 个围栏 = 失败（「服务端没有返回跑区围栏」），不再是「0 个区」 |

测试：
- `RunFenceParserTest.theLiveLonLatGlonGlatShapeIsParsed`（用实测响应切片，断言 `glat/glon` 进模型）
- `RunFenceParserTest.lngGlngIsNotTheFieldPairThisEndpointSends` /
  `aRepeatedClosingVertexIsDroppedForTheGeometryHelpers` / `aRingWithFewerThanThreePointsIsDroppedInsteadOfDrawnAsAZone` /
  `containmentUsesTheGcjRing` / `aBusinessErrorKeepsTheServerMessage`
- `RemoteCampusZoneRepositoryTest.zonesComeFromTheGeofenceRings` /
  `anEmptyFenceSetIsAFailureAndNotAnEmptyZoneList` / `a401NeverSurfacesAsARawHttpStatusLine` /
  `aNetworkErrorIsReportedAsANetworkError` / `zonelistShapeStillCarriesNoPolygonAndIsNotInvented`

### 1.3 新增：取点链（policy → fence → points）

| 位置 | 内容 |
| --- | --- |
| `data/location/CheckpointRepository.kt:64` | `RunChainStage`（POLICY / MODE_UNAVAILABLE / FENCE / POINTS）与 `RunChainUnavailable`（message 即可展示文案） |
| `data/location/CheckpointRepository.kt:95` | `RemoteCheckpointRepository`：`policy=2` → 直接「该校未开定点跑」，不发请求；`minDistance<=0` → 拒绝构造 `distance/0`；围栏失败 → 停在 FENCE；空点位 → 失败 |
| `data/location/CheckpointRepository.kt:176` | `fetchPoints`：`POST api/v560/get/1/distance/{minDistance}`，body 七字段 `longitude/latitude/selectedUnid/uuid/runec/runAreaId/sign`，`uuid = UUID.randomUUID()`，`runec=""`，`runAreaId` 取 `RunPolicy.runAreaId` |
| `data/location/CheckpointRepository.kt:191` | `sign = RequestSigner.pathSign("api/v560/get/1/distance/{d}")` |
| `data/api/RequestSigner.kt:70` | `pathSign`：`MD5(("https://run.gxapp.iydsj.com"+path).replace("https","http") + salt5)`，32 位小写 hex |
| `data/api/ApiErrorText.kt:16` | 传输/HTTP 错误 → 「服务端暂时不可用（401），拿不到…」；`IOException` → 「网络连接失败…」；业务错误 **保留服务端 message** |

测试：
- `RunChainSignTest.distance2000MatchesTheDocumentedVector`（`docs/25` §3.3 已知值 `45732c…6065`）、
  `destinationRunPointsMatchesTheDocumentedVector`（`959eb8…e7c0`）、
  `distance1500MatchesTheIndependentlyComputedValue`、`theLeadingSlashIsOptionalButNotIgnored`、
  `theSignIsThirtyTwoLowercaseHexCharacters`、`pathSignDoesNotNeedTheSessionSaltToBeSwappedOut`
- `RemoteCheckpointRepositoryTest.policyTwoStopsBeforeAnyPointRequestAndSaysWhy` /
  `thePointRequestCarriesTheSevenDocumentedFieldsUnderThePolicyPath`（断言路径段 1500、sign 与路径一致、七字段值）/
  `theFenceIsTheAreaPolygonAndNotAZonelistIdentity` / `a10137KeepsTheServerWording`

### 1.4 修静默假跑

| 缺陷 | 旧行为 | 现在 | 位置 | 回归测试 |
| --- | --- | --- | --- | --- |
| **404 静默回退内置假点位** | `RemoteCheckpointRepository.load` 在异常/空结果时 `zone.checkpoints`（asset 假点），用户以为自己跑过 | 回退**删除**；失败 → `RunChainUnavailable` → UI「暂时拿不到点位…」+「重试」，**禁止开始** | `data/location/CheckpointRepository.kt:105-174`；`ui/run/RunViewModel.kt:151-215,558-572` | `RemoteCheckpointRepositoryTest.a404OnThePointRouteIsAReadableFailureAndNotBundledPoints` / `anEmptyPointListIsAFailureNotAnEmptyRun` / `aPolicyFailureKeepsTheServerMessageAndStopsTheChain` / `aFenceFailureStopsBeforeThePointRequest`；`RunViewModelTest.zoneFailureIsSurfacedAndBlocksTheStart` |
| **zonelist 解析出 0 个跑区** | `RemoteCampusZoneRepository` 把 identity-only 的 zonelist 当几何解析 → 恒 0 区，失败还当空列表 | 几何改 `getGeoFenceForRun`；拿不到 → 明确失败文案 | `data/location/CampusZoneRepository.kt:57-100` | `RemoteCampusZoneRepositoryTest.*`（见 §1.2） |

补充：失败时 `RunViewModel` 会把 `CheckpointTracker` 清空（`RunViewModel.kt:172`），避免「旧点位残留 + 新一轮开始」；
`startRun` 在 `zoneError != null || zoneLoading || checkpointsTotal == 0` 时直接拒绝（`RunViewModel.kt:236-246`）。

### 1.5 UI

| 位置 | 内容 |
| --- | --- |
| `ui/run/RunScreen.kt:340-356` | 地图卡：加载中 / 链路错误（带 `run_chain_error` + `run_chain_retry`）/ 空点位 / **「本次跑法：顺序跑 · 围栏名」** |
| `ui/run/RunScreen.kt:373-411` | `ZoneErrorRow`：显示链路文案；`MODE_UNAVAILABLE` 时补一句「本服务端的定点跑取点接口已下线，顺序/随机跑不受影响」且不显示「重试」 |
| `ui/run/RunScreen.kt:574-590` | 开始按钮改用 `canStart`（点位必须已加载），按钮文案「开始跑步」，关闭原因用 `noStartMessage` |
| `ui/run/RunScreen.kt:184` | 标题「定点跑」→「校园跑」（跑法由服务端决定） |
| `ui/run/RunViewModel.kt:545-566` | `modeLabel` / `canStart` / `noStartMessage`；`NO_POINTS_MESSAGE = "暂时拿不到点位，先点「重试」再开始"` |

测试：`RunViewModelTest.aDestinationOnlyCampusShowsItsReasonInsteadOfStarting`（policy=2 文案 + 按钮关闭）、
`RunViewModelTest.aLoadedChainNamesTheServerRunModeAndEnablesTheStart`（policy=1 → 「顺序跑」且可开始）。

> 原始串（`HTTP 404: Not Found`）不会出现：`ApiEnvelopes` 对非 2xx 抛的是 `ApiException(code=…)`，
> `ApiErrorText` 先按 `code ∈ 100..599` 转成「服务端暂时不可用（404）」再送 UI；
> 业务错误则一律用服务端 `message`。已有断言：`a401NeverSurfacesAsARawHttpStatusLine`、`a404OnThePointRouteIs…`。

---

## 2. 行为矩阵（现在）

| 服务端 `policy` | 客户端行为 | 取点路由 |
| --- | --- | --- |
| 0 随机 | 走顺序链（同一路由），UI 显示「随机跑」 | `v560/get/1/distance/{d}` |
| 1 顺序 | 走顺序链 | 同上 |
| 2 定点 | **不发请求**，卡片显示服务端 `message`（默认「该校未开定点跑」） | — |
| 其它 / 缺失 | 随机链（与官方 `RunCreditFragment:1798-1806` 一致） | 同上 |

---

## 3. 依赖未实测契约的地方（**不要在文档里写成"已验证"**）

以下全部**没有在真实会话下发出过一次**，只有静态/历史证据：

1. **`v560/get/1/distance/{d}` 的七字段请求体是否被接受**——最高风险项。
   唯一到达业务层的实测是 `probe-out/20261030-055551/09`：`{"longitude":113.3,"latitude":22.4,
   "selectedUnid":"<字符串>","uuid":"","runec":"","runAreaId":0,"sign":""}` → `200 {"error":10137,"message":"请求不合法"}`。
   现在客户端发的是 `uuid` 36 位、`runAreaId=-1/真实区 id`、`sign` 32 hex、`selectedUnid` 为 int，
   但这个**修正组合从未被实测**。若线上仍 10137，客户端会把服务端原话「请求不合法」显示出来（不吞），
   但这不代表字段错在哪一项。
2. **`minDistance` 的单位**（客户端按米用在路径段，与 `selDistance/minDistance` 同源）——静态结论，未实测。
3. **`runAreaModels[].fenceIds` 与 `getGeoFenceForRun` 的 `geoFences[].id` 是否同一套 id**——
   代码里做了 `fenceIds` 过滤、无命中时回退全量围栏（`CheckpointRepository.kt:214-226`），这是**防御性假设**，
   未逐 id 对照过。
4. **`policy` 当前值**——`runModePolicy` 所有探测都停在 401，本账号现在的 policy 未知；本轮只能保证
   「拿到什么就按什么走」。
5. **取点响应的 JSON 形状**（`PointAndPrize` 在 `data` 下怎么包）：`CheckpointParser` 接受多种候选键，
   属**猜形状**；空结果现在被当成失败而不是兜底。
6. **围栏端点需要鉴权**（无会话时 401）；本轮围栏解析用的是 06:55 那次**真实 200** 的响应切片。
7. **`selectedUnid` 来源**：本客户端没有独立的「跑步校区」偏好，`selectedUnid/selectUnid` 取会话 `unid`
   （`AppContainer.kt:99-106`），与官方 `Utils.Oooo000()`（`sp_key_run_unid` → `UserInfo.getUnid()`）等价但少了"用户改选校区"这一路。
8. **`geoFence` 字段（`RandomConfigBean.geoFence`）**：只解析了 `updateTime`，没有把它当作几何来源。

### 3.1 一句话给编排者

> 下一步只需要**一次带会话的 `POST v70103/runModePolicy`**（拿到 policy/minDistance/areas）+
> **一次正确的 `distance/{minDistance}`**（看是否还是 10137）。这两个响应一到，§3 的 1/2/3/4 全部可关闭。

---

## 4. 测试

```
cd client && ./gradlew :app:testDebugUnitTest
→ 271 tests, 0 failures, 0 errors  (baseline 237 tests, 0 failures)
```

本轮新增 34 个测试，分布在：`RunPolicyParserTest`(9)、`RunFenceParserTest`(6)、`RunChainSignTest`(6)、
`RemoteCheckpointRepositoryTest`(8)、`RemoteCampusZoneRepositoryTest`(5，替换旧文件)、
`ApiContractTest`(3)、`RunViewModelTest`(+3，并把原 `zoneFailureIsSurfacedAndSavedRunFailureIsReported`
拆成 `zoneFailureIsSurfacedAndBlocksTheStart` + `savedRunFailureIsReported`)。

---

## 5. 边界

- 未改 `data/api/EndpointProbe.kt`；未新增依赖；未加地图 SDK。
- 未改 `docs/`、未改 `analysis/`（只新增本文件）；**未 git commit**。
- 未运行任何设备/仿真命令，只跑 JVM 单测。
- `ConfirmedEndpoints.DESTINATION_RUN_POINTS` 保留（标注「线上 404，不得回退」），
  `SportsWorldApi.destinationRunPoints` 也保留但生产代码已无调用方（测试里显式 `unsupported()`）。
