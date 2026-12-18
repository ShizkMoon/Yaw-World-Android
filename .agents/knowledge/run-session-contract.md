---
name: run-session-contract
description: 跑步会话契约：policy 链、取点七字段与离线 sign、isValidPoint 权重表、上传顺序与 gmttime 语义、签名键集合
updated: 2026-12-09
---

## 服务端冻结态（2026-12-08 实测）

月度人工巡查期间服务端冻结跑链：`runModePolicy` 照常 200/error=10000，但 `policy=0`、`runRuleModel=null`、`runAreaModels=null`、`geoFence=null`，外带新字段 `freezeRunTime`（秒）。登录、homePage、records 链不受影响。客户端既有口径把这个状态报成「服务端没有下发最小距离」——判定链（usesDistanceChain/minDistance<=0）如实拒了，没有 bug。巡查结束后 `policy`/`runRuleModel` 恢复即自然解锁。


# 跑步会话契约（起跑 → 取点 → 判定 → 结束 → 上传）

## policy：唯一来源 `POST api/v70103/runModePolicy`

body `{runMode, ruleUpdateTime, geoFenceUpdateTime, selectUnid, operateType}`（无坐标）→ `RandomConfigBean.policy`：0 随机 / 1 顺序 / 2 定点。**客户端没有本地常量、没有 fallback**；`home/page` 与 `zonelist` 都不含跑法字段，不能替代。失败 → 开始按钮置灰 + 原样弹 `message`。非记分跑时段**整链被拒**：2026-11-30 凌晨实测 `runModePolicy` 回 `error=11016 不在有效跑步时间内，无法使用计分跑`，跑圈（围栏/点位）同链拿不到——跑圈按学校缓存（仓库 TODO.md）的动机就在这里。

本账号实测（2026-10-30）：`runMode 0–9` 全扫只回 `policy ∈ {0,1}`、`runAreaModels` 恒 null——**服务端当前不下发 policy=2**，且定点跑路由（见下）线上 404，两条路都堵死。限「当前/本账号/本服务端」口径。

**规则全字段实测**（2026-12-03，`7.3.92` 参照客户端 + debug 包提取登录态，`runMode` 1 与 4 返回同一份 `runRuleModel`；`data` 顶层键 `freezeRunTime/geoFence/message/policy/runAreaModels/runFaceCheckConfigDTO/runRuleModel/timestamp`，两账号 `freezeRunTime=0`、`runFaceCheckConfigDTO=null`、`runAreaModels=null`）：**性别差异只在三个里程数**——`dayGoal` 女 5000.0 / 男 8000.0（米/日）、`minDistance` 女 1000 / 男 1500（米，取点 `{d}` 用）；`minRunTime 360`（秒）、`speedTop 2.17` / `speedBottom 10.0`（min/km，float）、`stepTop 300` / `stepBottom 60`、`timeInterval 30`（秒）、`validTime [{06:00:00–21:00:00}]`、`runningPauseTime 900`（秒，单次暂停上限）、`unqualifiedRate 30`（%）、`intervalStepModel 0`、`speedStandard 900`、`sequenceRule 1`、`freedomElectronicFence 0`、`bluetoothVerify/faceVerify/endRunCalculate/endRunCalculateSingle/freedomRunCalculateSingle` 全 false、`runValidWeek/sequenceStrength` null/0 两账号相同。围栏同 id 1421（37 顶点）。历史 103 条记录（2025-10~2026-11）聚合佐证：`speedTop` 曾是 3.0（2025 学年）现 2.17（2026-03 起），`speedBottom 10.0`、`stepTop 300`、`stepBottom 60` 恒定——**学校会改配置，规则值要按次拉取，不要固化**。

`type` 路由（取点分派）：type 2（随机/顺序）→ `distance/{d}`；type 3（定点）→ `destinationRun/points`（**线上 absent**，`type != 2` 无回退）；type 1 死分支。

## 取点 `POST /api/v560/get/{key}/distance/{distance}`

