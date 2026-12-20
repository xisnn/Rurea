package com.dshpocket.agent.core

/**
 * Pure-JVM selection and main-display isolation policy for the background
 * virtual display's default Home screen.
 *
 * Security & multi-display invariants:
 * 1. Never launches onto DEFAULT_DISPLAY (displayId must be > 0).
 * 2. Never uses a primary CATEGORY_HOME activity or singleTask/singleInstance
 *    launcher component on the virtual display, preventing HyperOS/MIUI/AOSP
 *    from reparenting or stealing the user's main display desktop.
 * 3. Never launches FallbackHome, ResolverActivity, Settings, SystemUI,
 *    payment/banking apps, or user-blocked apps as default Home.
 * 4. Prefers a dedicated system CATEGORY_SECONDARY_HOME launcher (e.g. AOSP
 *    SecondaryDisplayLauncher) when safely available; otherwise falls back to
 *    Rurea's isolated built-in standby Home activity.
 */
object BackgroundDisplayHomePolicy {
    const val LAUNCH_MODE_STANDARD = 0
    const val LAUNCH_MODE_SINGLE_TOP = 1
    const val LAUNCH_MODE_SINGLE_TASK = 2
    const val LAUNCH_MODE_SINGLE_INSTANCE = 3
    const val LAUNCH_MODE_SINGLE_INSTANCE_PER_TASK = 4

    const val DEFAULT_HOME_LABEL = "\u684c\u9762"

    data class HomeCandidate(
        val packageName: String,
        val className: String,
        val launchMode: Int = LAUNCH_MODE_STANDARD,
        val isPrimaryHome: Boolean = false,
        val isSystemApp: Boolean = false,
    ) {
        val component: String get() = "$packageName/$className"
    }

    enum class PlanKind {
        SYSTEM_SECONDARY_HOME,
        BUILTIN_STANDBY_HOME,
    }

    data class HomePlan(
        val kind: PlanKind,
        val component: String,
        val packageName: String,
    )

    private val PACKAGE_NAME_REGEX = Regex("^[a-zA-Z][a-zA-Z0-9_]*(?:\\.[a-zA-Z][a-zA-Z0-9_]*)+$")
    private val CLASS_NAME_REGEX = Regex("^[a-zA-Z][a-zA-Z0-9_]*(?:\\.[a-zA-Z][a-zA-Z0-9_\$]*)+$")
    private val DISALLOWED_PACKAGES = setOf(
        "android",
        "com.android.settings",
        "com.android.systemui",
        "com.android.contacts",
        "com.google.android.contacts",
    )

    fun isSafeSecondaryDisplay(displayId: Int): Boolean = displayId > 0

    /** Standby Home activity must immediately finish if ever opened on DEFAULT_DISPLAY. */
    fun shouldFinishStandbyHome(displayId: Int): Boolean = displayId <= 0

    fun isSafeSecondaryHomeCandidate(
        candidate: HomeCandidate,
        primaryHomeComponents: Set<String>,
        selfPackage: String,
        blockedPackages: Set<String> = emptySet(),
    ): Boolean {
        val pkg = candidate.packageName.trim()
        val cls = candidate.className.trim()
        if (!PACKAGE_NAME_REGEX.matches(pkg) || !CLASS_NAME_REGEX.matches(cls)) return false
        if (pkg == selfPackage) return false
        if (pkg in DISALLOWED_PACKAGES) return false
        if (pkg in blockedPackages) return false
        if (AppCatalog.isPaymentRestricted(pkg) || ActionSafetyPolicy.isPaymentPackage(pkg)) return false
        if (candidate.isPrimaryHome) return false
        val flat = "$pkg/$cls"
        if (flat in primaryHomeComponents) return false
        // singleTask / singleInstance activities risk reparenting an existing
        // main-display task onto the virtual display.
        if (candidate.launchMode == LAUNCH_MODE_SINGLE_TASK ||
            candidate.launchMode == LAUNCH_MODE_SINGLE_INSTANCE
        ) {
            return false
        }
        val lowerCls = cls.lowercase()
        if ("fallbackhome" in lowerCls || "resolveractivity" in lowerCls || "chooseractivity" in lowerCls) {
            return false
        }
        return true
    }

    fun selectDefaultHome(
        secondaryHomeCandidates: List<HomeCandidate>,
        primaryHomeComponents: Set<String>,
        selfPackage: String,
        standbyHomeClassName: String,
        blockedPackages: Set<String> = emptySet(),
    ): HomePlan {
        val safeSystem = secondaryHomeCandidates
            .filter {
                isSafeSecondaryHomeCandidate(
                    candidate = it,
                    primaryHomeComponents = primaryHomeComponents,
                    selfPackage = selfPackage,
                    blockedPackages = blockedPackages,
                )
            }
            .sortedByDescending { it.isSystemApp }
            .firstOrNull()
        if (safeSystem != null) {
            return HomePlan(
                kind = PlanKind.SYSTEM_SECONDARY_HOME,
                component = "${safeSystem.packageName.trim()}/${safeSystem.className.trim()}",
                packageName = safeSystem.packageName.trim(),
            )
        }
        val pkg = selfPackage.trim()
        val cls = standbyHomeClassName.trim()
        return HomePlan(
            kind = PlanKind.BUILTIN_STANDBY_HOME,
            component = "$pkg/$cls",
            packageName = pkg,
        )
    }

    fun isHomeForegroundPackage(
        packageName: String?,
        selfPackage: String,
        secondaryHomePackages: Set<String> = emptySet(),
    ): Boolean {
        val pkg = packageName?.trim().takeIf { !it.isNullOrEmpty() } ?: return false
        return pkg == selfPackage || pkg in secondaryHomePackages
    }
}
