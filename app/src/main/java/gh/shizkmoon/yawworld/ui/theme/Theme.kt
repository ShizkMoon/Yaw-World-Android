@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package gh.shizkmoon.yawworld.ui.theme

import android.app.Activity
import android.os.Build
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat

// Every M3 surface tier collapses to one gray. Neighbouring tiers of the old five-slot ladder sat
// within 14/255 of each other (indistinguishable), and the app only ever drew two levels — the
// white page and the gray card — so every container slot pins to the same value and cards
// separate from the page by fill alone. The slot names stay because M3 components pick among them
// internally; leaving one unset would fall back to the stock purple-tinted grays.
private val SurfaceGray = Color(0xFFF0F2EF)
private val InkDark = Color(0xFF191C1A)
private val ContainerBlue = Color(0xFFD1E4FF)
private val OnContainerBlue = Color(0xFF001D35)
private val PageWhite = Color(0xFFFFFFFF)

private val LightColors = lightColorScheme(
    primary = Color(0xFF315E88),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = ContainerBlue,
    onPrimaryContainer = OnContainerBlue,
    // M3's nav bar indicator reads `secondaryContainer`, so the slot cannot go unset (the stock
    // purple would bleed through); it pins to the primary container instead — no scheme consumer
    // distinguishes the two, and one container hue keeps selection uniform.
    secondaryContainer = ContainerBlue,
    onSecondaryContainer = OnContainerBlue,
    background = PageWhite,
    onBackground = InkDark,
    surface = PageWhite,
    onSurface = InkDark,
    surfaceVariant = SurfaceGray,
    onSurfaceVariant = Color(0xFF414945),
    surfaceContainerLowest = SurfaceGray,
    surfaceContainerLow = SurfaceGray,
    surfaceContainer = SurfaceGray,
    surfaceContainerHigh = SurfaceGray,
    surfaceContainerHighest = SurfaceGray,
    outline = Color(0xFF717974),
    outlineVariant = Color(0xFFC1C9C3),
    error = Color(0xFFBA1A1A),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410002),
)

/**
 * The client renders in light colors only: the dark scheme once turned surfaces black while the
 * text stayed dark (unreadable), and maintaining a second scheme was not worth it, so the theme
 * is pinned regardless of the system setting, with no in-app theme switch. The map palette
 * (RunMapView) derives its light/dark pick from `colorScheme.surface` luminance, which stays light
 * here.
 *
 * Shapes are M3's own scale: every radius the app draws comes from `MaterialTheme.shapes`, so a
 * card, a button and a dialog cannot disagree about how round the app is. The expressive motion
 * scheme is the one part of the theme the console tunes, because spring tempo is what makes an
 * Expressive build read as Expressive rather than as stock Material 3.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun YawWorldTheme(content: @Composable () -> Unit) {
    val view = LocalView.current

    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = true
                isAppearanceLightNavigationBars = true
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                window.isNavigationBarContrastEnforced = false
            }
        }
    }

    // Material3 1.4.0 ships the expressive API publicly in bytecode but marks it internal in
    // Kotlin metadata; the file-level suppression keeps that dependency exception scoped here.
    MaterialTheme(
        colorScheme = LightColors,
        typography = CampusTypography,
        motionScheme = MotionScheme.expressive(),
        content = content,
    )
}
