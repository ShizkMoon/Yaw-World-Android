package gh.shizkmoon.yawworld.data.run.upload

import gh.shizkmoon.yawworld.data.api.ApiEnvelopes
import gh.shizkmoon.yawworld.data.api.ApiEnvelope
import gh.shizkmoon.yawworld.data.api.ApiException
import gh.shizkmoon.yawworld.data.api.ApiReply
import gh.shizkmoon.yawworld.data.api.NativeCore
import gh.shizkmoon.yawworld.data.api.NativeProtocol
import gh.shizkmoon.yawworld.data.api.SportsWorldApi
import gh.shizkmoon.yawworld.data.api.WireLog
import gh.shizkmoon.yawworld.data.api.coreAnswer
import gh.shizkmoon.yawworld.data.api.coreRequest
import gh.shizkmoon.yawworld.data.api.textAt
import com.google.gson.JsonObject
import kotlinx.coroutines.CancellationException

/**
 * [RunUploadGateway] over the real gateway, in the same four calls the dex makes
 * (`RunUploadHelper.OooO0OO`, `ObsClient$putObst$2`, `HttpUtil.signRunRecord`,
 * `CommonApiManager$getUploadSing$1`).
 *
 * Rejections are decoded rather than thrown: `save/record` answers `10304` for a duplicate and
 * `验证签名失败` for a signature mismatch, and both are control flow for the caller. Everything
 * else is a failure with the server's own sentence, so nothing is silently read as success.
 */
