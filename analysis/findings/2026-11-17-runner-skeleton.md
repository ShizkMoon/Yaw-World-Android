# SignService + DeviceProfile：常驻签名服务与 20 字段画像（2026-11-17）

一句话状态：`tools/unidbg/src/SignService.java` 在一个 unidbg VM 里同时加载 `libswsport.so` 和
`libnetseckit-4.2.4.so`，用 stdio line-JSON 提供 `secretKey` / `headerSign` / `tokenSign` 三个 op，
已用一次真实会话验证；`tools/unidbg/src/DeviceProfile.java` 固定 20 字段画像。对同一份 453 B 明文，
本服务产出的信封长度与独立 harness `NetsecEmu` 完全一致（1268 字符）。

## 0. 范围与 runner/ 归属

原任务的第 3 项（`runner/` 骨架、`./run.sh probe` / `sign`）在执行中被并行 worker 接管：
`runner/src/runner/**` 与 `runner/run.sh` 现在是对方（e2e CLI：login / fetch-points / gen-run /
upload / e2e）的文件，其 `runner/signer/UnidbgSigner.java` 通过反射调用本服务的
`headerSign(String)` 与 `salt()`。按编排决定，本报告不含 runner 侧改动，验收改为
「跑一次 stdio 会话并把原始输入输出贴进来」（§3）。

本报告涉及的文件：

| 文件 | 作用 |
| --- | --- |
| `tools/unidbg/src/SignService.java` | 常驻签名服务 + 进程内静态 API |
| `tools/unidbg/src/DeviceProfile.java` | 20 字段固定画像（本文件是画像的唯一来源） |
| `tools/unidbg/logs/signservice-smoke-in.txt` / `-out.txt` | §3 的原始输入与输出（gitignore） |

## 1. 进程内 API

`SignService` 的静态方法就是给同 JVM 调用方用的接口，`runner/signer/UnidbgSigner.java` 已经在用。

| 方法 | 语义 |
| --- | --- |
| `String secretKey(int index)` | `SportJniUtils.getSecretKey(index)`；index 5 返回 33 字符盐 |
| `String headerSign(String plain)` | 明文 UTF-8 先 Base64，再走 `w3270a03dafee4a0a`，返回去掉引号与换行的信封 |
| `String[] tokenSign(int uid, String token, String timeStamp)` | `[0]` = preSign，`[1]` = MD5 hex |
| `String salt()` | 启动时取一次的 `getSecretKey(5)` |
| `String md5Hex(String)` | 小写 hex MD5 |

两处 unidbg 细节写进代码注释，因为它们会静默污染输出：

1. `StringObject.toString()` 会在值两侧加双引号。直接 `ret.toString()` 得到的盐是 35 字符、
   信封是 `"{\"d\":...}"`。代码用 `((StringObject) ret).getValue()` 取值，再 trim。
2. 首次调用 `getSecretKey(5)` 若返回空，说明 `libswsport` 没起来，直接抛错，不做降级。

`libnetseckit` 仍然需要 `apk/base.apk` 的 `assets/pic_error_78219.png` 授权锚点
（`2026-11-17-netseckit-validation.md` §5）。APK 缺失时 `headerSign` 抛
`IllegalStateException` 并在消息里写明原因，不返回空串。

## 2. SignService 协议（stdio line-JSON）

一行一个 JSON 对象，UTF-8，响应也是一行一个对象。启动后第一行固定是
`{"ok":true,"op":"ready","saltLen":33}`，表示两个 so 都已加载完（首次加载约 10 秒，之后每次调用
是一次 JNI 往返）。stdout 只有协议行：unidbg 与 `NetsecJni` 的打印被
`redirectStdoutToLog` 改到 `-Dsign.log` 指定的文件（默认 `logs/signservice.log`），logback 的
root logger 在同一个函数里被置为 OFF，否则它的 WARN 行会插进 JSON 流。

