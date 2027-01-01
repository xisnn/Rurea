package com.dshpocket.agent.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CollectionBudgetGuardTest {
    private val scroll = ToolCall("scroll", "phone_scroll", mapOf("direction" to "down"))
    private val tap = ToolCall("tap", "phone_tap", mapOf("element" to "n1"))
    private val type = ToolCall("type", "phone_type", mapOf("text" to "tea"))
    private val back = ToolCall("back", "phone_key", mapOf("key" to "back"))
    private val listing = screen("listing")
    private val detail = screen("item")

    @Test
    fun arbitraryAppsAndWeChatBrowsingHaveTheSameLimitsWithoutGoalKeywords() {
        for (pkg in listOf("com.taobao.taobao", "com.dianping.v1", "dev.sample.catalog", "com.google.android.chrome", "com.tencent.mm")) {
            val guard = CollectionBudgetGuard(32)
            val current = screen("article", pkg)
            repeat(2) { action(guard, scroll, current, current) }
            assertEquals("COLLECTION_SCROLL_STALLED", guard.before(scroll, 3, current)?.code)
            assertEquals("COLLECTION_WRAP_UP_RESERVED", guard.before(tap, 28, current)?.code)
        }
    }

    @Test
    fun excludesOnlyUiInfrastructureProvidedByTheHost() {
        val infrastructure = setOf("app.rurea", "android", "launcher.vendor", "settings.vendor", "permission.vendor")
        val guard = CollectionBudgetGuard(32) { it !in infrastructure }
        for (pkg in infrastructure) {
            val sys = screen("unchanged", pkg)
            repeat(35) { action(guard, scroll, sys, sys) }
            assertNull(guard.before(open(pkg), 29, sys))
        }
        assertFalse(guard.wrapUpDue(28))
        assertNull(guard.before(tap, 27, listing))
    }

    @Test
    fun searchesAndVisitsFiveItemsWithScrollsWithoutEarlySampleExhaustion() {
        val guard = CollectionBudgetGuard(64)
        val home = screen("home")
        action(guard, open(home.packageName), null, home)
        action(guard, tap, home, home.copy(fingerprint = "focused"))
        action(guard, type, home, home.copy(fingerprint = "typed"))
        action(guard, tap, home, listing)
        repeat(5) { index ->
            val item = screen("item-$index")
            action(guard, tap.copy(arguments = mapOf("element" to "n" + (index + 1))), listing, item)
            val lower = item.copy(fingerprint = "lower-$index")
            action(guard, scroll, item, lower)
            action(guard, scroll, lower, item.copy(fingerprint = "bottom-$index"))
            append(guard, "source $index")
            action(guard, back, item, listing)
        }
        val check = guard.before(scroll, 60, listing)!!
        assertEquals("COLLECTION_WRAP_UP_RESERVED", check.code)
        assertEquals(7, check.pageVisits)
        assertEquals(19, check.browsingActions)
        assertEquals(4, check.stepsRemaining)
    }

    @Test
    fun independentPageCapIgnoresScrollFramesAndBackNavigation() {
        val guard = CollectionBudgetGuard(64)
        repeat(16) { index ->
            val item = screen("item-$index")
            action(guard, tap.copy(arguments = mapOf("element" to "n$index")), listing, item)
            action(guard, scroll, item, screen("same-item-new-viewport-$index"))
            action(guard, back, item, listing)
            append(guard, "source $index")
        }
        val block = guard.before(tap, 5, listing)!!
        assertEquals("COLLECTION_PAGE_VISIT_LIMIT", block.code)
        assertEquals(16, block.pageVisits)
        assertEquals(32, block.browsingActions)
        assertTrue(block.instruction.contains("next app"))
        assertNull(guard.before(back, 5, detail))
    }

    @Test
    fun actionCeilingIncludesFailedActionsAndCannotBeResetByNotes() {
        val guard = CollectionBudgetGuard(64)
        repeat(40) { index ->
            action(guard, tap, listing, null, status = ToolStatus.ERROR)
            append(guard, "unique $index")
        }
        val block = guard.before(type, 1, listing)!!
        assertEquals("COLLECTION_APP_ACTION_LIMIT", block.code)
        assertTrue(block.content().contains("\"browsingActions\":40"))
        assertEquals(0, block.pageVisits)
    }

    @Test
    fun pageScrollCapSurvivesViewportChangesReadsAndSamePageTaps() {
        val guard = CollectionBudgetGuard(64)
        var current = detail
        repeat(5) { index ->
            val after = current.copy(fingerprint = "scrolled-${index}")
            action(guard, scroll, current, after)
            action(guard, ToolCall("observe", "phone_screen"), after, after)
            action(guard, tap, after, after.copy(fingerprint = "focus-$index"))
            current = after
        }
        assertEquals("COLLECTION_PAGE_SCROLL_LIMIT", guard.before(scroll, 2, current)?.code)
        action(guard, back, current, listing)
        assertNull(guard.before(scroll, 3, listing))
    }

    @Test
    fun unchangedAndFailedScrollsTriggerStructuredStall() {
        val guard = CollectionBudgetGuard(32)
        action(guard, scroll, detail, detail)
        action(guard, scroll, detail, null, status = ToolStatus.ERROR)
        val block = guard.before(scroll, 3, detail)!!
        assertEquals("COLLECTION_SCROLL_STALLED", block.code)
        assertTrue(block.instruction.contains("Go back"))
        assertNull(guard.before(tap, 3, detail))
    }

    @Test
    fun eightChangedVideoScreensNeverTriggerTheUnchangedScrollStall() {
        val guard = CollectionBudgetGuard(32)
        var current = screen("video-0", "dev.example.video")
        repeat(8) { index ->
            val next = screen("video-${index + 1}", current.packageName)
            val nextPage = next.copy(pageFingerprint = "video-page-${index + 1}")
            assertNull(guard.before(scroll, index + 1, current))
            guard.after(scroll, ToolStatus.OK, current, nextPage, index + 1)
            current = next
        }
        assertNull(guard.before(tap, 9, current))
    }

    @Test
    fun onlyNewSuccessfullyAppendedNotesResetLossThreshold() {
        val guard = CollectionBudgetGuard(64)
        append(guard, "Existing note")
        repeat(16) { action(guard, tap, listing, listing) }
        append(guard, "  Existing\n note ")
        append(guard, "Failed note", ToolStatus.ERROR)
        assertEquals("COLLECTION_NO_NEW_NOTES", guard.before(tap, 9, listing)?.code)
        append(guard, "New note")
        assertNull(guard.before(tap, 10, listing))
    }

    @Test
    fun pausingForANoteSaysThatBrowsingGoesOnAfterIt() {
        val guard = CollectionBudgetGuard(80)
        repeat(12) { index ->
            assertEquals("", guard.reminder())
            action(guard, tap.copy(arguments = mapOf("element" to "n$index")), listing, listing)
        }
        assertTrue(guard.reminder().contains("workspace_append"))
        assertEquals("said once", "", guard.reminder())
        repeat(4) { action(guard, tap, listing, listing) }
        val pause = guard.before(tap, 20, listing)!!
        assertEquals("COLLECTION_NO_NEW_NOTES", pause.code)
        assertTrue(pause.instruction.contains("workspace_append") && pause.instruction.contains("go on browsing"))
        assertTrue("a note must not be made up", pause.instruction.contains("Never note what you did not see"))
        append(guard, "16GB+256GB 5099")
        repeat(12) { action(guard, tap, listing, listing) }
        assertTrue("again after the next twelve", guard.reminder().isNotEmpty())
        action(guard, tap, listing, listing)
        action(guard, ToolCall("table", "workspace_write", mapOf("path" to "a.md", "content" to "| 16GB | 5099 |")), null, null)
        repeat(11) { action(guard, tap, listing, listing) }
    }

    @Test
    fun whoeverCollectsNothingIsHeldUpOnceAndNeedsNoFile() {
        val guard = CollectionBudgetGuard(80)
        var current = listing
        // “Scroll down twenty times”: a page that changes with every scroll.
        fun down(index: Int) { val next = listing.copy(fingerprint = "s$index", pageFingerprint = "s$index"); action(guard, scroll, current, next); current = next }
        repeat(16) { down(it) }
        assertTrue(guard.reminder().contains("write no file"))
        val pause = guard.before(scroll, 20, current)!!
        assertEquals("COLLECTION_NO_NEW_NOTES", pause.code)
        assertTrue(pause.instruction, pause.instruction.contains("write no file and repeat this call"))
        // Repeating the call is the answer; it is not asked again.
        for (index in 16..38) down(index)
        assertEquals("", guard.reminder())
        assertEquals("the share of one app still ends", "COLLECTION_APP_ACTION_LIMIT", run { down(39); guard.before(scroll, 50, current)?.code })
    }

    @Test
    fun aFirstNoteMakesItACollectionAgain() {
        val guard = CollectionBudgetGuard(80)
        repeat(16) { action(guard, tap, listing, listing) }
        assertEquals("COLLECTION_NO_NEW_NOTES", guard.before(tap, 17, listing)?.code)
        append(guard, "16GB 5099")
        repeat(16) { action(guard, tap, listing, listing) }
        assertEquals("COLLECTION_NO_NEW_NOTES", guard.before(tap, 40, listing)?.code)
    }

    @Test
    fun aNoteWrittenInTimeTakesTheReminderBack() {
        val guard = CollectionBudgetGuard(80)
        repeat(12) { action(guard, tap, listing, listing) }
        append(guard, "found one")
        assertEquals("", guard.reminder())
    }

    @Test
    fun comparingFiveShopsGivesEachItsOwnShare() {
        val guard = CollectionBudgetGuard(80)
        var before: CollectionBudgetGuard.Screen? = null
        for (shop in 1..5) {
            val pkg = "dev.sample.shop$shop"
            val home = screen("home", pkg)
            action(guard, open(pkg), before, home)
            // Fifteen actions in each shop, one note at the end: more than thirty actions and twelve pages in all.
            repeat(4) { index ->
                val results = screen("results-$index", pkg)
                action(guard, tap.copy(arguments = mapOf("element" to "n$index")), home, results)
                action(guard, scroll, results, results.copy(fingerprint = "lower-$index"))
                action(guard, type, results, results)
                if (index < 2) action(guard, scroll, results, results.copy(fingerprint = "bottom-$index"))
            }
            append(guard, "shop $shop 5099")
            before = home
        }
        assertNull(guard.before(tap, 70, before))
    }

    @Test
    fun aUsedUpAppLeavesTheOtherAppsAndLinksOpen() {
        val guard = CollectionBudgetGuard(80)
        repeat(40) { index ->
            action(guard, tap, listing, listing)
            append(guard, "note $index")
        }
        val block = guard.before(tap, 41, listing)!!
        assertEquals("COLLECTION_APP_ACTION_LIMIT", block.code)
        assertTrue(block.instruction.contains("next app") && block.instruction.contains("could not check"))
        assertEquals("COLLECTION_APP_ACTION_LIMIT", guard.before(open(listing.packageName), 41, null)?.code)
        assertNull(guard.before(ToolCall("url", "phone_open_url", mapOf("url" to "https://example.test")), 41, listing))
        val other = screen("home", "dev.sample.other")
        action(guard, open(other.packageName), listing, other, 42)
        assertNull(guard.before(tap, 43, other))
    }

    @Test
    fun hoppingBetweenAppsWithoutNotesStillEnds() {
        val guard = CollectionBudgetGuard(80)
        var last: String? = null
        var done = 0
        for (index in 0 until 400) {
            val page = screen("feed", "dev.sample.shop" + index % 20)
            last = guard.before(tap, 5, page)?.code
            if (last != null) break
            guard.after(tap, ToolStatus.OK, page, page, 5)
            done++
        }
        assertEquals("COLLECTION_BROWSING_ACTION_LIMIT", last)
        assertEquals(120, done)
    }

    @Test
    fun refusesKnownRouteIntoRepeatedItemWithoutBlockingOtherItems() {
        val guard = CollectionBudgetGuard(32)
        repeat(3) {
            action(guard, tap, listing, detail)
            action(guard, back, detail, listing)
        }
        assertEquals("COLLECTION_REPEATED_PAGE", guard.before(tap, 3, listing)?.code)
        assertNull(guard.before(tap.copy(arguments = mapOf("element" to "n2")), 3, listing))
        assertNull(guard.before(back, 3, detail))
    }

    @Test
    fun wrapUpBlocksNewAppUrlAndPageBrowsingButAllowsWorkspaceTools() {
        val guard = CollectionBudgetGuard(32)
        assertFalse(guard.wrapUpDue(28))
        action(guard, scroll, detail, detail, 27)
        assertTrue(guard.wrapUpDue(28))
        val block = guard.before(tap, 28, detail)!!
        assertEquals("COLLECTION_WRAP_UP_RESERVED", block.code)
        assertEquals(4, block.stepsRemaining)
        assertEquals("COLLECTION_WRAP_UP_RESERVED", guard.before(open("com.tencent.mm"), 29, detail)?.code)
        assertEquals("COLLECTION_WRAP_UP_RESERVED", guard.before(ToolCall("url", "phone_open_url"), 29, null)?.code)
        for (tool in listOf("workspace_read", "workspace_append", "workspace_write", "doc_create_word", "workspace_export_public", "phone_share_file")) {
            assertNull(guard.before(ToolCall("wrap", tool), 31, detail))
        }
    }

    @Test
    fun onlySuccessfulTargetedShareAllowsReceiverActionsDuringWrapUp() {
        val guard = CollectionBudgetGuard(32)
        val publisher = screen("article", "com.tencent.mm")
        val receiver = screen("select contact", publisher.packageName)
        val confirmation = screen("confirm", publisher.packageName)
        action(guard, scroll, publisher, publisher, 27)
        val share = outbound("phone_share_file", receiver.packageName)
        action(guard, share, publisher, publisher, 28, ToolStatus.ERROR)
        assertEquals("COLLECTION_WRAP_UP_RESERVED", guard.before(tap, 28, publisher)?.code)
        action(guard, share, publisher, receiver, 29)
        action(guard, tap, receiver, confirmation, 30)
        action(guard, back, confirmation, publisher, 31)
        assertEquals("COLLECTION_WRAP_UP_RESERVED", guard.before(tap, 31, publisher)?.code)
    }

    @Test
    fun targetBoundExportSupportsManualSelectionAndCannotExemptOtherApps() {
        val guard = CollectionBudgetGuard(32)
        val receiver = screen("attachment picker", "com.tencent.mobileqq")
        action(guard, scroll, detail, detail)
        action(guard, outbound("workspace_export_public", null), detail, detail, 28)
        assertEquals("COLLECTION_WRAP_UP_RESERVED", guard.before(open(receiver.packageName), 29, detail)?.code)
        action(guard, outbound("workspace_export_public", receiver.packageName), detail, detail, 29)
        action(guard, open(receiver.packageName), detail, receiver, 30)
        assertNull(guard.before(tap, 30, receiver))
        assertEquals("COLLECTION_WRAP_UP_RESERVED", guard.before(tap, 30, screen("feed", "com.tencent.mm"))?.code)
        assertEquals("COLLECTION_WRAP_UP_RESERVED", guard.before(tap, 31, receiver)?.code)
    }

    @Test
    fun deliveryInteractionLimitAndExpiryAreIndependentOfTheSampleBudget() {
        val receiver = screen("picker", "com.tencent.mm")
        val guard = CollectionBudgetGuard(40)
        action(guard, scroll, detail, detail)
        action(guard, outbound("phone_share_file", receiver.packageName), detail, receiver, 33)
        repeat(8) { assertNull(guard.before(tap, 36, receiver)) }
        assertEquals("DELIVERY_NAVIGATION_LIMIT", guard.before(tap, 36, receiver)?.code)
        val expired = guard.before(tap, 40, receiver)!!
        assertEquals("COLLECTION_WRAP_UP_RESERVED", expired.code)
        assertEquals(1, expired.browsingActions)
    }

    @Test
    fun verifiedMediaMilestonesPermitReceiverEditingWithPageAndRunLimitsStillInPlace() {
        val guard = CollectionBudgetGuard(48)
        val studio = screen("studio", "dev.rurea.studiofixture")
        val receiver = screen("composer", "dev.rurea.publishfixture")
        repeat(120) { index ->
            val shop = screen("shop", "dev.sample.shop" + index % 4)
            action(guard, tap, shop, shop, status = ToolStatus.ERROR)
            append(guard, "note " + index)
        }
        val wait = ToolCall("wait", "phone_wait_for", mapOf("expectNewMedia" to true))
        guard.after(wait, ToolStatus.OK, studio, studio, 19, """{"code":"TEXT_FOUND"}""")
        assertEquals("COLLECTION_BROWSING_ACTION_LIMIT", guard.before(tap, 20, studio)?.code)
        val output = """{"code":"NEW_MEDIA","media":{"uri":"content://media/external/video/media/52"}}"""
        guard.after(wait, ToolStatus.OK, studio, studio, 20, output)
        action(guard, tap, studio, studio, 21)
        val share = ToolCall("deliver", "phone_share_file", mapOf("path" to "edited.mp4", "targetPackage" to receiver.packageName))
        action(guard, share, studio, receiver, 22)
        action(guard, type, receiver, receiver, 27)
        action(guard, tap, receiver, receiver, 28)
        repeat(2) { action(guard, scroll, receiver, receiver, 29) }
        assertEquals("COLLECTION_SCROLL_STALLED", guard.before(scroll, 30, receiver)?.code)
        assertNull(guard.before(ToolCall("handoff", "phone_handoff"), 30, receiver))
        assertEquals("COLLECTION_BROWSING_ACTION_LIMIT", guard.before(tap, 31, receiver.copy(displayId = 4))?.code)
        guard.after(wait, ToolStatus.OK, receiver, receiver, 46, output)
        assertTrue(guard.wrapUpDue(46))
    }

    @Test
    fun publicMediaExportAllowsOneSelectedReceiverNearWrapUp() {
        val guard = CollectionBudgetGuard(32)
        action(guard, scroll, detail, detail, 27)
        assertTrue(guard.wrapUpDue(28))
        guard.after(ToolCall("export", "workspace_export_media"), ToolStatus.OK, detail, detail, 28,
            """{"code":"MEDIA_EXPORTED","uri":"content://media/external_primary/video/media/19"}""")
        assertFalse(guard.wrapUpDue(29))
        val receiver = screen("picker", "dev.example.receiver")
        action(guard, open(receiver.packageName), detail, receiver, 29)
        action(guard, type, receiver, receiver, 30)
        assertEquals("COLLECTION_WRAP_UP_RESERVED", guard.before(open("dev.example.other"), 31, receiver)?.code)
    }

    private fun screen(fingerprint: String, pkg: String = "dev.sample.catalog") = CollectionBudgetGuard.Screen(pkg, fingerprint)

    private fun open(pkg: String) = ToolCall("open", "phone_open", mapOf("package" to pkg))

    private fun outbound(tool: String, pkg: String?) = ToolCall("outbound", tool, mapOf("targetPackage" to pkg))

    private fun append(guard: CollectionBudgetGuard, content: String, status: ToolStatus = ToolStatus.OK) {
        action(guard, ToolCall("note", "workspace_append", mapOf("content" to content)), null, null, status = status)
    }

    private fun action(
        guard: CollectionBudgetGuard,
        call: ToolCall,
        before: CollectionBudgetGuard.Screen?,
        after: CollectionBudgetGuard.Screen?,
        step: Int = 1,
        status: ToolStatus = ToolStatus.OK,
    ) {
        assertNull(guard.before(call, step, before))
        guard.after(call, status, before, after, step)
    }
}
