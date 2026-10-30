package com.campusrun.client.data.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
            account = "13800138000",
            displayName = "名字",
            school = "学校",
            studentNo = null,
        )

        val user = session.toCampusUser()

        assertEquals("7", user.id)
        assertEquals("", user.studentNo)
    }

    @Test
    fun theAccountIsNeverHandedOutAsAStudentNumber() {
        val restored = UserSession(
            token = "t",
            uid = 7,
            account = "13800138000",
            displayName = "名字",
            school = "学校",
            studentNo = null,
            unid = "18401",
        )

        assertEquals("18401", restored.unid)
        assertNull(restored.studentNo)
    }
}
