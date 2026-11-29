package gh.shizkmoon.yawworld.data.run.upload

import android.Manifest
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * `SportRecord.unauthorized` 的判定：`OooOo.java:448`
 * `((ACTIVITY_RECOGNITION && MANAGE_EXTERNAL_STORAGE && ACCESS_BACKGROUND_LOCATION 全 granted) ? 1 : 0) ^ 1`。
 *
 * 三个权限缺一不可，缺任何一个都是 1（记录不完整），全给才是 0。
 */
class UploadPermissionsTest {
    private val recognition = Manifest.permission.ACTIVITY_RECOGNITION
    private val storage = Manifest.permission.MANAGE_EXTERNAL_STORAGE
    private val background = Manifest.permission.ACCESS_BACKGROUND_LOCATION

    private fun grantedOf(vararg granted: String): (String) -> Boolean = { it in granted }

    @Test
    fun allThreeGrantedIsZero() {
        assertEquals(0, UploadPermissions.unauthorized(grantedOf(recognition, storage, background)))
    }

    @Test
    fun missingAnyOneIsOne() {
        assertEquals(1, UploadPermissions.unauthorized(grantedOf(storage, background)))
        assertEquals(1, UploadPermissions.unauthorized(grantedOf(recognition, background)))
        assertEquals(1, UploadPermissions.unauthorized(grantedOf(recognition, storage)))
    }

    @Test
    fun noneGrantedIsOne() {
        assertEquals(1, UploadPermissions.unauthorized(grantedOf()))
    }

    /** `XxPermissionHelper.java:270` 的清单是这两条 + `OooOo.java:448` 的后台定位，不含 CAMERA。 */
    @Test
    fun theSignedSetIsExactlyTheThreeOfficialPermissions() {
        assertEquals(
            listOf(recognition, storage, background),
            UploadPermissions.SIGNED,
        )
    }
}
