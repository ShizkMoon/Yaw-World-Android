package com.campusrun.client.data.run.upload

import com.campusrun.client.data.api.ApiEnvelope
import com.campusrun.client.data.api.ApiEnvelopes
import com.campusrun.client.data.api.ConfirmedEndpoints
import com.campusrun.client.data.api.SportsWorldApi
import com.google.gson.JsonObject
import kotlinx.coroutines.CancellationException
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody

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
) : RunUploadGateway {
    override suspend fun serverTimeMillis(): Long? = try {
        val envelope = ApiEnvelopes.read(api.serverTime())
        readServerTime(envelope)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        null
    }

    override suspend fun fetchPutTicket(objectKey: String): ObsTicket? {
        val body = JsonObject().apply {
            addProperty("bucketName", ObsUpload.BUCKET)
            addProperty("objectKey", objectKey)
            addProperty("method", "Put")
            addProperty("contentType", ObsUpload.CONTENT_TYPE)
        }.toString()
        val envelope = try {
            ApiEnvelopes.read(api.obsTemporaryUrl(body.json()))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            return null
        }
        val data = envelope.data ?: return null
        val raw = if (data.isJsonPrimitive) data.asString else data.toString()
        return ObsTicketCodec.parse(raw).ticket
    }

    override suspend fun put(ticket: ObsTicket, body: String): Boolean =
        ObsUpload.put(ticket, body).isSuccess

    override suspend fun saveRecord(bodyJson: String): SaveResult {
        val response = try {
            api.saveRunRecord(bodyJson.json())
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            return SaveResult.Failed(error.message ?: error.javaClass.simpleName)
        }
        return classifySave(response)
    }

    override suspend fun submitOriginalSign(uuid: String, originalSign: String): Boolean {
        val body = JsonObject().apply {
            addProperty("uuid", uuid)
            addProperty("originalSign", originalSign)
        }.toString()
        return try {
            ApiEnvelopes.outcome(api.uploadOriginalSign(body.json())) is ApiEnvelopes.Outcome.Accepted
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            false
        }
    }

    private fun classifySave(
        response: retrofit2.Response<okhttp3.ResponseBody>,
    ): SaveResult = when (val outcome = ApiEnvelopes.outcome(response)) {
        is ApiEnvelopes.Outcome.Accepted -> SaveResult.Accepted
        is ApiEnvelopes.Outcome.Refused -> when {
            outcome.code == DUPLICATE_CODE -> SaveResult.AlreadyRecorded
            outcome.message == SaveResult.SignatureRejected.MESSAGE -> SaveResult.SignatureRejected
            else -> SaveResult.Refused(outcome.code, outcome.message)
        }
        is ApiEnvelopes.Outcome.Failed -> SaveResult.Failed(outcome.message)
    }

    companion object {
        /** `RunUploadHelper$OooO0O0.onError`: the record is already on the server. */
        const val DUPLICATE_CODE = 10304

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

/** The gateway decodes bodies itself, so every POST here hands over pre-serialised JSON. */
private val JSON_MEDIA_TYPE = "application/json;charset=utf-8".toMediaType()

private fun String.json() = toRequestBody(JSON_MEDIA_TYPE)