- `key` 硬编码 `1`；`distance` = `RunRuleModel.minDistance`（**单位米**，本账号 1500）。**必须来自 runModePolicy 真实响应**——没拿到就发请求会变成 `distance/0`。
- body 七字段（顺序固定）：`longitude/latitude`（GCJ-02）、`selectedUnid`（int）、`uuid`（每次取点新生成）、`runec`（恒 `""`）、`runAreaId`（`-1` 或 `RunAreaModels.id`，从不写 0）、`sign`。
- **`runAreaId` 的选择规则**（旁证：外部参照 2026-11-27 按 `RunStartViewModel` 行为复刻，与本账号 `runAreaModels` 恒 null 的实测不冲突）：`runAreaModels` 里先取 `select==true` 的；无选中则取唯一 `valid==true` 的；多个 valid 不自动选；所选围栏 `id` 必须在该区域的 `fenceIds` 里。本账号 `runAreaModels` 恒 null → 走 `-1`；规则只在服务端将来下发区域时生效。
- **`sign` 离线可算、与 path 绑定**：`MD5_hex_lower( ("https://run.gxapp.iydsj.com"+path).replace("https","http") + salt5 )`（salt5 见 [[api-contract-basics]]）。现成向量：`/api/v560/get/1/distance/2000` → `45732c140c185c94e096316a297a6065`；`/api/v560/get/destinationRun/points` → `959eb81bf04b7cf124f1a7c58ff5e7c0`。
- `10137 请求不合法` 的**唯一变量是 sign**：真 sign 下 200/10000，`runAreaId=0`/`-1`、`uuid=""`、`runec=""` 均无影响——**不需要活的跑步会话**。
- 响应 `{pointsResModels[{lon,lat,isFixed,pointName,glon,glat}], prizeResModel, sportStartTime}`；3 次样本每次 5 个点、`isFixed=1` 恰好 1 个但位置随机。坐标警告见 [[geo-datums]]。
- 限流：同账号 5 分钟 3 次，第 4 次 `10603`（[[server-behavior]]）。

## 点级判定 `isValidPoint`（native，已完整还原）

加权打分（满分 85），**严格 >65 且 isGps≠0 且 isEquals==false** 才收：

| 项 | 档位 | 分 |
| --- | --- | --- |
| 卫星数 `count` | `<3` / `3–4` / `5–7` / `8–14` / `≥15` | 0 / 5 / 15 / 25 / 30 |
| GPS 类型 `isGps` | `==1` / `==2` / 其它 | 30 / 20 / 15 |
| 精度半径 `radius` | `<10` / `10–50` / `50–100` / `≥100` m | 30 / 20 / 10 / 0 |
| 速度 `speed` | `>0` / `≤0` | 10 / 0 |

没有「连续 N 次」门槛（`count<3` 也能 70 分过）；`isEquals`（与上点完全相等）直接失败。`mCount` 是失败计数器（连续 4 次无效提示 GPS 差，与判定无关）。core 的采集引擎复刻此规则见 [[collect-engine]]。

## 逐点类型 `MyLocation.type`

`-1` 无效（不入库不入轨迹）/ `0` 正常 / `3` 出围栏（不计 validDis）/ `7` 跳点（本跳均速 `d2 < 2.0` min/km，即 **>8.33 m/s ≈ 30 km/h**——5 s 采样下单跳 >41.67 m；点照收、行照落库照上传、但这一跳不计入 `totalDis`）/ `8`/`9` 恢复标记 / `5`/`6` 起终点；type 10 无写入者（未解）。判定优先级：后台/恢复/围栏先于配速门。这是官方分类，服务端可能重算也可能信任（unconfirmed）——照抄分类，不能反推服务端会放过哪些点。

## 客户端先判的硬门槛

`validDis >= selDistance`（下发，缺省 2000 m）、时长过最小阈值、配速带与步频带（阈值由 runModePolicy 下发，配速单位**秒/1000 m**）、`stopTime` 距今 ≤3 天。

**逐点打卡**（policy 0 随机 / 1 顺序）：打卡半径是**官方客户端判定常量 25.0d**（`RunRandomPImpl`/`RunSequencePImpl`/终点 `OooOO0`/`FivePointPlugin` 四处 `<= 25.0d`；服务端取点响应六字段里**没有半径字段**，不下发）。随机跑遍历**所有**未过点、半径内即过（任意顺序）；顺序跑**只判首个未过点**（`position == 999` 是哨兵）。陷阱：`FivePointPlugin` 里另一处 `<= 25.0d` 是地图缩放档位（`zoomTo(17f)`），不是打卡判定。

**终点跑（policy 2）收尾判一次**：跑动中不判过点（`RunEndPImpl` 不重写 `passPointAndBackType`，基类空实现）；收尾时 `finishSport` 判 `mIsAroundEnd && mDisEnough && mTotalTime >= mSelMinRunTime`，成立才把**第 0 个点**置 `passed=true`，其余恒 false。`isAroundEnd` 调用链是活的（`finishSport:75`），不存在「调用链断」。

