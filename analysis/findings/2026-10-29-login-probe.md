# 2026-10-29 登录 11307 参数错误隔离

## 结论

直接原因是**登录 JSON 少了非空 `uuid` 字段**，不是 `headerSign`，不是 `Authorization`，也不是 Base URL 或网关路径。

- 客户端实际只发 `loginType`、`device_model`、`os_version`。
- 同一套加密、请求头和签名下，补一个非空 `uuid`，服务端错误从 `11307`（参数不一致）变成 `10003`（验证失败）。这说明服务端已经成功解密并解析了请求体，只差 GeeTest 验证状态。
- 任意非空字符串都能过结构校验（`"abc"`、全零 UUID 都一样得到 `10003`），但都过不了验证；必须使用官方流程注册/验证过的 `uuid`。
- 登录 body 必须是密文。明文 body 得到 HTTP 200 但响应体为空，UI 显示“服务器返回了空响应”，不能当作成功。
- 全部 21 个有效变体都没有拿到 `token/uid`，也没有写入 `session_store.xml`。

## 环境与证据来源

```text
设备: 0586D49041A00540
型号: Xiaomi 25032RP42C (25032RP42C / jinghu)
Android: 17
包名: com.campusrun.client.debug
版本: 0.2.0-live-debug (versionCode 1)
安装 APK SHA-256: 1a93f9e5c92d7c5d90a3feb9d863ec3c5d7db5519fa740990e746f4d4e62c951
Base URL: https://run.gxapp.iydsj.com
观测 URL: https://run.gxapp.iydsj.com/api/v70100/login
易盾: NeteaseCipher: whitebox ready=true
```

安装的 APK 与 `client/build/sdk-out/app-debug-sdk.apk` 的 SHA-256 一致。Base URL 从 APK dex 字符串和 `WireLog` 的请求行两处确认。

调试开关：

```text
/sdcard/Android/data/com.campusrun.client.debug/files/overrides.json
/sdcard/Android/data/com.campusrun.client.debug/files/autologin.json
```

`autologin.json` 已存在，应用启动时会自动触发一次真实登录。本文不读取、不打印、不复制其中的账号、密码或任何 token。下面的命令只依赖该文件已经存在。

### 日志能证明什么

- `WireLog` 在 `SecureHeadersInterceptor` 之前执行，所以它的 `headers=` 只显示 Retrofit 已经设置的 `Authorization`，不能用来判断公共请求头或 `headerSign` 是否存在。
- `SignPayload` 打印即将参与签名的 header map，`Authorization` 固定显示为 `Basic ***`。
- `CryptoBody` 打印 `request body encrypted (明文长度 -> 密文长度)`。请求体在线上是密文，`WireLog` 不打印请求体，所以本文的“实际 body”记录为：源码路径生成的明文 JSON + 实际密文长度。
- `DebugOverrides` 解析失败时会打印 `overrides ignored` 并静默回退到默认 body（长度为 68）。实验中出现过两次这种回退，已从矩阵剔除，并用明文长度做完整性校验。

## 复现命令

把下面整段保存到任意 shell 执行。每个变体会重启应用、触发一次自动登录、打印脱敏后的请求/响应日志。

