package gh.shizkmoon.yawworld.data.location

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Test

/**
 * 采样间隔的规格：官方高德 5 秒一点，本客户端的注册请求必须与之相同。
 *
 * 官方取值来自 business dex（`.scratch/jadx-business/sources`）。混淆类名会随每次重新
 * 反编译变化（旧的 `p011o00Ooooo/o000O0Oo.java`、`p024o00Ooooo/o000O0Oo.java` 已经不存在，
 * 现在落在 `com/zjwh/map/gaode/Oooo0.java` 与 `p011o00OooOO/oo0O.java`），所以这里不钉路径，
 * 按内容在整棵源码树里找 `setInterval(...)`，要求每一处都是 5000 毫秒。
 *
 * 全 dex 没有任何 `setMinTime` / `setFastestInterval` / `setSmallestDisplacement`。所以
 * 「5 秒」不是某个场景的覆盖值，而是官方唯一的连续定位节奏；单次定位走
 * `setOnceLocation(true)`，不读间隔。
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
    fun everyOfficialSamplingIntervalIsFiveSeconds() {
        val sites = intervalSites()

        assertTrue(
            "在 ${OFFICIAL_SOURCES_ROOT} 下没找到任何 setInterval(...)，无法核对官方采样间隔",
            sites.isNotEmpty(),
        )
        sites.forEach { site ->
            assertEquals(
                "${site.file.path}:${site.line} 的连续定位间隔必须是 5000 毫秒",
                5_000L,
                site.millis,
            )
        }
    }

    @Test
    fun theOfficialOptionSetHasNoOtherIntervalOrDistanceKnobs() {
        // 官方只靠 isValidPoint 判坐标相等，没有最小位移项，也没有另设 minTime/fastest interval。
        // 出现这些调用就说明「官方节奏 = 单一 5 秒」这个前提被推翻了。
        val knobs = javaSources().flatMap { file ->
            val code = stripComments(file.readText())
            DISALLOWED_KNOBS.findAll(code).map { match ->
                "${file.path}:${lineOf(code, match.range.first)} ${match.value}"
            }
        }

        assertTrue("官方 dex 不该出现 ${DISALLOWED_KNOBS.pattern}：$knobs", knobs.isEmpty())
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

    private data class IntervalSite(val file: File, val line: Int, val millis: Long)

    /**
     * 每一处 `setInterval(...)`，参数按十进制字面量解析。参数不是字面量（常量、变量、表达式）
     * 时显式失败：那意味着测试无法再静态证明「官方是 5 秒」，而不是静默跳过。
     */
    private fun intervalSites(): List<IntervalSite> = javaSources().flatMap { file ->
        val code = stripComments(file.readText())
        INTERVAL_CALL.findAll(code).map { match ->
            val argument = match.groupValues[1]
            val digits = argument.replace("_", "").removeSuffix("L").removeSuffix("l")
            assertTrue(
                "${file.path}: ${match.value} 的间隔不是十进制字面量，无法静态核对",
                digits.isNotEmpty() && digits.all { it.isDigit() },
            )
            IntervalSite(file, lineOf(code, match.range.first), digits.toLong())
        }
    }

    private fun javaSources(): List<File> {
        val root = listOf(
            File(OFFICIAL_SOURCES_ROOT),
            File("../$OFFICIAL_SOURCES_ROOT"),
            File("../../$OFFICIAL_SOURCES_ROOT"),
        ).firstOrNull { it.isDirectory }
        // 反编译树是本地产物（.scratch/ 在 .gitignore 里），CI 上必然没有。
        // 缺树时按跳过处理：这表达的是「无法核对」，不是「核对通过」。
        Assume.assumeTrue(
            "跳过：本机没有官方 dex 源码（$OFFICIAL_SOURCES_ROOT），当前目录 ${File(".").absolutePath}",
            root != null,
        )
        return root!!.walkTopDown().filter { it.isFile && it.extension == "java" }.toList()
    }

    private fun lineOf(text: String, offset: Int): Int =
        text.take(offset).count { it == '\n' } + 1

    private fun source(): File {
        val candidates = listOf(
            File("src/main/java/gh/shizkmoon/yawworld/data/location/AndroidLocationSource.kt"),
            File("app/src/main/java/gh/shizkmoon/yawworld/data/location/AndroidLocationSource.kt"),
            File("../app/src/main/java/gh/shizkmoon/yawworld/data/location/AndroidLocationSource.kt"),
        )
        return candidates.firstOrNull { it.isFile }
            ?: error("AndroidLocationSource.kt not found from ${File(".").absolutePath}")
    }

    /** Only code counts; the KDoc is allowed to mention the old value while explaining it. */
    private fun stripComments(text: String): String =
        text.replace(Regex("/\\*[\\s\\S]*?\\*/"), "")
            .replace(Regex("//[^\n]*"), "")

    private companion object {
        const val OFFICIAL_SOURCES_ROOT = ".scratch/jadx-business/sources"

        val INTERVAL_CALL = Regex("""setInterval\(\s*([^)\s]+)\s*\)""")
        val DISALLOWED_KNOBS = Regex("""set(MinTime|FastestInterval|SmallestDisplacement)\(""")
    }
}
