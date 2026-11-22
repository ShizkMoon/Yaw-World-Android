# 交付物一致性审计（只读）— 2026-10-30

> **审计性质**：只读审计。除本文件外**未写、未改、未删任何文件**；未做 git 操作；未碰设备（未执行任何 adb）。
> 对 `docs/17` / `docs/24` / `docs/27` 的判定只记录观察结果，**不判定谁对谁错**（这三份正在被并行修订）。

---

## §0 审计时间与命令

**审计时点**：2026-10-30 16:40–17:05（+08:00）。终态复核时点：`2026-10-30T17:01:28+08:00`（17:03–17:05 做二次校正与撤回）。

**真相源**：`analysis/api/endpoint-catalog.json`（`schema_version 1.0`、`generated_at 2026-10-29`、mtime 09:58:45）。

**终态复核的四个 mtime**（按编排者 08:54 的补充指令，交付前重记一次）：

| 文件 | mtime |
| --- | --- |
| `docs/17-location-and-run-contract.md` | 2026-10-30 16:51:34 |
| `docs/24-api-reference.md` | 2026-10-30 16:54:32 |
| `docs/25-run-session-contract.md` | 2026-10-30 10:07:27 |
| `docs/27-run-mode-availability.md` | 2026-10-30 16:53:53 |

参照文件 mtime：`analysis/api/endpoint-catalog.json` 09:58:45 · `README.md` 10:00:08 · `docs/16-endpoint-coverage.md` 15:41:59 ·
`docs/06-roadmap.md` 15:41:22 · `docs/00-overview.md` 15:34:28 · `docs/22-client-minimal.md` 15:42:15 · `client/README.md` 15:40:26。

**用到的命令**（全部只读）：

```bash
# 1. catalog 真实计数
python3 -I -c "import json,collections;d=json.load(open('analysis/api/endpoint-catalog.json'));\
print(len(d['endpoints']));print(collections.Counter(e['confidence'] for e in d['endpoints']))"

# 2. 数字比对
grep -rnE '[0-9]+ *条端点|confirmed / |static' README.md docs/00-overview.md docs/06-roadmap.md \
  docs/16-endpoint-coverage.md docs/18-geetest-automation.md docs/20-android-layer-reverse.md docs/21-native-layer-reverse.md

# 3. docs 索引
python3 -I - <<'EOF'   # README 的 `docs/XX-yyy.md` 列表 vs docs/ 下实际文件
EOF

# 4. 悬空引用（反引号路径 / markdown 链接，剥离 :行号 后 exists()）
python3 -I - <<'EOF'
EOF

# 5. 交叉主题
grep -rn 'destinationRun' README.md docs/*.md analysis/api/endpoint-catalog.json
grep -rn 'five/points' README.md docs/*.md
grep -rn 'choose/class' README.md docs/*.md | grep -iE 'cid|mid|likely|confirmed|字段名|body'
grep -rn 'nativeLibraryInstalled' README.md docs/*.md client/
grep -rn '未绑定\|绑定.*起跑\|开始定点跑' README.md docs/17*.md docs/22*.md docs/25*.md client/README.md

# 6. §3.7 口径复核（对比 catalog 的 doc_section 字段）
python3 -I -c "import json,collections;d=json.load(open('analysis/api/endpoint-catalog.json'));\
print(collections.Counter(e['doc_section'] for e in d['endpoints']))"

# 7. 单测数量
grep -rn '@Test' client/app/src/test --include=*.kt | wc -l
```

---

## §1 数字一致性

### §1.1 真相源实际值（`analysis/api/endpoint-catalog.json`）

`endpoints[]` 共 **89** 条，`confidence` 取值分布（文件内真实出现的 5 个值，无 `unconfirmed`）：

| 等级 | 条数 |
| --- | --- |
| `confirmed` | **10**（10 条全部带 `evidence.live_probe`，0 条缺） |
| `static` | **72**（细分 `static_basis`：`dart_aot` 69 + `dex` 3） |
| `routed` | **3**（`v55/university/campusid`、`v67/student/choose/class`、`v43/student/cancel/class`） |
| `absent` | **2**（`v560/running/campusZoneList`、`v560/get/destinationRun/points`） |
| `business-error` | **2**（`v560/get/{key}/distance/{distance}`、`v560/{roomId}/get/five/points`） |
| `unconfirmed` | **0** |
| **合计** | **89** |

旁证（同口径可复核）：`bridge_calls` 2 条（均 `confirmed`）；`absent_flows` 4 条；每条 `endpoint` 都有
`evidence.native_gateway`（89/89，`is_normal` 全 `false`）；`doc_section` 覆盖 89/89；`live_probe.probe_out`
引用的 **21 个** `.http.txt` 全部实际存在（0 悬空）。

### §1.2 逐处比对

