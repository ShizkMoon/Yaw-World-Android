# `stepDistance` 口径对账（官方 dex 实证）

日期：2026-11-02。范围：**只分析，不改客户端代码**。本文件是本次任务的唯一产出。

证据来源：
- 反编译：`analysis/jadx-business/sources/`（jadx，`analysis/dump/business.dex`，md5 `2fcd5119165cf6891a8a0a25fe3938e6`）
- 字节码：`~/Android/Sdk/build-tools/37.0.0/dexdump -d -a analysis/dump/business.dex` → `/tmp/business.dexdump.txt`
- 交叉验证：同一 dex 用 `/tmp/jb` 独立重跑 jadx，行号与仓库副本逐行一致

---

## §0 结论（一句话）

`stepDistance` **不是 `步数 × 步幅`**，官方也**没有任何步幅系数**（dex 里不存在 0.7 这类常量）：
它是 `PluginableLocationManager` 里的**累计位移累加器**（单位 **米**，`double`，**不取整**），
每来一个有效 GPS 点按 4 个互斥分支写一次（`PluginableLocationManager.java:152-211`），另有 tick 侧的
**伪步补偿**按 `0.8 × 步数增量`（上限 `0.2 × selDistance`）往**挂账**里灌
（`plugin/OooOOOO.java:33-72`），挂账再在「配速异常/恢复」分支并入累加器；该值原样写进每一行
`MyLocation.stepDistance`（`PluginableLocationManager.java:529`），**不上传、不参与签名**。
我们现在的 `stepsSoFar * 0.7`（`RunReportBuilder.kt:533,633`）与官方**完全不同源**，`0.7` 在 dex 里**未找到**。

---

## §1 完整调用链（逐点 `file:line`）

### 1.1 写路径：GPS 回调 → 状态对象 → DB 行

```
AMap 定位回调
  └─ PluginableLocationManager.OooOo0o(...)                     :483  (GPS 回调入口)
       ├─ [无效点] OooOOO0.Oooooo(OooOoO()+1); type = -1        :524-525
       │            （**不调用** Oooo00O，累加器不动）
       ├─ [有效点] d  = 与「最后一个有效点」的距离                :505-506
       │           d2 = 该段配速（min/km，0 表示无效）           :507, 61-71
       │           Oooo00O(d, d2, latLng)  ← **唯一**改 stepDistance 的地方
       │                                                          :509
       ├─ 挂账清零、侧向累加清零                                   :510-511
       ├─ 基线点更新为当前点（下一次算 d 用它）                    :512
       └─ 每行统一收尾：
            myLocation.setType(iOooo00O)                          :527
            myLocation.setTotalDis(ctx.OooOo0o())                 :528   ← totalDis
            myLocation.setStepDistance(ctx.OooOOoo())             :529   ← stepDistance（原样，不取整）
            myLocation.setValidDis(ctx.OooOo0o())                 :530
            Utils.OooOo0o().saveBindingId(myLocation)             :531   ← 落 my_location 表
```

### 1.2 核心算式：`Oooo00O`

`analysis/jadx-business/sources/com/zjwh/android_wh_physicalfitness/core/sport/PluginableLocationManager.java:152-211`

