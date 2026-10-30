# 2026-10-29 登录契约复原记录

工作区：`/home/shizuku/Repo/sports-world-campus-analysis`。本文记录
`/api/v70100/login` 的证据链、当前失败原因排序和最小修改面；完整契约见
[`docs/14-login-contract.md`](../../docs/14-login-contract.md)。

## 1. 证据基线

- 业务 dex 反编译：`analysis/jadx-business/sources/`。
- 2026-10-29 22:18 真机探针：安装包 SHA-256
  `1a93f9e5c92d7c5d90a3feb9d863ec3c5d7db5519fa740990e746f4d4e62c951`，
  登录 body 默认只有 3 个字段，见
  [`2026-10-29-login-probe.md`](2026-10-29-login-probe.md)。
- 当前 HEAD：`RemoteAuthRepository.kt` 已生成 `uuid` 并调用 `checkGeeUse`；
  `SecureHeadersInterceptor.kt` 已把 `Authorization` 放进签名；
  `ApiEnvelope.kt:31` 已接受 `10000`。22:38 重建的
  `client/build/sdk-out/app-debug-sdk.apk` SHA-256 为
  `1106a47060618a22a1e2a1f6da31905b2d4cbab358abf3da03990f727bb029ed`，
  dex 字符串含 `checkGeeUse`。
- 本轮没有安装/登录测试这个新 APK；也没有读取或打印任何真实账号、密码、token。

**结论先行：`11307` 是旧安装包的直接结果，不是当前 HEAD 源码的契约。**
旧包 body 只有 `loginType/device_model/os_version`；HEAD 已补 `uuid` 和
`checkGeeUse`，但 `checkGeeUse=false` 的 GeeTest 分支仍未实现。

## 2. 动态证据（旧安装包）

设备：Xiaomi `25032RP42C`，Android 17，arm64-v8a；包
`com.campusrun.client.debug`，版本 `0.2.0-live-debug`（versionCode 1）。
探针的 21 个有效变体全部 HTTP 200，全部没有拿到 `token/uid`，也没有写入
`session_store.xml`；详细矩阵见 `2026-10-29-login-probe.md` 的“失败矩阵”。

关键观测：

```text
body = {"loginType":1,"device_model":"...","os_version":"..."}
  -> {"error":11307,"message":"请求参数和期望请求参数不一致，参数不正确","data":null}

body 再加任意非空 uuid（"abc" 或全零 UUID）
  -> {"error":10003,"message":"验证失败","data":null}

body 为明文、不加密
  -> HTTP 200 + 空 body（UI: 服务器返回了空响应）
```

- `headerSign` 的 `hash` / `tree` / `linked` / `lite` / `noauth` 五种签名 map，
  缺 uuid 时全部 `11307`；完整 body 下 `hash` / `lite` / `noauth` 全部 `10003`。
  所以 `headerSign` 已被服务端接受，不是这次参数错误的原因。
- `loginType` 0/1/2/3 在缺 uuid 时全部 `11307`，补 uuid 后全部 `10003`；
  服务端先做统一结构/验证检查。
- `CryptoBody` 明文长度是判断变体是否生效的可靠指标；密文长度会小幅波动
  （同一 68 字节明文复测见过 588 和 608），不要拿密文长度做固定断言。
- 早期 22:18:12 日志的 `SignPayload` 没有 `Authorization`；探针当前 APK 的日志
  已包含 `Authorization: Basic ***`；HEAD 源码也包含。这是构建差异，不是契约差异。

## 3. 静态契约摘要