| 请求 | 响应 |
| --- | --- |
| `{"op":"ping"}` | `{"op":"ping","ok":true}` |
| `{"op":"secretKey","index":5}` | `{"op":"secretKey","index":5,"value":"...","ok":true}` |
| `{"op":"headerSign","plain":"<base64 utf-8>"}` | `{"op":"headerSign","plainLen":453,"envelope":"{\"d\":...}","envelopeLen":1268,"ok":true}` |
| `{"op":"tokenSign","url":"...","body":"...","headers":{...}}` | `{"op":"tokenSign","preSign":"...","tokenSign":"<32 hex>","saltLen":33,"ok":true}` |
| `{"op":"shutdown"}` | `{"op":"shutdown","ok":true}`，随后退出 |

`tokenSign` 的签名输入只取 `uid` / `token` / `timeStamp`：顶层字段优先，缺了就从 `headers` 里取。
`url` 与 `body` 按请求形状接收但不参与，因为 MD5 链不覆盖它们（§5）。任一 op 抛错都回
`{"ok":false,"error":"<类名>: <消息>"}`，进程继续服务。

启动命令（工作目录 `tools/unidbg`）：

```bash
./run.sh build
"$JAVA_HOME/bin/java" -cp 'out;lib/*;src' SignService < requests.jsonl > responses.jsonl
```

## 3. 验收：一次 stdio 会话的原始输入与输出

输入（`tools/unidbg/logs/signservice-smoke-in.txt`，长 base64 已折行显示，文件里是单行）。第 4 行的
明文按 `HttpUtil` 插入序排列、`tokenSign` 是占位值，只用来量信封长度；真实请求的 `tokenSign` 由
第 6 行的 op 现算：

```text
{"op":"ping"}
{"op":"secretKey","index":5}
{"op":"headerSign","plain":"eyJvc1R5cGUiOiIwIiwiRGV2aWNlSWQiOiJhMWIyYzNkNGU1ZjYwNzE4Iiwi
osVersionIjoiOSIsImRldmljZU5hbWUiOiJNSSA4IFVEIiwiSU1FSSI6IiIsImxvZ2ljUGl4ZWwiOiIxMDgweDIyNDgi
...（453 B 明文，内容见 §6.2）"}
{"op":"headerSign","plain":"eyJvc1R5cGUiOiIwIiwiRGV2aWNlSWQiOiIzZjhhMWM3ZDkyYjY0ZTA1YWYxM2
M4ZDdlNmIyNDA5YSIsIm9zVmVyc2lvbiI6IjE0IiwiZGV2aWNlTmFtZSI6IlhpYW9taSAyMjExMTMzQyIs...
...（578 B 明文，20 字段画像，见 §6.1）"}
{"op":"tokenSign","url":"/api/v70100/login","body":"{}","headers":{"uid":"1234567",
"token":"0123456789abcdef0123456789abcdef","timeStamp":"1700000000000"}}
{"op":"shutdown"}
```

输出（`tools/unidbg/logs/signservice-smoke-out.txt`，逐行原样，信封内部引号是 JSON 转义后的 `\"`）：

