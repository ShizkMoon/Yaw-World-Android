# 点位过滤：改用官方四维加权打分制的可行性评估

- 日期：2026-11-02
- 范围：**只读分析**，除本文外未改任何文件，未跑 gradle，未 commit。
- 依据：`analysis/findings/2026-11-02-native-point-filter.md`（下称「前文」）的 `isValidPoint` 反汇编规格 + 本次新查的 dex 调用链 + `client/` 现状。
- 标注：**(confirmed)** = 文件里的代码/反汇编直接可见；**(derived)** = 由代码语义推出但未动态验证；**(unverified)** = 没拿到证据，**不猜**。

---

## 0. TL;DR

1. **四维里三维能拿到，一维（`bdG`）拿不到等价物。** 卫星数（`GnssStatus`，已在采）、精度（`Location.getAccuracy()`，已在采）、速度（`Location.getSpeed()`，已在采）都能对上；高德 `getGpsAccuracyStatus()` 的 `GOOD/BAD/UNKNOWN` **在原生 API 里没有对应量**，用 `Location` 的任何字段都还原不出来。`locationType==1` 可以近似成 `getProvider()=="gps"`，但不等价（高德 `LOCATION_TYPE_GPS` 还包含"GPS 为主 + 网络/缓存补偿"的结果，而 `provider` 只说明这条 fix 由哪个 provider 产出）。
2. **我们对 `bdG` 现在写的是猜的值**：`RunReportBuilder.kt:565` 用 `accuracy<=30m ? 1 : 2` 硬派。这既不是官方的值，**也不是官方的语义方向**（官方 `2` 是 BAD、`1` 是 GOOD，而我们按精度派生，等于把"精度"复制进了两个维度）。这是本文最必须堵掉的那条"编数据"。
3. **只换「接受判定」是安全的，换「距离语义」不是。** 打分制本身（4 个 tier 相加 `>65`）可以在不引入假数据的前提下用"三真维 + 一维按下界记 15 分"落地；但前文 §6.2 的官方距离语义（`d2 = ms/(m×60)` 其实是**配速**，`<2.0` 即快于 2 min/km ⇒ 该跳不计里程）是**另一套规则**，它和打分制耦合在同一个 `if (isValidPoint)` 分支里，得分开评估。我方两条距离规则与官方的偏差**方向相反**：`<0.5 m` 让我们比官方**少算**（站定抖动官方是累加的），而 `>150 m` 才丢让我们比官方**多算**（官方按配速 `<2.0` 计算，单跳 42–150 m 的跳变它也不计，我们却计）。
4. **建议：分三步，先做第一步。** 第一步只做「记真数」（`count`/`bdS`/`provider` 写真实值，`bdG` 保持未知并**明确标注为未知**），不动判定；第二步用「三真维 + gpsTier 取固定 15 分下界」的降级打分替换 `MAX_ACCURACY` 与 `MIN_SAMPLE_SPACING`，保留 `150 m` 跳变与 mock 拒收；第三步（可选、单独评审）才碰 `type=7` 距离语义。

---

## 1. 四维可获得性

| 维度 | 官方来源（前文 §2） | Android 原生 | 我们采了没 | 结论 |
| --- | --- | --- | --- | --- |
| **卫星数 `count`** | `AMapLocation.getSatellites()` = 参与定位的卫星数 | `GnssStatus.Callback#onSatelliteStatusChanged` + `GnssStatus.getSatelliteCount()/usedInFix(i)`；`LocationExtras`（见下） | **采了**：`AndroidLocationSource.kt:53-63` 逐颗判 `usedInFix` 计数；`:284` 塞进 `LocationFix.satellites` | **能**（同一物理量） |
| **GPS 状态 `bdG`** | `AMapLocation.getGpsAccuracyStatus()`，常量 `GPS_ACCURACY_GOOD=1 / BAD=0 / UNKNOWN=-1`（`AMapLocation.java:88-90`） | **没有等价物** | 没采；行里是猜的（§2） | **不能**（详见 §1.2） |
| **精度 `radius`** | `AMapLocation.getAccuracy()`（米，水平） | `Location.getAccuracy()` + `Location.hasAccuracy()` | **采了**：`AndroidLocationSource.kt:278`，无值写 `Float.NaN` | **能**（同一 API 语义，高德就是包了一层平台 Location） |
| **速度 `bdS`** | `AMapLocation.getSpeed()`，`android.location.Location` 语义 = **m/s** | `Location.getSpeed()` + `Location.hasSpeed()` | **采了**：`AndroidLocationSource.kt:282`，无值写 `0f` | **能**（单位/符号见 §1.3） |
| **`locationType==1`** | `AMapLocation.getLocationType()`，`LOCATION_TYPE_GPS = 1`（`AMapLocation.java:98`） | `Location.getProvider()` 返回 `"gps"`/`"network"`/`"passive"`/`"fused"`/自定义 | **采了**：`:279` `provider ?: "unknown"` | **近似**（不等价，见 §1.4） |

### 1.1 卫星数：能，但要注意"时间对齐"

