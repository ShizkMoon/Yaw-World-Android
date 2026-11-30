package gh.shizkmoon.yawworld.ui.theme

import androidx.compose.ui.unit.dp

/**
 * The page gutter: the 16 dp every page insets its cards by on both sides.
 *
 * One margin for all three pages, because a card that jumps a couple of dp sideways between tabs
 * reads as a different page. Cards are full width inside this gutter, so the left and right edges
 * of the page agree with the top bar's title.
 */
val PAGE_GUTTER = 16.dp
