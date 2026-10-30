# 跑法可用性判定：本账号能否定点跑，客户端该走哪条链

对象：`com.zjwh.android_wh_physicalfitness` 7.3.93 (build 407)
方法：**纯离线**——jadx 反编译 + 已落盘的 `analysis/api/probe-out/**` 响应 + 本地 sign 复算；**本轮没有发任何请求，没有碰设备**
证据文件：[`analysis/findings/2026-10-30-run-mode.md`](../analysis/findings/2026-10-30-run-mode.md)（下文"证据 §N"均指该文件）
证据等级沿用 `docs/16`：**confirmed** / **likely** / **unconfirmed**

---

## 0. 结论速览

| # | 问题 | 结论 | 等级 | 证据 |
| --- | --- | --- | --- | --- |
| 1 | `runModePolicy` / `policy` 从哪来？ | **100% 服务端下发**：`POST api/v70103/runModePolicy` → `RandomConfigBean.policy`（int）。客户端无本地常量、无强制分支、无 fallback | **confirmed** | `RunPolicyViewModel.java:125-147`；`CommonServer.java:585`；`RandomConfigBean.java:24,64`；证据 §1 |
| 2 | 请求体是什么？ | `{runMode, ruleUpdateTime, geoFenceUpdateTime, selectUnid, operateType}`；计分跑 `runMode=1`，自由跑 `4`，室内 `5` | **confirmed** | `RunPolicyViewModel.java:127-143`；`RunCreditFragment.java:832…1245`；证据 §1.2 |
| 3 | `home/page` 或 `zonelist` 会不会透露跑法？ | **不会**。`home/page` 真实 200 里 12 个顶层键**没有** `policy`/`runModePolicy`/`allowRun`/`runConfig`；`runModeModel` 只有 `freedomRunCalculate`；`zonelist` 每校区只有 `name/unid/allowChange` | **confirmed** | `probe-out/20261030-055827/01`；`probe-out/20261030-055551/07`；证据 §4.2 |
| 4 | 定点跑取点路由在线吗？ | **不在**。`POST api/v560/get/destinationRun/points` 在 **8 个路径变体**下全 404，同轮对照路由 `v560/get/1/distance/2000` **401**、伪造路径 404 同形；**带真 token + 真 `sign` 复现同一 404**（同轮 g0/g1/g2/g3/k2/k3 全 200）→ 不是鉴权、不是缺 `sign`、不是写法 | **absent**（路由不存在，已定论） | 唯一权威：`analysis/findings/2026-10-30-run-points-probe-authed.md` §B.2/§C.2；带鉴权路径原文仅留 `probe-out/20261030-093041/05-k1` |
| 5 | 定点跑失败会回退到别的路由吗？ | **不会**。`type != 2` 直接 `getFileEndPoint`，失败弹"获取终点失败" | **confirmed** | `CommonApiManager$requestFivePoint$1.java:99-106`；`RunEndStartViewModel.java:129` |
| 6 | 随机/顺序跑的路由在线吗？ | **在**（401 而非 404）。随机跑与顺序跑**共用** `/api/v560/get/1/distance/{d}`，type=2 | **confirmed** | `RunRandomStartViewModel.java:44,141`；`RunSequenceStartViewModel.java:223,323`；`probe-out/20261030-082355/01-e0` |
| 7 | 本账号跑过什么？ | 两条真实历史记录 `policy` 均为 **1（顺序跑）**，reason `type 9 "按顺序通过所有点位"` 已完成 | **confirmed**（历史） | `probe-out/20261030-055732/01,02`；证据 §4.1 |
| 8 | 本账号**现在**的 `policy` 是多少？ | **已实测**：`runMode 0–9` 只回 `policy ∈ {0,1}`（仅 `runMode=1` 回 1），`runAreaModels` 恒 `null`，四个校区 id 结果相同 | **confirmed**（2026-10-30 09:30 真实会话） | `analysis/findings/2026-10-30-run-points-probe-authed.md` §D 第 3 点；`probe-out/20261030-094135/`、`probe-out/20261030-094106/` |
| 9 | 定点跑不可是"服务端整体下线"还是"本跑区没开"？ | **本服务端当前不下发 `policy=2`**；即便下发，路由也不存在（第 4 条），两条路都堵死 | **confirmed** | 同上 + `probe-out/20261030-093041/05-k1`（带真 token + 真 `sign` 仍 404） |
| 10 | `api/v560/running/campusZoneList` | **线上不存在**（404），已被 `v61101/campus/zonelist` 取代 | **confirmed** | `CommonServer.java:269` vs `:457`；`live-probe.md` §7 |

