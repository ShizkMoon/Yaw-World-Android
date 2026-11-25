# 服务端 API 实现者手册（登录 / 用户 / 老师 / 跑步 / 轨迹）

> 面向对象：照着这份文档写客户端的人。目标范围：个人信息、老师与班级、定点跑（五分点）、跑步记录。目标安装包：`com.zjwh.android_wh_physicalfitness` 7.3.93（versionCode 407）。

**2026-10-30 起，响应侧不再全是推断。** 真实本人账号冷启动自动登录成功， `EndpointProbe` 用生产拦截器栈（易盾 `headerSign` + `CryptoBody` 白盒加解密）跑了 16 个 case，拿到 **10 条端点的真实成功响应**（HTTP 200 + `error=10000`）。字段名、类型、单位现在有服务端真值，并且与反编译实体的差集已经逐条列在 `analysis/findings/2026-10-30-live-probe.md`。

仍未解决的只剩三块：**跨域**（`message/allUnreadNum` 在 discovery 域，探针只能打 run 域）、**跑步会话**（`v560/get/{key}/distance/{distance}` 需要 `runAreaId`/`runec`/`sign`）、**写操作**（4 条按规则一条都没发）。

## 0. 证据等级与统计

本手册每条端点都标一个等级。六个等级的定义（与 `docs/16` §0.2 的判定方法一致）：

| 等级 | 含义 | 判定依据 |
| --- | --- | --- |
| `confirmed` | **见过真实成功请求/响应**，字段与单位都核对过 | HTTP 200 + `error=10000` + 实际 JSON |
| `business-error` | **路由和鉴权都通**，但业务层拒绝 | HTTP 200 + 业务码非 10000（如 `10137 请求不合法`），`data:null` |
| `routed` | **路由存在**，但鉴权/参数过不去 | 服务端返回 401（`ClientParameterException` + path 回显）或 500「版本号格式错误」且 path 回显 |
| `absent` | **路由不存在** | 404 `{"status":404,"message":"No message available"}`，与随机伪造路径逐字节同构 |
| `static` | **只有反编译证据**，连路由是否注册都没验过 | 只有 dex 里的 Retrofit 注解 + 调用点，或 Dart AOT 里的路径字符串 |
| `unconfirmed` | **未测**：未鉴权成功——从未探测过路由，或因写操作/跨域刻意跳过 | 无成功样本，不能据此上生产 |

统计分两层，两个口径都写死在这里，`analysis/api/endpoint-catalog.json` 的 `confidence_axis` 字段是同一套定义的机器可读版本。

**(a) catalog 89 条**（catalog 自己的 `confidence` 字段，一条端点一条记录）：

| 等级 | 条数 | 说明 |
| --- | --- | --- |
| `confirmed` | **10** | 每一条都有 `evidence.live_probe`（实测 200/10000） |
| `static` | **72** | 反编译/AOT 证据：69 条 Dart AOT（`static_basis = "dart_aot"`）+ 3 条 Java dex（`"dex"`），均未探测路由 |
| `routed` | **3** | 上一轮 401 实测过、本轮刻意未测的 3 条写操作 |
| `unconfirmed` | **0** | 带鉴权复测后已无「从未成功」的条目（`{roomId}/get/five/points` 升为 `business-error`） |
| `absent` | **2** | `v560/running/campusZoneList`、`v560/get/destinationRun/points`（§4.2，带鉴权复现 404 + 8 变体扫描定论） |
| `business-error` | **2** | `v560/get/{key}/distance/{distance}`（§3.4.7）、`v560/{roomId}/get/five/points`（§4.3） |
| 合计 | 89 | |

**(b) 本文覆盖的全部端点，去重后 114 条路径**（catalog 89 条 ∪ Java 侧独有 25 条；25 条为静态统计算术差，未逐条列名）：

| 等级 | 条数（2026-10-30 实测后） | 旧值 | 如何算出来 |
| --- | --- | --- | --- |
| `confirmed` | **10** | 0 | 实测 200/10000 的 10 条（清单见下） |
| `business-error` | **2** | — | §3.4.7、§4.3（`{roomId}/get/five/points`：路由与鉴权都通，业务码 10601 / -10000） |
| `routed` | **3** | 14 | 探测过路由、明确未测的 3 条（`campusid`、`choose/class`、`cancel/class`） |
| `absent` | **2** | 2 | §4.1、§4.2（`destinationRun/points` 带鉴权复现 404 + 8 变体扫描定论） |
| `unconfirmed` | **0** | — | 已无「从未鉴权成功」的条目 |
| `static` | **97** | 98 | 114 − 10 − 2 − 3 − 2 − 0 |
| 合计 | 114 | 114 | catalog **89** + Java 侧独有 **25** = 114 |

> 口径说明：两层是**不同粒度**但**同一套等级**。catalog 逐条记录 89 个端点；本文正文有 **43** 个 `####` 分节，其余端点按 catalog `doc_section` 现场统计为：§3.7 的表 **65** 条、 §3.x 的 `####` 正文小节 **21** 条（20 个分节）、§4 的 3 条（`campusZoneList`/`destinationRun`/`five/points`）， 65 + 21 + 3 = **89**。对同一端点，两边的等级**逐条一致**（2026-10-30 已对齐，见 `analysis/findings/2026-10-30-catalog-confidence-axis.md` §5）。两边条数不同只是因为 (b) 多算了 Java 侧独有的 25 条路径。注：上面这套分布是现场统计、未逐条列名；`(b)` 的「Java 侧独有 25 条」同样是静态统计、未逐条列名，因此 114 这个合计数**不能自证**。

> `confirmed` 的 10 条：`v76/homePageBaseUserInfo`、`v70390/user/info`、`v69/student/get/class`、 `v70230/runnings/records`、`v70320/runnings/get_one_record`、`v55/recordssummary/semester`、 `v41/running/getPersonalSemesterInfo`、`v61101/campus/zonelist`、`v1/getGeoFenceForRun`、 `v77/home/page`。证据：`analysis/findings/2026-10-30-live-probe.md`（对应小节号写在每条端点下）、原文 `analysis/api/probe-out/**/*.http.txt`、机器可读 `analysis/api/live-probe-results.json`。  `business-error` 的 2 条：`v560/get/{key}/distance/{distance}`（§3.4.7，200 + 10137；带真 `sign` 后同一路由已返回 200/10000，见 `analysis/findings/2026-10-30-run-points-probe-authed.md` §B.2）、 `v560/{roomId}/get/five/points`（§4.3，200 + 10601 / -10000，路由与鉴权都通）。  `routed` 剩 3 条（全部**没测**，原因见括号）：`v55/university/campusid`（写操作）、 `v67/student/choose/class`（写操作）、`v43/student/cancel/class`（写操作）。三者的共同证据是 401 + path 回显（`analysis/findings/2026-10-30-endpoint-probe.md` §3）。  `absent` 的 2 条：`v560/running/campusZoneList`（§4.1，404，与伪造路径逐字节同构）、 `v560/get/destinationRun/points`（§4.2，8 个路径变体全 404，同轮对照路由 401、伪造路径 404 同形；带真 token + 真 `sign` 复现同一 404；依据 `analysis/findings/2026-10-30-run-points-probe.md` §4 与 `…-run-points-probe-authed.md` §B.2/§C.2）。  `unconfirmed` 已无条目：`v560/{roomId}/get/five/points` 在真实会话下已打过（§4.3），升 `business-error`，但它仍是 App 内死代码，**不能**当可用端点。  另有 `v70300/message/allUnreadNum` 保持 `static`（catalog 同）：生产路径在 **discovery** 域， `EndpointProbe` 打不到；run 域上同路径的 200/10000 **不算确认**，但 discovery 侧路由也从未探测过。

**catalog 与本文共用同一条证据轴（2026-10-30 统一）。** 此前 `endpoint-catalog.json` 里的 `confirmed` 是**另一条轴**——指「路径字符串在 Dart AOT 里确认存在」，于是出现 79 条 `confirmed`，与本文的 10 条直接打架。修法是把 catalog 全部改回服务端轴：

- `confidence == "confirmed"` 的条目必须带 `evidence.live_probe`，现有 **10 条**全部满足；
- 原先 69 条「AOT 里存在」的老条目降为 `"static"`，并新增 `evidence.static_basis` （全部是 `"dart_aot"`：`asm` 指向 `sportworld_flutter/api/**` 的 Dart 源映射）；
- 上一轮 401 路由矩阵证明过路由存在的条目降为 `"routed"`（catalog 里没有这样的条目：上一轮探测的 4 条本来就不是 `confirmed`）；
- `path` / `method` / `params` / `response_model` 一条都没动，总条数仍是 89。

完整说明见 `analysis/findings/2026-10-30-catalog-confidence-axis.md`。

---

## 1. 总览

### 1.1 主机与基址

| 域 | 基址 | 用途 | 证据 |
| --- | --- | --- | --- |
| `run` | `https://run.gxapp.iydsj.com` | 登录、用户、跑步、班级、轨迹上传。**本文 95% 的端点在这里** | `net/CommonServerManager.java:63` |
| `discovery` | `https://discovery.gxapp.iydsj.com` | 社区动态、消息、首页扩展信息 | `net/CommonServerManager.java:75` |
| `partner` | `https://partner.iydsj.com` | 人脸核验等合作方接口 | `net/CommonServerManager.java:92` |
| `system` | （见 `CommonServerManager`） | 渠道加密/一键登录 | `net/CommonServerManager.java:104` |

Retrofit 里的路径**大多没有前导 `/`**，所以最终 URL = 基址 + `/` + `api/...`。少数几个写了前导 `/`（`api/v560/get/{key}/distance/{distance}`、`api/v70210/currentPhysical`、 `api/v70100/run/calendar/remain`、`api/lujijin/v61200/encryptData`），解析成 host 根路径，**结果相同**。

`getSystemMessage` / `getDetect` / `getSplashPv` / `pvData*` / `getKeepKnowVerify` / `getPidAndTid` / `getYqbSportResource` / `getYqbUserResource` 用的是 `@Url` 全量 URL，不走基址拼接。

### 1.2 路径里的 `vNNNNN` 是什么

同一个资源在树里同时存在多个版本号，而且**互相不一致**：

| 资源 | 一处 | 另一处 |
| --- | --- | --- |
| 跑步记录详情 | `api/v70320/runnings/get_one_record`（Java，`CommonServer.java:477`） | `api/v70260/runnings/get_one_record`（Dart，catalog `running.get_one_record`） |
| 个人主页基础信息 | `api/v76/user/homePageBaseUserInfo`（Java，`CommonServer.java:449`） | `api/v70300/user/homePageBaseUserInfo`（Dart，catalog `user.home_page_base_info`） |
| 个人主页扩展信息 | `api/v70370/user/homePageExtendedInfo`（Java，`DiscoveryServer.java:286`） | `api/v70380/user/homePageExtendedInfo`（Dart，catalog `user.home_page_extended_info`） |

**推断**：`vNNNNN` 是**服务端接口代次**（越新越大，`v70390` > `v70260` > `v76`），不是客户端版本。依据：① 若它是客户端版本，同一客户端不可能同时请求 `v76` 和 `v70300`；② 同一路径在 Java 与 Dart 两侧版本号不同，说明这是「哪一代客户端写的代码用哪一代接口」，服务端两代都还在。

**实现建议**：两侧都保留、按 Java 侧优先试。服务端对同一资源的多代路径通常都注册着，但**没有任何一条被验证过**哪一代才是当前返回格式。

端点之间还有 catalog 表达不了的语义关系（同一资源的 `same_resource`、失败回退 `fallback`、替代 `replaces`、前置 `prerequisite`），共 7 条边，逐条带反编译调用点，机器可读版在 `analysis/api/endpoint-relations.json`；上表的两组多版本路径就是其中的 `same_resource` 边。

### 1.3 响应信封

所有端点返回形状统一（`httpmanager/entity/BasicBean.java:13-20`）：

```json
{ "error": 10000, "message": "成功", "data": … }
```

字段别名（Gson `@SerializedName(alternate=…)`，同一文件）：

| 逻辑字段 | 首选键 | 容错别名 |
| --- | --- | --- |
| 错误码 | `error` | `status`、`code`、`resultCode` |
| 错误信息 | `message` | `msg`、`desc` |
| 载荷 | `data` | — |

**成功码是 `10000`**，不是 `0`（`httpmanager/net/RequestManager$sendRequest$1$job$1.java:70-87`）。客户端 `client/app/src/main/java/com/campusrun/client/data/api/ApiEnvelope.kt` 里 `successCodes = setOf(0, 10000)` 仍是这条额外容忍（答案现在由 core 的 `apiCall` 交给 `ApiEnvelopes.read(ApiReply)`，非 2xx 在进 `BasicBean` 之前就变 `ApiException`），服务端只发 10000。

`data` 的类型对每条端点不同，见 §3 各条。列表型端点的 `data` 是**裸数组**，不包 `{list:[…]}`—— 依据是 Retrofit 声明直接是 `BasicBean<List<XxxBean>>`（`CommonServer.java:577`、`:269`、`:457`）。

**响应体在受保护路径上是密文**：`CommonEncryptionInterceptor` 拿到 body 后先 `decryptStringFromServer`，抛异常才回退原文（`net/CommonEncryptionInterceptor.java:256-268`： `try { decrypt } catch { 原文 }`，且解密结果为空串时也用原文）。见 §2.5。

### 1.4 错误码表

业务错误码（`error` 字段）：

| 码 | 含义 | 客户端行为 | 证据 |
| --- | --- | --- | --- |
| `10000` | 成功 | — | `httpmanager/net/RequestManager$sendRequest$1$job$1.java:70` |
| `10006` | 需要重新登录？ | 作者按「成功」处理并 `postValue(true)`（触发重登标志） | 同上 `:74-78` |
| `11019` | 非致命 | **不**当错误，继续走成功分支 | 同上 `:80-86` |
| `-99999` | JSON 解析失败（**客户端伪造**，非服务端下发） | 报「json解析失败」 | 同上 `:88` 附近，`JsonSyntaxException` 分支 |
| `10003` | 登录缺验证状态（有 `uuid` 但服务端没这个 uuid 的验证记录） | 登录失败 | `analysis/findings/2026-10-29-login-probe.md`；`docs/14` §1 表 |
| `11307` | 验证码/风控校验失败 | 登录失败 | 同上 |
| `18001` | 账号或密码错误 | 提示 | `mvi/login/LoginViewModel.java:51-58` |
| `18002` | 账号不存在 | 提示 | 同上 |
| `18003` | 账号为学号，需用手机号登录 | 提示「当前账号为学号，请用手机号码登录」 | 同上 `:185-246` |
| `18010` | 账号异常/被封 | 提示 | 同上 |
| `18011` | 账号异常 | 提示 | 同上 |
| `10504` | 登录失败需特别提示 | `loginFailed(..., true)` | 同上 |
| `10304` | **跑步记录重复上传**（不是登录码） | 走 `onDuplicate` 回调 | `mvi/sport/helper/RunUploadHelper.java:140`；`BaseRunPImpl.java:367,417`；`BaseDueRunPImpl.java:344,393`；`RunHistoryDetailPImpl.java:509` |