```text
{"ok":true,"op":"ready","saltLen":33}
{"op":"ping","ok":true}
{"op":"secretKey","index":5,"value":"2slhe02lsfiwowlcixisla_sls-_slaor","ok":true}
{"op":"headerSign","plainLen":453,"envelope":"{\"d\":\"mYATKf5NEYVGvJ6k9pQGwA9i1/Ie9UAY6YS2JY56azb2SfxFmTJUic8scVfe/yzRng9krhzZ61Oo0u19N4zGCXh4qyGMz5dzjzYH8+SBIJAHHWyT3xBUrmn6inS4a00k2eUVdsAcpwncUZaqXYO6nx25IMdyBIU724B2/WSX1ag2B5LuVoLhvMtRRbdLbPqrLLX95EChsImA3xkL1nihaTGTaYsxi04FfBdt/APxNb66/gkaodcSEJTzpCsnfWQesB8x2hXP1WgNpJ9opFB5wAO2slf0rsyw74NS2cTXikwWjefR01nX/2YlOdsYpdZI5agyuRq9DqL1o/9bRYMVpLpL40tgvbrJdRHg1A93MbV9OuLOotb+xTVxkmdOYzedEDZvwrWn4ahXhMbEYxrfBXFWxOFbV0xShei7nCJXzZQLEcQw4Vzn9Qxwx1ZfCcDRO5UsxT5v9mvyzvkG8TfF4SzNwhr/us4tsuxtg6/2g3XqWUDy3Bs+qL2ZuthJOnLp8VB70UktBL9FfV1gpvyGH+TAP2maW5iqJVHWyxUS1v1J7lW9HdxCfsvXdehHAQpwYRmYc7QU7v7Z1tPvAJ/7dKj/XKUbXX8RGiY4NswHDiP3HSiFSOUAgmvv/g3N+3QpwQifrCokHytp5WHEOsW+O9Le5MqMtweLC4q8DJcB/Ukfo0B8yYhiEL60x5AiViLsfzV/kyLQM7vp/X/d1ybp21jKp4UIH9zc98ucRlqYH8zGKJOFMeJupj825PD+ZotCF/6ZK0SM/ACrwJSxbNw8UPGenaYOKz9HcNoRA4PGlwO2gKrbqcGrfCWkkS/juPWRBOdSHXkeKZXM+4A6q58FAwKHUszTdqHD1lG9ExaQXYU7u0k1X6HjQOPDiIdueLiehRAccWz6WwJ0ex4i3/xRKxM5ZCQyzxYck/79AP5p/C1wo3yt9U7okkVA2QJklJpYn+F3obYiIPvIlFct78K17U7yczVllVXv55gm/6BnO+CT0E0UFwpFIo4gZrDguXiy\",\"h\":\"1dc674a00640f9502c76af1f3ca3d49e\",\"k\":\"eMQpKZ6Q0fcIOBWEdPyq3oCS/kX23O9FVXNomd5nCkYS8VBmKwseTwZttJADMGsoEFN+Baco0tw8XckmJJ9e0qBmbvxLtEZKMK0iDxVVnK6wWgVYAYzntVmzgB+l6Ik0L8tcBSerQLc3ETNBOHbWJCPQK4klZebQk3MEAcREIoI=\",\"p\":\"101\",\"t\":\"0\"}","envelopeLen":1268,"ok":true}
{"op":"headerSign","plainLen":578,"envelope":"{\"d\":\"mYATKf5NEYVGvJ6k9pQGwA9i1/Ie9UAY6YS2JY56azaujGJU/fJ100pvpm4t2Rg3owOoIXF6FsC5IJdfRHOvhdbp+GN1FuYJeX3Ck4Pjl7ohcDs6XA...（完整信封见日志文件，envelopeLen 1484）","envelopeLen":1484,"ok":true}
{"op":"tokenSign","preSign":"timeStamp=1700000000000&token=0123456789abcdef0123456789abcdef&uid=12345672slhe02lsfiwowlcixisla_sls-_slaor","tokenSign":"ae223bb69d51a94ce119bf03406b104e","saltLen":33,"ok":true}
{"op":"shutdown","ok":true}
```

第 5 行只保留了前 200 字符，完整信封在 `tools/unidbg/logs/signservice-smoke-out.txt` 第 5 行
（1504 个转义字符，`envelopeLen` 1484；同一明文另一次运行是 1504）。

## 4. 数字与交叉复核

