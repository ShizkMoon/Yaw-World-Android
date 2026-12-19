---
name: campus-cache-account-domain
description: 2026-12-06 缓存大合并：校级三份缓存并成 files/campus/<digest>.json（mod 形状 + yaw 记账键）；账号级个人资料 files/account/<uid>.json（选课与老师绑定一起缓存）；SavedRun.ownerUid 按记录主人上传；SelectedTeacherStore/RunProfileRepository/RunZoneCache 一族/老师仓库缓存退役。2026-12-10 起 mod 与磁盘文件都不带校名
updated: 2026-12-20
---

# 校级缓存与账号域（2026-12-06 大合并）

## 校级：`data/campus/`

- 一校区一文件 `files/campus/<digest>.json`，键 = `SchoolKey.digestOf`（归一化折叠摘要，全长 64 hex；与退役的 run-zones / school-roads 缓存同口径，**与 mod 文件名的原文 SHA-256 前 7 位是两套键，不能混**）。
- 文件形状 = **mod 三键**（`meta{updatedAt,address,authors} / policy / fence{points} / roads`，2026-12-10 起 mod 不再携带校名——文件名哈希前缀是唯一的名字→文件绑定，客户端从会话取校名）+ 客户端自有记账键 `yaw`（`schemaVersion / savedAt / policy|fence|roads 的 {at, from}`；from = `mod` / `server` / debug / roads 的 ref）。mod 仓库与两个解析器（ywc 顶层 `school.rs`、simulator `moddata.rs`）都逐键取值、未知键忽略 → **整份文件可以直接当 mod 喂 `NativeSim.simRun`，不需要拼接**。`policy` 是 mods 仓库 9b916cf 起的**折叠单对象**（`paceBand/cadenceBand/distanceBandBySex/…`，消费方视图形状，见 mods 仓库 README）；旧两槽数组形状的磁盘文件读回 `policy=null`，调度器自动从 mod/官方重填。官方链写回也折成同一形状（`CampusRepository.policyFold`，`distanceBandBySex` 两槽镜像——官方只答账号自己的性别，与旧两槽镜像同语义；官方不带的字段如 paceBand 下限留 0=无阈值）。
- 段缺哪补哪：roads 只能来自 mod（缺席或 features 空 = 退化模式判据）；policy/fence 存量优先，过期（120 天，2026-12-05 口径）或缺席才问官方链。fence 只存 GCJ-02 一份（用户口径：fence 不上传则无需两份坐标——实际上 fence 要上传（`geoFencesJson`），BD-09 裸对由 `RunGeoFences` 现算兜底，不落盘）。
- 类：`CampusDocument`（模型 + JSON 往返 + `toRunFence`/`toRunPolicy`）、`CampusStore`/`FileCampusStore`（digest 键磁盘）、`CampusRepository`（调度：load 补段并写回、`store(zone, digest, at)` 收活链答案的 fence/policy、`document(digest)` 只读存量）。`KeyedFileCache`/`KeyPolicy` 从 `data/geocode/` 挪进 `data/campus/`。
- 退役：`RunZoneCache`/`FileRunZoneCache`/`RunZoneCodec`/`CachedRunZone`、`FileSchoolRoadsCache`（2026-12-06 先退役过一轮，但 overlay 实际仍在经由它读 mod 并自我缓存，且无任何 force 入口，一份 2026-11-30 的 pre-mod 旧快照因此在地图上活了三周；2026-12-07 落实：overlay 直接解析 `SchoolModRepository.load` 的文档，不再有第二层缓存）。**`RemoteSchoolModRepository` 的文本缓存没有退役**（2026-12-07 实测核对：`AppContainer` 仍传 `files/school-mods/`，正文与 `<hash>.ref` 侧车由下载/读缓存两面读写；上面「文档正文进 campus 文件」的规划没有发生——campus 文件只存 mod 四键段与 yaw 记账）。

## 账号级：`data/account/`

- 一账号一文件 `files/account/<uid>.json`（`AccountCodec` 手写键，schemaVersion=1）：`uid/savedAt/unid/campusName/displayName/studentNo/sex/weight` + `enrolment{mid,cid,teacherName,className,myTeacher,quitClass,semesterName}`（null = 未绑定）。键名与官方同名的同名（AGENTS.md §2.5）。
- 用户口径（2026-12-06）：**这学期的体育选课（和老师）与 uid、校区、性别、体重都视为个人资料一起缓存；老师仓库不缓存、每次现查**（改绑低频）；登出不删账号文件（下次登录同号命中）。
- `AccountDomain`：账号域唯一入口。观察 `sessionStore.session`，uid 变化时加载该号 profile 并复位注册的持有者（`onSwitch`：`checkpointBoard.clear()` 与 `RunSessions.current()?.discard()`——`run_session_state` 是设备级单槽、没有 uid 字段，登出/换号时进行中会话直接丢弃，已保存的 `local_run_tracks` 记录与 `files/account/<uid>.json` 都不动，2026-12-20）；登出/被踢走 `clearCurrent()`（`CheckpointBoard.clear()` 的假注释随此整改变真）。写入面 `update(sessionUid){...}` 与 `selectTeacher(sessionUid, teacher?)`（老师页绑定/解绑后调）；读取面 `profile`/`profileOf(uid)`/`selectedTeacher: StateFlow<Teacher?>`（镜像流，替代 SelectedTeacherStore）。
- 退役：`SelectedTeacherStore` + `TeacherBindingStorage`/`PreferencesTeacherBindingStorage`（teacher_binding prefs）；`RunProfileRepository`（两个实例、单槽无 uid 键、clear() 生产零调用——全部问题随实例合并消失）；`RemoteTeacherRepository.cached` 进程缓存（现在每次 `load()` 现查）。