```java
private final int Oooo00O(double d, double d2, SWLatLng sWLatLng) {          // :152
    OooOOO0 ctx = this.OooOO0o;
    double hop  = (d - ctx.OooOo0()) - ctx.OooOo00();                       // :156  d − totalDis − 挂账
    double absHop = hop < 0.0d ? Math.abs(hop) : 0.0d;                      // :157  只有「倒退」才取正值
    int type = 3;                                                           // :158
    if (ctx.OooOoo()) {                       // 分支A：模式位 A（OooO0Oo == true）
        ctx.OoooOoo(ctx.OooOOoo() + absHop);                                // :160  stepDistance += |hop|
        ...changeInArea(fence.OooO0OO(sWLatLng))                            // :161-168
        return type;                          // ← 字节码 0x0044 `goto/16 0116`，**不执行 :192-209**
    } else if (ctx.OooOooO()) {               // 分支B：恢复（OooO 标志）
        int i2 = ctx.OooOoOO() ? 9 : 8;                                     // :174  8/9
        ctx.OoooOo0(false); ctx.OoooOO0(false); ctx.Oooo000(false);         // :175-177  清 OooO / 暂停 / OooOO0o
        ctx.OoooOoo(ctx.OooOOoo() + ctx.OooOo00());                         // :178  stepDistance += 挂账
        ctx.OooooOO(ctx.OooOo0o() + 0.0d);                                  // :179  totalDis += 0
        return i2;                                                          // :180
    } else if (fence != null && !fence.OooO0OO(sWLatLng)) {   // 分支C：围栏判定为「外」
        ctx.OoooOoo(ctx.OooOOoo() + absHop);                                // :184  stepDistance += |hop|
        ...changeInArea(false)                                              // :185-189
        return 3;                                                           // :190
    }
    if (d2 < 2.0d) {                          // 分支D：配速 < 2 min/km（> 30 km/h）或 d2 == 0（无效）
        ctx.OoooOoo(ctx.OooOOoo() + ctx.OooOo00());                         // :193  stepDistance += 挂账
        type = 7; hop = 0.0d;                                               // :194-195
    } else {                                  // 分支E：正常
        ctx.OoooOoo(ctx.OooOOoo() + absHop);                                // :199  stepDistance += |hop|
        ...changeInArea(true)                                               // :200-206
        type = 点位判定返回值;                                                // :198,207
    }
    ctx.OooooOO(ctx.OooOo0o() + (hop > 0.0d ? hop : 0.0d));                  // :209  totalDis += max(hop,0)
    return type;                                                            // :211
}
```

> **控制流是互斥的，不是叠加的**：分支 A 直接 `return`（字节码 `313b80: goto/16 0116`），
> 分支 B、C 各自 `return`。只有 D/E 会走到 `:209` 的 `totalDis` 累加。
> 因此**模式位 A 只加 `stepDistance`、不加 `totalDis`**——这是两者会分叉的第一个原因。

变量 ↔ 状态对象字段（`core/sport/plugin/OooOOO0.java`）：

| 记号 | 方法 | 行 | 字段 | 语义 |
| --- | --- | --- | --- | --- |
| `ctx.OooOOoo()` | `OooOOoo()` | `:129-131` | `OooOOOO: double` | **stepDistance**（本报告主角） |
| `ctx.OooOo00()` | `OooOo00()` | `:141-143` | `OooOOOo: double` | **挂账**（被丢弃的那一跳的里程，等下一个有效跳补回） |
| `ctx.OooOo0o()` | `OooOo0o()` | `:149-151` | `OooO0O0: double` | **totalDis** |
| `ctx.OooOo0()` | `OooOo0()` | `:137-139` | `OooOOo0: double` | 侧向累加（伪步在模式位 A 下的暂存，**不进** stepDistance） |
| `ctx.OooOo()` | `OooOo()` | `:133-135` | `OooOOO: int` | 步数（伪步插件用） |
| `ctx.OooOoO()` | `OooOoO()` | `:153-155` | `OooOOoo: int` | 连续无效点数（伪步插件门限用） |
| `ctx.OooOoo()` | `OooOoo()` | `:165-167` | `OooO0Oo: boolean` | 模式位 A（**语义未证**，见 §7） |
| `ctx.OooOooO()` | `OooOooO()` | `:173-175` | `OooO: boolean` | 「恢复跑步」待处理 |
| `ctx.OooOOOO()` | `OooOOOO()` | `:113-115` | `OooOO0: boolean` | 暂停中 |
| 写 `OoooOoo(double)` | | `:261-263` | `OooOOOO` | 写 stepDistance |
| 写 `Ooooo00(double)` | | `:265-267` | `OooOOOo` | 写挂账 |
| 写 `OooooOO(double)` | | `:277-279` | `OooO0O0` | 写 totalDis |

**关键结论（用字节码钉死，不靠「看起来」）**：`stepDistance` 的**全部**写入点只有 6 处，全部在
`PluginableLocationManager` 内：

```
$ grep -n "plugin/OooOOO0;.OoooOoo:(D)V" /tmp/business.dexdump.txt   # setter OoooOoo
313b4a  :160   313c28  :178   313c62  :184   313ca0  :193   313cd8  :199   ← 都在 Oooo00O
314dce  :463                                                   ← OooOo0O()（恢复时从 DB 回填）
```