**一句话：定点跑已实测定论——服务端不下发 `policy=2`（`runMode 0–9` 全扫只回 0/1），且
`destinationRun/points` 带真鉴权仍 404、客户端无回退。能跑的是随机/顺序跑：客户端改用
`POST api/v560/get/1/distance/{minDistance}` 取点（真 `sign` 下 200/10000，返回 5 个点）。**

---

## 1. `policy` 的来源链（问题 1）

```
RunCreditFragment（计分跑/校园跑）
   └─ RunPolicyViewModel.getPolicy(runMode=1, operateType=0, isStartSport)
        ├─ body = {runMode:1, ruleUpdateTime, geoFenceUpdateTime, selectUnid, operateType}
        └─ CommonApiManager.o0000OO0(1, body, cb)
             └─ CommonServer.getRunPolicy        CommonServer.java:585
                  └─ POST https://run.gxapp.iydsj.com/api/v70103/runModePolicy
                       └─ BasicBean<RandomConfigBean>
                            ├─ policy              ← 0 随机 / 1 顺序 / 2 定点
                            ├─ runRuleModel.minDistance   ← 后面 distance/{d} 的 d
                            ├─ runAreaModels[]     ← id / valid / name / fenceIds / select
                            ├─ geoFence
                            ├─ message             ← 失败时客户端原样弹
                            ├─ freezeRunTime
                            └─ runFaceCheckConfigDTO
```

分发（`RunCreditFragment.java:1798-1806`）：

| 下发 `policy` | 用哪个 ViewModel | 取点路由 |
| --- | --- | --- |
| 0 | `RunRandomStartViewModel` | `v560/get/1/distance/{d}` |
| 1 | `RunSequenceStartViewModel` | `v560/get/1/distance/{d}`（**同一条**） |
| 2 | `RunEndStartViewModel` | `v560/get/destinationRun/points`（**404**） |
| 其它（含 `-1` 初值） | `RunRandomStartViewModel` | `v560/get/1/distance/{d}` |

**没有本地常量、没有"校园跑强制 =2"之类分支。** 失败路径只有一个：`onPolicyFailed` →
`runPolicySuccess=false` + 开始按钮置灰 + 弹 `message`（`RunCreditFragment.java:2057`）。

`HomeViewModel.java:683-690` 的 `isSequence()` 在 `policy == -1` 时用"第一个点 `position < 5`"
本地推断顺序/随机，并写回本地——这是**显示层兜底**，不是策略来源，也不影响取点路由（取点走哪个路由
由 `syncRunPolicy()` 拿到的 `mPolicy` 决定，而 `mPolicy` 只有 `runModePolicy` 能写）。

---

## 2. 定点跑为什么一定是"取不到点"（问题 2）

`CommonApiManager$requestFivePoint$1.java:99-119`：

```java
if (i2 != 2) { obj = commonServer2.getFileEndPoint(body, this); }   // type 3 → destinationRun/points
obj = commonServer3.requestFivePoint(1, this.$mDistance, body, this); // type 2 → distance/{d}
```

三个分支全部 `CommonServerManager.getCommonServer()`（= `https://run.gxapp.iydsj.com`），
没有跨域名、没有备用路径。`type=3` 一旦 404 → `RunEndStartViewModel.onError` → `showFivePointError("获取终点失败")`。

`docs/25` §2 写"定点跑唯一取点路由 = `destinationRun/points`"是**对的（代码层面）**；
`docs/25` 留的"线上是否 404"这一 open 项，本轮已可关闭：**是 404，且是路由不存在**。

