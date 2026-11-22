# 文档口径修复（按交付物审计 §6 清单）— 2026-10-30

## §0 时间与依据

- **作业时段**：2026-10-30 17:05–17:22（+08:00）。
- **唯一依据**：`analysis/findings/2026-10-30-deliverable-audit.md` §6「建议修改清单」。
  逐条照做，未另找问题；范围外发现只在 §2/§3 记录，不改文件。
- **真相源**：`analysis/api/endpoint-catalog.json`（`schema_version 1.0`，本轮把 `generated_at`
  从 `2026-10-29` 改为 `2026-10-30`，见 P2-9；`endpoints[]` 仍是 89 条，未增删）。
- **命令**（全部只读，除标注的两处文件写入）：

```bash
# 现场统计（P1-1/2/3、P0-6、§4 自检都用这一条）
python3 -I -c "import json,collections;d=json.load(open('analysis/api/endpoint-catalog.json'));\
print(len(d['endpoints']));print(collections.Counter(e['confidence'] for e in d['endpoints']));\
print(collections.Counter(e['doc_section'] for e in d['endpoints']))"
# 分节数
grep -c '^#### ' docs/24-api-reference.md          # → 43
# 路径笔误取证（P2-10..13）
grep -n -F '/api/v70380/topic/details' analysis/strings/libapp.strings.txt
grep -n 'comment/v703[27]0/publish' analysis/dump/blutter/asm/sportworld_flutter/api/comment/comment_api.dart
# catalog JSON 合法性（P2-9）
python3 -c "import json;json.load(open('analysis/api/endpoint-catalog.json'))"
```

- **边界遵守**：只改 `.md`（`README.md`、`client/README.md`、`docs/00·02·03·04·05·11·16·21·24·27`）+ catalog 的
  `generated_at`；未改 `.kt`、未动 `client/app/src/**`；**未运行 `./gradlew`**（P1-4 按简报跳过）；
  未 git commit / push；未碰设备；未联网。

---

## §1 逐条改动表

> 「是否与审计一致」：`✅ 一致` = 按审计给的位置与改法执行；`⚠️ 偏离` = 位置或数字与审计报告不同，原因写在该行。

### P0

| # | file:line | 原文 | 改后 | 是否与审计一致 |
| --- | --- | --- | --- | --- |
| P0-1 | `client/README.md:105` | 「未绑定老师时点「开始定点跑」只会提示去绑定，不启动计时。」 | 「未绑定老师时**照常可以开始跑**，按钮上方只多一行可忽略提示「未绑定老师，本次成绩不会记入课程」（`RunViewModel.UNBOUND_NOTE`）；绑定只影响成绩归属，不是起跑门禁。」 | ✅ 一致（与 `RunViewModel.kt:619-620,645-648`、`run-gate-fixes.md:12` 对齐） |
| P0-1b（简报要求顺手 grep 的第二处） | `client/README.md:309` | 真机 dump 表：「…「先绑定一位老师才能开始。」…」 | 保留 dump 原文，追加批注：「注（2026-10-30 补）：「先绑定一位老师才能开始。」是**改门禁之前**的 dump 原文，该拦截已删，未绑定老师也能开始跑，见上文「跑步（定点跑）」节」 | ✅ 一致。全文件 grep `门禁/必须先绑定/不能开始/不启动计时` 只命中此一处（`:105` 已改）；`先绑定一位老师才能开始` 在 `client/**/*.kt` 中**已 0 命中**（旧 dump 的残留文案），故按「历史 dump + 补注」处理，不删除证据行 |
| P0-2 | `README.md:42` | 「`docs/` 下 00–26，一篇一行。注：没有 07 与 19（…）」 | 「`docs/` 下 00–27，一篇一行。注：缺 07 与 19（07 曾计划为「广告时序」，随去广告一起废弃；19 未使用）。」 | ✅ 一致（写明缺 07、19） |
| P0-3 | `README.md:72`（`docs/26` 行之后） | —（无此行） | 新增：`` \| `docs/27-run-mode-availability.md` \| 定点跑可用性：`policy` 下发与取点路由的实测结论 \| 服务端不下发 `policy=2`、`destinationRun/points` 带鉴权仍 404；能走的是随机/顺序跑 `distance/{d}` \| `` | ✅ 一致（措辞取自 §6 P0-3） |
| P0-5 | `docs/16-endpoint-coverage.md:115` | 「另有两条不在原 P0 清单里、但本轮确认可用的：…」 | 「另有**三条**不在原 P0 清单里、但本轮确认可用的：…」，紧随的三行已完整列出 `user/info`、`getPersonalSemesterInfo`、`home/page` | ✅ 一致（审计已把行号校正为 `:115`，实测命中） |
| P0-6 | `docs/21-native-layer-reverse.md:1212 / 1220 / 1221 / 1223 / 1253` | 「更新 **87** 个端点的 evidence」/「endpoints : **87**」/「native_gateway : **87**」/「request_body : encrypted 62 / n/a (no body) 23 / …」/「**87** 个端点里 0 个命中 `NORMAL_URL`」 | 87 → **89**；并在 `:1254` 加「（87 为打补丁当时的快照；现 catalog 已是 89 条，`native_gateway` 覆盖 89/89）」。**另实测修正**：`request_body` 由 `encrypted 62 / n/a 23` → `encrypted 63 / n/a (no body) 24`（89 − 62 = 27，而 `n/a` 只有 23，原快照与 87 同步偏少 2） | ✅ 一致（三处 87 已按内容定位，行号未偏移）；`request_body` 一行属同一段快照的连带修正，审计未点名 |
| P0-6b（同类未点名项） | `docs/21:1410`、`docs/21:1506` | 「likely（**87** 端点全 false…）」、「`catalog-isnormal-analysis.txt` \| **87** 端点 × 白名单/明文路径判定」 | 87 → **89**（同一断言，判据是 89/89 `native_gateway` 全 `is_normal=false`，实测确认） | ⚠️ 偏离（位置）：审计 §1.2 #16 列了 `:1409/:1505-1506`，属「同一节 87 快照未回写」的同类残留；简报要求「grep 确认语境」后一并处理，故改。若只需三处，这两处可回退 |

