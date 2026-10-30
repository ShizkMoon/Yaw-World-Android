# `/api/v70100/login` 真实请求契约

日期：2026-10-29。目标：让另一个工程师只读本文就能改客户端，并解释当前
`11307` / `10003` 两类失败。本文不包含真实账号、密码或 token。

证据等级：

- **confirmed**：业务 dex / 资源 / 真机日志直接可见。
- **likely**：静态代码能支持，但服务端实现未取得，不能当成最终结论。
- **unconfirmed**：客户端代码里没有答案，必须抓包或服务端确认。

证据基线（不要把不同构建的日志混在一起）：

- 业务 dex：`analysis/jadx-business/sources/`，行号均指该目录下的反编译输出。
- 原生 salt：`lib/arm64-v8a/libswsport.so` 与 `lib/armeabi-v7a/libswsport.so`，
  见 [`docs/15-native-salt-and-headersign.md`](15-native-salt-and-headersign.md)。
- 2026-10-29 22:18 真机探针：安装包 SHA-256
  `1a93f9e5c92d7c5d90a3feb9d863ec3c5d7db5519fa740990e746f4d4e62c951`，
  登录 body 只有 3 个字段，得到 `11307`；见
  [`analysis/findings/2026-10-29-login-probe.md`](../analysis/findings/2026-10-29-login-probe.md)。
- 当前 HEAD：`RemoteAuthRepository.kt` 已生成 `uuid` 并调用 `checkGeeUse`，
  `SecureHeadersInterceptor.kt` 已把 `Authorization` 放进签名，
  `ApiEnvelope.kt:31` 已接受 `10000`；22:38 重建的
  `client/build/sdk-out/app-debug-sdk.apk` SHA-256 为
  `1106a47060618a22a1e2a1f6da31905b2d4cbab358abf3da03990f727bb029ed`，
  dex 字符串含 `checkGeeUse`。本轮没有安装或登录测试这个新 APK。

因此：`11307` 是旧安装包的直接结果，不是 HEAD 源码的当前契约。改客户端前先
确认设备上装的是哪一个 APK；本文在涉及客户端现状时都会标明“旧安装包”或“HEAD”。

## 0. 结论速览

| 项目 | 真实契约 |
| --- | --- |
| 方法 | `POST` |
| URL | `https://run.gxapp.iydsj.com/api/v70100/login` |
| 认证 | `Authorization: Basic base64(UTF8(username:password))` |
| Body | JSON，整体再做易盾密文加密，不是明文 JSON |
| Body 字段 | `loginType`、`device_model`、`os_version` 必有；密码登录还必须带同一个登录尝试的 `uuid`；`smscode` 仅短信登录使用 |
| `loginType` | 手动账号密码登录为 **1**；自动登录常量为 **0** |
| `headerSign` | **参与登录**，是全部请求头的易盾密文，包含 `Authorization`；它不是 `11307` 的原因 |
| 响应 | 先按易盾密文解密，失败才回退原文；再按 `BasicBean` 解析 |
| 成功码 | **10000**（不是 0） |
| 旧安装包 `11307` | Body 缺 `uuid`；HEAD 源码已补，需重装后复测 |
| 旧安装包 `10003` | 有了非空 `uuid`，但服务端没有该 uuid 的验证状态；HEAD 若 `checkGeeUse=false` 会在本地停下，尚未实现 GeeTest 分支 |

## 1. 方法与 URL

`CommonServer.java:419-427` 定义了两个重载，都是：

```java
@POST("api/v70100/login")
```

`CommonServerManager.java:58-67` 把 `CommonServer` 的 base URL 设为
`https://run.gxapp.iydsj.com`。Retrofit 的相对路径没有前导 `/`，最终 URL 为：

```text
https://run.gxapp.iydsj.com/api/v70100/login
```

规则：base 不带尾斜杠，相对路径不带前导斜杠；不要拼成
`https://run.gxapp.iydsj.com//api/...`。客户端 `ApiClientFactory.kt:35` 会做
`trimEnd('/') + "/"` 归一化，只要最终路径仍是 `api/v70100/login` 就不会改变 URL。

22:18 的旧安装包真机日志确认实际请求就是 `POST
https://run.gxapp.iydsj.com/api/v70100/login`，见
`analysis/findings/2026-10-29-login-probe.md` 的“原始日志摘录”节。HEAD 的
`ConfirmedEndpoints.LOGIN`（`client/.../ConfirmedEndpoints.kt:10`）仍是同一路径。

没有 query 参数。

## 2. Authorization

`CommonApiManager$getLogin$1.java:59-63`：

```java
String strOooO00o = OooOOOO.OooO00o(this.$userName + ":" + this.$password);
String string = "Basic " + strOooO00o;
```

`core/OooOOOO.java:8-15`：

```java
return new String(Base64.encodeBase64(str.getBytes("UTF-8")));
```

因此：

```text
Authorization: Basic base64(UTF-8(userName + ":" + password))
```

- `Basic` 大写 B，后面一个空格。
- 不做 URL encode，不做 MD5，不加换行。
- Apache Commons Codec `encodeBase64` 默认不分块；客户端
  `Base64.NO_WRAP` + UTF-8 与它等价（`RemoteAuthRepository.kt:68-71`）。

