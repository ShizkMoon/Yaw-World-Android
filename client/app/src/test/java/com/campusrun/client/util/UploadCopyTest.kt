package com.campusrun.client.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P0-1: four screens described uploads in four different words, and three of them were false in
 * Live builds. These assertions are the pin: if the wording moves, it moves here once.
 */
class UploadCopyTest {
    @Test
    fun theHistorySummaryIsChannelAware() {
        assertEquals("本机记录 · 已上传的可在课程里查到", UploadCopy.historySummary(isLive = true))
        assertEquals("只留在这台设备上 · 本地演示，不会上传", UploadCopy.historySummary(isLive = false))
    }

    @Test
    fun theProfileRowAndAboutFooterAreChannelAware() {
        assertEquals("已上传的可在课程里查到", UploadCopy.historyRowSubtitle(isLive = true))
        assertEquals("本地演示，不会上传", UploadCopy.historyRowSubtitle(isLive = false))
        assertEquals("已按官方链路上传，失败会自动重试", UploadCopy.aboutFooter(isLive = true))
        assertEquals("本地演示，不会上传", UploadCopy.aboutFooter(isLive = false))
    }

    /**
     * The FINISHED panel is a fixed 360×740 column; a status that wraps costs the 16 dp gap above
     * the nav bar. Every status line has to fit in [UploadCopy.MAX_STATUS_CHARS] on one line.
     */
    @Test
    fun everyFinishedStatusLineFitsOnOneLine() {
        val statuses = listOf(
            UploadCopy.STATUS_NO_TRACK,
            UploadCopy.STATUS_LOCAL_ONLY,
            UploadCopy.STATUS_PENDING,
            UploadCopy.STATUS_UPLOADED,
            UploadCopy.STATUS_FAILED,
        )
        statuses.forEach { status ->
            assertTrue(
                "「$status」 is ${status.length} chars, over ${UploadCopy.MAX_STATUS_CHARS}",
                status.length <= UploadCopy.MAX_STATUS_CHARS,
            )
            assertFalse("「$status」 must not carry a newline", status.contains('\n'))
        }
    }

    @Test
    fun eachFinishedStatusSaysWhatActuallyHappened() {
        // The old line in a demo build: 待上传（会自动重试）, for a queue that does not exist.
        assertEquals("本次无轨迹·未上传", UploadCopy.STATUS_NO_TRACK)
        assertEquals("已存本机·未上传", UploadCopy.STATUS_LOCAL_ONLY)
        assertEquals("待上传·自动重试", UploadCopy.STATUS_PENDING)
        assertEquals("已上传", UploadCopy.STATUS_UPLOADED)
        assertEquals("上传失败·点击重试", UploadCopy.STATUS_FAILED)

        assertTrue(UploadCopy.STATUS_NO_TRACK.endsWith("未上传"))
        assertTrue(UploadCopy.STATUS_LOCAL_ONLY.endsWith("未上传"))
        assertFalse(UploadCopy.STATUS_LOCAL_ONLY.contains("重试"))
        assertFalse(UploadCopy.STATUS_PENDING.contains("（"))
    }

    /** The coordinator's rule table, row by row, for the FINISHED panel and the pill alike. */
    @Test
    fun theHistoryPillFollowsTheSameFiveRulesAsTheFinishedPanel() {
        // 3. live + UPLOADED
        assertEquals("已上传", pill(isLive = true, uploaded = true))
        // 4. live + PENDING (not exhausted)
        assertEquals("待上传", pill(isLive = true))
        // 5. live + REFUSED
        assertEquals("上传失败", pill(isLive = true, refused = true))
        // 2. demo (samples present) never gets a server state
        assertEquals("未上传", pill(isLive = false))
        assertEquals("未上传", pill(isLive = false, uploaded = true))
        assertEquals("未上传", pill(isLive = false, refused = true))
        // 1. empty samples never gets a server state, in either build
        assertEquals("未上传", pill(isLive = true, hasSamples = false))
        assertEquals("未上传", pill(isLive = true, hasSamples = false, uploaded = true))
    }

    /** Demo records and empty tracks are never labelled as waiting on a queue that is not there. */
    @Test
    fun thePillNeverClaimsAQueueThatDoesNotExist() {
        listOf(
            pill(isLive = false),
            pill(isLive = true, hasSamples = false),
        ).forEach { text ->
            assertFalse(text, text.contains("待"))
        }
    }

    private fun pill(
        isLive: Boolean = true,
        hasSamples: Boolean = true,
        uploaded: Boolean = false,
        refused: Boolean = false,
    ) = UploadCopy.runPill(
        isLive = isLive,
        hasSamples = hasSamples,
        uploaded = uploaded,
        refused = refused,
    )

    /** The claim the review flagged: an unconditional "nothing is uploaded" shown in Live builds. */
    @Test
    fun onlyTheDemoWording() {
        assertTrue(UploadCopy.historySummary(isLive = false).contains("不会上传"))
        assertFalse(UploadCopy.historySummary(isLive = true).contains("不会上传"))
        assertFalse(UploadCopy.aboutFooter(isLive = true).contains("不会上传"))
        assertFalse(UploadCopy.historyRowSubtitle(isLive = true).contains("本机"))
    }
}