### P1（P1-4 跳过）

| # | file:line | 原文 | 改后 | 是否与审计一致 |
| --- | --- | --- | --- | --- |
| P1-1 | `docs/24-api-reference.md:56-63` | 「本文正文只有 **42** 个分节，其余 **72** 条分别列在 §3.7 的表（**67** 条）与表末 4 条、或 §4。」 | 「本文正文有 **43** 个 `####` 分节，其余端点按 catalog `doc_section` 现场统计为：§3.7 的表 **65** 条、§3.x 的 `####` 正文小节 **21** 条（20 个分节）、§4 的 3 条（`campusZoneList`/`destinationRun`/`five/points`），65 + 21 + 3 = **89**。」 | ⚠️ 数字偏离：43 ✅（审计同）、**65 ✅（审计同）；但 72 ❌、67 ❌、表末 4 ❌** —— 审计把「72 条没有独立分节」当成 catalog 事实，实测 catalog 里**不在 §3.7 的有 24 条，其中 21 条各在 §3.x 正文小节内、只有 3 条在 §4**；`static` 不在 §3.7 也只有 7 条（不是 7 条「已有正文小节」的 72 条基线）。详见 §2.1 |
| P1-2 | `docs/24-api-reference.md:1292-1297`（§3.7 导语）、`:1316`（`user` 行）、`:1318`（合计句） | 「其余端点里有 **72 条**没有独立的正文分节：**67 条**列在下表…**1 条**（Dart 侧…）已在 §3.4.6…另有 **4 条**…」；`user` 行 **12**；「上表合计 **67** 条」 | 导语改为「全部 89 条按 catalog 的 `doc_section` 分布：**65 条**列在下表（全部 `static`，`doc_section = §3.7`）；**21 条**落在 §3.x 的 `####` 正文小节（20 个分节，§3.4.6 两条共用一节）；**3 条**落在 §4.1–§4.3。65 + 21 + 3 = 89。下表之后另列 **4 条**没有独立分节、等级也不是 `static` 的端点…」；`user` 行 **12 → 10**（删去 `homePageBaseUserInfo`/`homePageExtendedInfo`，注明各见 §3.2.2/§3.2.3）；「上表合计 **67 → 65**」 | `user` 12→10 ✅ 一致（审计的判定正确且可复核）；导语数字 ⚠️ 见 §2.1（65 一致，72/67 不成立） |
| P1-3 | `docs/24-api-reference.md:1408`（§5.1 第 9 行）、`:1411-1412` | 状态列「✅ confirmed（`sign=""` 或…10137）」；后文「这 10 条都是 200/10000」 | 状态列改「✅ 可用（catalog 记 `business-error`：`sign` 正确时 200/10000，`sign=""` 或与 path 不匹配时 10137）」；「这 10 条…」后补「（第 9 行 `distance/{d}` 不在 `confirmed` 的 10 条里：catalog 记 `business-error`，只有 `sign` 正确时才 200/10000。）」 | ✅ 一致（采用审计 P1-3 给的第一种改法：该行不再标 `confirmed`；`10 条`这个数本身是对的，故保留并加注说明第 9 行不属其中） |
| P1-5 | `docs/16-endpoint-coverage.md:671` | 「请求体 \| `{"cid": <int>}`（`CommonApiManager$getStudentList$1.java:45`，confirmed） \|」 | 「请求体 \| **`getStudentList`** 的请求体 `{"cid": <int>}`（…，confirmed）。注意**不是** `choose/class` 的 body——后者键名 `{cid, mid}` 只是 `likely`、不可当契约（见 §4.2 与 `docs/26` §0.1） \|」 | ✅ 一致（表格列数未变，仍 4 列） |
| P1-6 | `docs/00-overview.md:46-51` | 「分析或去广告主要围绕四处：」+ 4 条（其中 3 条广告） | 「**历史**分析（含已归档的去广告研究）曾围绕四处；当前攻击面以 `docs/24`（端点手册）与 `docs/25`（跑步会话契约）为准：」；第 1–3 条加删除线 +「（已归档）」；第 4 条注明「这条仍是现行攻击面，清单见 `docs/24`」 | ✅ 一致 |
| P1-7 | `docs/27-run-mode-availability.md:287` | 「**没有**改 `client/`，**没有**改 `docs/16/21/24/25/26`。」 | 「**没有**改 `client/`，**没有**改 `docs/16`、`docs/21`、`docs/24`、`docs/25`、`docs/26`。」 | ✅ 一致（行号未偏移；审计 §5 的「1 个悬空引用」就此消除） |

