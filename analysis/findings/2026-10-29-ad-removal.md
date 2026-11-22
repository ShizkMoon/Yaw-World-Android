# 2026-10-29 广告去除静态证据核对

## 范围

目标：核对 `docs/archive/02-ad-inventory.md`、`docs/archive/03-ad-architecture.md`、`analysis/strings/`、Manifest 和现有 Frida 脚本，判断哪些广告类/方法线索可以直接用于 Frida/LSPosed，哪些只能算推断。

样本：`com.zjwh.android_wh_physicalfitness` 7.3.93 (407)，SHA-256 `1eefb0bd81adb5af29ef701fd8f3daf53b926b76f4b2a057e62e195ba873b3c7`。

## 命令

```bash
unzip -l apk/base.apk | rg 'classes.dex|libapp.so'
unzip -p apk/base.apk classes.dex | python3 -c '...读取 dex header...'
rg -n '<pattern>' analysis/strings/classes.strings.txt
rg -n '<pattern>' analysis/strings/class-descriptors.txt
sed -n '530,542p' analysis/recon/manifest.xmltree
```

本轮没有可用的 ARM64 注入环境，未执行运行时验证；以下全部是静态证据。

## 关键观察

### 1. 业务方法体不可静态读取

`classes.dex` 头：

```text
file_size       71061232
string_ids_size 1061
type_ids_size   133
method_ids_size 656
class_defs_size 30
data_size       50244
```

同一结果记录在 `analysis/findings/2026-10-29-first-pass.md:47-54`。jadx 只产出 31 个 Java 文件，主体在 `com/netease/nis/wrapper/`，见 `:65-69`。

结论：`analysis/strings/` 里的类名、字段名、方法名和 Kotlin 源文件元数据可以作为线索，但不能证明某个方法的完整签名，也不能证明方法体逻辑。

### 2. AdvertiseControl

类描述符：

```text
com/zjwh/android_wh_physicalfitness/advertise/AdvertiseControl
```

证据：`analysis/strings/class-descriptors.txt:50687`。

方法线索：

| 字符串 | 行号 | 判断 |
| --- | --- | --- |
| `requestAdConfig` | `analysis/strings/classes.strings.txt:492932` | 方法名存在 |
| `requestAdConfig$default` | `:492933` | Kotlin 默认参数桥接，高置信 |
| `AdvertiseControl$requestAdConfig$1` | `:461135`、`analysis/strings/class-descriptors.txt:50690` | 异步/协程内部类，高置信 |
| `getPlatformDecorationEffective` | `:480295` | 方法名存在 |
| `AdvertiseControl$getPlatformDecorationEffective$1` | `:461134` | 异步形态 |
| `AdvertiseControl.kt` | `:465651-465678` | 216 行源文件元数据 |

判断：

- `requestAdConfig` 是异步方法的置信度高，但“一定 `suspend`”未确认。
- 没有参数/返回类型，不能写死 `requestAdConfig(...)` 的 Hook 签名。
- 直接用 `return null` 阻断有卡住风险，不应作为第一层。

### 3. XYZAdConfigBean

类描述符：`analysis/strings/class-descriptors.txt:51411`。

字段与 `toString`：

```text
XYZAdConfigBean(expiredOpenScreen=...)
AdvOnOff(position=...)
ExpiredOpenScreen(interval=...)
IndexScreen(interval=...)
MinePageAd(interval=...)
ReturnIndexScreen(interval=...)
RunScreen(advType=...)
WhiteTeacher(onoff=...)
```

证据：`analysis/strings/classes.strings.txt:469313`、`:448203`、`:451027`、`:451930`、`:463772`、`:465263`、`:465348`、`:469118`。

7 参数构造器线索：

```text
(ExpiredOpenScreen, IndexScreen, ReturnIndexScreen, RunScreen,
 AdvOnOff, WhiteTeacher, MinePageAd)V
```

证据：`analysis/strings/classes.strings.txt:443870`。高置信是构造器，但没有方法体，不能断言归属。

getter 线索：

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

判断：

- `getAdvOnOff` 可能不是实际方法名；实现应枚举无参、返回 `XYZAdConfigBean$...` 的方法。
- 不能仅凭 `J()` 等字符串证明 class→method 归属；这是“高置信线索”，不是已确认签名。
- `S()` 同时对应两个返回类型，说明方法名不唯一，必须看返回类型/字段。

### 4. AdManager

类描述符：`analysis/strings/class-descriptors.txt:50677`。

辅助线索：

