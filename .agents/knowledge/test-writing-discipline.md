---
name: test-writing-discipline
description: 测试写作纪律：禁用 Mock 库、手写替身如何命名、coroutine ticker 不能 advanceUntilIdle 排空、协程测试只用 runCurrent、JUnit 参数化时机
updated: 2026-12-11
---

# 测试写作纪律

## 禁用 Mock 库

单元测试禁用 MockK、Mockito、MockWebServer 等 Mock 库，统一采用集成测试模式（允许启动辅助服务）。替代做法按层选择：

- 协议核心（ywp）：不引 Mock 库，`HttpClient` trait 的自实现替身（`MockClient`）继续用——它是手写测试代码，Mock 库禁止的是行为注入框架。
- JVM 测试（ywa）：手写 Fake/Scripted 类（`FakeGateway`、`FakeLocationSource`、`FakeCollectorEngine`、`ScriptedApi`）继续用，逐端点显式覆写，未覆写的端点抛异常而不是静默应答。
- 设备可用的联调用 androidTest 或模拟器集成测试验证真链路，参见 [[emulator-debugging]]。

「mock」作为业务术语的场合（`isMock` 字段、`REJECTION_MOCK` 原因码、官方 `setMockEnable`、Android `isFromMockProvider`）是协议契约与系统 API 原名，不在此限，保持原样。

## 协程测试：ticker 不能被 `advanceUntilIdle()` 排空

`while(isActive){delay(200)}` 的 ticker 循环在虚拟时间下永远追不上 `advanceUntilIdle()` 的推进，虚拟时间死循环。RUNNING 这类长驻阶段只用 `runCurrent()`，收口后再 `advanceUntilIdle()`。

## 测试断言要证明自己有效

临时撤掉被测的守卫（如 `refreshZone()` 的 RUNNING/PAUSED 闸门）重跑，测试立刻变红，才算断言真的有效——测试绿了不代表它测的就是那件事。

## 环境差异写进结论

`cargo test` 的结论要写明哪台机器、哪个工具链目标（见 [[cargo-toolchain]]）；位级用例的判据只在特定 C 运行时上成立。JVM 测试打桌面 DLL 时 DLL 必须带 `--features jni-bridge`（见 [[client-build-constraints]]）。