> ⚠️ `18001/18002/18003/18010/18011/10504` 这几个码只在 `LoginViewModel` 里被 `switch` 到，具体的**文案映射**是从分支里的字符串常量和 Toast 调用读出来的；服务端在什么精确条件下返回哪个，没有实测样本。属于「码存在、语义方向确定、触发条件未验证」。

HTTP 层错误（非 2xx，`o00OoOO/OooOOOO.java:46-57`）：

| HTTP | 客户端处理 | 证据 |
| --- | --- | --- |
| `401` | `RequestManager.OooO0O0()`（清登录态）+ `postValue(true)` + `ApiException("",401,"失效异常")` | `:46-52` |
| `402` | `ApiException("",402,"服务器开小差")` | `:53-55` |
| `404` | `ApiException("",404,"接口地址错误")` | `:56-59` |
| 其他非 2xx | `ApiException("",<原码>,"网络连接错误")` | `:60` |
| 2xx 但 POST 且 body 为 null | `-999`「GSON解析错误」 | `:72-74` |
| `SocketTimeoutException` | `400`「网络请求超时」 | `:85` 附近 |
| `ConnectException` / `UnknownHostException` | `400`「请检查您的网络设置」 | `:82-84` |
| `SocketException`（非 `Socket closed`） | `500`「连接异常」 | `:86-91` |
| `IOException`（非 `Canceled`） | `666`「数据解析异常」 | `:93-97` |
| 其他 | `-999`「未知错误」 | `:77` |

> 实现提示：`400` 在这里**同时表示「超时」和「连不上」**，客户端不能只按码区分，必须看 `message`。这是官方实现的口径，照抄即可。

### 1.4b 401 排查：已排除的本地因素（避免下次重复怀疑）

排查 401 时**先读这一节**。2026-10-30 的对照做法是「同一端点、同一时刻、只改一项」，服务端返回**完全一致**的 401；逐项排除六类本地因素后，唯一与全部证据一致的解释是**服务端会话失效**（原始证据见 `docs/16-endpoint-coverage.md` §8 L705-719，原始日志见 `analysis/findings/2026-10-30-endpoint-probe.md` §2.3）。

| 因素 | 是否成立 | 排除依据 |
| --- | --- | --- |
| `headerSign` 缺失 | 否 | `whiteboxReady=true`，header 里 `headerSign` 长 1548 字符 |
| `tokenSign` salt 选错 | 否 | native 与 fallback 都 401 |
| `tokenSign` 完全不带 | 否 | 置空仍 401 |
| `DeviceId` / `CustomDeviceId` 与 token 不匹配 | 否 | 换自定义 DeviceId 仍 401；且这两个字段在主路径里本来就是空串 |
| header `uid` 与 token 不一致 | 否 | `uid=-1` 仍 401 |
| Base URL 写错 | 否 | 401 响应里的 `path` 与请求一致（请求确实进了鉴权过滤器） |
| **服务端会话失效** | **是** | **唯一与全部证据一致的解释** |

> 这些是**负面证据**：只证明「换了这些本地项都没用」，不要把某一行读成「该字段不需要」。真实恢复方式是重新登录拿新会话，而不是继续调签名/设备号。与 §2.3 `headerSign` 的根因分析配合看：白盒签名本身不可 curl 复现，但本轮 401 不是它造成的。

### 1.5 一次请求的完整生命周期

拦截器链顺序（`docs/20` §3.1 有完整装配）：

```text
timeout → error-map → headers(OooO0OO) → CommonEncryptionInterceptor
```

`CommonEncryptionInterceptor.intercept`（`net/CommonEncryptionInterceptor.java:404-431`）实际做的事：

1. 用 `OooO00o.OooO0o0.OooO00o(request)` 取本请求的加密策略（读 `@ApiCrypto` 注解，没有则按 `NORMAL_URL` 兜底）。
2. 把**当前**全部 header 收进 `HashMap`，`new Gson().toJson(map)` 得 `json`。
3. `headerSign = encryptStringToServer(json)`（或明文，见 §2.3），`addHeader("headerSign", …)`。
4. 按 `encryptBody` 决定是否 `encryptStringToServer(body)`；只对 `Content-Type: application/json*` 的 body 生效（`:294-300`）。
5. `chain.proceed`。
6. 若 `decryptResponse` 为真，解密响应体；失败回退原文。

**关键**：`headerSign` 覆盖的是「此刻已经加上的全部头」，即 §2.1 的 23 个 + `Authorization`（登录时）。

---

## 2. 公共请求头与签名

### 2.1 头字段总表

权威实现：`core/HttpUtil.java:66-126`（`getHeaderMap`，全量头）+ `net/OooO0OO.java:131-133` （拦截器入口补三个固定头）+ `net/CommonEncryptionInterceptor.java:418`（补 `headerSign`）。

| # | 头 | 必填 | 值 / 计算方式 | 证据 |
| --- | --- | --- | --- | --- |
| 1 | `Accept` | 是 | 常量 `application/json` | `OooO0OO.java:131` |
| 2 | `Content-Type` | 是 | 常量 `application/json` | `:132` |
| 3 | `appVersion` | 是 | `CacheDataUtils.versionName`，当前包是 `7.3.93` | `:133` |
| 4 | `DeviceId` | 是 | `CacheDataUtils.OooO0o0()`（本地持久化设备 id） | `HttpUtil.java:107` |
| 5 | `osVersion` | 是 | `Build.VERSION.RELEASE` | `:108` |
| 6 | `deviceName` | 是 | 机型 | `:109` |
| 7 | `osType` | 是 | 常量 `"0"`（Android） | `:106` |
| 8 | `IMEI` | 是 | **常量空串** | `:110` |
| 9 | `logicPixel` | 是 | 逻辑分辨率 | `:111` |
| 10 | `physicPixel` | 是 | 物理分辨率 | `:112` |
| 11 | `androidId` | 是 | **常量空串** | `:113` |
| 12 | `blMac` | 是 | **常量空串** | `:114` |
| 13 | `wifiMac` | 是 | **常量空串** | `:115` |
| 14 | `cpuModel` | 是 | 处理器型号 | `:116` |
| 15 | `isRoot` | 是 | `"0"` / `"1"` | `:117` |
| 16 | `appUpdateTime` | 是 | 安装包更新时间 | `:118` |
| 17 | `appInstallTime` | 是 | 首次安装时间 | `:119` |
| 18 | `nonce` | 是 | `Utils.Oooo0o()` = 36 字符 UUID | `:120` |
| 19 | `timeStamp` | 是 | `System.currentTimeMillis()`（**字符串**） | `:121` |
| 20 | `CustomDeviceId` | 是 | **put 的是 `""`**（见下） | `:122` |
| 21 | `uid` | 是 | 登录态 uid，未登录 `-1`（字符串） | `:123` |
| 22 | `token` | 是 | 会话 token，未登录 `""` | `:124` |
| 23 | `tokenSign` | 是 | 见 §2.2；**未登录时是 `""`** | `:125` |
| 24 | `headerSign` | 是 | 见 §2.3 | `CommonEncryptionInterceptor.java:418` |
| 25 | `Authorization` | 仅登录 | `Basic base64(UTF8(user:password))` | `core/HttpUtil.java:170`；`docs/14` §2 |

三个反直觉点，实现时必须照抄否则可能不过：

1. **`IMEI` / `androidId` / `blMac` / `wifiMac` 是硬编码空串，而且必须发。** `getHeaderMap` 读出了真实值却不用（`:79-89` 的读取被 discard）。
2. **`CustomDeviceId` 是 `""`**：`:81-88` 算了（`Utils.OoooOo0(context, ts)`），写进了 SharedPreferences，但 `:122` 往 map 里放的是字面量 `""`。**照抄空串。**
3. **`timeStamp` 是字符串，`uid` 也是字符串**（`String.valueOf`）。`timeStamp` 参与 `tokenSign` 计算，末尾没有 `.0`。

### 2.2 `tokenSign`：两套 salt

算法（`core/o00O00O.java:109-118` → `OooO0O0`）：

```text
1. 取三项：timeStamp、token、uid
2. 按 key 的 compareToIgnoreCase 升序排序 → 拼成 "k=v&k=v&k=v"（末尾不带 &）
3. 直接拼上 salt（不加分隔符）
4. MD5，小写 hex
```

两套 salt，用途不同：

| salt | 值 | 长度 | 用在哪 | 证据 |
| --- | --- | --- | --- | --- |
| **native salt** | `2slhe02lsfiwowlcixisla_sls-_slaor` | 33 | **正常路径**：`SportJniUtils.getSecretKey(5)`，所有 Retrofit 请求 | `docs/15` §2.2 索引表；`lib/arm64-v8a/libswsport.so` vaddr `0x11b8c` |
| **lite salt** | `&wh2016_swcampus` | 16 | **仅** lite 头路径（`api/v76/datacollection/verify`）与 native 抛异常时的 fallback | `net/OooO0OO.java:59`（`R.string.md5_sign_salt`）；`docs/15` §3 |

已知向量（`docs/14` §4.3，可当单测用）：

```text
uid=12345 token=abc timeStamp=1700000000000

native: preSign = "timeStamp=1700000000000&token=abc&uid=12345" + "2slhe02lsfiwowlcixisla_sls-_slaor"
        tokenSign = e562c357b803321d3641cc02f21bd798

lite  : preSign = "timeStamp=1700000000000&token=abc&uid=12345" + "&wh2016_swcampus"
        tokenSign = aa1f7e621b1990a3ac35be4c812fbb8b
```

**未登录时 `tokenSign` 是空串，不是空串的 md5**（`HttpUtil.java:90-91`：`token` 空或 `uid < 0` 直接 `""`）。

`getSecretKey` 的完整索引（`docs/15` §2.2）：索引 0–6，`2` = `SWCampus2019Run_`， `5` = 上面那个 33 字符串，`6` = `pKXu#PHLOzx78x#%A55O4dzdhzBCqw7h`。

### 2.3 `headerSign`：易盾白盒，curl 无法复现的根因

```text
input = Gson().toJson(HashMap<全部已加的头>)
headerSign = SecretUtils.getSecretManager().encryptStringToServer(input)   // 易盾通道 0
```

证据：`net/CommonEncryptionInterceptor.java:408-418`。

两点实现关键：

1. **它是 `HashMap`，不是插入序**。`Gson` 序列化 `HashMap` 的顺序 = 桶序（由 key 的 hashCode 决定），不是加入顺序。所以「我按文档里的表顺序拼 JSON」**算出来的密文不一样**。好在密文由白盒 native 生成，客户端只要保证「集合内容一致」即可，**顺序由易盾自己处理，不影响服务端校验**—— 前提是服务端也只比较解密后的集合（**推断**，未验证）。
2. **`headerSign` 不包含自己**。它在序列化之后才 `addHeader`。

> **这是整个逆向里最硬的墙**：没有易盾白盒 SDK（`libnetease*.so` + 授权），就生成不出这个头。纯 curl / 纯 HTTP 客户端**不可能**通过鉴权。任何「写个 curl 就能用」的方案都是错的。这直接决定了第三方客户端的形态：要么带易盾 SDK，要么在已登录的真机/模拟器上跑代理转发。

Flutter hybrid 侧的等价物是 `NativeNetworkGatewayCipher` 走 `native_network_channel`， channel 0，`SecruityInfo.encryptStringToServer(str, 0)`（`docs/21` §2.4）。**两条路径生成的密文不可互换**：hybrid 用 `LinkedHashMap` 插入序，且会先塞 `Content-Length` 再删掉（`docs/21` §3.5）。见 §2.6。

### 2.4 `uuid` 的角色

`uuid` 不是通用头，它是**登录流程的状态键**，出现在四个地方：

| 位置 | 作用 | 证据 |
| --- | --- | --- |
| 登录 body `uuid` | 密码登录必带；服务端靠它关联验证码验证状态 | `docs/14` §1、§4.2 |
| `checkGeeUse` body `uuid` | 同上，同一值 | `docs/14` §5.1 |
| `geevalidate` body `uuid` | 同上，同一值 | `docs/14` §5.3 |
| 五分点 body `uuid` | 跑步会话 id | `CommonApiManager$requestFivePoint$1.java:80` |
| 上传轨迹 body `uuid` | 记录 id（与 OBS 对象名一致） | `docs/17` §2.3 |

**规则**：一次登录尝试生成一个 v4 uuid，**在 checkGeeUse → geevalidate → login 三次请求里复用同一个值**。每次尝试重新生成（`docs/14` §4.2：「同一个登录尝试的 uuid」）。

另有一个容易混的：头里的 `nonce` 也是 36 字符 UUID，但那是**每请求**重新生成的，与登录 `uuid` 无关（`HttpUtil.java:120`）。

### 2.5 哪些路径的 body 加密

默认**全部加密**。豁免来自两处：

**A. `NORMAL_URL` 名单**（19 条，`net/CommonServerManager.java:31-52`）——命中则 body 与响应都明文：

```text
api/v76/datacollection/verify            api/v70260/datacollection/ad/pv
api/v76/startup/pv                       api/v76/datacollection/err_log
api/v76/datacollection/share             api/v76/datacollection/pv
https://aip.baidubce.com/oauth/2.0/token https://aip.baidubce.com/rest/2.0/face/v3/detect
api/v620/datacollection/geetest/deviceVerify
api/yqb/v650/encryptData                 api/baodai/v650/encryptData
policyBase/baseAPI/sportResource         policyBase/baseAPI/sportMyPagePolicy
ec-scene/api/getPidAndTid                api/lujijin/v61200/encryptData
api/bingbird/v1/unionlogin               api/v70100/run/facecheck/save
api/v70240/run/pv                        api/v70380/run/alipay/auth
```

> ⚠️ **`NORMAL_URL` 的判定逻辑是坏死的**（`net/OooO00o.java:47-62`）：`for` 循环里一旦命中就 `z = true`，但循环结束后紧跟一句无条件 `z = false`，把前面的结果覆盖掉。**实际永远返回 `false`**，即「非明文」。这个名单在运行时**不起作用**（`docs/20` §3.3）。实现时按「全都加密」处理，名单只作参考。

**B. `@ApiCrypto(decryptResponse = false, encryptBody = false)` 注解**——16 处，多为 `@Url` 外链与渠道接口（`docs/20` §3.3 有完整表）：

