# 业务层逆向总览（Android / dex）

日期：2026-10-30。对象：`analysis/dump/business.dex`（业务 dex，8,958,176 B）与
`analysis/dump/netease-sdk.dex`（第三方 SDK dex，9,690,004 B），补充以
`analysis/apktool/`（shell + manifest + 资源）与 `analysis/dump/classes.dex`（壳 dex）。

**本文的定位**：把业务 dex 按「分层 → 启动 → 网络 → 风控 → 登录 → 第三方 → 盲区」
七层摊平，给出可直接照抄的检索路径。登录契约细节**不重复**
[`docs/14-login-contract.md`](14-login-contract.md)；native salt / headerSign 的
密码学细节**不重复** [`docs/15-native-salt-and-headersign.md`](15-native-salt-and-headersign.md)；
端点清单**不重复** [`docs/16-endpoint-coverage.md`](16-endpoint-coverage.md)。本文只引用。

**证据约定**

| 标记 | 含义 |
| --- | --- |
| `路径:行号` | 静态可见（jadx 输出或 smali），行号即该文件行号 |
| `grep … → N` | 检索命令与命中数，可复现 |
| **confirmed** | dex / manifest / 原生库直接可读 |
| **likely** | 静态代码支持，但调用方或服务端未验证 |
| **unconfirmed** | 客户端里没有答案，须抓包 / 动态 / 服务端确认 |

**前置事实（两条，后面各章都依赖）**

1. jadx 输出目录做了一次**包名重映射**：dex 里是 `utils/` 与 `mvi/me/`，输出里是
   `core/` 与 `mvi/mine/`。证据见 §1.3。
2. 这份 dump **不是全量 dex**：`entity/`、`databinding/`、`adapter/`、`advertise/`、
   `common/`、`application/` 等 12 个包只出现在 `type_ids` 引用里，**没有任何
   `class_def`**。证据见 §1.2 / §7.2。

---

## 0 结论速览

| # | 结论 | 证据 |
| --- | --- | --- |
| 1 | 业务 dex 结构完好（adler32 与 file_size 对得上），jadx 只吐了 36.7% 的类；缺的不是「损坏」，是**分 dex 缺失** | §1.2、§7.2；`python3 /tmp/dexlib.py` 校验 |
| 2 | 网络栈是 4 个拦截器的固定顺序：超时 → 错误映射 → 头部 → 加密（后者受开关控制） | `net/OooO0o.java:20-26` |
| 3 | `ApiCryptoPolicy` 的 NORMAL_URL 兜底**在代码层面是死逻辑**：循环里置位后必然落到 `z = false`，所以只声明了 `@ApiCrypto` 的接口是明文，其余全加密 | `net/OooO00o.java:45-60`；smali 复核 §3.3 |
| 4 | 错误码映射集中在一个拦截器，HTTP 401/402/404 与 8 类异常全部映射成 `ApiException` | `o00OoOO/OooOOOO.java:37-116` |
| 5 | 请求头分「lite / 全量」两套；两者都携带 `DeviceId = MD5(OAID or 兜底串)`、`isRoot`、`nonce` | `net/OooO0OO.java:29-95`、`core/CacheDataUtils.java:114-152`、`core/HttpUtil.java:105-126` |
| 6 | Root 检测是 6 项或运算（test-keys / Superuser.apk / 5 条 su 路径 / `which su` / busybox / 第 6 项在缺失的 `common/BaseActivity` 之外） | `core/o00oO0o.java:70-93`、`:206-208` |
| 7 | GeeTest 有三条独立触发路径：登录 `checkGeeUse`、跑单上传 `gtCheckFailed`、`GeeGuard` 态势提交 | §4.3 |
| 8 | 登录错误码 18001/18002/18003/18010/18011 加 10504 构成一个 6 分支状态机；自动登录 `loginType = 0` | `mvi/login/LoginViewModel.java:51-58`、`:187-246` |
| 9 | token 落 SharedPreferences 文件 `share_date`，键 `http_token` / `http_uid`，每次请求前会从 `UserInfo` 回填 | `core/o0000OO0.java:9-24`、`net/OooO0OO.java:32-47` |
| 10 | 加固残留有两个：易盾 shell（30 个类）与爱加密桩（`ijiami_1011` 2 个类，无人引用） | §7.1、§7.3 |

---

## 1 包结构与分层

### 1.1 全量包表（class_def 与 type 引用对照）

统计口径：`/tmp/dexlib.py` 逐个 `class_def` 取 `class_idx → type_ids → string_ids`，
按 `com/zjwh/android_wh_physicalfitness/` 之后的**第一段路径**分组；
`type_ids` 一列是同口径的「被引用类型数」。

```text
pkg              class_defs type_ids
mvi                    2963     2963
view                    624      624
utils                   601      601      ← jadx 输出为 core/
hybrid                  382      382
entity                    0      312      ← 只有引用，无实现
net                     282      282
databinding               0      188      ← 只有引用
adapter                   0       95      ← 只有引用
wearable                 82       82
httpmanager              64       64
statistics               63       63
manager                  57       57
othe                     49       49
common                    0       19      ← 只有引用
advertise                 0       17      ← 只有引用（16 类 + 1 数组类型）
service                  16       16
(root)                    0       13
baiduFace                 0       10
mvp                       9        9
model                     8        8
ext                       0        5
secruity                  5        5
application                0        4      ← 只有引用
activity                  0        2
wxapi                     2        2
aop                       0        1
receiver                  1        1
sum defs 5208, sum types 5873
```

分组脚本（可复现）：

```bash
python3 -I - <<'EOF'
import sys; sys.path.insert(0,'/tmp')
from dexlib import Dex
from collections import Counter
d=Dex('analysis/dump/business.dex'); P='Lcom/zjwh/android_wh_physicalfitness/'
cd=Counter()
for x in d.classes():
    n=x['name']
    if n.startswith(P):
        r=n[len(P):].lstrip('L'); cd[r.split('/')[0] if '/' in r else '(root)']+=1
types=set(d.type(i) for i in range(d.tdsz)); td=Counter()
for t in types:
    if t.startswith(P):
        r=t[len(P):].lstrip('L'); td[r.split('/')[0] if '/' in r else '(root)']+=1
for s in sorted(td, key=lambda s:-td[s]): print(s, cd[s], td[s])
EOF
```

### 1.2 分层判读

| 层 | 包 | 规模 | 代表性类（真实路径） | 判读 |
| --- | --- | --- | --- | --- |
| **hybrid（Flutter 宿主）** | `hybrid/` | 382 类 / 129 个 java 文件 | `hybrid/ui/HybridContainerActivity`、`hybrid/channels/NativeNetworkChannel`、`hybrid/channel_runtime/net/NativeNetworkBootstrap`、`hybrid/application/FlutterCore` | 15 个子包：`application / base / channel / channel_runtime / channels / crash / demo / dialog / engine / log / protocol / router / sync / ui / utils`，是「原生壳 + Flutter 页面」的桥 |
| **net（网络）** | `net/` | 282 类 / 262 个 java 文件 | `net/CommonApiManager`、`net/CommonServer`、`net/DiscoveryServer`、`net/PartnerServer`、`net/SystemServer`、`net/CommonEncryptionInterceptor`、`net/OooO00o`(policy) | Retrofit service 接口 4 个 + 拦截器 4 个 + 加密/头部逻辑；`net/glide/` 另挂 Glide 的 OkHttp 集成 |
| **core（jadx 重命名后的 utils）** | `utils/` → 输出 `core/` | 601 类 / 290 个 java 文件 | `core/CacheDataUtils`、`core/HttpUtil`、`core/AppExtendKt`、`core/o00oO0o`（设备/Root）、`core/OAidHelper`、`core/o0000OO0`（SP）、`core/geetst/*`、`core/DeepKnowUtils` | 全应用的地基：设备指纹、KV、签名、埋点、GeeTest 封装 |
| **advertise（广告）** | `advertise/` | **0 类实现 / 17 条类型引用** | `AdManager`、`AdPosition`、`AdConstant`、`AdMatchStrategyResolver`、`AdPvTrackIds`、`IAdCallback`、`banner/BannerSlideComposer`、`guandian/GuandianAdProvider`、`tianmu/TianMuAdProvider`、`adgain/AdGainAdProvider`、`xyz/XyzAdProvider` | 只剩签名（import、回调签名），**方法体全部在缺失的 dex 分片里** |
| **running（跑步）** | `mvi/sport/`、`mvi/run/` | `mvi` 整体 2963 类 | `mvi/sport/BaseRunPImpl`、`mvi/sport/BaseDueRunPImpl`、`mvi/sport/RunSequencePImpl`、`mvi/sport/CreditRunPIml`、`mvi/run/mode/RunHistoryDetailPImpl` | 没有独立的 `running/` 包，跑步域落在 `mvi/sport` + `mvi/run` 两支 |
| **mvi（页面 + ViewModel）** | `mvi/` | 2963 类 / 825 个 java 文件 / 26 个子目录 | `mvi/login/LoginViewModel`、`mvi/splash/SplashActivity`、`mvi/home/HomeActivity`、`mvi/me/AttendanceActivity` | 页面、PImpl、ViewModel 混在同一层，按业务子域再分 26 个目录 |
| **view（自定义控件）** | `view/` | 624 类 / 161 个 java 文件 | `view/running/RunStartButtonState`、`view/dialog/*` | UI 组件层 |
| 其它 | `wearable` 82、`httpmanager` 64、`statistics` 63、`manager` 57、`othe` 49、`service` 16、`mvp` 9、`model` 8、`secruity` 5、`wxapi` 2、`receiver` 1 | — | `httpmanager/net/RequestManager`、`manager/OooO`（SDK 初始化）、`statistics/AdEventTrackingManager`、`secruity/SecretUtils` | `httpmanager` 是 Retrofit/OkHttp 的封装底座；`manager/OooO` 是第三方 SDK 的统一装配点 |

