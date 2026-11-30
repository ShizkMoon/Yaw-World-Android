package gh.shizkmoon.yawworld.ui.auth

import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import gh.shizkmoon.yawworld.data.auth.GeeTestDrag
import java.util.Random

/**
 * Drags the GeeTest slider with real MotionEvents, posted on the view's own looper.
 *
 * Why not `element.dispatchEvent`: the GeeTest v4 SDK binds `pointerdown/pointermove/pointerup`
 * and ignores untrusted (script-dispatched) events, so a pure-JS drag moves the picture but never
 * reaches `/verify`. MotionEvents delivered through `dispatchTouchEvent` arrive as trusted input,
 * which is why the notch detection stays in JS while the drag is native.
 *
 * The slider only moves right: pulling it back does nothing, so an overshoot is unrecoverable and
 * ends the attempt. The drag is therefore a closed loop that approaches the notch from the left —
 * after every short move the page's live slice position is read back and the next step covers a
 * fraction of what is still missing, so the pointer stops on the notch instead of sailing past it.
 * Action, not time, drives the release: the last step lands inside the tolerance and then
 * ACTION_UP is sent.
 */
class GeeTestTouchInjector(
    private val view: View,
    private val random: Random = Random(),
) {
    @Volatile
    var isInjecting: Boolean = false
        private set

    /**
     * One press-drag-release; callbacks arrive on the view's looper.
     *
     * @param remainingCss distance left to travel to the notch, in page CSS px; return null to
     *   abort (the attempt was solved, timed out, or the page reloaded)
     * @param scale page CSS px -> view px
     */
    fun drag(
        startX: Float,
        startY: Float,
        remainingCss: () -> Float?,
        scale: Float,
        onFinished: () -> Unit,
    ) {
        if (isInjecting) return
        isInjecting = true
        var pointer = startX
        var target = startX
        var steps = 0
        var idle = 0
        var repressed = false
        var lastError = Float.MAX_VALUE
        val phase = random.nextDouble() * Math.PI * 2
        val deadline = SystemClock.uptimeMillis() + 7000

        fun finish(up: Boolean) {
            if (up) {
                send(MotionEvent.ACTION_UP, pointer, startY)
            } else {
                send(MotionEvent.ACTION_CANCEL, pointer, startY)
            }
            isInjecting = false
            onFinished()
        }

        fun step() {
            if (!isInjecting) return
            steps += 1
            val remaining = remainingCss()
            if (remaining == null) {
                finish(up = false)
                return
            }
            val errorCss = remaining
            if (errorCss <= TOLERANCE_CSS) {
                finish(up = true)
                return
            }
            if (SystemClock.uptimeMillis() > deadline) {
                // Give the SDK a last chance with the pointer where it is rather than cancelling.
                finish(up = true)
                return
            }

            // Close the remaining distance geometrically: a hand slows down as it nears the notch.
            val stepPx = (GeeTestDrag.dragDistanceTo(errorCss, 0f, scale) * APPROACH)
                .coerceIn(2f, MAX_STEP_CSS * scale)
            target += stepPx
            pointer += stepPx
            val travelled = target - startX
            val wobble = (Math.sin(steps * 0.4 + phase) * (0.5 + random.nextFloat() * 0.5) *
                (1 - (travelled / (travelled + 200f))).coerceIn(0f, 1f)).toFloat()
            send(MotionEvent.ACTION_MOVE, pointer, startY + wobble)

            // The press sometimes misses the handle: the slice never moves. Re-press once while
            // the pointer is still near the handle's start, otherwise the attempt is lost.
            if (errorCss >= lastError - 0.4f) {
                idle += 1
            } else {
                idle = 0
            }
            lastError = errorCss
            if (idle >= 6 && !repressed && travelled < 40f) {
                repressed = true
                idle = 0
                send(MotionEvent.ACTION_UP, pointer, startY)
                pointer = startX
                target = startX
                send(MotionEvent.ACTION_DOWN, startX, startY)
            }
            view.postDelayed(::step, 26L + random.nextInt(20))
        }

        send(MotionEvent.ACTION_DOWN, startX, startY)
        view.postDelayed(::step, 40L + random.nextInt(30))
    }

    private fun send(action: Int, x: Float, y: Float) {
        // eventTime == uptime keeps the pointer record monotonic; scheduled steps drift.
        val now = SystemClock.uptimeMillis()
        val event = MotionEvent.obtain(now, now, action, x, y, 0)
        event.setSource(InputDevice.SOURCE_TOUCHSCREEN)
        try {
            view.dispatchTouchEvent(event)
        } finally {
            event.recycle()
        }
    }

    private companion object {
        /** Release within this distance of the notch, in page CSS px. */
        const val TOLERANCE_CSS = 2.5f
        /** Fraction of the remaining distance covered by one move. */
        const val APPROACH = 0.55f
        const val MAX_STEP_CSS = 55f
    }
}
