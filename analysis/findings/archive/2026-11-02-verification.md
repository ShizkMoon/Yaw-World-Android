# V1 · 全量验证 + Release 构建

- 日期：2026-11-02
- 仓库：`/home/shizuku/Repo/sports-world-campus-analysis`
- 范围：只读核查 + 跑 gradle；**未修改任何生产代码**，未执行 `git add/commit/push/rm`，未删除任何文件。
- 结论先行：**可发布**（无阻塞项；唯一需知悉的是 release APK 用 `~/.android/campusrun-release.jks` 签名，属预期）。

## 0. 前置检查

| # | 项 | 命令 | 结果 |
| --- | --- | --- | --- |
| P1 | 工作区静止 | 间隔 95 s（13:47:38 → 13:49:13）两次 `git status --porcelain` | **通过**：两次输出逐字节一致（`diff` 无输出），均 115 行 |
| P2 | HEAD 未被推进 | `git log --oneline -1` | **通过**：`aae20d9 feat(client): 0.3.0 — 内置全量日志导出…` |
| P3 | gradle 独占 | 全程串行，本 worker 为唯一 gradle 进程 | **通过**：三次构建按顺序执行，无并发 |

## 1. 构建与测试

### 1.1 单元测试

```bash
cd client && ./gradlew :app:testDebugUnitTest --rerun-tasks --console=plain
```

`BUILD SUCCESSFUL in 9s` / `26 actionable tasks: 26 executed`（`--rerun-tasks` 生效，未复用缓存）。

统计用 `xml.etree.ElementTree` 解析 `client/app/build/test-results/testDebugUnitTest/*.xml`（**未**用正则数 `tests="`）：

| 指标 | 值 |
| --- | --- |
| 结果文件（suite）数 | **87** |
| tests | **817** |
| failures | **0** |
| errors | **0** |
| skipped | **0** |
| `<failure>` / `<error>` 元素总数 | **0** |

全部 XML 的 mtime 为 `2026-11-02 13:47:58`，即本次运行产物。失败用例：无，故无 `message` / `classname + name` 可贴。

### 1.2 androidTest 编译

```bash
./gradlew :app:compileDebugAndroidTestKotlin --console=plain
```

`BUILD SUCCESSFUL in 519ms` / `31 actionable tasks: 1 executed, 30 up-to-date`（`> Task :app:compileDebugAndroidTestKotlin` 实际执行）。

### 1.3 Release 构建

```bash
./gradlew :app:assembleRelease --console=plain
```

`BUILD SUCCESSFUL in 27s` / `52 actionable tasks: 18 executed, 6 from cache, 28 up-to-date`。

| 项 | 值 |
| --- | --- |
| APK 路径 | `client/app/build/outputs/apk/release/app-release.apk` |
| 字节数 | **53 724 959** |
| 生成时间 | `2026-11-02 13:48`（本次运行写出） |
| 签名 | V2，`CN=CampusRun Client, O=sports-world-campus-analysis, C=CN`，SHA-256 `c3fc8ddf…b4f4`（`apksigner verify --print-certs`） |
| versionCode / versionName | `3` / `0.3.0` |
| minify | `isMinifyEnabled = false` |

签名来源：`client/app/build.gradle.kts:23` → `~/.android/campusrun-release.jks`（存在且密码文件存在，故 `releaseSigningEnabled == true`）。与「无 keystore 时产出 `app-release-unsigned.apk`」的降级路径不冲突。

编译告警均为既有 deprecation（`requestSingleUpdate`、`Icons.Rounded.*` 的 AutoMirrored 版本），非本次引入。

## 2. 静态核查 A1–A14

