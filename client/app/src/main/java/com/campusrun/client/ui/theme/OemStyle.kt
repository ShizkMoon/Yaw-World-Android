package com.campusrun.client.ui.theme

import android.os.Build

/**
 * The five OEM design languages the client can wear.
 *
 * The console keeps one information architecture on all of them (docs/31-oem-adaptive-design.md
 * §4); only control geometry and spring tempo change, through [StyleTokens].
 */
enum class OemStyle { HYPER, ONE, ORIGIN, COLOR, MATERIAL }

/**
 * Which skin the console runs under, decided from `Build.MANUFACTURER`.
 *
 * Detection is implicit: a runner who installed the client expects their own system's design
 * language, so there is no setting and no prompt.
 *
 * `Build.MANUFACTURER` is the whole judgment on purpose. The confirmations the design note lists
 * (`ro.miui.ui.version.name`, `ro.oplus.version`, …) are hidden system properties: reading them
 * needs reflection, and hidden-API enforcement turns that into a per-vendor failure path that
 * would only ever fire on the devices where detection already worked. A vendor string is public
 * API and has not changed across the five skins' current releases.
 *
 * Anything unrecognised, including a null or custom ROM string, is [OemStyle.MATERIAL], the
 * app's own MD3 Expressive look: an unknown vendor gets the design the app ships with rather
 * than a guess.
 */
object OemStyleDetector {

    fun detect(): OemStyle = styleFor(Build.MANUFACTURER)

    /**
     * The mapping itself, parameterised so it can be exercised from the JVM.
     *
     * `Build.MANUFACTURER` is a constant on a real phone; five branches need five inputs, and a
     * function is the only way to get them without five devices.
     */
    fun styleFor(manufacturer: String?): OemStyle {
        val name = manufacturer?.lowercase().orEmpty()
        return when {
            name.contains("xiaomi") -> OemStyle.HYPER
            name.contains("samsung") -> OemStyle.ONE
            // iQOO is vivo's performance line and ships OriginOS under its own manufacturer string.
            name.contains("vivo") || name.contains("iqoo") -> OemStyle.ORIGIN
            name.contains("oppo") || name.contains("oneplus") || name.contains("realme") ->
                OemStyle.COLOR
            else -> OemStyle.MATERIAL
        }
    }
}