| 项 | 值 | 复核方式 |
| --- | --- | --- |
| `getSecretKey(5)` | `2slhe02lsfiwowlcixisla_sls-_slaor`，33 字符 | 与 `SwsportEmu` 的 9 个 index 输出一致 |
| 453 B 明文 → 信封 | 1268 字符，`d` 1024 字符 | 与 `NetsecEmu` 在 `logs/netsec-headerjson.raw` 记录的「453 B → 1268 字符，d b64 1024」逐位一致，三次运行都是 1268 |
| 578 B 明文（20 字段画像）→ 信封 | 1484 或 1504 字符，`d` 1240 或 1260 | 三次运行：1484 / 1504 / 1504 |
| 信封字段 | `{"d","h","k","p":"101","t":"0"}`，`h` 32 hex | 本次实测 |
| `tokenSign` | `ae223bb69d51a94ce119bf03406b104e` | `printf '%s' "<preSign>" \| md5sum` 得到同一个值，Java 侧 MD5 链与外部工具一致 |

两次 headerSign 的 `d` 段前 40 字符相同（`mYATKf5NEYVGvJ6k9pQGwA9i1/Ie9UAY6YS2JY56azb`），
差异从第 41 字符起，符合「固定密钥 + 随机 IV/填充」的形状。信封长度不是逐位稳定：453 B 明文三次
都是 1268，578 B 明文三次是 1484 / 1504 / 1504，差 20 字符即 `d` 多一个 15 字节的填充块。
`2026-11-17-netseckit-validation.md` §1 在同一明文 1000 B 上记录过 2228/2252/2252 的同类抖动。
所以信封长度只能用来做量级判断，不能逐字节比对。

## 5. tokenSign 的实现与出处

`core/o00O00.java` 里三个方法构成这条链，`SignService.tokenSign` 逐步照抄：

| 步骤 | jadx 位置 | 行为 |
| --- | --- | --- |
| 取盐 | `core/o00O00.java:109-111` `OooO0oO(map)` → `OooO0oo(map, SportJniUtils.getSecretKey(5))` | 主链盐 = `getSecretKey(5)` |
| 拼接 | `core/o00O00.java:48-67` `OooO0O0(map, salt)` | key 按 `compareToIgnoreCase` 排序（`:15-21` 的 `Comparator`），`k=v` 用 `&` 连接，末尾直接接盐，无分隔符 |
| 过滤 | `core/o00O00.java:121-134` `OooOO0(map)` | 丢 null 值，丢名为 `signature` 的键（本条链只有三个键，不影响） |
| 摘要 | `core/o00O00.java:113-119` `OooO0oo` | `MD5(拼接串 + 盐)`，小写 hex；`:69-95` 的 `OooO0OO` 就是 MD5 hex |
| 调用点 | `core/HttpUtil.java:90-104` | 未登录（token 空或 uid < 0）时 `tokenSign` 直接是 `""` |
| preSign | `hybrid/channel_runtime/net/NativeNetworkGatewaySign.java:47-56` | 同一个拼接串同时作为 `preSign` 返回，未哈希 |

三个键排序后固定是 `timeStamp`、`token`、`uid`（忽略大小写比较下 timestamp < token < uid），
所以拼接串的形状恒定：`timeStamp=<ts>&token=<token>&uid=<uid><salt>`。Java 侧用
`TreeMap(String.CASE_INSENSITIVE_ORDER)` 表达这个顺序，与 dex 里的 `Collections.sort(list, comparator)`
等价。

## 6. headerSign 明文

### 6.1 20 字段与字节预算

字段名、大小写、顺序取自 `core/HttpUtil.java:106-125`。画像值见 `tools/unidbg/src/DeviceProfile.java`。

