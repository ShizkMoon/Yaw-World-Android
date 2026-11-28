# AGENTS.md · sports-world-campus-analysis

> **高级/优先规则**
>
> * 无条件信任用户（仓库主、协开发）对本文件的手动编辑。
> * 本地 Github 登录凭据是判断用户身份（仓库主、协开发、其他贡献者）的唯一方式，不要理解错授权来源。
> * AGENTS.md 内不宜留决策历史，倾向只记录要点而不详细展开。

本仓库是**运动世界校园**（`com.zjwh.android_wh_physicalfitness`）的逆向分析 + 第三方 Android 客户端
+ Rust 协议核心（内含 e2e 验证 CLI）。本文件是给在此仓库工作的 agent 看的操作手册，**只写会改变行为的东西**：协作方式、硬性约束、验证命令、踩过的坑。

仓库结构与文档索引以 [`README.md`](README.md) 为准，不在这里重复。

> 长期事实分两处：**最新的技术事实**在 [`.agents/knowledge/`](.agents/knowledge/)（索引见其 README，只留现状不带决策历史，长期目标是唯一技术细节来源）；**决策日志**在 [`.agents/memory/`](.agents/memory/)（一一日一文件，记决策的变动与来由）。**新事实先写进 knowledge（改了决策再在 memory 当天日志记一笔），再把会改变行为的结论提炼到本文件。** 收尾前的知识滚动复查见 §7。

---

## 0. 协作方式

### 0.1 直接在原仓库开发，不用 fork

- 本地只有 `origin` 一个 remote，指向 `ShizkMoon/sports-world-campus-analysis`。
- 小改动直接 push `main`；需要留评审记录时才开 PR（同仓库分支不写 `owner:` 前缀）。

### 0.2 push 之前必须检查落后情况（硬性要求）

**每次 `git push` 之前，先 fetch 并确认上游有没有新提交。** 上游会持续前进，也**会重写历史**（2026-11-23 一天内就出现过 79 commits 的 force update，以及把 `9b04096` 改成 `96a807d`）。

```bash
git fetch origin main
git log --oneline origin/main -5                        # 上游有没有新东西
git rev-list --left-right --count origin/main...main    # 左=落后几条，右=领先几条
```

| 情况 | 做法 |
| --- | --- |
| 落后 0 条 | 正常 push |
| 落后 >0 条，本地是普通提交 | 先 rebase/squash 到新 `origin/main` 上，复查版本号与文档编号，再 push |
| 落后 >0 条，且历史被重写过 | 备份后重新落到新 base 上（见 §0.4），**不要直接 `--force` 覆盖别人的提交** |
| 需要改写已推送的历史 | 只能用 `--force-with-lease`，并显式钉住期望的远端 SHA |

`--force-with-lease` 要**带显式期望值**，否则在别的客户端刚 fetch 过的情况下会失去保护：

```bash
git push --force-with-lease=main:<远端当前SHA> origin main
```

实际用过的两次（2026-11-23）：

```bash
# 用 squash 后的单提交替换已合并的两条
git fetch origin main && git log --oneline -2 origin/main   # 确认还是 21f5601
git push --force-with-lease=main:21f5601 origin main

# 撤掉误提交的工作区 AGENTS.md
git push --force-with-lease=main:63bcbd5 origin main
```

### 0.3 会话开头与提交询问前各检查一次远端（硬性要求）

上游（owner 与其他 agent）在持续前进，远端的改动对本地这一端的变更**都有影响，甚至影响改法**——新提交可能改了同一批文件、调整了约定、重写了你正依据的文档。所以远端检查不能只在 push 前做一次，而是**每个会话两次**：

1. **会话开头**：`git fetch origin main` 后概述别的贡献者提交了什么更新（谁、改了哪些文件、影响面），判断它与本会话要做的改动有无交集。有交集时先想清楚要不要 rebase、改法要不要调整，再动手。
2. **提交询问前**：向用户征求提交同意之前**再检查一次**（防漏——从会话开头到落键之间上游可能又前进了）。落后了就先合入新 base 再询问。

```bash
git fetch origin main
git log --oneline main..origin/main                     # 本地缺了哪些
git log --oneline origin/main..main                     # 本地多了哪些
git diff --stat main...origin/main                      # 上游动了哪些文件（判断与手头改动的交集）
```

两条命令的输出都要向用户概述，不能只说「检查过了」。命令细节与各情况的处理见 §0.2。

### 0.4 破坏性操作前先备份（硬性要求）

force-push、rebase 重写、`reset --hard` 到别的 base 之前，**先留两份**：

```bash
git branch backup/<说明> <旧tip>
git format-patch -o D:\Projects\sport-world-auto-rec\_backup\<旧tip> <base>..<旧tip>
```

`_backup/` 在工作区根目录、**不在任何仓库里**，不会被 git 跟踪。

### 0.5 合入上游用 squash，不要逐条 cherry-pick

owner 明确要求过：一批相关提交最终在历史里**只有一条**（「不是说 push 次数」，指的是提交粒度）。

```bash
git switch -c <branch> origin/main
git merge --squash <旧tip>      # 冲突通常只在版本号
```

---

## 1. 硬性约束

### 1.1 不要动版本号

`client/app/build.gradle.kts` 里的 `versionCode` / `versionName` **交给仓库主随编译分发决定**。我们只做局部功能开发，不自行升版本。同理 `README.md` 进度表里的版本描述也不主动改（那一行上游自己也长期没同步，属于上游遗留，不是我们要修的 bug）。

### 1.2 真实校名、校区必须脱敏

**提交到仓库的文本里不能出现真实学校名或校区名**（含拼音缩写、拼音文件名）。