### 2.1 "本跑区没开"还是"服务端整体下线"——离线答不了

两条互斥的假设，需要一次 `runModePolicy` 响应才能分开：

| 假设 | 预期表现 | 现在的证据 |
| --- | --- | --- |
| A. 服务端整体下架定点跑 | `runModePolicy` 永远不返回 `policy=2`；或返回 2 但路由 404（自相矛盾） | 路由 404 已**confirmed**；`policy` 值 unconfirmed |
| B. 本跑区（`unid` 18401–18404）没开 | 该跑区返回 `policy` ∈ {0,1}，`runAreaModels` 里没有定点区 | 无响应体，**unconfirmed** |

两条假设对客户端的结论**不同**：A 意味着"定点跑永久不可做"，B 意味着"换个跑区/等开关打开就能做"。

**注意**：客户端没有"跑区类型"字段能用来筛。"定点跑区"这个概念在代码里只体现为
`policy=2` 这一条由服务端算出来的结果，`runAreaModels` 本身不带"这是定点区"的标记
（`RunAreaModels.java` 只有 `id/valid/name/fenceIds/select`）。

> 注（2026-10-30 补）：本节写于带鉴权实测之前。实测结果见 §0 #8/#9 与 analysis/findings/2026-10-30-run-points-probe-authed.md §D —— `runMode 0–9` 全扫只回 `policy ∈ {0,1}`、`runAreaModels` 恒 `null`、四个校区 id 结果相同，本表 A/B 两行的「`policy` 值 unconfirmed」「无响应体，unconfirmed」均已被取代；但「本账号/本校未开通」与「服务端整体不下发」在这一个账号上仍不可区分，区分方法见 §7 runbook。

---

## 3. 随机/顺序跑的可行性（问题 3）

### 3.1 路由与参数（静态）

```
POST https://run.gxapp.iydsj.com/api/v560/get/1/distance/{d}
body: {"longitude":…, "latitude":…, "selectedUnid":int, "uuid":"36位", "runec":"", "runAreaId":int, "sign":"32位hex"}
sign = MD5(("https://run.gxapp.iydsj.com/api/v560/get/1/distance/{d}").replace("https","http") + salt5)
```

- `{d}` = `RunRuleModel.minDistance`（米）。**必须来自 `runModePolicy` 的真实响应**，不能猜。
  本地复算样例：`/api/v560/get/1/distance/2000` → `45732c140c185c94e096316a297a6065`（与实测一致），
  `/api/v560/get/1/distance/1500` → `aaea477fee58402c79f9f4d1bbcff3c5`（未实测）。
  **注意**：`RunStartViewModel.java:69` 的 `mDistance` 无初值（=0），`:165` 只在
  `CacheDataUtils.OooOOO0() != null` 时才赋值（且三元里的 `: 2` 是死分支）。
  也就是说**没拿到过 `runModePolicy` 就发请求，路径会是 `distance/0`** ——
  这既解释了为什么必须在跑之前先调策略接口，也说明"先拿策略"不是优化而是前置条件。
- `runAreaId` = `RunAreaModels.id`（选中区的那一项）。**没有区时是 `-1`，不是 `0`。**
- `uuid` = 每次取点**现场生成**的 36 位 UUID：`Utils.Oooo0o()` = `UUID.randomUUID().toString()`
  （`Utils.java:653`；调用点 `RunRandomStartViewModel.java:53`、`RunSequenceStartViewModel.java:232`、
  `RunEndStartViewModel.java:51`），不是持久化字段。
- `selectedUnid` = `Utils.Oooo000()`（`Utils.java:591-595`）= `sp_key_run_unid`，未设置时退到
  `UserInfo.getUnid()`，**int，不是字符串**。
- 坐标必须是 GCJ-02 且落在 `v1/getGeoFenceForRun` 的围栏内（`docs/17` §2.2 已确认该接口真实返回 37 点围栏）。

### 3.2 唯一一条真 10137 的对照

