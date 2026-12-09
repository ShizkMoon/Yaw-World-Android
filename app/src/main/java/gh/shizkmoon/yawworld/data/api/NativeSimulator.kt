package gh.shizkmoon.yawworld.data.api

/** JNI bridge to the Rust simulator library (crate `simulator`, repository yaw-world-running-simulator). */
object NativeSimulator {
    init {
        System.loadLibrary("simulator")
    }

    /**
     * 模拟一条可上传的评分跑记录（模拟页的生成器）。`requestJson` 为
     * `{"mod":<school mod 原文 JSON>,"start":[lng,lat],"points":[<打卡点>…],
     * "sex":<0 女|1 男>,"targetM":<米>,"seed":<u64>,"params"?={<生理参数>}}`：坐标
     * GCJ-02，`start` 是 `[lng, lat]` 顺序，`points` 是服务器打卡点答案解析出的数组（GCJ-02
     * `[lng, lat]`、恰一个 `isFixed`），`targetM` 传 0 表示不定目标（打卡点一圈就结束）。
     *
     * `params` 可省（用模型默认值），键与 sim 的 `SimParams` 一一对应：
     * `runSpeedMps`（巡航跑速 m/s）、`walkSpeedMps`（步行速度）、`staminaM`（耐力池，米）、
     * `trackBonus`（跑道加成倍数）、`restSec`（一次休息时长，秒）、`staminaDecay`（每次休息后
     * 耐力保留比例）、`checkpointLoiter`（打卡点驻足时长带 `[lo, hi]` 秒）。任一越界返回
     * `{"error":"params: <键>=<值> outside [lo, hi]"}`，界值与模型常量表一致。
     *
     * 返回 sim 的 `RunRecord` 序列化（`totalM`/`totalSec`/`fixes[t,lng,lat,alt,steps]`/
     * `paceSeries`/`cadenceSeries`/`staminaSeries`/`pointsLl`/…），`fixes[].t` 是**相对秒**，
     * 盖绝对钟由调用方负责；`fixes[].steps` 是累计步数。计划不合法（目标出界、打卡点不足两个、
     * `isFixed` 不恰一个、起点离路网太远）时返回 `{"error":..}`，调用方必须先查 `error`。
     * 请求与应答文档的定义在 simulator 仓库的 `src/ffi.rs`（`sim_run_json`），本入口只做 JNI 导出。
     */
    external fun simRun(requestJson: String): String

    /**
     * 模拟页预览卡的六格数值与红态：生成完成的记录（[simRun] 的应答原文）自己报数。
     * `requestJson` 是 `{"raw":<simRun 应答原文>,"mod":<school mod 原文 JSON>,"sex":<0|1>,
     * "nowMillis":<墙钟 ms>,"alreadyToday":<今天已计入米数>,"zoneOffsetSeconds":<UTC 偏移秒>}`。
     *
     * 返回 `{"distanceMeters","durationSeconds","paceSecondsPerKm","cadenceSpm","creditedMeters",
     * "startEpochMillis","paceTooSlow","paceTooFast","cadenceTooLow","cadenceTooHigh",
     * "outsideValidTime","outsideValidDate","qualified"}`：四个红态格（配速、步频、时段、
     * 学期窗）各给一枚布尔，计入按起计线截断再扣今日已计入后受 `dayGoal` 封顶，任一不合规
     * 直接记 0。`alreadyToday` 是 ywp 侧 [NativeCore.creditedToday] 的产出，经调用方递进来
     * ——两个库互不依赖，这一手是它们的唯一接点。`raw` 本身是 `{"error":..}` 时原样透传。
     * 口径与 `SimRecordBuilder`/`SimulatorViewModel` 逐字一致，规则在 simulator 仓库
     * `src/ffi.rs` 的 `sim_preview_json`。
     */
    external fun simPreview(requestJson: String): String

    /**
     * 生成完成的记录 → 客户端记录形状（采样点 + 两列 10 秒行 + 汇总值），一次转换。
     * `requestJson` 是 `{"raw":<simRun 应答原文>,"startEpochMillis":<盖上的墙钟>,
     * "timeIntervalSeconds"?:<跑步当时的 timeInterval，0 = 规则没给>}`。返回
     * `{"samples":[{latitude,longitude,timestampMillis,accuracyMeters,altitudeMeters,satellites,
     * provider,speedMetersPerSecond,rowType,locType,rowState,stepDistanceMeters}…],
     * "stepsPerTenSec":[…],"speedPerTenSec":[…],"totalSteps","distanceMeters","durationSeconds",
     * "paceSecondsPerKm","avgCadenceSpm","startPoint"}`，或 `{"error":..}`（`raw` 本身是拒绝时
     * 原样透传）。`accuracyMeters`/`altitudeMeters` 的 `null` 是「平台没报」（Kotlin 的 NaN）。
     * 口径在 simulator 仓库 `src/record.rs`（窗口归属、累计步数差分、`queueNum` 全部与
     * `SimRecordBuilder` 逐字同源）。
     */
    external fun simRecord(requestJson: String): String

    /** Simulator library version: `<crate 版本>+<库源文件集 sha256 前 12 位>`，见 [expectedSimulatorVersion]。 */
    external fun version(): String

    /**
     * 打进 APK 的 `libsimulator.so` 应当报告的 simulator 版本，形如 `0.1.0+4794f52c9890`：crate 包版本
     * 拼上库源文件集的 sha256 前 12 位，由 simulator 仓库（crate 名 `simulator`，仓库
     * yaw-world-running-simulator）的 `build.rs` 在编译期注入（其 `src/ffi.rs` 的
     * `SIMULATOR_VERSION`，JNI 的 `version()` 读的就是这个常量）。
     *
     * `.so` 不入库，由本地或 CI 在打包前编出，Gradle 里没有任何 task 会重新编译它，所以「APK 里的 simulator 是哪份
     * 源码编出来的」只能靠这个常量固定：只重编 `.so` 而不改这里，或者改了 simulator 源码却没重编，
     * [assertSimulatorVersion] 都会在启动时报出来。做法与 [NativeCore.expectedCoreVersion] 相同。
     */
    const val expectedSimulatorVersion = "0.1.0+898f8b2b6610"

    /**
     * 断言当前加载的 simulator 就是本仓库编出来的那一份。
     *
     * 不等只有三种原因：`.so` 没按当前源码重编、只重编了部分 ABI、常量没跟着更新。抛
     * `IllegalStateException`，带上两侧的值——这属于装配错误，不该被降级成一条日志。
     */
    fun assertSimulatorVersion() {
        val actual = version()
        check(actual == expectedSimulatorVersion) {
            "simulator 版本不符：期望 $expectedSimulatorVersion，实际 $actual。" +
                "按 `.agents/knowledge/core-artifact-contract.md` 的产物契约重编 .so，再同步本常量。"
        }
    }
}