```bash
D=0586D49041A00540
PKG=com.campusrun.client.debug
P=/sdcard/Android/data/$PKG/files/overrides.json

probe() {
  name="$1"
  overrides="$2"
  b64=$(printf '%s' "$overrides" | base64 -w0)
  adb -s "$D" shell "echo $b64 | base64 -d > $P"
  adb -s "$D" logcat -c
  adb -s "$D" shell am force-stop "$PKG"
  adb -s "$D" shell am start -n "$PKG/com.campusrun.client.MainActivity" >/dev/null
  sleep 7
  echo "=== $name"
  adb -s "$D" logcat -d -v time \
    | grep -E 'WireLog|CryptoBody|SignPayload|DebugOverrides' \
    | sed 's/^.*[0-9] I\///'
}

mk() { jq -cn --arg b "$1" '{signMode:"hash",bodyJson:$b}'; }

BASE='"loginType":1,"device_model":"Xiaomi 25032RP42C","os_version":"17"'

probe baseline_tree       '{"signMode":"tree"}'
probe baseline_hash       '{"signMode":"hash"}'
probe plaintext_body      '{"signMode":"hash","encryptBody":"false"}'
probe linked              '{"signMode":"linked"}'
probe lite                '{"signMode":"lite"}'
probe noauth              '{"signMode":"noauth"}'
probe login_type_0        '{"signMode":"hash","loginType":0}'
probe login_type_2        '{"signMode":"hash","loginType":2}'
probe login_type_3        '{"signMode":"hash","loginType":3}'
probe empty_uuid          "$(mk "{$BASE,\"uuid\":\"\"}")"
probe zero_uuid           "$(mk "{$BASE,\"uuid\":\"00000000-0000-0000-0000-000000000000\"}")"
probe uuid_abc            "$(mk "{$BASE,\"uuid\":\"abc\"}")"
probe uuid_login_type_0   "$(mk '{"loginType":0,"device_model":"Xiaomi 25032RP42C","os_version":"17","uuid":"abc"}')"
probe uuid_login_type_2   "$(mk '{"loginType":2,"device_model":"Xiaomi 25032RP42C","os_version":"17","uuid":"abc"}')"
probe uuid_login_type_3   "$(mk '{"loginType":3,"device_model":"Xiaomi 25032RP42C","os_version":"17","uuid":"abc"}')"
probe uuid_smscode        "$(mk "{$BASE,\"uuid\":\"00000000-0000-0000-0000-000000000000\",\"smscode\":\"000000\"}")"
probe smscode_only        "$(mk "{$BASE,\"smscode\":\"000000\"}")"
probe string_login_type   "$(mk '{"loginType":"1","device_model":"Xiaomi 25032RP42C","os_version":"17"}')"
probe only_login_type     "$(mk '{"loginType":1}')"

# 恢复实验前的调试开关
probe restore             '{"signMode":"tree"}'
adb -s "$D" shell am force-stop "$PKG"
```

签名 map 的两个对照变体（body 完整，只换签名 map）：

```bash
D=0586D49041A00540
PKG=com.campusrun.client.debug
P=/sdcard/Android/data/$PKG/files/overrides.json

run_mode() {
  mode="$1"
  overrides=$(jq -cn --arg m "$mode" --arg b \
    '{"loginType":1,"device_model":"Xiaomi 25032RP42C","os_version":"17","uuid":"abc"}' \
    '{signMode:$m,bodyJson:$b}')
  b64=$(printf '%s' "$overrides" | base64 -w0)
  adb -s "$D" shell "echo $b64 | base64 -d > $P"
  adb -s "$D" logcat -c
  adb -s "$D" shell am force-stop "$PKG"
  adb -s "$D" shell am start -n "$PKG/com.campusrun.client.MainActivity" >/dev/null
  sleep 7
  echo "=== uuid_$mode"
  adb -s "$D" logcat -d -v time | grep -E 'WireLog|CryptoBody' | sed 's/^.*[0-9] I\///'
}

run_mode lite
run_mode noauth
```

## 失败矩阵

所有变体的 HTTP 状态都是 `200`。响应体是服务端加密后再由易盾解密得到的明文 JSON。登录体默认不写 `uuid`，只有显式 `bodyJson` 才带。

