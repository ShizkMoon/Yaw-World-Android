package gh.shizkmoon.yawworld.data.runarea

import gh.shizkmoon.yawworld.data.geo.GeoPoint
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The run pages' shared in-process board of the latest live checkpoint answer.
 *
 * The live run page and the simulator both paint the server's checkpoint points, and before
 * this board each asked the server on its own: two entries into the app spent two of the three
 * point requests the five-minute throttle allows, for two different sets of points. The board
 * hands the second page the first page's answer instead (2026-12-06 用户口径：跑步页请求到的
 * 打卡点由模拟页继承).
 *
 * **Memory only, deliberately not disk.** The stored set is one draw from the school's point
 * pool — five rows out of a pool nobody has counted — so persisting it would trade a fresh draw
 * for a partial one and age it past its usefulness. The disk cache keeps the campus's standing
 * configuration (fence, policy) and stays the only durable layer (2026-12-06 用户口径：打卡点
 * 不进磁盘缓存；一次请求只覆盖点池一角).
 *
 * **The live run page writes, everyone reads.** A real record's checkpoints deserve the answer
 * the run itself fetched, so the run page refreshes the board on every successful chain; the
 * simulator only writes here when it had to ask on its own (it entered the app first), so its
 * own next entry can still skip a request. Nobody "owns" freshness here: a reader decides from
 * [Entry.requestedAtMillis] whether the answer still suits it — the 实跑 page refreshes
 * unconditionally before it starts, and the simulator's own threshold is its business, not the
 * board's.
 *
 * The entry carries the whole [RunZoneData] rather than the bare points list: a reader that
 * paints from the board needs the fence and the policy just as much, and reassembling them from
 * the disk cache would let a stale fence travel with fresh points. It also carries the anchor
 * the request was made with, which is where the runner stood when the points arrived — the
 * simulator's start-pin prefill reads it rather than asking the locator again.
 */
class CheckpointBoard {

    /** One campus answer with who asked, when, and from where. */
    data class Entry(
        val data: RunZoneData,
        /** The school digest the answer was loaded under; blank when there was no session. */
        val schoolDigest: String,
        /** `nowMillis()` when the chain answered. */
        val requestedAtMillis: Long,
        /** The GCJ-02 fix the request anchored on; null when the chain fell back to the centroid. */
        val anchor: GeoPoint?,
    )

    private val _entry = MutableStateFlow<Entry?>(null)

    /** The latest live answer, or null when this process has never had one. */
    val entry: StateFlow<Entry?> = _entry.asStateFlow()

    /** The latest answer for [digest] (blank digest matches only a blank board digest). */
    fun entryFor(digest: String): Entry? = _entry.value?.takeIf { it.schoolDigest == digest }

    /** Publishes [data] as the campus's latest answer. Any older entry is replaced. */
    fun publish(data: RunZoneData, schoolDigest: String, requestedAtMillis: Long, anchor: GeoPoint?) {
        _entry.value = Entry(data, schoolDigest, requestedAtMillis, anchor)
    }

    /** Drops the board. Only sign-out calls this: a memory-only board dies with the process. */
    fun clear() {
        _entry.value = null
    }
}
