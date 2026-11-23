package com.campusrun.client.data.run.session

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.campusrun.client.data.location.CoordinateSystem
import com.campusrun.client.data.location.GeoPoint
import com.campusrun.client.data.location.LocationFix
import com.campusrun.client.data.run.track.SavedRun
import com.campusrun.client.data.run.track.TrackSample
import com.campusrun.client.data.run.track.TrackStore
import java.time.LocalDateTime
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 采集引擎在设备上的冒烟：一段脚本化的 fix 序列从 `Begin` 推到 `Finish`，出口形状逐条对，
 * 再把引擎建出来的行写进 `TrackStore` 读回来。
 *
 * 这里**不重复**判定规则的断言（打分制、配速门、十秒窗口的边界算法）：那些在
 * `core/src/collect/` 的单测与 `core/fixtures/collector_corpus.json` 里逐字段钉着。这个测试回答
 * 一个单测回答不了的问题：三个 ABI 的 `.so` 真的带着采集入口、真的能在 ART 上跑完一整场、
 * 吐出来的行能被 `TrackStore` 接住。所以断言只写在契约层面：谁建行、行的类型、里程怎么累、
 * 时钟怎么冻结。
 */
@RunWith(AndroidJUnit4::class)
class CollectorEngineSmokeTest {

    @Test
    fun aScriptedRunGoesThroughTheEngineAndLandsInTheStore() {
        val engine = NativeRunCollector

        val begin = snapshot(engine.begin(CollectorJson.begin(START_ELAPSED, START_WALL, 0, null)))
        assertEquals("起跑", RunSessionStatus.RUNNING, begin.status)
        assertEquals(0.0, begin.distanceMeters, 0.0)

        // 第一点：建行、不加里程。
        val firstFix = point(0, atMillis = 1_000)
        val first = answer(engine.fix(CollectorJson.fix(1_000, firstFix)), firstFix)
        assertEquals("第一行是有效行", 0, first.rowType)
        assertEquals("第一点没有上一跳", 0.0, first.addedMeters, 0.0)
        val firstRow = first.row ?: error("第一点应该有行")
        assertEquals("provider 是 gps", 1, firstRow.locType)
        assertEquals("亮屏时写的行", 1, firstRow.rowState)
        assertEquals("坐标原样进来", BASE_LAT, firstRow.point.latitude, 0.0)
        assertEquals("时刻原样进来", 1_000L, firstRow.timestampMillis)

        // 第二点：约 9.6 米的一跳，里程累上。
        val secondFix = point(1, atMillis = 4_000)
        val second = answer(engine.fix(CollectorJson.fix(4_000, secondFix)), secondFix)
        assertTrue("第二点收下", second.appended)
        assertTrue("这一跳该记里程：${second.addedMeters}", second.addedMeters in 9.0..10.5)
        assertEquals("累计等于这一跳", second.snapshot.distanceMeters, second.addedMeters, 1e-9)

        // 网络点：行照建、locType 如实写，里程不动。
        val networkFix = point(2, atMillis = 7_000, provider = "network")
        val network = answer(engine.fix(CollectorJson.fix(7_000, networkFix)), networkFix)
        assertFalse("网络点不算有效点", network.appended)
        assertEquals("打分制判否的原因码", REJECTION_SIGNAL, network.rejection)
        assertEquals("locType 按 provider 如实写", 4, (network.row ?: error("被拒的点也有行")).locType)
        assertEquals("被拒的点不加里程", second.snapshot.distanceMeters, network.snapshot.distanceMeters, 0.0)

        // 模拟位置：连行都不建。
        val mockFix = point(3, atMillis = 8_000).copy(isMock = true)
        val mock = answer(engine.fix(CollectorJson.fix(8_000, mockFix)), mockFix)
        assertFalse("mock 点不收", mock.appended)
        assertEquals("mock 的原因码", REJECTION_MOCK, mock.rejection)
        assertNull("mock 点没有行", mock.row)

        // 十秒窗口：跑步钟到 10 秒时结一行，距离是窗口增量。
        val tick = tick(engine, elapsed = 10_000, stepsSoFar = 24)
        assertTrue("十秒边界该结一行", tick.wroteWindow)
        val window = tick.row ?: error("窗口行应该带出来")
        assertEquals(1, window.steps.size)
        assertEquals(1, window.speeds.size)
        assertEquals(
            "窗口里是差值不是累计值",
            tick.snapshot.distanceMeters,
            window.speeds.single().distance,
            1e-9,
        )
        assertEquals("步数是窗口增量", 24, window.steps.single().stepsNum)

        // 暂停把跑步钟冻住：停着的 20 秒不进 duration。
        val paused = snapshot(engine.pause(CollectorJson.now(12_000)))
        assertEquals(RunSessionStatus.PAUSED, paused.status)
        val stillPaused = tick(engine, elapsed = 32_000, stepsSoFar = 400)
        assertEquals("暂停期间跑步钟不动", paused.accumulatedMillis, stillPaused.snapshot.elapsedMillis)
        assertFalse("暂停期间不结窗口", stillPaused.wroteWindow)

        // 继续：第一条有效 fix 是恢复行，这一跳不计里程。
        assertEquals(RunSessionStatus.RUNNING, snapshot(engine.resume(CollectorJson.now(40_000))).status)
        val resumedFix = point(4, atMillis = 43_000)
        val resumed = answer(engine.fix(CollectorJson.fix(43_000, resumedFix)), resumedFix)
        assertEquals("恢复后首点是行 8", 8, resumed.rowType)
        assertTrue("恢复行开新段", (resumed.row ?: error("恢复行")).startsNewSegment)
        assertEquals("恢复行不加里程", 0.0, resumed.addedMeters, 0.0)

        val finished = snapshot(engine.finish(CollectorJson.now(50_000)))
        assertEquals(RunSessionStatus.FINISHED, finished.status)
        assertEquals("跑步钟 = 停之前的 12 秒 + 恢复后的 10 秒", 22_000L, finished.accumulatedMillis)
        val afterFinish = point(5, atMillis = 53_000)
        assertEquals(
            "已结束的会话不再收点",
            "NOT_RUNNING",
            answer(engine.fix(CollectorJson.fix(53_000, afterFinish)), afterFinish).rejection,
        )

        val rows = listOfNotNull(first.row, second.row, resumed.row)
        storeAndReadBack(rows, finished.distanceMeters)
    }

