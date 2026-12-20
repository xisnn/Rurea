package com.dshpocket.agent.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackgroundDisplayHomePolicyTest {
    private val selfPkg = "com.dshoutpost.p1.rurea"
    private val standbyCls = "com.dshpocket.agent.background.BackgroundDisplayHomeActivity"

    @Test
    fun selectsDedicatedAospSecondaryDisplayLauncherWhenSafe() {
        val secondary = BackgroundDisplayHomePolicy.HomeCandidate(
            packageName = "com.android.launcher3",
            className = "com.android.launcher3.secondarydisplay.SecondaryDisplayLauncher",
            launchMode = BackgroundDisplayHomePolicy.LAUNCH_MODE_SINGLE_TOP,
            isPrimaryHome = false,
            isSystemApp = true,
        )
        val plan = BackgroundDisplayHomePolicy.selectDefaultHome(
            secondaryHomeCandidates = listOf(secondary),
            primaryHomeComponents = setOf("com.android.launcher3/com.android.launcher3.uioverrides.QuickstepLauncher"),
            selfPackage = selfPkg,
            standbyHomeClassName = standbyCls,
        )
        assertEquals(BackgroundDisplayHomePolicy.PlanKind.SYSTEM_SECONDARY_HOME, plan.kind)
        assertEquals(
            "com.android.launcher3/com.android.launcher3.secondarydisplay.SecondaryDisplayLauncher",
            plan.component,
        )
        assertEquals("com.android.launcher3", plan.packageName)
    }

    @Test
    fun fallsBackToBuiltinStandbyHomeOnHyperOsWithoutSecondaryLauncher() {
        val plan = BackgroundDisplayHomePolicy.selectDefaultHome(
            secondaryHomeCandidates = emptyList(),
            primaryHomeComponents = setOf("com.miui.home/com.miui.home.launcher.Launcher"),
            selfPackage = selfPkg,
            standbyHomeClassName = standbyCls,
        )
        assertEquals(BackgroundDisplayHomePolicy.PlanKind.BUILTIN_STANDBY_HOME, plan.kind)
        assertEquals("$selfPkg/$standbyCls", plan.component)
        assertEquals(selfPkg, plan.packageName)
    }

    @Test
    fun rejectsPrimaryHomeComponentToAvoidStealingMainDisplayDesktop() {
        val miuiPrimary = BackgroundDisplayHomePolicy.HomeCandidate(
            packageName = "com.miui.home",
            className = "com.miui.home.launcher.Launcher",
            launchMode = BackgroundDisplayHomePolicy.LAUNCH_MODE_STANDARD,
            isPrimaryHome = false,
            isSystemApp = true,
        )
        val plan = BackgroundDisplayHomePolicy.selectDefaultHome(
            secondaryHomeCandidates = listOf(miuiPrimary),
            primaryHomeComponents = setOf("com.miui.home/com.miui.home.launcher.Launcher"),
            selfPackage = selfPkg,
            standbyHomeClassName = standbyCls,
        )
        assertEquals(BackgroundDisplayHomePolicy.PlanKind.BUILTIN_STANDBY_HOME, plan.kind)
        assertEquals("$selfPkg/$standbyCls", plan.component)
    }

    @Test
    fun rejectsSingleTaskAndSingleInstanceCandidates() {
        val singleTask = BackgroundDisplayHomePolicy.HomeCandidate(
            packageName = "com.vendor.launcher",
            className = "com.vendor.launcher.SecondaryHome",
            launchMode = BackgroundDisplayHomePolicy.LAUNCH_MODE_SINGLE_TASK,
            isSystemApp = true,
        )
        val singleInstance = BackgroundDisplayHomePolicy.HomeCandidate(
            packageName = "com.vendor.launcher",
            className = "com.vendor.launcher.AltSecondaryHome",
            launchMode = BackgroundDisplayHomePolicy.LAUNCH_MODE_SINGLE_INSTANCE,
            isSystemApp = true,
        )
        val plan = BackgroundDisplayHomePolicy.selectDefaultHome(
            secondaryHomeCandidates = listOf(singleTask, singleInstance),
            primaryHomeComponents = emptySet(),
            selfPackage = selfPkg,
            standbyHomeClassName = standbyCls,
        )
        assertEquals(BackgroundDisplayHomePolicy.PlanKind.BUILTIN_STANDBY_HOME, plan.kind)
    }

    @Test
    fun rejectsFallbackHomeSettingsResolverContactsAndBlockedPackages() {
        val candidates = listOf(
            BackgroundDisplayHomePolicy.HomeCandidate(
                packageName = "com.android.settings",
                className = "com.android.settings.FallbackHome",
                isSystemApp = true,
            ),
            BackgroundDisplayHomePolicy.HomeCandidate(
                packageName = "android",
                className = "com.android.internal.app.ResolverActivity",
                isSystemApp = true,
            ),
            BackgroundDisplayHomePolicy.HomeCandidate(
                packageName = "com.android.contacts",
                className = "com.android.contacts.activities.PeopleActivity",
                isSystemApp = true,
            ),
            BackgroundDisplayHomePolicy.HomeCandidate(
                packageName = "com.example.blockedlauncher",
                className = "com.example.blockedlauncher.SecondaryHome",
                isSystemApp = false,
            ),
        )
        val plan = BackgroundDisplayHomePolicy.selectDefaultHome(
            secondaryHomeCandidates = candidates,
            primaryHomeComponents = emptySet(),
            selfPackage = selfPkg,
            standbyHomeClassName = standbyCls,
            blockedPackages = setOf("com.example.blockedlauncher"),
        )
        assertEquals(BackgroundDisplayHomePolicy.PlanKind.BUILTIN_STANDBY_HOME, plan.kind)
    }

    @Test
    fun prefersSystemSecondaryLauncherOverThirdPartyCandidate() {
        val thirdParty = BackgroundDisplayHomePolicy.HomeCandidate(
            packageName = "com.thirdparty.home",
            className = "com.thirdparty.home.SecondaryActivity",
            launchMode = BackgroundDisplayHomePolicy.LAUNCH_MODE_STANDARD,
            isSystemApp = false,
        )
        val system = BackgroundDisplayHomePolicy.HomeCandidate(
            packageName = "com.google.android.apps.nexuslauncher",
            className = "com.android.launcher3.secondarydisplay.SecondaryDisplayLauncher",
            launchMode = BackgroundDisplayHomePolicy.LAUNCH_MODE_SINGLE_INSTANCE_PER_TASK,
            isSystemApp = true,
        )
        val plan = BackgroundDisplayHomePolicy.selectDefaultHome(
            secondaryHomeCandidates = listOf(thirdParty, system),
            primaryHomeComponents = setOf("com.google.android.apps.nexuslauncher/com.google.android.apps.nexuslauncher.NexusLauncherActivity"),
            selfPackage = selfPkg,
            standbyHomeClassName = standbyCls,
        )
        assertEquals(BackgroundDisplayHomePolicy.PlanKind.SYSTEM_SECONDARY_HOME, plan.kind)
        assertEquals(system.component, plan.component)
    }

    @Test
    fun enforcesNonDefaultDisplayGuardAndHomeForegroundLabelDetection() {
        assertFalse(BackgroundDisplayHomePolicy.isSafeSecondaryDisplay(0))
        assertFalse(BackgroundDisplayHomePolicy.isSafeSecondaryDisplay(-1))
        assertTrue(BackgroundDisplayHomePolicy.isSafeSecondaryDisplay(7))

        assertTrue(BackgroundDisplayHomePolicy.shouldFinishStandbyHome(0))
        assertTrue(BackgroundDisplayHomePolicy.shouldFinishStandbyHome(-1))
        assertFalse(BackgroundDisplayHomePolicy.shouldFinishStandbyHome(7))

        assertTrue(
            BackgroundDisplayHomePolicy.isHomeForegroundPackage(
                packageName = selfPkg,
                selfPackage = selfPkg,
                secondaryHomePackages = emptySet(),
            ),
        )
        assertTrue(
            BackgroundDisplayHomePolicy.isHomeForegroundPackage(
                packageName = "com.android.launcher3",
                selfPackage = selfPkg,
                secondaryHomePackages = setOf("com.android.launcher3"),
            ),
        )
        assertFalse(
            BackgroundDisplayHomePolicy.isHomeForegroundPackage(
                packageName = "com.tencent.mm",
                selfPackage = selfPkg,
                secondaryHomePackages = setOf("com.android.launcher3"),
            ),
        )
    }
}
