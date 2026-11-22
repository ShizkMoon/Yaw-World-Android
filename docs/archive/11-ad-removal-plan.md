# 广告去除方案（基于 7.3.93 静态证据）

> **历史产物（去广告研究，已归档）**：去广告已不在交付范围，本文仅存证，不再维护。

本文只使用仓库内可复核的静态证据，目标是给后续 Frida / LSPosed 实现一份能直接照着做的 Hook 计划，而不是把类名列表当成已验证的运行时事实。

样本与证据口径沿用 `README.md:90-98` 和 `analysis/findings/2026-10-29-first-pass.md:5-11`：

```text
包名: com.zjwh.android_wh_physicalfitness
版本: 7.3.93 (407)
SHA-256: 1eefb0bd81adb5af29ef701fd8f3daf53b926b76f4b2a057e62e195ba873b3c7
```

## 0. 结论先行

| 结论 | 证据 | 置信度 |
| --- | --- | --- |
| 业务方法体不在可静态读取的 dex 里，不能声称任何业务方法签名已确认 | `classes.dex` 头：`class_defs_size=30`、`data_size=50244`，见 `analysis/findings/2026-10-29-first-pass.md:47-56` | 已确认 |
| `AdActivity` 是 Manifest 中真实存在的应用 Activity，适合作为风险最低的第一层阻断 | `analysis/recon/manifest.xmltree:534-535` | 已确认 |
| `requestAdConfig` 很可能是 Kotlin 协程/带默认参数的异步方法，不能简单返回 `null` | `AdvertiseControl$requestAdConfig$1` 见 `analysis/strings/classes.strings.txt:461135`，`requestAdConfig$default` 见 `:492933` | 高置信推断 |
| `getAdvOnOff` 不能作为稳定 Hook 名；字符串表里同时存在单字母 getter 形态 | `J()L...XYZAdConfigBean$AdvOnOff;` 见 `analysis/strings/classes.strings.txt:443356` | 高置信推断 |
| `AdManager` 是聚合层入口，但当前没有方法体，`load*` 只是文档推断 | 类描述符见 `analysis/strings/class-descriptors.txt:50677`；`AdManager.kt` 源文件元数据见 `analysis/strings/classes.strings.txt:465604` | 类名已确认，方法签名待验证 |
| 现有 Frida 脚本里的 Tianmu、AdGain、YFAN 初始化类名三处都与静态类描述符不符 | 见本文 §7 与 `tools/frida/block-ads.js:168-175` | 已确认 |

因此推荐顺序不是“先改配置”，而是：

```text
P0  AdActivity.onCreate 结束后 finish
P1  AdManager 的非协程、void/boolean 加载入口
P2  Provider 的非协程 load* 入口
P3  XYZAdConfigBean 的按返回类型匹配 getter
P4  AdMatchStrategyResolver / AdPosition 的观察与过滤
P5  SDK init（最后）
P6  网络层兜底（可选）
```

这条顺序的理由是：`AdActivity` 和 `AdManager` 的类/行为边界最清楚；配置 bean 的 getter 名可能已被 R8 改写；SDK init 最容易把应用卡在“已初始化一半”的状态。

## 1. 证据边界

### 1.1 已确认

- APK 只有一个 `classes.dex`，`file_size=71061232`，但 dex 头只声明 30 个 class defs、656 个 method ids，见 `analysis/findings/2026-10-29-first-pass.md:47-54`。
- jadx 只产出 31 个 Java 文件，主体在 `com/netease/nis/wrapper/`，见 `analysis/findings/2026-10-29-first-pass.md:65-69`。
- 广告相关类描述符、字段名、部分方法名和 Kotlin 源文件元数据存在于 `analysis/strings/classes.strings.txt`，但它们是字符串证据，不是方法体证据。
- Manifest 里有 `SplashActivity` 和 `AdActivity`，见 `analysis/recon/manifest.xmltree:335-336` 与 `:534-535`；`AdActivity` 没有 `exported=true` 属性。
- `analysis/strings/class-descriptors.txt` 能确认以下类描述符存在：

| 类 | 描述符行 |
| --- | --- |
| `AdvertiseControl` | `analysis/strings/class-descriptors.txt:50687` |
| `AdManager` | `analysis/strings/class-descriptors.txt:50677` |
| `AdMatchStrategyResolver` | `analysis/strings/class-descriptors.txt:50679` |
| `AdPlatformType` | `analysis/strings/class-descriptors.txt:50684` |
| `AdPosition` | `analysis/strings/class-descriptors.txt:50685` |
| `XYZAdConfigBean` | `analysis/strings/class-descriptors.txt:51411` |
| `AdActivity` | `analysis/strings/class-descriptors.txt:54904` |
| `SplashViewModel` | `analysis/strings/class-descriptors.txt:54923` |
| `AdGainAdProvider` | `analysis/strings/class-descriptors.txt:50696` |
| `GuandianAdProvider` | `analysis/strings/class-descriptors.txt:50714` |
| `LingYeAdProvider` | `analysis/strings/class-descriptors.txt:50722` |
| `TianMuAdProvider` | `analysis/strings/class-descriptors.txt:50723` |
| `XyzAdProvider` | `analysis/strings/class-descriptors.txt:50727` |

### 1.2 高置信推断

- `AdvertiseControl.requestAdConfig` 是异步方法：存在 `AdvertiseControl$requestAdConfig$1`，且字符串表里有 `requestAdConfig$default`。
- Provider 的 `init`、`load*` 方法真实存在：Kotlin 编译器会为挂起函数/回调生成 `方法名$1`、`方法名$2` 这样的内部类；字符串表里能看到 `AdGainAdProvider$loadForPage$1` 等。
- `AdManager` 有 `init`：日志字符串 `AdManager.init: finished` 见 `analysis/strings/classes.strings.txt:448179`。
- 四个 Provider 有 `init`：`Before/After AdGainAdProvider.init`、`GuandianAdProvider.init`、`TianMuAdProvider.init`、`XyzAdProvider.init` 成对出现，见 `analysis/strings/classes.strings.txt:448311-448314` 与 `:449106-449109`。
- `AdPosition` 很可能是 enum：字符串表里有 `[L...AdPosition;` 数组描述符，见 `analysis/strings/classes.strings.txt:469844` 与 `:544813`；实现时仍要先用 `values()` 验证。

