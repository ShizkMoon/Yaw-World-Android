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

private val LightColors = lightColorScheme(
    primary = Color(0xFF0D5C4B),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFB9F0D9),
    onPrimaryContainer = Color(0xFF002018),
    secondary = Color(0xFFA64614),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFFFDBCA),
    onSecondaryContainer = Color(0xFF371000),
    tertiary = Color(0xFF315E88),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFD1E4FF),
    onTertiaryContainer = Color(0xFF001D35),
    background = Color(0xFFF7F8F3),
    onBackground = Color(0xFF191C1A),
    surface = Color(0xFFFBFCF8),
    onSurface = Color(0xFF191C1A),
    surfaceVariant = Color(0xFFDDE5DF),
    onSurfaceVariant = Color(0xFF414945),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF4F6F1),
    surfaceContainer = Color(0xFFF0F3EE),
    surfaceContainerHigh = Color(0xFFE9EDE8),
    surfaceContainerHighest = Color(0xFFE3E7E2),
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