| 文件:行 | 端点 |
| --- | --- |
| `net/CommonServer.java:414` | `getKeepKnowVerify`（`@Url`） |
| `net/CommonServer.java:589` | `getRunPv`（`@Url`） |
| `net/DiscoveryServer.java:197` | `getDetect`（`@Url`，人脸） |
| `net/DiscoveryServer.java:326` | `getSplashPv`（`@Url`） |
| `net/DiscoveryServer.java:351` | `getToken`（`@Url`，百度） |
| `net/DiscoveryServer.java:378/383/388` | `pvDataAd` / `pvDataShare` / `pvDataV51`（`@Url`） |
| `net/PartnerServer.java:21` | `api/v70100/run/facecheck/save` |
| `net/SystemServer.java:24/29/34/43/52/57/62` | `baodai/…`、`bingbird/…`、`lujijin/…`、`getPidAndTid`、`yqb/…`、`getYqbSportResource`、`getYqbUserResource` |

**注解是运行时读的**（`net/OooO00o.java:29-41`：`request.tag(Invocation).method().getAnnotation(ApiCrypto.class)`）， `@Retention(RUNTIME)`（`net/ApiCrypto.java:10`）。注解不给的参数默认 `decryptResponse=true`、 `encryptBody=true`、`encryptHeaderSign=true`、`liteHeaders=false`。

**结论对实现者**：**只有 `@Url` 外链和渠道接口是明文，本文 §3 里的业务端点一条都不是明文。**没有一个业务端点可以「先不加密试试」。

### 2.6 两条互不相通的签名路径

| | Retrofit（Java） | Flutter hybrid（Dart） |
| --- | --- | --- |
| 头集合 | §2.1 的 23 个 | `common_param_headers`，由 native 给 |
| tokenSign salt | native `getSecretKey(5)` | 同（native 算） |
| headerSign 输入顺序 | `HashMap` 桶序 | `LinkedHashMap` 插入序，且先塞 `Content-Length` 再删 |
| body 加密 | 智 `encryptBody` | 看 `gatewayNeedEncryptBody` + `plainBodyRelativePaths` 白名单 |
| 证据 | `net/CommonEncryptionInterceptor.java:404-431` | `docs/21` §3.2–3.5 |

`client/` 里现有的实现走的是 Retrofit 路径。**不要拿 Dart 的 body 明文白名单去套 Java 路径**，两套白名单内容不同。

---

## 3. 端点分节

格式说明：每条端点给出 `METHOD path`、请求参数表（位置 / 类型 / 必填 / 来源）、响应实体（链接到 `analysis/jadx-entity/…`）、**证据等级**、证据出处。

> 所有 `analysis/jadx-entity/…` 下的实体类都来自**第二个 dex 的恢复**（`docs/23`，`0x7800850645d0`，502 个实体类）。它们是 Java 类，字段名即 JSON 键名（Gson 默认策略），少数带 `@SerializedName(alternate=…)` 的会额外接受别名。**字段名有静态依据，但没有任何一条经过真实响应对拍**——这是全文 `confirmed = 0` 的直接后果。

### 3.1 登录与验证码

#### 3.1.1 `POST api/config/preLogin`

登录页前置配置。

| 参数 | 位置 | 类型 | 必填 | 来源 |
| --- | --- | --- | --- | --- |
| （无） | — | — | — | `CommonServer.java:429` |

响应实体：`entity/LoginPreEntity`（`CommonServer.java:431` 的泛型）。**证据等级**：`static`。**证据**：`net/CommonServer.java:429`。

#### 3.1.2 `POST api/v70100/login`

密码登录 / 短信登录。**有 Basic 与非 Basic 两个重载**（`:420` 带 `@Header("Authorization")`，`:425` 不带）。

| 参数 | 位置 | 类型 | 必填 | 来源 |
| --- | --- | --- | --- | --- |
| `Authorization` | header | `Basic base64(UTF8(user:password))` | 密码登录必填 | `core/HttpUtil.java:170`；`docs/14` §2 |
| `loginType` | body | int | 是 | `core/Utils.java:395`；`1`=手动，`0`=自动 |
| `device_model` | body | string | 是 | `:396`（`CacheDataUtils.deviceName`） |
| `os_version` | body | string | 是 | `:397` |
| `uuid` | body | string | 密码登录必填 | `:399`（非空才 put） |
| `smscode` | body | string | 短信登录必填 | `:402`（非空才 put） |

响应实体：`entity/database/UserInfo`（57 字段，见 3.2.1 表）。成功码 `10000`。

**字段顺序**（`Utils.java:392-406` 的 put 序）：`loginType` → `device_model` → `os_version` → `uuid` → `smscode`。 `docs/14` §4.2 明确说「不要为了好看重排」——因为 body 要整体加密，顺序不影响密文校验，但保持与官方一致便于差分。

**证据等级**：`static`（请求契约与失败码来自 `docs/14` 的实测探针；**响应字段没有字段级样本**）。**证据**：`net/CommonServer.java:415-427`；`core/Utils.java:392-406`；`docs/14-login-contract.md` §1–§4。

> ✅ **登录闭环已于 2026-10-30 用真实本人账号打通**：恢复真实凭据后冷启动自动登录， `v70100/login` 返回 **200 / 10000**，`session_store.xml` 生成、`whiteboxReady=true` （`analysis/findings/2026-10-30-live-probe.md` 卡点 5）。第一次用旧凭据冷启动时该接口返回 **10175「账号或密码错误」**——失败码与成功码都有实测。但登录**响应体**没有被探针抓下来，所以 3.2.1 的 `UserInfo` 字段表来自 `v70390/user/info`，不假设登录响应与它逐字段一致。

完整登录流程（`docs/14` §5）：

```text
uuid = UUIDv4()
POST api/v65/security/checkGeeUse   {username, uuid, unid:"", type:2}
  ├─ data=false → 需要 GeeTest v4
  │    GeeTest v4（captcha id 3b02ad39bd099fd3a8336d9347a189ab）
  │      → POST api/v70270/security/geevalidate {lotNumber, captchaOutput, passToken,
  │           genTime, isOffline:false, osType:0, businessType:0, uuid, username}
  │      → data = 验证令牌
  └─ data=true  → 直接登录
POST api/v70100/login  (Basic auth)  {loginType:1, device_model, os_version, uuid, smscode?}
  → error=10000 成功
```

#### 3.1.3 `POST api/v65/security/checkGeeUse`

| 参数 | 位置 | 类型 | 必填 | 来源 |
| --- | --- | --- | --- | --- |
| `username` | body | string | 是 | `docs/14` §5.2 |
| `uuid` | body | string | 是 | 同上（本次登录尝试的 uuid） |
| `unid` | body | string | 是（空串） | 同上 |
| `type` | body | int | 是，`2` | 同上 |

响应实体：`Boolean`（`CommonServer.java:288` 泛型 `BasicBean<Boolean>`，**`data` 是裸 bool**，不是对象）。

**证据等级**：`static`。**证据**：`net/CommonServer.java:286-288`；`docs/14` §5.2。

#### 3.1.4 `POST api/v70270/security/geevalidate`

| 参数 | 位置 | 类型 | 必填 | 来源 |
| --- | --- | --- | --- | --- |
| `lotNumber` | body | string | 是 | GeeTest v4 回调（`Gt4ApiHelper.java:50-76`） |
| `captchaOutput` | body | string | 是 | 同上 |
| `passToken` | body | string | 是 | 同上 |
| `genTime` | body | string | 是 | 同上 |
| `isOffline` | body | bool | 是，`false` | `docs/14` §5.3 |
| `osType` | body | int | 是，`0` | 同上 |
| `businessType` | body | int | 是，`0` | 同上 |
| `uuid` | body | string | 是 | 同上 |
| `username` | body | string | 是 | 同上 |

响应实体：`String`（`BasicBean<String>`，`data` 是验证令牌字符串）。超时特调 `@ApiTimeout(connect=10000, read=10000, write=10000)`。

**证据等级**：`static`。**证据**：`net/CommonServer.java:804-808`；`docs/14` §5.3。

#### 3.1.5 `POST api/v6/user/logout`

| 参数 | 位置 | 类型 | 必填 | 来源 |
| --- | --- | --- | --- | --- |
| （无） | — | — | — | `CommonServer.java:433` |

响应实体：`String`。**证据等级**：`static`。**证据**：`net/CommonServer.java:433`。

#### 3.1.6 `POST api/v61300/user/userLogout`

与 3.1.5 功能重复的旧版本路径。响应 `String`。**证据等级**：`static`。**证据**：`net/CommonServer.java:322`。

#### 3.1.7 `POST api/v660/thirdparty/login`

微信/QQ 第三方登录。

| 参数 | 位置 | 类型 | 必填 | 来源 |
| --- | --- | --- | --- | --- |
| body | body | opaque | — | `CommonApiManager` 侧拼装，字段未展开 |

响应实体：`entity/ThirdLoginBean`。第三方类型常量 `THIRD_TYPE_QQ=1`、`THIRD_TYPE_WX=2` （`mvi/login/LoginViewModel.java:51-58`）。**证据等级**：`static`。**证据**：`net/CommonServer.java:169`。

### 3.2 用户信息

#### 3.2.1 `GET api/v70390/user/info`

**这是拿「完整个人信息」的主端点**（Java 侧叫 `getSplashUserInfo`，启动页顺手刷一次）。

| 参数 | 位置 | 类型 | 必填 | 来源 |
| --- | --- | --- | --- | --- |
| （无） | — | — | — | `CommonServer.java:654` |

响应实体：`entity/database/UserInfo` — `analysis/jadx-entity/sources/com/zjwh/android_wh_physicalfitness/entity/database/UserInfo.java`

**实测字段表（2026-10-30 真实账号，`data` 共 52 个 key，findings §2）**—— 下表的类型是 JSON 字面类型，不是实体声明类型：

| 字段 | 线上类型 | 本次值 / 说明 |
| --- | --- | --- |
| `uid` | **string** | 8 位数字字符串（实体是 `int`，别做算术） |
| `username` | string | 账号名 |
| `name` | string | 真实姓名 |
| `nickname` | string | 昵称 |
| `unid` | int | 学校 id |
| `campusId` | **string** | 数字形态的字符串，**不是 int** |
| `campusName` | string | 校区名 |
| `depart` | string | 院系（**注意键名是 `depart`，不是 `departmentName`**） |
| `departmentId` | int | 院系 id |
| `enrollmentYear` | int | 入学年份（2025） |
| `sex` | int | 性别（**键名 `sex`，不是 `gender`**） |
| `role` | int | 角色 |
| `height` / `weight` | **float** | 带 `.0` 的小数 |
| `classId` | int | 班级 id |
| `gradeClass` | string | 年级班级 |
| `userTag` | string | `校区,性别,年份` 逗号拼接 |
| `creditScore` | int | 信用分 |
| `showCreditScore` | bool | 是否显示信用分 |
| `telephone` | string | 手机号（**实体里没有**） |
| `alias` | string | 32 位串 |
| `bicon` | string | 头像（**实体里是 `bIcon`**） |
| **`token`** | **null** | **登录后这个接口不再下发 token** |
| `infoComplete` | bool | 资料是否完整 |
| `registed` | bool | 是否注册 |
| `icon` | string | 头像（另一字段，本次 `""`） |
| `birthday` / `email` / `roleName` / `accountBinding` / `homePicture` / `startTime` / `endTime` / `headPendantUrl` | null | 本次为 null |

其余布尔位：`nameSecret`/`departmentSecret`/`yearSecret`/`completeType`(int)、`hasEnum`、 `showClassEnum`、`specialUser`、`talent`、`canUploadVideo`、`bindingWechat`、`bindingQQ`、 `bindingApple`、`activateEmail`、`bindingHuaWei`、`adVisible`、`creationEnable`、`privilegeUser`、`psign`(string)。

线上有、实体没有：`bicon`、`bindingApple`、`bindingHuaWei`、`telephone`。这次没返回（实体有）：`bIcon`、`given`、`grade`、`isDialogShowEnable`、`logout`、`nick`、 `psw`、`recommendEnable`、`timestamp`。

**证据等级**：`confirmed`。**证据**：`net/CommonServer.java:654-656`；实测见 `analysis/findings/2026-10-30-live-probe.md` §2，原文 `analysis/api/probe-out/20261030-055551/02-p2-user-info.http.txt`（HTTP 200 / 10000）。

> ⚠️ 三个会直接让解析器出错的点：`uid`/`campusId` 是 **string**；性别键名是 **`sex`**、院系键名是 **`depart`**；**`token` 恒为 null**，不能从这里取 token。

#### 3.2.2 `GET api/v76/user/homePageBaseUserInfo`

`v70390/user/info` 失败时的回退，也是 Dart 侧个人主页用的那条（Dart 走 `v70300`，见 catalog `user.home_page_base_info`）。

| 参数 | 位置 | 类型 | 必填 | 来源 |
| --- | --- | --- | --- | --- |
| `uid` | query | int | 是 | `CommonServer.java:449`（`@Query("uid")`） |

响应实体：`entity/mine/BaseUserInfoEntity` — `entity/mine/BaseUserInfoEntity.java`（10 字段）

**实测字段表（2026-10-30 真实账号，`data` 共 9 个 key，findings §1）**：

| 字段 | 线上类型 | 本次值 |
| --- | --- | --- |
| `gender` | int | 1 |
| `name` | string | 姓名 |
| `perSign` | string | `""` |
| `campusName` | string | 校区全名 |
| `departmentName` | string | 学院名 |
| `enrollmentYear` | int | 2025 |
| `icon` | string | `""` |
| `uid` | **string** | 8 位数字字符串（实体是 `int`） |
| `bicon` | string | `""` |

`authorType`（实体里有）这次**没返回**。

**证据等级**：`confirmed`。**证据**：`net/CommonServer.java:447-451`；实测 `analysis/findings/2026-10-30-live-probe.md` §1，原文 `analysis/api/probe-out/20261030-055551/01-p1-home-base-user.http.txt`（HTTP 200 / 10000）。

> ⚠️ 大小写坑：本端点线上是 `bicon`（全小写），`UserInfo` 线上也是小写 `bicon` 而实体写 `bIcon`。解析时两个 key 都要接。`uid` 是 **string**：拼 query 时用 `toString()` 恰好正确，但不要当数字比较；`?uid=` 传整数形字符串服务端接受。

**Flutter mock 的 key 只是客户端自编兜底，与线上无关，不可当服务端契约**：其中同一语义存在三套 key（`runCountLength` / `run_count_length` / `totalRunMeters`，另有 `runCountCalorie`/`runCountConsume` 等对），说明客户端自己在兼容多版本，解析时必须按优先级回退；单位推断（`*Meters` 米、`*Seconds` 秒、`*Calories` 千卡）**未验证**（原始证据见 `docs/16-endpoint-coverage.md` §3.1 L415-426）。

#### 3.2.3 `GET api/v70370/user/homePageExtendedInfo`

个人主页扩展统计（累计里程、卡路里、粉丝、排名、邀请）。Dart 侧同资源走 `v70380`。

| 参数 | 位置 | 类型 | 必填 | 来源 |
| --- | --- | --- | --- | --- |
| `uid` | query | int | 是 | `DiscoveryServer.java:286` |

