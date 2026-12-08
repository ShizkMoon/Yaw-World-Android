# TODO

APP 产品待办（本仓库，入库）。跨仓库待办（core 开发、历史数据分析）在工作区根的 `TODO.md`（纯本地，不入库），分工见 AGENTS.md §0.3。

## 进行中

- [ ] 老师绑定 `choose/class` 写 body 契约抓包确证：读链路已修（仓库 `refresh()` 绕缓存 + 老师页进页重读 + 本机绑定跟随服务端真相含 null，45952da）；写操作已实测（2026-12-01 模拟器真实绑定+解绑各一次，变体试探+回读验证全通过）。剩余：写 body 契约从未抓包确认（现有变体试探+回读验证可信），如需绝对确证再抓包

## 计划中

- [ ] mod 规则过期检查（用户级主动发现错误、向 mod maker 反馈的机制，2026-12-08 立项）：客户端在会话可用时拉一次 `runModePolicy`，与已发布 mod 的 policy 比对，发现字段值不一致就在界面上提示「学校规则已变化，mod 待更新」并给出字段级差异清单，用户可据此向 mod 作者反馈（`meta.authors[].contact`）。算法原型是 mods 仓库 `utils/protocol.py` 的 `diff_against_mod(live, published)`（2026-12-08 定稿并经 73 项离线测试验证）：服务器原数据（两槽 `runRuleModel` + fence）进、扁平变化清单出（dotted path + old/new），`semesterWindows` 永不计入变化（服务端不下发）。实现在 ywa 侧需 port 到 Kotlin 或经 core 门；仅提示不自动改写 mod。
- [x] 无 roads 校区的退化轨迹端到端验证（2026-12-08 作废：与仓库主商定彻底废弃退化路线，无 roads 的 mod 不再生成轨迹，`simRun` 直接拒绝、页面按钮显示「无路网」；外校同学要使用模拟功能，必须有人制作并发布带 roads 的 mod。该条只约束模拟功能，其他功能不受影响）

## 已完成（防重提存档）

