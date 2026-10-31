package com.campusrun.client.ui.map

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * B: the map is part of the Compose tree, and its overlay only repaints when it should.
 *
 * Both rules are structural because both failures are invisible in a screenshot: a SurfaceView
 * keeps its own layer and simply does not fade with the page, and a Canvas whose draw lambda is
 * rebuilt every composition looks identical — it just burns a full-size repaint once a second.
 */
class RunMapViewSourceTest {

    private fun code(): String = stripComments(sourceFile().readText())

    /**
     * The renderer switch is a BuildConfig field, not a system property.
     *
     * An earlier version read `System.getProperty("campusrun.map.texture")`, which can never be set
     * on Android: `adb shell setprop` writes `android.os.SystemProperties`, a different table from
     * the ART property table `System.getProperty` reads, and no `-D` can be injected into an app's
     * process. The flag was dead code that read as a test hook.
     */
    @Test
    fun theMapDefaultsToTextureModeAndKeepsTheDowngrade() {
        val code = code()
        assertTrue(
            "textureMode must default to true: a SurfaceView does not fade with the page",
            code.contains("BuildConfig.MAP_TEXTURE_MODE"),
        )
        assertFalse(
            "System.getProperty cannot be set on Android; the hook would be dead code",
            code.contains("System.getProperty"),
        )
        val build = File("app/build.gradle.kts").takeIf { it.exists() }
            ?: File("../app/build.gradle.kts")
        assertTrue("app/build.gradle.kts not found", build.exists())
        assertTrue(
            "the flag must be declared in build.gradle.kts, defaulting to texture mode",
            build.readText().contains("buildConfigField(\"boolean\", \"MAP_TEXTURE_MODE\", \"true\")"),
        )
        assertTrue(
            "the flag reaches MapLibreMapOptions",
            code.contains(".textureMode("),
        )
    }

    @Test
    fun theCheckpointCanvasRepaintsWithoutRecomposingEverySecond() {
        val code = code()
        assertTrue(
            "the draw lambda is remembered so the 1 Hz timer cannot invalidate it",
            code.contains("val onDraw: DrawScope.() -> Unit = remember("),
        )
        assertTrue("the draw lambda is what Canvas receives", code.contains("onDraw = onDraw"))
        assertFalse(
            "a per-composition draw lambda repaints the whole overlay every second",
            code.contains("Canvas(modifier = Modifier.fillMaxSize()) {"),
        )
    }

    @Test
    fun theOpenStreetMapCreditStaysOnScreen() {
        val code = code()
        assertTrue(code.contains("OfflineMapStyle.ATTRIBUTION"))
        assertTrue("the credit is a small pill, not a full-width bar", code.contains("BottomEnd"))
        assertFalse("labelSmall is dense-list material; the map credit is labelMedium", code.contains("labelSmall"))
    }

    private fun sourceFile(): File {
        val roots = listOf(
            File("src/main/java/com/campusrun/client/ui/map/RunMapView.kt"),
            File("app/src/main/java/com/campusrun/client/ui/map/RunMapView.kt"),
        )
        return roots.firstOrNull { it.exists() }
            ?: error("RunMapView.kt not found from ${File(".").absolutePath}")
    }

    private fun stripComments(text: String): String {
        val out = StringBuilder()
        var inBlock = false
        text.lineSequence().forEach { line ->
            val trimmed = line.trim()
            when {
                inBlock -> if (trimmed.contains("*/")) inBlock = false
                trimmed.startsWith("/*") -> if (!trimmed.contains("*/")) inBlock = true
                trimmed.startsWith("//") || trimmed.startsWith("*") -> Unit
                else -> out.appendLine(line)
            }
        }
        return out.toString()
    }
}
