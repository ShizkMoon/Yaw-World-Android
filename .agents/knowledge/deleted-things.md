---
name: deleted-things
description: 已删除的东西清单：底图链、CampusMap、演示模式、OEM 皮肤层、genRunTrack/TrackFabricator、campus-nav 清单链、归档目录、逆向工具、地图规划路线图层、深色配色方案、道路的 random_exclude 标记与自行随机取点、地图相机自动跟随、跑步会话事件提示——旧文档提到别照着恢复
updated: 2026-12-20
---

# 已删除的东西（旧文档提到别照着恢复）

## 底图整条链（2026-11-25 删）

客户端地图的数据来源只有两个：**服务端跑圈**（围栏 / 打卡点 / 轨迹）与 **校内路网 overlay**（现走 `yaw-world-school-modules` 的 mod 文件，见 [[school-roads-manifest]]）。已删：内置 `assets/campus-roads.json`、Overpass 远程底图整条链（core 的 `source::overpass`、`campus_source_overpass` FFI、`sourceOverpass` JNI、`Budgets.overpass` 90 s）、两份 Overpass 测试语料、`CampusRoads` 本体、`CampusBasemap*` 四件套、`RemoteCampusBasemapRepository`、`RunRoadsCoordinator`（路网 latch 内联进 `RunViewModel`，它只剩这一件事）。campus frame 提取为独立 `GeoFrame`（`data/geo/GeoFrame.kt`）。

**为什么**：内置底图对应一所虚拟校（虚构名「江城大学·东湖校区」，几何落点杭州），对实际开发没有服务对象（用户与仓库主都是 GDPU 学生，开发围绕自己的学校）；「跟随账号校区」的 Overpass 远程底图在单校场景下没有第二个消费者。两条底图链 + 概念护栏（`basemapFor` 跨校区拒画）+ ODbL 署名，维护成本全在为不存在的行为付费。当时被否掉的选项：只删 Overpass 留内置资产（虚拟校资产无用，留着就是下一个被排查对象）；保留 `CampusRoads` 类只删数据（除 Frame/sameCampus 外全部成员唯一用途就是底图，留空壳不如删净）；保留 OSM 署名徽章（ODbL 义务来自 OSM 几何，几何没了署名也没了）。

`CampusRoads.Frame` / `sameCampus` / `SAME_CAMPUS_METERS` 不是底图专用：围栏缓存判「同一校区」、`SchoolRoads` 带自己的 frame、`RunMapView` 相机兜底都靠它，所以提取成了 `GeoFrame`。

底图缓存的残迹（2026-12-06 清）：文件缓存的键规则只剩校名摘要一种（`KeyPolicy` 的 `digest`）。一并删除：Kotlin `KeyPolicy.Slug`、core `cache::frame_key`（坐标框键）与 `cache::milli`、core `geocode::cache_key`（逆地理缓存键，无调用方，且只在 slug 规则下成立）。`"slug"` 标签自此被 core 拒绝（`unknown policy`）。逆地理在客户端每次上传现算，不缓存。

## `CampusMap` 手绘 Canvas 地图（2026-11-23 删，被 MapLibre 取代）

支撑它的 `MapProjection.kt`（154 行）加测试（116 行）、`SchoolRoads.isEmpty`、`OfflineMapStyle.basemapFor` 里一段恒为 false 的分支一并删除。

## 演示模式（2026-11-24 删）

客户端只有 Live 一条渠道。已删：七个 `Demo*Repository`、`AssetCampusZoneRepository`、`CampusZoneParser`、`assets/campus-zones.json`、`AppContainer.isLive` 及全部 UI 分支、`AuthViewModel.enterDemo()`、`LoginScreen.onDemoLogin`、`CampusZoneParserTest`（9 例）、`MainFlowTest` 与 `TransitionMotionTest`（9 个 instrumentation 用例，全建在 `demo_login` 上，**当前没有自动化替代品**，那些路径靠真机联调；要恢复得先给测试注入假 `AuthRepository`，而不是重新引入 demo 模式）。还留着的 `DEMO` 字样不是漏网：`RunOrigin.DEMO` 是记录来源枚举，测试里的 `DemoPoints` 是测试替身。

## OEM 皮肤层（2026-11-25 删）

见 [[client-architecture]]。

## tools/ 废弃档工具（2026-11-27 删）

