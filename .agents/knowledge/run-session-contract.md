---
name: run-session-contract
description: 跑步会话契约：policy 链、取点七字段与离线 sign、isValidPoint 权重表、上传顺序与 gmttime 语义、签名键集合
updated: 2026-11-26
---

# 跑步会话契约（起跑 → 取点 → 判定 → 结束 → 上传）

## policy：唯一来源 `POST api/v70103/runModePolicy`

body `{runMode, ruleUpdateTime, geoFenceUpdateTime, selectUnid, operateType}`（无坐标）→ `RandomConfigBean.policy`：0 随机 / 1 顺序 / 2 定点。**客户端没有本地常量、没有 fallback**；`home/page` 与 `zonelist` 都不含跑法字段，不能替代。失败 → 开始按钮置灰 + 原样弹 `message`。

本账号实测（2026-10-30）：`runMode 0–9` 全扫只回 `policy ∈ {0,1}`、`runAreaModels` 恒 null——**服务端当前不下发 policy=2**，且定点跑路由（见下）线上 404，两条路都堵死。限「当前/本账号/本服务端」口径。

`type` 路由（取点分派）：type 2（随机/顺序）→ `distance/{d}`；type 3（定点）→ `destinationRun/points`（**线上 absent**，`type != 2` 无回退）；type 1 死分支。

## 取点 `POST /api/v560/get/{key}/distance/{distance}`

- `key` 硬编码 `1`；`distance` = `RunRuleModel.minDistance`（**单位米**，本账号 1500）。**必须来自 runModePolicy 真实响应**——没拿到就发请求会变成 `distance/0`。
- body 七字段（顺序固定）：`longitude/latitude`（GCJ-02）、`selectedUnid`（int）、`uuid`（每次取点新生成）、`runec`（恒 `""`）、`runAreaId`（`-1` 或 `RunAreaModels.id`，从不写 0）、`sign`。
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

`-1` 无效（不入库不入轨迹）/ `0` 正常 / `3` 出围栏（不计 validDis）/ `7` 跳点（配速 <2.0 min/km，即 >500 m/s）/ `8`/`9` 恢复标记 / `5`/`6` 起终点。这是官方分类，服务端可能重算也可能信任（unconfirmed）——照抄分类，不能反推服务端会放过哪些点。

## 客户端先判的硬门槛

`validDis >= selDistance`（下发，缺省 2000 m）、时长过最小阈值、配速带与步频带（阈值由 runModePolicy 下发，配速单位**秒/1000 m**）、终点 ≤25 m、`stopTime` 距今 ≤3 天。定点跑无逐点打卡（`getFivePoint` 空方法体）；25 m 终点判定代码在但调用链断（`isAroundEnd` 零调用方）。

## 上传链

`gmttime` → `POST api/obs/temporary/url` 取票据 → `PUT` 信封到华为云 OBS（不跟随重定向）→ `save/record`。

**gmttime 语义反直觉**：本地与服务端偏差 **≤5 min 阻塞**（提示改设备时间——说明时间被改过）；偏差 >5 min 通过；请求失败 / 拿不到 → **照样上传**。

- `save/record` 的 body 就是生成时写下的那一份字节：两个签名覆盖字段值，**重建即破签**。
- `10304` 重复 = 已上传，视为成功。
- `验证签名失败` → 重算 signature 后 `POST api/runnings/upload/originalSign` 传 `{uuid, originalSign}` 兜底一次。命名陷阱：这里传的 `originalSign` 是**带盐**的 signature 值。
- `allLocJson` 在正文里**恒为空是原版设计**——轨迹的唯一载体是 OBS 对象（LocJsonEntity → gzip → Base64(NO_WRAP) → `PUT <type>/<startTime>/<uuid>.json` text/plain）。

## 上传签名（与取点 sign 不同的一套）

键集合 = `UploadSignEntity` 31 字段（address avgPower avgStepFreq calorie complete errorCode faceCheck geeToken getPrize goalId policy selDistance selRunTime selectedUnid speed sportType startTime status stopTime themeId totalAscent totalDis totalSteps totalTime uid unCompleteReason unauthorized useMobilityTools uuid validDis validTime；sportType==3 时额外 roomId——但 ViewModel 上传链路恒传 `false`，roomId 不进签名）。

算法：丢 null 值与 `signature` 键 → `compareToIgnoreCase` 排序拼 `k=v&` → 末尾贴 salt5 → MD5 小写 hex。`originalSign`（**无盐**，排序串本身）与 `signature`（带盐）并存。
