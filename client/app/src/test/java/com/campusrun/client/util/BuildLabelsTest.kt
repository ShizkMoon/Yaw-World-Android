package com.campusrun.client.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The footer used to read "0.2.0-live-debug", which looked like one build rather than two axes. */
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
    fun debugBuildAndLiveModeAreBothSpelledOutSeparately() {
        val debugDemo = BuildLabels.footer("0.2.0-live-debug", isDebug = true, isLive = false)
        val debugLive = BuildLabels.footer("0.2.0-live-debug", isDebug = true, isLive = true)
        val releaseLive = BuildLabels.footer("0.2.0-live", isDebug = false, isLive = true)

        assertEquals("校园跑 0.2.0 · debug · 本地演示 · 轨迹只保存在本机", debugDemo)
        assertEquals("校园跑 0.2.0 · debug · Live 接口 · 轨迹只保存在本机", debugLive)
        assertEquals("校园跑 0.2.0 · release · Live 接口 · 轨迹只保存在本机", releaseLive)

        // The exact string the smoke report complained about must not appear anywhere.
        assertFalse(debugDemo.contains("0.2.0-live-debug"))
        assertFalse(debugLive.contains("0.2.0-live-debug"))
    }

    /**
     * P3 (run-start e2e, 2026-10-30): the header said "定点跑 · 第三方客户端" while the run screen
     * said "校园跑". The server only issues `policy=0/1`, so the header claimed a run mode this
     * backend never serves.
     */
    @Test
    fun theAppHeaderNoLongerAdvertisesFixedDestinationRuns() {
        assertFalse(
            "header still advertises 定点跑: ${BuildLabels.APP_SUBTITLE}",
            BuildLabels.APP_SUBTITLE.contains("定点跑"),
        )
        assertTrue(BuildLabels.APP_SUBTITLE.startsWith("校园跑"))
        // "顺序跑" would be the mirror-image claim: the mode is the server's to pick per round.
        assertFalse(BuildLabels.APP_SUBTITLE.contains("顺序跑"))
        assertFalse(
            "footer still advertises 定点跑",
            BuildLabels.footer("0.2.0-live", isDebug = false, isLive = true).contains("定点跑"),
        )
    }
}