关键点：**`advertise` 是唯一「有引用无实现」的业务包**：`type_ids` 里 17 条
（16 个类 + 1 个 `[L…AdPosition;` 数组类型，见 §1.1 上方脚本），`class_def` 0 条，
jadx 输出目录里也没有 `advertise/`。业务侧对它的引用却很密：

```text
$ grep -rn '\.advertise\.' analysis/jadx-business/sources --include=*.java | wc -l
29                                    # 29 行引用
$ grep -rl '\.advertise\.' … | wc -l
9                                     # 分布在 9 个文件
```

9 个文件：`mvi/splash/SplashActivity`、`mvi/splash/AdActivity`、`mvi/home/HomeViewModel`、
`mvi/home/fragment/HomeFragment`、`mvi/home/fragment/SportFragment`、`mvi/login/LoginViewModel`、
`mvi/register/TouristAccountViewModel`、`mvi/run/mode/RunHistoryDetailPImpl`、
`statistics/AdEventTrackingManager`。

`SplashActivity` 里 `import ...advertise.AdManager / AdPosition / IAdCallback /
guandian.GuandianAdProvider`（`mvi/splash/SplashActivity.java:19-22`），实现了
`onAdClicked/onAdDismiss/onAdExposed/onAdOff` 四个回调（`:145-170`），
但 `AdManager` 只有 1 条 `class_def` 引用、0 个方法体。
所以 [`docs/archive/11-ad-removal-plan.md`](archive/11-ad-removal-plan.md) 里「AdManager 没有方法体」的
观察**成立且原因确定了**：不是 jadx 失败，是这块 dex 没 dump 出来（§7.2）。

### 1.3 jadx 输出与 dex 的包名错位（**读任何行号前必须知道**）

| dex 里的包 | jadx 输出里的包 | 文件数 | 证据 |
| --- | --- | --- | --- |
| `…/utils/` | `…/core/` | dex 601 类 / 输出 290 个 java | `type_ids` 里 `…/core/` **0 条**，`…/utils/` 601 条；而 `core/AppExtendKt.java:447` 的匿名类注释写着 `com.zjwh.android_wh_physicalfitness.utils.AppExtendKt$toMD5$1`，包声明却是 `core` |
| `…/mvi/me/` | `…/mvi/mine/` | dex 544 类型（542 有实现）/ 输出 178 个 java | `mvi/mine/AttendanceActivity.java` 类体引用 `Lcom/…/mvi/me/AttendanceActivity;`；`mvi/me/` 在输出里不存在 |

重命名标记本身可检索：

```bash
$ grep -rh 'renamed from' analysis/jadx-business/sources --include=*.java | wc -l
711
$ grep -rl 'renamed from' analysis/jadx-business/sources --include=*.java | wc -l   # 命中文件数
```

`reason:` 后续值是 `from kotlin metadata` / `invalid class name` / `avoid collision
after fix types in other method` / `collision with other inner class name` 等，
说明这一层改名是 jadx 的**命名策略**（含 Kotlin metadata 恢复），不是包结构调整。
**引用行号时请以 `core/`、`mvi/mine/` 的实际路径为准；文档里出现的 `utils/…`、
`mvi/me/…` 都指同一批类的原始 dex 名。**

---

## 2 启动链（Application → splash → 主 Activity）

### 2.1 实际顺序

```text
1. Zygote fork → 加载 classes.dex（30 个壳类）
2. android:name="com.netease.nis.wrapper.MyApplication"（manifest:165）
   → MyApplication.attachBaseContext(:1761) 释放/加载 libnesec.so
   → :1179  a(Context) 取/建 Application 实例
   → :1187  MyJni.ra(Context, Application)（shell 内部交接，细节在 .so）
3. a(Context)（MyApplication.smali:124-192）
   → ClassLoader.loadClass(strAppName)（:162）→ newInstance()（:168）→ 存 newApp 字段
   → strAppName 由 Base64+XOR 解出：'com.netease.nis.wrapper.MyApplication'
     （smali:54-59，密钥见 §7.1）
4. 反射拿到的类名 **就是壳类自己**，所以 newApp 得到的仍是壳实例；
   业务侧的 `application/MyApplication` 只在 type_ids 里（§1.1），
   「业务 Application 由谁、在何时实例化」—— **unconfirmed**（在 MyJni 的 native 里）
5. MyApplication.onCreate(:1761 起)，顺序为
   :1768 super.onCreate → :1770 a()Z 检查 → :1786 getBaseContext
   → :1792 MyJni.run(Context, newApp) → :1801 MyJni.ip(newApp)
   → :1805 newApp.onCreate()   ← 业务 Application 的 onCreate 由**壳转调**
   → 之后 :1863 又一次 MyJni.ip
6. 业务侧可见的 Application 基类只有一个：hybrid/application/FlutterApplication
   （`public abstract class FlutterApplication extends Application`，:18）
   onCreate → FlutterCore.INSTANCE.install(this, isDebugPanelEnabled(), …)（:91-93）
   install 内：HybridEngineManager.init → HybridStackManager.init →
   10 条 route 注册（:56-65）→ registerActivityLifecycleCallbacks（:69）
7. SplashActivity（manifest:167-178，MAIN/LAUNCHER + scheme `zjwh`）
   → 20 个 native 方法，含 startData()/startJump()/getViewModel()（SplashActivity.java:364-398）
```

### 2.2 谁是真入口、谁只是容器

| 项 | 证据 | 结论 |
| --- | --- | --- |
| 进程入口 | `manifest:165` `android:name="com.netease.nis.wrapper.MyApplication"` | 壳类，**confirmed** |
| 壳是否反射真实 Application | `MyApplication.smali:1179`（`a(Context)`）、`:1187`（`MyJni.ra`）、`a(Context)` 体 `:124-192`（`loadClass` :162、`newInstance` :168） | **confirmed 递归**：解出的类名就是壳类自己，`newApp` 最终指向壳实例；业务 Application 的实例化在 `MyJni.ra` 的 native 里，**unconfirmed** |
| 是否有 FlutterActivity | `grep -n 'FlutterActivity' AndroidManifest.xml` → 0 行 | **不存在**；Flutter 走 `FlutterEngine` + `FlutterView` 组件化嵌入，不是 `FlutterActivity` |
| 容器型 Activity | `hybrid/ui/HybridContainerActivity extends BaseActivity`（:29），manifest:217 声明，`containerRoute`/`containerParams`/`hybridFlutterHost` 字段（:28 Metadata） | 只是 Flutter 页面宿主，**confirmed** |
| 第二个容器 demo | `manifest:166` `HybridMultiContainerDemoActivity`（exported=true） | 多容器快照 demo，**confirmed** |
| Splash 的真实逻辑 | `SplashActivity` 里 5 个 `public final native`（adShowSuccess/getViewModel/removeFinishHandler/startData/startJump），共 20 处 `native` | 跑完 splash 的判定、跳转目标都在 **native**，Java 侧只留下广告回调壳，**confirmed（不可静态解析）** |
| 登录页的流程 | `LoginActivity.java:760` `public final native void goLogin(int loginType)`；`:448` 调 `goLogin(1)` | 登录页的编排也在 native，**confirmed** |
| Application 侧 SDK 装配 | `manager/OooO.java` 是 UMeng/个推/Tencent/北极星等的装配类（:5-14 import），但**调用它的 Application 子类不在 dump 里** | 装配时机 **unconfirmed** |