| 项 | 结论 | 证据 |
| --- | --- | --- |
| 方法 | `POST` | `CommonServer.java:419-427` |
| URL | `https://run.gxapp.iydsj.com/api/v70100/login` | `CommonServerManager.java:58-67` + `@POST("api/v70100/login")` |
| Basic | `Basic base64(UTF8(user:pass))`，无换行 | `CommonApiManager$getLogin$1.java:59-63`、`core/OooOOOO.java:8-15` |
| 登录策略 | 非 NORMAL_URL：body 加密、响应解密、headerSign 加密、完整头 | `net/OooO00o.java:45-60` |
| Body 构造 | `loginType, device_model, os_version[, uuid][, smscode]` | `core/Utils.java:392-408` |
| `loginType` | 手动 1；自动 0 | `LoginViewModel.java:51-52`、`LoginActivity.java:448` |
| `uuid` | 客户端 `UUID.randomUUID()`，每次尝试一个，三处复用 | `LoginViewModel.java:578-583,585-588,335-355`、`Utils.java:652-654` |
| 预检 | `POST /api/v65/security/checkGeeUse`，body `{username,uuid,unid:"",type:2}` | `CommonApiManager$getCodeDialog$1.java:50`、`CommonServer.java:285-288` |
| 验证码 | GeeTest v4，captcha id `3b02ad39bd099fd3a8336d9347a189ab` | `GeeTestHelper.java:188-191,246-249,319-321`、`strings.xml:454` |
| 二次校验 | `POST /api/v70270/security/geevalidate`，body 9 字段 | `Gt4ApiHelper.java:30-43`、`CommonServer.java:805-808` |
| `headerSign` | 全部头的易盾密文；不覆盖自己；登录确实需要 | `CommonEncryptionInterceptor.java:408-418`、`OooO00o.java:45-60` |
| `tokenSign` | 主 REST 路径：`md5("timeStamp=..&token=..&uid=.." + native salt)` | `HttpUtil.java:90-104`、`o00O00O.java:109-110`、`docs/15` |
| 成功码 | 10000 | `RequestManager$sendRequest$1$job$1.java:68-79` |
| 响应 | 先易盾解密，失败回退原文，再解析 `BasicBean` | `CommonEncryptionInterceptor.java:217-255`、`BasicBean.java:12-20` |

`tokenSign` 的 salt 是 `SportJniUtils.getSecretKey(5)` =
`2slhe02lsfiwowlcixisla_sls-_slaor`，不是资源里的
`&wh2016_swcampus`。后者只用于 lite/`api/v76/datacollection/verify` 路径和
native 调用异常时的 fallback。拼接是原样追加 salt，native salt 没有前导 `&`。
未登录时 `token=""`、`uid=-1`，`tokenSign` 直接为空串，所以这个 salt 不影响
本轮 `11307` / `10003`。

## 4. 三个验收问题

### 4.1 `headerSign` 是否参与登录？

**参与，但不是 11307 的原因。**

登录没有 `@ApiCrypto`，`CommonServerManager.NORMAL_URL` 不含登录路径，所以
`net/OooO00o.java:45-60` 返回 `encryptHeaderSign=true`；
`CommonEncryptionInterceptor.java:408-418` 把 `request.headers()` 的 `HashMap`
转成 JSON，经 `SecretUtils.getSecretManager().encryptStringToServer` 加密后作为
`headerSign` 头。它覆盖的是“除 headerSign 以外的全部头”，包括
`Authorization`，不覆盖 body。

HEAD 的 `SecureHeadersInterceptor.kt:71-73` 已把 Retrofit 的 Authorization 放进
headers；旧探针早期日志没有该键只是构建未同步。缺 uuid 时五种签名 map 全部
`11307`，补 uuid 后全部 `10003`，证明 headerSign 已被接受。

### 4.2 Body 字段是否缺失？

**旧安装包缺 `uuid`；HEAD 已补，但官方验证链仍不完整。**

旧包只发 `loginType/device_model/os_version`，服务端 11307。官方
`Utils.OooOo` 在 uuid 非空时会追加 `uuid`（`Utils.java:398-400`），而
`LoginViewModel.requestGt4` 每次先生成 uuid，并在
`checkGeeUse -> geevalidate -> login` 中一直传递
（`LoginViewModel.java:578-583,293-295,335-355`）。所以 `uuid` 在 JSON builder
层看似可选，在登录流程层必填。