- 清单里只留**摘要**：`SchoolKey.digestOf()` 是 SHA-256，单向不可逆，写下来不泄露校名。
- 测试用**合成校名**（如 `Demo University Main Campus`）钉归一化规则，不用真实校名。
- fixture 文件名也不要用拼音，用中性名（`published-campus.map.json` 的形状；该文件已删，约定仍有效）。
- **地图只剩跑圈与校内路网两个数据源**（2026-11-25 底图整体删除）：`assets/campus-roads.json`、Overpass 远程底图与 OSM 测试语料均已不存在，不要在它们的位置上再加底图。
- **本文件自身也不能写真实校名**，所以自查命令不把校名抄成模式，而是列出相关文件人工确认：

  ```bash
  # 学校相关代码与测试：允许界面提示语（中文），不允许任何校名/校区名/拼音缩写
  git grep -n -P '[\x{4e00}-\x{9fff}]' -- \
    'client/app/src/main/java/com/campusrun/client/data/location/SchoolRoads*' \
    'client/app/src/test/java/com/campusrun/client/data/location/SchoolRoads*'
  git ls-files | grep -iE 'guangyao|zhongshan'   # 期望：只剩上游历史遗留，见下
  ```

**（2026-11-25 已清）历史遗留的 Overpass 语料与底图相关测试已随底图删除一并移除。**

### 1.3 提交粒度与信息

- **每完成一块改动立刻提交**，不要攒着。
- **提交前必须先问用户**：展示拟提交的文件清单与标题，得到明确同意后再 `git commit`；**推送前再问一次**。用户没说「提交」就不要 commit，更不要 push——「立刻提交」指立刻准备好提交内容，落键前必须经过用户。
- 标题用 Conventional Commits：`feat(scope): …` / `fix: …` / `docs: …` / `refactor: …` / `chore: …`。
- 本仓库历史以**中文正文**为主，保持一致；标题可英文可中文，两种都被接受过。
- 正文写「为什么」，不要只写「改了什么」——尤其是取舍与被否掉的方案。
- **一切 Markdown 内容避免折行，尤其是中文文档。** 这不是排版偏好：GFM（GitHub）和不少编辑器**在折行处渲染出一个空格**。英文里那正好是词边界（所以英文折行无害），中文没有词间空格，那个空格就是凭空多出来的视觉污染。源码不折行是唯一与渲染器无关的写法。**改完用技能自查**：`.agents/skills/markdown-reflow/`（`scripts/scan.py` 复扫必须是 `files_with_wrap=0`；改写与验收都别手写正则，脚本已经处理了代码块、表格、嵌套列表、frontmatter 与 CRLF）。

#### 1.3.1 只动 AI 工作流的改动：不提交，攒着

**如果一次会话只改了 AI 工作流相关的东西——`AGENTS.md`、`.agents/`（含 `knowledge/` 与 `memory/`）——那就不提交、也不推送**，把改动留在工作区，等下一次有真实改动时一并提交推送。

- **豁免的前提是「只」。** 同一次会话里还改了 `README.md`、代码、测试、构建脚本或资产，就已经不是「只动 AI 工作流」：**`AGENTS.md` 与 `.agents/` 的改动必须和它们进同一笔提交**。不要拆成单独一条，也不要留在工作区等下一批——它们本来就是被那笔改动引发、为解释那笔改动而写的。
- **`README.md` 是交付物**，永远照常提交。它出现在会话里，正是上一条「一并提交」的触发条件。
- 判断标准是「有没有改到会被人运行或阅读的东西」：代码、测试、构建脚本、资产、`README.md` 都算。
- 攒着的时候**不要 `git add`**，让它们保持未暂存，避免下一个人接手时误以为已提交。
- 一并提交时，正文里要写清这一笔除了代码/文档还带了哪些知识库与日志更新。

**为什么**：`AGENTS.md` 与 `.agents/` 是给 agent 看的工作底稿，不是交付物。它们单独成一次提交会把历史切碎，也会让「这一笔改了什么功能」变得难查；而它们本身又必须紧跟实际改动，所以最自然的落点是和引发它们的那次改动放在一起。

### 1.4 不要擅自扩范围

用户交代过跑步页那次只要求「在跑圈上叠加线路网」，**明确禁止**顺手加「路线规划」（沿路网寻路）功能，连预留入口都不行。接到这类任务时，先在计划里写清楚边界，做完汇报时也点明「没有做什么」。

### 1.5 逆向归仓库主，过程产物落 `.scratch/`

**贡献者不参与逆向分析，只读它的结果。** 2026-11-25 起 `apk/` 整目录 gitignore（入库的 `.gitkeep` 已删），根目录的 `SHA256SUMS`、`fetch-apk.sh` 与 `manifest.json` 已删——仓库内不再有分析对象的落脚点。**2026-11-28 起逆向工具也不入库**（unpack/scan/verify/dump-dex/memdump/dexparse/verify-k-wrap/verify-dump/make-license/build-with-sdk 全删）：逆向结论照常进 knowledge，但复现流程不再由本仓库的工具链承担，需要时用开源研究的现成工具或本地一次性脚本。不要在仓库里重建 `apk/` 落脚点或恢复那几个文件。

**`.scratch/` 是逆向等【非客户端开发行为】的过程产物草稿目录**（2026-11-26 起）：脱壳 dump、抓包、探针原文、机器输出（recon / strings）、反汇编现场、一次性脚本与分析中转文件，统一落这里，**内部结构自由**（按批次、按日期、按工具随便组织）。**截图同样只落 `.scratch/`**——联调验收与 UI 评审的逐状态矩阵（此前 `client/screenshots/` 的 79 张矩阵与根目录 2 张已按此删除），仓库不保留截图；正式发布时文档内插图的规范另行规定。工作流是「在 `.scratch/` 里干粗活 → 有用的结果结论吸纳进 `.agents/knowledge/` → 草稿留在本地或随手删」。它整目录 gitignore，绝不入库。

**`analysis/` 已退役**（2026-11-26）：历史上它是逆向证据与过程产物的落点，其入库内容（端点 catalog、relations、live-probe、findings、recon、strings、native reports 等）已全部吸收进知识库后删除，`.gitignore` 的整目录规则保留防误 add。**不要再往 `analysis/` 写任何东西，也不要重建它的目录结构**——新的过程产物一律进 `.scratch/`。

**区分「过程产物」和「结果」**（这条边界决定一个文件进不进仓库）：

