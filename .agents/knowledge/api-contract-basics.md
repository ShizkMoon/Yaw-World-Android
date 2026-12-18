---
name: api-contract-basics
description: 官方协议公共层：四域基址（run/discovery/partner/datapoint）、BasicBean 信封、错误码、23 个公共头与 Authorization/headerSign、tokenSign/headerSign 算法、body 加密规则、uuid 角色、路由探测判据
updated: 2026-12-01
---

# 官方协议公共层

> 89 条端点的全景表（分级/域/路径）、请求体字段表、响应字段类型与单位、签名算法在 [[api-endpoint-contracts]] 与本篇——原机器可读骨架 JSON 已删除，端点清单的单一来源是知识库。

## 基址与代次

| 域 | 基址 | 用途 |
| --- | --- | --- |
| `run` | `https://run.gxapp.iydsj.com` | 登录、用户、跑步、班级、轨迹上传——95% 的端点 |
| `discovery` | `https://discovery.gxapp.iydsj.com` | 社区、消息、首页扩展 |
| `partner` | `https://partner.iydsj.com` | 人脸核验等合作方 |
| `datapoint` | `https://datapoint.gxapp.iydsj.com` | 埋点数据面：`v76/startup/pv`、`v76/datacollection/pv`、`v70260/datacollection/ad/pv`、`v620/datacollection/geetest/deviceVerify` 的生产基址（旁证：外部参照 2026-10 抓包；`NORMAL_URL` 明文豁免按 path 匹配不分域，core 的测试示例写 run 域也能过匹配，但官方实况走 datapoint） |

另有散点：`control.gxapp.iydsj.com/getMessage`（控制信令轮询，旁证）。路径里的 `vNNNNN` 是**服务端接口代次**（越新越大），不是客户端版本：同一资源多代路径并存（`get_one_record` v70320 Java / v70260 Dart；`homePageBaseUserInfo` v76 Java / v70300 Dart），服务端两代都注册着。多版本共存时按 Java 侧优先实测的那条用。

## 响应信封（BasicBean）

`{"error": 10000, "message": "成功", "data": …}`。别名：错误码 `status/code/resultCode`、信息 `msg/desc`。**成功码 10000 不是 0**。列表型端点的 `data` 是裸数组不包 `{list:[…]}`。受保护路径的响应体是密文，先解密失败才回退原文。

## 错误码

| 码 | 含义 |
| --- | --- |
| `10000` | 成功 |
| `10003` | 登录缺验证状态（uuid 无验证记录） |
| `11307` | 登录参数不符（旧包缺 uuid 即此码） |
| `18001/18002/18003/18010/18011` | 账号密码错 / 不存在 / 是学号需手机号 / 被封 / 异常 |
| `10504` | 登录失败需特别提示 |
| `10304` | 跑步记录重复上传（视为成功） |
| `10121` | 此账号已在其他设备登录（单设备保护，冷却约 1 小时） |
| `10137` | 请求不合法（取点接口 = sign 错） |
| `10603` | 取点限流（5 分钟第 4 次） |
| `10601` | 房间赛点位接口业务拒绝 |
| `-10000` | **服务端通用兜底**（不是上传专用码；APK 内该码只属支付/开屏，`save/record` 上的「成绩上传失败，服务器开小差，成绩已保存至本地，请稍后继续上传」是官方客户端自己的 catch-all 文案）。可重试 |
| `-99999` | 客户端伪造的 JSON 解析失败，非服务端下发 |

HTTP 层映射（官方口径）：401 清登录态；**400 同时表示「超时」与「连不上」**，必须看 message 区分；404 = 接口地址错误。

## 23 个公共头（外加 Authorization 与 headerSign）

公共头共 23 个，即 core 的 `HEADER_COUNT`（`yaw-world-core/protocol/src/headers.rs`）：Accept / Content-Type / appVersion / osType(“0”) / DeviceId / osVersion / deviceName / IMEI / logicPixel / physicPixel / androidId / blMac / wifiMac / cpuModel / isRoot / appUpdateTime / appInstallTime / nonce(每请求新 UUID) / timeStamp / CustomDeviceId / uid / token / tokenSign。另有两项出现在实际请求里但不属于公共头：`Authorization`(仅登录重载) 与 `headerSign`(签名后追加)。

三个反直觉点（照抄否则可能不过）：

1. **IMEI / androidId / blMac / wifiMac 硬编码空串且必须发**——`getHeaderMap` 读了真实值却不用。
2. **CustomDeviceId 发字面量 `""`**（算出来的值写 SP 但不进头）。DeviceId 的推导是 `大写 MD5(OAID)`，取不到则 `MD5(时间戳)`，与 IMEI/AndroidId 无关。**自家客户端的 DeviceId 不同源**：每安装随机 32 hex（`app/src/main/java/gh/shizkmoon/yawworld/data/api/DeviceIdentity.kt`），不从设备标识派生——与官方对拍风控结论时记得这一差异。
3. **timeStamp 与 uid 都是字符串**；timeStamp 参与 tokenSign，末尾无 `.0`。