即：**除恢复回填外，唯一的计算入口就是 `Oooo00O`**。没有第二个公式，没有乘法系数。

### 1.3 恢复：把 DB 里的累计值原样接回来

`PluginableLocationManager.java:453-480`（`OooOo0O()`）

```java
this.OooOO0o.OoooOo0(true);                                                 // :454  置「恢复」标志（OooO）
MyLocation last  = OooOo.OooO().OooOO0O(null, true);                        // :456  最后一条有效行
this.OooOO0o.OooooOO(last.getTotalDis());                                   // :462  totalDis  ← DB
this.OooOO0o.OoooOoo(last.getStepDistance());                               // :463  stepDistance ← DB
MyLocation prev = OooOo.OooO().OooOO0O(-1, true);                           // :465  最后一条 -1 行
this.OooOO0o.Ooooo00(last.getTotalDis() - prev.getTotalDis());              // :470  挂账 ← 差值
```

即 stepDistance **跨暂停/重启连续**（不是重新从 0 起算），并把 `last.totalDis − prev.totalDis` 记为
挂账（下一个点若走分支 B/D，会把这笔账一次性加进 stepDistance，见 `:178`/`:193`）。

### 1.4 伪步补偿（tick 侧，**在线上生效**）

`core/sport/plugin/OooOOOO.java:33-72`

```java
public final void OooO0OO(long j, OooOOO0 ctx) {                            // :33
    double cap = ((double) OooOo.OooO().OooOOOo()) * 0.2d;                  // :34  cap = selDistance × 0.2
    boolean enoughSteps = ctx.OooOoO() > 2;                                 // :35  连续无效点 > 2
    if (ctx.OooOOoo() + ctx.OooOo00() >= cap || !enoughSteps || ctx.OooOOOO()) { // :36
        this.OooO00o = 0; return;                                           // :37-38
    }
    double add = this.OooO00o > 0
        ? ((double) (ctx.OooOo() - this.OooO00o)) * 0.8d : 0.0d;            // :41  0.8 × 步数增量
    if (ctx.OooOoo()) {                                                     // :42  模式位 A
        ctx.Ooooo0o(ctx.OooOo0() + add);                                    // :43  只进「侧向累加」，不进 stepDistance
    } else {                                                                // :44
        if (ctx.OooOOoo() + ctx.OooOo00() + add > cap)                      // :45-46  夹到 cap
            add = (cap - ctx.OooOOoo()) - ctx.OooOo00();
        ctx.Ooooo00(ctx.OooOo00() + add);                                   // :48  挂账 += add
        ctx.OooooOO(ctx.OooOo0o() + add);                                   // :49  totalDis += add
        ... 15 秒限速的 speedChanged/distanceChanged/changeSignal(1)        // :50-68
    }
    this.OooO00o = ctx.OooOo();                                             // :71
}
```

- 门禁 `OooO0O0(long, ctx)`：`:25-31`，要求 `ctx.OooOooo() && !ctx.OooOOOO()`（跑步中且未暂停）。
- 触发：`PluginableLocationManager.OooOoO()`（每秒 tick）`:567-596`，在 `:575`（模式位 A/暂停/锁屏分支）
  与 `:587`（常规分支）对**所有插件**调 `OooO0O0(tick, ctx)`。
- 插件清单：`core/sport/plugin/OooOOO.java:19-21`，`serviceType == 7` 用
  `[OooOo00(), OooOOOO(), OooO0OO(), OooOO0O(1800L)]`，**含 `OooOOOO`**；
  绑定点 `core/sport/LocationManagerRegistry.java:30`。
- 补偿用的步数来源：`core/sport/plugin/OooOo00.java:116-121`
  `ctx.OooooOo(i + this.OooO0OO)`，`this.OooO0OO` 是 10 秒行 `StepsPerTenSec.stepsNum` 的历史合计
  （`:100-110`），`i` 是传感器回调的增量。

> **伪步补偿的真实效果**：它把 `0.8 × Δ步数` 记进**挂账**与**totalDis**；挂账只有在分支 B（恢复）
> 或分支 D（配速异常）才并入 `stepDistance`。所以在模式位 A 下挂账会一直挂着（并持续计入 `hop` 的减法），
> 在模式位 A 之外则会尽快并入 stepDistance。

### 1.5 收尾行 / 汇总行怎么带这个值

