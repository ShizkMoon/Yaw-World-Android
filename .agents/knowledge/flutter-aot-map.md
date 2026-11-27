---
name: flutter-aot-map
description: 官方 Flutter 层协议事实：native_network_channel 委派、bootstrap 字段、加密闸门布尔式、OBS 预签名链、负证据清单
updated: 2026-11-28
---

# 官方 Flutter 层（Dart AOT）协议事实

> Blutter 恢复 1103 个 asm（应用代码 218），样本口径 Dart 3.6.1 / arm64 compressed-pointers。**护栏：blutter 地址 = vaddr = 文件偏移仅对该构建成立，换版本全部失效。**

## 全部请求走原生通道

Flutter 不自己发网络：全部请求走 `ApiService.get/post → _request → _send`，传输层是 dart:io（无 OkHttp）。`_send` 只按 `bootstrap.flags.encipherEnabled` 选 `_dioCipher/_dioPlain`。请求头、登录态、加解密全在原生 `native_network_channel`（MethodChannel）：Dart 只传 `method/domain/path/headers/bodyText/needEncryptBody`，拿回 `finalHeaders/finalBodyText/needDecryptResponse/resolvedUrl`。**通道 op 三件套**：`prepared_security`（inbound，回 headers/body）、`common_param_headers`（outbound，参数 `resolvedUrl` → 回 `headers`）、`decrypt_response`（inbound，`rawText` → 回 `text`）。`domainType`/`relativePath` 放进 `Options.extra` 携带。

关键调用点（该构建的 vaddr，换版本全部失效）：`_request` 0x3de43c、`_send` 0x3de8f4、`_dioPlain` 0x408ef8、`_dioCipher` 0x409d44、`NetDioFactory::create` 0x408f3c、`NativeNetworkBridge::getBootstrapConfig` 0x40a150、`CommonParamInterceptor::onRequest` 0x8b7ebc、`CommonEncryptionInterceptor::onRequest/onResponse` 0x8b8760/0x8bba1c、原生侧 0x8b8f44/0x8bbd18。

## bootstrap 字段分组

`domains{run, discovery, dataCollection, activity, partner}`（原生 JSON key 即这五个）、`auth{uid, token, loggedIn}`、`device{rawDeviceId, deviceId, deviceName, osVersion}`、`flags{encipherEnabled, httpLog, plainBodyRelativePaths, plainBodyUrlContainsFragments}`、另有 `environment` 与 `serverTimeMillis`。domains 值由原生下发，不在 Dart 对象池（libapp.so 里有裸 iydsj.com 片段但无 Dart xref）。

## 加密闸门

`gatewayNeedEncryptBody = !skipBodyEncryption && !(body 非空且 method≠GET) && !plainBodyPathMatches`（`NetworkRequestUtils` 0x8b9578/0x8b9808；语义标签 needEncryptBody 是原生定义的，该构建里非 GET 非空 body 实测产出 needEncryptBody=false）。明文白名单两条：`/api/v4/upload/image/2`、`/api/v70300/dynamic/exposure`。401 不跳登录页：401 先过 `NetExceptionInterceptor`（`_beanForHttpCode` 回「失效异常」），再由 `_dioPlain` closure 清 bootstrap 静态并调 `notifyHttpUnauthorized`，经 `host_action` 通知原生清态并持有登录跳转。

## OBS 上传不是客户端 HMAC

`POST /api/obs/temporary/url` 换 `signedUrl + actualSignedRequestHeaders` 再 PUT；Dart 里唯一 SHA-256 是 `_obsSignDataDigest`（0x60bfac），格式化 utf8Len 与 sha256 供日志/比对，不是 HMAC 也不是请求签名；全 asm 无 HMAC/MD5/SHA1 符号（穷举 rg 确认）。预签名调用点：`obsRequestSignedPut` 0x60b0f4、`obsPutSignedFile` 0x60a6a0。原生侧的 `compose()` 字节级契约见 [[native-so-boundaries]]。

## 负证据（confirmed）

Dart 侧**没有**登录、选老师、选课程、跑步上传接口（218 个应用 asm 文件穷举：无登录类/路由/`/api` 登录路径；选老师选课只有 MIME 串 `application/vnd.smart.teacher`）。`open_member_center` 是原生账号中心入口（`MemberCenterLauncher::open` 0x6d8944，host_action_channel；是否即登录页 likely 而非实锤）。`h5.gxapp.iydsj.com/gxapp/school/index.html` 只是 `QrImageView` 的默认数据，不是 API 链。Flutter 侧端点 69 条，分布见 [[api-endpoint-contracts]]「89 条全景表」。另有两个 Flutter 专属桥：`share_channel` + `get_semester_goal`（`NativePublishPostBridge::getSemesterGoal` 0x60f0c0，原生算学期目标给海报用）与学期进度公式 `semesterProgress = (semesterKm/semesterGoalKm).clamp(0,1)`（`SharePosterData` 0x7892fc，字段名映射 likely）。`signinState` 是个人资料打卡状态字段，不是登录 API 证据。

两个跑步接口的静态契约：`community/dynamic/running/record` 是 **discovery 域**、body `{pageNum, pageSize:40}`（列表）；`get_one_record` 是 **v70260**（Java 侧同资源是 v70320），body `{rrid, uuid, calculateBadge:false}`。另有原生学期目标桥 `share_channel` + `get_semester_goal`（Flutter 侧学期目标经它取，与 Java 链 `home/page` 不矛盾）。`RunRecordListItem.fromJson` 读卡路里时多别名并存：`calorie/calories/calory/consume/kcal`。

## Flutter 侧实体键清单（mock_data.dart 实测，confirmed）

三个 Flutter 实体的 `observed_json_keys`（出处 `demo/mock/mock_data.dart` 与 `running_record_api.dart`，该构建类地址 0x40b2c8 / 0x3dc988 / 0x56ab60）：

- `UserHomePageBaseInfo`（30 键）：gender, name, personalSign, campusName, departmentName, enrollmentYear, uid, avatar, userAvatar, headIcon, headUrl, icon, registerDays, runCountCalorie, runCountConsume, runCountLength, runCountTime, run_count_consume, run_count_length, run_count_time, totalRunCalories, totalRunMeters, totalRunSeconds, sameSchool, status, ip, backgroundUrl, bgUrl, bIcon, bicon——学校相关只有 `campusName/departmentName/enrollmentYear` 三个。
- `UserHomePageExtendedInfo`（37 键）：continueDays, cumulativeRunCalories, cumulativeRunMeters, cumulativeRunSeconds, dynamicCount, dynamic_count, fansNum, headPendantUrl, interestNum, interestStatus, invitationCopy, invitationLink, inviteId, inviteStatus, logo, point, praiseNum, privilegeUser, privilegeUserStatus, rank, rankName, runCount*（同上六别名）, signinState, talent, totalRun*, totalTimes, authorType, author_type。`signinState` 是打卡状态不是登录证据。
- `RunRecordListItem`（16 键）：rrid, uuid, totalDis, totalTime, totalSteps, totalAscent, avgStepFreq, avgPower, speed, sportType, runModeEnum, calorie, calories, calory, consume, kcal。