密码登录的 `smscode` 传 `""`，`Utils.OooOo` 不写它，故密码 body 不出现
`smscode`。最终明文 body 是：

```json
{"loginType":1,"device_model":"<deviceName>","os_version":"<osVersion>","uuid":"<UUID_V4>"}
```

HEAD `RemoteAuthRepository.kt:60-87` 已生成并发送 uuid；`checkGeeUse=false` 时
`:73-75` 直接返回“需要 GeeTest 验证”，没有 `geevalidate`，这是当前 HEAD 的主要
剩余缺口。

### 4.3 `loginType` 真实取值？

**手动账号密码登录 = 1。**

`LoginViewModel.java:51-52` 定义 `LOGINT_TYPE_AUTO=0`、`LOGINT_TYPE_MANUAL=1`；
登录按钮的点击处理器调用 `LoginActivity.goLogin(1)`（`LoginActivity.java:448`）。
`goLogin` 是 native 方法（`LoginActivity.java:760`），Java 反编译看不到方法体，
所以“按钮最终调用 requestGt4”是 **likely**，但 `loginType=1` 的实参是 confirmed。
`0` 是自动登录常量；`checkGeeUse` 里的 `type=2` 是另一个字段，不要混淆。

## 5. 候选原因排序

### 5.1 confirmed：旧安装包缺 `uuid` -> 11307

- 旧包请求体的默认 body 只有 3 个字段。
- 旧包动态：缺 uuid 返回 11307；加任意非空 uuid 返回 10003。
- 官方：requestGt4 先生成 uuid，login 一定带它。

结论：这是旧安装包 11307 的直接原因。HEAD 已补，重装后应先看是否消失；如果
仍出现，先确认安装包 SHA 是否仍是 `1a93...`；HEAD 的
`RemoteAuthRepository.kt:86` 会无条件补 uuid，`bodyJson` 覆盖也不会去掉它。

### 5.2 likely：uuid 没有官方验证状态 -> 10003

- 官方在 login 前先 `POST /api/v65/security/checkGeeUse`，body 带同一个 uuid。
- 返回 false 时，GeeTest v4 通过后还要 `POST /api/v70270/security/geevalidate`，
  body 仍带同一个 uuid。
- 旧包任意非空 uuid 只把 11307 变成 10003；headerSign 变体不改变 10003。

结论：**likely**。服务端代码未取得，但“官方流程不是只补一个字符串”这一点是
静态确认的；10003 的“验证失败”与“uuid 没有服务端验证状态”一致。

### 5.3 不是：headerSign

五种签名 map 在缺 uuid 时全部 11307，补 uuid 后全部 10003；如果 headerSign 被
网关拒绝，补 uuid 不可能推进到验证阶段。旧构建缺 Authorization 是构建差异，
HEAD 已修；它既不是 11307 的原因，也不是 10003 的充分解释。

### 5.4 低置信：DeviceId 不是官方派生

客户端每安装随机 32 hex（`DeviceIdentity.kt:20-24`），官方 `CacheDataUtils` 从设备
标识派生。它可能影响设备绑定/风控，但设备绑定错误通常走
18001/18002/18003/10504，不是 11307/10003。先不动，观察后续错误码。

### 5.5 已排除 / 不是原因

- `loginType`：1 已由登录按钮调用点确认，不是 0 或 2。
- URL/方法：真机日志与 `@POST` 一致。
- body 加密：旧包密文能解密到验证阶段；明文 body 反而得到空响应。
- 响应解密：10003 JSON 能正常读出。
- `tokenSign` salt：未登录为空串，官方同样为空；native/fallback salt 的差异只在
  登录后显形。

## 6. 最小修改清单

完整版见 `docs/14-login-contract.md` 第 10 节；这里只列改动面：

1. 先确认设备装的是 HEAD 包（SHA `1106...`），不是探针的旧包（`1a93...`）；
   HEAD 已生成 uuid 并调用 `checkGeeUse`。
