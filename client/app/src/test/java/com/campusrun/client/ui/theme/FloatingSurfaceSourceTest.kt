package com.campusrun.client.ui.theme

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The floating-layer rule: every element that sits above the page (the navigation capsule, the map
 * card, the console panel, the teacher bar, the profile cards, the pill, the status strip) takes its
 * container colour from one token.
 *
 * The hazard this pins is not one wrong colour, it is two right ones: a card on `surfaceContainer`
 * beside a panel on `surfaceContainerHigh` is a difference nobody chose, and it reads as a seam.
 * The rule is about which token a file reads, so it is checked at the source level, the same way
 * `RunScreenSourceTest` pins the console's geometry.
 */
class FloatingSurfaceSourceTest {

    @Test
    fun theTokenIsOneColourAndItIsTheRaisedContainer() {
        val colors = code("theme/Colors.kt")
        assertTrue(
            "the token must be defined as a ColorScheme extension",
            colors.contains("val ColorScheme.floatingSurface: Color"),
        )
        assertTrue(
            "every floating layer sits on surfaceContainerHigh",
            colors.contains("get() = surfaceContainerHigh"),
        )
    }

    @Test
    fun everyFloatingLayerReadsTheToken() {
        mapOf(
            "CampusRunApp.kt" to "the navigation capsule",
            "run/RunScreen.kt" to "the map card and the console panel",
            "profile/ProfileScreen.kt" to "the profile cards",
            "teacher/TeacherScreen.kt" to "the binding bar and its notices",
            "components/StateViews.kt" to "the demo notice",
            "run/components/RunStatus.kt" to "the floating status strip",
            "run/components/RunPill.kt" to "the state pill",
        ).forEach { (path, what) ->
            assertTrue(
                "$what must take its colour from floatingSurface",
                code(path).contains("colorScheme.floatingSurface"),
            )
        }
    }

    /**
     * The map is a card on the page now, not a picture cropped to a radius: a Surface that carries
     * the skin's shadow and clips its own content. A `clip` on a Box paints the same silhouette
     * with nothing behind it, which is what made the map read as a hole in the page.
     */
    @Test
    fun theMapCardIsASurfaceCarryingTheSkinShadow() {
        val screen = code("run/RunScreen.kt")
        assertFalse(
            "a clipped Box paints no shadow",
            screen.contains(".clip(RoundedCornerShape(style.mapCornerRadius))"),
        )
        val beforeTheTag = screen.substringBefore("testTag(\"campus_map\")").takeLast(200)
        val afterTheTag = screen
            .substringAfter("testTag(\"campus_map\")")
            .substringBefore("RunMapView(")
        assertTrue("the map is a Surface", beforeTheTag.contains("Surface("))
        assertTrue(
            "its radius is the skin's map radius",
            afterTheTag.contains("shape = RoundedCornerShape(style.mapCornerRadius)"),
        )
        assertTrue(
            "its shadow is the skin's card shadow",
            afterTheTag.contains("shadowElevation = style.cardShadow"),
        )
    }

    /**
     * One filled button, one shape rule: the skin's `buttonShape`, read inside `CampusPrimaryButton`
     * and nowhere else. A raw `Button(` at a call site is how the login page and the dialog drifted
     * to M3's full capsule while the OEM skin asked for something else.
     */
    @Test
    fun everyPrimaryButtonTakesTheSkinShape() {
        val button = code("components/Common.kt")
        assertTrue("the shared button exists", button.contains("fun CampusPrimaryButton("))
        assertTrue(
            "it defaults to the skin's button shape",
            button.contains("shape: Shape = LocalCampusStyle.current.buttonShape"),
        )
        // `TextButton(` and `OutlinedButton(` are different controls and keep M3's shape: only a
        // bare `Button(` is the filled action this test owns.
        val bareButton = Regex("(?<![A-Za-z])Button\\(")
        listOf(
            "auth/LoginScreen.kt",
            "teacher/TeacherScreen.kt",
            "profile/ProfileScreen.kt",
            "components/StateViews.kt",
            "run/components/RunDialogs.kt",
        ).forEach { path ->
            val source = code(path)
            assertTrue("$path must use CampusPrimaryButton", source.contains("CampusPrimaryButton("))
            assertFalse(
                "$path must not build a filled Button of its own",
                bareButton.containsMatchIn(source),
            )
        }
    }

    /** The opened file, with `//` and `/* … */` comments dropped so a ban only sees code. */
    private fun code(relative: String): String {
        val roots = listOf(
            File("src/main/java/com/campusrun/client/ui"),
            File("app/src/main/java/com/campusrun/client/ui"),
            File("../app/src/main/java/com/campusrun/client/ui"),
        )
        val file = roots.map { File(it, relative) }.firstOrNull { it.isFile }
        assertTrue("$relative must be readable from the test's working directory", file != null)
        return stripComments(file!!.readText())
    }

    private fun stripComments(text: String): String {
        val out = StringBuilder()
        var inBlock = false
        text.lineSequence().forEach { line ->
            val trimmed = line.trim()
            when {
                inBlock -> if (trimmed.contains("*/")) inBlock = false
                trimmed.startsWith("/*") -> if (!trimmed.contains("*/")) inBlock = true
                else -> out.appendLine(line.substringBefore("//"))
            }
        }
        return out.toString()
    }
}
