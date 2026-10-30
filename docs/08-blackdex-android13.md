# BlackDex 的 Android 13 兼容修补

BlackDex v3.2 声明支持到 Android 12。目标机是 Waydroid（LineageOS 20 / Android 13 / API 33），
原始 APK 在点开目标应用后立即崩溃：

```text
java.lang.ClassCastException: java.lang.Long cannot be cast to java.lang.Integer
  at IPackageManagerProxy$GetApplicationInfo.hook(IPackageManagerProxy.java:217)
```

Android 13 把 `IPackageManager` 的 flags 参数从 `int` 改成了 `long`。只修这一处会继续遇到
后续几个 Android 13 差异，实际需要一并处理。

## 修改清单

| 问题 | 位置 | 修法 |
| --- | --- | --- |
| flags 被强制转成 `Integer` | `IPackageManagerProxy$*`、`IStorageManagerProxy$GetVolumeList` | 统一走 `MethodParameterUtils.toInt(Object)`，兼容 `Integer`/`Long` |
| 加固壳的 `appComponentFactory` 在解密前被实例化 | `PackageManagerCompat.generateApplicationInfo` | 虚拟 `ApplicationInfo.appComponentFactory = null`，用系统默认工厂 |
| Android 13 对目标 APK 的 network security config 报 `Found multiple conflicting per-domain rules` | 同上 | `networkSecurityConfigRes = 0`，虚拟环境用平台默认配置 |
| 隐藏 API 使 `getDeclaredMethod` 返回 null，`LoadedApk.makeApplication` 解析失败 | `reflection/MirrorReflection` | typed lookup 失败后按“方法名 + 精确参数类型”从 `getDeclaredMethods()` 里找重载；新增 `reflection/MethodResolver` |
| 无用的 `LoadedApk.getClassloader` 调用先抛 NPE | `BActivityThread.handleBindApplication` | 删除该调用；`makeApplication` 改用 `callWithException` 保留真实异常 |

`MethodResolver` 放在主 `classes.dex`，不依赖额外的 `classes3.dex`，避免虚拟应用的
classloader 看不到辅助类。

## 产物

修补后的 APK（自签名，包名不变）：

```text
~/agent-src/tools/BlackDex/release/BlackDex32-patched.apk
~/agent-src/tools/BlackDex/release/BlackDex64-patched.apk
```

源码位于 `~/agent-src/tools/BlackDex`，对应改动已经写进 Java 源文件；release APK 的
smali 工作目录是 `release/dec32a` 和 `release/dec64a`。

## Waydroid 实测结果

32/64 位补丁包都能安装、启动、列出目标应用，并进入安装/解包流程：

```text
classes.dex (1/1)
Unpacking...
```

目标虚拟进程随后死亡，但已经不是 Java 兼容问题：

- 64 位：`SIGBUS`，fault 在 `/memfd:exec (deleted)`，即 libndk 的 arm64 翻译执行区；
- 32 位：`invalid pointer (page signature mismatch)` / `recursed signal handler call`，
  同样是翻译层里的 native hook 崩溃。

日志里还能看到 `VmCore init`、`Dobby` 初始化完成后立刻崩溃。也就是说：

1. BlackDex 的 Android 13 Java 兼容性已经修通；
2. Waydroid + libndk 无法稳定执行 BlackDex 自带的 ARM native hook；
3. 继续在 Waydroid 上折腾 BlackDex 的收益很低。

## 结论

BlackDex 值得在 **ARM64 真机/云设备** 上再试一次，补丁包可以直接用。Waydroid 路线应回到
Frida（32 位 root 先试）或真机；这与最初路线图的判断一致。
