package com.dshpocket.agent.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BackgroundDisplayHomePolicyTest {
    private val selfPkg = "com.dshoutpost.p1.rurea"

    @Test
    fun standbyHomeStaysOffTheMainDisplay() {
        assertFalse(BackgroundDisplayHomePolicy.isSafeSecondaryDisplay(0))
        assertFalse(BackgroundDisplayHomePolicy.isSafeSecondaryDisplay(-1))
        assertTrue(BackgroundDisplayHomePolicy.isSafeSecondaryDisplay(7))

        assertTrue(BackgroundDisplayHomePolicy.shouldFinishStandbyHome(0))
        assertTrue(BackgroundDisplayHomePolicy.shouldFinishStandbyHome(-1))
        assertFalse(BackgroundDisplayHomePolicy.shouldFinishStandbyHome(7))
    }

    @Test
    fun onlyBackIsSentAsAKeyBecauseHomeAndRecentsReachTheMainScreen() {
        assertTrue(BackgroundDisplayHomePolicy.sendsAsKey("back"))
        assertFalse(BackgroundDisplayHomePolicy.sendsAsKey("home"))
        assertFalse(BackgroundDisplayHomePolicy.sendsAsKey("recents"))

        assertTrue(BackgroundDisplayHomePolicy.supportsKey("back"))
        assertTrue(BackgroundDisplayHomePolicy.supportsKey("home"))
        assertFalse(BackgroundDisplayHomePolicy.supportsKey("recents"))
        assertFalse(BackgroundDisplayHomePolicy.supportsKey("power"))
    }

    @Test
    fun onlyRureaItselfCountsAsTheHomeOfTheBackgroundDisplay() {
        assertTrue(BackgroundDisplayHomePolicy.isHomeForegroundPackage(selfPkg, selfPkg))
        assertFalse(BackgroundDisplayHomePolicy.isHomeForegroundPackage("com.miui.home", selfPkg))
        assertFalse(BackgroundDisplayHomePolicy.isHomeForegroundPackage("com.tencent.mm", selfPkg))
        assertFalse(BackgroundDisplayHomePolicy.isHomeForegroundPackage(null, selfPkg))
        assertFalse(BackgroundDisplayHomePolicy.isHomeForegroundPackage("", selfPkg))
    }

    @Test
    fun enterReachesTheBackgroundScreenButIsNoKeyTheModelCanPress() {
        assertEquals(66, BackgroundDisplayHomePolicy.keyCode("enter"))
        assertEquals(4, BackgroundDisplayHomePolicy.keyCode("back"))
        for (key in listOf("home", "recents", "power", "")) assertNull(key, BackgroundDisplayHomePolicy.keyCode(key))
        assertFalse(BackgroundDisplayHomePolicy.supportsKey("enter"))
    }
}