**本地上传闸门**（`OutdoorRunViewModel.finishRun`）：`mTotalTime <= 30s || mTotalDis < 100.0` → 记录留本地不发（计分跑只卡 30 s 不卡 100 m，<100 m 也发包写 `complete=false/reason=1`；我们 `isUploadable` 对所有 policy 卡 100 m，属已知口径差）。`distanceEnough` 的舍入：官方 `Utils.OooOOOO` 用 `RoundingMode.UP`（`setScale(2, 1)`），与我们的 HALF_UP 只在 1490–1495 m 对 1500 m 规则这 ≤5 m 带内不一致（[[server-behavior]]）。

**完成判定的另一套**：`CreditRunViewModel.isSportComplete()` 在 policy==2 时**恒 true**（只校验 totalDis≥100 m + 最小时长），与 `RunEndPImpl.isAroundEnd` 是两套并行实现，哪套线上生效 unconfirmed。

## 上传链

`gmttime` → `POST api/obs/temporary/url` 取票据 → `PUT` 信封到华为云 OBS（不跟随重定向）→ GeeGuard 回执 + `isSessionIdPause` 轮询（200 ms × 100 ≈ 20 s，到期强制放行照传）→ `save/record`。PUT 与 save/record 之间**没有确认接口**；save/record 成功时并行发 `api/v70240/run/pv`（人脸 PV）。

**gmttime 语义反直觉**：本地与服务端偏差 **≤5 min 阻塞**（提示改设备时间——说明时间被改过）；偏差 >5 min 通过；请求失败 / 拿不到 → **照样上传**。命名陷阱：`emitSenseData()`=gmttime、`getEmitSenseData()`=GeeGuard 回执，两个同名异物。

**OBS 信封 11 键**（外层 fastjson 明文，每值 gzip+Base64(NO_WRAP)）：`{rrid, uid, uuid, run_data, step_freq_json, speed_json, segment_json, fixed_point_json, runFaceCheck, extension_json, laps_json}`；室内轻量分支只有 `uid/uuid/step_json`。对象名 = `run_data/<yyyyMMddHH(startMillis)>/<uuid>.json`，与 rrid 无关（OBS 前缀官方自身不自洽：createTime 与 timestamp 跨小时桶不一致，官方 bug 照抄）。`run_data` 列解码后的明文是 **LocJsonEntity 对象** `{"allLocJson":"<行数组 JSON 串>","useZip":false}`（2026-11-30 实机读回确认，官方与自传一致），裸数组或字符串包数组是兼容形状——读回解析器（`obs_read.rs` 的 `parse_rows`）三种都要收。

**startTime 语义**：= `SportRecord.createTime`，建记录写墙钟、随后被**一次** gmttime 回调覆盖为服务器时间；`timestamp` 全程不变（每行 flag 基准）。`ServerDate` 的异步同步锚点方法全仓零调用者——官方建记录那一刻也是手机墙钟。

- `save/record` 的 body 就是生成时写下的那一份字节：两个签名覆盖字段值，**重建即破签**。
- `10304` 重复 = 已上传，视为成功。
- `验证签名失败` → 重算 signature 后 `POST api/runnings/upload/originalSign` 传 `{uuid, originalSign}` 兜底一次。命名陷阱：这里传的 `originalSign` 是**带盐**的 signature 值。
- `allLocJson` 在正文里**恒为空是原版设计**——轨迹的唯一载体是 OBS 对象（LocJsonEntity → gzip → Base64(NO_WRAP) → `PUT <type>/<startTime>/<uuid>.json` text/plain）。**运动期静默**（旁证：外部参照 7.3.92 抓包 HAR）：7~10 分钟运动期间客户端不发任何跑步 HTTP，GPS 由本地传感器采样，跑完才走 OBS+结算——时序基线照此，不要在跑动中插入协议请求。

**当前与官方的已知残差**（都是 `error=10000` 语义下服务端未拒的口径差，记录在案）：`errorCode/geeToken` 写死 `("",-999)`（恰为官方 GeeGuard 回执失败的可达值）；`address` 自 2026-12-14 起取 mod 的 `meta.address.city`（随快照落盘，缺字段空串；不再逆地理）。