| 位置 | 行为 |
| --- | --- |
| `mvi/sport/BaseRunPImpl.java:2372-2375`（`updateLastValidPoint`） | 把最后一条有效行 `type` 改成 6（收尾），值不变 |
| `mvi/sport/BaseRunPImpl.java:2379-2409` | 若 `last.totalDis != mTotalDis`，**另存一条**合成行：`type=-1`、`count=-999`，`stepDistance` 从最后有效行**拷贝**（`:2397`） |
| `mvi/sport/helper/OooO0O0.java:68-100` | 同一套逻辑的另一份实现（`setStepDistance` 在 `:89`） |
| 起跑行 `mvi/sport/model/RunStartViewModel.java:230-236` | `type=5`，字段全默认 → `stepDistance = 0.0` |

### 1.6 行号地图（`Oooo00O` 字节码 ↔ jadx 行）

方法入口 `313ae8`（dexdump 中 `com.zjwh…utils.sport.PluginableLocationManager.Oooo00O:(DDLcom/zjwh/sw/map/entity/SWLatLng;)I`）。

| 字节码 | 指令 | jadx 行 |
| --- | --- | --- |
| `0x0005` | `OooOo0()`（totalDis 读） | `:156` |
| `0x000b` | `OooOo00()`（挂账读） | `:156` |
| `0x0016` | `Math.abs` | `:157` |
| `0x001c` | `OooOoo()`（模式位 A） | `:159` |
| `0x0029` | `OoooOoo(D)` 写 stepDistance | `:160` |
| `0x0041` | `changeInArea` | `:166` |
| `0x0044` | `goto/16 0116` → return | `:159` 分支的隐式 return |
| `0x0046` | `OooOooO()`（恢复标志） | `:170` |
| `0x0086`–`0x008c` | 三个 clear | `:175-177` |
| `0x0098` | 写 stepDistance | `:178` |
| `0x00a0` | 写 totalDis（+0.0） | `:179` |
| `0x00a3` | `return` | `:180` |
| `0x00aa` | `fence.OooO0OO` | `:183` |
| `0x00b5` | 写 stepDistance | `:184` |
| `0x00c6` | `return 3` | `:190` |
| `0x00c7` / `0x00c9` | `cmpg-double v9, v18, 2.0` / `if-gez` | `:192` |
| `0x00d4` | 写 stepDistance | `:193` |
| `0x00d7` | `const/4 v1, #int 7` | `:194` |
| `0x00f0` | 写 stepDistance | `:199` |
| `0x0105` | `changeInArea(true)` | `:204` |
| `0x0113` | 写 totalDis | `:209` |
| `0x0116` | `return` | `:211` |

---

## §2 数据来源：是「步数 × 系数」还是「分段位移累加」？

**答：分段位移累加（含挂账）+ 伪步补偿，不是步数 × 系数。**

| 判据 | 证据 |
| --- | --- |
| `stepDistance` 的输入是**距离**（`d`，米），不是步数 | `:156` `hop = d − totalDis − 挂账`；`d` 来自 `:506` 的 `OooO0OO(sWLatLng, 最后有效点)` |
| 主增量是「倒退量」`|hop|`，不是正向里程 | `:157` 只在 `hop < 0` 时取 `|hop|`；`:160/:184/:199` 加的是 `absHop` |
| 正向里程记进 `totalDis` | `:209` `totalDis += max(hop, 0)`；分支 A/B/C 提前 return，**不加** |
| 唯一带系数的路径是伪步补偿 `0.8`，作用在**步数增量**上，且受 `0.2 × selDistance` 夹逼 | `plugin/OooOOOO.java:34,41,45-46` |
| **不存在**任何「步幅」常量 | `grep -rn "0\.7d" /tmp/jb/sources` 只命中 `FaceViewModel.java:491`（人脸模糊阈值）、`core/sport/OooO00o.java:167-168`（配速 70% 判定）。`#float 0.7` 只命中 `RingStatisticsView`（UI）。**「未找到」** |

### 2.1 精确算式（可直接照抄）

