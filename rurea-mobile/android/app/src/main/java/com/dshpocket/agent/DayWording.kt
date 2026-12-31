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
    fun rhythm(day: KeptDay): String = uiText(when (day.repeat) {
        DayRepeat.ONCE -> "只这一次"
        DayRepeat.WEEK -> "每周的这一天"
        DayRepeat.MONTH -> if (day.dayOfMonth == 31) "每月最后一天" else "每月 ${day.dayOfMonth} 号"
        DayRepeat.YEAR -> day.lunar?.let { "每年${lunar(it)}，按农历算" } ?: "每年 ${day.first.monthValue} 月 ${day.dayOfMonth} 日"
        else -> day.repeat.label
    })

    /** The rhythm, the amount and how many years it is by then. */
    fun about(day: KeptDay, on: LocalDate): String = listOfNotNull(rhythm(day), day.money?.let(::money), day.years(on)?.let { uiText("第 $it 年") }).joinToString(" · ")

    fun telling(day: KeptDay): String = uiText(when {
        day.ahead == 0 -> "当天说一次"
        day.onTheDay -> "提前 ${day.ahead} 天说一次，当天再说一次"
        else -> "提前 ${day.ahead} 天，说一次"
    })
}
