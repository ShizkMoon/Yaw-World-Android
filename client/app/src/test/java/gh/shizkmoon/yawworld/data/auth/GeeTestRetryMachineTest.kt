package gh.shizkmoon.yawworld.data.auth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GeeTestRetryMachineTest {
    @Test
    fun `three attempts then exhausted`() {
        val state = GeeTestRetryState()
        repeat(GeeTestRetryState.DEFAULT_MAX_ATTEMPTS) { index ->
            val ready = GeeTestRetryMachine.onChallengeReady(state, autoEnabled = true)
            assertFalse("attempt $index should run", ready.settled)
            assertEquals(index + 1, state.attempts)
            val failed = GeeTestRetryMachine.onAttemptFailed(state, autoEnabled = true)
            assertEquals(index + 1 < GeeTestRetryState.DEFAULT_MAX_ATTEMPTS, failed.reload)
        }
        assertTrue(state.isSettled)
        assertEquals(GeeTestRetryState.Status.Exhausted, state.status)

        val late = GeeTestRetryMachine.onChallengeReady(state, autoEnabled = true)
        assertTrue("no fourth attempt", late.settled)
        assertEquals(3, state.attempts)
    }

    @Test
    fun `auto off hands the slider to the user immediately`() {
        val state = GeeTestRetryState()
        val ready = GeeTestRetryMachine.onChallengeReady(state, autoEnabled = false)
        assertTrue(ready.settled)
        assertFalse(ready.reload)
        assertTrue(state.isManual)
        assertEquals(0, state.attempts)
    }

    @Test
    fun `flipping auto off mid-flight stops the reload loop`() {
        val state = GeeTestRetryState()
        GeeTestRetryMachine.onChallengeReady(state, autoEnabled = true)
        val step = GeeTestRetryMachine.onAttemptFailed(state, autoEnabled = false)
        assertTrue(step.settled)
        assertFalse(step.reload)
        assertTrue(state.isManual)
    }

    @Test
    fun `reset restarts the cycle when auto comes back on`() {
        val state = GeeTestRetryState()
        repeat(3) {
            GeeTestRetryMachine.onChallengeReady(state, autoEnabled = true)
            GeeTestRetryMachine.onAttemptFailed(state, autoEnabled = true)
        }
        assertTrue(state.isSettled)

        state.reset()
        assertEquals(0, state.attempts)
        assertEquals(GeeTestRetryState.Status.Idle, state.status)
        assertFalse(GeeTestRetryMachine.onChallengeReady(state, autoEnabled = true).settled)
    }

    @Test
    fun `a manual hand-over is not undone by exhaustion`() {
        val state = GeeTestRetryState()
        GeeTestRetryMachine.onUserTookOver(state)
        state.markExhausted()
        assertTrue(state.isManual)
        assertFalse(state.isSettled.not())
    }

    @Test
    fun `custom attempt budget is respected`() {
        val state = GeeTestRetryState(maxAttempts = 1)
        assertFalse(GeeTestRetryMachine.onChallengeReady(state, autoEnabled = true).settled)
        val failed = GeeTestRetryMachine.onAttemptFailed(state, autoEnabled = true)
        assertFalse(failed.reload)
        assertTrue(failed.settled)
    }
}
