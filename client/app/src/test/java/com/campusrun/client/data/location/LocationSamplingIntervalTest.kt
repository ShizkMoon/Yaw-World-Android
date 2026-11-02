package com.campusrun.client.data.location

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 采样间隔的规格：官方高德 5 秒一点，本客户端的注册请求必须与之相同。
 *
 * 官方取值来自 business dex（`analysis/jadx-business/sources`）：
 * - `com/zjwh/map/gaode/Oooo0.java:102` — `setInterval(5000L)`（地图/选点）
 * - `p011o00Ooooo/o000O0Oo.java:105` — `setInterval(5000L)`（跑步 provider A）
 * - `p024o00Ooooo/o000O0Oo.java:105` — `setInterval(5000L)`（跑步 provider B）
 *
 * 全 dex 只有这三处 `setInterval`，全是 5000；`setMinTime` / `setFastestInterval` /
 * `setSmallestDisplacement` 一次都没有。所以「5 秒」不是某个场景的覆盖值，而是官方唯一的
 * 连续定位节奏；单次定位（`OooO.java`、`OooO0OO.java`）走 `setOnceLocation(true)`，不读间隔。
 */
class LocationSamplingIntervalTest {

    @Test
    fun theRegistrationIntervalIsTheOfficialFiveSeconds() {
        assertEquals(5_000L, AndroidLocationSource.LOCATION_INTERVAL_MILLIS)
    }

    @Test
    fun thereIsNoMinimumDistanceFilterMatchingTheOfficialOptionSet() {
        // 官方只靠 isValidPoint 判坐标相等，没有最小位移项。
        assertEquals(0f, AndroidLocationSource.MIN_DISTANCE_METERS, 0f)
    }

    @Test
    fun theOfficialDexStillSaysFiveSeconds() {
        val files = OFFICIAL_INTERVAL_SOURCES.mapNotNull { relative ->
            listOf(File(relative), File("../$relative"), File("../../$relative"))
                .firstOrNull { it.isFile }
        }
        // 在仓库里跑测试时应当能找到；找不到时不 fabricated 一个通过结论，而是显式失败，
        // 因为这条测试的意义就是锁住「官方是 5 秒」这个前提。
        assertEquals(
            "找不到官方 dex 源码（analysis/jadx-business/sources），无法核对 setInterval 取值",
            OFFICIAL_INTERVAL_SOURCES.size,
            files.size,
        )
        files.forEach { file ->
            assertTrue(
                "${file.path} 必须仍然写 setInterval(5000L)",
                file.readText().contains("setInterval(5000L)"),
            )
        }
    }

    /**
     * 注册请求只能从常量取间隔：API 31+ 的 [android.location.LocationRequest] 分支与
     * API 26–30 的 (minTime, minDistance) 分支都要用同一个值，任何一处写死 `1_000L` 都会让
     * 两条路径的节奏分叉。
     */
    @Test
    fun everyRegistrationBranchUsesTheSameConstant() {
        val code = stripComments(source().readText())

        assertTrue(
            "API 31+ 分支必须用 LocationRequest.Builder(LOCATION_INTERVAL_MILLIS)",
            code.contains("LocationRequest.Builder(LOCATION_INTERVAL_MILLIS)"),
        )
        assertTrue(
            "API 31+ 分支的 fastest interval 也只能是这个常量",
            code.contains(".setMinUpdateIntervalMillis(LOCATION_INTERVAL_MILLIS)"),
        )
        assertTrue(
            "API 26–30 的 minTime 只能从常量来",
            Regex("LOCATION_INTERVAL_MILLIS,\\s+MIN_DISTANCE_METERS,").containsMatchIn(code),
        )
        assertFalse("不许再出现旧的 1 秒间隔", code.contains("1_000L"))
        assertFalse("旧的 MIN_INTERVAL_MILLIS 名字不许回来", code.contains("MIN_INTERVAL_MILLIS"))
    }

    /**
     * 暂停/恢复/service 重建走的是重新调用 `start()`；间隔来自 companion 常量，不是实例字段，
     * 所以不存在「某条恢复路径把请求改回 1 秒」的可能。这条测试把该结构钉住：间隔必须是
     * `const val`，且类里不能有可变的 interval 字段。
     */
    @Test
    fun theIntervalCannotBeResetByARestart() {
        val code = stripComments(source().readText())

        assertTrue(
            "间隔必须是 companion 里的 const val，start() 每次重建请求都读同一个值",
            code.contains("internal const val LOCATION_INTERVAL_MILLIS = 5_000L"),
        )
        assertFalse("实例级的可变间隔字段会让重启路径改回旧值", code.contains("var intervalMillis"))
    }

    /**
     * 「刷新位置」是一次性请求，官方对应 `setOnceLocation(true)`，不读 `setInterval`；
     * 把它也改成 5 秒会让一次手动刷新被正在运行的注册压住，反而更慢。
     */
    @Test
    fun theOneShotRefreshIsNotBoundToTheSamplingInterval() {
        val code = stripComments(source().readText())
        val singleShot = code.substringAfter("fun requestSingleFix()").substringBefore("private fun")

        assertTrue(singleShot.contains("getCurrentLocation"))
        assertFalse(
            "一次性刷新不应套用连续定位的 5 秒间隔",
            singleShot.contains("LOCATION_INTERVAL_MILLIS"),
        )
    }

    private fun source(): File {
        val candidates = listOf(
            File("src/main/java/com/campusrun/client/data/location/AndroidLocationSource.kt"),
            File("app/src/main/java/com/campusrun/client/data/location/AndroidLocationSource.kt"),
            File("../app/src/main/java/com/campusrun/client/data/location/AndroidLocationSource.kt"),
        )
        return candidates.firstOrNull { it.isFile }
            ?: error("AndroidLocationSource.kt not found from ${File(".").absolutePath}")
    }

    /** Only code counts; the KDoc is allowed to mention the old value while explaining it. */
    private fun stripComments(text: String): String =
        text.replace(Regex("/\\*[\\s\\S]*?\\*/"), "")
            .replace(Regex("//[^\n]*"), "")

    private companion object {
        val OFFICIAL_INTERVAL_SOURCES = listOf(
            "analysis/jadx-business/sources/com/zjwh/map/gaode/Oooo0.java",
            "analysis/jadx-business/sources/p011o00Ooooo/o000O0Oo.java",
            "analysis/jadx-business/sources/p024o00Ooooo/o000O0Oo.java",
        )
    }
}
