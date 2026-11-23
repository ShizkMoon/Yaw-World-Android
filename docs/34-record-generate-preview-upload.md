# 记录页 · 生成 / 预览 / 上传三步

日期：2026-11-24。适用范围：`client/` 记录页（`ui/record/`）。

记录页原来的一个按钮「生成并上传」拆成两个：左「生成」、右「上传」。生成只把轨迹画在页面上方的
地图里，不写任何东西；看满意了再点上传，才落 `TrackStore` 并进上传队列。本文说明为什么拆、状态
怎么流转、以及拆开之后哪些边界变了。

**范围**：只做按钮拆分与预览。**没有**接 `campus-nav` 的寻路（路线规划），也没有预留开关——这
次只是让「画出来的那条线」可以被看见，寻路是下一步的事。

---

## 1. 为什么要拆

轨迹是记录页唯一需要先看一眼再决定的东西。原来的单按钮把「造一条轨迹」和「把它变成一条已上传的
成绩」绑在同一个点击里，于是：

- 想看看这次参数会长成什么样，代价就是一条真实记录 + 一次真实上传（即使能删，也已经在服务端了）；
- 生成器有随机成分，一次不满意只能整条重来；
- **校路网寻路接进来之后没有任何验收手段**。寻路对不对，唯一有效的判据是「线有没有走在路上」，
  而这只能看图。单按钮的页面里，图在点下去之前根本不存在。

所以拆成两步，并且让「生成」可重复。

## 2. 状态机

`RecordGenPhase` 从四个状态变成六个：

| 状态 | 含义 | 谁写它 |
| --- | --- | --- |
| `IDLE` | 表单可编辑，没有对应当前输入的预览 | 初始；输入变更把 `PREVIEWED` 打回这里 |
| `GENERATING` | 正在造轨迹（core 或 Kotlin 兜底） | 「生成」 |
| `PREVIEWED` | 轨迹已画在图上，等待「上传」；**磁盘上什么都没有** | 生成成功 |
| `SAVING` | 正在把预览的那条写进 `TrackStore` | 「上传」 |
| `SAVED` | 已落盘；`uploadTask` 说明队列做了什么 | 落盘成功 |
| `FAILED` | 上一次生成或保存失败，`message` 说原因 | 任一步失败 |

两个派生量：

- `canGenerate` = 跑区已加载 && 有点位 && 不处于 `GENERATING` / `SAVING`；
- `canUpload` = `phase == PREVIEWED && preview != null`。

`upload()` 自带 `canUpload` 守卫，所以「没有预览时点上传」是空操作，而不是一条凭空的记录。

## 3. 预览是什么

```kotlin
data class RecordPreview(
    val track: List<GeoPoint>,     // 只留点位：地图要画的、存档要存的都是这条折线
    val distanceMeters: Int,       // 轨迹自身的长度，不是滑杆上的数字
    val durationSeconds: Long,
    val source: String,            // "core" / "kotlin"
)
```

三个刻意的选择：

1. **画在 `run-track` 图层上**，和跑步页画真实轨迹用的是同一个 source + 同一个颜色。预览不是
   「另一种线」，它就是「一条如果上传了就会存在的轨迹」。给它单独配色会让它读成第二种东西。
2. **距离取轨迹自己的长度**。生成器按设计把记录长度画在请求值 ±50 m 内（真实跑步不会正好停在
   整公里上），上传包体又把这个值铺到每一行；如果预览显示滑杆上的 8.0 km、而记录里是 7.96 km，
   那这一行就在骗人。所以预览、`SavedRun.distanceMeters`、`totalDis` 三处读同一个数。
3. **写出来源**。`核心生成` = `libcampusrun_core.so` 的 `genRunTrack`；`Kotlin 兜底` =
   `.so` 没有这个符号、拒绝了计划、或返回的跨度对不上计划时钟，于是退到 `TrackFabricator`。
   在一张「用来验收算法」的页面上，「这条线是谁画的」是必须可见的信息，不是日志细节。

