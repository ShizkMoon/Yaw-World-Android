# 2026-10-30 业务 dex 分层逆向（检索命令与关键命中）

配套文档：[`docs/20-android-layer-reverse.md`](../../docs/20-android-layer-reverse.md)。
本文件只记「跑了什么命令、命中什么」，结论与判读在文档里，此处不重复。

工作目录：`/home/shizuku/Repo/sports-world-campus-analysis`。
工具：`python3 -I` + 手写 dex 解析器 `/tmp/dexlib.py`、`jadx 1.5.6`、
`baksmali`（`/tmp/baksmali-fat.jar`，输出 `/tmp/bs`）、`grep`。

**注**：所有 python 一律 `python3 -I`（隔离模式），避免工作目录里的同名模块被 import。

---

## 0 文件与完整性

```bash
ls -l analysis/dump/{business.dex,netease-sdk.dex,classes.dex}
# business.dex    8958176
# netease-sdk.dex 9690004
# classes.dex    71061232
```

```bash
python3 -I - <<'EOF'
import struct, zlib
for p in ['analysis/dump/business.dex','analysis/dump/netease-sdk.dex']:
    d=open(p,'rb').read()
    print(p, 'magic', d[:8], 'file_size', struct.unpack('<I',d[32:36])[0], 'len', len(d),
          'adler32 hdr', hex(struct.unpack('<I',d[8:12])[0]),
          'adler32 calc', hex(zlib.adler32(d[12:]) & 0xffffffff))
EOF
```

命中：两个 dex 的 header `file_size` 与实际长度一致，`adler32` 与
`zlib.adler32(d[12:])` 相同（business `0x8a3aed87`、netease `0xe3603e72`），
sha1 亦一致 → **结构完好，无损坏**。

---