`GnssStatus.Callback` 的回调频率**独立于** locfix 回调。`AndroidLocationSource.kt:53-63` 把最近一次的 `usedInFix` 计数存在 `@Volatile satellitesUsed` 里，`toFix()` 在定位回调到来时读它。若某一秒 GNSS 引擎还没回调，这个值是**上一次的**（`stop()` 时清 0，`:223`）。误差最多一个 GNSS 回调周期，对 3/5/8/15 分档而言通常不改变档位；但**冷启动第一点可能拿到 0**（还没收到 GNSS 回调），这一点会直接决定 `countTier=0` 还是 `>=25`。

另一条路 —— `Location.getExtras().getInt("satellites")` —— 是**平台 GNSS HAL 的惯例**而非公开契约：AOSP 的 `LocationManagerService` 在部分实现里放 `"satellites"`（int）和 `"satelliteCount"`，但**没有任何文档保证存在**。核实过 API 36 的 `android.jar`（`javap` 输出）——`Location` **没有** `getSatelliteCount()` 之类的方法，只有 `getExtras()`；`GnssStatus` 才有 `getSatelliteCount()`/`usedInFix()`/`getCn0DbHz()`/`getConstellationType()`。所以：**优先 `GnssStatus`（已实现），`getExtras().getInt("satellites")` 只作为兜底，且必须判 `containsKey`**。

> 官方 `AMapLocation.getSatellites()` 是从高德 SDK 自己的 GNSS 通道来的，`AMapLocation.java:168/741` 默认 0、`:504` 由 setter 写入 —— 与我们"最近一次 `usedInFix` 计数"是**同类量**，不是"卫星总数"。不要改成 `satelliteCount`（总数）—— 那会把 `countTier` 系统性抬高。

### 1.2 GPS 状态 `bdG`：**拿不到，没有等价物**

这是本任务最硬的一条结论，明确说清楚：

- 反编译的 `AMapLocation` 里，`C` 字段只在 `:170`/`:743` 被初始化成 `-1`，在 `:444` 由**公开 setter** `setGpsAccuracyStatus(int)`（`:443`）写入，且 `:46` 可从 Parcel 反序列化。**整个反编译产物里没有任何一处调用这个 setter** —— 也就是说这个值**由高德 SDK 内部（很可能是 native 定位引擎或服务端下发的定位结果）填的**，不在 dex 里可复现。**(confirmed：全仓 grep `setGpsAccuracyStatus` 只命中定义处)**
- 平台侧没有任何"GPS 质量等级"字段。逐项排除（都读过 API 36 `android.jar` 的 `javap` 签名）：
  - `Location.getAccuracy()` —— 只是一个标量，官方的 XML 里 `bdG` 与 `radius` 是**两个独立维度**，用精度反推就是重复计分（我们现在的写法正是这个错误）；
  - `Location.getSpeedAccuracyMetersPerSecond()` / `getBearingAccuracyDegrees()` / `getVerticalAccuracyMeters()` / `getMslAltitudeAccuracyMeters()` —— 都是精度类，且 `hasXxx()` 在多数设备上为 false；
  - `Location.getExtras()` —— 契约空白，不同 HAL/Vendor 键名不同，**不能当"GPS 质量"读**；
  - `GnssStatus` 的 C/N0 —— 可以算"信号好不好"，但那是**我们的启发式**，与高德的分类函数无对应关系，且会引入一个"看起来像官方其实不是"的新维度；
  - `LocationManager.isProviderEnabled` / `GNSS_PROVIDER` 的 `GnssCapabilities` —— 描述能力，不描述本次定位质量。
- 结论：**`bdG` 不能等价，也不该假装等价。** 见 §6 的处理方式。

### 1.3 速度 `bdS`：能，单位是 m/s

- `AMapLocation.getSpeed()` 直接 `return this.w;`（`AMapLocation.java:317-319`），`w` 在 `:756` 由 `location.getSpeed()` 赋值 —— **就是平台 m/s**，无换算。
- 官方只判 `speed > 0` 给 10 分（前文 §3 `0x10fcc fcmp s0, 0.0` + `csel ... gt`），**不看大小、不判上限**。所以"符号语义"只有一点要注意：**`getSpeed()` 在静止时常常是 `0.0`（`hasSpeed()==false` 时我们写 0f），也可能是一个极小的正数**（多普勒噪声）。前者 0 分、后者 10 分 —— 这 10 分在阈值 65 附近是决定性的（§4 例子 A'）。
- 我们现在 `AndroidLocationSource.kt:282` 已经按 `hasSpeed() ? speed : 0f` 采了，但 **`TrackSample` 里没有这个字段**（`RunTrack.kt:8-59`），所以判定端拿不到它。要用必须先把它带进样本（§6 阶段 2）。

### 1.4 `locationType==1` vs `getProvider()=="gps"`：**近似，不等价**

高德的 `LOCATION_TYPE_*`（`AMapLocation.java:91-99`）：`GPS=1`、`SAME_REQ=2`、`FAST=3`、`FIX_CACHE=4`、`WIFI=5`、`CELL=6`、`AMAP=7`、`OFFLINE=8`、`LAST_LOCATION_CACHE=9`、`COMPENSATION=10`、`COARSE_LOCATION=11`、`NETWORK=12`。

平台 `provider` 只有 `gps`/`network`/`passive`/`fused`（+厂商自定义）。差异点：

