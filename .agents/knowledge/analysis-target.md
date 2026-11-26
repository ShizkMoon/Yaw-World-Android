---
name: analysis-target
description: 分析对象身份：包名 com.zjwh.android_wh_physicalfitness 7.3.93、Flutter+原生 MVI 双栈、壳静态解剖（NetEase 密钥）
updated: 2026-11-26
---

# 分析对象身份与壳解剖

## 身份

| 项 | 值 |
| --- | --- |
| 包名 | `com.zjwh.android_wh_physicalfitness` |
| 主分析样本 | 7.3.93 / versionCode 407（元数据与哈希见 [[reverse-scope]]；7.4.01 是交叉复核样本，**脱壳产物存于本地 `.scratch/dump/`（原 `analysis/dump/`，2026-11-26 起过程产物统一落 `.scratch/`）**，见下方 dump 结构） |
| 启动入口 | `mvi/splash.SplashActivity` |
| minSdk / targetSdk | 26 / 33 |
| 开发者 | 浙江万航 |

## 双栈结构（不是纯 Flutter 也不是纯原生）

Flutter（`libapp.so`/`libflutter.so`，Dart 包名 `sportworld_flutter`）+ 原生 MVI（329 个 activity 等）+ 高德 / FFmpeg / TFLite / SQLCipher 等原生库。当前攻击面只有业务 API（`*.iydsj.com`）；去广告已退出范围（[[deleted-things]]）。Flutter 侧的请求协议见 [[flutter-aot-map]]，原生侧见 [[android-layer-map]]。

## 壳静态解剖（易盾 NIS）

- `classes.dex` 71,061,232 B 但 `class_defs_size=30`——壳本体极小，字符串池仍有 63,370 个类描述符（只有类名证据，不是方法体证据）。
- 入口链：manifest `application` → `com.netease.nis.wrapper.MyApplication`，`attachBaseContext` 加载 native 接管。
- 壳库：`libnesec.so`、`libnesec-x86.so`、`libnetseckit-4.2.4.so`（arm64/armeabi-v7a/armeabi）；libndk 环境走 x86 适配库。
- **壳字符串解密密钥是 `NetEase`（大写 E）**——早期写作 `Netease` 是错的，实测纠正；smali 里数组是 `0x45` 变体、产出带大小写噪声。
- 壳配置串：`wrapper` / `extract_switch_0` / `provider_switch_1` / `shell_limit_0`（Base64 + 循环 XOR）。
- **libnesec 静态到此为止**：自定义段 `.gnu.fragment`（1.27 MB）/`.gnu.draft`/`.gnu.stub`、`.dynstr` 符号名乱码、`JNI_OnLoad`/`Java_*` 静态不可见、导入表有 `dlopen/dlsym/mmap/mprotect/popen/uname`——字符串与 JNI 注册在运行时解密，静态 strings/符号表拿不到任何算法。
- 附加壳残留：爱加密 `ijiami_1011` 桩（`NCall.java` + `s/s/s.java` + libijiami_1011.so）是死代码。
- **官方 native 化规模**（静态不可达判据）：business.dex 47,111 方法中 **2,391 个 ACC_NATIVE、分布 317 个类、4 个全 native 类**；54 个抽出 `.so` 没有任何一个导出这些方法——native 实现在壳的统一分派器里（`uploadData`/`goLogin` 均属此类，静态永远看不到）。jadx 覆盖率 8838 类 → 输出仅 3878（缺 inner 类与 OooO 混淆类），jadx 输出不可全信。

## dump 结构（按版本不同：7.3.93 两份镜像 / 7.4.01 八 dex）

**7.3.93**（早期分析样本）：壳按阶段下发**两份交集为 0 的 business dex 镜像**，拼覆盖必须两份都留：

| 镜像 | 大小 | class_defs | entity 类 |
| --- | --- | --- | --- |
| entity 镜像 | 9,370,148 B | 8388 | **502** |
| 旧 business 镜像 | 8,958,176 B | 8838 | 仅 16 |

早期只 carve 到一份的原因：entity 镜像在 scudo secondary 的另一次分配 + carver 只认 `dex\n` 开头。恢复后仍缺：`R$*` 资源 id 类（arsc 侧已有，不影响协议）；`activity/RunPlanActivity`、`activity/mine/AboutUsActivity` 两镜像都没定义（与登录/跑步/选课无关）。`advertise/`、`com/geetest/*`、`MyApplication` 在两镜像并集后仍「类型引用存在、实现不可见」。

**7.4.01**（当前仓库 dump 的来源）：Windows 11 + WHPX 脱壳，壳解出 **8 个互不重复的 multidex**（合计 67,333 class_defs / 71,286,092 B），全部通过 `file_size` + adler32 双校验。本地 `.scratch/dump/` 现存：`business.dex` = 八 dex 中的 #2（9,117,500 B / 9,039 class_defs，3955 个 java）、`entity.dex` = #3（9,819,880 B / 8,565 class_defs，4737 个 java）。

jadx 输出做过包名重映射（引用行号前必须知道）：dex `utils/` → 输出 `core/`。**注意 `core/HttpUtil.java` 是 jadx 幻影文件**：dex 里只有 `utils/HttpUtil`，所有引「core/HttpUtil.java:204」式行号不可引用——反编译产物的包名 ≠ dex 真包名。

脱壳路线与失败路线见 [[unpack-failed-routes]]；`BasicBean` 信封键与 `UploadFormatEntity` 键名（Gson 默认即字段名，无 `@SerializedName`）见 [[api-contract-basics]] 与 [[api-endpoint-contracts]]。7.4.01 与 7.3.93 的上传链无漂移（正文 45 键、签名 31 字段、签名算法、headerSign 输入域、跑链入口与 native 面全一致；差异只在行号 −1~−6、混淆名换包、以及 7.4.01 新增的 `api/v70400/textTemplate/*`、`UploadExerciseSignEntity`/`signExerciseRunRecord`、`NativeNetworkGatewaySign.tokenSign` 的 `preSign` 一次双返回）。