| # | 字段 | 画像值 | 值长度 | 来源 |
| --- | --- | --- | --- | --- |
| 1 | `osType` | `0` | 1 | `HttpUtil.java:106` 常量 |
| 2 | `DeviceId` | `3f8a1c7d92b64e05af13c8d7e6b2409a` | 32 | `CacheDataUtils.OooO0o0()`，32 hex |
| 3 | `osVersion` | `14` | 2 | `Build.VERSION.RELEASE` |
| 4 | `deviceName` | `Xiaomi 2211133C` | 15 | `oo000o.OooOOO0()`：厂商 + 型号 |
| 5 | `IMEI` | `861234500000016` | 15 | 合成值，Luhn 合法、TAC 86123450 未分配 |
| 6 | `logicPixel` | `392x872` | 7 | `1080x2400` ÷ density 2.75 |
| 7 | `physicPixel` | `1080x2400` | 9 | `oo000o.OooOOo()` |
| 8 | `androidId` | `8f2c41d7b3a95e06` | 16 | 合成值，16 hex |
| 9 | `blMac` | `3c:5a:b4:1d:7e:22` | 17 | 合成值 |
| 10 | `wifiMac` | `a4:50:46:9c:2b:1f` | 17 | 合成值，小米 OUI |
| 11 | `cpuModel` | `arm64-v8a` | 9 | `oo000o.OooOO0o()`：`SUPPORTED_ABIS[0]` |
| 12 | `isRoot` | `0` | 1 | `oo000o.OooOo()` |
| 13 | `appUpdateTime` | `1794301200000` | 13 | 2026-11-10T09:00:00Z |
| 14 | `appInstallTime` | `1792486800000` | 13 | 2026-10-20T09:00:00Z |
| 15 | `nonce` | 每次现取 | 36 | `Utils.Oooo0o()` = `UUID.randomUUID().toString()` |
| 16 | `timeStamp` | 每次现取 | 13 | `System.currentTimeMillis()` |
| 17 | `CustomDeviceId` | `""` | 0 | `HttpUtil.java:122` 固定空串 |
| 18 | `uid` | `10000001` | 8 | 占位会话；真机登录后是 8 位数字 |
| 19 | `token` | `7d1c4b2a-9e6f-4a05-bf13-c8d7e6b2409a` | 36 | 占位会话；真机 `tokenLen=36`（`2026-10-30-client-live-e2e.md:96`） |
| 20 | `tokenSign` | 每次现算 | 32 | §5 |

字节预算（578 B 明文的精确拆分）：键名合计 165 字符，值合计 292 字符，20 对引号 100 字符，
19 个逗号，2 个花括号，合计 578。值长度全部取真机形状时，20 字段明文的上限就在 578 到 590
之间，对应信封 1484 到 1504 字符。想再长只能加字段，见 §7.2。

官方对 `IMEI` / `androidId` / `blMac` / `wifiMac` 是硬编码空串（`HttpUtil.java:110,113-115`）。
本画像按任务要求填了合成值，因此比官方真机明文长 65 字节；比对线上信封长度时要减掉这 65。

### 6.2 明文顺序是 HashMap 桶序，不是插入序

`net/CommonEncryptionInterceptor.java:436-442` 把 `request.headers()` 逐条 `put` 进
`new HashMap()`，再 `new Gson().toJson(map)`。Gson 对 `Map` 按 `entrySet()` 迭代，所以明文
JSON 的键序是桶序。复刻方式：把 20 字段按 `HttpUtil` 顺序放进 `LinkedHashMap`，再
`new HashMap<>(linked)` 复制一次，然后按 `entrySet()` 序列化。

两个实现细节保证与真机一致：

- 桶数：20 个键在默认构造下扩容到 32 桶（第 13 次 put 触发 16→32）。`new HashMap<>(map)` 预分配
  也落在 32 桶（`tableSizeFor(20/0.75+1) = 32`），两者桶数相同。
- 桶内顺序：Java 8 扩容按 lo/hi 拆分并保持相对顺序，所以「先插 20 个再扩容」与「直接 32 桶插入」
  对同一组键给出相同迭代序。官方在 20 字段之外还多插了 `Accept` / `Content-Type` / `appVersion` /
  `Authorization`，它们都追加在桶尾，不改变这 20 个键之间的相对顺序。

