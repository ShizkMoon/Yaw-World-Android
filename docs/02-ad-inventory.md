# 广告 SDK 与组件清单

> **历史产物（去广告研究，已归档）**：去广告已不在交付范围，本文仅存证，不再维护。

本文的 SDK 计数来自 dex 字符串表中的类描述符前缀统计，文件为 `analysis/strings/sdk-prefixes.txt`。计数是引用数，不是实际类数，也不能单独证明 SDK 在运行时初始化。

## 自研聚合层

包路径：

```text
com.zjwh.android_wh_physicalfitness.advertise.*
com.zjwh.android_wh_physicalfitness.entity.ad.*
com.zjwh.android_wh_physicalfitness.mvi.splash.AdActivity
com.zjwh.android_wh_physicalfitness.mvi.splash.SplashViewModel
```

关键类：

```text
AdvertiseControl
AdManager
AdConstant
AdMatchStrategyResolver
AdPlatformType
AdPosition
AdPvTrackIds
IAdCallback
IAdDisplayCallback
IAdRenderCallback
IAdRequestCallback
```

Provider：

```text
advertise.adgain.AdGainAdProvider
advertise.guandian.GuandianAdProvider
advertise.lingye.LingYeAdProvider
advertise.tianmu.TianMuAdProvider
advertise.xyz.XyzAdProvider
advertise.banner.BannerSlide
advertise.banner.BannerSlideComposer
advertise.banner.SdkNativeAdPayload
```

## 下游 SDK

| SDK / 平台 | 主要包前缀 | 证据 | 主前缀引用数 |
| --- | --- | --- | ---: |
| 穿山甲 Pangle | `com.bytedance.sdk.openadsdk`, `com.bytedance.msdk`, `com.byazt` | `TTFileProvider`、`libpanglearmor.so`、`libpangleflipped.so` | 418 |
| 广点通 GDT | `com.qq.e` | `GDTFileProvider`、`assets/gdt_plugin/gdtadv2.jar` | 242 |
| 快手 | `com.kwad.sdk` | `KsSplashScreenAd`、`assets/ksad_*` | 552 |
| 百度 | `com.baidu.mobads` | `BdFileProvider`、`assets/bdxadsdk.jar` | 405 |
| 天目 | `com.tianmu.c` | `TianmuAdConfig`、`tianmu_splash_*` 资源 | 1,205 |
| AdGain | `com.adgain.sdk` | `AdGainFileProvider`、`AdGainSdkConfig` | 1,003 |
| YFAN | `com.yfanads.android` | `adx-data.yfanads.com/v1/ad`、`yf_ads` | 1,502 |
| 华为广告 | `com.huawei.hms` | `hiad_*` 资源、`ads-identifier` 元数据 | 2,543（含 HMS 全部） |
| 小米 Mimo | `com.miui.zeus.mimo` | `mimo_splash_*` 资源 | 926 |
| 京东广告 | `com.jd.ad` | 包前缀 | 1,296 |
| 友盟 | `com.umeng.analytics`, `com.umeng.commonsdk`, `com.umeng.socialize` | `UMENG_APPKEY`、统计/分享 | 950 |
| Bugly | `com.tencent.bugly`, `libBugly*.so` | 崩溃上报 | - |
| MSA / OAID | `libmsaoaid*.so`, `com.mdid.msa` | 设备标识 | - |

`com/byazt`、`com/bykv.vk`、`com.bytedance.android` 等是广告 SDK 的混淆/公共层，未单独计入上表。`analysis/strings/sdk-prefixes.txt` 有完整前缀计数。

## Manifest 组件

Manifest 总量：

```text
activity   329
service     60
receiver    20
provider    31
exported=true 54
```

广告相关 provider 示例：

```text
com.qq.e.comm.GDTFileProvider
com.bytedance.sdk.openadsdk.TTFileProvider
com.adgain.sdk.AdGainFileProvider
com.yfanads.android.adx.download.AdxFileProvider
com.tianmu.provider.AdFileProvider
com.baidu.mobads.sdk.api.BdFileProvider
cn.fly.FlyProvider
```

广告相关 activity 示例：

```text
com.bytedance.sdk.openadsdk.core.activity.base.TTDelegateActivity
com.bytedance.sdk.openadsdk.core.component.reward.activity.TTRewardVideoActivity
com.qq.e.ads.PortraitADActivity
com.qq.e.ads.LandscapeADActivity
com.qq.e.ads.RewardvideoPortraitADActivity
com.kwad.sdk.api.proxy.app.AdSdkFileProvider
com.baidu.mobads.sdk.api.AppActivity
com.baidu.mobads.sdk.api.MobRewardVideoActivity
com.adgain.sdk.base.activity.AdActivity
com.tianmu.biz.download.service.DownloadNoticeService
```

## native 库与 assets

广告相关 native：

```text
lib/arm64-v8a/libpanglearmor.so
lib/arm64-v8a/libpangleflipped.so
lib/arm64-v8a/libyf_ads.so
lib/arm64-v8a/libmsaoaidsec.so
lib/arm64-v8a/libmsaoaidauth.so
```

广告相关 assets：

```text
assets/gdt_plugin/gdtadv2.jar
assets/bdxadsdk.jar
assets/ksad_data.3gp
assets/ksad_common_encrypt_image.png
assets/ksaddex_makejar.check
assets/jad_click.json
assets/jad_shake.json
assets/jad_slideup.json
```

`assets/ksaddex_makejar.check` 和 `assets/*.jar` 说明部分 SDK 还带运行时插件化加载。

## 隐私与归因组件

即使去掉广告展示，以下组件仍会上报数据：

- 友盟统计与分享；
- Bugly 崩溃；
- MSA/OAID 设备标识；
- 个推/小米/华为/OPPO/vivo/荣耀推送；
- 高德定位与地图；
- 腾讯 TBS / WebView；
- 京东、快手等广告 SDK 的归因与设备信息采集。

去广告脚本如果只拦截广告展示，不拦截初始化，这些 SDK 仍可能在启动阶段采集设备信息并发请求。

