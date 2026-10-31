package com.campusrun.client.util

/**
 * The two build facts 关于 is allowed to show, and nothing else.
 *
 * There used to be a `footer()` here that glued the product name, the version, the build type and
 * the channel into "校园跑 0.2.0 · debug · Live 接口" and printed it under 我的. Four pieces of
 * developer information on a page whose subject is the runner: the name is on the launcher icon,
 * and the other three belong in 关于, in pieces, where someone looks for them on purpose.
 *
 * `versionName` ("0.2.0-live") and the debug suffix ("-debug") are two independent axes — where the
 * data comes from, and how the binary was built — so they are never concatenated into one word.
 */
object BuildLabels {
    /** Channel badges in 关于: which endpoint this build talks to. */
    const val CHANNEL_LIVE = "Live 接口"
    const val CHANNEL_DEMO = "本地演示"

    /** "0.2.0-live-debug" -> "0.2.0"; "0.2.0-demo-debug" -> "0.2.0". */
    fun version(versionName: String): String =
        versionName
            .substringBefore('-')
            .ifBlank { versionName }

    /** "debug" / "release", shown beside the version in 关于 as its own word. */
    fun buildType(isDebug: Boolean): String = if (isDebug) "debug" else "release"
}
