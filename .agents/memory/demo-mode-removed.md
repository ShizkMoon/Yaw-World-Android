---
name: demo-mode-removed
description: 演示模式已整体删除；空参数包拒绝启动
created: 2026-11-24
reviewed: 2026-11-24
---

# 演示模式已整体删除（2026-11-24）

客户端只有 **Live 一条渠道**。仓库主 `ShizkMoon` 授权删除演示模式，当天完成。

## 删了什么

| 类别 | 内容 |
| --- | --- |
| 实现类 | `DemoAuthRepository`、`DemoRunRepository`、`DemoTeacherRepository`、`DemoProfileRepository`、`DemoRunFenceRepository`、`DemoRunPolicyRepository`、`DemoCheckpointRepository` |
| 资产读取 | `AssetCampusZoneRepository`、`CampusZoneParser`、`assets/campus-zones.json` |
| 模式开关 | `AppContainer.isLive` 及其在所有 UI 上的分支（登录页徽标/按钮文案/`demo_login` 标签、我的页退出对话框、Profile 加载分支） |
| 登录入口 | `AuthViewModel.enterDemo()`、`LoginScreen.onDemoLogin` |
| 测试 | `CampusZoneParserTest`（9 例）、`MainFlowTest` 与 `TransitionMotionTest`（9 个 instrumentation 用例，全建在 `demo_login` 上） |

## 为什么

演示模式把「个人信息 / 校内路网 / 上传队列」三样都留成 `null`，看起来像三个独立的 bug，实际是同一个原因。2026-11-24 有人报了这三个"功能没了"，排查后发现看的是 demo 包——这正是一个模式存在两套真相的代价。

## 空参数现在会拒绝启动

`BuildConfig.SPORTS_WORLD_API_BASE_URL` 为空时，`AppContainer` 的 `init` 直接 `check` 失败。宁可不能启动，也不要录一场永远送不出去的跑。

**这意味着构建必须带 `-PSPORTS_WORLD_API_BASE_URL=https://run.gxapp.iydsj.com`**，不带参数的包一装就崩。

## 代价：9 个 instrumentation 用例没了

`MainFlowTest`（两栏外壳、老师绑定、完整跑步周期）与 `TransitionMotionTest`（转场动画）整个建立在 `demo_login` 点击之上。演示模式删了，登录入口只剩真实账号 + 网络，instrumentation 测试不该依赖那个。

**当前没有自动化替代品**，那些路径靠真机联调。要恢复得先解决「Live 登录需要真账号与网络」——例如给测试注入一个假 `AuthRepository`，而不是重新引入 demo 模式。这是待办，不是已完成的事。

## 还留着的 `DEMO` 字样（不是漏网）

- `RunOrigin.DEMO`：**记录来源枚举**，标记"这条记录只在本机、没上传过"。与演示模式无关，别删。
- 测试里的 `DemoPoints`：假 `CheckpointRepository`，测试替身。

相关：[[core-is-a-library-not-a-server]]、[[no-run-history-screen]]、[[emulator-live-mode-manual-login]]
