package com.dshpocket.agent.core

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class KeptDayTest {
    private val today = LocalDate.of(2027, 1, 19) // a Tuesday
    private fun date(text: String) = LocalDate.parse(text)

    private fun day(name: String, repeat: DayRepeat, first: String, ahead: Int = DayKind.of(name, false).ahead(repeat), onTheDay: Boolean = DayKind.of(name, false).onTheDay,
        dayOfMonth: Int = date(first).dayOfMonth, lunar: LunarDay? = null, money: DayMoney? = null, made: String = "2026-12-01", teller: String = "a", only: Boolean = false) =
        KeptDay(name, name, repeat, date(first), dayOfMonth, lunar, null, money, ahead, onTheDay, teller, only, date(made))

    // When it comes

    @Test fun `a day comes back when it should, also at the end of short months`() {
        val end = day("房租", DayRepeat.MONTH, "2027-01-31")
        assertEquals(listOf("2027-01-31", "2027-02-28", "2027-03-31", "2027-04-30"), end.between(date("2027-01-01"), date("2027-04-30")).map { it.toString() })
        // Kept in February, it is still the 31st in March.
        assertEquals(date("2027-03-31"), day("房租", DayRepeat.MONTH, "2027-02-28", dayOfMonth = 31).next(date("2027-03-01")))
        assertEquals(listOf("2027-02-10", "2027-05-10", "2027-08-10"), day("保险", DayRepeat.QUARTER, "2027-02-10").between(today, date("2027-10-01")).map { it.toString() })
        assertEquals(date("2027-08-20"), day("域名", DayRepeat.HALF, "2027-02-20").next(date("2027-02-21")))
        assertEquals(date("2027-01-22"), day("倒垃圾", DayRepeat.WEEK, "2027-01-01", 0).next(today))
        assertEquals(date("2029-02-28"), day("生日", DayRepeat.YEAR, "2028-02-29").next(date("2028-03-01")))
        assertEquals(date("2032-02-29"), day("生日", DayRepeat.YEAR, "2028-02-29").next(date("2031-03-01")))
        val once = day("猫打疫苗", DayRepeat.ONCE, "2027-01-30")
        assertEquals(date("2027-01-30"), once.next(date("2027-01-30")))
        assertNull(once.next(date("2027-01-31")))
        assertEquals("nothing before the first time", date("2027-06-05"), day("云盘", DayRepeat.MONTH, "2027-06-05").next(today))
    }

    @Test fun `days of the Chinese calendar move every year`() {
        val mother = day("妈妈生日", DayRepeat.YEAR, "2027-01-24", lunar = LunarDay(12, 17))
        assertEquals(listOf("2027-01-24", "2028-01-13", "2029-01-31"), generateSequence(mother.next(today)) { mother.next(it.plusDays(1)) }.take(3).map { it.toString() }.toList())
        assertEquals("腊月十七", mother.lunar.toString())
        assertEquals(listOf("正月初一", "八月十五", "冬月二十", "十月廿三", "二月三十", "五月初十"),
            listOf(LunarDay(1, 1), LunarDay(8, 15), LunarDay(11, 20), LunarDay(10, 23), LunarDay(2, 30), LunarDay(5, 10)).map { it.toString() })
        var on = date("2021-01-01")
        while (on < date("2050-01-01")) { // every day of the table there and back again, leap months aside
            val (month, number) = LunarCalendar.of(on)!!
            val back = listOf(on.year, on.year - 1).mapNotNull { LunarCalendar.dayOf(it, month, number) }
            assertTrue("$on", on in back || number == 30 || back.any { ChronoUnit.DAYS.between(it, on) in 29..30 })
            on = on.plusDays(1)
        }
    }

    @Test fun `a kept day survives being written down`() {
        val whole = KeptDay("x", "写作软件", DayRepeat.MONTH, date("2027-01-31"), 31, null, null, DayMoney(990, DayMoney.Currency.USD), 3, false, "buddy-1", true, today, date("2027-01-31"), null)
        assertEquals(whole, KeptDay.parse(whole.toJson().toString()))
        val mother = day("妈妈生日", DayRepeat.YEAR, "2027-01-24", lunar = LunarDay(12, 17)).copy(since = 1970, toldDay = date("2027-01-24"))
        assertEquals(mother, KeptDay.parse(mother.toJson().toString()))
        assertThrows(IllegalArgumentException::class.java) { day("  ", DayRepeat.YEAR, "2027-01-24") }
        assertThrows(IllegalArgumentException::class.java) { day("x", DayRepeat.WEEK, "2027-01-24", ahead = 7) }
        assertThrows(IllegalArgumentException::class.java) { day("x", DayRepeat.ONCE, "2027-01-24", ahead = 0, onTheDay = false) }
        assertThrows(IllegalArgumentException::class.java) { KeptDay.parse(whole.toJson().toString().replace("990", "0")) }
        val offer = DayOffer(whole, before = whole.copy(money = null), unheard = setOf("day"))
        assertEquals(offer, DayOffer.parse(offer.toJson().toString()))
    }

    @Test fun `kind and drawing come from the name`() {
        fun look(name: String, paid: Boolean = false) = DayKind.of(name, paid).let { it to DayIcon.of(name, it) }
        assertEquals(DayKind.PAY to DayIcon.VIDEO, look("视频会员"))
        assertEquals(DayKind.PAY to DayIcon.HOUSE, look("房租"))
        assertEquals(DayKind.PARTY to DayIcon.CAKE, look("小云生日"))
        assertEquals(DayKind.PARTY to DayIcon.HEART, look("认识纪念日"))
        assertEquals(DayKind.PLAN to DayIcon.PAW, look("猫打疫苗"))
        assertEquals(DayKind.PLAN to DayIcon.PILL, look("打第二针疫苗"))
        assertEquals(DayKind.PAY to DayIcon.COIN, look("ChatGPT", true))
        assertEquals(DayKind.PLAN to DayIcon.STAR, look("见导师"))
        assertEquals(DayKind.PAY to DayIcon.MUSIC, look("Spotify", true))
        assertEquals(DayKind.PAY to DayIcon.COIN, look("谷歌会员"))
    }

    // What the user said

    private fun read(words: String, repeat: DayRepeat) = DayWords.day(words, repeat, today)

    @Test fun `the program works out the date`() {
        assertEquals(DayWords.Spot(date("2027-01-22")), read("每月 22 号", DayRepeat.MONTH))
        assertEquals(DayWords.Spot(date("2027-02-05")), read("每个月五号", DayRepeat.MONTH))
        assertEquals(DayWords.Spot(date("2027-01-31"), 31), read("月底", DayRepeat.MONTH))
        assertEquals(DayWords.Spot(date("2027-01-31"), 31), read("every month on the 31st", DayRepeat.MONTH))
        assertEquals(DayWords.Spot(date("2027-01-25")), read("毎月25日", DayRepeat.MONTH))
        assertEquals(DayWords.Spot(date("2027-01-19")), read("每月19号", DayRepeat.MONTH))
        assertEquals(DayWords.Spot(date("2027-04-10")), read("4月10号", DayRepeat.QUARTER))
        assertEquals(DayWords.Spot(date("2027-01-22")), read("每周五", DayRepeat.WEEK))
        assertEquals(DayWords.Spot(date("2027-01-24")), read("every Sunday", DayRepeat.WEEK))
        assertEquals(DayWords.Spot(date("2027-01-30")), read("1月30号", DayRepeat.ONCE))
        assertEquals(DayWords.Spot(date("2027-01-30")), read("30号", DayRepeat.ONCE))
        assertEquals(DayWords.Spot(date("2027-01-30")), read("下周六", DayRepeat.ONCE))
        assertEquals(DayWords.Spot(date("2027-01-26")), read("7天后", DayRepeat.ONCE))
        assertEquals(DayWords.Spot(date("2027-01-30")), read("1月30号周六", DayRepeat.ONCE))
        assertEquals(DayWords.Spot(date("2027-03-05")), read("3月5号", DayRepeat.YEAR))
        assertEquals("over for this year", DayWords.Spot(date("2028-01-05")), read("1月5号", DayRepeat.YEAR))
        assertEquals(DayWords.Spot(date("2027-01-28"), since = 2024), read("2024年1月28号", DayRepeat.YEAR))
        assertEquals(DayWords.Spot(date("2027-01-28"), since = 2026), read("去年1月28号", DayRepeat.YEAR))
        assertEquals(DayWords.Spot(date("2027-01-24"), lunar = LunarDay(12, 17)), read("腊月十七", DayRepeat.YEAR))
        assertEquals(DayWords.Spot(date("2027-01-24"), lunar = LunarDay(12, 17), since = 1970), read("1970年腊月十七", DayRepeat.YEAR))
        assertEquals(LunarDay(8, 15), read("农历八月十五", DayRepeat.YEAR).lunar)
        assertEquals(DayWords.Spot(date("2027-02-05"), lunar = LunarDay(12, 30)), read("除夕", DayRepeat.YEAR))
        assertEquals(date("2027-07-15"), read("July 15", DayRepeat.YEAR).first)
    }

    @Test fun `what the words leave open is asked for`() {
        fun asks(words: String, repeat: DayRepeat) = assertThrows(words, DayWords.Unclear::class.java) { read(words, repeat) }.message!!
        assertTrue(asks("过几天", DayRepeat.ONCE).startsWith("NO_DAY"))
        assertTrue(asks("下个月", DayRepeat.ONCE).startsWith("NO_DAY"))
        assertTrue(asks("1月9号", DayRepeat.ONCE).startsWith("DAY_OVER"))
        assertTrue(asks("1月30号周五", DayRepeat.ONCE).startsWith("WRONG_WEEKDAY"))
        assertTrue(asks("明后天", DayRepeat.ONCE).startsWith("WHICH_DAY"))
        assertTrue(asks("每周一和周四", DayRepeat.WEEK).startsWith("WHICH_WEEKDAY"))
        assertTrue(asks("每季度15号", DayRepeat.QUARTER).startsWith("WHICH_MONTH"))
        assertTrue(asks("每月5号和20号", DayRepeat.MONTH).startsWith("WHICH_DAY"))
        assertTrue(asks("八月十五", DayRepeat.YEAR).startsWith("NO_DAY")) // of which calendar?
    }

    @Test fun `amounts are read with their currency`() {
        fun money(text: String) = DayWords.money(text).toString()
        assertEquals(listOf("25 元", "25 元", "9.9 元", "1490 日元", "20 美元", "20 美元", "1299 元", "25.5 元", "120 元", "2500 元", "12.5 元", "78 港元", "30 台币", "1200 日元"),
            listOf("25块", "二十五元", "9.9", "1490日元", "\$20", "20刀", "1,299", "25块5", "一百二", "两千五", "¥12.50", "HK\$78", "NT\$30", "1200円").map(::money))
        assertEquals("105 元", money("一百零五"))
        // What the interface shows can be typed in again, in every language.
        for ((shown, currency) in listOf("¥25" to DayMoney.Currency.CNY, "25 元" to DayMoney.Currency.CNY, "25 円" to DayMoney.Currency.JPY, "¥25 (JPY)" to DayMoney.Currency.JPY, "\$25" to DayMoney.Currency.USD, "25 ドル" to DayMoney.Currency.USD,
            "€25" to DayMoney.Currency.EUR, "HK\$25" to DayMoney.Currency.HKD, "25 香港ドル" to DayMoney.Currency.HKD, "£25" to DayMoney.Currency.GBP, "₩25" to DayMoney.Currency.KRW, "NT\$25" to DayMoney.Currency.TWD))
            assertEquals(shown, DayMoney(2500, currency), DayMoney.read(shown, DayMoney.Currency.CNY))
        assertEquals(DayMoney.Currency.JPY, DayMoney.read("¥980", DayMoney.Currency.JPY).currency)
        assertThrows(DayWords.Unclear::class.java) { money("好多钱") }
        assertThrows(DayWords.Unclear::class.java) { money("20到30块") }
        assertEquals("58 元, 1490 日元", DayMoney.total(listOf("15", "25", "1490日元", "18").map { DayWords.money(it) }).joinToString())
    }

    @Test fun `a date the user never wrote is noticed`() {
        fun said(vararg texts: String, on: String = "2027-01-19") = texts.map { DayWords.Said(it, date(on)) }
        val monthly = read("22号", DayRepeat.MONTH)
        assertTrue(DayWords.heard(monthly, DayRepeat.MONTH, said("视频会员每个月二十二号扣25块")))
        assertFalse(DayWords.heard(monthly, DayRepeat.MONTH, said("视频会员每个月扣25块，帮我记着")))
        assertTrue(DayWords.heard(read("1月20号", DayRepeat.ONCE), DayRepeat.ONCE, said("明天带猫打疫苗")))
        // 明天, written yesterday, is today.
        assertFalse(DayWords.heard(read("1月20号", DayRepeat.ONCE), DayRepeat.ONCE, said("明天带猫打疫苗", on = "2027-01-18")))
        assertTrue(DayWords.heard(read("腊月十七", DayRepeat.YEAR), DayRepeat.YEAR, said("我妈生日是腊月十七，别让我忘了！")))
        assertFalse(DayWords.heard(read("腊月十七", DayRepeat.YEAR), DayRepeat.YEAR, said("我妈生日是1月17号")))
        assertTrue(DayWords.heard(read("每周五", DayRepeat.WEEK), DayRepeat.WEEK, said("每周五要倒垃圾")))
        assertTrue(DayWords.heard(DayWords.money("25元"), said("每月 22 号扣 25 块")))
        assertTrue(DayWords.heard(DayWords.money("25.5"), said("扣二十五块五")))
        assertFalse(DayWords.heard(DayWords.money("30元"), said("每月 22 号扣 25 块")))
        assertEquals(1 to null, DayWords.wish("提前一天告诉我"))
        assertEquals(7 to true, DayWords.wish("提前一周提醒我，当天再提醒一次"))
        assertEquals(2 to null, DayWords.wish("tell me 2 days before"))
        assertEquals(null to null, DayWords.wish("帮我记着"))
        fun one(text: String, vararg marks: String) = DayWords.wish(text, marks.toList())
        val two = "还有两件：1月4号去取快递，当天说就行；7号要交稿"
        assertEquals("only what was said about it", null to true, one(two, "1月4号", "取快递"))
        assertEquals(null to null, one(two, "7号", "交稿"))
        assertEquals("words of the model that are not the user's", null to null, one(two, "这个月7号", "交稿"))
        assertEquals("both", 2 to null, one("3号浇花，7号交稿，都提前两天告诉我", "3号", "浇花"))
        assertEquals("said beforehand", 1 to null, one("提前一天提醒我：下面这些。3号浇花；7号交稿", "7号", "交稿"))
        assertEquals("one day in several parts", 7 to true, one("我妈生日是腊月十七，提前一周告诉我，当天也说一声", "腊月十七", "妈妈生日"))
        val seen = "21号体检，当天说就行；还有我妈生日是农历腊月十七，也帮我记着"
        assertEquals(null to true, one(seen, "21号", "体检"))
        assertEquals("a lunar day is a day too", null to null, one(seen, "农历腊月十七", "妈妈生日"))
        assertEquals("not found: no wish of another day", null to null, one(seen, "12月17日", "母亲生辰"))
        assertEquals("a holiday as well", 3 to null, one("端午回家，提前三天说；8号交稿，当天说", "端午", "回家"))
        assertEquals("a lead of a month is no day", 30 to null, one("5月2号签证到期，提前一个月告诉我；6号体检", "5月2号", "签证到期"))
    }

    @Test fun `the time of day is read as it was meant`() {
        fun clocks(text: String) = DayWords.hours(text).joinToString(" ") { KeptDay.clock(it.minutes) + (if (it.open) "?" else "") + if (it.wish) "!" else "" }
        for ((text, clock) in listOf("对了，每周三晚上七点我要去学吉他" to "19:00", "下周三下午三点半开会" to "15:30", "周三七点" to "07:00?", "明早八点一刻的飞机" to "08:15", "20号晚上8点30分" to "20:30",
            "每周五19:30健身" to "19:30", "every Friday at 7pm" to "19:00", "Friday at 7:30 p.m." to "19:30", "中午十二点吃饭" to "12:00", "中午一点" to "13:00", "凌晨两点的球" to "02:00", "夜里两点" to "02:00",
            "每周三晚上七点到九点上课" to "19:00 21:00", "每周三晚上七点学吉他，下午五点提醒我" to "19:00 17:00!", "午後7時半に歯医者" to "19:30", "今晚十点二十" to "22:20", "早八点开会" to "08:00", "周三晚7点" to "19:00", "15点交稿" to "15:00"))
            assertEquals(text, clock, clocks(text))
        for (text in listOf("早一点提醒我", "有两点建议，周三说", "快点记一下", "今晚早一点睡", "每月5号扣25块", "1月30号周六带猫打疫苗", "三点要求", "一点也不想去", "10:00:30", "比分是3:60")) assertEquals(text, "", clocks(text))
        // The 3 is no day of the month.
        assertEquals(DayWords.Spot(date("2027-02-05")), read("每月5号下午3点", DayRepeat.MONTH))
        assertEquals(DayWords.Spot(date("2027-01-27")), read("下周三下午三点", DayRepeat.ONCE))
        assertEquals("only the one that belongs to it", 15 * 60, DayWords.hoursFor("周四下午三点看牙；周五晚上八点聚餐", listOf("周四", "看牙")).single().minutes)
        assertEquals(20 * 60, DayWords.hoursFor("周四下午三点看牙；周五晚上八点聚餐", listOf("周五", "聚餐")).single().minutes)
    }

    @Test fun `a single time falls out and the rest stays`() {
        val lesson = day("吉他课", DayRepeat.WEEK, "2027-01-20").copy(at = 19 * 60, skip = setOf(date("2027-01-27")))
        assertEquals(listOf("2027-01-20", "2027-02-03", "2027-02-10"), lesson.between(today, date("2027-02-10")).map { it.toString() })
        assertEquals(lesson, KeptDay.parse(lesson.toJson().toString()))
        assertEquals("from before there were times", lesson.copy(at = null, skip = emptySet()), KeptDay.parse(lesson.toJson().toString().replace(Regex(",\"at\":1140|,\"skip\":\\[[^]]*]"), "")))
        assertEquals("nobody is told about it", setOf(date("2027-01-20"), date("2027-02-03")), live(listOf(lesson), today, date("2027-02-08")).keys)
        assertThrows(IllegalArgumentException::class.java) { day("x", DayRepeat.ONCE, "2027-01-24").copy(skip = setOf(date("2027-01-24"))) }
        assertThrows(IllegalArgumentException::class.java) { lesson.copy(at = 1440) }
    }

    // When the user is told

    /** Lets days pass and writes down what is told, checking the alarm on the way. */
    private fun live(start: List<KeptDay>, from: LocalDate, to: LocalDate, asleep: (LocalDate) -> Boolean = { false }): Map<LocalDate, List<String>> {
        var days = start
        val told = linkedMapOf<LocalDate, List<String>>()
        var on = from
        while (on <= to) {
            val due = DayPlan.due(days, on)
            val alarm = DayPlan.nextDate(days, on)
            assertEquals("$on: the alarm is set for this day exactly when there is something to tell", due.isNotEmpty(), alarm == on)
            if (due.isNotEmpty() && !asleep(on)) {
                told[on] = due.map { "${it.day.name} ${ChronoUnit.DAYS.between(on, it.on)}" }
                days = days.map { day -> due.find { it.day.id == day.id }?.let { DayPlan.told(day, it.on, on) } ?: day }
                assertTrue("told once", DayPlan.due(days, on).isEmpty())
            }
            on = on.plusDays(1)
        }
        return told
    }

    @Test fun `subscriptions are told once, birthdays twice, and never in between`() {
        val told = live(listOf(day("视频会员", DayRepeat.MONTH, "2027-01-22"), day("妈妈生日", DayRepeat.YEAR, "2027-02-14")), today, date("2027-02-28"))
        assertEquals(mapOf(date("2027-01-19") to listOf("视频会员 3"), date("2027-02-07") to listOf("妈妈生日 7"), date("2027-02-14") to listOf("妈妈生日 0"),
            date("2027-02-19") to listOf("视频会员 3")), told)
    }

    @Test fun `several on one day and close to it are told together`() {
        val told = live(listOf(day("音乐会员", DayRepeat.MONTH, "2027-01-22"), day("视频会员", DayRepeat.MONTH, "2027-01-22"), day("云盘", DayRepeat.MONTH, "2027-01-24"),
            day("软件订阅", DayRepeat.MONTH, "2027-01-25")), today, date("2027-02-10"))
        assertEquals(mapOf(date("2027-01-19") to listOf("音乐会员 3", "视频会员 3", "云盘 5"), date("2027-01-22") to listOf("软件订阅 3")), told)
    }

    @Test fun `even a very full month leaves most mornings quiet`() {
        val many = (1..28).map { day("会员$it", DayRepeat.MONTH, "2027-01-%02d".format(it)) } + day("小禾生日", DayRepeat.YEAR, "2027-02-26")
        val told = live(many, date("2027-02-01"), date("2027-04-30"))
        val gaps = told.keys.zipWithNext { a, b -> ChronoUnit.DAYS.between(a, b) }
        assertTrue("${told.keys}", told.size <= 33 && gaps.count { it >= 3 } > gaps.size * 0.8)
        // And nothing got lost: every charge was told about before it came.
        val names = told.values.flatten().map { it.substringBefore(' ') }
        for (i in 4..28) assertTrue("会员$i", names.count { it == "会员$i" } >= 3)
    }

    @Test fun `what was written down inside the time is told the next day, not at once`() {
        fun told(made: String, on: String) = live(listOf(day("视频会员", DayRepeat.MONTH, on, made = made)), date(made), date("2027-01-31")).keys.map { it.toString() }
        assertEquals(listOf("2027-01-20"), told("2027-01-19", "2027-01-21"))
        assertEquals("the user has just said it", emptyList<String>(), told("2027-01-19", "2027-01-20"))
        assertEquals(emptyList<String>(), told("2027-01-19", "2027-01-19"))
        assertEquals(date("2027-01-20"), DayPlan.firstWord(day("视频会员", DayRepeat.MONTH, "2027-01-21", made = "2027-01-19"), today))
        assertEquals("the next round", date("2027-02-16"), DayPlan.firstWord(day("视频会员", DayRepeat.MONTH, "2027-01-19", made = "2027-01-19"), today))
    }

    @Test fun `a phone that was off catches up without telling twice`() {
        val days = listOf(day("视频会员", DayRepeat.MONTH, "2027-01-22"), day("猫打疫苗", DayRepeat.ONCE, "2027-01-30"))
        assertEquals("late is better than never", mapOf(date("2027-01-22") to listOf("视频会员 0"), date("2027-01-29") to listOf("猫打疫苗 1"), date("2027-01-30") to listOf("猫打疫苗 0")),
            live(days, today, date("2027-02-01")) { it < date("2027-01-22") })
        assertEquals("what is over is over", mapOf(date("2027-02-19") to listOf("视频会员 3")), live(days, today, date("2027-02-25")) { it < date("2027-02-01") })
    }

    @Test fun `every week means one word a week`() {
        assertEquals(listOf(DayOfWeek.FRIDAY), live(listOf(day("倒垃圾", DayRepeat.WEEK, "2027-01-22", onTheDay = true)), today, date("2027-03-01")).keys.map { it.dayOfWeek }.distinct())
        val paid = live(listOf(day("停车费", DayRepeat.WEEK, "2027-01-22")), today, date("2027-03-01"))
        assertEquals(setOf(DayOfWeek.THURSDAY), paid.keys.map { it.dayOfWeek }.toSet())
    }

    @Test fun `one companion speaks for all and keeps the secrets of another`() {
        val due = DayPlan.due(listOf(day("音乐会员", DayRepeat.MONTH, "2027-01-22", teller = "a"), day("视频会员", DayRepeat.MONTH, "2027-01-23", teller = "b"),
            day("惊喜", DayRepeat.ONCE, "2027-01-20", teller = "c", only = true), day("手表保养", DayRepeat.ONCE, "2027-01-20", teller = "b", only = true)), today)
        fun said(here: (String) -> Boolean) = DayPlan.speakers(due, here).mapValues { (_, all) -> all.map { it.day.name } }
        assertEquals(mapOf("c" to listOf("惊喜"), "b" to listOf("手表保养"), "a" to listOf("音乐会员", "视频会员")), said { true })
        assertEquals("a companion that is gone", mapOf("c" to listOf("惊喜"), "b" to listOf("手表保养"), "" to listOf("音乐会员", "视频会员")), said { it != "a" })
    }

    // The book

    @get:Rule val folder = TemporaryFolder()
    private val zone = ZoneId.of("Asia/Shanghai")
    private fun at(text: String) = java.time.LocalDateTime.parse(text).atZone(zone).toInstant().toEpochMilli()

    @Test fun `the book wakes up when there is something to tell and only then`() {
        val file = folder.root.toPath().resolve("days/days.json")
        val book = DayBook(file)
        assertNull(book.alarm(at("2027-01-19T08:00"), zone))
        book.keep(day("视频会员", DayRepeat.MONTH, "2027-01-22", made = "2027-01-10"), today)
        book.keep(day("猫打疫苗", DayRepeat.ONCE, "2027-01-30", made = "2027-01-10"), today)
        assertEquals(at("2027-01-19T10:00"), book.alarm(at("2027-01-19T08:00"), zone))
        assertFalse(book.claim(at("2027-01-19T09:59"), zone))
        assertTrue(book.claim(at("2027-01-19T10:00"), zone))
        assertFalse("nobody else at the same time", book.claim(at("2027-01-19T10:00"), zone))
        book.finish(retry = at("2027-01-19T10:30")) // a quiet time
        assertFalse(book.claim(at("2027-01-19T10:10"), zone))
        assertTrue(book.claim(at("2027-01-19T10:30"), zone))
        book.told(book.due(today), today); book.finish()
        val told = book.find("视频会员")!!
        val order = book.days(today).map { it.id }
        book.keep(told.copy(money = DayMoney(3000, DayMoney.Currency.CNY), made = today, toldAhead = null), today)
        assertEquals("a changed day stays in its place", book.days(today).map { it.id }, order)
        assertEquals("dearer, but told already", told.toldAhead, book.find("视频会员")!!.toldAhead)
        assertEquals("the cat is next", at("2027-01-29T10:00"), book.alarm(at("2027-01-19T10:31"), zone))
        // The same after the app was started again.
        assertEquals(at("2027-01-29T10:00"), DayBook(file).alarm(at("2027-01-19T10:31"), zone))
        book.configure(on = true, minutes = 20 * 60 + 5)
        assertEquals(at("2027-01-29T20:05"), book.alarm(at("2027-01-19T10:31"), zone))
        book.configure(on = false, minutes = 600)
        assertNull(book.alarm(at("2027-01-19T10:31"), zone))
    }

    @Test fun `what is over leaves the book, a companion hands over, and a backup brings back`() {
        val book = DayBook(folder.root.toPath().resolve("a.json"))
        book.keep(day("猫打疫苗", DayRepeat.ONCE, "2027-01-30", teller = "a"), today)
        book.keep(day("惊喜", DayRepeat.ONCE, "2027-02-14", teller = "a", only = true), today)
        book.keep(day("视频会员", DayRepeat.MONTH, "2027-01-22", teller = "b"), today)
        assertEquals(listOf("猫打疫苗", "视频会员"), book.days(today, "b").map { it.name })
        assertEquals(listOf("惊喜", "视频会员"), book.days(date("2027-01-31")).map { it.name })
        assertThrows(IllegalArgumentException::class.java) { book.keep(day("昨天的事", DayRepeat.ONCE, "2027-01-18"), today) }
        val saved = book.export()
        book.handOver("a", "b")
        assertEquals(listOf("猫打疫苗" to "b", "视频会员" to "b"), book.days(today).map { it.name to it.teller })
        val other = DayBook(folder.root.toPath().resolve("b.json"))
        other.keep(day("视频会员", DayRepeat.MONTH, "2027-01-25"), today)
        other.restore(saved)
        assertEquals("its own stays", date("2027-01-25"), other.find("视频会员")!!.first)
        assertEquals(3, other.days(today).size)
        assertThrows(Exception::class.java) { other.check("{}") }
        assertThrows(Exception::class.java) { other.check(saved.replace("ONCE", "SOMETIMES")) }
    }

    @Test fun `a damaged book is put aside`() {
        val file = folder.root.toPath().resolve("days.json")
        java.nio.file.Files.write(file, "{oops".toByteArray())
        val book = DayBook(file)
        assertTrue(book.days(today).isEmpty())
        assertTrue(java.nio.file.Files.exists(folder.root.toPath().resolve("days.json.damaged")))
        book.keep(day("视频会员", DayRepeat.MONTH, "2027-01-22"), today)
        assertEquals(1, DayBook(file).days(today).size)
    }

    // The sentence

    @Test fun `a sentence with a number, a wrong day or a made-up deed is not used`() {
        val due = DayPlan.due(listOf(day("视频会员", DayRepeat.MONTH, "2027-01-22")), today)
        fun checked(text: String) = DayTalk.checked(text, due, today)
        assertEquals("有几个会员快续费了。 哪个不想留，现在取消还来得及。", checked("“有几个会员快续费了。\n哪个不想留，现在取消还来得及。”"))
        for (bad in listOf("还有3天就扣费啦", "三天后要扣款哦", "明天要扣款了", "今天扣款哦", "一共五十八元", "我已经帮你取消了", "都帮你付好了", "I've cancelled it for you", "", "好".repeat(120)))
            assertNull(bad, checked(bad))
        val now = DayPlan.due(listOf(day("妈妈生日", DayRepeat.YEAR, "2027-01-19")), today)
        assertNotNull(DayTalk.checked("就是今天！记得打个电话。", now, today))
        for (bad in listOf("今天是我们认识纪念日呢，你先想想怎么过吧。", "咱们的纪念日快到啦", "Our wedding anniversary is coming up!")) assertNull(bad, DayTalk.checked(bad, now, today))
        assertNotNull(DayTalk.checked("认识纪念日到啦，我们一起想想怎么过？", now, today))
        for (one in listOf(due, now)) DayTalk.plain(one, today).let { assertNotNull(it, DayTalk.checked(it, one, today)) }
        assertFalse(DayTalk.brief(due, today).any(Char::isDigit))
    }

    // The tool

    private inner class Desk(vararg val kept: KeptDay, val said: List<String>, val waiting: List<KeptDay> = emptyList()) {
        val offers = mutableListOf<DayOffer>()
        val tool = RememberDayTool({ today }, "rurea", DayMoney.Currency.CNY, { said.map { it to today } }, { kept.toList() }, { "密码" !in it }, { "new" }, offers::add, { waiting })
        fun call(vararg input: Pair<String, String>) = tool.execute(ToolCall("1", RememberDayTool.NAME, mapOf(*input)))
    }

    @Test fun `a sentence becomes a card and nothing is kept yet`() {
        val desk = Desk(said = listOf("视频会员每月 22 号扣 25 块，帮我记着。"))
        val answer = desk.call("op" to "add", "name" to "视频会员", "when" to "每月 22 号", "repeat" to "monthly", "amount" to "25 块")
        assertEquals(ToolStatus.OK, answer.status)
        assertTrue(answer.content, answer.content.startsWith("NOT_SAVED_YET") && "视频会员, monthly, next 2027-01-22 (in 3 days), 25 元" in answer.content)
        val offer = desk.offers.single()
        assertEquals(KeptDay("new", "视频会员", DayRepeat.MONTH, date("2027-01-22"), 22, null, null, DayMoney(2500, DayMoney.Currency.CNY), 3, false, "rurea", false, today), offer.day)
        assertTrue(offer.unheard.isEmpty() && offer.before == null)
    }

    @Test fun `the time is on the card even when the model leaves it out`() {
        val said = listOf("对了，每周三晚上七点我要去学吉他")
        for (time in listOf("晚上七点", "")) {
            val desk = Desk(said = said)
            val answer = desk.call("op" to "add", "name" to "吉他课", "when" to "每周三", "repeat" to "weekly", "time" to time)
            assertTrue(answer.content, "吉他课, weekly, next 2027-01-20 (in 1 days), at 19:00" in answer.content)
            desk.offers.single().let { assertEquals(listOf<Any?>(19 * 60, emptySet<String>(), 0, true), listOf(it.day.at, it.unheard, it.day.ahead, it.day.onTheDay)) }
        }
        assertEquals("said by nobody", setOf("time"), Desk(said = listOf("每周三学吉他")).apply { call("op" to "add", "name" to "吉他课", "when" to "每周三", "repeat" to "weekly", "time" to "晚上八点") }.offers.single().unheard)
        assertEquals("morning or evening?", setOf("half"), Desk(said = listOf("每周三七点学吉他")).apply { call("op" to "add", "name" to "吉他课", "when" to "每周三七点", "repeat" to "weekly") }.offers.single().unheard)
        assertEquals(ToolStatus.ERROR, Desk(said = listOf("每周三晚上学吉他")).call("op" to "add", "name" to "吉他课", "when" to "每周三", "repeat" to "weekly", "time" to "晚上").status)
        // Told at ten on the day is too late for what begins at seven in the morning.
        val swim = Desk(said = listOf("每周三早上七点游泳")).apply { call("op" to "add", "name" to "游泳", "when" to "每周三", "repeat" to "weekly") }.offers.single().day
        assertEquals(listOf<Any?>(7 * 60, 1, false), listOf(swim.at, swim.ahead, swim.onTheDay))
        val five = Desk(said = listOf("每周三晚上七点学吉他，下午五点提醒我")).call("op" to "add", "name" to "吉他课", "when" to "每周三", "repeat" to "weekly", "time" to "下午五点")
        assertTrue(five.content, "at 19:00" in five.content && "wants to be told at 17:00, but days are only told about at 10:00" in five.content)
    }

    @Test fun `one round is left out, on a kept day and on a card that still waits`() {
        val lesson = day("吉他课", DayRepeat.WEEK, "2027-01-20", teller = "rurea").copy(at = 19 * 60)
        val desk = Desk(lesson, said = listOf("下周三出差，那次去不了"))
        val answer = desk.call("op" to "skip", "name" to "吉他课", "when" to "下周三")
        assertTrue(answer.content, answer.content.startsWith("NOT_SAVED_YET") && "without 2027-01-27" in answer.content)
        assertEquals(DayOffer(lesson.copy(skip = setOf(date("2027-01-27"))), before = lesson), desk.offers.single())
        assertEquals(setOf(date("2027-01-20")), Desk(lesson, said = listOf("这次去不了")).apply { call("op" to "skip", "name" to "吉他课", "when" to "这次") }.offers.single().day.skip)
        assertTrue(desk.call("op" to "skip", "name" to "吉他课", "when" to "下周四").content.startsWith("NOT_THEN"))
        assertTrue(Desk(lesson.copy(skip = setOf(date("2027-01-27"))), said = listOf("下周三去不了")).call("op" to "skip", "name" to "吉他课", "when" to "下周三").content.startsWith("ALREADY_SKIPPED"))
        assertTrue(Desk(day("体检", DayRepeat.ONCE, "2027-01-30", teller = "rurea"), said = listOf("去不了")).call("op" to "skip", "name" to "体检", "when" to "30号").content.startsWith("ONCE"))

        val open = Desk(said = listOf("下周三出差，那次去不了"), waiting = listOf(lesson))
        open.call("op" to "skip", "name" to "吉他课", "when" to "下周三")
        open.offers.single().let { assertEquals("the same day, so its first card is replaced", lesson.id to null, it.day.id to it.before) }
        val other = Desk(said = listOf("不对，是每周四"), waiting = listOf(lesson))
        other.call("op" to "add", "name" to "吉他课", "when" to "每周四", "repeat" to "weekly")
        other.offers.single().day.let { assertEquals(listOf<Any?>(lesson.id, DayOfWeek.THURSDAY, 19 * 60), listOf(it.id, it.first.dayOfWeek, it.at)) }
    }

    @Test fun `birthdays, wishes and years are understood`() {
        val mother = Desk(said = listOf("我妈生日是腊月十七，提前三天告诉我")).apply { call("op" to "add", "name" to "妈妈生日", "when" to "腊月十七", "repeat" to "yearly") }.offers.single().day
        assertEquals(listOf(date("2027-01-24"), LunarDay(12, 17), 3, true), listOf(mother.first, mother.lunar, mother.ahead, mother.onTheDay))
        val met = Desk(said = listOf("1月28号是我们认识三周年")).apply { call("op" to "add", "name" to "认识三周年", "when" to "1月28号", "repeat" to "yearly") }.offers.single().day
        assertEquals("认识纪念日" to 2024, met.name to met.since)
        assertEquals(3, met.years(date("2027-01-28")))
        val cat = Desk(said = listOf("30号带猫打疫苗，当天提醒我")).apply { call("op" to "add", "name" to "猫打疫苗", "when" to "30号", "repeat" to "once") }.offers.single().day
        assertEquals(0 to true, cat.ahead to cat.onTheDay)
    }

    @Test fun `made-up details are marked and unclear ones asked for`() {
        val desk = Desk(said = listOf("帮我记一下视频会员"))
        desk.call("op" to "add", "name" to "视频会员", "when" to "每月22号", "repeat" to "monthly", "amount" to "25")
        assertEquals(setOf("day", "money"), desk.offers.single().unheard)
        assertEquals(ToolStatus.ERROR, desk.call("op" to "add", "name" to "视频会员", "when" to "过几天", "repeat" to "monthly").status)
        assertEquals(ToolStatus.ERROR, desk.call("op" to "add", "name" to "视频会员", "repeat" to "monthly").status)
        assertEquals(ToolStatus.DENIED, desk.call("op" to "add", "name" to "密码", "when" to "22号", "repeat" to "monthly").status)
        assertEquals(1, desk.offers.size)
    }

    @Test fun `a day with the same name is changed and keeps the rest`() {
        val old = day("视频会员", DayRepeat.MONTH, "2027-01-22", money = DayMoney(2500, DayMoney.Currency.CNY)).copy(ahead = 5, only = true, teller = "rurea")
        val desk = Desk(old, said = listOf("视频会员涨到 30 块了"))
        desk.call("op" to "add", "name" to "视频会员", "amount" to "30 块")
        val offer = desk.offers.single()
        assertEquals(old.copy(money = DayMoney(3000, DayMoney.Currency.CNY), made = today), offer.day)
        assertEquals(old, offer.before)
        assertTrue(desk.call("op" to "add", "name" to "视频会员", "amount" to "25 块").content.startsWith("ALREADY_KEPT"))
        assertTrue(desk.call("op" to "remove", "name" to "视频").content.startsWith("NOT_REMOVED_YET"))
        assertTrue(desk.offers.last().remove)
        assertEquals(ToolStatus.ERROR, desk.call("op" to "remove", "name" to "健身房").status)
    }

    @Test fun `what is said to one companion only stays with that companion`() {
        for ((words, only) in listOf("这个只跟你说" to true, "先别告诉流云" to true, "别跟她们说" to true, "帮我保密" to true, "这是我们俩的秘密" to true, "don't tell anyone" to true, "内緒にしてね" to true,
            "不用保密" to false, "大家都可以知道" to false, "就跟你说一声" to null, "到时候别让我忘了" to null, "去看《秘密花园》" to null, "别告诉我价格" to null, "只有周二去" to null, "只有你能帮我记" to null, "我只跟你说一次" to null, "能不能告诉她们" to null, "只让你提醒一次" to null, "只让你知道" to true, "不能告诉她们" to true, "提前一天跟我说" to null))
            assertEquals(words, only, DayWords.only("我每周二晚上八点半去游泳，$words", listOf("每周二", "游泳")))
        fun desk(vararg kept: KeptDay, said: String) = Desk(*kept, said = listOf(said))
        val swim = desk(said = "我每周二晚上八点半去游泳，帮我记着，这个只跟你说")
        val told = swim.call("op" to "add", "name" to "游泳", "when" to "每周二", "repeat" to "weekly", "time" to "晚上八点半")
        assertTrue(told.content, swim.offers.single().day.only && "known to you only" in told.content)
        // Of two days in one message only the one that was meant.
        val two = desk(said = "4号取快递，别告诉流云；7号交稿")
        two.call("op" to "add", "name" to "取快递", "when" to "4号", "repeat" to "once"); two.call("op" to "add", "name" to "交稿", "when" to "7号", "repeat" to "once")
        assertEquals(listOf(true, false), two.offers.map { it.day.only })
        // A day another companion speaks of changes hands, and it can be opened up again.
        val moved = desk(day("惊喜", DayRepeat.ONCE, "2027-01-25", teller = "hotaru"), said = "惊喜那件事以后只有你知道")
        moved.call("op" to "add", "name" to "惊喜", "repeat" to "once")
        assertTrue(moved.offers.single().day.let { it.only && it.teller == "rurea" })
        val open = desk(day("惊喜", DayRepeat.ONCE, "2027-01-25", teller = "rurea", only = true), said = "惊喜不用保密了")
        open.call("op" to "add", "name" to "惊喜", "repeat" to "once")
        assertFalse(open.offers.single().day.only)
        // Words the rules do not know: the companion may say so, and the card shows it.
        val quiet = Desk(said = listOf("25号有个惊喜，你懂的"))
        quiet.tool.execute(ToolCall("1", RememberDayTool.NAME, mapOf("op" to "add", "name" to "惊喜", "when" to "25号", "repeat" to "once", "only" to true)))
        assertTrue(quiet.offers.single().day.only)
    }

    @Test fun `the list adds up and hides what is only for another companion`() {
        val yuan = { n: Long -> DayMoney(n * 100, DayMoney.Currency.CNY) }
        val desk = Desk(day("音乐会员", DayRepeat.MONTH, "2027-01-22", money = yuan(15)), day("房租", DayRepeat.MONTH, "2027-01-10", money = yuan(2000)),
            day("惊喜", DayRepeat.ONCE, "2027-01-25", teller = "hotaru", only = true), day("过去的事", DayRepeat.ONCE, "2027-01-02"), said = listOf("这个月还要扣多少钱"))
        val list = desk.call("op" to "list").content
        assertTrue(list, "Still to be paid this month, today included: 15 元. In the whole of next month: 2015 元" in list)
        assertFalse(list, "惊喜" in list || "过去的事" in list)
        assertEquals("No days are kept.", Desk(said = emptyList()).call("op" to "list").content)
    }

    @Test fun theModelIsToldWhichCardsStillWait() {
        assertEquals("", RememberDayTool.note(emptyList()))
        val day = KeptDay("a", "妈妈生日", DayRepeat.YEAR, LocalDate.of(2027, 1, 24), 24, LunarDay(12, 17), null, null, 7, true, "", false, LocalDate.of(2027, 1, 1))
        val note = RememberDayTool.note(listOf(DayOffer(day) to null, DayOffer(day.copy(id = "b", name = "视频会员")) to true, DayOffer(day.copy(id = "c", name = "云盘"), remove = true) to null, DayOffer(day.copy(id = "d", name = "房租")) to false))
        for (part in listOf("妈妈生日 – still waiting for a tap, NOT saved", "视频会员 – saved by the user", "云盘 – still waiting for a tap, NOT removed", "房租 – the user did not want it saved")) assertTrue(note, part in note)
        assertTrue("the program says it, not the user", note.startsWith("\n[App record, not written by the user"))
    }
}
