package com.campusrun.client.data.run.upload

import kotlin.math.abs

/**
 * The whole upload of one finished run.
 *
 * Order and failure handling are copied from the business dex:
 *
 * - `RunUploadHelper.OooO0OO` asks for `gmttime` before anything else. A device clock that differs
 *   from the server by more than five minutes is the blocking condition, and the app's own
 *   sentence is shown; a skew of five minutes or less, a failed request, or a null server time
 *   proceeds. (The decompiled `RunUploadHelper$OooO00o.onSuccess` tests
 *   `toMinutes(|Δ|) <= 5` on the clock-message branch; docs/25 §6.1's conclusion is that an
 *   excessive skew is what blocks, and that is the contract implemented here.)
 * - `BaseRunPImpl.uploadObs` gets a ticket, `PUT`s the envelope, then posts `save/record`.
 * - `onError`: code `10304` is a duplicate and counts as success; when the message is exactly
 *   `验证签名失败` the client re-posts `{uuid, originalSign: <signature>}` and gives up on retrying.
 *
 * Every failure carries the real reason: the HTTP status and the server's own sentence, via
 * [UploadFailure] recorded by the gateway. "获取上传凭证失败" alone was what the field incident
 * produced, and it was impossible to tell a 500 from a 403 from a dropped connection. This chain
 * cannot be precise about everything (the two gateway verbs still answer with a value), but it can
 * always say *which step* failed and *what the server said* when it said anything.
 *
 * `rrid` stays `"0"`, the value `RunDataEntity` is constructed with for a device upload.
 */
class RunUploadRepository(
    private val gateway: RunUploadGateway,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    suspend fun upload(input: RunReportInput, rrid: String = PRE_UPLOAD_RRID): UploadResult {
        // A reason from a previous call can never belong to this one.
        UploadTrace.clear()

        val serverTime = runCatching { gateway.serverTimeMillis() }.getOrNull()
        if (serverTime != null) {
            val skewMillis = abs(clock() - serverTime)
            if (skewMillis > CLOCK_TOLERANCE_MILLIS) {
                return UploadResult.Refused(CLOCK_MESSAGE)
            }
        }

        val report = RunReportBuilder.build(input, rrid)

        val ticket = runCatching { gateway.fetchPutTicket(report.objectKey) }.getOrNull()
            ?: return UploadResult.Failed(
                describeStep(TICKET_MESSAGE, UploadTrace.take(UploadTrace.STEP_TICKET)),
            )
        val stored = runCatching { gateway.put(ticket, report.envelopeJson) }.getOrNull() ?: false
        if (!stored) {
            return UploadResult.Failed(
                describeStep(PUT_MESSAGE, UploadTrace.take(UploadTrace.STEP_PUT)),
            )
        }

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
            // `saveRecord` reports every answer it cannot classify as `SaveResult.Failed`; a null
            // here means the call threw past the gateway, which still must not be silent.
            null -> UploadResult.Failed(PARSE_MESSAGE)
        }
    }

    /**
     * `获取上传凭证失败（HTTP 500: boom）` / `轨迹上传失败（HTTP 403）` / the bare step name when the
     * failure carried nothing at all.
     */
    internal fun describeStep(step: String, failure: UploadFailure?): String {
        if (failure == null) return step
        val detail = buildString {
            if (failure.httpStatus > 0) append("HTTP ").append(failure.httpStatus)
            failure.serverMessage?.takeIf { it.isNotBlank() }?.let { message ->
                // The gateway strips its own `HTTP <code>: ` prefix; this is the server's sentence
                // (or the transport's), and the status above is the only place it is printed.
                val cleaned = message.removePrefix("HTTP ${failure.httpStatus}: ").trim()
                if (cleaned.isNotBlank() && cleaned != "HTTP ${failure.httpStatus}") {
                    if (isNotEmpty()) append(": ")
                    append(cleaned.take(MAX_REASON_CHARS))
                }
            }
        }
        return if (detail.isBlank()) step else "$step（$detail）"
    }

    companion object {
        /** The dex's five-minute bound, applied here at millisecond resolution. */
        const val CLOCK_TOLERANCE_MINUTES = 5L

        /** The same bound at full resolution: exactly five minutes is still the success path. */
        const val CLOCK_TOLERANCE_MILLIS = CLOCK_TOLERANCE_MINUTES * 60_000L

        /** The toast the official client shows when the gate trips, verbatim. */
        const val CLOCK_MESSAGE = "请修改为准确的北京时间后再上传"

        /** `RunDataEntity` is constructed with `"0"` as its request id. */
        const val PRE_UPLOAD_RRID = "0"

        const val TICKET_MESSAGE = "获取上传凭证失败"
        const val PUT_MESSAGE = "轨迹上传失败"
        const val PARSE_MESSAGE = "上传结果解析失败"

        /** What the runner sees after the step name; enough to act on, short enough to read. */
        private const val MAX_REASON_CHARS = 60
    }
}
