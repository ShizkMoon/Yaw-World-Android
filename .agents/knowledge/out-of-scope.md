---
name: out-of-scope
description: 明确不做清单：去广告、改原 app、假数据代跑、未授权写操作、桌面端、刷跑绕风控
updated: 2026-12-01
---

# 明确不做（范围红线）

| 不做 | 原因 |
| --- | --- |
| **去广告** | 已退出交付范围；frida 脚本与重打包脚本已随范围退出删除（[[deleted-things]]） |
| **改原 app**（重打包/改壳/改 smali） | 业务 dex 加密改壳无意义；重签触发完整性校验（[[unpack-failed-routes]]） |
| **上传假数据**（伪造轨迹/代跑/模拟定位上传） | 会污染协议分析和账号风控；客户端的定位模块只读。模拟页的「生成」是提前生成一条轨迹、用户确认后才上传，与静默伪造不同（[[record-generate-upload]]） |
| **任何写操作的未授权实测** | `choose/class`、`cancel/class`、`calendar/add`、`university/campusid` 在拿到明确授权前一条都不发（[[api-endpoint-contracts]]） |
| **桌面端**（Flutter desktop / Tauri） | 不是终点的一部分；跨端路线见 [[core-abi-surface]]（iOS/鸿蒙走自建签名服务） |
| **批量账号 / 刷跑 / 绕过赛事风控** | 与「协议分析 + 极简客户端」无关，且直接伤害真实用户 |

设计层面被否掉的方案（工程取舍）不要重新提，见工作区根 `.agents/memory/` 决策日志（2026-11-23、2026-11-24、2026-11-28）。
