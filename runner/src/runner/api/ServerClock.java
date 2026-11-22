package runner.api;

import java.util.function.LongSupplier;

/**
 * 官方 {@code core/ServerDate} 的逐字同构：一次 {@code gmttime} 校正把「单调钟 + 墙钟快照 + 偏移」
 * 拼成服务器时间。
 *
 * <pre>
 * ServerDate.OooO0o() = (OooO0O0 == 0 || OooO0OO == 0)
 *     ? System.currentTimeMillis()
 *     : (SystemClock.elapsedRealtime() - OooO0O0) + OooO0OO + OooO0Oo
 * </pre>
 *
 * <p>{@code OooO0O0} = {@link #anchorElapsed}，{@code OooO0OO} = {@link #anchorWall}，
 * {@code OooO0Oo} = {@link #offset}（{@code serverMillis - wallAtSync}，
 * {@code core/ServerDate$aSyncServerDate$1.java:27-38}）。没同步过就退回本机墙钟，那是官方的正常
 * 启动状态，不是错误：{@code gen-run} 拿不到 {@code gmttime} 时写出去的 {@code startTime} 与本机
 * 墙钟推出的值完全相同。
 *
 * <p>两个时钟都可注入，自检用假时钟验证「校准后 {@code startTime} 与 gmttime 同一基准」。
 */
public final class ServerClock {

    private final LongSupplier wall;
    private final LongSupplier elapsedMillis;

    private long anchorElapsed;
    private long anchorWall;
    private long offset;

    public ServerClock() {
        this(System::currentTimeMillis, () -> System.nanoTime() / 1_000_000L);
    }

    public ServerClock(LongSupplier wall, LongSupplier elapsedMillis) {
        this.wall = wall;
        this.elapsedMillis = elapsedMillis;
    }

    /** {@code OooO0O0 != 0 && OooO0OO != 0}：两个锚点都记下了才算同步过。 */
    public boolean synced() {
        return anchorElapsed != 0L && anchorWall != 0L;
    }

    /** 当前服务器时间（毫秒）。未同步时是 {@code System.currentTimeMillis()}，与官方退回分支相同。 */
    public long now() {
        if (!synced()) {
            return wall.getAsLong();
        }
        return (elapsedMillis.getAsLong() - anchorElapsed) + anchorWall + offset;
    }

    /**
     * 用一次 {@code gmttime} 的返回值重设锚点，顺序与官方回调一致：先取两个快照，再算偏移。
     *
     * <p>不做 RTT 补偿（官方也没有），偏移量里含一次往返时延，量级几百毫秒。
     */
    public void sync(long serverMillis) {
        anchorElapsed = elapsedMillis.getAsLong();
        anchorWall = wall.getAsLong();
        offset = serverMillis - anchorWall;
    }
}
