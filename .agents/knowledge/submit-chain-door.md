---
name: submit-chain-door
description: 四步上传编排已收进 core 的 NativeSession.submitChain 门（Draft→stamp→submit_with 一体：gmttime 校时→OBS 票据→OBS PUT→save/record，validTime 上传时重判、start=提交时刻−总用时、last-hour 回落都在门内；obsTicket 的 data 可能双层 JSON 编码，parse_ticket 解两层）；Kotlin 只留时钟预检、结果映射与 UPLOAD-TRACE；建包门 RunContext.rules 快照对象十值一交，键名与 RunPolicy 对齐；门在 ywa 有注入点 chainDoor 供 JVM 单测
updated: 2026-12-12
---

# 提交链门（NativeSession.submitChain）与规则快照

## 提交链门

2026-12-12 起（ywp d61ed52 + ywa c5518ad），四步上传编排（gmttime 校时 → OBS 票据 → OBS PUT → save/record，含 10304=已重复、验签失败等分支）在 core 一处实现：`yaw-world-protocol/src/session/submit.rs` 的 Draft → `stamp()` → `submit_with`，经 `ffi/session.rs::submit_chain_json` 暴露为 JNI `NativeSession.submitChain(requestJson)`。

- 请求形状：`{"session":<会话文档>,"draft":<Draft>,"validTime":[["HH:mm:ss","HH:mm:ss"],…]}`。Draft = `{"input":<reportInput 深拷贝 + salt5 + rrid>,"now_millis","duration_seconds","fallback_seed","window"?,"fixed_clocks"?}`——salt5/rrid 在 input 对象内，时钟字段是 snake_case。
- span 按 `ValidWindow::of_day(now_millis,…)` 解析到北京日；anchor 落入的 span 优先，无命中取最宽。
- `start = now − duration_seconds`；anchor 落窗尾之外时以 splitmix64(fallback_seed) 抽 `[end−1h, end]`（record-time-semantics 的「上传时重判」一环在此生效）。
- 拒绝回 `{"refusal":"…"}`；成功回 `{"steps":[{state:accepted|stopped|failed,result|reason}…],"packet":{body,envelope,objectKey,signature},"startMillis","stopMillis"}`，steps 数随分支可少于 4。step 序号 0=time、1=ticket、2=put、3=save。
- **obsTicket 的 `data` 可能双层 JSON 编码**（2026-12-12 真机实测：`data` 是字符串，内容又是一层 JSON `"{\"signedUrl\":…}"`）。`submit.rs::parse_ticket` 对字符串值再解一层（内层是对象则采用，否则按裸 URL 处理）；只解一层会把带引号转义的文本整个当 URL 交给 ureq，报 `invalid uri character`。
- **Kotlin 侧只剩三件事**（`RunUploadRepository`）：时钟预检（serverTime 与本机差 >5 分钟阻断，官方语义；serverTime 拿不到时跳过预检仍进门）、结果映射（Uploaded/Refused/Failed）、UPLOAD-TRACE 行。无 Kotlin 回落编排——core 不可用整次失败。

## 门注入点

`RunUploadRepository.chainDoor`（`internal var`，同 `SavedRunPackets.door` 口径）与 `SimulatorUpload` 的同款注入：JVM 单测塞脚本化应答，wire 顺序与分支语义由 ywp `session/submit.rs` 的 cargo 测试钉住，Kotlin 侧只测映射与 trace。

## 建包门的规则快照（RunContext.rules）

2026-12-12 起（ywp 28b4820 + ywa 4f20038），`savedRunPacket` 请求的 context 增加可选 `rules` 对象（`RunRuleSnapshot`）：`selDistance/policy/selMinRunTimeSeconds/timeInterval/unqualifiedRate/stepBottom/intervalStepModel/speedStandard/speedTop/stepTop` 十键。铸造分支逐键「快照赢于标量、缺键回退」——旧调用方只发标量的 wire 形状不变。

ywa 侧唯一映射点是 `RunPolicy.ruleSnapshot()`（起跑时事实）与 `RunUploadSnapshot.ruleSnapshot()`（落盘快照，重试引用跑步当时规则）两个扩展，`UploadContext.ruleSnapshot` 整对象一交，`SavedRunPackets.contextJson` 一次 `add("rules",…)`。跑步页 `RunLaunch` 的 8 个标量仍在：轨迹引擎（分段、打卡、minDistance 请求）直接读它们，与上传结算用途不同。

## 版本常量联动

改了 ywp `src/` 必须重编两份产物并同步常量（见 [[core-artifact-contract]]）：2026-12-12 后的串是 core `0.1.0+bb4b6ada4321`、simulator `0.1.0+1d27425d3772`。**debug DLL/SO 编译必须带 `--features jni-bridge`**——`cargo test` 不带 feature 会把 target/debug 的产物覆盖成无 `Java_` 符号的版本，随后 ywa 的 JVM 测试爆 `UnsatisfiedLinkError: no protocol in java.library.path`（protocol）、`NativeSimulator.simRecord`（simulator）或单个符号缺失如 `NativeData.schoolKey`，不容易联想到 feature；带 feature 重编即恢复（[[client-build-constraints]] 的对应行同步过）。