| # | 位置 | 写的值 | 实际值 | 判定 |
| --- | --- | --- | --- | --- |
| 1 | `README.md:19` | 89 条；10 confirmed / 72 static / 3 routed / **0 unconfirmed** / 2 absent / 2 business-error | 同 | ✅ 一致 |
| 2 | `docs/00-overview.md:69` | 同上（89 / 10 / 72 / 3 / 0 / 2 / 2） | 同 | ✅ 一致 |
| 3 | `docs/06-roadmap.md:40` | 同上（89 / 10 / 72 / 3 / 0 / 2 / 2） | 同 | ✅ 一致 |
| 4 | `docs/16-endpoint-coverage.md:28-38` | 统计表 89 = 10 / 72 / 3 / 0 / 2 / 2 | 同 | ✅ 一致 |
| 5 | `docs/16-endpoint-coverage.md:14` | 「`endpoint-catalog.json`（89 条）」 | 89 | ✅ 一致 |
| 6 | `docs/24-api-reference.md:32-42`（口径 a：catalog 89 条） | 10 / 72 / 3 / 0 / 2 / 2，合计 89；static 细分 69 `dart_aot` + 3 `dex` | 同（`static_basis` 实测 69/3） | ✅ 一致 |
| 7 | `docs/24-api-reference.md:44-54`（口径 b：去重 114 条） | confirmed 10 / business-error 2 / routed 3 / absent 2 / unconfirmed 0 / static **97**，合计 114 = 89 + Java 独有 25 | 内部自洽（114−10−2−3−2−0 = 97）；**25 条 Java 独有路径不在 catalog 内，无法用真相源自证** | ⚠️ 内部自洽 / 不可外验 |
| 8 | `docs/06-roadmap.md:41`、`README.md:19`、`README.md:69`、`docs/00-overview.md:69` | 「去重后 **114** 条路径」 | 与 #7 同源 | ⚠️ 同上 |
| 9 | `docs/06-roadmap.md:75` | 「端点 catalog 的 `static` **72** 条收敛」 | 72 | ✅ 一致 |
| 10 | `README.md:77` | `endpoint-catalog.json`（**89** 条端点）；`live-probe-results.json`（真实账号 **16** case） | 89；`live-probe-results.json` 的 `cases[]` 实测 **16** | ✅ 一致 |
| 11 | `docs/16-endpoint-coverage.md:52-56`（历史对照表） | P0 12；「confirmed 10」；「路由不存在 **2**」 | 10 confirmed ✅；absent 2 ✅；「路由 confirmed 12（其中 10 条升级）」是把 401 历史数与最终等级混排，**口径不同不可直接比** | ℹ️ 历史表，作者已加「不要再引用旧数字」注记 |
| 12 | `docs/16-endpoint-coverage.md:115-117` | 「另有**两条**不在原 P0 清单里…确认可用的」后列 `user/info`、`getPersonalSemesterInfo`、`home/page` **3** 个端点 | 3 条 | ❌ **不一致**（「两条」vs 列 3 条；10 + 2 = 12 不闭合） |
| 13 | `docs/24-api-reference.md:1407` | 「这 10 条都是 200/10000」 | §5.1 表 10 条 `confirmed` + 第 9 条 `confirmed`（`distance/{d}`），**共 11 行标 ✅ confirmed**，而 catalog confirmed 只有 10 | ❌ **不一致**（表格内部口径：catalog 把 `distance/{d}` 记 `business-error`） |
| 14 | `docs/24-api-reference.md:56-58` | 「正文只有 **42** 个分节，其余 **72** 条分别列在 §3.7 的表（**67** 条）与表末 4 条、或 §4」 | 实测 `#### 3.x.y` 标题 **43** 个；catalog 有 25 条不在 `####` 小节里，其中 `doc_section=§3.7` 的只有 **65** 条 | ❌ 三处不一致：42 vs 43、72 vs 25、67 vs 65 |
| 15 | `docs/24-api-reference.md:1289-1315`（§3.7 表） | 「**72** 条没有独立分节：**67** 条列在下表（全部 static）…另有 **4** 条在表末」；分项合计 **67** | catalog `doc_section=§3.7` = **65** 条；逐类：`user` 表写 **12** vs catalog **10**，其余 9 类全对；72 − 65 = **7** 条差额全部来自「已有正文小节的 7 条 static」 | ❌ **不一致** |
| 16 | `docs/21-native-layer-reverse.md:1212-1220、1253、1409、1505-1506` | 「更新 **87** 个端点的 evidence」「endpoints : **87**」「**87** 个端点里 0 个命中 NORMAL_URL」 | **89**（89 条全有 `native_gateway`；`is_normal=false` 89/89） | ❌ **不一致**（87 → 89；该节是打补丁当时的快照，未回写） |
| 17 | `README.md:22`、`README.md:122`、`docs/00-overview.md:71`、`docs/06-roadmap.md:50` | 单测「**237** 条全绿」 | `client/app/src/test` 里 `@Test` 实测 **290**；findings 记录的最近一轮是 **286**（`2026-10-30-run-gate-fixes.md:14/105`，16:14），其后 `run-start-e2e-round3.md`（16:30）只描述未给总数 | ❌ **过期**（237 是 08:16 的基线，此后至少两次增长） |
| 18 | `docs/24-api-reference.md:1410` | 「**10 条**都是 200/10000，字段表都是真值」 | catalog confirmed 10 条 | ✅ 数字对（但见 #13 的表内口径问题） |
| 19 | 其它被点名的文档 | `docs/18-geetest-automation.md`、`docs/20-android-layer-reverse.md` | 均**不含**端点分级数字 | ✅ 无同类数字（`docs/20:120/124` 的「382 类」「17 条类型引用」是 dex 类计数，非端点） |