`probe-out/20261030-055551/09-p10-five-points.http.txt`（真 token，唯一到达业务层的请求）：

```json
{"longitude":113.3,"latitude":22.4,"selectedUnid":"<字符串>","uuid":"","runec":"","runAreaId":0,"sign":""}
→ 200 {"error":10137,"message":"请求不合法","data":null}
```

对照 §3.1 的七项要求，这条请求**同时**在 4 处不合格：`sign=""`、`uuid=""`、`runAreaId=0`（应为 `-1` 或真实区 id）、
`selectedUnid` 是字符串。所以 10137 不能归因到任何单一字段——**修正后的七字段组合从未被实测过**，
因为当时缺会话。这就是 `docs/25` §6 里"三疑"的真实状态。

> 注（2026-10-30 补）：本节写于带鉴权实测之前。实测结果见 §0 #4/#8/#9 与 analysis/findings/2026-10-30-run-points-probe-authed.md §B/§C —— 10137 的唯一变量是 sign（且与 path 绑定），runAreaId/uuid 已排除；destinationRun/points 带鉴权仍 404。

### 3.3 结论

**随机/顺序跑在协议层是可做的**，且工作量集中在"拿到一次 `runModePolicy` 响应"上：
`minDistance` / `runAreaModels[].id` / `selectedUnid` 三个值都由它给。拿到之后，请求可**完全离线构造**
（sign 已能离线算），只需要一次实测确认服务端接受。

---

## 4. 客户端三条路线（问题 4）

### 4.1 路线对比

| | A. 继续做定点跑 | B. 改走随机/顺序跑链 | C. 只做记录 + 教师绑定，跑标注"不可用" |
| --- | --- | --- | --- |
| 现在的代码 | `ConfirmedEndpoints.kt:34 DESTINATION_RUN_POINTS`；`RemoteCheckpointRepository` 请求它并在异常/空结果时**静默回退到内置资产**（`CheckpointRepository.kt:75,77,83`） | 需要新增 `v70103/runModePolicy` + `v560/get/1/distance/{d}` 两个调用，以及"policy → ViewModel"分发 | 已有：`RemoteRunRepository` 读记录（`v70230`/`v70320`）+ 教师绑定 + `run_themeId` 等本地上下文 |
| 能不能跑通 | **不能**。路由 404 → 永远走资产兜底（等于"假跑"） | **能**，前提是一次 `runModePolicy` 响应提供 `minDistance` / `runAreaId` / `selectedUnid` | 与跑无关，已可用 |
| 依赖缺口 | 服务端把路由重新挂上（客户端不可控） | ① 一次带会话的 `runModePolicy` 实测；② `isValidPoint` 已在 native 侧还原（加权 >65）；③ 上传仍需 `UploadFormatEntity` + GPS 轨迹 + `signRunRecord2`（`docs/25` §6 已确认类体可读） | 无 |
| 剩余工作量 | **不可估**（等外部） | 中：两个 API 接线 + 一个分发层 ≈ 1 个工作日级（不含上传链） | 小：现状即可，只需 UI 上把"开始定点跑"置灰并说明原因 |
| 风险 | 高：用户以为在跑，实际点位与线上无关 | 中：10137 修正组合未实测；上传链未验证 | 低 |

> 注（2026-10-30 补）：本表「风险」列（及「依赖缺口」列第 ① 项）写于带鉴权实测之前。实测后 B 路线的「10137 修正组合未实测」已关闭（真 sign 下 200/10000，`runAreaId`/`uuid` 均不参与校验），「一次带会话的 `runModePolicy` 实测」也已完成；见 §0 #8/#9 与 analysis/findings/2026-10-30-run-points-probe-authed.md §B.2/§C.2。

> **B 路线可以先把第 3 项（上传）拆出去**：取点 + 跑是独立的一步，`save/record` 的签名链是另一步。
> 10137 与上传签名是**两个不同的 sign**（`Utils.OooO0Oo` vs `signRunRecord2`），互不阻塞。

### 4.2 三条路线的硬事实

