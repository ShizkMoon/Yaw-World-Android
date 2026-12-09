---
name: session-coexistence
description: 登录凭证多端共用实测（2026-12-09）：单活跃会话、token 不绑 DeviceId、官版→偏航世界导入可行、官版抓包提取法
updated: 2026-12-09
---

# 登录凭证多端共用（官版 ↔ 偏航世界）

## 服务端会话模型（2026-12-09 iQOO 真机实测）

- **单活跃会话**：同一账号同时只有一个被服务端接受的会话。谁后登录谁占位——模拟器 debug 包登录占位后，官版登录被拒（用户现场目击官版报错界面）；反向同理。
- **并存客户端不同时在线可行**：一侧 logout（`POST api/v6/user/logout`，core `LOGOUT` 端点）立即释放占位，另一侧即可登录/复用。实测 logout 返回 10000 后原 token 立即 401。
- **10121 的实际含义**：不是「异地踢线警告」而是「登录被拒」——后登录方拿不到会话，先登录方的会话不受影响（模拟器占位期间官版被拒，模拟器侧 `user/info` 始终 10000）。

## token 不绑 DeviceId（决定性结论）

同刻两组对照，仅换 `DeviceId` 头（tokenSign/uid/token 三元不变）：

| token | DeviceId | user/info |
| --- | --- | --- |
| 官版 7.4.30 | 官版自己的（`44e***6e7`） | 10000 |
| 官版 7.4.30 | 偏航世界 debug 包的（`95f2***44d`） | 10000 |

服务端对「合法 token + 任意 DeviceId」都放行。**DeviceId 与 token 的绑定只存在于客户端生成侧**（官版按 OAID/时间戳派生、偏航世界每安装随机 32 hex，[[api-contract-basics]]），服务端不校验。deviceId 取舍用户已拍板（2026-12-09）：**一并导入**，对服务端呈现同一设备身份，规避请求指纹聚簇；「每安装随机」性质让位于同设备伪装。

## 端到端验证（2026-12-09 iQOO 实测通过）

官版凭据直接灌进偏航世界 debug 包的两份 prefs（`run-as` 覆写，app 必须 force-stop 后注入）：

- `shared_prefs/session_store.xml`：`session` 键 = UserSession JSON。**`server` 必须填 `https://run.gxapp.iydsj.com`**——`RemoteAuthRepository` 构造时校验 `session.server == SERVER_BASE_URL`，不匹配即 `clear()`（第一次注入 server 空串被启动链清掉，登录页复现）。
- `shared_prefs/device_identity.xml`：`device_id` 键 = 官版 DeviceId（一并导入的落点）。
- JSON 字段：token/uid/account/displayName/school 必填非空（`readSession` 的 takeIf 校验）；displayName/school 取 `user/info` 的 `nickname`/`campusName` 真值；`unid` 字符串。
- 检验结果：冷启动直接进入已登录主页（无登录页），「我的」页刷新出完整个人信息（昵称/实名性别/uid/校区/学院/年级/学期/里程）——`user/info` 经官 token + 官 deviceId 全链走通。

## 官版会话 → 偏航世界导入（凭证导入功能的依据）

- 官版 token 从 PC 协议栈直发 `user/info` 10000 通过（导入即用，无需重新登录）。
- 官版重启冷启动后同一 token 持续活跃——第三方请求不占用、不挤掉官版自己的会话（46+ 请求旁观，官版流量照常）。
- 导入后两端**不能同时活跃**：偏航世界发出请求不会使官版掉线（请求不影响会话），但官版一旦重新登录/官版侧 logout 会使导入的 token 失效；反过来偏航世界若走正式登录也会顶掉官版。这是单活跃会话模型的自然推论，导入功能应在 UI 说明「共用官版登录，不要在官版退出」。
- 风险边界（推断，未实测）：月巡风控若按「token 的请求指纹」（DeviceId/UA/头序）聚簇，同一 token 出现官方 Java 栈与偏航世界 Rust 栈两种指纹。已有结论不构成障碍（服务端不校验 DeviceId 绑定），是否触发风控无样本。

## 官版凭据提取：mitmproxy + adb reverse（无 root、无 UI 操作）

release 官版不可 `run-as`、无 root（`su` 不存在）、Shizuku 权限级别=adb shell 读不了私有目录——**本地存储路全断**。可行路径是抓 HTTP 头（token/uid/DeviceId 全在头里明文，body 才是密文）：

1. `adb reverse tcp:7899 tcp:7899`（手机回环 7899 → PC）。
2. `adb shell settings put global http_proxy 127.0.0.1:7899`——**全局代理走 adb 即可设置，无需 UI、无需 root**；官版 OkHttp 默认读系统代理。与 PC/手机是否同网段无关（回环+reverse），手机在蜂窝网也能用。
3. PC 起 mitmdump：`--listen-port 7899 -s capture_headers.py`（脚本在 `.scratch/coexist-probe/mitm/`，只记 23 公共头里关注的键，敏感值落盘不外打印）。官版 7.4.30 的 TLS 对 mitmproxy CA 无意见（7.3.93 逆向结论「空 TrustManager + 恒 true HostnameVerifier」在 7.4.30 仍成立——未装任何用户 CA 也拦成功）。
4. `am force-stop` + `am start` 官版冷启动，40+ 请求自动发出（datapoint/run/discovery/partner 四域全带 token）。
5. **清理必须做**：`settings put global http_proxy :0`、`reverse --remove`、停 mitmdump。代理忘了清手机断网。

端口注意：PC 的 7897 是 Clash（verge-mihomo）监听，mitmproxy 别撞；mitmdump 自身的上游出网走系统代理不受影响。手机侧 7899 任意，只要 reverse 两端一致。

## 实验环境标注

demoliisher 的机器 + demoliisher 的 iQOO（V2061A，安卓 10，USB `GQM7IZ4HRWBAFAMF`）；官版 7.4.30（versionCode 413）；偏航世界 debug 包；模拟器侧会话已被 logout 永久失效（该侧需重新登录）。探针脚手架 `.scratch/coexist-probe/`（Rust + ywp api 层，可复用）。