## 4. 每次生成都是新路线

两个生成器都用**计划自身的数字**做种子（core 侧 `seed = ((startMillis*31 + duration)*31 + round(distance))`；
Kotlin 侧 `Random(request.startMillis)`）。也就是说，同样的表单、同样的时钟 → 同样的轨迹。
「再点一次生成」本来会得到一模一样的结果。

解法是让每次点击把**计划的时间窗整体后移 1 秒**（`REROLL_STEP_MILLIS`）：

```
stopMillis = now - offsetMinutes*60_000 - reroll * 1_000
reroll++     // 在第一份 request 构造之后自增，所以第一次点击就是表单说的那个时刻
```

因为整个窗口一起移动，轨迹里每个 fix 的时间戳、记录的 `startedAt`/`stoppedAt`、上传行的
`queueNum` 仍然描述同一段跑；差别只是「这次是 1 秒前结束的，不是 0 秒前」。而 1 秒足以改变种子。

被否掉的两种做法：

- **加一个随机 salt 进请求**。core 的请求契约里没有这个字段，为一个 UI 需求去改跨语言的字节契约
  不划算，而且 `startMillis` 本来就在契约里。
- **在 Kotlin 侧换 `Random` 种子但不动 core 的 `startMillis`**。core 的种子来自 `startMillis`，
  改了 Kotlin 侧对 core 这条路无效，两条路会不一致。

## 5. 输入一变，预览就失效

滑杆四个、路径点三个操作（加 / 撤销 / 清空），任一变化都调用 `dropStalePreview()`：

- `PREVIEWED` → `IDLE`，清空 `preview` 与内部捕获的轨迹；
- `FAILED` 且手里还有预览 → 同样退回 `IDLE`；
- **`SAVED` 不动**。已经落盘的成绩是既成事实，动滑杆不能把它变回去；下一次「生成」会自己清掉旧的
  结果行。

不做这件事的后果很具体：用户生成一条 8 km 的线，把滑杆拖到 5 km，再点上传 —— 存进去的会是
「8 km 的几何 + 5 km 的时长」，一条自相矛盾的记录。而 `upload()` 提交的是**生成时捕获的**
`GenRequest`（含时钟），不是当时表单的当前值，所以这条记录连「以谁为准」都说不清。

## 6. 失败与重试

- **生成失败**：`FAILED`，`message` 是技术原因；没有预览，上传按钮不可用。
- **落盘失败**：退回 `PREVIEWED` 并保留预览——轨迹还在图上，再点一次「上传」就行，不必重造。
  这是与生成失败唯一不同的地方，也是把 `SAVING` 单独列一个状态的原因。
- **保存成功后预览清空**：`upload` 之后 `canUpload` 立刻为假，所以不会同一条写两遍。

## 7. 验证

- `RecordGenViewModelTest`：`generatingDrawsTheTrackAndWritesNothing`（生成后 store 为空）、
  `aSecondGenerateReRollsTheRouteInsteadOfUploadingTheFirst`（两次生成的折线不同、store 仍为空）、
  `changingThePlanDropsThePreviewSoUploadCannotSendTheOldRoute`、
  `aPickedPointAlsoInvalidatesThePreview`、
  `uploadingSavesExactlyThePreviewedTrack`（落盘的几何与预览逐点相同）、
  `uploadBeforeGenerateDoesNothing`；原有用例改成两步流程（无会话只落盘、队列状态回读等）。
- 全量 `:app:testDebugUnitTest`：864 项 / 92 个类，0 失败，2 跳过（2026-11-24 实跑）。
- 模拟器实测：**待登录后补**（Live 模式需人工登录，见 AGENTS.md §3.4）。

## 8. 没做

- 没有接 `campus-nav` 寻路，也没有为它留开关或参数位。
- 预览不画速度/配速曲线，只画线 + 一行摘要。
- 预览不做「逐点校验」（比如「有没有走出围栏」）；那属于把寻路接进来之后的事。