- **A 路线现在是"假跑"**。`RemoteCheckpointRepository.load()` 在 404/异常/空结果时回退到 bundled asset
  （`CheckpointRepository.kt:75/77/83`），App 看起来能用，但点位是内置的、与账号跑区无关。
  这是本次分析里**唯一会直接误导用户**的点。
- **B 路线的两个接口客户端一个都没有**：`ConfirmedEndpoints.kt` 只有 `DESTINATION_RUN_POINTS` 和
  `CAMPUS_ZONE_LIST`（且 `:29` 的注释已记录旧值 `v560/running/campusZoneList` 是 404）。
- **C 路线是唯一现在就能验证着上线的**：`RemoteRunRepository` 的读取路径和教师绑定不依赖任何被下线的接口。
- **A/B 之前还有一个更靠前的坑**：客户端现在**连跑区列表都拿不到**。`RemoteCampusZoneRepository.loadZones()`
  在失败时返回空列表（`CampusZoneRepository.kt:61-72`），而 `zonelist` 的响应本就不含多边形，
  `parseZone` 要求 `boundary.size >= 3`（`:133`）→ 真实 `zonelist` 会被解析成 **0 个区**。
  所以无论 A 还是 B，第一步都得先解决"跑区从哪来"：官方的跑区几何来自 `v1/getGeoFenceForRun`
  （`docs/17` §2.2 已实测为 `{updateTime, geoFences:[{id,name,points[37]}]}`），而不是 `zonelist`。

### 4.3 结论（1-3-1）

**问题：** 定点跑在本服务端已断（路由 404 + 客户端无回退），本账号当前 `policy` 又无法离线确定；
客户端要么继续押注一条已下线的路由，要么切到通的链，要么先交付能用的部分。

> 注（2026-10-30 补）：本节写于带鉴权实测之前。实测结果见 §0 #4/#8/#9 与 analysis/findings/2026-10-30-run-points-probe-authed.md §B/§C —— 10137 的唯一变量是 sign（且与 path 绑定），runAreaId/uuid 已排除；destinationRun/points 带鉴权仍 404。

**三个选项：**

1. **A｜继续定点跑，等会话窗口验证** —— 成本不可估、收益是"如果服务端其实没下线，就不用改客户端"。
   但 8 个变体全 404 已经排除了"路径写错/需要鉴权"两种解释，等待的期望收益很低。
2. **B｜改走随机/顺序跑链** —— 用 `v70103/runModePolicy` 拿 `policy`/`minDistance`/`runAreas`，
   按 `policy` 分发到"随机（0）/顺序（1）"，取点统一走 `v560/get/1/distance/{d}`。
   协议层证据充分（路由 401 = 存在、sign 可离线算、实体类全可读），缺的只是**一次带会话的 `runModePolicy` 实测**。
3. **C｜只做记录 + 教师绑定，跑标注"不可用"** —— 现在就能交付，不误导用户，但放弃跑的功能。

**推荐：B 为主，A 降级为 B 的一个验证步骤，C 作为会话恢复前的临时状态。**

理由：
- 定点跑断掉是**服务端事实**，不是客户端能修的；继续押 A 只会持续产出"假跑"。
- B 与 A **不冲突**：`runModePolicy` 的响应里如果 `policy=2`，说明服务端认为定点跑该开——
  那就说明客户端与服务端不同步，此时 A 的价值才成立；如果 `policy ∈ {0,1}`，B 就是唯一正确解。
  **所以 B 的第一步（一次 `runModePolicy` 实测）同时是 A 的判别实验**，没有沉没成本。
- C 不应作为目标状态：`v560/get/1/distance/{d}` 的路由是通的，把跑砍掉是过度收缩。

**B 的最小执行序列（会话恢复后）：**

1. `POST v70103/runModePolicy`（body 见 `docs/25` 与证据 §1.2）→ 记录 `policy`、`runRuleModel.minDistance`、
   `runAreaModels[*]`、`message`。**这一步同时判定 A/B 的分叉**，并且是第 2 步的前提（否则 `{d}=0`）。