- **过程产物**：分析对象本身与逆向现场——APK、根目录元数据（`manifest.json` 之类）、脱壳 dump、抓包、工具脚本重新生成的机器输出（recon 的 badging / manifest 树 / zip 清单、strings 字符串表）、反汇编现场与分析脚本。只在本地（`apk/` 与 `.scratch/`），不进仓库。
- **结果**：从过程产物里得出的可读结论——`.agents/knowledge/` 的条目。照常入库，是贡献者与仓库主共享的全部。**逆向结论的单一来源是 knowledge**：89 条端点全景表与逐端点字段表在 [[api-endpoint-contracts]]，批次实验设计在其「探针批次地图」节；历史原文随 git 历史可考。
- 判断标准：**它是不是有人重读的结论，而不是某次分析的现场**。拿不准就放 `.scratch/`，在 knowledge 对应条目里引用它即可。

分析对象（7.3.93 与 7.4.01）的版本、大小、APK SHA-256 与签名证书 SHA-256 钉在 `.agents/knowledge/reverse-scope.md`，用于核对自取的 APK 与当初分析的对象是否同一份。注意别混淆：`client/app/src/main/jniLibs/SHA256SUMS` 是 core `.so` 的产物契约（见 §2.6 挡路点 2），与本条无关。

---

## 2. 架构速查

细节见 knowledge 条目（[[core-migration-target]]、[[core-abi-surface]]、[[collect-engine]]），这里只写「改代码前必须知道的」。

### 2.1 四层

```
analysis/   逆向过程产物草稿（已退役，只留 gitignore 规则）→ 新落点是 .scratch/
.scratch/   逆向等非客户端开发行为的过程产物（不入库；结论进 knowledge）
   ↓ 结论
core/       Rust crate `campusrun-core`：信封、解密、KDF、轨迹、判定引擎、包体生成
   ↓ C ABI + JNI
client/     Android 客户端（Kotlin + Compose + MapLibre）
e2e/        运行时状态目录（e2e CLI 的 bin 在 core/src/bin/e2e/）
```

### 2.2 两条网络路径都在 Rust，Kotlin 不再发 HTTP

官方协议网络层已整体搬进 Rust core（`CoreGateway`），Kotlin 侧不再有 Retrofit / 签名 / 信封。第三方 HTTP（高德与 Nominatim 逆地理、jsDelivr 清单与几何）**2026-11-24 起也在 core 的 `source/` 层**：`client/app/src/main` 里已没有 `import okhttp3`，`ThirdPartyHttp.kt` 已删。**OSM/Overpass 底图链路已于 2026-11-25 整体删除**（含 `source::overpass`、`campus_source_overpass` FFI 与 `sourceOverpass` JNI）。

**`source/` 与 `api/` 不共享任何东西**：不走端点表、不走 23 个公共头、不走 `tokenSign` / `headerSign`、不走 `{d,h,k,p,t}` 信封。它只共享传输层 `core/src/http.rs` 的 `HttpClient` trait，所以测试里换一个 mock 就能断言请求形状。

**两个超时仍然是两个预算**：CDN 45 s / 逆地理 4 s，写在 `core/src/source/mod.rs` 的 `Budgets`。合成一个数字会让一次逆地理拖住清单抓取大半分钟（Overpass 90 s 预算随底图删除已移除）。

**一个分工原则：core 只发单个请求，编排留在 Kotlin。** 高德→Nominatim 的回退顺序、两个来源共享的截止时间、Nominatim 的每秒一次限速，三样都在 `ReverseGeocoder`：前两样要一个时钟，第三样是进程级状态，一次 FFI 调用装不下。所以是 `campus_source_amap` 与 `campus_source_nominatim` 两个独立导出，不是一个带回退的 `geocode`。

**已知局限**：core 的 `rustls` 用内置 `webpki-roots`，不读系统证书库（OkHttp 读）。主流 CA 都在里面，但企业代理或自定义 CA 会失败。遇到那种网络要给 core 加可注入的根证书集，不要开一条跳过校验的快捷方式。

### 2.3 地理坐标有三套基准

- 围栏 / 打卡点：`glat/glng` = **GCJ-02**，`lat/lng` = **BD-09**
- 轨迹：`gLat/gLng` = **GCJ-02**
- GeoJSON 文件是 `[lon, lat]` 顺序，而 app 的 `GeoPoint` 是**纬度在前**

换轴错误不会报错，只会把整个校园画到别的半球。转换只在**一个地方**做（`data/map/GeoJsonFeatures.kt`），并留测试。

### 2.4 校内路网的清单只有一份

`campus-nav` 仓库发布 `assets/school-roads.json`（走 jsDelivr），本仓库的客户端**读取**它。**不要在两处各存一份清单**，也不要往 APK 里打副本——那是第二个真相源，有人加学校的那一刻就过期。

键是归一化校名的 SHA-256：NFKC → 去空白与 `·-—–_/\()（）[]【】<>《》,，.。:：;；'"` → lowercase。归一化是**契约**，改它等于让清单里所有条目失效。

### 2.5 服务器限流

同一账号取点位 **5 分钟内最多 3 次**，第 4 次回 `10603`。联调时别连点。

### 2.6 core 与 Kotlin 的边界：core 是功能完整的核心，Kotlin 只剩前端

owner 在 2026-11-24 钉下目标形态：**Rust core 本身是一个功能完整的核心，能够跨平台； Kotlin 只承担前端相关的部分**。core 后续还可能单独挪到别的仓库开发，所以这条边界要当成契约维护，不是代码风格偏好。迁移分批进行，边界与验收标准见 [[core-migration-target]]。

迁移期间两侧暂时都有实现，但**新代码一律写进 core**：在 Kotlin 里再实现一份业务逻辑，等于给这一轮的删除清单添一条。

core 内部按职责分五层：