`CommonApiManager$getLogin$1.java:64-75` 有两个分支：当前 `UserInfo` 非空时走带
`@Header("Authorization")` 的重载，否则走不带 Authorization 的重载。密码登录的
`LoginViewModel.requestLogin` 直接读取当前用户的 `username` / `psw`
（`LoginViewModel.java:585-588`），所以真实密码流程必然走带 Basic 的重载；不带
Basic 的请求没有地方携带账号密码，不是密码登录。

HEAD 客户端用 `SportsWorldApi.login(@Header("Authorization") authorization: String, ...)`
（`client/.../SportsWorldApi.kt:24-28`）发送同一形状的头；当前安装包是否带该头，
以 `SignPayload` 和 `WireLog` 为准。本文件引用的早期 22:18:12 日志里
`WireLog` 有 Authorization、`SignPayload` 没有；`2026-10-29-login-probe.md`
的当前 APK 日志已经两者都有。HEAD 的 `SecureHeadersInterceptor.kt:71-73`
也已加入，因此不要再把“缺 Authorization”当成当前契约。

## 3. 请求头

登录没有 `@ApiCrypto` 注解，走 URL 兜底策略。`net/OooO00o.java:45-60` 对非
`NORMAL_URL` 返回：

```text
encryptBody=true
decryptResponse=true
encryptHeaderSign=true
liteHeaders=false
```

`CommonServerManager.java:31-52` 的 `NORMAL_URL` 不包含
`api/v70100/login`，所以登录使用完整头集合。

`net/OooO0OO.java:125-149` 先固定加 `Accept`、`Content-Type`、`appVersion`，再在
`liteHeaders=false` 时加 `core/HttpUtil.java:66-126` 的完整集合。

下表 `Header` 列就是官方 `addHeader` / `ArrayMap.put` 里的原始大小写。
`headerSign` 的 JSON key 必须按这个大小写生成；HTTP/2 线上可能把头名转成小写，
但签名明文是 Java 头名，不要跟着线上传输层改。服务端是否对头名大小写不敏感，
静态不可判（**unknown**）。

| Header | 值 / 来源 | 参与 `headerSign` | 说明 |
| --- | --- | --- | --- |
| `Accept` | `application/json` | 是 | `OooO0OO.java:131` |
| `Content-Type` | `application/json` | 是 | 拦截器阶段固定为 `application/json`；官方加密后的 RequestBody media type 为 null，线上保持该值。客户端当前加密后保留 `application/json;charset=utf-8`，线上可能多出 charset，见 7.1 |
| `appVersion` | `7.3.93` | 是 | `CacheDataUtils` 的 `versionName`；当前 APK 资源也是 7.3.93 |
| `osType` | `0` | 是 | Android |
| `DeviceId` | 32 位 hex | 是 | 官方来自设备标识；客户端当前是每安装随机 32 hex，形状对、派生不对 |
| `osVersion` | `Build.VERSION.RELEASE` | 是 | 真机为 `17` |
| `deviceName` | 厂商首字母大写 + 型号 | 是 | `o00oO0o.java:147-171`；真机为 `Xiaomi 25032RP42C` |
| `IMEI` | `""` | 是 | 官方固定空串 |
| `logicPixel` | 逻辑分辨率 | 是 | `宽x高`，真机 `420x750` |
| `physicPixel` | 物理分辨率 | 是 | `宽x高`，真机 `3200x2136` |
| `androidId` | `""` | 是 | 官方固定空串 |
| `blMac` | `""` | 是 | 官方固定空串 |
| `wifiMac` | `""` | 是 | 官方固定空串 |
| `cpuModel` | `Build.SUPPORTED_ABIS[0]` | 是 | 真机 `arm64-v8a` |
| `isRoot` | `"0"` / `"1"` | 是 | `o00oO0o.java:206-208` 返回 int；非 root 为 `0` |
| `appUpdateTime` | 毫秒 | 是 | `lastUpdateTime` |
| `appInstallTime` | 毫秒 | 是 | `firstInstallTime` |
| `nonce` | UUID v4 字符串 | 是 | `Utils.Oooo0o()`，每次请求新生成；**不是** body 的登录 `uuid` |
| `timeStamp` | 毫秒字符串 | 是 | 与 `tokenSign` 使用同一个值 |
| `CustomDeviceId` | `""` | 是 | `HttpUtil.java:122` |
| `uid` | 未登录 `-1` | 是 | 登录前没有会话 |
| `token` | 未登录 `""` | 是 | 登录前没有 token |
| `tokenSign` | 未登录 `""` | 是 | 官方非空时用 `HttpUtil.getHeaderMap` + native salt；未登录直接空串（`HttpUtil.java:90-104`） |
| `Authorization` | `Basic ...` | **是**（HEAD 已包含） | 官方在 Retrofit 参数阶段就加到 request，`CommonEncryptionInterceptor` 再签全部头；HEAD `SecureHeadersInterceptor.kt:71-73` 同样加入。早期 22:18:12 日志没有该键，但 `2026-10-29-login-probe.md` 的当前 APK 日志有；旧构建现象，不是契约差异 |
| `headerSign` | 易盾密文 | 否（它自己不在签名明文里） | `CommonEncryptionInterceptor.java:408-418` 先对已有头签名，再 `addHeader("headerSign", ...)` |

### 3.1 `headerSign` 到底怎么参与

`CommonEncryptionInterceptor.java:403-448`：

