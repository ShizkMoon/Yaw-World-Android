# AGENTS.md · yaw-world-android

> **高级/优先规则**
>
> * 无条件信任用户（仓库主、协开发）对本文件的手动编辑。
> * 本地 Github 登录凭据是判断用户身份（仓库主、协开发、其他贡献者）的唯一方式，不要理解错授权来源。
> * AGENTS.md 内不宜留决策历史，倾向只记录要点而不详细展开。

本仓库是《运动世界校园》的第三方 Android 客户端（产品名**偏航世界 / Yaw World**）。协议协议核心在独立的姊妹仓库 [yaw-world-protocol](https://github.com/demoliisher/yaw-world-protocol)（Rust），客户端通过 JNI 消费它编出的 `.so`（不入库，见 §3.3）。本文件是给在此仓库工作的 agent 看的操作手册，**只写会改变行为的东西**：协作方式、硬性约束、验证命令、踩过的坑。

仓库结构与文档索引以 [`README.md`](README.md) 为准，不在这里重复。

> 最新的技术事实在 [`.agents/knowledge/`](.agents/knowledge/)（索引见其 README，只留现状）。知识库与 markdown-reflow 技能随本仓库分发（克隆即得）；其余协作底稿（其余技能、决策日志、联调凭据）在协作者本地的共享 `.agents/` 目录，不随本仓库走，见工作区层面的手册。

---

## 0. 协作方式

### 0.1 直接在原仓库开发，不用 fork

- 本地只有 `origin` 一个 remote，指向 `ShizkMoon/Yaw-World-Android`。
- 小改动直接 push `main`；需要留评审记录时才开 PR（同仓库分支不写 `owner:` 前缀）。

### 0.2 push 之前必须 fetch 检查落后情况（硬性要求）

**每次 `git push` 之前，先 fetch 并确认上游有没有新提交。** 上游会重写历史。

```bash
git fetch origin main
git log --oneline origin/main -5                        # 上游有没有新东西
git rev-list --left-right --count origin/main...main    # 左=落后几条，右=领先几条
```

| 情况 | 做法 |
| --- | --- |
| 落后 0 条 | 正常 push |
| 落后 >0 条，本地是普通提交 | 先 rebase/squash 到新 `origin/main` 上，复查版本号与文档编号，再 push |
| 落后 >0 条，且历史被重写过 | 备份后重新落到新 base 上，**不要直接 `--force` 覆盖别人的提交** |
| 需要改写已推送的历史 | 只能用 `--force-with-lease`，并显式写明期望的远端 SHA |

`--force-with-lease` 要**带显式期望值**，否则在别的客户端刚 fetch 过的情况下会失去保护：

```bash
git push --force-with-lease=main:<远端当前SHA> origin main
```

### 0.3 长期待办进 TODO.md（分仓）

**本仓库的 TODO.md 入库**，放 APP 产品相关的待办（进行中 / 计划中 / 已完成存档三节），用待办列表语法（`- [ ]` / `- [x]`）管理，完成即勾选或删除。

**不进本仓库的待办**（core 仓库的开发事项——开发在 yaw-world-protocol、历史数据分析等工作区级事项）写进仓库外的待办文件，落点与格式由各协作者的本地工作区自行约定（在本仓库入库文件里写那个路径没有意义，别的读者没有这个上下文）。两边各管各的，不要混放也不要互相复制。

---

## 1. 硬性约束

### 1.1 版本号只有仓库主（owner）能改

`app/build.gradle.kts` 里的 `versionCode` / `versionName` **由仓库主随编译分发决定与修改**。**本条约束的是协开发（collaborator）**：协开发只做局部功能开发，不升版本号，也不顺手改版本描述。owner 自己改版本号是正常操作，协开发侧的 agent 不要因为读到本条而去「纠正」或回滚 owner 的版本改动。

### 1.2 真实校名、校区必须脱敏

**提交到仓库的文本里不能出现真实学校名或校区名**（含拼音缩写、拼音文件名）。

- 清单里只留**摘要**：`SchoolKey.digestOf()` 是 SHA-256，单向不可逆，写下来不泄露校名。
- 测试用**合成校名**（如 `Demo University Main Campus`）固定归一化规则，不用真实校名。
- fixture 文件名也不要用拼音，用中性名。
- **地图只剩跑圈与校内路网两个数据源**：`assets/campus-roads.json`、Overpass 远程底图与 OSM 测试语料均已不存在，不要在它们的位置上再加底图。
- **本文件自身也不能写真实校名**，所以自查命令不把校名抄成模式，而是列出相关文件人工确认：

  ```bash
  # 学校相关代码与测试：允许界面提示语（中文），不允许任何校名/校区名/拼音缩写
  git grep -n -P '[\x{4e00}-\x{9fff}]' -- \
    'app/src/main/java/gh/shizkmoon/yawworld/data/schoolroads/SchoolRoads*' \
    'app/src/test/java/gh/shizkmoon/yawworld/data/schoolroads/SchoolRoads*'
  git ls-files | grep -iE 'guangyao|zhongshan'   # 期望：只剩上游历史遗留
  ```

### 1.3 提交粒度与信息

- **每完成一块改动立刻提交**，不要攒着。
- **提交前必须先问用户**：展示拟提交的文件清单与标题，得到明确同意后再 `git commit`；**推送前再问一次**。用户没说「提交」就不要 commit，更不要 push——「立刻提交」指立刻准备好提交内容，执行前必须经过用户。
- 标题用 Conventional Commits：`feat(scope): …` / `fix: …` / `docs: …` / `refactor: …` / `chore: …`。
- 本仓库历史以**中文正文**为主，保持一致；标题可英文可中文，两种都被接受过。
- 正文写「为什么」，不要只写「改了什么」——尤其是取舍与被否掉的方案。
- **一切 Markdown 内容避免折行，尤其是中文文档。** 这不是排版偏好：GFM（GitHub）和不少编辑器**在折行处渲染出一个空格**。英文里那正好是词边界（所以英文折行无害），中文没有词间空格，那个空格就是凭空多出来的视觉污染。源码不折行是唯一与渲染器无关的写法。**改完用本仓库自带的 markdown-reflow 技能自查**（`.agents/skills/markdown-reflow/`，`scripts/scan.py` 复扫必须是 `files_with_wrap=0`；改写与验收都别手写正则，脚本已经处理了代码块、表格、嵌套列表、frontmatter 与 CRLF）。
- **文档与提交信息用平实中文**，避免互联网公司行话（「落地」「对齐」之类），用任何人都看得懂的常用词。

### 1.4 不要擅自扩范围

用户交代过跑步页那次只要求「在跑圈上叠加线路网」，**明确禁止**顺手加「路线规划」（沿路网寻路）功能，连预留入口都不行。接到这类任务时，先在计划里写清楚边界，做完汇报时也点明「没有做什么」。

### 1.5 agent 不得主动上传真实记录（硬性要求）

**不得主动点「上传」，也不得用脚本或接口把记录发到服务端。** 上传只能由用户本人操作，且只在用户口头明确要求之后。验证上传链时把记录构造到可上传为止，把手机交给用户自己点，再听用户口头反馈结果。理由与完整口径见工作区根 `AGENTS.md`「agent 不得主动上传真实记录」一节。

---

## 2. 架构速查

细节见 knowledge 条目（[[core-migration-target]]、[[core-abi-surface]]、[[collect-engine]]），这里只写「改代码前必须知道的」。

### 2.1 客户端与 core 的关系

```
yaw-world-protocol（独立仓库，github.com/demoliisher/yaw-world-protocol）
   Rust crate yaw-world-protocol：信封、解密、KDF、轨迹、判定引擎、包体生成
   ↓ C ABI + JNI（libprotocol.so 编出现场放入 app/src/main/jniLibs/，不入库）
app/   Android 客户端（Kotlin + Compose + 纯 Canvas 自绘地图），仓库根即 Gradle 工程根
```

- **core 是功能完整的核心，Kotlin 只剩前端**：Compose UI、平台胶水（传感器 / 位置 / 通知 / 持久化）、JSON 薄壳。薄壳把 core 交回的正文塞进 Gson 模型，不做业务判断；core 算出的 `dataJson` 客户端**不读**。
- **新代码一律写进 core**（在它的仓库里）：在 Kotlin 里再实现一份业务逻辑，等于给删除清单添一条。
- 两条网络路径都在 Rust，Kotlin 不发 HTTP：官方协议走 `CoreGateway`（行名调 core），第三方 HTTP（高德 / Nominatim 逆地理、jsDelivr 清单）也在 core 的 `source/` 层。`app/src/main` 里出现 `import okhttp3` 就是回归。
- 改 core 源码、跑 core 测试都在 yaw-world-protocol 仓库进行；本仓库只消费 `.so` 产物。
- **轨迹生成器是第二个原生库**：`libsimulator.so` 来自 [yaw-world-running-simulator](https://github.com/demoliisher/yaw-world-running-simulator) 仓库（crate 名 `simulator`），Kotlin 入口 `NativeSimulator`（`simRun`、`version`），与 core 互不依赖。改它的源码在它自己的仓库里进行，重编与版本同步见 §3.3。

### 2.2 地理坐标有三套基准

- 围栏 / 打卡点：`glat/glng` = **GCJ-02**，`lat/lng` = **BD-09**
- 轨迹：`gLat/gLng` = **GCJ-02**
- GeoJSON 文件是 `[lon, lat]` 顺序，而 app 的 `GeoPoint` 是**纬度在前**

换轴错误不会报错，只会把整个校园画到别的半球。转换只在**一个地方**做（`data/map/GeoJsonFeatures.kt`），并留测试。

### 2.3 学校 mod 的清单只有一份

`yaw-world-school-modules` 仓库（`demoliisher/yaw-world-school-modules`，走 jsDelivr）按校区发布 mod 文件（规则带、有效时段、围栏、校内路网），本仓库的客户端**读取**它。**不要在两处各存一份清单**，也不要往 APK 里打副本——那是第二个真相源，有人加学校的那一刻就过期。

清单、下载、解析都归 protocol（`session/school.rs` 的三个入口），Kotlin 只调度缓存：有可用缓存就只读取，切换版本才下载。校名有**两套键**（mod 文件名用原文摘要前 7 位，本地缓存用归一化后的全长摘要），两套都是**契约**，改任何一套都让对应的条目失效。详见 [[school-roads-manifest]] 与 [[school-key-normalization]]。

### 2.4 服务器限流

同一账号取点位 **5 分钟内最多 3 次**，第 4 次回 `10603`。联调时别连点。

### 2.5 模型属性名与官方键同名

客户端与 protocol 的数据模型属性名，**与运动世界官方 JSON 键保持同名**，不自造同义词。官方返回 `minDistance`，属性就叫 `minDistance`；返回 `isPass`，属性就叫 `isPass`。官方没有的值（单位换算、派生字段）才允许另起名，且名字要说明派生关系。

- **wire 契约键永远不动**：上传/请求包体里的键（31 签名键、`fivePointJson` 行键、`geoFencesJson` blob 键）是服务端契约，序列化层用 `@SerializedName`（Gson）或 `#[serde(rename)]`（Rust）钉住它们，属性名怎么改都不影响。
- **磁盘 schema 键（本地缓存 JSON）改动会让旧缓存失效**，改之前先想清楚要不要做版本迁移。
- 禁止新增「同义不同名」的映射（官方 `sex` 塞进属性 `male`、官方 `campusName` 塞进属性 `school` 这类）；发现旧的就地归一。

---

## 3. 构建与验证

### 3.1 环境（本机已验证）

**每台机器的路径都不一样，读这张表之前先看它属于谁。** 本节的实测值来自 `demoliisher` 的机器（环境结论必须标 GitHub 账号，见下）。

| 项 | 值 |
| --- | --- |
| JDK | `D:\Program Files\Java\jdk-25.0.5.1+2`（Temurin LTS 解压版；2026-12-10 起用户变量 `JAVA_HOME` 已设，新终端直接可用。字节码目标仍是 17，见 `app/build.gradle.kts`） |
| Gradle | 仓库 wrapper（**9.9.3**，2026-12-08 工具链升级后；本机独立安装的 8.14.4 已于同日清理删除——AGP 9 最低要求 Gradle 9.6） |
| Android SDK | `C:\Users\Administrator\AppData\Local\Android\Sdk`（见根目录 `local.properties`；compileSdk 37.1 需要平台 `platforms;android-37.1`，本机已装） |
| adb | `<SDK>\platform-tools\adb.exe`（裸 `adb` 在本机解析不到，用绝对路径） |
| AVD | `yaw-world-test`（Pixel 7 / API 36 / x86_64） |

#### 环境记忆必须标账号（硬性要求）

**写任何「本机怎么怎么样」的记忆、表格、结论时，必须带上 GitHub 账户名**，例如「`ShizkMoon` 的机器上 cargo 在 PATH」「`demoliisher` 的机器上 JDK 在 `D:\Program Files\...`」。

**为什么**：贡献者的电脑环境互不相同，同一个仓库里会同时存在好几套真实、但不互通的实测值。不标账号时，后来的人（和 AI）只会看到「两套路径对不上」，然后把它解释成**同一台机器换过配置**——即「旧设备」「过期信息」，于是删掉或忽略掉仍然有效的那一套。实际是**两台机器**，两套都有效。

写法：

- 记忆文件**标题或首段**写明账号。
- 引用别人的实测值时写「据 `ShizkMoon` 的记录」，不要写成「本机」。
- 判断依据是 **git 提交者 / `gh api user`**，不是猜。

`gradle/wrapper/gradle-wrapper.properties` 在 `demoliisher` 的机器上被改成了腾讯镜像（`mirrors.cloud.tencent.com`）。这是**本地改动，不要提交**。

### 3.2 客户端

```bash
export JAVA_HOME='D:\Program Files\Java\jdk-25.0.5.1+2'
./gradlew :app:testDebugUnitTest
./gradlew :app:assembleDebug
```

- **首次**拉依赖需要代理：`-Dhttp.proxyHost=127.0.0.1 -Dhttp.proxyPort=7897`（https 同理，经 `GRADLE_OPTS` 传给 wrapper）。依赖进缓存后可加 `--offline`。
- **JVM 测试打真 core / simulator 的环境变量必须用 Windows 风格路径**：`YAW_WORLD_PROTOCOL_HOME='D:\Projects\SportsWorldCrack\yaw-world-protocol'`、`YAW_WORLD_SIMULATOR_HOME` 同理。Git Bash 的 `/d/...` 写法会被 Gradle `file()` 当成相对路径解析失败，`java.library.path` 不注入，涉及真 core 的用例大片失败（2026-12-08 实测 162 项，全部因 `UnsatisfiedLinkError: no protocol`）——这不是回归，是路径写法问题。
- 服务域名内置为 Kotlin 常量（`AppContainer.kt` 的 `SERVER_BASE_URL`），构建不需要域名参数。
- 测试总数**会随上游重构变动**，**不要硬记数字**。每次实跑后以结果为准，并顺手改掉文档里过期的数字。基线（demoliisher 的机器，2026-12-09 实测，AGP 9.5.3 + Gradle 9.9.3 + Kotlin 2.5.0 工具链）**678 项 / 77 个类**，0 失败，2 跳过——基线成立的前提是上面两个 `YAW_WORLD_*` 环境变量指向各自仓库的 checkout 且 `target/debug/` 下有 DLL（JVM 测试打真 protocol），没设时涉及真 protocol 的 upload 用例会失败，这是有意设计（见 [[client-build-constraints]]）。

### 3.3 编 `.so`（跨仓库操作，两个产物各编各的）

两个 `.so` 都**不入库**（`.gitignore` 逐文件忽略）：`cargo ndk` 编出后放进 `app/src/main/jniLibs/arm64-v8a/`，Gradle 只打包、不编译。发布工作流在 CI 里编同一份，克隆的是 `CORE_REF` / `SIMULATOR_REF` 两个固定 commit（不跟 `main` 走），打包前比对版本串（`.github/workflows/release.yml`）。各在自己的仓库里编：

```bash
# 工作目录：yaw-world-protocol 仓库（产物 libprotocol.so）；demoliisher 的机器必须带工具链名（GNU 链），工具链细节见 [[cargo-toolchain]]
rustup run stable-x86_64-pc-windows-gnu cargo ndk -t arm64-v8a \
  -o <yaw-world-android>/app/src/main/jniLibs build --release --features jni-bridge

# 工作目录：yaw-world-running-simulator 仓库：同一条命令、同一个 -o 目录，产物 libsimulator.so
```

新克隆里没有这两个文件：`./gradlew assembleDebug` 会在 `checkNativeLibraries` 处直接失败并提示上面的命令，这是有意设计，不要绕过。

**`--features jni-bridge` 不能漏**（两个仓库一样）：不是默认 feature，漏了编出来的 `.so` 一个 `Java_gh_shizkmoon_yawworld_` 符号都没有，装上去启动就 `UnsatisfiedLinkError`。编完用 `strings <so> | grep -c Java_gh_shizkmoon_yawworld` 数一下符号，比装上去试快：`libprotocol.so` 当前 44 个，`libsimulator.so` 只有 4 个（2026-12-09 实测；数字随 JNI 门面增减变动，别把它当基准）。

重编之后必须同步对应的常量，漏改启动直接报错：`libprotocol.so` 对应 `NativeCore.expectedCoreVersion`（`assertCoreVersion()` 比对），`libsimulator.so` 对应 `NativeSimulator.expectedSimulatorVersion`（`assertSimulatorVersion()` 比对）。**两个哈希都只由各自仓库 `src/` 的内容决定，与编译器、行尾无关**（`build.rs` 算之前把 CRLF 归一成 LF）。完整契约见 [[core-artifact-contract]]。

### 3.4 模拟器联调

- **只有官方一条通道**（没有演示模式）：服务域名内置为常量（§3.2），模拟器上的包直接连官方服务。
- **认清包名**：debug 包是 `gh.shizkmoon.yawworld.debug`（`applicationIdSuffix`），不是 `gh.shizkmoon.yawworld`。查设备上装了什么用 `adb shell pm list packages | grep yawworld`，不要拿一个残留包名去 `dumpsys` 并把它的属性读成新包的。
- 联调登录用 fill-login 技能模拟手填（技能脚本随协作者本地共享 `.agents/` 分发，凭据同处的 `.agents/secrets/`，agent 不读内容）；装完 debug 包后停在登录页等登录完成。
- `adb push` 到 `/sdcard/...` 时必须加 `MSYS_NO_PATHCONV=1`，否则 Git Bash 会把路径改写成 `C:/Program Files/Git/sdcard/...`。

### 3.5 构建 daemon 的内存治理（demoliisher 的机器，32GB 内存）

Gradle 与 Kotlin 构建守护进程空闲时也常驻内存（实测各 ~1.4GB / ~1.9GB，堆上限 `-Xmx3g` 来自 `gradle.properties`）。跑一次客户端构建会起一个 Gradle daemon，JVM 不匹配时还会再起一个；构建第一次编到 Kotlin 源码时会另 fork 一个 Kotlin 编译 daemon。daemon 空闲 3h（Gradle）/ 2h（Kotlin）会自灭，但自灭前一直占着内存，**AI 应主动管理它们的去留**。

**判断标准只有一条：接下来还会不会构建客户端。** 连续迭代客户端时留着 daemon；转去做别的、开模拟器或 Studio 前内存紧、收工或会话结束时都清掉。**杀错的代价几乎为零**（下次构建自动重建，只慢 10–60s），所以拿不准就清。

```bash
export JAVA_HOME='D:\Program Files\Java\jdk-25.0.5.1+2'
./gradlew.bat --status   # 只读探测，不会拉起 daemon，安全
./gradlew.bat --stop     # 只杀与当前版本匹配的 daemon
```

Kotlin daemon 不归 `--stop` 管，按 PID 杀（进程名都是 java，认命令行里含 `KotlinCompileDaemon` 的那几个）。

VS Code 的 Java 扩展包（`vscjava.vscode-java-pack` 及其依赖）已卸载：它做项目导入时会再拉起自己的一整套 Gradle daemon。**不要装回来。**

---

## 4. 已知的坑

### 4.1 `git add -A` 会带进不该提交的二进制

工作区常驻一批未跟踪文件，`git add -A` 会把它们一起加进去。**提交前一定看 `git status`**：

```
eviltransform-0.1.1.tar.gz
```

这些已写进 `.gitignore`，但**仍要看 `git status`**：规则是防「顺手 add」，不是防「有意 add」。正确做法是**按路径 add**。

### 4.2 `core.autocrlf = true`

本机 `core.autocrlf=true`。仓库没有需要钉住行尾的文件（曾有的 `SHA256SUMS` 条目随校验机制移除，`.gitattributes` 已删）。

### 4.3 本仓库入库内容的边界

`AGENTS.md`、`TODO.md`（APP 产品待办）、`.agents/knowledge/` 与 `.agents/skills/markdown-reflow/`（折行自查工具，克隆即得）属于本仓库，正常提交。仓库克隆所在工作区根目录上可能还有别的文件（其他仓库、共享的 agent 底稿、草稿目录等，见工作区层面的手册）——**它们不属于本仓库，一律不提交**；拿不准某个文件属不属于本仓库，用 `git status` 的未跟踪状态加文件内容判断，不要按路径猜。

### 4.4 已删除但文档里还提到的东西

`CampusMap`（手绘 Canvas 地图）先被 MapLibre 取代过一版，MapLibre 也已被纯 Compose Canvas 渲染器取代，地图在 `ui/map/`（`RunMapView.kt`，`MapProjection.kt` 等仍在服役）。**`CampusRoads` 本体与整条底图链（`assets/campus-roads.json`、`CampusBasemap*`、`RemoteCampusBasemapRepository`、`RunRoadsCoordinator`）已删除**；campus frame 现在是独立的 `GeoFrame`（`data/geo/GeoFrame.kt`）。看到旧文档提到它们（含 MapLibre），那是历史记录，不要照着恢复。

---

## 5. 交付汇报

做完一件事的汇报里要能回答：

1. 改了什么、为什么（尤其是被否掉的方案）；
2. **验证了什么、怎么验证的**——测试项数、构建结果、模拟器实测；
3. **没验证的部分如实说**（例如「模拟器没跑」「某个 ABI 没验」）；
4. 没做什么（守住的边界）；
5. 备份在哪（如果动过历史）。

不要用「应该可以」「大概没问题」这类措辞替代实跑结果。
