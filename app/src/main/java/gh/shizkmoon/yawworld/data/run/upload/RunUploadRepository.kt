package gh.shizkmoon.yawworld.data.run.upload

import gh.shizkmoon.yawworld.data.api.ErrorMessages
import gh.shizkmoon.yawworld.data.diagnostics.LogCollector
import com.google.gson.JsonParser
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
 *   `toMinutes(|Δ|) <= 5` on the clock-message branch; `.agents/knowledge/run-session-contract.md` §6.1's conclusion is that an
 *   excessive skew is what blocks, and that is the contract implemented here.)
 * - `BaseRunPImpl.uploadObs` gets a ticket, `PUT`s the envelope, then posts `save/record`.
 * - `onError`: code `10304` is a duplicate and counts as success; when the message is exactly
 *   `验证签名失败` the client re-posts `{uuid, originalSign: <signature>}` and gives up on retrying.
 *
 * A refusal is not one kind of thing. The server's `-10000` catch-all ends with 请稍后继续上传 and is
 * reported as [UploadResult.Refused.retryable] so the queue keeps trying; a business refusal that
 * will not change stays terminal.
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
                return UploadResult.Refused(CLOCK_MESSAGE, subject = SUBJECT_CLOCK)
            }
        }

        // The packet comes from core, and core alone. No engine, no upload — the same rule the
        // run session applies (`RunSessionController`: 判定引擎不可用就不起跑). The old Kotlin
        // fallback (`buildInKotlin`) is gone: a second implementation of the same wire format is
        // how packets drift, and a failed build must be a visible failure, not a silent engine
        // switch.
        val report = RunReportBuilder.build(input, rrid)
        if (report == null) {
            trace("build ok=false reason=core-unavailable")
            return UploadResult.Failed(BUILD_UNAVAILABLE_MESSAGE)
        }
        UploadPacketSummary.record(input, report)

        // One line per step, all under [TRACE_TAG]: the 2026-11-01 export could only say "200,
        // error=-10000", and no amount of reading the body afterwards can tell whether the packet
        // that was refused is the packet that was built. The four lines are written in step order,
        // and every one of them is written before its own step can fail.
        traceBuild(report)

        val ticket = runCatching { gateway.fetchPutTicket(report.objectKey) }.getOrNull()
        if (ticket == null) {
            trace("ticket ok=false key=${report.objectKey}")
            return UploadResult.Failed(
                describeStep(TICKET_MESSAGE, UploadTrace.take(UploadTrace.STEP_TICKET)),
            )
        }
        trace("ticket ok=true key=${report.objectKey}")

        // [UploadTrace] keeps the gateway's failure; the callback is the only place the PUT's
        // status and the transport exception are visible, because the bare OBS client has no
        // interceptor to write them.
        var putFailure: UploadFailure? = null
        val putCallback: (ObsUpload.Outcome) -> Unit = { outcome ->
            if (!outcome.isSuccess) {
                putFailure = UploadFailure(
                    httpStatus = outcome.status,
                    serverMessage = outcome.failure ?: outcome.body.take(PUT_REASON_CHARS),
                )
            }
            trace(
                "obs status=${outcome.status} len=${outcome.body.toByteArray(Charsets.UTF_8).size}" +
                    describePutFailure(outcome),
            )
        }
        val stored = runCatching { gateway.put(ticket, report.envelopeJson, putCallback) }
            .getOrNull() ?: false
        if (!stored) {
            // A gateway that never reached [putCallback] (it threw, or it is a double that ignores
            // the callback) still gets its line: "no line" must never mean "the PUT was fine".
            if (putFailure == null) {
                val failure = UploadTrace.take(UploadTrace.STEP_PUT)
                trace("obs status=0 len=0 failure=${putFailureText(failure)}")
            }
            return UploadResult.Failed(
                describeStep(PUT_MESSAGE, putFailure ?: UploadTrace.take(UploadTrace.STEP_PUT)),
            )
        }

        return when (val saved = runCatching { gateway.saveRecord(report.bodyJson) }.getOrNull()) {
            SaveResult.Accepted -> {
                trace("save ok=true code=0 duplicate=false")
                UploadResult.Uploaded()
            }
            SaveResult.AlreadyRecorded -> {
                trace("save ok=true code=$DUPLICATE_REPORT_CODE duplicate=true")
                UploadResult.Uploaded(duplicate = true)
            }
            is SaveResult.SignatureRejected -> {
                trace("save error=signature msg=${SaveResult.SignatureRejected.MESSAGE}")
                // The dex submits the salted signature as `originalSign` and stops there: the
                // server has the record's identity, so a retry would produce a second refusal.
                runCatching { gateway.submitOriginalSign(input.uuid, report.signature) }
                UploadResult.Refused(SaveResult.SignatureRejected.MESSAGE, subject = SUBJECT_SIGN)
            }
            // The envelope's own error number is the only handle a support call has, and the
            // -10000 catch-all is exactly the answer that asks for another attempt. This is the
            // line the repro protocol reads to decide whether the refusal moves between attempts.
            is SaveResult.Refused -> {
                trace("save error=${saved.code} msg=${saved.message.take(SAVE_MESSAGE_CHARS)}")
                UploadResult.Refused(
                    message = saved.message,
                    subject = "$SUBJECT_SAVE error=${saved.code}",
                    retryable = saved.code == RETRYABLE_SAVE_CODE || saved.message.contains(RETRY_HINT),
                )
            }
            is SaveResult.Failed -> {
                trace("save error=none msg=${saved.reason.take(SAVE_MESSAGE_CHARS)}")
                UploadResult.Failed(saved.reason)
            }
            // `saveRecord` reports every answer it cannot classify as `SaveResult.Failed`; a null
            // here means the call threw past the gateway, which still must not be silent.
            null -> {
                trace("save error=none msg=$PARSE_MESSAGE")
                UploadResult.Failed(PARSE_MESSAGE)
            }
        }
    }

    /**
     * The `[UPLOAD-TRACE] build` line: numbers and a digest, never the body.
     *
     * `signDigest` is the comparison handle for the next field repro: two attempts of the same run
     * that sign the same values must print the same digest, so a second identical `-10000` is
     * evidence about the server's business check rather than a body that drifted. `bodyKeys` is the
     * top-level key count (not a list) and `bodyLen` the UTF-8 byte length of the exact JSON string
     * handed to `save/record`.
     *
     * The uuid and the digest are printed in 4-character groups on purpose: the diagnostics store
     * masks every digit run of 7 or more (`DiagnosticsStore.LONG_DIGITS`), which would turn a
     * contiguous 16-hex digest into `***` about a third of the time and make two attempts
     * incomparable. Grouping changes nothing about the values — [RunReportBuilder.signMaterialDigest]
     * still returns the contiguous hex.
     */
    private fun traceBuild(report: RunReport) {
        val keyCount = runCatching {
            JsonParser.parseString(report.bodyJson).asJsonObject.size()
        }.getOrDefault(0)
        trace(
            "build uuid=${grouped(inputUuid(report))} ok=true bodyKeys=$keyCount" +
                " bodyLen=${report.bodyJson.toByteArray(Charsets.UTF_8).size}" +
                " signDigest=${grouped(RunReportBuilder.signMaterialDigest(report.signFields))}",
        )
    }

    /**
     * The uuid of the report, without carrying the whole report through the trace call. It is the
     * only identifier on the line; the store would otherwise mask the epochs and the uid.
     */
    private fun inputUuid(report: RunReport): String =
        report.signFields["uuid"] ?: report.objectKey.substringAfterLast('/').removeSuffix(".json")

    /**
     * `0b7c-1f7e-8a2b-…`: every digit run is 4, so `DiagnosticsStore.scrub` leaves it readable.
     * Existing hyphens are dropped first, so a uuid keeps its familiar five groups.
     */
    private fun grouped(value: String): String =
        value.replace("-", "").chunked(4).joinToString("-")

    private fun describePutFailure(outcome: ObsUpload.Outcome): String {
        if (outcome.isSuccess) return " failure=none"
        val text = outcome.failure ?: outcome.body.take(PUT_REASON_CHARS)
        return if (text.isBlank()) " failure=none" else " failure=${text.replace('\n', ' ').take(PUT_REASON_CHARS)}"
    }

    private fun putFailureText(failure: UploadFailure?): String {
        if (failure == null) return "none"
        val status = if (failure.httpStatus > 0) "HTTP ${failure.httpStatus}" else ""
        val message = failure.serverMessage.orEmpty().replace('\n', ' ').take(PUT_REASON_CHARS)
        return when {
            status.isNotEmpty() && message.isNotBlank() -> "$status $message"
            status.isNotEmpty() -> status
            message.isNotBlank() -> message
            else -> "none"
        }
    }

    /** One `[UPLOAD-TRACE]` line. Skipped by [LogCollector] unless [TRACE_TAG] is whitelisted. */
    internal fun trace(line: String) {
        LogCollector.println("I", TRACE_TAG, "$TRACE_PREFIX $line")
    }

    /**
     * `获取上传凭证失败（HTTP 500: boom）` / `轨迹上传失败（HTTP 403）` / the bare step name when the
     * failure carried nothing at all.
     */
    internal fun describeStep(step: String, failure: UploadFailure?): String {
        if (failure == null) return step
        // 401, throttling and a closed window have a sentence a runner can act on; the trace's
        // `HTTP <code>: <body>` is for the log, not for the console.
        val known = failure.httpStatus.takeIf { it > 0 }?.let(ErrorMessages::known)
        if (known != null) return "$step：$known"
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

        /**
         * The sentence when the core cannot build a packet at all — the `.so` failed to load, or
         * the core refused the input. Terminal by nature: retrying re-runs the same load, and the
         * run's row is parked as failed rather than sent nowhere.
         */
        const val BUILD_UNAVAILABLE_MESSAGE = "上报引擎不可用，成绩无法生成"

        /** What refused the packet, for the diagnostics line beside the server's sentence. */
        const val SUBJECT_CLOCK = "时间校准"
        const val SUBJECT_SAVE = "save/record"
        const val SUBJECT_SIGN = "signature"

        /**
         * The server's catch-all: `{error:-10000, message:"成绩上传失败，服务器开小差，成绩已保存至
         * 本地，请稍后继续上传"}`. Its own sentence says "try again later", so the queue retries on
         * the capped schedule instead of parking the record as refused.
         */
        const val RETRYABLE_SAVE_CODE = -10000

        /** Any other refusal whose wording still asks for a later attempt. */
        const val RETRY_HINT = "请稍后"

        /** What the runner sees after the step name; enough to act on, short enough to read. */
        private const val MAX_REASON_CHARS = 60

        /**
         * The tag every step line carries. Already in `LogCollector.TAGS` (`UploadTrace`), which is
         * what keeps the lines out of the "silently dropped" hole a new tag would fall into.
         */
        const val TRACE_TAG = "UploadTrace"

        /** Prefix on every message, so one grep returns the four lines in order. */
        const val TRACE_PREFIX = "[UPLOAD-TRACE]"

        /** `10304` as it is reported on the trace line (the gateway's own duplicate code). */
        const val DUPLICATE_REPORT_CODE = 10304

        /** A server sentence is the point of the `save` line, but the line still has a cap. */
        private const val SAVE_MESSAGE_CHARS = 60

        /** OBS error bodies are XML/HTML; the trace line takes a sentence, not a document. */
        private const val PUT_REASON_CHARS = 80
    }
}