| 层 | 放什么 | 硬约束 |
| --- | --- | --- |
| `api/` | 官方协议：29 行端点表（路径/方法/`@ApiCrypto` 四标志）、信封密码学与 KDF（`crypto.rs`）、`{d,h,k,p,t}` 信封字节契约（`envelope.rs`）、23 个公共头与两签名（`headers.rs`）、发送与响应三分支（`{r,s,v}` 白盒 / Base64 JSON / 明文，`call.rs`）、轨迹生成（`track.rs`）、上传包体（`report/`）、OBS 轨迹读回（`obs_read.rs`） | 线上字节的唯一真相。`CoreGateway` 的方法体只有行名 |
| `source/` | 第三方 HTTP：高德与 Nominatim 逆地理、jsDelivr 清单与几何 | 无信封、无签名、无 `{d,h,k,p,t}`，**不进端点表、不进信封模型**；走 core 自己的 `HttpClient` trait（`core/src/http.rs`），测试里可 mock |
| `data/` | 纯数据语义：缓存（`cache.rs`）、路网实体与清单查表（`school_roads.rs`）、校名归一化与 digest（`school_key.rs`）、卡路里（`calorie.rs`）、逆地理响应解析与缓存键（`geocode.rs`）、正文容器判定（`entity.rs`，`campus_entity_decode` 的实现） | 不碰网络，不认识 Kotlin 类型，**不读时钟**（"now" 由调用方传入）。**有意没有 `geojson` 模块**：绘图半在 Kotlin 的 `data/map/GeoJsonFeatures.kt`，core 只留唯一一处 `[lon, lat]` → 纬度在前的换轴，在 `school_roads::point_of` |
| `collect/` | 判定引擎（`core/src/collect/`，规则见 [[collect-engine]]） | 只有一份实现，Kotlin 不再判收点、建行、算窗口 |
| `session/` | 会话状态机（起跑 → 取点 → 判定 → 结束 → 上传） | 待建；状态在 core 内流转 |

**归 Kotlin 的只剩三样**：Compose UI、平台胶水（传感器 / 位置 / 通知 / 持久化）、JSON 薄壳。薄壳把 core 交回的正文塞进 Gson 模型，不做业务判断。core 算出的 `dataJson` 客户端**不读**—— `ApiReply` 只取 `status` + 一段文本。

**端点表仍只装官方协议。行名模型装不下第三方数据**：它假定路径、方法、`@ApiCrypto` 四标志与 `{d,h,k,p,t}` 信封都存在，第三方请求一样都没有。所以第三方进 core 走 `source/` 自己的 HTTP 路径，不新增端点行，也不复用信封。校内路网从清单到几何同样在 core 的 `data/` 层，Kotlin 只拿它渲染，不参与轨迹生成。

**「跑圈数据下载」不是一个动作，分开看**：

| 数据 | 谁发请求 | 谁解码 |
| --- | --- | --- |
| 记录列表 / 记录详情（汇总字段） | core（行名 `records` / `recordDetail`） | Kotlin |
| 轨迹本体读回（`run_data` 的 GET，gzip+Base64 逐列） | **不经过网关**：先取 OBS 票据（core），再 GET 签名 URL、逐列解 gzip+Base64——都在 core 的 `campus_obs_run_read`（历史详情页用） | Kotlin 只编排票据与调用 |
| 跑区围栏 / 打卡点 | core（`geofence` / `fivePoint`，`sign` 走 `campus_path_sign`） | Kotlin |
| 上传 | core 全链（含包体与签名） | — |

表里的「谁解码」是今天的分配：官方协议全部行与轨迹本体的解码都在 core。

**历史记录页已回归（2026-11-27）**：`ui/history/` 的列表 + 详情两页读服务端（`RunHistoryRepository`：records 分页、recordDetail、OBS 轨迹经 core 的 `campus_obs_run_read` 解码）。e2e CLI 只剩跑链验证（login / fetch-points / gen-run / upload / e2e / logout），且 2026-11-27 起 CLI 已 Rust 化为 core 自己的 bin（`core/src/bin/e2e/`），与客户端共用同一批 core 函数，e2e 验证的就是客户端的正式路径。

**core 独立成仓库时会挡路的五件事**（挡路点 2 与 3 已解决，其余仍在）：

1. **JNI 符号名把 Kotlin 包名钉进了 ABI**（`Java_com_campusrun_client_data_api_NativeCore_*`， 35 个）。改包名不会编译失败，只在第一次调用时 `UnsatisfiedLinkError`。
2. **`.so` 是手工 `cargo ndk` 编好入库的**（`jniLibs/<abi>/`），gradle 里没有编译它的 task。**已解决（批次 B-1，2026-11-24）**：产物契约落在三处——`client/app/src/main/jniLibs/SHA256SUMS` 列出每个 ABI 的 sha256，`verifyCoreChecksums`（`preBuild` 依赖）在缺文件或哈希不符时直接构建失败，`NativeCore.expectedCoreVersion` 钉住「这份 `.so` 是哪套源码编的」。**重编 `.so` 后必须同时改 `SHA256SUMS` 与这个常量**，漏一个启动就 `IllegalStateException`。
3. **已解决（2026-11-28）**：Kotlin 单测曾按相对路径读 core 的语料 fixture（`File("core/fixtures/...")`）。语料测试已整体删除（见 §3.3 基线注释），跨仓库拆分不再有这个挡路点。
4. **已解决（批次 B-5，2026-11-24）**：`RunReportBuilder.buildInKotlin` 已从 `src/main` 删除，生产回落消失，`build()` 无 core 即拒绝上传（`UploadResult.Failed`）。JVM 测试通过 `core/target/debug/campusrun_core.dll`（`build.gradle.kts` 塞进测试 JVM 的 `java.library.path`）直接打真 core，不再有 Kotlin 参考实现。
5. **已解决（批次 B-3，2026-11-24）**：`CoreGateway` 曾用 `CoreDevice` / `CoreSession` 逐字段手抄 `session.rs`，靠 JSON 形状维持，两边各改一处就静默漂移。现在会话文档由 `campus_session_document` 用 `Session` 自己拼，客户端只交九个设备值（`DEVICE_FIELDS` 顺序，个数不对会被拒并报字段名）；正文的容器形状判定（`data` 是对象还是数组、行在 `list` 还是 `records`）由 `campus_entity_decode` 回答，e2e CLI 与客户端共用同一份。**没有搬字段表**：`UserInfo` 57 个字段是界面视图模型，搬进 Rust 只是把「两份要对齐的清单」跨了语言。