### 1.3 待验证

- 所有业务方法的真实参数类型、返回类型、是否 `suspend`。
- `XYZAdConfigBean` 的 `AdvOnOff.position` 是位图、列表、字符串还是整数；`WhiteTeacher.onoff` 是布尔还是整数。
- `AdPosition` 的完整枚举成员及其 ordinal。
- 每个 Provider 对应哪个下游 SDK；类名只能证明 Provider 存在，不能证明它一定调用某个 SDK 的某个方法。
- `AdManager` 是否有统一的 `load`/`show` 方法，以及这些方法是否在协程中。

## 2. 目标类与方法线索

### 2.1 AdvertiseControl

**类名（已确认）**

```text
com.zjwh.android_wh_physicalfitness.advertise.AdvertiseControl
```

证据：`analysis/strings/class-descriptors.txt:50687`。

**方法线索**

| 线索 | 证据 | 置信度 | 说明 |
| --- | --- | --- | --- |
| `requestAdConfig` | `analysis/strings/classes.strings.txt:492932` | 字符串已确认；类归属高置信 | 字符串表里没有类到方法的直接归属 |
| `requestAdConfig$default` | `analysis/strings/classes.strings.txt:492933` | 高置信 | Kotlin 默认参数生成的桥接方法 |
| `AdvertiseControl$requestAdConfig$1` | `analysis/strings/classes.strings.txt:461135`，类描述符 `analysis/strings/class-descriptors.txt:50690` | 高置信 | 协程/回调内部类，说明不是简单同步方法 |
| `getPlatformDecorationEffective` | `analysis/strings/classes.strings.txt:480295` | 字符串已确认；类归属高置信 | 与广告配置相关，但名字更像“平台装饰生效”，不要假定它就是广告总开关 |
| `AdvertiseControl$getPlatformDecorationEffective$1` | `analysis/strings/classes.strings.txt:461134` | 高置信 | 同样是异步形态 |
| `AdvertiseControl.kt` 共 216 行 | `analysis/strings/classes.strings.txt:465651-465678` | 已确认是源文件元数据 | 只能说明源码规模，不能说明逻辑 |

**没有证据的部分**

- 没有 `requestAdConfig(...)` 的参数列表或返回类型。
- 没有证据证明它是 `suspend fun`；只能从 `$1` 和 `$default` 推断为异步/带默认参数。
- 没有证据证明它直接返回 `XYZAdConfigBean`；也可能是回调、`Result`、`Flow` 或 `Deferred`。

**Hook 策略**

1. 第一轮只观察：Hook `AdvertiseControl` 所有声明方法，记录方法名、参数、返回类型、调用栈。
2. 不要用 `return null` 阻断 `requestAdConfig`。如果它是挂起函数，返回 `null` 可能让调用方的 `await` 永远不恢复，表现为开屏卡住。
3. 如果要拦截配置，优先在 `XYZAdConfigBean` 的 getter 或 `AdManager` 的消费端做，不要先动请求入口。
4. 只有在确认参数里有 `kotlin.coroutines.Continuation` 后，才可以考虑 Hook continuation 的 `resumeWith`，替换恢复值。

### 2.2 XYZAdConfigBean

**类名（已确认）**

```text
com.zjwh.android_wh_physicalfitness.entity.ad.XYZAdConfigBean
```

证据：`analysis/strings/class-descriptors.txt:51411`。

**字段（已确认字符串，类型待验证）**

```text
expiredOpenScreen
indexScreen
returnIndexScreen
runScreen
advOnOff
whiteTeacher
minePageAd
```

证据：`docs/archive/03-ad-architecture.md:22-30` 与 `analysis/strings/classes.strings.txt:469313`（`XYZAdConfigBean(expiredOpenScreen=`）。

**子结构与 toString 线索**

```text
XYZAdConfigBean$ExpiredOpenScreen(interval=...)
XYZAdConfigBean$IndexScreen(interval=...)
XYZAdConfigBean$ReturnIndexScreen(interval=...)
XYZAdConfigBean$RunScreen(advType=...)
XYZAdConfigBean$AdvOnOff(position=...)
XYZAdConfigBean$WhiteTeacher(onoff=...)
XYZAdConfigBean$MinePageAd(interval=...)
```

证据：

- 子类描述符：`analysis/strings/classes.strings.txt:461862-461868`。
- `AdvOnOff(position=`：`:448203`。
- `ExpiredOpenScreen(interval=`：`:451027`。
- `IndexScreen(interval=`：`:451930`。
- `MinePageAd(interval=`：`:463772`。
- `ReturnIndexScreen(interval=`：`:465263`。
- `RunScreen(advType=`：`:465348`。
- `WhiteTeacher(onoff=`：`:469118`。

**构造器线索**

字符串表里有一个 7 个对象参数、返回 `void` 的原型，参数顺序与字段顺序一致：

```text
(ExpiredOpenScreen, IndexScreen, ReturnIndexScreen, RunScreen, AdvOnOff, WhiteTeacher, MinePageAd)V
```

证据：`analysis/strings/classes.strings.txt:443870`。

这很可能是全参构造器，但仅凭字符串不能断言它一定属于 `XYZAdConfigBean`；实现时应先 `getDeclaredConstructors()` 打印确认。

**getter 线索（关键）**

字符串表里出现了按返回类型排列的无参 getter 形态：

```text
J()L...XYZAdConfigBean$AdvOnOff;
S()L...XYZAdConfigBean$ExpiredOpenScreen;
M()L...XYZAdConfigBean$IndexScreen;
L()L...XYZAdConfigBean$MinePageAd;
S()L...XYZAdConfigBean$ReturnIndexScreen;
K()L...XYZAdConfigBean$RunScreen;
N()L...XYZAdConfigBean$WhiteTeacher;
```