- 高德的 `1` 是**它自己的判定**，包含"GPS 为主但做过网络/缓存补偿"的结果；平台 `provider=="gps"` 是"这条 fix 由 GPS_PROVIDER 产出"，两者**在正常跑步时高度重叠**，在弱信号下会分叉（高德可能给 `2/4/9/10`，平台仍给 `gps`）。
- 反过来，平台 `fused`（GMS 融合）会被我们判为"非 GPS"——官方没有 `fused` 这个概念。我们本来就不注册 fused（`AndroidLocationSource.kt` 只注册 `GPS_PROVIDER`/`NETWORK_PROVIDER`，`:228-233`），所以这条影响有限。
- **近似方案**：`provider == LocationManager.GPS_PROVIDER`（即 `"gps"`）。已在 `LocationSafety.kt:105` 用过同一判据。必须**明确记成"近似"**，不要写进注释说"与官方等价"。

### 1.5 硬条件"与上一点坐标完全相等"

前文 §2 已确认官方是 `gLat`/`gLon` **双 double 精确相等**（`isEquals`）。我们这边 `RunTrack.append` 用的是 `raw < 0.5 m`（`RunTrack.kt:231-235`），**是另一个东西**。要"更像官方"应改成 `previous.point.latitude == sample.point.latitude && previous.point.longitude == sample.point.longitude`（精确相等）。注意：我们的坐标从 `GCJ-02` 转换来（`LocationFix.kt:20`），两次转换同一 WGS84 输入是确定性的，所以精确相等判定是稳定的。**(derived)**

---

## 2. 行字段现状（逐条 `file:line`）

`RunReportBuilder.rowsOf` 是行对象唯一生产者（`RunReportBuilder.kt:461-617`）。

| 键 | 现在怎么写 | 证据 | 判定 |
| --- | --- | --- | --- |
| `count` | **恒 0** | `RunReportBuilder.kt:568` `addProperty("count", 0)` | 与官方差一个数量级（官方是 0–30+ 的卫星数）。`count` 恒 0 在**打分器眼里等于 `countTier=0`**，但我们并没有打分器，所以今天只影响"像不像官方"。同文件 `:383-387` 与 `RunTrack.kt:48-50` 都写了"每一行的 `count` 恒为 0"，且 `count=-999` 是官方**合成总计行**的哨兵（`BaseRunPImpl.java:2391`）——这两点都对，**不用改**那两处注释，要改的是 `:568` 这个值。 |
| `bdG` | **由精度猜**：`accuracy<=30m ? 1 : 2`，NaN 也给 1 | `RunReportBuilder.kt:565` | **是编的**。官方 `bdG` 来自 `getGpsAccuracyStatus()`，与精度无因果；我们的映射还**方向地**把精度复算了第二遍（精度已经在 `radius` 里）。必须改（见 §6 阶段 1）。 |
| `bdS` | `step*1000.0/elapsed`（m/s），`elapsed` 是**距首点**的时间 | `RunReportBuilder.kt:566`；`elapsed` 定义在 `:496`（`sample.timestampMillis - firstTs`） | 值本身是 m/s（与官方同单位），但**分子分母的基线不一致**：`step` 是"距上一个**有效**点"（`:474-485`），`elapsed` 是"距**首**点"。全接受时 `elapsed` 的差分正好是一跳的时长，正常跑动能对上；但**暂停/恢复**后 `elapsed` 含暂停墙钟而 `step` 不含，**首点被拒**时同理。既有问题，不是打分制引入的，但一旦把 `bdS` 拿去判分就变成"判定依据里带 bug"。 |
| `radius` | `accuracy`，NaN 写 `0f` | `RunReportBuilder.kt:590` | **NaN→0 是危险的**：native 对 NaN 判 `radiusTier=0`（前文 §4.1），而行里写 0 会让任何"按行回放打分"的逻辑给 `radiusTier=30`。行与 native 口径不一致，且偏向"更好看"。 |
| `locType` | 恒 0 | `RunReportBuilder.kt:582` | 官方写 AMap `locType`（GPS 点=1）。恒 0 意味着**任何按行回放的 `locationType==1` 硬条件都会失败**。 |
| `type` | `5/6/0/-1/8` | `RunReportBuilder.kt:605-612` + `RunTrack.kt:66-79` | 不做 `7`（"跳太快不计里程"），文档已声明（`RunTrack.kt:56-57`）。 |

**采集端是否已经拿到值？** 拿到了但**没进样本**：

- `LocationFix`（`LocationFix.kt:4-17`）有 `accuracyMeters` / `speedMetersPerSecond` / `provider` / `satellites` 四个字段，`AndroidLocationSource.toFix()` 全部填了（`:271-285`）。
- 但 `RunSessionMachine.ingest` 构造 `TrackSample` 时**只搬了 `accuracyMeters` 和 `altitudeMeters`**（`RunSessionMachine.kt:151-157`），`satellites` / `speed` / `provider` 全部丢掉。`TrackSample` 本身也没有这三个字段（`RunTrack.kt:8-59`），`TrackStore.StoredPoint` 也没有（`TrackStore.kt:361-377`），所以**进程重建后更拿不回来**。

