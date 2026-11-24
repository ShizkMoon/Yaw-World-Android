# ClaudeAgentTeam — CampusRun 交付计划

格式与 Orca ClaudeAgentTeam 一致：三个角色、一台机、同一工作树、按工单交接。协调者（本文件维护人）只做顶层设计、派发、回读、监控、验收；不直接改业务代码。

## Roster

| Agent | 角色 | 当前工单 |
| --- | --- | --- |
| Claude A `run-data` | 数据链与上传 | 已交付：sensor recorder + RunUploadQueue + 时钟门控；待再派：上传端到端真机验证 |
| Claude B `run-session` | 会话服务与 VM | 已交付：RunSessionService / Machine / Controller / 瘦 VM |
| Claude C `nav-shell` | 导航与我的 | 已交付：两栏 NavHost、老师二级页、跑步记录页、MD3E 主题 |
| Claude D `sensors` | 权限补齐 | 已交付：ACTIVITY_RECOGNITION / BODY_SENSORS + 运行时请求 |
| Claude E `run-screen` | 跑步页零滚动 | 已交付：指标区 + 状态条 + 上传状态 + MapLibre |
| Claude F `ux-review` | 对抗式评审 | 已交付：2 个 P0（旧「不上传」文案、假上传状态）+ P1/P2 清单 → 工单 08 修复 |
| Claude G `release-gate` | 质量闸门 | 已交付（task_b77f60e8a844）：单测 486/486、lint 0 error、MainFlowTest 5/5、截图 16–31、版本 0.2.0、README 改真、双包打包 |
| Claude H `signing` | 发布签名 | 已交付（task_fa45b2499e85）：`~/.android/campusrun-release.jks` 接入 gradle 与 build-with-sdk.sh，签名指纹已核 |
| Claude I `polish` | 收口动效 | 已交付（task_d222b3fb671a）：expressive 动效、起跑原因、记录页摘要/清空降权、夜间模式 ANR 修复 |
| Claude J `final-copy` | 收尾文案 | 已交付（task_0e8f4a02adf5）：FINISHED/PAUSED 状态条按状态说话、LocationCard 删除 |

## 交接规则
- 每份工单引用 `.agents/design/tasks/NN-*.md`，文件所有权写在「Target」节；跨文件改动必须回到协调者裁决。
- 每个 worker 在 `worker_done` 里必须给出：做了什么、发现了什么、还剩什么；只报实测结果，不报推测。
- 协调者回读后亲自跑一遍构建/单测，再决定释放还是重派。

## 收尾
- Release 前必须由 `release-gate` 用干净构建产出 `app-release.apk`，并留下 SHA-256 与截图。