2. 若 `policy ∈ {0,1}`：`POST v560/get/1/distance/{minDistance}`（`runAreaId` = 选中区 id 或 `-1`，
   `uuid` = 36 位，`sign` 离线算）→ 确认不再是 10137。
3. 若 `policy == 2`：这就是服务端与路由不同步的**直接证据**，应作为缺陷上报给服务端侧，而不是继续改客户端。
4. 跑区几何走 `v1/getGeoFenceForRun`（`docs/17` §2.2），不要指望 `zonelist`（它不含多边形，
   客户端现在就是因此拿到 0 个区）。
5. 上传链（`UploadFormatEntity` + `signRunRecord2`）单独排期，`docs/25` §6 已确认可离线复算。

---

## 5. 对 `docs/25` 的修正（交给编排者合并，本任务不改 docs/25）

| # | 位置 | 现状 | 建议 |
| --- | --- | --- | --- |
| C1 | `docs/25` §2.1 端点表 | `destinationRun/points` 等级 `confirmed（路由）/ unconfirmed（线上是否 404）` | **已定论**：改为 **`confirmed（客户端调用）/ absent（线上不存在）`**——带真 token + 真 `sign` 复现 404 + 8 变体地址族扫描，同轮对照路由 401/200（`analysis/findings/2026-10-30-run-points-probe-authed.md` §B/§C）。`docs/25` 已按此合并 |
| C2 | `docs/25` §10 第 2 条 | "`destinationRun/points` 线上是否 404" 列为 open | **已定论：是 404，路由不存在**（同上 §B/§C），该项关闭。open 项换成"服务端是否仍会下发 `policy=2`"（判别实验见本文 §4.3 第 1 步）。`docs/25` 已按此合并 |
| C3 | `docs/25` §2 / §5 | 只写了 type 2/3 的路由分派 | 补：**`policy` 来自 `v70103/runModePolicy`（`RunPolicyViewModel`），客户端无 fallback；`policy` 未知/`-1` → 随机跑** |
| C4 | `docs/25` §9（与 `docs/17` 的 diff） | 未提 `home/page` / `zonelist` | 补：**这两个接口都不能替代 `runModePolicy`**——`home/page` 无 policy 键，`zonelist` 只有 `name/unid/allowChange` |

---

## 6. 仍未确认（要靠哪一次实测才能定）

| # | 未确认项 | 需要的那一次实测 |
| --- | --- | --- |
| 1 | ~~本账号当前 `policy` 与 `runAreaModels`~~ **已定论**：`runMode 0–9` 全扫只回 `policy ∈ {0,1}`（仅 `runMode=1` 回 1），`runAreaModels` **十次全 `null`** | 已做（2026-10-30 09:30 真实会话，`probe-out/20261030-094135/`、`…-094106/`），见 `analysis/findings/2026-10-30-run-points-probe-authed.md` §D 第 3 点。剩余开放点：服务端是否会按学校/时间给**别的账号**下发 `policy=2`——本账号观测不到，验证方法见 §7 runbook |
| 2 | ~~定点跑不可用是"服务端下线"还是"本跑区没开"~~ **已定论（本账号口径）**：本服务端当前**不下发 `policy=2`**，`runAreaModels` 恒 `null`，四个校区 id（18401–18404）结果相同 → 按「本服务端不下发」记 | 同上（`probe-out/20261030-094106/`）。「全局下线 vs 按学校白名单」在这个账号上**不可区分**，要区分得换学校账号，验证方法见 §7 runbook |
| 3 | ~~修正后的七字段 `distance/{d}` 请求是否还 10137~~ **已定论**：不 10137——真 `sign` 下 **200/10000，5 个点**；且「七字段」这个前提也不必要，**只有 `sign` 必须对**（`runAreaId` 取 `-1`/`0`、`runec=""` 均无影响） | 已做（`2026-10-30-run-points-probe-authed.md` §B.2 k2/k3、§C.1） |
| 4 | ~~`uuid` 是否必须 36 位（`""` 是否也接受）~~ **已定论**：`""` 也接受——`uuid=""` + 真 `sign` → **200/10000**（u1） | 已做（同上 §C.1 u1；u2 的 10603 是限流不是参数错误） |
| 5 | `runAreaModels[].fenceIds` 与 `v1/getGeoFenceForRun` 的围栏 id 是否同一套 | 第 1 步响应与已有 geofence 响应逐 id 对照 |

