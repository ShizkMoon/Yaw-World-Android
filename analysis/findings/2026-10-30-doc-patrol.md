# 文档一致性巡逻（第二轮）：全局旧结论扫描与修正

日期：2026-10-30。范围：`docs/**/*.md`、`README.md`、`client/README.md` 里**陈述事实**的地方。
不改 findings（证据原文）、不改 `client/` 源码、不改 `docs/18`/`docs/21`、不 git commit、不碰设备。

**一句话：** 上一轮遗留的两处（`docs/27` §0 #4 + §6 #1/#2、`docs/16:110`）已改成定论；全局扫描 9 组旧说法，
在 8 个文件里修掉 23 处；另有 5 项按「只改事实陈述 / 不动 §1–§4 分析」的约束列成 `TODO(待确认)` 交编排者定。

---

## 1. 逐处改动

| 文件:行 | 旧说法 | 新说法 | 依据文件 |
| --- | --- | --- | --- |
| `docs/27-run-mode-availability.md:17`（§0 问题 4） | `destinationRun/points` 8 变体全 404｜等级 **confirmed** | 补「带真 token + 真 `sign` 复现同一 404（同轮 g0/g1/g2/g3/k2/k3 全 200）→ 不是鉴权/不是缺 sign/不是写法」｜等级改 **absent（路由不存在，已定论）** | `2026-10-30-run-points-probe-authed.md` §B.2/§C.2 |
| `docs/27-run-mode-availability.md:226`（§6 #1） | 本账号 `policy` 与 `runAreaModels` **待实测** | 已定论：`runMode 0–9` 只回 `policy ∈ {0,1}`（仅 `runMode=1` 回 1），`runAreaModels` 十次全 `null` | 同上 §D 第 3 点；`probe-out/20261030-094135/`、`…-094106/` |
| `docs/27-run-mode-availability.md:227`（§6 #2） | 「服务端下线」还是「本跑区没开」**待实测** | 已定论（本账号口径）：本服务端不下发 `policy=2`，四个校区 id 结果相同 | 同上（`probe-out/20261030-094106/`） |
| `docs/27-run-mode-availability.md:228`（§6 #3） | 「修正后的七字段 `distance/{d}` 请求是否还 10137」列为待测 | 划线 + **已定论**：真 `sign` → 200/10000、5 个点；且「七字段」前提不必要，只有 `sign` 必须对 | 同上 §B.2 k2/k3 |
| `docs/27-run-mode-availability.md:229`（§6 #4） | 「`uuid` 是否必须 36 位」列为待测 | 划线 + **已定论**：`uuid=""` + 真 `sign` → 200/10000（u2 的 10603 是限流，不是参数错误） | 同上 §C.1 |
| `docs/16-endpoint-coverage.md:110`（§0.2 #9） | 实测列「— 未重测（上轮 404）」 | 实测列改 **❌ 404（定论路由不存在）**，说明列 `absent` + 替代入口 | 同一行第 3 列已是 `❌ 404`；`docs/16` §2.1 |
| `docs/16-endpoint-coverage.md:327-329`（§2.1 尾） | `campusZoneList` 的两条替代「哪个能替代取决于响应内容，**目前没有样本**」 | 两条替代**都已实测**：`zonelist` 200/10000 四条、`getGeoFenceForRun` 200/10000 37 点；`campusZoneList` 仍 `absent` | `docs/16` §2.5/§2.6；`2026-10-30-live-probe.md` §7/§8/§9 |
| `docs/17-location-and-run-contract.md:304`（§3.3 表） | `campusZoneList`｜「confirmed（端点）/ **unconfirmed（字段）**」 | **`absent`（线上 404，与伪造路径逐字节同构；替代 `GET v61101/campus/zonelist`，无多边形）** | `docs/16` §2.1、`live-probe.md` §7 |
| `docs/22-client-minimal.md:248`（§5 尾） | 「**字段与业务语义仍未确认**，需要 token 恢复后跑一次真实请求」（指 `v70390/user/info`、`v41/getPersonalSemesterInfo`） | 补注：两条都已在真实会话下 200/10000（52 字段／body 被忽略），本节保留作历史 | `docs/16` §0.2；`2026-10-30-live-probe.md` |
| `docs/24-api-reference.md:1023-1032`（§3.4.7 实测结论） | 「缺 `runAreaId`/`runec`/`sign`…**必须活在跑步会话里，不能离线取点位**」；「响应结构仍是 `static`，**没有成功样本**」 | 10137 只缺正确 `sign`（离线可算、与 path 绑定）；`runAreaId`/`uuid`/`runec` 均无影响 → **不需要活的跑步会话**；响应形状已由真值确定 | `2026-10-30-run-points-probe-authed.md` §B.2/§C.1/§E |
| `docs/24-api-reference.md:1018`（§3.4.7 字段表） | `pointsResModels`｜「**五个点**（字段名与语义不符）」 | 打卡点数组；3 次样本每次 5 个（**不能断言恒为 5**），`glon/glat` GCJ-02、`lon/lat` WGS-84 | 同上 §E |
| `docs/24-api-reference.md:1404`（§5.1 步骤 9） | 依赖「进跑步会话（`runAreaId`/`runec`/`sign`）」｜状态 ❌ business-error（10137）｜后果「无法起跑」 | 依赖改「正确 `sign`（离线可算；无需跑步会话）」｜状态 ✅ confirmed（`sign=""` 或 sign 与 path 不匹配时仍 10137） | 同上 §B.2/§C.1 |
| `docs/24-api-reference.md:1411`（§5.2 缺口列表） | 「`distance/{d}` **缺跑步会话参数**…响应结构仍无成功样本」 | 「**参数已全部实测**，只需 `sign` 正确（离线可算、与 path 绑定）」，并补 10603 限流 | 同上 §B.2/§E |
| `docs/24-api-reference.md:1448`（§5.3） | 「**不要先做起跑**（3.4.7 只能拿到 10137）」 | 「（3.4.7 的 `sign` 已能离线算、接口已 confirmed；起跑前真正缺的是「拿什么坐标」与上传链）」 | 同上 |
| `docs/06-roadmap.md:58`（§二 进行中） | 「定点跑取不到点｜剩下两种可能 (a)/(b)」 | **已定论**：(a) 成立、(b) 否定；两条路都堵死（见 ① ②），无客户端动作 | `2026-10-30-run-points-probe-authed.md` §B.2/§C.2/§D |
| `docs/06-roadmap.md:59`（§二 进行中） | 「10137｜`sign`/`runAreaId`/`uuid` 三项与静态实现都不符」 | **已定论**：唯一变量是 `sign`（与 path 绑定）；`runAreaId`/`uuid`/`runec` 均无影响 | 同上 §B.2/§C.1 |
| `docs/06-roadmap.md:69`（§三 待做 #1） | 带真实会话完成 `distance` 判定（未做） | 划线 + **已完成（2026-10-30 09:30）**，10137 唯一成因 = `sign` | 同上 |
| `docs/06-roadmap.md:70`（§三 待做 #2） | 定点跑取点的正确路由（未做） | 划线 + **已定论：线上没有这条路由**（`type=3` → 404） | 同上 §B.2 |
| `docs/13-netease-whitebox-and-licence.md:137`（§仍未确认） | 「服务端是否接受我们这份 `headerSign`」（未验证） | **已确认**：客户端自生成 `headerSign` 被网关接受，`login`/`user/info`/`student/get/class`/`recordssummary` 全 200/10000 | `2026-10-30-client-live-e2e.md` §3 |
| `client/README.md:60`（验证边界） | 「仍未验证的是服务端是否接受这套签名」 | 服务端接受度**已确认**（真机 live 四项 200/10000） | 同上 §3 |
| `client/README.md:233`（未确认/TODO 第 1 条） | 「`headerSign` 的服务端接受度…还没有真实账号验证」 | 划线 + **已解决（2026-10-30）** | 同上 §3 |
| `client/README.md:134`（Live 契约表·绑定） | 「请求体字段**待抓包确认**」（未给等级） | 「请求体键名 `{cid, mid}` 为 **`likely`**（静态到此为止，需一次明文抓包）」——与 `docs/22:74`/`docs/26:20` 同一措辞 | `docs/26` §0.1；`2026-10-30-uploaddata-native-verify.md` §6.1/§6.3 |
| `client/README.md:140`（Live 契约表·学期汇总） | 「请求体**待确认**」 | body `{sid}` 已实测 200/10000（**`sid=0` 返回全零，要传当前 sid**） | `docs/16` §0.2 #2；`live-probe.md` |