class HttpRunUploadGateway(
    private val api: SportsWorldApi,
    /** The session document the core submission chain signs with (`CoreGateway.sessionDocumentFor`). */
    private val sessionDocument: () -> String = { "" },
) : RunUploadGateway {
    // 属性不能与 override 同名：调用语法 `sessionDocumentFor()` 会解析到成员函数自己，无限递归。
    override fun sessionDocumentFor(): String = sessionDocument()

    override suspend fun serverTimeMillis(): Long? = try {
        val envelope = ApiEnvelopes.read(api.serverTime())
        readServerTime(envelope)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        null
    }

    override suspend fun fetchPutTicket(objectKey: String): ObsTicket? {
        // 请求体与票据解析都在 core（`obsPutTicketBody` / `obsTicketParse`）：两种 `data` 形状
        // 的判读规则（对象带头 / 裸 URL 无查询串）与官方逐字同源。
        val body = coreAnswer(NativeProtocol.obsPutTicketBody(coreRequest { addProperty("objectKey", objectKey) }))
            .textAt("body")
        if (body.isBlank()) {
            UploadTrace.record(UploadTrace.STEP_TICKET, UploadFailure(serverMessage = "obsPutTicketBody 没有给出请求体"))
            return null
        }
        val envelope = try {
            ApiEnvelopes.read(api.obsTemporaryUrl(body))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: ApiException) {
            UploadTrace.record(UploadTrace.STEP_TICKET, failureOf(error))
            return null
        } catch (error: Exception) {
            UploadTrace.record(
                UploadTrace.STEP_TICKET,
                UploadFailure(serverMessage = error.message ?: error.javaClass.simpleName),
            )
            return null
        }
        val data = envelope.data ?: run {
            UploadTrace.record(UploadTrace.STEP_TICKET, UploadFailure(serverMessage = "响应里没有 data"))
            return null
        }
        val raw = if (data.isJsonPrimitive) data.asString else data.toString()
        val parsed = coreAnswer(NativeProtocol.obsTicketParse(coreRequest { addProperty("data", raw) }))
        val ticket = parsed.get("ticket")?.takeIf { it.isJsonObject }?.asJsonObject
        if (ticket == null) {
            UploadTrace.record(UploadTrace.STEP_TICKET, UploadFailure(serverMessage = parsed.textAt("note")))
            return null
        }
        val headerRows = ticket.getAsJsonArray("headers") ?: com.google.gson.JsonArray()
        val headers = headerRows.mapNotNull { header ->
            val row = header.takeIf { it.isJsonObject }?.asJsonObject ?: return@mapNotNull null
            (row.textAt("name")) to (row.textAt("value"))
        }
        return ObsTicket(
            signedUrl = ticket.textAt("signedUrl"),
            headers = headers.filter { (name, _) -> name.isNotBlank() }.toMap(),
        )
    }

    override suspend fun put(
        ticket: ObsTicket,
        body: String,
        onOutcome: ((ObsUpload.Outcome) -> Unit)?,
    ): Boolean {
        val outcome = ObsUpload.put(api, ticket, body, onOutcome)
        if (!outcome.isSuccess) {
            UploadTrace.record(
                UploadTrace.STEP_PUT,
                UploadFailure(
                    httpStatus = outcome.status,
                    serverMessage = outcome.failure ?: outcome.body.take(MAX_PUT_REASON_CHARS),
                ),
            )
        }
        return outcome.isSuccess
    }

    override suspend fun saveRecord(bodyJson: String): SaveResult {
        val reply = try {
            api.saveRunRecord(bodyJson)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            return SaveResult.Failed(parseFailureReason(raw = null, fallback = error.message))
        }
        return classifySave(reply)
    }

    override suspend fun submitOriginalSign(uuid: String, originalSign: String): Boolean {
        val body = JsonObject().apply {
            addProperty("uuid", uuid)
            addProperty("originalSign", originalSign)
        }.toString()
        return try {
            ApiEnvelopes.outcome(api.uploadOriginalSign(body)) is ApiEnvelopes.Outcome.Accepted
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            false
        }
    }

    private fun classifySave(reply: ApiReply): SaveResult =
        when (val outcome = ApiEnvelopes.outcome(reply)) {
        is ApiEnvelopes.Outcome.Accepted -> SaveResult.Accepted
        is ApiEnvelopes.Outcome.Refused -> when {
            outcome.code == DUPLICATE_CODE -> SaveResult.AlreadyRecorded
            outcome.message == SaveResult.SignatureRejected.MESSAGE -> SaveResult.SignatureRejected
            else -> SaveResult.Refused(outcome.code, outcome.message)
        }
        is ApiEnvelopes.Outcome.Failed -> SaveResult.Failed(
            // The body is still in hand: its own error number is the only handle a support call
            // has on "上传结果解析失败".
            parseFailureReason(raw = reply.body.ifBlank { null }, fallback = outcome.message),
        )
    }

    /**
     * `上传结果解析失败（error=10004）` when the body carried an error number, `（HTTP 502: …）` when
     * the call itself failed, and the plain label when the body was not an envelope at all.
     *
     * The `error=` form is read from the body the same way [WireLog.envelopeSummary]
     * reads it, so a parse failure and the diagnostics log agree on what the server said.
     */
    fun parseFailureReason(raw: String?, fallback: String?): String {
        val envelope = raw?.let { WireLog.envelopeSummary(it) }.orEmpty()
        val error = ENVELOPE_ERROR.find(envelope)?.groupValues?.get(1)
        if (error != null) return "$PARSE_FAILURE（error=$error）"
        // Not an envelope at all: the call failed, and its own sentence ("timeout", "HTTP 502: …")
        // is the truth. Labelling that a parse failure would send support looking in the wrong
        // place.
        return fallback?.takeIf { it.isNotBlank() }?.take(MAX_REASON_CHARS) ?: PARSE_FAILURE
    }

    /**
     * `ApiException` distinguishes the two failures the ticket call can produce: an HTTP status
     * (`code` is the status, e.g. 500/403) and a business refusal (the envelope's own error code,
     * with the server's sentence). The message already carries both, prefixed `HTTP <code>: ` for
     * the first.
     *
     * The `HTTP <code>: ` prefix is stripped here so [RunUploadRepository.describeStep] can build
     * the sentence once from the two fields, rather than carrying the status twice.
     */
    private fun failureOf(error: ApiException): UploadFailure {
        val raw = error.message.orEmpty()
        val isHttp = raw.startsWith("HTTP ") && error.code != null
        val serverText = if (isHttp) {
            // `ApiEnvelopes.read` throws `"HTTP <status>: <body>"`; the body is the sentence.
            raw.removePrefix("HTTP ${error.code}: ").takeIf { it.isNotBlank() && it != raw }
        } else {
            raw.takeIf { it.isNotBlank() }
        }
        return UploadFailure(
            httpStatus = if (isHttp) error.code ?: 0 else 0,
            serverMessage = serverText,
        )
    }

    companion object {
        /** `RunUploadHelper$OooO0O0.onError`: the record is already on the server. */
        const val DUPLICATE_CODE = 10304

        /** An OBS error body is XML/HTML; a sentence, not a document, is what gets shown. */
        private const val MAX_PUT_REASON_CHARS = 80

        /** The sentence the runner sees when `save/record`'s answer could not be read at all. */
        const val PARSE_FAILURE = "上传结果解析失败"

        private const val MAX_REASON_CHARS = 60

        private val ENVELOPE_ERROR = Regex("""\berror=([^\s]+)""")

        /**
         * `BasicBean<Long>`: `data` is the server clock in milliseconds. The dex callback also
         * treats an error envelope as "no answer", which [serverTimeMillis] maps to `null`.
         */
        fun readServerTime(envelope: ApiEnvelope): Long? =
            envelope.data
                ?.takeIf { it.isJsonPrimitive }
                ?.let { primitive -> runCatching { primitive.asLong }.getOrNull() }
    }
}