1. 从 `request.headers()` 收集头到 `HashMap`（408-412）。
2. `Gson().toJson(map)` 得到明文 JSON（412）。
3. 因为登录 `encryptHeaderSign=true`，调用
   `SecretUtils.getSecretManager().encryptStringToServer(json)`（414-416）。
4. 把密文作为 `headerSign` 头加到请求（418）。

所以：

- 登录**确实带 `headerSign`**，而且它是易盾密文，不是 MD5、不是 base64 头。
- `headerSign` 明文覆盖除它自己以外的头；官方覆盖 `Authorization`，HEAD 也已覆盖；
  早期 22:18:12 日志缺该键是旧构建现象，probe 当前 APK 和 HEAD 都有。
- `headerSign` 的 JSON 顺序来自 Java `HashMap` 的迭代顺序，不是字母序，也不是插入序。
  不要改成 `TreeMap` / `LinkedHashMap` 来“整理”顺序。
- `headerSign` 不覆盖 body；body 由同一个拦截器单独加密。
- 缺少 `headerSign` 时网关曾返回 HTTP 200 + 空 body；有密文但验证失败时返回
  `{"error":10003,"message":"验证失败","data":null}`。两者都不是业务成功。

### 3.2 `tokenSign` 的拼接和 salt

登录走 OkHttp/Retrofit 栈。`OooO0OO.intercept` 对登录的
`ApiCryptoPolicy.liteHeaders=false`，因此走 `HttpUtil.getHeaderMap(...)`
（`OooO0OO.java:138-147`），而不是 `OooO00o()` 的 lite 头 map。`HttpUtil` 在
`90-104` 组装 `timeStamp/token/uid`，非空时调用 `o00O00O.OooO0oO(arrayMap)`
（`HttpUtil.java:98`）；该方法的实现是
`OooO0oo(map, SportJniUtils.getSecretKey(5))`（`o00O00O.java:109-110`）。

所以**官方主 REST/登录路径的 salt 是 native salt**：

```text
2slhe02lsfiwowlcixisla_sls-_slaor
```

这个值来自 `libswsport.so` 的编译期常量，已在 arm64 全函数模拟和 arm32 独立解码
中逐字节一致，见 [`docs/15-native-salt-and-headersign.md`](15-native-salt-and-headersign.md)
和 [`analysis/findings/2026-10-29-native-salt.md`](../analysis/findings/2026-10-29-native-salt.md)。

`o00O00O.java:48-67`：key 按 `compareToIgnoreCase` 排序，拼成
`key=value&key=value`，最后**原样**追加 salt（`OooO0O0` 的 `return sb.toString() + str`）；
`69-95` 做 UTF-8 MD5，输出小写 hex。注意 native salt 本身**没有前导 `&`**，不要
手工补一个：

```text
preSign = "timeStamp=<ms>&token=<token>&uid=<uid>" + "2slhe02lsfiwowlcixisla_sls-_slaor"
tokenSign = md5(preSign).lowercaseHex
```

资源字符串 `res/values/strings.xml:841` 的 `&wh2016_swcampus` 只用于：

- `OooO0OO.OooO00o()` 的 lite 头 map（`OooO0OO.java:59`），它只由
  `liteHeaders=true` 触发；在 `NORMAL_URL` 中只有
  `api/v76/datacollection/verify` 会走这里；
- `NativeNetworkGatewaySign.salt()` / `NativeNetworkCommonHeaders` 在 native 调用
  抛异常时的 fallback。

不要把这套分工写成“登录也用 `&wh2016_swcampus`”。登录未登录时 `token` 为空、
`uid<0`，官方直接把 `tokenSign` 设为空串（`HttpUtil.java:90-91`），salt 根本不
参与；但登录后的鉴权请求会用到 native salt。

固定测试向量（native salt，无分隔符）：

```text
uid=12345
token=abc
timeStamp=1700000000000
salt=2slhe02lsfiwowlcixisla_sls-_slaor

preSign = timeStamp=1700000000000&token=abc&uid=123452slhe02lsfiwowlcixisla_sls-_slaor
tokenSign = e562c357b803321d3641cc02f21bd798
```

注意 `uid` 的值和 native salt 之间**没有** `&`；如果误补成
`uid=12345&2slhe...`，得到的 MD5 是另一个值，不能用于对照。

旧资源 salt 的向量只用于 lite/verify 对照，不能拿来断言主线：

```text
preSign = timeStamp=1700000000000&token=abc&uid=12345&wh2016_swcampus
tokenSign = aa1f7e621b1990a3ac35be4c812fbb8b
```

## 4. Body 字段

`CommonApiManager$getLogin$1.java:54` 调用：

```java
String strOooOo = Utils.OooOo(this.$loginType, this.$uuid, "");
```

`core/Utils.java:392-408`：

```java
jSONObject.put("loginType", i);
jSONObject.put("device_model", CacheDataUtils.OooO0o().get("deviceName"));
jSONObject.put("os_version", CacheDataUtils.OooO0o().get("osVersion"));
if (!TextUtils.isEmpty(str))  jSONObject.put("uuid", str);
if (!TextUtils.isEmpty(str2)) jSONObject.put("smscode", str2);
```