证据：`analysis/strings/classes.strings.txt:443356-443362`。

这说明：

- 至少存在一组“无参、返回上述子类型”的方法/字符串条目；
- 不能把 `getAdvOnOff` 当作稳定入口，R8 可能已把 getter 改成单字母；
- `S()` 同时对应 `ExpiredOpenScreen` 和 `ReturnIndexScreen`，说明不能只靠方法名区分，必须看返回类型或字段名。

**Hook 策略**

1. 先枚举 `XYZAdConfigBean` 的 `getDeclaredMethods()`。
2. 选出 `parameterCount == 0` 且返回类型是 `XYZAdConfigBean$...` 的方法。
3. 只记录返回值，不要立刻替换。
4. 确认字段类型后，优先修改真实 bean 实例的字段；只有构造器不可用时才用 `Unsafe.allocateInstance` 造对象。
5. `AdvOnOff`、`WhiteTeacher` 的语义必须通过对照实验确认：把 `position` 设为空/0、把 `onoff` 设为 false，分别测试所有广告位。

**失败风险**

- 直接 Hook `getAdvOnOff` 可能完全匹配不到，因为真实 getter 是 `J()` 之类。
- 伪造 `AdvOnOff` 对象时，如果 `position` 是数组/列表，返回 `null` 可能让 `AdManager` NPE。
- `interval=0` 不一定表示关闭，也可能表示“每次触发”；不要凭直觉设值。

### 2.3 AdManager

**类名（已确认）**

```text
com.zjwh.android_wh_physicalfitness.advertise.AdManager
```

证据：`analysis/strings/class-descriptors.txt:50677`。

**辅助线索**

| 线索 | 证据 | 置信度 |
| --- | --- | --- |
| `AdManager$WhenMappings` | `analysis/strings/class-descriptors.txt:50678` | 已确认类存在 |
| `AdManager.kt` | `analysis/strings/classes.strings.txt:465604-465615` | 已确认源文件元数据 |
| `AdManager.init: finished` | `analysis/strings/classes.strings.txt:448179` | 高置信，说明 `init` 是实际执行路径的一部分 |
| `AdManager$WhenMappings` 与 `AdPosition` 同段出现 | `analysis/strings/classes.strings.txt:461123-461131` | 高置信，说明它按广告位分支 |

**方法名**

当前没有 `AdManager` 的 `load*` 方法描述符。`docs/archive/03-ad-architecture.md:93` 的 `AdManager.load*` 是从聚合层职责和命名推断出来的，不是已确认签名。

**Hook 策略**

1. 先 Hook `AdManager` 的 `init` 和所有 `load`/`show`/`request`/`getAd`/`refresh` 方法，只记录。
2. 正式阻断时只处理：
   - 非构造器；
   - 参数中没有 `kotlin.coroutines.Continuation`；
   - 返回类型是 `void` 或 `boolean`。
3. 返回对象的方法（例如返回 `Ad`、`View`、`SdkNativeAdPayload`）不要直接返回 `null`，除非已经确认调用方有空判断。
4. 不要阻断 `init`；`AdManager.init` 可能同时初始化统计、埋点和页面状态。

**为什么优先于 Provider**

`AdManager` 是聚合层入口，阻断它可以避免请求分发到多个 Provider；Provider 是第二道闸，适合在 `AdManager` 签名不确定时做补充。

### 2.4 AdPosition

**类名（已确认）**

```text
com.zjwh.android_wh_physicalfitness.advertise.AdPosition
```

证据：`analysis/strings/class-descriptors.txt:50685`。

**枚举线索**

字符串表里存在 `AdPosition[]` 数组描述符：

```text
[Lcom/zjwh/android_wh_physicalfitness/advertise/AdPosition;
```

证据：`analysis/strings/classes.strings.txt:469844`、`:544813`。

候选常量（来自 `docs/archive/03-ad-architecture.md:50-61` 与字符串表）：

```text
SPLASH
BANNER
NATIVE_EXPRESS
NATIVE_EXPRESS_AD
HOME_NATIVE_EXPRESS
HOME_BANNER_CLICK
RUN_RECORD_NATIVE_EXPRESS
INTERSTITIAL
INTERSTITIAL_RUN_RECORD
INTERSTITIAL_HOME_REVERSE
INTERSTITIAL_HOME_INFORMATION
INTERSTITIAL_HOME_HOST
INTERSTITIAL_MINE
```

证据：

- `HOME_BANNER_CLICK`：`analysis/strings/classes.strings.txt:451541`。
- `HOME_NATIVE_EXPRESS`：`:451546`。
- `INTERSTITIAL` 到 `INTERSTITIAL_RUN_RECORD`：`:451812-451817`。
- `RUN_RECORD_NATIVE_EXPRESS`：`:465049`。
- `SPLASH`：`:466400`。

注意：这些是字符串表里的候选值，不能证明全部属于 `AdPosition`。例如 `SPLASH` 也可能来自 SDK 自己的枚举。实现时必须调用 `AdPosition.values()` 打印真实成员。

`docs/archive/03-ad-architecture.md:50-61` 漏掉了 `INTERSTITIAL_MINE`，但字符串表里有它，见 `:451816`。

**Hook 策略**

- 用 `values()` / `name()` / `ordinal()` 建立运行时映射。
- 过滤广告位时使用 `name()`，不要硬编码 ordinal。
- 如果某个方法参数是 `AdPosition`，在 Hook 里打印 `param.getName()`；不要假设它与字符串常量一一对应。

### 2.5 Provider

#### AdGainAdProvider

类：`com.zjwh.android_wh_physicalfitness.advertise.adgain.AdGainAdProvider`，见 `analysis/strings/class-descriptors.txt:50696`。

方法线索：

