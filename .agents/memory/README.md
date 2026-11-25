# `.agents/memory/` · 长期共用记忆

给 agent 和人都能读的**长期事实**：跨会话仍然成立的决策、被否掉的方案、以及「为什么是这样」。和 `docs/` 的分工：

| 放哪 | 放什么 |
| --- | --- |
| `docs/` | **交付物**。面向读者的说明、契约、结论，随架构演进维护，编号排序 |
| `AGENTS.md` | **会改变行为的硬性规则**。写错了会做错事的那些 |
| `.agents/memory/`（本目录） | **事实与决策的底稿**。一个文件一件事，可以互相链接，写「当时为什么这么定」 |

一条新事实的流向：先写进这里 → 如果它会改变行为，再提炼一句到 `AGENTS.md` → 如果它需要对外解释，最后写进 `docs/`。

## 约定

- **一个文件一件事**，文件名是 kebab-case 的短句（`cache-key-is-a-digest.md`）。
- 正文开头一句就是这件事本身，不要「本文介绍……」。
- 写**为什么**，尤其是当时被否掉的那条路——那是下次最容易重新提起来的东西。
- 链接相关记忆用双方括号包住目标文件名（不带 `.md`），不用相对路径。
- 日期写绝对日期（`2026-11-23`），不写「上周」「最近」。
- **不写**：代码结构（代码自己会说）、git 历史（`git log` 会说）、任务进度（会过期）、密钥与任何凭据。
- frontmatter 带 `name` / `description` / `created` / `reviewed` 四个字段：`created` 是 git 首次提交日期（永不改），`reviewed` 是上次滚动复查日期。轮换规则见 `AGENTS.md` §7 与 `.agents/skills/memory-rotate/`：每次对话收尾前复查最旧的【总数/10】篇，精简优先。

## 索引

### 协作与边界

| 文件 | 一句话 |
| --- | --- |
| [[develop-on-origin-no-fork]] | owner 已授权直接 push，不再用 fork；但仓库无 CI，绿了只能靠本地 |
| [[check-drift-before-push]] | 上游会 force-push，每次 push 前先 fetch 比对；merge 上游重写过的文档后还要逐条核对本地条目没被覆盖 |
| [[no-version-bumps]] | 版本号归 owner，随编译分发决定 |
| [[desensitize-school-names]] | 真实校名/校区名不进仓库，含拼音与资产里的 OSM 名称 |
| [[reverse-eng-not-a-contributor-job]] | 逆向归仓库主：`apk/` 整目录 gitignore，`SHA256SUMS`/`fetch-apk.sh`/`manifest.json` 已删，APK 元数据钉在记忆里 |
| [[squash-not-cherry-pick]] | 一批相关提交在历史里只留一条 |
| [[ai-docs-are-not-committed-alone]] | 只改 AGENTS.md / .agents/ 的会话不提交不推送，等有代码改动一并提 |
| [[markdown-reflow-shares-one-structure-definition]] | 去折行修的是渲染：GFM 在折行处补空格，中文里就是凭空多出的空格；改写器与检查器还须共用一份结构定义 |
| [[memory-rotate]]（机制） | 滚动复查：收尾前按 `created` 取最旧【总数/10】篇修正，`reviewed` 承载轮换状态；skill 与脚本在 `.agents/skills/memory-rotate/` |

### 数据与契约

| 文件 | 一句话 |
| --- | --- |
| [[school-roads-manifest-single-copy]] | 清单只有一份，在 campus-nav，客户端按需拉，不打进 APK |
| [[school-key-normalization]] | 校名 digest 是契约，归一化规则改了等于清单全失效 |
| [[record-generate-then-upload]] | 记录页生成只画不写、上传才落盘；改输入即丢预览；每次生成把时间窗后移 1 秒换种子 |
| [[make-track-generation-humanlike]] | 远期 TODO：轨迹拟真分三批——脏 GPS/步频贴速度/停顿 → 疲劳/路线物理 → 长度误差改比例制 |
| [[three-geo-datums]] | 围栏/点位 GCJ-02 + BD-09 双写，轨迹 GCJ-02，GeoJSON 是 `[lon, lat]` |
| [[maplibre-drops-dasharray-layers]] | MapLibre 11.13.0 丢弃带 `line-dasharray` 的整层；虚线要用几何切段画 |
| [[third-party-http-stays-okhttp]] | 第三方数据在 core 的 `source/` 层，不进端点表；core 只发单个请求，回退/截止时间/限速留 Kotlin |
| [[point-request-throttle]] | 同一账号 5 分钟最多 3 次取点，第 4 次 10603 |
| [[core-artifact-contract]] | 三份 `.so` 是入库产物：`SHA256SUMS` 钉字节，`campus_version()` 钉源码 |
| [[run-fence-geojson-sources]] | 跑圈 GeoJSON 不是文件，是四份现拼的字符串；「有效运动范围」两页共用一条链路 |
| [[basemap-removed-2026-11-25]] | 底图整体删除，地图只剩跑圈+校内路网；GeoFrame 独立；测试 DLL 要带 jni-bridge |
| [[server-point-set-unstable]] | 服务端对相同取点请求返回不同点集，跑动中必须冻结点集 |
| [[official-byte-parity-quirks]] | 官方包体的怪：整数除法、正文 segmentJson 恒空、RoundingMode.UP、state 是等值判断 |

