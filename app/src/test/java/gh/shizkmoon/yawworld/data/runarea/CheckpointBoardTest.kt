package gh.shizkmoon.yawworld.data.runarea

import gh.shizkmoon.yawworld.data.geo.CoordinateSystem
import gh.shizkmoon.yawworld.data.geo.GeoPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The process-wide board the run pages share the latest live checkpoint answer through.
 *
 * Nothing here touches disk or clocks: what the board does is hold one campus's answer, hand it
 * to a matching digest, and refuse a foreign one — the whole inheritance contract in three tests.
 */
class CheckpointBoardTest {

    private fun data(name: String = "东湖校区") = RunZoneData(
        zone = CampusZone(
            id = 1,
            name = name,
            boundary = listOf(
                GeoPoint(30.0, 120.0, CoordinateSystem.GCJ02),
                GeoPoint(30.0, 120.01, CoordinateSystem.GCJ02),
                GeoPoint(30.01, 120.01, CoordinateSystem.GCJ02),
            ),
        ),
        checkpoints = emptyList(),
    )

    private val anchor = GeoPoint(30.005, 120.005, CoordinateSystem.GCJ02)

    @Test
    fun `a published answer is readable by its own digest`() {
        val board = CheckpointBoard()
        board.publish(data(), schoolDigest = "abc", requestedAtMillis = 1_000L, anchor = anchor)

        val entry = board.entryFor("abc")!!
        assertEquals("abc", entry.schoolDigest)
        assertEquals(1_000L, entry.requestedAtMillis)
        assertEquals(anchor, entry.anchor)
        assertEquals("东湖校区", entry.data.zone?.name)
    }

    @Test
    fun `a foreign digest reads nothing`() {
        val board = CheckpointBoard()
        board.publish(data(), schoolDigest = "abc", requestedAtMillis = 1_000L, anchor = null)

        assertNull(board.entryFor("other"))
        // The blank digest is its own key: no session, no match with a real one.
        assertNull(board.entryFor(""))
    }

    @Test
    fun `a new publish replaces the old answer`() {
        val board = CheckpointBoard()
        board.publish(data(name = "旧"), schoolDigest = "abc", requestedAtMillis = 1L, anchor = null)
        board.publish(data(name = "新"), schoolDigest = "abc", requestedAtMillis = 2L, anchor = anchor)

        val entry = board.entryFor("abc")!!
        assertEquals("新", entry.data.zone?.name)
        assertEquals(2L, entry.requestedAtMillis)
    }

    @Test
    fun `an empty board reads null and clear empties it`() {
        val board = CheckpointBoard()
        assertNull(board.entryFor("abc"))

        board.publish(data(), schoolDigest = "abc", requestedAtMillis = 1L, anchor = null)
        board.clear()
        assertNull(board.entryFor("abc"))
    }
}
