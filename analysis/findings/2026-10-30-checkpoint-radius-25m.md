# 打卡半径统一到 25 m（对齐官方客户端判定常量）

日期：2026-10-30。范围：`client/`（Kotlin）+ 描述我们行为的文档。
用户裁定：「一切遵循服务端的判断标准。」服务端不下发半径，所以「服务端标准」= 官方客户端判定常量。

---

## §0 结论（一句话）

全仓打卡半径只剩**一个 `25.0` 字面量**（`CheckpointTracker.kt:26` 的 `CHECKPOINT_RADIUS_METERS`），
`RunCheckpoint.DEFAULT_RADIUS_METERS` 由 50 改为指向它；判定仍是**闭区间 `<=`**；
331 个 JVM 单测全绿；文档里描述我们行为的 4 处「30 m」全部改成 25 m。

---

## §1 依据

### 1.1 官方四处都是 `<= 25.0`（jadx 源码实证，不是转述文档）

| # | 位置 | 原文 | 语义 |
| --- | --- | --- | --- |
| 1 | `analysis/jadx-business/sources/com/zjwh/android_wh_physicalfitness/mvi/sport/RunRandomPImpl.java:349`（方法 `:338` `passPointAndBackType`） | `if (com.zjwh.map.gaode.o00O0O.OooO0O0(lat, lng, …) <= 25.0d) { … return fivePoint.getIsFixed() == 1 ? 2 : 1; }` | 随机跑：遍历未过点，`<= 25 m` 即通过，返回 2（定点）/ 1（随机） |
| 2 | `…/mvi/sport/RunSequencePImpl.java:201`（方法 `:196`） | `if (… > 25.0d \|\| fivePoint.getPosition() == 999) { return 0; }` | 顺序跑：**只判第一个未过点**；距离 `> 25 m` 直接 0，等价于「`<= 25` 才通过」；`position == 999` 是哨兵 |
| 3 | `…/core/sport/OooOO0.java:14` | `return this.OooO0OO.OooO0OO(this.OooOo0o, new SWLatLng(d, d2, -1.0d, -1.0d)) <= 25.0d;` | 终点判定（serviceType 5，定点跑） |
| 4 | `…/core/sport/plugin/FivePointPlugin.java:262`（方法 `:255` `OooOOOO`） | `if (dDoubleValue <= 25.0d) { … i = 2; }` | 插件版同样 25 m |

复现命令：

```sh
grep -n "25\.0d" analysis/jadx-business/sources/com/zjwh/android_wh_physicalfitness/\
{mvi/sport/RunRandomPImpl.java,mvi/sport/RunSequencePImpl.java,core/sport/OooOO0.java,core/sport/plugin/FivePointPlugin.java}
```

> 注意一处**容易误判**的相邻命中：`FivePointPlugin.java:201` 也有 `if (d <= 25.0d)`，但那在 `OooOOO(…)` 里，
> 是**地图缩放档位**（`<= 25` → `zoomTo(17f)`，`<= 50` → `zoomTo(19f)`），不是打卡判定。
> 不要把它当成第五个判定点，也不要把那个 50 当成半径。
>
> `docs/25-run-session-contract.md` §4.2/§4.3 的转述与上面源码一致（§4.3 引的就是 `OooOO0` 这段）。
> §4.3 同时记录了终点那条判定「代码在但调用链断了」（`isAroundEnd()` 无调用方）——这与半径取值无关：
> 无论哪套生效，值都是 25。

### 1.2 服务端不下发半径（线上响应实证）

样本目录 `analysis/api/probe-out/20261030-185519/`（4 次真实取点响应的 HTTP 落盘）：

```sh
$ grep -rc 'radius' analysis/api/probe-out/20261030-185519/
analysis/api/probe-out/20261030-185519/00-environment.http.txt:0
analysis/api/probe-out/20261030-185519/01-r4-points-a.http.txt:0
analysis/api/probe-out/20261030-185519/02-r4-points-b.http.txt:0
analysis/api/probe-out/20261030-185519/03-r4-points-c.http.txt:0
analysis/api/probe-out/20261030-185519/99-done.http.txt:0
```

`pointsResModels[]` 的实际形状（同目录 `01-r4-points-a.http.txt`）：

```json
"pointsResModels":[{"lon":113.419915,"lat":22.484687,"isFixed":0,"pointName":"体育馆旁",
                    "glon":113.413449,"glat":22.478424}, …]
```