| # | 变体 | 实际明文 body（Authorization 脱敏） | 签名 map | body 加密 | 密文长度 | 原始响应 | UI | session |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| 1 | baseline tree | `{"loginType":1,"device_model":"Xiaomi 25032RP42C","os_version":"17"}` | tree | 是 | 68 -> 588 | `{"error":11307,"message":"请求参数和期望请求参数不一致，参数不正确","data":null}` | 同左 | 无 |
| 2 | baseline hash | 同上 | hash | 是 | 68 -> 588 | 同上 | 同左 | 无 |
| 3 | linked | 同上 | linked | 是 | 68 -> 588 | 同上 | 同左 | 无 |
| 4 | lite | 同上 | lite | 是 | 68 -> 588 | 同上 | 同左 | 无 |
| 5 | noauth | 同上 | 不含 Authorization | 是 | 68 -> 588 | 同上 | 同左 | 无 |
| 6 | loginType 0 | `{"loginType":0,...}` | hash | 是 | 68 -> 588 | 同上 | 同左 | 无 |
| 7 | loginType 2 | `{"loginType":2,...}` | hash | 是 | 68 -> 588 | 同上 | 同左 | 无 |
| 8 | loginType 3 | `{"loginType":3,...}` | hash | 是 | 68 -> 588 | 同上 | 同左 | 无 |
| 9 | uuid 空串 | `{"loginType":1,...,"uuid":""}` | hash | 是 | 78 -> 608 | 同上 | 同左 | 无 |
| 10 | uuid 全零 | `{"loginType":1,...,"uuid":"00000000-0000-0000-0000-000000000000"}` | hash | 是 | 114 -> 672 | `{"error":10003,"message":"验证失败","data":null}` | 验证失败 | 无 |
| 11 | uuid `abc` | `{"loginType":1,...,"uuid":"abc"}` | hash | 是 | 81 -> 608 | 同上 | 验证失败 | 无 |
| 12 | uuid `abc` + lite | 同上 | lite | 是 | 81 -> 608 | 同上 | 验证失败 | 无 |
| 13 | uuid `abc` + noauth | 同上 | 不含 Authorization | 是 | 81 -> 608 | 同上 | 验证失败 | 无 |
| 14 | uuid `abc` + loginType 0 | `{"loginType":0,...,"uuid":"abc"}` | hash | 是 | 81 -> 608 | 同上 | 验证失败 | 无 |
| 15 | uuid `abc` + loginType 2 | `{"loginType":2,...,"uuid":"abc"}` | hash | 是 | 81 -> 608 | 同上 | 验证失败 | 无 |
| 16 | uuid `abc` + loginType 3 | `{"loginType":3,...,"uuid":"abc"}` | hash | 是 | 81 -> 608 | 同上 | 验证失败 | 无 |
| 17 | uuid + smscode | `{"loginType":1,...,"uuid":"00000000-...","smscode":"000000"}` | hash | 是 | 133 -> 716 | 同上 | 验证失败 | 无 |
| 18 | 只有 smscode | `{"loginType":1,...,"smscode":"000000"}` | hash | 是 | 87 -> 628 | `{"error":11307,...}` | 同左 | 无 |
| 19 | loginType 字符串 | `{"loginType":"1",...}` | hash | 是 | 70 -> 588 | `{"error":11307,...}` | 同左 | 无 |
| 20 | 只有 loginType | `{"loginType":1}` | hash | 是 | 15 -> 500 | `{"error":11307,...}` | 同左 | 无 |
| 21 | 明文 body | 68 字节明文，未加密 | hash | 否 | 68 明文 | HTTP 200，`len=0`，空 body | 服务器返回了空响应 | 无 |

矩阵中的 `...` 只省略重复的 `device_model` 和 `os_version`，完整值见复现命令里的 `BASE`。表中没有账号、密码、token 或 Authorization 值。

注意：易盾密文长度在不同次运行间会有小幅波动，同一份 68 字节明文复测时见过 `588` 和 `608` 两种长度。判断变体是否生效要看 `WireLog` 解密后的响应，以及 `CryptoBody` 括号里的**明文长度**，不要把密文长度当固定值。

## 原始日志摘录

### 基线：缺 uuid

```text
I/WireLog: → POST https://run.gxapp.iydsj.com/api/v70100/login
I/SignPayload: {"Accept":"application/json","Authorization":"Basic ***",...,"uid":"-1","token":"","tokenSign":"",...}
I/CryptoBody: request body encrypted (68 -> 588)
I/CryptoBody: response body decrypted (431 -> 60)
I/WireLog: ← 200 138ms len=60 body={"error":11307,"message":"请求参数和期望请求参数不一致，参数不正确","data":null}
```

### 明文 body：HTTP 200 但空响应

```text
I/WireLog: → POST https://run.gxapp.iydsj.com/api/v70100/login
（没有 request body encrypted 日志）
I/WireLog: ← 200 186ms len=0 body=
```

UI 文本：`服务器返回了空响应`。

### 补非空 uuid：进入验证阶段

```text
I/WireLog: → POST https://run.gxapp.iydsj.com/api/v70100/login
I/CryptoBody: request body encrypted (81 -> 608)
I/CryptoBody: response body decrypted (347 -> 44)
I/WireLog: ← 200 206ms len=44 body={"error":10003,"message":"验证失败","data":null}
```

UI 文本：`验证失败`。

### 全零 UUID：与任意非空串同一结果

```text
I/CryptoBody: request body encrypted (114 -> 672)
I/CryptoBody: response body decrypted (347 -> 44)
I/WireLog: ← 200 178ms len=44 body={"error":10003,"message":"验证失败","data":null}
```

### 完整 body + lite / noauth 签名 map

