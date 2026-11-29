package gh.shizkmoon.yawworld.data.auth

import com.google.gson.JsonParser

/**
 * GeeTest v4 slider result as posted by the bundled page (`type: "result"`). The four fields are
 * the exact keys `GeeTestHelper` accepted from the official SDK and forwarded to
 * `api/v70270/security/geevalidate`.
 */
object GeeTestPayload {
    fun parse(rawResult: String): Result<GeeTestChallenge> = runCatching {
        val data = JsonParser.parseString(rawResult).asJsonObject
        fun required(key: String): String = data.get(key)
            ?.takeIf { it.isJsonPrimitive }
            ?.asString
            ?.takeIf(String::isNotBlank)
            ?: error("验证码结果缺少 $key")

        GeeTestChallenge(
            lotNumber = required("lot_number"),
            captchaOutput = required("captcha_output"),
            passToken = required("pass_token"),
            genTime = required("gen_time"),
        )
    }
}