结论：打分制需要的 3 个真维（count/radius/speed）里，**只有 radius 流到了判定端**；count 和 speed 都在 `ingest` 门口被丢了。这是"改打分制"的前置工程量。

`LocationSafety` 里已经有 `satellites <= 0` 的弱信号提示（`LocationSafety.kt:110-115`），说明这个量在 UI 层是"有用但没人用"的状态。

---

## 3. 打分制能不能等价落地：逐维裁决

| 维度 | 能否等价 | 落地方式 |
| --- | --- | --- |
| countTier | ✅ 能 | 直接用 `satellites`，但**要不要用 `usedInFix` 口径**必须写清楚 |
| radiusTier | ✅ 能 | 直接用 `accuracy`；NaN 必须**保持 0 分**（与 native 一致），行里也不要再写 0 冒充"精度 0 米" |
| speedTier | ✅ 能 | 需要把 `Location.getSpeed()` 带进 `TrackSample`（当前丢了） |
| gpsTier | ❌ **不能** | 只有两个选择：① 固定取下界 15 分（等于承认"高德若判 GOOD 我们少 15 分"）；② 继续按精度猜（= 编数据）。**推荐 ①** |
| isGps 硬条件 | ⚠️ 近似 | `provider=="gps"`，且必须在注释里写"近似" |
| 坐标精确相等 | ✅ 能 | 改掉 `0.5 m` |

**关键结构性后果（必须写清楚，否则会以为是"调了个阈值"）**：

官方阈值 65 分，而 `gpsTier` 在固定 15 分时的**满分只有 85**（30+30+10+15）。这会把接受边界压得很紧：

- `countTier` 必须 ≥ 25（8 颗以上）才可能过线（15+30+10+25=80 是唯一 80 的构型；再低就只有 70/65/55…）；
- 具体地：`gpsTier=15` 时，**唯一能过 65 的组合是** count≥8 且 radius<10 且 speed>0（25+30+10+15=80），或 count≥15 且 radius<10 且 speed=0（30+30+0+15=75），或 count≥15 且 radius∈[10,50) 且 speed>0（30+20+10+15=75），或 count∈[8,15) 且 radius∈[10,50) 且 speed>0（25+20+10+15=70）；
- 反过来说：**8 星、10–50 m、在动** → 70 分，过；**5–7 星、任何精度、静止** → 最多 15+15+30+0=60，**必拒**。

这等于把"接受判定"从一个"精度+距离"的几何过滤器，变成一个"**有没有 8 颗星 + 在不在动**"的门。而 `GnssStatus` 在城市楼间/树下经常给不到 8 颗 —— 这会在两栏楼之间跑出**大量 `-1` 行 + 大量被拒距离**，比现状保守得多（现状只看精度）。**这一点在评估阶段必须让产品侧看见，不能只当"换个公式"。**

---

## 4. 真实分数算例（改动前 vs 改动后）

算例用 `analysis/findings/2026-11-02-native-point-filter.md` §4 的化简逻辑逐字实现，脚本在 `/tmp/score_calc.py`（仓库外、可复算，未入库）。坐标基准取 `30.27400N, 120.12800E`（校园量级），`1e-5°` 纬度 ≈ 1.112 m、经度 ≈ 0.960 m（haversine 实算）。

分档函数：`countTier` 3/5/8/15 → 0/5/15/25/30；`gpsTier` `==1/==2/其他` → 30/20/15；`radiusTier` `<10/[10,50)/[50,100)/≥100` → 30/20/10/0（NaN=0）；`speedTier` `>0` → 10 else 0。`score > 65` 才接受。

### 例 1｜静止点（5 s 只挪 0.3 m，`speed=0`）

| 输入 | 现值 | 官方分 | 我们现状 | 换成打分制（`bdG` 取 15） |
| --- | --- | --- | --- | --- |
| 12 星 · 8 m · 静止 | `sat=12, acc=8, speed=0` | 25+30+30+0 = **85 → 接受** | `0.3 m < 0.5 m` → **拒**（`TOO_CLOSE`，距离不加） | 25+15+30+0 = **70 → 接受**，且按官方口径**会计入距离**（§5.3） |
| 12 星 · 8 m · 静止，`bdG` 若真是 GOOD | 同上 | 85 | 拒 | 25+30+30+0 = **85 → 接受** |

要点：**我们唯一"比官方严"的地方恰好是站定抖动**，而官方在这里是放行的（前文 §4.2 的 100 分构型同理）。若照抄打分制，一场 5 分钟站在原地的"跑步"会按每跳 0.3 m、5 s 两点攒出 ≈ 18 m 的假里程（60 跳 × 0.3 m）。**这条不建议跟。**

### 例 2｜110 m 精度点（`radiusTier=0`，跳 11.5 m / 5 s，配速 7.25 min/km）

