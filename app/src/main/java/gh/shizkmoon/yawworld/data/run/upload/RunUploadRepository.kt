package gh.shizkmoon.yawworld.data.run.upload

import gh.shizkmoon.yawworld.data.api.ErrorMessages
import gh.shizkmoon.yawworld.data.api.NativeSession
import gh.shizkmoon.yawworld.data.api.coreAnswer
import gh.shizkmoon.yawworld.data.api.coreRequest
import gh.shizkmoon.yawworld.data.diagnostics.LogCollector
import kotlin.math.abs

/**
 * The whole upload of one finished run: one call over core's submission chain.
 *
 * The wire orchestration — `gmttime`, the OBS ticket, the envelope `PUT`, `save/record`, the
 * duplicate (`10304`) and signature-rejection branches — lives in core now
 * (`yaw-world-core/protocol/src/session/submit.rs`, exposed through `NativeSession.submitChain`). This
 * object keeps the three things that stay on the Kotlin side of the door:
 *
 * - the **clock gate**: `RunUploadHelper.OooO0OO` blocks the upload when the device clock differs
 *   from the server by more than five minutes (the app's own sentence; a failed or null read
 *   proceeds). Core's chain also reads `gmttime` as its first step — recorded, never gating — so
 *   the wire sees the same request the official chain sends; this pre-check is the *blocking*
 *   branch the official client runs before reaching for the chain.
 * - the **admission verdicts**: the mod's `validTime` windows ride with the request and core
 *   refuses a record whose clocks miss them (`NoWindow` / outside) before anything is sent —
 *   the "上传时重判" the settled start_millis rule calls for.
 * - the **result mapping** and the `[UPLOAD-TRACE]` lines the field diagnostics read.
 *
 * A refusal is not one kind of thing. The server's `-10000` catch-all ends with 请稍后继续上传 and is
 * reported as [UploadResult.Refused.retryable] so the queue keeps trying; a business refusal that
 * will not change stays terminal. Core cannot be precise about everything, but the steps answer
 * with `which step` and `what the server said` — the same shape the Kotlin orchestration produced
 * before the cutover.
 *
 * `rrid` stays `"0"`, the value `RunDataEntity` is constructed with for a device upload.
 */