## tokenSign

`md5小写hex( "timeStamp=<ms>&token=<token>&uid=<uid>" + salt )`——三项按 key 的 `compareToIgnoreCase` 升序排好（凑巧也是字母序）拼 `k=v&`，**salt 直接贴末尾无分隔符**。未登录（token 空或 uid<0）tokenSign 是**空串**，不是空串的 md5。

两套 salt：

| salt | 值 | 用在哪 |
| --- | --- | --- |
| native（主） | `2slhe02lsfiwowlcixisla_sls-_slaor`（33 字符，`getSecretKey(5)`） | 所有主 REST 请求 |
| lite | `&wh2016_swcampus` | 仅 lite 头路径（`api/v76/datacollection/verify`）与 native 异常 fallback |

测试向量（`uid=12345 token=abc timeStamp=1700000000000`）：native → `e562c357b803321d3641cc02f21bd798`；lite → `aa1f7e621b1990a3ac35be4c812fbb8b`。

`getSecretKey` 完整索引（0–6，编译期常量、随 .so 版本走，换版本必须重跑）：0=UUID 串、1=`756KKPKRT78jhgJ`、2=`SWCampus2019Run_`、3=`2019630bluetooth`、4=228 hex、6=`pKXu#PHLOzx78x#%A55O4dzdhzBCqw7h`。

## headerSign

`headerSign = 易盾白盒 encryptStringToServer( Gson().toJson(HashMap<此刻全部已加的头>) )`，输出信封 `{"d","h","k","p":"101","t":"0"}`。不含它自己、不含网络层后加的 Host/Content-Length。同一明文 `d`/`h` 稳定、`k` 每次不同（key wrap 带随机数）→ **不能做固定值断言**。没有白盒 SDK 就生成不了这个头，纯 curl 不可能过鉴权——这是整个第三方客户端形态的决定性约束（我们的解法见 [[netease-licence]] 与 core 的移植）。

**两条签名链不可互换**：Retrofit（Java）用 HashMap 桶序；Flutter hybrid 用 LinkedHashMap 插入序、且先把 Content-Length 塞进签名再从请求里删掉。

## body 加密与 @ApiCrypto

默认**全部业务端点 body 加密**（易盾白盒，通道 0）。明文豁免只有两类：`NORMAL_URL` 名单（19 条埋点/三方/人脸/渠道端点）与 16 处显式 `@ApiCrypto(decryptResponse=false, encryptBody=false)`（多为 `@Url` 外链）。**注意 NORMAL_URL 的兜底判定逻辑是坏死的**（循环置位后无条件 `z=false`，恒返回 false）——运行时按「全都加密」处理；但名单经 `NativeNetworkPlainBodyPaths` 喂给 Flutter bootstrap 仍生效（Flutter 侧明文白名单两条：`/api/v4/upload/image/2`、`/api/v70300/dynamic/exposure`）。

**密文不可做固定断言**：body 密文长度有运行间波动（同一明文复测见过 588/608 等，见 [[native-so-boundaries]]）；变体对拍只看明文长度与信封键结构。**明文 body 打过去的服务端行为**：HTTP 200 + 空 body（无法解密/解析属失败而非成功，与「缺签名空 200」是两个触发条件，[[netease-licence]]）。

## uuid 的角色

`uuid` 是登录流程的状态键：一次登录尝试生成一个 v4 uuid，**checkGeeUse → geevalidate → login 三次请求复用同一个值**；失败/取消后丢弃重来。取点与上传 body 里的 uuid 是另一层语义（跑步会话 id / 记录 id=OBS 对象名）。头里的 `nonce` 也是 36 字符 UUID 但**每请求新生成**，与登录 uuid 无关。

## 路由探测判据（curl 只能做这个）

- `401`（或 500）+ 响应体回显 path（`ClientParameterException`）= **路由存在**（鉴权先于参数校验；空 body 也回 401）。
- `404` + `"No message available"` = **路由不存在**（与伪造路径逐字节同构）。

## 401 排查：已排除的本地因素

对照实验（同端点同刻只改一项，服务端 401 完全一致）已排除：headerSign 缺失、tokenSign salt 选错/不带、DeviceId/CustomDeviceId 不匹配、uid 与 token 不一致、Base URL 写错。唯一与全部证据一致的解释是**服务端会话失效**——恢复方式是重新登录拿新会话，不是继续调签名。这些是负面证据，不要读成「该字段不需要」。
