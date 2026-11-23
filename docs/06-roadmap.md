# 路线图：当前真实进度与剩余工作

日期：2026-10-30，2026-11-22 修订（客户端版本号、单测基线、写操作状态；归档文档路径）。本文只写**有证据的现状**和**还没做的事**，每条都指到文档或 findings。
不写「已完成全部」，也不写没有验收标准的计划。

终点只有两个：

1. 对原 app（`com.zjwh.android_wh_physicalfitness` 7.3.93 / 407）的全方位逆向与各端点契约；
2. 一个第三方原生 MD3 极简客户端：校园定点跑（点位、时长、距离）+ 老师绑定（记录成绩）+ 个人信息读取。

---

## 一、已交付

### 逆向基础

| 项 | 现状 | 证据 |
| --- | --- | --- |
| 加固识别与脱壳 | 业务 dex 8,958,176 B / 8,838 class_defs、易盾 SDK dex 9,690,004 B，adler32 均通过；壳把 `dex\n` 头前 4 字节抹掉，需补回 | `docs/12` |
| entity 包恢复 | 壳按阶段下发两份互不重叠的 dex 镜像（交集为 0），两块都 carve 到，补出 `entity` 502 个类 | `docs/23`、`analysis/findings/2026-10-30-entity-recovery.md` |
| 脱壳失败路线归档 | ARM64 AVD / qemu / emulator 三条路全部走不通，已写明失败点，避免重复踩 | `docs/archive/08-blackdex-android13.md`、`docs/archive/09-arm64-avd.md`、`docs/archive/10-unpack-environment.md` |

### 逆向分析

| 项 | 现状 | 证据 |
| --- | --- | --- |
| Android 业务层 | 七层摊平：4 个拦截器固定顺序、`ApiCryptoPolicy` 兜底死逻辑、错误码映射、两套请求头、Root 检测 6 项、GeeTest 三条触发路径、登录 6 分支状态机、token 落 `share_date` | `docs/20` |
| native / 三方库 | 三个 `.so` 的角色边界划清；`getSecretKey(5)` 常量与解码路径确认；易盾白盒放行条件确认 | `docs/21`、`docs/15`、`docs/13` |
| Flutter AOT | 1103 个 asm（应用代码 218 个）；确认 Dart 侧无登录/选课/选老师；跑步只有记录列表与单条详情 | `docs/09-dart-aot-api-map.md` |
| 登录契约 | `POST /api/v70100/login` 全字段、`uuid` 的复用关系、`11307`/`10003` 两类失败的成因 | `docs/14` |
| 滑块 | 原生拖动方案跑通，真机 17/17；真实账号闭环 `geevalidate 200 → login 200 → student/get/class 200` | `docs/18`、`analysis/findings/2026-10-30-geetest.md` |
| 定位与跑步校验 | 只有高德 AMap、GCJ-02、无手写坐标公式、模拟定位照收不丢、客户端硬门槛与逐点状态机全部还原 | `docs/17` |
| 定点跑会话 | 起跑→取点→判定→结束→上传全链路；`sign` 可离线算；`isValidPoint` 是加权打分 > 65；轨迹只在 OBS `run_data` | `docs/25` |
| 坐标系订正 | 取点响应里的 `lon/lat` **不是** WGS-84：257 点实测为常数偏移 ~962 m（BD-09 量级、无旋转项），WGS 假设被证否（转换后偏 1289 m）；客户端兜底改走 BD-09 逆变换 | `analysis/findings/2026-10-30-coordinate-pair-glon-lat.md`、`docs/24` §3.4.7 |
| 老师绑定 | 两条写接口的方法/路径/参数形态钉死；`cancel/class` 无参无 body；`choose/class` 的 body 字段名静态不可恢复 | `docs/26` |

### 端点契约

| 项 | 现状 | 证据 |
| --- | --- | --- |
| 机器可读清单 | 89 条端点，按服务端证据轴分级：10 confirmed / 72 static / 3 routed / 0 unconfirmed / 2 absent / 2 business-error（数自 catalog，日期 2026-10-30） | `analysis/api/endpoint-catalog.json` |
| 实现者手册 | 去重后 114 条路径，10 条 confirmed 带真实响应与单位修正 | `docs/24`、`analysis/findings/2026-10-30-live-probe.md` |
| 探针 | `EndpointProbe` 已随阶段 3 的客户端薄壳化删除（它自带一份与 core 分叉的拦截器栈）；重采改走 core 的行加 runner 的 dump | `docs/16` §1.6、`analysis/api/probe-out/` |

### 客户端

| 项 | 现状 | 证据 |
| --- | --- | --- |
| 三个页面 | 跑步 / 记录 / 我的三栏，MD3，无广告统计推送社交，地图 MapLibre + 离线底图；老师绑定在「我的」下的二级页 | `client/`、`docs/22` |
| 真机 Live 验收 | 冷启动自动登录成功；「老师」页 36 张卡片与 `GET api/v69/student/get/class` 逐条对齐；「我的」页昵称/学院/校区/年级/教师门数全部与接口一致 | `analysis/findings/2026-10-30-client-live-e2e.md` |
| 缺陷修复 | live 验收暴露的 7 个问题 + 冒烟两轮的问题已修；单测基线 835 项（2026-11-19 `testDebugUnitTest` 实跑，其中 `LocationSamplingIntervalTest` 需本机 jadx 源码） | `analysis/findings/2026-10-30-client-live-e2e-fixes.md`、`analysis/findings/2026-10-30-client-smoke-round2-fixes.md` |