| 输入 | 现值 | 官方分 | 我们现状 | 换成打分制（`bdG`=15） |
| --- | --- | --- | --- | --- |
| 9 星 · 110 m · 2.3 m/s | 9,1,110,2.3 | 15+30+0+10 = **65 → 拒**（严格 `>`） | `110 > 100` → **拒**（`LOW_ACCURACY`） | 15+15+0+10 = **40 → 拒** |
| 15 星 · 110 m · 2.3 m/s | 15,1,110,2.3 | 30+30+0+10 = **70 → 接受** | **拒** | 30+15+0+10 = **55 → 拒** |
| 15 星 · 110 m，若 `bdG` 真是 GOOD | 同上 | 70 → 接受 | 拒 | 70 → **接受** |

要点：**这一条完全取决于 `bdG`。** 前文 §4.2 的"官方接受 110 m 精度点"是建立在 `getGpsAccuracyStatus()==1` 之上的；我们拿不到这个值，用下界 15 分就再也拿不回 70 分。也就是说：**"官方会接受的 110 m 点"这个结论，对我们不可用。** 这正是"不能等价"的具体代价，必须让上游知道，而不是把 `bdG` 猜成 1 去"复现官方的宽松"。

### 例 3｜正常跑动（14 m / 5 s = 2.8 m/s，配速 5.95 min/km）

| 输入 | 现值 | 官方分 | 我们现状 | 换成打分制（`bdG`=15） |
| --- | --- | --- | --- | --- |
| 8 星 · 6 m · 2.8 m/s | 8,1,6,2.8 | 25+30+30+10 = **95 → 接受** | 全过 → **接受**，距离 +14.0 m | 25+15+30+10 = **80 → 接受** |
| 8 星 · 6 m，若 `bdG` 是 BAD(0) | 8,0,6,2.8 | 25+20+30+10 = **85 → 接受** | 接受 | 25+15+30+10 = 80 → 接受 |
| 5 星 · 6 m · 2.8 m/s | 5,1,6,2.8 | 15+30+30+10 = **85 → 接受** | 接受 | 15+15+30+10 = **70 → 接受**（勉强） |
| **0 星** · 6 m · 2.8 m/s | 0,1,6,2.8 | 0+30+30+10 = **70 → 接受** | 接受 | 0+15+30+10 = **55 → 拒** |

要点：正常跑动两边都接受，但 **`bdG` 下界会把"星少/冷启动"的点推过界**。特别是零星的第一个点（开机/隧道出来），官方（GOOD）收，我们（下界）拒——**会多一行 `-1`，且下一跳距离从"上一有效点"量起**，距离本身不会丢太多（因为基线不推进），但行里 `type` 序列会与官方不一致。

### 例 4（附加）｜跳变 200 m / 5 s：**打分制根本管不住它**

`16 星 · 5 m · 40 m/s` → 30+30+30+10 = **100 → 接受**（官方也接受，前文 §4.2）。官方是用**后面的距离分支**（前文 §6.2 `Oooo`）把它挡住的：`d2 = 5000/(200×60) = 0.42 < 2.0` ⇒ `type=7`、`totalDis` 不加。也就是说：

> **`isValidPoint` 是"收不收这个点"，不是"算不算这段距离"。** 我方把两件事混在一起（`RunTrack.append` 返回 `appended` 同时决定建行与加距离，`RunTrack.kt:211-249`）。换打分制只能换前半句，后半句得另外单独换。**这是本任务最重要的架构发现。**

补充：`d2 = ms/(m×60)` 是官方那个"速度"的真实语义 —— `5000/(14×60)=5.95`、`5000/(0.3×60)=277.78`、`5000/(200×60)=0.42`。它**不是 m/s**，是"每公里分钟数"的量纲（前文 §6.2 已经指出 `j3/(d×60)` 不是物理速度）。所以官方那条 `d2 < 2.0` 的真实含义是"**配速快于 2 min/km，即 >30 km/h** ⇒ 视为跳变，不计里程"。这解释了为什么它不需要 150 m 这种距离常量：**5 s 采样下 2.0 min/km 等价于单跳 >41.67 m**。

---

## 5. 连锁影响

### 5.1 接受/拒绝的变化（只换判定、`bdG`=15 时）

| 场景 | 现在 | 换后 | 方向 |
| --- | --- | --- | --- |
| `accuracy ∈ (100, +∞)` | 拒 | `radiusTier=0`，最好情况 30+15+0+10=**55** ⇒ 仍拒 | 不变（官方靠 `bdG=30` 才够 70，见 §4 例 2） |
| `accuracy = NaN` | **放行**（`TrackMath.isAcceptableAccuracy`，`RunTrack.kt:127-128`） | `radiusTier=0` ⇒ 最多 30+15+0+10=55 ⇒ **拒** | **变严**（个别机型上报 NaN 会从此不进轨迹） |
| `0.01–0.49 m` 抖动 | 拒（0.5 m 规则） | 精确相等才拒 ⇒ 按官方会**接受并计入距离** | 变松 + 距离变多 |
| `>150 m` 单跳 | 拒（不计距离，仍出行） | 打分制**不管**；只有半径/星数可能顺带拒掉 | 不变（除非同时在 §5.3 换距离语义） |
| 5–7 星、精度好、在动 | 收 | `15+15/30+30+10` = 70–85：`bdG`=15 时 **70 → 收**；`bdG` 若 BAD(0) 时 15+20+30+10=75 → 收 | 基本不变 |
| 5–7 星、精度好、**静止** | 收 | `15+15+30+0 = 60 → 拒` | **变严**（这是打分制最真实的行为变化） |
| 0 星（冷启动） | 收 | `0+15+30+10 = 55 → 拒` | **变严** |
| `network`/`passive` 点 | 收（只看坐标合法性） | **必拒**（`provider!="gps"`） | **变严** |
| mock 点 | 拒，**且不出行**（`RunTrack.kt:212-215` 直接 return） | 官方不看 mock，会收 | 官方更松；**建议保持现状**（见 §7） |

