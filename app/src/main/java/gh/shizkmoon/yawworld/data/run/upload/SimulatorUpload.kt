package gh.shizkmoon.yawworld.data.run.upload

import gh.shizkmoon.yawworld.data.run.track.SavedRun
import java.util.UUID
import kotlinx.coroutines.CancellationException

/**
 * 一次性的上传调用：把内存里的 [SavedRun] 变成一次 `save/record` 尝试。
 *
 * 模拟记录是「用之即弃」的：历史页与学期进度读的是服务端接口，服务端自己留着副本，所以这条
 * 记录不落盘、不排队，重试就是页面里的一个循环——页面关掉，这次生成就作废，再点一次生成即可。
 * 实跑记录走 [RunUploadQueue]，那些轨迹丢了本地就没有副本。
 *
 * 每次 [send] 都现铸一个 `uuid`：服务端按 `uuid` 去重，同一次重试链必须复用同一个键，而不同
 * 一次生成必须是新键。重试复用同一个 `uuid` 由调用方决定（同一个 [SavedRun] 重复进 [send] 会
 * 得到新键，所以调用方每次重试都传同一个已带快照的 [SavedRun]）。
 */
class SimulatorUpload(
    private val uploader: RunUploader,
    /** 包体签的体重与性别，与队列同一来源（`user/info` 的缓存），失败退回 dex 的 67/54 kg。 */
    private val profileFor: suspend (UploadContext) -> RunnerProfile? = { null },
    /** `SportRecord.address`：轨迹起点的逆地理，取不到就是空串，与官方的失败态相同。 */
    private val addressFor: suspend (SavedRun) -> String = { "" },
    private val uuid: () -> String = { UUID.randomUUID().toString() },
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /**
     * The run with its upload snapshot minted (the server's dedup key plus the rule values the
     * packet signs). Null when there is nothing to send: no samples.
     *
     * Called once per generation and kept in memory; every retry reuses it, which is what makes the
     * second attempt the *same* record to the server rather than a new one.
     */
    fun prepared(run: SavedRun, context: UploadContext): SavedRun? {
        if (run.samples.isEmpty()) return null
        if (run.upload != null) return run
        // 铸造在门里：与队列同一条路径（`SavedRunPackets` → `NativeCore.savedRunPacket`）。
        val packet = SavedRunPackets.build(run, context, RunUploadRepository.PRE_UPLOAD_RRID, uuid(), clock())
            ?: return null
        return run.copy(upload = packet.mintedSnapshot ?: return null)
    }

    /**
     * Send [run] once. A run whose snapshot was already minted (a retry) reuses it, so the
     * server's `uuid` dedup applies to every attempt of the same generation.
     */
    suspend fun send(run: SavedRun, context: UploadContext): UploadResult {
        val prepared = prepared(run, context) ?: return UploadResult.NotSent
        val snapshot = prepared.upload ?: return UploadResult.NotSent
        // 权重、性别、逆地理的失败都不是错：官方在同样的失败下照发（回退 67/54 kg、空地址）。
        val profile = try {
            profileFor(context)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        val address = try {
            addressFor(prepared)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            ""
        }
        val runToSend = prepared
        val packet = SavedRunPackets.build(
            runToSend,
            context,
            RunUploadRepository.PRE_UPLOAD_RRID,
            snapshot.uuid,
            clock(),
            weightKg = profile?.weightKg ?: 0.0,
            male = profile?.male == true,
            address = address,
        ) ?: return UploadResult.Failed("上传包体构建失败：core 不可用或输入被拒")
        return uploader.upload(packet.report)
    }
}
