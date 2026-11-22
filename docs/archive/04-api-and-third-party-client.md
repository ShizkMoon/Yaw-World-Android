# API 面与第三方客户端

> 本清单来自字符串池 / AOT，**未做路由探测**；现行权威清单是 `analysis/api/endpoint-catalog.json` + `docs/24`。

## 可见主机

来自 `libapp.so` 与 dex 字符串表：

| 主机 | 用途 | 证据 |
| --- | --- | --- |
| `api.physictool.iydsj.com` | 业务 API 候选 | `http://api.physictool.iydsj.com` |
| `datapoint.gxapp.iydsj.com` | 埋点、启动 PV、广告 PV | `/api/v76/startup/pv`、`/api/v70260/datacollection/ad/pv` |
| `discovery.gxapp.iydsj.com` | 发现页/配置 | 主机字符串 |
| `run.gxapp.iydsj.com` | 跑步相关 | 主机字符串 |
| `h5.gxapp.iydsj.com` | 活动、规则、学校页 H5 | `/gxapp/...` |
| `gxapp-images.iydsj.com` | 图片 OSS | 头像、活动图 |
| `gxapp-vedio.iydsj.com` | 视频 OSS | 跑步视频 |
| `partner.iydsj.com` | 合作方 | 主机字符串 |

`api.physictool.iydsj.com` 在字符串里是 `http://`，但真实请求可能被 OkHttp 拦截器改写成 HTTPS 或走网关。不要假设明文可用。

## 已知路径

Flutter 侧字符串给出了较完整的业务面：

### 用户

```text
/api/v70300/user/homePageBaseUserInfo
/api/v70300/user/isUserBanned
/api/v70370/user/award/honorWall
/api/v70370/user/block/edit
/api/v70370/user/block/list
/api/v70380/user/homePageExtendedInfo
/api/user/interest/v70300/edit
/api/user/interest/v70300/list
/api/user/interest/v70320/suggest/close
/api/user/interest/v70320/suggest/list
/api/user/mention/v70320/list
/api/user/mention/v70320/search/list
```

### 跑步

```text
/api/v70260/runnings/get_one_record
/api/v70380/community/dynamic/running/record
```

### 社区

```text
/api/v70300/community/dynamic/
/api/v70300/community/dynamic/delete
/api/v70300/community/dynamic/draft/
/api/v70300/community/dynamic/draft/delete
/api/v70300/community/dynamic/draft/list
/api/v70300/community/dynamic/dynamic/share
/api/v70300/community/dynamic/feed/follow
/api/v70300/community/dynamic/feed/recommend
/api/v70300/community/dynamic/feed/recommend/unread
/api/v70300/community/dynamic/feed/topic
/api/v70300/community/dynamic/feed/user
/api/v70300/community/dynamic/like
/api/v70370/community/dynamic/report
/api/v70390/community/dynamic/publish
```

### 评论与话题

```text
/api/comment/v70300/delete
/api/comment/v70300/like
/api/comment/v70320/list
/api/comment/v70320/publish   # 来源未经复核，视为 unconfirmed
/api/comment/v70320/sub/list
/api/comment/v70370/publish   # 来源未经复核，视为 unconfirmed
/api/comment/v70370/quickComment/list
/api/comment/v70370/quickComment/track
/api/topic/v70300/choose/list
/api/topic/v70320/random/list
/api/topic/v70380/home/hot/board
/api/topic/v70380/list
/api/v70380/topic/details
/api/v70380/topic/status
```

### 赛事与支付

```text
/api/competition/detail
/api/competition/list
/api/competition/myList
/api/competition/order/cancel
/api/competition/order/detail
/api/competition/packageGroup
/api/competition/register
/api/competition/share
/api/competition/switch
/api/v70310/competition/finishPrize
/api/v70310/competition/finishPrize/claim
/api/v70310/competition/finishPrize/registrationOrder
/api/pay/v70310/app
```

