# Dart AOT API 地图：libapp.so / libflutter.so

本文只描述 `analysis/libs/arm64-v8a/libapp.so` 与 `libflutter.so` 中能静态确认的 Dart AOT 代码。原生 Java/Kotlin（含壳内 dex）、`libswsport.so` 等不在本次取证范围内；凡跨到 `native_network_channel` 的结论都明确标成“原生边界”。

## 结论摘要

- 【confirmed】样本是 Dart 3.6.1、snapshot `f956f595844a2f845a55707faaaa51e4`、arm64、compressed-pointers；Blutter 成功恢复 1103 个 asm 文件，其中 `sportworld_flutter` 应用代码 218 个。
- 【confirmed】Flutter 侧所有业务请求都走 `ApiService.get/post` → `_request` → `_send`；`_send` 根据宿主下发的 `flags.encipherEnabled` 选择 `_dioCipher` 或 `_dioPlain`。
- 【confirmed】请求头、登录态下发、整包加密/签名、响应解密全部由原生 `native_network_channel` 完成；Dart 侧只传 `method/domain/path/headers/bodyText/needEncryptBody`，拿回 `finalHeaders/finalBodyText/needDecryptResponse/resolvedUrl`。
- 【confirmed】Dart AOT 中没有登录接口、登录页面或选课/选老师接口。登录态来自宿主 bootstrap 的 `auth.uid/token/loggedIn`；401 时 Dart 只通知原生 `notify_http_unauthorized`。
- 【confirmed】校园跑/跑步记录在 Flutter 侧只有两个接口：记录列表 `POST /api/v70380/community/dynamic/running/record`（discovery）和单条详情 `POST /api/v70260/runnings/get_one_record`（run）。
- 【confirmed】用户/学校资料来自 `GET /api/v70300/user/homePageBaseUserInfo` 与 `GET /api/v70380/user/homePageExtendedInfo`；学校字段是 `campusName/departmentName/enrollmentYear`，不是独立的“学校 API”。
- 【confirmed】OBS 上传不是客户端 HMAC：客户端 `POST /api/obs/temporary/url` 换取 `signedUrl + actualSignedRequestHeaders`，再直接 PUT；Dart 里唯一的 SHA-256 只用于日志比对。
- 【likely】`open_member_center` 是原生账号中心入口，可能承载登录/切换账号；仅凭 libapp/libflutter 不能证明它就是登录页。

## 1. 样本与工具链

### 1.1 样本

| 项 | 值 |
| --- | --- |
| 包名 | `com.zjwh.android_wh_physicalfitness` |
| 版本 | 7.3.93 (407) |
| libapp.so SHA-256 | `b4c6738f94b4c6e562a5a73e9c84620cc47d8f73bf1836e379fca6ed170020d2` |
| libflutter.so SHA-256 | `488f148f6e99099e980f80388850d194d9e3b8b69bea8285b0825e4feb8fa5f7` |
| libapp 大小 | 9,634,720 bytes |
| libflutter 大小 | 10,814,048 bytes |
| ELF | ELF64 / AArch64 / DYN |

原始输出：`analysis/dump/evidence/00-elf-and-hashes.txt`。

### 1.2 Blutter

- 仓库：`/home/shizuku/agent-src/tools/blutter`
- commit：`4a60ac648bf448c5a7596437243bcd0b9376fdf0`
- Python：3.12.15（uv venv）
- CMake 4.4.4 / Ninja 1.13.2 / GCC 16.2.0
- capstone 5.0.9 / ICU 78.3（Nix store）

构建命令（wrapper 已把 NixOS 的 ICU 多输出和 capstone 头文件路径补齐）：

```bash
cd /home/shizuku/agent-src/tools/blutter
./run-blutter.sh \
  /home/shizuku/Repo/sports-world-campus-analysis/analysis/libs/arm64-v8a \
  /home/shizuku/Repo/sports-world-campus-analysis/analysis/dump/blutter
```