### §1.3 附带发现（数字类，不计入清单但影响可信度）

- `docs/21-native-layer-reverse.md:1228-1234` 引用的 `patch_catalog_evidence.py` 输出写的是「新增 key 集合:
  `{('native_gateway',)}`」。当前 catalog 的 cover 是 89/89，说明**补丁后来在全量上重跑过**，但该节的复核输出没有同步更新 → 与 #16 同因。
- `docs/16-endpoint-coverage.md:469` 与 `docs/16:102` 对 `homePageBaseUserInfo` 的「9 字段 / 9 个字段」自洽；`docs/16:115`
  「`user/info`（52 字段）」在 `docs/24` 亦为 52；「36 个老师」「9 条 × 19 字段」「53 字段」在 `docs/16`、`docs/24`
  与 `live-probe-results.json` 之间未见冲突。

---

## §2 docs 索引完整性

`README.md` §文档索引（40–71 行）与 `docs/` 实际内容比对：

| 项 | 结论 |
| --- | --- |
| `README.md:42` 导语 | 「`docs/` 下 **00–26**，一篇一行」——**过期**：`docs/` 现含 **27** 号文件，索引只到 26 |
| 表行数 | 26 行（`README.md:46-71`） |
| **缺漏**（docs 有、README 索引没有） | `docs/27-run-mode-availability.md`（**唯一缺漏**） |
| **多余**（README 列了、docs 不存在） | 无 |

**判定**：索引覆盖 26/27，缺 `docs/27`；导语数字与表体同时过期。

---

## §3 交叉矛盾

> 并行修订中的 `docs/17` / `docs/24` / `docs/27` 只记录现状，不下对错。

### §3.1 `destinationRun/points`（404/absent 还是「待验证」）

**主流表述（一致）**：`absent`，已定论。出现在 `README.md:20,159`、`docs/06-roadmap.md:58,70`、`docs/16:11,28,55,91,111,154,332`、
`docs/17:153,306`、`docs/22:181`、`docs/24:40,51,77,1319,1348`、`docs/25:12,23,94,123,133,562,592`、`docs/27:17,26,56,80,223,224,278,329`、
`analysis/api/endpoint-catalog.json`（`run.destination_run_points.confidence = "absent"`）。

**仍留「待验证 / 未测」残留**：

| 位置 | 原文摘要 | 状态 |
| --- | --- | --- |
| `docs/27-run-mode-availability.md:89` | 「路由 404 已 **confirmed**；`policy` 值 unconfirmed」 | ℹ️ 属 §2.1 历史假设表，`:97` 已有 `> 注（2026-10-30 补）` 说明被取代（正确写法，保留即可） |
| `docs/16-endpoint-coverage.md:90` | 划线句「~~未在必测清单：`destinationRun/points`、`{roomId}/get/five/points`、`teacher/get/student` 本轮没重测~~」 | ✅ 已划线 + `:91` 已补定论（正确写法，保留即可） |
| `docs/25-run-session-contract.md:584` | 「§3.3 端点表里**除** `destinationRun` 与 `{roomId}/get/five/points` 两条外的等级」（位于 §9.1「`docs/17` 仍然正确、本轮未推翻的部分」） | ✅ **不是矛盾**：语义是「`docs/17` §3.3 除这两条外的等级本轮未动」，而这两条恰是**被改过的**（`docs/17:306` = `absent`、`:307` = `business-error`），与 `docs/25:123` 一致。**初次阅读误判，已撤回** |

**结论**：主题级**无冲突**。`docs/25:584` 曾被本轮初稿误判为矛盾，复核后撤回（见上表）。

### §3.2 `{roomId}/get/five/points`（business-error 还是可用）

**主流表述（一致）**：`business-error`，且 App 内**死代码**、**不可用**。见 `README.md:159`、`docs/06:70`、
`docs/16:28,92,113,153,413`、`docs/17:307`、`docs/24:39,41,49,70,81,1320,1341,1364`、`docs/25:572`、
catalog `run.five_points_by_room.confidence = "business-error"`。

| 位置 | 原文摘要 | 判定 |
| --- | --- | --- |
| 全部上列位置 | 「路由+鉴权都通，业务码 10601 / -10000；仍是死代码，不能当可用端点」 | ✅ 一致 |
| `docs/24-api-reference.md:1341` | 「不是「整个 v560 没部署」——`/api/v560/get/1/distance/2` 和 `/api/v560/1/get/five/points` 都 200」 | ✅ 反证用法，正确 |

**结论**：无矛盾。

### §3.3 `choose/class` 的 body 键 `{cid, mid}`（likely 还是 confirmed）

