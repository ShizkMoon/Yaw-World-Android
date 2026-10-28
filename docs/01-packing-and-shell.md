# 加固壳与脱壳现状

## 结论

安装包被网易易盾 NIS 加固。静态 `classes.dex` 只是加载器，业务代码在运行时解密。直接 `jadx` 或 `apktool` 只能得到壳类，不能据此判断广告逻辑。

## 静态证据

### dex 头

`classes.dex` 大小 71,061,232 字节，但关键计数很小：

```text
file_size       71061232
header_size     112
string_ids_size 1061
type_ids_size   133
method_ids_size 656
class_defs_size 30
data_size       50244
```

`class_defs_size = 30` 意味着静态 dex 只声明了 30 个类。dex 字符串表里却能看到 63,370 个类描述符（由 `tools/scan.sh` 生成 `analysis/strings/class-descriptors.txt`），说明业务类名还在字符串池中，但类定义已被移走或加密。

### 反编译结果

```text
jadx   -> 31 个 java 文件，绝大多数在 com/netease/nis/wrapper/
apktool -> 30 个 smali 文件，全部是壳
```

这组数字和 `class_defs_size = 30` 对得上，不是 jadx 失败，而是静态 dex 本来就只有壳。

### 入口

Manifest 中：

```xml
<application android:name="com.netease.nis.wrapper.MyApplication" ...>
```

`MyApplication` 继承 `Application`，在 `attachBaseContext` 中做了几件事：

- 调用 `super.attachBaseContext(context)`；
- 加载壳 native 库，代码路径为 `o.a(context, strC)`，失败时回退 `System.loadLibrary(strC)`；
- 调用 `MyJni.load(this, packageName)`；
- 通过反射加载真正的 `Application`；
- 调用 `MyJni.ra(context, newApp)` 完成接管。

`MyApplication` 里还有大量 native 方法，命名形如 `n0013`、`n0110`、`n011012`，是壳的 native 桥接层。

### native 库

```text
lib/arm64-v8a/libnesec.so
lib/arm64-v8a/libnesec-x86.so
lib/arm64-v8a/libnetseckit-4.2.4.so
lib/armeabi-v7a/libnesec.so
lib/armeabi/libnesec.so
```

运行日志中可以看到：

```text
ndk_translation: ... libnesec-x86.so library was loaded for the host platform.
```

说明壳在 libndk 环境下会走 x86 适配库。

### 壳配置字符串

`a.auu.a.c()` 使用 Base64 + 循环 XOR，密钥是 `Netease`。解码后能看到：

```text
wrapper
com.netease.nis.wrapper.MyApplication
extract_switch_0
provider_switch_1
shell_limit_0
```

这些是壳的开关/限制项，具体行为需要看 `libnesec.so` 或运行时 hook，当前不展开。

## 动态尝试

本机环境：Waydroid 1.6.3，Android 13，libndk，`primaryCpuAbi=arm64-v8a`。

结果：

- APK 安装成功；
- `SplashActivity` 能启动并显示；
- `frida-ps -U` 能看到进程 `运动世界`；
- `frida-dexdump -U -p <pid>`、`--realm emulated` 均在 attach 阶段失败，服务端连接被关闭；
- 对 `0x12c00000-0x52c01000` 的 1 GB ART 堆做 `dd` 扫描，没有找到 `dex\n035\0` 等 magic；
- 静态 `base.vdex` 只是壳 dex 的拷贝，`Anonymous-DexFile@*.vdex` 只有 92 字节。

判断：NIS 可能没有把完整 dex 长期留在进程内存里，或者 Frida 的 x86_64 helper 无法注入经 libndk 翻译的 arm64 进程。Waydroid 不是可靠的脱壳环境。

## 推荐的脱壳路径

优先级从高到低：

1. ARM64 真机 + arm64 `frida-server` + `frida-dexdump -U -f com.zjwh.android_wh_physicalfitness`。
2. ARM64 真机 + BlackDex（root）。
3. 模拟器若支持 ARM64 直通，再用 Frida；x86_64 + libndk 不作为首选。
4. 如果只需要看类名和方法名，继续用 `analysis/strings/class-descriptors.txt` 一类的字符串表清单，但不要把它当成方法体证据。

## 脱壳后的验收

一个可用的 dump 至少应满足：

- 至少一个 dex 的 `class_defs_size` 远大于 30；
- 能搜到 `com.zjwh.android_wh_physicalfitness.advertise.AdvertiseControl` 的类定义；
- jadx 能打开该类并显示方法体；
- `AdvertiseControl` 中能看到 `requestAdConfig` 或等价方法。

达不到这四条，就还是壳或残缺 dump。