成功标志：

```text
Dart version: 3.6.1, Snapshot: f956f595844a2f845a55707faaaa51e4, Target: android arm64
flags: product no-code_comments no-dwarf_stack_traces_mode dedup_instructions no-tsan no-msan arm64 android compressed-pointers
```

原始输出：`analysis/dump/blutter-build.log`、`analysis/dump/evidence/08-toolchain.txt`。

### 1.3 构建期踩到的两个坑

**【confirmed】** 第一次 CMake 配置失败：

```text
Failed to find all ICU components (missing: ICU_INCLUDE_DIR ICU_LIBRARY uc)
```

NixOS 把 ICU 的头文件和库拆在不同的 store 输出里。wrapper 用 `.deps/include` 与 `.deps/lib` 两个符号链接拼出一个完整前缀，并设置 `ICU_ROOT` / `CMAKE_PREFIX_PATH`。可复现的原始报错在 `analysis/dump/evidence/09-icu-repro.txt`。

**【confirmed】** 第二次编译失败：

```text
Disassembler.h:2:10: fatal error: capstone.h: No such file or directory
```

原因是 pkg-config 的 `Cflags` 指向 `<prefix>/include/capstone`，而 CMake 实际只传了 `<prefix>/include`。wrapper 额外设置 `CPLUS_INCLUDE_PATH=<prefix>/include/capstone`，运行时再补 `LD_LIBRARY_PATH`。原始编译失败行在 `analysis/dump/blutter-build.log:697-786`。

## 2. AOT 结构

**【confirmed】** `analysis/dump/blutter/asm/` 共 1103 个文件；应用自身代码集中在 `asm/sportworld_flutter/`，共 218 个文件：

| 目录 | 文件数 | 内容 |
| --- | ---: | --- |
| `api/` | 17 | 业务 API 封装 |
| `base/network/` | 16 | Dio、拦截器、bootstrap、OBS |
| `hybrid/` | 35 | 原生桥、路由、分享、MediaChannel |
| `pages/` | 116 | 页面与分享模板 |
| `services/` | 5 | 埋点、曝光、图片/视频服务 |

对象池与字符串位置以 `analysis/dump/blutter/pp.txt` 的 `[pp+0x...]` 为准；嵌套对象在 `objs.txt`。下文引用字符串时同时给 `pp` 偏移和 asm 地址。

## 3. 网络总链路

### 3.1 调用图

```text
业务 API (UserHomePageApi / RunningRecordApi / ...)
  -> ApiService.get()   0x3de3c4   (domain 固定 discovery)
  -> ApiService.post()  0x40e850   (显式 domain)
  -> ApiService._request() 0x3de43c
       - _ensureBootstrap() 0x409ef8
       - getBaseUrl()       0x409e68
       - Options(extra={domainType, relativePath})
  -> ApiService._send() 0x3de8f4
       - encipherEnabled == true  -> _dioCipher 0x409d44
       - encipherEnabled == false -> _dioPlain  0x408ef8
  -> NetDioFactory.create() 0x408f3c
       - NetExceptionInterceptor
       - CommonParamInterceptor
       - CommonEncryptionInterceptor (仅 cipher Dio)
       - RetrofitStyleHttpLogInterceptor
```

`ApiService._request` 把 `domainType` 与 `relativePath` 放进 Dio `Options.extra`：

```text
0x3de62c  r2 = "domainType"
0x3de650  r2 = "relativePath"
```

`_send` 读取 bootstrap 的 `encipherEnabled`：

```text
0x3de930  LoadField r4 = bootstrap->field_23
0x3de93c  InitLateStaticField(0xdb4)  // _dioCipher
0x3de960  InitLateStaticField(0xdb0)  // _dioPlain
```

### 3.2 Bootstrap

**【confirmed】** `ApiService.initialize()`（`0x409f84`）调用：

