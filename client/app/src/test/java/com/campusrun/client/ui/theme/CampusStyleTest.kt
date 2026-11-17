package com.campusrun.client.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The five skins, pinned to docs/31-oem-adaptive-design.md §2, without a device.
 *
 * These numbers are a design contract, not tuning: two dp off and HyperOS stops reading as HyperOS.
 * The other hazard this catches is the cheap one: a token set that is right in isolation and wired
 * to the wrong enum entry, which no amount of staring at `CampusStyle.kt` reliably finds.
 */
class CampusStyleTest {

    @Test
    fun theManufacturerStringDecidesTheSkin() {
        assertEquals(OemStyle.HYPER, OemStyleDetector.styleFor("Xiaomi"))
        // Case is not part of the contract: the string arrives as the vendor built it.
        assertEquals(OemStyle.HYPER, OemStyleDetector.styleFor("XIAOMI"))
        assertEquals(OemStyle.ONE, OemStyleDetector.styleFor("samsung"))
        assertEquals(OemStyle.ORIGIN, OemStyleDetector.styleFor("vivo"))
        assertEquals(OemStyle.ORIGIN, OemStyleDetector.styleFor("iQOO"))
        assertEquals(OemStyle.COLOR, OemStyleDetector.styleFor("OPPO"))
        assertEquals(OemStyle.COLOR, OemStyleDetector.styleFor("OnePlus"))
        assertEquals(OemStyle.COLOR, OemStyleDetector.styleFor("realme"))
    }

    /** An unrecognised vendor, or a null from a stubbed build, gets the app's own look. */
    @Test
    fun anUnknownVendorFallsBackToTheDefaultSkin() {
        assertEquals(OemStyle.MATERIAL, OemStyleDetector.styleFor("Google"))
        assertEquals(OemStyle.MATERIAL, OemStyleDetector.styleFor("Sony"))
        assertEquals(OemStyle.MATERIAL, OemStyleDetector.styleFor(""))
        assertEquals(OemStyle.MATERIAL, OemStyleDetector.styleFor(null))
    }

    @Test
    fun hyperUsesHyperOsGeometry() {
        val tokens = styleTokensFor(OemStyle.HYPER)
        assertEquals(28.dp, tokens.mapCornerRadius)
        assertEquals(28.dp, tokens.panelTopRadius)
        assertEquals(RoundedCornerShape(50), tokens.buttonShape)
        assertEquals(28.dp, tokens.dialogCornerRadius)
        assertEquals(16.dp, tokens.listItemCornerRadius)
        assertEquals(0.dp, tokens.borderWidth)
        assertEquals(1.dp, tokens.panelElevation)
        assertEquals(10.dp, tokens.cardGap)
        assertEquals(2.dp, tokens.cardShadow)
        assertEquals(0.85f, tokens.motionScale)
        assertEquals(FontWeight.SemiBold, tokens.metricFontWeight)
    }

    @Test
    fun oneUsesOneUiGeometry() {
        val tokens = styleTokensFor(OemStyle.ONE)
        assertEquals(26.dp, tokens.mapCornerRadius)
        assertEquals(26.dp, tokens.panelTopRadius)
        assertEquals(RoundedCornerShape(24.dp), tokens.buttonShape)
        assertEquals(26.dp, tokens.dialogCornerRadius)
        assertEquals(12.dp, tokens.listItemCornerRadius)
        assertEquals(0.75.dp, tokens.borderWidth)
        assertEquals(4.dp, tokens.panelElevation)
        assertEquals(12.dp, tokens.cardGap)
        assertEquals(4.dp, tokens.cardShadow)
        assertEquals(1.0f, tokens.motionScale)
        assertEquals(FontWeight.Medium, tokens.metricFontWeight)
    }

    @Test
    fun originUsesOriginOsGeometry() {
        val tokens = styleTokensFor(OemStyle.ORIGIN)
        assertEquals(24.dp, tokens.mapCornerRadius)
        assertEquals(24.dp, tokens.panelTopRadius)
        assertEquals(RoundedCornerShape(20.dp), tokens.buttonShape)
        assertEquals(20.dp, tokens.dialogCornerRadius)
        assertEquals(16.dp, tokens.listItemCornerRadius)
        assertEquals(0.dp, tokens.borderWidth)
        assertEquals(2.dp, tokens.panelElevation)
        assertEquals(12.dp, tokens.cardGap)
        assertEquals(3.dp, tokens.cardShadow)
        assertEquals(0.9f, tokens.motionScale)
        assertEquals(FontWeight.Medium, tokens.metricFontWeight)
    }