响应实体：`BaseExtendedInfoEntity`（`DiscoveryServer.java:288` 泛型）。**注意**：该实体**不在** `analysis/jadx-entity` 里（恢复的 502 个类里没有），字段集只有 Dart 侧 mock 的观测键（catalog `models.UserHomePageExtendedInfo`：`continueDays`、`cumulativeRunMeters`、 `cumulativeRunCalories`、`fansNum`、`rank`、`totalTimes` 等 37 个键，含下划线与驼峰两套别名）。

**证据等级**：`static`。**证据**：`net/DiscoveryServer.java:284-288`；catalog `models`。

#### 3.2.4 `POST api/v55/university/campusid`

学校/校区绑定提交。**注意是 POST，不是 GET**（任务书曾写 GET，以 dex 为准）。

| 参数 | 位置 | 类型 | 必填 | 来源 |
| --- | --- | --- | --- | --- |
| `unid` | body | **int** | 是 | `mvi/register/BindAccountActivity.java:86`（`private int mUnId`）、`:291` |
| `campusid` | body | string | 是 | 同上 `:291` |
| `name` | body | string | 是 | 同上 |
| `nickname` | body | string | 是 | 同上 |

响应实体：`entity/database/UserInfo`（**不是只返回一个 id**——虽然名字叫 campusid，泛型是 `BasicBean<UserInfo>`，`CommonServer.java:273-275`）。绑完校区直接刷新整个用户对象。

**证据等级**：`routed`。**证据**：`net/CommonServer.java:271-275`；`BindAccountActivity.java:291`； `docs/16` §0.2 第 3 行（401）。

> **未测原因（2026-10-30）：写操作**——它会改真实账号的校区绑定，本轮一条写请求都没发。

> ⚠️ catalog 里 `run.university_campusid` 的 `params` 写 `unid: "string"`，与 dex 的 `int` 冲突。**以 dex 为准（int）**。这条矛盾已列入本轮报告，没有静默改 catalog。

**空 body 也回 401 → 鉴权早于参数校验**；方法名 `getCheckInterface` 有误导性，它不是「查 id」，而是**绑定校区并返回完整 `UserInfo`**（正文的 `BasicBean<UserInfo>` 泛型印证）；只读客户端只在「首次绑定学校」时需要它，只想读自己校区用已有 token 调 `student/get/class` 更快（原始证据见 `docs/16-endpoint-coverage.md` §3.3 L480,484-486）。

#### 3.2.5 `GET api/v61101/campus/zonelist`

拿「本校所有校区」列表（catalog `run.campus_zone_list` 那个 404 端点 3.2 的替代品）。

| 参数 | 位置 | 类型 | 必填 | 来源 |
| --- | --- | --- | --- | --- |
| `unid` | query | string | 是 | `CommonServer.java:457` |

响应实体：`List<MyCampusBean>` — `entity/MyCampusBean.java`（4 字段）

**实测字段表（2026-10-30 真实账号，`data` 是数组，4 条，findings §8）**：

| 字段 | 线上类型 | 说明 |
| --- | --- | --- |
| `name` | string | 校区名 |
| `unid` | int | 学校 id |
| `allowChange` | bool | 是否允许切换 |
| ~~`isSelected`~~ | — | **线上不返回**（实体有） |

**证据等级**：`confirmed`。**证据**：`net/CommonServer.java:455-459`；实测 `analysis/findings/2026-10-30-live-probe.md` §8，原文 `analysis/api/probe-out/20261030-055551/07-p8-campus-zonelist.http.txt`（HTTP 200 / 10000）。

> 这一条**只有校区名和 id，没有多边形**：它能替代 `v560/running/campusZoneList` 的「校区列表」用途，但替代不了「跑区多边形」——后者用 §3.4.8 `getGeoFenceForRun`。

#### 3.2.6 `GET api/v70103/university/getUserInformation`

换校前的信息查询（`ChangeCampusBean`）。无参数。**证据等级**：`static`。**证据**：`net/CommonServer.java:408-412`。

#### 3.2.7 `GET api/v70300/message/allUnreadNum`

全站未读数。

| 参数 | 位置 | 类型 | 必填 | 来源 |
| --- | --- | --- | --- | --- |
| （无） | — | — | — | `DiscoveryServer.java:290` |

响应实体：`Integer`（`data` 是裸数字，**不是对象**）。**证据等级**：`static`。**证据**：`net/DiscoveryServer.java:290-292`；主机是 `discovery`。

> ⚠️ **2026-10-30 未测（跨域）**：生产路径在 `https://discovery.gxapp.iydsj.com`，而 `EndpointProbe` 的 base URL 固定为 run 域，本轮没有跨域手段（按规则没改产品代码）。对照实验：run 域上打同一路径两次都是 `HTTP 200 {"error":10000,"data":1}` （`analysis/api/probe-out/20261030-055551/10-p11-unread-num.http.txt`、 `20261030-055827/02-p13-unread-num-run-host.http.txt`），只能说明**run 侧有镜像路由**，**不能**当作 discovery 的确认证据。要测只能在探针里加 host 覆盖字段。

> ⚠️ catalog 备注引的 `CommonServerManager.java:74` 与 `docs/16` §1.1 / `docs/20` §3.3 的 `:75` 不一致（`discovery` 基址那一行）。我核对过：`discovery` 的 `setBaseUrl` 在 `:75`。这属于 catalog 备注的笔误，已列入报告，未改。

### 3.3 老师与班级

#### 3.3.1 `GET api/v69/student/get/class`

**这是唯一一条能拿到「我的老师+班级」的端点。** 无参数（服务端按 token 认人）。

| 参数 | 位置 | 类型 | 必填 | 来源 |
| --- | --- | --- | --- | --- |
| （无） | — | — | — | `CommonServer.java:658` |

响应实体：`entity/TeaClassResModel` — `entity/TeaClassResModel.java`

**实测字段表（2026-10-30 真实账号，findings §3）**：

| 字段 | 线上类型 | 本次值 |
| --- | --- | --- |
| `startTime` / `endTime` / `systemTime` | **Long，这次全是 null** | `null` |
| `semesterName` | string | `2026-2027-1` |
| `quitClass` | int | 1 |
| `teacherResModels` | array[**36**] of object | 见下 |

`teacherResModels[]` 每项 5 个 key：

| 字段 | 线上类型 | 说明 |
| --- | --- | --- |
| `mid` | int | 老师 id（**客户端应把这个当老师主键**） |
| `teacherName` | string | 老师姓名 |
| `campusId` | **string** | 校区 id（数字形态但类型是 string） |
| `myTeacher` | bool | 本次**全部 false** |
| `classResModels` | array | 见下 |

`classResModels[]` 每项 5 个 key：`cid`(int) / `className`(string) / `myClass`(bool，本次全 false) / `maxStudent`(int，**-1 = 不限**) / `studentCount`(int)。

**证据等级**：`confirmed`。**证据**：`net/CommonServer.java:656-660`；实测 `analysis/findings/2026-10-30-live-probe.md` §3，原文 `analysis/api/probe-out/20261030-055551/03-p3-student-class.http.txt`（HTTP 200 / 10000）。

> ⚠️ **这不是「我的老师」**：36 个老师全部 `myTeacher=false`、所有班级 `myClass=false`，它是**全校教师-班级目录**。客户端如果按「我的课」渲染会显示一堆无关班级。 `startTime`/`endTime`/`systemTime` 会返回 null，用 `Long?` 接。该实体**没有**院系、职称、评分字段。

`mid` = 老师 id、`cid` = 班级 id；getter 使用点 `mvi/mine/ChooseTeacherActivity.java:121`（`getTeacherName`）、`mvi/mine/ChooseCourseActivity.java:128-131`（`getMid`/`getCid`/`getClassName`）。这是「绑老师」唯一可用的**读**接口，**没有独立的搜索老师接口**；`ChooseCourseEvt` / `TeacherResModel` / `ClassResModel` 的类体同样不在提取出的 dex 里（原始证据见 `docs/16-endpoint-coverage.md` §4.1 L521-523）。

#### 3.3.2 `POST api/v67/student/choose/class`

选课（写操作）。

| 参数 | 位置 | 类型 | 必填 | 来源 |
| --- | --- | --- | --- | --- |
| `cid` | body | int | **未确认** | 推断自 `ClassResModel.cid` |
| `mid` | body | int | **未确认** | 推断自 `TeacherResModel.mid` |

响应实体：`String`。

**证据等级**：`routed`（路由存在，body 字段名**无依据**）。**证据**：`net/CommonServer.java:799-803`；`CommonApiManager.uploadStudentClass` 只做 `String` 透传，调用点里看不到 body 构造；`ChooseCourseEvt` 事件类不在恢复实体里。

> **未测原因（2026-10-30）：写操作**——会改真实选课状态，本轮一条写请求都没发。

> **只读客户端不要调这条。** 会改服务端状态，且参数名是猜的——发错字段可能被当成空选课。

**「字段名无依据」的证据细节**：拼 body 的代码不在提取出的 dex 里，全树搜 `put("cid"` / `put("mid"` 只命中 `CommonApiManager$getStudentList$1.java:45` 的 `{"cid": <int>}`（那是老师端名单接口），**没有任何一处拼 `mid`**；所以 `{"cid":…,"mid":…}` 是从实体字段名推断的猜测，不是编译产物里的字符串。又因为「真正选课是教务侧行为」，第三方替用户点选课会改真实教务状态，只读客户端**不得调用**（原始证据见 `docs/16-endpoint-coverage.md` §4.2 L543-549）。

#### 3.3.3 `POST api/v43/student/cancel/class`

退课（写操作），**无 body**：服务端按 token 撤销当前学生绑定的班级。

| 参数 | 位置 | 类型 | 必填 | 来源 |
| --- | --- | --- | --- | --- |
| （无） | — | — | — | `CommonServer.java:185` |

响应实体：`String`。**证据等级**：`routed`。**证据**：`net/CommonServer.java:183-187`；`docs/16` §0.2 第 6 行（401）。调用点 `MyCourseActivity.cancelClass`、`ChooseTeacherActivity.cancelClass` 是 jadx native-stub 残留，body 不可见。

> **未测原因（2026-10-30）：写操作**——会撤销真实选课状态，本轮一条写请求都没发。**只读客户端不要调。**

> **只读客户端不要调。**

#### 3.3.4 `POST api/v43/teacher/get/student`

教师侧花名册（需要账号本身是老师）。

| 参数 | 位置 | 类型 | 必填 | 来源 |
| --- | --- | --- | --- | --- |
| `cid` | body | int | 是 | `CommonApiManager$getStudentList$1.java:45`（`{"cid": <int>}`） |

响应实体：`entity/mine/StudentBean` — `StudentBean.java`：`goalMethod`(int) + `studentInfo`(`List<StudentResModel>`)。**证据等级**：`static`。**证据**：`net/CommonServer.java:660-664`。**未测原因（2026-10-30）**：老师端端点，非 P0，本轮未在必测清单。

`cid` 是 **confirmed**（`CommonApiManager$getStudentList$1.java:45` 的 `{"cid": <int>}`），并明确**不是** `choose/class` 那个猜测的 body（`{cid,mid}` 只是 `likely`，不可当契约）。只有老师角色账号可用；学生客户端绑老师不需要它（原始证据见 `docs/16-endpoint-coverage.md` §4.4 L572-578）。

#### 3.3.5 `GET api/v18/teacher/get/class`

另一条教师-班级查询（`ClassInfoBean`），与 3.3.1 不是同一套模型。无参数查询。**证据等级**：`static`。**证据**：`net/CommonServer.java:459-463`。

### 3.4 跑步与定点跑

#### 3.4.1 `POST api/v41/running/getPersonalSemesterInfo`

**学期信息**（注意：**不是**可靠的学期目标来源，见下面的警告）。

| 参数 | 位置 | 类型 | 必填 | 来源 |
| --- | --- | --- | --- | --- |
| `sid` | body | int | **服务端忽略** | 实测：`{"sid":0}` / `{}` / `{"sid":<当前>}` 三种响应**逐字节相同** |

响应实体：`entity/sport/SemesterInfoModelV2` — `entity/sport/SemesterInfoModelV2.java`（7 字段）

**实测字段表（2026-10-30 真实账号，findings §7）**：

| 字段 | 线上类型 | 本次值 | 说明 |
| --- | --- | --- | --- |
| `sid` | int | `<sid>`（本次为四位学期号） | 当前学期 id（服务端按登录态返回，不看 body） |
| `sname` | string | `2026-2027-1` | 学期名 |
| `startDate` / `endDate` | int | epoch **毫秒** | 起止 |
| `semesterGoal` | **int** | **0** | ⚠️ 这套账号上是**假值** |
| `semesterValid` | int | 6168 | 有效里程（米） |
| `goalMethod` | **int** | **2** | ⚠️ 与 home/page 的 0 冲突 |

**证据等级**：`confirmed`（响应形状）/ 目标值**不可用**。**证据**：`net/CommonServer.java:618-620`；实测 `analysis/findings/2026-10-30-live-probe.md` §7，原文 `analysis/api/probe-out/20261030-055551/06-p7-personal-semester-sid0.http.txt` 与 `20261030-060008/02-p7c-personal-semester-sid9617.http.txt`。

> ⚠️ **两个接口的学期目标不一致**：同一学期，`v41` 这里是 `semesterGoal=0`(int)/`goalMethod=2`， `v77/home/page` 的 `semesterInfoModel` 是 `semesterGoal=100000.0`(**float 米**)/`goalMethod=0`。**进度条的目标值只能用 home/page 的那个**（§3.6.4），`v41` 这个字段在本账号上是 0，不要用。 `startDate`/`endDate` 是 epoch **毫秒**，可以直接算「剩余天数」。

#### 3.4.2 `POST api/v55/runnings/recordssummary/semester`

单学期跑量汇总。

| 参数 | 位置 | 类型 | 必填 | 来源 |
| --- | --- | --- | --- | --- |
| `sid` | body | int | 是 | `mvi/run/mode/RunHistoryPImpl.java:353-361`；取值见下 |

> ⚠️ **`sid=0` 不是「全部学期/全校视图」**（旧文档写错了）。实测（findings §6）： `sid=0` 返回一个**全零空对象** `{semesterDis:0, semesterValidDis:0, sname:"", semesterCount:0, semesterValidCount:0}`，业务码仍是 10000——**是空数据，不是错误**。要拿数据必须传**当前** `sid`（值来自 `get/class` 的学期或 `home/page` `semesterInfoModel.sid`）。

响应实体：`entity/SingleSemesterRunInfo` — `entity/SingleSemesterRunInfo.java`（5 字段）

**实测字段表（2026-10-30，`sid=<当前>`，findings §6）**：

| 字段 | 线上类型 | 本次值 | 说明 |
| --- | --- | --- | --- |
| `semesterDis` | int | 6168 | 学期总里程（**米**） |
| `semesterValidDis` | int | 6168 | 有效里程（米） |
| `sname` | string | `2026-2027-1` | 学期名 |
| `semesterCount` | int | **0** | 次数（口径与 records 不一致） |
| `semesterValidCount` | int | **0** | 有效次数 |