```text
NativeNetworkBridge.getBootstrapConfig()  0x40a150
  -> MethodChannel("native_network_channel").invokeMethod("get_bootstrap_config")
```

返回对象由 `NativeNetworkBootstrapConfig.fromMap()`（`0x40a518`）解析，字段：

| 分组 | 字段 | 证据 |
| --- | --- | --- |
| `domains` | `run` / `discovery` / `dataCollection` / `activity` / `partner` | `ApiDomainType.tryParse` 0x40af90；fromMap 0x40a518 |
| `auth` | `uid` / `token` / `loggedIn` | `0x40a9c8` / `0x40aa34` / `0x40aa6c` |
| `device` | `rawDeviceId` / `deviceId` / `deviceName` / `osVersion` | `0x40aacc` / `0x40ab08` / `0x40ab40` / `0x40ab78` |
| `flags` | `encipherEnabled` / `httpLog` / `plainBodyRelativePaths` / `plainBodyUrlContainsFragments` | `0x40abc0` / `0x40abf0` / `0x40ac5c` / `0x40ac8c` |
| 其他 | `environment` / `serverTimeMillis` | `0x40a900` / `0x40a93c` |

**【confirmed】** Blutter 导出的 Dart 对象池里没有 `domains` map 的主机名值；`domains` 由原生运行时下发。`libapp.so` 原始字符串中能看到 `iydsj.com` 片段，但没有对应的 Dart 调用链，不能据此反推 domain 映射。`ApiService.getBaseUrl()`（`0x409e68`）只是从 `ApiService` 静态 bootstrap 对象的 map 里按 `ApiDomainType` 取值。

### 3.3 拦截器顺序

**【confirmed】** `NetDioFactory.create()`（`0x408f3c`）先放入 `NetExceptionInterceptor`、`CommonParamInterceptor`；当 `encipher` 参数为 true 时追加 `CommonEncryptionInterceptor`；最后追加 `RetrofitStyleHttpLogInterceptor`。

```text
0x40900c  getInterceptorNetException
0x409020  getInterceptorCommonParam
0x409078  getInterceptorCommonEncryption   // only when encipher
0x409104  getInterceptorHttpLog
```

因此：

- `_dioPlain`：异常 → 公共参数 → HTTP 日志。
- `_dioCipher`：异常 → 公共参数 → 加密/签名 → HTTP 日志。

## 4. 请求头与签名

### 4.1 公共请求头

**【confirmed】** `CommonParamInterceptor.onRequest()`（`0x8b7ebc`）不自己拼 header，而是把解析后的 URL 交给原生：

```text
0x8b7f60  NativeNetworkBridge.buildCommonParamInterceptorHeaders(url)  // 0x8b80cc
0x8b7ffc  RequestOptions.headers = nativeHeaders
```

原生调用参数：

```json
{"op": "common_param_headers", "resolvedUrl": "<url>"}
```

通道：`native_network_channel`；方法：`network_outbound`；返回：`{"headers": { ... }}`。

【confirmed】Dart 侧不包含 `authorization`、`deviceId` 等 header 的拼装逻辑；这些值来自原生。`pp.txt` 里的 `"authorization"`（`[pp+0x10eb0]`）与 `"proxy-authorization"`（`[pp+0x10ea8]`）位于 `dart:_http` 的 header/认证处理上下文，不是业务 header 构造证据。

### 4.2 整包安全处理

**【confirmed】** `CommonEncryptionInterceptor.onRequest()`（`0x8b8760`）：

1. 读 `RequestOptions.extra["skipEncryption"]`；为 true 时只补公共头并 `next()`。
2. 读 `extra["domainType"]`、`extra["relativePath"]`、`extra["skipBodyEncryption"]`。
3. `NetworkRequestUtils.encodeBody(body)`（`0x8b9888`）把 Map/List 编成 JSON 字符串，String 原样，`null` 为空串。
4. `NetworkRequestUtils.gatewayNeedEncryptBody()`（`0x8b9578`）决定 `needEncryptBody`。
5. 调原生 `prepared_security`。
6. 用返回值覆盖 `headers`、`body`、`extra["needDecryptResponse"]`、`resolvedUrl`。

