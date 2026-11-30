package gh.shizkmoon.yawworld.data.api

import com.google.gson.JsonObject
import com.google.gson.JsonParser

/**
 * core 的 FFI 一律「一份 JSON 文档进、一份 JSON 文档出」，薄壳只剩两件事：拼请求、读字段。
 *
 * 这两个函数是那两件事的唯一一处。`{"error":..}` 与坏文本都退成空对象/空串，与 core 的约定
 * 一致（失败时字段本来就不存在），薄壳因此不必再各自判一遍。
 */
internal fun coreRequest(build: JsonObject.() -> Unit): String =
    JsonObject().apply(build).toString()

/** core 的回答读成对象；不是 JSON 对象就是空对象，不抛。 */
internal fun coreAnswer(answer: String): JsonObject =
    runCatching { JsonParser.parseString(answer) }.getOrNull()
        ?.takeIf { it.isJsonObject }?.asJsonObject
        ?: JsonObject()

/** 缺键、`null`、非原始值都算空串，与 Gson 的 `get(key)?.asString` 同义。 */
internal fun JsonObject.textAt(key: String): String {
    val value = get(key) ?: return ""
    if (value.isJsonNull || !value.isJsonPrimitive) return ""
    return value.asString
}