    /**
     * 引擎吐的行进 `TrackStore`：写进去、读回来，十一列里那些「差一列就悄悄丢信息」的列还在。
     *
     * 采集行是 11 键，[TrackSample] 是它在 Kotlin 侧的形状；落盘走同一条 codec，所以这里顺带
     * 证明重启之后 `locType`/`rowState` 不会被拍平。
     */
    private fun storeAndReadBack(samples: List<TrackSample>, distance: Double) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = TrackStore(context, "collector-smoke-${System.nanoTime()}")
        val started = LocalDateTime.ofEpochSecond(START_WALL / 1_000, 0, ZoneOffset.UTC)
        val run = SavedRun(
            id = "smoke-collector",
            startedAt = started,
            endedAt = started.plusSeconds(50),
            startedAtEpochMillis = START_WALL,
            calibratedStartEpochMillis = START_WALL,
            stoppedAtEpochMillis = START_WALL + 50_000,
            durationMillis = 22_000,
            distanceMeters = distance.toInt(),
            checkpointsPassed = 0,
            checkpointsTotal = 0,
            coachName = "",
            zoneName = "",
            samples = samples,
        )
        store.append(run)
        val read = store.readRun(run.id) ?: error("落盘后读不回来")
        assertEquals("样本数", samples.size, read.samples.size)
        assertEquals("里程", distance.toInt(), read.distanceMeters)
        assertEquals("时长", 22_000L, read.durationMillis)
        val last = read.samples.last()
        assertEquals("恢复行的类型", 8, last.rowType)
        assertEquals("屏幕列", 1, last.rowState)
        assertEquals("provider 列", 1, last.locType)
        assertTrue("恢复行开新段", last.startsNewSegment)
        assertEquals("坐标往返", samples.last().point.latitude, last.point.latitude, 0.0)
        assertEquals("时刻往返", samples.last().timestampMillis, last.timestampMillis)
    }

    // ---- 脚本 ------------------------------------------------------------

    /**
     * 校园里一条向东的直线：每步约 9.6 米（纬度不动，经度加 `STEP_LNG`），相邻两点隔 3 秒。
     *
     * 3 秒由配速门定的：这一步 1 秒走完是 34 km/h，比官方的 2.0 min/km 还快，引擎会判成行 `7`
     * （收下点、不记里程）；3 秒走完是 11.5 km/h，落在正常跑的范围里。
     *
     * 坐标直接给 GCJ-02：引擎的输入就是 GCJ-02，`LocationFix.gcj02` 对已经是 GCJ-02 的点是恒等
     * 变换，测试因此能断言「坐标原样进来」而不必复刻 datum 变换。
     */
    private fun point(step: Int, atMillis: Long, provider: String = "gps"): LocationFix = LocationFix(
        point = GeoPoint(BASE_LAT, BASE_LNG + STEP_LNG * step, CoordinateSystem.GCJ02),
        accuracyMeters = 8f,
        provider = provider,
        timestampMillis = atMillis,
        speedMetersPerSecond = 3.2f,
        satellites = 12,
    )

    private fun answer(json: String, fix: LocationFix): CollectorFix =
        CollectorJson.fixAnswer(json, fix) ?: error("引擎没有回答：$json")

    private fun tick(engine: RunCollectorEngine, elapsed: Long, stepsSoFar: Long): CollectorTick =
        CollectorJson.tickAnswer(engine.tick(CollectorJson.tick(elapsed, START_WALL + elapsed, stepsSoFar, 0)))
            ?: error("tick 没有回答")

    private fun snapshot(json: String): CollectorSnapshot =
        CollectorJson.snapshot(json) ?: error("引擎没有回答：$json")

    private companion object {
        const val START_ELAPSED = 0L
        const val START_WALL = 1_700_000_000_000L
        const val BASE_LAT = 30.49789257711196
        const val BASE_LNG = 114.40553977486317

        /** 0.0001° 经度在这个纬度上约 9.6 米（`111320 * cos(30.5°) * 0.0001`）。 */
        const val STEP_LNG = 0.0001
    }
}