原生调用参数：

```json
{
  "op": "prepared_security",
  "method": "GET|POST|PUT|DELETE",
  "domain": "ApiDomainType",
  "path": "<relativePath>",
  "headers": {"...": "..."},
  "bodyText": "<encoded body>",
  "needEncryptBody": true
}
```

原生返回字段：

```text
finalHeaders / finalBodyText / needDecryptResponse / resolvedUrl / debug
```

符号与地址：

```text
CommonEncryptionInterceptor::onRequest                 0x8b8760
NativeNetworkBridge::getInterceptorPreparedRequestSecurity 0x8b8f44
NativePreparedRequestSecurity.fromMap                  0x8b90fc
```

### 4.3 `needEncryptBody` 的实际布尔式

**【confirmed】** 指令级还原：

```text
gatewayNeedEncryptBody =
    !skipBodyEncryption
    && !shouldEncryptBody(bodyText, method)
    && !plainBodyPathMatches(relativePath)

shouldEncryptBody =
    bodyText.isNotEmpty && method != "GET"
```

证据：

```text
0x8b9598  tbnz w5,#4        ; skipBodyEncryption == false?
0x8b95ac  bl shouldEncryptBody
0x8b95b0  tbz w0,#4         ; if shouldEncryptBody true -> return false
0x8b95c8  bl plainBodyPathMatches
0x8b9848  r16 = "GET"
0x8b9864  eor x1,x0,#0x10   ; invert equality
```

【likely】在这个构建里，非 GET 且 body 非空时 `needEncryptBody=false`；GET 空 body 且路径不在 plain 白名单时 `needEncryptBody=true`。字段名是 `needEncryptBody`，但最终是否加密由原生解释；不要把这里的布尔式直接当成“POST body 一定加密”。

### 4.4 响应解密

**【confirmed】** `CommonEncryptionInterceptor.onResponse()`（`0x8bba1c`）：

- `extra["skipEncryption"] == true` → 直接 `next()`。
- 先尝试 `_tryDecodeJsonEnvelope()`（`0x8bbe3c`），已经是 JSON 就不解密。
- 否则读 `extra["needDecryptResponse"]`；为 true 时调：

```json
{"op": "decrypt_response", "rawText": "<body>"}
```

通道 `native_network_channel` / 方法 `network_inbound`，返回 `{"text": "<plaintext>"}`。符号：`NativeNetworkBridge::getInterceptorDecryptResponse`（`0x8bbd18`）。

### 4.5 OBS 上传签名

**【confirmed】** 不是客户端 HMAC。链路：

```text
obsUploadSignedPutAndCdnUrl 0x60a570
  -> obsRequestSignedPut 0x60b0f4
       POST /api/obs/temporary/url   (domain = run)
       body: {bucketName, objectKey, method:"Put", contentType}
       response: {signedUrl, actualSignedRequestHeaders}
  -> obsPutSignedFile 0x60a6a0
       PUT signedUrl, headers = actualSignedRequestHeaders
```

证据：

```text
0x60b144  "bucketName"
0x60b158  "objectKey"
0x60b178  "Put"
0x60b184  "contentType"
0x60b21c  "/api/obs/temporary/url"
0x60b224  Obj!ApiDomainType@8b0861   ; run
0x60b634  "signedUrl"
0x60b660  "actualSignedRequestHeaders"
```

`_obsSignDataDigest()`（`0x60bfac`）只做：

```text
"utf8Len=" + utf8Bytes.length + " sha256=" + sha256(utf8Bytes)
```

它是日志/比对用的摘要，不是请求签名。**【confirmed】** 全量 `rg -i 'hmac|sha1|md5|sha256' asm/sportworld_flutter` 只命中 OBS 这一处 SHA-256。