| 字段 | 类型 | 来源 | 密码登录是否必填 | 说明 |
| --- | --- | --- | --- | --- |
| `loginType` | int | `LoginViewModel` 的 `loginType` | 是 | 手动登录 1；自动登录 0 |
| `device_model` | string | `CacheDataUtils` 的 `deviceName` | 是 | 与头 `deviceName` 同源 |
| `os_version` | string | `CacheDataUtils` 的 `osVersion` | 是 | `Build.VERSION.RELEASE` |
| `uuid` | string | `Utils.Oooo0o()` 生成的 UUID v4 | **流程上必须** | `Utils.OooOo` 只在非空时写入；但官方 `requestGt4` 每次都会生成并一路带到 login，缺它实测 11307 |
| `smscode` | string | 短信验证码 | 否 | 密码登录传 `""`，因此 JSON 中不出现；只有短信登录才非空 |

官方密码登录的最终明文 body（示意）：

```json
{"loginType":1,"device_model":"Xiaomi 25032RP42C","os_version":"17","uuid":"<UUID_V4>"}
```

`org.json.JSONObject` 按插入顺序输出；顺序是
`loginType`、`device_model`、`os_version`、`uuid`、`smscode`。不要为了“好看”重排。

当前 HEAD 的 `RemoteAuthRepository.signIn` 在每次尝试开始时生成
`UUID.randomUUID().toString()`（`RemoteAuthRepository.kt:60`），先把它放进
`checkGeeUse` body（`:62-67`），再把它追加到登录 body（`:77-87`）。旧探针安装包
（SHA `1a93...`）没有这两步，所以只发 3 个字段；不要把旧日志当成 HEAD 的行为。

`uuid` 与头里的 `nonce` 是两个不同的 UUID：

- 头 `nonce`：`OooO0OO.java:92-94` 调用 `Utils.Oooo0o()`，每次请求新生成。
- body `uuid`：`LoginViewModel.java:578-583` 调用 `Utils.Oooo0o()`，每次登录尝试生成，
  并在 `checkGeeUse`、`geevalidate`、`login` 三次请求中复用同一个值。

不要把 `nonce` 复制到 body；也不要把 body `uuid` 复用到下一次登录。

## 5. 官方登录前的 GeeTest v4 流程

这是当前 HEAD 仍然缺的一段：`RemoteAuthRepository.kt:73-75` 在
`checkGeeUse` 返回 `false` 时直接返回“需要 GeeTest 验证”，没有实现验证码和
`geevalidate`。静态调用链如下。

### 5.1 uuid 从哪里来

Java 层唯一明确生成登录 uuid 的地方是
`LoginViewModel.requestGt4`（`LoginViewModel.java:578-583`）：

```java
String uuid = Utils.Oooo0o();                 // 新 UUID v4
CommonApiManager.Oooo00O(uuid, mUserName, "", 2); // checkGeeUse
```

`Utils.Oooo0o()` 就是 `UUID.randomUUID().toString()`（`Utils.java:652-654`）。

UI 到 `requestGt4` 的桥接要单独说明：登录按钮在
`LoginActivity.java:448` 调 `goLogin(1)`，而 `goLogin` 是 **native 方法**
（`LoginActivity.java:760`），反编译看不到方法体。因此“按钮最终调用
`requestGt4(loginType, geeTestHelper)`”是 **likely**，不是从 Java 源码逐行确认的。
`loginType=1` 本身是 confirmed。

`getLoginPre` 也不是 uuid 来源：它是 native 方法
（`LoginActivity.java:751`），其回调 `OooO0O0.onSuccess`（`LoginActivity.java:174-189`）
只读取 `LoginPreEntity.OooO00o()` 并设置 `mFlySdkSuccess`。它对应的
`POST api/config/preLogin`（`CommonServer.java:429-431`）没有 uuid 字段，也没有
GeeTest 回调。不要等 `getLoginPre` 拿 uuid。

### 5.2 `checkGeeUse`

`CommonApiManager$getCodeDialog$1.java:50` 的 body：

```json
{"username":"<account>","uuid":"<uuid>","unid":"","type":2}
```

`CommonServer.java:285-288`：

```text
POST https://run.gxapp.iydsj.com/api/v65/security/checkGeeUse
```

响应是 `BasicBean<Boolean>`。`LoginViewModel.java:293-295`：

- `data == true`：跳过验证码，直接用同一个 `uuid` 调 `requestLogin`。
- `data == false`：进入 GeeTest v4。

### 5.3 GeeTest v4

GeeTest v4 使用：

- `GeeTestHelper.Scenario.LOGIN`（`GeeTestHelper.java:188-191`）。
- captcha id 资源 `gt4_captcha_login` =
  `3b02ad39bd099fd3a8336d9347a189ab`（`analysis/apktool/res/values/strings.xml:454`）。
- 配置 `language=zh`、`timeOut=9000ms`、`debug=false`
  （`GeeTestHelper.java:246-249`）。
- SDK 成功 JSON 必须包含 `lot_number`、`pass_token`、`gen_time`、`captcha_output`
  （`GeeTestHelper.java:28-38`）。

SDK 回调形状是 `onSuccess(boolean z, String response)`：
`GeeTestHelper` 把它转成 `OooO0Oo.OooO0OO(z, response)`；`z=true` 且 JSON 含上述
四个键时返回 `C0090OooO0OO`，否则走失败分支（`GeeTestHelper.java:319-321`、
`337-340`）。`Gt4ApiHelper.OooO0OO` 再用 `optString` 逐个取
`lot_number` / `pass_token` / `gen_time` / `captcha_output`，任一为空就返回 null
（`Gt4ApiHelper.java:50-76`）。这四个值就是 `geevalidate` 的输入。