> `client/README.md:132`（解绑 `cancel/class`「请求体待确认」）**保留不改**：`docs/26:25` 明确「服务端是否要求 body **unconfirmed**」，新旧不冲突。

---

## 2. 扫了哪些模式、命中多少处、改了多少处

扫描范围：`docs/**/*.md` + `README.md` + `client/README.md`（**排除** `docs/21`、`docs/18`，以及 `client/` 源码）。命令一律 `grep -rn`。

| # | 模式（旧说法） | 命中文件 | 原始命中行 | 已改 | 保留 / 改在哪 |
| --- | --- | --- | --- | --- | --- |
| --- | --- | --- | --- | --- | --- |
| 1 | `destinationRun/points` 被当成**在线 / confirmed / 待验证**、或「必须活跑步会话」 | `docs/16/17/22/24/25/27`、`README`、`client/README` | 27 | **7**：`docs/27:17`、`docs/24:1029-1032`、`:1404`、`:1411`、`:1448`、`docs/06:58`、`:70` | 其余已是 `absent` /「无回退」的正确表述（噪声） |
| 2 | `runAreaId` / `uuid` / 七字段组合是 10137 的**并列可疑项 / 待测** | `docs/06/16/25/27`、`README`、`docs/22` | 13 | **4**：`docs/06:59`、`:69`、`docs/27:228`、`:229` | `docs/25:26/472`、`docs/16:87/365-367`、`docs/22:152`、`README:160` 已写「已排除」；`docs/27:136`「三疑」是当时状态的历史陈述——见 §3 TODO-1 |
| 3 | `campusZoneList`「未重测 / 字段 unconfirmed」 | `docs/16/17/24/27`、`client/README` | 31 | **3**：`docs/16:110`、`:327-329`、`docs/17:304` | `docs/24` §4.1、`docs/27:23`、`client/README:138` 已是 404/`absent` |
| 4 | `pointsResModels` 不存在 / 点位键未知 | `docs/16/17/22/24/25`、`client/README` | 12 | **1**：`docs/24:1018`（「五个点」→「数组，3 次样本每次 5 个」） | 其余已写 `pointsResModels[]` + `glon/glat` 优先 |
| 5 | `choose/class` 键名写成 confirmed / 笼统「待抓包」 | `docs/16/22/24/26`、`README`、`client/README` | 38 | **1**：`client/README:134` → **`likely`** + 出处 | 其余已是 `likely`/`unknown`/「推断」；`docs/16:629-639` 明写「猜测」 |
| 6 | 客户端 `headerSign` 预检 / `nativeLibraryInstalled` 问题 | `client/README`、`docs/13`、`README:163` | 4 | **3**：`docs/13:137`、`client/README:60`、`:233` | `client/README:234` 是「已修」记录；`README:163` 是 x86_64 无 so 的真实限制 |
| 7 | 分级数字（unconfirmed 2 / absent 1 / business-error 1 等） | `README:19`、`docs/00:69`、`docs/06:40`、`docs/24:34-52` | 6 | **0** | **与 catalog 实测一致**：数 `analysis/api/endpoint-catalog.json` 得 `confirmed 10 / static 72 / routed 3 / absent 2 / business-error 2`，`unconfirmed` 0，合计 89 |
| 8 | `headerSign` 服务端接受度「未验证」 | `client/README`、`docs/13` | 3 | **3**（与 #6 同一批行，不重复计） | — |
| 9 | `v70390/user/info` / `v41/getPersonalSemesterInfo` / `recordssummary` 「字段或请求体未确认」 | `docs/22:248`、`client/README:140` | 2 | **2** | 均已在真实会话下 200/10000 |
| 10 | （补充扫描）`runModePolicy` / `policy` / `runAreaModels` 「待实测」 | `docs/27:226-227` | 2 | **2** | 已是定论（本账号口径） |