| 内部类 | 推断方法 | 证据 |
| --- | --- | --- |
| `AdGainAdProvider$init$1` | `init` | `analysis/strings/classes.strings.txt:461143` |
| `AdGainAdProvider$init$2` | `init` | `:461144` |
| `AdGainAdProvider$loadForPage$1` | `loadForPage` | `:461145` |
| `AdGainAdProvider$loadForPage$2` | `loadForPage` | `:461147` |
| `AdGainAdProvider$loadHomeBannerNative$1` | `loadHomeBannerNative` | `:461148` |
| `AdGainAdProvider$loadSportBannerNative$1` | `loadSportBannerNative` | `:461149` |
| `AdGainAdProvider$PageAdSession` | 页面会话类型 | `:461142` |

置信度：方法名高置信，签名待验证。`loadForPage$1`/`$2` 说明它可能是挂起函数或有多个重载。

#### GuandianAdProvider

类：`com.zjwh.android_wh_physicalfitness.advertise.guandian.GuandianAdProvider`，见 `analysis/strings/class-descriptors.txt:50714`。

方法线索：

```text
getAd
loadInteraction
loadRunHistoryAd
loadSplash
loadVideoAd
```

证据：`analysis/strings/classes.strings.txt:461161-461165`。

这些方法都有 `$1` 内部类，说明大概率是异步/协程方法；不要直接按同步 void 方法阻断。

#### TianMuAdProvider

类：`com.zjwh.android_wh_physicalfitness.advertise.tianmu.TianMuAdProvider`，见 `analysis/strings/class-descriptors.txt:50723`。

方法线索：

```text
init
getSuspendAd
```

证据：`analysis/strings/classes.strings.txt:461170-461171`。另有 `TIANMU_AD_UNIT_ID$2`，说明广告位 ID 可能是懒加载常量，见 `:461169`。

#### LingYeAdProvider

类：`com.zjwh.android_wh_physicalfitness.advertise.lingye.LingYeAdProvider`，见 `analysis/strings/class-descriptors.txt:50722`。

当前没有可归属的方法内部类或方法字符串。它是“类名已确认、方法待验证”的状态，不能凭 Provider 名字断言它调用哪个 SDK。

#### XyzAdProvider

类：`com.zjwh.android_wh_physicalfitness.advertise.xyz.XyzAdProvider`，见 `analysis/strings/class-descriptors.txt:50727`。

当前没有方法线索。`Before/After XyzAdProvider.init` 日志见 `analysis/strings/classes.strings.txt:448313-448314` 与 `:449108-449109`，只能证明 `init` 调用路径存在。

#### Provider 的共同结论

- 四个 Provider 的 `init` 有实际日志，见 `analysis/strings/classes.strings.txt:448311-448314` 与 `:449106-449109`。
- `AdGainAdProvider` 和 `GuandianAdProvider` 的 `load*` 方法名最完整，适合作为第一轮 Provider 阻断目标。
- `TianMuAdProvider` 先只动 `getSuspendAd`（如果确认返回对象有调用方空判断），不要先动 `init`。
- `LingYeAdProvider`、`XyzAdProvider` 先观察，不要硬编码方法名。

### 2.6 下游 SDK 初始化类

这部分只给“真实类名线索”，不声称 `init` 签名已确认。现有文档和脚本里的几个候选需要修正。

| SDK | 真实类描述符线索 | 证据 | 备注 |
| --- | --- | --- | --- |
| Pangle | `com.bytedance.sdk.openadsdk.TTAdSdk` | `analysis/strings/class-descriptors.txt:26105` | `TTAdSdk.init` / `start` 是字符串线索，签名待验证 |
| GDT | `com.qq.e.comm.managers.GDTAdSdk` | `analysis/strings/class-descriptors.txt:42063` | 字符串里明确出现 `initWithoutStart`，见 `analysis/strings/classes.strings.txt:386734`、`:426335` |
| 快手 | `com.kwad.sdk.api.KsAdSDK` | `analysis/strings/class-descriptors.txt:39348` | 另有 `com.kwad.sdk.KsAdSDKImpl`，见 `analysis/strings/classes.strings.txt:396608` |
| 百度 | `com.baidu.mobads.sdk.api.BDAdConfig` | `analysis/strings/class-descriptors.txt:14951` | 没有找到 `BDAdSDK` 描述符；不要写不存在的类 |
| 天目 | `com.tianmu.TianmuSDK` | `analysis/strings/class-descriptors.txt:43428` | 不是 `com.tianmu.ad.TianmuAd` |
| AdGain | `com.adgain.sdk.AdGainSdk` | `analysis/strings/class-descriptors.txt:11394` | 不是 `com.adgain.sdk.api.AdGainSdk`；配置类才是 `com.adgain.sdk.api.AdGainSdkConfig`，见 `:12126` |
| YFAN | `com.yfanads.android.adx.AdxSDK` | `analysis/strings/class-descriptors.txt:48858` | 不是 `com.yfanads.android.adx.api.FLSDK` |
| 华为 | 未找到 `com.huawei.hms.ads.HWAds` 描述符 | 只能看到 `com.huawei.openalliance.ad.*` 与 `com.huawei.hms.ads.*` 资源类 | 不要假定 `HWAds` 存在 |
| 小米 Mimo | `com.miui.zeus.mimo.sdk.MimoSdk` | `analysis/strings/class-descriptors.txt:40274` | 另有 `MimoSdkInitHolder`，见 `:40867` |
| 京东 | `com.jd.ad.sdk.bl.initsdk.JADYunSdk` | `analysis/strings/class-descriptors.txt:38115` | 配置类 `JADYunSdkConfig` 见 `:38121` |

这些类名是“类存在”的已确认证据；`init` 是否是静态方法、参数是 `Context` 还是 `Application`、是否有回调，全部待真机 dump。

## 3. Hook 优先级

### P-1：只观察，不阻断

先运行 `tools/frida/enumerate-ads.js` 和本文 §4.1 的探针，产出以下 JSON/日志：

```text
class -> declared methods -> parameter types -> return type -> modifiers
class -> declared fields -> field types
AdPosition.values() -> name/ordinal
XYZAdConfigBean getters -> name/return type
Provider methods -> name/param types/return type
```