```
state:  S   = stepDistance (m, double, 初值 0)
        T   = totalDis     (m, double, 初值 0)
        A   = 挂账          (m, double, 初值 0)
        last = 最后一个「有效点」(每次有效点收尾时更新；无效点不更新)

每个有效点 p：
    d      = dist(p, last)                      # :506
    hop    = d − T − A                          # :156
    absHop = |hop| if hop < 0 else 0            # :157
    pace   = 该段配速 min/km（0 = 无效）          # :507, OooOoo()
    if 模式位A:              S += absHop;                       return 3     # :159-168
    elif 恢复标志:           S += A; T += 0; 清标志/暂停;        return 8/9   # :170-180
    elif 围栏判定为外:       S += absHop;                       return 3     # :182-190
    elif pace < 2.0:        S += A; type = 7; hop = 0                        # :192-195
    else:                   S += absHop; type = 点位判定值                     # :196-207
    T += max(hop, 0)                                                        # :209
    A = 0; 侧向累加 = 0; last = p                                            # :510-512
```

**系数 / 取整 / 单位 / 类型**：

| 项 | 官方 |
| --- | --- |
| 主系数 | **无**（位移直加） |
| 伪步系数 | `0.8`（步数增量 → 米，`plugin/OooOOOO.java:41`），上限 `0.2 × selDistance`（`:34`） |
| 配速门限 | `2.0 min/km`（≈ 30 km/h）或 `0`（无效）（`PluginableLocationManager.java:192`，`d2` 是**配速**不是 m/s，见 `:61-71`） |
| 取整 | **不取整**，`double` 原样写库（`:529`） |
| 单位 | **米** |
| 类型 | `double`（`MyLocation.java:102-103`） |
| 初始值 | `0.0`（起跑行，`RunStartViewModel.java:230-236`） |
| 与 totalDis 的关系 | **不保证 `S ≤ T`**：分支 A 只加 S 不加 T；伪步只加 T（与挂账）不加 S。两者独立分叉 |

---

## §3 与 `totalSteps` / `totalDis` / 每行 `stepsNum` 的关系

| 量 | 来源 | 与 `stepDistance` 的关系 |
| --- | --- | --- |
| `totalDis` | `:528`，由 `:209` 累加 `max(hop,0)`，再叠加伪步 `:49` | **同源但不同口径**：stepDistance 吃「倒退量 + 挂账」，totalDis 吃「正向量 + 伪步」，且分支 A/B/C 下二者更新互斥 |
| `validDis` | `:530`，直接等于 `totalDis` | 与 stepDistance 无关 |
| `totalSteps` | `UploadFormatEntity.totalSteps`（`BaseRunPImpl.java:1433-1443,1482`），= 10 秒行里 `state == 0` 的 `stepsNum` 之和 | **无直接关系**：stepDistance 不读步数；只有伪步补偿间接用步数增量 |
| 每行 `stepsNum`（10 秒行 `StepsPerTenSec`） | `plugin/OooOo00.java:100-110,116-121` + `oo00oO/OooOO0O.java:228-272`（`OooOO0o` 写行） | 伪步补偿的输入之一（`:41` 的 `ctx.OooOo()` 差），不直接写 stepDistance |

上传侧（`mvi/sport/BaseRunPImpl.java:1404-1500`）：

- 点位整表被 Gson 序列化成 `allLocJson`（`:1408,1457-1466`）→ **`stepDistance` 只在这里出现**。
- `UploadFormatEntity` **没有** `stepDistance` 字段（`entity/UploadFormatEntity.java:51-52` 只有
  `totalDis`/`totalSteps`）；我们的 `signFields` 也不含它（`RunReportBuilder.kt:695-732`）。
- `AnalysisStateBean.step2Distance` 是唯一的「聚合」消费点：`core/sport/OooO00o.java:109`
  `stepDistance = last.getStepDistance() - first.getStepDistance()`，`:124` 写进 bean；
  但 **bean 的 getter 在 dex 里 0 引用**（`grep "AnalysisStateBean;.OooOOO:()D"` 只命中 setter 调用点
  `3127dc`），即**只写不读**，不影响上传。

---

## §4 与我们实现的逐项差异

我们的实现：`client/app/src/main/java/com/campusrun/client/data/run/upload/RunReportBuilder.kt`

