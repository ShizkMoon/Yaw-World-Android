@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package com.campusrun.client.ui.theme

import android.app.Activity
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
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

private val DarkColors = darkColorScheme(
    primary = Color(0xFF83D7B8),
    onPrimary = Color(0xFF00382C),
    primaryContainer = Color(0xFF00513F),
    onPrimaryContainer = Color(0xFFA0F3D3),
    secondary = Color(0xFFFFB68E),
    onSecondary = Color(0xFF582000),
    secondaryContainer = Color(0xFF7B3000),
    onSecondaryContainer = Color(0xFFFFDBCA),
    tertiary = Color(0xFF9FCBF8),
    onTertiary = Color(0xFF003354),
    tertiaryContainer = Color(0xFF164A73),
    onTertiaryContainer = Color(0xFFD1E4FF),
    background = Color(0xFF0E1512),
    onBackground = Color(0xFFDEE4DF),
    surface = Color(0xFF121A16),
    onSurface = Color(0xFFDEE4DF),
    surfaceVariant = Color(0xFF414945),
    onSurfaceVariant = Color(0xFFC1C9C3),
    surfaceContainerLowest = Color(0xFF090F0C),
    surfaceContainerLow = Color(0xFF161E19),
    surfaceContainer = Color(0xFF1A221E),
    surfaceContainerHigh = Color(0xFF242C28),
    surfaceContainerHighest = Color(0xFF2E3632),
    outline = Color(0xFF8B938D),
    outlineVariant = Color(0xFF414945),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
)

private val AppShapes = Shapes(
    extraSmall = androidx.compose.foundation.shape.RoundedCornerShape(6.dp),
    small = androidx.compose.foundation.shape.RoundedCornerShape(8.dp),
    medium = androidx.compose.foundation.shape.RoundedCornerShape(12.dp),
    large = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
    extraLarge = androidx.compose.foundation.shape.RoundedCornerShape(28.dp),
)

/**
 * Theme follows the system setting; the client deliberately has no in-app theme switch.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun CampusRunTheme(content: @Composable () -> Unit) {
    val darkTheme = isSystemInDarkTheme()
    val colorScheme = if (darkTheme) DarkColors else LightColors
    val view = LocalView.current

    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = !darkTheme
                isAppearanceLightNavigationBars = !darkTheme
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                window.isNavigationBarContrastEnforced = false
            }
        }
    }

    // The OEM skin is a device constant, so it is detected once per composition and then handed
    // down as tokens: every control asks LocalCampusStyle for a radius, and no control has to know
    // that five manufacturers exist.
    val styleTokens = remember { styleTokensFor(OemStyleDetector.detect()) }

    // Material3 1.4.0 ships the expressive API publicly in bytecode but marks it internal in
    // Kotlin metadata; the file-level suppression keeps that dependency exception scoped here.
    CompositionLocalProvider(LocalCampusStyle provides styleTokens) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = CampusTypography,
            shapes = AppShapes,
            motionScheme = MotionScheme.expressive(),
            content = content,
        )
    }
}
