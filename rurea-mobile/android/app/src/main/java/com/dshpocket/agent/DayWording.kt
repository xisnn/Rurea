package com.dshpocket.agent

import com.dshpocket.agent.core.DayMoney
import com.dshpocket.agent.core.DayRepeat
import com.dshpocket.agent.core.KeptDay
import com.dshpocket.agent.core.LunarDay
import com.dshpocket.agent.core.UiText
import java.time.LocalDate
import java.time.format.TextStyle
import java.util.Locale

/** How a day to remember is put into words. Everything here comes from the program, nothing from a model. */
internal object DayWording {
    fun money(money: DayMoney): String = uiText(money.toString())

    /** “1 月 22 日 星期五”, or “Friday, 22 January”. */
    fun date(on: LocalDate): String {
        val locale = Locale(UiText.language)
        val week = on.dayOfWeek.getDisplayName(TextStyle.FULL, locale)
        return if (UiText.language == "en") "$week, ${on.dayOfMonth} ${on.month.getDisplayName(TextStyle.FULL, locale)}" else "${on.monthValue} 月 ${on.dayOfMonth} 日 $week"
    }

    /** “腊月十七”. Who reads another language gets the numbers. */
    fun lunar(day: LunarDay): String = when (UiText.language) { "zh" -> day.toString(); "ja" -> "旧暦 ${day.month} 月 ${day.day} 日"; else -> "lunar ${day.month}/${day.day}" }

    /** “每月 22 号”. */
    fun rhythm(day: KeptDay): String = if (day.repeat == DayRepeat.WEEK) weekly(day.first) else uiText(when (day.repeat) {
        DayRepeat.ONCE -> "只这一次"
        DayRepeat.MONTH -> if (day.dayOfMonth == 31) "每月最后一天" else "每月 ${day.dayOfMonth} 号"
        DayRepeat.YEAR -> day.lunar?.let { "每年${lunar(it)}，按农历算" } ?: "每年 ${day.first.monthValue} 月 ${day.dayOfMonth} 日"
        else -> day.repeat.label
    })

    private fun weekly(on: LocalDate): String = when (UiText.language) {
        "zh" -> "每" + on.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.CHINESE).replace("星期", "周")
        "ja" -> "毎週" + on.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.JAPANESE)
        else -> "Every " + on.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.ENGLISH)
    }

    /** “每周三 19:00”. */
    fun when_(day: KeptDay): String = listOfNotNull(rhythm(day), day.at?.let(KeptDay::clock)).joinToString(" ")

    /** The rhythm, the amount and how many years it is by then. */
    fun about(day: KeptDay, on: LocalDate): String = listOfNotNull(when_(day), day.money?.let(::money), day.years(on)?.let { uiText("第 $it 年") }).joinToString(" · ")

    /** [at]: the time of day when days are told about. */
    fun telling(day: KeptDay, at: Int? = null): String = uiText(at?.let(KeptDay::clock).let { clock -> when {
        day.ahead == 0 -> if (clock == null) "当天说一次" else "当天 $clock 说一次"
        day.onTheDay -> if (clock == null) "提前 ${day.ahead} 天说一次，当天再说一次" else "提前 ${day.ahead} 天和当天，$clock 各说一次"
        else -> if (clock == null) "提前 ${day.ahead} 天，说一次" else "提前 ${day.ahead} 天，$clock 说一次"
    } })

    /** What on the card did not come from the user, or was left open. */
    fun doubts(unheard: Set<String>): String = listOfNotNull(
        listOf("day" to "日期", "time" to "时间", "money" to "金额").filter { it.first in unheard }.map { it.second }.takeIf { it.isNotEmpty() }
            ?.let { uiText((if (it.size > 2) "${it[0]}、${it[1]}和${it[2]}" else it.joinToString("和")) + "不是你原话里的，请对一下") },
        uiText("没说是早上还是晚上，请对一下几点").takeIf { "half" in unheard },
    ).joinToString("\n")
}