| # | 维度 | 官方 | 我们（现状） | 差异 |
| --- | --- | --- | --- | --- |
| 1 | 公式 | 累计位移累加（`:156-209`） | `stepsSoFar * 0.7`（`:533` 算、`:633` 写） | **根本不同源** |
| 2 | 系数 | 无步幅系数；仅伪步 `0.8`（`:41`） | `STRIDE_METERS = 0.7`（`:178-179`） | 0.7 在 dex 中**未找到**，属自造 |
| 3 | 单位 | 米 | 米（数值上对，语义错） | 单位一致、语义不一致 |
| 4 | 类型 / 取整 | `double` 原样 | `round2(...)`（`:633`，HALF_UP 2 位） | 官方**不取整**；我们多一道四舍五入 |
| 5 | 中间行推进 | 逐点增量累加，与实际轨迹同步 | 按 `distanceShare`（`:511-518`）比例插值 `totalSteps` | 中间行既不等于官方累计值，也不是线性匀速 |
| 6 | 倒退 / 配速异常跳变 | 有专门分支（`:157,192-195`） | 完全忽略 | 官方在这些点**只加挂账/倒退量**，我们按比例照涨 |
| 7 | 挂账 | 独立状态 `A`，`:470` 初始化、`:510` 清零 | 无 | 缺失 |
| 8 | 伪步补偿 | `0.8 × Δ步数`，cap `0.2 × selDistance`（`:34-49`） | 无 | 缺失 |
| 9 | 模式位 A / 围栏判定 | 两个分支，增量不同且都提前 return（`:159-168` vs `:182-190`） | 无围栏概念 | 缺失 |
| 10 | 恢复 / 暂停 | `OooOo0O` 从 DB 回填（`:453-471`），`:178` 补挂账 | 无（每行独立算） | 缺失 |
| 11 | 收尾合成行 | `BaseRunPImpl.java:2379-2409` 另存 `type=-1,count=-999` 行 | 无 | 缺失（该行本身也带 stepDistance） |
| 12 | 起点行 | `0.0` | `0.0`（`index == 0` 分支，`:533`） | **一致** |
| 13 | 上传字段 | 不进 `UploadFormatEntity`，不进签名 | 同样不进（`:695-732`） | **一致** |

> 结论：**我们不是等价实现**。第 1–11 项全部不同；只有「起点行为 0」「不进签名」两条一致。
> 但因为 `stepDistance` 不参与签名、不进 `UploadFormatEntity`，**它对上传验收的影响仅限
> `allLocJson` 的内容**（服务端若回放点位、按 `stepDistance` 做异常检测则会被看出来）。

---

## §5 修正方案（伪代码级，可直接照改）

目标：让 `stepDistance` 与官方**同源**（累计位移累加），而不是换个系数。

### 5.1 需要的输入

现有 `RunReportInput` 已有：`samples`（含 `point`、`timestampMillis`、`rowType`、`accuracyMeters`）、
`distanceMeters`、`selDistance`、`totalSteps`。**缺**：每行步数增量（伪步补偿用）与模式位 A / 围栏判定。

### 5.2 数据结构（与官方状态对象一一对应）

```kotlin
private class StepDistanceState {
    var stepDistance = 0.0        // S  ← ctx.OooOOOO
    var totalDis = 0.0            // T  ← ctx.OooO0O0
    var pending = 0.0             // A  ← ctx.OooOOOo（挂账）
    var lastAccepted: GeoPoint? = null  // ← ctx.OooO0o
    var prevStepCount = 0         // ← this.OooO00o（伪步插件的上一拍步数）
    var modeA = false             // ← ctx.OooO0Oo
    var paused = false            // ← ctx.OooOO0
    var consecutiveInvalid = 0    // ← ctx.OooOOoo（连续无效点数，伪步门限）
    var sideAccum = 0.0           // ← ctx.OooOOo0（模式位 A 下的侧向累加，不进 stepDistance）
}
```

### 5.3 逐点主算式（替换 `RunReportBuilder.kt:484-497` 与 `:533`）