### P2

| # | file:line | 原文 | 改后 | 是否与审计一致 |
| --- | --- | --- | --- | --- |
| P2-1 | `docs/archive/11-ad-removal-plan.md:3` | 标题下直接是正文 | 插入 `> **历史产物（去广告研究，已归档）**：去广告已不在交付范围，本文仅存证，不再维护。` | ✅ 一致 |
| P2-2 | `docs/archive/05-patch-strategies.md:3` | 同上 | 同上横幅 | ✅ 一致 |
| P2-3 | `docs/archive/03-ad-architecture.md:3` | 同上 | 同上横幅 | ✅ 一致 |
| P2-4 | `docs/archive/02-ad-inventory.md:3` | 同上 | 同上横幅 | ✅ 一致 |
| P2-5 | `docs/archive/11-ad-removal-plan.md:914`、`:918` | 「下一步应先做 P-1 探针和 V0 基线…」；「## 9. 实施检查清单」直接跟 9 个 `- [ ]` | 两处段首各加「（**以下为历史计划，不执行**）」；清单项**未删未改** | ✅ 一致（采用审计给的「段首加批注」方案，不勾选、不改 `- [ ]`） |
| P2-6 | `docs/archive/03-ad-architecture.md:103`（「## 推荐顺序」下）、`:118`（「先跑它，拿到真实方法签名，再改 …」） | 见左 | 两处段首各加「（**以下为历史计划，不执行**）」 | ✅ 一致 |
| P2-7 | `docs/27-run-mode-availability.md:223`、`:224` | C1「`docs/25:80` 端点表」；C2「`docs/25:496` §10 第 2 条」 | C1 →「`docs/25` §2.1 端点表」（已开 `docs/25` 核对：§2.1「起跑阶段」即端点表，原 `:80` 已漂到 §1.1）；C2 →「`docs/25` §10 第 2 条」（该条仍在 §10，现 `:592`） | ✅ 一致（按 §编号引用，不依赖行号） |
| P2-8 | `docs/24-api-reference.md:44`、`:61-63` | 「（catalog 89 条 ∪ Java 侧独有 25 条）」；无任何不可自证说明 | 标题行补「25 条为静态统计算术差，未逐条列名」；口径说明段末补「上面这套分布是现场统计、未逐条列名；`(b)` 的「Java 侧独有 25 条」同样是静态统计、未逐条列名，因此 114 这个合计数**不能自证**」 | ✅ 一致（按简报「不造清单，改为可自证的弱化表述」） |
| P2-9 | `analysis/api/endpoint-catalog.json:3` | `"generated_at": "2026-10-29"` | `"generated_at": "2026-10-30"` | ✅ 一致。**只改这一个字段**；`python3 -c "import json;json.load(...)"` 通过，输出 `generated_at = 2026-10-30 endpoints = 89` |
| P2-10 | `docs/archive/04-api-and-third-party-client.md:84` | `/api/topic/v70380/details` | `/api/v70380/topic/details` | ✅ 一致（取证见下） |
| P2-11 | `docs/archive/04:85` | `/api/topic/v70380/status` | `/api/v70380/topic/status` | ✅ 一致 |
| P2-12 | `docs/archive/04:115` | `/api/v70310/message/competitionList**P**` | `/api/v70310/message/competitionList` | ✅ 一致（`P` 是 Flutter 符号后缀污染，同行上下文紧邻 `_MaterialTextSelectionHandleControls…`） |
| P2-13 | `docs/archive/04:75`、`:77` | `/api/comment/v70320/publish`、`/api/comment/v70370/publish` | **不删**，行尾加 `# 来源未经复核，视为 unconfirmed` | ⚠️ 偏离审计前提：审计说「全量 grep 0 命中 → 应删除或转 unconfirmed」。实测 **1 命中**（见 §2.2），且 `docs/05` 指定的 `analysis/dump/libapp.strings.txt` 在本仓库**不存在**（实际是 `analysis/strings/libapp.strings.txt`）。按简报「0 命中才标注 unconfirmed、不要删除」的字面条件本不该标；但审计的「0 命中」前提已被证伪，**「已有字符串证据」也不等于「路由存在」**，故仍标注 unconfirmed（最低等级、不删除）——若不认可可回退该两行尾注 |
| P2-14 | `docs/archive/04:3` | 标题下直接「## 可见主机」 | 插入「> 本清单来自字符串池 / AOT，**未做路由探测**；现行权威清单是 `analysis/api/endpoint-catalog.json` + `docs/24`。」 | ✅ 一致 |