---

## 二、进行中

| 项 | 卡在哪 | 下一步 | 证据 |
| --- | --- | --- | --- |
| ~~定点跑在线上「取不到点」~~ **已定论** | 两条路都堵死：`destinationRun/points` 带真 token + 真 `sign` 仍 **404（`absent`）**；`runModePolicy` 线上 `runMode 0–9` 只回 `policy ∈ {0,1}`、`runAreaModels` 恒 `null`，**不下发 `policy=2`**。(a) 成立、(b) 否定 | 无客户端侧动作；若换学校账号仍观测不到 `policy=2`，可当作「服务端整体不下发」。剩余开放点见 `TODO(待确认)`：本账号观测不到 ≠ 全局下线 | `analysis/findings/2026-10-30-run-points-probe-authed.md` §B.2/§C.2/§D |
| ~~`v560/get/{key}/distance/{distance}` 的 10137~~ **已定论** | 10137 的**唯一变量是 `sign`**（且 sign 与 path 绑定）；真 `sign` → 200/10000 返回 5 个点。`runAreaId` 取 `-1`/`0`、`uuid=""`、`runec=""` 都不影响 | 无需跑步会话；`sign` 离线可算。`endpoint-catalog` 该条保持 `business-error`（真实样本里仍见过 10137） | `analysis/findings/2026-10-30-run-points-probe-authed.md` §B.2/§C.1/§E |
| 登录会话窗口 | 单设备登录保护：反复冷启动会撞 `10121 此账号已在其他设备登录`，冷却约一小时 | 登录只在必要时发一次；`autologin.json` 改名代替 `pm clear` | `analysis/findings/2026-10-30-run-points-probe.md` §1.1 |
| 「我的」页剩余缺陷 | 学号位显示的是手机号、姓名/uid 无处展示 | 见 live 验收 §7；本轮只记录未改 | `analysis/findings/2026-10-30-client-live-e2e.md` §7 |

---

## 三、待做

| # | 事项 | 验收标准 | 依赖 |
| --- | --- | --- | --- |
| 1 | ~~带真实会话完成 `distance/{distance}` 一轮判定~~ **已完成（2026-10-30 09:30）** | 10137 的唯一成因已定位为 `sign`（与 path 绑定），真实 `sign` 下 200/10000 返回 5 个点 | 无 |
| 2 | ~~定点跑取点的正确路由~~ **已定论：线上没有这条路由** | 客户端 `type=3` → `destinationRun/points` 带鉴权仍 404；定点跑在本服务端做不了。`{roomId}/get/five/points` 是另一回事（房间赛，App 内死代码） | 无（等外部） |
| 3 | `choose/class` body 字段名 | 用 Frida hook `CommonEncryptionInterceptor` 的「加密前 body」日志或 `CommonApiManager` 入参，拿到明文 JSON | 真机 + 用户自己点一次选课 |
| 4 | ~~写操作的实际回执~~ **已完成（2026-11-18）** | `save/record` 在 runner 上跑通：`error=10000`、`rrid=1368712352`（`docs/30`）；`choose/class`、`cancel/class` 仍只有静态契约，见第 3 条 | 无（`choose/class` 仍等真机那次点击） |
| 5 | `message/allUnreadNum` 跨域 | 得先有个带 host 覆盖的探针：`EndpointProbe` 已删，现在要给 core 的端点表加一行再跑 `campus_api_call`，`session.server` 指到 discovery 域（`core/src/session.rs:111` 的 `base_url` 就认这个字段） | 客户端改动 |
| 6 | 客户端跑步功能接真实接口 | 定点跑全链路在真机上跑通，且不伪造轨迹、不代跑 | 1、2 |
| 7 | 端点 catalog 的 `static` 72 条收敛 | 按优先级逐条路由探测，把能验的降级/升级 | 会话窗口 |
| 8 | 会话恢复流程固化 | 一份 runbook：怎么在不撞设备保护的前提下恢复登录 | 已散落在 findings，待成文 |

---

## 四、明确不做

| 不做 | 原因 |
| --- | --- |
| **去广告** | 已退出交付范围。`docs/archive/02-ad-inventory.md`、`docs/archive/03-ad-architecture.md`、`docs/archive/05-patch-strategies.md`、`docs/archive/11-ad-removal-plan.md` 与 `tools/frida/block-ads.js` 只作历史归档，不再维护 |
| **改原 app**（重打包 / 改壳 / 改 smali） | 业务 dex 加密，改壳无意义；重签会触发完整性校验（`docs/archive/05-patch-strategies.md`） |
| **上传假数据**（伪造轨迹 / 代跑 / 模拟定位上传） | 会污染协议分析和账号风控；客户端的定位模块只读（`docs/17`、`docs/22` §3） |
| **任何写操作的未授权实测** | `choose/class`、`cancel/class` 及其它写接口在拿到明确授权前一条都不发（`docs/24` §0、`docs/26`） |
| **桌面端**（Flutter desktop / Tauri） | 不是终点的一部分，暂不考虑 |
| **批量账号 / 刷跑 / 绕过赛事风控** | 与「协议分析 + 极简客户端」无关，且直接伤害真实用户 |