| 位置 | 表述 | 等级 |
| --- | --- | --- |
| `docs/26-teacher-binding-contract.md:20` | 「最佳假设 `{cid, mid}`…**没有任何一条证据把 `ClassReqModel` 和 `uploadData` 连起来**」 | **likely** |
| `docs/26:61-63`（§0.1 收尾）+ `:490-492`（§10 未确认清单 #1） | 「`{cid, mid}`（`likely`），**不能当契约用**」/「字段名集合 `cid`? `mid`? … 静态推不出来」 | likely / 未确认 |
| `docs/22-client-minimal.md:74` | 「键名 `{cid, mid}` **likely**（最佳假设，不可当契约）」 | likely |
| `docs/22:103,208` | 同上「`likely`」 | likely |
| `docs/16-endpoint-coverage.md:106` | 「写操作；**body 字段名无依据**」 | 无依据（≈likely 之下） |
| `docs/16-endpoint-coverage.md:625` | 小节标题「写操作，字段名无依据」 | 同 |
| `README.md:21,71,161` | 「body 字段名被加固器抽成 native，静态不可恢复」/「必须先动态验证」 | 与 likely 自洽 |
| `docs/06-roadmap.md:34,71` | 「静态不可恢复」/ 待办 #3 Frida hook 取明文 | 与 likely 自洽 |
| `analysis/api/endpoint-catalog.json`（`teacher.student_choose_class.notes`） | 「PARAM FIELD NAMES **UNCONFIRMED**: cid/mid are inferred… Do not ship this write path before a live capture」 | unconfirmed |
| `docs/24-api-reference.md:1438` | 「`choose/class` body 字段名无依据…**不实现写操作**」 | 规避，无等级断言 |
| **`docs/16-endpoint-coverage.md:671`** | 「请求体 `{"cid": <int>}`（`CommonApiManager$getStudentList$1.java:45`，**confirmed**）」 | **❌ confirmed** |

**判定（⚠️ 措辞风险，不是文档间矛盾）**：`docs/16:671` 的 `{"cid": <int>}` 其实属于 **`§4.4` `teacher/get/student`**（老师端名单；`docs/16:637-638` 已明说「那是老师端名单接口」），
与 `choose/class` 不是同一条接口，**归属正确**；但该行写「请求体 … confirmed」而没写主语，读者若把 `§4.2`（`:625-640`，
`choose/class`「字段名未确认」）和 `§4.4` 连读，就会得出「`choose/class` body 已 confirmed」的错误结论。
所以这里的处理是**补主语**（见 P1-5），不是改等级。其余 `likely` / `unconfirmed` / 「无依据」三种措辞用词不同但方向一致
（都不可当契约），**不构成矛盾**。

### §3.4 `NeteaseCipher` 的 native 库预检（是否 false negative、是否已移除）

| 位置 | 表述 | 判定 |
| --- | --- | --- |
| `client/README.md:236` | 「**已修（2026-10-30）**：`NeteaseCipher` 的 `nativeLibraryInstalled()` 预检已删除」 | ✅ |
| `analysis/findings/2026-10-30-client-live-e2e.md:36,165-170` | 「按编排者要求删掉预检…**已修**」 | ✅ |
| `analysis/findings/2026-10-30-client-smoke-round2.md:342-349` | 「（会虚假阴性），于是**去掉预检**」 | ✅ |
| `client/app/src/main/java/com/campusrun/client/data/api/NeteaseCipher.kt:90,144-146` | `create() = createWithLoader { initialise(context) }`，`createWithLoader` 是测试注入点 | ✅ **代码已无 `nativeLibraryInstalled`**（全仓 grep 0 命中） | ✅ **代码已无 `nativeLibraryInstalled`**（全仓 grep 0 命中，唯 `client/README.md:236` 提及「已删除」） |
| `README.md:163`、`docs/00-overview.md` 等 | 只写「x86_64 没有 `libnetseckit`」，未写预检 | ✅ 无不一致 |

**结论**：**无矛盾**。「预检是 false negative」与「已移除」两件事在 `client/README.md` 与三份 findings 中口径一致，
代码侧也一致。`analysis/` 下 findings 保留「修复前」的 logcat 原文属证据记录，不算过期表述。

### §3.5 跑步是否被老师绑定硬性门禁

| 位置 | 表述 | 判定 |
| --- | --- | --- |
| `client/app/src/main/java/com/campusrun/client/ui/run/RunViewModel.kt:131` | 「Deliberately independent of `selectedTeacher`: **a missing binding does not stop a run**」 | —— |
| `RunViewModel.kt:259` | 「Teacher binding is **not checked here on purpose**」 | —— |
| `RunViewModel.kt:619-620,645-648` | 「**does not block the start**」/「**Never used to disable the button**」 | —— |
| `RunScreen.kt:603-605,617-618` | 「The teacher line is a **note, never a gate**」 | —— |
| `analysis/findings/2026-10-30-run-gate-fixes.md:12` | 「「老师绑定」不再是起跑门槛：未绑定 / `quitClass=1` 时「开始跑步」**照常可点**」 | —— |
| **`client/README.md:105`** | 「**未绑定老师时点「开始定点跑」只会提示去绑定，不启动计时。**」 | **❌ 与上 6 处矛盾**：代码与 findings 说「照常可点、只多一行可忽略提示」，此处说「不启动计时」 |

**判定（真矛盾）**：`client/README.md:105` 是**修复前**的行为（`run-gate-fixes` 之前），未随 16:14 的改动更新。
`README.md`、`docs/17`、`docs/22`、`docs/25`、`docs/26` 均未对该门禁作断言（无对立表述），因此**矛盾只存在于 `client/README.md` 与代码之间**。

