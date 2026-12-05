# TODO

APP 产品待办（本仓库，入库）。跨仓库待办（core 开发、历史数据分析）在工作区根的 `TODO.md`（纯本地，不入库），分工见 AGENTS.md §0.3。

## 进行中

- [ ] 老师绑定 `choose/class` 写 body 契约抓包确证：读链路已修（仓库 `refresh()` 绕缓存 + 老师页进页重读 + 本机绑定跟随服务端真相含 null，45952da）；写操作已实测（2026-12-01 模拟器真实绑定+解绑各一次，变体试探+回读验证全通过）。剩余：写 body 契约从未抓包确认（现有变体试探+回读验证可信），如需绝对确证再抓包

## 计划中

- [ ] 官方「变量名同义但不同名」归一（2026-12-05 子代理调查，仅列主要项）：a 类纯属性重命名——`RunPolicy` 的 `minDistanceMeters/minRunTimeSeconds/dayGoalMeters/timeIntervalSeconds`（官方键 `minDistance/minRunTime/dayGoal/timeInterval`，mod 与官方 `runRuleModel` 同名）、`RunFivePoint.passed/name`（官方 `isPass/pointName`）、`ProfileUser.school/studentNo/realName/weightKg/male`（官方 `campusName/username/name/weight/sex` 派生）、`SemesterSummary` 五字段（官方 `semesterValidDis/semesterGoal/semesterCount/semesterValidCount/sname`）、protocol `RuleBand.min_run_time_seconds/day_goal_meters`；b 类磁盘 schema——`RunZoneCache` 的 `StoredFence.bare/StoredCheckpoint.radius/StoredPoint.lat/lng`（改键需 schema 版本决策，旧缓存失效）；c 类 wire 契约不能动只作对照——31 签名键、`fivePointJson` 行键、`geoFencesJson` blob 键（注意官方围栏接口用 `glon`、geoFencesJson 用 `glng`，两拼法各有其据不要强行统一）；mod 读取端（`ModRunZoneSource`）已按官方键直读，唯一语义转译 `sequenceRule→RunPolicy.policy` 保持现状留注释。完整 34 条清单（含行号与影响面）见本轮会话调查产物
- [ ] 准常量 mod 化（跨项目，先可行性后动）：上下限 + 跑圈 + 校道合并为按校区缓存的一个文件，缓存有效期一个月，查询顺序 缓存 → mod（yaw-world-school-modules 发布） → 官方。第一步先做纯客户端侧的上下限缓存（时段外显示上次拿到值）
- [ ] 轨迹拟真改造：步频与海拔（联动 yaw-world-school-modules 路网数据；拟真参数的数据准备见工作区根 TODO 的「历史数据分析落地方案」节）
- [ ] 校内路网寻路：沿路网的路径规划（AGENTS.md §1.4 禁止的是「顺手加」，本条是正式立项）
- [ ] 开源发布准备：仓库名已由仓库主改为 `Yaw-World-Android`（2026-12-02），产品名「偏航世界 / Yaw World」已定；剩许可协议确认（现 LICENSE 为 PolyForm Noncommercial 1.0.0）与发布材料

## 已完成（防重提存档）

- [x] 「我的」页改版：本学期进度卡整块可点击进跑步记录页（右下角 History 图标标记入口），剔除原「跑步记录」独立入口行（2026-12-01 完成，120d044）
- [x] 登录页「记住密码」：SharedPreferences 存本机，登录页预填；勾选状态是唯一权威，退出登录有意保留（取消勾选才清除）；会话失效（401/被顶号）自动回登录页时预填接住（2026-12-01 完成，6e00ecb）。正式包明文存密码的取舍待定
- [x] 学期「跑步次数/有效次数」恒 0 排查：服务端 `semesterCount/semesterValidCount` 是死字段恒 0（2026-11-30 实测确认），修法为按当前 sid 翻 records 推导（条数即次数、complete 旗标即有效次数），次数读取失败回落不挡学期卡（2026-12-01 完成，7b22657）
- [x] 跑步记录页按学期分组：学期清单来自 `home/page.semesterInfo` 的 `{sid, sname, startDate, endDate}` 区间（契约已核实，无需抓包），records 按 startTime 落区间归组，学期 header 下沿用日期分组；学期读不到回退按日（2026-12-01 完成，a9e04f9）。默认展开/收起交互已做（同日，最新学期默认展开、点 header 切换）
- [x] 老师页 UI 文字删减 + 选课交互改版（2026-12-01 完成，bb9610d 删减、当日改版）：候选列表改两列压缩卡（姓名+N 个班，不展开班级），点候选改居中弹窗纵向选班，解绑后清搜索词立即恢复完整名单（原：解绑后列表只剩刚解绑的老师，须回「我的」再进才恢复）
- [x] 跑圈数据按学校标识符缓存（键已改，条目标识已补）：文件键已从账号 uid 换成校名 digest（`AppContainer` 的 `account` 提供者 + `fileFor` 放宽到 64 位），同校多账号共用一份缓存。2026-12-01 收尾：条目补 `schoolDigest` 字段（写入时落校名 digest、读取时 `belongsTo` 校验，三处消费点接入），「哪条属于哪个校区」不再依赖几何推断；无字段的存量条目按几何兜底放行（顺带修了 Gson 对缺键 non-null String 塞 null 使旧文件整份被吞成空列表的潜在坑）。跑区链在非记分时段仍被服务端整链拒绝（2026-11-30 凌晨实测 `runModePolicy` 回 `11016 不在有效跑步时间内`），缓存只保证「曾经拿到的就一直在」。
- [x] 旧 `RemoteRunRepository` 与 `RunHistoryMapping` 归并清理（2026-12-01 核实收尾：`RemoteRunRepository` 与旧 `RunRepository` 已在 c27952c 死码清理整删，`RunHistoryMapping` 是历史页现用映射非旧码、其测试全测现用行为无需归并；知识库与 core 注释里的旧名残留已改写）