六个字段，**没有** `radius` / `radiusMeters` / `range`。结论：解析器里那三个候选键今天一个都命中不了，
兜底默认值就是**实际判定值**。这也解释了为什么必须把它改成 25 —— 原来 30 就是我们的判定标准本身，
而不是「服务端没给时的临时值」。

### 1.3 改动前三处不一致（复核属实）

- `CheckpointTracker.kt:9`（改前）`DEFAULT_CHECKPOINT_RADIUS_METERS = 30.0` —— Live 取点链路实际用它
  （`CheckpointRepository.kt:367` 解析 `pointsResModels` 时兜底 → `RunViewModel` → `CheckpointTracker`）。
- `CampusZone.kt:70`（改前）`RunCheckpoint.DEFAULT_RADIUS_METERS = 50.0` —— zonelist / demo 链路。
- `CheckpointTracker.kt:51`（改前）`checkpoint.radiusMeters.takeIf { it > 0.0 } ?: defaultRadiusMeters`
  —— **50 会覆盖 30**，因为 `RunCheckpoint` 的默认值 50 永远 `> 0`，`takeIf` 恒成立。
  即：两条路径的判定半径本来就不同，各自都比官方的 25 宽松。

**关于 50 是不是「跑区多边形半径」的核查**：不是。`CampusZone` 的边界是一个 `boundary: List<GeoPoint>` 多边形，
没有半径概念；`RunCheckpoint.radiusMeters` 的**唯一**消费点是 `isReached()`（`CampusZone.kt:73`）和
上面那个 `takeIf`，两处都是打卡判定，没有第三处调用点（`grep -rn "radiusMeters" client/app/src/main` 全量核对）。
所以直接改成与打卡半径一致，不存在误伤几何。

---

## §2 改动（file:line 前后对比）

### 2.1 单一常量 + 旧名变别名

`client/app/src/main/java/com/campusrun/client/data/run/track/CheckpointTracker.kt`

改前：

```kotlin
/** Default pass radius for a checkpoint, in metres (docs/17 leaves the server value unconfirmed). */
const val DEFAULT_CHECKPOINT_RADIUS_METERS = 30.0
```

改后（`:8-37`）：

```kotlin
/** … 官方四处都是 `<= 25.0`，含 file:line；服务端不下发半径的证据命令 … */
const val CHECKPOINT_RADIUS_METERS = 25.0

@Deprecated("Use CHECKPOINT_RADIUS_METERS; the equivalent value is 25 m.",
            ReplaceWith("CHECKPOINT_RADIUS_METERS"))
const val DEFAULT_CHECKPOINT_RADIUS_METERS: Double = CHECKPOINT_RADIUS_METERS
```

- 新名 `CHECKPOINT_RADIUS_METERS`（`:26`）是**唯一**的 `25.0` 字面量。
- 旧名 `DEFAULT_CHECKPOINT_RADIUS_METERS`（`:37`）保留为**别名**（`= CHECKPOINT_RADIUS_METERS`，无第二份字面量），
  标 `@Deprecated`。之所以不直接删：`CheckpointRepository`、`RunViewModel` 两个调用点已切到新名，
  但旧名对外可见，留着别名可以避免同一改动里再动测试/外部引用；`@Deprecated` 保证新代码不会再用它。
- 构造默认参数 `:74` 从 `DEFAULT_CHECKPOINT_RADIUS_METERS` 改为 `CHECKPOINT_RADIUS_METERS`。
- `update()` 的判定行（`:87`）**语义未动**，只加了一行注释说明为什么必须是 `<=`：

```kotlin
// Closed interval on purpose: the official client passes at exactly 25.0 m (`<= 25.0d`).
val passed = state.passed || (eligible && distance <= state.radiusMeters)
```

### 2.2 `RunCheckpoint.DEFAULT_RADIUS_METERS`：50 → 25

`client/app/src/main/java/com/campusrun/client/data/location/CampusZone.kt`

改前 `:70`：

```kotlin
companion object {
    const val DEFAULT_RADIUS_METERS = 50.0
}
```

改后 `:85`：

```kotlin
const val DEFAULT_RADIUS_METERS: Double = CHECKPOINT_RADIUS_METERS
```

（`import com.campusrun.client.data.run.track.CHECKPOINT_RADIUS_METERS` 加在 `:3`；`isReached` `:73` 仍是 `<=`，加了注释。）

### 2.3 保留「服务端给了就用服务端的」

`client/app/src/main/java/com/campusrun/client/data/location/CheckpointRepository.kt:366-369`：

