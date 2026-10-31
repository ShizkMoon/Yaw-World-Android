package com.campusrun.client.util

/**
 * How the app names itself in the chrome: the top-bar header and the 我的 footer.
 *
 * It used to say 定点跑 ("fixed-destination run") in both places, but the server this client talks
 * to only issues `policy=0/1` (random / sequential) — the destination point endpoint is dead
 * upstream — so the header advertised a mode the app can never deliver here. The words are kept
 * here, not inline in the layout, so a JVM unit test can pin them.
 *
 * `versionName` ("0.2.0-live") and the debug suffix ("-debug") are two independent axes — where the
 * data comes from, and how the binary was built — so concatenating them produced "0.2.0-live-debug",
 * which reads like a build that talks to the server and is also a debug build. The badge in the
 * top bar already answers the live question, so the footer keeps the version clean and adds the
 * build type as a separate, explicit word.
 */
object BuildLabels {
    const val CHANNEL_LIVE = "Live 接口"
    const val CHANNEL_DEMO = "本地演示"

    /** The product name; the run screen's own header uses the same words. */
    const val APP_TITLE = "校园跑"

    /**
     * Subtitle under [APP_TITLE]: what this client is, not a run mode it cannot serve.
     *
     * It reads "校园跑 · 第三方客户端" and sat directly under "校园跑", so the top bar opened with
     * the product name twice. The title already names the app; this line only says what it is.
     */
    const val APP_SUBTITLE = "第三方客户端"

    /** "0.2.0-live-debug" -> "0.2.0"; "0.2.0-demo-debug" -> "0.2.0". */
    fun version(versionName: String): String =
        versionName
            .substringBefore('-')
            .ifBlank { versionName }

    /** "debug" / "release", appended to the footer so a screenshot shows which build it is. */
    fun buildType(isDebug: Boolean): String = if (isDebug) "debug" else "release"

    /**
     * Version + build type + channel, and nothing about the track: whether a run is sent is a
     * property of the channel, so the footer asks [UploadCopy] instead of hard-coding a claim that
     * was false in Live builds.
     */
    fun footer(versionName: String, isDebug: Boolean, isLive: Boolean): String =
        "$APP_TITLE ${version(versionName)} · ${buildType(isDebug)} · " +
            "${if (isLive) CHANNEL_LIVE else CHANNEL_DEMO}"
}