- `AdManager$WhenMappings`：`analysis/strings/class-descriptors.txt:50678`。
- `AdManager.kt`：`analysis/strings/classes.strings.txt:465604-465615`。
- `AdManager.init: finished`：`:448179`。
- `AdManager$WhenMappings` 与 `AdPosition` 同段：`:461123-461131`。

判断：

- 类名、`init` 调用路径已确认。
- `load*`/`show*` 是文档推断（`docs/archive/03-ad-architecture.md:93`），当前没有方法描述符证据。
- 应先 dump，再按“非协程 + void/boolean”规则阻断。

### 5. AdPosition

类描述符：`analysis/strings/class-descriptors.txt:50685`。

数组描述符：

```text
[Lcom/zjwh/android_wh_physicalfitness/advertise/AdPosition;
```

证据：`analysis/strings/classes.strings.txt:469844`、`:544813`。

候选常量：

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

证据：`HOME_BANNER_CLICK` `:451541`；`HOME_NATIVE_EXPRESS` `:451546`；`INTERSTITIAL` 到 `INTERSTITIAL_RUN_RECORD` `:451812-451817`；`RUN_RECORD_NATIVE_EXPRESS` `:465049`；`SPLASH` `:466400`。

判断：

- `AdPosition` 很可能是 enum，但成员归属未确认。
- `docs/archive/03-ad-architecture.md:50-61` 漏了 `INTERSTITIAL_MINE`（`:451816`）。
- 实现必须 `values()` 打印，不要硬编码 ordinal。

### 6. Provider

类描述符：

| Provider | 行号 |
| --- | --- |
| `AdGainAdProvider` | `analysis/strings/class-descriptors.txt:50696` |
| `GuandianAdProvider` | `:50714` |
| `LingYeAdProvider` | `:50722` |
| `TianMuAdProvider` | `:50723` |
| `XyzAdProvider` | `:50727` |

方法内部类：

```text
AdGainAdProvider$init$1/2
AdGainAdProvider$loadForPage$1/2
AdGainAdProvider$loadHomeBannerNative$1
AdGainAdProvider$loadSportBannerNative$1
GuandianAdProvider$getAd$1
GuandianAdProvider$loadInteraction$1
GuandianAdProvider$loadRunHistoryAd$1
GuandianAdProvider$loadSplash$1
GuandianAdProvider$loadVideoAd$1
TianMuAdProvider$getSuspendAd$1
TianMuAdProvider$init$1
```

证据：`analysis/strings/classes.strings.txt:461142-461172`。

`init` 调用日志：

```text
Before AdGainAdProvider.init
Before GuandianAdProvider.init
Before TianMuAdProvider.init
Before XyzAdProvider.init
...
After AdGainAdProvider.init
After GuandianAdProvider.init
After TianMuAdProvider.init
After XyzAdProvider.init
```

证据：`:449106-449109` 与 `:448311-448314`。

判断：

- `AdGain`/`Guandian` 的方法名最完整，适合作为 Provider 层首批目标。
- `LingYe`/`Xyz` 只有类名和 init 日志，不能硬编码 `load*`。
- 方法内部类说明 `$1` 方法大概率异步，阻断时要跳过 `Continuation`。

### 7. SDK 初始化类核对

| SDK | 真实类描述符 | 证据 | 备注 |
| --- | --- | --- | --- |
| Pangle | `com.bytedance.sdk.openadsdk.TTAdSdk` | `analysis/strings/class-descriptors.txt:26105` | `init`/`start` 字符串存在，签名待验证 |
| GDT | `com.qq.e.comm.managers.GDTAdSdk` | `:42063` | 字符串明确有 `initWithoutStart`，见 `analysis/strings/classes.strings.txt:386734`、`:426335` |
| 快手 | `com.kwad.sdk.api.KsAdSDK` | `:39348` | 另有 `KsAdSDKImpl`，`:396608` |
| 百度 | `com.baidu.mobads.sdk.api.BDAdConfig` | `:14951` | 没有 `BDAdSDK` 描述符 |
| 天目 | `com.tianmu.TianmuSDK` | `:43428` | 不是 `com.tianmu.ad.TianmuAd` |
| AdGain | `com.adgain.sdk.AdGainSdk` | `:11394` | 不是 `com.adgain.sdk.api.AdGainSdk` |
| YFAN | `com.yfanads.android.adx.AdxSDK` | `:48858` | 不是 `com.yfanads.android.adx.api.FLSDK` |
| 华为 | 未找到 `HWAds` 描述符 | 只有 `com.huawei.openalliance.ad.*` / `com.huawei.hms.ads.*` 资源类 | 不要写不存在的类 |
| 小米 Mimo | `com.miui.zeus.mimo.sdk.MimoSdk` | `:40274` | 另有 `MimoSdkInitHolder`，`:40867` |
| 京东 | `com.jd.ad.sdk.bl.initsdk.JADYunSdk` | `:38115` | 配置类 `JADYunSdkConfig`，`:38121` |