没有这份清单，后续任何“精确 Hook”都只是猜。

### P0：开屏广告 Activity

目标：

```text
com.zjwh.android_wh_physicalfitness.mvi.splash.AdActivity
```

动作：

```text
Hook onCreate(Bundle)
  -> 调用原方法
  -> this.finish()
```

证据：`analysis/recon/manifest.xmltree:534-535`，类描述符 `analysis/strings/class-descriptors.txt:54904`。

预期：开屏广告页立即关闭，回到 `SplashActivity` 的正常启动流程。

风险：如果 `AdActivity` 同时承担开屏倒计时/结果回传，`finish()` 可能让 `SplashViewModel` 等不到回调。先只对 `AdActivity` 做，且必须在原 `onCreate` 之后调用 `finish()`。

如果 `AdActivity` 没有重写 `onCreate`，`AdActivity.onCreate` 可能匹配不到；此时改为 Hook `android.app.Activity.onCreate`，在 Hook 里只处理 `thisObject.getClass().getName() == "com.zjwh.android_wh_physicalfitness.mvi.splash.AdActivity"` 的实例。

### P1：AdManager 的同步加载入口

目标：

```text
com.zjwh.android_wh_physicalfitness.advertise.AdManager
```

动作：

- 枚举所有声明方法；
- 只阻断 `load|show|request|getAd|refresh` 开头；
- 跳过 `<init>`、`<clinit>`；
- 跳过参数含 `kotlin.coroutines.Continuation` 的方法；
- 只对 `void` 返回 `undefined`，对 `boolean` 返回 `false`；
- 其他返回类型只记录，不改。

证据：`analysis/strings/class-descriptors.txt:50677`，`AdManager.init: finished` 见 `analysis/strings/classes.strings.txt:448179`。

预期：减少广告请求分发，主流程仍能走到首页。

风险：`AdManager` 可能同时维护“当前广告状态”；阻断 load 后，页面可能显示空白占位或等待超时。若出现空白，退回只阻断 `show`，保留 load。

### P2：Provider 的同步 load 入口

目标：

```text
...advertise.adgain.AdGainAdProvider
...advertise.guandian.GuandianAdProvider
...advertise.tianmu.TianMuAdProvider
...advertise.lingye.LingYeAdProvider
...advertise.xyz.XyzAdProvider
```

动作：

- 只处理 `load*` 且非协程、返回 `void`/`boolean` 的方法；
- `AdGainAdProvider` 优先 `loadForPage`、`loadHomeBannerNative`、`loadSportBannerNative`；
- `GuandianAdProvider` 优先 `loadSplash`、`loadInteraction`、`loadRunHistoryAd`、`loadVideoAd`；
- `TianMuAdProvider` 先只观察 `getSuspendAd`，不要先动 `init`；
- `LingYe`/`Xyz` 没有方法线索，先只 dump。

证据：§2.5 的内部类行号。

预期：单平台广告请求被跳过，其他 Provider 仍可回退。

风险：Provider 可能被 `AdManager` 调用后期待回调；如果方法返回 `void` 但内部异步回调永远不来，页面可能卡在 loading。需要在 Hook 里记录调用栈，确认调用方是否依赖回调。

### P3：XYZAdConfigBean getter

目标：

```text
com.zjwh.android_wh_physicalfitness.entity.ad.XYZAdConfigBean
```

动作：

1. 枚举无参、返回类型为 `XYZAdConfigBean$...` 的方法；
2. 记录真实方法名和返回类型；
3. 对比 `AdManager` 读取配置的调用栈；
4. 确认字段类型后，优先修改真实 bean 实例；
5. 不要先返回伪造对象。

证据：§2.2 的字段、getter 和构造器线索。

预期：从配置消费端关闭广告位，不改变网络请求。

风险：

- `getAdvOnOff` 可能不存在；
- `AdvOnOff.position` 语义未知；
- 伪造对象可能缺少 Kotlin 非空字段，触发 NPE；
- 如果 `AdManager` 直接读字段而不是调 getter，Hook getter 无效。

### P4：AdMatchStrategyResolver / AdPosition

目标：

```text
...advertise.AdMatchStrategyResolver
...advertise.AdPosition
```

动作：

- `AdMatchStrategyResolver.dominantAmongAllowed` 只观察；
- 打印传入的 `AdPosition`、候选 Provider 列表、返回结果；
- 如果确认返回类型是列表，可尝试返回空列表；否则只记录。
- `AdPosition.values()` 打印真实枚举。

证据：`dominantAmongAllowed` 见 `analysis/strings/classes.strings.txt:476832`；内部类 `AdMatchStrategyResolver$dominantAmongAllowed$$inlined$compareBy$1` 见 `analysis/strings/class-descriptors.txt:50682`。

预期：理解“为什么选这个 Provider”，为按广告位精细化关闭提供依据。

风险：返回空列表可能让上层 `first()`/`maxOrNull()` 抛异常；不要作为第一层阻断。

### P5：SDK init

目标：§2.6 的真实类。

动作：

- 只 Hook 已确认的类；
- 只处理 `init|initWithoutStart|start|initSdk`；
- 先记录调用栈和参数，不要直接 return；
- 确认某个 Provider 的 init 可以安全跳过后，再逐个关闭。

证据：§2.6。

预期：从源头减少 SDK 初始化和设备信息采集。

风险：这是最容易导致 `NoClassDefFoundError`、Provider 状态为空、广告回调异常的一层。必须最后做。

### P6：网络层兜底

如果 UI/聚合层仍有残留请求，可以在测试设备上用 DNS/防火墙阻断广告 SDK 域名。此层不属于本仓库当前静态证据能完整列出的范围，只能作为验证辅助，不作为主方案。

## 4. Frida 实现

### 4.1 先跑探针

下面的脚本只读，不改行为。它补上了现有 `enumerate-ads.js` 没有做的：

- 真实参数类型/返回类型；
- `AdPosition.values()`；
- `XYZAdConfigBean` 的按返回类型 getter 列表；
- classloader 回退。

