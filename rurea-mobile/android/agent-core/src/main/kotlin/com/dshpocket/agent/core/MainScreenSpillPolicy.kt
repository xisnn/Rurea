package com.dshpocket.agent.core

/**
 * R17.2: lightweight main-screen spill verdicts after a secondary-display
 * action.
 *
 * PULL_BACK: an ordinary target/child app task unexpectedly appeared on the
 * main display inside the short action window, not user-driven, not home, not
 * Rurea itself, and not during a HANDED_OVER takeover -> move it back to the
 * virtual display.
 *
 * LEAVE_FOR_USER: system pickers/choosers, system security/install/permission
 * dialogs, account authenticators and password windows stay on the main
 * display for the user; they are never force-pulled.
 *
 * Pure Kotlin so the contract is covered by JVM tests in CI.
 */
object MainScreenSpillPolicy {
    const val MAIN_DISPLAY = 0
    const val UNKNOWN_DISPLAY = Int.MIN_VALUE
    const val DEFAULT_WINDOW_MS = 3_000L

    data class Arrival(
        val taskId: Int,
        val packageName: String?,
        val at: Long,
        val fromDisplay: Int = UNKNOWN_DISPLAY,
        val nowDisplay: Int = MAIN_DISPLAY,
        val standard: Boolean = true,
    )

    /** A real user tap on the main display at [at], inside [packageName]. */
    data class Tap(val at: Long, val packageName: String?)

    enum class Verdict { PULL_BACK, LEAVE_FOR_USER, IGNORE }

    data class ActionWindow(
        val since: Long,
        /** What was on the main display before the action, front first. */
        val before: List<ScreenTask>,
        /** Both from [FrontTasks]. */
        val justInFront: Set<Int> = emptySet(),
        val passed: Int? = null,
        val windowMs: Long = DEFAULT_WINDOW_MS,
        val handedOver: Boolean = false,
        val selfPackages: Set<String> = emptySet(),
        val homePackages: Set<String> = emptySet(),
        val userTaps: List<Tap> = emptyList(),
    )

    data class WindowKind(
        val systemSecurityDialog: Boolean = false,
        val systemPicker: Boolean = false,
        val authenticator: Boolean = false,
        val passwordField: Boolean = false,
    ) {
        val leaveForUser: Boolean
            get() = systemSecurityDialog || systemPicker || authenticator || passwordField
    }

    fun decide(arrival: Arrival, window: ActionWindow, kind: WindowKind = WindowKind()): Verdict {
        // During a takeover the app is intentionally on the main display.
        if (window.handedOver) return Verdict.IGNORE
        if (arrival.at < window.since || arrival.at > window.since + window.windowMs) return Verdict.IGNORE
        val pkg = arrival.packageName ?: return Verdict.IGNORE
        if (!arrival.standard) return Verdict.IGNORE
        if (pkg in window.selfPackages || pkg in window.homePackages) return Verdict.IGNORE
        if (arrival.nowDisplay != MAIN_DISPLAY) return Verdict.IGNORE
        if (arrival.fromDisplay != UNKNOWN_DISPLAY && arrival.fromDisplay != MAIN_DISPLAY) return Verdict.IGNORE
        if (kind.leaveForUser) return Verdict.LEAVE_FOR_USER
        // User-driven navigation (tapped before the arrival) is never spill.
        if (window.userTaps.any { it.at in window.since..arrival.at }) return Verdict.IGNORE
        // The user is already operating this app on the main display.
        if (window.userTaps.any { it.at >= arrival.at && it.packageName == pkg }) return Verdict.LEAVE_FOR_USER
        if (userWentBackTo(arrival.taskId, window)) return Verdict.IGNORE
        return Verdict.PULL_BACK
    }

    /**
     * The app the user had open before the one in front shows up by itself when the one in front is closed or moved
     * away, and a swipe along the bottom of the screen goes to it without any tap to be seen; the next swipe goes to
     * the one before that. So a task is the user's own doing if all those opened after it have just been in front.
     *
     * Two quick swipes leave out the app in between. On HyperOS the home screen comes to the front for about 0.8 s
     * in the middle of every swipe, and it only comes there when the user wants it to. So whichever open app follows
     * such a short look at the home screen is the user's own doing as well.
     */
    private fun userWentBackTo(taskId: Int, window: ActionWindow): Boolean {
        val (home, apps) = window.before.partition { task -> task.packages.any { it in window.homePackages } }
        val place = apps.indexOfFirst { it.id == taskId }
        if (place < 0) return false
        if (home.any { it.id == window.passed }) return true
        val front = window.before.first().id
        return apps.take(place).all { it.id == front || it.id in window.justInFront }
    }

    /** System resolver/chooser windows belong to the platform package. */
    fun isSystemPickerPackage(packageName: String?): Boolean = packageName == "android"
}