验证码通过后，`LoginViewModel.java:325-355` 调
`Gt4ApiHelper.OooO0Oo(..., false, 0, ...)`；`getGeeTestRequestMap`
（`LoginViewModel.java:472-477`）提供 `username`、同一个 `uuid`、`osType=0`。
最终 body 是：

```text
POST https://run.gxapp.iydsj.com/api/v70270/security/geevalidate
```

`Gt4ApiHelper.java:30-43`：

```json
{
  "lotNumber": "<lot_number>",
  "captchaOutput": "<captcha_output>",
  "passToken": "<pass_token>",
  "genTime": "<gen_time>",
  "isOffline": false,
  "osType": 0,
  "businessType": 0,
  "uuid": "<同一个 uuid>",
  "username": "<account>"
}
```

响应是 `BasicBean<String>`；`Gt4ApiHelper$requestGt4SecondVerify$2.java:54-58`
只要求 `data` 非空，内容不参与后续拼接。成功后回到
`requestLogin(loginType, uuid)`，再发 `/login`。

### 5.4 三步的认证差异

`checkGeeUse` 和 `geevalidate` 都没有 `@Header("Authorization")`，也不是
`NORMAL_URL`，所以它们仍走同一套公共头 + 易盾 body 加密 + `headerSign`，但
**不带 Basic Authorization**。`/login` 才带 Basic。

`checkGeeUse` 为 true 时，官方直接 `requestLogin(loginType, uuid)`，不发送
`geevalidate`；为 false 时才走 GeeTest。两条路径最终都用最初生成的同一个 uuid。

## 6. `uuid` 的有效期与复用边界

| 边界 | 官方行为 | 证据 / 强度 |
| --- | --- | --- |
| 生成 | `UUID.randomUUID().toString()`，36 字符 UUID v4 | `Utils.java:652-654`；confirmed |
| 生命周期 | 每次 `requestGt4` 新生成 | `LoginViewModel.java:578-583`；confirmed |
| 同一次尝试 | `checkGeeUse`、`geevalidate`、`login` 复用同一个字符串 | `LoginViewModel.java:293-295,325-355`；confirmed |
| `checkGeeUse=true` | 跳过验证码，但仍把该 uuid 带进 `/login` | `LoginViewModel.java:293-295`；confirmed |
| 持久化 | 没有；客户端不写 SharedPreferences/数据库 | 静态无调用；confirmed |
| 失败/取消后 | 丢弃，下一次点击重新生成 | 控制流；likely |
| 服务端 TTL / 一次性 | 客户端没有 TTL 常量，服务端实现未取得 | unconfirmed |
| 与 `nonce` 的关系 | 两个独立 UUID；`nonce` 每次请求新生成 | `OooO0OO.java:92-94`；confirmed |

动态证据：

- 旧安装包（3 字段 body）返回 **11307**
  （“请求参数和期望请求参数不一致，参数不正确”），见
  `analysis/findings/2026-10-29-login-probe.md` 的失败矩阵第 1-8 行。
- 同一旧安装包补一个非空 uuid 后，服务端能解密并进入验证阶段，返回 **10003**
  （“验证失败”），见矩阵第 10-17 行；`headerSign` 的 `hash` / `lite` /
  `noauth` 变体都同样到 10003。

因此 **unconfirmed** 但可操作的边界是：

- 服务端 TTL 未取得；按一次性、短生命周期处理。
- 每次登录尝试重新生成；`checkGeeUse` 或 `geevalidate` 失败后丢弃并重来。
- 不要把上一次成功/失败的 uuid 留给下一次，也不要跨账号复用。
- 不要把“任意非空 uuid”当成通过条件；它只解决 11307，不解决 10003。
- 如果 `checkGeeUse=false` 时用户取消验证码，下一次登录必须重新生成 uuid，不能
  把半途的 uuid 再交给 `login`。

## 7. Body 加密与响应判定

### 7.1 Body

`CommonEncryptionInterceptor.java:264-269`：

```java
if (policy.encryptBody) str = encryptStringToServer(str);
```

登录策略 `encryptBody=true`，所以发到线上的 body 是易盾密文串，不是第 4 节的明文
JSON。`Content-Type` 仍是 `application/json`。没有单独的 body 签名字段；
完整性由易盾密文信封（`d/h/k/p/t`）承担，`headerSign` 只覆盖头。密文信封格式和
许可证包条件见 [`docs/13-netease-whitebox-and-licence.md`](13-netease-whitebox-and-licence.md)。

调用链是 `SecretUtils.getSecretManager()`（`secruity/SecretUtils.java:10-22`）
读取 manifest 的 `SECRET_TYPE=netease`（`AndroidManifest.xml:329`），返回
`NeteaseManager`；后者直接调用
`SecruityInfo.encryptStringToServer(str, 0)`（`secruity/NeteaseManager.java:16-18`）。
所以 `headerSign` 和 body 使用的是同一套易盾白盒密文，不能用 MD5/base64 仿造。

一个细节：官方 `CommonEncryptionInterceptor.java:264-269` 生成加密 body 时传的是
`MediaType = null`，所以 OkHttp 不会用 body 覆盖已加的
`Content-Type: application/json`。客户端 `CryptoBodyInterceptor.kt:36` 把原
`application/json;charset=utf-8` 保留到加密 body 上，线上可能变成带 charset 的形式。
旧探针的 10003 说明服务端没有因此拒绝；要做到逐字节对齐，客户端应改成 null media type。
这不是 11307 的原因，优先级低于 uuid 和 GeeTest 流程。