```javascript
const APP = "com.zjwh.android_wh_physicalfitness";
const TARGETS = [
  APP + ".advertise.AdvertiseControl",
  APP + ".advertise.AdManager",
  APP + ".advertise.AdMatchStrategyResolver",
  APP + ".advertise.AdPosition",
  APP + ".advertise.adgain.AdGainAdProvider",
  APP + ".advertise.guandian.GuandianAdProvider",
  APP + ".advertise.lingye.LingYeAdProvider",
  APP + ".advertise.tianmu.TianMuAdProvider",
  APP + ".advertise.xyz.XyzAdProvider",
  APP + ".entity.ad.XYZAdConfigBean",
  APP + ".mvi.splash.AdActivity",
  APP + ".mvi.splash.SplashViewModel"
];

function useClass(name) {
  try {
    return Java.use(name);
  } catch (e) {
    // fall through to classloader search
  }
  const loaders = Java.enumerateClassLoadersSync();
  for (let i = 0; i < loaders.length; i++) {
    try {
      loaders[i].loadClass(name);
      Java.classFactory.loader = loaders[i];
      return Java.classFactory.use(name);
    } catch (e) {
      // not this loader
    }
  }
  return null;
}

function dumpClass(name) {
  const C = useClass(name);
  if (C === null) {
    console.log("MISS " + name);
    return;
  }
  console.log("\nCLASS " + name);
  const methods = C.class.getDeclaredMethods();
  for (let i = 0; i < methods.length; i++) {
    const m = methods[i];
    const parameterTypes = m.getParameterTypes();
    const params = [];
    for (let j = 0; j < parameterTypes.length; j++) {
      params.push(parameterTypes[j].getName());
    }
    console.log(
      "  M " + m.getName() + "(" + params.join(",") + ")" + m.getReturnType().getName() +
      " mod=" + m.getModifiers()
    );
  }
  const fields = C.class.getDeclaredFields();
  for (let i = 0; i < fields.length; i++) {
    const f = fields[i];
    console.log("  F " + f.getName() + ":" + f.getType().getName());
  }
}

Java.perform(function () {
  for (const name of TARGETS) {
    dumpClass(name);
  }

  const P = useClass(APP + ".advertise.AdPosition");
  if (P !== null) {
    const values = P.values();
    for (let i = 0; i < values.length; i++) {
      console.log("POS " + values[i].name() + " ordinal=" + values[i].ordinal());
    }
  }

  const B = useClass(APP + ".entity.ad.XYZAdConfigBean");
  if (B !== null) {
    const bs = B.class.getDeclaredMethods();
    for (let i = 0; i < bs.length; i++) {
      const m = bs[i];
      if (m.getParameterTypes().length !== 0) continue;
      const rt = m.getReturnType().getName();
      if (rt.indexOf(APP + ".entity.ad.XYZAdConfigBean$") === 0) {
        console.log("BEAN_GETTER " + m.getName() + " -> " + rt);
      }
    }
  }
});
```

运行：

```bash
frida -U -f com.zjwh.android_wh_physicalfitness -l tools/frida/enumerate-ads.js
# 或把上面的探针保存成临时文件后：
frida -U -f com.zjwh.android_wh_physicalfitness -l /tmp/ad-probe.js
```

### 4.2 安全阻断器

下面的脚本只实现 P0-P2：开屏 Activity、`AdManager` 和 Provider 的非协程 void/boolean 方法。它故意不阻断 `requestAdConfig`、不阻断 `init`、不返回对象。

```javascript
const APP = "com.zjwh.android_wh_physicalfitness";
const BLOCK = true;

function useClass(name) {
  try {
    return Java.use(name);
  } catch (e) {}
  const loaders = Java.enumerateClassLoadersSync();
  for (let i = 0; i < loaders.length; i++) {
    try {
      loaders[i].loadClass(name);
      Java.classFactory.loader = loaders[i];
      return Java.classFactory.use(name);
    } catch (e) {}
  }
  return null;
}

function hasContinuation(overload) {
  return overload.argumentTypes.some(
    (t) => t.className === "kotlin.coroutines.Continuation"
  );
}

function defaultValue(retType) {
  if (retType === "void") return undefined;
  if (retType === "boolean") return false;
  return null;
}

function hookSafeMethods(className, nameRegex, label) {
  const C = useClass(className);
  if (C === null) {
    console.log("[ad] missing " + className);
    return;
  }

  const seen = new Set();
  const declared = C.class.getDeclaredMethods();
  for (let i = 0; i < declared.length; i++) {
    const methodName = declared[i].getName();
    if (!nameRegex.test(methodName)) continue;
    if (methodName === "<init>" || methodName === "<clinit>") continue;
    if (methodName.endsWith("$default")) continue;
    seen.add(methodName);
  }

  for (const methodName of seen) {
    let overloads;
    try {
      overloads = C[methodName].overloads;
    } catch (e) {
      continue;
    }
    for (const overload of overloads) {
      const retType = overload.returnType.className;
      const suspendLike = hasContinuation(overload);
      if (suspendLike || (retType !== "void" && retType !== "boolean")) {
        console.log("[ad] observe " + label + " " + methodName + " ret=" + retType + " suspendLike=" + suspendLike);
        continue;
      }
      const original = overload;
      overload.implementation = function () {
        console.log("[ad] hit " + label + " " + methodName + " ret=" + retType);
        if (BLOCK) return defaultValue(retType);
        return original.apply(this, arguments);
      };
    }
  }
}

Java.perform(function () {
  const AdActivity = useClass(APP + ".mvi.splash.AdActivity");
  if (AdActivity !== null) {
    const onCreate = AdActivity.onCreate.overload("android.os.Bundle");
    onCreate.implementation = function (bundle) {
      console.log("[ad] AdActivity.onCreate");
      const ret = onCreate.call(this, bundle);
      this.finish();
      return ret;
    };
  }

  hookSafeMethods(APP + ".advertise.AdManager", /^(load|show|request|getAd|refresh)/, "manager");

  const providers = [
    "adgain.AdGainAdProvider",
    "guandian.GuandianAdProvider",
    "lingye.LingYeAdProvider",
    "tianmu.TianMuAdProvider",
    "xyz.XyzAdProvider"
  ];
  for (const p of providers) {
    hookSafeMethods(APP + ".advertise." + p, /^load/, "provider:" + p);
  }
});
```