class RunUploadRepository(
    private val gateway: RunUploadGateway,
    private val clock: () -> Long = System::currentTimeMillis,
    /** The rule's `validTime` spans, verbatim `{"start","end"}` clock strings, read per attempt. */
    private val validTimeOf: () -> List<Pair<String, String>> = { emptyList() },
) {
    /**
     * 判定门，注入以便 JVM 单测在桌面 DLL 下走脚本化应答（与 [SavedRunPackets.door] 同一口径）。
     * 生产走 `NativeSession.submitChain`；core 不可用时整次提交失败——没有 Kotlin 回落编排。
     */
    internal var chainDoor: (String) -> String = { input -> NativeSession.submitChain(input) }

    suspend fun upload(report: RunReport): UploadResult {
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
        // 建包在门里（`SavedRunPackets` → `NativeCore.savedRunPacket`）：进到这里的就是一份
        // 已建好的包体，门不可用的失败在建包处就变成 `UploadResult.Failed`。
        UploadPacketSummary.record(report.reportInput, report)

        // One line per step, all under [TRACE_TAG]: the 2026-11-01 export could only say "200,
        // error=-10000", and no amount of reading the body afterwards can tell whether the packet
        // that was refused is the packet that was built. The build line goes out first, then the
        // chain's own lines in step order, every one before its own step can fail.
        traceBuild(report)
        return submitViaCore(report)
    }

    /**
     * The submission chain, through `NativeSession.submitChain`.
     *
     * The draft is the packet's own input document (`reportInput`, the camelCase document core
     * built the body from) plus the two wire fields this layer captured (`salt5`, `rrid`) and the
     * chain's clock inputs: `now_millis` is this attempt's anchor, `duration_seconds` the run's
     * own length, `fallback_seed` drawn from the uuid so a retried record redraws rather than
     * repeats the same fallback start. The window spans ride outside the draft and are resolved
     * onto the record's day inside core.
     */
    private fun submitViaCore(report: RunReport): UploadResult {
        val input = report.reportInput ?: return UploadResult.Failed(CHAIN_INPUT_MESSAGE)
        val uuid = inputUuid(report)
        val request = coreRequest {
            add("session", com.google.gson.JsonParser.parseString(gateway.sessionDocumentFor()))
            add("draft", buildDraft(input, uuid, report))
            add("validTime", com.google.gson.JsonArray().apply {
                validTimeOf().forEach { (start, end) ->
                    add(com.google.gson.JsonArray().apply { add(start); add(end) })
                }
            })
        }
        val answer = runCatching { coreAnswer(chainDoor(request)) }
            .getOrElse { error ->
                trace("chain error=none msg=$CHAIN_UNAVAILABLE_MESSAGE (${error.message})")
                return UploadResult.Failed(CHAIN_UNAVAILABLE_MESSAGE)
            }
        answer.get("error")?.takeIf { it.isJsonPrimitive }?.let { error ->
            trace("chain error=none msg=${error.asString.take(SAVE_MESSAGE_CHARS)}")
            return UploadResult.Failed(CHAIN_UNAVAILABLE_MESSAGE)
        }
        answer.get("refusal")?.takeIf { it.isJsonPrimitive }?.let { refusal ->
            // Admission refused before anything was sent. A window miss is the server's own
            // 11016 answer, said here without a wire round-trip; retrying cannot change it.
            trace("chain refusal=${refusal.asString}")
            return UploadResult.Refused(ADMISSION_MESSAGE, subject = "$SUBJECT_SAVE ${refusal.asString}")
        }
        val steps = answer.getAsJsonArray("steps")
        // A stopped or failed step ends the chain early, so fewer than four steps is the door's
        // normal answer when the server stopped it; an empty list is the malformed case.
        if (steps == null || steps.isEmpty) {
            trace("chain error=none msg=$PARSE_MESSAGE")
            return UploadResult.Failed(PARSE_MESSAGE)
        }

        // The last step decides the verdict; the earlier ones only stop the chain early. The
        // mapping follows the official branches the core chain already applied: a duplicate is
        // an acceptance, a signature rejection has been re-posted once and stops.
        var lastStep: com.google.gson.JsonObject? = null
        for (i in 0 until steps.size()) {
            val step = steps[i].takeIf { it.isJsonObject }?.asJsonObject ?: continue
            val state = step.get("state")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
            val endpoint = when (i) {
                0 -> "time"
                1 -> "ticket"
                2 -> "put"
                else -> "save"
            }
            when (state) {
                "accepted" -> trace("$endpoint ok=true")
                "stopped" -> {
                    val result = step.getAsJsonObject("result")
                    val code = result?.get("error")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
                    val message = result?.get("message")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
                    when (endpoint) {
                        "save" -> trace("save error=$code msg=${message.take(SAVE_MESSAGE_CHARS)}")
                        else -> trace("$endpoint ok=false msg=${message.take(SAVE_MESSAGE_CHARS)}")
                    }
                    return refusedOrFailed(endpoint, code, message)
                }
                else -> {
                    val reason = step.get("reason")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
                    trace("$endpoint error=none msg=${reason.take(SAVE_MESSAGE_CHARS)}")
                    return UploadResult.Failed(stepFailureMessage(endpoint, reason))
                }
            }
            lastStep = step
        }
        // All four steps accepted. The duplicate flag rides the save answer's own error code.
        val save = lastStep?.getAsJsonObject("result")
        val duplicate = save?.get("error")?.takeIf { it.isJsonPrimitive }?.asString == DUPLICATE_CHAIN_CODE
        trace("save ok=true code=$DUPLICATE_REPORT_CODE duplicate=$duplicate")
        return UploadResult.Uploaded(duplicate = duplicate)
    }

    /**
     * The draft document: the packet's input plus the chain's clock inputs. `now_millis` is the
     * attempt's own anchor (the queue's clock), `duration_seconds` the run's length, and the
     * fallback seed comes from the uuid's own bits so one uuid draws one value — a retried
     * record's fallback start does not drift between attempts.
     */
    private fun buildDraft(
        input: com.google.gson.JsonObject,
        uuid: String,
        report: RunReport,
    ): com.google.gson.JsonElement =
        com.google.gson.JsonParser.parseString(
            coreRequest {
                // The wire fields ride inside the draft's `input` member — the shape
                // `session::submit::Input` reads (the packet input flattened with salt5/rrid).
                val inputCopy = input.deepCopy()
                inputCopy.addProperty("salt5", RunUploadSigner.SALT5)
                inputCopy.addProperty("rrid", PRE_UPLOAD_RRID)
                add("input", inputCopy)
                addProperty("now_millis", clock())
                addProperty("duration_seconds", report.durationSeconds)
                addProperty("fallback_seed", uuid.hashCode().toLong() and 0x7FFFFFFFL)
            },
        )

    /** A stopped step becomes the refusal the server itself handed over, or a transport failure. */
    private fun refusedOrFailed(endpoint: String, code: String, message: String): UploadResult {
        if (endpoint == "put" || endpoint == "ticket") {
            val failure = UploadTrace.take(if (endpoint == "ticket") UploadTrace.STEP_TICKET else UploadTrace.STEP_PUT)
            return UploadResult.Failed(describeStep(if (endpoint == "ticket") TICKET_MESSAGE else PUT_MESSAGE, failure))
        }
        return when {
            code == DUPLICATE_CHAIN_CODE -> UploadResult.Uploaded(duplicate = true)
            message == SaveResult.SignatureRejected.MESSAGE ->
                UploadResult.Refused(message, subject = SUBJECT_SIGN)
            else -> UploadResult.Refused(
                message = message.ifBlank { PARSE_MESSAGE },
                subject = "$SUBJECT_SAVE error=$code",
                retryable = code.toIntOrNull() == RETRYABLE_SAVE_CODE || message.contains(RETRY_HINT),
            )
        }
    }

    /**
     * The failure sentence of a step that never reached the server. The gateway's own trace
     * record (production: `HttpRunUploadGateway` writes it inside the call) names the transport
     * facts; without one — the door's own answer, or a scripted test — the chain's reason is
     * the sentence.
     */
    private fun stepFailureMessage(endpoint: String, reason: String): String {
        val label = when (endpoint) {
            "ticket" -> TICKET_MESSAGE
            "put" -> PUT_MESSAGE
            else -> return reason.ifBlank { PARSE_MESSAGE }
        }
        return describeStep(label, UploadTrace.take(if (endpoint == "ticket") UploadTrace.STEP_TICKET else UploadTrace.STEP_PUT))
            .takeIf { it != label } ?: reason.ifBlank { label }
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
     * incomparable. Grouping changes nothing about the values — [SavedRunPackets.signMaterialDigest]
     * still returns the contiguous hex.
     */
    private fun traceBuild(report: RunReport) {
        val keyCount = runCatching {
            SavedRunPackets.bodyKeyCount(report.bodyJson)
        }.getOrDefault(0)
        trace(
            "build uuid=${grouped(inputUuid(report))} ok=true bodyKeys=$keyCount" +
                " bodyLen=${report.bodyJson.toByteArray(Charsets.UTF_8).size}" +
                " signDigest=${grouped(SavedRunPackets.signMaterialDigest(report.signFields))}",
        )
    }

    /**
     * The uuid of the report, without carrying the whole report through the trace call. It is the
     * only identifier on the line; the store would otherwise mask the epochs and the uid.
     */
    private fun inputUuid(report: RunReport): String =
        report.signFields["uuid"] ?: report.objectKey.substringAfterLast('/').removeSuffix(".json")

    /** `0b7c-1f7e-8a2b-…`: every digit run is 4, so `DiagnosticsStore.scrub` leaves it readable.
     * Existing hyphens are dropped first, so a uuid keeps its familiar five groups. */
    private fun grouped(value: String): String =
        value.replace("-", "").chunked(4).joinToString("-")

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

        /** The submission chain could not run: the `.so` is missing, or the door refused the input. */
        const val CHAIN_UNAVAILABLE_MESSAGE = "上传链不可用（core）"
        const val CHAIN_INPUT_MESSAGE = "上传输入缺失（reportInput）"

        /** The admission refusal sentence a runner sees; the trace carries the refusal's own kind. */
        const val ADMISSION_MESSAGE = "当前时间段不允许上传"

        /** The chain's step count when every step accepts; a stopped step ends it early. */
        const val CHAIN_STEPS = 4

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

        /** The same code as the chain's answer carries it: a string error field, not an int. */
        const val DUPLICATE_CHAIN_CODE = "10304"

        /** A server sentence is the point of the `save` line, but the line still has a cap. */
        private const val SAVE_MESSAGE_CHARS = 60

        /** OBS error bodies are XML/HTML; the trace line takes a sentence, not a document. */
        private const val PUT_REASON_CHARS = 80
    }
}
