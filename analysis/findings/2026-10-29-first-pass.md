# 2026-10-29 第一轮静态勘察

## 样本

```text
文件: base.apk
大小: 330321806
SHA-256: 1eefb0bd81adb5af29ef701fd8f3daf53b926b76f4b2a057e62e195ba873b3c7
包名: com.zjwh.android_wh_physicalfitness
版本: 7.3.93 (407)
```

## 命令与结果

### 基本信息

```bash
aapt2 dump badging apk/base.apk
aapt2 dump xmltree --file AndroidManifest.xml apk/base.apk
```

结果：

- 启动 activity：`com.zjwh.android_wh_physicalfitness.mvi.splash.SplashActivity`
- application：`com.netease.nis.wrapper.MyApplication`
- ABI：`arm64-v8a`, `armeabi-v7a`, `armeabi`
- 组件：329 activity / 60 service / 20 receiver / 31 provider
- `exported=true`：54

### 签名

```bash
apksigner verify --print-certs apk/base.apk
```

结果：

```text
CN=zjwh, OU=zjwh, O=zjwh, L=zjwh, ST=zjwh
SHA-256: 5c385520404ed86dd8aa6adf6c7b954662a5cb221ef79f3757a6b4c8003f101f
v2: true
v3: true
```

### dex 头

```text
file_size       71061232
string_ids_size 1061
type_ids_size   133
method_ids_size 656
class_defs_size 30
data_size       50244
```

结论：静态 dex 只有壳。

### 反编译

```bash
jadx -d analysis/jadx --no-res apk/base.apk
apktool d -f -o analysis/apktool apk/base.apk
```

结果：

- jadx 31 个 java 文件，绝大多数位于 `com/netease/nis/wrapper/`；
- apktool 30 个 smali 文件；
- 没有 `com/zjwh/.../advertise/AdvertiseControl` 的类定义。

### 广告清单

```bash
rg -a -o 'L(com|cn|org|io|net)/[A-Za-z0-9_/$]+;' classes.dex \
  | sed 's/^L//;s/;$//' | cut -d/ -f1-3 | sort | uniq -c | sort -nr
```

主要前缀：

```text
8597 com/zjwh/android_wh_physicalfitness
2543 com/huawei/hms
1502 com/yfanads/android
1296 com/jd/ad
1205 com/tianmu/c
1003 com/adgain/sdk
926 com/miui/zeus
911 com/huawei/openalliance
552 com/kwad/sdk
418 com/bytedance/sdk
405 com/baidu/mobads
242 com/qq/e
```

### 壳特征

`MyApplication` 中：

```text
loadLibrary -> libnesec.so
MyJni.load(...)
反射加载 Application
MyJni.ra(...)
```

NIS 配置字符串解码：

```text
wrapper
com.netease.nis.wrapper.MyApplication
extract_switch_0
provider_switch_1
shell_limit_0
```

### 动态尝试

环境：

```text
Waydroid 1.6.3
Android 13
libndk translation
primaryCpuAbi=arm64-v8a
frida-server 17.19.0 (x86_64)
```

结果：

- 应用安装并启动成功；
- `frida-ps -U` 能看到 `运动世界`；
- `frida-dexdump -U -p <pid>` 在 attach 阶段报 `unable to connect to remote frida-server: closed`；
- `--realm emulated` 结果相同；
- 对 `0x12c00000-0x52c01000` 的 1 GB 区域做 `dd` 扫描，没有 `dex\n035\0` 等 magic；
- `base.vdex` 只是壳 dex 的拷贝；
- `Anonymous-DexFile@*.vdex` 只有 92 字节。

## 结论

1. 壳已确认，静态分析只能看广告 SDK 的类名、资源、manifest 组件和字符串。
2. 去广告应从运行时聚合层入手，而不是改 `classes.dex`。
3. 脱壳环境优先真 ARM64 手机，Waydroid + libndk 不作为主要路径。
4. `XYZAdConfigBean.AdvOnOff` 是目前最有价值的「官方开关」候选。

## 未决问题

- `requestAdConfig` 的真实 URL 和响应结构；
- `AdvOnOff` 是按广告位还是全局；
- `WhiteTeacher` 的判定依据；
- 广告 SDK 是否在 `Application.onCreate` 阶段就初始化；
- 应用是否有签名校验、反调试、Frida 检测；
- 登录接口与 token 刷新流程；
- Flutter 侧是否有证书 pinning。

