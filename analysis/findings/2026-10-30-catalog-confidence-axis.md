# catalog `confidence` 分轴修正（2026-10-30）

## 1. 为什么要分轴

`analysis/api/endpoint-catalog.json` 与 `docs/24-api-reference.md` 此前**自相矛盾**：

| 产物 | 统计（修前） |
| --- | --- |
| `endpoint-catalog.json` | confirmed **79** / unconfirmed 8 / absent 1 / business-error 1 |
| `docs/24-api-reference.md` | confirmed **10** / business-error 1 / routed 4 / absent 2 / static 97（114 条口径） |

根因不是谁算错，而是两份产物用了**两条不同的轴**却共用 `confirmed` 这个词：

- **旧 catalog 轴**：「路径字符串在 Dart AOT 里确认存在」——`libapp.so` 的 AOT 快照里有这次调用。
  79 条里 69 条属于这一类（`asm` 指向 `sportworld_flutter/api/**`）。
- **服务端轴**（`docs/24`、`docs/16` 用的）：「真发过请求并拿到 HTTP 200 + `error=10000`」，只有 10 条。

同一个词指两件事，读者没法判断某个 `confirmed` 能不能照着写 parser。修法是让 catalog 全面改到
服务端轴，并把轴定义写进文件本身——新增顶层字段 `confidence_axis`（一段中文说明，人与机器都能读），
与 `docs/24` §0 的表逐字一致：

- `confirmed` = 有真实请求/响应证据（该条 `evidence.live_probe` 必须存在）；
- `static` = 只有反编译/字符串池/AOT 证据（细分见 `evidence.static_basis`：`dart_aot` / `dex` / `dart_aot+dex`）；
- `routed` = 路由存在（401 `ClientParameterException` 或 500 版本号错误回显 path）但未鉴权验证；
- `absent` = 404 路由不存在；
- `business-error` = 路由与鉴权都通但业务码拒绝（如 10137 请求不合法）；
- `unconfirmed` = 未鉴权成功、也没有成功样本（从未探测过路由，或写操作/跨域刻意未测）。

## 2. 改了多少

| 项目 | 修前 | 修后 |
| --- | --- | --- |
| 总条数 | 89 | **89**（未变） |
| `confirmed` | 79 | **10** |
| `static` | 0 | **72**（`dart_aot` 69 + `dex` 3） |
| `routed` | 0 | **3** |
| `unconfirmed` | 8 | **2** |
| `absent` | 1 | 1 |
| `business-error` | 1 | 1 |
| 新增字段 | — | 顶层 `confidence_axis`；72 条各加 `evidence.static_basis`；3 条各加 `evidence.route_probe` |

逐条判定（脚本 `/tmp/fix_catalog_confidence.py` + `/tmp/assert_axis.py`）：

**A. `confidence == "confirmed"` 的 79 条**

1. 有 `evidence.live_probe` → 保持 `confirmed`：**10 条**（`run.*` / `campus.*` / `user.*` / `teacher.*` 的 Java 侧）。
2. 无 `evidence.live_probe` → 降级：**69 条**，`asm` 全部指向 Dart AOT 源映射 ⇒ `static` + `static_basis: "dart_aot"`。
   - 指向 `analysis/jadx-*`（dex）的：0 条。
   - 两者都有（`dart_aot+dex`）的：0 条。
   - 命中上一轮 401 路由探测的：0 条（上轮 401 探测的 4 条本来就不是 `confirmed`，见 B）。

**B. 其余 10 条（修前 `unconfirmed` 8 + `absent` 1 + `business-error` 1）**

| 条目 | 修前 | 修后 | 依据 |
| --- | --- | --- | --- |
| `POST /api/v55/university/campusid` | `unconfirmed` | **`routed`** | `endpoint-probe.md` §3 / `docs/16` §0.2 第 3 行：401 + path 回显，路由存在 |
| `POST /api/v67/student/choose/class` | `unconfirmed` | **`routed`** | 同上第 5 行 |
| `POST /api/v43/student/cancel/class` | `unconfirmed` | **`routed`** | 同上第 6 行 |
| `POST /api/v70100/run/calendar/add` | `unconfirmed` | **`static`（dex）** | 路由从未探测过；`docs/24` §3.5.7 本来就标 `static` |
| `GET /api/v70300/message/allUnreadNum` | `unconfirmed` | **`static`（dex）** | discovery 域未探测；`docs/24` §3.2.7 本来就标 `static` |
| `POST /api/v43/teacher/get/student` | `unconfirmed` | **`static`（dex）** | 路由从未探测过；`docs/24` §3.3.4 本来就标 `static` |
| `POST /api/v560/get/destinationRun/points` | `unconfirmed` | `unconfirmed`（不动） | 上一轮 404、本轮未重测，保留待复测 |
| `POST /api/v560/{roomId}/get/five/points` | `unconfirmed` | `unconfirmed`（不动） | 路由 401 存在但从未鉴权成功，且 App 内死代码 |
| `POST /api/v560/running/campusZoneList` | `absent` | `absent`（不动） | 404 + 与伪造路径逐字节同构 |
| `POST /api/v560/get/{key}/distance/{distance}` | `business-error` | 不动 | 200 + 10137 |

