@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package com.campusrun.client.ui.theme

import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable

/**
 * The theme's expressive motion scheme, surfaced as plain spec functions.
 *
 * material3 1.4.0 ships `MotionScheme` in bytecode but marks it (and
 * `MaterialTheme.motionScheme`) internal in Kotlin metadata — the same gap `Theme.kt` already
 * suppresses when it installs `MotionScheme.expressive()`. Keeping the suppression in one small
 * file means screens ask for motion by intent and never touch the internal type: the returned
 * [FiniteAnimationSpec]s come from `androidx.compose.animation.core` and are fully public.
 *
 * Use them for state feedback, not set dressing: [effects] for colours and fades, [spatial] for
 * things that move or resize, [fastSpatial] for exits.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
object CampusMotion {
    @Composable
    fun <T> effects(): FiniteAnimationSpec<T> = MaterialTheme.motionScheme.defaultEffectsSpec()

    @Composable
    fun <T> spatial(): FiniteAnimationSpec<T> = MaterialTheme.motionScheme.defaultSpatialSpec()

    @Composable
    fun <T> fastSpatial(): FiniteAnimationSpec<T> = MaterialTheme.motionScheme.fastSpatialSpec()
}
