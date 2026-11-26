---
name: flutter-aot-map
description: 官方 Flutter 层协议事实：native_network_channel 委派、bootstrap 字段、加密闸门布尔式、OBS 预签名链、负证据清单
updated: 2026-11-26
---

# 官方 Flutter 层（Dart AOT）协议事实

> Blutter 恢复 1103 个 asm（应用代码 218），样本口径 Dart 3.6.1 / arm64 compressed-pointers。**护栏：blutter 地址 = vaddr = 文件偏移仅对该构建成立，换版本全部失效。**

## 全部请求走原生通道

Flutter 不自己发网络：全部请求走 `ApiService.get/post → _request → _send`，传输层是 dart:io（无 OkHttp）。`_send` 只按 `bootstrap.flags.encipherEnabled` 选 `_dioCipher/_dioPlain`。请求头、登录态、加解密全在原生 `native_network_channel`（MethodChannel）：Dart 只传 `method/domain/path/headers/bodyText/needEncryptBody`，拿回 `finalHeaders/finalBodyText/needDecryptResponse/resolvedUrl`。**通道 op 三件套**：`prepared_security`（inbound，回 headers/body）、`common_param_headers`（outbound，参数 `resolvedUrl` → 回 `headers`）、`decrypt_response`（inbound，`rawText` → 回 `text`）。`domainType`/`relativePath` 放进 `Options.extra` 携带。

## bootstrap 字段分组

`domains{run, discovery, dataCollection, activity, partner}`、`auth{uid, token, loggedIn}`、`device`、`flags`。domains 值由原生下发，不在 Dart 对象池。

## 加密闸门

`gatewayNeedEncryptBody = !skipBodyEncryption && !(body 非空且 method≠GET) && !plainBodyPathMatches`；明文白名单两条：`/api/v4/upload/image/2`、`/api/v70300/dynamic/exposure`。401 不跳登录页：`notify_http_unauthorized` 经 `host_action` 通知原生清态。

## OBS 上传不是客户端 HMAC

`POST /api/obs/temporary/url` 换 `signedUrl + actualSignedRequestHeaders` 再 PUT；Dart 里唯一 SHA-256 只用于日志。原生侧的 `compose()` 字节级契约见 [[native-so-boundaries]]。

## 负证据（confirmed）

Dart 侧**没有**登录、选老师、选课程、跑步上传接口。Flutter 只有两个跑步接口（`community/dynamic/running/record`、`runnings/get_one_record`）+ 两个用户资料接口。`open_member_center` 是原生账号中心入口（likely）。Flutter 侧端点目录 69 条在 `analysis/api/endpoint-catalog.json`。

两个跑步接口的静态契约：`community/dynamic/running/record` 是 **discovery 域**、body `{pageNum, pageSize:40}`（列表）；`get_one_record` 是 **v70260**（Java 侧同资源是 v70320），body `{rrid, uuid, calculateBadge:false}`。另有原生学期目标桥 `share_channel` + `get_semester_goal`（Flutter 侧学期目标经它取，与 Java 链 `home/page` 不矛盾）。`RunRecordListItem.fromJson` 读卡路里时多别名并存：`calorie/calories/calory/consume/kcal`。