---

## 7. runbook：如何验证 policy=2 是否真实存在

§0 #8/#9 的结论是「**本账号**观测不到 `policy=2`」，不是「这个值在服务端不存在」。
`2` 这个取值的语义目前**只有静态证据**（`RunCreditFragment.java:1798-1806` 把 `policy=2` 分发给 `RunEndStartViewModel`），
线上从未见过。本节是把这个开放点变成可执行实验的步骤清单。

**现象（已实测，2026-10-30 09:30 会话）：**

- `POST api/v70103/runModePolicy` 的 `runMode` 从 `0` 扫到 `9`，只回 `policy ∈ {0,1}`（仅 `runMode=1` 回 `1`）。
- `runAreaModels` **十次全 `null`**。
- `selectUnid` 在 `18401–18404` 之间逐个试过，结果相同。
- 依据：`analysis/findings/2026-10-30-run-points-probe-authed.md` §D 第 3 点；`probe-out/20261030-094135/`（rm0–rm9）、`probe-out/20261030-094106/`（四个校区）。

**三种可能性：**

| # | 假设 | 判别特征 |
| --- | --- | --- |
| a | 本账号 / 本校未开通定点跑 | 换账号/换校区后可能出现 `2`；同一账号下稳定为 `{0,1}` |
| b | 服务端整体不再下发定点跑 | 任何账号、任何校区、任何时间都只回 `{0,1}` |
| c | 需要额外参数才触发（如 `operateType` 非 `0`、`selectUnid` 指定某个特定校区） | 改变参数后出现 `2` |

**验证方法（全部只读，`runModePolicy` 是查询接口，不产生跑步会话）：**

1. **换 `selectUnid` 逐个校区重试 `runModePolicy`** —— 已做过一轮（18401–18404），若拿到新校区列表（`v61101/campus/zonelist`）可再扩一档；固定其它字段（`runMode`、`operateType=0`、两个 `UpdateTime=0`）做单变量对照。
2. **换时间窗口重试** —— 学期初、校内跑活动/比赛期间、以及 `runRuleModel.validTime`（当前 `06:00–21:00`）之外的时段各取一次，看 `policy` 是否随时段变。
3. **换一所已知开过定点跑的学校账号**（如能拿到）—— 这是 (a) 与 (b) 之间唯一能真正分开的实验；(c) 则由第 1 步的 `operateType`/`selectUnid` 变异来试。

**判据：**

- **任何一次**返回 `policy==2` → 证明 (c)：定点跑在服务端仍在，只是需要额外条件（并把该条件补进 §1 的来源链）。
- **全部为 `{0,1}` 且跨校区、跨时间稳定** → 淘汰 (c)，剩下 (a)/(b)；**这两者只能靠服务端变更或官方说明区分**，客户端侧再测也分不开。

**边界：**

- **不要**为此写任何写操作请求（不起跑、不上传、不打卡）。
- 只打 `runModePolicy`（和必要时 `zonelist` / `getGeoFenceForRun` 这类查询），每次实验逐条落盘到 `analysis/api/probe-out/<时间戳>/` 并在 findings 里登记。
- 若观测到 `policy==2`，**先**记录并回报，**不要**顺手去打 `destinationRun/points`（它已定论 404，见 §0 #4）。

> 本节落于 2026-10-30（文档巡逻裁定 TODO-5），写完时全仓已无遗留的待确认标记。

---

## 8. 本轮边界

- 全程离线：**没有发任何 HTTP 请求，没有碰设备**。
- **没有**改 `client/`，**没有**改 `docs/16`、`docs/21`、`docs/24`、`docs/25`、`docs/26`。
- 唯一的计算是本地 sign 复算（§3.1），用于核对 `docs/25` §3.3 的两条值。
- 未 git commit。
