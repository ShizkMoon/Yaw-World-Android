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

## 索引

### 协作与边界

| 文件 | 一句话 |
| --- | --- |
| [[develop-on-origin-no-fork]] | owner 已授权直接 push，不再用 fork；但仓库无 CI，绿了只能靠本地 || [[check-drift-before-push]] | 上游会 force-push，每次 push 前先 fetch 比对 |
| [[no-version-bumps]] | 版本号归 owner，随编译分发决定 |
| [[desensitize-school-names]] | 真实校名/校区名不进仓库，含拼音与资产里的 OSM 名称 |
| [[squash-not-cherry-pick]] | 一批相关提交在历史里只留一条 |
| [[ai-docs-are-not-committed-alone]] | 只改 AGENTS.md / .agents/ 的会话不提交不推送，等有代码改动一并提 |
| [[markdown-reflow-shares-one-structure-definition]] | 去折行的改写器与检查器必须共用一份结构定义，否则会报永远修不掉的告警 |

### 数据与契约

| 文件 | 一句话 |
| --- | --- |
| [[school-roads-manifest-single-copy]] | 清单只有一份，在 campus-nav，客户端按需拉，不打进 APK |
| [[school-key-normalization]] | 校名 digest 是契约，归一化规则改了等于清单全失效 |
| [[record-generate-then-upload]] | 记录页生成只画不写、上传才落盘；改输入即丢预览；每次生成把时间窗后移 1 秒换种子 |
| [[three-geo-datums]] | 围栏/点位 GCJ-02 + BD-09 双写，轨迹 GCJ-02，GeoJSON 是 `[lon, lat]` |
| [[third-party-http-stays-okhttp]] | 官方协议在 Rust core，但 OSM/CDN/逆地理仍走 OkHttp |
| [[point-request-throttle]] | 同一账号 5 分钟最多 3 次取点，第 4 次 10603 |

### 前后端边界

| 文件 | 一句话 |
| --- | --- |
| [[core-kotlin-seam]] | 线上字节归 core、字段语义归 Kotlin；core 可能独立成仓库，有五个挡路点 |
| [[core-is-not-a-server-yet]] | core 现在只会发请求，目标是「模拟后端」；没有 RSA 私钥，先走明文 |
| [[run-fence-geojson-sources]] | 跑圈 GeoJSON 是四份现拼的字符串，围栏来自实时接口，不是文件 |
| [[no-run-history-screen]] | `RunRepository` 全家零构造点，客户端读不了历史，只有 runner 能 |

### 结构决策

| 文件 | 一句话 |
| --- | --- |
| [[refactor-round-1-cleanup]] | 第一轮：删联调现场、清资产地名、删死代码 |
| [[refactor-round-2-split]] | 第二轮：拆五个大文件，纯移动 + 委托 |
| [[rejected-buildinkotlin-to-test]] | 否决：`buildInKotlin` 不能移出 main，它是生产回落路径 |
| [[rejected-merge-all-okhttp-timeouts]] | 否决：三个超时是三个预算，不能合成一个 |
| [[rejected-merge-runzonecache]] | 否决：`RunZoneCache` 的存取形状不同，并进来要两边改形 |
| [[campusmap-was-removed]] | `CampusMap` 已删，旧文档提到它别照着恢复 |

### 环境

| 文件 | 一句话 |
| --- | --- |
| [[no-cargo-on-this-machine]] | 本机没装 cargo，core 测试跑不了，不许声称通过 |
| [[emulator-live-mode-manual-login]] | 联调一律 Live 模式，装完停在登录页等人工登录 |