### 5.2 对 `distanceMeters` / `totalDis` / 签名

- `distanceMeters` 是 `RunTrack.distanceMeters`（`RunTrack.kt:185-186`），只在 `append` 里 `+= raw`（`:243`）。
- `RunReportBuilder.build` 用 `input.distanceMeters.toInt()` 作为签名 `totalDis`/`validDis`（`RunReportBuilder.kt:832` `distanceOf`；签名串 `:688`/`:696`，body `:817`/`:825`），**同时也是 `paceMinutesPerKm`（`:304`）与 `storedSpeed`（`:327`）的输入**。
- 所以：判定变严 ⇒ 更多点被判 `-1` ⇒ **`distanceMeters` 变小** ⇒ `totalDis`、`validDis`、签名里的 `speed`（`storedSpeed` 的整数值）**全部跟着变**。这不是"只影响轨迹显示"，**会影响签名串**。
- 行内 `totalDis`（`:520`）是按 `input.distanceMeters * distanceShare` 铺的，`distanceShare` 用的是 `pathLength`（`:486`，由 `steps[]` 求和）。注意 `steps[]` 的算法**独立于 `RunTrack`**（`:474-485` 自己重算 hop 并按 `MAX_HOP_METERS` 截断），所以**改 `RunTrack` 的接受规则时必须同步改 `rowsOf` 的 `steps[]`**，否则行内 `totalDis` 的分摊与签名值会分叉 —— 文件自己的注释（`:471`）已经把"签名里的 `distanceMeters` 仍是唯一来源"写死了，改一边不改另一边就会立刻违约。
- `RunCompletion.isUploadable`（`RunCompletion.kt:64-65`，`>30s && >=100m`）：距离变小可能让一场原本能上传的跑**掉到 100 m 以下**，直接变成"太短不上传"（`RunSessionController.kt:214-224` 已有该分支）。

### 5.3 对 `totalAscent`

`totalAscent` 用 `samples` **全部行**（含 `type=-1`，`RunReportBuilder.kt:389-400` 的注释明确说明"也参与"）。所以：

- **只要样本还在 `samples` 里**，判定变严**不改变** `totalAscent`（因为它不看 `rowType`）。
- 唯一会改 `totalAscent` 的是 **mock 点是否出行**：现在 mock 直接不建行（`RunTrack.kt:212-215`），若按官方放开 mock，mock 点的 `bdA` 会进入中位数包络，`max-min` 可能显著变大。→ **又一条"别动 mock"的理由。**
- 另外 `bdA` 缺失写 0.0（`:409-410`），大批"非 GPS 点"若被放进来会把海拔序列压到 0，包络 `max-min` 反而变大 —— 但现在非 GPS 点本来就进（只看坐标），不受影响。

### 5.4 对行数与 10 秒窗口

- **行数**：`RunTrack` 对"被拒但坐标合法"的点仍然建行（`:218`/`:223`/`:233`/`:238`），只有 mock 不出行。所以换判定**不改变行数**（除 mock）。行数与 `count != -999` 无关（前文 §6.2、`RunReportBuilder.kt:383-387`）。
- **10 秒窗口**：`TenSecondSampler` 用 `state.distanceMeters` 的**累计快照做差**（`RunSessionController.kt:398-409` 传入 `state.distanceMeters`，`TenSecondRow.kt:82+`）。所以 `speedPerTenSec[].distance` **必然**跟着变 —— 某个 10 s 窗口里若只有一个点且它被拒，该窗口 `distance=0`。这会让 `speed_json` 出现更多 0 段，与官方（5 s 采样、官方自身也很可能整窗无有效点）行为接近，但**我们无从验证官方在这个场景下的值**（unverified）。
- `stepsPerTenSec` 只来自计步传感器（`sensorRecorder.currentSteps`），**不受影响**。

---

## 6. 分阶段实施方案

原则：**先让数据真，再让规则像。** 任何一步都不允许"为了 65 分线去编 `bdG`"。

### 阶段 1（建议先做，风险最低）：把真数写进行，把 `bdG` 标成未知

1. `RunReportBuilder.kt:568` `count` 改为样本的 `satellites`（需先把 `satellites` 带进 `TrackSample`）。
2. `RunReportBuilder.kt:565` `bdG` **不能再按精度猜**。两个可接受写法：
   - if `Range 0..2` 未知 → 写 **`-1`**（高德 `GPS_ACCURACY_UNKNOWN`，`AMapLocation.java:90` 的公开常量，语义就是"未知"）；
   - 或者保留 0/1/2 三值里最诚实的那个约定，并在文件注释里写明"本客户端无 `getGpsAccuracyStatus()` 等价物，此值不参与本机判定"。
   **不允许**继续用 `accuracy<=30` 派生。
