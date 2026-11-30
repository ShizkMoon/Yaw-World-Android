package gh.shizkmoon.yawworld.ui.profile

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
 * The 2026-11-25 layout rework: the identity line is 姓名 + 性别 (the two things a person reads at
 * a glance), and the uid is an expanded row below in the server's own unmasked form — the field
 * layout decision was "除非返回结果就是如此": the wire value shows as-is.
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
     * A server that puts 院系 in the number field must not make the line say the year twice.
     */
    @Test
    fun theYearIsNotRepeatedWhenTheNumberAlreadyCarriesIt() {
        assertEquals("2024 级 · 计算机学院", ProfileIdentity.line("2024", "2024 级 · 计算机学院"))
        assertEquals("2025 · 20231234", ProfileIdentity.line("2025", "20231234"))
    }

    // ---- 姓名 + 性别 ----------------------------------------------------------------------

    @Test
    fun theRealNameAndTheGenderShareOneLine() {
        assertEquals(
            "李四 · 男",
            ProfileIdentity.identityLine(realName = "李四", displayName = "阿七", genderLabel = "男"),
        )
        assertEquals(
            "李四 · 女",
            ProfileIdentity.identityLine(realName = "李四", displayName = "阿七", genderLabel = "女"),
        )
    }

    @Test
    fun aNicknameThatIsTheRealNameIsNotPrintedTwice() {
        assertEquals(
            "男",
            ProfileIdentity.identityLine(realName = "李四", displayName = "李四", genderLabel = "男"),
        )
        assertNull(
            ProfileIdentity.identityLine(realName = "李四", displayName = " 李四 ", genderLabel = null),
        )
    }

    @Test
    fun noNameAndNoGenderMeansNoLine() {
        assertNull(ProfileIdentity.identityLine(realName = null, displayName = "阿七", genderLabel = null))
        assertNull(ProfileIdentity.identityLine(realName = "", displayName = "阿七", genderLabel = ""))
        assertNull(ProfileIdentity.identityLine(realName = null, displayName = null, genderLabel = null))
    }

    /** An unset sex renders no gender, not an empty segment. */
    @Test
    fun aBlankGenderLabelIsDroppedLikeAnEmptyName() {
        assertNull(ProfileIdentity.identityLine(realName = null, displayName = "阿七", genderLabel = "  "))
        assertEquals(
            "李四",
            ProfileIdentity.identityLine(realName = "李四", displayName = "阿七", genderLabel = " "),
        )
    }
}