### 7.2 响应

登录策略 `decryptResponse=true`。`CommonEncryptionInterceptor.java:217-255`：

1. 先读原始 body。
2. 调 `SecretUtils.getSecretManager().decryptStringFromServer(raw)`。
3. 解密抛异常时回退原始字符串；空结果也回退原始字符串。
4. 再交给 Gson 解析 `BasicBean`。

真机 22:18:12 的 10003 响应是 347 字节密文，解密成 44 字节：

```json
{"error":10003,"message":"验证失败","data":null}
```

所以“响应是明文还是密文”不能靠猜：先尝试解密，失败再按明文解析。成功登录的
`data` 很可能也是密文信封里的 JSON；客户端必须保留这条回退逻辑。

## 8. 响应结构与错误码

`CommonServer.java:419-427` 的返回类型是 `BasicBean<UserInfo>`。
`BasicBean.java:12-20`：

```java
private T data;
@SerializedName(alternate = {"status", "code", "resultCode"}, value = "error")
private int errorCode;
@SerializedName(alternate = {"msg", "desc"}, value = "message")
private String errorMsg;
```

即根对象至少接受：

```json
{"error":10000,"message":"...","data":{...}}
```

也接受 `status` / `code` / `resultCode` 和 `msg` / `desc` 别名。

登录走 `RequestManager.OooO00o.OooO0OO`，即
`RequestManager$sendRequest$1$job$1.java:68-79` 的无显式成功码分支：

| 码 | 语义 | 证据 |
| --- | --- | --- |
| `10000` | 成功 | 同上，`errorCode == 10000` |
| `10006` | 通用处理器也当成功 | 同上，可能触发登录态失效事件；登录不应依赖它 |
| `11019` | 通用处理器也当成功 | 同上 |
| `10003` | 服务端“验证失败” | 真机日志；不是本地枚举，通常是 uuid/GeeTest/风控校验未过 |
| `11307` | “请求参数和期望请求参数不一致，参数不正确” | 动态实验；缺 uuid 时出现 |
| `18001` | 绑定设备 | `LoginViewModel.java:53-56,192-197` |
| `18002` | 申请切换设备 | `LoginViewModel.java:198-203` |
| `18003` | 切换设备；学号账号会提示改用手机号 | `LoginViewModel.java:204-219` |
| `18010` | 申请切换设备 | `LoginViewModel.java:190,231-235` |
| `18011` | 申请切换设备 | `LoginViewModel.java:190,231-235` |
| `10504` | 设备 uuid 超时，UI 走切换设备分支 | `LoginViewModel.java:58,227` |
| `-99999` | 客户端 JSON 解析失败 | `RequestManager$sendRequest$1$job$1.java:82-87` |

旧版客户端曾把 `code != 0` 当错误。当前 HEAD 的 `ApiEnvelope.kt:31` 已是
`successCodes = setOf(0, 10000)`，不会再误判 `10000`；发布前仍要在安装包上确认
这一行没有被旧构建覆盖。`10003` / `11307` 会走 `ApiException`，直接显示服务端
`message`。

## 9. 当前客户端与契约的差异

| 差异 | 构建 / 实现 | 契约 | 影响 |
| --- | --- | --- | --- |
| 旧安装包 body 缺 `uuid` | 22:18 探针 SHA `1a93...`，body 3 字段 | 密码登录必须带同一个尝试的 uuid | **11307 的直接原因**；HEAD 源码已补 |
| 旧安装包无 `checkGeeUse` | 22:18 探针直接 `/login` | 先 `POST /api/v65/security/checkGeeUse` | 有 uuid 也只能到 10003；HEAD 已补 |
| `checkGeeUse=false` 分支缺失 | HEAD `RemoteAuthRepository.kt:73-75` 直接 fail | GeeTest v4 + `POST /api/v70270/security/geevalidate` | 当前 HEAD 会在本地显示“需要 GeeTest 验证”，不会发 `/login` |
| `headerSign` 未覆盖 `Authorization` | 早期 22:18:12 日志无该键；probe 当前 APK 已有 | 官方把 Authorization 一起签 | 旧构建偏差；HEAD `SecureHeadersInterceptor.kt:71-73` 已覆盖，不是 11307 原因 |
| 成功码 | 旧版按 0；HEAD `ApiEnvelope.kt:31` 接受 `{0,10000}` | 10000 | HEAD 已修；发布前确认安装包包含该改动 |
| `tokenSign` salt | HEAD `RequestSigner.kt:13` 仍是 `&wh2016_swcampus` | 主 REST 路径用 native salt `2slhe...` | 登录未登录时 token 为空，**不影响 11307/10003**；登录后鉴权请求可能判错 |
| 加密 body 的 media type | HEAD `RemoteAuthRepository.kt:61` 用 `application/json;charset=utf-8` | 官方加密后 body 用 null media type，头保持 `application/json` | 旧探针 10003 证明服务端未因此拒绝；属于对齐项 |
| `DeviceId` 随机 | HEAD `DeviceIdentity.kt:20-24` | 官方设备派生 | 可能影响设备风控/绑定；先保留，观察 18001/18002/18003 |

