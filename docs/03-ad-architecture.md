# 广告聚合层结构

> **历史产物（去广告研究，已归档）**：去广告已不在交付范围，本文仅存证，不再维护。

## 调用链推断

```text
SplashActivity
  -> SplashViewModel
  -> AdvertiseControl.requestAdConfig()
  -> 服务端返回 XYZAdConfigBean
  -> AdManager / AdMatchStrategyResolver
  -> AdGainAdProvider / GuandianAdProvider / TianMuAdProvider / ...
  -> 具体 SDK
  -> AdActivity 或原生广告 View
```

这条链路的高置信部分是类名、方法名和字段名；具体先后顺序、回调签名和线程模型需要脱壳后确认。

## 配置对象

`com.zjwh.android_wh_physicalfitness.entity.ad.XYZAdConfigBean` 的字段从 dex 字符串表可见：

```text
expiredOpenScreen
indexScreen
returnIndexScreen
runScreen
advOnOff
whiteTeacher
minePageAd
```

子结构：

```text
XYZAdConfigBean$ExpiredOpenScreen(interval=...)
XYZAdConfigBean$IndexScreen(interval=...)
XYZAdConfigBean$ReturnIndexScreen(interval=...)
XYZAdConfigBean$RunScreen(...)
XYZAdConfigBean$AdvOnOff(position=...)
XYZAdConfigBean$WhiteTeacher(onoff=...)
XYZAdConfigBean$MinePageAd(interval=...)
```

`AdvOnOff` 看起来是按广告位开关，`WhiteTeacher` 看起来是教师白名单开关。两者都比逐 SDK 禁用更接近「官方关闭广告」的路径。

## 广告位

从字符串表可辨认的 `AdPosition` 值：

```text
SPLASH
BANNER
INTERSTITIAL
INTERSTITIAL_RUN_RECORD
INTERSTITIAL_HOME_REVERSE
INTERSTITIAL_HOME_INFORMATION
INTERSTITIAL_HOME_HOST
HOME_NATIVE_EXPRESS
RUN_RECORD_NATIVE_EXPRESS
HOME_BANNER_CLICK
```

这些值可能只是枚举常量或埋点键，具体对应关系要等脱壳后看 `AdPosition` 类。

## 关键方法名

字符串表中出现：

```text
requestAdConfig
getPlatformDecorationEffective
loadSplash
loadHomeBannerNative
loadSportBannerNative
loadRunHistoryAd
loadInteraction
loadVideoAd
getSuspendAd
getAd
loadAd
showAd
getAdvOnOff
```

`AdvertiseControl$requestAdConfig$1` 这种名字说明 `requestAdConfig` 很可能是 Kotlin 协程或带回调的异步方法。

## 可下手的 hook 点

| 目标 | 类 / 方法 | 预期效果 | 状态 |
| --- | --- | --- | --- |
| 总开关 | `XYZAdConfigBean.getAdvOnOff()` | 让所有广告位返回关闭 | 待脱壳确认返回类型 |
| 配置请求 | `AdvertiseControl.requestAdConfig()` | 跳过服务端广告配置或直接回调全关 | 待脱壳确认签名 |
| 加载入口 | `AdManager.load*` / `AdvertiseControl.load*` | 不发起广告请求 | 方法名已见，签名待确认 |
| Provider | `AdGainAdProvider.load*` 等 | 单平台禁用 | 类名已见 |
| 开屏 | `mvi.splash.AdActivity` / `SplashViewModel` | 跳过开屏广告 Activity | 类名已见 |
| 信息流 | `DynamicAdapter$ADViewHolder` | 不渲染信息流广告 | 类名已见 |
| SDK 初始化 | `TTAdSdk.init`、`GDTAdSdk.init`、`KsAdSDK.init`、`TianmuAd.init` | 从源头不初始化 | 需确认版本与方法签名 |

## 推荐顺序

（**以下为历史计划，不执行**）

1. 先 hook `AdvertiseControl.requestAdConfig` 和 `XYZAdConfigBean.getAdvOnOff`，这是最干净的「官方开关」路径。
2. 如果配置对象构造复杂，退一步 hook `AdManager` 的加载入口。
3. 再退一步按 provider 禁用。
4. 最后才考虑禁用 SDK 初始化；这一步最容易让应用因为空指针或初始化状态异常而崩溃。

## 观察脚本

`tools/frida/enumerate-ads.js` 只做枚举，不改行为。它会在运行时列出：

- 已加载的广告相关类；
- 每个类的声明方法；
- 每个类的字段。

（**以下为历史计划，不执行**）先跑它，拿到真实方法签名，再改 `tools/frida/block-ads.js` 里的目标列表。

