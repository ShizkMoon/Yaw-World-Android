# 真实校名、校区必须脱敏

**提交到仓库的文本里不能出现真实学校名或校区名**，包括拼音缩写和拼音文件名。

做法：

- 清单里只留 SHA-256 摘要（`SchoolKey.digestOf()`），单向不可逆。
- 测试用合成校名（`Demo University Main Campus`）钉归一化规则。
- fixture 文件名用 `published-campus.map.json` 这类中性名。
- **入库的底图资产里的 OSM 名称要清空**：几何是公共数据派生物，名称才是「这是哪所学校」
  的信息。`CampusRoadsTest.theBundledAssetNamesNoRealPlace` 钉住这一条。
- 连 `AGENTS.md` 自己也不能写真实校名，所以自查命令不把校名抄成模式，改用 CJK 字符区间
  加文件清单人工确认。

**为什么**：这不是保密要求，是「别人的学校不该由我们替它出现在仓库里」。2026-11-23 清理时
发现两处漏网：`assets/campus-roads.json` 里 107 个 OSM 名称（含校名、图书馆、正门、路名），
以及 `campus-zones.json` 的 note 里写明了具体位置。

**已知遗留**（改动会牵动上游测试，要单独开一次提交）：
`test/resources/osm/guangyao-zhongshan.overpass.json` 和 `CampusBasemapBuilderTest` /
`CampusRoadsTest` 里的 `guangyao` 标识符。

相关：[[school-key-normalization]]