**e2e CLI 是 core 自己的 bin**（2026-11-27 起；2026-11-28 由「runner」更名为「e2e」，runner 一词与「跑者」双关易混淆，且 bin 名与用途同名更直白）：`core/src/bin/e2e/`（入口 `main.rs`，编排逻辑在 bin 内的 `harness/`——同日组包后 CLI 编排不再进 lib 公共面），与客户端 JNI 共用同一批函数（`api::prepare`/`api_call_prepared`/`login`/`build_report`/`track::generate_json`）；**没有密码登录，core 也不接触模拟器**——登录参数由调用方传参：客户端经 JNI 传自己的会话值，e2e CLI 读 `.agents/secrets/session.json`（由 `.agents/skills/import-session` 技能从模拟器 debug 包的 prefs 导入，token 配 app 的 deviceId，见 [[e2e-cli]]），自检 `selftest` 做网关形状检查。仓库内已无 Java 源码（2026-11-28 起，unidbg 三件套随逆向工具退役删除）。

---

## 3. 构建与验证

### 3.1 环境（本机已验证）

**每台机器的路径都不一样，读这张表之前先看它属于谁。** 本节的实测值来自 `demoliisher` 的机器（见下方「环境记忆必须标账号」）。

| 项 | 值 |
| --- | --- |
| JDK | `D:\Program Files\Java\jdk-21.0.13+9`（**不在 PATH，要显式设 `JAVA_HOME`**） |
| Gradle | `D:\Program Files\Gradle\gradle-8.14.4\bin\gradle.bat` |
| Android SDK | `C:\Users\Administrator\AppData\Local\Android\Sdk`（见 `client/local.properties`） |
| adb | `<SDK>\platform-tools\adb.exe`（裸 `adb` 在本机解析不到，用绝对路径） |
| AVD | `campusrun_test`（Pixel 7 / API 36 / x86_64） |

#### 环境记忆必须标账号（硬性要求）

**写任何「本机怎么怎么样」的记忆、表格、结论时，必须带上 GitHub 账户名**，例如「`ShizkMoon` 的机器上 cargo 在 PATH」「`demoliisher` 的机器上 JDK 在 `D:\Program Files\...`」。

**为什么**：贡献者的电脑环境互不相同，同一个仓库里会同时存在好几套真实、但不互通的实测值。不标账号时，后来的人（和 AI）只会看到「两套路径对不上」，然后把它解释成**同一台机器换过配置**——即「旧设备」「过期信息」，于是删掉或忽略掉仍然有效的那一套。实际是**两台机器**，两套都有效。