> ⚠️ 即使本学期有 1 条有效跑步，`semesterCount`/`semesterValidCount` 仍是 **0**。这两个计数**不能**用来判「跑了几次」——条数以 `v70230/runnings/records` 为准。

**证据等级**：`confirmed`。**证据**：`net/CommonServer.java:648-652`；`RunHistoryPImpl.java:350-362`；实测 `analysis/findings/2026-10-30-live-probe.md` §6，原文 `analysis/api/probe-out/20261030-055551/05-p6-record-summary.http.txt`（sid=0，全零）与 `20261030-060008/01-p6b-record-summary-sid9617.http.txt`（sid=<当前>，有数据）。

#### 3.4.3 `POST api/v37/runnings/recordssummary/all`

全学期汇总（跨学期累计）。

| 参数 | 位置 | 类型 | 必填 | 来源 |
| --- | --- | --- | --- | --- |
| body | body | opaque | — | `RunHistoryPImpl.requestAllSemesterHeadInfo()`（`:348`，调用点 `:1797`），字段未展开 |

响应实体：`entity/AllSemesterRunInfo`：`totalCount`(int) / `totalDays`(int) / `totalDis`(int)。**证据等级**：`static`。**证据**：`net/CommonServer.java:247-251`。

#### 3.4.4 `GET api/v68/runnings/refreshRecord`

刷新当前学期记录缓存（无 body）。响应 `SemesterRunRecordBean`。**证据等级**：`static`。**证据**：`net/CommonServer.java:543-547`。

#### 3.4.5 `POST api/v70230/runnings/records`

跑步记录列表（**客户端跑步记录页的主数据源**）。

| 参数 | 位置 | 类型 | 必填 | 来源 |
| --- | --- | --- | --- | --- |
| `pageNum` | body | int | 是 | `RunHistoryPImpl.java:2044-2048`（从 1 开始） |
| `pageSize` | body | int | 是 | 同上，**硬编码 20** |
| `sid` | body | int | 是 | 同上（`0` = 全部学期） |
| `type` | body | int | 是 | `RunHistoryFragment.java:225-229`（`1` 全部 / `2` 按月 / `3` 按周） |

响应实体：`List<RunHistoryBean>` — `entity/sport/RunHistoryBean.java`（21 字段）

**实测字段表（2026-10-30 真实账号：数组 9 条，每条 **19 个 key**，findings §4）**：

| 字段 | 线上类型 | 本次值 | 说明 |
| --- | --- | --- | --- |
| `rrid` | int | `<rrid>` | 记录主键（**详情用它**） |
| `uuid` | string | 36 位 UUID | 记录 uuid |
| `sportType` | int | 1 | 类型（`5` = 室内，见 `docs/17` §2.5） |
| `totalTime` | **int** | 2609 | 时长（**秒**） |
| `totalDis` | **float** | 6168.0 | 距离（**米**，带 `.0`） |
| `startTime` / `stopTime` | int | epoch **ms** | 起止 |
| `complete` | bool | true | 是否完成 |
| `status` | int | 0 | 状态 |
| `avgStepFreq` | int | 117 | 平均步频（**实体里没有**） |
| `appealStatus` | int | 0 | 申诉状态 |
| `stepFreqStatus` | int | 0 | 步频状态（**实体里没有**） |
| `validDis` | **float** | 6168.0 | 有效里程（米） |
| `validTime` | **int** | 2609 | 有效时长（秒） |
| `recordUrl` / `prizeName` / `themeImg` / `type` / `prize` | null | null | 本次为 null |

线上有、实体没有：`avgStepFreq`、`stepFreqStatus`。这次没返回（实体有）：`flag`、`isUpload`、`recordId`、`speed`。 **`totalDis`/`validDis` 是 float 不是 int**——用 int 字段接会丢精度或抛异常。

**证据等级**：`confirmed`。**证据**：`net/CommonServer.java:575-579`；`RunHistoryPImpl.java:2040-2050`；实测 `analysis/findings/2026-10-30-live-probe.md` §4，原文 `analysis/api/probe-out/20261030-055551/04-p4-run-records.http.txt`（HTTP 200 / 10000）。

#### 3.4.6 跑步记录详情（两个版本号并存）

**Java 侧**：`POST api/v70320/runnings/get_one_record` **Dart 侧**：`POST api/v70260/runnings/get_one_record`（catalog `running.get_one_record`）

| 参数 | 位置 | 类型 | 必填 | 来源 |
| --- | --- | --- | --- | --- |
| `rrid` | body | int | 是 | `RunHistoryDetailPImpl.java:3124-3143`；`RunHistoryPImpl.getSportRecord` |
| `uuid` | body | string | 否 | 只在完成弹窗需要重算时带 |
| `calculateBadge` | body | boolean | 否 | 同上 |

响应实体：`entity/sport/RunHistoryDetailBean` — `entity/sport/RunHistoryDetailBean.java`（47 字段）

> 请求契约：详情接口本身是**三字段**（`uuid` / `rrid` / `calculateBadge`，来源 `RunHistoryDetailPImpl.java:3141-3143`，confirmed）——`jSONObject.put("uuid", mUuId)` / `put("rrid", mRrId)` / `put("calculateBadge", mNeedShowRunCompleteDialog)`。但 2026-10-30 实测那条 200 只发了 `{"rrid": …}`，走的是**另一个**接口 `requestRunCompleteDialogInfo`（`RunHistoryDetailPImpl.java:3122-3129`，`put` 在 `:3124`，只发 rrid，对应 manager `getRunCompleteInfo` `CommonApiManager.java:391-394`，只在完成弹窗用）。两者目标不同，**别把「只发 rrid 拿到 200」当成详情接口本身的契约**（原始证据见 `docs/16-endpoint-coverage.md` §5.2 L641-655）。

**实测字段表（2026-10-30，`data` 共 **53 个 key**，findings §5）**：

| 字段 | 线上类型 | 本次值 | 说明 |
| --- | --- | --- | --- |
| `rrid` | int | `<rrid>` | 记录主键 |
| `uuid` | string | 36 位 | — |
| `totalTime` | **float** | 2609.0 | 时长（注意列表里是 int） |
| `totalDis` | float | 6168.0 | 距离（米） |
| `speed` | float | 7.05 | 配速/速度 |
| `validTime` | **int** | 2609 | 有效时长 |
| `validDis` | float | 6168.0 | 有效里程 |
| `selDistance` | **float** | 1.0 | 实体是 int |
| `calorie` | int | 512 | 卡路里 |
| `totalSteps` | int | 5086 | 总步数 |
| `avgStepFreq` | int | 117 | 平均步频 |
| `avgPower` | int | 215 | 平均功率 |
| `totalAscent` / `totalDescent` | int | 39 / 0 | 爬升/下降 |
| `isCheat` | int | 0 | 是否作弊（int，不是 bool） |
| `canAppeal` | **int** | 1 | **0/1，不是 bool** |
| `appealStatus` / `appealStatusInfo` | int / string | 1 / `""` | 申诉状态 |
| `policy` / `jsonFromObs` / `status` | int | 1 / 1 / 0 | — |
| `stepFreqStatus` / `unCompleteReason` | int | 0 / 0 | — |
| `statusInfo` | string | 完成文案 | — |
| `fivePointJson` | **string** | `""` | **字符串，不是对象** |
| `reasonList` | array of object | 5 条 | `{complete:bool, reason:string, iconUrl:string, completeStatus:int, type:int}` |
| `prizeList` / `photoList` | array | 空 | — |
| `speedTop` / `speedBottom` | float | 2.17 / 10.0 | 配速区间 |
| `stepTop` / `stepBottom` | int | 300 / 60 | 步频区间 |
| `avgHeartRate` / `restHeartRate` / `maxHeartRate` | int | 0 | **实体里没有** |
| `groundContactTime` / `verticalOscillation` / `vo2max` | int | 0 | **实体里没有** |
| `allLocJson` / `segmentJson` / `recordUrl` / `prizeName` / `badgeId` / `badgeURL` / `homeAirdropImage` / `clickLinkNew` / `goalType` / `goalValue` / `themeImg` / `type` / `prize` | null | null | 本次为 null |

**证据等级**：`confirmed`（`v70320`）。**证据**：`net/CommonServer.java:475-479`； `RunHistoryDetailPImpl.java:3141-3143`；实测 `analysis/findings/2026-10-30-live-probe.md` §5，原文 `analysis/api/probe-out/20261030-055732/01-p5-one-record-rrid1.http.txt`（HTTP 200 / 10000，但那条请求 body 只有 `{"rrid": …}`，走的是上面说的 `requestRunCompleteDialogInfo` 弹窗分支）。

> ⚠️ 两代路径**响应形状未必相同**。先用 `v70320`（Java 侧，已实测）；Dart 侧 `v70260` 未测。**不要**照抄实测样本里「只发 rrid」的写法去实现详情接口：那是 `requestRunCompleteDialogInfo` 的弹窗请求；详情接口（`get_one_record`）按反编译契约带 `uuid` / `rrid` / `calculateBadge` 三字段。

**完整轨迹点不在这个详情响应里**：轨迹走 OBS 侧文件，详情接口只给汇总字段（原始证据见 `docs/16-endpoint-coverage.md` §5.2 L667 与 `analysis/findings/2026-10-30-run-record-raw.md`）。

#### 3.4.7 `POST /api/v560/get/{key}/distance/{distance}`

**定点跑的五分点**（顺序跑 / 随机跑）。

| 参数 | 位置 | 类型 | 必填 | 来源 |
| --- | --- | --- | --- | --- |
| `key` | path | int | 是 | 硬编码 `1`（`CommonApiManager$requestFivePoint$1.java:93`） |
| `distance` | path | int | 是 | `RunSequenceStartViewModel.java:223`（= `getMDistance()`，米） |
| `longitude` | body | double | 是 | `requestFivePoint$1.java:77`（GCJ-02） |
| `latitude` | body | double | 是 | `:78` |
| `selectedUnid` | body | int | 是 | `:79` |
| `uuid` | body | string | 是 | `:80`（跑步会话 uuid） |
| `runec` | body | string | 是 | `:81` |
| `runAreaId` | body | int | 是 | `:82` |
| `sign` | body | string | 是 | `:83` = `Utils.OooO0Oo(url)` |

`sign` 算法（`core/Utils.java:248-259`）：

```text
OooO0Oo(url) = md5( ("https://run.gxapp.iydsj.com" + url).replace("https","http"),
                   SportJniUtils.getSecretKey(5) )   // native salt
```

即：**把 https 换成 http 再算 md5**。注意 `url` 是「`/api/v560/get/1/distance/2000`」这种带前导斜杠的路径。

响应实体：`entity/response/PointAndPrize` — `entity/response/PointAndPrize.java`

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `pointsResModels` | `List<FivePoint>` | 打卡点数组；**3 次实测样本每次都是 5 个**（不能断言恒为 5）。`glon/glat` 是 GCJ-02（客户端只用这一对）；`lon/lat` **不是 WGS-84**，比 `glon/glat` 稳定偏 `+0.0065°` 经 / `+0.00625°` 纬（约 962 m，方位角 169–171°），是 BD-09 **量级**的偏移，但比标准 BD-09 常数差约 35–40 m，来源未确认（见本节 3.4.7 末尾「坐标系」） |
| `sportStartTime` | long | 跑步开始时间 |

**实测结论（2026-10-30，findings §10）**：路径 `key=1`、`distance=2000`， body 七字段（`uuid`/`runec`/`sign` 为空串，`runAreaId=0`）→ **HTTP 200 + 业务码 `10137 请求不合法`，`data:null`**。

**证据等级**：`business-error`。路由和鉴权都通了（不是 401/404），拒绝发生在业务层。**证据**：`net/CommonServer.java:750-754`；`CommonApiManager$requestFivePoint$1.java:77-83,88-95`； `core/Utils.java:248-259`；原文 `analysis/api/probe-out/20261030-055551/09-p10-five-points.http.txt`；成功样本见 analysis/findings/2026-10-30-run-points-probe-authed.md §B.2（`probe-out/20261030-093041/06-k2-dist2000-sign-area-none`）。

> ⚠️ 第一轮之所以 10137，**只缺一个正确的 `sign`**（`sign = md5(("https://run.gxapp.iydsj.com"+url).replace("https","http") + getSecretKey(5))`，可离线算；`sign` 与 path 绑定）。2026-10-30 09:30 带真 token + 真 `sign` 复测：**200/10000，返回 5 个点**。同时被证否的旧结论：`runAreaId=0`/`-1` 都行、`uuid=""` 也 200、`runec=""` 不影响 —— **不需要活的跑步会话**。响应结构已由服务端真值确定：`{pointsResModels[{lon,lat,isFixed,pointName,glon,glat}], prizeResModel, sportStartTime}`， `glon/glat` 是 GCJ-02（优先）、`lon/lat` 的坐标系见下（3 次样本每次 5 个点，`isFixed=1` 恰好 1 个但位置随机； 5 分钟内第 4 次取点回 `10603`）。依据 `analysis/findings/2026-10-30-run-points-probe-authed.md` §B.2/§C.1/§E。

**坐标系（2026-10-30 复测，`analysis/findings/2026-10-30-coordinate-pair-glon-lat.md`）**： `glon/glat` 与 `lon/lat` 描述的是**同一个位置**（点间相对关系逐点一致），但两对坐标相差约 **962 m**。旧文档写的「`lon/lat` 是 WGS-84」**是错的**：把 `lon/lat` 当 WGS-84 转成 GCJ-02，离 `glon/glat` 还有 **1289 m**，比不做转换还远 326 m。

实测两对的常数差在 **257 个点**（打卡点 + 围栏顶点）上高度稳定：

| | 均值 | σ | 标准 BD-09 常数 | 与标准的偏差 |
| --- | --- | --- | --- | --- |
| `lon − glon` | `+0.006471` | 0.4 m | `+0.006500` | −3 m |
| `lat − glat` | `+0.006246` | 2.5 m | `+0.006000` | +27 m |

即 `lon/lat` 落在 **BD-09 量级**的偏移上（方位角 169–171°、正南偏东），但比教科书 BD-09 常数再差 35–40 m，而加上标准 BD-09 的旋转项反而更差（38.6 m vs 28.5 m）。**结论：`glon/glat` 就是 GCJ-02（围栏 37 个顶点同系、打卡点在围栏 bbox 内），`lon/lat` 是一个「BD-09 那一套格式、常数略有出入」的另一套坐标，具体来源（哪个 SDK 产出的）静态不可确认。**实践上不要用 `lon/lat` 做任何几何计算。

**`distance` 的单位是米**，代码推导链：`RunStartViewModel.java:165` → `mDistance = runRuleModel.OooO0o()`，`RunRuleModel` 为 null 时取缺省 `2`；本账号真实下发 `minDistance=1500`， `RunStartViewModel.java:419` 把它 `/1000.0` 后拼成「最少要跑 X 公里」（原始证据见 `docs/16-endpoint-coverage.md` §2.3 L322）。