### 前后端边界

| 文件 | 一句话 |
| --- | --- |
| [[core-complete-kotlin-frontend]] | 目标形态：core 是功能完整的跨平台核心，Kotlin 只剩前端；含分层与批次顺序 |
| [[core-is-a-library-not-a-server]] | core 是被调用的库，没有也不该有监听端口；「模拟后端」不是「起服务器」 |
| [[core-kotlin-seam]] | core 独占线上字节与业务，Kotlin 只剩 UI/胶水/薄壳；core 独立成仓库有五个挡路点 |
| [[no-run-history-screen]] | `RunRepository` 全家零构造点，客户端读不了历史，只有 runner 能 |

### 结构决策

| 文件 | 一句话 |
| --- | --- |
| [[refactor-round-1-cleanup]] | 第一轮：删联调现场、清资产地名、删死代码 |
| [[refactor-round-2-split]] | 第二轮：拆五个大文件，纯移动 + 委托 |
| [[rejected-buildinkotlin-to-test]] | 否决：`buildInKotlin` 不能移出 main（2026-11-24 被 owner 反转，旧论证留作历史） |
| [[rejected-merge-all-okhttp-timeouts]] | 否决：三个超时是三个预算，不能合成一个 |
| [[rejected-merge-runzonecache]] | 否决：`RunZoneCache` 的存取形状不同，并进来要两边改形 |
| [[campusmap-was-removed]] | `CampusMap` 已删，旧文档提到它别照着恢复 |
| [[oem-skin-layer-removed]] | OEM 五包皮肤层已删、UI 审计 P0 已闭环；别照旧文档恢复已删符号 |
| [[unpack-failed-routes]] | 脱壳失败路线：BlackDex/ARM64 AVD/qemu 都死，成功路线是零注入 mem dump，frida 会被壳杀 |
| [[run-gate-and-abandon-decisions]] | 老师绑定不是起跑门禁；放弃本次只从暂停入口给 |
| [[parser-must-be-anchored-to-live-response]] | 解析器要被真实响应钉住；失败不许静默假兜底 |
| [[contract-confidence-discipline]] | 审计数字现场重算、字符串证据不等于路由存在、推断体不当契约 |
| [[demo-mode-removed]] | 演示模式已整体删除；空参数包拒绝启动；代价是 9 个 instrumentation 用例没了 |

### 环境

| 文件 | 一句话 |
| --- | --- |
| [[env-notes-must-name-the-account]] | 环境记忆必须标 GitHub 账户名，否则两台机器的实测值会被误读成「旧设备」 |
| [[cargo-toolchain-is-installed]] | 两台机器的 cargo 都已装（2026-11-24 起），但路径与工具链目标不同；`demoliisher` 只能用 GNU 目标，`cargo test` 的 2 个位级失败是 libm 差异 |
| [[emulator-live-mode-manual-login]] | 联调一律 Live 模式，装完停在登录页等人工登录；`autologin.json` 精确名触发自动登；Live 只能在 arm 验 |
| [[emulator-e2e-verification-pitfalls]] | 真机验收坑：MIUI 吞 tap、按钮坐标漂移、Compose 禁用态不可见、并发 Gradle 抢锁 |
| [[concurrent-gradle-same-worktree]] | 多 worker 同一 checkout 跑 Gradle 会抢锁/OOM/被 SIGTERM，需隔离并核源码版本 |
