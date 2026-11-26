---
name: android-layer-map
description: 官方原生层网络栈事实：拦截器链、@ApiCrypto 兜底死逻辑、错误码映射、DeviceId 推导、登录状态机、token 落盘
updated: 2026-11-27
---

# 官方原生层（Java MVI）网络栈事实

## 拦截器链（固定顺序）

`超时 → 错误映射 → 头部(OooO0OO) → CommonEncryptionInterceptor`。加密拦截器做三件事：headerSign（Gson(header map) → 白盒加密）、body 加密（`Content-Type: application/json*` 才生效）、响应解密（失败回退原文，空结果也回退原文）。HostnameVerifier 恒 true + 空 TrustManager = 全信任 TLS（抓包前提）。

## `@ApiCrypto` 与 NORMAL_URL

- 策略读取：先看 `@ApiCrypto` 注解（运行时 `RUNTIME`），没有则按 URL 兜底。
- **NORMAL_URL 兜底判定是死逻辑**：循环里命中置 `z=true`，循环结束后无条件 `z=false`——**恒返回 false**，实际全部走加密。19 条 NORMAL_URL 名单在 Java 运行时不起作用，但经 `NativeNetworkPlainBodyPaths` 喂给 Flutter bootstrap 仍生效（[[flutter-aot-map]]）。
- 16 处显式 `@ApiCrypto(decryptResponse=false, encryptBody=false)` 全是 `@Url` 外链与渠道接口。**业务端点没有一条是明文**。

## 错误码映射（集中在 `o00OoOO/OooOOOO`）

401 清登录态 + 触发重登标志；402/404 各有文案；SocketTimeout 与 ConnectException 都映射 400（**必须看 message 区分**）；主动取消不抛 ApiException。业务码表见 [[api-contract-basics]]。

## 登录编排

- 登录按钮 → `goLogin` 是 **native 方法**（静态不可判，`loginType=1` confirmed）。
- 登录错误码状态机：18001/18002/18003/18010/18011 + 10504（文案映射从分支字符串读出，触发条件未验证）。`loginType=0` 自动登录；`authorizeLogin` 的 loginType 是第三方类型（QQ=1/WX=2），同名不同义。
- token 落盘：SharedPreferences `share_date`，键 `http_token`/`http_uid`，SP 主存 + UserInfo 内存副本、**无 refresh_token**——401 = 清态重登。
- GeeTest 三条独立触发路径：登录 checkGeeUse / 跑单上传 gtCheckFailed / GeeGuard 态势 submitReceipt（自动化见 [[geetest-automation]]）。

## 其他契约点

- 两套头：lite 12 项 / 全量 20 项；头字段全表见 [[api-contract-basics]]。
- Root 检测 6 项或运算，单点 `core/o00oO0o.OooOo()`，反制成本低。
- 隐患备忘：`CommonEncryptionInterceptor` 的 FormBody 分支会丢 body（业务接口全 JSON 现状不触发）；`SecretInfoFactory` 非 "ajm" 一律 netease（返回值被丢弃）。
- 跑步定位链：只有高德 AMap SDK；主坐标 GCJ-02（[[geo-datums]]）；App 无手写火星坐标公式（转换委托 AMap `CoordinateConverter`）。模拟定位 `setMockEnable(true)` **照收不丢**，靠 `mockGpsStrategy/mockGpsProbability/disToRealLocation` 标记后交服务端；反作弊查询 `POST api/v670/runnings/hardware/antCheating/details` body 只有 `rrid`。
