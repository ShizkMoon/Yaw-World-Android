---
name: client-data-mappings
description: 客户端页面↔端点↔实体映射契约：EntityCodec 统一解码、Profile/Teacher/RunHistory 字段映射与回退链
updated: 2026-12-08
---

# 客户端数据映射契约

> 端点字段表（服务端真值）在 [[api-endpoint-contracts]]；本篇写**客户端怎么消费这些字段**。

## 统一解码

实体镜像在 `data/model/entity/Entities.kt`（从 dex 反编译逐字段抄来，只保留字段契约不保留方法体）。`data/api/ApiEnvelope.kt` 的 `EntityCodec` 统一解码：`decodeObject` / `decodeArray` / `requireNested`——data 缺失、不是对象/数组、字段类型不符都抛 `ApiException`，**不返回空对象**。纪律见 [[parser-discipline]]。

## 个人信息映射

| UI | 主来源（UserInfo） | 回退（BaseUserInfoEntity） | 最后回退 |
| --- | --- | --- | --- |
| 昵称 | `nickname` → `nick` → `name` | `name` | 登录时账号名 |
| 学校/校区 | `campusName` | `campusName` | 登录时学校 |
| 院系 | `depart` | `departmentName` | null（不显示） |
| 学号 | `username` | —（该实体无学号） | 登录时学号 |
| 入学年 | `enrollmentYear`（int，0=未设置） | 同左 | null |
| 学期跑量/有效跑量 | `SingleSemesterRunInfo.semesterDis/semesterValidDis`（米 ÷ 1000） | — | 无 |
| 学期名 | `sname` → `SemesterInfoModelV2.sname` | — | 无 |
| 目标 | `home/page` 的 `semesterGoal`（米 ÷ 1000） | — | 无 → 不显示进度条 |

行为约定：`v70390/user/info` 失败才回退 `v76`；两者都败显示登录时身份，**不伪造字段**。学期接口失败不显示任何里程数字；全空对象视为契约变化报错，不当 0 公里。目标接口尽力而为，失败只丢目标。

## 老师映射（`TeacherMapping`）

| `Teacher` 字段 | 来源 |
| --- | --- |
| `id` | `"api-" + mid` |
| `name` | `teacherName`（空行整行丢弃） |
| `staffNo` | `campusId`（教职工号，官方选老师页姓名下方的数字；见 [[api-endpoint-contracts]]） |
| `teacherMid` | `mid`（==0 丢弃） |
| `classId` | 优先 `myClass==true` 的 `cid`，否则第一个 class 的 `cid`；无 class → null 阻止提交 |
| `className` | 同上那个 class 的 `className`，其次任一，最后「未提供课程」 |
| `tags` | 该老师名下所有 className（去重） |
| `isBound` | `myTeacher`（绑定态唯一可靠来源，[[run-gate-and-abandon]]） |

不编造的：实体没有职称/评分字段，UI 不显示编造的分数；绑定只有选老师 + 选课，没有院系这一项。`campusId` 不是校区 id，实际装的是教职工号，只当号码展示。`teacherResModels` 缺失抛错，不返回空列表冒充「没有老师」。`choose/class` body `{cid, mid}`：缺任一键**不提交**直接报错。

## 跑步记录映射（`RunHistoryMapping`）

| 卡片字段 | 来源 | 单位处理 |
| --- | --- | --- |
| 记录 id | `uuid`，空则 `"remote-" + rrid` | — |
| rrid | `rrid`（>0 才保留） | 详情请求的关键参数，uuid 存在时也必须一起带，缺了服务端报参数错误 |
| 开始时间 | `startTime` | epoch 秒（>1e11 视为毫秒） |
| 距离 | `totalDis` | 米 |
| 时长 | `totalTime` | 秒 → 统一转毫秒（>100 000 视为已是毫秒） |

详情额外：`validDis`（米）、`calorie`（千卡）、`totalSteps`、`avgStepFreq`、`speed`（**分/公里的浮点**，2026-11-30 实机验收确认，×60 归一成秒/公里给格式化层；OBS `laps_json` 的 `avgPace` 同单位）、`statusInfo`、`canAppeal==1`。行为约定：`data` 必须是数组（对象包一层的旧容错已删）；空数组=真的没有；有记录但全缺 `startTime` 报错并给条数。`RunRecord` 只服务历史列表/详情的展示行，不再承担本机缓存格式。`coachName`/`routeName` 在服务端实体里不存在，恒空串不猜 key。

## 跑圈四步链

Live 模式的可跑链是四步、串行、任一步失败即失败（`RemoteCheckpointRepository.load`）：`runModePolicy`（body 五字段 `{runMode, ruleUpdateTime, geoFenceUpdateTime, selectUnid, operateType}`）→ policy=2 就停止并显示服务端 message（防御分支，线上当前只下发 0/1）→ `getGeoFenceForRun` → `distance/{d}`。**`minDistance` 拿不到不发请求**（本地 mDistance 初值 0，先发会变成 `distance/0`）。链路细节见 [[client-architecture]] 与 [[run-session-contract]]。
