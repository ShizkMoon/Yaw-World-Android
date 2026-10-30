# 2026-10-30 客户端小缺陷修复：R1 / N1 / N2

输入：`analysis/findings/2026-10-30-client-smoke-round2.md` §6。
范围：只改 `client/`，未碰 `data/api/EndpointProbe.kt`、`docs/`、`analysis/`、任何设备；未 git commit。
TDD：每条先写失败测试（编译期红 / 断言红），再改实现，最后全量 `:app:testDebugUnitTest`。

**结果：`237 tests, failures=0, errors=0, skipped=0`**（`--rerun-tasks` 全量重跑）。

> 动手前先读了并发改动后的现状：`NeteaseCipher.kt` 已是「直接加载 + catch + 一行日志」，
> 没有恢复任何 `nativeLibraryDir` 预检；`SensitiveLog` 未动（不重复加 key）。

---

## R1（高，回归）`headerSign` 自检失败又把 84 行堆栈打回来

### 改了什么

| 位置 | 改动 |
| --- | --- |
| `client/app/src/main/java/com/campusrun/client/data/api/NeteaseCipher.kt:26-28` | `headerSign()` 的 `onFailure` 从 `Log.w(TAG, "headerSign failed", it)`（三段式，带堆栈）改为 `logHeaderSignFailure(it)`，与 `createWithLoader` 的初始化失败共用同一个判定。 |
| `NeteaseCipher.kt:155-165` | 新增 `logHeaderSignFailure(error)`：先 `unwrap()` 掉 `InvocationTargetException`，`hasCause<UnsatisfiedLinkError>()` 时打 `missingLibraryMessage(SUPPORTED_ABIS, root)` 一行（含 ABI + 原因 + `headerSign disabled`），否则打 `headerSign failed: <首行 message>` 一行。两条路径都 `logger.log(..., error = null)`，**不再把 Throwable 交给 Log**，所以不会追加 `getStackTraceString`。 |
| `NeteaseCipher.kt:124-132` | `missingLibraryMessage` 的原因取**原因链最深处**的 message（`deepestMessage`，限深 8）：`InvocationTargetException(Throwable)` 的 message 是 null，原来只读 `cause.message` 会退化成无信息量的 `native load failed`。 |
| `NeteaseCipher.kt:179-181, 183-190, 192-193` | 配套：`unwrap()`、`oneLine()`（只取第一行、截 240 字符）、`supportedAbis()`（JVM 下 `Build.SUPPORTED_ABIS` 为 null，返回空数组而不是 NPE）。 |
| `NeteaseCipher.kt:56-64, 215-224` | 新增日志缝 `internal var logger: CipherLogger`（默认 `AndroidCipherLogger`）与 `fun interface CipherLogger` + `AndroidCipherLogger`（无 throwable 时 `Log.println`，有 throwable 才拼堆栈并**带换行**，测试据此可判定）。所有日志统一走它。 |
| `NeteaseCipher.kt:34-36` | `decryptBody` 同步收成一行（同样的三段式堆栈问题），顺手一致化。 |
| `NeteaseCipher.kt:167-177` | `logInitFailure` 改为走 `logger`，行为不变（`UnsatisfiedLinkError` 一行 warn；其它 `Log.e` 带堆栈——那是真初始化错误，保留堆栈有意义）。 |

### 测试名

- `NeteaseCipherLogTest > headerSignFailureLogsExactlyOneLineWithoutAStackTrace`
  —— 用实例方法 `ThrowingProbe.boom` 包 `InvocationTargetException(UnsatisfiedLinkError("dlopen failed: library \"libnetseckit-4.2.4.so\" not found"))`（`Method.invoke` 产生的正是这一层包装），断言：恰好 1 条日志、`error == null`、无 `\tat `、无换行、无 `InvocationTargetException` 字面量、含 `libnetseckit` / `not found` / `headerSign disabled`。
- `NeteaseCipherLogTest > headerSignFailureThatIsNotAMissingLibraryIsStillOneReadableLine`
  —— 非链接错误的失败也只有一行，且带原始 message（`SDK refused host identity`）。
