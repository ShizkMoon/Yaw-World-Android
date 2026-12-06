---
name: track-humanlike-roadmap
description: 轨迹拟真远期 TODO：第一批的脏 GPS/步频贴速度/停顿已由 sim 生理模型整体替代（2026-12-05 生成链换 simRun），余下疲劳细化/路线物理/长度误差比例制
updated: 2026-12-06
---

# 生成轨迹拟真化按三批推进（远期 TODO）

与仓库主定下的方向：生成的轨迹要更像真人跑出来的。排序标准是**不新增跨语言字段、改动小、收益大**。每一批动手前先看本文与 knowledge 里的官方行为证据（[[collect-engine]]、[[run-session-contract]]）。

**2026-12-05 现状**：生成链已整体换成 sim crate（`NativeSimulator.simRun`，见 [[record-generate-upload]]）。第一批的「步频贴住速度」「停顿（打卡点驻足、起步 ramp）」「疲劳（配速随里程变差）」由 sim 的生理模型（STRIDE_TABLE 步幅表 + 耐力池 + AR(1) 漂移）**整体替代**——旧的 `track.rs` 生成器与 Kotlin `TrackFabricator` 兜底已删。本路线图的远期方向转为**对 sim 的输出**做精修：

## 仍有效的方向（针对 sim）

1. **脏 GPS 波动分布**：`bdG`/`locType`/`state` 由 core `report/rows.rs` 派生；sim 采样层的 sats 档已有 3..6 波动，剩余 TODO 是让幅度与分布更贴近官方 `isValidPoint > 65` 打分门的真实反馈。
2. **疲劳细化**：sim 已有耐力池与配速漂移，可对照 103 条真机记录（`.scratch/history-export/`）核对长距离段（>10 km）的掉速曲线形状。
3. **路线物理**：弯道减速、跑道内外道周长差（每外道一圈约 +7 m）、坡度对配速的影响——sim 已有跑道加成，坡度未建模（路网海拔属性缺，见工作区 TODO 的海拔回填条目）。
4. **长度误差改比例制**：sim 的 mileage-target 语义下，实际距离与目标的偏差形态对照真机核一遍。

## 被否掉的

- **为拟真新增跨语言契约字段**（随机 salt、脏 GPS 开关之类）：core 的边界是线上字节归 core，为拟真需求改契约不划算。全部在现有字段的取值范围内做。
- **把配速做成完全恒定**：服务器的检查只卡总量，逐秒配速是装饰性的；恒定反而比有快有慢更假。
