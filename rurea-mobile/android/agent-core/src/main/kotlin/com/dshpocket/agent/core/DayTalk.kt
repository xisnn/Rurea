package com.dshpocket.agent.core

/**
 * The one sentence with which a companion speaks up about days to come. The card below it has every date and every amount, so the
 * sentence has none: a wrong number would be worse than no sentence. If it says anything it cannot know, a plain one takes its place.
 */
object DayTalk {
    fun instructions(name: String, persona: String, language: String): String =
        "你是$name，用户的伙伴。下面这些日子快到了，你主动跟用户提一句。用${language}，用你平时说话的口气。\n" +
            "只写一句话，或者两句很短的话，总共不超过 40 个字。只输出这句话。\n" +
            "日期、天数、金额都在卡片上，你一个数字都不要写，也不要写「明天」「下周」这类词。\n" +
            "扣款的，提一句不想留的现在取消还来得及；生日和纪念日，可以让他先想想怎么过；别的事，轻轻提醒一声。\n" +
            "这些是用户自己的日子，没写是和谁一起的，你就不知道，别说成「我们的」。\n" +
            "你只能提醒，不能替用户付款、取消、预订，也不要说已经做了什么。不催，不说教。" + persona

    fun brief(due: List<DayPlan.Due>, today: java.time.LocalDate): String = due.joinToString("\n") { (day, on) ->
        "- ${day.name}：" + when (day.kind) { DayKind.PAY -> "要扣款或付款"; DayKind.PARTY -> "要庆祝的日子"; DayKind.PLAN -> "要做的事" } + if (on == today) "，就是今天" else "，快到了"
    }

    private operator fun DayPlan.Due.component1() = day
    private operator fun DayPlan.Due.component2() = on

    private val figure = Regex("\\d|[一二两兩三四五六七八九十][天日号號周週月元块塊年点點]|[二两兩三四五六七八九十][个個笔筆件]")
    private val when_ = Regex("明天|后天|後天|昨天|前天|下周|下週|这周|這週|本周|下个月|下月|tomorrow|yesterday|next (?:week|month)|明日|あさって|来週|来月", RegexOption.IGNORE_CASE)
    private val now = Regex("今天|今日|today|就是现在", RegexOption.IGNORE_CASE)
    private val claim = Regex("(?:已经|已經|刚刚|剛剛|都|我)(?:替你|帮你|幫你|给你|給你)?(?:付|取消|续|續|订|訂|买|買|预约|預約|安排|准备|準備|处理|處理)[了好完过過]|(?:I(?:'ve| have)|already) (?:paid|cancel|book|order|renew|prepar)", RegexOption.IGNORE_CASE)

    /** The user's day, not the companion's. A model once said “今天是我们认识纪念日”. */
    private val ours = Regex("(?:我们|我們|咱们|咱們|咱俩|我俩|私たち)[^，。！？,.!?]{0,4}(?:认识|認識|相识|在一起|结婚|結婚|领证|恋爱|纪念|紀念|記念|周年|生日|誕生日)|\\bour (?:\\w+ ){0,2}(?:anniversary|birthday|wedding)", RegexOption.IGNORE_CASE)

    /** The sentence if nothing in it can be wrong, else null. */
    fun checked(text: String, due: List<DayPlan.Due>, today: java.time.LocalDate): String? {
        val line = text.trim().trim('"', '“', '”', '「', '」').lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.joinToString(" ")
        return line.takeIf {
            it.length in 2..MAX && !figure.containsMatchIn(it) && !when_.containsMatchIn(it) && !claim.containsMatchIn(it) && !ours.containsMatchIn(it) &&
                (!now.containsMatchIn(it) || due.any { one -> one.on == today })
        }
    }

    /** Said when there is no model, or none that can be trusted with this. In Chinese; the app translates it. */
    fun plain(due: List<DayPlan.Due>, today: java.time.LocalDate): String {
        val kind = due.map { it.day.kind }.distinct().singleOrNull()
        val now = due.all { it.on == today }
        return when {
            kind == DayKind.PAY -> if (now) "今天有要扣款的，看一眼还留不留。" else "有要扣款的日子快到了，不想留的现在取消还来得及。"
            kind == DayKind.PARTY -> if (now) "就是今天，别忘了。" else "有个重要的日子快到了，可以先想想怎么过。"
            now -> "今天有件事，别忘了。"
            else -> "有几个日子快到了，先给你看一眼。"
        }
    }

    private const val MAX = 90
}
