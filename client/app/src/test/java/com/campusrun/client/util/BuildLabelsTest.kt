package com.campusrun.client.util

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 关于 is the only place the build names itself.
 *
 * The version and the build type are two axes and stay two words; the four-part footer string
 * ("校园跑 0.2.0 · debug · Live 接口") that used to sit under 我的 is gone, and the same words must
 * not creep back onto a working page.
 */
class BuildLabelsTest {
    @Test
    fun debugSuffixIsStrippedFromTheVersion() {
        assertEquals("0.2.0", BuildLabels.version("0.2.0-live-debug"))
        assertEquals("0.2.0", BuildLabels.version("0.2.0-debug"))
    }

    @Test
    fun releaseVersionIsUnchanged() {
        assertEquals("0.2.0", BuildLabels.version("0.2.0"))
    }

    @Test
    fun buildTypeIsItsOwnWord() {
        assertEquals("debug", BuildLabels.buildType(isDebug = true))
        assertEquals("release", BuildLabels.buildType(isDebug = false))
        assertFalse(BuildLabels.version("0.2.0-live-debug").contains("debug"))
    }

    @Test
    fun theChannelsAreTheTwoEndpointsTheAppCanTalkTo() {
        assertEquals("Live 接口", BuildLabels.CHANNEL_LIVE)
        assertEquals("本地演示", BuildLabels.CHANNEL_DEMO)
        assertFalse("the channel is not a run mode", BuildLabels.CHANNEL_LIVE.contains("定点跑"))
        assertFalse(BuildLabels.CHANNEL_DEMO.contains("定点跑"))
    }

    /**
     * The source-level half of C4: no page may print product name + version + build + channel as
     * one line again. 关于 shows the version, the build type and the channel as separate fields.
     */
    @Test
    fun noPagePrintsTheOldFourPartFooter() {
        val profile = profileSource() ?: return
        val text = profile.readText()
        assertFalse("BuildLabels.footer() must not come back", text.contains("BuildLabels.footer("))
        assertFalse(
            "the runner's page must not print the product name anywhere",
            text.contains("BuildLabels.APP_TITLE"),
        )
    }

    private fun profileSource(): File? {
        val roots = listOf(
            File("src/main/java/com/campusrun/client/ui/profile/ProfileScreen.kt"),
            File("app/src/main/java/com/campusrun/client/ui/profile/ProfileScreen.kt"),
            File("../app/src/main/java/com/campusrun/client/ui/profile/ProfileScreen.kt"),
        )
        return roots.firstOrNull { it.isFile }
    }
}