按「服务对象已删或方向退出范围即删」清理，结论保留在各知识条目：`frida/` 四个脚本与 `build-patched.sh`（去广告路线，脚本自身就警告重打包不可用）、`osm/campus-roads.py`（产物随底图删除，[[deleted-things]] 本篇底图节）、`qemu-boot-attempt.sh` 与 `ndkfix/`（脱壳环境攻关遗留，[[unpack-failed-routes]]）、`secprobe/` 整个 Gradle 工程（私有素材被 gitignore，无可运行素材）、`dexdump/scanner.go`（被 `memdump/main.go` 覆盖）、`TryDec.java` / `RsaBlock.java`（一次性实验，结论在 [[api-contract-basics]] / [[native-so-boundaries]]）、`apksig-embed/` 五个实验脚本（二分攻关结论在 [[netease-licence]]，只留 `make_license_apk.py`）。`tools-guide` 技能随之删除——分类问题随废弃档清空而消失，工具用法看各脚本头注释与 knowledge。2026-11-28 二批：逆向工具整体退役（unpack/scan/verify/env-check/dump-dex/scan-anon/memdump/dexparse/verify-k-wrap/verify-dump/make-license/apksig-embed/build-with-sdk），geetest 的 6 个一次性探针与原型（probe-load/probe2/probe_dump/dom_dump/cv_exp/proto_cv/proto_cv2/png/crop）、孤儿 fixture `published-campus.map.json`；用户拍板「逆向过程产物与逆向工具不入库」，逆向结果照常进 knowledge。同日追加：`tools/unidbg/` 三件套（最后的 Java 源码）与 `assets/nedig.properties`（官方原样带入的网易加密配置，零代码引用）一并退役；`tools/kdf-vectors.txt`（62 条 KDF 向量，唯一消费方是 `crypto.rs` 的重放测试）与该测试一并删除——用户就此钉下规则：APP 实际运行用不上的就删。同日晚间：`tools/geetest/`（ego-browser + CDP 桌面滑块求解）与 e2e 的密码登录链（`login` 子命令的 checkGeeUse/geevalidate 编排、`--gee`、退出码 2、`login-attempt.json`、`Secrets` 凭据）一并删除——会话改为从模拟器 debug 包导入，滑块由 app 自己过，桌面求解失去唯一消费方。

## e2e 验证 CLI（2026-11-28 删）

原名 runner 的 core 验证 CLI（`yaw-world-protocol/src/bin/e2e/` + `harness/` 编排，2026-11-27 Rust 化、同日更名）于 2026-11-28 整体退役：用户评估后拍板删除——联网全链验证改走模拟器手测，编排行数省不掉只能选语言与位置，而 core 的 FFI 面不提供「一次完整跑」入口。连带处理：import-session 技能精简为 `extract-session` 纯提取版（提取能力保留供 `.scratch/` 草稿验证，用户追加拍板）、`e2e/` 运行时目录与 gitignore 规则删除、`e2e-cli.md` 知识条目删除（CLI 使用契约随工具消失；fetch-points 四调用顺序、上传时序等协议事实本就在 [[run-session-contract]] 与 [[record-generate-upload]]）。删除前基线 311 项测试（lib 296 + e2e bin 7 + api_pipeline 8），删除后 304 项全绿。同批按「core 只留通用且最精简的功能」定调删除 `yaw-world-protocol/src/bin/test_encrypt.rs`（17 行信封手测实验 bin）与整个 `src/bin/`——core 不再有 Windows 侧手工实验工具。

## 归档目录

仓库不保留 `archive/` 类目录（`docs/` 与 `app/docs/` 已于 2026-11-26 整体删除，历史 archive 亦然）。`.gitignore` 的 `**/archive/` 规则钉住，别再加回来。归档文档的结论已吸收进记忆 / 知识库后删除原文件。

## 重构删除的死代码（2026-11-23，约 500 行）

联调现场（`.w/` 29 个文件含真实围栏坐标与打卡点名、`tools/.pair.json`、`tools/.fp*.out|err` 含真实 token）、资产真实地名（`campus-roads.json` 107 个 OSM 名称清空成虚构演示校名）、死代码（`MapProjection.kt` 整份、`CampusRoads` 七个零调用成员、`core/test_encrypt.rs`（该文件现随 yaw-world-core 的 protocol crate））。

## 生成链旧实现（2026-12-05 删，换 sim）

`NativeCore.genRunTrack` external 声明（core 侧符号随 `b7afc95` 退役）、Kotlin 兜底 `TrackFabricator` 整份、配速/步频/开始时间三滑杆与 `offsetMinutes`/`reroll` 旧语义、`SchoolRoadsCatalog`/`SchoolRoadsSource`（campus-nav 清单解析，宿主仓库已删）、`NativeCore.sourceCatalog`/`schoolCatalog` 两个 FFI 入口的 Kotlin 声明与 androidTest 断言。替代品见 [[record-generate-upload]] 与 [[school-roads-manifest]]。

## core 里的 simulator 转接（2026-12-06 删，生成器改由自己的 `.so` 提供）

