package com.campusrun.client.ui.profile

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The identity lines under the nickname on 我的.
 *
 * Defect 4 of the live acceptance: the login response carries no 学号, the repository used to fill
 * it with the login account (an 11-digit phone number), and the line rendered "2025 · 13*******".
 * The fix is two-sided — the login no longer invents a student number (pinned in
 * `RemoteAuthRepositoryTest`) and this line renders nothing while there is none.
 *
 * Defect "姓名/uid 无处展示": the tab now prints `name` when the nickname does not already show it,
 * and the account id only in masked form.
 */
class ProfileIdentityTest {
    @Test
    fun yearAndStudentNumberAreJoined() {
        assertEquals("2025 · 20231234", ProfileIdentity.line("2025", "20231234"))
    }

    @Test
    fun noStudentNumberMeansNoLineAtAll() {
        assertNull(ProfileIdentity.line(null, ""))
        assertNull(ProfileIdentity.line("", "  "))
        assertNull(ProfileIdentity.line(null, null))
    }

    @Test
    fun aYearWithoutAStudentNumberDoesNotRenderAnEmptySlot() {
        assertNull(ProfileIdentity.line("2025", null))
        assertNull(ProfileIdentity.line("2025", ""))
    }

    @Test
    fun aStudentNumberWithoutAYearStillRenders() {
        assertEquals("20231234", ProfileIdentity.line(null, "20231234"))
    }

    /**
     * The demo account's 学号 was once the string "2024 级 · 计算机学院", so the card read
     * `江城大学 · 2024 级 · 计算机学院` on one line and `学号 2024 级 · 计算机学院` on the next.
     * The data is a number now, but a server that puts 院系 in this field still must not make the
     * line say the year twice.
     */
    @Test
    fun theYearIsNotRepeatedWhenTheNumberAlreadyCarriesIt() {
        assertEquals("2024 级 · 计算机学院", ProfileIdentity.line("2024", "2024 级 · 计算机学院"))
        assertEquals("2025 · 20231234", ProfileIdentity.line("2025", "20231234"))
    }

    // ---- 姓名 + uid ----------------------------------------------------------------------

    @Test
    fun theRealNameAndTheMaskedUidShareOneLine() {
        assertEquals(
            "李四 · uid 14****09",
            ProfileIdentity.identityLine(realName = "李四", displayName = "阿七", uid = "14865409"),
        )
    }

    @Test
    fun aNicknameThatIsTheRealNameIsNotPrintedTwice() {
        assertEquals(
            "uid 14****09",
            ProfileIdentity.identityLine(realName = "李四", displayName = "李四", uid = "14865409"),
        )
        assertNull(ProfileIdentity.identityLine(realName = "李四", displayName = " 李四 ", uid = null))
    }

    @Test
    fun noNameAndNoUidMeansNoLine() {
        assertNull(ProfileIdentity.identityLine(realName = null, displayName = "阿七", uid = null))
        assertNull(ProfileIdentity.identityLine(realName = "", displayName = "阿七", uid = " "))
        assertNull(ProfileIdentity.identityLine(realName = null, displayName = null, uid = null))
    }

    /** The uid is an account identifier: past the first and last two characters it never shows. */
    @Test
    fun everyUidShapeIsMasked() {
        assertEquals("14****09", ProfileIdentity.maskUid("14865409"))
        assertEquals("1***", ProfileIdentity.maskUid("1234"))
        assertEquals("**", ProfileIdentity.maskUid("12"))
        assertEquals("*", ProfileIdentity.maskUid("7"))
        assertEquals("1***", ProfileIdentity.maskUid("1abc"))
        assertEquals("ab**ef", ProfileIdentity.maskUid("abcdef"))
        assertEquals("10******90", ProfileIdentity.maskUid("1000000090"))
    }
}