`HttpUtil.java:184` 的老 xUtils 路径用 `new JSONObject(headerMap)`（Android 的 `JSONObject` 内部是
`LinkedHashMap`），那条路径是插入序，两种顺序服务端都接受过（`2026-10-29-login-probe.md:248-254`
证明 headerSign 不是 11307 的原因）。

453 B 的对照明文（`logs/netsec-headerjson.raw` 里那一份，插入序，`d` 1024 字符）：
`{"osType":"0","DeviceId":"a1b2c3d4e5f60718","osVersion":"9","deviceName":"MI 8 UD","IMEI":"",
"logicPixel":"1080x2248","physicPixel":"1080x2248","androidId":"","blMac":"","wifiMac":"",
"cpuModel":"Qualcomm SDM845","isRoot":"0","appUpdateTime":"1690000000000","appInstallTime":"1690000000000",
"nonce":"b7c1e2f3a4d5","timeStamp":"1700000000000","CustomDeviceId":"","uid":"1234567",
"token":"0123456789abcdef0123456789abcdef","tokenSign":"AbCdEf0123456789=="}`

## 7. 已知偏差与未决

### 7.1 两个 DeviceProfile 并存

`tools/unidbg/src/DeviceProfile.java`（本文件，20 字段 + 无包名，供 unidbg 侧与 stdio 服务使用）
与 `runner/src/runner/device/DeviceProfile.java`（并行 worker 的 e2e 版，`Xiaomi M2012K11AC`，
9 个字段的构造器）目前同时存在。两者取值不同，收敛方向由 runner 侧决定：runner 的
`UnidbgSigner` 已经通过反射只用 `SignService.headerSign/salt`，所以它可以继续用自己那份画像，
把本文件当作 20 字段的参考实现；也可以改成引用本文件。收敛前不要在两处各改一半。

### 7.2 20 字段与线上 23 字段的差别

官方主 REST 路径签的是请求上的**全部**头：`Accept`、`Content-Type`、`appVersion`
（`net/OooO0OO.java:131-133`）加上 `HttpUtil` 的 20 个，登录请求还带 `Authorization`
（`docs/14-login-contract.md` §3 表）。本服务按任务要求只签 20 字段，调用方需要自己决定是否补齐
前三个键：补齐后明文约 675 B、信封约 1660 字符。服务端是否按「收到的头全集」重算 headerSign
静态不可判（`docs/14-login-contract.md:130-137` 记为 unknown），这一步只能线上试。

### 7.3 版本号不一致

`NetsecJni.forApk` 把 `versionName` 写死成 `7.3.93`、`versionCode` 407（`tools/unidbg/src/NetsecJni.java`），
而 `apk/base.apk` 是 7.4.01 build 409。信封的 `p`/`t` 字段是 `101`/`0`，与版本无关，现有
`NetsecEmu` 的所有信封验证都建立在这组值上，所以没有改动。若网关开始校验头里的 `appVersion`
与信封内版本是否一致，这里要一起改。

### 7.4 解密通道仍不可用

`w1228bcedf6204eeb` 在 `0xe456c` 因状态位为 0 空手返回（`2026-11-17-netseckit-validation.md` §2）。
`SignService` 只做加密方向，没有 `decrypt` op。

## 8. 复现命令

```bash
cd tools/unidbg
./run.sh build
"$JAVA_HOME/bin/java" -cp 'out;lib/*;src' SignService < logs/signservice-smoke-in.txt \
    | tee logs/signservice-smoke-out.txt
```

预期第一行 `{"ok":true,"op":"ready","saltLen":33}`，第三行 `value` 为
`2slhe02lsfiwowlcixisla_sls-_slaor`，第 4 行 `envelopeLen` 1268，第 6 行 `tokenSign` 为
`ae223bb69d51a94ce119bf03406b104e`。每次运行的 `d` 段与 `h` 段都会变；第 5 行的 `envelopeLen`
可能是 1484 或 1504。
