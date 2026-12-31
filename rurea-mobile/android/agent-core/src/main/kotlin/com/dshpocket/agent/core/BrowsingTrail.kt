package com.dshpocket.agent.core

/**
 * What happened on the phone in one run, as the app saw it and not as the model remembers it: how far a list was read,
 * which taps opened another page, and whether a cart or order button was pressed. [FinalAnswerCheck] holds the last
 * answer against it.
 */
class BrowsingTrail {
    /** Buttons people want to hear about, by the words on them. */
    enum class Button(private val label: Regex) {
        CART(Regex("加入购物车|(?<!附)加购|add[ _-]?(?:to[ _-]?)?(?:cart|basket|bag)|カートに(?:入れ|追加)", RegexOption.IGNORE_CASE)),
        ORDER(Regex("提交订单|确认订单|立即(?:购买|下单|抢购)|去结算|(?:place|submit|confirm)[ _-]?(?:the[ _-]?|your[ _-]?)?order|buy[ _-]?now|check[ _-]?out|" +
            "注文を確定|今すぐ(?:買|購入)|レジに進む", RegexOption.IGNORE_CASE));

        /** Not a whole product card that happens to mention its cart button. */
        internal fun matches(words: String) = words.length <= MAX_LABEL && label.containsMatchIn(words)
    }

    private val windows = mutableSetOf<Pair<Int, Int>>()
    private val opened = mutableListOf<String>()
    private val pressed = linkedSetOf<Button>()
    private var down = 0
    /** The last tap opened a page. If typing follows, it was only the search box. */
    private var openedLast = false
    /** Pages with a search box in use: a tap there sends the search off or takes a suggestion, and opens no result. */
    private val searching = mutableSetOf<Pair<Int, Int>>()

    /** Screens further down that were really shown. */
    val screensDown: Int @Synchronized get() = down
    /** The taps that opened another page, such as "phone_tap n41". No words from the page. */
    val openings: List<String> @Synchronized get() = opened.toList()
    val buttons: Set<Button> @Synchronized get() = pressed.toSet()

    @Synchronized fun record(call: ToolCall, status: ToolStatus, before: CollectionBudgetGuard.Screen?, after: CollectionBudgetGuard.Screen?) {
        val from = window(before)
        val to = window(after)
        from?.let(windows::add)
        // A window that was there before is a way back, not a new page.
        val isNew = to != null && windows.add(to) && from != null && before?.packageName == after?.packageName
        if (status != ToolStatus.OK) return
        when (call.name) {
            "phone_scroll" -> if (call.arguments["direction"] == "down" && after?.fingerprint != null && after.fingerprint != before?.fingerprint) {
                down++
                openedLast = false
                from?.let(searching::remove)
            }
            "phone_type" -> {
                if (openedLast) opened.removeAt(opened.lastIndex)
                openedLast = false
                to?.let(searching::add)
            }
            in TAPS -> {
                openedLast = isNew && from !in searching
                if (openedLast) opened += listOfNotNull(call.name, (call.arguments["element"] as? String)?.takeIf(ELEMENT::matches)).joinToString(" ")
                // The results came up on the same page.
                if (!isNew && to == from) from?.let(searching::remove)
            }
            "phone_key", in OPENS -> openedLast = false
        }
    }

    /** [labels]: the words on a control whose tap came back as done. */
    @Synchronized fun pressed(labels: List<String>) {
        pressed += Button.entries.filter { button -> labels.any(button::matches) }
    }

    private fun window(screen: CollectionBudgetGuard.Screen?): Pair<Int, Int>? =
        screen?.windowId?.takeIf { it >= 0 }?.let { screen.displayId to it }

    private companion object {
        const val MAX_LABEL = 60
        val TAPS = setOf("phone_tap", "phone_tap_xy", "phone_gesture")
        val OPENS = setOf("phone_open", "app_shortcut_open", "phone_open_url")
        val ELEMENT = Regex("[a-z]{1,3}\\d{1,5}")
    }
}