**触发条件**：`RunSequenceStartViewModel.java:215-245` 必须先有 `mValidLatLng`（为空则直接 return，不发请求）；`RunStartViewModel.requestFivePoint`（`:534`）是**空实现**，只置 `mIsValid = true`；真正发请求的是 `RunSequenceStartViewModel` / `RunFreeStartViewModel` / `RunRandomStartViewModel` 三个 StartViewModel（原始证据见 `docs/16-endpoint-coverage.md` §2.3 L343）。

#### 3.4.8 `POST api/v1/getGeoFenceForRun`

电子围栏（跑步可用区域多边形）。

| 参数 | 位置 | 类型 | 必填 | 来源 |
| --- | --- | --- | --- | --- |
| `geoFenceUpdateTime` | body | long | 是（0 = 全量） | `CommonApiManager$getGeoFenceForRun$1.java:42` |

响应实体：`entity/GeoFenceBean2`：`geoFences`(`List<GeoFence>`) / `updateTime`(int)。

**实测字段表（2026-10-30 真实账号，findings §9）**：

| 字段 | 线上类型 | 本次值 |
| --- | --- | --- |
| `updateTime` | int（epoch ms） | 1733276813000 |
| `geoFences` | array | 1 个元素 |
| `geoFences[].id` | int | 1421 |
| `geoFences[].name` | string | 围栏名 |
| `geoFences[].points` | array[**37**] of object | 每项 `lon`/`lat`/`glon`/`glat`(float) + `pointsNumber`(int 1..37) |

首个顶点**不在末尾重复**。字段名与 `GeoFenceBean2`/`GeoFence`/`Point` 完全一致（**不是** `GeoFencesPointBean` 的 `lat/lng/glat/glng`）。

**证据等级**：`confirmed`。**证据**：`net/CommonServer.java:352-356`；实测 `analysis/findings/2026-10-30-live-probe.md` §9，原文 `analysis/api/probe-out/20261030-055551/08-p9-geofence-run.http.txt`（HTTP 200 / 10000）。

`RunStartViewModel.requestGeoFence(context, gLat, gLon, selectedPoint)`（`:307`，参数名见 `:348` 的调用）用它判断「当前点是否在允许跑步的围栏内」（原始证据见 `docs/16-endpoint-coverage.md` §2.6 L382）。

#### 3.4.9 `POST api/v70103/runModePolicy`

跑步模式策略（配速区间、步频阈值、抽奖概率等）。

| 参数 | 位置 | 类型 | 必填 | 来源 |
| --- | --- | --- | --- | --- |
| body | body | JSON string | 是 | `CommonApiManager$getRunPolicy$1`：调用点传 `$runMode`(int) + `$jsonObject`(String)，body = 后者原样 |

响应实体：`entity/.../RandomConfigBean`。**证据等级**：`static`。**证据**：`net/CommonServer.java:583-587`。

为例外之一：**`getRunPolicy` 没有 `@ApiCrypto`**，所以 body 会被加密。（注意 `CommonServer.java:589` 的 `@ApiCrypto` 属于紧随其后的 `getRunPv`，不是它。）

### 3.5 轨迹上传

完整链路见 `docs/17` §2.3、§2.5。

#### 3.5.1 `POST api/obs/temporary/url`

向服务端要一个 OBS（华为云）预签名 PUT URL。

| 参数 | 位置 | 类型 | 必填 | 来源 |
| --- | --- | --- | --- | --- |
| `bucketName` | body | string | 是 | `CommonApiManager.getObsTemporaryUrl(bucketName, objectKey, method, contentType)` |
| `objectKey` | body | string | 是 | 同上 |
| `method` | body | string | 是（`"Put"`） | 同上；Dart 侧 catalog 记 `literal "Put"` |
| `contentType` | body | string | 是 | 同上 |

响应实体：`String`（Java 侧泛型 `BasicBean<String>`；Dart 侧解成 `ObsSignedPut {signedUrl, actualSignedRequestHeaders}`， catalog `upload.obs_temporary_url`）。

**证据等级**：`static`。**证据**：`net/CommonServer.java:471-475`；`CommonApiManager.java:703`。

> ⚠️ Java 侧泛型是 `String`，Dart 侧当对象解——**同一端点两种解析方式**。以 `String` （即返回一个已签名的 URL 字符串）为优先试法，解不出来再按对象解。

#### 3.5.2 `POST api/v70260/runnings/save/record`

提交一次跑步记录（**核心写入**）。

| 参数 | 位置 | 类型 | 必填 | 来源 |
| --- | --- | --- | --- | --- |
| 全部字段 | body | `entity/UploadFormatEntity` 的字段 | — | `mvi/sport/helper/RunUploadHelper.java:240-390` 逐字段 set |

`entity/UploadFormatEntity` — `entity/UploadFormatEntity.java`（47 个声明字段，其中 `more = true` 有默认值）

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `uuid` | String | 记录 id（与 OBS 对象名一致） |
| `uid` | int | 用户 |
| `startTime` / `stopTime` | long | 起止 |
| `totalTime` / `validTime` | long | 总时长/有效时长 |
| `totalDis` / `validDis` | int | 总里程/有效里程 |
| `totalSteps` | int | 步数 |
| `totalAscent` | int | 爬升 |
| `calorie` | int | 卡路里 |
| `speed` | long | 速度 |
| `avgStepFreq` / `avgPower` | int | 步频/功率 |
| `sportType` | int | 类型（`5` 走 3.5.3） |
| `roomId` / `themeId` / `goalId` | int/Integer | 房间/主题/目标 |
| `selectedUnid` | int | 学校 |
| `longitude` / `latitude` | double | 起点坐标 |
| `address` | String | 地址 |
| `allLocJson` | String | **恒为 `""`**（轨迹不进正文，走 `run_data`） |
| `fivePointJson` | String | 五分点 JSON |
| `segmentJson` | String | 分段 |
| `stepsPerTenSec` / `speedPerTenSec` | List | 每 10 秒采样 |
| `signature` | String | 带盐签名 |
| `originalSign` | String | 无盐签名 |
| `complete` / `isUpload` / `more` / `getPrize` | boolean | 状态位 |
| `status` / `errorCode` / `policy` / `faceCheck` | int | 状态位 |
| `unCompleteReason` | int | 未完成原因 |
| `unauthorized` / `useMobilityTools` | int | 作弊/代跑标记 |
| `selDistance` / `selRunTime` / `minSteps` / `maxRunTime` | int | 目标参数 |
| `prizeName` | String | 奖励名 |
| `recordUrl` | String | 轨迹 URL |
| `geeToken` | String | 验证码令牌 |

签名（`docs/17` §2.4）：
- `originalSign = MD5(排序串)`，**无 salt**
- `signature = MD5(排序串 + salt)`

响应实体：`GetDrawChanceBean`（Java 侧泛型，`CommonServer.java:602`）。错误码 `10304` = 重复上传。

**证据等级**：`static`（**body 键名即字段名，属高置信推断**）。**证据**：`net/CommonServer.java:600-604`；`RunUploadHelper.java:240-390`；`docs/17` §2.5。

> ⚠️ `docs/17` §2.5 与 `docs/17` §4 都点明了：`UploadFormatEntity` 的 **JSON 键名是 unconfirmed**。类里没有 `@SerializedName`，所以键名 = 字段名是 Gson 默认行为，但服务端是否接受这套键名没验证过。

#### 3.5.3 `POST api/v68/indoor/save/record`

室内跑（`sportType == 5`）分流到这里，字段集同 3.5.2。响应 `GetDrawChanceBean`。**证据等级**：`static`。**证据**：`net/CommonServer.java:596-600`；`docs/17` §2.5。

#### 3.5.4 `POST api/runnings/upload/originalSign`

签名兜底上报。

| 参数 | 位置 | 类型 | 必填 | 来源 |
| --- | --- | --- | --- | --- |
| `uuid` | body | string | 是 | `CommonApiManager$getUploadSing$1.java:46` |
| `originalSign` | body | string | 是 | 同上 |

响应实体：`String`。**证据等级**：`static`。**证据**：`net/CommonServer.java:718-722`；`CommonApiManager.java:734`；`CommonApiManager$getUploadSing$1.java:46`。

> ⚠️ **命名陷阱**：传进去的 `originalSign` 实际是本地重算的 `signature`（**带盐**值）。字段名叫无盐，值是带盐。按代码为准（`docs/17` §2.4）。

#### 3.5.5 `POST api/v1/obs/error`

OBS 上传失败上报。响应 `String`。**证据等级**：`static`。**证据**：`net/CommonServer.java:714-718`。

#### 3.5.6 `POST api/runnings/photos/v70320/save`

跑步照片批量保存。响应 `String`。**证据等级**：`static`。**证据**：`net/CommonServer.java:762-766`。

#### 3.5.7 `POST api/v70100/run/calendar/add`

跑步日历打卡（写操作）。

| 参数 | 位置 | 类型 | 必填 | 来源 |
| --- | --- | --- | --- | --- |
| body | body | `RunCalendarAddReqModel` 序列化 | 是 | `CommonApiManager$addRunCalendar$1.java:44-47`（`Gson` 转 JSON，`application/json;charset=utf-8`） |

响应实体：`String`。**证据等级**：`static`。**证据**：`net/CommonServer.java:149`。

### 3.6 其他

#### 3.6.1 `POST api/run/goals/v70260/query`

跑步目标查询。

| 参数 | 位置 | 类型 | 必填 | 来源 |
| --- | --- | --- | --- | --- |
| `runType` | body | int | 是 | `CommonApiManager$queryRunGoals$1.java:47`（`RunGoalsModelsKt.OooO0O0(runType)` 映射） |

响应实体：`entity/run/RunGoalsQueryResModel`：`goals`(`List<RunGoalsTypeOptionsModel>`) + `lastGoals`(`RunGoalsLastModel`)。**证据等级**：`static`。**证据**：`net/CommonServer.java:742-746`；`CommonApiManager$queryRunGoals$1.java:47-51`。

#### 3.6.2 `POST api/run/goals/v70250/save`

跑步目标保存（写操作）。

| 参数 | 位置 | 类型 | 必填 | 来源 |
| --- | --- | --- | --- | --- |
| `runType` | body | int | 是 | `CommonApiManager$saveRunGoals$1.java:50` |
| `goalsType` | body | int | 是 | 同上 |
| `goalsValue` | body | int | 是 | 同上 |

响应实体：`Integer`。**证据等级**：`static`。**证据**：`net/CommonServer.java:758-762`。

#### 3.6.3 `POST api/v670/runnings/hardware/antCheating/details`

反作弊详情（跑步记录里「为什么判无效」的解释）。

| 参数 | 位置 | 类型 | 必填 | 来源 |
| --- | --- | --- | --- | --- |
| body | body | opaque | — | 字段未展开 |

响应实体：`entity/AntCheatingDetailsEntity`：`config`(String) + `list`(`List<CheatingDetailsEntity>`)。**证据等级**：`static`。**证据**：`net/CommonServer.java:754-758`。

#### 3.6.4 `POST api/v77/home/page`

首页聚合（跑量、学期、跑模式、学校信息一把返回）。无参数，但 **body 必须显式给 `{}`**：body 为 null 时 OkHttp 抛 `IllegalArgumentException: method POST must have a request body`（第一次探针就撞了，见 `analysis/api/probe-out/20261030-055732/04-p12-home-page.http.txt`）。

响应实体：`entity/HomePageInfo` — `entity/HomePageInfo.java`（12 字段）。

**实测字段表（2026-10-30 真实账号，findings §12）**：

| 顶层字段 | 线上结构 | 关键点 |
| --- | --- | --- |
| `semesterInfoModel` | 12 字段 | `semesterGoal` **float 米** = 100000.0，`goalMethod`=0，`morningSemesterGoal` float，`daysGoalStandardMeter` float |
| `schoolInfoModel` | `name`(string)、`members`(int)、`schoolPicUrls`(array)、`adPositionPlatform`(string) | `members`/`adPositionPlatform` 实体里没有 |
| `runModeModel` / `morningRunModeModel` | `freedomRunCalculate`(bool) | — |
| `runModel` | 9 字段 | `totalDis`/`validTotalDis`/`morningTotalDis`/`morningValidTotalDis` 是 **float 公里**（6.168），其余 int |
| `semesterInfo` | array[20] of `{sid, sname, startDate, endDate}` | `startDate`/`endDate` 是 epoch ms |
| `configModel` | 17 字段 | 广告位 / 浮窗 / 入口图，全部按实体顺序 |
| `todayRunner` | `number`(int)、`avatarUrls`(array[string]) | — |
| `shouldSign` / `openDiana` / `showFreeRunEnableSwitch` | bool | — |
| `isSigned` | **int** | 不是 bool |

**证据等级**：`confirmed`。**证据**：`net/CommonServer.java:372-376`；实测 `analysis/findings/2026-10-30-live-probe.md` §12，原文 `analysis/api/probe-out/20261030-055827/01-p12-home-page.http.txt`（HTTP 200 / 10000）。

> ✅ 这条实测后**升级为学期目标的唯一可靠来源**：`semesterInfoModel.semesterGoal` 在 3.4.1 里是 0（假值），只有这里是 100000.0（float 米）。 ⚠️ 单位陷阱：`runModel.totalDis` 是**公里**（6.168）， `recordssummary/semester.semesterDis` 是**米**（6168）——同名不同单位，别混用。

#### 3.6.5 `POST api/v70100/run/data/index`

跑步首页数据索引。响应 `HomeDataIndexBean`。**证据等级**：`static`。**证据**：`net/CommonServer.java:571-575`。

#### 3.6.6 `GET api/v70100/run/getHistoryConfig`

跑步记录页配置。响应 `List<RunHistoryConfig>`。**证据等级**：`static`。**证据**：`net/CommonServer.java:579-583`。

#### 3.6.7 `POST api/v44/runnings/personalSemesterCompleted`

单学期完成情况。响应 `RunCompleteInfoBean`。**证据等级**：`static`。**证据**：`net/CommonServer.java:567-571`。

#### 3.6.8 `GET api/v1/runnings/getUserScore`

学期成绩/分数。

| 参数 | 位置 | 类型 | 必填 | 来源 |
| --- | --- | --- | --- | --- |
| `sid` | query | string | 是 | `CommonServer.java:724`（`@Query("sid")`，**注意是 String 不是 int**） |

响应实体：`NoticeSemesterBean`。**证据等级**：`static`。**证据**：`net/CommonServer.java:722-726`。

### 3.7 外围端点索引（社区 / 活动 / 消息 / 话题 / 收货地址等）