## 1 包结构（class_def vs type_ids）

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
print('sum', sum(cd.values()), sum(td.values()))
EOF
```

关键命中（节选）：

```text
mvi 2963 2963 | view 624 624 | utils 601 601 | hybrid 382 382
entity 0 312 | net 282 282 | databinding 0 188 | adapter 0 95
wearable 82 82 | httpmanager 64 64 | statistics 63 63 | manager 57 57
othe 49 49 | common 0 19 | advertise 0 17 | service 16 16 | (root) 0 13
baiduFace 0 10 | mvp 9 9 | model 8 8 | ext 0 5 | secruity 5 5
application 0 4 | activity 0 2 | wxapi 2 2 | aop 0 1 | receiver 1 1
sum 5208 5873
```

未定义类型统计：

```bash
python3 -I - <<'EOF'
import sys; sys.path.insert(0,'/tmp')
from dexlib import Dex
d=Dex('analysis/dump/business.dex')
cdn=set(x['name'] for x in d.classes())
types=[d.type(i) for i in range(d.tdsz)]
print('all undefined', sum(1 for t in types if t not in cdn))
zj=[t for t in types if t.startswith('Lcom/zjwh/')]
print('com/zjwh types', len(zj), 'undefined', sum(1 for t in zj if t not in cdn))
print('undefined super', sum(1 for x in d.classes() if x['super']!='Ljava/lang/Object;' and x['super'] not in cdn))
EOF
```

命中：`all undefined 2617` / `com/zjwh types 5953 undefined 665` / `undefined super 1223`。

`advertise` 具体类型（17 条）：

```bash
python3 -I -c "
import sys; sys.path.insert(0,'/tmp')
from dexlib import Dex
d=Dex('analysis/dump/business.dex')
print([d.type(i) for i in range(d.tdsz) if '/advertise/' in d.type(i)])"
```

命中：`AdConstant`、`AdManager`、`AdMatchStrategyResolver`、`AdPosition`、`AdPvTrackIds`、
`IAdCallback`、`IAdCallback$DefaultImpls`、`adgain/AdGainAdProvider`、`banner/BannerSlide`、
`banner/BannerSlide$Image`、`banner/BannerSlide$SdkNative`、`banner/BannerSlideComposer`、
`banner/SdkNativeAdPayload`、`guandian/GuandianAdProvider`、`tianmu/TianMuAdProvider`、
`xyz/XyzAdProvider`、`[L…AdPosition;`。

---

## 2 方法数 / native 数（修正过一次）

```bash
python3 -I - <<'EOF'
import sys; sys.path.insert(0,'/tmp')
from dexlib import Dex
from collections import Counter
d=Dex('analysis/dump/business.dex')
tot=0; nat=0; natc=Counter()
for x in d.classes():
    if not x['cdo']: continue          # ← 关键：cdo==0 的类没有 class_data
    cd=d.class_data(x['cdo'])
    for m,a,code in d.methods_of(cd):
        tot+=1
        if a & 0x100: nat+=1; natc[x['name']]+=1
print(tot, nat, f'{nat/tot*100:.1f}%', 'classes', len(natc))
EOF
```

命中：`47111 2391 5.1% classes 317`。

前 15 个 native 大户：

```text
158 mvi/run/RunHistoryDetailActivity      79 mvi/competition/CompetitionWebViewActivity
 69 mvi/WebViewActivity                   50 mvi/indoor/ExerciseRunActivity
 45 mvi/run/RunHistoryActivity            43 mvi/sport/FaceContractActivity
 42 io/flutter/embedding/engine/FlutterJNI 39 mvi/home/plan/RunPlanDetailActivity
 37 mvi/run/OutdoorRunActivity            35 mvi/me/AttendanceActivity
 34 mvi/me/VipPayActivity                 32 mvi/run/CreditRunActivity
 31 mvi/indoor/ExerciseRecordActivity      31 mvi/login/LoginActivity
 28 mvi/home/HomeActivity
```

> **踩坑记录**：第一版脚本对 `cdo==0` 的类也读了 `class_data(0)`，把第一个
> class_data 的 130 个成员重复计入 216 次，得到 75,191 / 13.8% 的假数字。
> 用 baksmali 交叉验证才定位：

```bash
grep -rh '^\.method' /tmp/bs --include=*.smali | wc -l          # 47111
grep -rh '^\.method.* native ' /tmp/bs --include=*.smali | wc -l # 2391
ls /tmp/bs/**/*.smali 2>/dev/null | wc -l                        # 8838（等价于 class_defs）
```

两套口径完全一致（0 处差异），确认修正后的数字可信。

---

## 3 jadx 覆盖率与包名重映射

覆盖率（精确路径比对）：

```bash
python3 -I - <<'EOF'
import sys,os; sys.path.insert(0,'/tmp')
from dexlib import Dex
d=Dex('analysis/dump/business.dex'); root='analysis/jadx-business/sources'
have={os.path.relpath(os.path.join(dp,f),root)[:-5] for dp,_,fs in os.walk(root) for f in fs if f.endswith('.java')}
miss=[x['name'][1:-1] for x in d.classes() if x['name'][1:-1] not in have]
print(len(d.classes()), len(have), len(miss))
inner=[m for m in miss if '$' in os.path.basename(m)]
obf=[m for m in miss if os.path.basename(m).startswith('OooO')]
print('inner',len(inner),'OooO',len(obf),'rest',len(miss)-len(inner)-len(obf))
EOF
```

命中：`8838 3878 5598` / `inner 4639 OooO 530 rest 590`。

重映射证据：

```bash
# 1) dex 里根本没有 core/ 与 mvi/mine/ 的 type
python3 -I -c "
import sys; sys.path.insert(0,'/tmp')
from dexlib import Dex
d=Dex('analysis/dump/business.dex'); t=[d.type(i) for i in range(d.tdsz)]
for k in ['core/','mvi/mine/','mvi/me/']: print(k, sum(1 for x in t if '/android_wh_physicalfitness/'+k in x))"
# core/ 0   mvi/mine/ 0   mvi/me/ 544

# 2) 输出里 core/ 有 290 个文件，类体却仍引用 utils/
grep -n 'utils.AppExtendKt\$toMD5\$1' analysis/jadx-business/sources/com/zjwh/android_wh_physicalfitness/core/AppExtendKt.java
# :447  // from class: com.zjwh.android_wh_physicalfitness.utils.AppExtendKt$toMD5$1

# 3) 输出里 mvi/mine/ 有 178 个文件，类体引用 mvi/me/
grep -n 'mvi/me/AttendanceActivity' analysis/jadx-business/sources/com/zjwh/android_wh_physicalfitness/mvi/mine/AttendanceActivity.java | head -1

# 4) jadx 自己留下的改名标记
grep -rh 'renamed from' analysis/jadx-business/sources --include=*.java | wc -l   # 711
```

另试过 `--rename-flags none|valid|case|printable` 四档，均不影响 `core/` 这一层，
说明改名发生在「包名猜测」阶段而不是名字合法化阶段。

---

## 4 网络栈

### 4.1 客户端组装

```bash
S=analysis/jadx-business/sources/com/zjwh/android_wh_physicalfitness
grep -rn 'Retrofit.Builder\|OkHttpClient.Builder' $S --include=*.java | grep -v ObsClient
```

命中：`httpmanager/net/OooO00o.java:32`（Retrofit 唯一构造点）、`:54`（OkHttpClient 唯一构造点）、
`net/OooO0o.java:18`（拦截器装配的抽象钩子实现）。其余 `OkHttpClient.Builder` 都在
`manager/ObsClient*`（OBS 上传，独立客户端）与 `net/glide/GlideConfig.java:64`。

拦截器顺序：

```bash
sed -n '17,29p' $S/net/OooO0o.java
```

命中：`:21 OooO0O0`（超时）、`:22 OooOOOO`（错误）、`:23 OooO0OO`（头部）、
`:25 CommonEncryptionInterceptor`（受 `NativeNetworkEncipherPolicy` 控制）。

### 4.2 错误码映射

```bash
grep -n 'setErrorCode\|ApiException(new BasicBean\|ApiException(basicBean)' \
  analysis/jadx-business/sources/o00OoOO/OooOOOO.java
```

命中：`401/402/404/-999("GSON解析错误")`、`400("网络请求超时")`、`400("请检查您的网络设置")`
（两处：ConnectException/UnknownHost 与 EOFException）、`500("连接异常")`、
`666("数据解析异常")`、`-999("未知错误")`。

### 4.3 ApiCryptoPolicy 死逻辑

```bash
sed -n '45,61p' $S/net/OooO00o.java
```

命中：`for` 循环里 `z = true` 之后没有 `break`/`return`，循环结束后 `:56 z = false;`
无条件覆盖，`:60` 返回 `new OooO00o(!z, !z, true, …)` 恒为 `(true,true,true,…)`。

smali 复核：

```bash
grep -n 'xor-int' /tmp/bs/com/zjwh/android_wh_physicalfitness/net/OooO00o\$OooO00o.smali
```

命中：`xor-int/lit8 v6, v0, 0x1`（`!z` → encryptBody）、`xor-int/2addr v0, v3`（`!z` → decryptResponse）、
`invoke-direct {v5, v6, v0, v3, p1}` —— 与 Java 版一致，确认不是反编译失真。

注解用量：

```bash
grep -rn '@ApiCrypto' $S --include=*.java | wc -l     # 17（含 2 条日志/定义行）
grep -rn '@ApiCrypto' $S --include=*.java
```

命中：`CommonServer:414,589`、`DiscoveryServer:197,326,351,378,383,388`、
`PartnerServer:21`、`SystemServer:24,29,34,43,52,57,62` → 实际注解 16 条，
全部是 `@ApiCrypto(decryptResponse = false, encryptBody = false)`。

NORMAL_URL：

```bash
sed -n '31,53p' $S/net/CommonServerManager.java
```

命中：19 条 `arrayList.add(...)`（`:33-51`），`:52 NORMAL_URL = arrayList;`。
消费方：`net/OooO00o.java:48`（原生，但被 §4.3 的死逻辑抵消）与
`hybrid/channel_runtime/net/NativeNetworkPlainBodyPaths.java:67`（Flutter bootstrap，有效）。

### 4.4 加密拦截器

```bash
sed -n '243,262p;264,323p;403,448p' $S/net/CommonEncryptionInterceptor.java
grep -n 'FormUrlEncoded' $S --include=*.java | wc -l
```

命中：响应解密 try/catch 回退（`:249-255`）、空串回退（`:255`）、
headerSign 组装（`:409-418`）、FormBody 分支产出空 body（`:289`）、
`FormUrlEncoded` 全项目 **0** 处 → FormBody 分支现状不会被触发。

### 4.5 Whitebox 链

```bash
grep -n 'SECRET_TYPE' analysis/apktool/AndroidManifest.xml          # :329 value="netease"
sed -n '5,18p' $S/secruity/SecretInfoFactory.java
```

命中：`str.equals(SECRET_TYPE_NETEASE)` 的返回值未使用（`:12`），因此非 `"ajm"` 一律
`new NeteaseManager()`（`:17`）。

### 4.6 Flutter 通道

```bash
grep -n 'CHANNEL_NAME\|= "' $S/hybrid/protocol/methods/HybridNetworkMethods.java | head -14
sed -n '32,60p;96,110p;142,150p' $S/hybrid/channels/NativeNetworkChannel.java
sed -n '29,55p' $S/hybrid/channel_runtime/net/NativeNetworkBootstrap.java
```

命中：11 个 op 常量、`MethodChannel(binaryMessenger, "native_network_channel")`（`:144`）、
bootstrap 的 `environment/domains/auth/device/flags` 五段配置（`:38-54`）。

---

## 5 设备指纹 / Root / GeeTest

```bash
sed -n '114,153p' $S/core/CacheDataUtils.java      # 设备 map + DeviceId
sed -n '440,452p' $S/core/AppExtendKt.java          # MD5 → %02X 大写
sed -n '105,126p' $S/core/HttpUtil.java             # 全量头部
sed -n '70,95p;206,208p' $S/core/o00oO0o.java       # 6 项 root 判定 + 合并
sed -n '170,244p' $S/core/OAidHelper.java           # OAID / customDeviceId 兜底
```

命中：`isRoot` 写于 `CacheDataUtils:127`，DeviceId 由 `OooO0o0()`（`:142-152`）→
`AppExtendKt.Oooo`（`:440-452`）产大写 MD5；`OooOo()`（`:206-208`）为 6 项或。

GeeTest：

```bash
grep -n 'checkGeeUse' -A2 $S/net/CommonServer.java            # :285-288
sed -n '45,60p' "$S/net/CommonApiManager\$getCodeDialog\$1.java"   # body 四字段
grep -rn 'deviceVerify' $S --include=*.java                    # 2 处
grep -rn 'GTCaptcha4Client\|GeeGuard\|DPAPI' $S --include=*.java
```

命中：`getKeepReceipt$1.java:64`（partner 域 deviceVerify）、
`GeeGuard`（`core/DeepKnowUtils$emitSenseData$1.java:50`）、
`DPAPI`（`core/OooO0O0.java:57`）。
GeeTest SDK 类定义：`business.dex` 21 个 geetest 类型中仅 10 个（全是自有
`utils/geetst/GeeTestHelper*`）有实现，`netease-sdk.dex` 0 个。

DeepKnow 调用点：

```bash
grep -rn 'DeepKnowUtils' $S --include=*.java | grep -v '\$'
```

命中：`RunEndPImpl:65`、`RunFreePImpl:298`、`RunSequencePImpl:163`、`BaseDueRunPImpl:522`、
`BaseRunPImpl:803`（scene 6/7 与 receipt 两条路）。

跑单上传闸门：

```bash
sed -n '1646,1664p' $S/mvi/sport/BaseDueRunPImpl.java
sed -n '476,478p' $S/core/sport/OooOo.java
```

命中：`if (Oooo00O()) getCodeDialog(); else uploadFailed();`，
`Oooo00O()` = `(OooOOo()==null || OooOOo().isUpload()) ? false : true`。

---

## 6 登录 / 会话

```bash
sed -n '51,58p' $S/mvi/login/LoginViewModel.java        # 常量
sed -n '171,246p' $S/mvi/login/LoginViewModel.java      # 状态机
sed -n '485,523p' $S/mvi/login/LoginViewModel.java      # loginSuccess / token 落盘
sed -n '561,588p' $S/mvi/login/LoginViewModel.java      # requestDeviceOperate / requestGt4 / requestLogin
grep -rn 'http_token' $S --include=*.java | wc -l       # 19
sed -n '9,24p' $S/core/o0000OO0.java                    # SP("share_date")
sed -n '32,47p' $S/net/OooO0OO.java                     # token 回填
```

命中：`LOGINT_TYPE_AUTO=0`、六个 18xxx/10504 常量、`loginSuccess` 在 `:492-494` 写
`http_token`/`http_uid` 并回写 UserInfo；401 时 `net/OooO0OO.java:38-47` 与
`core/o00O0O0O.java:100-114` 双向补写。

---

## 7 SDK 清单

```bash
python3 -I - <<'EOF'
import sys; sys.path.insert(0,'/tmp')
from dexlib import Dex
from collections import Counter
d=Dex('analysis/dump/netease-sdk.dex'); c=Counter()
for x in d.classes():
    n=x['name']
    if n.startswith('Lcom/'): c[n.split('/')[1]]+=1
for k,v in c.most_common(18): print(v,'com/'+k)
print('com total', sum(c.values()))
EOF
```

命中：`huawei 3233 / jd 1261 / tencent 1014 / miui 917 / igexin 597 / obs 510 / kwad 496 /
luck 204 / mob 199 / qq 165 / sina 100 / meizu 97 / tianmu 92 / nineoldandroids 73 /
scwang 56 / shuyu 55 / netease 40 / zjwh 30`，`com total 9270`。

provider 清单：

```bash
grep -c '<provider' analysis/apktool/AndroidManifest.xml          # 31
grep -o 'android:name="[^"]*Provider[^"]*"' analysis/apktool/AndroidManifest.xml | sort -u
```

命中 24 个不同 provider 名（含 `com.bytedance.sdk.openadsdk.TTFileProvider`、
`com.kwad.sdk.api.proxy.app.AdSdkFileProvider`、`com.jd.ad.sdk.dl.cache.multiprocess.JADMultiProvider`、
`com.tianmu.provider.AdFileProvider`、`com.qq.e.comm.GDTFileProvider`、
`com.baidu.mobads.sdk.api.BdFileProvider`、`com.huawei.openalliance.ad.provider.PPSECProvider`、
`com.getui.gtc.base.GtcProvider`、`com.sina.weibo.sdk.content.FileProvider` 等）。

初始化点检索：

```bash
grep -rn 'UMConfigure.init\|PushManager.getInstance().initialize\|Bugly.init\|MobileAds.initialize' $S --include=*.java
```

命中：仅 2 条 —— `manager/OooO.java:114`（UMeng init，带 `"6cdf9ade0febd9f828472453f5e5060a"`）、
`p017o00o0Oo/o000oOoO.java:72`（个推 initialize）。Bugly / 广告 SDK 的 Java 初始化
**未出现**，判为「在缺失分片或纯 provider 自启」。

原生库体量（arm64-v8a）：

```bash
ls -l analysis/apktool/lib/arm64-v8a | awk '{print $5, $9}' | sort -rn | head -12
```

命中：`libAMapSDK_NAVI 39.0 MB`、`libflutter 10.8 MB`、`librxffmpeg-core 10.3 MB`、
`libapp.so 9.6 MB`、`libsqlcipher 3.6 MB`、`libtensorflowlite_jni 3.5 MB`、
`libnesec-x86 2.0 MB`、`libnesec 1.8 MB`、`libnetseckit-4.2.4 1.5 MB`、
`libgtcore 1.2 MB`、`libgtc4core 1.2 MB`。

---

## 8 壳 / 加固残留

壳类清单：

```bash
python3 -I -c "
import sys; sys.path.insert(0,'/tmp')
from dexlib import Dex
d=Dex('analysis/dump/classes.dex')
print('class_defs', d.cdsz)
print([x['name'] for x in d.classes()][:40])"
```

命中：`class_defs 30`，含 `com/netease/nis/wrapper/{Entry,MyApplication,MyJni,NEDialog,Utils,a..p,plugin/InstrumentationProxy}`。

壳字符串解码：

```bash
grep -n 'array_0' analysis/apktool/smali/a/auu/a.smali            # :2405
sed -n '2405,2415p' analysis/apktool/smali/a/auu/a.smali          # 4e 65 74 45 61 73 65
python3 -I - <<'EOF'
import base64
key=b'NetEase'
def dec(s): return bytes(c^key[i%7] for i,c in enumerate(base64.b64decode(s)))
for s in ['LQoZSw8WESsEBwBPHQw9SwMXAAMVKxdaKBgyFT4JHQYABwwhCw==','ORcVFREWFw==']:
    print(dec(s))
EOF
```

命中：`b'com\x0eneteasE.nis.wRapper.myAppliCation'`、`b'wraPper'`。
用数组里的 `0x45` 变体解码会出现 `wraPper` / `wRapper` 这类大小写噪声，
干净解码要用 `NetEase`（`0x4e,0x65,0x74,0x65,0x61,0x73,0x65`）。
`strAppName` 赋值在 `MyApplication.smali:54-59`，反射使用在 `:124-192`
（`loadClass :162`、`newInstance :168`），`attachBaseContext` 内调用点 `:1179`，
`MyJni.ra` 在 `:1187`。

爱加密桩：

```bash
ls analysis/jadx-business/sources/ijiami_1011 analysis/jadx-business/sources/ijiami_1011/s/s
grep -rl 'ijiami' analysis/jadx-business/sources --include=*.java | wc -l   # 2
ls -l analysis/apktool/lib/arm64-v8a/libijiami_1011.so                       # 156960
```

命中：只有 `NCall.java` + `s/s/s.java` 两个文件引用，判为死代码。

---

## 9 没做成 / 没证据的

| 想验证 | 尝试 | 结果 |
| --- | --- | --- |
| 业务 `application/MyApplication` 的实现 | `jadx --single-class com.zjwh.android_wh_physicalfitness.application.MyApplication` | `Input class not found` → 该 class_def 不存在（不是 jadx 失败） |
| `entity/` 下任一实体类 | `--single-class …entity.UserInfo` | 同上，确认整包缺实现 |
| jadx 的 35 个失败类 | 查运行日志 | 当时输出未落盘；`analysis/jadx-business/` 下只有 `sources/` 与 `resources/`，无 log |
| 第二份 dex 分片 | `analysis/dump/emu-dex/`（70 个 vdex 抽出的 dex） | 无额外业务 dex，也无 `advertise` 相关 vdex |
| `NativeNetworkEncipherPolicy` 翻转条件 | `grep -rn 'isEncipherEnabled'` | 只有调用方，无赋值点；定义处常量 `true` |
