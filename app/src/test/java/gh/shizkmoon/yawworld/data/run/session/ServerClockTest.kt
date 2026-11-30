package gh.shizkmoon.yawworld.data.run.session

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * [ServerClock] 必须与官方 `ServerDate.OooO0o()` 逐字同构：
 *
 * ```
 * (OooO0O0 == 0 || OooO0OO == 0) ? System.currentTimeMillis()
 *     : (SystemClock.elapsedRealtime() - OooO0O0) + OooO0OO + OooO0Oo
 * ```
 *
 * 三个断言对应三种状态：没同步、刚同步、同步后单调钟前进。
 */
class ServerClockTest {
    private var wall = 1_792_000_000_123L
    private var elapsed = 5_000_000L

    private fun clock() = ServerClock(wall = { wall }, elapsed = { elapsed })

    /** `OooO0O0 == 0 || OooO0OO == 0` → `System.currentTimeMillis()`：没同步过就是手机墙钟。 */
    @Test
    fun beforeSyncNowIsThePhoneWallClock() {
        val clock = clock()

        assertEquals(wall, clock.now())

        // 手机墙钟动了，未同步的钟跟着动——它读的就是 wall()。
        wall += 60_000L
        assertEquals(wall, clock.now())
    }

    /** 同步那一刻 `now()` 必须恰好等于服务器值：偏移把手机钟的误差全部吃掉。 */
    @Test
    fun afterSyncNowIsExactlyTheServerValue() {
        val clock = clock()
        val server = wall + 3_600_000L

        clock.sync(server)

        assertEquals(server, clock.now())
    }

    /** 同步后时间随 `elapsedRealtime` 前进，手机墙钟被改也不影响。 */
    @Test
    fun afterSyncNowAdvancesWithTheMonotonicClockOnly() {
        val clock = clock()
        val server = wall + 3_600_000L
        clock.sync(server)

        elapsed += 5_000L
        // 用户在这 5 秒里把手机时间调慢了 10 分钟：服务器钟不该跟着退。
        wall -= 600_000L

        assertEquals(server + 5_000L, clock.now())
    }
}