### 4.3 LSPosed 骨架

LSPosed 先实现同样保守的 P0-P2；方法签名不确定时，用反射按“名字 + 参数 + 返回类型”筛选，而不是写死 `findAndHookMethod` 的参数表。

```java
public final class AdRemovalHook implements IXposedHookLoadPackage {
    private static final String PKG = "com.zjwh.android_wh_physicalfitness";
    private static final String TAG = "AdRemoval";

    @Override
    public void handleLoadPackage(LoadPackageParam lp) {
        if (!PKG.equals(lp.packageName)) return;
        hookAdActivity(lp.classLoader);
        hookSafeMethods(lp.classLoader,
            PKG + ".advertise.AdManager",
            "^(load|show|request|getAd|refresh).*");
        hookSafeMethods(lp.classLoader,
            PKG + ".advertise.adgain.AdGainAdProvider",
            "^load.*");
        hookSafeMethods(lp.classLoader,
            PKG + ".advertise.guandian.GuandianAdProvider",
            "^load.*");
        hookSafeMethods(lp.classLoader,
            PKG + ".advertise.tianmu.TianMuAdProvider",
            "^load.*");
    }

    private static void hookAdActivity(ClassLoader cl) {
        XposedHelpers.findAndHookMethod(
            PKG + ".mvi.splash.AdActivity", cl, "onCreate",
            android.os.Bundle.class,
            new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    android.app.Activity activity =
                        (android.app.Activity) param.thisObject;
                    Log.i(TAG, "AdActivity.onCreate -> finish");
                    activity.finish();
                }
            }
        );
    }

    private static void hookSafeMethods(ClassLoader cl, String className, String regex) {
        Class<?> c = XposedHelpers.findClassIfExists(className, cl);
        if (c == null) return;
        for (Method m : c.getDeclaredMethods()) {
            if (!m.getName().matches(regex)) continue;
            if (hasContinuation(m)) continue;
            Class<?> r = m.getReturnType();
            if (r != void.class && r != boolean.class) continue;
            XposedBridge.hookMethod(m, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    Log.i(TAG, "block " + className + "." + m.getName());
                    param.setResult(r == boolean.class ? Boolean.FALSE : null);
                }
            });
        }
    }

    private static boolean hasContinuation(Method m) {
        for (Class<?> p : m.getParameterTypes()) {
            if ("kotlin.coroutines.Continuation".equals(p.getName())) return true;
        }
        return false;
    }
}
```

注意：`XC_MethodHook` 的匿名内部类里引用 `r` 和 `m` 需要是 effectively final；实际工程里把这两个值复制到局部 `final` 变量即可。这个骨架的重点是筛选规则，不是最终编译版本。

## 5. 失败风险

| 现象 | 可能原因 | 处理 |
| --- | --- | --- |
| 开屏黑屏/卡住 | `AdActivity.finish()` 早于原 `onCreate`，或调用方等待广告结果 | 先调用原 `onCreate`，再 `finish`；若仍卡，回退 P0 |
| 首页空白/无内容 | `AdManager` 的 load 同时负责内容占位或状态回调 | 只阻断 `show`，保留 load；或改为 Provider 层 |
| 页面 loading 不结束 | 被阻断的方法是协程/回调入口，调用方等待 resume | 跳过 `Continuation` 参数；不要返回 `null` |
| NPE/`NullPointerException` | 返回对象的方法被返回 `null`，或伪造 bean 缺字段 | 只阻断 void/boolean；P3 先改真实对象 |
| 广告仍在 | Hook 名不对、类加载器不对、R8 改名 | 用探针确认真实方法；用 classloader 回退 |
| 应用启动即崩 | 阻断了 `init` 或 SDK 初始化，Provider 状态为空 | 回退 P5；保持 init，先阻断 load/show |
| 某些页面广告消失但功能异常 | 广告 SDK 与页面数据/埋点耦合 | 按页面回退，保留统计/初始化 |
| Frida attach 失败/进程退出 | 壳的 Frida 检测、Waydroid 翻译层限制 | 用真 ARM64 + LSPosed；见 `analysis/findings/2026-10-29-first-pass.md:116-136` |
| 冷启动首次无广告、第二次有 | 预加载/缓存路径未被阻断 | 增加进程重启测试，清理缓存后再测 |
| 应用更新后全部失效 | 类名/方法名随版本变化 | 以返回类型/参数结构匹配为主，类名做版本适配 |

## 6. 验证矩阵

每个阶段都要保留“基线”和“回退”两组结果。只验证“广告没了”不够，主流程崩溃和页面空白同样是失败。