**P2-10..12 取证**（改前逐条核过，均为正例）：

| 写法 | `analysis/strings/libapp.strings.txt` | catalog | blutter asm / pp.txt |
| --- | --- | --- | --- |
| `/api/topic/v70380/details`（旧） | `:0` | `0` | — |
| `/api/v70380/topic/details`（新） | `:19339` 命中 | 2 处 | — |
| `/api/topic/v70380/status`（旧） | `:0` | `0` | — |
| `/api/v70380/topic/status`（新） | `:1230` 命中 | 2 处 | — |
| `/api/v70310/message/competitionListP` | `:19444` 命中（带 P） | `0` | — |
| `/api/v70310/message/competitionList` | 仅在 `…ListP` 内子串 | 2 处（无 P） | — |

---

## §2 与审计报告不一致的地方

### §2.1 P1-1 / P1-2 的现场重算结果（重点）

审计给的目标值：**正文 43 分节 / §3.7 65 条 / 表末 4 条 / §4 3 条**，并称「其余 72 条」「上表合计 67 条」
（其内部逻辑是：72 条 `static` 里有 7 条已有正文小节，72−7=65）。

**实测（`grep -c '^#### '` = 43；catalog `doc_section` 聚合）**：

```
total 89
confidence: static 72 / confirmed 10 / routed 3 / absent 2 / business-error 2
doc_section:
  §3.7 = 65   （全部 static）
  §3.x 其余 20 个分节 = 21 条
  §4.1/4.2/4.3 = 3 条
  65 + 21 + 3 = 89 ✔
```

**审计的四处偏差**：

1. **「其余 72 条」不成立**。72 是 `static` 的总数，不是「不在 §3.7 的端点数」。不在 §3.7 的实测是
   **24 条**（89 − 65），其中 **21 条各自有 `####` 正文小节**、**3 条**在 §4。所以「其余 N 条」应为
   **24**，且必须拆成 21 + 3，不能写成「表末 4 条 + §4」。
2. **「§3.x 正文小节」的条数是 21，不是 17（也不是 24 − 4 = 20）**。审计的 7 条「已有正文小节的 static」
   是对的（`§3.2.2 / §3.2.3 / §3.2.7 / §3.3.4 / §3.4.6 / §3.5.1 / §3.5.7`，已逐条核对），
   但它漏算了**同一批小节里的 14 条非 static 端点**（10 confirmed + 3 routed + 1 business-error）。
   这些端点在 catalog 里同样挂在 §3.x，只是不参与「72 条」这个算法的分母。