## 记录带 ownerUid

- `SavedRun.ownerUid`（落盘键同名，旧 blob 缺键读回 -1）：三个构造点（实跑控制器 `ownerUidProvider`、实跑页 debug 链、模拟页 save）落记录时盖章。
- 上传取号两处改读记录自己的主人：`contextFor`（`AppContainer`）与 `QueueRunUploadSink` 都是 `run.ownerUid.takeIf { it >= 0 } ?: session.uid` —— 跨号换登后待重试记录按原主人发，-1 旧记录维持现状语义（跟随当前会话）。
- `RunSessionState` 不加字段：归属在完成那一刻盖章定死。

## 校名不入 mod（2026-12-10）

mod 文件不携带校名（早期形状的 `meta.school` 已删）：文件名 = 会话校名原文的 SHA-256 前 7 位，是唯一的名字→文件绑定。围栏名与上传 `geoFencesJson` 的 `name` 由调用方从会话传入（`ModRunZoneSource.load(school, …)`），值与旧形状一致；overlay 标签同理（`SchoolRoadsRepository` 用请求校名）。客户端磁盘 campus 文件同样不落校名，`CampusDocument.fromJson` 的 school 全部来自调用方 fallback（会话校名）。

## 会话校名跟随服务端（2026-12-10 实机排障）

- 会话的 `school` 在登录时从登录应答取值后冻结（`RemoteAuthRepository`），而 mod 链的查找键就是会话校名原文的 SHA-256 前 7 位。服务端改过校区名后，恢复的旧会话一直拿旧名算 hash → 清单查无此校（`NotPublished`「本校暂无可用 mod（模组）」）；跑步页标题也停在旧名（`RunViewModel` 的 `campusName = schoolName()`，同一字段）。实机九连败全是这一个原因，与 CDN 缓存无关。
- 修复：`AccountDomain.update` 在档案事实落库后把会话 `school` 跟到服务端当前拼写——`user/info` 的 `campusName` 经 `ProfileRepository.persistIntoAccount` 流入 facts；同 uid 重发触发 `onSession` 的同 uid 早退，不构成循环。JVM 用例 `aRenamedCampusRefreshesTheSessionSchool`。
- **第二处冻结（2026-12-10 晚实测发现）**：`RemoteAuthRepository` 的 `AuthState.SignedIn(CampusUser)` 是启动/登录时的一次性快照，我的页的 `user.school` 读它——会话流同步后快照不跟，我的页 mod 行照样 NotPublished（跑步页读活流所以无恙）。修复：repository 挂会话跟随 watcher（同 uid 且 school/displayName 变化时用新快照重发 SignedIn，`RemoteAuthRepository.kt` init；scope 由 AppContainer 注入，测试传 Unconfined）。用例 `theSignedInUserFollowsTheSessionFacts`。displayName 与 school 同步跟随（会话里两个都可能停在登录时的旧拼写）。
- **第三处冻结（同晚）**：跑步页标题 `RunViewModel` init 里一次性抄 `schoolName()`，而 init 跑在账号域同步之前——标题停在旧名一整场（同步修复不会重写它）。修复：构造参数加 `session: StateFlow<UserSession?>`，init 收集会话流刷新 `campusName`；工厂传 `container.sessionStore.session`。用例 `theRunTitleFollowsTheSessionSchool`。
- 注入链注记：提取产物（`official_session.json` / `session.json`）都不带 school；注入模板继承旧会话快照的 school 才是旧名进入会话的入口——模板会话已在新代码下自愈，注入时不必再改模板。extract-official-session 的 CAPTURE_DIR 曾与插件写出路径不一致（主脚本等 `secrets/official_capture/`，插件写 `scripts/`），2026-12-10 对齐。
- 排障注记：`LogCollector.TAGS` 是白名单。AccountDomain / SchoolMod / SchoolModState / SchoolRoads 四个域标签原先不在名单里——mod 链失败在 diagnostics 里只剩跑步页的转述行（`YawWorld` 标签），看不出是哪一跳拒绝，本次排障为此绕了远路（自写 CONNECT relay 逐跳记账）。2026-12-10 起四标签入名单。
- 两套键依旧不能混：mod 文件名 = 原文 SHA-256 前 7 位（会话校名），campus 文件 = `SchoolKey.digestOf` 折叠摘要；服务端改名后旧 digest 的 campus 残留文件不会自动清理，无害但别误读。