## 5. 登录链路

### 5.1 结论

**【confirmed】** Dart AOT 没有登录接口。218 个应用 asm 文件里没有 `login/signin/sign_in/log_in` 的类、路由或 `/api` 路径；唯一命中是 `UserHomePageExtendedInfo` 的 `"signinState"`（`0x3dcc00`，`[pp+0xfe98]`），它是资料页状态字段，不是登录接口。

原始负证据：`analysis/dump/evidence/05-negative-login-teacher-course.txt`。

**【confirmed】** 作为对照，`analysis/strings/classes.strings.txt`（dex 字符串）里能看到 `/api/v70240/run/pv`、`/api/v70380/run/alipay/auth`、`/api/v76/startup/pv`，但 `libapp` 对象池里没有对应 xref。这些路径属于原生/dex 侧，不应写进 Flutter API 调用链。

### 5.2 登录态来源

**【confirmed】** `CurrentUserProvider._load()`（`0x3dc2a0`）在启动时读 bootstrap：

- 未登录时打印 `[CurrentUserProvider] 当前未登录，清空用户信息`（`0x3dc380`）。
- 已登录时用 `auth.uid` 拉用户资料。

`auth` 对象的字段来自 `get_bootstrap_config`：`uid` / `token` / `loggedIn`（`0x40a9c8` / `0x40aa34` / `0x40aa6c`）。

### 5.3 401 失效链

**【confirmed】** 401 不会在 Dart 里跳登录页，而是通知原生：

```text
NetExceptionInterceptor.onResponse 0x8bbff4
  -> HTTP 401 -> _beanForHttpCode("失效异常") 0x8bc284
  -> callback field_7 (ApiService._dioPlain closure 0x409838)
  -> NativeNetworkBridge.notifyHttpUnauthorized 0x409878
  -> postNetworkAction 0x4098cc
  -> native_network_channel.network_outbound
     {"op":"host_action","action":"notify_http_unauthorized"}
```

证据：

```text
0x8bc2cc  r0 = 401
0x8bc2d4  "失效异常" [pp+0x132f8]
0x8bc094  ClosureCall
0x409920  "notify_http_unauthorized" [pp+0x12230]
```

### 5.4 原生账号中心入口

**【confirmed】** `MemberCenterLauncher.open()`（`0x6d8944`）：

```text
HybridHostActionLauncher.invoke("open_member_center") 0x57eb5c
  -> MethodChannel("host_action_channel").invokeMethod("invoke",
       {"tag":"open_member_center"})
```

证据：`0x6d8958 r1 = "open_member_center"`（`[pp+0x212b8]`）；`host_action_channel` 在 `pp.txt:19263`。

【likely】这是原生账号中心；它是否就是登录/验证码/切校入口，libapp 内没有足够证据，需动态抓 `host_action_channel` 或反编译壳内 dex。

## 6. 用户与学校

### 6.1 调用链

```text
CurrentUserProvider._load 0x3dc2a0
  -> UserHomePageApi.fetchUserHomePageBaseInfo(uid) 0x40b11c
       GET /api/v70300/user/homePageBaseUserInfo?uid=<uid>
       -> UserHomePageBaseInfo.fromJson 0x40b2c8
  -> UserHomePageApi.fetchUserHomePageExtendedInfo(uid) 0x3dc8a0
       GET /api/v70380/user/homePageExtendedInfo?uid=<uid>
       -> UserHomePageExtendedInfo.fromJson 0x3dc988
```

【confirmed】模型定义确实落在 `demo/mock/mock_data.dart`（历史路径），不是运行时 mock 数据；API 层直接引用该文件里的 `fromJson`。

【confirmed】`fetchUserHomePageBaseInfo` 在不传 `uid` 时会先比较静态缓存里的当前用户，命中则直接返回缓存；否则发请求。请求参数只有 `uid`。