```kotlin
// A server radius wins; today the server never sends one (every live `pointsResModels[]`
// is `{lon,lat,isFixed,pointName,glon,glat}`), so this default is the value that judges.
radiusMeters = obj.double("radius", "radiusMeters", "range")
    ?: CHECKPOINT_RADIUS_METERS,
```

`CampusZoneRepository.kt:197-199` 同理（`doubleOrNull("radius", "radiusMeters", "range") ?: RunCheckpoint.DEFAULT_RADIUS_METERS`），
只加注释、逻辑不变——三个候选键原样保留。

`RunViewModel.kt:20/97` 只把 import 与默认参数换成新名，行为不变。

### 2.4 上下界

`<=` 未变。三个判定面全部是闭区间：
`CheckpointTracker.update`（`CheckpointTracker.kt:87`）、`RunCheckpoint.isReached`（`CampusZone.kt:73`）、
以及 UI 侧 `LocationCard.kt:412`（`distanceMeters <= checkpoint.radiusMeters`，只做「已到达」文案，与判定同界）。

---

## §3 测试

`client/app/src/test/java/com/campusrun/client/data/run/track/CheckpointTrackerTest.kt`
（17 个用例，含新增 4 个 / 改写 2 个）：

| 用例 | 位置 | 断言 |
| --- | --- | --- |
| `defaultRadiusIsTheOfficialTwentyFiveMetres` | `:62` | `CHECKPOINT_RADIUS_METERS == 25.0`（钉死字面量）；`DEFAULT_CHECKPOINT_RADIUS_METERS` 别名同值；24 m 北 → **通过** |
| `twentyNineMetresIsOutsideTheDefaultRadius` | `:76` | **29 m 北 → 不通过**（改前这条是「通过」，正是本次要扭转的行为）；`distanceMeters ≈ 29 ± 0.5` |
| `exactlyTheRadiusPasses` | `:87` | **恰好 25.0 m → 通过**（对齐官方 `<=`） |
| `justPastTheRadiusDoesNotPass` | `:103` | **25.1 m → 不通过**；先断言实测距离确实 `> 25` 且 `<= 25.1 + 1e-9` |

**距离怎么造的**：新增 `boundaryPointNorthOf(from, meters)`（`:48`）——在同一经线上对纬度做 64 次二分，
取 `GeoMath.distanceMeters(from, p) <= meters` 成立的**最大**纬度增量。haversine 在该尺度对纬度单调，
所以得到的是「半个 double 精度内恰好 ≤ 目标值」的点，不是近似值硬凑：

- `boundaryPointNorthOf(origin, 25.0)` 实测 25.0000000001 m 量级（断言容差 1e-6）；
- `boundaryPointNorthOf(origin, 25.1)` 实测严格 `> 25.0` 且 `≤ 25.1`，即落在 25 与 25.1 之间。

这样「恰好 25 通过 / 25.1 不通过」两侧都真的贴着边界，而不是 24.9 / 25.2 这种含糊值。
夹具用的是 `GeoMath.distanceMeters` 本身（被测的是比较符与常量，不是 haversine），不构成自证。

另外 `client/app/src/test/java/com/campusrun/client/data/location/CampusZoneParserTest.kt:43`
新增 `checkpointWithoutARadiusGetsTheServerStandard`：JSON 里点位**不带** `radiusMeters` 时，
解析出的 `radiusMeters == 25.0` 且等于 `RunCheckpoint.DEFAULT_RADIUS_METERS`，直接钉住 50→25 这条路径。

**已有的半径相关断言没有需要改的**：`CampusZoneParserTest.kt:34` 断言的是服务端显式给的 `40`
（服务端半径覆盖默认值，本次不涉及）；`FakeLocation.kt:87-88` 与 `RunViewModelTest.kt:1044-1046`
显式传 50/30/40 是**测试夹具的显式值**（服务端半径覆盖语义），不是默认值断言，保留原样——
它们恰好证明「显式半径仍然说话」。

### 运行结果

```sh
cd client && ./gradlew :app:testDebugUnitTest --console=plain --rerun-tasks
```

```
> Task :app:testDebugUnitTest

BUILD SUCCESSFUL in 5s
26 actionable tasks: 26 executed
```

聚合（43 个测试类，全部 `app/build/test-results/testDebugUnitTest/*.xml` 的 `time` 均为当次运行 20:30:01）：

```
classes=43 tests=331 failures=0 errors=0 skipped=0
```

`date`：`2026年 10月 30日 星期五 20:30:01 CST`

