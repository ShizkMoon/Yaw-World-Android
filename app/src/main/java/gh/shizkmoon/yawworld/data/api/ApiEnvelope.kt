package gh.shizkmoon.yawworld.data.api

import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonSyntaxException
import com.google.gson.reflect.TypeToken
import java.io.IOException

class ApiException(
    message: String,
    val code: Int? = null,
    val needsDecryption: Boolean = false,
    cause: Throwable? = null,
) : IOException(message, cause) {
    /** The session itself was refused: token expired (HTTP 401) or kicked (10121). */
    val isSessionRejection: Boolean
        get() = code == HTTP_UNAUTHORIZED || code == KICKED_BY_OTHER_DEVICE

    internal companion object {
        const val HTTP_UNAUTHORIZED = 401
        const val KICKED_BY_OTHER_DEVICE = 10121
    }
}

data class ApiEnvelope(
    val code: Int?,
    val message: String?,
    val data: JsonElement?,
)

/**
 * Parses the BasicBean shape confirmed in httpmanager/entity/BasicBean.java:
 * error/status/code/resultCode, message/msg/desc, data.
 *
 * Responses from the original app can be encrypted by its secret manager. We deliberately do
 * not guess that layer: anything that is not a plain JSON object is surfaced as needsDecryption.
 */
object ApiEnvelopes {
    private val successCodes = setOf(0, 10000)
    private val codeKeys = listOf("error", "status", "code", "resultCode")
    private val messageKeys = listOf("message", "msg", "desc")
    private val envelopeKeys = codeKeys + messageKeys + "data"

    fun read(reply: ApiReply): ApiEnvelope {
        val raw = reply.body

        if (reply.status !in 200..299) {
            val fallback = raw.take(240).ifBlank { "服务器没有返回正文" }
            throw ApiException(
                "HTTP ${reply.status}: $fallback",
                code = reply.status,
            )
        }
        if (raw.isBlank()) {
            throw ApiException("服务器返回了空响应")
        }

        val parsed = runCatching { JsonParser.parseString(raw) }.getOrElse { error ->
            throw ApiException(
                "响应不是明文 JSON，可能被服务端加密（needsDecryption）。原始内容片段：${raw.take(120)}",
                needsDecryption = true,
                cause = error,
            )
        }
        val root = parsed as? JsonObject ?: throw ApiException(
            "响应不是 JSON 对象，可能是加密包装（needsDecryption）。原始内容片段：${raw.take(120)}",
            needsDecryption = true,
        )

        if (envelopeKeys.none { root.has(it) }) {
            throw ApiException(
                "响应缺少 error/message/data 字段，接口契约或加密层未确认（needsDecryption）。",
                needsDecryption = true,
            )
        }

        val code = codeKeys.firstNotNullOfOrNull { key ->
            root.get(key)
                ?.takeIf { it.isJsonPrimitive }
                ?.let { primitive -> runCatching { primitive.asInt }.getOrNull() }
        }
        val message = messageKeys.firstNotNullOfOrNull { key ->
            root.get(key)?.takeIf { it.isJsonPrimitive }?.asString
        }
        val data = root.get("data")?.takeUnless { it.isJsonNull }
        if (code != null && code !in successCodes) {
            throw ApiException(
                message?.takeIf(String::isNotBlank) ?: "接口返回错误码 $code",
                code = code,
            )
        }
        return ApiEnvelope(code = code, message = message, data = data)
    }

    /**
     * How a write answered — three distinct outcomes, because the caller must not merge them.
     *
     * A write is only "accepted" when the envelope says so. A business refusal (enrolment window
     * closed, already bound, …) is the server answering a real question and its own sentence is
     * worth showing. Everything else — HTTP failure, encrypted or non-JSON body — is a failure
     * that says nothing about whether the binding happened.
     */
    sealed interface Outcome {
        data class Accepted(val envelope: ApiEnvelope) : Outcome
        data class Refused(val code: Int, val message: String) : Outcome
        data class Failed(val message: String) : Outcome
    }

    fun outcome(reply: ApiReply): Outcome = try {
        Outcome.Accepted(read(reply))
    } catch (error: ApiException) {
        val message = error.message.orEmpty()
        // `read` raises HTTP failures with a `HTTP <status>:` prefix and business refusals with
        // the server's own sentence; the prefix is the only thing that separates them.
        if (error.needsDecryption) Outcome.Failed(message)
        else if (message.startsWith("HTTP ")) Outcome.Failed(message)
        else if (error.code != null) Outcome.Refused(error.code, message)
        else Outcome.Failed(message)
    } catch (error: Exception) {
        Outcome.Failed(error.message ?: error.javaClass.simpleName)
    }
}

fun JsonObject.string(vararg keys: String): String? = keys.firstNotNullOfOrNull { key ->
    get(key)?.takeIf { it.isJsonPrimitive }?.asString?.takeIf(String::isNotBlank)
}

