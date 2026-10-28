# 补丁候选

所有条目目前都是**待验证**。类名和方法名来自 dex 字符串表，方法体还没有从脱壳 dex 中读到。

## 候选表

| ID | 目标 | 操作 | 预期 | 状态 |
| --- | --- | --- | --- | --- |
| AD-01 | `AdvertiseControl.requestAdConfig` | 直接回调全关配置，或跳过请求 | 所有广告位关闭 | 待脱壳确认签名 |
| AD-02 | `XYZAdConfigBean.getAdvOnOff` | 返回关闭状态 | 按广告位关闭 | 待确认返回类型 |
| AD-03 | `XYZAdConfigBean.WhiteTeacher` | 强制 `onoff=true` | 走教师无广告逻辑 | 待确认判定位置 |
| AD-04 | `AdManager.load*` | 不调用原方法 | 不发起广告请求 | 方法名已见 |
| AD-05 | `AdGainAdProvider.load*` 等 provider | 不调用原方法 | 单平台禁用 | 类名已见 |
| AD-06 | `mvi.splash.AdActivity` | `onCreate` 后立即 `finish()` | 跳过开屏 | 类名已见 |
| AD-07 | `DynamicAdapter$ADViewHolder` | 不绑定广告 View | 信息流无广告 | 类名已见 |
| AD-08 | 广告 SDK `init` | 不初始化 | 从源头禁用 | 风险最高，最后做 |

## 不建议的补丁

```text
直接改 classes.dex
```

当前 `classes.dex` 是易盾壳，只有 30 个类。改它不会影响运行时加载的业务 dex。

```text
直接删广告 SDK 的 manifest 组件或 so
```

可能让壳或 SDK 初始化崩溃；而且 manifest 里 54 个 exported 组件和大量 service 互相依赖，删一个可能连带主流程。

## 验证记录模板

每次补丁至少记录：

```text
日期:
应用版本:
设备 / 系统:
注入方式: Frida / LSPosed
目标类.方法:
模式: observe / block
冷启动结果:
首页结果:
跑步记录页结果:
我的页面结果:
崩溃日志:
```

## LSPosed 模块

暂不提供可编译模块。先把 Frida 原型跑通，确认方法签名与副作用，再固化成 Xposed 模块。模块骨架应放在 `patches/lsposed/`，并且默认只观察、不阻断。

