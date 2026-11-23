# 记录页 / 跑步页 · 校内路网（school → GeoJSON 清单）

日期：2026-11-23。适用范围：`client/` 记录页（`ui/record/`）。

记录页在地图上叠一层**账号所属学校**的校内路网，数据来自 `campus-nav` 仓库发布的
GCJ-02 GeoJSON（`src/campus_nav/data/map_gcj02.geojson`），经 jsDelivr 取回。本文说明这层数据
怎么选、怎么取、怎么画，以及为什么这样分层。

**范围**：只做「在跑圈上叠加线路网」。路线规划（点选多点后沿路网寻路）不在本次范围内，也没有预留入口。

**两个页面都用它**：记录页把它当叠加层画在底图之上；跑步页把它当**校园道路层**，同时不再画底图的
`highway=*`（见 §5.1）。

---

## 1. 为什么不是把 GeoJSON 打进 APK

一个 APK 只能带一份几何，而这份几何只对一个校区成立：换个学校就会在别人的围栏里画出这所学校的
宿舍楼（`CampusRoads.belongsTo` 已经因此拒绝过整块底图）。同时这份路网和底图**不是一回事**：

| | 底图（`campus-roads.json` / OSM） | 校内路网（`campus-nav`） |
| --- | --- | --- |
| 用途 | 让人认出这是哪个校园 | 记录按哪张网规划/漫游 |
| 几何 | OSM `highway=*`、建筑、水体、绿地 | 道路**中心线**、环（跑道/环岛）、广场 |
| 属性 | `highway`、`name` | `traverse`、`run_direction`、`random_exclude` |
| 换学校 | `tools/osm/campus-roads.py --fence …` 重新生成 | 清单加一行 + 对方仓库里放一份文件 |

所以路网按需下载、按学校缓存，底图逻辑不动。

## 2. 清单：`assets/school-roads.json`

**清单由 `campus-nav`（开源仓库）维护**，不在客户端里硬编码：

```text
https://cdn.jsdelivr.net/gh/demoliisher/campus-nav@main/assets/school-roads.json
```

```json
{
  "schema": 1,
  "schools": [
    {
      "digest": "c827ef…c25e",
      "label": "GDPU ZS",
      "url": "https://cdn.jsdelivr.net/gh/demoliisher/campus-nav@1314a2d/src/campus_nav/data/map_gcj02.geojson"
    }
  ]
}
```

| 字段 | 作用 |
| --- | --- |
| `schools[].digest` | 归一化校名的 SHA-256，唯一键 |
| `schools[].label` | 短名，只用于日志与图上一行说明 |
| `schools[].url` | 该校 GeoJSON 的绝对 https 地址 |

- **每条记录自带完整 URL，没有共享 base**。本仓库只发布自己的校区（demo 那一份），
  别人贡献的校区留在别人的仓库里，清单里只是多一条链接。用共享 `base` + `file` 会暗示
  「所有学校的数据都在本仓库 data 下」，与实际不符。
- **URL 建议钉 commit**（如上例 `@1314a2d`）：数据改一次就可能让旧缓存和新代码错配。

- **键是校名摘要，不是校名**。服务端同一校区会带空格、不带空格、用全角或半角括号（登录响应
  `campusName`、`user/info` 的 `campusName` 口径不同），归一化后必须同键。下表用合成校名
  `Demo University Main Campus` 演示规则——真实校名不进仓库：

  | 步骤 | 结果 |
  | --- | --- |
  | NFKC（全角 → 半角） | `Demo University（Main Campus）` → `Demo University(Main Campus)` |
  | 去空白与 `·-—–_/\()（）[]【】<>《》,，.。:：;；'"` | `DemoUniversityMainCampus` |
  | lowercase | `demouniversitymaincampus` |
  | SHA-256 | `ae9c70ecca7d708f0f23b53f6349336e914f1a957d9d785b8ed348a867a8992b` |

  清单里只出现摘要；摘要不可逆，写下来不泄露校名，而校名本身不是本项目该发布的东西。

  归一化是**契约**：改它等于让清单里所有条目失效。两侧各有一份测试钉死同样的拼写与摘要
  （客户端 `SchoolRoadsCatalogTest`，`campus-nav` 的 `tests/test_manifest.py`）。