### 2.3 启动链的静态断点

启动链上共有三个断点，后面章节的结论都绕不开：

1. `SplashActivity` 20 个 native 方法（§2.2）→ 跳转/广告/埋点时机不可静态解析。
2. `application/MyApplication` 有 4 个 `type_ids` 引用但 0 个 `class_def`
   （`Lcom/…/application/MyApplication;`、`MyApplication$OooO00o`、`SWActivityLifecycleCallbacks$OooO00o` 等）。
3. `hybrid/application/FlutterApplication` 是 **abstract**，唯一的具象子类同样在缺失分片里。

---

## 3 网络栈

### 3.1 客户端组装链

```text
httpmanager/net/OooO00o.OooO0Oo()            ← 唯一 OkHttpClient 工厂
  :54  new OkHttpClient.Builder()
  :55  retryOnConnectionFailure(true)
  :57-59 connect/read/write = 30000 ms
  :60  sslSocketFactory(OooO0OO(), new OooO0OO())
  :61  OooO00o(builder.hostnameVerifier(new OooO0o()))     ← 抽象钩子，子类加拦截器
```

`httpmanager/net/OooO0o`(HostnameVerifier) `:9-11` 永远返回 `true`；
`httpmanager/net/OooO0OO`(X509TrustManager) `:9-19` 三方法全空 —— **全信任 TLS**，
这是后面任何中间人抓包都能成功的前提（也是 `docs/16` 实测同构的原因）。

拦截器装配只有一个地方：

```java
// net/OooO0o.java:20-26
if (this.OooO0O0) {                                   // 默认 true（:31-33 synthetic ctor）
    builder.addInterceptor(new OooO0O0());            // 1. @ApiTimeout
    builder.addInterceptor(new OooOOOO());            // 2. 错误码映射
    builder.addInterceptor(new OooO0OO());            // 3. 头部
    if (NativeNetworkEncipherPolicy.INSTANCE.isEncipherEnabled()) {
        builder.addInterceptor(new CommonEncryptionInterceptor()); // 4. 加密
    }
}
```

> 名字坑：这个类在 jadx 里是 `net/OooO0o.java`（小写 o），而
> `net/OooO0OO.java`（大写 O）是第 3 个拦截器（头部）。检索时务必区分大小写。

### 3.2 四个拦截器逐层说明

#### ① `net/OooO0O0` — 超时覆写

| 位置 | 行为 |
| --- | --- |
| `net/OooO0O0.java:13` | `intercept` |
| `:18` | 从 `request.tag(Invocation)` 取方法上的 `@ApiTimeout` |
| `:24` | `chain.withConnectTimeout(..).withReadTimeout(..).withWriteTimeout(..).proceed(request)` |
| `net/ApiTimeout.java:17-22` | 默认 connect/read/write 各 30000 |

#### ② `o00OoOO/OooOOOO` — 错误码映射（**唯一的错误归一化点**）

| 触发 | 结果 errorCode / errorMsg | 行号 |
| --- | --- | --- |
| HTTP 401 | 清登录态 + `OooO.OooO00o.OooO0oo().postValue(TRUE)` + `ApiException("失效异常")` | `:46-50` |
| HTTP 402 | 402 / `服务器开小差` | `:51-53` |
| HTTP 404 | 404 / `接口地址错误` | `:54-57` |
| 其它非 2xx | 原 code / `网络连接错误` | `:54-55` |
| POST 且 body 读不出 | -999 / `GSON解析错误` | `:69-71` |
| `SocketTimeoutException` | 400 / `网络请求超时` | `:76-79` |
| `ConnectException` / `UnknownHostException` | 400 / `请检查您的网络设置` | `:81-85` |
| `SocketException`（消息不含 `Socket closed`） | 500 / `连接异常` | `:86-93` |
| `IOException`（消息不含 `Canceled`） | 666 / `数据解析异常` | `:94-101` |
| `JsonSyntaxException`（消息不含 `Canceled`） | -999 / `GSON解析错误` | `:102-109` |
| `EOFException` | 400 / `请检查您的网络设置` | `:110-114` |
| 兜底 | -999 / `未知错误` | `:75`、`:115` |

注意 `:89`、`:97` 用的是字符串包含判断 `"Socket closed"` / `"Canceled"`，
所以主动取消的请求**不会**抛 `ApiException`（会继续落到外层 catch）。

#### ③ `net/OooO0OO` — 头部

两套头部，由 `@ApiCrypto(liteHeaders = true)` 或 URL 是否含
`api/v76/datacollection/verify` 决定（策略见 §3.3）。

**lite 头部**（`net/OooO0OO.java:29-95`）：`Accept`、`Content-Type`、`appVersion`、
`DeviceId`、`osVersion`、`deviceName`、`osType="0"`、`uid`、`token`、`timeStamp`、
`tokenSign`、`nonce`。
`tokenSign = MD5(sortedQuery(timeStamp/token/uid) + salt)`，salt 由
`MyApplication…getString(R.string.md5_sign_salt)` 取（`:59`）。

**全量头部**（`core/HttpUtil.java:105-126`，由 `:139` 调用）：
`osType="0"`、`DeviceId`、`osVersion`、`deviceName`、`IMEI=""`、`logicPixel`、
`physicPixel`、`androidId=""`、`blMac=""`、`wifiMac=""`、`cpuModel`、`isRoot`、
`appUpdateTime`、`appInstallTime`、`nonce`、`timeStamp`、`CustomDeviceId=""`、
`uid`、`token`、`tokenSign`。

两者的 `timeStamp` 都来自 `System.currentTimeMillis()`，`nonce` 都来自
`core/Utils.Oooo0o()` = `UUID.randomUUID().toString()`（`core/Utils.java:652-654`）。

拦截器入口还会补三个固定头（`:131-133`）：`Accept`、`Content-Type`、`appVersion`。

`tokenSign` 的具体签名函数是 `core/o00O00O.java`：

```java
:48  OooO0O0(Map, String salt)   // key 按 compareToIgnoreCase 排序，拼 k=v&… 再 + salt
:109 OooO0oO(Map)                // → OooO0oo(map, SportJniUtils.getSecretKey(5))
:113 OooO0oo(Map, String salt)   // → OooO0O0(OooOO0(map), salt) 再 MD5 大写
```

`SportJniUtils.getSecretKey(5)` 是 `libswsport.so` 的 native 导出
（`com/zjwh/sw/sport/SportJniUtils.java:15`），返回值与来源已在
[`docs/15`](15-native-salt-and-headersign.md) 确认，本文不重复。

#### ④ `net/CommonEncryptionInterceptor` — 请求/响应加解密

```text
intercept(:403)
  :407  取 policy
  :409-412 把已有 headers 展平成 HashMap → Gson JSON
  :414-416 if (policy.OooO0OO()) 加密 JSON else 仅 trim + URLDecode
  :418  addHeader("headerSign", 上面那串)
  :420  chain.proceed(...)
  :423  OooO0O0(response, policy)   ← 解响应
```

响应解密（`:243-256`）：`try decrypt` → 失败退回原文；解密结果长度为 0 也退回原文。
解密本体 `:258-262` 调 `SecretUtils.getSecretManager().decryptStringFromServer(trim)`。

请求体加密（`:264-317`）：
- `application/json` → `OooO0o(body, policy)`，`:319-323` 调 `encryptStringToServer`；
- `FormBody` → **丢了原 body**，只加密了读出来的字符串追加到日志，返回空 `FormBody`
  （`:287-297`，**:289 `new FormBody.Builder(...).build()` 没有 put 任何参数**）；
- 其它 media type → 原 body 不动（`:298-306`）；
- 非 POST 直接返回原 builder（`:308-310`）。

> **FormBody 这个 bug 值得单独记一笔**：`net/CommonServer` 里所有
> `@POST @FormUrlEncoded` 的方法如果走了加密拦截器，body 会被清空。
> 由于 `NativeNetworkEncipherPolicy.isEncipherEnabled()` 恒为 `true`（§3.3），
> 这条路径是**热点**。是否真被触发取决于服务端接口是否还有 FormBody 声明：
> `grep -rn 'FormUrlEncoded' …/net/` → 0 处（业务接口全 JSON），
> 所以现状下**不会触发**，但保留作隐患。

