package gh.shizkmoon.yawworld.data.session

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * `SessionStore` parses the persisted JSON with the same `UserSession` shape the app writes, so
 * its restore rules are pinned here without a `Context`: an old record with the account in
 * `studentNo` (or no `studentNo` at all) must still restore.
 */
class UserSessionTest {
    @Test
    fun aSessionWithoutAStudentNumberStillBecomesACampusUser() {
        val session = UserSession(
            token = "t",
            uid = 7,
            account = "13900000000",
            displayName = "名字",
            school = "学校",
            studentNo = null,
        )

        val user = session.toCampusUser()

        assertEquals("7", user.id)
        assertEquals("", user.studentNo)
    }
}