| # | 判据 | 命令 / 证据 | 结果 |
| --- | --- | --- | --- |
| A1 | `trace(` ≥4 且 build/ticket/obs/save 四前缀各一次 | `grep -n "trace(" RunUploadRepository.kt` → 12 命中（11 个调用点 + 1 个 `internal fun trace` 定义，`:199`）。前缀：`"build uuid=…"`（`traceBuild`，`:159`）1 处、`ticket `（`:63,:68`）2 处、`obs `（`:81,:93`）2 处、`save `（`:102,:106,:110,:120,:128,:134`）6 处 | **yes** |
| A2 | `UploadTrace` 在 `LogCollector.TAGS` | `grep -n UploadTrace LogCollector.kt` → `:102 "UploadTrace",` | **yes** |
| A3 | `signMaterial` 不排序 | `grep -n sortedBy RunReportBuilder.kt` → 0 命中（exit 1） | **yes** |
| A4 | calorie 只算一次、签名/正文同值 | `grep -rn "calorieOf("` → 2 处：`:321` 调用、`:1216` 定义。`val calorie`（`:321`）同时传入 `signFields(... calorie ...)`（`:323`，落 `"calorie" to calorie.toString()` `:991`）与 `bodyOf(... calorie ...)`（`:328`，落 `addProperty("calorie", calorie)` `:1267`） | **yes** |
| A5 | calorie 逐 10 秒累加 | `caloriesByTenSecondSegments` `:1133`；`TAIL_SEGMENT_INCLUDED = false` `:228`；`Math.rint(met * 10.0) / 10.0` `:1213` | **yes** |
| A6 | `avgPower` 用未 rint 的配速 | `:1234-1239`：`pace = paceMinutesPerKm(...)`（`:474`，返回值不取整）→ `((weight*1.1*60.0)/pace)/3.6`；分支内无 `rint` | **yes** |
| A7 | 恢复行 `type = 8` 先于配速门 | `RunTrack.kt`：`if (sample.startsNewSegment)` 在 `:388`，`val elapsedMillis = …` 在 `:404`；`:392` 直接 `addRow(..., TYPE_RESUMED)` 并返回 | **yes** |
| A8 | 7 行 `speed` 不为 0 | `RunReportBuilder.kt:833`：`val paceMeters = if (derivedRowTypes[index] == TrackSample.TYPE_TOO_FAST) hops[index] else step` | **yes** |
| A9 | `ServerClock` 形状 | `data/run/session/ServerClock.kt` 存在；`now()` = `if (!synced) wall() else …`；`sync()` 写 `anchorElapsed` / `anchorWall` / `offset` 三个字段 | **yes** |
| A10 | `stopTime` 优先新字段 | `RunUploadPacket.kt:132`：第一分支 `if (run.stoppedAtEpochMillis > 0L) return run.stoppedAtEpochMillis`，无 `ZoneId` 换算 | **yes** |
| A11 | `flag` 不被 startTime 校准污染 | 行 `:884 addProperty("flag", input.flagMillis)`、五点钟 `:954 fivePointsJson(..., input.flagMillis)`；来源 `RunUploadPacket.kt:179 flagMillis = run.startedAtEpochMillis`（原始开跑时刻，非 `snapshot.startedAtEpochMillis` 校准值） | **yes** |
| A12 | 5 分钟 `gmttime` 门仍在 | `RunUploadRepository.kt:226 CLOCK_TOLERANCE_MINUTES = 5L`；`:46 return UploadResult.Refused(CLOCK_MESSAGE, subject = SUBJECT_CLOCK)` | **yes** |
| A13 | `speed` 仍为 min/km×1000 且截断 | `:497-502`：`BigDecimal(pace.toString()).setScale(2, RoundingMode.HALF_UP)` → `(rounded.toDouble() * 1000.0).toLong()`；`storedSpeed` 内无 `Math.round` | **yes** |
| A14 | 终点跑收尾只写第 0 点 | `RunSessionController.kt:592 applyDestinationCheckin` 存在（`:611` 只对 `index == 0` 置 `passed`）；`buildSavedRun` 的 `reportedFivePoints` 仍在 `:704-710`，落盘只走这一份 | **yes** |

## 3. 既有对齐核查