**2026-12-09 的两条断链与同构闸（已修）**：c3d8f3b 门化删掉 Kotlin `CoreRunPacket.windowsOf` 时没把「存档两列 10 秒行 → core `windows`」的投影带进门——`savedRunPacket` 门把 `stepsPerTenSec`/`speedPerTenSec` 原样塞进 reportInput，而 `ReportInput` 只认 `windows` 键（serde 静默丢未知键），windows 恒空；Rust `StoredRun` 的 `speeds_per_ten_sec` 键名还与 Kotlin 存档的 `speedPerTenSec`（无 s）对不上，speed 列根本进不来。后果链（12-09 坏记录实测，uuid e26ff27d…）：信封 `speed_json`/`step_freq_json` 两列 2 字节（`[]`）→ 详情页无配速/步频曲线；`calorie=0`；每分段 avg_step=0 且 step_bottom 改写被 `any(avg_step>0)` 前置条件跳过 → 全段 `STATE_STEP_SLOW` → 100% 不合格 → 包体签 `useMobilityTools=1`/`status=1` → **服务端原样存下列表回显 `status=1`，ywa 列表（`official_review_invalid`）判无效——云端判定，无需月巡出手**。汇总字段（avgStepFreq=stepsNum×60/totalTime、每公里表）不依赖两列，所以只有曲线、千卡与有效性坏掉。修复：`savedrun.rs` 的 `saved_run_input` 用 `series::windows_of_pairs`（c3d8f3b 时已移植但无人调用）把两列折成 windows，两列自相矛盾整包报错；字段名对齐 `speed_per_ten_sec`。**同构闸**：`yaw-world-core/protocol/tests/packet_shape.rs` + `fixtures/obs_row_shapes.json`（官方 2026-10-14 合格记录读回、去值留形）——产出的包体每个官方列的行键序与值类型必须与官方记录同构，window/键名断链当场炸出。官方对象没有 `laps_json` 列（无完整公里的 9 键形状）而 core 恒写收尾行，laps 列的键集差异是版本偏斜不拦截（`freedomShowFence` 同理）。

## 上传签名（与取点 sign 不同的一套）

键集合 = `UploadSignEntity` 31 字段（address avgPower avgStepFreq calorie complete errorCode faceCheck geeToken getPrize goalId policy selDistance selRunTime selectedUnid speed sportType startTime status stopTime themeId totalAscent totalDis totalSteps totalTime uid unCompleteReason unauthorized useMobilityTools uuid validDis validTime；sportType==3 时额外 roomId——但 ViewModel 上传链路恒传 `false`，roomId 不进签名）。**sportType 取值表**：1 计分 / 3 约定终点·房间跑（roomId 进签名）/ 4 自由跑 / 5 室内（走 v68）/ 6 自由跑变体（likely）；2 未出现。`themeId` 缺省 −1。

**字段单位与公式**（四处 speed 单位各不同）：正文 `speed` = min/km × 1000（秒/1000m）；行内 `speed` = min/km、`avgSpeed` = m/s；`segment_json` 的 `avgSpeed` 也是 min/km 浮点（公式 `(1000×段秒)÷(ceil2(段米)×60)`，`segments.rs`，2026-11-30 读回样本 6.99=6'59"/km 实证；detail 顶层 `speed` 同单位）。官方 `setSpeed` 实参 = `totalTime / round2(km) * 50 / 3`；`avgPower = (weight×1.1×60/pace)/3.6`；`avgStepFreq = round(stepsNum×60.0/totalTime)`（不是 10 秒行步频的平均，分母暂停不推进）；`totalAscent` = 输入含被拒点的三数中位数包络 → `(int) max(max−min, 0)`，NaN→0.0 参与；`unauthorized` 官方公式 = `(三权限全授予 && 后台定位 ? 1 : 0) ^ 1`（「缺权限」标记）。行内 `fivePointJson.position` 是 0 基。`faceCheck` 无人脸配置恒 0（线上 19 份 `runFaceCheckConfigDTO` 全 null）。

**`calorie`（千卡）官方口径**：逐 10 秒段累加——每满 10 秒用**当时**累计时间/距离算一次 MET（表 `33/p+4.1` 三段式，`Math.rint(x*10)/10` 五成双）再乘体重（user/info `weight/sex`，兜底 67/54 kg）加总；落库取 `MAX(total_kcal)`。core 移植在 `yaw-world-core/protocol/src/data/calorie.rs`（`calories_by_ten_second_segments`）；尾段（不足 10 秒）是否计入未定（`TAIL_SEGMENT_INCLUDED=false` 待官方样本定论）。

**`complete` 三元组与 reason 码表**：`complete=(mStatus==1)`；`unCompleteReason` 映射（RunRandomPImpl）：2/4→2、5→3、6→1、9→9、10→10（RunEndPImpl 另一份）。

算法：丢 null 值与 `signature` 键 → `compareToIgnoreCase` 排序拼 `k=v&` → 末尾贴 salt5 → MD5 小写 hex。`originalSign`（**无盐**，排序串本身）与 `signature`（带盐）并存。签名与键序无关。