- **新增学校 = 在 `campus-nav` 提一个 PR**：把 GeoJSON 发布到一个稳定的 https 地址
  （现有条目用的是 jsDelivr），在 `assets/school-roads.json` 加一行 `digest/label/url`。
  几何不必进本仓库——除非它就是本项目的校区。不改客户端代码、不发版、不打包几何。
- **清单只有一份，APK 不带副本**。内置副本会变成第二个事实源：别人在 `campus-nav` 加一所学校，
  APK 里的副本就静默过期；而且副本的条目同样指向 jsDelivr，救不了「清单可达而几何不可达」
  这个夹缝（首次启动时也还没有 `campusName` 可查）。清单在第一次查表时按需拉取，失败下次重试。
- **「清单拉不到」与「学校未发布」是两件事**：没有本地副本可退，两者必须分开报——
  前者是网络/发布故障（提示稍后重试），后者才是 `SchoolNotPublishedException`。
- 清单里没有的学校不是错误：`SchoolNotPublishedException`，界面照常可用。

## 3. 取数：`RemoteSchoolRoadsRepository`

`SchoolRoadsRepository.kt`

```
校名 → digest → 清单条目 → (debug 文件? 优先) → 磁盘缓存 → jsDelivr → 解析 → 写缓存
```

- **缓存先读**：`files/school-roads/<digest>.json`，一个学校一个文件；文件名只接受 64 位小写
  hex，任何别的字符串都当 miss（不拼进路径）。超过 `MAX_BYTES`（512 KB）的文件不读——这个文档
  只有 ~12 KB，超界说明不是它。
- **解析不出来就不缓存**：空 `features`、坏 JSON、单点 LineString 都返回 null，缓存条目会被删掉
  并重新取。这条是「别把空结果钉死」的教训，和 `CampusBasemapCache` 里「零道路回复不许缓存」同源。
- **`force`** 只由「重新加载路网」触发，与「重新加载跑区」是两个按钮：两个数据源、两种失败原因，
  一个失败不该让另一个看起来过期。
- **debug 逃生口**：`Android/data/<pkg>/files/school-roads.geojson` 存在且能解析时优先于清单与网络，
  用于在没有清单条目的演示账号上检查渲染；release 传 `null`，这个路径根本不读。

## 4. 解析：`SchoolRoadsParser`

GeoJSON 是 `[lon, lat]`，`GeoPoint` 是纬度在前。**换轴只在一处发生**（`pointOf`），并且有两条
测试盯着：整份文档的每个点必须落在 22.46–22.49 N / 113.40–113.43 E，且跑道首顶点
`22.47679758, 113.41233331` 双精度对上。换错轴时 `GeoMath.isPlausible` 直接拒掉，不会画到
另一个半球。

`traverse` 的语义（`campus-nav` 的约定，这里照做，不重新解释）：

| 输入 | 归类 | 画法 |
| --- | --- | --- |
| `LineString`，无 `random_exclude` | `roads` | 细棕实线 |
| `LineString`，`random_exclude: true` | `roads`，`excluded = true` | 细棕虚线（单独图层） |
| `Polygon`，`traverse: "ring"`（跑道、环岛） | `rings` | 琥珀色虚线 |
| `Polygon`，`traverse: "area"`（广场） | `areas` | 淡填充 |
| `Polygon`，`traverse: "fence"` | 丢弃 | 围栏是服务端的，记录页已经在画 |

`ring` 闭合到首尾相同再交给渲染；`frame` 取所有顶点的包围盒，作为没有围栏时的相机兜底。

## 5. 画：四个 source，自成一组

`OfflineMapStyle.SCHOOL_SOURCE_IDS = [school-road, school-ring, school-area, school-gate]`

- 与 `BASEMAP_SOURCE_IDS`、`RUN_SOURCE_IDS` **分开**：`sourceFeatures` 一次构造全部 source，
  但只有记录页往 `RunMapLayers.schoolRoads` 里传值。跑步页传 null，四个图层为空，图面与改动前
  完全一致（`theOverlayDoesNotLeakIntoTheBasemapOrTheRunSources`）。