Whitebox 链路（`secruity/`）：

```text
SecretUtils.getSecretManager()                       secruity/SecretUtils.java:10-23
  ← meta-data "SECRET_TYPE"（manifest:329 = "netease"）
SecretInfoFactory.createSecretManager(str)           secruity/SecretInfoFactory.java:8-18
  "ajm" → AJMManager，否则 NeteaseManager
NeteaseManager.encryptStringToServer/decrypt…        secruity/NeteaseManager.java:11-23
  → com.netease.NetSecKit.interfacejni.SecruityInfo
```

`SecretInfoFactory` 的 `hashCode` 分支（`:10-13`）里 `str.equals(SECRET_TYPE_NETEASE)`
的**返回值被丢弃**，所以不论 SECRET_TYPE 是什么，非 `"ajm"` 一律 netease —— 这是
第二个「写了但不起作用」的判定（与 §3.3 的 NORMAL_URL 同类）。

### 3.3 `ApiCryptoPolicy` 决策表（含一个死逻辑）

注解定义（`net/ApiCrypto.java:17-25`）：`decryptResponse/encryptBody/encryptHeaderSign`
默认 `true`，`liteHeaders` 默认 `false`。

决策入口（`net/OooO00o.java:30-43`）：

```java
:33-34  Invocation = request.tag(Invocation.class); apiCrypto = method.getAnnotation(ApiCrypto.class)
:35-37  有注解 → 直接按注解四个值构造 policy
:38-42  没注解 → 走 OooO0O0(url) 兜底，并打日志
              "明文请求未声明 @ApiCrypto，仍靠 NORMAL_URL 兜底: " + url
```

兜底函数 `OooO0O0(String url)`（`:45-61`）：

```java
:48-49  normal_url = CommonServerManager.INSTANCE.getNORMAL_URL();
:50-55  for (String s : normal_url) if (url.contains(s)) z = true;   // 注意：循环后没有 break/return
:56     z = false;                                                  // 无条件覆盖
:60     return new OooO00o(!z, !z, true, url.contains("api/v76/datacollection/verify"));
```

`z` 的最终值**恒为 false**，因此兜底策略恒为
`encryptBody=true, decryptResponse=true, encryptHeaderSign=true,
liteHeaders = (url 含 api/v76/datacollection/verify)`。

smali 复核（`/tmp/bs/…/net/OooO00o$OooO00o.smali`）：

```text
xor-int/lit8 v6, v0, 0x1     # !z → encryptBody
xor-int/2addr  v0, v3        # !z → decryptResponse
invoke-direct {v5, v6, v0, v3, p1}   # (encryptBody, decryptResponse, true, liteHeaders)
```

即 **NORMAL_URL 列表在运行时不产生任何效果**，只有 16 个显式带
`@ApiCrypto(decryptResponse=false, encryptBody=false)` 的接口是明文。

决策表（实际生效）：

| 接口类别 | encryptBody | decryptResponse | headerSign 加密 | liteHeaders | 证据 |
| --- | --- | --- | --- | --- | --- |
| 带 `@ApiCrypto(decryptResponse=false, encryptBody=false)` | false | false | **true** | false | 16 处，见下 |
| URL 含 `api/v76/datacollection/verify` 且无注解 | true | true | true | **true** | `:60` |
| 其余所有接口 | true | true | true | false | `:60` |
| 类里的两个预置常量 `OooO0o` / `OooO0oO` | 四个字段全 false | — | — | 未被网络栈使用（无引用点） | `net/OooO00o.java:21-22` |

16 处明文接口（`grep -rn '@ApiCrypto' … --include=*.java | wc -l` → 17，
其中 `net/OooO00o.java:40` 是日志字符串、`net/ApiCrypto.java` 是注解定义本身，实际注解 16 条）：

| 文件 | 行 | 方法数 |
| --- | --- | --- |
| `net/CommonServer.java` | 414、589 | 2 |
| `net/DiscoveryServer.java` | 197、326、351、378、383、388 | 6 |
| `net/PartnerServer.java` | 21 | 1 |
| `net/SystemServer.java` | 24、29、34、43、52、57、62 | 7 |

NORMAL_URL 19 条（`net/CommonServerManager.java:32-52`，**仅作 SDK 配置用**）：
`api/v76/datacollection/verify`、`api/v70260/datacollection/ad/pv`、`api/v76/startup/pv`、
`api/v76/datacollection/err_log`、`api/v76/datacollection/share`、`api/v76/datacollection/pv`、
`https://aip.baidubce.com/oauth/2.0/token`、`https://aip.baidubce.com/rest/2.0/face/v3/detect`、
`api/v620/datacollection/geetest/deviceVerify`、`api/yqb/v650/encryptData`、
`api/baodai/v650/encryptData`、`policyBase/baseAPI/sportResource`、
`policyBase/baseAPI/sportMyPagePolicy`、`ec-scene/api/getPidAndTid`、
`api/lujijin/v61200/encryptData`、`api/bingbird/v1/unionlogin`、
`api/v70100/run/facecheck/save`、`api/v70240/run/pv`、`api/v70380/run/alipay/auth`。

**但它们被消费的地方在 Flutter 侧**：`NativeNetworkPlainBodyPaths.java:67` 把
`NORMAL_URL` 原样塞进 bootstrap 的 `flags.plainBodyUrlContainsFragments`（§3.5），
所以列表对 **Flutter 发出的请求**仍然有效；对原生 Retrofit 请求无效。

服务器基址（四处，全部在 `CommonServerManager`）：

| 服务 | baseUrl | 行号 |
| --- | --- | --- |
| `CommonServer` | `https://run.gxapp.iydsj.com` | `:63` |
| `DiscoveryServer` | `https://discovery.gxapp.iydsj.com` | `:75` |
| `PartnerServer` | `https://partner.iydsj.com` | `:92` |
| `SystemServer` | `https://partner.iydsj.com` | `:104` |

Retrofit 统一出口：`httpmanager/net/OooO00o.OooO0O0(serverClass, baseUrl)`（`:29-33`），
`GsonConverterFactory` 是唯一 converter。

### 3.4 请求/响应全链路（原生 Retrofit 侧）

```text
ApiManager.xxx() → RequestManager.OooO0o0(…)（httpmanager/net/RequestManager.java）
   ↓ suspend / Flow
OooO0O0  超时   → OooOOOO 错误映射 → OooO0OO 头部 → CommonEncryptionInterceptor
   ↓ OkHttp
Server
   ↑
CommonEncryptionInterceptor(:423) → 解密 fallback → OooO0OO 里 policy 决定是否 lite
   ↑
OooOOOO 把非 2xx / 异常转 ApiException → HttpResult.Error → ViewModel
```

`RequestManager` 是唯一 issuing 点：

```text
$ grep -rn 'RequestManager.OooO0o0' …/net/ --include=*.java | wc -l
209
```

209 处调用对应 `net/` 里 200 多个 `CommonApiManager$xxx$1` / `DiscoveryApiManager$xxx$1`
协程体（每个接口一个）。`net/` 的 282 个类里约 250 个是这种 `$1` 内部类。

### 3.5 Flutter 侧的网络通道（与原生并行的一套）

Flutter 不用 Retrofit，而是通过 MethodChannel `native_network_channel` 向原生借三样东西：
bootstrap 配置、请求头、加解密。

| 能力 | 协议常量 | 原生实现 |
| --- | --- | --- |
| 通道名 | `HybridNetworkMethods.CHANNEL_NAME = "native_network_channel"`（`:11`） | `NativeNetworkChannel.java:144` 注册 |
| 下发配置 | `get_bootstrap_config`（`:14`） | `NativeNetworkBootstrap.buildConfig()`（`:29-55`） |
| 请求头 | `network_outbound` + `op=common_param_headers`（`:32`、`:35`） | `NativeNetworkSecurityHelper.commonParamHeadersForResolvedUrl`（`:45-48`） |
| 安全预处理 | `network_outbound` + `op=prepared_security`（`:44`） | `prepareRequestSecurity`（`:109` 起） |
| 宿主动作 | `network_outbound` + `op=host_action`（`:41`） | `clear_local_login_state` / `notify_http_unauthorized`（`:23`、`:26`） |
| 响应解密 | `network_inbound` + `op=decrypt_response`（`:17`、`:29`） | `NativeNetworkSecurityHelper.decryptResponse`（`:97-101`） |
| demo 用 | `demo_native_publish_dynamic`（`:38`） | — |

