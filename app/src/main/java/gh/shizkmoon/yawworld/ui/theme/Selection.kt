package gh.shizkmoon.yawworld.ui.theme

/**
 * How much of the primary container a chosen-but-not-yet-applied row carries (the 选课 dialog and
 * the school-mod version picker).
 *
 * A quarter: enough to see which row is armed, light enough that the name keeps its contrast.
 * The bound/current surface is solid `secondaryContainer`, so "chosen" is one fill and "about to be
 * chosen" is a tint of it.
 */
const val SELECTED_CONTAINER_ALPHA = 0.24f
