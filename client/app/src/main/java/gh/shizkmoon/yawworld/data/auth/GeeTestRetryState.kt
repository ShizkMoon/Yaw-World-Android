package gh.shizkmoon.yawworld.data.auth

/**
 * Retry bookkeeping for the GeeTest slider automation. One challenge load counts as one attempt;
 * a failure (no reliable notch, injection not acknowledged, or no result before the watchdog)
 * reloads the page for the next attempt until [maxAttempts] is spent, after which the manual
 * slider is the only way forward.
 *
 * Deliberately free of Android types so the whole cycle is unit-tested.
 */
class GeeTestRetryState(
    val maxAttempts: Int = DEFAULT_MAX_ATTEMPTS,
) {
    var attempts: Int = 0
        private set
    var status: Status = Status.Idle
        private set

    enum class Status {
        Idle,

        /** A challenge is on screen and the automatic path owns it. */
        Solving,

        /** The challenge failed; a fresh page load is in flight. */
        Retrying,

        /** Every automatic attempt was spent; only a manual drag can finish. */
        Exhausted,

        /** The user took over (switch off or touched the slider). */
        Manual,
    }

    val isManual: Boolean get() = status == Status.Manual
    val isSettled: Boolean
        get() = status == Status.Exhausted || status == Status.Manual

    fun canStartAttempt(): Boolean = !isManual && attempts < maxAttempts

    /** Registers a fresh challenge. Returns false when no automatic attempt should run. */
    fun beginAttempt(): Boolean {
        if (!canStartAttempt()) {
            if (!isManual) status = Status.Exhausted
            return false
        }
        attempts += 1
        status = Status.Solving
        return true
    }

    /** Records a failed attempt; true when another page load is worth doing. */
    fun recordFailure(): Boolean {
        if (isManual) return false
        if (attempts >= maxAttempts) {
            status = Status.Exhausted
            return false
        }
        status = Status.Retrying
        return true
    }

    /** Restarts the automatic cycle (used when the user flips auto back on). */
    fun reset() {
        attempts = 0
        status = Status.Idle
    }

    fun markSettled() {
        if (status == Status.Idle) status = Status.Solving
    }

    fun markExhausted() {
        if (!isManual) status = Status.Exhausted
    }

    fun handOverToUser() {
        status = Status.Manual
    }

    companion object {
        const val DEFAULT_MAX_ATTEMPTS = 3
        const val DEFAULT_TIMEOUT_MILLIS = 8_000L
    }
}

/** Glue between the page bridge and [GeeTestRetryState]. One implementation, two call sites. */
object GeeTestRetryMachine {
    /** @param reload whether the page must be reloaded; @param settled whether to stop automating. */
    data class Step(val reload: Boolean, val settled: Boolean)

    /** The page reported `ready`: a new challenge exists (first load or after a reload). */
    fun onChallengeReady(state: GeeTestRetryState, autoEnabled: Boolean): Step {
        if (!autoEnabled) {
            state.handOverToUser()
            return Step(reload = false, settled = true)
        }
        if (!state.beginAttempt()) {
            return Step(reload = false, settled = true)
        }
        return Step(reload = false, settled = false)
    }

    /** This challenge did not produce a result. */
    fun onAttemptFailed(state: GeeTestRetryState, autoEnabled: Boolean): Step {
        if (!autoEnabled) {
            state.handOverToUser()
            return Step(reload = false, settled = true)
        }
        val retry = state.recordFailure()
        return Step(reload = retry, settled = !retry)
    }

    fun onUserTookOver(state: GeeTestRetryState): Step {
        state.handOverToUser()
        return Step(reload = false, settled = true)
    }
}
