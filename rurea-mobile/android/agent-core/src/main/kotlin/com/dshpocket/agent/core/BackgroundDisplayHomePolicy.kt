package com.dshpocket.agent.core

/**
 * Pure-JVM main-display isolation policy for the background virtual display's
 * default Home screen.
 *
 * The default Home is always Rurea's built-in standby desktop. A system launcher
 * is never used, not even a dedicated CATEGORY_SECONDARY_HOME one: the background
 * display is created without system decorations, and Android re-routes every home
 * activity aimed at such a display to DEFAULT_DISPLAY. On HyperOS that covered the
 * user's screen with an empty launcher page.
 */
object BackgroundDisplayHomePolicy {
    const val DEFAULT_HOME_LABEL = "\u684c\u9762"

    /**
     * Android sends the Home and Recents keys to the main screen even when they are aimed
     * at this display. Back is sent as a key, and Home opens the standby desktop instead.
     */
    fun sendsAsKey(key: String): Boolean = keyCode(key) != null

    /** Enter is not offered as a key of its own: only phone_type presses it, in the field it has just filled. */
    fun keyCode(key: String): Int? = when (key) { "back" -> 4; "enter" -> 66; else -> null }

    fun supportsKey(key: String): Boolean = key == "back" || key == "home"

    fun isSafeSecondaryDisplay(displayId: Int): Boolean = displayId > 0

    /** Standby Home activity must immediately finish if ever opened on DEFAULT_DISPLAY. */
    fun shouldFinishStandbyHome(displayId: Int): Boolean = displayId <= 0

    fun isHomeForegroundPackage(packageName: String?, selfPackage: String): Boolean =
        packageName?.trim() == selfPackage
}
