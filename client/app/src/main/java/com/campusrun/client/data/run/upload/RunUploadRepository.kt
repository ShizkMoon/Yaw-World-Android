package com.campusrun.client.data.run.upload

import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * The whole upload of one finished run.
 *
 * Order and failure handling are copied from the business dex:
 *
 * - `RunUploadHelper.OooO0OO` asks for `gmttime` before anything else. A successful answer whose
 *   device clock differs by up to 5 minutes (`TimeUnit.MILLISECONDS.toMinutes(Δ) <= 5`) blocks the
 *   upload with the app's own sentence; a failed request, or a null server time, proceeds.
 * - `BaseRunPImpl.uploadObs` gets a ticket, `PUT`s the envelope, then posts `save/record`.
 * - `onError`: code `10304` is a duplicate and counts as success; when the message is exactly
 *   `验证签名失败` the client re-posts `{uuid, originalSign: <signature>}` and gives up on retrying.
 *
 * `rrid` stays `"0"`, the value `RunDataEntity` is constructed with for a device upload.
 */
class RunUploadRepository(
    private val gateway: RunUploadGateway,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    suspend fun upload(input: RunReportInput, rrid: String = PRE_UPLOAD_RRID): UploadResult {
        val serverTime = runCatching { gateway.serverTimeMillis() }.getOrNull()
        if (serverTime != null) {
            val skewMinutes = TimeUnit.MILLISECONDS.toMinutes(abs(clock() - serverTime))
            if (skewMinutes <= CLOCK_TOLERANCE_MINUTES) {
                return UploadResult.Refused(CLOCK_MESSAGE)
            }
        }

        val report = RunReportBuilder.build(input, rrid)

        val ticket = runCatching { gateway.fetchPutTicket(report.objectKey) }.getOrNull()
            ?: return UploadResult.Failed("获取上传凭证失败")
        val stored = runCatching { gateway.put(ticket, report.envelopeJson) }.getOrNull() ?: false
        if (!stored) return UploadResult.Failed("轨迹上传失败")

        return when (val saved = runCatching { gateway.saveRecord(report.bodyJson) }.getOrNull()) {
            SaveResult.Accepted -> UploadResult.Uploaded()
            SaveResult.AlreadyRecorded -> UploadResult.Uploaded(duplicate = true)
            is SaveResult.SignatureRejected -> {
                // The dex submits the salted signature as `originalSign` and stops there.
                runCatching { gateway.submitOriginalSign(input.uuid, report.signature) }
                UploadResult.Refused(SaveResult.SignatureRejected.MESSAGE)
            }
            is SaveResult.Refused -> UploadResult.Refused(saved.message)
            is SaveResult.Failed -> UploadResult.Failed(saved.reason)
            null -> UploadResult.Failed("上传结果解析失败")
        }
    }

    companion object {
        /** `RunUploadHelper$OooO00o.onSuccess` compares `toMinutes(|Δ|)` against this. */
        const val CLOCK_TOLERANCE_MINUTES = 5L

        /** The toast the official client shows when the gate trips, verbatim. */
        const val CLOCK_MESSAGE = "请修改为准确的北京时间后再上传"

        /** `RunDataEntity` is constructed with `"0"` as its request id. */
        const val PRE_UPLOAD_RRID = "0"
    }
}
