package com.campusrun.client.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * The OEM-specific half of the theme: control geometry and spring tempo, nothing else.
 *
 * Colour, type family, icon set and layout are shared by all five skins, so they stay where they
 * are (`CampusRunTheme`, `CampusTypography`) and never reach a composable through here. A
 * composable asks for a token and never for a manufacturer, which is what keeps the five skins one
 * code path rather than five branches.
 */
data class StyleTokens(
    /** The map card's radius. */
    val mapCornerRadius: Dp,
    /** Top corners of the bottom panel: a sheet the map tucks behind. */
    val panelTopRadius: Dp,
    /** The 56 dp primary button on the console. */
    val buttonShape: Shape,
    val dialogCornerRadius: Dp,
    /** Cards and list rows: the teacher rows, the semester card, the profile panels. */
    val listItemCornerRadius: Dp,
    /** The outline a skin adds to cards. Zero means the skin adds none; see [cardOutlineWidth]. */
    val borderWidth: Dp,
    val panelElevation: Dp,
    val motionScale: Float,
    val metricFontWeight: FontWeight,
)

/** The hairline outlined cards have always drawn, and keep drawing on a skin that adds no stroke. */
private val CardHairline = 1.dp

/**
 * The stroke width an outlined card should draw.
 *
 * [StyleTokens.borderWidth] is the outline a skin *adds*: One UI's 0.75 dp line is its signature,
 * the other four add none. Zero therefore cannot mean "delete the hairline these cards ship with
 * today". It means the skin contributes nothing and the app's own 1 dp hairline stands. That is
 * what keeps MATERIAL looking exactly like the build before this file existed while ONE gets its
 * finer line.
 */
val StyleTokens.cardOutlineWidth: Dp
    get() = if (borderWidth > 0.dp) borderWidth else CardHairline

/** HyperOS 2/3: large radii, a capsule button, no outline, a shadow you barely see. */
private val HyperTokens = StyleTokens(
    mapCornerRadius = 28.dp,
    panelTopRadius = 28.dp,
    // 50 percent on every corner is the capsule: the shorter side is 56 dp, so both ends are round.
    buttonShape = RoundedCornerShape(50),
    dialogCornerRadius = 28.dp,
    listItemCornerRadius = 16.dp,
    borderWidth = 0.dp,
    panelElevation = 1.dp,
    motionScale = 0.85f,
    metricFontWeight = FontWeight.SemiBold,
)

/** One UI 7/8: 26 dp rectangles with a 0.75 dp line, thumb-reachable and a touch heavier. */
private val OneTokens = StyleTokens(
    mapCornerRadius = 20.dp,
    panelTopRadius = 26.dp,
    buttonShape = RoundedCornerShape(24.dp),
    dialogCornerRadius = 26.dp,
    listItemCornerRadius = 12.dp,
    borderWidth = 0.75.dp,
    panelElevation = 4.dp,
    motionScale = 1.0f,
    metricFontWeight = FontWeight.Medium,
)

/** OriginOS 4/5: rounder than One UI, calmer than HyperOS. Cards 16 dp, buttons 20 dp. */
private val OriginTokens = StyleTokens(
    mapCornerRadius = 24.dp,
    panelTopRadius = 24.dp,
    buttonShape = RoundedCornerShape(20.dp),
    dialogCornerRadius = 20.dp,
    listItemCornerRadius = 16.dp,
    borderWidth = 0.dp,
    panelElevation = 2.dp,
    motionScale = 0.9f,
    metricFontWeight = FontWeight.Medium,
)

/** ColorOS 15/16: card 16 dp, button 18 dp, squarer than OriginOS, shadow almost flat. */
private val ColorTokens = StyleTokens(
    mapCornerRadius = 20.dp,
    panelTopRadius = 22.dp,
    buttonShape = RoundedCornerShape(18.dp),
    dialogCornerRadius = 20.dp,
    listItemCornerRadius = 12.dp,
    borderWidth = 0.dp,
    panelElevation = 2.dp,
    motionScale = 0.95f,
    metricFontWeight = FontWeight.Medium,
)

/**
 * The app's own look: stock MD3 Expressive, and the tokens the console shipped with before the OEM
 * layer existed. `buttonShape` is `MaterialTheme.shapes.large` in the design note; `AppShapes`
 * defines `large` as 16 dp, and a token table cannot read `MaterialTheme`, so the value is spelled
 * out. The two stay in step through that one line in `Theme.kt`.
 */
private val MaterialTokens = StyleTokens(
    mapCornerRadius = 24.dp,
    panelTopRadius = 24.dp,
    buttonShape = RoundedCornerShape(16.dp),
    dialogCornerRadius = 28.dp,
    listItemCornerRadius = 12.dp,
    borderWidth = 0.dp,
    panelElevation = 8.dp,
    motionScale = 1.0f,
    metricFontWeight = FontWeight.SemiBold,
)

fun styleTokensFor(style: OemStyle): StyleTokens = when (style) {
    OemStyle.HYPER -> HyperTokens
    OemStyle.ONE -> OneTokens
    OemStyle.ORIGIN -> OriginTokens
    OemStyle.COLOR -> ColorTokens
    OemStyle.MATERIAL -> MaterialTokens
}

/**
 * The active skin's tokens.
 *
 * A static local, not a tracked one: the provider is written once per composition from a device
 * constant, and nothing ever re-provides it, so read tracking would be paid on every control for a
 * change that cannot happen. Reading outside [CampusRunTheme] (a preview, a unit test) falls back
 * to MATERIAL, the skin the app shipped with.
 */
val LocalCampusStyle = staticCompositionLocalOf { MaterialTokens }
