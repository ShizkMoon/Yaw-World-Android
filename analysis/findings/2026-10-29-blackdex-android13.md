# 2026-10-29 BlackDex Android 13 修补记录

## 环境

- Waydroid 1.6.3，LineageOS 20，Android 13 / API 33，x86_64 + libndk
- BlackDex v3.2（官方 32/64 位 release）
- 目标：`com.zjwh.android_wh_physicalfitness` 7.3.93

## 原始错误

```text
java.lang.ClassCastException: java.lang.Long cannot be cast to java.lang.Integer
  at IPackageManagerProxy$GetApplicationInfo.hook(IPackageManagerProxy.java:217)
```

## 修复后依次暴露的问题

1. `ClassNotFoundException: androidx.core.app.CoreComponentFactory`
   -> 壳应用尚未解密，清空虚拟 `ApplicationInfo.appComponentFactory`。
2. `RuntimeException: Found multiple conflicting per-domain rules`
   -> 目标 APK 的 network security config 在 Android 13 解析失败，清零
   `networkSecurityConfigRes`。
3. `Method.invoke` on null：`LoadedApk.makeApplication` / `PackageParser.collectCertificates`
   的反射重载解析失败。
   -> 新增 `MethodResolver`，按方法名 + 精确参数类型从 `getDeclaredMethods()` 找重载。
4. `BActivityThread` 里未使用的 `LoadedApk.getClassloader` 调用先抛 NPE。
   -> 删除该调用。

## 结果

- 32/64 位补丁包均可安装、启动、列出目标应用，并进入 `Unpacking classes.dex`。
- 目标虚拟进程随后死亡：
  - 64 位：`signal 7 (SIGBUS)`，`/memfd:exec (deleted)`；
  - 32 位：`invalid pointer (page signature mismatch)`、`recursed signal handler call`。
- 崩溃发生在 `VmCore init` / `Dobby` 之后，属于 libndk 的 ARM 翻译执行问题。

## 结论

BlackDex 的 Android 13 Java 兼容层已修通；Waydroid 的 ARM native 翻译无法承载
BlackDex 的 native hook。下一步应使用 ARM64 真机/云设备，或回到 Frida 路线。
