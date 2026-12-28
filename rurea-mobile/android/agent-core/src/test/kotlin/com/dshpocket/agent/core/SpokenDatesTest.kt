package com.dshpocket.agent.core

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class SpokenDatesTest {
    /** A Monday. The next days belong to another month and another year. */
    private val monday = LocalDate.of(2026, 12, 28)

    private fun day(text: String, on: LocalDate = monday) = SpokenDates.find(text, on).joinToString(" | ") { found ->
        found.points.joinToString(if (found.span) ".." else "/")
    }

    @Test fun wordsOfTheWeekAreCountedFromMonday() {
        for ((words, expected) in listOf(
            "下周六去大阪看展" to "2027-01-09",
            "这周六去大阪看展" to "2027-01-02", "本周日休息" to "2027-01-03", "这个星期天休息" to "2027-01-03",
            "下个礼拜一交作业" to "2027-01-04", "下下周三答辩" to "2027-01-13", "上周五交了论文" to "2026-12-25", "上上周五" to "2026-12-18",
            "下周出结果" to "2027-01-04..2027-01-10", "这周末去爬山" to "2027-01-02..2027-01-03",
            "下周三天气怎么样" to "2027-01-06", "下周三天津见" to "2027-01-06", "下周一起飞" to "2027-01-04",
            "下下周五回学校开组会" to "2027-01-15", "这周日回老家" to "2027-01-03", "周五回来" to "2027-01-01/2026-12-25",
            "下周一起去吃饭" to "2027-01-04..2027-01-10", "下周三次组会" to "2027-01-04..2027-01-10", "下周三天都有课" to "2027-01-04..2027-01-10",
            // Without “this” or “next”, either side can be meant.
            "周六去看展" to "2027-01-02/2026-12-26", "星期一开会" to "2026-12-28/2026-12-21",
            "每周六跑步" to "", "周一到周五上课" to "", "一周三次" to "",
            "来週の土曜日に行く" to "2027-01-09", "再来週の月曜" to "2027-01-11", "毎週土曜日" to "",
            "this Saturday" to "2027-01-02", "next Saturday" to "2027-01-02/2027-01-09", "last week" to "2026-12-21..2026-12-27",
            "on Sundays I rest" to "",
        )) assertEquals(words, expected, day(words))
        assertEquals("the week ends on Sunday", "2027-01-09", day("下周六", LocalDate.of(2027, 1, 3)))
        assertEquals("2027-01-16", day("下周六", LocalDate.of(2027, 1, 4)))
    }

    @Test fun daysMonthsAndYearsAreCountedFromTheDayOfTheMessage() {
        for ((words, expected) in listOf(
            "今天报名，明天体检，后天拿报告" to "2026-12-28 | 2026-12-29 | 2026-12-30",
            "大后天出发" to "2026-12-31", "昨晚没睡" to "2026-12-27", "大前天" to "2026-12-25", "前天" to "2026-12-26",
            "明后天都行" to "2026-12-29/2026-12-30", "明早八点" to "2026-12-29", "明後日" to "2026-12-30",
            "三天后出发" to "2026-12-31", "10天以后" to "2027-01-07", "两周后" to "2027-01-11", "二十一天后" to "2027-01-18", "5天前" to "2026-12-23",
            "下个月去东京" to "2027-01", "下下个月3号" to "2027-02-03", "下月五号" to "2027-01-05", "两个月后" to "2027-02",
            "明年毕业" to "2027", "明年三月答辩" to "2027-03", "去年12月30日" to "2025-12-30", "三年前" to "2023",
            "in 3 days" to "2026-12-31", "2 days ago" to "2026-12-26", "the day after tomorrow" to "2026-12-30", "Tomorrow at 9" to "2026-12-29",
            "后天性的" to "", "一年级" to "", "去年级办公室" to "", "过几天再说" to "", "月底交" to "",
        )) assertEquals(words, expected, day(words))
    }

    @Test fun writtenDatesGetTheYearOnlyWhenItIsClear() {
        for ((words, expected) in listOf(
            "1月9号考试" to "2027-01-09", "一月九日" to "2027-01-09", "12月20日体检" to "2026-12-20", "１月９日" to "2027-01-09",
            "6月20号" to "2027-06-20/2026-06-20", "1月答辩" to "2027-01", "2027年1月9日" to "2027-01-09", "2027/1/9" to "2027-01-09",
            "2027-03" to "2027-03", "2028年" to "2028", "Jan 9" to "2027-01-09", "9th of January 2028" to "2028-01-09",
            "元旦去大阪" to "2027-01-01", "圣诞节" to "2026-12-25",
            "9号考试" to "2027-01-09/2026-12-09", "坐10号线" to "", "住3号楼" to "",
            "1月32日" to "", "2026-02-30" to "", "价格 1999.99" to "", "13800138000" to "", "R27.9" to "",
        )) assertEquals(words, expected, day(words))
    }

    @Test fun holidaysOfTheChineseCalendarFallOnAnotherDayEachYear() {
        for ((words, expected) in listOf(
            "春节想回老家" to "2027-02-06", "除夕夜一起吃饭" to "2027-02-05", "大年三十" to "2027-02-05", "元宵节" to "2027-02-20",
            "端午节放假" to "2027-06-09/2026-06-19", "七夕" to "2027-08-08/2026-08-19", "中秋" to "2027-09-15/2026-09-25", "重阳节" to "2027-10-08/2026-10-18",
            "明年春节" to "2027-02-06", "明年的中秋节" to "2027-09-15", "2028年春节" to "2028-01-26", "去年中秋" to "2025-10-06", "明年国庆" to "2027-10-01",
            // In December, 今年 can be the year of the calendar or the winter that has begun, and 除夕 can belong to either year.
            "今年春节" to "2027-02-06/2026-02-17", "今年中秋" to "2026-09-25", "明年除夕" to "2028-01-25/2027-02-05",
            "大年初三回娘家" to "2027-02-08", "正月十五" to "2027-02-20", "正月初五一起去" to "2027-02-10", "正月初三天津见" to "2027-02-08", "腊月二十三" to "2027-01-30", "腊月廿三" to "2027-01-30",
            "农历八月十五" to "2027-09-15/2026-09-25", "农历8月15日" to "2027-09-15/2026-09-25", "农历2027年八月十五" to "2027-09-15", "七月初七" to "2027-08-08/2026-08-19",
            "正月十五一起看灯" to "2027-02-20",
            "八月十五号开学" to "2027-08-15/2026-08-15", "1月20号" to "2027-01-20", "五一去玩" to "2027-05-01/2026-05-01",
            "反正月初一定要交" to "", "七月初一定要交" to "", "9月初三天都有课" to "2027-09/2026-09", "正月三场雪" to "", "农历二月三十" to "2027-04-06/2024-04-08", "吃元宵" to "", "三十岁生日" to "",
            "明年三十岁" to "2027", "闰六月初三" to "",
        )) assertEquals(words, expected, day(words))
        assertEquals("still to come in the same year", "2027-02-05", day("今年除夕", LocalDate.of(2027, 1, 10)))
        assertEquals("2027-02-06", day("今年春节", LocalDate.of(2027, 1, 10)))
        assertEquals("2027-02-06（春节）回老家", SpokenDates.dated("春节回老家", monday))
        assertEquals("下个月 = 2027-01; 春节 = 2027-02-06", SpokenDates.explain("下个月要交论文初稿，春节想回老家看看", monday))
        for ((words, expected) in listOf("春节想回老家" to "", "明年春节" to "2061", "2060年中秋" to "2060", "农历8月15日" to "", "国庆" to "2061-10-01/2060-10-01"))
            assertEquals("beyond the known years: $words", expected, day(words, LocalDate.of(2060, 12, 28)))
    }

    /** The days of 春节 from the Hong Kong Observatory. In 2027 the calendar of Android is a day late. */
    @Test fun lunarYearsBeginOnTheOfficialDay() {
        val official = ("01-25 02-12 02-01 01-22 02-10 01-29 02-17 02-06 01-26 02-13 02-03 01-23 02-11 01-31 02-19 02-08 01-28 02-15 02-04 01-24 02-12 02-01 01-22 02-10 01-30 02-17 02-06 01-26 02-14 02-02 01-23").split(" ")
        for ((i, day) in official.withIndex()) {
            val year = 2020 + i
            assertEquals("$year-$day", LunarCalendar.dayOf(year, 1, 1).toString())
            val last = LunarCalendar.dayOf(year, 12, 30) ?: LunarCalendar.dayOf(year, 12, 29)!!
            // In 2033 the leap month comes after the eleventh, so it lies within the year as well.
            if (year < 2050) assertEquals("no day is left out at the end of $year", LunarCalendar.dayOf(year + 1, 1, 1), last.plusDays(1))
        }
        for ((date, lunar) in listOf("2025-10-06" to Triple(2025, 8, 15), "2028-10-03" to Triple(2028, 8, 15), "2033-09-08" to Triple(2033, 8, 15), "2034-02-18" to Triple(2033, 12, 30)))
            assertEquals("after a leap month too", date, LunarCalendar.dayOf(lunar.first, lunar.second, lunar.third).toString())
        for ((month, day) in listOf(0 to 1, 13 to 1, 1 to 0, 1 to 31)) assertNull(LunarCalendar.dayOf(2027, month, day))
        assertNull(LunarCalendar.dayOf(2019, 1, 1))
        assertNull(LunarCalendar.dayOf(2051, 1, 1))
    }

    @Test fun aNoteKeepsItsMeaningWhenTimeGoesOn() {
        for ((note, expected) in listOf(
            "下周六去大阪看展" to "2027-01-09（下周六）去大阪看展",
            "明天报名，下周交论文" to "2026-12-29（明天）报名，2027-01-04 至 2027-01-10（下周）交论文",
            "明年毕业，下个月答辩" to "2027年（明年）毕业，2027-01（下个月）答辩",
            "tomorrow: dentist" to "2026-12-29 (tomorrow): dentist",
            "2027-01-09（下周六）去大阪看展" to "2027-01-09（下周六）去大阪看展",
            "下周六去看展，下周六之前买票" to "2027-01-09（下周六）去看展，下周六之前买票",
            "周六去看展" to "周六去看展", "每周六跑步" to "每周六跑步", "1月9号考试" to "1月9号考试", "喜欢绿茶" to "喜欢绿茶",
        )) assertEquals(expected, SpokenDates.dated(note, monday))
        assertEquals("2027-10-01（国庆节）去大阪", SpokenDates.dated("国庆节去大阪", LocalDate.of(2027, 9, 20)))
    }

    @Test fun theModelIsToldWhichDayIsMeant() {
        assertEquals("下周六 = 2027-01-09; 周日 = 2027-01-03 or 2026-12-27; 下个月 = 2027-01; 这周 = 2026-12-28 to 2027-01-03",
            SpokenDates.explain("下周六去看展，周日休息，下个月考试，这周很忙，2027年1月9日", monday))
        assertNull(SpokenDates.explain("我喜欢绿茶，2027年1月9日去大阪", monday))
    }

    /** What the chat model gets with each message. The clock is the one the app writes, see localTimeLabel. */
    @Test fun aChatMessageCarriesTheDaysItMeans() {
        val clock = "2026-12-28 (Mon) 19:31 +09:00 [Asia/Tokyo]"
        fun days(text: String) = ModelUserText.dayNote(text, clock).substringAfter("Monday: ", "").substringBefore(". Use these")
        assertEquals("下周六 = 2027-01-09 (Sat)", days("下周六想去大阪看展，帮我看看有什么"))
        assertEquals("明天 = 2026-12-29 (Tue); 下周 = 2027-01-04 (Mon) to 2027-01-10 (Sun); 下个月 = 2027-01", days("明天交表，下周答辩，下个月毕业"))
        assertEquals("1月9号 = 2027-01-09 (Sat)", days("1月9号是星期几"))
        assertEquals("2027年1月9日 = 2027-01-09 (Sat)", days("2027年1月9日是星期几？"))
        assertEquals("next Friday = 2027-01-01 (Fri) or 2027-01-08 (Fri)", days("Book it for next Friday"))
        assertTrue("name its date" in ModelUserText.dayNote("周六见", clock))
        assertFalse("name its date" in ModelUserText.dayNote("下周六见", clock))
        // Today's date is with every message already.
        for (text in listOf("今天好累", "帮我写一封信", "今年研二", "2027年的计划", "")) assertEquals(text, "", ModelUserText.dayNote(text, clock))
        assertEquals("", ModelUserText.dayNote("明天见", null))
        assertEquals("", ModelUserText.dayNote("明天见", "?"))
    }

    @Test fun theDaysStayWithTheirMessage() {
        val note = ModelUserText.dayNote("下周六去看展，周六见，下周交论文，10天后出发，1月9号考试", "2026-12-28 (Mon) 19:31")
        assertTrue("a private-looking line would hide the whole message", ChatSearchText.safe("下周六去看展$note\n\nCurrent local time: 2026-12-28 (Mon) 19:31."))
        val sent = ModelUserText.compose("下周六去看展", checkpoint = "\nLocal date: 2026-12-28$note", clockLabel = "2026-12-28 (Mon) 19:31")
        val stored = ModelUserText.compose("下周六去看展", checkpoint = "\nLocal date: 2026-12-28$note")
        assertEquals("the next turn repeats the same bytes", sent, ModelUserText.compose(stored, clockLabel = "2026-12-28 (Mon) 19:31"))
    }

    @Test fun aLongPastedTextIsReadAtBothEnds() {
        val pasted = "昨天的会议记录。" + "讨论了方案。".repeat(20_000)
        val note = ModelUserText.dayNote("明天要交，$pasted 后天之前改完", "2026-12-28 (Mon) 19:31")
        assertTrue(note, "明天 = 2026-12-29" in note && "昨天 = 2026-12-27" in note && "后天 = 2026-12-30" in note)
        assertEquals("left as it is", pasted, SpokenDates.dated(pasted, monday))
        val many = ModelUserText.dayNote((1..60).joinToString("，") { "${it}天后" }, "2026-12-28 (Mon) 19:31")
        assertEquals("a list does not swell without end", 12, many.split("天后 = ").size - 1)
    }
}
