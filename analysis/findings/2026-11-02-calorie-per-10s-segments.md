# P9：`calorie` 改为逐 10 秒段累加（对齐官方 Presenter 链）

日期：2026-11-02 · 任务：`task_8458d8242943` · 文件：`client/app/src/main/java/com/campusrun/client/data/run/upload/RunReportBuilder.kt`

## 1. 官方口径（逐条可 sed 复核）

`analysis/jadx-business/sources/com/zjwh/android_wh_physicalfitness/mvi/sport/BaseRunPImpl.java:2278`（`timeChanged(long)`）：

```java
2281        this.mTotalTime = time;
2286            long j = 10;
2287            if (time < this.lastConsumptionTime + j) { … return; }
2292            double dOooO0OO = this.totalConsumptionKcal + o0000O0O.OooO0OO(this.mTotalTime, this.mTotalDis, 10);
2293            this.totalConsumptionKcal = dOooO0OO;
2295            this.lastConsumptionTime = j + j2;
2296            saveConsumptionSegment(j2, (int) dOooO0OO);
```

- 步长恒 10 秒；`OooO0OO(j, d, i)` 的 `i` 是段长，`OooO00o` 里乘 `i / 3600.0` 小时
  （`core/o0000O0O.java:25-28`）。`OooO0OO` 返回的是**这一段的总 kcal**（内部已乘体重），
  不是裸 MET。
- `j` 是当时的累计秒，`d` 是最新一次 `distanceChanged` 的累计距离 —— 都是「现在」，不是整场平均。
- MET 表 `OooO0Oo` 末尾是 `Math.rint(x * 10) / 10.0`（`core/o0000O0O.java:47`），
  **四舍六入五成双**；旧实现漏了它。
- 累加器 `totalConsumptionKcal` 是 double，`(int)` 只在 `saveConsumptionSegment` 落库时出现。

## 2. 打包取值（SQL 原文）

`analysis/jadx-entity/sources/com/zjwh/android_wh_physicalfitness/entity/room/RunConsumptionDao_Impl.java:105`：

```sql
SELECT COALESCE(MAX(total_kcal), 0) FROM RunConsumption WHERE session_timestamp = ?
```

（`RoomSQLiteQuery.Companion.acquire(...)` 的实参原文；调用方 `OooO0O0(long, OooO0OO)` 在 `:104`。）

⇒ 取落库序列的**最大值** = 最后一个 10 秒点的 `(int)` 截断值，不是最后一段增量；
没有行 ⇒ 0。

恢复跑步用的上一条查询在同文件 `:85`：

```sql
SELECT * FROM RunConsumption WHERE session_timestamp = ? ORDER BY segment_start_sec DESC LIMIT 1
```

配合 `RunConsumptionRecorder$getLastConsumptionState$2` 返回
`(entity.getSegmentStartSec() + 10, entity.getTotalKcal())`，已算过的段不会重算。

## 3. 实现

- 新增 `RunReportBuilder.caloriesByTenSecondSegments(speedPerTenSec, durationSeconds, profileWeightKg, male)`：
  double 累加、每行 `+10 s`、`metForSegment(lastConsumptionTime, cumulativeDis, 10) * weight * 10/3600`，
  末尾一次 `toInt()`。
- 复用现有 `weightOf`（67/54 回退），没有第二份体重回退。
- `metForSegment` / `metForPace` 对应 `OooO0OO` / `OooO0Oo`，含 `Math.rint(x*10)/10`
  （Kotlin 没有 `kotlin.math.rint`，用 `java.lang.Math.rint`，同一个函数）。
- **`TAIL_SEGMENT_INCLUDED = false`**（`RunReportBuilder.kt` 的常量区，`internal`，单测直接断言它的取值）。理由：上面那条 SQL 只能看到
  落库的 10 秒点，尾段从没进过库；反向口径（结束时补算一次）在 jadx 树里没有证据，
  只能靠一次官方端样本对照定论。常量改 `true` 即切换，KDoc 里写了两种口径的依据。
- `build()` 里 `calorie` **只算一次**，`signFields` 与 `bodyOf` 都拿这一个 int（签名与正文不可能分叉）。
- `calorieOf` 改走新函数；旧的整场平均 `calorie(...)` 保留为公共 API（已补 `rint`），
  但实时链不再调用它。

## 4. 为什么不是等价重构（报告要求的论证）

`met(pace)` 是三段分段线性：`1 + 33.6/p`（p≥12）、`102/p - 3.7`（10≤p<12）、`33/p + 4.1`（p<10），
二阶导在整条定义域上恒为正 ⇒ 逐段取函数值再平均 ≥ 对平均配速取一次（Jensen）。
两个线性段在 10 min/km 换斜率，于是「先快后慢」与「先慢后快」往**相反**方向偏。

同一组 10 行（5 × 40 m + 5 × 12 m = 260 m / 100 s，67 kg）：

| 口径 | kcal |
| --- | --- |
| 新：先快后慢 | **20** |
| 新：先慢后快 | **10** |
| 旧：整场平均（6.4103 min/km，met 9.248）× 67 × 100/3600 | **17** |

三个整数由 `RunReportBuilderCalorieTest.theSegmentSumIsNotTheWholeRunAverage` 钉住。

## 5. 测试

`cd client && ./gradlew :app:testDebugUnitTest --console=plain` → BUILD SUCCESSFUL。

用 `xml.etree.ElementTree` 解析 `app/build/test-results/testDebugUnitTest/*.xml`（84 个文件）：

```
tests 761 failures 0 errors 0 skipped 0
```

新增 `RunReportBuilderCalorieTest`（8 条，全绿），覆盖：
空行 + 8 s ⇒ 0；10 × 25 m 逐段相加 = 16（不是末段 1）；`rint` 五成双（100 行 167 vs 误用
half-up 的 169）；`d < 10` 强制 12 min/km（500 kg 下 5 vs 走错分支的 2）；`build()` 的正文与
签名字段相等；新旧值 20/10/17 不等；尾段不计；67/54/显式体重回退。

因行为改变而必须同步改的既有断言（都只是把旧口径的期望换成新口径，不是放宽）：
- `RunReportBuilderTest`：paused 用例 `calorie 238 → 0`（该 fixture 没有 10 秒行）；
  `theBodyAndTheSignedMapCarryTheSameCalorieFigure` 改为断言 0 + 有行时 >0 且两侧相等；
  整场平均重载的用例改名并改用 rint 后的 427/344/446/107/206；`signMaterial` 串里 `calorie=426 → 0`。
- `RunReportRowFieldsInvarianceTest`：金标 `calorie 51 → 3`，两个哈希按新签名字段重抓
  （`640366433b202fa405457776174c7200` / `3f23a3ae4c5b1ea0e86e9a68d5cc6533`，python hashlib 独立算过）。
- `RunUploadRepositoryTest`：该 fixture 无 10 秒行，`calorie=85 → 0`。

## 6. 并发

`RunReportBuilder.kt` 的 `git diff` 相对 HEAD 是 +778/−84，其中包含 P8 等尚未提交的其它改动；
本次只用 `Read` + `Edit` 改了本任务的区块，未整文件 `Write`，未遇锁冲突。