bootstrap 配置内容（`NativeNetworkBootstrap.java:29-55`）：
`environment`（`pre.run.` → `"187"`、`test.gxapp.` → `"185"`、否则 `"online"`，`:33-37`）、
`serverTimeMillis`、`domains{run, discovery, dataCollection, activity→http://api.physictool.iydsj.com, partner}`、
`auth{uid, token, loggedIn}`、`device{rawDeviceId, deviceId, deviceName, osVersion}`、
`flags{encipherEnabled=true, httpLog=false, plainBodyRelativePaths, plainBodyUrlContainsFragments}`。

`NativeNetworkPlainBodyPaths.java:57-58` 的两条精确白名单：
`"/api/v4/upload/image/2"`、`"/api/v70300/dynamic/exposure"`。

`NativeNetworkEncipherPolicy.isEncipherEnabled()` **常量返回 true**
（`hybrid/channel_runtime/net/NativeNetworkEncipherPolicy.java`，无字段无分支），
所以原生侧第 4 个拦截器与 Flutter 侧 `encipherEnabled` 都是「永远开」。

---

## 4 安全 / 风控

### 4.1 DeviceId 与设备指纹

推导链（DeviceId 只有一条路径；头部有两处消费者，见 §3.2 ③）：

```text
缓存层  core/CacheDataUtils.OooO0o()      :114-140  → ArrayMap（进程内单例）
          osVersion(:120) deviceName(:121) logicPixel(:122) physicPixel(:123)
          blMac(:124) wifiMac(:125) cpuModel(:126) isRoot(:127)
          appUpdateTime(:128) appInstallTime(:129) IMSI=""(:130)
          versionName(:131) deviceOAID→OooO0o0()(:132)

DeviceId  core/CacheDataUtils.OooO0o0()   :142-153
          → DataStoreUtils 取 "deviceOAID" → AppExtendKt.Oooo(str)
MD5       core/AppExtendKt.Oooo(String)   :440-452
          MD5(str.getBytes()) → String.format("%02X") 逐字节 → 大写十六进制

OAID 来源  core/OAidHelper.java
          :46   DEVICE_KEY_DEVICE_ID = "deviceOAID"
          :170-208 init()：DataStore 有值就用作 customDeviceId；否则
                 ObsClient 下载证书 → getDeviceIds()；仍为空则
                 Utils.OoooOo0(cxt, System.currentTimeMillis()+"")(:201, "md5Old")
          :210-244 onSupport(IdSupplier)：getOAID/getVAID/getAAID 全打日志(:217-223)，
                 DataStore 为空时优先写 OAID，OAID 为空写 customDeviceId(:228-242)
```

结论：**`DeviceId` = 大写 MD5(OAID，取不到则 MD5(时间戳) 的兜底串)**，
服务端看到的是一个 32 位大写 hex，与真机 IMEI/AndroidId 无关（这两项硬编码为空串，
`core/HttpUtil.java:110/113`）。埋点同源（`manager/ObsClient$downloadOAid$1/2` 负责拉证书）。

补充：`CoreComponentFactory` 是 manifest:165 的 `appComponentFactory`，
`analysis/dump/classes.dex` 里有 `com/netease/nis/wrapper/g`（`extends AppComponentFactory`），
即壳包了一层 AppComponentFactory（这是 androidx 的 `CoreComponentFactory` 与壳的组合，
壳侧 `g` 的具体行为 **unconfirmed**）。

### 4.2 isRoot

六项或运算（`core/o00oO0o.java`）：

| # | 方法 | 行 | 判据 |
| --- | --- | --- | --- |
| 1 | `OooO0Oo()` | `:70-73` | `Build.TAGS.contains("test-keys")` |
| 2 | `OooO0oO()` | `:93-95` | `/system/app/Superuser.apk` 存在 |
| 3 | `OooO0o0()` | `:79-91` | `/system/bin`、`/system/xbin`、`/system/sbin`、`/sbin`、`/vendor/bin` 下 `su` |
| 4 | `OooO0o()` | `:75-77` | `"/system/xbin/which su"` 有输出 |
| 5 | `OooO0OO()` | `:61-68` | `busybox` + `df` 可用 |
| 6 | `OooO0O0()` | `:52-58` | `"test_ok".equals(OooOoO0())`（`:58`） |
| 合并 | `OooOo()` | `:206-208` | `(1||2||3||4||5||6) ? 1 : 0` |

结果写进 `core/CacheDataUtils.java:127` 的 `"isRoot"`，随每个请求头发出（§3.2 ③）。
**反制成本很低**：把 `OooOo()` 固定返回 0，或 hook `File.exists` / `Runtime.exec`。

### 4.3 GeeTest 三条触发路径

#### 路径 A：登录前判断

```text
CommonServer.getCodeDialog(@Body, continuation)
  @ApiTimeout(10000/10000/10000) @POST("api/v65/security/checkGeeUse")     net/CommonServer.java:285-288
  body = {username, uuid, unid:"", type:2}                               net/CommonApiManager$getCodeDialog$1.java:50-56
LoginViewModel.requestGt4(loginType, geeTestHelper)                      mvi/login/LoginViewModel.java:578-583
  :579-582  uuid = Utils.Oooo0o(); CommonApiManager.Oooo00O(uuid, mUserName, "", 2)
  返回 true  → 复用同一个 uuid 直接 requestLogin（docs/14 §5.2）
  返回 false → GeeTest v4：(core/geetst/GeeTestHelper.java)
```

Java 侧能看到的调用面有两处：`LoginViewModel.requestGt4`（`:578-583`，显式）与
`CommonApiManager$getCodeDialog$1`（`:50-56`，真正的 HTTP）。但 `LoginActivity` 把
登录编排交给了 native（`goLogin(int)` 是 native，`:760`），所以**运行期到底先走
`requestGt4` 还是先走 native 分支，静态不可判**（`unconfirmed`）。
另注意 `BaseDueRunPImpl` 里的 `getCodeDialog()` 只是 `uploadScore()` 的别名
（`mvi/sport/BaseDueRunPImpl.java:516-518`），与登录用的同名方法**没有关系**。
契约与实测状态见 [`docs/14`](14-login-contract.md) §5.2 / §5.3，本文不重复。

#### 路径 B：跑单上传前的设备校验

```text
BaseDueRunPImpl.saveSportRecord()                    mvi/sport/BaseDueRunPImpl.java:1646-1664
  :1650 网络不通 → showUploadFailed(true)
  :1655 core.sport.OooOo.OooO().Oooo00O()            ← "有未上传记录" 判定
            core/sport/OooOo.java:476-478（OooOOo()==null || isUpload() → false，否则 true）
  :1656 true  → getCodeDialog() → uploadScore()
  :1658 false → uploadFailed()
同一文件 BaseRunPImpl.java:2051 有同构分支
```

`gtCheckFailed` 是 `BaseDueRunPImpl` 的抽象方法（Metadata 的 `gtCheckFailed` 条目），
具体实现同样在 native / 缺失分片里，**unconfirmed**。
`deviceVerify` 端点（partner 域）只在 `CommonApiManager$getKeepReceipt$1.java:64` 出现一次，
是「收据」校验里拼进去的，语义 **unconfirmed**：

```java
commonServer.getKeepKnowVerify("https://partner.iydsj.com/api/v620/datacollection/geetest/deviceVerify", …)
```

#### 路径 C：GeeGuard 态势上报（反作弊埋点）

```text
core/DeepKnowUtils.java
  :20  OooO00o(int scene, int uid, long rrid)   → 组 {"attr":"{uid,rrid}","scene":scene}
  :34  OooO0O0(int scene, int uid, String uuid) → 组 {"attr":"{uid,uuid}","scene":scene}
  :46  OooO0OO(Function2)  → 协程里走 DeepKnowUtils$emitSenseData$2 → GeeGuard.submitReceipt
  :56  OooO0Oo(JSONObject)
DeepKnowUtils$emitSenseData$1.java:50
  GeeGuard.submitReceipt(ctx, json, new GeeGuard.CallbackHandler(){ onCompletion(Integer, GeeGuardReceipt) })
```

