package com.dshpocket.agent.core

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.put

/**
 * Run-local navigation limits. The host supplies trusted screen and app identity.
 *
 * Each app has its own share, so that comparing several shops does not use up the search in the first one. Turning in
 * circles is stopped wherever it happens: the same page again, scrolls that change nothing. Long browsing without a note is
 * held up once; whoever collects nothing repeats the call and goes on.
 */
class CollectionBudgetGuard(
    private val maxSteps: Int,
    /** Hears of every step that comes back, also those inside a batch. */
    private val trail: BrowsingTrail? = null,
    private val isApplication: (String) -> Boolean = { true },
) {
    data class Screen(
        val packageName: String,
        val fingerprint: String?,
        val pageFingerprint: String? = fingerprint,
        val displayId: Int = 0,
        /** Another activity of the same app has another window. Null when not known. */
        val windowId: Int? = null,
    )

    data class Block(
        val code: String,
        val instruction: String,
        val pageVisits: Int,
        val browsingActions: Int,
        val stepsRemaining: Int,
    ) {
        fun content(): String = buildJsonObject {
            put("code", code)
            put("instruction", instruction)
            put("pageVisits", pageVisits)
            put("browsingActions", browsingActions)
            put("stepsRemaining", stepsRemaining)
        }.toString()
    }

    /** [noNotes]: the pause was answered by going on, so this app is not being collected from. */
    private class Share(var actions: Int = 0, var withoutNotes: Int = 0, var noNotes: Boolean = false)
    private data class Page(val packageName: String, val displayId: Int, val fingerprint: String)
    private data class Route(val origin: Page, val tool: String, val arguments: String)
    private data class Delivery(
        var target: String?,
        val initialScreen: Screen?,
        val expiresAtStep: Int,
        val exported: Boolean,
        val media: Boolean = false,
        var entered: Boolean = false,
        var actions: Int = 0,
        var page: Page? = null,
        var scrolls: Int = 0,
        var unchangedScrolls: Int = 0,
    )

    private var collecting = false
    private var browsingActions = 0
    private val shares = mutableMapOf<String, Share>()
    private var noteReminder = false
    private var scrolls = 0
    private var unchangedScrolls = 0
    private var activePage: Page? = null
    private var lastAppScreen: Screen? = null
    private val visited = mutableMapOf<Page, Int>()
    private val routes = mutableMapOf<Route, Page>()
    private val savedNoteDigests = mutableSetOf<String>()
    private var delivery: Delivery? = null
    private val mediaMilestones = mutableSetOf<String>()

    fun needsScreen(call: ToolCall): Boolean = call.name in BROWSING || call.name in OUTBOUND ||
        call.name in MEDIA_MILESTONES || call.name == "phone_key"

    fun wrapUpDue(step: Int): Boolean = collecting && maxSteps - step <= WRAP_UP_STEPS &&
        delivery?.let { it.media && step <= it.expiresAtStep } != true

    fun before(call: ToolCall, step: Int, screen: Screen?): Block? {
        if (call.name !in BROWSING) return null
        val explicitTarget = (call.arguments["package"] as? String).takeIf { call.name in APP_OPENS }
        val phase = delivery
        if (phase != null) {
            if (step <= phase.expiresAtStep && deliveryAction(phase, call, explicitTarget, screen)) {
                if (phase.actions >= if (phase.media) MEDIA_ACTION_LIMIT else DELIVERY_ACTION_LIMIT) {
                    return block("DELIVERY_NAVIGATION_LIMIT", step, "Stop navigating the receiver. Report the delivery status or ask the user to finish sending.")
                }
                if (call.name == "phone_scroll") {
                    val code = when {
                        phase.unchangedScrolls >= UNCHANGED_SCROLL_LIMIT -> "COLLECTION_SCROLL_STALLED"
                        phase.scrolls >= PAGE_SCROLL_LIMIT -> "COLLECTION_PAGE_SCROLL_LIMIT"
                        else -> null
                    }
                    if (code != null) return block(code, step, "Stop scrolling this page. Change the current view or use phone_handoff.")
                    phase.scrolls++
                }
                phase.actions++
                return null
            }
            delivery = null
        }

        val browsingPackage = explicitTarget ?: screen?.packageName ?: lastAppScreen?.packageName
        if (call.name != "phone_open_url" && (browsingPackage == null || !isApplication(browsingPackage))) return null
        val live = screen?.takeIf { isApplication(it.packageName) }
        if (live != null && (activePage == null || !sameApp(live, lastAppScreen))) {
            activePage = page(live)
            resetScrolls()
        }
        if (live != null) lastAppScreen = live
        collecting = collecting || call.name == "phone_scroll" || browsingActions + 1 >= COLLECTION_START_ACTIONS
        // Where a link leads is not known yet, so it does not count for the app it is opened from.
        val app = if (call.name == "phone_open_url") LINKS else browsingPackage!!
        val share = shares.getOrPut(app) { Share() }
        val repeated = routes[route(call, page(live))] ?: activePage.takeIf { call.name == "phone_scroll" }
        val code = when {
            wrapUpDue(step) -> "COLLECTION_WRAP_UP_RESERVED"
            browsingActions >= BROWSING_ACTION_LIMIT -> "COLLECTION_BROWSING_ACTION_LIMIT"
            share.actions >= APP_ACTION_LIMIT -> "COLLECTION_APP_ACTION_LIMIT"
            pagesIn(app) >= PAGE_VISIT_LIMIT && call.name in PAGE_NAVIGATION -> "COLLECTION_PAGE_VISIT_LIMIT"
            share.withoutNotes >= NO_NOTES_LIMIT && !share.noNotes -> "COLLECTION_NO_NEW_NOTES".also { share.noNotes = true }
            (visited[repeated] ?: 0) >= REPEAT_VISIT_LIMIT -> "COLLECTION_REPEATED_PAGE"
            call.name == "phone_scroll" && unchangedScrolls >= UNCHANGED_SCROLL_LIMIT -> "COLLECTION_SCROLL_STALLED"
            call.name == "phone_scroll" && scrolls >= PAGE_SCROLL_LIMIT -> "COLLECTION_PAGE_SCROLL_LIMIT"
            else -> null
        }
        if (code != null) {
            val instruction = when (code) {
                in PAGE_BLOCKS ->
                    "Stop scrolling or reopening this page. Go back or choose a different item. Save any new findings now, or finish the document."
                "COLLECTION_NO_NEW_NOTES" ->
                    "Browsing is paused, not over: $NO_NOTES_LIMIT actions in this app without a saved note. If you are collecting facts for the answer, " +
                        "use workspace_append now to save what you saw here and where, such as names and prices, then go on browsing, or finish if the " +
                        "notes are enough. Never note what you did not see. If the task needs no notes, for example only scrolling or finding one " +
                        "thing, write no file and repeat this call; it goes through."
                in APP_BLOCKS ->
                    "This app's share of browsing is used up. Save what you found here, then go on with the next app the task needs. " +
                        "If there is none, finish with the saved notes and say what you could not check."
                else ->
                    "Stop browsing. If the user asked for a document, read the saved workspace notes and create the requested .md, .docx, .xlsx, .pptx or .pdf now. " +
                        "Export or share it if requested. Record the protection in the collection summary. Otherwise answer now and write no file. Say what you could not check."
            }
            return block(code, step, instruction, app.takeIf { code !in RUN_BLOCKS })
        }

        browsingActions++
        share.actions++
        if (++share.withoutNotes == NOTE_REMINDER_AT && !share.noNotes) noteReminder = true
        if (call.name == "phone_scroll") scrolls++
        return null
    }

    fun after(call: ToolCall, status: ToolStatus, before: Screen?, after: Screen?, step: Int, content: String? = null) {
        trail?.record(call, status, before, after)
        if (call.name in SAVES && status == ToolStatus.OK) {
            val content = (call.arguments["content"] as? String)?.trim()?.replace(WHITESPACE, " ")
            if (!content.isNullOrBlank() && savedNoteDigests.add(digestArguments(mapOf("content" to content)))) {
                shares.values.forEach { it.withoutNotes = 0; it.noNotes = false }
                noteReminder = false
            }
        }
        if (call.name in OUTBOUND) {
            val target = (call.arguments["targetPackage"] as? String)?.takeIf { status == ToolStatus.OK && isApplication(it) }
            val media = call.name == "phone_share_file" && MediaPipeline.mime(call.arguments["path"] as? String ?: "") != null
            delivery = target?.let { Delivery(it, before, step + if (media) MEDIA_STEPS else DELIVERY_STEPS,
                call.name == "workspace_export_public", media = media) }
            return
        }
        if (call.name in MEDIA_MILESTONES) {
            val uri = if (status == ToolStatus.OK && content != null) mediaMilestone(call.name, content) else null
            if (uri != null && mediaMilestones.add(uri)) {
                val origin = before ?: after
                delivery = Delivery(null, origin, step + MEDIA_STEPS, exported = true, media = true)
            }
            return
        }
        val phase = delivery
        if (phase != null && needsScreen(call)) {
            if (call.name == "phone_scroll") {
                if (status == ToolStatus.OK && after?.fingerprint != null && after != before) phase.unchangedScrolls = 0
                else phase.unchangedScrolls++
            }
            if (status == ToolStatus.OK) {
                if (after != null && after.packageName == phase.target && (phase.exported || after != phase.initialScreen)) phase.entered = true
                if (call.name != "phone_scroll" && after != null && page(after) != phase.page) resetDeliveryScrolls(phase, after)
                if (phase.entered && after != null && after.packageName != phase.target ||
                    call.name == "phone_key" && (call.arguments["key"] != "back" || after != null && after == phase.initialScreen)
                ) delivery = null
            }
            return
        }
        if (!needsScreen(call)) return
        val liveAfter = after?.takeIf { isApplication(it.packageName) }
        if (call.name == "phone_scroll" && (before ?: lastAppScreen)?.packageName?.let(isApplication) == true) {
            if (status == ToolStatus.OK && liveAfter?.fingerprint != null && liveAfter != before) {
                unchangedScrolls = 0
            }
            else unchangedScrolls++
        }
        if (status != ToolStatus.OK || page(before) == page(after) && sameApp(before, after)) return
        val changedApp = !sameApp(before, after)
        if (call.name != "phone_scroll" && call.name !in PAGE_NAVIGATION && call.name != "phone_key" && !changedApp) return
        val destination = page(liveAfter)
        if (destination != null && call.name in PAGE_NAVIGATION) {
            route(call, page(before))?.let { routes[it] = destination }
            visited[destination] = (visited[destination] ?: 0) + 1
        }
        activePage = destination
        lastAppScreen = liveAfter
        resetScrolls()
    }

    /** Said once, before browsing is paused for want of a note. */
    fun reminder(): String {
        if (!noteReminder) return ""
        noteReminder = false
        return "\n[Harness Notice: $NOTE_REMINDER_AT browsing actions in this app without a saved note. If you are collecting, save what you have seen " +
            "with workspace_append now, prices and names included. If the task needs no notes, go on and write no file.]"
    }

    private fun pagesIn(app: String) = visited.keys.count { it.packageName == app }

    private fun deliveryAction(phase: Delivery, call: ToolCall, target: String?, screen: Screen?): Boolean {
        if (phase.initialScreen != null && screen != null && screen.displayId != phase.initialScreen.displayId) return false
        if (call.name in APP_OPENS) {
            if (!phase.exported || phase.entered || target == null || !isApplication(target)) return false
            if (phase.media && phase.target == null) phase.target = target
            return target == phase.target
        }
        if (call.name == "phone_open_url" || screen == null || !isApplication(screen.packageName)) return false
        if (phase.media && phase.target == null && screen.packageName == phase.initialScreen?.packageName) {
            // A producer can continue working while the next receiver has yet to be selected.
            if (phase.page == null) phase.page = page(screen)
            return true
        }
        if (screen.packageName != phase.target) return false
        if (!phase.exported && !phase.entered && screen == phase.initialScreen) return false
        phase.entered = true
        if (phase.page == null) phase.page = page(screen)
        return true
    }

    private fun resetDeliveryScrolls(phase: Delivery, screen: Screen) {
        phase.page = page(screen)
        phase.scrolls = 0
        phase.unchangedScrolls = 0
    }

    private fun mediaMilestone(tool: String, content: String): String? {
        val result = runCatching { Json.parseToJsonElement(content) as? JsonObject }.getOrNull() ?: return null
        val code = (result["code"] as? JsonPrimitive)?.content
        val item = when {
            tool == "workspace_export_media" && code == "MEDIA_EXPORTED" -> result
            tool != "workspace_export_media" && code == "NEW_MEDIA" -> result["media"] as? JsonObject
            else -> null
        }
        return (item?.get("uri") as? JsonPrimitive)?.content?.takeIf { it.startsWith("content://media/") }
    }

    private fun page(screen: Screen?): Page? = screen?.pageFingerprint?.let { Page(screen.packageName, screen.displayId, it) }

    private fun route(call: ToolCall, origin: Page?): Route? =
        origin?.takeIf { call.name in PAGE_NAVIGATION }?.let { Route(it, call.name, digestArguments(call.arguments)) }

    private fun sameApp(first: Screen?, second: Screen?): Boolean =
        first?.packageName == second?.packageName && first?.displayId == second?.displayId

    private fun resetScrolls() {
        scrolls = 0
        unchangedScrolls = 0
    }

    /** The counts are those of [app], or of the whole run without one. */
    private fun block(code: String, step: Int, instruction: String, app: String? = null) = Block(
        code, instruction,
        pageVisits = if (app == null) visited.size else pagesIn(app),
        browsingActions = if (app == null) browsingActions else shares[app]?.actions ?: 0,
        stepsRemaining = (maxSteps - step).coerceAtLeast(0),
    )

    companion object {
        const val WRAP_UP_STEPS = 4
        /** For one app: a search for a dozen variants of a product needs about this much. */
        const val PAGE_VISIT_LIMIT = 16
        const val APP_ACTION_LIMIT = 40
        /** For the whole run. A batch runs many actions in one step, so the step limit alone is not enough. */
        const val BROWSING_ACTION_LIMIT = 120
        const val PAGE_SCROLL_LIMIT = 5
        private const val COLLECTION_START_ACTIONS = 3
        private const val UNCHANGED_SCROLL_LIMIT = 2
        private const val NO_NOTES_LIMIT = 16
        private const val NOTE_REMINDER_AT = 12
        private const val LINKS = "phone_open_url"
        private const val REPEAT_VISIT_LIMIT = 3
        private const val DELIVERY_STEPS = 6
        private const val DELIVERY_ACTION_LIMIT = 8
        private const val MEDIA_STEPS = 12
        private const val MEDIA_ACTION_LIMIT = 12
        private val WHITESPACE = Regex("""\s+""")
        private val APP_OPENS = setOf("phone_open", "app_shortcut_open")
        private val PAGE_NAVIGATION = APP_OPENS + setOf("phone_open_url", "phone_tap", "phone_tap_xy", "phone_gesture")
        private val BROWSING = PAGE_NAVIGATION + setOf("phone_scroll", "phone_type")
        private val OUTBOUND = setOf("workspace_export_public", "phone_share_file")
        private val MEDIA_MILESTONES = setOf("workspace_export_media", "phone_wait_for", "media_latest_output")
        private val SAVES = setOf("workspace_append", "workspace_write")
        private val RUN_BLOCKS = setOf("COLLECTION_WRAP_UP_RESERVED", "COLLECTION_BROWSING_ACTION_LIMIT")
        private val APP_BLOCKS = setOf("COLLECTION_APP_ACTION_LIMIT", "COLLECTION_PAGE_VISIT_LIMIT")
        private val PAGE_BLOCKS = setOf("COLLECTION_REPEATED_PAGE", "COLLECTION_SCROLL_STALLED", "COLLECTION_PAGE_SCROLL_LIMIT")
    }
}