### §3.6 其他跨文档矛盾（附带）

| # | 甲方 | 乙方 | 冲突点 |
| --- | --- | --- | --- |
| a | `docs/26:95/100`（2026-10-30 早）「拼 body 的 `ChooseCourseActivity.uploadData` 是 `ACC_NATIVE`」；未确认清单在 `docs/26:488-492`（§10） | `analysis/findings/2026-10-30-uploaddata-native-verify.md` §6 标记「原稿 §0 标 `confirmed` 偏高，整体降为 `likely`」 | 已在 `docs/26` 内做了降级说明，**不是矛盾**，只是 `docs/26` 正文仍存在「native 空桩」这一 stronger claim（`:95/100`）与 §0 表的 `likely` 并存 |
| b | `docs/27:83-96`（§2.1「离线答不了」） | `docs/27:14-22`（§0「已定论」） | `docs/27` 内部历史判断 vs 结论表口径不同；`:97` 已有 `> 注（2026-10-30 补）` 覆盖，**作者已处理** |
| c | `docs/24-api-reference.md:39`「`unconfirmed` = 0（`{roomId}/get/five/points` 升为 `business-error`）」 | `docs/24:1407`「这 10 条」+ §5.1 表 11 行 confirmed | 见 §1.2 #13 |

---

## §4 过期表述（「去广告」仍被写成主线目标，`docs/01`–`docs/16`）

现状：`README.md:8`、`docs/00-overview.md:59-60`、`docs/06-roadmap.md:84` 已明确「去广告不在交付范围，仅历史归档」。
但 `docs/01`–`docs/16` 中仍有多处把去广告当作**待执行目标 / 下一步**的表述：

| # | 位置 | 原文摘要 | 性质 |
| --- | --- | --- | --- |
| 1 | `docs/00-overview.md:46` | 「**分析或去广告主要围绕四处**：」——当前定位句，未加「历史」限定 | P1 过期 |
| 2 | `docs/00-overview.md:48-50` | 同上四条的 1（广告聚合层）/ 2（服务端广告配置）/ 3（广告 SDK 自身）——**三分之二是广告** | P1 过期 |
| 3 | `docs/archive/11-ad-removal-plan.md:3` | 「目标是给后续 Frida / LSPosed 实现一份**能直接照着做的 Hook 计划**」 | P2 历史文档，但**文首无归档横幅** |
| 4 | `docs/archive/11-ad-removal-plan.md:912` | 「**下一步应先做** P-1 探针和 V0 基线，不要直接上 P3/P5」 | P2 同上 |
| 5 | `docs/archive/11-ad-removal-plan.md:913-925`（§9 实施检查清单） | 9 个未勾选 `- [ ]` 行动项（「在真 ARM64 设备上跑通 §4.1 探针」等） | P2 同上 |
| 6 | `docs/archive/11-ad-removal-plan.md:1-2` | 标题 + 「本文只使用…目标是…」——无「已归档、不再维护」字样 | P2 同上 |
| 7 | `docs/archive/05-patch-strategies.md:1-3` | 标题「**去广告路线与取舍**」+「## 路线 A：运行时 hook（**推荐**）」 | P2 历史文档，无归档横幅 |
| 8 | `docs/archive/05-patch-strategies.md:67` | 「建议先做只读 MVP：登录、用户信息、跑步记录、首页。」——与当前交付（跑步 + 老师 + 个人信息）**口径不同**，属早期规划 | P2 |
| 9 | `docs/archive/03-ad-architecture.md:89-97`（「可下手的 hook 点」表） | 7 行 hook 目标（「待脱壳确认返回类型」等） | P2 历史文档，无归档横幅 |
| 10 | `docs/archive/03-ad-architecture.md:99-105`（「推荐顺序」）/`:114` | 「先跑它，拿到真实方法签名，**再改** `tools/frida/block-ads.js` 里的目标列表」 | P2 同上 |
| 11 | `docs/archive/02-ad-inventory.md:1-3` | 标题「广告 SDK 与组件清单」，**无归档横幅**；正文为纯清单 | P3（清单本身仍是有效历史） |
| 12 | `docs/01-packing-and-shell.md:5` | 「直接 `jadx` 或 `apktool` 只能得到壳类，**不能据此判断广告逻辑**」——把「判断广告逻辑」当成分析目的 | P3 |

**已正确标注的（不列为问题，供对照）**：`README.md:48/49/51/57`（四条都写了「**历史产物（去广告研究，已归档）**」）、
`README.md:8`、`docs/00-overview.md:59-60`、`docs/06-roadmap.md:84`、`docs/06-roadmap.md:85`（`docs/archive/05` 引用）。

**建议**：`docs/archive/02`、`docs/archive/03`、`docs/archive/05`、`docs/archive/11` 四篇在**文首**各加一行归档横幅（与 README 表里的一致），
`docs/00-overview.md:46-50` 的「分析或去广告主要围绕四处」改成「历史分析曾围绕广告…；当前攻击面见 `docs/24`」。

---

## §5 悬空引用