```text
I/WireLog: → POST https://run.gxapp.iydsj.com/api/v70100/login
I/CryptoBody: request body encrypted (81 -> 608)
I/CryptoBody: response body decrypted (347 -> 44)
I/WireLog: ← 200 219ms len=44 body={"error":10003,"message":"验证失败","data":null}
```

`lite` 和 `noauth` 都是同样的 `10003`。

## 服务器接受/拒绝判定

| 观测 | 判定 |
| --- | --- |
| HTTP 200 + 解密后的 JSON 带 `"error":11307` | 已到达业务参数校验，body 结构不完整（本场景是缺 `uuid`） |
| HTTP 200 + 解密后的 JSON 带 `"error":10003` | body 结构通过，GeeTest 验证未通过 |
| HTTP 200 + 空 body，UI“服务器返回了空响应” | 服务端无法解密/解析请求体，属于失败，不是成功 |
| HTTP 200 + `data` 内含 `token` 和 `uid` | 登录成功；本次 21 个变体均未出现 |
| 响应非 JSON 或无法解密 | `needsDecryption` 错误；本次未出现 |

会话判定：每次实验后执行

```bash
adb -s 0586D49041A00540 shell "run-as com.campusrun.client.debug ls -l shared_prefs"
```

只有 `demo_run_records.xml` 和 `device_identity.xml`，没有 `session_store.xml`。没有任何变体写入 session。

## 原因定位

### body 字段：是

`RemoteAuthRepository.signIn` 在没有 `bodyJson` 时只构造三个字段：

```kotlin
JsonObject().apply {
    addProperty("loginType", loginType)
    addProperty("device_model", overrides["deviceName"] ?: deviceIdentity.deviceName)
    addProperty("os_version", overrides["osVersion"] ?: deviceIdentity.osVersion)
}
```

官方 `Utils.OooOo(loginType, uuid, smscode)` 在 `uuid` 非空时会追加：

```java
jSONObject.put("uuid", str);
```

官方 `LoginViewModel.requestLogin(loginType, uuid)` 确实把 GeeTest 流程里的 `uuid` 传进登录体。客户端漏掉了这条链路。

### headerSign：不是

- `hash`、`tree`、`linked`、`lite`、`noauth` 五种签名 map，缺 uuid 时全部 `11307`。
- 完整 body 下，`hash`、`lite`、`noauth` 全部 `10003`。
- 如果 `headerSign` 被网关拒绝，补 `uuid` 不可能把错误推进到“验证失败”阶段。

因此 `headerSign` 已被服务端接受，至少不是本次 11307 的原因。补充边界：`overrides.json` 没有“完全不发 headerSign”的开关；本实验只能改签名 map，不能在不改源码的前提下移除该 header。

### Authorization：不是

- 所有变体都带 `Authorization: Basic ***`，由 Retrofit 的 `@Header` 设置，`SignPayload` 中已脱敏。
- `noauth` 只把 Authorization 从签名 map 中排除，header 本身仍然发送，结果仍是 `11307`/`10003`。
- 服务端没有返回 401、10504 或账号密码错误，说明请求至少进入了参数/验证阶段。是否最终校验密码，本次没有有效 uuid，无法继续观察。

### URL / 网关：不是

- 请求行稳定为 `POST https://run.gxapp.iydsj.com/api/v70100/login`。
- 响应是易盾加密后的业务 JSON，能正常解密，说明 TLS、主机、路径和网关都通。
- `ApiClientFactory` 对 Base URL 做 `trimEnd('/') + "/"`，编译期带不带尾斜杠都会归一化。由于 Base URL 编译进 APK，本次没有改源码重建，无法在运行时切换尾斜杠变体；但观测 URL 与官方 `CommonServerManager` 的 `https://run.gxapp.iydsj.com` 一致。

### 登录类型：不是

`loginType` 0/1/2/3 在缺 uuid 时全部 `11307`，补 uuid 后全部 `10003`。服务端在登录类型分支之前先做统一的结构和验证检查。

### body 加密：必须保留

官方 `OooO00o.OooO0O0(url)` 对不在 `NORMAL_URL` 里的 URL 返回 `encryptBody=true, decryptResponse=true, encryptHeaderSign=true`。`api/v70100/login` 不在 `NORMAL_URL`，所以登录体必须加密。客户端的 `CryptoBodyInterceptor` 默认加密是正确的，不能为了“调试方便”关掉。

## 最可能的下一个修复点

在 `RemoteAuthRepository.signIn` 里补官方登录前置流程，然后才能发送登录请求：

