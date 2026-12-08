package gh.shizkmoon.yawworld.data.profile

import gh.shizkmoon.yawworld.data.model.entity.BaseUserInfoEntity
import gh.shizkmoon.yawworld.data.model.entity.SingleSemesterRunInfo
import gh.shizkmoon.yawworld.data.model.entity.UserInfo
import com.google.gson.Gson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `UserInfo` (57 fields) → the 我的 tab, and `SingleSemesterRunInfo` → [SemesterSummary].
 *
 * The point of these tests is that the tab reads the *real* field names: `nickname`, `depart`,
 * `campusName`, `username`, `enrollmentYear` — not the `schoolName`/`studentNo` guesses the
 * dex-stripped era used.
 */
class ProfileMappingTest {
    private val gson = Gson()

    private val sessionFallback = ProfileUser(
        displayName = "登录名",
        campusName = "登录时的校区",
        username = "登录时的学号",
    )

    private fun userInfo(json: String): UserInfo = gson.fromJson(json, UserInfo::class.java)

    @Test
    fun userInfoFillsEveryProfileFieldFromTheEntity() {
        val user = userInfo(
            """
            {
              "uid": 4321,
              "nickname": "李四同学",
              "nick": "小李",
              "name": "李四",
              "campusName": "东湖校区",
              "depart": "体育学院",
              "username": "20230001",
              "enrollmentYear": 2023
            }
            """.trimIndent(),
        )

        val profile = ProfileMapping.fromUserInfo(user, sessionFallback)

        assertEquals("李四同学", profile.displayName)
        assertEquals("东湖校区", profile.campusName)
        assertEquals("体育学院", profile.department)
        assertEquals("东湖校区", profile.campus)
        assertEquals("20230001", profile.username)
        assertEquals("2023", profile.enrollmentYear)
    }

    @Test
    fun displayNameFallsBackNickThenName() {
        val nick = ProfileMapping.fromUserInfo(
            userInfo("""{"uid": 1, "nick": "小李", "name": "李四"}"""),
            sessionFallback,
        )
        assertEquals("小李", nick.displayName)

        val name = ProfileMapping.fromUserInfo(
            userInfo("""{"uid": 1, "name": "李四"}"""),
            sessionFallback,
        )
        assertEquals("李四", name.displayName)

        val blank = ProfileMapping.fromUserInfo(
            userInfo("""{"uid": 1, "nickname": "  ", "nick": ""}"""),
            sessionFallback,
        )
        assertEquals("登录名", blank.displayName)
    }

    @Test
    fun missingStudentNumberKeepsTheSessionValueInsteadOfBlank() {
        val profile = ProfileMapping.fromUserInfo(
            userInfo("""{"uid": 1, "nickname": "李四"}"""),
            sessionFallback,
        )

        assertEquals("登录时的学号", profile.username)
        assertEquals("登录时的校区", profile.campusName)
        assertNull(profile.department)
        assertNull(profile.enrollmentYear)
    }

    /**
     * The live acceptance (§4) found the page showing neither the real name nor the uid: `name`
     * was never mapped and `uid` was decoded but unused. Both now come from `user/info`.
     */
    @Test
    fun userInfoCarriesTheRealNameAndTheStringUid() {
        val profile = ProfileMapping.fromUserInfo(
            userInfo("""{"uid": "14865409", "nickname": "阿七", "name": "李四"}"""),
            sessionFallback,
        )

        assertEquals("阿七", profile.displayName)
        assertEquals("李四", profile.name)
        assertEquals("14865409", profile.uid)
    }

    @Test
    fun baseUserInfoCarriesTheNameAsTheRealNameAndOnlyItsUid() {
        val base = gson.fromJson(
            """{"name": "李四", "uid": "14865409", "enrollmentYear": 2025}""",
            BaseUserInfoEntity::class.java,
        )

        val profile = ProfileMapping.fromBaseUserInfo(base, sessionFallback)

        assertEquals("李四", profile.displayName)
        assertEquals("李四", profile.name)
        assertEquals("14865409", profile.uid)
        assertEquals("2025", profile.enrollmentYear)
    }

    @Test
    fun aMissingUidKeepsTheSessionOne() {
        val profile = ProfileMapping.fromUserInfo(
            userInfo("""{"nickname": "阿七"}"""),
            sessionFallback.copy(uid = "98765432"),
        )

        assertEquals("98765432", profile.uid)
        assertNull(profile.name)
    }

    @Test
    fun enrollmentYearZeroMeansUnset() {
        val profile = ProfileMapping.fromUserInfo(
            userInfo("""{"uid": 1, "enrollmentYear": 0}"""),
            sessionFallback,
        )

        assertNull(profile.enrollmentYear)
    }

    @Test
    fun baseUserInfoKeepsTheSessionStudentNumber() {
        val base = gson.fromJson(
            """
            {
              "name": "李四",
              "campusName": "东湖校区",
              "departmentName": "体育学院",
              "enrollmentYear": 2023,
              "uid": 4321
            }
            """.trimIndent(),
            BaseUserInfoEntity::class.java,
        )

        val profile = ProfileMapping.fromBaseUserInfo(base, sessionFallback)

        assertEquals("李四", profile.displayName)
        assertEquals("东湖校区", profile.campusName)
        assertEquals("体育学院", profile.department)
        // BaseUserInfoEntity has no student number at all.
        assertEquals("登录时的学号", profile.username)
        assertEquals("2023", profile.enrollmentYear)
    }
}