调用点（`grep -rn 'DeepKnowUtils' … --include=*.java` → 6 个文件）：
`mvi/sport/RunEndPImpl.java:65`、`RunFreePImpl.java:298`、`RunSequencePImpl.java:163`（scene=6/7 上报跑单结束）、
`BaseDueRunPImpl.java:522`、`BaseRunPImpl.java:803`（拿 receipt 后继续上传流程）。

`GeeGuard` 的实现类 `com/geetest/core/GeeGuard` **不在 dump 里**（§7.2），
所以提交内容与回调时序 **unconfirmed**。同族的 `com.geetest.deepknow.DPAPI`
在 `core/OooO0O0.java:57` 被调用一次（`DPAPI.getInstance(ctx).closeSQL()`，在进程收尾路径里），
这是 GeeTest 的**另一套**（DeepKnow）SDK，与 `com.geetest.captcha`（验证码）
是不同制品；两者在 `business.dex` 与 `netease-sdk.dex` 里都是「只有引用、没有实现」。

### 4.4 Netease SDK 初始化时机与风险

| 项 | 证据 | 状态 |
| --- | --- | --- |
| 选择器 | `manifest:329` `SECRET_TYPE = "netease"` | confirmed |
| 工厂 | `secruity/SecretInfoFactory.java:8-18`（`"ajm"` → AJMManager，其余 → NeteaseManager） | confirmed |
| 实例化时机 | `SecretUtils.getSecretManager()` 懒加载，第一次加解密时才 `createSecretManager` 并 `init(context)`（`NeteaseManager.java:21-23`） | likely（`init` 的调用方在缺失分片或 native） |
| 真正初始化 | `new SecruityInfo(context)` → `libnetseckit-4.2.4.so` / `libnesec.so` | confirmed（lib 存在，1,516,424 B / 1,846,096 B） |
| 加密算法 | whitebox，无 Java 侧密钥 | confirmed（`secruity/NeteaseManager` 全部委托 JNI） |
| 能否静态绕过 | 不能：加解密都在 `.so` 里 | confirmed |

---

## 5 登录与会话（细节见 docs/14，本节只列状态机与落盘位置）

### 5.1 常量与状态机

```java
// mvi/login/LoginViewModel.java:51-58
LOGINT_TYPE_AUTO   = 0     LOGINT_TYPE_MANUAL = 1
LOGIN_ERROR_DEVICE_BIND   = 18001
LOGIN_ERROR_DEVICE_APPLY  = 18002
LOGIN_ERROR_DEVICE_SWITCH = 18003
LOGIN_ERROR_DEVICE_OUT    = 18010
LOGIN_ERROR_DEVICE_APPLIED= 18011
LOGIN_ERROR_DEVICE_UUID_TIMEOUT = 10504
```

`getLoginCallback` 的 `invokeSuspend`（`:164-248`）是全部登录结果的分发点：

| 输入 | 行为 | 行 |
| --- | --- | --- |
| `HttpResult.Success` 且 `UserInfo != null` | `loginSuccess(userInfo)` | `:171-175` |
| `Success` 但 `UserInfo == null` 且非 apply | 上报 UMeng + `loginFailed(R.string.msg_login_error, false)` | `:176-185` |
| `Error` 18001 | `showLoginError(error, "绑定设备", R.string.sure)` | `:192-197` |
| `Error` 18002 | `showLoginError(error, "申请切换", R.string.apply)` | `:198-203` |
| `Error` 18003 且账号是学号 | `showLoginError("切换设备", "当前账号为学号，请用手机号码登录")` | `:204-211` |
| `Error` 18003 否则 | `showLoginError(error, "切换设备", R.string.sure)` | `:212-217` |
| `Error` 18010 / 18011 | `showLoginError("申请切换设备", exception.message)` | `:231-236` |
| `Error` 其它 | `dismissLoadingDialog()` + `loginFailed(msg, code == 10504)` | `:220-229` |
| `Loading(false)` | dismiss + `loginFailed(null, false)` | `:237-246` |

`loginType = 0` 是自动登录（`:51`），`1` 是手动登录（`:52`）；两者的**请求体差异**
已在 [`docs/14`](14-login-contract.md) §0 说明，此处不重复。
`requestLogin(loginType, uuid)`（`:585-588`）与 `requestDeviceOperate(error, code)`
（`:561-576`，18002 会置 `isApply=true`）是两类后续动作。

`authorizeLogin(loginType, code, token, ctx)`（`:526-545`）是第三方登录入口，
body 直接 `new JSONObject().put("loginType", …).put("code", …)`（`:535-540`），
`loginType` 在这里是**第三方类型**（`THIRD_TYPE_QQ = 1`、`THIRD_TYPE_WX = 2`，`:59-60`），
不是登录方式 —— 两个同名参数语义不同，容易被误读。

### 5.2 token 落盘与刷新

```text
写入  mvi/login/LoginViewModel.java:492-494
        o0000OO0.OooO0o0("http_token", user.getToken())
        o0000OO0.OooO0o0("http_uid",  user.getUid())
        o00O0O0O.OooO00o().OooOO0(user)        ← 内存态（UserInfo 单例）
落盘  core/o0000OO0.java:9-24
        SharedPreferences("share_date", MODE_PRIVATE).edit().putString/putInt(…).apply()
回填  net/OooO0OO.java:32-47
        token = SP["http_token"]；uid = SP["http_uid"]
        任一为空 → 从 o00O0O0O.OooO00o().OooO0Oo()（UserInfo）补，并写回 SP
刷新  401 时 core/o00O0O0O.java:100-114 与 net/OooO0OO.java:38-47 同样会回填/写回；
        没有 refresh_token 机制，401 = 清态重登（§3.2 ② :46-50）
```

其它写入点同构（`grep -rn 'http_token' … --include=*.java | wc -l` → 19 行，分布在
`LoginViewModel`、`BindPhoneViewModel`、`RegisterViewModel`、`TouristAccountViewModel`、
`BindAccountActivity`、`CardActivity`、`CreditVerifyController`、`RunFreeFragment`、
`RunCreditFragment` 等）。**登录成功后的收尾**也在 `loginSuccess` 里：
`o00O0O0O.OooO00o().OooO(0)`（重置 UserInfo 序号）、清 `sp_key_run_campus` /
`sp_key_run_unid`、`core/OooO0O0.OooO00o.OooOO0(LoginActivity.class)`（把登录页从
Activity 栈移除，`core/OooO0O0.java:171-187` 的 `OooOO0` 实现）、`getAdItemOpen(registed)`
—— 全在 `:518-523`。**注销/退出的清态代码不在这份 dump 里**（`unconfirmed`）。

**结论**：会话态是「SP 主存 + UserInfo 内存副本 + 无刷新」的简单结构；只要拿到
`share_date.xml` 就能复刻登录态（这也是 `docs/16` 里 debug 包 bridged 会话能工作的原因）。

---

## 6 第三方 SDK 清单

### 6.1 分布（按 dex）

`analysis/dump/netease-sdk.dex` 共 9,529 个 class_def，其中 `com/` 下 9,270 个：

```text
$ python3 -I (dexlib 统计 netease-sdk.dex 的 com/* 二级包)
  3233  com/huawei
  1261  com/jd            ← 京东广告（JAD）
  1014  com/tencent       ← 含 Bugly 173、QQ 互联
   917  com/miui         ← 含 systemAdSolution（MIUI 广告/ID）
   597  com/igexin       ← 个推
   510  com/obs           ← 华为 OBS（对象存储）
   496  com/kwad          ← 快手广告
   204  com/luck          ← PictureSelector
   199  com/mob           ← 秒验/社会化分享
   165  com/qq            ← 广点通 GDT（com/qq/e）
   100  com/sina
    97  com/meizu
    92  com/tianmu        ← 天目广告
    73  com/nineoldandroids
    56  com/scwang
    55  com/shuyu
    40  com/netease
    30  com/zjwh          ← 业务侧仅有 30 个类混进来
    27  com/sw
```

业务 dex 里的 `com/zjwh/*` 另有 80 个（自有 SDK：`com/zjwh/sw/map`、`com/zjwh/sw/sport`）。

### 6.2 按能力归类 + 初始化点