- `NeteaseCipherLogTest > headerSignSucceedingLogsNothing`
  —— 成功路径保持静默（防回归）。
- 测试辅助：`client/app/src/test/java/com/campusrun/client/data/api/LogLine.kt`（新增，记录一次 sink 调用的 priority/tag/message/error）。

### 验证方式说明

JVM 单测里 `android.util.Log` 是 android.jar 的空壳桩（`System.out` 都被吞），既不能读 logcat 也不能替换类，
所以「只剩一行」通过 `NeteaseCipher.logger` 这个唯一出口来断言：**一次 sink 调用 = 一行 logcat**，
而 `error != null` 就等价于 `Log.w(tag,msg,throwable)` 会追加的整段 `getStackTraceString`。
红相位已验：把 `onFailure` 改回三段式 `Log.w`，上述两条新测试立即失败。

---

## N1（中）重新授权后定位门卡不刷新

### 根因

`DefaultLocationProvider` 是 `AppContainer` 里的单例，状态机自持：`start()` 一旦因为
`permissions.status()` 不是 granted 而返回，就把状态锁在 `PermissionMissing`；之后再 `start()`
因为「权限已 granted」反而会往下走——但在原实现里，`RunViewModel.onPermissionResult()` 只是
`ensureLocationUpdates()`，而 `ensureLocationUpdates()` 有一句
`if (locationState == PermissionMissing) return`，于是**永远停在 `PermissionMissing`**；
再叠加 `LocationGate.needsPermission` 又 OR 了 `locationState == PermissionMissing`，
即使权限回调说 granted，门卡照样渲染成「需要定位权限」。按 Home 再回来之所以恢复，
是因为 `LocationViewModel.refresh()` / `provider.refresh()` 走了 `stop()+start()` 才把状态翻过来。

### 改了什么

| 位置 | 改动 |
| --- | --- |
| `client/app/src/main/java/com/campusrun/client/ui/run/RunViewModel.kt:175-196` | `onPermissionResult()` 在 `permission.granted` 时先复位过期裁决：`locationProvider.update { if (it == PermissionMissing) Idle else it }`，再同步把 `uiState.locationState` 也复位，然后才 `ensureLocationUpdates()`（此时前置 return 不再命中，`start()` 会把 ABI 的真实情况重读一遍：`Acquiring` / `ServiceDisabled` / 直接吃到 `lastKnownFix` 变 `Active`）。日志/权限两者任一属实都能自洽。 |
| `client/app/src/main/java/com/campusrun/client/ui/run/RunScreen.kt:636, 639-648, 705-711` | 把 `LocationGate` 的判定抽成 `internal fun locationGateKind(state, compact = false): LocationGateKind`（enum `LocationGateKind`），`needsPermission` **只**看 `!state.permission.granted`，不再叠加 `locationState == PermissionMissing`；其余分支（ServiceDisabled / compact 等待 / Acquiring / Failed）语义保持原样，`LocationGate` 只是 `when (locationGateKind(...))` 的渲染壳。抽出来的目的：判定是纯函数，可在无设备、无 Compose runtime 的条件下断言。 |

### 测试名

- `RunViewModelTest > grantingLocationPermissionInTheDialogRefreshesTheGateCardImmediately`
  —— 精确复刻报告链路：`FakePermissionGate(NOT_REQUESTED)` + `FakeLocationSource` →
  `onPermissionResult(NOT_REQUESTED)` + `ensureLocationUpdates()` → 断言 `locationState == PermissionMissing`
  且 `locationGateKind == PERMISSION`（门卡在）→ 把 gate 翻成 granted 后 `onPermissionResult(GRANTED)`
  → 断言 `permission == GRANTED`、provider 只 start 了一次（`source.started == 1`）、
  `locationState == Acquiring`、`locationGateKind != PERMISSION`（门卡消失）。
- `RunViewModelTest > theGateDoesNotWaitForAStalePermissionMissingVerdictOnceGranted`
  —— 纯函数层：`permission=GRANTED + locationState=PermissionMissing` 不再出权限门卡；
  同时反向确认 `permission=DENIED` 仍然出（跑步中权限被收回的路径不能丢）。

