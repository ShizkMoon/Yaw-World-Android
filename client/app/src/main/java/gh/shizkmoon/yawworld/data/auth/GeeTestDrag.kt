package gh.shizkmoon.yawworld.data.auth

/**
 * Coordinate arithmetic for the slider drag, kept free of Android types so it can be unit-tested.
 *
 * The page reports geometry in CSS pixels; MotionEvent uses the view's pixels. The screenshot
 * path reports crop offsets in device pixels. Both paths converge on one drag distance, in view
 * pixels, applied to the slider handle centre.
 */
object GeeTestDrag {
    /** CSS px -> view px factor: the page is laid out at [cssViewportWidth] and drawn at [viewWidth]. */
    fun viewScale(viewWidthPx: Int, cssViewportWidth: Float): Float =
        if (cssViewportWidth > 0f) viewWidthPx / cssViewportWidth else 1f

    /**
     * Absolute page-CSS x the slice's left edge has to reach: the notch the SDK punched out of the
     * background. The notch offset is in background-image pixels, so it is first scaled by the
     * image's draw factor ([imageScale] = rendered width / natural width) and then moved into page
     * coordinates by adding the background's left edge.
     */
    fun notchTargetCss(bgLeftCss: Float, imageScale: Float, notchImageX: Float): Float =
        bgLeftCss + imageScale * notchImageX

    /**
     * Distance to drag the slider so the slice's left edge lands on [notchCss], in view px.
     *
     * Both inputs are live: the SDK shifts the slice while the drag is in flight, so this is
     * re-evaluated after every corrective move rather than computed once up front.
     */
    fun dragDistanceTo(notchCss: Float, sliceLeftCss: Float, viewScale: Float): Float =
        (notchCss - sliceLeftCss) * viewScale

    fun scaleRect(rect: FloatArray, scale: Float, offsetX: Float, offsetY: Float): FloatArray =
        floatArrayOf(rect[0] * scale + offsetX, rect[1] * scale + offsetY, rect[2] * scale, rect[3] * scale)

    /** Canvas path: notch offset in the background image, scaled to CSS px. */
    fun dragFromImage(gapImageX: Float, imageScale: Float, viewScale: Float): Float =
        gapImageX * imageScale * viewScale

    /**
     * Screenshot path: the gap sits at [gapLeftInBgCrop] inside the background crop; the slice
     * glyph currently starts at [glyphLeftInSliceCrop] inside the slice crop. Both crops are
     * device-pixel aligned, so the distance is their absolute difference.
     */
    fun dragFromCrops(
        gapLeftInBgCrop: Float,
        glyphLeftInSliceCrop: Float,
        bgLeftPx: Float,
        sliceLeftPx: Float,
    ): Float = (bgLeftPx + gapLeftInBgCrop) - (sliceLeftPx + glyphLeftInSliceCrop)

    /** Handle centre from the page's button rect, already converted to view pixels. */
    fun handleCentre(btnRect: FloatArray): Pair<Float, Float> =
        btnRect[0] + btnRect[2] / 2f to btnRect[1] + btnRect[3] / 2f

    /**
     * Fraction of the drag distance covered at [t] of the way through the drag.
     *
     * A hand flicking a slider covers about 40% of the distance in the first two thirds of the
     * time and then settles. The two branches meet at (0.65, 0.40) with matching first
     * derivatives, so the pointer never jumps — a jump is what made the SDK discard the drag.
     */
    fun ease(t: Float): Float {
        val clamped = t.coerceIn(0f, 1f)
        return if (clamped < 0.65f) {
            val u = clamped / 0.65f
            0.40f * (u * u * (3 - 2 * u))
        } else {
            val v = (clamped - 0.65f) / 0.35f
            0.40f + 0.60f * (1f - (1f - v) * (1f - v))
        }
    }
}