**合计：扫了 10 组模式，覆盖 13 个文件**（`README` + `client/README` + `docs/00/06/13/16/17/22/24/25/26/27`，
排除 `docs/18`/`docs/21`）。原始 `grep` 命中以行计：模式 1 = 27、2 = 13、3 = 31、4 = 12、5 = 38、6 = 4、7 = 6；
逐条读过正文后**真正过时的只有 23 处**，其余是「已经写对」的表述（噪声命中）。


**改了 23 处**：`docs/27` 5 处、`docs/16` 2 处、`docs/17` 1 处、`docs/22` 1 处、`docs/24` 5 处、
`docs/06` 4 处、`docs/13` 1 处、`client/README` 4 处。逐行对照见 §1（23 行表；`docs/16:327-329` 那一行覆盖 3 行原文）。

files modified（仅这些）：

```
client/README.md
docs/06-roadmap.md
docs/13-netease-whitebox-and-licence.md
docs/16-endpoint-coverage.md
docs/17-location-and-run-contract.md
docs/22-client-minimal.md
docs/24-api-reference.md
docs/27-run-mode-availability.md
```

---

## 3. `TODO(待确认)` —— 拿不准、留给编排者定的

| # | 位置 | 为什么没改 | 需要编排者决定 |
| --- | --- | --- | --- |
| TODO-1 | `docs/27` §1（`:83-96`「离线答不了」）、§3.2（`:125-136`「唯一一条真 10137」）、§4.3 问题段（`:177`）、§4.1 表风险列（`:156`） | 本轮授权的范围是「只改 §0 #4 与 §6 #1/#2 的等级与措辞，§1–§4 的分析不动」。但 §1 的「离线答不了」与 §3.2 的「10137 不能归因到任何单一字段」在带鉴权实测之后已**部分过时**（sign 是唯一变量；`docs/16:399-402`、`docs/25` 已据此改写）。§4.3 问题段「本账号当前 `policy` 又无法离线确定」也已过时。 | 是否授权把 §1/§3.2/§4.3 的「过时结论句」加上「（已被 2026-10-30 带鉴权实测取代，见 §0 #8/#9）」的前向注记，而不改动分析正文 |
| TODO-2 | `docs/25:211` 的 §2.3「同构接口」行（`docs/17:152` 同样一句） | `docs/17` §2.3 说 `destinationRun/points` 与 `distance` 是「同构接口」（共用 `requestFivePoint$1`、同一 sign 算法）。这**说的是客户端请求形状**，不是「路由可用」；如果只读字面容易误读成「这条也能取点」。 | 是否在 `docs/17:152` 加半句「（`destinationRun/points` 线上 404，见 §3.3）」 |
| TODO-3 | `docs/24:1027-1028`（§3.4.7 证据行保留 `analysis/api/probe-out/20261030-055551/09-p10-five-points.http.txt`） | 该样本是 **10137 的那一轮**，不是成功样本；新加了 §E/§B.2 的证据指路，但原「原文」行没换（换掉会丢失 10137 的原始凭证）。 | 是否在证据行后面追加 `analysis/findings/2026-10-30-run-points-probe-authed.md` §B.2（成功样本） |
| TODO-4 | `docs/27` §0 表 #4 的「证据」列原本引 `2026-10-30-run-points-probe-authed.md` 之外的 `probe-out` 路径 | 本轮已在原路径后**追加**带鉴权复现的 `probe-out/20261030-093041/05-k1` 与 findings 指路；**没有删**任何原有证据路径。若编排者要求证据列只保留一个权威源，需要再收一次。 | 是否统一成「findings §B.2/§C.2 为唯一权威，probe-out 路径只留 1 条」 |
| TODO-5 | 全仓 `runModePolicy` 的 `policy` 取值语义（`0 随机 / 1 顺序 / 2 定点`） | 已实测只观测到 `{0,1}`；`policy=2` 的语义**仍只有静态证据**（`RunCreditFragment` 分发）。若换账号/换时间观测到 2，`docs/27` §0 #9 的「本服务端不下发」需要重写。 | 是否需要一条「如何验证 policy=2 存在」的 runbook（换学校账号 / 白名单窗口） |

**没有做的事（本轮边界）：** 未改 findings 原文、未改 `client/` 源码、未改 `docs/18`/`docs/21`（mtime 仍是 05:46/05:49，本轮未触碰）、
未碰设备、未发网络请求、未 git commit。

**验证方式：** 所有「新说法」均可回溯到 `analysis/findings/2026-10-30-run-points-probe-authed.md`
（§B.2/§C.1/§C.2/§D/§E）或 `analysis/findings/2026-10-30-live-probe.md` / `2026-10-30-client-live-e2e.md` §3；
分级数字用 `python3 -c` 直接数 catalog 复核过（`confirmed 10 / static 72 / routed 3 / absent 2 / business-error 2`，共 89）。