```text
0x40b230  r2 = "uid"
0x40b240  r1 = "/api/v70300/user/homePageBaseUserInfo"  [pp+0x122c8]
0x40b250  r0 = ApiService.get
```

### 6.2 学校字段

**【confirmed】** `UserHomePageBaseInfo.fromJson()`（`0x40b2c8`）按以下 JSON key 取值：

```text
gender, name, personalSign, campusName, departmentName, enrollmentYear,
uid, avatar, userAvatar, headIcon, headUrl, icon, registerDays,
runCountCalorie, runCountConsume, runCountLength, runCountTime,
run_count_consume, run_count_length, run_count_time,
totalRunCalories, totalRunMeters, totalRunSeconds,
sameSchool, status, ip, backgroundUrl, bgUrl, bIcon, bicon
```

学校相关位置：

```text
0x40b394  "campusName"      [pp+0x122e0]
0x40b404  "departmentName"  [pp+0x122f8]
0x40b470  "enrollmentYear"  [pp+0x12310]
0x40b600  "sameSchool"      [pp+0x12358]
```

【confirmed】没有独立的“学校详情/学校列表”Dart API；学校信息是用户资料响应的一部分。

### 6.3 学期目标

**【confirmed】** `NativePublishPostBridge.getSemesterGoal()`（`0x60f0c0`）通过 `share_channel` 调原生：

```json
{"tag": "get_semester_goal"}
```

通道 `share_channel`（`pp.txt:17498`），方法 `invoke`。返回的 Map 被用于 `semesterGoalKm` / `semesterKm`。

**【confirmed】** `SharePosterData.semesterProgress`（`0x7892fc`）的算术：

```text
(SharePosterData.field_6f / SharePosterData.field_73).clamp(0, 1)
```

`0x789354 fdiv`，`0x789380/0x789384` 是 `0.0/1.0` 边界，`0x789388 clamp`。**【likely】** 字段名映射为 `field_6f=semesterKm`、`field_73=semesterGoalKm`；布局本身已确认，名称顺序来自同文件的 `semesterKm/semesterGoalKm` 字符串与赋值上下文。

## 7. 校园跑与跑步记录

### 7.1 记录列表

**【confirmed】** `RunningRecordApi.fetchRecords(pageNum)`（`0x56a2e4`）：

```text
POST /api/v70380/community/dynamic/running/record
domain = discovery
body = {"pageNum": <int>, "pageSize": 40}
```

证据：

```text
0x56a330  "pageNum"
0x56a35c  "pageSize"
0x56a368  mov x16,#0x28          ; 40
0x56a380  "/api/v70380/community/dynamic/running/record" [pp+0x1c7a0]
0x56a388  Obj!ApiDomainType@8b0881  ; discovery
0x56a394  ApiService.post
```

返回 `RunRecordListPageResult`：一个不可变列表 + 一个 bool（分页状态；字段名未导出）。`RunRecordListItem.fromJson`（`0x56ab60`）读取：

```text
rrid, uuid, totalDis, totalTime, totalSteps, totalAscent,
avgStepFreq, avgPower, speed, sportType, runModeEnum,
calorie, calories, calory, consume, kcal
```

### 7.2 单条详情

**【confirmed】** `RunningRecordApi.getOneRecord(rrid, uuid)`（`0x5ffdf8`）：

```text
POST /api/v70260/runnings/get_one_record
domain = run
body = {
  "rrid": <int>,
  "uuid": "<trimmed uuid or empty string>",
  "calculateBadge": false
}
```

证据：

```text
0x5ffe58  "rrid"
0x5ffe80  "uuid"
0x5ffee4  "calculateBadge"
0x5ffef0  false
0x5fff08  "/api/v70260/runnings/get_one_record" [pp+0x1bcf8]
0x5fff10  Obj!ApiDomainType@8b0861  ; run
0x5fff1c  ApiService.post
```

### 7.3 不在 Flutter 里的部分

