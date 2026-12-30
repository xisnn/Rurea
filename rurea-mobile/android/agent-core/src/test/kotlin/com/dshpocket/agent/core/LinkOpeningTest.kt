package com.dshpocket.agent.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkOpeningTest {
    private val chrome = LinkOpening.Handler("com.android.chrome", "com.google.android.apps.chrome.Main")
    private val firefox = LinkOpening.Handler("org.mozilla.firefox", "org.mozilla.firefox.IntentReceiver")
    private val pay = LinkOpening.Handler("com.pay.app", "com.pay.app.Link")
    private val chooser = LinkOpening.Handler("android", "com.android.internal.app.ResolverActivity")
    private val refusal = { target: String -> if (target == pay.packageName) "PAYMENT_HARD_DENIED" else null }

    @Test fun theAppTheUserSetIsUsedAndNeverSwapped() {
        assertEquals(LinkOpening.Choice.Open(firefox), LinkOpening.choose(firefox, listOf(chrome, firefox), refusal))
        assertEquals(LinkOpening.Choice.Refused("PAYMENT_HARD_DENIED"), LinkOpening.choose(pay, listOf(pay, chrome), refusal))
    }

    @Test fun withoutADefaultTheChooserIsNotLeftWaitingInTheBackground() {
        for (default in listOf(chooser, null)) {
            assertEquals(LinkOpening.Choice.Open(chrome), LinkOpening.choose(default, listOf(chrome, firefox), refusal))
            assertEquals(LinkOpening.Choice.Open(firefox), LinkOpening.choose(default, listOf(pay, firefox), refusal))
            assertEquals(LinkOpening.Choice.Refused("PAYMENT_HARD_DENIED"), LinkOpening.choose(default, listOf(pay), refusal))
            assertTrue((LinkOpening.choose(default, emptyList(), refusal) as LinkOpening.Choice.Refused).code.startsWith("LINK_NO_APP"))
        }
    }

    @Test fun theAppInFrontOfTheUserIsNotTakenAway() {
        val busy = { target: String -> if (target == chrome.packageName) LinkOpening.inUse("Chrome") else null }
        val refused = LinkOpening.choose(chrome, listOf(chrome, firefox), busy) as LinkOpening.Choice.Refused
        assertTrue(refused.code.startsWith("LINK_APP_IN_USE") && "没有打开" in refused.code && "web_fetch" in refused.code)
        assertEquals("with no default app a free one is taken", LinkOpening.Choice.Open(firefox), LinkOpening.choose(chooser, listOf(chrome, firefox), busy))
    }

    @Test fun onlyWhatWasSeenOnTheBackgroundScreenCountsAsOpened() {
        fun said(front: String?) = LinkOpening.receipt("https://a.example/x", chrome.packageName, "Chrome", front)
        assertEquals(ToolStatus.OK, said(chrome.packageName).status)
        assertTrue(said(chrome.packageName).content.startsWith("已在后台屏用「Chrome」打开链接：https://a.example/x"))
        assertTrue("还没确认" in said(null).content && "已在后台屏" !in said(null).content)
        assertEquals(ToolStatus.ERROR, said("com.shop").status)
        assertTrue("com.shop" in said("com.shop").content)
    }

    @Test fun aLinkNeedsTheMainScreenOnlyWhenTheRunWorksThere() {
        assertTrue(BackgroundKeepAlivePolicy.needsMainScreen("phone_open_url", 0, false))
        for (id in listOf(-1, 7)) assertFalse(BackgroundKeepAlivePolicy.needsMainScreen("phone_open_url", id, false))
        assertTrue("the share sheet asks the user", BackgroundKeepAlivePolicy.needsMainScreen("phone_share", 7, false))
        assertTrue(BackgroundKeepAlivePolicy.needsPhoneSeat("phone_open_url", ToolRisk.WRITE))
    }
}