方法：把 `README.md` + `docs/*.md` 里**所有**反引号路径与 markdown 链接取出，剥离 `:行号` 后缀后逐个 `os.path.exists()`；
`docs/NN` 短形式按 `docs/NN-*.md` 展开匹配；`client/.../X.kt` 省略号形式按**文件名**在 `client/` 全树匹配。
共 169 个去重目标，**1 个悬空**：

| # | 位置 | 引用 | 实际 |
| --- | --- | --- | --- |
| 1 | `docs/27-run-mode-availability.md:287`（终态复核时点位置；首次扫到在 `:245`，该文件 `:240-246` 期间被并行修订移动过） | `` `docs/16/21/24/25/26` `` | 目录 `docs/16/` 不存在；应为 5 个独立编号。**并行修订中的文件，仅记录** |

**已确认存在、此前疑似悬空但实为「省略号路径」（不计入）**：
`client/.../ApiEnvelope.kt`、`client/.../ConfirmedEndpoints.kt`、`client/.../SportsWorldApi.kt`（`docs/14`、`docs/24`）、
`client/.../CommonApiManager.kt`（`docs/24:1369`）、`tools/secprobe/.../SpyContext.kt`（`docs/13:47`）——省略号只是缩写，
目标文件都真实存在（如 `tools/secprobe/app/src/main/java/com/campusrun/secprobe/SpyContext.kt`）。

**野引用（存在但行号已对不上的）**——`docs/27:223` 引 `docs/25:80`、`docs/27:224` 引 `docs/25:496`：
`docs/25:80` 现为 `### 1.1 policy 的来源链`（靠前 ~2 行可接受）；`docs/25:496` 现落在 §6.x 正文，**定位已偏**（§10 的 open 项在 `:590-592`）。
同一个文件里 `docs/27:223-224` 是按**旧版 `docs/25` 行号**写的。

**`analysis/findings/*.md` / `analysis/api/*.json` / `.http.txt`**：全部存在（含 catalog `live_probe.probe_out` 的 21 个样本文件）。

**`docs/archive/04` 的路径笔误（4 条，均为「路径串确实存在于字符串表，但写错了路由段」）**——这是本轮唯一发现的**内容级**路径错误，
不是悬空（它们本来就不是可点击引用）：

| # | `docs/archive/04` 行 | 写作 | 字符串表/字符串池真实值 | 证据 |
| --- | --- | --- | --- | --- |
| 1 | `docs/archive/04-api-and-third-party-client.md:82` | `/api/topic/v70380/details` | `/api/v70380/topic/details` | `analysis/strings/libapp.strings.txt:19339`；catalog `doc_section`/`path` 同 |
| 2 | `docs/archive/04:83` | `/api/topic/v70380/status` | `/api/v70380/topic/status` | `libapp.strings.txt:1230` |
| 3 | `docs/archive/04:113` | `/api/v70310/message/competitionListP` | `/api/v70310/message/competitionList`（`P` 是 Flutter 符号后缀污染） | `libapp.strings.txt:19444` 上下文紧邻 `_MaterialTextSelectionHandleControls…` 等符号；catalog 用无 `P` 版本 |
| 4 | `docs/archive/04:73`、`:75` | `/api/comment/v70320/publish`、`/api/comment/v70370/publish` | 两条路径在 `libapp.strings.txt` 与 catalog 中**都不存在**（catalog 的 publish 只有 `/api/v70390/community/dynamic/publish`） | 全量 grep 0 命中 |

**`client/.../Xxx.kt`**：`client/app/src/main/java` 下被引用的 Kotlin 文件（`RemoteTeacherRepository.kt`、`GeeTestActivity.kt`、
`RunPolicy.kt` 等 40+ 个）**全部存在**；唯 `docs/archive/11` 里的 `AdManager.kt`、`AdvertiseControl.kt` 是**反编译类**（非本仓库文件），
写作反引号会被读成路径，属措辞问题不属悬空。

---

## §6 建议修改清单

> **【复核 2026-10-30T17:01:28+08:00 → 17:03 二次校正】** 下列行号已对 mtime（17 号 16:51:34 / 24 号 16:54:32 / 25 号 10:07:27 / 27 号 16:53:53）重新
> `grep -n` 定位一遍；`docs/17`/`docs/24`/`docs/27` 若有他人在改，命中即视为「并行修订中」并只保留「待确认」标注。
> 复核结果：**除 `docs/27` 的 `docs/16/21/24/25/26` 引用从 `:245` 移到 `:287`、`docs/16` 的「另有两条」从 `:114` 校正为 `:115` 外，
> 其余条目行号全部有效、内容均未被并行修订覆盖**（`docs/24` 的 §3.7 三处口径、§5.1 第 9 行、`client/README.md:105`、
> 四处「237」、`docs/21` 的「87」在 17:03 重查时仍是原样）。

### P0（对外口径错误 / 硬矛盾）