---

## N2（低）snackbar 压在跑步面板上

### 改了什么

| 位置 | 改动 |
| --- | --- |
| `client/app/src/main/java/com/campusrun/client/ui/CampusRunApp.kt:175-182` | `SnackbarHost` 加 `Modifier.padding(bottom = SNACKBAR_BOTTOM_INSET)` 与 `testTag("snackbar_host")`，让它落在内容区上方而不是压在 `run_panel` 的操作按钮上。 |
| `CampusRunApp.kt:214-220` | 新增 `internal val SNACKBAR_BOTTOM_INSET = 96.dp` = M3 `NavigationBar` 的 80 dp + 16 dp 间距；注释写明与报告现象的对应关系。 |

### 测试名

- `SnackbarInsetTest > snackbarIsLiftedAboveTheRunPanel` —— 常量被应用的地方（`CampusRunApp`）导出的值就是 96 dp。
- `SnackbarInsetTest > theInsetClearsTheNavigationBarItFloatsOver` —— 断言 > 80 dp（否则只是把重叠挪个位置）。
  文件：`client/app/src/test/java/com/campusrun/client/ui/SnackbarInsetTest.kt`（新增）。

> 限制（如实说明）：这是常量/接线级断言，不是像素级验证。真机像素（报告里 x=540 竖线的 `#322f35` 扫描）
> 需要设备，本轮硬约束禁止碰设备，所以未跑；同一份断言逻辑在报告里的复现命令下可直接复用。

---

## 全量测试

```
$ cd client && ./gradlew :app:testDebugUnitTest --rerun-tasks
BUILD SUCCESSFUL in 4s
tests=237 failures=0 errors=0 skipped=0
```

红相位记录（临时撤掉实现后重跑，随后已全部恢复）：

| 撤掉的东西 | 变红的测试 |
| --- | --- |
| N1 的 `onPermissionResult` 复位 + gate 判定改写 | `grantingLocationPermissionInTheDialogRefreshesTheGateCardImmediately`、`theGateDoesNotWaitForAStalePermissionMissingVerdictOnceGranted` |
| N2 的 `SNACKBAR_BOTTOM_INSET`（改回 0.dp） | `snackbarIsLiftedAboveTheRunPanel`、`theInsetClearsTheNavigationBarItFloatsOver` |
| R1 的 `logHeaderSignFailure`（改回三段式 `Log.w`） | `headerSignFailureLogsExactlyOneLineWithoutAStackTrace`、`headerSignFailureThatIsNotAMissingLibraryIsStillOneReadableLine` |

## 改动文件清单

```
client/app/src/main/java/com/campusrun/client/data/api/NeteaseCipher.kt
client/app/src/main/java/com/campusrun/client/ui/run/RunViewModel.kt
client/app/src/main/java/com/campusrun/client/ui/run/RunScreen.kt
client/app/src/main/java/com/campusrun/client/ui/CampusRunApp.kt
client/app/src/test/java/com/campusrun/client/data/api/NeteaseCipherLogTest.kt
client/app/src/test/java/com/campusrun/client/data/api/LogLine.kt                       (新增)
client/app/src/test/java/com/campusrun/client/ui/run/RunViewModelTest.kt
client/app/src/test/java/com/campusrun/client/ui/SnackbarInsetTest.kt                  (新增)
```

未改：`data/api/EndpointProbe.kt`（禁改）、`docs/`、`analysis/`、`SensitiveLog.kt`、`ProfileRepository.kt`、
`RemoteAuthRepository.kt`、`Entities.kt`、`WireLogInterceptor.kt`、`ConfirmedEndpoints.kt`、`ProfileScreen.kt`。

## 留给后续

- R1 的真机复验（`logcat -d | grep -c "InvocationTargetException" == 0`、单次冷启动 `NeteaseCipher` 行数 = 1，外加
  `whitebox ready=` 那行）仍需在模拟器/真机上跑一次，本轮不碰设备。
- N2 的像素级确认（snackbar 不再出现在 y≈1960–2130）同上。
- 报告里的 N3（`versionName` 混合串）是产品/构建决策，本轮按要求不动。