结论：**在旧安装包上 11307 由缺 uuid 解释；在 HEAD 上不应再用 11307 解释。**
如果 HEAD 重装后仍得到 11307，先确认安装包是否仍是旧 SHA（HEAD 的
`RemoteAuthRepository.kt:86` 会无条件补 uuid，`bodyJson` 覆盖也不会去掉它）；
不要再先改 `headerSign`。

## 10. 客户端最小修改清单

当前 HEAD 已实现 uuid 生成（第 2 项）和 `checkGeeUse` 的 true 分支（第 3、4 项的
一部分）；先按顺序验证，再补缺失项。不要先调 `headerSign`。

1. **先确认安装包**：用 HEAD 重建并安装；当前
   `client/build/sdk-out/app-debug-sdk.apk` 的 SHA 是 `1106...`，不是探针的
   `1a93...`。如果设备仍是旧包，11307 会继续出现，和源码无关。
2. **生成登录 uuid**：每次点击登录生成一个新的 `UUID.randomUUID().toString()`；
   不要用头里的 `nonce`，不要持久化。HEAD 在 `RemoteAuthRepository.kt:60` 已做。
3. **先调 `checkGeeUse`**：

   ```text
   POST https://run.gxapp.iydsj.com/api/v65/security/checkGeeUse
   Body(明文): {"username":"<account>","uuid":"<uuid>","unid":"","type":2}
   ```

   不要加 Basic Authorization；仍要走公共头、body 加密、`headerSign`。
4. **按 `data` 分支**：
   - `true`：跳过验证码，直接第 6 步；HEAD 已实现这条路径。
   - `false`：集成 GeeTest v4 SDK，captcha id 用
     `3b02ad39bd099fd3a8336d9347a189ab`；成功 JSON 取
     `lot_number` / `captcha_output` / `pass_token` / `gen_time` 四个字段。
     当前 HEAD 在 `RemoteAuthRepository.kt:73-75` 直接失败，这是主要缺口。
5. **调 `geevalidate`**：

   ```text
   POST https://run.gxapp.iydsj.com/api/v70270/security/geevalidate
   Body(明文): {
     "lotNumber":"<lot_number>",
     "captchaOutput":"<captcha_output>",
     "passToken":"<pass_token>",
     "genTime":"<gen_time>",
     "isOffline":false,
     "osType":0,
     "businessType":0,
     "uuid":"<同一个 uuid>",
     "username":"<account>"
   }
   ```

   要求 `error == 10000` 且 `data` 非空；否则丢弃 uuid 重来。
6. **发 `/login`**：

   ```text
   POST https://run.gxapp.iydsj.com/api/v70100/login
   Authorization: Basic base64(UTF8(username:password))
   Body(明文): {"loginType":1,"device_model":"<deviceName>","os_version":"<osVersion>","uuid":"<同一个 uuid>"}
   ```

   `smscode` 不要出现。Body 整体再交给易盾加密。
7. **保持 Authorization 在 `headerSign` 明文里**：HEAD 的
   `SecureHeadersInterceptor.kt:71-73` 已把 Retrofit 的 Authorization 放进
   `headers`，随后用 `HashMap` 序列化；不要把它过滤掉，也不要把 `headers`
   改成 `LinkedHashMap` 来“整理顺序”。验证点是 `SignPayload` 出现
   `"Authorization":"Basic ***"`。
8. **把 `tokenSign` 的 salt 切成 native**：登录时 token 为空，salt 不参与；
   登录后的请求把 `RequestSigner.DEFAULT_SALT` 换成
   `2slhe02lsfiwowlcixisla_sls-_slaor`，仍用原样追加（不要手工补 `&`）。
   资源 salt 只保留给 lite/verify 或 native 抛异常的 fallback。
9. **对齐加密 body 的 media type**：加密后的 `RequestBody` 用 `null` media type，
   保持请求头 `Content-Type: application/json`；不要把原来的
   `application/json;charset=utf-8` 带到密文 body 上。
10. **确认成功码**：`error == 10000` 才是登录成功；HEAD `ApiEnvelope.kt:31`
    已接受 `10000`。`10003` / `11307` 直接显示服务端 message；
    `18001/18002/18003/18010/18011/10504` 按设备绑定/切换处理。
11. **测试**：
   - body 明文必须包含同一个 uuid；
   - `checkGeeUse`、`geevalidate`、`login` 的 uuid 完全一致；
   - `SignPayload` 日志必须出现 `"Authorization":"Basic ***"`；
   - 10000 响应不能被 `ApiEnvelopes` 当错误；
   - 失败后下一次登录 uuid 必须变化。

## 11. 可复现 curl / 测试向量

下面的 curl 是**结构向量**。`headerSign` 和 body 必须是易盾 SDK 的密文；没有
许可证包/SDK 时不能用一个静态字符串代替。