| # | 位置 | 改成 | 复核 |
| --- | --- | --- | --- |
| P0-1 | `client/README.md:105`「未绑定老师时点「开始定点跑」**只会提示去绑定，不启动计时**」 | 「未绑定老师时**照常可以开始跑**，按钮上方只多一行可忽略提示「未绑定老师，本次成绩不会记入课程」（`RunViewModel.UNBOUND_NOTE`）；绑定只影响成绩归属，不是起跑门禁。」 | [复核: 行号有效] 内容与 `RunViewModel.kt:619-620/645-648`、`run-gate-fixes.md:12` 冲突，**未被覆盖** |
| P0-2 | `README.md:42`「`docs/` 下 **00–26**，一篇一行」 | 「`docs/` 下 **00–27**（缺 07 与 19）…」（并补 `docs/27` 行，见 P0-3） | [复核: 行号有效] |
| P0-3 | `README.md:71`（`docs/26` 行之后） | 新增一行：`` \| `docs/27-run-mode-availability.md` \| 定点跑可用性：`policy` 下发与取点路由的实测结论 \| 服务端不下发 `policy=2`、`destinationRun/points` 带鉴权仍 404；能走的是随机/顺序跑 `distance/{d}` \| `` | [复核: 行号有效，`docs/27` 存在未索引] |
| ~~P0-4~~ | ~~`docs/25-run-session-contract.md:584`~~ | **撤回**：该句在 §9.1「`docs/17` 仍然正确、未推翻的部分」里，意思是「`docs/17` §3.3 除这两条外的等级保持不变」，不是「这两条等级待定」；与 `docs/17:306-307`（已分别标 `absent` / `business-error`）完全一致。**无需修改** | [复核: 行号有效；**判定已撤回**] |
| P0-5 | `docs/16-endpoint-coverage.md:115`「另有**两条**不在原 P0 清单里」 | 「另有**三条**…」（`user/info`、`getPersonalSemesterInfo`、`home/page`） | [复核: 行号已从 `:114` 校正为 `:115`；`docs/16` mtime 15:41:59 未动，是我首次记偏 1 行] |
| P0-6 | `docs/21-native-layer-reverse.md:1212/1220/1253` 的 **87** | **89**，并在同处加一句「（87 为打补丁当时的快照；现 catalog 已是 89 条，`native_gateway` 覆盖 89/89）」 | [复核: 行号有效] |

### P1（口径/计数不一致，影响交叉引用可信度）

| # | 位置 | 改成 | 复核 |
| --- | --- | --- | --- |
| P1-1 | `docs/24-api-reference.md:56-58`「正文只有 **42** 个分节，其余 **72** 条分别列在 §3.7 的表（**67** 条）与表末 4 条、或 §4」 | 「正文 **43** 个分节；其余 **25** 条按 catalog `doc_section` 分布为 §3.7 **65** 条 + 表末 4 条 + §4 的 3 条（`campusZoneList`/`destinationRun`/`five/points`）…」（数字须与 catalog 的 `doc_section` 字段对齐，或反过来修正 catalog） | [复核: 行号有效] **并行修订中（mtime 16:54）** |
| P1-2 | `docs/24-api-reference.md:1289-1292`（§3.7 导语）+ `:1311`（`user` 行） | 导语「**72** 条没有独立正文分节：**67** 条列在下表」→ 按 catalog `doc_section` 应为「**65** 条列在下表」（72 条 `static` 中有 **7** 条已有正文小节：`§3.2.2`、`§3.2.3`、`§3.2.7`、`§3.3.4`、`§3.4.6`、`§3.5.1`、`§3.5.7`；72−7=65）；`user` 行 **12 → 10**——该行把 `/api/v70300/user/homePageBaseUserInfo` 与 `/api/v70380/user/homePageExtendedInfo` 算进 §3.7，但这两条**各有正文小节**（`§3.2.2` / `§3.2.3`，catalog `doc_section` 同），属重复计数；改后 9 类合计 = 65，与 catalog 对齐 | [复核: 行号有效] 并行修订中 |
| P1-3 | `docs/24-api-reference.md:1404`（§5.1 第 9 行 `distance/{distance}` 标 ✅ confirmed）与 `:1407`「这 10 条」 | 统一：要么把该行改为「✅ 可用（catalog 记 `business-error`，`sign` 正确时 200/10000）」，要么把 `:1407` 改为「这 10 条 + `distance/{d}`（口径不同）」 | [复核: 行号有效] 并行修订中 |
| P1-4 | 单测数字：`README.md:22`、`README.md:122`、`docs/00-overview.md:71`、`docs/06-roadmap.md:50` 的 **237** | 用最近一次全量结果（`run-gate-fixes.md` 的 **286**）；并在 `run-start-e2e-round3.md` 后补一次全量跑再定稿 | [复核: 行号有效] 行号全部命中；**内容未更新** |
| P1-5 | `docs/16-endpoint-coverage.md:671`「请求体 `{"cid": <int>}`（…，**confirmed**）」 | 明确主语：「**`getStudentList`** 的请求体 `{"cid": <int>}` … confirmed；注意**不是** `choose/class` 的 body（后者键名为 `likely`、不可当契约，见 §4.2 与 `docs/26` §0.1）」 | [复核: 行号有效] |
| P1-6 | `docs/00-overview.md:46-50`「分析或去广告主要围绕四处」 | 「**历史**分析（含已归档的去广告研究）曾围绕四处」；并注明当前攻击面见 `docs/24`/`docs/25` | [复核: 行号有效] |
| P1-7 | `docs/27-run-mode-availability.md:287`「`docs/16/21/24/25/26`」 | 展开为 `` `docs/16`、`docs/21`、`docs/24`、`docs/25`、`docs/26` `` | [复核: 行号有效（首次扫到在 `:245`，该文件被并行修订移动过，已按 17:01 的 `:287` 定位）] 并行修订中 |