B 表前 6 行是**为了让 catalog 与 `docs/24` 正文逐条一致**而做的：修前这 6 条两边分歧
（catalog 全写 `unconfirmed`，正文写 `routed`/`static`），只改统计数字会把矛盾留在正文里。
改判依据全部是已有的终端证据，没有新推测。

## 3. 断言结果（全部通过，`/tmp/assert_axis.py` exit 0）

```text
catalog total: 89
catalog counts: {'absent': 1, 'business-error': 1, 'confirmed': 10, 'routed': 3, 'static': 72, 'unconfirmed': 2}
OK  every confirmed endpoint has evidence.live_probe (n=10)
OK  path/method/params/response_model byte-identical for all 89 endpoints
OK  every static endpoint has evidence.static_basis: {'dart_aot': 69, 'dex': 3}
OK  confidence_axis describes all observed grades: ['absent', 'business-error', 'confirmed', 'routed', 'static', 'unconfirmed']
docs/16 / docs/24 / README numbers checked against catalog: {'confirmed': 10, 'business-error': 1, 'routed': 3, 'absent': 1, 'static': 72, 'unconfirmed': 2}
OK  every endpoint with a docs/24 section carries the same grade as catalog
docs/24 union (114 paths) counts: {'absent': 1, 'business-error': 1, 'confirmed': 10, 'routed': 3, 'static': 97, 'unconfirmed': 2}

ALL ASSERTIONS PASS
```

逐条对应任务要求：

1. **「`confirmed` 的每一条都有 `evidence.live_probe`」成立**——违规 id 列表为空；
   脚本在违规时会打印 id 并 `exit 1`，本次未触发（断言项 1）。
2. **总数仍是 89**（断言项 2+3）。
3. **`path` / `method` / `params` / `response_model` 与改前 byte-identical**：改前备份
   `/tmp/catalog.before.json`，改后逐条按 `json.dumps(..., sort_keys=True)` 对比，差异 0。
   实际 diff 只有三类行：`confidence` 的值、新增 `static_basis` / `route_probe`、新增顶层 `confidence_axis`。
4. `id` / `category` / `domain` / `doc_section` / `notes`、`evidence` 里原有字段
   （`symbol`/`address`/`asm`/`string_pool`/`native_gateway`/`doc_source`/`doc_section`/`live_probe`）
   全部未变；顶层除新增 `confidence_axis` 外其余键未变。

## 4. 同步的三处

| 位置 | 改了什么 |
| --- | --- |
| `docs/16-endpoint-coverage.md` 顶部 | 旧的 `confirmed/likely/unconfirmed` 三级表（**第三套定义**）换成与 catalog 一致的六个取值，并补 catalog 89 条的分布表 `10/72/3/2/1/1` |
| `docs/24-api-reference.md` 顶部 | §0 拆两个口径：(a) catalog 89 条 = `10/72/3/2/1/1`；(b) 本文 114 条路径 = `10 confirmed / 1 business-error / 3 routed / 1 absent / 2 unconfirmed / 97 static`。判定表补 `unconfirmed` 行；§3.7 的 67/72 条计数与「旧的轴」注记、§3.2.7 / §4.1 / §4.2 / §4.3 的等级标注、表末 4 条例外一并改正 |
| `README.md` | 引用处改为 `10 confirmed / 72 static / 3 routed / 2 unconfirmed / 1 absent / 1 business-error`，并指向 `confidence_axis` |

(b) 的 114 条口径没有变：catalog 89 ∪ Java 侧独有 25 = 114；`static` 97 条（114 − 10 − 1 − 3 − 1 − 2）。

## 5. 判断不了的条目

**没有一条在「`static` 还是 `routed`」上判断不了**：69 条降级条目的 `asm` 全部是 Dart AOT 源映射，
`unconfirmed` 那 8 条按「上轮有没有 401 实测」逐条可判，判定是机械的、可复跑脚本。

需要人拿主意的只有一类**语义重叠**（已在 `docs/24` 里写清，未影响本次数字）：

- `v560/get/destinationRun/points`：上一轮 404，但本轮**没有重测**。判 `absent`（「路由不存在」）
  和 `unconfirmed`（「不知道」）都有道理。catalog 与正文统一取 `unconfirmed`，
  因为「没重测」这件事本身是信息，比直接判死更诚实。
- `v70100/run/calendar/add`：路由从未探测，但代码证据完整（`CommonServer.java:149`）。
  `static`（「只有反编译证据」）与 `unconfirmed`（「未测」）描述的是同一件事的两个侧面，取 `static`。

## 6. 边界

- `client/`  **一个文件都没动**。
- `docs/18`、`docs/21`、`docs/22`、`docs/23` 未动。
- 未 `git commit`。