    @Test
    fun colorUsesColorOsGeometry() {
        val tokens = styleTokensFor(OemStyle.COLOR)
        assertEquals(22.dp, tokens.mapCornerRadius)
        assertEquals(22.dp, tokens.panelTopRadius)
        assertEquals(RoundedCornerShape(18.dp), tokens.buttonShape)
        assertEquals(20.dp, tokens.dialogCornerRadius)
        assertEquals(12.dp, tokens.listItemCornerRadius)
        assertEquals(0.dp, tokens.borderWidth)
        assertEquals(2.dp, tokens.panelElevation)
        assertEquals(10.dp, tokens.cardGap)
        assertEquals(2.dp, tokens.cardShadow)
        assertEquals(0.95f, tokens.motionScale)
        assertEquals(FontWeight.Medium, tokens.metricFontWeight)
    }

    /**
     * The default skin is the console exactly as it shipped before the OEM layer existed, so a
     * stock Android phone sees no change at all: 24 dp map, 24 dp sheet, 8 dp shadow, 28 dp dialog.
     */
    @Test
    fun materialKeepsTheGeometryTheConsoleAlreadyHad() {
        val tokens = styleTokensFor(OemStyle.MATERIAL)
        assertEquals(24.dp, tokens.mapCornerRadius)
        assertEquals(24.dp, tokens.panelTopRadius)
        assertEquals(RoundedCornerShape(16.dp), tokens.buttonShape)
        assertEquals(28.dp, tokens.dialogCornerRadius)
        assertEquals(12.dp, tokens.listItemCornerRadius)
        assertEquals(0.dp, tokens.borderWidth)
        assertEquals(8.dp, tokens.panelElevation)
        assertEquals(12.dp, tokens.cardGap)
        assertEquals(6.dp, tokens.cardShadow)
        assertEquals(1.0f, tokens.motionScale)
        assertEquals(FontWeight.SemiBold, tokens.metricFontWeight)
    }

    /**
     * A skin that adds no stroke must not delete the hairline outlined cards already draw: zero
     * means "this OEM contributes nothing", and the app's own 1 dp line stands. One UI's 0.75 dp is
     * the only value that replaces it.
     */
    @Test
    fun theCardHairlineSurvivesASkinThatAddsNoStroke() {
        assertEquals(0.75.dp, styleTokensFor(OemStyle.ONE).cardOutlineWidth)
        listOf(OemStyle.HYPER, OemStyle.ORIGIN, OemStyle.COLOR, OemStyle.MATERIAL).forEach { style ->
            assertEquals("$style adds no stroke of its own", 1.dp, styleTokensFor(style).cardOutlineWidth)
        }
    }

    /**
     * The panel floats clear of the screen edge now, so its shadow is the skin's elevation lifted
     * 1.5×, never a value of its own: HYPER stays the flattest, MATERIAL the deepest, and every one
     * of them clears the page colour showing underneath. Cards keep a positive gap and a positive
     * shadow on all five skins, because a zero on either puts the card back down on the page.
     */
    @Test
    fun everyCardFloatsAndThePanelShadowIsTheSkinElevationLifted() {
        val expected = mapOf(
            OemStyle.HYPER to (1.5.dp to 2.dp),
            OemStyle.ONE to (6.dp to 4.dp),
            OemStyle.ORIGIN to (3.dp to 3.dp),
            OemStyle.COLOR to (3.dp to 2.dp),
            OemStyle.MATERIAL to (12.dp to 6.dp),
        )
        OemStyle.values().forEach { style ->
            val tokens = styleTokensFor(style)
            val (panelShadow, cardShadow) = expected.getValue(style)
            assertEquals("$style panel shadow", panelShadow, tokens.floatingPanelElevation)
            assertEquals("$style card shadow", cardShadow, tokens.cardShadow)
            assertTrue("$style must leave a gap around a floating card", tokens.cardGap > 0.dp)
        }
    }

    /**
     * The map card and the panel under it are one silhouette, so they are one radius on every skin.
     * A map radius smaller than the panel's leaves a corner mismatch on the seam where the two
     * meet, which is what ONE and COLOR shipped with before this held.
     */
    @Test
    fun theMapCardAndThePanelShareOneRadius() {
        OemStyle.values().forEach { style ->
            val tokens = styleTokensFor(style)
            assertEquals(
                "$style: the map card rounds at the panel's radius",
                tokens.panelTopRadius,
                tokens.mapCornerRadius,
            )
        }
    }

    /** Every hairline draws at one alpha; the skins differ in stroke weight, not in fade. */
    @Test
    fun everyHairlineDrawsAtTheSameAlpha() {
        OemStyle.values().forEach { style ->
            assertEquals("$style hairline alpha", 0.55f, styleTokensFor(style).hairlineAlpha)
        }
    }
}
