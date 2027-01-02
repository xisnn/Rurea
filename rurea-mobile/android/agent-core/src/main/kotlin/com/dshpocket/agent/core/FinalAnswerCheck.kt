package com.dshpocket.agent.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

/**
 * "It is done" is only the model's word. Actions of the running task that never came back with a success receipt are
 * kept here: the last answer is sent back once with the list, and if it still does not mention them the app adds a
 * line of its own. The same goes for an answer that says "they do not have it" after a look at part of a list, or "I did
 * not open it" after the app saw it being opened, or "tap the card below" when no card was made. Whether a price or a name in the answer is right is not checked.
 */
class FinalAnswerCheck(
    private val sends: UncertainSends? = null,
    /** False where an answer is spoken while it arrives: asking again would say it twice. */
    private val askAgain: Boolean = true,
    /** The user's own words, without the memory and date the app adds: "save" in a memory is not a request. */
    request: String = "",
    private val trail: BrowsingTrail? = null,
    /** The names on cards of earlier answers that still wait for a tap. Null where days cannot be kept at all. */
    private val cardsWait: (() -> List<String>)? = null,
    /** Words the line for an answer that still says more than was seen, or less than was done. */
    private val claimNote: (Claim) -> String = { "" },
    /**
     * Words the line for the user. True: the action went out and may have worked. False: it did not succeed.
     * An empty list: nothing was done at all, although the answer says so.
     */
    private val note: (List<String>, Boolean) -> String,
) {
    enum class Claim { ABSENT, NOT_OPENED, NOT_IN_CART, NOT_ORDERED, NO_CARD }
    private enum class State { REFUSED, FAILED, MAY_HAVE_WORKED, TO_ASK }

    private val open = linkedMapOf<String, State>()
    /** Mini apps that were saved although their check still finds errors. */
    private val brokenApps = mutableSetOf<String>()
    private var asked = false
    private var askedToAct = false
    private var acted = false
    /** A screen, a page or search results were read: always a part, and it is not known how much is missing. */
    private var looked = false
    /** What was not read to its end since it last changed: tabs of Rurea's own browser, and always a phone or a search. */
    private val readInPart = mutableSetOf<String>()
    /** A call without a tab means the one used last. */
    private var lastTab = ""
    private var claimsAsked = false
    private val aboutEarlier = ASKS_ABOUT_EARLIER.containsMatchIn(request)
    /** “帮我记着” with a day in it. Without a day it is a note for the memory, which needs no tool. */
    private val wantsDay = cardsWait != null && !aboutEarlier && KEEP.containsMatchIn(request) && DayWords.names(request)
    private val wantsAction = wantsDay || asksForAction(request)
    private var cardMade = false
    /** A mini app may have cards and buttons of its own. */
    private var miniApp = false

    fun record(call: ToolCall, risk: ToolRisk, result: ToolResult) {
        acted = true
        if (result.status == ToolStatus.OK) noteLook(call, result)
        if (call.name == RememberDayTool.NAME && result.status == ToolStatus.OK && result.content.startsWith("NOT_")) cardMade = true
        if (call.name.startsWith("miniapp")) miniApp = true
        val app = call.arguments["miniappId"] as? String
        if (app != null && result.status == ToolStatus.OK) {
            val problems = MiniAppCheck.unsolved(call.name, result.content)
            if (!problems.isNullOrEmpty()) brokenApps += app else if (problems != null || call.name == "miniapp_delete") brokenApps -= app
        }
        if (risk == ToolRisk.READ || call.name in WITHOUT_LASTING_EFFECT || result.content in NOT_AN_ATTEMPT) return
        // A later success of the same kind counts as the retry: retries often use another element or file name.
        open.keys.removeAll { it == call.name || it in TOUCH && call.name in TOUCH }
        if (result.status == ToolStatus.OK) return
        open[call.name] = when {
            UncertainSends.mayHaveWorked(result.status, result.content) -> State.MAY_HAVE_WORKED
            result.status == ToolStatus.DENIED -> State.REFUSED
            result.content == HalfSaid.REFUSED -> State.TO_ASK
            else -> State.FAILED
        }
    }

    private fun noteLook(call: ToolCall, result: ToolResult) {
        if (call.name in LOOKS) looked = true
        if (!call.name.startsWith("browser_")) {
            if (call.name in LOOKS) readInPart += call.name
            return
        }
        if (call.name == "browser_list_tabs" || call.name == "browser_close_tab") return
        val answer = runCatching { Json.parseToJsonElement(result.content).jsonObject }.getOrNull()
        fun word(name: String) = (answer?.get(name) as? JsonPrimitive)?.contentOrNull
        val tab = (call.arguments["tabId"] as? String ?: word("tabId"))?.let { "tab $it" } ?: lastTab
        lastTab = tab
        // A scroll says so too when nothing has come since the page was read.
        if (call.name in setOf("browser_read_page", "browser_scroll") && word("whole") == "true") readInPart -= tab else readInPart += tab
    }

    /** What the model has to look at again before its answer is taken. Asked at most once for each reason. */
    fun notice(answer: String): String? {
        settle(answer)
        // Judged by the receipts and not by the wording: the model also said "I can do it if you like" or "I have no browser
        // tools in this turn" while the tools were there. Asking once costs one short call when the reply was right after all.
        if (askAgain && !askedToAct && !acted && wantsAction) {
            askedToAct = true
            return "[Harness Notice: No tool was called for this request, so nothing was opened, pressed, typed or sent. Your reply was " +
                "not shown to the user. They already asked for this, so do not offer it and do not ask whether to start: call the first tool now " +
                "instead of writing text. The tools in your list work in this turn, and use_pack opens the others. Results of earlier messages " +
                "do not count. Send your reply again unchanged only if the request needs no tool, if you must refuse it, or if you cannot start " +
                "without an answer from the user. If they ask about something done earlier, answer that and do not do it again.]"
        }
        val unclear = open.values.any { it != State.REFUSED } || sends?.any() == true || brokenApps.isNotEmpty()
        if (!askAgain) return null
        if (asked || !unclear && (open.isEmpty() || admits(answer))) return claimsNotice(answer)
        asked = true
        // Words on a button come from the page or the app, so they stay out of a message the model is told to follow.
        val failed = titles { it != State.MAY_HAVE_WORKED }
        val unsure = (titles { it == State.MAY_HAVE_WORKED } + listOfNotNull("a button press".takeIf { sends?.any() == true })).distinct()
        return "[Harness Notice: " +
            (if (failed.isEmpty()) "" else "No success receipt for: ${failed.joinToString()}. ") +
            (if (brokenApps.isEmpty()) "" else "The mini app is saved, but the check after its last change still found errors in it: fix them now, or tell the user plainly what does not work. ") +
            (if (unsure.isEmpty()) "" else "Carried out without a visible result, so it may have worked: ${unsure.joinToString()}. Do not say that it did not happen. ") +
            "Look at the current state if you still can, but do not press a send button again. Then answer the user and say plainly " +
            "what did not happen or is not certain. $UNSEEN If your answer already says so, send it again unchanged.]"
    }

    private fun claims(answer: String, last: Boolean): List<Claim> = listOfNotNull(
        Claim.ABSENT.takeIf { looked && AnswerClaims.saysAbsent(answer, wholePage = readInPart.isEmpty()) },
        Claim.NOT_OPENED.takeIf { !trail?.openings.isNullOrEmpty() && AnswerClaims.deniesOpening(answer) && !AnswerClaims.tellsOfOpening(answer) },
        Claim.NOT_IN_CART.takeIf { hides(answer, BrowsingTrail.Button.CART) },
        Claim.NOT_ORDERED.takeIf { hides(answer, BrowsingTrail.Button.ORDER) },
        Claim.NO_CARD.takeIf { inventsCard(answer, last) },
    )

    /**
     * Seen on a phone: after three answers with "the card is below", the fourth said so too, but no tool had run and there was no card.
     * With cards still waiting from before, an answer about them is right; then it is only asked once and never marked. An answer that
     * names one of them is not even asked about, unless the user wants another day kept: asked all the same, a model made a card nobody wanted.
     */
    private fun inventsCard(answer: String, last: Boolean): Boolean {
        val waiting = (cardsWait ?: return false)()
        if (cardMade || miniApp) return false
        val button = CARD_BUTTON.containsMatchIn(answer) && (wantsDay || CARD.containsMatchIn(answer)) || wantsDay && !acted && KEPT.containsMatchIn(answer)
        if (last) return button && waiting.isEmpty()
        val meant = aboutEarlier && waiting.isNotEmpty() || !wantsDay && waiting.any { it in answer }
        return (button || !acted && CARD_BELOW.containsMatchIn(answer)) && !meant
    }

    private fun hides(answer: String, button: BrowsingTrail.Button) = button in trail?.buttons.orEmpty() && AnswerClaims.denies(answer, button)

    private fun claimsNotice(answer: String): String? {
        if (claimsAsked) return null
        val found = claims(answer, last = false)
        if (found.isEmpty()) return null
        claimsAsked = true
        val down = trail?.screensDown ?: 0
        return "[Harness Notice: Your answer does not match what this run did. " + found.joinToString("") {
            when (it) {
                Claim.ABSENT -> "It says that something is not there, but only a part was seen" +
                    (if (down > 0) ": the start of a list and $down more screens on the phone in all" else "") +
                    ". Not seen is not the same as not there. Look further if that is quick, or say what you did not see, where you looked and how far. " +
                    "If the page itself says that there is none, say that the page says so. "
                Claim.NOT_OPENED -> "It says that nothing was opened, but these taps opened another page: " +
                    "${trail?.openings.orEmpty().takeLast(MAX_OPENINGS).joinToString()}. Say what you opened, also if you left it again. "
                Claim.NOT_IN_CART -> "It says that nothing was put into the cart, but an add-to-cart button was pressed. Tell the user, and look at the cart if you can. "
                Claim.NOT_ORDERED -> "It says that nothing was ordered, but an order button was pressed. Tell the user, and do not press it again. "
                Claim.NO_CARD -> "It points to a card, but no card was made in this turn. Cards of earlier answers do not count. To keep, change or remove a day " +
                    "call ${RememberDayTool.NAME} now, once for each day, and answer after that. If no card is needed, leave the card out. "
            }
        } + "Correct only this and write the whole answer again. $UNSEEN If your answer is right as it is, send it again unchanged.]"
    }

    /** Nothing was to be saved before the user is asked, so asking is all there is to do. “Noted” would still be wrong. */
    private fun settle(answer: String) {
        if (QUESTION.containsMatchIn(answer) && !KEPT.containsMatchIn(answer)) open.values.removeAll { it == State.TO_ASK }
    }

    fun close(reply: String): String {
        val answer = if (lastTab.isEmpty()) reply else withoutFlags(reply)
        settle(answer)
        if (invented(answer)) return answer.trimEnd() + "\n\n" + note(emptyList(), false)
        val failed = titles { it != State.MAY_HAVE_WORKED }
        val pressed = sends?.labels().orEmpty().map { it.take(MAX_LABEL) }
        val unsure = pressed + titles { it == State.MAY_HAVE_WORKED }.filterNot { pressed.isNotEmpty() && it in PRESS_TITLES }
        val lines = listOfNotNull(
            note(failed, false).takeIf { failed.isNotEmpty() && !admits(answer) },
            note(unsure, true).takeIf { unsure.isNotEmpty() && !UNSURE.containsMatchIn(plain(answer)) },
        ) + claims(answer, last = true).map(claimNote).filter(String::isNotBlank)
        return if (lines.isEmpty()) answer else answer.trimEnd() + "\n\n" + lines.joinToString("\n")
    }

    /** Seen on a phone: asked to open a page and press a button, the model retold the last attempt and did nothing. */
    private fun invented(answer: String): Boolean =
        !acted && wantsAction && CLAIMS_ACTION.containsMatchIn(plain(answer))

    private fun titles(of: (State) -> Boolean): List<String> = open.filterValues(of).keys.map(ToolTitles::of).distinct()

    companion object {
        /** Whether the user's own words ask for something that needs a tool, and not only about earlier work. */
        internal fun asksForAction(request: String): Boolean =
            ASKS_FOR_ACTION.containsMatchIn(request) && !ASKS_ABOUT_EARLIER.containsMatchIn(request)

        private val TOUCH = setOf("phone_tap", "phone_tap_xy", "phone_gesture", "phone_do_steps")
        private val PRESS_TITLES = (TOUCH + "browser_click").map(ToolTitles::of)
        private const val MAX_LABEL = 40
        private const val MAX_OPENINGS = 6
        /** Seen on a phone: "my earlier answer left this out, corrected now", about an answer nobody had seen. */
        private const val UNSEEN = "The user has not seen this answer, so do not mention an earlier answer or a correction."
        private val LOOKS = setOf("phone_screen", "phone_screenshot", "phone_open", "app_shortcut_open", "phone_tap", "phone_tap_xy", "phone_gesture",
            "phone_type", "phone_scroll", "phone_do_steps", "phone_describe", "do_each", "browser_open", "browser_read_page", "browser_click", "browser_scroll",
            "web_search", "web_fetch", "assistant_search")
        private val WITHOUT_LASTING_EFFECT = setOf("phone_open", "app_shortcut_open", "phone_scroll", "phone_key", "phone_wait_for",
            "browser_open", "browser_scroll", "browser_close_tab", "use_pack", "drop_pack", "app_playbook_save")
        private val NOT_AN_ATTEMPT = setOf("skipped_for_new_message", "CANCELLED", "RUREA_PAUSED")
        private val ADMISSION = Regex(
            "没有?(?:能|办法|成功|完成|发|点|提交|保存|付|执行|收到|看到|确认)|未(?:能|完成|成功|发|提交|付|确认|保存)|不确定|失败|无法|被(?:拦|拒)|拒绝|" +
                "(?:需要|请|由)你|(?i:\\b(?:couldn't|could not|can't|cannot|didn't|did not|wasn't|was not|unable|failed|refused|declined|blocked|unconfirmed|" +
                "not (?:sent|done|completed|confirmed|saved|certain|sure))\\b)|できませ|できなか|失敗|未完了|確認でき|していません",
        )

        /** Only what needs a tool. "I changed the wording" can be true without one. */
        private val ASKS_FOR_ACTION = Regex(
            "打开|点击|点开|点一下|发送|发给|发到|提交|填写|填到|填进|输入|搜索|搜一下|查一下|下载|上传|删除|保存|播放|闹钟|提醒我|截图|截屏|安装|转发|关掉|关闭|" +
                "(?i:\\b(?:open|click|tap|press|type|send|submit|fill|search|download|upload|delete|save|play|install|screenshot|alarm|remind me|turn (?:on|off))\\b)|開いて|クリック|タップ|押して|送って|送信|入力|検索|保存|削除",
        )

        /** "Did you send it?" is answered from the conversation. Pushing for an action there could send it twice. */
        private val ASKS_ABOUT_EARLIER = Regex("了吗|了没|了么|过吗|过没|有没有|(?i:\\b(?:did|have|has|was|were) (?:you|it|that|the)\\b)|ましたか")
        private val CLAIMS_ACTION = Regex(
            "已经?(?:帮你|为你|给你)?(?:打开|点击|点开|发送|发出|提交|填写|填入|输入|搜索|下载|上传|删除|保存)|" +
                "(?:打开|点击|点开|发送|提交|填写|输入|搜索|下载|上传|删除|保存|点|按|发|填|搜|删|存)(?:好|完|过|成功|出去)?了|" +
                "(?i:\\bI(?:'ve| have)?(?: just| already| also| then)? (?:opened|clicked|tapped|pressed|typed|sent|submitted|filled|searched|" +
                "downloaded|uploaded|deleted|saved)\\b)|(?i:\\b(?:re-?ran|ran (?:it|them|the tools?))\\b)|" +
                "(?im:^[\\s>*_\\d.)-]*(?:opened|clicked|tapped|pressed|typed|sent|submitted|filled|searched|downloaded|uploaded|deleted|saved)\\b)|(?:開き|クリックし|タップし|押し|送り|送信し|入力し|検索し|保存し|削除し)ました",
        )

        private val KEEP = Regex("(?:帮|幫|给|給|替)我(?:也|都|再)?(?:记|記)|(?:记|記)(?:着|著|一下|下来|下來|得提醒)|提醒我|(?i:\\b(?:remember|remind|note|keep track)\\b)|覚えて|リマインド|記録して")
        private val KEPT = Regex("(?:记|記)(?:下|住|好|上)(?:来|來)?了|(?i:\\b(?:noted|saved it|kept it)\\b|\\bI(?:'ve| have)? (?:noted|saved|kept|added)\\b)|記録しました|覚えました")
        private val QUESTION = Regex("[?？]")
        private val CARD = Regex("卡片|(?i:\\bcards?\\b)|カード")
        /** The buttons on the card of a day, in the three languages of the app. */
        private val CARD_BUTTON = Regex("[「『“\"'\\[【]\\s*(?:记下|删掉|記録する)\\s*[」』”\"'\\]】]|(?:点|按)[^。！？\\n]{0,12}(?:记下|删掉)|(?i:\\b(?:tap|press)\\b[^.!?\\n]{0,16}[“\"']?Save\\b[^.!?\\n]{0,24}\\bcard\\b)")
        private val CARD_BELOW = Regex("(?:下面|下方|底下)[^。！？\\n]{0,8}卡片|卡片[^。！？\\n]{0,8}(?:下面|下方|底下)|(?i:\\bcards? below\\b|\\bbelow\\b[^.!?\\n]{0,16}\\bcard\\b)|下の?カード|カード[^。\\n]{0,8}下")

        /** "It did not go through" is as much a guess as "it is done" when nobody saw the result. */
        private val UNSURE = Regex(
            "不确定|不清楚|说不准|未确认|可能(?:已经|已)|(?:无法|不能|没法)确(?:认|定)|没有?(?:看到|收到)(?:结果|反应|变化|回应)|" +
                "(?i:\\b(?:may|might)(?: already)? have\\b|\\b(?:unconfirmed|uncertain|unclear|not (?:certain|sure|confirmed))\\b|" +
                "\\b(?:can't|cannot|couldn't|could not) (?:tell|confirm|verify|be sure)\\b)|かもしれ|確認でき|不明",
        )

        private const val FLAG = "[`\"']*(?<![A-Za-z])(?:whole|atEnd|newText|nextPart|screensBelow|controlsLeft|textCut|unread|folded)[`\"']*\\s*[:：=]\\s*[`\"']*(?:true|false|\\d+(?:\\.\\d+)?)(?![A-Za-z0-9])[`\"']*"
        private val FLAGS = Regex("[ \\t]*[（(]\\s*$FLAG(?:\\s*(?:[,，、;；]|和|且|and )*\\s*$FLAG)*\\s*[)）]")
        private val CODE = Regex("(?s)(```.*?(?:```|$))")

        /** Seen on a phone: "the page was read to its end (`whole: true`, `atEnd: true`)". Says nothing to the user. Code stays as it is. */
        internal fun withoutFlags(answer: String): String {
            if (!FLAGS.containsMatchIn(answer)) return answer
            var from = 0
            return buildString {
                for (code in CODE.findAll(answer)) {
                    append(FLAGS.replace(answer.substring(from, code.range.first), "")).append(code.value)
                    from = code.range.last + 1
                }
                append(FLAGS.replace(answer.substring(from), ""))
            }
        }

        private fun admits(answer: String): Boolean = ADMISSION.containsMatchIn(plain(answer))
        private fun plain(answer: String): String = answer.replace('’', '\'')
    }
}