```kotlin
// 控制流严格照 Oooo00O：四个分支互斥、前三个提前 return；只有 D/E 落到 totalDis 累加。
// 无效点（rowType == TYPE_REJECTED）走官方 :522-525：不调用 Oooo00O，累加器不动，行里写当前 S。
fun advance(s: StepDistanceState, p: TrackSample, paceMinPerKm: Double, modeA: Boolean, inFence: Boolean) {
    val last = s.lastAccepted ?: run { s.lastAccepted = p.point; return }   // 首点：无基线，d = 0
    val d      = GeoMath.distanceMeters(last, p.point)                      // :506
    var hop    = d - s.totalDis - s.pending                                // :156
    val absHop = if (hop < 0.0) -hop else 0.0                              // :157

    if (modeA) {                                                           // :159-168
        s.stepDistance += absHop                                           // :160
        finish(s, p)                                                       // :510-512（挂账/侧向清零 + 基线）
        return                                                             // 0x0044 goto → return
    }
    if (s.resumePending) {                                                 // :170-180
        s.stepDistance += s.pending                                        // :178
        s.totalDis     += 0.0                                              // :179
        s.resumePending = false; s.paused = false                          // :175-177
        finish(s, p); return
    }
    if (!inFence) {                                                        // :182-190
        s.stepDistance += absHop                                           // :184
        finish(s, p); return
    }
    if (paceMinPerKm < 2.0) {                                              // :192-195（含 pace == 0 无效）
        s.stepDistance += s.pending                                        // :193
        hop = 0.0                                                          // :195
    } else {                                                               // :196-208
        s.stepDistance += absHop                                           // :199
    }
    s.totalDis += if (hop > 0.0) hop else 0.0                              // :209
    finish(s, p)
}

private fun finish(s: StepDistanceState, p: TrackSample) {
    s.pending = 0.0          // :510
    s.sideAccum = 0.0        // :511
    s.lastAccepted = p.point // :512
}
```

> 说明 1（基线）：`:510-512` 位于 `if (zIsValidPoint)` 块内、**在 `Oooo00O` 之外**，
> 所以无论走哪个分支都会执行；`finish(...)` 就是这三行。
>
> 说明 2（`modeA` 从哪来）：`ctx.OooO0Oo` 的唯一写入点是
> `PluginableLocationManager.OooOO0O(boolean z, boolean z2, long j)` 的 `:270` `OooOOOo(z)`
> （该 setter 在 dex 里只有 1 个调用点 `313e0c`），即由**外部回调参数**驱动，不是 `Oooo00O` 自己算的。
> 本客户端若拿不到该参数，就恒传 `false`（等价「不走分支 A」）：分支 C/E 与分支 A 的 `stepDistance`
> 增量**都是 `absHop`**，差别只在 `totalDis` 是否累加与返回的 `type`——**不要**用比例插值代替。

### 5.4 伪步补偿（可选但建议补，官方在线上）

```kotlin
// 每 1 秒 tick 调用一次；stepsNow = 传感器累计步数
fun compensate(s: StepDistanceState, stepsNow: Int, selDistance: Int, paused: Boolean) {
    val cap = selDistance * 0.2                                            // :34
    if (s.stepDistance + s.pending >= cap || s.consecutiveInvalid <= 2 || paused) { // :36
        s.prevStepCount = 0; return                                        // :37-38
    }
    var add = if (s.prevStepCount > 0) (stepsNow - s.prevStepCount) * 0.8 else 0.0 // :41
    if (s.modeA) {
        s.sideAccum += add                                                 // :43（不进 stepDistance）
    } else {
        if (s.stepDistance + s.pending + add > cap)                        // :45-46
            add = (cap - s.stepDistance) - s.pending
        s.pending  += add                                                  // :48
        s.totalDis += add                                                  // :49
    }
    s.prevStepCount = stepsNow                                             // :71
}
```

### 5.5 行写入（替换 `:633`）

```kotlin
addProperty("stepDistance", s.stepDistance)   // double 原样，不 round2
```

**验收口径**：改完后 `RunReportBuilder` 里不应再出现 `STRIDE_METERS`；起点行 0；
同一轨迹下 `stepDistance` 应随「倒退/配速异常」**阶梯式**增长，而不是随 `totalSteps` 线性增长；
并且**不能**假设 `stepDistance ≤ totalDis`（分支 A 只加前者）。

---

## §6 复现命令