1. 生成一个新的随机 UUID（`UUID.randomUUID().toString()`，官方 `Utils.Oooo0o()` 就是这个）。
2. 调 `POST api/v65/security/checkGeeUse`，body 为：

   ```json
   {"username":"<account>","uuid":"<new-uuid>","unid":"","type":2}
   ```

   返回 `BasicBean<Boolean>`。
3. 如果 `data == true`，直接把同一个 `uuid` 放进登录 body：

   ```json
   {"loginType":1,"device_model":"...","os_version":"...","uuid":"<new-uuid>"}
   ```

   官方 `LoginViewModel.requestGt4` 在 `checkGeeUse` 成功且结果为 true 时，直接 `requestLogin(loginType, uuid)`，不再弹验证码。
4. 如果 `data == false`，走 GeeTest v4：
   - 用 `GeeTestHelper` 拿 `lot_number`、`captcha_output`、`pass_token`、`gen_time`。
   - 调 `POST api/v70270/security/geevalidate`，body 字段：`lotNumber`、`captchaOutput`、`passToken`、`genTime`、`isOffline`、`osType`、`businessType`、`uuid`、`username`。
   - 验证成功后仍然用**同一个 uuid** 调登录，官方代码在 `verifyGeeTest4` 返回后调用的就是 `requestLogin(i2, str2)`，其中 `str2` 是最初的随机 uuid。
5. 登录响应只有在 `data` 里同时拿到 `token` 和 `uid` 时才写 session；空 body、HTTP 200、`11307`、`10003` 都不能写 session。

参考位置：

```text
analysis/jadx-business/sources/com/zjwh/android_wh_physicalfitness/net/CommonServer.java:286
analysis/jadx-business/sources/com/zjwh/android_wh_physicalfitness/net/CommonServer.java:806
analysis/jadx-business/sources/com/zjwh/android_wh_physicalfitness/mvi/login/LoginViewModel.java:578
analysis/jadx-business/sources/com/zjwh/android_wh_physicalfitness/core/geetst/Gt4ApiHelper.java
analysis/jadx-business/sources/com/zjwh/android_wh_physicalfitness/core/Utils.java:395
```

建议先实现 `checkGeeUse + 随机 uuid` 这条最短路径，它可能完全绕开 GeeTest UI；如果服务端返回 false，再补 GeeTest v4。

## 交给实现 worker 的验证命令

实现完成后，在真机上执行下面这段。它先清掉调试覆盖，走正常登录，然后检查响应和 session。

```bash
D=0586D49041A00540
PKG=com.campusrun.client.debug
P=/sdcard/Android/data/$PKG/files/overrides.json

b64=$(printf '%s' '{"signMode":"hash"}' | base64 -w0)
adb -s "$D" shell "echo $b64 | base64 -d > $P"
adb -s "$D" logcat -c
adb -s "$D" shell am force-stop "$PKG"
adb -s "$D" shell am start -n "$PKG/com.campusrun.client.MainActivity" >/dev/null
sleep 10

echo "--- wire ---"
adb -s "$D" logcat -d -v time | grep -E 'WireLog|CryptoBody'

echo "--- session ---"
adb -s "$D" shell "run-as $PKG ls -l shared_prefs/session_store.xml"

echo "--- verdict ---"
if adb -s "$D" logcat -d | grep -qE '"error":(11307|10003)'; then
  echo "FAIL: still at parameter/captcha gate"
else
  echo "PASS candidate: no 11307/10003; confirm response has data.token and data.uid"
fi
```

通过标准：响应 JSON 的 `data` 里有 `token` 和 `uid`，且 `shared_prefs/session_store.xml` 存在。仅仅 HTTP 200、空 body、或 UI 不报错都不算通过。

在修复实现之前运行这段，当前会稳定得到 `FAIL` 和 `11307`，可作为阴性对照。

## 未做与边界

- 没有修改 `client/`、`docs/`、`tools/`，只新增本文件。
- 没有读取或打印 `autologin.json` 的内容；日志中的 Authorization 始终是 `Basic ***`。
- 没有重置、退出或操作官方 App 的账号。
- 没有拿到有效 GeeTest 标识，所以没有观察到成功登录；`10003` 是预期结果，不是回归。
- 没有在运行时切换 Base URL 尾斜杠；原因见“URL / 网关”一节。
- 没有测试“完全不发 headerSign”；`overrides` 没有这个开关，且该变体会同时失去 body 加密能力。
