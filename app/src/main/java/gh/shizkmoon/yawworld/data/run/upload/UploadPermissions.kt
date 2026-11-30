package gh.shizkmoon.yawworld.data.run.upload

import android.Manifest

/**
 * `SportRecord.unauthorized` 的取值，与官方在建记录时算一次的口径一致。
 *
 * 官方 `OooOo.java:448`：
 *
 * ```java
 * setUnauthorized(((XxPermissionHelper.OooO00o(..., Arrays.asList(OooOo0o()))
 *     && XxPermissionHelper.OooO0O0(..., "android.permission.ACCESS_BACKGROUND_LOCATION"))
 *     ? 1 : 0) ^ 1);
 * ```
 *
 * 展开就是：三个权限**全部**授予 → `1 ^ 1 = 0`；缺任何一个 → `0 ^ 1 = 1`。它是「记录不完整」的
 * 标记，不是「有权限 = 1」的开关。
 */
object UploadPermissions {
    /**
     * 官方判定读取的三个权限，顺序与来源一致：
     * 前两个是 `XxPermissionHelper.java:270` 的 `OooO0oO(false)`（`OooOo.java:46-48` 调它；
     * `false` 表示**不带** `CAMERA`），第三个是 `OooOo.java:448` 里 `&&` 的后台定位。
     */
    val SIGNED: List<String> = listOf(
        Manifest.permission.ACTIVITY_RECOGNITION,
        Manifest.permission.MANAGE_EXTERNAL_STORAGE,
        Manifest.permission.ACCESS_BACKGROUND_LOCATION,
    )

    /**
     * `SportRecord.unauthorized`：三个权限**全部**授予 ⇒ 0，否则 1（`OooOo.java:448`）。
     *
     * [granted] 把「查一个权限」注入进来，本对象因此不碰 `Context`，可以在 JVM 单测里直接验。
     * `MANAGE_EXTERNAL_STORAGE`(API 30) / `ACCESS_BACKGROUND_LOCATION`(API 29) 的常量是编译期
     * 内联的 `static final String`，`minSdk = 26` 引用它们不会触发 `NewApi`。
     */
    fun unauthorized(granted: (String) -> Boolean): Int = if (SIGNED.all(granted)) 0 else 1
}