判断：类名已确认，`init` 方法签名未确认。SDK init 只能作为最后一层。

### 8. 现有 Frida 脚本问题

`tools/frida/block-ads.js`：

- 第 172 行 `com.tianmu.ad.TianmuAd` 未在 `analysis/strings/class-descriptors.txt` 中找到；真实线索 `com.tianmu.TianmuSDK`。
- 第 173 行 `com.adgain.sdk.api.AdGainSdk` 未在 `analysis/strings/class-descriptors.txt` 中找到；真实类 `com.adgain.sdk.AdGainSdk`。
- 第 174 行 `com.yfanads.android.adx.api.FLSDK` 未在 `analysis/strings/class-descriptors.txt` 中找到；真实类 `com.yfanads.android.adx.AdxSDK`。
- 第 105-106 行统一返回默认值，没有排除 `Continuation`，会误伤协程。
- 第 157-159 行在 `AdActivity.onCreate` 原方法前 `finish()`，应先调用原方法。
- 第 177 行未覆盖 `GDTAdSdk.initWithoutStart`。

`tools/frida/enumerate-ads.js`：

- 只打印 `getDeclaredMethods().toString()`，没有参数/返回类型结构化输出（`:34-50`）。
- 没有 `AdPosition.values()`。
- 没有 classloader 回退（`:34-38`）。
- 建议保留粗筛，另加 `docs/archive/11-ad-removal-plan.md` §4.1 的探针。

## 与 docs/archive/02、docs/archive/03 的差异

`docs/archive/02-ad-inventory.md` 的类清单、Provider 清单和 SDK 前缀统计与字符串证据一致；没有需要推翻的结论。

`docs/archive/03-ad-architecture.md` 需要修正/降级：

1. `:91` 的 `getAdvOnOff()` 不能当作稳定 Hook 名；应改为“按返回类型匹配 getter”。
2. `:92` 的 `requestAdConfig()` 直接阻断风险高；`AdvertiseControl$requestAdConfig$1` 说明它是异步路径。
3. `:97` 的 `TianmuAd.init` 不是已确认类；真实线索 `com.tianmu.TianmuSDK`。
4. `:97` 的 `GDTAdSdk.init` 应至少考虑 `initWithoutStart`，字符串证据在 `analysis/strings/classes.strings.txt:426335`。
5. `:50-61` 漏了 `INTERSTITIAL_MINE`，见 `analysis/strings/classes.strings.txt:451816`。

## 置信度汇总

| 结论 | 置信度 | 证据 |
| --- | --- | --- |
| 业务方法体缺失，不能声称签名确认 | 已确认 | dex header + jadx 输出 |
| `AdActivity` 是真实 Activity | 已确认 | Manifest `:534-535` |
| `AdvertiseControl`/`AdManager`/`AdPosition`/Provider 类存在 | 已确认 | 类描述符 |
| `requestAdConfig` 异步 | 高置信 | `$1` 内部类 + `$default` |
| Provider `init`/`load*` 方法名 | 高置信 | 方法内部类 + 日志字符串 |
| `XYZAdConfigBean` getter 被改写为单字母 | 高置信 | `J()...` 等字符串 |
| `AdPosition` 完整成员 | 待验证 | 只有候选字符串 |
| 各 Provider 对应哪个 SDK | 待验证 | 类名无法建立映射 |
| 各方法参数/返回类型 | 待验证 | 无方法体 |

## 未决问题

- `requestAdConfig` 的真实 URL、响应 JSON、是否 `suspend`。
- `AdvOnOff.position` 的类型/语义；`WhiteTeacher.onoff` 的类型。
- `AdManager` 是否有统一 load/show 方法。
- `LingYeAdProvider`、`XyzAdProvider` 的方法。
- `AdPosition` 完整枚举和 ordinal。
- 壳的 Frida/LSPosed 检测行为。

## 交付

可执行方案、Hook 优先级、Frida/LSPosed 代码骨架和验证矩阵见 `docs/archive/11-ad-removal-plan.md`。本轮未修改 `client/` 或其他 worker 文档。