**【confirmed】** Dart AOT 中没有“开始跑步/结束跑步/上传轨迹”的接口字符串或类。Flutter 只负责社区侧记录列表、单条详情和分享海报。

【likely】实时跑步、轨迹上传、成绩校验由原生实现；证据是 `run` 域由宿主下发、Flutter 仅用 `run` 调 `get_one_record` 和 OBS 预签名，且 `libapp` 没有轨迹上传 endpoint。

## 8. 选择老师 / 课程

**【confirmed】** 218 个应用 asm 文件里没有 `teacher` / `course` 的类、路由或 `/api` 路径；`/api` 字符串表也没有 login/teacher/course 相关端点。

`libapp.strings.txt` 里只有：

```text
application/vnd.smart.teacher
teacher
```

它们是 MIME/文件扩展相关字符串，不是选老师接口。

**【confirmed】** `https://h5.gxapp.iydsj.com/gxapp/school/index.html` 只出现在 QR 库的默认数据构造里：

```text
qr_flutter/src/qr_image_view.dart:380  0x6dc6bc
qr/src/byte.dart:24                    0x672b04
```

它是 `QrImageView` / `QrByte` 的默认 payload，不是学校选择页调用链。不要把它当成“学校 H5 入口”。

【likely】选老师/课程在原生或 H5 容器里，Flutter 只拿到 `campusName/departmentName/enrollmentYear` 和原生的 `get_semester_goal` 结果。下一步应动态 hook `host_action_channel`、`native_network_channel`，或对壳内 dex 做运行时 dump。

## 9. 端点目录

机器可读目录：`analysis/api/endpoint-catalog.json`（69 条 Flutter/Dart 侧端点，全部带 method/domain/path/asm 地址/字符串池偏移；不含原生/dex 端点）。

统计：

| 维度 | 数量 |
| --- | ---: |
| 端点总数 | 69 |
| GET | 19 |
| POST | 50 |
| domain=discovery | 67 |
| domain=run | 2 |

关键端点：

| ID | 方法 | 路径 | domain | 证据 |
| --- | --- | --- | --- | --- |
| `user.home_page_base_info` | GET | `/api/v70300/user/homePageBaseUserInfo` | discovery | `0x40b11c` |
| `user.home_page_extended_info` | GET | `/api/v70380/user/homePageExtendedInfo` | discovery | `0x3dc8a0` |
| `user.is_banned` | GET | `/api/v70300/user/isUserBanned` | discovery | `0x5d0610` |
| `running.record_list` | POST | `/api/v70380/community/dynamic/running/record` | discovery | `0x56a2e4` |
| `running.get_one_record` | POST | `/api/v70260/runnings/get_one_record` | run | `0x5ffdf8` |
| `community.user_feed` | POST | `/api/v70300/community/dynamic/feed/user` | discovery | `0x5e82fc` |
| `upload.obs_temporary_url` | POST | `/api/obs/temporary/url` | run | `0x60b0f4` |

完整列表与请求体见 JSON；没有恢复出参数的端点保留 `params: null`，不猜测。

## 10. 置信度与未决项

| 结论 | 置信度 | 依据 |
| --- | --- | --- |
| Dart 3.6.1 / snapshot / flags | confirmed | `extract_dart_info` + Blutter 输出 |
| ApiService → Dio → 拦截器链 | confirmed | 反汇编地址与调用 |
| 请求头/签名/解密由原生完成 | confirmed | `native_network_channel` 参数与返回字段 |
| `needEncryptBody` 布尔式 | confirmed | 指令级还原 |
| 非 GET body 的最终加密语义 | likely | 由原生解释，Dart 只传布尔 |
| 登录在原生 | confirmed（Dart 无登录）/ likely（具体页面） | 负证据 + auth 字段 + 401 链 |
| `open_member_center` 是登录入口 | likely | 仅见 tag，未见原生实现 |
| 选老师/课程在原生或 H5 | likely | Dart 无路由/接口；仅有学校资料字段 |
| OBS 为服务端预签名 | confirmed | 请求/响应字段 + PUT 链 |
| `signinState` 是签到状态而非登录 | likely | 字段位于资料扩展模型 |

