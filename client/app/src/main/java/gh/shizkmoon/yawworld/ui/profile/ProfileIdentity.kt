package gh.shizkmoon.yawworld.ui.profile

/**
 * The lines under the nickname on the 我的 tab.
 *
 * Kept as pure functions so the blank-handling is unit-tested without Compose: when the identity
 * parts are unknown the line collapses to `null` and the caller renders nothing. A blank student
 * number is never rendered — the login screen used to put the account (a phone number) there, and
 * an empty segment next to the year reads just as wrong.
 */
object ProfileIdentity {
    /**
     * `2025 · 20231234`, or just the number when it already carries the year.
     *
     * The year is dropped when the number contains it, because the identity card prints the school
     * and this line side by side and the same year twice reads as two different fields.
     */
    fun line(enrollmentYear: String?, studentNo: String?): String? {
        val number = studentNo?.takeIf(String::isNotBlank) ?: return null
        val year = enrollmentYear?.takeIf(String::isNotBlank)?.takeUnless(number::contains)
        return listOfNotNull(year, number).joinToString(" · ")
    }

    /**
     * 姓名 + 性别 as one line: `李四 · 男`.
     *
     * The real name is only repeated when the nickname hides it (the live acceptance found the
     * page showing `nickname` alone); an account with no nickname keeps `name` as its title and
     * does not print it twice. The gender rides here because the uid is an expanded row below —
     * the server's own value, never masked (2026-11-25 field layout decision).
     */
    fun identityLine(realName: String?, displayName: String?, genderLabel: String?): String? {
        val name = realName?.takeIf(String::isNotBlank)
            ?.takeUnless { it == displayName?.trim() }
        val gender = genderLabel?.takeIf(String::isNotBlank)
        return listOfNotNull(name, gender).joinToString(" · ").takeIf(String::isNotBlank)
    }
}