```sh
# 1) 反编译（仓库已有产物，可跳过）
jadx -j 8 --no-res -d /tmp/jb analysis/dump/business.dex

# 2) 反汇编
~/Android/Sdk/build-tools/37.0.0/dexdump -d -a analysis/dump/business.dex > /tmp/business.dexdump.txt

# 3) stepDistance 的全部写点（应为 6 处：5 处 Oooo00O + 1 处 OooOo0O）
grep -n "plugin/OooOOO0;.OoooOoo:(D)V" /tmp/business.dexdump.txt

# 4) MyLocation 访问器普查
grep -n "MyLocation;.setStepDistance:(D)V" /tmp/business.dexdump.txt   # 5 处 invoke
grep -n "MyLocation;.getStepDistance:()D" /tmp/business.dexdump.txt   # 7 处 invoke

# 5) 证明没有步幅常量
grep -rn "0\.7d" /tmp/jb/sources   # 只有 FaceViewModel:491 / OooO00o:167-168，均非步幅

# 6) 证明不进上传实体/签名
grep -n "stepDistance" analysis/jadx-entity/sources/com/zjwh/android_wh_physicalfitness/entity/UploadFormatEntity.java
grep -n "stepDistance" client/app/src/main/java/com/campusrun/client/data/run/upload/RunReportBuilder.kt
```

---

## §7 已知不确定项（不编数据）

| 项 | 状态 |
| --- | --- |
| 模式位 A（`OooO0Oo`）的**业务语义** | **未证明**。dex 里只有取值与效果：唯一写入点 `PluginableLocationManager.java:270`（`OooOO0O(z, z2, j)` 的 `z`），唯一调用方在该方法之外无法从命名判定。本报告只描述它对算式的影响，不推断它叫「围栏内」还是「校外模式」 |
| 围栏判定 `OooO0OO(sWLatLng)` 的**距离阈值** | **未在本报告内定位**。接口在 `o00o0OOO/o0ooOOo.java:12`，实现与常量需另开任务；不影响 `stepDistance` 的增量公式（分支 A 与 C 都加 `absHop`） |
| 伪步补偿的**触发频率** | 依赖 `PluginableLocationManager.OooOoO()` 的 tick 源（`BaseLocationManager` 的定时器，1 秒级）；本报告未展开 |
| `AnalysisStateBean.step2Distance` 的**服务端用途** | dex 内 0 读者；服务端是否用 `allLocJson` 里的 `stepDistance` 做校验**未知**，只能静态证明「客户端不单独上传该字段」 |
| `business.dex` 的**原始性** | md5 `2fcd…` 的 dex 含**我们自己的插桩**（`oo00oO/OooOO0O.java` 的 `step_calc_snapshot`/`sensor_callback`、`p003o00OoOo0/*` 的 `step_listener_register`、`LocationManagerRegistry.java:74-78` 的 `[LocDiag]`、`plugin/FivePointPlugin.java` 与 legacy `OooOOOO`/`OooOo00` 的 `[LocDiag]`）。**已逐类确认 stepDistance 链路未被插桩**：`PluginableLocationManager`、`plugin/OooOOOO`、`plugin/OooOOO0`、`plugin/OooOo00`、`plugin/OooO0OO`、`plugin/OooOOO` 六个类里 `LocDiag`/`AppDiagLogStore`/`put("scene"` 命中数**全为 0**；`OooOo.OooOOOo()`（selDistance 取值，`:172-178`）也未插桩。**结论：本报告引用的 stepDistance 链路是原始代码** |
| `core/sport/OooOOO0.java:773-786` | 旧版 `OoooOOO()` 里有一份**同样的** `0.2/0.8` 伪步逻辑，但它是 `utils.sport.OooOOO0`（legacy manager）的方法；`LocationManagerRegistry` 的 serviceType 7 走 `plugin/OooOOOO`，**legacy 这份不参与线上**（`OooOOO` 从未被 `new` 构造，只用到其匿名内部类） |

---

## §8 一页速查

```
stepDistance(m, double) = Σ [ 倒退量 |hop|（分支A/C/E） + 挂账（分支B/D） ]
hop = dist(p, lastAccepted) − totalDis − 挂账
totalDis(m, double)     = Σ max(hop, 0)（仅分支D/E）+ 伪步 0.8×Δ步数
挂账  = 被丢弃的那一跳，等下一个有效点补回；恢复时 = last.totalDis − prev.totalDis
伪步  = 0.8 × Δ步数，cap = 0.2 × selDistance，且要求「连续无效点 > 2」且未暂停
无步幅系数；不取整；单位米；不进 UploadFormatEntity、不进签名
```
