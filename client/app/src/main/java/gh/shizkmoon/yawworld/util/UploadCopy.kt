package gh.shizkmoon.yawworld.util

/**
 * Every user-visible statement about whether a run leaves the phone.
 *
 * The upload chain became real (gate → OBS → `save/record`) while four screens kept promising the
 * opposite, and the FINISHED panel promised auto-retry even when no queue existed behind the
 * state. The fix is not only new words: the words live in one object so a screen cannot drift
 * back to a claim the build cannot keep. Each string is either true in every build or switches on
 * whether an upload channel exists — never one unconditional claim that nothing is sent.
 *
 * Rules encoded here:
 * - no upload channel (`isLive == false`): nothing is ever sent; say so.
 * - otherwise: the queue sends it; a failure stays on the device and retries.
 * - a finished run with no samples is never sent, in either case — the queue refuses it.
 *
 * The FINISHED lines are single-line and at most [MAX_STATUS_CHARS] characters: on a 360×740 phone
 * the finished panel has no room for a second line without eating the 16 dp gap above the nav bar.
 */
object UploadCopy {
    /** Every FINISHED status line fits this many characters on one line at 360 dp. */
    const val MAX_STATUS_CHARS = 16

    /** A finished run whose track is empty: nothing was, or ever will be, sent. */
    const val STATUS_NO_TRACK = "本次无轨迹·未上传"

    /** No upload channel (`isLive == false`): the record exists only on this phone. */
    const val STATUS_LOCAL_ONLY = "已存本机·未上传"

    /** Queued and retrying on its own. */
    const val STATUS_PENDING = "待上传·自动重试"

    /**
     * Below the official 30 s / 100 m bound (`OutdoorRunViewModel.finishRun`): the official client
     * builds no packet at all, so this one is kept and there is nothing to retry.
     */
    const val STATUS_TOO_SHORT = "太短·不上传"

    /** The one word the FINISHED strip and the finished panel use for "the server has it". */
    const val WORD_UPLOADED = "已上传"

    /** The one word for every state where the server does not have it (yet). */
    const val WORD_NOT_UPLOADED = "未上传"

    /** The server has it. */
    const val STATUS_UPLOADED = WORD_UPLOADED

    /** Refused or out of retries; tapping opens the detail sheet with the sentence. */
    const val STATUS_FAILED = "上传失败·点击重试"

}
