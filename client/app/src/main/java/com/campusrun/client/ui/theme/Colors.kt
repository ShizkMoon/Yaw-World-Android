package com.campusrun.client.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color

/**
 * 所有浮起元素（胶囊导航、底面板、卡片、pill）的统一容器色。
 *
 * One token for every layer that floats over the page: the navigation capsule, the run console's
 * panel, the teacher binding bar, the profile cards, the state pill and the floating status strip.
 * `surfaceContainerHigh` is the step that reads as lifted in both light and dark, and it is the
 * value the capsule and the console panel already shipped with, so naming it here pins a rule the
 * console had been applying by hand rather than changing what is on screen.
 *
 * Written as a [ColorScheme] extension so a caller reads
 * `MaterialTheme.colorScheme.floatingSurface` beside every other role, and a new floating card
 * never has to guess which container step "raised" means.
 */
val ColorScheme.floatingSurface: Color get() = surfaceContainerHigh