### P2（历史文档标注 / 低风险清理）

| # | 位置 | 改成 | 复核 |
| --- | --- | --- | --- |
| P2-1 | `docs/archive/11-ad-removal-plan.md:1-3`（标题下方） | 插入 `> **历史产物（去广告研究，已归档）**：去广告已不在交付范围，本文仅存证，不再维护。` | [复核: 行号有效] |
| P2-2 | `docs/archive/05-patch-strategies.md:1-3` | 同上横幅（「去广告路线与取舍」标题下） | [复核: 行号有效] |
| P2-3 | `docs/archive/03-ad-architecture.md:1-3` | 同上横幅 | [复核: 行号有效] |
| P2-4 | `docs/archive/02-ad-inventory.md:1-3` | 同上横幅 | [复核: 行号有效] |
| P2-5 | `docs/archive/11-ad-removal-plan.md:912-925`（「下一步应先做 P-1 探针…」+ §9 检查清单） | 段首加「（**以下为历史计划，不执行**）」；或把 `- [ ]` 全部改为 `- [x] ~~…~~（已放弃）` | [复核: 行号有效] |
| P2-6 | `docs/archive/03-ad-architecture.md:99-105、114`（「推荐顺序」「再改 `block-ads.js`」） | 同 P2-5 的批注方式 | [复核: 行号有效] |
| P2-7 | `docs/27-run-mode-availability.md:223-224` 的 `docs/25:80` / `docs/25:496` 行号 | 改成 `docs/25` §1.1 / §10（`:590-592`），或改为不依赖行号的 §编号引用 | [复核: 行号有效，`docs/25:496` 已偏移] 并行修订中 |
| P2-8 | `docs/24-api-reference.md:44-54` 的「Java 侧独有 25 条」 | 附一份可核对的路径清单（`analysis/api/` 下新 JSON），否则 114 这个数永远无法自证 | [复核: 行号有效] 并行修订中 |
| P2-9 | `analysis/api/endpoint-catalog.json` 的 `generated_at: "2026-10-29"` | 改为 `2026-10-30`（文件 mtime 已是 10-30 09:58，内容含 10-30 的 live_probe 与统一轴） | [复核: 行号有效（`generated_at` 字段）] 属 catalog 自身元数据漂移。**注意：本轮为只读审计，未改** |
| P2-10 | `docs/archive/04-api-and-third-party-client.md:82` | `/api/topic/v70380/details` → **`/api/v70380/topic/details`** | [复核: 行号有效] |
| P2-11 | `docs/archive/04-api-and-third-party-client.md:83` | `/api/topic/v70380/status` → **`/api/v70380/topic/status`** | [复核: 行号有效] |
| P2-12 | `docs/archive/04-api-and-third-party-client.md:113` | `/api/v70310/message/competitionListP` → **`/api/v70310/message/competitionList`**（去掉 Flutter 符号污染的 `P`） | [复核: 行号有效] |
| P2-13 | `docs/archive/04-api-and-third-party-client.md:73,75` | `/api/comment/v70320/publish`、`/api/comment/v70370/publish` 全仓 0 命中 → 先复核 `libapp.strings.txt`，确认后再删或转 `unconfirmed` 并注明来源 | [复核: 行号有效] |
| P2-14 | `docs/archive/04-api-and-third-party-client.md:1-5` | 加一行「路径清单来自字符串池/AOT，**未做路由探测**；现行权威清单是 `analysis/api/endpoint-catalog.json` + `docs/24`」——避免被当成可用端点表 | [复核: 行号有效] |
| P2-15 | `docs/18` / `docs/20` | 无端点分级数字，未发现同类问题；**无需修改** | [复核: 无受影响行] |

---

## §7 一句话总结

真相源（catalog 89 = 10/72/3/2/2/0）与 `README`、`docs/00`、`docs/06`、`docs/16`、`docs/24` 的**主数字全部一致**；
真正需要动手的是四类：**`client/README.md:105` 的起跑门禁已过时**、**`README.md:42` 的 00–26 与缺 `docs/27`**、
**`docs/21` 的 87 → 89**、**`docs/24` §3.7 的 42/72/67 三处口径与 catalog `doc_section` 对不上**；
其余为历史文档归档横幅（`docs/archive/02/03/05/11` 四篇缺文首标注）与 `docs/archive/04` 的 5 条路径笔误（2 条 `topic` 段序、1 条 `competitionListP`、2 条 `comment/publish` 无据）。

---

## §8 未做的事（边界声明）

- 未运行 `./gradlew`，未验证「单测 237/286」哪个是当前真实值（只统计了 `@Test` 源码数 = 290）。
- 未打开 APK / dex / .so，未复核任何**代码级**事实（如 `RunEndStartViewModel.java:53` 的 `type=3`）。
- 未验证 `docs/24` 的「Java 侧独有 25 条」路径清单（catalog 里没有这 25 条，无从自证）。
- 未改任何文件；`analysis/findings/2026-10-30-deliverable-audit.md` 是本轮唯一写入。
