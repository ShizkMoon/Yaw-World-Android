---
name: login-flow-contract
description: 登录三步契约：同一 uuid 贯穿 checkGeeUse→GeeTest→geevalidate→login，body 字段序与错误码
updated: 2026-11-26
---

# 登录契约（`/api/v70100/login`）

## 三步流程，同一个 uuid

```text
uuid = UUIDv4()（每次登录尝试新生成，不持久化，失败/取消后丢弃）
POST api/v65/security/checkGeeUse   {username, uuid, unid:"", type:2}
  ├─ data=true  → 跳过验证码，直接 login（不发 geevalidate）
  └─ data=false → GeeTest v4（captcha id 3b02ad39bd099fd3a8336d9347a189ab，
                   取 lot_number/captcha_output/pass_token/gen_time 四字段）
                 → POST api/v70270/security/geevalidate（九字段见下）→ data 非空即过
POST api/v70100/login  (Basic auth)  → error=10000 成功
```

**`checkGeeUse` 的布尔是反向的**：`data=true` = 不需要滑块、`data=false` = 要过滑块（runner 实测：`checkGeeUse 200 data=false → geevalidate 200 → login 200` 打通）。

`geevalidate` body 九字段：`{lotNumber, captchaOutput, passToken, genTime, isOffline:false, osType:0, businessType:0, uuid, username}`——uuid 必须与 checkGeeUse 是同一个（验证状态挂在 uuid 上，换 uuid 等于白验）。

前两步**不带** Basic Authorization；`/login` 才带。

## login 请求

- `Authorization: Basic base64(UTF8(username:password))`（`Basic` 大写 + 一个空格；不 URL encode、不 md5）。
- body 字段序（官方 put 序，保持一致便于差分）：`loginType`（手动 1 / 自动 0）→ `device_model` → `os_version` → `uuid`（密码登录必带）→ `smscode`（仅短信登录）。
- body 整体做易盾密文加密，不是明文 JSON；响应也先解密失败才回退原文。
- headerSign 覆盖**含 Authorization 的全部头**（见 [[api-contract-basics]]）。

## 错误码

- 缺 `uuid` → `11307`；uuid 有但无验证状态 → `10003`。**空串 `uuid:""` 视同缺失**（回 11307 不是 10003）；`loginType` 发字符串 `"1"` 也 11307——结构/类型校验先于验证检查；`smscode:""` 官方不写入 body。
- 账号类：`18001` 密码错、`18002` 不存在、`18003` 是学号需手机号、`18010/18011` 账号异常、`10504` 需特别提示。
- 同一账号一小时内二次登录 → `10121`（单设备保护）；重登要等冷却或在原设备退出。

## 未确认项

服务端 uuid 的 TTL 与一次性边界（按一次性、短生命周期处理）；登录响应体字段表（用 `user/info` 的 UserInfo 字段表，不假设逐字段一致）。