### 消息

```text
/api/v70300/message/commentList
/api/v70300/message/creatorList
/api/v70300/message/followList
/api/v70300/message/likeList
/api/v70300/message/systemList
/api/v70300/message/unreadSummary
/api/v70310/message/competitionList
/api/v70370/message/sportMeetList
```

### 上传与资源

```text
/api/v4/upload/image/2
/api/obs/temporary/url
/api/v70340/resource/slot/list
/api/v70390/shareTemplate/list
```

### 埋点

```text
/api/v76/startup/pv
/api/v76/datacollection/pv
/api/v76/datacollection/share
/api/v70240/run/pv
/api/v70260/datacollection/ad/pv
/api/v70380/run/alipay/auth
```

## 认证与请求头线索

字符串表里能看到：

```text
authorization
proxy-authorization
deviceId
rawDeviceId
signinState
actualSignedRequestHeaders
ObsSignedPut
ObsSignCompare
sha256=
sign POST body(json)=
perSign
personalSign
```

高置信推断：

- 业务请求带 `authorization`，可能还有设备标识头。
- 图片/视频上传走 OBS 预签名 URL，`/api/obs/temporary/url` 很可能用于换取上传凭据。
- `sha256=`、`perSign`、`personalSign` 更可能属于 OBS 上传签名，而不是每个业务 API 的 HMAC；需要抓包确认。

登录入口没有出现在 Flutter 字符串里，可能在原生 `mvi` 层或走短信/验证码流程。需要真机抓包补全。

## TLS 与抓包

APK 里存在：

```text
assets/com.zjwh.android_wh_physicalfitness.cert.pem
assets/grs_sp.bks
assets/hmsrootcas.bks
assets/hmsincas.bks
```

`loadBksCA`、`updateBks`、`checkUpgradeBks` 等字符串说明华为 HMS 会动态加载 BKS 根证书。业务网络使用 OkHttp，Flutter 侧使用 Dio，可能存在证书校验或 pinning。

抓包顺序：

1. 真机安装 mitmproxy CA 到系统证书（Android 7+ 需要 root 或 Magisk 模块）。
2. 先抓 Flutter/Dio 请求，确认是否直接走系统信任链。
3. 如果出现 `CERTIFICATE_VERIFY_FAILED` 或连接被重置，再考虑 Flutter 侧 unpinning；这通常要改 `libflutter.so` 或走 Frida 对 `ssl_crypto_x509_session_verify_cert_chain` 一类 native 函数下手。
4. 原生 OkHttp 请求可用 Frida hook `CertificatePinner`、`TrustManagerImpl`、`HostnameVerifier` 观察。

## 第三方客户端建议架构

先做只读 MVP，不要一上来复刻跑步上传：

```text
client/
  auth/        登录、token 刷新、设备标识
  api/         HTTP 客户端、拦截器、错误模型
  models/      用户、跑步记录、社区、赛事
  screens/     首页、记录、我的
  storage/     token 与缓存
```

推荐技术栈：

- Flutter：与原应用一致，JSON 模型和 UI 复用成本低。
- 或 Kotlin + Compose：原生请求栈更容易处理 OkHttp 拦截器和证书。

第一版功能：

1. 登录（需要先抓包确认短信/密码/验证码流程）。
2. 用户信息与学校信息。
3. 跑步记录列表与单条详情。
4. 首页 banner 与通知（可顺便验证广告位字段）。

不要在第一版做：

- 伪造 GPS 或代跑；
- 自动提交跑步记录；
- 绕过赛事风控；
- 批量账号操作。

这些不仅会污染协议分析，还会让账号风险变得不可控。

## 待补

- 登录接口与 token 刷新；
- 请求签名算法；
- 设备指纹字段的最低要求；
- 服务端是否校验 `deviceId` 与安装包签名；
- 广告配置接口的真实 URL 与响应结构。