3. `bdS` 顺手修正分母（`:496` 改成"距上一个**有效**点"的时间，与 `:474-485` 的基线一致），否则这个字段本身不可信。
4. `radius` 的 NaN 不要再写 `0f`（`:590`）—— 写 `-1` 或省略，避免"精度 0 米"的假精确。**（这条会动到 `RunReportBuilderTest` 的键序断言 `:424` 之外的期望值，需评估）**
5. `locType`（`:582`）若要"像官方"，GPS 点写 `1`。属可选项，与打分无关。

> 阶段 1 **完全不动接受判定**，因此 `distanceMeters`、签名、`10 s` 窗口全部不变 —— 这是它风险最低的原因。代价是包体与现状不同（字段值变了），需要一次实测回归（不跑 gradle 的前提下由别处执行）。

### 阶段 2（真正的"换判定"）：三真维 + `gpsTier` 下界

实现位置：新增 `TrackPointScore`（纯函数，无 Android 依赖），由 `RunTrack.append` 调用；`isGps` 用 `provider=="gps"` 近似。

```
score = countTier(satellites) + 15 + radiusTier(accuracy) + (speed > 0 ? 10 : 0)
accept = score > 65 && provider == "gps" && !sameAsLastExactly
```

**保留**（不跟官方）：
- `>150 m` 单跳 → 仍出行、不加距离。理由：§5.3 的距离语义没换，150 m 是我们唯一挡"瞬移"的东西。
- mock → 仍不出行。理由：官方 `setMockEnable(true)` 是"转发+打标"，交给服务端；我们不出行是产品决策（`RunTrack.kt:202-205` 已写明），**而且动它会改 `totalAscent`**（§5.3）。

**必须一起改**：
- `RunReportBuilder.rowsOf` 的 `steps[]`（`:474-485`）要与新判定同步，否则行内 `totalDis` 与签名分叉（§5.2）。
- `RunSessionController.kt:369-371` 只对 `LOW_ACCURACY` 发 `LowAccuracy` 事件 —— 换成打分制后"被拒"不再有单一原因，要么把 `SampleRejection` 扩成"分数不够"，要么保留 `enum` 但语义改名，避免 UI 说"精度低"其实是"星少"。

**预期行为变化（必须提前告知）**：精度 NaN 的点从"放行"变"拒"；5–7 星静止点变拒；冷启动 0 星点变拒；`network` 点变拒。整体**比现状严**，距离会变小（§5.2 的签名影响）。

### 阶段 3（单独评审，不建议和 2 一起做）：距离语义

若真要和官方"同一批点进、同一批距离出"，还要：
- 把"建行 / 计距离"拆成两个独立判定（现在是 `TrackAppendResult.appended` 一个布尔）；
- 引入 `d2 = elapsedMs / (ceil(d*100)/100 * 60)`（`RunReportBuilder.rowPaceMinutesPerKm` 已经是同一个公式，`:346-352`，可直接复用），`d2 < 2.0 || d2 > 10000` ⇒ 该跳 `totalDis` 不加、行 `type=7`；
- `type=7` 目前被明确列为"本轮不实现"（`RunTrack.kt:56-57`），它**会改写 `distanceMeters` 定义**（`RunTrack.distanceMeters` ↔ 签名 `totalDis`），属于"改口径"，必须单独评估对历史记录、`isUploadable`、`speedPerTenSec` 的影响。

> 阶段 3 一旦做，`150 m` 常量就**应该删掉**：在 5 s 采样下 `2.0 min/km` 已经等价于单跳 41.67 m，比 150 m 严得多（§4 例 4）。两个都留会互相遮蔽。

---

## 7. 风险与建议

### 7.1 两轴评估

| 改动 | 更像官方 | 引入新不一致 | 结论 |
| --- | --- | --- | --- |
| 写真实 `count` | ✅ 是（官方就是卫星数） | 无（数据本来就有，只是没写） | **建议改** |
| `bdG` 从"精度派生"改成"未知" | ✅ 是（承认未知比编造更接近事实） | 服务端**可能**从来不看这个字段；若它看，值会从 1/2 变 -1 → 需实测 | **建议改**（但先确认服务端不依赖） |
| 修正 `bdS` 分母 | ✅ 是 | 与现行包体数值不同 | **建议改**（否则阶段 2 拿它判分就是拿 bug 判分） |
| `radius` NaN 不再写 0 | ✅ 是（与 native NaN→0分 一致） | 值与现状不同 | **建议改** |
| 换打分制（三真维+下界） | ⚠️ 形式像，**宽松度不像** | **新不一致**：官方接受 110 m（靠 GOOD），我们一定拒；官方拒 5–7 星静止，我们现在的实现比它宽松 → 换成"更严"后**距离普遍变小**，签名跟着变 | **只建议做阶段 2 并单独回归**，不建议与阶段 3 合并 |
| 照抄 `bdG`（猜 1 或猜 2） | ❌ 假像 | 引入一个**无法验证且会主导结果**的维度 | **强烈不建议**（违"不编数据"） |
| 照抄 `0.5 m`→精确相等 | ✅ 是 | 站定抖动开始累加假里程（≈18 m / 5 min） | **不建议** |
| 照抄"mock 放行" | ✅ 是 | 改 `totalAscent`、改行数、且与产品"不出行"决策冲突 | **不建议** |
| 照抄 `type=7` 距离语义 | ✅ 是 | 改 `distanceMeters` 口径 → 改签名 `totalDis`/`speed`/`isUploadable` | **不建议本轮做** |

