# 归档文档

归档日期 2026-11-22。这里的东西不再维护，也不随架构变化更新。保留的理由只有两个：里面的证据还查得到，或者失败点值得别人少踩一次。现行结论看 `docs/` 下的文档，冲突时以现行文档为准。

| 文件 | 归档日期 | 原因 |
| --- | --- | --- |
| `02-ad-inventory.md` | 2026-11-22 | 去广告研究已退出交付范围（`docs/06` §四、`docs/20` §8）；广告 SDK 与组件计数留作历史证据 |
| `03-ad-architecture.md` | 2026-11-22 | 同上。聚合层类名链是推断，从未验证到方法体 |
| `05-patch-strategies.md` | 2026-11-22 | 去广告路线取舍，已退出范围 |
| `11-ad-removal-plan.md` | 2026-11-22 | 去广告 Hook 计划，已退出范围 |
| `04-api-and-third-party-client.md` | 2026-11-22 | 被 `docs/24-api-reference.md` 取代；当时提的「第一版功能」也被 `docs/22-client-minimal.md` 与 `client/` 取代 |
| `08-blackdex-android13.md` | 2026-11-22 | 脱壳失败路线：BlackDex v3.2 在 API 33 上的五处修补，最终脱壳走 Windows + unidbg，没用 BlackDex |
| `09-arm64-avd.md` | 2026-11-22 | 脱壳失败路线：x86_64 主机上跑 ARM64 AVD 的三种做法都走不通 |
| `10-unpack-environment.md` | 2026-11-22 | 脱壳失败路线：qemu / emulator 三条 ARM64 路线全部失败 |
| `28-windows-port-plan.md` | 2026-11-22 | 路线已执行：Phase A 的 apk 在库、Phase C 的 `tools/unidbg` 可用、Phase D 落到 Rust（`core/`）+ Android 宿主；Wear OS / RTOS 手表现在一行代码都没有。内容并入 `docs/28-core-and-runner-architecture.md` |
| `29-phase-d-architecture.md` | 2026-11-22 | 技术决策（官方 `.so` + 授权 PNG、`SignerBackend` 抽象）并入 `docs/28-core-and-runner-architecture.md`。原文的架构块把 runner 写成 Kotlin，实际是 Java，类名也对不上 |
| `31-oem-adaptive-design.md` | 2026-11-22 | OEM 皮肤层被 commit `fe50305` 整体删除（`OemStyle.kt`、`CampusStyle.kt`、`FloatingNavBar`、`floatingSurface` 等），文档描述的层已经不存在 |
| `32-ui-audit.md` | 2026-11-22 | P0 全部关闭：P0-01/02/03 已修，P0-04 随 `FloatingNavBar` 删除作废。文中的符号引用（`CampusStyle`、`Hairline` 等）已从代码里删掉 |
| `33-release-notes-0.2.0-draft.md` | 2026-11-24 | 0.2.0 发布说明草稿，原在 `.design/`；正式版见 `client/docs/2026-10-31-release.md`。`.design/` 已并入 `.agents/design/` |

`28`、`29` 两篇仍有效，只是被合并了：Windows 移植计划与 Phase D 决策现在写在 `docs/28-core-and-runner-architecture.md` 一篇里，含四层结构和 runner 的真实类布局。原件按原样留在这里，方便对照当时的写法。