3. **「表末 4 条」的口径是「没有独立分节 + 非 static」**，实测正好 4 条
   （`v70320/get_one_record`、`campusZoneList`、`destinationRun/points`、`{roomId}/get/five/points`），
   其中后 3 条同时在 §4.1–§4.3。这个 4 条**不构成 89 的分配项**，只与 §3.7 的 65 条并列展示才自洽。
   按 `doc_section` 严格分配应为 **65 + 21 + 3 = 89**。
4. **`user` 行 12 → 10 ✅ 审计正确**：`§3.7` 里 `category=user` 实测 10 条
   （`interest` 4 + `mention` 2 + `upload/image/2` + `isUserBanned` + `block` 2）；
   `homePageBaseUserInfo` / `homePageExtendedInfo` 的 catalog `doc_section` 分别是 `§3.2.2` / `§3.2.3`，
   确属重复计数。改后 9 类合计 = 65，与 catalog 对齐。

**结论**：43 / 65 / 10（user 行）✅ 采用审计值；**72 / 67 / 表末 4 条作 89 的分配项** ❌ 未采用，
按现场统计改写为「65 + 21 + 3 = 89」，并在 `docs/24` 注明「已并入 §3.4.6 说明的 4 条」这一层。
`docs/24:56-63` 与 `docs/24:1292-1297` 两处的措辞均以保证**能对上 89** 为准。

### §2.2 P2-13 的前提被证伪

- 审计：「两条路径在 `libapp.strings.txt` 与 catalog 中都不存在 → 全量 grep 0 命中」。
- 实测：`analysis/strings/libapp.strings.txt:8235` = `/api/comment/v70320/publish`，
  `:16462` = `/api/comment/v70370/publish`；另有 `analysis/dump/blutter/pp.txt:24658/24678`、
  `…/asm/sportworld_flutter/api/comment/comment_api.dart:2385/3143`（路径**作为字符串立即数**被
  `CommunityCommentApi::_publishComment` / `publishQuickComment` 使用）、`ida_script/addNames.py:66434/66454`
  同时命中。**catalog 里确实没有这两条**（catalog 的 `comment` 类只有 6 条、无 publish）。
- 另：审计指定的 `analysis/dump/libapp.strings.txt` **不存在**，实际文件是 `analysis/strings/libapp.strings.txt`。
- 处理：不删除（既有字符串证据、又是 Flutter AOT 真实调用点），按「未做路由探测 → 视为 unconfirmed」
  加尾注。这一处置比审计建议更保守，也不与「不编数据」冲突。

### §2.3 P1-3 的数字本身无需改

审计 §1.2 #13 指出「表格 11 行 confirmed 而 catalog 只有 10」。实测 §5.1 表确实有 11 行带 ✅
（第 1–8b 共 10 行 + 第 9 行 `distance/{d}`）。但「这 10 条」指的是**前 10 条 confirmed**，
语义正确；错的是第 9 行的状态列标了 `confirmed`。故只改第 9 行 + 加一句注，`10 条` 保留。

### §2.4 行号漂移

审计 §6 头部的复核说明准确：本轮所有条目的行号**除 P0-5（`:114`→`:115`）与 P1-7（`:245`→`:287`）
按审计已校正的值命中外，其余全部命中**。另实测到「审计未点名的同类残留」时已按内容定位，见 §1 的
P0-6b 行。

### §2.5 非本轮问题（不改，仅记录）

- `docs/24:1307-1315` 各行的路径串大量使用**同行缩写**（`/like`、`/track`、`/v70320/list`、
  `v70380/*`），无法逐个字符串直接对 catalog 校验；**计数逐类核对全部一致**
  （comment 6 / community 12 / event 14 / message 8 / resource 1 / running 1 / share 1 /
  shipping 6 / topic 6 / user 10，合计 65），抽查 `comment` 的 6 条与 catalog 的 `category=comment`
  6 条一一对应（`like`→`v70300/like`、`track`→`v70370/quickComment/track`）。属写法差异，未改。
- `docs/24:1301-1302`「`message` 的 9 条含 `allUnreadNum`、其余 8 条」与 `§3.7` 里 `message=8` 是两套口径
  （9 = 8 + `allUnreadNum`）。不是错误，未改。