| ID | 场景 | 操作 | 通过标准 | 失败信号 | 关联层 |
| --- | --- | --- | --- | --- | --- |
| V0 | 未修改基线 | 冷启动 3 次，记录广告出现位置 | 建立广告位清单 | 无法稳定复现 | 无 |
| V1 | 冷启动开屏 | 强停后启动，观察 `AdActivity` | 不出现开屏广告，能进入首页 | 黑屏、卡在启动页 | P0 |
| V2 | 首页 banner | 进入首页，刷新 3 次 | 不出现 banner，首页内容正常 | 空白占位、布局错位 | P1/P2 |
| V3 | 首页信息流 | 滑动首页信息流 | 不出现原生 express 广告 | 列表卡顿、重复项 | P1/P2 |
| V4 | 跑步记录页 | 进入记录详情/历史 | 不出现插屏/原生广告 | 页面不加载、返回异常 | P1/P2 |
| V5 | 返回首页 | 从记录页返回首页 | 不出现返回插屏 | 返回被拦截、白屏 | P1/P2 |
| V6 | 我的页面 | 进入“我的” | 不出现 `INTERSTITIAL_MINE` / `MinePageAd` | 页面模块缺失 | P2/P3 |
| V7 | 登录/退出 | 登录、退出、再登录 | 不崩溃，广告不恢复 | 登录态异常、闪退 | P1/P3 |
| V8 | 隐私同意 | 首次安装/清数据后走隐私弹窗 | 同意后主流程正常 | 同意按钮无响应 | P5 |
| V9 | 弱网/断网 | 飞行模式/限速启动 | 广告超时不影响首页 | 启动超时、ANR | P1/P2 |
| V10 | 进程死亡 | 强停后后台恢复 | 不重复弹广告，状态正常 | 重复开屏、状态丢失 | P0/P1 |
| V11 | 教师/白名单账号 | 用 `WhiteTeacher` 相关账号测试 | 记录该字段对广告位的实际影响 | 误判导致功能关闭 | P3 |
| V12 | 配置为空/缺字段 | 抓包改响应或断网 | 不崩溃，走默认逻辑 | NPE、配置页空白 | P3 |
| V13 | 32 位 ABI | 在 `armeabi-v7a` 环境启动 | Hook 仍能匹配 | 类加载失败 | 全部 |
| V14 | 应用更新 | 换版本后重跑探针 | 方法结构可重新匹配 | 全部 Hook 失效 | 全部 |
| V15 | 反调试/反 Frida | 观察进程是否退出 | 能稳定 attach | attach 即断开 | 环境 |

最低验收组合：V1 + V2 + V4 + V7 + V9。只过 V1 不代表方案可用。

## 7. 对现有文档与脚本的修正

### 7.1 `docs/archive/03-ad-architecture.md`

- 第 91 行把 `XYZAdConfigBean.getAdvOnOff()` 当作稳定 Hook 点。字符串表里同时存在 `J()...AdvOnOff` 形态（`:443356`），说明 getter 可能已被 R8 改写；实现时应按返回类型匹配。
- 第 92 行建议 Hook `requestAdConfig` 并“直接回调全关”。但 `AdvertiseControl$requestAdConfig$1`（`:461135`）说明它可能是协程/异步方法，直接阻断有卡住风险。
- 第 97 行的 `TianmuAd.init` 不是已确认类；真实线索是 `com.tianmu.TianmuSDK`（`analysis/strings/class-descriptors.txt:43428`）。
- 第 97 行的 `GDTAdSdk.init` 不够准确；字符串里明确出现 `GDTAdSdk#initWithoutStart`（`analysis/strings/classes.strings.txt:426335`）。
- 第 50-61 行的广告位列表漏了 `INTERSTITIAL_MINE`（`analysis/strings/classes.strings.txt:451816`）。

### 7.2 `tools/frida/block-ads.js`

- 第 172 行 `com.tianmu.ad.TianmuAd` 未在 `analysis/strings/class-descriptors.txt` 中找到；应改为 `com.tianmu.TianmuSDK` 或先不 Hook。
- 第 173 行 `com.adgain.sdk.api.AdGainSdk` 未在 `analysis/strings/class-descriptors.txt` 中找到；真实类是 `com.adgain.sdk.AdGainSdk`（`analysis/strings/class-descriptors.txt:11394`）。
- 第 174 行 `com.yfanads.android.adx.api.FLSDK` 未在 `analysis/strings/class-descriptors.txt` 中找到；真实类是 `com.yfanads.android.adx.AdxSDK`（`analysis/strings/class-descriptors.txt:48858`）。
- 第 105-106 行对所有命中方法统一返回默认值，包括协程方法；应跳过参数含 `kotlin.coroutines.Continuation` 的方法。
- 第 157-159 行在 `AdActivity.onCreate` 原方法之前 `finish()`；应先调用原 `onCreate`，再 `finish()`。
- 第 177 行 SDK init 的 `/^init$|^initSdk$|^start$/` 没有覆盖 `initWithoutStart`；但 P5 之前不建议启用。

### 7.3 `tools/frida/enumerate-ads.js`

- 只打印 `getDeclaredMethods()` 的 `toString()`，没有单独输出参数/返回类型，也没有 `AdPosition.values()`（`:34-50`）。
- `MAX_CLASSES=400` 只限制初始循环，后续 `loadClass` 仍可能产生大量输出（`:64-79`）。
- 没有 classloader 回退；动态加载的 SDK 类可能被漏掉（`:34-38`）。
- 建议保留它做粗筛，再用 §4.1 的探针做精确签名采集。

## 8. 未决问题

1. `requestAdConfig` 的真实参数和返回类型；是否 `suspend`；配置 URL 和 JSON 结构。
2. `XYZAdConfigBean` 的 getter 真实名称；`AdvOnOff.position` 的类型和语义；`WhiteTeacher.onoff` 的类型。
3. `AdManager.load*` 是否真实存在；是否存在统一的 `show` 入口。
4. 每个 Provider 与下游 SDK 的对应关系；`LingYeAdProvider`、`XyzAdProvider` 的方法。
5. `AdPosition` 的完整枚举成员和 ordinal。
6. 壳是否检测 Frida/LSPosed；应用更新后类名是否变化。

（**以下为历史计划，不执行**）下一步应先做 P-1 探针和 V0 基线，不要直接上 P3/P5。拿到真实签名后，再把本文的 `hookSafeMethods` 目标列表替换成精确的 `overload(...)`。

## 9. 实施检查清单

（**以下为历史计划，不执行**）

- [ ] 在真 ARM64 设备上跑通 §4.1 探针，保存输出。
- [ ] 记录 `AdPosition.values()` 和方法签名。
- [ ] 只启用 P0，跑 V1。
- [ ] 启用 P1，跑 V2/V4/V5/V7/V9。
- [ ] 逐个启用 P2，每次只加一个 Provider。
- [ ] P3 先观察 getter，再改真实 bean。
- [ ] P5 最后做，且每次只动一个 SDK。
- [ ] 记录每个版本的类名/方法签名差异。
- [ ] 回退方案：关闭对应 hook 开关，不需要重装 APK。