`NativeCore.simRun` 的 Kotlin 声明，以及 yaw-world-protocol 仓库里对 simulator 的路径依赖、`ffi.rs` 的 `sim_run_json`/`params_of`、`jni.rs` 的 `simRun` 导出。入口挪到 `NativeSim.simRun`（`libsimulator.so`），见 [[core-artifact-contract]] 与 [[record-generate-upload]]。

## 地图上的规划路线图层与配色的深色方案（2026-12-19 删）

规划路线（严格贴线的路径）的显示只在模拟器开发初期的桌面端需要，移动客户端不渲染。已删：`RunMapState.waypoints`、`RunMapView` 的规划线与规划点绘制及规划点序号、相机取景范围里的规划点、`MapPalette` 的 `waypointLine` / `waypointNode`；模拟页不再把起点当规划点传入。数据本身保留：`TrackFabricator.Plan.waypoints` 仍是拟真散步走的路线点。

配色固定为浅色：`DarkColors` 与 `res/values-night/` 删除，界面不再跟随系统深色模式（原深色方案下背景变黑而文字仍是深色）。色相只留主色蓝一种，且只给被读取的槽位赋值：蓝容器读 `secondaryContainer` / `onSecondaryContainer`（界面 chip、卡片、选中行与底栏指示器、Slider 等 M3 组件默认色同读这对），白表面读 `surface` / `onSurface`（界面与 `Scaffold` / `TopAppBar` 都显式传 `surface`），灰容器读 `surfaceVariant` 与 `surfaceContainerLow` 到 `surfaceContainerHighest` 四档；`primaryContainer` / `onPrimaryContainer`、`background` / `onBackground`、`surfaceContainerLowest`、`tertiary` 一族与 `secondary` / `onSecondary` 不赋值，读这些槽位拿到的是 M3 默认色，界面代码不得取用。零调用的 `StatusPill` 随之删除。设计动因见 `ui/theme/Theme.kt` 的注释与提交 `6002e91`、`434737d`、`4152f2c`。

## 道路的 `random_exclude` 标记与客户端自行随机取点（2026-12-19 删）

客户端曾沿 mod 的全部道路自己随机抽点位（模拟器开发初期的做法）。为了不把点抽到通向校门的路段，mod 给这些路段标 `random_exclude`：core 解析成 `Way.excluded`，sim 的 `random_eids` 把它们排除在可选的边之外，地图单独画成细虚线（`MapPalette.schoolGate`）。点位改由服务端下发后这套区分没有用途。

已删：core 的 `simulate`（bench 入口）、`ImmersiveSession::start` / `new_point` / `SessionRng`、`CampusMap` 的 `random_road_point` / `random_road_point_seeded` / `random_eids` / `random_total_m`、`Way.excluded` 与只为读这个标记存在的 `gson_boolean`；`sim_cli` 的 `--points` 改为必填。客户端的 `Way.excluded` 与 `schoolGate`。

保留：记录的 `seed`，它同时决定散步游走、配速与回程终点站，两端客户端都在传；`random_finish_station` 抽的是记录在哪一站结束，与点位无关。旧 mod 里的 `random_exclude` 属性被解析器忽略，core 有测试钉住；mod 契约里不再有这个属性。

## 地图环线的异色虚线（2026-12-19 删）

环线（mod 的 `traverse: "ring"` 多边形）原以琥珀色虚线单独一层绘制：`RunMapView.drawDashedWay`、`MapPalette.schoolRing`、按弧长切段的 `DashCutter` 与 `DashCutterTest`。现 `rings` 与 `roads` 合成一个循环、同用 `schoolRoad` 色 2.6dp@85% 实线；`DashCutter` 两文件随之删除，`SchoolRoads.rings` 数据仍由 core 按 mod 输出。

## 地图相机的自动跟随（2026-12-20 删）

`RunMapView` 曾在每次定位 fix 到达时把相机窗口居中到跑者：空闲态起跑门禁定位每几秒把地图向下顶边；把条件限定为 RUNNING 后，点「开始跑步」与结束后仍因首帧跟随/相机残位顶边。已删：`RunMapView` 的跟随 `LaunchedEffect`、`RunMapState.followRunner`、`MapCamera.centredOn` / `followsCamera` 及对应测试。相机只首帧取景一次，之后仅由手势平移与缩放移动；定位 fix 只画点，不移动窗口。

## 跑步会话事件的界面提示（2026-12-20 删）

`RunSessionEvent` 整个事件族、`RunSessionController.events` 流与 `RunViewModel` 的中文 snackbar 映射删除：过点、权限缺失、定位中断、前台服务异常、熄屏无定位、判定引擎不可用均只进 `DiagnosticsStore` 诊断日志（`NOTE_TAG`），不再弹提示。待补的正式反馈登记在 `TODO.md` 计划中。
