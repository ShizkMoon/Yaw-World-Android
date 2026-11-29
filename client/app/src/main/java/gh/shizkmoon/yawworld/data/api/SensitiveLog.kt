package gh.shizkmoon.yawworld.data.api

/**
 * Keeps debug logs useful without writing credentials, session identifiers or real names to
 * logcat.
 *
 * `name` / `teacherName` / `className` / `alias` are here because the API returns real personal
 * names under those keys; `telephone` and `psign` (the user's signature line) are equally
 * identifying. `studentNo` covers the 学号 the login contract can carry.
 */
object SensitiveLog {
    private val sensitiveKeys = setOf(
        "token",
        "accessToken",
        "access_token",
        "tokenSign",
        "Authorization",
        "uid",
        "username",
        "account",
        "password",
        "studentNo",
        "nickname",
        "DeviceId",
        "nonce",
        "name",
        "teacherName",
        "className",
        "telephone",
        "psign",
        "alias",
    )

    private val jsonValue = Regex(
        """(?i)("(?:${sensitiveKeys.joinToString("|")})"\s*:\s*)("(?:\\.|[^"\\])*"|-?\d+(?:\.\d+)?|true|false|null)""",
    )

    fun redactJson(body: String): String = jsonValue.replace(body) { match ->
        match.groupValues[1] + "\"***\""
    }

    fun redactHeaderValue(name: String, value: String): String =
        if (sensitiveKeys.any { it.equals(name, ignoreCase = true) }) "***" else value
}