- `docs/00-overview.md:71`、`docs/06-roadmap.md:50`、`README.md:22/122` 的「单测 237 条」= P1-4，按简报跳过。

---

## §3 未做的条目与原因

| # | 状态 | 原因 |
| --- | --- | --- |
| **P1-4** | **未做（按简报强制跳过）** | 简报硬约束 3：「不要运行 `./gradlew`（有另一个 worker 在同一目录构建，会抢锁）。P1-4 的『237 → 新数字』本轮跳过」→ `README.md:22`、`README.md:122`、`docs/00-overview.md:71`、`docs/06-roadmap.md:50` 的 **237** 保持原样，待编排者单独处理。 |
| P0-4 | 不做 | 审计 §6 已**撤回**（`docs/25:584` 不是矛盾），`docs/25` 未动。 |
| P2-15 | 不做 | 审计判定「`docs/18`/`docs/20` 无同类问题，无需修改」。 |
| 审计 §6 之外的发现（§2.5 两条） | 不改 | 简报：「不要自己另找问题、不要扩大范围」。 |

**未纳入本轮但已注意到（仅记录，未改）**：
- `docs/00-overview.md`、`docs/06-roadmap.md`、`README.md` 在会话开始时**已有他人未提交的改动**
  （`git diff --stat`：00 = +26/−5、06 = +131/−64、README = +185/−57）。本轮的编辑是叠加在这些基线之上的
  行级替换，未触碰其内容；若与并行 worker 冲突，以文件当前内容为准。

---

## §4 改后自检

**再跑一次统计（与 §2.1 同一命令，改完之后）**：

```console
$ python3 -I -c "import json,collections;d=json.load(open('analysis/api/endpoint-catalog.json')); ..."
generated_at: 2026-10-30
total: 89
confidence: Counter({'static': 72, 'confirmed': 10, 'routed': 3, 'absent': 2, 'business-error': 2})
§3.7: 65
§4.x: 3
§3.x non-3.7: 21
distinct §3.x sub-sections: 20
$ grep -c '^#### ' docs/24-api-reference.md
43
$ python3 -c "import json;json.load(open('analysis/api/endpoint-catalog.json'))"
JSON OK, generated_at = 2026-10-30 endpoints = 89
```

**文本残留扫描**（应全部 0 命中）：

```console
$ grep -n '42 个分节\|67 条\|72 条没有' docs/24-api-reference.md
（无输出）
$ grep -n '门禁\|必须先绑定\|不能开始\|不启动计时' client/README.md
105:…绑定只影响成绩归属，不是起跑门禁。          ← 改后的新句，语义已反转
309:…「先绑定一位老师才能开始。」…——注（2026-10-30 补）：「…是**改门禁之前**的 dump 原文…  ← 补注本身
$ grep -n '87 个端点\|87 端点' docs/21-native-layer-reverse.md
（无输出；两处 87 已改 89）
```

**改动的文件清单**（`git status` 视角）：

| 文件 | 性质 |
| --- | --- |
| `README.md` | P0-2、P0-3 |
| `client/README.md` | P0-1、P0-1b |
| `docs/00-overview.md` | P1-6 |
| `docs/archive/02-ad-inventory.md` | P2-4 |
| `docs/archive/03-ad-architecture.md` | P2-3、P2-6 |
| `docs/archive/04-api-and-third-party-client.md` | P2-10、P2-11、P2-12、P2-13、P2-14 |
| `docs/archive/05-patch-strategies.md` | P2-2 |
| `docs/archive/11-ad-removal-plan.md` | P2-1、P2-5 |
| `docs/16-endpoint-coverage.md` | P0-5、P1-5 |
| `docs/21-native-layer-reverse.md` | P0-6（+ P0-6b） |
| `docs/24-api-reference.md` | P1-1、P1-2、P1-3、P2-8 |
| `docs/27-run-mode-availability.md` | P1-7、P2-7 |
| `analysis/api/endpoint-catalog.json` | P2-9（仅 `generated_at`） |
| `analysis/findings/2026-10-30-doc-consistency-fixes.md` | 本报告 |

合计 **27 条**：P0 5 条（P0-1/2/3/5/6）+ 2 处同类补漏（P0-1b、P0-6b）+ P1 6 条（P1-1/2/3/5/6/7）
+ P2 14 条（P2-1…P2-14）。跳过 P1-4（简报强制）、P0-4（审计已撤回）、P2-15（审计判定无需改）。