全部 89 条按 catalog 的 `doc_section` 分布：**65 条**列在下表（全部 `static`，`doc_section = §3.7`）； **21 条**落在 §3.x 的 `####` 正文小节（20 个分节，§3.4.6 的两条共用一节）； **3 条**（`campusZoneList` / `destinationRun` / `five/points`）落在 §4.1–§4.3。65 + 21 + 3 = 89。下表之后另列 **4 条**没有独立分节、等级也不是 `static` 的端点（`v70320/get_one_record` 已并入 §3.4.6 说明，另 3 条即 §4.1–§4.3）。逐条定义见 `analysis/api/endpoint-catalog.json`，本文不重复展开字段——**这些都不在「个人信息 + 老师 + 定点跑 + 跑步记录」的实现范围内**，列在这里只为把目录闭合。

> 注：本组 `static` 条目在 catalog 里的 `confidence` 也是 `static`（2026-10-30 统一轴之后），不再存在「catalog 说 confirmed、本文说 static」的分裂。表里只有 `message` 的 9 条含 `allUnreadNum`（见 §3.2.7），其余 `message` 8 条不在本轮范围内。

| category | 条数 | 路径（catalog `id` 可查） | 证据等级 |
| --- | --- | --- | --- |
| `comment` | 6 | `/api/comment/v70300/delete`、`/like`、`/v70320/list`、`/v70320/sub/list`、`/v70370/quickComment/list`、`/track` | `static` |
| `community` | 12 | `/api/v70300/community/dynamic/*`、`/api/v70370/community/dynamic/report`、`/api/v70390/community/dynamic/publish` | `static` |
| `event` | 14 | `/api/competition/*`（9 条）、`/api/pay/v70310/app`、`/api/v70310/competition/finishPrize*`（3 条）、`/api/v70370/user/award/honorWall` | `static` |
| `message` | 8 | `/api/v70300/message/{commentList,creatorList,followList,likeList,systemList,unreadSummary}`、`/api/v70310/message/competitionList`、`/api/v70370/message/sportMeetList`。另有 `allUnreadNum` 见 §3.2.7 | `static` |
| `resource` | 1 | `/api/v70340/resource/slot/list` | `static` |
| `running`（社区侧） | 1 | `/api/v70380/community/dynamic/running/record`（body `{pageNum, pageSize:40}`） | `static` |
| `share` | 1 | `/api/v70390/shareTemplate/list` | `static` |
| `shipping` | 6 | `/api/v70310/user/deliveryAddress/*` | `static` |
| `topic` | 6 | `/api/topic/v70300/choose/list`、`/api/topic/v70320/random/list`、`/api/topic/v70380/*`、`/api/v70380/topic/{details,status}` | `static` |
| `user`（社交） | 10 | `/api/user/interest/*`(4)、`/api/user/mention/*`(2)、`/api/v4/upload/image/2`、`/api/v70300/user/isUserBanned`、`/api/v70370/user/block/*`(2)。`homePageBaseUserInfo` / `homePageExtendedInfo` 各另有正文小节（§3.2.2 / §3.2.3），不计入本表 | `static` |

上表合计 65 条。另有 4 条没有正文分节、等级也不是 `static`：

| 端点 | catalog `confidence` | 说明 |
| --- | --- | --- |
| `POST /api/v70320/runnings/get_one_record` | `confirmed` | 与 Dart 侧 `api/v70260/runnings/get_one_record` 是同一资源的两代路径，正文合并写在 §3.4.6（Java 侧 `v70320` 已实测 200/10000） |
| `POST /api/v560/running/campusZoneList` | `absent` | 404，详见 §4.1 |
| `POST /api/v560/get/destinationRun/points` | `absent` | 带鉴权复现 404 + 8 变体全 404，详见 §4.2 |
| `POST /api/v560/{roomId}/get/five/points` | `business-error` | 路由与鉴权都通，`roomId` 喂校区 id 得 10601、喂 `1` 得 -10000；仍是 App 内死代码（§0.5、§4.3） |

**统一注意**：这些端点的 `domain` 大多是 `discovery`（`https://discovery.gxapp.iydsj.com`）， catalog 每条都有 `evidence.native_gateway.resolved_url` 给出解析后的完整 URL。

---

## 4. 已确认不存在 / 是死代码的端点

这三条在 catalog 里都有条目，但**都不该实现**。

### 4.1 `POST api/v560/running/campusZoneList` —— 路由不存在 + 死代码（`absent`）

- **路由**：`404`，响应体 `{"status":404,"message":"No message available","path":"/api/v560/running/campusZoneList"}`，与故意伪造的 `/api/v99999/does/not/exist` **逐字节同构**。GET 与 POST 都试过。**已定论（2026-10-30）：路由不存在**——两轮独立观测均为 404（探针轮 POST/GET 双 404， `2026-10-30-endpoint-probe.md` §3；客户端 live 验收构建同轮的 404 响应体与路径回显完全一致， `2026-10-30-client-live-e2e.md` §7）；catalog 里这条标 `confidence: "absent"`（条目保留，不删除）。**替代入口是 `GET api/v61101/campus/zonelist?unid=`，已 confirmed**（§3.2.5，带鉴权轮 200/10000 见 `2026-10-30-run-points-probe-authed.md` §B.1 g1；注意它只有校区名与 id，没有多边形，多边形仍走 §3.4.8 `getGeoFenceForRun`）。
- **死代码**：`CommonApiManager.OooOooo`（`net/CommonApiManager.java:176`）在 manager 之外的**零调用点**。
- **反证**：不是「整个 v560 没部署」——`/api/v560/get/1/distance/2` 和 `/api/v560/1/get/five/points` 都返回 401（存在）。
- **替代方案**：**两条都已实测 confirmed**——校区列表用 §3.2.5 `GET api/v61101/campus/zonelist`（4 条），跑区多边形用 §3.4.8 `POST api/v1/getGeoFenceForRun`（37 个点的多边形）。注意 `zonelist` **没有**多边形字段，只能替代「校区列表」那一半。
- **证据**：`docs/16` §2.1、§0.5。

**「不是 host 写错、不是走别的通道」的四条反证链**（原始证据见 `docs/16-endpoint-coverage.md` §2.1 L263-268 与 `analysis/findings/2026-10-30-endpoint-probe.md`）：① **不是 host 写错**——401 响应里的 `path` 字段与请求路径逐字符一致，说明请求确实进了鉴权过滤器，同一时刻同一 header 集只有路径不同，差异只能来自路由表；② **不是走 discovery/datapoint 通道**——`CommonApiManager$getCampusZoneList$1` 调的是 `CommonServerManager.INSTANCE.getCommonServer()`，即 run host，没有第二条通道；③ **Flutter 侧没有替代**——manager 方法 `CommonApiManager.java:176` 在 manager 之外零调用点，entity 包里也没有 `NearBySchoolBean`，是前后端双死代码；④ 加上「不是整个 v560 没部署」（同命名空间另外两条 `/api/v560/...` 返回 401），四条合起来把差异钉死在具体路径的路由表上。`404` 原始回显 `{"timestamp":1793303493830,"status":404,"error":"Not Found","message":"No message available","path":"/api/v560/running/campusZoneList"}`（原始证据见 `docs/16-endpoint-coverage.md` §2.1 L257-261）。

**同轮 host / 状态码对照矩阵**（原始证据见 `docs/16-endpoint-coverage.md` §2.1 L270-282，完整表在 `analysis/findings/2026-10-30-endpoint-probe.md`）：`run` 域 `campusZoneList` POST/GET 均 404、`destinationRun/points` POST 404、`get/1/distance/2` POST 401、`1/get/five/points` POST 401、`campus/zonelist?unid=1` GET 401、`getGeoFenceForRun` POST 401、伪造路径 `/api/v99999/does/not/exist` POST 404 作对照，`discovery` 域 `message/allUnreadNum` GET 未测（探针 base URL 固定 run 域，见 §3.2.7）。404 与伪造路径 `error/message` 完全同构，401 有 `path` 回显——这就是「404 来自路由层、401 来自鉴权层」的判据。

### 4.2 `POST api/v560/get/destinationRun/points` —— 路由不存在（`absent`）

> 2026-10-30 已定论两次：未鉴权一轮（8 个路径变体全 404、同轮对照路由 401、伪造路径 404 逐字段同形）+ 带真 token / 真 `sign` 一轮（仍 404，而同轮 g0/g1/g2/g3/k2/k3 全 200）。**不是鉴权、不是缺 `sign`、不是写法。**

- **路由**：`404`，与伪造路径逐字段同形（只有 `path` 不同）。
- **可达但必失败**：`CommonApiManager$requestFivePoint$1.java:88-119` 是唯一调用者。`type==1` → 死分支； `type==2` → `requestFivePoint(1, distance)`（即 3.4.7）；**`type ∉ {1,2}` 落到 `getFileEndPoint`**（`:106`）。定点跑 `RunEndStartViewModel.java:53` **确实传 `3`**，所以这条分支客户端真的会走，**且没有回退**—— 失败就是 `"获取终点失败"`。
- **含义**：定点跑在本服务端**做不了**。而且服务端当前**根本不下发 `policy=2`** （`runModePolicy` 扫 `runMode 0–9` 只回 `{0,1}`、`runAreaModels` 恒 `null`），模式下发与路由存在性两条路都堵死。
- **证据**：`docs/16` §2.2；`analysis/findings/2026-10-30-run-points-probe.md` §4； `analysis/findings/2026-10-30-run-points-probe-authed.md` §B.2/§C.2/§D。

**同轮 host / 状态码与原始响应对照**（原始证据见 `docs/16-endpoint-coverage.md` §2.1 L268-280、§2.2 L286-294 与 §2.3 L291）：第一条 404 轮未鉴权跑 8 个路径变体全 404，同轮对照路由（`get/1/distance/2`、`1/get/five/points`）401、伪造路径 404 逐字段同形；第二条带真 token + 真 `sign` 复测仍 404，而同轮 g0/g1/g2/g3/k2/k3 全 200；再用 §4.1 的同轮矩阵（只有 `path` 不同）即可排除鉴权、`sign`、写法三类因素。原始响应体 `{"timestamp":…,"status":404,"error":"Not Found","message":"No message available","path":"/api/v560/get/destinationRun/points"}` 与 §4.1 的 `campusZoneList` 404 及伪造路径同构（原始证据见 `docs/16-endpoint-coverage.md` §2.2 L286-295）。

### 4.3 `POST api/v560/{roomId}/get/five/points` —— 路由存在、业务层拒绝 + 死代码（`business-error`）

- **路由**：`401`（未鉴权时）→ 真实会话下 `200` + 业务码拒绝： `roomId=18402`（校区 id，不是房间 id）→ **10601「获取跑步点位出错」**；`roomId=1` → **-10000 ERROR "Source must not be null"**（服务端 NPE）。**只有真实房间赛房间 id 才有意义。**
- **死代码**：`CommonApiManager$getDueRunFivePoint$1`（`CommonApiManager.kt:464`）**从未被实例化**；全树只有它自己的 `create()`。
- **命中率警告**：如果你实现了这条并在 `type==2` 时调它，**行为会和官方不同**—— 官方在 `type==2` 走的是 3.4.7。
- **证据**：`docs/16` §0.5；`analysis/findings/2026-10-30-run-points-probe-authed.md` §B.1（k6/k7）。

### 4.4 其他「写了但没东西」的路径

| 路径 | 现象 | 证据 |
| --- | --- | --- |
| `api/v740…` | 全仓库（dex + catalog + 文档）**0 命中**。任务书里出现过，不存在 | `docs/16` §0.3 |
| `api/v41/users` | 同一个路径在 `CommonServer.java:277` 与 `:281` 出现两次（两个重载）。**不是两条端点** | `net/CommonServer.java:275-283` |
| `api/v47/email/sendCode` | 同上，`:173` 与 `:445` 重复（两个重载） | `net/CommonServer.java` |

---

## 5. 客户端实现建议

### 5.1 够用的最小集

要覆盖「个人信息 + 老师信息 + 定点跑 + 跑步记录」，按依赖顺序实现。「状态」列是 **2026-10-30 真实账号实测后**的结论：

| 步骤 | 端点 | 小节 | 依赖 | 状态 | 失败后果 |
| --- | --- | --- | --- | --- | --- |
| 1 | `GET api/v70390/user/info` | 3.2.1 | 已登录 token | ✅ confirmed | 回退 3.2.2；再失败则个人信息页空 |
| 2 | `GET api/v76/user/homePageBaseUserInfo?uid=<uid>` | 3.2.2 | `uid` | ✅ confirmed | 同上 |
| 3 | `GET api/v69/student/get/class` | 3.3.1 | 已绑定班级 | ✅ confirmed（但是全校目录） | 老师卡片空 / 显示成别人的班 |
| 4 | `POST api/v41/running/getPersonalSemesterInfo` | 3.4.1 | — | ✅ confirmed（**目标值不可用**） | 只能显示学期名与已跑里程 |
| 4b | `POST api/v77/home/page` | 3.6.4 | body `{}` | ✅ confirmed | **学期目标只能从这里拿**（100000.0 米） |
| 5 | `POST api/v55/runnings/recordssummary/semester` | 3.4.2 | 当前 `sid`（**不能传 0**） | ✅ confirmed | 学期汇总卡空 |
| 6 | `POST api/v70230/runnings/records` | 3.4.5 | `pageNum/pageSize/sid/type` | ✅ confirmed | 记录列表空 |
| 7 | `POST api/v70320/runnings/get_one_record` | 3.4.6 | `uuid`/`rrid`/`calculateBadge` 三字段（详情契约，见 §3.4.6） | ✅ confirmed | 详情页空 |
| 8a | `GET api/v61101/campus/zonelist?unid=` | 3.2.5 | `unid` | ✅ confirmed | 校区列表空 |
| 8b | `POST api/v1/getGeoFenceForRun` | 3.4.8 | body `{"geoFenceUpdateTime":0}` | ✅ confirmed | 拿不到跑区多边形 |
| 9 | `POST api/v560/get/{key}/distance/{distance}` | 3.4.7 | 正确 `sign`（离线可算；无需跑步会话） | ✅ 可用（catalog 记 `business-error`：`sign` 正确时 200/10000，`sign=""` 或与 path 不匹配时 10137） | 拿不到五个点，无法起跑 |

**已经够用了的**：个人信息（1/2）、校区与围栏（8a/8b）、跑步记录列表与详情（6/7）、学期信息与目标（4b）、学期汇总（5，前提是传对 `sid`）。这 10 条都是 200/10000，字段表和单位都有服务端真值，可以照着写 parser。（第 9 行 `distance/{d}` 不在 `confirmed` 的 10 条里： catalog 记 `business-error`，只有 `sign` 正确时才 200/10000。）

**还缺的**：
- `v560/get/{key}/distance/{distance}` —— **参数已全部实测**。只需要 `sign` 正确（离线可算、与 path 绑定），其余六字段空着也行：真 `sign` 下 200/10000 返回 5 个点（`runAreaId=0`/`-1`、`uuid=""`、`runec=""` 均无影响）。响应形状见 §3.4.7（`pointsResModels[]`）。注意**同一账号 5 分钟内最多取 3 次点**，第 4 次 `10603`。
- `v70300/message/allUnreadNum` —— **跨域未测**。生产路径在 discovery 域，现有的 `EndpointProbe` 打不到；run 域同路径的 200/10000 不能当证据。
- `v70260/runnings/get_one_record`（Dart 侧那条）—— 未测，只测了 Java 侧 `v70320`。

