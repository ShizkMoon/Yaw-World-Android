---
name: test-writing-discipline
description: 测试写作纪律：coroutine ticker 不能 advanceUntilIdle 排空、协程测试只用 runCurrent、JUnit 参数化时机
updated: 2026-11-26
---

# 测试写作纪律

## 协程测试：ticker 不能被 `advanceUntilIdle()` 排空

`while(isActive){delay(200)}` 的 ticker 循环在虚拟时间下永远追不上 `advanceUntilIdle()` 的推进，虚拟时间死循环。RUNNING 这类长驻阶段只用 `runCurrent()`，收口后再 `advanceUntilIdle()`。

## 测试断言要证明自己有效

临时撤掉被测的守卫（如 `refreshZone()` 的 RUNNING/PAUSED 闸门）重跑，测试立刻变红，才算断言真的有效——测试绿了不代表它测的就是那件事。

## 环境差异写进结论

`cargo test` 的结论要写明哪台机器、哪个工具链目标（见 [[cargo-toolchain]]）；位级用例的判据只在特定 C 运行时上成立。JVM 测试打桌面 DLL 时 DLL 必须带 `--features jni-bridge`（见 [[client-build-constraints]]）。
