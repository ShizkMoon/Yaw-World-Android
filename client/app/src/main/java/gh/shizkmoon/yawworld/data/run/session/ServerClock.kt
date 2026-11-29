package gh.shizkmoon.yawworld.data.run.session

import android.os.SystemClock

/**
 * 官方 `ServerDate.OooO0o()` 的逐字同构：以一次 `gmttime` 校正把「单调钟 + 墙钟快照 + 偏移」
 * 拼成服务器时间。
 *
 * ```
 * ServerDate.OooO0o() = (OooO0O0 == 0 || OooO0OO == 0)
 *     ? System.currentTimeMillis()
 *     : (SystemClock.elapsedRealtime() - OooO0O0) + OooO0OO + OooO0Oo
 * ```
 *
 * 三个静态字段与这里的三个成员一一对应：`OooO0O0` = [anchorElapsed]，`OooO0OO` = [anchorWall]，
 * `OooO0Oo` = [offset]（`serverMillis - wallAtSync`，见 `ServerDate$aSyncServerDate$1`）。
 *
 * 语义要点：
 * - **没同步过就退回手机墙钟**（两个锚点任一为 0）；这是官方的正常启动状态，不是错误。
 * - 同步之后，时间随 `elapsedRealtime` 前进，因此手机墙钟被用户/网络改掉不会影响本钟；
 *   同步那一刻的墙钟与服务器的差值全部落在 [offset] 里。
 * - 官方这两个静态字段**不持久化**，这里也不持久化：进程重建后回到「未同步」，等下一次
 *   `gmttime` 再校正。
 *
 * 不线程安全，与 `ServerDate` 相同：只在主线程调用。
 */
class ServerClock(
    private val wall: () -> Long = System::currentTimeMillis,
    private val elapsed: () -> Long = SystemClock::elapsedRealtime,
) {
    private var anchorElapsed = 0L
    private var anchorWall = 0L
    private var offset = 0L

    /** `OooO0O0 == 0 || OooO0OO == 0`：两个锚点任一缺失即视为未同步。 */
    private val synced: Boolean get() = anchorElapsed != 0L && anchorWall != 0L

    /** 当前服务器时间（毫秒）。未同步时是 [wall]，与官方退回 `System.currentTimeMillis()` 相同。 */
    fun now(): Long = if (!synced) wall() else (elapsed() - anchorElapsed) + anchorWall + offset

    /**
     * 用一次 `gmttime` 的返回值重设锚点。
     *
     * 顺序与官方回调一致：先取 `elapsedRealtime` 与 `currentTimeMillis` 两个快照，再算偏移
     * （`ServerDate$aSyncServerDate$1` 的 `onSuccess`）。
     */
    fun sync(serverMillis: Long) {
        anchorElapsed = elapsed()
        anchorWall = wall()
        offset = serverMillis - anchorWall
    }
}