2. `RemoteAuthRepository`：`checkGeeUse=false` 时接 GeeTest v4，captcha id
   `3b02ad39bd099fd3a8336d9347a189ab`，成功 JSON 取
   `lot_number/captcha_output/pass_token/gen_time`，再调 `geevalidate`。
3. `geevalidate` body 必须带同一个 uuid 和 username；`data` 非空后再 `/login`。
4. 不要用头里的 `nonce` 当登录 uuid；不要持久化或跨尝试复用 uuid。
5. 保持 Authorization 进入 `headerSign` 的 HashMap；HEAD 已做，验证
   `SignPayload` 出现 `"Authorization":"Basic ***"`。
6. `tokenSign` 主路径 salt 切 native `2slhe...`，原样追加，不补 `&`；资源 salt
   只用于 lite/verify/fallback。
7. `ApiEnvelopes` 成功码保留 10000（HEAD 已有）；10003/11307 显示服务端 message；
   18001/18002/18003/18010/18011/10504 走设备绑定/切换 UI。
8. 加密 body 的 media type 改成 null，请求头保持 `Content-Type: application/json`；
   这不是当前阻塞项。

## 7. 测试向量

### 7.1 tokenSign（native salt）

```bash
printf '%s' 'timeStamp=1700000000000&token=abc&uid=123452slhe02lsfiwowlcixisla_sls-_slaor' | md5sum
# e562c357b803321d3641cc02f21bd798
```

旧资源 salt 向量（仅 lite/verify 对照）：

```bash
printf '%s' 'timeStamp=1700000000000&token=abc&uid=12345&wh2016_swcampus' | md5sum
# aa1f7e621b1990a3ac35be4c812fbb8b
```

### 7.2 body 明文

3 字段（旧安装包，实测 11307）：

```json
{"loginType":1,"device_model":"Xiaomi 25032RP42C","os_version":"17"}
```

4 字段（官方密码登录，uuid 必须与预检/geevalidate 相同）：

```json
{"loginType":1,"device_model":"Xiaomi 25032RP42C","os_version":"17","uuid":"00000000-0000-4000-8000-000000000000"}
```

### 7.3 三步请求

```text
1. POST /api/v65/security/checkGeeUse
   {"username":"<ACCOUNT>","uuid":"<UUID>","unid":"","type":2}

2. 仅当上一步 data=false：
   POST /api/v70270/security/geevalidate
   {"lotNumber":"<LOT>","captchaOutput":"<OUT>","passToken":"<PASS>",
    "genTime":"<GEN>","isOffline":false,"osType":0,"businessType":0,
    "uuid":"<UUID>","username":"<ACCOUNT>"}

3. POST /api/v70100/login
   Authorization: Basic base64(UTF8(<ACCOUNT>:<PASSWORD>))
   {"loginType":1,"device_model":"<DEVICE_NAME>","os_version":"<OS_VERSION>","uuid":"<UUID>"}
```

所有三步的 body 都要易盾加密，所有三步都要 `headerSign`；只有第 3 步带
Authorization。没有真实账号时用占位符，不能把真实凭证写进仓库或日志。完整
curl 头集合见 `docs/14-login-contract.md` 第 11 节。

## 8. 仍未确认

- uuid 的服务端 TTL / 一次性语义 / 是否允许重试。
- 10003 的服务端精确分支；目前只能从“跳过官方流程”的对照实验推为 likely。
- 成功响应的 `UserInfo` 完整字段（客户端按 `token`/`uid` 读取，需一次真实成功响应）。
- `LoginActivity.goLogin` / `getLoginPre` 的 native 方法体；`getLoginPre` 与 uuid
  无关是 confirmed（回调只设置 `mFlySdkSuccess`），但按钮到 `requestGt4` 的桥接
  只能标 likely。
- `DeviceId` 官方派生算法；若后续出现 18001/18002/18003 再处理。
- `checkGeeUse=true` 时服务端是否仍要求某些风控字段；代码明确 skip 验证码，
  但服务端实现未取得。
