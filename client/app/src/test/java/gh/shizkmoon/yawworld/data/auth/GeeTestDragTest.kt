package gh.shizkmoon.yawworld.data.auth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GeeTestDragTest {
    @Test
    fun `css viewport maps onto the view width`() {
        assertEquals(2.5f, GeeTestDrag.viewScale(viewWidthPx = 1000, cssViewportWidth = 400f), 1e-4f)
    }

    @Test
    fun `unknown css width falls back to a neutral scale`() {
        assertEquals(1f, GeeTestDrag.viewScale(viewWidthPx = 1000, cssViewportWidth = 0f), 1e-4f)
    }

    @Test
    fun `canvas path scales the image notch through image and view scale`() {
        // notch at 110 px in a 300 px-wide image drawn at 330 CSS px on a 2x view
        val imageScale = 330f / 300f
        val dx = GeeTestDrag.dragFromImage(gapImageX = 110f, imageScale = imageScale, viewScale = 2f)
        assertEquals(242f, dx, 1e-3f)
    }

    @Test
    fun `screenshot path subtracts the glyph position inside its own crop`() {
        val dx = GeeTestDrag.dragFromCrops(
            gapLeftInBgCrop = 118f,
            glyphLeftInSliceCrop = 8f,
            bgLeftPx = 20f,
            sliceLeftPx = 20f,
        )
        assertEquals(110f, dx, 1e-4f)
    }


    @Test
    fun `notch target combines background offset and image scale`() {
        // background drawn at x=59.1 CSS px, its image stretched 301.8/300, notch at image x=197
        val target = GeeTestDrag.notchTargetCss(bgLeftCss = 59.1f, imageScale = 301.8f / 300f, notchImageX = 197f)
        assertEquals(257.28f, target, 1e-2f)
    }

    @Test
    fun `drag distance is measured from the slice's live position`() {
        // slice sits at 59.1 CSS px and has to reach 257.3; page drawn at 2.25x
        assertEquals(445.95f, GeeTestDrag.dragDistanceTo(257.3f, 59.1f, 2.25f), 1e-2f)
        // once settled, the remaining distance is zero
        assertEquals(0f, GeeTestDrag.dragDistanceTo(257.3f, 257.3f, 2.25f), 1e-4f)
        // and it goes negative when the drag overshot, so the injector backs up
        assertEquals(-10f, GeeTestDrag.dragDistanceTo(250f, 254.444f, 2.25f), 1e-3f)
    }

    @Test
    fun `easing is continuous and monotonic`() {
        assertEquals(0f, GeeTestDrag.ease(0f), 1e-6f)
        assertEquals(0.40f, GeeTestDrag.ease(0.65f), 1e-4f)
        assertEquals(1f, GeeTestDrag.ease(1f), 1e-6f)
        val slopes = (0 until 100).map { GeeTestDrag.ease((it + 1) / 100f) - GeeTestDrag.ease(it / 100f) }
        assertTrue("easing must never go backwards", slopes.all { it >= -1e-5f })
        assertTrue("no single step may teleport", slopes.max() < 0.035f)
    }

    @Test
    fun `handle centre is the middle of the button rect`() {
        val (x, y) = GeeTestDrag.handleCentre(floatArrayOf(10f, 50f, 40f, 30f))
        assertEquals(30f, x, 1e-4f)
        assertEquals(65f, y, 1e-4f)
    }

    @Test
    fun `scaleRect scales sizes but offsets the origin`() {
        val rect = GeeTestDrag.scaleRect(floatArrayOf(10f, 20f, 30f, 40f), 2f, 5f, 7f)
        assertEquals(25f, rect[0], 1e-4f)
        assertEquals(47f, rect[1], 1e-4f)
        assertEquals(60f, rect[2], 1e-4f)
        assertEquals(80f, rect[3], 1e-4f)
    }
}
