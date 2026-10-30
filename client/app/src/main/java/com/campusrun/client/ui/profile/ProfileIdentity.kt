package com.campusrun.client.ui.profile

/**
 * The lines under the nickname on the 我的 tab.
 *
 * Kept as pure functions so the blank-handling is unit-tested without Compose: when neither the
 * enrolment year nor a real student number is known the whole line collapses to `null` and the
 * caller renders nothing. A blank student number is never rendered — the login screen used to put
 * the account (a phone number) there, and an empty segment next to the year reads just as wrong.
 */
object ProfileIdentity {
    fun line(enrollmentYear: String?, studentNo: String?): String? {
        val number = studentNo?.takeIf(String::isNotBlank) ?: return null
        val year = enrollmentYear?.takeIf(String::isNotBlank)
        return listOfNotNull(year, number).joinToString(" · ")
    }

    /**
     * 姓名 + uid as one line: `李四 · uid 14****09`.
     *
     * The real name is only repeated when the nickname hides it (the live acceptance found the
     * page showing `nickname` alone); an account with no nickname keeps `name` as its title and
     * does not print it twice. The uid is always masked — it identifies the account on every
     * request, and the tab never needs the full value.
     */
    fun identityLine(realName: String?, displayName: String?, uid: String?): String? {
        val name = realName?.takeIf(String::isNotBlank)
            ?.takeUnless { it == displayName?.trim() }
        val account = uid?.takeIf(String::isNotBlank)?.let { "uid ${maskUid(it)}" }
        return listOfNotNull(name, account).joinToString(" · ").takeIf(String::isNotBlank)
    }

    /**
     * `14865409` → `14****09`. Short values (≤ 4 chars) keep only the first character so the mask
     * never reveals more than it hides.
     */
    fun maskUid(uid: String): String {
        val trimmed = uid.trim()
        return when {
            trimmed.length <= 2 -> "*".repeat(trimmed.length)
            trimmed.length <= 4 -> trimmed.first() + "*".repeat(trimmed.length - 1)
            else -> trimmed.take(2) + "*".repeat(trimmed.length - 4) + trimmed.takeLast(2)
        }
    }
}