```bash
BASE='https://run.gxapp.iydsj.com'
ACCOUNT='<ACCOUNT>'
PASSWORD='<PASSWORD>'
UUID='<UUID_V4>'          # uuidgen 或 python -c 'import uuid;print(uuid.uuid4())'
BASIC=$(printf '%s:%s' "$ACCOUNT" "$PASSWORD" | base64 -w0)

# 三个请求共用这 23 个头；headerSign 必须由这个集合生成，不能只签其中一部分。
# 顺序无所谓，官方是 HashMap 遍历序，服务端解密 JSON 后按字段读取。
COMMON=(
  -H 'Accept: application/json'
  -H 'Content-Type: application/json'
  -H 'appVersion: 7.3.93'
  -H 'osType: 0'
  -H 'DeviceId: <32HEX>'
  -H 'osVersion: 17'
  -H 'deviceName: <DEVICE_NAME>'
  -H 'IMEI: '
  -H 'logicPixel: <WxH>'
  -H 'physicPixel: <WxH>'
  -H 'androidId: '
  -H 'blMac: '
  -H 'wifiMac: '
  -H 'cpuModel: arm64-v8a'
  -H 'isRoot: 0'
  -H 'appUpdateTime: <MS>'
  -H 'appInstallTime: <MS>'
  -H 'nonce: <UUID_V4_DIFFERENT_FROM_LOGIN_UUID>'
  -H 'timeStamp: <MS>'
  -H 'CustomDeviceId: '
  -H 'uid: -1'
  -H 'token: '
  -H 'tokenSign: '
)

# 1) checkGeeUse：body 先做易盾加密，headerSign 由 COMMON 生成
curl -sS -D - "$BASE/api/v65/security/checkGeeUse" \
  "${COMMON[@]}" \
  -H 'headerSign: <NETEASE_CIPHER_OF_COMMON_HEADER_JSON>' \
  --data-binary '<NETEASE_CIPHER_OF_CHECK_BODY>'

# 2) 仅当 checkGeeUse 返回 data=false，先过 GeeTest v4，再：
curl -sS -D - "$BASE/api/v70270/security/geevalidate" \
  "${COMMON[@]}" \
  -H 'headerSign: <NETEASE_CIPHER_OF_COMMON_HEADER_JSON>' \
  --data-binary '<NETEASE_CIPHER_OF_GEEVALIDATE_BODY>'

# 3) 登录：COMMON + Authorization，headerSign 必须包含 Authorization
curl -sS -D - "$BASE/api/v70100/login" \
  "${COMMON[@]}" \
  -H "Authorization: Basic $BASIC" \
  -H 'headerSign: <NETEASE_CIPHER_OF_COMMON_PLUS_AUTH_HEADER_JSON>' \
  --data-binary '<NETEASE_CIPHER_OF_LOGIN_BODY>'
```

三步的公共头集合相同；`Authorization` 只应出现在 `/login` 的头集合里。
`headerSign` 明文是 `Gson().toJson(HashMap(headers))` 的易盾密文；第三步一定要
把 Authorization 放进这个 map。
`checkGeeUse` / `geevalidate` 的明文 body 分别为：

```json
{"username":"<ACCOUNT>","uuid":"<UUID_V4>","unid":"","type":2}
```

```json
{"lotNumber":"<LOT_NUMBER>","captchaOutput":"<CAPTCHA_OUTPUT>","passToken":"<PASS_TOKEN>","genTime":"<GEN_TIME>","isOffline":false,"osType":0,"businessType":0,"uuid":"<UUID_V4>","username":"<ACCOUNT>"}
```

登录明文 body：

```json
{"loginType":1,"device_model":"<DEVICE_NAME>","os_version":"17","uuid":"<UUID_V4>"}
```

可复现的判定向量（不改真实账号）：

| 输入 | 期望 | 说明 |
| --- | --- | --- |
| 登录明文 body 只有 `loginType/device_model/os_version` | `error=11307` | 旧安装包实测；说明参数结构不完整 |
| 登录 body 加任意非空 `uuid`（如 `abc` 或全零 UUID） | `error=10003` | 旧安装包实测；结构通过，验证状态不存在 |
| `checkGeeUse` 返回 `data=false` 且未完成 GeeTest | 不应发 `/login` | HEAD 客户端当前会本地失败；服务端不会给有效 uuid |
| `checkGeeUse` 返回 `data=true`，再发带同一 uuid 的 `/login` | 继续密码校验；可能返回 token 或新的业务错误 | 需要账号所有者实测，未在本轮执行 |
| body 为明文、未加密 | HTTP 200 + 空 body | 旧探针实测；不能当成功 |

没有真实账号时，不要把 `<ACCOUNT>` / `<PASSWORD>` 替换成任何真实值；用固定的
`11307` / `10003` 观察“参数/验证”阶段即可。真正的 token 获取必须由账号所有者
自行完成。

## 12. 仍未确认

- 服务端对 uuid 的 TTL、一次性程度、是否允许同一 uuid 重试：客户端没有答案。
- `checkGeeUse` 为 true 时是否仍要求 `geevalidate`：代码明确 skip，服务端未取得。
- `10003` 的精确服务端分支（uuid 未登记 / GeeTest 未过 / 设备风控）：目前只能
  从“跳过官方流程”的对照实验推断为 **likely**。
- `LoginActivity.goLogin` / `getLoginPre` 是 native 方法，Java 反编译看不到方法体；
  “按钮 -> requestGt4”是 **likely**，`getLoginPre` 与 uuid 无关是 **confirmed**
  （其回调只设置 `mFlySdkSuccess`）。
- `UserInfo` 的完整 JSON 字段名：登录成功后才可见；客户端当前按
  `token` / `uid` 读取，需一次真实成功响应确认。
- `DeviceId` 的官方派生算法：当前客户端是随机形状；若后续出现 18001/18002/18003，
  再处理设备绑定，不要把它和 11307 混为一谈。
