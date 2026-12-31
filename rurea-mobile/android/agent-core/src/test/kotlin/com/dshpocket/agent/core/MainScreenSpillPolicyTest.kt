package com.dshpocket.agent.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MainScreenSpillPolicyTest {
    private fun app(id: Int) = ScreenTask(id, listOf("com.example.app$id"))

    private fun window(
        since: Long = 1_000L,
        before: List<ScreenTask> = listOf(app(1)),
        justInFront: Set<Int> = emptySet(),
        passed: Int? = null,
        handedOver: Boolean = false,
        userTaps: List<MainScreenSpillPolicy.Tap> = emptyList(),
    ) = MainScreenSpillPolicy.ActionWindow(
        since = since,
        before = before,
        justInFront = justInFront,
        passed = passed,
        handedOver = handedOver,
        selfPackages = setOf("com.dshoutpost.p1.rurea", "com.dshpocket"),
        homePackages = setOf("com.android.launcher", "com.miui.home"),
        userTaps = userTaps,
    )

    private fun arrival(
        taskId: Int = 20,
        packageName: String? = "com.example.target",
        at: Long = 1_500L,
        fromDisplay: Int = MainScreenSpillPolicy.UNKNOWN_DISPLAY,
        nowDisplay: Int = 0,
        standard: Boolean = true,
    ) = MainScreenSpillPolicy.Arrival(taskId, packageName, at, fromDisplay, nowDisplay, standard)

    @Test
    fun freshOrdinaryArrivalInsideTheActionWindowPullsBack() {
        assertEquals(
            MainScreenSpillPolicy.Verdict.PULL_BACK,
            MainScreenSpillPolicy.decide(arrival(), window()),
        )
    }

    @Test
    fun arrivalsOutsideTheWindowAreIgnored() {
        assertEquals(
            MainScreenSpillPolicy.Verdict.IGNORE,
            MainScreenSpillPolicy.decide(arrival(at = 999L), window()),
        )
        assertEquals(
            MainScreenSpillPolicy.Verdict.IGNORE,
            MainScreenSpillPolicy.decide(arrival(at = 4_001L), window()),
        )
        assertEquals(
            MainScreenSpillPolicy.Verdict.PULL_BACK,
            MainScreenSpillPolicy.decide(arrival(at = 4_000L), window()),
        )
    }

    @Test
    fun handedOverTakeoverNeverPullsAnythingBack() {
        assertEquals(
            MainScreenSpillPolicy.Verdict.IGNORE,
            MainScreenSpillPolicy.decide(arrival(), window(handedOver = true)),
        )
    }

    @Test
    fun rureaItselfAndHomeAreNeverSpill() {
        assertEquals(
            MainScreenSpillPolicy.Verdict.IGNORE,
            MainScreenSpillPolicy.decide(arrival(packageName = "com.dshpocket"), window()),
        )
        assertEquals(
            MainScreenSpillPolicy.Verdict.IGNORE,
            MainScreenSpillPolicy.decide(arrival(packageName = "com.miui.home"), window()),
        )
    }

    @Test
    fun unknownPackageAndNonStandardTasksAreIgnored() {
        assertEquals(
            MainScreenSpillPolicy.Verdict.IGNORE,
            MainScreenSpillPolicy.decide(arrival(packageName = null), window()),
        )
        assertEquals(
            MainScreenSpillPolicy.Verdict.IGNORE,
            MainScreenSpillPolicy.decide(arrival(standard = false), window()),
        )
    }

    @Test
    fun systemSecurityDialogsStayForTheUser() {
        assertEquals(
            MainScreenSpillPolicy.Verdict.LEAVE_FOR_USER,
            MainScreenSpillPolicy.decide(
                arrival(packageName = "com.miui.securitycenter"),
                window(),
                MainScreenSpillPolicy.WindowKind(systemSecurityDialog = true),
            ),
        )
    }

    @Test
    fun systemPickersStayForTheUser() {
        assertTrue(MainScreenSpillPolicy.isSystemPickerPackage("android"))
        assertFalse(MainScreenSpillPolicy.isSystemPickerPackage("com.example.target"))
        assertEquals(
            MainScreenSpillPolicy.Verdict.LEAVE_FOR_USER,
            MainScreenSpillPolicy.decide(
                arrival(packageName = "android"),
                window(),
                MainScreenSpillPolicy.WindowKind(systemPicker = true),
            ),
        )
    }

    @Test
    fun authenticatorsAndPasswordWindowsStayForTheUser() {
        assertEquals(
            MainScreenSpillPolicy.Verdict.LEAVE_FOR_USER,
            MainScreenSpillPolicy.decide(arrival(), window(), MainScreenSpillPolicy.WindowKind(authenticator = true)),
        )
        assertEquals(
            MainScreenSpillPolicy.Verdict.LEAVE_FOR_USER,
            MainScreenSpillPolicy.decide(arrival(), window(), MainScreenSpillPolicy.WindowKind(passwordField = true)),
        )
    }

    @Test
    fun userDrivenNavigationBeforeTheArrivalIsNotSpill() {
        assertEquals(
            MainScreenSpillPolicy.Verdict.IGNORE,
            MainScreenSpillPolicy.decide(
                arrival(),
                window(userTaps = listOf(MainScreenSpillPolicy.Tap(1_200L, "com.android.launcher"))),
            ),
        )
    }

    @Test
    fun aUserAlreadyOperatingTheArrivedAppKeepsIt() {
        assertEquals(
            MainScreenSpillPolicy.Verdict.LEAVE_FOR_USER,
            MainScreenSpillPolicy.decide(
                arrival(),
                window(userTaps = listOf(MainScreenSpillPolicy.Tap(1_800L, "com.example.target"))),
            ),
        )
    }

    @Test
    fun thePreviousMainTopTaskIsNotSpill() {
        assertEquals(
            MainScreenSpillPolicy.Verdict.IGNORE,
            MainScreenSpillPolicy.decide(arrival(taskId = 1), window(before = listOf(app(1)))),
        )
    }

    @Test
    fun theAppBehindTheOneInFrontIsNotSpill() {
        // It shows up when the one in front is closed or moved to the background screen, or after a swipe to it.
        assertEquals(MainScreenSpillPolicy.Verdict.IGNORE,
            MainScreenSpillPolicy.decide(arrival(taskId = 2), window(before = listOf(app(1), app(2), app(3)))))
        // The home screen lies between two apps opened from it. A swipe skips it.
        val home = ScreenTask(9, listOf("com.miui.home"))
        assertEquals(MainScreenSpillPolicy.Verdict.IGNORE,
            MainScreenSpillPolicy.decide(arrival(taskId = 2), window(before = listOf(app(1), home, app(2)))))
        assertEquals(MainScreenSpillPolicy.Verdict.IGNORE,
            MainScreenSpillPolicy.decide(arrival(taskId = 2), window(before = listOf(home, app(2)))))
    }

    @Test
    fun anActionInTheMiddleOfASwipeDoesNotTakeTheAppTheSwipeGoesTo() {
        // On HyperOS the home screen is in front for about 0.8 s during the swipe.
        val home = ScreenTask(9, listOf("com.miui.home"))
        val before = listOf(home, app(1), app(2))
        assertEquals(MainScreenSpillPolicy.Verdict.IGNORE,
            MainScreenSpillPolicy.decide(arrival(taskId = 2), window(before = before, justInFront = setOf(1, 9))))
        // The user has been on the home screen for a while, so nobody swiped from 1 to 2.
        assertEquals(MainScreenSpillPolicy.Verdict.PULL_BACK,
            MainScreenSpillPolicy.decide(arrival(taskId = 2), window(before = before, justInFront = setOf(9))))
    }

    @Test
    fun goingBackThroughSeveralAppsKeepsEachOfThem() {
        val before = listOf(app(1), app(2), app(3), app(4))
        fun verdict(task: Int, vararg seen: Int) =
            MainScreenSpillPolicy.decide(arrival(taskId = task), window(before = before, justInFront = seen.toSet()))
        assertEquals(MainScreenSpillPolicy.Verdict.IGNORE, verdict(3, 1, 2))
        assertEquals(MainScreenSpillPolicy.Verdict.IGNORE, verdict(4, 1, 2, 3))
        // Nobody passed through 2 or 3 on the way there.
        assertEquals(MainScreenSpillPolicy.Verdict.PULL_BACK, verdict(3, 1))
        assertEquals(MainScreenSpillPolicy.Verdict.PULL_BACK, verdict(4, 1, 2))
        // A new action between two swipes: 1 is behind 2 now, and the second swipe goes past it.
        assertEquals(MainScreenSpillPolicy.Verdict.IGNORE, MainScreenSpillPolicy.decide(
            arrival(taskId = 3), window(before = listOf(app(2), app(1), app(3)), justInFront = setOf(1, 2))))
    }

    @Test
    fun twoQuickSwipesOnHyperOsKeepTheAppTheyEndOn() {
        // 1 -> home for 0.8 s -> 3, and 2 in between was never in front.
        val home = ScreenTask(9, listOf("com.miui.home"))
        fun verdict(before: List<ScreenTask>, passed: Int?, task: Int = 3) =
            MainScreenSpillPolicy.decide(arrival(taskId = task), window(before = before, justInFront = setOf(1, 9), passed = passed))
        assertEquals(MainScreenSpillPolicy.Verdict.IGNORE, verdict(listOf(app(1), app(2), app(3), home), passed = 9))
        assertEquals("an action during the swipe", MainScreenSpillPolicy.Verdict.IGNORE, verdict(listOf(home, app(1), app(2), app(3)), passed = 9))
        assertEquals("nothing in between", MainScreenSpillPolicy.Verdict.PULL_BACK, verdict(listOf(app(1), app(2), app(3), home), passed = null))
        assertEquals("another app in between", MainScreenSpillPolicy.Verdict.PULL_BACK, verdict(listOf(app(1), app(2), app(3), home), passed = 1))
        assertEquals("an app that was not open", MainScreenSpillPolicy.Verdict.PULL_BACK, verdict(listOf(app(1), app(2), home), passed = 9))
    }

    @Test
    fun onlyAShortLookAtTheHomeScreenCounts() {
        val front = FrontTasks()
        front.saw(9, 1_000)
        front.saw(3, 1_500)
        assertEquals("nobody knows how long 9 had been there", null, front.passed())
        front.saw(9, 2_000)
        front.saw(9, 2_400)
        front.saw(3, 2_800)
        assertEquals(9, front.passed())
        front.saw(3, 30_000)
        assertEquals("still the same arrival", 9, front.passed())
        front.saw(4, 31_000)
        assertEquals("3 had been there for long", null, front.passed())
        front.saw(9, 32_000)
        front.saw(3, 35_001)
        assertEquals("the user stayed on the home screen", null, front.passed())
    }

    @Test
    fun whatWasInFrontIsForgottenAfterAFewSeconds() {
        val front = FrontTasks()
        front.saw(1, 1_000)
        front.saw(1, 60_000)
        front.saw(2, 61_000)
        assertEquals("1 was there until 2 came", setOf(1, 2), front.recent(66_000))
        assertEquals(emptySet<Int>(), front.recent(66_001))
        front.saw(3, 70_000)
        front.reset()
        front.saw(4, 70_100)
        assertEquals("a new run starts afresh", setOf(4), front.recent(70_100))
    }

    @Test
    fun anOlderAppBroughtToTheFrontIsStillSpill() {
        for (before in listOf(emptyList(), listOf(app(1)), listOf(app(1), app(2), app(20)))) {
            assertEquals("$before", MainScreenSpillPolicy.Verdict.PULL_BACK,
                MainScreenSpillPolicy.decide(arrival(taskId = 20), window(before = before)))
        }
    }

    @Test
    fun aTaskArrivesFromTheHelperAsItWasSent() {
        val shared = ScreenTask(7, listOf("com.android.chrome", "com.example.reader"))
        for (task in listOf(shared, app(1), ScreenTask(3, emptyList()))) assertEquals(task, ScreenTask.parse(task.line()))
        for (line in listOf("", " ", "x com.example", "-1 com.example", "0 com.example")) assertEquals(line, null, ScreenTask.parse(line))
    }

    @Test
    fun arrivalsFromAnotherSecondaryDisplayOrNotOnMainAreIgnored() {
        assertEquals(
            MainScreenSpillPolicy.Verdict.IGNORE,
            MainScreenSpillPolicy.decide(arrival(fromDisplay = 5), window()),
        )
        assertEquals(
            MainScreenSpillPolicy.Verdict.IGNORE,
            MainScreenSpillPolicy.decide(arrival(nowDisplay = 7), window()),
        )
        assertEquals(
            MainScreenSpillPolicy.Verdict.PULL_BACK,
            MainScreenSpillPolicy.decide(arrival(fromDisplay = 0), window()),
        )
    }

    @Test
    fun leaveForUserWinsOverPullBackEvenWithUserTaps() {
        assertEquals(
            MainScreenSpillPolicy.Verdict.LEAVE_FOR_USER,
            MainScreenSpillPolicy.decide(
                arrival(packageName = "com.android.permissioncontroller"),
                window(userTaps = listOf(MainScreenSpillPolicy.Tap(1_200L, null))),
                MainScreenSpillPolicy.WindowKind(systemSecurityDialog = true),
            ),
        )
    }
}