**前置条件（无法绕过）**：§2.3 的 `headerSign`。没有易盾白盒，上面**一条都发不出去**。可行的工程形态只有两种：
1. 客户端内嵌易盾 SDK（`libnetease*.so` + 授权文件），自己生成 `headerSign`；
2. 在已登录的官方 App 进程内做 hook/代理，复用它的 `SecretUtils`。

`client/` 现有实现走的是第 1 种方向（`SecureHeadersInterceptor`）——**2026-10-30 已实测打通**： `EndpointProbe` 用同一套生产拦截器栈发出了 16 个 case，全部到达业务层（200）。

### 5.2 缺什么、后果是什么

| 缺口 | 后果 | 兜底 |
| --- | --- | --- |
| `v560/get/{key}/distance/{distance}` 缺跑步会话参数（`runAreaId`/`runec`/`sign`） | 离线调只得到 **10137 请求不合法**，拿不到五个点 | 必须真的进入一次跑步会话；在此之前不要做「起跑」流程 |
| `message/allUnreadNum` 跨域未测 | 未读数卡片要么空要么猜 | 不显示未读数，或只在 run 域返回的路由存在性上做降级 |
| `semesterGoal` 两处不一致（3.4.1=0，home/page=100000.0） | 拿错源进度条恒为 0 | **只用 home/page 的 `semesterInfoModel.semesterGoal`**（float 米） |
| `recordssummary` 的 `semesterCount` 恒为 0 | 「本学期跑了几次」显示 0 | 次数以 `runnings/records` 的条数为准 |
| `totalDis`/`validDis`/`selDistance` 是 **float** | 用 int 字段接会丢精度或抛异常 | 一律用 double/float 接 |
| `uid`/`campusId` 是 **string** | 当 int 用会解析失败 | 用 String 接，需要时再转 |
| `get/class` 是全校目录（36 个老师全 `myTeacher=false`） | 老师卡片显示成别人的班 | 只用 `myTeacher=true` 的项；一个都没有就不渲染 |
| `TeaClassResModel` 的 `startTime`/`endTime`/`systemTime` 会是 null | 用 `long` 基本类型拿到 0 或 NPE | 用 `Long?` |
| `choose/class` body 字段名无依据 | 选课写操作可能 silently 无效 | **不实现写操作** |
| `TeaClassResModel` 无院系/职称/评分 | 老师详情页信息不全 | 只显示 `teacherName` + 班级名 |
| `UserHomePageExtendedInfo` 无 Java 实体 | 扩展统计只能按 Dart mock 键猜 | 用 `v76` 的 9 个字段，扩展统计不做 |
| 定点跑在本服务端跑不了（不下发 `policy=2` + 路由 404） | 「目的地跑」不能用 | 只实现随机/顺序链（3.4.7）；`policy==2` 直接显示服务端 `message` |

### 5.3 建议的实现顺序（如果只能做一件事）

先做 **§5.1 步骤 1–3 + 6 + 7**：个人信息、老师、记录列表、记录详情。这四条都已 **confirmed**，字段表都是真值（9/52/36×5/19/53 个 key），错了也容易定位。学期目标必须走 §3.6.4 `home/page`，不要用 §3.4.1。**不要先做起跑**（3.4.7 的 `sign` 已能离线算、接口已 confirmed；起跑前真正缺的是「拿什么坐标」与「跑完/上传链」两件事，见 §5.2），也**不要先做轨迹上传**（3.5.2，47 个字段 + 两套签名 + OBS 两步上传，任何一个键错都是 `10304` 或静默失败）。

---

## 6. 附录：`curl` 复现示例

**只给占位符，不含任何真实账号 / 密码 / token。** 下面前两条是**未登录的路由探测**（可以真跑，不涉及凭据）；第三条是完整鉴权请求的**形状模板**，其中 `headerSign` 无法用 curl 生成（§2.3），给出它只是为了说明报文长什么样。

### 6.1 路由存在性探测（不需要凭据，可以真跑）

```bash
# 路由存在 -> 500，响应体回显 path（参数校验先于鉴权）
curl -s 'https://run.gxapp.iydsj.com/api/v70390/user/info'
# {"status":500,"exception":"...ClientParameterException","message":"版本号格式错误!","path":"/api/v70390/user/info"}

# 路由存在 -> 500，同上
curl -s -X POST 'https://run.gxapp.iydsj.com/api/v41/running/getPersonalSemesterInfo' \
  -H 'Content-Type: application/json' -d '{"sid":0}'

# 路由存在 -> 401（鉴权先于参数校验）
curl -s -o /dev/null -w '%{http_code}\n' \
  -X POST 'https://run.gxapp.iydsj.com/api/v560/get/1/distance/2' \
  -H 'Content-Type: application/json' -d '{}'          # => 401

# 路由不存在 -> 404，与伪造路径同构
curl -s -X POST 'https://run.gxapp.iydsj.com/api/v560/running/campusZoneList' \
  -H 'Content-Type: application/json' -d '{}'
# {"status":404,"message":"No message available","path":"/api/v560/running/campusZoneList"}

# 伪造对照组
curl -s 'https://run.gxapp.iydsj.com/api/v99999/does/not/exist'
# {"status":404,"message":"No message available","path":"/api/v99999/does/not/exist"}
```

判定规则：**`401` 或 `500` + path 回显 = 路由存在；`404` + `"No message available"` = 不存在。**

### 6.1b 已实测成功响应的请求形状（占位符，`headerSign` 仍不可用 curl 生成）

下面是 2026-10-30 真正跑通的那几条的**形状**（全部用 `<uid>` / `<unid>` / `<sid>` / `<rrid>` 占位，不含任何真实值）。它们必须带 §6.2 那套完整鉴权头，`<encrypted-body>` 是易盾通道 0 密文；**没有白盒 SDK 就不能用 curl 直接跑**，这里只是把「客户端该怎么发」写死：

```bash
# 1) 个人信息（9 字段）— query 里的 uid 是整数形字符串，服务端接受
curl -s 'https://run.gxapp.iydsj.com/api/v76/user/homePageBaseUserInfo?uid=<uid>' \
  -H "uid: <uid>" -H "token: <token>" -H "tokenSign: <md5-hex>" \
  -H "timeStamp: <ts-ms>" -H "nonce: <uuid-v4>" -H "headerSign: <netease-whitebox-cipher>"
# => {"error":10000,"message":"成功","data":{"gender":…,"name":…,"uid":"<uid>",…}}

# 2) 完整个人信息（52 字段，token 恒为 null）
curl -s 'https://run.gxapp.iydsj.com/api/v70390/user/info' \
  -H "uid: <uid>" -H "token: <token>" -H "tokenSign: <md5-hex>" \
  -H "timeStamp: <ts-ms>" -H "nonce: <uuid-v4>" -H "headerSign: <netease-whitebox-cipher>"

# 3) 老师/班级（全校目录，36 个 myTeacher=false）
curl -s 'https://run.gxapp.iydsj.com/api/v69/student/get/class' \
  -H "uid: <uid>" -H "token: <token>" -H "tokenSign: <md5-hex>" \
  -H "timeStamp: <ts-ms>" -H "nonce: <uuid-v4>" -H "headerSign: <netease-whitebox-cipher>"

# 4) 跑步记录列表
curl -s -X POST 'https://run.gxapp.iydsj.com/api/v70230/runnings/records' \
  -H 'Content-Type: application/json' \
  -H "uid: <uid>" -H "token: <token>" -H "tokenSign: <md5-hex>" \
  -H "timeStamp: <ts-ms>" -H "nonce: <uuid-v4>" -H "headerSign: <netease-whitebox-cipher>" \
  --data-binary '<encrypted-body of {"pageNum":1,"pageSize":20,"sid":0,"type":1}>'

# 5) 记录详情（契约三字段 uuid/rrid/calculateBadge；只发 rrid 的 200 样本走的是 requestRunCompleteDialogInfo 弹窗分支）
curl -s -X POST 'https://run.gxapp.iydsj.com/api/v70320/runnings/get_one_record' \
  -H 'Content-Type: application/json' \
  -H "uid: <uid>" -H "token: <token>" -H "tokenSign: <md5-hex>" \
  -H "timeStamp: <ts-ms>" -H "nonce: <uuid-v4>" -H "headerSign: <netease-whitebox-cipher>" \
  --data-binary '<encrypted-body of {"uuid":"<uuid>","rrid":<rrid>,"calculateBadge":false}>'

# 6) 学期汇总 — sid 必须是当前学期（值来自 get/class 或 home/page），传 0 会得到全零对象
curl -s -X POST 'https://run.gxapp.iydsj.com/api/v55/runnings/recordssummary/semester' \
  -H 'Content-Type: application/json' \
  -H "uid: <uid>" -H "token: <token>" -H "tokenSign: <md5-hex>" \
  -H "timeStamp: <ts-ms>" -H "nonce: <uuid-v4>" -H "headerSign: <netease-whitebox-cipher>" \
  --data-binary '<encrypted-body of {"sid":<sid>}>'

# 7) 首页聚合 — body 必须显式 {}（body 为 null 时 OkHttp 直接抛异常）
curl -s -X POST 'https://run.gxapp.iydsj.com/api/v77/home/page' \
  -H 'Content-Type: application/json' \
  -H "uid: <uid>" -H "token: <token>" -H "tokenSign: <md5-hex>" \
  -H "timeStamp: <ts-ms>" -H "nonce: <uuid-v4>" -H "headerSign: <netease-whitebox-cipher>" \
  --data-binary '<encrypted-body of {}>'

# 8) 校区列表
curl -s 'https://run.gxapp.iydsj.com/api/v61101/campus/zonelist?unid=<unid>' \
  -H "uid: <uid>" -H "token: <token>" -H "tokenSign: <md5-hex>" \
  -H "timeStamp: <ts-ms>" -H "nonce: <uuid-v4>" -H "headerSign: <netease-whitebox-cipher>"

# 9) 电子围栏（0 = 全量）
curl -s -X POST 'https://run.gxapp.iydsj.com/api/v1/getGeoFenceForRun' \
  -H 'Content-Type: application/json' \
  -H "uid: <uid>" -H "token: <token>" -H "tokenSign: <md5-hex>" \
  -H "timeStamp: <ts-ms>" -H "nonce: <uuid-v4>" -H "headerSign: <netease-whitebox-cipher>" \
  --data-binary '<encrypted-body of {"geoFenceUpdateTime":0}>'

# 10) 五分点 — 离线只能拿到 10137，必须在跑步会话内
curl -s -X POST 'https://run.gxapp.iydsj.com/api/v560/get/1/distance/<distance>' \
  -H 'Content-Type: application/json' \
  -H "uid: <uid>" -H "token: <token>" -H "tokenSign: <md5-hex>" \
  -H "timeStamp: <ts-ms>" -H "nonce: <uuid-v4>" -H "headerSign: <netease-whitebox-cipher>" \
  --data-binary '<encrypted-body of {"longitude":<lng>,"latitude":<lat>,"selectedUnid":<unid>,"uuid":"<run-uuid>","runec":"<runec>","runAreaId":<runAreaId>,"sign":"<md5>"}>'
# => {"error":10137,"message":"请求不合法","data":null}
```

### 6.2 完整鉴权请求的形状模板（不可直接跑）

```bash
TS=$(date +%s000)
# tokenSign = md5("timeStamp=${TS}&token=<token>&uid=<uid>" + "2slhe02lsfiwowlcixisla_sls-_slaor")
#            ^ 排序是 timeStamp, token, uid（compareToIgnoreCase 升序，凑巧也是字母序）

curl -s -X POST 'https://run.gxapp.iydsj.com/api/v55/runnings/recordssummary/semester' \
  -H 'Accept: application/json' \
  -H 'Content-Type: application/json' \
  -H 'appVersion: 7.3.93' \
  -H "DeviceId: <device-id>" \
  -H "osVersion: <android-release>" \
  -H "deviceName: <device-model>" \
  -H 'osType: 0' \
  -H 'IMEI: ' \
  -H "logicPixel: <w>x<h>" \
  -H "physicPixel: <w>x<h>" \
  -H 'androidId: ' \
  -H 'blMac: ' \
  -H 'wifiMac: ' \
  -H "cpuModel: <soc>" \
  -H 'isRoot: 0' \
  -H "appUpdateTime: <install-pkg-mtime>" \
  -H "appInstallTime: <first-install-time>" \
  -H "nonce: <uuid-v4>" \
  -H "timeStamp: ${TS}" \
  -H 'CustomDeviceId: ' \
  -H "uid: <uid>" \
  -H "token: <token>" \
  -H "tokenSign: <md5-hex>" \
  -H "headerSign: <netease-whitebox-cipher>" \
  --data-binary '<encrypted-body>'
```

三处占位说明：

| 占位 | 怎么来 |
| --- | --- |
| `<md5-hex>` | §2.2 的算法，本机可算（**这一项 curl 能自己做**） |
| `<encrypted-body>` | 易盾通道 0 加密后的密文，形如 `{"d":…,"h":…,"k":…,"p":"101","t":"0"}` |
| `<headerSign>` | 易盾通道 0 对「除自己外全部头」的 JSON 加密结果。**没有白盒 SDK 生成不出来** |

登录请求额外加一行（`Authorization` 参与 `headerSign` 的输入集合）：

```bash
  -H "Authorization: Basic $(printf '%s' '<username>:<password>' | base64 -w0)"
```

---

## 附：本文与上游文档的关系

| 内容 | 上游文档 |
| --- | --- |
| **真实账号 live probe（10 条 confirmed + 字段差集 + 单位/类型修正）** | `analysis/findings/2026-10-30-live-probe.md`；证据 `analysis/api/probe-out/**/*.http.txt`；机器可读 `analysis/api/live-probe-results.json`；合并结论见 `docs/16` §0.1、§9.0 |
| 端点的存在性判定方法（401/500 vs 404） | `docs/16` §0.2、§1.5 |
| 拦截器链与 `ApiCryptoPolicy` 决策表 | `docs/20` §3.2、§3.3 |
| tokenSign / headerSign 的 native 依据 | `docs/15` |
| 登录契约与失败码 | `docs/14` |
| 易盾通道与 hybrid 传输字节契约 | `docs/21` §2.4、§2.5、§3.5 |
| 坐标、签名算法、OBS 上传 | `docs/17` §2.3、§2.4、§2.5 |
| 实体类的来源（第二个 dex） | `docs/23` |
| 客户端现有实现与未确认项清单 | `docs/22` §3 |
| 全量路径清单（含 Dart 侧 89 条，`confidence` 已与本文实测同步） | `analysis/api/endpoint-catalog.json` |