| 项 | 命令 | 结果 |
| --- | --- | --- |
| `LOCATION_INTERVAL_MILLIS == 5000` | `grep -rn LOCATION_INTERVAL_MILLIS` → `AndroidLocationSource.kt:322 internal const val LOCATION_INTERVAL_MILLIS = 5_000L` | **yes** |
| 正文 `speed` = round2(min/km)×1000 | `RunReportBuilder.kt:500-501`（同 A13） | **yes** |
| `step_freq_json` / `speed_json` 接 `TenSecondSampler` | `RunSessionController.kt:497 tenSecondSampler.onElapsed` → `:505 machine.applyTenSecondRows(rows.steps, rows.speeds)` → `RunSessionState.kt:73-75` → `RunReportBuilder.kt:599-600 gson.toJson(input.stepsPerTenSec / speedPerTenSec)` | **yes** |
| 两个签名都在 | `:1283 addProperty("originalSign", …)`、`:1297 addProperty("signature", …)` | **yes** |
| `grep -c STRIDE_METERS RunReportBuilder.kt == 0` | 实测 `0` | **yes** |
| `ACCEPT_THRESHOLD == 65` 且 `RunTrack.append` 走它 | `TrackPointScore.kt:46 const val ACCEPT_THRESHOLD = 65`、`:95 accepts(score) = score > ACCEPT_THRESHOLD`；`RunTrack.kt:366 if (!TrackPointScore.accepts(score))` | **yes** |
| `analysisQueueNum` 是 `queueNum` 唯一来源 | 全部写入点：`TenSecondRow.kt:223`、`:228`（`copy(queueNum = analysisQueueNum(...))`）；`TrackStore.kt:558/569/644/655` 是落盘/读盘的透传（`row.queueNum`），不另算 | **yes** |
| `countedStepsMeters` 里 `TYPE_REJECTED` 不成基线 | `RunReportBuilder.kt:679 if (sample.rowType == TrackSample.TYPE_REJECTED) continue`（既不取距离也不 `lastAccepted = sample`） | **yes** |
| `grep -rn "timeIntervalSeconds = 10\|timeInterval = 10" client/app/src/main` 零命中 | `wc -l` = `0` | **yes** |
| 正文 `segmentJson` 仍是 `""` | `:1296 addProperty("segmentJson", "")`，KDoc `:1289` 说明为官方 `setSegmentJson` 末行覆写的结果 | **yes** |

## 4. 三项功能边界

| 项 | 命令 | 结果 |
| --- | --- | --- |
| `HistoryScreen\|Routes.HISTORY\|AboutDiagnostics\|BuildLabels\|onOpenHistory` 生产代码零命中 | `grep -rn … client/app/src` → exit 1，无输出 | **yes** |
| `Routes` 只有 RUN / PROFILE / TEACHER | `CampusRunApp.kt:437-441` 三个常量 | **yes** |
| `MainTab` 两个：跑步 / 我的 | `CampusRunApp.kt:456-457` `RUN("跑步")` / `PROFILE("我的")` | **yes** |
| 跑步链路仍在 | `RunTrack.kt` + `TrackStore.kt`（落盘）；`RunUploadQueue.kt`（上传）；`PendingUploadRecovery.kt`（补传）；`RunStatus.kt:378 Text("重试上传")` | **yes** |
| 个人信息页「本学期成绩」卡仍在 | `ProfileScreen.kt:107 text = "本学期"` + `:112 SemesterCard(...)` + `:485 testTag("semester_card")`（卡内展示 `distanceKm` 与目标，非等级分数；按「本学期汇总卡」口径存在） | **yes** |

## 5. 仓库卫生

| 项 | 命令 | 结果 |
| --- | --- | --- |
| `git status --porcelain \| wc -l` | `wc -l` | **115**（验证期间快照，两次一致）→ **116**（含本报告自身 `?? analysis/findings/2026-11-02-verification.md`） |
| 不得出现 `*.jks` / `*.keystore` / `local.properties` / `analysis/device-logs/` | `grep -nE "\.jks\|\.keystore\|local\.properties\|analysis/device-logs/"` | **0 命中**（两者都在 `~/.android/`，不在仓库；`client/local.properties` 不存在） |
| 根目录 0 字节 `0` 文件 | `ls -l ./0` → `-rw-r--r-- … 0 11月 2 09:42 ./0`；`git status --porcelain -uall` 中有 `?? 0` | **仍在，未删** |
| HEAD 未变 | `git log --oneline -1` | **`aae20d9`**（与前置检查一致） |
| 其他 | 全程未执行 `git add/commit/rm`；未改任何源文件 | 仅新增本报告与 `/tmp` 下的日志/脚本 |

补充说明：`git status --porcelain`（默认 `-unormal`）与 `-uall` 都是 115 行；`0` 以 `?? 0` 出现在其中，说明它只是未跟踪文件而非被忽略文件。

## 6. 总体结论

**可发布。**

- 817 个单测全绿（0 failure / 0 error / 0 skipped），androidTest 编译通过，release APK 重新产出并通过 V2 签名校验。
- A1–A14 全部 yes；既有对齐 10 项全部 yes；三项功能边界全部守住；工作区在验证期间零漂移，HEAD 仍是 `aae20d9`。
- 无阻塞项。两项需知悉、但均不需在本次处理：
  1. release APK 由 `~/.android/campusrun-release.jks` 签名（CN=CampusRun Client）——这是本机既有签名配置的预期行为，换机器构建前需带上该 keystore。
  2. 根目录 0 字节的 `0` 仍在且未跟踪；删除属破坏性操作，等用户点头。
