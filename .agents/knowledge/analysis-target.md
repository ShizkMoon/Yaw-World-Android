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
| 主分析样本 | 7.3.93 / versionCode 407（元数据与哈希见 [[reverse-scope]]；7.4.01 是交叉复核样本） |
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

## dump 结构（业务代码拆成两份互不重叠的 dex）

壳按阶段下发**两份交集为 0 的 business dex 镜像**，拼覆盖必须两份都留（不存在「一份完整 dex」）：

| 镜像 | 大小 | class_defs | entity 类 |
| --- | --- | --- | --- |
| entity 镜像 | 9,370,148 B | 8388 | **502** |
| 旧 business 镜像 | 8,958,176 B | 8838 | 仅 16 |

早期只 carve 到一份的原因：entity 镜像在 scudo secondary 的另一次分配 + carver 只认 `dex\n` 开头。恢复后仍缺：`R$*` 资源 id 类（arsc 侧已有，不影响协议）；`activity/RunPlanActivity`、`activity/mine/AboutUsActivity` 两镜像都没定义（与登录/跑步/选课无关）。`advertise/`、`com/geetest/*`、`MyApplication` 在两镜像并集后仍「类型引用存在、实现不可见」。

jadx 输出做过包名重映射（引用行号前必须知道）：dex `utils/` → 输出 `core/`、dex `mvi/me/` → 输出 `mvi/mine/`。

脱壳路线与失败路线见 [[unpack-failed-routes]]；`BasicBean` 信封键与 `UploadFormatEntity` 键名（Gson 默认即字段名，无 `@SerializedName`）见 [[api-contract-basics]] 与 [[api-endpoint-contracts]]。