| 能力 | SDK | 存在证据 | 初始化点 / 入口 |
| --- | --- | --- | --- |
| 统计/埋点 | UMeng（`UMConfigure` + `MobclickAgent`） | `manager/OooO.java:10-11` import；`manager/OooO.java:114` `UMConfigure.init(ctx, R.string.umeng_key, "umeng", 1, "6cdf9ade0febd9f828472453f5e5060a")` | `manager/OooO`（具体调用方在缺失分片，**unconfirmed**）；`manifest:332` UMENG_APPKEY |
| 推送 | 个推 `com.igexin` + `com.getui.gs` | `manager/OooO.java:5-8`；`p017o00o0Oo/o000oOoO.java:72` `PushManager.getInstance().initialize(application)` | `o000oOoO.OooO0o0(Application, pushControl)`（`:67-75`）及 `OooO0oO(Context)` 的 preInit |
| 推送 | 华为 HMS Push | `manifest:671` `PushProvider`；`manifest:855` `aaid.InitProvider` | provider 自启 + AGConnect（`manifest:879`） |
| 推送 | 小米/OPPO/vivo/魅族/荣耀 | `manifest:600` `LogUploadFileProvider`、`manifest:333-334` vivo key/appid | provider + meta-data |
| 地图 | 高德 `AMapSDK_NAVI` | `libAMapSDK_NAVI_v10_0_700.so`（39,019,720 B）；`manifest:382` `com.amap.api.v2.apikey`；`manifest:352` `APSService` | `manifest:352-364` 的 service；`core/AmapStaticMapUtils` |
| 广告 | 广点通 GDT（`com.qq.e`） | `com/qq` 165 类、`gdt` 13 类；`manifest:346` `GDTFileProvider` | 由 `advertise/*AdProvider` 拉起，但 provider 层不在 dump（**unconfirmed**） |
| 广告 | 字节穿山甲 Pangle（`com.byazt` / `com.bytedance`） | `manifest:349` `TTFileProvider`、`manifest:725-767` `com.byazt.*` 三个 provider | 同上 |
| 广告 | 快手 kwad | `com/kwad` 496 类；`manifest:830` `AdSdkFileProvider` | 同上 |
| 广告 | 京东 JAD | `com/jd` 1,261 类；`manifest:845` `JADMultiProvider` | 同上 |
| 广告 | 天目 | `com/tianmu` 92 类；`manifest:551` `AdFileProvider` | 同上 |
| 广告 | AdGain / 观典 / 星云（xyz）/ fly | `manifest:346/370/555/682` 的 provider；`advertise/adgain|guandian|tianmu|xyz/*AdProvider` | 同上 |
| 账号 | 微信/QQ/微博 | `com/sina` 100、`com/qq` 165；`manifest:533` 微博 `FileProvider`；`wxapi/` 2 类 | `manager/OooO.java:12-13` `PlatformConfig` / `UMShareAPI` |
| 崩溃 | Bugly | `com/tencent/bugly` 173 类 | 未见 Java 初始化（**unconfirmed**） |
| 人脸 | 百度人脸（`aip.baidubce.com`） | `net/CommonServerManager.java:39-40` 两个 baidubce URL；`baiduFace/enetiy/*` 类型 | 走明文白名单，**confirmed 调用面** |
| 对象存储 | 华为 OBS | `com/obs` 510 类；`manager/ObsClient`（含 `downloadOAid`） | `manager/ObsClient` |
| 验证码 | GeeTest（`com/geetest`） | `libgtcore.so`、`libgtc4core.so`；`core/geetst/*` | §4.3 |
| 设备 ID | MSA OAID（`com/bun/miitmdid`） | `core/OAidHelper.java:34` Metadata（`com.bun.miitmdid.interfaces.IIdentifierListener`）；`libmsaoaidsec.so` | `OAidHelper.init`（`:170`） |
| 加固/白盒 | 易盾 NIS + 网易 NetSecKit | `libnesec.so`、`libnetseckit-4.2.4.so` | §4.4 |
| 状态恢复 | AndroidAOP、xutils、Fly | `com/flyjingfish.android_aop_core`（`manifest:491`）、`com/fly`（`manifest:555`）、`org/xutils`（`mvi/sport/BaseDueRunPImpl` Metadata 里 `Lorg/xutils/DbManager;`） | provider 自启 |
| 加密存储 | SQLCipher | `libsqlcipher.so`（3,625,392 B） | `statistics/DailyActiveDatabase_Impl` 等 Room DB |
| 媒体 | ijk/ffmpeg/rxffmpeg、tensorflow-lite | `libijkffmpeg.so`、`librxffmpeg-core.so`、`libtensorflowlite_jni.so` | 视频/跑步姿态 |

### 6.3 静态可禁用性判断

| 目标 | 可行性 | 依据 |
| --- | --- | --- |
| 广告 provider（Pangle/GDT/kwad/JAD/天目/AdGain） | **不可**仅靠删 `advertise/` 包 | 实现不在 dump（§1.2）；但 6 个 SDK 的 **provider 可用 manifest 摘除**，是「先止血」的低风险点（provider 声明在 `manifest:346-930`） |
| 广告展示调用 | **unconfirmed** | 调用方 `AdManager` 无方法体；`SplashActivity` 的广告回调是 native（§2.2） |
| 埋点（add/pv） | **可** 在拦截器层短路 | `api/v70260/datacollection/ad/pv`、`api/v76/datacollection/pv`、`startup/pv` 等 5 条都走普通请求，可 hook `RequestManager` |
| UMeng 统计 | **可**（一行） | `manager/OooO.java:114` 若注释掉 init，`MobclickAgent` 仍可调用但不上报；需确认调用方（缺失分片） |
| 个推推送 | **可** 关 `o000oOoO` 的 initialize | `p017o00o0Oo/o000oOoO.java:72` 是明确入口 |
| GeeTest | **不可** 静态绕过 | 三路径之一在 native（§4.3 路径 A/B），且服务端会校验 |
| Root 检测 | **可** | `core/o00oO0o.OooOo()` 单点（`:206`） |
| 字节码加密（SecureInfo） | **不可** | whitebox 在 `.so`（§4.4） |

---

## 7 混淆 / 加固残留与分析盲区

### 7.1 易盾 shell

| 项 | 证据 |
| --- | --- |
| 壳类 | `analysis/dump/classes.dex` 仅 30 个 class_def：`com/netease/nis/wrapper/{MyApplication, Entry, MyJni, NEDialog, Utils, g, plugin/InstrumentationProxy}` + `a/…` |
| 壳体积 | `analysis/apktool/` 里 `apk/base.apk` 的 `classes.dex` = 71,061,232 B，`class_defs = 30` |
| 字符串加密 | `a/auu/a.c(String)`（`a/auu/a.smali:2325` 附近）Base64 → XOR；密钥数组在 `:2405-2412`（`:array_0` = `4e 65 74 45 61 73 65`，注意第 4 字节是 `0x45` 不是 `0x65`） |
| 实测密钥 | 用 `b'NetEase'`（`0x4e,0x65,0x74,0x65,0x61,0x73,0x65`）解 `ORcVFREWFw==` 得精确 `wrapper`；换成文件里的数组会得到 `wraPper` 这类大小写噪声 —— **壳解码器里存在大小写混用，具体机制 unconfirmed** |
| 解出的关键常量 | `extRact_swItch_0`、`proVider_sWitch_1`、`sheLl_limiT_0`、`libNesec`、`libDexfix.So`、`nesEc-x86`、`[atTachBasEContexT] begiN, versiOn:`、`[ruN] MyApPlicatiOn.newAPp is nUll,runapp is ` |
| `strAppName` | `MyApplication.smali:54-59` 解得 `com.netease.nis.wrapper.MyApplication`（**用 `NetEase` 以外的密钥会干净地得到同一路径**，见上一条的机制说明） |

解码命令（可复现）：

```bash
python3 -I - <<'EOF'
import base64
key=b'NetEase'
def dec(s): return bytes(c^key[i%7] for i,c in enumerate(base64.b64decode(s)))
for s in ['LQoZSw8WESsEBwBPHQw9SwMXAAMVKxdaKBgyFT4JHQYABwwhCw==','ORcVFREWFw==']:
    print(s,'->',dec(s))
EOF
```

> 对 [`docs/01-packing-and-shell.md`](01-packing-and-shell.md) 的一处修订：该文说密钥是
> `Netease`（小写 t）。按上表实测，能完整解出 `wrapper` 的密钥是 `NetEase`；
> smali 里的数组是 `NetEase` 的变体（第 4 字节 `0x45`），产出带大小写噪声的串。
> 两种说法都能「解出可读串」，但干净解码要用 `NetEase`。

### 7.2 那份 dump 到底缺了什么（**最重要的盲区**）