未决：

- 原生 `prepared_security` 的具体签名算法、密钥来源、时间戳/nonce 规则。
- 原生 `common_param_headers` 实际写入了哪些 header 名。
- `open_member_center` 打开的具体 Activity/网页。
- 选老师/课程的真实接口（预计在壳内 dex 或 H5）。
- 实时跑步上传接口与校验逻辑。

## 11. 复现

```bash
# 1. 版本与哈希
sha256sum analysis/libs/arm64-v8a/libapp.so analysis/libs/arm64-v8a/libflutter.so

# 2. Blutter
cd /home/shizuku/agent-src/tools/blutter
./run-blutter.sh \
  /home/shizuku/Repo/sports-world-campus-analysis/analysis/libs/arm64-v8a \
  /home/shizuku/Repo/sports-world-campus-analysis/analysis/dump/blutter

# 3. 关键符号
rg -n 'ApiService::_request|CommonEncryptionInterceptor::onRequest|prepared_security' \
  analysis/dump/blutter/asm/sportworld_flutter

# 4. 端点 xref
cat analysis/dump/evidence/03-api-xrefs.txt

# 5. JSON 校验
python3 -m json.tool analysis/api/endpoint-catalog.json > /dev/null
```

### Blutter 失败时的 fallback

如果同版本 Dart SDK 编译失败，按以下顺序降级，并把完整报错留在 `analysis/dump/`：

1. 用 `--no-analysis` 只导出对象池与符号，先恢复字符串/类名；命令：

```bash
./run-blutter.sh <lib-dir> <out-dir> --no-analysis
```

2. 若 Dart VM 库无法编译，改用 `readelf -s/-r` + `objdump -d` 手工定位 `ApiService::_request` 等符号；Blutter 的 `ida_script/addNames.py` 仍可用于 IDA/Ghidra 批量命名。
3. 若 `libapp.so` 被裁剪导致 Blutter 读不出对象池，先确认 `libflutter.so` 的 Dart 版本与 snapshot hash；版本不匹配时不要混用其他版本的 Dart VM。

本次没有触发 fallback：Blutter 最终成功，输出在 `analysis/dump/blutter/`。

## 12. 证据索引

| 文件 | 内容 |
| --- | --- |
| `analysis/dump/evidence/00-elf-and-hashes.txt` | SHA-256、大小、ELF header、build id |
| `analysis/dump/evidence/01-dart-info.txt` | Dart 版本、snapshot hash、flags |
| `analysis/dump/evidence/03-api-xrefs.txt` | 71 条 path/method/domain/address xref |
| `analysis/dump/evidence/04-key-symbols.txt` | 关键类/方法地址 |
| `analysis/dump/evidence/05-negative-login-teacher-course.txt` | 登录/老师/课程负证据 |
| `analysis/dump/evidence/06-native-bridge.txt` | 通道名、payload、bootstrap/prepared_security |
| `analysis/dump/evidence/07-obs-signing.txt` | OBS 预签名与 SHA-256 证据 |
| `analysis/dump/evidence/08-toolchain.txt` | Blutter commit、依赖、构建命令 |
| `analysis/dump/evidence/09-icu-repro.txt` | NixOS ICU 配置失败复现 |
| `analysis/dump/evidence/10-validation.txt` | JSON 校验、端点数、地址存在性校验 |
| `analysis/dump/blutter-build.log` | 完整构建/运行日志 |
| `analysis/dump/blutter/asm/` | 1103 个反汇编文件 |
| `analysis/dump/blutter/pp.txt` | 对象池与字符串偏移 |
| `analysis/api/endpoint-catalog.json` | 69 条端点目录 |