### 7.2 无法等价的维度怎么办（明确回答）

1. **`bdG`：不编。** 采用"固定 15 分下界"（官方 `其他` 档，前文 §3 `0x10f00` 的 `w9=0xf` 分支）。这意味着我们**永远比官方少最多 15 分**，因此：
   - 我们**必然不会**接受"官方靠 GOOD 才过线"的点（典型：110 m 精度 + 15 星，官方 70 / 我们 55）；
   - 我们**可能**接受"官方靠 BAD 反而拒"的点吗？不会 —— BAD 是 20 分，比下界高，所以下界方向是**全局更严**，不会出现"我们收官方拒"的错位（除其它维度差异）。
   - 这个偏差方向是**可接受且可解释**的：宁可少收，不可假收。**不要**用"高德 GOOD 一般发生在精度<30m"之类的经验去反推 —— 那是猜，且已经被前文 §4.2 "GPS_GOOD + 0 星 = 70 过线"这类反例证明精度与 `bdG` 不是单调关系（unverified，但至少不存在可依赖的关系）。
2. **`locationType==1`：用 `provider=="gps"` 并标注"近似"。** 不要新建一个"AMap 兼容 locType"字段去猜 1/2/4/7 —— 那等于把 `locType` 也编了（顺带说：现在 `RunReportBuilder.kt:582` 写 `locType=0`，是"未知"，比写 1 更诚实，建议**保持 0** 直到有真值）。
3. **`count` 的"卫星数"口径**：用 `usedInFix` 计数（已实现）。**不要**换成 `getSatelliteCount()`。
4. **时间对齐**：`satellitesUsed` 是"最近一次 GNSS 回调"，允许一个回调周期的陈旧。要么接受（并在注释写明），要么给 `LocationFix.satellites` 加一个"是否为本次 fix 的"标志 —— **后者无法从平台 API 判断**，所以只能接受。
5. **`speed`**：`hasSpeed()==false` 时写 0（现在是 0f，`AndroidLocationSource.kt:282`），意味着 `speedTier=0`。这与官方"高德没给就是 0"同形，**不用改**，但要在注释里写清"0 可能代表未知"。

---

## 8. 未核实项（不猜）

- `GetGpsAccuracyStatus` 的真实判定条件在**高德 native/SDK 内部**，dex 里只有 setter，没有调用点（§1.2）。**没有任何证据**说明它与精度、星数、`trustedLevel`（`AMapLocation.TRUSTED_LEVEL_*`，`:100-103`）的映射关系。**故不建模。**
- 官方在"某一跳被拒"后，`this.OooOo` 是否推进：从 `OooOOO0.java:424-446` 的 `else` 分支看，`setSpeed`/`this.OooOo` 都在 `if (isValidPoint)` 内，**被拒时不推进**（derived；与前文 §7 表格"从上一个有效点量起"一致）。行号引用已复核。
- `d2 = ms/(m×60)` 的量纲解读（配速）是本轮新增的推导：`Oooo00O`（`OooOOO0.java:631-640`）分母是 `AppExtendKt.OooO0o0(d) * 60.0`（`AppExtendKt.java:190-192` 是 `ceil(d*100)/100` 保留两位），分子是毫秒；`5000 ms / (14 m × 60) = 5.95`，与 `runPaceMinutesPerKm` 的输出一致。**未跑真机验证 `d2<2.0` 的实际触发频率**（unverified）。
- `Location.getExtras().getInt("satellites")`：只在 AOSP 部分实现的惯例中存在，**API 36 `android.jar` 无对应方法**（已 `javap` 核对），设备上是否真的带这个键 **unverified**。
- 服务端是否对上传行做二次 `isValidPoint` 类校验：本轮未查（前文 §9 同样列为未验证）。如果会，那 §5.2 的"签名随距离变"就是**双向**风险（不仅签名，连服务端可能重算距离）。
- 我方 `GeoMath.distanceMeters` 用 R=6 371 008.8（`GeoMath.kt:11`），官方 `AMapUtils` 用 6 371 000（前文 §6.2），校园尺度差 <0.5 %，本轮未量化到具体包体。

---

## 9. 一句话结论

> **打分制可以"形式照抄"，不能"等权照抄"。** 三个真维（星数/精度/速度）值得采集并如实写进行里（阶段 1，立刻做）；判定换成"三真维 + `bdG` 固定下界 15 分"是可行的、方向明确的（阶段 2，单独回归）；`bdG` 绝不猜，`0.5 m`/`150 m`/mock 三条不跟官方（阶段 3 才考虑距离语义）。最大的架构问题是：**`isValidPoint` 只管"收不收点"，官方用另一套配速分支管"算不算距离"，我们现在把两者混在一个 `appended` 布尔里** —— 换公式之前先把这件事拆开，否则换完会出现"点收了、里程和签名却不一致"的新问题。
