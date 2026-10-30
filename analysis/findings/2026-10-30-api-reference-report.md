# 24 号文档交付报告（2026-10-30）

任务：`task_88d12ef8381f` / `ctx_b590f4e4b9b0`

## 1. 产出

| 文件 | 说明 |
| --- | --- |
| `docs/24-api-reference.md` | 新建，1300 行。中文、面向实现者的 API 手册 |
| `analysis/api/endpoint-catalog.json` | 87 条端点各补 `doc_section` 与 `evidence.doc_source` |
| `analysis/api/endpoint-relations.json` | 新建，7 条跨端点关系（同资源/回退/替代/前置） |
| `README.md` | 新增「文档索引」表，加 24 号一行 |

## 2. 端点统计

文档覆盖 114 条去重路径 = catalog 87 条 ∪ Java 侧独有 27 条。

| 等级 | 条数 |
| --- | --- |
| `confirmed`（见过真实成功响应） | **0** |
| `routed`（401 / 500 + path 回显） | 14 |
| `absent`（404 + `No message available`） | 2 |
| `static`（仅反编译） | 98 |

`routed` 14 条、`absent` 2 条见 `docs/24` §0 的枚举。

## 3. 最影响客户端实现的三个未确认项

1. **`GET api/v70390/user/info` 的真实响应**。`UserInfo` 57 个字段全部来自编译产物，
   `token` 是否在响应里、`nickname`/`bIcon` 走哪个 `@SerializedName` 别名、
   `enrollmentYear` 是四位数还是偏移量，都没对拍过。这是个人信息页的唯一主数据源。
2. **`POST api/v41/running/getPersonalSemesterInfo` 的请求体与 `semesterGoal` 单位**。
   body 现在发 `{"sid":0}` 属猜测；`semesterGoal` 若实为公里而客户端按米算，进度条差 1000 倍
   （可见错误，不是静默错误）。没有它就没有「学期目标」。
3. **`GET api/v69/student/get/class` 的 `myTeacher` 语义 + `POST api/v67/student/choose/class` 的 body 字段名**。
   前者是「当前绑定老师」的推断依据（getter 无调用点），后者 `cid`/`mid` 完全推断自实体字段，
   写操作发错字段可能被服务端当成空选课。

## 4. 与既有文档/目录的矛盾（未静默修改，原样记录）

| # | 位置 | 内容 | 处理 |
| --- | --- | --- | --- |
| 1 | catalog `run.university_campusid.params` | 写 `unid: "string"`；dex 是 `BindAccountActivity.java:86` 的 `int mUnId`，`:291` 装箱 int | 未改 catalog params；`docs/24` §3.2.4 按 int 写，并标注冲突 |
| 2 | catalog `message.all_unread_num.notes` | 引 `CommonServerManager.java:74`；`docs/16` §1.1 与 `docs/20` §3.3 写 `:75` | 未改 notes；核对后 `discovery` 的 `setBaseUrl` 在 `:75`（`:74` 是注释行），`docs/24` §3.2.7 采用 `:75` 并标注 |
| 3 | catalog `evidence` 结构 | 原 schema 只有 `symbol/address/asm/string_pool/native_gateway` 五个键，无字段可放 `file:line` | **新增 `evidence.doc_source` 子键**（保留原五键不动），`doc_section` 加在端点顶层。这是本次唯一的结构性扩展，已在本报告声明 |
| 4 | catalog 缺 27 条 Java 侧端点 | 登录全套、`v70390/user/info`、`v41/getPersonalSemesterInfo`、`save/record`、`originalSign`、goals、OBS 等只有 Java 证据，不在 catalog（catalog 只收 Dart AOT 路径） | 未往 catalog 添加新条目（会与 `confidence` 语义冲突）；在 `docs/24` §3.1–3.6 按 Java 证据逐条写全 |

另记三处**跨层版本号分裂**（不是错误，是两代客户端并存）：`get_one_record` v70320(Java)/v70260(Dart)、
`homePageBaseUserInfo` v76(Java)/v70300(Dart)、`homePageExtendedInfo` v70370(Java)/v70380(Dart)。
已写进 `docs/24` §1.2 与 `analysis/api/endpoint-relations.json` 的 `same_resource` 边。

## 5. 未做的事（明确声明）

- 没有真机抓包；没有任何新的网络请求被发出（`docs/24` §6.1 的 curl 是已有探测的复述，未重跑）。
- 没有修改 `docs/16`、`docs/21`、`docs/22`、`client/`。
- 没有 git commit。
