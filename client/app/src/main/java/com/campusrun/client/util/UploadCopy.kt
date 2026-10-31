package com.campusrun.client.util

/**
 * Every user-visible statement about whether a run leaves the phone.
 *
 * The upload chain became real (gate → OBS → `save/record`) while four screens kept promising the
 * opposite, and the FINISHED panel said "待上传（会自动重试）" in demo mode, where no queue exists
 * at all. The fix is not only new words: the words live in one object so a screen cannot drift
 * back to a claim the build cannot keep. Each string is either true in every build or switches on
 * [isLive] — never one unconditional claim that nothing is sent.
 *
 * Rules encoded here:
 * - demo (`isLive == false`): nothing is ever sent; say so.
 * - live: the queue sends it; a failure stays on the device and retries.
 * - a finished run with no samples is never sent, in either build — the queue refuses it.
 *
 * The FINISHED lines are single-line and at most [MAX_STATUS_CHARS] characters: on a 360×740 phone
 * the finished panel has no room for a second line without eating the 16 dp gap above the nav bar.
 */
object UploadCopy {
    /** Every FINISHED status line fits this many characters on one line at 360 dp. */
    const val MAX_STATUS_CHARS = 16

    /** A finished run whose track is empty: nothing was, or ever will be, sent. */
    const val STATUS_NO_TRACK = "本次无轨迹·未上传"

    /** Demo build, or no queue: the record exists only on this phone. */
    const val STATUS_LOCAL_ONLY = "已存本机·未上传"

    /** Live build, queued and retrying on its own. */
    const val STATUS_PENDING = "待上传·自动重试"

    /** The one word the FINISHED strip and the finished panel use for "the server has it". */
    const val WORD_UPLOADED = "已上传"

    /** The one word for every state where the server does not have it (yet). */
    const val WORD_NOT_UPLOADED = "未上传"

    /** Live build, the server has it. */
    const val STATUS_UPLOADED = WORD_UPLOADED

    /** Live build, refused or out of retries; tapping opens the detail sheet with the sentence. */
    const val STATUS_FAILED = "上传失败·点击重试"

    /** 「关于」 dialog footer, under the version + channel line. */
    fun aboutFooter(isLive: Boolean): String =
        if (isLive) "已按官方链路上传，失败会自动重试" else "本地演示，不会上传"

    /** The 跑步记录 page subtitle: what this list is, and what leaves the phone. */
    fun historySummary(isLive: Boolean): String =
        if (isLive) {
            "本机记录 · 已上传的可在课程里查到"
        } else {
            "只留在这台设备上 · 本地演示，不会上传"
        }

    /** The 我的 → 跑步记录 row subtitle. */
    fun historyRowSubtitle(isLive: Boolean): String =
        if (isLive) "已上传的可在课程里查到" else "本地演示，不会上传"

    /**
     * Pill for one saved run in 跑步记录 — the same five rules as the FINISHED panel, in one word.
     *
     * [hasSamples] is false for a record with an empty track, which was never sendable; [isLive] is
     * false in the demo build, which has no queue at all. Both cases say 未上传 rather than 待上传,
     * because there is no queue entry to wait on. The pill it replaced (the retired device-only
     * wording) said nothing about the records the server already had.
     */
    fun runPill(
        isLive: Boolean,
        hasSamples: Boolean,
        uploaded: Boolean,
        refused: Boolean,
    ): String = when {
        !hasSamples || !isLive -> "未上传"
        uploaded -> "已上传"
        refused -> "上传失败"
        else -> "待上传"
    }
}