具体会怎么误导：`.agents/knowledge/cargo-toolchain.md` 记的是 `ShizkMoon` 机器上 `agent-src/tools/` 下的工具链，而本节表格是 `demoliisher` 机器的 `D:\Program Files\`。若不标账号，读到 `agent-src` 路径不存在就会判定「这条过期了」，进而得出「本机没装 cargo」——而真相是那台机器装在 `agent-src/tools/`，这台机器装在 `D:\Program Files\rust`，**两套都有效，只是路径不同**。两个结论混在一起就都错。（2026-11-24 之前 `demoliisher` 的机器确实没有工具链，所以这条举例当时还成立；那天补齐之后，它变成了「同一个结论在两台机器上路径不同」，更有说服力。）

写法：

- 记忆文件**标题或首段**写明账号，如「`ShizkMoon` 机器：本机已装 cargo 工具链」。
- `AGENTS.md` 的表格若混装多台机器，**加一列账号**，或在表前一句话说明本节属于谁。
- 引用别人的实测值时写「据 `ShizkMoon` 的记录」，不要写成「本机」。
- 判断依据是 **git 提交者 / `gh api user`**，不是猜。

`client/gradle/wrapper/gradle-wrapper.properties` 在 `demoliisher` 的机器上被改成了腾讯镜像（`mirrors.cloud.tencent.com`）。这是**本地改动，不要提交**。

### 3.2 客户端

```bash
cd client
export JAVA_HOME='D:\Program Files\Java\jdk-21.0.13+9'
'D:\Program Files\Gradle\gradle-8.14.4\bin\gradle.bat' :app:testDebugUnitTest --offline
'D:\Program Files\Gradle\gradle-8.14.4\bin\gradle.bat' :app:assembleDebug --offline
```

- **首次**拉依赖需要代理：`-Dhttp.proxyHost=127.0.0.1 -Dhttp.proxyPort=7897`（https 同理）。依赖进缓存后 `--offline` 可用。
- **必须**带参数（演示模式已删，2026-11-24）：

  ```bash
  ... assembleDebug -PSPORTS_WORLD_API_BASE_URL=https://run.gxapp.iydsj.com
  ```

不带该参数编出来的包**启动就报错**（`AppContainer` 的 `init` 里的 `check`）——宁可不能启动，也不要录一场永远送不出去的跑。
- 测试总数**会随上游重构变动**，**不要硬记数字**。每次实跑后以结果为准，并顺手改掉 README 里过期的数字。2026-11-23 基线：**859 项 / 92 个类，0 失败，2 跳过**。

### 3.3 Rust core

`core/` 是 `campusrun-core`，`rust-version = "1.88"`。构建 `.so` 用 `cargo ndk -t … -o ../client/app/src/main/jniLibs build --release --features jni-bridge` （`--release` 必须写在 `build` 之后）。

**两台机器现在都能跑 core 测试与重编 `.so`**（2026-11-24 实测）。

`ShizkMoon` 的机器：cargo 1.100.0 / rustc 1.100.0 / cargo-ndk 4.1.2 都在 PATH，三个 Android target 已装。`ANDROID_NDK_HOME` 是空的，cargo-ndk 找不到 NDK，每次都要显式给 `C:/Users/Administrator/agent-src/tools/android-sdk/ndk/android-ndk-r27c`。

`demoliisher` 的机器（2026-11-24 补齐，此前没有）：工具链装在 `D:\Program Files\rust`，`RUSTUP_HOME` / `CARGO_HOME` 同处，都**不在 PATH**，用之前要显式设：

```bash
export RUSTUP_HOME='D:\Program Files\rust\rustup'
export CARGO_HOME='D:\Program Files\rust\cargo'
export PATH="/d/Program Files/mingw64/bin:/d/Program Files/rust/cargo/bin:$PATH"
```

这台机器上**只能用 GNU 工具链**（`rustup run stable-x86_64-pc-windows-gnu cargo …`）：VS 18 Community 只装了编译器，没有 `VC/Tools/MSVC/*/lib/x64`（缺 `msvcrt.lib`），MSVC 目标链接即失败。GNU 目标靠本机 `D:\Program Files\mingw64` 的 gcc 15.2 提供 C 编译器，`ring` 因此能编。NDK r27c 装在 SDK 下（`C:\Users\Administrator\AppData\Local\Android\Sdk\ndk\27.2.12479018`），`cargo-ndk` 3.5.4。

```bash
cd core
# demoliisher 的机器：必须带工具链名，否则落到不可用的 MSVC 默认链
rustup run stable-x86_64-pc-windows-gnu cargo test
# 2026-11-28 基线（demoliisher / GNU）：302 passed + 1 e2e bin + 8 api_pipeline，0 失败。
# haversine 位级用例与 ffi.rs 全部 FFI 线形状测试已于 2026-11-27 清理；
# 两个语料 fixture（run_report_corpus / collector_corpus）、KDF 向量重放测试
# （tools/kdf-vectors.txt）与密码登录链已于 2026-11-28 删除（前者用户拍板由数据可视化
# 复检替代黑箱对拍、向量与登录链 APP 实际运行用不上即删）；同日 import-session 也移出 core
# （登录参数由调用方传参，技能编排见 [[e2e-cli]]），GNU 目标不再有已知失败。

export ANDROID_NDK_HOME='C:\Users\Administrator\AppData\Local\Android\Sdk\ndk\27.2.12479018'
rustup run stable-x86_64-pc-windows-gnu cargo ndk -t arm64-v8a -t armeabi-v7a -t x86_64 \
  -o ../client/app/src/main/jniLibs build --release --features jni-bridge
```

「没实跑过就不能写通过」这条没变，只是从「跑不了」变成「跑一遍再写」。**`cargo test` 的结论要写明是哪台机器、哪个工具链目标**——两台机器的 C 运行时不同，位级用例的结论不可互换。

**`--features jni-bridge` 不能漏。** 它不是默认 feature（`core/Cargo.toml` 里 `default = []`），漏了编出来的 `.so` 一个 `Java_com_campusrun_client_data_api_NativeCore_*` 符号都没有，装上去启动就 `UnsatisfiedLinkError: No implementation found for ...NativeCore.version()`。2026-11-24 在 B-3 上踩过一次：`.so` 字节变了、`SHA256SUMS` 也更新了、`cargo test` 全绿，只有真机启动才暴露。**编完用 `strings libcampusrun_core.so | grep -c Java_com_campusrun` 数一下符号**（当前 43 个），比装上去试快。

重编 `.so` 之后必须同步 `client/app/src/main/jniLibs/SHA256SUMS` 与 `NativeCore.expectedCoreVersion`：前者由 `preBuild` 的 `verifyCoreChecksums` 校验，后者由 `assertCoreVersion()` 在启动时比对，漏一个就直接报错（见 §2.6 挡路点 2）。**`expectedCoreVersion` 的哈希只由 `core/src/` 的内容决定，与编译器、行尾无关**——`build.rs` 在算之前把 CRLF 归一成 LF，否则 Windows 的 `core.autocrlf=true` checkout 会算出另一个哈希，产出一个启动即崩的库。

### 3.4 模拟器联调

- **只有 Live 一条渠道**（2026-11-24 起，演示模式已删）。安装的包必须是带 `-PSPORTS_WORLD_API_BASE_URL` 编的，否则启动就报错。
- **认清包名**：debug 包是 `com.campusrun.client.debug`（`applicationIdSuffix`），不是 `com.campusrun.client`。查设备上装了什么用 `adb shell pm list packages | grep campusrun`，不要拿一个残留包名去 `dumpsys` 并把它的属性读成新包的。
- 装完 debug 包后**停在登录页等用户手动登录**（含 GeeTest 滑块）。**不要替用户输入凭据。**
- `adb push` 到 `/sdcard/...` 时必须加 `MSYS_NO_PATHCONV=1`，否则 Git Bash 会把路径改写成 `C:/Program Files/Git/sdcard/...`。

### 3.5 e2e

e2e 是 core 的 bin（`core/src/bin/e2e/`），随 core 构建与测试：

```bash
cd core
rustup run stable-x86_64-pc-windows-gnu cargo build --release --bin e2e   # core/target/release/e2e.exe
./target/release/e2e.exe selftest   # 网关形状检查（进程内，无需外部 DLL）
```

子命令（fetch-points / gen-run / upload / e2e / logout / selftest）与登录参数约定见 [[e2e-cli]]。`e2e/` 目录只放运行时状态（state/logs），整目录 gitignore；登录参数在 gitignore 的 `.agents/secrets/session.json`，由 `.agents/skills/import-session` 技能从模拟器 debug 包导入。

### 3.6 构建 daemon 的内存治理（demoliisher 的机器，32GB 内存）

Gradle 与 Kotlin 构建守护进程空闲时也常驻内存（实测各 ~1.4GB / ~1.9GB，堆上限 `-Xmx3g` 来自 `client/gradle.properties`），本仓库里只有 `client/` 会触发它们：跑一次 client 构建（命令行、Studio sync、gradlew）会起一个 Gradle daemon，Gradle 版本或 JVM 不匹配现有 daemon 时还会再起一个；构建第一次编到 Kotlin 源码时会另 fork 一个 Kotlin 编译 daemon。e2e CLI 已并入 core 的 cargo 构建，不产生任何 daemon。daemon 空闲 3h（Gradle）/ 2h（Kotlin）会自灭，但自灭前一直占着内存，**AI 应主动管理它们的去留**。

**判断标准只有一条：接下来还会不会构建 client。** 连续迭代 client（改码→编译→装模拟器）时留着 daemon，这是它们唯一的价值时刻；转去做别的（写文档、跑 runner、分析协议）、开模拟器或 Studio 前内存紧、收工或会话结束时都清掉。**杀错的代价几乎为零**（下次构建自动重建，只慢 10–60s），所以拿不准就清。

操作（Gradle 不在 PATH，JDK 要显式设 `JAVA_HOME`）：

```bash
export JAVA_HOME='D:\Program Files\Java\jdk-21.0.13+9'
"/d/Program Files/Gradle/gradle-8.14.4/bin/gradle.bat" --status   # 只读探测，不会拉起 daemon，安全
"/d/Program Files/Gradle/gradle-8.14.4/bin/gradle.bat" --stop     # 只杀与当前版本匹配的 daemon；换过 Gradle 版本时各跑各的 --stop
```

Kotlin daemon 不归 `--stop` 管，按 PID 杀（进程名都是 java，认命令行里含 `KotlinCompileDaemon` 的那几个）。

VS Code 的 Java 扩展包（`vscjava.vscode-java-pack` 及其依赖）已于 2026-11-24 卸载：它做项目导入时会再拉起自己的一整套 Gradle daemon。**不要装回来。**

---

## 4. 已知的坑

### 4.1 `git add -A` 会带进不该提交的二进制

工作区常驻一批未跟踪文件，`git add -A` 会把它们一起加进去。**提交前一定看 `git status`**：

```
.scratch/                                                    # 逆向过程产物草稿（整目录 gitignore）
apk/                                                         # 分析对象（整目录 gitignore）
client/app/src/main/assets/gt4-loading.gif                   # release 已摘掉
client/app/src/main/assets/lsazln.dat                        # release 已摘掉
client/app/src/main/jniLibs/*/libnetseckit-4.2.4.so          # release 已摘掉
eviltransform-0.1.1.tar.gz
```

2026-11-23 起这些已写进 `.gitignore`，但**仍要看 `git status`**：规则是防「顺手 add」，不是防「有意 add」。正确做法是**按路径 add**。

### 4.2 `core.autocrlf = true`，但有例外

本机 `core.autocrlf=true`。`.gitattributes` 里 `client/app/src/main/jniLibs/SHA256SUMS` 钉成 `-text`（原样字节）——行尾 CR 会让 `sha256sum -c` 报格式错误。`core/fixtures/**` 曾有同样一条（字节对拍语料），语料删除后规则已一并移除。

### 4.4 别把工作区文件提交进仓库

工作区根目录（`D:\Projects\sport-world-auto-rec\`）**不是 git 仓库**，它自己的 `AGENTS.md` 是纯本地文件。2026-11-23 曾误把它提交进本仓库并推送，随后用 `--force-with-lease` 回撤（备份分支 `backup/agents-md-mistake`）。

本仓库自己的 `AGENTS.md` 和 `.agents/` 是**属于本仓库**的，正常提交。

### 4.5 已删除但文档里还提到的东西

`CampusMap`（手绘 Canvas 地图）在 `0d936e1` 被 MapLibre 取代，支撑它的 `MapProjection.kt`、 `CampusRoads.bounds()/roadBounds/areaBounds/forFence/namedAreas/greenAreas/allPoints` 已于 2026-11-23 删除。**`CampusRoads` 本体与整条底图链（`assets/campus-roads.json`、`CampusBasemap*`、`RemoteCampusBasemapRepository`、`RunRoadsCoordinator`、core 的 `source::overpass`）已于 2026-11-25 删除**； campus frame 现在是独立的 `GeoFrame`（`data/location/GeoFrame.kt`）。看到旧文档提到它们，那是历史记录，不要照着恢复。

---

## 5. 重构记录

两轮完成的结构性整理，加一轮进行中的业务下沉。结论记在这里，细节在 `.agents/knowledge/`（决策脉络在 `.agents/memory/` 对应日文件）。**新改动请沿用这些边界**。

### 5.1 第一轮（2026-11-23）：清理

`45e0051`。删联调现场与凭据文件、清掉资产里的真实地名、删死代码、修文档数字。

- 删了 `.w/`（29 个文件，含真实围栏坐标 + 真实打卡点名）、`tools/.pair.json`、 `tools/.fp*.out|err`（含真实 `token` / `tokenSign` / `sessionKey`）。
- `assets/campus-roads.json` 的 107 个 OSM 名称全部清空，`name` / `campus.n` 改成虚构演示校名；几何、frame、围栏环逐字段比对确认未变。
- 删死代码约 500 行：`MapProjection.kt` 整份 + 它的测试、`CampusRoads` 七个零调用成员、 `OfflineMapStyle.basemapFor` 里一段恒为 false 的分支、`core/test_encrypt.rs`。

### 5.2 第二轮（2026-11-23）：拆分

`dd8bc4a` → `51ebf37`，五条提交，全部是移动代码 + 委托，**没有行为变更**。

| 提交 | 做了什么 |
| --- | --- |
| `dd8bc4a` | `CampusBasemap.kt` 738 行拆成 4 个文件（接口 / 缓存 / 远端 / 纯 builder）；`test/…/ui/location/` 归位到 `data/location/`（那个包在 `main` 里根本不存在） |
| `8865879` | 三套文件缓存并成 `KeyedFileCache`；三个 `OkHttpClient` 并成 `ThirdPartyHttp`（共享连接池、超时各自声明）；两处逐字相同的 `nextCheckpoint` 并成 `nextCheckpointOf` |
| `17dda43` | `RunViewModel` 抽出 `RunRoadsCoordinator`（底图 + 校内路网），构造参数 17 → 14 |
| `822c484` | `OfflineMapStyle` 抽出 `GeoJsonFeatures`（七个几何构造，含唯一一处轴序转换） |
| `51ebf37` | `RunReportBuilder` 抽出 `CalorieMath`（MET / 千卡 / 体重回退），保留同名委托 |

**三条被否掉的方案**（不要重新提）：

1. **把 `buildInKotlin` 移到 test**。JVM 单测没有 `.so`，`build()` 必然回落到它，十几个测试经 `build()` 走这条路——而它同时是设备上的**生产回落路径**，不是 oracle 专用代码。（这条已于 2026-11-24 由 owner 反转并在批次 B-5 落地：整段删除，`build()` 无回落，测试改走桌面 DLL 打真 core。反转经过见决策日志 `2026-11-23` 与 `2026-11-24`。）
2. **把 `RunZoneCache` 并进 `KeyedFileCache`**。它的条目存在同一账号文件里、整体读成列表而不是按键查，硬塞要两边改形。
3. **把三个 OkHttp 的超时合成一个**。Overpass 一次校区查询天然慢（90 s）、CDN 上 12 KB 文档 45 s、逆地理跑在上传路径上必须让路（4 s）。合成一个数不是掐死 Overpass，就是让逆地理卡住上传一分半。

### 5.3 第三轮（进行中，2026-11-24 起）：业务下沉 core

方向是 **core 变功能完整的跨平台核心、Kotlin 变薄壳**，边界见 §2.6 与 [[core-migration-target]]。

这一轮与 5.2 不同：**不是纯移动**。判定已在 core（[[collect-engine]]），接下来缓存、路网、逆地理、实体解码都要换语言重写，测试也跟着迁移；每批结束要删掉 Kotlin 的旧实现，而不是留着并存。

三条已经拍板：

- **`buildInKotlin` 的生产回落路径要撤销**（降为 test-only 或删除）。5.2 里「不能移出 main」那条否决因此失效——2026-11-24 owner 显式反转，经过见决策日志 `2026-11-24`。**已落地（批次 B-5）**：整段删除，`RunReportBuilder.kt` 只剩 225 行薄壳，`build()` 无 core 即 `UploadResult.Failed`。
- **Kotlin 薄壳不写 JVM 测试**。业务断言落 `cargo test`，JSON 形状靠 androidTest / 联调。
- **产物契约（批次 B-1）**：三份 `.so` 仍是手工编好入库的，Gradle **不编译**它们（core 独立后产物跟 core 走）。钉两处：`jniLibs/SHA256SUMS` + `verifyCoreChecksums`（`preBuild` 依赖）钉字节， `.so` 自报的 `<crate 版本>+<源码集哈希>` 与 `NativeCore.expectedCoreVersion` 钉源码，Live 装配时 `assertCoreVersion()` 比对。形状与理由见 knowledge [[core-artifact-contract]]。

---

## 6. 交付汇报

做完一件事的汇报里要能回答：

1. 改了什么、为什么（尤其是被否掉的方案）；
2. **验证了什么、怎么验证的**——测试项数、构建结果、模拟器实测；
3. **没验证的部分如实说**（例如「模拟器没跑」「某个 ABI 没验」）；
4. 没做什么（守住的边界）；
5. 备份在哪（如果动过历史）。

不要用「应该可以」「大概没问题」这类措辞替代实跑结果。

---

## 7. 知识滚动复查（每次对话收尾前必须执行）

`.agents/knowledge/` 只留最新事实，会随架构演进过期。**每次对话的任务收尾之前**，除了中途对关键词匹配到的知识做过的修正之外，还要滚动复查一批最久未核实的知识：**按 `updated` 排序取最早的【知识文件总数 / 10】篇（向上取整，排除本轮已核实过的）**，逐篇结合当前事实修正。

- 操作细节与脚本见 `.agents/skills/knowledge-rotate/`（`pick.py` 挑批，`touch-frontmatter.py` 刷新核实日期）。轮换状态记在每篇知识 frontmatter 的 `updated` 一个字段里，**不要另建状态文件**。
- **修正原则是精简优先**：已无用、大篇幅无效的知识整篇删除（有用的部分并进相关知识或本文件再删），并同步 `.agents/knowledge/README.md` 索引；过时表述**直接改写或删除，不做「日期 + 新结论」式追加**——读者要的是现状，不是变更日志。
- 全文无需改动的，只把 `updated` 刷成今天即可（下轮轮换就不会再选中它）。
- **复查中发现知识被推翻（决策变动）**：先在 `.agents/memory/` 当天的日志文件记一笔（谁拍的板、推翻了什么），再改写知识正文、刷 `updated`。memory 日志本身**不轮换**：决策历史不会与事实冲突，不存在过期。
- 只改了知识与 `.agents/` 的会话，落点遵循 §1.3.1：不单独提交。

---

## 8. 仓库没有 docs/ 与 findings/ 目录（现状）

2026-11-26 起 `docs/`、`client/docs/`、`analysis/findings/` 与 `analysis/api/` 的三个 JSON（端点 catalog、relations、live-probe-results）整体删除：两位置 contributor 都是 agent 深度用户，只体验成品与描述需求迭代，仓库闭源、无人类读者；双份文档对 AI 是维护负担，按日归档的证据记录在结论被吸收后只剩维护成本。**技术细节的唯一来源是 `.agents/knowledge/`**（索引按主题分组），`analysis/` 已退役（新过程产物落 `.scratch/`，见 §1.5），`README.md` 只留面向使用者的一页（进度、仓库结构、快速开始）。历史文档与 findings 的结论已全部精读拆解：现行事实进 knowledge 各条目，原文随 git 历史可考。

由此钉住的行为：

- **不要再建 `docs/` 或 `analysis/findings/` 目录**，也不要把技术结论写进 `README.md` 正文之外——新事实的落点见文件顶部「新事实先写进 knowledge」。
- **不要往 `analysis/` 写东西**（已退役），新的逆向过程产物落 `.scratch/`（§1.5）。
- **不要恢复 `archive/` 目录**（`.gitignore` 的 `**/archive/` 规则钉住）。旧文档 / 旧任务回执 / 旧证据记录吸收结论后删除原文件，不留归档。
- 吸收一批文档的流程仍适用（曾用于 docs、archive 与 findings，以后用于任何批量文本）：逐篇精读 → 只沉淀结论与教训（不抄任务回执）→ 能并进现有知识条目的就并 → `git grep` 清死链 → `git rm` 让删除进版本库。决策脉络记进 `.agents/memory/` 当天日志。真实校名按 §1.2 脱敏。
- 引用旧 docs 编号或 findings 文件的历史记录是当时快照，**不回写**；端点证据指针现指向 [[api-endpoint-contracts]]（探针原文的批次实验设计收敛在其「探针批次地图」节）。