- **门侧路段只画一次**：`school-road` 里 `filterNot { it.excluded }`，`school-gate` 只放被排除的。
  同一条线画两遍会把「永不选用」这个区别盖掉。
- 图层顺序：底图 → 广场填充 → 道路 → 环 → 门侧虚线 → 围栏 → 跑区 → 打卡点。路网永远在跑区
  与点位之下，它是背景，不是结论。

### 5.1 跑步页：路网替代 OSM 道路线

跑步页原来画的是底图自己的 `highway=*`。那是同一片地面的另一种画法——OSM 描的是路缘，路网是
寻路中心线——两套叠在一起会读成「一张画错的地图」。所以 `sourceFeatures` 在收到 `schoolRoads`
时把 `basemap-road` / `basemap-service` / `basemap-footpath` 三个 source 清空：

| 底图层 | 有路网时 | 原因 |
| --- | --- | --- |
| 道路 / 服务道 / 步道 | **不画** | 与路网重复，且线更粗、位置偏路缘 |
| 建筑 / 水体 / 绿地 / 场地 | 画 | 这些才是「认得出是哪个校园」的部分 |
| 围栏 / 跑区 / 打卡点 | 画 | 跑步本身的数据 |

没有清单条目的学校保持原样（OSM 道路照画），所以地图永远不会比改动前更空。`RunViewModel` 用
和记录页同一个仓库、同一个 latch 取一次；`RunMapView` 把 `schoolRoads` 也放进底图推送的 key，
因为「道路线存不存在」取决于它。
- 门侧虚线单独一层是因为 `random_exclude` 是**语义**：它在图里、能走，但服务端生成点位时永不选。
  画成和普通路一样，等于把这条约束藏起来。

## 6. 页面行为

- `RecordGenScreen` 首次组合时调 `ensureZone()` 与 `ensureSchoolRoads()`，两个独立 latch：
  重进页面、旋转都不重复请求。
- 加载失败只在图卡左下角写一行（`MapHint`）：`正在加载校内路网` / `校内路网 <label>` /
  错误原文。不弹窗、不挡生成——路网是背景，跑区和点位才是这条链的前提。
- 学校名从 `sessionStore.session.value?.school` 每次现取，不缓存：个人信息可能比页面晚到，
  晚到的 `campusName` 也要能选对网络。

## 7. 测试

| 文件 | 钉住什么 |
| --- | --- |
| `SchoolRoadsCatalogTest` | 多种校名拼写同键（用合成校名）、归一化规则固定、清单条目都是 https + 钉住 commit、digest 互不重复、真实校名不出现在仓库 |
| `SchoolRoadsParserTest` | 真实文档解析出 25 路 / 2 环 / 1 广场、换轴正确、门侧 3 条、坏文档返回 null、fence 被跳过 |
| `SchoolRoadsRepositoryTest` | 清单只取一次、失败下次重试、取一次即缓存、缓存命中不联网、force 重取、HTTP 失败不缓存、空文档不缓存、坏缓存条目丢弃重取、文件名只接受 hex、清单不可达≠学校未发布、debug 文件优先且不联网 |
| `SchoolOverlayStyleTest` | 四个 source 的要素数、不泄漏到其它组、GeoJSON `[lon, lat]` 顺序、门侧标志、无网络时四层为空 |
| `RecordGenViewModelTest` | 按账号学校加载、空学校交给仓库判定、未发布学校不挡生成、latch 与 force |

## 8. 已验证

2026-11-23，`campusrun_test`（Pixel 7 / API 36 / x86_64）安装 `app-debug.apk` 实测：

- 记录页在无路网时显示「个人信息里还没有学校，校内路网暂不显示」，跑区与滑杆正常；
- 用 debug 文件放入 `campus-nav` 的 `map_gcj02.geojson`（平移到演示围栏内做视觉检查）后，
  四层按预期出现：棕色中心线、琥珀色跑道/环岛虚线、广场填充、红棕门侧虚线，均在底图之上、
  打卡点之下；
- `:app:testDebugUnitTest` 859 项通过（2 项跳过）。