business.dex 自身完好：`file_size`、`adler32`（`0x8a3aed87`）均对得上，
8,838 个 `class_def`、47,111 个方法（含 2,391 个 native = 5.1%），
`baksmali` 复核 0 处成员不一致。缺的是**另一份 dex**：

| 观察 | 数值 | 命令 |
| --- | --- | --- |
| `com/zjwh/*` 类型总数 / 其中未定义 | 5,953 / **665** | `type_ids` 减去 `class_defs` |
| 全 dex 未定义类型 | **2,617** | 同上 |
| 有未定义父类的类 | **1,223** | 逐 `class_def` 比 `super` |
| `entity/` | 引用 312，实现 0 | §1.1 |
| `databinding/` | 引用 188，实现 0 | §1.1 |
| `adapter/` | 引用 95，实现 0 | §1.1 |
| `advertise/` | 引用 17（16 类 + 1 数组类型），实现 0 | §1.1 |
| `com/geetest/*`（21 个类型：`captcha` 验证码 / `core` GeeGuard / `deepknow` DPAPI） | 引用 21，实现 **0**；`netease-sdk.dex` 里也是 0 | §4.3 |
| `application/MyApplication` | 引用 4，实现 0 | §2.3 |

**已经排除的解释**：

- 不是 dex 损坏（adler32 / file_size / baksmali 三项全过）。
- 不是 jadx 丢类：`analysis/dump/emu-dex/`（70 个运行时 vdex 抽出的 dex）里
  没有额外的业务 dex，也没有 `advertise` 相关的 vdex。
- 不是抽错了包：`analysis/dump/classes.dex`（71 MB）确认是壳 dex（30 类）。

**结论**：业务代码被拆成至少两份 dex，dump 只拿到了「网络 + 页面 + 设备」这一份；
`entity/databinding/adapter/advertise/application/common` 与部分 native 桥在另一份里。
这条结论直接决定了 §4.3、§6.3 里所有「实现不可见」的标注。

修复路径（不在本轮范围）：在 `attachBaseContext` 之后、`onCreate` 之前对
`/proc/<pid>/map_files` + `dalvik-cache/vdex` 全量 dump，或用
`frida-dexdump --deep` 在 `Application.attach` 后立刻抓；判据是
`grep -c 'advertise' <dump>/` 非 0。

### 7.3 其它加固残留

| 项 | 证据 | 判读 |
| --- | --- | --- |
| 爱加密桩 | `ijiami_1011/NCall.java:1-40`（`System.loadLibrary("ijiami_1011")` + 11 个 native）、`ijiami_1011/s/s/s.java`（XOR 尾缀 `adfb1e`）；引用它的文件仅 **2** 个 | **死代码**：`libijiami_1011.so`（156,960 B）在包里，但业务侧只调 `NCall` 的加载，没有实际加密调用 |
| Native 方法分布 | 2,391 个 native 方法分布在 **317** 个类 | 前 15：`mvi/run/RunHistoryDetailActivity` 158、`mvi/competition/CompetitionWebViewActivity` 79、`mvi/WebViewActivity` 69、`mvi/indoor/ExerciseRunActivity` 50、`mvi/run/RunHistoryActivity` 45、`mvi/sport/FaceContractActivity` 43、`io/flutter/embedding/engine/FlutterJNI` 42、`mvi/home/plan/RunPlanDetailActivity` 39、`mvi/run/OutdoorRunActivity` 37、`mvi/me/AttendanceActivity` 35、`mvi/me/VipPayActivity` 34、`mvi/run/CreditRunActivity` 32、`mvi/indoor/ExerciseRecordActivity` 31、`mvi/login/LoginActivity` 31、`mvi/home/HomeActivity` 28 |
| 命名混淆面 | `mvi/` 下 26 个子目录，但根目录散落 `o000000`、`o00000O0`、`o0000O00` 等 R8 类 | `net/`、`core/`、`hybrid/` 三个包基本保名（`CommonServer`、`HttpUtil`、`NativeNetworkBootstrap` 都是原名），混淆主要发生在 `mvi` 与 `net` 内部的局部类 |
| 字符串可读性 | 业务串（`"绑定设备"`、`"当前账号为学号，请用手机号码登录"`、`ApiCryptoPolicy` 日志）全部明文 | **没有做字符串加密**，业务 dex 里只有壳做了 XOR |

### 7.4 jadx 覆盖率（量化盲区上限）

```text
$ python3 -I  （逐 class_def 与 sources/**/*.java 做精确路径比对）
class_defs 8838  exact-path matches 3240  (36.7%)  missing 5598
java files 3878
```

- 5,598 个「缺」里 **4,639 个是 `$` 内部类**（jadx 把它并进外层，路径不同但内容在）。
- 530 个是 `OooO0…` 命名的类，jadx 大量是 `DONT_GENERATE`（空方法体或纯 lambda 壳）。
- 剩 **590** 个是 `hybrid/channels/Oooo000`、`hybrid/channels/o00Oo0` 这类 R8 命名的类，
  与 §7.2 的 665 个未定义类型高度重合。
- 本轮跑 jadx 1.5.6 时 stdout 尾部出现过 `progress: N of 2870` 与
  `finished with errors, count: 35`；该输出**没有落盘**，只保留在会话记录里，
  引用时按 **unconfirmed** 处理。可复现的只有上面的覆盖率和下面的交叉验证。

统计补齐方式：`/tmp/dexlib.py`（手写 dex 解析器，per-list ULEB 累加）
与 `baksmali`（`/tmp/baksmali-fat.jar` → `/tmp/bs`，8,838 个 smali 文件）交叉验证：
两者方法数、native 数、成员数**完全一致**（0 处不一致），所以包表可信。

---

## 8 与既有 docs 的差异 / 需要修订的地方

| 文档 | 说法 | 本轮结论 |
| --- | --- | --- |
| `docs/01-packing-and-shell.md` | 字符串密钥 `Netease` | 干净解码用 `NetEase`；文件内数组是 `0x45` 变体（§7.1） |
| `docs/archive/11-ad-removal-plan.md` | `AdManager` 没有方法体 | 成立，但原因是 **dex 分片缺失**，不是混淆（§1.2、§7.2） |
| `docs/archive/02-ad-inventory.md` | `advertise` 包的广告位统计 | 广告位只能统计到 **16 个类型引用**；`AdPosition` 的枚举值在缺失分片里，**unconfirmed** |
| `docs/12-dex-extraction-and-auth.md` | jadx 输出路径 | 补充：输出目录做 `utils→core`、`mvi/me→mvi/mine` 重映射（§1.3） |
| `docs/archive/03-ad-architecture.md` | `AdManager.load*` 推断 | 与 §6.3 一致：推断链到此为止，实现不可见 |

本文不修改上述文档，仅在此登记；是否回写由后续任务决定。

---

## 9 未确认清单（按影响排序）

1. **另一份 dex 分片的内容**：`advertise/`、`entity/`、`databinding/`、`adapter/`、
   `application/MyApplication`、`common/BaseActivity` 的方法体。→ 影响 §1.2、§6.3、§7.2 的全部「实现不可见」结论。
2. **`NativeNetworkEncipherPolicy.isEncipherEnabled()` 是否会翻转**：目前常量 `true`，但由谁/何时置 false 未找到（可能在缺失分片的 Application 里按构建类型注入）。
3. **`SplashActivity` 的 native 跳转逻辑**：`startJump` / `startData` 的判定条件（版本升级、强制更新、广告时长、deep link）。
4. **`LoginActivity.goLogin` 的 native 编排**：`checkGeeUse` 的真实调用时序、`uuid` 复用与 `gtCheckFailed` 的写入点。
5. **`checkGeeUse` 服务端规则**：什么条件下返回 `true`（docs/14 §5.2 已确认请求体，返回值策略未知）。
6. **`deviceVerify` 端点语义**：`getKeepKnowVerify` 里只是把 URL 拼进去，参数与用途未知。
7. **`headerSign` 是否被网关强校验**（docs/15 标注 `unknown`）：客户端恒定加密 headerSign，服务端是否拒绝明文版本未知。
8. **第三方 SDK 的真实初始化方**：`manager/OooO` 被谁调用（Application 在缺失分片）。
9. **`FormBody` 分支的加密 bug 是否有线上触发路径**：业务接口当前全 JSON，历史接口或 Flutter 侧未知。
10. **`SecretInfoFactory` 的 netease 判定被丢弃**：是否有意为之（即「只支持 ajm/netease 二选一」），还是 jadx 丢失了分支。
