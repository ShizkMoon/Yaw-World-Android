package gh.shizkmoon.yawworld.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P0-1: four screens described uploads in four different words, and three of them were false in
 * Live builds. These assertions are the pin: if the wording moves, it moves here once.
 */
class UploadCopyTest {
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
}