用例数账：`CheckpointTrackerTest` 由 14 增至 17（+4 新增、-1 改名并改语义 = 净 +3），
`CampusZoneParserTest` +1；本轮第一次全量跑得 330（含 `CheckpointTrackerTest` 的 +3），
补上 parser 用例后 331，即上面这一份 `--rerun-tasks` 全量。

---

## §4 文档同步清单

先全仓 grep（`grep -rn "30 *m\|50 *m\|半径" docs/ client/README.md`），命中如下，逐条处理：

| 文件:行 | 改前 | 改后 |
| --- | --- | --- |
| `client/README.md:96` | 「Demo 用内置虚构校园区；**默认 30 m 半径**，服务端给了半径就用服务端的。」 | 「**判定半径 25 m**（官方客户端 `<= 25.0d`），服务端给了半径就用服务端的。」 |
| `client/README.md:202` | 「半径字段给就用、没给用 30 m。」 | 「半径字段给就用、没给用 25 m（= 官方客户端判定常量，服务端今天不下发这个字段）。」 |
| `client/README.md:259-260` | 「服务端打卡半径字段名：给了就用，没给默认 30 m。」 | 改为「三个候选键都读；服务端今天完全不发；兜底 25 m；指向本报告」 |
| `client/README.md:279` | 「`CheckpointTracker`：30 m 默认半径」 | 「`CheckpointTracker`：25 m 默认半径」 |

**没有改的**（核对过，不是我们的行为描述或不是打卡半径）：

- `client/README.md:261`「精度 ≤ 50 m」——`SportJniUtils.isValidPoint` 的**定位精度**阈值，与打卡半径无关。
- `docs/25-run-session-contract.md:279`、`docs/17-location-and-run-contract.md:130` 的 `radius`——签名参数里的
  **GNSS 精度半径**，不是打卡半径。
- `docs/25-run-session-contract.md` §4.2/§4.3——描述官方行为，原文已经是 25 m，无需改。
- `analysis/findings/2026-10-30-checkpoint-order-map.md:149`、`2026-10-30-run-abandon-and-order-e2e.md:198`——
  历史 findings，记录的是**当时**的 30，按边界要求不改。

**`docs/22-client-minimal.md` 无命中**：任务书说该文件有一处「30 m check-in radius」，
但 `grep -n "30\|半径\|打卡" docs/22-client-minimal.md` 与 `grep -n "30 *m\|50 *m"` 均无该行
（只有 `semesterValidDis` 的「米」、`profile/ProfileMappingTest` 的「米→公里」等）。
判断为任务书所述位置在文件最近改动中已不存在，**不凭空插入**；`docs/24-api-reference.md` 同样无打卡半径内容
（`grep -n "radius\|半径"` 零命中）。若协调者手里有具体行号，请给出，我再补。

---

## §5 风险

1. **收窄半径后原来能过的点现在可能过不了（主要风险）。** 25–30 m（Live 链路）与 25–50 m（zonelist/demo 链路）
   的环带内，旧客户端自己判「已到」，官方与服务端不认。真机表现会是「站在点位旁边 5–25 m 处，UI 不再算打卡」。
   这是**更接近官方**的方向，但对只跑过旧版本的体验者会被感知为「变难了」。
2. **反方向风险：我们可能比服务端严格。** 这里唯一被证明的是「官方客户端判 25 m」；服务端真正用哪个值，
   静态与线上响应都**给不出**（服务端不下发半径，也没有回包告诉我们哪次打卡被认）。
   如果服务端其实用 30 或别的值，25 会让我们少打点。要定论只能做一次**真实结束跑的对拍**
   （跑到某个点 26–29 m 处停住 → 看服务端记录的 `isPass`/有效点数）。在此之前，25 是唯一有源码证据的取值。
3. **`takeIf { it > 0.0 }` 的边界**：服务端将来若真的下发 `radius: 0`，`0.0` 会被当作「没给」而落到 25。
   这是原有行为，本次未改（改了会更难推理，且当前无字段）。若以后服务端开始发 0 表示「精确踩点」，
   需要重新审这一行。
4. **别名常量**：`DEFAULT_CHECKPOINT_RADIUS_METERS` 仍是 `const`，`@Deprecated` 只是编译器提示，
   不会让误用失败。仓库内已无 `main/` 引用（只剩测试里一条**故意**断言别名的用例），风险可控。
5. **未验证的 UI 层**：`LocationCard.kt:412` 与地图打卡圆半径都用 `checkpoint.radiusMeters`，
   改常量后视觉上圆会变小（50→25 的路径尤其明显）。本轮只跑单测，**没有**装 APK、没有截图，
   地图/卡片观感需要真机看一次。