fun JsonObject.bool(vararg keys: String): Boolean? = keys.firstNotNullOfOrNull { key ->
    get(key)?.takeIf { it.isJsonPrimitive }?.let { runCatching { it.asBoolean }.getOrNull() }
}

fun JsonObject.int(vararg keys: String): Int? = keys.firstNotNullOfOrNull { key ->
    val value = get(key)?.takeIf { it.isJsonPrimitive } ?: return@firstNotNullOfOrNull null
    runCatching { value.asInt }.getOrNull()
}

fun JsonObject.long(vararg keys: String): Long? = keys.firstNotNullOfOrNull { key ->
    val value = get(key)?.takeIf { it.isJsonPrimitive } ?: return@firstNotNullOfOrNull null
    runCatching { value.asLong }.getOrNull()
}

fun JsonObject.double(vararg keys: String): Double? = keys.firstNotNullOfOrNull { key ->
    val value = get(key)?.takeIf { it.isJsonPrimitive } ?: return@firstNotNullOfOrNull null
    runCatching { value.asDouble }.getOrNull()
}

fun JsonObject.array(vararg keys: String) = keys.firstNotNullOfOrNull { key ->
    get(key)?.takeIf { it.isJsonArray }?.asJsonArray
}

fun JsonObject.obj(vararg keys: String): JsonObject? = keys.firstNotNullOfOrNull { key ->
    get(key)?.takeIf { it.isJsonObject }?.asJsonObject
}

/**
 * Typed decoding for endpoint contracts whose response model is known.
 *
 * ApiEnvelopes.read() deliberately keeps `data` as raw JSON so an encryption wrapper cannot be
 * mistaken for a valid empty model. Once the shape *is* known (`.agents/knowledge/api-endpoint-contracts.md` §9 lists the entity classes
 * recovered from the business dex), the payload is decoded through that entity class instead of
 * probing a list of guessed key names. A payload that cannot be decoded is an error, never an
 * empty object: callers get the nested field path that broke.
 */
object EntityCodec {
    private val gson = Gson()

    fun <T> decode(element: JsonElement, type: Class<T>, endpoint: String): T {
        val text = element.toString()
        return try {
            gson.fromJson(text, type)
                ?: throw ApiException("$endpoint 的 data 是 null，无法解析为 ${type.simpleName}")
        } catch (error: JsonSyntaxException) {
            throw ApiException(
                "$endpoint 的响应无法按 ${type.simpleName} 解析：${error.message ?: "字段类型不匹配"}",
                cause = error,
            )
        }
    }

    /**
     * Decodes `data` as a single object. `data` must be an object: a missing/wrong payload is
     * reported instead of being decoded into a model whose every field is default.
     */
    fun <T> decodeObject(element: JsonElement?, type: Class<T>, endpoint: String): T {
        val obj = element as? JsonObject
            ?: throw ApiException(
                "$endpoint 的 data 不是 JSON 对象（实际是 ${element?.let(::describe) ?: "缺失"}），契约不匹配",
            )
        return decode(obj, type, endpoint)
    }

    /** Decodes `data` as an array of [type]. An empty array is valid; a non-array is an error. */
    fun <T> decodeArray(element: JsonElement?, type: Class<T>, endpoint: String): List<T> {
        val array = element as? JsonArray
            ?: throw ApiException(
                "$endpoint 的 data 不是 JSON 数组（实际是 ${element?.let(::describe) ?: "缺失"}），契约不匹配",
            )
        val listType = TypeToken.getParameterized(List::class.java, type).type
        val text = array.toString()
        return try {
            gson.fromJson<List<T>>(text, listType)
                ?: throw ApiException("$endpoint 的 data 是 null，无法解析为 List<${type.simpleName}>")
        } catch (error: JsonSyntaxException) {
            throw ApiException(
                "$endpoint 的响应无法按 List<${type.simpleName}> 解析：${error.message ?: "字段类型不匹配"}",
                cause = error,
            )
        }
    }

    /**
     * Errors one step below the object, e.g. "data.baseUserInfo 缺失" instead of letting the
     * whole model come back as null fields.
     */
    fun <T> requireNested(obj: JsonObject, key: String, type: Class<T>, endpoint: String): T {
        val nested = obj.get(key)
            ?: throw ApiException("$endpoint 的响应缺少 $key，无法解析为 ${type.simpleName}")
        return decodeObject(nested, type, endpoint)
    }

    private fun describe(element: JsonElement): String = when {
        element.isJsonNull -> "null"
        element.isJsonArray -> "数组(size=${element.asJsonArray.size()})"
        element.isJsonObject -> "对象"
        element.isJsonPrimitive -> "标量"
        else -> "未知"
    }
}
